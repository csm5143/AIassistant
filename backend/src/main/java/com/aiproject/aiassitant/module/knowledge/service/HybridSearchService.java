package com.aiproject.aiassitant.module.knowledge.service;
import com.aiproject.aiassitant.module.knowledge.entity.KbChunk;
import com.aiproject.aiassitant.module.knowledge.mapper.KbChunkMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.embedding.EmbeddingModel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.net.URI;
import java.net.http.*;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;
@Slf4j
@Service
@RequiredArgsConstructor
public class HybridSearchService {
    private final EmbeddingModel embeddingModel;
    private final KbChunkMapper chunkMapper;
    private final org.springframework.jdbc.core.JdbcTemplate pgJdbcTemplate;
    private final ObjectMapper objectMapper=new ObjectMapper();
    private final HttpClient httpClient=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final BoundedTtlCache<String,List<Float>> embeddings=new BoundedTtlCache<>(512,Duration.ofMinutes(10));
    @Value("${ai.embedding.base-url:https://api.siliconflow.cn/v1}") private String embeddingBaseUrl;
    @Value("${ai.embedding.api-key:sk-placeholder}") private String embeddingApiKey;
    @Value("${ai.rag.hybrid.vector-top-k:10}") private int vectorTopK;
    @Value("${ai.rag.hybrid.bm25-top-k:10}") private int bm25TopK;
    @Value("${ai.rag.hybrid.rerank-model:BAAI/bge-reranker-v2-m3}") private String rerankModel;
    @Value("${ai.rag.hybrid.min-vector-score:0.3}") private double minVectorScore;
    @Value("${ai.rag.hybrid.min-rerank-score:0.15}") private double minRerankScore;
    public record LexicalHit(KbChunk chunk,double score){}
    /** Bounded local header recall inside an already resolved physical-version scope. */
    public List<KbChunk> focusedEvidence(DocumentQuestion.Fields fields,String user,RetrievalScope scope,int k,RetrievalStats stats){
        String pattern=DocumentQuestion.anchorPattern(fields);
        if(pattern==null||user==null||scope.disabled()||!scope.resolved()||scope.documentIds().isEmpty()||scope.documentIds().size()>3||k<1)return List.of();
        var found=new LinkedHashMap<String,KbChunk>();
        for(String doc:scope.documentIds()){
            stats.lexicalQueries++;
            var rows=chunkMapper.focusedSectionsResolved(pattern,user,List.of(doc));if(rows==null)continue;
            rows.stream().filter(c->user.equals(c.getUserId())&&scope.contains(c)&&doc.equals(c.getDocumentId())&&c.getContent()!=null&&!c.getContent().isBlank()&&c.getContent().length()<=1800)
                    .limit(Math.min(k,3)).forEach(c->found.putIfAbsent(c.getId(),c));
        }
        return List.copyOf(found.values());
    }
    /** Rehydrate server-owned historical citations without embedding/model I/O. */
    public List<KbChunk> reuseEvidence(String user,RetrievalScope scope,List<ComparisonEvidence.Reference> references,RetrievalStats stats){
        if(user==null||scope.disabled()||!scope.resolved()||scope.documentIds().isEmpty()||references.isEmpty())return List.of();
        var refs=references.stream().filter(r->scope.documentIds().contains(r.documentId())).limit(6).toList();if(refs.isEmpty())return List.of();
        var q=new LambdaQueryWrapper<KbChunk>().eq(KbChunk::getUserId,user).in(KbChunk::getId,refs.stream().map(ComparisonEvidence.Reference::chunkId).toList())
                .in(KbChunk::getDocumentId,scope.documentIds()).inSql(KbChunk::getDocumentId,"SELECT id FROM kb_document WHERE status='READY'");
        stats.evidenceReuseQueries++;
        var rows=chunkMapper.selectList(q);if(rows==null)return List.of();
        var result=new LinkedHashMap<String,KbChunk>();
        for(var ref:refs)for(var row:rows)if(user.equals(row.getUserId())&&scope.contains(row)&&ref.chunkId().equals(row.getId())&&ref.documentId().equals(row.getDocumentId())
                &&row.getContent()!=null&&row.getContent().length()<=1800&&ref.chunkHash().equals(FolderPathService.digest(row.getContent().getBytes(java.nio.charset.StandardCharsets.UTF_8))))result.putIfAbsent(row.getId(),row);
        stats.reusedEvidenceChunks+=result.size();return List.copyOf(result.values());
    }
    private record Scored(String id,double score){}
    public List<KbChunk> search(String query,String user,String collection,int k){return searchLegacy(query,user,RetrievalScope.collection(collection),k,new RetrievalStats());}
    public List<KbChunk> searchAll(String query,String user,int k){return search(query,user,null,k);}
    public List<KbChunk> searchLegacy(String query,String user,RetrievalScope scope,int k,RetrievalStats stats){return measured(query,user,scope,k,stats,false,null);}
    public List<KbChunk> searchScoped(String query,String user,RetrievalScope scope,int k,RetrievalStats stats,List<LexicalHit> probe){return measured(query,user,scope,k,stats,true,probe);}
    private List<KbChunk> measured(String query,String user,RetrievalScope scope,int k,RetrievalStats stats,boolean cached,List<LexicalHit> probe){
        long start=System.nanoTime();
        try{
            if(query==null||query.isBlank()||scope.disabled())return List.of();
            if(user==null||user.isBlank()||k<1||k>20)throw new IllegalArgumentException("Invalid search parameters");
            if(!scope.resolved()){
                var ready=chunkMapper.readyDocumentIds(user,scope.collectionIds(),scope.documentIds());
                if(ready==null||ready.isEmpty())return List.of();
                if(ready.size()>1000)throw new com.aiproject.aiassitant.common.BizException(400,"资料范围超过1000份文档，请缩小范围");
                scope=new RetrievalScope(scope.collectionIds(),ready,false,true);
                probe=null; // A probe from outside this physical-version snapshot cannot be reused.
            }
            return retrieve(normalizeQuery(query),user,scope,k,stats,cached,probe);
        }finally{stats.elapsedMs+=(System.nanoTime()-start)/1_000_000;}
    }
    private List<KbChunk> retrieve(String query,String user,RetrievalScope scope,int k,RetrievalStats stats,boolean cached,List<LexicalHit> probe){
        var numbered=numberedQuestion(query,user,scope,k,stats);
        if(!numbered.isEmpty()&&ExamQuestionEvidence.standalone(query)){
            numbered.forEach(c->stats.candidate(c,"final",null,"verified_question_and_options"));
            return numbered;
        }
        var parallel=splitParallelQuestion(query);
        // Decomposed questions share ONE semantic embedding and rerank batch.
        // Branches add bounded local lexical recall, rather than recursively
        // duplicating remote calls for every conjunction in an ordinary question.
        var vector=vector(query,user,scope,vectorTopK,stats,cached);
        List<Scored> lexical;
        if(probe!=null)lexical=probe.stream().filter(h->scope.contains(h.chunk())).limit(bm25TopK).map(h->new Scored(h.chunk().getId(),h.score())).toList();
        else lexical=lexicalScores(query,user,scope,bm25TopK,stats,cached);
        var fused=fuse(vector,lexical);
        if(!parallel.isEmpty()){
            var combined=new LinkedHashMap<String,Scored>();
            for(String part:parallel)lexicalScores(part,user,scope,3,stats,cached)
                    .forEach(hit->combined.putIfAbsent(hit.id(),hit));
            fused.forEach(hit->combined.putIfAbsent(hit.id(),hit));fused=new ArrayList<>(combined.values());
        }
        var structure=structure(query,user,scope,stats);
        var exact=exactAnchors(query,user,scope,stats);
        if(!exact.isEmpty()) {
            var combined=new LinkedHashMap<String,Scored>();
            exact.forEach(c->combined.put(c.getId(),new Scored(c.getId(),1)));
            fused.forEach(c->combined.putIfAbsent(c.id(),c));fused=new ArrayList<>(combined.values());
        }
        if(!structure.isEmpty()){
            var combined=new LinkedHashMap<String,Scored>();
            structure.forEach(c->combined.putIfAbsent(c.getId(),new Scored(c.getId(),1)));
            fused.forEach(hit->combined.putIfAbsent(hit.id(),hit));fused=new ArrayList<>(combined.values());
        }
        List<KbChunk> anchoredTables=List.of();
        // A named table is a useful local structural anchor. Repeated model names
        // in other table headers must not crowd its rows out of candidate recall.
        // This adds bounded SQL recall to the existing single rerank request.
        String tablePattern=tableReferencePattern(query);
        if(tablePattern!=null) {
            var candidates=new LinkedHashMap<String,Scored>();
            var tableHits=tableScores(query,tablePattern,user,scope,stats);
            anchoredTables=load(tableHits,8,user,scope);
            tableHits.forEach(hit->candidates.put(hit.id(),hit));
            fused.forEach(hit->candidates.putIfAbsent(hit.id(),hit));
            fused=new ArrayList<>(candidates.values());
        }
        if(fused.isEmpty())return numbered;
        var ranked=load(rerank(query,fused,Math.min(k*3,fused.size()),user,scope,stats),k,user,scope);
        // A low semantic score alone must not discard an exact, multi-phrase
        // lookup. Require independent quoted anchors, never a blanket fallback.
        if(ranked.isEmpty())ranked=quotedFallback(query,load(fused,Math.min(30,fused.size()),user,scope),k);
        ranked=prioritizeTableRows(query,anchoredTables,ranked,k);
        ranked=prioritizeStructure(query,structure,ranked,k);
        var preferred=new LinkedHashMap<String,KbChunk>();
        numbered.forEach(c->preferred.putIfAbsent(c.getId(),c));
        exact.forEach(c->{preferred.putIfAbsent(c.getId(),c);stats.candidate(c,"exact",null,"verified_anchor");});
        ranked.forEach(c->preferred.putIfAbsent(c.getId(),c));ranked=preferred.values().stream().limit(k).toList();
        ranked=supplementExerciseContinuation(query,ranked,user,scope,k,stats);
        var focus=scope.documentIds().size()==1?EvidenceFocus.close(query,exact,ranked):Optional.<List<KbChunk>>empty();
        if(focus.isPresent()&&focus.get().size()<=k){
            var kept=focus.get();
            ranked.stream().filter(c->kept.stream().noneMatch(x->x.getId().equals(c.getId()))).forEach(c->stats.candidate(c,"focus",null,"outside_complete_exercise"));
            stats.evidenceFocusPruned+=ranked.size()-kept.size();stats.evidenceFocusQueries++;ranked=kept;
        }else{
        ranked=supplementPageContinuation(query,ranked,user,scope,k,stats);
        ranked=supplementSparsePage(ranked,user,scope,k,stats);
        }
        ranked.forEach(c->stats.candidate(c,"final",null,"selected_within_budget"));return ranked;
    }

