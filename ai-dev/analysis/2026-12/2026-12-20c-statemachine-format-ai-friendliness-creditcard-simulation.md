# 状态机格式对 AI 的友好度：XML(xdef) vs YAML，以信用卡全生命周期为模拟样本

> Status: open
> Date: 2026-12-20
> Scope: nop `state-machine.xdef` 格式、AI 编辑可靠性、信用卡账户生命周期建模模拟（`_tmp/creditcard-statemachine/`）
> Conclusion: AI 编辑以 XML+xdef 校验为规范格式更可靠（结构错误显式、校验闭环原生存在）；当前 statemachine 格式基本能表达业务逻辑，但模拟暴露出 4 个表达力/易错点（同事件 guard 分流的 id 冲突、时间迁移缺失、子状态引用约定、transition 无描述字段），均可在 xdef 层修补。

## Context

- 决策点：(1) AI 生成/维护状态机定义时，XML（现有 xdef 格式）与 YAML 哪个更可靠；(2) 当前 statemachine 格式是否便于 AI 表达业务逻辑——用信用卡完整生命周期（申请→审批→发卡→激活→使用→风控/逾期→核销→结清→销户）做生成模拟检验。
- 模拟产物：`_tmp/creditcard-statemachine/creditcard-lifecycle.xml`（按 xdef 精确生成）与 `.yaml`（等价表达），均为 AI（本人）现场生成、未借助模板。

## 一、模拟中产生的第一手证据（AI 实际犯错记录）

1. **XML 结构错误（显式）**：我在 suspended 状态处混入了一个残留闭合标签 `</transition-placeholder>`——XML parser 一读即报错，修复确定。XML 的显式闭合标签使结构性错误"读必报"。
2. **YAML 语义陷阱（隐性）**：等价 YAML 中所有含 `&&`、`#`、`:`、`>` 的表达式都必须加引号——`&` 是 YAML 锚点字符、`#` 开启注释，漏加引号**不会报错而是静默改变语义**（如 `when: a & b` 被解析为锚点声明）。模拟中每个表达式都需逐个判断是否需要引号，负担与风险并存。
3. **XML 转义负担同样存在**：`&&` 必须写 `&amp;&amp;`、`<` 必须 `&lt;`（模拟 XML 中已体现）。两种格式的转义负担对等，差别在于 XML 错误响亮、YAML 错误静默——对 AI 自校验闭环，"响亮"价值远大于"省几个转义字符"。
4. **xdef 语义约束导致真实生成错误**：`transition` 的 `id="!string=@attr:event"` + `xdef:unique-attr="id"` 意味着**同一状态内同一 event 的第二条 transition 会 id 冲突**。信用卡"审批"需按信用分分流到 issued/rejected，我的第一版生成直接写了两个 `event="approve"` 迁移——违反唯一约束。正确写法需显式指定 `id="approve-pass"` / `id="approve-reject"`。这是"AI 不读 xdef 注释就写不对"的实锤，也是格式表达力的真实缺口（见 2.2）。

## 二、当前 statemachine 格式对业务逻辑的表达力评估（基于信用卡模拟）

### 2.1 表达得好的部分

- 状态/转移/guard/action 四要素齐备，`when`（xpl-predicate）、`invoke`（迁移前调用）、`actions`（迁移后动作 csv）、`entry/exit`、`internal` 自迁移、复合状态（嵌套 + initial + onDone/onError）覆盖了信用卡生命周期的全部结构需求（审批分流、风控冻结、逾期滑档、核销回收、重开）。
- **`<description>` 字段**：AI 可把业务依据写进定义本体——这正是 2026-12-20b 报告中"业务知识可证明"的关键挂点（自然语言业务理由 ↔ 形式化命题的 trace 链）。
- **action 名与实现分离**（`actions` 是名字集合，实现由 `invoke-action` 统一分发）：恰好构成独立证明空间需要的"效果契约化"边界——模型证明只关心动作名与状态语义，副作用实现另行契约化。
- `<meta>`（xjson-map）可挂监管注记（如核销状态的 `"regulatory": "CBIRC-2023-5"`）。
- `in="#stateId"` 状态守卫、`event="always"/"*"` 特殊事件、`stateValue` 实体字段映射，均为业务建模实用特性。

### 2.2 暴露的缺口（按影响排序）

