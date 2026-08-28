# CodePilot Web Interaction 设计规格

> 状态：待评审，尚未开始实现  
> 适用范围：`2_codepilot-java` Java 主运行时与新增 Web 前端  
> 目标：在保留终端交互的前提下，提供可恢复、可观察、权限一致的浏览器工作台。

## 1. 结论

Web 交互不建立第二套 Agent 系统，而是在现有 `ProfileApplicationRuntime` 之前增加一个并列适配器：

```text
终端适配器 ─┐
             ├─ Application Service ─ ProfileApplicationRuntime ─ 插件运行时
Web 适配器  ─┘                                           ├─ Agent / Tool
                                                        ├─ Session / Permission
                                                        ├─ Memory / Skill
                                                        └─ Team / Subagent
```

首期采用以下组合：

- 后端：Java 21 内嵌 Web 网关，使用 Javalin 承载静态资源、HTTP API 和服务端事件流。
- 前端：React、TypeScript、Vite；使用正式的无障碍组件基础、Lucide 图标和项目自有样式变量。
- 实时通道：服务端事件流负责服务器到浏览器的增量事件；普通 HTTP 命令负责提交、取消、权限答复和管理操作。
- 真相源：Session JSONL 事件日志仍是会话事实源；网页刷新和断线恢复均从事件投影重建。
- 部署：前端构建产物作为资源打入可执行归档；默认只监听 `127.0.0.1`，不要求额外服务进程。

首期不选双向长连接。当前交互主要是“服务器持续推送、用户离散提交命令”，服务端事件流具备事件编号、自动重连和代理友好性，与现有追加事件日志契合。若后续出现终端共享、协同编辑或高频双向数据，再通过版本化传输接口增加双向长连接实现。

## 2. 背景与问题

当前入口 `CodePilot.main` 创建 `CodePilotModel`，所有交互发生在终端。终端适合快速操作，但存在以下限制：

- 长对话、工具调用、思考状态和文件变更混排，扫描成本高；
- 权限确认、用户追问、多 Agent 状态只能在单一终端区域展示；
- 页面刷新式的历史浏览、筛选和跨会话导航不便；
- 当前 `ProfileApplicationRuntime` 仍暴露部分具体运行对象，展示层边界尚未完全收窄。

Web 化不能通过把 `CodePilotModel` 搬进浏览器解决。正确路径是先补齐稳定的应用服务契约，让终端和 Web 使用相同命令与事件投影。

## 3. 目标与非目标

### 3.1 目标

1. 浏览器中完成创建/恢复会话、发送消息、查看流式回复、取消任务和继续任务。
2. 结构化展示工具调用、计划、待办、多 Agent、记忆注入、文件变更、用量和错误。
3. 在网页中处理权限请求和 Agent 向用户发起的问题。
4. 断线后不丢任务；重连和刷新后从最后事件编号恢复展示。
5. 终端与 Web 共享同一运行时行为、安全策略和持久化数据。
6. Web 插件可独立开关、失败和卸载，不影响终端及后台 Worker。
7. 建立可测试、可版本化、不会泄露敏感内部状态的协议边界。

### 3.2 非目标

- 首期不实现云端账号、多租户、互联网公开部署和跨设备同步。
- 不在浏览器中直接访问模型厂商、MCP 或本地文件系统。
- 不让前端决定工具权限、记忆准入、Skill 安装或多 Agent 调度。
- 不复制 Session、Memory、Skill 或 Team 的持久化数据。
- 不把网页做成完整 IDE；代码编辑器、终端模拟器和 Git 图形客户端留到后续评估。
- 不移除或降级现有终端入口。

## 4. 设计原则

