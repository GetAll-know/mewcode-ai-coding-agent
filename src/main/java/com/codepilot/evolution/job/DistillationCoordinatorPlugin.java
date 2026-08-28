package com.codepilot.evolution.job;

import com.codepilot.evolution.SkillEvolutionConfig;
import com.codepilot.runtime.plugin.*;
import com.codepilot.session.event.SessionEnded;
import com.codepilot.session.event.SessionEvent;

import java.time.Duration;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/** Bridges durable session completion into an idempotent, restartable evolution queue. */
public final class DistillationCoordinatorPlugin implements CodePilotPlugin {
    @FunctionalInterface
    public interface JobProcessor { void process(DistillationJob job) throws Exception; }

    private final SkillEvolutionConfig config;
    private final DistillationJobStore store;
    private final SessionEligibilityPolicy policy;
    private final JobProcessor processor;
    private final String pipelineVersion;
    private final String policyVersion;
    private final Path sessionDirectory;
    private final com.codepilot.evolution.governance.SessionTombstoneStore tombstones;
    private final String profileId;
    private final ConcurrentHashMap<String, List<SessionEvent>> eventCache = new ConcurrentHashMap<>();
    private final DistillationWorkerControl control;
    private final Duration shutdownTimeout;
    private volatile com.codepilot.runtime.plugin.RuntimeEventBus runtimeEvents;

    public DistillationCoordinatorPlugin(SkillEvolutionConfig config, DistillationJobStore store,
                                         SessionEligibilityPolicy policy, JobProcessor processor) {
        this(config, store, policy, processor, "pipeline-v1", "policy-v1", null, null, "default");
    }
    public DistillationCoordinatorPlugin(SkillEvolutionConfig config, DistillationJobStore store,
                                         SessionEligibilityPolicy policy, JobProcessor processor,
                                         String pipelineVersion, String policyVersion) {
        this(config, store, policy, processor, pipelineVersion, policyVersion, null, null, "default");
    }
    public DistillationCoordinatorPlugin(SkillEvolutionConfig config, DistillationJobStore store,
                                         SessionEligibilityPolicy policy, JobProcessor processor,
                                         String pipelineVersion, String policyVersion, Path sessionDirectory) {
        this(config,store,policy,processor,pipelineVersion,policyVersion,sessionDirectory,null,"default");
    }
    public DistillationCoordinatorPlugin(SkillEvolutionConfig config, DistillationJobStore store,
                                         SessionEligibilityPolicy policy, JobProcessor processor,
                                         String pipelineVersion, String policyVersion, Path sessionDirectory,
                                         com.codepilot.evolution.governance.SessionTombstoneStore tombstones) {
        this(config, store, policy, processor, pipelineVersion, policyVersion,
                sessionDirectory, tombstones, "default");
    }
    public DistillationCoordinatorPlugin(SkillEvolutionConfig config, DistillationJobStore store,
                                         SessionEligibilityPolicy policy, JobProcessor processor,
                                         String pipelineVersion, String policyVersion, Path sessionDirectory,
                                         com.codepilot.evolution.governance.SessionTombstoneStore tombstones,
                                         String profileId) {
        this(config, store, policy, processor, pipelineVersion, policyVersion, sessionDirectory,
                tombstones, profileId, Duration.ofSeconds(5));
    }
    DistillationCoordinatorPlugin(SkillEvolutionConfig config, DistillationJobStore store,
                                  SessionEligibilityPolicy policy, JobProcessor processor,
                                  String pipelineVersion, String policyVersion, Path sessionDirectory,
                                  com.codepilot.evolution.governance.SessionTombstoneStore tombstones,
                                  String profileId, Duration shutdownTimeout) {
        this.config = config == null ? SkillEvolutionConfig.defaults() : config;
        this.store = Objects.requireNonNull(store, "store");
        this.policy = policy == null ? (id, events) -> SessionEligibilityPolicy.Decision.accepted() : policy;
        this.processor = processor == null ? job -> { } : processor;
        this.pipelineVersion = requireText(pipelineVersion, "pipelineVersion");
        this.policyVersion = requireText(policyVersion, "policyVersion");
        this.sessionDirectory = sessionDirectory;
        this.tombstones = tombstones;
        this.profileId = profileId == null || profileId.isBlank() ? "default" : profileId;
        if (!this.profileId.matches("[A-Za-z0-9._-]+")) throw new IllegalArgumentException("invalid profile id");
        if (shutdownTimeout == null || shutdownTimeout.isNegative() || shutdownTimeout.isZero())
            throw new IllegalArgumentException("shutdown timeout must be positive");
        this.shutdownTimeout = shutdownTimeout;
        this.control = new DistillationWorkerControl(this.config.enabled() && !this.config.optedOut(),
                this.config.workerCount());
    }

