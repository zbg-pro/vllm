package org.vtrade.llm.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.vtrade.llm.config.LlmProperties;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * QueryRewriteTool 单元测试
 *
 * 测试三大核心逻辑（不依赖网络/LLM）：
 * 1. parseRewrittenQueries：解析 LLM 返回的改写关键词
 * 2. 参数校验：空 question 返回错误 JSON
 * 3. 降级逻辑：LLM 配置缺失时返回原始问题
 *
 * | 问题类型 | Agent 行为 | 正确性 |
 * | --- | --- | --- |
 * | "明朝第三个皇帝是谁" | 不调工具，直接用自己的知识回答 | ✅ 模型知道答案，无需查库 |
 * | "一条鞭法折算比率谁掌握" | 直接调 searchKnowledge，不需要改写 | ✅ 关键词已明确 |
 * | "从侄子手里抢皇位的皇帝" | 先 query_rewrite → 再 searchKnowledge | ✅ 识别出需要推理改写 |
 *
 *
 */
@DisplayName("QueryRewriteTool 查询改写工具测试")
class QueryRewriteToolTest {

    private QueryRewriteTool tool;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        tool = new QueryRewriteTool();
    }

    // ==================== 基础元数据 ====================

    @Test
    @DisplayName("工具名为 query_rewrite")
    void testName() {
        assertEquals("query_rewrite", tool.getName());
    }

    @Test
    @DisplayName("工具定义包含 question 必填参数")
    void testDefinition() {
        assertNotNull(tool.getDefinition());
        assertNotNull(tool.getDefinition().getFunction());
        assertEquals("query_rewrite", tool.getDefinition().getFunction().getName());

        @SuppressWarnings("unchecked")
        Map<String, Object> params = tool.getDefinition().getFunction().getParameters();
        @SuppressWarnings("unchecked")
        Map<String, Object> properties = (Map<String, Object>) params.get("properties");
        assertNotNull(properties.get("question"));

        @SuppressWarnings("unchecked")
        List<String> required = (List<String>) params.get("required");
        assertTrue(required.contains("question"));
    }

    // ==================== 参数校验 ====================

    @Test
    @DisplayName("question 为 null 时返回 error JSON")
    void testNullQuestion() throws Exception {
        String result = tool.execute(new HashMap<>());
        Map<String, Object> parsed = mapper.readValue(result, Map.class);
        assertNotNull(parsed.get("error"));
    }

    @Test
    @DisplayName("question 为空字符串时返回 error JSON")
    void testEmptyQuestion() throws Exception {
        Map<String, Object> args = new HashMap<>();
        args.put("question", "");
        String result = tool.execute(args);
        Map<String, Object> parsed = mapper.readValue(result, Map.class);
        assertNotNull(parsed.get("error"));
    }

    // ==================== 降级逻辑 ====================

    @Test
    @DisplayName("Ollama 未配置时降级返回原始问题")
    void testFallbackWhenNoOllama() throws Exception {
        // LlmProperties 默认 providers 为空，不注入 ollama 配置
        Map<String, Object> args = new HashMap<>();
        args.put("question", "明朝第三个皇帝是谁");
        String result = tool.execute(args);

        Map<String, Object> parsed = mapper.readValue(result, Map.class);
        assertEquals("明朝第三个皇帝是谁", parsed.get("originalQuestion"));

        @SuppressWarnings("unchecked")
        List<String> rewritten = (List<String>) parsed.get("rewrittenQueries");
        assertNotNull(rewritten);
        assertFalse(rewritten.isEmpty());
        assertEquals("明朝第三个皇帝是谁", rewritten.get(0));
    }

    // ==================== parseRewrittenQueries 逻辑 ====================
    // 通过反射测试私有方法，验证解析各种 LLM 返回格式

    @Test
    @DisplayName("解析多行关键词 - 去掉编号前缀")
    void testParseMultiLineWithNumbers() throws Exception {
        // 模拟 LLM 返回带编号的改写结果
        String llmOutput = "1. 朱棣 永乐帝 靖难之役\n2. 明朝皇帝继位顺序\n3. 朱棣 朱元璋 皇位传承";
        List<String> result = invokeParse(llmOutput);

        assertEquals(3, result.size());
        assertEquals("朱棣 永乐帝 靖难之役", result.get(0));
        assertEquals("明朝皇帝继位顺序", result.get(1));
        assertEquals("朱棣 朱元璋 皇位传承", result.get(2));
    }

    @Test
    @DisplayName("解析 bullet 符号前缀")
    void testParseBulletPrefix() throws Exception {
        String llmOutput = "- 朱棣 永乐帝\n* 靖难之役\n• 明朝皇帝顺序";
        List<String> result = invokeParse(llmOutput);

        assertEquals(3, result.size());
        assertEquals("朱棣 永乐帝", result.get(0));
        assertEquals("靖难之役", result.get(1));
        assertEquals("明朝皇帝顺序", result.get(2));
    }

    @Test
    @DisplayName("解析纯文本行 - 无前缀")
    void testParsePlainLines() throws Exception {
        String llmOutput = "朱棣 永乐帝 靖难之役\n明朝皇帝继位顺序\n朱棣 朱元璋 皇位传承";
        List<String> result = invokeParse(llmOutput);

        assertEquals(3, result.size());
        assertEquals("朱棣 永乐帝 靖难之役", result.get(0));
    }

    @Test
    @DisplayName("空内容返回空列表")
    void testParseEmpty() throws Exception {
        assertEquals(Collections.emptyList(), invokeParse(""));
        assertEquals(Collections.emptyList(), invokeParse(null));
        assertEquals(Collections.emptyList(), invokeParse("   \n  \n  "));
    }

    @Test
    @DisplayName("单行内容作为唯一结果返回")
    void testParseSingleLine() throws Exception {
        String llmOutput = "朱棣 永乐帝 靖难之役";
        List<String> result = invokeParse(llmOutput);
        assertEquals(1, result.size());
        assertEquals("朱棣 永乐帝 靖难之役", result.get(0));
    }

    @Test
    @DisplayName("过滤超长行（>100字符）避免噪声")
    void testParseFiltersLongLines() throws Exception {
        String longLine = "a".repeat(150);
        String llmOutput = "朱棣 永乐帝\n" + longLine + "\n靖难之役";
        List<String> result = invokeParse(llmOutput);

        assertEquals(2, result.size());
        assertEquals("朱棣 永乐帝", result.get(0));
        assertEquals("靖难之役", result.get(1));
    }

    // ==================== 辅助方法 ====================

    private List<String> invokeParse(String content) {
        return tool.parseRewrittenQueries(content);
    }
}
