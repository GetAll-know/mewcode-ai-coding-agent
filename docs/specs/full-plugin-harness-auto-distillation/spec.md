# CodePilot 全插件化与 Skill 自动蒸馏 Spec

> 状态：Proposed  
> 阶段：Phase 2  
> 日期：2026-08-16  
> 基线：现有 PluginManager、ServiceRegistry、RuntimeEventBus 与 Skill Evolution 后端能力

## 1. 北极星

把 CodePilot 从“已经有插件框架，但核心对象仍由 TUI 手工组装”的状态，升级为真正由插件声明、发现、依赖解析和生命周期管理驱动的 Agent Harness；同时把已经存在的 Skill Evolution 能力接入主运行链，使一次高质量会话能够在安全、可追踪、可恢复的前提下自动沉淀为候选 Skill，并经过审核或灰度后投入使用。

这里的“一切皆插件”不是把每个 Java 类都改成插件，而是：**所有可替换的运行时能力、扩展点和生命周期单元都通过插件提供；领域对象和数据结构仍保持普通 Java 类。**

## 2. 为什么要做

当前项目已经具备插件内核和 Skill 自蒸馏的大部分底层组件，但两者尚未完全进入主链：

| 现状 | 问题 | 本阶段目标 |
| --- | --- | --- |
| 已有插件发现、依赖校验、拓扑挂载和逆序卸载 | TUI 仍直接创建 LLM、Agent、工具、权限、MCP、记忆等对象 | UI 只消费 `ApplicationRuntime`，不再承担依赖装配 |
| 已有 Global/Profile/Agent 服务作用域 | 部分能力没有通过统一作用域解析 | 所有运行时能力由明确作用域和契约提供 |
| 已有轨迹筛选、脱敏、原子化、合成、版本、审核、灰度和评估组件 | `SessionEnded` 没有自动形成持久化蒸馏任务 | 建立可恢复、幂等的自动蒸馏流水线 |
| 已有 Skill 安装插件和审核命令 | 自动生成、自动灰度配置在主链中被硬编码默认值覆盖 | 配置文件成为唯一业务开关来源 |
| 已有事件总线和遥测插件 | 缺少任务积压、失败重试、蒸馏产物和激活结果的统一观测 | 增加状态查询、指标、审计和失败恢复入口 |

## 3. 目标

### G1：建立最小稳定内核

内核只负责以下职责：

- 插件目录与受信发现；
- 插件依赖图校验和生命周期调度；
- 分层服务注册与解析；
- 运行时事件分发；
- 配置加载、校验和只读快照；
- 应用启动、关闭和故障回滚。

具体业务能力不得反向进入内核。

### G2：实现真正的插件化装配

LLM、Prompt、工具、权限、Hook、MCP、记忆、会话、任务、团队、工作树、子 Agent、Skill、Agent 创建和遥测都由插件提供。新增同类型实现时，应优先新增插件或贡献点，不修改 TUI 和主循环。

### G3：建立稳定的扩展契约

明确服务的类型、限定符、数量、顺序、作用域和生命周期。启动时对缺失服务、重复单例、循环依赖、作用域越界和错误配置快速失败，不把错误推迟到会话运行阶段。

### G4：接通 Skill 自动蒸馏主链

会话正常或异常结束后发布 `SessionEnded`。蒸馏协调器根据配置、会话质量、隐私策略和幂等键创建持久化任务，后台 Worker 完成筛选、脱敏、原子化、候选生成、合成校验和版本保存。

### G5：实现受控激活和持续反馈

自动蒸馏不等于自动上线。默认生成候选版本后进入人工审核；显式开启自动灰度时，也必须先通过安全门禁。灰度路由必须作用于真实 Skill 调用，并能根据评估结果推广、暂停或回滚。

### G6：可恢复、可审计、可解释

进程重启后可以恢复未完成任务；重复事件不会重复生成同一产物；每个 Skill 版本都能追溯到来源会话、流水线版本、模型、配置、审核者和激活记录。

## 4. 非目标

本阶段明确不做：

- 公网插件市场、在线下载和远程代码执行；
- 不受信第三方插件的进程级或容器级沙箱；
- 任意插件热替换和运行中依赖图重排；
- 把每个普通类、DTO 或算法步骤包装成插件；
- 模型权重微调或真正意义上的神经网络蒸馏；
- 跨用户、跨租户或跨项目默认共享会话数据；
- 未经审批执行自动生成的 Shell、PowerShell、Python 或 JavaScript；
- 自动解决两个 Skill 之间的复杂语义冲突；
- 在没有真实数据前宣称生产级阈值、质量提升或性能收益。

