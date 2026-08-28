package com.codepilot.evolution.synthesis;

import java.util.List;

public record FactualStep(String text, List<Long> sourceEventSeqs) {
    public FactualStep {
        text = text == null ? "" : text;
        sourceEventSeqs = sourceEventSeqs == null ? List.of() : List.copyOf(sourceEventSeqs);
        if (!text.isBlank() && sourceEventSeqs.isEmpty())
            throw new IllegalArgumentException("factual step requires source event seqs");
    }
}
