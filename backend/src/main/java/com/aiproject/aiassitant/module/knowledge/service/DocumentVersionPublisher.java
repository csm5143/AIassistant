package com.aiproject.aiassitant.module.knowledge.service;
import com.aiproject.aiassitant.module.knowledge.entity.KbDocument;
import com.aiproject.aiassitant.module.knowledge.mapper.KbDocumentMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
/** Recovers the window between completed vector writes and the atomic MySQL pointer switch. */
@Component
@RequiredArgsConstructor
public class DocumentVersionPublisher {
    private final KbDocumentMapper documents;
    private final DocumentVersionService versions;
    @Scheduled(initialDelay=2000,fixedDelay=2000)
    public void publish() {
        for(var doc:documents.selectList(new LambdaQueryWrapper<KbDocument>().eq(KbDocument::getStatus,"READY")
                .eq(KbDocument::getAutoActivate,true).last("LIMIT 100"))) versions.publishReady(doc.getId());
    }
}
