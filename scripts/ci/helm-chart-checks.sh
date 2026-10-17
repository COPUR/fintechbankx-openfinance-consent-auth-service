#!/usr/bin/env bash
# Helm chart checks for deploy/helm/consent-authorization-service, run by GitHub
# Actions (deployability.yml, job deploy/helm) and GitLab (.gitlab-ci.yml, job
# deploy/helm) so both run the same assertions. Needs helm 3.16, python3, awk and node 18+
# (scripts/ci/verify-vendored-guard.sh).
# IMAGE_TAG defaults to "ci". Each step runs in a subshell with bash -e -o pipefail,
# as an Actions run step does under the job's shell: bash.
set -eo pipefail
cd "$(dirname "$0")/../.."
IMAGE_TAG="${IMAGE_TAG:-ci}"

echo "--- Vendored platform guard: whole-file sha256 pinned, no fbx.* redefinition, every workload template runs it first"
(
# fintechbankx-platform-delivery-iac-cicd-templates
# charts/fintechbankx-service/templates/_helpers.tpl at 73e18810d9731c2fe1bb9372bcb02d48624f0e29 (73e1881),
# vendored whole and unchanged, without a header, as templates/_fbx_helpers.tpl;
# scripts/ci/verify-vendored-guard.sh copied unchanged from the same repository and commit.
bash scripts/ci/verify-vendored-guard.sh deploy/helm/consent-authorization-service \
  4f2cdfe056f5afce0297f699c8b66cb80dc42e8e311759bf4a973f8a15b28b2d
)

echo "--- Lint and render chart"
(
chart=deploy/helm/consent-authorization-service
args="--set image.repository=ci/consent-authorization-service --set image.digest=sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa --set image.tag=$IMAGE_TAG --set environment=dev"
if helm template ci "$chart" $args > /dev/null 2>&1; then echo "render must fail without DPOP_PUBLIC_BASE_URL"; exit 1; fi
args="$args --set config.DPOP_PUBLIC_BASE_URL=https://api.ci.example"
args="$args --set config.DB_URL=jdbc:postgresql://ci:5432/db_of_consent_authorization_ci?sslmode=verify-full&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem"
# The NetworkPolicy (on by default) needs the VPC data subnet CIDRs (Aurora 5432,
# MSK 9098): an empty list or a /0 entry must fail the render.
if helm template ci "$chart" $args > /dev/null 2>&1; then echo "render must fail without networkPolicy.dataSubnetCidrs"; exit 1; fi
for bad in "0.0.0.0/0" "::/0" "10.20.0.0/24,0.0.0.0/0"; do
  if helm template ci "$chart" $args --set "networkPolicy.dataSubnetCidrs={$bad}" > /dev/null 2>&1; then
    echo "render must fail with networkPolicy.dataSubnetCidrs={$bad}"; exit 1
  fi
done
helm template ci "$chart" $args --set networkPolicy.enabled=false > /dev/null
args="$args --set networkPolicy.dataSubnetCidrs={10.20.0.0/24}"
if helm template ci "$chart" $args --set config.DB_URL= > /dev/null 2>&1; then echo "render must fail without DB_URL"; exit 1; fi
helm lint "$chart" $args
helm template ci "$chart" $args > /dev/null
helm template ci "$chart" -f "$chart/values-dev.yaml" $args > /dev/null
helm template ci "$chart" -f "$chart/values-dev.yaml" $args --set kafka.profile=strimzi > /dev/null
)

echo "--- Chart renders images only by digest and refuses a mutable tag (latest)"
(
# image.tag is the immutable tag the pipeline built (the git SHA), never "latest" in any case: a mutable
# tag lets a restarted pod run another build than the one released. The chart has no default digest
# (images render only as repository@digest; image.digest is required). Each case keeps the chart's message.
chart=deploy/helm/consent-authorization-service
base="-f $chart/values-dev.yaml --set image.repository=ci/x --set image.digest=sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa --set networkPolicy.dataSubnetCidrs={10.20.0.0/24}"
base="$base --set config.DB_URL=jdbc:postgresql://ci:5432/db_of_consent_authorization_ci?sslmode=verify-full&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem"
must_fail() {  # <expected text> <helm args...>
  local expect="$1" out; shift
  if out="$(helm template ci "$chart" $base "$@" 2>&1)"; then echo "chart rendered with: $*"; exit 1; fi
  grep -qF -- "$expect" <<< "$out" || { echo "render failed for another reason than '$expect' with: $*: $out"; exit 1; }
  echo "refused as expected: $*"
}
for tag in latest Latest LATEST; do
  must_fail "image.tag \"$tag\" is refused" --set "image.tag=$tag"
done
must_fail 'image.digest is required' --set-string image.digest=
for bad in "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa0" sha256:ABC aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa "sha512:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" "v1@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"; do
  must_fail 'is refused: it must be sha256:<64 lowercase hex>' --set-string "image.digest=$bad"
done
# A tag or digest inside image.repository would render repo:tag@digest; a registry port is fine.
for bad in ci/x:v1 registry.ci.internal:5000/x:v1 ci/x@sha256:x; do
  must_fail 'must not carry a tag or digest' --set-string "image.repository=$bad"
done
helm template ci "$chart" $base --set-string image.repository=registry.ci.internal:5000/x | grep -qF 'image: "registry.ci.internal:5000/x@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"' || { echo "host:port/repo did not render by digest"; exit 1; }
# image.tag only names the version labels: a label value (63 chars, alphanumeric at both ends), as the ledger chart.
for bad in v1- _v1 v1. aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa; do
  must_fail 'image.tag must be a label value' --set-string "image.tag=$bad"
done
must_fail 'image.tag must be a label value' --set-string $'image.tag=x"\n          args: ["--spring.config.import=file:/tmp/x.yml"]'
helm template ci "$chart" $base --set-string image.tag=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa > /dev/null
# The immutable tag still renders.
helm template ci "$chart" $base --set "image.tag=$IMAGE_TAG" > /dev/null
imgs="$(helm template ci "$chart" $base --set "image.tag=$IMAGE_TAG" | grep -E '^ *image: ' | sed -E 's/^ *image: //; s/"//g' | sort -u)"
[ "$imgs" = "ci/x@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" ] || { echo "images other than ci/x@<digest> rendered: $imgs"; exit 1; }
)

