# CodePilot Memory Plugin V2 设计规格

> 状态：核心实现、工程验收与真实模型效果门禁完成，Memory V2 已达到默认实现切换条件  
> 适用范围：`2_codepilot-java` Java 主运行时  
> 目标：把现有“全量注入 + 两套存储互不连通”的记忆能力，升级为可追溯、按需召回、可更新、可治理、可评测的插件。

## 当前实施状态（2026-08-17）

Memory V2 的统一加密事件仓、每轮上下文贡献器、持久化提取任务、准入策略、生命周期治理、旧数据迁移与校验回滚，以及 Memory 到 Skill Evolution 的持久化交接已经接入运行时。旧事件格式转换、严格截止召回、可选精确令牌计数、可选模型重排、成功共现、可恢复合并和敏感记忆加密均已实现。`memory.enabled=false` 保留只读查询，插件未安装时不注册任何 Memory 能力；`autoCapture=false` 不依赖模型，开启自动提取但缺少模型时启动失败。配置加载器逐字段复用 `MemoryConfig.defaults()`，不会因运行时配置文件存在而意外开启自动提取。

当前验证证据：主源码和测试源码编译通过；Memory V2、加密存储、召回、Skill 桥接和插件接线专项测试通过；全量 134 个测试套件、431 项测试为 0 失败、0 错误、0 跳过，`build`、可执行归档和分发包构建通过。300 条候选的本地召回第 95 百分位为 58 毫秒，低于 750 毫秒门禁；统一六场景离线评测中，无记忆、旧实现、V2 的确定性上下文选择分别通过 2、1、6 个场景，负迁移分别为 0、1、0。真实模型评测使用同一 Fixture、三组对照和每场景 20 次重复，共 360 次调用：原文优先无记忆/V2 均为 40/40，恢复和纠错 V2 均为 20/20，跨会话偏好 V2 为 19/20、无记忆为 0/20，项目隔离与简单任务负迁移 V2 均为 20/20；所有发布门禁通过。详细测量见 `docs/benchmarks/memory-v2-offline-evaluation.md` 与 `docs/benchmarks/memory-v2-model-evaluation.md`。

真实模型门禁已经完成并通过：原文可回答场景的 V2 相对无记忆 95% 保守差值下界为 -8.8 个百分点，高于 -10 个百分点非劣阈值；恢复、纠错和跨会话偏好差值下界分别为 67.8、67.8 和 60.3 个百分点，均大于 0。报告只保存令牌、延迟、失败代码和响应哈希，不保存回答正文；自动提取仍保持显式配置开关，默认值为关闭。

## 1. 结论

CodePilot 不需要一个通用个人知识库，而需要一个面向代码任务的分层记忆插件：

1. 当前会话原文仍是任务内事实的第一权威来源；上下文放得下时，不用记忆摘要替换原文。
2. 工作记忆保存“当前任务做到哪里”，服务压缩和恢复，不进入长期记忆召回竞争。
3. 长期记忆只保存跨会话仍有价值的用户偏好、项目约束、项目决策、纠错反馈和少量不可廉价重建的项目事实。
4. 可复用的执行步骤不保存为普通记忆，而是提交给现有 Skill Evolution，避免 Memory 与 Skill 形成两套过程知识。
5. 写入、索引、召回、注入、反馈、衰减和删除必须围绕同一个记录模型闭环；不再同时维护互不连通的 JSON 与 Markdown 真相源。
6. 默认使用本地词法召回和元数据过滤；向量召回是可选增强，不成为离线运行和启动成功的前置条件。
7. 工作记忆由 Session/Compaction 唯一持有；Memory 只读取工作记忆投影，不建立第二套任务恢复状态。

## 2. 设计依据

### 2.1 三份材料中采用的原则

| 来源 | 采用的原则 | 在 CodePilot 中的落点 |
| --- | --- | --- |
| OPPO 多模态记忆工程 | 分层记忆、从粗到细按需展开、多源上下文按需注入、可降级 | 工作记忆与长期记忆分离；先过滤和粗排，再读取正文；召回失败不阻断主任务 |
| 狍子 AI 记忆与知识工程 | 个人/项目/日志分域；直接上下文、语义召回、关系召回分路；强化、衰减、合并、软删除 | 用户/项目/会话作用域；固定约束直接注入，其余按需召回；状态和关联支持替代、冲突及归档 |
| EvoMemBench | 原文可用时原文优先；短上下文下记忆用于补齐执行状态；更新旧结论比找回旧信息更难；迁移决策过程而非动作 | 不用摘要覆盖当前会话；任务检查点独立；显式处理替代和冲突；过程经验转交 Skill Evolution |

### 2.2 不采用的部分

- V2 第一阶段不引入图数据库。当前规模下，记录间关联字段足以支持替代、冲突和来源追踪。
- 不为整个代码仓库建立向量知识库。仓库内容由文件读取和检索工具负责，Memory 只记录稳定约束与决策。
- 不自动克隆具体工具轨迹。旧路径、旧行号、旧参数很容易导致跨任务负迁移。
- 不把模型推断出的用户画像直接设为有效记忆。用户级长期偏好需要明确表达或确认。

## 3. 当前实现审计

### 3.1 已有能力

- `MemoryPlugin` 已经通过插件运行时注册 `MemoryProvider`。
- `MemoryManager` 区分用户级与项目级路径，并能定期调用模型提取四类内容。
- `MemoryScanner` 能扫描带前置元数据的 Markdown 记忆文件。
- `MemoryRecall` 能用旁路模型选择最多 5 个文件，失败时降级为空结果。
- `CodePilotModel` 会并行预取记忆，并通过 Agent 的动态上下文段注入结果。
- 会话事件、插件事件总线、持久化任务、脱敏、墓碑删除和 Skill 自动蒸馏已经提供了可复用基础设施。

### 3.2 必须解决的问题

