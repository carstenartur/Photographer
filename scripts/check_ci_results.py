#!/usr/bin/env python3
"""Report the final result of the core CI jobs."""

import json
import os
import sys


PRODUCT_JOBS = ("java-verify", "frontend-build", "docker-build")


def require_result(needs, name, expected):
    job = needs.get(name)
    if not isinstance(job, dict) or job.get("result") != expected:
        actual = job.get("result") if isinstance(job, dict) else None
        raise ValueError(f"{name} must be {expected}, got {actual or 'missing'}.")
    return job


def check_results(event, needs):
    if not isinstance(needs, dict):
        raise ValueError("CI_NEEDS must be a JSON object.")

    docs_only = "false"
    if event in ("pull_request", "push"):
        classifier = require_result(needs, "change-scope", "success")
        outputs = classifier.get("outputs")
        docs_only = outputs.get("docs_only") if isinstance(outputs, dict) else None
        if docs_only not in ("true", "false"):
            raise ValueError("change-scope must report a valid docs_only value.")
    elif event in ("schedule", "workflow_dispatch"):
        require_result(needs, "change-scope", "skipped")
    else:
        raise ValueError(f"Unsupported CI event: {event!r}.")

    expected = "skipped" if docs_only == "true" else "success"
    for job in PRODUCT_JOBS:
        require_result(needs, job, expected)

    return docs_only == "true"


def main():
    try:
        docs_only = check_results(
            os.environ.get("GITHUB_EVENT_NAME"), json.loads(os.environ["CI_NEEDS"])
        )
    except (KeyError, ValueError) as error:
        print(f"Required checks failed: {error}", file=sys.stderr)
        return 1

    print("Documentation validation passed." if docs_only else "Product verification passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
