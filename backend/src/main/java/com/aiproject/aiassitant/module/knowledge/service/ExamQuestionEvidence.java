package com.aiproject.aiassitant.module.knowledge.service;

import com.aiproject.aiassitant.module.knowledge.entity.KbChunk;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** A single, unambiguous multiple-choice question in one already scoped version. */
final class ExamQuestionEvidence {
    private ExamQuestionEvidence() {}
    private static final String NUM="[0-9一二三四五六七八九十百零〇两]{1,6}";
    private static final Pattern REQUEST=Pattern.compile("第\\s*("+NUM+")\\s*(?:道\\s*)?题");
    private static final Pattern SHORT=Pattern.compile("(?<![0-9])([0-9]{1,3})\\s*(?:道\\s*)?题(?=\\s*(?:怎么|为什|讲|解析|选|[。，？?]|$))");
    private static final Pattern EDITION=Pattern.compile("(?:第\\s*)?("+NUM+")\\s*季");
    private static final Pattern QUOTE=Pattern.compile("[“‘\"「]([^”’\"」\\r\\n]{4,80})[”’\"」]");
    private static final Pattern FOOTER=Pattern.compile("(?m)^[\\t ]*[·•]?[\\t ]*本试卷[^\\r\\n]{0,100}第\\s*\\d+\\s*页[^\\r\\n]*(?:\\R|$)");
    private static final Pattern HEADER=Pattern.compile("(?m)^\\s*[^\\r\\n]{0,55}(?:模考大赛|模拟试卷)[^\\r\\n]{0,25}\\R");
    private static final Pattern HEAD=Pattern.compile("(?m)^[\\t #>*|]*(?:第[\\t ]*([0-9]{1,3})[\\t ]*题[\\t :：.、．]*|0?([0-9]{1,3})[\\t ]*[.、．:：)）]|[（(]0?([0-9]{1,3})[）)])[\\t ]*");
    private static final Pattern OPTION=Pattern.compile("(?m)(?:^|[\\t ])([A-D])[\\t ]*[.、．:：)）][\\t ]*(?=\\S)");
    private static final Pattern MARKED=Pattern.compile("(?m)^[\\t ]*(?:正确答案|参考答案)[\\t ]*[:：][\\t ]*([A-D])[\\t ]*$");
    private static final Pattern PERSONAL=Pattern.compile("(?m)^[\\t ]*(?:你的答案|我的答案)[\\t ]*[:：][^\\r\\n]*(?:\\R|$)");
    private static final Pattern EXTRA=Pattern.compile("答案(?:表|汇总)|官方(?:答案|解析)|原书(?:答案|解析)|标准答案|逐项解析原文|结合|对比|比较|以及|另外|全文|第[0-9]+[、，,及和]");
    private static final Pattern SUPPORT=Pattern.compile("(?:结合|参考|参照|用上|对照).{0,48}(?:知识库|公考资料|相关资料|所选资料|参考资料|另一份|讲义|讲练|讲解资料|课件|笔记)|讲义.{0,12}(?:覆盖|找不到|相关|对应|对得上|知识点)");
    private static final Pattern PAPER=Pattern.compile("模考|试卷|真题|套卷|模拟卷|行测试题|考题");

