package com.codepilot.runtime;

import com.codepilot.config.ProviderConfig;
import com.codepilot.evolution.SkillEvolutionConfig;
import com.codepilot.runtime.plugin.PluginDescriptor;
import com.codepilot.runtime.plugin.DynamicPluginManager;
import com.codepilot.session.event.SessionHeader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Generates a source-backed inventory through the production profile bootstrap. */
public final class DynamicPluginRuntimeInventory {
    private DynamicPluginRuntimeInventory() { }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("codepilot-plugin-inventory-");
        String previousMemoryRoot = System.getProperty("codepilot.memory.userRoot");
        System.setProperty("codepilot.memory.userRoot", root.resolve("user-memory").toString());
        try {
            ProviderConfig provider = new ProviderConfig();
            provider.setName("inventory-provider");
            provider.setProtocol("openai-compat");
            provider.setModel("inventory-model");
            provider.setApiKey("inventory-placeholder");
            provider.setBaseUrl("http://127.0.0.1:9");
            RuntimeBootstrap.ProfileRequest request = new RuntimeBootstrap.ProfileRequest(
                    root, "inventory-session", provider, "", List.of(), List.of(),
                    new com.codepilot.teams.TeamManager(), ignored -> { },
                    SkillEvolutionConfig.defaults(), Map.of(), "test", null,
                    "inventory-profile");
            String report;
            try (ProfileApplicationRuntime runtime = RuntimeBootstrap.startProfile(request)) {
                var recorder = runtime.openSession("inventory-session", false);
                recorder.sessionStarted(new SessionHeader(1, root.toString(), 1,
                        "", null, false, "inventory-profile"));
                var agent = runtime.createAgent("inventory-session");
                agent.close();
                runtime.closeSession("inventory-session");
                report = render(runtime);
            }
            Path target = Path.of(System.getProperty("inventory.report",
                    "docs/architecture/dynamic-plugin-runtime-inventory.md"));
            Files.createDirectories(target.toAbsolutePath().getParent());
            Files.writeString(target, report);
            System.out.println(report);
        } finally {
            if (previousMemoryRoot == null) System.clearProperty("codepilot.memory.userRoot");
            else System.setProperty("codepilot.memory.userRoot", previousMemoryRoot);
            delete(root);
        }
    }

    private static String render(ProfileApplicationRuntime runtime) {
        StringBuilder report = new StringBuilder("""
                # 动态插件运行时生产清单

                - 生成时间：%s
                - 生成入口：`RuntimeBootstrap.startProfile`
                - 复现命令：`.\\gradlew.bat dynamicPluginRuntimeInventory`
                - 动态写操作：关闭，使用生产默认值

                ## 生产调用链

                ```text
                RuntimeBootstrap.startProfile
                  -> 构造内置插件集合
                  -> PluginManager.discover（合并当前类路径的服务加载插件）
                  -> selectPlugins（应用启停配置）
                  -> PluginManager.mountAll
                  -> DynamicPluginManager.mountInitial
                  -> CapabilityCoordinator 协调至稳定
                  -> ProfileRuntime
                ```

                ## 核心契约

                | 组件 | 当前契约 |
                | --- | --- |
                | `PluginDescriptor` | 定义插件编号、版本、兼容编号依赖、可选依赖、作用域和配置类型。 |
                | `PluginContext` | 激活期暂存服务、命名提供者和监听器；提交后统一归属本次激活。 |
                | `ServiceRegistry` | 按全局、配置空间、智能体作用域分层查找，并返回精确可撤销注册。 |
                | `CompositeRegistration` | 按注册逆序幂等关闭资源，并保留多个关闭异常。 |

                ## 实际清单

                | 插件编号 | 版本 | 状态 | 作用域 | 必需编号依赖 | 可选编号依赖 | 能力提供 | 能力需求 | 当前绑定 |
                | --- | --- | --- | --- | --- | --- | --- | --- | --- |
                """.formatted(Instant.now()));
        Map<String, PluginDescriptor> descriptors = runtime.pluginDescriptors();
        runtime.pluginViews().stream().sorted(Comparator.comparing(ApplicationRuntime.PluginView::id))
                .forEach(view -> {
                    PluginDescriptor descriptor = descriptors.get(view.id());
                    report.append("| ").append(cell(view.id())).append(" | ")
                            .append(cell(view.version())).append(" | ")
                            .append(cell(view.state())).append(" | ")
                            .append(sortedCell(descriptor == null ? List.of() : descriptor.scopeSupport())).append(" | ")
                            .append(sortedCell(descriptor == null ? List.of() : descriptor.requires())).append(" | ")
                            .append(sortedCell(descriptor == null ? List.of() : descriptor.optional())).append(" | ")
                            .append(cell(view.offers())).append(" | ")
                            .append(cell(view.capabilityRequirements())).append(" | ")
                            .append(cell(view.bindings())).append(" |\n");
                });
        report.append("""

                清单来自真实生产组合根完成首次装载后的不可变状态快照。启动成功能够证明每项声明的
                能力提供均由该插件本次激活的暂存层注册并完成提交。插件还可以注册不参与依赖求解的内部
                宿主服务；这些注册同样受权限校验、原子提交和统一清理约束，但不会出现在“能力提供”列。

                ## 实际注册与读取

                | 插件编号 | 本次激活实际注册 | 其中未公开为能力 | 实际服务查询 |
                | --- | --- | --- | --- |
                """);
        DynamicPluginManager manager = (DynamicPluginManager) runtime.dynamicPlugins();
        var statusSnapshot = manager.snapshot().plugins();
        manager.activationAudits().values().stream()
                .sorted(Comparator.comparing(com.codepilot.runtime.plugin.PluginActivationAudit::pluginId))
                .forEach(audit -> {
                    var declared = statusSnapshot.get(audit.pluginId()).offers().stream()
                            .map(offer -> offer.key())
                            .collect(java.util.stream.Collectors.toUnmodifiableSet());
                    var internal = audit.registeredCapabilities().stream()
                            .filter(key -> !declared.contains(key)).toList();
                    report.append("| ").append(cell(audit.pluginId())).append(" | ")
                            .append(sortedCell(audit.registeredCapabilities().stream()
                                    .map(key -> key.displayName()).toList())).append(" | ")
                            .append(sortedCell(internal.stream()
                                    .map(key -> key.displayName()).toList())).append(" | ")
                            .append(sortedCell(audit.serviceQueries())).append(" |\n");
                });
        report.append("""

                ## 长期持有服务审计

                | 消费者 | 持有的服务 | 生命周期所有者与保护 |
                | --- | --- | --- |
                | `AgentRuntimePlugin` | 模型、会话、工具工厂、权限、钩子 | `AgentFactory` 创建的智能体由智能体作用域关闭；活动调用使用能力租约保护可摘除提供者。 |
                | `SubagentPlugin` | 模型、权限、团队、工作区 | 插件注册拥有工具贡献者和子智能体任务管理器；停用时先关闭子任务，再撤销注册。 |
                | `ApplicationToolsPlugin` | 权限、任务、团队、工作区、子智能体任务 | 插件注册拥有聚合服务和工具贡献者；依赖变化先停用消费者。 |
                | `SkillExecutionPlugin` | 技能目录、会话工厂 | 插件注册拥有技能执行服务；提供者变化按必需能力绑定重新激活。 |
                | `MemoryPlugin` | 会话、工作记忆、模型及可选治理能力 | 插件复合注册拥有存储、索引、监听器和后台任务，静默后逆序关闭。 |
                | `McpPlugin` | 工具注册工厂 | 插件注册拥有连接器；停用时关闭连接并撤销动态工具集合。 |

                ## 边界

                这里的动态能力是受信任插件实例和服务注册的挂载、摘除与重新绑定，不是 Java 类定义热替换，
                也不包含远程代码下载、未知归档加载或完整 Cordis 上下文与类型扩展体系。
                """);
        return report.toString();
    }

    private static String cell(Object value) {
        String text = value == null ? "" : value.toString();
        if (text.equals("[]") || text.isBlank()) return "-";
        return text.replace("|", "\\|").replace("\r", " ").replace("\n", "<br>");
    }

    private static String sortedCell(java.util.Collection<?> values) {
        if (values == null || values.isEmpty()) return "-";
        return values.stream().map(Object::toString).sorted()
                .collect(java.util.stream.Collectors.joining(", "));
    }

    private static void delete(Path root) throws Exception {
        if (!Files.exists(root)) return;
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
