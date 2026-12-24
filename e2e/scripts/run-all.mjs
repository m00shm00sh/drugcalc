import { spawnSync } from 'node:child_process'
import path from 'node:path'
import { E2E_DIR } from './stack.mjs'

const smoke = process.argv.includes('--smoke')

for (const script of ['scripts/run-browser.mjs', 'scripts/run-cli.mjs']) {
    const args = [path.join(E2E_DIR, script)]
    if (smoke) args.push('--smoke')
    const res = spawnSync(process.execPath, args, {
        cwd: E2E_DIR,
        stdio: 'inherit',
        env: process.env,
    })
    if (res.status !== 0) process.exit(res.status ?? 1)
}
