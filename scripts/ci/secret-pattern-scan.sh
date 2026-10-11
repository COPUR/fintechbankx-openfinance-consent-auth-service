#!/usr/bin/env bash
# secret-pattern-scan.sh [root]
#
# The publication-guardrails secret-pattern scan (.github/workflows/publication-guardrails.yml,
# job secret-pattern-scan), with one scoped exclusion: the column name of the released
# internal_system_secrets table (the key that names a secret, not a secret value) is exempt
# only as that whole word and only in the files listed in COLUMN_FILES, which hold that
# column. Every other match in those files, and every match anywhere else, still fails.
# scripts/ci/secret-pattern-scan-test.sh proves both.
# Exits 0 when nothing is found, 1 on a finding (each printed), 2 when ripgrep fails.
set -euo pipefail
cd "${1:-.}"

PATTERN='BEGIN (RSA|EC|OPENSSH|PRIVATE KEY)|AKIA[0-9A-Z]{16}|ghp_[A-Za-z0-9]{36}|github_pat_[A-Za-z0-9_]{20,}|secret[_-]?key|password\\s*[:=]'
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

set +e
hits="$(rg -n --no-heading --with-filename "$PATTERN" . --glob '!**/.git/**' --glob '!**/build/**' --glob '!**/.gradle/**' --glob '!**/node_modules/**')"
rc=$?
set -e
[ "$rc" -le 1 ] || { echo "ripgrep failed ($rc)"; exit 2; }

findings=0
exempt=0
while IFS= read -r hit; do
  [ -n "$hit" ] || continue
  hit="${hit#./}"
  file="${hit%%:*}"
  rest="${hit#*:}"
  text="${rest#*:}"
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

echo "secret-pattern-scan: $findings finding(s), $exempt line(s) exempt as the released column name"
if [ "$findings" -gt 0 ]; then
  echo "Potential secret pattern detected"
  exit 1
fi
