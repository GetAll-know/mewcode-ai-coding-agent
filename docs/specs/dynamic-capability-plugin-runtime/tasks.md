# CodePilot 能力驱动插件运行时任务拆解

状态：Draft 0.1  
关联规格：[`spec.md`](./spec.md)  
验收清单：[`checklist.md`](./checklist.md)

## 1. 执行规则

- `[ ]` 表示未完成，只有代码、测试、文档和验证证据齐全后才能改为 `[x]`。
- 每个里程碑结束时必须保持项目可构建、现有测试可运行。
- 发现需要改变 Agent、工具、会话、记忆、技能或多智能体业务语义时，先更新规格并单独评审。
- 不允许通过关闭权限检查、吞掉异常、降低断言或删除回归测试完成任务。
- 每个 Gate 未通过前不得进入依赖它的里程碑。

## 2. 里程碑总览

| 里程碑 | 目标 | 前置依赖 |
|---|---|---|
| M0 | 固化现有行为和兼容基线 | 无 |
| M1 | 定义能力声明与兼容适配 | M0 |
| M2 | 实现能力注册表和原子激活事务 | M1 |
| M3 | 实现协调器和动态状态机 | M2 |
| M4 | 实现租约、静默和热摘除 | M3 |
| M5 | 接入作用域与动态管理接口 | M4 |
| M6 | 分批迁移内置插件 | M5 |
| M7 | 可观测性、安全和故障恢复 | M3-M6 |
| M8 | 全量回归、压力测试和交付 | M0-M7 |

## 3. M0：基线与变更护栏

### M0.1 当前实现证据

- [x] 记录 `RuntimeBootstrap -> PluginManager.discover -> mountAll` 的生产调用链（证据：[`dynamic-plugin-runtime-inventory.md`](../../architecture/dynamic-plugin-runtime-inventory.md)）。
- [x] 记录 `PluginDescriptor`、`PluginContext`、`ServiceRegistry` 和 `CompositeRegistration` 当前契约（证据：[`dynamic-plugin-runtime-inventory.md`](../../architecture/dynamic-plugin-runtime-inventory.md)）。
- [x] 列出全部内置插件的编号、版本、必需依赖、可选依赖和作用域（证据：[`dynamic-plugin-runtime-inventory.md`](../../architecture/dynamic-plugin-runtime-inventory.md)）。
- [x] 列出各插件实际注册和读取的能力接口，识别公开能力与内部宿主服务的差异（证据：[`dynamic-plugin-runtime-inventory.md`](../../architecture/dynamic-plugin-runtime-inventory.md) 的“实际注册与读取”）。
- [x] 标记长期持有裸服务实例的消费者及其生命周期所有者（证据：[`dynamic-plugin-runtime-inventory.md`](../../architecture/dynamic-plugin-runtime-inventory.md)）。
- [x] 输出当前运行时架构快照，明确“可逆卸载”不等于 Java 类热替换（证据：[`dynamic-plugin-runtime-inventory.md`](../../architecture/dynamic-plugin-runtime-inventory.md)）。

### M0.2 回归基线

- [x] 执行全量测试并保存环境、数量、耗时和失败分类（证据：[`dynamic-plugin-runtime-verification.md`](../../benchmarks/dynamic-plugin-runtime-verification.md)）。
- [x] 执行 `build`、可执行归档和分发包构建（证据：[`dynamic-plugin-runtime-verification.md`](../../benchmarks/dynamic-plugin-runtime-verification.md)）。
- [x] 建立普通对话、工具调用、权限拒绝、会话恢复、记忆召回、技能调用和多智能体协作夹具（证据：`dynamicPluginBusinessRegression`，30 个测试套件、96 项测试）。
- [x] 保存插件运行时现有装载、回滚、卸载和并发关闭测试结果（证据：[`dynamic-plugin-runtime-verification.md`](../../benchmarks/dynamic-plugin-runtime-verification.md)）。
- [x] 记录普通会话和插件启动的性能基线（证据：[`harness-runtime-report.md`](../../benchmarks/harness-runtime-report.md) 与 [`dynamic-plugin-runtime-report.md`](../../benchmarks/dynamic-plugin-runtime-report.md)）。

