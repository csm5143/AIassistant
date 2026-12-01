import { createRouter, createWebHistory } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { consoleSection } from '@/utils/assistantConsole'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/evaluations', redirect: { name: 'Chat', params: { sessionId: 'new' }, query: { console: 'evaluations' } } },
    { path: '/', redirect: { name: 'Chat', params: { sessionId: 'new' } } },
    { path: '/login', redirect: { name: 'Chat', params: { sessionId: 'new' }, query: { login: '1' } } },
    {
      path: '/chat',
      redirect: '/chat/new',
    },
    {
      path: '/chat/:sessionId',
      name: 'Chat',
      component: () => import('@/views/Chat.vue'),
    },
    {
      path: '/knowledge',
      name: 'Knowledge',
      component: () => import('@/views/Knowledge.vue'),
      meta: { auth: true },
    },
    {
      path: '/research/:sessionId?',
      name: 'Research',
      component: () => import('@/views/Research.vue'),
      meta: { auth: true },
    },
    {
      path: '/admin/:pathMatch(.*)*',
      redirect: to => ({ name: 'Chat', params: { sessionId: 'new' }, query: { console: consoleSection(Array.isArray(to.params.pathMatch) && to.params.pathMatch.length === 1 ? to.params.pathMatch[0] : undefined) ?? 'dashboard' } }),
    },
    {
      path: '/:pathMatch(.*)*',
      redirect: { name: 'Chat', params: { sessionId: 'new' } },
    },
  ],
})

router.beforeEach(async (to, _from, next) => {
  const auth = useAuthStore()
  await auth.initializeLocalAccess()

  // Restore profile from token if needed
  if (auth.isLoggedIn && !auth.profile) {
    try {
      await auth.fetchProfile()
    } catch {
      auth.logout()
    }
  }

  // Auth-required pages
  if (to.meta.auth && !auth.isLoggedIn) {
    // Store intended path so chat can show auth modal and redirect
    sessionStorage.setItem('authRedirect', to.fullPath)
    return next({ name: 'Chat', params: { sessionId: 'new' }, query: { login: '1' }, replace: true })
  }

  // Old console bookmarks land in the chat. Do not keep their open command for non-admins.
  if (to.name === 'Chat' && 'console' in to.query && !auth.isAdmin) {
    if (to.query.console === 'evaluations' && !auth.isLoggedIn) {
      sessionStorage.setItem('authRedirect', '/evaluations')
      return next({ name: 'Chat', params: { sessionId: 'new' }, query: { login: '1' }, replace: true })
    }
    const { console: _console, ...query } = to.query
    return next({ path: to.path, query, hash: to.hash, replace: true })
  }

  next()
})

export default router
