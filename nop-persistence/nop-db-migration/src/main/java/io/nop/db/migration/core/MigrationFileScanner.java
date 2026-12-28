/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.db.migration.core;

import io.nop.core.resource.IResource;
import io.nop.core.resource.IResourceDslNodeLoader;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.lang.json.JsonTool;
import io.nop.core.lang.xml.XNode;
import io.nop.core.lang.xml.json.StdJsonToXNodeTransformer;
import io.nop.api.core.exceptions.NopException;
import io.nop.commons.util.StringHelper;
import io.nop.db.migration.MigrationParseMode;
import io.nop.db.migration.executor.AddColumnExecutor;
import io.nop.db.migration.executor.AlterColumnExecutor;
import io.nop.db.migration.executor.CreateIndexExecutor;
import io.nop.db.migration.executor.CreateTableExecutor;
import io.nop.db.migration.executor.CreateViewExecutor;
import io.nop.db.migration.executor.CustomChangeExecutor;
import io.nop.db.migration.api.ChangeTypes;
import io.nop.db.migration.executor.DeleteDataExecutor;
import io.nop.db.migration.executor.DropColumnExecutor;
import io.nop.db.migration.executor.DropIndexExecutor;
import io.nop.db.migration.executor.DropTableExecutor;
import io.nop.db.migration.executor.DropViewExecutor;
import io.nop.db.migration.executor.InsertDataExecutor;
import io.nop.db.migration.executor.RenameTableExecutor;
import io.nop.db.migration.executor.SqlExecutor;
import io.nop.db.migration.executor.UpdateDataExecutor;
import io.nop.db.migration.model.AddColumnChange;
import io.nop.db.migration.model.AlterColumnChange;
import io.nop.db.migration.model.CreateIndexChange;
import io.nop.db.migration.model.CreateTableChange;
import io.nop.db.migration.model.CreateViewChange;
import io.nop.db.migration.model.CustomChange;
import io.nop.db.migration.model.DbChangeModel;
import io.nop.db.migration.model.DbMigrationModel;
import io.nop.db.migration.model.DbTypeFilterChange;
import io.nop.db.migration.model.DeleteDataChange;
import io.nop.db.migration.model.DropColumnChange;
import io.nop.db.migration.model.DropIndexChange;
import io.nop.db.migration.model.DropTableChange;
import io.nop.db.migration.model.DropViewChange;
import io.nop.db.migration.model.EqlChange;
import io.nop.db.migration.model.LoadDataChange;
import io.nop.db.migration.model.InsertDataChange;
import io.nop.db.migration.model.RenameTableChange;
import io.nop.db.migration.model.SqlChange;
import io.nop.db.migration.model.SqlFileChange;
import io.nop.db.migration.model.UpdateDataChange;
import io.nop.db.migration.model.RollbackDefinition;
import io.nop.xlang.xdsl.DslModelParser;
import io.nop.xlang.xdsl.DslNodeLoader;
import io.nop.xlang.xdsl.XDslKeys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_TYPE;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_ELEMENT_NAME;
import static io.nop.db.migration.DbMigrationErrors.ARG_DECLARED_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ARG_DERIVED_VALUE;
import static io.nop.db.migration.DbMigrationErrors.ARG_IDENTITY_FIELD;
import static io.nop.db.migration.DbMigrationErrors.ARG_MIGRATION_PATH;
import static io.nop.db.migration.DbMigrationErrors.ARG_PRECONDITION_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_VERSION;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_DB_TYPE_FILTER_NESTED_CHANGE;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_EXECUTE_MARK_REMOVED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_IDENTITY_MISMATCH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_LEGACY_ELEMENT;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SQL_REASON_REQUIRED;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_TYPE_MISMATCH;

public class MigrationFileScanner {

    private static final Logger LOG = LoggerFactory.getLogger(MigrationFileScanner.class);

