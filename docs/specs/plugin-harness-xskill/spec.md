# CodePilot 插件化 Harness 与自演进 Skill 系统规格

状态：Draft 0.1  
日期：2026-08-15  
适用仓库：当前 CodePilot Java 仓库

## 1. 文档目的

本文档是本次架构重构的北极星，定义 CodePilot 接下来要做什么、为什么做、关键设计决策、范围边界和完成标准。

实现过程中遵循以下变更规则：

1. 任何改变目标、公共接口、持久化格式、安全边界或里程碑顺序的决定，必须先更新本文档。
2. `tasks.md` 只拆解本文档已经批准的工作，不自行扩张范围。
3. `checklist.md` 用于最终验收，不以“代码已经写完”替代测试和可复现证据。
4. 文档中的“计划实现”不是当前已实现能力；只有通过清单验收后才能写入 README、简历或项目介绍。

## 2. 背景与问题

CodePilot 已经实现了 Java Coding Agent 的主要能力，包括 ReAct Agent Loop、Plan Mode、MCP、工具调用、权限检查、Hook、上下文压缩、长期记忆、Skill、SubAgent、Team Agent 和 Git Worktree 隔离。

当前架构的主要问题不是功能不足，而是运行时能力逐渐集中到少数主链路中：

- `Agent.agentLoop()` 同时负责上下文注入、压缩、工具 Schema、模型请求、错误恢复、收敛判断和工具调度。
- `StreamingExecutor.invoke()` 固定编排 Hook、权限、超时、工具执行、结果截断、恢复快照和指标逻辑。
- `ConversationManager` 是模型上下文的运行时事实源，`SessionManager` 只旁路保存简化文本，两者不能保证完整重建。
- `ToolRegistry` 支持注册和延迟发现，但缺少精确注销、Agent 级作用域和统一的可见性/执行权限模型。
- Skill 的目录加载、命令触发和 `SkillExecutor` 能力没有完全收敛到同一条主链路。
- 新增一种模型、压缩算法、Sandbox 或 SubAgent 后端时，容易继续修改核心循环。
- 现有会话日志没有完整记录 ToolCall、ToolResult、动态上下文和 Skill 使用，无法为 xskill 式经验蒸馏提供可靠轨迹。

本次重构参考 DeepSeek Harness 的以下思想，但不复制其 TypeScript/Cordis 实现：

- 一切可变能力皆插件，核心循环保持稳定。
- 服务通过稳定接口发现，而不是依赖具体实现类。
- 注册是可撤销的副作用，插件卸载必须释放自己注册的资源。
- 持久化会话事件是事实源，模型可见内容必须能够从日志重建。
- 持久事件和运行时拦截事件分离。
- 工具调用经过统一、可扩展且拒绝单调的执行管线。
- 插件与工具可以按 Agent 作用域组合，不污染其他 Agent。
- 配置错误尽早、明确失败，不静默降级。

同时，本次重构将在该架构上实现一套受 xskill 启发的 Java 原生 Skill 演进闭环：

```text
SessionEvent 轨迹
  -> Trajectory Atom 语义切分
  -> Skill 聚类与候选贡献
  -> 候选 SKILL.md 生成
  -> 人工审核 / main-staging 灰度
  -> 运行评价与版本晋升
  -> SkillProvider 热加载复用
```

## 3. 目标

### 3.1 架构目标

1. 将 CodePilot 重构为轻量、Java 原生、面向能力接口的 Agent Harness。
2. 让 Agent Loop 只负责编排 Turn/Step 状态，不直接依赖具体模型、存储、压缩、Skill 或 SubAgent 实现。
3. 建立可挂载、可注销、依赖明确的插件运行时。
4. 建立追加式、类型化、可恢复的 SessionEvent 日志，并从日志投影模型历史和 TUI 展示。
5. 建立统一工具执行管线，将权限、Hook、超时、取消、结果处理、恢复和指标放到明确扩展点。
6. 支持全局、Profile 和单 Agent 三个层级的能力组合与限制。
7. 在迁移期间保留现有功能和旧会话的只读兼容能力。

### 3.2 Skill 演进目标

