/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://github.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.flow.maintain;

import io.nop.api.core.exceptions.NopException;
import io.nop.core.resource.IResource;
import io.nop.core.resource.VirtualFileSystem;
import io.nop.core.resource.impl.FileResource;
import io.nop.stream.core.exceptions.StreamException;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;

/**
 * Shared argument parsing / resource resolution for the stream-flow maintenance
 * CLI commands (lint, conf-validate) — one implementation, no per-command drift.
 */
final class StreamMaintainCli {
    private StreamMaintainCli() {
    }

    /**
     * Parses {@code key=value} args plus the {@code --connect} flag and requires a
     * non-blank {@code file=} value.
     */
    static String parseFileArg(List<String> args, String command) {
        Map<String, String> kv = new LinkedHashMap<>();
        for (String arg : args) {
            if ("--connect".equals(arg)) {
                continue;
            }
            int eq = arg.indexOf('=');
            if (eq <= 0) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                        "Malformed argument (expected key=value or --connect): " + arg);
            }
            kv.put(arg.substring(0, eq), arg.substring(eq + 1));
        }
        String file = kv.get("file");
        if (file == null || file.isBlank()) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "Missing required argument 'file' for " + command);
        }
        return file;
    }

    /**
     * VFS-first resolution with a local-file fallback (a bare CLI JVM may have no
     * VFS mounted; an absolute local path also starts with '/').
     */
    static IResource resolveResource(String file) {
        if (file.startsWith("/")) {
            try {
                IResource resource = VirtualFileSystem.instance().getResource(file);
                if (resource.exists()) {
                    return resource;
                }
            } catch (NopException e) {
                // VFS not initialized (bare CLI JVM): fall through to the local-file
                // interpretation instead of crashing — an absolute local path also
                // starts with '/'.
            }
        }
        java.nio.file.Path path = Paths.get(file);
        if (!Files.isRegularFile(path)) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL,
                    "Job definition not found (VFS or local file): " + file);
        }
        return new FileResource(path.toFile());
    }
}