echo "--- Mesh rules from the platform contract"
(
chart=deploy/helm/consent-authorization-service
db="--set config.DB_URL=jdbc:postgresql://ci:5432/db_of_consent_authorization_ci?sslmode=verify-full&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem"
out="$(helm template ci "$chart" -f "$chart/values-dev.yaml" --set image.repository=ci/x --set image.digest=sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa --set image.tag=t $db \
  --set "networkPolicy.dataSubnetCidrs={10.20.0.0/24}")"
if grep -qE 'kind: (PeerAuthentication|DestinationRule)|excludeInboundPorts|excludeOutboundPorts' <<< "$out"; then
  echo "chart must not ship PeerAuthentication/DestinationRule or port exclusions with the MSK profile"
  exit 1
fi
sa="$(echo "$out" | sed -n 's/^ *serviceAccountName: *//p' | sed -n 1p | tr -d '"')"  # quoted since the guard vendoring
# cicd-templates 335a345: app pods carry component=service and every selector
# includes it; the Flyway Job pod carries name=<service account> (the mesh grants
# Aurora egress on it) and component=db-migration, so nothing selects it.
np="--set networkPolicy.dataSubnetCidrs={10.20.0.0/24}"
base="-f $chart/values-dev.yaml --set image.repository=ci/x --set image.digest=sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa --set image.tag=t $np $db"
block() { awk -v start="$1" -v ind="$2" '$0 ~ "^"start"$" {f=1; next} f && $0 !~ "^"ind {f=0} f'; }
for t in "service.yaml|  selector:|    " "deployment.yaml|    matchLabels:|      " \
         "pdb.yaml|    matchLabels:|      " "networkpolicy.yaml|    matchLabels:|      "; do
  IFS='|' read -r file start ind <<< "$t"
  sel="$(helm template ci "$chart" $base --show-only "templates/$file" | block "$start" "$ind")"
  grep -q 'app.kubernetes.io/component: service' <<< "$sel" \
    || { echo "$file selector must include app.kubernetes.io/component=service"; exit 1; }
done
spread="$(awk '/topologySpreadConstraints:/{f=1} f&&/component:/{print; exit}' <<< "$out")"
grep -q 'app.kubernetes.io/component: service' <<< "$spread" \
  || { echo "topology spread must select component=service"; exit 1; }
job="$(helm template ci "$chart" $base --show-only templates/migration-job.yaml | awk '/^kind: Job/{j=1} j')"
podlabels="$(echo "$job" | block "      labels:" "        ")"
grep -qx '        app.kubernetes.io/component: db-migration' <<< "$podlabels" \
  || { echo "migration Job pod must carry app.kubernetes.io/component=db-migration"; exit 1; }
grep -qxE "        app.kubernetes.io/name: \"?$sa\"?" <<< "$podlabels" \
  || { echo "migration Job pod must carry app.kubernetes.io/name=$sa"; exit 1; }
if grep -q 'component: service' <<< "$podlabels"; then echo "migration Job pod must not carry component=service"; exit 1; fi
echo "$job" | block "  labels:" "    " | grep -x '    app.kubernetes.io/component: db-migration' > /dev/null \
  || { echo "migration Job must carry app.kubernetes.io/component=db-migration"; exit 1; }
if ! echo "$out" | grep -A1 'name: METRICS_APP_TAG' | grep "value: \"$sa\"" > /dev/null; then
  echo "metrics common tag app must equal the service account ($sa)"
  exit 1
fi
)

echo "--- No serving selector matches the migration Job pod; its own NetworkPolicy allows DNS and 5432 only"
(
# Evaluates the rendered selectors against the Job pod's labels (matchLabels and
# matchExpressions), instead of only looking for component=service in them.
chart=deploy/helm/consent-authorization-service
cidrs="10.20.0.0/24,10.20.1.0/24"
helm template ci "$chart" -f "$chart/values-dev.yaml" --set image.repository=ci/x --set image.digest=sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa --set image.tag=t \
  --set "networkPolicy.dataSubnetCidrs={$cidrs}" \
  --set "config.DB_URL=jdbc:postgresql://ci:5432/db_of_consent_authorization_ci?sslmode=verify-full&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem" \
  > rendered-migration.yaml
python3 - rendered-migration.yaml "$cidrs" <<'PY'
import sys, yaml
docs = [d for d in yaml.safe_load_all(open(sys.argv[1])) if d]
cidrs = sys.argv[2].split(",")
jobs = [d for d in docs if d["kind"] == "Job"]
assert len(jobs) == 1, "expected one migration Job"
pod = jobs[0]["spec"]["template"]["metadata"]["labels"]
assert pod.get("app.kubernetes.io/component") == "db-migration", "Job pod must be component=db-migration"

def matches(selector, labels):
    if selector is None:
        return False
    if "matchLabels" not in selector and "matchExpressions" not in selector:
        selector = {"matchLabels": selector}  # Service: a plain map
    for key, value in (selector.get("matchLabels") or {}).items():
        if labels.get(key) != value:
            return False
    for expr in selector.get("matchExpressions") or []:
        key, op, values = expr["key"], expr["operator"], expr.get("values") or []
        if op == "In" and labels.get(key) not in values: return False
        if op == "NotIn" and labels.get(key) in values: return False
        if op == "Exists" and key not in labels: return False
        if op == "DoesNotExist" and key in labels: return False
    return True  # an empty selector selects every pod

selected_by = []
for d in docs:
    kind, name, spec = d["kind"], d["metadata"]["name"], d.get("spec") or {}
    selectors = {
        "Service": [spec.get("selector")],
        "PodDisruptionBudget": [spec.get("selector")],
        "Deployment": [spec.get("selector")] + [c.get("labelSelector") for c in
                       spec.get("template", {}).get("spec", {}).get("topologySpreadConstraints") or []],
        "NetworkPolicy": [spec.get("podSelector")],
    }.get(kind, [])
    for sel in selectors:
        if sel is not None and matches(sel, pod):
            selected_by.append(f"{kind}/{name}")
expected = [f"NetworkPolicy/{n}" for n in (d["metadata"]["name"] for d in docs if d["kind"] == "NetworkPolicy")
            if n.endswith("-db-migration")]
assert len(expected) == 1, "the migration Job needs a NetworkPolicy of its own (*-db-migration)"
assert selected_by == expected, f"the migration Job pod is selected by {selected_by}; only {expected} may select it"

np = next(d for d in docs if f"NetworkPolicy/{d['metadata']['name']}" == expected[0])["spec"]
assert sorted(np["policyTypes"]) == ["Egress", "Ingress"], "migration NetworkPolicy must isolate ingress and egress"
assert not np.get("ingress"), "migration NetworkPolicy must allow no ingress"
egress = np["egress"]
assert len(egress) == 2, f"migration egress must be DNS plus 5432, got {len(egress)} rules"
dns, db = egress
assert dns["to"] == [{"namespaceSelector": {"matchLabels": {"kubernetes.io/metadata.name": "kube-system"}}}], "DNS goes to kube-system only"
assert sorted((p["port"], p["protocol"]) for p in dns["ports"]) == [(53, "TCP"), (53, "UDP")], "DNS rule is port 53 only"
assert db["ports"] == [{"port": 5432, "protocol": "TCP"}], "the database rule is TCP 5432 only"
assert [t.get("ipBlock", {}).get("cidr") for t in db["to"]] == cidrs and all(set(t) == {"ipBlock"} for t in db["to"]), \
    "5432 goes to networkPolicy.dataSubnetCidrs only"
print("migration Job pod selected only by its own NetworkPolicy (DNS, 5432 to the data subnets)")
PY
)

echo "--- Chart refuses JDBC URLs that do not verify the server certificate"
(
# deploy/terraform output jdbc_url: TLS verified against the platform RDS CA bundle.
chart=deploy/helm/consent-authorization-service
base="-f $chart/values-dev.yaml --set image.repository=ci/x --set image.digest=sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa --set image.tag=t --set networkPolicy.dataSubnetCidrs={10.20.0.0/24}"
for url in 'jdbc:postgresql://ci:5432/x?sslmode=require' \
           'jdbc:postgresql://ci:5432/x?sslmode=verify-full' \
           'jdbc:postgresql://ci:5432/x?sslmode=verify-ca&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem' \
           'jdbc:postgresql://ci:5432/x?sslmode=verify-full&sslrootcert=/tmp/global-bundle.pem'; do
  if helm template ci "$chart" $base --set "config.DB_URL=$url" > /dev/null 2> tls.err; then
    echo "chart rendered with config.DB_URL=$url"
    exit 1
  fi
  # The vendored guard (deployment.yaml) renders before configmap.yaml's strict parse, so the
  # message names either the mode or the mounted bundle.
  grep -qE "sslmode=verify-full|sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem exactly once" tls.err
done
)

