package com.codepilot.evolution.trajectory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.codepilot.session.event.SessionEventEnvelope;

import java.util.ArrayList;

public final class TrajectorySanitizer {
    public record Result(TrajectorySource.Selection trajectory, String ruleVersion, int hitCount) { }

    public Result sanitize(TrajectorySource.Selection selection, SecretRedactor redactor) {
        int hits = 0;
        var events = new ArrayList<SessionEventEnvelope>();
        for (var event : selection.events()) {
            Counter counter = new Counter();
            JsonNode data = sanitizeNode(event.data().deepCopy(), redactor, counter);
            hits += counter.value;
            events.add(new SessionEventEnvelope(event.formatVersion(), event.sessionId(), event.seq(),
                    event.time(), event.type(), event.ignorable(), data));
        }
        return new Result(new TrajectorySource.Selection(selection.sessionId(), events, selection.lossy()),
                SecretRedactor.RULE_VERSION, hits);
    }

    private static JsonNode sanitizeNode(JsonNode node, SecretRedactor redactor, Counter hits) {
        if (node.isObject()) {
            ObjectNode object = (ObjectNode) node;
            var names = new ArrayList<String>();
            object.fieldNames().forEachRemaining(names::add);
            for (String name : names) object.set(name, sanitizeNode(object.get(name), redactor, hits));
        } else if (node.isArray()) {
            ArrayNode array = (ArrayNode) node;
            for (int i = 0; i < array.size(); i++) array.set(i, sanitizeNode(array.get(i), redactor, hits));
        } else if (node.isTextual()) {
            RedactionResult result = redactor.redact(node.asText());
            hits.value += result.hitCount();
            return com.fasterxml.jackson.databind.node.TextNode.valueOf(result.text());
        }
        return node;
    }

    private static final class Counter { int value; }
}
