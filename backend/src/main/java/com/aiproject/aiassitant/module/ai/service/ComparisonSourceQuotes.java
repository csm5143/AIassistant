package com.aiproject.aiassitant.module.ai.service;

import com.aiproject.aiassitant.module.knowledge.service.*;
import java.util.*;

/** A literal excerpt is a separate fact, not a citation attached to an unchecked generated claim. */
public final class ComparisonSourceQuotes {
    private ComparisonSourceQuotes() {}
    private static final java.util.regex.Pattern NO_QUOTES=java.util.regex.Pattern.compile("(?is)(?:不要|不用|无需|不必|别)(?:再|额外|另外|任何|大段)?(?:贴|附|展示|提供|重复|输出|给出|引用|逐字引用)?(?:原文|摘录|引文)|只(?:要|给|答|回答)(?:出|个|个数|一个|最终)?(?:数字|差额|差值|结论)|no (?:quotes|excerpts)");
    public record Supplement(String text,List<String> quotedDocuments) {}
    public static Supplement missing(KnowledgeRoutingService.Turn turn,List<Map<String,Object>> candidates,List<Map<String,Object>> used){
        return missing(turn,candidates,used,turn==null?"":Objects.toString(turn.query,""));
    }
    public static Supplement missing(KnowledgeRoutingService.Turn turn,List<Map<String,Object>> candidates,List<Map<String,Object>> used,String currentQuestion){
        if(turn==null||turn.evidencePlan==null||turn.comparison.participants().isEmpty()||candidates==null)return new Supplement("",List.of());
        if(NO_QUOTES.matcher(Objects.toString(currentQuestion,"")).find())return new Supplement("",List.of());
        var present=new HashSet<String>();used.forEach(c->present.add(Objects.toString(c.get("documentId"),"")));
        var out=new StringBuilder();var quoted=new ArrayList<String>();
        for(var p:turn.comparison.participants()){
            if(present.contains(p.documentId())||!turn.scope.documentIds().contains(p.documentId()))continue;
            for(var c:turn.chunks){
                if(!Objects.equals(turn.user,c.getUserId())||!p.documentId().equals(c.getDocumentId())||c.getContent()==null||c.getContent().isBlank()||c.getContent().length()>1800)continue;
                String hash=FolderPathService.digest(c.getContent().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                var registered=candidates.stream().filter(r->r.get("index")instanceof Number n&&n.intValue()>0&&Objects.equals(c.getId(),r.get("chunkId"))&&Objects.equals(c.getDocumentId(),r.get("sourceVersion"))&&Objects.equals(c.getDocumentId(),r.get("documentId"))&&hash.equals(r.get("chunkHash"))).findFirst();
                if(registered.isEmpty())continue;
                String raw=c.getContent();boolean clipped=raw.length()>900;
                if(clipped){int end=900;if(Character.isHighSurrogate(raw.charAt(end-1)))end--;raw=raw.substring(0,end);}
                if(out.isEmpty())out.append("\n\n以下补充本轮原文摘录，引用只对应所引原句，不表示上文所有解释已核验：\n");
                out.append("\n《").append(escape(p.filename())).append("》");
                if(c.getSourcePage()!=null)out.append("第").append(c.getSourcePage()).append("页");
                out.append("原文").append(clipped?"（节选）":"").append("[").append(registered.get().get("index")).append("]：\n> ").append(escape(raw).replace("\n","\n> ")).append("\n");
                quoted.add(p.documentId());break;
            }
        }
        return new Supplement(out.toString(),List.copyOf(quoted));
    }
    private static String escape(String text){return Objects.toString(text,"").replace("&","&amp;").replace("\\","\\\\").replace("[","\\[").replace("]","\\]").replace("`","&#96;").replace("<","&lt;").replace(">","&gt;").replace("\r","");}
}
