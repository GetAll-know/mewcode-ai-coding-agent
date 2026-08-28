# CodePilot 能力驱动插件运行时设计规格

状态：Draft 0.1  
关联任务：[`tasks.md`](./tasks.md)  
验收清单：[`checklist.md`](./checklist.md)

## 1. 背景

当前插件运行时已经具备插件发现、插件编号依赖校验、拓扑装载、失败回滚、作用域服务和逆序卸载能力，但插件组合主要在 Profile 启动时一次性确定：

- `PluginDescriptor.requires/optional` 依赖具体插件编号；
- `PluginManager.mountAll()` 只在启动阶段统一求解并装载；
- `ServiceRegistry` 的注册可以撤销，但能力出现或消失不会触发消费者自动激活或停用；
- 已装载插件没有公开的运行时挂载、摘除和重新求解入口；
- 消费者通常直接持有服务实例，服务卸载时无法统一等待在途调用结束。

本规格在不改变 Agent 主循环、工具执行管线、会话事件、记忆、技能演进和多智能体业务语义的前提下，将插件运行时演进为“能力依赖 + 运行时动态激活”模型。

## 2. 目标

1. 插件声明“需要什么能力”，而不是必须知道“哪个插件提供能力”。
2. 同一能力允许存在多个实现，由限定名、版本和选择策略确定绑定结果。
3. 插件在必需能力满足时自动激活，在能力消失时有序停用，并在能力恢复后自动重新激活。
4. 支持受信任插件实例在运行时挂载和摘除，完整释放服务、监听器、后台任务和文件资源。
5. 保留现有插件编号依赖作为兼容模式，允许内置插件逐个迁移。
6. 动态变化只作用于插件运行时和服务组合，不修改领域数据格式与既有业务规则。
7. 所有状态变化可查询、可审计、可测试，失败不能留下半注册状态。

## 3. 非目标

1. 不实现远程插件市场、在线下载或执行未知 JAR。
2. 不承诺替换已经由 Java 虚拟机加载的类，也不承诺卸载类定义。
3. 不引入完整 Cordis、Node.js 或 TypeScript 运行时。
4. 不允许动态插件绕过工具权限、路径沙箱、会话隔离或数据治理策略。
5. 不把插件动态激活事件写成新的会话事实源；会话事实仍由 `SessionEventLog` 管理。
6. 不要求第一阶段把所有现有插件一次性改造成动态插件。
7. 不保证提供者切换完全无中断；第一版保证有界停用、确定性重绑和状态一致。

## 4. 术语

| 术语 | 含义 |
|---|---|
| 插件 | 实现 `CodePilotPlugin`、可以注册一个或多个能力的受管模块 |
| 能力契约 | 由稳定 Java 接口表达的功能约定，例如 `LlmClient`、`MemoryService` |
| 能力键 | 能力接口、限定名和作用域组成的唯一查找条件 |
| 能力提供声明 | 插件声明自己激活后能够提供的能力及版本 |
| 能力需求声明 | 插件声明激活前必须满足或可以选择使用的能力 |
| 绑定 | 协调器为一个能力需求选定具体提供者 |
| 协调 | 根据插件目录和当前能力快照计算激活、停用与重绑动作 |
| 热挂载 | 在不关闭整个 Profile 的情况下加入一个已受信任插件实例 |
| 热摘除 | 在不关闭整个 Profile 的情况下停用并移除一个插件实例 |
| 静默期 | 停止接收新调用并等待在途调用结束的阶段 |

## 4.1 与 Cordis 动态上下文和类型扩展的边界

本设计只借鉴 Cordis 的“按作用域组合能力、运行时发现提供者和动态重绑定”思想，不引入完整的 Cordis 容器或 TypeScript 类型系统。

| 能力 | 本设计支持程度 |
|---|---|
| 作用域能力组合 | 支持 `global -> profile -> agent` 的父子可见性和子作用域覆盖 |
| 类型化扩展 | 以稳定 Java 接口和 `CapabilityKey` 作为类型化扩展点 |
| 回合上下文贡献 | 可通过 `TurnContextContributor` 等既有接口增加上下文片段 |
| 通用动态上下文容器 | 不支持任意键的运行时注入、上下文中间件链和自动类型推导 |
| TypeScript 式类型扩展 | 不支持声明合并、运行时生成类型或卸载已加载的 Java 类 |