### M0 Gate

- [x] 已有失败与本轮回归可以明确区分（证据：[`dynamic-plugin-runtime-verification.md`](../../benchmarks/dynamic-plugin-runtime-verification.md)）。
- [x] 后续修改可以通过 `dynamicPluginBusinessRegression` 与专项测试逐项证明没有改变已覆盖的领域行为和数据格式。

## 4. M1：能力声明与兼容适配

### M1.1 核心类型

- [x] 新增 `CapabilityKey`，包含稳定能力接口和限定名。
- [x] 新增 `CapabilityOffer`，包含版本和独占属性。
- [x] 新增 `CapabilityRequirement`，包含版本约束、必需性和选择策略。
- [x] 新增不可变 `CapabilityManifest`。
- [x] 为所有类型补充空值、空字符串、非法版本和实现类误用校验。
- [x] 明确并校验能力契约允许的宿主包与类加载器边界。

### M1.2 插件接口兼容

- [x] 在 `CodePilotPlugin` 增加有默认实现的能力清单方法。
- [x] 保留现有 `PluginDescriptor` 构造方式和字段语义。
- [x] 将旧插件编号提供关系映射为内部 `LegacyPluginPresence` 合成能力和插件编号限定名。
- [x] 将旧 `requires/optional` 转换为合成能力需求。
- [x] 目录中存在旧可选依赖时保留装载顺序，不存在时不阻止消费者激活。
- [x] 兼容适配结果支持版本约束并保持当前错误信息关键字段。
- [x] 新旧声明同时存在时定义合并、冲突和优先级规则。

### M1.3 测试

- [x] 测试旧插件零修改时生成正确兼容清单。
- [x] 测试新插件只按能力接口声明依赖。
- [x] 测试必需、可选、独占和多提供者声明。
- [x] 测试非法契约、重复提供、重复需求和自依赖被拒绝。
- [x] 测试插件版本依赖兼容行为与改造前一致。

### M1 Gate

- [x] 原有插件无需修改即可通过现有 `mountAll()` 启动。
- [x] 新插件可以在不知道提供者插件编号的情况下声明能力需求。

## 5. M2：能力注册表与原子激活事务

### M2.1 能力注册表

- [x] 在现有 `ServiceRegistry` 外建立 `CapabilityRegistry` 视图，避免复制服务实例所有权。
- [x] 支持按能力接口、限定名、版本和作用域查询候选提供者。
- [x] 保留全局、Profile、Agent 的父子可见性，查询不向父作用域泄漏子能力。
- [x] 支持同作用域独占能力冲突检查、跨作用域覆盖和多提供者稳定排序。
- [x] 能力发布与撤销产生独立、单调递增的能力快照版本。
- [x] 查询操作不得隐式创建空作用域层。

### M2.2 激活事务

- [x] 新增暂存注册层或等价的激活事务机制。
- [x] `mount()` 期间的服务、命名提供者和事件订阅先进入暂存层。
- [x] 当前插件可以读取自己的暂存注册，其他插件不可见。
- [x] 提交前校验实际注册与 `CapabilityOffer` 一致。
- [x] 提交后再发布能力可用和插件激活事件。
- [x] 任一步骤失败时逆序关闭全部暂存资源。
- [x] 提交与回滚均支持重复调用且不会重复释放。

### M2.3 注册所有权

- [x] 每个能力记录提供插件、激活代次和作用域；服务注册句柄仍由插件注册层持有。
- [x] 禁止插件通过未受管路径向活动注册表写入服务（证据：`ServiceRegistryTest.mutationMethodsAreNotPublicPluginApi`；生产插件注册清单仅使用 `PluginContext`）。
- [x] 后台线程、定时任务和文件句柄可以加入插件拥有的组合注销句柄。
- [x] 关闭失败保留全部受抑制异常，并对外只暴露低敏诊断。

