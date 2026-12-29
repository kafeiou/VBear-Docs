import type { TagItem } from '@/api/tag'

export const MAX_TAG_DEPTH = 5

/**
 * Sort comparator for tags within the same hierarchy level.
 * Priority: personal_root first -> order ASC -> create_date ASC (earliest first) -> name ASC
 */
export function tagComparator(a: TagItem, b: TagItem): number {
  const aPersonal = Boolean(a.personal_root)
  const bPersonal = Boolean(b.personal_root)
  if (aPersonal !== bPersonal) {
    return aPersonal ? -1 : 1
  }
  const orderA = a.order !== undefined && a.order !== null ? a.order : 999999999
  const orderB = b.order !== undefined && b.order !== null ? b.order : 999999999
  if (orderA !== orderB) {
    return orderA - orderB
  }
  const dateA = a.create_date || 0
  const dateB = b.create_date || 0
  if (dateA !== dateB) {
    return dateA - dateB
  }
  return (a.name || '').localeCompare(b.name || '')
}

/**
 * Validates a tag name (required, max 36 chars, no spaces or colons).
 */
export function validateTagName(name: string): 'required' | 'maxlength' | 'space' | null {
  if (!name || !name.trim()) return 'required'
  if (name.length > 36) return 'maxlength'
  if (name.includes(' ') || name.includes(':')) return 'space'
  return null
}

/**
 * Builds a lookup map of tags by ID.
 */
export function buildTagMap(tags: TagItem[]): Map<string, TagItem> {
  const map = new Map<string, TagItem>()
  for (const t of tags) {
    map.set(t.id, t)
  }
  return map
}

/**
 * Returns direct children of parentId (or root tags when parentId is empty/null), sorted.
 * For root level, tags whose parent is absent from the visible list are also treated as roots.
 */
export function getChildrenTags(tags: TagItem[], parentId?: string | null): TagItem[] {
  if (!parentId) {
    const byId = buildTagMap(tags)
    return tags
      .filter((t) => !t.parent || !byId.has(t.parent))
      .sort(tagComparator)
  }
  return tags.filter((t) => t.parent === parentId).sort(tagComparator)
}

/**
 * Checks whether a tag has at least one child tag.
 */
export function hasChildTags(tags: TagItem[], tagId: string): boolean {
  return tags.some((t) => t.parent === tagId)
}

/**
 * Returns ancestor IDs from immediate parent up to root (guarded against cycles).
 */
export function getAncestorIds(tags: TagItem[], tagId: string): string[] {
  const byId = buildTagMap(tags)
  const ancestors: string[] = []
  const visited = new Set<string>([tagId])
  let cur = byId.get(tagId)
  while (cur?.parent && !visited.has(cur.parent)) {
    visited.add(cur.parent)
    if (!byId.has(cur.parent)) break
    ancestors.push(cur.parent)
    cur = byId.get(cur.parent)
  }
  return ancestors
}

/**
 * Computes the 1-based depth of a tag (root = 1, child of root = 2, ...).
 */
export function getTagDepth(tags: TagItem[], tagId: string): number {
  const byId = buildTagMap(tags)
  if (!byId.has(tagId)) return 0
  return 1 + getAncestorIds(tags, tagId).length
}

/**
 * Computes the height of the subtree rooted at tagId (leaf = 1).
 */
export function getSubtreeHeight(tags: TagItem[], tagId: string): number {
  const childrenByParent = new Map<string, string[]>()
  for (const t of tags) {
    if (t.parent) {
      const list = childrenByParent.get(t.parent) || []
      list.push(t.id)
      childrenByParent.set(t.parent, list)
    }
  }
  const visited = new Set<string>()
  const dfs = (id: string): number => {
    if (visited.has(id)) return 0
    visited.add(id)
    const kids = childrenByParent.get(id)
    if (!kids || kids.length === 0) return 1
    let maxChild = 0
    for (const kid of kids) {
      maxChild = Math.max(maxChild, dfs(kid))
    }
    return 1 + maxChild
  }
  return dfs(tagId)
}

/**
 * Checks whether placing `movedTagId` (or a new leaf tag if omitted) under `targetParentId`
 * would exceed MAX_TAG_DEPTH (5 levels).
 */
