package org.vtrade.llm.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.*;

import java.util.List;

/**
 * 聊天消息模型
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class ChatMessage {

    /** 角色: system / user / assistant / tool */
    private String role;

    /** 消息内容 (文本或内容数组, 用于多模态)
     *  Function Calling 时 assistant 消息的 content 可能为 null，
     *  OpenAI 协议要求此时 content 字段必须存在且为 null，故用 ALWAYS 覆盖类级别 NON_NULL */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    private Object content;

    /** 消息名称 (function calling 时使用) */
    @Builder.Default
    private String name = null;

    /** tool_calls（assistant 消息携带的工具调用请求） */
    @JsonProperty("tool_calls")
    private List<ToolCall> toolCalls;

    /** tool_call_id（tool 角色消息必须携带，关联到 assistant 的 tool_calls[].id） */
    @JsonProperty("tool_call_id")
    private String toolCallId;

    // ========== 工厂方法 ==========

    public static ChatMessage system(String content) {
        return ChatMessage.builder().role("system").content(content).build();
    }

    public static ChatMessage user(String content) {
        return ChatMessage.builder().role("user").content(content).build();
    }

    public static ChatMessage assistant(String content) {
        return ChatMessage.builder().role("assistant").content(content).build();
    }

    /**
     * 获取纯文本内容
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public String getTextContent() {
        if (content instanceof String) {
            return (String) content;
        }
        if (content != null) {
            return content.toString();
        }
        return "";
    }
}
