package com.codepilot.memory.v2.retrieval;

public final class RetrievalPolicy {
    public static final String VERSION = "retrieval-policy-v1";
    public static final int RRF_K = 60;
    public static final double BM25_K1 = 1.2;
    public static final double BM25_B = 0.75;

    public static final double RELEVANCE_WEIGHT = 0.55;
    public static final double SCOPE_WEIGHT = 0.10;
    public static final double IMPORTANCE_WEIGHT = 0.10;
    public static final double FRESHNESS_WEIGHT = 0.05;
    public static final double CONFIDENCE_WEIGHT = 0.10;
    public static final double FEEDBACK_WEIGHT = 0.10;

    private RetrievalPolicy() { }
}
