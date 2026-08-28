# CodePilot 插件化 Harness 与自演进 Skill 系统任务拆解

状态：Draft 0.1  
关联规格：[`spec.md`](./spec.md)

## 1. 使用规则

- `[ ]` 未开始，`[x]` 已完成。
- 只有实现、相关测试、文档和验证证据全部完成后，才能勾选任务。
- 每个里程碑结束时必须保持项目可构建、可运行。
- 发现需要扩大范围时，先修改 `spec.md`，再增加任务。
- 不允许通过删除测试、降低断言、吞掉异常或关闭安全检查来完成任务。
- 每个里程碑的最后一项是 Gate；Gate 未通过，不进入下一里程碑。

## 2. 里程碑总览

| 里程碑 | 目标 | 前置依赖 |
|---|---|---|
| M0 | 建立基线和兼容性证据 | 无 |
| M1 | 轻量插件运行时 | M0 |
| M2 | SessionEvent 事件溯源 | M1 |
| M3 | 统一 Tool Pipeline | M1、M2 |
| M4 | Capability 和 Prompt 组装 | M2、M3 |
| M5 | Scope、Profile 与 SubAgent Provider | M1-M4 |
| M6 | Skill 主链收敛 | M3-M5 |
| M7 | 轨迹 Atom 与候选聚类 | M2、M4、M6 |
| M8 | Skill 生成、版本和审核 | M7 |
| M9 | 灰度评价与自动决策 | M8 |
| M10 | 可观测性、安全和用户命令 | M1-M9 |
| M11 | 全量验收、基准与交付 | M0-M10 |

## 3. M0：基线与变更护栏

### M0.1 当前行为清单

- [x] 记录 Java 主程序启动、配置加载和 Provider 初始化路径。
- [x] 记录 `Agent.agentLoop()` 当前 Turn/Iteration/Tool 执行语义。
- [x] 记录 `StreamingExecutor` 的并发、超时、权限、Hook 和截断顺序。
- [x] 记录 Session、Compaction、Memory、Skill、SubAgent、Team 和 Worktree 当前调用链。
- [x] 标记当前设计类但未接入主链的能力，特别是 `SkillExecutor`。
- [x] 输出 `docs/architecture/current-runtime.md`，区分已实现行为、测试覆盖和已知缺口。

### M0.2 基线测试

- [x] 执行当前 `gradlew.bat test` 并保存未修改基线结果。
- [x] 执行 `gradlew.bat shadowJar` 并记录产物。
- [x] 执行现有 Java 性能基准并保存环境和报告。
- [x] 执行现有 Team/Worktree 基准并保存环境和报告。
- [x] 为普通问答、单工具、多工具、权限拒绝、压缩、取消、SubAgent 建立最小行为测试或 fixture。

### M0 Gate

- [x] 基线失败已分类为已有问题或本轮阻断问题，没有把已有失败误报为本次回归。
- [x] 当前行为文档和测试证据可以用于后续逐阶段对比。

M0 证据：[`docs/architecture/current-runtime.md`](../../architecture/current-runtime.md)、
`AgentLoopCharacterizationTest`、`SubAgentTaskManagerCharacterizationTest`、
Java/Team benchmark 报告，以及 `test shadowJar --rerun-tasks` 成功记录。

## 4. M1：轻量插件运行时

### M1.1 核心类型

- [x] 新建 `com.codepilot.runtime.plugin.CodePilotPlugin`。
- [x] 新建 `PluginDescriptor`，包含 id、version、requires、optional、scopeSupport、configType。
- [x] 新建幂等 `Registration` 和组合 `CompositeRegistration`。
- [x] 新建 `PluginContext`，提供服务、事件和作用域注册入口。
- [x] 新建 `PluginState` 生命周期枚举。

### M1.2 服务容器

- [x] 实现按接口类型注册的单例服务表。
- [x] 实现按接口类型和名称注册的多 Provider 表。
- [x] 重复单例、重复名称和类型不匹配时明确失败。
- [x] 所有 register 操作返回精确注销句柄。
- [x] 注销后删除空 Scope Layer，不影响其他注册。
- [x] 服务读取不隐式创建空注册层。

### M1.3 插件管理器

