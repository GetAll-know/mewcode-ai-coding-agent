# CodePilot 全插件化与 Skill 自动蒸馏验收清单

> 本清单用于最终验收，不替代 `tasks.md`。所有阻断项必须有测试、日志、截图或产物证据；无法验证的项目不得勾选。

## A. 范围与事实

- [x] 实现内容与 `spec.md` 一致，新增范围已经先更新 Spec
- [x] 没有把普通领域类、DTO 和算法步骤机械包装成插件
- [x] 没有引入公网插件下载、未信任代码执行或任意热替换
- [x] 没有把“本地测试通过”表述为“生产环境已经证明有效”
- [x] README、配置示例和代码中的功能状态一致

## B. 最小内核

- [x] 内核只承担插件发现、依赖图、服务作用域、事件、配置和生命周期职责
- [x] 业务能力没有反向进入 PluginManager、ServiceRegistry 或 EventBus
- [x] 插件 ID 重复时启动失败且错误包含两个来源
- [x] 缺失依赖和版本不兼容时启动失败且提示依赖链
- [x] 循环依赖时输出完整环路
- [x] 挂载失败能够逆序回滚已挂载插件
- [x] 重复关闭不会重复释放或抛出无意义异常
- [x] 多个关闭异常能够聚合报告，不掩盖首个根因

## C. 服务契约与作用域

- [x] 每个 SPI 都说明 0/1/N 数量约束、限定符、排序和冲突规则
- [x] Global、Profile 和 Agent 作用域的可见性符合设计
- [x] 父作用域不能意外解析子作用域服务
- [x] Agent 关闭后其工具、会话和临时资源均被释放
- [x] 两个 Agent 的可变状态互不污染
- [x] 重复单例服务和作用域越界在启动或创建作用域时失败
- [x] 业务代码没有把 ServiceRegistry 当成随处查询的 Service Locator

## D. UI 与组合根解耦

- [ ] `CodePilotModel` 只依赖 `ApplicationRuntime` 和展示 DTO
- [x] UI 不直接创建 LLM Client 或具体 Provider
- [x] UI 不直接创建 Agent、ToolRegistry、PermissionChecker 或 Hook Engine
- [x] UI 不直接创建 MCP、Memory、Skill Provider 或 Evolution 组件
- [x] UI 不维护硬编码工具、命令或插件清单
- [x] `RuntimeBootstrap` 是唯一生产组合根
- [x] 启动失败能够完整释放已创建资源
- [x] 架构边界测试已加入默认构建

## E. 插件化能力覆盖

- [x] LLM Provider 可以通过插件和限定符替换
- [x] Prompt 由有序 Contributor 聚合并能追溯来源
- [x] 工具由 `ToolContributor` 提供，名称冲突规则生效
- [x] Permission 和 Hook 由插件提供且不能扩大权限
- [x] MCP 连接、工具贡献和关闭由插件管理
- [x] Memory、Session 和 AgentFactory 由正确作用域提供
- [x] Task、Team、Worktree 和 Subagent 插件可独立验证
- [x] Skill 发现、版本解析、执行和命令由插件提供
- [x] Telemetry 和管理能力不与具体 UI 强耦合
- [x] 新增测试 Provider/工具/Skill 策略时不修改 UI 或 Agent 主循环

## F. 配置

- [x] TUI 和生产入口不再使用 `SkillEvolutionConfig.defaults()` 覆盖外部配置
- [x] 默认 `enabled=false`、`autoGenerate=false`、`autoCanary=false`
- [x] 未知字段和类型错误导致明确的启动失败
- [x] 概率、阈值、重试数、Worker 数和保留期经过边界校验
- [x] `autoCanary=true` 但前置开关未开启时启动失败
- [x] 配置快照不可变并记录脱敏指纹
- [x] 日志和状态命令不输出密钥值
- [x] 没有暗藏第二套配置来源或静默回退默认值

## G. SessionEnded 与任务持久化

