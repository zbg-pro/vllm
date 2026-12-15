package org.vtrade.llm.service.opencode;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * OpenCode OAuth 状态机：授权会话管理 + access_token 自动续期
 *
 * <p>状态迁移：NOT_AUTHORIZED → (startAuthorization) AUTHORIZING → (轮询成功) AUTHORIZED
 * → (临近过期自动刷新) AUTHORIZED / (刷新失败) NEEDS_REAUTH → (再次 startAuthorization) AUTHORIZING…</p>
 *
 * <p>线程模型：所有状态迁移与刷新均在本类监视器锁内串行（并发刷新天然单飞）；
 * 设备码轮询为单个后台守护线程，按服务端 interval 节奏轮询至授权码过期为止。</p>
 */
@Slf4j
@Service
public class OpenCodeOAuthService {

    public enum OAuthState { NOT_AUTHORIZED, AUTHORIZING, AUTHORIZED, NEEDS_REAUTH }

    /** 过期前提前刷新窗口：剩余寿命小于 5 分钟即触发静默续期 */
    private static final long REFRESH_AHEAD_MS = 5 * 60_000L;
    /** 轮询间隔下限（秒），防服务端异常值导致忙轮询 */
    private static final int MIN_POLL_INTERVAL_SEC = 1;

    private final OpenCodeCredentialStore store;
    private final OpenCodeDeviceFlow flow;

    private OAuthState state = OAuthState.NOT_AUTHORIZED;
    private OpenCodeCredentials creds;
    /** 当前授权会话的 device_code（用于过期重发授权时让旧轮询线程作废结果） */
    private volatile String activeDeviceCode;
    /** 当前授权会话截止时间 */
    private volatile long authorizingUntil;

    public OpenCodeOAuthService(OpenCodeCredentialStore store, OpenCodeDeviceFlow flow) {
        this.store = store;
        this.flow = flow;
    }

    /** 启动恢复：落盘凭据未过期直接 AUTHORIZED；已过期尝试静默续期一次 */
    @PostConstruct
    public void init() {
        Optional<OpenCodeCredentials> loaded = store.load();
        if (loaded.isEmpty()) {
            log.info("[OpenCodeOAuth] 无落盘凭据，初始状态 NOT_AUTHORIZED（上游走静态 key 兜底）");
            return;
        }
        this.creds = loaded.get();
        // 内存凭据先按可用处理：已过期则尝试续期，传输异常保持 AUTHORIZED 供下次调用重试
        this.state = OAuthState.AUTHORIZED;
        if (creds.expiresAtEpochMs() > System.currentTimeMillis()) {
            log.info("[OpenCodeOAuth] 恢复落盘凭据 AUTHORIZED（账号={}）", creds.email());
            return;
        }
        doRefresh();
    }

    /**
     * 发起设备码授权：仅未授权/需重授权/上次授权会话已超时可发起；
     * 已在授权中或已授权时抛 {@link IllegalStateException}（控制器转 409）。
     * 返回后后台线程自动轮询，用户浏览器授权完成即落盘并转 AUTHORIZED。
     */
    public synchronized OpenCodeDeviceFlow.DeviceCodeStart startAuthorization() {
        if (state == OAuthState.AUTHORIZING && System.currentTimeMillis() < authorizingUntil) {
            throw new IllegalStateException("已有授权进行中，请先完成或等待超时");
        }
        if (state == OAuthState.AUTHORIZED) {
            throw new IllegalStateException("已授权，无需重复授权");
        }
        OpenCodeDeviceFlow.DeviceCodeStart start = flow.startAuthorization();
        this.activeDeviceCode = start.deviceCode();
        this.authorizingUntil = start.expiresAtEpochMs();
        this.state = OAuthState.AUTHORIZING;
        Thread poller = new Thread(() -> pollUntilDone(start), "opencode-oauth-poll");
        poller.setDaemon(true);
        poller.start();
        log.info("[OpenCodeOAuth] 设备码授权已发起（user_code={}），等待用户浏览器授权", start.userCode());
        return start;
    }

    /** 后台轮询：按 interval 节奏问询，至授权码过期或拿到结果为止；会话被新授权替换时旧线程立即退出 */
    private void pollUntilDone(OpenCodeDeviceFlow.DeviceCodeStart session) {
        int interval = Math.max(session.intervalSeconds(), MIN_POLL_INTERVAL_SEC);
        while (session.deviceCode().equals(activeDeviceCode)
                && System.currentTimeMillis() < session.expiresAtEpochMs()) {
            sleepSeconds(interval);
            try {
                OpenCodeDeviceFlow.PollResult r = flow.pollOnce(session.deviceCode());
                switch (r.status()) {
                    case PENDING -> { /* 继续轮询 */ }
                    case SLOW_DOWN -> interval = Math.min(interval * 2, 60);
                    case SUCCESS -> {
                        applyNewCredentials(session, r.token());
                        return;
                    }
                    case EXPIRED -> {
                        markReauth(session, "授权码已过期，用户未在时限内完成授权");
                        return;
                    }
                    case FAILED -> {
                        markReauth(session, "授权失败: " + r.errorMessage());
                        return;
                    }
                }
            } catch (Exception e) {
                // 网络抖动不放弃会话，下一 interval 重试
                log.warn("[OpenCodeOAuth] 轮询异常（将于 {}s 后重试）: {}", interval, e.getMessage());
            }
        }
        markReauth(session, "授权超时：用户未完成浏览器授权");
    }

