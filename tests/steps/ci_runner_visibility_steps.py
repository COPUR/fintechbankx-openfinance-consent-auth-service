"""Executable Cucumber/Gherkin step definitions for OPF-113 visibility-based CI runner selection."""

from __future__ import annotations

import pathlib
import re
import sys
from dataclasses import dataclass, field
from typing import Any, Callable

ROOT = pathlib.Path(__file__).resolve().parents[2]
if str(ROOT / "scripts" / "ci") not in sys.path:
    sys.path.insert(0, str(ROOT / "scripts" / "ci"))

import test_workflow_runners as runner_policy  # noqa: E402

StepHandler = Callable[..., None]


@dataclass
class ScenarioContext:
    visibility: str | None = None
    repo_vars: dict[str, str] = field(default_factory=dict)
    workflow_texts: dict[str, str] = field(default_factory=dict)
    raw_runs_on_by_workflow: dict[str, list[str]] = field(default_factory=dict)
    evaluated_results: list[tuple[str, int, Any]] = field(default_factory=list)
    policy_errors: list[str] = field(default_factory=list)
    negative_rejections: list[tuple[str, list[str]]] = field(default_factory=list)


STEP_REGISTRY: list[tuple[str, re.Pattern[str], StepHandler]] = []


def _register(keyword: str, pattern: str) -> Callable[[StepHandler], StepHandler]:
    compiled = re.compile(pattern)

    def decorator(func: StepHandler) -> StepHandler:
        STEP_REGISTRY.append((keyword, compiled, func))
        return func

    return decorator


def given(pattern: str) -> Callable[[StepHandler], StepHandler]:
    return _register("Given", pattern)


def when(pattern: str) -> Callable[[StepHandler], StepHandler]:
    return _register("When", pattern)


def then(pattern: str) -> Callable[[StepHandler], StepHandler]:
    return _register("Then", pattern)


def _load_listed_workflows(ctx: ScenarioContext) -> None:
    ctx.workflow_texts = {}
    ctx.raw_runs_on_by_workflow = {}
    for wf_name, expected_jobs in runner_policy.LISTED_WORKFLOW_JOB_COUNTS.items():
        wf_path = ROOT / ".github" / "workflows" / wf_name
        assert wf_path.is_file(), f"Missing listed workflow: {wf_name}"
        text = wf_path.read_text(encoding="utf-8")
        runs_on = runner_policy.extract_runs_on_values(text)
        assert len(runs_on) == expected_jobs, f"{wf_name}: expected {expected_jobs} jobs, found {len(runs_on)}"
        ctx.workflow_texts[wf_name] = text
        ctx.raw_runs_on_by_workflow[wf_name] = runs_on


@given(r'^visibility is "public" and variable "([^"]+)" is "([^"]+)"$')
def step_given_public_with_var(ctx: ScenarioContext, var_name: str, var_value: str) -> None:
    ctx.visibility = "public"
    ctx.repo_vars = {var_name: var_value}


@given(r'^visibility is "private"$')
def step_given_private(ctx: ScenarioContext) -> None:
    ctx.visibility = "private"
    ctx.repo_vars = {"CI_RUNNER": "fbx-ci"}


@given(r"^deployability\.yml, publication-guardrails\.yml, and required-gates\.yml are audited$")
def step_given_three_workflows_audited(ctx: ScenarioContext) -> None:
    _load_listed_workflows(ctx)


@when(r"^GitHub Actions evaluates runs-on for the 10 jobs in the 3 listed workflows$")
def step_when_evaluate_10_jobs(ctx: ScenarioContext) -> None:
    _load_listed_workflows(ctx)
    is_private = ctx.visibility == "private"
    ctx.evaluated_results = []
    for wf_name, runs_on_list in ctx.raw_runs_on_by_workflow.items():
        for idx, raw in enumerate(runs_on_list, start=1):
            resolved = runner_policy.evaluate_runs_on(raw, is_private=is_private, repo_vars=ctx.repo_vars)
            ctx.evaluated_results.append((wf_name, idx, resolved))
    assert len(ctx.evaluated_results) == 10, f"Expected 10 evaluated jobs, got {len(ctx.evaluated_results)}"


