package org.vtrade.llm.provider.opencode;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.ChatRequest;
import org.vtrade.llm.model.ModelProvider;
import org.vtrade.llm.provider.OpenAiCompatibleProvider;
import org.vtrade.llm.service.opencode.OpenCodeOAuthService;

import java.util.Map;

/**
 * OpenCode 提供者（双模式鉴权）
 * 通过 OpenAI 兼容协议调用 OpenCode 托管的编码模型
 *
 * 鉴权优先级：OAuth（zen 会员额度池，设备码授权，自动续期）&gt; yml 静态 key（Go 订阅兜底）
 * - 两种模式同走 base-url（现默认 https://opencode.ai/inference/openai/v1，zen 主产品通道）
 * - 协议层完全一致（OpenAI 兼容），仅 Bearer 凭据来源不同
 *
 * 特点:
 * - 支持 DeepSeek V4、Kimi K2.7、GLM-5、MiniMax M3、Qwen 3.7 等编码模型
 */
@Slf4j
@Component("openCodeProvider")
@ConditionalOnProperty(name = "vllm.providers.opencode.api-key", matchIfMissing = false)
public class OpenCodeProvider extends OpenAiCompatibleProvider {

    /** OAuth 状态机（可能为 null：单参构造的纯静态模式/无 bean 场景） */
    private final OpenCodeOAuthService oauthService;

    /** Spring 主构造：OAuth 优先 + 静态 key 兜底 */
    @Autowired
    public OpenCodeProvider(LlmProperties properties, OpenCodeOAuthService oauthService) {
        this.properties = properties;
        this.oauthService = oauthService;
    }

    /** 兼容既有调用方（含既有测试）：纯静态模式，不接 OAuth */
    public OpenCodeProvider(LlmProperties properties) {
        this(properties, null);
    }

    @Override
    protected String getApiKey() {
        // OAuth 优先：授权可用时出站带 OAuth access_token（走 zen 会员额度池）
        if (oauthService != null) {
            try {
                String token = oauthService.getAccessToken();
                if (token != null && !token.isBlank()) {
                    return token;
                }
                log.debug("[OpenCode] OAuth 不可用（state={}），回落 yml 静态 key", oauthService.status());
            } catch (Exception e) {
                // OAuth 层任何异常（如落盘 IO 故障）都不阻断对话：按设计回落静态 key
                log.warn("[OpenCode] OAuth 层异常，回落 yml 静态 key: {}", e.getMessage());
            }
        }
        return properties.getProviders().getOrDefault("opencode",
                new LlmProperties.ProviderConfig()).getApiKey();
    }

    @Override
    protected String getBaseUrl() {
        LlmProperties.ProviderConfig config =
                properties.getProviders().getOrDefault("opencode",
                        new LlmProperties.ProviderConfig());
        return config.getBaseUrl() != null ? config.getBaseUrl()
                : "https://opencode.ai/zen/go/v1";
    }

    @Override
    protected String getDefaultModel() {
        LlmProperties.ProviderConfig config = properties.getProviders().getOrDefault("opencode", new LlmProperties.ProviderConfig());
        return config.getDefaultModel() != null ? config.getDefaultModel() : "deepseek-v4-pro";
    }

    @Override
    public String getProviderCode() {
        return ModelProvider.OPENCODE.getCode();
    }

    /** 无会话调用时的稳定兜底会话 ID（同一实例共享，满足官方 stable 语义） */
    private String anonymousSessionId;

    @Override
    protected Map<String, String> providerHeaders(ChatRequest request) {
        // opencode /go 端点要求 chat 请求携带 x-opencode-session（每会话稳定 ID，
        // 用于路由优化与 prompt 缓存；官方文档 https://opencode.ai/docs/console/go）
        String sessionId = request.getSessionId() != null
                ? request.getSessionId()
                : anonymousSessionId();
        return Map.of("x-opencode-session", sessionId);
    }

    private synchronized String anonymousSessionId() {
        if (anonymousSessionId == null) {
            anonymousSessionId = "gw-anon-" + java.util.UUID.randomUUID();
        }
        return anonymousSessionId;
    }
}
