package org.vtrade.llm.controller;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.util.CollectionUtils;
import org.springframework.web.bind.annotation.*;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.ChatRequest;
import org.vtrade.llm.model.ChatResponse;
import org.vtrade.llm.model.*;
import org.vtrade.llm.service.AiGatewayService;
import org.vtrade.llm.service.ModelDiscoveryService;
import org.vtrade.llm.service.PromptTemplateService;
import org.vtrade.llm.service.SessionMemoryService;
import org.vtrade.llm.service.RagService;
import org.vtrade.llm.service.AgenticRagService;
import org.vtrade.llm.service.AgentService;
import org.vtrade.llm.service.AgentOrchestrator;
import org.vtrade.llm.service.ToolRegistry;
import org.vtrade.llm.service.TokenMeterService;
import org.vtrade.llm.service.PendingHumanSession;
import org.vtrade.llm.tool.PathGuard;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;

/**
 * AI 聊天 API 控制器
 * 对外暴露统一的 REST 接口
 *
 * 接口列表:
 * POST /api/v1/chat          - 非流式聊天 (同步返回)
 * POST /api/v1/chat/stream   - 流式聊天 (SSE)
 * GET  /api/v1/session/:id   - 查询会话信息
 * DELETE /api/v1/session/:id - 清除会话
 * GET  /api/v1/models        - 列出可用模型
 */
@Slf4j
@RestController
@RequestMapping("/api/v1")
public class ChatController {

    @Autowired
    private AiGatewayService gatewayService;

    @Autowired
    private SessionMemoryService sessionService;

    @Autowired
    private PromptTemplateService templateService;

    @Autowired
    private RagService ragService;

    @Autowired
    private AgenticRagService agenticRagService;

    @Autowired
    private AgentService agentService;

    @Autowired
    private ToolRegistry toolRegistry;

    @Autowired
    private AgentOrchestrator agentOrchestrator;

    @Autowired
    private TokenMeterService tokenMeterService;

    @Autowired
    private LlmProperties properties;

    @Autowired
    private ModelDiscoveryService modelDiscoveryService;

    @Autowired
    private PendingHumanSession pendingHumanSession;

    // ========== 聊天接口 ==========

    /**
     * 非流式聊天
     * 同步调用, 等待完整回复后一次性返回
     *
     * 请求示例:
     * POST /api/v1/chat
     * {
     *   "provider": "openai",
     *   "model": "gpt-4o-mini",
     *   "messages": [{"role": "user", "content": "你好"}],
     *   "systemPrompt": "你是一个有帮助的AI助手",
     *   "stream": false,
     *   "sessionId": "sess_xxxx"
     * }
     */
    @PostMapping("/chat")
    public Mono<ChatResponse> chat(@RequestBody ChatRequest request) {
        log.info("[api] Chat request: provider={}, model={}, messages={}, session={}",
                request.getProvider(), request.getModel(),
                request.getMessages().size(), request.getSessionId());

        return gatewayService.chat(request);
    }

    /**
     * 流式聊天 (SSE - Server-Sent Events)
     * 通过 HTTP SSE 流式返回每个 token 文本块
     *
     * 请求示例:
     * POST /api/v1/chat/stream
     * Content-Type: application/json
     * Accept: text/event-stream
     * {
     *   "provider": "deepseek",
     *   "model": "deepseek-chat",
     *   "messages": [{"role": "user", "content": "写一段代码"}],
     *   "stream": true
     * }
     */
    @PostMapping(value = "/chat/stream",
            produces = "text/event-stream;charset=UTF-8")
    public Flux<ServerSentEvent<ChatResponse>> chatStream(@RequestBody ChatRequest request) {
        log.info("[api] Chat STREAM request: provider={}, model={}",
                request.getProvider(), request.getModel());

        return gatewayService.chatStream(request)
                .map(resp -> ServerSentEvent.<ChatResponse>builder()
                        .data(resp)
                        .id(java.util.UUID.randomUUID().toString())
                        .event("message")
                        .build());
    }

