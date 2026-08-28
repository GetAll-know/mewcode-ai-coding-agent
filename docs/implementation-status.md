# Implementation status

记录日期：2026-08-17。

## 已实现且有自动化证据

- Plugin Runtime、Scope/Profile、SessionEvent/Projection、统一 ToolRuntime。
- Anthropic/OpenAI/OpenAI-compatible Provider 适配与统一流契约。
- in-process/background/fork/team/worktree SubAgent Provider 和权限收窄。
- 分层 SkillProvider、SkillExecutor inline/fork、压缩后 Skill 恢复。
- Skill Evolution 的脱敏、Atom、聚类、生成校验、版本、人工审核、安装、Canary 和评价。
- 事件驱动 Telemetry 与本地审核命令。
- 外部运行时配置快照、严格字段/跨字段校验和脱敏配置指纹。
- `SessionEnded` 持久化后发布、幂等蒸馏任务、租约领取、过期回收、有限重试、死信和人工重试。
- 协调器插件启动恢复扫描，以及生产 TUI 中的轨迹筛选、递归脱敏、原子化和候选路由接线。
- Skill 真实调用路径的版本、路由、成功状态、失败类别和延迟记录。
- `RuntimeBootstrap.startProfile()` 作为生产组合根，LLM、记忆、权限、工具、MCP、Skill 目录和 AgentFactory 均由内置插件挂载并从作用域解析。
- `LegacyComponentsPlugin` 已移出生产源码，仅保留为测试迁移夹具。
- 文件 Skill 调用已接入 `SkillActivationResolver`，可按会话稳定选择 main/staging/pinned 精确不可变版本。
- 持久化任务支持配置化指数退避、延迟领取、损坏记录隔离、死信查询和按任务 ID 精确重试。
- Session 删除采用 tombstone-first，实时事件与启动恢复扫描均不会复活已删除会话；保留期清理支持 dry-run 和审计。
- Profile 运行时实现 `ApplicationRuntime` 会话、输入、取消、状态和幂等关闭门面，插件启停配置已进入生产组合根。
- `autoGenerate=true` 时，审核就绪候选会使用脱敏证据执行合成校验并保存内容寻址的不可变 baby 版本；关闭时不会调用合成器。
- `autoCanary=true` 仅在存在 main 回滚点且生成物通过证据、工具、路径和大小门禁后进入 staging，main 不会被自动覆盖。
- 真实 Skill 调用结果会按精确版本与实际 main/staging 路由写入持久化评价；样本门槛与观察窗口来自外部配置，达标后自动推广并原子安装，安全失败自动拒绝且保留 main。
- Worker 提供暂停、恢复和健康快照；暂停只停止领取新任务，不修改持久化队列。
- Evolution 与治理命令由强类型 `CommandContributor` 插件贡献，TUI 不再维护具体命令清单；命令名称和别名冲突会在注册时失败。
- 非默认 Profile 的任务、候选、版本、评价、tombstone 与安装目录独立；启动恢复扫描按 SessionHeader 中的 Profile 过滤，旧会话归入 `default`。
- Windows 中文项目路径的 Gradle 测试类路径已通过系统临时目录中的纯英文编译输出镜像修复。
- 不可变 Skill 版本包含确定性的来源哈希、合成器、Prompt/验证规则版本、配置指纹、验证摘要和证据时间。
- 用户、项目和 Session 三级选择退出均在任务创建前生效；用户或项目退出时为零 Worker、零任务和零生成。
- 安装前重新计算版本内容地址并核对声明文件集合与逐文件内容；篡改文件和额外文件在物化前失败。
- 审核清单状态使用版本存储的同锁原子读改写，并发推广、固定、禁用和拒绝不会丢失彼此的字段更新。
- 统一会话资格策略在处理前拒绝未结束、退出、lossy、过短和无有效结果的轨迹，并保存稳定结构化跳过原因。
- 递归脱敏覆盖凭据、连接串、用户路径、邮箱和手机号；外部合成器调用前再次扫描，生成结果拒绝 Prompt Injection、权限绕过、危险删除指令、敏感值和绝对用户路径。
- 单条蒸馏轨迹默认最多 10,000 个事件，可由外部配置收窄；超限在资格阶段以稳定原因跳过，轨迹选择器再次强制校验。
- 蒸馏失败按可重试、取消和永久失败分类；任务错误持久化前脱敏，超时、限流、网络错误退避重试，取消跳过，策略类错误直接进入死信。
- 租约与保留期使用可注入时钟，自动测试覆盖墙上时钟回拨和向前跳变。
- 事件订阅者故障与发布者隔离并进入事件总线健康快照；蒸馏队列、生成、安装和灰度阶段发布低敏遥测事件。
- 事件总线和蒸馏 Worker 已实现统一 `HealthCheck` SPI；运行时聚合视图只包含离散状态、异常类型和数值指标，不携带异常消息或用户数据。
- 核心、任务、团队、工作树、子 Agent 和应用工具均在 Agent Scope 创建新实例；MCP 共享 Profile 连接但向每个 Agent 发布独立代理，Agent 关闭时释放其工具集合。
- 独立 `SessionPlugin` 统一拥有会话日志创建、恢复、终态发布和关闭；`AgentFactory` 使用强类型请求绑定已打开 Session，缺失 Session 在创建阶段失败。
- 领域层不再引用 TUI 问答数据或动画工具；架构测试禁止领域到 TUI、插件实现间直接导入及业务层使用 `ServiceRegistry`。
- 候选已持久化但生成前崩溃时，重启会从候选状态恢复幂等版本生成，不会把缺失版本的任务误报为成功。
- TUI 的 MCP 连接和记忆预取虚拟线程由有界后台任务作用域统一关闭，临时模型客户端在预取结束后释放。
- 蒸馏遥测具有 Profile、Agent、Session、任务和版本的强类型关联字段，诊断值继续经过低敏处理。
- 生产组合根现在显式创建 Global -> Profile -> Agent 作用域；只支持 Global 的受信插件挂载到可见父作用域，Global 插件反向依赖 Profile 插件会在启动阶段失败。
- 默认关闭自动蒸馏时，普通 Session 结束不会创建任务、候选或版本文件；禁用可选遥测插件可降级启动，禁用被依赖的核心工具插件会报告依赖方和缺失插件。
- Skill 查找、版本解析、inline/fork 分派和 Outcome 记录已迁入 `SkillExecutionPlugin`，TUI 不再直接持有 Skill Provider；可替换 Provider 契约、精确版本和结果记录的定向回归已通过。
- TUI 不再直接定位或加载运行时配置，也不再直接调用 `RuntimeBootstrap`；生产入口通过 `ProfileRuntimeLauncher` 注入唯一组合根，架构测试固定该边界。
- 审核支持按精确候选附理由重新生成；理由脱敏后进入合成上下文和决定审计，产物继续执行证据、工具、路径、危险内容校验并保存为不可变版本。
- 轨迹、日志、指标、插件状态、模型流错误和工具错误共用同一敏感文本规则；输出边界测试和生产源码扫描禁止密钥、连接串、用户路径及个人信息泄漏。
- 同一 JVM 的固定普通会话基准已比较迁移前直接持久化、当前 SessionPlugin 和默认关闭蒸馏三条路径；延迟、每会话分配、任务文件与 Worker 线程均在文档化预算内。
- PluginManager 的依赖校验、拓扑、作用域解析、挂载和关闭共用一次性描述符缓存；插件描述符全生命周期只读取一次。
- Agent 绑定的会话记录器为 LLM、工具和 Skill 事件统一加入 Profile/Agent/Session/trace，工具执行使用真实 Agent Scope ID；插件生命周期和 Evolution 遥测使用同一关联字段口径。
- Headless 评测入口不再直接创建模型客户端、默认工具注册中心、权限检查器和 Agent，改为通过生产组合根创建并有界关闭 Profile/Session/Agent；评测专用延迟工具只附加到作用域提供的工具集合。