    @Override public PluginDescriptor descriptor() {
        return new PluginDescriptor("distillation-coordinator", "1.0", java.util.Set.of(), java.util.Set.of(),
                java.util.Set.of(ScopeType.GLOBAL, ScopeType.PROFILE), SkillEvolutionConfig.class);
    }

    @Override public CapabilityManifest capabilities() {
        return CapabilityManifest.combine(CapabilityManifest.legacy(descriptor()),
                new CapabilityManifest(java.util.Set.of(new CapabilityOffer(
                        CapabilityKey.of(DistillationWorkerControl.class), "1.0.0", true)),
                        java.util.Set.of()));
    }

    public DistillationWorkerControl control() { return control; }

    @Override public Registration mount(PluginContext context) {
        runtimeEvents = context.events();
        context.registerSingleton(DistillationWorkerControl.class, control);
        if (!config.enabled() || config.optedOut()) return Registration.noop();
        AtomicBoolean stopping = new AtomicBoolean();
        Registration eventSubscription = context.subscribe(SessionEvent.class,
                event -> eventCache.compute(event.sessionId(), (id, current) -> {
                    var copy = new java.util.ArrayList<SessionEvent>(current == null ? List.of() : current);
                    copy.add(event);
                    return List.copyOf(copy);
                }));
        Registration subscription = context.subscribe(SessionEnded.class, ended -> enqueue(ended));
        int workers = config.workerCount();
        java.util.ArrayList<Thread> threads = new java.util.ArrayList<>();
        for (int i = 0; i < workers; i++) {
            int workerId = i;
            threads.add(Thread.ofVirtual().name("skill-distillation-worker-" + workerId).start(() -> run(stopping)));
        }
        recoverEndedSessions();
        return Registration.once(() -> {
            stopping.set(true);
            control.stopping();
            eventSubscription.close();
            subscription.close();
            for (Thread thread : threads) thread.interrupt();
            for (Thread thread : threads) thread.join(shutdownTimeout.toMillis());
            for (Thread thread : threads) if (thread.isAlive()) throw new IllegalStateException("distillation worker did not stop");
        });
    }

    private void recoverEndedSessions() {
        if (sessionDirectory == null || !Files.isDirectory(sessionDirectory)) return;
        try (var paths = Files.list(sessionDirectory)) {
            paths.filter(path -> path.getFileName().toString().endsWith(".events.jsonl")).forEach(path -> {
                String file = path.getFileName().toString();
                String id = file.substring(0, file.length() - ".events.jsonl".length());
                if (tombstones != null && tombstones.contains(id)) return;
                try {
                    var events = com.codepilot.session.event.JsonlSessionStore.readEvents(path, id);
                    if (!belongsToProfile(events)) return;
                    events.forEach(event -> eventCache.compute(event.sessionId(), (key, current) -> {
                        var copy = new java.util.ArrayList<SessionEvent>(current == null ? List.of() : current);
                        copy.add(event); return List.copyOf(copy);
                    }));
                    events.stream().filter(event -> com.codepilot.session.event.EventTypes.SESSION_ENDED.equals(event.type()))
                            .reduce((first, second) -> second)
                            .ifPresent(event -> enqueue(new SessionEnded(id, event.data().path("reason").asText("unknown"), event.time())));
                } catch (Exception ignored) { /* corrupt files remain visible for repair tooling */ }
            });
        } catch (Exception ignored) { }
    }
    private boolean belongsToProfile(List<SessionEvent> events) {
        return events.stream()
                .filter(event -> com.codepilot.session.event.EventTypes.SESSION_STARTED.equals(event.type()))
                .findFirst()
                .map(event -> profileId.equals(event.data().path("header").path("profileId").asText("default")))
                .orElse("default".equals(profileId));
    }