    /**
     * 流式聊天 (SSE - GET 版本, 供浏览器 EventSource 调用)
     * 参数通过 query string 传递, 浏览器原生 EventSource 只支持 GET
     *
     * 请求示例:
     * GET /api/v1/chat/sse?provider=qwen&model=qwen-plus&message=你好&sessionId=sess_xxx
     */
    @GetMapping(value = "/chat/sse", produces = "text/event-stream;charset=UTF-8")
    public Flux<ServerSentEvent<ChatResponse>> chatStreamGet(
            @RequestParam(required = false) String provider,
            @RequestParam(required = false) String model,
            @RequestParam String message,
            @RequestParam(required = false) String systemPrompt,
            @RequestParam(required = false) String sessionId,
            @RequestParam(required = false, defaultValue = "0.7") Double temperature,
            @RequestParam(required = false) Integer maxTokens,
            @RequestParam(required = false) Boolean thinkingEnabled) {

        log.info("[api] Chat SSE-GET request: provider={}, model={}, sessionId={}, thinking={}",
                provider, model, sessionId, thinkingEnabled);

        ChatRequest request = ChatRequest.builder()
                .provider(provider)
                .model(model)
                .messages(java.util.Collections.singletonList(
                        org.vtrade.llm.model.ChatMessage.user(message)))
                .systemPrompt(systemPrompt)
                .sessionId(sessionId)
                .stream(true)
                .temperature(temperature)
                .maxTokens(maxTokens)
                .thinkingEnabled(thinkingEnabled)
                .build();

        return gatewayService.chatStream(request)
                .map(resp -> ServerSentEvent.<ChatResponse>builder()
                        .data(resp)
                        .id(java.util.UUID.randomUUID().toString())
                        .event("message")
                        .build());
    }

    // ========== RAG 聊天接口 ==========

    /**
     * RAG 模式聊天（非流式）
     * 自动检索知识库后增强 Prompt，再调用 LLM
     *
     * <pre>
     * POST /api/v1/chat/rag
     * {
     *   "chatRequest": {
     *     "provider": "openai",
     *     "model": "gpt-4o-mini",
     *     "messages": [{"role": "user", "content": "止损规则是什么？"}],
     *     "systemPrompt": "你是交易系统专家"
     *   },
     *   "knowledgeBase": "trading-rules",
     *   "topK": 5,
     *   "minSimilarity": 0.3
     * }
     * </pre>
     */
    @PostMapping("/chat/rag")
    public Mono<ChatResponse> chatRag(@RequestBody RagChatRequest request) {
        log.info("[api] RAG Chat request: provider={}, model={}, kb={}, topK={}",
                request.getProvider(), request.getModel(),
                request.getKnowledgeBase(), request.getTopK());

        return ragService.chat(request);
    }

    /**
     * RAG 模式流式聊天
     *
     * <pre>
     * POST /api/v1/chat/rag/stream
     * Accept: text/event-stream
     * {
     *   "chatRequest": { ... },
     *   "knowledgeBase": "trading-rules",
     *   "topK": 5,
     *   "stream": true
     * }
     * </pre>
     */
    @PostMapping(value = "/chat/rag/stream",
            produces = "text/event-stream;charset=UTF-8")
    public Flux<ServerSentEvent<ChatResponse>> chatRagStream(@RequestBody RagChatRequest request) {
        log.info("[api] RAG Stream request: provider={}, model={}, kb={}",
                request.getProvider(), request.getModel(), request.getKnowledgeBase());

        request.setStream(true);
        return ragService.chatStream(request)
                .map(resp -> ServerSentEvent.<ChatResponse>builder()
                        .data(resp)
                        .id(java.util.UUID.randomUUID().toString())
                        .event("message")
                        .build());
    }

    /**
     * Agentic RAG 流式聊天 — 固定编排模式
     * <p>
     * Java 代码编排检索-改写流程（不依赖 LLM 自主工具调用），保证执行可靠性：
     * <pre>
     * ① 检索原始问题 → 命中则回答
     * ② 未命中 → 第1轮改写 → 重检 → 命中则回答
     * ③ 仍未命中 → 第2轮改写 → 重检 → 命中则回答
     * ④ 全部失败 → 降级 LLM 自身知识
     * </pre>
     * SSE 事件：step（编排进度）、message（LLM 流式块）、done、error
     *
     * <pre>
     * POST /api/v1/chat/rag/agent/stream
     * Accept: text/event-stream
     * {
     *   "chatRequest": { ... },
     *   "knowledgeBase": "明朝那些事儿",
     *   "topK": 5,
     *   "stream": true
     * }
     * </pre>
     */
    @PostMapping(value = "/chat/rag/agent/stream",
            produces = "text/event-stream;charset=UTF-8")
    public Flux<ServerSentEvent<Object>> chatRagAgentStream(@RequestBody RagChatRequest request) {
        log.info("[api] Agentic RAG Stream: provider={}, model={}, kb={}",
                request.getProvider(), request.getModel(), request.getKnowledgeBase());

        request.setStream(true);
        return agenticRagService.chatAgentStream(request);
    }

