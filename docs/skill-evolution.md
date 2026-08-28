# Skill Evolution usage, security and rollback

## 默认行为

`SkillEvolutionConfig.defaults()` 设置 `enabled=false`、`autoGenerate=false`、`autoCanary=false`，新 Skill 门槛 7、候选累计审核门槛 10、灰度概率 0.2。关闭时不启动 Worker，也不扫描或写演进状态。

## 数据流

1. 仅选择已结束、未 opt-out 的规范 SessionEvent；lossy 会话默认排除。
2. Token、密码、私钥和环境变量秘密递归脱敏，只记录规则版本和命中数。
3. Atomizer 生成 seq 左闭右开、连续无重叠的 Atom；Tool 切换、重试和同意图追问不切分。
4. Clusterer 优先复用 active Skill，再合并 baby，最后按分数创建候选；路由决定追加审计且 Atom 贡献幂等。
5. Synthesizer 只获得候选引用事件与当前版本。事实步骤必须引用 sourceEventSeqs，`allowed_tools` 只能来自实际使用且当前允许的工具。
6. 产物携带来源哈希、合成器、Prompt/规则版本、配置指纹、验证摘要和证据时间，再进入内容寻址不可变版本；人工审核后才能成为 main/staging。生成 scripts 只存储、不执行。

## 审核命令

```text
/skill-review
/skill-diff <skill> <left-version> <right-version>
/skill-promote <skill> <version> <main|staging> --confirm
/skill-reject <skill> <version> --confirm
/skill-regenerate <candidate-id> <reason> --confirm
/skill-pin <skill> <version> --confirm
/skill-disable <skill> [--enable] --confirm
/skill-history <skill>
/evolution-status
/evolution-pause --confirm
/evolution-resume
/evolution-dead-letter
/evolution-retry <job-id> --confirm
/evolution-delete-session <session-id> --confirm
/evolution-cleanup [--apply --confirm]
```

所有写命令都是 LOCAL，不会作为聊天 Prompt 隐式执行。重新生成要求精确候选、非空审核理由和显式确认；理由先脱敏，再传给合成策略并写入决定审计，生成物仍经过完整安全验证和不可变保存。main 激活后由 `SkillInstallationPlugin` 使用临时目录和替换式移动物化到 `.codepilot/skills/<name>`；失败时恢复旧目录，运行时 candidates/evaluations 不会复制进去。

## Canary 与回滚

自动灰度默认关闭。开启后以 `sessionId + skillName + stagingVersion` 稳定哈希分流；disabled、manual override 和 pinned 优先。main/staging 分别达到最小样本后，客观信号和总分均不低于 main 且无安全阻断才晋升。LLM Judge 可关闭、输入脱敏且只提供有限修正，不能凭自身触发晋升。样本不足时等待，超期记 timeout 并保留 main。

真实调用在 `skill/invoked` 中记录精确版本和路由来源；每个 Session、Skill、版本只保存一条保守评价。同一 Session 内同版本多次调用不会扩大样本量。`canaryMinSamplesPerLane` 和 `canaryObservationWindow` 来自外部配置。

回滚通过 `SkillReviewService.rollback(skill, exactVersion, confirmed, actor)` 或 pin 到已知不可变版本完成；每次决定写入 `decisions.jsonl`，包含版本、样本摘要、权重、操作者和理由。

安全边界另见 [`security-boundaries.md`](security-boundaries.md)。
运维流程见 [`evolution-operations.md`](evolution-operations.md)。

## 性能与治理基准

使用以下命令运行 Skill Evolution 本地基准：

```powershell
.\gradlew.bat skillEvolutionBenchmark --no-daemon --console=plain
```

基准连续执行 3 轮并取中位数，覆盖轨迹处理吞吐量与延迟、脱敏命中率、版本回滚耗时和灰度任务回放成功率。报告写入 `docs/benchmarks/skill-evolution-report.md`，机器可读结果写入 `build/reports/benchmarks/skill-evolution.json`。灰度成功率使用固定任务回放，仅用于验证版本评估链路，不代表真实模型成功率。
