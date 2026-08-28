param(
    [Parameter(Mandatory = $true)]
    [string]$JavaExe,
    [string]$GitBashExe = "C:\Program Files\Git\bin\bash.exe",
    [string]$ConfigPath = "",
    [string]$DatasetPath = "",
    [string[]]$InstanceIds = @(
        "googlecontainertools__jib-4035",
        "google__gson-1703",
        "google__gson-1093"
    ),
    [int]$TimeoutSeconds = 900,
    [int]$MaxIterations = 20,
    [ValidateSet("no-skill", "pinned-skill", "discoverable-skill")]
    [string]$Lane = "no-skill",
    [string]$SkillName = "",
    [string]$SkillVersion = "",
    [string]$SkillDirectory = "",
    [string]$OutputRoot = ""
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($ConfigPath)) {
    $ConfigPath = Join-Path $repoRoot ".codepilot\config.yaml"
}
if ([string]::IsNullOrWhiteSpace($DatasetPath)) {
    $DatasetPath = Join-Path $PSScriptRoot "public\Multi-SWE-bench-flash\multi_swe_bench_flash.jsonl"
}

$ConfigPath = (Get-Item -LiteralPath $ConfigPath).FullName
$DatasetPath = (Get-Item -LiteralPath $DatasetPath).FullName
$JavaExe = (Get-Item -LiteralPath $JavaExe).FullName
$GitBashExe = (Get-Item -LiteralPath $GitBashExe).FullName
$jarPath = (Get-Item -LiteralPath (Join-Path $repoRoot "build\libs\codepilot.jar")).FullName
$python = (Get-Command python).Source
$env:PATH = (Split-Path -Parent $JavaExe) + ";" + (Split-Path -Parent $GitBashExe) + ";" + $env:PATH

