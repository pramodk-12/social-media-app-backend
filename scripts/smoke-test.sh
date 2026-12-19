#!/usr/bin/env bash
# Smoke test for the running stack (docker compose up -d --wait), through the gateway only.
# One user journey across every service: register, login, tokens (published keys, refresh, reuse,
# logout, forged tokens), profile, follow, post, feed, notifications,
# likes, comments and counts, delete; then checks the events on Kafka (through the kafka container), that a redelivered event is
# absorbed by every consumer, that a celebrity's posts reach feeds without fan-out (the compose stack
# sets the celebrity threshold to 2 followers), that the request was traced end to end, that metrics
# and dashboards are live, that the stack degrades and recovers when post-service is stopped (it stops
# and starts the post-service container), and finally that the rate limiter refuses a client that
# spends its bucket.
# Each run makes 6 login and register calls; the gateway allows 10 per IP, refilling 10 a minute, so
# wait about half a minute between runs. (Refresh and logout are limited like any other API call.)
# Usage: scripts/smoke-test.sh [gateway-url]     (default http://localhost:8080)
# Observability URLs default to the compose ports: PROMETHEUS_URL, JAEGER_URL, GRAFANA_URL
set -uo pipefail

G="${1:-http://localhost:8080}"
PROM="${PROMETHEUS_URL:-http://localhost:9090}"
JAEGER="${JAEGER_URL:-http://localhost:16686}"
GRAFANA="${GRAFANA_URL:-http://localhost:3000}"
COMPOSE_FILE="$(dirname "$0")/../docker-compose.yml"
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
# login <user>: prints the access token; the whole response is kept in $TMP/login-<user>
login() { call -X POST "$G/auth/login" -H 'Content-Type: application/json' \
  -d "{\"username\":\"$1\",\"password\":\"password123\"}"; echo "$BODY" > "$TMP/login-$1"; json "d['accessToken']"; }
refresh_token_of() { "$PY" -c "import sys, json; print(json.load(sys.stdin)['refreshToken'])" < "$TMP/login-$1"; }
# session <refresh|logout> <refresh token>
session() { call -X POST "$G/auth/$1" -H 'Content-Type: application/json' -d "{\"refreshToken\":\"$2\"}"; }
# eventually <seconds> <command...>: retries until the command succeeds (asynchronous consumers)
eventually() { local end=$((SECONDS + $1)); shift; until "$@"; do [ $SECONDS -ge $end ] && return 1; sleep 1; done; }
# prom <PromQL>: the first result's value, or empty
prom() { call -G "$PROM/api/v1/query" --data-urlencode "query=$1"; json "d['data']['result'][0]['value'][1] if d['data']['result'] else ''"; }

A="alice$S"; B="bob$S"
register "$A"; check "register alice -> 201" 201 "$STATUS"
register "$B"; check "register bob -> 201" 201 "$STATUS"
TA=$(login "$A"); TB=$(login "$B")
check "login returns tokens" yes "$([ -n "$TA" ] && [ -n "$TB" ] && echo yes)"

call "$G/api/users/me"; check "no token -> 401" 401 "$STATUS"
check "gateway error carries a traceId" yes "$([ -n "$(json "d.get('traceId', '')")" ] && echo yes)"

# ---------- tokens: RS256 with published keys, rotating refresh tokens ----------

call "$G/.well-known/jwks.json"
check "auth-service's public keys are published through the gateway" "200 RSA False" \
  "$STATUS $(json "d['keys'][0]['kty']") $(json "any('d' in k for k in d['keys'])")"
# Alice's header and signature around bob's payload: a valid signature, but not over these claims
FORGED="${TA%%.*}.$(echo "$TB" | cut -d. -f2).${TA##*.}"
call "$G/api/users/me" -H "Authorization: Bearer $FORGED" -D "$TMP/auth-headers"
check "a token whose payload was swapped -> 401, invalid_token (RFC 6750)" "401 yes" \
  "$STATUS $(grep -qi '^www-authenticate: Bearer error="invalid_token"' "$TMP/auth-headers" && echo yes)"

RA1=$(refresh_token_of "$A")
session refresh "$RA1"; RA2=$(json "d['refreshToken']"); TA2=$(json "d['accessToken']")
check "a refresh token buys a new pair, and a new refresh token" "200 yes" "$STATUS $([ -n "$RA2" ] && [ "$RA2" != "$RA1" ] && echo yes)"
call "$G/api/users/me" -H "Authorization: Bearer $TA2"
check "the refreshed access token works (user-service answers, 200 or 404 before its profile exists)" yes \
  "$([ "$STATUS" = 200 ] || [ "$STATUS" = 404 ] && echo yes)"
