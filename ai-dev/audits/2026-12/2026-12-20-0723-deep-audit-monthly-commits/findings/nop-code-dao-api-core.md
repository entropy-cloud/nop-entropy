# nop-code-dao-api-core 审查结果

## 范围与覆盖
- 读取的 patch 文件（均已用 read 分块完整读完）：
  - `html/modules/nop-code_nop-code-dao.patch`（3542 行，14 个文件）
  - `html/modules/nop-code_nop-code-api.patch`（2111 行，21 个文件）
  - `html/modules/nop-code_nop-code-core.patch`（982 行，12 个文件）
  - `html/modules/nop-code_nop-code-lang-java.patch`（341 行，1 个文件）
  - `html/modules/nop-code_nop-code-lang-typescript.patch`（325 行，1 个文件）
- 未覆盖/跳过：
  - 未实际执行 codegen 比对生成物与重新生成结果是否字节一致（需跑 orm/xgen 生成），仅用 git log 核实同提交更新。
  - 并行分析下共享静态 `TS_LANGUAGE` 被多个 `TSParser` 并发使用的线程安全性未验证（**待确认**：确认方法为查 `io.nop.treesitter.Language` 是否不可变/是否有可变内部状态）。
  - `nop-code-service` 中 SPI 实现体与落库逻辑属于其他批次，仅在核对「接口与实现是否同步」时做了存在性/调用点检查。

## Findings

### [Major] F-nop-code-dao-api-core-01 并行扫描绕过文件数上限，输入信封守卫失效
- 位置：`nop-code/nop-code-core/src/main/java/io/nop/code/core/analyzer/ProjectAnalyzer.java:221`（检查点）、`:271-282`（唯一自增点）
- 证据：
  ```java
  // 发现循环内（L221）
  if (fileCountCapReached(fileCount[0], envelope, "project-scan")) {
      break;
  }
  ...
  // 归并阶段才自增（L279-280）
  for (IndexedResult r : results) {
      if (r == null || r.result == null) continue;
      batchQueue.add(r.result);
      fileCount[0]++;
  }
  ```
- 问题：并行路径中 `fileCount[0]` 只在所有任务提交并归并后才自增，发现循环里恒为 0，`fileCountCapReached` 永不命中。结果是 `maxFileCount`（默认 50000）被完全绕过，`state.truncated` 不会置位，调用方拿到「未截断」的假象；与 Javadoc（L196-205「same file-count cap」）、类注释（L62）相矛盾。触发条件：`effectiveParallelism() > 1`（opt-in，包级 setter，生产默认 1），所以当前生产路径不受影响，但这是该开关存在的唯一使用场景。现有 `TestProjectAnalyzerParallel` 只断言两条路径 `isTruncated()` 相等，没有设置 `setMaxFileCount` 的用例，故未被发现。
- 建议：发现循环改用本地计数 `int discovered = 0; if (fileCountCapReached(discovered++, envelope, context)) break;`；把 `context` 作为参数传入（当前 streaming 路径也被硬编码为 `"project-scan"`）；补一条 `maxFileCount < 文件数` 的并行用例断言 `isTruncated()==true` 且结果数等于上限。

### [Major] F-nop-code-dao-api-core-02 `resetFlowState()` 清空字段表，FIELD 定义点永远产不出来
- 位置：`nop-code/nop-code-lang-java/src/main/java/io/nop/code/lang/java/analyzer/JavaFileAnalyzer.java:237-242`、`:651`、`:793`、`:688-689`
- 证据：
  ```java
  private void resetFlowState() {          // L237
      paramNameToType.clear();
      fieldNames.clear();                  // L239  字段名表是类级信息，却按方法重置
      flowDefs.clear();
      flowUses.clear();
  }
  ...
  resetFlowState();                        // L651 每个 visit(MethodDeclaration) 开头调用
  ...
  fieldNames.put(var.getNameAsString(), symbol.getId());   // L793 仅在 visit(FieldDeclaration) 填充
  ...
  String siteKind = paramNameToType.containsKey(name) ? "PARAMETER"
          : (fieldNames.containsKey(name) ? "FIELD" : "LOCAL");   // L688 恒走不到 FIELD
  ```
