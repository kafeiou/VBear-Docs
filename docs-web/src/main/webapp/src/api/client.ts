import axios, { AxiosError } from 'axios'

export interface ApiErrorInfo {
  status: number
  type: string
  message: string
  data: Record<string, unknown> | null
}

const api = axios.create({
  baseURL: 'api',
  withCredentials: true,
})

/**
 * Serializes a plain key-value object into application/x-www-form-urlencoded body
 * as expected by Jersey @FormParam endpoints.
 */
export function toFormBody(params: Record<string, unknown>): URLSearchParams {
  const form = new URLSearchParams()
  for (const [key, val] of Object.entries(params)) {
    if (val === undefined || val === null) continue
    if (Array.isArray(val)) {
      for (const item of val) {
        if (item !== undefined && item !== null) {
          form.append(key, String(item))
        }
      }
    } else {
      form.append(key, String(val))
    }
  }
  return form
}

export function extractApiError(err: unknown): ApiErrorInfo {
  if (axios.isAxiosError(err)) {
    const axiosErr = err as AxiosError<Record<string, unknown>>
    const data = axiosErr.response?.data && typeof axiosErr.response.data === 'object'
      ? axiosErr.response.data
      : null
    return {
      status: axiosErr.response?.status ?? 0,
      type: typeof data?.type === 'string' ? data.type : 'UnknownError',
      message: typeof data?.message === 'string' ? data.message : (axiosErr.message || 'Request failed'),
      data,
    }
  }
  return {
    status: 0,
    type: 'UnknownError',
    message: err instanceof Error ? err.message : String(err),
    data: null,
  }
}

api.interceptors.response.use(
  (response) => response,
  (error: AxiosError<Record<string, unknown>>) => {
    const status = error.response?.status
    const errType = error.response?.data?.type
    if (status === 503 && (errType === 'SystemRestoring' || errType === 'SystemBackingUp') && typeof window !== 'undefined') {
      const hash = window.location.hash || ''
      if (!hash.startsWith('#/login')) {
        window.location.hash = '#/login'
        window.location.reload()
      }
      return Promise.reject(error)
    }
    if (status === 401 && typeof window !== 'undefined') {
      const hash = window.location.hash || ''
      const isPublic = hash.startsWith('#/login') || hash.startsWith('#/share/') || hash.startsWith('#/password-reset/')
      if (!isPublic) {
        window.location.hash = '#/login'
      }
    }
    return Promise.reject(error)
  },
)

export default api
