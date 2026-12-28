import { cleanup, fireEvent, render } from '@testing-library/react'
import '@testing-library/jest-dom'
import './__class_list'

import { ConfigEditor } from '../../src/components/item-editor/ConfigEditor'
import { resetMock } from '../__fetch_utils'

describe('ConfigEditor', () => {
    afterEach(() => {
        cleanup()
        resetMock()
    })

    it('renders the config editor heading', () => {
        const {getByRole} = render(<ConfigEditor />)
        expect(getByRole('heading', {name: 'Config editor'})).not.toBeNull()
    })

    it('adds a config row on Add item', () => {
        const {getByRole, container} = render(<ConfigEditor />)
        const before = container.querySelectorAll('fieldset').length
        const btnAdd = getByRole('button', {name: 'Add item'}) as HTMLButtonElement
        fireEvent.click(btnAdd)
        const after = container.querySelectorAll('fieldset').length
        expect(after).toBe(before + 1)
    })

    it('renders the Save button', () => {
        const {getByRole} = render(<ConfigEditor />)
        expect(getByRole('button', {name: 'Save'})).not.toBeNull()
    })

    it('renders select-type SetItem when config type is doLambdaDoseCorrection', () => {
        const {getByRole, container} = render(<ConfigEditor />)
        const btnAdd = getByRole('button', {name: 'Add item'}) as HTMLButtonElement
        fireEvent.click(btnAdd)
        // change type select to 'doLambdaDoseCorrection' (select type -> line 49 SetItem select case)
        const typeSelects = container.querySelectorAll('select[name="config.0.type"]')
        const typeSelect = typeSelects[typeSelects.length - 1] as HTMLSelectElement
        fireEvent.change(typeSelect, {target: {value: 'doLambdaDoseCorrection'}})
        // should now show a select for the value (SetItem select case at line 49)
        const valueSelects = container.querySelectorAll('select[name="config.0.value"]')
        expect(valueSelects.length).toBeGreaterThan(0)
    })

    it('renders multiple config rows via fields.map', () => {
        const {getByRole, container} = render(<ConfigEditor />)
        const btnAdd = getByRole('button', {name: 'Add item'}) as HTMLButtonElement
        fireEvent.click(btnAdd)
        fireEvent.click(btnAdd)
        const rows = container.querySelectorAll('fieldset.border')
        expect(rows.length).toBeGreaterThanOrEqual(2)
    })

})
