import { defineConfig } from 'playwright/test'

export default defineConfig({
    testDir: './tests/browser',
    timeout: 60_000,
    expect: {
        timeout: 15_000,
    },
    fullyParallel: false,
    workers: 1,
    retries: 0,
    reporter: [['list']],
    outputDir: './test-results',
    use: {
        browserName: 'chromium',
        headless: true,
        baseURL: process.env.E2E_BASE_URL,
        trace: 'retain-on-failure',
        screenshot: 'only-on-failure',
        video: 'off',
        viewport: { width: 1440, height: 1000 },
        launchOptions: process.env.E2E_CHROMIUM_PATH
            ? { executablePath: process.env.E2E_CHROMIUM_PATH }
            : {},
    },
})
