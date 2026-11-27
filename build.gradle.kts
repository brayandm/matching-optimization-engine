import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.maven.MavenPublication
import org.gradle.plugins.signing.SigningExtension
import org.gradle.external.javadoc.StandardJavadocDocletOptions

val publicationVersion = providers.gradleProperty("releaseVersion")
    .orElse(providers.gradleProperty("developmentVersion"))
val signingKey = providers.environmentVariable("MATCHING_OPTIMIZATION_ENGINE_SIGNING_KEY")
val signingPassword = providers.environmentVariable("MATCHING_OPTIMIZATION_ENGINE_SIGNING_PASSWORD")
val releaseRepository = layout.buildDirectory.dir("release-repository")


val apiDocumentation = tasks.register<Javadoc>("apiDocumentation") {
    group = "documentation"
    description = "Generates a single reference for the public API and solver adapters."
    destinationDir = layout.buildDirectory.dir("docs/public-api").get().asFile
    title = "Matching Optimization Engine API"
    (options as StandardJavadocDocletOptions).addBooleanOption("Werror", true)
}

fun productHeader(root: String, current: String, tag: String): String {
    val links = listOf(
        Triple("home", "", "Home"),
        Triple("algorithms", "benchmarks/algorithms/", "Algorithm Benchmarks"),
        Triple("engine", "benchmarks/engine/", "Engine Benchmarks"),
        Triple("model", "benchmarks/replay/model.html", "Delivery Model"),
        Triple("benchmarks", "benchmarks/", "Delivery Benchmarks"),
        Triple("replay", "benchmarks/replay/", "Delivery Simulation"),
        Triple("api", "api/", "Java API"),
        Triple("github", "https://github.com/brayandm/matching-optimization-engine", "GitHub")
    )
    val menu = links.joinToString("") { (id, path, title) ->
        val href = if (id == "github") path else "$root$path"
        val active = if (current == id) " aria-current=\"page\"" else ""
        "<a href=\"$href\"$active>$title</a>"
    }
    return "<$tag class=\"product-header\"><div class=\"product-header__inner\">" +
        "<a class=\"product-header__brand\" href=\"$root\">Matching Optimization Engine</a>" +
        "<nav class=\"product-header__menu\" aria-label=\"Documentation\">$menu</nav></div></$tag>"
}

val site = layout.projectDirectory.dir("docs/site")
val benchmark = project(":matching-optimization-engine-benchmark")
val benchmarkResults = "benchmarks/example-benchmark.csv"
val benchmarkRecordings = "benchmarks/replay/recordings"
val rawBenchmarkResults = benchmark.layout.buildDirectory.file("reports/example-benchmark/results.csv")
val reportScript = benchmark.layout.projectDirectory.file("report/regional_scale_report.py")
val reportSources = files(reportScript, benchmark.layout.projectDirectory.file("report/regional_sweep.py"))
val libraryBenchmarksReportScript = benchmark.layout.projectDirectory.file("report/library_benchmarks_report.py")

fun renderBenchmarkReport(directory: File, results: File) {
    providers.exec {
        commandLine("python3", "-B", reportScript.asFile.absolutePath, "--refresh-example",
            directory.absolutePath, results.absolutePath)
    }.result.get().assertNormalExitValue()
}

tasks.register<Copy>("refreshExampleSiteData") {
    group = "documentation"
    description = "Runs the Barcelona delivery benchmark and updates the site data for publication."
    dependsOn(":matching-optimization-engine-benchmark:exampleBenchmark")
    inputs.files(rawBenchmarkResults, reportSources)
    from(benchmark.layout.buildDirectory.dir("example-recordings")) {
        include(listOf("hopcroft-karp", "hungarian", "min-cost-max-flow", "scip", "cp-sat", "highs")
            .flatMap { solver -> listOf(800, 700, 600).map { fleet -> "$solver-$fleet.json.gz" } })
        into(benchmarkRecordings)
    }
    into(site)
    doLast {
        renderBenchmarkReport(site.dir("benchmarks").asFile, rawBenchmarkResults.get().asFile)
    }
}

