import { createRouter, createWebHashHistory, type RouteLocationRaw } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { triggerSafeReloadOnChunkError } from '@/utils/chunkRecovery'

export interface RouteAuthMeta {
  public?: boolean
  requiresAdmin?: boolean
  requiresTagManager?: boolean
  requiresWorkflowManager?: boolean
}

export interface GuardAuthState {
  isAnonymous: boolean
  isAdmin: boolean
  canManageTags: boolean
  canManageWorkflows: boolean
  serverUnavailable?: boolean
}

/**
 * Pure navigation-guard decision helper (unit-tested in router.spec.ts).
 */
export function resolveNavGuard(
  meta: RouteAuthMeta,
  auth: GuardAuthState,
): RouteLocationRaw | null {
  if (!meta.public && (auth.serverUnavailable || auth.isAnonymous)) {
    return { name: 'login' }
  }
  if (meta.requiresAdmin && !auth.isAdmin) {
    return { name: 'tagadmin' }
  }
  if (meta.requiresTagManager && !auth.canManageTags) {
    return { name: 'tagadmin' }
  }
  if (meta.requiresWorkflowManager && !auth.canManageWorkflows) {
    return { name: 'workflow' }
  }
  return null
}

const router = createRouter({
  history: createWebHashHistory(),
  routes: [
    {
      path: '/login',
      name: 'login',
      component: () => import('@/views/LoginView.vue'),
      meta: { public: true },
    },
    {
      path: '/password-reset/:key',
      name: 'password-reset',
      component: () => import('@/views/PasswordResetView.vue'),
      props: (route) => ({ resetKey: String(route.params.key || '') }),
      meta: { public: true },
    },
    {
      path: '/passwordreset/:key',
      redirect: (to) => ({ name: 'password-reset', params: { key: to.params.key } }),
    },
    {
      path: '/share/:documentId/:shareId',
      name: 'share',
      component: () => import('@/views/ShareView.vue'),
      meta: { public: true },
    },
    {
      path: '/onlyoffice/:documentId/:fileId',
      name: 'onlyoffice-editor',
      component: () => import('@/views/OnlyOfficeEditorView.vue'),
      meta: {},
    },
    {
      path: '/',
      component: () => import('@/views/AppLayout.vue'),
      children: [
        {
          path: '',
          redirect: { name: 'tagadmin' },
        },
        {
          path: 'tag',
          redirect: (to) => ({ name: 'tagadmin', query: to.query }),
        },
        {
          path: 'tag/:id',
          redirect: (to) => ({ name: 'tagadmin-edit', params: { id: to.params.id }, query: to.query }),
        },
        {
          path: 'tag/:tagId/document/:id/edit',
          redirect: (to) => ({ name: 'tagadmin-doc-edit', params: { id: to.params.id }, query: to.query }),
        },
        {
          path: 'tag/:tagId/document/:id/view/:tab?',
          redirect: (to) => ({
            name: 'tagadmin-doc-view-tab',
            params: { id: to.params.id, tab: String(to.params.tab || 'content') },
            query: to.query,
          }),
        },
        {
          path: 'tagadmin',
          component: () => import('@/views/tag/TagAdminLayout.vue'),
          children: [
            {
              path: '',
              name: 'tagadmin',
              component: () => import('@/views/tag/TagAdminDefaultView.vue'),
            },
            {
              path: 'document-add',
              name: 'tagadmin-doc-add',
              component: () => import('@/views/document/DocumentEditView.vue'),
            },
            {
              path: 'document/:id',
              name: 'tagadmin-doc',
              component: () => import('@/views/tag/TagAdminDocumentView.vue'),
              children: [
                {
                  path: 'view',
                  redirect: (to) => ({
                    name: 'tagadmin-doc-view-tab',
                    params: { id: to.params.id, tab: 'content' },
                    query: to.query,
                  }),
                },
                {
                  path: 'view/:tab(content|workflow|permissions|activity)',
                  name: 'tagadmin-doc-view-tab',
                  component: () => import('@/views/document/DocumentView.vue'),
                },
                {
                  path: 'edit',
                  name: 'tagadmin-doc-edit',
                  component: () => import('@/views/document/DocumentEditView.vue'),
                },
              ],
            },
            {
              path: ':id',
              name: 'tagadmin-edit',
              component: () => import('@/views/tag/TagEditView.vue'),
            },
          ],
        },
        {
          path: 'document/trash',
          redirect: { name: 'settings-trash' },
        },
        {
          path: 'trash',
          redirect: { name: 'settings-trash' },
        },
        {
          path: 'document',
          component: () => import('@/views/document/DocumentLayout.vue'),
          children: [
            {
              path: '',
              name: 'document-default',
              component: () => import('@/views/document/DocumentDefaultView.vue'),
            },
            {
              path: 'add',
              name: 'document-add',
              component: () => import('@/views/document/DocumentEditView.vue'),
            },
            {
              path: 'edit/:id',
              name: 'document-edit',
              component: () => import('@/views/document/DocumentEditView.vue'),
            },
            {
              path: 'view/:id',
              name: 'document-view',
              component: () => import('@/views/document/DocumentView.vue'),
            },
            {
              path: 'view/:id/:tab(content|workflow|permissions|activity)',
              name: 'document-view-tab',
              component: () => import('@/views/document/DocumentView.vue'),
            },
          ],
        },
        {
          path: 'workflow/document/:id',
          name: 'workflow-document-view',
          component: () => import('@/views/workflow/WorkflowDocumentView.vue'),
        },
        {
          path: 'workflow/document/:id/:tab(content|workflow|permissions|activity)',
          name: 'workflow-document-view-tab',
          component: () => import('@/views/workflow/WorkflowDocumentView.vue'),
        },
        {
          path: 'workflow',
          component: () => import('@/views/workflow/WorkflowCenterView.vue'),
          children: [
            {
              path: '',
              name: 'workflow',
              component: { render: () => null },
              meta: {},
            },
            {
              path: 'manage',
              name: 'workflow-manage',
              component: () => import('@/views/workflow/WorkflowManageView.vue'),
              meta: { requiresWorkflowManager: true },
            },
            {
              path: 'manage/add',
              name: 'workflow-manage-add',
              component: () => import('@/views/workflow/WorkflowManageEditView.vue'),
              meta: { requiresWorkflowManager: true },
            },
            {
              path: 'manage/edit/:id',
              name: 'workflow-manage-edit',
              component: () => import('@/views/workflow/WorkflowManageEditView.vue'),
              meta: { requiresWorkflowManager: true },
            },
          ],
        },
        {
          path: 'settings/workflow',
          redirect: { name: 'workflow-manage' },
        },
        {
          path: 'settings/workflow/add',
          redirect: { name: 'workflow-manage-add' },
        },
        {
          path: 'settings/workflow/edit/:id',
          redirect: (to) => ({ name: 'workflow-manage-edit', params: { id: to.params.id } }),
        },
        {
          path: 'user',
          component: () => import('@/views/usergroup/UserGroupLayout.vue'),
          children: [
            {
              path: '',
              name: 'user',
              component: () => import('@/views/usergroup/UserGroupDefaultView.vue'),
            },
            {
              path: ':username',
              name: 'user-profile',
              component: () => import('@/views/usergroup/UserProfileView.vue'),
            },
          ],
        },
        {
          path: 'group',
          component: () => import('@/views/usergroup/UserGroupLayout.vue'),
          children: [
            {
              path: ':name',
              name: 'group-profile',
              component: () => import('@/views/usergroup/GroupProfileView.vue'),
            },
          ],
        },
        {
          path: 'plugin/:id',
          name: 'plugin',
          component: () => import('@/views/PluginView.vue'),
          props: true,
        },
        {
          path: 'notifications',
          name: 'notifications',
          component: () => import('@/views/NotificationsCenterView.vue'),
        },
        {
          path: 'settings',
          name: 'settings',
          component: () => import('@/views/settings/SettingsLayout.vue'),
          redirect: { name: 'settings-account' },
          children: [
            {
              path: 'trash',
              name: 'settings-trash',
              component: () => import('@/views/TrashView.vue'),
            },
            {
              path: 'account',
              name: 'settings-account',
              component: () => import('@/views/settings/SettingsAccountView.vue'),
            },
            {
              path: 'delegation',
              name: 'settings-delegation',
              component: () => import('@/views/settings/SettingsDelegationView.vue'),
            },
            {
              path: 'security',
              name: 'settings-security',
              component: () => import('@/views/settings/SettingsSecurityView.vue'),
            },
            {
              path: 'session',
              name: 'settings-session',
              component: () => import('@/views/settings/SettingsSessionView.vue'),
            },
            {
              path: 'share',
              name: 'settings-share',
              component: () => import('@/views/settings/SettingsShareView.vue'),
            },
            {
              path: 'user',
              name: 'settings-user',
              component: () => import('@/views/settings/SettingsUsersView.vue'),
              meta: { requiresAdmin: true },
              children: [
                {
                  path: 'add',
                  name: 'settings-user-add',
                  component: () => import('@/views/settings/SettingsUserEditView.vue'),
                  meta: { requiresAdmin: true },
                },
                {
                  path: 'edit/:username',
                  name: 'settings-user-edit',
                  component: () => import('@/views/settings/SettingsUserEditView.vue'),
                  meta: { requiresAdmin: true },
                },
              ],
            },
            {
              path: 'group',
              name: 'settings-group',
              component: () => import('@/views/settings/SettingsGroupsView.vue'),
              meta: { requiresAdmin: true },
              children: [
                {
                  path: 'add',
                  name: 'settings-group-add',
                  component: () => import('@/views/settings/SettingsGroupEditView.vue'),
                  meta: { requiresAdmin: true },
                },
                {
                  path: 'edit/:name',
                  name: 'settings-group-edit',
                  component: () => import('@/views/settings/SettingsGroupEditView.vue'),
                  meta: { requiresAdmin: true },
                },
              ],
            },
            {
              path: 'vocabulary',
              name: 'settings-vocabulary',
              component: () => import('@/views/settings/SettingsVocabularyView.vue'),
              meta: { requiresAdmin: true },
            },
            {
              path: 'config',
              name: 'settings-config',
              component: () => import('@/views/settings/SettingsConfigView.vue'),
              meta: { requiresAdmin: true },
            },
            {
              path: 'metadata',
              name: 'settings-metadata',
              component: () => import('@/views/settings/SettingsMetadataView.vue'),
              meta: { requiresAdmin: true },
            },
            {
              path: 'inbox',
              name: 'settings-inbox',
              component: () => import('@/views/settings/SettingsInboxView.vue'),
              meta: { requiresAdmin: true },
            },
            {
              path: 'ldap',
              name: 'settings-ldap',
              component: () => import('@/views/settings/SettingsLdapView.vue'),
              meta: { requiresAdmin: true },
            },
            {
              path: 'monitoring',
              name: 'settings-monitoring',
              component: () => import('@/views/settings/SettingsMonitoringView.vue'),
              meta: { requiresAdmin: true },
            },
            {
              path: 'backup',
              name: 'settings-backup',
              component: () => import('@/views/settings/SettingsBackupView.vue'),
              meta: { requiresAdmin: true },
            },
            {
              path: 'plugins',
              name: 'settings-plugins',
              component: () => import('@/views/settings/SettingsPluginsView.vue'),
              meta: { requiresAdmin: true },
            },
            {
              path: 'sbom',
              name: 'settings-sbom',
              component: () => import('@/views/settings/SettingsSbomView.vue'),
              meta: { requiresAdmin: true },
            },
          ],
        },
      ],
    },
    {
      path: '/:pathMatch(.*)*',
      name: 'not-found',
      component: () => import('@/views/NotFoundView.vue'),
      meta: { public: true },
    },
  ],
})

router.beforeEach(async (to) => {
  const auth = useAuthStore()
  if (!auth.initialized) {
    await auth.refreshUser()
  }
  const decision = resolveNavGuard(to.meta as RouteAuthMeta, {
    isAnonymous: auth.isAnonymous,
    isAdmin: auth.isAdmin,
    canManageTags: auth.canManageTags,
    canManageWorkflows: auth.canManageWorkflows,
    serverUnavailable: auth.serverUnavailable,
  })
  if (decision) return decision
  if (to.name === 'login' && auth.isAuthenticated) {
    return { name: 'tagadmin' }
  }
  return true
})

router.onError((err) => {
  triggerSafeReloadOnChunkError(err)
})

export default router