1. 直接消费 CodePilot 的规范 SessionEvent，不再为自身格式编写旁路猜测逻辑。
2. 将一次会话按用户意图拆成可独立评价的 TrajectoryAtom。
3. 把相似 Atom 聚合到已有 Skill，或创建受控的 baby Skill。
4. 达到候选贡献阈值后生成候选 Skill 版本，并保存完整来源信息。
5. 默认先人工审核；自动灰度只有在评价链路完成并显式启用后运行。
6. 使用客观运行信号和可选 LLM Judge 共同评价 Skill，不把单一模型自评分当作唯一事实。
7. 支持禁用、固定、回滚、拒绝和追踪 Skill 版本。
8. 保证生成 Skill 不能扩大调用 Agent 已有的工具权限。

### 3.3 工程目标

1. 所有新公共能力有接口契约、单元测试和至少一条集成测试。
2. 会话格式和 Skill 版本格式带显式版本号。
3. 关键链路可通过无真实 API Key 的 fake LLM 进行确定性测试。
4. 完成可复现的端到端演示：执行任务 -> 产生轨迹 -> 生成候选 Skill -> 审核激活 -> 新会话复用。
5. 在现有基准基础上补充插件运行时、会话投影和 Skill 演进的性能/正确性报告。

## 4. 非目标

以下内容不在本轮范围内：

1. 不在 Java 中复刻完整 Cordis，包括 TypeScript declaration merging、Cordis 配置表达式和 Host/Client 构建体系。
2. 不直接依赖 deepseek-harness 的 npm 包，也不要求 Node.js 才能运行 CodePilot。
3. 不直接嵌入或常驻运行 Python xskill；本轮实现 Java 原生的等价能力链路。
4. 不实现远程插件市场、自动下载并执行第三方 JAR、在线代码热替换或任意脚本插件。
5. 不允许生成的 Skill 自动获得新的工具、文件、网络或 Shell 权限。
6. 不以一次本地成功替代生产容量、稳定性或安全性结论。
7. 不在第一阶段自动覆盖正式 Skill；先建立候选审核和回滚能力。
8. 不重写 TUI 视觉层，不新增大型 Web 管控台；只增加必要命令和状态展示。
9. 不同时重写仓库中的 Go 实现；本规格以 `src/main/java` Java 实现为唯一交付范围。
10. 不承诺兼容 deepseek-harness 或 xskill 未来版本的内部协议。

## 5. 核心术语

| 术语 | 定义 |
|---|---|
| Harness | 驱动模型、工具、会话、上下文、权限和 Agent 生命周期的运行框架。 |
| Plugin | 向运行时注册一个或多个能力、监听器或策略的可卸载模块。 |
| Capability | 由稳定接口定义、可被替换或组合的运行能力。 |
| Provider | Capability 的具体实现。 |
| Consumer | 使用 Capability 的核心循环、工具或其他插件。 |
| Registration | 一次精确注册的所有权句柄，关闭后撤销该注册。 |
| Scope | 注册和可见性的边界，本轮支持 global、profile、agent。 |
| Profile | 一组有序插件、配置和限制的命名组合。 |
| Durable Event | 必须落盘、用于恢复和审计的 SessionEvent。 |
| Live Event | 只服务当前进程的拦截或通知事件，不作为恢复事实。 |
| Turn | 一个用户目标的处理周期，包含零个或多个 Step。 |
| Step | 一次模型请求以及该请求产生的工具调用。 |
| TrajectoryAtom | 一段单一用户意图对应的连续 SessionEvent 区间。 |
| SkillCandidate | 等待积累、审核或生成的 Skill 贡献集合。 |
| baby/main/staging | Skill 的草稿、正式和灰度候选状态。 |

## 6. 总体架构