## 5. 目标架构

```text
CLI / TUI
    |
    v
RuntimeBootstrap ---- ConfigSnapshot
    |
    v
PluginManager -> dependency graph -> mount/unmount
    |
    +--> Global ServiceScope
    |      +--> LLM / Config / Telemetry / EventStore
    |
    +--> Profile ServiceScope
    |      +--> Memory / MCP / Permission / SkillCatalog
    |
    +--> Agent ServiceScope
           +--> AgentFactory / ToolSet / Prompt / Session
```

自动蒸馏链路：

```text
SessionEnded
    -> DistillationCoordinatorPlugin
    -> durable outbox / job store
    -> EvolutionWorker
    -> eligibility gates
    -> recursive redaction
    -> trajectory atomization
    -> candidate generation
    -> synthesis validation
    -> immutable SkillVersion
    -> manual review OR guarded canary
    -> atomic installation
    -> invocation outcome feedback
    -> promote / pause / rollback
```

## 6. 插件边界

### 6.1 建议插件集合

| 类别 | 插件或贡献点 | 主要职责 | 建议作用域 |
| --- | --- | --- | --- |
| 基础 | ConfigurationPlugin | 配置源、Schema 校验、快照 | Global |
| 模型 | LlmProviderPlugin | 模型客户端与 Provider 选择 | Global/Profile |
| 提示词 | PromptPlugin | 系统提示词和上下文贡献 | Agent |
| 工具 | CoreToolsPlugin、ToolContributor | 工具声明、实例创建和顺序 | Agent |
| 控制 | PermissionPlugin、HookPlugin | 权限交集、前后置 Hook | Profile/Agent |
| 协议 | McpPlugin | MCP Server 生命周期与工具贡献 | Profile |
| 记忆 | MemoryPlugin | 会话记忆、召回与压缩能力 | Profile/Agent |
| 会话 | SessionPlugin | 会话、事件记录、结束语义 | Agent |
| Agent | AgentRuntimePlugin | `AgentFactory` 和运行主循环 | Agent |
| 协作 | TaskPlugin、TeamPlugin、WorktreePlugin、SubagentPlugin | 任务及多 Agent 能力 | Profile/Agent |
| Skill | SkillCatalogPlugin、SkillExecutionPlugin | Skill 发现、匹配、执行和版本解析 | Profile/Agent |
| 蒸馏 | SkillEvolutionPlugin | 候选生成与版本模型 | Profile |
| 调度 | DistillationCoordinatorPlugin | 事件订阅、任务入队、恢复与重试 | Profile |
| 激活 | SkillActivationPlugin | 审核、灰度、安装、回滚 | Profile |
| 运维 | TelemetryPlugin、AdminCommandPlugin | 指标、审计、状态和管理命令 | Global/Profile |

### 6.2 必须新增或收敛的契约

- `ApplicationRuntime`：向 UI 暴露启动会话、提交输入、停止和查询状态等稳定门面；
- `RuntimeBootstrap`：加载配置、构建插件目录、挂载插件并创建作用域；
- `AgentFactory`：从 Agent 作用域创建 Agent，替代 TUI 直接 `new Agent(...)`；
- `ToolContributor`：插件向某个 Agent 贡献工具，不允许 TUI 维护硬编码工具清单；
- `CommandContributor`：插件贡献 TUI/CLI 命令及帮助信息；
- `PromptContributor`：按顺序贡献提示词片段，并保留来源信息；
- `DistillationJobStore`：持久化任务、租约、重试次数、状态和幂等键；
- `SessionEligibilityPolicy`：判断会话是否允许进入蒸馏；
- `SkillActivationResolver`：根据稳定版、灰度规则和调用上下文解析实际版本；
- `OutcomeRecorder`：记录真实调用结果，为后续评估提供输入。

每个契约必须说明：服务数量是 0/1/N、限定符规则、排序规则、所属作用域、线程安全要求、关闭责任和错误语义。

### 6.3 依赖约束

- UI 可以依赖 `ApplicationRuntime` 和展示 DTO，不得依赖具体 Provider、工具、存储或 Evolution 实现；
- 领域层不得依赖 TUI；
- 插件可以依赖公开 SPI，不得依赖其他插件的内部实现包；
- 插件之间只通过声明依赖、服务契约和事件通信；
- 禁止把 `ServiceRegistry` 当成业务代码中随处可用的 Service Locator；依赖应在工厂或组合边界解析后显式传入；
- 插件权限取宿主权限、用户策略和插件声明的交集，插件不能扩大权限。

