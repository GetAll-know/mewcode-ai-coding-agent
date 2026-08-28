param(
    [string[]]$InstanceIds = @('googlecontainertools__jib-4144','mockito__mockito-3424'),
    [ValidateSet('sequential','team','both')][string]$Lane = 'both',
    [string]$DatasetPath = '',
    [string]$ApiEnvPath = '',
    [string]$OutputRoot = '',
    [int]$TimeoutSeconds = 900,
    [int]$MaxIterations = 28,
    [int]$ChildMaxIterations = 8,
    [string]$GradleUserHome = '',
    [string]$JavaExe = 'C:\Program Files\Eclipse Adoptium\jdk-21.0.11.10-hotspot\bin\java.exe',
    [string]$GitBashExe = 'C:\Program Files\Git\bin\bash.exe'
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($DatasetPath)) { $DatasetPath = Join-Path $repoRoot 'eval\public\Multi-SWE-bench-full-java' }
if ([string]::IsNullOrWhiteSpace($ApiEnvPath)) { $ApiEnvPath = Join-Path (Split-Path -Parent (Split-Path -Parent $repoRoot)) 'api.env' }
$DatasetPath = (Get-Item -LiteralPath $DatasetPath).FullName
$ApiEnvPath = (Get-Item -LiteralPath $ApiEnvPath).FullName
$java = (Get-Item -LiteralPath $JavaExe).FullName
$gitBash = (Get-Item -LiteralPath $GitBashExe).FullName
$git = (Get-Command git).Source
$jarPath = (Get-Item -LiteralPath (Join-Path $repoRoot 'build\libs\codepilot.jar')).FullName
if(-not [string]::IsNullOrWhiteSpace($GradleUserHome)) {
    New-Item -ItemType Directory -Force -Path $GradleUserHome | Out-Null
    $GradleUserHome = (Get-Item -LiteralPath $GradleUserHome).FullName
}