export function wouldExceedMaxDepth(
  tags: TagItem[],
  targetParentId: string | null | undefined,
  movedTagId?: string | null,
  maxDepth = MAX_TAG_DEPTH,
): boolean {
  if (!targetParentId) {
    // Placing at root: only exceeds if the subtree itself already exceeds maxDepth
    const height = movedTagId ? getSubtreeHeight(tags, movedTagId) : 1
    return height > maxDepth
  }
  const parentDepth = getTagDepth(tags, targetParentId)
  const height = movedTagId ? getSubtreeHeight(tags, movedTagId) : 1
  return parentDepth + height > maxDepth
}

/**
 * Returns the root tag ID together with all recursive descendant tag IDs (cycle-safe).
 */
export function getSubtreeTagIds(tags: TagItem[], rootId?: string | null): string[] {
  if (!rootId) return []
  const byId = buildTagMap(tags)
  if (!byId.has(rootId)) return []
  const childrenByParent = new Map<string, string[]>()
  for (const t of tags) {
    if (t.parent) {
      const list = childrenByParent.get(t.parent) || []
      list.push(t.id)
      childrenByParent.set(t.parent, list)
    }
  }
  const result: string[] = []
  const visited = new Set<string>()
  const queue: string[] = [rootId]
  while (queue.length > 0) {
    const cur = queue.shift()!
    if (visited.has(cur)) continue
    visited.add(cur)
    result.push(cur)
    const kids = childrenByParent.get(cur)
    if (kids) {
      for (const kid of kids) {
        if (!visited.has(kid)) {
          queue.push(kid)
        }
      }
    }
  }
  return result
}

/**
 * Checks if `tagId` is equal to or a descendant of `ancestorId`.
 */
export function isDescendantOf(tags: TagItem[], tagId: string, ancestorId: string): boolean {
  if (!tagId || !ancestorId) return false
  if (tagId === ancestorId) return true
  const byId = buildTagMap(tags)
  const visited = new Set<string>([tagId])
  let cur = byId.get(tagId)
  while (cur?.parent) {
    if (cur.parent === ancestorId) return true
    if (visited.has(cur.parent)) break
    visited.add(cur.parent)
    cur = byId.get(cur.parent)
  }
  return false
}

/**
 * Returns the localized display name for a tag (uses personalSpaceLabel for personal_root tags).
 */
export function getTagDisplayName(
  tag: Pick<TagItem, 'name' | 'personal_root'> | null | undefined,
  personalSpaceLabel?: string,
): string {
  if (!tag) return ''
  if (tag.personal_root && personalSpaceLabel) {
    return personalSpaceLabel
  }
  return tag.name || ''
}

/**
 * Finds the user's personal root tag from a tag list, if present.
 */
export function findPersonalRoot(tags: TagItem[]): TagItem | null {
  return tags.find((t) => Boolean(t.personal_root)) || null
}

/**
 * Returns true if the given tag ID is a personal root tag or any descendant of a personal root tag.
 */
export function isPersonalTagItem(tags: TagItem[], tagId?: string | null): boolean {
  if (!tagId) return false
  const byId = buildTagMap(tags)
  const visited = new Set<string>()
  let cur = byId.get(tagId)
  while (cur && !visited.has(cur.id)) {
    visited.add(cur.id)
    if (cur.personal_root || cur.is_personal) {
      return true
    }
    cur = cur.parent ? byId.get(cur.parent) : undefined
  }
  return false
}

/**
 * Checks whether moving `draggedTagId` under `targetParentId` crosses the personal/public boundary
 * or attempts to move a personal root tag.
 */
export function isCrossPersonalBoundaryMove(
  tags: TagItem[],
  draggedTagId: string,
  targetParentId?: string | null,
): boolean {
  const byId = buildTagMap(tags)
  const dragged = byId.get(draggedTagId)
  if (!dragged) return false
  if (dragged.personal_root) return true
  const draggedIsPersonal = isPersonalTagItem(tags, draggedTagId)
  const targetIsPersonal = targetParentId ? isPersonalTagItem(tags, targetParentId) : false
  if (draggedIsPersonal && !targetIsPersonal) {
    return true
  }
  if (!draggedIsPersonal && targetIsPersonal) {
    return true
  }
  return false
}