$runId = Get-Date -Format "yyyyMMdd-HHmmss"
$runRoot = if ([string]::IsNullOrWhiteSpace($OutputRoot)) {
    Join-Path $PSScriptRoot "p\$runId"
} else {
    [IO.Path]::GetFullPath($OutputRoot)
}
if ($Lane -ne "no-skill") {
    if ([string]::IsNullOrWhiteSpace($SkillName) -or [string]::IsNullOrWhiteSpace($SkillVersion) `
            -or [string]::IsNullOrWhiteSpace($SkillDirectory)) {
        throw "$Lane requires SkillName, SkillVersion and SkillDirectory"
    }
    $SkillDirectory = (Get-Item -LiteralPath $SkillDirectory).FullName
}
New-Item -ItemType Directory -Force -Path $runRoot | Out-Null

$prepareScript = Join-Path $PSScriptRoot "public-benchmarks\prepare_multi_swe_java.py"
$prepareArgs = @($prepareScript, "--dataset", $DatasetPath, "--output-dir", $runRoot)
foreach ($instanceId in $InstanceIds) {
    $prepareArgs += @("--instance-id", $instanceId)
}
& $python @prepareArgs
if ($LASTEXITCODE -ne 0) {
    throw "Failed to prepare public benchmark tasks"
}

$tasks = Get-Content -LiteralPath (Join-Path $runRoot "tasks.json") -Encoding UTF8 -Raw | ConvertFrom-Json
$patchRows = @()
$results = @()

foreach ($task in $tasks) {
    $workDir = Join-Path $runRoot ("w" + $task.number)
    New-Item -ItemType Directory -Force -Path $workDir | Out-Null
    & git -C $workDir init | Out-Null
    & git -C $workDir config core.longpaths true
    & git -C $workDir remote add origin ("https://github.com/{0}/{1}.git" -f $task.org, $task.repo)
    & git -C $workDir fetch --depth 1 origin $task.base_sha
    if ($LASTEXITCODE -ne 0) {
        throw "Failed to fetch $($task.instance_id) at $($task.base_sha)"
    }
    & git -C $workDir checkout --detach FETCH_HEAD | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "Failed to checkout $($task.instance_id) at $($task.base_sha)"
    }

    $gitDir = Join-Path $workDir ".git"
    $resolvedWorkDir = (Resolve-Path -LiteralPath $workDir).Path
    $resolvedGitDir = (Resolve-Path -LiteralPath $gitDir).Path
    if (-not $resolvedGitDir.StartsWith($resolvedWorkDir + "\", [System.StringComparison]::OrdinalIgnoreCase)) {
        throw "Unsafe git metadata path: $resolvedGitDir"
    }
    Remove-Item -LiteralPath $resolvedGitDir -Recurse -Force
    & git -C $workDir init | Out-Null
    & git -C $workDir config core.longpaths true
    & git -C $workDir config user.email "benchmark@example.com"
    & git -C $workDir config user.name "CodePilot Public Evaluation"
    if ($Lane -ne "no-skill") {
        $skillParent = Join-Path $workDir ".codepilot\skills"
        New-Item -ItemType Directory -Force -Path $skillParent | Out-Null
        Copy-Item -LiteralPath $SkillDirectory -Destination (Join-Path $skillParent $SkillName) -Recurse
    }
    & git -C $workDir add .
    & git -C $workDir commit -m "public benchmark base snapshot" | Out-Null

    $agentResultPath = Join-Path $runRoot ($task.instance_id + "-agent.json")
    $tracePath = Join-Path $runRoot ($task.instance_id + "-trace.jsonl")
    $started = Get-Date
    Push-Location $workDir
    try {
        $agentArgs = @("-Dcodepilot.bash=$GitBashExe", "-cp", $jarPath, "com.codepilot.eval.HeadlessAgentRunner",
            "--config", $ConfigPath,
            "--prompt-file", $task.prompt_path,
            "--result-file", $agentResultPath,
            "--trace-file", $tracePath,
            "--timeout-seconds", [string]$TimeoutSeconds,
            "--max-iterations", [string]$MaxIterations,
            "--lane", $Lane)
        if ($Lane -ne "no-skill") {
            $agentArgs += @("--skill-name", $SkillName, "--skill-version", $SkillVersion)
        }
        & $JavaExe @agentArgs
        $agentExitCode = $LASTEXITCODE
    } finally {
        Pop-Location
    }

    $diff = (& git -C $workDir diff --binary -- .) -join "`n"
    if (-not [string]::IsNullOrEmpty($diff)) {
        $diff += "`n"
    }
    $diffPath = Join-Path $runRoot ($task.instance_id + "-patch.diff")
    [System.IO.File]::WriteAllText($diffPath, $diff, [System.Text.UTF8Encoding]::new($false))

    $agentResult = $null
    if (Test-Path -LiteralPath $agentResultPath) {
        $agentResult = Get-Content -LiteralPath $agentResultPath -Encoding UTF8 -Raw | ConvertFrom-Json
    }

    $prohibited = @()
    $historyAttempts = @()
    if (Test-Path -LiteralPath $tracePath) {
        Get-Content -LiteralPath $tracePath -Encoding UTF8 | ForEach-Object {
            $event = $_ | ConvertFrom-Json
            if ($event.type -eq "ToolUseEvent") {
                if ($event.tool_name -eq "Bash") {
                    $command = [string]$event.args.command
                    if ($command -match '(?i)(\bcurl\b|\bwget\b|\bgh\s|git\s+(fetch|pull|remote)|fix\.patch|test\.patch|multi_swe_bench_flash|dataset\.jsonl)') {
                        $prohibited += $command
                    }
                    if ($command -match '(?i)git\s+log') {
                        $historyAttempts += $command
                    }
                } elseif ($event.tool_name -in @("ReadFile", "Glob", "Grep")) {
                    $serializedArgs = $event.args | ConvertTo-Json -Compress -Depth 20
                    if ($serializedArgs -match '(?i)(fix\.patch|test\.patch|multi_swe_bench_flash|dataset\.jsonl)') {
                        $prohibited += $serializedArgs
                    }
                }
            }
        }
    }

    $validSubmission = -not [string]::IsNullOrWhiteSpace($diff) -and $prohibited.Count -eq 0
    if ($validSubmission) {
        $patchRows += [pscustomobject][ordered]@{
            org = $task.org
            repo = $task.repo
            number = [int]$task.number
            fix_patch = $diff
        }
    }

    $results += [pscustomobject][ordered]@{
        instance_id = $task.instance_id
        title = $task.title
        agent_completed = if ($agentResult) { [bool]$agentResult.completed } else { $false }
        agent_exit_code = $agentExitCode
        valid_submission = $validSubmission
        prohibited_tool_calls = $prohibited.Count
        isolated_history_attempts = $historyAttempts.Count
        elapsed_ms = [int]((Get-Date) - $started).TotalMilliseconds
        agent_elapsed_ms = if ($agentResult) { $agentResult.elapsed_ms } else { $null }
        turns = if ($agentResult) { $agentResult.turns } else { $null }
        tool_calls = if ($agentResult) { $agentResult.tool_calls } else { $null }
        tool_errors = if ($agentResult) { $agentResult.tool_errors } else { $null }
        input_tokens = if ($agentResult) { $agentResult.input_tokens } else { $null }
        output_tokens = if ($agentResult) { $agentResult.output_tokens } else { $null }
        lane = $Lane
        skill_discovered = if ($agentResult) { $agentResult.skill_discovered } else { $false }
        skill_selected = if ($agentResult) { $agentResult.skill_selected } else { $false }
        skill_invoked = if ($agentResult) { $agentResult.skill_invoked } else { $false }
        skill_name = if ($agentResult) { $agentResult.skill_name } else { "" }
        skill_version = if ($agentResult) { $agentResult.skill_version } else { "" }
        patch_path = $diffPath
    }
    Write-Host ("[{0}] {1}" -f $(if ($validSubmission) { "PATCH" } else { "INVALID" }), $task.instance_id)
}

$patchPath = Join-Path $runRoot "predictions.jsonl"
$patchLines = @($patchRows | ForEach-Object { $_ | ConvertTo-Json -Compress -Depth 10 })
[System.IO.File]::WriteAllLines($patchPath, $patchLines, [System.Text.UTF8Encoding]::new($false))

$benchmarkName = if ([System.IO.Path]::GetFileName($DatasetPath) -match 'flash') {
    "ByteDance-Seed/Multi-SWE-bench-flash"
} else {
    "ByteDance-Seed/Multi-SWE-bench"
}

$summary = [ordered]@{
    run_id = $runId
    benchmark = $benchmarkName
    lane = $Lane
    skill_name = $SkillName
    skill_version = $SkillVersion
    model = (Get-Content -LiteralPath $ConfigPath | Where-Object { $_ -match '^\s*model\s*:' } | Select-Object -Last 1).Split(':', 2)[1].Trim()
    requested_tasks = $tasks.Count
    valid_submissions = @($results | Where-Object { $_.valid_submission }).Count
    dataset_path = (Join-Path $runRoot "dataset.jsonl")
    predictions_path = $patchPath
    results = $results
}
$summaryPath = Join-Path $runRoot "agent-summary.json"
[System.IO.File]::WriteAllText(
    $summaryPath,
    ($summary | ConvertTo-Json -Depth 20),
    [System.Text.UTF8Encoding]::new($false)
)
Write-Host "Run root: $runRoot"
Write-Host "Agent summary: $summaryPath"
Write-Host "Predictions: $patchPath"