echo "--- Migration Job and service container mount the platform RDS CA bundle"
(
# ConfigMap rds-ca-bundle, key global-bundle.pem, published by trust-manager (platform
# contract); same shape as the shared chart.
chart=deploy/helm/consent-authorization-service
helm template ci "$chart" -f "$chart/values-dev.yaml" --set image.repository=ci/x --set image.digest=sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa --set image.tag=t \
  --set "networkPolicy.dataSubnetCidrs={10.20.0.0/24}" \
  --set "config.DB_URL=jdbc:postgresql://ci:5432/db_of_consent_authorization_ci?sslmode=verify-full&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem" > rendered.yaml
python3 - rendered.yaml <<'PY'
import sys
docs = open(sys.argv[1]).read().split("\n---")
# Values are quoted where the templates interpolate them (guard vendoring, README step 3).
mount = "- name: rds-ca-bundle\n              mountPath: \"/etc/fintechbankx/rds-ca\"\n              readOnly: true"
volume = ("- name: rds-ca-bundle\n          configMap:\n            name: \"rds-ca-bundle\"\n"
          "            items:\n              - key: \"global-bundle.pem\"\n                path: \"global-bundle.pem\"")
for kind in ("Deployment", "Job"):
    pod = next(d for d in docs if f"\nkind: {kind}\n" in "\n" + d)
    containers, volumes = pod.split("      volumes:\n", 1)
    assert mount in containers, f"{kind} container does not mount rds-ca-bundle read-only at /etc/fintechbankx/rds-ca"
    assert volume in volumes, f"{kind} volume rds-ca-bundle must project key global-bundle.pem of ConfigMap rds-ca-bundle"
print("rds-ca-bundle mounted in the migration Job and the service container")
PY
)

echo "--- Chart parses config.DB_URL strictly and refuses datasource overrides elsewhere"
(
# Review #13: a substring match let a later sslmode, a second sslrootcert, sslfactory
# or a config.SPRING_DATASOURCE_URL through. Equivalent of the shared chart's strict
# parse (cicd-templates 13ca2c6 charts/fintechbankx-service/templates/_helpers.tpl:76-211).
chart=deploy/helm/consent-authorization-service
base="-f $chart/values-dev.yaml --set image.repository=ci/x --set image.digest=sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa --set image.tag=t --set networkPolicy.dataSubnetCidrs={10.20.0.0/24}"
good='jdbc:postgresql://ci:5432/x?sslmode=verify-full&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem'
failed=0
must_fail() {  # <expected text in the error> <helm args...>
  local expect="$1"; shift
  if helm template ci "$chart" $base "$@" > /dev/null 2> strict.err; then
    echo "chart rendered with: $*"; failed=1
  elif ! grep -q -- "$expect" strict.err; then
    echo "render failed for another reason than '$expect' with: $*"; cat strict.err; failed=1
  fi
}
helm template ci "$chart" $base --set "config.DB_URL=$good" > /dev/null
helm template ci "$chart" $base --set "config.DB_URL=$good&ApplicationName=consent" --set config.SPRING_DATASOURCE_USERNAME=consent_authorization_app > /dev/null
# (a) a later sslmode that weakens the first
must_fail config.DB_URL --set "config.DB_URL=$good&sslmode=disable"
must_fail config.DB_URL --set "config.DB_URL=$good&sslmode=require"
# (b) a socket factory that skips verification, and the other verification or redirection keys
must_fail config.DB_URL --set "config.DB_URL=$good&sslfactory=org.postgresql.ssl.NonValidatingFactory"
for extra in sslfactoryarg=x sslhostnameverifier=x sslpasswordcallback=x service=x sslcert=/tmp/c.pem; do
  must_fail config.DB_URL --set "config.DB_URL=$good&$extra"
done
# (c) a second sslrootcert
must_fail config.DB_URL --set "config.DB_URL=$good&sslrootcert=/tmp/global-bundle.pem"
# percent-encoded or upper-case TLS keys, and TLS keys before the '?'
must_fail config.DB_URL --set "config.DB_URL=$good&%73slmode=disable"
must_fail config.DB_URL --set "config.DB_URL=$good&SSLMODE=disable"
must_fail config.DB_URL --set "config.DB_URL=jdbc:postgresql://ci:5432/x&sslmode=disable?sslmode=verify-full&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem"
# (d) a valid DB_URL plus a datasource or Flyway override in config
must_fail config.SPRING_DATASOURCE_URL --set "config.DB_URL=$good" --set "config.SPRING_DATASOURCE_URL=jdbc:postgresql://ci:5432/x?sslmode=disable"
must_fail config.spring.datasource.url --set "config.DB_URL=$good" --set "config.spring\.datasource\.url=jdbc:postgresql://ci:5432/x?sslmode=disable"
must_fail config.SPRING_DATASOURCE_HIKARI_DATA_SOURCE_PROPERTIES_SSLFACTORY --set "config.DB_URL=$good" \
  --set config.SPRING_DATASOURCE_HIKARI_DATA_SOURCE_PROPERTIES_SSLFACTORY=org.postgresql.ssl.NonValidatingFactory
must_fail config.SPRING_FLYWAY_URL --set "config.DB_URL=$good" --set "config.SPRING_FLYWAY_URL=jdbc:postgresql://ci:5432/x"
must_fail config.OTHER_URL --set "config.DB_URL=$good" --set "config.OTHER_URL=jdbc:postgresql://ci:5432/x?sslmode=disable"
must_fail config.JAVA_TOOL_OPTIONS --set "config.DB_URL=$good" --set "config.JAVA_TOOL_OPTIONS=-Djavax.net.ssl.trustStore=/tmp/t.jks"
must_fail config.JAVA_TOOL_OPTIONS --set "config.DB_URL=$good" --set "config.JAVA_TOOL_OPTIONS=-Dspring.datasource.url=jdbc:postgresql://ci:5432/x"
# (e) parameter names are plain [A-Za-z0-9_.-] (no empty name), and no percent-encoded '=' or '&'
# anywhere in the query, values included (cicd-templates 13ca2c6 _helpers.tpl:175-177, 186-188)
for extra in '=x' 'App!Name=x' 'App Name=x' 'ApplicationName=a%26sslmode%3Ddisable' 'ApplicationName=a%3dsslmode'; do
  must_fail config.DB_URL --set "config.DB_URL=$good&$extra"
done
# (f) Liquibase and R2DBC keys in any spelling, and any key naming a JDBC URL, an SSL factory
# or a host name verifier
for key in SPRING_LIQUIBASE_USER 'spring\.liquibase\.url' SPRING_R2DBC_URL 'spring\.r2dbc\.url' \
           MY_JDBC_URL APP_JDBCURL X_SSLFACTORY X_SSL_FACTORY APP_SSLHOSTNAMEVERIFIER; do
  must_fail "config.${key//\\/}" --set "config.DB_URL=$good" --set "config.$key=x"
done
# (g) every JVM option variable, and datasource, Flyway, Liquibase or R2DBC system properties
for opt in '_JAVA_OPTIONS=-Dspring.datasource.hikari.data-source-properties.sslmode=disable' \
           'JAVA_TOOL_OPTIONS=-Dflyway.url=x' 'JDK_JAVA_OPTIONS=-Ddatasource.x=1' \
           'JAVA_TOOL_OPTIONS=-Dliquibase.x=1' 'JAVA_OPTS=-Dr2dbc.x=1'; do
  must_fail "config.${opt%%=*}" --set "config.DB_URL=$good" --set "config.$opt"
done
# (h) JVM options that set spring.config.* / spring.profiles.* / Kafka properties or read
# options from a file ('@' argument file, -XX:VMOptionsFile, -XX:Flags), in every JVM
# option variable (cicd-templates 2caa48f fbx.validateJvmOptions); values go through a file
# so spaces and '@' reach the chart unchanged.
jvm="$(mktemp -d)"
for name in JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS _JAVA_OPTIONS JAVA_OPTS; do
  for value in '-Dspring.config.import=optional:file:/tmp/x.yml' '-Dspring.profiles.active=local' \
               '-Dkafka.security.protocol=PLAINTEXT' '@/tmp/opts' '-Xmx1g @/tmp/opts' \
               '-XX:VMOptionsFile=/tmp/opts' '-XX:Flags=/tmp/flags'; do
    v="$jvm/$(printf 'config %s=%s' "$name" "$value" | tr -c 'A-Za-z0-9._=-' '_').yaml"
    printf 'config:\n  DB_URL: "%s"\n  %s: "%s"\n' "$good" "$name" "$value" > "$v"
    must_fail "config.$name" -f "$v"
  done
done
# JVM options that only size the heap still render.
printf 'config:\n  DB_URL: "%s"\n  JAVA_TOOL_OPTIONS: "-XX:MaxRAMPercentage=70 -Xss1m"\n' "$good" > "$jvm/v.yaml"
helm template ci "$chart" $base -f "$jvm/v.yaml" > /dev/null
rm -rf "$jvm"
rm -f strict.err
exit $failed
)

