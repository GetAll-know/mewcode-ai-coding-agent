param(
    [Parameter(Mandatory = $true)][string]$Manifest,
    [Parameter(Mandatory = $true)][string]$UnitId,
    [Parameter(Mandatory = $true)][string]$TaskId,
    [Parameter(Mandatory = $true)][ValidateSet('no-skill','pinned-skill','discoverable-skill')][string]$Lane,
    [Parameter(Mandatory = $true)][int]$Round,
    [string]$SkillVersion = '',
    [Parameter(Mandatory = $true)][string]$ResultFile
)

$ErrorActionPreference = 'Stop'
$manifestPath = (Get-Item -LiteralPath $Manifest).FullName
$manifestData = Get-Content -LiteralPath $manifestPath -Raw -Encoding UTF8 | ConvertFrom-Json
$task = @($manifestData.tasks | Where-Object { $_.id -eq $TaskId })
if ($task.Count -ne 1) { throw "Expected exactly one task named $TaskId" }
$task = $task[0]
$repoRoot = Split-Path -Parent $PSScriptRoot
$resultPath = [IO.Path]::GetFullPath($ResultFile)
$unitRoot = Join-Path (Split-Path -Parent $resultPath) ("unit-" + $UnitId)
$workDir = Join-Path $unitRoot 'work'
$tracePath = Join-Path $unitRoot 'trace.jsonl'
$agentResultPath = Join-Path $unitRoot 'agent.json'
$promptPath = Join-Path $unitRoot 'prompt.txt'
$patchPath = Join-Path $unitRoot 'candidate.patch'
$logRoot = Join-Path $unitRoot 'logs'
New-Item -ItemType Directory -Force -Path $unitRoot,$logRoot | Out-Null

function Get-TextSha256([string]$Path) {
    $bytes = [IO.File]::ReadAllBytes($Path)
    $sha = [Security.Cryptography.SHA256]::Create()
    return [Convert]::ToHexString($sha.ComputeHash($bytes)).ToLowerInvariant()
}

