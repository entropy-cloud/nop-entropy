# 三家 Agent 接入 nop-ai-gateway 指南（opencode / dsh / zcode）

> 适用对象：外部 AI agent（opencode、dsh、zcode）经 nop-ai-gateway 的 OpenAI 兼容入口
> （`/v1/chat/completions`、`/v1/models`）接入多用户网关。
使用规范 owner：[nop-ai-gateway.md](nop-ai-gateway.md)。
> 本页为接入操作视图（派生视图，以 owner 为准）。实测依据 = WI6 E-2 矩阵实测记录与 E-1 录制
> fixtures（均位于平台开发记录区 testing 目录，时效性文档，不在此引用）。

## 1. 接入要素

任一 agent 接入只需要三样东西：

| 要素 | 值 | 说明 |
|---|---|---|
| baseURL | `http://<gateway-host>:<port>/v1` | 网关 OpenAI 兼容入口（WI6 实测形态 `http://127.0.0.1:8095/v1`） |
| token | 虚拟 key 或 Keycloak JWT | 虚拟 key = 管理面 `NopAiGatewayToken` 生成动作签发（明文仅显示一次）；JWT = Keycloak password flow。以 `Authorization: Bearer <token>` 头携带 |
| model | 模型名（须归属网关 model-class 路由组） | 如 `startlux-decision` |

token 形态分立（03-design §3.3）：虚拟 key 支持配额（`quotaLimit`，超限 429/`insufficient_quota`）
与过期/启停；JWT 形态无配额载体（限额不在本图）。scope 未匹配授权后端时拒绝（403）。

## 2. opencode

项目级 `opencode.json`（provider `@ai-sdk/openai-compatible`；WI6 实测同款）：

```json
{
  "provider": {
    "nopg": {
      "npm": "@ai-sdk/openai-compatible",
      "options": {
        "baseURL": "http://127.0.0.1:8095/v1",
        "apiKey": "<虚拟 key 或 Keycloak access_token>"
      },
      "models": {
        "startlux-decision": { "name": "startlux-decision" }
      }
    }
  }
}
```

直连对照组：`baseURL` 换成后端根（如 `http://127.0.0.1:8096/v1`）即可，其余不变。

## 3. dsh（headless profile）

`~/.dsh/profiles/<profile>/cordis.patch.yml` 追加（**必须用 `config:` 键，`patch:` 键对该
插件不生效；provider 必须声明 `models` 数组**——WI6 §5.3 踩坑照录）：

```yaml
llm-pi-ai:
  config:
    providers:
      nopg:
        api: openai-completions
        baseURL: http://127.0.0.1:8095/v1
        apiKeyEnv: NOPG_API_KEY        # 虚拟 key 经环境变量注入
        models:
          - id: startlux-decision
agent-default-model:
  config:
    provider: nopg
    model: startlux-decision
```

运行：`NOPG_API_KEY=sk-xxx dsh --profile <profile> "<prompt>"`。

## 4. zcode

zcode 不支持 opencode 式项目级 provider 覆写，provider 实例经 personal 配置文件注入
（`ZCODE_PERSONAL_PROVIDER_CONFIG_FILE`；完整 schema 与 builtin 校验坑见 E-1 录制 fixtures
（平台开发记录区 testing 目录，时效性文档，不在此引用）。以下为指向网关的实例）：

```json
{"schemaVersion":1,"config":{
  "providerOrder":["nopg"],
  "providerConfigRules":{"providerRules":[{
    "providerId":"nopg","templateId":"openai","providerName":"Nop Gateway",
    "config":{"group":"standard-personal",
      "access":{"type":"api-key","apiKey":"<虚拟 key>"},
      "api":{"type":"openai-chat-completions","baseUrl":"http://127.0.0.1:8095/v1"},
      "personalModelIds":["startlux-decision"],"modelOrder":["startlux-decision"]}}]},
  "modelConfigRules":{"providerModelRules":[{"modelId":"startlux-decision","config":{"enabled":true},"providerId":"nopg"}],"manualProviderModelRules":[]}}}
```

```bash
cd <project-dir>
ZCODE_PERSONAL_PROVIDER_CONFIG_FILE=<path-to-above>.json \
zcode -p "<prompt>" --locale en-US --no-color
```

## 5. 行为要点（经网关后 agent 可感知的语义）

- 非流式/流式均 OpenAI wire 兼容；流式强制 `stream_options.include_usage=true`（终端 usage 帧）。
- 失败 wire：统一 OpenAI error body + 真实 HTTP status + `Retry-After`（秒）。401=token 无效、
  403=scope/绑定缺失、429=限流或**虚拟 key 配额超限（`type=insufficient_quota`）**、5xx=上游故障。
- 多用户模式下「删除绑定 = 撤销授权」（无绑定 403，不回退平台默认）。
