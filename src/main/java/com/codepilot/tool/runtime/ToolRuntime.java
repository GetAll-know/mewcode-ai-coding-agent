package com.codepilot.tool.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.codepilot.runtime.plugin.Registration;
import com.codepilot.runtime.plugin.ServiceScope;
import com.codepilot.tool.Tool;
import com.codepilot.tool.ToolCategory;
import com.codepilot.tool.ToolRegistry;
import com.codepilot.tool.ToolResult;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/** The only entry point that resolves and executes a model-requested tool call. */
public final class ToolRuntime {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ThreadLocal<ServiceScope> ACTIVE_SCOPE = new ThreadLocal<>();
    private static final ThreadLocal<CancellationToken> ACTIVE_CANCELLATION = new ThreadLocal<>();
    private final ToolRegistry registry;
    private final ServiceScope scope;
    private final ApprovalProvider approvalProvider;
    private final List<PreToolInterceptor> pre = new CopyOnWriteArrayList<>();
    private final List<ToolGuard> guards = new CopyOnWriteArrayList<>();
    private final List<AroundToolInterceptor> around = new CopyOnWriteArrayList<>();
    private final List<PostToolInterceptor> post = new CopyOnWriteArrayList<>();
    private final List<ToolResultFinalizer> finalizers = new CopyOnWriteArrayList<>();
    private final List<ToolResultObserver> observers = new CopyOnWriteArrayList<>();

    public ToolRuntime(ToolRegistry registry, ServiceScope scope, ApprovalProvider approvalProvider) {
        this.registry = registry;
        this.scope = scope == null ? registry.globalScope() : scope;
        this.approvalProvider = approvalProvider;
    }

    public Registration addPreInterceptor(PreToolInterceptor value) { return add(pre, value); }
    public Registration addGuard(ToolGuard value) { return add(guards, value); }
    public Registration addAroundInterceptor(AroundToolInterceptor value) { return add(around, value); }
    public Registration addPostInterceptor(PostToolInterceptor value) { return add(post, value); }
    public Registration addFinalizer(ToolResultFinalizer value) { return add(finalizers, value); }
    public Registration addObserver(ToolResultObserver value) { return add(observers, value); }

    public ToolCategory categoryOf(String toolName) {
        Tool tool = registry.get(scope, toolName);
        return tool == null ? ToolCategory.COMMAND : tool.category();
    }

    public static ServiceScope currentScope(ServiceScope fallback) {
        ServiceScope current = ACTIVE_SCOPE.get();
        return current == null ? fallback : current;
    }

    public static CancellationToken currentCancellationToken() {
        CancellationToken current = ACTIVE_CANCELLATION.get();
        return current == null ? CancellationToken.none() : current;
    }

    public ToolExecutionResult execute(String callId, String rootCallId, String toolName,
                                       Map<String, Object> arguments, String agentId,
                                       CancellationToken cancellationToken) {
        ToolExecutionId id = ToolExecutionId.create();
        Tool tool = registry.get(scope, toolName);
        boolean unknown = tool == null;
        if (unknown) tool = new MissingTool(toolName);
        Map<String, Object> snapshot;
        try {
            snapshot = immutableJsonSnapshot(arguments);
        } catch (Exception e) {
            snapshot = Map.of();
            ToolExecution invalid = new ToolExecution(id, callId, rootCallId, toolName,
                    snapshot, agentId, scope, cancellationToken, tool);
            ToolExecutionResult invalidResult = result(invalid,
                    "Invalid tool arguments: " + com.codepilot.security.SensitiveText.error(e), true,
                    ToolExecutionStatus.ERROR, 0);
            return notifyObservers(invalid, finalizeResult(invalid, invalidResult));
        }
        ToolExecution execution = new ToolExecution(id, callId, rootCallId, toolName,
                snapshot, agentId, scope, cancellationToken, tool);
        ToolExecutionResult result;
        if (unknown) {
            result = new ToolExecutionResult(id, callId, toolName,
                    "Error: unknown or restricted tool '" + toolName + "'", true,
                    ToolExecutionStatus.UNKNOWN_TOOL, 0);
        } else if (cancellationToken.isCancelled()) {
            result = result(execution, "Tool execution cancelled", true,
                    ToolExecutionStatus.CANCELLED, 0);
        } else {
            result = evaluatePreAndExecute(execution);
        }
        result = finalizeResult(execution, result);
        return notifyObservers(execution, result);
    }

