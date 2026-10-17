{{- define "consent.name" -}}
{{- .Chart.Name -}}
{{- end -}}

{{/*
The namespace every document is written to: .Values.namespace, else the release namespace.
It must be an RFC 1123 DNS label, as Kubernetes requires, so a value holding a newline or a
"---" document separator fails the render instead of closing its line and adding documents
the guard never sees. Every template writes it quoted as well.
*/}}
{{- define "consent.namespace" -}}
{{- $ns := toString (.Values.namespace | default .Release.Namespace) -}}
{{- if not (regexMatch "^[a-z0-9]([-a-z0-9]{0,61}[a-z0-9])?$" $ns) -}}
{{- fail (printf "namespace must be an RFC 1123 DNS label (lower-case letters, digits and '-', at most 63 characters, starting and ending with a letter or digit), got %q" $ns) -}}
{{- end -}}
{{- $ns -}}
{{- end -}}

{{/*
Selector labels of the service pods (cicd-templates 335a345). component=service keeps
the Service, PDB, NetworkPolicy, topology spread and the Deployment selector off the
Flyway migration Job pods, which share app.kubernetes.io/name=<service account> (the
mesh grants Aurora egress on that label) with component=db-migration.
*/}}
{{- define "consent.selectorLabels" -}}
app.kubernetes.io/name: {{ include "consent.name" . }}
app.kubernetes.io/instance: {{ .Release.Name }}
app.kubernetes.io/component: service
{{- end -}}

