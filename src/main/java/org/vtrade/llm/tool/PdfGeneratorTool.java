package org.vtrade.llm.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.fontbox.ttf.TrueTypeCollection;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.vtrade.llm.config.LlmProperties;
import org.vtrade.llm.model.ToolDefinition;
import org.vtrade.llm.service.ToolHandler;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;

/**
 * PDF 生成工具
 * <p>
 * 使用 Apache PDFBox 将文本内容生成为 PDF 文件。
 * 自动检测系统 CJK 字体以支持中文。
 */
@Slf4j
@Component
public class PdfGeneratorTool implements ToolHandler {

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

    /** 页面边距（pt） */
    private static final float MARGIN = 50;
    /** 行高（pt） */
    private static final float LINE_HEIGHT = 18;
    /** 正文字号 */
    private static final float FONT_SIZE = 11;
    /** 标题字号 */
    private static final float TITLE_FONT_SIZE = 16;

    /** CJK 字体候选路径（macOS / Linux / Windows） */
    private static final String[] CJK_FONT_CANDIDATES = {
            // macOS
            "/System/Library/Fonts/PingFang.ttc",
            "/System/Library/Fonts/STHeiti Medium.ttc",
            "/Library/Fonts/Arial Unicode.ttf",
            // Linux
            "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc",
            "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
            "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
            "/usr/share/fonts/truetype/wqy/wqy-microhei.ttc",
            // Windows
            "C:/Windows/Fonts/msyh.ttc",
            "C:/Windows/Fonts/simhei.ttf",
            "C:/Windows/Fonts/simsun.ttc",
    };

