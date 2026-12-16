{{- define "paylink.name" -}}
{{- required "values: name is required (e.g. api-gateway)" .Values.name -}}
{{- end -}}

{{- define "paylink.selectorLabels" -}}
app.kubernetes.io/name: {{ include "paylink.name" . }}
app.kubernetes.io/part-of: paylink
{{- end -}}

{{- define "paylink.labels" -}}
{{ include "paylink.selectorLabels" . }}
app.kubernetes.io/version: {{ .Values.image.tag | default "unset" | trunc 63 | quote }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
helm.sh/chart: {{ printf "%s-%s" .Chart.Name .Chart.Version }}
{{- end -}}

{{- define "paylink.image" -}}
{{- $tag := required "values: image.tag is required" .Values.image.tag -}}
{{- with .Values.image.registry }}{{ . }}/{{ end }}paylink-{{ include "paylink.name" . }}:{{ $tag }}
{{- end -}}

{{- /* The port the probes use: Actuator's own port if the app has one. */ -}}
{{- define "paylink.probePort" -}}
{{- if .Values.ports.management }}management{{ else }}http{{ end -}}
{{- end -}}
