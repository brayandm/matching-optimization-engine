plugins {
    `java-library`
    checkstyle
    id("com.diffplug.spotless") version "8.10.3"
}

repositories {
    mavenCentral()
}

// These adapters are loaded at runtime and instantiated directly by the tests.
val adaptersUsedByTests = configurations.create("adaptersUsedByTests") {
    isCanBeConsumed = false
    isCanBeResolved = false
}

configurations {
    runtimeOnly { extendsFrom(adaptersUsedByTests) }
    testCompileOnly { extendsFrom(adaptersUsedByTests) }
}

dependencies {
    api(project(":matching-optimization-engine-core"))
    runtimeOnly(project(":matching-optimization-engine-hopcroft-karp"))
    runtimeOnly(project(":matching-optimization-engine-hungarian"))
    runtimeOnly(project(":matching-optimization-engine-cp-sat"))
    runtimeOnly(project(":matching-optimization-engine-highs"))

    add(adaptersUsedByTests.name, project(":matching-optimization-engine-mincost-maxflow"))
    add(adaptersUsedByTests.name, project(":matching-optimization-engine-scip"))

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
