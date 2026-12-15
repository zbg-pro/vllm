package org.vtrade.llm.service.opencode;

/**
 * OpenCode OAuth 凭据（不可变）
 *
 * @param accessToken     访问令牌（短期，过期前需刷新）
 * @param refreshToken    刷新令牌（长期，服务端轮换：刷新成功后旧值立即作废）
 * @param expiresAtEpochMs access_token 过期时间戳（毫秒）
 * @param email           授权账号邮箱（仅状态展示用，不参与鉴权）
 * @param workspace       opencode workspace 标识（仅状态展示用）
 */
public record OpenCodeCredentials(String accessToken,
                                  String refreshToken,
                                  long expiresAtEpochMs,
                                  String email,
                                  String workspace) {
}
