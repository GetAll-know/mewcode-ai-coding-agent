// 来源：公众号@小林coding
// 后端八股网站：xiaolincoding.com
// Agent网站：xiaolinnote.com
// 简历模版：jianli.xiaolinnote.com

package com.codepilot.tui;

import java.util.regex.Pattern;

public final class MarkdownRenderer {

    private MarkdownRenderer() {}

    private static final String RESET = "\033[0m";
    private static final String BOLD = "\033[1m";
    private static final String DIM = "\033[2m";
    private static final String ITALIC = "\033[3m";

    private static final String UNDERLINE = "\033[4m";
    private static final String PURPLE = "\033[38;5;99m";
    private static final String CYAN = "\033[38;5;80m";
    private static final String GREEN = "\033[38;5;78m";
    private static final String YELLOW = "\033[38;5;214m";

    private static final String GRAY = "\033[38;5;242m";

    private static final Pattern BOLD_PATTERN = Pattern.compile("\\*\\*(.+?)\\*\\*");

    private static final Pattern ITALIC_PATTERN = Pattern.compile("(?<![*])\\*(.+?)\\*(?![*])");
    private static final Pattern CODE_PATTERN = Pattern.compile("`([^`]+)`");
    private static final Pattern LINK_PATTERN = Pattern.compile("\\[([^]]+)]\\(([^)]+)\\)");

    public static String render(String markdown, int width) {
        if (markdown == null || markdown.isEmpty()) return "";

        var sb = new StringBuilder();
        var lines = markdown.split("\n", -1);
        boolean inCodeBlock = false;
        String codeBlockLang = "";

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];

            if (line.startsWith("```")) {
                if (!inCodeBlock) {
                    inCodeBlock = true;
                    codeBlockLang = line.length() > 3 ? line.substring(3).trim() : "";
                    sb.append(GRAY);
                    if (!codeBlockLang.isEmpty()) {
                        sb.append("  ┌─ ").append(codeBlockLang).append(" ");
                    }
                    String border = "─".repeat(Math.max(width - 10 - codeBlockLang.length(), 10));
                    sb.append(border).append(RESET).append("\n");
                } else {
                    inCodeBlock = false;
                    sb.append(GRAY).append("  └").append("─".repeat(Math.max(width - 6, 10)));
                    sb.append(RESET).append("\n");
                }
                continue;
            }

            if (inCodeBlock) {
                appendWrapped(sb, GRAY + "  │ " + RESET + DIM + line + RESET,
                        width);
                continue;
            }

            if (line.startsWith("### ")) {
                appendWrapped(sb, BOLD + PURPLE + "  " + line.substring(4) + RESET, width);
            } else if (line.startsWith("## ")) {
                appendWrapped(sb, BOLD + PURPLE + "  " + line.substring(3) + RESET, width);
            } else if (line.startsWith("# ")) {
                appendWrapped(sb, BOLD + PURPLE + "  " + line.substring(2) + RESET, width);
            } else if (line.startsWith("- ") || line.startsWith("* ")) {
                appendWrapped(sb, "  " + GREEN + "•" + RESET + " "
                        + renderInline(line.substring(2)), width);
            } else if (line.matches("^\\d+\\. .*")) {
                int dot = line.indexOf(". ");
                appendWrapped(sb, "  " + CYAN + line.substring(0, dot + 1) + RESET + " "
                        + renderInline(line.substring(dot + 2)), width);
            } else if (line.startsWith("> ")) {
                appendWrapped(sb, GRAY + "  │ " + ITALIC + line.substring(2) + RESET, width);
            } else if (line.startsWith("---") || line.startsWith("***")) {
                sb.append(GRAY).append("  ").append("─".repeat(Math.max(width - 6, 10))).append(RESET).append("\n");
            } else if (line.isBlank()) {
                sb.append("\n");
            } else {
                appendWrapped(sb, "  " + renderInline(line), width);
            }
        }

        return sb.toString();
    }

    private static String renderInline(String text) {
        text = BOLD_PATTERN.matcher(text).replaceAll(BOLD + "$1" + RESET);
        text = ITALIC_PATTERN.matcher(text).replaceAll(ITALIC + "$1" + RESET);
        text = CODE_PATTERN.matcher(text).replaceAll(CYAN + "`$1`" + RESET);
        text = LINK_PATTERN.matcher(text).replaceAll(UNDERLINE + CYAN + "$1" + RESET);
        return text;
    }

    private static void appendWrapped(StringBuilder output, String line, int width) {
        int available = Math.max(width - 1, 20);
        for (String part : TerminalText.wrapAnsi(line, available)) {
            output.append(part).append('\n');
        }
    }
}
