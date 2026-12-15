package org.vtrade.llm.controller;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.web.reactive.socket.WebSocketHandler;
import org.springframework.web.reactive.socket.WebSocketMessage;
import org.springframework.web.reactive.socket.WebSocketSession;
import org.vtrade.llm.model.ChatRequest;
import org.vtrade.llm.model.ChatResponse;
import org.vtrade.llm.service.AiGatewayService;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * WebSocket 聊天控制器
 * 支持通过 WebSocket 进行实时双向通信
 *
 * 连接地址: ws://host:8090/ws/chat
 *
 * 协议格式:
 * Client -> Server: JSON {"provider":"openai","model":"gpt-3.5-turbo","messages":[...],"stream":true}
 * Server -> Client: JSON (ChatResponse 格式, 流式时逐块发送)
 */
@Slf4j
@Controller
public class WebSocketChatController {

    @Autowired
    private AiGatewayService gatewayService;

    @Autowired
    private ObjectMapper objectMapper;

    public WebSocketHandler webSocketChatHandler() {
        return this::handleWebSocket;
    }

    private Mono<Void> handleWebSocket(WebSocketSession wsSession) {
        log.debug("[ws] New connection: id={}", wsSession.getId());

        return wsSession.receive()
                .map(WebSocketMessage::getPayloadAsText)
                .flatMap(text -> {
                    try {
                        ChatRequest request = objectMapper.readValue(text, ChatRequest.class);
                        boolean stream = Boolean.TRUE.equals(request.getStream());

                        if (stream) {
                            // 流式: 每个 chunk 发送一条 WebSocket 消息
                            Flux<ChatResponse> flux = gatewayService.chatStream(request);
                            return flux.map(resp -> {
                                try {
                                    return wsSession.textMessage(objectMapper.writeValueAsString(resp));
                                } catch (Exception e) {
                                    return wsSession.textMessage("{\"error\":\"" + e.getMessage() + "\"}");
                                }
                            });
                        } else {
                            // 非流式: 等待完成后发送一条消息
                            return Mono.fromCallable(() -> {
                                ChatResponse resp = gatewayService.chat(request).block();
                                try {
                                    return wsSession.textMessage(objectMapper.writeValueAsString(resp));
                                } catch (Exception e) {
                                    return wsSession.textMessage("{\"error\":\"" + e.getMessage() + "\"}");
                                }
                            });
                        }
                    } catch (Exception e) {
                        log.error("[ws] Parse error: {}", e.getMessage());
                        return Mono.just(wsSession.textMessage(
                                "{\"error\":\"Invalid JSON: " + e.getMessage() + "\"}"));
                    }
                })
                .concatWith(Mono.defer(() -> {
                    log.debug("[ws] Connection closed: id={}", wsSession.getId());
                    return Mono.empty();
                }))
                .then();
    }
}
