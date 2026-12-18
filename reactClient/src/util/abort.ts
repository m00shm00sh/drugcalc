export function createAbortError(message: string, name: 'AbortError' | 'TimeoutError' = 'AbortError'): Error {
    if (typeof DOMException !== 'undefined')
        return new DOMException(message, name)
    const error = new Error(message)
    error.name = name
    return error
}

export function isCancellationError(error: unknown): boolean {
    if (typeof error !== 'object' || error === null || !('name' in error))
        return false
    const name = (error as { name?: unknown }).name
    return name === 'AbortError' || name === 'TimeoutError'
}

export function abortReason(signal: AbortSignal): Error {
    const reason: unknown = signal.reason
    if (reason instanceof Error)
        return reason
    const error = createAbortError('The operation was aborted')
    if (reason !== undefined)
        error.message = String(reason)
    return error
}

export function throwIfAborted(signal?: AbortSignal): void {
    if (signal?.aborted)
        throw abortReason(signal)
}

export function cancellationError(error: unknown, signal?: AbortSignal): Error | undefined {
    if (signal?.aborted)
        return abortReason(signal)
    if (!isCancellationError(error))
        return undefined
    if (error instanceof Error)
        return error
    const name = (error as { name?: unknown }).name === 'TimeoutError' ? 'TimeoutError' : 'AbortError'
    return createAbortError('The operation was aborted', name)
}
