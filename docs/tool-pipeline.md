# Tool Pipeline extension guide

所有模型发起的工具调用都进入 `ToolRuntime`，Skill、SubAgent、MCP 和普通工具共享同一权限入口。Schema 可见性和执行查找都基于同一个 resolved `ToolDefinition`，因此隐藏工具不能靠直接名称调用绕过。

阶段固定为：

```text
parse/validate once
 -> PreToolInterceptor
 -> monotonic guard
 -> AroundToolInterceptor chain
 -> Tool body
 -> PostToolInterceptor (success and failure)
 -> ToolResultFinalizer
 -> ToolResultObserver / durable event
```

扩展点：

- Pre：参数策略、Hook、Permission；后续策略不能把 DENY 改回 ALLOW。
- Around：timeout、父 CancellationToken、retry、trace 和 metrics；不能替换或切断父取消信号。
- Post：成功与异常的统一审计/转换。
- Finalizer：模型可见截断；不要与跨结果预算 `ToolResultBudget` 混淆。
- Observer：接收 immutable 最终结果并持久化。

READ 默认有界并发，WRITE/COMMAND 默认串行；输出仍按模型调用顺序排列。每个调用必须且只能产生一个 typed result：SUCCESS、ERROR、DENIED、TIMEOUT 或 CANCELLED。新增扩展至少测试正常、异常、拒绝、ASK 无交互、超时、取消、顺序和 finalizer/observer 次序。
