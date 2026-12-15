package org.vtrade.llm.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 恢复对话请求
 * <p>
 * 用户回答 Agent 的问题后，调用 /chat/resume 接口恢复对话。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ResumeRequest {
    
    /** 会话标识 */
    private String sessionId;
    
    /** 用户的回答（自由文本） */
    private String answer;
    
    /** 用户选择的选项索引（如果从选项中选择） */
    private Integer selectedOptionIndex;
    
    /** 原始聊天请求（包含 provider/model/messages 等） */
    private ChatRequest originalRequest;
}