1. **同事件 guard 分流的 id 冲突**（如上，最高频 AI 陷阱）：建议 xdef 放宽 `id` 默认规则为 `event + "-" + target` 或加显式说明 + 校验报错信息直接给出修法。
2. **无原生时间迁移**：`expire`（30 天未激活作废）只能用 `when: ctx.now - issueDate > 30d` 模拟，依赖外部定时器触发 event；XState 有 `after`，SCXML 有 `<delay>`。对证明空间这是重要缺口——时间语义必须显式建模，建议增加 `after="duration"` 属性（语义：进入状态后计时）。
3. **transition 无 description 字段**：业务分支理由（"为何 650 分是审批线"）只能塞进 state 级 description；建议给 transition 加 `<description>`，否则 AI 表达"为什么这样分流"的能力受限。
4. **子状态/跨状态引用约定**（`../voided`、`in="#closed"`）依赖 XState 风格路径约定，AI 不看文档易错；建议 xdef 注释中显式列出约定（现有注释已部分覆盖）。
5. 行业对齐：信用卡生命周期状态清单无可核验的单一权威来源（FICO/卡组织发卡侧状态模型非公开；ISO 20022 AccountStatus1Code 在本网络环境无法核对）；可核验锚点为 Apache Fineract 的账户状态枚举（SUBMITTED_AND_PENDING_APPROVAL → APPROVED → ACTIVE → … → CLOSED，与模拟链路同构）；charge-off 180 天、reinstatement 约束属监管常识级、未在线验证。

## 三、XML vs YAML：AI 编辑可靠性与证据

### 3.1 可引用的在线证据

- **Anthropic 官方立场（docs.claude.com prompt-engineering/use-xml-tags）**：明确推荐用 XML 标签组织复杂内容（"XML tags help Claude parse complex prompts unambiguously"），层级内容用嵌套标签。注意其推荐范围是 prompt 组织与输出标记；Claude API 的结构化输出/工具调用走 JSON Schema。
- **TOON 官方基准（github.com/toon-format/toon，244 题 × 4 模型）**：测的是 LLM **读**格式——token 效率 YAML(20.1) > XML(14.4) acc%/1K tok；平数据集上 XML 60.1% / YAML 59.9% / JSON 71.5% 准确率。生成端逐格式语法错误率的严格学术基准**不存在**（arXiv 2601.12014、2507.01810 测的是新格式生成与临床属性抽取，不能当作 YAML-vs-XML 生成错误率结论引用）。
- **工具事实**：主流受限解码（OpenAI Structured Outputs / Claude tool_use / Gemini JSON mode）全部只支持 JSON——XML/YAML 生成只能靠**后验校验 + 重试**闭环。这一点反而利好 nop：`xdef` 校验器就是原生、确定性的后验校验，且报错信息可指导 AI 修复；YAML 没有等价的 schema 校验体系（json-schema 对 YAML 可用但非 nop 生态原生）。
- **趋势佐证**：stately.ai（XState 官方）发布 `statelyai/skills` / `statelyai/agent`，官方路线是让 AI 以 JS/TS 生成状态机而非 XML/JSON——说明"AI 生成状态机"已是被认真对待的场景，且生态选择"给 AI 结构约束"而非"换格式"。SCXML vs XState 对 LLM 友好度的正式比较不存在（无公开讨论，属推断空白）。

### 3.2 判定

- **规范格式维持 XML + xdef**：决定性理由不是 token 效率（YAML 省约 30-40%），而是**错误可见性 + 校验闭环**——AI 生成 XML 的结构错误一律响亮报错且 xdef 可确定性定位；YAML 的缩进/引号错误常静默改变语义，对"业务知识即证明对象"的场景，静默错误是致命的（证明的是错的模型而无人知晓）。
- YAML 可作为**生成的投影**（人偏好阅读时由 XML 无损转出），不做编辑规范。
- 无论选哪种，证明层只消费 AST——格式是表层，选型依据应是"AI 编辑可靠性"，当前证据指向 XML。

### 3.3 补充裁定（2026-12-20）：nop XML loose 模式进一步强化 XML 结论

用户指出 Nop 解析器 loose 模式可容忍大量格式偏差，经代码核实（`nop-kernel/nop-core/src/main/java/io/nop/core/lang/xml/parse/XNodeParser.java`、`TestXNodeParserLooseMode`、`TestXNodeParser#testLooseModeParser`）：

