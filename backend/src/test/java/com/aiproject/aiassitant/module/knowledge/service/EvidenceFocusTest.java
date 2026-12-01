package com.aiproject.aiassitant.module.knowledge.service;

import com.aiproject.aiassitant.module.knowledge.entity.KbChunk;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class EvidenceFocusTest {
    KbChunk c(String id,int ordinal,int page,String text){var c=new KbChunk();c.setId(id);c.setUserId("owner");c.setDocumentId("v1");c.setOrdinal(ordinal);c.setSourcePage(page);c.setContent(text);return c;}
    String topic(){return "“系统”小节基本特征有哪些？第2题哪项错误，为什么？";}
    KbChunk theory(){return c("theory",8,5,"知识点2 系统\n基本特征：可验证性、可观察性。\n【母题特训】\n2.哪项错误？\nA.第一项");}
    KbChunk options(){return c("options",9,6,"B.第二项\nC.第三项\nD.第四项\n3.另一题\nA.其他选项");}
    @Test void completeFeatureQuestionKeepsNecessaryCrossPageEvidenceInsteadOfFillingTopK(){
        var a=theory();var b=options();var noise=c("noise",70,50,"参考答案\n第一篇 其他内容\n01~05：AAAAA");
        assertEquals(List.of(a,b),EvidenceFocus.close(topic(),List.of(a),List.of(a,b,noise)).orElseThrow());
    }
    @Test void missingFeatureExplanationIncompleteOptionsAndExplicitKeyRequestKeepOrdinaryRecall(){
        var a=theory();var b=options();
        assertTrue(EvidenceFocus.close(topic(),List.of(a),List.of(a)).isEmpty());
        b.setContent("B.第二项\n3.下一题\nC.第三项\nD.第四项");assertTrue(EvidenceFocus.close(topic(),List.of(a),List.of(a,b)).isEmpty());
        b=options();assertTrue(EvidenceFocus.close(topic()+"请按参考答案表核对",List.of(a),List.of(a,b)).isEmpty());
        a.setContent("知识点2 系统\n2.哪项错误？\nA.甲 B.乙 C.丙 D.丁");assertTrue(EvidenceFocus.close(topic(),List.of(a),List.of(a)).isEmpty());
    }
    @Test void aCompleteSinglePageQuestionNeedsNoNeighbor(){
        var a=c("stem",8,5,"基本特征：可验证性\n2.哪项错误？\nA.甲 B.乙 C.丙 D.丁");
        assertEquals(List.of(a),EvidenceFocus.close(topic(),List.of(a),List.of(a,c("noise",20,10,"无关正文"))).orElseThrow());
    }
    @Test void chapterRequiresCorrectKeyAndCompleteOptionsBeforePruning(){
        var a=c("stem",8,5,"7.哪项正确？\nA.甲 B.乙 C.丙 D.丁");
        var key=c("key",90,80,"参考答案\n第一篇 其他\n06~10：AAAAA\n第二篇 本章\n06~10：BCDAB\n第三篇 其他\n06~10：DDDDD");
        String q="第二篇第7题按答案表应选什么，是否有解析？";
        assertEquals(List.of(a,key),EvidenceFocus.close(q,List.of(a,key),List.of(a,key,c("noise",50,30,"别题"))).orElseThrow());
        assertTrue(EvidenceFocus.hint(q,List.of(a,key)).contains("本题字母为C"));
        key.setContent("第一篇 其他\n06~10：BCDAB");assertTrue(EvidenceFocus.close(q,List.of(a,key),List.of(a,key)).isEmpty());
        assertTrue(EvidenceFocus.hint(q,List.of(a,key)).contains("没有唯一核对到"));
    }
    @Test void malformedOrConflictingAnswerRangesCannotBecomeVerifiedKeys(){
        var a=c("stem",1,1,"7.题干\nA.甲 B.乙 C.丙 D.丁");
        for(String text:List.of("第二篇 答案\n06~10：AB","第二篇 答案\n06~10：ABCDD\n06~10：AAAAA","第二篇 答案\n01~05：AAAAA")){
            var key=c("key",90,80,text);assertTrue(EvidenceFocus.close("第二篇第7题",List.of(a,key),List.of(a,key)).isEmpty());
        }
    }
    @Test void extraTasksAmbiguousStemsAndOtherVersionsNeverCloseTheEvidenceSet(){
        var a=theory();var b=options();
        assertTrue(EvidenceFocus.close(topic()+"以及解释另一知识点",List.of(a),List.of(a,b)).isEmpty());
        var duplicate=c("duplicate",20,15,a.getContent());assertTrue(EvidenceFocus.close(topic(),List.of(a,duplicate),List.of(a,b,duplicate)).isEmpty());
        b.setDocumentId("v2");assertTrue(EvidenceFocus.close(topic(),List.of(a),List.of(a,b)).isEmpty());
        b=options();b.setUserId("other");assertTrue(EvidenceFocus.close(topic(),List.of(a),List.of(a,b)).isEmpty());
    }
    @Test void inferenceHintNeverPromotesAnotherChaptersLetterIntoTheBooksAnswer(){
        var a=theory();var b=options();var wrong=c("key",90,80,"第一篇 答案\n01~05：AAAAA");
        String hint=EvidenceFocus.hint(topic(),List.of(a,b,wrong));assertTrue(hint.contains("根据讲解判断"));assertTrue(hint.contains("不能称本题原书答案已给出"));assertFalse(hint.contains("本题字母为A"));assertTrue(hint.contains("不等于整份书没有答案"));
    }
    @Test void arbitraryQuestionAndUnanchoredCandidatesDoNotTriggerPruning(){
        var a=theory();assertTrue(EvidenceFocus.close("概括系统原理",List.of(a),List.of(a,options())).isEmpty());assertTrue(EvidenceFocus.close(topic(),List.of(),List.of(a,options())).isEmpty());
    }
    @Test void aPartialExerciseCannotClaimTheWholeBookHasNoAnswerKey(){
        String raw="根据讲解应选D[1][2]。资料未给出该题答案表或逐项解析，以上为推导。";
        var r=EvidenceFocus.boundAbsence(topic(),List.of(theory(),options()),raw);
        assertEquals("根据讲解应选D[1][2]。本轮检索尚未核实该题答案表或逐项解析，以上为推导。",r.answer());
        assertTrue(r.audit().containsKey("inputAnswerSha256"));assertEquals(r.answer(),EvidenceFocus.boundAbsence(topic(),List.of(theory(),options()),r.answer()).answer());
    }
    @Test void absenceBoundaryDoesNotRewriteQuotesCodeNegationsOrAnAlreadyVerifiedKey(){
        for(String raw:List.of("不能说资料未给出该题答案表。","有人声称资料未给出该题答案表。","“资料未给出该题答案表”","'资料未给出该题答案表'","`资料未给出该题答案表`","> 资料未给出该题答案表","```\n资料未给出该题答案表\n```","本轮检索尚未核实该题答案表。","本轮检索到的资料未给出该题答案表。"))assertEquals(raw,EvidenceFocus.boundAbsence(topic(),List.of(theory(),options()),raw).answer());
        String raw="资料未给出该题答案表。";var key=c("key",90,80,"第二篇 答案\n06~10：AAAAA");
        assertEquals(raw,EvidenceFocus.boundAbsence("第二篇第7题",List.of(key),raw).answer());
        assertEquals(raw,EvidenceFocus.boundAbsence("概括全文",List.of(theory()),raw).answer());
    }
}