{{- define "consent.metaLabels" -}}
app.kubernetes.io/version: {{ .Values.image.tag | default .Chart.AppVersion | quote }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
helm.sh/chart: {{ .Chart.Name }}-{{ .Chart.Version }}
fintechbankx.io/service-id: {{ .Values.serviceId | quote }}
{{- end -}}

{{- define "consent.labels" -}}
{{ include "consent.selectorLabels" . }}
{{ include "consent.metaLabels" . }}
{{- end -}}

{{/* Labels of the Flyway migration Job and its pod: name = service account, component = db-migration. */}}
{{- define "consent.migrationSelectorLabels" -}}
app.kubernetes.io/name: {{ .Values.serviceAccount.name | quote }}
app.kubernetes.io/instance: {{ .Release.Name }}
app.kubernetes.io/component: db-migration
{{- end -}}

{{- define "consent.migrationLabels" -}}
{{ include "consent.migrationSelectorLabels" . }}
{{ include "consent.metaLabels" . }}
{{- end -}}

{{/* Pod labels required by the platform contract (Istio telemetry uses app/version). */}}
{{- define "consent.podLabels" -}}
{{ include "consent.selectorLabels" . }}
app.kubernetes.io/part-of: fintechbankx-open-finance
app: {{ include "consent.name" . }}
version: {{ .Values.image.tag | default .Chart.AppVersion | quote }}
fintechbankx.io/service-id: {{ .Values.serviceId | quote }}
sidecar.istio.io/inject: "true"
{{- end -}}

{{- define "consent.kafkaProfile" -}}
{{- if eq .Values.kafka.profile "strimzi" -}}kafka-strimzi{{- else if eq .Values.kafka.profile "msk" -}}kafka-msk{{- else -}}{{- fail "kafka.profile must be msk or strimzi" -}}{{- end -}}
{{- end -}}

{{/*
Strict parse of a JDBC URL in config (review #13). Equivalent of the shared chart's
parse (cicd-templates 13ca2c6 charts/fintechbankx-service/templates/_helpers.tpl:76-211),
so the driver can only use the TLS settings checked here:
- jdbc:postgresql:// with exactly one '?' and no fragment; nothing that looks like a
  parameter ('=', '&', ';' or '%') before the '?';
- exactly one sslmode, equal to verify-full, and exactly one sslrootcert, equal to
  <databaseCaBundle.mountPath>/<databaseCaBundle.key>;
- no other ssl* key (sslfactory, sslfactoryarg, sslhostnameverifier,
  sslpasswordcallback, sslcert, ...) and no service: they can switch verification
  off or redirect the connection;
- TLS keys in lower case only.
Plain [A-Za-z0-9_.-] parameter names and no %3D or %26 anywhere in the query are checked
identically by the vendored platform guard (_fbx_helpers.tpl, fbx.validateJdbcUrl), which
deployment.yaml runs on every config value; this parse no longer repeats them.
Arguments: dict "key" (config key), "url", "root" (expected sslrootcert path).
*/}}
{{- define "consent.strictJdbcUrl" -}}
{{- $url := toString .url -}}
{{- $hint := printf "config.%s must be jdbc:postgresql://<host>:5432/<db>?sslmode=verify-full&sslrootcert=%s (deploy/terraform output jdbc_url)" .key .root -}}
{{- if not (hasPrefix "jdbc:postgresql://" $url) -}}
{{- fail (printf "%s: not a jdbc:postgresql:// URL" $hint) -}}
{{- end -}}
{{- if or (contains "#" $url) (ne 2 (len (splitList "?" $url))) -}}
{{- fail (printf "%s: it needs exactly one '?' and no fragment" $hint) -}}
{{- end -}}
{{- if regexMatch "[=&;%]" (index (splitList "?" $url) 0) -}}
{{- fail (printf "%s: no parameter may come before the '?'" $hint) -}}
{{- end -}}
{{- $modes := 0 -}}
{{- $roots := 0 -}}
{{- range $pair := splitList "&" (index (splitList "?" $url) 1) -}}
{{- if not (contains "=" $pair) -}}
{{- fail (printf "%s: parameter %q has no value" $hint $pair) -}}
{{- end -}}
{{- $name := first (splitList "=" $pair) -}}
{{- $value := trimPrefix (printf "%s=" $name) $pair -}}
{{- if or (hasPrefix "ssl" (lower $name)) (eq (lower $name) "service") -}}
{{- if ne $name (lower $name) -}}
{{- fail (printf "%s: TLS keys are lower case only (%s)" $hint $name) -}}
{{- else if eq $name "sslmode" -}}
{{- $modes = add1 $modes -}}
{{- if ne $value "verify-full" -}}
{{- fail (printf "%s: sslmode=%s is not verify-full" $hint $value) -}}
{{- end -}}
{{- else if eq $name "sslrootcert" -}}
{{- $roots = add1 $roots -}}
{{- if ne $value $.root -}}
{{- fail (printf "%s: sslrootcert=%s is not the mounted RDS CA bundle" $hint $value) -}}
{{- end -}}
{{- else -}}
{{- fail (printf "%s: %s is refused (it can switch certificate verification off or redirect the connection)" $hint $name) -}}
{{- end -}}
{{- end -}}
{{- end -}}
{{- if ne $modes 1 -}}
{{- fail (printf "%s: sslmode must appear exactly once (found %d)" $hint $modes) -}}
{{- end -}}
{{- if ne $roots 1 -}}
{{- fail (printf "%s: sslrootcert must appear exactly once (found %d)" $hint $roots) -}}
{{- end -}}
{{- end -}}

{{/*
config.* must not reach the datasource or Flyway around the parsed URL keys (review #13):
- no spring.datasource.*, spring.flyway.*, spring.liquibase.* or spring.r2dbc.* key in
  any spelling (SPRING_DATASOURCE_URL, spring.datasource.url, SPRING_R2DBC_URL,
  SPRING_DATASOURCE_HIKARI_DATA_SOURCE_PROPERTIES_*), except SPRING_DATASOURCE_USERNAME;
- no key whose name, with '.', '_' and '-' dropped, contains jdbcurl, sslfactory or
  sslhostnameverifier (13ca2c6 _helpers.tpl:105-111);
- no jdbc: URL in any value other than the parsed keys;
- no JAVA_TOOL_OPTIONS, JDK_JAVA_OPTIONS, _JAVA_OPTIONS or JAVA_OPTS that mention jdbc,
  ssl, spring (spring.config.*, spring.profiles.* included), kafka, flyway, liquibase,
  datasource, r2dbc or application.json, or that read more options from a file (an
  '@' argument file, -XX:VMOptionsFile, -XX:Flags): system properties outrank the
  environment (13ca2c6 _helpers.tpl:113-121; cicd-templates 2caa48f fbx.validateJvmOptions).
  config.* has no valueFrom, and extraEnv is refused whole (below).
Arguments: dict "config" (.Values.config), "urlKeys" (keys parsed by consent.strictJdbcUrl).
*/}}
{{- define "consent.refuseDatasourceOverrides" -}}
{{- $urlKeys := .urlKeys -}}
{{- range $key, $value := .config -}}
{{- $norm := regexReplaceAll "[._-]" (lower $key) "" -}}
{{- if and (regexMatch "^spring(datasource|flyway|liquibase|r2dbc)" $norm) (ne $norm "springdatasourceusername") -}}
{{- fail (printf "config.%s is refused: spring.datasource.*, spring.flyway.*, spring.liquibase.* and spring.r2dbc.* come from application.yml and the chart (the URL goes in config.DB_URL, which is parsed; only SPRING_DATASOURCE_USERNAME may be set)" $key) -}}
{{- end -}}
{{- if regexMatch "jdbcurl|sslfactory|sslhostnameverifier" $norm -}}
{{- fail (printf "config.%s is refused: a key naming a JDBC URL, an SSL factory or a host name verifier can override the datasource around %s, which the chart parses" $key (join ", " $urlKeys)) -}}
{{- end -}}
{{- if and (not (has $key $urlKeys)) (regexMatch "(?i)jdbc:" (toString $value)) -}}
{{- fail (printf "config.%s is refused: a jdbc: URL belongs only in %s, which the chart parses" $key (join ", " $urlKeys)) -}}
{{- end -}}
{{- if and (has $norm (list "javatooloptions" "jdkjavaoptions" "javaoptions" "javaopts")) (regexMatch "(?i)jdbc|ssl|spring|kafka|flyway|liquibase|datasource|r2dbc|application[._-]?json|(^|\\s)@|-XX:(VMOptionsFile|Flags)" (toString $value)) -}}
{{- fail (printf "config.%s is refused: JVM options must not mention jdbc, ssl, spring, kafka, flyway, liquibase, datasource, r2dbc or application.json, nor read options from a file ('@' argument file, -XX:VMOptionsFile, -XX:Flags) (system properties would override the datasource, the Kafka client or the profiles past the chart's checks)" $key) -}}
{{- end -}}
{{- end -}}
{{- end -}}

{{/*
No configuration import or profile override from values (round 5):
- config.* must not set SPRING_CONFIG_IMPORT, SPRING_CONFIG_LOCATION,
  SPRING_CONFIG_ADDITIONAL_LOCATION (any spring.config.* spelling),
  SPRING_APPLICATION_JSON or SPRING_PROFILES_*: they can load another configuration,
  datasource included, or activate the local profile that switches the startup TLS
  assertion off.
  A configtree is allowed only as a chart-rendered value on
  optional:configtree:/etc/fintechbankx/config/; this chart renders none.
  Any suffix is refused too (SPRING_CONFIG_IMPORT_0, spring.config.import[0],
  SPRING_CONFIG_NAME): (?i)^spring[._-]?config[._-]?(import|location|
  additional[._-]?location|name), as cicd-templates 2caa48f fbx.datasourceOverrideName.
- config.* must not set spring.kafka.* in any spelling ((?i)^spring[._-]?kafka[._-]):
  the Kafka security protocol, its trust store or host name check come from the kafka-*
  profile. spring.ssl.* (an SSL bundle could replace the trust anchors) is refused by the
  vendored guard ((?i)^spring[._-]?ssl([._-]|$) and any ssl[._-]?bundle name, a superset
  of the rule this chart had).
- extraEnv: the chart renders none, so a value there would be silently ignored;
  it is refused, and settings go through config.* (checked above) instead.
Arguments: dict "config" (.Values.config), "extraEnv" (.Values.extraEnv).
*/}}
{{- define "consent.refuseConfigOverrides" -}}
{{- range $key, $value := .config -}}
{{- $norm := regexReplaceAll "[._-]" (lower $key) "" -}}
{{- if or (hasPrefix "springconfig" $norm) (eq $norm "springapplicationjson") (hasPrefix "springprofiles" $norm) -}}
{{- fail (printf "config.%s is refused: configuration imports and locations (SPRING_CONFIG_IMPORT, SPRING_CONFIG_LOCATION, SPRING_CONFIG_ADDITIONAL_LOCATION), SPRING_APPLICATION_JSON and the active profiles are chart-rendered only (a configtree only as optional:configtree:/etc/fintechbankx/config/)" $key) -}}
{{- end -}}
{{- if regexMatch "(?i)^spring[._-]?config[._-]?(import|location|additional[._-]?location|name)" $key -}}
{{- fail (printf "config.%s is refused: a config import, location or name can load a file or config tree that overrides the datasource past the sslmode=verify-full check; the chart renders no config import" $key) -}}
{{- end -}}
{{- if regexMatch "(?i)^spring[._-]?kafka[._-]" $key -}}
{{- fail (printf "config.%s is refused: spring.kafka.* comes from application.yml and the kafka-* profile (it sets the Kafka security protocol and trust)" $key) -}}
{{- end -}}
{{- end -}}
{{- with .extraEnv -}}
{{- $names := list -}}
{{- range $entry := . -}}
{{- $names = append $names (toString (get $entry "name")) -}}
{{- end -}}
{{- fail (printf "extraEnv is refused (%s): this chart renders no extraEnv; non-secret settings go in config.*, which is checked, and SPRING_CONFIG_IMPORT, SPRING_CONFIG_LOCATION and SPRING_CONFIG_ADDITIONAL_LOCATION are never accepted" (join ", " $names)) -}}
{{- end -}}
{{- end -}}

{{/*
ExternalSecret entries exactly as <template> renders them, in the shape fbx.guard reads
(secretKey, property, remoteSecretName), plus any dataFrom: the adapter (consent.guard)
passes what the chart writes, so a secretKey or remote key added to a template is checked
without a second list to keep in step. A document that does not parse fails the render.
Arguments: dict "root" (.) and either "template" (file name under templates/) or "define"
(a define of this chart that renders ExternalSecrets). Returns YAML
{data: [...], dataFrom: [...]}.
*/}}
{{- define "consent.renderedSecretData" -}}
{{- $data := list -}}
{{- $dataFrom := list -}}
{{- $text := "" -}}
{{- if .define -}}
{{- $text = include .define .root -}}
{{- else -}}
{{- $text = include (print .root.Template.BasePath "/" .template) .root -}}
{{- end -}}
{{- range $doc := splitList "\n---" $text -}}
{{- if regexMatch "(?m)^[^#\\s]" $doc -}}
{{- $o := fromYaml $doc -}}
{{- if hasKey $o "Error" -}}
{{- fail (printf "%s does not render as YAML: %s" $.template $o.Error) -}}
{{- end -}}
{{- if eq (toString $o.kind) "ExternalSecret" -}}
{{- $spec := $o.spec | default dict -}}
{{- range $e := ($spec.data | default list) -}}
{{- $ref := $e.remoteRef | default dict -}}
{{- $data = append $data (dict "secretKey" $e.secretKey "property" $ref.property "remoteSecretName" $ref.key) -}}
{{- end -}}
{{- $dataFrom = concat $dataFrom ($spec.dataFrom | default list) -}}
{{- end -}}
{{- end -}}
{{- end -}}
{{- toYaml (dict "data" $data "dataFrom" $dataFrom) -}}
{{- end -}}

{{/*
Adapter to the vendored platform guard (_fbx_helpers.tpl, fbx.guard; platform chart README,
"Vendoring the guard"). deployment.yaml and migration-job.yaml call it as their first
action, so both workloads render only after the guard has passed. It maps every value of
this chart that feeds one of the guard's routes; a key left out is never checked:
- config: .Values.config (ConfigMap, envFrom of the service container; DB_URL also the
  migration Job's env).
- extraEnv: .Values.extraEnv (refused whole by consent.refuseConfigOverrides, the chart renders
  none) plus every env value the templates interpolate from values, so the guard refuses '$('
  in them (Kubernetes expands $(VAR) in env[].value), and, with kafka.profile strimzi, the
  KAFKA_TLS_CERT, KAFKA_TLS_KEY and KAFKA_TLS_CA entries the Deployment maps with
  secretKeyRef from kafka.strimzi.tlsSecretName (the guard accepts them only that way).
  SPRING_PROFILES_ACTIVE (aws plus the kafka-* profile, configmap.yaml) is a chart-rendered
  literal and is not passed: the guard refuses every spring.profiles.* name it is given. The
  startup TLS assertion needs no chart-rendered switch: it is on by default
  (fintechbankx.tls.enforce, which the guard refuses).
- envFrom, extraEnvFrom: no such values; mapped so that a value set there (which no template
  renders) is refused rather than ignored.
- javaToolOptions: the chart has no such value and renders none; a value set there is refused
  below. JVM options can only come from config.*, where the guard checks JAVA_TOOL_OPTIONS,
  JDK_JAVA_OPTIONS and _JAVA_OPTIONS.
- externalSecret.data / extraData as values: the chart renders its own entries only; a value
  set there is refused below rather than ignored.
- databaseCa: databaseCaBundle (mountPath, key, configMapName: the values both workloads
  mount), always mounted (enabled); the guard pins them to /etc/fintechbankx/rds-ca,
  global-bundle.pem and rds-ca-bundle, and every JDBC URL must carry
  sslrootcert=<mountPath>/<key>.
- kafka.runtime: kafka.profile (msk or strimzi, the same names).
- externalSecret: data = the entries externalsecret.yaml renders (db, oidc-client,
  internal-auth), extraData = the migration Job's ExternalSecret (consent.migrationExternalSecret,
  rendered whenever migration.enabled), dataFrom = any dataFrom either renders plus
  .Values.externalSecret.dataFrom (refused).
*/}}
{{- define "consent.guard" -}}
{{- $env := list
      (dict "name" "METRICS_APP_TAG" "value" (toString .Values.serviceAccount.name))
      (dict "name" "DATABASE_CA_BUNDLE" "value" (printf "%s/%s" .Values.databaseCaBundle.mountPath .Values.databaseCaBundle.key))
      (dict "name" "FLYWAY_USER" "value" (toString .Values.migration.ownerRole))
      (dict "name" "DB_RUNTIME_ROLE" "value" (toString .Values.config.DB_USERNAME)) -}}
{{- if eq (toString .Values.kafka.profile) "strimzi" -}}
{{- range $name, $key := dict "KAFKA_TLS_CERT" "user.crt" "KAFKA_TLS_KEY" "user.key" "KAFKA_TLS_CA" "ca.crt" -}}
{{- $env = append $env (dict "name" $name "valueFrom" (dict "secretKeyRef" (dict "name" (toString $.Values.kafka.strimzi.tlsSecretName) "key" $key))) -}}
{{- end -}}
{{- end -}}
{{- $app := fromYaml (include "consent.renderedSecretData" (dict "root" . "template" "externalsecret.yaml")) -}}
{{- $migration := dict -}}
{{- if .Values.migration.enabled -}}
{{- $migration = fromYaml (include "consent.renderedSecretData" (dict "root" . "define" "consent.migrationExternalSecret")) -}}
{{- end -}}
{{- if .Values.javaToolOptions -}}
{{- fail "javaToolOptions is not supported by this chart (it renders no JAVA_TOOL_OPTIONS of its own); set config.JAVA_TOOL_OPTIONS, which the guard checks" -}}
{{- end -}}
{{- range $k := list "data" "extraData" -}}
{{- if index ($.Values.externalSecret | default dict) $k -}}
{{- fail (printf "externalSecret.%s is not supported by this chart: it renders its own ExternalSecret entries (templates/externalsecret.yaml), which the guard checks" $k) -}}
{{- end -}}
{{- end -}}
{{- include "fbx.guard" (dict "Values" (dict
      "config" .Values.config
      "extraEnv" (concat (.Values.extraEnv | default list) $env)
      "envFrom" .Values.envFrom
      "extraEnvFrom" .Values.extraEnvFrom
      "javaToolOptions" ""
      "databaseCa" (dict "enabled" true "mountPath" .Values.databaseCaBundle.mountPath "key" .Values.databaseCaBundle.key
        "configMapName" .Values.databaseCaBundle.configMapName)
      "kafka" (dict "runtime" .Values.kafka.profile)
      "externalSecret" (dict "enabled" true "data" ($app.data | default list) "extraData" ($migration.data | default list)
        "dataFrom" (concat ($app.dataFrom | default list) ($migration.dataFrom | default list) (.Values.externalSecret.dataFrom | default list))))) -}}
{{- end -}}

{{/*
Schema-owner credential for the migration Job only (<env>/consent-authorization-service/db-migration).
A define rather than inline in migration-job.yaml: consent.guard reads its entries, and
migration-job.yaml calls consent.guard first, so rendering that template from the guard
would recurse.
*/}}
{{- define "consent.migrationExternalSecret" -}}
{{- $env := required "environment is required (dev, staging, prod)" .Values.environment }}
{{- $prefix := printf "%s/%s" $env (include "consent.name" .) }}
# Schema-owner credential for the migration Job only (<env>/consent-authorization-service/db-migration).
# A hook, so it exists before the Job on first install; the runtime pods never mount it.
apiVersion: external-secrets.io/v1beta1
kind: ExternalSecret
metadata:
  name: {{ include "consent.name" . }}-db-migration
  namespace: {{ include "consent.namespace" . | quote }}
  labels:
    {{- include "consent.migrationLabels" . | nindent 4 }}
  annotations:
    helm.sh/hook: pre-install,pre-upgrade
    helm.sh/hook-weight: "-10"
    helm.sh/hook-delete-policy: before-hook-creation
spec:
  refreshInterval: {{ .Values.externalSecret.refreshInterval | quote }}
  secretStoreRef:
    kind: ClusterSecretStore
    name: {{ .Values.externalSecret.storeName | quote }}
  target:
    name: {{ include "consent.name" . }}-db-migration
    creationPolicy: Owner
  data:
    - secretKey: "FLYWAY_PASSWORD"
      remoteRef:
        key: {{ printf "%s/db-migration" $prefix | quote }}
        property: "password"
{{- end -}}

{{/*
The image reference "<image.repository>@<image.digest>": the digest the pipeline built and cosign
verified (helm-deploy passes it as image.digest and its render guard refuses any other image form).
image.digest has no default and must be sha256:<64 hex>. image.tag is optional and only labels the
pods (the version); "latest" in any case is still refused there, since it would name another build.
*/}}
{{- define "consent.image" -}}
{{- $repository := required "image.repository is required" .Values.image.repository -}}
{{- if regexMatch "[:@]" (regexReplaceAll "^[^/]*/" $repository "") -}}
{{- fail (printf "image.repository must not carry a tag or digest, got %q: the image is repository@image.digest (a registry host:port is allowed)" $repository) -}}
{{- end -}}
{{- $tag := toString (.Values.image.tag | default "") -}}
{{- if eq (lower (trim $tag)) "latest" -}}
{{- fail (printf "image.tag %q is refused: use the immutable tag the pipeline built (the git SHA); a mutable tag lets a restarted pod run another build than the one released" $tag) -}}
{{- end -}}
{{- if and $tag (or (gt (len $tag) 63) (not (regexMatch "^[A-Za-z0-9]([A-Za-z0-9._-]*[A-Za-z0-9])?$" $tag))) -}}
{{- fail (printf "image.tag must be a label value (at most 63 characters of A-Z a-z 0-9 . _ -, alphanumeric at both ends), got %q: it only names the version labels" $tag) -}}
{{- end -}}
{{- $digest := toString (required "image.digest is required: the chart renders images only as repository@digest" .Values.image.digest) -}}
{{- if not (regexMatch "^sha256:[0-9a-f]{64}$" $digest) -}}
{{- fail (printf "image.digest %q is refused: it must be sha256:<64 lowercase hex>, the digest the pipeline built and signed" $digest) -}}
{{- end -}}
{{- printf "%s@%s" $repository $digest -}}
{{- end -}}