1. **单一组合根**：只有 `RuntimeBootstrap.startProfile()` 可以组装生产能力。
2. **单一事实源**：业务结果先写 Session 事件，再投影到终端或网页。
3. **薄适配器**：前端负责呈现与输入，Web 网关负责认证、校验、协议映射，不拥有领域规则。
4. **命令幂等**：每个写命令都带 `commandId`，重复提交返回首次结果。
5. **恢复优先**：网络断开只中断观察通道，不中断 Agent。
6. **单写租约**：同一会话同时只能有一个交互端取得写控制权，其他连接只读。
7. **最小暴露**：协议只返回展示所需数据传输对象，不序列化 Java 领域对象或原始异常。
8. **插件隔离**：Web 能力关闭时不注册端口、路由、线程或静态资源处理器。

## 5. 现状审计与前置重构

已有基础：

- `ApplicationRuntime` 已有启动、提交、取消、状态、配置和健康查询的窄门面。
- `ProfileApplicationRuntime` 可打开/恢复 Session，并使用同一 Profile 插件作用域。
- `AgentEvent` 已覆盖文本流、工具、重试、压缩、权限、追问、用量和完成状态。
- `EventTypes` 已有消息、工具、权限、计划、待办、子 Agent、压缩、记忆和用量事件。
- `JsonlSessionStore` 与事件投影已经支持持久化和恢复。

必须先解决：

- `ProfileApplicationRuntime` 仍向展示层暴露 `Agent`、模型客户端、权限检查器等具体对象。
- `ApplicationRuntime.SessionView` 信息不足，无法表达流式执行、待处理交互和详细投影。
- `AgentEvent.PermissionRequestEvent` 与 `AskUserRequestEvent` 携带进程内 Future，不能直接成为网络协议。
- 当前会话缺少显式写租约和统一的命令幂等仓。
- 需要确认所有对用户有意义的瞬时 Agent 事件最终都有稳定 Session 事件；不能只依赖进程内队列。

因此 P0 必须先新增应用服务门面，而不是让 Web 网关调用具体运行对象。

## 6. 目标架构

```mermaid
flowchart LR
    B["浏览器工作台"] -->|"HTTP 命令 + commandId"| G["Web Gateway Plugin"]
    G --> A["InteractionApplicationService"]
    T["终端适配器"] --> A
    A --> R["ProfileApplicationRuntime"]
    R --> X["Agent / Tool / Permission"]
    R --> M["Memory / Skill / Team"]
    X --> E["Session 事件日志"]
    M --> E
    E --> P["SessionProjectionService"]
    P -->|"快照 + 增量事件"| G
    G -->|"服务端事件流"| B
```

### 6.1 新增应用服务

```text
InteractionApplicationService
  createSession(CreateSessionCommand) -> SessionSnapshot
  resumeSession(ResumeSessionCommand) -> SessionSnapshot
  acquireWriter(AcquireWriterCommand) -> WriterLease
  renewWriter(RenewWriterCommand) -> WriterLease
  submit(SubmitPromptCommand) -> CommandReceipt
  cancel(CancelRunCommand) -> CommandReceipt
  resolvePermission(ResolvePermissionCommand) -> CommandReceipt
  answerQuestion(AnswerQuestionCommand) -> CommandReceipt
  releaseWriter(ReleaseWriterCommand) -> void
  snapshot(SessionQuery) -> SessionSnapshot
  events(EventQuery) -> EventPage
  listSessions(SessionListQuery) -> SessionPage
```

所有写命令至少包含：`commandId`、`sessionId`、`expectedRevision`、`writerLeaseId` 和请求时间。应用服务执行身份、状态、版本、租约和幂等校验后，才调用现有运行时能力。

### 6.2 投影职责

`SessionProjectionService` 从稳定 Session 事件生成只读展示模型：

- 对话消息与流式中的临时文本；
- 当前运行状态、轮次、重试和压缩状态；
- 工具调用及结果、耗时与错误标志；
- 待处理权限请求和待回答问题；
- 计划、待办、子 Agent 状态；
- 记忆命中摘要、Skill 调用结果、令牌用量；
- 文件变更摘要与验证结果。

