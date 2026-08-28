package com.codepilot.memory.v2.extraction;

@FunctionalInterface
public interface ClaimTokenCounter {
    int count(String text);

    static ClaimTokenCounter conservative() {
        return text -> Math.max(1, (text.codePointCount(0, text.length()) + 1) / 2);
    }
}
