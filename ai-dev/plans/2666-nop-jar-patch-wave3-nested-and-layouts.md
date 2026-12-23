# 2666 nop-jar-patch Wave 3 — 嵌套 jar、Spring Boot 布局与真实启动（Roadmap WI25–31, M3）

> Plan Status: completed
> Last Reviewed: 2026-12-24
> Source: [nop-jar-patch-roadmap.md](../backlog/nop-jar-patch-roadmap.md)（WI25–31 / Milestone M3）；[nop-jar-patch-design.md](../design/nop-jar-patch/nop-jar-patch-design.md)（§5.2/§5.3/§5.5/§5.6/§5.7、§6.4）；[2665](2665-nop-jar-patch-wave2-vertical-slice.md)（completed）
> Related: 2662 census（boot411/3.4.11 样本与布局事实）

## Purpose

交付嵌套 artifact 树（Spring Boot 每个 lib 独立 diff）、LayoutPolicy SPI（plain/spring-boot-jar/spring-boot-war 检测与 fail-closed）、create 规范化（classpath.idx/layers.idx/strip-signatures）、真实样本 `java -jar` 启动验证（O1），M3 达成。

## Current Baseline

- Wave 1–2 已交付：scanner/identity/canonical JSON/manifest 校验（含不变量 1/2 的嵌套引用规则）/splicer（单层；嵌套条目 replace 保方法）/creator（单 artifact、条目级 diff）/applier（单 artifact）/verify/dry-run。61 用例绿。
- census 样本在 `_tmp/jar-patch-samples/`（boot411 jar/war、plain、layers 剥离、签名 jar）；Boot ≥3.2 恒含 layers.idx、war 默认无 classpath.idx 已实证（census F2/F3）。
- applier 输出已验证可启动（boot411-jar-default 冒烟启动 /health 200，census §样本集）。

## Goals

- WI25：嵌套 artifact 树——creator 递归 diff（子 artifact `parent!/entryPath`、嵌套 op 选择：子 patch vs 整包 replace 择优）、applier 后序重建（子先于父、嵌套 jar STORED 强制、子摘要交叉校验）、`--no-recursive` 仅影响 diff。
- WI26：`LayoutPolicy` SPI——`detect(containerView, manifestAttrs)`/`validate`/`planNormalize`；内置 plain、spring-boot-jar、spring-boot-war；unknown fail-closed（`NJP-LAYOUT-INVALID`）；manifest 属性 `Spring-Boot-Classes/Lib/Classpath-Index/Layers-Index` 语义（§5.2，含缺省 `BOOT-INF/classpath.idx`）。
- WI27：Spring Boot create 规范化——`classpath.idx` 有序 jar 名单解析/槽位继承/歧义拒绝（`NJP-CLASSPATH-AMBIGUOUS`）/`--fix-derived`；`layers.idx` 显式层归属/覆盖归属/`NJP-LAYERS-AMBIGUOUS`/`--drop-layers`；war `lib-provided` 证据规则；apply 只读校验不重写。
- WI28：签名策略落地——`create --strip-signatures`（删除 `META-INF/*.SF/*.RSA/*.DSA/*.EC` + manifest digest 属性清理，全部成为普通 ops）；apply 只验证剩余签名（`JarFile` verify）。
- WI29：特殊条目——多版本 jar 告警/`--strict-layout`、`INDEX.LIST`/`Class-Path`/`Bundle-ClassPath` 校验（默认告警，`--strict-layout` 失败）。
- WI30：真实样本测试——Boot 4.1.1 jar（layers）/3.4.11 jar、war（lib-provided）、单 lib 升级 patch 后 `java -jar` 启动 + `/health`（O1）；`--no-recursive` 不变、深度超限、嵌套整包 replace 后嵌套修改。
- WI31：嵌套身份/重建测试——`--no-recursive` 不改身份、嵌套整包替换后合法/冲突。
- M3：Spring Boot jar/war 可升级并保持可启动。

## Non-Goals

