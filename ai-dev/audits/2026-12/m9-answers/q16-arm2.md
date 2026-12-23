Q16: 错误码如何在 errors.xml 定义并抛出（NopException 用法）？
Answer:
错误码按模块定义在常量接口中：`interface BizErrors { ErrorCode ERR_BIZ_UNKNOWN_ACTION = define("nop.err.biz.unknown-action", "对象[{bizObjName}]不支持操作[{actionName}]", ...); }`（nop-service-framework/nop-biz/src/main/java/io/nop/biz/BizErrors.java:14、96）。
错误码与消息的映射经 ErrorMessageManager 注册：`addErrorCodeMappings(Map<String,ErrorCodeMapping>)`，加载自虚拟文件系统 `{moduleId}/conf/app.errors.yaml`（ErrorCodeMappingsLoader.java:44-54），运行期可按 errorCode?param=value 细化映射（ErrorMessageManager.java:72-96）。
抛出用法：`throw new NopException(OrderErrors.ERR_ORDER_NOT_FOUND).param(ARG_XXX, ...)`，带 cause 时 `new NopException(Errors.X, e)`（docs-for-ai/02-core-guides/error-handling.md:85-93）；BizModel 抛出的 NopException 由框架转结构化错误响应（error-handling.md:219-237）。
ToolCalls: 4
