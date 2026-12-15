package org.vtrade.llm.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.ToolDefinition;
import org.vtrade.llm.service.ToolHandler;

import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;

/**
 * 文件读取工具
 * <p>
 * 原生 Java IO 读取文本文件内容（Markdown / TXT / JSON / 代码等），
 * 不依赖 shell，对 8B 小模型友好：参数只有一个 path，无需拼接 cat 命令。
 */
@Slf4j
@Component
public class FileReaderTool implements ToolHandler {

    /** 输出截断阈值，防止大文件撑爆模型上下文 */
    private static final int MAX_OUTPUT_CHARS = 20000;

    private final ObjectMapper mapper = new ObjectMapper();

    @Autowired
    private LlmProperties properties;

    private PathGuard pathGuard;

    private PathGuard getPathGuard() {
        if (pathGuard == null) {
            pathGuard = new PathGuard(properties);
        }
        return pathGuard;
    }

    @Override
    public String getName() {
        return "readFile";
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.function(
                "readFile",
                "读取本地文本文件的内容。支持 Markdown、TXT、JSON、代码等任意文本格式。"
                        + "路径必须是绝对路径（如 /path/to/report.md），不要使用 ~。"
                        + "返回文件内容（超过 20000 字符会自动截断）。",
                new LinkedHashMap<String, Object>() {{
                    put("type", "object");
                    put("properties", new LinkedHashMap<String, Object>() {{
                        put("path", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", "要读取的文件绝对路径，如 /Users/zhanglin/Downloads/report.md");
                        }});
                    }});
                    put("required", Collections.singletonList("path"));
                }}
        );
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        String filePath = (String) arguments.get("path");

        if (filePath == null || filePath.trim().isEmpty()) {
            return toJsonError("path 参数不能为空");
        }

        try {
            Path path = Paths.get(filePath).toAbsolutePath().normalize();

            // 安全检查：路径必须在基目录白名单内
            String pathError = getPathGuard().checkPath(filePath);
            if (pathError != null) {
                return toJsonError(pathError);
            }

            if (!Files.exists(path)) {
                return toJsonError("文件不存在: " + path);
            }

            if (!Files.isRegularFile(path)) {
                return toJsonError("不是常规文件（可能是目录）: " + path);
            }

            long size = Files.size(path);

            // 读取内容，捕获二进制文件导致的解码异常
            String content;
            try {
                content = Files.readString(path, StandardCharsets.UTF_8);
            } catch (MalformedInputException e) {
                return toJsonError("文件包含非文本内容（可能是二进制文件），无法读取: " + path);
            }

            // 截断过长内容
            boolean truncated = false;
            int totalChars = content.length();
            if (totalChars > MAX_OUTPUT_CHARS) {
                content = content.substring(0, MAX_OUTPUT_CHARS)
                        + "\n\n... (文件内容已截断，共 " + totalChars + " 字符，仅显示前 "
                        + MAX_OUTPUT_CHARS + " 字符)";
                truncated = true;
            }

            log.info("[FileReader] Read {} bytes from {}", size, path);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("path", path.toString());
            result.put("size", size);
            result.put("sizeHuman", formatSize(size));
            result.put("truncated", truncated);
            result.put("content", content);

            return mapper.writeValueAsString(result);

        } catch (Exception e) {
            log.error("[FileReader] Read failed: {}", e.getMessage(), e);
            return toJsonError("读取文件失败: " + e.getMessage());
        }
    }

    private String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        return String.format("%.1f MB", bytes / (1024.0 * 1024));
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
