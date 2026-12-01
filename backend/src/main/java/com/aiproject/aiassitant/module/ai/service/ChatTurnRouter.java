package com.aiproject.aiassitant.module.ai.service;

import com.aiproject.aiassitant.module.chat.entity.ChatSession;
import com.aiproject.aiassitant.module.documentqa.service.PdfReadingEvidence;
import com.aiproject.aiassitant.module.tools.workspace.ToolFileStore;

import java.text.Normalizer;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

public final class ChatTurnRouter {
    public enum Kind { CHAT, KNOWLEDGE, ATTACHMENT, MIXED, FILE_OPERATION }

    public record Plan(Kind kind, List<String> attachmentIds, boolean preparedReader,
                       boolean textFirst, Integer page, boolean layout) {
        int modelBudget(int ceiling) {
            int budget = switch (kind) {
                case ATTACHMENT -> 5;
                case MIXED, FILE_OPERATION -> 7;
                default -> ceiling;
            };
            return Math.max(1, Math.min(ceiling,budget));
        }

        boolean attachmentOnly() {
            return kind == Kind.ATTACHMENT || kind == Kind.FILE_OPERATION;
        }

        boolean usesAttachments() {
            return attachmentOnly() || kind == Kind.MIXED;
        }
    }

    private static final Set<String> DOCUMENTS = Set.of("pdf", "txt", "md", "doc", "docx");
    private static final String FILE = "(?:附件|刚(?:刚|才)?上传的(?:试卷|讲义|文件|文档|资料)?|上传的文件|对话文件|这[份个]\\s*(?:试卷|讲义|文件|文档|PDF|资料)|attached (?:file|document|pdf)|this (?:file|document|pdf))";
    private static final Pattern ATTACHMENT = Pattern.compile(FILE, Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTACHMENT_ONLY = Pattern.compile("(?:只|仅)(?:需要|需|能)?(?:看|查|读|用|使用|依据|根据|参考|基于|分析|从)?[「《“\\s]*(?:" + FILE + ")|(?:only|solely).{0,22}(?:attachment|attached file)", Pattern.CASE_INSENSITIVE);
    private static final Pattern EXPLICIT_ATTACHMENT = Pattern.compile("附件|上传|对话文件|attach",Pattern.CASE_INSENSITIVE);
    private static final Pattern KNOWLEDGE = Pattern.compile("知识库|knowledge base", Pattern.CASE_INSENSITIVE);
    private static final Pattern KNOWLEDGE_EXCLUDED = Pattern.compile("(?:不要|不|无需|不用|别)(?:再)?(?:使用|看|查|读|用|检索|参考|结合|访问)?(?:任何)?知识库|(?:without|do not use)(?: the)? knowledge base", Pattern.CASE_INSENSITIVE);
    private static final Pattern KNOWLEDGE_ONLY = Pattern.compile("(?:只|仅)(?:需要|需)?(?:查|看|用|使用|依据|根据|参考|基于|从)知识库|(?:不要|不|无需|不用|别)(?:再)?(?:使用|看|查|读|用|参考)(?:" + FILE + ")", Pattern.CASE_INSENSITIVE);
    private static final Pattern COMBINE = Pattern.compile("结合|对照|对比|比较|参照|联合|交叉|\\b(compare|combine|cross-check)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ACTION = Pattern.compile("合并|拆分|拆成|分拆|旋转|提取.{0,24}(页|字段|信息)|PDF.{0,30}页.*提取|抽取|汇总.{0,12}(表|字段)|导出|另存为|下载|(?:生成|制作|写|做|整理).{0,15}(报告|周报|文档|文件|word|pdf|excel|图表|表格)|去重|按.{0,8}(月|年|类别).{0,8}统计|\\b(merge|split|rotate|extract|export|download|deduplicate)\\b|\\b(create|generate|make)\\b.{0,40}\\b(report|docx|pdf|xlsx|chart)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern FILE_TARGET = Pattern.compile("pdf|docx?|xlsx?|excel|word|报告|周报|文件|文档|图表|表格|attachment|\\breport\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern FOLLOWUP = Pattern.compile("^(那|所以|这道|这条|它|刚才|再|继续|选项|why\\b|what about\\b)|呢[？?。]?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern DOCUMENT_OVERVIEW = Pattern.compile("总结|概括|摘要|概览|主要内容|全文精读|讲了什么|\\b(summary|summarize|overview)\\b",Pattern.CASE_INSENSITIVE);
    private static final Pattern DOCUMENT_QUESTION = Pattern.compile("^(?:请)?(?:帮我)?(?:看看|看一下|阅读|读一下|总结|概括|解释|概览)|第\\s*[0-9一二两三四五六七八九十百]+\\s*(?:页|题)|(?:讲|写|说)了什么",Pattern.CASE_INSENSITIVE);
    private static final Pattern PAGE_FOLLOWUP = Pattern.compile("第\\s*[0-9零〇一二两三四五六七八九十百]+\\s*(?:道\\s*)?题");
    private static final Pattern FULL = Pattern.compile("全文精读|完整解析|全文核验|核验统计|逐[页行题]|列出全部|每一道|总数|合计|统计.{0,16}(多少|数量|个数|每种|每类|全文|全部)|\\b(full document|exact count|every page|total number)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern LAYOUT = Pattern.compile("分栏|双栏|版面|版式|跨页|表头|行列|选项.{0,4}对齐|(?:按|还原|核对|逐行读).{0,8}表格|\\b(layout|columns|table structure)\\b", Pattern.CASE_INSENSITIVE);

    private ChatTurnRouter() {}

    public static Plan plan(ChatSession session, String question, List<ToolFileStore.Asset> files,
                            boolean standaloneDocument, boolean pinned, boolean image, List<String> recentQuestions,
                            Kind recentKind, List<String> recentAttachmentIds) {
        var uploads = files.stream().filter(f -> "upload".equals(f.kind())).toList();
        boolean hasFiles = !uploads.isEmpty() || standaloneDocument;
        String normalized = normalize(question);
        var named = uploads.stream().filter(f -> mentions(normalized, f.name())).toList();
        boolean mentionsAttachment = !named.isEmpty() || ATTACHMENT.matcher(question).find();
        boolean onlyAttachment = ATTACHMENT_ONLY.matcher(question).find()
                || !named.isEmpty() && normalized.matches("^(?:请)?(?:只|仅)(?:看|查|读|用|依据|根据|参考|基于).*");
        boolean mentionsKnowledge = KNOWLEDGE.matcher(question).find();
        boolean excludesKnowledge = KNOWLEDGE_EXCLUDED.matcher(question).find();
        boolean onlyKnowledge = KNOWLEDGE_ONLY.matcher(question).find() && !onlyAttachment;
        String mode = session.getKnowledgeMode();
        boolean selected = "SELECTED".equals(mode) || "ALL".equals(mode);
        boolean standaloneIntent = standaloneDocument || DOCUMENT_QUESTION.matcher(question.strip()).find();
        boolean followup = question.length() <= 100 && FOLLOWUP.matcher(question.strip()).find();
        boolean recentAttachment = recentKind == Kind.ATTACHMENT || recentKind == Kind.MIXED;
        boolean allAttachments = question.contains("所有附件") || question.contains("全部附件") || question.contains("两份附件");
        var inherited = uploads.stream().filter(a -> recentAttachmentIds.contains(a.id())).toList();
        var candidates = allAttachments ? uploads : !named.isEmpty() ? named : followup && !mentionsAttachment && !inherited.isEmpty() ? inherited : uploads;
        var ids = candidates
                .stream().map(ToolFileStore.Asset::id).toList();

        if (pinned || onlyKnowledge) return new Plan(Kind.KNOWLEDGE, List.of(), false, false, null, false);
        if (hasFiles && !onlyAttachment && !excludesKnowledge
                && (mentionsAttachment || followup && recentAttachment)
                && (mentionsKnowledge || selected && COMBINE.matcher(question).find()
                || followup && !mentionsAttachment && recentKind == Kind.MIXED)) {
            return new Plan(Kind.MIXED, ids, false, false, null, false);
        }
        if (ACTION.matcher(question).find() && (hasFiles || FILE_TARGET.matcher(question).find())
                && (!mentionsKnowledge || excludesKnowledge || onlyAttachment)) {
            return new Plan(Kind.FILE_OPERATION, ids, false, false, null, false);
        }
        boolean independent = SimpleChatPlan.classify(session, question, image, Clock.systemUTC()).independent();
        if (hasFiles && (onlyAttachment || mentionsAttachment || followup && recentAttachment
                || !selected && !mentionsKnowledge && !independent && !image && standaloneIntent
                || excludesKnowledge && !independent && standaloneIntent)) {
            var first = uploads.size() == 1 ? uploads.get(0) : null;
            boolean reader = standaloneDocument && uploads.isEmpty()
                    || first != null && DOCUMENTS.contains(ToolFileStore.extension(first.name()))
                    && (!onlyAttachment || FULL.matcher(question).find() || LAYOUT.matcher(question).find() || DOCUMENT_OVERVIEW.matcher(question).find());
            boolean pdf = first != null && "pdf".equals(ToolFileStore.extension(first.name()));
            var pages = PdfReadingEvidence.requestedPages(question);
            Integer page = pages.isEmpty() ? null : pages.get(0);
            if (pdf && page == null && followup && !PAGE_FOLLOWUP.matcher(question).find()) {
                for (String previous : recentQuestions) {
                    var prior = PdfReadingEvidence.requestedPages(previous);
                    if (!prior.isEmpty()) { page = prior.get(0); break; }
                    if (!FOLLOWUP.matcher(previous.strip()).find()) break;
                }
            }
            boolean layout = pdf && LAYOUT.matcher(question).find();
            boolean textFirst = pdf && !FULL.matcher(question).find() && (!layout || page != null);
            return new Plan(Kind.ATTACHMENT, ids, reader, textFirst, textFirst ? page : null, textFirst && layout);
        }
        if (!hasFiles && EXPLICIT_ATTACHMENT.matcher(question).find() && (onlyAttachment || mentionsAttachment))
            return new Plan(Kind.ATTACHMENT, List.of(), false, false, null, false);
        return new Plan(selected || mentionsKnowledge ? Kind.KNOWLEDGE : Kind.CHAT, List.of(), false, false, null, false);
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
    }

    private static boolean mentions(String normalizedQuestion, String name) {
        String full = normalize(name);
        String stem = full.replaceFirst("\\.[a-z0-9]{1,5}$", "");
        return normalizedQuestion.contains(full) || stem.length() >= 3 && normalizedQuestion.contains(stem);
    }

    static String knowledgeQuestion(String question, List<ToolFileStore.Asset> assets) {
        String result = question;
        for (var asset : assets) {
            String name = asset.name();
            result = result.replaceAll("(?iu)" + Pattern.quote(name), "对话附件");
        }
        return result;
    }
}
