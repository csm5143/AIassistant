package com.aiproject.aiassitant.module.knowledge.service;

import com.aiproject.aiassitant.common.BizException;
import com.aiproject.aiassitant.module.chat.entity.ChatMessage;
import com.aiproject.aiassitant.module.knowledge.entity.KbChunk;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.regex.Pattern;

/** Bounded, local planning. Conversation text identifies sources; it is never factual evidence. */
public final class ComparisonEvidence {
    private ComparisonEvidence() {}
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final Pattern COMPARE=Pattern.compile("(?i)比较|对比|对照|相比|相较|相差|差异|差值|少了|多了|条件.{0,8}(?:相同|一致)|口径.{0,8}(?:相同|一致)|compare|difference\\s+between");
    private static final Pattern REFER=Pattern.compile("(?i)刚才|之前|前一份|上一份|这两份|这三份|两份|三份|它们|二者|both|previous");
    private static final Pattern SHIFT=Pattern.compile("换个话题|换一个话题|另外一个问题|接下来问|现在聊|不聊.*了");
    private static final Pattern FILE=Pattern.compile("(?i)[\\p{L}\\p{N}_-]+\\.(?:pdf|docx?|txt|md|xlsx?)");
    public record Participant(String documentId,String filename,String query) {}
    public record Plan(List<Participant> participants,String notice) {
        public Plan {participants=List.copyOf(participants);}
        public boolean active(){return notice!=null||!participants.isEmpty();}
    }
    public record Reference(String chunkId,String documentId,String chunkHash) {}
    public record NamedScope(EvidencePlan evidence,String notice) {}
    public static Plan none(){return new Plan(List.of(),null);}
    private static Plan unclear(){return new Plan(List.of(),"请明确要比较哪两份或三份文件，并确保它们都在本轮资料范围内。不能用另一份资料替代缺失的一侧。");}
    private static boolean local(ChatMessage message,String session){return session!=null&&session.equals(message.getSessionId());}
    private record TitleHit(EvidencePlan.Version version,int start,int end) {}
    private static List<TitleHit> titleHits(String text,List<EvidencePlan.Version> versions){
        String lower=text.toLowerCase(Locale.ROOT);var hits=new ArrayList<TitleHit>();
        for(var v:versions)if(v.filename()!=null&&!v.filename().isBlank()){
            String name=v.filename().toLowerCase(Locale.ROOT);int offset=0,at;
            while((at=lower.indexOf(name,offset))>=0){hits.add(new TitleHit(v,at,at+name.length()));offset=at+name.length();}
        }
        return hits;
    }
    private static List<EvidencePlan.Version> named(String text,List<EvidencePlan.Version> versions){
        var hits=titleHits(text,versions);
        return hits.stream().filter(hit->hits.stream().noneMatch(other->other.start()<=hit.start()&&other.end()>=hit.end()&&other.end()-other.start()>hit.end()-hit.start()))
                .sorted(Comparator.comparingInt(TitleHit::start)).map(TitleHit::version).distinct().toList();
    }
    private static boolean unknownName(String text,List<EvidencePlan.Version> versions){
        var matcher=FILE.matcher(text);while(matcher.find()){
            int start=matcher.start(),end=matcher.end();
            if(titleHits(text,versions).stream().anyMatch(hit->hit.start()<=start&&hit.end()>=end))continue;
            String name=matcher.group().replaceFirst("^(?:请)?(?:现在改看|先只看|只根据|先看|只看|改看|根据|比较|对比|结合|与|和)","");
            if(versions.stream().noneMatch(v->v.filename()!=null&&v.filename().equalsIgnoreCase(name)))return true;
        }return false;
    }
    private static String positiveSources(String question){
        return Arrays.stream(question.split("(?<=[。！？!?;；，,\\n])")).filter(clause->!clause.matches("(?is)\\s*(?:请)?(?:不要|不用|别用|不使用|排除).*" )||!FILE.matcher(clause).find()).collect(java.util.stream.Collectors.joining());
    }
    /** Natural-language focus may narrow a pinned selection; it may never add a version. */
    public static NamedScope focusPinned(String question,EvidencePlan evidence){
        String requested=positiveSources(question);var direct=named(requested,evidence.versions());
        if(unknownName(requested,evidence.versions()))return new NamedScope(evidence,"指定文件不在当前固定版本范围内，请调整资料选择后再提问。");
        if(direct.isEmpty())return new NamedScope(evidence,null);
        if(direct.stream().map(EvidencePlan.Version::filename).distinct().count()!=direct.size())return new NamedScope(evidence,"当前固定版本中存在同名文件，请明确知识库或缩小资料选择。");
        var scope=new RetrievalScope(direct.stream().map(EvidencePlan.Version::collectionId).distinct().toList(),direct.stream().map(EvidencePlan.Version::documentId).toList(),false,true);
        return new NamedScope(new EvidencePlan(evidence.formatVersion(),evidence.userId(),evidence.selectionMode(),evidence.resolvedAt(),scope,direct),null);
    }
    public static NamedScope focusPinned(String question,EvidencePlan evidence,List<ChatMessage> history,String session){
        var explicit=focusPinned(question,evidence);
        if(explicit.notice()!=null||!named(positiveSources(question),evidence.versions()).isEmpty())return explicit;
        if(!question.matches("(?is).*(?:回到|切回|重新看|再看).{0,6}(?:第一份|最初那份|最开始那份).*"))return explicit;
        List<EvidencePlan.Version> first=List.of();
        for(var m:history){
            if(!local(m,session)||!"user".equals(m.getRole())||m.getContent()==null||question.equals(m.getContent()))continue;
            if(SHIFT.matcher(m.getContent()).find())first=List.of();
            if(first.isEmpty()&&m.getContent().matches("(?is).*(?:先只看|首先|先看|first).*"))first=named(positiveSources(m.getContent()),evidence.versions());
        }
        if(first.size()!=1)return new NamedScope(evidence,"无法明确“第一份”对应哪份当前可用文件，请指定文件名。");
        return focusPinned(first.get(0).filename(),evidence);
    }
    public static Plan plan(String question,List<ChatMessage> history,String session,EvidencePlan evidence){
        if(question==null||!COMPARE.matcher(question).find()||SHIFT.matcher(question).find()||evidence==null||evidence.scope().disabled())return none();
        if(question.matches("(?is).*(?:不要|不用|无需|不必)比较.*"))return none();
        String requested=positiveSources(question);
        var versions=evidence.versions();var direct=named(requested,versions);
        if(direct.isEmpty()&&!REFER.matcher(question).find()&&!question.matches("(?is).*(?:文件|文档|报告|documents|files).*"))return none();
        if(unknownName(requested,versions))return unclear();
        if(versions.size()<2&&!REFER.matcher(question).find())return none();
        if(direct.size()==1&&!REFER.matcher(question).find())return none(); // A comparison within one document.
        var chosen=new LinkedHashMap<String,EvidencePlan.Version>();direct.forEach(v->chosen.put(v.documentId(),v));
        var queries=new LinkedHashMap<String,String>();
        for(int i=history.size()-1,users=0;i>=0&&users<8;i--){
            var message=history.get(i);if(!local(message,session)||!"user".equals(message.getRole())||message.getContent()==null||question.equals(message.getContent()))continue;
            users++;String text=positiveSources(message.getContent());if(SHIFT.matcher(text).find()){if(chosen.size()<2)return unclear();break;}
            if(unknownName(text,versions)&&REFER.matcher(question).find()&&chosen.size()<2)return unclear();
            for(var v:named(text,versions)){
                queries.putIfAbsent(v.documentId(),text.substring(0,Math.min(600,text.length())));
                if(direct.size()<2&&REFER.matcher(question).find()&&chosen.size()<2)chosen.putIfAbsent(v.documentId(),v);
            }
            if(chosen.size()>=2)break;
        }
        // The recent-message window can drop the first named question after
        // several comparison turns. Reuse the latest server-recorded source
        // identities, never the earlier generated answer or its numeric facts.
        if(chosen.size()<2&&direct.size()<2&&REFER.matcher(question).find()){
            var previous=previousComparison(history,session,versions);
            if(previous.stream().map(EvidencePlan.Version::documentId).toList().containsAll(chosen.keySet()))
                previous.forEach(v->chosen.putIfAbsent(v.documentId(),v));
        }
        if(chosen.size()<2&&question.matches("(?is).*(?:这两份|两份资料|两份文件|两份报告|both documents).*" )&&versions.size()==2)versions.forEach(v->chosen.put(v.documentId(),v));
        if(chosen.size()<2||chosen.size()>3)return unclear();
        // Equal titles in different collections or revisions require explicit disambiguation.
        if(chosen.values().stream().anyMatch(v->versions.stream().filter(other->Objects.equals(v.filename(),other.filename())).count()>1))return unclear();
        var participants=new ArrayList<Participant>();
        for(var v:chosen.values()){
            String focus=queries.getOrDefault(v.documentId(),question);
            for(var other:versions)if(!other.documentId().equals(v.documentId())&&other.filename()!=null)focus=focus.replace(other.filename(),"");
            participants.add(new Participant(v.documentId(),v.filename(),"文件："+v.filename()+"\n检索主题："+focus+"\n比较要求："+question.substring(0,Math.min(1200,question.length()))));
        }
        return new Plan(participants,null);
    }
    private static List<EvidencePlan.Version> previousComparison(List<ChatMessage> history,String session,List<EvidencePlan.Version> allowed){
        for(int i=history.size()-1;i>=0;i--){
            var message=history.get(i);if(!local(message,session)||!"assistant".equals(message.getRole())||message.getExtra()==null)continue;
            try{
                var scope=JSON.readTree(message.getExtra()).path("knowledgeScope");var participants=scope.path("comparison").path("participants");
                if(!participants.isArray()||participants.size()<2||participants.size()>3)return List.of();
                var result=new LinkedHashMap<String,EvidencePlan.Version>();
                for(var participant:participants){
                    var matchingOld=new ArrayList<com.fasterxml.jackson.databind.JsonNode>();
                    for(var old:scope.path("versions"))if(participant.path("documentId").asText().equals(old.path("documentId").asText()))matchingOld.add(old);
                    if(matchingOld.size()!=1)return List.of();var old=matchingOld.get(0);
                    String root=old.path("logicalDocumentId").asText(old.path("documentId").asText()),filename=participant.path("filename").asText();
                    var current=allowed.stream().filter(v->Objects.equals(root,v.logicalDocumentId())&&Objects.equals(filename,v.filename())).toList();
                    if(current.size()!=1)return List.of();result.put(current.get(0).documentId(),current.get(0));
                }
                return result.size()==participants.size()?List.copyOf(result.values()):List.of();
            }catch(Exception ignored){return List.of();}
        }
        return List.of();
    }
    public static Plan restore(Plan plan,EvidencePlan evidence){
        if(plan==null)return none();
        if(plan.participants().size()>3||plan.participants().stream().map(Participant::documentId).distinct().count()!=plan.participants().size())throw new BizException(409,"比较任务依据无效，请重新提问");
        for(var p:plan.participants())if(p.query()==null||p.query().length()>3000||evidence.versions().stream().noneMatch(v->v.documentId().equals(p.documentId())&&Objects.equals(v.filename(),p.filename())))throw new BizException(409,"比较任务资料范围已变化，请重新提问");
        return plan;
    }
    public static List<Reference> references(Plan plan,List<ChatMessage> history,String session,EvidencePlan evidence){
        var result=new LinkedHashMap<String,Reference>();
        for(var p:plan.participants()){
            int count=0;
            var version=evidence.versions().stream().filter(v->v.documentId().equals(p.documentId())).findFirst().orElse(null);if(version==null)continue;
            for(int i=history.size()-1;i>=0&&count<2;i--){
                var message=history.get(i);if(!local(message,session)||!"assistant".equals(message.getRole())||message.getExtra()==null)continue;
                try{
                    var extra=JSON.readTree(message.getExtra());boolean sameVersion=false;
                    for(var old:extra.path("knowledgeScope").path("versions"))if(p.documentId().equals(old.path("documentId").asText())
                            &&version.contentHash()!=null&&version.contentHash().equals(old.path("contentHash").asText())
                            &&version.snapshotHash()!=null&&version.snapshotHash().equals(old.path("snapshotHash").asText()))sameVersion=true;
                    if(!sameVersion)continue;
                    for(var cite:extra.path("citations")){
                        if(count>=2)break;String id=cite.path("chunkId").asText(),hash=cite.path("chunkHash").asText();
                        if(p.documentId().equals(cite.path("documentId").asText())&&p.documentId().equals(cite.path("sourceVersion").asText())
                                &&"knowledge".equals(cite.path("sourceType").asText())&&!id.isBlank()&&hash.matches("[a-f0-9]{64}")&&!result.containsKey(id)){
                            result.put(id,new Reference(id,p.documentId(),hash));count++;
                        }
                    }
                }catch(Exception ignored){} // Malformed legacy metadata is not reusable evidence.
            }
        }
        return List.copyOf(result.values());
    }
    public static List<String> missing(Plan plan,List<KbChunk> chunks){
        var found=chunks.stream().map(KbChunk::getDocumentId).collect(java.util.stream.Collectors.toSet());
        return plan.participants().stream().filter(p->!found.contains(p.documentId())).map(Participant::filename).toList();
    }
    public static String hint(Plan plan,List<KbChunk> chunks){
        if(plan==null||!plan.active())return "";
        if(plan.notice()!=null)return plan.notice();
        String missing=String.join("、",missing(plan,chunks));
        return "【多文件比较】比较对象："+String.join("、",plan.participants().stream().map(Participant::filename).toList())+"。"
                +"先分别给出双方的原文事实，并紧跟各自本轮引用，再给出差值或异同。差值须引用两个输入来源，注明是根据原文数值计算；任一输入为约数时结果也保留约数。"
                +"不要预设两份文件采用相同或不同的统计或筛选口径：相同字段、相同标题或数字可相减不能证明条件相同。列出的条件项目不同也不证明实际条件相反；未列项目保持未知。条件未完整核对时只称为两份报告数值之差，明确实际口径是否一致尚无法确认，不宣称同口径增减；双方明确的互斥要求才能称该项条件冲突，单项相同不证明全部条件相同。"
                +"原文写明的排除项可以作为该文件的排除规则直接报告，与由数字计算出的差额分开；没有逐项人数对应时不能认定人数差的具体成因，也不能因缺少对应关系就否认文件给出了排除项。不把报告人物属性当作提问者身份。"
                +"历史回答只用于理解指代，历史引用编号不得沿用；引用只能使用本轮对应资料编号。"
                +(missing.isBlank()?"":"缺少可靠证据的对象："+missing+"。只能说明已知一侧和缺口，不能给出已完成双侧核对的比较结论。");
    }
    public static String sourceSwitchHint(String question,List<ChatMessage> history,String session,EvidencePlan current){
        if(current==null||current.versions().size()!=1||!Pattern.compile("(?i)改看|切换|现在看|再看|switch|instead").matcher(question).find())return "";
        String id=current.versions().get(0).documentId();
        for(int i=history.size()-1;i>=0;i--){
            var message=history.get(i);if(!local(message,session)||!"assistant".equals(message.getRole())||message.getExtra()==null)continue;
            try{
                var versions=JSON.readTree(message.getExtra()).path("knowledgeScope").path("versions");
                if(!versions.isArray()||versions.isEmpty())return "";
                for(var version:versions)if(id.equals(version.path("documentId").asText()))return "";
                return "【本轮切换资料】当前文件是《"+current.versions().get(0).filename()+"》。上一轮回答有它自己的文件依据，切换文件不表示上一份结果错误或被撤回。只回答当前文件的问题，无需重复、推翻或替换上一份数值；只有原文明确更正了另一份文件时才能称为纠错。历史事实不能作为当前文件的事实引用。";
            }catch(Exception ignored){return "";}
        }
        return "";
    }
    /** This checks source coverage only, never whether a citation semantically entails a claim. */
    public static Map<String,Object> citationCoverage(Plan plan,List<Map<String,Object>> used){
        if(plan==null||plan.participants().isEmpty())return Map.of();
        var ids=used.stream().map(c->Objects.toString(c.get("documentId"),"")).collect(java.util.stream.Collectors.toSet());
        var missing=plan.participants().stream().filter(p->!ids.contains(p.documentId())).map(Participant::filename).toList();
        return Map.of("complete",missing.isEmpty(),"missingSources",missing,"kind","source_coverage_only_not_semantic_verification");
    }
    public static String coverageWarning(Plan plan,List<Map<String,Object>> used){
        var coverage=citationCoverage(plan,used);if(!Boolean.FALSE.equals(coverage.get("complete")))return "";
        var ids=used.stream().map(c->Objects.toString(c.get("documentId"),"")).collect(java.util.stream.Collectors.toSet());
        return "\n\n本轮比较的来源引用尚不完整，缺少："+String.join("、",plan.participants().stream().filter(p->!ids.contains(p.documentId())).map(Participant::filename).toList())+"。以上比较结论仍需核对，不能视为已完成双侧来源验证。";
    }
    public static String historicalText(ChatMessage message){
        String text=Objects.toString(message.getContent(),"");if(message.getExtra()==null)return text;
        try{
            var indices=new LinkedHashSet<Integer>();for(var cite:JSON.readTree(message.getExtra()).path("citations"))if(cite.path("index").canConvertToInt()&&cite.path("index").asInt()>0)indices.add(cite.path("index").asInt());
            var protectedText=Pattern.compile("(?ms)^[ \\t]*(?:`{3,}|~{3,})[^\\r\\n]*\\R.*?^[ \\t]*(?:`{3,}|~{3,})[ \\t]*(?:\\R|$)|`[^`\\r\\n]*`").matcher(text);
            var output=new StringBuilder();int offset=0;
            while(protectedText.find()){
                output.append(stripLabels(text.substring(offset,protectedText.start()),indices)).append(protectedText.group());offset=protectedText.end();
            }
            text=output.append(stripLabels(text.substring(offset),indices)).toString();
        }catch(Exception ignored){}
        return text;
    }
    private static String stripLabels(String text,Set<Integer> indices){for(int index:indices)text=text.replaceAll("(?<![\\\\!])\\["+index+"\\](?!\\()","");return text;}
}
