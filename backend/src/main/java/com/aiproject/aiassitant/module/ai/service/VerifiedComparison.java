package com.aiproject.aiassitant.module.ai.service;

import com.aiproject.aiassitant.module.knowledge.entity.KbChunk;
import com.aiproject.aiassitant.module.knowledge.service.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Pattern;

/** Bounded explicit scalar facts. No totals inferred from rows, no free-text causal inference. */
public final class VerifiedComparison {
    private VerifiedComparison() {}
    private static final String NUMBER="(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)(?:\\.[0-9]{1,6})?";
    private record Metric(String key,String label,Pattern pattern) {}
    private static Metric metric(String key,String label,String aliases,String units){
        return new Metric(key,label,Pattern.compile("(?:"+aliases+")[：:\\h]*([约近]?)[\\h]*((?:"+NUMBER+"))[\\h]*("+units+")(?![\\p{L}0-9%％])"));
    }
    private static final List<Metric> METRICS=List.of(
        metric("positions","可报岗位数","可报(?:岗位|职位)?(?:数)?|符合条件(?:的)?(?:岗位|职位)?(?:数)?","个|名"),
        metric("recruits","计划招录人数","计划招录(?:人数)?|计划招聘(?:人数)?|招录人数","人|名"),
        metric("orders","订单总数","订单总数|订单合计","笔|个"),
        metric("records","记录总数","记录总数|记录合计","条"),
        metric("amount","合计金额","合计金额|总金额","万元|元"),
        metric("contract","合同金额","合同金额","万元|元")
    );
    private static final Pattern COMPLEX=Pattern.compile("(?i)json|csv|xml|yaml|代码|表格|英文|英语回答|用英语|english|翻译|只给数字|只要数字|仅给数字|不(?:要|用)引用|不标(?:注)?引用|竞争|报名人数|逐项|排序|排名|平均|占比|百分比|中位|预测|推测|为什么|是否|能否|相同条件|条件.{0,8}(?:相同|一致)|比例|同比|环比|分数|年龄|工资|薪资|薪酬|收入|死亡|感染|体检|建议|推荐|优缺点|步骤|方法|哪些部门|生效");
    public record Fact(String field,String label,String value,String unit,boolean approximate,String documentId,String chunkId,String chunkHash,int citation,int start,int end,String literal) {}
    public record Result(String answer,List<Map<String,Object>> citations,Map<String,Object> audit) {}
    public record Approximation(String answer,Map<String,Object> audit) {}
    private record Row(ComparisonEvidence.Participant participant,Map<String,Fact> facts,List<KbChunk> chunks) {}

