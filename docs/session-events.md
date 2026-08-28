# SessionEvent format and migration

新会话写入 `.codepilot/sessions/<sessionId>.events.jsonl`。每行是不可变 JSON：

```json
{"format_version":1,"session_id":"demo","seq":0,"time":0,"type":"user/message","ignorable":false,"data":{"content":"hello"}}
```

`seq` 从 0 连续递增。必需字段为 `format_version/session_id/seq/time/type/ignorable/data`。未知必需事件拒绝恢复；未知 `ignorable=true` 事件可跳过；文件尾部半行可截断恢复，中间损坏会报出 seq/行号。

主要事件族：session、turn、step、request、user/assistant、tool、permission、skill、plan、subagent、compaction、usage、retry/error。`request/header` 和 `request/context` 保存重建模型请求所需的消息与工具 Schema；`skill/invoked` 保存精确版本、来源、模式和工具限制。

投影职责：

- `ModelHistoryProjection`：重建模型历史并保持 ToolCall/ToolResult 配对。
- `RequestHeaderProjection`：取得最后有效请求快照。
- `RecoveryProjection`：恢复 Plan、Skill、压缩和动态上下文表面。
- `TranscriptProjection`：只暴露面向用户的对话。
- `TelemetryProjection`：只聚合计数和延迟，不复制秘密正文。

旧 `.jsonl` 通过 `LegacySessionAdapter` 只读导入并标记 `lossy`。lossy 会话可以恢复，但默认不能进入自动 Skill 蒸馏。迁移不长期双写两套事实源；新会话只以 `.events.jsonl` 为权威记录。
