# CodePilot 当前运行时基线

状态：M0 基线  
记录日期：2026-08-15  
适用范围：插件化 Harness 与 Skill Evolution 重构前的 Java 运行时

本文档只记录当前源码能够证明的行为。后续里程碑以此判断兼容性回归，不将设计类、局部测试或规划能力描述成主链已实现能力。

## 1. 验证环境

| 项目 | 基线值 |
| --- | --- |
| 操作系统 | Windows 10 10.0 |
| 处理器 | 12 logical processors |
| Gradle Toolchain | Eclipse Temurin 21.0.11 |
| 系统默认 `JAVA_HOME` | Microsoft JDK 11.0.31 |
| 构建入口 | `gradlew.bat` / Gradle 8.13 |
| Java 主程序 | `com.codepilot.CodePilot` |
| Git 元数据 | 当前副本的 `.git` 为空目录，不能执行 status/diff |

Gradle 的 Java 21 Toolchain 可以完成构建，但直接运行 Gradle Wrapper 时会先由系统 JDK 11 启动。为了避免本机 Toolchain 探测偶发停滞，后续验证命令显式将 `JAVA_HOME` 指向 Temurin 21。

## 2. 启动、配置和 Provider 初始化

当前调用链：

```text
CodePilot.main(args)
  -> 配置路径：args[0] > CODEPILOT_CONFIG > 分层默认路径
  -> ConfigLoader.load
  -> new CodePilotModel(providers, mcpServers, hooks)
  -> Program.run
  -> 用户选择 Provider
  -> CodePilotModel.initializeProvider
       -> MemoryManager / PromptBuilder
       -> LlmClient.create(protocol)
       -> ToolRegistry.createDefault + 手工注册扩展工具
       -> PermissionChecker / Session / FileHistory
       -> Agent
       -> MCP 虚拟线程连接和工具注册
       -> 项目级 SkillCatalog 和 Slash Command
```

已实现行为：

- 未指定显式配置时依次合并用户、项目和本地 YAML；Provider 列表由后层整体覆盖，MCP 按名称覆盖，Hook 追加。
- 支持 `anthropic`、`openai`、`openai-compat` 三种协议。
- Provider 选择后才创建 LLM Client、Tool Registry、Agent 和会话。
- MCP 在虚拟线程异步连接，成功后直接向共享 `ToolRegistry` 注册工具。

已知缺口：

- 初始化工作集中在 `CodePilotModel.initializeProvider()`，组件生命周期、失败回滚和关闭顺序不统一。
- 工具和能力通过构造器/setter 手工拼装，没有统一 Service/Plugin 容器。
- 配置中的 `permissionMode` 没有在该初始化路径中使用，`PermissionChecker` 固定从 `DEFAULT` 启动。

## 3. Agent Loop 语义

一次用户请求由 TUI 先写入 `ConversationManager` 和旧 Session JSONL，再调用 `Agent.run()`。`run()` 创建容量为 64 的事件队列和一个虚拟线程。

每次 Iteration 当前顺序：

1. 检查最大迭代数、线程中断和取消标记。
2. 拉取后台 SubAgent/Team 通知并注入 system reminder。
3. 计算当前可见工具 Schema，并应用 Team coordinator 工具过滤。
4. 尝试自动压缩；异常被忽略。
5. 注入 deferred tool 名称和 Plan Mode reminder。
6. 对工具结果应用 `ToolResultBudget`，再调用 `LlmClient.stream()`。
7. 用 `StreamContractValidator` 校验流事件并向 TUI 转发增量事件。
8. 处理 context-too-long、rate-limit 和 max-output 恢复。
9. 将 Assistant 文本、Thinking 和 ToolUse 写入内存 Conversation。
10. 没有工具调用时发出 `LoopComplete(iteration)` 并结束；该终止 Iteration 不发 `TurnComplete`。
11. 有工具调用时先经过 `TaskConvergenceGuard`，再交给 `StreamingExecutor`。
12. ToolResult 作为 user-role tool-result message 写回 Conversation，发出 `TurnComplete`，进入下一 Iteration。

Turn 是一次用户请求对应的完整 Agent Loop；Iteration 是其中一次模型请求及可选工具批次。当前事件命名仍将 Iteration 称为 `turn`，是后续类型化事件迁移需要消除的语义歧义。

测试证据：

- `AgentLoopCharacterizationTest` 固化普通回答、单工具、多工具和硬权限拒绝。
- `AgentCancellationTest` 固化流等待期间取消。
- `AgentConvergenceTest` 固化重复工具调用告警和终止。