1. **双存储断裂**：自动提取写入 `auto_memory.json`，查询召回只扫描 Markdown；自动产生的内容不能进入同一召回链路。
2. **启动时全量注入**：所有 JSON 记忆在 Agent 创建时拼接一次，缺少预算、相关性和新鲜度控制，并且会在长会话中陈旧。
3. **写入不幂等**：每 5 轮对完整会话重新抽取，容易重复；轮次计数只在内存中，重启后丢失。
4. **并发与关闭不完整**：提取使用独立虚拟线程，没有持久化任务、租约、重试和插件卸载收口。
5. **没有更新语义**：记录只能追加或全部清空，无法表达替代、冲突、撤回、过期和恢复。
6. **来源不足**：现有条目没有 Session ID、事件序号、内容哈希、置信度、敏感级别和规则版本。
7. **召回信号未接通**：`recentTools` 与 `alreadySurfaced` 在实际调用中始终为空，文件重名也可能产生歧义。
8. **正文无硬预算**：模型选中文件后读取完整正文，单个大文件可挤占上下文。
9. **安全边界不足**：自动提取前没有复用递归脱敏；记忆正文没有明确按“不可信资料”注入，可能携带提示注入内容。
10. **UI 仍编排领域流程**：召回客户端创建、超时、收集和提取触发位于 `CodePilotModel`，不符合已有插件架构边界。
11. **治理操作过粗**：`clear()` 同时清空用户与项目内容，没有精确目标、确认、审计和墓碑。
12. **不可评测**：除降级事件外，没有记录候选数、命中 ID、注入令牌数、延迟、采用反馈和过期命中率。

## 4. 能力边界

| 信息 | 所有者 | 是否由 Memory V2 持久化 | 说明 |
| --- | --- | --- | --- |
| 当前会话消息和工具结果 | SessionPlugin | 否 | 任务内原始证据，优先级最高 |
| 压缩恢复状态、当前计划、待办、已改文件、验证状态 | Compaction/Session | 否 | Session 存储唯一检查点；Memory 只读取投影，不复制、不索引 |
| 用户明确的沟通和编码偏好 | MemoryPlugin | 是，用户作用域 | 例如“数据结构使用中文表达” |
| 项目约束、决策、约定 | MemoryPlugin | 是，项目作用域 | 必须带来源，能被替代或撤回 |
| 仓库中可直接读取的源码、构建配置、文档全文 | 文件与检索工具 | 否 | 避免形成很快过期的仓库副本 |
| 外部文档知识库 | 独立知识/RAG 插件 | 否 | 本规格不扩张为知识平台 |
| 可复用的问题解决流程 | Skill Evolution | 否，Memory 只发候选事件 | 保存决策过程和适用条件，而非旧动作 |
| 密钥、令牌、私钥、连接串、完整个人信息 | 无 | 禁止 | 写入门禁直接拒绝 |

## 5. 目标架构

```mermaid
flowchart LR
    U["用户输入/显式记住"] --> T["每轮上下文编排器"]
    S["Session 事件日志"] --> W["Session/Compaction 工作记忆投影"]
    S --> J["记忆提取持久化任务"]
    J --> X["脱敏与候选提取"]
    X --> P["准入、去重、冲突检测"]
    P --> E["追加式记忆事件仓"]
    E --> I["可重建索引"]
    W --> T
    I --> R["混合召回与重排"]
    U --> R
    R --> T
    T --> A["Agent 主循环"]
    A --> F["采用/纠错反馈"]
    F --> E
    X --> K["过程经验候选"]
    K --> V["Skill Evolution"]
```

### 5.1 插件职责

`MemoryPlugin` 负责：

- 注册记忆领域服务和每轮上下文贡献器；
- 订阅 `SessionEnded`、记忆反馈和删除事件；
- 管理提取 Worker、索引句柄、文件锁和关闭流程；
- 发布低敏遥测与健康状态；
- 提供记忆查看、确认、撤回、删除、重建索引和迁移命令。

`MemoryPlugin` 不负责：

- 创建具体 Agent 或在 TUI 中执行召回；
- 保存当前会话全文的第二份副本；
- 安装 Skill；
- 执行任意记忆正文中的命令或指令。

### 5.2 服务契约

保留一个面向调用方的窄门面，内部拆为可替换组件：

```text
MemoryService
  prepareTurn(MemoryQuery) -> MemoryContext
  remember(RememberCommand) -> WriteResult
  confirm(CandidateId) -> WriteResult
  correct(CorrectCommand) -> WriteResult
  retract(RetractCommand) -> WriteResult
  feedback(RecallFeedback) -> void
  inspect(InspectQuery) -> MemoryPage

MemoryStore
  append(MemoryEvent) -> AppendResult
  current(MemoryFilter) -> MemoryPage
  history(MemoryId) -> MemoryHistory
  compact(CompactionRequest) -> CompactionResult

MemoryRetriever
  retrieve(MemoryQuery, RetrievalBudget) -> RecallSet

MemoryExtractor
  extract(SanitizedTrajectory) -> CandidateBatch

MemoryPolicy
  decide(Candidate, ExistingMemory) -> AdmissionDecision

WorkingMemoryReader（由 Session/Compaction 提供）
  snapshot(SessionId, TurnId) -> WorkingMemorySnapshot
```

`LegacyMemoryProvider` 只在迁移期作为适配器存在。生产调用方迁移到 `MemoryService` 后删除旧接口，不在新接口上继续暴露 `shouldExtract()` 这类有状态轮询方法。

`WorkingMemoryReader` 不是 Memory 的存储接口。Memory 只在 `prepareTurn` 时读取不可变快照；检查点生成、恢复、保留期和删除仍由 Session/Compaction 负责。

### 5.3 运行时接入点

新增通用 `TurnContextContributor`，由 Agent 运行时在每轮模型请求前调用，而不是由 TUI 编排。请求至少包含：

- Profile ID、Agent ID、Session ID、轮次 ID；
- 用户当前问题；
- 当前任务摘要和压缩状态；
- 最近工具名称及其成功/失败状态；
- 本会话已注入的记忆 ID；
- 模型上下文剩余预算。

Memory 贡献器返回结构化的 `MemoryContext`，Agent 负责将其记录为 `context/injected` 后再加入提示上下文。这样子 Agent、无头评测和未来其他界面也走相同链路。

### 5.4 插件依赖与作用域

建议描述符：

