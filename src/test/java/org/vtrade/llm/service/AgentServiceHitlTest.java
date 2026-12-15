package org.vtrade.llm.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.*;
import org.vtrade.llm.tool.AskHumanTool;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * AgentService HITL (Human-in-the-Loop) 集成测试
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("AgentService HITL 人类确认流程测试")
class AgentServiceHitlTest {

    @Mock
    private AiGatewayService gatewayService;
    
    @Mock
    private ToolRegistry toolRegistry;
    
    @Mock
    private SessionMemoryService sessionMemoryService;
    
    @Mock
    private TokenMeterService tokenMeterService;

    private LlmProperties properties;
    private AgentService agentService;
    private PendingHumanSession pendingHumanSession;
    private AskHumanTool askHumanTool;

    @BeforeEach
    void setUp() {
        properties = new LlmProperties();
        LlmProperties.AgentConfig agentConfig = new LlmProperties.AgentConfig();
        agentConfig.setMaxIterations(10);
        properties.setAgent(agentConfig);
        
        pendingHumanSession = new PendingHumanSession();
        askHumanTool = new AskHumanTool();
        
        agentService = new AgentService();
        // 使用反射注入依赖
        injectField(agentService, "gatewayService", gatewayService);
        injectField(agentService, "toolRegistry", toolRegistry);
        injectField(agentService, "properties", properties);
        injectField(agentService, "pendingHumanSession", pendingHumanSession);
    }

    @Test
    @DisplayName("askHuman 工具调用后返回 needs_human_input")
    void testAskHumanPause() {
        // 准备：LLM 返回 askHuman 工具调用
        ChatResponse llmResponse = ChatResponse.builder()
                .content(null)
                .toolCalls(Arrays.asList(
                        ToolCall.builder()
                                .id("call_1")
                                .function(ToolCall.FunctionCall.builder()
                                        .name("askHuman")
                                        .arguments("{\"question\":\"请选择认证方案？\",\"options\":[\"JWT\",\"Session\"]}")
                                        .build())
                                .build()
                ))
                .build();

        when(gatewayService.chat(any())).thenReturn(reactor.core.publisher.Mono.just(llmResponse));
        
        // mock toolRegistry.getAllDefinitions() 返回非空列表
        List<ToolDefinition> toolDefs = Arrays.asList(
                ToolDefinition.builder()
                        .type("function")
                        .function(ToolDefinition.FunctionDef.builder()
                                .name("askHuman")
                                .description("询问用户")
                                .build())
                        .build()
        );
        when(toolRegistry.getAllDefinitions()).thenReturn(toolDefs);

        // 执行
        ChatRequest request = ChatRequest.builder()
                .provider("openai")
                .model("gpt-4")
                .messages(Arrays.asList(
                        ChatMessage.builder().role("user").content("帮我设计登录功能").build()
                ))
                .build();

        var result = agentService.agentChat(request).block();

        // 验证
        assertNotNull(result);
        assertEquals("needs_human_input", result.getFinishReason());
        assertNotNull(result.getHumanQuestion());
        assertEquals("请选择认证方案？", result.getHumanQuestion().getQuestion());
        assertTrue(pendingHumanSession.exists(result.getHumanQuestion().getSessionId()));
    }

    @Test
    @DisplayName("会话保存后可查询")
    void testPendingSessionSave() {
        ChatRequest request = ChatRequest.builder()
                .provider("openai")
                .messages(new ArrayList<>())
                .build();
        
        HumanQuestion question = HumanQuestion.builder()
                .question("确认继续？")
                .options(Arrays.asList("是", "否"))
                .build();

        pendingHumanSession.save("test-session-1", request, question);

        assertTrue(pendingHumanSession.exists("test-session-1"));
        var pending = pendingHumanSession.get("test-session-1");
        assertNotNull(pending);
        assertEquals("确认继续？", pending.getQuestion().getQuestion());
    }

    @Test
    @DisplayName("会话移除后不存在")
    void testPendingSessionRemove() {
        ChatRequest request = ChatRequest.builder()
                .provider("openai")
                .messages(new ArrayList<>())
                .build();
        
        HumanQuestion question = HumanQuestion.builder()
                .question("确认？")
                .build();

        pendingHumanSession.save("test-session-2", request, question);
        assertTrue(pendingHumanSession.exists("test-session-2"));
        
        pendingHumanSession.remove("test-session-2");
        assertFalse(pendingHumanSession.exists("test-session-2"));
    }

    // 辅助方法：反射注入字段
    private void injectField(Object target, String fieldName, Object value) {
        try {
            var field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(target, value);
        } catch (Exception e) {
            throw new RuntimeException("Failed to inject field: " + fieldName, e);
        }
    }
}
