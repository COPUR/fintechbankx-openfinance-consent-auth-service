{{- define "consent.name" -}}
{{- .Chart.Name -}}
{{- end -}}

{{- define "consent.namespace" -}}
{{- .Values.namespace | default .Release.Namespace -}}
{{- end -}}

{{- define "consent.selectorLabels" -}}
app.kubernetes.io/name: {{ include "consent.name" . }}
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end -}}

{{- define "consent.labels" -}}
{{ include "consent.selectorLabels" . }}
app.kubernetes.io/version: {{ .Values.image.tag | default .Chart.AppVersion | quote }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
helm.sh/chart: {{ .Chart.Name }}-{{ .Chart.Version }}
fintechbankx.io/service-id: {{ .Values.serviceId }}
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
