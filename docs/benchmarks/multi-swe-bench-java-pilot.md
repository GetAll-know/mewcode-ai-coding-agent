# Multi-SWE-bench Java 公开基准试评

## 结论

CodePilot Java Agent 使用 `deepseek-v4-flash` 在 3 个真实开源 Java Issue 上生成候选补丁。候选补丁全部能够干净应用，且修改的生产文件与官方修复范围一致；其中 2 题通过官方 `test_patch` 和项目全量测试，1 题通过官方目标测试但受 Windows 与官方 Linux 容器环境差异影响，暂未计入完整解决。

当前可确认的公开基准 Pass@1 为 **2/3（66.67%）**，目标行为通过率为 **3/3（100%）**。样本仅 3 题，属于公开基准试评，不能作为正式排行榜成绩。

## 基准与方法

- 数据集：`ByteDance-Seed/Multi-SWE-bench-flash`。
- 任务来源：真实 GitHub Issue、基线提交、官方修复测试与项目回归测试。
- 任务：`googlecontainertools/jib#4035`、`google/gson#1703`、`google/gson#1093`。
- 防泄漏：Agent 输入只包含仓库、标题、Issue/PR 描述；不包含 `fix_patch`、`test_patch` 或 `hints`。
- 历史隔离：检出基线提交后删除原始 `.git`，重新初始化仅含一个基线快照的仓库。
- 验收：Agent 结束后才应用官方 `test_patch`，再应用候选补丁并执行官方仓库全量测试命令。
- 审计：未发现网络访问、官方答案文件读取或数据集文件读取行为；一次 `git log` 发生在仅含单个基线提交的隔离仓库中，不具备答案泄漏条件。

## 核心指标

| 指标 | 结果 |
|---|---:|
| 公开任务完整解决率 / Pass@1 | 2/3（66.67%） |
| 目标行为通过率 | 3/3（100%） |
| 候选补丁可应用率 | 3/3（100%） |
| 修改生产文件与官方范围一致率 | 3/3（100%） |
| Agent 正常结束率 | 0/3（0%） |
| Agent 耗时 P50 / P95 | 83.70s / 89.05s |
| 输入 / 输出 Token | 153,899 / 29,767 |
| 平均 Token / 题 | 61,222 |
| 工具调用 / 工具错误 | 77 / 19 |
| 工具错误率 | 24.68% |
| 网络或 Gold Patch 泄漏事件 | 0 |

## 分题结果

| 实例 | 验收结果 | 测试证据 | 状态 |
|---|---|---:|---|
| `google__gson-1703` | 全量通过 | 1,188 tests，0 failures，0 errors | Fully resolved |
| `google__gson-1093` | 全量通过 | 1,029 tests，0 failures，0 errors | Fully resolved |
| `googlecontainertools__jib-4035` | 官方目标测试通过 | 20 tests，0 failures，0 errors | 容器全量复验待完成 |

Jib 全量测试在 Windows 下出现 GBK 源码编码、Maven 可执行路径和平台相关测试失败；这些失败不属于候选补丁修改范围，因此只确认目标行为通过，不将该题计为完整解决。

## 真实性能判断

本轮结果比自建 5 题更能反映项目能力：任务来自真实仓库，Agent 需要阅读大型代码库并生成可应用补丁，最终由官方新增测试和原项目回归测试验收。

同时也暴露出 CodePilot 当前的核心问题：三题均在产生有效补丁后达到最大迭代次数，正常结束率为 0%；工具错误率达到 24.68%，并造成平均每题 61,222 Token。下一阶段应优先优化“测试命令失败后的停止策略、重复编辑检测、Windows Bash 路径处理和有效补丁提前收敛”，而不是只扩大题量。

## 证据位置

- 汇总数据：`eval/public-results/multi-swe-java-pilot-summary.json`
- Gson #1703 成功日志：`eval/v/20260810-165822/google__gson-1703-test.log`
- Gson #1093 成功日志：`eval/v/20260810-170602/google__gson-1093-test.log`
- Jib #4035 目标测试：`eval/v/20260810-164051/w4035/jib-core/build/test-results/test/TEST-com.google.cloud.tools.jib.registry.RegistryAuthenticatorTest.xml`
- Agent 轨迹：`eval/public-runs/20260810-163412`、`eval/p/20260810-165224`

## 后续正式评测

当时系统盘可用空间不足，无法安全扩展 Docker 样本。复验前应在 Docker Desktop 的 `Settings -> Resources -> Advanced -> Disk image location` 中将数据盘迁移到容量充足的磁盘，然后使用官方镜像复验 Jib 并将样本扩展到 20 至 30 个 Java 任务。
