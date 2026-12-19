#!/bin/sh
# The regression Job's main container (#132): newman with the suite, then the result to GitHub.
# Its exit code is newman's, so the Job fails when the suite does.
set -u
node /suite/cluster.js environment /work/environment.json || exit 1
ca=
[ -s /work/ca.pem ] && ca="--ssl-extra-ca-certs /work/ca.pem"
# shellcheck disable=SC2086
newman run /suite/paylink.postman_collection.json --environment /work/environment.json \
  --working-dir /suite --reporters cli,junit --reporter-junit-export /work/junit.xml \
  --color off --no-insecure-file-read $ca
status=$?
node /suite/cluster.js report /work/junit.xml "$status" || echo "Could not report to GitHub"
exit "$status"
