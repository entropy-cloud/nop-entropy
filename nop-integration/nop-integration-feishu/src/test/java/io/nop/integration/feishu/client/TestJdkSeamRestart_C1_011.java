package io.nop.integration.feishu.client;

import io.nop.integration.feishu.NopFeishuException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 4.3-C1-011 (plan 2560 adjudication M family) restart pin: after {@code close()}
 * (invoked on the FeishuClient.stop path), the owned JDK HttpClient must be lazily
 * rebuilt on next use so the stop→start restart path works. Before the fix the
 * closed JDK HttpClient made every subsequent call fail permanently (half-started
 * dead state). Verified offline: a rebuild turns the post-close failure into a
 * connection failure (NopFeishuException), not a permanent IllegalStateException.
 */
@Timeout(30)
public class TestJdkSeamRestart_C1_011 {

    @Test
    public void httpApiUsableAfterClose() {
        JdkFeishuHttpApi api = new JdkFeishuHttpApi();
        api.setBaseUrl("http://127.0.0.1:1"); // refused port — offline, fails fast
        api.close();

        // post-close use must fail as a connection error, not "client already closed"
        NopFeishuException e = assertThrows(NopFeishuException.class,
                () -> api.getStreamEndpoint("app", "secret"));
        assertTrue(!(e.getCause() instanceof IllegalStateException),
                "HttpClient must be rebuilt after close, not reused in closed state");
    }

    @Test
    public void transportConnectAfterCloseRebuildsClient() {
        JdkStreamTransport transport = new JdkStreamTransport();
        transport.close();

        // post-close connect must attempt a fresh (rebuilt) client — connection error,
        // not a permanent IllegalStateException from the closed HttpClient
        NopFeishuException e = assertThrows(NopFeishuException.class,
                () -> transport.connect(URI.create("ws://127.0.0.1:1/x"), null));
        assertTrue(!(e.getCause() instanceof IllegalStateException),
                "HttpClient must be rebuilt after close, not reused in closed state");
    }
}
