package org.vtrade.llm.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.*;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import jakarta.annotation.PostConstruct;
import java.util.*;

/**
 * Multi-Agent 编排服务 — Orchestrator-Worker 模式
 * <p>
 * 核心思想：编排者（Orchestrator）是一个特殊的 Agent，它的"工具"不是原子操作，
 * 而是其他子 Agent。每个子 Agent 有自己的角色 Prompt + 专属工具集，
 * 独立执行 ReAct 循环后返回分析结论。编排者收集所有子 Agent 的结论，综合输出。
 * <p>
 * 调用链：
 * <pre>
 * 用户提问
 *   → 编排者 LLM 判断需要哪些子 Agent（返回 tool_calls）
 *   → 对每个子 Agent：
 *       构建 sub-ChatRequest（agent 专属 Prompt + allowedTools）
 *       → agentService.agentChat(subRequest)（嵌套 ReAct 循环）
 *       → 子 Agent 独立调工具、分析、返回结论文字
 *   → 编排者 LLM 看到所有子 Agent 的结论，综合回答
 * </pre>
 */
@Slf4j
@Service
public class AgentOrchestrator {

    @Autowired
    private AiGatewayService gatewayService;

    @Autowired
    private AgentService agentService;

    @Autowired
    private ToolRegistry toolRegistry;

    @Autowired
    private LlmProperties properties;

    private final ObjectMapper mapper = new ObjectMapper();

    /** 子 Agent 定义（从配置加载） */
    private List<AgentDefinition> agentDefinitions;

    /** 快速查找：agent name → definition */
    private Map<String, AgentDefinition> agentMap;

    @PostConstruct
    public void init() {
        LlmProperties.MultiAgentConfig config = properties.getMultiAgent();
        agentDefinitions = config.getAgents();
        if (agentDefinitions == null) {
            agentDefinitions = new ArrayList<>();
        }

        agentMap = new LinkedHashMap<>();
        for (AgentDefinition def : agentDefinitions) {
            agentMap.put(def.getName(), def);
        }

        if (config.isEnabled() && !agentDefinitions.isEmpty()) {
            log.info("[Orchestrator] Multi-Agent enabled, {} sub-agents: {}",
                    agentDefinitions.size(), agentMap.keySet());
        } else {
            log.info("[Orchestrator] Multi-Agent disabled or no agents configured");
        }
    }

    /**
     * 多 Agent 是否可用
     */
    public boolean isEnabled() {
        return properties.getMultiAgent().isEnabled() && !agentDefinitions.isEmpty();
    }

    /**
     * 获取已配置的子 Agent 定义列表
     */
    public List<AgentDefinition> getAgentDefinitions() {
        return agentDefinitions;
    }

    /**
     * Multi-Agent 编排聊天入口
     * <p>
     * 编排者将用户问题分配给合适的子 Agent，
     * 收集所有子 Agent 的分析结论后综合回答。
     *
     * @param request 用户请求
     * @return 编排者的最终综合回答
     */
    public Mono<ChatResponse> orchestratorChat(ChatRequest request) {
        if (!isEnabled()) {
            log.warn("[Orchestrator] Multi-Agent not enabled, falling back to single agent");
            return agentService.agentChat(request);
        }

        // 深拷贝，避免编排循环内部修改 messages 影响调用方
        ChatRequest workRequest = deepCopy(request);
        workRequest.setSessionId(null);

        // 设置编排者 System Prompt
        String orchestratorPrompt = properties.getMultiAgent().getOrchestratorSystemPrompt();
        if (orchestratorPrompt != null && !orchestratorPrompt.isEmpty()) {
            workRequest.setSystemPrompt(orchestratorPrompt);
        }

        // 编排者的 "工具" = 子 Agent 列表
        workRequest.setTools(buildAgentToolDefinitions());

        log.info("[Orchestrator] Starting multi-agent chat: agents={}, question={}",
                agentMap.keySet(),
                truncate(extractLastUserMessage(workRequest), 60));

        // 保存编排者使用的 provider/model，传给子 Agent
        String provider = workRequest.getProvider();
        String model = workRequest.getModel();

        return orchestratorLoop(workRequest, 0, new ArrayList<>(), provider, model);
    }

    // ========== 编排循环 ==========