session refresh "$RA1"; check "the used refresh token presented again -> 401" 401 "$STATUS"
session refresh "$RA2"; check "and that reuse ended the session: the newer refresh token -> 401 too" 401 "$STATUS"
RB1=$(refresh_token_of "$B")
session logout "$RB1"; check "logout -> 204" 204 "$STATUS"
session refresh "$RB1"; check "after logout the refresh token -> 401" 401 "$STATUS"

profile_ready() { call "$G/api/users/me" -H "Authorization: Bearer $1"; [ "$STATUS" = 200 ]; }
eventually 30 profile_ready "$TA"; check "user-service projected alice's profile (user.events: user.created)" 200 "$STATUS"
A_ID=$(json "d['id']")
eventually 30 profile_ready "$TB"; B_ID=$(json "d['id']")
call "$G/api/users/me" -H "Authorization: Bearer $TB" -H "X-User-Id: $A_ID"
check "a client-sent X-User-Id is ignored: bob still gets his own profile" "$B_ID" "$(json "d['id']")"

call -X POST "$G/api/follow/$A_ID" -H "Authorization: Bearer $TB"
check "bob follows alice -> 204" 204 "$STATUS"
sleep 3 # let feed-service record the follower before alice posts

printf '\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR' > "$TMP/photo.png"
IMG="$TMP/photo.png"; command -v cygpath > /dev/null && IMG="$(cygpath -w "$IMG")"
call -X POST "$G/api/posts" -H "Authorization: Bearer $TA" -F "image=@$IMG;type=image/png" --form-string "caption=smoke $S" \
  -D "$TMP/post-headers"
check "alice creates a post -> 201" 201 "$STATUS"
TRACE_ID=$(tr -d '\r' < "$TMP/post-headers" | awk -F': ' 'tolower($1) == "x-trace-id" { print $2 }')
check "gateway returns the request's X-Trace-Id" yes "$([ ${#TRACE_ID} -eq 32 ] && echo yes)"
POST_ID=$(json "d['id']"); IMAGE_URL=$(json "d['imageUrl']")
check "image is served through the gateway" 200 "$(curl -s -o /dev/null -w '%{http_code}' "$IMAGE_URL")"

in_feed() { call "$G/api/feed" -H "Authorization: Bearer $TB"; [ "$(json "d['items'][0]['postId'] if d['items'] else ''")" = "$POST_ID" ]; }
eventually 30 in_feed; check "post reached bob's feed (outbox -> post.events -> fan-out)" yes "$(in_feed && echo yes)"

notified() { call "$G/api/notifications" -H "Authorization: Bearer $TA"; [ "$(json "len(d['items'])")" -ge 1 ]; }
eventually 30 notified; check "alice got a follow notification (follow.events: follow.created)" yes "$(notified && echo yes)"

# ---------- likes, comments and counts ----------

# A second post, so the first one's event history above stays post.created then post.deleted
call -X POST "$G/api/posts" -H "Authorization: Bearer $TA" -F "image=@$IMG;type=image/png" --form-string "caption=engage $S"
P2=$(json "d['id']")
call -X PUT "$G/api/posts/$P2/like" -H "Authorization: Bearer $TB"; check "bob likes alice's post -> 204" 204 "$STATUS"
call -X PUT "$G/api/posts/$P2/like" -H "Authorization: Bearer $TB"; check "a second like (double tap) -> 204" 204 "$STATUS"
call -X PUT "$G/api/posts/$P2/like" -H "Authorization: Bearer $TA"; check "alice likes her own post -> 204" 204 "$STATUS"
# stats <token> <expression over the post's stats>
stats() { call "$G/api/posts/stats?ids=$P2" -H "Authorization: Bearer $1"; json "(lambda s: $2)(d[0])"; }
liked_twice() { [ "$(stats "$TB" "s['likeCount']")" = 2 ]; }
eventually 30 liked_twice; check "likeCount counts each person once (post.liked -> counter)" 2 "$(stats "$TB" "s['likeCount']")"
check "bob sees likedByMe" True "$(stats "$TB" "s['likedByMe']")"
call "$G/api/posts/$P2" -H "Authorization: Bearer $TB"
check "the post itself carries the counts and likedByMe" "2 True" "$(json "f\"{d['likeCount']} {d['likedByMe']}\"")"

