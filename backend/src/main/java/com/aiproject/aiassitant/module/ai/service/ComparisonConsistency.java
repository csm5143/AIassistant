package com.aiproject.aiassitant.module.ai.service;

import com.aiproject.aiassitant.module.knowledge.service.ComparisonEvidence;
import java.util.*;
import java.util.regex.Pattern;

/** A narrow, local language diagnostic. It does not validate facts or semantic entailment. */
public final class ComparisonConsistency {
    private ComparisonConsistency() {}
    private static final String SUBJECT="(?:两份(?:文件|资料|报告)|双方|两者|二者)";
    private static final String CLAUSE="[^。！？!?；;\\n]{0,32}";
    private static final Pattern SAME=Pattern.compile(SUBJECT+CLAUSE+"(?:同一|相同的?)(?:筛选|统计|比较|计算|计数)?口径");
    private static final Pattern DIFFERENT=Pattern.compile(SUBJECT+CLAUSE+"口径(?:表述|设定|条件)?(?:并)?(?:不完全相同|并不相同|不相同|不同|不一致|有差异)");
    private static final Pattern NEGATED=Pattern.compile("(?:并非|不是|不属于|不代表|不意味着|不能(?:认定|断定|证明|认为|视为)|尚未(?:确认|证明)|未必|是否|不应|不要)[^，,。；;\\n]{0,24}(?:同一|相同)");
    public static Map<String,Object> inspect(ComparisonEvidence.Plan plan,String answer){
        if(plan==null||plan.participants().size()<2||answer==null||answer.isBlank())return Map.of();
        String prose=answer.replaceAll("(?ms)^[ \\t]*(?:`{3,}|~{3,})[^\\r\\n]*\\R.*?^[ \\t]*(?:`{3,}|~{3,})[ \\t]*(?:\\R|$)","")
                .replaceAll("`[^`\\r\\n]*`|“[^”\\r\\n]*”|「[^」\\r\\n]*」|\"[^\"\\r\\n]*\"","")
                .replaceAll("(?m)^\\s*>[^\\r\\n]*","");
        boolean same=false,different=false;
        for(String clause:prose.split("[。！？!?；;\\n]")){
            if(SAME.matcher(clause).find()&&!NEGATED.matcher(clause).find())same=true;
            if(DIFFERENT.matcher(clause).find())different=true;
        }
        return Map.of("explicitScopeConflict",same&&different,"kind","local_explicit_wording_check_not_semantic_verification");
    }
    public static String warning(Map<String,Object> result){
        return Boolean.TRUE.equals(result.get("explicitScopeConflict"))?"\n\n本回答对两份资料的比较口径存在前后不一致的表述，相关比较结论尚待核对。":"";
    }
}