function Read-ApiEnv([string]$Path) {
    $lines = Get-Content -LiteralPath $Path -Encoding UTF8; $v=[ordered]@{}
    foreach($line in $lines){ if($line -match '^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(?:"([^"]*)"|''([^'']*)''|([^#\s]+))'){ $v[$matches[1]]=if($matches[2]){$matches[2]}elseif($matches[3]){$matches[3]}else{$matches[4]} } }
    $raw=$lines -join "`n"; if($raw -match '(?s)\{\s*"OPENAI_API_KEY"\s*:\s*"([^"]+)"\s*\}'){$v.OPENAI_API_KEY=$matches[1]}
    foreach($k in @('model','base_url','OPENAI_API_KEY')){if([string]::IsNullOrWhiteSpace([string]$v[$k])){throw "api.env missing $k"}}; return $v
}
function Write-Config($Api,[string]$Path){$yaml=@"
providers:
  - name: api-env-provider
    protocol: openai
    base_url: "$($Api.base_url)"
    api_key: "$($Api.OPENAI_API_KEY)"
    model: "$($Api.model)"
    thinking: true
    reasoning_effort: "$($Api.model_reasoning_effort)"
permission_mode: bypass
"@; [IO.File]::WriteAllText($Path,$yaml,[Text.UTF8Encoding]::new($false))}
function Git([string]$Dir,[string[]]$GitArgs){& $git -C $Dir @GitArgs | Out-Null; if($LASTEXITCODE -ne 0){throw "git failed: $($GitArgs -join ' ')"}}
function Prompt($Row,[string]$LaneName,[string]$Path,[string]$BuildCachePath){
    $parts=@('Solve this real public Multi-SWE-bench Java task in the current repository.','Do not use the network, inspect remote repositories, search git history, or access dataset/answer files.','Use ReadFile/EditFile/WriteFile for source edits. Do not use shell heredocs, herestrings, python - pipes, perl -pi, or commands that rewrite source files through stdin.','Preserve compatibility and run focused tests before finishing.',("Repository: {0}/{1}" -f $Row.org,$Row.repo),("Task: {0}" -f $Row.title))
    if($Row.body){$parts += "Issue description:`n$($Row.body)"}
    if($LaneName -eq 'team') {
        if($Row.instance_id -eq 'googlecontainertools__jib-4144') {
            $parts += 'Architecture protocol: create exactly one Team and immediately start two teammates with the exact returned team name. Teammate 1 owns only jib-plugins-common/src/main and its focused tests. Teammate 2 owns only jib-cli/src/main and its focused tests. Each teammate must inspect and implement its assigned files directly, run a focused test if practical, then report the changed paths and result to lead. Do not edit the other teammate role files. The Lead owns ArtifactProcessors.java, integration, conflict review, and final build; do not wait for idle teammates after their reports. On Windows use gradlew.bat, --no-daemon, --max-workers=1, and a local isolated GRADLE_USER_HOME; do not use ./gradlew. After Java 21 defaults are added, update every affected expectation, including the no-base-image Java 19/20 compatibility test, and never delete a regression test. Finish with compileTestJava plus focused tests; if a test fails, inspect and fix the assertion before stopping.'
        } elseif($Row.instance_id -eq 'mockito__mockito-3424') {
            $parts += 'Architecture protocol: create exactly one Team and immediately start two teammates with the exact returned team name. Teammate 1 owns only public API and framework files under src/main/java/org/mockito and src/main/java/org/mockito/internal/framework. Teammate 2 owns only inline mock maker/interceptor files under src/main/java/org/mockito/internal/creation and focused tests. Each teammate must implement its assigned files directly and report changed paths. The Lead owns cross-module integration, service-loader compatibility, and final build; do not wait for idle teammates after reports.'
        } elseif($Row.instance_id -eq 'mockito__mockito-3133') {
            $parts += 'Architecture protocol: create exactly one Team and immediately start two teammates with the exact returned team name. Teammate 1 owns core annotation and reflection implementation: src/main/java/org/mockito/Captor.java, src/main/java/org/mockito/internal/configuration/CaptorAnnotationProcessor.java, and src/main/java/org/mockito/internal/util/reflection/GenericMaster.java. Teammate 2 owns the JUnit Jupiter integration: subprojects/junit-jupiter/src/main/java/org/mockito/junit/jupiter/MockitoExtension.java and resolver/*.java. Each teammate must make the actual production edits and add/update focused tests in its assigned area, then report exact changed paths. Use the smallest complete implementation first; do not spend the bounded budget on broad repository exploration or speculative refactors. The Lead owns API compatibility, resolver ordering, cross-module integration, and final Gradle validation. Use the exact teammate names returned by Agent; do not invent aliases. Integration constraint: MockitoExtension must implement and import org.junit.jupiter.api.extension.ParameterResolver; if an internal resolver package also has a ParameterResolver type, use a fully-qualified JUnit type or rename the internal abstraction to avoid a Java import collision. After both reports arrive, run exactly one non-interactive compile command with `--console=plain`: `cmd.exe /c "gradlew.bat --no-daemon --max-workers=1 --console=plain :compileJava :junit-jupiter:compileJava" < /dev/null`. If it succeeds, run the focused Jupiter test once, also with stdin closed. If it times out, do not repeat the identical command; inspect the error and either make one targeted fix or finish with the explicit blocker. Never use ./gradlew, direct gradlew.bat, Unix shell wrappers, or --offline for this task.'
        } elseif($Row.instance_id -eq 'mockito__mockito-3220') {
            $parts += 'Architecture protocol: create exactly one Team and immediately start two teammates with the exact returned team name. This is a deliberately hard cross-cutting Mockito API/plugin task. Teammate 1 owns the public plugin contract and registration path: src/main/java/org/mockito/plugins/DoNotMockEnforcer.java, src/main/java/org/mockito/plugins/DoNotMockEnforcerWithType.java, src/main/java/org/mockito/mock/MockCreationSettings.java, src/main/java/org/mockito/mock/MockType.java, src/main/java/org/mockito/internal/configuration/plugins/DefaultMockitoPlugins.java, src/main/java/org/mockito/internal/configuration/plugins/PluginRegistry.java, and src/main/java/org/mockito/internal/configuration/plugins/Plugins.java. Teammate 2 owns mock creation and naming propagation: src/main/java/org/mockito/internal/MockitoCore.java, src/main/java/org/mockito/internal/creation/MockSettingsImpl.java, src/main/java/org/mockito/internal/creation/settings/CreationSettings.java, and src/main/java/org/mockito/internal/util/MockNameImpl.java, plus focused tests for its area. Each teammate must inspect and directly implement production/test changes in its assigned paths before reporting exact changed paths and test results; do not report completion after diagnosis only. The Lead owns cross-role API compatibility, plugin fallback behavior, static-mock enforcement semantics, conflict review, and final Gradle validation. Treat this as a dependency graph: agree on the interface before implementation, then integrate once both reports arrive; do not repeatedly respawn or re-run identical builds. Preserve existing DoNotMock behavior for regular mocks and verify static mocks are rejected only when the configured enforcer requires it. On Windows use exactly `cmd.exe /c "gradlew.bat --no-daemon --max-workers=1 --console=plain compileJava < /dev/null"`; do not use `<NUL`, `./gradlew`, direct gradlew.bat, Unix shell wrappers, or --offline. Run this compile command once after both reports; if it fails, inspect the returned diagnostic, make one targeted compatibility fix, and rerun only that targeted compile. Then run one focused DoNotMock/static-mock test and finish.'
        } elseif($Row.instance_id -eq 'fasterxml__jackson-dataformat-xml-531') {
            $parts += 'Architecture protocol: create exactly one Team and immediately start two teammates with the exact returned team name. Teammate 1 owns XML factory/configuration and public mapper files: XmlFactory.java, XmlFactoryBuilder.java, XmlMapper.java, XmlTagProcessor.java, XmlTagProcessors.java. Teammate 2 owns parser/generator integration: deser/FromXmlParser.java, deser/XmlTokenStream.java, ser/ToXmlGenerator.java, plus focused tests. Teammates must inspect and implement their assigned files directly, report changed paths and tests, and avoid editing the other role files. A teammate is not complete after inspection: it must make the production/test edits in the shared worktree before reporting, or report an exact blocker. The Lead owns API compatibility review, cross-file integration, release-note changes, and final build. On Windows use gradlew.bat, --no-daemon, --max-workers=1, and an isolated GRADLE_USER_HOME; after reports arrive stop spawning and run the final focused tests.'
        } else {
            $parts += 'Architecture protocol: create exactly one Team and immediately start two teammates with non-overlapping implementation roles. Teammates may edit only their assigned files and must report changed paths. The Lead owns integration and final tests.'
        }
    } else {$parts += 'Architecture protocol: work as one Agent; do not spawn sub-agents or teams. Use a three-stage plan: diagnosis, implementation, validation.'}
    if(-not [string]::IsNullOrWhiteSpace($BuildCachePath)) {
        $parts += "Build cache protocol: GRADLE_USER_HOME is already inherited as $BuildCachePath. Use it unchanged for every Gradle command; do not set or override GRADLE_USER_HOME and do not create a repository-local Gradle user home."
    }
    [IO.File]::WriteAllText($Path,($parts -join "`n`n")+"`n",[Text.UTF8Encoding]::new($false))
}

$api=Read-ApiEnv $ApiEnvPath; $runId=Get-Date -Format 'yyyyMMdd-HHmmss'; $runRoot=if($OutputRoot){[IO.Path]::GetFullPath($OutputRoot)}else{Join-Path $repoRoot "eval\long-task-runs\hard-public-$runId"}; New-Item -ItemType Directory -Force -Path $runRoot|Out-Null; $config=Join-Path $runRoot '.runtime-config.yaml'; Write-Config $api $config
$rows=@(); $lanes=if($Lane -eq 'both'){@('sequential','team')}else{@($Lane)}
$selected=@{}; $datasetFiles=if((Get-Item -LiteralPath $DatasetPath).PSIsContainer){Get-ChildItem -LiteralPath $DatasetPath -Filter '*_dataset.jsonl' -File}else{@(Get-Item -LiteralPath $DatasetPath)}; foreach($datasetFile in $datasetFiles){foreach($line in Get-Content -LiteralPath $datasetFile.FullName -Encoding UTF8){if([string]::IsNullOrWhiteSpace($line)){continue};$row=$line|ConvertFrom-Json;if($InstanceIds -contains $row.instance_id){$selected[$row.instance_id]=$row}}}
foreach($id in $InstanceIds){if(-not $selected.ContainsKey($id)){throw "Instance not found: $id"}}
foreach($id in $InstanceIds){$row=$selected[$id]; foreach($laneName in $lanes){$case=Join-Path $runRoot "$laneName-$id";$work=Join-Path $case 'work';New-Item -ItemType Directory -Force -Path $case|Out-Null
    New-Item -ItemType Directory -Force -Path $work|Out-Null; Git $work @('init'); Git $work @('config','core.longpaths','true'); Git $work @('config','core.autocrlf','false'); Git $work @('config','core.eol','lf'); Git $work @('config','user.email','benchmark@example.com'); Git $work @('config','user.name','CodePilot Hard Public Pilot')
    Git $work @('remote','add','origin',("https://github.com/{0}/{1}.git" -f $row.org,$row.repo)); & $git -C $work fetch --depth 1 origin $row.base.sha | Out-Null; if($LASTEXITCODE -ne 0){throw "fetch failed $id"}; & $git -C $work -c core.autocrlf=false checkout --detach FETCH_HEAD|Out-Null; if($LASTEXITCODE -ne 0){throw "checkout failed $id"}
    $gitDir=Join-Path $work '.git'; Remove-Item -LiteralPath $gitDir -Recurse -Force; Git $work @('init'); Git $work @('config','core.longpaths','true'); Git $work @('config','core.autocrlf','false'); Git $work @('config','core.eol','lf'); Git $work @('config','user.email','benchmark@example.com'); Git $work @('config','user.name','CodePilot Hard Public Pilot'); Git $work @('add','.'); Git $work @('commit','-m','public hard task base snapshot')
    $prompt=Join-Path $case 'prompt.txt';Prompt $row $laneName $prompt $GradleUserHome;$agent=Join-Path $case 'agent.json';$trace=Join-Path $case 'trace.jsonl';$console=Join-Path $case 'agent-console.log';$sw=[Diagnostics.Stopwatch]::StartNew();$previousGradleUserHome=[Environment]::GetEnvironmentVariable('GRADLE_USER_HOME','Process');if(-not [string]::IsNullOrWhiteSpace($GradleUserHome)){$env:GRADLE_USER_HOME=$GradleUserHome};Push-Location $work;try{& $java "-Dcodepilot.bash=$gitBash" "-Dcodepilot.team.maxMembers=2" "-Dcodepilot.team.sharedWorktree=true" "-Dcodepilot.team.childMaxIterations=$ChildMaxIterations" "-Dcodepilot.team.stopAfterInitialReport=$($laneName -eq 'team')" '-cp' $jarPath 'com.codepilot.eval.HeadlessAgentRunner' '--config' $config '--prompt-file' $prompt '--result-file' $agent '--trace-file' $trace '--timeout-seconds' $TimeoutSeconds '--max-iterations' $MaxIterations '--lane' 'no-skill' '--architecture-lane' $laneName 2>&1|Out-File -LiteralPath $console -Encoding utf8;$exit=$LASTEXITCODE}finally{Pop-Location;if($null -eq $previousGradleUserHome){Remove-Item Env:GRADLE_USER_HOME -ErrorAction SilentlyContinue}else{$env:GRADLE_USER_HOME=$previousGradleUserHome}};$sw.Stop()
    # Include untracked source/test files in the candidate patch without staging
    # Team runtime metadata under .codepilot.
    & $git -C $work add -N -- . ':!.codepilot' | Out-Null
    $diff=(& $git -C $work diff --binary -- . ':!.codepilot')|Out-String;[IO.File]::WriteAllText((Join-Path $case 'candidate.patch'),$diff,[Text.UTF8Encoding]::new($false));$a=if(Test-Path -LiteralPath $agent){Get-Content -LiteralPath $agent -Raw -Encoding UTF8|ConvertFrom-Json}else{$null}
    $rows += [pscustomobject][ordered]@{instance_id=$id;lane=$laneName;agent_completed=if($a){$a.completed}else{$false};timed_out=if($a){$a.timed_out}else{$true};agent_exit_code=$exit;elapsed_ms=[int]$sw.Elapsed.TotalMilliseconds;agent_elapsed_ms=if($a){$a.elapsed_ms}else{$null};input_tokens=if($a){$a.input_tokens}else{$null};output_tokens=if($a){$a.output_tokens}else{$null};total_tokens=if($a){$a.total_observed_tokens}else{$null};tool_calls=if($a){$a.total_observed_tool_calls}else{$null};teammates=if($a){$a.teammates_spawned}else{$null};patch_path=(Join-Path $case 'candidate.patch')}
    Write-Host "[$laneName] $id completed=$($a.completed) elapsed=$($a.elapsed_ms)"
}}
[IO.File]::WriteAllText((Join-Path $runRoot 'agent-summary.json'),(@{run_id=$runId;model=$api.model;dataset=$DatasetPath;lanes=$lanes;results=$rows}|ConvertTo-Json -Depth 12),[Text.UTF8Encoding]::new($false));Remove-Item -LiteralPath $config -Force;Write-Host "Summary: $(Join-Path $runRoot 'agent-summary.json')"
