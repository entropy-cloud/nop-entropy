# nop-code-service 审查结果

## 范围与覆盖
- 读取的 patch 文件：`_tmp/review-2026-12-20/html/modules/nop-code_nop-code-service.patch`（4378 行，分 3 块完整读完）
- 未覆盖/跳过：无。对可疑点已用 HEAD 源文件、`nop-persistence/nop-dao` 分页处理器、`nop-graph-core` 算法、`app-service.beans.xml`、`git log` 交叉核实。

## Findings

### [Major] F-nop-code-service-01 `limit<=0` 绕过有界出口硬上限（无限制全量查询）
- 位置：`nop-code/nop-code-service/src/main/java/io/nop/code/service/graph/NopCodeResourceGraphBizModel.java:541-556`（`baseQuery`），同样模式见 `:326-335`（getResourceGraphPage）、`:398-408`（getResourceNodeDetail）、`:464-474`（getDeltaMatrix）
- 证据：
  ```java
  int effective = limit == null ? DEFAULT_LIMIT : limit;
  if (effective > maxLimit) { throw new NopException(ERR_CODE_QUERY_LIMIT_EXCEEDED) ... }
  ...
  query.setLimit(effective);
  // nop-persistence/nop-dao/.../LimitOffsetPaginationHandler.java:20-22
  if (bounds.getLimit() > 0 || bounds.getOffset() > 0) { if (bounds.getLimit() > 0) {
  ```
- 问题：DAO 分页仅在 `limit > 0` 时追加 LIMIT。GraphQL 调用方传 `limit: 0` 或负数时，`effective > maxLimit` 不成立，查询退化为无 LIMIT 全量返回，直接击穿类注释声明的「独立有界出口、硬上限可配置」包络（单 index 边上限 100 万）。`findTracePath` 的 `k<=0`/`maxHops<=0` 则由 `PathQueryExecutor.findKShortestPaths` 抛裸 `IllegalArgumentException`（`PathQueryExecutor.java:107-110`），不是 NopException。
- 建议：统一 `if (limit != null && limit <= 0) throw ERR_CODE_INVALID_LIMIT`；`k`/`maxHops` 同样先做正数校验并转 `NopException`。补 `limit=0/-1` 回归测试。

### [Major] F-nop-code-service-02 分区图分页游标按边取、按节点推进，边界节点的剩余边被静默丢弃
- 位置：`NopCodeResourceGraphBizModel.java:312-385`（`getResourceGraphPage`）
- 证据：
  ```java
  query.addFilter(FilterBeans.gt("fromPath", cursor));
  query.addOrderField("fromPath", false);
  query.setLimit(effective);              // limit 作用于“边行”
  ...
  page.setNextCursor(rows.size() >= effective && lastFromPath != null ? lastFromPath : null);
  ```
- 问题：limit 计量的是边行，但 nextCursor 取最后一条边的 fromPath，下一页用 `gt("fromPath", cursor)`。当某节点出边数 > limit（或页尾落在该节点中间）时，第一页返回它的前 limit 条边，下一页从 `fromPath > 该节点` 开始，该节点剩余出边永远取不到，且响应中无任何截断标记——违反本类「fail-fast 不截断」纪律，数据静默丢失。
- 建议：游标改为复合键 `(fromPath, 唯一边键如 id)`，过滤 `fromPath > cursor OR (fromPath = cursor AND id > lastId)`；或按节点分页（先 distinct fromPath 分页，再取这些节点的全部边）并允许单节点超限时显式报错。

### [Major] F-nop-code-service-03 `getGraphGaps` 无界全量拉取；`getTraceImpact` 硬编码 maxNodes 静默截断
- 位置：`NopCodeResourceGraphBizModel.java:225-245`、`:174`
- 证据：
  ```java
  query.addFilter(FilterBeans.eq("indexId", indexId));
  query.addFilter(FilterBeans.eq("resolved", false));
  List<NopResourceDependency> unresolved = dao.findAllByQuery(query);   // 无 limit/分页
  ...
  config.setMaxNodes(10_000);
  ```