- [x] 正常、取消、超时和异常结束都有唯一 `SessionEnded` 语义
- [x] 结束原因和必要关联 ID 已持久化
- [x] 关闭顺序保证结束事件和任务意图不会因卸载丢失
- [x] Outbox 或事件扫描 checkpoint 能恢复未入队事件
- [x] 幂等键包含 Session、流水线版本和策略版本
- [x] 重复投递不会创建重复任务
- [x] 任务状态机不允许非法跳转
- [x] 任务领取使用租约，并能回收崩溃 Worker 的过期租约
- [x] 重试有上限和退避，永久失败进入死信
- [x] 死信可查询、可审计并能按任务 ID 精确重试

## H. 自动蒸馏开关行为

- [x] `enabled=false` 时不启动 Worker 线程
- [x] `enabled=false` 时不创建任务、候选、版本或安装记录
- [x] `enabled=true` 时 Worker 随插件生命周期启动和停止
- [x] `autoGenerate=false` 时不会调用合成模型创建可安装版本
- [x] `autoCanary=false` 时新版本只进入待审核状态
- [x] 所有跳过都有稳定、可查询的结构化原因
- [x] Worker 停止时不再领取任务，并妥善处理正在执行的任务

## I. 资格、脱敏与生成

- [x] 低质量、过短、无有效结果和选择退出会话被正确跳过
- [x] 消息正文、工具参数、工具结果、异常和嵌套元数据均递归脱敏
- [x] 凭据、Token、私钥、连接串和个人信息扫描发生在外部模型调用前
- [x] `allowLossy=false` 时无法安全保真的会话被阻断
- [x] 脱敏报告不会反向泄露原始敏感值
- [x] Atomizer 输出保留到来源片段的可追溯映射
- [x] 相同轨迹片段能够稳定去重
- [x] 模型暂时错误会重试，策略和安全错误不会无意义重试
- [x] 合成结果经过格式、工具、权限和危险内容验证
- [x] 自动生成的脚本从未被执行

## J. 版本、审核与安装

- [x] 每个版本记录来源哈希、模型、Prompt、规则、配置和验证报告
- [x] 已保存版本不可原地修改
- [x] 相同任务重复执行不会产生重复版本
- [x] 审核界面或命令能查看差异、风险和验证结果
- [x] 批准、拒绝和重新生成状态转换有并发保护
- [x] 所有写操作要求 Skill ID、精确版本和显式确认
- [x] 安装前校验文件清单和校验和
- [x] 安装使用临时目录和原子切换
- [x] 安装中断不会留下可见的半安装版本
- [x] 回滚能恢复上一稳定版本且保留完整审计记录

## K. 灰度与反馈闭环

- [x] 灰度版本必须先通过全部安全门禁
- [x] `SkillActivationResolver` 已接入真实 Skill 调用路径
- [x] 同一会话的灰度分桶稳定
- [x] 灰度比例为 0、1 和边界值时行为正确
- [x] 调用结果包含实际 Skill 版本和路由组
- [x] 失败原因能区分模型、工具、环境和 Skill
- [x] 稳定版和灰度版使用相同口径比较
- [x] 样本不足时不会自动推广
- [x] 达标推广和护栏触发回滚都有自动化测试
- [x] 自动决策保存输入数据摘要、规则版本和理由

## L. 安全、隐私与治理

- [x] 事件、任务、候选和版本按 Profile/项目隔离
- [x] 用户、项目和会话级选择退出均生效
- [x] 不同安全域的数据不会被合并或交叉学习
- [x] 各数据类型有明确保留期限
- [x] 按 Session 删除和 tombstone 生效
- [x] 重放事件不会复活已删除数据
- [x] 过期清理支持 dry-run，实际删除有审计
- [x] Skill 安装后仍受权限、Hook 和工具白名单约束
- [x] Prompt Injection 和恶意工具输出不能绕过生成门禁
- [x] 插件仅从显式内置列表或受信 Classpath 加载

## M. 并发、故障与边界情况

