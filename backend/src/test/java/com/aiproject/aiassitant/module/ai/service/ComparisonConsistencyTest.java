package com.aiproject.aiassitant.module.ai.service;

import com.aiproject.aiassitant.module.knowledge.service.ComparisonEvidence;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ComparisonConsistencyTest {
    final ComparisonEvidence.Plan plan=new ComparisonEvidence.Plan(List.of(new ComparisonEvidence.Participant("a","source-a.md","query"),new ComparisonEvidence.Participant("b","source-b.md","query")),null);
    boolean conflict(String text){return Boolean.TRUE.equals(ComparisonConsistency.inspect(plan,text).get("explicitScopeConflict"));}
    @Test void contradictoryGlobalScopeClaimsAreFlaggedWithoutRewritingTheAnswer(){
        String answer="两份报告按同一统计口径给出了不同结果。另需注意，两份报告的统计口径表述不完全相同。";
        assertTrue(conflict(answer));assertTrue(ComparisonConsistency.warning(ComparisonConsistency.inspect(plan,answer)).contains("尚待核对"));
        assertEquals("两份报告按同一统计口径给出了不同结果。另需注意，两份报告的统计口径表述不完全相同。",answer);
        assertTrue(conflict("双方采用相同口径。双方口径不一致。"));
    }
    @Test void differingNumbersAloneDoNotProveAScopeContradiction(){
        for(String text:List.of("两份文件对同一筛选口径给出的结果不同。", "双方采用相同的统计口径，人数相差两人。", "两份资料的统计口径不完全相同，以下仅比较原文数值。"))assertFalse(conflict(text),text);
    }
    @Test void negatedAssumptionsQuestionsAndQualifiedConclusionsAreNotPositiveScopeClaims(){
        for(String text:List.of("两份资料并非同一统计口径，双方口径不同。", "不能认为两份文件按同一筛选口径统计。两份文件的口径不同。", "两份文件是否采用相同口径？两份文件的统计口径不一致。", "两份文件未必采用同一口径。双方口径不相同。"))assertFalse(conflict(text),text);
    }
    @Test void quotesBlockquotesAndCodeAreNotTheAssistantsScopeAssertions(){
        for(String quote:List.of("示例：“两份文件对同一筛选口径统计”。", "`两份文件对同一筛选口径统计`", "> 两份文件对同一筛选口径统计\n", "```text\n两份文件对同一筛选口径统计\n```\n"))assertFalse(conflict(quote+"两份文件的筛选口径不同。"),quote);
    }
    @Test void nonComparisonAndMissingScopeClaimsAreNotSemanticallyCertified(){
        assertTrue(ComparisonConsistency.inspect(ComparisonEvidence.none(),"数字正确").isEmpty());
        var result=ComparisonConsistency.inspect(plan,"我不知道两份文件的条件是否相同。");
        assertEquals(false,result.get("explicitScopeConflict"));assertEquals("",ComparisonConsistency.warning(result));
        assertTrue(result.get("kind").toString().contains("not_semantic_verification"));
    }
}
