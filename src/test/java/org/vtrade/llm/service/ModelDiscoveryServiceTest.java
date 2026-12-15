package org.vtrade.llm.service;

import org.junit.jupiter.api.Test;
import org.vtrade.llm.config.LlmProperties;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * buildModelInfos 排序与对齐逻辑单测
 *
 * entries 元素结构：{id, billing?(动态 API 自带，可空), freeUntil?(仅 yml 提供，此入口不传)}
 */
class ModelDiscoveryServiceTest {

    private final ModelDiscoveryService service = new ModelDiscoveryService();

    private LlmProperties.ModelInfo mi(String id, String billing, String freeUntil) {
        LlmProperties.ModelInfo m = new LlmProperties.ModelInfo();
        m.setId(id);
        m.setBilling(billing);
        m.setFreeUntil(freeUntil != null ? LocalDate.parse(freeUntil) : null);
        return m;
    }

    private LlmProperties.ProviderConfig config(LlmProperties.ModelInfo... models) {
        LlmProperties.ProviderConfig c = new LlmProperties.ProviderConfig();
        c.setModels(new ArrayList<>(Arrays.asList(models)));
        return c;
    }

    /** 动态条目：{id, billing 可空} */
    private Map<String, Object> entry(String id, String billing) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        if (billing != null) m.put("billing", billing);
        return m;
    }

    /** 动态条目（带对外名称）：{id, billing 可空, name 可空} */
    private Map<String, Object> entryNamed(String id, String billing, String name) {
        Map<String, Object> m = entry(id, billing);
        if (name != null) m.put("name", name);
        return m;
    }

    /** yml 模型信息（带 name 配置） */
    private LlmProperties.ModelInfo miNamed(String id, String name) {
        LlmProperties.ModelInfo m = mi(id, null, null);
        m.setName(name);
        return m;
    }

    @Test
    void freeFirst_thenPaid_keepOriginalOrder() {
        List<Map<String, Object>> out = service.buildModelInfos(
                Arrays.asList(entry("m1", null), entry("m2", null), entry("m3", null)),
                config(mi("m2", "free", "2027-12-31"), mi("m1", null, null)));
        assertEquals("m2", out.get(0).get("id"));       // yml 标注的免费排最前
        assertEquals("free", out.get(0).get("billing"));
        assertEquals("m1", out.get(1).get("id"));       // 段内保持原顺序
        assertEquals("m3", out.get(2).get("id"));       // 未对齐默认 paid
        assertEquals("paid", out.get(2).get("billing"));
        assertNull(out.get(2).get("freeUntil"));
    }

    @Test
    void apiCostFree_beatsYmlSilence() {
        // API cost 自带 free（opencode 场景），yml 未标注 → 免费生效
        List<Map<String, Object>> out = service.buildModelInfos(
                Arrays.asList(entry("a1", "free"), entry("a2", null)),
                config());
        assertEquals("a1", out.get(0).get("id"));
        assertEquals("free", out.get(0).get("billing"));
        assertEquals("a2", out.get(1).get("id"));
        assertEquals("paid", out.get(1).get("billing"));
    }

    @Test
    void apiCostPaid_overridesYmlFree() {
        // API 明确给出 paid 时以 API 为准（官方实时定价优先于人工标注）
        List<Map<String, Object>> out = service.buildModelInfos(
                Arrays.asList(entry("b1", "paid")),
                config(mi("b1", "free", "2027-12-31")));
        assertEquals("paid", out.get(0).get("billing"));
    }

    @Test
    void apiName_overridesYmlName() {
        // API 自带对外名称（如 opencode 的 "DeepSeek V4.1 Flash 1017"）优先于 yml 人工命名
        List<Map<String, Object>> out = service.buildModelInfos(
                Arrays.asList(entryNamed("d1", null, "DeepSeek V4.1 Flash 1017")),
                config(mi("d1", null, null)));
        assertEquals("DeepSeek V4.1 Flash 1017", out.get(0).get("name"));
    }

    @Test
    void ymlName_usedWhenApiMissing() {
        // API 不带 name 时回落 yml 配置（ModelInfo.name 字段既有能力，此前未透出）
        List<Map<String, Object>> out = service.buildModelInfos(
                Arrays.asList(entry("s1", null)),
                config(miNamed("s1", "Static Friendly Name")));
        assertEquals("Static Friendly Name", out.get(0).get("name"));
    }

    @Test
    void noNameAnywhere_outputKeepsNullName() {
        // 双方都无 name：输出仍保留 name 键（值为 null），前端统一按 label 逻辑回落 id
        List<Map<String, Object>> out = service.buildModelInfos(
                Arrays.asList(entry("n1", null)),
                config(mi("n1", null, null)));
        assertNull(out.get(0).get("name"));
    }

    @Test
    void expiredFreeUntil_treatedAsPaid() {
        List<Map<String, Object>> out = service.buildModelInfos(
                Arrays.asList(entry("m1", null)),
                config(mi("m1", "free", "2000-01-01")));
        assertEquals("paid", out.get(0).get("billing")); // 过期限免视同收费
        assertEquals("2000-01-01", out.get(0).get("freeUntil"));
    }

    @Test
    void legacyConfigWithoutBilling_allPaid_orderUnchanged() {
        List<Map<String, Object>> out = service.buildModelInfos(
                Arrays.asList(entry("a", null), entry("b", null), entry("c", null)),
                config(mi("a", null, null), mi("b", null, null)));
        assertEquals("a", out.get(0).get("id"));         // 旧配置零标注：全 paid、顺序不变
        assertEquals("b", out.get(1).get("id"));
        assertEquals("c", out.get(2).get("id"));
    }

    @Test
    void noExpiry_freeStaysFree() {
        List<Map<String, Object>> out = service.buildModelInfos(
                Arrays.asList(entry("m1", null)),
                config(mi("m1", "free", null)));
        assertEquals("free", out.get(0).get("billing")); // 无截止 = 长期免费
        assertNull(out.get(0).get("freeUntil"));
    }
}
