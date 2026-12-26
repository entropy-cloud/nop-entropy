# ZCode E-1 provider 注入方式（录制环境证据）

ZCode（app 4.2.1，CLI `zcode` 0.18.4 = `node /Applications/ZCode.app/Contents/Resources/glm/zcode.cjs`）
不支持 opencode 式项目级 provider 覆写；provider 实例来自

- builtin release：`ZCODE_BUILTIN_PROVIDER_CONFIG_FILE`（内容带 revision + 完整性校验，
  同 revision 内容改动会被「Bundled 与 Active ZCode Built-in Release 均不可用」拒绝——
  因此用原始打包文件 `/Applications/ZCode.app/Contents/Resources/config/provider/zcode-builtin.json`）
- personal 实例：`ZCODE_PERSONAL_PROVIDER_CONFIG_FILE`（provider_config schema：

```json
{"schemaVersion":1,"config":{
  "providerOrder":["e1-local"],
  "providerConfigRules":{"providerRules":[{
    "providerId":"e1-local","templateId":"openai","providerName":"E1 Local Capture",
    "config":{"group":"standard-personal",
      "access":{"type":"api-key","apiKey":"sk-e1-capture"},
      "api":{"type":"openai-chat-completions","baseUrl":"http://127.0.0.1:8094/v1"},
      "personalModelIds":["startlux"],"modelOrder":["startlux"]}}]},
  "modelConfigRules":{"providerModelRules":[{"modelId":"startlux","config":{"enabled":true},"providerId":"e1-local"}],"manualProviderModelRules":[]}}}
```

运行（录制命令形态）：

```bash
cd <project-dir>
ZCODE_BUILTIN_PROVIDER_CONFIG_FILE=/Applications/ZCode.app/Contents/Resources/config/provider/zcode-builtin.json \
ZCODE_PERSONAL_PROVIDER_CONFIG_FILE=<path-to-above>.json \
node /Applications/ZCode.app/Contents/Resources/glm/zcode.cjs -p "<prompt>" --locale en-US --no-color [--mode yolo] [--attach <image>]
```

注：CLI 入口按 `<entrypoint>/provider/zcode-builtin.json` 或 `../../../../../config/provider/...`
寻找打包 builtin 配置；本机在 `Contents/Resources/glm/provider` 加了指向 `../config/provider`
的 symlink 使裸 CLI 可用（GUI 正常路径不受影响）。