/**
 * Returns full hierarchical breadcrumb string (e.g. "DCC > QMS > QP").
 */
export function getTagBreadcrumb(
  tags: TagItem[],
  tagId?: string | null,
  personalSpaceLabel?: string,
): string {
  if (!tagId || !tags.length) return ''
  const byId = buildTagMap(tags)
  let cur = byId.get(tagId)
  if (!cur) return ''
  const path: string[] = [getTagDisplayName(cur, personalSpaceLabel)]
  const visited = new Set<string>([cur.id])
  while (cur?.parent && !visited.has(cur.parent)) {
    visited.add(cur.parent)
    cur = byId.get(cur.parent)
    if (cur) {
      path.unshift(getTagDisplayName(cur, personalSpaceLabel))
    }
  }
  return path.join(' > ')
}

export interface TagSearchResult {
  visibleIds: Set<string> | null
  expandIds: Set<string>
  hasResults: boolean
}

/**
 * Computes keyword search visibility & ancestor auto-expand sets for the tag tree.
 * Matching a tag shows the tag, all its descendants, and all its ancestors (auto-expanded).
 */
export function computeTagSearchFilter(
  tags: TagItem[],
  rawQuery: string,
  personalSpaceLabel?: string,
): TagSearchResult {
  const q = (rawQuery || '').trim().toLowerCase()
  if (!q) {
    return { visibleIds: null, expandIds: new Set<string>(), hasResults: true }
  }
  const byId = buildTagMap(tags)
  const childrenByParent = new Map<string, TagItem[]>()
  for (const t of tags) {
    const pid = t.parent || '__ROOT__'
    const list = childrenByParent.get(pid) || []
    list.push(t)
    childrenByParent.set(pid, list)
  }

  const visibleIds = new Set<string>()
  const expandIds = new Set<string>()
  let matchedCount = 0

  const markDescendants = (tid: string, visited = new Set<string>()) => {
    const kids = childrenByParent.get(tid) || []
    for (const k of kids) {
      if (visited.has(k.id)) continue
      visited.add(k.id)
      visibleIds.add(k.id)
      markDescendants(k.id, visited)
    }
  }

  for (const node of tags) {
    const name = (node.name || '').toLowerCase()
    const displayName = getTagDisplayName(node, personalSpaceLabel).toLowerCase()
    const desc = (node.description || '').toLowerCase()
    if (name.includes(q) || displayName.includes(q) || desc.includes(q)) {
      matchedCount++
      visibleIds.add(node.id)
      markDescendants(node.id)
      let p = node.parent
      let guard = 0
      while (p && byId.has(p) && guard < 20) {
        visibleIds.add(p)
        expandIds.add(p)
        p = byId.get(p)?.parent
        guard++
      }
    }
  }

  return {
    visibleIds,
    expandIds,
    hasResults: matchedCount > 0,
  }
}

export interface FlattenedTagOutline {
  id: string
  name: string
  color: string
  code: string
  pathText: string
}

/**
 * Flattens non-container tags in depth-first hierarchical order with outline numbering (1, 1.1, ...).
 */
export function flattenTagsWithOutline(
  tags: TagItem[],
  personalSpaceLabel?: string,
): FlattenedTagOutline[] {
  const list: FlattenedTagOutline[] = []
  const visited = new Set<string>()

  const traverse = (parentId: string | null, prefixCode: string, pathNames: string[]) => {
    const children = getChildrenTags(tags, parentId)
    children.forEach((child, idx) => {
      if (visited.has(child.id)) return
      visited.add(child.id)
      const code = prefixCode ? `${prefixCode}.${idx + 1}` : String(idx + 1)
      const displayName = getTagDisplayName(child, personalSpaceLabel)
      const currentPath = [...pathNames, displayName]
      if (!child.is_container) {
        list.push({
          id: child.id,
          name: displayName,
          color: child.color || '#3a87ad',
          code,
          pathText: currentPath.join(' > '),
        })
      }
      traverse(child.id, code, currentPath)
    })
  }

  traverse(null, '', [])
  return list
}