    private static final String SCHEMA_PATH = "/nop/schema/db-migration/migration.xdef";
    /**
     * Default suffix whitelist (design 02 §2.1). XML is parsed by the XDSL loader
     * directly; JSON/YAML are converted to the equivalent XNode first.
     */
    private static final List<String> MIGRATION_EXTENSIONS = Arrays.asList(
        ".migration.xml", ".migration.json", ".migration.yaml", ".migration.yml");
    private static final String XML_EXTENSION = ".migration.xml";
    /** Change tags that dbTypeFilter may wrap (design 02 §4.1); custom is the v1 alias. */
    private static final Set<String> ESCAPE_HATCH_CHANGE_TAGS =
        new HashSet<>(Arrays.asList("sql", "customChange", "custom", "script"));

    /**
     * 变更模型类 -> change type 的显式映射表。
     *
     * <p>背景：migration.xdef 的 changeset 以 xdef:bean-sub-type-prop="type" 声明多态，
     * 但强类型解析器 DslBeanModelParser 不使用 bean-sub-type-prop，XML 元素 tag 名
     * 不会写入 DbChangeModel.type 字段。解析后 type 恒为 null，MigrationEngine.executeChange
     * 会静默跳过所有变更并记 success=true。因此在 loadMigration 后按模型类回填 type。
     *
     * <p>tag 名与执行器 CHANGE_TYPE 常量不一致的三个数据变更必须走本映射表：
     * &lt;insert&gt; -> insertData、&lt;update&gt; -&gt; updateData、&lt;delete&gt; -&gt; deleteData
     * （XML tag 无 "Data" 后缀，执行器常量有）。其余 tag 与常量同名。
     *
     * <p>覆盖全部已注册执行器的变更类型，以及尚无执行器的 eql（必须回填 type，
     * 否则 MigrationEngine.executeChange 会在 type 为空时静默跳过，而不是响亮失败）。
     * 这要求全部变更模型类继承 DbChangeModel——migration.xdef 已在所有
     * 变更元素上声明 xdef:bean-extends-type，重新生成 _gen 模型类后 9 个原本只继承
     * AbstractComponentModel 的类（sql/alterColumn/createIndex 等）才能通过解析进入 changeset。
     */
    private static final Map<Class<?>, String> CHANGE_TYPE_BY_CLASS;

    static {
        Map<Class<?>, String> map = new HashMap<>();
        map.put(CreateTableChange.class, CreateTableExecutor.CHANGE_TYPE);
        map.put(DropTableChange.class, DropTableExecutor.CHANGE_TYPE);
        map.put(RenameTableChange.class, RenameTableExecutor.CHANGE_TYPE);
        map.put(io.nop.db.migration.model.RenameColumnChange.class,
            io.nop.db.migration.executor.RenameColumnExecutor.CHANGE_TYPE);
        map.put(AddColumnChange.class, AddColumnExecutor.CHANGE_TYPE);
        map.put(DropColumnChange.class, DropColumnExecutor.CHANGE_TYPE);
        map.put(AlterColumnChange.class, AlterColumnExecutor.CHANGE_TYPE);
        map.put(CreateIndexChange.class, CreateIndexExecutor.CHANGE_TYPE);
        map.put(DropIndexChange.class, DropIndexExecutor.CHANGE_TYPE);
        map.put(CreateViewChange.class, CreateViewExecutor.CHANGE_TYPE);
        map.put(DropViewChange.class, DropViewExecutor.CHANGE_TYPE);
        map.put(SqlChange.class, SqlExecutor.CHANGE_TYPE);
        map.put(InsertDataChange.class, InsertDataExecutor.CHANGE_TYPE);
        map.put(UpdateDataChange.class, UpdateDataExecutor.CHANGE_TYPE);
        map.put(DeleteDataChange.class, DeleteDataExecutor.CHANGE_TYPE);
        map.put(CustomChange.class, CustomChangeExecutor.CHANGE_TYPE);
        map.put(DbTypeFilterChange.class, ChangeTypes.DB_TYPE_FILTER);
        map.put(EqlChange.class, EqlChange.CHANGE_TYPE);
        map.put(LoadDataChange.class, ChangeTypes.LOAD_DATA);
        map.put(SqlFileChange.class, ChangeTypes.SQL_FILE);
        CHANGE_TYPE_BY_CLASS = Collections.unmodifiableMap(map);
    }

