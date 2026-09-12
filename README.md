# Matching Optimization Engine

Matching Optimization Engine is a Java 21 library project for matching
optimization. The modules are set up for development.

**Dependency version:** `0.1.0-SNAPSHOT`

## Recommended dependency

Install the solver bundle to make Hopcroft–Karp, Hungarian, min-cost max-flow,
and SCIP available to automatic selection.

```kotlin
implementation("io.github.brayandm:matching-optimization-engine-solver:0.1.0-SNAPSHOT")
```

```xml
<dependency>
    <groupId>io.github.brayandm</groupId>
    <artifactId>matching-optimization-engine-solver</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

## Modules

| Module                                         | Java package or purpose                      |
| ---------------------------------------------- | -------------------------------------------- |
| `matching-optimization-engine-solver`          | Bundle that installs all four adapters       |
| `matching-optimization-engine-core`            | `io.github.brayandm.matching.core`           |
| `matching-optimization-engine-hopcroft-karp`   | `io.github.brayandm.matching.hopcroftkarp`   |
| `matching-optimization-engine-hungarian`       | `io.github.brayandm.matching.hungarian`      |
| `matching-optimization-engine-mincost-maxflow` | `io.github.brayandm.matching.mincostmaxflow` |
| `matching-optimization-engine-milp`            | `io.github.brayandm.matching.milp`           |

Each solver module registers an adapter for automatic selection. The optional
MILP module loads the native SCIP solver when called.

## Select individual modules with Gradle

Add the modules you need to your application's `build.gradle.kts`.

```kotlin
repositories {
    mavenCentral()
}

dependencies {
    implementation("io.github.brayandm:matching-optimization-engine-core:0.1.0-SNAPSHOT")
    implementation("io.github.brayandm:matching-optimization-engine-hopcroft-karp:0.1.0-SNAPSHOT")
    implementation("io.github.brayandm:matching-optimization-engine-hungarian:0.1.0-SNAPSHOT")
    implementation("io.github.brayandm:matching-optimization-engine-mincost-maxflow:0.1.0-SNAPSHOT")
    implementation("io.github.brayandm:matching-optimization-engine-milp:0.1.0-SNAPSHOT")
}
```

## Select individual modules with Maven

Add the modules you need to your application's `pom.xml`.

```xml
<dependencies>
    <dependency>
        <groupId>io.github.brayandm</groupId>
        <artifactId>matching-optimization-engine-core</artifactId>
        <version>0.1.0-SNAPSHOT</version>
    </dependency>
    <dependency>
        <groupId>io.github.brayandm</groupId>
        <artifactId>matching-optimization-engine-hopcroft-karp</artifactId>
        <version>0.1.0-SNAPSHOT</version>
    </dependency>
    <dependency>
        <groupId>io.github.brayandm</groupId>
        <artifactId>matching-optimization-engine-hungarian</artifactId>
        <version>0.1.0-SNAPSHOT</version>
    </dependency>
    <dependency>
        <groupId>io.github.brayandm</groupId>
        <artifactId>matching-optimization-engine-mincost-maxflow</artifactId>
        <version>0.1.0-SNAPSHOT</version>
    </dependency>
    <dependency>
        <groupId>io.github.brayandm</groupId>
        <artifactId>matching-optimization-engine-milp</artifactId>
        <version>0.1.0-SNAPSHOT</version>
    </dependency>
</dependencies>
```

## Try a local development build

With JDK 21, run `./gradlew check publishToMavenLocal` from this checkout.
Use `developmentVersion` from `gradle.properties` in your application's
dependencies. If your application uses Gradle, add `mavenLocal()` before
`mavenCentral()`. Maven uses its local repository by default.

Each specialized solver runs 300 regression cases from its own
`src/test/resources/solver-corpus/` directory. Each JSON stores the full inputs
and the reference selections proven optimal by SCIP. Most problems have at
least 25 nodes on each side and 100 usable candidates.

To run only Hungarian, use
`./gradlew :matching-optimization-engine-hungarian:test`.
To regenerate all references with SCIP, use
`./gradlew :testing:generateSolverCorpus`.
