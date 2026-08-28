# CodePilot 能力驱动插件运行时验收清单

状态：Draft 0.1  
关联规格：[`spec.md`](./spec.md)  
任务计划：[`tasks.md`](./tasks.md)

## 1. 验收规则

- 本清单用于全部开发完成后的最终验收，不替代各里程碑 Gate。
- 每项必须附代码、测试、命令输出、状态快照、指标或审查记录之一。
- 未实现、仅有接口、仅有模拟测试或无法复现的项目不得勾选。
- 任何范围变化必须先更新 `spec.md` 和 `tasks.md`。
- 最终记录必须注明日期、提交、操作系统、JDK、Gradle、关键配置和外部依赖。

## 2. 范围与边界

- [x] 实现的是能力依赖和运行时动态激活，不只是重新命名插件编号依赖。
- [x] 支持受信任插件实例的运行时挂载和摘除。
- [x] 没有宣称支持 Java 类代码热替换或任意 JAR 卸载。
- [x] 没有增加远程插件市场、自动下载或执行未知代码。
- [x] 没有引入完整 Cordis、Node.js 或 TypeScript 常驻运行时。
- [x] 没有改变会话、记忆、技能或其他领域持久化格式。
- [x] 没有把运行时生命周期事件混入会话事实源并驱动错误投影（证据：`SessionPluginTest.pluginLifecycleEventsDoNotBecomePersistedSessionFacts`）。
- [x] 没有扩大模型、工具、文件、网络或命令权限。

## 3. 兼容性

- [x] 现有 `CodePilotPlugin` 实现无需立即修改即可运行。
- [x] 现有 `PluginDescriptor` 构造方式保持兼容。
- [x] 旧 `requires/optional` 通过内部 `LegacyPluginPresence` 合成能力保持原语义。
- [x] 旧可选依赖存在时保留装载顺序，不存在时不阻止消费者激活。
- [x] `PluginManager.mountAll()` 仍可作为首次批量启动入口。
- [x] `PluginManager.close()` 仍可幂等关闭整个运行时。
- [x] `PluginContext` 原有注册和查询方法仍可使用。
- [x] `ProfileRuntime` 原有公共能力查询没有行为回归。
- [x] 旧配置文件无需增加动态字段即可启动。
- [x] 动态能力关闭时，运行行为与改造前基线一致。

## 4. 能力模型

### 4.1 声明

- [x] 能力由稳定接口和限定名标识，不使用实现类作为公共契约。
- [x] 提供声明包含版本和独占属性。
- [x] 需求声明包含版本约束、必需性和选择策略。
- [x] 必需能力缺失时插件等待，不以空实现静默运行。
- [x] 可选能力缺失时插件可以按声明降级激活。
- [x] 声明重复、自依赖、非法版本和非法契约会明确失败。
- [x] 插件实际注册与提供声明在提交前完成一致性校验。

### 4.2 多提供者

- [x] 精确限定名选择结果正确。
- [x] 最高兼容版本选择结果正确。
- [x] Profile 配置优先级选择结果正确。
- [x] 全部提供者返回稳定顺序。
- [x] 无法确定唯一提供者时报告歧义，不依赖遍历顺序随机选择。
- [x] 提供者版本不满足时报告需求、约束和实际候选。

## 5. 插件目录与发现

- [x] 内置插件可以进入插件目录。
- [x] 当前类路径的 `ServiceLoader` 插件可以进入插件目录。
- [x] 宿主可以显式加入已受信任插件实例。
- [x] 目录中的插件可以处于等待状态而不必立即激活。
- [x] 同一 Profile 内重复插件编号被拒绝。
- [x] 替换操作不会静默覆盖活动插件。
- [x] 插件配置在激活前完成类型校验。
- [x] 目录快照不可变且不暴露敏感配置。
- [x] 管理接口不能通过网络地址、任意路径或类名加载代码。

## 6. 动态协调

### 6.1 自动激活

- [x] 消费者先加入时进入 `WAITING`。
- [x] 提供者加入后消费者无需重启 Profile 即可自动激活。
- [x] 激活顺序符合能力依赖关系。
- [x] 插件激活成功后能力才对其他插件可见。
- [x] 插件激活失败不会污染活动能力注册表。
- [x] 无关插件不会因新插件失败而被回滚（证据：`DynamicPluginManagerTest.unrelatedActivationFailureDoesNotRollbackExistingActivePlugin`）。

### 6.2 自动停用和恢复

- [x] 必需能力消失后消费者自动进入停用流程。
- [x] 停用顺序为消费者优先、提供者随后。
- [x] 无替代提供者时消费者进入等待状态。
- [x] 替代提供者存在或重新出现后消费者自动重新绑定和激活。
- [x] 可选能力变化遵守插件声明的重启策略。
- [x] 能力依赖环被检测并报告循环诊断。

### 6.3 稳定性

- [x] 同一 Profile 的协调动作串行执行。
- [x] 同一插件不会并发激活或停用。
- [x] 生命周期回调触发的新变化只入队，不递归协调。
- [x] 重复变化可以合并，不产生无意义反复激活（证据：`DynamicPluginManagerTest.repeatedQueuedManagementRequestIsCoalescedBeforeExecution`）。
- [x] 单轮动作有上限；达到上限时保留已提交进度并允许后续协调继续收敛。
- [x] 每轮协调基于一致的不可变快照。

