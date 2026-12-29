import { describe, expect, it } from 'vitest'
import type { GroupItem } from '@/api/group'
import type { UserListItem } from '@/api/user'
import type { AppInfo } from '@/api/app'
import {
  buildGroupSettingsTree,
  buildOrgHierarchyIndex,
  getJobRankDefaultTitle,
  getJobRankLabel,
  getOrgLevelLabel,
  getUserOrgLabel,
  userMatchesOrgFilter,
} from './orgTree'

const groups: GroupItem[] = [
  { id: 'g-hq', name: 'hq', org_level: 4, display_names: { zh_TW: '總公司', en: 'HQ' } },
  { id: 'g-rd', name: 'rd_div', parent: 'hq', org_level: 3, display_names: { zh_TW: '研發處' } },
  { id: 'g-sw', name: 'sw_dept', parent: 'rd_div', org_level: 2, display_names: { zh_TW: '軟體部' } },
  { id: 'g-qa', name: 'qa_sec', parent: 'sw_dept', org_level: 1, display_names: { zh_TW: '測試課' } },
  { id: 'g-admin', name: 'administrators', org_level: 0, description: 'System admins' },
  { id: 'g-tag', name: 'tag_editor', org_level: 0, description: 'Tag editors' },
]

const fmt = (name?: string | null, map?: Record<string, string> | null) =>
  map?.zh_TW || name || ''

describe('orgTree utilities', () => {
  it('builds org hierarchy index and matches descendant filters', () => {
    const idx = buildOrgHierarchyIndex(groups, fmt)
    expect(idx.hasCompanyGroups).toBe(true)
    expect(idx.orgPathByGroupId['g-qa']).toBe('總公司 / 研發處 / 軟體部 / 測試課')
    expect(idx.orgFilterOptions.map((o) => o.id)).toEqual(['g-hq', 'g-rd', 'g-sw', 'g-qa'])

    const qaUser: UserListItem = { username: 'alice', org_group_ids: ['g-qa'] }
    const freeUser: UserListItem = { username: 'bob', org_group_ids: [] }
    expect(getUserOrgLabel(qaUser, idx)).toBe('總公司 / 研發處 / 軟體部 / 測試課')
    expect(userMatchesOrgFilter(qaUser, 'g-hq', idx)).toBe(true)
    expect(userMatchesOrgFilter(qaUser, 'g-rd', idx)).toBe(true)
    expect(userMatchesOrgFilter(qaUser, '__UNASSIGNED__', idx)).toBe(false)
    expect(userMatchesOrgFilter(freeUser, '__UNASSIGNED__', idx)).toBe(true)
    expect(userMatchesOrgFilter(freeUser, 'g-hq', idx)).toBe(false)
  })

  it('builds org hierarchy index even for standalone L1/L2 departments without an L4 root', () => {
    const flatDepts: GroupItem[] = [
      { id: 'd-rd', name: 'RD_Dept', org_level: 1, display_names: { zh_TW: '研發部' } },
      { id: 'd-qa', name: 'QA_Dept', org_level: 2, display_names: { zh_TW: '品保部' } },
      { id: 'g-admin', name: 'administrators', org_level: 0 },
    ]
    const idx = buildOrgHierarchyIndex(flatDepts, fmt)
    expect(idx.hasCompanyGroups).toBe(true)
    expect(idx.orgFilterOptions.map((o) => o.id)).toEqual(['d-qa', 'd-rd'])
    expect(idx.orgPathByGroupId['d-rd']).toBe('研發部')
    const rdUser: UserListItem = { username: 'alice', org_group_ids: ['d-rd'] }
    expect(getUserOrgLabel(rdUser, idx)).toBe('研發部')
    expect(userMatchesOrgFilter(rdUser, 'd-rd', idx)).toBe(true)
    expect(userMatchesOrgFilter(rdUser, 'd-qa', idx)).toBe(false)
  })

  it('partitions groups into org tree vs functional role groups and auto-expands on search', () => {
    const collapsed = buildGroupSettingsTree(groups, '', {}, fmt)
    expect(collapsed.orgGroupCount).toBe(4)
    expect(collapsed.roleGroupCount).toBe(2)
    expect(collapsed.visibleOrgNodes.map((n) => n.group.name)).toEqual(['hq'])
    expect(collapsed.visibleRoleNodes.map((n) => n.group.name)).toEqual(['administrators', 'tag_editor'])

    const searched = buildGroupSettingsTree(groups, '測試課', {}, fmt)
    expect(searched.visibleOrgNodes.map((n) => n.group.name)).toEqual(['hq', 'rd_div', 'sw_dept', 'qa_sec'])
    expect(searched.visibleOrgNodes[3].directMatch).toBe(true)
    expect(searched.visibleRoleNodes).toHaveLength(0)
  })

  it('resolves custom org level and job rank labels with i18n fallback', () => {
    const t = (k: string) => `t:${k}`
    const appInfo = {
      current_version: '3.03',
      default_language: 'zh_TW',
      org_levels: { '4': { zh_TW: '集團總部', en: 'Group HQ' } },
      job_ranks: { '7': { zh_TW: '7 職等（主管）' } },
      job_rank_titles: { '7': { zh_TW: '經理' } },
    } as AppInfo

    expect(getOrgLevelLabel(4, appInfo, t, 'zh_TW')).toBe('集團總部')
    expect(getOrgLevelLabel(4, appInfo, t, 'en')).toBe('Group HQ')
    expect(getOrgLevelLabel(2, appInfo, t, 'zh_TW')).toBe('t:org_level.l2')
    expect(getJobRankLabel(7, appInfo, t, 'zh_TW')).toBe('7 職等（主管）')
    expect(getJobRankDefaultTitle(7, appInfo, t, 'zh_TW')).toBe('經理')
    expect(getJobRankDefaultTitle(3, appInfo, t, 'zh_TW')).toBe('t:job_rank_title.r3')
  })
})
