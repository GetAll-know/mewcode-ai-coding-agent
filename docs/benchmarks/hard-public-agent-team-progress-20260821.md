# 难任务 Team 架构迭代记录

## 目标

上一轮 3 个单文件 Java 修复任务过于简单，Team 的协调成本大于可并行工作量。本轮改用真实 Multi-SWE-bench Java 任务：

- `googlecontainertools__jib-4144`：Java 21 默认基础镜像，跨 CLI、插件和公共配置模块，官方修复涉及 5 个文件；
- `mockito__mockito-3424`：禁用 Mock 并返回错误信息，跨 API、Inline Mock Maker、Byte Buddy 拦截器和多模块测试，官方修复涉及 5 个文件。

## 已实施的架构修复

1. Team 成员上限固定为 2，避免无界 fan-out。
2. Team 运行提示明确分配“依赖影响分析”和“测试/构建验证”两个不重叠角色。
3. Lead 通过 `TeammateRunner.drainLeadMailbox` 注入队友报告；此前 Headless Runner 没有设置 `notificationFn`，队友报告无法到达 Lead。
4. 难任务基线强制 `core.autocrlf=false` 和 `core.eol=lf`，避免 Windows CRLF 造成 `EditFile old_string not found`。
5. 提示禁止 heredoc、`python -` 管道、`perl -pi` 等在 Windows Git Bash 下易损坏源码的修改方式。
6. Team 启动时避免重复注册 `SendMessage` 工具。

## 实验结果

### Jib #4144 配对

| 组别 | Agent 正常结束 | 端到端 | 总 Token | 队友 | 结果 |
| --- | ---: | ---: | ---: | ---: | --- |
| 顺序 | 否，28 轮上限 | 303.2s | 207,872 | 0 | 生成部分补丁，未完成 |
| Team | 否，28 轮上限 | 388.8s | 379,291 | 2 | 生成部分补丁，未完成 |

主要问题是 CRLF 和 Bash 修改命令失败；这些问题已在后续运行器版本修复。

### Mockito #3424 配对

| 组别 | Agent 正常结束 | 端到端 | 总 Token | 队友 | 结果 |
| --- | ---: | ---: | ---: | ---: | --- |
| 顺序 | 否，24 轮上限 | 247.1s | 168,132 | 0 | 生成部分补丁，未完成 |
| Team（Mailbox 修复前） | 否，24 轮上限 | 224.9s | 275,890 | 2 | 未生成补丁 |
| Team（Mailbox 修复后） | 否，24 轮上限 | 279.3s | 373,757 | 2 | 未生成补丁 |

Mailbox 修复后队友确实启动，但 Lead 仍会向不存在的成员发送消息，且对 Mockito 多模块路径判断错误。Team 的较短耗时不能记为收益，因为没有通过补丁和测试验收。

## 当前结论

### R6/R7 长任务复测

Jib #4144 使用同一 `api.env` 模型 `gpt-5.6-sol` 进行了新一轮配对：

- R6 顺序组正常结束，约 470 秒；仍需独立编译、目标测试和回归测试门禁后才能计为成功。
- R6 Team 在 900 秒超时。两个队友均启动，报告已进入 Lead mailbox，共享工作区包含 CLI、plugins-common 和相关测试改动；因此此前的报告传递缺陷已修复。
- R7 Team 放宽 Bash 长命令外层超时到 600 秒后仍在 900 秒超时，但已推进到回归测试构造和隔离 Gradle 配置阶段。

独立 Windows 验证表明候选源码可编译；聚焦测试暴露一个未同步更新的 Java 19 兼容性断言。新 Gradle 用户目录在插件发布依赖不可用时会在编译前失败，该情况归类为环境/依赖缓存失败，不能计为 Agent 成功。

本轮新增修复：队友自动发送最终报告；评测 Agent 和队友允许 Bash 显式长任务超时；难任务提示固定 `gradlew.bat`、隔离 `GRADLE_USER_HOME`、`--no-daemon`、`--max-workers=1`，并要求更新全部 Java 21 兼容性断言。