## 7. 原子注册与回滚

- [x] `mount()` 期间注册先进入暂存层。
- [x] 其他插件在提交前看不到暂存能力。
- [x] 当前插件可以按设计读取自己的暂存注册。
- [x] 服务、命名提供者和事件监听器一次性提交。
- [x] 提交失败会逆序关闭全部暂存资源。
- [x] 中途失败后不存在半注册能力。
- [x] 注册和组合注销多次关闭均幂等。
- [x] 关闭一个插件不会误删另一个插件的同类注册。
- [x] 所有受抑制异常被保留，外部诊断经过低敏处理。

## 8. 热挂载与热摘除

### 8.1 热挂载

- [x] Profile 运行期间可以加入插件实例。
- [x] 新插件先校验声明、配置、作用域和安全边界。
- [x] 新插件能力满足后自动激活相关等待消费者。
- [x] 重复挂载请求幂等或明确拒绝。

### 8.2 租约与静默

- [x] 动态消费者通过能力引用和租约调用可摘除服务。
- [x] 租约绑定明确的提供者代次。
- [x] 静默开始后不再发放新租约。
- [x] 在途租约可以在期限内完成。
- [x] 异常和取消路径会释放租约。
- [x] 静默期限到达后执行有界等待，不无限等待。
- [x] 静态绑定消费者存在时，危险摘除默认被拒绝。

### 8.3 摘除与替换

- [x] 安全摘除模式可以返回阻塞它的消费者清单；有替代提供者时允许安全重绑。
- [x] 级联模式按反向依赖顺序停用受影响插件。
- [x] 摘除后服务、监听器、线程、任务和文件资源均已释放。
- [x] 摘除不会删除插件拥有的领域数据（证据：`SessionPluginTest.dynamicDetachRevokesSessionCapabilityWithoutDeletingSessionEvents`）。
- [x] 替换前新插件完成预校验。
- [x] 替换期间同编号不会同时存在两个活动代次。
- [x] 新插件失败时旧插件可以恢复，或系统进入明确降级状态。

## 9. 作用域和权限

- [x] 全局能力对子 Profile 和 Agent 可见。
- [x] Profile 能力对所属 Agent 可见，但对其他 Profile 不可见。
- [x] Agent 能力不会泄漏到父作用域或其他 Agent。
- [x] 父作用域不能依赖子作用域能力。
- [x] 窄作用域覆盖只重新协调受影响子树。
- [x] Agent 关闭后对应插件和服务层被清理。
- [x] 子智能体不能借动态提供者扩大父智能体权限。
- [x] 动态工具仍经过类别声明、权限上限交集和执行期检查。
- [x] 安全与数据治理能力不能被普通插件替换。
- [x] 显式管理请求校验调用方、确认标记和精确插件编号，并产生有界低敏审计。

## 10. 内置插件迁移

- [x] 配置、会话、权限和钩子插件完成能力声明。
- [x] 模型和工具插件完成能力声明。
- [x] 记忆和技能插件完成能力声明。
- [x] 任务、团队、工作区和子智能体插件完成能力声明。
- [x] Agent 运行插件依赖能力接口，而非具体提供者插件编号。
- [x] 观测、演进和命令插件完成能力声明。
- [x] 确需保留具体插件依赖的例外有代码注释和设计说明。
- [x] 未迁移插件仍能通过兼容适配运行。

## 11. 业务无侵入回归

- [x] Agent 的轮次、步骤和收敛语义不变（证据：`AgentLoopCharacterizationTest`、`AgentConvergenceTest` 和 `AgentSessionEventIntegrationTest`）。
- [x] 三类模型协议到统一流式事件的转换行为不变（证据：`ProtocolStreamNormalizationIntegrationTest` 通过本地原生流式响应验证三个真实客户端，`StreamContractValidatorTest` 验证八类统一事件的生命周期约束）。
- [x] 工具解析、权限、超时、并发、结果处理和观测顺序不变（证据：`AgentLoopCharacterizationTest`、`StreamingExecutorReliabilityTest`、`ToolRuntimeTest` 和 `PermissionPolicyIntersectionTest`）。
- [x] 会话事件格式、序号和恢复投影不变（证据：`AgentSessionEventIntegrationTest` 和 `SessionProjectionTest`）。
- [x] 工作记忆和长期记忆行为不变（证据：`SessionWorkingMemoryProjectionTest`、`MemoryContextServiceTest`、`MemoryPluginIntegrationTest` 和 `DynamicPluginPersistenceIsolationIntegrationTest`）。
- [x] 技能调用、审核、灰度、晋升和回滚行为不变（证据：`AgentSkillIntegrationTest`、`SkillReviewServiceTest`、`CanaryDecisionEngineTest` 和 `EvolutionReviewActivationE2ETest`）。
- [x] 多智能体任务认领、邮箱和工作区隔离行为不变（证据：`TaskListCoordinationTest`、`FileMailBoxTest`、`SubAgentTaskManagerCharacterizationTest`、`AgentToolWorktreeTest` 和 `WorktreeConflictDetectorTest`）。
- [x] 原有命令和界面在未使用动态操作时行为不变（证据：`ProfilePluginCommandTest`、`EvolutionCommandsTest`、`TerminalTextTest`、`TuiStartupContractTest` 和静态兼容生产启动测试）。

