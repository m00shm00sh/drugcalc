import { expect, test } from 'playwright/test'
import { fillCycleRow, gotoCalc, requiredEnv, setCoarseDuration } from './helpers'

test.describe('public calc flow', () => {
    test('@smoke evaluates a cycle, persists the form to the URL, and renders a plot', async ({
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
        const response = await calcResponse
        expect(response.status()).toBe(200)
        const body = await response.json()
        expect(Object.keys(body)).toContain('anavar')
        const series = body.anavar
        expect(typeof series.x).toBe('object')
        expect(typeof series.y).toBe('object')
        expect(series.x.length).toBe(series.y.length)
        expect(series.x.length).toBeGreaterThan(0)
        await expect(page.locator('.js-plotly-plot')).toBeVisible()

        await page.getByRole('button', { name: 'Save form to URL' }).click()
        await expect(page).toHaveURL(/[?&]cb=anavar/)
        const url = page.url()
        expect(url).toContain('d=100')
        expect(url).toContain('fn=every+day')

        await page.reload()
        await expect(page.getByRole('heading', { name: 'Cycle' })).toBeVisible()
        await expect(page.locator('input[name="cycle.0.dose"]')).toHaveValue('100')
        await expect(
            page.locator('[data-duration-field="cycle.0.duration"] .duration-preview'),
        ).toHaveText('3d')
        await expect(page.locator('select[name="cycle.0.freqName"]')).toHaveValue('every day')
    })

    test('@smoke rejects an over-limit calc request and shows an error', async ({ page }) => {
        await gotoCalc(page)
        await fillCycleRow(page, {
            compound: 'anavar',
            dose: '100',
            start: '0d',
            duration: '401d',
            frequency: 'every day',
        })

        const calcResponse = page.waitForResponse(
            (response) =>
                response.url().endsWith('/api/calc') && response.request().method() === 'POST',
        )
        await page.getByRole('button', { name: 'Evaluate' }).click()
        const response = await calcResponse
        expect(response.status()).toBe(400)
        await expect(page.getByText(/400/).first()).toBeVisible()
        expect(requiredEnv('E2E_SERVER_URL')).toBeTruthy()
    })

    test('@smoke evaluates a cycle with local compounds, blends, and frequencies as aux data', async ({
        page,
    }) => {
        const suffix = `${Date.now()}-${Math.random().toString(36).slice(2, 8)}`
        const compoundA = `e2e-local-comp-a-${suffix}`
        const compoundB = `e2e-local-comp-b-${suffix}`
        const blend = `e2e-local-blend-${suffix}`
        const frequency = `e2e-local-freq-${suffix}`
        const localCompounds = {
            [compoundA]: { halfLife: 'PT6H' },
            [compoundB]: { halfLife: 'PT12H' },
        }
        const localBlends = {
            [blend]: { components: { [compoundA]: 10, [compoundB]: 20 } },
        }
        const localFrequencies = {
            [frequency]: { values: ['PT24H'] },
        }
        await page.addInitScript(
            ({ compounds, blends, frequencies }) => {
                localStorage.setItem('compounds', JSON.stringify(compounds))
                localStorage.setItem('blends', JSON.stringify(blends))
                localStorage.setItem('frequencies', JSON.stringify(frequencies))
            },
            {
                compounds: localCompounds,
                blends: localBlends,
                frequencies: localFrequencies,
            },
        )
        await gotoCalc(page)
        await fillCycleRow(page, {
            compound: compoundA,
            dose: '100',
            start: '1d',
            duration: '3d',
            frequency,
        })
        await page.getByRole('button', { name: 'Add item' }).click()
        await fillCycleRow(
            page,
            {
                prefix: '.b',
                compound: blend,
                dose: '200',
                start: '1d',
                duration: '3d',
                frequency,
            },
            1,
        )

        const calcResponse = page.waitForResponse(
            (response) =>
                response.url().endsWith('/api/calc') && response.request().method() === 'POST',
        )
        await page.getByRole('button', { name: 'Evaluate' }).click()
        const response = await calcResponse
        const payload = response.request().postDataJSON()
        expect(payload.data).toEqual({
            compounds: localCompounds,
            blends: localBlends,
            frequencies: localFrequencies,
        })
        expect(payload.cycle).toHaveLength(2)
        expect(payload.cycle[0].compoundOrBlend).toBe(compoundA)
        expect(payload.cycle[0].freqName).toBe(frequency)
        expect(payload.cycle[1].prefix).toBe('.b')
        expect(payload.cycle[1].compoundOrBlend).toBe(blend)
        expect(payload.cycle[1].freqName).toBe(frequency)

        expect(response.status()).toBe(200)
        const body = await response.json()
        // The blend row expands into its component compounds in the result.
        expect(Object.keys(body)).toEqual(expect.arrayContaining([compoundA, compoundB]))
        for (const key of [compoundA, compoundB]) {
            expect(body[key].x.length).toBeGreaterThan(0)
            expect(body[key].x.length).toBe(body[key].y.length)
        }
        await expect(page.locator('.js-plotly-plot')).toBeVisible()
    })

    test('@smoke builds coarse start/duration with progressive units and adaptive steps', async ({
        page,
    }) => {
        await gotoCalc(page)
        const row = page
            .locator('fieldset')
            .filter({ has: page.locator('[name="cycle.0.compoundOrBlend"]') })
            .first()
        const start = row.locator('[data-duration-field="cycle.0.start"]')
        await expect(start.locator('[data-duration-unit="y"]')).toHaveCount(0)
        await expect(start.locator('[data-duration-unit="w"]')).toBeVisible()
        await expect(start.locator('[data-duration-unit="d"]')).toHaveCount(0)

        await start.getByRole('button', { name: '+ year' }).click()
        await start.getByRole('button', { name: '+ day' }).click()
        await start.locator('[data-duration-unit="y"]').fill('1')
        await start.locator('[data-duration-unit="w"]').fill('2')
        await start.locator('[data-duration-unit="d"]').fill('3.5')
        await expect(start.locator('.duration-preview')).toHaveText('1y2w3.5d')

        await start.getByRole('button', { name: 'start plus 1y' }).click()
        await expect(start.locator('.duration-preview')).toHaveText('2y2w3.5d')
        await start.getByRole('button', { name: 'start minus 1y' }).click()
        await expect(start.locator('.duration-preview')).toHaveText('1y2w3.5d')
        await start.getByRole('button', { name: 'start plus 1w' }).click()
        await expect(start.locator('.duration-preview')).toHaveText('1y3w3.5d')

        await setCoarseDuration(row, 'cycle.0.duration', '1w')
        await expect(
            row.locator('[data-duration-field="cycle.0.duration"] .duration-preview'),
        ).toHaveText('1w')
        await row.locator('select[name="cycle.0.compoundOrBlend"]').selectOption('anavar')
        await row.locator('input[name="cycle.0.dose"]').fill('100')
        await row.locator('select[name="cycle.0.freqName"]').selectOption('every day')

        const calcResponse = page.waitForResponse(
            (response) =>
                response.url().endsWith('/api/calc') && response.request().method() === 'POST',
        )
        await page.getByRole('button', { name: 'Evaluate' }).click()
        const response = await calcResponse
        const payload = response.request().postDataJSON()
        expect(payload.cycle[0].start).toBe('PT9324H')
        expect(payload.cycle[0].duration).toBe('PT168H')
        expect(response.status()).toBe(200)
        const body = await response.json()
        expect(Object.keys(body)).toContain('anavar')
        expect(body.anavar.x.length).toBeGreaterThan(0)
        expect(body.anavar.x.length).toBe(body.anavar.y.length)
        await expect(page.locator('.js-plotly-plot')).toBeVisible()
        await expect(page.locator('.js-plotly-plot .legendtext').first()).toContainText('anavar')
    })
})
