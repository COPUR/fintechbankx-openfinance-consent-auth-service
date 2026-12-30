"""Workflow runner guardrail tests enforcing free-only, visibility-based CI selection (OPF-113)."""

from __future__ import annotations

import json
import pathlib
import re
import unittest
from typing import Any

ROOT = pathlib.Path(__file__).resolve().parents[2]
WORKFLOWS_DIR = ROOT / ".github" / "workflows"

LISTED_WORKFLOW_JOB_COUNTS: dict[str, int] = {
    "deployability.yml": 4,
    "publication-guardrails.yml": 3,
    "required-gates.yml": 3,
}

PUBLIC_FREE_RUNNER = "ubuntu-latest"
PRIVATE_FREE_RUNNER_LABELS = ["self-hosted", "linux", "copur-free"]

RUNS_ON_LINE_RE = re.compile(r"^\s*runs-on:\s*(.+?)\s*$")
EXPR_RE = re.compile(r"^\$\{\{\s*(.+?)\s*\}\}$")
FROM_JSON_RE = re.compile(r"^fromJSON\(\s*(.+)\s*\)$")
STRING_LITERAL_RE = re.compile(r"^'([^']*)'$|^\"([^\"]*)\"$")

FORBIDDEN_PAID_OR_NONSTANDARD_TOKENS = (
    "macos-",
    "windows-",
    "-arm",
    "-4-cores",
    "-8-cores",
    "-16-cores",
    "-32-cores",
    "-64-cores",
    "-large",
    "-xlarge",
    "gpu",
)

REQUIRED_WORKFLOW_SNIPPETS: dict[str, tuple[str, ...]] = {
    "deployability.yml": (
        "name: Deployability",
        "pull_request:",
        "push:",
        "branches: [main, dev, staging]",
        "name: deploy/container-image",
        "name: deploy/helm",
        "name: deploy/terraform",
        "name: deploy/data-split-rehearsal",
        "scripts/ci/helm-chart-checks.sh",
        "scripts/migration/verify-backfill.sh",
    ),
    "publication-guardrails.yml": (
        "name: publication-guardrails",
        "pull_request:",
        "push:",
        'branches: ["main", "dev", "staging"]',
        "local-path-leak-check:",
        "secret-pattern-scan:",
        "readme-doc-link-check:",
        "scripts/ci/check-guardrail-fixtures.sh",
        "scripts/ci/check-guardrail-exemptions.sh",
    ),
    "required-gates.yml": (
        "name: Required Gates",
        "pull_request:",
        "push:",
        "branches: [main, dev, staging]",
        "name: ci/build",
        "name: ci/test",
        "name: ci/security",
        "ADR-029 - behaviour changes ship with tests",
        "$GRADLE --no-daemon check",
        "scripts/ci/oasdiff-breaking.sh",
        "scripts/ci/fapi-dpop-guard.sh",
        "scripts/ci/asyncapi-gate.sh",
        "gitleaks detect",
    ),
}


def _eval_gh_atom(atom: str, *, is_private: bool, repo_vars: dict[str, str]) -> Any:
    token = atom.strip()
    if token == "github.event.repository.private":
        return is_private
    if token == "!github.event.repository.private":
        return not is_private
    if token.startswith("vars."):
        return repo_vars.get(token[len("vars.") :], "")
    str_match = STRING_LITERAL_RE.match(token)
    if str_match:
        return str_match.group(1) if str_match.group(1) is not None else str_match.group(2)
    from_json_match = FROM_JSON_RE.match(token)
    if from_json_match:
        inner = _eval_gh_expression(from_json_match.group(1), is_private=is_private, repo_vars=repo_vars)
        return json.loads(inner)
    raise ValueError(f"Unsupported GitHub Actions expression atom: {token!r}")