- 问题：字段声明先于方法被访问，首个方法一进入就把 `fieldNames` 清空，之后所有对字段的赋值都被归为 `LOCAL` 且 `defSymbolId=null`。因此 `CodeDataFlow.DefSiteKind.FIELD`、`FlowKind.FIELD_ACCESS` 以及 `_NopCodeDaoConstants.DEF_SITE_KIND_FIELD`/`DATAFLOW_KIND_FIELD_ACCESS` 在 Java 侧是死值，与设计（model-extensions §3.4）不符。测试 `TestJavaUsageKindsAndDataFlow` 只断言 PARAMETER/LOCAL，未覆盖 FIELD，所以是绿的。
- 建议：把 `fieldNames` 从 `resetFlowState()` 中移出，改为在 `visit(ClassOrInterfaceDeclaration/EnumDeclaration/RecordDeclaration)` 入口/出口随 `currentTypeSymbol` 压栈恢复；补一个「方法内给字段赋值 → FIELD 流」的用例。

### [Major] F-nop-code-dao-api-core-03 `void`/基本类型/JDK 返回类型被批量登记为 PENDING 未解析引用
- 位置：`JavaFileAnalyzer.java:643`（`addTypeUsage(symbol, retSimple, RETURNS, decl)`）、`:313-347`；`TypeScriptCodeFileAnalyzer.java:735-760`
- 证据：
  ```java
  // Java：retSimple = decl.getType().asString()，对 "void"/"int"/"boolean"/"String" 一视同仁
  CodeSymbol target = findSymbolByShortName(shortName);
  if (target != null) { ...usage... } else {
      CodeUnresolvedRef ref = new CodeUnresolvedRef();
      ...
      ref.setCandidates(java.util.Collections.singletonList(shortName));
      ref.setStatus(CodeUnresolvedRef.UnresolvedRefStatus.PENDING);
      result.getUnresolvedRefs().add(ref);
  }
  ```
- 问题：返回类型解析只查「本文件符号表」，查不到即登记未解析引用，没有排除原始类型/`void`/`any`，也没有排除已知不可在本文件解析的 JDK 类型。按项目规模（每个 getter 都返回 `String`/`int`）会给 `nop_code_unresolved_ref` 表灌入成千上万条必然无法解析的 PENDING 记录，这些记录带 `attemptCount` 重试语义并直接展示在「未解析引用」页面，违背同文件注释的「宁缺毋错」原则，也抬高重解析管线的成本。TS 侧同理（`string`/`number`/`boolean`/`void`/`any`）。
- 建议：在两侧加统一的前置过滤：跳过原始类型、`void`、`any`/`unknown`，以及（可配置的）`java.lang.*` 常见类型；或仅当 `enableSymbolResolution` 且 import 中存在对应简单名时才登记。过滤规则应放在 core 供两种语言共用，避免再次各写一份。

### [Minor] F-nop-code-dao-api-core-04 数据流收集状态是访问器级平面状态而非栈，嵌套方法/构造器场景丢数据或错归属
- 位置：`JavaFileAnalyzer.java:651-664`、`:745-751`
- 证据：
  ```java
  resetFlowState();                       // L651
  ...
  CodeSymbol parentMethod = currentMethodSymbol;
  currentMethodSymbol = symbol;
  super.visit(decl, arg);                  // 内部若进入匿名类/局部类的方法，会再次 reset
  currentMethodSymbol = parentMethod;
  flushDataFlows(symbol);                 // L664 此时 flowDefs 可能已被内层方法清空
  ```
- 问题：(a) 外层方法体里出现匿名类/局部类的方法时，内层 `visit(MethodDeclaration)` 会 `resetFlowState()`，外层此前收集的参数/局部定义全部丢失，匿名类之后的使用点配不上对。(b) `visit(ConstructorDeclaration)` 设置了 `currentMethodSymbol` 但既不 `resetFlowState()` 也不 `flushDataFlows()`，构造器内记录的使用点被下一个方法的 reset 丢弃，构造器永远不产数据流。
- 建议：把四个流状态字段封装成对象并用 `Deque` 压栈/出栈；构造器走与Method相同的 reset/flush 路径。

