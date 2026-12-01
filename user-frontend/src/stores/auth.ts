import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import type { UserProfile } from '@/api'
import { login as apiLogin, getMe, startLocalAccess } from '@/api'

export const useAuthStore = defineStore('auth', () => {
  const token = ref(localStorage.getItem('token') || '')
  const refreshToken = ref(localStorage.getItem('refreshToken') || '')
  const profile = ref<UserProfile | null>(null)
  const localMode = ref(false)
  let localAccessCheck: Promise<void> | undefined

  const isLoggedIn = computed(() => !!token.value)
  const isAdmin = computed(() => profile.value?.scope === 'admin' || profile.value?.roles?.includes('ADMIN'))

  async function renewLocalAccess() {
    const { data } = await startLocalAccess()
    token.value = data.data.accessToken
    profile.value = data.data.profile
    localMode.value = true
    return token.value
  }

  function initializeLocalAccess() {
    if (!['localhost', '127.0.0.1'].includes(window.location.hostname)) return
    localAccessCheck ??= renewLocalAccess().then(() => {}).catch(() => {})
    return localAccessCheck
  }

  async function login(username: string, password: string, scope?: string) {
    const { data } = await apiLogin({ username, password, scope })
    const res = data.data
    token.value = res.accessToken
    refreshToken.value = res.refreshToken
    profile.value = res.profile
    localStorage.setItem('token', res.accessToken)
    localStorage.setItem('refreshToken', res.refreshToken)
    return res
  }

  async function fetchProfile() {
    try {
      const { data } = await getMe()
      profile.value = data.data
    } catch {
      logout()
    }
  }

  function logout() {
    token.value = ''
    refreshToken.value = ''
    profile.value = null
    localStorage.removeItem('token')
    localStorage.removeItem('refreshToken')
  }

  return { token, refreshToken, profile, localMode, isLoggedIn, isAdmin, initializeLocalAccess, renewLocalAccess, login, fetchProfile, logout }
})
