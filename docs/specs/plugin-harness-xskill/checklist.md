# CodePilot 插件化 Harness 与自演进 Skill 系统验证清单

状态：Draft 0.1  
关联规格：[`spec.md`](./spec.md)  
任务计划：[`tasks.md`](./tasks.md)

## 1. 验收规则

- 本清单用于全部实现后的最终验收，不替代各里程碑 Gate。
- 每个勾选项必须对应代码、测试、命令输出、日志、报告或人工审查记录。
- “本机运行过一次”不能证明并发、安全、恢复或生产容量。
- 如果某项不再适用，必须先更新 `spec.md` 的范围，不能直接标记完成。
- 最终验收记录应填写执行日期、环境、JDK、操作系统和关键配置。

## 2. 验收环境

- [x] 操作系统和版本已记录。
- [x] JDK 版本为 21+ 且已记录完整输出。
- [x] Gradle Wrapper 版本已记录。
- [x] 测试使用的模型 Provider/fake Provider 已记录且没有暴露 API Key。
- [x] 测试仓库状态、样本任务和基准参数已记录。
- [x] 所有外部服务依赖及其是否启用已记录。

## 3. Spec 与范围一致性

- [x] 实现目标与 `spec.md` 一致。
- [x] 没有私自引入完整 Cordis、Node 强依赖或 Python xskill 常驻依赖。
- [x] 没有实现未审批的远程插件下载/执行功能。
- [x] Java 是本轮唯一交付实现，Go 代码没有被无关重写。
- [x] 所有新增范围都有对应 tasks 和 checklist。
- [x] README/简历没有把计划能力写成已实现事实。

## 4. 插件运行时

### 4.1 注册与发现

- [x] 内置插件可以确定性发现和挂载。
- [x] 受信任 ServiceLoader 插件可以发现。
- [x] 插件 ID、版本和依赖可查询。
- [x] 缺失必需依赖时启动明确失败。
- [x] 循环依赖被检测并报告完整环路。
- [x] 重复单例服务和重复命名 Provider 被拒绝。
- [x] 配置类型或取值错误在挂载前/最早可判断点失败。

### 4.2 生命周期

- [x] 插件按依赖顺序挂载、逆序卸载。
- [x] 中途挂载失败会回滚已经挂载的插件。
- [x] Registration 精确撤销本次注册。
- [x] Registration 多次关闭幂等。
- [x] 插件卸载后工具、监听器、服务和后台任务均不可见。
- [x] Runtime 关闭后没有遗留非守护线程、文件句柄或定时任务。
- [x] 并发关闭不会重复释放或死锁。

## 5. Profile 与 Scope

- [x] global/profile/agent 合并顺序符合 Spec。
- [x] 普通配置覆盖与安全限制交集行为区分明确。
- [x] `coding` Profile 功能正常。
- [x] `plan` Profile 禁止写操作。
- [x] `review` Profile 禁止仓库修改。
- [x] `safe` Profile 对高风险操作请求确认。
- [x] `evaluation` Profile 使用固定、可复现配置。
- [x] Agent 私有注册不会泄漏到其他 Agent。
- [x] 子 Agent 不能扩大父 Agent 的工具权限。
- [x] Agent 结束后对应 Scope Layer 被回收。

## 6. SessionEvent 事实源

### 6.1 格式和写入

- [x] 新会话写入 `.events.jsonl`。
- [x] format_version、sessionId、seq、time、type、data 完整。
- [x] seq 从 0 连续递增。
- [x] 事件 data 只包含可无损 JSON 序列化数据。
- [x] 事件写入后不原地修改。
- [x] 未知必需事件拒绝恢复。
- [x] 未知 ignorable 事件可以安全跳过。
- [x] 文件尾部半行能够安全处理。
- [x] 中间损坏不会被静默跳过。
- [x] flush、checkpoint、close 行为有测试。

### 6.2 事件覆盖

- [x] session/turn/step 开始结束均有记录。
- [x] 用户输入有稳定 ID 和来源。
- [x] assistant 最终消息有记录。
- [x] tool/call 保存 callId、名称和原始参数。
- [x] tool/result 与 callId 一一对应。
- [x] request/header 能重建模型配置、系统提示和工具 Schema。
- [x] 动态 Memory/Skill/Plan/MCP/Injected Context 可以重建。
- [x] Skill 调用包含名称、版本、模式和工具限制。
- [x] Compaction 包含开始、摘要、替换范围、来源和结束状态。
- [x] SubAgent 包含父子关系、Provider、状态和结果。
- [x] Usage、重试、错误和取消有明确事件。