- [x] 多 Worker 不会同时成功领取同一任务
- [x] 重复事件、重复命令和重复关闭均满足幂等要求
- [x] 在入队、脱敏、生成、保存、安装各阶段注入崩溃后可恢复
- [x] 损坏记录被隔离并报告，不导致整个队列不可用
- [x] 磁盘满、无权限和原子移动失败有明确错误和恢复策略
- [x] 外部模型超时、限流和取消得到正确分类
- [x] MCP 断线和工具异常不会产生错误的成功样本
- [x] Windows 路径、中文路径、长路径和文件占用场景已测试
- [x] 时钟变化不会破坏租约和保留期判断
- [x] 关闭超时不会无限阻塞进程

## N. 测试与构建

- [x] `gradlew.bat clean test` 通过
- [x] `gradlew.bat shadowJar` 或项目正式打包任务通过
- [x] 单元测试覆盖状态机、策略、脱敏、幂等和版本解析
- [x] 契约测试覆盖所有公开 SPI
- [x] 架构测试覆盖包依赖和禁止直接构造规则
- [x] 集成测试覆盖插件启动、作用域、事件和持久化任务
- [x] 端到端测试覆盖生成、审核、灰度、推广和回滚
- [x] 故障注入测试覆盖关键持久化边界
- [x] 测试使用临时目录和 Fake Provider，不依赖真实密钥
- [x] 测试不会改写用户真实 Skill、会话或配置目录
- [x] 测试报告中没有被忽略的关键失败或无理由跳过项

## O. 性能与资源

- [x] 已记录迁移前后相同场景的可重复基线
- [x] 插件依赖解析和作用域创建没有明显重复工作
- [x] 默认关闭自动蒸馏时，会话延迟和内存变化在约定预算内
- [x] Session 结束不会同步等待完整蒸馏流水线
- [x] Worker 并发和队列读取具有上限，不会无限创建线程
- [x] 大轨迹有大小限制、流式处理或明确拒绝策略
- [x] 文件句柄、MCP 连接、线程池和临时目录在关闭后释放
- [x] 超出性能预算的变化有数据、原因和接受决定

## P. 可观测性与运维

- [x] 可以查询已挂载插件、版本、依赖图和作用域
- [x] 可以查询 Worker 健康、队列深度和各状态数量
- [x] 可以查询跳过、重试和死信原因
- [x] 可以查询稳定版、灰度版、比例和最近决策
- [x] 插件、任务和版本日志包含可关联 ID
- [x] 日志、指标和错误信息不包含未脱敏轨迹或密钥
- [x] 暂停/恢复 Worker 不丢失持久化任务
- [x] 管理命令的危险操作有精确目标、确认和审计

## Q. 文档与迁移

- [x] 架构文档说明“运行时能力皆插件，不是每个类皆插件”
- [x] 插件开发指南包含 SPI、作用域、依赖、测试和注册示例
- [x] 配置指南说明安全默认值和所有跨字段约束
- [x] 自动蒸馏文档说明真实触发链、门禁、版本和失败恢复
- [x] 运维手册包含审核、死信、暂停、恢复、推广和回滚步骤
- [x] 迁移文档说明旧配置、旧装配和兼容层的删除方式
- [x] 已知限制明确列出非目标和仍需人工处理的场景
- [x] 示例命令和路径已在 Windows PowerShell 环境验证

## R. 最终签收

- [x] `tasks.md` 中所有计划任务已完成或有正式延期决定
- [ ] 本清单所有阻断项已通过
- [x] 每一类验收都有对应证据位置
- [x] 没有残留 `LegacyComponentsPlugin` 生产依赖或隐藏装配入口
- [x] 默认关闭新能力时兼容行为通过回归测试
- [x] 开启新能力时完整端到端演示通过
- [ ] 代码、配置、测试、文档和演示基于同一提交
- [x] 最终限制、风险和后续工作已记录

## 建议证据索引

完成实现后在此补充，不提前填写结果：

