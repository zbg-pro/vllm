package org.vtrade.llm.service.opencode;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OpenCodeOAuthService 状态机测试（本地 HttpServer 回放）
 * 覆盖：授权完成落盘+状态迁移、临近过期单飞刷新、刷新失败转 NEEDS_REAUTH、重启恢复、
 * 刷新后新 refresh_token 立即落盘（Review Focus 1）
 */
class OpenCodeOAuthServiceTest {

    static HttpServer server;
    static String base;

    /** /auth/device/token 对 device_code 轮询的应答队列 */
    static final Deque<String> pollResponses = new java.util.concurrent.ConcurrentLinkedDeque<>();
    /** 刷新请求应答体 */
    static volatile String refreshResponse = "{}";
    /** 刷新请求计数（Review Focus 3：并发刷新单飞） */
    static final AtomicInteger refreshCount = new AtomicInteger();
    static volatile String lastRefreshBody = "";

    @TempDir
    Path tempDir;

    @BeforeAll
    static void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/auth/device/code", ex -> respond(ex,
                "{\"device_code\":\"dcT\",\"user_code\":\"UT-1\","
                        + "\"verification_uri\":\"/console/device\",\"interval\":1,\"expires_in\":600}"));
        server.createContext("/auth/device/token", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (body.contains("\"grant_type\":\"refresh_token\"")) {
                lastRefreshBody = body;
                refreshCount.incrementAndGet();
                respond(ex, refreshResponse);
            } else {
                respond(ex, pollResponses.isEmpty() ? "{\"error\":\"authorization_pending\"}" : pollResponses.poll());
            }
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterAll
    static void stop() {
        server.stop(0);
    }

    @BeforeEach
    void reset() {
        pollResponses.clear();
        refreshResponse = "{}";
        refreshCount.set(0);
        lastRefreshBody = "";
    }

    private Path credFile() {
        return tempDir.resolve("cred.json");
    }

    private static void respond(HttpExchange ex, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(200, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
    }

    /** 等待状态迁移到位（后台轮询线程异步完成） */
    private static void awaitState(OpenCodeOAuthService svc, OpenCodeOAuthService.OAuthState want) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            if (svc.status() == want) return;
            LockSupport.parkNanos(100_000_000);
        }
        assertEquals(want, svc.status(), "10 秒内未迁移到目标状态");
    }

    @Test
    void authorizationFlowCompletesAndPersists() throws Exception {
        pollResponses.addAll(List.of(
                "{\"error\":\"authorization_pending\"}",
                "{\"error\":\"authorization_pending\"}",
                "{\"access_token\":\"atA\",\"refresh_token\":\"rtA\",\"expires_in\":600}"));
        OpenCodeCredentialStore store = new OpenCodeCredentialStore(credFile());
        OpenCodeOAuthService svc = new OpenCodeOAuthService(store, new OpenCodeDeviceFlow(base));
        svc.init();
        assertEquals(OpenCodeOAuthService.OAuthState.NOT_AUTHORIZED, svc.status());

        OpenCodeDeviceFlow.DeviceCodeStart s = svc.startAuthorization();
        assertEquals("dcT", s.deviceCode());
        awaitState(svc, OpenCodeOAuthService.OAuthState.AUTHORIZED);
        assertTrue(credFile().toFile().exists(), "授权完成必须立即落盘");
        String saved = Files.readString(credFile());
        assertTrue(saved.contains("atA") && saved.contains("rtA"), "落盘内容应含新 token");
    }

    @Test
    void nearExpiryRefreshesOnceUnderConcurrency() throws Exception {
        // 预置 4 分钟后过期的凭据 → getAccessToken 应触发一次刷新
        long expires = System.currentTimeMillis() + 4 * 60_000L;
        new OpenCodeCredentialStore(credFile()).save(
                new OpenCodeCredentials("atOld", "rtOld", expires, "z@b.com", "wrk"));
        refreshResponse = "{\"access_token\":\"atNew\",\"refresh_token\":\"rtNew\",\"expires_in\":600}";

        OpenCodeOAuthService svc = new OpenCodeOAuthService(
                new OpenCodeCredentialStore(credFile()), new OpenCodeDeviceFlow(base));
        svc.init();

        ExecutorService pool = Executors.newFixedThreadPool(3);
        CountDownLatch ready = new CountDownLatch(3);
        // 先把 3 个任务全部提交，再逐一取结果（流式边提交边 get 会自锁在 latch 上）
        List<java.util.concurrent.Future<String>> futures = java.util.stream.IntStream.range(0, 3)
                .mapToObj(i -> pool.submit(() -> {
                    ready.countDown();
                    ready.await();
                    return svc.getAccessToken();
                }))
                .toList();
        List<String> tokens = futures.stream()
                .map(f -> {
                    try {
                        return f.get(10, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                })
                .toList();
        pool.shutdown();
        assertEquals(3, tokens.stream().filter("atNew"::equals).count(), "并发取 token 都应拿到刷新后的新值");
        assertEquals(1, refreshCount.get(), "并发刷新必须单飞：刷新端点只被调一次");
        assertTrue(Files.readString(credFile()).contains("rtNew"),
                "Review Focus 1：新 refresh_token 必须立即落盘");
        assertEquals(OpenCodeOAuthService.OAuthState.AUTHORIZED, svc.status());
    }

    @Test
    void refreshFailureMarksNeedsReauthAndReturnsNull() throws Exception {
        long expires = System.currentTimeMillis() + 60_000L;
        new OpenCodeCredentialStore(credFile()).save(
                new OpenCodeCredentials("atOld", "rtOld", expires, "z@b.com", "wrk"));
        refreshResponse = "{\"_tag\":\"DeviceAuthFailed\",\"message\":\"token revoked\"}";

        OpenCodeOAuthService svc = new OpenCodeOAuthService(
                new OpenCodeCredentialStore(credFile()), new OpenCodeDeviceFlow(base));
        svc.init();
        assertEquals(null, svc.getAccessToken(), "刷新失败应返回 null 交由上层回落静态 key");
        assertEquals(OpenCodeOAuthService.OAuthState.NEEDS_REAUTH, svc.status());
    }

    @Test
    void refreshTransportFailureKeepsAuthorizedAndReturnsOldToken() throws Exception {
        // S2 回归：网络抖动/超时 ≠ refresh_token 失效，不得转 NEEDS_REAUTH
        long expires = System.currentTimeMillis() + 60_000L;
        new OpenCodeCredentialStore(credFile()).save(
                new OpenCodeCredentials("atOld", "rtOld", expires, "z@b.com", "wrk"));
        // flow 指向必然连接失败的端口 → 传输异常
        OpenCodeOAuthService svc = new OpenCodeOAuthService(
                new OpenCodeCredentialStore(credFile()), new OpenCodeDeviceFlow("http://127.0.0.1:1"));
        svc.init();
        assertEquals("atOld", svc.getAccessToken(), "传输失败应返回旧 token 交上游重试，而非 null");
        assertEquals(OpenCodeOAuthService.OAuthState.AUTHORIZED, svc.status(), "传输失败不得转 NEEDS_REAUTH");
    }

    @Test
    void credentialSaveFailureDegradesToMemorySession() throws Exception {
        // S3 回归：落盘失败只降级为内存会话，不得炸启动、炸对话链路
        long expires = System.currentTimeMillis() + 60_000L;
        new OpenCodeCredentialStore(credFile()).save(
                new OpenCodeCredentials("atOld", "rtOld", expires, "z@b.com", "wrk"));
        OpenCodeCredentialStore brokenStore = new OpenCodeCredentialStore(credFile()) {
            @Override
            public void save(OpenCodeCredentials c) {
                throw new java.io.UncheckedIOException(new IOException("disk full"));
            }
        };
        // init 阶段过期续期：刷新成功但落盘失败 → 不抛、转 AUTHORIZED
        OpenCodeDeviceFlow successFlow = new OpenCodeDeviceFlow("http://127.0.0.1:1") {
            @Override
            public java.util.Optional<TokenResponse> refreshToken(String refreshToken) {
                return java.util.Optional.of(new TokenResponse("atNew", "rtNew", 600));
            }
        };
        OpenCodeOAuthService svc = new OpenCodeOAuthService(brokenStore, successFlow);
        svc.init();
        assertEquals("atNew", svc.getAccessToken(), "落盘失败应继续用内存新 token");
        assertEquals(OpenCodeOAuthService.OAuthState.AUTHORIZED, svc.status());
    }

    @Test
    void freshInstanceRestoresAuthorizedFromDisk() throws Exception {
        long expires = System.currentTimeMillis() + 30 * 60_000L;
        new OpenCodeCredentialStore(credFile()).save(
                new OpenCodeCredentials("atKeep", "rtKeep", expires, "z@b.com", "wrk"));
        OpenCodeOAuthService svc = new OpenCodeOAuthService(
                new OpenCodeCredentialStore(credFile()), new OpenCodeDeviceFlow(base));
        svc.init();
        assertEquals(OpenCodeOAuthService.OAuthState.AUTHORIZED, svc.status(), "未过期凭据重启后直接 AUTHORIZED");
        assertEquals("atKeep", svc.getAccessToken(), "未过期不触发任何网络请求");
        assertEquals(0, refreshCount.get());
    }
}
