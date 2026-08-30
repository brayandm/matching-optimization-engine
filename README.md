# Matching Optimization Engine

Matching Optimization Engine is a Java 21 library project for matching
optimization. The modules are set up for development.

**Dependency version:** `0.1.0-SNAPSHOT`

## Modules

| Module                                         | Planned Java package                         |
| ---------------------------------------------- | -------------------------------------------- |
| `matching-optimization-engine-core`            | `io.github.brayandm.matching.core`           |
| `matching-optimization-engine-mincost-maxflow` | `io.github.brayandm.matching.mincostmaxflow` |
| `matching-optimization-engine-milp`          | `io.github.brayandm.matching.milp`         |

The MILP module is optional and loads the native SCIP solver when called.

## Use with Gradle

Add the modules you need to your application's `build.gradle.kts`.

```kotlin
repositories {
    mavenCentral()
}

dependencies {
    implementation("io.github.brayandm:matching-optimization-engine-core:0.1.0-SNAPSHOT")
    implementation("io.github.brayandm:matching-optimization-engine-mincost-maxflow:0.1.0-SNAPSHOT")
    implementation("io.github.brayandm:matching-optimization-engine-milp:0.1.0-SNAPSHOT")
}
```

## Use with Maven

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
