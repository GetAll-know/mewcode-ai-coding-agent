param(
    [string[]]$TaskIds = @('01-slugifier'),
    [ValidateSet('sequential', 'team', 'both')]
    [string]$Lane = 'both',
    [int]$TimeoutSeconds = 900,
    [int]$MaxIterations = 24,
    [string]$ApiEnvPath = '',
    [string]$OutputRoot = '',
    [string]$JavaExe = 'C:\Program Files\Eclipse Adoptium\jdk-21.0.11.10-hotspot\bin\java.exe',
    [string]$GitBashExe = 'C:\Program Files\Git\bin\bash.exe',
    [switch]$KeepWorktrees
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($ApiEnvPath)) {
    $ApiEnvPath = Join-Path (Split-Path -Parent (Split-Path -Parent $repoRoot)) 'api.env'
}
$ApiEnvPath = (Get-Item -LiteralPath $ApiEnvPath).FullName
$jarPath = (Get-Item -LiteralPath (Join-Path $repoRoot 'build\libs\codepilot.jar')).FullName
$java = (Get-Item -LiteralPath $JavaExe).FullName
$gitBash = (Get-Item -LiteralPath $GitBashExe).FullName
$git = (Get-Command git).Source

function Read-ApiEnv([string]$Path) {
    $lines = Get-Content -LiteralPath $Path -Encoding UTF8
    $values = [ordered]@{}
    foreach ($line in $lines) {
        if ($line -match '^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(?:"([^"]*)"|''([^'']*)''|([^#\s]+))') {
            $values[$matches[1]] = if ($null -ne $matches[2]) { $matches[2] } elseif ($null -ne $matches[3]) { $matches[3] } else { $matches[4] }
        }
    }
    $raw = $lines -join "`n"
    if ($raw -match '(?s)\{\s*"OPENAI_API_KEY"\s*:\s*"([^"]+)"\s*\}') {
        $values['OPENAI_API_KEY'] = $matches[1]
    }
    foreach ($required in @('model', 'base_url', 'OPENAI_API_KEY')) {
        if ([string]::IsNullOrWhiteSpace([string]$values[$required])) { throw "api.env missing $required" }
    }
    return $values
}

function Write-TemporaryConfig($Api, [string]$Path) {
    $yaml = @"
providers:
  - name: api-env-provider
    protocol: openai
    base_url: "$($Api.base_url)"
    api_key: "$($Api.OPENAI_API_KEY)"
    model: "$($Api.model)"
    thinking: true
    reasoning_effort: "$($Api.model_reasoning_effort)"
permission_mode: bypass
"@
    [IO.File]::WriteAllText($Path, $yaml, [Text.UTF8Encoding]::new($false))
}

function Invoke-Git([string]$Work, [string[]]$GitArgs) {
    & $git -C $Work @GitArgs | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "git failed in ${Work}: $($GitArgs -join ' ')" }
}

function Copy-Task([string]$TaskId, [string]$CaseRoot) {
    $taskRoot = Join-Path $repoRoot ("eval\tasks\$TaskId")
    if (-not (Test-Path -LiteralPath $taskRoot)) { throw "Unknown task: $TaskId" }
    $work = Join-Path $CaseRoot 'work'
    New-Item -ItemType Directory -Force -Path $CaseRoot | Out-Null
    Copy-Item -LiteralPath (Join-Path $taskRoot 'seed') -Destination $work -Recurse
    Invoke-Git $work @('init')
    Invoke-Git $work @('config', 'user.email', 'benchmark@example.com')
    Invoke-Git $work @('config', 'user.name', 'CodePilot Long Task Pilot')
    Invoke-Git $work @('add', '.')
    Invoke-Git $work @('commit', '-m', 'pilot base snapshot')
    return @{ Root = $taskRoot; Work = $work }
}

function New-Prompt([string]$TaskRoot, [string]$Lane, [string]$Path) {
    $issue = Get-Content -LiteralPath (Join-Path $TaskRoot 'prompt.txt') -Raw -Encoding UTF8
    if ($Lane -eq 'team') {
        $text = @"
$issue

This is a long-task architecture pilot. Act as the lead coordinator. First inspect the repository and create a task plan with at least three verifiable stages: diagnosis, implementation, and validation. Use TeamCreate and spawn teammates with the Agent tool for independent research or test-design work when useful. Use TaskCreate/TaskClaim/TaskUpdate to track work and SendMessage to consolidate findings. Keep the final production change in the current worktree, verify it yourself, and run the visible tests before finishing. Do not access any hidden test files.
"@
    } else {
        $text = @"
$issue

This is a long-task architecture pilot. Work as one autonomous Agent. Break the work into diagnosis, implementation, and validation stages, record a concise plan with TaskCreate when useful, inspect the repository, implement the fix, and run visible tests before finishing. Do not access any hidden test files.
"@
    }
    [IO.File]::WriteAllText($Path, $text, [Text.UTF8Encoding]::new($false))
}