    /** 应用新凭据：先落盘再更新内存（顺序保证崩溃后磁盘总有较新凭据）；仅当会话仍是当前会话时生效 */
    private synchronized void applyNewCredentials(OpenCodeDeviceFlow.DeviceCodeStart session,
                                                  OpenCodeDeviceFlow.TokenResponse t) {
        if (!session.deviceCode().equals(activeDeviceCode)) {
            log.info("[OpenCodeOAuth] 过期会话 {} 的结果作废", session.deviceCode());
            return;
        }
        OpenCodeCredentials fresh = new OpenCodeCredentials(
                t.accessToken(), t.refreshToken(),
                System.currentTimeMillis() + t.expiresInSec() * 1000L,
                creds != null ? creds.email() : "", creds != null ? creds.workspace() : "");
        saveQuietly(fresh);
        this.creds = fresh;
        this.state = OAuthState.AUTHORIZED;
        log.info("[OpenCodeOAuth] 设备码授权完成，凭据已落盘并转 AUTHORIZED");
    }

    /** 标记需重授权：仅当仍是本会话在授权中才生效（防止旧会话线程污染新会话状态） */
    private synchronized void markReauth(OpenCodeDeviceFlow.DeviceCodeStart session, String reason) {
        if (session.deviceCode().equals(activeDeviceCode) && state == OAuthState.AUTHORIZING) {
            this.state = OAuthState.NEEDS_REAUTH;
            log.warn("[OpenCodeOAuth] {}", reason);
        }
    }

    /**
     * 取可用 access_token：临近过期先静默刷新；不可用时返回 null（上层回落 yml 静态 key）。
     * synchronized 保证并发请求下的刷新单飞。
     */
    public synchronized String getAccessToken() {
        if (state != OAuthState.AUTHORIZED || creds == null) {
            return null;
        }
        if (creds.expiresAtEpochMs() - System.currentTimeMillis() > REFRESH_AHEAD_MS) {
            return creds.accessToken();
        }
        doRefresh();
        return state == OAuthState.AUTHORIZED && creds != null ? creds.accessToken() : null;
    }

    /** 静默刷新：成功先落盘（失败降级内存会话）再换内存引用；传输异常保持现状下次重试；服务端拒绝转 NEEDS_REAUTH */
    private void doRefresh() {
        if (creds == null || creds.refreshToken() == null) {
            return;
        }
        Optional<OpenCodeDeviceFlow.TokenResponse> t;
        try {
            t = flow.refreshToken(creds.refreshToken());
        } catch (Exception e) {
            // 传输异常（网络抖动/超时）≠ 凭据失效：保持 AUTHORIZED，下次调用自然重试
            log.warn("[OpenCodeOAuth] 刷新传输异常（保持现状，下次调用重试）: {}", e.getMessage());
            return;
        }
        if (t.isEmpty()) {
            this.state = OAuthState.NEEDS_REAUTH;
            log.warn("[OpenCodeOAuth] 刷新令牌被服务端拒绝，转 NEEDS_REAUTH（上游回落静态 key，需重新授权后恢复 OAuth 模式）");
            return;
        }
        OpenCodeCredentials fresh = new OpenCodeCredentials(
                t.get().accessToken(), t.get().refreshToken(),
                System.currentTimeMillis() + t.get().expiresInSec() * 1000L,
                creds.email(), creds.workspace());
        saveQuietly(fresh);
        this.creds = fresh;
        this.state = OAuthState.AUTHORIZED;
        log.info("[OpenCodeOAuth] access_token 已静默续期");
    }

    /** 落盘尽力而为：磁盘故障等只降级为内存会话（重启后需重新授权），绝不炸启动/对话链路 */
    private void saveQuietly(OpenCodeCredentials c) {
        try {
            store.save(c);
        } catch (Exception e) {
            log.warn("[OpenCodeOAuth] 凭据落盘失败，降级为内存会话（重启后需重新授权）: {}", e.getMessage());
        }
    }

    public synchronized OAuthState status() {
        return state;
    }

    /** 当前凭据只读视图（供状态接口展示 email/过期时间；绝不外泄 token 字段由调用方负责脱敏） */
    public synchronized OpenCodeCredentials currentCredentials() {
        return creds;
    }

    private static void sleepSeconds(int sec) {
        try {
            Thread.sleep(sec * 1000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
