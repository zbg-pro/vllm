package org.vtrade.llm.controller;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.vtrade.llm.model.RagE2EResult;
import org.vtrade.llm.model.RagEvalResult;
import org.vtrade.llm.model.RagTestQuestion;
import org.vtrade.llm.service.RagEvalService;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * RAG 评估 REST API
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/rag-eval")
public class RagEvalController {

    @Autowired
    private RagEvalService ragEvalService;

    @Autowired
    private org.vtrade.llm.service.VectorStore vectorStore;

    // ==================== 测试集管理 ====================

    /**
     * 查看当前知识库的测试集
     */
    @GetMapping("/testset")
    public Map<String, Object> getTestSet(@RequestParam("kb") String knowledgeBase) {
        List<RagTestQuestion> testSet = ragEvalService.getTestSet(knowledgeBase);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("knowledgeBase", knowledgeBase);
        result.put("collectionName", vectorStore.getCollectionName(knowledgeBase));
        result.put("totalQuestions", testSet.size());
        result.put("questions", testSet);
        return result;
    }

    /**
     * 生成测试集
     */
    @PostMapping("/testset/generate")
    public Map<String, Object> generateTestSet(@RequestBody Map<String, Object> req) {
        String knowledgeBase = (String) req.get("knowledgeBase");
        if (knowledgeBase == null || knowledgeBase.isEmpty()) {
            return error("knowledgeBase 不能为空");
        }

        int questionsPerChunk = req.containsKey("questionsPerChunk")
                ? ((Number) req.get("questionsPerChunk")).intValue() : 3;
        String provider = req.get("provider") != null ? (String) req.get("provider") : "ollama";
        String model = req.get("model") != null ? (String) req.get("model") : "gemma3:4b";

        log.info("[RagEval] Generate submit: kb='{}', q/chunk={}, provider={}/{}",
                knowledgeBase, questionsPerChunk, provider, model);

        try {
            // 异步提交：快速校验后立即返回，进度用 GET /testset/progress 轮询
            Map<String, Object> ack = ragEvalService.startGeneration(knowledgeBase, questionsPerChunk, provider, model);
            if (!Boolean.TRUE.equals(ack.get("success"))) {
                ack.put("error", ack.get("message"));
            }
            return ack;
        } catch (Exception e) {
            log.error("[RagEval] Generate submit failed: {}", e.getMessage(), e);
            return error("生成提交失败: " + e.getMessage());
        }
    }

    /**
     * 查询出题进度：phase(GENERATING/SAVING/DONE/FAILED/IDLE)、completedChunks/totalChunks、
     * questionCount、avgMsPerChunk（平均每块耗时）、avgMsPerQuestion（平均每题耗时）、resultMessage。
     */
    @GetMapping("/testset/progress")
    public Map<String, Object> generationProgress(@RequestParam("kb") String knowledgeBase) {
        if (knowledgeBase == null || knowledgeBase.isEmpty()) {
            return error("kb 不能为空");
        }
        return ragEvalService.getGenerationProgress(knowledgeBase);
    }

    /**
     * 清空知识库的测试集
     */
    @DeleteMapping("/testset")
    public Map<String, Object> clearTestSet(@RequestParam("kb") String knowledgeBase) {
        ragEvalService.clearTestSet(knowledgeBase);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("knowledgeBase", knowledgeBase);
        result.put("message", "已清空");
        return result;
    }

    /**
     * 删除单条测试问题
     */
    @DeleteMapping("/testset/question/{id}")
    public Map<String, Object> deleteQuestion(
            @RequestParam("kb") String knowledgeBase,
            @PathVariable String id) {
        boolean removed = ragEvalService.deleteQuestion(knowledgeBase, id);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deleted", removed);
        if (!removed) {
            result.put("message", "未找到该问题");
        }
        return result;
    }

    // ==================== 评估 ====================

