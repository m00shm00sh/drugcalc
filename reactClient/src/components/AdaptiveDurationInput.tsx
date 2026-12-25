import { useEffect, useMemo, useRef, useState } from 'react'
import type { ReactElement } from 'react'
import { useController, type FieldPath } from 'react-hook-form'
import type { CalcRequestDataContainer } from '../types/Calc'
import {
    displayToQuarterDays,
    partsToQuarterDays,
    quarterDaysToDisplay,
    splitQuarterDays,
    QUARTER_DAYS_PER_DAY,
    QUARTER_DAYS_PER_WEEK,
    QUARTER_DAYS_PER_YEAR,
} from '../types/duration'
import { FormInput } from './FormField'
import { ErrorMessage } from './widgets/ErrorMessage'
import { Flex } from './widgets/RowCol'

type Unit = 'y' | 'w' | 'd'
const UNITS: readonly Unit[] = ['y', 'w', 'd']
const UNIT_ARIA: Record<Unit, string> = {
    y: 'years',
    w: 'weeks',
    d: 'days',
}
const ADD_LABELS: Record<Unit, string> = {
    y: '+ year',
    w: '+ week',
    d: '+ day',
}

type ParsedValue =
    | { kind: 'empty' }
    | { kind: 'coarse'; q: number }
    | { kind: 'legacy' }

const parseValue = (value: string): ParsedValue => {
    if (value === '') return { kind: 'empty' }
    const q = displayToQuarterDays(value)
    return q === null ? { kind: 'legacy' } : { kind: 'coarse', q }
}

const revealForValue = (parsed: ParsedValue, current: Set<Unit>): Set<Unit> => {
    if (parsed.kind === 'legacy') return current
    if (parsed.kind === 'empty') {
        if (current.size > 0) return current
        return new Set(['w'])
    }
    const parts = splitQuarterDays(parsed.q)
    const next = new Set(current)
    if (parts.years > 0) next.add('y')
    if (parts.weeks > 0) next.add('w')
    if (parts.days > 0) next.add('d')
    if (next.size === 0) next.add('w')
    return next
}

const formatUnitValue = (
    unit: Unit,
    parsed: ParsedValue,
    drafts: Partial<Record<Unit, string>>,
): string => {
    if (drafts[unit] !== undefined) return drafts[unit] ?? ''
    if (parsed.kind === 'empty') return ''
    if (parsed.kind === 'legacy') return ''
    const parts = splitQuarterDays(parsed.q)
    if (unit === 'y') return parts.years.toString()
    if (unit === 'w') return parts.weeks.toString()
    return Number(parts.days.toFixed(2)).toString()
}

type StepGroup = {
    name: string
    delta: number
    format: string
}

const stepGroupsFor = (q: number): { label: string; groups: StepGroup[] } => {
    if (q === 0) {
        return {
            label: 'default step 1w',
            groups: [{ name: 'week', delta: QUARTER_DAYS_PER_WEEK, format: '1w' }],
        }
    }
    if (q >= QUARTER_DAYS_PER_YEAR) {
        return {
            label: 'default step 1w',
            groups: [
                { name: 'year', delta: QUARTER_DAYS_PER_YEAR, format: '1y' },
                { name: 'week', delta: QUARTER_DAYS_PER_WEEK, format: '1w' },
            ],
        }
    }
    if (q >= QUARTER_DAYS_PER_WEEK) {
        return {
            label: 'default step 1w',
            groups: [{ name: 'week', delta: QUARTER_DAYS_PER_WEEK, format: '1w' }],
        }
    }
    if (q >= QUARTER_DAYS_PER_DAY) {
        return {
            label: 'default step 1d',
            groups: [{ name: 'day', delta: QUARTER_DAYS_PER_DAY, format: '1d' }],
        }
    }
    return {
        label: 'default step 0.25d',
        groups: [{ name: 'quarter-day', delta: 1, format: '0.25d' }],
    }
}

type AdaptiveDurationInputProps = {
    name: string
    label: string
    blockClasses?: readonly string[]
}

