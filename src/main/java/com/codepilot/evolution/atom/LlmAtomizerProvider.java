package com.codepilot.evolution.atom;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.codepilot.conversation.ConversationManager;
import com.codepilot.evolution.trajectory.SecretRedactor;
import com.codepilot.evolution.trajectory.TrajectorySource;
import com.codepilot.llm.LlmClient;
import com.codepilot.llm.StreamEvent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** LLM-backed atomizer with strict JSON/range validation and no silent fallback. */
public final class LlmAtomizerProvider implements AtomizerProvider {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final LlmClient client;
    private final SecretRedactor redactor;

    public LlmAtomizerProvider(LlmClient client, SecretRedactor redactor) {
        this.client = client;
        this.redactor = redactor == null ? new SecretRedactor() : redactor;
    }

    @Override
    public List<TrajectoryAtom> atomize(TrajectorySource.Selection trajectory) throws Exception {
        var serialized = new StringBuilder();
        for (var event : trajectory.events()) {
            var redacted = redactor.redact(event.data().toString());
            serialized.append(event.seq()).append(' ').append(event.type()).append(' ')
                    .append(redacted.text()).append('\n');
        }
        var conversation = new ConversationManager();
        conversation.addUserMessage("Split this trajectory into contiguous, non-overlapping intent atoms. "
                + "Follow-ups on the same intent stay together. Tool changes, retries and internal corrections "
                + "never create a boundary. Cover every seq through EOF. Return JSON only: "
                + "{\"atoms\":[{\"start_seq\":1,\"end_seq_exclusive\":2,\"intent\":\"...\"," 
                + "\"summary\":\"...\",\"outcome\":\"completed|failed\"}]}\n\n"
                + serialized);
        var events = client.stream(conversation, null);
        var output = new StringBuilder();
        while (true) {
            StreamEvent event = events.take();
            if (event instanceof StreamEvent.TextDelta delta) output.append(delta.text());
            else if (event instanceof StreamEvent.Error error)
                throw new IllegalStateException("atomizer LLM failed: " + error.message());
            else if (event instanceof StreamEvent.StreamEnd) break;
        }
        JsonNode root = MAPPER.readTree(extractJson(output.toString()));
        if (!root.path("atoms").isArray()) throw new IllegalStateException("atomizer response has no atoms array");
        var atoms = new ArrayList<TrajectoryAtom>();
        for (JsonNode node : root.path("atoms")) {
            long start = requiredLong(node, "start_seq");
            long end = requiredLong(node, "end_seq_exclusive");
            List<Long> source = trajectory.events().stream()
                    .filter(event -> event.seq() >= start && event.seq() < end)
                    .map(com.codepilot.session.event.SessionEvent::seq).toList();
            atoms.add(new TrajectoryAtom(id(trajectory.sessionId(), start, end), trajectory.sessionId(),
                    start, end, node.path("intent").asText(""), node.path("summary").asText(""),
                    List.of(), List.of(), parseOutcome(node.path("outcome").asText("")), source));
        }
        AtomRanges.validateContinuousCoverage(atoms, trajectory.events().getFirst().seq(),
                trajectory.events().getLast().seq() + 1);
        return List.copyOf(atoms);
    }

    private static long requiredLong(JsonNode node, String field) {
        if (!node.path(field).canConvertToLong()) throw new IllegalStateException("missing atom field: " + field);
        return node.path(field).asLong();
    }

    private static OutcomeSignals parseOutcome(String outcome) {
        boolean completed = "completed".equalsIgnoreCase(outcome);
        return new OutcomeSignals(completed, completed ? 0 : 1, 0, false);
    }

    private static String extractJson(String text) {
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end < start) throw new IllegalStateException("atomizer returned invalid JSON");
        return text.substring(start, end + 1);
    }

    private static String id(String session, long start, long end) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest((session + ":" + start + ":" + end).getBytes(StandardCharsets.UTF_8)));
    }
}
