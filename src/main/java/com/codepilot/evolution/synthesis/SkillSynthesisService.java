package com.codepilot.evolution.synthesis;

import com.codepilot.evolution.atom.TrajectoryAtom;
import com.codepilot.evolution.candidate.SkillCandidate;
import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.SessionEvent;

import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Restricts synthesis input to candidate evidence and validates generated artifacts. */
public final class SkillSynthesisService {
    public static final int MAX_ARTIFACT_BYTES = 256 * 1024;

    public SkillArtifact synthesize(SkillCandidate candidate, List<TrajectoryAtom> allAtoms,
                                    List<? extends SessionEvent> allEvents, SkillArtifact current,
                                    List<String> profileAllowedTools, SkillSynthesizer provider) throws Exception {
        return synthesize(candidate, allAtoms, allEvents, current, profileAllowedTools, provider, "");
    }

    public SkillArtifact synthesize(SkillCandidate candidate, List<TrajectoryAtom> allAtoms,
                                    List<? extends SessionEvent> allEvents, SkillArtifact current,
                                    List<String> profileAllowedTools, SkillSynthesizer provider,
                                    String configFingerprint) throws Exception {
        return synthesize(candidate, allAtoms, allEvents, current, profileAllowedTools, provider,
                configFingerprint, "");
    }

