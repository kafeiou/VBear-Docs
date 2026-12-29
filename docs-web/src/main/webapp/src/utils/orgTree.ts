import type { AppInfo } from '@/api/app'
import type { GroupItem } from '@/api/group'
import type { UserListItem } from '@/api/user'
import { getActiveLocale } from '@/i18n'

export function getGroupOrgLevel(g?: { org_level?: number; is_department?: boolean } | null): number {
  if (!g) return 0
  if (typeof g.org_level === 'number' && !Number.isNaN(g.org_level)) {
    return g.org_level
  }
  return g.is_department ? 2 : 0
}

export function resolveLocalizedMapValue(
  map?: Record<string, string> | null,
  locale?: string,
): string {
  if (!map || typeof map !== 'object') return ''
  const lang = locale || getActiveLocale() || 'zh_TW'
  if (map[lang]?.trim()) return map[lang].trim()
  const prefix = lang.split('_')[0]
  if (map[prefix]?.trim()) return map[prefix].trim()
  if (map.en?.trim()) return map.en.trim()
  for (const val of Object.values(map)) {
    if (typeof val === 'string' && val.trim()) return val.trim()
  }
  return ''
}

export function getOrgLevelLabel(
  level: number,
  appInfo: AppInfo | null | undefined,
  t: (key: string) => string,
  locale?: string,
): string {
  const lvl = Number.isFinite(level) ? Math.trunc(level) : 0
  if (lvl <= 0) return t('org_level.l0')
  const customMap = appInfo?.org_levels?.[String(lvl)]
  const custom = resolveLocalizedMapValue(customMap, locale)
  if (custom) return custom
  return t(`org_level.l${Math.min(4, lvl)}`)
}

export function getJobRankLabel(
  rank: number | null | undefined,
  appInfo: AppInfo | null | undefined,
  t: (key: string) => string,
  locale?: string,
): string {
  if (rank === null || rank === undefined) return ''
  const r = Math.trunc(rank)
  if (r < 1 || r > 10) return ''
  const customMap = appInfo?.job_ranks?.[String(r)]
  const custom = resolveLocalizedMapValue(customMap, locale)
  if (custom) return custom
  return t(`job_rank.r${r}`)
}

export function getJobRankDefaultTitle(
  rank: number | null | undefined,
  appInfo: AppInfo | null | undefined,
  t: (key: string) => string,
  locale?: string,
): string {
  if (rank === null || rank === undefined) return ''
  const r = Math.trunc(rank)
  if (r < 1 || r > 10) return ''
  const customMap = appInfo?.job_rank_titles?.[String(r)]
  const custom = resolveLocalizedMapValue(customMap, locale)
  if (custom) return custom
  return t(`job_rank_title.r${r}`)
}

export interface OrgFilterOption {
  id: string
  label: string
}

export interface OrgHierarchyIndex {
  hasCompanyGroups: boolean
  orgFilterOptions: OrgFilterOption[]
  descendantIdsByGroupId: Record<string, Record<string, boolean>>
  orgPathByGroupId: Record<string, string>
}

