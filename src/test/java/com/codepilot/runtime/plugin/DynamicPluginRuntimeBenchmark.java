package com.codepilot.runtime.plugin;

import com.codepilot.runtime.plugin.CapabilityKey;
import com.codepilot.runtime.plugin.CapabilityManifest;
import com.codepilot.runtime.plugin.CapabilityOffer;
import com.codepilot.runtime.plugin.DynamicPluginRuntimeConfig;
import com.codepilot.runtime.plugin.CodePilotPlugin;
import com.codepilot.runtime.plugin.PluginContext;
import com.codepilot.runtime.plugin.PluginDescriptor;
import com.codepilot.runtime.plugin.PluginManager;
import com.codepilot.runtime.plugin.Registration;
import com.codepilot.runtime.plugin.RuntimeEventBus;
import com.codepilot.runtime.plugin.ScopeType;
import com.codepilot.runtime.plugin.ServiceRegistry;
import com.codepilot.runtime.plugin.ServiceScope;
import com.codepilot.session.event.SessionEventRecorder;
import com.codepilot.session.event.SessionHeader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Reproducible local microbenchmark for the dynamic capability runtime gates. */
public final class DynamicPluginRuntimeBenchmark {
    private static final int REFERENCE_WARMUP = 10_000;
    private static final int REFERENCE_BATCHES = 80;
    private static final int REFERENCE_CALLS_PER_BATCH = 1_000;
    private static final int COORDINATION_WARMUP = 5;
    private static final int COORDINATION_SAMPLES = 30;
    private static final int SESSION_WARMUP = 20;
    private static final int SESSION_SAMPLES = 120;

    private DynamicPluginRuntimeBenchmark() { }

    public static void main(String[] args) throws Exception {
        ReferenceResult reference = benchmarkReference();
        long[] coordination = benchmarkCoordination();
        Path root = Files.createTempDirectory("codepilot-dynamic-runtime-benchmark-");
        SessionResult session;
        try {
            session = benchmarkSessions(root);
        } finally {
            delete(root);
        }

        double coordinationP95Millis = millis(percentile(coordination, 95));
        boolean referencePassed = reference.extraMedianNanos() <= 5_000;
        boolean coordinationPassed = coordinationP95Millis <= 50.0;
        boolean sessionPassed = session.throughputChangePercent() >= -3.0;
        String decision = referencePassed && coordinationPassed && sessionPassed
                ? "通过全部本地性能门禁" : "存在未通过的本地性能门禁";
        String report = """
                # 动态能力插件运行时性能报告

                - 生成时间：%s
                - Java：%s
                - 操作系统：%s %s
                - 处理器架构：%s
                - 逻辑处理器：%d
                - 固定堆：`-Xms512m -Xmx512m`
                - 复现命令：`.\\gradlew.bat dynamicPluginRuntimeBenchmark`

                | 项目 | 预热与样本 | 结果 | 门禁 |
                | --- | --- | --- | --- |
                | 能力引用获取 | 预热 %,d 次；%d 批，每批 %,d 次 | 直接查询中位 %.3f 微秒/次；租约获取与释放中位 %.3f 微秒/次；额外 %.3f 微秒/次 | 额外中位不超过 5 微秒：%s |
                | 100 个插件、300 条能力提供声明首次协调 | 预热 %d 轮；%d 轮样本 | 第 50 百分位 %.3f 毫秒；第 95 百分位 %.3f 毫秒 | 第 95 百分位不超过 50 毫秒：%s |
                | 动态写入关闭时普通会话 | 各预热 %d 轮；交错执行 %d 对会话并轮换先后顺序 | 典型静态装载 %.1f 会话/秒；典型新运行时 %.1f 会话/秒；配对吞吐变化中位数 %+.2f%% | 吞吐下降不超过 3%%：%s |

                结论：%s。

                这些结果是单进程、本地磁盘、无网络和无模型调用的子系统微基准，只用于检测运行时
                自身的性能回归，不能表述为真实编码任务、模型响应时间或生产吞吐收益。协调样本包含
                插件挂载、能力声明校验、暂存注册和首次稳定求解；不包含关闭耗时。普通会话基线使用
                同一个会话插件的静态装载路径，新路径关闭动态写操作，因此对比不混入会话插件本身的功能差异。
                """.formatted(Instant.now(), System.getProperty("java.version"),
                System.getProperty("os.name"), System.getProperty("os.version"),
                System.getProperty("os.arch"), Runtime.getRuntime().availableProcessors(), REFERENCE_WARMUP,
                REFERENCE_BATCHES, REFERENCE_CALLS_PER_BATCH,
                micros(reference.directMedianNanos()), micros(reference.leaseMedianNanos()),
                micros(reference.extraMedianNanos()), pass(referencePassed),
                COORDINATION_WARMUP, COORDINATION_SAMPLES,
                millis(percentile(coordination, 50)), coordinationP95Millis,
                pass(coordinationPassed), SESSION_WARMUP, SESSION_SAMPLES,
                session.directThroughput(), session.pluginThroughput(),
                session.throughputChangePercent(), pass(sessionPassed), decision);

        Path target = Path.of(System.getProperty("benchmark.report",
                "docs/benchmarks/dynamic-plugin-runtime-report.md"));
        Files.createDirectories(target.toAbsolutePath().getParent());
        Files.writeString(target, report);
        System.out.println(report);
        if (!(referencePassed && coordinationPassed && sessionPassed)) {
            throw new IllegalStateException(decision);
        }
    }

