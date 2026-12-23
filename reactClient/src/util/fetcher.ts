import { z } from 'zod'
import { abortReason, cancellationError, createAbortError, throwIfAborted } from './abort'
import type { ValueOrSupplier } from './filter-setif'
import type { Nullable } from './util'

export type FetchOptions = {
    signal?: AbortSignal
    /** Timeout in milliseconds. Defaults to [DEFAULT_FETCH_TIMEOUT_MS]; a non-positive value disables it. */
    timeoutMs?: number
}

export const DEFAULT_FETCH_TIMEOUT_MS = 30_000

export class RateLimitError extends Error {
    readonly retryAfterMs: number | null
    readonly limit: number | null
    readonly remaining: number | null

    constructor(
        message: string,
        retryAfterMs: number | null,
        limit: number | null,
        remaining: number | null,
    ) {
        super(message)
        this.name = 'RateLimitError'
        this.retryAfterMs = retryAfterMs
        this.limit = limit
        this.remaining = remaining
    }
}

function parseCountHeader(headers: Headers | undefined, name: string): number | null {
    const raw = headers?.get(name)
    if (raw == null || raw.trim() === '') return null
    const n = Number(raw)
    return Number.isInteger(n) && n >= 0 ? n : null
}

function rateLimitError(response: Response, message: string): RateLimitError {
    const retryRaw = response.headers?.get('Retry-After')
    const retrySeconds = retryRaw == null || retryRaw.trim() === '' ? NaN : Number(retryRaw)
    const retryAfterMs =
        Number.isFinite(retrySeconds) && retrySeconds >= 0 ? retrySeconds * 1000 : null
    return new RateLimitError(
        message,
        retryAfterMs,
        parseCountHeader(response.headers, 'X-RateLimit-Limit'),
        parseCountHeader(response.headers, 'X-RateLimit-Remaining'),
    )
}

async function withFetchSignal<R>(
    options: FetchOptions | undefined,
    block: (signal: AbortSignal) => Promise<R>,
): Promise<R> {
    const externalSignal = options?.signal
    throwIfAborted(externalSignal)

    const controller = new AbortController()
    const forwardAbort = () => controller.abort(externalSignal?.reason)
    externalSignal?.addEventListener('abort', forwardAbort, { once: true })

    const timeoutMs = options?.timeoutMs ?? DEFAULT_FETCH_TIMEOUT_MS
    const timeoutID =
        timeoutMs > 0
            ? setTimeout(
                () =>
                    controller.abort(
                        createAbortError(
                            `Request timed out after ${timeoutMs}ms`,
                            'TimeoutError',
                        ),
                    ),
                timeoutMs,
            )
            : undefined

    try {
        return await new Promise<R>((resolve, reject) => {
            let settled = false
            const settle = (action: () => void) => {
                if (settled) return
                settled = true
                controller.signal.removeEventListener('abort', onAbort)
                action()
            }
            const onAbort = () => settle(() => reject(abortReason(controller.signal)))
            if (controller.signal.aborted) {
                onAbort()
                return
            }
            controller.signal.addEventListener('abort', onAbort, { once: true })
            block(controller.signal).then(
                (result) => settle(() => resolve(result)),
                (error: unknown) => {
                    const cancelled = cancellationError(error, controller.signal)
                    settle(() => reject(cancelled ?? error))
                },
            )
        })
    } finally {
        if (timeoutID !== undefined) clearTimeout(timeoutID)
        externalSignal?.removeEventListener('abort', forwardAbort)
    }
}

function fallbackOrUndefined<T>(fallback: ValueOrSupplier<T> | undefined): Nullable<T> {
    if (fallback === undefined) return undefined
    if (typeof fallback === 'function') return (fallback as () => T)()
    return fallback as T
}