- [x] 实现内置插件列表加载。
- [x] 实现受信任 `ServiceLoader` 插件发现。
- [x] 构建依赖图并检测缺失依赖和循环依赖。
- [x] 按依赖拓扑挂载，按逆序卸载。
- [x] 挂载中途失败时回滚已经挂载的插件。
- [x] Runtime 关闭时等待插件释放后台任务。
- [x] 记录插件状态和失败原因，不吞异常。

### M1.4 测试

- [x] 测试正常依赖顺序。
- [x] 测试缺失依赖、循环依赖、重复服务。
- [x] 测试中途失败逆序回滚。
- [x] 测试 Registration 多次关闭幂等。
- [x] 测试插件卸载后服务、工具、监听器不可见。
- [x] 测试并发关闭不会重复释放资源。

### M1 Gate

- [x] 现有组件能通过适配插件挂载，但用户行为尚未改变。
- [x] `gradlew.bat test` 和 `shadowJar` 通过。

M1 证据：`com.codepilot.runtime.plugin`、`LegacyComponentsPlugin`、
`ServiceRegistryTest`、`RegistrationTest`、`PluginManagerTest`，以及
`test shadowJar` BUILD SUCCESSFUL（33s）。

## 5. M2：SessionEvent 事件溯源

### M2.1 事件模型

- [x] 定义 `SessionEvent` sealed interface 和 v1 envelope。
- [x] 定义稳定 EventType 字符串，不使用 Java 类名持久化。
- [x] 实现 session/turn/step/request/message/tool/skill/compaction/subagent/usage 事件记录。
- [x] 实现 `ignorable` 规则和未知必需事件拒绝恢复。
- [x] 校验 seq 连续、sessionId 一致、time 合法、data 可 JSON 序列化。
- [x] 建立 `SessionHeader`，记录 format version、cwd、创建时间、父会话和 seed 边界。

### M2.2 Event Log 与 Store

- [x] 实现内存 `SessionEventLog`。
- [x] 实现 `.events.jsonl` 的 `JsonlSessionStore`。
- [x] append 在内存中提交后异步/缓冲持久化，明确 flush 语义。
- [x] 实现 crash 尾部半行容错，不跳过中间损坏事件。
- [x] 实现关闭、Turn checkpoint 和显式 flush。
- [x] 文件写入错误返回明确状态并进入可观测事件。

### M2.3 Projection

- [x] 实现 `ModelHistoryProjection`。
- [x] 实现 `RequestHeaderProjection`。
- [x] 实现 `TranscriptProjection`。
- [x] 实现 `RecoveryProjection` 初版。
- [x] 实现 `TelemetryProjection` 初版。
- [x] 保证 tool/call 和 tool/result 配对、顺序和 callId 不丢失。

### M2.4 旧格式兼容

- [x] 实现 `LegacySessionAdapter` 读取旧 `role/content/ts` JSONL。
- [x] 旧日志转换结果标记 `lossy=true`。
- [x] 旧日志不伪造工具调用、Skill、Token 或请求 Header。
- [x] Session 列表同时识别旧 `.jsonl` 和新 `.events.jsonl`，避免重复 ID。
- [x] 新会话只写新格式，不长期双写。

### M2.5 接入 Agent/TUI

- [x] 新建会话时写入 header 和 `session/started`。
- [x] 用户输入、assistant stream/message、tool call/result、usage 写入事件日志。
- [x] 动态指令、Memory、Skill、Plan、MCP 和注入上下文可在 request/header 或事件中重建。
- [x] Resume 使用 Projection 重建，不直接拼接简化文本。
- [x] TUI 改为消费 TranscriptProjection 或等价事件视图。

### M2.6 测试

- [x] 事件序列、未知事件和 JSON 边界单元测试。
- [x] 含 ToolCall/ToolResult 的多 Step Turn 回放测试。
- [x] 原运行请求与恢复后请求等价测试。
- [x] 压缩前后表面重建测试。
- [x] 旧日志读取和 lossy 标记测试。
- [x] 中间损坏日志 fail-loud 测试。

### M2 Gate

- [x] “模型可见即已记录”不变量有自动化测试。
- [x] 新会话完全由 SessionEvent 恢复；旧会话仍可只读恢复。
- [x] `gradlew.bat test` 和 `shadowJar` 通过。