当前源码完整构建为 98 个测试类、285 个测试，0 失败、0 错误、0 跳过；`test shadowJar` 成功，权限交集、Agent 运行时、Skill 执行、结果治理、Profile 作用域、TUI 启动门面、Headless 生命周期、审核重新生成、全阶段崩溃恢复、敏感输出治理、关联字段、描述符缓存、插件展示 DTO、TUI 包依赖、生产组合根唯一入口、终端编码、宽字符视口、显式运行时初始化和兼容流式内容均已纳入。当前产物与哈希见 `docs/validation-report.md`。

验证基于 fake Provider、协议 fixture、临时目录、临时 Git 仓库和本机基准，不代表外部模型服务 SLA 或生产容量。

## 仍属后续路线图

- 远程插件市场或不受信任插件沙箱；本轮明确不支持网络下载执行。
- 自动执行生成脚本；本轮明确禁止。
- 生产流量上的阈值调优和统计显著性模型；当前 7/10、0.2 和评分权重是可配置初值。
- 跨文件语义冲突自动合并；Worktree 只做隔离与 fail-closed 文件冲突门禁。
- Node/Python xskill 或完整 Cordis 运行时依赖；本轮采用 Java 原生轻量实现。
- TUI 仍直接持有部分 Agent 会话对象用于界面交互；后续可以继续把输入、取消和状态查询完全收敛到 `ApplicationRuntime` 门面。
- 生产流量上的自动阈值调优、统计显著性与跨机器集中式调度仍未实现；当前闭环是单机持久化、固定规则与可配置门槛。
- 持久化追加边界通过可移植故障注入覆盖磁盘满和无权限，失败时状态不前移且恢复后可重试；安装还覆盖原子移动失败、文件占用与旧版本恢复。目标部署环境仍应执行真实文件系统演练。
- 原始事件、脱敏证据、候选与审计已有独立外部期限配置；当前自动物理清理仍只覆盖 Session 事件。混合多个 Session 的候选和不可变版本在缺少逐记录时间戳与精确证据引用计数时不会直接级联删除。