R6/R7 Team 尚未通过严格成功门禁，因此不宣称 Team 加速。下一步需要增加明确的 Team 完成/验证策略：收到队友报告后停止空闲队友，Lead 进入有界的最终编译和测试阶段，并将环境失败与 Agent 失败分开统计。

### R8 与更难任务筛选

Jib R8 启用“队友首轮报告后退出”后，队友通信开销下降，但 Team 仍在 36 轮内未形成最终补丁；这说明 Jib 的可并行工作量仍不足以稳定产生收益。

因此下一轮改用 `fasterxml__jackson-dataformat-xml-531`。该真实任务的官方修复涉及 8 个生产文件，覆盖 XML 工厂/Builder、Mapper、Token 流、Parser 和 Generator，具有更清晰的跨文件分工。

- Jackson XML Team R1：40 轮耗尽，两个队友主要停留在检查阶段，工作区没有有效实现改动。
- Jackson XML Team R2：加入“必须实际编辑生产/测试文件后才能报告完成”的队友协议后，仍在 40 轮耗尽；trace 显示队友开始修改和补充 API 语义，但 Lead 仍未完成集成和测试。

本轮新增架构约束：队友系统提醒和任务提示均要求首轮落地代码或给出明确阻塞证据；禁止 inspection-only completion。当前仍没有满足 Team 严格成功门禁的结果，因此不宣称性能优于顺序组。

### Mockito #3133 配对与质量门禁

为获得更明确的跨模块契约，新增真实任务 `mockito__mockito-3133`（Jupiter `@Captor` 参数解析支持）。官方修复跨核心注解/反射和 `junit-jupiter` 子项目，共 7 个文件。

- 顺序组正常结束，约 571 秒。
- Team R1 约 403 秒结束但未正常完成；候选工作区已有核心、Jupiter 和 resolver 改动。
- Team R2/R3 未正常结束，主要原因分别是离线依赖缓存和 Git Bash 直接调用 `gradlew.bat` 失败。
- 对 Team R2 候选补丁使用 Windows `gradlew.bat`、独立 Gradle 缓存执行了 `:compileJava :junit-jupiter:compileJava :junit-jupiter:test`，全部通过。

这证明 Team 已经能够产生质量合格的跨模块补丁，但运行器仍有完成收敛问题，不能把“候选补丁通过”直接计为 Team 性能成功。任务提示现已要求在 Git Bash 中使用 `cmd.exe /c` 调用批处理 wrapper，并禁止 `./gradlew`、直接 `gradlew.bat` 和 `--offline`。

### R4 通信消融复测

R4 已消除前几轮的成员名前缀错误和 Gradle wrapper 错误，但 Team 仍在 32 轮耗尽，工作区只留下 `Captor.java`、`MockitoExtension.java` 和一个测试文件的少量改动，未形成完整官方写集。该结果被分类为 Lead 收敛失败，而不是环境失败；没有把 619 秒的未完成运行当作性能收益。

当前严格门禁证据仍是：R2 候选补丁可在独立 Windows 环境通过 `:compileJava`、`:junit-jupiter:compileJava` 和 `:junit-jupiter:test`，但该候选对应的 Team 运行没有正常结束。要宣称 Team 胜出，仍需同一 Team 运行在正常结束后产生完整补丁并通过同样测试，且端到端 P50 小于顺序组。

### 通知开销修复

审计发现队友初始完成路径会向 Lead 发送两条等价 idle 消息：带报告的完成消息和单独的 idle 消息。已移除冗余发送，保留单条带报告消息；唯一前缀收件人解析也已加入，避免长名称截断导致的重复协调错误。针对性测试重跑和 Shadow JAR 构建通过；一次全量测试中的临时目录 IOException 在重跑后消失。

随后修复了完成状态发布顺序：评测模式下队友现在先标记为 inactive，再发送最终报告，使 Lead mailbox 能可靠计算“所有队友已完成”的最终集成门禁。Mockito #3133 R5 验证了队友报告内容完整到达，但 Lead 仍在 32 轮内未完成实现；因此当前剩余瓶颈是模型侧集成决策，不再归因于重复通知或成员状态竞争。

### 最终集成硬门禁与 R6

