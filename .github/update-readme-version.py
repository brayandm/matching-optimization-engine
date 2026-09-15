"""Update Matching Optimization Engine's dependency examples after a release."""

import argparse
import re
from pathlib import Path

README = Path(__file__).resolve().parents[1] / "README.md"
RELEASE = r"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)"
DEPENDENCY_VERSION = rf"^\*\*Dependency version:\*\* `({RELEASE}(?:-SNAPSHOT)?)`"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("version", help="published release version, such as 0.1.0")
    parser.add_argument("--only-if-newer", action="store_true", help="skip an equal or older release")
    args = parser.parse_args()
    if not re.fullmatch(RELEASE, args.version):
        parser.error("use a release version in X.Y.Z format")

    content = README.read_text(encoding="utf-8")
    versions = re.findall(DEPENDENCY_VERSION, content, re.MULTILINE)
    if len(versions) != 1:
        parser.error("expected one 'Dependency version' line in README.md")

    current = versions[0]
    current_release, _, qualifier = current.partition("-")
    current_version = tuple(map(int, current_release.split(".")))
    new_version = tuple(map(int, args.version.split(".")))
    if args.only_if_newer and (
        new_version < current_version or (new_version == current_version and not qualifier)
    ):
        print(f"README already points to {current}. Skipping {args.version}.")
        return

    old_version = re.escape(current)
    examples = (
        (rf"^(\*\*Dependency version:\*\* `){old_version}(`)", 1),
        (rf"(io\.github\.brayandm:matching-optimization-engine-(?:core|hopcroft-karp|hungarian|mincost-maxflow|scip|cp-sat|highs|solver):){old_version}([`\"])", 8),
        (rf"(<groupId>io\.github\.brayandm</groupId>\s*<artifactId>matching-optimization-engine-(?:core|hopcroft-karp|hungarian|mincost-maxflow|scip|cp-sat|highs|solver)</artifactId>\s*<version>){old_version}(</version>)", 8),
    )
    for pattern, expected in examples:
        content, count = re.subn(
            pattern, rf"\g<1>{args.version}\g<2>", content, flags=re.MULTILINE
        )
        if count != expected:
            parser.error("the README dependency examples do not match the current dependency version")

    README.write_text(content, encoding="utf-8")
    print(f"README dependency version: {args.version}")


if __name__ == "__main__":
    main()
