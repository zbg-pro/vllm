package org.vtrade.llm.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 模型提供商枚举
 */
@Getter
@RequiredArgsConstructor
public enum ModelProvider {
    OPENAI("openai", "OpenAI / DeepSeek (OpenAI 兼容协议)"),
    DEEPSEEK("deepseek", "DeepSeek (兼容 OpenAI 协议)"),
    QWEN("qwen", "阿里云通义千问"),
    OLLAMA("ollama", "ollama-local"),
    OPENCODE("opencode", "OpenCode Zen (兼容 OpenAI 协议)");

    private final String code;
    private final String description;

    public static ModelProvider fromCode(String code) {
        for (ModelProvider p : values()) {
            if (p.code.equalsIgnoreCase(code)) return p;
        }
        throw new IllegalArgumentException("Unknown provider: " + code);
    }
}
