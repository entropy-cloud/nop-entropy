# N10.2 自索引语义对比基线（plan 38 Phase 3）

> Status: final
> Generated: 2026-12-23
> Engine commit: d1009dd155（plan 37 基座）+ 本次 N10.2 引擎修订（层级 exclude / 逗号 call 上下文 / 路径解析修复 / PROPERTY 持久化 attach + SymbolIds 确定性 id——R-audit-1 后补，行为级数字不变）
> Driver: `_tmp/SemanticsBaselineDriver.java`（compiled to `_tmp/n10-2-driver`，nop-code-service test classpath）
> Run command: `java -cp "_tmp/n10-2-driver:nop-code/nop-code-service/target/classes:nop-code/nop-code-dao/target/classes:<service-test-cp>" SemanticsBaselineDriver <repoRoot>`

## 范围偏差显式声明（R1 Minor-6）

roadmap N10.2 文本为「对 nop-entropy 重跑自索引」；本对比面为 **nop-code 模块集**（`nop-code/nop-code-*` 各模块 `src` 树，~400 Java files，两遍秒级）。裁定理由：语义规则生效面是 Java/生成物约定，nop-code 自身含完整 `_gen`/ORM/accessor 形态，代表性充分且可复现；全仓 14919 files 规模基线归 plan 31 体系。

## 对比数字（真实两遍运行）

| 指标 | engine=off | engine=on（nop-baseline） | Δ |
|------|-----------|--------------------------|---|
| 符号总数 | 10,901 | 12,802 | **+1,901** |
| PROPERTY 归一符号（kind=PROPERTY） | 0 | 1,901 | **+1,901** |
| implementation-detail 标记（折叠投影） | 0 | 0 | 0 |
| INFERRED REFERENCES_PROPERTY 边 | 0 | 0 | 0 |

## 解读

1. **归一生效**：基线 java-bean propertyMapping 在 nop-code 源树上归一出 1,901 个 PROPERTY 符号（约每 5.7 个原符号 1 个逻辑属性视图），`getId`@`IOrmEntity` 层级豁免已生效（`TestCodeSemanticsEngineHierarchyExclude` 以真实实体链 `NopCodeFile → DynamicOrmEntity → OrmEntity implements IOrmEntity` 断言豁免 + 无关 owner 不豁免防伪绿）。
2. **折叠投影为 0 的原因（如实记录）**：三重佐证之「源模型存在」按 ownerModel glob `**/model/*.orm.xml` 在**分析根**内匹配；本次对比以各模块 `src` 为分析根，nop-code 的 orm 源模型位于 `nop-code/model/`（各模块 src 之外），佐证不成立故不折叠——**防误伤设计按契约工作**（不是引擎缺陷）。折叠行为本身由 Phase 1 Nop 形态 fixture test 断言（`_gen` 基类 + model 文件同根时折叠 + 成员重定向 + implementation-detail 标记）。生产全仓索引（repo 根为分析根，plan 31 口径）下该佐证可满足。
3. **INFERRED 边为 0 的原因**：stringPropPath 的 call 上下文（BeanTool/FilterBeans 首参字面量）在 nop-code src 中与同类 PROPERTY 符号可确定性配对的点为 0；glob 上下文（xmeta/orm.xml）按设计登记 unresolved、不产边（`TestCodeSemanticsEngineHierarchyExclude`/plan 37 测试断言该行为）。边通道的真实产出依赖含 xmeta/orm 资源的全仓索引面（N10.3 矩阵将以专用 fixture 验证）。

## 复现

重跑 driver（命令见头部），数字应稳定（±0；符号总数受磁盘上 `_gen` 文件集影响，语义与 commit `d1009dd155`+N10.2 修订一致）。
