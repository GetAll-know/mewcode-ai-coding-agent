package com.codepilot.tui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerminalTextTest {
    @Test void measuresAsciiChineseEmojiAndAnsiByTerminalCells() {
        assertEquals(3, TerminalText.cellWidth("abc"));
        assertEquals(4, TerminalText.cellWidth("中文"));
        assertEquals(2, TerminalText.cellWidth("🙂"));
        assertEquals(4, TerminalText.cellWidth("\033[31m中文\033[0m"));
    }

    @Test void wrapsContinuousChineseTextWithoutLosingContent() {
        var lines = TerminalText.wrapAnsi("中文输出能够完整换行展示", 8);
        assertTrue(lines.size() > 1);
        assertTrue(lines.stream().allMatch(line -> TerminalText.cellWidth(line) <= 8));
        assertEquals("中文输出能够完整换行展示", String.join("", lines));
    }

    @Test void wrapsEnglishAtWordBoundariesWhenPossible() {
        var lines = TerminalText.wrapAnsi("root cause: Invalid argument: connect", 24);
        assertEquals("root cause: Invalid", lines.getFirst());
        assertEquals("argument: connect", lines.get(1));
    }

    @Test void truncatesLongPathsToTheRequestedCellWidth() {
        String value = TerminalText.truncateMiddle(
                "D:\\工作\\LLM_project\\2_codepilot-java_v2\\2_codepilot-java", 32);
        assertTrue(value.contains("..."));
        assertTrue(TerminalText.cellWidth(value) <= 32);
        assertTrue(value.startsWith("D:\\"));
        assertTrue(value.endsWith("codepilot-java"));
    }

    @Test void viewportKeepsTheNewestLinesAndSignalsHiddenHistory() {
        String rendered = "one\ntwo\nthree\nfour\nfive\nsix";
        String fitted = CodePilotModel.fitToViewport(rendered, 4);
        assertTrue(fitted.contains("PgUp"));
        assertFalse(fitted.contains("one"));
        assertTrue(fitted.endsWith("six"));
        assertEquals(4, fitted.lines().count());
    }
}
