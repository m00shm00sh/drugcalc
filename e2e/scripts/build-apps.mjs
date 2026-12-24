import { spawnSync } from 'node:child_process'
import path from 'node:path'
import { ROOT } from './stack.mjs'

const res = spawnSync(
    path.join(ROOT, 'gradlew'),
    [':server:buildFatJar', ':cmdClient:installDist'],
    {
        cwd: ROOT,
        stdio: 'inherit',
        env: process.env,
    },
)
process.exit(res.status ?? 1)
