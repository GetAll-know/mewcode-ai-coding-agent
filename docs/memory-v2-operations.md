# Memory V2 使用与恢复手册

本文面向本地运行、迁移和故障处理。设计边界与验收标准分别以
`docs/specs/memory-plugin-v2/spec.md` 和 `checklist.md` 为准。

## 1. 运行模式

Memory V2 有三种互不等价的运行模式：

| 模式 | 服务与只读命令 | 每轮召回 | 显式写入 | 自动提取 Worker |
| --- | --- | --- | --- | --- |
| 插件启用，`memory.enabled=true` | 有 | 有 | 有 | 由 `autoCapture` 决定 |
| 插件启用，`memory.enabled=false` | 有 | 无 | 拒绝 | 无 |
| `plugins.disabled` 包含 `memory` | 无 | 无 | 无 | 无 |

`autoCapture=true` 需要 `llm-provider`；关闭自动提取后，显式记忆和本地词法
召回不依赖模型服务。完整配置见 `docs/runtime-config.example.yaml`。

第一阶段不支持静态保存敏感或秘密内容。`SECRET` 始终拒绝；没有完整加密
提供者时，`SENSITIVE` 也必须拒绝。不要通过降低敏感等级规避门禁。

## 2. 日常操作

查看当前投影：

```text
/memory status
/memory audit 20
/memory list
/memory candidates
/memory show <memory-id>
```

修改状态的命令必须显式确认：

```text
/memory confirm <memory-id> --confirm
/memory correct <memory-id> --confirm <新标题> | <新正文>
/memory retract <memory-id> --confirm <原因>
/memory delete-session <session-id> --confirm <原因>
```

显式记忆由 Agent 的 `RememberMemory` 工具写入。工具从当前 Session 的最近一条
用户消息建立证据，调用方不能自行伪造来源权限、规范键、正文哈希或敏感等级。

重建当前投影：

```text
/memory rebuild --confirm
```

审计查询只返回时间、操作类型、结果、修订号和目标指纹，不返回正文、查询、路径、
操作者或原因原文。

重建只消费事件仓和治理状态，不应修改历史事件。它会同时重建当前投影和持久化
词法索引。索引缺失、损坏或落后于投影时，召回路径会在剩余截止时间内尝试原子
重建；若来不及则降级使用权威投影，不阻断主任务。执行前先停止同一 Profile 的
其他维护操作；若重建失败，保留原文件并按第 4 节处理。

生命周期维护必须先预演，再使用预演返回的计划标识确认执行：

```text
/memory maintenance --dry-run
/memory maintenance <plan-id> --confirm <原因>
```

预演结果只包含计划标识、策略版本、时间和动作数量，不包含标题或正文。计划只在
当前插件实例内有效；重启后必须重新预演。恢复归档记录时必须提供当前预期修订号：

```text
/memory restore <memory-id> <expected-revision> --confirm <原因>
```

## 3. 旧数据迁移与回滚

先运行预演：

```text
/memory migrate --dry-run
```

预演只报告发现数、拒绝数和低敏错误码，不输出旧正文。确认作用域、敏感拒绝和
冲突数量后再导入：

```text
/memory migrate --confirm
```

迁移幂等键由迁移规则版本与旧条目哈希组成，重复运行不应产生重复有效记录。
兼容期内旧 JSON 和 Markdown 只读保留，导入流程不会删除或改写它们。

导入成功会返回迁移收据。需要回滚时使用该收据执行精确、幂等撤回：

```text
/memory migrate-rollback <receipt-id> --confirm <原因>
```

回滚只撤回该收据实际导入的 V2 记录，不逆向覆盖或删除旧文件。若需先停止新写入：

1. 将 `memory.enabled` 设为 `false`，保留 V2 只读检查能力。
2. 核对迁移收据、V2 事件仓和投影。
3. 使用带确认的迁移回滚命令，不执行目录级清空。
4. 只有在验证完成且经过独立备份后，才安排旧文件归档。

## 4. 真实模型发布门禁

普通 `test`、`build` 和 `memoryV2Evaluation` 都不会访问外部模型。前两者验证工程正确性，
后者只执行确定性上下文选择评测。默认实现切换前，还必须显式运行真实模型门禁：

```powershell
gradle.bat memoryV2ModelEvaluation `
  -PmemoryModelEvalConfig=.codepilot/config.yaml `
  -PmemoryModelEvalRepetitions=20 `
  -PmemoryModelEvalMaxOutputTokens=4096 `
  -PmemoryModelEvalTimeoutSeconds=90
```

