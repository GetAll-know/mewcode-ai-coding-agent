param(
    [Parameter(Mandatory = $true)]
    [string]$JavaExe,
    [string]$GitBashExe = "C:\Program Files\Git\bin\bash.exe",
    [string]$ConfigPath = "",
    [int]$DeferredToolCount = 50,
    [int]$TimeoutSeconds = 600
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($ConfigPath)) {
    $ConfigPath = Join-Path $repoRoot ".codepilot\config.yaml"
}
$ConfigPath = (Get-Item -LiteralPath $ConfigPath).FullName
$JavaExe = (Get-Item -LiteralPath $JavaExe).FullName
$GitBashExe = (Get-Item -LiteralPath $GitBashExe).FullName
$env:PATH = (Split-Path -Parent $JavaExe) + ";" + (Split-Path -Parent $GitBashExe) + ";" + $env:PATH
$jarPath = Join-Path $repoRoot "build\libs\codepilot.jar"
if (-not (Test-Path -LiteralPath $jarPath)) {
    throw "Missing $jarPath. Build the shadow JAR before running the evaluation."
}

function Get-Percentile([double[]]$Values, [double]$Percentile) {
    $sorted = @($Values | Sort-Object)
    if ($sorted.Count -eq 0) { return 0 }
    $index = [math]::Ceiling($Percentile / 100.0 * $sorted.Count) - 1
    return [double]$sorted[[math]::Max(0, [math]::Min($index, $sorted.Count - 1))]
}

function Get-ProfileSummary([object[]]$Rows, [string]$Profile) {
    $selected = @($Rows | Where-Object { $_.profile -eq $Profile })
    $resolved = @($selected | Where-Object { $_.passed }).Count
    $elapsed = @($selected | ForEach-Object { [double]$_.agent_elapsed_ms })
    $totalTokens = ($selected | Measure-Object -Property total_tokens -Sum).Sum
    return [ordered]@{
        profile = $Profile
        tasks = $selected.Count
        resolved = $resolved
        pass_at_1_percent = [math]::Round(100.0 * $resolved / $selected.Count, 2)
        initial_schema_chars = [int](($selected | Measure-Object -Property initial_schema_chars -Average).Average)
        total_tokens = [int]$totalTokens
        tokens_per_task = [math]::Round($totalTokens / $selected.Count, 2)
        latency_p50_ms = [math]::Round((Get-Percentile $elapsed 50), 2)
        latency_p95_ms = [math]::Round((Get-Percentile $elapsed 95), 2)
        tool_errors = [int](($selected | Measure-Object -Property tool_errors -Sum).Sum)
    }
}

$taskDirs = @(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot "tasks") -Directory | Sort-Object Name)
if ($taskDirs.Count -eq 0) { throw "No evaluation tasks found" }

$runId = Get-Date -Format "yyyyMMdd-HHmmss"
$runRoot = Join-Path $PSScriptRoot "ab-runs\$runId"
New-Item -ItemType Directory -Force -Path $runRoot | Out-Null
$rows = @()
$profiles = @("eager", "on-demand")

for ($taskIndex = 0; $taskIndex -lt $taskDirs.Count; $taskIndex++) {
    $taskDir = $taskDirs[$taskIndex]
    $manifest = Get-Content -LiteralPath (Join-Path $taskDir.FullName "task.json") -Raw | ConvertFrom-Json
    $orderedProfiles = if ($taskIndex % 2 -eq 0) { $profiles } else { @($profiles[1], $profiles[0]) }

    foreach ($profile in $orderedProfiles) {
        $caseRoot = Join-Path $runRoot ($profile + "-" + $manifest.id)
        $workDir = Join-Path $caseRoot "work"
        New-Item -ItemType Directory -Force -Path $caseRoot | Out-Null
        Copy-Item -LiteralPath (Join-Path $taskDir.FullName "seed") -Destination $workDir -Recurse

        & git -C $workDir init | Out-Null
        & git -C $workDir config user.email "benchmark@example.com"
        & git -C $workDir config user.name "CodePilot Evaluation"
        & git -C $workDir add .
        & git -C $workDir commit -m "evaluation seed" | Out-Null

        $agentResultPath = Join-Path $caseRoot "agent.json"
        $tracePath = Join-Path $caseRoot "trace.jsonl"
        $previousErrorPreference = $ErrorActionPreference
        $ErrorActionPreference = "Continue"
        Push-Location $workDir
        try {
            $agentOutput = & $JavaExe "-Dcodepilot.bash=$GitBashExe" -cp $jarPath com.codepilot.eval.HeadlessAgentRunner `
                --config $ConfigPath `
                --prompt-file (Join-Path $taskDir.FullName "prompt.txt") `
                --result-file $agentResultPath `
                --trace-file $tracePath `
                --timeout-seconds $TimeoutSeconds `
                --max-iterations 20 `
                --schema-mode $profile `
                --deferred-tool-count $DeferredToolCount 2>&1
            $agentExitCode = $LASTEXITCODE
        } finally {
            Pop-Location
        }
        [System.IO.File]::WriteAllLines((Join-Path $caseRoot "agent-console.log"), @($agentOutput), [System.Text.UTF8Encoding]::new($false))

        Copy-Item -LiteralPath (Join-Path $taskDir.FullName "hidden") -Destination (Join-Path $workDir "hidden") -Recurse
        $outDir = Join-Path $workDir "eval-out"
        New-Item -ItemType Directory -Force -Path $outDir | Out-Null
        $sources = @(Get-ChildItem -LiteralPath $workDir -Recurse -Filter "*.java" | Select-Object -ExpandProperty FullName)
        $javac = Join-Path (Split-Path -Parent $JavaExe) "javac.exe"
        $compileOutput = & $javac -encoding UTF-8 -d $outDir $sources 2>&1
        $compileExitCode = $LASTEXITCODE
        $testOutput = ""
        $testExitCode = -1
        if ($compileExitCode -eq 0) {
            $testOutput = & $JavaExe -cp $outDir $manifest.hidden_test_class 2>&1
            $testExitCode = $LASTEXITCODE
        }
        $ErrorActionPreference = $previousErrorPreference

        $agentResult = Get-Content -LiteralPath $agentResultPath -Raw | ConvertFrom-Json
        $passed = $agentExitCode -eq 0 -and $compileExitCode -eq 0 -and $testExitCode -eq 0
        $rows += [pscustomobject][ordered]@{
            task_id = $manifest.id
            title = $manifest.title
            profile = $profile
            passed = $passed
            agent_elapsed_ms = [int]$agentResult.elapsed_ms
            input_tokens = [int]$agentResult.input_tokens
            output_tokens = [int]$agentResult.output_tokens
            total_tokens = [int]$agentResult.input_tokens + [int]$agentResult.output_tokens
            turns = [int]$agentResult.turns
            tool_calls = [int]$agentResult.tool_calls
            tool_errors = [int]$agentResult.tool_errors
            initial_schema_chars = [int]$agentResult.initial_schema_chars
            agent_exit_code = $agentExitCode
            compile_exit_code = $compileExitCode
            hidden_test_exit_code = $testExitCode
        }
        Write-Host ("[{0}] {1} {2}" -f $(if ($passed) { "PASS" } else { "FAIL" }), $profile, $manifest.id)
    }
}

