import { isCancellationError } from './abort'

export type BulkRetryPolicy = {
    maxConsecutiveNoProgress: number
    maxSingleWaitMs: number
    maxTotalWaitPerChunkMs: number
    fallbackBackoffMs: readonly number[]
    jitterMs: number
}

export const DEFAULT_BULK_RETRY_POLICY: BulkRetryPolicy = {
    maxConsecutiveNoProgress: 3,
    maxSingleWaitMs: 30_000,
    maxTotalWaitPerChunkMs: 60_000,
    fallbackBackoffMs: [1_000, 2_000, 4_000],
    jitterMs: 100,
}

export type BulkRetryOptions = {
    policy?: BulkRetryPolicy
    sleep?: (ms: number) => Promise<void>
    random?: () => number
}

export type BulkRetryStop =
    | { kind: 'rateLimited'; message: string; retryAfterMs: number | null }
    | { kind: 'failed'; message: string }

export type BulkSendResult = {
    applied: number
    remaining: number
    stop: BulkRetryStop | null
}

export type RetryableItem<T> = {
    index: number
    value: T
}

export type PaginatedFetchOptions = BulkRetryOptions & {
    /** Requested limit for the first page; omit to use the server default. */
    initialPageSize?: number | null
    /** Assumed/requested page size used to detect the final page; inferred when omitted. */
    pageSize?: number | null
}

export type PaginatedFetchResult<T> = {
    items: T[]
    stop: BulkRetryStop | null
}

type RateLimitErrorLike = {
    name: string
    message: string
    retryAfterMs?: number | null
    limit?: number | null
    remaining?: number | null
}

const defaultSleep = (ms: number) =>
    new Promise<void>((resolve) => {
        setTimeout(resolve, ms)
    })

function asRateLimitError(error: unknown): RateLimitErrorLike | null {
    if (typeof error !== 'object' || error === null || !(error instanceof Error)) return null
    if (error.name !== 'RateLimitError') return null
    return error as RateLimitErrorLike
}

function formatWait(ms: number): string {
    return ms >= 1000 ? `${Math.ceil(ms / 1000)}s` : `${ms}ms`
}

export function formatBulkStop(stop: BulkRetryStop): string {
    if (stop.kind !== 'rateLimited') return stop.message
    const retry = stop.retryAfterMs !== null ? `; retry after ${formatWait(stop.retryAfterMs)}` : ''
    return `${stop.message}${retry}`
}

class RetryTracker {
    private consecutiveNoProgress = 0
    private waitedMs = 0

    constructor(
        private readonly policy: BulkRetryPolicy,
        private readonly sleep: (ms: number) => Promise<void>,
        private readonly random: () => number,
    ) {}

    reset() {
        this.consecutiveNoProgress = 0
        this.waitedMs = 0
    }

    async waitAfter(error: RateLimitErrorLike): Promise<BulkRetryStop | null> {
        const limit = error.limit ?? null
        if (limit !== null && limit <= 0) {
            return {
                kind: 'rateLimited',
                message: `rate-limit capacity is ${limit} slots`,
                retryAfterMs: error.retryAfterMs ?? null,
            }
        }

        this.consecutiveNoProgress++
        if (this.consecutiveNoProgress >= this.policy.maxConsecutiveNoProgress) {
            return {
                kind: 'rateLimited',
                message:
                    `rate limited ${this.consecutiveNoProgress} consecutive times ` +
                    `(limit=${limit ?? '?'}, remaining=${error.remaining ?? '?'})`,
                retryAfterMs: error.retryAfterMs ?? null,
            }
        }

        const retryAfter = error.retryAfterMs
        const backoffIdx = Math.min(
            this.consecutiveNoProgress - 1,
            this.policy.fallbackBackoffMs.length - 1,
        )
        const baseWait =
            retryAfter !== null && retryAfter !== undefined && retryAfter > 0
                ? retryAfter
                : this.policy.fallbackBackoffMs[Math.max(0, backoffIdx)]
        if (baseWait > this.policy.maxSingleWaitMs) {
            return {
                kind: 'rateLimited',
                message:
                    `retry wait ${formatWait(baseWait)} exceeds maximum ` +
                    `${formatWait(this.policy.maxSingleWaitMs)}`,
                retryAfterMs: error.retryAfterMs ?? null,
            }
        }

        const jitter =
            this.policy.jitterMs > 0 ? Math.floor(this.random() * (this.policy.jitterMs + 1)) : 0
        const actualWait = baseWait + jitter
        if (this.waitedMs + actualWait > this.policy.maxTotalWaitPerChunkMs) {
            return {
                kind: 'rateLimited',
                message:
                    `rate-limit wait budget exceeded (${formatWait(this.waitedMs + actualWait)} > ` +
                    `${formatWait(this.policy.maxTotalWaitPerChunkMs)})`,
                retryAfterMs: error.retryAfterMs ?? null,
            }
        }

        await this.sleep(actualWait)
        this.waitedMs += actualWait
        return null
    }
}

/**
 * Sends items in chunks from the highest original index downward so successful
 * removals do not shift the indices of remaining rows.
 */
