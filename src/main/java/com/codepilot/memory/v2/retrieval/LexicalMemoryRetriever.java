package com.codepilot.memory.v2.retrieval;

import com.codepilot.memory.v2.api.EvidenceStatus;
import com.codepilot.memory.v2.api.MemoryQuery;
import com.codepilot.memory.v2.api.MemoryRecord;
import com.codepilot.memory.v2.api.MemoryRelation;
import com.codepilot.memory.v2.api.MemoryRetriever;
import com.codepilot.memory.v2.api.MemoryScope;
import com.codepilot.memory.v2.api.MemoryStatus;
import com.codepilot.memory.v2.api.MemoryStore;
import com.codepilot.memory.v2.api.MemoryType;
import com.codepilot.memory.v2.api.RecallSet;
import com.codepilot.memory.v2.api.RecalledMemory;
import com.codepilot.memory.v2.api.RelationType;
import com.codepilot.memory.v2.api.RetrievalBudget;
import com.codepilot.memory.v2.api.Sensitivity;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Deterministic offline retrieval baseline defined by RetrievalPolicy v1. */
public final class LexicalMemoryRetriever implements MemoryRetriever {
    private static final Pattern EXACT_ARTIFACT = Pattern.compile(
            "(?:[A-Za-z]:[\\\\/][^\\s]+|(?:[\\w.-]+[\\\\/])+[\\w.-]+|[A-Z][A-Z0-9_]*[-_]\\d+|v?\\d+(?:\\.\\d+){1,3}|[A-Za-z_$][\\w$]*(?:[._:/-][A-Za-z0-9_$.-]+)+|[a-z]+[A-Z][A-Za-z0-9_$]*)");
    private static final int ITEM_RENDERING_OVERHEAD = 180;
    private static final int MAX_MODEL_RERANK_CANDIDATES = 32;
    private static final double MODEL_RERANK_WEIGHT = 0.20;

    private final MemoryStore store;
    private final Clock clock;
    private final DeterministicTokenizer tokenizer;
    private final TokenEstimator tokenEstimator;
    private final VectorRecallProvider vectorProvider;
    private final PersistentLexicalIndex persistentIndex;
    private final ModelRerankProvider modelReranker;
    private final Duration modelRerankDeadline;
    private final boolean sensitiveRecallEnabled;

    public LexicalMemoryRetriever(MemoryStore store) {
        this(store, Clock.systemUTC(), new DeterministicTokenizer(), new ConservativeTokenEstimator(), null);
    }

    public LexicalMemoryRetriever(MemoryStore store, boolean sensitiveRecallEnabled) {
        this(store, Clock.systemUTC(), new DeterministicTokenizer(), new ConservativeTokenEstimator(),
                null, null, null, null, sensitiveRecallEnabled);
    }

    public LexicalMemoryRetriever(MemoryStore store, Clock clock,
                                  DeterministicTokenizer tokenizer, TokenEstimator tokenEstimator) {
        this(store, clock, tokenizer, tokenEstimator, null);
    }

    public LexicalMemoryRetriever(MemoryStore store, Clock clock, DeterministicTokenizer tokenizer,
                                  TokenEstimator tokenEstimator, VectorRecallProvider vectorProvider) {
        this(store, clock, tokenizer, tokenEstimator, vectorProvider, null);
    }

    public LexicalMemoryRetriever(MemoryStore store, Clock clock, DeterministicTokenizer tokenizer,
                                  TokenEstimator tokenEstimator, VectorRecallProvider vectorProvider,
                                  PersistentLexicalIndex persistentIndex) {
        this(store, clock, tokenizer, tokenEstimator, vectorProvider, persistentIndex, null, null);
    }

    public LexicalMemoryRetriever(MemoryStore store, Clock clock, DeterministicTokenizer tokenizer,
                                  TokenEstimator tokenEstimator, VectorRecallProvider vectorProvider,
                                  PersistentLexicalIndex persistentIndex,
                                  ModelRerankProvider modelReranker, Duration modelRerankDeadline) {
        this(store, clock, tokenizer, tokenEstimator, vectorProvider, persistentIndex,
                modelReranker, modelRerankDeadline, false);
    }

