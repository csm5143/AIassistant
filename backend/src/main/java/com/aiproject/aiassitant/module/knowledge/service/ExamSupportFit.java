package com.aiproject.aiassitant.module.knowledge.service;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** Conservative textual anchors. An anchor is a topic match, not entailment of the option. */
final class ExamSupportFit {
    private ExamSupportFit() {}
    private static final Pattern OPTION=Pattern.compile("(?m)(?:^|[\\t ])([A-D])[\\t ]*[.、．:：)）][\\t ]*(?=\\S)");
    private static final Pattern KEY=Pattern.compile("(?m)^[\\t ]*(?:正确答案|参考答案)[^\\r\\n]*");
    private static final Pattern NAMED_RULE=Pattern.compile("《([^》]{3,65}(?:法|条例|办法|规定|规程|规则|司法解释))》");
    private static final Pattern COMMON=Pattern.compile("(?:下列|以下|下面|上述)[\\p{IsHan}]{0,12}?(?:不正确|不恰当|错误|正确|恰当|符合|的是|有几项)|正确答案|参考答案|习近平总书记指出|习近平总书记强调|下列表述|下列说法|正确的是|不正确的是|错误的是|有几项|有下列|推动高质量发展|高质量发展|全面建设社会主义现代化国家|实现中华民族伟大复兴|坚持以人民为中心");
    record Match(Map<String,String> anchors,int strength){}
    static Map<String,String> units(String question){
        String text=KEY.matcher(question).replaceAll("");var labels=OPTION.matcher(text);var parts=new LinkedHashMap<String,String>();
        int start=0;String label="题干";
        while(labels.find()){parts.put(label,text.substring(start,labels.start()));label=labels.group(1);start=labels.end();}
        parts.put(label,text.substring(start));return parts;
    }
    static Optional<Match> match(Map<String,String> units,String candidate){
        if(candidate==null||candidate.isBlank())return Optional.empty();
        var law=NAMED_RULE.matcher(Objects.toString(units.get("题干"),""));
        String compactCandidate=compact(candidate);
        while(law.find()){
            String named=compact(law.group(1)).replaceFirst("^中华人民共和国", "");
            // Never bridge two different named legal instruments based on a shared jurisdiction or title prefix.
            if(named.length()<3||!compactCandidate.contains(named))return Optional.empty();
        }
        String source=clean(candidate);var anchors=new LinkedHashMap<String,String>();
        units.forEach((label,part)->{String anchor=longest(clean(part),source,label.equals("题干")?8:7);if(anchor!=null)anchors.put(label,anchor);});
        long options=anchors.keySet().stream().filter(s->!s.equals("题干")).count();
        boolean verified=anchors.containsKey("题干")||options>=2||anchors.entrySet().stream().anyMatch(e->!e.getKey().equals("题干")&&e.getValue().length()>=9);
        return verified?Optional.of(new Match(Map.copyOf(anchors),anchors.values().stream().mapToInt(String::length).sum())):Optional.empty();
    }
    private static String clean(String raw){
        return COMMON.matcher(compact(raw)).replaceAll(" "); // Never synthesize a phrase across a discarded template.
    }
    private static String compact(String raw){return Normalizer.normalize(raw,Normalizer.Form.NFKC).replaceAll("[^\\p{IsHan}A-Za-z0-9]","");}
    private static String longest(String question,String source,int minimum){
        for(int length=Math.min(18,question.length());length>=minimum;length--){
            for(int from=0;from+length<=question.length();from++){
                String phrase=question.substring(from,from+length);
                if(phrase.indexOf(' ')>=0||phrase.chars().filter(c->Character.UnicodeScript.of(c)==Character.UnicodeScript.HAN).distinct().count()<5)continue;
                if(source.contains(phrase))return phrase;
            }
        }
        return null;
    }
}
