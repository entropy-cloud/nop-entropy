package io.nop.code.cli;

import static io.nop.code.cli.NopCodeCliErrors.ERR_CLI_INVALID_PATH;
import static io.nop.code.cli.NopCodeCliErrors.ERR_CLI_PROJECT_NOT_DIRECTORY;
import static io.nop.code.cli.NopCodeCliErrors.ERR_CLI_PROJECT_NOT_FOUND;

import io.nop.api.core.exceptions.ErrorCode;
import io.nop.api.core.exceptions.NopException;
import io.nop.code.service.api.ICodeIndexService;
import io.nop.core.lang.json.JsonTool;
import picocli.CommandLine;
import picocli.CommandLine.Model.CommandSpec;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

import static io.nop.code.cli.NopCodeCliErrors.ERR_CLI_INVALID_INDEX_ID;
import static io.nop.code.service.NopCodeErrors.ARG_INDEX_ID;
import static io.nop.code.service.NopCodeErrors.ERR_CODE_INDEX_NOT_FOUND;

/**
 * Shared command contract: stdout discipline (exactly one payload document plus one newline), the
 * indexId format check and the CLI-side index existence check. Diagnostics never go through here.
 */
final class CliCommandSupport {
    private CliCommandSupport() {
    }


    /**
     * N12.1 (plan 42): 共享 project 目录解析/校验（IndexCommand 与 content 命令共用）。
     * 校验失败抛 usage ParameterException → exit 2（沿 CLI 约定）。
     */
    static Path resolveProjectPath(CommandSpec spec, String project) {
        if (project == null || project.trim().isEmpty()) {
            throw usage(spec, "Project directory is empty", ERR_CLI_PROJECT_NOT_FOUND);
        }
        Path raw;
        try {
            raw = Path.of(project).toAbsolutePath().normalize();
        } catch (java.nio.file.InvalidPathException e) {
            throw new NopException(NopCodeCliErrors.ERR_CLI_INVALID_PATH, e)
                    .param("path", project);
        }
        if (!java.nio.file.Files.exists(raw)) {
            throw usage(spec, "Project directory does not exist: " + raw, ERR_CLI_PROJECT_NOT_FOUND);
        }
        if (!java.nio.file.Files.isDirectory(raw)) {
            throw usage(spec, "Project path is not a directory: " + raw, ERR_CLI_PROJECT_NOT_DIRECTORY);
        }
        if (!java.nio.file.Files.isReadable(raw)) {
            throw usage(spec, "Project directory is not readable: " + raw, ERR_CLI_PROJECT_NOT_FOUND);
        }
        try {
            return raw.toRealPath();
        } catch (java.io.IOException e) {
            throw usage(spec, "Project directory cannot be resolved: " + raw, ERR_CLI_PROJECT_NOT_FOUND);
        }
    }

    static void writePayload(CommandSpec spec, Object payload) {
        PrintWriter out = spec.commandLine().getOut();
        out.println(payload == null ? "null" : JsonTool.stringify(payload));
        out.flush();
    }

    /** Writes an already-serialized document verbatim, followed by exactly one newline. */
    static void writeRawLine(CommandSpec spec, String document) {
        PrintWriter out = spec.commandLine().getOut();
        out.print(document);
        out.print('\n');
        out.flush();
    }

    /**
     * Writes a service document as exactly one payload document plus one newline: trailing line
     * breaks are removed first, the document body is never rewritten (design §3.4).
     */
    static void writeDocumentLine(CommandSpec spec, String document) {
        PrintWriter out = spec.commandLine().getOut();
        out.print(stripTrailingNewlines(document));
        out.print('\n');
        out.flush();
    }

    static String stripTrailingNewlines(String document) {
        int end = document.length();
        while (end > 0) {
            char c = document.charAt(end - 1);
            if (c != '\n' && c != '\r') {
                break;
            }
            end--;
        }
        return document.substring(0, end);
    }

    /**
     * Shared {@code --out} writer (design §3.6): refuses an existing target without {@code --force},
     * writes through a same-directory temporary file and an atomic move, and never leaves a
     * half-written file behind.
     */
    static void writeOutputFile(Path target, byte[] bytes, boolean force) {
        if (Files.exists(target) && !force) {
            throw new NopException(NopCodeCliErrors.ERR_CLI_OUTPUT_EXISTS).param("path", target);
        }
        Path parent = target.getParent();
        if (parent == null || !Files.isDirectory(parent) || !Files.isWritable(parent)) {
            throw new NopException(NopCodeCliErrors.ERR_CLI_OUTPUT_NOT_WRITABLE).param("path", target);
        }
        Path temp = null;
        try {
            temp = Files.createTempFile(parent, target.getFileName() + ".", ".tmp");
            Files.write(temp, bytes);
            try {
                moveReplace(temp, target, force);
            } catch (NopException e) {
                // 非 force 竞态下目标已出现：同样回收临时文件
                deleteTemp(temp, e);
                throw e;
            }
            temp = null;
        } catch (IOException e) {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException cleanup) {
                    e.addSuppressed(cleanup);
                }
            }
            throw new NopException(NopCodeCliErrors.ERR_CLI_OUTPUT_NOT_WRITABLE, e).param("path", target);
        }
    }

    private static void deleteTemp(Path temp, Exception e) {
        if (temp == null)
            return;
        try {
            Files.deleteIfExists(temp);
        } catch (IOException cleanup) {
            e.addSuppressed(cleanup);
        }
    }

    /**
     * 目标替换：force 走原子替换（REPLACE_EXISTING + ATOMIC_MOVE）；非 force 不带
     * ATOMIC_MOVE——标准 move 语义下目标已存在即 {@code FileAlreadyExistsException}，
     * 消除「存在性检查 → move」窗口内既有文件被静默覆盖的 TOCTOU 缺口。
     */
    static void moveReplace(Path temp, Path target, boolean force) throws IOException {
        if (force) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return;
        }
        try {
            Files.move(temp, target);
        } catch (FileAlreadyExistsException e) {
            throw new NopException(NopCodeCliErrors.ERR_CLI_OUTPUT_EXISTS).param("path", target);
        }
    }

    static CommandLine.ParameterException usage(CommandSpec spec, String message) {
        return new CommandLine.ParameterException(spec.commandLine(), message);
    }

    /**
     * Usage error carrying the contract error-code string as a diagnostic field. The code never
     * participates in exit-code computation (design §3.4): the exception type fixes the code at 2.
     */
    static CommandLine.ParameterException usage(CommandSpec spec, String message, ErrorCode code) {
        return new CommandLine.ParameterException(spec.commandLine(),
                message + " (code=" + code.getErrorCode() + ")");
    }

    static String requireValidIndexId(CommandSpec spec, String indexId) {
        if (!IndexIdSupport.isValid(indexId)) {
            throw usage(spec, "Invalid index id: '" + indexId
                            + "' (expected ^[A-Za-z0-9][A-Za-z0-9_-]{0,35}$ and not a Windows reserved device name)",
                    ERR_CLI_INVALID_INDEX_ID);
        }
        return indexId;
    }

    /** The service does not check existence; the CLI does it before read/delete commands (design §3.3). */
    static void requireIndexExists(ICodeIndexService service, String indexId) {
        List<String> ids = service.getIndexIds();
        if (ids == null || !ids.contains(indexId)) {
            throw new NopException(ERR_CODE_INDEX_NOT_FOUND).param(ARG_INDEX_ID, indexId);
        }
    }

    static String oneLine(Throwable error) {
        String message = error.getMessage();
        String text = message == null || message.isEmpty() ? error.getClass().getName() : message;
        return text.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ');
    }
}
