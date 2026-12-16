/*
 * Copyright (c) 2017-2024 Nop Platform. All rights reserved.
 * Author: canonical_entropy@163.com
 * Blog:   https://www.zhihu.com/people/canonical-entropy
 * Gitee:  https://gitee.com/entropy-cloud/nop-entropy
 * Github: https://github.com/entropy-cloud/nop-entropy
 */
package io.nop.stream.flow.maintain;

import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL;
import static io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_ARG;

import io.nop.stream.core.exceptions.StreamException;

/**
 * MAINT-CLI-C fix (2026-12-01 audit, plan 2597 Phase 4): the DSL-side
 * maintenance entry. The conf-validate / dry-run / lint / sample subcommands
 * validate XDSL stream models — they belong to the module that owns the
 * validators ({@code nop-stream-flow}), not the execution runtime. The
 * previous placement inside {@code nop-stream-runtime} forced a compile-time
 * runtime→flow reverse dependency (audit finding 01-01) that dragged flow,
 * cep, guava and the XLang toolchain into every runtime-only deployment.
 *
 * <p>Runtime-side maintenance (reset-state / reshard) remains on
 * {@code io.nop.stream.runtime.maintain.StreamFlowMaintenanceMain}.
 *
 * <pre>
 *   conf-validate file=&lt;path&gt; [--connect]
 *   dry-run file=&lt;path&gt;          (equivalent to conf-validate --connect)
 *   lint file=&lt;path&gt; [--connect]
 *   sample file=&lt;path&gt; ...
 * </pre>
 *
 * <p>Fail-fast with a non-zero exit code and a stderr message on invalid
 * arguments or failed preconditions (no silent success).
 */
public final class StreamFlowMaintenanceMain {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(StreamFlowMaintenanceMain.class);

    private StreamFlowMaintenanceMain() {
    }

    public static void main(String[] args) {
        if (args.length == 0) {
            System.err.println(usage());
            System.exit(2);
            return;
        }
        try {
            switch (args[0]) {
                case "conf-validate":
                    runConfValidate(java.util.Arrays.asList(args).subList(1, args.length), false);
                    break;
                case "dry-run":
                    runConfValidate(java.util.Arrays.asList(args).subList(1, args.length), true);
                    break;
                case "lint":
                    System.exit(StreamLintCommand.run(
                            java.util.Arrays.asList(args).subList(1, args.length)));
                    break;
                case "sample":
                    System.exit(StreamSampleCommand.run(
                            java.util.Arrays.asList(args).subList(1, args.length)));
                    break;
                default:
                    System.err.println("Unknown subcommand: " + args[0]);
                    System.err.println(usage());
                    System.exit(2);
            }
        } catch (Exception e) {
            System.err.println("stream-flow-maintenance failed:");
            LOG.error("stream flow maintenance failed", e);
            System.exit(1);
        }
    }

    private static void runConfValidate(java.util.List<String> argList, boolean connect) {
        java.util.List<String> effective = new java.util.ArrayList<>(argList);
        if (connect && !effective.contains("--connect")) {
            effective.add("--connect");
        }
        System.exit(StreamConfValidateCommand.run(effective, null));
    }

    static String usage() {
        return """
                usage: <mainClass> <subcommand> [args]
                  conf-validate file=<path> [--connect]   pre-submit hard validation (exit 0 pass / 1 fail / 2 usage)
                  dry-run file=<path>                     conf-validate --connect
                  lint file=<path> [--connect]            best-practice pre-check
                  sample file=<path> ...                  sample data probing

                exit codes: 0 = passed, 1 = validation failed, 2 = usage error
                  lint: 0 = no failed finding, 1 = failed finding, 2 = usage error; see command help for details""";
    }
}