投影必须能从零重建。服务端事件流只是增量分发手段，不是新的真相源。

### 6.3 插件边界

建议新增 `WebGatewayPlugin`：

```text
id: web-gateway
requires: configuration, session, agent-runtime
optional: memory, skill-execution, team, telemetry
scope: GLOBAL（端口）+ PROFILE（业务会话）
config: WebConfig
```

全局部分只持有 HTTP 服务器、路由和连接注册表；Profile 数据必须通过 Profile ID 路由到对应应用服务，禁止跨 Profile 保存可变业务对象。插件卸载依次停止接收请求、关闭事件连接、等待在途命令、释放端口；不取消仍由 Session/Agent 持有的任务。

## 7. 协议设计

### 7.1 版本与响应信封

所有接口位于 `/api/v1`。成功响应包含 `requestId`、`data`；失败响应只包含稳定错误码、可展示消息、是否可重试和请求编号。禁止返回堆栈、绝对路径、密钥或第三方响应原文。

关键错误码：

| 错误码 | 含义 |
| --- | --- |
| `SESSION_NOT_FOUND` | 会话不存在或不可见 |
| `SESSION_BUSY` | 会话已有写入者或正在执行不兼容命令 |
| `LEASE_REQUIRED` | 未取得有效写租约 |
| `REVISION_CONFLICT` | 客户端状态已过期，应刷新快照 |
| `COMMAND_REPLAYED` | 幂等命令已执行，返回原结果 |
| `PERMISSION_EXPIRED` | 权限请求已解决或失效 |
| `INVALID_COMMAND` | 请求结构或状态不合法 |
| `FEATURE_DISABLED` | 对应插件或能力未启用 |
| `INTERNAL_ERROR` | 已脱敏的内部错误 |

### 7.2 HTTP 资源

| 方法与路径 | 用途 | 写租约 |
| --- | --- | --- |
| `GET /api/v1/bootstrap` | 返回版本、能力、Profile 和防护令牌信息 | 否 |
| `GET /api/v1/sessions` | 分页列出会话 | 否 |
| `POST /api/v1/sessions` | 创建会话 | 创建后取得 |
| `POST /api/v1/sessions/{id}/resume` | 恢复会话 | 是 |
| `GET /api/v1/sessions/{id}` | 获取完整投影快照 | 否 |
| `GET /api/v1/sessions/{id}/events` | 分页读取稳定事件 | 否 |
| `GET /api/v1/sessions/{id}/stream` | 订阅增量事件 | 否 |
| `POST /api/v1/sessions/{id}/lease` | 取得或续期写租约 | 否 |
| `POST /api/v1/sessions/{id}/messages` | 提交用户输入 | 是 |
| `POST /api/v1/sessions/{id}/cancel` | 明确取消当前执行 | 是 |
| `POST /api/v1/sessions/{id}/permissions/{requestId}` | 允许或拒绝权限 | 是 |
| `POST /api/v1/sessions/{id}/questions/{requestId}` | 回答 Agent 问题 | 是 |
| `GET /api/v1/health` | 获取脱敏健康状态 | 否 |

记忆、Skill 和多 Agent 的首期网页能力默认为只读投影。任何治理写操作必须在其领域服务已有确认、审计和幂等契约后才能增加 API。

### 7.3 服务端事件流

事件信封：

```json
{
  "protocolVersion": 1,
  "eventId": "sessionId:sequence",
  "sessionId": "...",
  "sequence": 42,
  "revision": 17,
  "type": "assistant/chunk",
  "occurredAt": "2026-08-17T10:00:00Z",
  "data": {}
}
```

- 浏览器使用 `Last-Event-ID` 或 `afterSequence` 恢复。
- 服务端先补发持久化事件，再切换实时订阅；切换点必须无丢失、可重复。
- 重复事件由 `eventId` 去重；乱序事件触发快照刷新，不在前端猜测修复。
- 心跳不进入 Session 日志，不消耗业务序号。
- 慢连接采用有界缓冲；溢出时发送 `stream/reset-required` 并关闭连接。
- `assistant/chunk` 可批量合并后推送，但最终 `assistant/message` 必须可从日志恢复。

