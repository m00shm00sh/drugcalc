# drugcalc

This is a drug math calculator written in Kotlin that is spread among multiple modules:

- sharedTypes
  - types used by the decoder, data layer, and calculator
- sharedLogic
  - internal common logic, eg collections, async, and logging
- calc
  - the calculator itself, consisting of business-logic data and calculator
  - caching is handled with [aedile]
- db
  - database access layer; the current implementation uses [Jooq] for SQL queries,
    [HikariCP] for SQL connection pooling, and [PostgreSQL] as the SQL engine.
    The migration files are stored in a [Flyway]-compatible manner and db/scripts/flyway.sh can launch Flyway for migrations.
    The server reads `DB_URL` (host portion, e.g. `//localhost:5432/drugcalc`), `DB_USER`, and `DB_PASSWORD` from the environment.
- server
  - HTTP server providing a REST interface to the calculator; the current implementation uses [Ktor] with plugins:
    - [ktor-routing] for route building
    - [ktor-resources] for typed routing
    - [ktor-content-negotation] for content conversion
    - [ktor-kotlinx-serialization] for using kotlinx.serialization as JSON and resource serializer
    - [ktor-status-pages] for exception rendering
    - [ktor-auth] for handling authorization headers
    - [ktor-auth-jwt] for JWT validation
    - [ktor-openapi] for API documentation generation
    - [ktor-swagger] for OpenAPI browser front-end
    - [ktor-di] for dependency injection
    - [ktor-micrometer] for observability
  - TLS is terminated outside the application by a Caddy reverse proxy; see [Reverse proxy](#reverse-proxy)
  - config file handling is done with [hoplite] and ktor is used in embedded mode so that we're in charge of reading
    and parsing config

There are other modules used for testing only:
- sharedTestLogic
  - `assertXxx` helpers to extend JUnit and parametric testing wrappers to more richly assert exceptions
- dbTestLogic
  - spins up a testing database for tests needing a DB instance
- calcTestLogic
  - prepares test instance of data controller with various read-only modes
  - populates database with initial values

## Users and authentication

Users are stored in the `users` table created by the Flyway migrations. Each row contains the
username, the encoded password hash, and an admin flag. There is intentionally no create-user HTTP
endpoint; users are provisioned out of band.

Passwords are hashed with Argon2id using the following defaults:

- memory: 19456 KiB
- iterations: 2
- parallelism: 1
- salt: 16 bytes
- output: 32 bytes

Hashes are stored as standard PHC strings, so their parameters travel with the hash and can be
upgraded independently of the current defaults.

Create a user (or reset an existing user’s password) with:

```text
./gradlew :server:provisionUser --args="-g alice"
printf 'my-password\n' | ./gradlew :server:provisionUser --args="alice"
./gradlew :server:provisionUser --args="-a -g alice"
```

With `-g` / `--generate`, the provisioner generates a random password and prints it once.
Without `-g`, it reads one non-blank password from stdin and does not print it. `-a` / `--admin`
promotes the user; when omitted, an existing admin flag is preserved. The normal `DB_URL`,
`DB_USER`, and `DB_PASSWORD` environment variables are used.

The temporary `dcadmin` account that was previously generated and printed at startup has been
removed. Existing clients must re-login after users have been provisioned.

## Reverse proxy
TLS is handled by Caddy rather than the application. The server listens on plain HTTP (loopback by default), while
Caddy obtains and renews certificates and forwards requests to it. The included `Caddyfile` is configured through
these environment variables:

| Variable             | Default             | Description                                        |
| -------------------- | ------------------- | -------------------------------------------------- |
| `DRUGCALC_DOMAIN`    | `localhost`         | Public hostname to serve; Caddy obtains its cert   |
| `ACME_EMAIL`         | `admin@example.com` | Contact address for ACME certificate registration  |
| `DRUGCALC_UPSTREAM`  | `127.0.0.1:8080`    | Address of the Ktor HTTP backend                   |

For example:

```
DRUGCALC_DOMAIN=drugcalc.example.com ACME_EMAIL=admin@example.com caddy run --config Caddyfile
```

For local development, omit `DRUGCALC_DOMAIN`; Caddy serves `https://localhost` using its locally-trusted CA.

### Proxy header trust assumptions
Ktor installs `XForwardedHeaders` with its default `useFirstProxy()` strategy, which trusts the first
`X-Forwarded-For` value. Per-client rate limits (`http.limits.clientRateLimit`, `loginRateLimit`) and the
metrics IP whitelist resolve the client address from `call.request.origin.remoteAddress`, which therefore
depends on those forwarded headers.

Safe deployment requirements:

- Keep the Ktor backend bound to loopback (`127.0.0.1`, the default `http.bind` configuration) and only
  reachable from Caddy. Do not expose the backend port directly.
- Caddy must overwrite/sanitize `X-Forwarded-For`, `X-Forwarded-Proto`, and `X-Forwarded-Host` from
  untrusted clients. Caddy's `reverse_proxy` does this by default; if another proxy is added in front of
  Caddy, configure `trusted_proxies` (or the equivalent) to include only the real proxy addresses and
  ensure every hop strips client-supplied forwarding headers.
- If the Ktor server must be reachable without Caddy, do **not** trust `X-Forwarded-*` headers: clients
  could spoof `X-Forwarded-For` to bypass per-client rate limiting or the metrics IP whitelist. In that
  case configure Ktor to trust only known proxy addresses or disable `XForwardedHeaders`, and enforce
  source-IP filtering at the network layer.

### Security headers
The included `Caddyfile` sends `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`,
`Referrer-Policy`, HSTS, and a Content-Security-Policy by default. The baseline CSP allows inline
scripts/styles and Google Fonts for the generated OpenAPI documentation, plus `blob:`/`data:`/worker
sources for the React client's Plotly charts; tighten it if you disable the docs or host the client
separately.

The React client keeps its bearer token in `localStorage`, so any XSS would expose the token. Keep the CSP
strict, avoid serving untrusted scripts on the same origin, and consider disabling public API docs in
deployments that do not need them.

## Observability

The server exposes Prometheus metrics through [Micrometer] at `GET /metrics`. Metrics are enabled by
default and can be disabled with `METRICS_ENABLED=false`. Access to the endpoint is restricted to
loopback addresses by default; configure the IP whitelist with `METRICS_IP_WHITELIST` (comma-separated
IPs or CIDR ranges, for example `127.0.0.1,10.0.0.0/8`) or the `metrics.ipWhitelist` config property.
The whitelist uses the client address resolved by `X-Forwarded-For` when behind Caddy. The metrics
endpoint is excluded from request metrics and rate limiting.

Available metrics include:

- Ktor HTTP server request timers, active request gauge, and response status/route tags
- JVM and system metrics (memory, GC, threads, classes, compilation, CPU, file descriptors, uptime)
- HikariCP connection pool gauges and acquisition/usage timers (`hikaricp_*`)
- Caffeine/Aedile cache statistics for the data controller caches (`cache_*`, tagged with `cache`)
- Application metrics: `drugcalc_calc_evaluate_seconds`, `drugcalc_calc_cycles_total`,
  `drugcalc_auth_login_total`, `drugcalc_data_mutation_seconds`,
  `drugcalc_pagination_nopage_unauthorized_total`, `drugcalc_pagination_nopage_allowed_total`, and
  `drugcalc_db_operation_seconds`

## Bulk data write limits
Data writes are bounded before conversion to database payloads and cache updates. Defaults live in
`DataController.Config` (`dataController` config / environment overrides):

| Limit | Default | Env override | Effect |
|---|---:|---|---|
| `maxBlendComponents` | 4 | `MAX_BLEND_COMPONENTS` | Maximum components in one `BlendValue` |
| `maxFrequencyValues` | 16 | `MAX_FREQUENCY_VALUES` | Maximum duration values in one `FrequencyValue` |

Structural invariants remain in the data types (blends require at least 2 components and frequencies
require at least 1 value). Effective limits are enforced by `DataController.putEntries` before any
database/cache work and violations return `400 Bad Request`. `CalcLimits` applies the same defaults
during calculation validation (`maxBlendComponents` and `maxFrequencyValues`).

## Rate limiting and bulk operations
Every routed API request consumes from both the per-client and shared global token buckets, plus the
dedicated login bucket for `POST /api/login`. Heartbeat and metrics endpoints are exempt.

Bulk data mutations consume `max(1, itemCount)` slots instead of one slot per HTTP request:

- `POST /api/data` counts all compound, blend, and frequency entries.
- Bulk `POST`/`PATCH` maps count their map entries (compounds, compound variants, blends, frequencies).
- Bulk deletes count the matching current entries (`DELETE /api/data` and the collection/all-variant
  delete routes).
- A base slot of `1` is charged before authentication so an exhausted bucket is rejected with `429`
  before auth or body decoding. The remaining item slots are charged after authentication and body
  decoding. If the request cannot cover the full item count, all base and item charges are refunded,
  so a rejected request consumes no slots.

Bulk requests are currently all-or-nothing: a `429` response means none of the request's items were
applied. Retry safety therefore relies on idempotent upserts/deletes and clients retrying after the
`Retry-After` header. For batches larger than bucket capacity (or when retrying after partial client
progress), clients should treat each request/chunk as an atomic unit: remove only the keys belonging
to successful chunks from local pending state, keep failed chunks pending, and retry remaining items
after the bucket refills. Use `X-RateLimit-Limit` / `X-RateLimit-Remaining` and `Retry-After` to size
and schedule chunks.

### Itemized data read limits

`GET /api/data/**` requests also consume item slots from dedicated per-client and shared token
buckets in addition to the normal per-request buckets:

- `http.limits.dataReadRateLimit` / `DATA_READ_RATE_LIMIT_NUM` / `DATA_READ_RATE_LIMIT_TIME`
  (defaults: 10000 items per second per client).
- `http.limits.globalDataReadRateLimit` / `GLOBAL_DATA_READ_RATE_LIMIT_NUM` /
  `GLOBAL_DATA_READ_RATE_LIMIT_TIME` (defaults: 100000 items per second globally).

Startup fails if either item limit is lower than `maxPageSize`. Paginated list requests reserve the
effective `limit` before reading data and refund the unused difference after finding the returned
item count, so the final short page costs only the items it returns. Invalid pagination requests
return `400` before an item reservation is taken. Single-item reads cost one item, while
`frequencies.w` and transformer lists cost their returned entry count. Requests that cannot reserve
their cost receive `429` before data access and consume no slots.

Rate-limit response headers report the failed bucket on `429`, or the most constrained bucket on
success. `cmdClient` and `reactClient` fetch paginated lists through cursor pages using bounded
`429` retry/shrink handling: successful pages are retained as partial results, and a failure reports
the stopped progress instead of discarding already-fetched pages.

Efficient large-scale bulk import is **not implemented** until an API-key system for bulk operations
is in place; the normal admin JWT/client buckets are intentionally conservative for interactive
edits. `cmdClient` implements chunked section pushes for pending data (frequencies, then compounds,
then blends), chunked compound updates, bounded retry/abort for bulk deletes, and paginated remote
list reads that preserve partial pages on rate limits; `reactClient` implements chunked editor saves
from right to left, bounded retry/abort for per-item deletes, and paginated cached remote list reads
with the same rate-limit handling while keeping unsucceeded writes pending for a later retry.

## Pagination
The list endpoints (`GET /api/data/compounds`, `/api/data/compounds/{compound}` for variants,
`GET /api/data/blends`, and `GET /api/data/frequencies`) are paginated. Use `from` (last item of
the previous page) and `limit` (page size; defaults to 20, clamped to the configured maximum). When
`from` is omitted, paging starts at the first item; limits are validated even without `from`.

- `http.limits.maxPageSize` / `MAX_PAGE_SIZE` sets the effective maximum page size (default 1000).
  Requests with `limit` outside `1..maxPageSize` return `400 Bad Request`.
- The absolute hard ceiling is `PaginationSpecifier.MAX_LIMIT = 10_000`. Startup fails if
  `maxPageSize` is non-positive or exceeds this ceiling.
- Administrators may pass `nopage` with a truthy value (`true`, `y`, `yes`, or `1`) to disable
  pagination entirely and return the full list, for example `?nopage=true`. The parameter is ignored
  for unauthenticated and non-admin users (they receive normal paginated behavior), and unauthorized
  attempts are logged and counted in the `drugcalc_pagination_nopage_unauthorized_total` metric tagged
  by `principal` (`anonymous` or `non_admin`). Admin bypasses are counted in
  `drugcalc_pagination_nopage_allowed_total`. `from` and `limit` are ignored when `nopage` is
  active for an admin. An admin `nopage` response still charges its full item cardinality against
  the data-read buckets and may be rejected with `429` if the list exceeds the available budget;
  use paginated requests when fetching collections larger than the configured item limit.

## Calculation limits
`POST /api/calc` is unauthenticated, so calculation work is bounded before derived collections are
allocated. The deployed defaults live in `CalcLimits.DEFAULT` (`sharedTypes`):

| Limit | Default | Effect |
|---|---:|---|
| `maxCycleEntries` | 128 | Maximum `CycleRequest.cycle` entries per request |
| `maxDecodedCycles` | 512 | Maximum decoded cycles after blend expansion and ramp grouping |
| `maxTimelineTicks` | 6,400 | Maximum `start`, `duration`, `start + duration`, and frequency interval ticks |
| `maxTCmaxTicks` | 2,000 | Maximum compound `tCmax` in ticks |
| `min/maxTickDuration` | 1 min .. 30 days | Valid `Config.tickDuration` range; durations must be exact multiples |
| `min/maxCutoffMilligrams` | 1e-4 .. 1e4 | Valid `Config.cutoffMilligrams` range |
| `maxFrequencyValues` | 16 | Maximum values in an input `FrequencyValue` list |
| `maxBlendComponents` | 4 | Maximum components in an input `BlendValue` |
| `maxRampAdministrations` | 6,400 | Maximum ramp administrations generated across the request |
| `maxLastReleaseTicks` | 8,000 | Maximum per-administration decay tail in ticks |
| `maxOutputPoints` | 64,000 | Maximum total computed output cells across all result series |
| `maxComputedWork` | 16,000,000 | Estimated total work: administrations × tail, reductions, transformer scans |
| `maxEffectiveTailWall` | 300 days | Wall-clock cap on `tCmax + halfLife × log2(dose/cutoff)` |
| `maxHalfLife` | 30 days | Maximum compound half-life |
| `maxAdminDoseMilligrams` | 10,000 | Absolute per-administration dose backstop |

Resource limit violations throw `CalcLimitException` (an `IllegalArgumentException`), which the HTTP
layer maps to `400 Bad Request`; the `1 MiB` request-body cap remains the only `413 Payload Too
Large` path. The decoder validates bounds before allocating reduction/ramp/output structures, and
the evaluator also preflights total output and work across every group, compound, and transformer.
The effective-tail formula means generous absolute doses are only usable with shorter half-lives;
long half-lives shrink the permitted dose exponentially.

If these become deployment-tunable later, keep structural/finiteness invariants in the model and
resource checks in preflight: the effective limits should be passed as a DI singleton
(`CalcLimits`) so constrained deployments and permissive test/performance profiles (for example
`TestCalcLimits.PERMISSIVE`) can be selected without making permissive limits reachable from
production input.

## End-to-end tests
Browser (Playwright) and `cmdClient` (PTY/pexpect) end-to-end coverage lives in the standalone
`e2e/` pnpm module. It runs both clients against a real Ktor server, Flyway-migrated PostgreSQL,
and the rsbuild `/api` proxy. See [e2e/README.md](e2e/README.md) for prerequisites, commands, and
suite coverage.

## Building
Gradle is configured with the following tasks:

| Task                          | Description                                                          |
| -------------------------------|---------------------------------------------------------------------- |
| `./gradlew test`              | Run the tests                                                        |
| `./gradlew build`             | Build everything                                                     |
| `buildFatJar`                 | Build an executable JAR of the server with all dependencies included |
| `buildImage`                  | Build the docker image to use with the fat JAR                       |
| `publishImageToLocalRegistry` | Publish the docker image locally                                     |
| `run`                         | Run the server                                                       |
| `runDocker`                   | Run using the local docker image                                     |
| `:server:generateOpenApiSpec` | Regenerate `server/src/main/resources/openapi/documentation.yaml`    |
| `:server:provisionUser`       | Create or update a user out of band                                  |

If the server starts successfully, you'll see the following output:

```
2024-12-04 14:32:45.584 [main] INFO  [...] - Application started in 0.303 seconds.
2024-12-04 14:32:45.682 [main] INFO  [...] - Responding at http://0.0.0.0:8080
```

[Jooq]: https://www.jooq.org/
[Flyway]: https://www.red-gate.com/products/flyway/community/
[HikariCP]: https://github.com/brettwooldridge/HikariCP
[PostgreSQL]: https://www.postgresql.org/
[aedile]: https://github.com/sksamuel/aedile
[Ktor]: https://ktor.io/docs/home.html
[ktor-routing]: https://start.ktor.io/p/routing
[ktor-resources]: https://start.ktor.io/p/resources
[ktor-content-negotation]: https://start.ktor.io/p/content-negotiation
[ktor-kotlinx-serialization]: https://start.ktor.io/p/kotlinx-serialization
[ktor-status-pages]: https://start.ktor.io/p/status-pages
[ktor-auth]: https://start.ktor.io/p/auth
[ktor-auth-jwt]: https://start.ktor.io/p/auth-jwt
[ktor-openapi]: https://start.ktor.io/p/io.ktor/server-openapi
[ktor-swagger]: https://start.ktor.io/p/io.ktor/server-swagger
[ktor-di]: https://start.ktor.io/p/io.ktor/server-di
[ktor-micrometer]: https://start.ktor.io/p/io.ktor/server-metrics-micrometer
[hoplite]: https://github.com/sksamuel/hoplite
[Micrometer]: https://micrometer.io/

