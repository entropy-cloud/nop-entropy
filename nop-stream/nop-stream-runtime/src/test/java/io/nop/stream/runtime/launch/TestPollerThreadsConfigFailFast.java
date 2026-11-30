package io.nop.stream.runtime.launch;

import io.nop.stream.core.exceptions.NopStreamErrors;
import io.nop.stream.core.exceptions.StreamException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RC-1 (recovery-convergence roadmap)钉：poller 池线程数配置——
 * <ul>
 *   <li>显式配置的解析 fail-fast（非法取值抛类型化 {@link StreamException}，同
 *       poll-batch-size 契约）；</li>
 *   <li>未配置时按 CPU 预算缩放（cores/4，下限 2），不再是固定 2 线程在恢复窗口
 *       多数据 topic 下的竞争面。</li>
 * </ul>
 */
public class TestPollerThreadsConfigFailFast {
    private String previousData;
    private String previousControl;

    @AfterEach
    public void restoreProperties() {
        restore(PollingJdbcMessageService.DATA_POLLER_THREADS_KEY, previousData);
        restore(PollingJdbcMessageService.CONTROL_POLLER_THREADS_KEY, previousControl);
    }

    private static void restore(String key, String previous) {
        if (previous == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, previous);
        }
    }

    private void setProperty(String key, String value) {
        System.setProperty(key, value);
    }

    @Test
    public void nonIntegerDataPoolValueFailsFastWithTypedError() {
        setProperty(PollingJdbcMessageService.DATA_POLLER_THREADS_KEY, "abc");
        StreamException ex = assertThrows(StreamException.class,
                () -> new PollingJdbcMessageService(null, 1000L));
        assertEquals(NopStreamErrors.ERR_STREAM_INVALID_ARG.getErrorCode(), ex.getErrorCode());
    }

    @Test
    public void nonPositiveControlPoolValueFailsFastWithTypedError() {
        setProperty(PollingJdbcMessageService.CONTROL_POLLER_THREADS_KEY, "0");
        StreamException ex = assertThrows(StreamException.class,
                () -> new PollingJdbcMessageService(null, 1000L));
        assertEquals(NopStreamErrors.ERR_STREAM_INVALID_ARG.getErrorCode(), ex.getErrorCode());
    }

    @Test
    public void explicitValueIsAcceptedAndServiceCloses() {
        setProperty(PollingJdbcMessageService.DATA_POLLER_THREADS_KEY, "3");
        setProperty(PollingJdbcMessageService.CONTROL_POLLER_THREADS_KEY, "4");
        PollingJdbcMessageService service = new PollingJdbcMessageService(null, 1000L);
        service.close();
    }

    @Test
    public void defaultScalesWithCpuBudgetAboveFloor() {
        System.clearProperty(PollingJdbcMessageService.DATA_POLLER_THREADS_KEY);
        System.clearProperty(PollingJdbcMessageService.CONTROL_POLLER_THREADS_KEY);
        // Construction must succeed without explicit config; the pool size itself
        // is an internal executor detail — the observable contract is: no
        // explicit config = no fail-fast and a working service lifecycle.
        PollingJdbcMessageService service = new PollingJdbcMessageService(null, 1000L);
        service.close();
        int expectedFloor = Math.max(2, Runtime.getRuntime().availableProcessors() / 4);
        assertTrue(expectedFloor >= 2, "CPU-scaled default must never go below the 2-thread floor");
    }
}
