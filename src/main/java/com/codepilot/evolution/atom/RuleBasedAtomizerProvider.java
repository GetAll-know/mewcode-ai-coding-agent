package com.codepilot.evolution.atom;

import com.codepilot.evolution.trajectory.TrajectorySource;
import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.SessionEvent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Deterministic atomizer: only user intent changes create boundaries; tool noise never does. */
public final class RuleBasedAtomizerProvider implements AtomizerProvider {
    @Override
    public List<TrajectoryAtom> atomize(TrajectorySource.Selection trajectory) {
        List<? extends SessionEvent> events = trajectory.events();
        long first = events.getFirst().seq();
        long endExclusive = events.getLast().seq() + 1;
        var starts = new ArrayList<Long>();
        var intents = new ArrayList<String>();
        String previousIntent = null;
        for (SessionEvent event : events) {
            if (!EventTypes.USER_MESSAGE.equals(event.type())) continue;
            String current = event.data().path("content").asText("").strip();
            if (previousIntent == null) {
                starts.add(first);
                intents.add(current);
                previousIntent = current;
            } else if (intentChanged(previousIntent, current)) {
                starts.add(event.seq());
                intents.add(current);
                previousIntent = current;
            }
        }
        if (starts.isEmpty()) {
            starts.add(first);
            intents.add("session trajectory");
        }
        var atoms = new ArrayList<TrajectoryAtom>();
        for (int i = 0; i < starts.size(); i++) {
            long start = starts.get(i);
            long end = i + 1 < starts.size() ? starts.get(i + 1) : endExclusive;
            List<Long> source = events.stream().filter(event -> event.seq() >= start && event.seq() < end)
                    .map(SessionEvent::seq).toList();
            String intent = intents.get(i);
            atoms.add(new TrajectoryAtom(id(trajectory.sessionId(), start, end),
                    trajectory.sessionId(), start, end, intent, intent, tags(intent),
                    usedSkills(events, start, end), outcome(events, start, end), source));
        }
        AtomRanges.validateContinuousCoverage(atoms, first, endExclusive);
        return List.copyOf(atoms);
    }

    static boolean intentChanged(String previous, String current) {
        String lower = current.toLowerCase(Locale.ROOT);
        if (lower.matches("^(继续|这个|再|另外补充|撤销|取消|算了|continue|also|and|undo|cancel|why|how).*$")) return false;
        Set<String> left = tokens(previous);
        Set<String> right = tokens(current);
        if (left.isEmpty() || right.isEmpty()) return false;
        var intersection = new LinkedHashSet<>(left);
        intersection.retainAll(right);
        return intersection.isEmpty();
    }

    private static Set<String> tokens(String text) {
        Set<String> tokens = new LinkedHashSet<>();
        for (String token : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (token.length() > 1) tokens.add(token);
        }
        return tokens;
    }

    private static List<String> tags(String intent) {
        return tokens(intent).stream().limit(8).toList();
    }

    private static List<SkillUsageRef> usedSkills(List<? extends SessionEvent> events, long start, long end) {
        return events.stream().filter(event -> event.seq() >= start && event.seq() < end)
                .filter(event -> EventTypes.SKILL_INVOKED.equals(event.type()))
                .map(event -> new SkillUsageRef(event.data().path("name").asText("unknown"),
                        event.data().path("version").asText(""), event.data().path("mode").asText("")))
                .distinct().toList();
    }

    private static OutcomeSignals outcome(List<? extends SessionEvent> events, long start, long end) {
        var range = events.stream().filter(event -> event.seq() >= start && event.seq() < end).toList();
        int errors = (int) range.stream().filter(event -> EventTypes.REQUEST_FAILED.equals(event.type())
                || EventTypes.TOOL_RESULT.equals(event.type()) && event.data().path("is_error").asBoolean()).count();
        int retries = (int) range.stream().filter(event -> EventTypes.REQUEST_RETRIED.equals(event.type())).count();
        boolean cancelled = range.stream().filter(event -> EventTypes.SESSION_ENDED.equals(event.type()))
                .anyMatch(event -> "cancelled".equalsIgnoreCase(event.data().path("status").asText()));
        return new OutcomeSignals(errors == 0 && !cancelled, errors, retries, cancelled);
    }

    private static String id(String session, long start, long end) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(
                    (session + ":" + start + ":" + end).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
}