### [Minor] F-nop-code-dao-api-core-05 def-use 配对忽略词法顺序；TS 递归穿透嵌套函数
- 位置：`JavaFileAnalyzer.java:266-275`；`TypeScriptCodeFileAnalyzer.java:495-510`、`:524-580`
- 证据：
  ```java
  Map<String, Integer> lastDef = new HashMap<>();
  for (int i = 0; i < flowDefs.size(); i++) {
      lastDef.put(flowDefs.get(i)[0], i);        // 取方法内「最后一次」定义
  }
  for (String[] use : flowUses) {                 // 对所有使用点（含定义之前的）统一套用
      Integer defIdx = lastDef.get(use[0]);
  ```
- 问题：(a) 使用点位于变量重定义之前时，仍被配到后面的定义（`x = a; let x = b;` 中 `x = a` 的定义位置会被错误地指向下面的声明行）。Javadoc 写的是「最近定义 → 后续使用」，实现并非如此。(b) TS `collectDefsUses` 对子树无边界地下钻，嵌套箭头函数/函数表达式的局部变量和使用点被并入外层函数的 defs/uses，而嵌套函数的形参又没被收集（`collectParameterDefs` 只对最外层调用），产生归属错误的流。
- 建议：按遍历顺序单次扫描，遇到 def 更新 `lastDef`、遇到 use 立即配对；TS 在遇到 `function_expression`/`arrow_function`/`function_declaration` 子节点时停止下钻（交给其自身的 `collectDataFlows`）。

### [Minor] F-nop-code-dao-api-core-06 并行扫描无背压且中断后静默返回部分结果
- 位置：`ProjectAnalyzer.java:213-246`、`:257-264`
- 证据：
  ```java
  String sourceCode;
  try {
      sourceCode = readSourceChecked(resource, relPath, envelope);   // 主线程读入
  ...
  submitted.add(completion.submit(() -> { ... analyzer.analyze(relPath, sourceCode); }));
  ...
  } catch (InterruptedException e) {
      ...
      for (Future<IndexedResult> f : submitted) { f.cancel(true); }
      break;                                   // 未置 envelope.truncated
  }
  ```
- 问题：(a) 发现循环一次性读完并提交全部文件，所有源码字符串同时驻留堆内，直到归并结束；并行度大于 1 本来就是为大仓库准备的场景，内存峰值与串行路径（一次一份源码）不同，注释中「identical to the sequential path」不成立。(b) 被中断时返回已完成的子集但 `truncated=false`，调用方无法区分「完整」与「被打断」。
- 建议：用 `Semaphore(并行度 × k)` 或「提交前 take、任务内 release」限制在途任务数；中断分支置 `envelope.truncated = true` 并记录 WARN。

### [Minor] F-nop-code-dao-api-core-07 `ResourceEdgeFact.slotName` 无任何读取方，注释声称参与唯一键但实体无对应列
- 位置：`nop-code/nop-code-core/src/main/java/io/nop/code/core/resdep/ResourceEdgeFact.java:15-16`；对照 `_NopResourceDependency` 字段（patch L2714-2768，无 slotName）
- 证据：
  ```java
  /** slot 承载（fragment/嵌套名/原文），参与唯一键的区分维度 */
  private String slotName;
  ```
  `grep -rn "getSlotName()" nop-code` 仅命中其自身定义；`FluxViewEdgeExtractor.java:204` 只写不读。
- 问题：SPI 契约文档声明 slotName 参与唯一键，但 `NopResourceDependency` 没有该列，落库方也不读取，属于 SPI 的抽象泄漏/死字段；若同一 (fromPath,toPath,edgeType) 存在多个 slot 的边，按文档预期应区分，实际会碰撞。
- 建议：要么在实体加列并由落库方并入唯一键，要么删除该字段并修正注释；二者需与 service 批次对齐。

