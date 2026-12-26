# 2675 WI7 Phase 4 — E-2.7 配额拒绝半行本地实测记录

- Date: 2026-12-25（凌晨）
- Status: done（E-2.7 配额拒绝半行 PASS；上游 429→RATE_LIMITED 半行照 plan 2674 裁定注记为环境不可测）
- Executor: exec-2675（subagent of lead，plan 2675 WI7）
- 仓库: `/Volumes/data2/app/nop-entropy-wt/nop-entropy-master`（master，工作区直改，未 commit）
- 关联: plan 2674 Deferred #1 清账；2675 Phase 1 配额执行落地后补测

## 1. 环境与进程台账

| 项 | 值 |
|---|---|
| 主后端 | `/opt/homebrew/bin/llama-server`，`StartLux-Decision-v1.1-27B-AutoThink-Q4_K_M.gguf`，`--alias startlux-decision`，`-c 32768`，127.0.0.1:**8096**（`_tmp/wi7-quota/llama-main.log`：`model loaded` + `listening`；收尾已 kill 复核） |
| 网关 | `nop-demo/nop-spring-gateway` exec jar（本轮 `ib-run mvn package` 重建，含 WI7 全部变更），Tomcat **8095**，工作目录 `_tmp/wi7-quota/gw`（独立 H2 `./db/demo-service`，`orm.init-database-schema=true` 自动建表含新聚合表），日志 `_tmp/wi7-quota/logs/gateway-start.log`（收尾已 kill 复核） |
| 部署配置 | 未改产品部署面——`application.yaml` 既有 WI4 配置（`multi-user=true` + `token-table.enabled=true`）即满足本测；配额窗口缺省 3600000（固定栅格 1h） |

## 2. 被测数据（H2 直插，`_tmp/wi7-quota` 会话）

| 表 | 行 |
|---|---|
| `nop_ai_user_account` | `quota-user` → llama-local / tier-local / 类级绑定（model NULL）/ enabled / baseUrl NULL（跟随 8096） |
| `nop_ai_gateway_token` | `sk-wi7-quota` → quota-user，scope `startlux-decision`，**quotaLimit=1**（SHA-256 hex `f5f342db…`，不过期）；`sk-wi7-free` → 同用户，quotaLimit **NULL**（零回归对照） |

## 3. 实测序列与 wire 证据

| # | 请求 | 结果 | 判定 |
|---|---|---|---|
| 1 | `POST /v1/chat/completions`（非流式，`sk-wi7-quota`，"只输出两个字：你好"） | **200**，body `usage{prompt:57,completion:21,total:78}` + `finish_reason:stop` | 配额预检放行（窗口用量 0 < 1）；llama 真实产出 |
| 2 | 同 #1 重发（非流式） | **429** + `{"error":{"message":"Insufficient quota for this API key: window usage reached the configured limit","type":"insufficient_quota","code":"insufficient_quota"}}` | **E-2.7 配额拒绝半行 PASS**：窗口累计 78 ≥ limit 1 → 预检快路径拒绝（专用码 `nop.err.ai.gateway.quota-exceeded` → mapper 专用分支直出，不经 ErrorClassification） |
| 3 | 同 #1 改 `stream:true`（流式首字节前形态） | **429** + 同上 error wire（裸 JSON，非 SSE） | 流式首字节前配额拒绝同形态（`OpenAiStreamFallbackErrorWire` 专用分支）——plan 2671 §五.1 流式语义二分的前半行 |
| 4 | 同 #1 用 `sk-wi7-free`（quotaLimit NULL） | **200**，usage 63 tokens | **零回归钉子**：quotaLimit null = 不限直通（同窗口同用户不受 #2 拒绝影响） |

命令样例（#2）：

```bash
curl -s -o req2.json -w "HTTP=%{http_code}\n" -X POST http://127.0.0.1:8095/v1/chat/completions \
  -H "Authorization: Bearer sk-wi7-quota" -H "Content-Type: application/json" \
  -d '{"model":"startlux-decision","stream":false,"messages":[{"role":"user","content":"只输出两个字：你好"}]}'
# → HTTP=429 + 上表 error body
```

## 4. DB 聚合表与审计日志旁证（管理面闭环）

`nop_ai_usage_aggregate`（记账 = 非 recordSuccess 同位出口真实写入；拒绝请求不记行）：

```
USER_ID     | ACCOUNT_KEY | MODEL             | WINDOW_START       | PROMPT | COMPLETION | TOTAL | REQUEST_COUNT
quota-user  | -           | startlux-decision | 2026-12-25 04:00:00 | 114    | 27         | 141   | 2
```

（两行成功请求 #1/#4 同用户同窗口聚合 UPSERT 为一行；`ACCOUNT_KEY='-'` = 主账号形态哨兵；141 = 78+63）

审计日志（logger `nop.ai.gateway.audit`，gateway-start.log，masked 形态）：

```
ai-audit: userId=quota-user, model=startlux-decision, accountKey=***, tokenHash=f5f3***len=64, result=0, elapsedMs=1710, usage(prompt/completion/total)=57/21/78
ai-audit: userId=quota-user, model=startlux-decision, accountKey=***, tokenHash=f5f3***len=64, result=error:NopException, elapsedMs=0, usage=0/0/0   ← #2 配额拒绝
ai-audit: userId=quota-user, model=startlux-decision, accountKey=***, tokenHash=f5f3***len=64, result=error:NopException, elapsedMs=0, usage=0/0/0   ← #3 配额拒绝
ai-audit: userId=quota-user, model=startlux-decision, accountKey=***, tokenHash=b1e9***len=64, result=0, elapsedMs=308, usage(prompt/completion/total)=57/6/63
```

（明文 token/apiKey/Authorization 头零出现——脱敏纪律 live 旁证；`result=0` = 成功响应 biz-ok 形态，字段语义见 `AiAuditGatewayInterceptor` javadoc）

## 5. 上游 429→RATE_LIMITED 半行

照 plan 2674 E-2.7 行裁定注记：本地 llama-server 不产 429，验证对象不存在，环境不可测，随 2674 归档不再追（本计划 Deferred But Adjudicated #1 维持）。

## 6. 收尾

- llama-server（8096）与网关（8095）进程已 kill，端口复核 DOWN；H2 数据保留 `_tmp/wi7-quota/`（时效性证据）。
- Keycloak 未启用（本测纯虚拟 key 形态，无需 JWT 面）。