    private ToolExecutionResult evaluatePreAndExecute(ToolExecution execution) {
        try {
            for (PreToolInterceptor interceptor : pre) {
                PreToolDecision decision = interceptor.decide(execution);
                if (decision instanceof PreToolDecision.Deny deny) {
                    return ToolExecutionResult.denied(execution, deny.reason());
                }
                if (decision instanceof PreToolDecision.Ask ask) {
                    if (approvalProvider == null) {
                        return ToolExecutionResult.denied(execution,
                                "Permission denied: no interactive approval provider");
                    }
                    ApprovalProvider.Decision resolved = approvalProvider.request(
                            execution, ask.description());
                    interceptor.approvalResolved(execution, resolved);
                    if (resolved == ApprovalProvider.Decision.DENY) {
                        return ToolExecutionResult.denied(execution, "User denied permission");
                    }
                }
            }
            for (ToolGuard guard : guards) {
                var denial = guard.denial(execution);
                if (denial.isPresent()) return ToolExecutionResult.denied(execution, denial.get());
            }
            AroundToolInterceptor.Chain chain = this::invokeBody;
            for (int index = around.size() - 1; index >= 0; index--) {
                AroundToolInterceptor interceptor = around.get(index);
                AroundToolInterceptor.Chain next = chain;
                // An around component may decorate behavior, but cannot replace
                // the resolved definition, immutable arguments or parent token.
                chain = ignored -> interceptor.intercept(execution,
                        ignoredByInterceptor -> next.proceed(execution));
            }
            ToolExecutionResult result;
            try {
                result = chain.proceed(execution);
            } catch (Exception e) {
                result = result(execution, "Tool execution error: " + message(e), true,
                        ToolExecutionStatus.ERROR, 0);
            }
            for (PostToolInterceptor interceptor : post) {
                result = interceptor.apply(execution, result);
            }
            return result;
        } catch (Exception e) {
            return result(execution, "Tool pipeline error: " + message(e), true,
                    ToolExecutionStatus.ERROR, 0);
        }
    }

    private ToolExecutionResult invokeBody(ToolExecution execution) {
        if (execution.cancellationToken().isCancelled() || Thread.currentThread().isInterrupted()) {
            return result(execution, "Tool execution cancelled", true,
                    ToolExecutionStatus.CANCELLED, 0);
        }
        long started = System.nanoTime();
        try {
            ACTIVE_SCOPE.set(execution.scope());
            ACTIVE_CANCELLATION.set(execution.cancellationToken());
            ToolResult body = execution.resolvedTool().execute(execution.arguments());
            long elapsed = System.nanoTime() - started;
            return result(execution, body.output(), body.isError(),
                    body.isError() ? ToolExecutionStatus.ERROR : ToolExecutionStatus.SUCCESS, elapsed);
        } catch (Exception e) {
            return result(execution, "Tool execution error: " + message(e), true,
                    ToolExecutionStatus.ERROR, System.nanoTime() - started);
        } finally {
            ACTIVE_SCOPE.remove();
            ACTIVE_CANCELLATION.remove();
        }
    }

    private ToolExecutionResult finalizeResult(ToolExecution execution, ToolExecutionResult input) {
        ToolExecutionResult result = input;
        try {
            for (ToolResultFinalizer finalizer : finalizers) {
                result = finalizer.finalizeResult(execution, result);
            }
            return result;
        } catch (Exception e) {
            return result(execution, "Tool finalization error: " + message(e), true,
                    ToolExecutionStatus.ERROR, input.executionNanos());
        }
    }

    private ToolExecutionResult notifyObservers(ToolExecution execution, ToolExecutionResult input) {
        ToolExecutionResult result = input;
        for (ToolResultObserver observer : observers) {
            try {
                observer.observe(execution, result);
            } catch (Exception e) {
                result = result(execution, "Tool audit error: " + message(e), true,
                        ToolExecutionStatus.ERROR, result.executionNanos());
            }
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> immutableJsonSnapshot(Map<String, Object> arguments) {
        var node = MAPPER.valueToTree(arguments == null ? Map.of() : arguments);
        Map<String, Object> copied = MAPPER.convertValue(node, Map.class);
        return (Map<String, Object>) freeze(copied);
    }

    private static Object freeze(Object value) {
        if (value instanceof Map<?, ?> map) {
            var copy = new LinkedHashMap<Object, Object>();
            map.forEach((key, item) -> copy.put(key, freeze(item)));
            return java.util.Collections.unmodifiableMap(copy);
        }
        if (value instanceof List<?> list) {
            return java.util.Collections.unmodifiableList(list.stream().map(ToolRuntime::freeze).toList());
        }
        return value;
    }

    private static ToolExecutionResult result(ToolExecution execution, String output,
                                              boolean error, ToolExecutionStatus status,
                                              long elapsed) {
        return new ToolExecutionResult(execution.executionId(), execution.callId(),
                execution.toolName(), output, error, status, elapsed);
    }

    private static <T> Registration add(List<T> target, T value) {
        if (value == null) throw new IllegalArgumentException("pipeline component is required");
        target.add(value);
        return Registration.once(() -> target.remove(value));
    }

    private static String message(Exception e) {
        return com.codepilot.security.SensitiveText.error(e);
    }

    private record MissingTool(String name) implements Tool {
        public String description() { return "missing tool"; }
        public ToolCategory category() { return ToolCategory.COMMAND; }
        public Map<String, Object> schema() { return Map.of(); }
        public ToolResult execute(Map<String, Object> args) { return ToolResult.error("missing tool"); }
    }
}
