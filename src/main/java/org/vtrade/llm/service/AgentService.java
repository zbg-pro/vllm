package org.vtrade.llm.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.http.codec.ServerSentEvent;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.*;
import org.vtrade.llm.util.TokenEstimator;

import java.util.UUID;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.*;

/**
 * Agent 服务 — Function Calling 循环（ReAct Loop）
 * <p>
 * 核心流程：
 * <pre>
 * 用户提问 → LLM (带 tools) → LLM 返回 tool_calls
 *   → 执行工具 → 结果作为 tool message 回传 LLM
 *   → LLM 继续调工具或生成最终回答
 *   → 循环直到 finishReason=stop 或达到最大次数
 * </pre>
 */
@Slf4j
@Service
public class AgentService {

    @Autowired
    private AiGatewayService gatewayService;

    @Autowired
    private ToolRegistry toolRegistry;

    @Autowired
    private LlmProperties properties;

    @Autowired
    private PendingHumanSession pendingHumanSession;

    private final ObjectMapper mapper = new ObjectMapper();

    /**
     * Agent 聊天（非流式）
     * <p>
     * 自动加载所有已注册工具，执行 Function Calling 循环。
     *
     * @param request 聊天请求（无需手动设 tools，自动填充）
     * @return 最终的文本回答
     */
    public Mono<ChatResponse> agentChat(ChatRequest request) {
        // 深拷贝 request，避免 Agent 循环内部修改 messages 影响调用方
        ChatRequest workRequest = deepCopy(request);

        // Agent 循环内部会动态修改 messages（加 tool 消息），不能走会话记忆
        // 否则 tool messages 会污染 session history
        workRequest.setSessionId(null);

        // 自动填充工具列表
        if (workRequest.getTools() == null || workRequest.getTools().isEmpty()) {
            workRequest.setTools(toolRegistry.getAllDefinitions());
        }

        if (workRequest.getTools().isEmpty()) {
            log.warn("[Agent] 没有可用工具，退化为普通聊天");
            return gatewayService.chat(workRequest);
        }

        log.info("[Agent] Starting agent chat: tools={}, question={}",
                workRequest.getTools().size(),
                truncate(extractLastUserMessage(workRequest), 60));

        return agentLoop(workRequest, 0, new ArrayList<>());
    }

    /**
     * Agent 流式聊天（SSE）
     * <p>
     * 在 ReAct 循环的各个阶段推送 SSE 事件，让前端实时看到：
     * - thinking  事件：正在分析/正在调用工具
     * - tool_call 事件：工具名 + 参数
     * - tool_result 事件：工具执行结果
     * - done      事件：最终完整回答（含 toolSteps + token 数据）
     *
     * @param request 聊天请求
     * @return SSE 事件流
     */
    public Flux<ServerSentEvent<Object>> agentChatStream(ChatRequest request) {
        ChatRequest workRequest = deepCopy(request);
        workRequest.setSessionId(null);

        if (workRequest.getTools() == null || workRequest.getTools().isEmpty()) {
            workRequest.setTools(toolRegistry.getAllDefinitions());
        }

        if (workRequest.getTools().isEmpty()) {
            log.warn("[Agent Stream] 没有可用工具，退化为普通聊天");
            return gatewayService.chatStream(workRequest)
                    .map(resp -> sse("content", resp))
                    .concatWith(Flux.just(sse("done",
                            ChatResponse.builder()
                                    .provider(workRequest.getProvider())
                                    .model(workRequest.getModel())
                                    .content("(无工具模式)")
                                    .finishReason("stop")
                                    .created(System.currentTimeMillis())
                                    .build())));
        }

        log.info("[Agent Stream] Starting: tools={}, question={}",
                workRequest.getTools().size(),
                truncate(extractLastUserMessage(workRequest), 60));

        List<Map<String, Object>> toolSteps = new ArrayList<>();
        // token 累加器：[promptTokens, completionTokens]，Agent 多轮调用逐轮累加
        int[] tokenAccumulator = new int[]{0, 0};

        return agentLoopStream(workRequest, 0, toolSteps, tokenAccumulator);
    }

