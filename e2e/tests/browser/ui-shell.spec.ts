import { expect, test } from 'playwright/test'
import { gotoCalc } from './helpers'

const expectedSecurityHeaders = {
    'x-content-type-options': 'nosniff',
    'x-frame-options': 'DENY',
    'referrer-policy': 'strict-origin-when-cross-origin',
    'strict-transport-security': 'max-age=31536000; includeSubDomains',
}

test.describe('rsbuild proxy shell checks', () => {
    test('@smoke serves the production baseline security headers', async ({ request }) => {
        const document = await request.get('/')
        expect(document.status()).toBe(200)
        for (const [name, value] of Object.entries(expectedSecurityHeaders)) {
            expect(document.headers()[name], name).toBe(value)
        }
        const csp = document.headers()['content-security-policy']
        expect(csp).toContain("default-src 'self'")
        expect(csp).toContain("object-src 'none'")
        expect(csp).toContain("frame-ancestors 'none'")
        expect(csp).toContain("img-src 'self' data: blob:")
        expect(csp).toContain("worker-src 'self' blob:")
        expect(document.headers()['server']).toBeUndefined()

        const api = await request.get('/api/data/compounds')
        expect(api.status()).toBe(200)
        for (const [name, value] of Object.entries(expectedSecurityHeaders)) {
            expect(api.headers()[name], `API ${name}`).toBe(value)
        }
        expect(api.headers()['content-security-policy']).toContain("default-src 'self'")
    })

    test('@smoke renders without unresolved CSS classes across main panels', async ({ page }) => {
        await gotoCalc(page)

        const resolveMissing = async () =>
            await page.evaluate(() => {
                const selectors: string[] = []
                const collect = (rules: CSSRuleList) => {
                    for (const rule of Array.from(rules)) {
                        const styleRule = rule as CSSStyleRule
                        if (typeof styleRule.selectorText === 'string')
                            selectors.push(styleRule.selectorText)
                        const grouping = rule as CSSGroupingRule
                        if (grouping.cssRules) collect(grouping.cssRules)
                    }
                }
                for (const sheet of Array.from(document.styleSheets)) {
                    try {
                        collect(sheet.cssRules)
                    } catch {
                        // cross-origin stylesheets cannot be inspected; none are expected
                    }
                }
                const used = new Set<string>()
                for (const element of Array.from(document.querySelectorAll('[class]'))) {
                    for (const cls of Array.from(element.classList)) used.add(cls)
                }
                return Array.from(used).filter(
                    (cls) => !selectors.some((selector) => selector.includes(`.${CSS.escape(cls)}`)),
                )
            })

        expect(await resolveMissing()).toEqual([])
        await page.getByRole('tab', { name: 'Editor' }).click()
        await page.getByRole('tab', { name: 'Compounds' }).first().click()
        await expect(page.getByRole('heading', { name: 'Data editor - compounds' })).toBeVisible()
        expect(await resolveMissing()).toEqual([])
        await page.getByRole('tab', { name: 'Auth' }).click()
        await expect(page.getByRole('heading', { name: 'Login' })).toBeVisible()
        expect(await resolveMissing()).toEqual([])
    })
})
