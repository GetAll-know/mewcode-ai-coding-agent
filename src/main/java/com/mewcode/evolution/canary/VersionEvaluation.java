package com.mewcode.evolution.canary;

import com.mewcode.evolution.atom.OutcomeSignals;

public record VersionEvaluation(String sessionId, String skillName, String versionId,
                                CanaryRoute.Lane lane, OutcomeSignals signals,
                                double objectiveScore, Double judgeScore, double totalScore,
                                EvaluationWeights weights, String redactionRuleVersion, int redactionHits) { }
