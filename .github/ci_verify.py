#!/usr/bin/env python3
"""Fail-closed CI report gates and mode-specific APK evidence (standard library only)."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile


def reports(root, lint_variants):
    junit = sorted((root / "test-results/testDebugUnitTest").glob("TEST-*.xml"))
    if not junit:
        raise ValueError("JUnit XML reports are missing")
    tests = 0
    for report in junit:
        tree = ET.parse(report).getroot()
        if tree.tag not in ("testsuite", "testsuites"):
            raise ValueError(f"Unexpected JUnit report format: {report}")
        cases = list(tree.iter("testcase"))
        tests += sum(1 for case in cases if case.find("skipped") is None)
        if any(list(tree.iter(tag)) for tag in ("failure", "error")):
            raise ValueError(f"JUnit failure/error in {report}")
        for suite in tree.iter("testsuite"):
            if int(suite.get("failures", "0")) or int(suite.get("errors", "0")):
                raise ValueError(f"JUnit failure/error count in {report}")
    if not tests:
        raise ValueError("JUnit reports contain zero executed test cases (empty or all skipped)")
    for variant in lint_variants:
        report = root / f"reports/lint-results-{variant}.xml"
        tree = ET.parse(report).getroot()  # Missing or malformed reports fail closed.
        if tree.tag != "issues":
            raise ValueError(f"Unexpected lint report format: {report}")
        errors = [issue.get("id", "unknown") for issue in tree.iter("issue")
                  if issue.get("severity", "").lower() in ("error", "fatal")]
        if errors:
            raise ValueError(f"Lint {variant}: {len(errors)} Error/Fatal issues: {', '.join(errors)}")
    print(f"PASS: {tests} JUnit test cases, zero failures/errors; lint zero Error/Fatal")


def archive(args):
    source, dest = Path(args.apk_dir), Path(args.dest)
    apks = sorted(source.glob("*.apk"))
    if len(apks) != 2:
        raise ValueError(f"Expected exactly two ABI APKs, found {len(apks)} in {source}")
    # AGP BuiltArtifacts output: every APK must have one matching ABI filter.
    metadata_path = source / "output-metadata.json"
    output_metadata = json.loads(metadata_path.read_text(encoding="utf-8"))
    elements = output_metadata.get("elements", [])
    if not isinstance(elements, list) or len(elements) != 2:
        raise ValueError("APK output metadata must contain exactly two elements")
    declared = {}
    for element in elements:
        filters = element.get("filters", [])
        abis = [f.get("value") for f in filters if f.get("filterType") == "ABI"]
        filename = element.get("outputFile")
        if len(abis) != 1 or abis[0] not in ("arm64-v8a", "x86_64"):
            raise ValueError("APK metadata must declare one supported ABI per element")
        if filename not in {p.name for p in apks} or filename in declared:
            raise ValueError("APK metadata outputFile does not match unique APK filenames")
        declared[filename] = abis[0]
    mapping = Path(args.mapping) if args.mapping else None
    if args.build_type == "release" and (mapping is None or not (mapping / "mapping.txt").is_file()):
        raise ValueError("Release R8 mapping.txt is missing")
    # Validate actual contents, not a filename or successful Gradle exit alone.
    seen = set()
    for apk in apks:
        with zipfile.ZipFile(apk) as z:
            names = z.namelist()
            abi = [abi for abi in ("arm64-v8a", "x86_64") if f"-{abi}-" in apk.name]
            if len(abi) != 1 or abi[0] in seen:
                raise ValueError(f"Unexpected or duplicate ABI: {apk.name}")
            if declared[apk.name] != abi[0]:
                raise ValueError(f"APK filename and metadata ABI differ: {apk.name}")
            seen.add(abi[0])
            native = [info for info in z.infolist() if info.filename.startswith("lib/")
                      and not info.is_dir()]
            if not native or any(len(info.filename.split("/")) != 3
                                 or info.filename.split("/")[1] != abi[0] for info in native):
                raise ValueError(f"APK native entries must contain only {abi[0]}: {apk.name}")
            if any(info.file_size == 0 for info in native):
                raise ValueError(f"APK contains empty native entry: {apk.name}")
            required = f"lib/{abi[0]}/libhev-socks5-tunnel.so"
            if required not in names:
                raise ValueError(f"APK missing required native tunnel: {apk.name}")
            kernels = [name for name in names if name.endswith("/libmihomo.so")]
            expected = f"lib/{abi[0]}/libmihomo.so"
            if args.mode == "full" and expected not in kernels:
                raise ValueError(f"Full APK missing {expected}: {apk.name}")
            if args.mode == "lite" and kernels:
                raise ValueError(f"Lite APK still contains libmihomo.so: {apk.name}")
    if dest.exists() and any(dest.iterdir()):
        raise ValueError(f"Refusing to overwrite non-empty archive: {dest}")
    dest.mkdir(parents=True, exist_ok=True)
    for apk in apks:
        shutil.copy2(apk, dest / apk.name)
    shutil.copy2(metadata_path, dest / "output-metadata.json")
    if mapping is not None:
        shutil.copytree(mapping, dest / "mapping")
    metadata = {
        "mode": args.mode, "build_type": args.build_type,
        "commit": subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip(),
        "event_commit": os.environ.get("GITHUB_SHA", "local"),
        "ref": os.environ.get("GITHUB_REF", "local"),
        "run_id": os.environ.get("GITHUB_RUN_ID", "local"),
        "run_attempt": os.environ.get("GITHUB_RUN_ATTEMPT", "local"),
        "lite_property": args.mode == "lite",
    }
    (dest / "ci-metadata.json").write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")
    files = sorted(p for p in dest.rglob("*") if p.is_file())
    checksums = [f"{hashlib.sha256(p.read_bytes()).hexdigest()}  {p.relative_to(dest).as_posix()}\n" for p in files]
    (dest / "SHA256SUMS.txt").write_text("".join(checksums), encoding="utf-8")
    print(f"PASS: archived {args.mode} {args.build_type}: {len(apks)} ABI APKs with metadata and SHA256")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    gate = sub.add_parser("reports")
    gate.add_argument("--build-dir", default="app/build")
    gate.add_argument("--lint", nargs="+", default=["debug", "release"])
    pack = sub.add_parser("archive")
    pack.add_argument("--apk-dir", required=True)
    pack.add_argument("--dest", required=True)
    pack.add_argument("--mode", choices=["full", "lite"], required=True)
    pack.add_argument("--build-type", choices=["debug", "release"], required=True)
    pack.add_argument("--mapping")
    args = parser.parse_args()
    if args.command == "reports":
        reports(Path(args.build_dir), args.lint)
    else:
        archive(args)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, ET.ParseError, zipfile.BadZipFile) as exc:
        print(f"::error::{exc}", file=sys.stderr)
        sys.exit(1)
