package org.vtrade.llm.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.config.WebFluxConfigurer;
import org.springframework.web.reactive.handler.SimpleUrlHandlerMapping;
import org.springframework.web.reactive.socket.WebSocketHandler;
import org.springframework.web.reactive.socket.server.support.WebSocketHandlerAdapter;
import org.vtrade.llm.controller.WebSocketChatController;

import java.util.Collections;

/**
 * WebFlux + WebSocket 配置
 */
@Slf4j
@Configuration
public class WebSocketConfig implements WebFluxConfigurer {

    @Autowired(required = false)
    private WebSocketChatController wsController;

    @Bean
    public SimpleUrlHandlerMapping webSocketHandlerMapping() {
        SimpleUrlHandlerMapping mapping = new SimpleUrlHandlerMapping();
        mapping.setUrlMap(Collections.singletonMap(
                "/ws/chat",
                (WebSocketHandler) session -> wsController.webSocketChatHandler().handle(session)
        ));
        mapping.setOrder(-1); // 高优先级
        return mapping;
    }

    @Bean
    public WebSocketHandlerAdapter handlerAdapter() {
        return new WebSocketHandlerAdapter();
    }
}
