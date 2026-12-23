Q1: NopAuthUser 的 GraphQL query 有哪些？
Answer:
NopAuthUser 的服务接口由 `_NopAuthUser.xbiz` 定义，它通过 `<biz-gen:DefaultBizGenExtends xpl:lib="/nop/core/xlib/biz-gen.xlib" forEntity="true">` 自动生成标准 CRUD 查询（nop-auth/nop-auth-service/src/main/resources/_vfs/nop/auth/model/NopAuthUser/_NopAuthUser.xbiz:2-10）。
biz-gen.xlib 中生成的 query 包括：`findPageBase`（nop-kernel/nop-xlang/src/main/resources/_vfs/nop/core/xlib/biz-gen.xlib:129）、`findPage`（:142）、`findList`（:145）、`findFirst`（:149）、`get`（:153）、`batchGet`（:168）等，参数为 QueryBean。
即在 GraphQL 层暴露的即 `NopAuthUser__findPage / findList / findFirst / get / batchGet` 一族查询，由 `DefaultBizGenExtends` 按 forEntity="true" 批量生成（nop-auth/nop-auth-service/src/main/resources/_vfs/nop/auth/model/NopAuthUser/_NopAuthUser.xbiz:5-8）。
手写的扩展 biz 定义在 `NopAuthUser.xbiz` 中通过 `x:extends` 合并生成层（nop-auth/nop-auth-service/src/main/resources/_vfs/nop/auth/model/NopAuthUser/NopAuthUser.xbiz）。
ToolCalls: 6