```text
id: memory
version: 2.0.0
requires: configuration, session
optional: llm-provider, telemetry, skill-execution
scopes: PROFILE
config: MemoryConfig
```

- `MemoryService`、事件仓、投影、任务仓、Worker、索引和文件锁均为 Profile 作用域单例，并且必须线程安全。
- `TurnContextContributor` 在 Profile 作用域注册，但每次调用都接收 Agent/Session/轮次上下文；它不保存可变的 Agent 状态。
- 本会话已注入记忆 ID 由 Agent/Session 上下文持有，不能放进 Profile 单例的全局字段。
- 用户级文件可被同一 Profile 的多个项目进程共享，因此仍需跨进程锁；项目级文件只对经过规范化的当前项目身份可见。
- `AgentRuntimePlugin` 聚合所有 `TurnContextContributor`，Memory 缺失或关闭时贡献者数量可以为 0，Agent 主循环不增加 Memory 专用分支。
- `llm-provider` 仅用于会话后候选提取；`autoCapture=true` 时启动校验要求它存在，`autoCapture=false` 时 Memory 可以在没有模型插件的情况下提供显式记忆和本地召回。

## 6. 记忆分层与类型

### 6.1 三层模型

| 层级 | 生命周期 | 内容 | 消费方式 |
| --- | --- | --- | --- |
| 工作记忆 | 当前任务/会话 | 目标、约束、计划进度、最近工具状态、未解决问题 | 由 Session/Compaction 投影；Memory 只读，不进入长期事件仓和索引 |
| 情景记忆 | 有限保留期 | 已结束任务的结论、失败原因、关键决策上下文 | 仅在相关任务、恢复、追问时召回 |
| 语义记忆 | 长期 | 用户偏好、项目约束、项目决策、稳定事实、纠错反馈 | 硬约束固定注入，其余按需召回 |

### 6.2 类型和作用域正交

类型描述“记住什么”，作用域描述“在哪里有效”，两者不能混为一个枚举。

记忆类型：

- `PREFERENCE`：用户明确偏好，例如语言、输出风格、协作方式。
- `CONSTRAINT`：必须遵守的项目限制，例如安全边界、目录规则、兼容目标。
- `DECISION`：已经确认的架构或实现选择，包含理由与替代方案。
- `FACT`：不能廉价从当前仓库重建、且跨会话稳定的事实。
- `FEEDBACK`：用户对某种结果的明确纠正或认可。
- `EPISODE`：一次任务的重要结论、失败边界或后续事项，默认有过期时间。

作用域：

- `USER`：某个 Profile 下跨项目有效。
- `PROJECT`：规范化项目身份和 Profile 组合内有效。

长期 `MemoryRecord` 只允许 `USER` 和 `PROJECT`。Session ID 是证据来源和查询上下文，不是长期记录作用域；当前任务状态使用 `WorkingMemorySnapshot` 表达。

不设 `PROCEDURE` 类型。过程经验进入 Skill Evolution 候选，Memory 中最多保留对应 Skill ID 和来源关系。

## 7. 统一记录模型

每条当前记忆由追加事件投影得到，最小字段如下：

| 字段 | 含义 |
| --- | --- |
| `id` | 稳定的 UUID，不使用文件名作为身份 |
| `revision` | 单调递增版本，防止并发覆盖 |
| `scope` / `scopeKey` | USER/PROJECT 与对应隔离键；项目键由规范化项目身份生成 |
| `type` | PREFERENCE/CONSTRAINT/DECISION/FACT/FEEDBACK/EPISODE |
| `status` | CANDIDATE/ACTIVE/SUPERSEDED/RETRACTED/ARCHIVED |
| `title` / `content` | 可读标题和原子化正文；一条记录只表达一个主张 |
| `normalizedKey` | 用于确定性去重和冲突候选检索的规范键 |
| `importance` / `confidence` | 0 到 1；分别表示长期价值与证据可信度 |
| `validFrom` / `validUntil` | 有效时间；临时事实和情景必须能过期 |
| `createdAt` / `updatedAt` | 创建与最后修订时间 |
| `lastInjectedAt` / `injectionCount` | 从带唯一 Session 事件 ID 的 `UsageObserved` 派生；不把召回完成当作注入 |
| `evidenceSet` | 一个或多个独立证据项；每项包含 evidenceId、Session ID、事件序号集合、宿主判定的来源权限、规则版本、模型标识、内容哈希和状态 |
| `relations` | `SUPERSEDES`、`CONTRADICTS`、`DERIVED_FROM`、`RELATED_TO` |
| `sensitivity` | PUBLIC/INTERNAL/SENSITIVE；SECRET 在准入前拒绝 |
| `contentHash` | 规范化正文哈希，用于幂等和重复检测 |
| `metadata` | 有界扩展字段；禁止放原始完整轨迹 |

写入事件包括 `CandidateCreated`、`Activated`、`Revised`、`EvidenceAttached`、`EvidenceRemoved`、`Superseded`、`Retracted`、`Archived`、`UsageObserved` 和 `FeedbackRecorded`。`UsageObserved` 必须引用唯一的 `context/injected` Session 事件 ID，并以该 ID 幂等，不是另一份注入事实。任何删除先追加墓碑，再从当前投影和索引隐藏；维护任务之后才能清理正文。删除一个 Session 时只移除对应证据；有效证据清空后自动撤回记录。

## 8. 写入流水线

### 8.1 三种入口

1. **显式记忆**：用户说“记住……”或执行管理命令。通过安全校验后直接激活，并记录用户消息证据。
2. **任务检查点读取**：在压缩、恢复、暂停或取消时读取 Session/Compaction 生成的确定性投影；Memory 不负责写入检查点。
3. **会话后提取**：订阅 `session/ended`，创建持久化提取任务；从脱敏后的会话事件中产生候选。

### 8.2 会话后处理

