import { z } from 'zod'
import { fetchBlendDetailsOrNull } from '../util/data-fetcher'
import { setIf } from '../util/filter-setif'
import cache from '../util/cache'
import { fieldsToMap, mapToFields } from '../util/reshaper'
import type { Nullable } from '../util/util'
import {
    compoundNameOf,
    packCompoundName,
    uniqueCompoundNamesRefiner,
    unpackCompoundName,
} from './Compounds'
import { SelectableSchema } from './Selectable'
import { AvailableVXsCacheSchema, zodNonemptyStringSchema } from './string'
import { zodSuperRefinerForUniqueArray } from './uniqueArray'
import { zodPositiveNumberSchema } from './number'

export const BlendNamesListSchema = z.readonly(z.array(z.string()))
export type BlendNamesList = z.infer<typeof BlendNamesListSchema>

const BlendComponentsMapSchema = z.record(z.string(), z.number().gt(0))
    .superRefine((data, ctx) => {
        if (Object.keys(data).length < 2)
            ctx.addIssue('not enough components')
    })
type BlendComponentsMap = z.infer<typeof BlendComponentsMapSchema>

export const BlendEntrySchema = z.object({
    note: z.string().optional(),
    components: BlendComponentsMapSchema,
})
export type BlendEntry = z.infer<typeof BlendEntrySchema>

export const BlendsMapSchema = z.record(
    zodNonemptyStringSchema('invalid blend name'),
    BlendEntrySchema,
)
export type BlendsMap = z.infer<typeof BlendsMapSchema>

export const BlendEditorComponentRowSchema = z
    .object({
        compound: z.string().nonempty('select a compound'),
        variant: z.string().optional(),
        dose: zodPositiveNumberSchema('dose'),
    })
    .extend(SelectableSchema.shape)
    .extend(AvailableVXsCacheSchema.shape)

export type BlendEditorComponentRow = z.infer<typeof BlendEditorComponentRowSchema>

export const blendComponentRowInit = () =>
    ({
        compound: '',
        dose: undefined, // use undef to force placeholder value
    }) as Partial<BlendEditorComponentRow> as BlendEditorComponentRow

export const BlendEditorRowSchema = z
    .object({
        blend: zodNonemptyStringSchema('invalid blend name'),
        note: z.string().optional(),
        components: z
            .array(BlendEditorComponentRowSchema)
            .superRefine(
                uniqueCompoundNamesRefiner((names: readonly string[]) =>
                    names.length < 2 ? 'not enough distinct components' : '',
                ),
            ),
    })
    .extend(SelectableSchema.shape)

export type BlendEditorRow = z.infer<typeof BlendEditorRowSchema>

export const blendRowInit = () =>
    ({
        blend: '',
        components: [blendComponentRowInit()],
    }) as BlendEditorRow

export const BlendEditorDataContainerSchema = z.object({
    blends: z.array(BlendEditorRowSchema).superRefine(
        zodSuperRefinerForUniqueArray(
            (b: BlendEditorRow) => b.blend,
            () => [['blend', 'Blend respecified']],
        ),
    ),
})

export type BlendEditorDataContainer = z.infer<typeof BlendEditorDataContainerSchema>

const componentFieldsToMap = (fields: BlendEditorComponentRow[]): BlendComponentsMap =>
    fieldsToMap(
        fields,
        (r) => packCompoundName(compoundNameOf(r)),
        (r) => r.dose,
    )

export const blendEditorFieldsToMap = (fields: BlendEditorRow[]): BlendsMap =>
    fieldsToMap(
        fields,
        (r) => r.blend,
        (r) => {
            const e: BlendEntry = {
                components: componentFieldsToMap(r.components),
            }
            setIf(e, 'note', r.note)
            return e
        },
    )

export const componentMapToFields = (map: BlendComponentsMap): BlendEditorComponentRow[] =>
    mapToFields(
        map,
        (k) => {
            const o: Partial<BlendEditorComponentRow> = {}
            const [compound, variant] = unpackCompoundName(k)
            o.compound = compound
            setIf(o, 'variant', variant)
            return o
        },
        (v, o) => {
            o.dose = v
            return o as BlendEditorComponentRow
        },
    )

export const blendMapToEditorFields = (map: BlendsMap): BlendEditorRow[] =>
    mapToFields(
        map,
        (k) => ({ blend: k }) as Partial<BlendEditorRow>,
        (v, o) => {
            setIf(o, 'note', v.note)
            o.components = componentMapToFields(v.components)
            return o as BlendEditorRow
        },
    )

const fetchDetails = cache(
    async (b: string, signal?: AbortSignal) => await fetchBlendDetailsOrNull(b, signal),
    (s) => s,
    60000,
)

export const loadBlendDetailsFromRemote = async (
    row: BlendEditorRow,
    signal?: AbortSignal,
): Promise<Nullable<BlendEditorRow>> =>
    fetchDetails(row.blend, signal).then((b?: BlendEntry): Nullable<BlendEditorRow> => {
        if (!b) return undefined
        const o: BlendEditorRow = { ...row }
        setIf(o, 'note', b.note)
        o.components = componentMapToFields(b.components)
        return o
    })

export const BlendDeleterRowSchema = z.object({
    blend: zodNonemptyStringSchema()
})
    .extend(SelectableSchema.shape)

export type BlendDeleterRow = z.infer<typeof BlendDeleterRowSchema>

export const blendDeleterRowInit = (): BlendDeleterRow => ({
    blend: '',
})

export const BlendDeleterDataContainerSchema = z.object({
    blends: z.array(BlendDeleterRowSchema)
        .superRefine(zodSuperRefinerForUniqueArray(
            (b: BlendDeleterRow) => b.blend,
            () => [['blend', 'Blend respecified']],
        ))
})
export type BlendDeleterDataContainer = z.infer<typeof BlendDeleterDataContainerSchema>
