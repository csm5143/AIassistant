package com.aiproject.aiassitant.module.knowledge.service;

import com.aiproject.aiassitant.common.BizException;
import java.util.*;
import java.util.regex.Pattern;

/** Deterministic diff of complete parsed snapshots, never retrieval chunks or model guesses. */
public final class DocumentTextDiff {
    private DocumentTextDiff(){}
    public record Side(int start,int end,String preview,boolean truncated,Integer page,String title){}
    public record Change(String id,String kind,Side before,Side after,String note){}
    public record Result(String algorithm,String status,int beforeChars,int afterChars,List<Change> changes,List<String> warnings){}
    private record Line(int start,int end,String raw,String key){}
    private record Pair(int before,int after){}
    private static final Pattern SPACE=Pattern.compile("(?U)\\s+");
    private static final int MAX_CHARS=2_000_000,MAX_LINES=30_000,MAX_CHANGES=1000;
    private static final long MAX_CELLS=2_000_000;
    private static final String ALGORITHM="parsed-text-patience-lcs-v1";

    public static Result compare(SourceDocumentParser.SourceDocument before,SourceDocumentParser.SourceDocument after){
        if(before==null||after==null)throw new BizException(409,"历史原文快照缺失，不能比较；请保留原版本并重新导入");
        String a=before.text(),b=after.text();
        if(a==null||b==null)throw new BizException(409,"原文快照无效");
        if(a.length()>MAX_CHARS||b.length()>MAX_CHARS)throw new BizException(413,"全文对比每版最多200万字符，超限不能判断为无变化");
        if(a.equals(b))return new Result(ALGORITHM,"COMPLETE",a.length(),b.length(),List.of(),List.of("比较范围为已解析的全文；扫描、图片和表格中的解析遗漏需要核对原件。"));
        var changes=new ArrayList<Change>();
        if(normalize(a).equals(normalize(b))){add(changes,"FORMAT_ONLY",before,0,a.length(),after,0,b.length(),"解析文本仅有空白或换行变化；不判断原件版式。");}
        else{
            var left=lines(a);var right=lines(b);
            if(left.size()>MAX_LINES||right.size()>MAX_LINES)throw new BizException(413,"全文超过3万行对比上限，不能判断为无变化");
            var matches=anchors(left,right);
            // Refine repeated-line gaps with bounded LCS. The budget covers the entire comparison.
            var refined=new ArrayList<Pair>();var unaligned=new HashSet<String>();long remaining=MAX_CELLS;int ai=0,bi=0;
            for(var anchor:withSentinel(matches,left.size(),right.size())){
                long cells=(long)(anchor.before-ai)*(anchor.after-bi);
                if(cells>0&&cells<=remaining){refined.addAll(lcs(left,right,ai,anchor.before,bi,anchor.after));remaining-=cells;}
                else if(cells>remaining)unaligned.add(ai+":"+anchor.before+":"+bi+":"+anchor.after);
                if(anchor.before<left.size())refined.add(anchor);
                ai=anchor.before+1;bi=anchor.after+1;
            }
            ai=0;bi=0;
            for(var pair:withSentinel(refined,left.size(),right.size())){
                if(pair.before>ai||pair.after>bi){
                    int as=start(left,ai,a.length()),ae=start(left,pair.before,a.length());
                    int bs=start(right,bi,b.length()),be=start(right,pair.after,b.length());
                    String kind=as==ae?"ADDED":bs==be?"REMOVED":"MODIFIED";
                    String note="";
                    if(as<ae&&bs<be){
                        if(unaligned.contains(ai+":"+pair.before+":"+bi+":"+pair.after)){kind="UNCERTAIN";note="此区间达到对齐计算预算，已保留完整两侧范围；条款对应关系待确认。";}
                        else if(isTable(a.substring(as,ae))||isTable(b.substring(bs,be))){kind="UNCERTAIN";note="表格解析顺序或单元格对应关系待确认，请核对两侧原文。";}
                        else if((long)(pair.before-ai)*(pair.after-bi)>MAX_CELLS||similarity(a.substring(as,ae),b.substring(bs,be))<.25){kind="UNCERTAIN";note="两段文本处于相邻锚点之间，无法确定条款一一对应关系。";}
                    }
                    add(changes,kind,before,as,ae,after,bs,be,note);
                }
                if(pair.before<left.size()){
                    var x=left.get(pair.before);var y=right.get(pair.after);
                    if(!x.raw.equals(y.raw))add(changes,"FORMAT_ONLY",before,x.start,x.end,after,y.start,y.end,"解析文本仅有空白或换行变化。");
                }
                ai=pair.before+1;bi=pair.after+1;
            }
            markPossibleMoves(changes,before,after);
        }
        return new Result(ALGORITHM,"COMPLETE",a.length(),b.length(),List.copyOf(changes),List.of("结果比较完整解析文本；疑似移动和待确认匹配均需人工核对，未推断制度生效日期。"));
    }
    private static String normalize(String s){return SPACE.matcher(s).replaceAll(" ").strip();}
    private static List<Line> lines(String text){
        var result=new ArrayList<Line>();int from=0;
        for(int i=0;i<text.length();i++)if(text.charAt(i)=='\n'){String raw=text.substring(from,i+1);result.add(new Line(from,i+1,raw,normalize(raw)));from=i+1;}
        if(from<text.length()){String raw=text.substring(from);result.add(new Line(from,text.length(),raw,normalize(raw)));}
        return result;
    }
    private static int start(List<Line> lines,int index,int length){return index<lines.size()?lines.get(index).start:length;}
    /** Patience anchors: unique equal lines followed by a longest increasing subsequence. */
    private static List<Pair> anchors(List<Line> a,List<Line> b){
        var left=unique(a);var right=unique(b);var candidates=new ArrayList<Pair>();
        for(int i=0;i<a.size();i++){String key=a.get(i).key;Integer j=right.get(key);if(!key.isEmpty()&&Objects.equals(left.get(key),i)&&j!=null&&j>=0)candidates.add(new Pair(i,j));}
        int n=candidates.size();if(n==0)return List.of();
        int[] tails=new int[n],previous=new int[n];int size=0;
        for(int i=0;i<n;i++){
            int lo=0,hi=size;while(lo<hi){int mid=(lo+hi)/2;if(candidates.get(tails[mid]).after<candidates.get(i).after)lo=mid+1;else hi=mid;}
            previous[i]=lo==0?-1:tails[lo-1];tails[lo]=i;if(lo==size)size++;
        }
        var out=new ArrayList<Pair>();for(int i=tails[size-1];i>=0;i=previous[i])out.add(candidates.get(i));Collections.reverse(out);return out;
    }
    private static Map<String,Integer> unique(List<Line> lines){var map=new HashMap<String,Integer>();for(int i=0;i<lines.size();i++){String key=lines.get(i).key;map.put(key,map.containsKey(key)?-1:i);}return map;}
    private static List<Pair> withSentinel(List<Pair> input,int a,int b){var out=new ArrayList<>(input);out.add(new Pair(a,b));return out;}
    private static List<Pair> lcs(List<Line> a,List<Line> b,int as,int ae,int bs,int be){
        int n=ae-as,m=be-bs;var dp=new int[n+1][m+1];
        for(int i=n-1;i>=0;i--)for(int j=m-1;j>=0;j--)dp[i][j]=a.get(as+i).key.equals(b.get(bs+j).key)?1+dp[i+1][j+1]:Math.max(dp[i+1][j],dp[i][j+1]);
        var result=new ArrayList<Pair>();int i=0,j=0;
        while(i<n&&j<m){if(a.get(as+i).key.equals(b.get(bs+j).key)){result.add(new Pair(as+i++,bs+j++));}else if(dp[i+1][j]>=dp[i][j+1])i++;else j++;}
        return result;
    }
    private static boolean isTable(String text){return text.lines().anyMatch(line->line.strip().startsWith("|")||line.indexOf('\t')>=0);}
    private static double similarity(String a,String b){
        var x=grams(a);var y=grams(b);if(x.isEmpty()||y.isEmpty())return 0;
        long common=x.stream().filter(y::contains).count();return 2d*common/(x.size()+y.size());
    }
    private static Set<String> grams(String text){String s=normalize(text);var set=new HashSet<String>();for(int i=0;i+1<s.length()&&i<10000;i++)set.add(s.substring(i,i+2));return set;}
    private static Side side(SourceDocumentParser.SourceDocument source,int start,int end){
        if(start==end)return null;int to=Math.min(end,start+600);if(to<end&&Character.isHighSurrogate(source.text().charAt(to-1)))to--;
        var block=source.blocks().stream().filter(b->start>=b.start()&&start<b.end()).findFirst().orElse(null);
        return new Side(start,end,source.text().substring(start,to),to<end,block==null?null:block.page(),block==null?null:block.title());
    }
    private static void add(List<Change> changes,String kind,SourceDocumentParser.SourceDocument a,int as,int ae,SourceDocumentParser.SourceDocument b,int bs,int be,String note){
        if(changes.size()>=MAX_CHANGES)throw new BizException(413,"变化超过1000项，超出当前对比上限；不能判断为无变化");
        changes.add(new Change("change-"+(changes.size()+1),kind,side(a,as,ae),side(b,bs,be),note));
    }
    private static void markPossibleMoves(List<Change> changes,SourceDocumentParser.SourceDocument a,SourceDocumentParser.SourceDocument b){
        var removed=new HashMap<String,List<Integer>>();var added=new HashMap<String,List<Integer>>();
        for(int i=0;i<changes.size();i++){var c=changes.get(i);if(c.kind.equals("REMOVED")){String key=normalize(a.text().substring(c.before.start,c.before.end));if(key.length()>=12)removed.computeIfAbsent(key,k->new ArrayList<>()).add(i);}else if(c.kind.equals("ADDED")){String key=normalize(b.text().substring(c.after.start,c.after.end));if(key.length()>=12)added.computeIfAbsent(key,k->new ArrayList<>()).add(i);}}
        var drop=new HashSet<Integer>();for(var e:removed.entrySet()){var target=added.get(e.getKey());if(e.getValue().size()==1&&target!=null&&target.size()==1){int i=e.getValue().get(0),j=target.get(0);var old=changes.get(i);changes.set(i,new Change(old.id,"POSSIBLE_MOVE",old.before,changes.get(j).after,"两处解析文本一致，疑似段落移动；不推断引用关系或语义完全不变。"));drop.add(j);}}
        for(int i=changes.size()-1;i>=0;i--)if(drop.contains(i))changes.remove(i);
    }
}