```text
TUI / CLI
    |
    v
AgentRuntime ------------------------------------------------------+
    |                                                              |
    +-> AgentLoop                                                  |
    |     +-> PromptAssembly <- ContextContributor[]               |
    |     +-> LlmProvider                                          |
    |     +-> ToolRuntime <- ToolPipeline                          |
    |     +-> CompactionProvider                                   |
    |     +-> SubAgentRuntime                                      |
    |                                                              |
    +-> RuntimeEventBus (live interception/notification)           |
    |                                                              |
    +-> SessionEventLog (durable source of truth) -----------------+
             +-> ModelHistoryProjection
             +-> TranscriptProjection
             +-> RecoveryProjection
             +-> TelemetryProjection
             +-> SkillEvolution Pipeline
```

### 6.1 稳定核心

以下内容属于稳定核心，不作为普通插件动态替换：

- Turn/Step 状态机和序号规则。
- SessionEvent envelope、追加约束和格式版本校验。
- Plugin 生命周期与 Registration 所有权规则。
- Scope 合并和权限不扩张规则。
- Tool Pipeline 的阶段顺序。
- 取消信号的传播语义。
- 必需事件未知时拒绝恢复的安全规则。

### 6.2 可插拔能力

以下能力通过接口和插件提供：

- `LlmProvider`
- `SessionStore`
- `ContextContributor`
- `ToolProvider`
- `ToolPolicyProvider`
- `CompactionProvider`
- `MemoryProvider`
- `SkillProvider`
- `SubAgentProvider`
- `SandboxProvider`
- `TelemetryProvider`
- Skill Evolution 相关 Provider

## 7. 插件运行时规格

### 7.1 基础接口

计划提供下列最小接口：

```java
public interface CodePilotPlugin {
    PluginDescriptor descriptor();
    Registration mount(PluginContext context) throws Exception;
}

public interface Registration extends AutoCloseable {
    @Override
    void close() throws Exception;
}
```

`PluginDescriptor` 至少包含：

- `id`
- `version`
- `requires`：必需服务或插件 ID
- `optional`：可选依赖
- `scopeSupport`
- `configType`

### 7.2 服务注册

- 服务以接口类型加可选名称注册。
- 单例能力重复注册默认失败；多实现能力使用命名 Provider Registry。
- `register()` 必须返回精确 `Registration`，只能撤销本次注册。
- 依赖缺失、重复名称、错误配置在挂载阶段失败，不进入半工作状态。
- 多插件挂载失败时，按已挂载顺序逆序回滚。
- `close()` 必须幂等；多次关闭不重复释放资源。

### 7.3 生命周期

```text
DISCOVERED -> VALIDATED -> MOUNTING -> ACTIVE -> STOPPING -> STOPPED
                                  \-> FAILED
```

- 本轮仅支持 classpath 内置插件和 `ServiceLoader` 发现的受信任插件。
- 不执行网络下载的 JAR。
- 插件负责关闭自己创建的线程、定时任务、文件句柄、监听器和工具注册。
- Runtime 关闭采用子作用域优先、插件逆序卸载。

### 7.4 Profile 和 Scope

Profile 是有序插件组合，例如：

```yaml
profile: coding
plugins:
  - session-jsonl
  - llm-openai-compatible
  - context-instructions
  - memory-local
  - skill-local
  - tool-filesystem
  - tool-shell
  - policy-default
  - compaction-summary
  - subagent-in-process
  - subagent-worktree
```

Scope 合并顺序：

```text
global -> profile -> agent
```

后层可以覆盖普通配置和命名 Provider，但权限限制采用交集/单调收紧：

- 子作用域可以减少工具，不能越过父作用域增加受限工具。
- Skill 的 `allowed_tools` 与 Agent 当前允许工具取交集。
- SubAgent 默认继承父 Agent 权限，再叠加自身限制。
- Agent 私有工具只对该 Agent 可见，并随 Agent Scope 注销。

## 8. SessionEvent 事件溯源规格

### 8.1 事实源原则

规范 SessionEvent 日志是会话恢复、模型上下文、TUI、Fork、评测和 Skill 演进的共同事实源。

核心不变量：

> 任何进入模型请求的消息、系统提示、工具 Schema 和动态上下文，都必须能够从 SessionEvent 日志和确定性代码重建。

### 8.2 Event Envelope

每行一个 JSON 对象：