### [Minor] F-nop-code-dao-api-core-08 公共 DTO 与 core 模型字段不对齐
- 位置：`nop-code/nop-code-api/src/main/java/io/nop/code/api/dto/UnresolvedRefDTO.java:11-19`；`DataFlowDTO.java:9-19`；对照 `CodeUnresolvedRef.java:23-24`
- 证据：
  ```java
  // CodeUnresolvedRef（core）
  private int attemptCount;
  private Long lastAttemptAt;
  // UnresolvedRefDTO（api）仅有 id/fromSymbolId/referenceName/referenceKind/line/column/candidates/status/resolvedTargetId
  ```
- 问题：`UnresolvedRefDTO` 缺 `indexId`、`fileId`、`attemptCount`、`lastAttemptAt`；`DataFlowDTO` 缺 `indexId`、`fileId`、`provenance`。消费方拿不到重试状态与归属，且 `lastAttemptAt` 在 core 是 `Long`、在 API bean 是 `java.sql.Timestamp`，三处表示不一致。
- 建议：补齐字段并统一时间类型（建议 API 层统一 `Timestamp` 或 ISO 字符串）。

### [Minor] F-nop-code-dao-api-core-09 生成器模板把 `{rel.keyProp}` 占位符泄漏进 Javadoc
- 位置：`nop-code/nop-code-dao/src/main/java/io/nop/code/dao/entity/_gen/_NopCodeFile.java:756`、`:766`；`_NopCodeIndex.java:846`、`:914`、`:924` 等
- 证据：
  ```java
  /**
   * 未解析引用。 refPropName: file, keyProp: {rel.keyProp}
   */
  public final IOrmEntitySet<io.nop.code.dao.entity.NopCodeUnresolvedRef> getUnresolvedRefs(){
  ```
- 问题：区间内未改动的 `_NopCodeCall.java` 中该占位符出现 0 次，本次重新生成的 to-many 关系注释全部带未展开的 `{rel.keyProp}`，说明 ORM 实体生成模板有缺陷（根因在生成器，不在本模块；生成物本身与源模型同步，不按「手改生成文件」计）。
- 建议：修正 orm 实体生成模板中 to-many 关系的 xpl 表达式后重新生成。

### [Minor] F-nop-code-dao-api-core-10 两种语言的「短名 → 符号」解析各写一份且语义不一致
- 位置：`JavaFileAnalyzer.java:1155-1162`；`TypeScriptCodeFileAnalyzer.java:777-784`；`JavaFileAnalyzer.java:409-421` 与 `TypeScriptCodeFileAnalyzer.java:733-740`（`extractShortTypeName` 两份）
- 证据：
  ```java
  // Java：仅匹配类型种类
  if (CodeSymbolKind.isTypeKind(s.getKind()) && s.getName() != null && s.getName().equals(shortName))
  // TS：任意符号
  if (s.getName() != null && s.getName().equals(shortName)) return s;
  ```
- 问题：TS 版本会把同名的方法/变量当作返回类型目标，产生错误的 `RETURNS` usage 边；两份短名提取逻辑重复，后续修复易漂移。
- 建议：下沉到 core（如 `SymbolNameMatchers`）统一实现，TS 版本加 `isTypeKind` 过滤。

### [Minor] F-nop-code-dao-api-core-11 TS `collectUsesOnly` 的 `width` 实为子节点下标，大于 200 的兄弟节点被静默丢弃
- 位置：`TypeScriptCodeFileAnalyzer.java:611-612`、`:628`
- 证据：
  ```java
  if (depth > 400 || width > 200 || uses.size() >= MAX_FLOWS_PER_FUNCTION)
      return;
  ...
  collectUsesOnly(node.getChild(i), sourceBytes, uses, depth + 1, i);   // i 是下标，不是宽度计数
  ```