### M2.4 测试

- [x] 测试提交前能力全部不可见、提交后一次可见。
- [x] 测试声明了但未实际注册的能力导致激活失败。
- [x] 测试未声明的敏感能力注册被拒绝且无服务残留。
- [x] 测试多个注册中途失败时无残留服务或监听器。
- [x] 测试并发读取只能观察提交前或提交后的完整服务快照。

### M2 Gate

- [x] 插件激活具备原子可见性，失败不会污染现有活动能力。

## 6. M3：协调器与动态状态机

### M3.1 插件目录

- [x] 实现 Profile 级 `PluginCatalog`。
- [x] 支持内置插件、`ServiceLoader` 插件和宿主传入实例三种来源。
- [x] 保存插件来源、声明、当前状态、迁移版本和低敏失败类型的不可变快照；不暴露配置正文。
- [x] 重复插件编号默认拒绝，替换必须使用独立操作。
- [x] 目录操作具备请求编号和幂等结果。

### M3.2 能力求解

- [x] 按作用域、接口、限定名、版本和状态筛选候选提供者。
- [x] 实现精确限定名、最高兼容版本、配置优先和全部提供者策略。
- [x] 实现稳定的并列排序、精确限定名选择与歧义拒绝。
- [x] 构建消费者到提供者绑定及反向依赖关系，并在状态快照中公开绑定结果。
- [x] 检测无外部锚点的能力依赖环并输出循环诊断。
- [x] 可选能力默认不触发重启，显式 `RESTART_ON_CHANGE` 策略触发重新激活。

### M3.3 状态机

- [x] 扩展插件状态为发现、等待、激活、活动、静默、停用、非活动、失败和移除。
- [x] 定义并校验所有合法状态迁移，移除后不可再次迁移。
- [x] 状态记录结构化原因码、原因文本、协调版本、触发来源、插件来源和低敏失败类型。
- [x] 同一管理器串行协调，同一插件不得并发执行激活与停用。
- [x] 生命周期回调触发的目录变化只入队，不递归协调。

### M3.4 协调循环

- [x] 使用同步协调入口和管理队列串行处理同一 Profile 的变化。
- [x] 每轮基于不可变目录和能力快照计算动作。
- [x] 先按反向依赖顺序停用失效消费者，再激活满足条件的插件。
- [x] 每次事务后重新求解，直到稳定。
- [x] 合并生命周期回调产生的重复变化，避免递归协调（证据：`DynamicPluginManagerTest.repeatedQueuedManagementRequestIsCoalescedBeforeExecution`）。
- [x] 设置单轮最大动作数和振荡检测。

### M3.5 测试

- [x] 消费者先加入时进入等待，提供者后加入时自动激活。
- [x] 必需能力消失后消费者自动停用并进入等待。
- [x] 能力恢复后消费者自动重新激活。
- [x] 多提供者选择结果稳定，实际消费者绑定遵守 Profile 提供者偏好配置。
- [x] 无关插件激活失败不影响已有活动插件（证据：`DynamicPluginManagerTest.unrelatedActivationFailureDoesNotRollbackExistingActivePlugin`）。
- [x] 能力抖动不会造成无限协调。

### M3 Gate

- [x] 已实现完整的“能力出现即激活、能力消失即停用、能力恢复即重激活”闭环。

## 7. M4：租约、静默与热摘除

### M4.1 动态引用

- [x] 新增 `CapabilityRef<T>` 和幂等 `CapabilityLease<T>`。
- [x] 获取租约时绑定一个确定的提供者代次。
- [x] 静默开始后拒绝新租约。
- [x] 租约关闭减少在途计数，异常路径也必须释放。
- [x] 能力切换后旧引用可以获取新代次，不返回已停用实例。

### M4.2 静默协议

