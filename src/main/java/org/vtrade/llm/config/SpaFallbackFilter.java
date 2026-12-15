package org.vtrade.llm.config;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * 单页应用（Vue Router history 模式）的刷新回退。
 *
 * 前端用的是 createWebHistory，像 /vector、/rag 这种路径在浏览器里刷新时
 * 会直接请求后端；后端如果没有对应资源就返回 404。
 * 这里把「不含扩展名、且不是接口/WebSocket」的 GET 请求内部改写到 /index.html，
 * 交给前端路由接管，等价于 nginx 的 try_files $uri /index.html。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class SpaFallbackFilter implements WebFilter {

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path = request.getURI().getPath();

        if (!HttpMethod.GET.equals(request.getMethod())) {
            return chain.filter(exchange);
        }
        // 接口、WebSocket、静态资源（含 .js/.css/.png 等）不处理
        if (path.startsWith("/api/") || path.startsWith("/ws") || path.contains(".")) {
            return chain.filter(exchange);
        }

        ServerHttpRequest rewritten = request.mutate().path("/index.html").build();
        return chain.filter(exchange.mutate().request(rewritten).build());
    }
}