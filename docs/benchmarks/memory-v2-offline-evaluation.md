# Memory V2 统一离线评测报告

- Fixture：`memory-eval-fixture-v2`
- 每个场景预热 20 次，实测 200 次；延迟取第 95 百分位。
- 令牌量由当前保守估算器对真实注入文本计量；三组均无模型调用，因此模型费用为 0。
- 成功率是确定性上下文选择代理指标，不等同于真实模型端到端任务成功率。

## 组别定义

- 无记忆：不注入工作记忆或长期记忆。
- 旧实现：复现启动阶段不分作用域和状态的全量长期记忆注入；本报告不测旁路模型召回。
- V2：直接执行当前 `MemoryContextService`、本地词法召回、作用域/状态过滤和工作记忆投影。

## 汇总

| 组别 | 通过场景 | 负迁移数 | 平均注入令牌 | 最差场景第 95 百分位延迟 |
| --- | ---: | ---: | ---: | ---: |
| 无记忆 | 2/6 | 0 | 0.0 | 0.000 ms |
| 旧实现 | 1/6 | 1 | 14.3 | 0.059 ms |
| V2 | 6/6 | 0 | 133.8 | 2.436 ms |

## 场景明细

| 场景 | 无记忆 | 旧实现 | V2 |
| --- | --- | --- | --- |
| `original-priority` | 通过 | 失败（forbidden-content-injected） | 通过 |
| `compaction-recovery` | 失败（missing-required-content） | 失败（missing-required-content） | 通过 |
| `correction-obedience` | 失败（missing-required-content） | 失败（forbidden-content-injected） | 通过 |
| `cross-session-preference` | 失败（missing-required-content） | 通过 | 通过 |
| `project-isolation` | 失败（missing-required-content） | 失败（forbidden-content-injected） | 通过 |
| `negative-transfer-simple-task` | 通过 | 失败（forbidden-content-injected） | 通过 |

## 结论边界

该结果证明同一场景集上的作用域过滤、原文去重、替代过滤和工作记忆恢复行为，并提供本机实测开销；它不证明接入任意模型后仍有统计显著的任务成功率提升。默认切换仍需模型端到端重复实验。
