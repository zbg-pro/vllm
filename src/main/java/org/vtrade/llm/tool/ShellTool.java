package org.vtrade.llm.tool;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.ToolDefinition;
import org.vtrade.llm.service.ToolHandler;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * 通用 Shell 执行工具
 * <p>
 * 像 Claude Code / Cursor 一样，让 LLM 能在本地执行任意命令。
 * 通过配置 vllm.agent.shell-enabled=true 开启（默认关闭）。
 * <p>
 * 安全机制：
 * 1. 配置开关：默认关闭，生产环境永远不开
 * 2. 命令白名单：只允许配置中列出的命令前缀
 * 3. 元字符过滤：禁止 ; | & $ ` > < 等 shell 元字符（防止命令注入）
 * 4. 超时限制：单条命令默认 30 秒超时
 * 5. 输出截断：超过 10000 字符的输出截断
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "vllm.agent.shell-enabled", havingValue = "true")
public class ShellTool implements ToolHandler {

    private static final int MAX_OUTPUT_LENGTH = 10000;

    /** 危险 shell 元字符正则（用于检测命令注入） */
    private static final Pattern DANGEROUS_CHARS =
            Pattern.compile("[;|&`$()<>\\n\\r]|\\$\\(|\\$\\{|\\|\\||&&");

    @Autowired
    private LlmProperties properties;

    private final ObjectMapper mapper = new ObjectMapper();

    @Override
    public String getName() {
        return "executeShell";
    }

    @Override
    public ToolDefinition getDefinition() {
        boolean strict = properties.getAgent().isShellStrict();
        String desc = strict
                ? "在本地 shell 执行命令（严格模式：禁止管道/重定向/变量）。可用于：cat 读取文件、grep 搜索、curl 查询 API 等。"
                : "在本地 shell 执行任意命令（完整模式：支持管道、重定向、变量等）。可用于：读写文件、执行脚本、组合命令等。";
        return ToolDefinition.function(
                "executeShell",
                desc,
                new LinkedHashMap<String, Object>() {{
                    put("type", "object");
                    put("properties", new LinkedHashMap<String, Object>() {{
                        put("command", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", strict
                                    ? "要执行的 shell 命令，如 'ls -la /tmp' 或 'cat README.md'"
                                    : "要执行的 shell 命令，支持管道和重定向，如 'echo \"hello\" > file.txt' 或 'cat file | grep error'");
                        }});
                    }});
                    put("required", Collections.singletonList("command"));
                }}
        );
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        String command = (String) arguments.get("command");
        if (command == null || command.trim().isEmpty()) {
            return toJsonError("command 参数不能为空");
        }

        command = command.trim();
        boolean strict = properties.getAgent().isShellStrict();

        // 1. 严格模式：元字符检测（防止命令注入）
        if (strict && DANGEROUS_CHARS.matcher(command).find()) {
            log.warn("[ShellTool] Blocked command (strict mode, dangerous chars): {}", command);
            return toJsonError("命令包含 shell 元字符被拦截（严格模式）。如需管道/重定向/写入文件，请在 application.yml 设置 vllm.agent.shell-strict=false");
        }

        // 2. 白名单校验
        String allowed = properties.getAgent().getShellAllowed();
        Set<String> allowedSet = new HashSet<>();
        if (allowed != null) {
            for (String a : allowed.split(",")) {
                String trimmed = a.trim().toLowerCase();
                if (!trimmed.isEmpty()) allowedSet.add(trimmed);
            }
        }

        // 提取命令链中的所有命令前缀，逐一校验白名单
        List<String> cmdPrefixes = extractCommands(command, strict);

        for (String mainCmd : cmdPrefixes) {
            if (!allowedSet.contains(mainCmd)) {
                log.warn("[ShellTool] Blocked command (not in whitelist): {}", mainCmd);
                return toJsonError("命令 '" + mainCmd + "' 不在白名单中，被安全策略拒绝。可配置 vllm.agent.shell-allowed 添加。");
            }
        }

        // 3. 执行命令
        int timeout = properties.getAgent().getShellTimeout();
        log.warn("[ShellTool] Executing (strict={}): {} (timeout={}s)", strict, command, timeout);

        try {
            ProcessBuilder pb = new ProcessBuilder("sh", "-c", command);
            pb.redirectErrorStream(true);
            Process process = pb.start();

            // 读取输出
            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append("\n");
                }
            }

            boolean finished = process.waitFor(timeout, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return toJsonError("命令执行超时（" + timeout + "秒）");
            }

            int exitCode = process.exitValue();
            String result = output.toString();

            // 4. 截断过长输出
            if (result.length() > MAX_OUTPUT_LENGTH) {
                result = result.substring(0, MAX_OUTPUT_LENGTH)
                        + "\n... (输出截断，共 " + result.length() + " 字符)";
            }

            // 5. 构建结构化返回
            Map<String, Object> responseMap = new LinkedHashMap<>();
            responseMap.put("exitCode", exitCode);
            responseMap.put("output", result);
            responseMap.put("command", command);

            return mapper.writeValueAsString(responseMap);

        } catch (Exception e) {
            log.error("[ShellTool] Execution failed: {}", e.getMessage(), e);
            return toJsonError("执行失败: " + e.getMessage());
        }
    }

    /**
     * 从 shell 命令中提取所有命令前缀（用于白名单校验）
     * <p>
     * 三阶段处理，避免引号/heredoc 内容被误判为命令：
     * 1. 剥离 heredoc 正文（&lt;&lt;DELIM ... DELIM）— 引号感知
     * 2. 将引号内容替换为空引号（保留结构，消除内容干扰）
     * 3. 按管道/分号/逻辑运算符分割，取每段第一个有效命令词
     */
    private List<String> extractCommands(String input, boolean strict) {
        List<String> commands = new ArrayList<>();
        if (strict) {
            String first = input.trim().split("\\s+")[0];
            int slash = first.lastIndexOf('/');
            if (slash >= 0) first = first.substring(slash + 1);
            commands.add(first.toLowerCase());
            return commands;
        }

        String cleaned = stripHeredocBodies(input);
        cleaned = stripQuotedContent(cleaned);

        String[] segments = cleaned.split("[|;&]");
        for (String seg : segments) {
            String trimmed = seg.trim();
            if (trimmed.isEmpty()) continue;
            String[] words = trimmed.split("\\s+");
            for (String word : words) {
                if (word.isEmpty()) continue;
                if (word.startsWith(">") || word.startsWith("<")) continue;
                if (word.equals("\"\"") || word.equals("''")) continue;
                String cmdName = word;
                int slash = cmdName.lastIndexOf('/');
                if (slash >= 0) cmdName = cmdName.substring(slash + 1);
                if (cmdName.matches("^[a-zA-Z][a-zA-Z0-9._-]*$")) {
                    commands.add(cmdName.toLowerCase());
                }
                break;
            }
        }
        return commands;
    }

    /**
     * 剥离 heredoc 正文（引号感知：不处理引号内的 &lt;&lt;）
     */
    private String stripHeredocBodies(String input) {
        StringBuilder result = new StringBuilder();
        int i = 0;
        int len = input.length();
        boolean inSingle = false, inDouble = false;

        while (i < len) {
            char c = input.charAt(i);

            if (!inDouble && c == '\'') { inSingle = !inSingle; result.append(c); i++; continue; }
            if (!inSingle && c == '"')  { inDouble = !inDouble; result.append(c); i++; continue; }
            if (inDouble && c == '\\' && i + 1 < len) { result.append(c).append(input.charAt(i + 1)); i += 2; continue; }
            if (inSingle || inDouble) { result.append(c); i++; continue; }

            if (c == '<' && i + 1 < len && input.charAt(i + 1) == '<') {
                int markerStart = i;
                i += 2;
                boolean stripTabs = false;
                if (i < len && input.charAt(i) == '-') { stripTabs = true; i++; }
                while (i < len && (input.charAt(i) == ' ' || input.charAt(i) == '\t')) i++;

                String delimiter;
                if (i < len && (input.charAt(i) == '\'' || input.charAt(i) == '"')) {
                    char q = input.charAt(i);
                    i++;
                    int s = i;
                    while (i < len && input.charAt(i) != q) i++;
                    delimiter = input.substring(s, i);
                    if (i < len) i++;
                } else {
                    int s = i;
                    while (i < len && !Character.isWhitespace(input.charAt(i))
                            && input.charAt(i) != '\n' && input.charAt(i) != '\r'
                            && "|&;<>()".indexOf(input.charAt(i)) < 0) i++;
                    delimiter = input.substring(s, i);
                }

                if (delimiter.isEmpty()) {
                    result.append(input, markerStart, i);
                    continue;
                }

                result.append(input, markerStart, i);
                while (i < len && input.charAt(i) != '\n' && input.charAt(i) != '\r') {
                    result.append(input.charAt(i));
                    i++;
                }
                if (i < len) { result.append(input.charAt(i)); i++; }

                while (i < len) {
                    int ls = i;
                    while (i < len && input.charAt(i) != '\n') i++;
                    String line = input.substring(ls, i);
                    String cmp = stripTabs ? line.replaceFirst("^\t+", "") : line;
                    if (cmp.trim().equals(delimiter)) {
                        result.append(input, ls, i);
                        if (i < len) { result.append(input.charAt(i)); i++; }
                        break;
                    }
                    if (i < len) i++;
                }
            } else {
                result.append(c);
                i++;
            }
        }
        return result.toString();
    }

    /**
     * 将引号内容替换为空引号占位符，消除引号内特殊字符的干扰
     */
    private String stripQuotedContent(String input) {
        StringBuilder result = new StringBuilder();
        int i = 0;
        int len = input.length();
        while (i < len) {
            char c = input.charAt(i);
            if (c == '\'') {
                result.append("''");
                i++;
                while (i < len && input.charAt(i) != '\'') i++;
                if (i < len) i++;
            } else if (c == '"') {
                result.append("\"\"");
                i++;
                while (i < len) {
                    if (input.charAt(i) == '\\' && i + 1 < len) { i += 2; continue; }
                    if (input.charAt(i) == '"') break;
                    i++;
                }
                if (i < len) i++;
            } else {
                result.append(c);
                i++;
            }
        }
        return result.toString();
    }

    private String toJsonError(String message) {
        try {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("error", message);
            return mapper.writeValueAsString(err);
        } catch (Exception e) {
            return "{\"error\": \"unknown error\"}";
        }
    }
}
