package org.vtrade.llm.service;

import lombok.extern.slf4j.Slf4j;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.AutoDetectParser;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.sax.BodyContentHandler;
import org.springframework.stereotype.Service;
import org.xml.sax.ContentHandler;

import java.io.InputStream;

/**
 * 文档解析服务
 * <p>
 * 基于 Apache Tika，支持 PDF / Word(.doc/.docx) / HTML / TXT / Markdown 等格式。
 * 将上传的二进制文件解析为纯文本，供 {@link KnowledgeService} 分块和向量化。
 */
@Slf4j
@Service
public class DocumentParserService {

    /**
     * 解析文件内容为纯文本
     *
     * @param data     文件二进制内容
     * @param fileName 文件名（用于日志，格式自动检测由 Tika 完成）
     * @return 解析出的纯文本
     * @throws RuntimeException 解析失败时抛出
     */
    public String parse(byte[] data, String fileName) {
        if (data == null || data.length == 0) {
            throw new RuntimeException("文件内容为空");
        }

        long startTime = System.currentTimeMillis();
        ContentHandler handler = new BodyContentHandler(-1);
        Metadata metadata = new Metadata();
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, fileName);
        ParseContext context = new ParseContext();
        AutoDetectParser parser = new AutoDetectParser();

        try (InputStream stream = TikaInputStream.get(data, metadata)) {
            parser.parse(stream, handler, metadata, context);
            String text = handler.toString();

            String contentType = metadata.get("Content-Type");

            if (text == null || text.trim().isEmpty()) {
                log.warn("[Parser] Empty result for '{}': type={}, dataLength={}",
                        fileName, contentType, data.length);
                throw new RuntimeException("文件解析后内容为空，可能是扫描版 PDF 或空文件");
            }

            log.info("[Parser] Parsed '{}': type={}, chars={}, cost={}ms",
                    fileName, contentType, text.length(),
                    System.currentTimeMillis() - startTime);

            return text.trim();

        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            log.error("[Parser] Failed to parse '{}': {}", fileName, e.getMessage());
            throw new RuntimeException("文件解析失败: " + e.getMessage(), e);
        }
    }
}
