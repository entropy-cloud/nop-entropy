package io.nop.db.migration.core;

import io.nop.api.core.exceptions.NopException;
import io.nop.api.core.util.SourceLocation;
import io.nop.commons.util.StringHelper;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.db.migration.api.MigrationFileFingerprint;
import io.nop.db.migration.model.DbChangeModel;

import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static io.nop.db.migration.DbMigrationErrors.ARG_CHANGE_ID;
import static io.nop.db.migration.DbMigrationErrors.ARG_DETAIL;
import static io.nop.db.migration.DbMigrationErrors.ARG_FILE_PATH;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SOURCE_FILE_NOT_FOUND;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SOURCE_FILE_PATH_INVALID;
import static io.nop.db.migration.DbMigrationErrors.ERR_DB_MIGRATION_SOURCE_FILE_READ_FAILED;

/**
 * Resolves external source file references of a migration change inside the Nop VFS
 * resource space (v3 WI1/WI2/WI3).
 *
 * <p>Only normalised relative VFS paths are accepted: absolute paths, URL schemes,
 * backslashes, empty/dot segments and {@code ..} are rejected. With
 * {@code relativeToMigrationFile=true} the base is the directory of the migration XML
 * that contains the change; otherwise the VFS root is the base. When the context
 * declares migration locations, the resolved path must also lie under one of them.</p>
 */
public final class MigrationResourceResolver {

    private MigrationResourceResolver() {
    }

    public static String resolvePath(DbChangeModel change, MigrationContext context, String path,
                                     boolean relativeToMigrationFile) {
        String changeId = change == null ? null : change.getId();
        if (StringHelper.isBlank(path)) {
            throw invalid(changeId, path, "the source file path is blank");
        }
        if (path.startsWith("/")) {
            throw invalid(changeId, path, "an absolute path is not allowed");
        }
        if (path.indexOf('\\') >= 0) {
            throw invalid(changeId, path, "backslashes are not allowed");
        }
        if (path.indexOf(':') >= 0) {
            throw invalid(changeId, path, "a URL scheme is not allowed");
        }
        for (int i = 0; i < path.length(); i++) {
            if (path.charAt(i) < 0x20) {
                throw invalid(changeId, path, "control characters are not allowed");
            }
        }
        String[] segments = path.split("/", -1);
        for (String segment : segments) {
            if (segment.isEmpty()) {
                throw invalid(changeId, path, "empty path segments are not allowed");
            }
            if (".".equals(segment) || "..".equals(segment)) {
                throw invalid(changeId, path, "dot segments are not allowed");
            }
        }
        String base;
        if (relativeToMigrationFile) {
            base = migrationFileDirectory(change, changeId);
        } else {
            base = "/";
        }
        String resolved = "/".equals(base) ? "/" + path : base + "/" + path;

        List<String> roots = migrationLocationRoots(context);
        if (!roots.isEmpty() && !isUnderAnyRoot(resolved, roots)) {
            throw invalid(changeId, path, "the resolved path is outside the configured migration resource space");
        }
        return resolved;
    }

    private static String migrationFileDirectory(DbChangeModel change, String changeId) {
        SourceLocation location = change == null ? null : change.getLocation();
        String path = location == null ? null : location.getPath();
        if (StringHelper.isBlank(path)) {
            throw invalid(changeId, "", "relativeToMigrationFile requires a migration source location");
        }
        int slash = path.lastIndexOf('/');
        return slash <= 0 ? "/" : path.substring(0, slash);
    }

    private static List<String> migrationLocationRoots(MigrationContext context) {
        List<String> roots = new ArrayList<>();
        if (context == null || context.getMigrationPaths() == null) {
            return roots;
        }
        for (String location : context.getMigrationPaths()) {
            if (StringHelper.isBlank(location)) {
                continue;
            }
            String root = location;
            while (root.length() > 1 && root.endsWith("/")) {
                root = root.substring(0, root.length() - 1);
            }
            roots.add(root);
        }
        return roots;
    }

    private static boolean isUnderAnyRoot(String resolved, List<String> roots) {
        for (String root : roots) {
            if ("/".equals(root) || resolved.startsWith(root + "/")) {
                return true;
            }
        }
        return false;
    }

    public static IResource requireResource(String resolvedPath, String changeId) {
        IResource resource;
        try {
            resource = VirtualFileSystem.instance().getResource(resolvedPath, true);
        } catch (RuntimeException e) {
            throw new NopException(ERR_DB_MIGRATION_SOURCE_FILE_PATH_INVALID, e)
                    .param(ARG_FILE_PATH, resolvedPath).param(ARG_CHANGE_ID, changeId)
                    .param(ARG_DETAIL, "the path is not a valid virtual file system path");
        }
        if (resource == null || !resource.exists()) {
            throw new NopException(ERR_DB_MIGRATION_SOURCE_FILE_NOT_FOUND)
                    .param(ARG_FILE_PATH, resolvedPath).param(ARG_CHANGE_ID, changeId);
        }
        if (resource.isDirectory()) {
            throw invalid(changeId, resolvedPath, "the source path is a directory, not a file");
        }
        return resource;
    }

    public static String sha256Hex(IResource resource, String changeId) {
        try (InputStream in = resource.getInputStream()) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        } catch (java.io.IOException e) {
            throw new NopException(ERR_DB_MIGRATION_SOURCE_FILE_READ_FAILED, e)
                    .param(ARG_FILE_PATH, resource.getPath()).param(ARG_CHANGE_ID, changeId)
                    .param(ARG_DETAIL, e.getClass().getSimpleName());
        }
    }

    public static long byteCount(IResource resource, String changeId) {
        try (InputStream in = resource.getInputStream()) {
            byte[] buffer = new byte[8192];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) >= 0) {
                total += read;
            }
            return total;
        } catch (java.io.IOException e) {
            throw new NopException(ERR_DB_MIGRATION_SOURCE_FILE_READ_FAILED, e)
                    .param(ARG_FILE_PATH, resource.getPath()).param(ARG_CHANGE_ID, changeId)
                    .param(ARG_DETAIL, e.getClass().getSimpleName());
        }
    }

    public static MigrationFileFingerprint fingerprint(IResource resource, String changeId, long rowCount) {
        return new MigrationFileFingerprint(MigrationFileFingerprint.ALGORITHM_SHA256,
                sha256Hex(resource, changeId), rowCount, byteCount(resource, changeId));
    }

    private static NopException invalid(String changeId, String path, String detail) {
        return new NopException(ERR_DB_MIGRATION_SOURCE_FILE_PATH_INVALID)
                .param(ARG_FILE_PATH, path).param(ARG_CHANGE_ID, changeId).param(ARG_DETAIL, detail);
    }
}
