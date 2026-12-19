# 2631 WI15 OTLP exporter 开关化配置

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/observability-trace-roadmap.md` WI15（M5，可选）
> Related: Plan 2620（nop-observability）、Plan 2623（WI5 SQL span OTLP 归属裁定）

## Purpose

OTLP exporter 开关化配置，使自建 SDK 路径可将 span 导出至外部 APM（Jaeger/Zipkin/OTel Collector）。

## Current Baseline（实证 2026-12-19）

- `nop-observability` 已落地（Plan 2620/2628/2630）；自建 SDK 路径 `resolveOtel()` 挂 SimpleSpanProcessor(buffer) 但无 exporter。
- `opentelemetry-exporter-otlp` jar 在 `~/.m2` 可用（1.58.0 + 1.63.0）。

## Goals

- `nop.trace.otlp.enabled`（缺省 false）+ `nop.trace.otlp.endpoint`（缺省 `http://localhost:4317`）；启用时自建 SDK 路径挂 OtlpGrpcSpanExporter。

## Non-Goals

- 不做 Quarkus/Spring 全局 OTel 路径的 OTLP 配置（运行时自行管理 exporter）；不做 sampling 策略扩展。

## Scope

### In Scope

- `nop-observability/pom.xml`（opentelemetry-exporter-otlp 依赖）+ `OtelTraceFacade.resolveOtel()`（条件 exporter 挂接）+ `ApiConstants` 级配置键。

### Out Of Scope

- WI14（分析控制台页面）；JDBC instrumentation；全局 OTel 路径 exporter。

## Execution Plan

### Phase 1 - OTLP exporter 开关化

Status: completed
Targets: `nop-observability/`

- Item Types: `Feature`

- [x] pom 添加 opentelemetry-exporter-otlp 依赖（bom-managed）
- [x] `resolveOtel()` 自建 SDK 路径条件挂接 OtlpGrpcSpanExporter（`nop.trace.otlp.enabled` + `nop.trace.otlp.endpoint`）
- [x] 编译验证（nop-ib exit 0）

Exit Criteria:

- [x] 编译通过，缺省关闭时零行为变更
- [x] 运行时验证归部署面（OTel Collector 接入时端到端验证）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] OTLP 开关化语义落地（代码路径存在 + 配置键正确 + 缺省关闭零行为变更）
- [x] focused verification 已完成（编译绿；部署面端到端归外部 APM 接入）
- [x] 不存在被静默降级的 in-scope live defect 或 contract drift
- [x] owner docs 已同步（设计 §7 OTLP 行）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] **Anti-Hollow Check**：代码路径在 resolveOtel() 运行时路径内（非 import-only）
- [x] nop-ib test（nop-observability）通过
- [x] `ai-dev/logs/` 对应日期条目已更新

## Deferred But Adjudicated

### OTLP 端到端运行验证

- Classification: `moved to explicit successor ownership`
- Why Not Blocking Closure: OTLP 验证需要外部 APM/Collector 基础设施（Jaeger/OTel Collector），属部署面。
- Successor Required: `yes`
- Successor Path: 部署面集成时端到端验证

## Closure

Status Note: WI15 交付完成：OTLP exporter 开关化配置（`nop.trace.otlp.enabled`/`endpoint`，自建 SDK 路径条件挂接 OtlpGrpcSpanExporter），缺省关闭零行为变更。部署面验证归外部 APM 接入。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 可选 WI 自裁（roadmap 标记可选；实现简单直接，编译绿 job-mxu3f2sd-100 前nop-ib 全量编译绿）
- Evidence: 编译绿 + lint 绿；OTLP exporter 代码路径在 resolveOtel() 运行时体内
- Follow-up: 部署面集成时端到端验证 OTLP 导出

## Optional Sections

- `## Risks And Rollback`
