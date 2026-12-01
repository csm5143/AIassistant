package com.aiproject.aiassitant.module.tools.workspace;

import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.util.CellRangeAddress;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayOutputStream;
import static org.junit.jupiter.api.Assertions.*;

class TableHeaderTest {
    final TableEngine engine=new TableEngine();
    byte[] workbook(boolean merged)throws Exception{
        try(var wb=new HSSFWorkbook();var out=new ByteArrayOutputStream()){
            var sheet=wb.createSheet("招考岗位");sheet.createRow(0).createCell(0).setCellValue("年度招考岗位表");
            if(merged)sheet.addMergedRegion(new CellRangeAddress(0,0,0,2));
            var header=sheet.createRow(1);header.createCell(0).setCellValue("部门");header.createCell(1).setCellValue("人数");header.createCell(2).setCellValue("职位代码");
            var first=sheet.createRow(2);first.createCell(0).setCellValue("甲部门");first.createCell(1).setCellValue(3);first.createCell(2).setCellValue("000001");
            var second=sheet.createRow(3);second.createCell(0).setCellValue("乙部门");second.createCell(1).setCellValue(4);second.createCell(2).setCellValue("000002");wb.createSheet("空表");wb.write(out);return out.toByteArray();
        }
    }
    @Test void mergedTitleDoesNotBecomeHeadersOrAnExtraDataRow()throws Exception{
        var table=engine.read(workbook(true),"posts.xls",null);assertEquals(2,table.headerRow());assertEquals(2,table.rows().size());assertEquals("部门",table.columns().get(0));assertEquals("000002",table.rows().get(1).get(2));assertFalse(table.warnings().isEmpty());
        var result=engine.analyze(table,new ObjectMapper().readTree("{\"aggregations\":[{\"column\":\"*\",\"op\":\"count\",\"alias\":\"岗位数\"}]}"));assertEquals(2,result.rows().get(0).get(0));assertEquals(2,result.audit().get("headerRow"));
    }
    @Test void unmergedPrefaceIsNotSilentlyGuessedAwayButCanBeExplicitlySelected()throws Exception{
        assertThrows(Exception.class,()->engine.read(workbook(false),"posts.xls",null));
        var table=engine.read(workbook(false),"posts.xls",null,2);assertEquals(2,table.rows().size());assertEquals(2,table.headerRow());
    }
    @Test void explicitMissingOrNegativeScopeCannotBecomeAnotherHeader()throws Exception{assertThrows(Exception.class,()->engine.read(workbook(true),"posts.xls",null,99));assertThrows(Exception.class,()->engine.read(workbook(true),"posts.xls",null,-1));}
    @Test void regularFirstRowHeadersAndEmptySheetRemainUnambiguous()throws Exception{
        try(var wb=new HSSFWorkbook();var out=new ByteArrayOutputStream()){
            var sheet=wb.createSheet("明细");var header=sheet.createRow(0);header.createCell(0).setCellValue("部门");header.createCell(1).setCellValue("人数");var row=sheet.createRow(1);row.createCell(0).setCellValue("甲部门");row.createCell(1).setCellValue(2);wb.createSheet("空表");wb.write(out);
            assertEquals(1,engine.read(out.toByteArray(),"posts.xls",null).headerRow());assertThrows(Exception.class,()->engine.read(out.toByteArray(),"posts.xls","空表"));
        }
    }
}
