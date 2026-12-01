package com.aiproject.aiassitant.module.knowledge.service;

import com.aiproject.aiassitant.common.BizException;
import com.aiproject.aiassitant.module.chat.service.RunJournal;
import com.aiproject.aiassitant.module.knowledge.mapper.KbDocumentMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Bounded, durable comparison jobs. Restarted jobs fail visibly and can be explicitly rerun. */
@Service
@RequiredArgsConstructor
public class VersionComparisonService {
    private final VersionScopeResolver resolver;
    private final SourceSnapshotService snapshots;
    private final KbDocumentMapper documents;
    private final RunJournal journal;
    private final ObjectMapper json;
    private final Set<String> running=ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(8),r->{var t=new Thread(r,"version-compare");t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
    public Map<String,Object> start(String user,String before,String after)throws IOException {
        var plan=resolver.comparison(user,before,after);String root=plan.versions().get(0).logicalDocumentId();
        if(!running.add(user))throw new BizException(409,"已有版本对比正在执行，请等待完成");
        RunJournal.Task task=null;
        try{
            task=journal.create(user,namespace(root),"VERSION_COMPARE",before+" → "+after,null,"","",List.of());
            journal.evidencePlan(task,plan);var saved=task;
            worker.execute(()->compare(saved,before,after));return journal.view(task);
        }catch(IOException|RuntimeException e){running.remove(user);if(task!=null)journal.fail(task,"对比未启动，请重试");if(e instanceof RejectedExecutionException)throw new BizException(503,"对比队列已满，请稍后重试");throw e;}
    }
    private void compare(RunJournal.Task task,String before,String after){
        try{
            resolver.restore(task.userId,task.evidencePlan);
            var a=snapshots.load(before);var b=snapshots.load(after);
            var result=DocumentTextDiff.compare(a,b);
            resolver.restore(task.userId,task.evidencePlan);
            var view=new LinkedHashMap<String,Object>();view.put("beforeVersionId",before);view.put("afterVersionId",after);view.put("versions",task.evidencePlan.versions());view.put("diff",result);
            String beforeHash=task.evidencePlan.versions().stream().filter(v->v.documentId().equals(before)).findFirst().orElseThrow().contentHash();
            String afterHash=task.evidencePlan.versions().stream().filter(v->v.documentId().equals(after)).findFirst().orElseThrow().contentHash();
            boolean sameOriginal=beforeHash!=null&&beforeHash.equals(afterHash);
            view.put("sameOriginalBytes",sameOriginal);
            view.put("sourceNote",sameOriginal?"两版原件字节一致。本次差异可能来自重新解析或解析器改进，不表示原文件内容发生修改。":"对比范围为两版已解析文本；原件哈希不同也不能据此推断业务生效时间。");
            var warnings=new ArrayList<Object>();
            for(String id:List.of(before,after)){
                var doc=documents.selectById(id);if(doc==null)throw new BizException(409,"文档已删除，请重新选择");
                if(doc.getParseReportJson()!=null)try{var report=json.readTree(doc.getParseReportJson());if(report.path("warnings").isArray())for(var warning:report.path("warnings"))warnings.add(Map.of("documentId",id,"message",warning.asText()));}catch(IOException e){warnings.add(Map.of("documentId",id,"message","解析报告无法读取，请核对原件"));}
            }
            view.put("parseWarnings",warnings);journal.complete(task,view);
        }catch(Exception e){try{journal.fail(task,e instanceof BizException?e.getMessage():"对比失败，未生成完整结果，请重试");}catch(IOException ignored){}}
        finally{running.remove(task.userId);}
    }
    public Map<String,Object> get(String user,String documentId,String taskId)throws IOException{return journal.view(task(user,documentId,taskId));}
    public RunJournal.Task task(String user,String documentId,String taskId)throws IOException {
        var doc=documents.selectById(documentId);if(doc==null||!user.equals(doc.getUserId()))throw BizException.notFound("文档不存在");
        var task=journal.get(user,namespace(DocumentVersionService.logicalId(doc)),taskId);
        if(!"VERSION_COMPARE".equals(task.kind))throw BizException.notFound("对比任务不存在");
        resolver.restore(user,task.evidencePlan);return task;
    }
    public RunJournal.Task explanation(String user,String documentId,String comparisonId,String explanationId)throws IOException {
        var comparison=task(user,documentId,comparisonId);
        var task=journal.get(user,comparison.sessionId,explanationId);
        if(!"VERSION_EXPLAIN".equals(task.kind)||!comparisonId.equals(task.files))throw BizException.notFound("解释任务不存在");
        resolver.restore(user,task.evidencePlan);return task;
    }
    public Map<String,Object> source(String user,String documentId,String taskId,String changeId,String side,int offset)throws IOException {
        var task=task(user,documentId,taskId);if(!"COMPLETED".equals(task.status)||task.result==null)throw new BizException(409,"对比尚未完成");
        var result=json.convertValue(task.result.get("diff"),DocumentTextDiff.Result.class);
        var change=result.changes().stream().filter(c->c.id().equals(changeId)).findFirst().orElseThrow(()->BizException.notFound("变化项不存在"));
        if(!Set.of("before","after").contains(side))throw new BizException(400,"原文侧别无效");
        var range=side.equals("before")?change.before():change.after();if(range==null)throw BizException.notFound("这一侧没有对应原文");
        String versionId=(String)task.result.get(side.equals("before")?"beforeVersionId":"afterVersionId");
        var doc=documents.selectById(versionId);var snapshot=snapshots.load(versionId);
        if(snapshot==null)throw new BizException(409,"原文快照缺失");
        if(offset<0||offset>=range.end()-range.start())throw new BizException(400,"原文分页偏移无效");
        int from=range.start()+offset,to=Math.min(range.end(),from+12000);
        if(from>range.start()&&Character.isLowSurrogate(snapshot.text().charAt(from)))from--;
        if(to<range.end()&&Character.isHighSurrogate(snapshot.text().charAt(to-1)))to--;
        var view=SourceDocumentParser.view(versionId,doc.getFilename(),1,snapshot,from,to,snapshot.text().substring(from,to));
        return Map.of("source",view,"rangeStart",range.start(),"rangeEnd",range.end(),"nextOffset",to<range.end()?to-range.start():-1,"versionNumber",doc.getVersionNumber()==null?1:doc.getVersionNumber());
    }
    private static String namespace(String root){return FolderPathService.digest(("version-compare:"+root).getBytes(StandardCharsets.UTF_8)).substring(0,32);}
    @PreDestroy public void close(){worker.shutdownNow();}
}