M2 证据：`com.codepilot.session.event` 及 Projection、
`SessionEventLogTest`、`SessionProjectionTest`、`LegacySessionAdapterTest`、
`AgentSessionEventIntegrationTest`；119 tests、0 failures，`test shadowJar --rerun-tasks`
BUILD SUCCESSFUL（40s）。

## 6. M3：统一 Tool Pipeline

### M3.1 核心类型

- [x] 定义 `ToolExecution`、`ToolExecutionResult`、`ToolExecutionId`。
- [x] 定义 `PreToolDecision`：ALLOW、DENY、ASK。
- [x] 定义 `PreToolInterceptor`、`ToolGuard`、`AroundToolInterceptor`、`PostToolInterceptor`。
- [x] 定义单一 `CancellationToken` 传播规则。
- [x] Tool 参数只解析/校验一次，执行阶段使用不可变快照。

### M3.2 Registry 与 Scope

- [x] `ToolRegistry.register()` 返回 Registration。
- [x] 支持 global/profile/agent 三层 Tool Layer。
- [x] 支持 allow/deny restriction，并对继承工具取交集。
- [x] Agent 私有工具在自身 Scope 可见并免受全局名称冲突污染。
- [x] Schema 可见性和真实执行使用同一个 resolved definition。
- [x] 延迟 ToolSearch 发现状态按 Agent Scope 管理，不再全局串扰。

### M3.3 迁移现有执行逻辑

- [x] HookEngine 迁移为 Pre/Post Interceptor。
- [x] PermissionChecker 迁移为 Policy/Guard。
- [x] ASK 没有交互 Provider 时拒绝，不默认放行。
- [x] Timeout、Retry、Trace、Metrics 迁移为 Around Interceptor。
- [x] 结果规范化和 10,000 字符限制迁移为 Post/Finalizer。
- [x] ReadFile 恢复快照迁移为 Observer。
- [x] 保留只读工具有界并发、写/命令工具串行策略。
- [x] 所有工具结果最终写入不可变 Live 结果事件和 Durable SessionEvent。

### M3.4 安全不变量

- [x] Guard 只能拒绝，不能把已有拒绝改成允许。
- [x] Skill allowlist 不仅隐藏 Schema，也阻止直接执行未允许工具。
- [x] 父 CancellationToken 无法被 Around Interceptor 脱离。
- [x] 超时/取消/未知工具都产生一一对应的 ToolResult。
- [x] Tool body 抛异常也进入 Post Interceptor 和审计链路。

### M3.5 测试

- [x] 验证 Pipeline 阶段顺序。
- [x] 验证 allow/deny/ask 和 Guard 单调性。
- [x] 验证 Scope 可见性与执行权限一致。
- [x] 验证超时、取消、异常、结果替换和指标。
- [x] 验证并行结果保持输入顺序且每个调用有结果。
- [x] 验证插件注销后 Pipeline 不再调用对应 Interceptor。

### M3 Gate

- [x] `StreamingExecutor` 不再硬编码 Hook 和 Permission 的具体类型。
- [x] 所有模型发起的工具调用只能经过 ToolRuntime 统一入口。
- [x] 现有工具行为和性能基线无未解释倒退。

M3 证据：`com.codepilot.tool.runtime`、Scope-aware `ToolRegistry`、
`ToolRegistryScopeTest`、`ToolRuntimeTest`、`StreamingExecutorReliabilityTest`、
`AgentSessionEventIntegrationTest`；128 tests、0 failures，`test shadowJar`
BUILD SUCCESSFUL（27s）。Java benchmark 保持结果完整率和预期分类准确率 100%，
20 个只读工具 P50 为 185.84 ms、6.67x 加速，报告见
[`docs/benchmarks/java-performance-report.md`](../../benchmarks/java-performance-report.md)。

## 7. M4：Capability 与 Prompt 组装

### M4.1 LLM Provider

- [x] 定义 `LlmProvider` 和命名 Provider Registry。
- [x] 适配 AnthropicClient。
- [x] 适配 OpenAiClient/OpenAI Compatible 路径。
- [x] 暴露模型能力、Context Window 和 Token Usage。
- [x] 路由失败、能力不支持和配置错误 fail-loud。

