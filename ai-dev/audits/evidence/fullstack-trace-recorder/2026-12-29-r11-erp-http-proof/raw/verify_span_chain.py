#!/usr/bin/env python3
"""Read-only verifier for archived ERP evidence. Exits non-zero on any failed invariant."""
import json, pathlib, re, sys
root = pathlib.Path(sys.argv[1])
run = json.loads((root / "run.json").read_text())
requests = {r["name"]: r for r in run["requests"]}
span_lines = (root / "erp-spans.log").read_text().splitlines()
spans = []
for line in span_lines:
    m = re.search(r"OTEL-TRACE traceId=(\S+) spanId=(\S+) parentSpanId=(\S+) name=(.*?) kind=(\S+) durationMs=(\d+) attributes=(\{.*\})$", line)
    if not m:
        raise AssertionError("unparsable span: " + line[:160])
    spans.append({"traceId": m.group(1), "spanId": m.group(2), "parentSpanId": m.group(3),
                  "name": m.group(4), "kind": m.group(5), "durationMs": int(m.group(6)),
                  "attributes": json.loads(m.group(7))})

def tp_parts(value):
    version, trace_id, parent_id, flags = value.split("-")
    assert version == "00" and len(trace_id) == 32 and len(parent_id) == 16
    return {"traceId": trace_id, "spanId": parent_id, "flags": flags}

def check_trace(label, trace_id, expect_request_id, expected_span_count):
    selected = [s for s in spans if s["traceId"] == trace_id]
    assert len(selected) == expected_span_count, (label, len(selected))
    by_id = {s["spanId"]: s for s in selected}
    assert len(by_id) == len(selected), "duplicate span IDs"
    request_meta = json.loads((root / f"http-{label}" / "request-meta.json").read_text())
    incoming = tp_parts(request_meta["headers"]["traceparent"])
    outgoing = tp_parts(requests[label]["responseTraceparent"])
    assert incoming["traceId"] == outgoing["traceId"] == trace_id
    servers = [s for s in selected if s["kind"] == "SERVER"]
    assert len(servers) == 1
    server = servers[0]
    assert server["spanId"] == outgoing["spanId"], "response traceparent must return the server span"
    assert server["parentSpanId"] == incoming["spanId"], "server span must adopt incoming parent"
    assert server["name"] == "POST /r/{operationName}"
    assert server["attributes"].get("http.response.status_code") == 200
    for s in selected:
        if s is server:
            continue
        assert s["parentSpanId"] in by_id, "orphan span " + s["spanId"]
        seen = set()
        current = s
        while current is not server:
            assert current["spanId"] not in seen and current["spanId"] in by_id
            seen.add(current["spanId"])
            current = by_id[current["parentSpanId"]]
    if expect_request_id is None:
        assert all("requestId" not in s["attributes"] for s in selected), "nop-id absent must not synthesize requestId"
    else:
        assert all(s["attributes"].get("requestId") == expect_request_id for s in selected), "requestId missing on a span"
    return {"traceId": trace_id, "spanCount": len(selected), "serverSpanId": server["spanId"],
            "serverParentSpanId": server["parentSpanId"], "inboundParentSpanId": incoming["spanId"],
            "responseServerSpanMatches": True, "allSpansConnectedToSingleServer": True,
            "requestIdOnEverySpan": expect_request_id if expect_request_id is not None else "attribute absent on every span",
            "names": [s["name"] for s in sorted(selected, key=lambda s: s["name"])]}

with_tid = "7d1e2f3a4b5c6d7e8f9012345678abcd"
without_tid = "8e2f3a4b5c6d7e8f9012345678abcde1"
with_verification = check_trace("with-nop-id", with_tid, "r11-20261229-proof-http-003", 7)
without_verification = check_trace("without-nop-id", without_tid, None, 4)

with_body = json.loads((root / "http-with-nop-id" / "response-body.json").read_text())
without_body = json.loads((root / "http-without-nop-id" / "response-body.json").read_text())
assert with_body["status"] == 0 and with_body["data"]["id"] == "100002"
assert without_body["status"] == 0 and without_body["data"]["id"] == "100000"

with_log = (root / "erp-with-nop-id-log-excerpt.log").read_text()
no_log = (root / "erp-without-nop-id-log-excerpt.log").read_text()
required = [
    "nop.dao.txn.begin-commit-async:txn=JdbcTransaction[seq=2379,txnGroup=default,txnId=2379]",
    "orm.driver_execute_save_update:app.erp.md.dao.entity.ErpMdPartner",
    "nop.jdbc.flush-execute-update-result:count=1,usedTime=0,sql=insert into ERP_MD_PARTNER(",
    "nop.jdbc.run:usedTime=0,querySpace=default,range=null,name=batchExecute,sql=,traceId=" + with_tid,
    "nop.dao.txn.after-commit-async:txn=JdbcTransaction[seq=2379,txnGroup=default,txnId=2379]",
    "nop.dao.txn.close:txn=JdbcTransaction[seq=2379,txnGroup=default,txnId=2379]",
    "nop.graphql.end-rpc-request:usedTime=2,operationName=ErpMdPartner__save,errorCode=null,msg=null,traceId=" + with_tid,
]
for token in required:
    assert token in with_log, "missing transaction/SQL/log token: " + token
assert "requestId=r11-20261229-proof-http-003" in with_log
assert "operationName=ErpMdPartner__get" in no_log and "requestId=null" in no_log and without_tid in no_log

result = {
    "verified": True,
    "withNopId": {**with_verification, "businessStatus": with_body["status"],
                  "savedEntityId": with_body["data"]["id"],
                  "transactionSql": {"txnId": 2379, "commitObserved": True, "insertObserved": True,
                                     "insertCount": 1, "sqlLogTraceId": with_tid,
                                     "sqlLogRequestId": "r11-20261229-proof-http-003"}},
    "withoutNopId": {**without_verification, "businessStatus": without_body["status"],
                     "readEntityId": without_body["data"]["id"],
                     "graphqlLogRequestId": None, "requestIdAttributeAbsentFromAllSpans": True}
}
print(json.dumps(result, indent=2))
