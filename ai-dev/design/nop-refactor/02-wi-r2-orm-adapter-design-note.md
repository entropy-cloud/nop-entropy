# WI-R2 ORM 语言适配器设计增注（plan 2658 执行备案）

> 状态：active（WI-R2 交付随附）；owner：`ai-dev/plans/2658-wi-r2-orm-language-adapter.md`（语义权威）
> 本文记录 OrmSymbolResolverAdapter 落地时的结构裁定与命名空间边界，供后续 WI（entity rename、view→entity 绑定索引、GraphQL 多语言暴露）复用。

## SPI languageId 命名空间（裁定 1 的落地形态）

- `SymbolResolverAdapter.languageId()` 是 default 方法，从实现类简单名推导：剥 `SymbolResolverAdapter` 后缀后 kebab-case decamelize（`JavaSymbolResolverAdapter`→`java`、`OrmSymbolResolverAdapter`→`orm`）。既有实现零改动获得身份。
- **SPI id 与 lint id 是两个命名空间**：SPI id 只用于 `RenameCliSupport.resolveResolver(providers, id)` 的 provider 过滤；lint id（reparse/扫描语言）经显式映射表 `orm→xml`、`java→java` 得到。`registry.resolve("orm")` 在结构上不可达——未知 SPI id 在 CLI flag 校验处即被拒（exit 2），映射表缺项即拒绝。
- 不新建 `orm` LintLanguage 绑定：orm.xml/view.xml 都是 XML，nop-lint-core 自带 `xml` 绑定完全覆盖 reparse 需求；新建绑定需实现全量 LintLanguage 契约却无增量价值。

## ORM 适配器的结构面（裁定 3 的落地形态）

- 声明索引走 `XmlSourceParser` 字节偏移 facade（元素 range = start-tag span）+ 适配器自有的 quote-aware 属性值子定位（start-tag raw text 内扫描，与 parser 同构扫描形态）。**不加载 ORM 语义模型**（零 nop-orm 依赖）：适配器只认「fqn = `<entity className>` attr 全值，prop = 该 entity 元素内 `<column name>` 值」的结构事实。
- fqn 按最后一个 `.` 切分（entity fqn 含多 `.`，prop 是尾段）；offset 形态定位点落在 column name 值内 → 该 prop；落在 entity start-tag 内 → entity rename OUT_OF_SCOPE（v1 域钉死）。
- view token 面 = 同 prop 名即命中（`id="prop"` 属性值精确匹配 + `prop[` 文本 token 词边界定位）——v1 诚实的过覆盖备案；`_gen`/`target/`/`_` 前缀路径段一律不入改写集，逐文件计数随 resolution detail 呈现（plan 11 adjudication 9 的 detail 承载先例）。
- `symbolIntact`：逐改写文件以改写后内容重 reparse（XmlSourceParser，失败即 false）+ orm 面断言目标 entity prop 集恰好完成 old→new 替换 + view 面 token 计数与 spans 计数一致。

## 与 WI-R3（迁移域）的边界

column `code`（DB 物理名）与派生命名（`<index name>` 等）显式 out of scope——refactor 适配器只改 prop name 面；code 改写由用户手工完成 orm.xml 单点编辑后走 `nop-cli gen-migration` 生成迁移 SQL。复合全流程 recipe 见 `docs-for-ai/03-modules/nop-refactor.md`「ORM 复合改名全流程」节。