    public LexicalMemoryRetriever(MemoryStore store, Clock clock, DeterministicTokenizer tokenizer,
                                  TokenEstimator tokenEstimator, VectorRecallProvider vectorProvider,
                                  PersistentLexicalIndex persistentIndex,
                                  ModelRerankProvider modelReranker, Duration modelRerankDeadline,
                                  boolean sensitiveRecallEnabled) {
        this.store = java.util.Objects.requireNonNull(store, "store");
        this.clock = java.util.Objects.requireNonNull(clock, "clock");
        this.tokenizer = java.util.Objects.requireNonNull(tokenizer, "tokenizer");
        this.tokenEstimator = java.util.Objects.requireNonNull(tokenEstimator, "tokenEstimator");
        this.vectorProvider = vectorProvider;
        this.persistentIndex = persistentIndex;
        this.modelReranker = modelReranker;
        if (modelReranker != null && (modelRerankDeadline == null || modelRerankDeadline.isZero()
                || modelRerankDeadline.isNegative())) {
            throw new IllegalArgumentException("modelRerankDeadline must be positive when model reranking is enabled");
        }
        this.modelRerankDeadline = modelRerankDeadline;
        this.sensitiveRecallEnabled = sensitiveRecallEnabled;
    }

    @Override
    public RecallSet retrieve(MemoryQuery query, RetrievalBudget budget) {
        java.util.Objects.requireNonNull(query, "query");
        java.util.Objects.requireNonNull(budget, "budget");
        long started = System.nanoTime();
        ExecutorService executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual()
                .name("memory-recall-", 0).factory());
        Future<RecallSet> future = executor.submit(() -> retrieveWithinDeadline(query, budget, started));
        try {
            return future.get(budget.deadline().toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException failure) {
            return degraded("deadline-exceeded");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return degraded("recall-interrupted");
        } catch (ExecutionException failure) {
            return degraded("recall-failed");
        } finally {
            executor.shutdownNow();
        }
    }