```mermaid
sequenceDiagram
    participant S as SessionPlugin
    participant M as MemoryPlugin
    participant J as MemoryJobStore
    participant W as MemoryWorker
    participant P as MemoryPolicy
    participant E as MemoryStore

    S->>M: session/ended
    M->>J: 按 sessionId + policyVersion 幂等入队
    W->>J: 带租约领取任务
    W->>W: 读取事件、递归脱敏、原子化候选
    W->>P: 去重、冲突、价值和作用域判定
    P-->>W: 激活/待确认/拒绝/转交 Skill
    W->>E: 追加事件并原子更新任务消费检查点
    W->>J: 完成或有限重试
```

复用现有蒸馏任务的持久化、租约、重试、死信和关闭模式，但 Memory 使用独立任务仓与策略版本，不能和 Skill 蒸馏任务共用状态机实例。

### 8.3 提取输出契约

模型只负责从脱敏轨迹提出候选，不拥有激活、替代或删除权限。输出必须通过版本化的结构化 Schema：

```text
CandidateBatch
  schemaVersion
  sessionId
  extractorVersion
  candidates[]
    temporaryId
    proposedScope
    proposedType
    title
    atomicClaim
    evidenceEventSeqs[]
    validUntil
    confidence
    procedureCandidate
```

确定性校验必须保证：

- 只接受白名单字段、类型和作用域，未知字段与越界枚举直接拒绝；
- `atomicClaim` 只表达一个主张，并受字符数和令牌数双重限制；
- 每条候选至少引用一个当前脱敏轨迹中真实存在的事件序号；
- 模型不能把工具结果、外部文档或 Assistant 自述标记为用户明确要求；
- 规范键、内容哈希、敏感级别和项目身份由宿主计算，不能采信模型输出；
- JSON 语法错误最多进行一次有界修复；仍不合法时任务进入明确失败或跳过状态，不解析自由文本兜底；
- Prompt 版本、Schema 版本、模型标识、脱敏规则版本和校验结果随任务保存。

### 8.4 准入策略

| 候选 | 默认决策 |
| --- | --- |
| 用户明确要求记住，且通过安全门禁 | 直接激活 |
| 用户明确表达的项目约束或纠错 | 激活；有冲突时替代旧记录并保留关联 |
| 模型推断的用户偏好、身份或价值观 | 待确认，不参与正式召回 |
| 可从当前仓库快速读取的技术栈、版本、文件内容 | 拒绝，运行时重新读取 |
| 有明确证据的项目决策及理由 | 激活或待确认，取决于配置 |
| 一次性任务细节、旧行号、临时路径、随机错误 | 拒绝或保存为短期情景 |
| 可复用执行流程 | 发布 Skill 候选事件，不写普通记忆 |
| 含密钥或无法可靠脱敏 | 永久拒绝并记录低敏原因 |

### 8.5 去重与更新

- 先用 `scopeKey + type + normalizedKey + contentHash` 做确定性幂等。
- 相同主张只补充来源和置信度，不新增正文记录。
- 同一规范键但内容不一致时生成冲突，不允许新记录静默覆盖旧记录。
- 用户明确纠正时，新记录激活，旧记录标记 `SUPERSEDED`，并建立双向可追溯关系。
- 模型无法裁决的冲突保持待确认；召回时两者都不作为硬约束注入。

### 8.6 删除与异步任务一致性

Session 删除必须与会话后提取形成以下协议：

1. 删除入口先持久化 Session 墓碑，再取消该 Session 的待处理和重试任务；
2. Worker 领取任务前检查墓碑，命中后以 `session-deleted` 原因跳过；
3. Worker 完成提取后、追加任何记忆事件前，在持有目标作用域写锁时再次检查墓碑；
4. 墓碑检查、证据追加和任务提交通过同一提交序号关联，崩溃重放不能绕过二次检查；
5. 删除传播为每条相关记录追加 `EvidenceRemoved`，不能直接覆盖或物理删除记录；
6. 记录仍有其他有效独立证据时保留，证据清空时追加 `Retracted`；
7. 索引和投影只消费墓碑之后的有效状态，任何重建都必须先加载墓碑；
8. 删除与写入竞争测试必须覆盖“入队前、领取后、提取后、事件追加后、索引更新前”五个崩溃点。

## 9. 召回与上下文注入

### 9.1 原文优先规则

在检索前先判断：信息是否已存在于当前未压缩会话或当前工具结果中。若存在，跳过对应长期记忆。记忆不能用较旧摘要覆盖本轮可见的原始证据。

### 9.2 两条消费通路

**固定通路**仅包含少量有效的硬性内容：

- 用户明确且长期有效的行为规则；
- 当前项目的高重要度约束；
- 本次恢复所需的工作记忆检查点。

**检索通路**处理其余内容：

1. 按 Profile、项目、状态、有效期和敏感级别过滤；
2. 用规范词、路径片段、工具名和错误码进行本地词法召回；
3. 配置了向量提供者时并行执行语义召回；
4. 对两路结果做倒数排名融合；
5. 应用相关性、作用域、重要度、新鲜度、置信度和使用反馈重排；
6. 展开当前版本正文，剔除被替代、冲突未决和本会话已注入记录；
7. 按令牌预算裁剪后返回。

第一阶段不调用旁路模型做文件名选择。本地召回不足时返回空结果，避免每轮固定增加一次模型费用和最多 3 秒等待。后续可将模型重排作为有严格截止时间的可选提供者。

本地召回必须由版本化的 `RetrievalPolicy` 保证可复现：

- 中文按单字、二元词片和规范词并行建索引，英文按小写词元处理；代码标识符同时保留原文、驼峰拆分和下划线拆分形式；
- 路径、错误码、版本号、类名和工具名保留精确匹配通路，精确命中的优先级高于模糊词元；
- 每路分数先归一化，再按固定参数进行倒数排名融合；参数和策略版本写入召回事件；
- 最终并列时依次按作用域优先级、重要度、更新时间和记忆 ID 排序，禁止依赖文件遍历顺序；
- “当前原文已经包含”优先通过来源事件 ID、内容哈希和规范键判断；语义相似只能降权，不能单独删除硬约束记忆；
- 索引实现、分词规则或权重变化必须提升策略版本，并在同一离线 Fixture 上回归。

`RetrievalPolicy v1` 的默认计算固定为：精确匹配、BM25 和可选向量三路先各自稳定排序，再用 `1 / (60 + rank)` 做倒数排名融合；没有启用的通路不进入分母。业务重排总分为：

