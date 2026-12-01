package com.aiproject.aiassitant.module.knowledge.service;

import com.aiproject.aiassitant.common.*;
import com.aiproject.aiassitant.module.knowledge.entity.KbDocument;
import com.aiproject.aiassitant.module.knowledge.mapper.KbDocumentMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Physical document IDs pin source bytes, chunks and citations. Only the active pointer changes. */
@Service
@RequiredArgsConstructor
public class DocumentVersionService {
    private final KbDocumentMapper documents;
    private final KnowledgeStorageService storage;
    private final KnowledgeIndexVersion index;
    private final com.aiproject.aiassitant.module.knowledge.mapper.KbVersionEventMapper events;

    public static String logicalId(KbDocument doc) {
        return doc.getLogicalDocumentId() == null ? doc.getId() : doc.getLogicalDocumentId();
    }
    public static void initialize(KbDocument doc) {
        doc.setLogicalDocumentId(doc.getId()); doc.setVersionNumber(1);
        doc.setActiveVersion(true); doc.setActivationEpoch(0L); doc.setBaseEpoch(0L);
        doc.setAutoActivate(false);
        doc.setCreatedBy(doc.getUserId());
    }
    public KbDocument owned(String id) {
        KbDocument doc=documents.selectById(id);
        if(doc==null || !SecurityUtil.getCurrentUserId().equals(doc.getUserId())) throw BizException.notFound("文档不存在");
        return doc;
    }
    public List<KbDocument> history(String id) {
        var doc=owned(id);
        return versions(doc);
    }
    private List<KbDocument> versions(KbDocument doc) {
        return documents.selectList(new LambdaQueryWrapper<KbDocument>()
            .eq(KbDocument::getLogicalDocumentId,logicalId(doc)).eq(KbDocument::getUserId,doc.getUserId())
            .orderByDesc(KbDocument::getVersionNumber));
    }
    List<KbDocument> lockedVersions(KbDocument doc) {
        // A locking read sees revisions committed while waiting for the root lock under MySQL RR.
        return documents.selectList(new LambdaQueryWrapper<KbDocument>()
            .eq(KbDocument::getLogicalDocumentId,logicalId(doc)).eq(KbDocument::getUserId,doc.getUserId())
            .orderByDesc(KbDocument::getVersionNumber).last("FOR UPDATE"));
    }
    private KbDocument root(KbDocument doc) {
        KbDocument root=documents.lockRoot(logicalId(doc));
        if(root==null || !doc.getUserId().equals(root.getUserId())) throw BizException.notFound("文档不存在");
        return root;
    }
    private KbDocument candidate(KbDocument from,KbDocument root) {
        var history=lockedVersions(from);
        if(history.stream().anyMatch(d->Set.of("PENDING","PROCESSING","VECTORIZING").contains(d.getStatus())))
            throw new BizException(409,"此文档已有版本正在处理，请完成后再上传");
        var next=new KbDocument();next.setId(UUID.randomUUID().toString().replace("-",""));
        next.setLogicalDocumentId(root.getId());next.setVersionNumber(history.stream().mapToInt(d->d.getVersionNumber()==null?1:d.getVersionNumber()).max().orElse(1)+1);
        next.setUserId(from.getUserId());next.setCollectionId(from.getCollectionId());next.setFilename(from.getFilename());
        next.setCreatedBy(from.getUserId());
        next.setMimeType(from.getMimeType());next.setChunkSize(from.getChunkSize());next.setChunkOverlap(from.getChunkOverlap());
        next.setSourceKind(from.getSourceKind());next.setSourceKey(from.getSourceKey());next.setSourceRelativePath(from.getSourceRelativePath());
        next.setActiveVersion(false);next.setAutoActivate(true);next.setBaseEpoch(root.getActivationEpoch());next.setActivationEpoch(0L);
        next.setStatus("PENDING");next.setProgressStage("QUEUED");return next;
    }
    @Transactional(rollbackFor=Exception.class)
    public KbDocument upload(String id,MultipartFile file) throws IOException {
        if(file.isEmpty() || file.getSize()>FolderPathService.MAX_FILE_SIZE) throw new BizException(400,"文件不能为空且不能超过100MiB");
        var from=owned(id);var root=root(from);var next=candidate(from,root);
        if(!FolderPathService.supported(Path.of(KnowledgeStorageService.safeName(file.getOriginalFilename()))))
            throw new BizException(400,"不支持的文档格式");
        // Bound-folder revisions must continue through the authorized folder sync path.
        if("FOLDER".equals(from.getSourceKind())) throw new BizException(409,"绑定文档请修改原文件后同步文件夹");
        next.setFilename(KnowledgeStorageService.safeName(file.getOriginalFilename()));next.setMimeType(file.getContentType());
        Path saved=storage.saveUpload(next.getId(),file);
        try { next.setStoragePath(saved.toString());next.setSizeBytes(Files.size(saved));next.setContentHash(FolderPathService.fingerprint(saved));documents.insert(next);event(next,null,"CREATE_VERSION","USER",next.getUserId()); }
        catch(IOException|RuntimeException e){storage.deleteCopy(next);throw e;}
        return next;
    }
    @Transactional(rollbackFor=Exception.class)
    public KbDocument reparse(String id) throws IOException {
        var from=owned(id);var next=candidate(from,root(from));
        byte[] bytes=storage.readBytes(from);Path saved=storage.saveBytes(next.getId(),from.getFilename(),bytes);
        next.setStoragePath(saved.toString());next.setSizeBytes((long)bytes.length);next.setContentHash(FolderPathService.digest(bytes));
        next.setSourceFingerprint(from.getSourceFingerprint());
        // A snapshot copy of a folder original is still associated with that folder for synchronization.
        documents.insert(next);event(next,null,"CREATE_VERSION","USER",next.getUserId());return next;
    }
    /** Called by the existing folder allow-list scanner with an already validated source row. */
    @Transactional(rollbackFor=Exception.class)
    public KbDocument folderRevision(KbDocument from,Path file,String fingerprint) throws IOException {
        var next=candidate(from,root(from));byte[] bytes=Files.readAllBytes(file);
        if(bytes.length>FolderPathService.MAX_FILE_SIZE || !FolderPathService.digest(bytes).equals(fingerprint))
            throw new BizException(409,"同步时源文件发生变化，请重试");
        next.setFilename(file.getFileName().toString());next.setSourceFingerprint(fingerprint);next.setContentHash(fingerprint);
        next.setStoragePath(storage.saveBytes(next.getId(),next.getFilename(),bytes).toString());next.setSizeBytes((long)bytes.length);
        documents.insert(next);event(next,null,"CREATE_VERSION","USER",next.getUserId());return next;
    }
    @Transactional
    public void activate(String id) {
        var version=owned(id);var root=root(version);
        if(!"READY".equals(version.getStatus())) throw new BizException(409,"仅索引完成的版本可以启用");
        switchActive(version,root,false);
    }
    private void switchActive(KbDocument version,KbDocument root,boolean automatic) {
        var previous=lockedVersions(version).stream().filter(d->Boolean.TRUE.equals(d.getActiveVersion())).map(KbDocument::getId).findFirst().orElse(null);
        documents.update(null,new LambdaUpdateWrapper<KbDocument>().eq(KbDocument::getLogicalDocumentId,root.getId()).set(KbDocument::getActiveVersion,false));
        documents.update(null,new LambdaUpdateWrapper<KbDocument>().eq(KbDocument::getId,version.getId()).set(KbDocument::getActiveVersion,true));
        documents.update(null,new LambdaUpdateWrapper<KbDocument>().eq(KbDocument::getId,root.getId()).set(KbDocument::getActivationEpoch,root.getActivationEpoch()+1));
        event(version,previous,automatic?"AUTO_ACTIVATE":"ACTIVATE",automatic?"SYSTEM":"USER",automatic?null:version.getUserId());
        // Invalidate only after commit so a concurrent request cannot cache the old pointer under the new epoch.
        if(org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization(){
                    @Override public void afterCommit(){index.changed(version.getUserId());}
                });
        } else index.changed(version.getUserId());
    }
    @Transactional
    public void completeIndexing(String id,int chunks,long durationMs) {
        var doc=documents.selectById(id);
        if(doc==null)throw new BizException(409,"文档已删除");
        root(doc); // Serialize completion with manual activation/rollback.
        doc=documents.selectById(id);
        if(!"VECTORIZING".equals(doc.getStatus())||!Objects.equals(doc.getChunkCount(),chunks))
            throw new BizException(409,"文档处理状态已变化，请重试");
        int updated=documents.update(null,new LambdaUpdateWrapper<KbDocument>()
            .eq(KbDocument::getId,id).eq(KbDocument::getStatus,"VECTORIZING")
            .set(KbDocument::getStatus,"READY").set(KbDocument::getProgressStage,"COMPLETE")
            .set(KbDocument::getVectorizedCount,chunks).set(KbDocument::getVectorDurationMs,durationMs)
            .set(KbDocument::getErrorMessage,null));
        if(updated!=1)throw new BizException(409,"文档处理状态已变化，请重试");
        // READY and the active pointer become visible in the same MySQL commit.
        // The scheduled publisher remains a recovery path for older pending rows.
        publishReady(id);
    }
    @Transactional
    public void publishReady(String id) {
        var doc=documents.selectById(id);if(doc==null || !Boolean.TRUE.equals(doc.getAutoActivate()) || !"READY".equals(doc.getStatus()))return;
        var root=root(doc);
        // Re-read under the root lock; concurrent scheduler/worker must not activate twice.
        doc=documents.selectById(id);
        if(!Boolean.TRUE.equals(doc.getAutoActivate()))return;
        if(Objects.equals(doc.getBaseEpoch(),root.getActivationEpoch()))switchActive(doc,root,true);
        documents.update(null,new LambdaUpdateWrapper<KbDocument>().eq(KbDocument::getId,id).set(KbDocument::getAutoActivate,false));
    }
    @Transactional
    public void annotate(String id,String label,String note){
        var version=owned(id);root(version);
        label=label==null?"":label.strip();note=note==null?"":note.strip();
        if(label.length()>100||note.length()>2000)throw new BizException(400,"版本名称最多100字，变更说明最多2000字");
        documents.update(null,new LambdaUpdateWrapper<KbDocument>().eq(KbDocument::getId,id).set(KbDocument::getVersionLabel,label).set(KbDocument::getChangeNote,note));
        event(version,null,"ANNOTATE","USER",version.getUserId());
    }
    public List<com.aiproject.aiassitant.module.knowledge.entity.KbVersionEvent> events(String id){
        var version=owned(id);
        return events.selectList(new LambdaQueryWrapper<com.aiproject.aiassitant.module.knowledge.entity.KbVersionEvent>()
            .eq(com.aiproject.aiassitant.module.knowledge.entity.KbVersionEvent::getUserId,version.getUserId())
            .eq(com.aiproject.aiassitant.module.knowledge.entity.KbVersionEvent::getLogicalDocumentId,logicalId(version))
            .orderByDesc(com.aiproject.aiassitant.module.knowledge.entity.KbVersionEvent::getCreatedAt).last("LIMIT 200"));
    }
    private void event(KbDocument version,String previous,String action,String actorType,String actor){
        var event=new com.aiproject.aiassitant.module.knowledge.entity.KbVersionEvent();event.setId(UUID.randomUUID().toString().replace("-",""));
        event.setUserId(version.getUserId());event.setLogicalDocumentId(logicalId(version));event.setVersionId(version.getId());event.setPreviousVersionId(previous);
        event.setAction(action);event.setActorType(actorType);event.setActorId(actor);event.setCreatedAt(java.time.LocalDateTime.now());events.insert(event);
    }
}
