# 长任务多 Agent 架构真实性能 Pilot

> 运行时间：2026-08-21  
> 模型：`gpt-5.6-sol`  
> Provider 配置：运行时读取 `API_ENV_PATH` 指定的仓库外文件，密钥未写入产物  
> 运行结果：`eval/long-task-runs/pilot-3tasks-r1`

## 结论

本轮 Pilot 在 3 个真实 Java 修复任务上配对比较单 Agent 顺序组与完整 Team 组。六次运行的隐藏测试均通过，但严格的任务成功门禁还要求 Agent 正常结束：顺序组为 **3/3**，Team 组为 **1/3**。Team 组没有表现出端到端加速，反而暴露出较高的协作 Token、工具调用和 Lead 收敛开销。

因此，本轮不能支持“多 Agent 提升真实任务执行效率”的结论；当前更准确的结论是：任务池、Team/Fork 和队友通信链路已能在真实模型上运行，但需要优化收敛策略、并发范围和协调提示后，才能进入正式性能评测。

## 配置与控制变量

- 任务：`01-slugifier`、`03-retry-policy`、`04-csv-parser`。
- 每题独立 Worktree、Profile、Session、事件轨迹和隐藏测试目录。
- Agent 阶段不可见隐藏测试；Agent 结束后才编译并注入隐藏测试。
- 顺序组禁用 `Agent`、`TeamCreate`、`TeamDelete`、`SendMessage`、`TaskClaim`。
- Team 组允许 Lead 创建 Team、启动队友并使用任务/消息工具。
- 每题最多 20 轮、300 秒；同一模型、任务描述、可见测试和验收命令。

## 题级结果

| 组别 | 任务 | Agent 正常结束 | 隐藏测试 | 端到端 ms | 总 Token | 总工具调用 | 队友 |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 顺序 | slugifier | 是 | PASS | 132,197 | 71,308 | 20 | 0 |
| Team | slugifier | 是 | PASS | 267,122 | 139,884 | 84 | 2 |
| 顺序 | retry-policy | 是 | PASS | 231,727 | 52,425 | 21 | 0 |
| Team | retry-policy | 否，达到 20 轮 | PASS | 254,645 | 204,223 | 123 | 3 |
| 顺序 | csv-parser | 是 | PASS | 144,777 | 54,192 | 22 | 0 |
| Team | csv-parser | 否，300 秒超时 | PASS | 302,725 | 99,104 | 127 | 3 |

## 汇总指标

| 指标 | 顺序组 | Team 组 | 解释 |
| --- | ---: | ---: | --- |
| 严格 Pass@1 | 3/3（100%） | 1/3（33.33%） | Agent 正常结束且隐藏测试通过 |
| 隐藏测试通过 | 3/3 | 3/3 | 不能替代 Agent 正常结束门禁 |
| 端到端 P50 | 141,928 ms | 267,122 ms | Team 当前约慢 88.2% |
| 有效加速比 | 1.00x | **0.53x** | 顺序 P50 / Team P50 |
| Token/任务 | 59,308 | 147,737 | Team 约为顺序组 2.49 倍 |
| Token/成功任务 | 59,308 | 443,211 | Team 仅 1 题满足严格成功门禁 |
| 负迁移率 | - | 2/3（66.67%） | 顺序成功但 Team 未严格成功 |
| Team 队友启动数 | 0 | 8 | 仅 Team 组产生队友 |

## 发现与修复

第一次 Team 烟雾发现队友启动因 `SendMessage` 重复注册失败，修复了 `AgentTool.runAsTeammate` 的重复注册逻辑。修复后 Team 能稳定启动队友，但 Pilot 仍出现 Lead 达到最大轮次或整体超时，说明主要瓶颈已从“无法启动”转为“协作收敛”。

## 限制

- 只有 3 个自建 Java 修复任务，任务规模和仓库复杂度不足以代表正式长任务集。
- 每个组只有一轮，不能给出置信区间或稳定性结论。
- Team 组使用相同模型承担 Lead 与队友，队友 Token 会显著增加总成本。
- 结果只反映当前提示、迭代上限、超时和 Team 实现，不能外推到其他模型或更大任务。

## 原始证据

- `eval/long-task-runs/pilot-3tasks-r1/summary.json`
- `eval/long-task-runs/pilot-3tasks-r1/summary.md`
- 每题目录中的 `agent.json`、`trace.jsonl`、`compile.log`、`hidden-test.log`
- 代码修复：`src/main/java/com/codepilot/subagent/AgentTool.java`

## 下一步

1. 为 Team 增加“队友完成即汇总、主动关闭空闲队友、Lead 最大空闲等待时间”门禁。
2. 将诊断型任务改为并行只读，避免多个队友重复修改或重复验证同一文件。
3. 在 10～20 个真实任务上重复至少 3 轮，再评估 Team 是否在质量不下降时降低端到端时间。
