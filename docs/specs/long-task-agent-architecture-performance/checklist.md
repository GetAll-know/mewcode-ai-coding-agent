# 长任务多 Agent 实验执行与验收手册

## A. 运行前安全检查

- [ ] 当前工作区无未预期修改；实验目录不包含 `api.env` 副本。
- [ ] 已将 `API_ENV_PATH` 设置为仓库外的配置文件路径，且运行器以 `-LiteralPath` 读取文件。
- [ ] `api.env` 中的模型、Provider、推理档位和 base URL 可用；密钥仅存在进程环境或本地配置。
- [ ] dry-run 通过，预计 Token、最大耗时、并发和费用已记录。
- [ ] 任务清单、基线提交、隐藏测试和官方修复哈希已冻结。

## B. 单题执行检查

- [ ] 创建独立 Worktree/Profile/Session，实验开始时记录配置指纹。
- [ ] Issue 描述不含官方修复、隐藏测试或答案路径。
- [ ] 每个子任务出现唯一 `claimed` 事件；依赖未满足时不得执行。
- [ ] 所有 Agent 结束后才执行隐藏测试；补丁、编译、目标测试、回归测试日志齐全。
- [ ] 发生冲突、超时、取消或环境故障时保留原始状态，不静默改写为失败或成功。

## C. 结果核对

- [ ] `Pass@1` 的分子和分母可由题级结果重算。
- [ ] Token 与 Provider usage 对账；重试和缓存单独列出。
- [ ] 耗时使用单调时钟，分别计算 Agent、端到端、成功子集的 P50/P95。
- [ ] 计算并报告有效加速比、Token/成功任务、重复劳动率、冲突率和负迁移率。
- [ ] 按任务家族、仓库、构建系统和依赖类型分层，避免只报总平均值。

## D. 恢复与可复现

- [ ] 每个实验单元完成后原子写入检查点，损坏检查点会被拒绝。
- [ ] `--resume` 校验实验 ID、任务 ID、lane、seed、模型配置哈希、仓库快照和 Skill/工具版本。
- [ ] 恢复运行不会重复计数、覆盖题级结果或跳过隐藏测试。
- [ ] 保存 Java、Gradle/Maven、操作系统、CPU/内存和并发环境信息。

## E. 报告门禁

- [ ] Pilot 明确标注为可行性验证，不作为正式性能结论。
- [ ] 只有 Pass@1 不下降时，才宣称时间或 Token 收益。
- [ ] 受控模拟调度数据与真实长任务数据分开呈现。
- [ ] 每个结论可追溯到题级 JSON、事件 JSONL 和测试日志。
- [ ] 报告、压缩包和提交扫描通过，无 API key、完整 base URL 凭据或答案泄漏。

## 推荐复现命令

```powershell
$env:API_ENV_PATH='C:\path\outside-repo\api.env'
.\gradlew.bat cleanTest test --no-daemon --console=plain
.\gradlew.bat longTaskAgentBenchmark --experiment-id pilot-001 --manifest path\to\manifest.yaml --lane team --dry-run --no-daemon --console=plain
.\gradlew.bat longTaskAgentBenchmark --experiment-id pilot-001 --manifest path\to\manifest.yaml --lane team --round 1 --seed 20260821 --no-daemon --console=plain
```

实际 Gradle task 名称以实现阶段注册结果为准；在入口未落地前不得执行最后一条付费命令。
