# ISS-0003 — R3.2 三项 recorder 加固残留（successor 登记）

> Status: open（non-blocking 优化项；roadmap 完成门允许的已裁定非阻断残留）
> Date: 2026-12-31
> Source: R3.2（plan 2720）收口时裁定的三项残留 + R5.4 最终审计要求显式 successor

## 残留项
1. **entry 级竞态未根修**：并发 append 窗口的 entry 级竞态——影响面极小（会话级
   synchronized 已保护主路径），根修需重排采集器锁粒度。
2. **空 bundle 快速失败未实现**：export 对零条目会话直接产出空 bundle 而非快速失败。
3. **安静窗口复跑待补**：R4.4 安静窗口（无请求期 stop）复跑压测未补。

## Successor
- 后续 recorder 加固 WI（非本路线图范围——fullstack-trace-recorder 路线图完成门允许
  non-blocking 优化项）。触发条件：真实使用中出现对应症状时优先处理。

## 证据
- R5.4 最终审计（r54-final-audit）要求显式 successor 登记——本文件即该登记。
