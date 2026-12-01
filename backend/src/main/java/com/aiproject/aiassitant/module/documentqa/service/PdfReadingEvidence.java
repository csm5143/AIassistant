package com.aiproject.aiassitant.module.documentqa.service;

import com.aiproject.aiassitant.module.documentqa.service.DocumentQaService.DocSession;
import com.aiproject.aiassitant.module.documentqa.service.DocumentQaService.SearchHit;
import dev.langchain4j.data.message.UserMessage;

import java.util.*;
import java.util.regex.Pattern;

/** Bounded evidence from PDF text already read for this attachment. */
public final class PdfReadingEvidence {
    private static final Pattern PAGE = Pattern.compile(
            "第\\s*([0-9零〇一二两三四五六七八九十百千]+)\\s*页|\\bpages?\\s*([0-9]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern RANGE = Pattern.compile(
            "第\\s*([0-9零〇一二两三四五六七八九十百千]+)\\s*(?:页\\s*)?(?:到|至|[-–—])\\s*(?:第\\s*)?([0-9零〇一二两三四五六七八九十百千]+)\\s*页");
    private static final Pattern OVERVIEW = Pattern.compile(
            "大概.{0,12}(讲|说|写|是|内容)|主要.{0,6}(讲|说|写|内容)|讲了什么|是什么内容|概括|总结|摘要|概览|简介|\\b(overview|summary|summari[sz]e|what.+about)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern QUESTION = Pattern.compile("第\\s*([0-9零〇一二两三四五六七八九十百]+)\\s*(?:道\\s*)?题");
    private static final Pattern FOLLOWUP = Pattern.compile("^(那|所以|这道|这条|它|刚才|再|继续|选项|why\\b|what about\\b)|呢[？?。]?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern WORD = Pattern.compile("\\p{IsHan}+|[a-z0-9][a-z0-9_-]+");
    private static final int MAX_CONTEXT = 12_000;

    private PdfReadingEvidence() {}

    public static List<Integer> requestedPages(String question) {
        var pages = new TreeSet<Integer>();
        var range = RANGE.matcher(question);
        while (range.find()) {
            int first = pageNumber(range.group(1)), last = pageNumber(range.group(2));
            if (first > 0 && first <= last) for (int page = first; page <= last && pages.size() < 12; page++) pages.add(page);
        }
        var matcher = PAGE.matcher(question);
        while (matcher.find() && pages.size() < 12) {
            int page = pageNumber(matcher.group(1) == null ? matcher.group(2) : matcher.group(1));
            if (page > 0) pages.add(page);
        }
        return List.copyOf(pages);
    }

    public static boolean overview(String question) { return requestedPages(question).isEmpty() && OVERVIEW.matcher(question).find(); }

    public static List<SearchHit> select(DocSession session, String question) {
        List<Integer> pages = requestedPages(question);
        int number = questionNumber(question);
        String previous = lastQuestion(session);
        boolean follows = question.length() <= 100 && FOLLOWUP.matcher(question.strip()).find();
        if (pages.isEmpty() && number == 0 && follows && !overview(question)) pages = requestedPages(previous);
        if (!pages.isEmpty()) {
            var target = new HashSet<>(pages);
            var indices = new ArrayList<Integer>();
            for (int i = 0; i < session.locations.size(); i++) {
                if (target.contains(session.locations.get(i).page())) indices.add(i);
            }
            return bounded(session, indices);
        }
        if (number == 0 && follows) number = questionNumber(previous);
        if (number > 0) {
            var numbered = numberedQuestion(session, number);
            if (!numbered.isEmpty()) return numbered;
        }
        if (session.chunks.stream().mapToInt(String::length).sum() <= MAX_CONTEXT) {
            return DocumentEvidenceSelector.complete(session);
        }
        if (overview(question)) return distributed(session);
        return relevant(session, question, follows && !overview(previous) ? previous : "");
    }

    private static String lastQuestion(DocSession session) {
        String latest = "";
        for (int i = session.history.size() - 1; i >= 0; i--) {
            if (!(session.history.get(i) instanceof UserMessage user) || !user.hasSingleText()) continue;
            String question = user.singleText();
            if (latest.isEmpty()) latest = question;
            if (!requestedPages(question).isEmpty() || questionNumber(question) > 0 || question.length() > 100
                    || !FOLLOWUP.matcher(question.strip()).find()) return question;
        }
        return latest;
    }

    private static int questionNumber(String question) {
        var matcher = QUESTION.matcher(question);
        if (!matcher.find()) return 0;
        int number = pageNumber(matcher.group(1));
        return matcher.find() ? 0 : number;
    }

    private static List<SearchHit> numberedQuestion(DocSession session, int number) {
        var head = Pattern.compile("(?m)^\\s*(?:第\\s*" + number + "\\s*题|0?" + number + "\\s*[.、．:：)）])");
        var indices = new TreeSet<Integer>();
        for (int i = 0; i < session.chunks.size() && indices.size() < 15; i++) {
            if (!head.matcher(session.chunks.get(i)).find()) continue;
            indices.add(i);
            for (int next = i + 1; next < Math.min(session.chunks.size(), i + 3); next++) indices.add(next);
        }
        return bounded(session, indices);
    }

    private static List<SearchHit> distributed(DocSession session) {
        int count = Math.min(session.chunks.size(), 24);
        var indices = new ArrayList<Integer>();
        for (int i = 0; i < count; i++) indices.add(count == 1 ? 0 : i * (session.chunks.size() - 1) / (count - 1));
        return bounded(session, indices);
    }

    private static List<SearchHit> relevant(DocSession session, String question, String previous) {
        var primary = terms(question);
        var prior = terms(previous);
        var ranked = new ArrayList<SearchHit>();
        for (int i = 0; i < session.chunks.size(); i++) {
            String text = session.chunks.get(i), lower = text.toLowerCase(Locale.ROOT);
            long score = 3 * primary.stream().filter(lower::contains).count() + prior.stream().filter(lower::contains).count();
            if (score > 0) ranked.add(new SearchHit(text, score, i + 1));
        }
        ranked.sort(Comparator.comparingDouble(SearchHit::score).reversed().thenComparingInt(SearchHit::chunkIndex));
        var indices = new TreeSet<Integer>();
        for (var hit : ranked.stream().limit(5).toList()) {
            int index = hit.chunkIndex() - 1;
            for (int j = Math.max(0, index - 1); j <= Math.min(session.chunks.size() - 1, index + 1); j++) indices.add(j);
        }
        return bounded(session, indices);
    }

    private static Set<String> terms(String question) {
        var words = new LinkedHashSet<String>();
        var matcher = WORD.matcher(question.toLowerCase(Locale.ROOT)
                .replaceAll("请问|请你|帮我|这份|文档|文件|详细|为什么|什么|一下|告诉我|进一步|继续|这个|刚才", " "));
        while (matcher.find() && words.size() < 32) {
            String word = matcher.group();
            if (Character.UnicodeScript.of(word.codePointAt(0)) == Character.UnicodeScript.HAN) {
                int[] chars = word.codePoints().toArray();
                for (int i = 0; i + 1 < chars.length && words.size() < 32; i++) words.add(new String(chars, i, 2));
            } else if (!Set.of("the", "this", "and", "what", "about", "does").contains(word)) words.add(word);
        }
        return words;
    }

    private static List<SearchHit> bounded(DocSession session, Collection<Integer> indices) {
        int size = 0;
        var hits = new ArrayList<SearchHit>();
        for (int index : indices) {
            String chunk = session.chunks.get(index);
            if (size + chunk.length() > MAX_CONTEXT) break;
            hits.add(new SearchHit(chunk, 1, index + 1));
            size += chunk.length();
        }
        return hits;
    }

    private static int pageNumber(String value) {
        if (value.matches("[0-9]{1,6}")) return Integer.parseInt(value);
        if (!value.matches("[零〇一二两三四五六七八九十百千]{1,8}")) return 0;
        int total = 0, digit = 0;
        for (char c : value.toCharArray()) {
            int unit = switch (c) { case '十' -> 10; case '百' -> 100; case '千' -> 1000; default -> 0; };
            if (unit > 0) { total += Math.max(1, digit) * unit; digit = 0; }
            else {
                int next = "零一二三四五六七八九".indexOf(c);
                digit = 10 * digit + (c == '两' ? 2 : c == '〇' ? 0 : Math.max(0, next));
                if (digit > 999999) return 0;
            }
        }
        return total + digit;
    }
}