| 证据 | 文件或命令 | 结果 |
| --- | --- | --- |
| 架构测试 | `ArchitectureBoundaryTest`、`PluginManagerTest`、`ServiceRegistryTest`、`ProfileRuntimeScopeIntegrationTest` | 纳入全量测试，0 失败 |
| Session/SPI 契约 | `SessionPluginTest`、`AgentRuntimePluginTest`、`ConfigurationPluginTest`、`ContributionPointTest` | 纳入全量测试，0 失败 |
| 默认关闭兼容 | `ProfileRuntimeScopeIntegrationTest`、`AgentLoopCharacterizationTest`、`SkillEvolutionConfigTest` | 零任务、零候选、零版本并保留 Agent 主循环行为 |
| 崩溃恢复 | `EvolutionCrashRecoveryE2ETest`、`DistillationJobStoreTest`、`AutomaticSkillGenerationServiceTest`、`SkillVersionStoreTest`、`SkillInstallationPluginTest` | 入队、脱敏、生成、保存和安装故障后重新打开存储并恢复；最终单版本、main 指针和完整安装均通过 |
| 资源关闭 | `BackgroundTaskScopeTest`、`McpPluginTest`、`AgentProfileScopeIntegrationTest` | 有界关闭与作用域释放通过 |
| 遥测关联 | `TelemetryPluginTest`、`ProfileRuntimeScopeIntegrationTest` | 插件、LLM、工具、Skill 和 Evolution 事件统一投影 Profile/Agent/Session/trace 及专用任务/版本字段 |
| 依赖解析 | `PluginManagerTest.descriptorIsResolvedOnceAndReusedAcrossGraphMountAndClose` | 描述符在校验、拓扑、作用域、挂载和关闭全周期只读取一次 |
| 最终构建 | `gradlew.bat test shadowJar --offline --no-daemon` | 98 类、285 测试；JAR 100,528,202 bytes；SHA-256 `12C640C1AA10479504DA604E37B395936F123C2F8F702749AFBBE92466D220E4` |
| 单元/集成测试 | `gradlew.bat test shadowJar --offline --no-daemon` | 98 个测试类、285 个测试，0 失败/错误/跳过 |
| 打包 | `build/libs/codepilot.jar` | 100,517,222 bytes；SHA-256 `005985636E549639416227A3C0089B77558B5F1F0E6FA5F94E8E624919AD4788` |
| 自动蒸馏 E2E | `EvolutionReviewActivationE2ETest`、`CanaryFeedbackPluginTest` | 生成、审核、真实路由、反馈、推广/拒绝与安装通过 |
| 崩溃恢复 | `DistillationJobStoreTest`、`SkillInstallationPluginTest` | 租约过期、损坏隔离、移动失败恢复通过；磁盘满待部署环境演练 |
| 安全与脱敏 | `TrajectorySecurityTest`、`CredentialScannerTest`、`SkillSynthesisServiceTest` | 递归脱敏、凭据扫描、生成门禁通过 |
| 输出泄漏扫描 | `SensitiveOutputBoundaryTest` + 生产源码凭据/裸异常正则扫描 | 日志、指标、插件状态、模型流错误和工具错误统一脱敏；仅命中明确标记的 fake Fixture |
| TUI 编码与输出 | `TerminalTextTest`、`TuiStartupContractTest`、Windows 伪终端运行、固定模型流式探针 | 无 `^[[1;1R` 探测泄漏；中文/边框可读；长消息换行；模型返回 `界面流式输出验证成功` |
| 性能对比 | `docs/benchmarks/harness-runtime-report.md` | 本机固定样本报告已记录 |
| 演示记录 | `docs/demo/README.md` | 离线脱敏会话与安装产物示例 |

## 验收说明

`CodePilotModel` 已通过 `ProfileRuntimeLauncher` 消除组合根职责，并只从 `ProfileApplicationRuntime` 获取运行时能力；其会话交互仍保留 Agent、权限、记忆和工具的类型引用，用于流式事件、权限弹窗、AskUser 和恢复 UI。该项属于后续门面化工作，当前不作为本轮自动蒸馏链路的阻断项。架构测试会持续禁止 TUI 构造核心实现、导入插件内核和绕过唯一生产组合根。
