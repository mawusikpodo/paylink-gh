{{- define "regression.labels" -}}
app.kubernetes.io/name: regression
app.kubernetes.io/part-of: paylink
app.kubernetes.io/component: test
{{- end -}}

{{- define "regression.restricted" -}}
allowPrivilegeEscalation: false
readOnlyRootFilesystem: true
capabilities:
  drop: [ALL]
{{- end -}}
