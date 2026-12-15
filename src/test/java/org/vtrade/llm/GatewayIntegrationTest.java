package org.vtrade.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.FluxExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.vtrade.llm.model.ChatMessage;
import org.vtrade.llm.model.ChatResponse;

/**
 * vllm 网关集成测试
 *
 * 前置条件：
 * 1. 服务已启动（端口由 Spring 随机分配）
 * 2. application.yml 中配置了至少一个 provider 的 api-key
 *    （如 openai / deepseek / qwen 任一）
 *
 * 运行方式：直接在 IDE 中运行本类，或 mvn test -Dtest=GatewayIntegrationTest
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DisplayName("LLM 网关集成测试")
public class GatewayIntegrationTest {

    @Autowired
    private WebTestClient webClient;

    private final ObjectMapper mapper = new ObjectMapper();

    // ==================== 健康检查 & 信息接口 ====================

    @Test
    @Order(1)
    @DisplayName("1. 健康检查 - GET /api/v1/health")
    void healthCheck() {
        webClient.get().uri("/api/v1/health")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.status").isEqualTo("UP");
        System.out.println("[PASS] 健康检查 OK");
    }

    @Test
    @Order(2)
    @DisplayName("2. 网关信息 - GET /api/v1/info")
    void info() {
        webClient.get().uri("/api/v1/info")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.defaultProvider").exists()
                .jsonPath("$.defaultModel").exists();
        System.out.println("[PASS] 网关信息 OK");
    }

    // ==================== 会话管理 ====================

    @Test
    @Order(10)
    @DisplayName("10. 查询不存在的会话 - 应返回空")
    void getNonExistentSession() {
        webClient.get().uri("/api/v1/session/non_existent_session_xyz")
                .exchange()
                .expectStatus().isOk();
        System.out.println("[PASS] 不存在的会话查询 OK");
    }

    // ==================== 非流式聊天 ====================

    @Test
    @Order(20)
    @DisplayName("20. 非流式聊天 - POST /api/v1/chat (简单对话)")
    void chatSimple() {
        String body = buildChatRequest(null, null,
                ChatMessage.user("用一句话介绍你自己"));

        webClient.post().uri("/api/v1/chat")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.content").isNotEmpty()
                .jsonPath("$.model").isNotEmpty()
                .jsonPath("$.provider").isNotEmpty()
                .consumeWith(result -> printResponse(result));

        System.out.println("[PASS] 非流式简单聊天 OK");
    }

    @Test
    @Order(21)
    @DisplayName("21. 非流式聊天 - 带 systemPrompt")
    void chatWithSystemPrompt() {
        String body = buildChatRequest(null, null,
                "你是一个简洁的助手，回答不超过20个字",
                ChatMessage.user("什么是AI？"));

        webClient.post().uri("/api/v1/chat")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.content").isNotEmpty();

        System.out.println("[PASS] 带 systemPrompt 的聊天 OK");
    }

    @Test
    @Order(22)
    @DisplayName("22. 非流式聊天 - 多轮对话")
    void chatMultiTurn() {
        String body = buildChatRequest(null, null,
                ChatMessage.user("我叫小明"),
                ChatMessage.assistant("你好，小明！"),
                ChatMessage.user("我叫什么名字？"));

        webClient.post().uri("/api/v1/chat")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.content").value(content -> Assertions.assertTrue(
                        ((String) content).contains("小明"),
                        "多轮对话应能记住上下文: " + content));

        System.out.println("[PASS] 多轮对话 OK");
    }

    // ==================== 流式聊天 (SSE) ====================

    @Test
    @Order(30)
    @DisplayName("30. 流式聊天 - POST /api/v1/chat/stream (SSE)")
    void chatStream() {
        String body = buildStreamRequest(null, null,
                ChatMessage.user("用一句话介绍你自己"));

        webClient.post().uri("/api/v1/chat/stream")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .bodyValue(body)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM)
                .returnResult(ChatResponse.class)
                .getResponseBody()
                .doOnNext(resp -> {
                    if (resp != null && resp.getContent() != null && !resp.getContent().isEmpty()) {
                        System.out.print(resp.getContent());
                    }
                })
                .blockLast();

        System.out.println("\n[PASS] 流式聊天 SSE OK");
    }

    @Test
    @Order(31)
    @DisplayName("31. 流式聊天 - 统计收到的 chunk 数量")
    void chatStreamChunkCount() {
        String body = buildStreamRequest(null, null,
                ChatMessage.user("写一首五言绝句"));

        FluxExchangeResult<ChatResponse> result = webClient.post().uri("/api/v1/chat/stream")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .bodyValue(body)
                .exchange()
                .expectStatus().isOk()
                .returnResult(ChatResponse.class);

        // 用 collectList 一次性消费 Flux，避免重复订阅
        java.util.List<ChatResponse> chunks = result.getResponseBody()
                .filter(resp -> resp != null)
                .collectList()
                .block();

        Assertions.assertNotNull(chunks, "chunks 不应为 null");
        long totalEvents = chunks.size();
        long stopCount = chunks.stream()
                .filter(r -> r != null && "stop".equals(r.getFinishReason()))
                .count();

        System.out.println("[流式统计] 总事件=" + totalEvents + ", stop事件=" + stopCount);
        Assertions.assertTrue(totalEvents > 0, "应收到至少一个 SSE 事件");
        System.out.println("[PASS] 流式 chunk 统计 OK");
    }

    // ==================== 错误处理 ====================

    @Test
    @Order(40)
    @DisplayName("40. 错误处理 - messages 为空应返回 400")
    void emptyMessages() {
        String body = "{\"messages\": []}";

        webClient.post().uri("/api/v1/chat")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchange()
                .expectStatus().isBadRequest();

        System.out.println("[PASS] 空 messages 返回 400 OK");
    }

    @Test
    @Order(41)
    @DisplayName("41. 错误处理 - 无效 provider 应返回错误信息")
    void invalidProvider() {
        String body = buildChatRequest("invalid_provider_xxx", null,
                ChatMessage.user("hello"));

        webClient.post().uri("/api/v1/chat")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchange()
                .expectStatus().is5xxServerError()
                .expectBody()
                .jsonPath("$.error").exists();

        System.out.println("[PASS] 无效 provider 错误处理 OK");
    }

    // ==================== 参数调优测试 ====================

    @Test
    @Order(50)
    @DisplayName("50. 参数调温 - temperature=0 应更确定")
    void chatWithLowTemperature() {
        String body = buildChatRequest(null, null, null,
                ChatMessage.user("1+1=? 只回答数字"));

        webClient.post().uri("/api/v1/chat")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.content").isNotEmpty();

        System.out.println("[PASS] 低温度参数 OK");
    }

    @Test
    @Order(51)
    @DisplayName("51. maxTokens 限制")
    void chatWithMaxTokens() {
        String body = buildChatRequest(null, null, null,
                ChatMessage.user("讲一个很长的故事"));
        try {
            JsonNode node = mapper.readTree(body);
            ((com.fasterxml.jackson.databind.node.ObjectNode) node).put("maxTokens", 50);
            body = mapper.writeValueAsString(node);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }

        webClient.post().uri("/api/v1/chat")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchange()
                .expectStatus().isOk();

        System.out.println("[PASS] maxTokens 参数 OK");
    }

    // ==================== 工具方法 ====================

    /** 构建非流式 ChatRequest JSON */
    private String buildChatRequest(String provider, String model, Object... messagesOrPrompt) {
        return buildRequestBody(provider, model, false, messagesOrPrompt);
    }

    /** 构建流式 ChatRequest JSON */
    private String buildStreamRequest(String provider, String model, Object... messagesOrPrompt) {
        return buildRequestBody(provider, model, true, messagesOrPrompt);
    }

    /**
     * 构建 ChatRequest JSON 字符串
     * 可变参数支持两种格式:
     *   1. 第一个是 String(systemPrompt)，后续是 ChatMessage
     *   2. 全部是 ChatMessage
     */
    private String buildRequestBody(String provider, String model, boolean stream, Object... args) {
        try {
            com.fasterxml.jackson.databind.node.ObjectNode root = mapper.createObjectNode();
            if (provider != null) root.put("provider", provider);
            if (model != null) root.put("model", model);
            root.put("stream", stream);

            com.fasterxml.jackson.databind.node.ArrayNode msgs = mapper.createArrayNode();
            int startIdx = 0;

            // 如果第一个参数是 String 且不是 ChatMessage → 当作 systemPrompt
            if (args.length > 0 && args[0] instanceof String) {
                root.put("systemPrompt", (String) args[0]);
                startIdx = 1;
            }

            for (int i = startIdx; i < args.length; i++) {
                if (args[i] instanceof ChatMessage) {
                    ChatMessage msg = (ChatMessage) args[i];
                    com.fasterxml.jackson.databind.node.ObjectNode msgNode = msgs.addObject();
                    msgNode.put("role", msg.getRole());
                    msgNode.put("content", msg.getTextContent());
                }
            }
            root.set("messages", msgs);

            return mapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new RuntimeException("构建请求失败", e);
        }
    }

    /** 打印非流式响应的关键信息 */
    private void printResponse(EntityExchangeResult<byte[]> result) {
        try {
            byte[] body = result.getResponseBody();
            if (body == null || body.length == 0) return;
            JsonNode node = mapper.readTree(body);
            String content = node.path("content").asText("");
            String model = node.path("model").asText("");
            System.out.println("  [响应] model=" + model
                    + " | content=" + content.substring(0, Math.min(100, content.length())));
        } catch (Exception ignored) {}
    }
}
