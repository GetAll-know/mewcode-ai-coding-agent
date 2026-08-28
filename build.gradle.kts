plugins {
    java
    application
    id("com.gradleup.shadow") version "8.3.6"
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

application {
    mainClass = "com.codepilot.CodePilot"
}

repositories {
    mavenCentral()
}

dependencies {
    // TUI framework (Bubble Tea Java port)
    implementation("com.williamcallahan:tui4j:0.3.3")

    // Markdown terminal rendering
    implementation("com.github.ajalt.mordant:mordant:3.0.2")
    implementation("com.github.ajalt.mordant:mordant-markdown:3.0.2")

    // MCP SDK
    implementation("io.modelcontextprotocol.sdk:mcp:1.1.3")
    implementation("org.slf4j:slf4j-nop:2.0.16")

    // LLM SDKs
    implementation("com.anthropic:anthropic-java:2.34.0")
    implementation("com.openai:openai-java:4.37.0")

    // Config & JSON
    implementation("org.yaml:snakeyaml:2.2")
    implementation("com.fasterxml.jackson.core:jackson-databind:2.21.3")

    // Test
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
}

// Gradle's Windows test worker can lose non-ASCII classpath entries. Stage only
// compiled project outputs under the system temp directory; dependency jars stay unchanged.
val stagedTestClasspathRoot = File(
    System.getProperty("java.io.tmpdir"),
    "codepilot-test-classpath-${rootDir.absolutePath.hashCode().toUInt()}"
)
val stageMainTestClasspath by tasks.registering(Sync::class) {
    dependsOn(tasks.classes)
    from(sourceSets.main.get().output)
    into(stagedTestClasspathRoot.resolve("main"))
}
val stageTestTestClasspath by tasks.registering(Sync::class) {
    dependsOn(tasks.testClasses)
    from(sourceSets.test.get().output)
    into(stagedTestClasspathRoot.resolve("test"))
}

tasks.test {
    useJUnitPlatform()
    dependsOn(stageMainTestClasspath, stageTestTestClasspath)
    classpath = files(
        stagedTestClasspathRoot.resolve("test"),
        stagedTestClasspathRoot.resolve("main")
    ) + configurations.testRuntimeClasspath.get()
}

tasks.register<Test>("dynamicPluginBusinessRegression") {
    group = "verification"
    description = "Runs the business behavior fixtures protected by the dynamic plugin migration"
    useJUnitPlatform()
    dependsOn(stageMainTestClasspath, stageTestTestClasspath)
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = files(
        stagedTestClasspathRoot.resolve("test"),
        stagedTestClasspathRoot.resolve("main")
    ) + configurations.testRuntimeClasspath.get()
    filter {
        includeTestsMatching("com.codepilot.agent.AgentLoopCharacterizationTest")
        includeTestsMatching("com.codepilot.agent.AgentConvergenceTest")
        includeTestsMatching("com.codepilot.agent.AgentSessionEventIntegrationTest")
        includeTestsMatching("com.codepilot.agent.AgentSkillIntegrationTest")
        includeTestsMatching("com.codepilot.agent.StreamingExecutorReliabilityTest")
        includeTestsMatching("com.codepilot.llm.ProtocolStreamNormalizationIntegrationTest")
        includeTestsMatching("com.codepilot.llm.StreamContractValidatorTest")
        includeTestsMatching("com.codepilot.command.ProfilePluginCommandTest")
        includeTestsMatching("com.codepilot.evolution.command.EvolutionCommandsTest")
        includeTestsMatching("com.codepilot.runtime.ProfileRuntimeScopeIntegrationTest")
        includeTestsMatching("com.codepilot.runtime.plugin.builtin.DynamicPluginPersistenceIsolationIntegrationTest")
        includeTestsMatching("com.codepilot.runtime.plugin.builtin.HookPluginTest")
        includeTestsMatching("com.codepilot.runtime.plugin.builtin.MemoryPluginIntegrationTest")
        includeTestsMatching("com.codepilot.memory.v2.context.MemoryContextServiceTest")
        includeTestsMatching("com.codepilot.permission.PermissionPolicyIntersectionTest")
        includeTestsMatching("com.codepilot.session.event.SessionProjectionTest")
        includeTestsMatching("com.codepilot.session.working.SessionWorkingMemoryProjectionTest")
        includeTestsMatching("com.codepilot.tool.runtime.ToolRuntimeTest")
        includeTestsMatching("com.codepilot.tool.ToolRegistryScopeTest")
        includeTestsMatching("com.codepilot.evolution.EvolutionReviewActivationE2ETest")
        includeTestsMatching("com.codepilot.evolution.canary.CanaryDecisionEngineTest")
        includeTestsMatching("com.codepilot.evolution.review.SkillReviewServiceTest")
        includeTestsMatching("com.codepilot.task.TaskListCoordinationTest")
        includeTestsMatching("com.codepilot.teams.FileMailBoxTest")
        includeTestsMatching("com.codepilot.subagent.SubAgentTaskManagerCharacterizationTest")
        includeTestsMatching("com.codepilot.subagent.AgentToolWorktreeTest")
        includeTestsMatching("com.codepilot.subagent.ToolFilterScopeTest")
        includeTestsMatching("com.codepilot.worktree.WorktreeConflictDetectorTest")
        includeTestsMatching("com.codepilot.tui.TerminalTextTest")
        includeTestsMatching("com.codepilot.tui.TuiStartupContractTest")
    }
}

tasks.shadowJar {
    archiveBaseName = "codepilot"
    archiveClassifier = ""
    archiveVersion = ""
    mergeServiceFiles()
}

tasks.distZip { dependsOn(tasks.shadowJar) }
tasks.distTar { dependsOn(tasks.shadowJar) }
tasks.startScripts { dependsOn(tasks.shadowJar) }
tasks.named("startShadowScripts") { dependsOn(tasks.jar) }

tasks.register<JavaExec>("javaPerformanceBenchmark") {
    group = "verification"
    description = "Runs the reproducible Java performance benchmark suite"
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.codepilot.benchmark.JavaPerformanceBenchmark")
    javaLauncher.set(javaToolchains.launcherFor {
        languageVersion = JavaLanguageVersion.of(21)
    })
    jvmArgs("-Xms512m", "-Xmx1g")
    systemProperty(
        "benchmark.report",
        layout.projectDirectory.file("docs/benchmarks/java-performance-report.md").asFile.absolutePath
    )
    systemProperty(
        "benchmark.json",
        layout.buildDirectory.file("reports/benchmarks/java-performance.json").get().asFile.absolutePath
    )
}

tasks.register<JavaExec>("teamCoordinationBenchmark") {
    group = "verification"
    description = "Runs the multi-agent task coordination and worktree conflict benchmark"
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.codepilot.benchmark.TeamCoordinationBenchmark")
    javaLauncher.set(javaToolchains.launcherFor {
        languageVersion = JavaLanguageVersion.of(21)
    })
    jvmArgs("-Xms512m", "-Xmx1g")
    systemProperty(
        "benchmark.report",
        layout.projectDirectory.file("docs/benchmarks/team-coordination-report.md").asFile.absolutePath
    )
    systemProperty(
        "benchmark.json",
        layout.buildDirectory.file("reports/benchmarks/team-coordination.json").get().asFile.absolutePath
    )
}

tasks.register<JavaExec>("harnessPerformanceBenchmark") {
    group = "verification"
    description = "Measures plugin startup, SessionEvent, projection and ToolRuntime overhead"
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.codepilot.benchmark.HarnessPerformanceBenchmark")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) })
    systemProperty(
        "benchmark.report",
        layout.projectDirectory.file("docs/benchmarks/harness-runtime-report.md").asFile.absolutePath
    )
}

tasks.register<JavaExec>("dynamicPluginRuntimeBenchmark") {
    group = "verification"
    description = "Measures dynamic capability references, coordination and static-mode sessions"
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.codepilot.runtime.plugin.DynamicPluginRuntimeBenchmark")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) })
    jvmArgs("-Xms512m", "-Xmx512m")
    systemProperty(
        "benchmark.report",
        layout.projectDirectory.file("docs/benchmarks/dynamic-plugin-runtime-report.md").asFile.absolutePath
    )
}

tasks.register<JavaExec>("dynamicPluginRuntimeInventory") {
    group = "verification"
    description = "Generates the production dynamic plugin capability inventory"
    dependsOn(tasks.testClasses)
    classpath = files(
        sourceSets["test"].output.classesDirs,
        sourceSets["main"].output,
        configurations["testRuntimeClasspath"]
    )
    mainClass.set("com.codepilot.runtime.DynamicPluginRuntimeInventory")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) })
    systemProperty(
        "inventory.report",
        layout.projectDirectory.file("docs/architecture/dynamic-plugin-runtime-inventory.md").asFile.absolutePath
    )
}

