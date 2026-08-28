# 新实验室执行开发手册

## 运行前准备

在 PowerShell 中从仓库目录执行。模型配置由运行器读取，不把 `api.env` 复制到实验目录：

```powershell
$env:API_ENV_PATH='C:\path\outside-repo\api.env'
.\gradlew.bat test --no-daemon --console=plain
.\gradlew.bat shadowJar --no-daemon --console=plain
```

运行器应校验 `model`、`base_url`、Provider 和推理档位；结果只保留模型名、base URL 主机名和配置哈希。密钥只能存在进程环境或本地配置，不能出现在 prompt、日志、JSON、补丁或 Git。

## 阶段流程

### E0：预检和 dry-run

检查工作区、Java/Gradle 版本、任务快照、隐藏测试哈希、可用磁盘和输出目录。打印任务数、lane、最大并发、Token 上限、超时和估算费用，但不调用模型。

### E1：单题烟雾测试

每个任务先只跑一个 S 和一个 T。确认独立 Worktree 成功创建，事件从 `task_created` 到 `task_finished` 完整，隐藏测试在 Agent 结束后执行，失败分类可重算。

### E2：Pilot

选择至少两个任务家族，每组至少三题，按交错顺序运行 S/M/T。Pilot 只用于发现协议、提示、超时、冲突和恢复问题，不得作为公开性能结论。

### E3：正式运行

冻结任务集、模型和 `api.env` 指纹、种子、并发上限、超时、重试规则和排除规则。预算允许时至少三轮交错运行，题目顺序由固定种子生成并记录。

### E4：恢复和复核

中断后用 `--resume` 恢复；恢复前校验实验 ID、任务 ID、lane、seed、配置哈希、快照 SHA、工具版本和 checkpoint 校验和。已完成单元不得重复计数。

## 推荐入口契约

正式入口应支持：

```text
--experiment-id <id>
--manifest <path>
--lane sequential|parallel|team
--seed <int>
--round <int>
--task-filter <expr>
--resume <checkpoint>
--dry-run
```

当前仓库的真实任务 Pilot 可使用 `eval/run-hard-public-agent-pilot.ps1`。Team 运行示例：

```powershell
& .\eval\run-hard-public-agent-pilot.ps1 `
  -InstanceIds @('mockito__mockito-3133') `
  -Lane team `
  -ApiEnvPath 'C:\path\outside-repo\api.env' `
  -OutputRoot 'C:\codepilot-runs\mockito-3133-team' `
  -TimeoutSeconds 1200 `
  -MaxIterations 32 `
  -ChildMaxIterations 8
```

Windows 下 Bash 内的 Gradle 调用使用 `cmd.exe /c "gradlew.bat ..."`，并设置独立 `GRADLE_USER_HOME`；禁止 `./gradlew`、直接调用 `gradlew.bat` 和 `--offline`，除非任务清单明确允许。

## 质量门禁顺序

1. 检查候选补丁可应用、Git 状态和写集冲突。
2. 执行生产代码编译。
3. 执行目标模块测试。
4. 执行规定回归测试。
5. Agent 全部结束后注入隐藏测试并执行。
6. 只有全部通过才将 `success` 写为 `true`。

环境故障、Provider 失败、超时、取消和未完成 Team 必须分别记录；不能降级成“快速失败成功”。

## 运行后交付

每题输出 prompt、配置指纹、事件 JSONL、agent 结果、候选补丁、编译/测试日志和题级 JSON。汇总前运行密钥扫描、答案泄漏扫描和 schema 校验；报告中区分“运行完成”“补丁质量通过”和“性能可比较”。
