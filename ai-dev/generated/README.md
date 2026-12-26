# Generated Outputs

## 定位

`ai-dev/generated/` 存放从 docs 源或 `ai-dev/registries/` **派生、可重生成的只读**索引与报告（例如 doc-index、orphan-report、知识导出）。生成物不手改，不在这里保存发布/CI artifact。

- 每个生成物标注 generated 及生成命令（或生成脚本路径）。
- 不适合进入 git 的构建产物放 build output，不提交到 `ai-dev/generated/`。
- 当前尚无 generated 条目；首次引入生成工作流时同步生成命令、校验方式与 owner 登记。