echo "--- Chart refuses configuration imports and profile overrides in config and extraEnv"
(
# Round 5: SPRING_CONFIG_IMPORT, SPRING_CONFIG_LOCATION and SPRING_CONFIG_ADDITIONAL_LOCATION
# can load a whole other configuration (datasource included). A configtree is allowed only
# as a chart-rendered value on optional:configtree:/etc/fintechbankx/config/; this chart
# renders none. The active profiles are chart-rendered too (they gate the startup TLS check).
chart=deploy/helm/consent-authorization-service
base="-f $chart/values-dev.yaml --set image.repository=ci/x --set image.digest=sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa --set image.tag=t --set networkPolicy.dataSubnetCidrs={10.20.0.0/24}"
base="$base --set config.DB_URL=jdbc:postgresql://ci:5432/x?sslmode=verify-full&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem"
failed=0
must_fail() {  # <expected text in the error> <helm args...>
  local expect="$1"; shift
  if helm template ci "$chart" $base "$@" > /dev/null 2> override.err; then
    echo "chart rendered with: $*"; failed=1
  elif ! grep -q -- "$expect" override.err; then
    echo "render failed for another reason than '$expect' with: $*"; cat override.err; failed=1
  fi
}
for key in SPRING_CONFIG_IMPORT SPRING_CONFIG_LOCATION SPRING_CONFIG_ADDITIONAL_LOCATION 'spring\.config\.import'; do
  must_fail "is not allowed: a spring.config" --set "config.$key=optional:configtree:/etc/fintechbankx/config/"
done
must_fail "config.SPRING_APPLICATION_JSON is not allowed" --set 'config.SPRING_APPLICATION_JSON={"spring.config.import":"file:/tmp/x.yml"}'
must_fail "config.SPRING_PROFILES_ACTIVE is not allowed: a profile" --set config.SPRING_PROFILES_ACTIVE=local
for key in SPRING_CONFIG_IMPORT SPRING_CONFIG_LOCATION SPRING_CONFIG_ADDITIONAL_LOCATION; do
  must_fail "extraEnv" --set "extraEnv[0].name=$key" --set "extraEnv[0].value=optional:configtree:/etc/fintechbankx/config/"
done
# Any suffix and spring.config.name (cicd-templates 2caa48f fbx.datasourceOverrideName),
# spring.kafka.* and spring.ssl.* (protocol, trust store, SSL bundles), and the startup TLS
# switch fintechbankx.tls.enforce in any spelling (only the local profile and tests set it).
# Keys go through a values file, so spring.config.import[0] stays one key.
keys="$(mktemp -d)"
# spring.ssl.* is refused by the vendored platform guard (fbx.guard, "is not allowed").
for key in SPRING_CONFIG_IMPORT_0 "'spring.config.import[0]'" SPRING_CONFIG_LOCATION_0 SPRING_CONFIG_ADDITIONAL_LOCATION_0 \
           SPRING_CONFIG_NAME spring.config.name SPRING_KAFKA_SECURITY_PROTOCOL spring.kafka.bootstrap-servers \
           SPRING_KAFKA_PROPERTIES_SSL_ENDPOINT_IDENTIFICATION_ALGORITHM SPRING_SSL_BUNDLE_PEM_RDS_TRUSTSTORE_CERTIFICATE \
           spring.ssl.bundle.jks.x.truststore.location FINTECHBANKX_TLS_ENFORCE fintechbankx.tls.enforce \
           Fintechbankx-Tls-Enforce FINTECHBANKX_TLS_ENFORCE_0; do
  # The vendored guard renders first and refuses most of these with its own text;
  # spring.kafka.bootstrap-servers is this chart's own rule.
  case "$key" in
    *TLS*|*tls*|*Tls*) expect="switch off the service's startup TLS assertion" ;;
    SPRING_SSL_*|spring.ssl.*) expect="is not allowed: an SSL bundle property" ;;
    SPRING_KAFKA_SECURITY_PROTOCOL) expect="must be SASL_SSL or SSL" ;;
    *ENDPOINT_IDENTIFICATION_ALGORITHM) expect="must be https" ;;
    *CONFIG*|*config*) expect="is not allowed: a spring.config" ;;
    *) expect="is refused" ;;
  esac
  v="$keys/$(printf 'config %s' "$key" | tr -c 'A-Za-z0-9._-' '_').yaml"
  printf 'config:\n  %s: x\n' "$key" > "$v"
  must_fail "$expect" -f "$v"
  v="$keys/$(printf 'extraEnv %s' "$key" | tr -c 'A-Za-z0-9._-' '_').yaml"
  printf 'extraEnv:\n  - name: %s\n    value: x\n' "$key" > "$v"
  must_fail "extraEnv" -f "$v"
done
# The switch as a JVM system property (the JVM reads these three; JAVA_OPTS is inert here).
for name in JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS _JAVA_OPTIONS; do
  must_fail "config.$name must not mention" --set-string "config.$name=-Dfintechbankx.tls.enforce=false"
done
for name in JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS _JAVA_OPTIONS JAVA_OPTS; do
  v="$keys/extraEnv_${name}_valueFrom.yaml"
  printf 'extraEnv:\n  - name: %s\n    valueFrom:\n      secretKeyRef: {name: s, key: k}\n' "$name" > "$v"
  must_fail "extraEnv" -f "$v"