- 问题：`getGraphGaps` 把索引内全部 unresolved 边与全部 heuristic 边装入内存并在单个 GraphQL 响应里全量返回（上界仅为 maxEdges=100 万），是本查询面唯一完全无界的出口。`getTraceImpact` 的 10_000 节点上限是硬编码常量，达到上限时 `ImpactPropagator` 直接停止（`ImpactPropagator.java:71,91`），响应中无 `truncated` 标记。
- 建议：`getGraphGaps` 返回 summary 计数 + 分页/有界样本（复用 `maxLimit` 并 fail-fast）；`maxNodes` 提为 `@InjectValue` 配置并在结果中附 `truncated=true` 标志。

### [Major] F-nop-code-service-04 `SLASH_REF_PATTERN` 同时命中 `Biz__method` 形式，产出伪造的 resolved=true 边
- 位置：`nop-code/nop-code-service/src/main/java/io/nop/code/service/adapter/FluxViewEdgeExtractor.java:35`、`:109-118`
- 证据：
  ```java
  Pattern.compile("@(query|mutation|subscription):([A-Za-z0-9_]+)(?:\\?|/|$)");
  ...
  Matcher sm = SLASH_REF_PATTERN.matcher(text);
  while (sm.find()) { String verb = sm.group(2);
      if (rootBizObj != null ...) out.add(resolveBizRefEdge(rootBizObj, verb, collectedPaths));
  ```
- 问题：`[A-Za-z0-9_]+` 包含下划线，对 `@query:NopCodeIndex__getData` 贪婪匹配整段 `NopCodeIndex__getData` 后由 `$` 收尾，于是每个合法的 `Biz__method` 引用都会额外产出一条 `rootBizObj.xbiz#NopCodeIndex__getData` 的 BIZ_REF 边，且只要根 xbiz 能解析即为 `resolved=true`——伪造拓扑进入 k 最短路/影响分析/指纹。
- 建议：斜杠模式排除双下划线，如 `([A-Za-z0-9_]*(?<!_)(__(?![A-Za-z0-9_]+__))?[A-Za-z0-9_]*)` 或先用 `__` 判定分支再分别匹配；更简单的是 `([A-Za-z0-9]+(?:_(?!_)[A-Za-z0-9]+)*)`。补「`Biz__method` 只产一条边」的单元测试。

### [Major] F-nop-code-service-05 `resolveXmeta` 取集合迭代首个后缀匹配，不排除 `_delta`，目标不确定
- 位置：`nop-code/nop-code-service/src/main/java/io/nop/code/service/adapter/OrmRefEdgeExtractor.java:147-155`
- 证据：
  ```java
  String suffix = "/" + bizObjName + ".xmeta";
  for (String p : paths) {
      if (p.endsWith(suffix) && VirtualFileSystem.instance().getResource(p).exists())
          return p;
  }
  ```
- 问题：同名的 base 与 `_delta/{layer}` xmeta 同时存在时，结果取决于 `paths` 的迭代顺序。全量索引传入的是 resources 顺序的 LinkedHashSet，增量重建传入的是 `toRecollect ∪ 全部 fromPath`（`ResourceDependencyIndexService.java:245-248`），两者顺序不同 → 同一条边在全量/增量下解析到不同 toPath，使 ORM_REF 边与全图指纹在增量后漂移。对比同类 `FluxViewEdgeExtractor.resolveXbiz` 已做「排除 `_delta` + 排序取第一」。
- 建议：收集所有候选，过滤 `/_delta/`，排序后取第一；多候选时按约定目录优先，保持确定性。

### [Major] F-nop-code-service-06 `resolveUnresolvedRefs` 逐条逐候选 N+1 查询，且每次 no-op 增量都执行
- 位置：`nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/CodeIndexService.java:2519-2600`、`:1266-1270`
- 证据：
  ```java
  if (changedFiles.isEmpty() && deletedFiles.isEmpty()) {
      resolveUnresolvedRefs(indexId, session);   // no-op 路径
      return 0;
  }
  ...
  for (NopCodeUnresolvedRef ref : pending) {          // 最多 5000 条
      for (String candidate : candidates) {
          if (symbolExistsByQualifiedName(indexId, candidate)) {   // 每候选 1 次 SELECT
              hits.add(candidate);
  ```
- 问题：每条 pending 引用 × 每个候选各发一次 SELECT（limit 2），命中后再发一次 `findSymbolIdByQualifiedName` 取 id。一个批次可达数万次往返，全部发生在增量索引事务内；并且无变更的增量调用也会触发（虽然 attemptCount 最终会把它们置 DROPPED，前 max-retry 次都会跑满）。`symbolExistsByQualifiedName` 与随后取 id 是重复查询。
- 建议：一次查出本 index 全部 `qualifiedName → id`（distinct，或按候选集合 `in` 分块 500 查询，复用 `RESOLVE_QUERY_CHUNK` 惯例），内存消解；直接用查到的 id 判定，去掉 exists 二次查询。

