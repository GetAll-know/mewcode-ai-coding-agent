# CodePilot Team Coordination Benchmark

| Area | Scenario | Result |
| --- | --- | --- |
| Parallel task execution | 8 independent 50 ms tasks, 8 agents | P50 497.84 -> 151.83 ms, 3.28x speedup, 69.5% time reduction |
| Atomic task claim | 8 agents claim 64 tasks | exact-once 100.0%, duplicate claims 0, P95 605.0 ms |
| Dependency readiness | 100 blocked/unblocked scenarios | 100/100 passed, 100.0% accuracy |
| Worktree merge gate | 8 worktrees modify the same path | conflict detected across 8/8 worktrees, parent unchanged: true |

These are local subsystem benchmarks. Simulated 50 ms tasks are not real LLM completion latency, and file-level conflict detection is not semantic conflict resolution.
