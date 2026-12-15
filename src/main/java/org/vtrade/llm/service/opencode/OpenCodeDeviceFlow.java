package org.vtrade.llm.service.opencode;

import cn.hutool.http.HttpRequest;
import cn.hutool.http.HttpResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * OpenCode 设备码授权协议客户端（RFC 8628）
 *
 * <p>协议常量实测取证于 2026-12-08（真实端点探测）：</p>
 * <ul>
 *   <li>发起：{@code POST {console}/auth/device/code}，body {@code {"client_id":"opencode-cli","supports_org_scope":true}}</li>
 *   <li>轮询/刷新：{@code POST {console}/auth/device/token}，grant_type 分别为
 *       {@code urn:ietf:params:oauth:grant-type:device_code} 与 {@code refresh_token}</li>
 *   <li>错误响应双风格兼容：RFC 标准 {@code {"error":"authorization_pending|slow_down|expired_token"}}
 *       与 opencode 私有 {@code {"_tag":"DeviceAuthFailed",...}}</li>
 * </ul>
 */
@Slf4j
@Component
public class OpenCodeDeviceFlow {

    /** opencode 官方 console 服务（client_id 与端点均取证自 CLI 二进制 v2.4.2） */
    public static final String DEFAULT_CONSOLE_BASE = "https://opencode.ai/console";
    private static final String CLIENT_ID = "opencode-cli";
    private static final String GRANT_DEVICE = "urn:ietf:params:oauth:grant-type:device_code";
    private static final String GRANT_REFRESH = "refresh_token";
    private static final int HTTP_TIMEOUT_MS = 15_000;

    private final String consoleBaseUrl;
    private final ObjectMapper mapper = new ObjectMapper();

    public OpenCodeDeviceFlow() {
        this(DEFAULT_CONSOLE_BASE);
    }

    /** 测试注入本地回放服务地址用 */
    public OpenCodeDeviceFlow(String consoleBaseUrl) {
        this.consoleBaseUrl = consoleBaseUrl;
    }

    /** 发起授权：申请设备码，返回给用户浏览器打开的验证地址与轮询参数 */
    public DeviceCodeStart startAuthorization() {
        JsonNode n = post(consoleBaseUrl + "/auth/device/code",
                "{\"client_id\":\"" + CLIENT_ID + "\",\"supports_org_scope\":true}",
                "发起设备码申请");
        // 验证地址优先带 code 的 complete 版本（CLI 同款），相对路径按 URL 解析语义基于 console 补全：
        // 以 / 开头的绝对路径替换 base 的整个 path（否则 /console base + /console/device 会拼出 console/console）
        String rawUrl = n.path("verification_uri_complete").asText("");
        if (rawUrl.isBlank()) {
            rawUrl = n.path("verification_uri").asText("");
        }
        if (rawUrl.startsWith("http")) {
            return new DeviceCodeStart(
                    n.path("device_code").asText(),
                    n.path("user_code").asText(),
                    rawUrl,
                    n.path("interval").asInt(5),
                    System.currentTimeMillis() + n.path("expires_in").asInt(600) * 1000L);
        }
        java.net.URI baseUri = java.net.URI.create(consoleBaseUrl.endsWith("/") ? consoleBaseUrl : consoleBaseUrl + "/");
        String url = baseUri.resolve(rawUrl).toString();
        return new DeviceCodeStart(
                n.path("device_code").asText(),
                n.path("user_code").asText(),
                url,
                n.path("interval").asInt(5),
                System.currentTimeMillis() + n.path("expires_in").asInt(600) * 1000L);
    }