def _split_top_level(expr: str, op: str) -> list[str]:
    parts: list[str] = []
    depth = 0
    quote: str | None = None
    buf: list[str] = []
    idx = 0
    while idx < len(expr):
        ch = expr[idx]
        if quote is not None:
            buf.append(ch)
            if ch == quote:
                quote = None
            idx += 1
            continue
        if ch in ("'", '"'):
            quote = ch
            buf.append(ch)
            idx += 1
            continue
        if ch == "(":
            depth += 1
            buf.append(ch)
            idx += 1
            continue
        if ch == ")":
            depth -= 1
            buf.append(ch)
            idx += 1
            continue
        if depth == 0 and expr.startswith(op, idx):
            parts.append("".join(buf).strip())
            buf = []
            idx += len(op)
            continue
        buf.append(ch)
        idx += 1
    parts.append("".join(buf).strip())
    return parts


def _eval_gh_expression(expr: str, *, is_private: bool, repo_vars: dict[str, str]) -> Any:
    or_terms = _split_top_level(expr, "||")
    if len(or_terms) > 1:
        result: Any = False
        for term in or_terms:
            result = _eval_gh_expression(term, is_private=is_private, repo_vars=repo_vars)
            if result:
                return result
        return result

    and_terms = _split_top_level(expr, "&&")
    if len(and_terms) > 1:
        result = True
        for term in and_terms:
            result = _eval_gh_expression(term, is_private=is_private, repo_vars=repo_vars)
            if not result:
                return result
        return result

    return _eval_gh_atom(expr, is_private=is_private, repo_vars=repo_vars)


def evaluate_runs_on(raw_value: str, *, is_private: bool, repo_vars: dict[str, str] | None = None) -> Any:
    """Evaluate a workflow job runs-on scalar, inline list, or GitHub Actions expression."""
    cleaned = raw_value.split(" #", 1)[0].strip()
    env_vars = repo_vars or {}
    expr_match = EXPR_RE.match(cleaned)
    if expr_match:
        return _eval_gh_expression(expr_match.group(1), is_private=is_private, repo_vars=env_vars)
    if cleaned.startswith("[") and cleaned.endswith("]"):
        return [part.strip().strip("'\"") for part in cleaned[1:-1].split(",") if part.strip()]
    return cleaned.strip("'\"")


def extract_runs_on_values(workflow_text: str) -> list[str]:
    return [match.group(1).strip() for line in workflow_text.splitlines() if (match := RUNS_ON_LINE_RE.match(line))]


def validate_runs_on_policy(raw_value: str) -> list[str]:
    """Validate that runs-on selects ubuntu-latest when public and copur-free when private."""
    errors: list[str] = []
    lowered = raw_value.lower()
    for bad_token in FORBIDDEN_PAID_OR_NONSTANDARD_TOKENS:
        if bad_token in lowered:
            errors.append(f"Forbidden paid or nonstandard runner token '{bad_token}' in runs-on: {raw_value}")

    public_scenarios = [
        ("public/no-vars", {}),
        ("public/with-CI_RUNNER=fbx-ci", {"CI_RUNNER": "fbx-ci"}),
        ("public/with-CI_RUNNER=self-hosted", {"CI_RUNNER": "self-hosted"}),
    ]
    for label, repo_vars in public_scenarios:
        try:
            resolved = evaluate_runs_on(raw_value, is_private=False, repo_vars=repo_vars)
        except Exception as exc:  # noqa: BLE001
            errors.append(f"{label}: failed to evaluate runs-on ({exc})")
            continue
        if isinstance(resolved, list):
            errors.append(f"{label}: public runner must be unwrapped string '{PUBLIC_FREE_RUNNER}', got list {resolved}")
        elif resolved != PUBLIC_FREE_RUNNER:
            errors.append(f"{label}: expected '{PUBLIC_FREE_RUNNER}', got {resolved!r}")

    for label, repo_vars in (("private/no-vars", {}), ("private/with-CI_RUNNER=fbx-ci", {"CI_RUNNER": "fbx-ci"})):
        try:
            private_resolved = evaluate_runs_on(raw_value, is_private=True, repo_vars=repo_vars)
        except Exception as exc:  # noqa: BLE001
            errors.append(f"{label}: failed to evaluate runs-on ({exc})")
        else:
            if private_resolved != PRIVATE_FREE_RUNNER_LABELS:
                errors.append(f"{label}: expected {PRIVATE_FREE_RUNNER_LABELS}, got {private_resolved!r}")

    return errors


