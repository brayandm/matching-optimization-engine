plugins {
    java
    checkstyle
    id("com.diffplug.spotless") version "8.10.3"
}

repositories {
    mavenCentral()
}

val generator = sourceSets.create("generator") {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}
configurations[generator.implementationConfigurationName].extendsFrom(configurations.implementation.get())

dependencies {
    implementation(project(":matching-optimization-engine-core"))
    implementation("com.google.code.gson:gson:2.13.2")
    implementation(platform("org.junit:junit-bom:6.0.0"))
    implementation("org.junit.jupiter:junit-jupiter-api")
    add(generator.implementationConfigurationName, project(":matching-optimization-engine-scip"))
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

tasks.register<JavaExec>("generateSolverCorpus") {
    group = "verification"
    description = "Regenerates each solver module's JSON reference solutions with SCIP."
    dependsOn(generator.classesTaskName)
    javaLauncher.set(javaToolchains.launcherFor(java.toolchain))
    classpath = generator.runtimeClasspath
    mainClass.set("io.github.brayandm.matching.testing.GenerateSolverCorpus")
    args(rootProject.layout.projectDirectory.asFile)
}