### 6.3 Projection 和恢复

- [x] ModelHistoryProjection 与原运行模型请求等价。
- [x] ToolCall/ToolResult 配对在恢复后保持完整。
- [x] TranscriptProjection 不暴露内部敏感事件。
- [x] RequestHeaderProjection 使用最后有效快照。
- [x] RecoveryProjection 恢复 Plan、Skill 和压缩表面。
- [x] Fork 的 lineage 和 seed 边界正确。
- [x] 原会话、Resume 和 Fork 不会重复消息。
- [x] 旧 `.jsonl` 可以读取并明确标记 lossy。
- [x] lossy 旧会话默认不参与自动 Skill 蒸馏。
- [x] 新会话没有长期双写旧/新两套事实源。

## 7. Agent Loop 与 Inbox

- [x] Agent Loop 只依赖 Capability 接口。
- [x] Turn 和 Step 定义与事件顺序一致。
- [x] 一个 Turn 可以包含多个 Tool Step。
- [x] 无工具回复正常结束 Turn。
- [x] 被拒绝输入有可审计 Turn 结束原因。
- [x] FOLLOW_UP 创建新 Turn。
- [x] STEER 进入当前/最近下一 Step。
- [x] INJECT 不主动唤醒空闲 Agent。
- [x] 输入替换、移除、领取和取消行为有测试。
- [x] `turn-stopping` 可以通过数据决定继续或停止。
- [x] 取消后新输入不会被旧取消信号误杀。
- [x] Agent 最终能收敛到 idle/ended，不残留半活动状态。

## 8. Tool Pipeline

### 8.1 单一入口

- [x] 所有模型工具调用只经过 ToolRuntime。
- [x] Skill、SubAgent、MCP 和普通工具使用同一权限执行入口。
- [x] Schema 可见性和执行查找使用同一个 resolved ToolDefinition。
- [x] 直接调用不可见/未允许工具会被拒绝，而不是只隐藏 Schema。

### 8.2 阶段顺序

- [x] 参数解析和校验只执行一次。
- [x] pre-execute 在 Tool body 前运行。
- [x] monotonic guard 在可扩展 pre policy 后运行。
- [x] around-execute 包含 timeout/cancel/trace/metrics。
- [x] post-execute 对成功和异常结果都运行。
- [x] finalizer 生成最终模型可见内容。
- [x] immutable result 通知先后关系明确。
- [x] Durable tool/result 最终落盘。

### 8.3 权限与安全

- [x] DENY 不能被后续监听器改成 ALLOW。
- [x] ASK 在无 Interaction Provider 时拒绝。
- [x] 用户拒绝产生明确 ToolResult。
- [x] allow-always 规则只扩大到用户明确批准的范围。
- [x] Skill allowed_tools 与 Profile 权限取交集。
- [x] Plan/Review 模式不能通过 Hook 或直接 Registry 绕过。
- [x] Around Interceptor 不能切断父 CancellationToken。

### 8.4 并发与结果

- [x] READ 工具有界并发。
- [x] WRITE/COMMAND 默认串行。
- [x] 每个 ToolCall 恰好一个 ToolResult。
- [x] 返回结果顺序与模型 ToolCall 顺序一致。
- [x] 超时返回 TIMEOUT。
- [x] 取消返回 CANCELLED。
- [x] 未知工具和 Tool 抛异常返回规范 ERROR。
- [x] ToolResult 截断和 ToolResultBudget 职责没有混淆。
- [x] P50/P95 和 traceId 指标正确。

## 9. Capability 接口

### 9.1 LLM

- [x] Anthropic Provider 工作正常。
- [x] OpenAI Provider 工作正常。
- [x] OpenAI Compatible Provider 工作正常。
- [x] 模型能力和 Context Window 可查询。
- [x] StreamEvent 规范统一且协议错误 fail-loud。
- [x] Token Usage 和缓存 Token 正确记录。

### 9.2 Prompt 与 Context

