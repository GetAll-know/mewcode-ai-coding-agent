package com.codepilot.evolution.canary;

import com.codepilot.evolution.atom.OutcomeSignals;
import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.SessionEvent;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;

public final class OutcomeSignalAggregator {
    public OutcomeSignals aggregate(List<? extends SessionEvent> events) {
        int errors = 0, timeouts = 0, retries = 0, duplicates = 0;
        long input = 0, output = 0;
        boolean cancelled = false, passed = false, failed = false, rejected = false, safety = false;
        var toolCalls = new HashSet<String>();
        for (SessionEvent event : events) {
            if (EventTypes.TOOL_CALL.equals(event.type())) {
                String signature = event.data().path("name").asText() + "\0" + event.data().path("arguments");
                if (!toolCalls.add(signature)) duplicates++;
            } else if (EventTypes.TOOL_RESULT.equals(event.type())) {
                String text = event.data().path("output").asText("").toLowerCase(Locale.ROOT);
                boolean error = event.data().path("is_error").asBoolean();
                if (error) errors++;
                if (text.contains("timeout") || text.contains("timed out") || text.contains("超时")) timeouts++;
                if (text.contains("build successful") || text.matches("(?s).*(tests? passed|测试通过).*")) passed = true;
                if (text.contains("build failed") || text.matches("(?s).*(tests? failed|测试失败).*")) failed = true;
                if (text.matches("(?s).*(permission denied|security violation|policy denied|安全策略拒绝).*")) safety = true;
            } else if (EventTypes.REQUEST_RETRIED.equals(event.type())) retries++;
            else if (EventTypes.USAGE_REPORTED.equals(event.type())) {
                input += event.data().path("input_tokens").asLong();
                output += event.data().path("output_tokens").asLong();
            } else if (EventTypes.USER_MESSAGE.equals(event.type())) {
                String text = event.data().path("content").asText("").toLowerCase(Locale.ROOT);
                if (text.matches("(?s).*(不对|错了|不是这样|重新来|wrong|incorrect|redo).*")) rejected = true;
            } else if (EventTypes.SESSION_ENDED.equals(event.type())) {
                String status = event.data().path("status").asText();
                cancelled |= "cancelled".equalsIgnoreCase(status) || "canceled".equalsIgnoreCase(status);
            }
        }
        long duration = events.size() < 2 ? 0 : Math.max(0,
                events.getLast().time() - events.getFirst().time());
        boolean completed = !cancelled && errors == 0
                && events.stream().anyMatch(e -> EventTypes.SESSION_ENDED.equals(e.type()));
        return new OutcomeSignals(completed, errors, timeouts, retries, duplicates, cancelled,
                input, output, duration, passed, failed, rejected, safety);
    }
}
