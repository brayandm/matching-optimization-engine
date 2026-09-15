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