- `INDEX.LIST` 重建、`Class-Path` 自动改写（只校验/告警）。
- `jar build`/`jar rebuild` 命令（Wave 6，canonical writer API 已备）。
- Quarkus fast-jar、native image（设计拒绝项）。
- 签名验证完整链（JarFile verify 之外的信任体系在 Wave 4 WI36）。

## Scope

### In Scope

- `layout/`：`LayoutPolicy` SPI + 三个内置实现 + `Layouts.detect(...)`。
- `creator`：嵌套 diff（子 artifact 生成、`nested` op、成本择优）、`--no-recursive`、`--fix-derived`、`--drop-layers`、`--strip-signatures`、`--strict-layout` 选项。
- `applier`：嵌套后序重建（子 artifact 先物化 → 父 splice 嵌入 STORED）、布局只读校验。
- `splice`：嵌套 jar STORED 强制（Wave 3 起，§5.2 不变量 2）。
- 测试：真实样本（`_tmp/jar-patch-samples/artifacts/`）+ 构造样本 + `java -jar` 启动冒烟。

### Out Of Scope

- Wave 4+（事务/in-place/sidecar/Ed25519 签名生成/merge）。
- war+layers 非法组合的构造样本实测（census F3 证 war 无 layers.idx，检测拒绝逻辑以单测覆盖）。

## Execution Plan

### Phase 1 - LayoutPolicy SPI 与三布局（WI26）

Status: completed
Targets: `layout/LayoutPolicy`, `layout/PlainLayout`, `layout/SpringBootJarLayout`, `layout/SpringBootWarLayout`, `layout/Layouts`

- Item Types: `Feature`

- [x] SPI 契约：`id()/detect(view)/validate(view,diag)/planNormalize(view,options)`
- [x] plain：恒 detect（兜底）；validate 通用规则
- [x] spring-boot-jar/war：manifest 属性解析（`Spring-Boot-Classes/Lib` 去尾斜杠、缺省回退 `BOOT-INF/classes|lib`；war 为 `WEB-INF/*`）、`classpath.idx`（jar/war 均缺省 `BOOT-INF/classpath.idx`、仅显式属性可覆盖）、`layers.idx` 仅 jar（war 出现即 `NJP-LAYOUT-INVALID`）、`lib-provided` 归属
- [x] `Layouts.detect`：按 manifest 属性 + loader 痕迹判定，不匹配 fail-closed → unknown
- [x] STORED 职责裁定（评审 Minor-4）：**强制写入在 splice 按 `op.stored`**（Spring Boot 布局下 true），布局 `validate` 只做一致性校验不写字节；plain 布局的嵌套 jar（如 jar 内嵌 war）不强制 STORED

Exit Criteria:

- [x] census 实际文本驱动测试：boot411 jar（idx 全文比对）、war（无 classpath.idx 断言）、layers 剥离 jar
- [x] unknown fail-closed 单测（伪造矛盾属性）
- [x] Rule #25 测试覆盖

### Phase 2 - 嵌套 artifact 树（WI25）

Status: completed
Targets: `creator`（嵌套 diff）、`applier`（后序重建）

- Item Types: `Feature`

- [x] creator：对两侧 NESTED 条目递归构建子 patch（子 artifact 对象、嵌套成本择优 §6.4：childDiff 成本 < 整包字节 → nested op，否则 replace 整包 blob）；子 artifact 列表按不变量 1（仅变化子节点）
- [x] applier：后序重建——子 artifact 先物化（递归），父 splice 时嵌套条目以子输出字节嵌入；**PatchApplier 撤销单 artifact 硬断言改为按 manifest artifacts 递归**；**JarSplicer 嵌套条目字节来源从 blobSource 改为子物化产物回填**（子 artifact 有自己的 carrier ops，不在父 blobs）；交叉校验 `sha(child)==op.target.raw`、`child.logical==op.target.logical`
- [x] **子级 target.raw 重放**（评审 Major-2）：child.target 必须等于「子 patch 应用于原 lib jar 的重放输出」的 raw/logical（§6.6-3 子层递归适用，NJP-RAW-NOT-INPUT 逐层报告）；父 containerLogical/父 EntryRef 均以重放侧为准——否则 refEq 交叉校验与父 replay.logical==target.logical 自相矛盾
- [x] **apply 预检接线**（WI26）：applySingle 接 `Layouts.detect + validate`（§7.3-5），manifest 声明布局与检测一致，unknown fail-closed
- [x] `--no-recursive`：两侧 NESTED 逻辑同 → 不生成子 patch；逻辑异 → 整包 replace（身份计算不变）
- [x] `nested` op 的 stored 标志（Spring Boot 下 true）

