import { describe, expect, it } from 'vitest'
import type { TagItem } from '@/api/tag'
import {
  computeTagSearchFilter,
  findPersonalRoot,
  flattenTagsWithOutline,
  getChildrenTags,
  getSubtreeHeight,
  getSubtreeTagIds,
  getTagBreadcrumb,
  getTagDepth,
  getTagDisplayName,
  isCrossPersonalBoundaryMove,
  isDescendantOf,
  isPersonalTagItem,
  tagComparator,
  validateTagName,
  wouldExceedMaxDepth,
} from './tagTree'

const sampleTags: TagItem[] = [
  { id: 't1', name: 'DCC', color: '#2563eb', order: 0, create_date: 1000, description: 'Document Control' },
  { id: 't2', name: 'QMS', color: '#0d9488', parent: 't1', order: 0, create_date: 2000 },
  { id: 't3', name: 'QP', color: '#16a34a', parent: 't2', order: 1, create_date: 3000 },
  { id: 't4', name: 'WI', color: '#ea580c', parent: 't3', order: 0, create_date: 4000, description: 'Work Instruction' },
  { id: 't5', name: 'Form-L5', color: '#9333ea', parent: 't4', order: 0, create_date: 5000 },
  { id: 't6', name: 'HR', color: '#dc2626', order: 1, create_date: 1500 },
  { id: 't7', name: 'SOP', color: '#3a87ad', parent: 't2', order: 0, create_date: 3500 },
]

