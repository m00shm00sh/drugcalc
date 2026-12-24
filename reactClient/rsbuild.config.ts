import { defineConfig } from '@rsbuild/core'
import { pluginReact } from '@rsbuild/plugin-react'

// Keep dev/preview responses aligned with the headers Caddy sends in production.
// The E2E suite asserts these through the rsbuild proxy.
const securityHeaders = {
    'X-Content-Type-Options': 'nosniff',
    'X-Frame-Options': 'DENY',
    'Referrer-Policy': 'strict-origin-when-cross-origin',
    'Strict-Transport-Security': 'max-age=31536000; includeSubDomains',
    'Content-Security-Policy': [
        "default-src 'self'",
        "script-src 'self' 'unsafe-inline'",
        "style-src 'self' 'unsafe-inline' https://fonts.googleapis.com",
        "font-src 'self' data: https://fonts.gstatic.com",
        "img-src 'self' data: blob:",
        "connect-src 'self'",
        "worker-src 'self' blob:",
        "object-src 'none'",
        "base-uri 'self'",
        "frame-ancestors 'none'",
    ].join('; '),
}

const apiTarget = process.env.DRUGCALC_API_TARGET ?? 'http://localhost:8080'

export default defineConfig({
    plugins: [pluginReact()],
    server: {
        headers: securityHeaders,
        proxy: {
            '/api': apiTarget,
        },
    },
})
