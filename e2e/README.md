# drugcalc E2E tests

This module contains end-to-end coverage for the two browser/CLI clients against a real server and
a real PostgreSQL database:

- **Browser flows** use Playwright (Chromium, functional assertions only) through the rsbuild dev
  server `/api` proxy.
- **cmdClient flows** drive the real compiled `cmdClient` KREPL process through a PTY with
  `pexpect`.

There are no API mocks in the E2E layer. Existing Ktor server integration tests remain the home
for exhaustive endpoint/limit combinations; E2E tests keep representative cross-layer journeys.

## Prerequisites

- Docker (for the disposable `postgres:16-alpine` container)
- Java 21+ and a built server fat JAR / cmdClient distribution
- Node + pnpm, plus React client dependencies
- Python 3 with `pexpect` from `cli/requirements.txt`
- Chromium for Playwright (`playwright install chromium`)

```bash
./gradlew :server:buildFatJar :cmdClient:installDist
pnpm --dir reactClient install --no-frozen-lockfile
pnpm --dir e2e install --frozen-lockfile
python3 -m venv e2e/cli/.venv
e2e/cli/.venv/bin/pip install -r e2e/cli/requirements.txt
pnpm --dir e2e exec playwright install chromium
```

To use a system Chromium instead of the Playwright-managed browser, set `E2E_CHROMIUM_PATH` to its
executable path.

## Running

From the repository root:

```bash
# everything (browser + CLI, including failure-injection suites)
pnpm --dir e2e test

# representative smoke subset (used for pull requests / local feedback)
pnpm --dir e2e test:browser:smoke
pnpm --dir e2e test:cli:smoke

# changed-area smoke selection (PR mode in CI; or set E2E_CHANGED_FILES)
pnpm --dir e2e test:changed-smoke
```

## What is covered

Browser (`tests/browser`):

- Public calc: evaluate a cycle, structural plot/series checks, form persistence in the URL,
  local-storage compound/blend/frequency aux-data evaluation, and an over-limit 400 display.
- Authentication: form login/logout, token persistence in `localStorage`, bad credentials, and
  Playwright storage-state sessions.
- Non-admin account: public data/calc access works; admin-only mutations return 403 and `nopage`
  is ignored.
- Admin editor: local save, reload restore, and remote commit.
- Admin deleter: delete a compound remotely and verify it is gone.
- Cross-client interoperability: data written by `cmdClient` is usable in React, and data committed
  by React is usable by `cmdClient`.
- UI shell: security headers from the rsbuild proxy/document and API responses, and a CSSOM check
  that every rendered class has a matching rule across the main panels.
- Failure injection (`@failure`): synthetic calc timeout, expired HS256 bearer token, aborted data
  requests/recovery, and rate-limit headers/429 through the proxy.

cmdClient (`cli/test_cli_flows.py`, `cli/test_cli_failures.py`):

- Real PTY session: `connect`, `login`, `calc` with variables/cycle/eval/result, HTML render output
  checks, clean exit, config file persistence and `0600` permissions.
- Data editor: local sections, `save`, and `commit` ordering frequencies -> compounds -> blends.
- Failure paths: connection failure recovery, synthetic calc timeout error output, and a bulk
  commit aborted after the default 3 consecutive 429 responses (using a short refill window and
  just enough concurrent bucket pressure).

## Stack and isolation

`scripts/stack.mjs` starts a fresh stack for each suite:

1. Disposable PostgreSQL container with a random loopback port (out-of-band DB reset per suite).
2. Server started once to run Flyway migrations, then users provisioned through
   `com.moshy.drugcalc.server.tools.ProvisionUserKt` (the `provisionUser` tool) and seed data loaded
   through the normal API.
3. Failure suites restart the server with short synthetic timeouts and tight rate limits after
   seeding, so setup is not affected by test-shaped limits.
4. Real rsbuild dev server with the `/api` proxy target supplied via `DRUGCALC_API_TARGET`.
5. Playwright storage-state files for admin and non-admin contexts.

Every stack cleans up its child processes and removes its Docker container on exit (including
failure paths). Contract details worth knowing:

- The server is started with `-Dflags.allowEmptyDb=true` so migrations/provisioning can happen
  before seeding; all other flags stay at production defaults.
- Security headers in `reactClient/rsbuild.config.ts` mirror the Caddyfile baseline so the proxy
  path is checked without needing Caddy.
- Test artifacts are written under `e2e/artifacts/<stack>/` (server log, rsbuild log, CLI
  transcripts) and Playwright results/traces under `e2e/test-results/`. CI uploads both on failure.

## CI behavior

`.github/workflows/e2e.yml`:

- **Pull requests:** runs `scripts/run-changed-smoke.mjs`, which maps changed paths to the
  relevant smoke groups (React -> browser smoke, cmdClient/data/retry changes -> CLI smoke/failure
  smoke, server/calc/shared changes -> both).
- **Push to `main`:** runs the full suite (`pnpm --dir e2e test`).