    /**
     * 流式 Agent ReAct 循环
     */
    private Flux<ServerSentEvent<Object>> agentLoopStream(ChatRequest request, int iteration,
                                                           List<Map<String, Object>> toolSteps,
                                                           int[] tokenAccumulator) {
        int maxIterations = properties.getAgent().getMaxIterations();

        if (iteration >= maxIterations) {
            log.warn("[Agent Stream] Max iterations ({}) reached", maxIterations);
            return Flux.just(sse("done", buildStopResponse(request,
                    "工具调用次数超限（" + maxIterations + "），强制停止", toolSteps)));
        }

        // 循环内上下文压缩：超过 token 预算时，压缩早期 tool_result
        if (iteration > 0) {
            compactContextIfNeeded(request);
        }

        // 推送 thinking 事件
        Flux<ServerSentEvent<Object>> thinking = Flux.just(sse("thinking",
                Map.of("iteration", iteration, "message",
                        iteration == 0 ? "正在分析问题..." : "正在根据工具结果继续分析...")));

        // 调用 LLM，然后根据返回推送不同事件
        Flux<ServerSentEvent<Object>> loop = gatewayService.chat(request).flatMapMany(response -> {
            // 累加本轮 token（Agent 多轮调用，每轮都有 input/output token）
            if (response.getPromptTokens() != null) tokenAccumulator[0] += response.getPromptTokens();
            if (response.getCompletionTokens() != null) tokenAccumulator[1] += response.getCompletionTokens();

            // 没有 tool_calls → 最终回答
            if (response.getToolCalls() == null || response.getToolCalls().isEmpty()) {
                log.info("[Agent Stream] ✓ 循环完成: iteration={}, tool_steps={}", iteration, toolSteps.size());

                if (response.getContent() == null || response.getContent().trim().isEmpty()) {
                    response.setContent("(模型未返回有效内容)");
                }
                if (response.getFinishReason() == null || response.getFinishReason().isEmpty()) {
                    response.setFinishReason("stop");
                }
                response.setToolSteps(toolSteps);
                response.setPromptTokens(tokenAccumulator[0]);
                response.setCompletionTokens(tokenAccumulator[1]);
                response.setTotalTokens(tokenAccumulator[0] + tokenAccumulator[1]);

                return Flux.just(
                        sse("content", Map.of("content", response.getContent())),
                        sse("done", response)
                );
            }

            // 有 tool_calls → 推送 tool_call + tool_result 事件，然后继续循环
            List<ServerSentEvent<Object>> events = new ArrayList<>();

            for (ToolCall tc : response.getToolCalls()) {
                String args = tc.getFunction().getArguments();
                if (!isValidJson(args)) {
                    log.warn("[Agent Stream] Tool {} invalid JSON args, sanitizing", tc.getFunction().getName());
                    tc.getFunction().setArguments("{}");
                }
            }

            // 加入 assistant tool_calls 消息
            ChatMessage assistantMsg = ChatMessage.builder()
                    .role("assistant")
                    .content(null)
                    .toolCalls(response.getToolCalls())
                    .build();
            request.getMessages().add(assistantMsg);

            // HITL: 流式模式也需要检查 askHuman 工具调用
            Optional<ToolCall> askHumanCall = response.getToolCalls().stream()
                    .filter(tc -> "askHuman".equals(tc.getFunction().getName()))
                    .findFirst();
            if (askHumanCall.isPresent()) {
                ToolCall tc = askHumanCall.get();
                Map<String, Object> args = parseArgs(tc.getFunction().getArguments());
                log.info("[Agent Stream] Iteration {}: HITL detected, calling askHuman ({})", iteration, args);
                ChatResponse hitlResponse = handleAskHuman(tc.getId(), args, request, toolSteps)
                        .block();
                if (hitlResponse != null) {
                    hitlResponse.setPromptTokens(tokenAccumulator[0]);
                    hitlResponse.setCompletionTokens(tokenAccumulator[1]);
                    hitlResponse.setTotalTokens(tokenAccumulator[0] + tokenAccumulator[1]);
                    return Flux.just(
                            sse("content", Map.of("content", hitlResponse.getContent())),
                            sse("done", hitlResponse)
                    );
                }
            }

            // 逐个执行工具，推送事件（在弹性线程池执行，避免阻塞 Netty）
            List<Mono<ServerSentEvent<Object>>> toolMonos = new ArrayList<>();
            for (ToolCall tc : response.getToolCalls()) {
                String toolName = tc.getFunction().getName();
                Map<String, Object> args = parseArgs(tc.getFunction().getArguments());
                log.info("[Agent Stream] Iteration {}: calling tool {} ({})", iteration, toolName, args);

                events.add(sse("tool_call", Map.of(
                        "iteration", iteration,
                        "tool", toolName,
                        "arguments", args)));

                toolMonos.add(
                        Mono.fromCallable(() -> toolRegistry.execute(toolName, args))
                                .subscribeOn(Schedulers.boundedElastic())
                                .map(result -> {
                                    events.add(sse("tool_result", Map.of(
                                            "iteration", iteration,
                                            "tool", toolName,
                                            "result", truncate(result, 500))));

                                    Map<String, Object> step = new LinkedHashMap<>();
                                    step.put("iteration", iteration);
                                    step.put("tool", toolName);
                                    step.put("arguments", args);
                                    step.put("result", truncate(result, 500));
                                    toolSteps.add(step);

                                    request.getMessages().add(ChatMessage.builder()
                                            .role("tool")
                                            .toolCallId(tc.getId())
                                            .content(truncateToolResult(result))
                                            .build());

                                    return sse("tool_result", Map.of("ok", true));
                                })
                );
            }

            // 等所有工具执行完后，发射所有 events + 继续循环
            return Flux.concat(toolMonos)
                    .thenMany(Flux.defer(() ->
                            Flux.fromIterable(events).concatWith(
                                    agentLoopStream(request, iteration + 1, toolSteps, tokenAccumulator))));
        }).onErrorResume(e -> {
            log.error("[Agent Stream] 循环异常: {}", e.getMessage(), e);
            return Flux.just(sse("done", buildStopResponse(request,
                    "请求失败: " + e.getMessage(), toolSteps)));
        });

        return thinking.concatWith(loop);
    }