## 7. 配置规范

配置必须从外部配置源加载，TUI 不得再调用 `SkillEvolutionConfig.defaults()` 决定真实行为。建议结构：

```yaml
plugins:
  discovery: explicit-and-trusted-serviceloader
  enabled: []
  disabled: []

skillEvolution:
  enabled: false
  autoGenerate: false
  autoCanary: false
  allowLossy: false
  workerCount: 1
  maxRetries: 3
  retryBackoff: PT30S
  minQualityScore: 7
  minValidationScore: 10
  canaryProbability: 0.20
  retentionDays: 30
  rawTrajectoryRetentionDays: 30
  sanitizedTrajectoryRetentionDays: 14
  candidateRetentionDays: 90
  auditRetentionDays: 365
  maxTrajectoryEvents: 10000
```

要求：

- 默认保持安全关闭，必须显式启用；
- 未知字段、错误类型、越界概率和冲突配置启动失败；
- `autoCanary=true` 必须依赖 `enabled=true` 和 `autoGenerate=true`；
- 密钥只允许配置引用，不得写入配置快照或审计日志；
- 每次启动记录脱敏后的配置指纹；
- 本阶段不支持运行中动态刷新业务配置。

## 8. 自动蒸馏行为规范

### 8.1 触发

- `SessionEnded` 只能由会话生命周期组件发布；
- 正常结束、用户取消、超时和异常结束必须有明确结束原因；
- 关闭流程先持久化结束事件和蒸馏任务意图，再释放插件运行时；
- 文件存储无法提供数据库事务时，采用持久化 Outbox 或“事件日志扫描 + checkpoint”恢复未入队事件。

### 8.2 资格门禁

以下任一条件成立时跳过，并记录结构化原因：

- 功能未启用或用户/项目选择退出；
- 会话过短、没有有效结果或质量分不足；
- 会话包含不可安全脱敏的数据；
- 会话来自禁止学习的目录、租户或安全域；
- 相同会话、相同流水线版本的任务已经成功完成。
- 轨迹事件数超过 `maxTrajectoryEvents`，避免无界内存和模型上下文消耗。

### 8.3 任务与幂等

- 幂等键至少包含 `sessionId + pipelineVersion + policyVersion`；
- 任务状态包括 `PENDING/RUNNING/RETRY_WAIT/SUCCEEDED/SKIPPED/DEAD_LETTER`；
- Worker 使用租约领取任务，进程崩溃后租约可过期回收；
- 重试采用有上限的指数退避；
- 模型超时、限流和网络错误可重试，取消直接跳过，认证、上下文过长和策略错误直接进入死信；
- 非重试错误进入死信并允许人工重新提交；
- 候选、版本和安装操作均使用稳定 ID 和原子写入，避免重复产物。

### 8.4 生成与版本

- 脱敏必须早于持久化候选提示词和调用外部模型；
- 每个产物记录输入轨迹哈希、脱敏报告、模型、Prompt 版本、规则版本和验证结果；
- Skill 版本不可原地修改，修订产生新版本；
- `autoGenerate=false` 时允许生成结构化候选摘要，但不得调用合成模型创建可安装版本；
- 任一安全校验失败时不得进入审核或灰度。

### 8.5 审核、灰度和安装

- 默认路径为“生成版本 -> 待审核 -> 明确确认 -> 安装”；
- 写操作必须指定 Skill ID、精确版本并二次确认；
- 自动灰度只对通过全部门禁的版本开放；
- 灰度分流在真实 `SkillActivationResolver` 中执行，不能只修改状态而不影响调用；
- 安装采用临时目录、完整校验和原子替换；
- 回滚恢复上一稳定版本，不能删除审计记录；
- 自动生成的脚本仅作为文本材料保存，永不自动执行。

## 9. 数据、安全与隐私

- 默认按 Profile/项目隔离事件、任务、候选和 Skill 版本；
- 脱敏递归处理消息、工具参数、工具结果、异常、元数据和嵌套结构；
- 在进入模型前执行凭据、令牌、私钥、连接串和常见个人信息扫描；
- 原始轨迹、脱敏轨迹、候选和审计分别设置保留期限；
- 支持按 Session ID 删除或写入不可恢复的 tombstone，后续重建不得复活已删除数据；
- `allowLossy=false` 时无法无损脱敏的会话直接跳过；
- Skill 安装后仍受现有权限检查、Hook 和工具白名单约束；
- 插件只从显式内置列表或受信 Classpath 发现。

## 10. 生命周期和迁移策略