    List<KbChunk> numberedQuestion(String query,String user,RetrievalScope scope,int k,RetrievalStats stats){
        Integer number=ExamQuestionEvidence.plainNumber(query);
        if(number==null||!scope.resolved()||scope.documentIds().size()!=1)return List.of();
        String doc=scope.documentIds().get(0);
        try{
            stats.lexicalQueries++;
            var rows=chunkMapper.numberedQuestionResolved(ExamQuestionEvidence.sqlPattern(number),user,List.of(doc));
            if(rows==null||rows.size()>8)return List.of();
            var stem=ExamQuestionEvidence.unique(number,rows.stream().filter(c->user.equals(c.getUserId())&&doc.equals(c.getDocumentId())&&scope.contains(c)).toList());
            if(stem.isEmpty())return List.of();
            var seed=stem.get().chunk();
            if(ExamQuestionEvidence.complete(stem.get().text()))return List.of(seed);
            if(k<2||seed.getOrdinal()==null)return List.of();
            stats.lexicalQueries++;
            var next=chunkMapper.selectList(new LambdaQueryWrapper<KbChunk>().eq(KbChunk::getUserId,user).eq(KbChunk::getDocumentId,doc)
                    .eq(KbChunk::getOrdinal,seed.getOrdinal()+1).inSql(KbChunk::getDocumentId,"SELECT id FROM kb_document WHERE status='READY'").last("LIMIT 2"));
            return next!=null&&next.size()==1&&scope.contains(next.get(0))&&ExamQuestionEvidence.continues(stem.get(),next.get(0))?List.of(seed,next.get(0)):List.of();
        }catch(Exception e){stats.degraded=true;log.warn("Numbered question recall unavailable: {}",e.getClass().getSimpleName());return List.of();}
    }
    Integer examClueNumber(String clue,String user,RetrievalScope scope,RetrievalStats stats){
        if(clue==null||!scope.resolved()||scope.documentIds().size()!=1)return null;
        String doc=scope.documentIds().get(0);
        try{
            stats.lexicalQueries++;
            var rows=chunkMapper.numberedQuestionResolved(ExamQuestionEvidence.clueSql(clue),user,List.of(doc));
            if(rows==null||rows.size()>8)return null;
            return ExamQuestionEvidence.identifyClue(clue,rows.stream().filter(c->user.equals(c.getUserId())&&scope.contains(c)).toList());
        }catch(Exception e){stats.degraded=true;log.warn("Exam clue recall unavailable: {}",e.getClass().getSimpleName());return null;}
    }

