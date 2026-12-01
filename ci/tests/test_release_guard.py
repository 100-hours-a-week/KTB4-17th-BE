"""Exercise production release admission with a real command boundary."""

import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
REVISION = "a" * 40
WORKFLOWS = {"be": "backend-ci.yml", "ai": "prod-ci.yml", "fe": "frontend-ci.yml"}


class ReleaseAdmissionTest(unittest.TestCase):
    def invoke(self, component="be", *, changes=None, response=None, exit_code=0, artifact_id=None):
        with tempfile.TemporaryDirectory() as directory:
            directory = Path(directory)
            executable = directory / "gh"
            executable.write_text(
                "#!" + sys.executable + "\n"
                "import os, pathlib, sys\n"
                "pathlib.Path(os.environ['GUARD_CALLS']).write_text(' '.join(sys.argv[1:]))\n"
                "print(os.environ['GUARD_RESPONSE'])\n"
                "raise SystemExit(int(os.environ['GUARD_EXIT']))\n"
            )
            executable.chmod(0o700)
            repository = "100-hours-a-week/KTB4-17th-" + component.upper()
            environment = {
                **os.environ,
                "PATH": str(directory) + os.pathsep + os.environ.get("PATH", ""),
                "GITHUB_REF": "refs/heads/main",
                "GITHUB_EVENT_NAME": "push",
                "GITHUB_SHA": REVISION,
                "GITHUB_REPOSITORY": repository,
                "GITHUB_WORKFLOW_REF": repository + "/.github/workflows/" + WORKFLOWS[component] + "@refs/heads/main",
                "GUARD_CALLS": str(directory / "calls"),
                "GUARD_RESPONSE": REVISION if response is None else response,
                "GUARD_EXIT": str(exit_code),
            }
            environment.update(changes or {})
            command = [sys.executable, str(ROOT / "release_guard.py"), "--component", component]
            if artifact_id is not None:
                command.extend(["--artifact-id", artifact_id])
            result = subprocess.run(command, env=environment, capture_output=True, text=True, timeout=10)
            calls = directory / "calls"
            return result, calls.read_text() if calls.exists() else ""

    def test_current_main_is_admitted_for_each_component(self):
        for component in WORKFLOWS:
            with self.subTest(component=component):
                result, calls = self.invoke(component, artifact_id="123" if component == "fe" else None)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertIn("git/ref/heads/main", calls)

    def test_stale_revision_cannot_be_admitted(self):
        result, _ = self.invoke(response="b" * 40)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("current main", result.stderr)

    def test_failed_or_malformed_head_lookup_fails_closed(self):
        for response, exit_code in [("", 0), ("null", 0), ("a" * 40 + "\nb" * 40, 0), (REVISION, 1)]:
            with self.subTest(response=response, exit_code=exit_code):
                result, _ = self.invoke(response=response, exit_code=exit_code)
                self.assertNotEqual(result.returncode, 0)

    def test_untrusted_context_is_rejected_before_network(self):
        for changes in [
            {"GITHUB_REF": "refs/heads/dev"},
            {"GITHUB_EVENT_NAME": "pull_request"},
            {"GITHUB_EVENT_NAME": "workflow_run"},
            {"GITHUB_SHA": ""},
            {"GITHUB_SHA": "invalid"},
            {"GITHUB_REPOSITORY": "someone/another-repo"},
            {"GITHUB_WORKFLOW_REF": "100-hours-a-week/KTB4-17th-BE/.github/workflows/prod-ec2-cd.yml@refs/heads/main"},
        ]:
            with self.subTest(changes=changes):
                result, calls = self.invoke(changes=changes)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(calls, "")

    def test_manual_deploy_uses_the_same_head_check(self):
        result, _ = self.invoke(changes={"GITHUB_EVENT_NAME": "workflow_dispatch"})
        self.assertEqual(result.returncode, 0, result.stderr)
        result, _ = self.invoke(changes={"GITHUB_EVENT_NAME": "workflow_dispatch"}, response="b" * 40)
        self.assertNotEqual(result.returncode, 0)

    def test_frontend_requires_one_positive_artifact_id_before_network(self):
        for artifact_id in [None, "", "0", "-1", "12,13", "12abc", " 12", "12\n"]:
            with self.subTest(artifact_id=artifact_id):
                result, calls = self.invoke("fe", artifact_id=artifact_id)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(calls, "")


if __name__ == "__main__":
    unittest.main()