### [Major] F-nop-code-service-07 `deleteIndex` 未清理新增的 NopCodeUnresolvedRef / NopCodeDataFlow 表
- 位置：`CodeIndexService.java:1067-1083`
- 证据：
  ```java
  deleteEntitiesPaged(session, NopResourceDependency.class, "indexId", indexId);
  // WI1 ... (12→13 实体)
  deleteEntitiesPaged(session, NopCodeSemanticEdge.class, "indexId", indexId);
  deleteEntitiesPaged(session, NopCodeGraphMetric.class, "indexId", indexId);
  ```
  （`git grep "NopCodeUnresolvedRef.class\|NopCodeDataFlow.class" | grep -i delete` 无命中）
- 问题：本区间新增了两张按 indexId 落库的表（`NopCodeUnresolvedRef`、`NopCodeDataFlow`），但索引删除清单未加入，全仓也无任何按 index 删除这两表的代码。删除并重建同名索引后，`getUnresolvedRefs`/`getDataFlows`/`exportIndex` 会读到上一代索引的残留行；文件被删除时其 dataFlow/unresolvedRef 行同样成为孤儿（`batchDeleteFileRecords` 亦未覆盖）。
- 建议：在 `deleteIndex` 与 `batchDeleteFileRecords` 中补这两张表的清理，并加「删除后各表行数为 0」的回归测试。

### [Major] F-nop-code-service-08 `CodeIndexExporter` 用单例 Bean 的可变实例字段在集合间传递状态（并发错乱）
- 位置：`nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/graph/CodeIndexExporter.java:205`、`:222`、`:224`、`:348`、`:358`、`:507`
- 证据：
  ```java
  private Map<String, String> symbolQnById = Collections.emptyMap();
  ...
  if ("inheritances".equals(collection) || ...) symbolQnById = loadSymbolQnMap(indexId);
  else symbolQnById = Collections.emptyMap();
  ...
  row.put("superTypeQualifiedName", symbolQnById.get(e.getSuperTypeId()));
  ```
- 问题：`CodeIndexExporter` 是 `app-service.beans.xml` 中的单例 Bean，`exportIndex` 可被并发调用。线程 A 为 `inheritances` 装入映射后，线程 B 进入 `calls` 分支把字段改回 `emptyMap`，A 的 `inheritanceRow`/`annotationRow`/`loadRoutes` 随即产出 `superTypeQualifiedName=null` 等静默错误结果，无异常。
- 建议：把映射作为局部变量/参数传入 `loadCollection` → row mapper；去掉实例字段。

### [Major] F-nop-code-service-09 单 JSON 导出先全量入内存并序列化后才检查大小，且按字符数而非字节计
- 位置：`CodeIndexExporter.java:95-133`、`:259-275`
- 证据：
  ```java
  data.put(collection, loadCollection(indexId, collection, options.isDebug()));  // 全表 findAllByQuery
  ...
  String json = JsonTool.stringify(root);
  if (json.length() > singleJsonMaxBytes) { throw ... }   // 事后检查；length() 是 char 数
  out.setSingleJson(json);
  ```
- 问题：`loadEntities` 对每个集合无分页 `findAllByQuery`，全部集合（含 debug 模式下的 sourceCode）先整体驻留堆内，再完整序列化成一个 String，之后才比较上限——上限并不能阻止 OOM，与字段注释「防静默 OOM」相悖。`json.length()` 是 UTF-16 字符数，含中文文档时实际字节数可达 3 倍，阈值名不副实。通过后还会把最高 256MB 字符串塞进 GraphQL 响应。
- 建议：流式写出（NDJSON/分页迭代 `findFirstPage`）并按累计字节计数，超限即中止；或按 `getBytes(UTF_8).length` 估算并在加载阶段用行数/累计长度预算提前中止。

