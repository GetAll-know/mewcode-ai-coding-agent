# 动态插件运行时生产清单

- 生成时间：2026-08-19T17:40:10.211049300Z
- 生成入口：`RuntimeBootstrap.startProfile`
- 复现命令：`.\gradlew.bat dynamicPluginRuntimeInventory`
- 动态写操作：关闭，使用生产默认值

## 生产调用链

```text
RuntimeBootstrap.startProfile
  -> 构造内置插件集合
  -> PluginManager.discover（合并当前类路径的服务加载插件）
  -> selectPlugins（应用启停配置）
  -> PluginManager.mountAll
  -> DynamicPluginManager.mountInitial
  -> CapabilityCoordinator 协调至稳定
  -> ProfileRuntime
```

## 核心契约

| 组件 | 当前契约 |
| --- | --- |
| `PluginDescriptor` | 定义插件编号、版本、兼容编号依赖、可选依赖、作用域和配置类型。 |
| `PluginContext` | 激活期暂存服务、命名提供者和监听器；提交后统一归属本次激活。 |
| `ServiceRegistry` | 按全局、配置空间、智能体作用域分层查找，并返回精确可撤销注册。 |
| `CompositeRegistration` | 按注册逆序幂等关闭资源，并保留多个关闭异常。 |

## 实际清单

