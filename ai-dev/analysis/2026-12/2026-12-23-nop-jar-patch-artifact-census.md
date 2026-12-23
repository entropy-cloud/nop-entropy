# nop-jar-patch 真实产物普查与差异体积实测（Roadmap WI1 + WI2）

> Status: resolved
> Date: 2026-12-23
> Scope: nop-jar-patch Wave 0 证据；样本位于 `_tmp/jar-patch-samples/`
> Conclusion: 支持矩阵的布局事实与设计 §5 一致；Boot ≥3.2 恒含 `layers.idx`、war 实际不含 `classpath.idx`、Quarkus uber-jar 无嵌套 jar（扁平 DEFLATED）；O1 阈值裁定为「单 lib 升级 patch ≤ target 的 5%」，实测 1.55%。

## Context

- Roadmap WI1 要求对真实交付产物做条目级普查（条目数/嵌套/压缩/签名/索引文本/大小分布），WI2 要求 3 个升级场景的差异体积实测并裁定 O1 阈值。
- 本报告是 Wave 0 开工门（M0）的证据基础；裁定记录见 [2026-12-23-nop-jar-patch-wave0-decisions.md](2026-12-23-nop-jar-patch-wave0-decisions.md)。

## 样本集与复现

全部样本由 `_tmp/jar-patch-samples/` 下脚本复现：

| 样本 | 来源 | 复现 |
|---|---|---|
| `boot411-jar-default.jar` (22.2 MB) | Boot 4.1.1 + starter-web + jackson-databind | `mvn -f sample-app/pom.xml package` |
| `boot3411-jar-default.jar` (20.8 MB) | Boot 3.4.11 同工程 | `mvn -f sample-app/pom-3411.xml package` |
| `boot3411-jar-nolayers-stripped.jar` | 上者删除 `BOOT-INF/layers.idx`（见发现 F2） | pwsh `ZipArchive Update` 删条目 |
| `boot411-war-libprovided.war` / `boot411-war-nolibprovided.war` | Boot 4.1.1 war；tomcat provided/compile 切换 | `-Dsample.packaging=war [-Dtomcat.scope=compile]` |
| `boot3411-war-libprovided.war` | Boot 3.4.11 war | 同上 |
| `nop-cli-2.0.0-BETA.1.jar` (54 MB, Quarkus uber-jar) | `nop-runner/nop-cli/target` 已构建产物 | 仓内构建 |
| `nop-find-cli.jar` / `nop-find-core.jar` / `nop-rg-core.jar` | JDK 25 `mvn -f nop-tools/pom.xml -pl nop-rg/nop-rg-core,nop-find/nop-find-core,nop-find/nop-find-cli -am package`（thin jar，无自包含打包） | 仓内构建 |
| `plain-picocli.jar` (0.4 MB) / `plain-picocli-signed.jar`（jarsigner RSA 签名） | Maven Central picocli 4.7.7 | 复制 + keytool/jarsigner |

普查工具：`_tmp/jar-patch-samples/census.java`（java 单文件源启动；central directory 只读、递归嵌套 ≤4、输出条目数/压缩方法分布/签名/重复条目/`classpath.idx`/`layers.idx` 全文/SHA-256）。输出存 `_tmp/jar-patch-samples/census/*.txt`。

冒烟启动（消险性证据，非 Wave 3 WI30 的 patch 后启动实测）：`boot411-jar-default.jar`（:18321）与 `boot3411-jar-nolayers-stripped.jar`（:18322）经 `java -jar` 启动后 `GET /health` 均返回 200（启动日志存 `_tmp/jar-patch-samples/boot-out.txt` / `boot-err.txt`）。

## 普查发现（census findings）

### F1 Spring Boot 可执行 jar（Boot 4.1.1）

- 143 条目；36 个嵌套 lib jar 全部 **STORED**（loader 要求），其余 DEFLATED；无签名、无重复条目。
- `classpath.idx` 存在（`BOOT-INF/classpath.idx`，36 行，格式 `- "BOOT-INF/lib/xxx.jar"`，只列 jar 不列 classes），与设计 §5.2 一致。
- `layers.idx` 存在（10 行 4 层：dependencies/spring-boot-loader/snapshot-dependencies/application）；`application` 层**显式列出** `BOOT-INF/classpath.idx` 与 `BOOT-INF/layers.idx` 自身——证实设计 §5.2「不能假定目录前缀自动覆盖派生索引」。
- 父 pom 管理的双 Jackson 并存（tools.jackson 3.1.5 + com.fasterxml 2.21.5）。

### F2 Boot ≥3.2 恒写 `layers.idx`（重要）

- Boot 3.4.11 与 4.1.1 的 repackage 在 `<layers><includeLayerTools>false</includeLayerTools></layers>` 下**仍写入** `layers.idx`（两 jar 仅差 1 字节）。Boot 3.2 起该参数不再生效（对照两版插件 `Layers` 类：4.1.1 已删除 `includeLayerTools` 字段，配置即报 `Cannot find 'includeLayerTools'`）。
- 因此「无 layers」样本只能后处理剥离（`boot3411-jar-nolayers-stripped.jar`）；`--drop-layers` 的实际形态是「删除条目 + 无 manifest 属性需清理」，不是「阻止生成」。

