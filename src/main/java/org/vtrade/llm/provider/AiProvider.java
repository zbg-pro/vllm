package org.vtrade.llm.provider;

import org.vtrade.llm.model.ChatMessage;
import org.vtrade.llm.model.ChatRequest;
import org.vtrade.llm.model.ChatResponse;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * AI 模型提供者统一接口
 * 所有厂商实现此接口，网关通过此接口统一调用
 */
public interface AiProvider {

    /**
     * 提供商标识 (openai / deepseek / qwen / ollama / opencode)
     */
    String getProviderCode();

    /**
     * 非流式调用 - 同步返回完整回复
     *
     * @param request  统一请求 (已包含 messages、temperature 等)
     * @return 统一响应
     */
    Mono<ChatResponse> chat(ChatRequest request);

    /**
     * 流式调用 - SSE 返回 (Server-Sent Events)
     * 每次发射一个文本块
     *
     * @param request  统一请求
     * @return Flux 流，每个元素是一个 SSE 文本块
     */
    Flux<ChatResponse> chatStream(ChatRequest request);
}
