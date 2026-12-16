package io.nop.rpc.client;

import io.nop.api.core.annotations.autotest.NopTestConfig;
import io.nop.autotest.junit.JunitBaseTestCase;
import io.nop.http.api.client.IHttpClient;
import io.nop.http.api.support.DelegateHttpClient;
import io.nop.http.client.oauth.HttpClientAuthConfig;
import io.nop.http.client.oauth.HttpClientAuthConfigs;
import io.nop.http.client.oauth.enhancer.AddAccessTokenHttpClientEnhancer;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@NopTestConfig(testBeansFile = "classpath:test.beans.xml", localDb = true)
public class TestRpcClient extends JunitBaseTestCase {
    @Inject
    IHttpClient httpClient;

    /**
     * oauth 增强器（sort-order=10）先包装、trace 增强器（plan 2598 Phase 1，缺省
     * sort-order=100）后包装——注入的最外层实现不再保证是 oauth EnhancedClient，
     * 断言改为沿 DelegateHttpClient 链定位 oauth 层。
     */
    @Test
    public void testClient() throws Exception {
        AddAccessTokenHttpClientEnhancer.EnhancedClient client = findEnhancedClient(httpClient);
        assertNotNull(client, "oauth EnhancedClient must be in the enhancer chain: "
                + (httpClient == null ? "null" : httpClient.getClass().getName()));

        HttpClientAuthConfigs configs = client.getAuthConfigs();
        HttpClientAuthConfig config = configs.getHttpClientConfigForUrl("http://localhost:9090").getValue();
        assertEquals("auth1", config.getOauthProvider());
    }

    static AddAccessTokenHttpClientEnhancer.EnhancedClient findEnhancedClient(IHttpClient client) throws Exception {
        for (IHttpClient c = client; c != null; ) {
            if (c instanceof AddAccessTokenHttpClientEnhancer.EnhancedClient)
                return (AddAccessTokenHttpClientEnhancer.EnhancedClient) c;
            if (!(c instanceof DelegateHttpClient))
                return null;
            java.lang.reflect.Field f = DelegateHttpClient.class.getDeclaredField("httpClient");
            f.setAccessible(true);
            c = (IHttpClient) f.get(c);
        }
        return null;
    }
}
