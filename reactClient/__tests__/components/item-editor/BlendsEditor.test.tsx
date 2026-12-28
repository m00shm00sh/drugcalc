import { cleanup, fireEvent, render } from '@testing-library/react'
import '@testing-library/jest-dom'
import '../__class_list'

import { BlendsEditor } from '../../../src/components/item-editor/BlendsEditor'
import { cachedRemoteCompounds, cachedRemoteVariants } from '../../../src/util/data-fetcher'
import { mockNextFetch, resetMock } from '../../__fetch_utils'

describe('BlendsEditor', () => {
    afterEach(() => {
        cleanup()
        cachedRemoteCompounds.invalidateAll()
        cachedRemoteVariants.invalidateAll()
        resetMock()
    })

    it('renders the blends editor heading', async () => {
        mockNextFetch(['a', 'b'])
        const {findByText} = render(<BlendsEditor isLoggedIn loginToken='tok' />)
        await findByText('Data editor - blends')
    })

    it('renders the Add item button', async () => {
        mockNextFetch(['a', 'b'])
        const {getByRole, findByText} = render(<BlendsEditor isLoggedIn loginToken='tok' />)
        await findByText('Data editor - blends')
        expect(getByRole('button', {name: 'Add item'})).not.toBeNull()
    })

    it('renders dose calculation for a blend row', async () => {
        mockNextFetch(['a', 'b'])
        const {container, findByText} = render(<BlendsEditor isLoggedIn loginToken='tok' />)
        await findByText('Data editor - blends')
        const btnAdd = await findByText('Add item') as HTMLButtonElement
        fireEvent.click(btnAdd)
        // doseForRow at lines 170-179 renders total dose as readonly input
        const doseInput = container.querySelector('input[readonly]') as HTMLInputElement | null
        expect(doseInput).not.toBeNull()
    })

})