    private List<KbChunk> exactAnchors(String query,String user,RetrievalScope scope,RetrievalStats stats){
        var plan=RetrievalAnchors.plan(query);
        if(plan==null||!scope.resolved()||scope.documentIds().isEmpty()||scope.documentIds().size()>3)return List.of();
        var found=new ArrayList<KbChunk>();
        for(String doc:scope.documentIds())try{
            stats.lexicalQueries++;
            var rows=chunkMapper.exactAnchorsResolved(plan.sqlPattern(),user,List.of(doc));
            if(rows!=null){
                stats.anchorScanRows+=rows.size();
                if(rows.size()>512){stats.anchorScanTruncated++;continue;}
                found.addAll(RetrievalAnchors.select(plan,rows.stream().filter(c->user.equals(c.getUserId())&&scope.contains(c)&&doc.equals(c.getDocumentId())).toList()));
            }
        }catch(Exception e){stats.degraded=true;log.warn("Exact anchor recall unavailable: {}",e.getClass().getSimpleName());}
        return found.stream().limit(4).toList();
    }
    private List<KbChunk> supplementExerciseContinuation(String query,List<KbChunk> ranked,String user,RetrievalScope scope,int k,RetrievalStats stats){
        var plan=RetrievalAnchors.plan(query);
        if(plan==null||plan.number()==null||ranked.isEmpty()||!scope.resolved()||k<2)return ranked;
        var result=new LinkedHashMap<String,KbChunk>();
        for(var seed:ranked.stream().limit(2).toList()){
            result.putIfAbsent(seed.getId(),seed);
            String text=Objects.toString(seed.getContent(),"");
            var number=java.util.regex.Pattern.compile("^[\\s#]*0?"+plan.number()+"[.、．]",java.util.regex.Pattern.MULTILINE).matcher(text);
            int questionStart=-1;while(number.find())questionStart=number.start();
            if(questionStart<0||seed.getOrdinal()==null||seed.getSourcePage()==null)continue;
            String tail=text.substring(questionStart);
            if(!java.util.regex.Pattern.compile("(?:^|\\n)A[.、．]",java.util.regex.Pattern.MULTILINE).matcher(tail).find()
                    ||java.util.regex.Pattern.compile("(?:^|\\n)D[.、．]",java.util.regex.Pattern.MULTILINE).matcher(tail).find()
                    ||java.util.regex.Pattern.compile("\\n\\s*"+(plan.number()+1)+"[.、．]").matcher(tail).find())continue;
            stats.lexicalQueries++;
            var q=new LambdaQueryWrapper<KbChunk>().eq(KbChunk::getUserId,user).eq(KbChunk::getDocumentId,seed.getDocumentId())
                    .eq(KbChunk::getOrdinal,seed.getOrdinal()+1).inSql(KbChunk::getDocumentId,"SELECT id FROM kb_document WHERE status='READY'").last("LIMIT 1");
            try{
                var rows=chunkMapper.selectList(q);
                if(rows!=null)for(var row:rows)if(result.size()<k&&user.equals(row.getUserId())&&scope.contains(row)&&seed.getDocumentId().equals(row.getDocumentId())
                        &&Objects.equals(seed.getOrdinal()+1,row.getOrdinal())&&row.getSourcePage()!=null
                        &&row.getSourcePage()>=seed.getSourcePage()&&row.getSourcePage()<=seed.getSourcePage()+1&&RetrievalAnchors.eligible(row)){
                    // The next chunk must begin with missing option labels, before another question.
                    if(RetrievalAnchors.continuesOptions(tail,row.getContent())){
                        result.putIfAbsent(row.getId(),row);stats.candidate(row,"continuation",null,"adjacent_missing_options");
                    }
                }
            }catch(Exception e){stats.degraded=true;log.warn("Exercise continuation unavailable: {}",e.getClass().getSimpleName());}
        }
        ranked.forEach(c->result.putIfAbsent(c.getId(),c));return result.values().stream().limit(k).toList();
    }

