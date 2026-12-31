import { describe, expect, it, jest } from '@jest/globals'
import {
    type BulkRetryPolicy,
    DEFAULT_BULK_RETRY_POLICY,
    fetchAllPages,
    formatBulkStop,
    retryRateLimited,
    sendChunksRightToLeft,
} from '../../src/util/bulkRetry'

const policy = (overrides: Partial<BulkRetryPolicy> = {}): BulkRetryPolicy => ({
    ...DEFAULT_BULK_RETRY_POLICY,
    jitterMs: 0,
    ...overrides,
})

const rateError = (overrides: Record<string, unknown> = {}) =>
    Object.assign(new Error('rate limited'), {
        name: 'RateLimitError',
        retryAfterMs: 1000,
        limit: 2,
        remaining: 0,
        ...overrides,
    })

const items = (...indexes: number[]) => indexes.map((index) => ({ index, value: `item-${index}` }))

describe('sendChunksRightToLeft', () => {
    it('shrinks chunks from the rate-limit header without waiting', async () => {
        const sentSizes: number[] = []
        const applied: number[][] = []
        const sleeps: number[] = []

        const result = await sendChunksRightToLeft(
            items(0, 1, 2, 3, 4),
            async (chunk) => {
                sentSizes.push(chunk.length)
                if (chunk.length > 2) throw rateError({ limit: 2 })
            },
            (indices) => applied.push(indices),
            {
                policy: policy(),
                sleep: async (ms) => {
                    sleeps.push(ms)
                },
                random: () => 0,
            },
        )

        expect(sentSizes).toEqual([5, 2, 2, 1])
        expect(applied).toEqual([[3, 4], [1, 2], [0]])
        expect(sleeps).toEqual([])
        expect(result).toEqual({ applied: 5, remaining: 0, stop: null })
    })

    it('aborts after repeated zero-slot responses without progress', async () => {
        const sleeps: number[] = []
        let calls = 0

        const result = await sendChunksRightToLeft(
            items(0, 1),
            async () => {
                calls++
                throw rateError({ limit: 2, retryAfterMs: 1000 })
            },
            () => fail('should not apply rows'),
            {
                policy: policy({ maxConsecutiveNoProgress: 3 }),
                sleep: async (ms) => {
                    sleeps.push(ms)
                },
                random: () => 0,
            },
        )

        expect(calls).toBe(3)
        expect(sleeps).toEqual([1000, 1000])
        expect(result.applied).toBe(0)
        expect(result.remaining).toBe(2)
        expect(result.stop?.kind).toBe('rateLimited')
        expect(result.stop?.message).toContain('3 consecutive')
        if (result.stop?.kind === 'rateLimited') {
            expect(formatBulkStop(result.stop)).toContain('retry after 1s')
        }
    })

    it('resets no-progress tracking after a successful chunk', async () => {
        const sleeps: number[] = []
        let firstChunkFailure = true
        const sentSizes: number[] = []

        const result = await sendChunksRightToLeft(
            items(0, 1, 2, 3),
            async (chunk) => {
                sentSizes.push(chunk.length)
                if (chunk.length > 2) throw rateError({ retryAfterMs: null, limit: 2 })
                if (firstChunkFailure) {
                    firstChunkFailure = false
                    throw rateError({ retryAfterMs: 1000, limit: 2 })
                }
            },
            () => {},
            {
                policy: policy({ maxConsecutiveNoProgress: 3 }),
                sleep: async (ms) => {
                    sleeps.push(ms)
                },
                random: () => 0,
            },
        )

        expect(sentSizes).toEqual([4, 2, 2, 2])
        expect(sleeps).toEqual([1000])
        expect(result).toEqual({ applied: 4, remaining: 0, stop: null })
    })

    it('aborts when retry-after exceeds the single wait maximum', async () => {
        const sleeps: number[] = []
        let calls = 0

        const result = await sendChunksRightToLeft(
            items(0),
            async () => {
                calls++
                throw rateError({ retryAfterMs: 10_000, limit: 1 })
            },
            () => fail('should not apply rows'),
            {
                policy: policy({ maxSingleWaitMs: 5000 }),
                sleep: async (ms) => {
                    sleeps.push(ms)
                },
                random: () => 0,
            },
        )

        expect(calls).toBe(1)
        expect(sleeps).toEqual([])
        expect(result.stop?.kind).toBe('rateLimited')
        expect(result.stop?.message).toContain('exceeds maximum')
    })

    it('aborts when total wait budget would be exceeded', async () => {
        const sleeps: number[] = []
        let calls = 0

        const result = await sendChunksRightToLeft(
            items(0),
            async () => {
                calls++
                throw rateError({ retryAfterMs: 1000, limit: 1 })
            },
            () => fail('should not apply rows'),
            {
                policy: policy({ maxConsecutiveNoProgress: 5, maxTotalWaitPerChunkMs: 1500 }),
                sleep: async (ms) => {
                    sleeps.push(ms)
                },
                random: () => 0,
            },
        )

        expect(calls).toBe(2)
        expect(sleeps).toEqual([1000])
        expect(result.stop?.kind).toBe('rateLimited')
        expect(result.stop?.message).toContain('budget')
    })

    it('aborts immediately when capacity is zero', async () => {
        const sleeps: number[] = []
        let calls = 0

        const result = await sendChunksRightToLeft(
            items(0),
            async () => {
                calls++
                throw rateError({ limit: 0 })
            },
            () => fail('should not apply rows'),
            {
                policy: policy(),
                sleep: async (ms) => {
                    sleeps.push(ms)
                },
                random: () => 0,
            },
        )

        expect(calls).toBe(1)
        expect(sleeps).toEqual([])
        expect(result.stop?.kind).toBe('rateLimited')
        expect(result.stop?.message).toContain('capacity is 0')
    })

    it('uses exponential fallback backoff when retry-after is missing', async () => {
        const sleeps: number[] = []
        let calls = 0

        const result = await sendChunksRightToLeft(
            items(0),
            async () => {
                calls++
                throw rateError({ retryAfterMs: null, limit: 1 })
            },
            () => fail('should not apply rows'),
            {
                policy: policy({
                    maxConsecutiveNoProgress: 3,
                    fallbackBackoffMs: [1000, 2000],
                }),
                sleep: async (ms) => {
                    sleeps.push(ms)
                },
                random: () => 0,
            },
        )

        expect(calls).toBe(3)
        expect(sleeps).toEqual([1000, 2000])
        expect(result.stop?.kind).toBe('rateLimited')
    })

    it('non-rate-limit failure preserves completed chunks', async () => {
        const applied: number[][] = []

        const result = await sendChunksRightToLeft(
            items(0, 1, 2),
            async (chunk) => {
                if (chunk.length > 2) throw rateError({ limit: 2, retryAfterMs: null })
                if (chunk.includes('item-0')) throw Error('bad entry')
            },
            (indices) => applied.push(indices),
            { policy: policy(), sleep: async () => {}, random: () => 0 },
        )

        expect(applied).toEqual([[1, 2]])
        expect(result.applied).toBe(2)
        expect(result.remaining).toBe(1)
        expect(result.stop).toEqual({ kind: 'failed', message: 'bad entry' })
    })
})


