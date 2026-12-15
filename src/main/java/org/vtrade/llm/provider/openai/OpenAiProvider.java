package org.vtrade.llm.provider.openai;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.ModelProvider;
import org.vtrade.llm.provider.OpenAiCompatibleProvider;

/**
 * OpenAI 官方 API 提供者
 * 文档: https://platform.openai.com/docs/api-reference/chat
 */
@Slf4j
@Component("openAiProvider")
@ConditionalOnProperty(name = "vllm.providers.openai.api-key", matchIfMissing = false)
public class OpenAiProvider extends OpenAiCompatibleProvider {

    public OpenAiProvider(LlmProperties properties) {
        this.properties = properties;
    }

    @Override
    protected String getApiKey() {
        return properties.getProviders().getOrDefault("openai",
                new LlmProperties.ProviderConfig()).getApiKey();
    }

    @Override
    protected String getBaseUrl() {
        LlmProperties.ProviderConfig config =
                properties.getProviders().getOrDefault("openai",
                        new LlmProperties.ProviderConfig());
        String baseUrl = config.getBaseUrl();
        // 确保去掉末尾的 /v1 (因为父类会拼接 /chat/completions)
        if (baseUrl.endsWith("/v1")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 3);
        }
        return baseUrl != null ? baseUrl : "https://api.openai.com/v1";
    }

    @Override
    protected String getDefaultModel() {
        LlmProperties.ProviderConfig config = properties.getProviders().getOrDefault("openai", new LlmProperties.ProviderConfig());
        return config.getDefaultModel() != null ? config.getDefaultModel() : "gpt-3.5-turbo";
    }

    @Override
    public String getProviderCode() {
        return ModelProvider.OPENAI.getCode();
    }
}