function Invoke-Case([string]$TaskId, [string]$CaseRoot, [string]$LaneName, [string]$ConfigPath, [int]$Timeout, [int]$Iterations) {
    $task = Copy-Task $TaskId $CaseRoot
    $promptPath = Join-Path $CaseRoot 'prompt.txt'
    New-Prompt $task.Root $LaneName $promptPath
    $agentResultPath = Join-Path $CaseRoot 'agent.json'
    $tracePath = Join-Path $CaseRoot 'trace.jsonl'
    $started = [Diagnostics.Stopwatch]::StartNew()
    Push-Location $task.Work
    try {
        & $java "-Dcodepilot.bash=$gitBash" '-Dcodepilot.team.maxMembers=2' '-cp' $jarPath 'com.codepilot.eval.HeadlessAgentRunner' `
            '--config' $ConfigPath '--prompt-file' $promptPath '--result-file' $agentResultPath `
            '--trace-file' $tracePath '--timeout-seconds' $Timeout '--max-iterations' $Iterations `
            '--lane' 'no-skill' '--architecture-lane' $LaneName 2>&1 |
            Out-File -LiteralPath (Join-Path $CaseRoot 'agent-console.log') -Encoding utf8
        $agentExit = $LASTEXITCODE
    } finally { Pop-Location }
    $started.Stop()
    $hidden = Join-Path $task.Root 'hidden'
    Copy-Item -LiteralPath $hidden -Destination (Join-Path $task.Work 'hidden') -Recurse
    $out = Join-Path $task.Work 'eval-out'
    New-Item -ItemType Directory -Force -Path $out | Out-Null
    $sources = @(Get-ChildItem -LiteralPath $task.Work -Recurse -Filter '*.java' | Select-Object -ExpandProperty FullName)
    $javac = Join-Path (Split-Path -Parent $java) 'javac.exe'
    & $javac '-encoding' 'UTF-8' '-d' $out @sources 2>&1 | Out-File -LiteralPath (Join-Path $CaseRoot 'compile.log') -Encoding utf8
    $compileExit = $LASTEXITCODE
    $testExit = -1
    if ($compileExit -eq 0) {
        $manifest = Get-Content -LiteralPath (Join-Path $task.Root 'task.json') -Raw -Encoding UTF8 | ConvertFrom-Json
        & $java '-cp' $out $manifest.hidden_test_class 2>&1 | Out-File -LiteralPath (Join-Path $CaseRoot 'hidden-test.log') -Encoding utf8
        $testExit = $LASTEXITCODE
    }
    $agent = if (Test-Path -LiteralPath $agentResultPath) { Get-Content -LiteralPath $agentResultPath -Raw -Encoding UTF8 | ConvertFrom-Json } else { $null }
    [pscustomobject][ordered]@{
        task_id = $TaskId; lane = $LaneName; passed = ($agentExit -eq 0 -and $compileExit -eq 0 -and $testExit -eq 0)
        agent_exit_code = $agentExit; compile_exit_code = $compileExit; hidden_test_exit_code = $testExit
        wall_elapsed_ms = [int]$started.Elapsed.TotalMilliseconds
        agent_elapsed_ms = if ($agent) { $agent.elapsed_ms } else { $null }
        input_tokens = if ($agent) { $agent.input_tokens } else { $null }
        output_tokens = if ($agent) { $agent.output_tokens } else { $null }
        turns = if ($agent) { $agent.turns } else { $null }
        tool_calls = if ($agent) { $agent.tool_calls } else { $null }
        tool_errors = if ($agent) { $agent.tool_errors } else { $null }
        teammates_spawned = if ($agent) { $agent.teammates_spawned } else { $null }
        total_observed_tokens = if ($agent) { $agent.total_observed_tokens } else { $null }
        total_observed_tool_calls = if ($agent) { $agent.total_observed_tool_calls } else { $null }
        case_root = $CaseRoot
    }
}

$api = Read-ApiEnv $ApiEnvPath
$runId = Get-Date -Format 'yyyyMMdd-HHmmss'
$runRoot = if ([string]::IsNullOrWhiteSpace($OutputRoot)) { Join-Path $repoRoot "eval\long-task-runs\$runId" } else { [IO.Path]::GetFullPath($OutputRoot) }
New-Item -ItemType Directory -Force -Path $runRoot | Out-Null
$tempConfig = Join-Path $runRoot '.runtime-config.yaml'
Write-TemporaryConfig $api $tempConfig
$lanes = if ($Lane -eq 'both') { @('sequential', 'team') } else { @($Lane) }
$rows = @()
foreach ($taskId in $TaskIds) {
    foreach ($laneName in $lanes) {
        $caseRoot = Join-Path $runRoot "$laneName-$taskId"
        Write-Host "[$laneName] starting $taskId"
        $rows += Invoke-Case $taskId $caseRoot $laneName $tempConfig $TimeoutSeconds $MaxIterations
        Write-Host "[$laneName] finished $taskId"
    }
}
$summary = [ordered]@{
    run_id = $runId; generated_at = (Get-Date).ToString('o'); model = $api.model; provider = $api.model_provider
    api_env_path = $ApiEnvPath; task_count = $TaskIds.Count; lanes = $lanes
    results = $rows
}
[IO.File]::WriteAllText((Join-Path $runRoot 'summary.json'), ($summary | ConvertTo-Json -Depth 12), [Text.UTF8Encoding]::new($false))
$md = @("# Long-task Agent Pilot", "", "- Model: $($api.model)", "- Tasks: $($TaskIds -join ', ')", "- Lanes: $($lanes -join ', ')", "", '| Lane | Task | Pass | Wall ms | Agent ms | Input | Output | Tools | Errors |', '|---|---|---:|---:|---:|---:|---:|---:|---:|')
foreach ($row in $rows) { $md += "| $($row.lane) | $($row.task_id) | $($row.passed) | $($row.wall_elapsed_ms) | $($row.agent_elapsed_ms) | $($row.input_tokens) | $($row.output_tokens) | $($row.tool_calls) | $($row.tool_errors) |" }
[IO.File]::WriteAllLines((Join-Path $runRoot 'summary.md'), $md, [Text.UTF8Encoding]::new($false))
Remove-Item -LiteralPath $tempConfig -Force
if (-not $KeepWorktrees) { Write-Host "Worktrees retained under $runRoot for audit; remove manually after reviewing evidence." }
Write-Host "Summary: $(Join-Path $runRoot 'summary.md')"