export function buildOrgHierarchyIndex(
  groups: GroupItem[],
  formatGroupDisplay: (name?: string | null, map?: Record<string, string> | null) => string,
): OrgHierarchyIndex {
  const orgGroups = groups.filter((g) => getGroupOrgLevel(g) > 0)
  const hasCompanyGroups = orgGroups.length > 0
  if (!hasCompanyGroups) {
    return {
      hasCompanyGroups: false,
      orgFilterOptions: [],
      descendantIdsByGroupId: {},
      orgPathByGroupId: {},
    }
  }

  const byName = new Map<string, GroupItem>()
  const childrenByName = new Map<string, GroupItem[]>()
  for (const g of orgGroups) {
    byName.set(g.name, g)
  }
  const roots: GroupItem[] = []
  for (const g of orgGroups) {
    if (g.parent && byName.has(g.parent)) {
      const list = childrenByName.get(g.parent) || []
      list.push(g)
      childrenByName.set(g.parent, list)
    } else {
      roots.push(g)
    }
  }

  const sortFn = (a: GroupItem, b: GroupItem) => {
    const la = getGroupOrgLevel(a)
    const lb = getGroupOrgLevel(b)
    if (la !== lb) return lb - la
    return formatGroupDisplay(a.name, a.display_names).localeCompare(
      formatGroupDisplay(b.name, b.display_names),
    )
  }
  roots.sort(sortFn)
  for (const arr of childrenByName.values()) arr.sort(sortFn)

  const orgFilterOptions: OrgFilterOption[] = []
  const descendantIdsByGroupId: Record<string, Record<string, boolean>> = {}
  const orgPathByGroupId: Record<string, string> = {}

  const collectDescendants = (g: GroupItem, visited = new Set<string>()): Record<string, boolean> => {
    const out: Record<string, boolean> = {}
    if (visited.has(g.name)) return out
    visited.add(g.name)
    out[g.id] = true
    for (const child of childrenByName.get(g.name) || []) {
      Object.assign(out, collectDescendants(child, visited))
    }
    return out
  }

  const walk = (g: GroupItem, depth: number, pathParts: string[], visited = new Set<string>()) => {
    if (visited.has(g.name)) return
    visited.add(g.name)
    const disp = formatGroupDisplay(g.name, g.display_names)
    const nextPath = [...pathParts, disp]
    orgPathByGroupId[g.id] = nextPath.join(' / ')
    descendantIdsByGroupId[g.id] = collectDescendants(g)
    const prefix = depth > 0 ? `${'　'.repeat(depth)}└ ` : ''
    orgFilterOptions.push({ id: g.id, label: `${prefix}${disp}` })
    for (const child of childrenByName.get(g.name) || []) {
      walk(child, depth + 1, nextPath, visited)
    }
  }

  for (const r of roots) {
    walk(r, 0, [])
  }

  return {
    hasCompanyGroups,
    orgFilterOptions,
    descendantIdsByGroupId,
    orgPathByGroupId,
  }
}

export function getUserOrgLabel(user: UserListItem, index: OrgHierarchyIndex): string {
  if (!index.hasCompanyGroups || !user.org_group_ids?.length) return ''
  const seen = new Set<string>()
  const labels: string[] = []
  for (const gid of user.org_group_ids) {
    const lbl = index.orgPathByGroupId[gid]
    if (lbl && !seen.has(lbl)) {
      seen.add(lbl)
      labels.push(lbl)
    }
  }
  return labels.slice(0, 2).join(' · ')
}

export function userMatchesOrgFilter(
  user: UserListItem,
  orgFilter: string,
  index: OrgHierarchyIndex,
): boolean {
  if (!index.hasCompanyGroups || !orgFilter || orgFilter === 'ALL') return true
  const gids = user.org_group_ids || []
  if (orgFilter === '__UNASSIGNED__') {
    return gids.length === 0
  }
  const allowed = index.descendantIdsByGroupId[orgFilter]
  if (!allowed) return true
  return gids.some((gid) => Boolean(allowed[gid]))
}

export interface GroupTreeNodeRow {
  group: GroupItem
  orgLevel: number
  depth: number
  hasChildren: boolean
  expanded: boolean
  directMatch: boolean
}

export interface GroupSettingsTreeResult {
  orgGroupCount: number
  roleGroupCount: number
  visibleOrgNodes: GroupTreeNodeRow[]
  visibleRoleNodes: GroupTreeNodeRow[]
}

