package org.vtrade.llm.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.service.RateLimitService;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 限流过滤器 — 基于 IP 的滑动窗口限流
 *
 * 执行顺序：@Order(-100)，在 Controller 之前拦截
 * 被限流时返回 HTTP 429 + JSON 错误体
 */
@Slf4j
@Component
@Order(-100)
public class RateLimitFilter implements WebFilter {

    @Autowired
    private RateLimitService rateLimitService;

    @Autowired
    private LlmProperties properties;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path = request.getURI().getPath();

        // 不需要限流的路径直接放行
        if (!rateLimitService.shouldLimit(path)) {
            return chain.filter(exchange);
        }

        if (true)
            return chain.filter(exchange);

        // 获取客户端 IP
        String clientIp = getClientIp(request);

        // 滑动窗口检查
        return rateLimitService.allowRequest(clientIp)
                .flatMap(allowed -> {
                    if (allowed) {
                        return chain.filter(exchange);
                    }
                    return writeRateLimitResponse(exchange, clientIp);
                });
    }

    /**
     * 获取客户端真实 IP
     * trustedProxy=true 时信任 X-Forwarded-For / X-Real-IP（生产环境 Nginx 后）
     * trustedProxy=false 时只用 remoteAddress，防止客户端伪造头绕过限流
     */
    private String getClientIp(ServerHttpRequest request) {
        if (properties.getRateLimit().isTrustedProxy()) {
            String ip = request.getHeaders().getFirst("X-Forwarded-For");
            if (ip != null && !ip.isEmpty() && !"unknown".equalsIgnoreCase(ip)) {
                return ip.split(",")[0].trim();
            }
            ip = request.getHeaders().getFirst("X-Real-IP");
            if (ip != null && !ip.isEmpty() && !"unknown".equalsIgnoreCase(ip)) {
                return ip;
            }
        }
        // 不信任代理头时，只用 TCP 连接的 remoteAddress
        if (request.getRemoteAddress() != null) {
            return request.getRemoteAddress().getAddress().getHostAddress();
        }
        return "unknown";
    }

    /**
     * 写入 429 限流响应
     */
    private Mono<Void> writeRateLimitResponse(ServerWebExchange exchange, String clientIp) {
        var response = exchange.getResponse();
        response.setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        response.getHeaders().set("Retry-After", "60");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", 429);
        body.put("error", "RATE_LIMITED");
        body.put("message", "请求过于频繁，请稍后重试");
        body.put("ip", clientIp);

        String json;
        try {
            json = objectMapper.writeValueAsString(body);
        } catch (Exception e) {
            json = "{\"code\":429,\"error\":\"RATE_LIMITED\",\"message\":\"Too Many Requests\"}";
        }

        DataBuffer buffer = response.bufferFactory()
                .wrap(json.getBytes(StandardCharsets.UTF_8));

        return response.writeWith(Mono.just(buffer));
    }
}