因此，这部分实现的是“能力级动态上下文装配基础”，而不是 Cordis 的完整动态上下文和类型扩展体系。

## 5. 设计原则

### 5.1 依赖能力接口

业务插件只依赖稳定能力接口。只有以下情况允许声明具体插件编号依赖：

- 兼容尚未迁移的旧插件；
- 消费者确实依赖某个实现的私有扩展，而不是公共能力契约；
- 启动顺序约束无法用能力供需关系表达，并经过架构审查。

### 5.2 注册即资源所有权

插件创建的服务、命名提供者、事件监听器、线程、定时任务和文件句柄都必须归属于本次激活产生的 `Registration`。插件停用后不得残留可见服务或后台资源。

### 5.3 单线程协调，业务调用并发

同一 Profile 内的目录变化、依赖求解和生命周期迁移由一个协调器串行执行。业务调用仍可并发，避免通过多把锁并发修改依赖图造成重复激活、交叉回滚或死锁。

### 5.4 先兼容，再迁移

现有 `PluginDescriptor` 构造方式、`PluginManager.mountAll()` 和 `PluginContext` 查询方法在迁移期保留。新增能力声明有默认实现，旧插件无需立即修改即可继续运行。

### 5.5 安全限制只能收紧

提供者切换、插件重激活和子作用域组合均不得扩大当前 Profile 或 Agent 的权限。工具能力进入 Agent 前仍需经过现有权限策略交集和执行期检查。

## 6. 总体架构

```text
内置插件 / ServiceLoader / 运行时 attach
                 |
                 v
          PluginCatalog 插件目录
                 |
                 v
      CapabilityCoordinator 协调器
        |        |         |
        |        |         +--> 生命周期状态与诊断
        |        +------------> 依赖绑定与反向依赖图
        +---------------------> 激活事务 / 停用事务
                                  |
                                  v
                     CapabilityRegistry 能力注册表
                         global -> profile -> agent
                                  |
                                  v
                    Agent / Tool / Memory / Skill 消费者
```

新增组件只位于 `com.codepilot.runtime.plugin` 及其测试包。`PluginManager` 持有并兼容暴露动态目录与协调器，
`RuntimeBootstrap` 只负责创建插件集合和提交内置插件，不把能力求解逻辑放回组合根。

## 7. 插件与能力契约

### 7.1 保持现有插件接口兼容

在 `CodePilotPlugin` 上增加默认能力清单方法：

```java
public interface CodePilotPlugin {
    PluginDescriptor descriptor();

    default CapabilityManifest capabilities() {
        return CapabilityManifest.legacy(descriptor());
    }

    default CapabilityManifest capabilities(Object config) {
        return capabilities();
    }

    default CapabilityCancellationStrategy cancellationStrategy(CapabilityKey key) {
        return CapabilityCancellationStrategy.noop();
    }

    Registration mount(PluginContext context) throws Exception;
}
```

旧插件默认获得一个内部合成能力：契约为宿主私有的 `LegacyPluginPresence`，限定名为插件编号。旧的 `requires/optional` 被兼容适配器转换为对该合成能力的需求；目录中存在旧可选依赖时仍建立装载顺序边，不存在时不阻止消费者激活，因此原有装载顺序和失败语义保持不变。该合成能力只服务迁移，不允许新插件主动依赖。

能力是否提供取决于插件配置时，插件覆盖带配置参数的能力清单方法。协调器使用同一份已校验配置生成清单并执行挂载，确保条件能力的提供声明与实际注册一致；未覆盖该方法的插件继续使用无参数清单，旧插件无需修改。

### 7.2 能力键

```java
public record CapabilityKey(
        Class<?> contract,
        String qualifier
) { }
```

- `contract` 必须是由宿主类加载器可见的稳定接口，禁止使用实现类作为公共契约；
- `qualifier` 用于区分同一接口的多个实现，例如模型配置名；
- 空限定名表示默认能力；
- 作用域不写进键中，由查找时的 `ServiceScope` 决定可见范围。

### 7.3 提供与需求声明

