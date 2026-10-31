"""Check repository documentation links and the pinned SDK without network or service calls."""

from __future__ import annotations

import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tarfile
from urllib.parse import unquote

ROOT = Path(__file__).resolve().parents[1]
EXCLUDED_DIRECTORIES = {".git", ".venv", "node_modules", "target", "dist", "dist-electron", "release", "data", "logs", "__pycache__"}
LOCAL_EVIDENCE_DIRECTORIES = {"data", "logs"}


def repository_files(root: Path) -> list[Path]:
    try:
        result = subprocess.run(["git", "ls-files", "--cached", "--others", "--exclude-standard", "-z"],
                                cwd=root, capture_output=True, check=True)
        return sorted({root / name for name in result.stdout.decode("utf-8").split("\0") if name})
    except (OSError, subprocess.CalledProcessError):
        # Source archives can run these checks too, without walking runtime data.
        files = []
        for directory, names, filenames in os.walk(root):
            names[:] = [name for name in names if name not in EXCLUDED_DIRECTORIES]
            files.extend(Path(directory) / name for name in filenames)
        return sorted(files)


def markdown_targets(text: str):
    """Yield link destinations outside fenced and inline code, including reference definitions."""
    fence = None
    for number, original in enumerate(text.splitlines(), 1):
        marker = re.match(r"^\s{0,3}(`{3,}|~{3,})", original)
        if marker:
            token = marker.group(1)
            if fence is None:
                fence = token
            elif token[0] == fence[0] and len(token) >= len(fence):
                fence = None
            continue
        if fence is not None:
            continue
        line = re.sub(r"(`+).*?\1", lambda match: " " * len(match.group()), original)
        definition = re.match(r"^\s{0,3}\[[^\]\n]+\]:\s*(.*)", line)
        starts = [definition.start(1)] if definition else []
        starts.extend(match.end() for match in re.finditer(r"!?\[[^\]\n]*\]\(", line))
        for start in starts:
            rest = line[start:].lstrip()
            if rest.startswith("<"):
                end = rest.find(">")
                if end > 0:
                    yield number, rest[1:end]
                continue
            depth, end = 0, 0
            while end < len(rest):
                character = rest[end]
                if character == "\\" and end + 1 < len(rest):
                    end += 2
                    continue
                if character == "(":
                    depth += 1
                elif character == ")":
                    if depth == 0:
                        break
                    depth -= 1
                elif character.isspace() and depth == 0:
                    break
                end += 1
            if end:
                yield number, re.sub(r"\\([() ])", r"\1", rest[:end])


def check_markdown(root: Path, files: list[Path]) -> tuple[list[dict], int]:
    errors, local_evidence = [], 0
    for file in files:
        if file.suffix.lower() != ".md" or not file.is_file():
            continue
        relative = file.relative_to(root).as_posix()
        for line, destination in markdown_targets(file.read_text(encoding="utf-8-sig")):
            if not destination or destination.startswith("#"):
                continue
            windows_absolute = bool(re.match(r"^[A-Za-z]:[/\\]", destination))
            if not windows_absolute and re.match(r"^[A-Za-z][A-Za-z0-9+.-]*:", destination):
                continue
            target = unquote(destination.split("#", 1)[0].split("?", 1)[0]).replace("\\", "/")
            path = Path(target)
            absolute = windows_absolute or path.is_absolute()
            resolved = (path if absolute else file.parent / path).resolve()
            try:
                repository_path = resolved.relative_to(root).as_posix()
            except ValueError:
                errors.append({"path": relative, "line": line, "message": "Local link points outside the repository", "target": destination})
                continue
            if repository_path.split("/", 1)[0] in LOCAL_EVIDENCE_DIRECTORIES:
                local_evidence += 1
                continue
            if absolute:
                errors.append({"path": relative, "line": line, "message": "Use a repository-relative link instead of a machine path", "target": destination})
            elif not resolved.exists():
                errors.append({"path": relative, "line": line, "message": "Repository link target does not exist", "target": destination})
    return errors, local_evidence


def digest(file: Path, algorithm: str) -> str:
    result = hashlib.new(algorithm)
    with file.open("rb") as source:
        for block in iter(lambda: source.read(64 * 1024), b""):
            result.update(block)
    return result.hexdigest()