### M4.2 PromptAssembly

- [x] 定义有稳定 ID、顺序和预算的 `PromptSection`。
- [x] 定义 `ContextContributor`。
- [x] 迁移项目指令、长期 Memory、相关 Recall、Plan、MCP、Skill、Deferred Tools。
- [x] 解决当前可能重复注入 Memory 的路径。
- [x] 最终 system/context/tool schemas 写入 `request/header`。
- [x] Contributor 失败策略明确：必需项失败中断，可选项失败记录并跳过。

### M4.3 Compaction Provider

- [x] 定义 `CompactionProvider` 接口。
- [x] 用适配器包装现有 ContextCompactor。
- [x] 记录 started/summary/ended 和替换来源事件。
- [x] 保留真实 UsageAnchor、输出预留和安全边界策略。
- [x] 压缩范围校验 ToolCall/ToolResult 配对。
- [x] 压缩失败不伪造成功 boundary。

### M4.4 Memory Provider

- [x] 定义 MemoryProvider 接口并适配现有 MemoryManager/MemoryRecall。
- [x] 明确长期 Memory 与相关 Recall 是独立 Contributor。
- [x] 保持超时降级但记录原因，不污染主 Agent 状态。
- [x] Memory 事件不泄露敏感原始内容到 Telemetry。

### M4 Gate

- [x] `Agent` 只依赖能力接口，不直接调用具体 Memory/Compaction 类。
- [x] 一次请求的最终 Prompt 和 Tool Schema 可从 request/header 重建。
- [x] 现有上下文预算相关测试通过。

M4 证据：`com.codepilot.llm.provider`、`com.codepilot.prompt.assembly`、
`CompactionProvider`/`ContextCompactorProvider`、`MemoryProvider`/`LegacyMemoryProvider`；
`LlmProviderRegistryTest`、`PromptAssemblyTest`、`PromptContextInjectionTest`、
`LegacyMemoryProviderTest`、`AgentSessionEventIntegrationTest`、`ContextCompactorTest`；
137 tests、0 failures，`test shadowJar` BUILD SUCCESSFUL（27s）。

## 8. M5：Scope、Profile 与 SubAgent Provider

### M5.1 Profile

- [x] 定义 `AgentProfile` 配置模型。
- [x] 实现 `coding`、`plan`、`review`、`safe`、`evaluation` 初始 Profile。
- [x] 配置值类型化校验，未知插件、Provider 和字段明确失败。
- [x] 实现 `/plugins`、`/profile` 只读状态命令。

### M5.2 Agent Scope

- [x] 每个 Agent 创建独立 Scope。
- [x] Scope 注销释放私有工具、ContextContributor、监听器和后台任务。
- [x] 子 Agent 默认继承父 Profile 和权限限制。
- [x] 子 Scope 不能扩大父 Scope 工具权限。
- [x] Agent 结束后没有可达的 Scope Layer 和线程泄漏。

### M5.3 SubAgent Provider

- [x] 定义 Provider、Capability Descriptor、StartRequest、Result 和 Handle。
- [x] 适配同步 in-process 模式。
- [x] 适配 background 模式。
- [x] 适配 fork 模式。
- [x] 适配 team 模式。
- [x] 适配 worktree 隔离模式。
- [x] 统一深度、工具过滤、Persona、结构化输出和 continuation 能力检查。
- [x] 不支持能力在启动前返回 typed error。
- [x] 取消信号贯穿创建前、运行中和清理阶段。

### M5.4 测试

- [x] Profile 组合和覆盖测试。
- [x] plan/review Profile 不可写测试。
- [x] 子 Agent 工具限制和注销测试。
- [x] Worktree 创建失败、冲突、取消和保留恢复现场测试。
- [x] SubAgent Provider capability fail-loud 测试。

### M5 Gate

- [x] 现有 SubAgent/Team/Worktree 行为通过统一 Provider 入口。
- [x] Agent Loop 不包含各 SubAgent 模式的具体分支实现。

