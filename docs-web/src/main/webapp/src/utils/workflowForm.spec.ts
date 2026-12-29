import { describe, expect, it } from 'vitest'
import { AxiosError, AxiosHeaders } from 'axios'
import {
  buildGridCsv,
  combineDateTimeValue,
  escapeCsvCell,
  filterInitiatorFields,
  formatStepComment,
  hydrateFormData,
  isFieldEditableByInitiator,
  parseLabelSegments,
  serializeFormData,
  splitDateTimeValue,
  translateWorkflowError,
  validateWorkflowForm,
} from './workflowForm'
import type { WorkflowFormField } from '@/api/workflow'

const mockT = (key: string, params?: Record<string, unknown>): string => {
  if (!params) return key
  const qs = Object.entries(params)
    .map(([k, v]) => `${k}=${v}`)
    .join(',')
  return `${key}(${qs})`
}

function makeAxiosError(type: string, message = ''): AxiosError {
  return new AxiosError(
    message || type,
    '400',
    undefined,
    undefined,
    {
      status: 400,
      statusText: 'Bad Request',
      headers: {},
      config: { headers: new AxiosHeaders() },
      data: { type, message },
    },
  )
}

describe('workflowForm utilities', () => {
  it('evaluates initiator stage permissions correctly', () => {
    const fDefault: WorkflowFormField = { key: 'a', label: 'A', type: 'TEXT' }
    const fAll: WorkflowFormField = { key: 'b', label: 'B', type: 'TEXT', editable_by: ['ALL'] }
    const fInit: WorkflowFormField = { key: 'c', label: 'C', type: 'TEXT', editable_by: ['INITIATOR', 'STEP:2'] }
    const fStepOnly: WorkflowFormField = { key: 'd', label: 'D', type: 'TEXT', editable_by: ['STEP:1'] }

    expect(isFieldEditableByInitiator(fDefault)).toBe(true)
    expect(isFieldEditableByInitiator(fAll)).toBe(true)
    expect(isFieldEditableByInitiator(fInit)).toBe(true)
    expect(isFieldEditableByInitiator(fStepOnly)).toBe(false)

    const filtered = filterInitiatorFields([fDefault, fAll, fInit, fStepOnly])
    expect(filtered.map((f) => f.key)).toEqual(['a', 'b', 'c'])
  })

  it('hydrates and serializes all 12 field types cleanly', () => {
    const fields: WorkflowFormField[] = [
      { key: 'title', label: 'Title', type: 'TEXT', required: true },
      { key: 'amount', label: 'Amount', type: 'NUMBER', min: 1, max: 1000 },
      { key: 'day', label: 'Day', type: 'DATE' },
      { key: 'period', label: 'Period', type: 'DATE_RANGE' },
      { key: 'meeting', label: 'Meeting', type: 'DATETIME_RANGE' },
      { key: 'choices', label: 'Choices', type: 'CHECKBOX_GROUP', options: ['A', 'B'] },
      { key: 'agree', label: 'Agree', type: 'CHECKBOX' },
      { key: 'owner', label: 'Owner', type: 'USER_PICKER' },
      { key: 'targets', label: 'Targets', type: 'TARGET_PICKER' },
      {
        key: 'items',
        label: 'Items',
        type: 'GRID',
        columns: [
          { key: 'item', label: 'Item', type: 'TEXT', required: true },
          { key: 'qty', label: 'Qty', type: 'NUMBER', min: 1 },
          { key: 'urgent', label: 'Urgent', type: 'CHECKBOX' },
        ],
      },
    ]

    const hydrated = hydrateFormData(fields, {
      title: '  Travel  ',
      amount: '250',
      day: '2026-12-20',
      period: { start: '2026-12-20', end: '2026-12-22' },
      meeting: { start: '2026-12-20T09:30', end: '2026-12-20T11:00' },
      choices: ['A'],
      agree: true,
      owner: 'alice',
      targets: [
        { type: 'USER', name: 'bob' },
        { type: 'USER', name: 'bob' },
        { type: 'GROUP', name: 'sales' },
      ],
      items: [
        { item: 'Flight', qty: '2', urgent: true },
        { item: '', qty: '', urgent: false }, // empty row stripped
      ],
    })

    expect(hydrated.choices).toEqual(['A'])
    expect(hydrated.amount).toBe(250)

    const serialized = JSON.parse(serializeFormData(fields, hydrated))
    expect(serialized).toEqual({
      title: 'Travel',
      amount: 250,
      day: '2026-12-20',
      period: { start: '2026-12-20', end: '2026-12-22' },
      meeting: { start: '2026-12-20T09:30', end: '2026-12-20T11:00' },
      choices: ['A'],
      agree: true,
      owner: 'alice',
      targets: [
        { type: 'USER', name: 'bob' },
        { type: 'GROUP', name: 'sales' },
      ],
      items: [{ item: 'Flight', qty: 2, urgent: true }],
    })
  })

  it('validates ranges, numbers, required grids, and target limits', () => {
    const fields: WorkflowFormField[] = [
      { key: 'dt', label: 'Slot', type: 'DATETIME_RANGE', required: true },
      { key: 'n', label: 'Budget', type: 'NUMBER', min: 10, max: 100 },
      {
        key: 'g',
        label: 'Lines',
        type: 'GRID',
        required: true,
        max_rows: 1,
        columns: [{ key: 'c1', label: 'Name', type: 'TEXT', required: true }],
      },
    ]

    expect(
      validateWorkflowForm(fields, { dt: { start: '2026-12-20T10:00', end: '2026-12-20T09:00' } }, mockT),
    ).toBe('workflow_form.err_range_order(label=Slot)')

    expect(
      validateWorkflowForm(
        fields,
        { dt: { start: '2026-12-20T09:00', end: '2026-12-20T10:00' }, n: 5, g: [{ c1: 'ok' }] },
        mockT,
      ),
    ).toBe('workflow_form.err_min(label=Budget,min=10)')

    expect(
      validateWorkflowForm(
        fields,
        { dt: { start: '2026-12-20T09:00', end: '2026-12-20T10:00' }, n: 50, g: [] },
        mockT,
      ),
    ).toBe('workflow_form.err_required(label=Lines)')

    expect(
      validateWorkflowForm(
        fields,
        {
          dt: { start: '2026-12-20T09:00', end: '2026-12-20T10:00' },
          n: 50,
          g: [{ c1: 'a' }, { c1: 'b' }],
        },
        mockT,
      ),
    ).toBe('workflow_form.err_grid_max_rows(label=Lines,max=1)')

    expect(
      validateWorkflowForm(
        fields,
        {
          dt: { start: '2026-12-20T09:00', end: '2026-12-20T10:00' },
          n: 50,
          g: [{ c1: 'ok' }],
        },
        mockT,
      ),
    ).toBe('')
  })

  it('neutralizes CSV formula injection and builds UTF-8 BOM CSV', () => {
    expect(escapeCsvCell('=SUM(A1:A2)')).toBe("'=SUM(A1:A2)")
    expect(escapeCsvCell('+123')).toBe("'+123")
    expect(escapeCsvCell('-cmd')).toBe("'-cmd")
    expect(escapeCsvCell('@evil')).toBe("'@evil")
    expect(escapeCsvCell('hello, "world"')).toBe('"hello, ""world"""')

    const field: WorkflowFormField = {
      key: 'g',
      label: 'Budget',
      type: 'GRID',
      columns: [
        { key: 'desc', label: 'Desc', type: 'TEXT' },
        { key: 'amt', label: 'Amt', type: 'NUMBER', unit: 'TWD' },
      ],
    }
    const csv = buildGridCsv(field, [{ desc: '=HYPERLINK("x")', amt: 100 }], mockT)
    expect(csv.startsWith('\uFEFF#,Desc,Amt (TWD)\r\n')).toBe(true)
    expect(csv).toContain(`1,"'=HYPERLINK(""x"")",100`)
  })

  it('splits and combines datetime values accurately', () => {
    expect(splitDateTimeValue('2026-12-18T14:30')).toEqual({ date: '2026-12-18', time: '14:30' })
    expect(combineDateTimeValue('2026-12-18', '14:30')).toBe('2026-12-18T14:30')
    expect(combineDateTimeValue('2026-12-18', '')).toBe('2026-12-18T00:00')
  })

  it('formats auto-skip and proxy step comments', () => {
    expect(formatStepComment('AUTO_SKIPPED_SAME_REVIEWER', mockT)).toBe('workflow_center.auto_skipped_note')
    expect(formatStepComment('AUTO_SKIPPED_NO_TARGET', mockT)).toBe('workflow_center.auto_skipped_no_target')
    expect(formatStepComment('AUTO_SKIPPED_CONDITION', mockT)).toBe('workflow_center.auto_skipped_condition')
    expect(formatStepComment('AUTO_SKIPPED_PARALLEL_ANY', mockT)).toBe('workflow_center.auto_skipped_parallel_any')
    expect(
      formatStepComment(
        '[Proxy: alice] Approved urgently',
        mockT,
        (u) => (u === 'alice' ? 'Alice Wang' : u),
        (g) => g,
      ),
    ).toBe('[workflow_center.proxy_label: Alice Wang]\n\nApproved urgently')
    expect(formatStepComment('AUTO_DELEGATION_SKIPPED_NO_DELEGATE', mockT)).toBe(
      'workflow_center.auto_del_skipped_no_delegate',
    )
    expect(formatStepComment('AUTO_DELEGATION_SKIPPED_NO_DATE', mockT)).toBe(
      'workflow_center.auto_del_skipped_no_date',
    )
    expect(formatStepComment('AUTO_DELEGATION_SKIPPED_ADMIN', mockT)).toBe(
      'workflow_center.auto_del_skipped_admin',
    )
    expect(
      formatStepComment(
        'AUTO_DELEGATION_SKIPPED_NOT_LISTED|bob',
        mockT,
        (u) => (u === 'bob' ? 'Bob Chen' : u),
      ),
    ).toBe('workflow_center.auto_del_skipped_not_listed(user=Bob Chen)')
    expect(
      formatStepComment(
        'AUTO_DELEGATION_ACTIVATED|alice,bob|2026-12-30 00:00 ~ 2026-12-31 23:59',
        mockT,
        (u) => (u === 'alice' ? 'Alice Wang' : u === 'bob' ? 'Bob Chen' : u),
      ),
    ).toBe('workflow_center.auto_del_activated(users=Alice Wang, Bob Chen,period=2026-12-30 00:00 ~ 2026-12-31 23:59)')
  })

  it('translates workflow error codes including ReturnToSelfNotAllowed, RouteFilesRequired, RejectNotAllowed', () => {
    expect(translateWorkflowError(makeAxiosError('ReturnToSelfNotAllowed'), 'fallback', mockT)).toBe(
      'workflow_error.return_to_self_not_allowed',
    )
    expect(translateWorkflowError(makeAxiosError('RouteFilesRequired'), 'fallback', mockT)).toBe(
      'workflow_error.route_files_required',
    )
    expect(translateWorkflowError(makeAxiosError('RejectNotAllowed'), 'fallback', mockT)).toBe(
      'workflow_error.reject_not_allowed',
    )
    expect(translateWorkflowError(makeAxiosError('ProxyCommentRequired'), 'fallback', mockT)).toBe(
      'workflow_error.proxy_comment_required',
    )
    expect(
      translateWorkflowError(makeAxiosError('ValidationError', "Field 'Reason' is required"), 'fallback', mockT, [
        { key: 'f_1', label: 'Reason', type: 'TEXT' },
      ]),
    ).toBe('workflow_form.err_required(label=Reason)')
    expect(
      translateWorkflowError(makeAxiosError('SelfAssignmentNotAllowed', "field 'f_1'"), 'fallback', mockT, [
        { key: 'f_1', label: 'Assignee', type: 'USER_PICKER' },
      ]),
    ).toBe('workflow_error.self_assignment(field=Assignee)')
  })

  it('parses LABEL text+URL segments safely and skips LABEL in form validation/serialization', () => {
    const segs = parseLabelSegments(
      'See [Policy](https://docs.example.com/p) or https://example.com/a. Ignore javascript:alert(1)',
    )
    expect(segs).toEqual([
      { type: 'text', text: 'See ' },
      { type: 'link', text: 'Policy', href: 'https://docs.example.com/p' },
      { type: 'text', text: ' or ' },
      { type: 'link', text: 'https://example.com/a', href: 'https://example.com/a' },
      { type: 'text', text: '. Ignore javascript:alert(1)' },
    ])

    const fields: WorkflowFormField[] = [
      {
        key: 'notice',
        label: 'Notice',
        type: 'LABEL',
        content: 'Read https://example.com',
        tone: 'info',
        show_in_pdf: true,
      },
      { key: 'title', label: 'Title', type: 'TEXT', required: true },
    ]
    expect(validateWorkflowForm(fields, { title: 'OK' }, mockT)).toBe('')
    expect(JSON.parse(serializeFormData(fields, { title: 'OK' }))).toEqual({ title: 'OK' })
  })
})
