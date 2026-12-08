import assert from 'node:assert/strict'
import test from 'node:test'
import { createMemoryHistory, createRouter } from 'vue-router'
import { appRoutes } from './routes.ts'
import { getAccessRedirect, isAccessLevel } from '../dataRoom/access/permissions.ts'

const router = createRouter({ history: createMemoryHistory(), routes: appRoutes })

test('visitor entry and personal profile are signed-in routes while developer pages require developer', () => {
  for (const path of ['/dataRoom/published', '/dataRoom/console/profile']) {
    assert.equal(router.resolve(path).meta.access, 'signedIn')
  }
  for (const path of ['/dataRoom/page/index', '/dataRoom/resource/index', '/dataRoom/dataSource/index', '/dataRoom/dataset/index', '/dataRoom/map/index', '/dataRoom/pageDesigner/p1', '/dataRoom/visualScreenDesigner/s1']) {
    const access = router.resolve(path).meta.access
    assert.equal(access, 'developer')
    assert.equal(isAccessLevel(access) && getAccessRedirect('sharer', access), '/dataRoom/published')
  }
})

test('console user, logs and model sources require manager while MCP configuration allows developer', () => {
  for (const path of ['/dataRoom/console/user', '/dataRoom/console/log', '/dataRoom/console/model-sources']) {
    assert.equal(router.resolve(path).meta.access, 'manager')
  }
  assert.equal(router.resolve('/dataRoom/console/ai-generation').meta.access, 'developer')
})

test('published share previews bypass the current-user route guard', () => {
  for (const path of ['/dataRoom/pagePreviewer/published/p1?shareToken=test', '/dataRoom/visualScreenPreview/published/s1?shareToken=test', '/login', '/error']) {
    assert.equal(isAccessLevel(router.resolve(path).meta.access), false)
  }
})
