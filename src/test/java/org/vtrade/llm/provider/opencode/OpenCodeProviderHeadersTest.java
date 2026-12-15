package org.vtrade.llm.provider.opencode;

import org.junit.jupiter.api.Test;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.ChatRequest;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * OpenCodeProvider 会话头测试
 * opencode /go 端点要求 chat 请求携带 x-opencode-session（每会话稳定 ID，官方文档 console/go）
 */
class OpenCodeProviderHeadersTest {

    private OpenCodeProvider provider() {
        LlmProperties props = new LlmProperties();
        LlmProperties.ProviderConfig c = new LlmProperties.ProviderConfig();
        c.setApiKey("k");
        c.setBaseUrl("http://127.0.0.1:1/v1");
        c.setDefaultModel("m");
        Map<String, LlmProperties.ProviderConfig> providers = new HashMap<>();
        providers.put("opencode", c);
        props.setProviders(providers);
        return new OpenCodeProvider(props);
    }

    @Test
    void carriesStableSessionIdWhenPresent() {
        ChatRequest req = new ChatRequest();
        req.setSessionId("sess_1796700805288");
        Map<String, String> headers = provider().providerHeaders(req);
        assertEquals("sess_1796700805288", headers.get("x-opencode-session"));
    }

    @Test
    void anonymousFallbackStillStable() {
        OpenCodeProvider p = provider();
        ChatRequest a = new ChatRequest();
        ChatRequest b = new ChatRequest();
        // 同一实例（Spring 单例）内无会话调用共享稳定值，满足官方 stable 语义
        String v1 = p.providerHeaders(a).get("x-opencode-session");
        String v2 = p.providerHeaders(b).get("x-opencode-session");
        assertEquals(v1, v2);
    }
}
