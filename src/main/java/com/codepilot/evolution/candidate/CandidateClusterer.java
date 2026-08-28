package com.codepilot.evolution.candidate;

import com.codepilot.evolution.SkillEvolutionConfig;
import com.codepilot.evolution.atom.TrajectoryAtom;
import com.codepilot.skill.provider.SkillDescriptor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class CandidateClusterer {
    public record Result(SkillCandidate candidate, CandidateRoutingDecision decision, boolean changed) { }

    public Result route(TrajectoryAtom atom, SkillContribution contribution,
                        List<SkillDescriptor> activeSkills, CandidateStore store,
                        SkillEvolutionConfig config) throws Exception {
        return store.transaction(() -> routeLocked(atom, contribution, activeSkills, store, config));
    }

    private Result routeLocked(TrajectoryAtom atom, SkillContribution contribution,
                               List<SkillDescriptor> activeSkills, CandidateStore store,
                               SkillEvolutionConfig config) throws Exception {
        if (!atom.id().equals(contribution.atomId()))
            throw new IllegalArgumentException("contribution atom mismatch");
        if (store.containsAtom(atom.id())) {
            return new Result(null, new CandidateRoutingDecision(atom.id(), List.of(), "",
                    contribution.score(), "atom already processed"), false);
        }
        List<SkillDescriptor> catalog = budgetedCatalog(activeSkills, 100);
        SkillDescriptor reusable = catalog.stream().filter(skill -> similar(atom.intent(), skill.name() + " " + skill.description()))
                .findFirst().orElse(null);
        if (reusable != null) {
            var decision = new CandidateRoutingDecision(atom.id(),
                    catalog.stream().map(SkillDescriptor::name).toList(), "active:" + reusable.name(),
                    contribution.score(), "reuse active skill before creating a baby");
            store.recordDecision(decision);
            return new Result(null, decision, false);
        }

        List<SkillCandidate> considered = store.list().stream()
                .filter(candidate -> candidate.status() == CandidateStatus.BABY
                        || candidate.status() == CandidateStatus.READY_FOR_REVIEW)
                .sorted(Comparator.comparing(SkillCandidate::id)).toList();
        SkillCandidate selected = considered.stream()
                .filter(candidate -> similar(atom.intent(), candidate.name() + " " + candidate.description()))
                .findFirst().orElse(null);
        if (selected == null && contribution.score() < config.newSkillScoreThreshold()) {
            var decision = new CandidateRoutingDecision(atom.id(),
                    considered.stream().map(SkillCandidate::id).toList(), "",
                    contribution.score(), "new skill score below threshold");
            store.recordDecision(decision);
            return new Result(null, decision, false);
        }

        var contributions = new ArrayList<SkillContribution>();
        if (selected != null) contributions.addAll(selected.contributions());
        contributions.add(contribution);
        int total = contributions.stream().mapToInt(SkillContribution::score).sum();
        String name = selected == null ? slug(atom.intent()) : selected.name();
        String id = selected == null ? digest(name) : selected.id();
        CandidateStatus status = total >= config.candidatePromotionThreshold()
                ? CandidateStatus.READY_FOR_REVIEW : CandidateStatus.BABY;
        SkillCandidate updated = new SkillCandidate(id, name,
                selected == null ? atom.summary() : selected.description(), status, total, contributions);
        store.save(updated);
        var decision = new CandidateRoutingDecision(atom.id(),
                considered.stream().map(SkillCandidate::id).toList(), id, contribution.score(),
                selected == null ? "created new baby candidate" : "merged with semantically similar baby");
        store.recordDecision(decision);
        return new Result(updated, decision, true);
    }

    private static List<SkillDescriptor> budgetedCatalog(List<SkillDescriptor> skills, int max) {
        if (skills == null) return List.of();
        return skills.stream().sorted(Comparator.comparing(SkillDescriptor::name)).limit(max).toList();
    }

    static boolean similar(String left, String right) {
        Set<String> a = tokens(left);
        Set<String> b = tokens(right);
        var intersection = new LinkedHashSet<>(a);
        intersection.retainAll(b);
        return !intersection.isEmpty();
    }

    private static Set<String> tokens(String text) {
        String normalized = (text == null ? "" : text.toLowerCase(Locale.ROOT))
                .replace("修复", " fix ").replace("解决", " fix ").replace("排查", " debug ")
                .replace("错误", " error ").replace("异常", " error ");
        Set<String> tokens = new LinkedHashSet<>();
        for (String token : normalized.split("[^\\p{L}\\p{N}]+")) if (token.length() > 1) tokens.add(token);
        return tokens;
    }

    private static String slug(String intent) {
        String slug = (intent == null ? "skill" : intent.toLowerCase(Locale.ROOT))
                .replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
        if (slug.isEmpty()) slug = "learned-skill";
        return slug.length() > 48 ? slug.substring(0, 48).replaceAll("-$", "") : slug;
    }

    private static String digest(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }
}
