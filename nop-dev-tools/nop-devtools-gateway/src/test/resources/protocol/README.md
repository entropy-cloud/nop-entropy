# M0 协议快照（canonical 上游同步纪律）

本目录为 nop-chaos-flux 仓库 `packages/nop-debugger/protocol/` 的逐字节快照（M0 冻结协议）。
canonical owner 在上游；**任何协议变更必须先回上游 M0 schema 更新并两端符合性用例同步**
（flux roadmap M0 红线），随后本快照逐字节 resync。快照内文件不带注释——本 README 即
provenance 声明（closure audit Minor-2）。

- 2026-11-26 resync：上游 methods.schema.json 根级 + definitions.devLogEntry 内两处等值
  重复 `"type"` 键删除（authoring slip，语义不变）。