| 插件编号 | 版本 | 状态 | 作用域 | 必需编号依赖 | 可选编号依赖 | 能力提供 | 能力需求 | 当前绑定 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| agent-runtime | 1.0.0 | ACTIVE | AGENT, GLOBAL, PROFILE | - | - | [com.codepilot.runtime.spi.AgentFactory@1.0.0, plugin:agent-runtime@1.0.0] | [com.codepilot.hook.HookEngine[REQUIRED], com.codepilot.llm.LlmClient[REQUIRED], com.codepilot.permission.PermissionChecker[REQUIRED], com.codepilot.runtime.spi.AgentToolRegistryFactory[REQUIRED], com.codepilot.runtime.spi.SessionFactory[REQUIRED]] | [com.codepilot.hook.HookEngine=BOUND->hooks@1.0.0, com.codepilot.llm.LlmClient=BOUND->llm-provider@1.0.0, com.codepilot.permission.PermissionChecker=BOUND->permission@1.0.0, com.codepilot.runtime.spi.AgentToolRegistryFactory=BOUND->core-tools@1.0.0, com.codepilot.runtime.spi.SessionFactory=BOUND->session@1.0.0] |
| application-tools | 1.0.0 | ACTIVE | AGENT, GLOBAL, PROFILE | - | - | [com.codepilot.runtime.plugin.builtin.ApplicationToolsPlugin$Services@1.0.0, com.codepilot.runtime.spi.ToolContributor/application-tools@1.0.0, plugin:application-tools@1.0.0] | [com.codepilot.permission.PermissionChecker[REQUIRED], com.codepilot.subagent.SubAgentTaskManager[REQUIRED], com.codepilot.task.TaskList[REQUIRED], com.codepilot.teams.TeamManager[REQUIRED], com.codepilot.worktree.WorktreeManager[REQUIRED]] | [com.codepilot.permission.PermissionChecker=BOUND->permission@1.0.0, com.codepilot.subagent.SubAgentTaskManager=BOUND->subagent@1.0.0, com.codepilot.task.TaskList=BOUND->task@1.0.0, com.codepilot.teams.TeamManager=BOUND->team@1.0.0, com.codepilot.worktree.WorktreeManager=BOUND->worktree@1.0.0] |
| canary-feedback | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [plugin:canary-feedback@1.0.0] | [com.codepilot.runtime.spi.SkillInstallationService[REQUIRED]] | [com.codepilot.runtime.spi.SkillInstallationService=BOUND->skill-installation@1.0.0] |
| configuration | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.codepilot.runtime.ConfigSnapshot@1.0.0, plugin:configuration@1.0.0] | - | - |
| core-tools | 1.0.0 | ACTIVE | AGENT, GLOBAL, PROFILE | - | - | [com.codepilot.runtime.spi.AgentToolRegistryFactory@1.0.0, plugin:core-tools@1.0.0] | - | - |
| data-governance | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.codepilot.evolution.governance.SessionDataGovernance@1.0.0, com.codepilot.evolution.governance.SessionTombstoneStore@1.0.0, plugin:data-governance@1.0.0] | - | - |
| distillation-coordinator | 1.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.codepilot.evolution.job.DistillationWorkerControl@1.0.0, plugin:distillation-coordinator@1.0] | - | - |
| evolution-commands | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.codepilot.runtime.spi.CommandContributor/evolution@1.0.0, plugin:evolution-commands@1.0.0] | [com.codepilot.evolution.governance.SessionDataGovernance[REQUIRED], com.codepilot.evolution.job.DistillationWorkerControl[REQUIRED], com.codepilot.runtime.spi.SkillInstallationService[REQUIRED]] | [com.codepilot.evolution.governance.SessionDataGovernance=BOUND->data-governance@1.0.0, com.codepilot.evolution.job.DistillationWorkerControl=BOUND->distillation-coordinator@1.0, com.codepilot.runtime.spi.SkillInstallationService=BOUND->skill-installation@1.0.0] |
| hooks | 1.0.0 | ACTIVE | AGENT, GLOBAL, PROFILE | - | - | [com.codepilot.hook.HookEngine@1.0.0, plugin:hooks@1.0.0] | - | - |
| llm-provider | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.codepilot.llm.LlmClient/inventory-provider@1.0.0, com.codepilot.llm.LlmClient@1.0.0, com.codepilot.runtime.spi.LlmClientFactory@1.0.0, com.codepilot.runtime.spi.PromptSnapshot@1.0.0, plugin:llm-provider@1.0.0] | - | - |
| mcp | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.codepilot.runtime.spi.McpConnector@1.0.0, plugin:mcp@1.0.0] | [com.codepilot.runtime.spi.AgentToolRegistryFactory[REQUIRED]] | [com.codepilot.runtime.spi.AgentToolRegistryFactory=BOUND->core-tools@1.0.0] |
| memory | 2.0.0 | ACTIVE | PROFILE | - | - | [com.codepilot.memory.v2.MemoryRuntimeIdentity@2.0.0, com.codepilot.memory.v2.api.MemoryService@2.0.0, com.codepilot.runtime.spi.ToolContributor/memory-v2@2.0.0, com.codepilot.runtime.spi.TurnContextContributor/memory@2.0.0, plugin:memory@2.0.0] | [com.codepilot.evolution.governance.SessionDataGovernance[OPTIONAL], com.codepilot.llm.LlmClient[OPTIONAL], com.codepilot.memory.v2.api.MemoryEncryptionProvider[OPTIONAL], com.codepilot.memory.v2.api.WorkingMemoryReader[OPTIONAL], com.codepilot.memory.v2.outbox.ProcedureCandidateDelivery[OPTIONAL], com.codepilot.memory.v2.retrieval.ExactTokenCounter[OPTIONAL], com.codepilot.memory.v2.retrieval.ModelRerankProvider[OPTIONAL], com.codepilot.memory.v2.retrieval.VectorRecallProvider[OPTIONAL], com.codepilot.runtime.ConfigSnapshot[REQUIRED], com.codepilot.runtime.spi.SessionFactory[REQUIRED]] | [com.codepilot.evolution.governance.SessionDataGovernance=BOUND->data-governance@1.0.0, com.codepilot.llm.LlmClient=BOUND->llm-provider@1.0.0, com.codepilot.memory.v2.api.MemoryEncryptionProvider=OPTIONAL_UNAVAILABLE, com.codepilot.memory.v2.api.WorkingMemoryReader=BOUND->session@1.0.0, com.codepilot.memory.v2.outbox.ProcedureCandidateDelivery=BOUND->memory-procedure-delivery@1.0.0, com.codepilot.memory.v2.retrieval.ExactTokenCounter=OPTIONAL_UNAVAILABLE, com.codepilot.memory.v2.retrieval.ModelRerankProvider=OPTIONAL_UNAVAILABLE, com.codepilot.memory.v2.retrieval.VectorRecallProvider=OPTIONAL_UNAVAILABLE, com.codepilot.runtime.ConfigSnapshot=BOUND->configuration@1.0.0, com.codepilot.runtime.spi.SessionFactory=BOUND->session@1.0.0] |
| memory-procedure-delivery | 1.0.0 | ACTIVE | PROFILE | - | - | [com.codepilot.memory.v2.outbox.ProcedureCandidateDelivery@1.0.0, plugin:memory-procedure-delivery@1.0.0] | - | - |
| permission | 1.0.0 | ACTIVE | AGENT, GLOBAL, PROFILE | - | - | [com.codepilot.permission.PermissionChecker@1.0.0, com.codepilot.runtime.spi.PluginPermissionPolicy@1.0.0, plugin:permission@1.0.0] | - | - |
| session | 1.0.0 | ACTIVE | AGENT, GLOBAL, PROFILE | - | - | [com.codepilot.memory.v2.api.WorkingMemoryReader@1.0.0, com.codepilot.runtime.spi.SessionFactory@1.0.0, plugin:session@1.0.0] | - | - |
| skill-catalog | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.codepilot.skill.provider.SkillProvider@1.0.0, plugin:skill-catalog@1.0.0] | - | - |
| skill-execution | 1.0.0 | ACTIVE | AGENT, GLOBAL, PROFILE | - | - | [com.codepilot.runtime.spi.SkillExecutionService@1.0.0, plugin:skill-execution@1.0.0] | [com.codepilot.runtime.spi.SessionFactory[REQUIRED], com.codepilot.skill.provider.SkillProvider[REQUIRED]] | [com.codepilot.runtime.spi.SessionFactory=BOUND->session@1.0.0, com.codepilot.skill.provider.SkillProvider=BOUND->skill-catalog@1.0.0] |
| skill-installation | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.codepilot.runtime.spi.SkillInstallationService@1.0.0, plugin:skill-installation@1.0.0] | - | - |
| subagent | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.codepilot.runtime.spi.ToolContributor/subagent-tools@1.0.0, com.codepilot.subagent.SubAgentTaskManager@1.0.0, plugin:subagent@1.0.0] | [com.codepilot.llm.LlmClient[REQUIRED], com.codepilot.permission.PermissionChecker[REQUIRED], com.codepilot.teams.TeamManager[REQUIRED], com.codepilot.worktree.WorktreeManager[REQUIRED]] | [com.codepilot.llm.LlmClient=BOUND->llm-provider@1.0.0, com.codepilot.permission.PermissionChecker=BOUND->permission@1.0.0, com.codepilot.teams.TeamManager=BOUND->team@1.0.0, com.codepilot.worktree.WorktreeManager=BOUND->worktree@1.0.0] |
| task | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.codepilot.runtime.spi.ToolContributor/task-tools@1.0.0, com.codepilot.task.TaskList@1.0.0, plugin:task@1.0.0] | - | - |
| team | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.codepilot.runtime.spi.ToolContributor/team-tools@1.0.0, com.codepilot.teams.TeamManager@1.0.0, plugin:team@1.0.0] | - | - |
| telemetry | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.codepilot.telemetry.TelemetryCollector@1.0.0, plugin:telemetry@1.0.0] | - | - |
| worktree | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.codepilot.runtime.spi.ToolContributor/worktree-tools@1.0.0, com.codepilot.worktree.WorktreeManager@1.0.0, plugin:worktree@1.0.0] | - | - |

