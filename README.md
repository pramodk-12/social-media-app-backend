# Social media backend

[![CI](https://github.com/pramodk-12/social-media-app-backend/actions/workflows/ci.yml/badge.svg)](https://github.com/pramodk-12/social-media-app-backend/actions/workflows/ci.yml)

The backend of a photo-sharing social network: accounts, profiles, posts with images, follows, likes,
comments, notifications and a home feed. It is split into six Spring Boot services behind an API
gateway, which talk to each other through Kafka.

The point of the project is the distributed-systems work underneath the features, each piece built
and then tested against real infrastructure:

- events that are never lost or published twice by mistake;
- consumers that tolerate duplicates and poison messages;
- a feed that stays cheap when one author has a million followers;
- rate limiting that holds under concurrency;
- timeouts and circuit breakers so one slow service can't take the others down;
- tokens the gateway verifies without calling anyone.

**Stack:** Java 21 · Spring Boot 3.4 · Spring Cloud Gateway · Resilience4j · Kafka 4 (KRaft) ·
MongoDB 8 (replica set) · Redis 8 · Prometheus · Grafana · Jaeger (OpenTelemetry) · Testcontainers ·
Docker Compose · GitHub Actions

## Architecture

```mermaid
flowchart LR
    client([Client]) -->|HTTPS + Bearer token| gw[API gateway<br/>verifies tokens · rate limits<br/>timeouts · circuit breakers]
    gw --> auth[auth-service]
    gw --> user[user-service]
    gw --> post[post-service]
    gw --> follow[follow-service]
    gw --> notif[notification-service]
    gw --> feed[feed-service]
    gw -. public keys .-> auth
    feed -. like and comment counts .-> post

    auth -- user.events --> kafka[(Kafka)]
    post -- post.events --> kafka
    follow -- follow.events --> kafka
    kafka --> user & feed & notif & follow & post

    gw --- redis[(Redis)]
    feed --- redis
    auth & user & post & follow & notif & feed --- mongo[(MongoDB)]
```

- **One way in.** Only the gateway is published. It verifies the access token, removes any identity
  headers the client sent, and forwards the caller's id as `X-User-Id`. Services trust that header
  because nothing else can reach them.
- **Kafka between services.** A service that changes data publishes an event. Every other service
  keeps its own copy of what it needs: feed-service has its own follow graph and post bodies, and
  user-service builds profiles from `user.created`. A service being down delays the others; it doesn't
  break them.
- **One synchronous call.** feed-service asks post-service for the like and comment counts of a feed
  page, behind a timeout, a bulkhead and a circuit breaker. If post-service fails, the page is served
  without counts.
- **A database per service.** These are separate MongoDB databases, on one replica set locally.

| Service | Owns | Publishes | Consumes |
|---|---|---|---|
| api-gateway | routing, token verification, rate limits (Redis) | | |
| auth-service | accounts, sessions, refresh tokens, the signing key | `user.events` | |
| user-service | profiles | | `user.events` |
| post-service | posts, images, likes, comments, counts | `post.events` | its own `post.events` (counts) |
| follow-service | follows, follower counts | `follow.events` | its own `follow.events` (counts) |
| feed-service | home feeds (MongoDB + Redis timelines) | | `post.events`, `follow.events`, `user.events` |
| notification-service | notifications | | `post.events`, `follow.events` |

## Design decisions worth reading

Each of these came with a failure it prevents. Most of them have a test that reproduces that failure.

**Transactional outbox** ([common/outbox](common/src/main/java/com/pramod/common/outbox))
- A row and its event commit in one MongoDB transaction. A publisher, elected with a lease, follows the
  outbox through a change stream and sends to Kafka in order, keyed by entity id.
- No event is published for a write that rolled back, and no write is left without its event, even if
  the service crashes between the two. Median lag is about 40 ms.

**Idempotent consumers and dead letters** ([common/consumer](common/src/main/java/com/pramod/common/consumer))
- Every event carries a `ce_id`. Consumers record applied ids in `applied_events` in the same
  transaction as their effect, so a redelivered event changes nothing.
- Failures are sorted into three kinds:
  - transient: retried with backoff for as long as it takes;
  - bad data: sent straight to a dead-letter topic;
  - unknown: tried 3 times, then dead-lettered.
- Dead letters can be replayed through an actuator endpoint.
- There are no retry topics on purpose: they break per-key ordering.

**Counters with a single writer**
- The first version raised `likeCount` inside the like's transaction. Under 100 concurrent likes of
  one post it lost about 70 of them to `WriteConflict`.
- Now a consumer of the service's own topic applies the counts. Kafka partitions by post id, so
  exactly one writer touches each counter.

**Hybrid feed fan-out** ([feed-service](feed-service/src/main/java/com/pramod/feed))
- A regular author's post is copied into each follower's feed when it's written (fan-out on write).
  Above 10,000 followers it isn't: celebrity posts are merged in when a feed is read (fan-out on read).
- Timelines are Redis sorted sets, rebuilt from MongoDB on a miss.
- Redis calls sit behind a circuit breaker, so a dead Redis costs one timeout, not one per request.

**Rate limiting** ([RateLimiterFilter](api-gateway/src/main/java/com/pramod/gateway/filter/RateLimiterFilter.java))
- A token bucket in one Lua script: the read, refill and take are atomic, so 40 concurrent requests
  against a bucket of 20 let exactly 20 through.
- Login and register get a small bucket per IP; everything else gets one per user.
- If Redis is down the limiter fails open and counts what it let through. Rate limiting is not worth
  an outage.

**Resilience** ([gateway config](api-gateway/src/main/resources/application.yml))
- Every route has a connect timeout, a response timeout and a circuit breaker. An open breaker answers
  503 with `Retry-After` at once instead of waiting.
- Only GETs are retried, and only when the service provably never saw the request.
- A test caught Spring Cloud's 1 s default time limit turning a slow but successful registration into
  an error.

**Identity** ([auth-service tokens](auth-service/src/main/java/com/pramod/auth/tokens), [gateway security](api-gateway/src/main/java/com/pramod/gateway/security))
- Access tokens are RS256 JWTs that last 15 minutes. Only auth-service holds the private key. It
  publishes the public keys at `/.well-known/jwks.json`, and each key's id is its RFC 7638 thumbprint.
- The gateway caches the keys and verifies tokens without calling anyone:
  - It refreshes the keys every 5 minutes, so a key that stops being published stops being trusted.
  - It fetches on an unknown key id at most every 30 s, so made-up key ids can't turn into a flood of
    calls to auth-service.
  - The algorithm is fixed to RS256, which blocks forged `alg: none` tokens and HS256 tokens that use
    the public key as the secret.
- Refresh tokens are 256 random bits, stored as SHA-256 hashes, and work only once. Presenting a used
  token again revokes the whole session (OAuth 2.0 Security BCP, section 4.14).
- Keys can be rotated without logging anyone out: see [generate-jwt-key.sh](scripts/generate-jwt-key.sh).

**Observability**
- Every service exports Prometheus metrics and OpenTelemetry traces. One trace follows a request from
  the gateway through Kafka to its consumers.
- Latency histograms carry trace-id exemplars, so Grafana links a slow request to its trace in Jaeger.
- Logs are JSON (Elastic Common Schema) with trace ids.
- Twelve alert rules describe symptoms users would notice.

## Run it

Needs Docker, and Bash for the scripts (Git Bash on Windows).

```bash
scripts/generate-jwt-key.sh > .env          # the key that signs access tokens (.env is gitignored)
docker compose up -d --build --wait         # 13 containers; about 2 minutes on first build
scripts/smoke-test.sh                       # 83 checks through the gateway, about 4 minutes
```

| | |
|---|---|
| API (the gateway) | http://localhost:8080 |
| Swagger UI, all services | http://localhost:8080/swagger-ui.html |
| Grafana dashboard | http://localhost:3000 |
| Jaeger traces | http://localhost:16686 |
| Prometheus and alerts | http://localhost:9090/alerts |

If a port is taken, set `MONGO_PORT`, `GATEWAY_PORT` and the like in `.env` (see
[.env.example](.env.example)).

To run one service from an IDE, start only the infrastructure with
`docker compose up -d --wait mongo kafka redis`. Services read `.env` themselves.

### Try it

```bash
G=http://localhost:8080
curl -s -X POST $G/auth/register -H 'Content-Type: application/json' \
  -d '{"username":"alice","email":"alice@example.com","password":"password123"}'
curl -s -X POST $G/auth/login -H 'Content-Type: application/json' \
  -d '{"username":"alice","password":"password123"}'
# -> {"accessToken":"eyJ...","tokenType":"Bearer","expiresInSeconds":900,"refreshToken":"...","refreshExpiresInSeconds":2592000}

TOKEN=...   # the accessToken
curl -s -X POST $G/api/posts -H "Authorization: Bearer $TOKEN" -F caption='hello' -F image=@photo.jpg
curl -s $G/api/feed -H "Authorization: Bearer $TOKEN"

# 15 minutes later the access token has expired (401, WWW-Authenticate: Bearer error="invalid_token"):
curl -s -X POST $G/auth/refresh -H 'Content-Type: application/json' -d '{"refreshToken":"..."}'
```

### API

Every list is paged with a cursor: `?cursor=...&limit=...` → `{items, nextCursor}`. Errors are
RFC 9457 problem details, each with a `traceId`.

| | |
|---|---|
| `POST /auth/register`, `/auth/login`, `/auth/refresh`, `/auth/logout` | accounts and sessions (no token needed) |
| `GET /.well-known/jwks.json` | public keys that verify access tokens |
| `GET/PATCH /api/users/me`, `GET /api/users/{id}`, `/api/users/username/{name}` | profiles |
| `POST /api/posts` (multipart), `GET/DELETE /api/posts/{id}`, `GET /api/posts/user/{id}` | posts |
| `PUT/DELETE /api/posts/{id}/like`, `GET /api/posts/{id}/likes` | likes |
| `POST/GET /api/posts/{id}/comments`, `DELETE .../comments/{commentId}` | comments (`Idempotency-Key` supported) |
| `POST/DELETE /api/follow/{userId}`, `GET /api/follow/{followers,following,counts}/{userId}` | follows |
| `GET /api/feed` | home feed, with like and comment counts |
| `GET /api/notifications`, `PUT /api/notifications/{id}/read` | notifications |

## Tests

```bash
mvn verify      # unit tests, then integration tests against real MongoDB, Kafka and Redis (Testcontainers)
```

- **Integration tests** run against real MongoDB, Kafka and Redis, because the guarantees here come
  from them: unique indexes, transactions, findAndModify, partition ordering, Lua atomicity. Among the
  things they show:
  - 8 concurrent registrations of one name produce exactly one account and one event;
  - many people liking one post at once have every like counted exactly once;
  - a poison event is dead-lettered without holding up the events behind it;
  - 40 concurrent requests spend a 20-token bucket exactly;
  - a backend slower than its timeout gets a 504 after the timeout, not after the backend's time;
  - a forged or replayed token is refused.
- **[scripts/smoke-test.sh](scripts/smoke-test.sh)** runs one user journey through the gateway on the
  running stack. It checks the events on Kafka, the end-to-end traces in Jaeger, and that the stack
  degrades and recovers when post-service is stopped mid-run.
- **CI** ([.github/workflows/ci.yml](.github/workflows/ci.yml)) runs both on every push: `mvn verify`,
  then the Docker images, the whole stack and the smoke test.

## Known limits

These are deliberate trade-offs for now:

- **Logging out doesn't end access tokens already issued.** Logout ends the session's refresh token,
  but an access token already issued keeps working for up to 15 minutes. That is the price of
  verifying without a lookup. The fix is a Redis denylist of session ids, checked at the gateway.
- **A refresh whose response is lost ends the session.** If a client retries it, the retry looks like
  token reuse and the user has to log in again. A short grace period for the same token would
  soften that.
- **Some counts can drift.** Counts are eventually consistent. Replaying an event older than the 7-day
  dedup window would count it twice.
- **Protection is per replica.** Circuit breakers and bulkheads are per replica, and there is no
  service discovery: service URLs come from configuration.
- **Local setup only.** One MongoDB node and one Kafka broker locally; production would run three of
  each.

## Layout

```
api-gateway/           routing, token verification, rate limiting, fallbacks
auth-service/          accounts, sessions, token signing, JWK set
user-service/ post-service/ follow-service/ feed-service/ notification-service/
common/                outbox, event envelope, idempotent consumers, error handling, security headers
test-support/          Testcontainers set-up shared by the integration tests
observability/         Prometheus rules, Grafana dashboard and data sources
scripts/               smoke test, signing-key generator
```
