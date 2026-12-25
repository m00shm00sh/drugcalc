import { z } from 'zod'

// Display durations use year/week/day (with quarter-day day fractions) plus legacy h/m/s.
const DURATION_RX =
    /^(?=\d)(?:\d+y)?(?:\d+w)?(?:\d+(?:\.(?:25|5|75))?d)?(?:\d+h)?(?:\d+m)?(?:\d+s)?$/
const DISPLAY_TOKEN_RX = /(\d+(?:\.(?:25|5|75))?)([ywdhms])/g
const DISPLAY_UNIT_SECONDS = {
    y: 52 * 7 * 86400,
    w: 7 * 86400,
    d: 86400,
    h: 3600,
    m: 60,
    s: 1,
} as const

// hrs=[3] mins=[4] secs=[5]
const ISO8601_TIME_RX = RegExp(
    '^PT(' +
        '(?!$)' +
        '((?=\\d)' +
            '(\\d+H)?' +
            '(\\d+M)?' +
            '(\\d+S)?' +
        ')??' +
    ')+$',
)

export const zodDisplayDurationStringSchema = z.string().regex(DURATION_RX, 'invalid duration')

export const zodIsoDurationStringSchema = z.string().regex(ISO8601_TIME_RX, 'invalid duration')

const iso8601Tokens = (t: string): [string, string, string] => {
    const m = t.match(ISO8601_TIME_RX)
    if (!m) throw Error('bad format')
    const h_ = (m[3] ?? '0').replace('H', '')
    const m_ = (m[4] ?? '0').replace('M', '')
    const s_ = (m[5] ?? '0').replace('S', '')
    return [h_, m_, s_]
}

const displayDurationToSeconds = (t: string): number => {
    if (!DURATION_RX.test(t)) throw Error('bad format')
    let total = 0
    for (const match of t.matchAll(DISPLAY_TOKEN_RX)) {
        const value = Number(match[1])
        const unit = match[2] as keyof typeof DISPLAY_UNIT_SECONDS
        total += value * DISPLAY_UNIT_SECONDS[unit]
    }
    return total
}

export const iso8601ToDisplay = (t: string): string => {
    if (!t.startsWith('P')) return t
    // eslint-disable-next-line prefer-const
    let [h_, m_, s_] = iso8601Tokens(t).map((e) => Number(e))
    const d_ = Math.floor(h_ / 24)
    h_ -= d_ * 24

    return (
        (d_ > 0 ? `${d_}d` : '') +
        (h_ > 0 ? `${h_}h` : '') +
        (m_ !== 0 ? `${m_}m` : '') +
        (s_ !== 0 ? `${s_}s` : '')
    )
}

export const displayToIso8601 = (t: string): string => {
    const total = Math.round(displayDurationToSeconds(t))
    const h = Math.floor(total / 3600)
    const m = Math.floor((total % 3600) / 60)
    const s = total % 60
    const out = `PT${h > 0 ? `${h}H` : ''}${m > 0 ? `${m}M` : ''}${s > 0 ? `${s}S` : ''}`
    return out === 'PT' ? 'PT0S' : out
}

export const iso8601ToNumber = (t: string): number => {
    const [h_, m_, s_] = iso8601Tokens(t).map((e) => Number(e))
    return Math.round(h_ * 3600 + m_ * 60 + s_)
}

export const displayToNumber = (t: string): number =>
    Math.round(displayDurationToSeconds(t))

export const QUARTER_DAY_SECONDS = 6 * 3600
export const QUARTER_DAYS_PER_DAY = 4
export const QUARTER_DAYS_PER_WEEK = 7 * QUARTER_DAYS_PER_DAY
export const QUARTER_DAYS_PER_YEAR = 52 * QUARTER_DAYS_PER_WEEK

export type QuarterDayParts = {
    years: number
    weeks: number
    days: number
}

export const splitQuarterDays = (q: number): QuarterDayParts => {
    const total = Math.max(0, Math.round(q))
    const years = Math.floor(total / QUARTER_DAYS_PER_YEAR)
    let rem = total % QUARTER_DAYS_PER_YEAR
    const weeks = Math.floor(rem / QUARTER_DAYS_PER_WEEK)
    rem %= QUARTER_DAYS_PER_WEEK
    return { years, weeks, days: rem / QUARTER_DAYS_PER_DAY }
}

export const quarterDaysToDisplay = (q: number): string => {
    const { years, weeks, days } = splitQuarterDays(q)
    const out =
        (years > 0 ? `${years}y` : '') +
        (weeks > 0 ? `${weeks}w` : '') +
        (days > 0 ? `${Number(days.toFixed(2))}d` : '')
    return out || '0d'
}

/** Return quarter-days when the display value is an exact quarter-day multiple. */
export const displayToQuarterDays = (t: string): number | null => {
    let seconds: number
    try {
        seconds = Math.round(displayDurationToSeconds(t))
    } catch {
        return null
    }
    if (!Number.isFinite(seconds) || seconds < 0 || seconds % QUARTER_DAY_SECONDS !== 0)
        return null
    return seconds / QUARTER_DAY_SECONDS
}

export const partsToQuarterDays = ({
    years = 0,
    weeks = 0,
    days = 0,
}: Partial<QuarterDayParts>): number =>
    Math.max(
        0,
        Math.round(
            years * QUARTER_DAYS_PER_YEAR +
                weeks * QUARTER_DAYS_PER_WEEK +
                days * QUARTER_DAYS_PER_DAY,
        ),
    )
