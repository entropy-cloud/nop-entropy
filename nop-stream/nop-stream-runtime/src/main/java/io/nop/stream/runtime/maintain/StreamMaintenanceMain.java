/**
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/canonical-entropy/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.runtime.maintain;

import io.nop.stream.core.exceptions.StreamException;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;
import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;

/**
 * Item 16 (P-REQ-10): the nop-stream maintenance tool entry family. Both
 * state-maintenance operations share ONE entry (Phase 1 decision —
 * convergence of the reset tool and the offline reshard tool, D-GAP §2.5
 * observation) with the same validate-first / act / report semantics:
 *
 * <pre>
 *   reset-state jobId=&lt;id&gt; checkpointBaseDir=&lt;dir&gt; sourceReplayable=true|false
 *   reshard oldSavepointPath=&lt;path&gt; oldMaxParallelism=&lt;n&gt; newMaxParallelism=&lt;m&gt; outputBaseDir=&lt;dir&gt;
 * </pre>
 *
 * <p>MAINT-CLI-C fix (2026-12-01 audit): the DSL-side subcommands (conf-validate /
 * dry-run / lint / sample) moved to
 * {@code io.nop.stream.flow.maintain.StreamFlowMaintenanceMain} — this entry now
 * carries only the runtime-state operations:
 *
 * <pre>
 *   reset-state ...
 * </pre>
 *
 * <p>Fail-fast with a non-zero exit code and a stderr message on invalid
 * arguments or failed preconditions (no silent success).
 */
public final class StreamMaintenanceMain {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(StreamMaintenanceMain.class);


    private StreamMaintenanceMain() {
    }

    public static void main(String[] args) {
        if (args.length == 0) {
            System.err.println(usage());
            System.exit(2);
            return;
        }
        try {
            switch (args[0]) {
                case "reset-state":
                    runReset(java.util.Arrays.asList(args).subList(1, args.length));
                    break;
                case "reshard":
                    runReshard(java.util.Arrays.asList(args).subList(1, args.length));
                    break;
                case "conf-validate":
                case "dry-run":
                case "lint":
                case "sample":
                    // MAINT-CLI-C fix (2026-12-01 audit): the DSL-side
                    // subcommands moved to nop-stream-flow's
                    // io.nop.stream.flow.maintain.StreamFlowMaintenanceMain —
                    // this entry no longer drags the flow dependency.
                    System.err.println("Subcommand '" + args[0]
                            + "' moved to io.nop.stream.flow.maintain.StreamFlowMaintenanceMain");
                    System.err.println(usage());
                    System.exit(2);
                    break;
                default:
                    System.err.println("Unknown subcommand: " + args[0]);
                    System.err.println(usage());
                    System.exit(2);
            }
        } catch (Exception e) {
            System.err.println("stream-maintenance failed:");
            LOG.error("stream maintenance failed", e);
            System.exit(1);
        }
    }

    private static void runReset(java.util.List<String> argList) {
        java.util.Map<String, String> kv = parseKeyValueArgs(argList);
        String jobId = require(kv, "jobId", "reset-state");
        String baseDir = require(kv, "checkpointBaseDir", "reset-state");
        String replayable = require(kv, "sourceReplayable", "reset-state");

        StreamStateResetTool.ResetResult result = StreamStateResetTool.reset(
                jobId, baseDir, Boolean.parseBoolean(replayable), null);
        System.out.println("reset-state OK: jobId=" + result.getJobId()
                + " deletedPath=" + result.getDeletedPath().toAbsolutePath()
                + " deletedCheckpoints=" + result.getDeletedCheckpoints());
    }