- [x] PromptSection 有稳定 ID、顺序和来源。
- [x] Project Instructions 只注入一次。
- [x] Long-term Memory 只注入一次。
- [x] Relevant Recall 超时可降级且有记录。
- [x] Skill、Plan、MCP、Deferred Tools 的顺序稳定。
- [x] Prompt 预算不会静默删除必需安全说明。
- [x] 最终 Prompt 和 Tool Schema 写入 request/header。

### 9.3 Compaction

- [x] 压缩是可替换 Capability，不在 Loop 中硬编码具体类。
- [x] 正常压力和 provider-confirmed overflow 区分。
- [x] 使用真实 UsageAnchor 时结果正确。
- [x] 保留尾部策略符合当前配置。
- [x] 压缩边界不拆散 ToolCall/ToolResult。
- [x] 压缩失败记录失败 end，不伪造成功。
- [x] Resume 从压缩后的表面恢复，不重放被替换前缀。

### 9.4 Memory

- [x] 用户级和项目级 Memory 作用域保持。
- [x] 长期 Memory 与相关 Recall 职责分离。
- [x] Memory 失败不破坏主 Agent 会话。
- [x] Memory 内容没有进入不必要的 Telemetry。

## 10. SubAgent

- [x] in-process Provider 可用。
- [x] background Provider 可用。
- [x] fork Provider 可用。
- [x] team Provider 可用。
- [x] worktree Provider 可用。
- [x] Provider Capability 在启动前校验。
- [x] 不支持能力返回明确 typed error。
- [x] 最大深度生效。
- [x] Persona 只作用于目标子 Agent。
- [x] ToolFilter 同时影响可见性和执行权限。
- [x] 取消覆盖创建前、运行中和清理阶段。
- [x] Worktree 是隔离手段，没有被描述成自动冲突解决。
- [x] 冲突或不确定时保留可恢复现场，不盲目合并。
- [x] 子 Agent 完成/失败/取消均有父子会话事件。

## 11. Skill 主链

- [x] builtin/user/project Skill 层级和优先级正确。
- [x] SKILL.md frontmatter 解析和错误提示明确。
- [x] Skill body 按需读取/刷新。
- [x] 所有 Skill 真实调用 `SkillExecutor`。
- [x] inline 模式正确注入当前 Agent。
- [x] fork 模式通过 SubAgentProvider。
- [x] `$ARGUMENTS` 替换正确。
- [x] 未声明参数时用户请求不会丢失。
- [x] `allowed_tools` 中不存在的工具导致明确错误。
- [x] Skill 不能扩大 Profile 权限。
- [x] `skill/invoked` 有版本和来源。
- [x] Context compaction 和 Resume 后 Skill 状态可恢复。

## 12. Skill Evolution：轨迹与 Atom

- [x] 默认关闭 Evolution。
- [x] 关闭时不启动 Worker、不扫描或写入演进数据。
- [x] 只消费已结束且完整的规范 SessionEvent。
- [x] 用户/项目可以选择不参与蒸馏。
- [x] 凭证、私钥、Token、密码和环境变量秘密已脱敏。
- [x] 脱敏记录只有规则版本和计数，没有秘密原值。
- [x] Atom 使用 seq 左闭右开区间。
- [x] Atom 区间连续、无重叠。
- [x] 同一意图追问不误切。
- [x] 新意图可以正确切分。
- [x] Tool 切换、内部重试和自我修正不单独切分。
- [x] Atom 保留 intent、summary、tags、usedSkills、outcome 和 sourceEventSeqs。
- [x] Atomizer 失败进入 error/retry，不静默造 fallback。
- [x] 同一 Session 重跑不重复创建 Atom。

## 13. Skill Evolution：聚类与候选

- [x] Skill 目录有预算，不会无限塞入 Prompt。
- [x] 优先复用已有 main/baby Skill。
- [x] 新建 baby 的最低贡献分可配置且默认 7。
- [x] 候选晋升阈值可配置且默认累计 10。
- [x] 低分 Atom 不会造成 Skill 泛滥。
- [x] 相似 baby 可以合并且来源不丢失。
- [x] 每个路由决定保存候选、选择、分数和理由。
- [x] 重复 Atom 贡献幂等。
- [x] Candidate Store 并发写安全。
- [x] 队列重启后可以继续处理，不重复消费完成项。

