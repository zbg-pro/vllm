package org.vtrade.llm.provider.ollama;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.ModelProvider;
import org.vtrade.llm.provider.OpenAiCompatibleProvider;


@Slf4j
@Component("ollamaProvider")
@ConditionalOnProperty(name = "vllm.providers.ollama.api-key", matchIfMissing = false)
public class OllamaProvider extends OpenAiCompatibleProvider {

    public OllamaProvider(LlmProperties properties) {
        this.properties = properties;
    }

    @Override
    protected String getApiKey() {
        return properties.getProviders().getOrDefault("ollama",
                new LlmProperties.ProviderConfig()).getApiKey();
    }

    @Override
    protected String getBaseUrl() {
        LlmProperties.ProviderConfig config =
                properties.getProviders().getOrDefault("ollama",
                        new LlmProperties.ProviderConfig());
        return config.getBaseUrl() != null ? config.getBaseUrl()
                : "http://127.0.0.1:11434/v1";
    }

    @Override
    protected String getDefaultModel() {
        LlmProperties.ProviderConfig config = properties.getProviders().getOrDefault("ollama", new LlmProperties.ProviderConfig());
        return config.getDefaultModel() != null ? config.getDefaultModel() : "cieloforge/qwen2.5-coder-7b-instruct-spec";
    }

    @Override
    public String getProviderCode() {
        return ModelProvider.OLLAMA.getCode();
    }
}