@when(r"^the runner guardrail and Cucumber suites run$")
def step_when_guardrail_and_cucumber_run(ctx: ScenarioContext) -> None:
    ctx.policy_errors = []
    for wf_name, runs_on_list in ctx.raw_runs_on_by_workflow.items():
        for idx, raw in enumerate(runs_on_list, start=1):
            for err in runner_policy.validate_runs_on_policy(raw):
                ctx.policy_errors.append(f"{wf_name} job #{idx}: {err}")

    invalid_candidates = [
        "${{ vars.CI_RUNNER || 'ubuntu-latest' }}",
        "ubuntu-24.04-arm",
        "ubuntu-latest-4-cores",
        "macos-15-large",
        "windows-latest",
        '["self-hosted", "ubuntu-latest"]',
    ]
    ctx.negative_rejections = [
        (candidate, runner_policy.validate_runs_on_policy(candidate)) for candidate in invalid_candidates
    ]


@then(r'^every job resolves to "ubuntu-latest" unwrapped from any self-hosted list$')
def step_then_every_job_ubuntu_latest_unwrapped(ctx: ScenarioContext) -> None:
    assert len(ctx.evaluated_results) == 10, f"Expected 10 job evaluations, got {len(ctx.evaluated_results)}"
    for wf_name, idx, resolved in ctx.evaluated_results:
        assert not isinstance(resolved, list), f"{wf_name} job #{idx}: ubuntu-latest wrapped in list {resolved!r}"
        assert resolved == "ubuntu-latest", f"{wf_name} job #{idx}: expected 'ubuntu-latest', got {resolved!r}"


@then(r"^zero listed jobs select a self-hosted or paid runner$")
def step_then_zero_self_hosted_or_paid(ctx: ScenarioContext) -> None:
    for wf_name, runs_on_list in ctx.raw_runs_on_by_workflow.items():
        for idx, raw in enumerate(runs_on_list, start=1):
            for vars_case in ({}, {"CI_RUNNER": "fbx-ci"}):
                resolved = runner_policy.evaluate_runs_on(raw, is_private=False, repo_vars=vars_case)
                assert resolved == "ubuntu-latest", f"{wf_name} job #{idx}: public job resolved to {resolved!r}"
                assert not isinstance(resolved, list), f"{wf_name} job #{idx}: public job returned list {resolved!r}"


@then(r'^every job resolves to \["self-hosted", "linux", "copur-free"\]$')
def step_then_every_job_copur_free(ctx: ScenarioContext) -> None:
    assert len(ctx.evaluated_results) == 10, f"Expected 10 job evaluations, got {len(ctx.evaluated_results)}"
    for wf_name, idx, resolved in ctx.evaluated_results:
        assert resolved == ["self-hosted", "linux", "copur-free"], (
            f"{wf_name} job #{idx}: expected ['self-hosted', 'linux', 'copur-free'], got {resolved!r}"
        )


@then(r"^repo variables and runner registrations stay unchanged$")
def step_then_repo_vars_and_runners_unchanged(ctx: ScenarioContext) -> None:
    for wf_name, text in ctx.workflow_texts.items():
        assert "vars.CI_RUNNER" not in text, f"{wf_name} must not depend on mutable CI_RUNNER repository variable"
        assert "actions/runners/registration-token" not in text, f"{wf_name} must not register runners"
        assert "gh variable set" not in text, f"{wf_name} must not edit repository variables"


@then(r"^zero listed jobs select self-hosted while public$")
def step_then_zero_self_hosted_while_public(ctx: ScenarioContext) -> None:
    assert ctx.policy_errors == [], f"Listed workflows failed visibility runner policy: {ctx.policy_errors}"
    for candidate, errors in ctx.negative_rejections:
        assert errors, f"Expected invalid runner candidate {candidate!r} to be rejected"


@then(r"^all triggers, gates, tests, checks, coverage, and security scans remain intact$")
def step_then_all_gates_intact(ctx: ScenarioContext) -> None:
    for wf_name, snippets in runner_policy.REQUIRED_WORKFLOW_SNIPPETS.items():
        text = ctx.workflow_texts[wf_name]
        for snippet in snippets:
            assert snippet in text, f"{wf_name}: missing preserved trigger/gate snippet: {snippet}"