评测 Lead 指令现在明确规定：收到 `all spawned teammates have delivered` 后立即进入最终集成模式，禁止再次 TeamCreate、Agent、SendMessage、Glob 或宽范围搜索，只能检查 diff、编译、测试和修复失败。R6 运行较早结束，但受到一次 Provider 503，且仍出现模型使用中间片段队友名（如 `core-captor`）的通信错误；唯一连续片段成员解析已扩展为支持该形式，同时保持歧义拒绝。针对性测试和 Shadow JAR 构建通过。

### 派工工具硬门禁与 R7

新增 `Team.allMembersCompleted()` 和 `AgentTool.runAsTeammate` 门禁：评测模式中所有队友完成后，新的派工调用直接返回最终集成要求，不再启动额外 Agent。R7 仍在 32 轮耗尽，且队友尚未发布完成报告，工作区只有少量改动；因此门禁未被触发，失败归类为队友/Lead 未完成收敛，而不是额外 fan-out。定向测试与 Shadow JAR 构建通过。

尚未达到“难任务中 Team 严格性能高于顺序组”的目标。当前证据说明：

- 任务难度提升后，两种架构都容易达到迭代上限；
- Team 的协调 Token 和工具调用显著增加；
- 环境适配和成员状态反馈是实质瓶颈；
- 未完成任务的时间差不构成加速结论。

正式结论必须同时满足：Agent 正常结束、候选补丁可应用、官方新增测试和规定回归测试通过，并且 Team 在配对任务上的端到端 P50 更低。

### Mockito #3133 R8/R9：缓存与验证收敛复测

- R8 使用原始 Team 提示运行 1200 秒，28 个 Lead turn、135 次总工具调用，最终卡在第一次 Gradle 编译超时后重复编译；Team 未正常结束。
- R8 候选补丁覆盖 `Captor.java`、`CaptorAnnotationProcessor.java`、`GenericMaster.java` 和 `MockitoExtension.java`，独立使用预热 Gradle 缓存通过 `:compileJava :junit-jupiter:compileJava :junit-jupiter:test`，耗时约 148 秒；这只能证明补丁质量，不能替代 Team 运行成功。
- 新增 Pilot 参数 `-GradleUserHome`，由运行器向 Agent 继承固定缓存，并在提示中禁止覆盖工作区缓存。R9 因此更早形成跨模块写集，但 900 秒内仍卡在最终编译阶段，27 个 Lead turn、110 次总工具调用，Team 仍未正常结束。
- R9 暴露的剩余问题是最终验证阶段重复状态检查和构建等待，而非队友报告丢失。提示已进一步收紧为一次编译、一次目标测试、失败才修复，下一轮用于验证该架构修复。
- R10 将 Lead 上限降至 20 轮、队友 6 轮后，在 331 秒达到迭代上限；队友已报告但 Lead 仍在路径搜索，说明预算过紧会把减少轮询变成未完成。
- R11 恢复 32/8 后，两个队友和四文件生产补丁均已形成，Lead 只执行一次带 `--console=plain` 的编译，但 Agent Bash 工具在 600 秒后超时。随后在同一工作区直接运行该命令并继承固定缓存，73 秒成功，定位为工具 stdin/交互等待问题而非补丁失败。
- 下一轮提示将 Gradle 命令改为显式 `< /dev/null` 非交互执行；若 Team 仍无法收尾，则把剩余问题归类为模型收敛而不是构建环境。
- R12 采用固定缓存、32/8 预算和 `< /dev/null` 后仍在 900 秒超时；最终工作区只包含 `Captor.java` 与 `MockitoExtension.java`，核心处理器写集未交付。该轮把剩余瓶颈定位为队友报告与共享工作区写集不一致，不能进入质量门禁。
- R10-R12 均不计入成功。下一项架构修复应在 Lead 收到报告时校验每个角色声明的 changed paths 是否实际存在于共享 diff；缺失时先补齐缺失写集，再允许执行编译，避免在不完整补丁上浪费构建预算。

### R13-R15：实现角色冲突与写集证据修复