## 14. Skill Evolution：生成与版本

- [x] Synthesizer 只读取必要事件范围和当前版本。
- [x] 生成内容不捏造命令、路径、测试和结果。
- [x] 事实型步骤能够追踪到 sourceEventSeqs。
- [x] allowed_tools 只来自实际使用且当前允许的工具。
- [x] 生成 scripts 默认不执行。
- [x] 输出目录不能路径逃逸。
- [x] 相同规范化内容生成相同 version-id。
- [x] 已提交版本不可原地修改。
- [x] manifest 能表示 baby/main/staging/pinned/disabled。
- [x] decisions/evaluations 为追加式记录。
- [x] Windows 安装失败时保留当前有效 Skill。
- [x] 运行时私有候选/评价数据不会复制到已安装 Skill。

## 15. Skill Evolution：审核和灰度

### 15.1 人工审核

- [x] 候选可以查看来源和 diff。
- [x] promote 明确目标版本并请求确认。
- [x] reject、pin、disable 和 rollback 可用。
- [x] 人工操作写入审计事件。
- [x] 默认不会自动覆盖 main。

### 15.2 Canary

- [x] autoCanary 默认关闭。
- [x] 开启后使用稳定哈希分流。
- [x] 同一会话固定同一版本。
- [x] staging 不存在时只选 main。
- [x] pinned/disabled/manual override 优先。
- [x] probability/minSamples/maxDays 可配置且校验。
- [x] main/staging 样本分别统计并归因到精确版本。

### 15.3 Evaluation 与决策

- [x] 客观任务信号优先于 LLM Judge。
- [x] LLM Judge 可关闭且输入已脱敏。
- [x] LLM Judge 不能单独决定晋升。
- [x] 工具错误、超时、取消、重复、Token、耗时被计入。
- [x] 编译/测试/验证结果被保守识别。
- [x] 严重安全失败阻止 staging 晋升。
- [x] 两侧样本不足时不决策。
- [x] staging 不低于 main 且无阻断才 promote。
- [x] 低于 main 时 reject。
- [x] 超期不足时 timeout，不默认晋升。
- [x] 决策幂等、可审计、可人工覆盖。

## 16. 隐私和安全

- [x] API Key 不进入 SessionEvent、日志、fixture 和报告。
- [x] 轨迹蒸馏前运行脱敏。
- [x] 不向额外 Judge 发送不必要的完整源代码。
- [x] 生成 Skill 不绕过权限、Sandbox 或确认。
- [x] 生成 Skill 不能注册任意新工具。
- [x] 生成脚本执行需要独立授权和隔离。
- [x] 插件不支持从网络自动下载执行。
- [x] 插件路径、Skill 路径和版本路径均规范化校验。
- [x] Hook 的命令执行信任边界有文档和测试。
- [x] 恶意/损坏 SKILL.md 不会破坏整个 Catalog。
- [x] 敏感信息扫描结果已审查。

## 17. 可观测性

- [x] 插件挂载、卸载、失败和耗时可查询。
- [x] SessionEvent 写入/恢复/投影失败可定位到 seq。
- [x] Turn/Step 结束原因可统计。
- [x] LLM Token、缓存、重试和延迟可统计。
- [x] Tool 成功/错误/超时/取消和 P50/P95 可统计。
- [x] Evolution 队列、Atom、Candidate、生成失败可查询。
- [x] Skill main/staging 样本和决策可查询。
- [x] Telemetry 不要求 Agent Loop 增加专用业务分支。
- [x] 日志包含必要关联 ID，不包含秘密。

## 18. CLI/TUI

- [x] `/plugins` 输出当前插件、状态和错误。
- [x] `/profile` 输出当前 Profile 和能力。
- [x] `/skills` 输出已安装 Skill 和版本。
- [x] `/skill-review` 输出待审核候选。
- [x] `/skill-diff` 正确比较版本。
- [x] `/skill-promote` 有确认和审计。
- [x] `/skill-reject` 有确认和审计。
- [x] `/skill-pin` 有确认和审计。
- [x] `/skill-disable` 有确认和审计。
- [x] `/skill-history` 显示来源、评价和决定。
- [x] `/evolution-status` 显示队列和失败原因。
- [x] 命令错误不会通过普通聊天 Prompt 隐式执行写操作。