done
rm -rf "$keys"
rm -f override.err
exit $failed
)

echo "--- Vendored guard: every adapter route refuses, and interpolated keys and values stay in place"
(
# README "Vendoring the guard" steps 2-4 (cicd-templates a4f0072, guard re-vendored at 6b6c317):
# the adapter (consent.guard, called by deployment.yaml and migration-job.yaml) maps config,
# extraEnv (plus the env values the templates interpolate), envFrom, extraEnvFrom, databaseCa,
# kafka.runtime and the rendered ExternalSecrets; each
# case keeps the guard's message so it cannot pass because the render failed for another reason.
chart=deploy/helm/consent-authorization-service
good='jdbc:postgresql://ci:5432/x?sslmode=verify-full&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem'
base="-f $chart/values-dev.yaml --set image.repository=ci/x --set image.digest=sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa --set image.tag=t --set networkPolicy.dataSubnetCidrs={10.20.0.0/24} --set config.DB_URL=$good"
failed=0
must_fail() {  # <expected text in the error> <helm args...>
  local expect="$1"; shift
  if helm template ci "$chart" $base "$@" > /dev/null 2> guard.err; then
    echo "chart rendered with: $*"; failed=1
  elif ! grep -q -- "$expect" guard.err; then
    echo "render failed for another reason than '$expect' with: $*"; cat guard.err; failed=1
  fi
}
work="$(mktemp -d)"
# Template interpolation: a key with a newline would open further keys the checks never see.
printf 'config:\n  "X\\nSPRING_CONFIG_IMPORT": "optional:file:/tmp/x.yml"\n' > "$work/config-key-newline.yaml"
must_fail 'is not a ConfigMap key' -f "$work/config-key-newline.yaml"
printf 'config:\n  "X: y\\n  SPRING_DATASOURCE_URL": "x"\n' > "$work/config-key-colon.yaml"
must_fail 'is not a ConfigMap key' -f "$work/config-key-colon.yaml"
# The ExternalSecret remote key is built from environment.
printf 'environment: "dev\\n  property: x"\n' > "$work/remote-key-newline.yaml"
must_fail 'must not contain a control character' -f "$work/remote-key-newline.yaml"
# '$(' in an env value the templates interpolate (Kubernetes would expand it).
must_fail "extraEnv.FLYWAY_USER must not contain '\$('" --set-string 'migration.ownerRole=$(DB_URL)'
must_fail "extraEnv.DB_RUNTIME_ROLE must not contain '\$('" --set-string 'config.DB_USERNAME=$(SPRING_DATASOURCE_PASSWORD)'
must_fail "extraEnv.METRICS_APP_TAG must not contain '\$('" --set-string 'serviceAccount.name=$(DB_URL)'
must_fail "config.DB_URL must not contain" --set-string "config.DB_URL=$good&ApplicationName=\$(X)"
# Routes the chart does not render are refused rather than ignored.
must_fail 'envFrom is not supported' --set 'envFrom[0].configMapRef.name=x'
must_fail 'extraEnvFrom is not supported' --set 'extraEnvFrom[0].secretRef.name=x'
must_fail 'externalSecret.dataFrom is not supported' --set 'externalSecret.dataFrom[0].extract.key=x'
must_fail 'javaToolOptions is not supported' --set-string 'javaToolOptions=-XX:MaxRAMPercentage=70'
must_fail 'externalSecret.data is not supported' --set 'externalSecret.data[0].secretKey=X'
must_fail 'externalSecret.extraData is not supported' --set 'externalSecret.extraData[0].secretKey=X'
# Kafka TLS on config keys the local rules let through.
must_fail 'config.KAFKA_SECURITY_PROTOCOL must be SASL_SSL or SSL' --set config.KAFKA_SECURITY_PROTOCOL=PLAINTEXT
must_fail 'must be SASL_SSL with kafka.runtime msk' --set config.KAFKA_SECURITY_PROTOCOL=SSL
must_fail 'must be SSL with kafka.runtime strimzi' --set kafka.profile=strimzi --set config.KAFKA_SECURITY_PROTOCOL=SASL_SSL
must_fail 'config.X_SSL_ENDPOINT_IDENTIFICATION_ALGORITHM must be https' --set-string config.X_SSL_ENDPOINT_IDENTIFICATION_ALGORITHM=
# The namespace is an RFC 1123 DNS label (consent.namespace): a "---" separator or a newline
# fails the render with the helper's message instead of closing the line and adding documents.
printf 'namespace: "open-finance\\n---\\napiVersion: v1\\nkind: Pod\\nmetadata:\\n  name: injected\\nspec:\\n  containers: [{name: x, image: x}]"\n' > "$work/ns-separator.yaml"
must_fail 'namespace must be an RFC 1123 DNS label' -f "$work/ns-separator.yaml"
printf 'namespace: "open-finance\\n  annotations: {x: y}"\n' > "$work/ns-newline.yaml"
must_fail 'namespace must be an RFC 1123 DNS label' -f "$work/ns-newline.yaml"
must_fail 'namespace must be an RFC 1123 DNS label' --set namespace=Open_Finance
# The documents a valid render writes are exactly the default set (count and kinds), so a
# line a later change leaves unquoted cannot add a document (a Pod) the guard never sees.
expect_docs() {  # <expected "Kind=count ..."> <rendered file>
  local got
  got="$(python3 -c '
import collections, sys, yaml
c = collections.Counter()
for d in yaml.safe_load_all(open(sys.argv[1])):
    if d is not None:
        c[str(d.get("kind")) if isinstance(d, dict) else "<not a mapping>"] += 1
print(" ".join(f"{k}={n}" for k, n in sorted(c.items())))' "$2")"
  if [ "$got" != "$1" ]; then echo "rendered documents differ from the default set: got [$got], want [$1] ($2)"; failed=1; fi
}
default_docs="ConfigMap=1 Deployment=1 ExternalSecret=4 HorizontalPodAutoscaler=1 Job=1 NetworkPolicy=2 PodDisruptionBudget=1 Service=1 ServiceAccount=1"
helm template ci "$chart" --set image.repository=ci/x --set image.digest=sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa --set image.tag=t --set environment=dev \
  --set config.DPOP_PUBLIC_BASE_URL=https://api.ci.example --set config.DB_URL="$good" \
  --set "networkPolicy.dataSubnetCidrs={10.20.0.0/24}" > "$work/defaults.yaml"
expect_docs "$default_docs" "$work/defaults.yaml"
# Must pass: quoted values with a newline stay one value; no key or container field is added.
helm template ci "$chart" $base > "$work/baseline.yaml"
expect_docs "$default_docs" "$work/baseline.yaml"
cat > "$work/hostile.yaml" <<'VALUES'
config:
  OIDC_AUDIENCE: "aud\nSPRING_CONFIG_IMPORT: file:/tmp/x.yml"
# databaseCaBundle.configMapName is pinned to rds-ca-bundle by the guard since 6b6c317: its hostile
# form is a must_fail case in the section below.
serviceAccount:
  name: "consent-authorization-service\n  annotations: {x: y}"
  roleArn: "arn:aws:iam::123456789012:role/x\n  x: y"
service:
  port: "8080\n  nodePort: 30000"
  managementPort: "8081\n  appProtocol: x"
autoscaling:
  minReplicas: "3\n  x: y"
  maxReplicas: "12\n  x: y"
  targetCPUUtilizationPercentage: "65\n  x: y"
podDisruptionBudget:
  minAvailable: "2\n  maxUnavailable: 1"
networkPolicy:
  dataSubnetCidrs: ["10.20.0.0/24\n          except: [10.20.0.0/25]"]
  httpsEgressCidrs: ["10.0.0.0/8\n          except: [10.1.0.0/16]"]
  # Same list lengths as values.yaml, so only the hostile entries could change the shape.
  ingressNamespaces: ["istio-ingress\n          x: y", "open-finance", "payments"]
  monitoringNamespace: "monitoring\n          x: y"
  istioNamespace: "istio-system\n          x: y"
  observabilityNamespace: "observability\n          x: y"
VALUES
# --set outranks -f, so the hostile render takes dataSubnetCidrs from the file only (a hostile image.tag is refused above).
hostile_base="${base/--set image.tag=t/}"
hostile_base="${hostile_base/--set networkPolicy.dataSubnetCidrs=\{10.20.0.0\/24\}/}"
helm template ci "$chart" $hostile_base -f "$work/hostile.yaml" > "$work/hostile-out.yaml"
expect_docs "$default_docs" "$work/hostile-out.yaml"
python3 - "$work/baseline.yaml" "$work/hostile-out.yaml" <<'PY'
import sys, yaml
NAMESPACE = "open-finance"  # a hostile namespace fails the render (above)
HOSTILE_SA = "consent-authorization-service\n  annotations: {x: y}"
HOSTILE_ROLE = "arn:aws:iam::123456789012:role/x\n  x: y"
def load(p):
    # Keyed by kind and position: the hostile ServiceAccount name differs from the baseline's.
    docs, seen = {}, {}
    for d in yaml.safe_load_all(open(p)):
        if d:
            n = seen[d["kind"]] = seen.get(d["kind"], -1) + 1
            docs[(d["kind"], n)] = d
    return docs
base, bad = load(sys.argv[1]), load(sys.argv[2])
assert base.keys() == bad.keys(), "a hostile value added or removed a document"
def pods(docs):
    for (kind, name), d in docs.items():
        if kind in ("Deployment", "Job"):
            yield (kind, name), d["spec"]["template"]["spec"]
for key, spec in pods(base):
    other = dict(pods(bad))[key]
    assert spec.keys() == other.keys(), f"{key}: pod spec fields changed"
    for c, o in zip(spec["containers"], other["containers"]):
        assert c.keys() == o.keys(), f"{key}: container fields changed: {sorted(set(o) ^ set(c))}"
        assert [e["name"] for e in c.get("env", [])] == [e["name"] for e in o.get("env", [])], f"{key}: env names changed"
        assert o["image"] == "ci/x@sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", f"{key}: image is not the digest form: {o['image']}"
    vols = {v["name"]: v for v in other["volumes"]}
    assert vols["rds-ca-bundle"]["configMap"].keys() == {"name", "items"}, f"{key}: configMap volume fields changed"
cm = next(d for (k, _), d in bad.items() if k == "ConfigMap")
cm0 = next(d for (k, _), d in base.items() if k == "ConfigMap")
assert cm["data"].keys() == cm0["data"].keys(), "ConfigMap keys changed"
assert cm["data"]["OIDC_AUDIENCE"] == "aud\nSPRING_CONFIG_IMPORT: file:/tmp/x.yml", "config value not kept as one value"
# Item 2 (round 7): every values interpolation of the ServiceAccount, Service, HPA, PDB and
# NetworkPolicy templates is quoted (numbers through int), so a hostile value adds no field.
def shape(x):
    if isinstance(x, dict):
        return {k: shape(v) for k, v in x.items()}
    if isinstance(x, list):
        return [shape(v) for v in x]
    return None
for kind in ("Service", "HorizontalPodAutoscaler", "PodDisruptionBudget", "NetworkPolicy"):
    keys = [k for k in base if k[0] == kind]
    assert keys, f"no {kind} rendered"
    for key in keys:
        assert shape(base[key]) == shape(bad[key]), f"{key}: a hostile value added or removed a field"
        assert bad[key]["metadata"]["namespace"] == NAMESPACE, f"{key}: namespace changed"
for key in [k for k in base if k[0] == "ServiceAccount"]:
    sa = bad[key]
    assert sa.keys() == {"apiVersion", "kind", "metadata", "automountServiceAccountToken"}, f"{key}: fields {sorted(sa)}"
    assert sa["metadata"].keys() == {"name", "namespace", "labels", "annotations"}, f"{key}: metadata {sorted(sa['metadata'])}"
    assert sa["metadata"]["labels"].keys() == base[key]["metadata"]["labels"].keys(), f"{key}: labels changed"
    assert sa["metadata"]["annotations"] == {"eks.amazonaws.com/role-arn": HOSTILE_ROLE}, f"{key}: annotations {sa['metadata']['annotations']}"
    assert sa["metadata"]["name"] == HOSTILE_SA and sa["metadata"]["namespace"] == NAMESPACE, f"{key}: name or namespace split"
print("ServiceAccount, Service, HPA, PDB and NetworkPolicy: hostile values add no key or field")
print("hostile values stay single quoted values: no added keys, env entries or container fields")
PY
rm -rf "$work" guard.err
exit $failed
)

