import { spawn } from 'node:child_process'
import path from 'node:path'
import { E2E_DIR, startStack } from './stack.mjs'

const PLAYWRIGHT_CLI = path.join(E2E_DIR, 'node_modules/playwright/cli.js')

function runPlaywright(args, stack) {
    return new Promise((resolve, reject) => {
        const child = spawn(process.execPath, [PLAYWRIGHT_CLI, 'test', ...args], {
            cwd: E2E_DIR,
            env: { ...process.env, ...stack.env },
            stdio: 'inherit',
        })
        child.once('error', reject)
        child.once('exit', (code, signal) => {
            if (code === 0) resolve()
            else reject(new Error(`playwright test failed (${signal ?? code})`))
        })
    })
}

const rawArgs = process.argv.slice(2)
const smoke = rawArgs.includes('--smoke')
const extraArgs = rawArgs.filter((arg) => arg !== '--smoke')

let failed = false
let defaultStack = null
let failureStack = null
try {
    defaultStack = await startStack({ name: 'browser' })
    if (smoke) {
        await runPlaywright(['--grep', '@smoke', ...extraArgs], defaultStack)
    } else {
        await runPlaywright(['--grep-invert', '@failure', ...extraArgs], defaultStack)
        await defaultStack.stop()
        defaultStack = null
        failureStack = await startStack({
            name: 'browser-failure',
            extraEnv: {
                CALC_TIMEOUT: '1ms',
                CLIENT_RATE_LIMIT_NUM: '40',
                CLIENT_RATE_LIMIT_TIME: '1s',
                LOGIN_RATE_LIMIT_NUM: '100',
            },
        })
        await runPlaywright(['tests/browser/failures.spec.ts', ...extraArgs], failureStack)
    }
} catch (error) {
    console.error(error.message ?? error)
    failed = true
} finally {
    if (defaultStack) await defaultStack.stop()
    if (failureStack) await failureStack.stop()
}
process.exit(failed ? 1 : 0)