    public List<DbMigrationModel> scan(List<String> paths) {
        return scan(paths, MigrationParseMode.STRICT);
    }

    public List<DbMigrationModel> scan(List<String> paths, MigrationParseMode mode) {
        List<DbMigrationModel> migrations = new ArrayList<>();

        if (paths == null || paths.isEmpty()) {
            return migrations;
        }

        for (String basePath : paths) {
            List<DbMigrationModel> found = scanDirectory(basePath, mode);
            migrations.addAll(found);
        }

        return migrations;
    }

    /**
     * Scans one location with its own parse mode. The per-location entry configuration
     * (D13) calls it once per location instead of scanning all locations with one global
     * mode.
     */
    public List<DbMigrationModel> scan(String path, MigrationParseMode mode) {
        return scan(Collections.singletonList(path), mode);
    }

    protected List<DbMigrationModel> scanDirectory(String basePath) {
        return scanDirectory(basePath, MigrationParseMode.STRICT);
    }

    protected List<DbMigrationModel> scanDirectory(String basePath, MigrationParseMode mode) {
        List<DbMigrationModel> migrations = new ArrayList<>();

        List<? extends IResource> resources = VirtualFileSystem.instance().getChildren(basePath);

        if (resources == null || resources.isEmpty()) {
            return migrations;
        }

        for (IResource resource : resources) {
            if (migrationSuffix(resource.getName()) != null) {
                DbMigrationModel model = loadMigration(resource, mode);
                if (model != null) {
                    migrations.add(model);
                }
            }
        }

        return migrations;
    }

    protected DbMigrationModel loadMigration(IResource resource) {
        return loadMigration(resource, MigrationParseMode.STRICT);
    }

    protected DbMigrationModel loadMigration(IResource resource, MigrationParseMode mode) {
        // Load and merge the raw XNode without xdef validation first: the precheck must run
        // before the schema rejects removed/legacy elements with a generic error.
        XNode rawNode = loadRawNode(resource);
        XNode node = DslNodeLoader.INSTANCE.processDslNode(rawNode.cloneInstance(), SCHEMA_PATH,
            IResourceDslNodeLoader.ResolvePhase.merged);
        // The merge pass marks the node as validated even though only x:extends was
        // expanded. The typed parse below must still run full xdef validation (key-attr
        // uniqueness, enum domains, mandatory attributes), so drop the marker.
        node.removeAttr(XDslKeys.of(node).VALIDATED);
        List<String> legacyWarnings = precheck(node, mode, resource.getPath());
        checkDeclaredType(node, resource);
        checkIdentity(node, resource);
        normalizePreconditions(node, resource);

        DbMigrationModel model = parseMigration(node);
        MigrationModelValidator.validate(model);
        if (!legacyWarnings.isEmpty()) {
            model.setLegacyWarnings(legacyWarnings);
            LOG.warn("nop.db.migration.legacy-elements: path={}, warnings={}", resource.getPath(), legacyWarnings);
        }
        backfillChangeTypes(model);
        return model;
    }

    private XNode loadRawNode(IResource resource) {
        if (isXml(resource)) {
            return DslNodeLoader.INSTANCE.loadDslNodeFromResource(resource, SCHEMA_PATH,
                IResourceDslNodeLoader.ResolvePhase.raw);
        }
        return toXNode(resource);
    }

    /**
     * Parses the already merged XNode. The XNode is the entry point for the raw-stage
     * normalization below (block-level {@code onFail}, {@code expect} spelling), which
     * must be visible to the typed parser and to the xdef validation that follows.
     */
    private DbMigrationModel parseMigration(XNode node) {
        return (DbMigrationModel) new DslModelParser(SCHEMA_PATH).parseFromNode(node);
    }

