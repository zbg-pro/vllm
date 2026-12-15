package org.vtrade.llm.provider;

import org.junit.jupiter.api.Test;
import org.vtrade.llm.model.ChatRequest;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * provider 额外请求头钩子测试
 * 基类默认不带任何额外头；子类（如 opencode 需 x-opencode-session）按需覆盖
 */
class ProviderHeadersHookTest {

    /** 仅实现抽象方法的空壳子类，用于验证基类默认行为 */
    private static class BareProvider extends OpenAiCompatibleProvider {
        @Override
        protected String getApiKey() { return "k"; }

        @Override
        protected String getBaseUrl() { return "http://127.0.0.1:1/v1"; }

        @Override
        protected String getDefaultModel() { return "m"; }

        @Override
        public String getProviderCode() { return "bare"; }
    }

    @Test
    void baseHookReturnsEmptyByDefault() {
        BareProvider p = new BareProvider();
        Map<String, String> headers = p.providerHeaders(new ChatRequest());
        assertNotNull(headers);
        assertTrue(headers.isEmpty(), "基类默认不应携带任何额外头");
    }
}
