package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.db.migration.api.MigrationFileFingerprint;
import io.nop.core.resource.IResource;
import io.nop.dao.dialect.IDialect;
import io.nop.db.migration.LoadDataColumnType;
import io.nop.db.migration.model.LoadDataChange;
import io.nop.db.migration.model.LoadDataColumnModel;
import io.nop.db.migration.render.InsertDataHandler;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import java.io.Reader;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_COLUMN_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_EXPECTED;
import static io.nop.db.migration.DbMigrationErrors.ARG_FILE_PATH;
import static io.nop.db.migration.DbMigrationErrors.ARG_ROW_INDEX;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOAD_DATA_CSV_MALFORMED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOAD_DATA_INVALID_CONFIG;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOAD_DATA_LIMIT_EXCEEDED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LOAD_DATA_TYPE_CONVERSION_FAILED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SOURCE_FINGERPRINT_MISMATCH;

/**
 * Streaming CSV reader + strict column binding + typed value conversion for
 * {@code <loadData>} (v3 WI1). Values are rendered exclusively through
 * {@link InsertDataHandler#escapeValue}. Error messages never contain source data values.
 */
public final class LoadDataCsvSupport {

    public interface RowHandler {
        void handle(long rowIndex, List<String> columnNames, List<String> literalValues);
    }

    public static final class ScanResult {
        private final long rowCount;
        private final List<String> unmappedHeaders;
        private final MigrationFileFingerprint fingerprint;

        ScanResult(long rowCount, List<String> unmappedHeaders, MigrationFileFingerprint fingerprint) {
            this.rowCount = rowCount;
            this.unmappedHeaders = unmappedHeaders;
            this.fingerprint = fingerprint;
        }

        public long getRowCount() {
            return rowCount;
        }

        /** Source header labels that no declared column binds to (structural names only). */
        public List<String> getUnmappedHeaders() {
            return unmappedHeaders;
        }

        /** SHA-256 + byteCount + dataRows computed from the same bytes this scan read. */
        public MigrationFileFingerprint getFingerprint() {
            return fingerprint;
        }
    }

    private LoadDataCsvSupport() {
    }

    public static IResource requireResource(String vfsPath, String changeId) {
        return MigrationResourceResolver.requireResource(vfsPath, changeId);
    }