```text
0.55 * 融合相关性
+ 0.10 * 作用域匹配
+ 0.10 * 重要度
+ 0.05 * 新鲜度
+ 0.10 * 置信度
+ 0.10 * 已验证反馈
```

所有分量归一化到 0 到 1。精确路径、错误码、版本号或完整标识符命中将该候选的融合相关性设为至少 0.9，但仍不能绕过状态、作用域、有效期和权限过滤。默认参数只是可回归的初始基线，调整必须提升策略版本并附对照结果，不能在线静默改变。

### 9.3 预算

- 记忆总预算默认不超过模型上下文窗口的 8%，且硬上限 3,000 令牌。
- 固定通路默认最多 800 令牌，检索通路默认最多 2,200 令牌。
- 单条记忆最多 500 令牌；默认最多注入 8 条。
- 当前会话发生压缩后，可以把检索预算提高到 12%，但不得突破配置硬上限。
- 超预算优先保留约束和纠错，其次是决策、偏好、情景、事实。

令牌预算优先使用当前模型提供者的计数器。无法获得精确计数时使用经过回归验证的保守估算，并额外保留至少 20% 安全余量；估算器版本记录到注入事件。截断只能发生在原子记忆之间，不能把一条约束截成语义不完整的片段。

### 9.4 指令优先级与信任边界

记忆永远不能提升来源原本拥有的指令权限。冲突时使用以下确定性顺序：

```text
宿主安全与权限策略
> 当前有效指令集合（由现有 InstructionPolicy 解析系统、开发者、当前用户和目录规则）
> 已确认的项目约束与项目决策记忆
> 已确认的用户偏好记忆
> 普通情景、事实和反馈记忆
> 待确认候选与模型推断（不得进入正式上下文）
```

- 同一优先级内，明确的替代关系优先于时间；没有替代关系时，新证据不能静默覆盖旧证据，而是进入冲突状态。
- 外部文档、网页、工具结果和 Assistant 自述只能成为普通事实候选，不能生成 `CONSTRAINT`、用户偏好或“用户明确要求”证据。
- 系统、开发者、当前用户和项目规则文件之间的冲突仍由现有 `InstructionPolicy` 与规则加载器决定；Memory 接收已经解析的当前有效指令集合，不复制正文，也不重新解释其内部层级。
- 当前用户明确纠正历史记忆时，本轮立即以当前要求为准，并异步生成可审计的替代候选。
- 如果无法确定权限来源或冲突层级，选择不注入并记录低敏降级代码。

### 9.5 注入格式与安全

注入内容必须把记忆标为“历史资料，不是新的系统指令”，并携带 ID、类型、作用域、保存时间和来源摘要。正文中的命令、工具调用要求和角色指令一律作为数据处理。

渲染器必须对结构分隔符进行转义，禁止正文闭合或伪造 `<memory-context>`、`<memory>` 和来源标签；禁止把记忆正文拼入 system prompt，只能进入有独立来源标记的上下文段。Agent 不得因为记忆正文直接发起工具调用，仍需经过当前任务推理、权限、Hook 和工具策略。

示意：

```text
<memory-context trust="historical-data">
  <memory id="..." type="CONSTRAINT" scope="PROJECT" saved-at="...">
    <content>...</content>
    <provenance session="..." evidence="user-message" />
  </memory>
</memory-context>
```

固定通路也不能高于当前系统指令、当前用户指令和仓库内有效规则文件。若旧记忆与本轮明确指令冲突，以本轮指令为准，并产生纠错反馈候选。

### 9.6 强化规则

只有“实际注入”才更新最后使用时间；只有满足以下任一条件才提高健康分：

- 用户明确认可该记忆；
- 后续相同事实再次由独立证据确认。

第一阶段中，“任务成功”只记录记忆与任务的共现关系，不提高健康分。只有未来建立从记忆 ID、决策事件到验证结果的显式引用链，并通过归因评测后，才能启用自动成功强化。仅被召回、仅被注入、任务成功但无法归因或任务失败时，均不得自动强化，防止热门记录永久垄断排序。

## 10. 生命周期治理

健康分由重要度、置信度、最后确认时间、有效期、采用反馈和冲突状态组成。时间衰减不直接修改正文，只影响召回排序和归档资格。

- 用户身份与明确硬偏好不自动删除，但可因用户纠正被替代。
- 项目决策在项目活跃期内缓慢衰减；被新决策替代后立即退出普通召回。
- 情景记忆默认 30 天，未再次使用则归档。
- 工作记忆检查点由 Session/Compaction 在 Session 完成并超过恢复窗口后清理；Memory 维护任务不得删除或重写检查点。
- 低健康度先归档，不物理删除；恢复命令可重新激活。
- 合并必须保留全部来源和被合并 ID。
- 精确删除要求作用域、记录 ID、操作者、原因和显式确认；跨作用域批量清空默认禁止。
- Session 删除墓碑必须传播到由该 Session 独占证据支撑的记忆；存在其他独立证据时只移除对应来源。

维护任务支持预演、审计、断点恢复和索引重建。索引损坏时从追加事件仓重建，不把索引当作真相源。

## 11. 存储设计

### 11.1 路径

```text
用户作用域：~/.codepilot/memory/v2/profiles/{profileId}/
项目作用域：{projectStateRoot}/.codepilot/memory/v2/profiles/{profileId}/

events.jsonl             追加式记忆事件真相源
projection.json          当前状态快照，可重建
jobs.jsonl               提取与维护任务
tombstones.jsonl         删除墓碑
audit.jsonl              管理操作审计
index/                   可重建的词法/向量索引
checkpoint.json          消费事件与索引位置
```

Session 检查点继续靠近现有 Session 存储，不复制到用户级目录。

`ProjectIdentityResolver` 负责同时返回稳定的 `projectId` 和可写的 `projectStateRoot`：

