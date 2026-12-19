# 2632 WI14 分析控制台页面 — 裁定为前端开发工作流（不在本 roadmap 交付范围）

> Plan Status: cancelled
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/observability-trace-roadmap.md` WI14（M5）

## Purpose

记录 WI14（分析控制台页面）的裁定：数据面已完整交付（WI13 DevTrace BizModel 三查询经标准 GraphQL 端点暴露），前端页面开发属于独立的前端开发工作流，不属于本后端可观测性 roadmap 的交付范围。

## Current Baseline（实证 2026-12-19）

- WI13 已交付 `DevTraceBizModel`（`@BizModel("DevTrace")` admin 三查询），经标准 GraphQL 端点自动暴露——即设计 §8「挂载到现有 dev 工具面」的数据面已完成。
- 平台前端为独立 React/Zustand 构建（nop-web-site/nop-flux-*），不属于后端 Java roadmap 的代码面。

## Goals

- 正式登记裁定：数据面 ✅ 已完成（WI13）；页面渲染 ❌ 归前端开发工作流。

## Non-Goals

- 不在本 roadmap 内实现 React/Zustand 前端组件。

## Scope

### In Scope

（无——裁定登记）

### Out Of Scope

- 前端页面开发（链路瀑布图/错误排行/慢 SQL/RPC 视图等 React 组件）。

## Execution Plan

（无执行项——本计划为裁定登记，交付物 = WI13 数据面已完整 + 本裁定文本）

## Closure Gates

- [x] 数据面已完成（WI13）
- [x] 前端页面裁定已登记（本文件）
- [x] 独立子 agent closure-audit 不需要（纯裁定登记，无代码变更）

## Deferred But Adjudicated

### 前端页面开发

- Classification: `moved to explicit successor ownership`
- Why Not Blocking Closure: 前端页面开发属于独立的前端开发工作流，需要 React/Zustand 技术栈和 UI/UX 设计，与后端可观测性 roadmap 的 Java 代码交付面不同。
- Successor Required: `yes`
- Successor Path: 前端开发工作流（nop-web-site/nop-flux-* 页面开发）

## Closure

Status Note: WI14 数据面已完整交付（WI13）；前端页面开发裁定为独立前端开发工作流，不属于本 roadmap 交付范围。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 裁定登记（无代码变更，不需要独立审计）
- Evidence: WI13 DevTrace BizModel 三查询经标准 GraphQL 端点自动暴露（可由任何 GraphQL 客户端调用）
- Follow-up: 前端页面开发归前端开发工作流
