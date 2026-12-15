package org.vtrade.llm.controller;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import org.vtrade.llm.model.GraphEntity;
import org.vtrade.llm.service.GraphRagService;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * GraphRAG REST API
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/graph")
public class GraphRagController {

    @Autowired
    private GraphRagService graphRagService;

    /**
     * 查看实体列表
     */
    @GetMapping("/entities")
    public Map<String, Object> getEntities(
            @RequestParam("kb") String knowledgeBase,
            @RequestParam(value = "type", required = false) String typeFilter) {

        List<GraphEntity> entities = graphRagService.getEntities(knowledgeBase);

        if (typeFilter != null && !typeFilter.isEmpty()) {
            GraphEntity.Type filterType = switch (typeFilter.toUpperCase()) {
                case "PERSON" -> GraphEntity.Type.PERSON;
                case "EVENT" -> GraphEntity.Type.EVENT;
                case "PLACE" -> GraphEntity.Type.PLACE;
                default -> null;
            };
            if (filterType != null) {
                entities = entities.stream()
                        .filter(e -> e.getType() == filterType)
                        .collect(java.util.stream.Collectors.toList());
            }
        }

        long personCount = entities.stream().filter(e -> e.getType() == GraphEntity.Type.PERSON).count();
        long eventCount = entities.stream().filter(e -> e.getType() == GraphEntity.Type.EVENT).count();
        long placeCount = entities.stream().filter(e -> e.getType() == GraphEntity.Type.PLACE).count();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("knowledgeBase", knowledgeBase);
        result.put("totalEntities", entities.size());
        result.put("personCount", personCount);
        result.put("eventCount", eventCount);
        result.put("placeCount", placeCount);
        result.put("entities", entities);
        return result;
    }

    /**
     * 触发实体抽取（异步）：快速校验后立即返回，抽取在后台执行。
     * 进度用 GET /progress?kb= 轮询，每 2 秒一次。
     */
    @PostMapping("/extract")
    public Map<String, Object> extractEntities(@RequestBody Map<String, Object> req) {
        String knowledgeBase = (String) req.get("knowledgeBase");
        if (knowledgeBase == null || knowledgeBase.isEmpty()) {
            return error("knowledgeBase 不能为空");
        }

        String model = req.get("model") != null ? (String) req.get("model") : "gemma3:4b";

        log.info("[GraphRAG] Extract submit: kb='{}', model={}", knowledgeBase, model);

        try {
            Map<String, Object> ack = graphRagService.startExtraction(knowledgeBase, model);
            if (!Boolean.TRUE.equals(ack.get("success"))) {
                ack.put("error", ack.get("message"));
            }
            return ack;
        } catch (Exception e) {
            log.error("[GraphRAG] Extract submit failed: {}", e.getMessage(), e);
            return error("抽取提交失败: " + e.getMessage());
        }
    }

    /**
     * 查询抽取进度：phase(RUNNING/MERGING/INDEXING/DONE/FAILED/IDLE)、
     * completedChunks/totalChunks、failedChunks、entityCount、elapsedMs、resultMessage。
     */
    @GetMapping("/progress")
    public Map<String, Object> progress(@org.springframework.web.bind.annotation.RequestParam("kb") String kb) {
        if (kb == null || kb.isEmpty()) {
            return error("kb 不能为空");
        }
        return graphRagService.getProgress(kb);
    }

    /**
     * 清空实体表
     */
    @DeleteMapping("/entities")
    public Map<String, Object> clearEntities(@RequestParam("kb") String knowledgeBase) {
        graphRagService.clearEntities(knowledgeBase);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("knowledgeBase", knowledgeBase);
        result.put("message", "已清空");
        return result;
    }

    /**
     * 删除单个实体
     */
    @DeleteMapping("/entities/{id}")
    public Map<String, Object> deleteEntity(
            @RequestParam("kb") String knowledgeBase,
            @PathVariable String id) {
        boolean removed = graphRagService.deleteEntity(knowledgeBase, id);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deleted", removed);
        return result;
    }

    /**
     * 查询增强测试
     */
    @PostMapping("/enhance")
    public Map<String, Object> enhanceQuery(@RequestBody Map<String, Object> req) {
        String knowledgeBase = (String) req.get("knowledgeBase");
        String question = (String) req.get("question");
        if (knowledgeBase == null || question == null || question.trim().isEmpty()) {
            return error("knowledgeBase 和 question 不能为空");
        }

        return graphRagService.enhanceQuery(knowledgeBase, question);
    }

    private Map<String, Object> error(String message) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("error", message);
        return err;
    }
}
