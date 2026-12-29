const RELOAD_STORAGE_KEY = 'fbv_chunk_reload_at'
export const CHUNK_RELOAD_COOLDOWN_MS = 15_000

const CHUNK_ERROR_PATTERNS = [
  /failed to fetch dynamically imported module/i,
  /importing a module script failed/i,
  /error loading dynamically imported module/i,
  /loading chunk [\d\w-]+ failed/i,
  /loading css chunk [\d\w-]+ failed/i,
  /chunkloaderror/i,
  /unable to preload css/i,
]

/**
 * Returns true if the error looks like a stale hashed JS/CSS chunk 404 after a
 * Docker or Portable deployment upgrade.
 */
export function isChunkLoadError(err: unknown): boolean {
  if (!err) return false
  const name = typeof err === 'object' && 'name' in err ? String((err as { name?: unknown }).name ?? '') : ''
  const message = typeof err === 'object' && 'message' in err
    ? String((err as { message?: unknown }).message ?? '')
    : String(err)
  const combined = `${name} ${message}`
  return CHUNK_ERROR_PATTERNS.some((re) => re.test(combined))
}

/**
 * Reloads the page at most once within CHUNK_RELOAD_COOLDOWN_MS to recover from
 * stale SPA chunks after an upgrade without ever entering an infinite reload loop.
 */
export function triggerSafeReload(
  options: {
    nowMs?: number
    storage?: Pick<Storage, 'getItem' | 'setItem'> | null
    reloadFn?: () => void
  } = {},
): boolean {
  const now = options.nowMs ?? Date.now()
  const storage = options.storage !== undefined
    ? options.storage
    : (typeof sessionStorage !== 'undefined' ? sessionStorage : null)
  const reloadFn = options.reloadFn ?? (() => {
    if (typeof window !== 'undefined') {
      window.location.reload()
    }
  })

  if (storage) {
    try {
      const raw = storage.getItem(RELOAD_STORAGE_KEY)
      if (raw) {
        const last = Number.parseInt(raw, 10)
        if (Number.isFinite(last) && now - last < CHUNK_RELOAD_COOLDOWN_MS) {
          return false
        }
      }
      storage.setItem(RELOAD_STORAGE_KEY, String(now))
    } catch {
      // If sessionStorage is blocked (e.g. strict privacy mode), refuse automatic reload to prevent loops
      return false
    }
  }

  reloadFn()
  return true
}

/**
 * Triggers a throttled reload only when the given error matches a chunk/module load failure.
 */
export function triggerSafeReloadOnChunkError(
  err: unknown,
  options: {
    nowMs?: number
    storage?: Pick<Storage, 'getItem' | 'setItem'> | null
    reloadFn?: () => void
  } = {},
): boolean {
  if (!isChunkLoadError(err)) {
    return false
  }
  return triggerSafeReload(options)
}