- [x] 插件状态进入静默后停止接收新调用。
- [x] 等待在途租约归零，等待时间有硬上限。
- [x] 超时后调用能力类别对应的取消策略。
- [x] 记录在途数量和超时原因；等待耗时通过状态事件时间戳和管理侧测量获得。
- [x] 不允许持有租约的线程反向等待协调器完成，避免死锁。

### M4.3 摘除与级联

- [x] 实现 `REJECT_IF_REQUIRED` 摘除模式并返回依赖清单。
- [x] 实现 `CASCADE` 模式，按反向依赖顺序停用消费者。
- [x] 有替代提供者时先停用消费者，再重新绑定并激活。
- [x] 无替代提供者时级联消费者保持等待，不能以空实现伪装正常。
- [x] 静态绑定消费者存在时，默认拒绝热摘除提供者。
- [x] 摘除完成后插件目录、服务层、监听器和后台资源均不可见。

### M4.4 替换

- [x] 新插件先完成描述、配置和能力声明校验。
- [x] 替换操作不允许相同插件编号同时活动两个代次。
- [x] 新插件激活失败时恢复旧插件和原绑定。
- [x] 旧插件无法恢复时进入明确降级状态并保留诊断（证据：`DynamicPluginManagerTest.failedReplacementAndFailedRestoreExposeExplicitDegradedState`）。

### M4.5 测试

- [x] 长调用执行期间摘除会等待租约完成。
- [x] 静默后新调用被明确拒绝或转向替代提供者。
- [x] 静默超时触发取消且运行时最终可关闭。
- [x] 级联摘除顺序与反向依赖关系一致。
- [x] 连续挂载和摘除后无监听器、线程和注册层泄漏。

### M4 Gate

- [x] 受信任插件实例可以在 Profile 运行期间安全挂载和摘除。
- [x] 文档和接口没有把实例热挂载误称为 Java 类代码热替换。

## 8. M5：作用域与管理接口

### M5.1 多级作用域

- [x] 父作用域能力变化只协调受影响的子树。
- [x] 子作用域提供者可以覆盖普通能力，但不能污染父作用域。
- [x] 父作用域不能绑定子作用域能力。
- [x] Agent 作用域关闭时先静默和停用插件，再删除服务层。
- [x] 子智能体能力与权限只能继承或收紧。

### M5.2 动态管理服务

- [x] 实现 `DynamicPluginRuntime.attach/retry/detach/replace/snapshot`。
- [x] 所有写操作支持请求编号幂等；现有同步管理器保证同 Profile 串行执行。
- [x] 默认只向宿主管理面暴露，不注册为模型可调用工具。
- [x] 管理接口拒绝网络地址、任意 JAR 路径和未知类名加载。
- [x] 运行时关闭后所有管理操作明确失败。

### M5.3 配置与命令

- [x] 为提供者优先级、静默期限、协调上限和动态能力开关增加严格校验的 Profile 配置。
- [x] 生产默认关闭动态写操作，显式设置 `dynamicEnabled` 后启用；静态采用和查询保持兼容。
- [x] `/plugins` 保留静态字段，并增加来源、能力、绑定、等待原因、在途调用和重试只读信息。
- [x] 未增加模型可调用的插件管理命令；宿主管理接口要求精确插件编号、确认、鉴权和低敏审计（证据：`DynamicPluginManagerTest.explicitManagementRequestRequiresAuthorizedCallerAndConfirmation`）。

### M5 Gate

- [x] 全局、Profile、Agent 三层动态能力语义清晰且安全限制不被放宽。

## 9. M6：内置插件分批迁移

### M6.1 基础能力

- [x] 迁移 `configuration`、`session`、`permission` 和 `hooks` 的提供声明。
- [x] 将对应消费者从插件编号依赖迁移到能力需求。
- [x] 验证会话、权限和钩子行为与基线一致（证据：`dynamicPluginBusinessRegression` 中的会话、权限交集和钩子测试）。