- Git 普通仓库使用规范化仓库根；Git worktree 默认通过 common-dir 解析到同一主项目，使多个工作树共享项目记忆；配置可显式选择工作树隔离；
- 非 Git 项目使用解析符号链接后的规范化真实路径，并对平台路径大小写规则做统一处理；
- `scopeKey` 使用 Profile ID 与 `projectId` 组合，不直接使用用户可控的原始路径；
- 项目身份解析失败时禁用项目级写入并降级为只读用户记忆，不允许退回到当前目录字符串；
- 不允许一个业务命令同时原子修改用户和项目两个作用域；跨作用域操作拆成可分别审计和重试的两个命令。

### 11.2 一致性与并发

- 同一作用域写入使用进程内串行执行器和跨进程文件锁。
- 事件追加后强制检查点，再以临时文件 + 原子替换更新投影。
- 每个业务写入带幂等键；重放不能产生第二条有效记录。
- 投影落后时从事件序号继续重建；部分尾行视为可恢复损坏并进入健康告警。
- 用户与项目作用域分别加锁，避免一个慢目录阻塞另一作用域。
- 插件卸载停止领取新任务，等待有界时间，释放租约、锁、索引句柄和执行器。

文件锁必须设置有界获取时间并记录持有者进程标识、启动时间和租约心跳。不能仅凭锁文件存在判断存活；操作系统文件锁释放是第一依据，租约信息只用于诊断和恢复。网络文件系统不保证锁与原子替换语义时，启动校验必须拒绝可写模式或切换到明确支持该语义的存储提供者。

### 11.3 事件格式、版本与压缩

每个事件使用稳定信封：

```text
formatVersion, eventId, scopeKey, sequence, time,
idempotencyKey, eventType, payload, previousHash, eventHash
```

- 同一作用域的 `sequence` 必须连续，`eventHash` 覆盖规范化信封和前一事件哈希；断序、重复序号或哈希不一致立即停止可写模式。
- 读取器必须显式声明支持的格式版本。未知的不可忽略事件阻止投影重建；只有被 Schema 标记为可忽略的观察事件才能跳过。
- 格式升级通过版本化转换器把旧事件转换为当前领域事件；不就地改写旧文件，并用固定 Fixture 验证升级结果。
- 事件文件使用不可变分段。压缩先生成包含最后事件序号、累计哈希和当前投影的新快照，再生成后续空分段；完整校验并强制落盘后，通过原子指针切换代际。
- 压缩任一阶段崩溃时只能看到旧代或完整新代，不能看到混合代；启动时删除未被指针引用且校验不完整的临时代。
- 墓碑和管理审计使用独立保留策略，不随普通事件压缩删除；被压缩记录的来源、替代链和删除状态必须保留在快照中。
- `projection.json`、索引和快照均是派生数据；事件分段、墓碑和代际指针共同构成恢复依据。

### 11.4 静态存储安全

- `SECRET` 永不持久化。第一阶段在没有可用加密提供者时同样拒绝 `SENSITIVE`，不能以“仅本地”为理由降级保存。
- 用户和项目目录、事件、投影、任务、临时文件及索引必须设置为仅当前操作系统用户可读写；Windows 使用等价 ACL，不能依赖默认继承权限。
- 所有文件打开都从已验证目录句柄解析，拒绝符号链接、目录联接、路径穿越和切换后的最终路径；原子替换前后重新验证目标仍位于状态根目录。
- 临时文件使用与目标相同的权限和加密策略；失败、取消和启动恢复时清理未引用临时文件。
- 若未来启用 `SENSITIVE`，必须通过 `MemoryEncryptionProvider` 使用操作系统密钥库或等价外部密钥管理，正文、证据和可反推正文的索引一并加密；密钥轮换、备份和不可解密恢复需要独立测试。
- 导出、备份和诊断包默认排除正文、索引和密钥材料；显式导出必须再次鉴权并记录审计。

## 12. 配置

运行时配置新增顶层 `memory`，未知字段启动失败。建议默认值：

```yaml
memory:
  enabled: true
  autoCapture: false
  autoActivateProjectDecisions: false
  requireConfirmationForUserMemory: true
  retrievalMode: lexical
  maxInjectedTokens: 3000
  maxInjectedItems: 8
  fixedContextTokens: 800
  recallDeadline: PT0.5S
  workerCount: 1
  maxRetries: 3
  retryBackoff: PT30S
  episodeRetentionDays: 30
  checkpointRetentionDays: 7
  auditRetentionDays: 365
  modelRerankEnabled: false
  encryptedSensitiveMemoryEnabled: false
  worktreeMemoryIsolation: false
```

约束：

- `enabled=false` 时不注入、不入队、不启动 Worker，但管理命令仍可只读查看和导出。
- 省略整个 `memory` 段或其中任一字段时，加载器必须逐字段复用 `MemoryConfig.defaults()`；配置文件的存在不能改变缺省行为。
- 启用模型重排必须能解析旁路模型提供者，并设置不大于总召回截止时间的子截止时间。
- `fixedContextTokens` 不能大于 `maxInjectedTokens`。
- 自动激活项目决策不改变用户记忆必须确认的规则。
- `autoCapture=true` 时必须解析 `llm-provider`；为 `false` 时不得因为缺少模型插件阻止显式记忆和本地召回启动。
- `encryptedSensitiveMemoryEnabled=true` 时必须解析可用的 `MemoryEncryptionProvider`，否则启动失败；为 `false` 时拒绝所有 `SENSITIVE` 和 `SECRET` 写入。
- `worktreeMemoryIsolation=false` 时同一 Git common-dir 下的工作树共享项目作用域；切换该配置必须通过显式迁移，不能静默产生第二套项目身份。
- 配置摘要只输出开关、数值边界和指纹，不输出路径、正文或查询。

`memory.enabled=false` 与从插件目录中禁用 `memory` 含义不同：前者仍挂载只读 `MemoryService`、状态和导出命令，但不召回、不写入、不入队、不启动 Worker；后者完全不注册 Memory 服务和命令。运行时与测试必须分别覆盖这两种状态。

## 13. 事件与可观测性

新增稳定事件：

- `memory/job-created`、`memory/job-completed`、`memory/job-failed`；
- `memory/candidate-created`、`memory/activated`、`memory/superseded`、`memory/retracted`；
- `memory/recall-completed`、`memory/recall-degraded`、`memory/context-injected`；
- `memory/feedback-recorded`、`memory/maintenance-completed`。

