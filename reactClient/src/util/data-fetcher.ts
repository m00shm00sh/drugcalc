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
import { requireTrue, type Nullable } from './util'

import { fetchJson } from './fetcher'

function merge<T>(remote: readonly T[], local: readonly T[], sortBy?: (a: T, b: T) => number): T[] {
    const data = [...remote, ...local]
    data.sort(sortBy)
    return data.filterDistinct()
}

export const cachedRemoteCompounds = cache(
    async (signal?: AbortSignal) =>
        await fetchJson('/api/data/compounds', CompoundNamesListSchema, [], { signal }),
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
        return await fetchJson(
            `/api/data/compounds/${uriEncode(cName)}`,
            VariantNamesListSchema,
            [],
            { signal },
        )
    },
    (s: string) => s,
    60000,
)

// we need to tell valid empty list and no such compound apart for CompoundsDeleter
export const cachedRemoteVariantsOrNull = cache(
    async (cName: string, signal?: AbortSignal) => {
        requireTrue(!!cName, 'unexpected empty cName')
        return await fetchJson(
            `/api/data/compounds/${uriEncode(cName)}`,
            VariantNamesListSchema,
            undefined,
            { signal },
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
        await fetchJson('/api/data/blends', BlendNamesListSchema, [], { signal }),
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
        const remote = await fetchJson(
            '/api/data/frequencies.w',
            FrequencyNamesWithWeightsSchema,
            {},
            { signal },
        )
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