    static List<String> quotedAnchors(String query){
        var matcher=java.util.regex.Pattern.compile("[\"“「『]([^\"”」』\\r\\n]{3,60})[\"”」』]").matcher(query);
        var anchors=new LinkedHashSet<String>();
        while(matcher.find()&&anchors.size()<8){String anchor=compact(matcher.group(1));if(anchor.length()>=3)anchors.add(anchor);}
        // Nested variants of one phrase are one anchor, not two independent
        // matches (e.g. "initial state" and "initial state configuration").
        return anchors.stream().filter(a->anchors.stream().noneMatch(b->!a.equals(b)&&b.contains(a))).toList();
    }
    private static String compact(String text){return text.replaceAll("[\\s\\p{Z}]+","").toLowerCase(Locale.ROOT);}
    static List<KbChunk> quotedFallback(String query,List<KbChunk> candidates,int k){
        var anchors=quotedAnchors(query);if(anchors.size()<2)return List.of();
        return candidates.stream().filter(c->c.getContent()!=null)
                .filter(c->{String text=compact(c.getContent());return anchors.stream().filter(text::contains).count()>=2;})
                .limit(Math.min(2,k)).toList();
    }
    private List<KbChunk> supplementPageContinuation(String query,List<KbChunk> ranked,String user,RetrievalScope scope,int k,RetrievalStats stats){
        if(ranked.isEmpty()||quotedAnchors(query).isEmpty()||!scope.resolved())return ranked;
        var result=new LinkedHashMap<String,KbChunk>();ranked.stream().limit(Math.min(2,k)).forEach(c->result.put(c.getId(),c));
        int added=0;
        // PDF pages can span several overlapping chunks. Preserve a bounded
        // continuation, with its own source locator, rather than merge text or
        // substitute a similarly worded exercise on a different page.
        for(var seed:ranked.stream().limit(2).toList()){
            if(seed.getSourcePage()==null||seed.getOrdinal()==null||result.size()>=k||added>=2)continue;
            stats.lexicalQueries++;
            try{
                var q=new LambdaQueryWrapper<KbChunk>().eq(KbChunk::getUserId,user)
                        .eq(KbChunk::getDocumentId,seed.getDocumentId()).eq(KbChunk::getSourcePage,seed.getSourcePage())
                        .ne(KbChunk::getId,seed.getId()).between(KbChunk::getOrdinal,seed.getOrdinal()-1,seed.getOrdinal()+1)
                        .inSql(KbChunk::getDocumentId,"SELECT id FROM kb_document WHERE status='READY'")
                        .orderByAsc(KbChunk::getOrdinal).last("LIMIT 2");
                var rows=chunkMapper.selectList(q);
                if(rows!=null)for(var row:rows){
                    if(result.size()>=k||added>=2)break;
                    if(user.equals(row.getUserId())&&scope.contains(row)&&seed.getDocumentId().equals(row.getDocumentId())
                            &&Objects.equals(seed.getSourcePage(),row.getSourcePage())&&row.getOrdinal()!=null
                            &&Math.abs((long)row.getOrdinal()-seed.getOrdinal())==1&&row.getContent()!=null
                            &&row.getContent().length()<=1800&&!result.containsKey(row.getId())){
                        result.put(row.getId(),row);added++;break;
                    }
                }
            }catch(Exception e){stats.degraded=true;log.warn("Page continuation unavailable: {}",e.getClass().getSimpleName());}
        }
        ranked.forEach(c->result.putIfAbsent(c.getId(),c));return result.values().stream().limit(k).toList();
    }

