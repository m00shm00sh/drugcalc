import { beforeEach, describe, expect, it } from '@jest/globals'
import fetchMock from 'jest-fetch-mock'
import { z } from 'zod'
import { del, fetchJson, NO_RESPONSE, postJson, RateLimitError } from '../../src/util/fetcher'
import {
    checkHeaders,
    checkParams,
    lastCallParams,
    mockNextFetch,
    mockNextFetch404,
    mockNextFetchFail,
    mockNextFetchHardFail,
    resetMock,
} from '../__fetch_utils'

const mockNextFetch429 = () => {
    fetchMock.mockOnce(
        async () =>
            ({
                status: 429,
                headers: new Headers({
                    'Retry-After': '3',
                    'X-RateLimit-Limit': '10',
                    'X-RateLimit-Remaining': '0',
                }),
            }) as any,
    )
}

describe('fetchJson', () => {
    const zStoN = z.record(z.string(), z.number())
    it('should accept json', async () => {
        mockNextFetch404()
        await fetchJson('', zStoN)
        checkHeaders({ Accept: 'application/json' })
    })
    it('should throw error on non-404 failed request', async () => {
        mockNextFetchFail(499)
        await expect(() => fetchJson('', zStoN)).rejects.toThrow("couldn't fetch")
    })
    it('should return object on 404', async () => {
        mockNextFetch404()
        const o = await fetchJson('', zStoN, { a: 1 })
        expect(o).toEqual({ a: 1 })
    })
    it('should return invocation result on 404', async () => {
        mockNextFetch404()
        const o = await fetchJson('', zStoN, () => ({ a: 2 }))
        expect(o).toEqual({ a: 2 })
    })
    it('should return function result on hard fail', async () => {
        mockNextFetchHardFail('network down')
        const o = await fetchJson('', zStoN, () => ({ a: 3 }))
        expect(o).toEqual({ a: 3 })
    })
    it('should return undefined on hard fail with no fallback', async () => {
        mockNextFetchHardFail('network down')
        const o = await fetchJson('', zStoN)
        expect(o).toBeUndefined()
    })
    it('should return object on server fail', async () => {
        mockNextFetchHardFail('a')
        const o = await fetchJson('', zStoN, { a: 1 })
        expect(o).toEqual({ a: 1 })
    })
    it('should reject invalid object', async () => {
        mockNextFetch([])
        await expect(() => fetchJson('', zStoN)).rejects.toThrow('invalid_type')
    })
    it('should return valid object', async () => {
        const io = { a: 1 }
        mockNextFetch(io)
        const oo = await fetchJson('', zStoN)
        expect(oo).toEqual(io)
    })
})

describe('postJson', () => {
    it('should use POST method', async () => {
        mockNextFetch({})
        await postJson('', NO_RESPONSE, {})
        checkParams('method', (p) => expect(p).toBe('POST'))
    })
    it('should send and accept json', async () => {
        mockNextFetch({})
        await postJson('', NO_RESPONSE, {})
        checkHeaders({
            accept: 'application/json',
            'content-type': 'application/json',
        })
    })
    it('should send auxiliary headers', async () => {
        mockNextFetch({})
        const auxHdrs = {
            Hello: 'world ! ',
            foo: 'bar fred',
        }
        await postJson('', NO_RESPONSE, {}, auxHdrs)
        checkHeaders(auxHdrs)
    })
    it('should error on 404', async () => {
        mockNextFetch404()
        await expect(() => postJson('', NO_RESPONSE, {})).rejects.toThrow("couldn't post")
    })
    it('should expose rate-limit headers on 429', async () => {
        mockNextFetch429()
        await expect(() => postJson('', NO_RESPONSE, {})).rejects.toMatchObject({
            name: 'RateLimitError',
            retryAfterMs: 3000,
            limit: 10,
            remaining: 0,
        })
    })
    it('should return undefined when body schema is NO_RESPONSE', async () => {
        mockNextFetch([1])
        await expect(() => postJson('', NO_RESPONSE, {})).resolves.toBeUndefined()
    })
    const zStoN = z.record(z.string(), z.number())
    it('should reject invalid object', async () => {
        mockNextFetch([])
        await expect(() => postJson('', zStoN, {})).rejects.toThrow('invalid_type')
    })
    it('should return valid object', async () => {
        const io = { a: 1 }
        mockNextFetch(io)
        const oo = await postJson('', zStoN, {})
        expect(oo).toEqual(io)
    })
})

