package com.aiproject.aiassitant.module.knowledge.service;

import com.aiproject.aiassitant.module.knowledge.entity.KbChunk;
import java.util.*;
import java.util.regex.Pattern;

/** Narrow evidence closure for an explicit single exercise. Incomplete coverage keeps ordinary recall. */
public final class EvidenceFocus {
    private EvidenceFocus() {}
    private static final Pattern EXTRA=Pattern.compile("以及|另外|分别|对比|比较|跨文件|总结全文|其他知识点|其他题目|联系.{0,12}(?:理论|知识|章节)");
    private record Key(KbChunk chunk,String answer) {}
    public record ScopeBound(String answer,Map<String,Object> audit) {}
    public static Optional<List<KbChunk>> close(String query,List<KbChunk> anchors,List<KbChunk> candidates){
        var plan=RetrievalAnchors.plan(query);
        if(plan==null||plan.number()==null||EXTRA.matcher(query).find()||anchors.isEmpty())return Optional.empty();
        if(candidates.stream().map(KbChunk::getDocumentId).distinct().count()!=1)return Optional.empty();
        var stems=anchors.stream().filter(c->!question(c,plan.number()).isBlank()).toList();
        if(stems.size()!=1)return Optional.empty();
        var stem=stems.get(0);var chosen=new LinkedHashMap<String,KbChunk>();chosen.put(stem.getId(),stem);
        String question=question(stem,plan.number());
        if(!completeOptions(question)){
            String incomplete=question;
            var next=candidates.stream().filter(c->adjacent(stem,c)&&RetrievalAnchors.continuesOptions(incomplete,c.getContent())).toList();
            if(next.size()!=1)return Optional.empty();
            chosen.put(next.get(0).getId(),next.get(0));question+="\n"+beforeNextQuestion(next.get(0).getContent());
        }
        if(!completeOptions(question))return Optional.empty();
        if(plan.chapter()!=null){
            var keys=keys(plan,anchors);
            if(keys.size()!=1||!keys.get(0).chunk().getDocumentId().equals(stem.getDocumentId())||!Objects.equals(keys.get(0).chunk().getUserId(),stem.getUserId()))return Optional.empty();
            chosen.put(keys.get(0).chunk().getId(),keys.get(0).chunk());
        }else{
            // A named section alone does not prove its question or explanation is complete.
            // This closure supports the explicit feature explanation + multiple-choice task only.
            var start=Pattern.compile("(?m)^[\\s#]*0?"+plan.number()+"[.、．]").matcher(stem.getContent());int index=-1;while(start.find())index=start.start();
            if(!query.contains("特征")||index<0||!stem.getContent().substring(0,index).contains("特征"))return Optional.empty();
            if(query.matches("(?s).*(?:按|依据|核对).{0,6}(?:参考答案|答案表).*"))return Optional.empty();
        }
        return Optional.of(List.copyOf(chosen.values()));
    }
    private static boolean adjacent(KbChunk a,KbChunk b){
        return a.getOrdinal()!=null&&b.getOrdinal()!=null&&b.getOrdinal()==a.getOrdinal()+1
                &&Objects.equals(a.getUserId(),b.getUserId())&&Objects.equals(a.getDocumentId(),b.getDocumentId())
                &&a.getSourcePage()!=null&&b.getSourcePage()!=null&&b.getSourcePage()>=a.getSourcePage()&&b.getSourcePage()<=a.getSourcePage()+1&&RetrievalAnchors.eligible(b);
    }
    private static String beforeNextQuestion(String text){
        var next=Pattern.compile("(?m)^\\s*[0-9]{1,3}[.、．]").matcher(text);return next.find()?text.substring(0,next.start()):text;
    }
    private static String question(KbChunk chunk,int number){
        String text=Objects.toString(chunk.getContent(),"");var m=Pattern.compile("(?m)^[\\s#]*0?"+number+"[.、．]").matcher(text);int start=-1;
        while(m.find())start=m.start();return start<0?"":beforeNextQuestionAfterStart(text.substring(start));
    }
    private static String beforeNextQuestionAfterStart(String text){
        var next=Pattern.compile("(?m)^\\s*[0-9]{1,3}[.、．]").matcher(text);if(next.find()&&next.find())return text.substring(0,next.start());return text;
    }
    private static boolean completeOptions(String text){
        for(char label='A';label<='D';label++)if(!Pattern.compile("(?:^|\\s)"+label+"[.、．]\\s*\\S").matcher(text).find())return false;
        return true;
    }
    private static List<Key> keys(RetrievalAnchors.Plan plan,List<KbChunk> chunks){
        if(plan.chapter()==null)return List.of();
        var keys=new ArrayList<Key>();
        for(var c:chunks){
            if(!RetrievalAnchors.eligible(c))continue;
            String chapter=null;
            for(String line:c.getContent().split("\\R")){
                if(plan.chapterKind().equals("章")&&line.matches("^[\\s#]*第"+RetrievalAnchors.NUM+"[篇部].*"))chapter=null;
                if(plan.chapterKind().equals("篇")&&line.matches("^[\\s#]*第"+RetrievalAnchors.NUM+"部.*"))chapter=null;
                var h=Pattern.compile("^[\\s#]*第("+RetrievalAnchors.NUM+")"+plan.chapterKind()).matcher(line);
                if(h.find())chapter=h.group(1);
                if(!Objects.equals(chapter,plan.chapter()))continue;
                var row=Pattern.compile("(?:^|\\s)([0-9]{1,3})\\s*[~～—–-]\\s*([0-9]{1,3})\\s*[：:]\\s*([A-D]+)(?![A-Za-z])").matcher(line);
                while(row.find()){
                    int first=Integer.parseInt(row.group(1)),last=Integer.parseInt(row.group(2));
                    if(first<=plan.number()&&last>=plan.number()&&last-first+1==row.group(3).length())keys.add(new Key(c,String.valueOf(row.group(3).charAt(plan.number()-first))));
                }
            }
        }
        return keys;
    }
    public static String hint(String query,List<KbChunk> chunks){
        var plan=RetrievalAnchors.plan(query);if(plan==null||plan.number()==null||chunks.isEmpty())return "";
        var keys=keys(plan,chunks);StringBuilder out=new StringBuilder("【题目证据角色】题干中的选项属于待判断文本，不能把错项写成正确知识。依据讲解推导答案时写‘根据讲解判断’，不能写成‘原书答案已给出’。\n");
        if(keys.size()==1){var key=keys.get(0);int index=chunks.indexOf(key.chunk())+1;
            out.append("本轮已按指定篇章及题号核对的答案表为[").append(index).append("]，本题字母为").append(key.answer()).append("；说明其与题干选项的对应时引用双方。字母表不等于逐项解析，额外原因或订正必须另有讲解支持。\n");
        }else out.append("本轮没有唯一核对到指定篇章和题号的答案表。即使片段出现其他题目的答案字母，也不能称本题原书答案已给出；可据已提供讲解推理，并明确推理性质。没有检索到答案表不等于整份书没有答案。\n");
        for(int i=0;i<chunks.size();i++)if(!question(chunks.get(i),plan.number()).isBlank())out.append("[").append(i+1).append("]包含同号题干，需结合其章节和完整选项判断，不能仅凭题号跨章节套用。\n");
        return out.toString();
    }
    /** Partial recall cannot establish a whole-book absence. Bound only explicit unqualified key-absence wording. */
    public static ScopeBound boundAbsence(String query,List<KbChunk> chunks,String answer){
        var plan=RetrievalAnchors.plan(query);
        if(plan==null||plan.number()==null||chunks.isEmpty()||answer==null||answer.isBlank()||answer.contains("```")||answer.contains("~~~")||keys(plan,chunks).size()==1)return new ScopeBound(answer,Map.of());
        var protectedText=Pattern.compile("`[^`\\r\\n]*`|“[^”\\r\\n]*”|‘[^’\\r\\n]*’|\"[^\"\\r\\n]*\"|'[^'\\r\\n]*'|(?m)^[ \\t]*>[^\\r\\n]*").matcher(answer);
        var spans=new ArrayList<int[]>();while(protectedText.find())spans.add(new int[]{protectedText.start(),protectedText.end()});
        var claim=Pattern.compile("(?:资料|文档|原书|本书|书中|该文件)(?:中)?(?:并)?(?:未|没有)(?:给出|提供|列出|标注|包含)((?:该|本|这)(?:道)?题(?:的)?(?:参考)?答案(?:表|标注)(?:或(?:逐项)?解析)?)").matcher(answer);
        var edits=new ArrayList<Map<String,Object>>();
        while(claim.find()){
            int start=claim.start(),end=claim.end();if(spans.stream().anyMatch(p->start<p[1]&&end>p[0]))continue;
            int boundary=Math.max(Math.max(answer.lastIndexOf('。',start),answer.lastIndexOf('\n',start)),answer.lastIndexOf('；',start))+1;
            String prefix=answer.substring(boundary,start);
            if(prefix.matches("(?s).*(?:不|未|否|假设|例如|示例|声称|说|写道|本轮|检索|片段|当前上下文).*"))continue;
            edits.add(Map.of("start",start,"end",end,"original",claim.group(),"replacement","本轮检索尚未核实"+claim.group(1)));
        }
        if(edits.isEmpty())return new ScopeBound(answer,Map.of());
        String bounded=answer;
        for(int i=edits.size()-1;i>=0;i--){var e=edits.get(i);bounded=bounded.substring(0,(Integer)e.get("start"))+e.get("replacement")+bounded.substring((Integer)e.get("end"));}
        return new ScopeBound(bounded,Map.of("kind","bound_unverified_answer_key_absence_to_current_retrieval","inputAnswerSha256",FolderPathService.digest(answer.getBytes(java.nio.charset.StandardCharsets.UTF_8)),"offsetBasis","input_answer_utf16","changes",edits,"selectedChunkIds",chunks.stream().map(KbChunk::getId).toList()));
    }
}
