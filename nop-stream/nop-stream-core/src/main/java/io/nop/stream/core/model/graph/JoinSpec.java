package io.nop.stream.core.model.graph;

import io.nop.api.core.annotations.data.DataBean;

/**
 * WI2 重开契约：join 结构参数 typed spec（graph-ir-and-builder-design.md §3.3
 * 结构参数投影规则——join window/timeout 必须有正反指纹例，暂留 params 的形式
 * 由本 spec 取代）。窗口与超时改变 join 匹配与持久状态布局，进入指纹哈希面
 * （WI4 接线）；本类型只承载声明值，不承载执行语义。
 */
@DataBean
public class JoinSpec {

    /**
     * join 窗口长度（毫秒）。null = 非窗口 join。
     */
    private Long windowMs;

    /**
     * 未匹配侧缓冲超时（毫秒）。改变超时即改变状态回收边界，进入指纹。
     */
    private Long timeoutMs;

    public Long getWindowMs() {
        return windowMs;
    }

    public void setWindowMs(Long windowMs) {
        this.windowMs = windowMs;
    }

    public Long getTimeoutMs() {
        return timeoutMs;
    }

    public void setTimeoutMs(Long timeoutMs) {
        this.timeoutMs = timeoutMs;
    }
}
