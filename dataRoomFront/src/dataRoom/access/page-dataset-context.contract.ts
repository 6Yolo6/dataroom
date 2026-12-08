import assert from 'node:assert/strict'
import { pageDatasetContext } from './page-dataset-context.ts'

assert.deepEqual(pageDatasetContext({ name: 'visualScreenPreview', params: { pageCode: 'a', pageStatus: 'published' } }), { pageCode: 'a', pageStatus: 'published' })
assert.deepEqual(pageDatasetContext({ name: 'pagePreviewer', params: { pageCode: 'b', pageStatus: 'preview' } }), { pageCode: 'b', pageStatus: 'preview' })
assert.deepEqual(pageDatasetContext({ name: 'visualScreenDesigner', params: { pageCode: 'c' } }), { pageCode: 'c', pageStatus: 'design' })
assert.equal(pageDatasetContext({ name: 'dataset', params: { pageCode: 'forged' } }), undefined)
assert.equal(pageDatasetContext({ name: 'visualScreenPreview', params: { pageCode: ['a'], pageStatus: 'published' } }), undefined)
assert.equal(pageDatasetContext(undefined), undefined)
console.log('page dataset context checks passed')