```json
{
  "format_version": 1,
  "session_id": "...",
  "seq": 42,
  "time": 1780000000000,
  "type": "tool/result",
  "ignorable": false,
  "data": {}
}
```

要求：

- `seq` 从 0 开始连续递增。
- 事件写入后不可原地修改。
- `data` 必须可无损 JSON 序列化。
- 未识别且 `ignorable=false` 的事件导致恢复失败；不能静默跳过。
- 未识别且 `ignorable=true` 的纯观测事件可以跳过。
- Event 类型字段使用字符串稳定名，不使用 Java 类全名作为磁盘协议。

### 8.3 第一版事件词汇

会话与状态：

- `session/started`
- `session/resumed`
- `session/ended`
- `turn/started`
- `turn/ended`
- `step/started`
- `step/ended`
- `request/header`
- `request/context`

模型表面：

- `user/message`
- `context/injected`
- `assistant/chunk`（可配置是否持久化）
- `assistant/message`
- `tool/call`
- `tool/result`

Agent 能力：

- `permission/requested`
- `permission/resolved`
- `skill/invoked`
- `plan/changed`
- `todo/changed`
- `subagent/created`
- `subagent/status`
- `subagent/completed`

上下文管理：

- `compaction/started`
- `compaction/summary`
- `compaction/ended`
- `tool-result/replaced`

故障与观测：

- `request/failed`
- `request/retried`
- `tool/metric`
- `usage/reported`

### 8.4 Projection

- `ModelHistoryProjection`：生成真实 LLM 消息，保证 tool_use/tool_result 配对。
- `RequestHeaderProjection`：恢复模型、系统提示和工具 Schema 快照。
- `TranscriptProjection`：生成人类可读对话，不显示内部非表面事件。
- `RecoveryProjection`：恢复当前计划、Skill、压缩表面和待处理状态。
- `TelemetryProjection`：聚合 Token、工具成功率、延迟和重试。

Projection 必须是纯读取或增量折叠，不反向修改历史事件。

### 8.5 持久化和迁移

新格式路径：

```text
.codepilot/sessions/<session-id>.events.jsonl
```

旧格式：

```text
.codepilot/sessions/<session-id>.jsonl
```

迁移策略：

- 新会话只写 `.events.jsonl`。
- 旧 `.jsonl` 由 `LegacySessionAdapter` 只读转换为有限事件。
- 旧日志缺少工具和请求信息，迁移结果必须标记 `lossy=true`，不能伪造成完整轨迹。
- 不长期双写两套事实源。
- 在新恢复链路稳定前保留旧读取实现；移除前必须有独立 Spec 变更。

## 9. Live Event 与 Agent Loop 规格

### 9.1 Durable 与 Live 分离

Durable Event 记录已经发生的事实；Live Event 用于拦截或观察进行中的动作。

第一版 Live 扩展点：

```text
agent/pre-step
agent/pre-request
agent/request-error
agent/turn-stopping
tools/pre-execute
tools/execute
tools/post-execute
tools/result
session/event
```

### 9.2 Turn/Step 定义

- Turn 在领取一个用户目标时开始，在没有待执行工具、Steering 或后续 Step 时结束。
- Step 是一次模型请求和该请求产生的工具调用集合。
- 被权限策略拒绝的请求仍然结束一个可审计 Turn，但可以没有 Step。
- 工具结果要求模型继续时创建下一 Step，不创建新的 Turn。
- 取消、错误、超限和人工中断必须有明确 `turn/ended.reason`。

### 9.3 Inbox

统一输入队列区分：

- `FOLLOW_UP`：新的 Turn。
- `STEER`：尽快进入当前 Turn 的下一 Step。
- `INJECT`：只为下一次模型请求提供上下文，不主动唤醒空闲 Agent。

每条输入有稳定 MessageId，支持追加、替换、移除和领取记录。第一版可先实现单进程队列，但状态变化要可测试并能投影到事件日志。

## 10. 工具执行管线规格

固定阶段：

```text
resolve + validate arguments
  -> pre-execute policy (allow / deny / ask)
  -> monotonic guards (only deny)
  -> around-execute (timeout / retry / trace / metrics)
  -> tool body
  -> post-execute (normalize / enrich / replace / block)
  -> finalize model-facing content
  -> immutable tools/result notification
  -> durable tool/result SessionEvent
```