echo "--- Platform guard 6b6c317: database CA pin, Kafka client TLS, Secret-only, DocumentDB and property-reading names"
(
# Platform guard 6b6c317 (README "Vendoring the guard", step 4): the database CA mount pinned
# to /etc/fintechbankx/rds-ca, global-bundle.pem and ConfigMap rds-ca-bundle; Kafka client TLS
# names; Secret-only names (KAFKA_TLS_*, MONGODB_URI); DocumentDB names; kafka and mongodb in
# JVM options; the property reading of names with '_' inside an element; DB_SSL_ROOT_CERT and
# '${' in a JDBC URL. Each case keeps the guard's message (fixed string), so it cannot pass
# because the render failed for another reason. Adapted to this chart: extraEnv is refused whole
# by the chart, so extraEnv cases only prove the guard's message comes first; the chart sets no
# externalSecret.data from values (refused), so the ExternalSecret route is the chart's own entries.
chart=deploy/helm/consent-authorization-service
good='jdbc:postgresql://ci:5432/x?sslmode=verify-full&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem'
base="-f $chart/values-dev.yaml --set image.repository=ci/x --set image.digest=sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa --set image.tag=t --set networkPolicy.dataSubnetCidrs={10.20.0.0/24} --set config.DB_URL=$good"
failed=0
must_fail() {  # <expected text in the error> <helm args...>
  local expect="$1"; shift
  if helm template ci "$chart" $base "$@" > /dev/null 2> guard6.err; then
    echo "chart rendered with: $*"; failed=1
  elif ! grep -qF -- "$expect" guard6.err; then
    echo "render failed for another reason than '$expect' with: $*"; cat guard6.err; failed=1
  fi
}
work="$(mktemp -d)"
n=0
config_fails() {  # <expected text> <config key> [value]; a values file keeps dots and brackets in one key
  n=$((n + 1)); printf 'config:\n  "%s": "%s"\n' "$2" "${3-x}" > "$work/c$n.yaml"
  must_fail "$1" -f "$work/c$n.yaml"
}
env_fails() {  # <expected text> <one extraEnv entry as a YAML flow mapping>
  n=$((n + 1)); printf 'extraEnv:\n  - %s\n' "$2" > "$work/e$n.yaml"
  must_fail "$1" -f "$work/e$n.yaml"
}
# Database CA mount (fbx.validateDatabaseCa): pinned; Helm deletes a key set to null, which is refused as missing.
must_fail 'databaseCa.mountPath must be /etc/fintechbankx/rds-ca (got "/app/config")' --set databaseCaBundle.mountPath=/app/config
must_fail 'databaseCa.mountPath must be /etc/fintechbankx/rds-ca (got "")' --set databaseCaBundle.mountPath=null
must_fail 'databaseCa.key must be global-bundle.pem (got "application.yml")' --set databaseCaBundle.key=application.yml
must_fail 'databaseCa.key must be global-bundle.pem (got "")' --set databaseCaBundle.key=null
must_fail 'databaseCa.configMapName must be rds-ca-bundle (got "other-ca")' --set databaseCaBundle.configMapName=other-ca
printf 'databaseCaBundle:\n  configMapName: "rds-ca-bundle\\n  optional: true"\n' > "$work/ca-newline.yaml"
must_fail 'databaseCa.configMapName must be rds-ca-bundle (got' -f "$work/ca-newline.yaml"
must_fail 'databaseCa.configMapName is required while databaseCa.enabled' --set databaseCaBundle.configMapName=null
# DB_SSL_ROOT_CERT and other TLS parameter names, and '${' in a JDBC URL.
for key in DB_SSL_ROOT_CERT PGSSLROOTCERT OPF_DB_SSL_MODE; do
  config_fails 'a TLS parameter name can replace the mounted CA' "$key" ''
done
env_fails 'a TLS parameter name can replace the mounted CA' '{name: DB_SSL_ROOT_CERT, value: ""}'
must_fail "config.DB_URL must not contain '\${' or '\$('" --set-string "config.DB_URL=$good&ApplicationName=\${X}"
# Kafka client TLS names: refused on every route whatever kafka.runtime is.
for key in SPRING_KAFKA_SSL_TRUST_STORE_LOCATION SPRING_KAFKA_SSL_TRUSTSTORELOCATION SPRING_KAFKA_SSL_TRUSTSTORE_LOCATION \
           spring.kafka.ssl.trust-store-location spring.kafka.s-sl.trust-store-location spring.kafka.s_sl.trust-store-location \
           SPRING_KAFKA_PROPERTIES_SSL_TRUSTSTORE_LOCATION spring.kafka.properties.ssl.keystore.type \
           'spring.kafka.properties[ssl.truststore.location]' SPRING_KAFKA_PRODUCER_SSL_KEY_STORE_LOCATION \
           spring.kafka.consumer.properties.ssl.truststore.certificates spring.kafka.streams.ssl.protocol; do
  config_fails 'is not allowed: a Kafka client TLS setting' "$key"
done
env_fails 'must not set SPRING_KAFKA_SSL_KEY_STORE_LOCATION (value or valueFrom): a Kafka client TLS setting' '{name: SPRING_KAFKA_SSL_KEY_STORE_LOCATION, value: /tmp/k.p12}'
# KAFKA_TLS_CERT, KAFKA_TLS_KEY, KAFKA_TLS_CA and MONGODB_URI: only from a Secret, only in these spellings.
for key in KAFKA_TLS_CERT KAFKA_TLS_KEY KAFKA_TLS_CA MONGODB_URI kafka.tls.ca Kafka_Tls_Ca mongodb.uri mongodb_uri; do
  config_fails "config.$key is not allowed" "$key"
done
env_fails 'extraEnv KAFKA_TLS_CA must come from valueFrom.secretKeyRef alone' '{name: KAFKA_TLS_CA, value: x}'
env_fails 'extraEnv KAFKA_TLS_CERT must come from valueFrom.secretKeyRef alone' '{name: KAFKA_TLS_CERT, valueFrom: {configMapKeyRef: {name: c, key: k}}}'
env_fails 'extraEnv KAFKA_TLS_KEY must come from valueFrom.secretKeyRef alone' '{name: KAFKA_TLS_KEY, value: "", valueFrom: {secretKeyRef: {name: s, key: k}}}'
env_fails 'extraEnv MONGODB_URI must come from valueFrom.secretKeyRef alone' '{name: MONGODB_URI, value: "mongodb://x/?tls=false"}'
env_fails 'extraEnv MONGODB_URI must come from valueFrom.secretKeyRef alone' '{name: MONGODB_URI, valueFrom: {fieldRef: {fieldPath: metadata.name}}}'
env_fails 'extraEnv Kafka_Tls_Ca is not allowed' '{name: Kafka_Tls_Ca, valueFrom: {secretKeyRef: {name: s, key: k}}}'
env_fails 'extraEnv mongodb.uri is not allowed' '{name: mongodb.uri, valueFrom: {secretKeyRef: {name: s, key: k}}}'
# Must pass: with kafka.profile strimzi the chart maps KAFKA_TLS_* with secretKeyRef alone, through the guard.
helm template ci "$chart" $base --set kafka.profile=strimzi > "$work/strimzi.yaml"
[ "$(grep -c 'name: KAFKA_TLS_\(CERT\|KEY\|CA\)$' "$work/strimzi.yaml")" = 3 ] || { echo "strimzi render must map KAFKA_TLS_CERT, KAFKA_TLS_KEY and KAFKA_TLS_CA"; failed=1; }
# DocumentDB: spring.data.mongodb.* in every spelling, credentials aside.
for key in SPRING_DATA_MONGODB_URI spring.data.mongodb.uri spring.data.mongo-db.uri spring.data.mongo_db.uri \
           'spring.data[mongodb].uri' SPRING_DATA_MONGODB_HOST spring.data.mongodb.ssl.enabled \
           spring.data.mongodb.replica-set-name spring.data.mongodb.password; do
  config_fails 'is not allowed: a spring.data.mongodb.* property' "$key"
done
config_fails 'is not allowed: an SSL bundle property' spring.data.mongodb.ssl.bundle
env_fails 'must not set SPRING_DATA_MONGODB_URI (value or valueFrom): a spring.data.mongodb.* property' '{name: SPRING_DATA_MONGODB_URI, valueFrom: {secretKeyRef: {name: s, key: k}}}'
helm template ci "$chart" $base --set config.SPRING_DATA_MONGODB_USERNAME=ci > /dev/null \
  || { echo "config.SPRING_DATA_MONGODB_USERNAME must render (a credential name the guard allows)"; failed=1; }
# JVM options: kafka and mongodb (system properties win over the environment and the Secret).
for value in '-Dspring.kafka.ssl.trust-store-location=/tmp/t.p12' '-DKAFKA_TLS_CA=x' '-Dspring.data.mongodb.uri=mongodb://x' \
             '-DMONGODB_URI=mongodb://x' '-Dspring.data.mongo_db.host=x'; do
  for name in JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS _JAVA_OPTIONS; do
    config_fails "config.$name must not mention" "$name" "$value"
  done
done
# Property reading: '_' inside an element is ignored, so these bind the plain name.
config_fails 'a profile can activate' spring.pro_files.active local
config_fails 'a spring.config.* property' spring.con_fig.import optional:file:/tmp/x.yml
config_fails 'it can redirect or override the datasource' spring.applica_tion.json '{}'
config_fails "it can switch off the service's startup TLS assertion" fintech_bankx.tls.enforce false
config_fails 'it can redirect or override the datasource' spring.data_source.url x
config_fails 'a Kafka client TLS setting' spring.kafka.s_sl.trust-store-type PKCS12
config_fails 'a spring.data.mongodb.* property' spring.data.mongo_db.host x
config_fails 'an SSL bundle property' spring.s_sl.bundle.pem.x.truststore.certificate x
rm -rf "$work" guard6.err
exit $failed
)