### 7.4 权限与追问桥接

进程内 Future 不能跨网络。运行时应将待处理交互登记为带截止时间的 `PendingInteraction`：

1. Agent 产生权限或追问请求；
2. 先持久化 `permission/requested` 或对应追问事件；
3. 注册表以 `sessionId + requestId` 暂存完成句柄；
4. 终端或 Web 通过统一应用服务提交答案；
5. 状态机原子地从 `PENDING` 变为 `RESOLVED/EXPIRED/CANCELLED`；
6. 持久化解决事件后完成 Agent 等待；重复答复返回第一次结果。

前端不得根据工具名称自行决定允许或拒绝，也不能提供绕过 `PermissionChecker` 的“永久允许”。

## 8. 会话并发与恢复

### 8.1 写租约

- 一个 Session 同时最多有一个有效写租约，终端和 Web 规则相同。
- 默认租约短时有效，通过心跳续期；浏览器关闭后自然过期。
- 已开始的 Agent 执行不依赖浏览器租约继续存活。
- 只读客户端可以并发观察，不允许提交、取消或答复权限。
- 接管必须显式操作并显示当前持有端；不能静默抢占。
- 进程崩溃后租约可过期重建，幂等命令仓用于阻止重复工具执行。

### 8.2 恢复流程

```mermaid
sequenceDiagram
    participant B as 浏览器
    participant G as Web 网关
    participant P as 投影服务
    participant S as Session 事件仓

    B->>G: 获取 Session 快照
    G->>P: project(sessionId)
    P->>S: 读取并校验事件
    S-->>P: 最新 revision/sequence
    P-->>B: 完整快照
    B->>G: 订阅 afterSequence
    G->>S: 补发缺口并订阅实时事件
    G-->>B: 增量事件
```

Web 连接断开不调用 `cancel()`。只有用户点击取消并成功提交命令，或运行时自身超时/关闭时，才改变 Agent 状态。

## 9. 前端信息架构

这是面向开发者的工作台，第一屏直接进入任务，不使用营销页、Hero、装饰性渐变或卡片套卡片。

### 9.1 桌面布局

```text
┌──────────────┬──────────────────────────────────┬────────────────────┐
│ 会话/项目     │ 对话与执行时间线                  │ 上下文检查器         │
│ 搜索、状态     │ 用户消息、回复、工具、权限、错误    │ 计划 / Agent / 记忆  │
│ 新建、恢复     │                                  │ 变更 / 用量          │
│              │──────────────────────────────────│                    │
│              │ 固定输入区：附件入口、发送、取消     │                    │
└──────────────┴──────────────────────────────────┴────────────────────┘
```

- 左侧：项目标识、会话搜索、状态筛选、新建和恢复；宽度稳定并可折叠。
- 中间：连续时间线，不把每条消息包装成浮动卡片；工具调用使用可展开行。
- 右侧：计划、待办、多 Agent、记忆、Skill、文件变更和用量标签页。
- 输入区：支持多行输入、发送、取消和明确的只读/断线/等待权限状态。
- 权限请求：在相关工具调用处内联显示，并在输入区上方形成高优先级操作条。

### 9.2 响应式行为

- 大屏：三栏并行；中栏保留足够代码阅读宽度。
- 中屏：右栏变为抽屉，左栏可折叠。
- 小屏：单栏；会话和上下文使用全屏抽屉，输入区保持可见且不遮挡消息。
- 不按视口宽度连续缩放字号；使用固定字号层级和响应式栏宽。

### 9.3 视觉与组件规则

