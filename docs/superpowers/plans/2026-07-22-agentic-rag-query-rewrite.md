# Agentic RAG - QueryRewriteTool 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 新建 `QueryRewriteTool`，让 Agent 在 RAG 检索前自主决定是否需要改写查询关键词，实现 Agentic RAG 的核心闭环。

**Architecture:** `QueryRewriteTool` 实现 `ToolHandler` 接口，`@Component` 自动注册到 `ToolRegistry`。工具内部用 `HttpUtil` 直接调用本地 Ollama `/v1/chat/completions`（非流式），将用户的原始问题改写为 3-5 个适合向量检索的关键词组合，返回 JSON。Agent 在 ReAct 循环中先调用本工具获取改写关键词，再调用 `KnowledgeSearchTool` 检索。

**Tech Stack:** Java 17, Spring Boot, Hutool HttpUtil, Ollama OpenAI-compatible API, Jackson

## Global Constraints

- 复用现有 `ToolHandler` 接口（`src/main/java/org/vtrade/llm/service/ToolHandler.java`），不新增接口
- 复用 `ToolDefinition.function()` 工厂方法
- 工具内部调 LLM 用 `cn.hutool.http.HttpUtil`（项目已用），不引入新依赖
- LLM 调用地址从 `LlmProperties` 读取 Ollama 配置（`base-url` + `api-key`），不硬编码
- `execute()` 是同步方法，LLM 调用设 30s 超时，失败时降级返回原始问题
- 遵循现有工具的 `execute` 返回格式：成功返回 JSON 结果，失败返回 `{"error": "..."}` JSON

---

### Task 1: 创建 QueryRewriteTool 骨架

**Files:**
- Create: `src/main/java/org/vtrade/llm/tool/QueryRewriteTool.java`

**Interfaces:**
- Consumes: `ToolHandler`（`src/main/java/org/vtrade/llm/service/ToolHandler.java`）、`ToolDefinition.function()`（`src/main/java/org/vtrade/llm/model/ToolDefinition.java:44`）、`LlmProperties`（`src/main/java/org/vtrade/llm/config/LlmProperties.java`）
- Produces: `QueryRewriteTool` Bean，自动注册到 `ToolRegistry`，工具名 `query_rewrite`

- [ ] **Step 1: 编写 QueryRewriteTool 完整实现**

参考 `KnowledgeSearchTool`（`src/main/java/org/vtrade/llm/tool/KnowledgeSearchTool.java`）的结构：`@Component` + `@Slf4j` + 实现 `ToolHandler`。

