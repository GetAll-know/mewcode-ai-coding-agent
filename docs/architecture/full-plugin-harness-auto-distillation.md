# 全插件运行时与自动蒸馏链

当前实现由 `RuntimeBootstrap.startProfile()` 统一构建 Profile 运行时，新的蒸馏路径由插件生命周期驱动。

这里的边界原则是“运行时能力皆插件，不是每个类皆插件”：需要发现、启停、依赖、作用域或贡献点管理的能力由插件提供；普通领域对象、数据传输对象、存储算法和流水线步骤保持普通 Java 类型，不做机械包装。

## 启动与配置

`CodePilotModel` 初始化时读取 `.codepilot/runtime.yaml`（也可通过 `codepilot.runtime.config` 指定路径），由 `ConfigSnapshotLoader` 校验未知字段、类型、范围和跨字段约束。`enabled=false` 是安全默认值，此时协调器插件不会订阅事件、创建线程或写任务文件。

## 会话结束链

会话日志先写入 `session/ended` 并刷新文件，再由 `EventPublishingSessionEventLog` 发布 `SessionEnded`。`DistillationCoordinatorPlugin` 使用 `sessionId:pipelineVersion:policyVersion` 创建幂等任务。任务存储支持租约领取、过期回收、有限重试和死信。

进程重启时，协调器扫描 `.codepilot/sessions/*.events.jsonl`，按 SessionHeader 的 Profile 过滤后，为已经结束但尚未入队的会话补建任务；旧会话归入 `default`，已存在的幂等键不会重复创建。Worker 读取完整事件后执行资格判断、递归脱敏、原子化和候选路由。`autoGenerate=true` 时，达到审核门槛的候选使用脱敏证据合成并验证，随后保存内容寻址的不可变版本；`autoCanary=true` 还要求已有 main 回滚点，验证后的版本只进入 staging。

`CanaryFeedbackPlugin` 订阅真实 SessionEvent，按 Session 缓存调用轨迹，并在 `SessionEnded` 后用 `skill/invoked` 中记录的精确版本与实际路由组生成幂等评价。主路与灰度路使用同一评分口径；样本不足保持 staging，安全失败拒绝，达标后更新 main 并调用原子安装。观察起点取 `promote-staging` 审计时间，避免把单次会话开始时间误当作灰度周期。

## 运行时扩展点

`ApplicationRuntime` 是 UI 的稳定门面；`AgentFactory`、`ToolContributor`、`PromptContributor` 和强类型 `CommandContributor` 位于 `runtime.spi`。内置插件负责 LLM、记忆、权限、工具、MCP、Skill 目录、Agent 创建及 Evolution 管理命令，TUI 不再构造这些实现或维护具体命令清单。`SkillActivationResolver` 包装稳定哈希灰度路由，`VersionedSkillProvider` 从不可变版本目录加载真实执行内容；`OutcomeRecorder` 统一记录版本、路由组、成功状态和延迟。

`DistillationWorkerControl` 是协调器提供的运行时控制服务。暂停状态只阻止新的租约领取，正在执行的任务完成后正常落盘；健康快照包含 Worker 存活数、执行中任务数、最近领取时间和脱敏错误。配置来源与 SHA-256 指纹通过同一 `ConfigSnapshot` 暴露给状态命令。

## 已知边界

TUI 仍保留界面交互所需的 Agent 会话引用，公网插件下载、任意热替换和自动执行生成脚本仍不在范围内。生产流量统计显著性和多节点队列不在当前单机实现范围内。
