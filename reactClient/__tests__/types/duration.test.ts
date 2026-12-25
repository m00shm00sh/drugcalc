import { describe, expect, it } from '@jest/globals'
import {
    iso8601ToDisplay,
    displayToIso8601,
    iso8601ToNumber,
    displayToNumber,
    displayToQuarterDays,
    quarterDaysToDisplay,
    splitQuarterDays,
    partsToQuarterDays,
} from '../../src/types/duration'

const cases: [iso: string, disp: string, num: number][] = [
    ['PT25H1M1S', '1d1h1m1s', 25*3600+61],
    ['PT1H1M', '1h1m', 3660],
    ['PT1H', '1h', 3600],
    ['PT1H1S', '1h1s', 3601]
]

describe('iso to display', () => {
    for (const [iso, disp, num] of cases) {
        it('should convert to display', () => {
            const got = iso8601ToDisplay(iso)
            expect(got).toBe(disp)
        })
        it('should convert to number', () => {
            const got = iso8601ToNumber(iso)
            expect(got).toBe(num)
        })
    }
    it('should pass-through unprefixed time', () => {
        expect(iso8601ToDisplay('a1b')).toBe('a1b')
    })
    it('should reject invalid iso time', () => {
        expect(() => iso8601ToDisplay('Paabbcc')).toThrow()
    })
})

describe('display to iso', () => {
    for (const [iso, disp, num] of cases) {
        it('should convert to iso', () => {
            const got = displayToIso8601(disp)
            expect(got).toBe(iso)
        })
        it('should convert to number', () => {
            const got = displayToNumber(disp)
            expect(got).toBe(num)
        })
    }
    it('should reject invalid display time', () => {
        expect(() => displayToIso8601('PT1H')).toThrow()
    })
})


describe('coarse display duration', () => {
    it('converts year/week/fractional day display values to iso and seconds', () => {
        const yearSeconds = 52 * 7 * 24 * 3600
        expect(displayToIso8601('1y2w3.5d')).toBe(`PT${(52 + 2) * 7 * 24 + 84}H`)
        expect(displayToNumber('1y2w3.5d')).toBe(yearSeconds + 14 * 86400 + 3.5 * 86400)
        expect(displayToIso8601('0.25d')).toBe('PT6H')
        expect(displayToIso8601('0.75d')).toBe('PT18H')
        expect(displayToIso8601('0d')).toBe('PT0S')
    })
    it('round-trips quarter-day values and prioritizes year > week > day', () => {
        expect(displayToQuarterDays('1y2w3.5d')).toBe(1526)
        expect(quarterDaysToDisplay(1526)).toBe('1y2w3.5d')
        expect(quarterDaysToDisplay(28)).toBe('1w')
        expect(quarterDaysToDisplay(1)).toBe('0.25d')
        expect(quarterDaysToDisplay(0)).toBe('0d')
        expect(splitQuarterDays(1526)).toEqual({ years: 1, weeks: 2, days: 3.5 })
        expect(partsToQuarterDays({ years: 1, weeks: 2, days: 3.5 })).toBe(1526)
    })
    it('reports precise legacy values as non-coarse instead of rounding them', () => {
        expect(displayToQuarterDays('2h')).toBeNull()
        expect(displayToQuarterDays('1d1h')).toBeNull()
        expect(displayToQuarterDays('6h')).toBe(1)
        expect(displayToQuarterDays('not-a-duration')).toBeNull()
    })
    it('rejects fractions outside quarter-day increments', () => {
        expect(() => displayToIso8601('1.2d')).toThrow()
        expect(() => displayToNumber('1.25h')).toThrow()
    })
})