    record QuestionAnchor(String headingPattern,String questionPattern,String answerPattern){}
    public static boolean numberedExerciseQuery(String query){return query!=null&&(questionAnchor(query)!=null||ExamQuestionEvidence.plainNumber(query)!=null||(RetrievalAnchors.plan(query)!=null&&RetrievalAnchors.plan(query).number()!=null));}
    static QuestionAnchor questionAnchor(String query){
        var number=java.util.regex.Pattern.compile("第\\s*([0-9]{1,3})\\s*题").matcher(query);
        var heading=java.util.regex.Pattern.compile("(?:专项卷|试卷|卷)\\s*([一二三四五六七八九十百零〇两0-9]{1,6})").matcher(query);
        if(!number.find()||!heading.find())return null;
        String volume=heading.group(1);
        while(heading.find())if(!volume.equals(heading.group(1)))return null; // Repeating the SAME volume is not ambiguity.
        int n=Integer.parseInt(number.group(1));if(n<1||n>999)return null;
        int group=(n-1)/5*5+1;
        return new QuestionAnchor("(?:专项卷|试卷|卷)[[:space:]]*"+volume+"(?![一二三四五六七八九十百零〇两0-9])",
                "^[[:space:]#]*0?"+n+"[.、．]",
                "(?:^|[[:space:]])0?"+group+"[[:space:]]*[~～—–-]");
    }
    private List<KbChunk> structure(String query,String user,RetrievalScope scope,RetrievalStats stats){
        var anchor=questionAnchor(query);if(anchor==null||scope.disabled()||!scope.resolved())return List.of();
        stats.lexicalQueries++;
        try{
            var rows=chunkMapper.structureSearchScopedResolved(anchor.headingPattern(),anchor.questionPattern(),anchor.answerPattern(),user,scope.collectionIds(),scope.documentIds());
            return rows==null?List.of():rows.stream().filter(c->user.equals(c.getUserId())&&scope.contains(c)).limit(12).toList();
        }catch(Exception e){stats.degraded=true;log.warn("Structural recall unavailable: {}",e.getClass().getSimpleName());return List.of();}
    }
    static List<KbChunk> prioritizeStructure(String query,List<KbChunk> candidates,List<KbChunk> ranked,int k){
        var anchor=questionAnchor(query);if(anchor==null)return ranked;
        // ICU's POSIX classes are used in SQL. Java equivalents retain the same
        // line boundaries for the small in-memory exact-anchor verification.
        String question=anchor.questionPattern().replace("[[:space:]#]","[\\s#]");
        String answer=anchor.answerPattern().replace("[[:space:]]","\\s");
        var result=new LinkedHashMap<String,KbChunk>();
        candidates.stream().filter(c->java.util.regex.Pattern.compile(question,java.util.regex.Pattern.MULTILINE).matcher(c.getContent()).find())
                .limit(1).forEach(c->result.putIfAbsent(c.getId(),c));
        candidates.stream().filter(c->java.util.regex.Pattern.compile(answer,java.util.regex.Pattern.MULTILINE).matcher(c.getContent()).find())
                .limit(1).forEach(c->result.putIfAbsent(c.getId(),c));
        ranked.forEach(c->result.putIfAbsent(c.getId(),c));
        return result.values().stream().limit(k).toList();
    }
    static boolean sparseOutline(KbChunk chunk){
        if(chunk.getSourcePage()==null||chunk.getContent()==null||chunk.getContent().length()>450)return false;
        var lines=chunk.getContent().lines().filter(s->!s.isBlank()).toList();
        if(lines.stream().filter(s->s.strip().matches("[A-D][.、．].*")).count()>=2)return false;
        return lines.size()>=10&&lines.stream().filter(s->s.strip().length()<=35).count()>=lines.size()*.8;
    }
    private List<KbChunk> supplementSparsePage(List<KbChunk> ranked,String user,RetrievalScope scope,int k,RetrievalStats stats){
        if(ranked.isEmpty()||!scope.resolved())return ranked;
        var result=new LinkedHashMap<String,KbChunk>();
        // Preserve the best hits and reserve at most two slots for a sparse
        // slide's adjacent explanation. No extra embedding or model request.
        ranked.stream().limit(Math.min(2,k)).forEach(c->result.put(c.getId(),c));
        int added=0;
        for(var seed:ranked.stream().limit(2).toList()){
            if(!sparseOutline(seed))continue;
            int before=added;
            for(int page:List.of(seed.getSourcePage()+1,seed.getSourcePage()-1)){
                if(page<1||added>=2||result.size()>=k)continue;
                stats.lexicalQueries++;
                try{
                    var q=new LambdaQueryWrapper<KbChunk>().eq(KbChunk::getUserId,user)
                            .eq(KbChunk::getDocumentId,seed.getDocumentId()).eq(KbChunk::getSourcePage,page)
                            .inSql(KbChunk::getDocumentId,"SELECT id FROM kb_document WHERE status='READY'")
                            .orderByAsc(KbChunk::getOrdinal).last("LIMIT 2");
                    var rows=chunkMapper.selectList(q);
                    if(rows!=null)for(var row:rows){
                        if(added>=2||result.size()>=k)break;
                        if(user.equals(row.getUserId())&&scope.contains(row)&&seed.getDocumentId().equals(row.getDocumentId())
                                &&Objects.equals(page,row.getSourcePage())&&row.getContent()!=null&&row.getContent().length()<=1800
                                &&!result.containsKey(row.getId())){
                            result.put(row.getId(),row);added++;
                            break;
                        }
                    }
                }catch(Exception e){stats.degraded=true;log.warn("Adjacent-page recall unavailable: {}",e.getClass().getSimpleName());}
                if(added>before)break; // Fair coverage: at most one neighbor per seed.
            }
        }
        ranked.forEach(c->result.putIfAbsent(c.getId(),c));
        return result.values().stream().limit(k).toList();
    }
    /** Explicit table+row names are precise evidence anchors, even if semantic reranking misses them. */
    static List<KbChunk> prioritizeTableRows(String query,List<KbChunk> tables,List<KbChunk> ranked,int k) {
        var preferred=new LinkedHashMap<String,KbChunk>();
        for(var chunk:tables) {
            var lines=chunk.getContent().lines().filter(line->line.strip().startsWith("|")).toList();
            for(int i=2;i<lines.size();i++) {
                String[] cells=lines.get(i).split("\\|",-1);
                if(cells.length<3)continue;
                String label=cells[1].strip();
                if(label.length()<2||label.length()>80||label.codePoints().noneMatch(Character::isLetter))continue;
                String exact="(?i)(?<![A-Za-z0-9_.+\\-])"+java.util.regex.Pattern.quote(label)+"(?![A-Za-z0-9_.+\\-])";
                if(java.util.regex.Pattern.compile(exact).matcher(query).find()) {preferred.putIfAbsent(chunk.getId(),chunk);break;}
            }
        }
        ranked.forEach(chunk->preferred.putIfAbsent(chunk.getId(),chunk));
        return preferred.values().stream().limit(k).toList();
    }
    private List<Scored> tableScores(String query,String pattern,String user,RetrievalScope scope,RetrievalStats stats) {
        stats.lexicalQueries++;
        try {
            var terms=RoutingTerms.query(query);
            var rows=scope.resolved()?chunkMapper.tableSearchScopedResolved(pattern,String.join(" ",terms),user,scope.collectionIds(),scope.documentIds(),8):chunkMapper.tableSearchScoped(pattern,String.join(" ",terms),user,scope.collectionIds(),scope.documentIds(),8);
            if(rows==null)return List.of();
            return rows.stream().map(row->new Scored((String)row.get("chunk_id"),row.get("score") instanceof Number n?n.doubleValue():0)).toList();
        }catch(Exception e){stats.degraded=true;log.warn("Table recall unavailable: {}",e.getMessage());return List.of();}
    }

