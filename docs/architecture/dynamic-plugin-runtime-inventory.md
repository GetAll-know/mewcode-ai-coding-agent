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
| agent-runtime | 1.0.0 | ACTIVE | AGENT, GLOBAL, PROFILE | - | - | [com.mewcode.runtime.spi.AgentFactory@1.0.0, plugin:agent-runtime@1.0.0] | [com.mewcode.hook.HookEngine[REQUIRED], com.mewcode.llm.LlmClient[REQUIRED], com.mewcode.permission.PermissionChecker[REQUIRED], com.mewcode.runtime.spi.AgentToolRegistryFactory[REQUIRED], com.mewcode.runtime.spi.SessionFactory[REQUIRED]] | [com.mewcode.hook.HookEngine=BOUND->hooks@1.0.0, com.mewcode.llm.LlmClient=BOUND->llm-provider@1.0.0, com.mewcode.permission.PermissionChecker=BOUND->permission@1.0.0, com.mewcode.runtime.spi.AgentToolRegistryFactory=BOUND->core-tools@1.0.0, com.mewcode.runtime.spi.SessionFactory=BOUND->session@1.0.0] |
| application-tools | 1.0.0 | ACTIVE | AGENT, GLOBAL, PROFILE | - | - | [com.mewcode.runtime.plugin.builtin.ApplicationToolsPlugin$Services@1.0.0, com.mewcode.runtime.spi.ToolContributor/application-tools@1.0.0, plugin:application-tools@1.0.0] | [com.mewcode.permission.PermissionChecker[REQUIRED], com.mewcode.subagent.SubAgentTaskManager[REQUIRED], com.mewcode.task.TaskList[REQUIRED], com.mewcode.teams.TeamManager[REQUIRED], com.mewcode.worktree.WorktreeManager[REQUIRED]] | [com.mewcode.permission.PermissionChecker=BOUND->permission@1.0.0, com.mewcode.subagent.SubAgentTaskManager=BOUND->subagent@1.0.0, com.mewcode.task.TaskList=BOUND->task@1.0.0, com.mewcode.teams.TeamManager=BOUND->team@1.0.0, com.mewcode.worktree.WorktreeManager=BOUND->worktree@1.0.0] |
| canary-feedback | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [plugin:canary-feedback@1.0.0] | [com.mewcode.runtime.spi.SkillInstallationService[REQUIRED]] | [com.mewcode.runtime.spi.SkillInstallationService=BOUND->skill-installation@1.0.0] |
| configuration | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.mewcode.runtime.ConfigSnapshot@1.0.0, plugin:configuration@1.0.0] | - | - |
| core-tools | 1.0.0 | ACTIVE | AGENT, GLOBAL, PROFILE | - | - | [com.mewcode.runtime.spi.AgentToolRegistryFactory@1.0.0, plugin:core-tools@1.0.0] | - | - |
| data-governance | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.mewcode.evolution.governance.SessionDataGovernance@1.0.0, com.mewcode.evolution.governance.SessionTombstoneStore@1.0.0, plugin:data-governance@1.0.0] | - | - |
| distillation-coordinator | 1.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.mewcode.evolution.job.DistillationWorkerControl@1.0.0, plugin:distillation-coordinator@1.0] | - | - |
| evolution-commands | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.mewcode.runtime.spi.CommandContributor/evolution@1.0.0, plugin:evolution-commands@1.0.0] | [com.mewcode.evolution.governance.SessionDataGovernance[REQUIRED], com.mewcode.evolution.job.DistillationWorkerControl[REQUIRED], com.mewcode.runtime.spi.SkillInstallationService[REQUIRED]] | [com.mewcode.evolution.governance.SessionDataGovernance=BOUND->data-governance@1.0.0, com.mewcode.evolution.job.DistillationWorkerControl=BOUND->distillation-coordinator@1.0, com.mewcode.runtime.spi.SkillInstallationService=BOUND->skill-installation@1.0.0] |
| hooks | 1.0.0 | ACTIVE | AGENT, GLOBAL, PROFILE | - | - | [com.mewcode.hook.HookEngine@1.0.0, plugin:hooks@1.0.0] | - | - |
| llm-provider | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.mewcode.llm.LlmClient/inventory-provider@1.0.0, com.mewcode.llm.LlmClient@1.0.0, com.mewcode.runtime.spi.LlmClientFactory@1.0.0, com.mewcode.runtime.spi.PromptSnapshot@1.0.0, plugin:llm-provider@1.0.0] | - | - |
| mcp | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.mewcode.runtime.spi.McpConnector@1.0.0, plugin:mcp@1.0.0] | [com.mewcode.runtime.spi.AgentToolRegistryFactory[REQUIRED]] | [com.mewcode.runtime.spi.AgentToolRegistryFactory=BOUND->core-tools@1.0.0] |
| memory | 2.0.0 | ACTIVE | PROFILE | - | - | [com.mewcode.memory.v2.MemoryRuntimeIdentity@2.0.0, com.mewcode.memory.v2.api.MemoryService@2.0.0, com.mewcode.runtime.spi.ToolContributor/memory-v2@2.0.0, com.mewcode.runtime.spi.TurnContextContributor/memory@2.0.0, plugin:memory@2.0.0] | [com.mewcode.evolution.governance.SessionDataGovernance[OPTIONAL], com.mewcode.llm.LlmClient[OPTIONAL], com.mewcode.memory.v2.api.MemoryEncryptionProvider[OPTIONAL], com.mewcode.memory.v2.api.WorkingMemoryReader[OPTIONAL], com.mewcode.memory.v2.outbox.ProcedureCandidateDelivery[OPTIONAL], com.mewcode.memory.v2.retrieval.ExactTokenCounter[OPTIONAL], com.mewcode.memory.v2.retrieval.ModelRerankProvider[OPTIONAL], com.mewcode.memory.v2.retrieval.VectorRecallProvider[OPTIONAL], com.mewcode.runtime.ConfigSnapshot[REQUIRED], com.mewcode.runtime.spi.SessionFactory[REQUIRED]] | [com.mewcode.evolution.governance.SessionDataGovernance=BOUND->data-governance@1.0.0, com.mewcode.llm.LlmClient=BOUND->llm-provider@1.0.0, com.mewcode.memory.v2.api.MemoryEncryptionProvider=OPTIONAL_UNAVAILABLE, com.mewcode.memory.v2.api.WorkingMemoryReader=BOUND->session@1.0.0, com.mewcode.memory.v2.outbox.ProcedureCandidateDelivery=BOUND->memory-procedure-delivery@1.0.0, com.mewcode.memory.v2.retrieval.ExactTokenCounter=OPTIONAL_UNAVAILABLE, com.mewcode.memory.v2.retrieval.ModelRerankProvider=OPTIONAL_UNAVAILABLE, com.mewcode.memory.v2.retrieval.VectorRecallProvider=OPTIONAL_UNAVAILABLE, com.mewcode.runtime.ConfigSnapshot=BOUND->configuration@1.0.0, com.mewcode.runtime.spi.SessionFactory=BOUND->session@1.0.0] |
| memory-procedure-delivery | 1.0.0 | ACTIVE | PROFILE | - | - | [com.mewcode.memory.v2.outbox.ProcedureCandidateDelivery@1.0.0, plugin:memory-procedure-delivery@1.0.0] | - | - |
| permission | 1.0.0 | ACTIVE | AGENT, GLOBAL, PROFILE | - | - | [com.mewcode.permission.PermissionChecker@1.0.0, com.mewcode.runtime.spi.PluginPermissionPolicy@1.0.0, plugin:permission@1.0.0] | - | - |
| session | 1.0.0 | ACTIVE | AGENT, GLOBAL, PROFILE | - | - | [com.mewcode.memory.v2.api.WorkingMemoryReader@1.0.0, com.mewcode.runtime.spi.SessionFactory@1.0.0, plugin:session@1.0.0] | - | - |
| skill-catalog | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.mewcode.skill.provider.SkillProvider@1.0.0, plugin:skill-catalog@1.0.0] | - | - |
| skill-execution | 1.0.0 | ACTIVE | AGENT, GLOBAL, PROFILE | - | - | [com.mewcode.runtime.spi.SkillExecutionService@1.0.0, plugin:skill-execution@1.0.0] | [com.mewcode.runtime.spi.SessionFactory[REQUIRED], com.mewcode.skill.provider.SkillProvider[REQUIRED]] | [com.mewcode.runtime.spi.SessionFactory=BOUND->session@1.0.0, com.mewcode.skill.provider.SkillProvider=BOUND->skill-catalog@1.0.0] |
| skill-installation | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.mewcode.runtime.spi.SkillInstallationService@1.0.0, plugin:skill-installation@1.0.0] | - | - |
| subagent | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.mewcode.runtime.spi.ToolContributor/subagent-tools@1.0.0, com.mewcode.subagent.SubAgentTaskManager@1.0.0, plugin:subagent@1.0.0] | [com.mewcode.llm.LlmClient[REQUIRED], com.mewcode.permission.PermissionChecker[REQUIRED], com.mewcode.teams.TeamManager[REQUIRED], com.mewcode.worktree.WorktreeManager[REQUIRED]] | [com.mewcode.llm.LlmClient=BOUND->llm-provider@1.0.0, com.mewcode.permission.PermissionChecker=BOUND->permission@1.0.0, com.mewcode.teams.TeamManager=BOUND->team@1.0.0, com.mewcode.worktree.WorktreeManager=BOUND->worktree@1.0.0] |
| task | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.mewcode.runtime.spi.ToolContributor/task-tools@1.0.0, com.mewcode.task.TaskList@1.0.0, plugin:task@1.0.0] | - | - |
| team | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.mewcode.runtime.spi.ToolContributor/team-tools@1.0.0, com.mewcode.teams.TeamManager@1.0.0, plugin:team@1.0.0] | - | - |
| telemetry | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.mewcode.telemetry.TelemetryCollector@1.0.0, plugin:telemetry@1.0.0] | - | - |
| worktree | 1.0.0 | ACTIVE | GLOBAL, PROFILE | - | - | [com.mewcode.runtime.spi.ToolContributor/worktree-tools@1.0.0, com.mewcode.worktree.WorktreeManager@1.0.0, plugin:worktree@1.0.0] | - | - |

