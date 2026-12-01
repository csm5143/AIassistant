package com.aiproject.aiassitant.module.knowledge.service;

import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.*;
import org.junit.jupiter.api.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic regression fixtures for failures observed in authorized real files. */
class RealDocumentRegressionsTest {
    @Test void binaryExcelReadsPastTikasOld100kLimitAndKeepsLastRow()throws Exception{
        byte[] bytes;
        try(var book=new HSSFWorkbook();var out=new ByteArrayOutputStream()){
            var sheet=book.createSheet("岗位清单");var header=sheet.createRow(0);header.createCell(0).setCellValue("职位代码");header.createCell(1).setCellValue("任职条件");
            for(int i=1;i<=3000;i++){var row=sheet.createRow(i);row.createCell(0).setCellValue("JOB-"+i);row.createCell(1).setCellValue("条件需核对学历、专业、适用范围、备注及原始资料，不省略限制。".repeat(3));}
            book.write(out);bytes=out.toByteArray();
        }
        var source=new SourceDocumentParser().parse(bytes,"posts.xls");
        assertTrue(source.text().length()>100_000);assertTrue(source.text().contains("JOB-3000"));assertEquals(3001,source.text().lines().filter(l->l.startsWith("JOB-")||l.startsWith("职位代码")).count());
        assertEquals("XLS/escaped-cells-v2",source.parseReport().engine());
        assertTrue(new SourceDocumentParser().chunks(source,500,80).stream().anyMatch(c->c.content().contains("JOB-3000")));
    }
    @Test void binaryExcelKeepsFormattedIdentifiersMultilineCellsAndMultipleSheets()throws Exception{
        byte[] bytes;
        try(var book=new HSSFWorkbook();var out=new ByteArrayOutputStream()){
            var row=book.createSheet("第一表").createRow(0);var id=row.createCell(0);id.setCellValue(123);var style=book.createCellStyle();style.setDataFormat(book.createDataFormat().getFormat("000000"));id.setCellStyle(style);row.createCell(1).setCellValue("第一行\n第二行\t限制");
            book.createSheet("第二表").createRow(0).createCell(0).setCellValue("尾表完整记录");book.write(out);bytes=out.toByteArray();
        }
        var source=new SourceDocumentParser().parse(bytes,"legacy.xls");assertTrue(source.text().contains("000123"));assertTrue(source.text().contains("尾表完整记录"));assertEquals(2,source.blocks().size());assertTrue(source.text().contains("第一行\\n第二行\\t限制"));
    }
    @Test void fallbackTextDoesNotSilentlyStopAt100000Characters(){String text="A normal plain text sentence with spaces. ".repeat(4000)+"UNIQUE-TAIL-RECORD";String parsed=new DocumentParser().parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)),"large.txt");assertTrue(parsed.length()>100_000);assertTrue(parsed.contains("UNIQUE-TAIL-RECORD"));}
    @Test void legacyWordExtractorDependencyInitializes()throws Exception{assertNotNull(Class.forName("org.apache.poi.hwpf.model.FileInformationBlock"));}
    @Test void watermarkTextCannotPreventRequiredScanOcr(){assertTrue(PdfPageInspector.sparseScan("教材内部使用\n页眉水印编号".repeat(10),.9));}
    @Test void partialPageRasterMindmapRequiresOcrWithoutVisionBudget(){assertTrue(PdfPageInspector.sparseScan("页眉及水印",.19,35));}
    @Test void outlinedBodyGlyphsRequireOcrDespiteHavingNoLargeImage(){assertTrue(PdfPageInspector.sparseScan("水印与页码".repeat(15),.04,24000));assertFalse(PdfPageInspector.sparseScan("正常正文".repeat(100),.04,24000));}
    @Test void scanOcrDoesNotMisclassifyARegularTextPageWithSmallPhoto(){assertFalse(PdfPageInspector.sparseScan("图片说明",.1));assertFalse(PdfPageInspector.sparseScan("完整正文".repeat(100),.9));}
}
