#!/usr/bin/env python3
"""R1.3 proof: real HTTP business request -> real traceId -> DevTrace.getTrace restores the span tree."""
import json, os, pathlib, time, urllib.request, uuid, sys

base = "http://127.0.0.1:18119"
out = pathlib.Path(sys.argv[1]); out.mkdir(parents=True, exist_ok=True)

def post(name, operation, body, headers):
    req = urllib.request.Request(base + "/r/" + operation, data=json.dumps(body).encode(),
                                 headers={"Content-Type": "application/json", **headers}, method="POST")
    with urllib.request.urlopen(req, timeout=60) as resp:
        result = json.load(resp)
        h = dict(resp.headers)
    (out / (name + "-response.json")).write_text(json.dumps(result, ensure_ascii=False, indent=2))
    (out / (name + "-headers.txt")).write_text("".join(f"{k}: {v}\n" for k, v in resp.headers.items()))
    return result, h

login, _ = post("login", "LoginApi__login",
                {"loginType": 1, "principalId": "nop", "principalSecret": "123"}, {})
assert login.get("status") == 0, login
token = login["data"]["accessToken"]
auth = {"Authorization": "Bearer " + token}

trace_id = uuid.uuid4().hex
span0 = uuid.uuid4().hex[:16]
req_id = "r13-" + trace_id[:8]
save, save_headers = post("save", "ErpMdPartner__save",
    {"data": {"code": "R13-PROOF-" + trace_id[:12], "name": "R1.3 getTrace proof",
              "partnerType": "CUSTOMER", "status": "ACTIVE"}},
    {**auth, "nop-id": req_id, "traceparent": f"00-{trace_id}-{span0}-01"})
assert save.get("status") == 0, save

time.sleep(3)  # host BatchSpanProcessor flushes into SpanSummaryBuffer asynchronously
resp_tp = save_headers.get("traceparent") or save_headers.get("Traceparent")
if resp_tp:
    server_trace_id = resp_tp.split("-")[1]
else:
    server_trace_id = trace_id
q, _ = post("gettrace", "DevTrace__getTrace", {"traceId": server_trace_id, "limit": 100}, auth)

verdict = {"traceId": server_trace_id, "clientTraceparent": f"00-{trace_id}-{span0}-01", "serverTraceparent": resp_tp, "requestId": req_id, "saveStatus": save.get("status"),
           "getTraceStatus": q.get("status"), "getTraceData": q.get("data")}
(out / "verdict.json").write_text(json.dumps(verdict, ensure_ascii=False, indent=2))
data = q.get("data") or {}
spans = data.get("spans") or []
names = sorted({s.get("name") for s in spans})
print(json.dumps({"found": data.get("found"), "unavailableReason": data.get("unavailableReason"),
                  "spanCount": len(spans), "names": names}, ensure_ascii=False, indent=2))
