# Security boundaries

## Plugins

CodePilot only discovers built-in plugins and Java `ServiceLoader` providers already present on the trusted application classpath. It does not download or execute remote plugins. Adding a JAR to the process classpath is an administrator-level trust decision.

运行时动态管理只接受宿主显式传入的受信插件实例；不接受网络地址、任意 JAR 路径或未知类名。
动态能力必须使用宿主类加载器可见的稳定接口，权限、会话事实源和数据治理能力默认不可由普通插件替换。
热挂载和热摘除只管理实例、服务注册和资源生命周期，不承诺卸载已加载的 Java 类。摘除时通过能力
租约静默；长调用可由插件声明的取消策略接收有界取消通知，取消失败会保留低敏诊断并阻止无条件复用。

## Generated Skills

Generated Skill files are treated as reviewable data. `allowed_tools` is restricted to tools both observed in source events and allowed by the active Profile. Generated `scripts/` are persisted but never executed by synthesis, versioning, review, or installation. Runtime execution still goes through `SkillExecutor` and `ToolRuntime` permission checks.

插件工具贡献必须声明 READ/WRITE/COMMAND 类别。实际类别先受插件声明约束，再受宿主、用户与项目权限上限交集约束；插件不能通过声明或注册扩大上层权限。成功注册的调用仍逐次经过路径、命令、规则和用户批准检查。

## Hooks

Hook configuration is high-trust local configuration. `HookEngine` command actions invoke `bash -c` directly; therefore untrusted repository content must not be copied into hook commands. For tool hooks, `ToolRuntime` evaluates the permission interceptor before the hook interceptor, so a denied tool does not reach the hook. Session/turn hooks are lifecycle actions and do not pass through tool permission checks. Operators must review hook configuration separately, keep Plan/Review Profiles restrictive, and avoid secrets in command text because child-process arguments may be observable by the operating system.

## Evolution data

Canonical events are redacted before atomization or optional LLM judging. Version and installation paths are normalized and contained under configured roots. Version content is addressed by SHA-256, committed directories are verified before reuse, manifests use replace-safe writes, and failed installation attempts restore the previous active directory when possible.