    private RecallSet retrieveWithinDeadline(MemoryQuery query, RetrievalBudget budget, long started) {
        Instant now = clock.instant();
        List<MemoryRecord> all;
        try {
            all = store.allCurrent();
        } catch (Exception failure) {
            return degraded("store-unavailable");
        }
        if (expired(started, budget.deadline())) return degraded("deadline-exceeded");

        Map<UUID, MemoryRecord> byId = all.stream().collect(Collectors.toMap(
                MemoryRecord::id, Function.identity(), (left, right) -> newer(left, right)));
        Set<String> visibleNormalized = query.visibleNormalizedKeys().stream()
                .map(tokenizer::normalize).collect(Collectors.toUnmodifiableSet());
        List<MemoryRecord> eligible = all.stream()
                .filter(record -> eligible(record, query, visibleNormalized, now, byId))
                .sorted(STABLE_RECORD_ORDER)
                .toList();
        if (eligible.isEmpty()) return RecallSet.empty(policyVersion());

        List<MemoryRecord> fixedCandidates = eligible.stream().filter(this::fixed).toList();
        List<MemoryRecord> searchable = eligible.stream().filter(record -> !fixed(record)).toList();
        List<String> queryTokens = queryTokens(query);
        String indexDegradedReason = "";
        if (persistentIndex != null && vectorProvider == null) {
            try {
                PersistentLexicalIndex.Snapshot snapshot = persistentIndex.snapshot();
                boolean usable = !snapshot.rebuildRequired() && persistentIndex.matchesProjection(all);
                if (!usable) {
                    long rebuildRemaining = budget.deadline().toNanos() - (System.nanoTime() - started);
                    if (rebuildRemaining > 0) {
                        try {
                            persistentIndex.rebuild(all, Duration.ofNanos(rebuildRemaining));
                            usable = true;
                        } catch (PersistentLexicalIndex.IndexDeadlineExceededException failure) {
                            indexDegradedReason = snapshot.rebuildRequired()
                                    ? snapshot.degradedReason() : "index-stale";
                        }
                    } else {
                        indexDegradedReason = "deadline-exceeded";
                    }
                }
                if (usable) {
                    long remaining = budget.deadline().toNanos() - (System.nanoTime() - started);
                    if (remaining <= 0) return degraded("deadline-exceeded");
                    Set<String> scopeKeys = Set.of("profile:" + query.profileId() + ":user",
                            "profile:" + query.profileId() + ":project:" + query.projectId());
                    Set<UUID> allowed = searchable.stream().map(MemoryRecord::id).collect(Collectors.toSet());
                    var filter = new PersistentLexicalIndex.IndexFilter(scopeKeys, Set.of(), Set.of(),
                            Set.of(MemoryStatus.ACTIVE), allowed, now);
                    var indexed = persistentIndex.search(queryTokens, filter, Duration.ofNanos(remaining));
                    if (!indexed.degradedReason().isBlank()) {
                        indexDegradedReason = indexed.degradedReason();
                    } else {
                        Set<UUID> hits = indexed.hits().stream().map(PersistentLexicalIndex.SearchHit::id)
                                .collect(Collectors.toSet());
                        searchable = searchable.stream().filter(record -> hits.contains(record.id())).toList();
                    }
                }
            } catch (PersistentLexicalIndex.IndexDeadlineExceededException failure) {
                return degraded("deadline-exceeded");
            } catch (Exception failure) {
                indexDegradedReason = "index-unavailable";
            }
        }
        ScoringResult scoring = score(searchable, queryTokens, query.userQuery(), now,
                query.projectId(), query, started, budget.deadline());
        Map<UUID, Score> scores = scoring.scores();

        List<ScoredRecord> fixed = fixedCandidates.stream()
                .map(record -> new ScoredRecord(record, fixedScore(record, query.projectId()), "fixed"))
                .sorted(Comparator.comparingInt((ScoredRecord value) -> memoryAuthorityOrder(value.record()))
                        .thenComparing(SCORED_ORDER))
                .toList();
        List<ScoredRecord> recalled = searchable.stream()
                .filter(record -> scores.containsKey(record.id()))
                .map(record -> new ScoredRecord(record, scores.get(record.id()).businessScore(),
                        scores.get(record.id()).route()))
                .filter(value -> value.score() > 0)
                .sorted(SCORED_ORDER)
                .toList();
        RerankResult reranked = rerank(query, recalled, started, budget.deadline());
        recalled = reranked.records();

        Selection fixedSelection = select(fixed, budget.fixedTokens(), budget.perItemTokens(), budget.maxItems());
        int remainingItems = budget.maxItems() - fixedSelection.items().size();
        int recalledLimit = Math.min(budget.recalledTokens(), budget.totalTokens() - fixedSelection.tokens());
        Selection recalledSelection = select(recalled, recalledLimit, budget.perItemTokens(), remainingItems);
        if (expired(started, budget.deadline())) return degraded("deadline-exceeded");

        String degradedReason = joinReasons(scoring.degradedReason(), indexDegradedReason,
                reranked.degradedReason());
        List<RecalledMemory> authorityOrderedFixed = fixedSelection.items().stream()
                .sorted(Comparator.comparingInt((RecalledMemory value) ->
                                memoryAuthorityOrder(value.record()))
                        .thenComparing(RECALLED_ORDER))
                .toList();
        return new RecallSet(authorityOrderedFixed, recalledSelection.items(),
                fixedSelection.tokens() + recalledSelection.tokens(), policyVersion(), degradedReason);
    }

