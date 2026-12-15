package org.vtrade.llm.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.vtrade.llm.model.ChatRequest;
import org.vtrade.llm.model.HumanQuestion;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 待人类确认的会话管理
 * <p>
 * 当 Agent 调用 askHuman 工具后，保存当前会话状态，
 * 等待用户回答后恢复。
 * <p>
 * 使用内存存储（ConcurrentHashMap），生产环境可替换为 Redis。
 */
@Slf4j
@Service
public class PendingHumanSession {
    
    /** sessionId -> PendingSession */
    private final Map<String, PendingSession> sessions = new ConcurrentHashMap<>();
    
    /**
     * 保存待确认会话
     */
    public void save(String sessionId, ChatRequest request, HumanQuestion question) {
        sessions.put(sessionId, new PendingSession(request, question));
        log.info("[PendingHumanSession] Saved session: {}, question: {}", 
                sessionId, truncate(question.getQuestion(), 50));
    }
    
    /**
     * 获取待确认会话
     */
    public PendingSession get(String sessionId) {
        return sessions.get(sessionId);
    }
    
    /**
     * 移除会话（用户回答后）
     */
    public void remove(String sessionId) {
        sessions.remove(sessionId);
        log.info("[PendingHumanSession] Removed session: {}", sessionId);
    }
    
    /**
     * 检查会话是否存在
     */
    public boolean exists(String sessionId) {
        return sessions.containsKey(sessionId);
    }
    
    private String truncate(String s, int maxLen) {
        if (s == null) return "";
        return s.length() <= maxLen ? s : s.substring(0, maxLen) + "...";
    }
    
    /**
     * 待确认会话数据
     */
    @lombok.Data
    @lombok.AllArgsConstructor
    public static class PendingSession {
        private final ChatRequest request;
        private final HumanQuestion question;
    }
}