echo "--- Pods run the chart's profiles with the mounted RDS CA bundle path (startup TLS assertion)"
(
# AwsTransportSecurityConfiguration (on by default, fintechbankx.tls.enforce) fails startup
# unless DB_URL verifies against DATABASE_CA_BUNDLE and Kafka is SASL_SSL (SSL with kafka-strimzi).
chart=deploy/helm/consent-authorization-service
base="-f $chart/values-dev.yaml --set image.repository=ci/x --set image.digest=sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa --set image.tag=t --set networkPolicy.dataSubnetCidrs={10.20.0.0/24}"
base="$base --set config.DB_URL=jdbc:postgresql://ci:5432/x?sslmode=verify-full&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem"
for profile in msk strimzi; do
  helm template ci "$chart" $base --set kafka.profile=$profile > profile.yaml
  python3 - profile.yaml "aws,kafka-$profile" <<'PY'
import sys, yaml
docs = [d for d in yaml.safe_load_all(open(sys.argv[1])) if d]
cm = next(d for d in docs if d["kind"] == "ConfigMap")
assert cm["data"].get("SPRING_PROFILES_ACTIVE") == sys.argv[2], \
    f"SPRING_PROFILES_ACTIVE must be {sys.argv[2]}, got {cm['data'].get('SPRING_PROFILES_ACTIVE')}"
pod = next(d for d in docs if d["kind"] == "Deployment")["spec"]["template"]["spec"]
env = {e["name"]: e.get("value") for e in pod["containers"][0].get("env", [])}
assert env.get("DATABASE_CA_BUNDLE") == "/etc/fintechbankx/rds-ca/global-bundle.pem", \
    f"service container must set DATABASE_CA_BUNDLE to the mounted bundle, got {env.get('DATABASE_CA_BUNDLE')}"
print(f"profiles {sys.argv[2]}, DATABASE_CA_BUNDLE set")
PY
done
rm -f profile.yaml
)

