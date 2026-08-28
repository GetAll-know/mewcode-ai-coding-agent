# Schema 按需加载同模型 A/B 评测

## 实验设计

- 模型：`deepseek-v4-flash`
- 任务：5 类固定 Java 修复任务，运行结束后注入隐藏测试
- A 组：50 个扩展工具 Schema 全量注入
- B 组：50 个扩展工具 Schema 按需加载
- 控制变量：模型、Provider、提示词、任务种子、代码版本、隐藏测试和最大迭代次数
- 调度：按任务交替 A/B 执行顺序，降低时间顺序偏差

## 实验结果

| 组别 | Pass@1 | Schema 字符数 | Token/Task | 端到端 P50 | 端到端 P95 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 全量注入 | 5/5 | 72,422 | 26,432.6 | 38.69s | 73.78s |
| 按需加载 | 5/5 | 6,542 | 17,590.6 | 43.10s | 84.04s |

- Schema 载荷降低 **90.97%**。
- Token/Task 降低 **33.45%**。
- 两组 Pass@1 均为 **5/5**，编译与隐藏测试通过率均为 **100%**。
- 按需加载组本轮 P50 延迟增加 **11.40%**，因此不能据此声称端到端提速。

## 简历表述

构建同模型 A/B 评测 Harness，固定 `deepseek-v4-flash`、提示词与 5 类 Java 修复任务；Schema 按需加载在 Pass@1 保持 **5/5** 的同时，将请求载荷降低 **90.97%**、Token/Task 降低 **33.45%**。

## 复现

```powershell
& .\eval\run-schema-ab-eval.ps1 `
  -JavaExe 'C:\Program Files\Eclipse Adoptium\jdk-21.0.11.10-hotspot\bin\java.exe' `
  -DeferredToolCount 50 `
  -TimeoutSeconds 300
```

原始数据：`eval/ab-runs/20260810-184752/summary.json`