### 10.1 执行对象

`ToolExecution` 至少包含：

- `callId`
- `rootCallId`
- `toolName`
- 已校验参数
- `agentId`
- `scopeId`
- `CancellationToken`
- 不可伪造的内部 execution identity

### 10.2 决策语义

- `ALLOW`：继续。
- `DENY(reason)`：拒绝并形成模型可见错误结果。
- `ASK(description)`：向交互层请求批准；没有交互 Provider 时按拒绝处理。
- Guard 只能返回拒绝或不处理，不能覆盖已有拒绝。
- Hook 不再拥有一条绕过 PermissionChecker 的独立执行通道。

### 10.3 现有能力迁移

- `HookEngine` -> Pre/Post Tool Interceptor。
- `PermissionChecker` -> Policy + Monotonic Guard。
- `ToolExecutionPolicy` -> Timeout/Concurrency Around Interceptor。
- `RecoveryState` 文件读取快照 -> Post Tool Observer；后续逐步改为可恢复事件投影。
- 10,000 字符返回截断 -> Result Finalizer，并与 `ToolResultBudget` 分层。
- `StreamingExecutor` 的只读并发、写操作串行语义保留。

## 11. Capability 接口规格

### 11.1 LLM

`LlmProvider` 统一流式事件、Token Usage、模型能力和 Context Window 元数据；Anthropic、OpenAI、OpenAI Compatible 作为命名 Provider 注册。

### 11.2 Prompt 与 Context

`PromptAssembly` 聚合有序 `ContextContributor`：

```text
BaseInstructions
ProjectInstructions
Memory
RelevantRecall
ActiveSkills
PlanMode
DeferredToolCatalog
MCPInstructions
InjectedContext
```

每个 section 必须有稳定 ID、优先级、预算策略和来源；最终渲染结果写入 `request/header`。

### 11.3 Compaction

`CompactionProvider` 不属于 Agent Loop 固定实现。第一版提供 `SummaryCompactionProvider`，复用现有 `ContextCompactor` 行为，并将压缩开始、摘要、替换范围、来源事件和结束状态写入日志。

压缩边界必须保持 ToolCall/ToolResult 配对，不能产生孤立工具结果。

### 11.4 SubAgent

`SubAgentProvider` 是命名多实现能力：

- `in-process`
- `background`
- `fork`
- `team`
- `worktree`

Provider 显式声明：

- 是否支持工具过滤
- 是否支持最大深度
- 是否支持 Persona
- 是否支持结构化输出
- 是否支持继续对话
- 是否提供独立 Worktree/Sandbox

不支持的请求必须在启动前失败，不能接受后静默忽略。

### 11.5 Skill

`SkillProvider` 负责发现、读取、激活和列出 Skill；`SkillExecutor` 负责 inline/fork 执行；`SkillPolicy` 负责工具限制和版本路由。

当前项目的 Skill 主链必须收敛到：

```text
SkillProvider.resolve(name)
  -> SkillPolicy.selectVersion(session, skill)
  -> SkillExecutor.executeInline/executeFork
  -> skill/invoked event
  -> tool restriction applied to agent scope
```

## 12. xskill 式 Skill 演进系统规格

### 12.1 设计选择

本轮不把 Python xskill 当作旁路守护进程，而是将其核心思路拆成 Java 插件。原因：

- 直接复用规范 SessionEvent，避免重复解析和信息丢失。
- Skill 版本选择、作用域和权限可以使用同一套 Runtime。
- 减少 Java/Python 双进程部署和状态一致性问题。
- 能把实现作为 CodePilot 自身架构能力，而不是第三方服务包装。

保留未来 `ExternalSkillEvolutionProvider` 对接外部 xskill server 的可能，但不在本轮实现。

### 12.2 插件组成

