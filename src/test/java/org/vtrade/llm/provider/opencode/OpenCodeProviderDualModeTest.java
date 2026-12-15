package org.vtrade.llm.provider.opencode;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.controller.OpenCodeAuthController;
import org.vtrade.llm.model.ChatRequest;
import org.vtrade.llm.service.opencode.OpenCodeCredentials;
import org.vtrade.llm.service.opencode.OpenCodeCredentialStore;
import org.vtrade.llm.service.opencode.OpenCodeDeviceFlow;
import org.vtrade.llm.service.opencode.OpenCodeOAuthService;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OpenCodeProvider 双模式测试：OAuth token 优先、静态 key 兜底（Review Focus 5）
 * 附 OpenCodeAuthController 薄壳结构测试：authorize 响应结构、status 不泄露 token（Review Focus 4）
 */
class OpenCodeProviderDualModeTest {

    static HttpServer server;
    static String base;
    static final AtomicReference<String> capturedAuth = new AtomicReference<>("");

    @TempDir
    Path tempDir;

    @BeforeAll
    static void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", ex -> {
            capturedAuth.set(ex.getRequestHeaders().getFirst("Authorization"));
            byte[] b = "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(b);
            }
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stop() {
        server.stop(0);
    }

    private LlmProperties props() {
        LlmProperties props = new LlmProperties();
        LlmProperties.ProviderConfig c = new LlmProperties.ProviderConfig();
        c.setApiKey("staticKeyFromYml");
        c.setBaseUrl(base);
        c.setDefaultModel("m");
        Map<String, LlmProperties.ProviderConfig> providers = new HashMap<>();
        providers.put("opencode", c);
        props.setProviders(providers);
        return props;
    }

    private OpenCodeOAuthService mockService(String accessToken) {
        return new OpenCodeOAuthService(
                new OpenCodeCredentialStore(tempDir.resolve("cred.json")),
                new OpenCodeDeviceFlow("http://127.0.0.1:1")) {
            @Override
            public synchronized String getAccessToken() {
                return accessToken;
            }

            @Override
            public synchronized OAuthState status() {
                return accessToken != null ? OAuthState.AUTHORIZED : OAuthState.NEEDS_REAUTH;
            }

            @Override
            public synchronized OpenCodeCredentials currentCredentials() {
                // S4：返回带真实 token 的完整凭据对象，让 status 防泄露断言真正过token
                return accessToken != null
                        ? new OpenCodeCredentials(accessToken, "secret-rt-" + accessToken,
                        System.currentTimeMillis() + 600_000L, "zhangling@bitv.com", "wrk_t")
                        : null;
            }
        };
    }

    private ChatRequest req() {
        ChatRequest r = new ChatRequest();
        r.setMessages(new java.util.ArrayList<>(java.util.List.of(
                org.vtrade.llm.model.ChatMessage.user("hi"))));
        r.setSessionId("sess_t");
        return r;
    }

    @Test
    void authorizedUsesOauthTokenInAuthorizationHeader() {
        OpenCodeProvider p = new OpenCodeProvider(props(), mockService("oauthToken123"));
        p.chat(req()).block();
        assertEquals("Bearer oauthToken123", capturedAuth.get(), "OAuth 可用时出站必须带 OAuth token");
    }

    @Test
    void oauthUnavailableFallsBackToStaticYmlKey() {
        OpenCodeProvider p = new OpenCodeProvider(props(), mockService(null));
        p.chat(req()).block();
        assertEquals("Bearer staticKeyFromYml", capturedAuth.get(), "OAuth 不可用必须回落 yml 静态 key");
    }

    @Test
    void legacyConstructorKeepsPureStaticMode() {
        // 既有单参构造 = 纯静态模式（无 OAuth 依赖），既有调用方零破坏
        OpenCodeProvider p = new OpenCodeProvider(props());
        p.chat(req()).block();
        assertEquals("Bearer staticKeyFromYml", capturedAuth.get());
    }

    @Test
    void authorizeEndpointReturnsVerificationStructure() {
        OpenCodeOAuthService svc = new OpenCodeOAuthService(
                new OpenCodeCredentialStore(tempDir.resolve("cred.json")),
                new OpenCodeDeviceFlow("http://127.0.0.1:1")) {
            @Override
            public synchronized OpenCodeDeviceFlow.DeviceCodeStart startAuthorization() {
                return new OpenCodeDeviceFlow.DeviceCodeStart("dcT", "UT-1",
                        "https://opencode.ai/console/device?code=UT-1", 5,
                        System.currentTimeMillis() + 600_000L);
            }
        };
        OpenCodeAuthController controller = new OpenCodeAuthController(svc);
        var resp = controller.authorize();
        assertEquals(200, resp.getStatusCode().value());
        Map<String, Object> body = resp.getBody();
        assertEquals("https://opencode.ai/console/device?code=UT-1", body.get("verification_url"));
        assertEquals("UT-1", body.get("user_code"));
        assertTrue(body.get("expires_at") instanceof Number);
    }

    @Test
    void authorizeWhileAuthorizedReturnsConflictWithState() {
        OpenCodeOAuthService svc = new OpenCodeOAuthService(
                new OpenCodeCredentialStore(tempDir.resolve("cred.json")),
                new OpenCodeDeviceFlow("http://127.0.0.1:1")) {
            @Override
            public synchronized OpenCodeDeviceFlow.DeviceCodeStart startAuthorization() {
                throw new IllegalStateException("已授权，无需重复授权");
            }
        };
        OpenCodeAuthController controller = new OpenCodeAuthController(svc);
        var resp = controller.authorize();
        assertEquals(409, resp.getStatusCode().value());
        assertTrue(resp.getBody().containsKey("state"));
    }

    @Test
    void statusResponseContainsNoTokenFields() {
        OpenCodeAuthController controller = new OpenCodeAuthController(mockService("secret-at"));
        Map<String, Object> body = controller.status();
        assertFalse(body.containsKey("accessToken"), "status 绝不允许出现 accessToken");
        assertFalse(body.containsKey("refreshToken"), "status 绝不允许出现 refreshToken");
        String s = body.toString();
        assertFalse(s.contains("secret-at"), "status 响应不允许出现 access token 值");
        assertFalse(s.contains("secret-rt"), "status 响应不允许出现 refresh token 值");
        assertEquals("AUTHORIZED", body.get("state"));
        assertEquals("oauth", body.get("fallback"));
        assertEquals("zhangling@bitv.com", body.get("email"), "email 应正常展示");
    }
}