## 12. 可观测性与诊断

- [x] 可以查询插件当前状态、结构化原因码、等待原因、触发来源和低敏失败类型。
- [x] 可以查询插件提供、需要及当前绑定的能力。
- [x] 可以查询每项需求的绑定、缺失、可选不可用或歧义状态及候选提供者。
- [x] 可以查询协调版本、累计动作、最近协调耗时和是否稳定。
- [x] 可以查询在途租约数量；静默超时原因通过状态快照公开。
- [x] 插件生命周期和能力变化发布低敏运行时事件。
- [x] 指标字段数量有界，不包含用户内容、路径、提示词或密钥。
- [x] `/plugins` 保留原字段并增加动态能力信息。

## 13. 故障与并发

- [x] `mount()` 抛出异常时回滚完整。
- [x] 注册提交失败时回滚完整。
- [x] 生命周期事件监听器失败不破坏已提交状态。
- [x] 静默超时触发能力声明的取消策略，且运行时最终可继续协调或关闭。
- [x] 插件关闭失败进入可诊断状态且不会静默替换。
- [x] 暂时性失败重试有次数、退避和总期限。
- [x] 配置、安全和声明错误不会无意义自动重试。
- [x] 并发挂载、摘除、替换和关闭不会死锁。
- [x] 重复请求不会造成重复激活、重复释放或状态倒退。
- [x] 运行时关闭后不接受新的管理操作。

## 14. 压力与资源

- [x] 连续挂载和摘除插件 1,000 次无资源增长，且至少 999 个已摘除插件实例可被垃圾回收（证据：`DynamicPluginStressTest`）。
- [x] 监听器数量在每轮摘除后回到基线。
- [x] 服务注册层数量在每轮摘除后回到基线。
- [x] 没有遗留非守护线程和定时任务（证据：`DynamicPluginStressTest.closeCancelsRetryTimerAndTerminatesItsDaemonThread`）。
- [x] 文件句柄和锁在插件停用后释放（证据：`SessionPluginTest.dynamicDetachRevokesSessionCapabilityWithoutDeletingSessionEvents` 和 `MemoryPluginIntegrationTest.dynamicDetachClosesOwnedIndexAndPreservesDurableMemory` 在动态摘除后可移动会话文件与记忆状态目录）。
- [x] 幂等请求历史固定保留最近 1,024 条，不随请求次数无限增长。
- [x] 提供者快速出现和消失不会导致无限循环或队列失控。

## 15. 性能

- [x] 能力引用获取额外中位延迟达到规格目标或有偏差说明（证据：[`dynamic-plugin-runtime-report.md`](../../benchmarks/dynamic-plugin-runtime-report.md)）。
- [x] 100 个插件、300 条能力声明的协调第 95 百分位达到规格目标或有偏差说明（证据：[`dynamic-plugin-runtime-report.md`](../../benchmarks/dynamic-plugin-runtime-report.md)）。
- [x] 无插件变化时普通会话吞吐回归不超过规格边界或有审批记录（证据：[`dynamic-plugin-runtime-report.md`](../../benchmarks/dynamic-plugin-runtime-report.md)）。
- [x] 性能报告包含机器、JDK、预热、样本量、基线和限制。
- [x] 没有将微基准结果表述为真实模型端到端收益。

## 16. 构建与测试

- [x] 主源码编译通过。
- [x] 测试源码编译通过。
- [x] 全量单元测试通过。
- [x] 全量集成测试通过。
- [x] `build` 通过。
- [x] 可执行归档构建通过。
- [x] 分发包构建通过。
- [x] 动态能力专项测试通过。
- [x] 原有插件运行时专项测试通过。
- [x] Agent、工具、会话、记忆、技能和多智能体回归通过。

## 17. 文档与交付

- [x] 插件开发指南包含能力提供和能力需求示例。
- [x] 插件开发指南包含动态引用、租约和资源清理示例。
- [x] 架构文档包含协调器、状态机和摘除流程。
- [x] 配置文档包含动态开关、提供者优先级、静默期限、协调限制和重试边界。
- [x] 运维文档包含等待、失败、振荡和清理失败处理方式。
- [x] 安全文档包含受信任代码、不可替换能力和管理接口边界。
- [x] README 不把尚未完成的动态激活或热挂载写成已实现能力。

## 18. 最终结论

- [x] 已证明插件依赖从“必须知道插件编号”演进为“声明所需能力”。
- [x] 已证明能力出现、消失和恢复会驱动插件自动激活、停用和重激活。
- [x] 已证明受信任插件实例可以运行时挂载和摘除且资源完整释放。
- [x] 已证明兼容层保留现有插件和配置行为。
- [x] 已证明其他领域功能、数据格式和安全边界未被侵入。