    /**
     * Raw-XNode-stage normalization of the precondition block (design 02 §八, D1/D5):
     * <ul>
     *   <li>a block-level {@code onFail} on {@code <preconditions>} is not part of the
     *       List-shaped typed model: it is consumed here and synthesized into a single
     *       root {@code and} node carrying the action. The reserved id keeps the
     *       identity of the synthesized node unambiguous. No block-level onFail means
     *       no synthesized node.</li>
     *   <li>{@code expect="exists|notExists"} is normalized to the enum spelling;
     *       an absent attribute stays absent (null), so the checksum projection does
     *       not change for existing files.</li>
     * </ul>
     */
    private void normalizePreconditions(XNode root, IResource resource) {
        XNode preconditions = root.childByTag("preconditions");
        if (preconditions == null) {
            return;
        }

        String version = root.attrText("version");
        String blockOnFail = preconditions.attrText("onFail");
        if (blockOnFail != null) {
            preconditions.removeAttr("onFail");
            String action = blockOnFail.trim();
            if (action.isEmpty()) {
                throw invalidPrecondition(version, MigrationModelValidator.ROOT_PRECONDITION_ID,
                    "block-level onFail must not be empty");
            }

            List<XNode> children = new ArrayList<>();
            for (XNode child : preconditions.getChildren()) {
                if (child.isElementNode()) {
                    children.add(child);
                }
            }
            if (children.isEmpty()) {
                throw invalidPrecondition(version, MigrationModelValidator.ROOT_PRECONDITION_ID,
                    "block-level onFail requires at least one precondition");
            }

            XNode rootAnd = XNode.make("and");
            rootAnd.setAttr("id", MigrationModelValidator.ROOT_PRECONDITION_ID);
            rootAnd.setAttr("onFail", action);
            for (XNode child : children) {
                child.detach();
                rootAnd.appendChild(child);
            }
            preconditions.appendChild(rootAnd);
            LOG.debug("nop.db.migration.preconditions.block-on-fail: path={}, onFail={}, children={}",
                resource.getPath(), action, children.size());
        }

        normalizeExpect(preconditions);
    }

    /**
     * Normalizes the two historical spellings of {@code expect}. Any other value is left
     * untouched so the xdef enum parser rejects it as a typed error; null stays null.
     */
    private void normalizeExpect(XNode node) {
        for (XNode child : node.getChildren()) {
            if (!child.isElementNode()) {
                continue;
            }
            String expect = child.attrText("expect");
            if ("exists".equals(expect)) {
                child.setAttr("expect", "EXISTS");
            } else if ("notExists".equals(expect)) {
                child.setAttr("expect", "NOT_EXISTS");
            }
            normalizeExpect(child);
        }
    }

    private static NopException invalidPrecondition(String version, String id, String detail) {
        return new NopException(ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID)
            .param(ARG_VERSION, version)
            .param(ARG_PRECONDITION_ID, id)
            .param(ARG_DETAIL, detail);
    }

    private static boolean isXml(IResource resource) {
        return resource.getName().endsWith(XML_EXTENSION);
    }

    /**
     * JSON/YAML resources are parsed by {@link JsonTool} (format selected by the
     * file extension) and converted to the standard XNode form.
     */
    private static XNode toXNode(IResource resource) {
        Object json = JsonTool.parseBeanFromResource(resource);
        XNode node = StdJsonToXNodeTransformer.INSTANCE.transformToXNode(json);
        if (node != null) {
            node.setLocation(io.nop.api.core.util.SourceLocation.fromPath(resource.getPath()));
        }
        return node;
    }

    private static String migrationSuffix(String fileName) {
        for (String suffix : MIGRATION_EXTENSIONS) {
            if (fileName.endsWith(suffix)) {
                return suffix;
            }
        }
        return null;
    }

    private static String migrationStem(String fileName) {
        String suffix = migrationSuffix(fileName);
        return suffix == null ? null : fileName.substring(0, fileName.length() - suffix.length());
    }

