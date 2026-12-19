import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'

declare module 'vue-router' {
  interface RouteMeta {
    title?: string
    nav?: 'overview' | 'incidents' | 'eval'
  }
}

const routes: RouteRecordRaw[] = [
  {
    path: '/',
    name: 'overview',
    component: () => import('@/pages/OverviewPage.vue'),
    meta: { title: '概览', nav: 'overview' }
  },
  {
    path: '/incidents',
    name: 'incident-list',
    component: () => import('@/pages/IncidentListPage.vue'),
    meta: { title: '排障会话', nav: 'incidents' }
  },
  {
    path: '/incidents/:threadId',
    name: 'incident-detail',
    component: () => import('@/pages/IncidentDetailPage.vue'),
    meta: { title: '排障详情', nav: 'incidents' }
  },
  {
    path: '/eval',
    name: 'eval-list',
    component: () => import('@/pages/EvalReportListPage.vue'),
    meta: { title: '评测报告', nav: 'eval' }
  },
  {
    path: '/eval/:runBatchId',
    name: 'eval-detail',
    component: () => import('@/pages/EvalReportDetailPage.vue'),
    meta: { title: '评测详情', nav: 'eval' }
  },
  {
    path: '/:pathMatch(.*)*',
    redirect: '/'
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

router.afterEach((to) => {
  const title = to.meta.title
  document.title = title ? `${title} · Nexus AIOps` : 'Nexus AIOps'
})

export default router
