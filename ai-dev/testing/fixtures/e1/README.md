# E-1 真实 agent 报文录制（plan 2670 WI2 Phase B）

三家 coding agent（opencode / ZCode / dsh）对本地 llama.cpp `llama-server` **绕网关直连**的
真实 wire 报文抓包产物，用于 `nop-ai-core` 的 round-trip 回归测试
（`TestE1RealTrafficRoundTrip`，语义 diff 复用 `DialectRoundTripSupport`）。

## 目录约定

```
e1/<agent>/<case>/
  request.json             主对话请求 wire body（POST /v1/chat/completions）
  stream.sse               该请求的 SSE 原始响应流（流式 case）
  response.json            非流式响应 body（该 agent 存在非流式请求时）
  NNN-request.json         全部原始交换记录（含 models 探测、标题生成等辅助请求）
  NNN-response.bin         对应原始响应体（JSON 或 SSE 原样字节）
  NNN-meta.json            method/path/headers（凭证已脱敏）/stream 标记/改写注记
  agent-stdout.log         agent 本次运行的 stdout/stderr（证据）
```

- 所有 wire 均为 **OpenAI chat-completions 方言**（三家 agent 的 openai-compatible 面）。
- `NNN-forwarded-request.json` 仅当抓包代理做了改写时存在（见下「已知改写」）。

## 录制环境（2026-12-23）

| 项 | 值 |
|---|---|
| 后端 | llama.cpp `llama-server` b11429-d81235049，`-c 65536 -ngl 99`，127.0.0.1:8093 |
| 模型 | `/Volumes/data2/models/StartLux-Decision-v1.1-27B-AutoThink-GGUF/StartLux-Decision-v1.1-27B-AutoThink-Q4_K_M.gguf` + mmproj F16（多模态，支持图片输入） |
| 抓包代理 | `tools/capture_proxy.mjs`（node http 管道代理，127.0.0.1:8094 → 8093，逐交换落盘，凭证脱敏） |
| opencode | v2.4.5，项目级 `opencode.json` provider `e1-local`（`@ai-sdk/openai-compatible`，baseURL http://127.0.0.1:8094/v1），模型 `startlux` |
| ZCode | app 4.2.1 / CLI zcode 0.18.4（`node /Applications/ZCode.app/Contents/Resources/glm/zcode.cjs -p` headless）；经 `ZCODE_BUILTIN_PROVIDER_CONFIG_FILE` + `ZCODE_PERSONAL_PROVIDER_CONFIG_FILE` 注入 provider 实例 `e1-local`（template openai，api 覆写为 openai-chat-completions + baseUrl 8094）。ZCode CLI 入口本不在打包布局内，需在 `Contents/Resources/glm/provider` 提供 builtin 配置文件（本机已加 symlink，见 blocked/注记） |
| dsh | DeepSeek Harness `dsh --profile headless --patch tools 配置`（llm-pi-ai provider `e1-local`：api openai-completions、baseURL 8094、models [startlux]，`agent-default-model` 指向之） |

### 已知改写（非静默，均落 meta `forward_overrides`）

- `reasoning_effort: "max"` → `"xhigh"`：ZCode 发送 effort "max"，StartLux chat template 只支持
  xhigh/medium/low。`request.json` 落盘的是**原始** wire body，`forwarded-request.json` 为实际转发体。

### 端口说明

计划指定抓包代理占 8091；执行时 8091 已被另一会话的 omlx 服务占用（PID 12351，未动），
本录制改用 **8094**（llama-server 实际端口 8093）。

## case 矩阵

| agent | qa（普通问答） | tool-loop（tool_calls 多轮） | reasoning（reasoning 模型思考流） | image（图片输入） |
|---|---|---|---|---|
| opencode | ✓（含流式） | ✓（12-13 tools，shell 工具多轮） | ✓ | ✓（data-URL image_url part） |
| zcode | ✓（含流式） | ✓ | ✓ | ✓（data-URL image_url part） |
| dsh | ✓（含流式） | ✓ | ✓ | 未采（dsh headless 图片附件路径未验证；opencode/zcode 已覆盖 image 面） |

每家 ≥3 组会话且 ≥1 组流式；`qa`/`tool-loop` 等每个 case 目录内同时含非流式辅助交换
（models 探测、标题生成）与流式主对话。

## 回归测试

[TestE1RealTrafficRoundTrip.java](../../../../nop-ai/nop-ai-core/src/test/java/io/nop/ai/core/dialect/TestE1RealTrafficRoundTrip.java)：
wire request.json → `parseRequestBody` → canonical → `buildBody` → `parseRequestBody`
语义 diff 为零；非流式 `response.json` → `parseResponse` → `buildResponse` → `parseResponse`
语义 diff 为零；`stream.sse` → `parseStreamChunks` → 累积器 → codec 流式 round-trip 后语义等价。
fixture 目录缺失时以 JUnit assumption 显式 skip（测试报告可见），不以空产物冒充。

## 工具

- `tools/capture_proxy.mjs` — 抓包代理（node，无第三方依赖）
- `tools/run_capture.sh` — 单 case 录制编排（起代理 → 跑 agent → 校验有非 error 响应，否则非零退出）
- `tools/organize_fixtures.py` — 按上述约定生成 request.json / stream.sse / response.json
- [tools/zcode-e1-config.md](tools/zcode-e1-config.md) — ZCode provider 实例注入的 JSON 模板与运行形态；背景见
  `ai-dev/logs/2026/12-23.md` E-1 条目
