Q16: 错误码如何在 errors.xml 定义并抛出（NopException 用法）？
Answer:
1. 当前仓库错误码不再用 errors.xml，而是用 `*Errors.java` 接口定义：`ErrorCode ERR_ORDER_NOT_FOUND = ErrorCode.define("nop.err.order.not-found", "Order not found: {orderId}", ARG_ORDER_ID)`（docs-for-ai/02-core-guides/error-handling.md:49-60）。
2. 抛出：`throw new NopException(OrderErrors.ERR_ORDER_NOT_FOUND).param(OrderErrors.ARG_ORDER_ID, orderId);`（docs-for-ai/02-core-guides/error-handling.md:85-86）。
3. 包装底层异常：`throw new NopException(OrderErrors.ERR_ORDER_SYNC_FAILED, e).param(...)` 保留异常链（docs-for-ai/02-core-guides/error-handling.md:92-95）。
4. 错误码 ID 全平台唯一由 CI 门禁（duplicate-error-codes job，扫描全部 `*Errors.java` 与 `app.errors.yaml` 映射）保证（docs-for-ai/02-core-guides/error-handling.md:47）。
5. 模块内部增量代码可用模块异常类继承 NopException + 英文字符串消息，如 `public class NopAiException extends NopException`（docs-for-ai/02-core-guides/error-handling.md:118,134-136）；框架/公共 API 必须 NopException + ErrorCode + .param(...)（docs-for-ai/02-core-guides/error-handling.md:9）。
ToolCalls: 5
