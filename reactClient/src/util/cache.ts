import { abortReason, isCancellationError, throwIfAborted } from './abort'

// setTimeout uses a signed 32-bit delay; larger values fire immediately.
export const DEFAULT_WRITE_EXPIRE_AFTER_MSEC = 2 ** 31 - 1

export type Invalidatable = {
    invalidateAll: () => undefined
    readonly writeExpireAfterMsec: number
}
type CacheableAsyncFunction<R, T extends unknown[]> =
    (...args: [...T, AbortSignal?]) => Promise<R>
type InvalidatableAsyncFunction<R, T extends unknown[]> =
    Invalidatable & CacheableAsyncFunction<R, T>

export default function cache<R, T extends unknown[]>(
    func: CacheableAsyncFunction<R, T>,
    keyHasher: (...args: [...T]) => string,
    writeExpireAfterMsec: number = DEFAULT_WRITE_EXPIRE_AFTER_MSEC,
): InvalidatableAsyncFunction<R, T> {
    type CacheEntry = {
        inserted: number
        future: Promise<R>
        invalidatorID: number | NodeJS.Timeout
    }
    const resultCache = new Map<string, CacheEntry>()

    const invalidateEntry = (hashedK: string, future: Promise<R>) => {
        const e = resultCache.get(hashedK)
        if (e === undefined || e.future !== future)
            return
        clearTimeout(e.invalidatorID)
        resultCache.delete(hashedK)
    }

    const awaitWithSignal = async (future: Promise<R>, signal?: AbortSignal): Promise<R> => {
        throwIfAborted(signal)
        if (signal === undefined)
            return await future
        return await new Promise<R>((resolve, reject) => {
            let settled = false
            const cleanup = () => signal.removeEventListener('abort', onAbort)
            const settle = (action: () => void) => {
                if (settled) return
                settled = true
                cleanup()
                action()
            }
            const onAbort = () => settle(() => reject(abortReason(signal)))
            signal.addEventListener('abort', onAbort, { once: true })
            future.then(
                (value) => settle(() => resolve(value)),
                (error: unknown) => settle(() => reject(error)),
            )
        })
    }

    const callable = async (...allArgs: [...T, AbortSignal?]): Promise<R> => {
        const lastArg = allArgs[allArgs.length - 1]
        const signal = lastArg instanceof AbortSignal ? lastArg : undefined
        const args = (lastArg === undefined || signal !== undefined
            ? allArgs.slice(0, -1)
            : allArgs) as [...T]

        throwIfAborted(signal)
        const hashedK = keyHasher(...args)
        const e = resultCache.get(hashedK)
        const now = Date.now()
        if (e === undefined || now - e.inserted > writeExpireAfterMsec) {
            const future = func(...args, signal)
            if (signal !== undefined) {
                const onAbort = () => invalidateEntry(hashedK, future)
                signal.addEventListener('abort', onAbort, { once: true })
                future.then(
                    () => signal.removeEventListener('abort', onAbort),
                    () => signal.removeEventListener('abort', onAbort),
                )
            }
            future.catch((error: unknown) => {
                if (signal?.aborted || isCancellationError(error))
                    invalidateEntry(hashedK, future)
            })
            resultCache.set(hashedK, {
                future,
                inserted: now,
                invalidatorID: setTimeout(
                    (k: string) => {
                        const now = Date.now()
                        const entry = resultCache.get(k)
                        if (entry === undefined || now - entry.inserted < writeExpireAfterMsec) return
                        resultCache.delete(k)
                    },
                    writeExpireAfterMsec,
                    hashedK,
                )
            })
            return await awaitWithSignal(future, signal)
        }

        return await awaitWithSignal(e.future, signal)
    }

    callable.invalidateAll = () => {
        resultCache.forEach((v) => {
            clearTimeout(v.invalidatorID)
        })
        resultCache.clear()
    }
    callable.writeExpireAfterMsec = writeExpireAfterMsec
    return callable as InvalidatableAsyncFunction<R, T>
}
