package com.codepilot.memory.v2.retrieval;

/** Offline fallback estimator. Its 25% charge leaves 20% of the charged budget unused. */
public final class ConservativeTokenEstimator implements TokenEstimator {
    public static final String VERSION = "conservative-token-estimator-v1";

    @Override
    public int estimate(String text) {
        if (text == null || text.isEmpty()) return 0;
        long base = 0;
        int asciiRun = 0;
        for (int offset = 0; offset < text.length();) {
            int point = text.codePointAt(offset);
            offset += Character.charCount(point);
            if (point <= 0x7f) {
                asciiRun++;
            } else {
                base += (asciiRun + 2L) / 3L;
                asciiRun = 0;
                base += Character.UnicodeScript.of(point) == Character.UnicodeScript.HAN ? 1 : 2;
            }
        }
        base += (asciiRun + 2L) / 3L;
        long withMargin = (base * 5L + 3L) / 4L;
        return (int) Math.min(Integer.MAX_VALUE, Math.max(1, withMargin));
    }

    @Override
    public String version() {
        return VERSION;
    }
}
