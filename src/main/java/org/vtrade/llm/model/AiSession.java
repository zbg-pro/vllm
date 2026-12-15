package org.vtrade.llm.model;

import lombok.*;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * AI 会话记忆模型
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AiSession {

    /** 会话 ID */
    private String sessionId;

    /** 使用的提供商 */
    private String provider;

    /** 使用的模型 */
    private String model;

    /** 系统提示词 */
    private String systemPrompt;

    /** 消息历史 */
    @Builder.Default
    private List<ChatMessage> history = new ArrayList<>();

    /** 最大保留消息数 */
    @Builder.Default
    private int maxHistory = 20;

    /** 创建时间 */
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();

    /** 最后更新时间 */
    private LocalDateTime updatedAt;

    /** 总请求数 */
    @Builder.Default
    private int requestCount = 0;

    // ========== 方法 ==========

    /**
     * 添加消息到历史记录
     */
    public void addMessage(ChatMessage message) {
        history.add(message);
        this.updatedAt = LocalDateTime.now();
        trimHistory();
    }

    /**
     * 批量添加消息
     */
    public void addMessages(List<ChatMessage> messages) {
        history.addAll(messages);
        this.updatedAt = LocalDateTime.now();
        trimHistory();
    }

    /**
     * 获取当前完整上下文 (包含系统提示)
     */
    public List<ChatMessage> getContext() {
        List<ChatMessage> context = new ArrayList<>();
        if (systemPrompt != null && !systemPrompt.isEmpty()) {
            context.add(ChatMessage.system(systemPrompt));
        }
        context.addAll(history);
        return context;
    }

    /**
     * 截断超出最大长度的历史
     */
    private void trimHistory() {
        while (history.size() > maxHistory) {
            history.remove(0); // 移除最旧的消息
        }
    }

    /**
     * 清空会话
     */
    public void clear() {
        history.clear();
        requestCount = 0;
    }
}