M5 证据：`com.codepilot.agent.profile`、`com.codepilot.subagent.provider`、
Agent 独立 profile/agent Scope、Scope-aware `ToolFilter` 和统一 `AgentTool` Provider 入口；
`AgentProfileTest`、`AgentProfileScopeIntegrationTest`、`ToolFilterScopeTest`、
`SubAgentProviderTest`、`SubAgentTaskManagerCharacterizationTest`、
`WorktreeConflictDetectorTest`、`AgentWorktreeFailureTest`、`AgentToolWorktreeTest`。
147 tests、0 failures，`test shadowJar` BUILD SUCCESSFUL（29s）。

## 9. M6：Skill 主链收敛

### M6.1 Skill Provider

- [x] 定义 SkillProvider、SkillDescriptor、SkillVersionRef。
- [x] 适配现有 `.codepilot/skills` 文件系统加载。
- [x] 使用 `SkillCatalog.loadCatalog(workDir)` 合并 builtin/user/project 层级。
- [x] 保留按需读取和热刷新语义。
- [x] 规范 SKILL.md frontmatter 校验并对错误 fail-loud/隔离。

### M6.2 Skill 执行

- [x] 所有 Skill 命令改为调用 `SkillExecutor`，不直接拼 Prompt。
- [x] inline 模式通过 ContextContributor/Agent Scope 激活。
- [x] fork 模式通过 SubAgentProvider 执行。
- [x] `$ARGUMENTS` 行为保留并覆盖测试。
- [x] `allowed_tools` 同时约束 Schema 可见性和执行权限。
- [x] `skill/invoked` 记录 name、version、mode、source 和允许工具。
- [x] Context compaction 后可从事件恢复已激活 Skill。

### M6.3 测试

- [x] builtin/user/project 优先级测试。
- [x] inline/fork 和参数替换测试。
- [x] Skill 声明未知工具时失败测试。
- [x] Skill 不能扩大 Profile 权限测试。
- [x] Skill 热更新和版本固定测试。

### M6 Gate

- [x] `SkillExecutor` 已进入真实主链。
- [x] Skill 加载、执行、记录、权限和恢复使用统一接口。

M6 证据：`SkillProvider`/`FileSystemSkillProvider`、版本摘要和隔离式 frontmatter
校验、TUI Skill 命令统一调用 `SkillExecutor`、Agent SkillHost 与 SubAgentProvider fork；
`FileSystemSkillProviderTest`、`SkillExecutorTest`、`AgentSkillIntegrationTest`、
`SubAgentProviderTest`、`SessionProjectionTest`。
155 tests、0 failures，`test shadowJar` BUILD SUCCESSFUL（12s）。

## 10. M7：轨迹 Atom 与候选聚类

### M7.1 Evolution 配置与运行状态

- [x] 定义 `SkillEvolutionConfig` 并校验所有阈值。
- [x] 默认 `enabled=false`、`autoGenerate=false`、`autoCanary=false`。
- [x] 定义作业状态和重试状态机。
- [x] Evolution Worker 使用 Runtime 管理的后台任务和 Registration。

### M7.2 Trajectory Source 与脱敏

- [x] 从 SessionEventLog 选择已结束且可蒸馏的 Turn/Session。
- [x] 排除 lossy 旧会话默认自动蒸馏，除非显式允许。
- [x] 实现 Token、私钥、密码和环境变量凭证脱敏。
- [x] 记录脱敏规则版本和命中计数，不记录秘密。
- [x] 支持项目/用户选择不参与蒸馏。

### M7.3 Atomizer

- [x] 定义 TrajectoryAtom 和 AtomStore。
- [x] 实现基于 seq 的连续区间校验。
- [x] 实现 fake LLM 可测试的 Atomizer Provider。
- [x] 实现真实 LLM Atomizer Provider。
- [x] 同一意图追问不切分，意图变化切分。
- [x] 不因 Tool 切换、重试或内部修正单独切分。
- [x] 失败进入 error/retry，不生成静默 fallback。

### M7.4 Clusterer 与 Candidate Store

- [x] 定义 SkillContribution 和 SkillCandidate。
- [x] 实现候选 JSONL/manifest 持久化。
- [x] 构建 Skill 名称、描述、状态的有预算目录。
- [x] 复用已有 Skill 优先于新建 baby。
- [x] 默认新 Skill 单 Atom 分数门槛 7。
- [x] 默认候选累计晋升阈值 10。
- [x] 记录路由候选、最终选择、分数和理由。
- [x] 重复处理同一 Atom 幂等，不重复累计。

