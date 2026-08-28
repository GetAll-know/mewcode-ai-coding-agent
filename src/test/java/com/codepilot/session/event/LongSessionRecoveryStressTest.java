package com.codepilot.session.event;

import com.codepilot.session.event.projection.ModelHistoryProjection;
import com.codepilot.session.event.projection.RecoveryProjection;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LongSessionRecoveryStressTest {
    @Test
    void thousandsOfEventsRecoverFromLatestCompactionSurfaceWithoutReplayingPrefix() throws Exception {
        var log = new InMemorySessionEventLog("long-session");
        var recorder = new SessionEventRecorder(log);
        for (int i = 0; i < 3_000; i++) {
            recorder.userMessage("old-u-" + i, "stress");
            recorder.assistantMessage("old-a-" + i, List.of());
        }
        recorder.record(EventTypes.COMPACTION_STARTED, false, Map.of("source", "pressure"));
        recorder.record(EventTypes.COMPACTION_SUMMARY, false,
                Map.of("summary", "prefix summary", "keep", List.of()));
        recorder.record(EventTypes.COMPACTION_ENDED, false,
                Map.of("status", "completed", "replaced_start_seq", 0, "replaced_end_seq_exclusive", 6000));
        for (int i = 0; i < 100; i++) {
            recorder.userMessage("tail-u-" + i, "stress");
            recorder.assistantMessage("tail-a-" + i, List.of());
        }
        var rebuilt = ModelHistoryProjection.project(log.events());
        assertFalse(log.events().getFirst().data().path("message_id").asText().isBlank());
        assertEquals("stress", log.events().getFirst().data().path("source").asText());
        assertEquals(201, rebuilt.getMessages().size());
        assertEquals("prefix summary", rebuilt.getMessages().getFirst().getContent());
        assertEquals("tail-a-99", rebuilt.getMessages().getLast().getContent());
        assertEquals("prefix summary", RecoveryProjection.project(log.events()).compactionSummary());
    }
}