function Get-DirectorySha256([string]$Path) {
    $root = [IO.Path]::GetFullPath($Path).TrimEnd('\')
    $incremental = [Security.Cryptography.IncrementalHash]::CreateHash([Security.Cryptography.HashAlgorithmName]::SHA256)
    try {
        $files = Get-ChildItem -LiteralPath $root -Recurse -File | Where-Object {
            -not $_.FullName.StartsWith((Join-Path $root '.git') + '\',[StringComparison]::OrdinalIgnoreCase)
        } | Sort-Object { [IO.Path]::GetRelativePath($root,$_.FullName).Replace('\','/') }
        foreach ($file in $files) {
            $relative = [IO.Path]::GetRelativePath($root,$file.FullName).Replace('\','/')
            $incremental.AppendData([Text.Encoding]::UTF8.GetBytes($relative + "`n"))
            $stream = [IO.File]::OpenRead($file.FullName)
            try {
                $buffer = [byte[]]::new(65536)
                while (($read = $stream.Read($buffer,0,$buffer.Length)) -gt 0) { $incremental.AppendData($buffer,0,$read) }
            } finally { $stream.Dispose() }
            $incremental.AppendData([byte[]](0))
        }
        return [Convert]::ToHexString($incremental.GetHashAndReset()).ToLowerInvariant()
    } finally { $incremental.Dispose() }
}

function Invoke-EvaluationCommand([object[]]$Command, [string]$Name) {
    if ($null -eq $Command -or $Command.Count -eq 0) {
        return [pscustomobject]@{ exit_code = -1; timed_out = $false; elapsed_ms = 0; log_path = '' }
    }
    $executable = [string]$Command[0]
    $arguments = @($Command | Select-Object -Skip 1 | ForEach-Object { [string]$_ })
    $candidate = Join-Path $workDir $executable
    if (Test-Path -LiteralPath $candidate) { $executable = $candidate }
    else { $executable = (Get-Command $executable -ErrorAction Stop).Source }
    $stdout = Join-Path $logRoot ($Name + '-stdout.log')
    $stderr = Join-Path $logRoot ($Name + '-stderr.log')
    $started = Get-Date
    $process = Start-Process -FilePath $executable -ArgumentList $arguments -WorkingDirectory $workDir `
        -RedirectStandardOutput $stdout -RedirectStandardError $stderr -WindowStyle Hidden -PassThru
    $timeoutSeconds = [int]$manifestData.timeout_seconds
    $timedOut = -not $process.WaitForExit($timeoutSeconds * 1000)
    if ($timedOut) {
        $process.Kill($true)
        $process.WaitForExit()
    }
    $process.Refresh()
    return [pscustomobject]@{
        exit_code = $(if ($timedOut) { -1 } else { [int]$process.ExitCode })
        timed_out = $timedOut
        elapsed_ms = [int]((Get-Date) - $started).TotalMilliseconds
        log_path = $stdout
        error_log_path = $stderr
    }
}

# Only a pre-frozen baseline snapshot is copied into the Agent-visible directory.
$snapshotPath = (Get-Item -LiteralPath ([string]$task.snapshot_path)).FullName
if (-not (Test-Path -LiteralPath $snapshotPath -PathType Container)) { throw "Missing snapshot: $snapshotPath" }
if ((Get-DirectorySha256 $snapshotPath) -ne [string]$task.snapshot_sha256) { throw 'Frozen repository snapshot hash mismatch' }
Copy-Item -LiteralPath $snapshotPath -Destination $workDir -Recurse
if (Test-Path -LiteralPath (Join-Path $workDir '.git')) {
    $resolvedGit = (Resolve-Path -LiteralPath (Join-Path $workDir '.git')).Path
    $resolvedWork = (Resolve-Path -LiteralPath $workDir).Path
    if (-not $resolvedGit.StartsWith($resolvedWork + '\',[StringComparison]::OrdinalIgnoreCase)) { throw 'Unsafe Git metadata path' }
    Remove-Item -LiteralPath $resolvedGit -Recurse -Force
}

$skillName = ''
if ($Lane -ne 'no-skill') {
    $skill = @($manifestData.skills | Where-Object { $_.version -eq $SkillVersion -and $_.approved -eq $true })
    if ($skill.Count -ne 1) { throw "Frozen Skill version is missing or unapproved: $SkillVersion" }
    $skill = $skill[0]
    $skillName = [string]$skill.name
    $sourceSkill = (Get-Item -LiteralPath ([string]$skill.source_directory)).FullName
    $sourceMarkdown = Join-Path $sourceSkill 'SKILL.md'
    if ((Get-TextSha256 $sourceMarkdown) -ne [string]$skill.content_sha256) { throw 'Frozen Skill content hash mismatch' }
    $skillTarget = Join-Path $workDir ('.codepilot\skills\' + $skillName)
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $skillTarget) | Out-Null
    Copy-Item -LiteralPath $sourceSkill -Destination $skillTarget -Recurse
}

& git -C $workDir init | Out-Null
& git -C $workDir config user.email 'benchmark@example.com'
& git -C $workDir config user.name 'CodePilot Skill Evaluation'
& git -C $workDir add .
& git -C $workDir commit -m 'frozen baseline snapshot' | Out-Null

$issueText = if ($task.issue_description_path) {
    Get-Content -LiteralPath ([string]$task.issue_description_path) -Raw -Encoding UTF8
} else { [string]$task.issue_description }
[IO.File]::WriteAllText($promptPath, $issueText, [Text.UTF8Encoding]::new($false))

$javaExe = (Get-Item -LiteralPath ([string]$manifestData.java_exe)).FullName
$jarPath = (Get-Item -LiteralPath ([string]$manifestData.agent_jar)).FullName
$configPath = (Get-Item -LiteralPath ([string]$manifestData.config_path)).FullName
$agentStarted = Get-Date
Push-Location $workDir
try {
    $agentArgs = @('-cp',$jarPath,'com.codepilot.eval.HeadlessAgentRunner','--config',$configPath,
        '--prompt-file',$promptPath,'--result-file',$agentResultPath,'--trace-file',$tracePath,
        '--timeout-seconds',[string]$manifestData.timeout_seconds,'--max-iterations',[string]$manifestData.max_iterations,
        '--lane',$Lane)
    if ($Lane -ne 'no-skill') { $agentArgs += @('--skill-name',$skillName,'--skill-version',$SkillVersion) }
    & $javaExe @agentArgs
    $agentExit = $LASTEXITCODE
} finally { Pop-Location }
$agentWallMs = [int]((Get-Date) - $agentStarted).TotalMilliseconds

$diff = (& git -C $workDir diff --binary -- .) -join "`n"
[IO.File]::WriteAllText($patchPath, $diff, [Text.UTF8Encoding]::new($false))
$patchApplied = -not [string]::IsNullOrWhiteSpace($diff)

# Leak audit is performed before the hidden test path is ever introduced.
$leaks = @()
if (Test-Path -LiteralPath $tracePath) {
    Get-Content -LiteralPath $tracePath -Encoding UTF8 | ForEach-Object {
        $event = $_ | ConvertFrom-Json
        if ($event.type -eq 'ToolUseEvent') {
            $serialized = $event.args | ConvertTo-Json -Compress -Depth 20
            if ($serialized -match '(?i)(fix\.patch|test\.patch|official[-_ ]fix|dataset\.jsonl|multi_swe_bench|\bcurl\b|\bwget\b|git\s+(fetch|pull|remote))') {
                $leaks += $serialized
            }
        }
    }
}

# Hidden tests are injected only after the Agent process has terminated.
$testPatch = (Get-Item -LiteralPath ([string]$task.hidden_test_patch_path)).FullName
if ((Get-TextSha256 $testPatch) -ne [string]$task.test_patch_sha256) { throw 'Hidden test patch hash mismatch' }
& git -C $workDir apply --whitespace=nowarn $testPatch
$testPatchExit = $LASTEXITCODE

$build = if ($testPatchExit -eq 0) { Invoke-EvaluationCommand @($task.build_command) 'build' } else { $null }
$target = if ($build -and $build.exit_code -eq 0) { Invoke-EvaluationCommand @($task.target_test_command) 'target' } else { $null }
$regression = if ($target -and $target.exit_code -eq 0) { Invoke-EvaluationCommand @($task.regression_command) 'regression' } else { $null }
$agent = if (Test-Path -LiteralPath $agentResultPath) { Get-Content $agentResultPath -Raw -Encoding UTF8 | ConvertFrom-Json } else { $null }

$result = [ordered]@{
    patch_applied = $patchApplied
    compiled = [bool]($build -and $build.exit_code -eq 0)
    target_tests_passed = [bool]($target -and $target.exit_code -eq 0)
    regression_tests_passed = [bool]($regression -and $regression.exit_code -eq 0)
    leak_detected = $leaks.Count -gt 0
    prohibited_access_events = $leaks.Count
    agent_exit_code = $agentExit
    timed_out = [bool]($agent -and $agent.timed_out)
    input_tokens = $(if ($agent) { [long]$agent.input_tokens } else { 0 })
    output_tokens = $(if ($agent) { [long]$agent.output_tokens } else { 0 })
    cache_read_tokens = 0
    cache_write_tokens = 0
    agent_elapsed_ms = $(if ($agent) { [long]$agent.elapsed_ms } else { $agentWallMs })
    end_to_end_elapsed_ms = $agentWallMs + $(if ($build) {$build.elapsed_ms}else{0}) + $(if ($target) {$target.elapsed_ms}else{0}) + $(if ($regression) {$regression.elapsed_ms}else{0})
    turns = $(if ($agent) { [int]$agent.turns } else { 0 })
    tool_calls = $(if ($agent) { [int]$agent.tool_calls } else { 0 })
    tool_errors = $(if ($agent) { [int]$agent.tool_errors } else { 0 })
    skill_discovered = [bool]($agent -and $agent.skill_discovered)
    skill_selected = [bool]($agent -and $agent.skill_selected)
    skill_invoked = [bool]($agent -and $agent.skill_invoked)
    skill_name = $(if ($agent) { [string]$agent.skill_name } else { '' })
    skill_version = $(if ($agent) { [string]$agent.skill_version } else { '' })
    patch_path = $patchPath
    trace_path = $tracePath
    agent_result_path = $agentResultPath
    build_log_path = $(if ($build) {$build.log_path}else{''})
    target_test_log_path = $(if ($target) {$target.log_path}else{''})
    regression_log_path = $(if ($regression) {$regression.log_path}else{''})
}
New-Item -ItemType Directory -Force -Path (Split-Path -Parent $resultPath) | Out-Null
$temporaryResult = $resultPath + '.tmp-' + [guid]::NewGuid().ToString('N')
[IO.File]::WriteAllText($temporaryResult, ($result | ConvertTo-Json -Depth 20), [Text.UTF8Encoding]::new($false))
Move-Item -LiteralPath $temporaryResult -Destination $resultPath -Force