    // ========== Agent 接口 ==========

    /**
     * Agent 模式聊天（Function Calling）
     * <p>
     * LLM 自主决定是否调用工具（行情查询/新闻检索/知识库检索），
     * 执行工具后将结果融入回答。
     *
     * <pre>
     * POST /api/v1/chat/agent
     * {
     *   "provider": "qwen",
     *   "messages": [{"role": "user", "content": "BTC 现在多少钱？"}]
     * }
     * </pre>
     */
    @PostMapping("/chat/agent")
    public Mono<ChatResponse> chatAgent(@RequestBody ChatRequest request,
                                        org.springframework.http.server.reactive.ServerHttpResponse response) {
        // 流式优先：在响应头加 X-Stream-Recommended，提示前端改用 /chat/agent/stream
        // （非断流式调用无法中途停止，长回答会浪费 completion token）
        if (properties.getAgent().isStreamFirst()) {
            response.getHeaders().add("X-Stream-Recommended", "true");
            response.getHeaders().add("X-Stream-Endpoint", "/api/v1/chat/agent/stream");
        }
        log.info("[api] Agent Chat: provider={}, model={}, streamFirst={}, question={}",
                request.getProvider(), request.getModel(),
                properties.getAgent().isStreamFirst(),
                !CollectionUtils.isEmpty(request.getMessages())
                        ? request.getMessages().get(request.getMessages().size() - 1).getTextContent()
                        : "");
        return agentService.agentChat(request);
    }

    /**
     * Agent 流式聊天 (SSE)
     * <p>
     * 与 /chat/agent 相同的逻辑，但以 SSE 事件流返回：
     * - event:thinking    → {iteration, message}
     * - event:tool_call   → {iteration, tool, arguments}
     * - event:tool_result → {iteration, tool, result}
     * - event:content     → {content}（最终文字）
     * - event:done        → 完整 ChatResponse（含 toolSteps + tokens）
     * <p>
     * POST /api/v1/chat/agent/stream
     */
    @PostMapping(value = "/chat/agent/stream",
            produces = "text/event-stream;charset=UTF-8")
    public Flux<ServerSentEvent<Object>> chatAgentStream(@RequestBody ChatRequest request) {
        log.info("[api] Agent Stream: provider={}, model={}, question={}",
                request.getProvider(), request.getModel(),
                request.getMessages() != null && !request.getMessages().isEmpty()
                        ? request.getMessages().get(request.getMessages().size() - 1).getTextContent()
                        : "");
        return agentService.agentChatStream(request);
    }

    /**
     * Multi-Agent 编排聊天
     * <p>
     * 编排者（Orchestrator）分析用户问题，决定调用哪些子 Agent，
     * 各子 Agent 独立分析后，编排者综合所有结论给出最终回答。
     * <p>
     * POST /api/v1/chat/orchestrator
     * <pre>
     * {
     *   "provider": "qwen",
     *   "messages": [{"role": "user", "content": "分析 BTC 市场并给出交易建议"}]
     * }
     * </pre>
     */
    @PostMapping("/chat/orchestrator")
    public Mono<ChatResponse> chatOrchestrator(@RequestBody ChatRequest request) {
        log.info("[api] Orchestrator Chat: provider={}, model={}, question={}",
                request.getProvider(), request.getModel(),
                request.getMessages() != null && !request.getMessages().isEmpty()
                        ? request.getMessages().get(request.getMessages().size() - 1).getTextContent()
                        : "");
        return agentOrchestrator.orchestratorChat(request);
    }

    /**
     * 查看已配置的子 Agent 列表
     * GET /api/v1/orchestrator/agents
     */
    @GetMapping("/orchestrator/agents")
    public Map<String, Object> listAgents() {
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("enabled", agentOrchestrator.isEnabled());
        result.put("agents", agentOrchestrator.getAgentDefinitions());
        result.put("count", agentOrchestrator.getAgentDefinitions().size());
        return result;
    }
    @GetMapping("/agent/tools")
    public Map<String, Object> listTools() {
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("tools", toolRegistry.getAllDefinitions());
        result.put("count", toolRegistry.getAllDefinitions().size());
        return result;
    }