清单来自真实生产组合根完成首次装载后的不可变状态快照。启动成功能够证明每项声明的
能力提供均由该插件本次激活的暂存层注册并完成提交。插件还可以注册不参与依赖求解的内部
宿主服务；这些注册同样受权限校验、原子提交和统一清理约束，但不会出现在“能力提供”列。

## 实际注册与读取

| 插件编号 | 本次激活实际注册 | 其中未公开为能力 | 实际服务查询 |
| --- | --- | --- | --- |
| agent-runtime | com.mewcode.runtime.spi.AgentFactory | - | providers:com.mewcode.runtime.spi.TurnContextContributor/*, singleton:com.mewcode.hook.HookEngine, singleton:com.mewcode.llm.LlmClient, singleton:com.mewcode.memory.v2.MemoryRuntimeIdentity, singleton:com.mewcode.memory.v2.api.WorkingMemoryReader, singleton:com.mewcode.permission.PermissionChecker, singleton:com.mewcode.runtime.spi.AgentToolRegistryFactory, singleton:com.mewcode.runtime.spi.SessionFactory |
| application-tools | com.mewcode.runtime.plugin.builtin.ApplicationToolsPlugin$Services, com.mewcode.runtime.spi.ToolContributor/application-tools | - | singleton:com.mewcode.permission.PermissionChecker, singleton:com.mewcode.subagent.SubAgentTaskManager, singleton:com.mewcode.task.TaskList, singleton:com.mewcode.worktree.WorktreeManager |
| canary-feedback | - | - | - |
| configuration | com.mewcode.runtime.ConfigSnapshot | - | - |
| core-tools | com.mewcode.runtime.spi.AgentToolRegistryFactory | - | providers-at:com.mewcode.runtime.spi.ToolContributor/*, singleton-at:com.mewcode.runtime.spi.PluginPermissionPolicy |
| data-governance | com.mewcode.evolution.governance.SessionDataGovernance, com.mewcode.evolution.governance.SessionTombstoneStore | - | - |
| distillation-coordinator | com.mewcode.evolution.job.DistillationWorkerControl | - | - |
| evolution-commands | com.mewcode.runtime.spi.CommandContributor/evolution | - | - |
| hooks | com.mewcode.hook.HookEngine | - | - |
| llm-provider | com.mewcode.llm.LlmClient, com.mewcode.llm.LlmClient/inventory-provider, com.mewcode.runtime.spi.LlmClientFactory, com.mewcode.runtime.spi.PromptSnapshot | - | providers:com.mewcode.runtime.spi.PromptContributor/* |
| mcp | com.mewcode.runtime.spi.McpConnector | - | singleton:com.mewcode.runtime.spi.AgentToolRegistryFactory |
| memory | com.mewcode.memory.v2.LegacyMemoryMigrator, com.mewcode.memory.v2.MemoryGovernanceService, com.mewcode.memory.v2.MemoryRuntimeIdentity, com.mewcode.memory.v2.ScopedMemoryStore, com.mewcode.memory.v2.api.MemoryService, com.mewcode.memory.v2.governance.LowSensitivityAuditQueryService, com.mewcode.memory.v2.governance.SessionTombstoneStore, com.mewcode.memory.v2.job.MemoryExtractionJobStore, com.mewcode.memory.v2.maintenance.MaintenanceStateStore, com.mewcode.memory.v2.maintenance.MemoryHealthService, com.mewcode.memory.v2.maintenance.MemoryMaintenanceService, com.mewcode.memory.v2.maintenance.MemoryOperationalMetrics, com.mewcode.memory.v2.outbox.PersistentSkillOutbox, com.mewcode.memory.v2.retrieval.PersistentLexicalIndex, com.mewcode.runtime.spi.CommandContributor/memory-v2, com.mewcode.runtime.spi.ToolContributor/memory-v2, com.mewcode.runtime.spi.TurnContextContributor/memory | com.mewcode.memory.v2.LegacyMemoryMigrator, com.mewcode.memory.v2.MemoryGovernanceService, com.mewcode.memory.v2.ScopedMemoryStore, com.mewcode.memory.v2.governance.LowSensitivityAuditQueryService, com.mewcode.memory.v2.governance.SessionTombstoneStore, com.mewcode.memory.v2.job.MemoryExtractionJobStore, com.mewcode.memory.v2.maintenance.MaintenanceStateStore, com.mewcode.memory.v2.maintenance.MemoryHealthService, com.mewcode.memory.v2.maintenance.MemoryMaintenanceService, com.mewcode.memory.v2.maintenance.MemoryOperationalMetrics, com.mewcode.memory.v2.outbox.PersistentSkillOutbox, com.mewcode.memory.v2.retrieval.PersistentLexicalIndex, com.mewcode.runtime.spi.CommandContributor/memory-v2 | singleton:com.mewcode.evolution.governance.SessionDataGovernance, singleton:com.mewcode.memory.v2.api.WorkingMemoryReader, singleton:com.mewcode.memory.v2.job.MemoryExtractionJobStore, singleton:com.mewcode.memory.v2.maintenance.MaintenanceStateStore, singleton:com.mewcode.memory.v2.outbox.PersistentSkillOutbox, singleton:com.mewcode.memory.v2.outbox.ProcedureCandidateDelivery, singleton:com.mewcode.memory.v2.retrieval.ExactTokenCounter, singleton:com.mewcode.runtime.spi.SessionFactory |
| memory-procedure-delivery | com.mewcode.memory.v2.outbox.ProcedureCandidateDelivery | - | - |
| permission | com.mewcode.permission.PermissionChecker, com.mewcode.runtime.spi.PluginPermissionPolicy | - | - |
| session | com.mewcode.memory.v2.api.WorkingMemoryReader, com.mewcode.runtime.spi.SessionFactory | - | - |
| skill-catalog | com.mewcode.skill.provider.SkillProvider | - | - |
| skill-execution | com.mewcode.runtime.spi.SkillExecutionService | - | singleton:com.mewcode.runtime.spi.SessionFactory, singleton:com.mewcode.skill.provider.SkillProvider |
| skill-installation | com.mewcode.evolution.install.SkillInstallationPlugin, com.mewcode.runtime.spi.SkillInstallationService | com.mewcode.evolution.install.SkillInstallationPlugin | - |
| subagent | com.mewcode.runtime.spi.ToolContributor/subagent-tools, com.mewcode.subagent.SubAgentTaskManager | - | singleton:com.mewcode.llm.LlmClient, singleton:com.mewcode.permission.PermissionChecker, singleton:com.mewcode.teams.TeamManager, singleton:com.mewcode.worktree.WorktreeManager |
| task | com.mewcode.runtime.spi.ToolContributor/task-tools, com.mewcode.task.TaskList | - | - |
| team | com.mewcode.runtime.spi.ToolContributor/team-tools, com.mewcode.teams.TeamManager | - | - |
| telemetry | com.mewcode.telemetry.TelemetryCollector | - | - |
| worktree | com.mewcode.runtime.spi.ToolContributor/worktree-tools, com.mewcode.worktree.WorktreeManager | - | - |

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
