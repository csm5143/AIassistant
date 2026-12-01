package com.aiproject.aiassitant.module.knowledge.service;
import com.aiproject.aiassitant.module.knowledge.entity.KbChunk;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class ComparisonConditionsTest {
    KnowledgeRoutingService.Turn turn(String a,String b){
        var t=new KnowledgeRoutingService.Turn();t.user="owner";t.scope=new RetrievalScope(List.of("c"),List.of("a","b"),false,true);
        t.evidencePlan=new EvidencePlan(1,"owner","PINNED","now",t.scope,List.of(new EvidencePlan.Version("a","a","c",1,"a.md","a".repeat(64),"b".repeat(64)),new EvidencePlan.Version("b","b","c",1,"b.md","c".repeat(64),"d".repeat(64))));
        t.comparison=new ComparisonEvidence.Plan(List.of(new ComparisonEvidence.Participant("a","a.md","条件"),new ComparisonEvidence.Participant("b","b.md","条件")),null);
        var ca=new KbChunk();ca.setId("a1");ca.setDocumentId("a");ca.setUserId("owner");ca.setCollectionId("c");ca.setContent(a);
        var cb=new KbChunk();cb.setId("b1");cb.setDocumentId("b");cb.setUserId("owner");cb.setCollectionId("c");cb.setContent(b);t.chunks=List.of(ca,cb);return t;
    }
    List<ComparisonConditions.Assessment> fields(KnowledgeRoutingService.Turn t){return (List<ComparisonConditions.Assessment>)ComparisonConditions.inspect(t).get("fields");}
    @Test void omittedFieldAndCompatibleOrDifferentWordingRemainUnknown(){
        assertEquals("UNKNOWN",fields(turn("性别要求：仅限男性","学历要求：仅限本科")).get(0).state());
        assertEquals("UNKNOWN",fields(turn("性别要求：仅限男性","性别要求：不限")).get(0).state());
        assertEquals("UNKNOWN",fields(turn("地区要求：江西","地区要求：福建")).get(0).state());
    }
    @Test void sameExplicitFieldDoesNotProveOverallScopeEquivalence(){var t=turn("性别要求：不限","性别要求：不限");assertEquals("EXPLICIT_TEXT_MATCH",fields(t).get(0).state());assertEquals("UNKNOWN",ComparisonConditions.inspect(t).get("overallScope"));}
    @Test void onlyRecognizedDisjointExclusiveCriteriaAreConflicts(){
        assertEquals("EXPLICIT_CONFLICT",fields(turn("性别要求：仅限男性","性别要求：仅限女性")).get(0).state());
        assertEquals("EXPLICIT_CONFLICT",fields(turn("学历要求：仅限本科","学历要求：仅限硕士")).get(0).state());
        assertEquals("UNKNOWN",fields(turn("学历要求：本科及以上","学历要求：硕士及以上")).get(0).state());
    }
    @Test void applicantProfilesHypothesesAndAmbiguousDuplicateValuesAreNotRules(){
        assertTrue(fields(turn("报考人条件：性别要求：仅限男性","性别要求：仅限女性")).stream().allMatch(x->x.state().equals("UNKNOWN")));
        assertTrue(fields(turn("假设性别要求：仅限男性","性别要求：仅限女性")).stream().allMatch(x->x.state().equals("UNKNOWN")));
        assertTrue(fields(turn("性别要求：仅限男性\n性别要求：不限","性别要求：仅限女性")).stream().allMatch(x->x.state().equals("UNKNOWN")));
    }
    @Test void ownerAndScopeViolationsCannotBecomeComparisonEvidence(){var t=turn("性别要求：仅限男性","性别要求：仅限女性");t.chunks.get(0).setUserId("other");assertEquals("UNKNOWN",fields(t).get(0).state());}
    @Test void guidanceSeparatesExplicitListsFromActualRulesAndUserIdentity(){String h=ComparisonConditions.hint(ComparisonConditions.inspect(turn("性别要求：不限","地区要求：江西")));assertTrue(h.contains("实际筛选条件不同"));assertTrue(h.contains("尚无法确认"));assertTrue(h.contains("报考人属性不是岗位要求"));assertTrue(h.contains("不是用户身份"));}
}