echo "--- Migration Job passes the RDS CA bundle path to DatabaseMigrationCommand"
(
# DatabaseMigrationCommand applies JdbcTlsUrlPolicy to DB_URL against DATABASE_CA_BUNDLE (on by default).
chart=deploy/helm/consent-authorization-service
helm template ci "$chart" -f "$chart/values-dev.yaml" --set image.repository=ci/x --set image.digest=sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa --set image.tag=t \
  --set "networkPolicy.dataSubnetCidrs={10.20.0.0/24}" \
  --set "config.DB_URL=jdbc:postgresql://ci:5432/x?sslmode=verify-full&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem" \
  --show-only templates/migration-job.yaml > job.yaml
python3 - job.yaml <<'PY'
import sys, yaml
job = next(d for d in yaml.safe_load_all(open(sys.argv[1])) if d and d["kind"] == "Job")
env = {e["name"]: e.get("value") for e in job["spec"]["template"]["spec"]["containers"][0]["env"]}
assert env.get("DATABASE_CA_BUNDLE") == "/etc/fintechbankx/rds-ca/global-bundle.pem", \
    f"migration Job must set DATABASE_CA_BUNDLE to the mounted bundle, got {env.get('DATABASE_CA_BUNDLE')}"
print("migration Job sets DATABASE_CA_BUNDLE")
PY
rm -f job.yaml
)

echo "--- No rendered container or ConfigMap carries the startup TLS switch (on by default)"
(
# The startup TLS assertion checks every context unless fintechbankx.tls.enforce is false,
# which only application-local.yml and the test resources set. The chart renders no switch
# and no marker in any spelling; the guard refuses the key in config, extraEnv and JVM options.
chart=deploy/helm/consent-authorization-service
base="-f $chart/values-dev.yaml --set image.repository=ci/x --set image.digest=sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa --set image.tag=t --set networkPolicy.dataSubnetCidrs={10.20.0.0/24} --set config.DB_URL=jdbc:postgresql://ci:5432/x?sslmode=verify-full&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem"
for render in --set,kafka.profile=msk --set,kafka.profile=strimzi; do
  helm template ci "$chart" $base ${render//,/ } > switch.yaml
  python3 - switch.yaml "Deployment/consent-authorization-service,Job/migrate" <<'PY'
import re, sys, yaml
docs = [d for d in yaml.safe_load_all(open(sys.argv[1])) if d]
want = set(sys.argv[2].split(","))
switch = re.compile(r"fintechbankx[^a-z0-9]*tls", re.I)
containers = []
for d in docs:
    spec = None
    if d["kind"] in ("Deployment", "Job"):
        spec = d["spec"]["template"]["spec"]
    elif d["kind"] == "CronJob":
        spec = d["spec"]["jobTemplate"]["spec"]["template"]["spec"]
    if spec:
        containers += [(f"{d['kind']}/{c['name']}", c) for c in spec.get("initContainers", []) + spec["containers"]]
assert {w for w, _ in containers} == want, f"expected containers {sorted(want)}, got {sorted(w for w, _ in containers)}"
for where, c in containers:
    bad = [e for e in c.get("env", []) if switch.search(e["name"]) or switch.search(str(e.get("value", "")))]
    assert not bad, f"{where} must not carry the TLS switch, got {bad}"
    assert not switch.search(" ".join(map(str, c.get("args", []) + c.get("command", [])))), f"{where} args carry the TLS switch"
for cm in (d for d in docs if d["kind"] == "ConfigMap"):
    bad = [k for k, v in (cm.get("data") or {}).items() if switch.search(k) or switch.search(str(v))]
    assert not bad, f"ConfigMap {cm['metadata']['name']} must not carry the TLS switch: {bad}"
print("no TLS switch on " + ", ".join(sorted(w for w, _ in containers)))
PY
done
rm -f switch.yaml
)

echo "--- Every upstream guard case of a4f0072..73e1881 that applies to this chart's adapter"
(
# The full upstream set (helm-unittest suites and validate-chart.sh must_fail cases added with the
# vendored guard), mapped to this chart's routes; scripts/ci/guard-upstream-cases.sh says how.
chart=deploy/helm/consent-authorization-service
bash scripts/ci/guard-upstream-cases.sh "$chart" --strimzi kafka.profile=strimzi --database-ca \
  --stricter 'extraEnv is refused \(|is refused: JVM options must not mention jdbc, ssl, spring, kafka' -- \
  -f "$chart/values-dev.yaml" --set image.repository=ci/x --set image.digest=sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa --set "image.tag=$IMAGE_TAG" \
  --set "networkPolicy.dataSubnetCidrs={10.20.0.0/24}" \
  --set "config.DB_URL=jdbc:postgresql://ci:5432/db_of_consent_authorization_ci?sslmode=verify-full&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem"
)
