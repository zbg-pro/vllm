package org.vtrade.llm.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * Agent 向人类提出的问题
 * <p>
 * 当 Agent 在推理过程中遇到关键决策点时，
 * 通过 askHuman 工具向人类提问，等待确认后再继续。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class HumanQuestion {
    
    /** Agent 提出的问题 */
    private String question;
    
    /** 建议选项列表（2-3 个） */
    private List<String> options;
    
    /** Agent 推荐的选项 */
    private String recommendation;
    
    /** 推荐理由 */
    private String recommendationReason;
    
    /** 会话标识（用于恢复对话） */
    private String sessionId;
}
