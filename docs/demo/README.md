# Reproducible Skill Evolution demo

自动化入口是 `EvolutionReviewActivationE2ETest`：

```powershell
$env:JAVA_HOME='C:\Program Files\Eclipse Adoptium\jdk-21.0.11.10-hotspot'
.\gradlew.bat test --tests com.codepilot.evolution.EvolutionReviewActivationE2ETest
```

预期结果为 `BUILD SUCCESSFUL`。测试真实执行：规范事件 -> 脱敏 Atom -> Candidate -> 证据约束合成 -> 不可变版本 -> 显式审核 -> 原子安装 -> 新 `FileSystemSkillProvider` 加载 -> `SkillExecutor` inline 复用。

本目录的 `sanitized-session.events.jsonl` 和 `installed-skill/SKILL.md` 是无密钥、可审查的最小快照。它们只展示格式；自动化测试使用临时目录，不依赖这些文件。

`session-fixtures/` 额外提供成功、失败、取消和假敏感数据四类离线输入。敏感样本只使用明确无效的测试标记，用于验证递归脱敏和凭据扫描，不得替换为真实凭据。
