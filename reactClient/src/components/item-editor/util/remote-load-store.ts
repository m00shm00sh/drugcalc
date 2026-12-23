import type { SetStateAction } from 'react'
import type {
    ArrayPath,
    FieldArray,
    FieldValues,
    Path,
    UseFieldArrayRemove,
    UseFieldArrayUpdate,
    UseFormReturn,
} from 'react-hook-form'
import type { Selectable } from '../../../types/Selectable'
import { awaitAllWithBackpressure, toThunk } from '../../../util/awaitAllWithBackpressure'
import {
    type BulkRetryOptions,
    type BulkRetryStop,
    formatBulkStop,
    retryRateLimited,
    sendChunksRightToLeft,
} from '../../../util/bulkRetry'
import type { Invalidatable } from '../../../util/cache'
import { del, NO_RESPONSE, postJson } from '../../../util/fetcher'
import { type Nullable, requireTrue } from '../../../util/util'

type RHFKey1<FormContainer> = keyof FormContainer & ArrayPath<FormContainer>
type RHFKey<FormContainer> = RHFKey1<FormContainer> & Path<FormContainer>

export function selectedItemsFromRemoteFormLoader<
    FormContainer extends FieldValues,
    FormRow extends FieldArray<FormContainer, RHFKey1<FormContainer>> & Selectable,
>(
    formMethods: UseFormReturn<FormContainer>,
    arrayKey: RHFKey<FormContainer>,
    fetchDetailsOrUndefined: (data: FormRow) => Promise<Nullable<FormRow>>,
    errorKeys: (index: number) => Path<FormContainer>[],
    resetValues: (incoming: FormRow) => FormRow,
    updater: UseFieldArrayUpdate<FormContainer, typeof arrayKey>,
    concurrencyLimit: number = 2,
): () => Promise<void> {
    const loader = async (data: FormRow[]): Promise<readonly Nullable<FormRow>[]> =>
        awaitAllWithBackpressure(
            data.map((e) => (e.selected ? () => fetchDetailsOrUndefined(e) : toThunk(e))),
            concurrencyLimit,
        )

    const lastComponent = (s: string) => s.substring(s.lastIndexOf('.') + 1)

    return async () => {
        const { getValues, setError, clearErrors } = formMethods
        const data = getValues(arrayKey)
        const newData = await loader(data)
        for (const [i, d] of newData.entries()) {
            if (!data[i]?.selected) continue
            if (d === undefined) {
                for (const ek of errorKeys(i)) {
                    setError(ek, {
                        message: `couldn't fetch ${lastComponent(ek)}`,
                    })
                }
                updater(i, resetValues(data[i]))
            } else {
                for (const ek of errorKeys(i)) {
                    clearErrors(ek)
                }
                d.selected = false
                updater(i, d)
            }
        }
    }
}

export function selectedItemsToRemoteSender<
    FormContainer extends FieldValues,
    Row extends object & Selectable,
    V extends object,
    RequestBody extends Record<string, V>,
>(
    formMethods: UseFormReturn<FormContainer>,
    remover: UseFieldArrayRemove,
    arrayKey: RHFKey<FormContainer>,
    mapEncoder: (rows: Row[]) => RequestBody,
    postEndpoint: string,
    setLocalStorage: (map: SetStateAction<RequestBody>) => void,
    toRemote: boolean,
    auth: Nullable<string>,
    retryOptions: BulkRetryOptions = {},
): (rows: Row[]) => Promise<void> {
    return async (rows: Row[]) => {
        const { setError } = formMethods
        const selectedRows = rows
            .map((e, i) => [e, i] as [Row, number])
            .filter((e) => !toRemote || e[0].selected)
        if (toRemote) {
            requireTrue(!!auth, 'specify auth token')
            const result = await sendChunksRightToLeft(
                selectedRows.map(([value, index]) => ({ value, index })),
                async (chunkRows) => {
                    const map = mapEncoder(chunkRows)
                    await postJson(postEndpoint, NO_RESPONSE, map, {
                        Authorization: `Bearer ${auth}`,
                    })
                },
                remover,
                retryOptions,
            )
            if (result.stop !== null) {
                const prefix =
                    result.applied > 0
                        ? `partial: applied ${result.applied}, remaining ${result.remaining}; `
                        : ''
                setError(arrayKey, { message: prefix + formatBulkStop(result.stop) })
            }
        } else setLocalStorage(mapEncoder(selectedRows.map((e) => e[0])))
    }
}

export function selectedItemsOnRemoteDeleter<
    FormContainer extends FieldValues,
    FormRow extends object & FieldArray<FormContainer, RHFKey1<FormContainer>> & Selectable,
>(
    formMethods: UseFormReturn<FormContainer>,
    remover: UseFieldArrayRemove,
    arrayKey: RHFKey<FormContainer>,
    errorKeys: (index: number) => Path<FormContainer>[],
    delEndpoint: string,
    pathEncoder: (row: FormRow) => string,
    invalidatable: Invalidatable | readonly Invalidatable[],
    auth: Nullable<string>,
    concurrencyLimit: number = 2,
    retryOptions: BulkRetryOptions = {},
): (rows: FormRow[]) => Promise<void> {
    let abortStop: BulkRetryStop | null = null

    const didDeleteOrUndefined = async (e: FormRow, path: string) => {
        if (abortStop !== null) return undefined
        const result = await retryRateLimited(
            async () => await del(path, auth ?? '[$invalid$]'),
            retryOptions,
        )
        if ('stop' in result) {
            if (result.stop.kind === 'rateLimited') {
                abortStop = result.stop
                return undefined
            }
            throw Error(result.stop.message)
        }
        return result.value ? e : undefined
    }

    const loader = async (data: FormRow[]): Promise<readonly Nullable<FormRow>[]> =>
        awaitAllWithBackpressure(
            data.map((e) => {
                if (!e.selected) return toThunk(e)
                const path = pathEncoder(e)
                return () => didDeleteOrUndefined(e, `${delEndpoint}/${path}`)
            }),
            concurrencyLimit,
        )

    return async () => {
        const { getValues, setError, clearErrors } = formMethods
        const data = getValues(arrayKey)
        abortStop = null
        const newData = await loader(data)
        const removeQ: number[] = []
        for (const [i, d] of newData.entries()) {
            if (!data[i]?.selected) continue
            if (d === undefined) {
                for (const ek of errorKeys(i)) {
                    setError(ek, {
                        message: `couldn't delete`,
                    })
                }
            } else {
                for (const ek of errorKeys(i)) {
                    clearErrors(ek)
                }
                removeQ.push(i)
            }
        }
        if (removeQ.length > 0) {
            remover(removeQ)
            if (Array.isArray(invalidatable))
                invalidatable.forEach((e: Invalidatable) => {
                    e.invalidateAll()
                })
            else (<Invalidatable>invalidatable).invalidateAll()
        }
        const stop = abortStop
        if (stop !== null) {
            const removed = new Set(removeQ)
            const remaining = data
                .map((e: FormRow, i: number) => e.selected && !removed.has(i))
                .filter(Boolean).length
            const prefix =
                removeQ.length > 0
                    ? `partial: deleted ${removeQ.length}, remaining ${remaining}; `
                    : ''
            setError(arrayKey, { message: prefix + formatBulkStop(stop) })
        }
    }
}