### M7.5 测试

- [x] 单意图、多意图、追问、撤销、工具噪声 Atom 测试。
- [x] 连续无重叠和 EOF 覆盖测试。
- [x] 聚类复用、新建门槛、近义 baby 合并测试。
- [x] 重试和幂等测试。
- [x] 敏感轨迹脱敏测试。

### M7 Gate

- [x] 一个真实新会话可以稳定产出可追溯 Atom 和 Candidate。
- [x] 关闭 Evolution 后不启动 Worker、不写相关状态。

证据（2026-08-15）：`EvolutionPipelineTest` 覆盖规范会话到脱敏 Atom/Candidate 及关闭零写入；Evolution 专项测试与 `gradlew.bat test shadowJar` 均通过。

## 11. M8：Skill 生成、版本与审核

### M8.1 Synthesizer

- [x] 定义 SkillSynthesizer Provider。
- [x] 只读取候选引用的事件范围和当前版本。
- [x] 输出 SKILL.md、可选 references/scripts 和 manifest。
- [x] 校验 name、description、allowed_tools、mode 和最大大小。
- [x] 检查事实步骤有 sourceEventSeqs 来源。
- [x] 禁止把未验证命令或结果写成已完成事实。
- [x] 生成脚本只写文件，不自动执行。

### M8.2 Version Store

- [x] 实现内容规范化和 version-id 摘要。
- [x] 实现不可变 versions 目录。
- [x] 实现 main/staging/baby/pinned/disabled manifest。
- [x] 实现 decisions.jsonl 和 evaluations.jsonl。
- [x] 实现并发写锁和崩溃恢复。
- [x] 实现 Windows 下安全物化和失败保留旧版本。

### M8.3 人工审核

- [x] 实现候选列表和状态查询。
- [x] 实现 main/candidate/staging diff。
- [x] 实现 promote/reject/pin/disable/history。
- [x] 写操作要求明确目标版本和确认。
- [x] 人工决定写入不可变审计记录。

### M8.4 安装与热加载

- [x] `SkillInstallationPlugin` 将激活版本物化到 `.codepilot/skills`。
- [x] 安装失败不破坏当前有效版本。
- [x] SkillProvider 能在新会话或显式 reload 后发现版本。
- [x] 物化目录不包含运行时 candidates/evaluation 私有数据。

### M8.5 测试

- [x] 相同内容产生相同 version-id。
- [x] 版本不可原地修改测试。
- [x] 原子安装、失败回滚和 Windows 文件占用测试。
- [x] 审核命令权限和确认测试。
- [x] 候选激活后新会话真实加载测试。

### M8 Gate

- [x] 完成“轨迹 -> 候选 -> 审核 -> 激活 -> 新会话复用”端到端演示。
- [x] 默认仍不自动晋升。

证据（2026-08-15）：`EvolutionReviewActivationE2ETest` 完整覆盖蒸馏、候选、审核、安装与新会话执行；M8 专项测试及 `gradlew.bat test shadowJar` 通过。

## 12. M9：灰度评价与自动决策

### M9.1 Canary Router

- [x] 实现 sessionId + skillName + stagingVersion 稳定哈希分流。
- [x] 默认 probability 0.2，可配置并校验 0-1。
- [x] 同一会话固定版本。
- [x] pinned/disabled/manual override 优先于自动路由。
- [x] staging 不存在时始终 main。

### M9.2 Evaluation

- [x] 从 SessionEvent 聚合客观 OutcomeSignals。
- [x] 实现工具错误、超时、取消、重复、Token、耗时和验证结果指标。
- [x] 实现用户明确纠正/否定信号的保守解析。
- [x] 实现可选 LLM Judge Provider 和脱敏输入。
- [x] 评分公式和权重配置化并写入评价记录。
- [x] 严重安全失败作为 staging 晋升硬阻断。

### M9.3 决策

- [x] main/staging 两侧分别达到最小有效样本才判断。
- [x] staging 综合分不低于 main 且无安全阻断才晋升。
- [x] 不满足则 reject；超期不足则 timeout，不默认晋升。
- [x] 决策幂等并包含输入样本/权重/版本摘要。
- [x] 自动决策可全局暂停。
- [x] 提供人工回滚和覆盖入口。