```text
TrajectorySourcePlugin
TrajectoryRedactionPlugin
TrajectoryAtomizerPlugin
SkillClustererPlugin
SkillCandidateStorePlugin
SkillSynthesizerPlugin
SkillVersionStorePlugin
SkillReviewPlugin
SkillCanaryPlugin
SkillEvaluationPlugin
SkillInstallationPlugin
```

### 12.3 TrajectoryAtom

```java
record TrajectoryAtom(
    String atomId,
    String sessionId,
    long startSeq,
    long endSeqExclusive,
    String intent,
    String summary,
    List<String> tags,
    List<SkillUsageRef> usedSkills,
    OutcomeSignals outcome,
    List<Long> sourceEventSeqs
) {}
```

要求：

- 区间按 SessionEvent seq 表示，左闭右开。
- 同一会话 Atom 连续、无重叠；有意义的模型可见区间不能静默丢失。
- 切分以用户意图变化为主，不因单纯工具切换而切分。
- 原始事件保持不变，Atom 只保存引用和派生元数据。
- Atomizer 解析失败进入可重试错误状态，不生成伪造 fallback Atom。

### 12.4 候选聚类

Clusterer 输入当前 Atom 与 Skill 摘要目录，输出：

- 归入现有 Skill；
- 归入 baby Skill；
- 创建新的 baby Skill；
- 标记不适合蒸馏及明确原因。

候选贡献分采用 1-10，默认晋升阈值为累计 10，但属于可配置初始值，不是生产最优结论。

创建新 Skill 的默认门槛为单 Atom 贡献分不低于 7，避免低价值 Skill 泛滥。评分、阈值和路由决定全部落盘并可审计。

### 12.5 Skill 生成

SkillSynthesizer 读取候选 Atom、相关 SessionEvent 和当前 Skill 版本，生成：

- `SKILL.md`
- 可选 `references/`
- 可选 `scripts/`
- `manifest.json`

生成规则：

- 不捏造未在来源事件中出现的命令、路径、测试结果或能力。
- 每个事实型步骤必须能追踪到 `sourceEventSeqs`。
- `allowed_tools` 只能从来源中实际使用且当前 Profile 允许的工具中选择。
- 生成脚本默认不执行，只在审核或独立沙箱验证中运行。
- 新内容先进入 baby 或 staging，不直接覆盖 main。

### 12.6 版本存储

不为每个 Skill 创建嵌套 Git 仓库。采用内容寻址的不可变版本目录：

```text
.codepilot/skill-evolution/
  atoms/
  candidates/
  skills/<skill-name>/
    manifest.json
    versions/<version-id>/
      SKILL.md
      references/
      scripts/
    evaluations.jsonl
    decisions.jsonl
```

`version-id` 由规范化内容摘要生成。`manifest.json` 记录 main、staging、baby、pinned、disabled 和来源。

激活后的版本通过 `SkillInstallationPlugin` 物化到：

```text
.codepilot/skills/<skill-name>/
```

物化写入采用临时目录加原子替换；Windows 无法原子替换时必须保留旧版本并明确失败。

### 12.7 审核与灰度

默认流程：

```text
baby/candidate -> manual review -> main
```

开启自动灰度后：

```text
main + staging
  -> deterministic routing
  -> collect evaluations
  -> promote / reject / timeout
```

路由使用稳定哈希：

```text
hash(sessionId + skillName + stagingVersion)
```

同一会话对同一 Skill 固定版本。初始配置建议：staging 20%，main/staging 各至少 5 个有效样本，最长持有 14 天；这些全部是配置项。

### 12.8 评价信号

客观信号优先：

- 任务是否正常完成
- 工具成功/失败/超时/取消数
- 无效重复调用和收敛保护触发次数
- 编译、测试、验证命令结果
- 用户明确修正、否定或撤销
- Token、耗时和重试次数
- 是否发生权限拒绝或安全告警

可选 LLM Judge 只能读取脱敏后的 Atom，输出分数和理由；它不能单独决定晋升。

默认决策使用配置化加权分，并要求：

- 两侧样本满足门槛；
- staging 没有新增严重安全失败；
- staging 综合分不低于 main；
- 没有人工 pin/disable/reject 覆盖。

### 12.9 隐私与安全