```java
public record CapabilityOffer(
        CapabilityKey key,
        String version,
        boolean exclusive
) { }

public record CapabilityRequirement(
        CapabilityKey key,
        String versionConstraint,
        RequirementKind kind,
        SelectionPolicy selection,
        CapabilityChangePolicy changePolicy
) { }

public record CapabilityManifest(
        Set<CapabilityOffer> offers,
        Set<CapabilityRequirement> requirements
) { }
```

规则：

- `REQUIRED` 需求未满足时，插件进入等待状态；
- `OPTIONAL` 需求不阻止激活，能力变化时默认不重启消费者；
- 需要跟随可选能力变化的插件必须显式声明 `CapabilityChangePolicy.RESTART_ON_CHANGE`；
- `exclusive=true` 表示同一作用域同一能力键只能有一个活动提供者；
- 版本约束沿用当前 `PluginDependencySpec` 的精确版本及比较表达式语义；
- 提供声明是承诺，激活事务提交前必须验证实际注册与声明一致。

### 7.4 选择策略

第一版支持以下确定性策略：

- `EXACT_QUALIFIER`：按限定名选择；
- `HIGHEST_COMPATIBLE_VERSION`：在满足版本约束的候选中选择最高版本；
- `PREFERRED_THEN_VERSION`：先按 Profile 配置的优先级，再按版本选择；
- `ALL`：消费全部匹配提供者，结果按插件编号、能力版本和限定名稳定排序。

出现同优先级且无法确定唯一提供者时，不允许随机选择，需求保持未满足并给出歧义诊断。

## 8. 插件目录与动态发现

### 8.1 发现来源

保留三种受信任来源：

1. `RuntimeBootstrap` 显式提交的内置插件；
2. 当前类路径中由 `ServiceLoader` 发现的插件；
3. 宿主通过管理接口显式传入的已受信任插件实例。

第三种来源用于运行时热挂载，不代表从网络下载代码。

### 8.2 插件目录

`PluginCatalog` 负责保存已发现但不一定已激活的插件定义：

```java
public interface PluginCatalog {
    PluginHandle attach(CodePilotPlugin plugin, Object config) throws Exception;
    DetachResult detach(String pluginId, DetachMode mode) throws Exception;
    Map<String, PluginDefinition> snapshot();
}
```

- 插件编号在一个 Profile 目录内唯一；
- 重复编号默认拒绝，不允许静默覆盖活动插件；
- 替换插件使用显式 `replace` 流程，先校验新插件，再停用旧插件；
- 插件配置在进入目录前完成类型与敏感字段校验；
- 摘除模式分为 `REJECT_IF_REQUIRED`、`CASCADE` 和 `FORCE_ISOLATE`；后者仅允许处理已经发生清理失败的条目。

## 9. 运行时状态机

插件生命周期扩展为：

```text
DISCOVERED -> WAITING -> ACTIVATING -> ACTIVE
                  ^          |           |
                  |          v           v
                  +------- FAILED <- QUIESCING
                  ^                      |
                  +----- INACTIVE <- DEACTIVATING
                                         |
                                         v
                                      REMOVED
```

状态含义：

- `DISCOVERED`：已进入目录，尚未完成声明校验；
- `WAITING`：声明有效，但必需能力缺失、版本不满足或存在歧义；
- `ACTIVATING`：正在执行激活事务；
- `ACTIVE`：所有必需能力已绑定，注册已提交并对外可见；
- `QUIESCING`：不再接受新租约，等待在途调用结束；
- `DEACTIVATING`：逆序关闭本次激活拥有的注册；
- `INACTIVE`：当前未运行，但仍在目录中，可在条件满足时重新激活；
- `FAILED`：插件代码、配置或清理失败；根据失败类别决定是否允许重试；
- `REMOVED`：已经从目录摘除。

每次状态迁移都记录原因码、触发来源和单调递增的协调版本。异常消息必须经过现有敏感信息清理。
替换候选与旧插件恢复同时失败时，旧插件保持 `FAILED`，并记录
`REPLACEMENT_RESTORE_FAILED` 原因码、替换触发来源和低敏失败类型，不能伪装成已成功回滚。

## 10. 能力协调算法

### 10.1 触发条件

以下变化触发一次协调：

- 插件加入或移出目录；
- 插件激活成功并发布新能力；
- 插件停用导致能力消失；
- Profile 的提供者优先级或插件启停配置变化；
- 失败插件被显式重试；
- 父作用域能力发生变化。

