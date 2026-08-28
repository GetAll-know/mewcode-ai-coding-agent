# 全插件运行时迁移说明

生产组合根统一为 `RuntimeBootstrap.startProfile()`。TUI 不再创建 LLM、Agent、工具注册中心、权限检查器、MCP、记忆、Skill Provider 或 Evolution 组件。生产源码中的 `LegacyComponentsPlugin` 已删除，仅在测试源码保留迁移夹具。

旧 `.codepilot/config.yaml` 继续负责 Provider、MCP 和 Hook。Skill Evolution 开关迁入 `.codepilot/runtime.yaml`；缺少该文件时使用安全关闭默认值，文件存在但字段错误时启动失败，不静默回退。参考 [`runtime-config.example.yaml`](runtime-config.example.yaml)。

默认 Profile 保留旧目录结构，因此已有 `.codepilot/skill-evolution` 和 `.codepilot/skills` 无需搬迁。新增非默认 Profile 使用 `profiles/<profileId>` 子目录。旧 SessionHeader 没有 `profileId` 时按 `default` 处理；旧 lossy 会话仍可只读恢复，但默认不能参与自动蒸馏。

Evolution 与治理命令现在由 `EvolutionCommandPlugin` 通过 `CommandContributor` 提供。宿主 UI 应遍历 `ProfileApplicationRuntime.commandContributions()` 注册命令，不应导入具体命令类或维护硬编码清单。