describe('tagTree utilities', () => {
  it('sorts siblings by order, then create_date, then name', () => {
    const kids = getChildrenTags(sampleTags, 't2')
    expect(kids.map((t) => t.id)).toEqual(['t7', 't3'])

    const tie = [
      { id: 'b', name: 'Beta', create_date: 100 },
      { id: 'a', name: 'Alpha', create_date: 100 },
      { id: 'c', name: 'Gamma', create_date: 50 },
    ].sort(tagComparator)
    expect(tie.map((t) => t.id)).toEqual(['c', 'a', 'b'])
  })

  it('validates tag name constraints (required, max 36, no space or colon)', () => {
    expect(validateTagName('')).toBe('required')
    expect(validateTagName('   ')).toBe('required')
    expect(validateTagName('a'.repeat(37))).toBe('maxlength')
    expect(validateTagName('My Tag')).toBe('space')
    expect(validateTagName('Dept:IT')).toBe('space')
    expect(validateTagName('資訊部_ISO9001')).toBeNull()
  })

  it('computes breadcrumb, depth, subtree height, and descendant checks', () => {
    expect(getTagBreadcrumb(sampleTags, 't5')).toBe('DCC > QMS > QP > WI > Form-L5')
    expect(getTagDepth(sampleTags, 't1')).toBe(1)
    expect(getTagDepth(sampleTags, 't5')).toBe(5)
    expect(getSubtreeHeight(sampleTags, 't1')).toBe(5)
    expect(getSubtreeHeight(sampleTags, 't3')).toBe(3)
    expect(getSubtreeHeight(sampleTags, 't5')).toBe(1)

    expect(isDescendantOf(sampleTags, 't5', 't1')).toBe(true)
    expect(isDescendantOf(sampleTags, 't1', 't1')).toBe(true)
    expect(isDescendantOf(sampleTags, 't1', 't5')).toBe(false)
    expect(isDescendantOf(sampleTags, 't6', 't1')).toBe(false)
  })

  it('enforces the 5-level depth limit on create and reparent', () => {
    // Creating a new leaf under L4 (t4) -> depth 5 (allowed)
    expect(wouldExceedMaxDepth(sampleTags, 't4')).toBe(false)
    // Creating a new leaf under L5 (t5) -> depth 6 (blocked)
    expect(wouldExceedMaxDepth(sampleTags, 't5')).toBe(true)
    // Moving t3 (height 3: t3->t4->t5) under t6 (depth 1) -> max depth 4 (allowed)
    expect(wouldExceedMaxDepth(sampleTags, 't6', 't3')).toBe(false)
    // Moving t3 (height 3) under t7 (depth 3: t1->t2->t7) -> max depth 6 (blocked)
    expect(wouldExceedMaxDepth(sampleTags, 't7', 't3')).toBe(true)
    // Moving t3 to root -> max depth 3 (allowed)
    expect(wouldExceedMaxDepth(sampleTags, null, 't3')).toBe(false)
  })

  it('computes keyword search visibility and auto-expands ancestors', () => {
    const res = computeTagSearchFilter(sampleTags, 'instruction')
    expect(res.hasResults).toBe(true)
    // Matched t4 -> ancestors t1, t2, t3 expanded & visible; descendant t5 visible; t6 hidden
    expect(res.visibleIds?.has('t4')).toBe(true)
    expect(res.visibleIds?.has('t5')).toBe(true)
    expect(res.visibleIds?.has('t1')).toBe(true)
    expect(res.visibleIds?.has('t2')).toBe(true)
    expect(res.visibleIds?.has('t3')).toBe(true)
    expect(res.visibleIds?.has('t6')).toBe(false)
    expect(res.expandIds.has('t1')).toBe(true)
    expect(res.expandIds.has('t2')).toBe(true)
    expect(res.expandIds.has('t3')).toBe(true)
    expect(res.expandIds.has('t4')).toBe(false)

    const empty = computeTagSearchFilter(sampleTags, 'nonexistent-xyz')
    expect(empty.hasResults).toBe(false)
  })

  it('flattens non-container tags with hierarchical outline numbering', () => {
    const withContainer: TagItem[] = [
      ...sampleTags,
      { id: 'c1', name: 'Container', is_container: true, order: 2, create_date: 1600 },
      { id: 'c2', name: 'LeafInsideContainer', parent: 'c1', order: 0, create_date: 1700 },
    ]
    const flat = flattenTagsWithOutline(withContainer)
    expect(flat.find((x) => x.id === 'c1')).toBeUndefined()
    expect(flat.find((x) => x.id === 't7')).toMatchObject({
      code: '1.1.1',
      pathText: 'DCC > QMS > SOP',
    })
    expect(flat.find((x) => x.id === 'c2')).toMatchObject({
      code: '3.1',
      pathText: 'Container > LeafInsideContainer',
    })
  })

  it('collects subtree tag IDs safely without leaking siblings or looping on cycles', () => {
    expect(getSubtreeTagIds(sampleTags, 't2')).toEqual(['t2', 't3', 't7', 't4', 't5'])
    expect(getSubtreeTagIds(sampleTags, 't6')).toEqual(['t6'])
    expect(getSubtreeTagIds(sampleTags, 'nonexistent')).toEqual([])
    expect(getSubtreeTagIds(sampleTags, null)).toEqual([])

    const cyclic: TagItem[] = [
      { id: 'a', name: 'A', parent: 'b' },
      { id: 'b', name: 'B', parent: 'a' },
    ]
    expect(getSubtreeTagIds(cyclic, 'a')).toEqual(['a', 'b'])
  })

  it('pins personal root tag on top, localizes labels, and blocks cross-boundary moves', () => {
    const mixed: TagItem[] = [
      { id: 'pub1', name: 'Company', color: '#2563eb', order: 0, create_date: 100 },
      { id: 'pub2', name: 'Dept', color: '#2563eb', parent: 'pub1', order: 0, create_date: 200 },
      { id: 'pr', name: 'personal', color: '#0f766e', order: 99, create_date: 900, personal_root: true, is_personal: true },
      { id: 'ps1', name: 'Notes', color: '#0f766e', parent: 'pr', order: 0, create_date: 950, is_personal: true },
      { id: 'ps2', name: 'Drafts', color: '#0f766e', parent: 'ps1', order: 0, create_date: 960, is_personal: true },
    ]

    const roots = getChildrenTags(mixed, null)
    expect(roots.map((t) => t.id)).toEqual(['pr', 'pub1'])
    expect(findPersonalRoot(mixed)?.id).toBe('pr')
    expect(isPersonalTagItem(mixed, 'pr')).toBe(true)
    expect(isPersonalTagItem(mixed, 'ps2')).toBe(true)
    expect(isPersonalTagItem(mixed, 'pub2')).toBe(false)

    expect(getTagDisplayName(mixed[2], '個人空間')).toBe('個人空間')
    expect(getTagDisplayName(mixed[0], '個人空間')).toBe('Company')
    expect(getTagBreadcrumb(mixed, 'ps2', '個人空間')).toBe('個人空間 > Notes > Drafts')

    const flat = flattenTagsWithOutline(mixed, '個人空間')
    expect(flat[0]).toMatchObject({ id: 'pr', name: '個人空間', pathText: '個人空間' })
    expect(flat[1]).toMatchObject({ id: 'ps1', pathText: '個人空間 > Notes' })

    const searchRes = computeTagSearchFilter(mixed, '個人空間', '個人空間')
    expect(searchRes.hasResults).toBe(true)
    expect(searchRes.visibleIds?.has('pr')).toBe(true)
    expect(searchRes.visibleIds?.has('ps2')).toBe(true)
    expect(searchRes.visibleIds?.has('pub1')).toBe(false)

    // Cross-boundary move checks
    expect(isCrossPersonalBoundaryMove(mixed, 'pr', 'pub1')).toBe(true) // personal root cannot move
    expect(isCrossPersonalBoundaryMove(mixed, 'ps1', null)).toBe(true) // personal subtag cannot move to root
    expect(isCrossPersonalBoundaryMove(mixed, 'ps1', 'pub1')).toBe(true) // personal subtag cannot move to public
    expect(isCrossPersonalBoundaryMove(mixed, 'pub2', 'pr')).toBe(true) // public tag cannot move into personal
    expect(isCrossPersonalBoundaryMove(mixed, 'ps2', 'pr')).toBe(false) // move inside personal space OK
    expect(isCrossPersonalBoundaryMove(mixed, 'pub2', null)).toBe(false) // move inside public space OK
  })
})