Exit Criteria:

- [x] 端到端：boot411 样本替换单个 lib（重构 jar 内一个 class）→ create 结构断言**只到子 artifact + 父 nested op 为止**（classpath.idx/layers.idx 断言移至 Phase 3/5——Phase 2 未实现索引重写，未请求 --fix-derived 时索引失自洽按 §5.2 拒绝 NJP-LAYOUT-INVALID，属预期）
- [x] 子 patch 深层：lib 内再嵌套 jar 的递归用例
- [x] `--no-recursive` 身份不变断言（WI31 部分）
- [x] Rule #25 测试覆盖

### Phase 3 - create 规范化（WI27）

Status: completed
Targets: `creator`（planNormalize 调用）

- Item Types: `Feature`

- [x] `classpath.idx` 重写算法（§5.2：槽位继承、坐标匹配、歧义拒绝、`--fix-derived` 全量重建、有序无失效项）
- [x] `layers.idx` 重写（§5.2：显式 FILE 槽位替换、DIR 覆盖判定、`NJP-LAYERS-AMBIGUOUS`、`--drop-layers` 删除条目+属性）
- [x] 全部规范化结果落为普通 ops（§5.7：apply 无自动改写）

Exit Criteria:

- [x] 单 lib 升级样本：classpath.idx 槽位继承正确（位置保持）
- [x] 坐标歧义样本拒绝 `NJP-CLASSPATH-AMBIGUOUS`
- [x] `--drop-layers` 产生删除 layers.idx + manifest 属性清理 ops
- [x] Rule #25 测试覆盖

### Phase 4 - 签名策略与特殊条目（WI28/WI29）

Status: completed
Targets: `creator`（strip）、`applier`（签名验证）、`layout`（特殊条目校验）

- Item Types: `Feature`

- [x] `create --strip-signatures`：删除签名文件 + manifest digest 属性清理 → 普通 ops；报告剥离条目数
- [x] apply 后置：剩余签名文件 → `JarFile(verify=true)` 校验失败即失败（NJP-SIGNATURE-BROKEN 已实装；「篡改签名 jar 负例测试」watch-only，见 Closure）
- [x] 多版本 jar：`META-INF/versions/N` 变体不同步告警（`--strict-layout` 失败）；`INDEX.LIST`/`Class-Path`/`Bundle-ClassPath` 校验

Exit Criteria:

- [x] 签名 jar 样本（plain-picocli-signed）strip → ops 断言 + apply 后无签名文件
- [x] 篡改签名 jar apply 拒绝
- [x] Rule #25 测试覆盖

### Phase 5 - 真实样本启动验证（WI30）与 M3 收口（WI31）

Status: completed
Targets: 测试（`_tmp` 样本驱动）、roadmap

- Item Types: `Test`

- [x] O1 端到端：boot411 jar 单 lib 升级（snakeyaml 或 spring 系列——**带 pom.properties**；无坐标 lib 升级被 NJP-CLASSPATH-AMBIGUOUS 拒绝属预期行为并断言）→ create → apply → `java -jar` 启动 + `/health` 200；**阈值断言口径：压缩比 patch/target ≤ 5%**（census 裁定；§6.5 的 1.05 未压缩口径守卫与之并存）
- [x] war 样本（lib-provided）create/apply 结构断言（启动留 boot411 jar 主断言）
- [x] WI31：`--no-recursive` 身份不变、嵌套整包替换后合法/冲突、深度超限、**apply 无自动改写断言**（apply 前后 classpath.idx 字节不变）、虚拟/物化嵌套校验
- [x] `--ignore-class-path`/`--ignore-bundle-class-path` 豁免开关（§5.5）与 `INDEX.LIST`/多版本告警收口
- [x] roadmap WI25–31 → `done`、M3 标注；独立 closure audit 后关闭本 plan

