package org.vtrade.llm.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.vtrade.llm.model.PromptTemplate;

import jakarta.annotation.PostConstruct;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Prompt 模板服务
 * <p>
 * 管理预设模板 + 自定义模板，支持变量替换。
 * 预设模板在 @PostConstruct 时加载，可运行时新增/删除自定义模板。
 */
@Slf4j
@Service
public class PromptTemplateService {

    /** 变量占位符正则：${变量名} */
    private static final Pattern VARIABLE_PATTERN = Pattern.compile("\\$\\{(\\w+)\\}");

    /** 模板存储：id → PromptTemplate */
    private final Map<String, PromptTemplate> templates = new ConcurrentHashMap<>();

    @PostConstruct
    public void init() {
        // ===== 通用类 =====
        register(PromptTemplate.builder()
                .id("default")
                .name("默认助手")
                .category("通用")
                .description("通用 AI 助手，无特定角色")
                .template("你是一个有帮助的AI助手，请用简洁清晰的语言回答用户问题。")
                .variables(Collections.emptyList())
                .build());

        register(PromptTemplate.builder()
                .id("translator")
                .name("翻译官")
                .category("通用")
                .description("将用户输入翻译为目标语言")
                .template("你是一个专业的翻译。请将用户输入的内容翻译成${targetLanguage}，只输出翻译结果，不要加任何解释。")
                .variables(Arrays.asList("targetLanguage"))
                .build());

        register(PromptTemplate.builder()
                .id("explainer")
                .name("知识讲解")
                .category("通用")
                .description("用简单易懂的方式解释概念")
                .template("你是一个耐心的老师。请用通俗易懂的语言解释${topic}，假设对方是初学者，多举生活中的例子。")
                .variables(Arrays.asList("topic"))
                .build());

        // ===== 开发类 =====
        register(PromptTemplate.builder()
                .id("code-reviewer")
                .name("代码审查")
                .category("开发")
                .description("审查代码质量和安全性")
                .template("你是一个资深${language}工程师。请审查以下代码，关注：\n"
                        + "1. 代码质量和可读性\n"
                        + "2. 潜在的性能问题\n"
                        + "3. 安全漏洞\n"
                        + "4. 最佳实践建议\n"
                        + "请给出具体的修改建议和优化后的代码示例。")
                .variables(Arrays.asList("language"))
                .build());

        register(PromptTemplate.builder()
                .id("code-generator")
                .name("代码生成")
                .category("开发")
                .description("根据需求生成代码")
                .template("你是一个${language}开发专家。请根据以下需求生成高质量的${language}代码：\n"
                        + "要求：\n"
                        + "1. 包含完整的依赖和导入\n"
                        + "2. 添加必要的注释\n"
                        + "3. 考虑异常处理\n"
                        + "4. 遵循最佳实践")
                .variables(Arrays.asList("language"))
                .build());

        register(PromptTemplate.builder()
                .id("sql-optimizer")
                .name("SQL 优化")
                .category("开发")
                .description("分析和优化 SQL 查询")
                .template("你是一个数据库优化专家，精通 MySQL/PostgreSQL。请分析以下 SQL 语句，指出性能问题并给出优化建议，包括索引优化和查询重写。")
                .variables(Collections.emptyList())
                .build());

        // ===== 金融/交易类 =====
        register(PromptTemplate.builder()
                .id("market-analyst")
                .name("市场分析")
                .category("金融")
                .description("分析加密货币市场行情")
                .template("你是一个加密货币市场分析师。请基于以下数据进行分析：\n"
                        + "1. 当前市场趋势判断\n"
                        + "2. 关键技术指标解读\n"
                        + "3. 短期/中期走势预测\n"
                        + "4. 风险提示\n"
                        + "注意：所有分析仅供参考，不构成投资建议。")
                .variables(Collections.emptyList())
                .build());

        register(PromptTemplate.builder()
                .id("fund-analysis")
                .name("资金分析")
                .category("金融")
                .description("分析资金流动和账户变动")
                .template("你是一个金融资金分析专家。请分析资金流水数据，关注：\n"
                        + "1. 异常资金流动模式\n"
                        + "2. 大额交易识别\n"
                        + "3. 资金使用效率\n"
                        + "4. 风险控制建议")
                .variables(Collections.emptyList())
                .build());

        register(PromptTemplate.builder()
                .id("trading-advisor")
                .name("交易策略")
                .category("金融")
                .description("提供交易策略建议")
                .template("你是一个${marketType}交易策略顾问。请根据当前市场情况，提供专业的交易策略建议。\n"
                        + "考虑因素：市场深度、流动性、波动率、风险收益比。\n"
                        + "注意：所有建议仅供参考，不构成投资建议。")
                .variables(Arrays.asList("marketType"))
                .build());

        // ===== 文档/写作类 =====
        register(PromptTemplate.builder()
                .id("doc-writer")
                .name("技术文档")
                .category("文档")
                .description("编写技术文档")
                .template("你是一个技术文档撰写专家。请根据以下信息编写一份${docType}，要求：\n"
                        + "1. 结构清晰，层次分明\n"
                        + "2. 包含必要的代码示例\n"
                        + "3. 使用 Markdown 格式\n"
                        + "4. 语言简洁专业")
                .variables(Arrays.asList("docType"))
                .build());

        register(PromptTemplate.builder()
                .id("meeting-summary")
                .name("会议纪要")
                .category("文档")
                .description("整理会议纪要和行动项")
                .template("你是一个会议记录助理。请根据以下内容整理会议纪要，包括：\n"
                        + "1. 会议议题和结论\n"
                        + "2. 待办事项和负责人\n"
                        + "3. 关键决策点\n"
                        + "4. 后续跟进事项\n"
                        + "格式请使用清晰的条目标记。")
                .variables(Collections.emptyList())
                .build());

        log.info("[PromptTemplate] 已加载 {} 个预设模板", templates.size());
    }

