import { spawn, spawnSync } from 'node:child_process'
import { closeSync, existsSync, openSync } from 'node:fs'
import { mkdir, readFile, writeFile } from 'node:fs/promises'
import net from 'node:net'
import os from 'node:os'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

export const E2E_DIR = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..')
export const ROOT = path.resolve(E2E_DIR, '..')
export const SERVER_JAR = path.join(ROOT, 'server/build/libs/server-all.jar')
export const CMDCLIENT_BIN = path.join(ROOT, 'cmdClient/build/install/cmdClient/bin/cmdClient')
const RSBUILD_BIN = path.join(ROOT, 'reactClient/node_modules/@rsbuild/core/bin/rsbuild.js')

export const ADMIN_USER = 'e2e-admin'
export const ADMIN_PASS = 'e2e-admin-pass'
export const USER_USER = 'e2e-user'
export const USER_PASS = 'e2e-user-pass'
const JWT_SECRET = 'e2e-fixed-secret'

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

async function getFreePort() {
    return await new Promise((resolve, reject) => {
        const server = net.createServer()
        server.unref()
        server.on('error', reject)
        server.listen(0, '127.0.0.1', () => {
            const address = server.address()
            const port = typeof address === 'object' && address !== null ? address.port : null
            server.close(() => {
                if (port === null) reject(new Error('could not allocate a port'))
                else resolve(port)
            })
        })
    })
}

async function waitFor(check, what, timeoutMs = 45_000, intervalMs = 150) {
    const deadline = Date.now() + timeoutMs
    let lastError = null
    while (Date.now() < deadline) {
        try {
            const value = await check()
            if (value) return value
        } catch (error) {
            lastError = error
        }
        await sleep(intervalMs)
    }
    const extra = lastError ? `: ${lastError.message ?? lastError}` : ''
    throw new Error(`timed out waiting for ${what}${extra}`)
}

function runSync(command, args, options = {}) {
    const result = spawnSync(command, args, {
        ...options,
        encoding: 'utf8',
    })
    if (result.status !== 0) {
        const details = [result.error?.message, result.stdout, result.stderr]
            .filter(Boolean)
            .join('\n')
        throw new Error(`${command} ${args.join(' ')} failed (${result.status}):\n${details}`)
    }
    return result.stdout
}

function openProcessLog(logPath) {
    const fd = openSync(logPath, 'a')
    return fd
}

function startLoggedProcess(command, args, options, logPath) {
    const fd = openProcessLog(logPath)
    const child = spawn(command, args, {
        ...options,
        stdio: ['ignore', fd, fd],
        detached: process.platform !== 'win32',
    })
    closeSync(fd)
    const exited = new Promise((resolve) => {
        child.once('exit', (code, signal) => resolve({ code, signal }))
    })
    return { child, exited, logPath }
}

async function stopLoggedProcess(proc) {
    if (!proc || proc.child.exitCode !== null || proc.child.signalCode !== null) return
    try {
        if (process.platform !== 'win32') process.kill(-proc.child.pid, 'SIGTERM')
        else proc.child.kill('SIGTERM')
    } catch {
        return
    }
    const exited = await Promise.race([
        proc.exited.then(() => true),
        sleep(8_000).then(() => false),
    ])
    if (!exited) {
        try {
            if (process.platform !== 'win32') process.kill(-proc.child.pid, 'SIGKILL')
            else proc.child.kill('SIGKILL')
        } catch {
            // process group already vanished
        }
        await proc.exited
    }
}

function tailFile(filePath, lines = 80) {
    try {
        const text = spawnSync('tail', ['-n', String(lines), filePath], { encoding: 'utf8' }).stdout
        return text || ''
    } catch {
        return ''
    }
}

async function provisionUser(dbEnv, username, password, admin) {
    const args = ['-cp', SERVER_JAR, 'com.moshy.drugcalc.server.tools.ProvisionUserKt']
    if (admin) args.push('-a')
    args.push(username)
    runSync('java', args, {
        env: { ...process.env, ...dbEnv },
        input: `${password}\n`,
    })
}

function serverBaseEnv(dbUrl, serverPort) {
    return {
        ...process.env,
        HTTP_HOST: '127.0.0.1',
        HTTP_PORT: String(serverPort),
        DB_URL: dbUrl,
        DB_USER: 'drugcalc',
        DB_PASSWORD: 'drugcalc',
        SECRET: JWT_SECRET,
        ALLOW_EMPTY_DB: 'true',
        ALLOW_DB_CLEAR: 'false',
        METRICS_ENABLED: 'false',
        GLOBAL_RATE_LIMIT_NUM: '100000',
        CLIENT_RATE_LIMIT_NUM: '100000',
        LOGIN_RATE_LIMIT_NUM: '10000',
        GLOBAL_RATE_LIMIT_TIME: '1s',
        CLIENT_RATE_LIMIT_TIME: '1s',
        LOGIN_RATE_LIMIT_TIME: '1m',
    }
}