    /**
     * 编排者 ReAct 循环
     * <p>
     * 与 AgentService.agentLoop 结构相同，区别在于：
     * "工具执行"不是调 toolRegistry，而是调用子 Agent（嵌套 agentLoop）。
     *
     * @param iteration 当前编排循环次数
     * @param toolSteps 编排步骤记录（返回给前端展示）
     */
    private Mono<ChatResponse> orchestratorLoop(ChatRequest request, int iteration,
                                                 List<Map<String, Object>> toolSteps,
                                                 String provider, String model) {
        int maxIterations = properties.getAgent().getMaxIterations();

        if (iteration >= maxIterations) {
            log.warn("[Orchestrator] Max iterations ({}) reached", maxIterations);
            return Mono.just(buildStopResponse(request,
                    "编排循环次数超限（" + maxIterations + "），强制停止", toolSteps));
        }

        return gatewayService.chat(request).flatMap(response -> {
            // 没有 tool_calls → 编排者给出最终综合回答
            if (response.getToolCalls() == null || response.getToolCalls().isEmpty()) {
                log.info("[Orchestrator] Completed in {} iterations, steps: {}",
                        iteration, toolSteps.size());
                if (response.getFinishReason() == null || response.getFinishReason().isEmpty()) {
                    response.setFinishReason("stop");
                }
                response.setToolSteps(toolSteps);
                return Mono.just(response);
            }

            // 有 tool_calls → 编排者决定调用子 Agent
            // 1. 把 assistant 的 tool_calls 消息加入历史
            ChatMessage assistantMsg = ChatMessage.builder()
                    .role("assistant")
                    .content(null)
                    .toolCalls(response.getToolCalls())
                    .build();
            request.getMessages().add(assistantMsg);

            // 2. 响应式执行每个子 Agent 调用（不能在 Netty 线程里 block）
            //    用 concatMap 保证子 Agent 按顺序执行，每个完成后把结果加入 messages
            return Flux.fromIterable(response.getToolCalls())
                    .concatMap(tc -> {
                        String agentName = tc.getFunction().getName();
                        Map<String, Object> args = parseArgs(tc.getFunction().getArguments());
                        String question = args.get("question") != null
                                ? String.valueOf(args.get("question"))
                                : extractLastUserMessage(request);

                        log.info("[Orchestrator] Iteration {}: delegating to agent '{}' question='{}'",
                                iteration, agentName, truncate(question, 80));

                        return callSubAgent(agentName, question, provider, model)
                                .doOnNext(result -> {
                                    // 记录编排步骤
                                    Map<String, Object> step = new LinkedHashMap<>();
                                    step.put("iteration", iteration);
                                    step.put("agent", agentName);
                                    step.put("question", truncate(question, 200));
                                    step.put("result", truncate(result, 500));
                                    toolSteps.add(step);

                                    // 子 Agent 结论作为 tool 消息加入编排者历史
                                    request.getMessages().add(ChatMessage.builder()
                                            .role("tool")
                                            .toolCallId(tc.getId())
                                            .content(result)
                                            .build());
                                });
                    })
                    // 所有子 Agent 完成后，继续编排循环
                    .then(orchestratorLoop(request, iteration + 1, toolSteps, provider, model));
        });
    }

    // ========== 子 Agent 调用 ==========