### [Major] F-nop-code-service-10 `indexResourceDependencies` 先无条件清空旧边再构建，构建失败不回滚
- 位置：`nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/ResourceDependencyIndexService.java:137-141`、`:583-600`
- 证据：
  ```java
  daoProvider.daoFor(NopResourceDependency.class)
          .deleteByQuery(new QueryBean().addFilter(FilterBeans.eq("indexId", indexId)));
  List<IResource> resources = collectModelResources(vfsPath);
  ...
  return collectAndPersist(indexId, resources, paths);   // persistEdges 自开事务；addEdge 超 maxEdges 抛错
  ```
- 问题：清空发生在独立（自动提交）事务中，随后的资源枚举、模型加载、边收集与 `persistEdges` 不在同一事务。若中途超 `maxEdges` fail-fast、`Files.walk` 抛 `ERR_CODE_INVALID_PATH` 或任一未捕获异常，旧的完整边集已被删除而新边未落库，索引变成空图且指纹仍为旧值——数据丢失型非原子操作。
- 建议：删除与构建放进同一 `transactionTemplate.runInTransaction`；或先构建到临时批次/校验边数后再原子替换（删旧 + 插新同事务）。

### [Major] F-nop-code-service-11 增量重建时 `layerPriority` 由变更子集推导，同一层在全量与增量行间数值不一致
- 位置：`ResourceDependencyIndexService.java:339-345`、`:539-550`
- 证据：
  ```java
  Set<String> layerNames = new TreeSet<>();
  for (IResource res : resources) {                 // 增量时只是变更子集
      String layer = extractDeltaLayer(res.getPath());
  Map<String, Integer> layerPriorities = buildLayerPriorities(layerNames);
  // buildLayerPriorities: L\d+ 升序 1..n，Base = n+1
  ```
- 问题：`rebuildEdgesForChangedPaths` 调用 `collectAndPersist` 时传入的是变更子集，因此重收集行的 layerPriority 只反映子集中出现的层。例：全量有 L1、L2、Base（1/2/3），增量只触及一个 Base 文件 → 该行 Base=1，与全量 L1 行的 1 并列、甚至小于 L2 行的 2；`getDeltaOverrides`（按 layerPriority 排序）与 `getDeltaMatrix`（按 toPath, layerPriority 排序）的层序因此错乱。指纹不含 layerPriority，漂移不会被检测。
- 建议：增量路径从 DB 取本 index 的 distinct `deltaLayer` 全集来构建优先级映射（与 `resolutionPaths` 的做法一致），或把层序规则改为与集合无关的纯函数（L\d+ → 数值，Base → Integer.MAX_VALUE）。

### [Major] F-nop-code-service-12 `getUnresolvedRefs` / `getDataFlows` 未做 `checkReadAccess`
- 位置：`CodeIndexService.java:2426`、`:2486`（对比 `:2416-2424` 的 `exportIndex` 及其余全部读方法 `:657-1201`）
- 证据：
  ```java
  public io.nop.code.api.dto.UnresolvedRefListDTO getUnresolvedRefs(String indexId, String status, Integer topN) {
      IEntityDao<io.nop.code.dao.entity.NopCodeIndex> indexDao = daoProvider
              .daoProvider.daoFor(io.nop.code.dao.entity.NopCodeIndex.class);   // 无 checkReadAccess(indexId)
  ```
- 问题：`ICodeIndexService` 上其余 30 余个按 indexId 读取的方法首行均为 `checkReadAccess(indexId)`（集群 `IndexAccessPolicy`），这两个新增方法（经 `NopCodeIndexBizModel`/`NopCodeSymbolBizModel` 以 `NopCodeIndex:query`/`NopCodeSymbol:query` 权限暴露为 GraphQL `@BizQuery`）绕过了按索引的读访问策略。
- 建议：两方法首行补 `checkReadAccess(indexId)`，并补一条拒绝访问的测试。

### [Minor] F-nop-code-service-13 `getDeltaMatrix` 明细静默截断，违反本类 fail-fast 纪律
- 位置：`NopCodeResourceGraphBizModel.java:484-492`
- 证据：
  ```java
  edgeQuery.setLimit(maxLimit);
  for (NopResourceDependency e : dao.findAllByQuery(edgeQuery)) { ... }
  ```
- 问题：行界 distinct toPath ≤ limit，但行内覆盖明细以 `maxLimit` 截断后无 `truncated` 标志、不报错；`total` 是覆盖边总数，不反映返回行数。与类注释「超限 fail-fast 抛错而非静默截断」相悖。
- 建议：当 `total > maxLimit` 时显式报 `ERR_CODE_QUERY_LIMIT_EXCEEDED`，或在响应中加 `truncated`/`returnedOverrides`。