comment() { call -X POST "$G/api/posts/$P2/comments" -H "Authorization: Bearer $TB" -H 'Content-Type: application/json' \
  -H "Idempotency-Key: smoke-$S" -d "{\"text\":\"$1\"}" -D "$TMP/comment-headers"; }
comment "nice photo"; check "bob comments with an Idempotency-Key -> 201" 201 "$STATUS"; C_ID=$(json "d['id']")
comment "nice photo"; check "the retry with the same key -> 201" 201 "$STATUS"
check "the retry returns the first comment, not a second one" "$C_ID" "$(json "d['id']")"
check "the retry is marked Idempotent-Replayed" true \
  "$(tr -d '\r' < "$TMP/comment-headers" | awk -F': ' 'tolower($1) == "idempotent-replayed" { print $2 }')"
comment "something else"; check "the same key for different words -> 422" 422 "$STATUS"
commented() { [ "$(stats "$TB" "s['commentCount']")" = 1 ]; }
eventually 30 commented; check "commentCount is 1 (comment.created -> counter)" 1 "$(stats "$TB" "s['commentCount']")"

# kinds: alice's notifications as "FOLLOW=n LIKE=n COMMENT=n"
kinds() { call "$G/api/notifications" -H "Authorization: Bearer $TA"
  json "' '.join(f\"{t}={sum(1 for i in d['items'] if i['type'] == t)}\" for t in ('FOLLOW', 'LIKE', 'COMMENT'))"; }
engaged() { [ "$(kinds)" = "FOLLOW=1 LIKE=1 COMMENT=1" ]; }
eventually 30 engaged
check "alice was told of bob's like and comment, once each, and not of her own like" "FOLLOW=1 LIKE=1 COMMENT=1" "$(kinds)"

call -X DELETE "$G/api/posts/$P2/like" -H "Authorization: Bearer $TB"; check "bob unlikes -> 204" 204 "$STATUS"
unliked() { [ "$(stats "$TB" "s['likeCount']") $(kinds)" = "1 FOLLOW=1 LIKE=0 COMMENT=1" ]; }
eventually 30 unliked
check "the unlike takes the count down and the like notification away (post.unliked)" "1 FOLLOW=1 LIKE=0 COMMENT=1" \
  "$(stats "$TB" "s['likeCount']") $(kinds)"
check "bob no longer sees likedByMe" False "$(stats "$TB" "s['likedByMe']")"
# feed_item <token> <post id> <expression over the item>: from that user's feed page
feed_item() { call "$G/api/feed" -H "Authorization: Bearer $1"
  json "next(((lambda i: $3)(i) for i in d['items'] if i['postId'] == '$2'), 'absent')"; }
check "feed items carry the counts, as bob sees them (feed-service -> post-service)" "1 1 False" \
  "$(feed_item "$TB" "$P2" "f\"{i['likeCount']} {i['commentCount']} {i['likedByMe']}\"")"

follow_counts() { call "$G/api/follow/counts/$1" -H "Authorization: Bearer $TA"; json "f\"{d['followers']} {d['following']}\""; }
counted() { [ "$(follow_counts "$A_ID")" = "1 0" ] && [ "$(follow_counts "$B_ID")" = "0 1" ]; }
eventually 30 counted
check "follow counts: alice has 1 follower, bob follows 1 (follow.events -> counter)" "1 0 / 0 1" \
  "$(follow_counts "$A_ID") / $(follow_counts "$B_ID")"

call -X DELETE "$G/api/posts/$POST_ID" -H "Authorization: Bearer $TA"; check "alice deletes the post -> 204" 204 "$STATUS"
out_of_feed() { call "$G/api/feed" -H "Authorization: Bearer $TB"; [ "$(json "sum(1 for i in d['items'] if i['postId'] == '$POST_ID')")" = 0 ]; }
eventually 30 out_of_feed; check "deleted post left bob's feed (post.events: post.deleted)" yes "$(out_of_feed && echo yes)"

# ---------- events ----------

