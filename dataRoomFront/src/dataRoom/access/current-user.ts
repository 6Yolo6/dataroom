import { readonly, shallowRef } from 'vue'
import request from '@/dataRoom/utils/request'
import { getCookie } from '@/dataRoom/utils/cookie'

export interface CurrentUser {
  id?: string
  account?: string
  realName?: string
  username?: string
  role?: string
}

const state = shallowRef<CurrentUser | null>(null)
export const currentUser = readonly(state)
let pending: Promise<CurrentUser> | null = null
let pendingToken = ''
let revision = 0

// Roles are refreshed from the server on protected navigation, never read from browser storage.
export const loadCurrentUser = (): Promise<CurrentUser> => {
  const token = getCookie()
  if (pending && pendingToken === token) return pending
  if (pendingToken !== token) state.value = null
  pendingToken = token
  const requestRevision = ++revision
  const promise = request.get<CurrentUser>('/dataRoom/user/current')
    .then((user) => {
      if (requestRevision === revision) state.value = user
      return user
    })
    .catch((error: unknown) => {
      if (requestRevision === revision) state.value = null
      throw error
    })
    .finally(() => {
      if (pending === promise) pending = null
    })
  pending = promise
  return promise
}

export const clearCurrentUser = () => {
  revision += 1
  pending = null
  pendingToken = ''
  state.value = null
}
