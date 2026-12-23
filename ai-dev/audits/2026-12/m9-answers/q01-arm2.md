Q1: NopAuthUser 的 GraphQL query 有哪些？
Answer:
NopAuthUser 的 GraphQL query 字段由 CrudBizModel 标准动作自动生成，包括：get(id)、deleted_get(id)、batchGet(ids,ignoreUnknown)、findPage、active_findPage、deleted_findPage、findList、findCount、findFirst、findTreeEntityPage、findTreeEntityList、findRoots、findPageForTree、findListForTree，以及业务自定义查询 getUserByOpenId、asDict、getMfaStatus、listTrustedDevices、listWebauthnCredentials 等。
均定义在生成的 schema 中，形如 `NopAuthUser__findPage(query:QueryBeanInput) : PageBean_NopAuthUser`（对象名与动作名以双下划线连接）。
ToolCalls: 4
