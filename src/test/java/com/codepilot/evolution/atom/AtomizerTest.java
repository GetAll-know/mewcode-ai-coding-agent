package com.codepilot.evolution.atom;

import com.codepilot.evolution.trajectory.TrajectorySource;
import com.codepilot.llm.LlmClient;
import com.codepilot.llm.StreamEvent;
import com.codepilot.session.event.EventTypes;
import com.codepilot.session.event.InMemorySessionEventLog;
import com.codepilot.session.event.SessionEventRecorder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;

import static org.junit.jupiter.api.Assertions.*;

class AtomizerTest {
    @TempDir Path tempDir;

    @Test
    void intentChangesSplitButFollowupsToolsRetriesAndCorrectionsDoNot() throws Exception {
        var trajectory = trajectory();
        List<TrajectoryAtom> atoms = new RuleBasedAtomizerProvider().atomize(trajectory);
        List<TrajectoryAtom> repeated = new RuleBasedAtomizerProvider().atomize(trajectory);
        assertEquals(2, atoms.size());
        assertEquals(atoms.stream().map(TrajectoryAtom::id).toList(),
                repeated.stream().map(TrajectoryAtom::id).toList());
        assertEquals(trajectory.events().stream().map(com.codepilot.session.event.SessionEvent::seq).toList(),
                atoms.stream().flatMap(atom -> atom.sourceEventSeqs().stream()).toList());
        assertTrue(atoms.getFirst().intent().contains("login"));
        AtomRanges.validateContinuousCoverage(atoms,
                trajectory.events().getFirst().seq(), trajectory.events().getLast().seq() + 1);
    }

    @Test
    void rangeValidationRejectsOverlapGapAndMissingEofAndStoreIsIdempotent() throws Exception {
        var one = atom("a", 1, 3);
        var overlap = atom("b", 2, 5);
        assertThrows(IllegalArgumentException.class,
                () -> AtomRanges.validateContinuousCoverage(List.of(one, overlap), 1, 5));
        assertThrows(IllegalArgumentException.class,
                () -> AtomRanges.validateContinuousCoverage(List.of(one), 1, 4));
        var store = new AtomStore(tempDir.resolve("atoms.jsonl"));
        assertTrue(store.append(one));
        assertFalse(store.append(one));
        assertEquals(1, store.list().size());
    }

    @Test
    void llmAtomizerParsesValidatedJsonAndFailsWithoutFallback() throws Exception {
        var trajectory = trajectory();
        long first = trajectory.events().getFirst().seq();
        long endExclusive = trajectory.events().getLast().seq() + 1;
        LlmClient client = (conversation, tools) -> events(
                new StreamEvent.TextDelta("{\"atoms\":[{\"start_seq\":" + first
                        + ",\"end_seq_exclusive\":" + endExclusive + ",\"intent\":\"all\","
                        + "\"summary\":\"all\",\"outcome\":\"completed\"}]}"),
                new StreamEvent.StreamEnd("end_turn", 1, 1));
        assertEquals(1, new LlmAtomizerProvider(client, null).atomize(trajectory).size());

        LlmClient invalid = (conversation, tools) -> events(
                new StreamEvent.TextDelta("not json"), new StreamEvent.StreamEnd("end", 1, 1));
        assertThrows(IllegalStateException.class,
                () -> new LlmAtomizerProvider(invalid, null).atomize(trajectory));
    }

    private static TrajectorySource.Selection trajectory() throws Exception {
        var log = new InMemorySessionEventLog("s");
        var recorder = new SessionEventRecorder(log);
        recorder.userMessage("fix login error");
        recorder.toolCall("c", "ReadFile", Map.of());
        recorder.toolResult("c", "ReadFile", "ok", false, 1);
        recorder.retry("internal correction", 0);
        recorder.userMessage("继续这个修复");
        recorder.userMessage("撤销刚才那一步");
        recorder.userMessage("write deployment docs");
        recorder.record(EventTypes.SESSION_ENDED, false, Map.of());
        return new TrajectorySource().select("s", log.events(), false);
    }

    private static TrajectoryAtom atom(String id, long start, long end) {
        return new TrajectoryAtom(id, "s", start, end, "intent", "summary", List.of(), List.of(),
                OutcomeSignals.success(), java.util.stream.LongStream.range(start, end).boxed().toList());
    }

    private static java.util.concurrent.BlockingQueue<StreamEvent> events(StreamEvent... values) {
        var queue = new LinkedBlockingQueue<StreamEvent>();
        queue.addAll(List.of(values));
        return queue;
    }
}