    /**
     * 恢复对话（用户回答 Agent 的问题后）
     * <p>
     * 当 Agent 调用 askHuman 工具暂停后，用户回答此问题，
     * 调用此接口恢复对话继续执行。
     */
    @PostMapping("/chat/resume")
    public Mono<ChatResponse> resumeChat(@RequestBody ResumeRequest request) {
        String sessionId = request.getSessionId();
        log.info("[api] Resume Chat: sessionId={}, answer={}", 
                sessionId, truncate(request.getAnswer(), 50));

        // 1. 获取待确认会话
        PendingHumanSession.PendingSession pending = pendingHumanSession.get(sessionId);
        if (pending == null) {
            return Mono.error(new IllegalArgumentException("会话不存在或已过期: " + sessionId));
        }

        // 2. 构建用户回答作为 tool result
        String userAnswer = request.getAnswer();
        if (userAnswer == null && request.getSelectedOptionIndex() != null 
                && pending.getQuestion().getOptions() != null) {
            int idx = request.getSelectedOptionIndex();
            if (idx >= 0 && idx < pending.getQuestion().getOptions().size()) {
                userAnswer = pending.getQuestion().getOptions().get(idx);
            }
        }
        if (userAnswer == null || userAnswer.trim().isEmpty()) {
            return Mono.error(new IllegalArgumentException("请提供回答或选择选项"));
        }

        // 3. 恢复 request，添加用户的回答作为 tool result
        ChatRequest restoredRequest = pending.getRequest();
        
        // 找到最后一个 assistant 消息中的 askHuman tool_call
        List<ChatMessage> messages = restoredRequest.getMessages();
        String toolCallId = null;
        for (int i = messages.size() - 1; i >= 0; i--) {
            ChatMessage msg = messages.get(i);
            if ("assistant".equals(msg.getRole()) && msg.getToolCalls() != null) {
                for (ToolCall tc : msg.getToolCalls()) {
                    if ("askHuman".equals(tc.getFunction().getName())) {
                        toolCallId = tc.getId();
                        break;
                    }
                }
                if (toolCallId != null) break;
            }
        }

        if (toolCallId == null) {
            return Mono.error(new IllegalStateException("未找到 askHuman 工具调用"));
        }

        // 添加 tool result
        messages.add(ChatMessage.builder()
                .role("tool")
                .toolCallId(toolCallId)
                .content("用户回答: " + userAnswer)
                .build());

        // 4. 移除待确认会话
        pendingHumanSession.remove(sessionId);

        // 5. 继续 agentLoop
        return agentService.resumeAgentLoop(restoredRequest);
    }

    private String truncate(String s, int maxLen) {
        if (s == null) return "";
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "...";
    }