    static String tableReferencePattern(String query) {
        var matcher=java.util.regex.Pattern.compile("(?i)(?:\\btable\\s*|表\\s*)([A-Z]?[1-9][0-9]*(?:\\.[0-9]+)?)(?![0-9A-Za-z]|\\.[0-9])").matcher(query);
        var references=new LinkedHashSet<String>();
        while(matcher.find())references.add(matcher.group(1).toUpperCase(Locale.ROOT));
        if(references.size()!=1)return null; // Preserve comparative queries across tables.
        String number=references.iterator().next().replace(".","\\.");
        return "^(?:Table[[:space:]]*|表[[:space:]]*)"+number+"([^[:alnum:].]|$)";
    }
    @org.springframework.transaction.annotation.Transactional(readOnly=true,isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public List<LexicalHit> lexical(String query,String user,RetrievalScope scope,int k,RetrievalStats stats){
        if(scope.disabled()||query==null||query.isBlank())return List.of();
        var scores=lexicalScores(normalizeQuery(query),user,scope,k,stats,true);
        var byId=new HashMap<String,Double>();scores.forEach(s->byId.put(s.id(),s.score()));
        return load(scores,k,user,scope).stream().map(c->new LexicalHit(c,byId.getOrDefault(c.getId(),0d))).toList();
    }
    private List<Scored> lexicalScores(String query,String user,RetrievalScope scope,int k,RetrievalStats stats,boolean modern){
        Collection<String> terms;
        if(modern)terms=RoutingTerms.query(query);
        else{
            var original=new ArrayList<String>();String clean=query.replaceAll("[^\\p{L}\\p{N}\\s]"," ").trim();
            for(String word:clean.split("\\s+"))if(word.matches("[\\p{IsHan}]{3,}")){for(int i=0;i<Math.min(word.length()-1,32);i++)original.add(word.substring(i,i+2));}else if(!word.isBlank())original.add(word);
            terms=original;
        }
        if(terms.isEmpty())return List.of();String boolQuery=String.join(" ",terms);stats.lexicalQueries++;
        try{
            var rows=scope.resolved()?chunkMapper.bm25SearchScopedResolved(boolQuery,user,scope.collectionIds(),scope.documentIds(),k):chunkMapper.bm25SearchScoped(boolQuery,user,scope.collectionIds(),scope.documentIds(),k);
            if(rows==null)return List.of();
            return rows.stream().map(row->new Scored((String)row.get("chunk_id"),row.get("score") instanceof Number n?n.doubleValue():0)).toList();
        }catch(Exception e){stats.degraded=true;log.warn("Lexical recall unavailable: {}",e.getMessage());return List.of();}
    }
    private List<Scored> vector(String query,String user,RetrievalScope scope,int k,RetrievalStats stats,boolean cached){
        try{
            // Partial vectors are visible in PostgreSQL before their document becomes READY.
            // Restrict recall up front so they cannot crowd completed documents out of topK.
            List<String> readyDocuments=scope.resolved()?chunkMapper.readyDocumentIdsResolved(user,scope.collectionIds(),scope.documentIds()):chunkMapper.readyDocumentIds(user,scope.collectionIds(),scope.documentIds());
            if(readyDocuments==null||readyDocuments.isEmpty())return List.of();
            java.util.function.Supplier<List<Float>> supplier=()->{
                stats.embeddingRequests++;var response=embeddingModel.embed(query);
                if(response.tokenUsage()!=null&&response.tokenUsage().totalTokenCount()!=null){stats.embeddingTokens+=response.tokenUsage().totalTokenCount();stats.reportedEmbeddingRequests++;}
                return List.copyOf(response.content().vectorAsList());
            };
            List<Float> embedding;
            if(cached){var hit=embeddings.get(user+":"+FolderPathService.digest(query.getBytes(java.nio.charset.StandardCharsets.UTF_8)),supplier);embedding=hit.value();if(hit.cached())stats.embeddingCacheHits++;}
            else embedding=supplier.get();
            String vector="["+embedding.stream().map(v->String.format(Locale.ROOT,"%.8f",v)).collect(Collectors.joining(","))+"]";
            var sql=new StringBuilder("SELECT chunk_id,1.0-(embedding <=> ?::vector) AS score FROM kb_vectors WHERE user_id=?");
            List<String> params=new ArrayList<>();params.add(user);append(sql,"collection_id",scope.collectionIds(),params);append(sql,"document_id",scope.documentIds(),params);
            sql.append(" AND document_id = ANY (?::varchar[])");
            sql.append(" ORDER BY embedding <=> ?::vector LIMIT ?");
            try(Connection conn=pgJdbcTemplate.getDataSource().getConnection();PreparedStatement ps=conn.prepareStatement(sql.toString())){
                int index=1;ps.setString(index++,vector);for(String param:params)ps.setString(index++,param);
                ps.setArray(index++,conn.createArrayOf("varchar",readyDocuments.toArray(String[]::new)));
                ps.setString(index++,vector);ps.setInt(index,k);
                var results=new ArrayList<Scored>();try(ResultSet rs=ps.executeQuery()){while(rs.next()){double score=rs.getDouble("score");if(score>=minVectorScore)results.add(new Scored(rs.getString("chunk_id"),score));}}return results;
            }
        }catch(Exception e){stats.degraded=true;log.warn("Vector recall unavailable: {}",e.getMessage());return List.of();}
    }
    private static void append(StringBuilder sql,String column,List<String> values,List<String> params){if(values.isEmpty())return;sql.append(" AND ").append(column).append(" IN (").append(String.join(",",Collections.nCopies(values.size(),"?"))).append(")");params.addAll(values);}
    private List<Scored> fuse(List<Scored> a,List<Scored> b){
        var scores=new HashMap<String,Double>();for(var list:List.of(a,b))for(int i=0;i<list.size();i++)scores.merge(list.get(i).id(),1d/(61+i),Double::sum);
        return scores.entrySet().stream().map(e->new Scored(e.getKey(),e.getValue())).sorted(Comparator.comparingDouble(Scored::score).reversed().thenComparing(Scored::id)).toList();
    }
    private List<Scored> rerank(String query,List<Scored> candidates,int topN,String user,RetrievalScope scope,RetrievalStats stats){
        if(embeddingApiKey==null||embeddingApiKey.isBlank()||"sk-placeholder".equals(embeddingApiKey))return candidates.stream().limit(topN).toList();
        var loaded=load(candidates,candidates.size(),user,scope);if(loaded.isEmpty())return List.of();
        var texts=loaded.stream().map(c->SourceDocumentParser.retrievalText(c.getContent(),c.getSourcePage(),c.getSourceTitle())).toList();
        try{
            var body=new LinkedHashMap<String,Object>();body.put("model",rerankModel);body.put("query",query);body.put("documents",texts);body.put("top_n",topN);body.put("max_chunks_per_doc",1);
            var request=HttpRequest.newBuilder().uri(URI.create(embeddingBaseUrl.replaceFirst("/v1$","")+"/v1/rerank")).timeout(Duration.ofSeconds(20))
                    .header("Content-Type","application/json").header("Authorization","Bearer "+embeddingApiKey).POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body))).build();
            stats.rerankRequests++;stats.rerankDocuments+=texts.size();stats.rerankInputChars+=texts.stream().mapToLong(String::length).sum();
            var response=httpClient.send(request,HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()!=200){stats.degraded=true;loaded.forEach(c->stats.candidate(c,"rerank",null,"http_failure_fallback"));log.warn("Rerank returned {}",response.statusCode());return candidates.stream().limit(topN).toList();}
            var tree=objectMapper.readTree(response.body());if(!tree.path("results").isArray()){stats.degraded=true;loaded.forEach(c->stats.candidate(c,"rerank",null,"malformed_response_fallback"));return candidates.stream().limit(topN).toList();}
            var result=new ArrayList<Scored>();
            var seen=new HashSet<Integer>();
            for(var row:tree.path("results")){int i=row.path("index").asInt(-1);double score=row.path("relevance_score").asDouble(Double.NaN);if(i>=0&&i<loaded.size()&&seen.add(i)){
                boolean pass=Double.isFinite(score)&&score>=minRerankScore;
                stats.candidate(loaded.get(i),"rerank",score,pass?"above_threshold":Double.isFinite(score)?"below_threshold":"invalid_score");
                if(pass)result.add(new Scored(loaded.get(i).getId(),score));
            }}
            for(int i=0;i<loaded.size();i++)if(!seen.contains(i))stats.candidate(loaded.get(i),"rerank",null,"not_returned");
            return result;
        }catch(Exception e){stats.degraded=true;loaded.forEach(c->stats.candidate(c,"rerank",null,"unavailable_fallback"));log.warn("Rerank unavailable: {}",e.getMessage());return candidates.stream().limit(topN).toList();}
    }
    private List<KbChunk> load(List<Scored> scores,int k,String user,RetrievalScope scope){
        if(scores.isEmpty()||scope.disabled())return List.of();
        var ids=scores.stream().map(Scored::id).distinct().limit(k).toList();
        var q=new LambdaQueryWrapper<KbChunk>().in(KbChunk::getId,ids).eq(KbChunk::getUserId,user).inSql(KbChunk::getDocumentId,"SELECT id FROM kb_document WHERE status='READY'"+(scope.resolved()?"":" AND active_version=TRUE"));
        if(!scope.collectionIds().isEmpty())q.in(KbChunk::getCollectionId,scope.collectionIds());if(!scope.documentIds().isEmpty())q.in(KbChunk::getDocumentId,scope.documentIds());
        var rows=chunkMapper.selectList(q);if(rows==null)return List.of();
        var positions=new HashMap<String,Integer>();for(int i=0;i<ids.size();i++)positions.putIfAbsent(ids.get(i),i);
        // Defense in depth: validate owner and scope even when mapper behavior changes.
        return rows.stream().filter(c->user.equals(c.getUserId())&&scope.contains(c)).sorted(Comparator.comparingInt(c->positions.getOrDefault(c.getId(),Integer.MAX_VALUE))).limit(k).toList();
    }
    static String normalizeQuery(String query) {
        String cleaned = RetrievalAnchors.subject(query).replaceFirst("^(请)?(根据|结合)(我)?(上传的|提供的)?(文档|资料|知识库)[，,；;：:\\s]*", "").trim();
        return cleaned.isBlank() ? query : cleaned;
    }

    static List<String> splitParallelQuestion(String query) {
        int separately = query.indexOf("分别");
        if (separately < 0) return List.of();
        int join = query.lastIndexOf("以及", separately);
        int joinLength = 2;
        if (join < 0) { join = query.lastIndexOf("和", separately); joinLength = 1; }
        if (join < 4) return List.of();
        String left = (query.substring(0, join) + query.substring(separately + 2)).trim();
        String right = (query.substring(join + joinLength, separately) + query.substring(separately + 2)).trim();
        if (left.length() < 4 || right.length() < 4) return List.of();
        return List.of(left, right);
    }

}
