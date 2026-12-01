#!/usr/bin/env python3
"""Admit only the latest validated main revision to production."""

import argparse
import os
import re
import subprocess

WORKFLOWS = {"be": "backend-ci.yml", "ai": "prod-ci.yml", "fe": "frontend-ci.yml"}


def verify_release(component, *, image_tag=None, artifact_id=None):
    if component not in WORKFLOWS:
        raise ValueError("Unknown release component")
    repository = "100-hours-a-week/KTB4-17th-" + component.upper()
    revision = os.environ.get("GITHUB_SHA", "")
    workflow = repository + "/.github/workflows/" + WORKFLOWS[component] + "@refs/heads/main"
    if (
        os.environ.get("GITHUB_REF") != "refs/heads/main"
        or os.environ.get("GITHUB_EVENT_NAME") not in ("push", "workflow_dispatch")
        or os.environ.get("GITHUB_REPOSITORY") != repository
        or os.environ.get("GITHUB_WORKFLOW_REF") != workflow
        or not re.fullmatch(r"[0-9a-f]{40}", revision)
    ):
        raise RuntimeError("Production requires a trusted main workflow")
    if image_tag is not None and image_tag != revision:
        raise RuntimeError("Production image tag must match the validated main SHA")
    if component == "fe" and not re.fullmatch(r"[1-9][0-9]*", artifact_id or ""):
        raise RuntimeError("Frontend requires exactly one positive artifact ID")
    try:
        result = subprocess.run(
            ["gh", "api", "repos/" + repository + "/git/ref/heads/main", "--jq", ".object.sha"],
            capture_output=True,
            text=True,
            check=True,
            timeout=30,
        )
    except (OSError, subprocess.SubprocessError):
        raise RuntimeError("Could not verify current main; production is blocked") from None
    current = result.stdout.strip()
    if not re.fullmatch(r"[0-9a-f]{40}", current) or current != revision:
        raise RuntimeError("Validated revision is no longer current main; production is blocked")
    return revision


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--component", choices=WORKFLOWS, required=True)
    parser.add_argument("--artifact-id")
    arguments = parser.parse_args()
    verify_release(arguments.component, artifact_id=arguments.artifact_id)
    print("Current main revision verified")


if __name__ == "__main__":
    try:
        main()
    except (RuntimeError, ValueError) as error:
        raise SystemExit(str(error)) from None