    private RerankResult rerank(MemoryQuery query, List<ScoredRecord> candidates,
                                long started, Duration totalDeadline) {
        if (modelReranker == null || candidates.size() < 2) return new RerankResult(candidates, "");
        long remaining = totalDeadline.toNanos() - (System.nanoTime() - started);
        if (remaining <= 0) return new RerankResult(candidates, "rerank-timeout");
        long configured = modelRerankDeadline.toNanos();
        // A model provider cannot consume the entire recall deadline; local budget selection still needs time.
        long subDeadline = Math.min(configured, Math.max(1, remaining * 2 / 5));
        List<ScoredRecord> bounded = candidates.stream().limit(MAX_MODEL_RERANK_CANDIDATES).toList();
        List<ModelRerankProvider.Candidate> request = bounded.stream()
                .map(value -> new ModelRerankProvider.Candidate(value.record(), value.score())).toList();
        ExecutorService executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual()
                .name("memory-model-rerank-", 0).factory());
        Future<Map<UUID, Double>> future = executor.submit(() -> modelReranker.score(
                query, request, Duration.ofNanos(subDeadline)));
        try {
            Map<UUID, Double> provided = future.get(subDeadline, TimeUnit.NANOSECONDS);
            if (provided == null) return new RerankResult(candidates, "rerank-invalid-result");
            Set<UUID> allowed = bounded.stream().map(value -> value.record().id()).collect(Collectors.toSet());
            boolean invalid = provided.entrySet().stream().anyMatch(entry -> entry.getKey() == null
                    || !allowed.contains(entry.getKey()) || entry.getValue() == null
                    || !Double.isFinite(entry.getValue()) || entry.getValue() < 0 || entry.getValue() > 1);
            if (invalid) return new RerankResult(candidates, "rerank-invalid-result");
            List<ScoredRecord> values = new ArrayList<>(candidates.size());
            for (ScoredRecord candidate : candidates) {
                Double modelScore = provided.get(candidate.record().id());
                if (modelScore == null) {
                    values.add(candidate);
                } else {
                    double score = (1 - MODEL_RERANK_WEIGHT) * candidate.score()
                            + MODEL_RERANK_WEIGHT * modelScore;
                    values.add(new ScoredRecord(candidate.record(), Math.min(1, score),
                            candidate.route() + "+model-rerank"));
                }
            }
            values.sort(SCORED_ORDER);
            return new RerankResult(List.copyOf(values), "");
        } catch (TimeoutException failure) {
            return new RerankResult(candidates, "rerank-timeout");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return new RerankResult(candidates, "rerank-interrupted");
        } catch (ExecutionException failure) {
            return new RerankResult(candidates, "rerank-unavailable");
        } finally {
            executor.shutdownNow();
        }
    }

    private ScoringResult score(List<MemoryRecord> records, List<String> queryTokens,
                                   String rawQuery, Instant now, String projectId,
                                   MemoryQuery query, long started, Duration deadline) {
        if (records.isEmpty()) return new ScoringResult(Map.of(), "");
        VectorTask vectorTask = startVector(query, records, started, deadline);
        Map<String, Integer> queryFrequency = frequency(queryTokens);
        List<Document> documents = records.stream().map(this::document).toList();
        double averageLength = documents.stream().mapToInt(value -> value.tokens().size()).average().orElse(1);
        Map<String, Long> documentFrequency = queryFrequency.keySet().stream().collect(Collectors.toMap(
                Function.identity(), token -> documents.stream().filter(document -> document.frequency().containsKey(token)).count()));

        Map<UUID, Double> bm25 = new HashMap<>();
        for (Document document : documents) {
            double value = 0;
            for (String term : queryFrequency.keySet()) {
                int frequency = document.frequency().getOrDefault(term, 0);
                if (frequency == 0) continue;
                double idf = Math.log(1 + (documents.size() - documentFrequency.get(term) + 0.5)
                        / (documentFrequency.get(term) + 0.5));
                double denominator = frequency + RetrievalPolicy.BM25_K1 * (1 - RetrievalPolicy.BM25_B
                        + RetrievalPolicy.BM25_B * document.tokens().size() / Math.max(1, averageLength));
                value += idf * frequency * (RetrievalPolicy.BM25_K1 + 1) / denominator;
            }
            if (value > 0) bm25.put(document.record().id(), value);
        }

        Set<String> artifacts = exactArtifacts(rawQuery);
        Map<UUID, Double> exact = new HashMap<>();
        String normalizedQuery = tokenizer.normalize(rawQuery);
        for (MemoryRecord record : records) {
            String haystack = tokenizer.normalize(record.title() + " " + record.content() + " " + record.normalizedKey());
            long matches = artifacts.stream().filter(haystack::contains).count();
            if (!normalizedQuery.isBlank() && (record.normalizedKey().equals(normalizedQuery)
                    || tokenizer.normalize(record.title()).equals(normalizedQuery))) matches += 2;
            if (matches > 0) exact.put(record.id(), (double) matches);
        }

        VectorResult vector = finishVector(vectorTask, started, deadline, records);
        Map<UUID, Double> vectorScores = vector.scores();
        if (queryTokens.isEmpty() && vectorScores.isEmpty()) {
            return new ScoringResult(Map.of(), vector.degradedReason());
        }
        Map<UUID, Integer> bm25Ranks = ranks(bm25);
        Map<UUID, Integer> exactRanks = ranks(exact);
        Map<UUID, Integer> vectorRanks = ranks(vectorScores);
        int activeRoutes = (bm25Ranks.isEmpty() ? 0 : 1) + (exactRanks.isEmpty() ? 0 : 1)
                + (vectorRanks.isEmpty() ? 0 : 1);
        Map<UUID, Score> result = new HashMap<>();
        for (MemoryRecord record : records) {
            double relevance = 0;
            if (activeRoutes > 0) {
                double fused = rankContribution(bm25Ranks.get(record.id()))
                        + rankContribution(exactRanks.get(record.id()))
                        + rankContribution(vectorRanks.get(record.id()));
                relevance = fused / (activeRoutes * rankContribution(1));
            }
            if (exact.containsKey(record.id())) relevance = Math.max(0.9, relevance);
            if (relevance == 0) continue;
            double business = RetrievalPolicy.RELEVANCE_WEIGHT * relevance
                    + RetrievalPolicy.SCOPE_WEIGHT * scopeScore(record, projectId)
                    + RetrievalPolicy.IMPORTANCE_WEIGHT * record.importance()
                    + RetrievalPolicy.FRESHNESS_WEIGHT * freshness(record.updatedAt(), now)
                    + RetrievalPolicy.CONFIDENCE_WEIGHT * record.confidence()
                    + RetrievalPolicy.FEEDBACK_WEIGHT * feedback(record);
            boolean lexicalMatch = bm25Ranks.containsKey(record.id()) || exactRanks.containsKey(record.id());
            boolean vectorMatch = vectorRanks.containsKey(record.id());
            String route = lexicalMatch && vectorMatch ? "hybrid" : vectorMatch ? "vector" : "lexical";
            result.put(record.id(), new Score(Math.min(1, business), relevance, route));
        }
        return new ScoringResult(result, vector.degradedReason());
    }

    private VectorTask startVector(MemoryQuery query, List<MemoryRecord> candidates,
                                   long started, Duration deadline) {
        if (vectorProvider == null || candidates.isEmpty()) return new VectorTask(null, null);
        long remainingNanos = deadline.toNanos() - (System.nanoTime() - started);
        if (remainingNanos <= 0) return new VectorTask(null, null);
        ExecutorService executor = Executors.newThreadPerTaskExecutor(Thread.ofVirtual()
                .name("memory-vector-recall-", 0).factory());
        Future<Map<UUID, Double>> future = executor.submit(() -> vectorProvider.score(query,
                List.copyOf(candidates), Duration.ofNanos(remainingNanos)));
        return new VectorTask(executor, future);
    }

    private VectorResult finishVector(VectorTask task, long started, Duration deadline,
                                      List<MemoryRecord> candidates) {
        if (task.future() == null) return new VectorResult(Map.of(), "");
        long remainingNanos = deadline.toNanos() - (System.nanoTime() - started);
        if (remainingNanos <= 0) {
            task.executor().shutdownNow();
            return new VectorResult(Map.of(), "vector-timeout");
        }
        try {
            Map<UUID, Double> provided = task.future().get(remainingNanos, TimeUnit.NANOSECONDS);
            if (provided == null) return new VectorResult(Map.of(), "vector-invalid-result");
            Set<UUID> allowed = candidates.stream().map(MemoryRecord::id).collect(Collectors.toSet());
            Map<UUID, Double> valid = provided.entrySet().stream()
                    .filter(entry -> entry.getKey() != null && allowed.contains(entry.getKey()))
                    .filter(entry -> entry.getValue() != null && Double.isFinite(entry.getValue())
                            && entry.getValue() >= 0)
                    .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
            return new VectorResult(valid, "");
        } catch (TimeoutException failure) {
            return new VectorResult(Map.of(), "vector-timeout");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            return new VectorResult(Map.of(), "vector-interrupted");
        } catch (ExecutionException failure) {
            return new VectorResult(Map.of(), "vector-unavailable");
        } finally {
            task.executor().shutdownNow();
        }
    }

    private Selection select(List<ScoredRecord> candidates, int tokenLimit, int perItemLimit, int itemLimit) {
        if (tokenLimit <= 0 || itemLimit <= 0) return new Selection(List.of(), 0);
        List<ScoredRecord> prioritized = candidates.stream().sorted(BUDGET_ORDER).toList();
        List<RecalledMemory> selected = new ArrayList<>();
        int tokens = 0;
        for (ScoredRecord candidate : prioritized) {
            if (selected.size() >= itemLimit) break;
            int itemTokens = estimateItem(candidate.record());
            if (itemTokens > perItemLimit || tokens + itemTokens > tokenLimit) continue;
            selected.add(new RecalledMemory(candidate.record(), candidate.score(), candidate.route(),
                    itemTokens, policyVersion()));
            tokens += itemTokens;
        }
        selected.sort(RECALLED_ORDER);
        return new Selection(List.copyOf(selected), tokens);
    }

    private boolean eligible(MemoryRecord record, MemoryQuery query, Set<String> visibleNormalized,
                             Instant now,
                             Map<UUID, MemoryRecord> records) {
        if (record.status() != MemoryStatus.ACTIVE || !record.activeAt(now)) return false;
        if (record.sensitivity() == Sensitivity.SECRET
                || record.sensitivity() == Sensitivity.SENSITIVE && !sensitiveRecallEnabled) return false;
        String userScope = "profile:" + query.profileId() + ":user";
        String projectScope = "profile:" + query.profileId() + ":project:" + query.projectId();
        if (record.scope() == MemoryScope.USER && !record.scopeKey().equals(userScope)) return false;
        if (record.scope() == MemoryScope.PROJECT && (query.projectId().isBlank()
                || !record.scopeKey().equals(projectScope))) return false;
        if (query.alreadyInjected().contains(record.id())
                || query.visibleContentHashes().contains(record.contentHash())
                || visibleNormalized.contains(tokenizer.normalize(record.normalizedKey()))
                || visibleNormalized.contains(tokenizer.normalize(record.title()))
                || visibleNormalized.contains(tokenizer.normalize(record.content()))) return false;
        if (record.evidenceSet().stream().noneMatch(evidence -> evidence.status() == EvidenceStatus.ACTIVE)) return false;
        return !hasUnresolvedConflict(record, records);
    }

    private boolean hasUnresolvedConflict(MemoryRecord record, Map<UUID, MemoryRecord> records) {
        for (MemoryRelation relation : record.relations()) {
            if (relation.type() != RelationType.CONTRADICTS) continue;
            MemoryRecord target = records.get(relation.targetId());
            if (target != null && target.status() == MemoryStatus.ACTIVE) return true;
        }
        return records.values().stream()
                .filter(other -> !other.id().equals(record.id()) && other.status() == MemoryStatus.ACTIVE)
                .flatMap(other -> other.relations().stream())
                .anyMatch(relation -> relation.type() == RelationType.CONTRADICTS
                        && relation.targetId().equals(record.id()));
    }

    private boolean fixed(MemoryRecord record) {
        boolean explicitUserEvidence = record.evidenceSet().stream().anyMatch(evidence ->
                evidence.status() == EvidenceStatus.ACTIVE
                        && Set.of("USER", "USER_MESSAGE", "CURRENT_USER")
                        .contains(evidence.sourceAuthority().toUpperCase(Locale.ROOT)));
        if (Boolean.parseBoolean(record.metadata().getOrDefault("fixed", "false"))) {
            return explicitUserEvidence;
        }
        if (record.scope() == MemoryScope.USER && record.type() == MemoryType.PREFERENCE) {
            return explicitUserEvidence && !Boolean.parseBoolean(record.metadata().getOrDefault("inferred", "false"));
        }
        return record.scope() == MemoryScope.PROJECT && record.type() == MemoryType.CONSTRAINT
                && record.importance() >= 0.8 && explicitUserEvidence;
    }

    private int memoryAuthorityOrder(MemoryRecord record) {
        if (record.scope() == MemoryScope.PROJECT && record.type() == MemoryType.CONSTRAINT) {
            return com.codepilot.prompt.InstructionPolicy.order(
                    com.codepilot.prompt.InstructionPolicy.Source.PROJECT_MEMORY);
        }
        if (record.scope() == MemoryScope.USER && record.type() == MemoryType.PREFERENCE) {
            return com.codepilot.prompt.InstructionPolicy.order(
                    com.codepilot.prompt.InstructionPolicy.Source.USER_MEMORY);
        }
        return com.codepilot.prompt.InstructionPolicy.order(
                com.codepilot.prompt.InstructionPolicy.Source.HISTORICAL_MEMORY);
    }

    private List<String> queryTokens(MemoryQuery query) {
        StringBuilder source = new StringBuilder(query.userQuery());
        query.recentTools().forEach(tool -> source.append(' ').append(tool.name())
                .append(tool.succeeded() ? " success" : " failure"));
        if (query.workingMemory().compacted()) {
            source.append(' ').append(query.workingMemory().summary());
            query.workingMemory().constraints().forEach(value -> source.append(' ').append(value));
            query.workingMemory().changedFiles().forEach(value -> source.append(' ').append(value));
        }
        return tokenizer.tokenize(source.toString());
    }

    private Set<String> exactArtifacts(String query) {
        if (query == null || query.isBlank()) return Set.of();
        Set<String> result = new HashSet<>();
        var matcher = EXACT_ARTIFACT.matcher(query);
        while (matcher.find()) result.add(tokenizer.normalize(matcher.group()));
        return result;
    }

    private Map<UUID, Integer> ranks(Map<UUID, Double> scores) {
        List<Map.Entry<UUID, Double>> ordered = scores.entrySet().stream()
                .sorted(Map.Entry.<UUID, Double>comparingByValue().reversed()
                        .thenComparing(entry -> entry.getKey().toString()))
                .toList();
        Map<UUID, Integer> result = new LinkedHashMap<>();
        for (int index = 0; index < ordered.size(); index++) result.put(ordered.get(index).getKey(), index + 1);
        return result;
    }

    private Map<String, Integer> frequency(List<String> tokens) {
        Map<String, Integer> result = new HashMap<>();
        tokens.forEach(token -> result.merge(token, 1, Integer::sum));
        return result;
    }

    private double rankContribution(Integer rank) {
        return rank == null ? 0 : 1.0 / (RetrievalPolicy.RRF_K + rank);
    }

    private int estimateItem(MemoryRecord record) {
        return tokenEstimator.estimate(record.title() + record.content() + "x".repeat(ITEM_RENDERING_OVERHEAD));
    }

    private double fixedScore(MemoryRecord record, String projectId) {
        return Math.min(1, 0.7 + 0.1 * scopeScore(record, projectId) + 0.1 * record.importance()
                + 0.1 * record.confidence());
    }

    private double scopeScore(MemoryRecord record, String projectId) {
        return record.scope() == MemoryScope.PROJECT && record.scopeKey().endsWith(":project:" + projectId)
                ? 1 : 0.8;
    }

    private double freshness(Instant updatedAt, Instant now) {
        long days = Math.max(0, ChronoUnit.DAYS.between(updatedAt, now));
        return 1.0 / (1.0 + days / 180.0);
    }

    private double feedback(MemoryRecord record) {
        String raw = record.metadata().getOrDefault("verifiedFeedback", "0");
        try {
            double confirmations = Math.max(0, Double.parseDouble(raw));
            return confirmations / (confirmations + 1.0);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private boolean expired(long started, Duration deadline) {
        return System.nanoTime() - started >= deadline.toNanos();
    }

    private RecallSet degraded(String reason) {
        return new RecallSet(List.of(), List.of(), 0, policyVersion(), reason);
    }

    private String policyVersion() {
        String indexVersion = persistentIndex == null ? "" : "/" + persistentIndex.version();
        String rerankVersion = modelReranker == null ? "" : "/model-rerank-v1["
                + modelRerankerVersion() + "]";
        return RetrievalPolicy.VERSION + "/" + DeterministicTokenizer.VERSION + "/"
                + tokenEstimator.version() + indexVersion + rerankVersion;
    }

    private String joinReasons(String... reasons) {
        return java.util.Arrays.stream(reasons).filter(value -> value != null && !value.isBlank())
                .distinct().collect(Collectors.joining(","));
    }

    private String safeVersion(String value) {
        if (value == null || value.isBlank()) return "unspecified";
        return value.replaceAll("[^A-Za-z0-9._@/-]", "_");
    }

    private String modelRerankerVersion() {
        try {
            return safeVersion(modelReranker.version());
        } catch (RuntimeException unavailable) {
            return "unavailable";
        }
    }

    private static MemoryRecord newer(MemoryRecord left, MemoryRecord right) {
        return left.revision() >= right.revision() ? left : right;
    }

    private static int typePriority(MemoryType type) {
        return switch (type) {
            case CONSTRAINT -> 0;
            case FEEDBACK -> 1;
            case DECISION -> 2;
            case PREFERENCE -> 3;
            case EPISODE -> 4;
            case FACT -> 5;
        };
    }

    private static final Comparator<MemoryRecord> STABLE_RECORD_ORDER = Comparator
            .comparing((MemoryRecord record) -> record.scope() == MemoryScope.PROJECT ? 0 : 1)
            .thenComparing(MemoryRecord::importance, Comparator.reverseOrder())
            .thenComparing(MemoryRecord::updatedAt, Comparator.reverseOrder())
            .thenComparing(record -> record.id().toString());
    private static final Comparator<ScoredRecord> SCORED_ORDER = Comparator
            .comparingDouble(ScoredRecord::score).reversed()
            .thenComparing(value -> value.record(), STABLE_RECORD_ORDER);
    private static final Comparator<ScoredRecord> BUDGET_ORDER = Comparator
            .comparingInt((ScoredRecord value) -> typePriority(value.record().type()))
            .thenComparing(SCORED_ORDER);
    private static final Comparator<RecalledMemory> RECALLED_ORDER = Comparator
            .comparingDouble(RecalledMemory::score).reversed()
            .thenComparing(value -> value.record(), STABLE_RECORD_ORDER);

    private Document document(MemoryRecord record) {
        List<String> tokens = tokenizer.tokenize(record.title() + " " + record.content()
                + " " + record.normalizedKey());
        return new Document(record, tokens, frequency(tokens));
    }

    private record Document(MemoryRecord record, List<String> tokens, Map<String, Integer> frequency) { }
    private record Score(double businessScore, double relevance, String route) { }
    private record ScoringResult(Map<UUID, Score> scores, String degradedReason) { }
    private record VectorTask(ExecutorService executor, Future<Map<UUID, Double>> future) { }
    private record VectorResult(Map<UUID, Double> scores, String degradedReason) { }
    private record RerankResult(List<ScoredRecord> records, String degradedReason) { }
    private record ScoredRecord(MemoryRecord record, double score, String route) { }
    private record Selection(List<RecalledMemory> items, int tokens) { }
}
