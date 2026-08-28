# CodePilot

CodePilot 是一个 Java 21 AI Coding Agent。当前运行时采用“能力接口 + 一切皆插件”的 Harness 架构，并实现了可审核、默认关闭的 Skill Evolution 闭环。

## 已实现架构

- 插件运行时：依赖排序、作用域服务、失败回滚、逆序卸载、ServiceLoader 发现。
- 统一 Agent Harness：LLM、Prompt、Memory、Compaction、Tool、SubAgent 和 Skill 都通过 Capability/Provider 接口组合。
- 事件溯源：规范 `.events.jsonl` 是新会话事实源，可投影恢复模型历史、请求头、Plan、Skill 和压缩状态。
- Tool Pipeline：解析、pre policy、单调权限守卫、around、post、finalizer 和 durable observer 单一入口。
- Skill 主链：builtin/user/project 分层，inline/fork 均由 `SkillExecutor` 执行并服从 Profile 权限交集。
- Skill Evolution：已结束轨迹脱敏、Atom 切分、候选聚类、内容寻址版本、人工审核、原子安装、真实灰度反馈、自动推广/拒绝和回滚。

Evolution、自动生成和自动灰度默认均关闭；生成脚本不会自动执行，版本写操作必须显式确认。

## 环境要求

- Java 21+
- Gradle（项目自带 Gradle Wrapper，无需单独安装）

## 快速开始

### 1. 配置

编辑 `.codepilot/config.yaml`，填入你的 LLM 提供商信息：

```yaml
providers:
  - name: anthropic-official
    protocol: anthropic                          # 支持 anthropic / openai 两种协议
    base_url: https://your-api-provider.com/api/anthropic
    api_key: "your-api-key-here"
    model: claude-sonnet-4-6
    thinking: true                               # 是否开启 extended thinking

mcp_servers:
  - name: context7
    required: false
    command: npx
    args: ["-y", "@upstash/context7-mcp"]
```

**说明：**
- `protocol`：填 `anthropic` 或 `openai`，取决于你的提供商兼容哪种 API
- `base_url`：你的 API 地址
- `api_key`：你的 API Key
- `model`：模型名称
- `mcp_servers`：MCP Server 列表，每项需要 `name` 以及 `command`/`url`；`required: true` 的连接失败会阻止启动，默认可选 Server 失败时降级运行

### 2. 构建 & 运行

```bash
./gradlew shadowJar
java -jar build/libs/codepilot.jar
```

### 3. 运行测试

```bash
./gradlew test
```

Windows PowerShell 使用 `gradlew.bat`。完整验证还包括：

```powershell
.\gradlew.bat test shadowJar
.\gradlew.bat javaPerformanceBenchmark
.\gradlew.bat teamCoordinationBenchmark
```

### Windows 终端说明

正式入口会在 TUI 初始化前将控制台切换为 UTF-8、关闭终端背景探测，并把运行时日志写入 `.codepilot/logs/`，避免中文、边框字符和日志破坏界面。建议使用 Windows Terminal 直接运行：

```powershell
java -jar build/libs/codepilot.jar
```

界面使用独立全屏缓冲区；退出后会恢复原终端内容。长中文回复、代码块和连续无空格文本会按终端显示宽度换行，`PgUp`/`PgDn` 可查看历史内容。若请求结束但模型没有返回文本，界面会明确提示检查模型名称、接口地址和网络连接。

## 运行时命令

- `/plugins`、`/profile`、`/skills`：查看插件、Profile 和已安装 Skill。
- `/skill-review`、`/skill-diff`、`/skill-history`：只读审核。
- `/skill-promote`、`/skill-reject`、`/skill-pin`、`/skill-disable`：要求精确版本及 `--confirm`。
- `/evolution-status`：查看配置来源/指纹、Worker 健康、任务、Atom、候选和自动化开关。
- `/evolution-pause --confirm`、`/evolution-resume`：暂停或恢复新任务领取，不丢失持久化任务。
- `/evolution-dead-letter`、`/evolution-retry <job-id> --confirm`：查看并精确重试死信任务。

详细设计和扩展方式见 [`docs/architecture/plugin-harness-runtime.md`](docs/architecture/plugin-harness-runtime.md)、[`docs/plugin-development.md`](docs/plugin-development.md)、[`docs/profile-and-config.md`](docs/profile-and-config.md)、[`docs/skill-evolution.md`](docs/skill-evolution.md)。已实现能力与后续路线图见 [`docs/implementation-status.md`](docs/implementation-status.md)。