| 容忍项 | 证据 |
|---|---|
| AI 畸形节点 `<return='3'/>` 自动修复为 `<return>3</return>` | XNodeParser.java:372，注释原文即"AI有时会生成这种节点"——**loose 模式本身就是为 AI 输出设计的** |
| 属性值/文本中的 `<` 当普通字符 | TestXNodeParser #2 |
| 未知实体 `&unknown;` 原样保留 | TestXNodeParser #1 |
| 文本中裸 `&`（`&&`）无需转义 | parseEntity default 分支 `if (looseMode) return '&'` |
| 重复属性名记日志不报错 | addAttr looseMode 分支 |

影响：
- **3.2 中"XML 转义负担"一项基本消失**：loose 模式下 `&&`、`<` 均可直写，AI 不再需要 `&amp;` 转义；我模拟版里写的 `&amp;&amp;` 属严格 XML 习惯，非 nop 必需。
- XML 方案的对比结论从"响亮错误"修正为更准确的机制描述：**loose 解析（表层容错 + 确定性规范化）→ xdef 校验（语义严格门禁）** 的双层管道。表层语法偏差被容忍并规范化，语义约束（结构、id 唯一、类型）由 xdef 确定性把关——容错不掉正确性。
- 对证明空间的含义：规范化是确定性的（AST 即证明对象），loose 容错不影响"证明的是规范化后的 AST"这一前提；反而进一步降低 AI 编辑摩擦。YAML 没有任何等价的"宽松解析 + 严格 schema 门禁"组合。

## Conclusion

- AI 编辑：**XML(xdef) 优于 YAML**（loose 容错解析 + xdef 严格校验的双层管道 + 原生确定性校验闭环 > token 效率优势），Anthropic 官方 XML 立场与受限解码只支持 JSON 的工具事实为间接佐证；生成端 YAML-vs-XML 错误率无权威定量数据，不夸张引用。
- 表达力：当前 statemachine 格式**能表达**信用卡全生命周期业务逻辑（模拟全程走通），但需修补 4 点：同事件分流 id 冲突规则、`after` 时间迁移、transition 级 description、引用约定文档化。这些修补同时服务于证明空间（时间语义显式化是可证明性的前提）。
- 被否决：改用 YAML 作为编辑规范（静默错误风险）；声称 Spring SM 有信用卡示例（实测其官方 samples 无此例）、引用未验证的 ISO 20022 状态码。
- 后续：如采纳，xdef 修补项应立 design 变更（Protected Area：`xdef` 属 schema 层，plan-first）；信用卡样例可作为证明空间试点样例保留在 `_tmp/creditcard-statemachine/`。

## Open Questions

- [ ] 同事件 guard 分流的 xdef 修订方案（放宽 id 默认 vs 强制显式 id）需与 fsm 模块现状核对。
- [ ] `after` 时间迁移的语义定义（进入状态计时/暂停语义/与 always 事件的优先级）。
- [ ] 信用卡样例是否升级为 `nop-demo` 下的正式 demo 并作为证明空间 L1（TLC）的第一个试点。

## References

- `_tmp/creditcard-statemachine/creditcard-lifecycle.xml` / `.yaml`（模拟产物）
- `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/biz/state-machine.xdef`
- [Anthropic XML tags 官方文档](https://docs.claude.com/en/docs/build-with-claude/prompt-engineering/use-xml-tags)
- [TOON 基准](https://github.com/toon-format/toon)、[arXiv 2601.12014](http://arxiv.org/abs/2601.12014)、[arXiv 2607.18476](http://arxiv.org/abs/2607.18476)
- [Spring State Machine 官方 samples](https://docs.spring.io/spring-statemachine/docs/current/reference/)、[XState examples](https://stately.ai/docs/examples)、[statelyai/skills](https://github.com/statelyai/skills)
- [Apache Fineract 账户状态枚举](https://github.com/apache/fineract/blob/develop/fineract-core/src/main/java/org/apache/fineract/portfolio/savings/domain/SavingsAccountStatusType.java)
- `ai-dev/analysis/2026-12/2026-12-20b-independent-proof-space-statemachine-xlang-subset.md`
