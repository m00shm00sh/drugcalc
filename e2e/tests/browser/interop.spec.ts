import { spawnSync } from 'node:child_process'
import { mkdtempSync } from 'node:fs'
import os from 'node:os'
import path from 'node:path'
import { expect, test } from 'playwright/test'
import {
    adminState,
    adminToken,
    authHeaders,
    fillCycleRow,
    gotoCalc,
    uniqueName,
} from './helpers'

function runCli(commands: string[]) {
    const cwd = mkdtempSync(path.join(os.tmpdir(), 'drugcalc-interop-'))
    const result = spawnSync(
        process.env.E2E_CMDCLIENT_BIN ?? '',
        [],
        {
            cwd,
            env: { ...process.env },
            input: `${commands.join('\n')}\n`,
            encoding: 'utf8',
            timeout: 30_000,
        },
    )
    if (result.status !== 0) {
        throw new Error(
            `cmdClient exited with ${result.status}\nstdout:\n${result.stdout}\nstderr:\n${result.stderr}`,
        )
    }
    return result.stdout
}

test('@smoke cross-client: cmdClient data is usable in React and React data is visible to cmdClient', async ({
    browser,
    request,
}) => {
    const serverUrl = process.env.E2E_SERVER_URL
    if (!serverUrl) throw new Error('missing E2E_SERVER_URL')
    const cliCompound = uniqueName('e2e-interop-comp')
    const cliFrequency = uniqueName('e2e-interop-freq')
    runCli([
        `connect ${serverUrl}`,
        `login ${process.env.E2E_ADMIN_USER} ${process.env.E2E_ADMIN_PASS}`,
        'data',
        'frequencies',
        `new ${cliFrequency} PT24H`,
        'save',
        'quit',
        'compounds',
        `new ${cliCompound} halfLife=PT4H`,
        'save',
        'quit',
        'commit',
        'quit-all',
    ])

    const publicContext = await browser.newContext()
    const page = await publicContext.newPage()
    try {
        await gotoCalc(page)
        await expect(
            page.locator(`select[name="cycle.0.compoundOrBlend"] option[value="${cliCompound}"]`),
        ).toBeAttached()
        await expect(
            page.locator(`select[name="cycle.0.freqName"] option[value="${cliFrequency}"]`),
        ).toBeAttached()
        await fillCycleRow(page, {
            compound: cliCompound,
            dose: '50',
            start: '1d',
            duration: '2d',
            frequency: cliFrequency,
        })
        const calcResponse = page.waitForResponse(
            (response) =>
                response.url().endsWith('/api/calc') && response.request().method() === 'POST',
        )
        await page.getByRole('button', { name: 'Evaluate' }).click()
        const response = await calcResponse
        expect(response.status()).toBe(200)
        const body = await response.json()
        expect(Object.keys(body).some((key) => key.includes(cliCompound))).toBe(true)
    } finally {
        await publicContext.close()
    }

    // Reverse direction: commit through the React editor, then observe it through cmdClient.
    const reactCompound = uniqueName('e2e-react-comp')
    const adminContext = await browser.newContext({ storageState: adminState() })
    const adminPage = await adminContext.newPage()
    try {
        await gotoCalc(adminPage)
        await adminPage.getByRole('tab', { name: 'Editor' }).click()
        await adminPage.getByRole('tab', { name: 'Compounds' }).first().click()
        await adminPage.locator('input[name="compounds.0.compound"]').fill(reactCompound)
        await adminPage.locator('input[name="compounds.0.halfLife"]').fill('3h')
        await adminPage.getByRole('button', { name: 'Save' }).click()
        await adminPage.locator('input[name="compounds.0.selected"]').check()
        await adminPage.getByRole('button', { name: 'toggle commit to remote' }).click()
        const commitResponse = adminPage.waitForResponse(
            (response) =>
                response.url().endsWith('/api/data/compounds') &&
                response.request().method() === 'POST',
        )
        await adminPage.getByRole('button', { name: 'Commit selected to remote' }).click()
        expect((await commitResponse).status()).toBe(200)
    } finally {
        await adminContext.close()
    }

    const remote = await request.get(`/api/data/compounds/${encodeURIComponent(reactCompound)}/-`, {
        headers: authHeaders(adminToken()),
    })
    expect(remote.status()).toBe(200)
    expect(await remote.json()).toMatchObject({ halfLife: 'PT3H' })

    const cliCalc = runCli([
        `connect ${serverUrl}`,
        'calc',
        `add cb=${reactCompound} d=10 s=PT24H t=PT48H fn="every day"`,
        'eval',
        'quit-all',
    ])
    expect(cliCalc).toContain('eval: 1 items:')
    expect(cliCalc).toContain(reactCompound)
})