### [Minor] F-nop-code-service-14 参数方向错误复用路径错误码；`getDeltaOverrides` 排序键不唯一
- 位置：`NopCodeResourceGraphBizModel.java:163-165`、`:86-95`
- 证据：
  ```java
  throw new NopException(NopCodeErrors.ERR_CODE_INVALID_PATH).param(NopCodeErrors.ARG_PATH, "direction=" + direction);
  ...
  query.addOrderField("layerPriority", false);   // 仅此一个排序键，又有 limit
  ```
- 问题：`direction` 非法却报「invalid path」错误码且把 `direction=xxx` 塞进 path 参数，排障时误导；`getDeltaOverrides` 只按 layerPriority 排序再截断，同优先级行的取舍与顺序由 DB 决定，结果不可复现。
- 建议：新增 `ERR_CODE_INVALID_DIRECTION`；排序补 `fromPath`、`toPath` 作次级键。

### [Minor] F-nop-code-service-15 `collectFlowEdges` 对嵌套 `then` 重复遍历（指数级重复）
- 位置：`FluxViewEdgeExtractor.java:156-183`
- 证据：
  ```java
  for (XNode step : child.getChildren()) { ... out.add(fact(...)); collectFlowEdges(step, out); }
  ...
  if (node.getChildren() != null) for (XNode child : node.getChildren()) collectFlowEdges(child, out);
  ```
- 问题：每个 `then` 的子步骤既在第一个循环里递归，又在末尾对全部子节点（含同一个 `then`）再递归一次，深层步骤被访问 2^深度 次；DB 侧靠 addEdge 的键去重兜底，但 CPU 浪费且事实列表里含重复项。
- 建议：二选一递归路径（`then` 分支处理完 `continue`，或删掉内层递归）。

### [Minor] F-nop-code-service-16 `XlibRefEdgeExtractor` 对 page/flux 重复读文件并二次扫描 `xpl:lib`；view.xml 不扫 `c:include`
- 位置：`XlibRefEdgeExtractor.java:66-77`
- 证据：
  ```java
  } else { String text = readTextSafe(resource); ... XPL_LIB_PATTERN ... }
  if (path.endsWith(".page.yaml") || path.endsWith(".flux.yaml")) {
      String text = readTextSafe(resource);   // 再读一次、再扫一次
  ```
- 问题：else 分支已对 page/flux 扫过 `xpl:lib`，后面再读一遍文件重复扫描（靠 `seen` 去重）；类注释称 XML 资源走 XNode 属性扫描，但 `scanXNode` 只处理 `xpl:lib`，view.xml 内的 `<c:include src>` 不产边。
- 建议：删除重复块；`scanXNode` 中补 `c:include` 的 `src` 属性处理，或修正注释。

### [Minor] F-nop-code-service-17 `NopCodeModelSymbolStore.persist` 不清理被删除/改名的旧符号；逐符号 3 次语句
- 位置：`nop-code/nop-code-service/src/main/java/io/nop/code/service/adapter/NopCodeModelSymbolStore.java:65-83`、`:88-93`
- 证据：
  ```java
  NopCodeSymbol old = dao.getEntityById(entity.getId());
  if (old != null) dao.deleteEntity(old);
  dao.saveEntity(entity);
  ```
- 问题：只按确定性 id 替换，xmeta/orm.xml 再索引时被删除的字段、被改名的实体的旧符号行永久残留（无按 `fileId` 的删除）。每个符号 get+delete+insert 三次往返，大模型下 N+1。
- 建议：persist 开头按 `fileId` 删除旧符号（一次 `deleteByQuery`），再批量 `saveEntity`；或 upsert。

### [Minor] F-nop-code-service-18 资源依赖服务副作用式改写共享 `ModelAdapterRegistry`
- 位置：`ResourceDependencyIndexService.java:116-128`
- 证据：
  ```java
  modelAdapterRegistry.setAdapters(io.nop.api.core.ioc.BeanContainer.instance()
          .getBeansOfType(INopModelAdapter.class).values());
  ```
- 问题：`ModelAdapterRegistry` 是全局单例 Bean（`app-service.beans.xml:20`），本服务在首次使用时整体覆盖其适配器集合；若其他使用方以不同方式注册适配器会被静默清空，且适配器集合 thereafter 与 BeanContainer 增删无关。
- 建议：改为在本服务内持有适配器集合，或由 registry 自己负责惰性从 BeanContainer 收集。

