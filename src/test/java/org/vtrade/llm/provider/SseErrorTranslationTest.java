package org.vtrade.llm.provider;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.ChatRequest;
import org.vtrade.llm.model.ChatResponse;
import org.vtrade.llm.provider.opencode.OpenCodeProvider;
import reactor.test.StepVerifier;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 上游 SSE/同步错误行友好翻译测试
 * 上游错误 JSON 不带 data: 前缀直接出现在 SSE 体内时，此前只打 DEBUG、前端无感知；
 * 现要求翻译为明确中文提示的事件发射，正常 data 行不受影响。
 */
class SseErrorTranslationTest {

    static HttpServer server;
    static String base;
    static final AtomicReference<String> bodyRef = new AtomicReference<>("");

    @BeforeAll
    static void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", ex -> {
            byte[] b = bodyRef.get().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/event-stream");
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

    private OpenCodeProvider provider() {
        LlmProperties props = new LlmProperties();
        LlmProperties.ProviderConfig c = new LlmProperties.ProviderConfig();
        c.setApiKey("k");
        c.setBaseUrl(base);
        c.setDefaultModel("m");
        Map<String, LlmProperties.ProviderConfig> providers = new HashMap<>();
        providers.put("opencode", c);
        props.setProviders(providers);
        return new OpenCodeProvider(props);
    }

    private ChatRequest req() {
        ChatRequest r = new ChatRequest();
        r.setMessages(new java.util.ArrayList<>(java.util.List.of(
                org.vtrade.llm.model.ChatMessage.user("hi"))));
        r.setSessionId("sess_e");
        return r;
    }

    private List<ChatResponse> streamOnce(String body) {
        bodyRef.set(body);
        return provider().chatStream(req()).collectList().block(java.time.Duration.ofSeconds(10));
    }

    private void assertStreamErrorContains(String body, String expected) {
        List<ChatResponse> list = streamOnce(body);
        assertTrue(list.stream().anyMatch(r -> r.getError() != null && r.getError().getMessage().contains(expected)),
                "应发射含「" + expected + "」的错误事件，实际: " + list);
    }

    @Test
    void permissionErrorTranslatedWithOriginalMessage() {
        assertStreamErrorContains(
                "{\"type\":\"error\",\"error\":{\"type\":\"permission_error\",\"message\":\"subscription ended\"}}",
                "订阅不可用");
        assertStreamErrorContains(
                "{\"type\":\"error\",\"error\":{\"type\":\"permission_error\",\"message\":\"subscription ended\"}}",
                "subscription ended");
    }

    @Test
    void freeUsageLimitTranslated() {
        assertStreamErrorContains(
                "{\"type\":\"error\",\"error\":{\"type\":\"FreeUsageLimitError\",\"message\":\"Free usage limit reached\"}}",
                "免费额度已用完");
    }

    @Test
    void apiKeyExpiredTranslated() {
        assertStreamErrorContains(
                "{\"type\":\"error\",\"error\":{\"type\":\"api_key_expired\",\"message\":\"expired\"}}",
                "Console 重建");
    }

    @Test
    void missingSessionIdTranslated() {
        assertStreamErrorContains(
                "{\"type\":\"error\",\"error\":{\"type\":\"MissingSessionID\",\"message\":\"Missing API key or session\"}}",
                "缺少会话标识");
    }

    @Test
    void unknownErrorKeepsOriginalWithPrefix() {
        assertStreamErrorContains(
                "{\"type\":\"error\",\"error\":{\"type\":\"WeirdThing\",\"message\":\"boom\"}}",
                "上游错误：");
        assertStreamErrorContains(
                "{\"type\":\"error\",\"error\":{\"type\":\"WeirdThing\",\"message\":\"boom\"}}",
                "boom");
    }

    @Test
    void normalDataLinesUnaffected() {
        bodyRef.set("data: {\"choices\":[{\"delta\":{\"content\":\"hello\"}}]}\n\n"
                + "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
                + "data: [DONE]\n\n");
        List<ChatResponse> list = provider().chatStream(req())
                .collectList().block(java.time.Duration.ofSeconds(10));
        assertTrue(list.stream().anyMatch(r -> "hello".equals(r.getContent())), "正常 data 行必须照常发射: " + list);
        assertTrue(list.stream().noneMatch(r -> r.getError() != null), "正常流不得误报错误");
    }

    @Test
    void keepAliveCommentLinesIgnored() {
        bodyRef.set(": keep-alive\n\n" + "data: [DONE]\n\n");
        List<ChatResponse> list = provider().chatStream(req())
                .collectList().block(java.time.Duration.ofSeconds(10));
        assertTrue(list.stream().noneMatch(r -> r.getError() != null), "注释行不得误报: " + list);
    }

    @Test
    void errorNullIgnored() {
        // S1 回归：上游心跳/统计行可能带显式 error:null，不得误杀流
        bodyRef.set("{\"error\":null}\n\n" + "data: [DONE]\n\n");
        List<ChatResponse> list = provider().chatStream(req())
                .collectList().block(java.time.Duration.ofSeconds(10));
        assertTrue(list.stream().noneMatch(r -> r.getError() != null), "error:null 不得误报: " + list);
    }

    @Test
    void permissionErrorTruncatesLongOriginalMessage() {
        String longMsg = "x".repeat(300);
        assertStreamErrorContains(
                "{\"type\":\"error\",\"error\":{\"type\":\"permission_error\",\"message\":\"" + longMsg + "\"}}",
                "订阅不可用");
    }

    @Test
    void syncChatErrorAlsoTranslated() {
        bodyRef.set("{\"type\":\"error\",\"error\":{\"type\":\"FreeUsageLimitError\",\"message\":\"limit\"}}");
        StepVerifier.create(provider().chat(req()))
                .assertNext(resp -> assertTrue(
                        resp.getError() != null && resp.getError().getMessage().contains("免费额度已用完"),
                        "同步路径同样翻译: " + resp.getError()))
                .verifyComplete();
    }
}