    /**
     * 文件浏览 — 供前端 @ 文件提及使用
     * GET /api/v1/agent/files?path=.&type=all
     *
     * @param path 要浏览的目录路径，默认当前目录
     * @param type 筛选类型: all / file / dir
     */
    @GetMapping("/agent/files")
    public Map<String, Object> listFiles(
            @RequestParam(defaultValue = ".") String path,
            @RequestParam(defaultValue = "all") String type) {
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        try {
            java.nio.file.Path dirPath = java.nio.file.Paths.get(path).toAbsolutePath().normalize();

            // 安全检查：路径必须在文件浏览白名单内
            String browseError = PathGuard.checkBrowsePath(dirPath.toString(), properties);
            if (browseError != null) {
                result.put("error", browseError);
                result.put("files", java.util.Collections.emptyList());
                return result;
            }

            java.io.File dir = dirPath.toFile();

            if (!dir.exists() || !dir.isDirectory()) {
                result.put("error", "路径不存在或不是目录: " + dirPath);
                result.put("files", java.util.Collections.emptyList());
                return result;
            }

            java.io.File[] children = dir.listFiles();
            List<Map<String, Object>> files = new java.util.ArrayList<>();

            if (children != null) {
                java.util.Arrays.sort(children, (a, b) -> {
                    // 目录优先，然后按名称排序
                    if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                    return a.getName().compareToIgnoreCase(b.getName());
                });

                // 上级目录
                java.io.File parent = dir.getParentFile();
                if (parent != null && parent.canRead()) {
                    Map<String, Object> parentItem = new java.util.LinkedHashMap<>();
                    parentItem.put("name", "..");
                    parentItem.put("path", parent.getAbsolutePath());
                    parentItem.put("isDir", true);
                    files.add(parentItem);
                }

                for (java.io.File f : children) {
                    if ("file".equals(type) && !f.isFile()) continue;
                    if ("dir".equals(type) && !f.isDirectory()) continue;

                    // 跳过隐藏文件（以 . 开头）
                    if (f.getName().startsWith(".")) continue;

                    Map<String, Object> item = new java.util.LinkedHashMap<>();
                    item.put("name", f.getName());
                    item.put("path", f.getAbsolutePath());
                    item.put("isDir", f.isDirectory());
                    if (f.isFile()) {
                        item.put("size", f.length());
                        item.put("ext", getFileExtension(f.getName()));
                    }
                    files.add(item);
                }
            }

            result.put("path", dirPath.toString());
            result.put("files", files);
            result.put("count", files.size());
        } catch (Exception e) {
            log.error("[api] List files failed: {}", e.getMessage());
            result.put("error", "读取目录失败: " + e.getMessage());
            result.put("files", java.util.Collections.emptyList());
        }
        return result;
    }

    private String getFileExtension(String name) {
        int idx = name.lastIndexOf('.');
        return idx > 0 ? name.substring(idx + 1).toLowerCase() : "";
    }

    /**
     * 上下文压缩 — 将长对话历史摘要为精简版本
     * POST /api/v1/chat/compress
     * <p>
     * 发送当前对话历史给 LLM，让它生成摘要，用摘要替换原始历史。
     * 节省 token，适合长对话场景。
     *
     * Body:
     * <pre>
     * {
     *   "provider": "qwen",
     *   "model": "qwen-plus",
     *   "messages": [ ... 原始对话历史 ... ]
     * }
     * </pre>
     */
    @PostMapping("/chat/compress")
    public Mono<ChatResponse> compressContext(@RequestBody ChatRequest request) {
        log.info("[api] Compress context: messages={}", request.getMessages() != null ? request.getMessages().size() : 0);

        // 构建摘要请求
        ChatRequest summaryReq = new ChatRequest();
        summaryReq.setProvider(request.getProvider());
        summaryReq.setModel(request.getModel());

        List<ChatMessage> messages = new java.util.ArrayList<>();
        messages.add(ChatMessage.builder()
                .role("system")
                .content("你是对话摘要助手。请将以下对话历史压缩为一段简洁的摘要（500字以内），保留关键信息、用户意图和重要结论。用第三人称描述。")
                .build());

        // 把原始对话拼接成文本
        StringBuilder dialogue = new StringBuilder();
        if (request.getMessages() != null) {
            for (ChatMessage msg : request.getMessages()) {
                String role = msg.getRole();
                String content = msg.getTextContent();
                if (content != null && !content.trim().isEmpty()) {
                    dialogue.append(role).append(": ").append(content).append("\n\n");
                }
            }
        }
        messages.add(ChatMessage.builder()
                .role("user")
                .content("请压缩以下对话历史：\n\n" + dialogue.toString())
                .build());

        summaryReq.setMessages(messages);
        return gatewayService.chat(summaryReq);
    }

    // ========== 会话管理接口 ==========

    /**
     * 获取会话信息
     */
    @GetMapping("/session/{sessionId}")
    public Mono<AiSession> getSession(@PathVariable String sessionId) {
        return sessionService.getSession(sessionId);
    }

    /**
     * 删除会话 (清除历史记忆)
     */
    @DeleteMapping("/session/{sessionId}")
    public Mono<java.util.Map<String, Boolean>> deleteSession(@PathVariable String sessionId) {
        return sessionService.deleteSession(sessionId)
                .map(deleted -> java.util.Collections.singletonMap("success", deleted));
    }

    // ========== 信息查询接口 ==========

    /**
     * 健康检查
     */
    @GetMapping("/health")
    public Object health() {
        return java.util.Collections.singletonMap("status", "UP");
    }

    /**
     * 获取网关信息 (已配置的提供商和模型)
     */
    @GetMapping("/info")
    public Object info() {
        return gatewayService.getProviderInfo();
    }