- 蒸馏前运行凭证、私钥和常见 Token 脱敏。
- 默认不把完整源代码发送给额外 Judge；Atomizer/Synthesizer 只读取完成任务所需事件区间。
- 记录脱敏规则版本和是否发生替换，不记录被替换秘密。
- Skill 中的 Shell、写文件和网络步骤视为高风险，需要审核标记。
- 生成 Skill 不得绕过 Tool Pipeline、PermissionChecker、Sandbox 或人工确认。
- 任何自动晋升都可以全局关闭。

## 13. 配置规格

配置加入以下顶层区域，具体字段在实现前由类型化配置类确定：

```yaml
runtime:
  profile: coding
  plugins: []

session:
  format_version: 1
  persist_chunks: false

tool_pipeline:
  max_read_concurrency: 8

skill_evolution:
  enabled: false
  auto_generate: false
  auto_canary: false
  candidate_threshold: 10
  new_skill_min_score: 7
  canary_probability: 0.2
  canary_min_samples: 5
  canary_max_days: 14
```

原则：

- 默认关闭自动生成和自动灰度，避免升级后隐式改变用户数据。
- 数值配置必须校验范围，错误配置启动失败。
- API Key 仍只从安全配置或环境变量读取，不能进入事件日志。

## 14. CLI/TUI 最小交互面

本轮只增加必要命令：

```text
/plugins                 查看插件与服务状态
/profile                 查看当前 Profile 和能力
/skills                  查看已安装 Skill
/skill-review            查看候选 Skill
/skill-diff <name>       比较 main/staging/candidate
/skill-promote <name>    人工晋升
/skill-reject <name>     拒绝候选
/skill-pin <name>        固定版本
/skill-disable <name>    禁用 Skill
/skill-history <name>    查看版本和来源
/evolution-status        查看蒸馏队列和失败原因
```

写操作继续经过现有命令确认/权限设计，不通过聊天 Prompt 暗中执行。

## 15. 可观测性

最小指标：

- Plugin 挂载/卸载成功和耗时
- Active service/provider 数
- Turn/Step 数和结束原因
- LLM 请求成功率、重试、Token 和延迟
- Tool 成功/失败/超时/取消和 P50/P95
- SessionEvent 写入、恢复、投影失败
- Atom 切分成功/失败/重试
- Candidate 数量和晋升进度
- Skill 生成、审核、灰度、晋升和拒绝
- main/staging 分侧效果与安全失败

指标由 `TelemetryProvider` 消费 Live/Durable Event，不让 Agent Loop 直接写报表。

## 16. 兼容性和迁移策略

### 16.1 行为兼容

重构前后需要保持：

- Anthropic、OpenAI、OpenAI Compatible Provider 可用。
- 现有基础工具、MCP、Plan Mode、Hook、Permission、ContextCompactor、Memory、Skill、SubAgent 和 Worktree 功能不倒退。
- 只读工具并发、写/命令工具串行的默认语义不变。
- 现有取消、超时和 TaskConvergenceGuard 行为有覆盖测试。

### 16.2 渐进迁移

采用绞杀式迁移，不进行一次性全量重写：

1. 先建立插件运行时和适配现有组件。
2. 再引入 SessionEvent 日志和投影，保留旧 Session 只读适配。
3. 再把 StreamingExecutor 迁移到 Tool Pipeline。
4. 再瘦身 Agent Loop，逐个抽离 Capability。
5. 最后在稳定事件日志上启用 Skill Evolution。

每一阶段必须保持可构建、可运行、可回滚。

## 17. 测试策略

### 17.1 单元测试

- Plugin 依赖、重复注册、回滚、幂等注销。
- Scope 合并、工具限制交集、私有注册释放。
- SessionEvent 格式、序号、未知事件、JSON 可序列化。
- ModelHistoryProjection 与 ToolCall/ToolResult 配对。
- Tool Pipeline 各阶段顺序、拒绝单调性和取消传播。
- Atom 区间连续性、聚类阈值和来源追踪。
- Skill 版本内容寻址、原子安装和回滚。
- Canary 稳定分流、样本门槛、人工覆盖。

### 17.2 集成测试

