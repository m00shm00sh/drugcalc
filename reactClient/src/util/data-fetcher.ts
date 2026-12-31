import { BlendEntrySchema, BlendNamesListSchema, type BlendEntry } from '../types/Blends'
import {
    CompoundInfoSchema,
    CompoundNamesListSchema,
    VariantNamesListSchema,
    type ByCompoundByVariant,
    type CompoundInfo,
    type CompoundName,
} from '../types/Compounds'
import { iso8601ToNumber } from '../types/duration'
import {
    FrequencyEntrySchema,
    FrequencyNamesWithWeightsSchema,
    type FrequencyEntry,
} from '../types/Frequencies'
import { zodNonemptyStringArraySchema } from '../types/string'
import cache from './cache'
import {
    type BulkRetryStop,
    formatBulkStop,
    fetchAllPages,
    retryRateLimited,
} from './bulkRetry'
import { requireTrue, type Nullable } from './util'

import { fetchJson } from './fetcher'

function merge<T>(remote: readonly T[], local: readonly T[], sortBy?: (a: T, b: T) => number): T[] {
    const data = [...remote, ...local]
    data.sort(sortBy)
    return data.filterDistinct()
}

const DEFAULT_PAGE_SIZE = 20

type PaginatedStringsResult = {
    items: string[]
    stop: BulkRetryStop | null
    notFound: boolean
}

function paginationQuery(after: string | null, limit: number | null): string {
    const params: string[] = []
    if (after !== null) params.push(`from=${uriEncode(after)}`)
    if (limit !== null) params.push(`limit=${limit}`)
    return params.length === 0 ? '' : `?${params.join('&')}`
}

async function fetchPaginatedStrings(
    endpoint: string,
    schema: import('zod').ZodType<readonly string[]>,
    signal?: AbortSignal,
): Promise<PaginatedStringsResult> {
    let notFound = false
    const result = await fetchAllPages<string>(
        async (after, limit) => {
            const url = endpoint + paginationQuery(after, limit)
            const page = await fetchJson(url, schema, undefined, { signal })
            if (page === undefined) {
                if (after === null) {
                    notFound = true
                    return []
                }
                throw Error(`couldn't fetch next page ${url}`)
            }
            return page
        },
        { pageSize: DEFAULT_PAGE_SIZE },
    )
    return { items: result.items, stop: result.stop, notFound }
}

async function requireCompletePaginatedStrings(
    endpoint: string,
    schema: import('zod').ZodType<readonly string[]>,
    signal?: AbortSignal,
): Promise<string[] | undefined> {
    const result = await fetchPaginatedStrings(endpoint, schema, signal)
    if (result.notFound && result.items.length === 0) return undefined
    if (result.stop !== null) {
        if (result.stop.kind === 'failed' || result.items.length === 0)
            throw Error(formatBulkStop(result.stop))
    }
    return result.items
}

export const cachedRemoteCompounds = cache(
    async (signal?: AbortSignal) =>
        (await requireCompletePaginatedStrings('/api/data/compounds', CompoundNamesListSchema, signal))
        ?? [],
    () => '',
    60000,
)
export const fetchCompounds = async (
    bcbv: ByCompoundByVariant,
    signal?: AbortSignal,
): Promise<string[]> =>
    merge(await cachedRemoteCompounds(signal), Object.keys(bcbv))

// exported for components/BlendsEditor/VariantsFetcherContext
export const cachedRemoteVariants = cache(
    async (cName: string, signal?: AbortSignal) => {
        requireTrue(!!cName, 'unexpected empty cName')
        return (await requireCompletePaginatedStrings(
            `/api/data/compounds/${uriEncode(cName)}`,
            VariantNamesListSchema,
            signal,
        )) ?? []
    },
    (s: string) => s,
    60000,
)

// we need to tell valid empty list and no such compound apart for CompoundsDeleter
export const cachedRemoteVariantsOrNull = cache(
    async (cName: string, signal?: AbortSignal) => {
        requireTrue(!!cName, 'unexpected empty cName')
        return await requireCompletePaginatedStrings(
            `/api/data/compounds/${uriEncode(cName)}`,
            VariantNamesListSchema,
            signal,
        )
    },
    (s: string) => s,
    60000,
)

