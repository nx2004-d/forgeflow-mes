package com.forgeflow.mes.printing;

import java.util.regex.Pattern;

/** Shared by order entry, archive lookup and old-order dispatch. Keep mes_route_source_v in sync. */
public enum PrintIntent {
    REQUIRED, EXCLUDED, UNSPECIFIED, REVIEW;

    private static final String TERM = "(UV\\s*(3D\\s*)?(印刷)?|丝网印刷|丝网印|印刷|丝印|移印|数码印刷|数码印|喷印|胶印|Offset\\s+Print|印样)";
    static final String PREFIX = "(无需|不需要|不做|不用|不要|取消|没有|无须|不|无|免)\\s*(做\\s*)?";
    private static final String SUFFIX = "\\s*(已取消|取消|不用做|不做)(?!\\s*(样品|打样|大货|量产))";
    static final Pattern MENTION = Pattern.compile(TERM, Pattern.CASE_INSENSITIVE);
    private static final Pattern NEGATED = Pattern.compile(PREFIX + TERM + "|" + TERM + SUFFIX, Pattern.CASE_INSENSITIVE);
    private static final Pattern UNCLEAR = Pattern.compile("(仅|只)\\s*印样|是否\\s*(需要\\s*)?" + TERM
        + "|" + TERM + "\\s*(样品|打样|大货|量产)?\\s*(待确认|未确认|待定|[?？])", Pattern.CASE_INSENSITIVE);

    public static PrintIntent classify(String... fields) {
        boolean positive = false, negative = false;
        for (String field : fields) {
            if (field == null) continue;
            if (UNCLEAR.matcher(field).find()) return REVIEW;
            String remaining = NEGATED.matcher(field).replaceAll("");
            negative |= !remaining.equals(field);
            positive |= MENTION.matcher(remaining).find();
        }
        if (positive && negative) return REVIEW;
        if (positive) return REQUIRED;
        return negative ? EXCLUDED : UNSPECIFIED;
    }
}
