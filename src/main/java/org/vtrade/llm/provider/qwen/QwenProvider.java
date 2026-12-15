package org.vtrade.llm.provider.qwen;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.ModelProvider;
import org.vtrade.llm.provider.OpenAiCompatibleProvider;

/**
 * 阿里云通义千问 提供者
 * 通过 DashScope 的 OpenAI 兼容模式调用
 * 文档: https://help.aliyun.com/zh/model-studio/getting-started/first-api-call-to-qwen
 *
 * 通义千问提供两种调用方式:
 * 1. 原生 DashScope API (非兼容模式)
 * 2. OpenAI 兼容模式 (本实现使用此方式)
 */
@Slf4j
@Component("qwenProvider")
@ConditionalOnProperty(name = "vllm.providers.qwen.api-key", matchIfMissing = false)
public class QwenProvider extends OpenAiCompatibleProvider {

    public QwenProvider(LlmProperties properties) {
        this.properties = properties;
    }

    @Override
    protected String getApiKey() {
        return properties.getProviders().getOrDefault("qwen",
                new LlmProperties.ProviderConfig()).getApiKey();
    }

    @Override
    protected String getBaseUrl() {
        LlmProperties.ProviderConfig config =
                properties.getProviders().getOrDefault("qwen",
                        new LlmProperties.ProviderConfig());
        return config.getBaseUrl() != null ? config.getBaseUrl()
                : "https://dashscope.aliyuncs.com/compatible-mode/v1";
    }

    @Override
    protected String getDefaultModel() {
        LlmProperties.ProviderConfig config = properties.getProviders().getOrDefault("qwen", new LlmProperties.ProviderConfig());
        return config.getDefaultModel() != null ? config.getDefaultModel() : "qwen-plus";
    }

    @Override
    public String getProviderCode() {
        return ModelProvider.QWEN.getCode();
    }
}
