package com.aiproject.aiassitant.module.knowledge.service;

import com.aiproject.aiassitant.common.BizException;
import com.aiproject.aiassitant.module.knowledge.entity.KbDocument;
import com.aiproject.aiassitant.module.knowledge.mapper.KbDocumentMapper;
import com.aiproject.aiassitant.module.knowledge.mapper.KbDocumentSourceMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.time.Instant;
import java.util.*;

@Service
@RequiredArgsConstructor
public class VersionScopeResolver {
    private final KbDocumentMapper documents;
    private final KbDocumentSourceMapper sources;
    private static final int MAX_DOCUMENTS=1000;

    public void validateSelection(VersionSelection selection,RetrievalScope scope,String user){
        if(!Set.of("FOLLOW_ACTIVE","PINNED").contains(selection.mode()))throw new BizException(400,"无效的版本选择模式");
        if(!selection.pinned()){
            if(!selection.versionIds().isEmpty())throw new BizException(400,"跟随当前版本时不能指定历史版本");
            return;
        }
        if(selection.versionIds().isEmpty()||selection.versionIds().size()>20)throw new BizException(400,"请选择1至20个固定版本");
        if(new HashSet<>(selection.versionIds()).size()!=selection.versionIds().size())throw new BizException(400,"不能重复选择版本");
        var logical=new HashSet<String>();
        for(String id:selection.versionIds()){
            var row=ownedReady(id,user);
            if(!logical.add(root(row)))throw new BizException(400,"同一文档只能固定一个版本，请使用版本对比查看两版差异");
            if(!scope.collectionIds().isEmpty()&&!scope.collectionIds().contains(row.getCollectionId()))throw new BizException(400,"固定版本不在所选知识库中");
            if(!scope.documentIds().isEmpty()){
                boolean allowed=scope.documentIds().stream().map(documents::selectById).filter(Objects::nonNull)
                        .anyMatch(d->user.equals(d.getUserId())&&root(d).equals(root(row)));
                if(!allowed)throw new BizException(400,"固定版本不在所选文档中");
            }
        }
    }
    // Only this short database snapshot is transactional; embedding/rerank/model I/O is outside it.
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public EvidencePlan resolve(String user,RetrievalScope requested,VersionSelection selection){
        if(user==null||user.isBlank())throw BizException.unauthorized("请先登录");
        if(requested.disabled())return plan(user,selection,List.of());
        validateSelection(selection,requested,user);
        List<KbDocument> rows;
        if(selection.pinned())rows=selection.versionIds().stream().map(id->ownedReady(id,user)).toList();
        else{
            var q=new LambdaQueryWrapper<KbDocument>().eq(KbDocument::getUserId,user).eq(KbDocument::getStatus,"READY").eq(KbDocument::getActiveVersion,true);
            if(!requested.collectionIds().isEmpty())q.in(KbDocument::getCollectionId,requested.collectionIds());
            if(!requested.documentIds().isEmpty()){
                // Resolve the chain and active pointer inside the same short database snapshot.
                // A switch after catalog routing must not turn a selected document into an empty scope.
                var roots=new ArrayList<String>();
                for(String id:requested.documentIds()){
                    var chosen=documents.selectById(id);
                    if(chosen==null||!user.equals(chosen.getUserId()))throw BizException.notFound("文档不存在");
                    roots.add(root(chosen));
                }
                q.in(KbDocument::getLogicalDocumentId,roots);
            }
            rows=documents.selectList(q.orderByAsc(KbDocument::getId).last("LIMIT "+(MAX_DOCUMENTS+1)));
            if(rows.size()>MAX_DOCUMENTS)throw new BizException(400,"资料范围超过1000份文档，请缩小知识库范围");
        }
        return plan(user,selection,rows.stream().map(this::evidence).toList());
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public EvidencePlan restore(String user,EvidencePlan plan){
        if(plan==null||plan.formatVersion()!=1||!user.equals(plan.userId())||!plan.scope().resolved())throw new BizException(409,"任务缺少可验证的版本依据，请重新提问");
        if(plan.versions().size()>MAX_DOCUMENTS||!new HashSet<>(plan.scope().documentIds()).equals(new HashSet<>(plan.versions().stream().map(EvidencePlan.Version::documentId).toList())))throw new BizException(409,"任务版本依据无效，请重新提问");
        if(plan.versions().stream().map(EvidencePlan.Version::documentId).distinct().count()!=plan.versions().size()
                ||!new HashSet<>(plan.scope().collectionIds()).equals(new HashSet<>(plan.versions().stream().map(EvidencePlan.Version::collectionId).toList()))
                ||plan.scope().disabled()!=plan.versions().isEmpty())throw new BizException(409,"任务版本依据无效，请重新提问");
        for(var version:plan.versions()){
            var actual=evidence(ownedReady(version.documentId(),user));
            if(!version.equals(actual))throw new BizException(409,"任务依据已删除或发生变化，无法恢复，请重新提问");
        }
        return plan;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public EvidencePlan comparison(String user,String before,String after){
        if(Objects.equals(before,after))throw new BizException(400,"请选择两个不同版本");
        var a=ownedReady(before,user);var b=ownedReady(after,user);
        if(!root(a).equals(root(b)))throw new BizException(400,"只能比较同一文档的两个版本");
        var versions=List.of(evidence(a),evidence(b));
        if(versions.stream().anyMatch(v->v.snapshotHash()==null))throw new BizException(409,"历史原文快照缺失，不能比较");
        return plan(user,new VersionSelection("COMPARE",List.of()),versions);
    }
    private EvidencePlan plan(String user,VersionSelection selection,List<EvidencePlan.Version> versions){
        var ordered=versions.stream().sorted(Comparator.comparing(EvidencePlan.Version::documentId)).toList();
        var scope=new RetrievalScope(ordered.stream().map(EvidencePlan.Version::collectionId).distinct().toList(),ordered.stream().map(EvidencePlan.Version::documentId).toList(),ordered.isEmpty(),true);
        return new EvidencePlan(1,user,selection.mode(),Instant.now().toString(),scope,ordered);
    }
    private KbDocument ownedReady(String id,String user){
        if(id==null||id.isBlank())throw new BizException(400,"版本编号不能为空");
        var row=documents.selectById(id);
        if(row==null||!user.equals(row.getUserId()))throw BizException.notFound("文档版本不存在");
        if(!"READY".equals(row.getStatus()))throw new BizException(409,"文档版本尚未处理完成");
        return row;
    }
    private EvidencePlan.Version evidence(KbDocument row){
        // Legacy documents can still answer from chunks. Missing snapshots remain explicit,
        // and are never reconstructed from the live folder source or current version.
        // Only the digest crosses the connection. Real spreadsheets can contain millions
        // of characters; planning a question must not transfer every selected full source.
        String hash=sources.snapshotHash(row.getId());
        return new EvidencePlan.Version(row.getId(),root(row),row.getCollectionId(),row.getVersionNumber(),row.getFilename(),row.getContentHash(),hash);
    }
    private static String root(KbDocument row){return row.getLogicalDocumentId()==null?row.getId():row.getLogicalDocumentId();}
}