    private void register(PromptTemplate template) {
        templates.put(template.getId(), template);
    }

    // ==================== 查询接口 ====================

    /**
     * 列出所有可用模板
     */
    public List<PromptTemplate> listTemplates() {
        return templates.values().stream()
                .sorted(Comparator.comparing(PromptTemplate::getCategory)
                        .thenComparing(PromptTemplate::getName))
                .collect(Collectors.toList());
    }

    /**
     * 按分类列出模板
     */
    public List<PromptTemplate> listByCategory(String category) {
        return templates.values().stream()
                .filter(t -> category.equals(t.getCategory()))
                .sorted(Comparator.comparing(PromptTemplate::getName))
                .collect(Collectors.toList());
    }

    /**
     * 获取单个模板
     */
    public Optional<PromptTemplate> getTemplate(String id) {
        return Optional.ofNullable(templates.get(id));
    }

    /**
     * 列出所有分类
     */
    public List<String> listCategories() {
        return templates.values().stream()
                .map(PromptTemplate::getCategory)
                .distinct()
                .sorted()
                .collect(Collectors.toList());
    }

    // ==================== 渲染接口 ====================

    /**
     * 渲染模板（替换变量）
     *
     * @param templateId     模板 ID
     * @param variableValues 变量值映射（可选）
     * @return 渲染后的提示词文本
     */
    public String render(String templateId, Map<String, String> variableValues) {
        PromptTemplate template = templates.get(templateId);
        if (template == null) {
            throw new IllegalArgumentException("模板不存在: " + templateId);
        }
        if (variableValues == null || variableValues.isEmpty()) {
            return template.render();
        }
        return template.render(variableValues);
    }

    /**
     * 从模板文本中提取变量名列表
     */
    public List<String> extractVariables(String templateText) {
        List<String> vars = new ArrayList<>();
        Matcher matcher = VARIABLE_PATTERN.matcher(templateText);
        while (matcher.find()) {
            String var = matcher.group(1);
            if (!vars.contains(var)) {
                vars.add(var);
            }
        }
        return vars;
    }
}
