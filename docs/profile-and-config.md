# Profile and configuration

## Agent Profiles

Profile 由 global -> profile -> agent 三层合并。普通字段允许窄层覆盖；`allowedTools`、`deniedTools`、危险操作和子 Agent 限制采用单调收窄，子层不能扩大父层权限。

内置 Profile：

- `coding`：常规编码能力。
- `plan`：只读分析，禁止写工具。
- `review`：审查用途，禁止仓库修改。
- `safe`：高风险操作必须确认。
- `evaluation`：固定 Provider 参数和工具表面，便于复现。

`/profile` 显示当前 Profile、Permission Mode、允许和拒绝工具。Skill 的 `allowed_tools` 会与 Profile 权限取交集。

## 应用配置

`.codepilot/config.yaml` 配置 Provider、MCP 和 Hook；加载顺序及字段示例见根 README。API Key 只用于创建 Provider client，不写入 SessionEvent 或 Telemetry。

TUI 从 `.codepilot/runtime.yaml` 加载不可变 `ConfigSnapshot`，也可通过 `codepilot.runtime.config` 指定文件。未知字段、错误类型、越界值和 `autoCanary=true` 但未同时开启 `enabled/autoGenerate` 都会在启动前失败。状态命令显示配置来源、有效值和 SHA-256 指纹，不显示密钥。

Skill Evolution 配置包括 Worker 数、最大重试、指数退避基数、质量门槛、生成门槛、灰度概率、每路最小样本、灰度观察窗口、四类数据保留天数和单条轨迹最大事件数；完整示例见 [`runtime-config.example.yaml`](runtime-config.example.yaml)。安全默认值仍为 `enabled=false`、`autoGenerate=false`、`autoCanary=false`。默认 `maxTrajectoryEvents=10000`，超限 Session 会以稳定原因跳过，不调用生成模型。`retentionDays` 是旧配置兼容值，未显式设置 `rawTrajectoryRetentionDays` 时作为原始轨迹期限；脱敏轨迹、候选和审计默认分别为 14、90 和 365 天。

`userOptOut=true` 让当前用户环境退出自动学习，`projectOptOut=true` 让当前项目退出；Session 可通过 `source=evolution-opt-out` 的上下文事件单独退出。任一级退出时不订阅结束事件、不启动 Worker、不创建任务或生成版本。

默认 Profile 保持历史目录 `.codepilot/skill-evolution` 与 `.codepilot/skills`。非默认 Profile 使用 `.codepilot/skill-evolution/profiles/<profileId>` 和 `.codepilot/skills/profiles/<profileId>`，恢复扫描只接收 SessionHeader 中同 Profile 的会话。旧会话没有 Profile 字段时归入 `default`。

Hook 是高信任配置，不属于普通 Profile 数据，详见 [`security-boundaries.md`](security-boundaries.md)。
