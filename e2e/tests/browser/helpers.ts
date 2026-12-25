import { expect, type APIRequestContext, type Locator, type Page } from 'playwright/test'

export function requiredEnv(name: string): string {
    const value = process.env[name]
    if (!value) throw new Error(`missing required E2E environment variable ${name}`)
    return value
}

export const adminToken = () => requiredEnv('E2E_ADMIN_TOKEN')
export const userToken = () => requiredEnv('E2E_USER_TOKEN')
export const adminState = () => requiredEnv('E2E_ADMIN_STATE')
export const userState = () => requiredEnv('E2E_USER_STATE')

export function uniqueName(prefix: string): string {
    return `${prefix}-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`
}


export async function setCoarseDuration(row: Locator, field: string, value: string) {
    const control = row.locator(`[data-duration-field="${field}"]`)
    await expect(control).toBeVisible()
    const targets = new Map<string, string>()
    for (const match of value.matchAll(/(\d+(?:\.\d+)?)([ywd])/g)) {
        targets.set(match[2], match[1])
    }
    for (const unit of ['y', 'w', 'd'] as const) {
        const target = targets.get(unit)
        if (target === undefined) continue
        const input = control.locator(`[data-duration-unit="${unit}"]`)
        if (await input.count() === 0) {
            const label = unit === 'y' ? '+ year' : unit === 'w' ? '+ week' : '+ day'
            await control.getByRole('button', { name: label }).click()
        }
        await control.locator(`[data-duration-unit="${unit}"]`).fill(target)
    }
}

export async function gotoCalc(page: Page) {
    await page.goto('/')
    await expect(page.getByRole('heading', { name: 'Cycle' })).toBeVisible()
    await expect(
        page.locator('select[name="cycle.0.compoundOrBlend"] option[value="anavar"]'),
    ).toBeAttached()
}

export async function fillCycleRow(
    page: Page,
    {
        prefix = '',
        compound = 'anavar',
        variant = '',
        dose = '100',
        start = '1d',
        duration = '3d',
        frequency = 'every day',
    } = {},
    index = 0,
) {
    const row = page
        .locator('fieldset')
        .filter({ has: page.locator(`[name="cycle.${index}.compoundOrBlend"]`) })
        .first()
    if (prefix !== '') {
        await row.locator(`select[name="cycle.${index}.prefix"]`).selectOption(prefix)
    }
    const compoundSelect = row.locator(`select[name="cycle.${index}.compoundOrBlend"]`)
    await expect(
        compoundSelect.locator(`option[value="${compound}"]`),
    ).toBeAttached()
    await compoundSelect.selectOption(compound)
    const variantSelect = row.locator(`select[name="cycle.${index}.variantOrTransformer"]`)
    if (await variantSelect.count()) {
        await variantSelect.selectOption(variant)
    }
    await row.locator(`input[name="cycle.${index}.dose"]`).fill(dose)
    await setCoarseDuration(row, `cycle.${index}.start`, start)
    await setCoarseDuration(row, `cycle.${index}.duration`, duration)
    await row.locator(`select[name="cycle.${index}.freqName"]`).selectOption(frequency)
}

export async function loginViaUi(page: Page, name: string, pass: string) {
    await page.getByRole('tab', { name: 'Auth' }).click()
    await page.getByPlaceholder('user').fill(name)
    await page.getByPlaceholder('password').fill(pass)
    await page.getByRole('button', { name: 'Login' }).click()
    await expect(page.getByRole('tab', { name: 'Deleter' })).toBeVisible()
}

export async function apiLogin(request: APIRequestContext, name: string, pass: string): Promise<string> {
    const response = await request.post('/api/login', { data: { name, pass } })
    expect(response.ok(), await response.text()).toBe(true)
    const body = await response.json()
    expect(typeof body.token).toBe('string')
    return body.token
}

export function authHeaders(token: string) {
    return {
        Authorization: `Bearer ${token}`,
    }
}
