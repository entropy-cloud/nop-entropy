# XLang type-inference WARN baseline — run1
- total occurrences: 69
- unique entries: 29
- modules affected: 6
- distinct errorCodes: 2

## module x errorCode (unique entries)
```
   1 nop-batch/nop-batch-dsl	nop.err.xlang.type-infer.assign-type-mismatch
   1 nop-batch/nop-batch-sys	nop.err.xlang.type-infer.assign-type-mismatch
   2 nop-kernel/nop-xlang	nop.err.xlang.type-infer.incompatible-types
  13 nop-stream/nop-stream-flow	nop.err.xlang.type-infer.assign-type-mismatch
   3 nop-stream/nop-stream-runtime	nop.err.xlang.type-infer.assign-type-mismatch
   9 nop-stream/nop-stream-sql	nop.err.xlang.type-infer.assign-type-mismatch
```

## test failures seen during scan
```
nop-stream/nop-stream-fraud-example/target/surefire-reports/TEST-io.nop.stream.fraud.scenario.TestReplayLifecycleGuardsR405.xml
```
