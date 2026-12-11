"""Offline regression tests for fail-closed CI gates; no Android SDK or keys needed."""
import hashlib
import importlib.util
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
import zipfile

SPEC = importlib.util.spec_from_file_location("ci_verify", Path(__file__).with_name("ci_verify.py"))
ci = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(ci)


class GateTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.junit = self.root / "test-results/testDebugUnitTest/TEST-one.xml"
        self.junit.parent.mkdir(parents=True)
        self.junit.write_text('<testsuite tests="1" failures="0" errors="0"><testcase name="ok"/></testsuite>')
        (self.root / "reports").mkdir()
        self.lint = self.root / "reports/lint-results-debug.xml"
        self.lint.write_text("<issues/>")

    def gate(self):
        ci.reports(self.root, ["debug"])

    def test_valid_reports(self):
        self.gate()

    def test_missing_junit(self):
        self.junit.unlink()
        with self.assertRaises(ValueError): self.gate()

    def test_empty_junit(self):
        self.junit.write_text("<testsuite/>")
        with self.assertRaises(ValueError): self.gate()

    def test_all_junit_skipped(self):
        self.junit.write_text("<testsuite><testcase><skipped/></testcase></testsuite>")
        with self.assertRaises(ValueError): self.gate()

    def test_wrong_junit_root_with_testcase(self):
        self.junit.write_text("<invalid><testcase/></invalid>")
        with self.assertRaises(ValueError): self.gate()

    def test_corrupt_reports(self):
        for report in (self.junit, self.lint):
            with self.subTest(report=report.name):
                original = report.read_text()
                report.write_text("<broken")
                with self.assertRaises(ET.ParseError): self.gate()
                report.write_text(original)

    def test_failed_or_errored_junit(self):
        for kind in ("failure", "error"):
            with self.subTest(kind=kind):
                self.junit.write_text(f"<testsuite><testcase><{kind}/></testcase></testsuite>")
                with self.assertRaises(ValueError): self.gate()

    def test_failed_junit_count_without_element(self):
        for count in ("failures", "errors"):
            with self.subTest(count=count):
                self.junit.write_text(f'<testsuite {count}="1"><testcase/></testsuite>')
                with self.assertRaises(ValueError): self.gate()

    def test_missing_lint(self):
        self.lint.unlink()
        with self.assertRaises(OSError): self.gate()

    def test_empty_lint_file(self):
        self.lint.write_text("")
        with self.assertRaises(ET.ParseError): self.gate()

    def test_wrong_lint_root(self):
        self.lint.write_text("<not-issues/>")
        with self.assertRaises(ValueError): self.gate()

    def test_lint_error_and_fatal(self):
        for severity in ("Error", "Fatal"):
            with self.subTest(severity=severity):
                self.lint.write_text(f'<issues><issue id="bad" severity="{severity}"/></issues>')
                with self.assertRaises(ValueError): self.gate()


class ArchiveTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.source = self.root / "apk"
        self.source.mkdir()
        self.metadata = self.source / "output-metadata.json"
        self.metadata.write_text(json.dumps({"version": 3, "elements": [
            {"filters": [{"filterType": "ABI", "value": abi}],
             "outputFile": f"app-{abi}-release.apk"} for abi in ("arm64-v8a", "x86_64")]}))
        self.mapping = self.root / "mapping"
        self.mapping.mkdir()
        (self.mapping / "mapping.txt").write_text("example -> a:\n")
        self.args = SimpleNamespace(apk_dir=str(self.source), dest=str(self.root / "out"),
                                    mode="full", build_type="release", mapping=str(self.mapping))
        self.mock = patch.object(ci.subprocess, "check_output", return_value="fixture-commit\n")
        self.mock.start()
        self.addCleanup(self.mock.stop)

    def fixtures(self, kernel):
        for abi in ("arm64-v8a", "x86_64"):
            with zipfile.ZipFile(self.source / f"app-{abi}-release.apk", "w") as apk:
                apk.writestr("AndroidManifest.xml", "fixture")
                apk.writestr(f"lib/{abi}/libhev-socks5-tunnel.so", "fixture")
                if kernel: apk.writestr(f"lib/{abi}/libmihomo.so", "fixture")

    def test_full_lite_success_and_actual_hashes(self):
        for mode in ("full", "lite"):
            with self.subTest(mode=mode):
                self.fixtures(mode == "full")
                self.args.mode = mode
                self.args.dest = str(self.root / mode)
                ci.archive(self.args)
                dest = Path(self.args.dest)
                self.assertTrue((dest / "mapping/mapping.txt").is_file())
                self.assertEqual(json.loads((dest / "ci-metadata.json").read_text())["mode"], mode)
                sums = (dest / "SHA256SUMS.txt").read_text().splitlines()
                self.assertEqual(len(sums), 5)
                for entry in sums:
                    digest, name = entry.split("  ", 1)
                    self.assertEqual(digest, hashlib.sha256((dest / name).read_bytes()).hexdigest())
                self.assertFalse(any(p.suffix in (".jks", ".keystore") for p in dest.rglob("*")))

    def test_missing_apks(self):
        with self.assertRaises(ValueError): ci.archive(self.args)

    def test_missing_one_abi(self):
        self.fixtures(True)
        (self.source / "app-x86_64-release.apk").unlink()
        with self.assertRaises(ValueError): ci.archive(self.args)

    def test_corrupt_apk(self):
        self.fixtures(True)
        (self.source / "app-arm64-v8a-release.apk").write_text("not a zip")
        with self.assertRaises(zipfile.BadZipFile): ci.archive(self.args)

    def test_full_missing_kernel(self):
        self.fixtures(False)
        with self.assertRaises(ValueError): ci.archive(self.args)

    def test_lite_contains_kernel(self):
        self.fixtures(True)
        self.args.mode = "lite"
        with self.assertRaises(ValueError): ci.archive(self.args)

    def test_missing_mapping(self):
        self.fixtures(True)
        (self.mapping / "mapping.txt").unlink()
        with self.assertRaises(ValueError): ci.archive(self.args)

    def test_missing_output_metadata(self):
        self.fixtures(True)
        (self.source / "output-metadata.json").unlink()
        with self.assertRaises(OSError): ci.archive(self.args)

    def test_foreign_abi_native_entry(self):
        self.fixtures(True)
        with zipfile.ZipFile(self.source / "app-arm64-v8a-release.apk", "a") as apk:
            apk.writestr("lib/x86_64/libmihomo.so", "fixture")
        with self.assertRaises(ValueError): ci.archive(self.args)

    def test_empty_native_entry(self):
        self.fixtures(True)
        with zipfile.ZipFile(self.source / "app-arm64-v8a-release.apk", "a") as apk:
            apk.writestr("lib/arm64-v8a/libempty.so", "")
        with self.assertRaises(ValueError): ci.archive(self.args)

    def test_metadata_abi_mismatch(self):
        self.fixtures(True)
        data = json.loads(self.metadata.read_text())
        data["elements"][0]["filters"][0]["value"] = "x86_64"
        self.metadata.write_text(json.dumps(data))
        with self.assertRaises(ValueError): ci.archive(self.args)

    def test_metadata_filename_mismatch(self):
        self.fixtures(True)
        data = json.loads(self.metadata.read_text())
        data["elements"][0]["outputFile"] = "missing.apk"
        self.metadata.write_text(json.dumps(data))
        with self.assertRaises(ValueError): ci.archive(self.args)

    def test_metadata_missing_elements(self):
        self.fixtures(True)
        self.metadata.write_text("{}")
        with self.assertRaises(ValueError): ci.archive(self.args)

    def test_refuse_archive_overwrite(self):
        self.fixtures(True)
        ci.archive(self.args)
        with self.assertRaises(ValueError): ci.archive(self.args)


if __name__ == "__main__":
    unittest.main()