tasks.register<JavaExec>("skillEvolutionBenchmark") {
    group = "verification"
    description = "Measures Skill Evolution trajectory, redaction, rollback and canary replay metrics"
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.codepilot.benchmark.SkillEvolutionBenchmark")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) })
    jvmArgs("-Xms512m", "-Xmx1g")
    systemProperty(
        "benchmark.report",
        layout.projectDirectory.file("docs/benchmarks/skill-evolution-report.md").asFile.absolutePath
    )
    systemProperty(
        "benchmark.json",
        layout.buildDirectory.file("reports/benchmarks/skill-evolution.json").get().asFile.absolutePath
    )
}

tasks.register<JavaExec>("skillAbEvaluation") {
    group = "verification"
    description = "Validates and runs the frozen real-task Skill A/B/C evaluation contract"
    dependsOn(tasks.classes)
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.codepilot.eval.ab.SkillAbEvaluation")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) })
    val experimentId = providers.gradleProperty("skillAbExperimentId").orElse("fixture-ab-v1")
    val manifest = providers.gradleProperty("skillAbManifest")
        .orElse(layout.projectDirectory.file("eval/skill-ab/fixture-manifest.json").asFile.absolutePath)
    val lane = providers.gradleProperty("skillAbLane").orElse("all")
    val version = providers.gradleProperty("skillAbSkillVersion")
        .orElse("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
    val seed = providers.gradleProperty("skillAbSeed").orElse("20260821")
    val round = providers.gradleProperty("skillAbRound").orElse("1")
    val output = providers.gradleProperty("skillAbOutput")
        .orElse(layout.buildDirectory.dir("reports/skill-ab").get().asFile.absolutePath)
    args("--experiment-id", experimentId.get(), "--manifest", manifest.get(), "--lane", lane.get(),
        "--skill-version", version.get(), "--seed", seed.get(), "--round", round.get(), "--output", output.get())
    if (providers.gradleProperty("skillAbResume").orElse("false").get().toBoolean()) args("--resume")
    if (providers.gradleProperty("skillAbDryRun").orElse("true").get().toBoolean()) args("--dry-run")
    if (providers.gradleProperty("skillAbApprovePaidRun").orElse("false").get().toBoolean()) args("--approve-paid-run")
}

tasks.register<JavaExec>("memoryV2Evaluation") {
    group = "verification"
    description = "Runs the reproducible no-memory, legacy and Memory V2 offline evaluation"
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.codepilot.memory.v2.evaluation.MemoryV2Evaluation")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) })
    systemProperty(
        "memory.eval.report",
        layout.projectDirectory.file("docs/benchmarks/memory-v2-offline-evaluation.md").asFile.absolutePath
    )
}

tasks.register<JavaExec>("memoryV2ModelEvaluation") {
    group = "verification"
    description = "Runs the opt-in repeated live-model Memory V2 release-gate evaluation"
    dependsOn(tasks.testClasses)
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.codepilot.memory.v2.evaluation.MemoryV2ModelEvaluation")
    javaLauncher.set(javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) })
    systemProperty(
        "memory.model.eval.config",
        providers.gradleProperty("memoryModelEvalConfig")
            .orElse(layout.projectDirectory.file(".codepilot/config.yaml").asFile.absolutePath).get()
    )
    systemProperty(
        "memory.model.eval.repetitions",
        providers.gradleProperty("memoryModelEvalRepetitions").orElse("20").get()
    )
    systemProperty(
        "memory.model.eval.timeoutSeconds",
        providers.gradleProperty("memoryModelEvalTimeoutSeconds").orElse("90").get()
    )
    systemProperty(
        "memory.model.eval.maxOutputTokens",
        providers.gradleProperty("memoryModelEvalMaxOutputTokens").orElse("4096").get()
    )
    systemProperty(
        "memory.model.eval.enforceGates",
        providers.gradleProperty("memoryModelEvalEnforceGates").orElse("true").get()
    )
    systemProperty(
        "memory.model.eval.scenarioFilter",
        providers.gradleProperty("memoryModelEvalScenarioFilter").orElse("").get()
    )
    systemProperty(
        "memory.model.eval.debugResponses",
        providers.gradleProperty("memoryModelEvalDebugResponses").orElse("false").get()
    )
    systemProperty(
        "memory.model.eval.resume",
        providers.gradleProperty("memoryModelEvalResume").orElse("true").get()
    )
    providers.gradleProperty("memoryModelEvalCheckpoint").orNull?.let {
        systemProperty("memory.model.eval.checkpoint", it)
    }
    systemProperty(
        "memory.model.eval.report",
        providers.gradleProperty("memoryModelEvalReport").orElse(
            layout.projectDirectory.file("docs/benchmarks/memory-v2-model-evaluation.md").asFile.absolutePath
        ).get()
    )
    systemProperty(
        "memory.model.eval.json",
        providers.gradleProperty("memoryModelEvalJson").orElse(
            layout.buildDirectory.file("reports/evaluations/memory-v2-model-evaluation.json").get().asFile.absolutePath
        ).get()
    )
}