### 10.2 协调步骤

同一管理器通过同步协调入口和管理队列串行执行以下步骤；生命周期回调产生的变化只入队，
不会递归进入协调过程。自动重试由独立的定时调度器触发后重新进入该协调入口：

1. 获取不可变的插件目录、活动能力和配置快照；
2. 校验插件编号、能力声明、版本表达式和作用域；
3. 为每个需求筛选当前作用域可见的候选提供者；
4. 按选择策略生成稳定绑定，并构建反向依赖关系；
5. 找出绑定已经失效或发生变化的活动插件；
6. 按反向依赖顺序先停用消费者，再停用提供者；
7. 找出所有必需能力已满足的等待插件；
8. 按能力依赖顺序激活插件；
9. 每次事务提交后更新能力快照，重复求解直到达到稳定状态；
10. 若同一协调版本超过最大动作数仍未稳定，终止本轮并报告振荡错误。

能力依赖环不能简单依靠启动先后解决。若环中没有外部已存在能力，则相关插件全部保持等待并报告完整环路。

### 10.3 可选能力变化

默认情况下，可选能力出现或消失只影响下一次通过动态引用进行的查询，不重启插件。声明 `RESTART_ON_CHANGE` 的消费者会执行“静默、停用、重新激活”，确保内部缓存与新绑定一致。

## 11. 原子激活与失败回滚

### 11.1 激活事务

`PluginContext` 在激活阶段使用暂存注册层：

```text
创建暂存层
 -> mount(context)
 -> 收集服务、提供者、监听器和插件返回的 Registration
 -> 校验实际注册是否满足 CapabilityOffer
 -> 原子提交暂存层
 -> 发布 CapabilityAvailable 与 PluginActivated
```

在提交前，其他插件看不到暂存能力；当前插件可以通过自己的暂存上下文读取本次注册。若 `mount()`、声明校验或提交失败，则只关闭暂存注册，不污染活动注册表。

### 11.2 批次语义

一次协调可能激活多个插件，但每个插件是独立提交单元。前一个插件提交后才能成为后一个插件的能力来源。如果后续插件失败：

- 因本轮动态加入而激活的临时链可以按策略整体回滚；
- 原先已经活动的插件不因无关新插件失败而被关闭；
- 失败插件进入 `FAILED`，依赖它的插件进入 `WAITING` 或保持原绑定。

### 11.3 重试分类

- 配置错误、声明不一致、依赖环：修复配置或目录后再重试；
- 暂时性资源错误：插件以 `RetryablePluginException` 显式标记，使用有上限退避，可由管理接口提前重试；
- 安全校验失败：不自动重试；
- 停用清理失败：标记 `FAILED`，保留诊断并禁止同编号替换，直到人工处理或确认强制隔离。

未知异常默认不自动重试，避免把插件缺陷误判成资源抖动。自动重试由 Profile 所属的守护调度器执行，默认最多重试 3 次，初始退避 250 毫秒、最大退避 5 秒、总期限 30 秒。可通过以下 `plugins` 配置覆盖：

- `dynamicRetryMaxRetries`：自动重试次数上限；
- `dynamicRetryInitialBackoff`：第一次自动重试前的等待时间；
- `dynamicRetryMaxBackoff`：指数退避上限；
- `dynamicRetryTotalTimeout`：从首次暂时性失败开始计算的总期限。

手工 `retry` 会取消尚未执行的自动任务并立即尝试，但不会把配置、安全或声明错误转成自动重试。Profile 关闭时取消全部待执行任务并关闭调度器。状态快照公开已执行的自动重试次数和下次重试时间；指标公开自动尝试、恢复成功和达到上限的累计次数。

`FORCE_ISOLATE` 是显式人工处置入口：它只从插件目录移除失败条目并解除编号占用，不表示底层资源已经成功关闭。未发生清理失败的插件不能使用该模式，避免绕过正常的静默、依赖检查和资源释放流程。

## 12. 热摘除与在途调用

### 12.1 能力租约

动态消费者不长期保存裸服务实例，而是使用 `CapabilityRef<T>` 获取调用租约：

```java
try (CapabilityLease<LlmClient> lease = llmRef.acquire()) {
    lease.service().stream(request, listener);
}
```

