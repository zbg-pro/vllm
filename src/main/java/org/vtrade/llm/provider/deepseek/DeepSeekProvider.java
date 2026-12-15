package org.vtrade.llm.provider.deepseek;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.ModelProvider;
import org.vtrade.llm.provider.OpenAiCompatibleProvider;

/**
 * DeepSeek 提供者
 * 完全兼容 OpenAI API 协议, 直接复用 OpenAI 兼容基类
 * 文档: https://platform.deepseek.com/api-docs/
 *
 * 特点:
 * - API 格式与 100% 兼容 OpenAI
 * - 支持长上下文 (64K-128K)
 * - 价格远低于 GPT 系列
 */
@Slf4j
@Component("deepseekProvider")
@ConditionalOnProperty(name = "vllm.providers.deepseek.api-key", matchIfMissing = false)
public class DeepSeekProvider extends OpenAiCompatibleProvider {

    public DeepSeekProvider(LlmProperties properties) {
        this.properties = properties;
    }

    @Override
    protected String getApiKey() {
        return properties.getProviders().getOrDefault("deepseek",
                new LlmProperties.ProviderConfig()).getApiKey();
    }

    @Override
    protected String getBaseUrl() {
        LlmProperties.ProviderConfig config =
                properties.getProviders().getOrDefault("deepseek",
                        new LlmProperties.ProviderConfig());
        return config.getBaseUrl() != null ? config.getBaseUrl() : "https://api.deepseek.com";
    }

    @Override
    protected String getDefaultModel() {
        LlmProperties.ProviderConfig config = properties.getProviders().getOrDefault("deepseek", new LlmProperties.ProviderConfig());
        return config.getDefaultModel() != null ? config.getDefaultModel() : "deepseek-chat";
    }

    @Override
    public String getProviderCode() {
        return ModelProvider.DEEPSEEK.getCode();
    }
}
