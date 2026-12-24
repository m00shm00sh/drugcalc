import { spawnSync } from 'node:child_process'
import { E2E_DIR, ROOT } from './stack.mjs'

function changedFiles() {
    if (process.env.E2E_CHANGED_FILES) {
        return process.env.E2E_CHANGED_FILES.split(/\r?\n/).map((s) => s.trim()).filter(Boolean)
    }
    const candidates = []
    if (process.env.GITHUB_BASE_REF) {
        spawnSync('git', ['fetch', '--no-tags', 'origin', process.env.GITHUB_BASE_REF], {
            cwd: ROOT,
            stdio: 'ignore',
        })
        candidates.push(`origin/${process.env.GITHUB_BASE_REF}...HEAD`)
    }
    candidates.push('HEAD~1...HEAD')
    for (const range of candidates) {
        const res = spawnSync('git', ['diff', '--name-only', range], {
            cwd: ROOT,
            encoding: 'utf8',
        })
        if (res.status === 0) {
            return res.stdout.split(/\r?\n/).map((s) => s.trim()).filter(Boolean)
        }
    }
    return []
}

const files = changedFiles()
const browserSmoke = files.some(
    (file) =>
        file.startsWith('reactClient/') ||
        file.startsWith('e2e/') ||
        file.startsWith('server/') ||
        file.startsWith('calc/') ||
        file.startsWith('db/') ||
        file.startsWith('sharedTypes/') ||
        file.startsWith('sharedLogic/') ||
        file === 'Caddyfile',
)
const cliSmoke = files.some(
    (file) =>
        file.startsWith('cmdClient/') ||
        file.startsWith('e2e/') ||
        file.startsWith('server/') ||
        file.startsWith('calc/') ||
        file.startsWith('sharedTypes/') ||
        file.startsWith('sharedLogic/'),
)
const cliFailures = files.some(
    (file) =>
        file.startsWith('cmdClient/src/main/kotlin/io/') ||
        file.startsWith('cmdClient/src/main/kotlin/handlers/Data') ||
        file.startsWith('server/src/main/kotlin/http/plugins/Limits') ||
        file.startsWith('server/src/main/kotlin/http/routing/') ||
        file.startsWith('e2e/'),
)

if (!browserSmoke && !cliSmoke && !cliFailures) {
    console.log(`No E2E-relevant changes detected (${files.length} files); skipping E2E smoke.`)
    process.exit(0)
}

const steps = []
if (browserSmoke) steps.push([['scripts/run-browser.mjs', '--smoke'], 'browser smoke'])
if (cliSmoke) steps.push([['scripts/run-cli.mjs', '--smoke'], 'cmdClient smoke'])
if (cliFailures) steps.push([['scripts/run-cli.mjs', '--failures-only'], 'cmdClient failure smoke'])

for (const [args, label] of steps) {
    console.log(`\n=== E2E ${label} ===`)
    const res = spawnSync(process.execPath, args.map((arg) => arg.startsWith('scripts/') ? `${E2E_DIR}/${arg}` : arg), {
        cwd: E2E_DIR,
        stdio: 'inherit',
        env: process.env,
    })
    if (res.status !== 0) process.exit(res.status ?? 1)
}