describe('fetchAllPages', () => {
    it('follows cursors and stops on a short final page', async () => {
        const calls: Array<[string | null, number | null]> = []
        const result = await fetchAllPages<string>(
            async (after, limit) => {
                calls.push([after, limit])
                if (after === null) return ['a', 'b']
                if (after === 'b') return ['c']
                return fail(`unexpected cursor ${after}`)
            },
            { pageSize: 2, policy: policy(), sleep: async () => {}, random: () => 0 },
        )

        expect(result).toEqual({ items: ['a', 'b', 'c'], stop: null })
        expect(calls).toEqual([
            [null, null],
            ['b', 2],
        ])
    })

    it('shrinks page size from a smaller rate-limit capacity without waiting', async () => {
        const calls: Array<[string | null, number | null]> = []
        const sleeps: number[] = []
        let first = true

        const result = await fetchAllPages<string>(
            async (after, limit) => {
                calls.push([after, limit])
                if (after === null && first) {
                    first = false
                    throw rateError({ limit: 2, retryAfterMs: 1000 })
                }
                if (after === null) return ['a', 'b']
                return ['c']
            },
            {
                pageSize: 20,
                policy: policy(),
                sleep: async (ms) => {
                    sleeps.push(ms)
                },
                random: () => 0,
            },
        )

        expect(result).toEqual({ items: ['a', 'b', 'c'], stop: null })
        expect(calls).toEqual([
            [null, null],
            [null, 2],
            ['b', 2],
        ])
        expect(sleeps).toEqual([])
    })

    it('preserves partial pages after bounded rate limits', async () => {
        const sleeps: number[] = []
        const result = await fetchAllPages<string>(
            async (after) => {
                if (after === null) return ['a', 'b']
                throw rateError({ limit: 2, retryAfterMs: 1000 })
            },
            {
                pageSize: 2,
                policy: policy({ maxConsecutiveNoProgress: 2 }),
                sleep: async (ms) => {
                    sleeps.push(ms)
                },
                random: () => 0,
            },
        )

        expect(result.items).toEqual(['a', 'b'])
        expect(result.stop?.kind).toBe('rateLimited')
        expect(sleeps).toEqual([1000])
    })

    it('preserves partial pages on non-rate failure', async () => {
        const result = await fetchAllPages<string>(
            async (after) => {
                if (after === null) return ['a', 'b']
                throw Error('bad page')
            },
            { pageSize: 2, policy: policy(), sleep: async () => {}, random: () => 0 },
        )

        expect(result).toEqual({
            items: ['a', 'b'],
            stop: { kind: 'failed', message: 'bad page' },
        })
    })

    it('preserves partial pages on zero capacity', async () => {
        const result = await fetchAllPages<string>(
            async (after) => {
                if (after === null) return ['a', 'b']
                throw rateError({ limit: 0 })
            },
            { pageSize: 2, policy: policy(), sleep: async () => {}, random: () => 0 },
        )

        expect(result.items).toEqual(['a', 'b'])
        expect(result.stop?.kind).toBe('rateLimited')
        expect(result.stop?.message).toContain('capacity is 0')
    })

    it('continues until an empty page when page size is unknown', async () => {
        let call = 0
        const result = await fetchAllPages<string>(
            async () => {
                if (call++ === 0) return ['a', 'b']
                if (call === 2) return ['c', 'd']
                return []
            },
            { policy: policy(), sleep: async () => {}, random: () => 0 },
        )

        expect(result).toEqual({ items: ['a', 'b', 'c', 'd'], stop: null })
    })

    it('propagates cancellation instead of converting it to a stop', async () => {
        await expect(
            fetchAllPages<string>(async () => {
                throw new DOMException('aborted', 'AbortError')
            }),
        ).rejects.toMatchObject({ name: 'AbortError' })
    })
})

describe('retryRateLimited', () => {
    it('succeeds after bounded rate limits', async () => {
        const sleeps: number[] = []
        let attempts = 0

        const result = await retryRateLimited(
            async () => {
                attempts++
                if (attempts < 3) throw rateError({ retryAfterMs: 1000, limit: 1 })
                return 'ok'
            },
            {
                policy: policy(),
                sleep: async (ms) => {
                    sleeps.push(ms)
                },
                random: () => 0,
            },
        )

        expect(result).toEqual({ value: 'ok' })
        expect(attempts).toBe(3)
        expect(sleeps).toEqual([1000, 1000])
    })

    it('aborts after no-progress limit', async () => {
        const sleep = jest.fn(async () => {})

        const result = await retryRateLimited(
            async () => {
                throw rateError({ retryAfterMs: 1000, limit: 1 })
            },
            {
                policy: policy({ maxConsecutiveNoProgress: 2 }),
                sleep,
                random: () => 0,
            },
        )

        expect('stop' in result).toBe(true)
        if ('stop' in result) {
            expect(result.stop.kind).toBe('rateLimited')
        }
        expect(sleep).toHaveBeenCalledTimes(1)
    })
})
