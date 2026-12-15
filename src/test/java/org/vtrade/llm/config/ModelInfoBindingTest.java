package org.vtrade.llm.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 计费元数据绑定行为测试
 *
 * 1. 事实核查：yml 列表形式 models（- id: x）能否绑定到 Map<String, ModelInfo>
 * 2. 期望行为：ModelInfo 支持 billing / free-until 字段绑定
 */
class ModelInfoBindingTest {

    private LlmProperties bind(String... kv) {
        Map<String, Object> sourceMap = new java.util.HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            sourceMap.put(kv[i], kv[i + 1]);
        }
        return new Binder(new MapConfigurationPropertySource(sourceMap))
                .bind("vllm", Bindable.of(LlmProperties.class))
                .get();
    }

    @Test
    void fact_listStyleModelsBindingIntoMap() {
        LlmProperties bound = bind(
                "vllm.providers.qwen.models[0].id", "qwen-turbo",
                "vllm.providers.qwen.models[0].name", "Qwen Turbo",
                "vllm.providers.qwen.models[0].max-tokens", "131072");
        List<LlmProperties.ModelInfo> models = bound.getProviders().get("qwen").getModels();
        // 事实打印：列表形式绑定结果（id 应为 qwen-turbo）
        System.out.println("[BINDING-FACT] models list = " + models);
        assertNotNull(models);
        assertEquals(1, models.size());
        assertEquals("qwen-turbo", models.get(0).getId());
    }

    @Test
    void billingFieldsShouldBind() {
        LlmProperties bound = bind(
                "vllm.providers.qwen.models[0].id", "qwen-turbo",
                "vllm.providers.qwen.models[0].name", "Qwen Turbo",
                "vllm.providers.qwen.models[0].max-tokens", "131072",
                "vllm.providers.qwen.models[0].billing", "free",
                "vllm.providers.qwen.models[0].free-until", "2027-12-31");
        LlmProperties.ModelInfo info = bound.getProviders().get("qwen").getModels().get(0);
        assertEquals("free", info.getBilling());
        assertEquals(java.time.LocalDate.of(2027, 12, 31), info.getFreeUntil());
    }
}