    // ========== Prompt 模板接口 ==========

    /**
     * 列出所有模板
     * GET /api/v1/templates
     */
    @GetMapping("/templates")
    public java.util.List<PromptTemplate> listTemplates() {
        return templateService.listTemplates();
    }

    /**
     * 获取单个模板
     * GET /api/v1/templates/{id}
     */
    @GetMapping("/templates/{id}")
    public Mono<PromptTemplate> getTemplate(@PathVariable String id) {
        return templateService.getTemplate(id)
                .map(Mono::just)
                .orElse(Mono.empty());
    }

    /**
     * 渲染模板（替换变量）
     * POST /api/v1/templates/{id}/render
     * Body: {"role": "高级工程师", "language": "Java"}
     */
    @PostMapping("/templates/{id}/render")
    public Mono<Map<String, String>> renderTemplate(
            @PathVariable String id,
            @RequestBody Map<String, String> variables) {
        try {
            String rendered = templateService.render(id, variables);
            return Mono.just(java.util.Collections.singletonMap("prompt", rendered));
        } catch (IllegalArgumentException e) {
            return Mono.just(java.util.Collections.singletonMap("error", e.getMessage()));
        }
    }

    // ========== Token 用量管理接口 ==========

    /**
     * 查询 Token 用量汇总
     * GET /api/v1/usage
     */
    @GetMapping("/usage")
    public Mono<Map<String, Object>> getTokenUsage() {
        return tokenMeterService.getUsage();
    }

    /**
     * 查询最近 N 天每日 Token 消耗趋势
     * GET /api/v1/usage/daily?days=7
     */
    @GetMapping("/usage/daily")
    public Mono<Map<String, Object>> getDailyUsage(
            @RequestParam(required = false, defaultValue = "7") int days) {
        return tokenMeterService.getDailyUsage(Math.min(days, 30));
    }

    /**
     * 更新某个 provider + model 的总额度
     * POST /api/v1/usage/quota
     * Body: {"provider":"qwen","model":"qwen-plus","quota":1000000}
     */
    @PostMapping("/usage/quota")
    public Mono<Map<String, Object>> updateQuota(@RequestBody Map<String, Object> body) {
        String provider = (String) body.get("provider");
        String model = (String) body.get("model");
        Object quotaObj = body.get("quota");
        if (provider == null || model == null || quotaObj == null) {
            return Mono.just(Map.of("error", "参数缺失: 需要 provider, model, quota"));
        }
        long quota;
        try {
            quota = Long.parseLong(quotaObj.toString());
        } catch (NumberFormatException e) {
            return Mono.just(Map.of("error", "quota 必须是数字"));
        }
        if (quota < 0) {
            return Mono.just(Map.of("error", "quota 不能为负数"));
        }
        return tokenMeterService.updateQuota(provider, model, quota);
    }

    /**
     * 重置某个 model 的已用 token（清零用量，保留额度）
     * POST /api/v1/usage/reset
     * Body: {"provider":"qwen","model":"qwen-plus"}
     */
    @PostMapping("/usage/reset")
    public Mono<Map<String, Object>> resetUsage(@RequestBody Map<String, Object> body) {
        String provider = (String) body.get("provider");
        String model = (String) body.get("model");
        if (provider == null || model == null) {
            return Mono.just(Map.of("error", "参数缺失: 需要 provider, model"));
        }
        return tokenMeterService.resetUsage(provider, model);
    }

    // ========== 模型发现 ==========

    /**
     * 列出指定提供商的可用模型
     * <p>
     * GET /api/v1/models?provider=ollama
     * <p>
     * 动态查询各提供商的模型列表：
     * - ollama: 代理 /api/tags（本地实时模型）
     * - openai/deepseek/qwen/opencode: 代理 /v1/models（OpenAI 兼容）
     * <p>
     * 所有动态查询失败时 fallback 到 application.yml 静态配置。
     */
    @GetMapping("/models")
    public Map<String, Object> listModels(@RequestParam(required = false) String provider) {
        if (provider == null || provider.isEmpty()) {
            provider = properties.getDefaultProvider();
        }

        List<Map<String, Object>> models = modelDiscoveryService.listModelInfos(provider);

        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("provider", provider);
        result.put("models", models);
        result.put("count", models.size());
        return result;
    }
}
