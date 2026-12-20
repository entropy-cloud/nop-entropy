# WI18：反向依赖重收集产生同唯一键重复行（增量指纹静默漂移）

> Date: 2026-12-20 · Status: fixed（plan 2640 In-Plan Fix，TestGraphFingerprint (b) 回归锚定） · Severity: medium（分析事实层失真：指纹漂移 + 行数虚增）
> 发现场景：deep-analysis roadmap WI18（plan 2640）落地表达式字面量提取器后，既有
> TestGraphFingerprint (b) delete+rebuild 用例失败（期望 6435… 实际 3420…），且该失败在
> 绿门禁下曾长期潜伏（WI10 收口时该用例是绿的）。

## 现象

`rebuildEdgesForChangedPaths(indexId, [demo.xbiz])` 后全图指纹与首次索引不一致；
diag 边集差分显示 **31→32、零 GONE 全 NEW**——重建后多出一行，且四字段指纹键
（fromPath/toPath/edgeType/deltaLayer）无任何差异，即同唯一键的**重复行**。

## 根因

`rebuildEdgesForChangedPaths` 的预删过滤是"touching"口径（changedPath 命中
fromPath / toPath / toPath like `path#`），删除后把反向依赖资源的 fromPath 加入重收集集合。
但反向依赖资源（如 demo.view.xml，其 BIZ_REF→demo.xbiz#demoQuery 被删）重收集时会
**整文件重发全部边**——其中未命中 touching 过滤的旧边（如该文件自身 fromPath 的
FLOW 边）仍留在 DB，重发即插入新 id 的同键行。无 DB 唯一约束兜底，行数静默膨胀；
WI10 全集指纹修正后按全量边哈希，重复行立即改变哈希 → 用例失败暴露。

## 修复

重收集前，对全部反向依赖 fromPath 执行**整文件替换**预删（`fromPath in reverse` 的
deleteByQuery，与 touching 删除同一事务）——重收集文件的边集语义与全量索引一致。

## 为什么当时没抓住

1. 无 DB 唯一约束（逻辑唯一键仅在文档/去重集合层面）——重复插入不报错。
2. WI10 修正前指纹按"本次增量子集"计算，子集内去重集合掩盖了 DB 层重复。
3. 既有测试断言的是边"存在性/指纹稳定性"，未断言行数或唯一性。

## 防再发

- 增量替换语义必须覆盖"重收集文件产出的全部边"，不得只删 touching 命中行
  （ResourceDependencyIndexService reverse 预删段，含注释）。
- 指纹/一致性类测试增加行数断言（TestGraphFingerprint 场景 (b) 即行为锚）。