- 问题：初始化器里有超过 200 个子节点的字面量（长数组/对象字面量）时，第 201 个及之后的子树整体被跳过且无日志；参数名 `width` 与语义不符。
- 建议：改为真正的在途宽度计数或直接去掉该阈值（已有 `MAX_FLOWS_PER_FUNCTION` 兜底）。

### [Minor] F-nop-code-dao-api-core-12 测试缺口
- 位置：`nop-code/nop-code-core/src/test/java/io/nop/code/core/analyzer/TestProjectAnalyzerParallel.java`；`nop-code/nop-code-lang-java/src/test/java/io/nop/code/lang/java/TestJavaUsageKindsAndDataFlow.java:122-158`
- 证据：并行测试中 `grep -n "setMaxFileCount\|maxFileCount"` 无命中；Java 数据流测试断言仅覆盖 PARAMETER/LOCAL 与 `<= 1000` 上限。
- 问题：F-01（上限绕过）、F-02（FIELD 流缺失）、F-04（嵌套/构造器）都是现有用例无法发现的路径。
- 建议：补三条用例——并行 + 小 `maxFileCount`；字段赋值产 FIELD 流；方法内含匿名类/构造器时流归属正确。

### [Nit] F-nop-code-dao-api-core-13 代码注释携带过程性编号且与实现不符
- 位置：`ProjectAnalyzer.java:90-93`、`:111-113`；`INopModelAdapter.java:15`；`IResourceEdgeExtractor.java:9`；`ResourceEdgeFact.java:6`；`CodeSymbolKind.java:25`
- 证据：
  ```java
  * Optional analysis parallelism (C5 tuning knob; package-visible setter, production default 1 =
  * sequential — zero production diff). ...
  ```
- 问题：`zero production diff` 不成立（串行循环被重构为 `relativePath()` + 重排缩进）；WI4/WI6/plan 2615/C5 等过程编号写进产品代码注释，按 AGENTS.md 属于过程信息，不应出现在规范/产品内容中，且随计划归档会失效。
- 建议：注释只保留当前契约，过程背景链接到 `ai-dev/design/nop-code/` 对应设计文档。

### [Nit] F-nop-code-dao-api-core-14 导入与全限定名风格
- 位置：`INopModelAdapter.java:12` vs `:31`；`JavaFileAnalyzer.java:279`、`:291-292`、`:297`；`TypeScriptCodeFileAnalyzer.java:9`、`:29`、`:34`
- 证据：
  ```java
  import java.util.List;                 // INopModelAdapter L12
  java.util.Set<String> getSupportedFileTypes();   // L31 未导入 Set，用全限定名
  io.nop.code.core.model.CodeDataFlow flow = new io.nop.code.core.model.CodeDataFlow();   // Java L279
  import io.nop.code.core.model.CodeSymbolKind;     // TS L29 与 L34 重复导入
  ```
- 问题：可导入却内联全限定名；TS 文件 `CodeSymbolKind` 重复导入、新增 `java.util.HashMap` 插在 `Arrays` 之前、`CodeDataFlow/CodeUsage/...` 插在 `CodeSymbolKind` 之后，均非字母序。
- 建议：整理导入并去重。

### [Nit] F-nop-code-dao-api-core-15 其他小的约定偏差
- 位置与说明：
  - `ModelAdapterRegistry.java:74-78`：同一后缀重复注册静默覆盖（与 `LanguageAdapterRegistry` 行为一致，但 Javadoc 声称「无静默错配」）；建议重复时 WARN。
  - `TypeScriptCodeFileAnalyzer.java:456-462`：`safeChild` 捕获全部 `Exception` 后返回 null，非字段名错误也会被吞；建议只捕获注释所述的 `TreeSitterException` 或记录 debug 日志。
  - `TypeScriptCodeFileAnalyzer.java:567-568`：`identifier` 分支内的 `!("property_identifier".equals(type))` 是死条件。
  - `JavaFileAnalyzer.java:328`、`:339`：RETURNS usage/unresolvedRef 的行列取方法声明起点而非类型节点。
  - `JavaFileAnalyzer.java:584-585`：`endsWith("Mono")`/`endsWith("Flux")` 会误匹配任意同后缀类型名。
  - `JavaFileAnalyzer.java:288`：`setUseSymbolId(def[2])` 把定义端符号 ID 复制到使用端，注释自述「同源可填」，语义上使用端并未解析。
  - `ExportOptions.java:11`：公共 API 的 Javadoc 指向 `ai-dev/design/...§3.3`（文件存在，但 ai-dev 非规范文档归属，章节号易漂移）。
  - `ExportResultDTO.java:10`：`formatVersion` 默认值 1 与 `ICodeIndexExporter.FORMAT_VERSION`（位于 nop-code-service）重复声明，靠注释约定「exporter 总会覆盖」。
  - `INopCodeDataFlowBiz.java:9` 等三个 Biz 接口及 `NopCodeDataFlow.java:7` 等实体：`>{` 无空格、文件开头多一空行（生成/脚手架风格，与同目录 `INopCodeFlowBiz.java` 的紧凑风格不一致）。