    /**
     * 跑评估
     */
    @PostMapping("/run")
    public Map<String, Object> runEvaluation(@RequestBody Map<String, Object> req) {
        String knowledgeBase = (String) req.get("knowledgeBase");
        if (knowledgeBase == null || knowledgeBase.isEmpty()) {
            return error("knowledgeBase 不能为空");
        }

        int topK = req.containsKey("topK") ? ((Number) req.get("topK")).intValue() : 5;
        double minSim = req.containsKey("minSim") ? ((Number) req.get("minSim")).doubleValue() : 0.3;
        boolean useBM25 = req.containsKey("useBM25") ? (Boolean) req.get("useBM25") : true;
        boolean useRerank = req.containsKey("useRerank") ? (Boolean) req.get("useRerank") : false;
        boolean graphRagEnabled = req.containsKey("graphRagEnabled") ? (Boolean) req.get("graphRagEnabled") : false;

        log.info("[RagEval] Run: kb='{}', topK={}, minSim={}, useBM25={}, useRerank={}, graphRag={}",
                knowledgeBase, topK, minSim, useBM25, useRerank, graphRagEnabled);

        try {
            // 异步提交：快速校验后立即返回，进度用 GET /run/progress 轮询
            Map<String, Object> ack = ragEvalService.startEvaluation(
                    knowledgeBase, topK, minSim, useBM25, useRerank, graphRagEnabled);
            if (!Boolean.TRUE.equals(ack.get("success"))) {
                ack.put("error", ack.get("message"));
            }
            return ack;

        } catch (Exception e) {
            log.error("[RagEval] Run failed: {}", e.getMessage(), e);
            return error("评估提交失败: " + e.getMessage());
        }
    }

    /** 查询基础评估进度：phase/completedQuestions/totalQuestions/recallSoFar/elapsedMs/resultMessage */
    @GetMapping("/run/progress")
    public Map<String, Object> evaluationProgress(@RequestParam("kb") String knowledgeBase) {
        if (knowledgeBase == null || knowledgeBase.isEmpty()) {
            return error("kb 不能为空");
        }
        return ragEvalService.getEvaluationProgress(knowledgeBase);
    }

    /**
     * 查看上次评估结果；带 combo 参数时返回指定组合的详细结果
     */
    @GetMapping("/result")
    public Map<String, Object> getLastResult(@RequestParam("kb") String knowledgeBase,
                                             @RequestParam(value = "combo", required = false) String combo) {
        RagEvalResult evalResult = (combo != null && !combo.isEmpty())
                ? ragEvalService.getResultByCombo(knowledgeBase, combo)
                : ragEvalService.getLastResult(knowledgeBase);

        if (evalResult == null) {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("knowledgeBase", knowledgeBase);
            result.put("hasResult", false);
            result.put("message", "尚未运行评估");
            return result;
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("hasResult", true);
        result.put("knowledgeBase", knowledgeBase);
        result.put("recallAtK", evalResult.getRecallAtK());
        result.put("mrr", evalResult.getMrr());
        result.put("precisionAtK", evalResult.getPrecisionAtK());
        result.put("totalQuestions", evalResult.getTotalQuestions());
        result.put("hitCount", evalResult.getHitCount());
        result.put("missCount", evalResult.getMissCount());
        result.put("topK", evalResult.getTopK());
        result.put("minSim", evalResult.getMinSim());
        result.put("useBM25", evalResult.isUseBM25());
        result.put("useRerank", evalResult.isUseRerank());
        result.put("graphRagEnabled", evalResult.isGraphRagEnabled());
        result.put("evaluatedAt", evalResult.getEvaluatedAt());
        result.put("comboKey", evalResult.getComboKey());
        result.put("details", evalResult.getDetails());
        return result;
    }

    /**
     * 列出该知识库各检索组合的最新评估摘要（历史结果表）
     */
    @GetMapping("/results")
    public Map<String, Object> listResults(@RequestParam("kb") String knowledgeBase) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("knowledgeBase", knowledgeBase);
        resp.put("results", ragEvalService.listResults(knowledgeBase));
        return resp;
    }

