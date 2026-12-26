# Registries

## 定位

`ai-dev/registries/` 存放人工维护、机器可读、有 schema 与 validator 的**权威登记数据**（如注释登记、issue 注册表等）。它是数据事实源，不是 narrative 文档。

- 每个 registry 需有明确的 schema 与 validator（工具位于 `ai-dev/tools/` 或仓库 `tools/`），并在 `ai-dev/README.md` 与 `AGENTS.md` 中登记 owner。
- 不在此目录复制 roadmap/plan 状态；状态只存在于其唯一载体（roadmap checkbox、plan frontmatter、issue 文件、design owner doc）。
- 发布/CI/SBOM artifact 不入 `ai-dev/`；版本化策略按各项目发布约定。
- 当前尚无 registry 条目；首次引入 registry 时同步 schema、validator 与本目录 README。