    /**
     * Validates the raw (merged) XNode before it is mapped to the typed model.
     *
     * <p>This must run before model mapping because a removed element (executeMark) would
     * otherwise fail with a generic parse error, and because {@code <custom>} and
     * {@code <customChange>} map to the same model class, so the alias cannot be told
     * apart afterwards.
     *
     * @return legacy compatibility warnings (empty in strict mode)
     */
    private List<String> precheck(XNode root, MigrationParseMode mode, String path) {
        String version = root.attrText("version");
        List<String> warnings = new ArrayList<>();
        precheckNode(root, mode, path, version, warnings, false);
        return warnings;
    }

    private void precheckNode(XNode node, MigrationParseMode mode, String path, String version,
                              List<String> warnings, boolean insideSqlDbSpecific) {
        String tag = node.getTagName();

        if ("executeMark".equals(tag)) {
            throw new NopException(ERR_DB_MIGRATION_EXECUTE_MARK_REMOVED)
                .param(ARG_VERSION, version)
                .param(ARG_MIGRATION_PATH, path);
        }

        if ("selectSql".equals(tag) || "custom".equals(tag)) {
            legacy(mode, path, version, tag, warnings);
        }

        if (node.getAttr("defaultValue") != null) {
            legacy(mode, path, version, "defaultValue", warnings);
        }
        if (node.getAttr("newDefaultValue") != null) {
            legacy(mode, path, version, "newDefaultValue", warnings);
        }

        // <dbSpecific><sql dbType="..."> is a dialect fragment of a sql change, not a
        // change itself: it has no reason attribute and must not be required to have one.
        if ("sql".equals(tag) && !insideSqlDbSpecific && StringHelper.isBlank(node.attrText("reason"))) {
            if (mode == MigrationParseMode.STRICT) {
                throw new NopException(ERR_DB_MIGRATION_SQL_REASON_REQUIRED)
                    .param(ARG_CHANGE_ID, node.attrText("id"))
                    .param(ARG_VERSION, version);
            }
            warnings.add("sql without reason at " + version + " (" + path + ")");
        }

        if ("dbTypeFilter".equals(tag)) {
            XNode changes = node.childByTag("changes");
            if (changes != null) {
                java.util.Iterator<XNode> it = changes.childIterator();
                while (it.hasNext()) {
                    XNode child = it.next();
                    if (!child.isElementNode()) {
                        continue;
                    }
                    String childTag = child.getTagName();
                    if (!ESCAPE_HATCH_CHANGE_TAGS.contains(childTag)) {
                        throw new NopException(ERR_DB_MIGRATION_DB_TYPE_FILTER_NESTED_CHANGE)
                            .param(ARG_CHANGE_TYPE, childTag)
                            .param(ARG_CHANGE_ID, child.attrText("id"));
                    }
                }
            }
        }

        java.util.Iterator<XNode> it = node.childIterator();
        while (it.hasNext()) {
            XNode child = it.next();
            if (child.isElementNode()) {
                precheckNode(child, mode, path, version, warnings, "dbSpecific".equals(tag));
            }
        }
    }

    private void legacy(MigrationParseMode mode, String path, String version, String element,
                        List<String> warnings) {
        if (mode == MigrationParseMode.STRICT) {
            throw new NopException(ERR_DB_MIGRATION_LEGACY_ELEMENT)
                .param(ARG_VERSION, version)
                .param(ARG_ELEMENT_NAME, element)
                .param(ARG_MIGRATION_PATH, path);
        }
        warnings.add(element + " at " + version + " (" + path + ")");
    }

