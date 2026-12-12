#!/usr/bin/env bash
# Smoke test for the running stack (docker compose up -d --wait), through the gateway only.
# One user journey across every service: register, login, profile, follow, post, feed, notifications.
# Usage: scripts/smoke-test.sh [gateway-url]     (default http://localhost:8080)
set -uo pipefail

G="${1:-http://localhost:8080}"
PY="$(command -v python3 || command -v python)"
PASS=0; FAIL=0
S="$(date +%s)$RANDOM"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

check() { # <description> <expected> <actual>
  if [ "$2" = "$3" ]; then PASS=$((PASS + 1)); echo "PASS  $1"; else FAIL=$((FAIL + 1)); echo "FAIL  $1 (expected '$2', got '$3')"; fi
}
call() { # curl args... -> sets STATUS and BODY
  local out; out=$(curl -s -w $'\n%{http_code}' "$@"); STATUS=${out##*$'\n'}; BODY=${out%$'\n'*}
}
json() { "$PY" -c "import sys, json; d = json.load(sys.stdin); print($1)" <<< "$BODY"; }
register() { call -X POST "$G/auth/register" -H 'Content-Type: application/json' \
  -d "{\"username\":\"$1\",\"email\":\"$1@example.com\",\"password\":\"password123\"}"; }
login() { call -X POST "$G/auth/login" -H 'Content-Type: application/json' \
  -d "{\"username\":\"$1\",\"password\":\"password123\"}"; json "d['token']"; }
# eventually <seconds> <command...>: retries until the command succeeds (asynchronous consumers)
eventually() { local end=$((SECONDS + $1)); shift; until "$@"; do [ $SECONDS -ge $end ] && return 1; sleep 1; done; }

# Warm-up: the gateway's circuit breaker times out after 1 s by default (fixed in Phase 9), which a
# cold first registration can exceed even though it succeeds
register "warm$S" > /dev/null

A="alice$S"; B="bob$S"
register "$A"; check "register alice -> 201" 201 "$STATUS"
register "$B"; check "register bob -> 201" 201 "$STATUS"
TA=$(login "$A"); TB=$(login "$B")
check "login returns tokens" yes "$([ -n "$TA" ] && [ -n "$TB" ] && echo yes)"

call "$G/api/users/me"; check "no token -> 401" 401 "$STATUS"

profile_ready() { call "$G/api/users/me" -H "Authorization: Bearer $1"; [ "$STATUS" = 200 ]; }
eventually 30 profile_ready "$TA"; check "user-service projected alice's profile (user.created)" 200 "$STATUS"
A_ID=$(json "d['id']")
eventually 30 profile_ready "$TB"; B_ID=$(json "d['id']")

call -X POST "$G/api/follow/$A_ID" -H "Authorization: Bearer $TB"
check "bob follows alice -> 204" 204 "$STATUS"
sleep 3 # let feed-service record the follower before alice posts

printf '\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR' > "$TMP/photo.png"
IMG="$TMP/photo.png"; command -v cygpath > /dev/null && IMG="$(cygpath -w "$IMG")"
call -X POST "$G/api/posts" -H "Authorization: Bearer $TA" -F "image=@$IMG;type=image/png" --form-string "caption=smoke $S"
check "alice creates a post -> 201" 201 "$STATUS"
POST_ID=$(json "d['id']"); IMAGE_URL=$(json "d['imageUrl']")
check "image is served through the gateway" 200 "$(curl -s -o /dev/null -w '%{http_code}' "$IMAGE_URL")"

in_feed() { call "$G/api/feed" -H "Authorization: Bearer $TB"; [ "$(json "d['items'][0]['postId'] if d['items'] else ''")" = "$POST_ID" ]; }
eventually 30 in_feed; check "post reached bob's feed (outbox -> post.created -> fan-out)" yes "$(in_feed && echo yes)"

notified() { call "$G/api/notifications" -H "Authorization: Bearer $TA"; [ "$(json "len(d['items'])")" -ge 1 ]; }
eventually 30 notified; check "alice got a follow notification (follow.created)" yes "$(notified && echo yes)"

for svc in auth-service user-service post-service follow-service notification-service feed-service; do
  call "$G/aggregate/$svc/v3/api-docs"; check "OpenAPI spec for $svc via gateway" 200 "$STATUS"
done

echo; echo "Smoke test: $PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
