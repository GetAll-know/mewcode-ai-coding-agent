package com.codepilot.session.event.projection;

import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.SessionEvent;

import java.util.List;

public final class TelemetryProjection {
    public record Telemetry(long inputTokens, long outputTokens, int toolSucceeded,
                            int toolFailed, long toolLatencyMillis, int retries) { }

    private TelemetryProjection() { }

    public static Telemetry project(List<? extends SessionEvent> events) {
        long input = 0, output = 0, latency = 0;
        int succeeded = 0, failed = 0, retries = 0;
        for (SessionEvent event : events) {
            switch (event.type()) {
                case EventTypes.USAGE_REPORTED -> {
                    input = Math.max(input, event.data().path("input_tokens").asLong(0));
                    output = Math.max(output, event.data().path("output_tokens").asLong(0));
                }
                case EventTypes.TOOL_RESULT -> {
                    if (event.data().path("is_error").asBoolean(false)) failed++;
                    else succeeded++;
                    latency += event.data().path("elapsed_ms").asLong(0);
                }
                case EventTypes.REQUEST_RETRIED -> retries++;
                default -> { }
            }
        }
        return new Telemetry(input, output, succeeded, failed, latency, retries);
    }
}
