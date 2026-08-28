# Plugin development guide

插件实现 `CodePilotPlugin`，声明稳定 ID、版本、依赖、支持 Scope 和配置类型。`mount` 只能通过 `PluginContext` 注册服务、命名 Provider 或事件订阅，并返回可幂等关闭的 `Registration`。

可替换能力应通过 `capabilities()` 声明提供和需求的稳定接口、限定名、版本及选择策略；不要把具体提供插件编号写进新插件的业务依赖。能力随配置变化时覆盖 `capabilities(Object config)`，并保证清单与 `mount` 实际注册完全一致。动态消费者通过 `CapabilityRef<T>` 获取短期 `CapabilityLease<T>`，不要跨代次长期保存服务实例。

运行时生命周期统一使用可幂等关闭的 `Registration`；不要另建一套与插件挂载、逆序卸载冲突的启动/停止状态机。需要暴露健康状态的能力实现 `HealthCheck`，返回不可变 `HealthSnapshot`。健康快照只允许稳定组件 ID、离散状态、异常类型和有界数值指标，禁止写入异常消息、配置值、路径、Prompt 或用户内容。`ApplicationRuntime.health()` 提供聚合后的低敏只读视图。

```java
public final class DemoPlugin implements CodePilotPlugin {
    public PluginDescriptor descriptor() {
        return new PluginDescriptor("demo", "1.0.0", Set.of("telemetry"),
                Set.of(), Set.of(ScopeType.GLOBAL), DemoConfig.class);
    }

    public Registration mount(PluginContext context) {
        DemoConfig config = context.config(DemoConfig.class).orElseThrow();
        return context.registerProvider(DemoProvider.class, "default", new DemoProvider(config));
    }
}
```

发现方式只有两种：主程序显式传入的 builtin，或受信任 classpath 上 `META-INF/services/com.codepilot.runtime.plugin.CodePilotPlugin` 声明的 ServiceLoader Provider。运行时不下载插件。

受信任实例可以在 Profile 运行期间通过动态管理接口挂载、替换和摘除。这里的热挂载只替换插件实例及其服务注册，不会卸载 Java 虚拟机已经加载的类，也不支持远程 JAR 或任意类名加载。动态摘除进入静默期后拒绝新租约并等待在途租约；如果能力可能长时间运行，插件可按能力键覆盖 `cancellationStrategy`，在静默超时后接收取消通知。持有租约的线程不能同步等待自身提供者摘除，必须先释放租约。

动态能力的最小使用方式如下：

```java
CapabilityKey key = CapabilityKey.of(MyService.class);
DynamicPluginManager runtime = profile.dynamicPlugins();
try (CapabilityLease<MyService> lease = runtime.ref(key).acquire()) {
    lease.service().run();
}
```

提供者若需要在静默超时后取消长调用，可按能力键实现：

```java
public CapabilityCancellationStrategy cancellationStrategy(CapabilityKey key) {
    return request -> activeCalls.cancelFor(request.pluginId(), request.key());
}
```

约束：

- `requires` 缺失、依赖环、重复插件 ID、重复单例/命名 Provider 会 fail-loud。
- `requires`/`optional` 可使用 `plugin-id@>=1.2.0`、`plugin-id@<2.0.0` 或 `plugin-id@1.2.0`；无版本后缀表示接受任意版本。约束不满足时错误包含请求插件、依赖插件、约束和实际版本。
- 挂载按拓扑顺序，卸载按逆序；中途失败回滚已挂载项。
- Profile/Agent 子 Scope 可以覆盖普通配置，但安全限制只能取交集。
- 后台线程、监听器、文件句柄必须由 Registration 精确释放。
- 动态插件创建的所有资源必须归属于本次激活的 Registration；清理失败会保留失败诊断并阻止同编号静默替换，不能用空实现掩盖资源未释放。
- 插件业务通过 RuntimeEventBus 发布事件，Telemetry 消费事件；不要给 Agent Loop 增加插件专用分支。

最小验证应覆盖正常挂载、缺失/循环依赖、失败回滚、重复关闭、并发关闭和资源清理。

命令插件实现 `CommandContributor`，返回强类型 `CommandContribution` 集合。贡献者按 `order`、`id` 稳定排序；命令规范名称和所有别名在应用内必须唯一，冲突会在注册时失败。写命令应要求精确目标、显式确认，并由领域服务写审计记录。

## SPI 数量与冲突规则

| SPI | 有效数量 | 限定符 | 排序 | 冲突行为 |
| --- | --- | --- | --- | --- |
| `AgentFactory` | Profile 中恰好 1 个 | 无 | 不适用 | 同作用域重复单例启动失败 |
| `LlmClientFactory` | Profile 中恰好 1 个 | 无 | 不适用 | 同作用域重复单例启动失败 |
| `LlmClient` Provider | 1..N | Provider 配置名 | 由明确选择的限定符决定 | 同作用域同限定符启动失败 |
| `PromptContributor` | 0..N | 注册限定符仅用于服务定位 | `order`、`id` 升序 | 重复贡献者 ID 启动失败 |
| `ToolContributor` | 0..N | 注册限定符仅用于服务定位 | `order`、`id` 升序 | 重复贡献者 ID或工具名启动失败 |

工具贡献者在 Agent 创建时收到 `ToolContributor.Context`，每次必须返回新的具体工具对象。`AgentToolRegistryFactory` 为每个 Agent Scope 创建并拥有独立工具注册表，Agent 关闭时释放；不得把 Profile 级工具对象复制到多个 Agent。MCP 等 Profile 级连接可以共享底层连接，但必须通过每 Agent 独立的代理工具发布。

每个 `ToolContributor` 必须通过 `requestedPermissions()` 显式声明所需的 READ/WRITE/COMMAND 类别。创建 Agent 工具集合时会同时校验实际工具类别没有超出声明，并应用 `PluginPermissionPolicy` 中宿主、用户和项目三方上限的交集；任一上限拒绝都会阻止该工具进入 Agent。此静态上限之后，每次执行仍必须经过 `PermissionChecker` 的路径沙箱、危险命令、规则文件和用户确认。
| `CommandContributor` | 0..N | 注册限定符仅用于服务定位 | `order`、`id` 升序 | 重复贡献者 ID、命令名或别名启动失败 |
| `McpConnector` | 关闭 MCP 时 0 个，启用时 1 个 | 无 | 不适用 | 同作用域重复单例启动失败 |
| `SessionFactory` | Profile 中恰好 1 个 | Session ID | 不适用 | 同一 Session ID 返回同一打开日志；关闭幂等 |

服务只向子作用域可见；Global 不能解析 Profile/Agent 服务，Profile 不能解析 Agent 服务。同一限定符允许更窄作用域覆盖父作用域，但不能反向污染父作用域。
