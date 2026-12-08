import type { RouteRecordRaw } from 'vue-router'

export const appRoutes: RouteRecordRaw[] = [
  {
    path: '/',
    name: 'home',
    redirect: '/dataRoom/page/index',
  },
  {
    path: '/dataRoom/agent',
    name: 'agentHome',
    meta: { access: 'developer' },
    component: () => import('@/dataRoom/agent-home/index.vue'),
  },
  {
    path: '/login',
    name: 'login',
    component: () => import('@/dataRoom/login/Login.vue'),
  },
  {
    path: '/error',
    name: 'error',
    component: () => import('@/dataRoom/error.vue'),
  },
  {
    path: '/dataRoom',
    name: 'dataRoom',
    component: () => import('@/dataRoom/layout/UpDownLayout.vue'),
    meta: { access: 'signedIn' },
    redirect: '/dataRoom/page/index',
    children: [
      {
        path: 'published',
        name: 'published',
        component: () => import('@/dataRoom/published/index.vue'),
      },
      {
        path: 'page/index',
        name: 'page',
        meta: { access: 'developer' },
        component: () => import('@/dataRoom/page/index.vue'),
      },
      {
        path: 'resource/index',
        name: 'resource',
        meta: { access: 'developer' },
        component: () => import('@/dataRoom/resource/index.vue'),
      },
      {
        path: 'dataSource/index',
        name: 'dataSource',
        meta: { access: 'developer' },
        component: () => import('@/dataRoom/data-source/index.vue'),
      },
      {
        path: 'dataset/index',
        name: 'dataset',
        meta: { access: 'developer' },
        component: () => import('@/dataRoom/dataset/index.vue'),
      },
      {
        path: 'map/index',
        name: 'map',
        meta: { access: 'developer' },
        component: () => import('@/dataRoom/map/index.vue'),
      },
      {
        path: 'console',
        name: 'console',
        component: () => import('@/dataRoom/console/ConsoleLayout.vue'),
        redirect: '/dataRoom/console/profile',
        children: [
          {
            path: 'user',
            name: 'consoleUser',
            meta: { access: 'manager' },
            component: () => import('@/dataRoom/user/index.vue'),
          },
          {
            path: 'profile',
            name: 'consoleProfile',
            component: () => import('@/dataRoom/profile/index.vue'),
          },
          {
            path: 'log',
            name: 'consoleAccessLog',
            meta: { access: 'manager' },
            component: () => import('@/dataRoom/operation-log/index.vue'),
          },
          {
            path: 'ai-generation',
            name: 'consoleAiGeneration',
            meta: { access: 'developer' },
            component: () => import('@/dataRoom/ai-generation/index.vue'),
          },
          {
            path: 'model-sources',
            name: 'consoleModelSources',
            meta: { access: 'manager' },
            component: () => import('@/dataRoom/agent-models/index.vue'),
          },
          {
            path: 'access-log',
            redirect: '/dataRoom/console/log',
          },
        ],
      },
      {
        path: 'profile',
        redirect: '/dataRoom/console/profile',
      },
      {
        path: 'user',
        redirect: '/dataRoom/console/user',
      },
    ],
  },
  {
    path: '/dataRoom/visualScreenDesigner/:pageCode',
    name: 'visualScreenDesigner',
    meta: { access: 'developer' },
    component: () => import('@/dataRoom/visual-screen-designer/VisualScreenDesigner.vue'),
  },
  {
    path: '/dataRoom/visualScreenPreview/:pageStatus/:pageCode',
    name: 'visualScreenPreview',
    component: () => import('@/dataRoom/visual-screen-designer/preview/VisualScreenPreview.vue'),
  },
  {
    path: '/dataRoom/pageDesigner/:pageCode',
    name: 'pageDesigner',
    meta: { access: 'developer' },
    component: () => import('@/dataRoom/page-designer/PageDesigner.vue'),
  },
  {
    path: '/dataRoom/pagePreviewer/:pageStatus/:pageCode',
    name: 'pagePreviewer',
    component: () => import('@/dataRoom/page-designer/preview/PagePreviewer.vue'),
  },
]
