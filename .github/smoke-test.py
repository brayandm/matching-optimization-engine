"""Resolve the locally published JAR from external Gradle and Maven builds."""

import os
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
GROUP = "io.github.brayandm"


def verify_library(artifact):
    properties = (ROOT / "gradle.properties").read_text(encoding="utf-8")
    version = next(
        line.split("=", 1)[1].strip()
        for line in properties.splitlines()
        if line.startswith("developmentVersion=")
    )
    local_repository = os.environ.get("MAVEN_LOCAL_REPO")
    repository_args = [f"-Dmaven.repo.local={local_repository}"] if local_repository else []
    jar_name = f"{artifact}-{version}.jar"

    with tempfile.TemporaryDirectory(prefix=f"{artifact}-smoke-") as directory:
        app = Path(directory)
        (app / "settings.gradle.kts").write_text('rootProject.name = "consumer"\n')
        (app / "build.gradle.kts").write_text(f"""
plugins {{ java }}
repositories {{ mavenLocal(); mavenCentral() }}
dependencies {{ implementation("{GROUP}:{artifact}:{version}") }}
tasks.register("verifyLibrary") {{
    val runtimeClasspath = configurations.runtimeClasspath
    doLast {{
        check(runtimeClasspath.get().files.any {{ it.name == "{jar_name}" }})
    }}
}}
""")
        subprocess.run(
            [str(ROOT / "gradlew"), "--no-daemon", *repository_args, "verifyLibrary"],
            cwd=app,
            check=True,
        )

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
        if not (app / "target/dependency" / jar_name).is_file():
            raise FileNotFoundError(f"Maven did not resolve {jar_name}")


if __name__ == "__main__":
    for artifact in (
        "matching-optimization-engine-core",
        "matching-optimization-engine-hopcroft-karp",
        "matching-optimization-engine-hungarian",
        "matching-optimization-engine-mincost-maxflow",
        "matching-optimization-engine-milp",
    ):
        verify_library(artifact)
