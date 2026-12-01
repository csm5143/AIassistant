package com.aiproject.aiassitant.module.knowledge.service;

import com.aiproject.aiassitant.module.knowledge.entity.KbChunk;
import java.util.*;
import java.util.regex.Pattern;

/** Exact lookup plans. They select evidence, never infer an answer or fill a form. */
final class RetrievalAnchors {
    private RetrievalAnchors() {}
    static final String NUM="[一二三四五六七八九十百零〇两0-9]{1,6}";
    static final String HEADING="^[[:space:]#]*第"+NUM+"[篇章部]";
    record Plan(List<String> fields,String topic,Integer number,String chapter,String chapterKind) {
        String sqlPattern() {
            if(!fields.isEmpty())return "(^|[[:space:]|])"+literal(fields.get(0))+"([[:space:]|]|$)";
            String q="^[[:space:]#]*0?"+number+"[.、．]";
            return chapter!=null?"(?:"+HEADING+"|"+q+"|(?:^|[[:space:]])0?"+((number-1)/5*5+1)+"[[:space:]]*[~～—–-])"
                    :"(?:"+literal(topic)+"|^[[:space:]#]*(?:知识点[[:space:]]*[0-9]+|第"+NUM+"节))";
        }
    }
    static Plan plan(String query) {
        if(query==null)return null;
        if(query.matches("(?s).*(?:表单|登记表|报名表|申请表).*")) {
            var m=Pattern.compile("(?:已(?:经)?填写的|字段[：:]?)\\s*([\\p{IsHan}A-Za-z][\\p{IsHan}A-Za-z、，,\\s]{3,70}?)(?=[。；;？?]|$)").matcher(query);
            if(m.find()) {
                var fields=Arrays.stream(m.group(1).split("[、，,]\\s*|以及|和")).map(String::strip)
                        .filter(s->s.length()>=2&&s.length()<=16&&s.matches("[\\p{L}]+" )).distinct().toList();
                if(fields.size()>=2&&fields.size()<=6)return new Plan(fields,null,null,null,null);
            }
        }
        var n=Pattern.compile("第\\s*([0-9]{1,3})\\s*题").matcher(query);if(!n.find())return null;
        int number=Integer.parseInt(n.group(1));if(number<1)return null;
        while(n.find())if(Integer.parseInt(n.group(1))!=number)return null;
        var h=Pattern.compile("第("+NUM+")([篇章部])").matcher(query);
        if(h.find()) {
            String chapter=h.group(1),kind=h.group(2);
            while(h.find())if(!chapter.equals(h.group(1))||!kind.equals(h.group(2)))return null;
            return new Plan(List.of(),null,number,chapter,kind);
        }
        var topic=Pattern.compile("[“\"「]([^”\"」]{2,24})[”\"」]\\s*(?:小节|章节|一节|部分)").matcher(query);
        return topic.find()?new Plan(List.of(),topic.group(1),number,null,null):null;
    }
    static String literal(String s){return s.replaceAll("([\\\\.\\[\\]{}()*+?^$|])","\\\\$1");}
    static Pattern javaPattern(String sql){return Pattern.compile(sql.replace("[[:space:]#]","[\\s#]").replace("[[:space:]]","\\s"),Pattern.MULTILINE);}
    static boolean eligible(KbChunk c){return c.getContent()!=null&&!c.getContent().isBlank()&&c.getContent().length()<=1800;}
    static List<KbChunk> select(Plan plan,List<KbChunk> rows) {
        if(rows.size()>512)return List.of(); // Incomplete anchor scans cannot establish a chapter.
        var result=new LinkedHashMap<String,KbChunk>();
        var byDocument=new LinkedHashMap<String,List<KbChunk>>();
        rows.stream().sorted(Comparator.comparing(KbChunk::getOrdinal,Comparator.nullsLast(Comparator.naturalOrder())))
                .forEach(c->byDocument.computeIfAbsent(c.getDocumentId(),ignored->new ArrayList<>()).add(c));
        for(var chunks:byDocument.values()) {
            var hierarchy=new HashMap<String,String>();boolean topicSection=false,exercise=false;
            for(var c:chunks) {
                String text=Objects.toString(c.getContent(),"");
                if(!plan.fields().isEmpty()) {
                    if(eligible(c)&&plan.fields().stream().allMatch(f->Pattern.compile("(?:^|[\\s|])"+Pattern.quote(f)+"(?:[\\s|]|$)",Pattern.MULTILINE).matcher(text).find()))result.put(c.getId(),c);
                    continue;
                }
                // Process line order: a shared answer page may contain several chapters.
                boolean matchingQuestion=false,matchingAnswer=false;
                for(String line:text.split("\\R")) {
                    var heading=Pattern.compile("^[\\s#]*第("+NUM+")([篇章部])").matcher(line);
                    if(heading.find()){
                        if(heading.group(2).equals("部")){hierarchy.remove("篇");hierarchy.remove("章");}
                        if(heading.group(2).equals("篇"))hierarchy.remove("章");
                        hierarchy.put(heading.group(2),heading.group(1));
                    }
                    if(plan.chapter()==null){
                        var sectionTitle=Pattern.compile("^[\\s#]*(?:知识点\\s*[0-9]+\\s*|第"+NUM+"节\\s*)(.+)$").matcher(line);
                        if(sectionTitle.find()){
                            String title=sectionTitle.group(1).strip();
                            topicSection=title.equals(plan.topic())||title.matches(Pattern.quote(plan.topic())+"(?:[与和、\\s].*)");exercise=false;
                        }
                        if(line.matches("^[\\s#【].*(?:母题|例题|练习|习题|试题|特训).*"))exercise=true;
                    }
                    boolean section=plan.chapter()==null?topicSection&&exercise:Objects.equals(hierarchy.get(plan.chapterKind()),plan.chapter());
                    if(section&&line.matches("^[\\s#]*0?"+plan.number()+"[.、．].*"))matchingQuestion=true;
                    if(plan.chapter()!=null&&section&&line.matches(".*(?:^|\\s)0?"+((plan.number()-1)/5*5+1)+"\\s*[~～—–-].*"))matchingAnswer=true;
                }
                if(eligible(c)&&(matchingQuestion||matchingAnswer))result.put(c.getId(),c);
            }
        }
        return result.values().stream().limit(4).toList();
    }
    static boolean continuesOptions(String tail,String next){
        var labels=Pattern.compile("(?:^|\\n)([A-D])[.、．]").matcher(tail);char last=0;
        while(labels.find())last=labels.group(1).charAt(0);
        if(last<'A'||last>='D')return false;
        String start=next.replaceFirst("(?s)^\\s*##[^\\n]*\\n","").stripLeading();
        if(!start.matches("(?s)^"+(char)(last+1)+"[.、．].*"))return false;
        var newQuestion=Pattern.compile("\\n\\s*[0-9]{1,3}[.、．]").matcher(start);
        String options=newQuestion.find()?start.substring(0,newQuestion.start()):start;
        return Pattern.compile("(?:^|\\n)D[.、．]").matcher(options).find();
    }
    /** Only remove complete, recognisable response-policy clauses. Keep substantive negatives and question text. */
    static String subject(String query) {
        var kept=new ArrayList<String>();
        for(String raw:query.split("(?<=[。；;\\n])|[，,]")) {
            String clause=raw.strip().replaceAll("[。；;，,]+$","").strip();
            if(clause.matches("(?:请)?(?:仅|只)(?:根据|依据).{0,16}(?:资料|文档|知识库)(?:作答|回答)" )
                    ||clause.matches("(?:请)?(?:不要|不|禁止)(?:联网|上网|搜索网络)" )
                    ||clause.matches("(?:请)?(?:不足时|证据不足时|没有依据时)(?:明确说明|说明不足|拒答)" )
                    ||clause.matches("(?:事实|结论)(?:给|需给|请给)(?:出)?(?:支持引用|引用|来源)" )
                    ||clause.matches("(?:请)?区分(?:题干|原文|空白|错项|订正)(?:[、和与](?:题干|原文|空白|错项|订正)){1,5}")
                    ||clause.matches("(?:统计|计数|汇总)(?:不能|不得)(?:用|使用)(?:部分|局部)(?:检索)?片段代替(?:全表|全文|完整资料)"))continue;
            if(!clause.isBlank())kept.add(clause);
        }
        return kept.isEmpty()?query:String.join("；",kept);
    }
}
