import { fireEvent, render } from '@testing-library/react'
import '@testing-library/jest-dom'
import { FormProvider, useForm } from 'react-hook-form'
import type { CalcRequestDataContainer } from '../../src/types/Calc'
import { AdaptiveDurationInput } from '../../src/components/AdaptiveDurationInput'

const Harness = ({ initial }: { initial: string }) => {
    const methods = useForm<CalcRequestDataContainer>({
        defaultValues: {
            cycle: [
                {
                    prefix: '',
                    compoundOrBlend: 'anavar',
                    dose: 1,
                    start: initial,
                    duration: initial,
                    freqName: 'every day',
                    group: '0',
                    selected: false,
                    doseRampEnabled: false,
                },
            ],
        },
    })
    const value = methods.watch('cycle.0.start')
    return (
        <FormProvider {...methods}>
            <form>
                <AdaptiveDurationInput name="cycle.0.start" label="start" />
                <output data-testid="value">{value}</output>
            </form>
        </FormProvider>
    )
}

const segment = (container: HTMLElement, unit: string) =>
    container.querySelector(`[data-duration-unit="${unit}"]`) as HTMLInputElement

describe('AdaptiveDurationInput', () => {
    it('starts with only a week segment and reveals units on demand', () => {
        const { container, getByRole, getByTestId } = render(<Harness initial="" />)
        expect(segment(container, 'y')).toBeNull()
        expect(segment(container, 'w')).not.toBeNull()
        expect(segment(container, 'd')).toBeNull()
        expect(getByRole('button', { name: 'start plus 1w' })).toBeInTheDocument()

        fireEvent.click(getByRole('button', { name: '+ year' }))
        expect(segment(container, 'y')).not.toBeNull()
        fireEvent.change(segment(container, 'y'), { target: { value: '1' } })
        expect(getByTestId('value')).toHaveTextContent('1y')

        fireEvent.change(segment(container, 'w'), { target: { value: '2' } })
        expect(getByTestId('value')).toHaveTextContent('1y2w')

        fireEvent.click(getByRole('button', { name: '+ day' }))
        fireEvent.change(segment(container, 'd'), { target: { value: '3.5' } })
        expect(getByTestId('value')).toHaveTextContent('1y2w3.5d')
    })

    it('shows only units present in the value and adds precision buttons for missing ones', () => {
        const { container, getByRole } = render(<Harness initial="2w" />)
        expect(segment(container, 'w')?.value).toBe('2')
        expect(segment(container, 'd')).toBeNull()
        expect(getByRole('button', { name: '+ day' })).toBeInTheDocument()
        expect(getByRole('button', { name: '+ year' })).toBeInTheDocument()
    })

    it('uses an extra year step and adaptive default steps', () => {
        const { getByRole, getByTestId } = render(<Harness initial="1y2w3.5d" />)
        fireEvent.click(getByRole('button', { name: 'start plus 1y' }))
        expect(getByTestId('value')).toHaveTextContent('2y2w3.5d')
        fireEvent.click(getByRole('button', { name: 'start minus 1w' }))
        expect(getByTestId('value')).toHaveTextContent('2y1w3.5d')
    })

    it('steps by day and quarter-day at smaller magnitudes', () => {
        const { container, getByRole, getByTestId } = render(<Harness initial="3d" />)
        fireEvent.click(getByRole('button', { name: 'start plus 1d' }))
        expect(getByTestId('value')).toHaveTextContent('4d')
        fireEvent.click(getByRole('button', { name: 'start minus 1d' }))
        fireEvent.change(segment(container, 'd'), { target: { value: '0.5' } })
        expect(getByTestId('value')).toHaveTextContent('0.5d')
        fireEvent.click(getByRole('button', { name: 'start plus 0.25d' }))
        expect(getByTestId('value')).toHaveTextContent('0.75d')
    })

    it('preserves precise legacy values instead of rounding them', () => {
        const { container, getByRole, getByTestId } = render(<Harness initial="2h" />)
        const legacy = container.querySelector('input[data-duration-field="cycle.0.start"]') as HTMLInputElement
        expect(legacy.value).toBe('2h')
        fireEvent.change(legacy, { target: { value: '0.5d' } })
        expect(getByTestId('value')).toHaveTextContent('0.5d')
        expect(getByRole('button', { name: 'start plus 0.25d' })).toBeInTheDocument()
    })
})