- 进入 `QUIESCING` 后拒绝新租约；
- 已获得的租约允许在静默期限内完成；
- 超时后调用提供插件针对该能力键声明的 `CapabilityCancellationStrategy`，通知能力取消长调用，
  再执行受控清理并记录失败原因；未声明策略的旧插件保持原有有界清理行为。
- 租约关闭后减少在途计数；
- 未迁移、直接持有裸实例的消费者被标记为静态绑定，在所属会话或 Agent 关闭前不允许热摘除提供者。

租约记录持有线程。若持有租约的线程同步发起同一提供者的摘除或关闭，协调器立即拒绝该操作，
避免线程反向等待自身租约；调用方必须先释放租约，再重新提交管理操作。

### 12.2 摘除流程

```text
detach(provider)
 -> 重新求解是否存在替代提供者
 -> 找出受影响消费者
 -> 消费者进入 QUIESCING
 -> 等待在途租约归零或达到期限
 -> 逆序停用消费者和目标提供者
 -> 从目录移除目标插件
 -> 使用替代绑定重新激活消费者
```

`REJECT_IF_REQUIRED` 模式下，如果没有替代提供者且仍有活动消费者，摘除请求被拒绝并返回依赖清单。`CASCADE` 模式允许消费者进入等待状态，但不得绕过静默和清理步骤。

若插件资源关闭失败，条目保持 `FAILED` 并使用 `CLEANUP_FAILED` 原因码；普通重试、摘除、替换和同编号挂载均被拒绝。管理员确认残留资源已由进程外手段处理或接受隔离风险后，才可执行 `FORCE_ISOLATE`，其结果使用 `FORCED_ISOLATION` 原因码记录。

## 13. 作用域语义

保留 `global -> profile -> agent` 可见性：

- 子作用域可以消费父作用域能力；
- 父作用域不能依赖子作用域能力；
- 同一能力键可在更窄作用域提供覆盖实现；
- 覆盖发生时，仅重新协调该作用域及其子作用域；
- Agent 作用域关闭时先停用该作用域插件，再清理服务层；
- 权限能力不得通过普通覆盖放宽，仍采用宿主、用户、项目和父 Agent 限制的交集。

运行时为 Profile 管理器创建独立的 Agent 子管理器。各子管理器拥有独立插件目录和生命周期，
但通过不可变父能力快照继承上级能力；能力变化会传播目录快照，只有声明了匹配需求的子树
执行协调。父提供者摘除前先协调后代消费者并等待共享租约，静态后代消费者无法安全重启时
拒绝摘除或换绑。Agent 关闭时先关闭子管理器，再释放该 Agent 的工具集合。

子智能体执行工具时使用父权限检查器的收紧视图：父级拒绝的操作继续拒绝；父级需要人工确认的
操作在无人值守的子智能体中按拒绝处理；只有父级与子智能体本地模式均允许时才可执行。子智能体
可以切换自身权限模式，但不能修改父级模式、写入父级长期授权，也不能通过旁路模式越过父级决策。

## 14. 与现有插件的兼容迁移

### 14.1 兼容层

第一阶段保留以下行为：

- `PluginDescriptor.requires/optional` 继续有效；
- `PluginManager.mountAll()` 作为批量 `attach` 后等待首次稳定的兼容入口；
- `PluginManager.close()` 作为关闭目录并级联摘除全部插件的兼容入口；
- `PluginContext.findSingleton/findProvider/providers` 继续工作；
- `/plugins` 原有字段保留，并增加等待原因、提供能力、需求能力和绑定提供者。

`/plugins` 使用应用层只读视图，不向界面暴露插件实例、配置或服务对象。输出按插件编号稳定排序；动态字段包括来源、能力声明、需求、绑定状态、在途租约、自动重试次数和下次重试时间。异常只使用运行时已经低敏处理的原因文本，旧静态视图仍保留编号、版本、状态、插件依赖和错误字段。

### 14.2 建议迁移顺序