    public static Optional<Result> answer(KnowledgeRoutingService.Turn turn,String question){
        if(turn==null||!turn.strict||turn.notice!=null||turn.evidencePlan==null||turn.scope==null||turn.scope.disabled()||!turn.scope.resolved()||!turn.scope.equals(turn.evidencePlan.scope())
            ||!Objects.equals(turn.user,turn.evidencePlan.userId())||turn.comparison.participants().size()!=2||turn.comparison.participants().stream().map(ComparisonEvidence.Participant::documentId).distinct().count()!=2||question==null)return Optional.empty();
        var conditionAssessment=ComparisonConditions.inspect(turn);
        if(conditionAssessment.get("fields") instanceof List<?> fields&&fields.stream().anyMatch(x->x instanceof ComparisonConditions.Assessment a&&a.state().equals("EXPLICIT_CONFLICT")))return Optional.empty();
        String intent=question;
        for(var p:turn.comparison.participants())intent=intent.replace(p.filename(),"");
        String fieldContext=intent+turn.comparison.participants().stream().map(ComparisonEvidence.Participant::query).collect(java.util.stream.Collectors.joining("\n"));
        String unqualified=fieldContext.replaceAll("(?:可报|符合条件)(?:的)?(?:岗位|职位)总数","");
        if(unqualified.matches("(?s).*(?:(?:岗位|职位)总数|(?:总|全部|所有)(?:岗位|职位)数).*"))return Optional.empty();
        if(COMPLEX.matcher(intent).find()||!intent.matches("(?s).*(?:差额|差值|数量差|数值差|相差|多了多少|少了多少|少了哪些|多了哪些|比较.*(?:岗位数|人数|总数|金额)).*"))return Optional.empty();
        var citations=new ArrayList<Map<String,Object>>();
        var collected=sourceRows(turn,citations);if(collected.isEmpty())return Optional.empty();var rows=collected.get();
        var a=rows.get(0);var b=rows.get(1);
        if(!a.facts().keySet().equals(b.facts().keySet()))return Optional.empty();
        var needed=new LinkedHashSet<String>();
        if(intent.matches("(?s).*(?:岗位|职位).*"))needed.add("positions");
        if(intent.matches("(?s).*(?:人数|招录|招聘).*"))needed.add("recruits");
        if(intent.contains("订单"))needed.add("orders");if(intent.contains("记录"))needed.add("records");
        if(intent.contains("合同"))needed.add("contract");else if(intent.contains("金额"))needed.add("amount");
        if(!a.facts().keySet().containsAll(needed))return Optional.empty();
        if(intent.contains("两个数")&&a.facts().size()!=2)return Optional.empty();
        var fieldsToAnswer=needed.isEmpty()?a.facts().keySet():needed;
        boolean reasons=intent.matches("(?s).*(?:原因|排除项|排除规则).*"),onlyDelta=intent.matches("(?s).*(?:只|仅)(?:给|要|回答)(?:出)?(?:差值|差额).*"),noQuotes=intent.matches("(?s).*(?:不要|不用|无需)(?:贴|附|展示|引用)?(?:原文|摘录).*" );
        var reasonsByDocument=new LinkedHashMap<String,String>();
        if(reasons){
            if(noQuotes||onlyDelta)return Optional.empty();
            for(var row:rows)for(var c:row.chunks())for(String line:c.getContent().split("\\R"))if(line.matches("^[\\s*]*排除(?:项|规则)[：:].{1,350}")){
                var cite=citations.stream().filter(x->c.getId().equals(x.get("chunkId"))).findFirst().orElseThrow();
                String text="《"+escape(row.participant().filename())+"》明确写出的排除项["+cite.get("index")+"]：\n> "+escape(line.trim());
                if(reasonsByDocument.putIfAbsent(row.participant().documentId(),text)!=null)return Optional.empty();
            }
            if(reasonsByDocument.isEmpty())return Optional.empty();
        }
        var out=new StringBuilder();var calculations=new ArrayList<Map<String,Object>>();
        if(!onlyDelta)for(var row:rows){
            out.append("《").append(escape(row.participant().filename())).append("》：");
            out.append(String.join("；",fieldsToAnswer.stream().map(row.facts()::get).map(x->x.label()+" "+display(x)+"["+x.citation()+"]").toList())).append("。\n\n");
        }
        out.append("按原文数值计算（《").append(escape(a.participant().filename())).append("》减《").append(escape(b.participant().filename())).append("》）：\n");
        for(String key:fieldsToAnswer){
            var x=a.facts().get(key);var y=b.facts().get(key);if(!x.unit().equals(y.unit()))return Optional.empty();
            BigDecimal delta=new BigDecimal(x.value()).subtract(new BigDecimal(y.value()));boolean approx=x.approximate()||y.approximate();
            String signed=delta.stripTrailingZeros().toPlainString(),direction=delta.signum()>0?"多":delta.signum()<0?"少":"相差";
            out.append("- ").append(x.label()).append("：").append(display(x)).append(" − ").append(display(y)).append(" = ").append(approx?"约 ":"").append(signed).append(x.unit()).append("（").append(direction).append(approx?"约 ":"").append(delta.abs().stripTrailingZeros().toPlainString()).append(x.unit()).append("）[").append(x.citation()).append("][").append(y.citation()).append("]。\n");
            calculations.add(Map.of("field",key,"left",x,"right",y,"operation","left_minus_right","value",signed,"approximate",approx,"unit",x.unit()));
        }
        out.append("\n这只是两份文件所列数值之差。现有证据尚未完整核对实际筛选或统计口径；未写明不等于相反，不能据此断定口径相同或不同，也不能认定差额成因。");
        if(reasons){out.append("\n\n").append(String.join("\n\n",reasonsByDocument.values())).append("\n\n以上是文件自述的排除规则；没有逐项对应关系，不能将其直接认定为上述数量差或人数差的原因。文件中的报考人属性不代表提问者身份。");}
        String answer=out.toString();var used=AnswerCitations.used(answer,citations);
        return Optional.of(new Result(answer,used,Map.of("kind","explicit_source_values_and_decimal_arithmetic","scopeEquivalence","UNKNOWN","claimVerification","only_listed_values_calculations_and_literal_exclusions","facts",rows.stream().flatMap(r->r.facts().values().stream()).toList(),"calculations",calculations,"modelRequests",0)));
    }
    private static boolean valid(KnowledgeRoutingService.Turn turn){
        return turn!=null&&turn.strict&&turn.notice==null&&turn.evidencePlan!=null&&turn.scope!=null&&!turn.scope.disabled()&&turn.scope.resolved()
            &&turn.scope.equals(turn.evidencePlan.scope())&&Objects.equals(turn.user,turn.evidencePlan.userId())&&turn.comparison.participants().size()==2
            &&turn.comparison.participants().stream().map(ComparisonEvidence.Participant::documentId).distinct().count()==2;
    }
    private static Optional<List<Row>> sourceRows(KnowledgeRoutingService.Turn turn,List<Map<String,Object>> citations){
        if(!valid(turn))return Optional.empty();
        var rows=new ArrayList<Row>();
        for(var participant:turn.comparison.participants()){
            var versions=turn.evidencePlan.versions().stream().filter(v->v.documentId().equals(participant.documentId())&&Objects.equals(v.filename(),participant.filename())).toList();
            if(versions.size()!=1||!participant.filename().matches("(?i).+\\.(?:md|txt)"))return Optional.empty();
            var version=versions.get(0);if(version.contentHash()==null||!version.contentHash().matches("[a-f0-9]{64}")||version.snapshotHash()==null||!version.snapshotHash().matches("[a-f0-9]{64}"))return Optional.empty();
            var chunks=turn.chunks.stream().filter(c->participant.documentId().equals(c.getDocumentId())).toList();
            if(chunks.isEmpty()||chunks.size()>3||!turn.scope.documentIds().contains(participant.documentId()))return Optional.empty();
            var facts=new LinkedHashMap<String,Fact>();
            for(var c:chunks){
                if(!turn.scope.contains(c)||!Objects.equals(c.getUserId(),turn.user)||!Objects.equals(c.getCollectionId(),version.collectionId())||c.getId()==null||c.getContent()==null||c.getContent().length()>1800
                    ||c.getContent().contains("```")||c.getContent().contains("~~~")||c.getSourceStart()==null||c.getSourceEnd()==null||c.getSourceStart()<0||c.getSourceEnd()-c.getSourceStart()!=c.getContent().length())return Optional.empty();
                var cite=CitationRegistry.register(citations,c,participant.filename());cite.put("versionNumber",version.versionNumber());cite.put("logicalDocumentId",version.logicalDocumentId());
                for(var spec:METRICS){
                    var matches=spec.pattern().matcher(c.getContent());
                    while(matches.find()){
                        int lineStart=c.getContent().lastIndexOf('\n',matches.start())+1;
                        String prefix=c.getContent().substring(lineStart,matches.start());
                        // Questions, negations, bounds, ranges and conditional examples are not observed scalar totals.
                        int lineEnd=c.getContent().indexOf('\n',matches.end());if(lineEnd<0)lineEnd=c.getContent().length();
                        String line=c.getContent().substring(lineStart,lineEnd);
                        if(prefix.matches("(?s).*(?:不是|并非|非|不含|不计|至少|至多|不少于|不超过|假设|例如|示例|如果|若|旧值|原值|曾为|此前|是否|能否|可能).*" )||line.matches("(?s).*(?:[?？]|错误|错项|反例|示例|不是|并非|旧稿|历史|更正前|原为|现改为).*"))return Optional.empty();
                        BigDecimal value;
                        try{value=new BigDecimal(matches.group(2).replace(",",""));}catch(NumberFormatException ex){return Optional.empty();}
                        if(value.precision()>18||(!Set.of("amount","contract").contains(spec.key())&&value.scale()>0))return Optional.empty();
                        var fact=new Fact(spec.key(),spec.label(),value.stripTrailingZeros().toPlainString(),matches.group(3),!matches.group(1).isEmpty(),c.getDocumentId(),c.getId(),(String)cite.get("chunkHash"),(Integer)cite.get("index"),matches.start(),matches.end(),matches.group());
                        var previous=facts.putIfAbsent(spec.key(),fact);
                        if(previous!=null&&(!previous.value().equals(fact.value())||!previous.unit().equals(fact.unit())||previous.approximate()!=fact.approximate()))return Optional.empty();
                    }
                }
            }
            if(facts.isEmpty())return Optional.empty();rows.add(new Row(participant,facts,chunks));
        }
        return Optional.of(List.copyOf(rows));
    }
    /** Numeric grounding for generative comparisons uses the same validated facts as local delivery. */
    public static String numericHint(KnowledgeRoutingService.Turn turn){
        var rows=sourceRows(turn,new ArrayList<>());if(rows.isEmpty())return "";
        var a=rows.get().get(0);var b=rows.get().get(1);var lines=new ArrayList<String>();
        for(String field:a.facts().keySet()){
            var x=a.facts().get(field);var y=b.facts().get(field);
            if(y==null||!x.unit().equals(y.unit())||(!x.approximate()&&!y.approximate()))continue;
            String delta=new BigDecimal(x.value()).subtract(new BigDecimal(y.value())).stripTrailingZeros().toPlainString();
            int left=turn.chunks.indexOf(a.chunks().stream().filter(c->c.getId().equals(x.chunkId())).findFirst().orElseThrow())+1;
            int right=turn.chunks.indexOf(b.chunks().stream().filter(c->c.getId().equals(y.chunkId())).findFirst().orElseThrow())+1;
            lines.add(x.label()+"：原文["+left+"] "+display(x)+"；原文["+right+"] "+display(y)+"；前者减后者为约 "+delta+x.unit()+"。它是原文数值之差，不证明统计口径或成因。");
        }
        return lines.isEmpty()?"":"【约数计算边界】未问数量差时不要额外添加数值差。若为回答所需而写数值或差额，输入任一为约数，差额及后文复述也必须保留‘约’，不得先写约数再给精确差额。只引用本轮对应来源，不把计算冒称原文。\n"+String.join("\n",lines);
    }
    /** Only restore a missing approximation marker on an unambiguous, cited scalar difference. */
    public static Approximation preserveApproximation(KnowledgeRoutingService.Turn turn,String answer,List<Map<String,Object>> used){
        if(answer==null||answer.isBlank()||used==null||answer.contains("```")||answer.contains("~~~"))return new Approximation(answer,Map.of());
        var rows=sourceRows(turn,new ArrayList<>());if(rows.isEmpty())return new Approximation(answer,Map.of());
        var a=rows.get().get(0);var b=rows.get().get(1);String current=answer;var changes=new ArrayList<Map<String,Object>>();
        for(String field:a.facts().keySet()){
            var x=a.facts().get(field);var y=b.facts().get(field);
            if(y==null||!x.unit().equals(y.unit())||(!x.approximate()&&!y.approximate()))continue;
            if(java.util.stream.Stream.of(x,y).anyMatch(f->used.stream().noneMatch(c->f.chunkId().equals(c.get("chunkId"))&&f.documentId().equals(c.get("documentId"))&&f.chunkHash().equals(c.get("chunkHash")))))continue;
            String aliases=switch(field){case "recruits"->"计划招录人数|招录人数|人数";case "positions"->"可报岗位数|岗位数|职位数";case "orders"->"订单总数|订单数";case "records"->"记录总数|记录数";case "amount"->"合计金额|总金额";case "contract"->"合同金额";default->"(?!)";};
            var pattern=Pattern.compile("(?:"+aliases+")[\\h]*(?:相差|差额(?:为|是)?|差值(?:为|是)?|差)[\\h]*([0-9]+(?:\\.[0-9]+)?)[\\h]*"+Pattern.quote(x.unit())+"(?![\\p{L}0-9%％])");
            var matcher=pattern.matcher(current);var edits=new ArrayList<int[]>();
            BigDecimal delta=new BigDecimal(x.value()).subtract(new BigDecimal(y.value())).abs();
            while(matcher.find()){
                int start=matcher.start(),boundary=Math.max(Math.max(current.lastIndexOf('\n',start),current.lastIndexOf('。',start)),current.lastIndexOf('；',start))+1;
                int lineEnd=current.indexOf('\n',start);if(lineEnd<0)lineEnd=current.length();
                String line=current.substring(boundary,lineEnd),prefix=current.substring(boundary,start);
                if(line.matches("(?s).*['`‘’“”「」\"<>].*")||prefix.matches("(?s).*(?:不|未|否|若|如果|假设|例如|示例|至少|至多|超过|小于|大于|另一个|另一项|其他项目).*"))continue;
                if(new BigDecimal(matcher.group(1)).compareTo(delta)==0)edits.add(new int[]{matcher.start(1),matcher.end(1)});
            }
            for(int i=edits.size()-1;i>=0;i--){int[] e=edits.get(i);changes.add(Map.of("field",field,"start",e[0],"end",e[1],"original",current.substring(e[0],e[1]),"inserted","约 ","left",x,"right",y));current=current.substring(0,e[0])+"约 "+current.substring(e[0]);}
        }
        if(changes.isEmpty())return new Approximation(answer,Map.of());
        return new Approximation(current,Map.of("kind","restore_approximation_on_verified_difference_not_semantic_verification","inputAnswerSha256",FolderPathService.digest(answer.getBytes(java.nio.charset.StandardCharsets.UTF_8)),"offsetBasis","working_answer_before_each_field_changes_utf16","changes",changes));
    }
    private static String display(Fact f){return(f.approximate()?"约 ":"")+f.value()+f.unit();}
    private static String escape(String s){return s.replace("\r","").replace("\n"," ").replace("&","&amp;").replace("\\","\\\\").replace("[","\\[").replace("]","\\]").replace("`","&#96;").replace("<","&lt;").replace(">","&gt;");}
}