- fake LLM 完成一个含工具调用的多 Step Turn。
- 写入 SessionEvent 后关闭并恢复，重建请求等价。
- Skill 激活后工具可见性与执行权限一致。
- SubAgent Scope 不泄漏工具或监听器。
- 旧 Session 通过 Legacy Adapter 可读取并标记 lossy。
- 从规范轨迹生成候选 Skill，审核后被新会话加载。

### 17.3 快照与回放

为关键场景保存无密钥 JSONL fixture：

- 普通问答
- 单工具调用
- 并行只读工具
- 权限询问/拒绝
- 上下文压缩
- 取消和重试
- SubAgent + Worktree
- Skill 生成与激活

回放必须产生确定性的模型请求投影和人类 Transcript。

### 17.4 回归与基准

至少执行：

```text
gradlew.bat test
gradlew.bat shadowJar
gradlew.bat javaPerformanceBenchmark
gradlew.bat teamCoordinationBenchmark
```

新增基准不得把一次本地数据表述为生产吞吐；报告环境、样本、次数和限制。

## 18. 完成标准

本项目只有在以下条件全部满足时才算完成：

1. `tasks.md` 所有范围内任务均已勾选，或通过 Spec 变更明确移出范围。
2. `checklist.md` 全部通过，并附命令、测试报告或可查看产物。
3. Agent Loop 不再直接构造具体 Memory、Skill、Compaction、SubAgent 或 Tool Policy 实现。
4. 模型可见请求可以从新 SessionEvent 日志重建，并有自动化不变量测试。
5. Tool Pipeline 的可见性、权限、取消、超时、结果和审计使用同一执行入口。
6. 插件与 Agent Scope 可精确注销，无线程、工具、监听器或权限泄漏。
7. xskill 式流水线完成一条真实端到端演示，生成物带来源、审核和回滚信息。
8. 默认配置不自动上传轨迹、不自动执行生成脚本、不自动晋升 Skill。
9. 旧会话读取和现有核心功能通过回归测试。
10. README、架构文档、配置示例和演示说明与实现一致。

## 19. 关键决策与权衡

| 决策 | 选择 | 放弃/代价 | 原因 |
|---|---|---|---|
| 插件框架 | Java 接口 + ServiceLoader + 显式 PluginManager | 不复制 Cordis 动态能力 | 保持 Java 原生、易理解、可测试。 |
| 会话模型 | 追加式 Event Log 为事实源 | 比简单消息 JSONL 更复杂 | 支撑恢复、Fork、审计、评测和蒸馏。 |
| 持久化 | JSONL v1，后续可插拔 Store | 第一版不直接上数据库 | 保留可读性和现有项目风格。 |
| xskill 集成 | Java 原生插件化重实现 | 不直接复用 Python 成熟代码 | 避免双运行时和两套权限/状态。 |
| Skill 版本 | 内容寻址目录 + manifest/events | 不使用每 Skill 嵌套 Git | Windows 和 Java 部署更简单，仍可回滚审计。 |
| 上线策略 | 人工审核默认，自动灰度可选 | 自动化速度较慢 | 防止错误经验直接污染正式 Skill。 |
| 评价 | 客观信号 + 可选 Judge | 需要更多事件和测试探针 | 降低纯 LLM 自评偏差。 |
| 插件来源 | 受信任 classpath/ServiceLoader | 不支持在线市场 | 控制供应链和任意代码执行风险。 |
| 迁移方式 | 分阶段适配现有组件 | 需要临时兼容层 | 避免大爆炸重写导致功能倒退。 |

## 20. 参考原则

- DeepSeek Harness：Everything is a Plugin、可逆注册、Scope、Capability Seam、SessionEvent 事实源和统一 Tool Pipeline。
- xskill：Trajectory -> Atom -> Candidate -> Skill -> Canary -> Evaluation 的经验蒸馏链路。
- CodePilot 当前实现：优先复用已有 Agent、StreamingExecutor、ContextCompactor、MemoryManager、SkillCatalog、SkillExecutor、AgentTool、WorktreeManager 和评测基础，不平行重造已有能力。