def check_sdk(root: Path) -> list[dict]:
    errors = []

    def require(condition: bool, path: str, message: str):
        if not condition:
            errors.append({"path": path, "message": message})

    def read_json(path: str):
        return json.loads((root / path).read_text(encoding="utf-8-sig"))

    try:
        manifest = read_json("agent-host/vendor/manifest.json")
        filename, version = manifest["filename"], manifest["version"]
        if not isinstance(filename, str) or Path(filename).name != filename or not filename.endswith(".tgz"):
            raise ValueError("Unsafe SDK artifact filename")
        artifact = root / "agent-host/vendor" / filename
        sha256 = digest(artifact, "sha256")
        require(sha256 == manifest["sha256"], "agent-host/vendor/manifest.json", "SDK artifact SHA256 does not match its manifest")
        source = manifest["source"]
        require(source.get("modified") is False and re.fullmatch(r"[a-f0-9]{40}", source.get("commit", "")) is not None,
                "agent-host/vendor/manifest.json", "SDK must identify a committed, unmodified source revision")
        package = read_json("agent-host/package.json")
        pin = "file:vendor/" + filename
        require(package["dependencies"]["@local/agent-foundation"] == pin, "agent-host/package.json", "SDK dependency differs from the verified artifact")
        lock = read_json("agent-host/package-lock.json")["packages"]
        require(lock[""]["dependencies"]["@local/agent-foundation"] == pin, "agent-host/package-lock.json", "Root lockfile SDK pin differs from package.json")
        installed = lock["node_modules/@local/agent-foundation"]
        integrity = "sha512-" + base64.b64encode(bytes.fromhex(digest(artifact, "sha512"))).decode("ascii")
        require(installed["version"] == version and installed["resolved"] == pin and installed["integrity"] == integrity,
                "agent-host/package-lock.json", "SDK lockfile version, source or integrity differs from the artifact")
        checksums = {}
        for line in (root / "agent-host/vendor/SHA256SUMS.txt").read_text(encoding="utf-8").splitlines():
            if not line.strip():
                continue
            checksum, name = line.split(maxsplit=1)
            name = name.removeprefix("*")
            if Path(name).name != name or not re.fullmatch(r"[a-f0-9]{64}", checksum):
                raise ValueError("Unsafe SDK checksum entry")
            checksums[name] = checksum
            require(digest(root / "agent-host/vendor" / name, "sha256") == checksum, "agent-host/vendor/SHA256SUMS.txt", "An SDK checksum entry does not match its file")
        require(checksums.get(filename) == sha256, "agent-host/vendor/SHA256SUMS.txt", "Current SDK artifact is missing from SHA256SUMS")
        consumer = read_json("agent-host/vendor/sdk-consumer-verification.json")
        require(consumer["status"] == "passed" and consumer["version"] == version and consumer["sha256"] == sha256,
                "agent-host/vendor/sdk-consumer-verification.json", "Consumer verification does not cover the current SDK artifact")
        main = (root / "agent-host/src/main.ts").read_text(encoding="utf-8")
        for constant, expected in (("SDK_SHA256", sha256), ("SDK_COMMIT", source["commit"])):
            match = re.search(rf'\b{constant}\s*=\s*"([a-f0-9]+)"', main)
            require(match is not None and match.group(1) == expected, "agent-host/src/main.ts", f"Health metadata {constant} differs from SDK provenance")
        with tarfile.open(artifact, "r:gz") as archive:
            member = archive.extractfile("package/package.json")
            if member is None:
                raise ValueError("SDK package.json is absent")
            metadata = json.load(member)
            require(metadata["name"] == "@local/agent-foundation" and metadata["version"] == version,
                    "agent-host/vendor/manifest.json", "Archived SDK package identity differs from the manifest")
            forbidden = any(name.startswith("package/src/") or name.endswith(".map") for name in archive.getnames())
            require(not forbidden, "agent-host/vendor/manifest.json", "SDK artifact contains implementation source or source maps")
    except (OSError, ValueError, KeyError, TypeError, tarfile.TarError) as error:
        errors.append({"path": "agent-host/vendor", "message": f"Cannot verify SDK provenance ({type(error).__name__})"})
    return errors


def check(root: Path) -> dict:
    files = repository_files(root)
    errors, local_evidence = check_markdown(root, files)
    errors.extend(check_sdk(root))
    return {"markdownFiles": sum(file.suffix.lower() == ".md" and file.is_file() for file in files),
            "localEvidenceLinks": local_evidence, "errors": errors, "passed": not errors}


def main(argv: list[str] | None = None) -> int:
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(encoding="utf-8", errors="replace")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--json", action="store_true", help="Print a machine-readable report")
    args = parser.parse_args(argv)
    report = check(ROOT)
    if args.json:
        print(json.dumps(report, ensure_ascii=False, indent=2))
    else:
        for error in report["errors"]:
            position = f":{error['line']}" if "line" in error else ""
            print(f"{error['path']}{position}: {error['message']}" + (f" ({error['target']})" if "target" in error else ""))
        print(f"Repository checks {'passed' if report['passed'] else 'failed'}: {report['markdownFiles']} Markdown files; "
              f"{report['localEvidenceLinks']} local-only evidence links; SDK provenance checked")
    return 0 if report["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
