package com.aiproject.aiassitant.module.knowledge.service;

import com.aiproject.aiassitant.module.knowledge.entity.KbChunk;
import com.aiproject.aiassitant.module.knowledge.mapper.KbChunkMapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import dev.langchain4j.model.embedding.EmbeddingModel;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class StructuralRetrievalTest {
    @BeforeAll static void tables(){TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(),"structure"),KbChunk.class);}
    KbChunk chunk(String id,int page,String text){var c=new KbChunk();c.setId(id);c.setDocumentId("frozen-v1");c.setUserId("owner");c.setCollectionId("kb");c.setOrdinal(page);c.setSourcePage(page);c.setContent(text);return c;}
    @Test void exactVolumeAndQuestionRecallKeepsDistantKeyEvenWhenSemanticRankIsEmpty(){
        var question=chunk("question",4,"1.【练习】关于微生物，下列正确的是：\nA.①③\nB.①②");
        var key=chunk("key",90,"专项卷三 知识练习\n01~05: ACDBA 06~10: BBBBC");
        var result=HybridSearchService.prioritizeStructure("请查专项卷三第1题并核对答案",List.of(question,key),List.of(),4);
        assertEquals(List.of("question","key"),result.stream().map(KbChunk::getId).toList());
    }
    @Test void malformedOrAmbiguousAnchorsDoNotForceEvidence(){
        for(String q:List.of("根据知识点回答","专项卷三怎么做","比较卷一和卷二第1题","卷三第0题","卷三第1000题"))assertNull(HybridSearchService.questionAnchor(q),q);
        assertNotNull(HybridSearchService.questionAnchor("卷三第3题"));
    }
    @Test void repeatingTheSameVolumeConstraintDoesNotDisableItsAnchor(){
        assertNotNull(HybridSearchService.questionAnchor("查专项卷三第1题，题号要和卷三对应，不要用其他卷的答案。"));
        assertNull(HybridSearchService.questionAnchor("查专项卷三第1题，再比较卷四第1题。"));
    }
    @Test void numberedOptionsAreNotConfusedWithOtherQuestions(){
        var wrong=chunk("wrong",4,"11.另一道题 A.①③");
        var right=chunk("right",5,"1.【练习】完整题干 A.①②");
        assertEquals(List.of("right"),HybridSearchService.prioritizeStructure("卷二第1题",List.of(wrong,right),List.of(),1).stream().map(KbChunk::getId).toList());
    }
    @Test void sparseDiagramRequiresPageAndManyShortLines(){
        assertTrue(HybridSearchService.sparseOutline(chunk("diagram",3,"目录\n系统\n主要内容\n一\n二\n三\n世界观\n方法论\n层次\n核心\n要义")));
        assertFalse(HybridSearchService.sparseOutline(chunk("prose",3,"一段完整的普通正文，不应触发图示补邻页。")));
        var unlocated=chunk("unlocated",3,"一\n二\n三\n四\n五\n六\n七\n八\n九\n十");unlocated.setSourcePage(null);assertFalse(HybridSearchService.sparseOutline(unlocated));
    }
    HybridSearchService hybrid(KbChunkMapper mapper){
        var h=new HybridSearchService(mock(EmbeddingModel.class),mapper,mock(JdbcTemplate.class));
        ReflectionTestUtils.setField(h,"vectorTopK",10);ReflectionTestUtils.setField(h,"bm25TopK",10);
        ReflectionTestUtils.setField(h,"embeddingBaseUrl","http://127.0.0.1:1/v1");
        ReflectionTestUtils.setField(h,"embeddingApiKey","synthetic-test");return h;
    }
    @Test void adjacentExplanationIsOwnedFrozenAndBoundedWithoutAnExtraModelRequest(){
        var mapper=mock(KbChunkMapper.class);var sparse=chunk("diagram",10,"标题\n核心\n目录\n系统\n内容\n一\n二\n三\n世界观\n方法论\n要义");
        var explain=chunk("explain",11,"完整正文明确解释了主要内容与核心的对应关系。");
        var foreign=chunk("foreign",11,"不允许引用的其他用户资料");foreign.setUserId("other");
        var newVersion=chunk("new-version",11,"不允许读取后来启用的版本");newVersion.setDocumentId("new-active-v2");
        when(mapper.bm25SearchScopedResolved(anyString(),eq("owner"),anyList(),anyList(),anyInt())).thenReturn(List.of(Map.of("chunk_id","diagram","score",1)));
        when(mapper.selectList(any())).thenReturn(List.of(sparse),List.of(sparse),List.of(foreign,newVersion,explain));
        var h=hybrid(mapper);var stats=new RetrievalStats();var scope=new RetrievalScope(List.of(),List.of("frozen-v1"),false,true);
        var rows=h.searchScoped("核心层次", "owner",scope,4,stats,null);
        assertEquals(List.of("diagram","explain"),rows.stream().map(KbChunk::getId).toList());
        assertEquals(1,stats.rerankRequests);assertEquals(0,stats.embeddingRequests);
    }
    @Test void decomposedQuestionUsesOneRemoteRerankInsteadOfRecursiveCalls(){
        var mapper=mock(KbChunkMapper.class);var evidence=chunk("evidence",4,"alpha and beta settings");
        when(mapper.bm25SearchScopedResolved(anyString(),anyString(),anyList(),anyList(),anyInt())).thenReturn(List.of(Map.of("chunk_id","evidence","score",1)));
        when(mapper.selectList(any())).thenReturn(List.of(evidence));
        var stats=new RetrievalStats();var rows=hybrid(mapper).searchScoped("alpha配置和beta设置分别是什么？","owner",new RetrievalScope(List.of(),List.of("frozen-v1"),false,true),6,stats,null);
        assertFalse(rows.isEmpty());assertEquals(1,stats.rerankRequests);assertEquals(3,stats.lexicalQueries);
    }
    @Test void emptyFrozenScopePerformsNoSearch(){
        var mapper=mock(KbChunkMapper.class);var stats=new RetrievalStats();assertTrue(hybrid(mapper).searchScoped("卷二第1题","owner",new RetrievalScope(List.of(),List.of(),false,true),6,stats,null).isEmpty());verifyNoInteractions(mapper);
    }
    @Test void quotedFallbackRequiresTwoDistinctSubstantiveAnchors(){
        var exact=chunk("exact",2,"蓝色配置\n值=开启；绿色\n配置值=关闭。");
        var partial=chunk("partial",3,"蓝色配置值=开启，其他参数未写明。");
        assertEquals(List.of("exact"),HybridSearchService.quotedFallback("核对“蓝色配置”和“绿色配置”",List.of(partial,exact),6).stream().map(KbChunk::getId).toList());
        for(String q:List.of("解释“蓝色配置”","“蓝色配置”与“蓝色配置”","“开”与“关”","完全没有引号"))
            assertTrue(HybridSearchService.quotedFallback(q,List.of(exact),6).isEmpty(),q);
        assertTrue(HybridSearchService.quotedFallback("“蓝色配置”和“绿色配置”",List.of(exact),0).isEmpty());
        assertTrue(HybridSearchService.quotedFallback("核对“蓝色配置”和“蓝色配置值”",List.of(exact),6).isEmpty());
    }
    @Test void emptySemanticRankRecoversExactLookupAndItsOwnedSamePageContinuation() throws Exception{
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/rerank",exchange->{var bytes="{\"results\":[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);exchange.close();});server.start();
        try{
            var mapper=mock(KbChunkMapper.class);var seed=chunk("seed",10,"蓝色配置与绿色配置：下列先展示未订正的值，订正在下一段。");
            var continuation=chunk("continuation",10,"订正：蓝色应开启，绿色应关闭。");continuation.setOrdinal(11);
            var foreign=chunk("foreign",10,"其他用户的订正");foreign.setOrdinal(11);foreign.setUserId("other");
            var otherVersion=chunk("v2",10,"较新版本的订正");otherVersion.setOrdinal(11);otherVersion.setDocumentId("new-active-v2");
            var otherPage=chunk("page",11,"另一页练习的订正");
            var distant=chunk("distant",10,"同页但不相邻");distant.setOrdinal(20);
            when(mapper.bm25SearchScopedResolved(anyString(),anyString(),anyList(),anyList(),anyInt())).thenReturn(List.of(Map.of("chunk_id","seed","score",1)));
            when(mapper.selectList(any())).thenReturn(List.of(seed),List.of(seed),List.of(foreign,otherVersion,otherPage,distant,continuation));
            var h=hybrid(mapper);ReflectionTestUtils.setField(h,"embeddingBaseUrl","http://127.0.0.1:"+server.getAddress().getPort()+"/v1");
            var stats=new RetrievalStats();var rows=h.searchScoped("请核对“蓝色配置”和“绿色配置”", "owner",new RetrievalScope(List.of(),List.of("frozen-v1"),false,true),3,stats,null);
            assertEquals(List.of("seed","continuation"),rows.stream().map(KbChunk::getId).toList());assertEquals(1,stats.rerankRequests);assertFalse(stats.degraded);
        }finally{server.stop(0);}
    }
    @Test void pageContinuationDoesNotExpandPastTopK(){
        var mapper=mock(KbChunkMapper.class);var seed=chunk("seed",5,"蓝色配置和绿色配置");
        when(mapper.bm25SearchScopedResolved(anyString(),anyString(),anyList(),anyList(),anyInt())).thenReturn(List.of(Map.of("chunk_id","seed","score",1)));
        when(mapper.selectList(any())).thenReturn(List.of(seed));var stats=new RetrievalStats();
        assertEquals(1,hybrid(mapper).searchScoped("“蓝色配置”和“绿色配置”", "owner",new RetrievalScope(List.of(),List.of("frozen-v1"),false,true),1,stats,null).size());
        verify(mapper,times(2)).selectList(any()); // Rerank load + final load only; no continuation query.
    }
    @Test void reuseRehydratesOnlyExactOwnedReadySnapshotChunksWithoutEmbeddingOrRerank(){
        var mapper=mock(KbChunkMapper.class);var valid=chunk("valid",1,"原文汇总：约28项。");
        var foreign=chunk("foreign",1,"其他用户资料");foreign.setUserId("other");
        var changed=chunk("changed",1,"入库文本被改变");var otherVersion=chunk("new",1,"新版本");otherVersion.setDocumentId("active-v2");
        var refs=List.of(new ComparisonEvidence.Reference("valid","frozen-v1",FolderPathService.digest(valid.getContent().getBytes(java.nio.charset.StandardCharsets.UTF_8))),
                new ComparisonEvidence.Reference("foreign","frozen-v1",FolderPathService.digest(foreign.getContent().getBytes(java.nio.charset.StandardCharsets.UTF_8))),
                new ComparisonEvidence.Reference("changed","frozen-v1","0".repeat(64)),new ComparisonEvidence.Reference("new","frozen-v1","0".repeat(64)));
        when(mapper.selectList(any())).thenReturn(List.of(valid,foreign,changed,otherVersion));var stats=new RetrievalStats();
        var rows=hybrid(mapper).reuseEvidence("owner",new RetrievalScope(List.of(),List.of("frozen-v1"),false,true),refs,stats);
        assertEquals(List.of("valid"),rows.stream().map(KbChunk::getId).toList());assertEquals(1,stats.reusedEvidenceChunks);assertEquals(1,stats.evidenceReuseQueries);assertEquals(0,stats.embeddingRequests);assertEquals(0,stats.rerankRequests);
    }
    @Test void reuseRequiresResolvedNonemptyDocumentScope(){
        var mapper=mock(KbChunkMapper.class);var stats=new RetrievalStats();var h=hybrid(mapper);var refs=List.of(new ComparisonEvidence.Reference("any","frozen-v1","0".repeat(64)));
        for(var scope:List.of(RetrievalScope.all(),RetrievalScope.none(),new RetrievalScope(List.of(),List.of(),false,true)))assertTrue(h.reuseEvidence("owner",scope,refs,stats).isEmpty());
        verifyNoInteractions(mapper);
    }
}
