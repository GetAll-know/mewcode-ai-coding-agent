package com.codepilot.runtime.plugin.builtin;

import com.codepilot.runtime.plugin.*;
import com.codepilot.runtime.spi.SessionFactory;
import com.codepilot.session.event.EventPublishingSessionEventLog;
import com.codepilot.session.event.JsonlSessionStore;
import com.codepilot.session.event.SessionEventLog;
import com.codepilot.session.event.SessionEventRecorder;
import com.codepilot.session.event.SessionEventRepository;
import com.codepilot.memory.v2.api.WorkingMemoryReader;
import com.codepilot.session.working.SessionWorkingMemoryProjection;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Owns profile session persistence and publishes terminal events after flush. */
public final class SessionPlugin implements CodePilotPlugin {
    private final String workDir;

    public SessionPlugin(String workDir) {
        this.workDir = workDir;
    }

    @Override
    public PluginDescriptor descriptor() {
        return new PluginDescriptor("session", "1.0.0", Set.of(), Set.of(),
                Set.of(ScopeType.GLOBAL, ScopeType.PROFILE, ScopeType.AGENT), Void.class);
    }

    @Override
    public com.codepilot.runtime.plugin.CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(Set.of(
                        new CapabilityOffer(CapabilityKey.of(SessionFactory.class), "1.0.0", true),
                        new CapabilityOffer(CapabilityKey.of(WorkingMemoryReader.class), "1.0.0", true)), Set.of()));
    }

    @Override
    public Registration mount(PluginContext context) {
        var factory = new FileSessionFactory(workDir, context);
        context.registerSingleton(SessionFactory.class, factory);
        context.registerSingleton(WorkingMemoryReader.class, factory::workingMemory);
        return Registration.once(factory::close);
    }

    private static final class FileSessionFactory implements SessionFactory {
        private final String workDir;
        private final PluginContext context;
        private final Map<String, SessionEventLog> open = new LinkedHashMap<>();

        private FileSessionFactory(String workDir, PluginContext context) {
            this.workDir = workDir;
            this.context = context;
        }

        @Override
        public synchronized SessionEventRecorder open(String sessionId, boolean recover)
                throws Exception {
            if (sessionId == null || sessionId.isBlank()) {
                throw new IllegalArgumentException("session id is required");
            }
            SessionEventLog existing = open.get(sessionId);
            if (existing != null) return new SessionEventRecorder(existing);
            SessionEventLog durable = recover
                    ? JsonlSessionStore.recover(
                            SessionEventRepository.eventPath(workDir, sessionId), sessionId)
                    : SessionEventRepository.create(workDir, sessionId);
            SessionEventLog publishing = new EventPublishingSessionEventLog(
                    durable, context.events());
            open.put(sessionId, publishing);
            return new SessionEventRecorder(publishing);
        }

        @Override
        public synchronized Optional<SessionEventRecorder> current(String sessionId) {
            return Optional.ofNullable(open.get(sessionId)).map(SessionEventRecorder::new);
        }

        private synchronized com.codepilot.memory.v2.api.WorkingMemorySnapshot workingMemory(
                String sessionId, String turnId) {
            SessionEventLog log = open.get(sessionId);
            return log == null ? com.codepilot.memory.v2.api.WorkingMemorySnapshot.empty()
                    : SessionWorkingMemoryProjection.project(log.events());
        }

        @Override
        public synchronized void close(String sessionId) throws Exception {
            SessionEventLog log = open.remove(sessionId);
            if (log != null) log.close();
        }

        @Override
        public synchronized void close() throws Exception {
            Exception failure = null;
            for (SessionEventLog log : open.values()) {
                try { log.close(); }
                catch (Exception closeFailure) {
                    if (failure == null) failure = closeFailure;
                    else failure.addSuppressed(closeFailure);
                }
            }
            open.clear();
            if (failure != null) throw failure;
        }
    }
}
