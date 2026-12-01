package com.aiproject.aiassitant.module.knowledge.service;

import com.aiproject.aiassitant.module.chat.entity.*;
import com.aiproject.aiassitant.module.chat.mapper.ChatSessionMapper;
import com.aiproject.aiassitant.module.knowledge.entity.*;
import com.aiproject.aiassitant.module.knowledge.mapper.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class ComparisonRoutingTest {
    @BeforeAll static void tables(){com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(new org.apache.ibatis.builder.MapperBuilderAssistant(new com.baomidou.mybatisplus.core.MybatisConfiguration(),"comparison-routing"),ChatSession.class);}
    HybridSearchService search;KnowledgeRoutingService router;ChatSession session;EvidencePlan plan;
    KbChunk chunk(String id,String doc,String owner){var c=new KbChunk();c.setId(id);c.setDocumentId(doc);c.setUserId(owner);c.setCollectionId("kb");c.setContent("summary "+doc);return c;}
    ChatMessage user(String text){var m=new ChatMessage();m.setRole("user");m.setSessionId("session");m.setContent(text);return m;}
    List<ChatMessage> history(){return List.of(user("只看“初筛.md”，岗位数和人数？"),user("现在改看“定稿.md”，这两个数是多少？"));}
    @BeforeEach void setup(){
        search=mock(HybridSearchService.class);var catalogs=mock(KnowledgeCatalogService.class);var resolver=mock(VersionScopeResolver.class);
        var docs=mock(KbDocumentMapper.class);session=new ChatSession();session.setId("session");session.setUserId("owner");session.setKnowledgeMode("SELECTED");
        session.setKnowledgeSelectionJson("{\"versionSelection\":{\"mode\":\"PINNED\",\"versionIds\":[\"a\",\"b\"]}}");
        plan=new EvidencePlan(1,"owner","PINNED","now",new RetrievalScope(List.of("kb"),List.of("a","b"),false,true),List.of(
                new EvidencePlan.Version("a","a","kb",1,"初筛.md","h-a","s-a"),new EvidencePlan.Version("b","b","kb",1,"定稿.md","h-b","s-b")));
        when(catalogs.get("owner")).thenReturn(new KnowledgeCatalogService.Catalog(Map.of(),List.of()));when(resolver.resolve(anyString(),any(),any())).thenReturn(plan);when(resolver.restore("owner",plan)).thenReturn(plan);
        when(search.reuseEvidence(anyString(),any(),anyList(),any())).thenReturn(List.of());when(search.lexical(anyString(),anyString(),any(),anyInt(),any())).thenReturn(List.of());when(search.searchScoped(anyString(),anyString(),any(),anyInt(),any(),any())).thenReturn(List.of());
        router=new KnowledgeRoutingService(catalogs,search,new KnowledgeIndexVersion(),mock(KbCollectionMapper.class),docs,mock(ChatSessionMapper.class),new ObjectMapper(),resolver);
    }
    @Test void completeReusableSidesAvoidAllRemoteRetrievalAndKeepCurrentScope(){
        when(search.reuseEvidence(anyString(),any(),anyList(),any())).thenReturn(List.of(chunk("a1","a","owner"),chunk("b1","b","owner")));
        var turn=router.prepare(session,"owner","和刚才前一份相比少了哪些？",history());
        assertEquals(Set.of("a","b"),new HashSet<>(turn.chunks.stream().map(KbChunk::getDocumentId).toList()));assertEquals(plan.scope(),turn.scope);
        verify(search,never()).searchScoped(anyString(),anyString(),any(),anyInt(),any(),any());verify(search,times(2)).lexical(anyString(),eq("owner"),any(),eq(1),any());assertEquals(turn.chunks,router.toolSearch(turn,turn.query,6));
    }
    @Test void onlyMissingSideGetsFocusedRetrievalWithoutGlobalTopK(){
        when(search.reuseEvidence(anyString(),any(),anyList(),any())).thenReturn(List.of(chunk("b1","b","owner")));
        when(search.searchScoped(anyString(),eq("owner"),eq(new RetrievalScope(List.of(),List.of("a"),false,true)),eq(2),any(),isNull())).thenReturn(List.of(chunk("a1","a","owner")));
        var turn=router.prepare(session,"owner","和刚才前一份相比少了哪些？",history());
        assertEquals(2,turn.chunks.size());verify(search,times(1)).searchScoped(contains("岗位数和人数"),eq("owner"),eq(new RetrievalScope(List.of(),List.of("a"),false,true)),eq(2),any(),isNull());
        assertTrue(ComparisonEvidence.missing(turn.comparison,turn.chunks).isEmpty());
    }
    @Test void failedSideIsReportedAndForeignOrOtherVersionRowsDoNotCountAsCoverage(){
        when(search.reuseEvidence(anyString(),any(),anyList(),any())).thenReturn(List.of(chunk("b1","b","owner"),chunk("foreign","a","other"),chunk("new","a2","owner")));
        var turn=router.prepare(session,"owner","和刚才前一份相比少了哪些？",history());
        assertEquals(List.of("初筛.md"),turn.view().get("missingComparisonSources"));assertEquals(List.of("b"),turn.chunks.stream().map(KbChunk::getDocumentId).toList());
        assertTrue(ComparisonEvidence.hint(turn.comparison,turn.chunks).contains("不能给出已完成双侧核对"));
    }
    @Test void resumeUsesPersistedComparisonEvenWhenHistoryIsGone(){
        var saved=ComparisonEvidence.plan("和刚才前一份相比少了哪些？",history(),"session",plan);
        when(search.searchScoped(anyString(),eq("owner"),any(),eq(2),any(),isNull())).thenAnswer(call->{RetrievalScope scope=call.getArgument(2);return List.of(chunk("result-"+scope.documentIds().get(0),scope.documentIds().get(0),"owner"));});
        var turn=router.prepare(session,"owner","和刚才前一份相比少了哪些？",List.of(),plan,saved);
        assertEquals(saved,turn.comparison);assertEquals(2,turn.chunks.size());assertEquals(plan.scope(),turn.scope);
    }
    @Test void ambiguousComparisonDoesNotSpendEmbeddingOrPretendSingleSideIsComplete(){
        var turn=router.prepare(session,"owner","和刚才前一份相比少了哪些？",List.of());
        assertNotNull(turn.notice);assertTrue(turn.chunks.isEmpty());verifyNoInteractions(search);
    }
    @Test void twoPinnedFilesCanBeFocusedSeparatelyThenComparedWithoutLosingEitherPreference(){
        String saved=session.getKnowledgeSelectionJson();
        var first=router.prepare(session,"owner","先只看“定稿.md”，人数是多少？",List.of());
        assertEquals(List.of("b"),first.evidencePlan.scope().documentIds());assertEquals(1,first.evidencePlan.versions().size());
        var second=router.prepare(session,"owner","现在改看“初筛.md”，这两个数是多少？",List.of(user("先只看“定稿.md”，人数是多少？")));
        assertEquals(List.of("a"),second.evidencePlan.scope().documentIds());assertEquals(saved,session.getKnowledgeSelectionJson());
        var comparison=router.prepare(session,"owner","和刚才前一份相比少了哪些？",history());assertEquals(Set.of("a","b"),new HashSet<>(comparison.comparison.participants().stream().map(ComparisonEvidence.Participant::documentId).toList()));
        verify(search).searchScoped(anyString(),eq("owner"),eq(new RetrievalScope(List.of("kb"),List.of("b"),false,true)),anyInt(),any(),isNull());
        verify(search).searchScoped(anyString(),eq("owner"),eq(new RetrievalScope(List.of("kb"),List.of("a"),false,true)),anyInt(),any(),isNull());
    }
    @Test void filenameOutsidePinnedSelectionDoesNotFallBackToOtherSelectedFiles(){
        var turn=router.prepare(session,"owner","只看“未授权.md”，人数是多少？",List.of());
        assertNotNull(turn.notice);assertTrue(turn.chunks.isEmpty());verifyNoInteractions(search);
    }
    @Test void conditionVerificationSearchesBothPinnedSourcesEvenWithoutTheWordCompare(){
        when(search.focusedEvidence(any(),eq("owner"),any(),eq(2),any())).thenAnswer(call->{RetrievalScope scope=call.getArgument(2);return List.of(chunk("header-"+scope.documentIds().get(0),scope.documentIds().get(0),"owner"));});
        var turn=router.prepare(session,"owner","两份报告的条件是否完全相同？请对照各自条件。",List.of());
        assertEquals(Set.of("a","b"),new HashSet<>(turn.chunks.stream().map(KbChunk::getDocumentId).toList()));assertEquals(2,turn.comparison.participants().size());
        verify(search,never()).searchScoped(anyString(),anyString(),any(),anyInt(),any(),any());
    }
    @Test void aSwitchWithEllipticalFieldsKeepsItsHeaderAndOtherSemanticEvidence(){
        when(search.focusedEvidence(any(),eq("owner"),any(),anyInt(),any())).thenReturn(List.of(chunk("header","a","owner")));
        when(search.searchScoped(anyString(),eq("owner"),any(),anyInt(),any(),isNull())).thenReturn(List.of(chunk("detail","a","owner")));
        var turn=router.prepare(session,"owner","改看初筛.md，回答它的这两个数。",List.of(user("先只看定稿.md，岗位总数和计划招录人数？")));
        assertTrue(turn.requestedFields.summary());assertTrue(turn.query.contains("汇总数量"));assertFalse(turn.query.contains("定稿.md"));
        assertEquals(List.of("header","detail"),turn.chunks.stream().map(KbChunk::getId).toList());assertEquals(List.of("a"),turn.scope.documentIds());
    }
    @Test void returnToFirstNarrowsWithoutMutatingSavedSelectionAndMissingIdentityDoesNotGuess(){
        String selected=session.getKnowledgeSelectionJson();
        var t=router.prepare(session,"owner","回到第一份，引用原文，这里不需要比较。",List.of(user("先只看定稿.md，人数？"),user("改看初筛.md，人数？")));
        assertEquals(List.of("b"),t.scope.documentIds());assertEquals(selected,session.getKnowledgeSelectionJson());
        var unknown=router.prepare(session,"owner","回到第一份，人数？",List.of());assertNotNull(unknown.notice);assertTrue(unknown.chunks.isEmpty());
    }
}