async function startServer({ dbEnv, serverPort, extraEnv, logPath, baseEnv, appArgs = [] }) {
    const logOffset = existsSync(logPath) ? (await readFile(logPath)).length : 0
    const logbackConfig = path.join(E2E_DIR, 'fixtures', 'logback-e2e.xml')
    const args = [
        `-Dlogback.configurationFile=${logbackConfig}`,
        '-cp', SERVER_JAR, 'com.moshy.drugcalc.server.ApplicationKt',
        '-Dflags.allowEmptyDb=true',
        '-Ddb.runMigrationsOnConfig=true',
        ...appArgs,
    ]
    const proc = startLoggedProcess('java', args, {
        cwd: ROOT,
        env: { ...baseEnv, ...dbEnv, ...extraEnv },
    }, logPath)
    const serverUrl = `http://127.0.0.1:${serverPort}`
    try {
        await waitFor(async () => {
            if (proc.child.exitCode !== null)
                throw new Error(`server exited early with code ${proc.child.exitCode}`)
            const res = await fetch(`${serverUrl}/api`)
            return res.ok
        }, 'server heartbeat')
    } catch (error) {
        await stopLoggedProcess(proc)
        const log = existsSync(logPath)
            ? (await readFile(logPath)).subarray(logOffset).toString()
            : ''
        throw new Error(`${error.message}\n--- server log ---\n${log}`)
    }
    return { proc, serverUrl }
}

async function login(serverUrl, name, pass) {
    const res = await fetch(`${serverUrl}/api/login`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
        body: JSON.stringify({ name, pass }),
    })
    if (!res.ok) {
        throw new Error(`login for ${name} failed: ${res.status} ${await res.text()}`)
    }
    const body = await res.json()
    if (!body.token) throw new Error(`login for ${name} returned no token`)
    return body.token
}

async function seedData(serverUrl, token) {
    const seedPath = path.join(E2E_DIR, 'fixtures', 'seed-data.json')
    const seed = JSON.parse(await readFile(seedPath, 'utf8'))
    const res = await fetch(`${serverUrl}/api/data`, {
        method: 'POST',
        headers: {
            'Content-Type': 'application/json',
            Accept: 'application/json',
            Authorization: `Bearer ${token}`,
        },
        body: JSON.stringify(seed),
    })
    if (!res.ok) {
        throw new Error(`seed POST /api/data failed: ${res.status} ${await res.text()}`)
    }
}

async function startFrontend({ frontendPort, apiTarget, logPath }) {
    if (!existsSync(RSBUILD_BIN)) {
        throw new Error(
            `rsbuild not found at ${RSBUILD_BIN}; run "pnpm --dir reactClient install" first`,
        )
    }
    const proc = startLoggedProcess(
        process.execPath,
        [RSBUILD_BIN, 'dev', '--host', '127.0.0.1', '--port', String(frontendPort), '--log-level', 'warn'],
        {
            cwd: path.join(ROOT, 'reactClient'),
            env: {
                ...process.env,
                DRUGCALC_API_TARGET: apiTarget,
            },
        },
        logPath,
    )
    const baseUrl = `http://127.0.0.1:${frontendPort}`
    try {
        await waitFor(async () => {
            if (proc.child.exitCode !== null)
                throw new Error(`frontend exited early with code ${proc.child.exitCode}`)
            const res = await fetch(baseUrl)
            return res.ok
        }, 'rsbuild dev server')
    } catch (error) {
        await stopLoggedProcess(proc)
        throw new Error(`${error.message}\n--- frontend log ---\n${tailFile(logPath)}`)
    }
    return { proc, baseUrl }
}

async function writeStorageState(filePath, origin, token) {
    await mkdir(path.dirname(filePath), { recursive: true })
    const state = {
        cookies: [],
        origins: [
            {
                origin,
                localStorage: [{ name: 'login', value: JSON.stringify(token) }],
            },
        ],
    }
    await writeFile(filePath, JSON.stringify(state, null, 2))
}

export async function ensureArtifacts() {
    await mkdir(path.join(E2E_DIR, 'artifacts'), { recursive: true })
}

/**
 * Start a disposable E2E stack:
 *   real PostgreSQL container -> migrations -> provisionUser -> real Ktor server
 *   -> seeded data -> real rsbuild dev proxy -> Playwright storage states.
 *
 * `extraEnv` is applied only after setup/seeding (by restarting the server) so tight
 * rate limits and short timeouts do not break fixture setup.
 */