    // ==================== 端到端评估（LLM-as-a-Judge）====================

    /**
     * 跑端到端评估
     */
    @PostMapping("/run-e2e")
    public Map<String, Object> runE2EEvaluation(@RequestBody Map<String, Object> req) {
        String knowledgeBase = (String) req.get("knowledgeBase");
        if (knowledgeBase == null || knowledgeBase.isEmpty()) {
            return error("knowledgeBase 不能为空");
        }

        int topK = req.containsKey("topK") ? ((Number) req.get("topK")).intValue() : 5;
        double minSim = req.containsKey("minSim") ? ((Number) req.get("minSim")).doubleValue() : 0.3;
        boolean useBM25 = req.containsKey("useBM25") ? (Boolean) req.get("useBM25") : true;
        boolean useRerank = req.containsKey("useRerank") ? (Boolean) req.get("useRerank") : false;
        boolean graphRagEnabled = req.containsKey("graphRagEnabled") ? (Boolean) req.get("graphRagEnabled") : false;
        String answerProvider = req.get("answerProvider") != null ? (String) req.get("answerProvider") : "ollama";
        String model = req.get("model") != null ? (String) req.get("model") : "qwen3:8b";
        String judgeProvider = req.get("judgeProvider") != null ? (String) req.get("judgeProvider") : answerProvider;
        String judgeModel = req.get("judgeModel") != null ? (String) req.get("judgeModel") : model;

        log.info("[RagEval-E2E] Run: kb='{}', topK={}, answer={}/{}, judge={}/{}, graphRag={}",
                knowledgeBase, topK, answerProvider, model, judgeProvider, judgeModel, graphRagEnabled);

        try {
            // 异步提交：快速校验后立即返回，进度用 GET /run-e2e/progress 轮询
            Map<String, Object> ack = ragEvalService.startE2EEvaluation(
                    knowledgeBase, topK, minSim, useBM25, useRerank,
                    answerProvider, model, judgeProvider, judgeModel, graphRagEnabled);
            if (!Boolean.TRUE.equals(ack.get("success"))) {
                ack.put("error", ack.get("message"));
            }
            return ack;

        } catch (Exception e) {
            log.error("[RagEval-E2E] Run failed: {}", e.getMessage(), e);
            return error("端到端评估提交失败: " + e.getMessage());
        }
    }

    /** 查询端到端评估进度 */
    @GetMapping("/run-e2e/progress")
    public Map<String, Object> e2eEvaluationProgress(@RequestParam("kb") String knowledgeBase) {
        if (knowledgeBase == null || knowledgeBase.isEmpty()) {
            return error("kb 不能为空");
        }
        return ragEvalService.getE2EEvaluationProgress(knowledgeBase);
    }

    /**
     * 查看上次端到端评估结果
     */
    @GetMapping("/result-e2e")
    public Map<String, Object> getLastE2EResult(@RequestParam("kb") String knowledgeBase) {
        RagE2EResult result = ragEvalService.getLastE2EResult(knowledgeBase);

        if (result == null) {
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("hasResult", false);
            resp.put("message", "尚未运行端到端评估");
            return resp;
        }

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("hasResult", true);
        resp.put("knowledgeBase", knowledgeBase);
        resp.put("avgFaithfulness", result.getAvgFaithfulness());
        resp.put("answerRelevance", result.getAnswerRelevance());
        resp.put("totalQuestions", result.getTotalQuestions());
        resp.put("model", result.getModel());
        resp.put("topK", result.getTopK());
        resp.put("useBM25", result.isUseBM25());
        resp.put("useRerank", result.isUseRerank());
        resp.put("details", result.getDetails());
        return resp;
    }

    private Map<String, Object> error(String message) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("error", message);
        return err;
    }
}
