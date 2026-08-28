param(
    [Parameter(Mandatory = $true)]
    [string]$DatasetPath,
    [Parameter(Mandatory = $true)]
    [string]$PredictionsPath,
    [string]$JavaHome = "C:\Program Files\Microsoft\jdk-11.0.31.11-hotspot",
    [string]$MavenHome = "",
    [int]$TimeoutMinutes = 30
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
$DatasetPath = (Get-Item -LiteralPath $DatasetPath).FullName
$PredictionsPath = (Get-Item -LiteralPath $PredictionsPath).FullName
$JavaHome = (Get-Item -LiteralPath $JavaHome).FullName
$python = (Get-Command python).Source

$runId = Get-Date -Format "yyyyMMdd-HHmmss"
$runRoot = Join-Path $PSScriptRoot "v\$runId"
New-Item -ItemType Directory -Force -Path $runRoot | Out-Null
$materializeScript = Join-Path $PSScriptRoot "public-benchmarks\materialize_multi_swe_eval.py"
& $python $materializeScript --dataset $DatasetPath --predictions $PredictionsPath --output-dir $runRoot
if ($LASTEXITCODE -ne 0) {
    throw "Failed to materialize official tests"
}

$env:JAVA_HOME = $JavaHome
$env:PATH = (Join-Path $JavaHome "bin") + ";" + $env:PATH
$javaVersion = (& (Join-Path $JavaHome "bin\java.exe") -version 2>&1 | Select-Object -First 1).ToString()
if (-not [string]::IsNullOrWhiteSpace($MavenHome)) {
    $MavenHome = (Get-Item -LiteralPath $MavenHome).FullName
    $env:PATH = (Join-Path $MavenHome "bin") + ";" + $env:PATH
}
$cacheRoot = Join-Path $PSScriptRoot "cache"
$env:GRADLE_USER_HOME = Join-Path $cacheRoot "gradle"
$mavenRepository = Join-Path $cacheRoot "m2"
New-Item -ItemType Directory -Force -Path $env:GRADLE_USER_HOME, $mavenRepository | Out-Null
$tasks = Get-Content -LiteralPath (Join-Path $runRoot "evaluation-tasks.json") -Encoding UTF8 -Raw | ConvertFrom-Json
$results = @()

foreach ($task in $tasks) {
    $workDir = Join-Path $runRoot ("w" + $task.number)
    New-Item -ItemType Directory -Force -Path $workDir | Out-Null
    & git -C $workDir init | Out-Null
    & git -C $workDir config core.longpaths true
    & git -C $workDir remote add origin ("https://github.com/{0}/{1}.git" -f $task.org, $task.repo)
    & git -C $workDir fetch --depth 1 origin $task.base_sha
    if ($LASTEXITCODE -ne 0) {
        throw "Failed to fetch $($task.instance_id)"
    }
    & git -C $workDir checkout --detach FETCH_HEAD | Out-Null
    if ($LASTEXITCODE -ne 0) {
        throw "Failed to checkout $($task.instance_id)"
    }

    $testApplyOutput = & git -C $workDir apply --whitespace=nowarn $task.test_patch_path 2>&1
    $testApplyExitCode = $LASTEXITCODE
    $fixApplyOutput = @()
    $fixApplyExitCode = -1
    if ($testApplyExitCode -eq 0) {
        $fixApplyOutput = & git -C $workDir apply --whitespace=nowarn $task.fix_patch_path 2>&1
        $fixApplyExitCode = $LASTEXITCODE
    }

    $testExitCode = -1
    $timedOut = $false
    $elapsedMs = 0
    $logPath = Join-Path $runRoot ($task.instance_id + "-test.log")
    if ($testApplyExitCode -eq 0 -and $fixApplyExitCode -eq 0) {
        if ($task.repo -eq "gson" -and [int]$task.number -eq 1093) {
            $runtimeOptions = "-Dfile.encoding=UTF-8 -Duser.timezone=UTC -Duser.language=en -Duser.country=US -Djava.locale.providers=COMPAT"
        } else {
            $runtimeOptions = "-Dfile.encoding=UTF-8 -Duser.timezone=Asia/Shanghai"
        }
        $env:JAVA_TOOL_OPTIONS = $runtimeOptions
        $env:MAVEN_OPTS = "-Dmaven.repo.local=$mavenRepository $runtimeOptions"
        $command = [string]$task.test_command[0]
        $arguments = @($task.test_command | Select-Object -Skip 1)
        $commandPath = Join-Path $workDir $command
        if (-not (Test-Path -LiteralPath $commandPath)) {
            $commandPath = (Get-Command $command -ErrorAction Stop).Source
        }
        $stdoutPath = Join-Path $runRoot ($task.instance_id + "-stdout.log")
        $stderrPath = Join-Path $runRoot ($task.instance_id + "-stderr.log")
        $started = Get-Date
        $process = Start-Process -FilePath $commandPath `
            -ArgumentList $arguments `
            -WorkingDirectory $workDir `
            -RedirectStandardOutput $stdoutPath `
            -RedirectStandardError $stderrPath `
            -WindowStyle Hidden `
            -PassThru
        if (-not $process.WaitForExit($TimeoutMinutes * 60 * 1000)) {
            $timedOut = $true
            $process.Kill()
            $process.WaitForExit()
        }
        $process.WaitForExit()
        $process.Refresh()
        $elapsedMs = [int]((Get-Date) - $started).TotalMilliseconds
        $combined = @()
        if (Test-Path -LiteralPath $stdoutPath) {
            $combined += Get-Content -LiteralPath $stdoutPath -Encoding UTF8
        }
        if (Test-Path -LiteralPath $stderrPath) {
            $combined += Get-Content -LiteralPath $stderrPath -Encoding UTF8
        }
        if ($timedOut) {
            $testExitCode = -1
        } elseif ($null -ne $process.ExitCode) {
            $testExitCode = [int]$process.ExitCode
        } elseif (($combined -join "`n") -match '(?m)^\[INFO\] BUILD SUCCESS\s*$|(?m)^BUILD SUCCESSFUL') {
            $testExitCode = 0
        } else {
            $testExitCode = 1
        }
        [System.IO.File]::WriteAllLines($logPath, @($combined), [System.Text.UTF8Encoding]::new($false))
    }

    $passed = $testApplyExitCode -eq 0 -and $fixApplyExitCode -eq 0 -and $testExitCode -eq 0
    $results += [pscustomobject][ordered]@{
        instance_id = $task.instance_id
        passed = $passed
        test_patch_apply_exit_code = $testApplyExitCode
        fix_patch_apply_exit_code = $fixApplyExitCode
        test_exit_code = $testExitCode
        timed_out = $timedOut
        elapsed_ms = $elapsedMs
        log_path = $logPath
        test_patch_apply_output = [string]::Join("`n", @($testApplyOutput))
        fix_patch_apply_output = [string]::Join("`n", @($fixApplyOutput))
    }
    Write-Host ("[{0}] {1}" -f $(if ($passed) { "PASS" } else { "FAIL" }), $task.instance_id)
}

$summary = [ordered]@{
    run_id = $runId
    evaluator = "Multi-SWE-bench official test_patch with repository full test command"
    environment = "Windows local fallback using official test_patch and repository full test command after Docker Desktop infrastructure failure"
    java_home = $JavaHome
    java_version = $javaVersion
    maven_home = $MavenHome
    tasks = $results.Count
    resolved = @($results | Where-Object { $_.passed }).Count
    results = $results
}
$summaryPath = Join-Path $runRoot "local-evaluation-summary.json"
[System.IO.File]::WriteAllText(
    $summaryPath,
    ($summary | ConvertTo-Json -Depth 20),
    [System.Text.UTF8Encoding]::new($false)
)
Write-Host "Summary: $summaryPath"
