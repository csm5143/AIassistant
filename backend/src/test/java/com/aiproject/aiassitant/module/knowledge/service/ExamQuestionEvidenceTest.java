package com.aiproject.aiassitant.module.knowledge.service;

import com.aiproject.aiassitant.module.knowledge.entity.KbChunk;
import com.aiproject.aiassitant.module.knowledge.mapper.KbChunkMapper;
import dev.langchain4j.model.embedding.EmbeddingModel;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class ExamQuestionEvidenceTest {
    private static KbChunk row(String id,int offset,int page,int ordinal,String content){
        var c=new KbChunk();c.setId(id);c.setDocumentId("exam");c.setCollectionId("selected");c.setUserId("owner");
        c.setSourceStart(offset);c.setSourceEnd(offset+content.length());c.setSourcePage(page);c.setOrdinal(ordinal);c.setContent(content);return c;
    }
    @Test void exactOrdinalWinsBeforeEmbeddingAndKeepsRealPage(){
        var mapper=mock(KbChunkMapper.class);var model=mock(EmbeddingModel.class);var jdbc=mock(JdbcTemplate.class);
        var q5=row("q5",100,3,5,"5.请选择最符合题干描述的一项。\nA.甲\nB.乙\nC.丙\nD.丁\n6.另一道无关的题目。\nA.戊");
        var foreign=row("foreign",0,4,1,q5.getContent());foreign.setUserId("other");
        when(mapper.numberedQuestionResolved(anyString(),eq("owner"),eq(List.of("exam")))).thenReturn(List.of(q5,foreign));
        var service=new HybridSearchService(model,mapper,jdbc);var stats=new RetrievalStats();
        var result=service.searchScoped("讲讲第５题", "owner",new RetrievalScope(List.of("selected"),List.of("exam"),false,true),4,stats,null);
        assertEquals(List.of(q5),result);assertEquals(3,result.get(0).getSourcePage());
        verifyNoInteractions(model,jdbc);
    }
    @Test void separatesAdjacentQuestionAndRequiresUniqueNumber(){
        var q=row("one",0,3,5,"5.这道题的题干应能定位到原文。\nA.甲\nB.乙\n6.下面已经进入另一题。\nC.丙\nD.丁");
        var stem=ExamQuestionEvidence.unique(5,List.of(q)).orElseThrow();assertFalse(ExamQuestionEvidence.complete(stem.text()));
        var duplicate=row("two",1200,19,80,"5.另一部分也出现同样的题号。\nA.甲 B.乙 C.丙 D.丁");
        assertTrue(ExamQuestionEvidence.unique(5,List.of(q,duplicate)).isEmpty());
        assertTrue(ExamQuestionEvidence.unique(5,List.of(row("key",0,40,100,"5. A\n6. B"))).isEmpty());
        assertNull(ExamQuestionEvidence.plainNumber("比较第5题和第6题"));
        assertNull(ExamQuestionEvidence.plainNumber("第一章第5题"));
    }
    @Test void onlyVerifiedOptionsFromAdjacentPhysicalPageCanCompleteStem(){
        var stem=ExamQuestionEvidence.unique(5,List.of(row("a",30,3,5,"5.这道题的题干应能定位到原文。\nA.甲\nB.乙"))).orElseThrow();
        int next=stem.chunk().getSourceEnd()+1;
        assertTrue(ExamQuestionEvidence.continues(stem,row("b",next,4,6,"C.丙\nD.丁\n6.下一题的题干")));
        assertFalse(ExamQuestionEvidence.continues(stem,row("b",next,5,6,"C.丙\nD.丁")));
        assertFalse(ExamQuestionEvidence.continues(stem,row("b",next,4,6,"6.下一题\nC.丙\nD.丁")));
    }
    @Test void recognizesNaturalOrdinalsAndDoesNotConflateChapterOrMultipleQuestions(){
        assertEquals(7,ExamQuestionEvidence.plainNumber("第七道题怎么做"));
        assertEquals(128,ExamQuestionEvidence.plainNumber("第一百二十八题"));
        assertEquals(28,ExamQuestionEvidence.edition("第28季那套卷"));
        assertEquals(28,ExamQuestionEvidence.edition("第二十八季模考"));
        assertNull(ExamQuestionEvidence.plainNumber("第八题和第九题"));
        assertNull(ExamQuestionEvidence.plainNumber("第二章第五题"));
    }
    @Test void longStemClueCanLocateAcrossLineWrapButCannotPickOneOfTwoQuestions(){
        String clue=ExamQuestionEvidence.quotedClue("题干写‘加快建设创新型产业体系’，那道题选什么？");assertNotNull(clue);
        var a=row("a",0,1,1,"6.以下哪一项关系到加快建设创新型\n产业体系的要求？\nA.甲 B.乙 C.丙 D.丁");
        var b=row("b",99,2,2,"7.加快建设创新型产业体系的政策，以下说法何者正确？");
        assertEquals(6,ExamQuestionEvidence.identifyClue(clue,List.of(a)));
        assertNull(ExamQuestionEvidence.identifyClue(clue,List.of(a,b)));
        assertNull(ExamQuestionEvidence.quotedClue("‘下列说法正确的是’这道题"));
    }
    @Test void supportingPointsRequireAnActualAnchorRatherThanGenericExamPhrasing(){
        var units=ExamSupportFit.units("以下关于研究型大学的基础研究工作的说法不正确的是。\nA.高水平研究型大学是基础研究主力军\nB.其他项\nC.别的结论\nD.没有依据");
        assertTrue(ExamSupportFit.match(units,"以下关于运动员速度的说法不正确的是").isEmpty());
        assertTrue(ExamSupportFit.match(ExamSupportFit.units("提高基础研究能力是推动高质量发展的重要条件。"),"建设现代化经济体系是推动高质量发展的必然要求。").isEmpty());
        var matching=ExamSupportFit.match(units,"高水平研究型大学是基础研究主力军，企业是科技创新的主体。").orElseThrow();
        assertTrue(matching.anchors().containsKey("A"));assertFalse(matching.anchors().containsKey("B"));
    }
    @Test void legalSourcesMustReferToTheSameNamedInstrument(){
        var units=ExamSupportFit.units("根据《中华人民共和国民事诉讼法》，关于回避程序。\nA.人民陪审员在参加审判活动时应当依法履行职责\nB.其他选项");
        assertTrue(ExamSupportFit.match(units,"《中华人民共和国民法典》知识点。人民陪审员在参加审判活动时应当依法履行职责。").isEmpty());
        assertTrue(ExamSupportFit.match(units,"民事诉讼法规定。人民陪审员在参加审判活动时应当依法履行职责。").isPresent());
    }
    @Test void verifiedOverlapSeparatesQuestionAnswerAndAdjacentPersonalText(){
        String tail="下一项中不符合题干的是哪项？";
        var a=row("a",30,3,5,"4.上一道题\n正确答案：D\n5.关于以下内容，"+tail);a.setSourceEnd(30+a.getContent().length());
        var b=row("b",a.getSourceEnd()-tail.length(),3,6,tail+"\nA.甲\nB.乙\nC.丙\nD.丁\n正确答案： B\n你的答案：C\n6.下一题\n正确答案：D");
        var evidence=ExamQuestionEvidence.excerpts(5,List.of(a,b)).orElseThrow();
        assertEquals("B",evidence.answer());assertEquals("b",evidence.answerChunk());
        assertFalse(evidence.byChunk().get("a").contains("上一道题"));assertFalse(evidence.byChunk().get("b").contains("你的答案"));
        assertFalse(evidence.byChunk().get("b").contains("下一题"));
        b.setSourceStart(b.getSourceStart()+1);assertTrue(ExamQuestionEvidence.excerpts(5,List.of(a,b)).isEmpty());
    }
}
