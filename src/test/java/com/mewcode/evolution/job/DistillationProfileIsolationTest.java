package com.mewcode.evolution.job;

import com.mewcode.evolution.SkillEvolutionConfig;
import com.mewcode.evolution.governance.SessionTombstoneStore;
import com.mewcode.runtime.plugin.PluginManager;
import com.mewcode.runtime.plugin.RuntimeEventBus;
import com.mewcode.runtime.plugin.ServiceRegistry;
import com.mewcode.runtime.plugin.ServiceScope;
import com.mewcode.session.event.SessionEventRecorder;
import com.mewcode.session.event.SessionEventRepository;
import com.mewcode.session.event.SessionHeader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DistillationProfileIsolationTest {
    @TempDir Path tempDir;

    @Test
    void recoveryOnlyQueuesSessionsFromTheRequestedProfile() throws Exception {
        writeEndedSession("session-a", "profile-a");
        writeEndedSession("session-b", "profile-b");
        var jobs = new DistillationJobStore(tempDir.resolve("profile-a/jobs.jsonl"));
        var tombstones = new SessionTombstoneStore(tempDir.resolve("profile-a/tombstones.jsonl"));
        var config = new SkillEvolutionConfig(true, false, false, false, 1, 1, 1, .2);
        var coordinator = new DistillationCoordinatorPlugin(config, jobs, null, job -> { },
                "pipeline-v1", "policy-v1", SessionEventRepository.sessionsDir(tempDir.toString()),
                tombstones, "profile-a");
        var manager = new PluginManager(new ServiceRegistry(), new RuntimeEventBus(),
                ServiceScope.global("profile-a"));
        try {
            manager.mountAll(List.of(coordinator));
            assertEquals(1, jobs.statuses().size());
            assertEquals("session-a", jobs.statuses().getFirst().sessionId());
        } finally {
            manager.close();
        }
    }

    private void writeEndedSession(String sessionId, String profileId) throws Exception {
        try (var log = SessionEventRepository.create(tempDir.toString(), sessionId)) {
            var recorder = new SessionEventRecorder(log);
            recorder.sessionStarted(new SessionHeader(1, tempDir.toString(),
                    System.currentTimeMillis(), "", null, false, profileId));
            recorder.sessionEnded("completed");
            recorder.flush();
        }
    }
}
