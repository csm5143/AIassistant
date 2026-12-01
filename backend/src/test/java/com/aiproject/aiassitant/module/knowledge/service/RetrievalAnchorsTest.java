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

class RetrievalAnchorsTest {
    @BeforeAll static void tables(){TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(),"anchors"),KbChunk.class);}
    KbChunk chunk(String id,int ordinal,int page,String text){var c=new KbChunk();c.setId(id);c.setDocumentId("old-version");c.setUserId("owner");c.setCollectionId("kb");c.setOrdinal(ordinal);c.setSourcePage(page);c.setContent(text);return c;}
    @Test void removesPolicyClausesWithoutRemovingSubstantiveNegativesOrOutputRequest(){
        String q="仅依据本轮选定资料作答，不联网；区分题干、空白、错项和订正；不足时明确说明。事实给支持引用；统计不能用部分检索片段代替全表。\n申请表的邮箱、电话没有填写吗？逐项标注未填写。";
        String subject=HybridSearchService.normalizeQuery(q);
        assertEquals("申请表的邮箱、电话没有填写吗？逐项标注未填写",subject);
        assertTrue(HybridSearchService.normalizeQuery("第三章说明哪些操作不能联网？请引用对应条款").contains("不能联网"));
        assertEquals("不联网",HybridSearchService.normalizeQuery("不联网")); // Never turn an all-policy query into a broad empty search.
    }
    @Test void blankFormsRequireMultipleExactLabelsAndDoNotInferTheirValues(){
        var p=RetrievalAnchors.plan("请提取这张登记表中已经填写的单位、通讯地址、电话。没有填写的标注未填写。");assertNotNull(p);
        var exact=chunk("blank",1,1,"登记表\n单位\t\t通讯地址\t\t电话\t\n");
        var prose=chunk("prose",2,1,"应填写单位信息、通讯地址信息、电话信息。");
        assertEquals(List.of(exact),RetrievalAnchors.select(p,List.of(exact,prose)));
        assertEquals(exact.getContent(),RetrievalAnchors.select(p,List.of(exact)).get(0).getContent());
        assertNotNull(RetrievalAnchors.plan(HybridSearchService.normalizeQuery("仅依据选定资料作答，不联网；请提取这张登记表中已经填写的单位、通讯地址、电话。没有填写的逐项标注未填写，不要生成示例。")));
    }
    @Test void chapterDisambiguatesRepeatedQuestionAndKeyOnOneSharedPage(){
        var p=RetrievalAnchors.plan("第二篇第7题参考答案是什么？不要用第三篇第7题");assertNull(p);
        p=RetrievalAnchors.plan("第二篇第7题参考答案是什么？不要用其他篇的第7题");assertNotNull(p);
        var h1=chunk("h1",1,1,"第一篇 说明");var wrong=chunk("wrong",3,2,"7.另一题");
        var h2=chunk("h2",10,8,"第二篇 新内容\n第一章 章不能覆盖篇");var right=chunk("right",13,10,"7.正确题干\nA.选项");
        var h3=chunk("h3",20,15,"第三篇 其他");var wrong2=chunk("wrong2",23,16,"7.错误章节题干");
        var key=chunk("key",100,70,"参考答案\n第一篇 答案\n06~10：AAAAA\n第二篇 答案\n06~10：BCDEA\n第三篇 答案\n06~10：CCCCC");
        assertEquals(List.of(right,key),RetrievalAnchors.select(p,List.of(h1,wrong,h2,right,h3,wrong2,key)));
        assertTrue(RetrievalAnchors.select(p,Collections.nCopies(513,right)).isEmpty());
    }
    @Test void quotedSectionAndNumberMustBothMatchAndNotJustTheNumber(){
        var p=RetrievalAnchors.plan("“政策”小节第2题哪个选项错？");
        assertEquals(List.of("yes"),RetrievalAnchors.select(p,List.of(chunk("no",1,1,"知识点1 经济\n【母题特训】\n2.政策其他题"),chunk("yes",2,2,"知识点2 政策\n【母题特训】\n2.政策相关问题\nA.选项"),chunk("later",3,3,"知识点3 其他\n【母题特训】\n2.政策又出现"))).stream().map(KbChunk::getId).toList());
        assertNull(RetrievalAnchors.plan("“政策”小节第2题和第3题"));
    }
    @Test void lowScoresKeepExactEvidenceAndProvenContinuationButRejectOrdinaryCandidates() throws Exception {
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v1/rerank",e->{var bytes="{\"results\":[{\"index\":0,\"relevance_score\":0.01}]}".getBytes();e.sendResponseHeaders(200,bytes.length);e.getResponseBody().write(bytes);e.close();});server.start();
        try{
            var mapper=mock(KbChunkMapper.class);var seed=chunk("stem",8,5,"知识点2 政策\n【知识延伸】\n2.政策要点列举\n3.下一项要点\n【母题特训】\n2.政策相关问题\nA.第一选项");var next=chunk("options",9,6,"B.第二选项\nC.第三选项\nD.第四选项\n3.下一题");
            when(mapper.exactAnchorsResolved(anyString(),eq("owner"),eq(List.of("old-version")))).thenReturn(List.of(seed));
            when(mapper.selectList(any())).thenReturn(List.of(seed),List.of(next));
            var h=new HybridSearchService(mock(EmbeddingModel.class),mapper,mock(JdbcTemplate.class));
            ReflectionTestUtils.setField(h,"embeddingBaseUrl","http://127.0.0.1:"+server.getAddress().getPort()+"/v1");ReflectionTestUtils.setField(h,"embeddingApiKey","fixture");ReflectionTestUtils.setField(h,"minRerankScore",0.15);
            var stats=new RetrievalStats();var scope=new RetrievalScope(List.of(),List.of("old-version"),false,true);
            var result=h.searchScoped("“政策”小节第2题哪些选项错？","owner",scope,4,stats,null);
            assertEquals(List.of(seed,next),result);assertEquals(1,stats.rerankRequests);assertFalse(stats.degraded);
            var trace=stats.view().get("candidateDecisions").toString();assertTrue(trace.contains("below_threshold"));assertTrue(trace.contains("verified_anchor"));assertTrue(trace.contains("adjacent_missing_options"));
            // No exact lookup: the same score must still be rejected.
            when(mapper.bm25SearchScopedResolved(anyString(),anyString(),anyList(),anyList(),anyInt())).thenReturn(List.of(Map.of("chunk_id","stem","score",1)));
            when(mapper.selectList(any())).thenReturn(List.of(seed));
            assertTrue(h.searchScoped("普通政策概述","owner",scope,4,new RetrievalStats(),null).isEmpty());
        }finally{server.stop(0);}
    }
    @Test void diagnosticsAreBoundedAndContainNoDocumentText(){
        var stats=new RetrievalStats();var c=chunk("id",1,1,"PRIVATE_CONTENT_MARKER");for(int i=0;i<140;i++)stats.candidate(c,"rerank",0.01,"below_threshold");
        assertEquals(128,((List<?>)stats.view().get("candidateDecisions")).size());assertFalse(stats.view().toString().contains("PRIVATE_CONTENT_MARKER"));
    }
    @Test void continuationCannotBorrowTheNextQuestionsDOrSkipAMissingOption(){
        assertTrue(RetrievalAnchors.continuesOptions("1.题干\nA.甲","## 页眉\n\nB.乙\nC.丙\nD.丁\n2.下一题"));
        assertFalse(RetrievalAnchors.continuesOptions("1.题干\nA.甲","B.乙\n2.下一题\nC.丙\nD.丁"));
        assertFalse(RetrievalAnchors.continuesOptions("1.题干\nA.甲","C.丙\nD.丁"));
        assertFalse(RetrievalAnchors.continuesOptions("1.题干\nA.甲\nD.已有","B.别题\nD.丁"));
        assertFalse(HybridSearchService.sparseOutline(chunk("options",1,1,"B.第二项\nC.第三项\nD.第四项\n2.另一题\n①一句\n②一句\n③一句\n④一句\nA.①②\nB.②③\nC.③④\nD.①④")));
    }
}
