# 字段全链改名（billingDate→paymentDate 金样 replay 工作流）

> 来源：ai-dev/plans/2659-wi-r4-golden-rename-e2e.md（WI-R4 端到端金样验证，过程记录）。
> 金样：nop-app-erp commit `01e86fc9b`（31 代码面文件）；replay 实测 18/18 共有文件 **byte 级一致**（2026-12-21）。

## 适用场景

- 给既有 ORM 实体字段改名（`billingDate` → `paymentDate`，含 DB 列 `BILLING_DATE` → `PAYMENT_DATE`）。
- 需要全链一致：orm 模型 → view 页面 → 手工 Java → 生成物（entity/meta/i18n/api bean/页面 `_gen`/deploy SQL）→ 迁移脚本。

## 前置（第 0 步，必做）

**重建 nop-cli uber-jar**——预构建 jar 可能早于最新工具提交（实测陈旧 jar 内无 `RenameCliOptions`/`GenMigration`/`OrmSymbolResolverAdapter`）：

```bash
cd nop-entropy && mvn -q -pl nop-runner/nop-cli -am package -DskipTests
unzip -l nop-runner/nop-cli/target/nop-cli-2.0.0-BETA.1.jar | grep -E 'RenameCliOptions|GenMigration|OrmSymbolResolverAdapter'
```

**隔离**：在目标应用仓用临时 worktree replay，源仓零触碰：

```bash
git -C <app-repo> worktree add /tmp/replay <parent-commit>
```

**FQN 预检**：确认 `--symbol` 的 fqn 与实体实际包名一致（orm.xml 的 `className` attr，如 `app.erp.ast.dao.entity.ErpAstCipProgressBilling.billingDate`）。

## ① orm 面工具改名（R2）

```bash
java -jar nop-cli.jar refactor rename preview --language orm \
  --symbol app.erp.ast.dao.entity.<Entity>.billingDate --new-name paymentDate \
  <app>/module-<d>/model/app-<d>.orm.xml \
  <app>/module-<d>/<d>-web/src/main/resources/_vfs/.../<Entity>.view.xml
# preview 核对 edits/conflicts 后把 preview 换成 apply
```

工具直改：orm.xml 列 `name` attr + index 内 `<column name>` 引用 + 手工 view.xml 的 id/layout/cell token。preview 尾行 `files/edits/conflicts/residual/symbolIntact` 应全绿。

## ② Java 面工具改名（R1，按 token 分类）

先认清字段在 Java 面的形态：orm 属性 `billingDate` 在生成实体中是 `_billingDate` 字段 + `get/setBillingDate` 访问器——**没有名为 `billingDate` 的 Java 声明**，`--symbol <fqn>.billingDate` 会 fail-closed `UNRESOLVED_TARGET`。v1 结构化索引下的可用面：

- **参数/局部变量**（first-rung，path 内绑定）：`rename apply --file <p> --offset（字节偏移） <字节偏移> --new-name paymentDate <p>`（offset 指到声明标识符）。
- **成员改名**（getter/setter/字段）：FQN 形式仅 TYPE 进 FQN 定位表；成员 FQN 可解析但**接收者形态调用**（`obj.setX(...)`）按 fail-closed CONFLICT 拒绝（测试内既决行为，非缺陷）——跨文件成员改名等价于手工等价步骤。

以下三类是 v1 已知边界，走手工等价 + 显式记录（见 ③）：
1. `@Name("billingDate")` 等**注解字符串值**；
2. `q.addOrderField("billingDate", ...)` 等 **EQL 字符串面**；
3. 访问器名 `setBillingDate`→`setPaymentDate`（声明在 `_gen` 文件，`_gen` 不进索引）。

## ③ 手工等价步骤（无工具，逐条显式记录）

- orm.xml：`code="BILLING_DATE"` → `code="PAYMENT_DATE"`（gen-migration **不**改 code attr，2658 裁定 2 既决）；index 派生命名 `IDX_..._BILLING_DATE` → `IDX_..._PAYMENT_DATE`（v1 OUT_OF_SCOPE）。
- Java：`@Name(...)`、`addOrderField(...)` 字符串、接收者形态访问器调用（`billing.setBillingDate(x)` → `setPaymentDate(x)`）。

**gen-migration 迁移脚本**（R3，纯 diff、不连库、人工评审边界不变）：

```bash
java -jar nop-cli.jar gen-migration --old <改名前 orm.xml 副本> \
  --new <改名后 orm.xml> -f migration.xml
# 断言：恰好一条 renameColumn（BILLING_DATE→PAYMENT_DATE，同表、propId 恒等配对），无意外 add/drop
```

## ④ 构建再生成（生成物面）

**不要重跑 `nop-cli gen`**；在应用仓触发增量构建链（各模块 precompile/postcompile xgen）：

```bash
mvn package -DskipTests -pl <domain>-codegen,<domain>-meta,<domain>-web,<domain>-api -am
```

再生成职责表（实测）：

| 面 | 触发点 |
| --- | --- |
| `_gen/_<Entity>.java`、`_app.orm.xml`、`deploy/sql/{mysql,oracle,postgresql}/_create_<domain>.sql` | `<domain>-codegen` postcompile `gen-orm.xgen`（渲染 `/nop/templates/orm`，含 deploy SQL） |
| `.<Entity>.xmeta`、i18n en/zh-CN、**api `Input/OutputBean`** | `<domain>-meta` precompile `gen-meta.xgen` + postcompile `gen-i18n.xgen` + `gen-crud-api.xgen`（api bean 由 crud-api 模板再生成——pre-flight 已验证） |
| `_gen/_<Entity>.view.xml` | `<domain>-web` precompile `gen-page.xgen` |
| _templates JSON 渲染副产品 | codegen 渲染副产品 |

注意：其他域 deploy SQL（如 crm/log）只有其自身模型/模板触发时才再生成；改动若源自无关 WI（如 label 变更）应在报告中标注归属，不混入改名分母。

**构建漂移注意**：平台 SNAPSHOT 模板漂移可能让大量无关 `_gen` 文件出现 diff（实测 55 文件，源自模板 javadoc 变化）——逐文件甄别后 `git checkout --` 还原，只保留本次改名相关面。

## nonApplied 显式清单（残余，工具非目标）

种子 CSV（`_init-data`）、报表 input/output case CSV、e2e `.spec.ts`/`.flux-spec.ts`、CSV 头/EQL/TS 字符串面——roadmap 明文残余，改名后需人工/脚本同步并 grep 复核零残留。

## 验证闭环

- 工具面 + 手工面 + 再生成面与金样逐文件比对（replay 中 18/18 byte 级一致）。
- `grep -rn billingDate <module>` 源面零残留（CSV/e2e 显式残余除外）。
- 覆盖率**双口径披露**：严格（全部 31 文件分母）与调整（扣除显式 nonApplied 与归属无关面）并列，不得只报其一。
