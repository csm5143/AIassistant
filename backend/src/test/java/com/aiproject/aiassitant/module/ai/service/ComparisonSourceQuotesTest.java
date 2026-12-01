package com.aiproject.aiassitant.module.ai.service;
import com.aiproject.aiassitant.module.knowledge.entity.KbChunk;
import com.aiproject.aiassitant.module.knowledge.service.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class ComparisonSourceQuotesTest {
    KnowledgeRoutingService.Turn turn(){
        var t=new KnowledgeRoutingService.Turn();t.user="owner";t.scope=new RetrievalScope(List.of(),List.of("a","b"),false,true);
        t.evidencePlan=new EvidencePlan(1,"owner","PINNED","now",t.scope,List.of());
        t.comparison=new ComparisonEvidence.Plan(List.of(new ComparisonEvidence.Participant("a","初筛.md","数量"),new ComparisonEvidence.Participant("b","定稿.md","数量")),null);
        var a=new KbChunk();a.setId("a1");a.setUserId("owner");a.setDocumentId("a");a.setContent("汇总：12个，约30人。[99] <script> `文本`");
        var b=new KbChunk();b.setId("b1");b.setUserId("owner");b.setDocumentId("b");b.setContent("汇总：10个，27人。");t.chunks=List.of(a,b);return t;
    }
    List<Map<String,Object>> cites(KnowledgeRoutingService.Turn t){var out=new ArrayList<Map<String,Object>>();for(var c:t.chunks)CitationRegistry.register(out,c,c.getDocumentId()+".md");return out;}
    @Test void omittedSourcesGetLiteralQuotesWithoutRewritingOrCertifyingModelClaims(){
        var t=turn();var candidates=cites(t);String original="差2个岗位，约3人。";
        var supplement=ComparisonSourceQuotes.missing(t,candidates,List.of());String finalAnswer=original+supplement.text();
        assertTrue(finalAnswer.startsWith(original));assertEquals(List.of("a","b"),supplement.quotedDocuments());
        assertEquals(2,AnswerCitations.used(finalAnswer,candidates).size());assertTrue(finalAnswer.contains("约30人"));assertTrue(finalAnswer.contains("不表示上文所有解释已核验"));
        assertTrue(finalAnswer.contains("\\[99\\]"));assertTrue(finalAnswer.contains("&lt;script&gt;"));assertFalse(finalAnswer.contains("<script>"));
    }
    @Test void onlyMissingSideIsQuotedAndCompleteResponsesStayUnchanged(){
        var t=turn();var c=cites(t);assertEquals(List.of("b"),ComparisonSourceQuotes.missing(t,c,List.of(c.get(0))).quotedDocuments());
        assertEquals("",ComparisonSourceQuotes.missing(t,c,c).text());
    }
    @Test void mismatchedHashVersionOwnerAndUnselectedRowsCannotRepairCoverage(){
        var t=turn();var c=cites(t);t.chunks.get(0).setContent("改过的正文");t.chunks.get(1).setUserId("other");
        assertTrue(ComparisonSourceQuotes.missing(t,c,List.of()).text().isEmpty());
        t=turn();c=cites(t);t.scope=new RetrievalScope(List.of(),List.of("a"),false,true);assertEquals(List.of("a"),ComparisonSourceQuotes.missing(t,c,List.of()).quotedDocuments());
        t=turn();c=cites(t);c.forEach(r->r.put("sourceVersion","new-version"));assertTrue(ComparisonSourceQuotes.missing(t,c,List.of()).text().isEmpty());
    }
    @Test void excerptIsBoundedAndMarkedAsPartial(){
        var t=turn();t.chunks.get(0).setContent("长".repeat(1700));var supplement=ComparisonSourceQuotes.missing(t,cites(t),List.of());
        assertTrue(supplement.text().contains("节选"));assertTrue(supplement.text().length()<1200);
    }
    @Test void unmatchedSourceBackticksCannotHideTheOtherCitationAsInlineCode(){
        var t=turn();t.chunks.get(0).setContent("来源有一个未闭合 ` 符号");t.chunks.get(1).setContent("另一份也有 ` 符号");
        var c=cites(t);var supplement=ComparisonSourceQuotes.missing(t,c,List.of());assertEquals(2,AnswerCitations.used(supplement.text(),c).size());
    }
    @Test void existingHtmlEntitiesStayLiteralRatherThanCreatingAnExtraVisibleCitation(){
        var t=turn();t.chunks.get(0).setContent("原文字符 &#91;99&#93; 和 &lt;html&gt;");
        var supplement=ComparisonSourceQuotes.missing(t,cites(t),List.of());assertTrue(supplement.text().contains("&amp;#91;99&amp;#93;"));assertTrue(supplement.text().contains("&amp;lt;html&amp;gt;"));
    }
    @Test void explicitNoExcerptOrNumbersOnlyRequestKeepsTheExistingIncompleteCoverageBoundary(){
        for(String q:List.of("请比较，只给差值","对照两份，不要贴原文","compare, no excerpts")){
            var t=turn();t.query=q;var c=cites(t);assertTrue(ComparisonSourceQuotes.missing(t,c,List.of()).text().isEmpty(),q);
            assertFalse((Boolean)ComparisonEvidence.citationCoverage(t.comparison,List.of()).get("complete"));
        }
        var t=turn();t.query="核对两份条件，不要把原文属性当成我的身份";assertFalse(ComparisonSourceQuotes.missing(t,cites(t),List.of()).text().isEmpty());
        t.query="上一问题：只给数字。本轮：请详细比较并引用双方";
        assertFalse(ComparisonSourceQuotes.missing(t,cites(t),List.of(),"请详细比较并引用双方").text().isEmpty(),"A previous turn's output format must not override the current question");
    }
}
