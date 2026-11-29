plugins {
    java
    checkstyle
    id("com.diffplug.spotless") version "8.4.0"
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(project(":matching-optimization-engine-core"))
    implementation(project(":matching-optimization-engine-hopcroft-karp"))
    implementation(project(":matching-optimization-engine-hungarian"))
    implementation(project(":matching-optimization-engine-mincost-maxflow"))
    implementation(project(":matching-optimization-engine-scip"))
    runtimeOnly(project(":matching-optimization-engine-cp-sat"))
    runtimeOnly(project(":matching-optimization-engine-highs"))
    implementation("com.uber:h3:4.3.2")
    implementation("com.google.code.gson:gson:2.13.2")
    testImplementation(platform("org.junit:junit-bom:6.0.0"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

spotless {
    java {
        googleJavaFormat("1.25.2")
    }
}

checkstyle {
    toolVersion = "10.26.1"
    configDirectory.set(rootProject.layout.projectDirectory.dir("config/checkstyle"))
}

tasks.register<JavaExec>("calibrate") {
    group = "verification"
    description = "Measures solver work estimates on seeded workloads."
    dependsOn(tasks.classes)
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("io.github.brayandm.matching.benchmark.SolverCalibration")
    minHeapSize = "512m"
    maxHeapSize = "512m"
}


tasks.register<JavaExec>("courierBenchmark") {
    group = "verification"
    description = "Measures concurrent courier and order matching over H3 cells."
    dependsOn(tasks.classes)
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("io.github.brayandm.matching.benchmark.CourierBenchmark")
    minHeapSize = "256m"
    maxHeapSize = providers.gradleProperty("courierHeap").orElse("3g").get()
    workingDir = projectDir
}


tasks.register<JavaExec>("courierReplay") {
    group = "verification"
    description = "Records an independent delivery dispatch simulation for the interactive map."
    dependsOn(tasks.classes)
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("io.github.brayandm.matching.benchmark.CourierReplay")
    maxHeapSize = "1g"
    workingDir = projectDir
}


listOf("example", "barcelonaDay").forEach { taskName ->
    tasks.register<JavaExec>(taskName) {
        group = "verification"
        description = "Records a delivery day for the interactive example."
        dependsOn(tasks.classes)
        javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
        classpath = sourceSets.main.get().runtimeClasspath
        mainClass.set("io.github.brayandm.matching.benchmark.BarcelonaDay")
        maxHeapSize = "2g"
        workingDir = projectDir
    }
}

val exampleRecordings = layout.buildDirectory.dir("example-recordings")
val exampleResults = layout.buildDirectory.file("reports/example-benchmark/results.csv")

tasks.register<JavaExec>("exampleBenchmark") {
    group = "verification"
    description = "Benchmarks all six solvers and records the same runs for the delivery simulation."
    outputs.dir(exampleRecordings)
    outputs.file(exampleResults)
    dependsOn(tasks.classes)
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("io.github.brayandm.matching.benchmark.BarcelonaExample")
    args("benchmark", exampleResults.get().asFile.absolutePath, exampleRecordings.get().asFile.absolutePath)
    maxHeapSize = providers.gradleProperty("courierHeap").orElse("3g").get()
}

tasks.register("exampleRecordings") {
    group = "documentation"
    description = "Produces the benchmark results and simulation recordings together."
    dependsOn("exampleBenchmark")
}

mapOf("Pairs" to "pairs", "Mip" to "mip").forEach { (suffix, suite) ->
    tasks.register<JavaExec>("regionalScale$suffix") {
        group = "verification"
        description = "Benchmarks ${suite} matching on the example workload and saves a separate set of recordings."
        dependsOn(tasks.classes)
        javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
        classpath = sourceSets.main.get().runtimeClasspath
        mainClass.set("io.github.brayandm.matching.benchmark.BarcelonaExample")
        val orders = providers.gradleProperty("scaleOrders").orElse("12000").get()
        val recordings = layout.buildDirectory.dir("regional-scale-recordings/$suite-$orders")
        args(
            "benchmark",
            layout.buildDirectory.file("reports/example-benchmark/$suite.csv").get().asFile.absolutePath,
            recordings.get().asFile.absolutePath,
            orders,
            providers.gradleProperty("scaleCouriers").orElse("800,700,600").get(),
            suite,
        )
        maxHeapSize = providers.gradleProperty("courierHeap").orElse("3g").get()
    }
}

(1..3).forEach { replicate ->
    tasks.register<JavaExec>("regionalStudy$replicate") {
        group = "verification"
        description = "Repeats the fixed-density regional comparison in a fresh JVM."
        dependsOn(tasks.classes)
        javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
        classpath = sourceSets.main.get().runtimeClasspath
        mainClass.set("io.github.brayandm.matching.benchmark.RegionalScaleBenchmark")
        args("study", "18000", "750", replicate.toString())
        maxHeapSize = providers.gradleProperty("courierHeap").orElse("3g").get()
        workingDir = projectDir
    }
}

tasks.register<JavaExec>("candidateCoverageBenchmark") {
    group = "verification"
    description = "Measures coverage lost by limiting candidates in small pair batches."
    dependsOn(tasks.classes)
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("io.github.brayandm.matching.benchmark.CandidateCoverageBenchmark")
    workingDir = projectDir
}

tasks.register<JavaExec>("regionalService") {
    group = "verification"
    description = "Compares delivery latency under a selected fleet size and routing policy."
    dependsOn(tasks.classes)
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("io.github.brayandm.matching.benchmark.RegionalServiceBenchmark")
    args(
        providers.gradleProperty("scaleCouriers").orElse("8000").get(),
        providers.gradleProperty("serviceSolver").orElse("CP_SAT").get(),
        providers.gradleProperty("servicePolicy").orElse("baseline").get(),
        providers.gradleProperty("serviceSynergy").orElse("measured").get(),
    )
    maxHeapSize = providers.gradleProperty("courierHeap").orElse("3g").get()
    workingDir = projectDir
}

tasks.register("regionalBenchmarkRuntime") {
    group = "verification"
    description = "Writes the JVM and classpath used by the regional sweep script."
    dependsOn(tasks.classes)
    val runtime = sourceSets.main.get().runtimeClasspath
    dependsOn(runtime)
    val launcher = javaToolchains.launcherFor(java.toolchain)
    val manifest = layout.buildDirectory.file("regional-benchmark-runtime.txt")
    val output = providers.gradleProperty("regionalRuntimeFile").map { file(it) }
        .orElse(manifest.map { it.asFile })
    doLast {
        val target = output.get()
        target.parentFile.mkdirs()
        target.writeText("${launcher.get().executablePath.asFile.absolutePath}\n${runtime.asPath}\n")
    }
}

tasks.register<JavaExec>("engineBenchmark") {
    group = "verification"
    description = "Benchmarks indexed engine requests with virtual threads and a fixed-delay solver."
    dependsOn(tasks.classes)
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("io.github.brayandm.matching.benchmark.EngineBenchmark")
    systemProperty(
        "engineSolverDelayMs",
        providers.gradleProperty("engineSolverDelayMs").orElse("10").get(),
    )
    val nodes = providers.gradleProperty("engineNodes").orElse("1000000").get()
    args(
        nodes,
        providers.gradleProperty("engineRequests").orElse("8192").get(),
        layout.buildDirectory.file("reports/engine-benchmark/$nodes.csv").get().asFile.absolutePath,
    )
    maxHeapSize = providers.gradleProperty("engineHeap").orElse("6g").get()
}

tasks.register<JavaExec>("algorithmBenchmark") {
    group = "verification"
    description = "Benchmarks each solver directly over seeded bipartite graphs."
    dependsOn(tasks.classes)
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("io.github.brayandm.matching.benchmark.AlgorithmBenchmark")
    args(layout.buildDirectory.file("reports/algorithm-benchmark/results.csv").get().asFile.absolutePath)
    maxHeapSize = "2g"
}

tasks.register<JavaExec>("groupedMatchingBenchmark") {
    group = "verification"
    description = "Benchmarks SCIP, CP-SAT, and HiGHS on seeded grouped matching problems."
    dependsOn(tasks.classes)
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("io.github.brayandm.matching.benchmark.GroupedMatchingBenchmark")
    args(layout.buildDirectory.file("reports/algorithm-benchmark/grouped-results.csv").get().asFile.absolutePath)
    maxHeapSize = "2g"
}
