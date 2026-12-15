package org.vtrade.llm.model;

import lombok.*;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.List;

/**
 * 统一聊天请求模型 (网关对外暴露的标准请求格式)
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChatRequest {

    /** 指定模型提供商, 不填则用默认 */
    private String provider;

    /** 模型 ID, 不填则用默认模型 */
    private String model;

    /** 对话消息列表 */
    @NotNull(message = "消息不能为空")
    private List<ChatMessage> messages = new ArrayList<>();

    /** 系统提示词 (便捷字段, 会自动转为 system message) */
    private String systemPrompt;

    /** 是否流式输出 (SSE) */
    @Builder.Default
    private Boolean stream = false;

    /** 温度参数 (0-2, 越高越随机) */
    @Builder.Default
    private Double temperature = 0.7d;

    /** 最大生成 token 数 */
    @Builder.Default
    private Integer maxTokens = null;

    /** Top-P 采样 */
    @Builder.Default
    private Double topP = 1.0d;

    /** 会话 ID (用于会话记忆) */
    private String sessionId;

    /** 停止词 */
    private List<String> stop;

    /** 可用工具列表（Function Calling，Agent 模式使用） */
    private List<ToolDefinition> tools;

    /**
     * 思考模式覆盖（null=走全局配置，true=强制开启思考，false=强制关闭思考）
     * <p>
     * 普通聊天可由前端设置 true 让模型自由思考；
     * RAG/Agent 不设此字段，走全局默认（disabled=true → 关闭思考）。
     */
    private Boolean thinkingEnabled;

    // ========== 辅助方法 ==========

    /**
     * 合并 systemPrompt 到 messages 列表
     */
    public List<ChatMessage> getEffectiveMessages() {
        List<ChatMessage> result = new ArrayList<>();
        if (systemPrompt != null && !systemPrompt.isEmpty()) {
            result.add(ChatMessage.system(systemPrompt));
        }
        result.addAll(messages);
        return result;
    }
}