- R13 在新增写集报告前运行，Lead 32 轮耗尽且共享 diff 为空；trace 显示仍在广泛读取和询问队友。
- 审计发现 `HeadlessAgentRunner` 的通用 Team 指令仍要求“队友不得编辑生产文件”，与真实任务提示和 `SpawnDispatcher` 的实现角色要求冲突。已改为评测 Team 必须直接修改分配的生产/测试文件。
- `TeammateRunner` 现在在每次完成报告中附带 `git status --short` 的实际共享工作区路径，供 Lead 校验自然语言报告与真实写集是否一致。
- R14 应用上述修复后形成完整跨模块写集（含两个新增 resolver 文件和测试），独立通过 `:compileJava :junit-jupiter:compileJava :junit-jupiter:test`，约 109 秒；但 Team 在 32 轮达到上限，`completed=false`，不能计入胜出。
- R15 在恢复 40 轮预算后于 23 轮遭遇 Provider `Network error: Stream failed`，留下不完整核心写集；归类为外部模型网络失败，不计入 Agent 成功。

R14 是当前最接近严格成功的证据，但“同一 Team 运行正常结束”仍未满足。

### R16-R20：完成门禁、Bash 管道与补丁审计

- R16/R17 显示固定缓存并不能解决 Lead 重做：两个队友报告时实际共享写集为空，Lead 在有限轮次内自行补实现后仍未结束。
- `SpawnDispatcher` 增加实现约束：前两轮允许定位，第三轮前必须开始编辑；优先最小完整实现，禁止宽泛探索。
- 审计发现 `BashTool` 先顺序读取 stdout/stderr，再调用 `waitFor`，Gradle 子进程可因此阻塞并绕过超时。现已改为并发消费两个管道并在等待进程时执行超时控制。
- R18 暴露新的空补丁假阳性：Team 仅 3 轮、54 秒就 `completed=true`，但队友尚未交付、candidate.patch 为空。`HeadlessAgentRunner` 现会在 Team 仍有活跃成员时自动续接 mailbox 提醒，禁止自然语言早退。
- 脚本现用 `git add -N` 加 `git diff` 收集未跟踪源/测试文件，同时排除 `.codepilot`；避免新增 resolver 文件从 candidate.patch 中丢失。
- R19/R20 仍在 Lead 32 轮上限前未正常结束，但 R20 的候选工作区包含新增 resolver 文件，独立通过 `:compileJava :junit-jupiter:compileJava :junit-jupiter:test`，约 88 秒。由于 Team `completed=false`，两轮均不计为成功。

当前最强证据仍是 R14 的完整质量补丁和 R20 的完整候选补丁；尚缺同一 Team 运行的正常完成证据。

### R18-R21：完成状态与候选质量门禁

- R18 曾出现 54 秒、`completed=true` 但 `candidate.patch` 为空的假阳性。根因是 Team 创建/派工异步，Lead 在成员注册前自然结束；仅检查 active teammate 不足以作为完成条件。
- `HeadlessAgentRunner` 现要求 Team 同时满足“队友全部报告完成”和“共享工作区存在非 `.codepilot` 的真实代码/测试改动”，否则自动续接最多 8 次集成提醒。
- R19/R20 仍在 32 轮上限前未完成；R20 候选 patch 已修复未跟踪文件收集并独立通过编译与 Jupiter 测试。
- R21 在新门禁下产生了 10 KB 候选 patch，包含核心和 Jupiter resolver 文件，但仍在 32 轮达到上限。独立质量运行编译通过，Jupiter 测试首轮受 JDK 11/Byte Buddy 环境异常失败后由项目 `retryTest` 全部重试通过；由于 Team `completed=false`，不计为成功。

当前结论仍未改变：Team 候选补丁质量可通过，但同一 Team 端到端正常结束并优于顺序组的证据尚未出现。

### R22：队友无写集自动续接

