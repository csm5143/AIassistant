package com.aiproject.aiassitant.module.knowledge.service;

import com.aiproject.aiassitant.common.BizException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class DocumentTextDiffTest {
    SourceDocumentParser.SourceDocument source(String s){return new SourceDocumentParser.SourceDocument(s,s.isEmpty()?List.of():List.of(new SourceDocumentParser.Block(0,s.length(),3,"报销说明")));}
    DocumentTextDiff.Result diff(String a,String b){return DocumentTextDiff.compare(source(a),source(b));}
    @Test void equalFullTextHasNoChanges(){assertTrue(diff("住宿300元\n餐补80元\n","住宿300元\n餐补80元\n").changes().isEmpty());}
    @Test void numericChangeIsNotNormalizedAway(){var d=diff("住宿上限300元。","住宿上限400元。");assertEquals("MODIFIED",d.changes().get(0).kind());assertTrue(d.changes().get(0).before().preview().contains("300"));assertTrue(d.changes().get(0).after().preview().contains("400"));}
    @ParameterizedTest @CsvSource(delimiter='|',value={"允许报销交通费用。|不允许报销交通费用。","费用含税。|费用不含税。","适用于所有员工。|仅适用于试用期员工。","上限300元含税。|上限300元不含税。","有效日期2026-10-01。|有效日期2026-11-01。","0.30元|0.03元","300元|3 00元","不可撤销|可以撤销","not able|notable","A-B|AB","金额300.0元|金额300,0元"})
    void semanticsBearingTextIsNeverAFormattingOnlyChange(String a,String b){var d=diff(a,b);assertFalse(d.changes().isEmpty());assertTrue(d.changes().stream().noneMatch(c->c.kind().equals("FORMAT_ONLY")));}
    @Test void whitespaceIsReportedExplicitly(){var d=diff("住宿上限 300 元\n","住宿上限  300 元\r\n");assertEquals("FORMAT_ONLY",d.changes().get(0).kind());}
    @Test void englishWordBoundariesArePreserved(){assertNotEquals("FORMAT_ONLY",diff("now here","nowhere").changes().get(0).kind());}
    @Test void addedTextHasOnlyNewSide(){var c=diff("标题\n","标题\n新增交通补助80元\n").changes().get(0);assertEquals("ADDED",c.kind());assertNull(c.before());assertNotNull(c.after());}
    @Test void deletedTextHasOnlyOldSide(){var c=diff("标题\n取消的交通补助80元\n","标题\n").changes().get(0);assertEquals("REMOVED",c.kind());assertNotNull(c.before());assertNull(c.after());}
    @Test void emptySourceCanBeComparedWithoutFalseNoChanges(){assertEquals("ADDED",diff("","文本").changes().get(0).kind());assertEquals("REMOVED",diff("文本","").changes().get(0).kind());}
    @Test void entirelyDifferentTextIsUncertainMatching(){assertEquals("UNCERTAIN",diff("住宿报销办法","软件部署说明").changes().get(0).kind());}
    @Test void tableChangesRequireManualCellAlignment(){var d=diff("| 住宿 | 300 |\n","| 住宿 | 400 |\n");assertEquals("UNCERTAIN",d.changes().get(0).kind());assertTrue(d.changes().get(0).note().contains("表格"));}
    @Test void tabSeparatedCellsAreAlsoUncertain(){assertEquals("UNCERTAIN",diff("住宿\t300","住宿\t400").changes().get(0).kind());}
    @Test void laterChangesAreComparedBeyondAnyRetrievalTopK(){String common="相同条款\n".repeat(500);var d=diff(common+"末尾上限300元\n",common+"末尾上限400元\n");assertTrue(d.changes().stream().anyMatch(c->c.after()!=null&&c.after().preview().contains("400")));}
    @Test void originalOffsetsAndPageRemainExact(){String a="首页\n住宿300元。\n末页",b="首页\n住宿400元。\n末页";for(var c:diff(a,b).changes()){if(c.before()!=null){assertEquals(a.substring(c.before().start(),c.before().end()),c.before().preview());assertEquals(3,c.before().page());}if(c.after()!=null)assertEquals(b.substring(c.after().start(),c.after().end()),c.after().preview());}}
    @Test void repeatedHeadingsAreComparedWithoutDroppingTheSecondChange(){var d=diff("说明\n住宿300元\n说明\n餐补80元\n","说明\n住宿400元\n说明\n餐补90元\n");assertEquals(2,d.changes().size());}
    @Test void largeUnalignedGapRemainsVisibleInsteadOfBeingOmitted(){var d=diff("甲条款\n".repeat(1600),"乙条款\n".repeat(1600));assertFalse(d.changes().isEmpty());assertEquals("UNCERTAIN",d.changes().get(0).kind());assertEquals(1600*4,d.changes().get(0).before().end());}
    @Test void missingSnapshotsNeverMeanNoChanges(){assertThrows(BizException.class,()->DocumentTextDiff.compare(null,source("内容")));}
    @Test void oversizedTextFailsExplicitly(){assertEquals(413,assertThrows(BizException.class,()->diff("x".repeat(2_000_001),"x")).getCode());}
    @Test void diffIsDeterministic(){String a="前言\n住宿300元\n说明\n餐补80元\n",b="前言\n住宿400元\n说明\n餐补90元\n";assertEquals(diff(a,b),diff(a,b));}
    @Test void movedParagraphIsMarkedAsSuspectedRatherThanAProvenSemanticMove(){String a="唯一的报销条件条款需要本人提交原始发票。\n住宿上限300元。\n餐费上限80元。\n",b="住宿上限300元。\n餐费上限80元。\n唯一的报销条件条款需要本人提交原始发票。\n";var d=diff(a,b);assertTrue(d.changes().stream().anyMatch(c->c.kind().equals("POSSIBLE_MOVE")&&c.before()!=null&&c.after()!=null));}
    @Test void longPreviewsAreExplicitlyTruncatedAndRetainFullRange(){var c=diff("住宿"+"甲".repeat(1000),"住宿"+"乙".repeat(1000)).changes().get(0);assertTrue(c.before().truncated());assertEquals(600,c.before().preview().length());assertEquals(1002,c.before().end());}
    @Test void emojiPreviewDoesNotSplitSurrogatePairs(){var c=diff("甲".repeat(599)+"😀末尾","乙".repeat(599)+"😀末尾").changes().get(0);assertFalse(Character.isHighSurrogate(c.before().preview().charAt(c.before().preview().length()-1)));}
}
