# 新实验室数据与性能门禁手册

## 统一事件

事件 JSONL 使用单调时钟 `mono_ns` 和可读的 `wall_time`，每条至少包含 `experiment_id`、`task_id`、`lane`、`round`、`event` 和 `schema_version`。允许的核心事件为：

```text
task_created, claimed, blocked, unblocked, agent_started, tool_call,
checkpoint, patch_ready, merge_blocked, merge_done, tests_started,
tests_finished, task_finished
```

`tool_call` 记录工具名、开始/结束时间、退出状态和错误分类；Token 记录 input、output、cached、retry，并与 Provider usage 对账。禁止写入 API key、完整 Authorization header、官方修复内容和隐藏测试正文。

## 题级结果契约

每题必须能表达以下字段：

```json
{
  "experiment_id": "pilot-001",
  "task_id": "mockito__mockito-3133",
  "lane": "team",
  "round": 1,
  "config_fingerprint": "sha256:...",
  "completed": true,
  "quality_pass": true,
  "hidden_tests_pass": true,
  "elapsed_ms": 0,
  "agent_elapsed_ms": 0,
  "input_tokens": 0,
  "output_tokens": 0,
  "tool_calls": 0,
  "rework_count": 0,
  "conflict_count": 0,
  "human_interventions": 0,
  "failure_class": null,
  "artifact_paths": []
}
```

真实数值必须来自日志或 Provider 对账；示例中的零值不能作为默认值写入真实结果。

## 指标定义

```text
Pass@1 = 成功任务数 / 总任务数
有效加速比 = S 成功任务端到端耗时中位数 / T 成功任务端到端耗时中位数
Token/成功任务 = lane 总 Token / lane 成功任务数
负迁移率 = S 成功且 T 失败的配对任务数 / 可比较任务数
```

同时报告端到端和 Agent 内部耗时的 P50/P95、模型调用数、工具错误率、重复劳动率、冲突率、返工率、人工介入、CPU/内存峰值和恢复次数。按任务家族、仓库、构建系统和依赖类型分层。

## 严格成功门禁

单题只有同时满足下列条件才计入成功分子：

- Team/Agent 正常结束，非超时、取消或 Provider 失败；
- 补丁可应用且共享写集无未解决冲突；
- 生产代码编译通过；
- 目标测试和规定回归测试通过；
- Agent 结束后注入的隐藏测试通过；
- 事件、Token、配置指纹和测试证据完整。

速度、Token 或调用数只有在 S/T 的 Pass@1 不下降时才能表述为收益。若 Team 更快但未完成，报告为“未完成/不可比较”，不能称为加速。

## 配对统计与报告

以同一任务的 S/T 为配对单位，报告成功数分子/分母、耗时中位数、P95、配对差值和 95% 置信区间。小样本 Pilot 只报告描述性统计和失败案例；正式结论应至少覆盖 30 题，并说明排除的环境失败及预注册规则。

建议使用配对 bootstrap 或 Wilcoxon signed-rank 检查耗时差异，同时单独报告成功率差异；不要只比较完成任务的耗时而忽略失败任务。

## 复现与审计

汇总结果必须可由题级 JSON 重算，题级 JSON 必须可追溯到事件 JSONL 和测试日志。保存 Java、Gradle/Maven、操作系统、CPU/内存、并发、模型名、配置哈希、任务快照和工具版本。最终压缩包执行敏感信息扫描；`api.env` 永不进入产物。

## 结论模板

```text
在 [N] 个可比较任务中，S 成功 [s/N]，T 成功 [t/N]。
仅当 t/N >= s/N 且质量门禁完整时，才报告 T 的耗时或 Token 收益。
若存在 S 成功而 T 失败的任务，报告负迁移率 [x/y]，并列出失败分类。
Pilot 结果仅用于验证实验链路，不外推为系统总体性能结论。
```