    /**
     * 调用子 Agent
     * <p>
     * 根据子 Agent 的定义构建独立的 ChatRequest：
     * - systemPrompt = 子 Agent 的角色提示词
     * - tools = 子 Agent 允许使用的工具（allowedTools 对应的 ToolDefinition）
     * - messages = 只包含编排者分配的子问题
     * <p>
     * 然后调用 AgentService.agentChat()，复用现有的 ReAct 循环。
     *
     * @param agentName 子 Agent 名称
     * @param question  编排者分配的子问题
     * @return 子 Agent 的分析结论（文本）
     */
    private Mono<String> callSubAgent(String agentName, String question, String provider, String model) {
        AgentDefinition agentDef = agentMap.get(agentName);
        if (agentDef == null) {
            log.warn("[Orchestrator] Unknown agent: {}", agentName);
            return Mono.just("{\"error\": \"未知 Agent: " + agentName + "\"}");
        }

        // 构建子 Agent 的请求 — 继承编排者的 provider/model
        // 注意：model 为 null 时不填，让 gatewayService 的 resolveModelForProvider 自动选 provider 默认模型
        ChatRequest subRequest = ChatRequest.builder()
                .provider(provider != null ? provider : properties.getDefaultProvider())
                .model(model)
                .systemPrompt(agentDef.getSystemPrompt())
                .messages(Collections.singletonList(
                        ChatMessage.builder().role("user").content(question).build()
                ))
                .build();

        // 设置子 Agent 允许使用的工具（只给它自己 allowedTools 中的工具）
        List<ToolDefinition> allowedToolDefs = new ArrayList<>();
        if (agentDef.getAllowedTools() != null) {
            for (String toolName : agentDef.getAllowedTools()) {
                ToolDefinition def = toolRegistry.getDefinition(toolName);
                if (def != null) {
                    allowedToolDefs.add(def);
                } else {
                    log.warn("[Orchestrator] Agent '{}' references unknown tool '{}'", agentName, toolName);
                }
            }
        }
        subRequest.setTools(allowedToolDefs);

        if (allowedToolDefs.isEmpty()) {
            log.warn("[Orchestrator] Agent '{}' has no tools, will answer from knowledge only", agentName);
        }

        log.info("[Orchestrator] Sub-agent '{}' starting with {} tools",
                agentName, allowedToolDefs.size());

        // 响应式调用子 Agent（不能 block，用 map/onErrorResume 处理结果）
        return agentService.agentChat(subRequest)
                .map(subResponse -> {
                    if (subResponse.getContent() != null) {
                        log.info("[Orchestrator] Sub-agent '{}' completed", agentName);
                        return subResponse.getContent();
                    }
                    return "Agent " + agentName + " 返回了空结果";
                })
                .onErrorResume(e -> {
                    log.error("[Orchestrator] Sub-agent '{}' failed: {}", agentName, e.getMessage(), e);
                    return Mono.just("Agent " + agentName + " 执行失败: " + e.getMessage());
                });
    }

    // ========== 工具定义构建 ==========

    /**
     * 将所有子 Agent 定义转换为 ToolDefinition 列表
     * <p>
     * 编排者 LLM 看到这些 "工具"，每个工具就是一个子 Agent。
     * LLM 通过 description 判断需要调用哪个子 Agent。
     */
    private List<ToolDefinition> buildAgentToolDefinitions() {
        List<ToolDefinition> defs = new ArrayList<>();
        for (AgentDefinition agent : agentDefinitions) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("type", "object");
            Map<String, Object> props = new LinkedHashMap<>();
            Map<String, Object> questionProp = new LinkedHashMap<>();
            questionProp.put("type", "string");
            questionProp.put("description", "需要 " + agent.getName() + " 回答的具体问题");
            props.put("question", questionProp);
            params.put("properties", props);
            params.put("required", Collections.singletonList("question"));

            defs.add(ToolDefinition.function(
                    agent.getName(),
                    agent.getDescription(),
                    params
            ));
        }
        return defs;
    }

    // ========== 辅助方法 ==========

    /**
     * 深拷贝 ChatRequest
     */
    private ChatRequest deepCopy(ChatRequest original) {
        try {
            String json = mapper.writeValueAsString(original);
            return mapper.readValue(json, ChatRequest.class);
        } catch (Exception e) {
            log.warn("[Orchestrator] Deep copy failed, using original: {}", e.getMessage());
            return original;
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseArgs(String arguments) {
        if (arguments == null || arguments.trim().isEmpty()) {
            return Collections.emptyMap();
        }
        try {
            return mapper.readValue(arguments, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            log.warn("[Orchestrator] Failed to parse args: {}", arguments);
            return Collections.emptyMap();
        }
    }

    private String extractLastUserMessage(ChatRequest request) {
        if (request.getMessages() == null) return "";
        for (int i = request.getMessages().size() - 1; i >= 0; i--) {
            ChatMessage msg = request.getMessages().get(i);
            if ("user".equals(msg.getRole())) {
                return msg.getTextContent();
            }
        }
        return "";
    }

    private String truncate(String text, int maxLen) {
        if (text == null) return "null";
        return text.length() <= maxLen ? text : text.substring(0, maxLen) + "...";
    }

    private ChatResponse buildStopResponse(ChatRequest request, String message,
                                           List<Map<String, Object>> toolSteps) {
        return ChatResponse.builder()
                .provider(request.getProvider())
                .model(request.getModel())
                .content(message)
                .finishReason("stop")
                .toolSteps(toolSteps)
                .created(System.currentTimeMillis())
                .build();
    }
}
