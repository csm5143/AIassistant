package com.aiproject.aiassitant.module.knowledge.service;
import com.aiproject.aiassitant.module.knowledge.entity.KbChunk;
import com.aiproject.aiassitant.module.knowledge.mapper.KbChunkMapper;
import dev.langchain4j.model.embedding.EmbeddingModel;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class FocusedEvidenceTest {
    KbChunk chunk(String id,String doc,String owner,String text){var c=new KbChunk();c.setId(id);c.setDocumentId(doc);c.setUserId(owner);c.setContent(text);return c;}
    @Test void headerRecallRejectsForeignVersionOwnerAndOversizedRowsAndDoesNotCallModels(){
        var mapper=mock(KbChunkMapper.class);var model=mock(EmbeddingModel.class);var pg=mock(JdbcTemplate.class);
        var owned=chunk("header","old-v1","owner","筛选结果：共10个");
        when(mapper.focusedSectionsResolved(anyString(),eq("owner"),eq(List.of("old-v1")))).thenReturn(List.of(chunk("foreign","old-v1","other","汇总10"),chunk("new","new-v2","owner","汇总20"),chunk("long","old-v1","owner","长".repeat(1801)),owned));
        var h=new HybridSearchService(model,mapper,pg);var stats=new RetrievalStats();
        assertEquals(List.of(owned),h.focusedEvidence(new DocumentQuestion.Fields(true,false),"owner",new RetrievalScope(List.of(),List.of("old-v1"),false,true),4,stats));assertEquals(1,stats.lexicalQueries);verifyNoInteractions(model,pg);
    }
    @Test void noUnresolvedEmptyDisabledOrBroadScopeCanTriggerLocalHeaderScanning(){
        var mapper=mock(KbChunkMapper.class);var h=new HybridSearchService(mock(EmbeddingModel.class),mapper,mock(JdbcTemplate.class));
        for(var scope:List.of(RetrievalScope.all(),RetrievalScope.none(),new RetrievalScope(List.of(),List.of(),false,true),new RetrievalScope(List.of(),List.of("a","b","c","d"),false,true)))assertTrue(h.focusedEvidence(new DocumentQuestion.Fields(true,true),"owner",scope,4,new RetrievalStats()).isEmpty());
        verifyNoInteractions(mapper);
    }
    @Test void perSourceRecallKeepsBothSidesInsteadOfLettingOneLargeFileFillTheBudget(){
        var mapper=mock(KbChunkMapper.class);when(mapper.focusedSectionsResolved(anyString(),eq("owner"),anyList())).thenAnswer(call->{String doc=call.<List<String>>getArgument(2).get(0);return List.of(chunk(doc+"1",doc,"owner","汇总10"),chunk(doc+"2",doc,"owner","汇总20"),chunk(doc+"3",doc,"owner","汇总30"));});
        var h=new HybridSearchService(mock(EmbeddingModel.class),mapper,mock(JdbcTemplate.class));
        var out=h.focusedEvidence(new DocumentQuestion.Fields(true,false),"owner",new RetrievalScope(List.of(),List.of("a","b"),false,true),2,new RetrievalStats());
        assertEquals(List.of("a","a","b","b"),out.stream().map(KbChunk::getDocumentId).toList());
    }
}
