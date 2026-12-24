import { spawn } from 'node:child_process'
import { existsSync } from 'node:fs'
import path from 'node:path'
import { E2E_DIR, startStack } from './stack.mjs'

const rawArgs = process.argv.slice(2)
const smoke = rawArgs.includes('--smoke')
const failuresOnly = rawArgs.includes('--failures-only')
const extraArgs = rawArgs.filter((arg) => arg !== '--smoke' && arg !== '--failures-only')

function pythonCommand() {
    const venv = path.join(E2E_DIR, 'cli/.venv/bin/python')
    if (existsSync(venv)) return venv
    return process.env.PYTHON ?? 'python3'
}

function runPython(testFile, stack) {
    return new Promise((resolve, reject) => {
        const child = spawn(
            pythonCommand(),
            ['-m', 'unittest', '-v', testFile, ...extraArgs],
            {
                cwd: path.join(E2E_DIR, 'cli'),
                env: { ...process.env, ...stack.env },
                stdio: 'inherit',
            },
        )
        child.once('error', reject)
        child.once('exit', (code, signal) => {
            if (code === 0) resolve()
            else reject(new Error(`${testFile} failed (${signal ?? code})`))
        })
    })
}

let failed = false
let defaultStack = null
let failureStack = null
try {
    if (!failuresOnly) {
        defaultStack = await startStack({ name: 'cli' })
        await runPython('test_cli_flows.py', defaultStack)
        await defaultStack.stop()
        defaultStack = null
    }
    if (!smoke) {
        failureStack = await startStack({
            name: 'cli-failure',
            extraEnv: {
                CALC_TIMEOUT: '1ms',
                CLIENT_RATE_LIMIT_NUM: '2',
                CLIENT_RATE_LIMIT_TIME: '1s',
                LOGIN_RATE_LIMIT_NUM: '100',
            },
        })
        await runPython('test_cli_failures.py', failureStack)
    }
} catch (error) {
    console.error(error.message ?? error)
    failed = true
} finally {
    if (defaultStack) await defaultStack.stop()
    if (failureStack) await failureStack.stop()
}
process.exit(failed ? 1 : 0)
