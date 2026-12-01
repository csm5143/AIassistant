package com.aiproject.aiassitant.module.knowledge.service;

import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class DocumentPreviewTest {
    @TempDir Path dir;
    @Test void wordPreviewIncludesFormTableAndDoesNotModifyOriginal() throws Exception {
        var file=dir.resolve("form.docx");
        try(var word=new XWPFDocument();var out=Files.newOutputStream(file)) {
            word.createParagraph().createRun().setText("报名登记表");
            var table=word.createTable(2,2);table.getRow(0).getCell(0).setText("职位代码");
            table.getRow(1).getCell(0).setText("001234");word.write(out);
        }
        byte[] original=Files.readAllBytes(file);
        String text=new DocumentPreviewService().text(file,"form.docx");
        assertTrue(text.contains("报名登记表"));assertTrue(text.contains("职位代码"));assertTrue(text.contains("001234"));
        assertArrayEquals(original,Files.readAllBytes(file));
    }
    @Test void largePreviewLabelsTruncationInsteadOfRenderingMillionsOfCharacters() throws Exception {
        var file=dir.resolve("large.txt");Files.writeString(file,"A".repeat(200_001)+"UNIQUE-TAIL");
        var text=new DocumentPreviewService().text(file,"large.txt");
        assertTrue(text.contains("预览仅显示前"));assertFalse(text.contains("UNIQUE-TAIL"));
        assertTrue(Files.readString(file).endsWith("UNIQUE-TAIL"));
    }
}
