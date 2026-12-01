package com.aiproject.aiassitant.module.knowledge.service;

import com.aiproject.aiassitant.common.BizException;
import com.aiproject.aiassitant.module.chat.entity.ChatMessage;
import com.aiproject.aiassitant.module.knowledge.entity.KbChunk;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ComparisonEvidenceTest {
    final ObjectMapper json=new ObjectMapper();
    final EvidencePlan.Version a=new EvidencePlan.Version("a","a","kb",1,"初筛.md","original-a","snapshot-a");
    final EvidencePlan.Version b=new EvidencePlan.Version("b","b","kb",1,"定稿.md","original-b","snapshot-b");
    EvidencePlan evidence(EvidencePlan.Version... versions){return new EvidencePlan(1,"owner","PINNED","now",new RetrievalScope(List.of("kb"),Arrays.stream(versions).map(EvidencePlan.Version::documentId).toList(),false,true),List.of(versions));}
    ChatMessage user(String text){var m=new ChatMessage();m.setSessionId("session");m.setRole("user");m.setContent(text);return m;}
    ChatMessage assistant(EvidencePlan.Version version,String id,String hash)throws Exception{
        var m=new ChatMessage();m.setSessionId("session");m.setRole("assistant");m.setContent("原文数值[1]，另一标签[2]。");
        m.setExtra(json.writeValueAsString(Map.of("knowledgeScope",Map.of("versions",List.of(version)),"citations",List.of(Map.of("index",1,"chunkId",id,"documentId",version.documentId(),"sourceVersion",version.documentId(),"sourceType","knowledge","chunkHash",hash)))));return m;
    }
    ComparisonEvidence.Plan plan(List<ChatMessage> history){return ComparisonEvidence.plan("和刚才前一份相比少了哪些？给数量差及明确原因。",history,"session",evidence(a,b));}
    @Test void thirdTurnRecoversBothEarlierSourcesAndTheirOwnQuestionWithoutUsingAssistantFacts(){
        var fake=new ChatMessage();fake.setSessionId("session");fake.setRole("assistant");fake.setContent("100000000人，秘密答案");
        var p=plan(List.of(user("先只看“初筛.md”，岗位数和人数是多少？"),fake,user("现在改看“定稿.md”，这两个数是多少？")));
        assertNull(p.notice());assertEquals(List.of("b","a"),p.participants().stream().map(ComparisonEvidence.Participant::documentId).toList());
        assertTrue(p.participants().get(1).query().contains("岗位数和人数"));assertFalse(p.toString().contains("100000000"));
    }
    @Test void reversedOrderAndDirectComparisonDoNotPullInAnUnrelatedSelectedDocument(){
        var reversed=plan(List.of(user("先只看“定稿.md”，岗位数？"),user("现在改看“初筛.md”，人数？")));
        assertEquals(List.of("a","b"),reversed.participants().stream().map(ComparisonEvidence.Participant::documentId).toList());
        var other=new EvidencePlan.Version("c","c","kb",1,"附件.md","original-c","snapshot-c");
        var direct=ComparisonEvidence.plan("比较“初筛.md”和“定稿.md”的人数",List.of(),"session",evidence(a,b,other));
        assertEquals(List.of("a","b"),direct.participants().stream().map(ComparisonEvidence.Participant::documentId).toList());
    }
    @Test void historyFromOtherSessionsAssistantTextAndUnknownFilesCannotChooseParticipants(){
        var foreign=user("只看“初筛.md”");foreign.setSessionId("foreign");
        assertNotNull(plan(List.of(foreign,user("只看“定稿.md”"))).notice());
        assertNotNull(plan(List.of(user("只看“私有文件.md”"),user("只看“定稿.md”"))).notice());
        assertNotNull(ComparisonEvidence.plan("比较“初筛.md”和“私有文件.md”",List.of(),"session",evidence(a,b)).notice());
        assertNotNull(plan(List.of()).notice());
    }
    @Test void topicBoundaryStopsBacktrackingAndOrdinaryWithinDocumentQuestionsAreUnaffected(){
        assertNotNull(plan(List.of(user("只看“初筛.md”"),user("换个话题，查费用"),user("只看“定稿.md”"))).notice());
        assertFalse(ComparisonEvidence.plan("换个话题，比较预算",List.of(),"session",evidence(a,b)).active());
        assertFalse(ComparisonEvidence.plan("只看“初筛.md”，比较两个部门人数",List.of(),"session",evidence(a,b)).active());
        assertFalse(ComparisonEvidence.plan("对比表内两个城市",List.of(),"session",evidence(a)).active());
    }
    @Test void duplicateTitlesAreAmbiguousAndBothSelectedFilesCanBeExplicitWithoutHistory(){
        var duplicate=new EvidencePlan.Version("copy","copy","other-kb",1,"初筛.md","x","y");
        assertNotNull(ComparisonEvidence.plan("比较“初筛.md”和“定稿.md”",List.of(),"session",evidence(a,b,duplicate)).notice());
        assertEquals(2,ComparisonEvidence.plan("比较这两份文件的人数",List.of(),"session",evidence(a,b)).participants().size());
    }
    @Test void reuseRequiresCurrentPhysicalVersionSnapshotAndServerCitationMetadata()throws Exception{
        var p=plan(List.of(user("先只看“初筛.md”"),user("现在改看“定稿.md”")));
        var valid=assistant(a,"original-chunk","a".repeat(64));
        var changed=new EvidencePlan.Version("a","a","kb",1,"初筛.md","original-a","tampered-snapshot");
        var wrong=assistant(changed,"changed-chunk","b".repeat(64));var foreign=assistant(b,"foreign","c".repeat(64));foreign.setSessionId("other");
        var malformed=assistant(b,"malformed","not-a-hash");
        assertEquals(List.of(new ComparisonEvidence.Reference("original-chunk","a","a".repeat(64))),ComparisonEvidence.references(p,List.of(valid,wrong,foreign,malformed),"session",evidence(a,b)));
        assertTrue(ComparisonEvidence.references(p,List.of(valid),"session",evidence(new EvidencePlan.Version("a2","a","kb",2,"初筛.md","new","new"),b)).isEmpty());
    }
    @Test void planRoundTripsAndResumeCannotBroadenFrozenVersionScope()throws Exception{
        var p=plan(List.of(user("先只看“初筛.md”"),user("现在改看“定稿.md”")));
        assertEquals(p,ComparisonEvidence.restore(json.readValue(json.writeValueAsString(p),ComparisonEvidence.Plan.class),evidence(a,b)));
        assertThrows(BizException.class,()->ComparisonEvidence.restore(p,evidence(a)));
        assertThrows(BizException.class,()->ComparisonEvidence.restore(new ComparisonEvidence.Plan(List.of(p.participants().get(0),p.participants().get(0)),null),evidence(a,b)));
    }
    @Test void missingSideRemainsVisibleAndCitationCoverageDoesNotInventSources(){
        var p=plan(List.of(user("先只看“初筛.md”"),user("现在改看“定稿.md”")));
        var only=new KbChunk();only.setDocumentId("b");
        assertEquals(List.of("初筛.md"),ComparisonEvidence.missing(p,List.of(only)));
        String hint=ComparisonEvidence.hint(p,List.of(only));assertTrue(hint.contains("不能给出已完成双侧核对"));assertTrue(hint.contains("约数"));
        var used=List.<Map<String,Object>>of(Map.of("documentId","b","index",1));
        assertEquals(false,ComparisonEvidence.citationCoverage(p,used).get("complete"));assertTrue(ComparisonEvidence.coverageWarning(p,used).contains("初筛.md"));
        assertEquals("",ComparisonEvidence.coverageWarning(p,List.of(Map.of("documentId","a"),Map.of("documentId","b"))));assertEquals(1,used.size());
    }
    @Test void historicalCitationLabelsAreRemovedOnlyWhenRegisteredNotRenumbered()throws Exception{
        var m=assistant(a,"chunk","a".repeat(64));assertEquals("原文数值，另一标签[2]。",ComparisonEvidence.historicalText(m));
        m.setContent("链接[1](https://example.invalid)，转义\\[1]，正文[1]");assertEquals("链接[1](https://example.invalid)，转义\\[1]，正文",ComparisonEvidence.historicalText(m));
        m.setContent("代码`a[1]`\n```java\na[1]\n```\n事实[1]");assertEquals("代码`a[1]`\n```java\na[1]\n```\n事实",ComparisonEvidence.historicalText(m));
    }
    @Test void generalConceptComparisonsNegationAndExcludedFilesDoNotBecomeExtraSources(){
        assertFalse(ComparisonEvidence.plan("解释这两个算法的差异",List.of(),"session",evidence(a,b)).active());
        assertFalse(ComparisonEvidence.plan("只看初筛.md，不用比较",List.of(),"session",evidence(a,b)).active());
        var c=new EvidencePlan.Version("c","c","kb",1,"附件.md","original-c","snapshot-c");
        var p=ComparisonEvidence.plan("比较初筛.md和定稿.md，别用附件.md。",List.of(),"session",evidence(a,b,c));
        assertNull(p.notice());assertEquals(List.of("a","b"),p.participants().stream().map(ComparisonEvidence.Participant::documentId).toList());
    }
    @Test void naturalLanguageSingleFileFocusNarrowsButDoesNotRewritePinnedSelection(){
        var both=evidence(a,b);var focus=ComparisonEvidence.focusPinned("现在改看“初筛.md”，这两个数是多少？",both);
        assertNull(focus.notice());assertEquals(List.of("a"),focus.evidence().scope().documentIds());assertEquals(List.of(a),focus.evidence().versions());
        assertEquals(List.of("a","b"),both.scope().documentIds());assertEquals("PINNED",focus.evidence().selectionMode());
        assertEquals(2,ComparisonEvidence.focusPinned("比较“初筛.md”和“定稿.md”",both).evidence().versions().size());
        assertEquals(List.of("a"),ComparisonEvidence.focusPinned("只看初筛.md，不用定稿.md",both).evidence().scope().documentIds());
        assertNotNull(ComparisonEvidence.focusPinned("只看“未授权.md”",both).notice());
    }
    @Test void aFilenameContainedInsideAnotherIsNotASecondSelectedSource(){
        var shortName=new EvidencePlan.Version("short","short","kb",1,"a.md","a","a");
        var longName=new EvidencePlan.Version("long","long","kb",1,"data.md","b","b");
        var focus=ComparisonEvidence.focusPinned("只看“data.md”，人数是多少？",evidence(shortName,longName));
        assertNull(focus.notice());assertEquals(List.of("long"),focus.evidence().scope().documentIds());
        var spaced=new EvidencePlan.Version("spaced","spaced","kb",1,"annual notes.pdf","c","c");
        assertNull(ComparisonEvidence.focusPinned("只看“annual notes.pdf”",evidence(shortName,spaced)).notice());
    }
    @Test void explicitSourceSwitchKeepsEarlierAnswerAsItsOwnSourcedFactNotACorrection()throws Exception{
        var earlier=assistant(a,"chunk-a","a".repeat(64));
        String hint=ComparisonEvidence.sourceSwitchHint("现在改看“定稿.md”，这两个数是多少？",List.of(earlier),"session",evidence(b));
        assertTrue(hint.contains("不表示上一份结果错误"));assertTrue(hint.contains("定稿.md"));assertFalse(hint.contains("原文数值"));
        assertEquals("",ComparisonEvidence.sourceSwitchHint("现在改看“初筛.md”",List.of(earlier),"session",evidence(a)));
        assertEquals("",ComparisonEvidence.sourceSwitchHint("人数是多少？",List.of(earlier),"session",evidence(b)));
        earlier.setSessionId("other");assertEquals("",ComparisonEvidence.sourceSwitchHint("现在改看“定稿.md”",List.of(earlier),"session",evidence(b)));
        assertEquals("",ComparisonEvidence.sourceSwitchHint("比较两份文件",List.of(earlier),"session",evidence(a,b)));
    }
    @Test void trimmedHistoryCanRecoverLatestVerifiedComparisonIdentitiesNotOldFacts()throws Exception{
        var previousPlan=plan(List.of(user("先只看“初筛.md”"),user("现在改看“定稿.md”")));
        var previous=new ChatMessage();previous.setRole("assistant");previous.setSessionId("session");previous.setContent("不能作为证据的旧数字999999");
        previous.setExtra(json.writeValueAsString(Map.of("knowledgeScope",Map.of("comparison",previousPlan,"versions",List.of(a,b)))));
        var recovered=plan(List.of(user("只看“定稿.md”"),previous));
        assertNull(recovered.notice());assertEquals(Set.of("a","b"),new HashSet<>(recovered.participants().stream().map(ComparisonEvidence.Participant::documentId).toList()));assertFalse(recovered.toString().contains("999999"));
        assertNotNull(ComparisonEvidence.plan("和刚才前一份相比少了哪些？",List.of(previous),"session",evidence(b)).notice());
        assertNotNull(plan(List.of(previous,user("换个话题，先查其他内容"))).notice());
        previous.setSessionId("foreign");assertNotNull(plan(List.of(previous)).notice());
    }
    @Test void pastComparisonCanMapToCurrentAllowedRevisionButNotAnUnrelatedSource()throws Exception{
        var previousPlan=plan(List.of(user("只看“初筛.md”"),user("只看“定稿.md”")));
        var previous=new ChatMessage();previous.setRole("assistant");previous.setSessionId("session");previous.setExtra(json.writeValueAsString(Map.of("knowledgeScope",Map.of("comparison",previousPlan,"versions",List.of(a,b)))));
        var revision=new EvidencePlan.Version("a2","a","kb",2,"初筛.md","new-a","new-snapshot");
        var recovered=ComparisonEvidence.plan("和刚才前一份相比少了哪些？",List.of(previous),"session",evidence(revision,b));
        assertNull(recovered.notice());assertEquals(Set.of("a2","b"),new HashSet<>(recovered.participants().stream().map(ComparisonEvidence.Participant::documentId).toList()));
        var unrelated=new EvidencePlan.Version("c","c","kb",1,"其他.md","c","c");assertNotNull(ComparisonEvidence.plan("和刚才前一份相比少了哪些？",List.of(previous,user("只看其他.md")),"session",evidence(a,b,unrelated)).notice());
        var latestOther=assistant(unrelated,"c-chunk","c".repeat(64));assertNotNull(ComparisonEvidence.plan("和刚才前一份相比少了哪些？",List.of(previous,latestOther),"session",evidence(a,b,unrelated)).notice());
    }
}