- 评测模式下，队友首轮报告若没有真实共享源/测试改动，`TeammateRunner` 现在自动追加最多两次“立即落地最小实现”回合，之后才发布完成状态。
- R22 形成约 10.8 KB candidate patch，包含 `GenericMaster`、Jupiter extension、Captor resolver 和测试改动；但仍因 900 秒超时结束，`completed=false`。本轮没有把未完成 Team 的时间差或候选补丁直接计为性能收益。
- R22 的 trace 显示 Lead 已识别 Jupiter 报告延迟并基于共享路径继续集成，说明写集同步有所改善；剩余瓶颈是模型在最终验证前消耗完轮次/超时。

R8/R9 均不计入 Team 成功或性能胜出；未完成运行的短耗时不构成加速证据。

### R27 与更难任务 R1：质量门禁和收敛瓶颈

- R27（`mockito__mockito-3133`）在 900 秒/32 轮耗尽，留下候选补丁但 `completed=false`，因此不计入成功。
- 数据集审计发现更难的 `mockito__mockito-3220`：官方修复涉及 11 个生产文件，跨 DoNotMock API、插件注册、mock 创建设置、类型元数据和静态 mock 核心路径，作为下一阶段长难任务。
- 顺序基线 `mockito-3220-seq-r1` 正常完成，端到端 `710615 ms`，候选补丁 4167 字节；在固定 JDK 21、Gradle 缓存和环境变量后，`:compileJava` 与 `:extTest:test --tests org.mockitousage.plugins.donotmockenforcer.DoNotmockEnforcerTest` 通过。
- Team `mockito-3220-team-r1` 形成 10268 字节跨角色候选补丁，独立执行同一核心编译和静态 mock 回归测试通过，但 Team 在 `1200078 ms` 超时（`completed=false`），不计入性能胜出。
- 本轮暴露的 Team 性能瓶颈是 Lead 在两名队友报告后仍反复协调，且队友报告时共享写集可能暂时为空；质量补丁与 Team 正常收尾必须分开统计。随后将继续收紧“报告即写集证据、一次集成编译、失败定向修复”的协议。

### R2-R4：早停实验与严格门禁复核

- R2 在 610 秒达到 32 轮上限，队友已交付跨模块写集，但 Lead 仍停留在插件代码探索；候选补丁约 8.1 KB，未完成，不计入成功。
- R3 早停后 515 秒标记 `completed=true`，候选补丁约 13.6 KB，表面上比 711 秒顺序基线快 27.5%；但同一工作区的 `:compileJava` 失败（`MockCreationSettings.getMockType`、插件泛型和 `CreationSettings` 冲突），因此该轮明确判定为“速度假阳性”，不计入严格成功。
- 为避免早停掩盖接口冲突，已撤销“报告齐全即完成”的早停逻辑，保留 Bash 子进程管道的有界回收修复；Team 必须等验证命令成功返回后才完成。
- R4 在严格验证逻辑下 900 秒超时，候选补丁约 12.1 KB，`completed=false`。这证明当前 Team 架构仍未在该长难任务上实现“质量通过且端到端快于顺序组”，不能凑数宣布胜出。

### R3 候选补丁的独立质量复核

为定位 R3 的真实失败原因，在 R3 共享工作区对编译器报错做了最小兼容修复：

- `MockCreationSettings` 增加默认 `getMockType()`，保持既有实现兼容；
- `PluginRegistry` 对双类型插件加载结果做显式 `DoNotMockEnforcer` 适配。

修复后的 R3 候选工作区通过：

- `compileJava`；
- `:extTest:test --tests org.mockitousage.plugins.donotmockenforcer.DoNotmockEnforcerTest`。

这证明 Team 形成的候选补丁具备可修复的质量基础，但修复发生在 Team 运行结束后，不能把它计为“同一次 Team 端到端成功”。严格性能结论仍保持未证明。

## 证据

- `D:\mew-hard\jib-paired-r1\agent-summary.json`
- `D:\mew-hard\mockito-paired-r1\agent-summary.json`
- `D:\mew-hard\mockito-team-mailbox-r3\agent-summary.json`
- `D:\mew-hard\jib-paired-r6\agent-summary.json`
- `D:\mew-hard\jib-team-timeoutfix-r7\agent-summary.json`
- `eval/run-hard-public-agent-pilot.ps1`
- `src/main/java/com/codepilot/eval/HeadlessAgentRunner.java`