已知缺口：

- `Agent` 同时负责提示注入、压缩、流协议、重试、工具编排、会话关联和完成判定。
- 多处 best-effort 异常被直接忽略，缺少统一事件和诊断上下文。
- TUI 和 Agent 分别维护展示、Conversation 与旧 Session，尚无共同事实源。

## 4. StreamingExecutor 当前顺序

批次级行为：

- READ 工具使用虚拟线程，受 `maxReadConcurrency` 信号量限制。
- WRITE/COMMAND/未知工具在另一虚拟线程执行器中按输入顺序逐个等待。
- 当前实现先完成全部 READ，再执行全部非 READ；最终结果恢复为原始调用顺序。
- 每个输入调用必须产生一个结果，包括未知工具、异常、超时和取消。

单工具当前执行顺序：

```text
cancel check
  -> registry lookup
  -> pre-tool Hook（可拒绝）
  -> PermissionChecker（ALLOW / DENY / ASK）
  -> tool.execute
  -> ReadFile recovery snapshot
  -> 10,000 字符输出截断
  -> post-tool Hook
  -> ToolResultEvent
```

已知缺口：

- Hook、权限、工具主体、恢复快照、截断和指标为硬编码顺序，不能由插件组合。
- pre Hook 在权限检查之前运行；post Hook 只在进入工具主体的路径运行。
- 超时通过 Future cancel 实现；忽略中断的工具可能在结果返回后继续占用后台线程。
- Permission/Hook 拒绝与普通工具错误共用 `isError`，缺少稳定的类型化原因。

测试证据：`StreamingExecutorReliabilityTest` 覆盖并发上限、顺序、异常隔离、超时、取消和非协作工具。

## 5. Session 与 Compaction

当前 Session 是 `.codepilot/sessions/<sessionId>.jsonl`：

- 普通记录只保存 `role/content/ts`。
- `compact_boundary` 的 content 内嵌 summary 和近期保留消息。
- 读取时跳过坏行；恢复时使用最后一个有效 boundary，否则回放普通文本。
- Assistant 的 Thinking、ToolUse、ToolResult、动态 Context、工具 Schema 和失败原因没有完整持久化。

Compaction 是两层机制：

- Layer 1 通过 `ToolResultBudget` 将大工具结果替换为稳定摘要并把全文落盘。
- Layer 2 由 `ContextCompactor` 生成摘要，保留近期尾部，并可写入 `compact_boundary`。
- `RecoveryState` 只保存近期 ReadFile 内容和已调用 Skill，用于压缩后重新附加，不是持久任务状态。

测试证据：`SessionManagerTest`、`ContextCompactorTest`、`RecoveryAttachmentTest`、`ToolResultBudgetTest` 和 ReplacementRecords 测试。

## 6. Memory

- `MemoryManager` 从用户级和项目级 JSON 加载长期记忆。
- 首轮对话可把已有 memory 注入 Conversation。
- 发送用户消息时，`MemoryRecall` 在虚拟线程预取，主链最多等待 3 秒；预取线程自身上限 8 秒。
- 会话结束后由 TUI 触发异步提取，属于 best-effort 行为。
- `CODEPILOT.md`/`CLAUDE.md` 类项目指令由 `MemoryManager.loadInstructions()` 加载后交给 Agent 注入。

已知缺口：Memory 的加载、召回和提取不是统一 Capability，失败没有规范 Durable Event。

## 7. Skill

当前已实现：

- `SkillCatalog` 能解析 `skill.yaml + prompt.md` 或带 YAML frontmatter 的 `SKILL.md`。
- `loadCatalog()` 设计了 builtin、user、project 三层覆盖和 body hot reload。
- TUI 实际初始化只创建空 Catalog，再加载项目 `.codepilot/skills`；未调用三层 `loadCatalog()`。
- 每个项目 Skill 被注册成 Slash Command，调用时把 prompt body 和 args 作为用户消息交给 Agent。

设计存在但未接入主链：

- `SkillExecutor.executeInline()` 支持参数替换、allowed-tools、Active Skill 和 RecoveryState 记录。
- `SkillExecutor.executeFork()` 支持 parent seed、工具白名单和 model override。
- 主 TUI 调用 Skill 时没有经过 `SkillExecutor`，因此上述 mode、allowed-tools、fork-context 和 model 语义不生效。

这是 M6 必须消除的主要“设计存在、运行时未实现”差距。

## 8. SubAgent、Team 与 Worktree

SubAgent：