    /**
     * 构建 SSE 事件
     */
    private ServerSentEvent<Object> sse(String event, Object data) {
        return ServerSentEvent.builder()
                .event(event)
                .data(data)
                .id(java.util.UUID.randomUUID().toString())
                .build();
    }

    /**
     * 深拷贝 ChatRequest（通过 JSON 序列化/反序列化）
     */
    private ChatRequest deepCopy(ChatRequest original) {
        try {
            String json = mapper.writeValueAsString(original);
            return mapper.readValue(json, ChatRequest.class);
        } catch (Exception e) {
            log.warn("[Agent] Failed to deep copy request, using original (mutations will affect caller): {}", e.getMessage());
            return original;
        }
    }

    /**
     * Function Calling 循环核心
     *
     * @param iteration 当前循环次数
     * @param toolSteps 工具调用步骤记录（返回给前端展示）
     */
    private Mono<ChatResponse> agentLoop(ChatRequest request, int iteration, List<Map<String, Object>> toolSteps) {
        int maxIterations = properties.getAgent().getMaxIterations();

        if (iteration >= maxIterations) {
            log.warn("[Agent] Max iterations ({}) reached", maxIterations);
            return Mono.just(buildStopResponse(request, "工具调用次数超限（" + maxIterations + "），强制停止", toolSteps));
        }

        // 循环内上下文压缩：超过 token 预算时，压缩早期 tool_result
        if (iteration > 0) {
            compactContextIfNeeded(request);
        }

        return gatewayService.chat(request).flatMap(response -> {
            // 没有 tool_calls → LLM 给出最终文本回答
            if (response.getToolCalls() == null || response.getToolCalls().isEmpty()) {
                log.info("[Agent] ✓ 循环完成: iteration={}, tool_steps={}", iteration, toolSteps.size());
                // 兜底：LLM 返回空内容时给出提示，避免子 Agent 收到空字符串
                if (response.getContent() == null || response.getContent().trim().isEmpty()) {
                    response.setContent("(模型未返回有效内容)");
                }
                // 仅在 finishReason 为空时设为 stop，保留 LLM 返回的 length 等原值
                if (response.getFinishReason() == null || response.getFinishReason().isEmpty()) {
                    response.setFinishReason("stop");
                }
                response.setToolSteps(toolSteps);
                return Mono.just(response);
            }

            // 有 tool_calls → 执行工具
            // 1. 清洗 tool_calls 的 arguments（防止 LLM 返回非合法 JSON 导致后续请求被拒）
            for (ToolCall tc : response.getToolCalls()) {
                String args = tc.getFunction().getArguments();
                if (!isValidJson(args)) {
                    log.warn("[Agent] Tool {} returned invalid JSON arguments, sanitizing: {}",
                            tc.getFunction().getName(), truncate(args, 100));
                    tc.getFunction().setArguments("{}");
                }
            }

            // 2. 把 assistant 的 tool_calls 消息加入历史
            ChatMessage assistantMsg = ChatMessage.builder()
                    .role("assistant")
                    .content(null)
                    .toolCalls(response.getToolCalls())
                    .build();
            request.getMessages().add(assistantMsg);

            // HITL: 优先检查是否有 askHuman 工具调用，如果有则中断循环等待人类输入
            Optional<ToolCall> askHumanCall = response.getToolCalls().stream()
                    .filter(tc -> "askHuman".equals(tc.getFunction().getName()))
                    .findFirst();
            if (askHumanCall.isPresent()) {
                ToolCall tc = askHumanCall.get();
                Map<String, Object> args = parseArgs(tc.getFunction().getArguments());
                log.info("[Agent] Iteration {}: HITL detected, calling askHuman ({})", iteration, args);
                return handleAskHuman(tc.getId(), args, request, toolSteps);
            }

            // 3. 执行每个 tool_call（在弹性线程池执行，避免阻塞 Netty）
            return Flux.fromIterable(response.getToolCalls())
                    .concatMap(tc -> {
                        String toolName = tc.getFunction().getName();
                        Map<String, Object> args = parseArgs(tc.getFunction().getArguments());
                        log.info("[Agent] Iteration {}: calling tool {} ({})", iteration, toolName, args);

                        return Mono.fromCallable(() -> toolRegistry.execute(toolName, args))
                                .subscribeOn(Schedulers.boundedElastic())
                                .map(result -> {
                                    Map<String, Object> step = new LinkedHashMap<>();
                                    step.put("iteration", iteration);
                                    step.put("tool", toolName);
                                    step.put("arguments", args);
                                    step.put("result", truncate(result, 500));
                                    toolSteps.add(step);

                                    request.getMessages().add(ChatMessage.builder()
                                            .role("tool")
                                            .toolCallId(tc.getId())
                                            .content(truncateToolResult(result))
                                            .build());
                                    return result;
                                });
                    })
                    .then(agentLoop(request, iteration + 1, toolSteps));
        });
    }

