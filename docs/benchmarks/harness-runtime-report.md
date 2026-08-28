# Harness runtime performance benchmark

- Generated: 2026-08-18T05:42:47.556906700Z
- Java: 21.0.7
- OS: Windows 11 10.0
- Logical processors: 12

| Area | Sample | Result |
| --- | --- | --- |
| Plugin cold mount+close | 100 iterations | p50 0.280 ms, p95 0.586 ms |
| SessionEvent append | 5,000 events | 4957 events/s, 1,127,780 bytes |
| Full ModelHistory projection | 2,000 events | 30.169 ms |
| Incremental Telemetry projection | 2,000 events | 65.614 ms |
| ToolRuntime overhead | 20,000 no-op calls | direct 0.194 us/call, pipeline 14.681 us/call, overhead 14.487 us/call |
| Ordinary session migration | 50 sessions per lane | direct p50 4.221 ms, plugin p50 4.270 ms, change +1.17% |
| Evolution disabled overhead | 50 sessions per lane | session-only p50 4.270 ms, disabled-coordinator p50 4.878 ms, change +14.24%; job files 0, worker-thread delta 0 |
| Ordinary session allocation | 50 sessions per lane | direct 40,327 bytes/session, plugin 48,675 bytes/session, change +20.70% |
| Evolution disabled allocation | 50 sessions per lane | session-only 48,675 bytes/session, disabled-coordinator 50,679 bytes/session, change +4.12% |

Acceptance budgets: ordinary-session p50 <= +10%, migrated allocation <= +20%,
disabled-Evolution p50/allocation <= +5%, and zero job files/Worker threads while disabled.
Decision: not accepted - budget exceeded.

Results are local microbenchmarks, not production capacity. Timing includes JVM/runtime noise and uses fake in-process components with no network or model calls.
