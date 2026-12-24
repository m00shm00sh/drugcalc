import { expect, test } from 'playwright/test'
import {
    adminToken,
    apiLogin,
    authHeaders,
    gotoCalc,
    loginViaUi,
    requiredEnv,
    userState,
    userToken,
} from './helpers'

test.describe('authentication', () => {
    test('@smoke logs in through the form, persists the token, and logs out', async ({ page }) => {
        await page.goto('/')
        await expect(page.getByRole('heading', { name: 'Cycle' })).toBeVisible()
        await expect(page.getByRole('tab', { name: 'Deleter' })).toHaveCount(0)

        await loginViaUi(
            page,
            requiredEnv('E2E_ADMIN_USER'),
            requiredEnv('E2E_ADMIN_PASS'),
        )
        await expect(page.getByRole('tab', { name: 'Deleter' })).toBeVisible()
        const stored = await page.evaluate(() => localStorage.getItem('login'))
        expect(stored).toBeTruthy()
        expect(JSON.parse(stored as string).length).toBeGreaterThan(20)

        await page.reload()
        await expect(page.getByRole('tab', { name: 'Deleter' })).toBeVisible()
        await page.getByRole('tab', { name: 'Auth' }).click()
        await expect(page.getByRole('tab', { name: 'Deleter' })).toHaveCount(0)
        expect(await page.evaluate(() => localStorage.getItem('login'))).toBe('""')
        await page.reload()
        await page.getByRole('tab', { name: 'Auth' }).click()
        await expect(page.getByPlaceholder('user')).toBeVisible()
    })

    test('rejects bad credentials without storing a token', async ({ page, request }) => {
        const response = await request.post('/api/login', {
            data: { name: requiredEnv('E2E_ADMIN_USER'), pass: 'definitely-wrong' },
        })
        expect(response.status()).toBe(401)

        await page.goto('/')
        await page.getByRole('tab', { name: 'Auth' }).click()
        await page.getByPlaceholder('user').fill(requiredEnv('E2E_ADMIN_USER'))
        await page.getByPlaceholder('password').fill('definitely-wrong')
        await page.getByRole('button', { name: 'Login' }).click()
        await expect(page.getByRole('tab', { name: 'Deleter' })).toHaveCount(0)
        await expect(page.getByPlaceholder('user')).toBeVisible()
        expect(await page.evaluate(() => localStorage.getItem('login'))).toBeNull()
    })
})

test.describe('non-admin session', () => {
    test.use({ storageState: userState() })

    test('@smoke behaves like a public client and cannot use admin data mutations', async ({
        page,
        request,
    }) => {
        await gotoCalc(page)
        await expect(page.getByRole('heading', { name: 'Cycle' })).toBeVisible()

        const token = userToken()
        const publicRead = await request.get('/api/data/compounds')
        expect(publicRead.status()).toBe(200)
        expect(await publicRead.text()).toContain('anavar')

        const adminPageBypass = await request.get('/api/data/compounds?limit=1&nopage=true', {
            headers: authHeaders(token),
        })
        expect(adminPageBypass.status()).toBe(200)
        expect((await adminPageBypass.json()).length).toBe(1)

        const forbiddenPost = await request.post('/api/data/compounds', {
            headers: authHeaders(token),
            data: { 'nonadmin-should-not-exist': { halfLife: 'PT1H' } },
        })
        expect(forbiddenPost.status()).toBe(403)
        const forbiddenDelete = await request.delete('/api/data/blends/sustanon%20250', {
            headers: authHeaders(token),
        })
        expect(forbiddenDelete.status()).toBe(403)
        const forbiddenClear = await request.delete('/api/data', {
            headers: authHeaders(token),
        })
        expect(forbiddenClear.status()).toBe(403)

        const adminRead = await request.get('/api/data/compounds?limit=1&nopage=true', {
            headers: authHeaders(adminToken()),
        })
        expect(adminRead.status()).toBe(200)
        expect((await adminRead.json()).length).toBeGreaterThan(1)
    })

    test('can still log in as a non-admin through the public login endpoint', async ({ request }) => {
        const token = await apiLogin(
            request,
            requiredEnv('E2E_USER_USER'),
            requiredEnv('E2E_USER_PASS'),
        )
        expect(token.split('.')).toHaveLength(3)
    })
})