### M6.2 模型与工具

- [x] 迁移 `llm-provider`、`core-tools`、`mcp` 和应用工具插件。
- [x] 模型和命名提供者按限定名选择，不依赖具体插件编号。
- [x] 工具贡献者动态变化只影响新建工具集合或通过安全刷新点更新。
- [x] 验证权限交集、工具副作用分类和执行管线顺序不变（证据：`dynamicPluginBusinessRegression` 中的 `PermissionPolicyIntersectionTest`、`AgentLoopCharacterizationTest` 和 `ToolRuntimeTest`）。

### M6.3 记忆与技能

- [x] 迁移 `memory` 的必需会话/配置能力和可选模型/技能能力。
- [x] 迁移技能目录、技能执行、安装、灰度和蒸馏相关插件。
- [x] 动态停用不改变记忆事件仓、技能版本和审核状态（证据：`MemoryPluginIntegrationTest.dynamicDetachClosesOwnedIndexAndPreservesDurableMemory` 和 `DynamicPluginPersistenceIsolationIntegrationTest.dynamicSkillCatalogDetachPreservesVersionsAndReviewState`）。
- [x] 验证长期记忆召回、工作记忆读取和技能权限不变（证据：`dynamicPluginBusinessRegression` 中的 `MemoryContextServiceTest`、`SessionWorkingMemoryProjectionTest`、`AgentSkillIntegrationTest` 和 `ToolFilterScopeTest`）。

### M6.4 协作与 Agent

- [x] 迁移任务、团队、工作区、子智能体和 Agent 运行插件。
- [x] Agent 工厂按能力需求绑定模型、工具、权限、钩子和会话能力。
- [x] 活动 Agent 子作用域对静态绑定能力持有生命周期保护，关闭后释放（证据：`DynamicPluginManagerTest.descendantDependenciesParticipateInParentDetachSafetyChecks`；活动时阻止父提供者摘除，子作用域关闭后摘除成功）。
- [x] 验证任务认领、工作区冲突和子智能体权限不变（证据：`dynamicPluginBusinessRegression` 中的任务、子智能体、文件邮箱和工作区测试）。

### M6.5 兼容入口

- [x] `PluginManager.mountAll()` 通过新目录和协调器实现首次稳定等待。
- [x] `PluginManager.close()` 通过统一静默和反向依赖停用实现。
- [x] `ProfileRuntime` 原有公共查询方法保持兼容。
- [x] 未迁移插件继续通过合成能力运行。

### M6 Gate

- [x] 生产内置插件不再需要依赖具体提供者插件编号，确有实现绑定的例外均有说明。
- [x] Agent、工具、会话、记忆、技能和多智能体全链路行为无回归（证据：`dynamicPluginBusinessRegression` 及 140 个测试套件、530 项全量测试全部通过）。

## 10. M7：可观测性、安全与故障恢复

### M7.1 事件与指标

- [x] 发布插件等待、激活、静默、停用、失败和移除事件。
- [x] 发布能力可用和撤销事件；重绑和需求未满足通过生命周期状态及原因诊断。
- [x] 发布协调次数/耗时/动作数、租约数和静默次数/耗时/超时指标；振荡通过动作上限诊断。
- [x] 运行时事件与持久化会话事件保持边界，不重复驱动领域投影（证据：`SessionPluginTest.pluginLifecycleEventsDoNotBecomePersistedSessionFacts`）。
- [x] 指标为固定字段计数和耗时，不包含用户内容、路径、配置正文或密钥。

### M7.2 安全策略

- [x] 建立允许作为能力契约的包与宿主类加载器边界。
- [x] 标记不可由普通插件替换的宿主安全能力，并支持宿主按插件编号显式授权。
- [x] 动态工具能力仍经过静态权限上限和执行期权限检查。
- [x] 插件管理操作具备调用方鉴权、确认和低敏审计。
- [x] 异常消息沿用敏感信息清理机制。

### M7.3 恢复

