package com.aiproject.aiassitant.module.knowledge.service;

import com.aiproject.aiassitant.module.chat.entity.ChatMessage;
import java.util.*;
import java.util.regex.Pattern;

/** Field intent is inherited from owned user questions, never from generated facts. */
public final class DocumentQuestion {
    private DocumentQuestion() {}
    private static final Pattern SUMMARY=Pattern.compile("总数|总量|合计|汇总|(?:岗位|职位|记录|项目|订单)(?:总)?数|人数|招录");
    private static final Pattern CONDITIONS=Pattern.compile("条件|口径|筛选规则|纳入标准|排除规则|资格要求");
    private static final Pattern ELLIPTICAL=Pattern.compile("(?i)这(?:两|几|些|三)个数|这(?:两|几|些|三)项|上述数|同样的字段|those (?:two )?(?:numbers|figures)|same (?:two )?fields");
    private static final Pattern SHIFT=Pattern.compile("换个话题|另外一个问题|接下来问|现在聊|不聊.*了");
    private static final Pattern DETAIL=Pattern.compile("最多|最少|最高|最低|排序|排名|逐项|逐个|每个|各个|按.{0,16}分组");
    public record Fields(boolean summary,boolean conditions) {
        public boolean active(){return summary||conditions;}
        public List<String> labels(){var out=new ArrayList<String>();if(summary)out.add("汇总数量");if(conditions)out.add("筛选条件/统计口径");return List.copyOf(out);}
    }
    public static Fields fields(String question,List<ChatMessage> history,String session){
        var current=direct(question);
        if(current.active()||!ELLIPTICAL.matcher(question).find()||SHIFT.matcher(question).find())return current;
        int seen=0;
        for(int i=history.size()-1;i>=0&&seen<8;i--){
            var m=history.get(i);if(!Objects.equals(session,m.getSessionId())||!"user".equals(m.getRole())||m.getContent()==null||question.equals(m.getContent()))continue;
            seen++;if(SHIFT.matcher(m.getContent()).find())break;
            var prior=direct(m.getContent());if(prior.active())return prior;
        }
        return current;
    }
    private static Fields direct(String text){
        // Filenames identify scope; their words must not turn a question into a field request.
        String clean=text.replaceAll("[\\p{L}\\p{N}_、，-]+\\.(?i:pdf|md|txt|docx?|xlsx?)","");
        boolean detail=DETAIL.matcher(clean).find();
        return new Fields(!detail&&SUMMARY.matcher(clean).find(),!detail&&CONDITIONS.matcher(clean).find());
    }
    public static String query(String question,Fields fields,EvidencePlan plan){
        String clean=question;
        if(plan!=null)for(var v:plan.versions())if(v.filename()!=null)clean=clean.replace(v.filename(),"");
        if(fields.summary())clean+="\n待核对字段：原问题所问的汇总数量、总数或人数；不能用部分明细推算全文合计。";
        if(fields.conditions())clean+="\n待核对字段：筛选说明、筛选条件、报考人条件、统计口径；未写明不等于相反。";
        return clean;
    }
    public static String anchorPattern(Fields fields){
        String summary="(?:筛选结果|统计结果|汇总|总计|合计|共计|符合条件|可报).{0,60}[0-9]";
        String conditions="^[[:space:]#*>]*((一|二|三|四|五|六|七|八|九|十|[0-9])[、.．[:space:]]*)?(筛选说明|筛选条件|报考人条件|统计口径|筛选口径|纳入标准|排除规则|适用条件)[*[:space:]:：（(]";
        if(fields.summary()&&fields.conditions())return "("+summary+")|("+conditions+")";
        return fields.summary()?summary:fields.conditions()?conditions:null;
    }
}
