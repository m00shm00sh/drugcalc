import { expect, test } from 'playwright/test'
import { adminState, adminToken, authHeaders, gotoCalc, uniqueName } from './helpers'

test.describe('admin deleter flow', () => {
    test.use({ storageState: adminState() })

    test('@smoke deletes a compound from the remote through the deleter UI', async ({
        page,
        request,
    }) => {
        const name = uniqueName('e2e-delete')
        const create = await request.post('/api/data/compounds', {
            headers: authHeaders(adminToken()),
            data: { [name]: { halfLife: 'PT2H' } },
        })
        expect(create.status()).toBe(200)

        await gotoCalc(page)
        await page.getByRole('tab', { name: 'Deleter' }).click()
        await page.getByRole('tab', { name: 'Compounds' }).last().click()
        await expect(page.getByRole('heading', { name: 'Compounds deleter' })).toBeVisible()

        await page.locator('select[name="compounds.0.compound"]').selectOption(name)
        await page.locator('input[name="compounds.0.selected"]').check()
        const deleteResponse = page.waitForResponse(
            (response) =>
                response.url().includes('/api/data/compounds/') &&
                response.request().method() === 'DELETE',
        )
        await page.getByRole('button', { name: 'Delete from remote' }).click()
        expect((await deleteResponse).status()).toBe(200)

        const gone = await request.get(`/api/data/compounds/${encodeURIComponent(name)}/-`, {
            headers: authHeaders(adminToken()),
        })
        expect(gone.status()).toBe(404)
    })
})