$eager = Get-ProfileSummary $rows "eager"
$optimized = Get-ProfileSummary $rows "on-demand"
$schemaReduction = 100.0 * (1.0 - $optimized.initial_schema_chars / $eager.initial_schema_chars)
$tokenReduction = 100.0 * (1.0 - $optimized.tokens_per_task / $eager.tokens_per_task)
$p50Reduction = 100.0 * (1.0 - $optimized.latency_p50_ms / $eager.latency_p50_ms)

$summary = [ordered]@{
    run_id = $runId
    generated_at = (Get-Date).ToString("o")
    model = $rows[0] | ForEach-Object { (Get-Content -LiteralPath $ConfigPath | Where-Object { $_ -match '^\s*model\s*:' } | Select-Object -Last 1).Split(':', 2)[1].Trim() }
    task_set = "5 deterministic Java repair tasks with post-run hidden tests"
    deferred_tools = $DeferredToolCount
    controlled_variables = @("model", "provider", "prompt", "task seed", "hidden tests", "agent code", "max iterations")
    eager = $eager
    on_demand = $optimized
    improvements = [ordered]@{
        schema_payload_reduction_percent = [math]::Round($schemaReduction, 2)
        tokens_per_task_reduction_percent = [math]::Round($tokenReduction, 2)
        latency_p50_reduction_percent = [math]::Round($p50Reduction, 2)
    }
    results = $rows
}

$jsonPath = Join-Path $runRoot "summary.json"
$markdownPath = Join-Path $runRoot "summary.md"
[System.IO.File]::WriteAllText($jsonPath, ($summary | ConvertTo-Json -Depth 10), [System.Text.UTF8Encoding]::new($false))
$markdown = @"
# Schema On-Demand Loading A/B Evaluation

- Model: $($summary.model)
- Tasks: $($taskDirs.Count) paired Java repair tasks
- Control: same provider, prompts, task seeds, hidden tests, code, and iteration limit

| Profile | Pass@1 | Schema chars | Tokens/task | P50 | P95 |
| --- | ---: | ---: | ---: | ---: | ---: |
| Eager | $($eager.resolved)/$($eager.tasks) | $($eager.initial_schema_chars) | $($eager.tokens_per_task) | $($eager.latency_p50_ms) ms | $($eager.latency_p95_ms) ms |
| On-demand | $($optimized.resolved)/$($optimized.tasks) | $($optimized.initial_schema_chars) | $($optimized.tokens_per_task) | $($optimized.latency_p50_ms) ms | $($optimized.latency_p95_ms) ms |

- Schema payload reduction: $([math]::Round($schemaReduction, 2))%
- Tokens/task reduction: $([math]::Round($tokenReduction, 2))%
- P50 latency reduction: $([math]::Round($p50Reduction, 2))%

The experiment isolates schema loading only. It does not attribute untriggered context compaction or multi-agent behavior to these results.
"@
[System.IO.File]::WriteAllText($markdownPath, $markdown, [System.Text.UTF8Encoding]::new($false))
Write-Host "Summary: $markdownPath"
Write-Host "JSON: $jsonPath"
