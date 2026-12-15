package org.vtrade.llm.controller;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import org.vtrade.llm.service.TraceService;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * RAG 追踪 API（可观测性）
 * <p>
 * 提供请求追踪列表、统计聚合、单条详情、badcase 标记能力。
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/trace")
public class TraceController {

    @Autowired
    private TraceService traceService;

    /**
     * 获取 trace 列表（可过滤）
     */
    @GetMapping("/list")
    public Map<String, Object> getTraces(
            @RequestParam(value = "limit", defaultValue = "50") int limit,
            @RequestParam(value = "badCase", required = false) String filterBadCase,
            @RequestParam(value = "mode", required = false) String filterMode) {

        return Map.of(
                "traces", traceService.getTraces(limit, filterBadCase, filterMode),
                "stats", traceService.getStats()
        );
    }

    /**
     * 获取单条 trace 详情
     */
    @GetMapping("/{id}")
    public Map<String, Object> getTrace(@PathVariable String id) {
        Object trace = traceService.getTrace(id);
        if (trace == null) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("found", false);
            result.put("message", "trace 不存在或已过期");
            return result;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("found", true);
        result.put("trace", trace);
        return result;
    }

    /**
     * 标记 badcase
     */
    @PostMapping("/{id}/badcase")
    public Map<String, Object> markBadCase(
            @PathVariable String id,
            @RequestBody Map<String, Object> body) {

        String category = (String) body.getOrDefault("category", "");
        String note = (String) body.getOrDefault("note", "");
        traceService.markBadCase(id, category, note);

        return Map.of("id", id, "marked", true);
    }

    /**
     * 取消 badcase 标记
     */
    @DeleteMapping("/{id}/badcase")
    public Map<String, Object> unmarkBadCase(@PathVariable String id) {
        traceService.unmarkBadCase(id);
        return Map.of("id", id, "marked", false);
    }

    /**
     * 获取聚合统计
     */
    @GetMapping("/stats")
    public Map<String, Object> getStats() {
        return traceService.getStats();
    }

    /**
     * 清空所有 trace
     */
    @DeleteMapping("/clear")
    public Map<String, Object> clearAll() {
        traceService.clearAll();
        return Map.of("cleared", true);
    }
}
