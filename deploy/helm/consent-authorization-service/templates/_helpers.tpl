{{- define "consent.name" -}}
{{- .Chart.Name -}}
{{- end -}}

{{- define "consent.namespace" -}}
{{- .Values.namespace | default .Release.Namespace -}}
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
fintechbankx.io/service-id: {{ .Values.serviceId }}
{{- end -}}

{{- define "consent.labels" -}}
{{ include "consent.selectorLabels" . }}
{{ include "consent.metaLabels" . }}
{{- end -}}

{{/* Labels of the Flyway migration Job and its pod: name = service account, component = db-migration. */}}
{{- define "consent.migrationSelectorLabels" -}}
app.kubernetes.io/name: {{ .Values.serviceAccount.name }}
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
version: {{ .Values.image.tag | quote }}
fintechbankx.io/service-id: {{ .Values.serviceId }}
sidecar.istio.io/inject: "true"
{{- end -}}

{{- define "consent.kafkaProfile" -}}
{{- if eq .Values.kafka.profile "strimzi" -}}kafka-strimzi{{- else if eq .Values.kafka.profile "msk" -}}kafka-msk{{- else -}}{{- fail "kafka.profile must be msk or strimzi" -}}{{- end -}}
{{- end -}}