export const AdaptiveDurationInput = ({
    name,
    label,
    blockClasses,
}: AdaptiveDurationInputProps): ReactElement => {
    const { field, fieldState } = useController<CalcRequestDataContainer>({
        name: name as FieldPath<CalcRequestDataContainer>,
    })
    const rawValue = typeof field.value === 'string' ? field.value : ''
    const parsed = useMemo(() => parseValue(rawValue), [rawValue])
    const [revealed, setRevealed] = useState<Set<Unit>>(() =>
        revealForValue(parseValue(rawValue), new Set()),
    )
    const [drafts, setDrafts] = useState<Partial<Record<Unit, string>>>({})
    const [pendingFocus, setPendingFocus] = useState<Unit | null>(null)
    const inputRefs = useRef<Partial<Record<Unit, HTMLInputElement | null>>>({})

    useEffect(() => {
        setRevealed((prev) => {
            const next = revealForValue(parsed, prev)
            if (next.size === prev.size && [...next].every((unit) => prev.has(unit)))
                return prev
            return next
        })
    }, [parsed])

    useEffect(() => {
        if (pendingFocus === null) return
        inputRefs.current[pendingFocus]?.focus()
        setPendingFocus(null)
    }, [pendingFocus, revealed])

    const q = parsed.kind === 'coarse' ? parsed.q : 0
    const tier = stepGroupsFor(q)

    const applyQuarterDays = (nextQ: number) => {
        const clamped = Math.max(0, Math.round(nextQ))
        const parts = splitQuarterDays(clamped)
        setDrafts({})
        setRevealed((prev) => {
            const next = new Set(prev)
            if (parts.years > 0) next.add('y')
            if (parts.weeks > 0) next.add('w')
            if (parts.days > 0) next.add('d')
            if (next.size === 0) next.add('w')
            return next
        })
        field.onChange(quarterDaysToDisplay(clamped))
    }

    const updateSegment = (unit: Unit, raw: string) => {
        const nextDrafts = { ...drafts, [unit]: raw }
        setDrafts(nextDrafts)
        const numberFor = (u: Unit): number => {
            const text = nextDrafts[u] !== undefined
                ? nextDrafts[u]
                : formatUnitValue(u, parsed, {})
            const n = Number(text)
            return Number.isFinite(n) ? n : 0
        }
        const nextQ = partsToQuarterDays({
            years: Math.round(numberFor('y')),
            weeks: Math.round(numberFor('w')),
            days: numberFor('d'),
        })
        setRevealed((prev) => {
            const next = new Set(prev)
            const p = splitQuarterDays(nextQ)
            if (p.years > 0) next.add('y')
            if (p.weeks > 0) next.add('w')
            if (p.days > 0) next.add('d')
            return next
        })
        if (nextQ === 0 && raw.trim() === '') field.onChange('')
        else field.onChange(quarterDaysToDisplay(nextQ))
    }

    const blurSegment = (unit: Unit) => {
        setDrafts((prev) => {
            if (prev[unit] === undefined) return prev
            const next = { ...prev }
            delete next[unit]
            return next
        })
        field.onBlur()
    }

    if (parsed.kind === 'legacy') {
        return (
            <FormInput<CalcRequestDataContainer>
                type="text"
                label={label}
                blockClasses={blockClasses}
                value={rawValue}
                onChange={(e) => field.onChange(e.currentTarget.value)}
                onBlur={() => field.onBlur()}
                error={fieldState.error?.message}
                inpClasses={['duration-legacy-input']}
                inputProps={{
                    'aria-label': `${label} precise duration`,
                    'data-duration-field': name,
                }}
            />
        )
    }

    const missingUnits = UNITS.filter((unit) => !revealed.has(unit))

    return (
        <Flex dir="col" auxClasses={blockClasses}>
            <label>{label}</label>
            <div className="duration-control" data-duration-field={name}>
                <div className="duration-segments">
                    {UNITS.filter((unit) => revealed.has(unit)).map((unit) => (
                        <span className="duration-segment" key={unit}>
                            <FormInput<CalcRequestDataContainer>
                                type="text"
                                name={undefined}
                                showError={false}
                                inputRef={(el) => {
                                    inputRefs.current[unit] = el
                                }}
                                value={formatUnitValue(unit, parsed, drafts)}
                                placeholder={unit === 'd' ? '0.25' : '0'}
                                onChange={(e) => updateSegment(unit, e.currentTarget.value)}
                                onBlur={() => blurSegment(unit)}
                                inpClasses={['duration-segment-input']}
                                blockClasses={['duration-segment-field']}
                                inputProps={{
                                    inputMode: unit === 'd' ? 'decimal' : 'numeric',
                                    'aria-label': `${label} ${UNIT_ARIA[unit]}`,
                                    'data-duration-unit': unit,
                                }}
                            />
                            <span className="duration-segment-unit">{unit}</span>
                        </span>
                    ))}
                </div>
                <div className="duration-steps">
                    {tier.groups.map((group) => (
                        <div className="duration-step-group" key={group.name}>
                            <span className="duration-step-label">{group.name}</span>
                            <button
                                type="button"
                                className="duration-step-btn"
                                aria-label={`${label} minus ${group.format}`}
                                onClick={() => applyQuarterDays(q - group.delta)}
                            >
                                −{group.format}
                            </button>
                            <button
                                type="button"
                                className="duration-step-btn"
                                aria-label={`${label} plus ${group.format}`}
                                onClick={() => applyQuarterDays(q + group.delta)}
                            >
                                +{group.format}
                            </button>
                        </div>
                    ))}
                </div>
                {missingUnits.length > 0 && (
                    <div className="duration-add">
                        {missingUnits.map((unit) => (
                            <button
                                type="button"
                                className="duration-add-btn"
                                key={unit}
                                onClick={() => {
                                    setRevealed((prev) => new Set(prev).add(unit))
                                    setPendingFocus(unit)
                                }}
                            >
                                {ADD_LABELS[unit]}
                            </button>
                        ))}
                    </div>
                )}
                <div className="duration-footer">
                    <span className="duration-preview">
                        {rawValue === '' ? '—' : rawValue}
                    </span>
                    <span className="duration-tier">{tier.label}</span>
                </div>
            </div>
            <ErrorMessage text={fieldState.error?.message} />
        </Flex>
    )
}
