@OPF-113 @UC-OPF-03 @OPF-FS-03 @OPF-F11 @p0
Feature: Select free CI runner by repository visibility
  As the owner of the OPF consent auth service repository
  I want CI jobs to select runners by visibility
  So public runs use ubuntu-latest and private runs restore free self-hosted runners

  @p0 @public @happy
  Scenario: Public repo uses ubuntu-latest with CI_RUNNER set
    Given visibility is "public" and variable "CI_RUNNER" is "fbx-ci"
    When GitHub Actions evaluates runs-on for the 10 jobs in the 3 listed workflows
    Then every job resolves to "ubuntu-latest" unwrapped from any self-hosted list
    And zero listed jobs select a self-hosted or paid runner

  @p0 @private @happy
  Scenario: Private repo restores the free self-hosted runner
    Given visibility is "private"
    When GitHub Actions evaluates runs-on for the 10 jobs in the 3 listed workflows
    Then every job resolves to ["self-hosted", "linux", "copur-free"]
    And repo variables and runner registrations stay unchanged

  @p0 @gates @negative
  Scenario: Existing gates, tests, and triggers remain intact
    Given deployability.yml, publication-guardrails.yml, and required-gates.yml are audited
    When the runner guardrail and Cucumber suites run
    Then zero listed jobs select self-hosted while public
    And all triggers, gates, tests, checks, coverage, and security scans remain intact