    /**
     * 处理 askHuman 工具调用
     * <p>
     * 暂停 agentLoop，保存会话状态，返回给前端等待用户输入。
     */
    private Mono<ChatResponse> handleAskHuman(String toolCallId, Map<String, Object> args,
                                               ChatRequest request, 
                                               List<Map<String, Object>> toolSteps) {
        String question = (String) args.get("question");
        @SuppressWarnings("unchecked")
        List<String> options = (List<String>) args.get("options");
        String recommendation = (String) args.get("recommendation");
        String recommendationReason = (String) args.get("recommendationReason");

        // 生成会话 ID
        String sessionId = UUID.randomUUID().toString();

        // 构建 HumanQuestion
        HumanQuestion humanQuestion = HumanQuestion.builder()
                .question(question)
                .options(options != null ? options : Arrays.asList("同意", "不同意"))
                .recommendation(recommendation)
                .recommendationReason(recommendationReason)
                .sessionId(sessionId)
                .build();

        // 保存会话状态（包含当前 request，用于恢复）
        pendingHumanSession.save(sessionId, request, humanQuestion);

        log.info("[Agent] HITL: Pausing for human input, sessionId={}, question={}", 
                sessionId, truncate(question, 50));

        // 构建响应
        ChatResponse response = ChatResponse.builder()
                .provider(request.getProvider())
                .model(request.getModel())
                .content("等待您的确认：" + question)
                .finishReason("needs_human_input")
                .humanQuestion(humanQuestion)
                .toolSteps(toolSteps)
                .created(System.currentTimeMillis())
                .build();

        return Mono.just(response);
    }

