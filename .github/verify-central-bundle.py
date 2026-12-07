"""Verify the Maven Central archive before uploading it."""

import hashlib
import re
import sys
from xml.etree import ElementTree
from zipfile import ZipFile


MODULES = ("core", "hopcroft-karp", "hungarian", "mincost-maxflow", "scip", "cp-sat", "highs", "solver")
ARTIFACT_SUFFIXES = (".pom", ".jar", "-sources.jar", "-javadoc.jar")
REQUIRED_CHECKSUMS = ("md5", "sha1")
OPTIONAL_CHECKSUMS = ("sha256", "sha512")
POM_NAMESPACE = {"pom": "http://maven.apache.org/POM/4.0.0"}


def verify_bundle(version):
    with ZipFile(f"build/distributions/matching-optimization-engine-{version}.zip") as archive:
        entries = [entry.filename for entry in archive.infolist() if not entry.is_dir()]
        required = set()
        optional = set()
        for module in MODULES:
            artifact = f"matching-optimization-engine-{module}"
            prefix = f"io/github/brayandm/{artifact}/{version}/{artifact}-{version}"
            for suffix in ARTIFACT_SUFFIXES:
                path = prefix + suffix
                required.update((path, f"{path}.asc", *(f"{path}.{alg}" for alg in REQUIRED_CHECKSUMS)))
                optional.update(f"{path}.{alg}" for alg in OPTIONAL_CHECKSUMS)

        paths = set(entries)
        if missing := required - paths:
            raise ValueError(f"Missing files: {', '.join(sorted(missing))}")
        if unexpected := paths - required - optional:
            raise ValueError(f"Unexpected files: {', '.join(sorted(unexpected))}")
        if len(entries) != len(paths):
            raise ValueError("Duplicate entries in the release archive")

        for module in MODULES:
            artifact = f"matching-optimization-engine-{module}"
            prefix = f"io/github/brayandm/{artifact}/{version}/{artifact}-{version}"
            for suffix in ARTIFACT_SUFFIXES:
                path = prefix + suffix
                data = archive.read(path)
                if not archive.read(f"{path}.asc").startswith(b"-----BEGIN PGP SIGNATURE-----"):
                    raise ValueError(f"Invalid signature format for {path}")
                for algorithm in REQUIRED_CHECKSUMS + OPTIONAL_CHECKSUMS:
                    checksum_path = f"{path}.{algorithm}"
                    if checksum_path in paths:
                        expected = archive.read(checksum_path).decode("ascii").strip()
                        if hashlib.new(algorithm, data, usedforsecurity=False).hexdigest() != expected:
                            raise ValueError(f"Checksum mismatch: {path} ({algorithm})")
            pom = ElementTree.fromstring(archive.read(f"{prefix}.pom"))
            for name, value in (("groupId", "io.github.brayandm"), ("artifactId", artifact),
                                ("version", version)):
                if pom.findtext(f"pom:{name}", namespaces=POM_NAMESPACE) != value:
                    raise ValueError(f"Invalid {name} in the POM for {artifact}")
            for field in ("name", "description", "url", "licenses/license/name",
                          "developers/developer/name", "scm/url"):
                qualified = "/".join(f"pom:{part}" for part in field.split("/"))
                if not pom.findtext(qualified, namespaces=POM_NAMESPACE):
                    raise ValueError(f"Missing {field} in the POM for {artifact}")


if __name__ == "__main__":
    if len(sys.argv) != 2 or not re.fullmatch(r"(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}", sys.argv[1]):
        sys.exit("Expected a numeric release version, for example 0.1.0.")
    release_version = sys.argv[1]
    verify_bundle(release_version)
    print(f"Verified the signed archive for {len(MODULES)} Maven modules.")