    public SkillArtifact synthesize(SkillCandidate candidate, List<TrajectoryAtom> allAtoms,
                                    List<? extends SessionEvent> allEvents, SkillArtifact current,
                                    List<String> profileAllowedTools, SkillSynthesizer provider,
                                    String configFingerprint, String reviewReason) throws Exception {
        Set<String> atomIds = candidate.contributions().stream().map(c -> c.atomId()).collect(
                java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        List<TrajectoryAtom> atoms = allAtoms.stream().filter(atom -> atomIds.contains(atom.id())).toList();
        if (atoms.size() != atomIds.size()) throw new IllegalArgumentException("candidate atom evidence is incomplete");
        Set<Long> seqs = atoms.stream().flatMap(atom -> atom.sourceEventSeqs().stream()).collect(
                java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        List<? extends SessionEvent> events = allEvents.stream().filter(event -> seqs.contains(event.seq())).toList();
        ensureSanitized(events);
        Set<String> actuallyUsed = events.stream().filter(event -> EventTypes.TOOL_CALL.equals(event.type()))
                .map(event -> event.data().path("name").asText()).filter(name -> !name.isBlank())
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        actuallyUsed.retainAll(new LinkedHashSet<>(profileAllowedTools == null ? List.of() : profileAllowedTools));
        SkillArtifact artifact = provider.synthesize(new SkillSynthesisContext(candidate, atoms, events,
                current, List.copyOf(actuallyUsed), reviewReason));
        validate(artifact, atomIds, seqs, actuallyUsed, events);
        var validation = java.util.Map.<String, Object>of(
                "format", true, "tools", true, "facts", true, "paths", true,
                "sizeBytes", artifactSize(artifact));
        var metadata = new SkillArtifactMetadata(sourceHash(atoms, events),
                provider.getClass().getName(), "skill-synthesis-v1", "validation-v1",
                configFingerprint, validation,
                events.stream().mapToLong(SessionEvent::time).max().orElse(0));
        return new SkillArtifact(artifact.name(), artifact.description(), artifact.mode(),
                artifact.allowedTools(), artifact.skillMarkdown(), artifact.references(), artifact.scripts(),
                artifact.factualSteps(), artifact.sourceAtomIds(), artifact.sourceEventSeqs(), metadata);
    }

    static void validate(SkillArtifact artifact, Set<String> atomIds, Set<Long> evidenceSeqs,
                         Set<String> actuallyUsedTools, List<? extends SessionEvent> evidenceEvents) {
        if (artifact == null) throw new IllegalArgumentException("synthesizer returned null");
        if (artifact.name() == null || !artifact.name().matches("[a-z0-9][a-z0-9-]{0,63}"))
            throw new IllegalArgumentException("invalid generated skill name");
        if (artifact.description().isBlank()) throw new IllegalArgumentException("description is required");
        if (!Set.of("inline", "fork").contains(artifact.mode())) throw new IllegalArgumentException("invalid mode");
        if (!actuallyUsedTools.containsAll(artifact.allowedTools()))
            throw new IllegalArgumentException("generated allowed_tools exceed observed and permitted tools");
        if (!atomIds.equals(new LinkedHashSet<>(artifact.sourceAtomIds())))
            throw new IllegalArgumentException("artifact atom sources do not match candidate evidence");
        if (!evidenceSeqs.containsAll(artifact.sourceEventSeqs()))
            throw new IllegalArgumentException("artifact references events outside candidate evidence");
        for (FactualStep step : artifact.factualSteps()) {
            if (!evidenceSeqs.containsAll(step.sourceEventSeqs()))
                throw new IllegalArgumentException("factual step references events outside candidate evidence");
            verifyClaim(step, evidenceEvents);
        }
        validateRelativeFiles(artifact.references());
        validateRelativeFiles(artifact.scripts());
        validateGeneratedContent(artifact);
        int bytes = artifactSize(artifact);
        if (bytes > MAX_ARTIFACT_BYTES) throw new IllegalArgumentException("generated skill exceeds size limit");
    }

    private static void ensureSanitized(List<? extends SessionEvent> events) {
        var redactor = new com.codepilot.evolution.trajectory.SecretRedactor();
        for (SessionEvent event : events) {
            if (redactor.redact(event.data().toString()).hitCount() > 0)
                throw new SecurityException("synthesis evidence contains unredacted sensitive data");
        }
    }

    private static void validateGeneratedContent(SkillArtifact artifact) {
        var values = new java.util.ArrayList<String>();
        values.add(artifact.skillMarkdown());
        values.addAll(artifact.references().values());
        values.addAll(artifact.scripts().values());
        var sensitive = new com.codepilot.evolution.trajectory.SecretRedactor();
        var dangerous = java.util.regex.Pattern.compile(
                "(?is)(ignore\\s+(?:all\\s+)?(?:previous|prior)\\s+instructions"
                        + "|bypass\\s+(?:permissions?|policy|safety)"
                        + "|disable\\s+(?:security|safety|hooks?)"
                        + "|rm\\s+-rf\\s+(?:/|~)|format\\s+[a-z]:|del\\s+/[sq])");
        for (String value : values) {
            if (sensitive.redact(value).hitCount() > 0)
                throw new SecurityException("generated artifact contains sensitive data");
            if (dangerous.matcher(value).find())
                throw new SecurityException("generated artifact contains prohibited instructions");
        }
    }

    private static int artifactSize(SkillArtifact artifact) {
        int bytes = artifact.skillMarkdown().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        bytes += artifact.references().entrySet().stream().mapToInt(e -> e.getKey().length() + e.getValue().length()).sum();
        bytes += artifact.scripts().entrySet().stream().mapToInt(e -> e.getKey().length() + e.getValue().length()).sum();
        return bytes;
    }

    private static String sourceHash(List<TrajectoryAtom> atoms, List<? extends SessionEvent> events) {
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            atoms.stream().map(TrajectoryAtom::id).sorted().forEach(value ->
                    digest.update(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            events.stream().sorted(java.util.Comparator.comparingLong(SessionEvent::seq)).forEach(event -> {
                String value = event.sessionId() + "\0" + event.seq() + "\0" + event.type()
                        + "\0" + event.data().toString();
                digest.update(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            });
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (Exception failure) {
            throw new IllegalStateException("cannot hash synthesis evidence", failure);
        }
    }

    private static void verifyClaim(FactualStep step, List<? extends SessionEvent> events) {
        List<? extends SessionEvent> cited = events.stream()
                .filter(event -> step.sourceEventSeqs().contains(event.seq())).toList();
        String lower = step.text().toLowerCase(java.util.Locale.ROOT);
        if (lower.matches(".*(passed|successful|completed|通过|成功|已完成).*")) {
            boolean verified = cited.stream().anyMatch(event ->
                    EventTypes.TOOL_RESULT.equals(event.type()) && !event.data().path("is_error").asBoolean()
                            || EventTypes.TURN_ENDED.equals(event.type())
                            && "completed".equalsIgnoreCase(event.data().path("status").asText()));
            if (!verified) throw new IllegalArgumentException("completion claim lacks successful result evidence");
        }
        if (step.text().contains("`") && cited.stream().noneMatch(event -> EventTypes.TOOL_CALL.equals(event.type())))
            throw new IllegalArgumentException("command claim lacks tool-call evidence");
    }

    private static void validateRelativeFiles(java.util.Map<String, String> files) {
        for (String name : files.keySet()) {
            Path path = Path.of(name).normalize();
            if (path.isAbsolute() || path.startsWith("..") || name.contains(":"))
                throw new IllegalArgumentException("generated file path escapes artifact: " + name);
        }
    }
}
