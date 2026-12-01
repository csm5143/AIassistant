package com.aiproject.aiassitant.module.tools.workspace;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/** Match complete, unambiguous commands for one explicitly attached PDF. */
public record DirectPdfOperation(String operation, String pages, int rotation) {
    private static final String GROUP = "\\d{1,5}(?:-\\d{1,5})?(?:,\\d{1,5}(?:-\\d{1,5})?)*";
    private static final Pattern EXTRACT = Pattern.compile("(?:把|将)?(?:这个|这份|该)?PDF(?:的)?第?(" + GROUP + ")页(?:导出|提取|另存为PDF)");
    private static final Pattern EXTRACT_FIRST = Pattern.compile("(?:导出|提取)(?:这个|这份|该)?PDF(?:的)?第?(" + GROUP + ")页");
    private static final Pattern SPLIT = Pattern.compile("(?:把|将)?(?:这个|这份|该)?PDF(?:按|拆分为|拆成)第?(" + GROUP + "(?:;" + GROUP + ")+)(?:页)?(?:拆分)?");
    private static final Pattern ROTATE = Pattern.compile("(?:把|将)?(?:这个|这份|该)?PDF(?:的)?第?(" + GROUP + ")页(顺时针|逆时针)?旋转(-?90|180|270)度");

    public static Optional<DirectPdfOperation> match(String question) {
        if (question == null || question.length() > 160) return Optional.empty();
        String text = question.replaceAll("\\s+", "").replace('，', ',').replace('、', ',').replace('；', ';')
            .replaceAll("[–—－至到]", "-").replaceFirst("^(?:请帮我|帮我|请)", "").replaceFirst("[。！!]$", "")
            .toUpperCase(java.util.Locale.ROOT);
        for (var pattern : List.of(EXTRACT, EXTRACT_FIRST, SPLIT, ROTATE)) {
            var match = pattern.matcher(text);
            if (!match.matches()) continue;
            if (pattern == ROTATE) {
                int angle = Integer.parseInt(match.group(3));
                if (match.group(2) != null && angle < 0) return Optional.empty();
                if ("逆时针".equals(match.group(2))) angle = Math.floorMod(-angle, 360);
                return Optional.of(new DirectPdfOperation("ROTATE", match.group(1), angle));
            }
            return Optional.of(new DirectPdfOperation(pattern == SPLIT ? "SPLIT" : "EXTRACT", match.group(1), 90));
        }
        return Optional.empty();
    }

    public Map<String, Object> arguments(String fileId) {
        return Map.of("operation", operation, "fileIds", List.of(fileId), "pages", pages, "rotation", rotation);
    }
}