- `Agent` 工具可以运行同步定义型 SubAgent、后台 SubAgent、Conversation Fork 或 Team member。
- 定义从 builtin、用户目录和项目目录加载；工具通过 `ToolFilter` 过滤。
- 后台任务由 `SubAgentTaskManager` 在内存跟踪，完成通知在父 Agent 下一 Iteration 注入。
- 同步 SubAgent 可以创建隔离 Git Worktree；有变更时保留，无变更时清理。

Team：

- `TeamManager` 支持 in-process/TMUX 两种模式，文件邮箱负责消息传递。
- Lead 在存在 Team 时通过 `Coordinator` 限制可见工具。
- `SharedTaskStore` 提供文件持久化和同步 claim/update。

Worktree：

- `WorktreeManager`/`AgentWorktree` 调用 Git CLI 创建、列出和删除 Worktree。
- `WorktreeConflictDetector` 进行文件级 fail-closed 冲突检查，不宣称覆盖跨文件语义冲突。
- 当前工作副本没有有效 Git 元数据，因此本仓库内交互式 Worktree 功能不可直接使用；基准在临时 Git 仓库中验证。

测试证据：`SubAgentTaskManagerCharacterizationTest`、`TaskListCoordinationTest`、`FileMailBoxTest`、`WorktreeConflictDetectorTest` 和 Team/Worktree benchmark。

## 9. M0 构建与基准证据

### 重构前命令结果

| 命令 | 结果 | 证据 |
| --- | --- | --- |
| `gradlew.bat test --no-daemon --console=plain` | BUILD SUCCESSFUL，17s；当时任务均 up-to-date | Gradle 控制台基线记录 |
| `gradlew.bat shadowJar --no-daemon --console=plain` | BUILD SUCCESSFUL，36s | `build/libs/codepilot.jar` |
| `gradlew.bat javaPerformanceBenchmark --no-daemon --console=plain` | BUILD SUCCESSFUL，45s | `docs/benchmarks/java-performance-report.md` 和 JSON |
| `gradlew.bat teamCoordinationBenchmark --no-daemon --console=plain` | BUILD SUCCESSFUL，38s | `docs/benchmarks/team-coordination-report.md` 和 JSON |

Fat JAR 基线：99,987,554 bytes，SHA-256 `9B87BED07086CF39E757E40AA02B1E53CDE22DA899D13644E2768CC4B1C8C606`。

关键性能基线：

- Tool Schema 按需加载使本基准 payload 减少 98.76%。
- 20 个 50ms READ 工具在并发 8 时 p50 185.76ms，观测峰值 8。
- 弹性工具批次结果完整率与预期结果准确率均为 100%。
- 权限样本 110，危险/逃逸样本阻断率 100%，安全样本误拒绝率 0%。
- 8 个协调任务并行 p50 91.18ms，exact-once claim 100%。
- Worktree merge gate 检出 8 方共同修改 `shared.txt`，parent 保持不变。

这些数据只代表该机器、该样本和该次运行，不代表生产容量。

## 10. M0 行为覆盖矩阵

| 场景 | 自动化证据 |
| --- | --- |
| 普通问答 | `AgentLoopCharacterizationTest.ordinaryAnswerCompletesInOneIterationWithoutTurnComplete` |
| 单工具 | `AgentLoopCharacterizationTest.singleToolAddsResultThenRequestsASecondModelIteration` |
| 多工具 | `AgentLoopCharacterizationTest.multipleToolsProduceOneResultPerCallInInputOrder` |
| 权限硬拒绝 | `AgentLoopCharacterizationTest.hardPermissionDenialBecomesToolErrorAndNeverInvokesToolBody` |
| 压缩与恢复 | `ContextCompactorTest`、`RecoveryAttachmentTest`、`SessionManagerTest` |
| 取消 | `AgentCancellationTest`、`StreamingExecutorReliabilityTest.cancelledBatchStillReturnsExplicitResults` |
| SubAgent | `SubAgentTaskManagerCharacterizationTest` |

## 11. 后续迁移护栏

- M1 只增加插件运行时和适配挂载，不改变上述用户行为。
- M2 引入规范 SessionEvent 后，旧 Session 只读恢复必须继续工作。
- M3 重构 Tool Pipeline 时，结果顺序、并发上限、拒绝、超时和取消语义必须由新旧对比测试证明。
- M6 接入 `SkillExecutor` 后属于批准的行为补全，必须明确记录与当前 Slash Command 旁路的差异。
- 每个里程碑都运行全量测试和 `shadowJar`；性能结论必须与本节同环境基线比较。