    /**
     * 恢复 Agent 循环（HITL 用户回答后）
     */
    public Mono<ChatResponse> resumeAgentLoop(ChatRequest request) {
        log.info("[Agent] Resuming agent loop after human input");
        return agentLoop(request, 0, new ArrayList<>());
    }

    /**
     * 解析 LLM 返回的 JSON 字符串参数
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> parseArgs(String arguments) {
        if (arguments == null || arguments.trim().isEmpty()) {
            return Collections.emptyMap();
        }
        try {
            return mapper.readValue(arguments, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            log.warn("[Agent] Failed to parse tool arguments: {}", arguments);
            return Collections.emptyMap();
        }
    }

    /**
     * 检查字符串是否为合法 JSON 对象
     * 注意：不能用 readTree()，会触发 JsonNodeFactory → StreamConstraintsException（Jackson 版本冲突）
     */
    @SuppressWarnings("unchecked")
    private boolean isValidJson(String str) {
        if (str == null || str.trim().isEmpty()) return false;
        try {
            mapper.readValue(str, new TypeReference<Map<String, Object>>() {});
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 提取最后一条用户消息（用于日志）
     */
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

    /**
     * 截断工具结果，防止单次 tool_result 撑爆 LLM 上下文
     */
    private String truncateToolResult(String result) {
        int max = properties.getAgent().getMaxToolResultChars();
        if (max <= 0 || result == null || result.length() <= max) return result;
        return result.substring(0, max)
                + "\n\n[... 工具结果已截断，共 " + result.length() + " 字符，仅显示前 " + max + " 字符]";
    }

    /**
     * Agent 循环内上下文压缩：当 messages 估算 token 超过预算时，
     * 将早期 tool_result 的 content 替换为简短占位符，释放 token 空间。
     * <p>
     * 保留最近 4 条消息不动（确保当前推理有完整上下文），
     * 只压缩更早的 tool 消息。
     */
    private void compactContextIfNeeded(ChatRequest request) {
        int maxTokens = properties.getAgent().getMaxContextTokens();
        if (maxTokens <= 0) return;

        List<ChatMessage> messages = request.getMessages();
        int estimated = TokenEstimator.estimateMessages(messages);
        if (estimated <= maxTokens) return;

        int saved = 0;
        int target = estimated - maxTokens;

        // 从最早的消息开始（跳过 system + 最近4条），压缩 tool_result
        int safeEnd = messages.size() - 4;
        for (int i = 0; i < safeEnd && saved < target; i++) {
            ChatMessage msg = messages.get(i);
            if ("tool".equals(msg.getRole())) {
                String content = msg.getTextContent();
                if (content.length() > 200) {
                    int oldTokens = TokenEstimator.estimate(content);
                    msg.setContent("[已省略: 工具结果原 " + content.length() + " 字符]");
                    saved += oldTokens - 20;
                }
            }
        }

        if (saved > 0) {
            log.info("[Agent] Context compacted: ~{} → ~{} tokens (saved ~{})",
                    estimated, estimated - saved, saved);
        }
    }

    private ChatResponse buildStopResponse(ChatRequest request, String message, List<Map<String, Object>> toolSteps) {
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