# The post's records as Kafka stores them: CloudEvents headers, the post id as key, in order
# MSYS_NO_PATHCONV: stops Git Bash on Windows rewriting the container path; ignored elsewhere
post_events() { MSYS_NO_PATHCONV=1 docker compose -f "$COMPOSE_FILE" exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server kafka:29092 --topic post.events --from-beginning --timeout-ms 5000 \
  --property print.headers=true --property print.key=true 2>/dev/null | grep "	$POST_ID	"; }
event_types() { post_events | grep -o 'ce_type:[a-z.]*' | tr '\n' ' '; }
check "post.events holds post.created then post.deleted, keyed by the post id" "ce_type:post.created ce_type:post.deleted " "$(event_types)"
check "every record carries a ce_id and ce_source" 2 "$(post_events | grep -c 'ce_id:[0-9a-f-]\{36\}.*ce_source:/post-service')"

# ---------- at-least-once delivery ----------

# Redeliver bob's follow of alice exactly as Kafka stored it (same key, headers and ce_id), which is
# what a consumer sees after a crash before its offset commit. Every consumer must absorb it.
kafka() { MSYS_NO_PATHCONV=1 docker compose -f "$COMPOSE_FILE" exec -T kafka /opt/kafka/bin/"$@"; }
follow_record() { kafka kafka-console-consumer.sh --bootstrap-server kafka:29092 --topic follow.events --from-beginning \
  --timeout-ms 5000 --property print.headers=true --property print.key=true 2>/dev/null \
  | grep "ce_type:follow.created" | grep "	$A_ID	" | head -1; }
FOLLOW_RECORD=$(follow_record)
check "bob's follow.created is on follow.events, keyed by alice" yes "$([ -n "$FOLLOW_RECORD" ] && echo yes)"
dup_total() { local v; v=$(prom 'sum(events_skipped_total{type="follow.created",reason="duplicate"})'); echo "${v:-0}"; }
DUPS_BEFORE=$(dup_total)
printf '%s\n' "$FOLLOW_RECORD" | kafka kafka-console-producer.sh --bootstrap-server kafka:29092 --topic follow.events \
  --property parse.headers=true --property parse.key=true >/dev/null 2>&1
# One more duplicate in each of the three consumers of follow.events
all_absorbed() { "$PY" -c "import sys; sys.exit(0 if float('$(dup_total)') >= float('$DUPS_BEFORE') + 3 else 1)"; }
eventually 60 all_absorbed
check "feed, notification and follow services all recognised the redelivery as a duplicate" yes "$(all_absorbed && echo yes)"
call "$G/api/notifications" -H "Authorization: Bearer $TA"
check "alice still has exactly one follow notification" 1 "$(json "sum(1 for i in d['items'] if i['type'] == 'FOLLOW')")"
check "and still exactly one follower: the counter applied the event once" "1 0" "$(follow_counts "$A_ID")"

# ---------- hybrid fan-out: a celebrity's posts are read, not copied ----------

# Carol is alice's second follower: at the compose stack's threshold of 2, alice's next post makes her
# a celebrity, so it is written once, to her own timeline, and merged into each follower's feed on read
C="carol$S"
register "$C"; check "register carol -> 201" 201 "$STATUS"
TC=$(login "$C"); eventually 30 profile_ready "$TC"
call -X POST "$G/api/follow/$A_ID" -H "Authorization: Bearer $TC"; check "carol follows alice -> 204" 204 "$STATUS"
sleep 3 # let feed-service record the follower before alice posts
celeb_count() { local v; v=$(prom 'sum(feed_celebrity_posts_total)'); echo "${v:-0}"; }
CELEB_BEFORE=$(celeb_count)
call -X POST "$G/api/posts" -H "Authorization: Bearer $TA" -F "image=@$IMG;type=image/png" --form-string "caption=famous $S"
P3=$(json "d['id']")
# feed_ids <token>: the post ids in that user's feed, space separated
feed_ids() { call "$G/api/feed" -H "Authorization: Bearer $1"; json "' '.join(i['postId'] for i in d['items'])"; }
star_in_feeds() { [[ " $(feed_ids "$TB") " == *" $P3 "* && " $(feed_ids "$TC") " == *" $P3 "* ]]; }
eventually 30 star_in_feeds; check "alice's post as a celebrity reaches bob's and carol's feeds" yes "$(star_in_feeds && echo yes)"
check "carol, who followed after it was posted, also sees alice's earlier post (fan-out on read)" yes \
  "$([[ " $(feed_ids "$TC") " == *" $P2 "* ]] && echo yes)"