- 使用中性色界面、清晰状态色和高对比代码区域，避免单一蓝紫或深色系支配页面。
- 卡片圆角不超过 8 像素，只用于独立重复项、弹窗和真正需要边界的工具详情。
- 图标按钮使用 Lucide 图标并提供工具提示与无障碍名称。
- 模式选择使用分段控件，二元设置使用开关，筛选使用菜单，视图切换使用标签页。
- 动态文本、长路径和代码必须换行或横向滚动，不能覆盖相邻控件。
- 工具展开、流式文本和状态变化不得引发布局宽度跳动。

### 9.4 必备状态

- 首次启动、空会话、历史加载和分页加载；
- 正在连接、在线、断线、重连、需要重新同步；
- 等待模型、流式回复、工具执行、重试、压缩、已完成、取消中、已取消、失败；
- 权限待处理、已允许、已拒绝、已过期；
- 写租约持有、只读、租约即将过期、接管确认；
- 插件未启用、能力缺失和版本不兼容。

## 10. 前端状态模型

前端按三类状态管理：

- 服务器状态：会话列表、快照和历史页，由查询缓存管理，服务端数据始终可重新获取。
- 增量投影：以 `sessionId + sequence` 归并服务端事件，发现缺口即重新拉取快照。
- 本地界面状态：面板开关、草稿、筛选和滚动位置，仅保存在浏览器本地。

草稿可以本地恢复，但绝不被当作已提交消息。乐观更新只用于无副作用界面操作；发送、取消、权限和工具相关写操作必须等待服务端回执。

## 11. 安全设计

### 11.1 本机默认模式

- 默认绑定 `127.0.0.1`，端口可配置，启动失败时 Web 插件明确失败但终端仍可运行。
- 每次启动生成高熵临时访问令牌，通过启动输出中的本机 URL 片段引导浏览器交换为 `HttpOnly`、`SameSite=Strict` 会话 Cookie；令牌不得写入前端构建产物或普通日志。
- 所有写请求校验来源、CSRF 令牌、内容类型、请求体大小和命令幂等键。
- 设置严格内容安全策略、禁止页面被嵌入、禁止 MIME 猜测和跨域默认访问。

### 11.2 远程模式

远程监听默认禁止。后续启用时必须同时提供 TLS、独立认证、会话过期、登录限速、来源白名单和安全审计；不能只把监听地址改成 `0.0.0.0`。

### 11.3 数据暴露

- 配置接口只返回已脱敏的能力与显示名称，不返回 API Key、环境变量值或原始配置文件。
- 工具参数和结果沿用 Session 脱敏策略；高风险字段在协议序列化前再次校验。
- 绝对本机路径默认以项目相对路径展示，确需绝对路径时必须属于当前工作目录且经过编码。
- 错误使用稳定错误码和脱敏摘要，详细堆栈只进入受控本地日志。
- 静态资源路径经过规范化，禁止路径穿越、符号链接逃逸和任意文件读取。

## 12. 配置

建议配置：

```yaml
web:
  enabled: false
  host: 127.0.0.1
  port: 0
  openBrowser: true
  writerLeaseSeconds: 30
  eventHeartbeatSeconds: 15
  maxRequestBytes: 1048576
  remoteAccess: false
```

- `enabled=false` 时不创建服务器、线程或资源。
- `port=0` 自动选择可用端口，避免与现有服务冲突。
- 远程访问必须使用独立配置段，不从 `host` 推断授权。
- 配置由现有 `ConfigSnapshotLoader` 统一加载，前端不能覆盖运行时安全配置。

## 13. 工程结构与构建

建议目录：

```text
src/main/java/com/codepilot/web/       Web 插件、协议、认证和事件桥接
src/test/java/com/codepilot/web/       契约、安全、恢复和集成测试
web-ui/                              React/TypeScript/Vite 独立前端工程
src/main/resources/web/              仅存放构建后静态资源
```

