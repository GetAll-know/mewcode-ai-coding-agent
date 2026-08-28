package com.codepilot.tui;

import java.util.ArrayList;
import java.util.List;

/** ANSI-aware terminal cell measurement, truncation and wrapping. */
public final class TerminalText {
    private TerminalText() { }

    public static int cellWidth(String text) {
        if (text == null || text.isEmpty()) return 0;
        int width = 0;
        for (int offset = 0; offset < text.length();) {
            if (text.charAt(offset) == '\u001b') {
                offset = ansiEnd(text, offset);
                continue;
            }
            int codePoint = text.codePointAt(offset);
            width += cellWidth(codePoint);
            offset += Character.charCount(codePoint);
        }
        return width;
    }

    public static String truncateMiddle(String text, int maxCells) {
        if (text == null || maxCells <= 0) return "";
        if (cellWidth(text) <= maxCells) return text;
        if (maxCells <= 3) return ".".repeat(maxCells);
        int available = maxCells - 3;
        int leftBudget = (available + 1) / 2;
        int rightBudget = available / 2;
        return prefixByCells(text, leftBudget) + "..." + suffixByCells(text, rightBudget);
    }

    public static List<String> wrapAnsi(String text, int maxCells) {
        if (text == null) return List.of("");
        if (maxCells <= 0) return List.of(text);
        var lines = new ArrayList<String>();
        var current = new StringBuilder();
        int width = 0;
        int lastBreakIndex = -1;
        int widthAfterBreak = 0;
        for (int offset = 0; offset < text.length();) {
            char ch = text.charAt(offset);
            if (ch == '\n') {
                lines.add(current.toString());
                current.setLength(0);
                width = 0;
                lastBreakIndex = -1;
                widthAfterBreak = 0;
                offset++;
                continue;
            }
            if (ch == '\u001b') {
                int end = ansiEnd(text, offset);
                current.append(text, offset, end);
                offset = end;
                continue;
            }
            int codePoint = text.codePointAt(offset);
            int cells = cellWidth(codePoint);
            if (width > 0 && width + cells > maxCells) {
                if (lastBreakIndex > 0) {
                    lines.add(current.substring(0, lastBreakIndex));
                    String remainder = current.substring(lastBreakIndex + 1);
                    current.setLength(0);
                    current.append(remainder);
                    width = widthAfterBreak;
                } else {
                    lines.add(current.toString());
                    current.setLength(0);
                    width = 0;
                }
                lastBreakIndex = -1;
                widthAfterBreak = 0;
            }
            if (Character.isWhitespace(codePoint)) {
                lastBreakIndex = current.length();
                widthAfterBreak = 0;
            } else if (lastBreakIndex >= 0) {
                widthAfterBreak += cells;
            }
            current.appendCodePoint(codePoint);
            width += cells;
            offset += Character.charCount(codePoint);
        }
        lines.add(current.toString());
        return List.copyOf(lines);
    }

    private static int cellWidth(int codePoint) {
        int type = Character.getType(codePoint);
        if (type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK
                || type == Character.COMBINING_SPACING_MARK || Character.isISOControl(codePoint)) {
            return 0;
        }
        Character.UnicodeBlock block = Character.UnicodeBlock.of(codePoint);
        boolean wide = block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION
                || block == Character.UnicodeBlock.HANGUL_SYLLABLES
                || block == Character.UnicodeBlock.HIRAGANA
                || block == Character.UnicodeBlock.KATAKANA
                || block == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS
                || (codePoint >= 0x1F300 && codePoint <= 0x1FAFF);
        return wide ? 2 : 1;
    }

    private static int ansiEnd(String text, int offset) {
        int cursor = offset + 1;
        if (cursor < text.length() && text.charAt(cursor) == '[') {
            cursor++;
            while (cursor < text.length()) {
                char value = text.charAt(cursor++);
                if (value >= '@' && value <= '~') break;
            }
        }
        return cursor;
    }

    private static String prefixByCells(String text, int budget) {
        var result = new StringBuilder();
        int width = 0;
        for (int offset = 0; offset < text.length();) {
            int codePoint = text.codePointAt(offset);
            int cells = cellWidth(codePoint);
            if (width + cells > budget) break;
            result.appendCodePoint(codePoint);
            width += cells;
            offset += Character.charCount(codePoint);
        }
        return result.toString();
    }

    private static String suffixByCells(String text, int budget) {
        var result = new StringBuilder();
        int width = 0;
        for (int offset = text.length(); offset > 0;) {
            int codePoint = text.codePointBefore(offset);
            int cells = cellWidth(codePoint);
            if (width + cells > budget) break;
            result.insert(0, Character.toChars(codePoint));
            width += cells;
            offset -= Character.charCount(codePoint);
        }
        return result.toString();
    }
}
