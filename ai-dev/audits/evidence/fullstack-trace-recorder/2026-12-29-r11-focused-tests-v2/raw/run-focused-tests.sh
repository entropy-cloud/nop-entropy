#!/usr/bin/env bash
set -u
cd /Volumes/data2/app/nop-entropy-wt/nop-entropy-master
out="${OUT:-_tmp/r11-final-tests}"
run() {
  name="$1"; shift
  printf 'RUN %s\n' "$name"
  "$@" > "$out/$name.json" 2> "$out/$name.err"
  rc=$?
  printf '%s\n' "$rc" > "$out/$name.exit"
  printf 'EXIT %s %s\n' "$name" "$rc"
}
run context-binder-closed-residue ~/nop-ib/bin/ib-run test --class nop-rpc-api:io.nop.rpc.api.TestContextBinderClosedResidue_C3_007_43 --json --no-cache
run context-binder-sync-throw ~/nop-ib/bin/ib-run test --class nop-rpc-api:io.nop.rpc.api.TestApiContextInterceptorSyncThrow --json --no-cache
run biz-runtime ~/nop-ib/bin/ib-run test --class nop-biz:io.nop.biz.impl.TestBizTouchSpanRuntime --json --no-cache
run jdbc-span ~/nop-ib/bin/ib-run test --class nop-dao:io.nop.dao.jdbc.TestJdbcSqlSpan --json --no-cache
run sql-log-fields ~/nop-ib/bin/ib-run test --class nop-dao:io.nop.dao.jdbc.TestSqlLogTraceFields --json --no-cache
run otel-propagation ~/nop-ib/bin/ib-run test --class nop-observability:io.nop.observability.trace.TestOtelTracePropagation --json --no-cache
run biz-decorator ~/nop-ib/bin/ib-run test --class nop-observability:io.nop.observability.trace.TestTraceBizActionDecorator --json --no-cache
run rpc-interceptor ~/nop-ib/bin/ib-run test --class nop-observability:io.nop.observability.trace.TestTraceRpcServiceOnGraphQLInterceptor --json --no-cache
run http-filter ~/nop-ib/bin/ib-run test --class nop-http-api:io.nop.http.api.server.TestW3CTracePropagationFilter --json --no-cache
run graphql-scope ~/nop-ib/bin/ib-run test --class nop-graphql-core:io.nop.graphql.core.web.TestGraphQLWebServiceTraceScope --json --no-cache
run recorder-module ~/nop-ib/bin/ib-run test --paths nop-dev-tools/nop-devtools-recorder/src/test/java/io/nop/devtools/recorder/TestRecordingFullChainE2E.java --json --no-cache
run cors-contract ~/nop-ib/bin/ib-run test --class nop-devtools-gateway:io.nop.devtools.gateway.cors.TestDevToolsCorsContract --json --no-cache
run logback-template ~/nop-ib/bin/ib-run test --class nop-log-logback:io.nop.log.logback.TestDefaultLogbackTemplate --json --no-cache
run logback-worker ~/nop-ib/bin/ib-run test --class nop-log-logback:io.nop.log.logback.TestDefaultPatternWorkerTraceLog --json --no-cache
run log4j2-template ~/nop-ib/bin/ib-run test --class nop-log-log4j2:io.nop.log.log4j2.TestDefaultLog4j2Template --json --no-cache
