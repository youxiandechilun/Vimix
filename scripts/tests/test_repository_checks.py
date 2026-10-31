"""Repository checks must catch broken delivery contracts without reading runtime data."""

import base64
import hashlib
import io
import json
from pathlib import Path
import sys
import tarfile
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_repository


class DocumentationLinksTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name).resolve()
        self.document = self.root / "README.md"

    def check(self, content):
        self.document.write_text(content, encoding="utf-8")
        return check_repository.check_markdown(self.root, [self.document])

    def test_real_links_are_checked_but_examples_and_external_destinations_are_not(self):
        (self.root / "guide (one).md").touch()
        errors, _ = self.check('[guide](<guide (one).md#intro>)\n[missing](absent.md)\n'
                              '```md\n[example](not-a-real-file.md)\n```\n'
                              '`[inline example](also-not-real.md)`\n[chat](thread://local)\n[web](https://example.test)\n')
        self.assertEqual(1, len(errors))
        self.assertEqual(2, errors[0]["line"])
        self.assertEqual("absent.md", errors[0]["target"])

    def test_relative_reference_definitions_and_balanced_parentheses_are_supported(self):
        (self.root / "guide(one).md").touch()
        self.assertEqual([], self.check('[guide](guide(one).md "title")\n[guide-ref]: guide(one).md\n')[0])

    def test_existing_absolute_machine_path_is_still_not_portable(self):
        target = self.root / "guide.md"
        target.touch()
        errors, _ = self.check(f'[guide]({target.as_posix()})')
        self.assertEqual(1, len(errors))
        self.assertIn("repository-relative", errors[0]["message"])

    def test_external_local_path_is_rejected_but_local_evidence_is_reported_separately(self):
        errors, local = self.check('[outside](../private.md)\n[evidence](logs/local-check.log)\n')
        self.assertEqual(1, len(errors))
        self.assertEqual(1, local)


class SdkProvenanceTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.vendor = self.root / "agent-host/vendor"
        self.vendor.mkdir(parents=True)
        version, filename, self.commit = "0.14.1", "sdk-fixture.tgz", "a" * 40
        artifact = self.vendor / filename
        with tarfile.open(artifact, "w:gz") as archive:
            data = json.dumps({"name": "@local/agent-foundation", "version": version}).encode()
            member = tarfile.TarInfo("package/package.json")
            member.size = len(data)
            archive.addfile(member, io.BytesIO(data))
        data = artifact.read_bytes()
        self.sha = hashlib.sha256(data).hexdigest()
        self.write("agent-host/vendor/manifest.json", {"filename": filename, "version": version, "sha256": self.sha,
                   "source": {"modified": False, "commit": self.commit}})
        pin = "file:vendor/" + filename
        self.write("agent-host/package.json", {"dependencies": {"@local/agent-foundation": pin}})
        self.write("agent-host/package-lock.json", {"packages": {"": {"dependencies": {"@local/agent-foundation": pin}},
                   "node_modules/@local/agent-foundation": {"version": version, "resolved": pin,
                   "integrity": "sha512-" + base64.b64encode(hashlib.sha512(data).digest()).decode()}}})
        self.write("agent-host/vendor/sdk-consumer-verification.json", {"status": "passed", "version": version, "sha256": self.sha})
        (self.vendor / "SHA256SUMS.txt").write_text(f"{self.sha}  {filename}\n", encoding="utf-8")
        source = self.root / "agent-host/src/main.ts"
        source.parent.mkdir()
        source.write_text(f'const SDK_COMMIT = "{self.commit}";\nconst SDK_SHA256 = "{self.sha}";\n')

    def write(self, path, value):
        (self.root / path).write_text(json.dumps(value), encoding="utf-8")

    def test_consistent_sdk_artifact_and_consumer_contract_pass(self):
        self.assertEqual([], check_repository.check_sdk(self.root))

    def test_stale_checksum_list_is_rejected_even_if_manifest_and_lock_match(self):
        (self.vendor / "SHA256SUMS.txt").write_text("")
        errors = check_repository.check_sdk(self.root)
        self.assertTrue(any("missing from SHA256SUMS" in error["message"] for error in errors))

    def test_changed_artifact_is_rejected_without_importing_or_executing_it(self):
        with (self.vendor / "sdk-fixture.tgz").open("ab") as target:
            target.write(b"changed")
        errors = check_repository.check_sdk(self.root)
        self.assertTrue(any("SHA256 does not match" in error["message"] for error in errors))

    def test_health_metadata_cannot_claim_another_source_commit(self):
        source = self.root / "agent-host/src/main.ts"
        source.write_text(source.read_text().replace(self.commit, "b" * 40))
        errors = check_repository.check_sdk(self.root)
        self.assertTrue(any("SDK_COMMIT" in error["message"] for error in errors))


if __name__ == "__main__":
    unittest.main()
