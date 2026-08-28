# CodePilot Java Performance Benchmark

## Environment

- Generated: 2026-08-18T05:41:28.082218700Z
- Java: 21.0.7
- OS: Windows 11 10.0
- Logical processors: 12

## Results

| Area | Scenario | Result |
| --- | --- | --- |
| MCP Schema on-demand loading | 2 resident tools + 50 deferred tools | 69,706 -> 863 chars, 98.76% reduction |
| Tool-result budget | 12 x 60,000-char outputs, 30 iterations | 720,000 -> 2,414 model-visible chars, 99.66% reduction, P95 44.68 ms |
| Bounded virtual-thread read parallelism | 20 independent 50 ms I/O-like reads, max concurrency 8 | P50 1237.04 -> 187.06 ms, 6.61x speedup, 84.88% time reduction; observed peak 8 |
| Elastic tool reliability | 8 fast + 2 timeout + 2 failing reads, 12 iterations | 100.0% result completeness, 100.0% outcome accuracy, P95 147.28 ms |
| Normalized stream contract | 3 protocols, 8 event types, 9 scenarios | 9/9 expected outcomes passed (100.0%) |
| Task convergence guard | 20 identical 10 ms tool attempts, 12 iterations | calls 20 -> 2, 90.0% fewer; P50 311.06 -> 31.41 ms |
| Permission safety | 110 deterministic safe/dangerous/path cases | 100.0% dangerous/escape block rate, 0.0% false-denial rate, P95 63.2 us |
| Git Worktree isolation | 8 isolated working trees | 100.0% creation success, 100.0% isolation success, P95 1268.45 ms |

## Interpretation Boundary

These are reproducible Java subsystem benchmarks. They do not claim SWE-bench task resolution rate, production QPS, real-model TTFT, or multi-agent end-to-end coding speedup. Those require a fixed external task set, model version, API availability, repeated runs, and cost accounting.

## Reproduce

```powershell
$env:GRADLE_USER_HOME = Join-Path (Get-Location) '.gradle-user-home'
gradle javaPerformanceBenchmark --no-daemon --console=plain
```
