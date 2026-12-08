import assert from 'node:assert/strict'
import test from 'node:test'
import { canPageAction, canOpenPublishedPage, getAccessRedirect, getUserRoles, hasUserRole, isViewerOnlySubject, validatePageGrants } from './permissions.ts'

test('server role combinations inherit developer and viewer access', () => {
  assert.deepEqual([...getUserRoles('manager')], ['manager', 'developer', 'sharer'])
  assert.equal(hasUserRole(' developer , sharer ', 'developer'), true)
  assert.equal(hasUserRole('sharer', 'developer'), false)
  assert.equal(hasUserRole('unrecognized', 'manager'), false)
})

test('visitor direct designer navigation returns to published boards and manager routes return to profile', () => {
  assert.equal(getAccessRedirect('sharer', 'developer'), '/dataRoom/published')
  assert.equal(getAccessRedirect('developer', 'manager'), '/dataRoom/console/profile')
  assert.equal(getAccessRedirect('manager', 'developer'), null)
  assert.equal(getAccessRedirect('sharer', 'signedIn'), null)
  assert.equal(getAccessRedirect('', 'developer'), '/dataRoom/published')
})

test('page actions fail closed when permissions are missing and never treat edit as view', () => {
  assert.equal(canPageAction({ pageType: 'page', pageStatus: 'published' }, 'design'), false)
  const page = { pageType: 'page', pageStatus: 'published', permissions: { edit: true } }
  assert.equal(canPageAction(page, 'design'), true)
  assert.equal(canPageAction(page, 'copy'), true)
  assert.equal(canPageAction(page, 'preview'), false)
  assert.equal(canPageAction(page, 'delete'), false)
  assert.equal(canPageAction(page, 'access'), false)
})

test('unpublished access requires both view and publish, offline uses publish permission', () => {
  const draft = { pageType: 'visualScreen', pageStatus: 'design', permissions: { view: true } }
  assert.equal(canPageAction(draft, 'preview'), false)
  assert.equal(canPageAction({ ...draft, permissions: { view: true, publish: true } }, 'preview'), true)
  assert.equal(canPageAction({ ...draft, permissions: { publish: true } }, 'preview'), false)
  assert.equal(canPageAction({ ...draft, permissions: { publish: true } }, 'publish'), true)
  const published = { ...draft, pageStatus: 'PUBLISHED', permissions: { view: true, publish: true } }
  assert.equal(canPageAction(published, 'offline'), true)
  assert.equal(canPageAction(published, 'publish'), false)
})

test('directories can be renamed or authorized without getting designer or publish actions', () => {
  const directory = { pageType: 'directory', permissions: { edit: true, view: true, publish: true, manage: true } }
  assert.equal(canPageAction(directory, 'rename'), true)
  assert.equal(canPageAction(directory, 'access'), true)
  for (const action of ['design', 'copy', 'preview', 'publish', 'offline', 'share'] as const) {
    assert.equal(canPageAction(directory, action), false)
  }
})

test('viewer-only grants follow effective roles for both role and user subjects', () => {
  assert.equal(isViewerOnlySubject({ subjectType: 'ROLE', subjectId: 'sharer' }), true)
  assert.equal(isViewerOnlySubject({ subjectType: 'USER', subjectId: 'viewer-id' }, 'sharer'), true)
  assert.equal(isViewerOnlySubject({ subjectType: 'USER', subjectId: 'dev-id' }, 'developer,sharer'), false)
  assert.equal(isViewerOnlySubject({ subjectType: 'USER', subjectId: 'admin-id' }, 'manager'), false)
})

test('ACL replacement validates missing subjects, empty actions, duplicates and visitor writes', () => {
  assert.match(validatePageGrants([{ subjectType: 'USER', subjectId: '', permissions: ['VIEW'] }]) || '', /授权对象/)
  assert.match(validatePageGrants([{ subjectType: 'ROLE', subjectId: 'developer', permissions: [] }]) || '', /至少/)
  assert.match(validatePageGrants([
    { subjectType: 'USER', subjectId: 'u1', permissions: ['VIEW'] },
    { subjectType: 'USER', subjectId: 'u1', permissions: ['EDIT'] },
  ]) || '', /只能添加一次/)
  assert.match(validatePageGrants([{ subjectType: 'ROLE', subjectId: 'sharer', permissions: ['EDIT'] }]) || '', /只能授予查看/)
  assert.match(validatePageGrants([{ subjectType: 'USER', subjectId: 'u1', permissions: ['PUBLISH'] }], { u1: 'sharer' }) || '', /只能授予查看/)
  assert.equal(validatePageGrants([
    { subjectType: 'USER', subjectId: 'u1', permissions: ['VIEW'] },
    { subjectType: 'ROLE', subjectId: 'developer', permissions: ['EDIT', 'PUBLISH'] },
  ]), null)
  assert.equal(validatePageGrants([]), null)
})

test('published entry never opens drafts, directories or unknown page types', () => {
  assert.equal(canOpenPublishedPage({ pageType: 'page', pageStatus: 'published' }), true)
  assert.equal(canOpenPublishedPage({ pageType: 'visualScreen', pageStatus: 'PUBLISHED' }), true)
  assert.equal(canOpenPublishedPage({ pageType: 'page', pageStatus: 'design' }), false)
  assert.equal(canOpenPublishedPage({ pageType: 'directory', pageStatus: 'published' }), false)
  assert.equal(canOpenPublishedPage({ pageType: 'other', pageStatus: 'published' }), false)
})