    /** 轮询一次授权状态：用户尚未授权返回 PENDING，完成返回 SUCCESS(token) */
    public PollResult pollOnce(String deviceCode) {
        String body = "{\"client_id\":\"" + CLIENT_ID + "\",\"device_code\":\"" + deviceCode
                + "\",\"grant_type\":\"" + GRANT_DEVICE + "\"}";
        JsonNode n = post(consoleBaseUrl + "/auth/device/token", body, "轮询授权状态");
        // 实测 pending 响应为混合风格：{"_tag":"DeviceTokenError","error":"authorization_pending",...}
        // 故 RFC error 字段优先于 _tag 判定，命中已知轮询状态绝不判 FAILED
        String err = n.path("error").asText("");
        switch (err) {
            case "authorization_pending": return PollResult.pending();
            case "slow_down": return PollResult.slowDown();
            case "expired_token": return PollResult.expired();
            default: break;
        }
        String tag = n.path("_tag").asText("");
        if (!tag.isBlank()) {
            return PollResult.failed(n.path("message").asText(err.isBlank() ? tag : err + " / " + tag));
        }
        if (n.path("access_token").isMissingNode()) {
            return PollResult.failed("响应缺少 access_token（防御：不将空响应误判成功）");
        }
        return PollResult.success(new TokenResponse(
                n.path("access_token").asText(),
                n.path("refresh_token").asText(),
                n.path("expires_in").asInt()));
    }

    /**
     * 用刷新令牌换新凭据。
     * 语义区分：网络/超时等<b>传输异常</b>直接抛 {@link IllegalStateException}（可重试，凭据未失效）；
     * 服务端明确拒绝（_tag 失败 / 缺 access_token，即 refresh_token 已作废）返回 empty（需重新授权）。
     */
    public java.util.Optional<TokenResponse> refreshToken(String refreshToken) {
        String body = "{\"client_id\":\"" + CLIENT_ID + "\",\"grant_type\":\"" + GRANT_REFRESH
                + "\",\"refresh_token\":\"" + refreshToken + "\"}";
        JsonNode n = post(consoleBaseUrl + "/auth/device/token", body, "刷新令牌");
        if (!n.path("_tag").asText("").isBlank() || n.path("access_token").isMissingNode()) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(new TokenResponse(
                n.path("access_token").asText(),
                n.path("refresh_token").asText(),
                n.path("expires_in").asInt()));
    }

    /** 统一 POST JSON：非 2xx 也读取 body 交由上层按风格解析；网络异常包装为 IllegalState */
    private JsonNode post(String url, String jsonBody, String action) {
        try (HttpResponse resp = HttpRequest.post(url)
                .header("Content-Type", "application/json")
                .body(jsonBody)
                .timeout(HTTP_TIMEOUT_MS)
                .execute()) {
            String bodyText = resp.body();
            if (resp.getStatus() < 200 || resp.getStatus() >= 300) {
                // 只记状态码不打响应体，避免 DEBUG 环境泄露凭据类内容（N3）
                log.debug("[OpenCodeOAuth] {} HTTP {}", action, resp.getStatus());
            }
            return mapper.readTree(bodyText == null ? "{}" : bodyText);
        } catch (Exception e) {
            throw new IllegalStateException(action + " 请求失败: " + e.getMessage(), e);
        }
    }

    /** 发起授权的响应 */
    public record DeviceCodeStart(String deviceCode,
                                  String userCode,
                                  String verificationUrl,
                                  int intervalSeconds,
                                  long expiresAtEpochMs) {
    }    /** 换取/刷新成功后的令牌 */
    public record TokenResponse(String accessToken,
                                String refreshToken,
                                int expiresInSec) {
    }

    /** 轮询单次结果：状态 + 成功令牌 + 失败原因 */
    public record PollResult(Status status, TokenResponse token, String errorMessage) {

        public enum Status { PENDING, SLOW_DOWN, EXPIRED, SUCCESS, FAILED }

        public static PollResult pending() { return new PollResult(Status.PENDING, null, null); }

        public static PollResult slowDown() { return new PollResult(Status.SLOW_DOWN, null, null); }

        public static PollResult expired() { return new PollResult(Status.EXPIRED, null, null); }

        public static PollResult success(TokenResponse t) { return new PollResult(Status.SUCCESS, t, null); }

        public static PollResult failed(String msg) { return new PollResult(Status.FAILED, null, msg); }
    }
}
