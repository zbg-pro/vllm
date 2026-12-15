package org.vtrade.llm.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.*;

import java.util.List;
import java.util.Map;

/**
 * 统一聊天响应模型 (网关返回的统一格式)
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class ChatResponse {

    /** 唯一请求 ID */
    private String id;

    /** 使用的模型名称 */
    private String model;

    /** 使用的提供商 */
    private String provider;

    /** 回复内容文本 */
    private String content;

    /** 思考过程文本（思考模型如 qwen3/qwen3.5 的 reasoning） */
    private String reasoning;

    /** 完整的消息对象 (assistant message) */
    private ChatMessage message;

    /** 消息列表 (含历史) */
    private List<ChatMessage> messages;

    /** 模型输入 token 数 */
    private Integer promptTokens;

    /** 模型输出 token 数 */
    private Integer completionTokens;

    /** 总 token 数 */
    private Integer totalTokens;

    /** 原始 finish_reason */
    private String finishReason;

    /** 创建时间戳 */
    private Long created;

    /** 错误信息 (如果有) */
    private ErrorInfo error;

    /** 会话 ID */
    private String sessionId;

    /** 流式 SSE 数据块 */
    private List<SseChunk> chunks;

    /** 工具调用请求（LLM 要求调用工具时返回，Agent 模式） */
    private List<ToolCall> toolCalls;

    /** Agent 工具调用步骤记录（展示给前端） */
    private List<Map<String, Object>> toolSteps;

    /** HITL: Agent 向人类提出的问题（当 finishReason="needs_human_input" 时） */
    private HumanQuestion humanQuestion;

    /** RAG 检索来源清单：编号与回答里的 [参考资料 n] 一一对应，流式开始时先发一条 */
    private List<Reference> references;

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Reference {
        /** 编号，对应回答中的 [参考资料 n] */
        private Integer index;
        /** 来源文档标题 */
        private String title;
        /** 相似度（0-1） */
        private Double similarity;
        /** 原文片段（前 200 字） */
        private String snippet;
        /** 文档 id，供后续「点击查看原文」使用 */
        private String docId;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class ErrorInfo {
        private String code;
        private String message;
        private String providerError;
    }

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class SseChunk {
        private String content;
        private String reasoning;
        private String finishReason;
        private Integer promptTokens;
        private Integer completionTokens;
    }
}