tasks.register<Sync>("documentationSite") {
    group = "documentation"
    description = "Builds the GitHub Pages site with the generated API reference."
    val headerMarker = Regex("""<header class="product-header" data-site-page="(\w+)">.*</header>""")
    from(site) {
        exclude(
            "benchmarks/replay/barcelona.json.gz",
            "benchmarks/fleet-sweep/**",
            "benchmarks/scale-*.csv",
            "benchmarks/study-*.csv",
            "benchmarks/candidate-coverage.csv",
            "benchmarks/service-study.csv",
            "benchmarks/results.csv",
            "benchmarks/metadata.txt",
            "benchmarks/summary.md",
            "benchmarks/sample-couriers.csv",
            "benchmarks/sample-deliveries.csv",
            "benchmarks/claims.png",
            "benchmarks/latency.png",
        )
        filesMatching("**/*.html") {
            val root = "../".repeat(file.relativeTo(site.asFile).invariantSeparatorsPath.count { it == '/' })
                .ifEmpty { "./" }
            filter { line: String ->
                val marker = headerMarker.matchEntire(line.trim())
                if (marker == null) line else productHeader(root, marker.groupValues[1], "header")
            }
        }
    }
    inputs.files(reportSources, libraryBenchmarksReportScript)
    doLast {
        renderBenchmarkReport(destinationDir.resolve("benchmarks"), destinationDir.resolve(benchmarkResults))
        providers.exec {
            commandLine("python3", "-B", libraryBenchmarksReportScript.asFile.absolutePath,
                destinationDir.resolve("benchmarks").absolutePath)
        }.result.get().assertNormalExitValue()
    }
    from(apiDocumentation) {
        into("api")
        filesMatching("**/*.html") {
            val apiRoot = apiDocumentation.get().destinationDir!!
            val root = "../".repeat(file.relativeTo(apiRoot).invariantSeparatorsPath.count { it == '/' } + 1)
            val apiBanner = """<header role="banner" class="flex-header">"""
            filter { line: String ->
                when (line.trim()) {
                    apiBanner -> "$line\n${productHeader(root, "api", "div")}"
                    "</head>" -> "<link rel=\"stylesheet\" href=\"${root}site-nav.css\">\n$line"
                    else -> line
                }
            }
        }
        filesMatching("stylesheet.css") {
            // Some JDK distributions omit the optional DejaVu font assets.
            if (!file.resolveSibling("resources/fonts/dejavu.css").isFile) {
                filter { line: String ->
                    if (line.contains("resources/fonts/dejavu.css")) "" else line
                }
            }
        }
    }
    into(layout.buildDirectory.dir("site"))
}

subprojects {
    group = "io.github.brayandm"
    version = publicationVersion.get()

    plugins.withId("java-library") {
        pluginManager.apply("maven-publish")
        extensions.configure<JavaPluginExtension> {
            withSourcesJar()
            withJavadocJar()
        }

        tasks.named<Javadoc>("javadoc") {
            (options as StandardJavadocDocletOptions).addBooleanOption("Werror", true)
        }

        val mainSources = extensions.getByType<SourceSetContainer>().named("main")
        val moduleJavadoc = tasks.named<Javadoc>("javadoc")
        val coreModule = name == "matching-optimization-engine-core"
        apiDocumentation.configure {
            source(mainSources.map { it.allJava })
            classpath += files(mainSources.map { it.compileClasspath })
            if (coreModule) {
                javadocTool.set(moduleJavadoc.flatMap { it.javadocTool })
            }
        }

        tasks.named("check") {
            dependsOn(tasks.named("javadoc"))
        }

        for (artifact in listOf("jar", "sourcesJar", "javadocJar")) {
            tasks.named<Jar>(artifact) {
                from(rootProject.file("LICENSE")) {
                    into("META-INF")
                }
            }
        }

        val publication = extensions.getByType<PublishingExtension>().run {
            repositories {
                maven {
                    name = "ReleaseBundle"
                    url = releaseRepository.get().asFile.toURI()
                }
            }
            publications.create<MavenPublication>("mavenJava") {
                from(components["java"])
                pom {
                    name.set(project.name)
                    description.set("Matching optimization library for Java applications.")
                    url.set("https://github.com/brayandm/matching-optimization-engine")
                    licenses {
                        license {
                            name.set("Apache License, Version 2.0")
                            url.set("https://www.apache.org/licenses/LICENSE-2.0")
                        }
                    }
                    developers {
                        developer {
                            id.set("brayandm")
                            name.set("brayandm")
                            url.set("https://github.com/brayandm")
                        }
                    }
                    scm {
                        connection.set("scm:git:https://github.com/brayandm/matching-optimization-engine.git")
                        developerConnection.set("scm:git:ssh://git@github.com/brayandm/matching-optimization-engine.git")
                        url.set("https://github.com/brayandm/matching-optimization-engine")
                    }
                }
            }
        }

        if (signingKey.isPresent) {
            pluginManager.apply("signing")
            extensions.configure<SigningExtension> {
                useInMemoryPgpKeys(signingKey.get(), signingPassword.orElse("").get())
                sign(publication)
            }
        }
    }
}

tasks.register<Zip>("centralBundle") {
    group = "publishing"
    description = "Builds a signed release bundle for manual upload to Maven Central."
    dependsOn(subprojects.map { "${it.path}:publishMavenJavaPublicationToReleaseBundleRepository" })
    val release = publicationVersion.get()
    from(releaseRepository) {
        include("io/github/brayandm/*/$release/**")
        exclude("**/*.module*", "**/*.asc.*")
    }
    archiveFileName.set("matching-optimization-engine-$release.zip")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    doFirst {
        require(!release.endsWith("-SNAPSHOT")) { "Set -PreleaseVersion to a release version." }
        require(signingKey.isPresent) { "Set MATCHING_OPTIMIZATION_ENGINE_SIGNING_KEY to sign the release." }
    }
}
