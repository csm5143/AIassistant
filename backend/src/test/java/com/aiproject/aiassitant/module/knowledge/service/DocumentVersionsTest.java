package com.aiproject.aiassitant.module.knowledge.service;
import com.aiproject.aiassitant.common.BizException;
import com.aiproject.aiassitant.module.knowledge.entity.*;
import com.aiproject.aiassitant.module.knowledge.mapper.*;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class DocumentVersionsTest {
    KbDocumentMapper docs=mock(KbDocumentMapper.class);
    KnowledgeIndexVersion index=mock(KnowledgeIndexVersion.class);
    DocumentVersionService service=new DocumentVersionService(docs,mock(KnowledgeStorageService.class),index,mock(KbVersionEventMapper.class));
    @BeforeAll static void metadata(){TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(),"versions"),KbDocument.class);}
    KbDocument row(String id,long epoch){var d=new KbDocument();d.setId(id);d.setUserId("u");d.setLogicalDocumentId("root");d.setStatus("READY");d.setActivationEpoch(epoch);d.setBaseEpoch(0L);d.setAutoActivate(true);return d;}
    @Test void everyRecallQueryExcludesInactiveVersions() {
        int checked=0;
        for(var method:KbChunkMapper.class.getMethods()) {
            var select=method.getAnnotation(Select.class);
            if(select==null)continue;
            String sql=String.join(" ",select.value());
            if(sql.contains("kb_document")&&!method.getName().endsWith("Resolved")){assertTrue(sql.contains("active_version=TRUE"),method.getName());checked++;}
        }
        assertEquals(5,checked);
    }
    @Test void initializationPreservesPhysicalIdentity(){var d=new KbDocument();d.setId("old-id");DocumentVersionService.initialize(d);assertEquals("old-id",d.getLogicalDocumentId());assertEquals(1,d.getVersionNumber());assertTrue(d.getActiveVersion());assertFalse(d.getAutoActivate());}
    @Test void failedCandidateCannotReplaceWorkingVersion(){var candidate=row("next",0);candidate.setStatus("VECTOR_FAILED");when(docs.selectById("next")).thenReturn(candidate);service.publishReady("next");verify(docs,never()).lockRoot(any());verifyNoInteractions(index);}
    @Test void rollbackEpochStopsLateBackgroundActivation(){var candidate=row("next",0);when(docs.selectById("next")).thenReturn(candidate);when(docs.lockRoot("root")).thenReturn(row("root",2));service.publishReady("next");verifyNoInteractions(index);verify(docs,times(1)).update(isNull(),any(LambdaUpdateWrapper.class));}
    @Test void completeCandidateSwitchesPointerAndInvalidatesRoutingCache(){var candidate=row("next",0);when(docs.selectById("next")).thenReturn(candidate);when(docs.lockRoot("root")).thenReturn(row("root",0));service.publishReady("next");verify(docs,times(4)).update(isNull(),any(LambdaUpdateWrapper.class));verify(index).changed("u");}
    @Test void repeatedPublisherDoesNotActivateConsumedCandidate(){var candidate=row("next",0);var consumed=row("next",0);consumed.setAutoActivate(false);when(docs.selectById("next")).thenReturn(candidate,consumed);when(docs.lockRoot("root")).thenReturn(row("root",0));service.publishReady("next");verify(docs,never()).update(isNull(),any(LambdaUpdateWrapper.class));}
    @Test void missingRootIsRejected(){var candidate=row("next",0);when(docs.selectById("next")).thenReturn(candidate);assertThrows(BizException.class,()->service.publishReady("next"));verifyNoInteractions(index);}
    @Test void finalReadyStateAndAutomaticActivationShareTheTransaction()throws Exception{
        var candidate=row("next",0);candidate.setStatus("VECTORIZING");candidate.setChunkCount(2);
        when(docs.selectById("next")).thenReturn(candidate);when(docs.lockRoot("root")).thenReturn(row("root",0));
        when(docs.update(isNull(),any(LambdaUpdateWrapper.class))).thenAnswer(call->{
            LambdaUpdateWrapper<KbDocument> wrapper=call.getArgument(1);
            wrapper.getSqlSet();if(wrapper.getParamNameValuePairs().containsValue("READY"))candidate.setStatus("READY");return 1;
        });
        service.completeIndexing("next",2,123);
        verify(index).changed("u");assertEquals("READY",candidate.getStatus());
        assertNotNull(DocumentVersionService.class.getMethod("completeIndexing",String.class,int.class,long.class).getAnnotation(org.springframework.transaction.annotation.Transactional.class));
    }
    @Test void inconsistentChunkCountCannotPublishAReadyVersion(){var candidate=row("next",0);candidate.setStatus("VECTORIZING");candidate.setChunkCount(3);when(docs.selectById("next")).thenReturn(candidate);when(docs.lockRoot("root")).thenReturn(row("root",0));assertThrows(BizException.class,()->service.completeIndexing("next",2,10));verify(docs,never()).update(isNull(),any(LambdaUpdateWrapper.class));}
}