// we can't error here on empty cName because it breaks components/Calc's loader
export const fetchVariants = async (
    bcbv: ByCompoundByVariant,
    cName: string,
    signal?: AbortSignal,
): Promise<string[]> =>
    cName ? merge(await cachedRemoteVariants(cName, signal), bcbv[cName] ?? []) : []

function uriEncode(s: string): string {
    return encodeURIComponent(s).replaceAll('%20', '+')
}

export const compoundPath = (cName: CompoundName, del: boolean = false) => {
    requireTrue(!!cName[0], 'invalid compound name')
    // eslint-disable-next-line prefer-const
    let [b, v] = cName.map(uriEncode)
    if (!v) v = '-'
    if (del)
        return b
    return `${b}/${v}`
}

// caching is done in types/Compounds
export async function fetchCompoundDetailsOrNull(
    cName: CompoundName,
    signal?: AbortSignal,
): Promise<Nullable<CompoundInfo>> {
    requireTrue(!!cName[0], 'invalid compound name')
    const path = compoundPath(cName)
    const response = await fetchJson(
        `/api/data/compounds/${path}`,
        CompoundInfoSchema,
        undefined,
        { signal },
    )
    if (response && !response.pctActive) response.pctActive = 1.0
    return response
}

export const cachedRemoteBlends = cache(
    async (signal?: AbortSignal) =>
        (await requireCompletePaginatedStrings('/api/data/blends', BlendNamesListSchema, signal))
        ?? [],
    () => '',
    60000,
)

export const fetchBlends = async (
    local: string[],
    signal?: AbortSignal,
): Promise<string[]> =>
    merge(await cachedRemoteBlends(signal), local)

// caching is done in types/Blends
export async function fetchBlendDetailsOrNull(
    bName: string,
    signal?: AbortSignal,
): Promise<Nullable<BlendEntry>> {
    requireTrue(!!bName, 'invalid blend name')
    const b = uriEncode(bName)
    const response = await fetchJson(
        `/api/data/blends/${b}`,
        BlendEntrySchema,
        undefined,
        { signal },
    )
    return response
}

export const cachedRemoteFrequenciesWithWeights = cache(
    async (signal?: AbortSignal) => {
        const result = await retryRateLimited(async () =>
            await fetchJson(
                '/api/data/frequencies.w',
                FrequencyNamesWithWeightsSchema,
                {},
                { signal },
            ))
        if ('stop' in result) throw Error(formatBulkStop(result.stop))
        const remote = result.value
        // sorted from backend then remapped
        return Object.fromEntries(Object.entries(remote).map(([k, v]) => [k, iso8601ToNumber(v)]))
    },
    () => '',
    60000,
)

export const fetchFrequencies = async (
    local: Record<string, number>,
    signal?: AbortSignal,
): Promise<string[]> => {
    // splice uniquely and sort
    const data = Object.entries({
        ...(await cachedRemoteFrequenciesWithWeights(signal)),
        ...local,
    })
    return data.sort((a, b) => a[1] - b[1]).map((e) => e[0])
}

// caching is done in types/Frequencies
export async function fetchFrequencyDetailsOrNull(
    fName: string,
    signal?: AbortSignal,
): Promise<Nullable<FrequencyEntry>> {
    requireTrue(!!fName, 'invalid frequency name')
    const f = uriEncode(fName)
    const response = await fetchJson(
        `/api/data/frequencies/${f}`,
        FrequencyEntrySchema,
        undefined,
        { signal },
    )
    return response
}

export const cachedTransformerNames = cache(
    async (signal?: AbortSignal) =>
        await fetchJson(
            '/api/data/transformers/names',
            zodNonemptyStringArraySchema('invalid transformer name'),
            [],
            { signal },
        ),
    () => '',
)

export const cachedTransformerFrequencies = cache(
    async (signal?: AbortSignal) =>
        await fetchJson(
            '/api/data/transformers/frequencies',
            zodNonemptyStringArraySchema('invalid transformer name'),
            [],
            { signal },
        ),
    () => '',
)