采用绞杀式迁移，不一次性重写主循环：

1. 建立 `RuntimeBootstrap` 和 `ApplicationRuntime`，保留旧装配作为兼容实现；
2. 按 LLM/记忆/工具/权限/MCP/Agent/Skill 顺序迁移到插件贡献点；
3. TUI 改为只依赖运行时门面；
4. 接通自动蒸馏协调器和持久化 Worker；
5. 让真实 Skill 调用经过版本解析和结果记录；
6. 通过架构测试后移除 `LegacyComponentsPlugin` 及旧装配入口。

兼容层退出条件：

- 没有生产入口继续使用旧装配；
- 架构测试证明 UI 和 Agent 主循环不存在被禁止的具体实现依赖；
- 核心端到端、恢复、回滚和关闭测试通过；
- 迁移说明和配置示例完成。

## 11. 可观测性和运维

至少提供以下指标和查询能力：

- 已挂载插件、版本、依赖关系、作用域和启动耗时；
- 插件挂载/卸载失败次数；
- 蒸馏任务各状态数量、排队时长、处理耗时和重试次数；
- 各资格门禁的跳过原因；
- 候选生成、验证失败、审核、安装、灰度、推广和回滚次数；
- 当前稳定版、灰度版、灰度比例及最近决策依据；
- 死信任务查看和精确重试命令；
- 所有管理操作的操作者、时间、目标版本和结果。

日志不得包含未脱敏轨迹、密钥或完整敏感工具参数。

## 12. 验收标准

满足以下条件才认为本阶段完成：

1. `CodePilotModel` 或其他 UI 类不再直接创建 LLM、Agent、工具注册表、权限、MCP、记忆、Skill Provider 和 Evolution 组件；
2. 新增一种 LLM、工具集合或 Skill 策略时，无须修改 UI 和 Agent 主循环；
3. 插件缺失、重复服务、循环依赖和作用域违规能在启动阶段给出可定位错误；
4. 配置关闭时不启动 Evolution Worker、不创建蒸馏任务、不产生候选或版本；
5. 配置开启后，一次合格的 `SessionEnded` 能自动形成任务并生成可追溯版本；
6. 进程在入队、生成、保存和安装任一阶段崩溃，重启后均可恢复或进入明确死信状态；
7. 重复投递同一结束事件不会产生重复任务、重复版本或重复安装；
8. 未审核版本不会进入稳定流量，自动灰度也必须先通过安全门禁；
9. 灰度路由真实影响 Skill 调用，评估结果可以触发推广、暂停或回滚；
10. 删除、保留期、选择退出和递归脱敏策略有自动化测试；
11. 全量测试、架构测试和打包通过，旧默认行为在未开启新配置时保持兼容；
12. 所有结论由测试、日志或产物证明，不把本地验证描述成生产效果。

## 13. 关键决策与权衡

| 决策 | 选择 | 代价与理由 |
| --- | --- | --- |
| 插件粒度 | 运行时能力/生命周期单元是插件，普通类不是 | 避免“插件套插件”造成复杂度失控 |
| 插件来源 | 显式内置 + 受信 ServiceLoader | 扩展性低于公网市场，但当前安全边界清晰 |
| 依赖注入 | 组合边界解析后显式注入 | 比随处查询 Registry 多一些样板，但依赖可见、可测试 |
| 蒸馏触发 | 事件驱动 + 持久化任务 | 比关闭时同步执行复杂，但不会阻塞退出且可恢复 |
| 一致性 | 至少一次投递 + 业务幂等 | 文件存储下比追求分布式严格一次更现实 |
| 自动化默认值 | 自动生成和自动灰度默认关闭 | 上线速度较慢，但避免错误 Skill 自动污染运行时 |
| 版本策略 | 不可变版本 + 原子激活指针 | 占用更多存储，但审计和回滚简单可靠 |
| 热更新 | 本阶段不支持任意热卸载 | 降低线程、资源和状态泄漏风险 |
| 存储 | 先保留本地可恢复存储抽象 | 交付更快；未来可替换数据库而不改变流水线契约 |

## 14. 交付物

- 新的运行时门面、Bootstrap 和插件贡献 SPI；
- 核心能力插件化迁移及兼容层移除；
- 外部配置 Schema、示例和启动校验；
- 自动蒸馏协调器、持久化任务存储和 Worker 生命周期；
- 审核、灰度、安装、反馈、推广与回滚完整链路；
- 架构、单元、集成、故障恢复、安全和性能回归测试；
- 用户配置指南、插件开发指南、蒸馏运维手册和迁移说明。