    static Integer plainNumber(String query) {
        if(query==null)return null;
        String normalized=Normalizer.normalize(query,Normalizer.Form.NFKC);
        if(RetrievalAnchors.plan(normalized)!=null||HybridSearchService.questionAnchor(normalized)!=null||normalized.matches("(?s).*第"+NUM+"[章节篇部].*"))return null;
        var n=REQUEST.matcher(normalized);
        Integer number=null;while(n.find()){Integer value=number(n.group(1));if(value==null||number!=null&&!number.equals(value))return null;number=value;}
        if(number!=null)return number;
        var shortNumber=SHORT.matcher(normalized);if(!shortNumber.find())return null;
        Integer value=number(shortNumber.group(1));return shortNumber.find()?null:value;
    }
    static Integer edition(String text){var m=EDITION.matcher(Normalizer.normalize(text,Normalizer.Form.NFKC));if(!m.find())return null;var value=number(m.group(1));return m.find()?null:value;}
    private static Integer number(String s){
        if(s.matches("[0-9]{1,3}")){int n=Integer.parseInt(s);return n>0?n:null;}
        int result=0,digit=0,unit=1000;
        for(char c:s.toCharArray()){
            int next=c=='百'?100:c=='十'?10:0;
            if(next>0){if(next>=unit)return null;result+=(digit==0?1:digit)*next;digit=0;unit=next;}
            else{int d=c=='两'?2:c=='〇'?0:"零一二三四五六七八九".indexOf(c);if(d<0||digit!=0)return null;digit=d;}
        }
        result+=digit;return result>0&&result<=999?result:null;
    }
    static String quotedClue(String query){
        if(query==null||!query.matches("(?s).*(?:题干|试题|题目|道题|这题|卷子|模考).*"))return null;
        var m=QUOTE.matcher(query);String found=null;
        while(m.find()){String clue=m.group(1).replaceAll("\\s+","");if(clue.matches(".*[<>].*")||clue.codePoints().filter(c->Character.UnicodeScript.of(c)==Character.UnicodeScript.HAN).count()<10)continue;if(found!=null&&!found.equals(clue))return null;found=clue;}
        return found;
    }
    static boolean vagueQuotedExercise(String query){return query!=null&&query.matches("(?s).*(?:这道题|哪一道题|题干).*" )&&QUOTE.matcher(query).find()&&quotedClue(query)==null;}
    static String clueSql(String clue){return clue.codePoints().mapToObj(c->RetrievalAnchors.literal(new String(Character.toChars(c)))).collect(java.util.stream.Collectors.joining("[[:space:]]*"));}
    static Integer identifyClue(String clue,List<KbChunk> rows){
        if(rows.isEmpty()||rows.size()>8)return null;
        var hits=new HashSet<String>();Integer result=null;
        for(var row:rows){if(row.getSourceStart()==null||!RetrievalAnchors.eligible(row))continue;String text=row.getContent();var head=HEAD.matcher(text);var numbers=new ArrayList<int[]>();
            while(head.find())numbers.add(new int[]{head.start(),head.end(),Integer.parseInt(first(head.group(1),head.group(2),head.group(3)))});
            for(int i=0;i<numbers.size();i++){var entry=numbers.get(i);String portion=text.substring(entry[1],i+1<numbers.size()?numbers.get(i+1)[0]:text.length()).replaceAll("\\s+","");
                if(!portion.contains(clue))continue;hits.add(row.getDocumentId()+":"+(row.getSourceStart()+entry[0]));result=entry[2];}
        }
        return hits.size()==1?result:null;
    }
    static String sqlPattern(int n) {
        return "^[[:blank:]#>*|]*(?:第[[:blank:]]*0?"+n+"[[:blank:]]*题|0?"+n+"[[:blank:]]*[.、．:：)）]|[（(]0?"+n+"[）)])";
    }
    static boolean standalone(String query){return !EXTRA.matcher(query).find();}
    static boolean wantsSupport(String query){return SUPPORT.matcher(query).find();}
    static boolean paperName(String filename){return PAPER.matcher(filename).find();}
    record Stem(KbChunk chunk,String text) {}
    record Excerpts(Map<String,String> byChunk,String answer,String answerChunk) {}

