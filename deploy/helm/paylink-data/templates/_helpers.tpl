{{- define "data.labels" -}}
app.kubernetes.io/name: {{ .name }}
app.kubernetes.io/part-of: paylink
app.kubernetes.io/component: data
{{- end -}}

{{- define "data.restricted" -}}
allowPrivilegeEscalation: false
capabilities:
  drop: [ALL]
{{- end -}}

{{- /* data.roles: the service roles as "role=database ...", for the roles sidecar (#130). */ -}}
{{- define "data.roles" -}}
{{- $pairs := list -}}
{{- range $role, $db := .roles }}{{ $pairs = append $pairs (printf "%s=%s" $role $db) }}{{ end -}}
{{- join " " $pairs -}}
{{- end -}}

{{- /* data.networkPolicy: name, the apps allowed in, port, root context */ -}}
{{- define "data.networkPolicy" -}}
{{- if .root.Values.networkPolicy.enabled }}
---
apiVersion: networking.k8s.io/v1
kind: NetworkPolicy
metadata:
  name: {{ .name }}
  labels:
    {{- include "data.labels" . | nindent 4 }}
spec:
  podSelector:
    matchLabels:
      app.kubernetes.io/name: {{ .name }}
  policyTypes: [Ingress]
  ingress:
    - ports:
        - port: {{ .port }}
      from:
        - podSelector:
            matchExpressions:
              - key: app.kubernetes.io/name
                operator: In
                values: {{ toJson .from }}
    {{- with .root.Values.networkPolicy.allowCidrs }}
    - from:
        {{- range . }}
        - ipBlock:
            cidr: {{ . }}
        {{- end }}
    {{- end }}
{{- end }}
{{- end -}}

{{- /* The backup's bucket, keys and passphrase, for upload.sh and fetch.sh (rclone-env.sh). */ -}}
{{- define "data.backupEnv" -}}
{{- $b := .Values.backup -}}
- name: BACKUP_RETENTION_DAYS
  value: {{ $b.retentionDays | quote }}
{{- range $var, $key := dict "BACKUP_ENDPOINT" "endpoint" "BACKUP_REGION" "region" "BACKUP_BUCKET" "bucket" "BACKUP_ACCESS_KEY_ID" "access-key-id" "BACKUP_SECRET_ACCESS_KEY" "secret-access-key" }}
- name: {{ $var }}
  valueFrom: {secretKeyRef: {name: {{ $b.storeSecret }}, key: {{ $key }}}}
{{- end }}
{{- range $var, $key := dict "BACKUP_PASSPHRASE" "passphrase" "BACKUP_SALT" "salt" }}
- name: {{ $var }}
  valueFrom: {secretKeyRef: {name: {{ $b.cryptSecret }}, key: {{ $key }}}}
{{- end }}
{{- end -}}
