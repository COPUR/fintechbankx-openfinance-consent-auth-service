"""Executable Cucumber/Gherkin runner for tests/features/ci_runner_by_repository_visibility.feature."""

from __future__ import annotations

import pathlib
import sys
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from tests.steps.ci_runner_visibility_steps import STEP_REGISTRY, ScenarioContext  # noqa: E402

FEATURE_PATH = ROOT / "tests" / "features" / "ci_runner_by_repository_visibility.feature"


def parse_scenarios(feature_path: pathlib.Path) -> list[tuple[str, list[tuple[str, str]]]]:
    scenarios: list[tuple[str, list[tuple[str, str]]]] = []
    current_name: str | None = None
    current_steps: list[tuple[str, str]] = []
    last_keyword = "Given"

    for raw_line in feature_path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#") or line.startswith("@") or line.startswith("Feature:"):
            continue
        if line.startswith("Scenario:"):
            if current_name is not None:
                scenarios.append((current_name, current_steps))
            current_name = line[len("Scenario:") :].strip()
            current_steps = []
            last_keyword = "Given"
            continue
        for kw in ("Given ", "When ", "Then ", "And ", "But "):
            if line.startswith(kw):
                effective_kw = last_keyword if kw.strip() in ("And", "But") else kw.strip()
                last_keyword = effective_kw
                current_steps.append((effective_kw, line[len(kw) :].strip()))
                break

    if current_name is not None:
        scenarios.append((current_name, current_steps))
    return scenarios


def dispatch_step(ctx: ScenarioContext, keyword: str, text: str) -> None:
    for reg_kw, pattern, handler in STEP_REGISTRY:
        if reg_kw != keyword:
            continue
        match = pattern.match(text)
        if match:
            handler(ctx, *match.groups())
            return
    raise AssertionError(f"Unmapped Gherkin step: {keyword} {text}")


class CiRunnerVisibilityCucumberTest(unittest.TestCase):
    def test_all_gherkin_scenarios_execute_with_bound_steps(self) -> None:
        self.assertTrue(FEATURE_PATH.is_file(), f"Missing feature file: {FEATURE_PATH}")
        scenarios = parse_scenarios(FEATURE_PATH)
        self.assertEqual(len(scenarios), 3, f"Expected 3 scenarios in {FEATURE_PATH.name}")
        for name, steps in scenarios:
            with self.subTest(scenario=name):
                ctx = ScenarioContext()
                self.assertTrue(steps, f"Scenario has no steps: {name}")
                for keyword, text in steps:
                    dispatch_step(ctx, keyword, text)


if __name__ == "__main__":
    unittest.main()