    private static void runReshard(java.util.List<String> argList) {
        java.util.Map<String, String> kv = parseKeyValueArgs(argList);
        String oldPath = require(kv, "oldSavepointPath", "reshard");
        int oldMaxP = Integer.parseInt(require(kv, "oldMaxParallelism", "reshard"));
        int newMaxP = Integer.parseInt(require(kv, "newMaxParallelism", "reshard"));
        String outDir = require(kv, "outputBaseDir", "reshard");

        io.nop.stream.runtime.checkpoint.reshard.ReshardMigrationResult result =
                io.nop.stream.runtime.checkpoint.reshard.MaxParallelismReshardMigration.migrate(
                        oldPath, oldMaxP, newMaxP, outDir);
        System.out.println("reshard OK: oldSavepointPath=" + result.getOldSavepointPath()
                + " newSavepointPath=" + result.getNewSavepointPath()
                + " oldMaxParallelism=" + result.getOldMaxParallelism()
                + " newMaxParallelism=" + result.getNewMaxParallelism()
                + " keyCountByState=" + result.getKeyCountByState());
    }

    private static java.util.Map<String, String> parseKeyValueArgs(java.util.List<String> args) {
        java.util.Map<String, String> kv = new java.util.LinkedHashMap<>();
        for (String arg : args) {
            int eq = arg.indexOf('=');
            if (eq <= 0) {
                throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL, "Malformed argument (expected key=value): " + arg);
            }
            kv.put(arg.substring(0, eq), arg.substring(eq + 1));
        }
        return kv;
    }

    private static String require(java.util.Map<String, String> kv, String key, String subcommand) {
        String value = kv.get(key);
        if (value == null || value.isBlank()) {
            throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL, "Missing required argument '" + key + "' for subcommand '"
                    + subcommand + "'");
        }
        return value;
    }

    public static String usage() {
        return "Usage: StreamMaintenanceMain <subcommand> key=value...\n"
                + "Subcommands:\n"
                + "  reset-state jobId=<id> checkpointBaseDir=<dir> sourceReplayable=true|false\n"
                + "      Clears the job's local checkpoint state (durable checkpoints + epoch\n"
                + "      manifests + source cursors) for a fresh re-run. Refuses to run when\n"
                + "      sourceReplayable=false or the state directory does not exist.\n"
                + "  reshard oldSavepointPath=<path> oldMaxParallelism=<n> newMaxParallelism=<m> outputBaseDir=<dir>\n"
                + "      Offline max-parallelism reshard of a savepoint (delegates to\n"
                + "      MaxParallelismReshardMigration).\n"
                + "  conf-validate file=<path> [--connect]\n"
                + "      Validates a stream job definition (XDSL) WITHOUT starting it: layer 1\n"
                + "      model parse (stream.xdef field-level) + layer 2 graph construction.\n"
                + "      --connect adds layer 3 connectivity probing (equivalent to dry-run).\n"
                + "      Exit code: 0 = passed, 1 = validation failed, 2 = usage error.\n"
                + "  dry-run file=<path>\n"
                + "      Pre-submit connectivity dry-run: conf-validate --connect.\n"
                + "  lint file=<path> [--connect]\n"
                + "      Model-aware best-practice lint (xdsl roadmap WI3): all unconsumed\n"
                + "      declarations reported at once (WARNING — the build stays authoritative)\n"
                + "      plus type/watermark/declarative-first hints, folding the conf-validate\n"
                + "      verdict into the same report. Exit code: 0 = no failed finding,\n"
                + "      1 = failed finding (incl. parse errors), 2 = usage error.\n"
                + "  sample type=<typeName> param=value... [limit=<n>]\n"
                + "      Connector-mode read-only data sampling (WI4): registry-resolved\n"
                + "      SOURCE endpoint; SampleableSource endpoints return real records,\n"
                + "      others answer an explicit SKIP. Param rules validated first;\n"
                + "      sensitive values masked. Exit code: 0 = sampled or SKIP,\n"
                + "      1 = validation failed, 2 = usage error.\n"
                + "      Probes each source/sink endpoint per connector family and reports\n"
                + "      per-family results; families without a probe contract are reported\n"
                + "      as explicit skip items (never silently passed).";
    }
}