describe('del', () => {
    /* TODO: mocked fetch is sensitive to stale mock value here (and only here) and this reset is necessary;
     *       figure out why
     */
    beforeEach(resetMock)

    it('should error if no bearer', async () => {
        mockNextFetch404()
        await expect(() => del('', '')).rejects.toThrow('missing bearer')
    })
    it('should use DELETE method', async () => {
        mockNextFetch({})
        await del('', 'a')
        checkParams('method', (p) => expect(p).toBe('DELETE'))
    })
    it('should set Authorization: Bearer header', async () => {
        mockNextFetch({})
        await del('', 'aa bb')
        checkHeaders({ Authorization: 'Bearer aa bb' })
    })
    it('should error on non-404 4xx', async () => {
        mockNextFetchFail(499)
        await expect(() => del('', 'a')).rejects.toThrow("couldn't delete")
    })
    it('should expose rate-limit headers on 429', async () => {
        mockNextFetch429()
        await expect(() => del('', 'a')).rejects.toBeInstanceOf(RateLimitError)
    })
    it('should return false on 404', async () => {
        mockNextFetch404()
        expect(await del('', 'a')).toBe(false)
    })
    it('should return true on success', async () => {
        mockNextFetch({})
        expect(await del('', 'a')).toBe(true)
    })
})

describe('cancellation', () => {
    beforeEach(resetMock)

    const zStoN = z.record(z.string(), z.number())

    it('propagates an abort signal and rejects with AbortError on abort', async () => {
        fetchMock.mockOnce(() => new Promise(() => {}))
        const controller = new AbortController()
        const promise = fetchJson('', zStoN, undefined, { signal: controller.signal })
        const fetchSignal = lastCallParams().signal as AbortSignal
        expect(fetchSignal).toBeInstanceOf(AbortSignal)
        expect(fetchSignal.aborted).toBe(false)

        controller.abort()

        expect(fetchSignal.aborted).toBe(true)
        await expect(promise).rejects.toMatchObject({ name: 'AbortError' })
    })

    it('rejects immediately when given an already-aborted signal', async () => {
        const controller = new AbortController()
        controller.abort()

        await expect(
            fetchJson('', zStoN, undefined, { signal: controller.signal }),
        ).rejects.toMatchObject({ name: 'AbortError' })
        expect(fetchMock).not.toHaveBeenCalled()
    })

    it('times out stalled requests and aborts fetch', async () => {
        fetchMock.mockOnce(() => new Promise(() => {}))
        const promise = fetchJson('', zStoN, undefined, { timeoutMs: 10 })
        const fetchSignal = lastCallParams().signal as AbortSignal

        await expect(promise).rejects.toMatchObject({ name: 'TimeoutError' })
        expect(fetchSignal.aborted).toBe(true)
    })

    it('propagates cancellation through postJson', async () => {
        fetchMock.mockOnce(() => new Promise(() => {}))
        const controller = new AbortController()
        const promise = postJson('', NO_RESPONSE, {}, {}, { signal: controller.signal })

        controller.abort()

        await expect(promise).rejects.toMatchObject({ name: 'AbortError' })
    })

    it('propagates cancellation through del instead of returning false', async () => {
        fetchMock.mockOnce(() => new Promise(() => {}))
        const controller = new AbortController()
        const promise = del('', 'a', { signal: controller.signal })

        controller.abort()

        await expect(promise).rejects.toMatchObject({ name: 'AbortError' })
    })
})