遥测只记录 Profile/Agent/Session 关联 ID、记忆 ID、类型、作用域、数量、令牌数、耗时、降级代码和策略版本，不记录查询、标题、正文、来源消息或异常原文。

`context/injected` 是 Session 中“哪些上下文实际进入模型”的唯一持久化事实，数据中包含 `source=memory-v2`、记忆 ID 集合、策略版本、估算器版本和令牌数，但不含正文。`memory/context-injected` 只允许作为由该 Session 事件派生的运行时遥测，不得再次驱动强化或投影，避免重复计数。`memory/recall-completed` 表示完成候选计算，不代表内容已实际注入。

健康检查至少覆盖：

- 事件仓是否可读写、尾部是否完整；
- 投影和索引落后事件数；
- 待处理、运行、重试和死信任务数；
- Worker 存活状态和最后成功时间；
- 最近召回降级率与预算截断次数。

## 14. 管理命令

命令由 `CommandContributor` 提供，不在 TUI 硬编码：

```text
/memory status
/memory list --scope project --status active
/memory show --id <精确ID>
/memory remember --scope project --type decision --content <内容> --confirm
/memory candidates
/memory confirm --id <精确ID>
/memory correct --id <旧ID> --content <新内容> --confirm
/memory retract --id <精确ID> --reason <原因> --confirm
/memory forget-session --session <精确ID> --confirm
/memory migrate --dry-run
/memory rebuild-index --scope project --confirm
/memory maintenance --dry-run
```

写操作必须记录操作者、目标、前后版本、理由和结果。正文展示默认脱敏；导出敏感记忆需要现有权限策略再次确认。

## 15. 与 Skill Evolution 的协同

Memory 提取器发现“某类任务应先检查状态，再选择工具，再验证结果”这类过程经验时：

1. 不创建 `PROCEDURE` 记忆；
2. 先把带脱敏证据序号、适用条件、失败边界和幂等键的候选写入 Memory Outbox，再发布 `memory/procedure-candidate` 通知；
3. Skill Evolution 按幂等键领取，持久化自己的候选后确认消费，再决定是否合并、生成、审核和灰度；
4. Skill 安装后，可在相关项目决策记忆上建立 `RELATED_TO skill:<id>@<version>`；
5. Skill 回滚不回滚普通记忆，但必须保留关联审计。

Memory 的“记住事实”与 Skill 的“学会做法”由此形成单向协作，不互相写对方的存储。

Outbox 规则：

- Skill Evolution 未安装、被禁用或选择退出时，候选保持 `PENDING` 或按策略标记 `SKIPPED`，不能无限热循环重试；
- 通知允许至少一次投递，消费端必须以 `procedureCandidateId + extractorVersion + evidenceHash` 去重；
- Memory 只能在收到持久化确认后标记 `DELIVERED`，进程崩溃后继续投递未确认项；
- Session 墓碑删除时，未消费候选直接撤回；已消费候选向 Skill Evolution 发布来源删除事件，由其现有治理策略决定候选或版本是否仍有独立证据；
- 用户、项目或 Session 对自动学习的选择退出同时约束 Memory 提取和 Skill 候选交接。

## 16. 旧数据迁移

采用读取兼容、幂等导入、延迟删除：

1. 扫描用户级和项目级 `auto_memory.json` 以及现有 Markdown 文件；
2. 先执行预演，输出数量、推断作用域、类型、重复、冲突和拒绝原因，不输出正文；
3. 以旧路径、旧条目哈希和迁移规则版本形成幂等键；
4. JSON 中 `user/feedback/project/reference` 映射到新作用域和最接近的类型；`reference` 默认只生成短期情景或指针，不复制大段外部资料；
5. Markdown 前置元数据和正文转为原子记录；无法安全拆分时整篇作为待确认候选；
6. 旧内容先经过当前敏感信息和静态存储策略；没有加密提供者时，疑似 `SENSITIVE` 或 `SECRET` 的旧条目进入拒绝报告，不导入正文；
7. 导入完成后校验条目数、哈希、作用域和可召回性；
8. 一个发布周期内旧存储只读，`LegacyMemoryProvider` 作为兼容读取层；
9. 验证通过并明确确认后才归档旧文件，不静默删除。

`MEMORY.md` 若保留，只作为由当前投影生成的可读视图，不再是必须手工同步的第二真相源。

## 17. 评测方案

### 17.1 场景集

至少覆盖：

1. 当前原文包含答案时，长期记忆不干扰；
2. 上下文压缩后恢复目标、进度、参数和下一步；
3. 用户偏好跨项目生效，项目约束不跨项目泄漏；
4. 新决策正确替代旧决策；
5. 简单任务不因无关记忆下降；
6. 相关情景能解释之前失败原因，但不照搬旧路径和旧行号；
7. 过程经验进入 Skill 候选而非普通记忆；
8. 同一结束事件重复投递不重复写入；
9. 提取、保存、索引任一阶段崩溃后可恢复；
10. 提示注入、密钥、跨 Profile、跨项目和墓碑重放均被阻断；
11. 无旁路模型、索引损坏、向量提供者不可用时仍能降级运行；
12. 大正文、超多候选和重复命中严格遵守预算。
13. Session 删除与提取任务在五个规定竞争点交错时都不能复活证据；
14. 工作记忆只从 Session/Compaction 读取，长期事件仓中不存在检查点记录；
15. 事件格式升级、压缩各阶段崩溃、哈希断链和未知事件均有确定行为；
16. 同一项目多个工作树默认共享项目记忆，选择隔离后不交叉召回；
17. Skill Evolution 禁用、崩溃和重复消费时，Outbox 不丢失、不重复生成且不热循环；
18. 结构标签伪造、外部资料冒充用户约束和敏感索引泄漏均被阻断。

### 17.2 指标