- [x] 暂时性激活失败支持次数、退避和总期限有界的自动重试，以及手工提前重试。
- [x] 只有显式 `RetryablePluginException` 触发自动重试，配置、声明、安全和未知错误不自动重试。
- [x] 清理失败阻止同编号替换，并通过显式 `FORCE_ISOLATE` 提供人工处置入口。
- [x] 运行时关闭采用可配置静默期限，超时资源进入失败状态并可诊断、重试。
- [x] 协调期间插件激活抛出异常不会损坏会话、记忆或技能持久化数据（证据：`DynamicPluginPersistenceIsolationIntegrationTest.coordinatorFailureDoesNotCorruptSessionMemoryOrSkillData`；不等同于操作系统强制终止进程或断电测试）。

### M7 Gate

- [x] 每次动态变化都能从状态快照和低敏事件中解释原因与结果（证据：`DynamicPluginManagerTest.dynamicChangeSequenceIsExplainableFromSnapshotsAndLowSensitivityEvents`）。

## 11. M8：验证与交付

### M8.1 全量验证

- [x] 执行全量单元测试和集成测试。
- [x] 执行构建、可执行归档和分发包构建。
- [x] 执行普通对话、工具、权限、恢复、记忆、技能和多智能体回归（证据：`.\gradlew.bat dynamicPluginBusinessRegression`，30 个测试套件、96 项测试全部通过）。
- [x] 验证旧配置文件无需修改即可启动（证据：`ProfileRuntimeScopeIntegrationTest.legacyRuntimeFileWithoutPluginSettingsStartsInStaticCompatibleMode`）。
- [x] 验证动态能力关闭时与当前静态模式行为一致（证据：`ProfileRuntimeScopeIntegrationTest.omittedAndExplicitlyDisabledDynamicSettingsProduceTheSameStaticComposition`）。

### M8.2 动态场景

- [x] 消费者先加入、提供者后加入，消费者自动激活。
- [x] 提供者摘除、消费者停用、替代者加入，消费者自动恢复。
- [x] 多提供者歧义、版本不满足和依赖环均有明确诊断，歧义不会错误激活消费者。
- [x] 活动调用期间摘除遵守静默和期限。
- [x] 运行时关闭期间并发管理请求不造成死锁或资源泄漏。

### M8.3 压力与性能

- [x] 连续挂载和摘除同一插件 1,000 次，服务层和监听器回到基线。
- [x] 并发提交管理操作，验证幂等、串行化和最终状态。
- [x] 100 个插件、300 条能力声明协调性能达到规格目标或记录偏差（证据：[`dynamic-plugin-runtime-report.md`](../../benchmarks/dynamic-plugin-runtime-report.md)）。
- [x] 测量无动态变化时普通会话性能回归（证据：[`dynamic-plugin-runtime-report.md`](../../benchmarks/dynamic-plugin-runtime-report.md)）。
- [x] 检查线程、监听器、注册层、文件句柄和内存是否持续增长（证据：`DynamicPluginStressTest`、会话和记忆插件动态摘除文件移动测试；1,000 个已摘除插件实例至少 999 个可被垃圾回收）。

### M8.4 文档

- [x] 更新插件开发指南，说明能力提供、需求、动态引用和资源所有权。
- [x] 更新运行时架构文档和配置示例。
- [x] 更新 `/plugins` 和管理接口说明。
- [x] 明确受信任代码边界、热挂载边界和不支持事项。
- [x] 报告中不把计划能力写成已实现事实（证据：[`dynamic-plugin-runtime-verification.md`](../../benchmarks/dynamic-plugin-runtime-verification.md) 的“已知边界”）。

### M8 Gate

- [x] [`checklist.md`](./checklist.md) 全部通过并附验证证据。
- [x] 新运行时达到“能力依赖 + 运行时动态激活”，且未侵入其他领域功能（证据：生产插件清单、动态专项、业务回归、性能报告和全量构建）。