| 阶段 | 插件 | 主要提供能力 | 主要需求能力 |
|---|---|---|---|
| 1 | `session`、`permission`、`hooks` | 会话工厂、权限检查、钩子引擎 | 配置能力或无 |
| 2 | `llm-provider`、`core-tools` | 模型客户端、工具贡献器 | 配置能力 |
| 3 | `memory`、`skill-catalog`、`skill-execution` | 记忆服务、回合上下文、技能执行 | 会话、配置；模型为可选 |
| 4 | `task`、`team`、`worktree`、`subagent` | 任务、团队、工作区和子智能体能力 | 权限、会话、工具等能力 |
| 5 | `agent-runtime` | Agent 工厂 | 模型、工具、权限、钩子、会话能力 |
| 6 | Telemetry、Evolution、命令插件 | 观测、演进与命令贡献 | 对应稳定能力 |

迁移一个插件时，只改变其装配声明和服务获取方式，不改变领域实现、存储格式和用户可见行为。

## 15. 动态管理接口

### 15.1 Profile 配置

| `plugins` 字段 | 默认值 | 作用 |
|---|---:|---|
| `dynamicEnabled` | `false` | 是否允许运行时挂载、摘除、替换和重试；静态插件采用与只读查询不受影响 |
| `dynamicQuiesceTimeout` | `PT5S` | 摘除时等待在途租约完成的最长期限 |
| `dynamicMaxReconciliationActions` | `1024` | 单次协调允许执行的生命周期动作上限，最小为 16 |
| `providerPreferences` | 空映射 | 按能力展示名配置首选提供插件编号顺序 |
| `dynamicRetryMaxRetries` | `3` | 暂时性激活失败的自动重试次数 |
| `dynamicRetryInitialBackoff` | `PT0.25S` | 第一次自动重试的退避时间 |
| `dynamicRetryMaxBackoff` | `PT5S` | 指数退避上限 |
| `dynamicRetryTotalTimeout` | `PT30S` | 自动重试总期限 |

提供者偏好的键使用能力展示名，例如 `com.codepilot.llm.LlmClient` 或带限定名的 `com.codepilot.llm.LlmClient/default`；值为按优先顺序排列的插件编号列表。偏好只对声明 `PREFERRED_THEN_VERSION` 的需求生效，首选提供者不可用时再按兼容版本选择。

生产入口默认保持静态兼容行为，必须显式设置 `dynamicEnabled: true` 才接受动态写操作。协调达到动作上限时不回滚已经原子提交的插件状态，也不从目录丢弃刚加入的插件；快照标记为未稳定，后续管理操作从当前状态继续协调。

### 15.2 管理接口

只向宿主和受权限保护的管理命令暴露：

```java
public interface DynamicPluginRuntime extends AutoCloseable {
    PluginView attach(DynamicPluginManagementRequest request,
                      CodePilotPlugin plugin, Object config) throws Exception;
    PluginView retry(DynamicPluginManagementRequest request,
                     String pluginId) throws Exception;
    DetachResult detach(DynamicPluginManagementRequest request,
                        String pluginId, DetachMode mode) throws Exception;
    ReplaceResult replace(DynamicPluginManagementRequest request,
                          String pluginId, CodePilotPlugin replacement,
                          Object config) throws Exception;

    // 兼容重载仅表示进程内受信任宿主调用。
    PluginView attach(CodePilotPlugin plugin, Object config) throws Exception;
    PluginView retry(String pluginId) throws Exception;
    DetachResult detach(String pluginId, DetachMode mode) throws Exception;
    ReplaceResult replace(String pluginId, CodePilotPlugin replacement,
                          Object config) throws Exception;
    RuntimeSnapshot snapshot();
}
```

`DynamicPluginManagementRequest` 包含请求编号、调用方编号、精确目标插件编号和显式确认标记。显式管理请求先经过宿主注入的 `DynamicPluginManagementAuthorizer`；默认策略只允许进程内 `host` 调用方。成功、失败和拒绝结果写入最多保留 1,024 条的低敏审计记录，字段仅包含请求编号、调用方、操作、插件编号、离散结果、失败类型和协调版本，不记录配置、路径或异常正文。

要求：

- 操作带唯一请求编号并支持幂等；
- 同一 Profile 的管理操作串行化；
- 默认不向模型工具暴露插件挂载和摘除能力；
- 管理命令不得接受任意本地路径或网络地址作为待加载代码；
- 动态写接口只接收宿主已经构造的受信任 `CodePilotPlugin` 实例，不提供网址、JAR 路径或类名加载入口；
- `replace` 失败时优先恢复旧插件，无法恢复必须明确进入降级状态。

## 16. 可观测性

运行时事件至少包括：