export async function sendChunksRightToLeft<T>(
    items: readonly RetryableItem<T>[],
    send: (values: T[]) => Promise<void>,
    onApplied: (indices: number[]) => void,
    options: BulkRetryOptions = {},
): Promise<BulkSendResult> {
    const policy = options.policy ?? DEFAULT_BULK_RETRY_POLICY
    const sleep = options.sleep ?? defaultSleep
    const random = options.random ?? Math.random
    const pending = [...items].sort((a, b) => a.index - b.index)
    const total = pending.length
    if (total === 0) return { applied: 0, remaining: 0, stop: null }

    let chunkSize = total
    let applied = 0
    const tracker = new RetryTracker(policy, sleep, random)

    while (pending.length > 0) {
        const size = Math.max(1, Math.min(chunkSize, pending.length))
        const chunk = pending.slice(pending.length - size)
        try {
            await send(chunk.map((e) => e.value))
            onApplied(chunk.map((e) => e.index))
            pending.splice(pending.length - size, size)
            applied += size
            tracker.reset()
        } catch (error) {
            const rate = asRateLimitError(error)
            if (rate === null) {
                return {
                    applied,
                    remaining: pending.length,
                    stop: {
                        kind: 'failed',
                        message: error instanceof Error ? error.message : String(error),
                    },
                }
            }

            const limit = rate.limit ?? null
            if (limit === null || limit > 0) {
                if (limit !== null && size > limit) {
                    chunkSize = Math.max(1, limit)
                    tracker.reset()
                    continue
                }
            }
            const stop = await tracker.waitAfter(rate)
            if (stop !== null) return { applied, remaining: pending.length, stop }
        }
    }
    return { applied, remaining: 0, stop: null }
}

export async function retryRateLimited<T>(
    operation: () => Promise<T>,
    options: BulkRetryOptions = {},
): Promise<{ value: T } | { stop: BulkRetryStop }> {
    const policy = options.policy ?? DEFAULT_BULK_RETRY_POLICY
    const sleep = options.sleep ?? defaultSleep
    const random = options.random ?? Math.random
    const tracker = new RetryTracker(policy, sleep, random)

    while (true) {
        try {
            return { value: await operation() }
        } catch (error) {
            if (isCancellationError(error)) throw error
            const rate = asRateLimitError(error)
            if (rate === null) {
                return {
                    stop: {
                        kind: 'failed',
                        message: error instanceof Error ? error.message : String(error),
                    },
                }
            }
            const stop = await tracker.waitAfter(rate)
            if (stop !== null) return { stop }
        }
    }
}

/**
 * Fetches all pages from a cursor-paginated endpoint while preserving pages already collected
 * when retries stop.
 *
 * `fetchPage` receives the last fetched item (or null for the first page) and the requested page
 * size (or null for the server default). A 429 with a smaller capacity shrinks the page size and
 * retries the same cursor without waiting; other 429s use the bounded bulk wait policy.
 */
export async function fetchAllPages<T>(
    fetchPage: (after: T | null, limit: number | null) => Promise<readonly T[]>,
    options: PaginatedFetchOptions = {},
): Promise<PaginatedFetchResult<T>> {
    const policy = options.policy ?? DEFAULT_BULK_RETRY_POLICY
    const sleep = options.sleep ?? defaultSleep
    const random = options.random ?? Math.random
    const items: T[] = []
    let cursor: T | null = null
    let knownPageSize = options.pageSize ?? options.initialPageSize ?? null
    let requestedLimit = options.initialPageSize ?? null
    const tracker = new RetryTracker(policy, sleep, random)

    while (true) {
        let page: readonly T[]
        try {
            page = await fetchPage(cursor, requestedLimit)
        } catch (error) {
            if (isCancellationError(error)) throw error
            const rate = asRateLimitError(error)
            if (rate === null) {
                return {
                    items,
                    stop: {
                        kind: 'failed',
                        message: error instanceof Error ? error.message : String(error),
                    },
                }
            }

            const limit = rate.limit ?? null
            if (limit !== null && limit <= 0) {
                return {
                    items,
                    stop: {
                        kind: 'rateLimited',
                        message: `rate-limit capacity is ${limit} slots`,
                        retryAfterMs: rate.retryAfterMs ?? null,
                    },
                }
            }
            if (limit !== null && knownPageSize !== null && knownPageSize > limit) {
                knownPageSize = Math.max(1, limit)
                requestedLimit = knownPageSize
                tracker.reset()
                continue
            }
            if (limit !== null && requestedLimit !== null && requestedLimit > limit) {
                requestedLimit = Math.max(1, limit)
                knownPageSize = requestedLimit
                tracker.reset()
                continue
            }
            const stop = await tracker.waitAfter(rate)
            if (stop !== null) return { items, stop }
            continue
        }

        if (page.length === 0) return { items, stop: null }
        items.push(...page)
        if (knownPageSize === null) knownPageSize = page.length
        if (page.length < knownPageSize) return { items, stop: null }
        cursor = page[page.length - 1] as T
        requestedLimit = knownPageSize
        tracker.reset()
    }
}