### F3 Spring Boot war

- Boot 4.1.1 / 3.4.11 war **均不含 `classpath.idx` 与 `layers.idx`**（与设计「没有索引文件时不生成」一致；设计 §5.3 的 war 索引规则仅适用于确实带索引的 war 变体）。
- `lib-provided`：provided-scope tomcat 落 `WEB-INF/lib-provided/`（3 个 tomcat + 2 个 spring-boot-*），compile-scope 变体落 `WEB-INF/lib/`；两变体嵌套 jar 均为 STORED。
- war 根 artifact 172 条目（libprovided）/171（nolibprovided），签名无。

### F4 Quarkus uber-jar（nop-cli 2.0.0-BETA.1）

- 32,057 条目，全部 DEFLATED，**无嵌套 jar**（依赖以扁平 class 文件内嵌）；无签名、无重复条目、无索引文件。证实 §5.4「按 plain jar 处理」。

### F5 nop-find / nop-rg（thin jar）

- `nop-find-cli` 15 条目 / `nop-find-core` 30 / `nop-rg-core` 59；Maven 默认打包把目录条目写成 STORED（占 8–12 条）。无签名、无嵌套。仓内无自包含打包路径（README 用法为 thin jar + classpath）。

### F6 plain jar 与签名

- picocli 4.7.7：234 条目全 DEFLATED。jarsigner RSA 变体增加 `META-INF/CENSEVID.SF/.RSA` + manifest digest 属性（236 条目）；签名样本供 §5.6 strip/验证语义的 Wave 3 测试用。
- 全部样本无重复条目名（读取端重复拒绝不会误伤真实产物）。

## diff-measured（WI2 实测）

工具：`_tmp/jar-patch-samples/difftool.java`（条目 SHA-256 diff；patch 估算 = 变化条目在 target 中的 deflate 字节 + ~220B/条 manifest 开销）。

| 场景 | base→target | added/removed/replaced | patch 估算 | target 全量 | 比率 | 扫描耗时 |
|---|---|---|---|---|---|---|
| A 单依赖替换（snakeyaml 2.6→2.5） | boot411 default→snakeyaml25 | 1/1/2 | 343,829 B | 22,205,161 B | **1.55%** | 654 ms |
| B Boot 3.4.11→4.1.1 | boot3411→boot411 | 37/29/56 | 22,156,736 B | 22,205,174 B | **99.78%** | 1041 ms |
| C 内部类修改（1 个 class） | boot411 default→classchange | 0/0/2 | 3,423 B | 22,205,218 B | **0.02%** | 675 ms |

补充事实：场景 B 中 patch 估算几乎等于全量（Spring 6→7 + Jackson/tomcat 全换代），设计 §6.5 的 `replace-all` 择优与「patch > target×1.05 默认失败」规则正好覆盖；场景 A 中变化载荷 340 KB 里 snakeyaml 占绝大部分，`classpath.idx` 文本变化仅几字节级。

**O1 阈值裁定**：单 lib 升级场景 patch ≈ 被换 lib 的压缩大小（含该 lib 在 target 内的 deflate 字节）；对 ≥20 MB fat jar 实测 1.55%。裁定 O1「显著小于」为 **patch ≤ target 的 5%**（单 lib 场景），并以此作为 Wave 3 WI30 的实测验收线；全量升级场景不适用该阈值（预期走 replace-all / 建议直接分发完整产物）。

## Conclusion

- 支持矩阵（plain jar、Boot jar/war、Quarkus uber-jar、thin jar、签名 jar）事实齐备，与设计 §5 无冲突；F2/F3 为设计已隐含但首次实证的口径（Boot ≥3.2 恒含 layers.idx；war 默认无 classpath.idx）。
- O1 阈值：5%（单 lib 场景）。
- 后续工作：Wave 1 实现（roadmap WI11+）；两份 F2/F3 口径已并入 [decisions 报告](2026-12-23-nop-jar-patch-wave0-decisions.md)。

## Open Questions

- [ ] Boot 2.x（无恒定 layers.idx 的版本）是否需要样本支持——当前判定不需要（仓库与目标交付均为 3.x/4.x），Wave 3 前不再重开。

## References

- [nop-jar-patch-roadmap.md](../../backlog/nop-jar-patch-roadmap.md)
- [nop-jar-patch-design.md](../design/nop-jar-patch/nop-jar-patch-design.md)
- Spring Boot executable jar 规范：https://docs.spring.io/spring-boot/specification/executable-jar/nested-jars.html
- Spring Boot 层索引（efficient images）：https://docs.spring.io/spring-boot/3.5/reference/packaging/container-images/efficient-images.html
- 样本与工具：`_tmp/jar-patch-samples/`（`census.java`、`difftool.java`、`sample-app/`、`census/*.txt`）
