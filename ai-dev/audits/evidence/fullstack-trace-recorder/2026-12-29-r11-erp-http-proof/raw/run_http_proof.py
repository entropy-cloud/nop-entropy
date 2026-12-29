#!/usr/bin/env python3
"""ERP R1.1 HTTP proof: authenticated real save, then read with nop-id intentionally absent."""
import json, os, pathlib, sys, time, urllib.error, urllib.request

base = os.environ.get("ERP_BASE", "http://127.0.0.1:18111")
out = pathlib.Path(sys.argv[1])
out.mkdir(parents=True, exist_ok=False)
login_req = {"loginType": 1, "principalId": os.environ.get("ERP_USER", "nop"),
             "principalSecret": os.environ.get("ERP_PASSWORD", "123")}
login = urllib.request.Request(base + "/r/LoginApi__login", data=json.dumps(login_req).encode(),
                               headers={"Content-Type": "application/json"}, method="POST")
with urllib.request.urlopen(login, timeout=30) as response:
    login_result = json.load(response)
if login_result.get("status") != 0:
    raise RuntimeError("login failed: " + str(login_result.get("status")))
token = login_result["data"]["accessToken"]

def post(name, operation, body, extra_headers):
    path = pathlib.Path("r/" + operation)
    headers = {"Content-Type": "application/json", "Authorization": "Bearer " + token}
    headers.update(extra_headers)
    encoded = (json.dumps(body, ensure_ascii=False, indent=2) + "\n").encode()
    request = urllib.request.Request(base + "/" + path.as_posix(), data=encoded, headers=headers, method="POST")
    directory = out / name
    directory.mkdir()
    (directory / "request-body.json").write_bytes(encoded)
    meta = {"method": "POST", "url": base + "/" + path.as_posix(),
            "headers": {k: v for k, v in headers.items() if k.lower() != "authorization"},
            "authorization": "Bearer token from POST /r/LoginApi__login (not persisted)",
            "bodyFile": "request-body.json"}
    (directory / "request-meta.json").write_text(json.dumps(meta, indent=2) + "\n")
    started = time.time()
    try:
        resp = urllib.request.urlopen(request, timeout=60)
    except urllib.error.HTTPError as error:
        resp = error
    with resp:
        status = resp.status
        response_headers = list(resp.headers.items())
        response_body = resp.read()
    (directory / "response-body.json").write_bytes(response_body)
    (directory / "response-headers.txt").write_text("".join(f"{k}: {v}\n" for k, v in response_headers))
    (directory / "http-status.txt").write_text(str(status) + "\n")
    return {"name": name, "operation": operation, "httpStatus": status,
            "elapsedMs": round((time.time() - started) * 1000),
            "responseBodyBytes": len(response_body), "responseTraceparent":
                dict(response_headers).get("traceparent") or dict(response_headers).get("Traceparent")}

started_at = time.strftime("%Y-%m-%dT%H:%M:%S%z")
with_request_id = post("with-nop-id", "ErpMdPartner__save",
    {"data": {"code": os.environ.get("ERP_PROOF_CODE", "R11-PROOF-20261229-1651"),
              "name": "R1.1 real HTTP trace proof final",
              "partnerType": "CUSTOMER", "status": "ACTIVE"}},
    {"nop-id": os.environ.get("ERP_PROOF_REQUEST_ID", "r11-20261229-proof-http-003"),
     "traceparent": "00-7d1e2f3a4b5c6d7e8f9012345678abcd-0fedcba987654321-01"})
without_request_id = post("without-nop-id", "ErpMdPartner__get", {"id": "100000"},
    {"traceparent": "00-8e2f3a4b5c6d7e8f9012345678abcde1-1122334455667788-01"})
run = {"startedAt": started_at, "finishedAt": time.strftime("%Y-%m-%dT%H:%M:%S%z"),
       "baseUrl": base, "requests": [with_request_id, without_request_id]}
(out / "run.json").write_text(json.dumps(run, indent=2) + "\n")
print(json.dumps(run, indent=2))
