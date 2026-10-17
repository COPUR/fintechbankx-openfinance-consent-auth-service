#!/usr/bin/env bash
# secret-pattern-scan.sh [root]
#
# The governance publication-guardrails secret-pattern scan (the pattern and the placeholder
# filter of the enterprise-architecture repo's publication-guardrails.yml), with two scoped
# exclusions. First, the column name of the released internal_system_secrets table (the key that names a secret, not a secret value) is exempt
# only as that whole word and only in the files listed in COLUMN_FILES, which hold that
# column. Second, LINE_EXEMPT lists single lines that name a password without holding a value
# (a variable read from the environment, a null check, a schema property, the empty H2 test
# password); each is one file and the whole line, so a value added to that file still fails.
# Every other match in those files, and every match anywhere else, still fails.
# scripts/ci/secret-pattern-scan-test.sh proves both.
# Exits 0 when nothing is found, 1 on a finding (each printed), 2 when ripgrep fails.
set -euo pipefail
cd "${1:-.}"

PATTERN='BEGIN (RSA|EC|OPENSSH|PRIVATE KEY)|AKIA[0-9A-Z]{16}|ghp_[A-Za-z0-9]{36}|github_pat_[A-Za-z0-9_]{20,}|secret[_-]?key|password\s*[:=]'
# A password set to a placeholder (<...>, ${...}, var.name) or a boolean switch is not a secret.
PLACEHOLDER='password\s*[:=]\s*["\x27]?(<|\$\{|var\.|(true|false)\b)'
# The column name as a whole word (written with a class, so this file does not match the pattern).
COLUMN='\bsecret[_]key\b'
COLUMN_FILES=(
  # The released schema and its JPA mapping.
  src/main/resources/db/migration/V1__create_consent_authorization_schema.sql
  src/main/java/com/enterprise/openfinance/consentauthorization/infrastructure/jwtlifecycle/persistence/InternalSystemSecretJpaEntity.java
  # The data-split backfill, which copies the same column from the monolith, and its rehearsal.
  db/backfill/01_create_stage_tables.sql
  db/backfill/02_transform_into_consent_service.sql
  db/backfill/03_reconcile.sql
  db/backfill/run-backfill.sh
  db/backfill/test/monolith_fixture.sql
  scripts/migration/verify-backfill.sh
)
# <file>|<whole-line regex>. Written with classes ([:], [ ]), so this file does not match the pattern.
LINE_EXEMPT=(
  'src/main/java/com/enterprise/openfinance/consentauthorization/infrastructure/persistence/migration/DatabaseMigrationCommand.java|^\s*String password[ ]= required\(env, "FLYWAY_PASSWORD"\);$'
  'src/main/java/com/enterprise/openfinance/consentauthorization/infrastructure/jwtlifecycle/security/ConfiguredInternalCredentialAdapter.java|^\s*if \(username == null \|\| password[ ]== null\) \{$'
  'src/main/resources/openapi/internal-jwt-lifecycle-service.yaml|^\s*password[:]$'
  'src/test/resources/application-test.yml|^\s*password[:] ""$'
)

set +e
hits="$(rg -n --no-heading --with-filename "$PATTERN" . --glob '!**/.git/**' --glob '!**/build/**' --glob '!**/.gradle/**' --glob '!**/node_modules/**')"
rc=$?
set -e
[ "$rc" -le 1 ] || { echo "ripgrep failed ($rc)"; exit 2; }
# Drop placeholder lines, as the governance scan does (rg -v "$PLACEHOLDER").
set +e
hits="$(printf '%s\n' "$hits" | rg -v "$PLACEHOLDER")"
rc=$?
set -e
[ "$rc" -le 1 ] || { echo "ripgrep failed ($rc)"; exit 2; }

findings=0
exempt=0
line_exempt=0
while IFS= read -r hit; do
  [ -n "$hit" ] || continue
  hit="${hit#./}"
  file="${hit%%:*}"
  rest="${hit#*:}"
  text="${rest#*:}"
  for entry in "${LINE_EXEMPT[@]}"; do
    if [ "$file" = "${entry%%|*}" ] && printf '%s\n' "$text" | rg -q -- "${entry#*|}"; then
      line_exempt=$((line_exempt + 1))
      continue 2
    fi
  done
  for allowed in "${COLUMN_FILES[@]}"; do
    if [ "$file" = "$allowed" ]; then
      # Drop the column name only; whatever still matches is a finding.
      if ! printf '%s\n' "$text" | sed -E "s/${COLUMN}//g" | rg -q "$PATTERN"; then
        exempt=$((exempt + 1))
        continue 2
      fi
      break
    fi
  done
  echo "$hit"
  findings=$((findings + 1))
done <<< "$hits"

echo "secret-pattern-scan: $findings finding(s), $exempt line(s) exempt as the released column name, $line_exempt listed line(s) exempt"
if [ "$findings" -gt 0 ]; then
  echo "Potential secret pattern detected"
  exit 1
fi
