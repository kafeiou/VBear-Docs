import { describe, expect, it, vi } from 'vitest'
import {
  CHUNK_RELOAD_COOLDOWN_MS,
  isChunkLoadError,
  triggerSafeReload,
  triggerSafeReloadOnChunkError,
} from './chunkRecovery'

function makeMemoryStorage() {
  const map = new Map<string, string>()
  return {
    getItem: (k: string) => map.get(k) ?? null,
    setItem: (k: string, v: string) => {
      map.set(k, v)
    },
  }
}

describe('chunkRecovery', () => {
  it('recognizes stale Vite/Webpack chunk load errors and ignores unrelated errors', () => {
    expect(isChunkLoadError(new TypeError('Failed to fetch dynamically imported module: https://doc.example.com/assets/AppLayout-abc123.js'))).toBe(true)
    expect(isChunkLoadError(new Error('Importing a module script failed.'))).toBe(true)
    expect(isChunkLoadError(new Error('Unable to preload CSS for assets/TagAdmin-123.css'))).toBe(true)
    const namedErr = new Error('timeout')
    namedErr.name = 'ChunkLoadError'
    expect(isChunkLoadError(namedErr)).toBe(true)

    expect(isChunkLoadError(new Error('Network Error'))).toBe(false)
    expect(isChunkLoadError(new Error('Request failed with status code 403'))).toBe(false)
    expect(isChunkLoadError(null)).toBe(false)
  })

  it('reloads once and enforces cooldown to prevent infinite reload loops', () => {
    const storage = makeMemoryStorage()
    const reloadFn = vi.fn()

    expect(triggerSafeReload({ nowMs: 1000, storage, reloadFn })).toBe(true)
    expect(reloadFn).toHaveBeenCalledTimes(1)

    // Within cooldown window -> suppressed
    expect(triggerSafeReload({ nowMs: 1000 + CHUNK_RELOAD_COOLDOWN_MS - 1, storage, reloadFn })).toBe(false)
    expect(reloadFn).toHaveBeenCalledTimes(1)

    // After cooldown window -> allowed again
    expect(triggerSafeReload({ nowMs: 1000 + CHUNK_RELOAD_COOLDOWN_MS + 1, storage, reloadFn })).toBe(true)
    expect(reloadFn).toHaveBeenCalledTimes(2)
  })

  it('refuses reload when storage throws (prevents infinite loops in locked-down browsers)', () => {
    const brokenStorage = {
      getItem: () => {
        throw new Error('SecurityError')
      },
      setItem: () => {
        throw new Error('SecurityError')
      },
    }
    const reloadFn = vi.fn()
    expect(triggerSafeReload({ nowMs: 1000, storage: brokenStorage, reloadFn })).toBe(false)
    expect(reloadFn).not.toHaveBeenCalled()
  })

  it('only reloads via triggerSafeReloadOnChunkError when error is a chunk failure', () => {
    const storage = makeMemoryStorage()
    const reloadFn = vi.fn()

    expect(triggerSafeReloadOnChunkError(new Error('ValidationError'), { nowMs: 1000, storage, reloadFn })).toBe(false)
    expect(reloadFn).not.toHaveBeenCalled()

    expect(
      triggerSafeReloadOnChunkError(
        new TypeError('Failed to fetch dynamically imported module: /assets/Foo.js'),
        { nowMs: 1000, storage, reloadFn },
      ),
    ).toBe(true)
    expect(reloadFn).toHaveBeenCalledTimes(1)
  })
})
