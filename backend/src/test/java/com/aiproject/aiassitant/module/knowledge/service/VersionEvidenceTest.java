package com.aiproject.aiassitant.module.knowledge.service;

import com.aiproject.aiassitant.common.BizException;
import com.aiproject.aiassitant.module.knowledge.entity.*;
import com.aiproject.aiassitant.module.knowledge.mapper.*;
import com.aiproject.aiassitant.module.chat.entity.ChatSession;
import com.aiproject.aiassitant.module.chat.entity.ChatMessage;
import com.aiproject.aiassitant.module.chat.mapper.ChatSessionMapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class VersionEvidenceTest {
    KbDocumentMapper docs;KbDocumentSourceMapper sources;VersionScopeResolver resolver;
    KbDocument old,current;
    @BeforeAll static void tables(){var a=new MapperBuilderAssistant(new MybatisConfiguration(),"evidence-test");for(var c:List.of(KbDocument.class,KbDocumentSource.class,ChatSession.class,KbCollection.class,KbChunk.class))TableInfoHelper.initTableInfo(a,c);}
    @BeforeEach void setup(){
        docs=mock(KbDocumentMapper.class);sources=mock(KbDocumentSourceMapper.class);resolver=new VersionScopeResolver(docs,sources);
        old=document("v1",1,false);current=document("v2",2,true);
        when(docs.selectById("v1")).thenReturn(old);when(docs.selectById("v2")).thenReturn(current);
        when(docs.selectList(any())).thenReturn(List.of(current));
        when(sources.selectById(anyString())).thenAnswer(call->{var s=new KbDocumentSource();s.setDocumentId(call.getArgument(0));s.setContent("住宿上限"+(call.getArgument(0).equals("v1")?"300":"400"));s.setBlocksJson("[]");return s;});
        when(sources.snapshotHash(anyString())).thenAnswer(call->{var s=sources.selectById(call.<String>getArgument(0));return s==null?null:FolderPathService.digest((s.getContent()+"\u0000"+s.getBlocksJson()).getBytes(java.nio.charset.StandardCharsets.UTF_8));});
    }
    KbDocument document(String id,int number,boolean active){var d=new KbDocument();d.setId(id);d.setLogicalDocumentId("v1");d.setVersionNumber(number);d.setUserId("owner");d.setCollectionId("kb");d.setStatus("READY");d.setFilename("policy.txt");d.setActiveVersion(active);d.setContentHash("hash-"+id);return d;}
    VersionSelection pinned(String... ids){return new VersionSelection("PINNED",List.of(ids));}
    EvidencePlan pin(){return resolver.resolve("owner",RetrievalScope.all(),pinned("v1"));}
    @Test void historicalVersionIsResolvedWithoutAnyActiveVersionQuery(){var p=pin();assertEquals(List.of("v1"),p.scope().documentIds());assertTrue(p.scope().resolved());assertEquals(1,p.versions().get(0).versionNumber());assertNotNull(p.versions().get(0).snapshotHash());verify(docs,never()).selectList(any());}
    @Test void followActiveCapturesAnExplicitPhysicalVersion(){var p=resolver.resolve("owner",RetrievalScope.collection("kb"),VersionSelection.follow());assertEquals(List.of("v2"),p.scope().documentIds());assertTrue(p.scope().resolved());assertFalse(p.scope().disabled());}
    @Test void followActiveResolvesLogicalChainInsideSnapshot(){var p=resolver.resolve("owner",new RetrievalScope(List.of(),List.of("v1"),false),VersionSelection.follow());assertEquals(List.of("v2"),p.scope().documentIds());verify(docs).selectById("v1");}
    @Test void emptyResolvedScopeNeverMeansAllDocuments(){when(docs.selectList(any())).thenReturn(List.of());var p=resolver.resolve("owner",RetrievalScope.all(),VersionSelection.follow());assertTrue(p.scope().disabled());assertTrue(new RetrievalScope(List.of(),List.of(),false,true).disabled());}
    @Test void historicalSqlFailsClosedOnEmptyIdsAndUsesBoundParameters(){
        int checked=0;
        for(var method:KbChunkMapper.class.getMethods())if(method.getName().endsWith("Resolved")){
            var select=method.getAnnotation(org.apache.ibatis.annotations.Select.class);
            var sql=new org.apache.ibatis.scripting.xmltags.XMLLanguageDriver().createSqlSource(new MybatisConfiguration(),String.join(" ",select.value()),Map.class);
            var params=new HashMap<String,Object>();params.put("userId","owner");params.put("collections",List.of());params.put("documents",List.of());params.put("query","policy");params.put("captionPattern","^Table");params.put("limit",4);
            assertTrue(sql.getBoundSql(params).getSql().contains("AND 1=0"),method.getName());
            params.put("anchorPattern","卷一");params.put("questionPattern","^1[.]");params.put("answerPattern","01~05");
            params.put("documents",List.of("historical-id"));String bound=sql.getBoundSql(params).getSql();
            assertFalse(bound.contains("historical-id"));assertFalse(bound.contains("active_version=TRUE"));assertTrue(bound.contains("user_id=?"));assertTrue(bound.contains("status='READY'"));checked++;
        }
        assertEquals(7,checked);
    }
    @Test void disabledScopeDoesNotTouchTheDatabase(){assertTrue(resolver.resolve("owner",RetrievalScope.none(),pinned("v1")).scope().disabled());verifyNoInteractions(docs,sources);}
    @Test void activeSwitchDoesNotChangeAnExistingTaskPlan(){var p=resolver.resolve("owner",RetrievalScope.all(),VersionSelection.follow());current.setActiveVersion(false);old.setActiveVersion(true);assertSame(p,resolver.restore("owner",p));assertEquals(List.of("v2"),p.scope().documentIds());verify(docs,times(1)).selectList(any());}
    @ParameterizedTest @ValueSource(strings={"PENDING","PROCESSING","VECTORIZING","FAILED","VECTOR_FAILED"}) void unfinishedVersionsAreRejected(String status){old.setStatus(status);assertEquals(409,assertThrows(BizException.class,this::pin).getCode());}
    @Test void foreignVersionIsNotDisclosed(){old.setUserId("other");assertEquals(404,assertThrows(BizException.class,this::pin).getCode());verifyNoInteractions(sources);}
    @Test void missingVersionIsNotExpanded(){when(docs.selectById("v1")).thenReturn(null);assertEquals(404,assertThrows(BizException.class,this::pin).getCode());verify(docs,never()).selectList(any());}
    @Test void emptyPinnedSelectionIsInvalid(){assertThrows(BizException.class,()->resolver.resolve("owner",RetrievalScope.all(),pinned()));}
    @Test void duplicateVersionIsInvalid(){assertThrows(BizException.class,()->resolver.resolve("owner",RetrievalScope.all(),pinned("v1","v1")));}
    @Test void twoVersionsOfOneLogicalDocumentRequireComparison(){assertThrows(BizException.class,()->resolver.resolve("owner",RetrievalScope.all(),pinned("v1","v2")));}
    @Test void fixedVersionOutsideCollectionIsRejected(){assertThrows(BizException.class,()->resolver.resolve("owner",RetrievalScope.collection("other-kb"),pinned("v1")));}
    @Test void aLogicalDocumentSelectionCanPinItsOtherRevision(){assertEquals(List.of("v1"),resolver.resolve("owner",new RetrievalScope(List.of(),List.of("v2"),false),pinned("v1")).scope().documentIds());}
    @Test void unrelatedDocumentSelectionCannotPinAnotherChain(){var other=document("other",1,true);other.setLogicalDocumentId("other");when(docs.selectById("other")).thenReturn(other);assertThrows(BizException.class,()->resolver.resolve("owner",new RetrievalScope(List.of(),List.of("other"),false),pinned("v1")));}
    @Test void followActiveRejectsHiddenPinnedIds(){assertThrows(BizException.class,()->resolver.resolve("owner",RetrievalScope.all(),new VersionSelection("FOLLOW_ACTIVE",List.of("v1"))));}
    @ParameterizedTest @ValueSource(strings={"AUTO","LATEST","unknown"}) void unknownVersionModeIsInvalid(String mode){assertThrows(BizException.class,()->resolver.resolve("owner",RetrievalScope.all(),new VersionSelection(mode,List.of())));}
    @Test void deletedVersionCannotBeRestored(){var p=pin();when(docs.selectById("v1")).thenReturn(null);assertThrows(BizException.class,()->resolver.restore("owner",p));}
    @Test void changedOriginalHashCannotBeRestored(){var p=pin();old.setContentHash("tampered");assertThrows(BizException.class,()->resolver.restore("owner",p));}
    @Test void changedParsedSnapshotCannotBeRestored(){var p=pin();var changed=new KbDocumentSource();changed.setContent("住宿上限999");changed.setBlocksJson("[]");when(sources.selectById("v1")).thenReturn(changed);assertThrows(BizException.class,()->resolver.restore("owner",p));}
    @Test void changedSourceLocationsCannotBeRestored(){var p=pin();var changed=new KbDocumentSource();changed.setContent("住宿上限300");changed.setBlocksJson("[{\"page\":2}]");when(sources.selectById("v1")).thenReturn(changed);assertThrows(BizException.class,()->resolver.restore("owner",p));}
    @Test void foreignTaskPlanCannotBeRestored(){assertThrows(BizException.class,()->resolver.restore("other",pin()));}
    @Test void futurePlanFormatCannotBeSilentlyInterpreted(){var p=pin();assertThrows(BizException.class,()->resolver.restore("owner",new EvidencePlan(2,p.userId(),p.selectionMode(),p.resolvedAt(),p.scope(),p.versions())));}
    @Test void unresolvedClientScopeCannotBeRestored(){var p=pin();assertThrows(BizException.class,()->resolver.restore("owner",new EvidencePlan(1,p.userId(),p.selectionMode(),p.resolvedAt(),RetrievalScope.all(),p.versions())));}
    @Test void planScopeMustMatchVersionInventory(){var p=pin();assertThrows(BizException.class,()->resolver.restore("owner",new EvidencePlan(1,p.userId(),p.selectionMode(),p.resolvedAt(),new RetrievalScope(List.of(),List.of("v2"),false,true),p.versions())));}
    @Test void planRoundTripsThroughTheDurableJsonFormat()throws Exception{var json=new ObjectMapper();var p=pin();assertEquals(p,json.readValue(json.writeValueAsString(p),EvidencePlan.class));}
    @Test void historicalQueryWorksWhenActiveCatalogIsEmptyAndToolKeepsPlan(){
        var catalogs=mock(KnowledgeCatalogService.class);when(catalogs.get("owner")).thenReturn(new KnowledgeCatalogService.Catalog(Map.of(),List.of()));
        var search=mock(HybridSearchService.class);when(search.searchScoped(anyString(),anyString(),any(),anyInt(),any(),any())).thenReturn(List.of());
        var router=new KnowledgeRoutingService(catalogs,search,new KnowledgeIndexVersion(),mock(KbCollectionMapper.class),docs,mock(ChatSessionMapper.class),new ObjectMapper(),resolver);
        var session=new ChatSession();session.setId("session");session.setKnowledgeMode("SELECTED");session.setKnowledgeSelectionJson("{\"versionSelection\":{\"mode\":\"PINNED\",\"versionIds\":[\"v1\"]}}");
        var turn=router.prepare(session,"owner","住宿上限？",List.of());assertTrue(turn.attempted);assertEquals(List.of("v1"),turn.scope.documentIds());assertTrue(turn.label.contains("v1"));
        old.setActiveVersion(true);current.setActiveVersion(false);router.toolSearch(turn,"继续查适用条件",4);
        verify(search,times(2)).searchScoped(anyString(),eq("owner"),eq(turn.evidencePlan.scope()),anyInt(),any(),isNull());
    }
    @Test void pinnedEllipticalChallengeUsesPreviousUserTopicWithinTheSameFrozenVersion(){
        var catalogs=mock(KnowledgeCatalogService.class);when(catalogs.get("owner")).thenReturn(new KnowledgeCatalogService.Catalog(Map.of(),List.of()));
        var search=mock(HybridSearchService.class);when(search.searchScoped(anyString(),anyString(),any(),anyInt(),any(),any())).thenReturn(List.of());
        var router=new KnowledgeRoutingService(catalogs,search,new KnowledgeIndexVersion(),mock(KbCollectionMapper.class),docs,mock(ChatSessionMapper.class),new ObjectMapper(),resolver);
        var session=new ChatSession();session.setId("s");session.setKnowledgeMode("SELECTED");session.setKnowledgeSelectionJson("{\"versionSelection\":{\"mode\":\"PINNED\",\"versionIds\":[\"v1\"]}}");
        var user=new ChatMessage();user.setRole("user");user.setContent("国内普通城市每晚住宿报销上限是多少？");
        var assistant=new ChatMessage();assistant.setRole("assistant");assistant.setContent("旧回答并非本轮事实证据 9999");
        var turn=router.prepare(session,"owner","有人说400元，这次固定历史版要改吗？",List.of(user,assistant));
        assertTrue(turn.query.contains("住宿报销"));assertFalse(turn.query.contains("9999"));assertEquals(List.of("v1"),turn.evidencePlan.scope().documentIds());
        verify(search).searchScoped(eq(turn.query),eq("owner"),eq(turn.evidencePlan.scope()),anyInt(),any(),isNull());
        session.setKnowledgeRouteJson("{\"anchor\":\"有人说400元，这次固定历史版要改吗？\"}");
        var follow=new ChatMessage();follow.setRole("user");follow.setContent("有人说400元，这次固定历史版要改吗？");
        var again=router.prepare(session,"owner","那这次究竟按哪个数字？",List.of(user,assistant,follow));
        assertTrue(again.query.contains("住宿报销"));assertEquals(List.of("v1"),again.evidencePlan.scope().documentIds());
    }
    @Test void explicitTopicShiftDoesNotReuseTheLastSelectedQuestion(){String q="换个话题，这次想查请假规则";assertEquals(q,KnowledgeRoutingService.selectedQuery(q,"住宿上限？"));assertEquals("本轮如何？",KnowledgeRoutingService.selectedQuery("本轮如何？",""));}
}