### [Minor] F-nop-code-service-19 两份全图指纹实现（DB 排序 vs 内存排序）并存
- 位置：`nop-code/nop-code-service/src/main/java/io/nop/code/service/graph/ResourceGraphBuilder.java:50-78` 与 `ResourceDependencyIndexService.java:464-487`
- 证据：
  ```java
  resolvedRows.sort(Comparator.comparing(NopResourceDependency::getFromPath)...);   // Builder：Java 排序
  ...
  query.addOrderField("fromPath", false); ...                                     // Service：DB 排序后哈希
  ```
- 问题：同一指纹语义两处实现；DB collation 与 Java `String` 序在含大小写/非 ASCII 路径时不同，两处对同一图可能给出不同 fingerprint（`buildWithFingerprint` 目前仅测试使用，但为 public API）。
- 建议：删除 Builder 内指纹逻辑（仅测试使用）或抽取为单一实现。

### [Minor] F-nop-code-service-20 `DeadSurfaceStaticInventory.resolveSingleIndexId` 全表加载只为取 distinct indexId；`reconcile` 返回无界列表；`readBlob` 可能抛裸 ClassCastException
- 位置：`nop-code/nop-code-service/src/main/java/io/nop/code/service/reconcile/DeadSurfaceStaticInventory.java:118-127`；`DeadSurfaceBizModel.java:92-184`、`:185-198`
- 证据：
  ```java
  List<NopResourceDependency> rows = dao.findAllByQuery(new QueryBean());   // 全表
  ...
  return (Map<String, Object>) io.nop.api.core.json.JSON.parse(new String(bytes, StandardCharsets.UTF_8));
  ```
- 问题：为推导唯一 indexId 把整张边表读进内存（应 `distinct indexId`）；`reconcile` 把 touched/untouched/deadWithInbound 全量列表放进单个 GraphQL 响应且无上限；blob 顶层不是对象时 `JSON.parse` 返回非 Map，强转抛裸 `ClassCastException` 而非声明的 `ERR_..._PARSE_FAIL`。
- 建议：distinct 查询；reconcile 加 topN/分页或只返回计数 + 有界样本；对 `parse` 结果做 `instanceof Map` 判断并走 PARSE_FAIL。

### [Minor] F-nop-code-service-21 导入分组违反约定、存在未使用导入
- 位置：`CodeIndexExporter.java:3-51`（java.* 置于 io.nop.* 之前，slf4j 夹在 jakarta 与 static 之间）；`NopCodeResourceGraphBizModel.java:8-28`（`io.nop.graph.*`/`io.nop.dao.*`/`QueryBean` 穿插在 `io.nop.code.*` 之间、`jakarta.inject.Inject` 在其后又有 `io.nop.graph.api.Edge`）；`ResourceDependencyIndexService.java:12-33`（slf4j 在 jakarta 之前）；`PageModelAdapter.java:5-8`；`NopCodeModelSymbolStore.java:4-6`；`OrmRefEdgeExtractor.java:8-9`（`CodeSymbol`、`CodeSymbolKind` 未使用）
- 证据：
  ```java
  import java.io.IOException;            // CodeIndexExporter 第 3 行起
  ...
  import jakarta.inject.Inject;
  import org.slf4j.Logger;
  ```
- 问题：AGENTS.md 约定 `io.nop.* → jakarta/javax → 第三方 → java.*`，静态导入最后；多处未遵守，另有未使用导入。
- 建议：统一按组重排，删除未使用导入。

### [Minor] F-nop-code-service-22 测试缺口
- 位置：`nop-code/nop-code-service/src/test`（区间内 33 个文件变更，主要为资源依赖/指纹/导出）
- 问题：未见覆盖以下分支的测试：`limit<=0` 包络（F-01）、单节点出边数 > limit 的翻页（F-02）、`Biz__method` 只产一条 BIZ_REF（F-04）、增量后 layerPriority 与全量一致（F-11）、`deleteIndex` 后 unresolvedRef/dataFlow 为空（F-07）、并发导出（F-08）。
- 建议：按上述条目各补一条回归测试（待确认：以 `git diff --stat ... -- src/test` 与用例名核对）。