### M9.4 测试

- [x] 稳定分流和边界概率测试。
- [x] 样本不足、平分、低分、安全阻断、超时测试。
- [x] 重复评价幂等测试。
- [x] 人工 pin/disable/reject 覆盖测试。
- [x] main/staging 来源版本归因测试。

### M9 Gate

- [x] fake 流量完成一次 promote 和一次 reject 的确定性端到端测试。
- [x] 自动灰度关闭时无隐式分流和决策。

证据（2026-08-15）：Canary 路由、Outcome 聚合、脱敏 Judge、评价幂等和决策专项测试通过；`CanaryDecisionEngineTest` 确定性覆盖 promote/reject/timeout/安全阻断，`gradlew.bat test shadowJar` 通过。

## 13. M10：可观测性、安全和用户交互

### M10.1 Telemetry

- [x] 实现插件、Turn/Step、LLM、Tool、Session、Evolution、Canary 指标。
- [x] Telemetry 只消费事件，不在 Agent Loop 加专用业务分支。
- [x] 日志含 traceId/sessionId/turn/step/callId，但不含秘密。
- [x] 增加 `/evolution-status` 和必要错误诊断。

### M10.2 安全

- [x] 插件只允许受信任 classpath 和 ServiceLoader 来源。
- [x] 配置和事件日志进行凭证扫描。
- [x] 生成 Skill 的工具限制不扩张测试。
- [x] 生成 scripts 不自动运行测试。
- [x] 路径规范化阻止版本存储和物化目录逃逸。
- [x] 并发/崩溃不会留下被误认为完成的 Skill 版本。
- [x] Hook 命令执行风险在文档和权限链中明确。

### M10.3 CLI/TUI

- [x] `/plugins`
- [x] `/profile`
- [x] `/skill-review`
- [x] `/skill-diff`
- [x] `/skill-promote`
- [x] `/skill-reject`
- [x] `/skill-pin`
- [x] `/skill-disable`
- [x] `/skill-history`
- [x] `/evolution-status`
- [x] 所有写命令确认目标和结果。

### M10 Gate

- [x] 敏感信息扫描无命中，或每个命中有确认的非秘密解释。
- [x] 错误能够定位到插件、Provider、事件 seq 或 Skill 版本。

证据（2026-08-15）：186 tests、0 failure/0 skipped，`test shadowJar` 通过；扫描命中仅为脱敏测试 fixture、README 占位符及 eval 第三方测试字段，无真实凭证。Hook 边界见 `docs/security-boundaries.md`。

## 14. M11：最终验收与交付

### M11.1 全量验证

- [x] 执行 `checklist.md` 全部项目。
- [x] 执行全量 Java 测试和构建。
- [x] 执行插件/Session/Tool/Evolution 专项测试。
- [x] 执行性能和 Team/Worktree 基准。
- [x] 执行 Windows 路径、文件占用和进程取消测试。

### M11.2 文档

- [x] 更新 README 项目架构和运行说明。
- [x] 增加插件开发指南。
- [x] 增加 SessionEvent 格式说明和迁移指南。
- [x] 增加 Tool Pipeline 扩展指南。
- [x] 增加 Skill Evolution 使用、安全和回滚指南。
- [x] 增加可复现演示步骤和预期输出。
- [x] 明确哪些是已实现、哪些是未来路线图。

### M11.3 交付证据

- [x] 保存测试命令、退出码和报告路径。
- [x] 保存新旧架构对比图。
- [x] 保存端到端演示事件日志和脱敏后的产物。
- [x] 保存性能变化及其环境、样本和限制。
- [x] 检查工作区没有意外生成物或秘密。

### M11 Gate

- [x] `tasks.md` 没有未解释的范围内任务。
- [x] `checklist.md` 全部通过。
- [x] 项目介绍和简历表述只包含可验证的已实现能力。

M11 证据（2026-08-15）：190 tests、0 failure/error/skipped，`test shadowJar` 与三项基准全部通过；验收环境、命令、哈希、敏感扫描解释及性能边界见 `docs/validation-report.md`。