    public DistillationJob enqueue(SessionEnded ended) {
        if (!config.enabled() || config.optedOut()) return null;
        if (tombstones != null && tombstones.contains(ended.sessionId())) return null;
        String key = ended.sessionId() + ":" + pipelineVersion + ":" + policyVersion;
        try {
            DistillationJob job = store.create(ended.sessionId(), key, config.maxRetries());
            publish(ended.sessionId(), "queue", "enqueued", "");
            SessionEligibilityPolicy.Decision decision = policy.evaluate(ended.sessionId(),
                    eventCache.getOrDefault(ended.sessionId(), List.of()));
            if (!decision.eligible() && job.status() == DistillationJobStatus.PENDING) {
                store.skip(job.id(), decision.reason());
                publish(ended.sessionId(), "queue", "skipped", decision.reason());
            }
            publishQueueDepth();
            eventCache.remove(ended.sessionId());
            return store.findByIdempotencyKey(key).orElse(job);
        } catch (Exception failure) {
            throw new IllegalStateException("cannot enqueue distillation job", failure);
        }
    }

    private void run(AtomicBoolean stopping) {
        control.workerStarted();
        try {
        while (!stopping.get() && !Thread.currentThread().isInterrupted()) {
            try {
                if (control.paused()) { Thread.sleep(100); continue; }
                var claimed = store.claim(Duration.ofMinutes(2));
                if (claimed.isEmpty()) { Thread.sleep(100); continue; }
                publishJob(claimed.get(), "claimed", "");
                control.jobStarted();
                long jobStartedNanos = System.nanoTime();
                try {
                    processor.process(claimed.get());
                    store.complete(claimed.get().id());
                    publishJob(claimed.get(), "succeeded", "");
                }
                catch (Exception failure) {
                    var category = DistillationFailureClassifier.classify(failure);
                    String message = new com.codepilot.evolution.trajectory.SecretRedactor()
                            .redact(safeMessage(failure)).text();
                    String classified = category.name().toLowerCase(java.util.Locale.ROOT) + ": " + message;
                    control.failure(classified);
                    switch (category) {
                        case RETRYABLE -> {
                            store.fail(claimed.get().id(), classified, config.retryBackoff());
                            publishJob(claimed.get(), "retry_wait", "retryable");
                        }
                        case CANCELLED -> {
                            store.skip(claimed.get().id(), classified);
                            publishJob(claimed.get(), "skipped", "cancelled");
                        }
                        case PERMANENT -> {
                            store.failPermanent(claimed.get().id(), classified);
                            publishJob(claimed.get(), "dead_letter", "permanent");
                        }
                    }
                } finally {
                    publishJob(claimed.get(), "duration_ms",
                            Long.toString(Math.max(0, java.util.concurrent.TimeUnit.NANOSECONDS
                                    .toMillis(System.nanoTime() - jobStartedNanos))));
                    publishQueueDepth();
                    control.jobFinished();
                }
            } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
              catch (Exception failure) {
                  control.failure(new com.codepilot.evolution.trajectory.SecretRedactor()
                          .redact(safeMessage(failure)).text());
                  if (!stopping.get()) Thread.yield();
              }
        }
        } finally { control.workerStopped(); }
    }
    private void publish(String sessionId, String phase, String status, String detail) {
        var bus = runtimeEvents;
        if (bus != null) bus.publish(new com.codepilot.telemetry.EvolutionRuntimeEvent(
                System.currentTimeMillis(), profileId, "", sessionId, "", "",
                phase, status, detail));
    }
    private void publishJob(DistillationJob job, String status, String detail) {
        var bus = runtimeEvents;
        if (bus != null) bus.publish(new com.codepilot.telemetry.EvolutionRuntimeEvent(
                System.currentTimeMillis(), profileId, "", job.sessionId(), job.id(), "",
                "job", status, detail));
    }
    private void publishQueueDepth() {
        long depth = store.statuses().stream().filter(job -> job.status() == DistillationJobStatus.PENDING
                || job.status() == DistillationJobStatus.RUNNING
                || job.status() == DistillationJobStatus.RETRY_WAIT).count();
        publish("", "queue", "depth", Long.toString(depth));
    }
    private static String safeMessage(Throwable failure) { return failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage(); }
    private static String requireText(String value, String name) { if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required"); return value; }
}
