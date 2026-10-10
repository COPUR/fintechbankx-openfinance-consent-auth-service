#!/usr/bin/env bash
# Helm chart checks for deploy/helm/consent-authorization-service, run by GitHub
# Actions (deployability.yml, job deploy/helm) and GitLab (.gitlab-ci.yml, job
# deploy/helm) so both run the same assertions. Needs helm 3.16, python3 and awk.
# IMAGE_TAG defaults to "ci". Each step runs in a subshell with bash -e, as an
# Actions run step does.
set -e
cd "$(dirname "$0")/../.."
IMAGE_TAG="${IMAGE_TAG:-ci}"

echo "--- Lint and render chart"
(
chart=deploy/helm/consent-authorization-service
args="--set image.repository=ci/consent-authorization-service --set image.tag=$IMAGE_TAG --set environment=dev"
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

echo "--- Mesh rules from the platform contract"
(
chart=deploy/helm/consent-authorization-service
db="--set config.DB_URL=jdbc:postgresql://ci:5432/db_of_consent_authorization_ci?sslmode=verify-full&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem"
out="$(helm template ci "$chart" -f "$chart/values-dev.yaml" --set image.repository=ci/x --set image.tag=t $db \
  --set "networkPolicy.dataSubnetCidrs={10.20.0.0/24}")"
if echo "$out" | grep -qE 'kind: (PeerAuthentication|DestinationRule)|excludeInboundPorts|excludeOutboundPorts'; then
  echo "chart must not ship PeerAuthentication/DestinationRule or port exclusions with the MSK profile"
  exit 1
fi
sa="$(echo "$out" | sed -n 's/^ *serviceAccountName: *//p' | head -n 1)"
# cicd-templates 335a345: app pods carry component=service and every selector
# includes it; the Flyway Job pod carries name=<service account> (the mesh grants
# Aurora egress on it) and component=db-migration, so nothing selects it.
np="--set networkPolicy.dataSubnetCidrs={10.20.0.0/24}"
base="-f $chart/values-dev.yaml --set image.repository=ci/x --set image.tag=t $np $db"
block() { awk -v start="$1" -v ind="$2" '$0 ~ "^"start"$" {f=1; next} f && $0 !~ "^"ind {f=0} f'; }
for t in "service.yaml|  selector:|    " "deployment.yaml|    matchLabels:|      " \
         "pdb.yaml|    matchLabels:|      " "networkpolicy.yaml|    matchLabels:|      "; do
  IFS='|' read -r file start ind <<< "$t"
  sel="$(helm template ci "$chart" $base --show-only "templates/$file" | block "$start" "$ind")"
  echo "$sel" | grep -q 'app.kubernetes.io/component: service' \
    || { echo "$file selector must include app.kubernetes.io/component=service"; exit 1; }
done
spread="$(echo "$out" | awk '/topologySpreadConstraints:/{f=1} f&&/component:/{print; exit}')"
echo "$spread" | grep -q 'app.kubernetes.io/component: service' \
  || { echo "topology spread must select component=service"; exit 1; }
job="$(helm template ci "$chart" $base --show-only templates/migration-job.yaml | awk '/^kind: Job/{j=1} j')"
podlabels="$(echo "$job" | block "      labels:" "        ")"
echo "$podlabels" | grep -qx '        app.kubernetes.io/component: db-migration' \
  || { echo "migration Job pod must carry app.kubernetes.io/component=db-migration"; exit 1; }
echo "$podlabels" | grep -qx "        app.kubernetes.io/name: $sa" \
  || { echo "migration Job pod must carry app.kubernetes.io/name=$sa"; exit 1; }
if echo "$podlabels" | grep -q 'component: service'; then echo "migration Job pod must not carry component=service"; exit 1; fi
echo "$job" | block "  labels:" "    " | grep -qx '    app.kubernetes.io/component: db-migration' \
  || { echo "migration Job must carry app.kubernetes.io/component=db-migration"; exit 1; }
if ! echo "$out" | grep -A1 'name: METRICS_APP_TAG' | grep -q "value: \"$sa\""; then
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
helm template ci "$chart" -f "$chart/values-dev.yaml" --set image.repository=ci/x --set image.tag=t \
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
base="-f $chart/values-dev.yaml --set image.repository=ci/x --set image.tag=t --set networkPolicy.dataSubnetCidrs={10.20.0.0/24}"
for url in 'jdbc:postgresql://ci:5432/x?sslmode=require' \
           'jdbc:postgresql://ci:5432/x?sslmode=verify-full' \
           'jdbc:postgresql://ci:5432/x?sslmode=verify-ca&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem' \
           'jdbc:postgresql://ci:5432/x?sslmode=verify-full&sslrootcert=/tmp/global-bundle.pem'; do
  if helm template ci "$chart" $base --set "config.DB_URL=$url" > /dev/null 2> tls.err; then
    echo "chart rendered with config.DB_URL=$url"
    exit 1
  fi
  grep -q "sslmode=verify-full" tls.err
done
)

echo "--- Migration Job and service container mount the platform RDS CA bundle"
(
# ConfigMap rds-ca-bundle, key global-bundle.pem, published by trust-manager (platform
# contract); same shape as the shared chart.
chart=deploy/helm/consent-authorization-service
helm template ci "$chart" -f "$chart/values-dev.yaml" --set image.repository=ci/x --set image.tag=t \
  --set "networkPolicy.dataSubnetCidrs={10.20.0.0/24}" \
  --set "config.DB_URL=jdbc:postgresql://ci:5432/db_of_consent_authorization_ci?sslmode=verify-full&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem" > rendered.yaml
python3 - rendered.yaml <<'PY'
import sys
docs = open(sys.argv[1]).read().split("\n---")
mount = "- name: rds-ca-bundle\n              mountPath: /etc/fintechbankx/rds-ca\n              readOnly: true"
volume = ("- name: rds-ca-bundle\n          configMap:\n            name: rds-ca-bundle\n"
          "            items:\n              - key: global-bundle.pem\n                path: global-bundle.pem")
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
base="-f $chart/values-dev.yaml --set image.repository=ci/x --set image.tag=t --set networkPolicy.dataSubnetCidrs={10.20.0.0/24}"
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
base="-f $chart/values-dev.yaml --set image.repository=ci/x --set image.tag=t --set networkPolicy.dataSubnetCidrs={10.20.0.0/24}"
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
  must_fail "is refused" --set "config.$key=optional:configtree:/etc/fintechbankx/config/"
done
must_fail "is refused" --set 'config.SPRING_APPLICATION_JSON={"spring.config.import":"file:/tmp/x.yml"}'
must_fail "is refused" --set config.SPRING_PROFILES_ACTIVE=local
for key in SPRING_CONFIG_IMPORT SPRING_CONFIG_LOCATION SPRING_CONFIG_ADDITIONAL_LOCATION; do
  must_fail "extraEnv" --set "extraEnv[0].name=$key" --set "extraEnv[0].value=optional:configtree:/etc/fintechbankx/config/"
done
# Any suffix and spring.config.name (cicd-templates 2caa48f fbx.datasourceOverrideName),
# spring.kafka.* and spring.ssl.* (protocol, trust store, SSL bundles), and the chart-owned
# deployment marker FBX_DEPLOYED in any spelling. Keys go through a values file, so
# spring.config.import[0] stays one key.
keys="$(mktemp -d)"
for key in SPRING_CONFIG_IMPORT_0 "'spring.config.import[0]'" SPRING_CONFIG_LOCATION_0 SPRING_CONFIG_ADDITIONAL_LOCATION_0 \
           SPRING_CONFIG_NAME spring.config.name SPRING_KAFKA_SECURITY_PROTOCOL spring.kafka.bootstrap-servers \
           SPRING_KAFKA_PROPERTIES_SSL_ENDPOINT_IDENTIFICATION_ALGORITHM SPRING_SSL_BUNDLE_PEM_RDS_TRUSTSTORE_CERTIFICATE \
           spring.ssl.bundle.jks.x.truststore.location FBX_DEPLOYED fbx.deployed Fbx-Deployed; do
  v="$keys/$(printf 'config %s' "$key" | tr -c 'A-Za-z0-9._-' '_').yaml"
  printf 'config:\n  %s: x\n' "$key" > "$v"
  must_fail "is refused" -f "$v"
  v="$keys/$(printf 'extraEnv %s' "$key" | tr -c 'A-Za-z0-9._-' '_').yaml"
  printf 'extraEnv:\n  - name: %s\n    value: x\n' "$key" > "$v"
  must_fail "extraEnv" -f "$v"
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

echo "--- Pods run the aws profile with the mounted RDS CA bundle path (startup TLS assertion)"
(
# AwsTransportSecurityConfiguration fails startup under the aws profile unless DB_URL
# verifies against DATABASE_CA_BUNDLE and Kafka is SASL_SSL (SSL with kafka-strimzi).
chart=deploy/helm/consent-authorization-service
base="-f $chart/values-dev.yaml --set image.repository=ci/x --set image.tag=t --set networkPolicy.dataSubnetCidrs={10.20.0.0/24}"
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
# DatabaseMigrationCommand applies JdbcTlsUrlPolicy to DB_URL when DATABASE_CA_BUNDLE is set.
chart=deploy/helm/consent-authorization-service
helm template ci "$chart" -f "$chart/values-dev.yaml" --set image.repository=ci/x --set image.tag=t \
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

echo "--- The chart renders the deployment marker FBX_DEPLOYED=true on every container that runs the TLS assertion"
(
# AwsTransportSecurityConfiguration is registered whatever the profiles; FBX_DEPLOYED makes it
# enforce (aws plus kafka-msk or kafka-strimzi, no local or test profile) and makes
# DatabaseMigrationCommand require DATABASE_CA_BUNDLE. Rendered directly, never from values.
chart=deploy/helm/consent-authorization-service
base="-f $chart/values-dev.yaml --set image.repository=ci/x --set image.tag=t --set networkPolicy.dataSubnetCidrs={10.20.0.0/24}"
base="$base --set config.DB_URL=jdbc:postgresql://ci:5432/x?sslmode=verify-full&sslrootcert=/etc/fintechbankx/rds-ca/global-bundle.pem"
for profile in msk strimzi; do
  helm template ci "$chart" $base --set kafka.profile=$profile > marker.yaml
  python3 - marker.yaml "Deployment/consent-authorization-service,Job/migrate" <<'PY'
import sys, yaml
docs = [d for d in yaml.safe_load_all(open(sys.argv[1])) if d]
want = set(sys.argv[2].split(","))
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
    env = [e for e in c.get("env", []) if e["name"] == "FBX_DEPLOYED"]
    assert env == [{"name": "FBX_DEPLOYED", "value": "true"}], f"{where} must set FBX_DEPLOYED=true once, as a literal, got {env}"
for cm in (d for d in docs if d["kind"] == "ConfigMap"):
    assert not [k for k in (cm.get("data") or {}) if "".join(ch for ch in k.upper() if ch.isalnum()) == "FBXDEPLOYED"], \
        f"ConfigMap {cm['metadata']['name']} must not carry FBX_DEPLOYED"
print("FBX_DEPLOYED=true on " + ", ".join(sorted(w for w, _ in containers)))
PY
done
rm -f marker.yaml
)