清单来自真实生产组合根完成首次装载后的不可变状态快照。启动成功能够证明每项声明的
能力提供均由该插件本次激活的暂存层注册并完成提交。插件还可以注册不参与依赖求解的内部
宿主服务；这些注册同样受权限校验、原子提交和统一清理约束，但不会出现在“能力提供”列。

## 实际注册与读取

| 插件编号 | 本次激活实际注册 | 其中未公开为能力 | 实际服务查询 |
| --- | --- | --- | --- |
| agent-runtime | com.codepilot.runtime.spi.AgentFactory | - | providers:com.codepilot.runtime.spi.TurnContextContributor/*, singleton:com.codepilot.hook.HookEngine, singleton:com.codepilot.llm.LlmClient, singleton:com.codepilot.memory.v2.MemoryRuntimeIdentity, singleton:com.codepilot.memory.v2.api.WorkingMemoryReader, singleton:com.codepilot.permission.PermissionChecker, singleton:com.codepilot.runtime.spi.AgentToolRegistryFactory, singleton:com.codepilot.runtime.spi.SessionFactory |
| application-tools | com.codepilot.runtime.plugin.builtin.ApplicationToolsPlugin$Services, com.codepilot.runtime.spi.ToolContributor/application-tools | - | singleton:com.codepilot.permission.PermissionChecker, singleton:com.codepilot.subagent.SubAgentTaskManager, singleton:com.codepilot.task.TaskList, singleton:com.codepilot.worktree.WorktreeManager |
| canary-feedback | - | - | - |
| configuration | com.codepilot.runtime.ConfigSnapshot | - | - |
| core-tools | com.codepilot.runtime.spi.AgentToolRegistryFactory | - | providers-at:com.codepilot.runtime.spi.ToolContributor/*, singleton-at:com.codepilot.runtime.spi.PluginPermissionPolicy |
| data-governance | com.codepilot.evolution.governance.SessionDataGovernance, com.codepilot.evolution.governance.SessionTombstoneStore | - | - |
| distillation-coordinator | com.codepilot.evolution.job.DistillationWorkerControl | - | - |
| evolution-commands | com.codepilot.runtime.spi.CommandContributor/evolution | - | - |
| hooks | com.codepilot.hook.HookEngine | - | - |
| llm-provider | com.codepilot.llm.LlmClient, com.codepilot.llm.LlmClient/inventory-provider, com.codepilot.runtime.spi.LlmClientFactory, com.codepilot.runtime.spi.PromptSnapshot | - | providers:com.codepilot.runtime.spi.PromptContributor/* |
| mcp | com.codepilot.runtime.spi.McpConnector | - | singleton:com.codepilot.runtime.spi.AgentToolRegistryFactory |
| memory | com.codepilot.memory.v2.LegacyMemoryMigrator, com.codepilot.memory.v2.MemoryGovernanceService, com.codepilot.memory.v2.MemoryRuntimeIdentity, com.codepilot.memory.v2.ScopedMemoryStore, com.codepilot.memory.v2.api.MemoryService, com.codepilot.memory.v2.governance.LowSensitivityAuditQueryService, com.codepilot.memory.v2.governance.SessionTombstoneStore, com.codepilot.memory.v2.job.MemoryExtractionJobStore, com.codepilot.memory.v2.maintenance.MaintenanceStateStore, com.codepilot.memory.v2.maintenance.MemoryHealthService, com.codepilot.memory.v2.maintenance.MemoryMaintenanceService, com.codepilot.memory.v2.maintenance.MemoryOperationalMetrics, com.codepilot.memory.v2.outbox.PersistentSkillOutbox, com.codepilot.memory.v2.retrieval.PersistentLexicalIndex, com.codepilot.runtime.spi.CommandContributor/memory-v2, com.codepilot.runtime.spi.ToolContributor/memory-v2, com.codepilot.runtime.spi.TurnContextContributor/memory | com.codepilot.memory.v2.LegacyMemoryMigrator, com.codepilot.memory.v2.MemoryGovernanceService, com.codepilot.memory.v2.ScopedMemoryStore, com.codepilot.memory.v2.governance.LowSensitivityAuditQueryService, com.codepilot.memory.v2.governance.SessionTombstoneStore, com.codepilot.memory.v2.job.MemoryExtractionJobStore, com.codepilot.memory.v2.maintenance.MaintenanceStateStore, com.codepilot.memory.v2.maintenance.MemoryHealthService, com.codepilot.memory.v2.maintenance.MemoryMaintenanceService, com.codepilot.memory.v2.maintenance.MemoryOperationalMetrics, com.codepilot.memory.v2.outbox.PersistentSkillOutbox, com.codepilot.memory.v2.retrieval.PersistentLexicalIndex, com.codepilot.runtime.spi.CommandContributor/memory-v2 | singleton:com.codepilot.evolution.governance.SessionDataGovernance, singleton:com.codepilot.memory.v2.api.WorkingMemoryReader, singleton:com.codepilot.memory.v2.job.MemoryExtractionJobStore, singleton:com.codepilot.memory.v2.maintenance.MaintenanceStateStore, singleton:com.codepilot.memory.v2.outbox.PersistentSkillOutbox, singleton:com.codepilot.memory.v2.outbox.ProcedureCandidateDelivery, singleton:com.codepilot.memory.v2.retrieval.ExactTokenCounter, singleton:com.codepilot.runtime.spi.SessionFactory |
| memory-procedure-delivery | com.codepilot.memory.v2.outbox.ProcedureCandidateDelivery | - | - |
| permission | com.codepilot.permission.PermissionChecker, com.codepilot.runtime.spi.PluginPermissionPolicy | - | - |
| session | com.codepilot.memory.v2.api.WorkingMemoryReader, com.codepilot.runtime.spi.SessionFactory | - | - |
| skill-catalog | com.codepilot.skill.provider.SkillProvider | - | - |
| skill-execution | com.codepilot.runtime.spi.SkillExecutionService | - | singleton:com.codepilot.runtime.spi.SessionFactory, singleton:com.codepilot.skill.provider.SkillProvider |
| skill-installation | com.codepilot.evolution.install.SkillInstallationPlugin, com.codepilot.runtime.spi.SkillInstallationService | com.codepilot.evolution.install.SkillInstallationPlugin | - |
| subagent | com.codepilot.runtime.spi.ToolContributor/subagent-tools, com.codepilot.subagent.SubAgentTaskManager | - | singleton:com.codepilot.llm.LlmClient, singleton:com.codepilot.permission.PermissionChecker, singleton:com.codepilot.teams.TeamManager, singleton:com.codepilot.worktree.WorktreeManager |
| task | com.codepilot.runtime.spi.ToolContributor/task-tools, com.codepilot.task.TaskList | - | - |
| team | com.codepilot.runtime.spi.ToolContributor/team-tools, com.codepilot.teams.TeamManager | - | - |
| telemetry | com.codepilot.telemetry.TelemetryCollector | - | - |
| worktree | com.codepilot.runtime.spi.ToolContributor/worktree-tools, com.codepilot.worktree.WorktreeManager | - | - |

## 长期持有服务审计

| 消费者 | 持有的服务 | 生命周期所有者与保护 |
| --- | --- | --- |
| `AgentRuntimePlugin` | 模型、会话、工具工厂、权限、钩子 | `AgentFactory` 创建的智能体由智能体作用域关闭；活动调用使用能力租约保护可摘除提供者。 |
| `SubagentPlugin` | 模型、权限、团队、工作区 | 插件注册拥有工具贡献者和子智能体任务管理器；停用时先关闭子任务，再撤销注册。 |
| `ApplicationToolsPlugin` | 权限、任务、团队、工作区、子智能体任务 | 插件注册拥有聚合服务和工具贡献者；依赖变化先停用消费者。 |
| `SkillExecutionPlugin` | 技能目录、会话工厂 | 插件注册拥有技能执行服务；提供者变化按必需能力绑定重新激活。 |
| `MemoryPlugin` | 会话、工作记忆、模型及可选治理能力 | 插件复合注册拥有存储、索引、监听器和后台任务，静默后逆序关闭。 |
| `McpPlugin` | 工具注册工厂 | 插件注册拥有连接器；停用时关闭连接并撤销动态工具集合。 |

## 边界

这里的动态能力是受信任插件实例和服务注册的挂载、摘除与重新绑定，不是 Java 类定义热替换，
也不包含远程代码下载、未知归档加载或完整 Cordis 上下文与类型扩展体系。