    static Optional<Stem> unique(int number,List<KbChunk> candidates) {
        if(candidates.isEmpty()||candidates.size()>8)return Optional.empty();
        var matches=new LinkedHashMap<Integer,Stem>();
        for(var c:candidates){
            if(!RetrievalAnchors.eligible(c)||c.getSourceStart()==null||c.getSourcePage()==null)continue;
            String text=c.getContent();var m=HEAD.matcher(text);
            while(m.find()){
                if(Integer.parseInt(first(m.group(1),m.group(2),m.group(3)))!=number)continue;
                int offset=m.start(),body=m.end();
                var next=HEAD.matcher(text);int end=next.find(body)?next.start():text.length();
                String question=text.substring(body,end).strip();
                if(question.length()<8||question.matches("(?s)^[A-D](?:[.、。\\s].{0,7})?$"))continue;
                if(matches.values().stream().anyMatch(v->!v.chunk().getDocumentId().equals(c.getDocumentId())))return Optional.empty();
                matches.merge(c.getSourceStart()+offset,new Stem(c,question),(a,b)->a.text().length()>=b.text().length()?a:b);
            }
        }
        return matches.size()==1?Optional.of(matches.values().iterator().next()):Optional.empty();
    }
    static boolean complete(String question){return options(question).equals("ABCD");}
    static boolean continues(Stem stem,KbChunk next){
        var seed=stem.chunk();
        if(seed.getOrdinal()==null||next.getOrdinal()==null||next.getOrdinal()!=seed.getOrdinal()+1
                ||!Objects.equals(seed.getDocumentId(),next.getDocumentId())||!Objects.equals(seed.getUserId(),next.getUserId())
                ||next.getSourcePage()==null||next.getSourcePage()<seed.getSourcePage()||next.getSourcePage()>seed.getSourcePage()+1
                ||!RetrievalAnchors.eligible(next))return false;
        String prefix=options(stem.text());
        if(prefix.length()>=4||!"ABCD".startsWith(prefix))return false;
        String rest=continuation(seed,next);
        if(rest==null)return false;
        var first=OPTION.matcher(rest);
        return first.find()&&first.start()<=650&&first.group(1).charAt(0)=="ABCD".charAt(prefix.length())
                &&!MARKED.matcher(rest.substring(0,first.start())).find()&&(prefix+options(rest)).equals("ABCD");
    }
    private static String continuation(KbChunk seed,KbChunk next){
        String rest=next.getContent();
        if(seed.getSourceEnd()!=null&&next.getSourceStart()!=null&&seed.getSourceEnd()>next.getSourceStart()){
            int overlap=seed.getSourceEnd()-next.getSourceStart();
            if(overlap>seed.getContent().length()||overlap>=rest.length()||!seed.getContent().regionMatches(seed.getContent().length()-overlap,rest,0,overlap))return null;
            rest=rest.substring(overlap);
        }
        else if(seed.getSourceEnd()==null||next.getSourceStart()==null||next.getSourceStart()-seed.getSourceEnd()>4)return null;
        rest=HEADER.matcher(rest).replaceFirst("");
        rest=rest.replaceFirst("^\\s*##[^\\r\\n]*\\R","").stripLeading();
        var boundary=HEAD.matcher(rest);if(boundary.find())rest=rest.substring(0,boundary.start());
        return FOOTER.matcher(rest).replaceAll("").stripTrailing();
    }
    static Optional<Excerpts> excerpts(int number,List<KbChunk> selected){
        var stem=unique(number,selected);if(stem.isEmpty())return Optional.empty();
        var first=stem.get();var pieces=new LinkedHashMap<String,String>();pieces.put(first.chunk().getId(),"第 "+number+" 题："+FOOTER.matcher(first.text()).replaceAll(""));
        if(!complete(first.text())){
            if(selected.size()!=2||!continues(first,selected.get(1)))return Optional.empty();
            var next=selected.get(1);pieces.put(next.getId(),continuation(first.chunk(),next));
        }
        String answer=null,key=null;int matches=0;
        for(var entry:pieces.entrySet()){
            var m=MARKED.matcher(entry.getValue());while(m.find()){answer=m.group(1);key=entry.getKey();matches++;}
            entry.setValue(PERSONAL.matcher(entry.getValue()).replaceAll("").strip());
        }
        return Optional.of(new Excerpts(Map.copyOf(pieces),matches==1?answer:null,matches==1?key:null));
    }
    private static String options(String text){var m=OPTION.matcher(text);var labels=new StringBuilder();while(m.find())labels.append(m.group(1));return labels.toString();}
    private static String first(String a,String b,String c){return a!=null?a:b!=null?b:c;}
}
