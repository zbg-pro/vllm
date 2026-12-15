package org.vtrade.llm.service.opencode;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OpenCode 设备码协议客户端测试（JDK HttpServer 回放，不访问真实服务端）
 * 覆盖：发起授权请求体/响应映射、轮询五种状态（RFC 标准 error 风格 + opencode _tag 风格）、刷新成功/失败
 */
class OpenCodeDeviceFlowTest {

    static HttpServer server;
    static String base;
    static volatile String lastBody = "";
    static volatile int lastStatus = 200;
    static volatile String responseBody = "{}";

    @BeforeAll
    static void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/auth/device/code", ex -> {
            lastBody = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            respond(ex);
        });
        server.createContext("/auth/device/token", ex -> {
            lastBody = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            respond(ex);
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stop() {
        server.stop(0);
    }

    private static void respond(HttpExchange ex) throws IOException {
        byte[] b = responseBody.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(lastStatus, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
    }

    private static void reset(int status, String body) {
        lastBody = "";
        lastStatus = status;
        responseBody = body;
    }

    @Test
    void startAuthorizationPostsExpectedBodyAndParsesFields() {
        reset(200, "{\"device_code\":\"dc1\",\"user_code\":\"UX-12\","
                + "\"verification_uri\":\"/console/device\","
                + "\"verification_uri_complete\":\"https://opencode.ai/console/device?code=UX-12\","
                + "\"interval\":5,\"expires_in\":600}");
        OpenCodeDeviceFlow flow = new OpenCodeDeviceFlow(base);
        long before = System.currentTimeMillis();
        OpenCodeDeviceFlow.DeviceCodeStart s = flow.startAuthorization();
        assertTrue(lastBody.contains("\"client_id\":\"opencode-cli\""), "请求体必须带 opencode-cli client_id");
        assertTrue(lastBody.contains("\"supports_org_scope\":true"));
        assertEquals("dc1", s.deviceCode());
        assertEquals("UX-12", s.userCode());
        assertEquals("https://opencode.ai/console/device?code=UX-12", s.verificationUrl());
        assertEquals(5, s.intervalSeconds());
        long maxExpiry = before + 600_000L + 5_000L;
        assertTrue(s.expiresAtEpochMs() > before && s.expiresAtEpochMs() < maxExpiry, "过期时间应为 now+600s");
    }

    @Test
    void relativeVerificationUriResolvedAgainstBaseUrl() {
        reset(200, "{\"device_code\":\"dc2\",\"user_code\":\"U2\","
                + "\"verification_uri\":\"/console/device\",\"interval\":5,\"expires_in\":600}");
        OpenCodeDeviceFlow.DeviceCodeStart s = new OpenCodeDeviceFlow(base).startAuthorization();
        assertEquals(base + "/console/device", s.verificationUrl());
    }

    @Test
    void absolutePathVerificationUriReplacesBasePath() throws IOException {
        // 复现真实场景：console base 带 /console 路径 + 服务端返回绝对路径 /console/device
        // 按 URL 相对解析语义必须替换整个 path，不得拼成 /console/console/device（现场踩过的坑）
        server.createContext("/console/auth/device/code", ex -> {
            lastBody = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            respond(ex);
        });
        reset(200, "{\"device_code\":\"dc3\",\"user_code\":\"U3\","
                + "\"verification_uri\":\"/console/device\",\"interval\":5,\"expires_in\":600}");
        OpenCodeDeviceFlow.DeviceCodeStart s =
                new OpenCodeDeviceFlow(base + "/console").startAuthorization();
        assertEquals(base + "/console/device", s.verificationUrl());
    }

    @Test
    void pollPendingUnderRfcStyle() {
        reset(400, "{\"error\":\"authorization_pending\"}");
        OpenCodeDeviceFlow.PollResult r = new OpenCodeDeviceFlow(base).pollOnce("dcX");
        assertEquals(OpenCodeDeviceFlow.PollResult.Status.PENDING, r.status());
        assertTrue(lastBody.contains("\"grant_type\":\"urn:ietf:params:oauth:grant-type:device_code\""));
        assertTrue(lastBody.contains("\"device_code\":\"dcX\""));
    }

    @Test
    void pollSlowDownUnderRfcStyle() {
        reset(429, "{\"error\":\"slow_down\"}");
        assertEquals(OpenCodeDeviceFlow.PollResult.Status.SLOW_DOWN,
                new OpenCodeDeviceFlow(base).pollOnce("dcX").status());
    }

    @Test
    void pollExpiredTerminatesWithExpired() {
        reset(400, "{\"error\":\"expired_token\"}");
        assertEquals(OpenCodeDeviceFlow.PollResult.Status.EXPIRED,
                new OpenCodeDeviceFlow(base).pollOnce("dcX").status());
    }

    @Test
    void pollSuccessMapsTokenFields() {
        reset(200, "{\"access_token\":\"at1\",\"refresh_token\":\"rt1\",\"expires_in\":600}");
        OpenCodeDeviceFlow.PollResult r = new OpenCodeDeviceFlow(base).pollOnce("dcX");
        assertEquals(OpenCodeDeviceFlow.PollResult.Status.SUCCESS, r.status());
        assertEquals("at1", r.token().accessToken());
        assertEquals("rt1", r.token().refreshToken());
        assertEquals(600, r.token().expiresInSec());
    }

    @Test
    void pollTagStyleFailureMapsToFailed() {
        reset(400, "{\"_tag\":\"DeviceAuthFailed\",\"message\":\"client_id is required\"}");
        OpenCodeDeviceFlow.PollResult r = new OpenCodeDeviceFlow(base).pollOnce("dcX");
        assertEquals(OpenCodeDeviceFlow.PollResult.Status.FAILED, r.status());
        assertTrue(r.errorMessage().contains("client_id is required"));
    }

    @Test
    void mixedStylePendingMustNotFail() {
        // 2026-12-08 真实端点取证：pending 是 _tag 与 RFC error 的混合体，不得误判 FAILED
        reset(400, "{\"_tag\":\"DeviceTokenError\",\"error\":\"authorization_pending\","
                + "\"error_description\":\"The authorization request is still pending\"}");
        assertEquals(OpenCodeDeviceFlow.PollResult.Status.PENDING,
                new OpenCodeDeviceFlow(base).pollOnce("dcX").status());
    }

    @Test
    void mixedStyleExpiredMustExpire() {
        reset(400, "{\"_tag\":\"DeviceTokenError\",\"error\":\"expired_token\","
                + "\"error_description\":\"expired\"}");
        assertEquals(OpenCodeDeviceFlow.PollResult.Status.EXPIRED,
                new OpenCodeDeviceFlow(base).pollOnce("dcX").status());
    }

    @Test
    void emptyBodyMustNotFakeSuccess() {
        reset(400, "{}");
        assertEquals(OpenCodeDeviceFlow.PollResult.Status.FAILED,
                new OpenCodeDeviceFlow(base).pollOnce("dcX").status());
    }

    @Test
    void refreshSuccessReturnsToken() {
        reset(200, "{\"access_token\":\"at2\",\"refresh_token\":\"rt2\",\"expires_in\":600}");
        Optional<OpenCodeDeviceFlow.TokenResponse> t = new OpenCodeDeviceFlow(base).refreshToken("rtOld");
        assertTrue(t.isPresent());
        assertEquals("at2", t.get().accessToken());
        assertEquals("rt2", t.get().refreshToken());
        assertTrue(lastBody.contains("\"grant_type\":\"refresh_token\""));
        assertTrue(lastBody.contains("\"refresh_token\":\"rtOld\""));
    }

    @Test
    void refreshFailureReturnsEmpty() {
        reset(400, "{\"_tag\":\"DeviceAuthFailed\",\"message\":\"token revoked\"}");
        assertTrue(new OpenCodeDeviceFlow(base).refreshToken("rtBad").isEmpty(), "刷新失败应返回 empty 不抛异常");
    }
}