not_copied() { "$PY" -c "import sys; sys.exit(0 if float('$(celeb_count)') > float('$CELEB_BEFORE') else 1)"; }
eventually 45 not_copied; check "feed-service counted it as a celebrity post, not fanned out (feed_celebrity_posts_total)" yes \
  "$(not_copied && echo yes)"
cached_reads() { [ -n "$(prom 'sum(feed_timeline_reads_total{source="cache"}) > 0')" ]; }
eventually 45 cached_reads; check "feed pages are served from Redis (feed_timeline_reads_total{source=\"cache\"})" yes \
  "$(cached_reads && echo yes)"

# Every consuming service parks what it cannot process, and can replay it from its management port
dlq_services() { prom 'count(count by (application) (kafka_dlq_records_total))'; }
dlq_ready() { [ "$(dlq_services)" = 5 ]; }
eventually 45 dlq_ready
check "user, post, follow, feed and notification services each count dead letters" 5 "$(dlq_services)"
DEADLETTERS=$(MSYS_NO_PATHCONV=1 docker compose -f "$COMPOSE_FILE" exec -T feed-service \
  wget -qO- "http://localhost:9000/actuator/deadletters" 2>/dev/null)
check "feed-service lists its dead-letter topics for replay" yes \
  "$([[ "$DEADLETTERS" == *'"post.events.dlq"'* && "$DEADLETTERS" == *'"follow.events.dlq"'* ]] && echo yes)"

for svc in auth-service user-service post-service follow-service notification-service feed-service; do
  call "$G/aggregate/$svc/v3/api-docs"; check "OpenAPI spec for $svc via gateway" 200 "$STATUS"
done

# ---------- observability ----------

call "$G/api/posts/000000000000000000000000" -H "Authorization: Bearer $TA"
check "service error (404) carries a traceId" yes "$([ "$STATUS" = 404 ] && [ -n "$(json "d.get('traceId', '')")" ] && echo yes)"
check "metrics are not reachable through the public gateway port" 404 "$(curl -s -o /dev/null -w '%{http_code}' "$G/actuator/prometheus")"

# One trace from the HTTP request, through the outbox and Kafka, into the feed-service consumer
trace_services() { call "$JAEGER/api/traces/$TRACE_ID"; [ "$STATUS" = 200 ] || return 1
  json "' '.join(sorted({p['serviceName'] for t in d['data'] for p in t['processes'].values()}))"; }
traced() { local s; s=$(trace_services) && [[ " $s " == *" api-gateway "* && " $s " == *" post-service "* && " $s " == *" feed-service "* ]]; }
eventually 60 traced
check "Jaeger trace spans gateway -> post-service -> Kafka -> feed-service" yes "$(traced && echo yes)"

all_up() { [ "$(prom 'sum(up{job="spring-services"})')" = 7 ]; }
eventually 45 all_up; check "Prometheus scrapes all 7 services" 7 "$(prom 'sum(up{job="spring-services"})')"
lag_seen() { [ -n "$(prom 'sum(outbox_publish_lag_seconds_count) > 0')" ]; }
leaders() { prom 'sum(outbox_leader)'; }
three_leaders() { [ "$(leaders)" = 3 ]; }
eventually 45 three_leaders; check "one outbox publisher per producing service (auth, post, follow)" 3 "$(leaders)"
eventually 45 lag_seen; check "outbox publish lag is recorded in Prometheus" yes "$(lag_seen && echo yes)"
exemplars() { call -G "$PROM/api/v1/query_exemplars" --data-urlencode 'query=http_server_requests_seconds_bucket' \
  --data-urlencode "start=$(( $(date +%s) - 900 ))" --data-urlencode "end=$(date +%s)"
  [ "$(json "sum(1 for s in d['data'] for e in s['exemplars'] if e['labels'].get('trace_id'))")" -gt 0 ]; }
eventually 45 exemplars; check "latency buckets carry trace-id exemplars (Grafana -> Jaeger links)" yes "$(exemplars && echo yes)"

call "$GRAFANA/api/dashboards/uid/social-media-overview"; check "Grafana dashboard is provisioned" 200 "$STATUS"
call "$GRAFANA/api/datasources/uid/prometheus/health"; check "Grafana reaches Prometheus" OK "$(json "d.get('status', '')")"

# ---------- resilience: post-service goes down, and comes back ----------