class WorkflowRunnersTest(unittest.TestCase):
    def test_all_10_jobs_across_3_listed_workflows_follow_visibility_runner_policy(self) -> None:
        total_jobs = 0
        for wf_name, expected_jobs in LISTED_WORKFLOW_JOB_COUNTS.items():
            wf_path = WORKFLOWS_DIR / wf_name
            self.assertTrue(wf_path.is_file(), f"Missing listed workflow: {wf_name}")
            content = wf_path.read_text(encoding="utf-8")
            runs_on_values = extract_runs_on_values(content)
            self.assertEqual(
                len(runs_on_values),
                expected_jobs,
                f"{wf_name}: expected {expected_jobs} jobs, found {len(runs_on_values)}",
            )
            total_jobs += len(runs_on_values)
            for idx, raw_runs_on in enumerate(runs_on_values, start=1):
                errors = validate_runs_on_policy(raw_runs_on)
                self.assertEqual(errors, [], f"{wf_name} job #{idx} violated runner policy: {errors}")
        self.assertEqual(total_jobs, 10, "Expected 10 total jobs across the 3 listed workflows")

    def test_listed_workflows_preserve_triggers_gates_tests_and_security_scans(self) -> None:
        for wf_name, snippets in REQUIRED_WORKFLOW_SNIPPETS.items():
            wf_path = WORKFLOWS_DIR / wf_name
            self.assertTrue(wf_path.is_file(), f"Missing listed workflow: {wf_name}")
            content = wf_path.read_text(encoding="utf-8")
            for snippet in snippets:
                self.assertIn(snippet, content, f"{wf_name}: missing preserved trigger/gate snippet: {snippet}")

    def test_positive_visibility_expression_passes_policy(self) -> None:
        expr = "${{ github.event.repository.private && fromJSON('[\"self-hosted\",\"linux\",\"copur-free\"]') || 'ubuntu-latest' }}"
        self.assertEqual(validate_runs_on_policy(expr), [])
        self.assertEqual(evaluate_runs_on(expr, is_private=False, repo_vars={"CI_RUNNER": "fbx-ci"}), "ubuntu-latest")
        self.assertEqual(
            evaluate_runs_on(expr, is_private=True, repo_vars={"CI_RUNNER": "fbx-ci"}),
            ["self-hosted", "linux", "copur-free"],
        )

    def test_negative_cases_reject_ci_runner_var_paid_nonstandard_and_wrapped_runners(self) -> None:
        invalid_candidates = [
            "${{ vars.CI_RUNNER || 'ubuntu-latest' }}",
            "ubuntu-latest",
            "ubuntu-24.04-arm",
            "ubuntu-latest-4-cores",
            "macos-15-large",
            "windows-latest",
            '["self-hosted", "ubuntu-latest"]',
            '["self-hosted", "linux", "copur-free"]',
            "${{ github.event.repository.private && fromJSON('[\"self-hosted\",\"linux\",\"copur-free\"]') || fromJSON('[\"self-hosted\",\"ubuntu-latest\"]') }}",
            "${{ github.event.repository.private && fromJSON('[\"self-hosted\",\"linux\",\"paid-runner\"]') || 'ubuntu-latest' }}",
            "${{ github.event.repository.private && fromJSON('[\"self-hosted\",\"linux\",\"copur-free\"]') || 'macos-latest' }}",
        ]
        for candidate in invalid_candidates:
            with self.subTest(runs_on=candidate):
                errors = validate_runs_on_policy(candidate)
                self.assertTrue(errors, f"Expected policy rejection for {candidate!r}")


if __name__ == "__main__":
    unittest.main()
