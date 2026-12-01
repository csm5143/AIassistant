package com.aiproject.aiassitant.module.knowledge.service;
import com.aiproject.aiassitant.common.BizException;
import com.aiproject.aiassitant.common.CalendarQuestion;
import com.aiproject.aiassitant.module.chat.entity.ChatSession;
import com.aiproject.aiassitant.module.chat.entity.ChatMessage;
import com.aiproject.aiassitant.module.chat.mapper.ChatSessionMapper;
import com.aiproject.aiassitant.module.knowledge.entity.KbChunk;
import com.aiproject.aiassitant.module.knowledge.mapper.KbCollectionMapper;
import com.aiproject.aiassitant.module.knowledge.mapper.KbDocumentMapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.time.Duration;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;
@Service
@RequiredArgsConstructor
public class KnowledgeRoutingService {
    private final KnowledgeCatalogService catalogs;
    private final HybridSearchService search;
    private final KnowledgeIndexVersion versions;
    private final KbCollectionMapper collectionMapper;
    private final KbDocumentMapper documentMapper;
    private final ChatSessionMapper sessions;
    private final ObjectMapper json;
    private final VersionScopeResolver scopeResolver;
    private record CachedRetrieval(List<KbChunk> chunks,boolean degraded){}
    private final BoundedTtlCache<String,CachedRetrieval> results=new BoundedTtlCache<>(256,Duration.ofMinutes(3));
    private static final Pattern SMALLTALK=Pattern.compile("(?i)^(你好|您好|嗨|hi|hello|(?:谢谢|感谢)(?:你|您|你们|你的帮助|您的帮助)?|再见|bye|好的|好|ok|嗯|哈哈|早上好|晚安|你是谁|你叫什么|你能做什么)[！!。.,，？?\\s]*$");
    private static final Pattern SIMPLE_TASK=Pattern.compile("(?i)^(?:翻译[：:]|translate[ :])|^(?:计算|帮我算)?[：:\\s]*[0-9.]+\\s*[-+*/%]\\s*[0-9.() +*/%-]+[？?。！!\\s]*$");
    private static final Pattern NO_KNOWLEDGE=Pattern.compile("(不要|不用|无需).{0,8}(查资料|知识库|检索文档)");
    private static final Pattern DOC_INTENT=Pattern.compile("(?i)知识库|文档|资料|本书|手册|教程|上传|根据|依据|pdf");
    private static final Pattern ONLY=Pattern.compile("(只|仅).{0,8}(根据|依据|基于|使用|查|看)|不要.{0,10}(外部知识|其他资料)");
    private static final Pattern THIS_DOC=Pattern.compile("(?i)(此|这份|这个|该|这本|本书).{0,3}(pdf|文档|资料|书)?");
    private static final Pattern NAMED_FILE=Pattern.compile("(?i)[\\p{L}\\p{N}_-]+\\.(pdf|docx?|txt|md|xlsx?)");
    private static final Pattern FOLLOWUP=Pattern.compile("^(那|那么|它|他们|这些|这个|其中|第[一二三四五六七八九十0-9]+|继续|再解释|举个|举例|详细|展开|还有呢|为什么呢)");
    private static final Pattern SHIFT=Pattern.compile("换个话题|换一个话题|另外一个问题|接下来问|说回|现在聊|不聊.*了");
    private static final Pattern CONTEXTUAL=Pattern.compile("这次|本轮|刚才|上面|前面|之前的回答|刚说|这个答案|这份答案");
    private static final Pattern REFERENCED_FILES=Pattern.compile("(?:这|那|图[中里]的)(?:[两俩二三四五0-9]+)(?:份|个|本)");
    private static final Pattern FILE_REFERENCE_ONLY=Pattern.compile("(?s)^(?:我说的是|我指的是|就是|指的是|看|请看)?(?:如图|图中|图里)?(?:这|那)[两俩二三四五0-9]+(?:份|个|本)(?:文档|文件|资料|试卷|PDF)?(?:都(?:要)?(?:看|读|用))?[。！!?？\\s]*$");
    private static final Pattern COLLECTION_ACCESS=Pattern.compile("(?:能|可以|是否).{0,10}(?:查看|看[到得]|访问|检索|读取).{0,25}知识库.{0,14}(?:资料|文档|文件|内容)|知识库.{0,14}(?:资料|文档|文件|内容).{0,8}(?:能|可以).{0,8}(?:看|查|读|检索)");
    private static final Pattern EXAM_ACCESS=Pattern.compile("(?:能|可以|是否).{0,24}(?:检索|查询|找到).{0,8}(?:所有|全部)(?:题目|试题)");
    private static final Pattern INVENTORY=Pattern.compile("(?:有|包含)哪些(?:文档|资料|文件|试卷)|(?:列出|查看).{0,12}(?:文档列表|文件列表|资料清单|有哪些文件)");
    private static final Pattern DOC_STATUS=Pattern.compile("(?s)(?:.{0,65})(?:多少页|几页|是否已入库|解析完成了吗|能检索吗|可检索吗)[？?。！!\\s]*$");
    private static final Pattern OPTION_FOLLOWUP=Pattern.compile("(?i)(?:为什么|为啥|怎么|哪里|哪儿|能不能|可不可以).{0,15}[A-D](?:[\\s项选]|[？?。！!]|$)|(?:^|[\\s，,])(?:那\\s*)?[A-D]\\s*项.{0,10}(?:为什么|为啥|错|对|怎么)");
    static String selectedQuery(String question,String previous){
        if(previous==null||previous.isBlank()||SHIFT.matcher(question).find()
                ||!(FOLLOWUP.matcher(question).find()||CONTEXTUAL.matcher(question).find()))return question;
        return "上一问题（仅用于消解指代，不是证据）："+previous.substring(0,Math.min(160,previous.length()))+"\n本轮追问："+question;
    }
    public static final Set<String> MODES=Set.of("AUTO","NONE","ALL","SELECTED");
    public record Choice(RetrievalScope scope,boolean strict,String reason,String notice,String query,List<HybridSearchService.LexicalHit> probe){}
    public static class Turn {
        public String user,mode,label,reason,notice,query;
        public RetrievalScope scope;
        public EvidencePlan evidencePlan;
        public ComparisonEvidence.Plan comparison=ComparisonEvidence.none();
        public DocumentQuestion.Fields requestedFields=new DocumentQuestion.Fields(false,false);
        public Map<String,Object> comparisonCitationCoverage=Map.of();
        public Map<String,Object> comparisonConsistency=Map.of();
        public Map<String,Object> comparisonSourceQuotes=Map.of();
        public Map<String,Object> verifiedComparison=Map.of();
        public Map<String,Object> comparisonConditions=Map.of();
        public Map<String,Object> approximationCorrection=Map.of();
        public Map<String,Object> evidenceScopeCorrection=Map.of();
        public String examDocumentId;
        public Integer examQuestion;
        public boolean examSupportRequested;
        public int examSupportChunks;
        public Map<String,String> examExcerpts=Map.of();
        public Map<String,Map<String,String>> examSupportAnchors=Map.of();
        public String examMarkedAnswer,examAnswerChunk;
        public boolean strict,attempted;
        public List<KbChunk> chunks=List.of();
        public final RetrievalStats stats=new RetrievalStats();
        public final Map<String,List<KbChunk>> memo=new LinkedHashMap<>();
        public int extraSearches;
        public Map<String,String> names=Map.of();
        public Map<String,Object> view(){
            var result=new LinkedHashMap<String,Object>();result.put("mode",mode);result.put("label",label);result.put("reason",reason);result.put("notice",notice==null?"":notice);
            result.put("strict",strict);result.put("collectionIds",scope.collectionIds());result.put("documentIds",scope.documentIds());result.put("usedKnowledge",!chunks.isEmpty());if(evidencePlan!=null){result.put("versionSelectionMode",evidencePlan.selectionMode());result.put("versions",evidencePlan.versions());}
            if(requestedFields.active())result.put("requestedFields",requestedFields.labels());
            if(examQuestion!=null){
                var info=new LinkedHashMap<String,Object>(Map.of("number",examQuestion,"documentId",examDocumentId,"supportRequested",examSupportRequested,"supportChunks",examSupportChunks,"located",!examExcerpts.isEmpty()));
                if(examMarkedAnswer!=null){info.put("markedAnswer",examMarkedAnswer);info.put("answerChunkId",examAnswerChunk);}
                if(!examSupportAnchors.isEmpty())info.put("supportAnchors",examSupportAnchors);
                result.put("examEvidence",info);
            }
            if(comparison.active()){result.put("comparison",comparison);result.put("missingComparisonSources",ComparisonEvidence.missing(comparison,chunks));}
            if(!comparisonCitationCoverage.isEmpty())result.put("comparisonCitationCoverage",comparisonCitationCoverage);
            if(!comparisonSourceQuotes.isEmpty())result.put("comparisonSourceQuotes",comparisonSourceQuotes);
            if(!verifiedComparison.isEmpty())result.put("verifiedComparison",verifiedComparison);
            if(!comparisonConditions.isEmpty())result.put("comparisonConditions",comparisonConditions);
            if(!approximationCorrection.isEmpty())result.put("approximationCorrection",approximationCorrection);
            if(!evidenceScopeCorrection.isEmpty())result.put("evidenceScopeCorrection",evidenceScopeCorrection);
            if(!comparisonConsistency.isEmpty())result.put("comparisonConsistency",comparisonConsistency);return result;
        }
    }
    public void preferences(ChatSession session,String mode,List<String> collections,List<String> documents,String user){
        preferences(session,mode,collections,documents,user,VersionSelection.follow());
    }
    @org.springframework.transaction.annotation.Transactional
    public void preferences(ChatSession session,String mode,List<String> collections,List<String> documents,String user,VersionSelection selection){
        selection=selection==null?VersionSelection.follow():selection;
        String normalized=mode==null?"AUTO":mode.toUpperCase(Locale.ROOT);if(!MODES.contains(normalized))throw new BizException(400,"无效的资料范围模式");
        var scope=new RetrievalScope(collections,documents,false);if(scope.collectionIds().size()>20||scope.documentIds().size()>20)throw new BizException(400,"最多选择20个资料范围");
        validate(scope,user);
        if(selection.pinned()&&!"SELECTED".equals(normalized))throw new BizException(400,"固定版本必须使用指定资料模式");
        scopeResolver.validateSelection(selection,scope,user);
        if("SELECTED".equals(normalized)&&scope.collectionIds().isEmpty()&&scope.documentIds().isEmpty()&&!selection.pinned())throw new BizException(400,"请选择至少一个知识库或文档");
        session.setKnowledgeMode(normalized);
        if(selection.pinned())session.setAnswerMode("LOCAL");
        var pinnedLabels=selection.pinned()?selection.versionIds().stream().map(documentMapper::selectById).map(d->d.getFilename()+" · v"+(d.getVersionNumber()==null?1:d.getVersionNumber())).toList():List.of();
        try{session.setKnowledgeSelectionJson(json.writeValueAsString(Map.of("collectionIds",scope.collectionIds(),"documentIds",scope.documentIds(),"versionSelection",selection,"versionLabels",pinnedLabels)));}catch(Exception e){throw new IllegalStateException(e);}
        session.setKnowledgeRouteJson(null);
        sessions.update(null,new LambdaUpdateWrapper<ChatSession>().eq(ChatSession::getId,session.getId()).eq(ChatSession::getUserId,user)
                .set(ChatSession::getKnowledgeMode,normalized).set(selection.pinned(),ChatSession::getAnswerMode,"LOCAL").set(ChatSession::getKnowledgeSelectionJson,session.getKnowledgeSelectionJson()).set(ChatSession::getKnowledgeRouteJson,null));
    }
    private void validate(RetrievalScope scope,String user){
        for(String id:scope.collectionIds()){var row=collectionMapper.selectById(id);if(row==null||!user.equals(row.getUserId()))throw BizException.notFound("知识库不存在");}
        for(String id:scope.documentIds()){var row=documentMapper.selectById(id);if(row==null||!user.equals(row.getUserId()))throw BizException.notFound("文档不存在");if(!scope.collectionIds().isEmpty()&&!scope.collectionIds().contains(row.getCollectionId()))throw new BizException(400,"文档不在所选知识库中");}
    }
    public VersionSelection selectionFrom(String raw){
        if(raw==null||raw.isBlank())return VersionSelection.follow();
        try{var node=json.readTree(raw).get("versionSelection");return node==null||node.isNull()?VersionSelection.follow():json.treeToValue(node,VersionSelection.class);}
        catch(Exception e){throw new BizException(400,"版本选择格式无效");}
    }
    private RetrievalScope scopeFrom(String raw){
        if(raw==null||raw.isBlank())return RetrievalScope.all();
        try{var node=json.readTree(raw);var collections=new ArrayList<String>();var documents=new ArrayList<String>();node.path("collectionIds").forEach(n->collections.add(n.asText()));node.path("documentIds").forEach(n->documents.add(n.asText()));return new RetrievalScope(collections,documents,false);}catch(Exception e){throw new BizException(400,"资料范围格式无效");}
    }
    private RetrievalScope currentVersions(RetrievalScope scope,String user){
        if(scope.documentIds().isEmpty())return scope;
        var ids=new ArrayList<String>();
        for(String id:scope.documentIds()){
            var chosen=documentMapper.selectById(id);
            if(chosen==null||!user.equals(chosen.getUserId()))throw BizException.notFound("文档不存在");
            String active=chosen.getLogicalDocumentId()==null?id:documentMapper.activeVersionId(id,user);
            if(active==null)return RetrievalScope.none();
            ids.add(active);
        }
        return new RetrievalScope(scope.collectionIds(),ids,false);
    }
    public Turn prepare(ChatSession session,String user,String question,List<ChatMessage> history){
        return prepare(session,user,question,history,null);
    }
    public Turn prepare(ChatSession session,String user,String question,List<ChatMessage> history,EvidencePlan restored){
        return prepare(session,user,question,history,restored,null);
    }
    public Turn prepare(ChatSession session,String user,String question,List<ChatMessage> history,EvidencePlan restored,ComparisonEvidence.Plan restoredComparison){
        return prepare(session,user,question,history,restored,restoredComparison,false,false);
    }
    public Turn prepare(ChatSession session,String user,String question,List<ChatMessage> history,EvidencePlan restored,ComparisonEvidence.Plan restoredComparison,boolean attachmentOnly,boolean mixed){
        var selection=selectionFrom(session.getKnowledgeSelectionJson());
        boolean pinned=selection.pinned();
        attachmentOnly=attachmentOnly&&!pinned;
        long start=System.nanoTime();var turn=new Turn();turn.user=user;turn.mode=Objects.toString(session.getKnowledgeMode(),"AUTO");
        if(attachmentOnly)turn.mode="NONE";
        boolean researchMode="SELECTED".equals(turn.mode)&&session.getSystemPrompt()!=null
                &&session.getSystemPrompt().startsWith("[AIASSISTANT_RESEARCH_V1]");
        boolean ordinary="AUTO".equals(turn.mode)&&(CalendarQuestion.ordinary(question)||SMALLTALK.matcher(question.trim()).matches()||SIMPLE_TASK.matcher(question.trim()).find())&&!DOC_INTENT.matcher(question).find()&&!ONLY.matcher(question).find()&&!NAMED_FILE.matcher(question).find();
        var catalog="NONE".equals(turn.mode)||ordinary?new KnowledgeCatalogService.Catalog(Map.of(),List.of()):catalogs.get(user);turn.names=catalog.names();Choice choice;
        var follow=attachmentOnly||mixed?null:examFollowup(session,question,catalog);
        String routeQuestion=follow==null?question:question+"（承接上一轮第"+follow.number()+"题"+(follow.support()?"，参考相关资料":"")+"）";
        if(attachmentOnly)choice=new Choice(RetrievalScope.none(),false,"attachment_only",null,question,null);
        else if(restored!=null)choice=new Choice(scopeResolver.restore(user,restored).scope(),true,"restored_versions",null,question,null);
        else if("NONE".equals(turn.mode)||NO_KNOWLEDGE.matcher(question).find())choice=new Choice(RetrievalScope.none(),false,"disabled",null,question,null);
        else if("SELECTED".equals(turn.mode)){
            var scope=scopeFrom(session.getKnowledgeSelectionJson());validate(scope,user);
            if(scope.collectionIds().isEmpty()&&scope.documentIds().isEmpty()&&!pinned)throw new BizException(400,"请选择至少一个知识库或文档");
            if(!pinned)scope=currentVersions(scope,user);else scopeResolver.validateSelection(selection,scope,user);
            choice=new Choice(scope,true,pinned?"pinned_version":"selected",null,
                    researchMode?question:selectedQuery(question,previousTopic(session,history,question)),null);
        }else if("ALL".equals(turn.mode))choice=new Choice(RetrievalScope.all(),false,"all",null,question,null);
        else choice=choose(session,routeQuestion,previousQuestion(history,question),catalog,turn.stats,user);
        // Explicit language may narrow, but never replace, a manually selected scope.
        var allowedSelection=choice.scope();
        boolean explicitScope=mixed? !namedCollections(routeQuestion,catalog).isEmpty() || !matchingDocuments(routeQuestion,catalog).isEmpty() || NAMED_FILE.matcher(nameKey(routeQuestion)).find() : explicitConstraint(routeQuestion,catalog);
        if(restored==null&&!choice.scope().disabled()&&!pinned&&!researchMode&&!"AUTO".equals(turn.mode)&&!"NONE".equals(turn.mode)&&explicitScope){
            var allowed=choice.scope();
            var scoped="SELECTED".equals(turn.mode)?within(catalog,allowed):catalog;
            Choice explicit=choose(session,routeQuestion,previousQuestion(history,question),scoped,turn.stats,user);
            if("missing_document".equals(explicit.reason())&&matchingDocuments(question,catalog).stream().anyMatch(d->!scoped.documents().contains(d)))
                explicit=new Choice(RetrievalScope.none(),true,"outside_selection","指定文档不在当前资料范围内，请调整范围。",question,null);
            if(explicit.strict()){
                if("SELECTED".equals(turn.mode)&&!explicit.scope().disabled()){
                    boolean outside=explicit.scope().documentIds().stream().anyMatch(id->!allowed.documentIds().isEmpty()&&!allowed.documentIds().contains(id))
                            ||explicit.scope().collectionIds().stream().anyMatch(id->!allowed.collectionIds().isEmpty()&&!allowed.collectionIds().contains(id));
                    if(outside)explicit=new Choice(RetrievalScope.none(),true,"outside_selection","指定文档不在当前资料范围内，请调整范围。",question,null);
                    else if(explicit.scope().documentIds().isEmpty()&&!allowed.documentIds().isEmpty()){
                        var narrower=new RetrievalScope(explicit.scope().collectionIds(),allowed.documentIds(),false);
                        explicit=new Choice(narrower,true,explicit.reason(),explicit.notice(),explicit.query(),null);
                    }
                }
                choice=explicit;
            }
        }
        if(restored==null&&!pinned&&!researchMode&&"SELECTED".equals(turn.mode)&&"selected".equals(choice.reason())
                &&(COLLECTION_ACCESS.matcher(question).find()||INVENTORY.matcher(question).find()))
            choice=new Choice(choice.scope(),true,"collection_topic",inventory(within(catalog,choice.scope()).ready()),question,null);
        var requested=choice.scope();
        Integer examNumber=ExamQuestionEvidence.plainNumber(routeQuestion);
        String clue=examNumber==null?ExamQuestionEvidence.quotedClue(routeQuestion):null;
        boolean wantsSupport=ExamQuestionEvidence.wantsSupport(routeQuestion)&&!ONLY.matcher(routeQuestion).find();
        String examTitle=null;
        if(!mixed&&(examNumber!=null||clue!=null)&&choice.notice()==null&&!requested.disabled()&&!researchMode&&(wantsSupport||ExamQuestionEvidence.standalone(routeQuestion))){
            var candidateDocs=restored==null?within(catalog,requested).ready():restored.versions().stream().map(v->new KnowledgeCatalogService.Document(v.documentId(),v.collectionId(),v.filename(),"READY",Set.of(),Set.of())).toList();
            var papers=candidateDocs.stream().filter(d->ExamQuestionEvidence.paperName(d.filename())).toList();
            var namedPapers=matchingDocuments(routeQuestion,new KnowledgeCatalogService.Catalog(Map.of(),papers));
            var paper=namedPapers.size()==1?namedPapers.get(0):papers.size()==1&&(candidateDocs.size()==1||wantsSupport)?papers.get(0):null;
            if(paper!=null){
                examTitle=paper.filename();
                // A general request for supporting material may open the exam's own library.
                // An explicit document selection or pinned version remains a hard boundary.
                if(wantsSupport&&restored==null&&!pinned&&requested.documentIds().size()==1){
                    var allowedIds="SELECTED".equals(turn.mode)?allowedSelection.documentIds():List.<String>of();
                    requested=new RetrievalScope(List.of(paper.collectionId()),allowedIds,false);
                }
            }
        }
        turn.evidencePlan=restored!=null&&!attachmentOnly?restored:scopeResolver.resolve(user,requested,pinned?selection:VersionSelection.follow());
        turn.scope=turn.evidencePlan.scope();turn.strict=choice.strict();turn.reason=choice.reason();turn.notice=choice.notice();turn.query=choice.query();
        if(restored==null&&pinned&&!researchMode&&turn.notice==null){
            var focus=ComparisonEvidence.focusPinned(question,turn.evidencePlan,history,session.getId());
            turn.evidencePlan=focus.evidence();turn.scope=turn.evidencePlan.scope();
            if(focus.notice()!=null)turn.notice=focus.notice();
        }
        turn.requestedFields=DocumentQuestion.fields(question,history,session.getId());
        if(!researchMode&&turn.requestedFields.active())turn.query=DocumentQuestion.query(question,turn.requestedFields,turn.evidencePlan);
        String finalExamTitle=examTitle;
        var examVersions=finalExamTitle==null?List.<EvidencePlan.Version>of():turn.evidencePlan.versions().stream().filter(v->nameKey(v.filename()).equals(nameKey(finalExamTitle))).toList();
        if(examVersions.size()==1){
            turn.examDocumentId=examVersions.get(0).documentId();turn.examQuestion=examNumber;turn.examSupportRequested=wantsSupport;
            if(clue!=null){
                turn.examQuestion=search.examClueNumber(clue,user,new RetrievalScope(List.of(),List.of(turn.examDocumentId),false,true),turn.stats);
                if(turn.examQuestion==null)turn.notice="在指定试卷里未能唯一定位这段题干。请补充更有辨识度的原句或题号。";
            }
        }
        if(follow!=null&&restored==null&&turn.notice==null&&!Objects.equals(follow.documentId(),turn.examDocumentId))
            turn.notice="上一题对应的试卷版本不在本轮范围内。请重新确认试卷和题号。";
        if(turn.examQuestion==null&&!researchMode&&!turn.scope.disabled()&&turn.notice==null){
            turn.comparison=restoredComparison==null?ComparisonEvidence.plan(question,history,session.getId(),turn.evidencePlan):ComparisonEvidence.restore(restoredComparison,turn.evidencePlan);
            if(turn.comparison.notice()!=null)turn.notice=turn.comparison.notice();
        }
        if(!turn.scope.disabled()){
            turn.attempted=true;
            int k="ALL".equals(turn.mode)?8:complex(question)?6:4;
            if(turn.notice!=null){turn.chunks=List.of();}
            else if(turn.examQuestion!=null){
                prepareExam(turn,clue!=null?"第"+turn.examQuestion+"题":routeQuestion);
            }
            else if(!turn.comparison.participants().isEmpty()){
                var selectedScope=turn.scope;
                var reusable=search.reuseEvidence(user,selectedScope,ComparisonEvidence.references(turn.comparison,history,session.getId(),turn.evidencePlan),turn.stats);
                var perDocument=new LinkedHashMap<String,List<KbChunk>>();turn.stats.comparisonDocuments=turn.comparison.participants().size();
                try{
                    for(var participant:turn.comparison.participants()){
                        turn.scope=new RetrievalScope(List.of(),List.of(participant.documentId()),false,selectedScope.resolved());
                        var found=new LinkedHashMap<String,KbChunk>();
                        search.focusedEvidence(turn.requestedFields,user,turn.scope,2,turn.stats).forEach(c->found.put(c.getId(),c));
                        reusable.stream().filter(c->participant.documentId().equals(c.getDocumentId())).limit(2).forEach(c->found.put(c.getId(),c));
                        if(found.isEmpty())retrieve(turn,participant.query(),2,null).forEach(c->found.putIfAbsent(c.getId(),c));
                        else search.lexical(participant.query(),user,turn.scope,1,turn.stats).forEach(h->found.putIfAbsent(h.chunk().getId(),h.chunk()));
                        var sourceId=participant.documentId();
                        perDocument.put(sourceId,found.values().stream().filter(c->user.equals(c.getUserId())&&sourceId.equals(c.getDocumentId())&&c.getContent()!=null&&c.getContent().length()<=1800).limit(3).toList());
                    }
                }finally{turn.scope=selectedScope;}
                // Round-robin preserves both sides before optional details, <=6 chunks/7200 chars.
                var balanced=new LinkedHashMap<String,KbChunk>();int chars=0;
                for(int row=0;row<3;row++)for(var rows:perDocument.values())if(row<rows.size()){
                    var chunk=rows.get(row);if(balanced.size()<6&&chars+chunk.getContent().length()<=7200&&!balanced.containsKey(chunk.getId())){balanced.put(chunk.getId(),chunk);chars+=chunk.getContent().length();}
                }
                turn.chunks=List.copyOf(balanced.values());turn.memo.put(turn.query,turn.chunks);
            }else if(researchMode&&!turn.scope.documentIds().isEmpty()&&turn.scope.documentIds().size()<=3){
                // A global top-k can be dominated by one document. Search each selected
                // document so comparison reports can see evidence and gaps per source.
                var selectedScope=turn.scope;
                var perDocument=new LinkedHashMap<String,KbChunk>();
                int perDocumentLimit=selectedScope.documentIds().size()==1?6:4;
                var selectedDocuments=catalog.documents().stream().filter(d->selectedScope.documentIds().contains(d.id())).toList();
                var filenames=selectedDocuments.stream().map(KnowledgeCatalogService.Document::filename).toList();
                try{
                    for(String documentId:selectedScope.documentIds()){
                        turn.scope=new RetrievalScope(List.of(),List.of(documentId),false,selectedScope.resolved());
                        String filename=selectedDocuments.stream().filter(d->d.id().equals(documentId)).map(KnowledgeCatalogService.Document::filename).findFirst().orElse("");
                        String focusedQuery=ResearchQuery.forDocument(turn.query,filename,filenames);
                        for(var chunk:retrieve(turn,focusedQuery,perDocumentLimit,null))perDocument.putIfAbsent(chunk.getId(),chunk);
                    }
                }finally{turn.scope=selectedScope;}
                turn.chunks=List.copyOf(perDocument.values());
                turn.memo.put(turn.query,turn.chunks);
            }else{
                var focused=researchMode?List.<KbChunk>of():search.focusedEvidence(turn.requestedFields,user,turn.scope,k,turn.stats);
                var combined=new LinkedHashMap<String,KbChunk>();
                focused.forEach(c->combined.put(c.getId(),c));
                retrieve(turn,turn.query,k,null).forEach(c->combined.putIfAbsent(c.getId(),c));
                turn.chunks=combined.values().stream().limit(k).toList();turn.memo.put(turn.query,turn.chunks);
            }

        }
        turn.stats.evidenceChars=turn.chunks.stream().mapToInt(c->c.getContent().length()).sum();turn.stats.elapsedMs=(System.nanoTime()-start)/1_000_000;
        turn.label=attachmentOnly?"仅对话附件":pinned?"固定版本 · "+turn.evidencePlan.versions().stream().map(v->v.filename()+" v"+v.versionNumber()).collect(java.util.stream.Collectors.joining("、")):label(turn,catalog);
        // Store only scope metadata. Previous questions come from session-owned history.
        var state=new LinkedHashMap<>(turn.view());
        String anchor=question;
        if("followup".equals(turn.reason)||"SELECTED".equals(turn.mode)&&!Objects.equals(turn.query,question)){
            anchor=previousTopic(session,history,question);
            if(anchor.isBlank())anchor=question;
        }
        state.put("anchor",anchor.substring(0,Math.min(160,anchor.length())));
        // Keep the scope boundary separate from the documents that happened to rank.
        state.put("requestedDocumentIds",turn.examDocumentId!=null?List.of(turn.examDocumentId):choice.scope().documentIds());
        if(!turn.chunks.isEmpty())state.put("usedDocumentIds",turn.chunks.stream().map(KbChunk::getDocumentId).distinct().toList());
        try{String raw=json.writeValueAsString(state);session.setKnowledgeRouteJson(raw);sessions.update(null,new LambdaUpdateWrapper<ChatSession>().eq(ChatSession::getId,session.getId()).eq(ChatSession::getUserId,user).set(ChatSession::getKnowledgeRouteJson,raw));}catch(Exception e){throw new IllegalStateException("保存资料范围失败",e);}
        return turn;
    }
    private void prepareExam(Turn turn,String question){
        var examScope=new RetrievalScope(List.of(),List.of(turn.examDocumentId),false,true);
        var exam=search.numberedQuestion(question,turn.user,examScope,2,turn.stats);
        var verified=ExamQuestionEvidence.excerpts(turn.examQuestion,exam);
        if(verified.isEmpty()){
            turn.notice=turn.stats.degraded?"当前无法完成题号定位，请稍后重试。":"本轮未能在指定试卷中定位第 "+turn.examQuestion+" 题的完整题干和选项。请核对题号，或指定页码帮助定位。";
            return;
        }
        turn.examExcerpts=verified.get().byChunk();turn.examMarkedAnswer=verified.get().answer();turn.examAnswerChunk=verified.get().answerChunk();
        var evidence=new ArrayList<>(exam);
        exam.forEach(c->turn.stats.candidate(c,"final",null,"verified_question_and_options"));
        if(turn.examSupportRequested){
            var others=turn.scope.documentIds().stream().filter(id->!id.equals(turn.examDocumentId)).toList();
            if(!others.isEmpty()){
                // Use the verified stem and its option text, not the generic filename/number or the marked answer.
                String text=exam.stream().map(c->turn.examExcerpts.get(c.getId())).filter(Objects::nonNull)
                        .collect(java.util.stream.Collectors.joining("\n"))
                        .replaceFirst("^第 [0-9]+ 题：","").replaceAll("(?m)^[\\t ]*(?:正确答案|参考答案)[^\\r\\n]*","");
                String lookup=text.substring(0,Math.min(550,text.length()));
                var saved=turn.scope;
                try{
                    turn.scope=new RetrievalScope(saved.collectionIds(),others,false,true);
                    var supporting=retrieve(turn,lookup,6,null);
                    var units=ExamSupportFit.units(text);var matches=new LinkedHashMap<String,Map<String,String>>();
                    var fitted=new ArrayList<Map.Entry<KbChunk,ExamSupportFit.Match>>();
                    for(var chunk:supporting)if(turn.user.equals(chunk.getUserId())&&turn.scope.contains(chunk)){
                        var match=ExamSupportFit.match(units,chunk.getContent());
                        if(match.isPresent())fitted.add(Map.entry(chunk,match.get()));
                        else turn.stats.candidate(chunk,"exam_support",null,"no_specific_topic_anchor");
                    }
                    fitted.stream().sorted(Comparator.comparingInt((Map.Entry<KbChunk,ExamSupportFit.Match> e)->e.getValue().strength()).reversed())
                            .limit(3).forEach(e->{evidence.add(e.getKey());matches.put(e.getKey().getId(),e.getValue().anchors());});
                    turn.examSupportAnchors=Map.copyOf(matches);
                    turn.examSupportChunks=evidence.size()-exam.size();
                }finally{turn.scope=saved;}
            }
        }
        turn.chunks=List.copyOf(evidence);turn.memo.put(turn.query,turn.chunks);
    }
    private record ExamFollowup(int number,String documentId,boolean support){}
    private ExamFollowup examFollowup(ChatSession session,String question,KnowledgeCatalogService.Catalog catalog){
        if(!OPTION_FOLLOWUP.matcher(question).find()||SHIFT.matcher(question).find()||question.matches("(?s).*(?:另一套|另一份|换题).*" )
                ||ExamQuestionEvidence.plainNumber(question)!=null||ExamQuestionEvidence.quotedClue(question)!=null||!matchingDocuments(question,catalog).isEmpty())return null;
        try{
            if(session.getKnowledgeRouteJson()==null)return null;
            var saved=json.readTree(session.getKnowledgeRouteJson()).path("examEvidence");
            int number=saved.path("number").asInt();String doc=saved.path("documentId").asText();
            if(number<1||doc.isBlank()||!saved.path("located").asBoolean())return null;
            return new ExamFollowup(number,doc,saved.path("supportRequested").asBoolean());
        }catch(Exception ignored){return null;}
    }
    public Choice choose(ChatSession session,String question,String previous,KnowledgeCatalogService.Catalog catalog,RetrievalStats stats,String user){
        var prior=scopeFrom(session.getKnowledgeRouteJson());
        if(previous.isBlank()||FOLLOWUP.matcher(previous).find())try{if(session.getKnowledgeRouteJson()!=null)previous=json.readTree(session.getKnowledgeRouteJson()).path("anchor").asText(previous);}catch(Exception ignored){}
        boolean priorStrict=false;try{priorStrict=session.getKnowledgeRouteJson()!=null&&json.readTree(session.getKnowledgeRouteJson()).path("strict").asBoolean();}catch(Exception ignored){}
        var namedCollections=namedCollections(question,catalog);
        var matched=matchingDocuments(question,catalog);
        String remainingNames=nameKey(question);
        for(var document:matched){String filename=nameKey(document.filename());remainingNames=remainingNames.replace(filename,"");if(baseName(filename).length()>=10)remainingNames=baseMention(baseName(filename)).matcher(remainingNames).replaceAll("");}
        if(NAMED_FILE.matcher(remainingNames).find())return new Choice(RetrievalScope.none(),true,"missing_document","未找到你指定的部分文档，请检查文件名或先导入。",question,null);
        if(ExamQuestionEvidence.vagueQuotedExercise(question)&&ExamQuestionEvidence.plainNumber(question)==null)
            return new Choice(RetrievalScope.none(),true,"ambiguous_exam","这段题干太短，无法确认是哪一道题。请补充题号或一段更有辨识度的原句。",question,null);
        Integer edition=ExamQuestionEvidence.edition(question);
        if(edition!=null&&question.matches("(?s).*(?:卷|模考|题).*")){
            var editions=matched.stream().filter(d->ExamQuestionEvidence.paperName(d.filename())&&edition.equals(ExamQuestionEvidence.edition(d.filename()))).toList();
            if(editions.size()>1)return new Choice(RetrievalScope.none(),true,"ambiguous_exam","该期有多份同季试卷。请指明完整试卷名或先选定其中一份。",question,null);
            if(editions.isEmpty()&&matched.stream().noneMatch(d->ExamQuestionEvidence.paperName(d.filename())))
                return new Choice(RetrievalScope.none(),true,"missing_document","当前资料范围内没有找到该期试卷。请核对试卷名或所选知识库。",question,null);
        }
        if(matched.isEmpty()&&!namedCollections.isEmpty()){
            var scope=new RetrievalScope(namedCollections,List.of(),false);
            var ready=catalog.ready().stream().filter(d->namedCollections.contains(d.collectionId())).toList();
            String notice=ready.isEmpty()?"指定知识库暂时没有可检索的文档。":null;
            if((COLLECTION_ACCESS.matcher(question).find()||INVENTORY.matcher(question).find())&&!ready.isEmpty())notice=inventory(ready);
            if(notice==null&&ready.size()>1&&ExamQuestionEvidence.plainNumber(question)!=null)notice=askExamName();
            return new Choice(scope,true,"collection_topic",notice,question,null);
        }
        if(!matched.isEmpty()&&!namedCollections.isEmpty()){
            var scopedMatches=matched.stream().filter(d->namedCollections.contains(d.collectionId())).toList();
            if(scopedMatches.stream().map(d->nameKey(d.filename())).distinct().count()!=matched.stream().map(d->nameKey(d.filename())).distinct().count())
                return new Choice(RetrievalScope.none(),true,"outside_selection","指定文档不在所指知识库中，请核对文档名称或知识库。",question,null);
            matched=scopedMatches;
        }
        if(matched.size()>1&&matched.stream().map(KnowledgeCatalogService.Document::filename).distinct().count()==matched.size()){
            if(matched.stream().anyMatch(d->!"READY".equals(d.status())))return new Choice(RetrievalScope.none(),true,"not_ready","指定文档尚未处理完成。",question,null);
            return new Choice(new RetrievalScope(matched.stream().map(KnowledgeCatalogService.Document::collectionId).toList(),matched.stream().map(KnowledgeCatalogService.Document::id).toList(),false),true,"document",null,question,null);
        }
        if(matched.size()>1){
            var qualified=matched.stream().filter(d->{String name=catalog.names().get(d.collectionId());return name!=null&&name.length()>=2&&question.toLowerCase(Locale.ROOT).contains(name.toLowerCase(Locale.ROOT));}).toList();
            if(qualified.size()==1)matched=qualified;
        }
        if(matched.size()>1){
            var inPrior=matched.stream().filter(d->prior.documentIds().contains(d.id())).toList();if(inPrior.size()==1)matched=inPrior;
        }
        if(matched.size()>1)return new Choice(RetrievalScope.none(),true,"ambiguous","找到多份同名文档，请注明知识库或版本。",question,null);
        if(matched.size()==1){var d=matched.get(0);if(!"READY".equals(d.status()))return new Choice(RetrievalScope.none(),true,"not_ready","指定文档尚未处理完成。",question,null);return new Choice(new RetrievalScope(List.of(d.collectionId()),List.of(d.id()),false),true,"document",DOC_STATUS.matcher(question).matches()?display(d)+"已可检索。":null,question,null);}
        if(NAMED_FILE.matcher(nameKey(question)).find())return new Choice(RetrievalScope.none(),true,"missing_document","未找到你指定的文档，请检查文件名或先导入。",question,null);
        boolean shifted=SHIFT.matcher(question).find();
        if(!shifted&&(REFERENCED_FILES.matcher(question).find()||ExamQuestionEvidence.plainNumber(question)!=null||ExamQuestionEvidence.quotedClue(question)!=null||FOLLOWUP.matcher(question).find()||CONTEXTUAL.matcher(question).find()||question.contains("知识库"))){
            var inherited=explicitPrior(session,catalog,prior);
            if(inherited!=null){
                String notice=null;
                if(FILE_REFERENCE_ONLY.matcher(question).matches()||REFERENCED_FILES.matcher(question).find()&&inherited.documentIds().size()<2)
                    notice="请告诉我这几份文档的名称，以及你想查的题号或问题。仅凭‘这几份’无法确认是哪几份。";
                else if(EXAM_ACCESS.matcher(question).find())notice="可以按试卷和题号检索已入库的题目。没有检索到某题时，只能说明本轮未定位到，不能据此判断整份试卷没有入库。";
                else if(INVENTORY.matcher(question).find())notice=inventory(within(catalog,inherited).ready());
                else if(ExamQuestionEvidence.plainNumber(question)!=null&&inherited.documentIds().size()!=1&&catalog.ready().stream().filter(d->inherited.collectionIds().contains(d.collectionId())).limit(2).count()>1)
                    notice=askExamName();
                return new Choice(inherited,true,"scoped_followup",notice,question,null);
            }
            if(REFERENCED_FILES.matcher(question).find())return new Choice(RetrievalScope.none(),true,"ambiguous","请告诉我这几份文档的名称，以及你想查的题号或问题。",question,null);
        }
        if(ExamQuestionEvidence.quotedClue(question)!=null){
            var papers=catalog.ready().stream().filter(d->ExamQuestionEvidence.paperName(d.filename())).toList();
            if(papers.size()==1){var d=papers.get(0);return new Choice(new RetrievalScope(List.of(d.collectionId()),List.of(d.id()),false),true,"document",null,question,null);}
            return new Choice(RetrievalScope.none(),true,"ambiguous_exam",askExamName(),question,null);
        }
        if(ExamQuestionEvidence.plainNumber(question)!=null){
            var ready=catalog.ready();
            if(ready.size()==1){var d=ready.get(0);return new Choice(new RetrievalScope(List.of(d.collectionId()),List.of(d.id()),false),true,"document",null,question,null);}
            return new Choice(RetrievalScope.none(),true,"ambiguous_exam",askExamName(),question,null);
        }
        boolean referring=THIS_DOC.matcher(question).find()&&DOC_INTENT.matcher(question).find();
        if((ONLY.matcher(question).find()&&DOC_INTENT.matcher(question).find())||referring){
            var candidates=catalog.ready().stream().filter(d->prior.documentIds().contains(d.id())).toList();
            if(candidates.isEmpty())candidates=catalog.ready().stream().filter(d->!question.toLowerCase(Locale.ROOT).contains("pdf")||d.filename().toLowerCase(Locale.ROOT).endsWith(".pdf")).toList();
            if(candidates.size()==1){var d=candidates.get(0);return new Choice(new RetrievalScope(List.of(d.collectionId()),List.of(d.id()),false),true,"document",null,question,null);}
            return new Choice(RetrievalScope.none(),true,"ambiguous","请注明要依据哪份文档，避免混用其他资料。",question,null);
        }
        if((CalendarQuestion.ordinary(question)||SMALLTALK.matcher(question.trim()).matches()||SIMPLE_TASK.matcher(question.trim()).find())&&!DOC_INTENT.matcher(question).find())return new Choice(RetrievalScope.none(),false,"ordinary",null,question,null);
        if(catalog.ready().isEmpty())return new Choice(RetrievalScope.none(),false,"empty",null,question,null);
        var queryTerms=RoutingTerms.query(question);var ranked=rank(question,catalog);
        if(!shifted&&FOLLOWUP.matcher(question).find()&&!prior.collectionIds().isEmpty()&&(!strong(ranked)||ranked.get(0).id().equals(prior.collectionIds().get(0)))){
            var valid=prior.collectionIds().stream().filter(catalog.names()::containsKey).toList();
            if(!valid.isEmpty())return new Choice(new RetrievalScope(valid,priorStrict?prior.documentIds():List.of(),false),priorStrict,"followup",null,previous.substring(0,Math.min(160,previous.length()))+"\n追问："+question,null);
        }
        if(strong(ranked)){
            var chosen=ranked.stream().filter(s->s.score()>=ranked.get(0).score()*.72).limit(multiSource(question)?3:1).map(Ranked::id).toList();
            return new Choice(new RetrievalScope(chosen,List.of(),false),false,"topic",null,question,null);
        }
        var probe=search.lexical(question,user,RetrievalScope.all(),16,stats);
        if(!probe.isEmpty()){
            var scores=new HashMap<String,Double>();
            for(var hit:probe){var content=RoutingTerms.query(hit.chunk().getContent());double overlap=queryTerms.stream().filter(content::contains).mapToDouble(t->RoutingTerms.ascii(t)?3:1).sum();scores.merge(hit.chunk().getCollectionId(),overlap,Math::max);}
            var sorted=scores.entrySet().stream().sorted(Map.Entry.<String,Double>comparingByValue().reversed()).toList();
            if(!sorted.isEmpty()&&sorted.get(0).getValue()>=2){double best=sorted.get(0).getValue();var ids=sorted.stream().filter(e->e.getValue()>=best*.72).limit(multiSource(question)?3:2).map(Map.Entry::getKey).toList();return new Choice(new RetrievalScope(ids,List.of(),false),false,"lexical",null,question,probe);}
            return new Choice(RetrievalScope.all(),false,"uncertain",null,question,probe);
        }
        if(DOC_INTENT.matcher(question).find()||!ranked.isEmpty()&&ranked.get(0).score()>0)return new Choice(RetrievalScope.all(),false,"semantic",null,question,null);
        return new Choice(RetrievalScope.all(),false,"semantic",null,question,null);
    }
    private record Ranked(String id,double score,int matched){}
    private List<Ranked> rank(String question,KnowledgeCatalogService.Catalog catalog){
        var ready=catalog.ready();var terms=RoutingTerms.query(question);var scores=new HashMap<String,Ranked>();var frequency=new HashMap<String,Integer>();
        for(var doc:ready)for(String term:terms)if(doc.terms().contains(term))frequency.merge(term,1,Integer::sum);
        for(var doc:ready){
            double score=0;int matched=0;
            for(String term:terms)if(doc.terms().contains(term)){matched++;double weight=RoutingTerms.ascii(term)?3:1;double idf=1+Math.log(1+(double)ready.size()/frequency.getOrDefault(term,1));score+=weight*idf*(doc.metadataTerms().contains(term)?1.5:1);}
            var value=new Ranked(doc.collectionId(),score,matched);var old=scores.get(doc.collectionId());if(old==null||score>old.score())scores.put(doc.collectionId(),value);
        }
        return scores.values().stream().filter(s->s.score()>0).sorted(Comparator.comparingDouble(Ranked::score).reversed().thenComparing(Ranked::id)).toList();
    }
    private static String nameKey(String text){return Normalizer.normalize(text,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
            .replace('《','[').replace('【','[').replace('「','[').replace('『','[')
            .replace('》',']').replace('】',']').replace('」',']').replace('』',']');}
    private static String baseName(String filename){return filename.replaceFirst("\\.(?:pdf|docx?|txt|md|xlsx?)$", "");}
    private static Pattern baseMention(String base){return Pattern.compile(Pattern.quote(base)+"(?=的|里|中|第|[^\\p{L}\\p{N}.]|$)");}
    private static List<KnowledgeCatalogService.Document> matchingDocuments(String query,KnowledgeCatalogService.Catalog catalog){
        String normalized=nameKey(query);
        var exact=catalog.documents().stream().filter(d->{
            if(d.filename().isBlank())return false;
            String name=nameKey(d.filename()),base=baseName(name);
            if(normalized.contains(name))return true;
            if(base.length()<10||base.equals(name))return false;
            if(baseMention(base).matcher(normalized).find())return true;
            var alias=Pattern.compile("^\\[([^\\]\\r\\n]{3,24})]").matcher(name);
            return alias.find()&&normalized.contains(alias.group());
        }).toList();
        if(exact.stream().anyMatch(d->ExamQuestionEvidence.paperName(d.filename()))||!query.matches("(?s).*(?:卷|模考|题).*"))return exact;
        Integer edition=ExamQuestionEvidence.edition(query);if(edition==null)return exact;
        var merged=new LinkedHashSet<>(exact);
        catalog.documents().stream().filter(d->ExamQuestionEvidence.paperName(d.filename())&&edition.equals(ExamQuestionEvidence.edition(d.filename()))).forEach(merged::add);
        return List.copyOf(merged);
    }
    private static List<String> namedCollections(String q,KnowledgeCatalogService.Catalog c){
        String normalized=nameKey(q);
        return c.names().entrySet().stream().filter(e->e.getValue()!=null&&e.getValue().strip().length()>=2&&normalized.contains(nameKey(e.getValue().strip())))
                .map(Map.Entry::getKey).sorted().toList();
    }
    private static KnowledgeCatalogService.Catalog within(KnowledgeCatalogService.Catalog catalog,RetrievalScope scope){
        var names=new LinkedHashMap<>(catalog.names());
        if(!scope.collectionIds().isEmpty())names.keySet().retainAll(scope.collectionIds());
        return new KnowledgeCatalogService.Catalog(names,catalog.documents().stream().filter(d->names.containsKey(d.collectionId())&&(scope.documentIds().isEmpty()||scope.documentIds().contains(d.id()))).toList());
    }
    private RetrievalScope explicitPrior(ChatSession session,KnowledgeCatalogService.Catalog catalog,RetrievalScope fallback){
        try{
            if(session.getKnowledgeRouteJson()==null)return null;
            var node=json.readTree(session.getKnowledgeRouteJson());
            if(!node.path("strict").asBoolean()||!Set.of("document","collection_topic","scoped_followup").contains(node.path("reason").asText()))return null;
            var collections=fallback.collectionIds().stream().filter(catalog.names()::containsKey).toList();
            if(collections.isEmpty())return null;
            var docs=new ArrayList<String>();
            if(node.has("requestedDocumentIds"))node.path("requestedDocumentIds").forEach(n->docs.add(n.asText()));
            else if("document".equals(node.path("reason").asText()))docs.addAll(fallback.documentIds());
            if(docs.stream().anyMatch(id->catalog.documents().stream().noneMatch(d->id.equals(d.id())&&collections.contains(d.collectionId()))))return null;
            return new RetrievalScope(collections,docs,false);
        }catch(Exception ignored){return null;}
    }
    private static String askExamName(){return "请告诉我是哪个试卷的第几题，以免把不同试卷的同号题混在一起。";}
    private static String display(KnowledgeCatalogService.Document doc){return "《"+doc.filename()+"》"+(doc.pages()!=null&&doc.pages()>0?"（"+doc.pages()+" 页）":"");}
    private static String inventory(List<KnowledgeCatalogService.Document> ready){
        if(ready.isEmpty())return "所选范围暂时没有可检索的文档。";
        return "所选范围有 "+ready.size()+" 份可检索文档"+(ready.size()>8?"，先列出前 8 份：":"：")+"\n"+
                ready.stream().sorted(Comparator.comparing(KnowledgeCatalogService.Document::filename)).limit(8).map(d->"- "+display(d)).collect(java.util.stream.Collectors.joining("\n"))+
                "\n\n可以继续指定文件、题号或问题。";
    }
    private boolean explicitConstraint(String q,KnowledgeCatalogService.Catalog c){return NAMED_FILE.matcher(nameKey(q)).find()||ONLY.matcher(q).find()&&DOC_INTENT.matcher(q).find()||THIS_DOC.matcher(q).find()&&DOC_INTENT.matcher(q).find()||REFERENCED_FILES.matcher(q).find()||ExamQuestionEvidence.plainNumber(q)!=null||ExamQuestionEvidence.quotedClue(q)!=null||ExamQuestionEvidence.vagueQuotedExercise(q)||EXAM_ACCESS.matcher(q).find()||INVENTORY.matcher(q).find()||!namedCollections(q,c).isEmpty()||!matchingDocuments(q,c).isEmpty();}
    private boolean strong(List<Ranked> ranked){return !ranked.isEmpty()&&ranked.get(0).score()>=4&&(ranked.get(0).matched()>=2||ranked.get(0).score()>=5)&&(ranked.size()==1||ranked.get(0).score()>=ranked.get(1).score()*1.25);}
    private static boolean multiSource(String q){return q.matches("(?s).*(对比|比较|各自|分别|两份|两本|跨知识库|不同|共同|联系|结合.*[和与、]).*");}
    private static boolean complex(String q){return multiSource(q)||q.matches("(?s).*(以及|有哪些|四个|五个|综述|总结|区别|和.*和).*")||q.length()>90;}
    private String previousQuestion(List<ChatMessage> history,String current){for(int i=history.size()-1;i>=0;i--){var m=history.get(i);if("user".equals(m.getRole())&&!current.equals(m.getContent()))return Objects.toString(m.getContent(),"");}return "";}
    private String previousTopic(ChatSession session,List<ChatMessage> history,String current){
        String previous=previousQuestion(history,current);
        if(!previous.isBlank()&&(FOLLOWUP.matcher(previous).find()||CONTEXTUAL.matcher(previous).find()))try{
            if(session.getKnowledgeRouteJson()!=null)previous=json.readTree(session.getKnowledgeRouteJson()).path("anchor").asText(previous);
        }catch(Exception ignored){}
        // Older sessions may already have saved an elliptical question as their anchor.
        if(FOLLOWUP.matcher(previous).find()||CONTEXTUAL.matcher(previous).find()){
            for(int i=history.size()-1;i>=0;i--){var message=history.get(i);
                if(!"user".equals(message.getRole())||message.getContent()==null||current.equals(message.getContent()))continue;
                String candidate=message.getContent();
                if(!FOLLOWUP.matcher(candidate).find()&&!CONTEXTUAL.matcher(candidate).find()){previous=candidate;break;}
                if(SHIFT.matcher(candidate).find())break;
            }
        }
        return previous;
    }
    private List<KbChunk> retrieve(Turn turn,String query,int k,List<HybridSearchService.LexicalHit> probe){
        String key=turn.user+":"+versions.current(turn.user)+":"+turn.scope+":"+(turn.evidencePlan==null?"":turn.evidencePlan.versions())+":"+k+":"+FolderPathService.digest(query.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var hit=results.get(key,()->{var chunks=List.copyOf(search.searchScoped(query,turn.user,turn.scope,k,turn.stats,probe));return new CachedRetrieval(chunks,turn.stats.degraded);},value->!value.degraded());
        turn.stats.degraded|=hit.value().degraded();
        if(hit.cached())turn.stats.retrievalCacheHits++;
        // Never hand shared cache entities to callers who may mutate them.
        var copies=hit.value().chunks().stream().map(chunk->{var copy=new KbChunk();org.springframework.beans.BeanUtils.copyProperties(chunk,copy);return copy;}).toList();
        if(hit.cached())copies.forEach(c->turn.stats.candidate(c,"cache",null,"cached_selected_no_new_rerank"));
        turn.memo.put(query,copies);return copies;
    }
    public List<KbChunk> toolSearch(Turn turn,String query,int k){
        if(turn==null||turn.scope.disabled()||turn.notice!=null)return List.of();
        if(turn.evidencePlan!=null)scopeResolver.restore(turn.user,turn.evidencePlan);
        if(turn.examQuestion!=null)return turn.chunks.stream().limit(Math.max(1,Math.min(k,6))).toList();
        if(turn.scope.documentIds().size()==1&&ExamQuestionEvidence.plainNumber(turn.query)!=null&&ExamQuestionEvidence.standalone(turn.query)&&!turn.chunks.isEmpty())
            return turn.chunks.stream().limit(Math.max(1,Math.min(k,6))).toList();
        if(turn.memo.containsKey(query))return turn.memo.get(query).stream().limit(Math.min(k,20)).toList();
        if(turn.extraSearches++>=2)return List.of();
        return retrieve(turn,query,Math.max(1,Math.min(k,6)),null);
    }
    private String label(Turn turn,KnowledgeCatalogService.Catalog catalog){
        if("NONE".equals(turn.mode))return "不使用知识库";
        String prefix="AUTO".equals(turn.mode)?"自动":"ALL".equals(turn.mode)?"全部资料":"指定资料";
        if(turn.strict&&!turn.scope.documentIds().isEmpty())return prefix+" · "+catalog.documents().stream().filter(d->turn.scope.documentIds().contains(d.id())).map(KnowledgeCatalogService.Document::filename).findFirst().orElse("指定文档");
        if(turn.scope.disabled())return prefix+" · "+(turn.strict?"待确认文档":"普通聊天");
        if(turn.scope.collectionIds().isEmpty())return prefix+" · "+(turn.chunks.isEmpty()?"未找到依据":"相关资料");
        return prefix+" · "+String.join("、",turn.scope.collectionIds().stream().map(id->catalog.names().getOrDefault(id,"知识库")).toList());
    }
}
