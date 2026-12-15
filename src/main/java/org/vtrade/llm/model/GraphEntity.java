package org.vtrade.llm.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.*;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 知识图谱实体（简化版）
 * <p>
 * 由 LLM 从知识库 chunk 中提取的六类实体：
 * 人物 / 组织 / 事件 / 时间 / 地点 / 概念。
 * 每个实体绑定一句话描述与关联关键词，用于查询增强。
 */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GraphEntity {

    public enum Type {
        /** 人物：人名、称谓（朱棣、袁崇焕） */
        PERSON,
        /** 组织：机构、团体、势力（锦衣卫、东林党、某公司） */
        ORGANIZATION,
        /** 事件：发生过的事情（靖难之役、胡惟庸案） */
        EVENT,
        /** 时间：年份、时期、日期（万历十五年、洪武十三年） */
        TIME,
        /** 地点：地名、位置（北京、辽东） */
        PLACE,
        /** 概念：术语、功能名、组件名、规则名（如技术文档中的"打包流程""TLS 校验"） */
        CONCEPT
    }

    @Builder.Default
    private String id = UUID.randomUUID().toString();

    /** 实体名称 */
    private String name;

    /** 类型：人物 / 组织 / 事件 / 时间 / 地点 / 概念 */
    private Type type;

    /** 一句话描述 */
    private String description;

    /** 所属知识库 */
    private String knowledgeBase;

    /** 出现在哪些 chunk 里 */
    @Builder.Default
    private List<String> sourceDocIds = new ArrayList<>();

    /**
     * Embedding 向量（用于语义检索实体）。
     * <p>只在服务端内部使用：接口返回时不序列化，否则 663 个实体要传 8MB JSON。
     */
    @JsonIgnore
    private float[] embedding;

    /** 从描述中预提取的关键词（用于查询增强；优先用 LLM 生成的，缺省时按描述切词兜底） */
    @Builder.Default
    private List<String> relatedKeywords = new ArrayList<>();
}
