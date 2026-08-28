package com.codepilot.memory.v2.retrieval;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Versioned, locale-independent tokenizer for source-code conversations. */
public final class DeterministicTokenizer {
    public static final String VERSION = "tokenizer-v1";

    private static final Pattern SEGMENT = Pattern.compile(
            "[\\p{IsHan}]+|[\\p{L}\\p{N}]+(?:[._/\\\\:-][\\p{L}\\p{N}._/\\\\:-]+)*");
    private static final Pattern CAMEL_BOUNDARY = Pattern.compile("(?<=[a-z0-9])(?=[A-Z])");
    private static final Pattern CODE_SEPARATOR = Pattern.compile("[._/\\\\:-]+");

    public List<String> tokenize(String text) {
        if (text == null || text.isBlank()) return List.of();
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFKC);
        List<String> tokens = new ArrayList<>();
        Matcher matcher = SEGMENT.matcher(normalized);
        while (matcher.find()) {
            String segment = matcher.group();
            if (containsHan(segment)) {
                addHanTokens(segment, tokens);
            } else {
                addCodeTokens(segment, tokens);
            }
        }
        return List.copyOf(tokens);
    }

    public String normalize(String text) {
        if (text == null) return "";
        return Normalizer.normalize(text, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ")
                .trim();
    }

    private void addHanTokens(String segment, List<String> tokens) {
        String value = segment.toLowerCase(Locale.ROOT);
        int[] points = value.codePoints().toArray();
        for (int point : points) tokens.add(new String(Character.toChars(point)));
        for (int index = 0; index + 1 < points.length; index++) {
            tokens.add(new String(points, index, 2));
        }
        if (points.length > 2) tokens.add(value);
    }

    private void addCodeTokens(String segment, List<String> tokens) {
        String exact = segment.toLowerCase(Locale.ROOT);
        tokens.add(exact);
        for (String pathPart : CODE_SEPARATOR.split(segment)) {
            if (pathPart.isBlank()) continue;
            for (String camelPart : CAMEL_BOUNDARY.split(pathPart)) {
                String token = camelPart.toLowerCase(Locale.ROOT);
                if (!token.isBlank() && !token.equals(exact)) tokens.add(token);
            }
        }
    }

    private boolean containsHan(String value) {
        return value.codePoints().anyMatch(point -> Character.UnicodeScript.of(point) == Character.UnicodeScript.HAN);
    }
}
