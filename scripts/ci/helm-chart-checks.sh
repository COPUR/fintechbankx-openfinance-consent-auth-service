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
