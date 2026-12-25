# pending Wave 4 信封负例

信封结构负例（bad-envelope-extra-field / bad-envelope-version）需要 PatchSigner 的信封校验器
（roadmap WI36，Wave 4）才能断言 `NJP-SIGNATURE-ENVELOPE`；在信封校验器落地前它们不能进入
bad/ manifest fixture 套件（会被 manifest 层拒绝为 SCHEMA-UNKNOWN-FIELD，语义错位）。
Wave 4 落地信封校验时必须把这两个负例移回 bad/ 并纳入 FixtureSuiteTest。
