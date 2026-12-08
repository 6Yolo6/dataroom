import assert from 'node:assert/strict'
import test from 'node:test'
import { AgentRunStopper } from './AgentRunStopper.ts'

function deferred<T = void>() {
  let resolve!: (value: T | PromiseLike<T>) => void
  let reject!: (error?: unknown) => void
  const promise = new Promise<T>((yes, no) => { resolve = yes; reject = no })
  return { promise, resolve, reject }
}

test('server acknowledgement is required before aborting the browser transport', async () => {
  const response = deferred<boolean>()
  let transportAborted = false
  const stopper = new AgentRunStopper(() => response.promise, () => { transportAborted = true })
  const stopping = stopper.stop()
  await Promise.resolve()
  assert.equal(transportAborted, false)
  response.resolve(true)
  await stopping
  assert.equal(transportAborted, true)
})

test('a rejected server stop leaves the stream open and can be retried', async () => {
  let requests = 0
  let aborts = 0
  const stopper = new AgentRunStopper(async () => {
    if (++requests === 1) throw new Error('connection lost')
    return true
  }, () => { aborts++ })
  await assert.rejects(stopper.stop(), /connection lost/)
  assert.equal(aborts, 0)
  await stopper.stop()
  assert.equal(requests, 2)
  assert.equal(aborts, 1)
})

test('a non-acknowledging server response does not masquerade as a stopped run', async () => {
  let aborts = 0
  const stopper = new AgentRunStopper(async () => false, () => { aborts++ })
  await assert.rejects(stopper.stop(), /未确认/)
  assert.equal(aborts, 0)
})

test('concurrent and repeated stops share one precise request and never abort transport twice', async () => {
  const response = deferred<boolean>()
  let requests = 0
  let aborts = 0
  const stopper = new AgentRunStopper(() => { requests++; return response.promise }, () => { aborts++ })
  const first = stopper.stop()
  const second = stopper.stop()
  assert.equal(first, second)
  response.resolve(true)
  await Promise.all([first, second])
  await stopper.stop()
  assert.equal(requests, 1)
  assert.equal(aborts, 1)
})