    @Override
    public String getName() {
        return "generatePdf";
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.function(
                "generatePdf",
                "将文本内容生成为 PDF 文件。支持中文。适合生成格式化的分析报告。"
                        + "路径必须是绝对路径（如 /path/to/report.pdf），以 .pdf 结尾。",
                new LinkedHashMap<String, Object>() {{
                    put("type", "object");
                    put("properties", new LinkedHashMap<String, Object>() {{
                        put("path", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", "PDF 文件绝对路径，如 /Users/zhanglin/Downloads/report.pdf");
                        }});
                        put("title", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", "报告标题，会显示在 PDF 第一页顶部");
                        }});
                        put("content", new LinkedHashMap<String, Object>() {{
                            put("type", "string");
                            put("description", "报告正文内容（支持纯文本，换行符会保留）");
                        }});
                    }});
                    put("required", Arrays.asList("path", "content"));
                }}
        );
    }

    @Override
    public String execute(Map<String, Object> arguments) {
        String filePath = (String) arguments.get("path");
        String title = arguments.get("title") != null
                ? String.valueOf(arguments.get("title"))
                : "报告";
        String content = arguments.get("content") != null
                ? String.valueOf(arguments.get("content"))
                : "";

        if (filePath == null || filePath.trim().isEmpty()) {
            return toJsonError("path 参数不能为空");
        }
        if (!filePath.toLowerCase().endsWith(".pdf")) {
            filePath = filePath + ".pdf";
        }

        try {
            Path path = Paths.get(filePath).toAbsolutePath().normalize();

            // 安全检查：路径必须在基目录白名单内
            String pathError = getPathGuard().checkPath(filePath);
            if (pathError != null) {
                return toJsonError(pathError);
            }

            // 自动创建父目录
            Path parent = path.getParent();
            if (parent != null && !Files.exists(parent)) {
                java.nio.file.Files.createDirectories(parent);
            }

            // 生成 PDF
            int pageCount = generatePdf(path.toFile(), title, content);

            long fileSize = path.toFile().length();
            log.info("[PdfGenerator] Generated PDF: {} ({} pages, {} bytes)",
                    path, pageCount, fileSize);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("path", path.toString());
            result.put("pages", pageCount);
            result.put("size", fileSize);
            result.put("sizeHuman", formatSize(fileSize));

            return mapper.writeValueAsString(result);

        } catch (Exception e) {
            log.error("[PdfGenerator] Generation failed: {}", e.getMessage(), e);
            return toJsonError("PDF 生成失败: " + e.getMessage());
        }
    }

    /**
     * 核心 PDF 生成逻辑
     */
    private int generatePdf(File outputFile, String title, String content) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            // 加载 CJK 字体
            PDType0Font font = loadCjkFont(doc);

            // 清洗 emoji / 特殊符号（标准字体不含这些字形，会直接报错）
            String safeContent = sanitizeForPdf(content);
            String safeTitle = sanitizeForPdf(title);

            // 按行分割内容
            List<String> lines = splitIntoLines(safeContent, font, PDRectangle.A4.getWidth() - 2 * MARGIN);

            // 计算每页能放多少行
            PDRectangle pageSize = PDRectangle.A4;
            float usableHeight = pageSize.getHeight() - 2 * MARGIN;
            int linesPerPage = (int) (usableHeight / LINE_HEIGHT) - 2; // 留 2 行给标题区域

            int totalLines = lines.size();
            int totalPages = Math.max(1, (int) Math.ceil((double) totalLines / linesPerPage));
            int lineIdx = 0;

            for (int pageNum = 0; pageNum < totalPages; pageNum++) {
                PDPage page = new PDPage(pageSize);
                doc.addPage(page);

                try (PDPageContentStream stream = new PDPageContentStream(doc, page)) {
                    float y = pageSize.getHeight() - MARGIN;

                    // 第一页画标题
                    if (pageNum == 0) {
                        stream.beginText();
                        stream.setFont(font, TITLE_FONT_SIZE);
                        stream.newLineAtOffset(MARGIN, y);
                        stream.showText(truncateForPdf(safeTitle, font, TITLE_FONT_SIZE,
                                pageSize.getWidth() - 2 * MARGIN));
                        stream.endText();
                        y -= LINE_HEIGHT * 2; // 标题后空一行
                    }

                    // 写正文行
                    int linesThisPage = 0;
                    while (lineIdx < totalLines && linesThisPage < linesPerPage) {
                        String line = lines.get(lineIdx);
                        stream.beginText();
                        stream.setFont(font, FONT_SIZE);
                        stream.newLineAtOffset(MARGIN, y);
                        stream.showText(line);
                        stream.endText();
                        y -= LINE_HEIGHT;
                        lineIdx++;
                        linesThisPage++;
                    }
                }
            }

            doc.save(outputFile);
            return totalPages;
        }
    }

    /**
     * 加载支持中文的字体
     * <p>
     * .ttc (TrueType Collection) 文件包含多个字体，PDFBox 2.x 的 PDType0Font.load(File)
     * 对 .ttc 支持有 bug（'head' table is mandatory），必须用 TrueTypeCollection API。
     * .ttf / .otf 可以直接用 PDType0Font.load。
     */
    private PDType0Font loadCjkFont(PDDocument doc) throws Exception {
        for (String fontPath : CJK_FONT_CANDIDATES) {
            File fontFile = new File(fontPath);
            if (!fontFile.exists() || !fontFile.canRead()) continue;

            try {
                PDType0Font font;
                if (fontPath.toLowerCase().endsWith(".ttc")) {
                    // TTC 文件：用 TrueTypeCollection 逐个尝试
                    font = loadFromTtc(doc, fontFile);
                } else {
                    // TTF / OTF：直接加载
                    try (InputStream is = new FileInputStream(fontFile)) {
                        font = PDType0Font.load(doc, is);
                    }
                }
                if (font != null) {
                    log.info("[PdfGenerator] Loaded CJK font: {}", fontPath);
                    return font;
                }
            } catch (Exception e) {
                log.warn("[PdfGenerator] Failed to load font {}: {}", fontPath, e.getMessage());
            }
        }
        throw new IllegalStateException("未找到可用的系统中文字体。"
                + "macOS: /System/Library/Fonts/PingFang.ttc 或 /Library/Fonts/Arial Unicode.ttf；"
                + "Linux: 安装 fonts-noto-cjk");
    }

    /**
     * 从 TTC 文件加载字体（逐个尝试集合中的每个字体）
     */
    private PDType0Font loadFromTtc(PDDocument doc, File ttcFile) throws Exception {
        try (TrueTypeCollection ttc = new TrueTypeCollection(ttcFile)) {
            final PDType0Font[] result = {null};
            ttc.processAllFonts(ttf -> {
                if (result[0] == null) {
                    try (InputStream fontData = ttf.getOriginalData()) {
                        if (fontData != null) {
                            result[0] = PDType0Font.load(doc, fontData);
                        }
                    } catch (Exception e) {
                        log.debug("[PdfGenerator] TTC sub-font skipped: {}", e.getMessage());
                    }
                }
            });
            return result[0];
        }
    }

    /**
     * 清洗文本中的 emoji 和特殊 Unicode 字符
     * <p>
     * PDF 嵌入字体（如 PingFang / ArialUnicode）不含 emoji 字形，
     * 遇到 U+2705(✅) U+1F600(😀) 等会直接抛 NoGlyph 异常。
     * 把这些字符替换为安全等价物或删除。
     */
    private String sanitizeForPdf(String text) {
        if (text == null || text.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            int cp = text.codePointAt(i);
            // 跳过 surrogate pair 的第二个 char
            if (Character.isLowSurrogate(text.charAt(i))) continue;

            if (isEmojiCodePoint(cp)) {
                // 常见 emoji → 文字替代
                String replacement = EMOJI_MAP.get(cp);
                sb.append(replacement != null ? replacement : "*");
            } else {
                sb.appendCodePoint(cp);
            }
        }
        return sb.toString();
    }

    private boolean isEmojiCodePoint(int cp) {
        return (cp >= 0x1F000 && cp <= 0x1FAFF)   // emoji
                || (cp >= 0x2600 && cp <= 0x27BF)  // misc symbols & dingbats (✅✓❌✗ etc)
                || (cp >= 0xFE00 && cp <= 0xFE0F)  // variation selectors
                || (cp >= 0x2B00 && cp <= 0x2BFF)  // misc symbols arrows
                || cp == 0x200D                     // zero-width joiner
                || cp == 0x20E3;                    // combining enclosing keycap
    }

    /** 常见 emoji → 文字替代（避免全部变成 *） */
    private static final Map<Integer, String> EMOJI_MAP = new HashMap<>();
    static {
        EMOJI_MAP.put(0x2705, "[OK]");    // ✅
        EMOJI_MAP.put(0x274C, "[X]");     // ❌
        EMOJI_MAP.put(0x274E, "[X]");     // ❎
        EMOJI_MAP.put(0x2B50, "*");       // ⭐
        EMOJI_MAP.put(0x1F4CA, "");       // 📊
        EMOJI_MAP.put(0x1F4B0, "");       // 💰
        EMOJI_MAP.put(0x1F525, "");       // 🔥
        EMOJI_MAP.put(0x1F449, "->");     // 👉
        EMOJI_MAP.put(0x1F4C8, "");       // 📈
        EMOJI_MAP.put(0x1F4C9, "");       // 📉
        EMOJI_MAP.put(0x1F6A8, "[!]");    // 🚨
        EMOJI_MAP.put(0x26A0, "[!]");     // ⚠
        EMOJI_MAP.put(0x1F50D, "");       // 🔍
        EMOJI_MAP.put(0x1F4DD, "");       // 📝
        EMOJI_MAP.put(0x1F4D5, "");       // 📕
        EMOJI_MAP.put(0x1F4DA, "");       // 📚
        EMOJI_MAP.put(0x1F916, "");       // 🤖
        EMOJI_MAP.put(0x1F44D, "[good]"); // 👍
        EMOJI_MAP.put(0x1F44E, "[bad]");  // 👎
    }

    /**
     * 将文本按换行符分割，并在必要时按 PDF 宽度换行
     */
    private List<String> splitIntoLines(String content, PDFont font, float maxWidth) throws Exception {
        List<String> result = new ArrayList<>();
        String[] paragraphs = content.split("\n");

        for (String para : paragraphs) {
            if (para.trim().isEmpty()) {
                result.add("");
                continue;
            }
            // 按宽度逐字符切分（简单实现，对 CJK 友好）
            StringBuilder current = new StringBuilder();
            for (int i = 0; i < para.length(); i++) {
                current.append(para.charAt(i));
                float width = font.getStringWidth(current.toString()) / 1000 * FONT_SIZE;
                if (width > maxWidth) {
                    // 回退一个字符
                    current.deleteCharAt(current.length() - 1);
                    result.add(current.toString());
                    current = new StringBuilder();
                    current.append(para.charAt(i));
                }
            }
            if (current.length() > 0) {
                result.add(current.toString());
            }
        }
        return result;
    }

    /**
     * 截断过长的标题使其不超出页面宽度
     */
    private String truncateForPdf(String text, PDFont font, float fontSize, float maxWidth) throws Exception {
        if (font.getStringWidth(text) / 1000 * fontSize <= maxWidth) {
            return text;
        }
        for (int i = text.length() - 1; i > 0; i--) {
            String truncated = text.substring(0, i) + "...";
            if (font.getStringWidth(truncated) / 1000 * fontSize <= maxWidth) {
                return truncated;
            }
        }
        return "...";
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
