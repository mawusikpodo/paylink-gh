#!/usr/bin/env bash
# #127: a browser's login, from outside the cluster, without a browser. The web client's
# authorization-code flow with PKCE through the public login name: authorize, the login form,
# the code, the token. Prints the access token's claims and /userinfo. No token is printed.
#
#   deploy/scripts/login-check.sh https://login.<domain> <username>        # asks for the password
#   CA=~/.kube/paylink-k3d-ca.pem deploy/scripts/login-check.sh https://login.127.0.0.1.sslip.io <username>
#   API=https://api.<domain> deploy/scripts/login-check.sh ...   # and the gateway accepts the token
#   TOKEN_FILE=<path> deploy/scripts/login-check.sh ...  # and keeps the access token there (mode 600),
#                                                        # for a measurement that needs a real login
#
# The password is read from the terminal (or stdin), never from the command line.
set -euo pipefail
[[ $# == 2 ]] || { echo "usage: $0 <login base URL> <username>" >&2; exit 2; }
auth=${1%/} username=$2
client=${CLIENT_ID:-paylink-web}
redirect=${REDIRECT_URI:-http://localhost:5173/callback}

# From a pipe the password may have no final newline (kubectl ... | base64 -d): read then returns
# non-zero with the password read, and set -e would end the script without a word.
if [[ -t 0 ]]; then read -rsp "Password for $username: " password; echo >&2; else read -r password || true; fi

work=$(mktemp -d); trap 'rm -rf "$work"' EXIT
jar="$work/cookies"
c() { curl -sS ${CA:+--cacert "$CA"} -b "$jar" -c "$jar" "$@"; }
b64url() { openssl base64 -A | tr '+/' '-_' | tr -d '='; }
location() { c -o /dev/null -w '%{redirect_url}' "$@"; }
fail() { echo "FAILED: $*" >&2; exit 1; }
[[ -n $password ]] || fail "no password"

verifier=$(openssl rand 32 | b64url)
challenge=$(printf '%s' "$verifier" | openssl dgst -sha256 -binary | b64url)
state=$(openssl rand -hex 8)

# 1. The authorization request: not logged in, so to the login form.
to=$(location -G "$auth/oauth2/authorize" -d response_type=code -d "client_id=$client" \
  --data-urlencode "redirect_uri=$redirect" --data-urlencode "scope=openid profile" -d "state=$state" \
  -d "code_challenge=$challenge" -d code_challenge_method=S256)
[[ $to == "$auth/login" ]] || fail "authorize sent us to '$to', not $auth/login"
echo "1. authorize: to the login form ($to)"

# 2. The form, and its CSRF token.
csrf=$(c "$auth/login" | grep -oP 'name="_csrf"[^>]*value="\K[^"]+') || fail "no CSRF token on $auth/login"

# 3. Log in: back to the authorization request. The password goes in from a file, not argv.
printf 'username=%s&password=%s&_csrf=%s' "$(jq -rn --arg v "$username" '$v|@uri')" \
  "$(jq -rn --arg v "$password" '$v|@uri')" "$csrf" > "$work/form"
to=$(location --data-binary "@$work/form" -H 'Content-Type: application/x-www-form-urlencoded' "$auth/login")
[[ $to == "$auth/oauth2/authorize"* ]] || fail "login sent us to '$to' (wrong password, or the session was lost)"
echo "2. login: accepted, back to authorize"

# 4. The code, on the web app's redirect URI.
to=$(location "$to")
[[ $to == "$redirect?"* ]] || fail "expected a redirect to $redirect, got '$to'"
param() { sed -nE "s/.*[?&]$1=([^&#]*).*/\1/p" <<< "$to"; }
[[ $(param state) == "$state" ]] || fail "state does not match"
code=$(param code); [[ -n $code ]] || fail "no code in '$to'"
echo "3. code: issued to $redirect"

# 5. The token: a public client proves it started the flow with the verifier.
token=$(c "$auth/oauth2/token" -d grant_type=authorization_code --data-urlencode "code=$(printf '%b' "${code//%/\\x}")" \
  --data-urlencode "redirect_uri=$redirect" -d "client_id=$client" -d "code_verifier=$verifier" | jq -r '.access_token // empty')
[[ -n $token ]] || fail "no access token"
if [[ -n ${TOKEN_FILE:-} ]]; then (umask 077; printf '%s' "$token" > "$TOKEN_FILE"); fi
echo "4. token: issued. Its claims:"
cut -d. -f2 <<< "$token" | tr '_-' '/+' | { b=$(cat); while (( ${#b} % 4 )); do b+='='; done; base64 -d <<< "$b"; } \
  | jq '{iss, sub, aud, scope, roles, expires: (.exp | todate)}'
echo "5. userinfo:"
c -H "Authorization: Bearer $token" "$auth/userinfo" | jq .
if [[ -n ${API:-} ]]; then
  # The review queue: 200 for an ADMIN, 403 for a customer. Either way the gateway and
  # onboarding-service accepted the token (issuer, signature); 401 means they did not.
  status=$(c -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $token" "${API%/}/api/v1/onboarding/signups?size=1")
  [[ $status == 200 || $status == 403 ]] || fail "the gateway answered $status to the token"
  echo "6. gateway: token accepted ($status from the review queue)"
fi
echo "LOGIN OK"