### [Nit] F-nop-code-service-23 重复静态导入、错误码复用、拆分目录命名
- 位置：`CodeIndexExporter.java:48-49`（`ERR_CODE_EXPORT_ARTIFACT_ROOT_MISSING` 重复导入两次）；`:117-123`、`:196-198`（`createDirectories`/`writeManifest` 的任意 IOException 都报 `ARTIFACT_ROOT_MISSING`）；`:120`（`Paths.get(artifactRoot, indexId + "-" + currentTimeMillis)` 直接拼接调用方传入的 indexId，且注释称确定性但目录名带时间戳）
- 建议：删重复导入；新增 `ERR_CODE_EXPORT_WRITE_FAILED`；对 indexId 做白名单校验后再拼路径。

### [Nit] F-nop-code-service-24 格式/注释/死代码
- 位置：`NopCodeErrors.java:67-90`（错误码之间缺空行、文件无结尾换行）；`NopCodeDataFlowBizModel.java`/`NopCodeUnresolvedRefBizModel.java`/`NopResourceDependencyBizModel.java:1`（首行空行，`implements X{` 缺空格）；`ResourceGraphBuilder.java:17`（javadoc 写 `call=1`，代码仅 BIZ_REF/ORM_REF 为 1）；`DeadSurfaceStaticInventory.java:194-195`（`if (!suffix.equals(name)) suffix = name;` 等价于 `suffix = name`）；`CodeIndexService.java`/`NopCodeResourceGraphBizModel.java` 大量内联全限定类名（如 `io.nop.code.dao.entity.NopCodeUnresolvedRef`）替代 import；`ICodeIndexService.java:136` 多余空行
- 建议：格式化清理。

## 已核对无问题项
- 错误处理：新增代码均使用 `NopException` + `ErrorCode` + 英文消息，无裸 `RuntimeException`（仅 F-01 指出 `k<=0` 会透出 nop-graph 的 `IllegalArgumentException`）。
- NopIoC：所有 `@Inject`/`@InjectValue` 字段均为 `protected` 或 setter 注入，无 `@Inject private`、`@Value`、`@Component`；新增 Bean 均在 `app-service.beans.xml` 显式注册（`ResourceDependencyIndexService`、`CodeIndexExporter`、两个 EdgeExtractor、`NopCodeResourceGraphBizModel`、`DeadSurfaceBizModel`）；`@InjectValue` 均带默认值。
- 生成文件：patch 未触及任何 `_` 前缀文件或 `_gen/`；三个新 BizModel 沿用现有手写 `NopCodeIndexBizModel` 模式。
- 鉴权：所有新 `@BizQuery` 均带 `@Auth`（图查询面为 `roles=admin`，实体模型为 `:query` 权限）；F-12 为索引级访问策略遗漏而非无鉴权。
- 公共 API：`ICodeIndexService` 仅新增方法且唯一实现为 `CodeIndexService`（已更新）；`IResourceDependencyIndexService`、`ICodeIndexExporter` 为新接口。
- 并发：`collectEdgeExtractorsIfNeeded`/`collectAdaptersIfNeeded` 为 volatile 标志 + 双检锁，写在读之前经由 volatile 建立 happens-before；`modelSymbolStore()` 惰性创建为幂等不可变对象，竞态无害。
- 图算法有界性：`findKShortestPaths` 受 `k≤maxTraceK`、`maxHops≤maxTraceHops` 约束；`getDeltaMatrix`/`getResourceGraphPage` 排序方向（`desc=false`）与游标 `gt(fromPath)` 方向一致；`FilterBeans.not(eq(moduleId))` 对 null 的三值逻辑已显式处理。
- 增量重建：`rebuildEdgesForChangedPaths` 的查询+删除在同一 session/事务；`toPath=path#slot` 的 fragment 边随目标失效；删除文件路径协议归一（`file:` 前缀）正确；`del` 后 `resolved=false` 的反向修复路径成立。
- 路径安全：`collectModelResources` 的 NIO 回退只对 `file:` 根下的已存在目录 `Files.walk`（不跟随符号链接），stream 在 try-with-resources 中关闭。
- 资源/异常隔离：单模型加载失败记 self-edge 且 WARN，不中断全仓索引；`readTextSafe` 等吞异常仅影响单文件边提取。

## 统计
- Blocker: 0, Major: 12, Minor: 10, Nit: 2