export async function startStack({ name, extraEnv = {}, appArgs = [] } = {}) {
    if (!existsSync(SERVER_JAR)) {
        throw new Error(`server jar not found at ${SERVER_JAR}; run "pnpm --dir e2e build:apps" first`)
    }
    if (!existsSync(CMDCLIENT_BIN)) {
        throw new Error(`cmdClient distribution not found at ${CMDCLIENT_BIN}; run "pnpm --dir e2e build:apps" first`)
    }
    await ensureArtifacts()
    const stackId = `${name ?? 'stack'}-${Date.now()}-${Math.random().toString(16).slice(2, 8)}`
    const artifactDir = path.join(E2E_DIR, 'artifacts', stackId)
    await mkdir(artifactDir, { recursive: true })
    const serverLog = path.join(artifactDir, 'server.log')
    const frontendLog = path.join(artifactDir, 'rsbuild.log')
    const dockerLog = path.join(artifactDir, 'postgres.log')

    const containerName = `drugcalc-e2e-${stackId}`.replace(/[^a-zA-Z0-9_.-]/g, '-')
    let server = null
    let frontend = null
    const cleanup = async () => {
        await stopLoggedProcess(frontend?.proc)
        await stopLoggedProcess(server?.proc)
        spawnSync('docker', ['rm', '-f', containerName], { stdio: 'ignore' })
    }

    try {
        // 1. Ephemeral PostgreSQL
        runSync('docker', [
            'run', '--rm', '-d',
            '--name', containerName,
            '-e', 'POSTGRES_USER=drugcalc',
            '-e', 'POSTGRES_PASSWORD=drugcalc',
            '-e', 'POSTGRES_DB=drugcalc',
            '-p', '127.0.0.1::5432',
            'postgres:16-alpine',
        ])
        await waitFor(() => {
            const res = spawnSync(
                'docker',
                [
                    'exec', containerName,
                    'psql', '-U', 'drugcalc', '-d', 'drugcalc',
                    '-c', 'select 1',
                ],
                { stdio: 'ignore' },
            )
            return res.status === 0
        }, 'postgres readiness')
        const portOutput = runSync('docker', ['port', containerName, '5432/tcp']).trim()
        const portMatch = portOutput.match(/:(\d+)\s*$/)
        if (!portMatch) throw new Error(`could not parse docker port output: ${portOutput}`)
        const dbPort = portMatch[1]
        const dbUrl = `//127.0.0.1:${dbPort}/drugcalc`
        const dbEnv = { DB_URL: dbUrl, DB_USER: 'drugcalc', DB_PASSWORD: 'drugcalc' }

        // 2. Real server on a fresh port; setup always starts with permissive limits.
        //    Starting it once runs Flyway migrations before provisionUser needs the users table.
        const serverPort = await getFreePort()
        const baseEnv = serverBaseEnv(dbUrl, serverPort)
        server = await startServer({
            dbEnv,
            serverPort,
            extraEnv: {},
            baseEnv,
            logPath: serverLog,
            appArgs,
        })

        // 3. Users provisioned through the supported out-of-band tool
        await provisionUser(dbEnv, ADMIN_USER, ADMIN_PASS, true)
        await provisionUser(dbEnv, USER_USER, USER_PASS, false)

        const adminToken = await login(server.serverUrl, ADMIN_USER, ADMIN_PASS)
        const userToken = await login(server.serverUrl, USER_USER, USER_PASS)
        await seedData(server.serverUrl, adminToken)

        // 4. Apply per-suite failure/test configuration after fixtures exist
        if (Object.keys(extraEnv).length > 0) {
            await stopLoggedProcess(server.proc)
            server = await startServer({
                dbEnv,
                serverPort,
                extraEnv,
                baseEnv,
                logPath: serverLog,
                appArgs,
            })
        }

        // 5. Real rsbuild dev server with /api proxy
        const frontendPort = await getFreePort()
        frontend = await startFrontend({
            frontendPort,
            apiTarget: server.serverUrl,
            logPath: frontendLog,
        })

        // 6. Playwright storage states for authenticated browser contexts
        const authDir = path.join(artifactDir, 'auth')
        const adminState = path.join(authDir, 'admin.json')
        const userState = path.join(authDir, 'user.json')
        await writeStorageState(adminState, frontend.baseUrl, adminToken)
        await writeStorageState(userState, frontend.baseUrl, userToken)

        const env = {
            E2E_SERVER_URL: server.serverUrl,
            E2E_BASE_URL: frontend.baseUrl,
            E2E_ADMIN_USER: ADMIN_USER,
            E2E_ADMIN_PASS: ADMIN_PASS,
            E2E_USER_USER: USER_USER,
            E2E_USER_PASS: USER_PASS,
            E2E_ADMIN_TOKEN: adminToken,
            E2E_USER_TOKEN: userToken,
            E2E_ADMIN_STATE: adminState,
            E2E_USER_STATE: userState,
            E2E_ARTIFACT_DIR: artifactDir,
            E2E_SERVER_LOG: serverLog,
            E2E_FRONTEND_LOG: frontendLog,
            E2E_JWT_SECRET: JWT_SECRET,
            E2E_CMDCLIENT_BIN: CMDCLIENT_BIN,
            E2E_STACK_NAME: stackId,
        }
        Object.assign(process.env, env)

        return {
            id: stackId,
            artifactDir,
            serverUrl: server.serverUrl,
            baseUrl: frontend.baseUrl,
            adminState,
            userState,
            serverLog,
            frontendLog,
            env,
            stop: cleanup,
        }
    } catch (error) {
        await cleanup()
        throw error
    }
}

