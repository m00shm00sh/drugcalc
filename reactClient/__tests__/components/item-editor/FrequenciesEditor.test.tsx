import { cleanup, fireEvent, render } from '@testing-library/react'
import '@testing-library/jest-dom'
import '../__class_list'

import { FrequenciesEditor } from '../../../src/components/item-editor/FrequenciesEditor'
import { cachedRemoteFrequenciesWithWeights } from '../../../src/util/data-fetcher'
import { mockNextFetch, resetMock } from '../../__fetch_utils'

describe('FrequenciesEditor', () => {
    afterEach(() => {
        cleanup()
        cachedRemoteFrequenciesWithWeights.invalidateAll()
        resetMock()
    })

    it('renders the frequencies editor heading', async () => {
        mockNextFetch({'f1': 'PT1H'})
        const {findByText} = render(<FrequenciesEditor isLoggedIn loginToken='tok' />)
        await findByText('Data editor - frequencies')
    })

    it('renders the Add item and Save buttons', async () => {
        mockNextFetch({'f1': 'PT1H'})
        const {getByRole, findByText} = render(<FrequenciesEditor isLoggedIn loginToken='tok' />)
        await findByText('Data editor - frequencies')
        expect(getByRole('button', {name: 'Add component'})).not.toBeNull()
        expect(getByRole('button', {name: 'Save'})).not.toBeNull()
    })

    it('creates multiple frequency rows via fields.map', () => {
        mockNextFetch({'f1': 'PT1H'})
        const {getByRole, container} = render(<FrequenciesEditor isLoggedIn loginToken='tok' />)
        const btnAdd = getByRole('button', {name: 'Add component'}) as HTMLButtonElement
        // This is the outer EditorCommands Add item
        fireEvent.click(btnAdd)
        fireEvent.click(btnAdd)
        const rows = container.querySelectorAll('fieldset.border')
        expect(rows.length).toBeGreaterThanOrEqual(2)
        // line 141: fields.map
    })

})