- 插件发现、等待、激活开始、激活成功、激活失败；
- 静默开始、停用成功、停用失败、移除；
- 能力发布、能力撤销、绑定变化、需求未满足；
- 协调开始、稳定、振荡、超时；
- 在途租约数量和静默耗时。

指标只记录稳定编号、离散状态、数量和耗时，不记录配置正文、提示词、用户内容、文件路径或密钥。运行时事件用于观测，不替代会话事件。

## 17. 并发与一致性约束

1. 同一插件在任意时刻最多执行一次激活或停用。
2. 同一协调版本内，绑定结果必须基于同一不可变快照。
3. 注册层提交与能力可用事件发布必须保持顺序，消费者不能看到尚未提交的能力。
4. 能力撤销事件发布前先阻止新租约，发布后不得再产生新调用。
5. 重复 `attach`、`detach`、`retry` 和 `close` 必须幂等或明确拒绝。
6. 生命周期回调中发起新的目录修改时只入队，不允许递归执行协调。
7. 关闭整个运行时时，先停止接受管理操作，再按子作用域和反向依赖顺序停用插件。

## 18. 安全边界

- 只运行启动时受信任类路径中的代码或宿主直接提供的受信任实例；
- 能力契约必须来自宿主允许的包和类加载器；默认允许 Java 标准包及 `com.codepilot` 稳定包，宿主可显式扩展包前缀；
- 插件不能伪造系统级安全能力或覆盖不可替换能力；
- `PermissionChecker`、数据治理和会话事实源默认标记为受保护能力，替换需要显式宿主策略；
- 默认受保护清单同时包含插件权限策略和会话墓碑存储；宿主只能按精确插件编号授权提供者；
- 插件状态与异常对外展示前经过低敏处理；
- 动态摘除不得删除领域数据，数据清理由各领域已有治理接口负责。

## 19. 测试策略

### 19.1 单元测试

- 能力键、版本约束、选择策略和歧义检测；
- 依赖满足、缺失、恢复、环路和可选能力变化；
- 状态机合法迁移与非法迁移拒绝；
- 暂存注册提交、失败回滚和重复关闭；
- 租约计数、静默超时和拒绝新租约；
- 作用域可见性与安全限制交集。

### 19.2 集成测试

- 先加入消费者、后加入提供者，消费者自动从等待转为活动；
- 摘除提供者后消费者有序停用，加入替代提供者后自动恢复；
- 多个提供者按配置和版本确定性选择；
- 插件激活失败不影响无关活动插件；
- Profile 运行期间动态增加或移除工具贡献器；
- 活动 Agent 存在时，静态绑定提供者摘除被拒绝；
- 全部现有插件通过兼容入口启动，原有回归测试保持通过。

### 19.3 压力与故障测试

- 并发管理请求不会重复激活、重复关闭或死锁；
- 在 `mount`、提交、事件发布、静默、关闭各阶段注入故障；
- 连续挂载和摘除同一插件 1,000 次后，线程、监听器、注册层和文件句柄无增长；
- 提供者抖动受到协调合并和最大动作数保护，不形成无限循环；
- 运行时关闭有明确上限，超时资源进入可诊断状态。

## 20. 性能目标

- 无插件变化时，能力引用获取的额外中位延迟目标不超过 5 微秒；
- 100 个插件、300 条能力声明的单次协调第 95 百分位目标不超过 50 毫秒；
- 动态能力未启用时，普通会话吞吐相对当前基线下降不超过 3%；
- 状态快照和指标集合有明确上限，不随历史协调次数无界增长。

性能数据必须注明机器、JDK、预热、样本量和边界，不能把微基准等同于真实模型任务收益。

## 21. 实施边界与完成标准

本规格完成必须同时满足：

1. 能力声明、目录、协调器、激活事务和租约机制均已实现；
2. 至少一条“消费者先存在、提供者后加入”的自动激活链路通过；
3. 至少一条“提供者摘除、消费者停用、替代者加入、消费者恢复”的链路通过；
4. 原有插件可通过兼容层运行，现有 Agent、工具、会话、记忆、技能和多智能体测试无回归；
5. 运行时不下载远程插件，不改变领域存储格式，不扩大权限；
6. 文档明确区分“运行时插件实例热挂载”与“Java 类代码热替换”。
