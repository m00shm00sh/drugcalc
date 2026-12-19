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
    - ktor-server-body-limit for limiting JSON input sizes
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

## Pagination
The list endpoints (`GET /api/data/compounds`, `/api/data/compounds/{compound}` for variants,
`GET /api/data/blends`, and `GET /api/data/frequencies`) are paginated. Use `_from` (last item of
the previous page) and `limit` (page size; defaults to 20, clamped to the configured maximum). When
`_from` is omitted, paging starts at the first item; limits are validated even without `_from`.

- `http.limits.maxPageSize` / `MAX_PAGE_SIZE` sets the effective maximum page size (default 1000).
  Requests with `limit` outside `1..maxPageSize` return `400 Bad Request`.
- The absolute hard ceiling is `PaginationSpecifier.MAX_LIMIT = 10_000`. Startup fails if
  `maxPageSize` is non-positive or exceeds this ceiling.
- Administrators may pass `nopage` with a truthy value (`true`, `y`, `yes`, or `1`) to disable
  pagination entirely and return the full list, for example `?nopage=true`. The parameter is ignored
  for unauthenticated and non-admin users (they receive normal paginated behavior), and unauthorized
  attempts are logged and counted in the `drugcalc_pagination_nopage_unauthorized_total` metric tagged
  by `principal` (`anonymous` or `non_admin`). Admin bypasses are counted in
  `drugcalc_pagination_nopage_allowed_total`. `_from` and `limit` are ignored when `nopage` is
  active for an admin.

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
[hoplite]: https://github.com/sksamuel/hoplite
[Micrometer]: https://micrometer.io/

; <!-- | [OpenAPI](https://start.ktor.io/p/openapi)                             | Serves OpenAPI documentation                                                       | !-->