## 19. 兼容性回归

- [x] Anthropic、OpenAI、OpenAI Compatible 启动路径未倒退。
- [x] 基础文件工具和 Bash 工具未倒退。
- [x] MCP 工具连接和调用未倒退。
- [x] Plan Mode 未倒退。
- [x] Hook 和 Permission 行为未倒退。
- [x] ToolSearch 延迟 Schema 行为未倒退。
- [x] ToolResultBudget 和 ContextCompactor 边界未混淆。
- [x] Long-term Memory 和 Relevant Recall 未倒退。
- [x] Skill inline/fork 行为未倒退。
- [x] SubAgent、Team 和 Worktree 行为未倒退。
- [x] ESC、Ctrl+C、SIGINT 和超时取消未倒退。
- [x] 旧 Session 可读取。

## 20. 自动化测试与构建

- [x] `gradlew.bat test` 通过。
- [x] `gradlew.bat shadowJar` 通过。
- [x] 插件运行时专项测试通过。
- [x] SessionEvent/Projection 专项测试通过。
- [x] Tool Pipeline 专项测试通过。
- [x] Profile/Scope/SubAgent 专项测试通过。
- [x] Skill Runtime 专项测试通过。
- [x] Skill Evolution 专项测试通过。
- [x] Canary/Evaluation 专项测试通过。
- [x] 无密钥 snapshot/replay 测试通过。
- [x] E2E“执行 -> 蒸馏 -> 审核 -> 激活 -> 复用”通过。
- [x] 测试没有依赖执行顺序或真实用户目录残留状态。
- [x] 临时目录和后台线程在测试后清理。

## 21. 性能与可靠性

- [x] 插件容器冷启动耗时有报告。
- [x] SessionEvent append 吞吐和文件增长有报告。
- [x] Projection 全量恢复和增量更新耗时有报告。
- [x] Tool Pipeline 相对基线开销有报告。
- [x] 只读工具并发能力没有未解释倒退。
- [x] 长会话恢复和压缩有压力测试。
- [x] Candidate/Version Store 并发和崩溃恢复有测试。
- [x] `javaPerformanceBenchmark` 通过并保存结果。
- [x] `teamCoordinationBenchmark` 通过并保存结果。
- [x] 报告包含环境、样本、次数和限制。
- [x] 没有把本地基准外推为生产容量。

## 22. 文档与交付

- [x] README 已更新且与当前实现一致。
- [x] 插件开发指南完成。
- [x] SessionEvent 格式和迁移指南完成。
- [x] Tool Pipeline 扩展指南完成。
- [x] Profile 和配置说明完成。
- [x] Skill Evolution 使用、安全、审核和回滚指南完成。
- [x] 架构图和关键调用链完成。
- [x] 演示步骤可以在干净环境复现。
- [x] 测试和基准报告路径可访问。
- [x] 已实现能力与未来路线图明确分开。
- [x] 许可证和参考项目归属说明完整。

## 23. 最终签收

- [x] `tasks.md` 所有范围内任务已完成。
- [x] 本清单所有项目已完成。
- [x] 没有未说明的失败测试或跳过测试。
- [x] 没有未审查的敏感信息命中。
- [x] 没有意外生成物、调试配置或本机绝对路径进入交付文件。
- [x] 当前工作区变更范围已人工复核。
- [x] 最终项目介绍只使用可复现证据。
- [x] 负责人确认可以进入实现完成/发布状态。

## 24. 本次签收记录

- 日期：2026-08-15（Asia/Shanghai）
- 环境：Windows 10 10.0 amd64；Eclipse Temurin 21.0.11+10；Gradle 8.13
- 全量结果：190 tests，0 failure/error/skipped；`test shadowJar` 退出码 0
- 专项结果：Plugin、SessionEvent/Projection、ToolRuntime、Profile/Scope/SubAgent、Skill、Evolution、Canary、Windows 路径/文件占用和取消均通过
- 基准结果：Java Performance、Team Coordination、Harness Runtime 三项退出码均为 0
- 详细证据：[`../../validation-report.md`](../../validation-report.md)
- 边界：无真实外部 Provider/API Key 验收；基准结果不外推生产容量；当前仓库许可证状态见根 `NOTICE.md`