    /**
     * A user-declared {@code type} is ignored but must not contradict the file name
     * (design 02 §3/§10). Applies to both parse modes.
     */
    private void checkDeclaredType(XNode node, IResource resource) {
        String declared = node.attrText("type");
        if (declared == null || declared.trim().isEmpty()) {
            return;
        }
        String derived = resource.getName().startsWith("R__") ? "repeatable" : "versioned";
        if (!derived.equalsIgnoreCase(declared.trim())) {
            throw new NopException(ERR_DB_MIGRATION_TYPE_MISMATCH)
                .param(ARG_VERSION, node.attrText("version"))
                .param("declaredType", declared)
                .param("derivedType", derived);
        }
    }

    /**
     * Identity consistency (design 02 §2.1): the file name is the identity
     * source, so a declared identity attribute must not contradict it.
     *
     * <p>Only the attribute that actually carries the identity is checked:
     * <ul>
     *   <li>versioned migration ({@code V<version>__...}): {@code version};</li>
     *   <li>repeatable migration ({@code R__<description>}): {@code description},
     *       because its ledger identity is the stable {@code R__<description>} key
     *       (design 01 §6.1), plus a declared {@code version} when it is written
     *       in that identity form.</li>
     * </ul>
     * The {@code description} of a versioned migration is metadata, not identity,
     * so it may differ from the file name slug.</p>
     */
    private void checkIdentity(XNode node, IResource resource) {
        String stem = migrationStem(resource.getName());
        if (stem == null) {
            return;
        }

        if (stem.startsWith("R__")) {
            String derivedDescription = stem.substring("R__".length());
            String declaredDescription = trimToNull(node.attrText("description"));
            if (declaredDescription != null && !derivedDescription.equals(declaredDescription)) {
                throw identityMismatch(resource, "description", declaredDescription, derivedDescription);
            }
            String declaredVersion = trimToNull(node.attrText("version"));
            if (declaredVersion != null && !stem.equals(declaredVersion)) {
                throw identityMismatch(resource, "version", declaredVersion, stem);
            }
            return;
        }

        int sep = stem.indexOf("__");
        if (sep > 1 && (stem.charAt(0) == 'V' || stem.charAt(0) == 'v')) {
            String derivedVersion = stem.substring(1, sep);
            String declaredVersion = trimToNull(node.attrText("version"));
            if (declaredVersion != null && !derivedVersion.equals(declaredVersion)) {
                throw identityMismatch(resource, "version", declaredVersion, derivedVersion);
            }
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static NopException identityMismatch(IResource resource, String field,
                                                 String declared, String derived) {
        return new NopException(ERR_DB_MIGRATION_IDENTITY_MISMATCH)
            .param(ARG_MIGRATION_PATH, resource.getPath())
            .param(ARG_IDENTITY_FIELD, field)
            .param(ARG_DECLARED_VALUE, declared)
            .param(ARG_DERIVED_VALUE, derived);
    }

    protected void backfillChangeTypes(DbMigrationModel model) {
        if (model == null) {
            return;
        }
        backfillChangeList(model.getChangeset());
        RollbackDefinition rollback = model.getRollback();
        if (rollback != null) {
            backfillChangeList(rollback.getChanges());
        }
    }

    /**
     * 以 Object 视角遍历变更列表：dbTypeFilter 的嵌套变更也要回填 type，
     * 而 DbTypeFilterChange 与其他变更类一样仅在按新 xdef 重新生成 _gen
     * 模型后才继承 DbChangeModel，用统一的对象遍历可同时兼容两种类层次。
     */
    private void backfillChangeList(List<?> changes) {
        if (changes == null) {
            return;
        }
        for (Object change : changes) {
            if (change instanceof DbChangeModel) {
                backfillChangeType((DbChangeModel) change);
            }
            // dbTypeFilter dispatches its nested changes through the type
            // field too, so the nested list needs the same backfill
            if (change instanceof DbTypeFilterChange) {
                backfillChangeList(((DbTypeFilterChange) change).getChanges());
            }
        }
    }

    private void backfillChangeType(DbChangeModel change) {
        if (change == null || change.getType() != null) {
            return;
        }
        String changeType = CHANGE_TYPE_BY_CLASS.get(change.getClass());
        if (changeType != null) {
            change.setType(changeType);
        }
    }
}