export function buildGroupSettingsTree(
  groups: GroupItem[],
  rawQuery: string,
  expandedMap: Record<string, boolean>,
  formatGroupDisplay: (name?: string | null, map?: Record<string, string> | null) => string,
): GroupSettingsTreeResult {
  const byName = new Map<string, GroupItem>()
  const childrenMap = new Map<string, GroupItem[]>()
  for (const g of groups) {
    byName.set(g.name, g)
    childrenMap.set(g.name, [])
  }

  const roots: GroupItem[] = []
  for (const g of groups) {
    const p = g.parent
    if (!p || !byName.has(p) || p === g.name) {
      roots.push(g)
      continue
    }
    // Cycle guard
    let cur: string | undefined = p
    const seen = new Set<string>([g.name])
    let isCycle = false
    let hops = 0
    while (cur && byName.has(cur) && hops++ < 30) {
      if (seen.has(cur)) {
        isCycle = true
        break
      }
      seen.add(cur)
      cur = byName.get(cur)?.parent
    }
    if (isCycle) {
      roots.push(g)
    } else {
      childrenMap.get(p)!.push(g)
    }
  }

  const sortGroupList = (arr: GroupItem[]) =>
    arr.slice().sort((a, b) => {
      const la = getGroupOrgLevel(a)
      const lb = getGroupOrgLevel(b)
      if (la !== lb) return lb - la
      return formatGroupDisplay(a.name, a.display_names).localeCompare(
        formatGroupDisplay(b.name, b.display_names),
      )
    })

  const sortedRoots = sortGroupList(roots)
  for (const [k, arr] of childrenMap.entries()) {
    childrenMap.set(k, sortGroupList(arr))
  }

  const subtreeHasOrgUnit = (g: GroupItem, visited = new Set<string>()): boolean => {
    if (visited.has(g.name)) return false
    visited.add(g.name)
    if (getGroupOrgLevel(g) > 0) return true
    return (childrenMap.get(g.name) || []).some((c) => subtreeHasOrgUnit(c, visited))
  }

  const countSubtree = (g: GroupItem, visited = new Set<string>()): number => {
    if (visited.has(g.name)) return 0
    visited.add(g.name)
    let total = 1
    for (const c of childrenMap.get(g.name) || []) {
      total += countSubtree(c, visited)
    }
    return total
  }

  const orgRoots: GroupItem[] = []
  const roleRoots: GroupItem[] = []
  let orgGroupCount = 0
  let roleGroupCount = 0
  for (const r of sortedRoots) {
    if (subtreeHasOrgUnit(r)) {
      orgRoots.push(r)
      orgGroupCount += countSubtree(r)
    } else {
      roleRoots.push(r)
      roleGroupCount += countSubtree(r)
    }
  }

  const q = (rawQuery || '').trim().toLowerCase()
  const matchesQuery = (g: GroupItem): boolean => {
    if (!q) return true
    const disp = formatGroupDisplay(g.name, g.display_names).toLowerCase()
    const code = (g.name || '').toLowerCase()
    const desc = (g.description || '').toLowerCase()
    const mgr = `${g.manager_name || ''} ${g.manager_username || ''}`.toLowerCase()
    return disp.includes(q) || code.includes(q) || desc.includes(q) || mgr.includes(q)
  }

  const buildVisible = (rootList: GroupItem[]): GroupTreeNodeRow[] => {
    const out: GroupTreeNodeRow[] = []
    const subtreeMatches = (g: GroupItem, visited = new Set<string>()): boolean => {
      if (visited.has(g.name)) return false
      visited.add(g.name)
      if (matchesQuery(g)) return true
      return (childrenMap.get(g.name) || []).some((c) => subtreeMatches(c, visited))
    }

    const walk = (g: GroupItem, depth: number, visited = new Set<string>()) => {
      if (visited.has(g.name)) return
      visited.add(g.name)
      if (q && !subtreeMatches(g)) return
      const kids = childrenMap.get(g.name) || []
      const visibleKids = q ? kids.filter((c) => subtreeMatches(c)) : kids
      const hasChildren = visibleKids.length > 0
      const expanded = q ? true : Boolean(expandedMap[g.name])
      out.push({
        group: g,
        orgLevel: getGroupOrgLevel(g),
        depth,
        hasChildren,
        expanded,
        directMatch: q ? matchesQuery(g) : false,
      })
      if (hasChildren && expanded) {
        for (const c of visibleKids) {
          walk(c, depth + 1, visited)
        }
      }
    }

    for (const r of rootList) {
      walk(r, 0)
    }
    return out
  }

  return {
    orgGroupCount,
    roleGroupCount,
    visibleOrgNodes: buildVisible(orgRoots),
    visibleRoleNodes: buildVisible(roleRoots),
  }
}
