"""Resolve the locally published JAR from external Gradle and Maven builds."""

import os
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
GROUP = "io.github.brayandm"
BUNDLE = "matching-optimization-engine-solver"
ADAPTERS = (
    "matching-optimization-engine-hopcroft-karp",
    "matching-optimization-engine-hungarian",
    "matching-optimization-engine-mincost-maxflow",
    "matching-optimization-engine-scip",
    "matching-optimization-engine-cp-sat",
    "matching-optimization-engine-highs",
)
BUNDLE_CONSUMER = """
import io.github.brayandm.matching.core.MatchingEngine;
import io.github.brayandm.matching.core.interfaces.MatchingAlgorithm;
import io.github.brayandm.matching.core.options.NodeOptions;
import io.github.brayandm.matching.core.options.SolveOptions;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.stream.Collectors;

class Smoke {
    public static void main(String[] args) {
        var installed = ServiceLoader.load(MatchingAlgorithm.class).stream()
            .map(ServiceLoader.Provider::get).map(MatchingAlgorithm::solverId)
            .collect(Collectors.toSet());
        if (!installed.equals(Set.of("hopcroft-karp", "hungarian", "min-cost-max-flow", "scip", "cp-sat", "highs"))) {
            throw new AssertionError("Unexpected installed solvers: " + installed);
        }
        for (String id : installed) {
            var engine = new MatchingEngine<Integer, String, Integer, String, String>(v -> v, v -> v);
            engine.addLeftNode(1, "left", new NodeOptions());
            engine.addRightNode(2, "right", new NodeOptions());
            engine.addPairNode("pair", 1, 2);
            try (var session = engine.createMatchingSession()) {
                var options = new SolveOptions().setSolverId(id);
                if (!session.plan(options).solverId().equals(id)) {
                    throw new AssertionError("Unexpected solver selected for " + id);
                }
                var solved = session.solve(options);
                try (var result = solved.result().orElseThrow()) {
                    if (solved.status() != MatchingAlgorithm.Status.OPTIMAL
                            || !result.selectedAssignmentCounts().equals(Map.of("pair", 1))) {
                        throw new AssertionError("Unexpected matching result from " + id);
                    }
                }
            }
        }
    }
}
"""


def verify_bundle_provider(app, classpath):
    source = app / "Smoke.java"
    source.write_text(BUNDLE_CONSUMER, encoding="utf-8")
    subprocess.run(["java", "-cp", classpath, str(source)], cwd=app, check=True)


def verify_library(artifact):
    properties = (ROOT / "gradle.properties").read_text(encoding="utf-8")
    version = os.environ.get("SMOKE_TEST_VERSION") or next(
        line.split("=", 1)[1].strip()
        for line in properties.splitlines()
        if line.startswith("developmentVersion=")
    )
    local_repository = os.environ.get("MAVEN_LOCAL_REPO")
    repository_args = [f"-Dmaven.repo.local={local_repository}"] if local_repository else []
    artifacts = (artifact, *ADAPTERS) if artifact == BUNDLE else (artifact,)
    jars = [f"{name}-{version}.jar" for name in artifacts]
    required_jars = ", ".join(f'"{name}"' for name in jars)

    with tempfile.TemporaryDirectory(prefix=f"{artifact}-smoke-") as directory:
        app = Path(directory)
        (app / "settings.gradle.kts").write_text('rootProject.name = "consumer"\n')
        (app / "build.gradle.kts").write_text(f"""
import java.io.File

plugins {{ java }}
repositories {{ mavenLocal(); mavenCentral() }}
dependencies {{ implementation("{GROUP}:{artifact}:{version}") }}
tasks.register("verifyLibrary") {{
    val runtimeClasspath = configurations.runtimeClasspath
    doLast {{
        val files = runtimeClasspath.get().files
        check(files.map {{ it.name }}.containsAll(listOf({required_jars})))
        layout.projectDirectory.file("verified-classpath.txt").asFile.writeText(
            files.joinToString(File.pathSeparator) {{ it.absolutePath }}
        )
    }}
}}
""")
        subprocess.run(
            [str(ROOT / "gradlew"), "--no-daemon", *repository_args, "verifyLibrary"],
            cwd=app,
            check=True,
        )

        if artifact == BUNDLE:
            verify_bundle_provider(app, (app / "verified-classpath.txt").read_text())

        (app / "pom.xml").write_text(f"""
<project>
  <modelVersion>4.0.0</modelVersion>
  <groupId>com.example</groupId><artifactId>consumer</artifactId><version>1.0</version>
  <dependencies><dependency>
    <groupId>{GROUP}</groupId><artifactId>{artifact}</artifactId><version>{version}</version>
  </dependency></dependencies>
</project>
""")
        subprocess.run(
            [os.environ.get("MAVEN", "mvn"), "-B", *repository_args,
             "org.apache.maven.plugins:maven-dependency-plugin:3.9.0:copy-dependencies"],
            cwd=app,
            check=True,
        )
        for jar in jars:
            if not (app / "target/dependency" / jar).is_file():
                raise FileNotFoundError(f"Maven did not resolve {jar}")
        if artifact == BUNDLE:
            verify_bundle_provider(app, str(app / "target/dependency" / "*"))


if __name__ == "__main__":
    for artifact in (
        "matching-optimization-engine-core",
        *ADAPTERS,
        BUNDLE,
    ):
        verify_library(artifact)
