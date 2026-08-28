# 当前生产调用链

状态：迁移中事实快照  
记录日期：2026-08-17  
对照基线：`docs/architecture/current-runtime.md` 保留迁移前 M0 行为，不在本文覆盖。

## 启动与唯一组合根

```text
CodePilot.main
 -> ConfigLoader（Provider、MCP、Hook）
 -> CodePilotModel（注入 ProfileRuntimeLauncher）
 -> 用户选择 Provider
 -> ProfileRuntimeLauncher.Request（只描述启动输入）
 -> RuntimeBootstrap.startProfile
    -> ConfigSnapshotLoader（插件与 Skill Evolution 快照）
    -> Global ServiceScope
    -> Profile ServiceScope
    -> PluginManager 依赖校验、拓扑挂载、失败回滚
    -> Configuration / Memory / Session / Permission / Hook / LLM
    -> CoreTools + Task / Team / Worktree / Subagent / ApplicationTools / MCP
    -> SkillCatalog / SkillExecution / AgentRuntime
    -> Telemetry / SkillActivation / DistillationCoordinator / Admin Commands
 -> ProfileApplicationRuntime
```

`RuntimeBootstrap.startProfile()` 是唯一生产组合根。`CodePilot.main` 只注入其方法引用，TUI 不直接依赖 Bootstrap 或配置加载实现。插件禁用、缺失依赖、循环、版本约束和作用域越界均在返回运行时前失败；失败路径关闭已经挂载的插件。

## 创建与运行会话

```text
CodePilotModel.initializeProvider
 -> ProfileApplicationRuntime.openSession(sessionId, recover=false)
 -> SessionPlugin / SessionFactory
 -> JsonlSessionStore + EventPublishingSessionEventLog
 -> session/started + context/injected
 -> ProfileApplicationRuntime.createAgent(sessionId)
 -> AgentFactory.Request(Agent Scope, sessionId)
 -> AgentToolRegistryFactory.create(Agent Scope)
 -> 每 Agent 独立 ToolRegistry 和具体工具对象
 -> Agent 绑定已打开 SessionEventRecorder
 -> Agent.run(ConversationManager)
 -> LLM stream -> ToolRuntime -> SessionEvent -> 展示事件队列
```

MCP Client、记忆和任务数据属于 Profile；MCP 工具通过每 Agent 独立代理发布。Agent 关闭先取消并等待循环，再释放自己的工具集合。

## Session 结束与关闭

```text
正常 / 取消 / 超时 / 异常
 -> SessionEventRecorder.sessionEnded(reason)
 -> 持久化唯一 session/ended（含规范 status）
 -> EventPublishingSessionEventLog 发布 SessionEnded
 -> DistillationCoordinator 资格判断和幂等任务意图
 -> Background Worker 异步领取持久化任务
 -> BackgroundTaskScope 中断并限时等待 TUI 辅助任务
 -> SessionFactory.close(sessionId) flush + close
 -> ProfileRuntime.close
    -> 关闭已创建 Agent
    -> PluginManager 逆序卸载并聚合异常
```

Evolution 关闭时不等待完整蒸馏；关闭配置下不启动 Worker、不创建任务、候选或版本。

## Skill Evolution 创建位置与配置来源

- 唯一业务配置来自 `ConfigSnapshotLoader` 生成的不可变 `ConfigSnapshot`；配置定位和加载发生在组合根内，TUI 只提交启动请求。
- `RuntimeBootstrap.startProfile()` 在 Profile 隔离目录创建 `DistillationJobStore`、`AtomStore`、`CandidateStore`、`SkillVersionStore`、评价、审核、安装和治理组件。
- `ConfigurationPlugin` 注册同一快照，运行时和状态命令使用同一来源及指纹。
- `DistillationCoordinatorPlugin` 根据 `enabled/autoGenerate/autoCanary` 决定 Worker 和后续生成、灰度行为。
- 默认值只用于缺省配置对象的安全关闭语义，不在 TUI 覆盖已经加载的外部业务配置。

## LegacyComponentsPlugin 状态

生产源码不存在 `LegacyComponentsPlugin`。测试夹具位于 `src/test/java/com/codepilot/runtime/plugin/builtin/LegacyComponentsPlugin.java`，只注册传入的工具注册表、权限检查器和 Hook 引擎；消费者仅为 `PluginManagerTest` 的迁移/卸载契约测试。生产发现列表、ServiceLoader 资源和组合根均不引用该夹具。

Headless 评测入口同样通过 `RuntimeBootstrap.startProfile()` 创建 Profile、Session、Agent、权限与工具资源；评测结束由运行时逆序关闭。入口层扫描禁止直接创建这些核心对象。

## TUI 剩余具体依赖

当前 TUI 已不直接构造 LLM、Agent、工具注册表、权限检查器、MCP、记忆 Provider、Skill Provider 或 Evolution 服务，也不直接调用 Bootstrap 或加载运行时配置，但仍直接持有部分运行对象用于交互：

- `Agent`：运行、取消、恢复 Skill、压缩上下文和 Profile 展示；
- `ToolRegistry`、`PermissionChecker`、`HookEngine`：状态栏、Plan 模式和展示逻辑；
- `MemoryProvider`、`LlmClient`：记忆预取与提取；
- `SessionEventRecorder`：展示层仍直接写部分会话事件；
- `SubAgentTaskManager`、`AgentTool`：通知和 fork Skill 交互。

这些字段是 `CodePilotModel` 尚未达到“只依赖 ApplicationRuntime 与展示 DTO”的直接证据。退出条件是会话运行、事件映射、权限应答、记忆、Skill、恢复和状态查询全部进入运行时门面，并由架构测试禁止上述 import/字段。

## 离线 Fixture

`docs/demo/session-fixtures/` 提供成功、失败、取消和假敏感数据四类规范 JSONL。它们用于可重复的投影、资格、脱敏和恢复测试输入，不依赖真实 Provider、网络或密钥。