- Java 与前端依赖锁定版本并进入依赖审计。
- Gradle 提供显式 `webBuild` 和 `webTest` 任务；Java 测试不应隐式依赖全局安装的 Node。
- 发布构建先执行前端测试和构建，再把产物复制到构建目录生成的资源位置；不把生成文件写进 Java 源码目录。
- 开发模式由 Vite 代理 `/api` 到本地 Java 网关；生产只提供同源资源。
- 无前端工具链时，纯 Java 后端测试和终端开发仍能进行；正式发布包必须包含通过校验的前端产物。

## 14. 可观测性与性能预算

只记录低敏指标：

- 活跃事件连接数、重连数、补发事件数、重置次数；
- 命令延迟、幂等命中、版本冲突和租约冲突；
- 快照投影耗时、事件积压深度和慢连接断开数；
- HTTP 状态码、路由模板和脱敏错误码。

不记录用户输入、模型回复、工具参数、记忆正文、绝对路径和访问令牌。

首期门禁：

- 本机静态首页暖启动第 95 百分位小于 300 毫秒；
- 命令接收回执第 95 百分位小于 200 毫秒，不包含模型执行时间；
- 已连接时持久化事件到界面可见第 95 百分位小于 250 毫秒；
- 10,000 条事件的快照重建第 95 百分位小于 1 秒；
- 前端初始压缩脚本预算不超过 300 KB，超过必须记录理由并评审。

以上数字必须由可重复基准测量，未测量前不得标记完成。

## 15. 测试策略

1. **单元测试**：协议校验、幂等、租约、投影、事件去重、脱敏和路径防护。
2. **契约测试**：为每个 API 固化请求、响应、错误码和版本兼容样例。
3. **双适配器测试**：同一 Session 夹具分别驱动终端与 Web 投影，比较规范化行为。
4. **恢复测试**：在提交前、提交后未回执、工具执行中、权限等待中和流式输出中断线。
5. **并发测试**：多浏览器、终端与网页竞争租约、重复命令和乱序事件。
6. **安全测试**：跨站请求、恶意来源、路径穿越、超大请求、敏感字段、令牌泄漏和远程绑定。
7. **前端测试**：组件状态、键盘交互、焦点恢复、长文本和移动布局。
8. **端到端测试**：使用离线 Fixture 和可控假模型完成创建、运行、权限、取消、恢复和多 Agent 展示。
9. **视觉验证**：使用桌面与移动视口截图检查溢出、遮挡、空白画面和响应式布局。
10. **回归测试**：全量 Java 测试、终端启动、Memory V2、Skill、多 Agent 和分发包构建保持通过。

## 16. 分阶段交付

- P0：冻结应用服务、命令、事件、投影、租约和协议契约。
- P1：实现会话投影、待处理交互注册表和双适配器一致性测试。
- P2：实现 Web 网关、安全基线、幂等仓和服务端事件流恢复。
- P3：实现前端工作台核心流程和完整状态。
- P4：接入计划、多 Agent、记忆、Skill、文件变更和用量只读面板。
- P5：完成恢复、安全、性能、无障碍和视觉门禁。
- P6：打包、配置、运行手册、灰度启用和终端回归。

## 17. 完成定义

只有同时满足以下条件才可称为完成：

- Web 不直接创建或持有 Agent、模型客户端、Memory、工具注册表、权限检查器、Team 或子 Agent 管理器。
- 终端与 Web 通过同一应用服务提交命令并消费同一 Session 事实。
- 页面刷新、网络断开和服务端事件流重连不会丢失或重复执行命令。
- 同一会话的单写租约在终端与多个浏览器之间有效。
- 权限和用户追问可恢复、可过期、可审计且只能解决一次。
- Web 禁用或启动失败不影响终端、Agent 和其他插件。
- 默认仅本机可访问，安全与敏感信息门禁全部通过。
- 桌面和移动端关键流程无溢出、遮挡、键盘陷阱或焦点丢失。
- 全量回归、分发包和可重复性能基准通过。