    private static ReferenceResult benchmarkReference() throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        ServiceScope scope = ServiceScope.global("reference-benchmark");
        PluginManager manager = new PluginManager(services, new RuntimeEventBus(), scope);
        CapabilityKey key = CapabilityKey.of(Runnable.class);
        manager.mountAll(List.of(provider("reference", 1)));
        for (int index = 0; index < REFERENCE_WARMUP; index++) {
            services.findSingleton(scope, Runnable.class).orElseThrow();
            try (var ignored = manager.dynamicPlugins().<Runnable>ref(key).acquire()) { }
        }
        long[] direct = new long[REFERENCE_BATCHES];
        long[] leased = new long[REFERENCE_BATCHES];
        for (int batch = 0; batch < REFERENCE_BATCHES; batch++) {
            long started = System.nanoTime();
            for (int call = 0; call < REFERENCE_CALLS_PER_BATCH; call++) {
                services.findSingleton(scope, Runnable.class).orElseThrow();
            }
            direct[batch] = (System.nanoTime() - started) / REFERENCE_CALLS_PER_BATCH;
            started = System.nanoTime();
            for (int call = 0; call < REFERENCE_CALLS_PER_BATCH; call++) {
                try (var ignored = manager.dynamicPlugins().<Runnable>ref(key).acquire()) { }
            }
            leased[batch] = (System.nanoTime() - started) / REFERENCE_CALLS_PER_BATCH;
        }
        manager.close();
        long directMedian = percentile(direct, 50);
        long leaseMedian = percentile(leased, 50);
        return new ReferenceResult(directMedian, leaseMedian,
                Math.max(0, leaseMedian - directMedian));
    }

    private static long[] benchmarkCoordination() throws Exception {
        for (int round = 0; round < COORDINATION_WARMUP; round++) coordinate(round);
        long[] samples = new long[COORDINATION_SAMPLES];
        for (int round = 0; round < COORDINATION_SAMPLES; round++) {
            samples[round] = coordinate(COORDINATION_WARMUP + round);
        }
        return samples;
    }

    private static long coordinate(int round) throws Exception {
        ServiceRegistry services = new ServiceRegistry();
        PluginManager manager = new PluginManager(services, new RuntimeEventBus(),
                ServiceScope.global("coordination-" + round));
        List<CodePilotPlugin> plugins = java.util.stream.IntStream.range(0, 100)
                .mapToObj(index -> provider("provider-" + index, 3)).toList();
        long started = System.nanoTime();
        manager.mountAll(plugins);
        long elapsed = System.nanoTime() - started;
        if (manager.dynamicPlugins().snapshot().plugins().size() != 100
                || manager.dynamicPlugins().snapshot().plugins().values().stream()
                .mapToInt(status -> status.offers().size()).sum() != 300) {
            throw new IllegalStateException("coordination fixture size mismatch");
        }
        manager.close();
        return elapsed;
    }

    private static CodePilotPlugin provider(String id, int capabilities) {
        return new CodePilotPlugin() {
            @Override public PluginDescriptor descriptor() {
                return new PluginDescriptor(id, "1.0.0", Set.of(), Set.of(),
                        Set.of(ScopeType.GLOBAL), Void.class);
            }

            @Override public CapabilityManifest capabilities() {
                LinkedHashSet<CapabilityOffer> offers = new LinkedHashSet<>();
                if (capabilities == 1) {
                    offers.add(new CapabilityOffer(CapabilityKey.of(Runnable.class),
                            "1.0.0", true));
                } else {
                    for (int index = 0; index < capabilities; index++) {
                        offers.add(new CapabilityOffer(new CapabilityKey(Runnable.class,
                                id + "-" + index), "1.0.0", false));
                    }
                }
                return new CapabilityManifest(offers, Set.of());
            }

            @Override public Registration mount(PluginContext context) {
                if (capabilities == 1) {
                    return context.registerSingleton(Runnable.class, () -> { });
                }
                for (int index = 0; index < capabilities; index++) {
                    context.registerProvider(Runnable.class, id + "-" + index, () -> { });
                }
                return Registration.noop();
            }
        };
    }

    private static SessionResult benchmarkSessions(Path root) throws Exception {
        Path directRoot = root.resolve("direct");
        Path pluginRoot = root.resolve("plugin");
        Files.createDirectories(directRoot);
        Files.createDirectories(pluginRoot);
        var sessionPlugin = new com.codepilot.runtime.plugin.builtin.SessionPlugin(
                directRoot.toString());
        ServiceRegistry baselineServices = new ServiceRegistry();
        ServiceScope baselineScope = ServiceScope.global("session-static-baseline");
        PluginContext baselineContext = new PluginContext(sessionPlugin.descriptor(),
                baselineServices, new RuntimeEventBus(), baselineScope, null);
        Registration baselineRegistration = sessionPlugin.mount(baselineContext);
        var baselineSessions = baselineServices.findSingleton(baselineScope,
                com.codepilot.runtime.spi.SessionFactory.class).orElseThrow();
        for (int index = 0; index < SESSION_WARMUP; index++) {
            pluginSession(baselineSessions, directRoot, "warmup-" + index);
        }
        ServiceRegistry services = new ServiceRegistry();
        ServiceScope scope = ServiceScope.global("session-runtime");
        PluginManager manager = new PluginManager(services, new RuntimeEventBus(), scope,
                DynamicPluginRuntimeConfig.fromSettings(Map.of("dynamicEnabled", false)));
        manager.mountAll(List.of(new com.codepilot.runtime.plugin.builtin.SessionPlugin(
                pluginRoot.toString())));
        var sessions = services.findSingleton(scope,
                com.codepilot.runtime.spi.SessionFactory.class).orElseThrow();
        for (int index = 0; index < SESSION_WARMUP; index++) {
            pluginSession(sessions, pluginRoot, "warmup-" + index);
        }
        long[] directNanos = new long[SESSION_SAMPLES];
        long[] pluginNanos = new long[SESSION_SAMPLES];
        for (int index = 0; index < SESSION_SAMPLES; index++) {
            String id = "sample-" + index;
            if ((index & 1) == 0) {
                long started = System.nanoTime();
                pluginSession(baselineSessions, directRoot, id);
                directNanos[index] = System.nanoTime() - started;
                started = System.nanoTime();
                pluginSession(sessions, pluginRoot, id);
                pluginNanos[index] = System.nanoTime() - started;
            } else {
                long started = System.nanoTime();
                pluginSession(sessions, pluginRoot, id);
                pluginNanos[index] = System.nanoTime() - started;
                started = System.nanoTime();
                pluginSession(baselineSessions, directRoot, id);
                directNanos[index] = System.nanoTime() - started;
            }
        }
        manager.close();
        baselineRegistration.close();
        baselineContext.close();

        double[] pairedChanges = new double[SESSION_SAMPLES];
        for (int index = 0; index < SESSION_SAMPLES; index++) {
            pairedChanges[index] = (directNanos[index] / (double) pluginNanos[index] - 1.0) * 100.0;
        }
        double direct = 1_000_000_000.0 / percentile(directNanos, 50);
        double plugin = 1_000_000_000.0 / percentile(pluginNanos, 50);
        return new SessionResult(direct, plugin, median(pairedChanges));
    }

    private static void pluginSession(com.codepilot.runtime.spi.SessionFactory sessions,
                                      Path root, String id) throws Exception {
        SessionEventRecorder recorder = sessions.open(id, false);
        ordinarySession(recorder, root);
        sessions.close(id);
    }

    private static void ordinarySession(SessionEventRecorder recorder, Path root) throws Exception {
        recorder.sessionStarted(new SessionHeader(1, root.toString(), 1, "", null, false));
        recorder.userMessage("inspect config", "benchmark");
        recorder.assistantMessage("configuration is valid", List.of());
        recorder.sessionEnded("completed");
        recorder.flush();
    }

    private static long percentile(long[] values, int percentile) {
        long[] copy = values.clone();
        Arrays.sort(copy);
        return copy[(int) Math.ceil(copy.length * percentile / 100.0) - 1];
    }

    private static double median(double[] values) {
        double[] copy = values.clone();
        Arrays.sort(copy);
        int middle = copy.length / 2;
        return copy.length % 2 == 0 ? (copy[middle - 1] + copy[middle]) / 2.0 : copy[middle];
    }

    private static double micros(long nanos) { return nanos / 1_000.0; }
    private static double millis(long nanos) { return nanos / 1_000_000.0; }
    private static String pass(boolean value) { return value ? "通过" : "未通过"; }

    private static void delete(Path root) throws Exception {
        if (!Files.exists(root)) return;
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private record ReferenceResult(long directMedianNanos, long leaseMedianNanos,
                                   long extraMedianNanos) { }
    private record SessionResult(double directThroughput, double pluginThroughput,
                                 double throughputChangePercent) { }
}
