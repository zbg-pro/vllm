package org.vtrade.llm;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * VLLM 统一大语言模型网关启动类
 * <p>
 * 支持对接 OpenAI / DeepSeek / 通义千问等大模型
 */
@Slf4j
@SpringBootApplication
public class LlmApplication {

    public static void main(String[] args) {
        SpringApplication.run(LlmApplication.class, args);
        log.info("========================================");
        log.info("VLLM Gateway Started Successfully!");
        log.info("========================================");
    }
}
