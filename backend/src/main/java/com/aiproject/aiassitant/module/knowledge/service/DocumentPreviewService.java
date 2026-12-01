package com.aiproject.aiassitant.module.knowledge.service;

import org.springframework.stereotype.Service;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Text preview only. Original downloads always bypass extraction. */
@Service
public class DocumentPreviewService {
    static final int MAX_PREVIEW_CHARS = 200_000;
    public String text(Path file, String filename) throws IOException {
        String text = new SourceDocumentParser().parse(Files.readAllBytes(file), filename).text();
        if (text.length() <= MAX_PREVIEW_CHARS) return text;
        int end = MAX_PREVIEW_CHARS;
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return "【预览仅显示前 " + end + " 字符，完整内容请下载原件；表格统计请使用表格工具。】\n\n" + text.substring(0, end);
    }
}
