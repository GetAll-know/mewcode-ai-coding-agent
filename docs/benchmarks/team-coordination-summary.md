# CodePilot 多 Agent 协作专项评测

## 本次仅升级第 3 条

- 在任务池中增加依赖就绪判断、环依赖校验和 `TaskClaim` 原子认领工具；通过进程内锁、文件锁与原子替换，避免多个 Agent 重复领取同一任务或覆盖任务状态。
- 在 Worktree 合并前提取各分支的已提交、未提交及未跟踪文件写集；同一路径被多个 Agent 修改时阻断合并，Git 检查失败时按不安全处理。
- 保留原有后台、Fork、Team、文件邮箱和 Worktree 隔离能力，不改动其他简历要点。

## 三轮中位结果

| 评测项 | 固定场景 | 三轮中位结果 |
| --- | --- | --- |
| 并行任务执行 | 8 个独立 50 ms 模拟任务，由 8 个 Agent 原子认领 | P50 从 500.54 ms 降至 96.34 ms，加速 5.18 倍，耗时降低 80.68%，完成率 100% |
| 原子任务认领 | 8 个 Agent 并发认领 64 个持久化任务，每轮 12 次 | Exactly-once 认领率 100%，重复分配 0，整批认领 P50 169.74 ms、P95 222.86 ms |
| 依赖调度 | 100 组阻断及依赖完成后解锁场景 | 100/100 符合预期，准确率 100%；环依赖会被拒绝 |
| Worktree 合并门禁 | 8 个真实 Git Worktree 修改同一文件 | 完整识别 8/8 个冲突参与分支，父工作区保持不变 |
| 全量回归 | Java 项目全部测试 | 19 个测试套件、92 项测试通过，失败 0、错误 0、跳过 0 |

## 推荐简历写法

针对复杂任务串行耗时及多 Agent 重复领取、修改冲突问题，引入依赖感知任务池、文件锁原子认领和 Worktree 写集冲突门禁；3 轮基准中，8 个 50 ms 任务 P50 由 500.54 ms 降至 96.34 ms，加速 5.18 倍，8 个 Agent 并发认领 64 个任务重复分配为 0，100 组依赖校验及 8/8 个 Worktree 冲突识别全部通过。

## 表述边界

- 50 ms 任务是本地受控模拟，不代表真实 LLM 推理或完整编码任务提速 5.18 倍。
- 原子认领验证的是同一文件系统上的多实例协作，不等同于跨机器分布式事务。
- 写集门禁检测同一文件路径冲突，不能发现不同文件之间的语义冲突，也没有宣称自动合并或自动解决冲突。

## 原始证据

- `results/team-coordination-run-1.json`
- `results/team-coordination-run-2.json`
- `results/team-coordination-run-3.json`
- `../../build/reports/tests/test/index.html`

## 复现命令

```powershell
.\gradlew.bat cleanTest test --no-daemon --console=plain
.\gradlew.bat teamCoordinationBenchmark --no-daemon --console=plain
```