    public static Charset charset(LoadDataChange change) {
        String name = change.getCharset();
        if (StringHelper.isBlank(name)) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(name.trim());
        } catch (RuntimeException e) {
            throw invalidConfig(change.getId(), "unsupported charset [" + name + "]");
        }
    }

    public static char separator(LoadDataChange change) {
        String value = change.getSeparator();
        return singleChar(change.getId(), value, ',', "separator");
    }

    public static char quoteChar(LoadDataChange change) {
        String value = change.getQuoteChar();
        return singleChar(change.getId(), value, '"', "quoteChar");
    }

    private static char singleChar(String changeId, String value, char defaultValue, String attribute) {
        if (value == null) {
            return defaultValue;
        }
        if (value.isEmpty()) {
            throw invalidConfig(changeId, attribute + " must be a single character");
        }
        if (value.length() != 1) {
            throw invalidConfig(changeId, attribute + " must be a single character");
        }
        return value.charAt(0);
    }

    /**
     * Structural validation that does not need the CSV source: target names, header/index
     * exclusivity, explicit indexes and the resource limits.
     */
    public static void validateConfig(LoadDataChange change) {
        if (change.getBatchSize() <= 0) {
            throw invalidConfig(change.getId(), "batchSize must be greater than zero");
        }
        if (change.getMaxBytes() <= 0) {
            throw invalidConfig(change.getId(), "maxBytes must be greater than zero");
        }
        if (change.getMaxRows() <= 0) {
            throw invalidConfig(change.getId(), "maxRows must be greater than zero");
        }
        List<LoadDataColumnModel> columns = change.getColumns();
        if (columns == null || columns.isEmpty()) {
            throw invalidConfig(change.getId(), "at least one column is required");
        }
        Set<String> names = new HashSet<>();
        Set<String> sourceHeaders = new HashSet<>();
        Set<Integer> sourceIndexes = new HashSet<>();
        for (LoadDataColumnModel column : columns) {
            if (StringHelper.isBlank(column.getName())) {
                throw invalidConfig(change.getId(), "a column name is blank");
            }
            String key = column.getName().toLowerCase(Locale.ROOT);
            if (!names.add(key)) {
                throw columnMappingInvalid(change.getId(), column.getName(), "duplicate column name");
            }
            if (change.isHeader()) {
                if (column.getIndex() != null) {
                    throw columnMappingInvalid(change.getId(), column.getName(),
                            "header=true must not declare a column index");
                }
                String header = column.getHeader();
                if (header != null) {
                    if (header.isEmpty()) {
                        throw columnMappingInvalid(change.getId(), column.getName(),
                                "a column header label must not be empty");
                    }
                    if (!sourceHeaders.add(header)) {
                        throw columnMappingInvalid(change.getId(), column.getName(),
                                "more than one column maps to the header [" + header + "]");
                    }
                } else if (!sourceHeaders.add(column.getName())) {
                    throw columnMappingInvalid(change.getId(), column.getName(),
                            "more than one column maps to the header [" + column.getName() + "]");
                }
            } else {
                if (column.getHeader() != null) {
                    throw columnMappingInvalid(change.getId(), column.getName(),
                            "header=false must not declare a column header label");
                }
                if (column.getOptional() != null) {
                    throw columnMappingInvalid(change.getId(), column.getName(),
                            "header=false must not declare column optional");
                }
                if (column.getIndex() == null) {
                    throw columnMappingInvalid(change.getId(), column.getName(),
                            "header=false requires an explicit 0-based column index");
                }
                if (column.getIndex() < 0) {
                    throw columnMappingInvalid(change.getId(), column.getName(),
                            "the column index must not be negative");
                }
                if (!sourceIndexes.add(column.getIndex())) {
                    throw columnMappingInvalid(change.getId(), column.getName(),
                            "more than one column maps to index [" + column.getIndex() + "]");
                }
            }
        }
        if (change.isCompensation() && StringHelper.isBlank(change.getDeleteKey())) {
            throw invalidConfig(change.getId(), "a compensated loadData requires deleteKey");
        }
        if (!StringHelper.isBlank(change.getDeleteKey())) {
            for (String key : deleteKeys(change.getId(), change.getDeleteKey())) {
                if (!names.contains(key.toLowerCase(Locale.ROOT))) {
                    throw columnMappingInvalid(change.getId(), key,
                            "deleteKey must name a declared column");
                }
            }
        }
    }

    /**
     * Streams all data rows of the CSV source. Returns the number of data rows.
     */
    public static long scan(LoadDataChange change, MigrationContext context, String vfsPath,
                            RowHandler handler) {
        return scanDetailed(change, context, vfsPath, handler).getRowCount();
    }

    /**
     * Streams all data rows with strict header/index binding and returns structural scan
     * facts (row count and unmapped source header labels) plus the fingerprint of the
     * exact bytes read by this scan.
     */
    public static ScanResult scanDetailed(LoadDataChange change, MigrationContext context, String vfsPath,
                                          RowHandler handler) {
        return scanInternal(change, context, vfsPath, null, handler);
    }

    /**
     * v3 F17 execution verification: streams the CSV as INSERT source and computes SHA-256,
     * byteCount and dataRows from the very bytes the execution pass consumed, then compares
     * them with the render-time fingerprint. A mismatch is a typed fingerprint error; the
     * caller classifies any already committed chunks as PARTIAL/DIRTY.
     */
    public static ScanResult scanVerified(LoadDataChange change, MigrationContext context, String vfsPath,
                                          MigrationFileFingerprint expected, RowHandler handler) {
        if (expected == null) {
            throw new IllegalArgumentException("expected fingerprint must not be null");
        }
        return scanInternal(change, context, vfsPath, expected, handler);
    }

    private static ScanResult scanInternal(LoadDataChange change, MigrationContext context, String vfsPath,
                                           MigrationFileFingerprint expected, RowHandler handler) {
        IResource resource = MigrationResourceResolver.requireResource(vfsPath, change.getId());
        Charset cs = charset(change);
        IDialect dialect = context.getDialect();
        List<LoadDataColumnModel> columns = change.getColumns();
        long rowIndex = 0;
        MessageDigest digest = sha256();
        HashingInputStream source = new HashingInputStream(resource.getInputStream(), digest,
                change.getMaxBytes(), change.getId());
        try (PushbackReader reader = bomAwareReader(source, cs);
             CSVParser parser = csvFormat(change).parse(reader)) {
            Iterator<CSVRecord> records = parser.iterator();
            List<LoadDataColumnModel> activeColumns = new ArrayList<>();
            List<Integer> activeIndexes = new ArrayList<>();
            List<String> unmappedHeaders = new ArrayList<>();
            int expectedFields = -1;

            if (change.isHeader()) {
                if (!records.hasNext()) {
                    throw csvMalformed(change.getId(), vfsPath,
                            "the CSV source has no header record");
                }
                CSVRecord header = records.next();
                List<String> labels = new ArrayList<>(header.size());
                Map<String, Integer> indexByLabel = new LinkedHashMap<>();
                for (int i = 0; i < header.size(); i++) {
                    String label = header.get(i);
                    if (label.isEmpty()) {
                        throw columnMappingInvalid(change.getId(), label,
                                "the CSV header contains an empty label");
                    }
                    if (indexByLabel.put(label, i) != null) {
                        throw columnMappingInvalid(change.getId(), label,
                                "the CSV header contains a duplicate label [" + label + "]");
                    }
                    labels.add(label);
                }
                Set<String> usedLabels = new HashSet<>();
                for (LoadDataColumnModel column : columns) {
                    String headerName = column.getHeader() == null
                            ? column.getName() : column.getHeader();
                    Integer index = indexByLabel.get(headerName);
                    if (index == null) {
                        if (Boolean.TRUE.equals(column.getOptional())) {
                            // the whole column is absent: omit it from the INSERT column list so
                            // the database default (or generated expression) applies
                            continue;
                        }
                        throw columnMappingInvalid(change.getId(), column.getName(),
                                "the CSV header does not contain the mapped header [" + headerName + "]");
                    }
                    if (!usedLabels.add(headerName)) {
                        throw columnMappingInvalid(change.getId(), column.getName(),
                                "more than one column maps to the header [" + headerName + "]");
                    }
                    activeColumns.add(column);
                    activeIndexes.add(index);
                }
                for (String label : labels) {
                    if (!usedLabels.contains(label)) {
                        unmappedHeaders.add(label);
                    }
                }
                expectedFields = labels.size();
            } else {
                activeColumns.addAll(columns);
                for (LoadDataColumnModel column : columns) {
                    activeIndexes.add(column.getIndex());
                }
            }

            while (records.hasNext()) {
                CSVRecord record = records.next();
                rowIndex++;
                if (rowIndex > change.getMaxRows()) {
                    throw limitExceeded(change.getId(),
                            "maxRows=" + change.getMaxRows() + " exceeded at data row " + rowIndex);
                }
                if (expectedFields < 0) {
                    expectedFields = record.size();
                } else if (record.size() != expectedFields) {
                    throw csvMalformed(change.getId(), vfsPath,
                            "data row " + rowIndex + " has " + record.size()
                                    + " fields but the expected count is " + expectedFields);
                }
                List<String> names = new ArrayList<>(activeColumns.size());
                List<String> literals = new ArrayList<>(activeColumns.size());
                for (int i = 0; i < activeColumns.size(); i++) {
                    LoadDataColumnModel column = activeColumns.get(i);
                    int fieldIndex = activeIndexes.get(i);
                    if (fieldIndex < 0 || fieldIndex >= record.size()) {
                        throw columnMappingInvalid(change.getId(), column.getName(),
                                "index " + fieldIndex + " is out of range for a row with "
                                        + record.size() + " fields");
                    }
                    String text = record.get(fieldIndex);
                    LoadDataColumnType type = column.getType() == null
                            ? LoadDataColumnType.STRING : column.getType();
                    String literal = toLiteral(change, column, type, text, rowIndex, dialect);
                    names.add(column.getName());
                    literals.add(literal);
                }
                handler.handle(rowIndex, names, literals);
            }
            while (reader.read() != -1) {
                // drain any bytes the CSV parser did not consume so the digest covers the full source
            }
            MigrationFileFingerprint actual = new MigrationFileFingerprint(
                    MigrationFileFingerprint.ALGORITHM_SHA256,
                    HexFormat.of().formatHex(digest.digest()), rowIndex, source.count);
            if (expected != null && !expected.equals(actual)) {
                throw new NopException(ERR_DB_MIGRATION_SOURCE_FINGERPRINT_MISMATCH)
                        .param(ARG_CHANGE_ID, change.getId())
                        .param(ARG_FILE_PATH, vfsPath)
                        .param(ARG_DETAIL, "the bytes read for execution do not match the render-time "
                                + "fingerprint (checksum, byteCount or dataRows changed)");
            }
            return new ScanResult(rowIndex, unmappedHeaders, actual);
        } catch (NopException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw csvMalformed(change.getId(), vfsPath,
                    "CSV parse failed near data row " + (rowIndex + 1));
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /**
     * Counts/digests the raw bytes and enforces maxBytes while reading so a huge file is
     * rejected before the parser can accumulate work. The exception is a NopException and
     * is rethrown by scanInternal without being wrapped as a CSV parse failure.
     */
    private static final class HashingInputStream extends FilterInputStream {
        private final MessageDigest digest;
        private final long maxBytes;
        private final String changeId;
        private long count;

        HashingInputStream(InputStream in, MessageDigest digest, long maxBytes, String changeId) {
            super(in);
            this.digest = digest;
            this.maxBytes = maxBytes;
            this.changeId = changeId;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b != -1) {
                digest.update((byte) b);
                count++;
                checkLimit();
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) {
                digest.update(b, off, n);
                count += n;
                checkLimit();
            }
            return n;
        }

        private void checkLimit() {
            if (count > maxBytes) {
                throw limitExceeded(changeId,
                        "maxBytes=" + maxBytes + " exceeded while reading the source (at least "
                                + count + " bytes)");
            }
        }
    }

    private static PushbackReader bomAwareReader(InputStream source, Charset cs) throws IOException {
        PushbackReader reader = new PushbackReader(new InputStreamReader(source, cs), 1);
        int first = reader.read();
        if (first != -1 && first != '\uFEFF') {
            reader.unread(first);
        }
        return reader;
    }

    private static CSVFormat csvFormat(LoadDataChange change) {
        return CSVFormat.DEFAULT.withDelimiter(separator(change)).withQuote(quoteChar(change));
    }

    private static String toLiteral(LoadDataChange change, LoadDataColumnModel column,
                                    LoadDataColumnType type, String text, long rowIndex, IDialect dialect) {
        if (type == LoadDataColumnType.STRING) {
            return InsertDataHandler.escapeValue(text, null, null, null, dialect);
        }
        if (text == null || text.trim().isEmpty()) {
            return InsertDataHandler.escapeValue(null, null, null, null, dialect);
        }
        String trimmed = text.trim();
        try {
            switch (type) {
                case NUMERIC:
                    return InsertDataHandler.escapeValue(null, new BigDecimal(trimmed), null, null, dialect);
                case BOOLEAN:
                    if ("true".equalsIgnoreCase(trimmed)) {
                        return InsertDataHandler.escapeValue(null, null, Boolean.TRUE, null, dialect);
                    }
                    if ("false".equalsIgnoreCase(trimmed)) {
                        return InsertDataHandler.escapeValue(null, null, Boolean.FALSE, null, dialect);
                    }
                    throw conversion(change.getId(), rowIndex, column.getName(), type,
                            "expected true or false");
                case DATE:
                    return InsertDataHandler.escapeValue(null, null, null, LocalDate.parse(trimmed), dialect);
                case TIMESTAMP:
                    LocalDateTime parsed = LocalDateTime.parse(trimmed.replace(' ', 'T'));
                    return InsertDataHandler.escapeValue(parsed.toString().replace('T', ' '),
                            null, null, null, dialect);
                default:
                    throw conversion(change.getId(), rowIndex, column.getName(), type, "unsupported type");
            }
        } catch (NumberFormatException | DateTimeParseException e) {
            String detail = type == LoadDataColumnType.NUMERIC ? "expected a decimal number"
                    : type == LoadDataColumnType.DATE ? "expected an ISO date (yyyy-MM-dd)"
                    : "expected an ISO local date-time";
            throw conversion(change.getId(), rowIndex, column.getName(), type, detail);
        }
    }

    private static NopException conversion(String changeId, long rowIndex, String columnName,
                                           LoadDataColumnType type, String detail) {
        return new NopException(ERR_DB_MIGRATION_LOAD_DATA_TYPE_CONVERSION_FAILED)
                .param(ARG_CHANGE_ID, changeId).param(ARG_ROW_INDEX, rowIndex)
                .param(ARG_COLUMN_NAME, columnName).param(ARG_EXPECTED, type.name())
                .param(ARG_DETAIL, detail);
    }

    private static NopException csvMalformed(String changeId, String path, String detail) {
        return new NopException(ERR_DB_MIGRATION_LOAD_DATA_CSV_MALFORMED)
                .param(ARG_CHANGE_ID, changeId).param(ARG_FILE_PATH, path).param(ARG_DETAIL, detail);
    }

    public static NopException limitExceeded(String changeId, String detail) {
        return new NopException(ERR_DB_MIGRATION_LOAD_DATA_LIMIT_EXCEEDED)
                .param(ARG_CHANGE_ID, changeId).param(ARG_DETAIL, detail);
    }

    public static NopException invalidConfig(String changeId, String detail) {
        return new NopException(ERR_DB_MIGRATION_LOAD_DATA_INVALID_CONFIG)
                .param(ARG_CHANGE_ID, changeId).param(ARG_DETAIL, detail);
    }

    /**
     * The declared deleteKey is a comma separated list of declared column names.
     */
    public static List<String> deleteKeys(String changeId, String deleteKey) {
        List<String> keys = new ArrayList<>();
        if (deleteKey == null) {
            return keys;
        }
        for (String part : deleteKey.split(",", -1)) {
            String key = part.trim();
            if (key.isEmpty() || !keys.add(key)) {
                throw invalidConfig(changeId, "deleteKey must be a comma separated list of unique column names");
            }
        }
        return keys;
    }

    public static NopException columnMappingInvalid(String changeId, String columnName, String detail) {
        return new NopException(ERR_DB_MIGRATION_LOAD_DATA_COLUMN_MAPPING_INVALID)
                .param(ARG_CHANGE_ID, changeId).param(ARG_COLUMN_NAME, columnName).param(ARG_DETAIL, detail);
    }
}
