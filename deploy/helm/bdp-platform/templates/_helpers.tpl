{{- define "bdp-platform.name" -}}
{{- default .Chart.Name .Values.nameOverride | trunc 63 | trimSuffix "-" -}}
{{- end -}}

{{- define "bdp-platform.fullname" -}}
{{- if .Values.fullnameOverride -}}
{{- .Values.fullnameOverride | trunc 63 | trimSuffix "-" -}}
{{- else -}}
{{- $name := default .Chart.Name .Values.nameOverride -}}
{{- if contains $name .Release.Name -}}
{{- .Release.Name | trunc 63 | trimSuffix "-" -}}
{{- else -}}
{{- printf "%s-%s" .Release.Name $name | trunc 63 | trimSuffix "-" -}}
{{- end -}}
{{- end -}}
{{- end -}}

{{- define "bdp-platform.chart" -}}
{{- printf "%s-%s" .Chart.Name .Chart.Version | replace "+" "_" | trunc 63 | trimSuffix "-" -}}
{{- end -}}

{{- define "bdp-platform.commonLabels" -}}
helm.sh/chart: {{ include "bdp-platform.chart" . }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
app.kubernetes.io/part-of: bdp-platform
app.kubernetes.io/version: {{ .Chart.AppVersion | quote }}
{{- end -}}

{{- define "bdp-platform.serverSelectorLabels" -}}
app.kubernetes.io/name: {{ include "bdp-platform.name" . }}
app.kubernetes.io/instance: {{ .Release.Name }}
app.kubernetes.io/component: server
{{- end -}}

{{- define "bdp-platform.workerSelectorLabels" -}}
app.kubernetes.io/name: {{ include "bdp-platform.name" . }}
app.kubernetes.io/instance: {{ .Release.Name }}
app.kubernetes.io/component: worker
{{- end -}}

{{- define "bdp-platform.serverSecretName" -}}
{{- if .Values.server.secret.existingSecret -}}
{{- .Values.server.secret.existingSecret -}}
{{- else -}}
{{- printf "%s-server-secret" (include "bdp-platform.fullname" .) -}}
{{- end -}}
{{- end -}}

{{- define "bdp-platform.workerSecretName" -}}
{{- if .Values.worker.secret.existingSecret -}}
{{- .Values.worker.secret.existingSecret -}}
{{- else -}}
{{- printf "%s-worker-secret" (include "bdp-platform.fullname" .) -}}
{{- end -}}
{{- end -}}
