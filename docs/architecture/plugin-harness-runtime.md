# Plugin Harness runtime

## 重构结果

旧架构由 TUI 和 Agent 手工构造具体组件；新架构保留兼容适配器，同时用 Plugin Runtime 管理生命周期，用 scoped Provider 组合能力，并以 SessionEvent 作为可恢复事实源。

```mermaid
flowchart LR
  subgraph Before["重构前：集中式拼装"]
    T1["TUI.initializeProvider"] --> A1["Agent"]
    T1 --> R1["ToolRegistry"]
    A1 --> C1["具体 LLM / Memory / Compactor"]
    A1 --> E1["StreamingExecutor"]
  end
  subgraph After["重构后：Plugin Harness"]
    PM["PluginManager"] --> SC["global / profile / agent Scope"]
    SC --> CAP["LLM · Prompt · Memory · Compaction Providers"]
    SC --> TR["ToolRuntime Pipeline"]
    SC --> SA["SubAgentProvider"]
    SC --> SK["SkillProvider / SkillExecutor"]
    SK --> EV["Skill Evolution Plugins"]
    TR --> LOG["SessionEventLog"]
    CAP --> LOG
    SA --> LOG
    LOG --> PROJ["Recovery / History / Telemetry Projections"]
  end
```

## 主调用链

```text
用户输入
 -> Agent Profile + agent scope
 -> PromptAssembly（稳定 section 顺序与预算）
 -> LlmProvider.stream（统一 StreamEvent）
 -> ToolRuntime（parse -> pre -> guard -> around -> body -> post -> finalizer -> observer）
 -> SessionEventLog（append-only）
 -> 下一 Step 或 Turn 结束
```

Skill 调用：

```text
SkillProvider.load
 -> SkillExecutor
 -> inline: 当前 Agent scope + allowed_tools 交集
 -> fork: SubAgentProvider + 父权限单调收窄
 -> skill/invoked 事件（name/version/mode/source/body）
```

Evolution 调用：

```text
ended SessionEvent
 -> opt-out/lossy gate
 -> recursive redaction
 -> half-open TrajectoryAtom ranges
 -> active Skill reuse / baby candidate
 -> synthesis evidence validation
 -> immutable version
 -> explicit review
 -> atomic materialization
 -> optional stable canary + objective decision
```

## 关键权衡

- 插件来自受信任 classpath，不实现远程下载执行。
- Java 内原生实现演进闭环，不引入 Python xskill 常驻依赖。
- 版本采用内容寻址目录和 append-only 审计，而不是每个 Skill 嵌套 Git。
- Worktree 只提供隔离和冲突检测，不承诺自动解决语义冲突。
- 自动演进默认关闭；LLM Judge 可选且不能单独决定晋升。

## 动态能力运行时

`PluginManager` 兼容保留旧的批量启动入口，但首次装载和运行时变更都提交到同一个
`DynamicPluginManager`。后者同时实现 Profile 级 `PluginCatalog` 和能力协调器：插件通过
稳定 Java 接口、限定名、版本和作用域声明能力提供与需求，协调器根据不可变快照建立绑定，
按消费者到提供者的反向依赖顺序执行静默、停用和重新激活。

```text
内置插件 / ServiceLoader / 受信实例
             -> PluginCatalog
             -> CapabilityCoordinator
             -> CapabilityRegistry(global -> profile -> agent)
             -> Agent / Tool / Memory / Skill 消费者
```

动态消费者用 `CapabilityRef` 获取带提供者代次的租约。进入静默期后不再发放新租约，
等待在途调用在有界期限内释放；能力可能长时间运行时，可按能力键声明
`CapabilityCancellationStrategy` 接收超时取消通知。持有租约的线程不能同步等待自身提供者摘除。
动态挂载替换的是受信任实例和服务注册，不是 Java 类定义，也不包含远程 JAR 下载或执行。

生产组合根的插件编号、作用域、能力声明、绑定和长期持有服务审计由
[`dynamicPluginRuntimeInventory`](../../build.gradle.kts) 任务生成，当前结果见
[`dynamic-plugin-runtime-inventory.md`](./dynamic-plugin-runtime-inventory.md)。
清单同时记录每次激活实际注册的接口键和通过 `PluginContext` 发起的服务查询；审计只包含
接口名、限定名和查询方式，不包含实例、配置、路径或用户内容。`ServiceRegistry` 的写方法为
包内接口，插件不能跳过暂存层直接写入活动注册表。