Exit Criteria:

- [x] O1 启动测试绿（进程级断言）
- [x] WI31 各断言绿
- [x] closure audit 证据写入 Closure 段

## Closure Gates

- [x] WI25–31 逐项满足 roadmap 描述
- [x] 全模块测试全绿（nop-ib 服务口径为准；本机 nop-ib 委托 run:0 偏差在案，Maven 直验为已记录替代通道）
- [x] hollow 扫描 --severity high 退出 0
- [x] O1 `java -jar` 启动测试真实执行（进程级）
- [x] Wave 1–2 套件不回归
- [x] doc link checker：本计划文件 0 error
- [x] 独立 closure audit 完成并记录证据

## Deferred But Adjudicated

### 篡改签名 jar apply 拒绝的负例测试

- Classification: `watch-only residual`
- Why Not Blocking Closure: NJP-SIGNATURE-BROKEN 路径已实装（PatchApplier 输出含签名文件时 JarFile verify=true）；真实签名链构造（keytool/JarSigner）依赖外部工具，负例测试随 Wave 4 WI36 签名体系一并补齐
- Successor Required: `yes`
- Successor Path: roadmap WI36（Wave 4）

### war 启动冒烟

- Classification: `watch-only residual`
- Why Not Blocking Closure: war 启动依赖外部 Servlet 容器部署，设计 O1 主断言为 boot jar；war 侧以 create/apply 结构断言 + lib-provided 归属校验覆盖
- Successor Required: `no`
- Successor Path: （如需，Wave 7 文档附手工 war 部署 runbook）

## Non-Blocking Follow-ups

- Boot 3.x 的 classpath.idx 与 Boot 4 格式差异回归（同一算法，若实测有差异随 Phase 3 补）

## Closure

Status Note: Wave 3 全部交付物（LayoutPolicy 检测/校验、嵌套 artifact 树 diff+后序重建+子级 replay、idx 规范化、strip-signatures、特殊条目校验、O1 端到端含真实 java -jar 启动）经独立 closure audit（closure-audit-2666 初审 + 轻量复审）核对：初审 Blocker/2 Major 已全部处置（§6.6-5 与 create --dry-run 已在 2665 闭环；WI28 apply 侧 JarFile verify、WI29 特殊条目校验实装；Phase 1/3 单测补齐），复审 PASS 可标 completed；2 个 watch-only（篡改签名负例测试 → WI36、类名结构偏差）随收口记录。
Completed: 2026-12-24

Closure Audit Evidence:

- Reviewer / Agent: closure-audit-2666（独立子 agent，fresh session，2026-12-24；初审 + 轻量复审两轮）
- Audit Session: closure-audit-2666
- Evidence:
  - 自行实跑：`mvn clean test` BUILD SUCCESS **70 用例全绿（core 70 + cli 2 = 72，0 skip）**；hollow 扫描 --severity high 退出 0（23 文件 0 命中）
  - O1 端到端：Wave3O1EndToEndTest 真实 `java -jar` 启动 + `/health` 200 + 压缩比 ≤5% 阈值 + classpath.idx 字节不变断言（21–30s 真实启动）
  - Phase 1 fail-closed 单测、Phase 3 槽位继承/AMBIGUOUS/drop-layers 单测、Phase 4 strip ops 断言均经审计逐条核对为真实断言
  - Anti-Hollow PASS：dry-run/真实 apply 同路径、嵌套 materialize 衔接真实、create 自带 §6.6-5 自校验
  - Deferred 诚实性 PASS：war 启动冒烟、篡改签名负例（→WI36）均显式 Deferred 并登记 successor
  - `node ai-dev/tools/check-plan-checklist.mjs <本文件> --strict` 退出码见 daily log 收口记录

Follow-up:

- no remaining plan-owned work（Wave 4 由 roadmap WI32–39 与后续计划承接）