export async function fetchJson<T extends object, ZT extends z.ZodType<T> = z.ZodType<T>>(
    relativeLink: string,
    schema: ZT,
    on404: ValueOrSupplier<z.infer<typeof schema>>,
    options?: FetchOptions,
): Promise<z.infer<typeof schema>>

export async function fetchJson<T extends object, ZT extends z.ZodType<T> = z.ZodType<T>>(
    relativeLink: string,
    schema: ZT,
    on404OrHardFail?: undefined,
    options?: FetchOptions,
): Promise<Nullable<z.infer<typeof schema>>>

export async function fetchJson<T extends object, ZT extends z.ZodType<T> = z.ZodType<T>>(
    relativeLink: string,
    schema: ZT,
    on404OrHardFail?: ValueOrSupplier<z.infer<typeof schema>>,
    options?: FetchOptions,
): Promise<Nullable<z.infer<typeof schema>>> {
    return await withFetchSignal(options, async (signal) => {
        let response: Response | undefined
        try {
            response = await fetch(relativeLink, {
                headers: {
                    Accept: 'application/json',
                },
                signal,
            })
        } catch (e) {
            const cancelled = cancellationError(e, signal)
            if (cancelled) throw cancelled
            console.log(`fetch error(GET ${relativeLink}): ${e}`)
            return fallbackOrUndefined(on404OrHardFail)
        }
        throwIfAborted(signal)

        if (!response.ok && response.status !== 404) {
            if (response.status === 429)
                throw rateLimitError(response, `couldn't fetch ${relativeLink}: 429`)
            throw Error(`couldn't fetch ${relativeLink}: ${response.status}`)
        }
        if (response.status === 404) {
            return fallbackOrUndefined(on404OrHardFail)
        }
        const data = await response.json()
        throwIfAborted(signal)
        return schema.parse(data)
    })
}

export const NO_RESPONSE = z.undefined()

export async function postJson<R, T extends object, ZT extends z.ZodType<R> = z.ZodType<R>>(
    relativeLink: string,
    responseSchema: ZT,
    body: T,
    auxHeaders: Record<string, string> = {},
    options?: FetchOptions,
): Promise<z.infer<typeof responseSchema>> {
    return await withFetchSignal(options, async (signal) => {
        const response = await fetch(relativeLink, {
            method: 'POST',
            headers: {
                Accept: 'application/json',
                'Content-type': 'application/json',
                ...auxHeaders,
            },
            body: JSON.stringify(body),
            signal,
        })
        throwIfAborted(signal)
        if (!response.ok) {
            if (response.status === 429)
                throw rateLimitError(response, `couldn't post ${relativeLink}: 429`)
            throw Error(`couldn't post ${relativeLink}: ${response.status}`)
        }
        if (<unknown>responseSchema === NO_RESPONSE) {
            await response.text()
            throwIfAborted(signal)
            return undefined as z.infer<typeof responseSchema>
        }

        const data = await response.json()
        throwIfAborted(signal)
        return responseSchema.parse(data)
    })
}

export async function del(
    relativeLink: string,
    bearer: string,
    options?: FetchOptions,
): Promise<boolean> {
    if (!bearer) throw Error(`missing bearer`)
    return await withFetchSignal(options, async (signal) => {
        let response: Response
        try {
            response = await fetch(relativeLink, {
                method: 'DELETE',
                headers: {
                    Authorization: `Bearer ${bearer}`,
                },
                signal,
            })
        } catch (e) {
            const cancelled = cancellationError(e, signal)
            if (cancelled) throw cancelled
            console.log(`fetch error(DELETE ${relativeLink}): ${e}`)
            return false
        }
        throwIfAborted(signal)
        if (!response.ok) {
            if (response.status === 404) return false
            if (response.status === 429)
                throw rateLimitError(response, `couldn't delete ${relativeLink}: 429`)
            throw Error(`couldn't delete ${relativeLink}: ${response.status}`)
        }
        await response.text()
        throwIfAborted(signal)
        return true
    })
}