```java
package org.vtrade.llm.tool;

import cn.hutool.http.HttpUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.ToolDefinition;
import org.vtrade.llm.service.ToolHandler;

import java.util.*;

/**
 * 查询改写工具（Agentic RAG 核心）
 * <p>
 * 将用户的自然语言问题改写为 3-5 个适合向量检索的关键词组合。
 * 解决"明朝第三个皇帝"这类需要推理的问题直接检索匹配不到的痛点。
 * <p>
 * 典型 Agent 调用链：
 * 1. query_rewrite("明朝第三个皇帝是谁") → ["朱棣 永乐帝", "靖难之役", "明朝皇帝继位顺序"]
 * 2. knowledge_search(query="朱棣 永乐帝") → 检索成功
 */
@Slf4j
@Component
public class QueryRewriteTool implements ToolHandler {

    private final ObjectMapper mapper = new ObjectMapper();

    @Autowired
    private LlmProperties properties;

    @Override
    public String getName() {
        return "query_rewrite";
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.function(
                "query_rewrite",
                "将用户的自然语言问题改写为多个适合知识库向量检索的关键词组合。"
                        + "当用户的问题包含序数词（如'第三个''最后一位'）、需要推理才能得出检索关键词时，"
                        + "应先调用此工具改写查询，再用改写结果调用 knowledge_search。",
                new LinkedHashMap<String, Object>() {{
                    put("type", "object");
                    put("properties", new LinkedHashMap<String, Object>() {{
                        put("question", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", "用户的原始问题");
                        }});
                        put("knowledgeBase", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", "知识库名称（可选，用于辅助改写）");
                        }});
                    }});
                    put("required", Collections.singletonList("question"));
                }}
        );
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        String question = (String) arguments.get("question");
        if (question == null || question.trim().isEmpty()) {
            return buildError("question 参数不能为空");
        }

        try {
            log.info("[QueryRewrite] Rewriting question: {}", question);

            // 从配置读取 Ollama 连接信息
            LlmProperties.ProviderConfig ollamaConfig = properties.getProviders().get("ollama");
            if (ollamaConfig == null) {
                log.warn("[QueryRewrite] Ollama provider not configured, fallback to original question");
                return buildFallbackResult(question);
            }

            String baseUrl = ollamaConfig.getBaseUrl();
            String apiKey = ollamaConfig.getApiKey();
            String model = "qwen3:8b";

            // 构造改写 prompt
            String rewritePrompt = buildRewritePrompt(question);

            // 构造请求体
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", model);
            body.put("stream", false);
            body.put("temperature", 0.3);

            List<Map<String, String>> messages = new ArrayList<>();
            messages.add(Map.of("role", "system", "content", rewritePrompt));
            messages.add(Map.of("role", "user", "content", question));
            body.put("messages", messages);

            String jsonBody = mapper.writeValueAsString(body);

            // 调用 Ollama（非流式，30s 超时）
            long t0 = System.currentTimeMillis();
            String resp = HttpUtil.createPost(baseUrl + "/chat/completions")
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .body(jsonBody)
                    .timeout(30000)
                    .execute()
                    .body();
            long elapsed = System.currentTimeMillis() - t0;

            // 解析响应
            @SuppressWarnings("unchecked")
            Map<String, Object> respMap = mapper.readValue(resp, Map.class);
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> choices = (List<Map<String, Object>>) respMap.get("choices");
            if (choices == null || choices.isEmpty()) {
                log.warn("[QueryRewrite] Empty response from LLM, fallback");
                return buildFallbackResult(question);
            }

            @SuppressWarnings("unchecked")
            Map<String, Object> message = (Map<String, Object>) choices.get(0).get("message");
            String content = (String) message.get("content");

            // 解析 LLM 返回的改写关键词
            List<String> rewrittenQueries = parseRewrittenQueries(content);

            log.info("[QueryRewrite] Rewritten in {}ms: {} → {}", elapsed, question, rewrittenQueries);

            // 返回 JSON 结果
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("originalQuestion", question);
            result.put("rewrittenQueries", rewrittenQueries);
            result.put("suggestion", "请使用 rewrittenQueries 中的关键词调用 knowledge_search 工具进行检索");
            return mapper.writeValueAsString(result);

        } catch (Exception e) {
            log.error("[QueryRewrite] Failed: {}", e.getMessage(), e);
            return buildFallbackResult(question);
        }
    }

    /**
     * 构造改写 system prompt
     */
    private String buildRewritePrompt(String question) {
        return "你是一个查询改写助手。用户会给你一个问题，你需要将其改写为 3-5 个适合知识库向量检索的关键词组合。\n\n"
                + "改写规则：\n"
                + "1. 如果问题包含序数词（如'第三个''最后一位''第N任'），根据你的知识推断具体对象，生成包含该对象名称的检索词\n"
                + "2. 每个改写查询应该是 3-8 个词的简洁组合，适合语义搜索\n"
                + "3. 覆盖不同角度：人物名、事件名、相关概念\n"
                + "4. 只输出改写后的查询，每行一个，不要加编号和解释\n\n"
                + "示例：\n"
                + "问题：明朝第三个皇帝是谁\n"
                + "朱棣 永乐帝 靖难之役\n"
                + "明朝皇帝继位顺序\n"
                + "朱棣 朱元璋 皇位传承\n";
    }

    /**
     * 解析 LLM 返回的改写结果（按行分割）
     */
    private List<String> parseRewrittenQueries(String content) {
        if (content == null || content.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<String> queries = new ArrayList<>();
        for (String line : content.trim().split("\n")) {
            String cleaned = line.trim()
                    .replaceAll("^[0-9]+[.、)]\\s*", "")  // 去掉行首编号
                    .replaceAll("^[\\-•*]\\s*", "");       // 去掉 bullet 符号
            if (!cleaned.isEmpty() && cleaned.length() <= 100) {
                queries.add(cleaned);
            }
        }
        return queries.isEmpty() ? Collections.singletonList(content.trim()) : queries;
    }

    /**
     * 降级：LLM 调用失败时返回原始问题
     */
    private String buildFallbackResult(String question) {
        try {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("originalQuestion", question);
            result.put("rewrittenQueries", Collections.singletonList(question));
            result.put("suggestion", "改写服务暂不可用，请直接使用原始问题调用 knowledge_search");
            return mapper.writeValueAsString(result);
        } catch (Exception e) {
            return "{\"error\": \"查询改写失败且降级也失败\"}";
        }
    }

    private String buildError(String message) {
        try {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("error", message);
            return mapper.writeValueAsString(err);
        } catch (Exception e) {
            return "{\"error\": \"" + message + "\"}";
        }
    }
}
```

- [ ] **Step 2: 编译验证**

Run: `JAVA_HOME=/Users/zhanglin/Library/Java/JavaVirtualMachines/ms-17.0.18/Contents/Home mvn compile -q`
Expected: 无输出（编译成功）

- [ ] **Step 3: 启动服务验证工具注册**

Run: `JAVA_HOME=... mvn spring-boot:run`，观察日志
Expected: `[ToolRegistry] Registered N tools: [..., query_rewrite]`

- [ ] **Step 4: 用 Agent 模式测试完整 Agentic RAG 流程**

通过 `/api/v1/chat/agent/stream` 端点测试：
```json
{
  "provider": "ollama",
  "model": "qwen3:8b",
  "messages": [{"role": "user", "content": "明朝第三个皇帝是谁"}]
}
```
Expected: Agent thinking → tool_call: query_rewrite → tool_call: knowledge_search → 最终回答包含"朱棣"

- [ ] **Step 5: Commit**

```bash
git add src/main/java/org/vtrade/llm/tool/QueryRewriteTool.java
git commit -m "feat: add QueryRewriteTool for Agentic RAG

让 Agent 在 RAG 检索前自主改写查询关键词，
解决'明朝第三个皇帝'等需要推理的问题直接检索匹配不到的痛点。

工具内部调用 Ollama (qwen3:8b) 生成改写关键词，
失败时降级返回原始问题。"
```