compose() { MSYS_NO_PATHCONV=1 docker compose -f "$COMPOSE_FILE" "$@"; }
compose stop post-service > /dev/null 2>&1
NO_COUNTS=$(feed_item "$TB" "$P2" "i['likeCount']")
check "feed still loads without post-service, its items without counts" "200 None" "$STATUS $NO_COUNTS"

# Each failed call counts toward the gateway's post-service breaker; after 10 (half of them failed) it
# opens, and the gateway answers for post-service itself: 503 with Retry-After, without trying it
post_status() { call "$G/api/posts/$P2" -H "Authorization: Bearer $TB" -D "$TMP/cb-headers"; }
cb_header() { tr -d '\r' < "$TMP/cb-headers" | awk -F': ' -v h="$1" 'tolower($1) == h { print $2 }'; }
post_status; check "a post read without post-service -> 503 from the gateway" 503 "$STATUS"
for _ in $(seq 1 15); do post_status; [ -n "$(cb_header retry-after)" ] && break; done
check "after repeated failures the breaker opens: 503 with Retry-After" "503 10" "$STATUS $(cb_header retry-after)"
OPEN_TIME=$(curl -s -o /dev/null -w '%{time_total}' "$G/api/posts/$P2" -H "Authorization: Bearer $TB")
check "while open, the gateway refuses at once (under 0.5 s)" yes \
  "$("$PY" -c "print('yes' if $OPEN_TIME < 0.5 else '$OPEN_TIME s')")"

compose start post-service > /dev/null 2>&1
post_healthy() { [ "$(docker inspect -f '{{.State.Health.Status}}' "$(compose ps -q post-service)")" = healthy ]; }
eventually 120 post_healthy; check "post-service is healthy again" yes "$(post_healthy && echo yes)"
# After 10 s open the breaker lets 3 trial calls through; they succeed, and it closes
post_back() { post_status; [ "$STATUS" = 200 ]; }
eventually 60 post_back; check "the gateway breaker lets requests through again -> 200" 200 "$STATUS"
counts_back() { [ "$(feed_item "$TB" "$P2" "i['likeCount']")" = 1 ]; }
eventually 60 counts_back; check "feed items carry counts again" 1 "$(feed_item "$TB" "$P2" "i['likeCount']")"
open_seen() { [ "$(prom 'max(max_over_time(resilience4j_circuitbreaker_state{application="api-gateway",name="post-service",state="open"}[10m]))')" = 1 ]; }
eventually 30 open_seen; check "Prometheus recorded the open breaker (CircuitBreakerOpen alert's metric)" yes \
  "$(open_seen && echo yes)"

# ---------- rate limiting (last: it empties bob's bucket for this route group) ----------

# header <name>: a header of the last response saved in $TMP/rl-headers
header() { tr -d '\r' < "$TMP/rl-headers" | awk -F': ' -v h="$(echo "$1" | tr 'A-Z' 'a-z')" 'tolower($1) == h { print $2 }'; }
call "$G/api/follow/counts/$A_ID" -H "Authorization: Bearer $TB" -D "$TMP/rl-headers"
check "responses carry the client's limit (RateLimit-Limit)" 100 "$(header RateLimit-Limit)"
FIRST_LEFT=$(header RateLimit-Remaining)
ALLOWED=1; RL_START=$SECONDS
for _ in $(seq 1 150); do
  call "$G/api/follow/counts/$A_ID" -H "Authorization: Bearer $TB" -D "$TMP/rl-headers"
  [ "$STATUS" = 429 ] && break
  ALLOWED=$((ALLOWED + 1))
done
check "bob, spending his bucket, is refused with 429" 429 "$STATUS"
check "the refusal says when to retry (Retry-After, in seconds)" yes "$([ "$(header Retry-After)" -ge 1 ] 2>/dev/null && echo yes)"
# The bucket refills 100 a minute while the loop runs: allow for what came back in that time
REFILLED=$(( (SECONDS - RL_START + 1) * 100 / 60 + 1 ))
check "bob got the tokens he had left, plus only what refilled meanwhile" yes \
  "$([ "$ALLOWED" -ge $((FIRST_LEFT + 1)) ] && [ "$ALLOWED" -le $((FIRST_LEFT + 1 + REFILLED)) ] && echo yes)"
call "$G/api/follow/counts/$A_ID" -H "Authorization: Bearer $TA"
check "alice, on the same route, is not affected by bob's bucket" 200 "$STATUS"

echo; echo "Smoke test: $PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
