import { expect, test } from 'playwright/test'
import { adminState, adminToken, authHeaders, gotoCalc, uniqueName } from './helpers'

test.describe('admin editor flow', () => {
    test.use({ storageState: adminState() })

    test('@smoke saves a compound locally, restores it after reload, and commits it remotely', async ({
        page,
        request,
    }) => {
        await gotoCalc(page)
        await page.getByRole('tab', { name: 'Editor' }).click()
        await page.getByRole('tab', { name: 'Compounds' }).first().click()
        await expect(page.getByRole('heading', { name: 'Data editor - compounds' })).toBeVisible()

        const name = uniqueName('e2e-compound')
        await page.locator('input[name="compounds.0.compound"]').fill(name)
        await page.locator('input[name="compounds.0.halfLife"]').fill('12h')
        await page.getByRole('button', { name: 'Save' }).click()

        const stored = await page.evaluate(() => localStorage.getItem('compounds'))
        expect(stored).toBeTruthy()
        expect(Object.keys(JSON.parse(stored as string))).toContain(name)

        await page.reload()
        await page.getByRole('tab', { name: 'Editor' }).click()
        await page.getByRole('tab', { name: 'Compounds' }).first().click()
        await expect(page.locator('input[name="compounds.0.compound"]')).toHaveValue(name)
        await expect(page.locator('input[name="compounds.0.halfLife"]')).toHaveValue('12h')

        await page.locator('input[name="compounds.0.selected"]').check()
        await page.getByRole('button', { name: 'toggle commit to remote' }).click()
        const commitResponse = page.waitForResponse(
            (response) =>
                response.url().endsWith('/api/data/compounds') &&
                response.request().method() === 'POST',
        )
        await page.getByRole('button', { name: 'Commit selected to remote' }).click()
        expect((await commitResponse).status()).toBe(200)

        const remote = await request.get(`/api/data/compounds/${encodeURIComponent(name)}/-`, {
            headers: authHeaders(adminToken()),
        })
        expect(remote.status()).toBe(200)
        expect(await remote.json()).toMatchObject({ halfLife: 'PT12H' })
    })
})
