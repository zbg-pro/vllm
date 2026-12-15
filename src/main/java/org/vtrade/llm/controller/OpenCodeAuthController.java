package org.vtrade.llm.controller;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.vtrade.llm.service.opencode.OpenCodeCredentials;
import org.vtrade.llm.service.opencode.OpenCodeDeviceFlow;
import org.vtrade.llm.service.opencode.OpenCodeOAuthService;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * OpenCode OAuth 授权管理端点（薄壳）
 *
 * <p>POST /api/v1/providers/opencode/authorize —— 发起设备码授权，
 * 返回浏览器验证地址与 user_code；重复授权/已授权返回 409 + 当前状态。</p>
 *
 * <p>GET  /api/v1/providers/opencode/authorize/status —— 授权状态查询，
 * 仅返回脱敏元数据（state/email/过期时间/当前鉴权模式），绝不携带任何 token。</p>
 *
 * <p>安全前提（设计文档已确认）：网关仅本机/内网使用，不暴露公网；
 * 端点与既有 controller 同级（IP 限流），无独立鉴权。</p>
 */
@RestController
@RequestMapping("/api/v1/providers/opencode")
public class OpenCodeAuthController {

    private final OpenCodeOAuthService oauthService;

    public OpenCodeAuthController(OpenCodeOAuthService oauthService) {
        this.oauthService = oauthService;
    }

    /** 发起设备码授权 */
    @PostMapping("/authorize")
    public ResponseEntity<Map<String, Object>> authorize() {
        try {
            OpenCodeDeviceFlow.DeviceCodeStart start = oauthService.startAuthorization();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("verification_url", start.verificationUrl());
            body.put("user_code", start.userCode());
            body.put("expires_at", start.expiresAtEpochMs());
            body.put("state", oauthService.status().name());
            return ResponseEntity.ok(body);
        } catch (IllegalStateException e) {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("error", e.getMessage());
            body.put("state", oauthService.status().name());
            return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
        }
    }

    /** 授权状态查询（脱敏：仅元数据，无 token 字段） */
    @GetMapping("/authorize/status")
    public Map<String, Object> status() {
        Map<String, Object> body = new LinkedHashMap<>();
        OpenCodeOAuthService.OAuthState state = oauthService.status();
        body.put("state", state.name());
        // 只取展示字段，凭据对象本身不进响应（record 序列化会带出 token 字段）
        OpenCodeCredentials creds = oauthService.currentCredentials();
        body.put("email", creds != null ? creds.email() : null);
        body.put("expires_at", creds != null ? creds.expiresAtEpochMs() : null);
        body.put("fallback", state == OpenCodeOAuthService.OAuthState.AUTHORIZED ? "oauth" : "static-key");
        return body;
    }
}