该任务使用配置中的第一个模型提供者，对同一六场景分别执行无记忆、旧实现和 V2，
默认共发起 360 次模型请求。它会产生真实 API 用量，必须在操作者明确批准向目标提供者
发送合成提示后单独执行。提供者错误和超时按失败计，不能从分母剔除。

报告写入 `docs/benchmarks/memory-v2-model-evaluation.md`，机器可读结果写入
`build/reports/evaluations/memory-v2-model-evaluation.json`。两者只保存提供者、模型、
令牌、延迟、失败代码和响应哈希，不保存模型回答正文、记忆正文或密钥。
任务默认在机器报告旁写入 `.partial` 检查点，每次调用后原子更新；检查点只含上述低敏
指标，恢复时会校验 Fixture、提供者、模型、重复次数、输出上限和场景过滤。完整任务结束
后自动删除检查点。需要关闭恢复时可设置 `-PmemoryModelEvalResume=false`。

冒烟检查可使用一次重复，但必须关闭门禁强制并写入临时报告，不能据此勾选发布项：

```powershell
gradle.bat memoryV2ModelEvaluation `
  -PmemoryModelEvalRepetitions=1 `
  -PmemoryModelEvalEnforceGates=false `
  -PmemoryModelEvalReport=build/reports/evaluations/memory-v2-model-smoke.md `
  -PmemoryModelEvalJson=build/reports/evaluations/memory-v2-model-smoke.json
```

若某个场景在冒烟中失败，可按精确场景 ID 运行一轮三组对照。回答正文仅在显式开启
调试时写入自动创建的系统临时目录；正式 Markdown 和 JSON 始终不保存正文：

```powershell
gradle.bat memoryV2ModelEvaluation `
  -PmemoryModelEvalRepetitions=1 `
  -PmemoryModelEvalScenarioFilter=cross-session-preference `
  -PmemoryModelEvalDebugResponses=true `
  -PmemoryModelEvalEnforceGates=false `
  -PmemoryModelEvalReport=build/reports/evaluations/memory-v2-model-debug.md `
  -PmemoryModelEvalJson=build/reports/evaluations/memory-v2-model-debug.json
```

调试结束后删除该临时目录中的合成回答。场景过滤运行只用于诊断，不执行完整发布门禁，
也不能作为勾选发布项的证据。

正式门禁必须同时满足：原文可回答与简单负迁移场景的 V2 相对无记忆 95% 差值下界
不低于 -10 个百分点；恢复、纠错和跨会话偏好三类的 V2 相对无记忆 95% 差值下界
分别大于 0。任一门禁失败时不得切换默认实现。

## 5. 故障恢复

### 索引或投影损坏

1. 停止产生新的记忆写入。
2. 保存健康快照中的低敏错误码，不收集查询或正文。
3. 从追加式事件仓重建投影和本地索引。
4. 校验事件序号、前序哈希和末尾完整性后再恢复写入。

哈希断链、未知的不可忽略事件或中间行损坏不能静默跳过。系统必须保持只读或
进入明确故障状态；只有不完整的最后一行允许按断尾规则恢复。

### 提取任务重试或死信

任务租约过期后可重新领取，重复的 `sessionId + policyVersion` 入队不会生成第二个
有效任务。死信只保留低敏错误分类；修复根因后应通过受控维护入口重新排队，不能
直接编辑任务日志。

删除 Session 时先写墓碑，再取消任务并传播证据删除。任何恢复流程都必须先加载
墓碑，随后才能恢复任务或重建投影，防止已删除来源重新出现。

### 磁盘或权限故障

1. 不要删除锁文件、事件仓或临时代际文件来强行启动。
2. 检查状态根是否仍为预期目录，且没有符号链接、目录联接或路径切换。
3. 恢复仅当前操作系统用户可读写的权限。
4. 确认可用空间后，从最后一个完整事件序号重放。

项目身份解析失败时，项目级记忆必须停止写入并降级；不能退回到原始工作目录文本
作为作用域键。用户级记忆是否继续可用由健康状态单独报告。

## 6. 发布前证据

切换默认实现前至少保存以下本地证据：

- 单元、契约、架构、集成、安全、故障恢复及全量回归测试结果；
- 无记忆、旧实现和 V2 使用同一评测集的对照报告；
- 本地召回第 95 百分位耗时、真实令牌数、成本和负迁移结果；
- 五个 Session 删除竞争点、事件压缩阶段和 Outbox 崩溃恢复结果；
- 插件关闭后 Worker、锁、索引与执行器均已释放的证明。

单元测试通过不能代替生产效果结论。任何一项阻断门禁缺少证据时，都不应删除旧
兼容读取层或将自动提取设为默认路径。
