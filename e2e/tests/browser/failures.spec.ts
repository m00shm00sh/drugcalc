import { createHmac } from 'node:crypto'
import { expect, test } from 'playwright/test'
import {
    adminState,
    adminToken,
    authHeaders,
    fillCycleRow,
    gotoCalc,
    requiredEnv,
} from './helpers'

function expiredAdminToken(): string {
    const header = Buffer.from(JSON.stringify({ alg: 'HS256', typ: 'JWT' })).toString('base64url')
    const now = Math.floor(Date.now() / 1000)
    const payload = Buffer.from(
        JSON.stringify({
            aud: 'dc-user',
            iss: 'http://127.0.0.1',
            exp: now - 60,
            user: requiredEnv('E2E_ADMIN_USER'),
            role: true,
        }),
    ).toString('base64url')
    const signingInput = `${header}.${payload}`
    const signature = createHmac('sha256', requiredEnv('E2E_JWT_SECRET'))
        .update(signingInput)
        .digest('base64url')
    return `${signingInput}.${signature}`
}

test.describe('failure injection paths', () => {
    test.use({ storageState: adminState() })

    test('@failure returns a timeout error when a calc exceeds the synthetic timeout', async ({
        page,
    }) => {
        await gotoCalc(page)
        await fillCycleRow(page, {
            compound: 'anavar',
            dose: '100',
            start: '1d',
            duration: '3d',
            frequency: 'every day',
        })
        const calcResponse = page.waitForResponse(
            (response) =>
                response.url().endsWith('/api/calc') && response.request().method() === 'POST',
        )
        await page.getByRole('button', { name: 'Evaluate' }).click()
        expect((await calcResponse).status()).toBe(408)
        await expect(page.getByText(/408/).first()).toBeVisible()
        await expect(page.locator('.js-plotly-plot')).toHaveCount(0)
    })

    test('@failure rejects an expired bearer token while accepting a valid one', async ({
        request,
    }) => {
        const expired = await request.post('/api/data/compounds', {
            headers: authHeaders(expiredAdminToken()),
            data: { 'expired-token-compound': { halfLife: 'PT1H' } },
        })
        expect(expired.status()).toBe(401)

        const good = await request.get('/api/data/compounds', {
            headers: authHeaders(adminToken()),
        })
        expect(good.status()).toBe(200)
    })

    test('@failure shows a load error when data requests fail and recovers afterward', async ({
        page,
    }) => {
        await page.route('**/api/data/**', (route) => route.abort())
        await page.goto('/')
        await expect(page.getByText('could not load compounds or frequencies')).toBeVisible()
        await page.unroute('**/api/data/**')
        await page.reload()
        await expect(page.getByRole('heading', { name: 'Cycle' })).toBeVisible()
        await expect(
            page.locator('select[name="cycle.0.compoundOrBlend"] option[value="anavar"]'),
        ).toBeAttached()
    })

    test('@failure surfaces rate-limit headers through the proxy', async ({ request }) => {
        let limited = null
        for (let i = 0; i < 80; i++) {
            const response = await request.get('/api/data/compounds')
            if (response.status() === 429) {
                limited = response
                break
            }
        }
        expect(limited, 'expected at least one 429 from the tight rate limit').not.toBeNull()
        expect(limited!.headers()['x-ratelimit-limit']).toBe('40')
        expect(limited!.headers()['x-ratelimit-remaining']).toBe('0')
        expect(Number(limited!.headers()['retry-after'])).toBeGreaterThan(0)
    })
})
