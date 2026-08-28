# Plugin Harness and Skill Evolution validation report

执行日期：2026-08-17（Asia/Shanghai）。

## 环境

| 项目 | 值 |
| --- | --- |
| OS | Microsoft Windows NT 10.0.26200.0 x64 |
| JDK | Java HotSpot 21.0.7+8 LTS |
| Gradle Wrapper | 8.13 |
| CPU | 12 logical processors |
| Provider | 自动化测试使用 fake/protocol fixture；未使用真实 API Key |
| 外部服务 | 全量测试不要求 LLM、MCP 或网络服务 |
| Git | 当前 `.git` 是空目录，无法生成可靠 `git status/diff` |

## 构建与专项验证

| 命令 | 退出码 | 结果/报告 |
| --- | ---: | --- |
| `gradlew.bat test shadowJar --offline --no-daemon` | 0 | BUILD SUCCESSFUL in 1m 16s；98 个测试类、285 个测试，0 failure/error/skipped；从原始中文项目路径执行；`build/reports/tests/test/index.html`；`build/libs/codepilot.jar` |
| 插件/Session/Tool/Evolution `--tests` 专项组合 | 0 | BUILD SUCCESSFUL |
| 健康 SPI、Agent 工具隔离、配置摘要、MCP 必需/可选专项 | 0 | 定向测试通过，并已纳入上述完整全量构建 |
| Windows 中文空格路径、文件占用回滚、Agent/Tool/SubAgent 取消专项 | 0 | BUILD SUCCESSFUL |
| `gradlew.bat javaPerformanceBenchmark --no-daemon` | 0 | `docs/benchmarks/java-performance-report.md` |
| `gradlew.bat teamCoordinationBenchmark --no-daemon` | 0 | `docs/benchmarks/team-coordination-report.md` |
| `gradlew.bat harnessPerformanceBenchmark --no-daemon` | 0 | `docs/benchmarks/harness-runtime-report.md` |

最终 Fat JAR：100,528,202 bytes，SHA-256 `12C640C1AA10479504DA604E37B395936F123C2F8F702749AFBBE92466D220E4`。

该完整构建包含结果保留期、插件权限交集与规则顺序、`SkillExecutionPlugin`、替换 Provider 契约、AgentFactory Hook 显式依赖和失败资源回收、TUI 启动门面注入、附理由的审核重新生成、TUI 包依赖/生产组合根唯一入口架构测试，以及 Windows UTF-8 自举、终端探测抑制、宽字符换行和 OpenAI-compatible 内容片段解析。此前旧产物和哈希不再作为当前源码证据。

本轮界面动态验证：预览运行在 Windows 伪终端中未再出现 `^[[1;1R`，中文、边框、状态栏和错误消息均可读；使用当前 `.codepilot/config.yaml` 的固定无工具请求成功收到 `界面流式输出验证成功`，证明模型正文已进入流式客户端。

## 性能对比

这些数字只适用于本机、当前固定样本和本次运行，不能外推为生产容量。

| 指标 | M0 基线 | 当前 | 变化 |
| --- | ---: | ---: | ---: |
| Schema payload reduction | 98.76% | 98.76% | 持平 |
| 20 READ tools parallel p50 | 185.76 ms | 187.55 ms | +0.96% |
| READ observed peak concurrency | 8 | 8 | 持平 |
| Tool result completeness | 100% | 100% | 持平 |
| 8-task coordination p50 | 91.18 ms | 91.66 ms | +0.53% |
| Atomic task exact-once | 100% | 100% | 持平 |

当前补充结果：ToolResultBudget 模型可见字符减少 99.70%，parallel READ 相对串行加速 6.65x，权限样本 60/60 危险项阻断且 50 个安全样本误拒绝为 0。Worktree 基准在临时 Git 仓库中检测到 8 方对 `shared.txt` 的冲突并保持 parent 未变。

最终 Harness 微基准在同一 Windows 11/JDK 21.0.7 进程中执行固定普通会话：迁移前直接持久化 p50 4.680 ms，当前 SessionPlugin 路径 4.801 ms（+2.58%）；每会话分配 40,305 -> 46,891 bytes（+16.34%）。默认关闭蒸馏协调器后 p50 4.307 ms（未增加）、每会话分配 48,409 bytes（相对 SessionPlugin +3.24%），且零任务文件、零 Worker 线程。约定预算为普通会话延迟 +10%、迁移分配 +20%、关闭能力附加延迟/分配 +5%，本轮全部通过并接受。完整可重复命令、环境和其他微基准见 `docs/benchmarks/harness-runtime-report.md`。

## 敏感信息审查

仓库正则扫描命中：

- Evolution 脱敏与扫描单元测试中的故意假 Token/密码；
- Anthropic client 测试的 `sk-test-not-a-real-key`；
- README 的 `your-api-key-here` 占位符；
- `eval/` 第三方 Gson fixture 的普通 `password` 字段。

没有发现真实 API Key、私钥或 Bearer Token。`SensitiveOutputBoundaryTest` 验证统一日志、指标、插件状态、模型流错误和工具错误边界会脱敏密钥、连接串、用户目录、邮箱和手机号；源码扫描禁止日志及顶层错误事件直接拼接异常消息。`CredentialScannerTest` 进一步验证扫描结果只返回文件、行号、规则版本和计数，不返回秘密原值。

## 已知限制

- 外部 Provider 的真实服务可用性未在无密钥验收中证明；协议适配由 fixture/contract test 验证。
- 当前工作副本没有有效 Git 元数据，因此主目录 Worktree 交互不可运行；基准使用临时 Git 仓库。
- Gradle 报告存在面向 Gradle 9 的 deprecated-feature 警告，但当前 Gradle 8.13 构建成功。
- 自动灰度采用固定规则与可配置最小样本，不代表已经在生产流量上完成统计显著性调优。
- 磁盘满和操作系统级无权限故障仍需在目标部署环境演练；自动测试覆盖原子移动失败、文件占用恢复、损坏记录隔离和租约过期恢复。
- 本轮新增真实 Global -> Profile -> Agent 作用域集成测试、SessionFactory/ConfigurationPlugin 契约测试、候选保存后崩溃恢复测试、后台线程有界关闭测试和强类型蒸馏遥测关联字段测试。
- `CodePilotModel` 已不再直接调用 `RuntimeBootstrap` 或加载运行时配置，生产入口通过 `ProfileRuntimeLauncher` 注入唯一组合根；但模型仍持有交互所需的部分 Agent/工具对象，尚未完全收敛为只依赖 `ApplicationRuntime` 与展示 DTO，该阻断项保持未勾选。
- `EvolutionCrashRecoveryE2ETest` 在同一持久化任务上依次模拟入队后进程丢失、脱敏后崩溃、合成器崩溃、版本保存后崩溃和安装移动失败；每次重新打开存储继续，最终只有一个不可变版本、main 指针正确且安装完整。该测试是可重复的进程丢失模拟，不替代目标机器真实断电演练。
- Agent 工具集合现在按 Agent Scope 创建；共享 MCP 连接只通过每 Agent 独立代理暴露。配置启动摘要与 MCP 失败仅输出低敏字段，相关契约已进入完整构建。
