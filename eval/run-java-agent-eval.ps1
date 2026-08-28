param(
    [Parameter(Mandatory = $true)]
    [string]$JavaExe,
    [string]$GitBashExe = "C:\Program Files\Git\bin\bash.exe",
    [string]$ConfigPath = "",
    [int]$TaskLimit = 0,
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

$taskDirs = @(Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot "tasks") -Directory | Sort-Object Name)
if ($TaskLimit -gt 0) {
    $taskDirs = @($taskDirs | Select-Object -First $TaskLimit)
}
if ($taskDirs.Count -eq 0) {
    throw "No evaluation tasks found"
}

$runId = Get-Date -Format "yyyyMMdd-HHmmss"
$runRoot = Join-Path $PSScriptRoot "runs\$runId"
New-Item -ItemType Directory -Force -Path $runRoot | Out-Null
$results = @()

foreach ($taskDir in $taskDirs) {
    $manifestPath = Join-Path $taskDir.FullName "task.json"
    $manifest = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
    $workDir = Join-Path $runRoot ("work-" + $manifest.id)
    Copy-Item -LiteralPath (Join-Path $taskDir.FullName "seed") -Destination $workDir -Recurse

    & git -C $workDir init | Out-Null
    & git -C $workDir config user.email "benchmark@example.com"
    & git -C $workDir config user.name "CodePilot Evaluation"
    & git -C $workDir add .
    & git -C $workDir commit -m "evaluation seed" | Out-Null

    $promptPath = Join-Path $taskDir.FullName "prompt.txt"
    $agentResultPath = Join-Path $runRoot ($manifest.id + "-agent.json")
    $tracePath = Join-Path $runRoot ($manifest.id + "-trace.jsonl")
    $started = Get-Date
    Push-Location $workDir
    try {
        & $JavaExe "-Dcodepilot.bash=$GitBashExe" -cp $jarPath com.codepilot.eval.HeadlessAgentRunner `
            --config $ConfigPath `
            --prompt-file $promptPath `
            --result-file $agentResultPath `
            --trace-file $tracePath `
            --timeout-seconds $TimeoutSeconds `
            --max-iterations 20
        $agentExitCode = $LASTEXITCODE
    } finally {
        Pop-Location
    }

    $hiddenSource = Join-Path $taskDir.FullName "hidden"
    Copy-Item -LiteralPath $hiddenSource -Destination (Join-Path $workDir "hidden") -Recurse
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

    $agentResult = $null
    if (Test-Path -LiteralPath $agentResultPath) {
        $agentResult = Get-Content -LiteralPath $agentResultPath -Raw | ConvertFrom-Json
    }
    $diffPath = Join-Path $runRoot ($manifest.id + "-patch.diff")
    $diff = & git -C $workDir diff -- . ":(exclude)hidden" ":(exclude)eval-out"
    [System.IO.File]::WriteAllLines($diffPath, @($diff), [System.Text.UTF8Encoding]::new($false))

    $passed = $agentExitCode -eq 0 -and $compileExitCode -eq 0 -and $testExitCode -eq 0
    $result = [ordered]@{
        id = $manifest.id
        title = $manifest.title
        passed = $passed
        agent_exit_code = $agentExitCode
        compile_exit_code = $compileExitCode
        hidden_test_exit_code = $testExitCode
        elapsed_ms = [int]((Get-Date) - $started).TotalMilliseconds
        agent_elapsed_ms = if ($agentResult) { $agentResult.elapsed_ms } else { $null }
        turns = if ($agentResult) { $agentResult.turns } else { $null }
        tool_calls = if ($agentResult) { $agentResult.tool_calls } else { $null }
        tool_errors = if ($agentResult) { $agentResult.tool_errors } else { $null }
        input_tokens = if ($agentResult) { $agentResult.input_tokens } else { $null }
        output_tokens = if ($agentResult) { $agentResult.output_tokens } else { $null }
        compile_output = [string]::Join("`n", @($compileOutput))
        hidden_test_output = [string]::Join("`n", @($testOutput))
    }
    $results += [pscustomobject]$result
    Write-Host ("[{0}] {1} - {2}" -f $(if ($passed) { "PASS" } else { "FAIL" }), $manifest.id, $manifest.title)
}

$passedCount = @($results | Where-Object { $_.passed }).Count
$totalInput = ($results | Measure-Object -Property input_tokens -Sum).Sum
$totalOutput = ($results | Measure-Object -Property output_tokens -Sum).Sum
$summary = [ordered]@{
    run_id = $runId
    model = (Get-Content -LiteralPath $ConfigPath | Where-Object { $_ -match '^\s*model\s*:' } | Select-Object -Last 1).Split(':', 2)[1].Trim()
    tasks = $results.Count
    resolved = $passedCount
    resolution_rate_percent = [math]::Round(100.0 * $passedCount / $results.Count, 2)
    input_tokens = $totalInput
    output_tokens = $totalOutput
    results = $results
}
$summaryJson = Join-Path $runRoot "summary.json"
$summaryMarkdown = Join-Path $runRoot "summary.md"
$summary | ConvertTo-Json -Depth 10 | Set-Content -LiteralPath $summaryJson -Encoding UTF8

$rows = $results | ForEach-Object {
    "| $($_.id) | $($_.title) | $(if ($_.passed) { 'PASS' } else { 'FAIL' }) | $($_.agent_elapsed_ms) | $($_.turns) | $($_.tool_calls) | $($_.input_tokens) | $($_.output_tokens) |"
}
$markdown = @"
# CodePilot Java Real-Task Evaluation

- Run: $runId
- Model: $($summary.model)
- Resolved: $passedCount / $($results.Count)
- Resolution rate: $($summary.resolution_rate_percent)%
- Input tokens: $totalInput
- Output tokens: $totalOutput

| Task | Title | Result | Agent ms | Turns | Tool calls | Input tokens | Output tokens |
| --- | --- | --- | ---: | ---: | ---: | ---: | ---: |
$($rows -join "`n")
"@
[System.IO.File]::WriteAllText($summaryMarkdown, $markdown, [System.Text.UTF8Encoding]::new($false))
Write-Host "Summary: $summaryMarkdown"
Write-Host "JSON: $summaryJson"