## 已核对无问题项
- **生成文件未手改（重点核查）**：区间内触及 `_gen/*`、`_NopCodeDaoConstants.java`、`_app.orm.xml` 的 5 个提交（`7c74633e87`、`ce2b1c0f7f`、`6d2f5d6be4`、`167acfe10c`、`1035051d49`）全部同时修改了源模型 `nop-code/model/nop-code.orm.xml`；`_NopCode*.xmeta` 的 `_` 生成物也与非下划线源同提交（`7c74633e87` 中 12 个）。API bean 均带 `//__XGEN_FORCE_OVERRIDE__` 标记。仅 `ce2b1c0f7f` 新增实体后 API bean 晚一个提交（`7c74633e87`）才补齐，HEAD 状态一致。
- **propId 对齐**：`NopCodeCall.confidence=12`、`NopCodeIndex.graphFingerprint/graphExtractors=12/13`、`NopCodeSymbol.isExported/isAsync/typeParameters=27/28/29`，API bean、`_gen` 实体、`_PROP_ID_BOUND` 三者一致。
- **SPI 与实现同步**：`INopModelAdapter` 有 5 个实现（XBiz/XMeta/Orm/Page/ViewModel），`IResourceEdgeExtractor` 有 3 个实现，均在 nop-code-service，经 `app-service.beans.xml:20` 注册并由 `ResourceDependencyIndexService` 装配；多段后缀（`orm.xml`/`page.yaml`）以 `endsWith` 匹配可被分派。`CodeUsageKind` 新增 `RETURNS/NAVIGATES` 与 `_NopCodeDaoConstants` 的 140/150 对应。
- **解析器资源**：tree-sitter 为纯 Java 实现，`TSTree.delete()`/`TSParser.delete()` 均为 no-op（GC 回收，无 native 内存），`TSParser` 每次 `analyze` 新建，不存在 native 泄漏；JavaParser 使用实例级 `ParserConfiguration`，无静态共享解析器。
- **错误处理约定**：diff 内无裸 `RuntimeException`、无非英文错误消息；仅 `ProjectAnalyzer:116` 的 `IllegalArgumentException`（包级测试缝的参数校验）；`safeChild` 的吞异常见 Nit-15。
- **并发**：`ProjectAnalyzer` 的并行路径为 opt-in，生产默认串行；`ModelAdapterRegistry` 在启动期一次性 `setAdapters`（有 `adaptersCollected` 守卫），运行期只读。
- **IoC**：无 `@Inject private`、无 Spring 专有注解；`ResourceDependencyIndexService` 用 setter 注入。
- **安全**：新增三个 CRUD BizModel 均在 `_nop-code.action-auth.xml` 登记 query/mutation 权限资源；本批次无外部进程、命令拼接、文件路径拼接。
- **公共 API 兼容**：本批次 nop-code-api 仅新增类/字段，无签名变更或删除；`CodeSymbolKind`/`CodeUsageKind` 为尾部追加枚举值（数值 101–109 与 dict 一致）。

## 统计
- Blocker: 0, Major: 3, Minor: 9, Nit: 3
