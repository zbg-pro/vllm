package org.vtrade.llm.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * AskHumanTool 单元测试
 */
@DisplayName("AskHumanTool 人类询问工具测试")
class AskHumanToolTest {

    private AskHumanTool tool;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        tool = new AskHumanTool();
    }

    @Test
    @DisplayName("工具名为 askHuman")
    void testName() {
        assertEquals("askHuman", tool.getName());
    }

    @Test
    @DisplayName("工具定义包含 question 必填参数")
    void testDefinition() {
        assertNotNull(tool.getDefinition());
        assertNotNull(tool.getDefinition().getFunction());
        assertEquals("askHuman", tool.getDefinition().getFunction().getName());

        @SuppressWarnings("unchecked")
        Map<String, Object> params = tool.getDefinition().getFunction().getParameters();
        @SuppressWarnings("unchecked")
        Map<String, Object> properties = (Map<String, Object>) params.get("properties");
        assertNotNull(properties.get("question"));
        assertNotNull(properties.get("options"));

        @SuppressWarnings("unchecked")
        List<String> required = (List<String>) params.get("required");
        assertTrue(required.contains("question"));
    }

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

    @Test
    @DisplayName("有效参数返回 WAITING_HUMAN 标记")
    void testValidArgs() throws Exception {
        Map<String, Object> args = new HashMap<>();
        args.put("question", "请选择认证方案？");
        args.put("options", Arrays.asList("JWT", "Session"));
        args.put("recommendation", "JWT");
        args.put("recommendationReason", "无状态，易于扩展");

        String result = tool.execute(args);

        assertTrue(result.startsWith(AskHumanTool.WAITING_HUMAN_PREFIX));

        String json = result.substring(AskHumanTool.WAITING_HUMAN_PREFIX.length());
        Map<String, Object> parsed = mapper.readValue(json, Map.class);
        assertEquals("请选择认证方案？", parsed.get("question"));
        assertEquals(Arrays.asList("JWT", "Session"), parsed.get("options"));
    }

    @Test
    @DisplayName("options 为空时使用默认选项")
    void testEmptyOptions() throws Exception {
        Map<String, Object> args = new HashMap<>();
        args.put("question", "确认继续？");

        String result = tool.execute(args);
        assertTrue(result.startsWith(AskHumanTool.WAITING_HUMAN_PREFIX));
    }
}
