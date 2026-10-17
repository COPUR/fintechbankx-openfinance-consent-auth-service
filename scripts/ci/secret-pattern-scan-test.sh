#!/usr/bin/env bash
# secret-pattern-scan-test.sh: cases for scripts/ci/secret-pattern-scan.sh on throwaway trees.
# The released column name passes only as that whole word in the listed files; a secret-looking
# value in those files, the name in another spelling, and the name in any other file (an unlisted
# path or a listed name under another directory) still fail the scan. A literal password value
# fails; a placeholder (<...>, ${...}, var.name) or a boolean switch passes; a listed line passes
# only in its listed file.
# Secret-looking strings are assembled at run time, so this file itself does not match the scan.
set -euo pipefail
scan="$(cd "$(dirname "$0")" && pwd)/secret-pattern-scan.sh"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
v1=src/main/resources/db/migration/V1__create_consent_authorization_schema.sql
entity=src/main/java/com/enterprise/openfinance/consentauthorization/infrastructure/jwtlifecycle/persistence/InternalSystemSecretJpaEntity.java
col="secret""_key"
failed=0

tree() {  # a fresh tree with the column in the migration and the entity
  # mktemp, not a counter: tree runs in a command substitution, so a counter would not advance.
  local t; t="$(mktemp -d "$work/t.XXXXXX")"
  mkdir -p "$t/$(dirname "$v1")" "$t/$(dirname "$entity")"
  printf 'CREATE TABLE internal_system_secrets (\n    %s     VARCHAR(120) NOT NULL UNIQUE\n);\n' "$col" > "$t/$v1"
  printf '    @Column(name = "%s", nullable = false, unique = true, length = 120)\n' "$col" > "$t/$entity"
  echo "$t"
}
must_pass() {
  local desc="$1" t="$2" out
  if out="$(bash "$scan" "$t" 2>&1)"; then echo "passes as expected: $desc"; else echo "FAIL: $desc must pass: $out"; failed=1; fi
}
must_fail() {  # <description> <tree> <text the finding must show>
  local desc="$1" t="$2" expect="$3" out
  if out="$(bash "$scan" "$t" 2>&1)"; then echo "FAIL: $desc must be caught"; failed=1; return; fi
  if ! grep -qF -- "$expect" <<< "$out"; then echo "FAIL: $desc failed without showing '$expect': $out"; failed=1; return; fi
  echo "caught as expected: $desc"
}

t="$(tree)"; must_pass "the column name in the released migration and the JPA entity" "$t"

t="$(tree)"; printf -- '-- seed: aws_access_key_id = %s%s\n' AKIA ABCDEFGHIJKLMNOP >> "$t/$v1"
must_fail "an AWS key id in the listed migration" "$t" "AKIA"

t="$(tree)"; printf '    %s VARCHAR(120)\n' "api_$col" >> "$t/$v1"
must_fail "the name inside a longer identifier (api_<column>) in the listed migration" "$t" "api_$col"

dashed="secret""-key"
t="$(tree)"; printf '    private static final String KEY = "%s";\n' "$dashed" >> "$t/$entity"
must_fail "the name in another spelling (with a dash) in the listed entity" "$t" "$dashed"

t="$(tree)"; printf '    @Column(name = "%s") // %s%s\n' "$col" ghp_ "$(printf 'a%.0s' $(seq 36))" >> "$t/$entity"
must_fail "a token on the same line as the column name in the listed entity" "$t" "ghp_"

t="$(tree)"; mkdir -p "$t/deploy"; printf '%s: s3cr3t\n' "$col" > "$t/deploy/values.yaml"
must_fail "the column name in an unlisted file" "$t" "deploy/values.yaml"

t="$(tree)"; mkdir -p "$t/copy/$(dirname "$v1")"; cp "$t/$v1" "$t/copy/$v1"
must_fail "the listed migration's name under another directory" "$t" "copy/$v1"

t="$(tree)"; printf -- '-----%s %s-----\n' BEGIN 'RSA PRIVATE KEY' > "$t/key.pem"
must_fail "a private key elsewhere" "$t" "key.pem"

pw="pass""word"
t="$(tree)"; mkdir -p "$t/deploy"; printf '%s: hunter2\n' "$pw" > "$t/deploy/values.yaml"
must_fail "a literal password value" "$t" "hunter2"

t="$(tree)"; mkdir -p "$t/deploy"; printf '%s: trueSecret\n' "$pw" > "$t/deploy/values.yaml"
must_fail "a literal password value that starts with true" "$t" "trueSecret"

t="$(tree)"; mkdir -p "$t/deploy"; printf '%s: <set-me>\n' "$pw" > "$t/deploy/values.yaml"
must_pass "a password set to an angle-bracket placeholder" "$t"

t="$(tree)"; mkdir -p "$t/deploy"; printf '%s: ${DB_PASSWORD}\n' "$pw" > "$t/deploy/values.yaml"
must_pass "a password set to a \${...} placeholder" "$t"

t="$(tree)"; mkdir -p "$t/deploy"; printf '  %s = var.db_password\n' "$pw" > "$t/deploy/main.tf"
must_pass "a password set to a Terraform variable" "$t"

t="$(tree)"; mkdir -p "$t/deploy"; printf '  manage_master_user_%s = true\n' "$pw" > "$t/deploy/main.tf"
must_pass "a boolean password switch (manage_master_user_<password> = true)" "$t"

yml=src/test/resources/application-test.yml
t="$(tree)"; mkdir -p "$t/$(dirname "$yml")"; printf '    %s: ""\n' "$pw" > "$t/$yml"
must_pass "the empty H2 password, a listed line in its listed file" "$t"

t="$(tree)"; mkdir -p "$t/$(dirname "$yml")"; printf '    %s: ""\n    %s: hunter2\n' "$pw" "$pw" > "$t/$yml"
must_fail "a password value next to the listed line in the listed file" "$t" "hunter2"

t="$(tree)"; mkdir -p "$t/deploy"; printf '    %s: ""\n' "$pw" > "$t/deploy/application.yml"
must_fail "the listed line in an unlisted file" "$t" "deploy/application.yml"

[ "$failed" -eq 0 ] && echo "secret-pattern-scan-test: all cases pass"
exit "$failed"
