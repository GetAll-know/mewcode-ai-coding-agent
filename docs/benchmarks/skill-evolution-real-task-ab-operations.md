# Skill Evolution 真实任务 A/B/C 评测运行手册

## 当前交付边界

本次实现完成了实验契约、三组 Agent 语义、离线预演、真实任务单元运行器、原子检查点、恢复校验和配对统计。仓库内的确定性 Fixture 只验证链路，不产生真实 Skill 效果数字。

真实 Pilot 与正式评测必须另外准备冻结的真实任务快照、隐藏测试补丁和审核通过的 Skill，并在预检后显式批准付费运行。实现不会把旧的子系统吞吐量、Fixture 结果或现有 3 题 Multi-SWE-bench 试评数字改写成 Skill 效果。

## 入口

独立入口为 `com.codepilot.eval.ab.SkillAbEvaluation`，Gradle 任务为 `skillAbEvaluation`。支持：

- `--experiment-id`
- `--manifest`
- `--lane no-skill|pinned-skill|discoverable-skill|all`
- `--skill-version`
- `--seed`
- `--task-filter`
- `--round`
- `--resume`
- `--dry-run`
- `--approve-paid-run`
- `--output`

`all` 是本实现增加的便捷模式，用于同一冻结计划中交错执行 A/B/C；规格要求的三个单组值均保留。

## 无模型预演

在 Windows PowerShell 中执行：

```powershell
./gradlew.bat skillAbEvaluation `
  -PskillAbDryRun=true `
  -PskillAbOutput=build/reports/skill-ab-preflight
```

预演只做清单、分区、污染键、Skill 冻结、指纹、顺序、环境和费用校验，不调用模型。输出：

- `preflight.json` / `preflight.md`
- `run-plan.json`
- 实验清单哈希、配置指纹和每个实验单元指纹

## 离线 Fixture

```powershell
./gradlew.bat skillAbEvaluation `
  -PskillAbDryRun=false `
  -PskillAbOutput=build/reports/skill-ab-fixture
```

Fixture 清单位于 `eval/skill-ab/fixture-manifest.json`。其结果只能证明以下链路：

- 三组交错顺序可复现；
- 固定 Skill 未调用时被判为失败；
- 仅补丁、编译、目标测试、回归测试全部通过且无泄漏才记为 Pass@1；
- 快速失败不会产生“每解决一题 Token 更低”的假收益；
- 检查点冲突不会被静默合并；
- 负迁移、选择召回率/准确率和配对差值可从题级结果重算。

## 真实任务清单契约

顶层至少包含：

- `experiment_id`、`evaluation_kind: real`、`model`、`provider`；
- 系统提示、工具、权限的哈希，以及记忆和缓存策略；
- `max_iterations`、`timeout_seconds` 和 Token/费用估算；
- `java_exe`、`agent_jar`、`config_path`；
- `runner_command`，通常调用 `eval/run-skill-ab-unit.ps1`；
- 已审核的 `skills` 冻结清单；
- `tasks` 训练、测试和无关护栏分区。

每个真实任务至少包含仓库、Issue、许可证、基线提交、冻结快照路径与哈希、隐藏测试补丁路径与哈希、官方修复哈希、任务家族、构建系统、适用 Skill 标注，以及构建、目标测试和回归命令。

`runner_command` 示例：

```json
[
  "powershell.exe", "-NoProfile", "-File", "eval/run-skill-ab-unit.ps1",
  "-Manifest", "D:/secure/manifests/real-pilot.json",
  "-UnitId", "{unit_id}", "-TaskId", "{task_id}",
  "-Lane", "{lane}", "-Round", "{round}",
  "-SkillVersion", "{skill_version}", "-ResultFile", "{result_file}"
]
```

正式清单不得包含官方修复正文、隐藏断言或答案提示。`hidden_test_patch_path` 只由父评测进程在 Agent 结束后读取；单元运行器会校验其哈希，并审计轨迹中的网络、数据集、官方补丁和 Git 远端访问。

## 三组唯一差异

- `no-skill`：不复制实验 Skill，不向 Agent 暴露 Skill 目录或目录元数据。
- `pinned-skill`：复制冻结目录，校验内容哈希与精确版本，在 Agent 首轮前强制执行；版本不一致或无调用证据立即失败。
- `discoverable-skill`：只暴露冻结目录和 `UseSkill` 工具，由 Agent 自主决定是否选择；记录发现、选择、调用、名称和实际版本。

模型、Provider、系统提示、工具、权限、记忆、轮次、超时、缓存、任务快照和隐藏测试由同一清单固定，配置指纹不包含 lane，从而保证唯一实验变量是 Skill 状态。

## 恢复与冲突

每个“任务 × 分组 × 轮次”完成后写入一个原子结果文件。恢复命令必须带 `--resume`（Gradle 属性为 `-PskillAbResume=true`）。恢复时同时校验实验指纹和实验单元指纹；种子、轮次、任务快照或 Skill 版本变化都会拒绝旧检查点。

不带恢复参数重复运行不会覆盖题级结果。

## 报告口径

题级结果保存成功判定、失败类型、四类 Token、Agent/端到端耗时、轮次、工具调用、Skill 证据、补丁、轨迹和测试日志路径。

汇总保存：

- Pass@1 分子、分母和百分比；
- Token/任务和 Token/已解决任务；
- Agent 与端到端耗时中位数和第 95 百分位；
- 同题配对 Pass@1 差值、自助采样区间和 McNemar 精确检验；
- Token、端到端耗时、工具调用的配对中位数变化及自助采样区间；
- 负迁移率；
- 自主选择组的 Skill 选择召回率与准确率。

样本不足 2 对时不输出置信区间。任何 Token 或耗时收益都必须先满足 Pass@1 不下降。

## 付费门禁

真实任务非预演运行必须同时满足：

1. `evaluation_kind` 为 `real`；
2. 清单校验无错误；
3. 已人工审阅 `preflight.md` 中的运行数、Token、最大耗时和费用；
4. 显式传入 `--approve-paid-run`，Gradle 对应 `-PskillAbApprovePaidRun=true`。

建议先执行 1～2 题烟雾测试。Pilot 与正式实验必须使用不同实验编号，正式评测开始后不得修改任务、Skill、路由或排除规则。

## 本次验证证据

```powershell
./gradlew.bat test --tests com.codepilot.eval.ab.SkillAbEvaluationTest --no-daemon
./gradlew.bat skillAbEvaluation -PskillAbDryRun=true -PskillAbOutput=build/reports/skill-ab-smoke --no-daemon
./gradlew.bat skillAbEvaluation -PskillAbDryRun=false -PskillAbOutput=build/reports/skill-ab-fixture --no-daemon
```

本地生成的证据目录：

- `build/reports/skill-ab-smoke/fixture-ab-v1`
- `build/reports/skill-ab-fixture/fixture-ab-v1`

这些目录属于可再生成的构建产物，不应提交为真实评测结论。