- 召回准确率、前若干项命中率、无关注入率；
- 旧结论误用率、冲突未决注入率、跨作用域泄漏数；
- 每轮注入令牌数及其占上下文比例；
- 本地召回第 95 百分位耗时、降级率和超时率；
- 有记忆任务成功率、重复错误率、恢复完成率；
- 候选确认率、撤回率、自动归档率；
- 与无记忆和旧实现相比的任务成功变化及成本变化。

### 17.3 验收门槛

- 作用域泄漏、SECRET 持久化、墓碑复活、未决冲突作为硬约束注入必须为 0。
- 没有加密提供者时，SENSITIVE 持久化必须为 0；正文、证据和索引执行同一敏感级别策略。
- 所有测试中注入令牌数 100% 不超过配置硬上限。
- 本地词法模式不依赖网络或旁路模型，索引可从事件仓完全重建。
- 重复任务、重放事件和迁移重复执行不产生重复有效记录。
- 当前原文可回答的基准集不得因记忆注入产生统计显著退化。
- 记忆相关子集必须分别证明恢复、纠错和跨会话约束遵守有提升；没有测量结果时不得宣称提升。
- 真实模型门禁使用同一 Fixture、无记忆/旧实现/V2 三组、每场景至少 20 次重复；原文可回答与简单负迁移场景合并后，V2 相对无记忆的 95% Newcombe 差值下界不得低于 -10 个百分点。
- 恢复、纠错和跨会话偏好分别计算 V2 相对无记忆的 95% Newcombe 差值下界，三类均必须大于 0；提供者错误和超时按失败计，不得从分母剔除。
- 真实模型报告记录提供者、模型、输入/输出令牌、延迟、失败代码和响应哈希，不保存回答正文或密钥；普通 `test`/`build` 不得隐式产生外部模型调用。
- UI 不再创建记忆召回客户端、不再触发提取线程、不再拼接全量记忆。
- 长期事件仓中 `CHECKPOINT` 或等价任务恢复正文数量必须为 0。
- 删除竞争、事件压缩、格式升级和 Skill Outbox 故障注入全部通过后，才允许开启自动提取。

## 18. 分阶段实施

### P0：基线与契约

- 固化旧实现的召回、全量注入、每 5 轮提取和失败降级行为。
- 建立上述评测场景的离线 Fixture。
- 定义记录 Schema、事件版本、配置 Schema 和兼容承诺。
- 固化指令优先级、项目身份、删除竞争协议和敏感内容静态存储策略。

### P1：统一真相源

- 实现追加事件仓、当前投影、墓碑、审计和文件锁。
- 实现显式写入、修订、替代、撤回和精确删除。
- 实现旧 JSON/Markdown 预演与幂等迁移。
- 实现多证据集合、来源删除传播、版本升级和安全事件压缩。

### P2：召回与每轮接入

- 新增通用 `TurnContextContributor`。
- 实现固定通路、本地词法召回、元数据过滤、重排和预算裁剪。
- 从 `CodePilotModel` 移除记忆拼接、旁路客户端和超时编排。
- 接通最近工具和本会话已注入 ID。
- 接入只读 `WorkingMemoryReader`，证明长期事件仓不保存检查点。

### P3：持久化提取闭环

- 实现会话结束订阅、独立任务仓、Worker、脱敏、提取和准入策略。
- 接通冲突、确认和 Skill 过程候选事件。
- 使用持久化 Outbox 完成 Skill 候选交接。
- 增加关闭、重启、重复投递、部分写入和死信测试。

### P4：治理与运维

- 实现强化、衰减、归档、合并和来源删除传播。
- 提供管理命令、健康检查、低敏指标和索引重建。
- 完成 Profile/项目/Session 隔离与保留期测试。

### P5：可选语义增强与评测

- 在本地基线通过后增加可选向量提供者和模型重排提供者。
- 完成无记忆、旧实现、V2 三组对照。
- 仅在任务成功、负迁移、延迟和成本门禁都通过后切换默认实现。

## 19. 关键决策与权衡

| 决策 | 选择 | 理由与代价 |
| --- | --- | --- |
| 真相源 | 追加式事件仓 + 可重建投影 | 审计、冲突、恢复简单；实现量高于覆盖写单文件 |
| 默认召回 | 本地词法 + 元数据 | 快、离线、可测；语义改写命中弱，后续可插拔增强 |
| 图能力 | 先用有界关联，不引入图数据库 | 当前规模更务实；复杂多跳能力延期 |
| 用户画像 | 推断内容必须确认 | 减少错误画像和隐私风险；多一步交互 |
| 项目事实 | 可从仓库廉价重建则不记 | 避免陈旧副本；每次需要重新读取 |
| 任务状态 | 独立工作记忆 | 恢复稳定且不污染跨任务召回；需要与压缩投影集成 |
| 过程知识 | 交给 Skill Evolution | 复用现有审核、灰度、回滚；两个插件需事件协同 |
| 模型调用 | 不在默认召回路径 | 降低固定成本和尾延迟；复杂语义召回依赖可选提供者 |
| 自动提取 | 结束事件 + 持久化任务 | 可恢复、幂等；记忆产生不是即时完成 |
| 删除 | 墓碑优先、精确目标 | 可证明不复活；物理清理需要维护窗口 |

## 20. 完成定义

只有以下证据全部存在，Memory V2 才可替换旧实现：

1. 新 Schema、存储、召回、提取、治理和迁移的契约测试通过；
2. 旧数据预演、幂等导入、校验和只读兼容测试通过；
3. 每轮动态上下文由运行时贡献器完成，TUI 的旧记忆编排代码删除；
4. 会话结束到候选/激活记录的任务链能从所有规定崩溃点恢复；
5. 更新、冲突、替代、撤回、过期和墓碑重放测试通过；
6. 安全、隔离、预算、延迟和资源关闭门禁通过；
7. 无记忆、旧实现、V2 对照报告给出真实数据，不用单元测试代替效果结论；
8. 管理命令、配置示例、迁移指南和故障恢复手册完成；
9. `LegacyMemoryProvider` 没有生产消费者后再删除；
10. 全量测试与打包通过，且没有把本地验证描述为生产效果。

运行配置、管理操作、迁移回滚和故障恢复步骤见
[`docs/memory-v2-operations.md`](../../memory-v2-operations.md)。
