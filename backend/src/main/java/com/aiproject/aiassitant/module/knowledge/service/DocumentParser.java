package com.aiproject.aiassitant.module.knowledge.service;

import lombok.extern.slf4j.Slf4j;
import org.apache.tika.Tika;
import org.springframework.stereotype.Service;

import java.io.InputStream;

@Slf4j
@Service
public class DocumentParser {

    private final Tika tika = new Tika();
    private static final int MAX_TEXT_CHARS=10_000_000;

    public DocumentParser(){tika.setMaxStringLength(MAX_TEXT_CHARS+1);}

    public String parse(InputStream inputStream, String filename) {
        try {
            String text=tika.parseToString(inputStream);
            if(text.length()>MAX_TEXT_CHARS)throw new com.aiproject.aiassitant.common.BizException(413,"解析文本超过1000万字符上限，请拆分文档；未截断后建立索引");
            return text;
        } catch (com.aiproject.aiassitant.common.BizException e) {throw e;
        } catch (Exception|LinkageError e) {
            log.error("Failed to parse document: {}", filename, e);
            throw new IllegalStateException("文档解析失败，请检查文件格式与解析组件后重试",e);
        }
    }

    public String detectMimeType(InputStream inputStream, String filename) {
        try {
            return tika.detect(inputStream, filename);
        } catch (Exception e) {
            log.warn("Failed to detect mime type for: {}", filename);
            return "application/octet-stream";
        }
    }
}
