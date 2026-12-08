import assert from 'node:assert/strict'
import test from 'node:test'
import { AgentWorkspace, createWorkspaceState } from './AgentWorkspace.ts'
import type { AgentTask, PageResult } from '../types'
import type { AgentRunCallbacks } from '../chat/AgentChatClient'

function deferred<T = void>() {
  let resolve!: (value: T | PromiseLike<T>) => void
  let reject!: (reason?: unknown) => void
  const promise = new Promise<T>((yes, no) => { resolve = yes; reject = no })
  return { promise, resolve, reject }
}
const tick = () => new Promise<void>(resolve => setImmediate(resolve))

class MockRun {
  sourceId: string
  callbacks!: AgentRunCallbacks
  done = deferred()
  aborted = false
  constructor(sourceId: string) { this.sourceId = sourceId }
  async run(_text: string, callbacks: AgentRunCallbacks) {
    this.callbacks = callbacks
    await this.done.promise
  }
  async abort() { this.aborted = true; this.done.resolve() }
}

function harness() {
  let id = 0
  const state = createWorkspaceState()
  const database = new Map<string, AgentTask>()
  const runs = new Map<string, MockRun>()
  const writes: { threadId: string; transcript: string }[] = []
  const errors: string[] = []
  const removed: string[] = []
  const api = {
    list: async (): Promise<AgentTask[]> => [...database.values()].map(task => ({ ...task, transcript: undefined })),
    create: async (input: { threadId: string; title: string }) => {
      if (database.has(input.threadId)) throw new Error('duplicate thread')
      const task: AgentTask = { ...input, id: input.threadId }
      database.set(input.threadId, task)
      return { ...task }
    },
    detail: async (threadId: string) => {
      const task = database.get(threadId)
      if (!task) throw new Error('not found')
      return { ...task }
    },
    save: async (input: { threadId: string; transcript: string }) => {
      writes.push({ ...input })
      const task = database.get(input.threadId)
      if (!task) throw new Error('not found')
      task.transcript = input.transcript
    },
    rename: async (threadId: string, title: string) => {
      const task = database.get(threadId)
      if (!task) throw new Error('not found')
      task.title = title
    },
    delete: async (threadId: string) => { removed.push(threadId); database.delete(threadId) },
  }
  const deps = {
    api,
    newId: () => `id-${++id}`,
    createClient: (threadId: string, sourceId: string) => {
      const run = new MockRun(sourceId)
      runs.set(threadId, run)
      return run
    },
    extractPageResult: (_name: string, args: Record<string, unknown>): PageResult =>
      ({ action: 'updated', pageCode: String(args.pageCode) }),
    fillPageMeta: async (result: PageResult) => { result.pageName = `page:${result.pageCode}` },
    reportError: (message: string) => errors.push(message),
  }
  const workspace = new AgentWorkspace(state, deps)
  return { state, database, runs, writes, errors, removed, api, deps, workspace }
}

test('parallel tasks keep messages, reasoning, tool arguments, page cards and model sources separate', async () => {
  const h = harness()
  const first = h.workspace.send('A request', 'source-a', 'Model A')
  const a = h.state.activeThreadId
  h.state.sessions[a]!.draft = 'A next message'
  h.workspace.newTask()
  const second = h.workspace.send('B request', 'source-b', 'Model B')
  const b = h.state.activeThreadId
  h.state.sessions[b]!.draft = 'B next message'
  await tick()
  assert.equal(h.state.tasks.length, 2)
  assert.equal(h.runs.get(a)!.sourceId, 'source-a')
  assert.equal(h.runs.get(b)!.sourceId, 'source-b')
  for (const [threadId, content] of [[a, 'A'], [b, 'B']]) {
    const callbacks = h.runs.get(threadId!)!.callbacks
    callbacks.onTextDelta('same-message-id', `${content} text`)
    callbacks.onReasoningDelta('same-message-id', `${content} reasoning`)
    callbacks.onToolCallStart('same-tool-id', 'updatePageConfig')
    callbacks.onToolCallEnd('same-tool-id', 'updatePageConfig', { pageCode: content })
    callbacks.onToolCallResult('same-tool-id', '{}')
  }
  await h.workspace.selectTask(h.state.tasks.find(task => task.threadId === a)!)
  assert.equal(h.state.sessions[a]!.draft, 'A next message')
  assert.equal(h.state.sessions[b]!.draft, 'B next message')
  h.runs.get(a)!.callbacks.onTextDelta('same-message-id', ' continued in background')
  h.runs.get(a)!.done.resolve()
  h.runs.get(b)!.done.resolve()
  await Promise.all([first, second])
  for (const [threadId, content] of [[a, 'A'], [b, 'B']]) {
    const messages = h.state.sessions[threadId!]!.messages
    assert.match(messages.find(message => message.role === 'assistant')!.content, new RegExp(`^${content} text`))
    assert.equal(messages.find(message => message.role === 'assistant')!.reasoning, `${content} reasoning`)
    assert.equal(messages.find(message => message.role === 'tool')!.pageResult?.pageName, `page:${content}`)
    assert.deepEqual(JSON.parse(h.database.get(threadId!)!.transcript!), messages)
  }
})

test('new tasks appear immediately and are created and saved before any model request; same thread cannot double send', async () => {
  const h = harness()
  const created = deferred<AgentTask>()
  h.api.create = input => { h.database.set(input.threadId, { ...input }); return created.promise }
  const running = h.workspace.send('first request', 'source-a', 'Model A')
  const threadId = h.state.activeThreadId
  assert.equal(h.state.tasks[0]!.threadId, threadId)
  assert.equal(h.state.sessions[threadId]!.phase, 'creating')
  assert.equal(h.runs.size, 0)
  await h.workspace.send('must not start twice', 'source-b', 'Model B')
  assert.equal(h.state.sessions[threadId]!.messages.filter(message => message.role === 'user').length, 1)
  created.resolve({ threadId, title: 'first request' })
  await tick()
  assert.equal(h.writes[0]!.threadId, threadId)
  assert.equal(h.runs.size, 1)
  h.runs.get(threadId)!.done.resolve()
  await running
  const followup = h.workspace.send('second turn', 'source-b', 'Wrong source')
  await tick()
  assert.equal(h.runs.get(threadId)!.sourceId, 'source-a')
  h.runs.get(threadId)!.done.resolve()
  await followup
})

test('stopping the selected task leaves another task running and ignores late events from the stopped stream', async () => {
  const h = harness()
  const first = h.workspace.send('A', 'a', 'A')
  const a = h.state.activeThreadId
  h.workspace.newTask()
  const second = h.workspace.send('B', 'b', 'B')
  const b = h.state.activeThreadId
  await tick()
  await h.workspace.abort()
  h.runs.get(b)!.callbacks.onTextDelta('late', 'must not leak')
  await second
  assert.equal(h.runs.get(b)!.aborted, true)
  assert.equal(h.runs.get(a)!.aborted, false)
  assert.equal(h.state.sessions[a]!.phase, 'running')
  assert.equal(h.state.sessions[b]!.phase, 'idle')
  const stoppedMessages = h.state.sessions[b]!.messages
  assert.match(stoppedMessages[stoppedMessages.length - 1]!.content, /已停止/)
  h.runs.get(a)!.done.resolve()
  await first
})

test('out-of-order detail responses cannot change the selected thread or overwrite a different transcript', async () => {
  const h = harness()
  const a = deferred<AgentTask>()
  const b = deferred<AgentTask>()
  h.api.detail = threadId => threadId === 'A' ? a.promise : b.promise
  const selectingA = h.workspace.selectTask({ threadId: 'A', title: 'A' })
  const selectingB = h.workspace.selectTask({ threadId: 'B', title: 'B' })
  b.resolve({ threadId: 'B', title: 'B', transcript: JSON.stringify([{ id: 'b', role: 'user', content: 'B', modelSourceId: 'source-b', modelLabel: 'Model B' }]) })
  await selectingB
  a.resolve({ threadId: 'A', title: 'A', transcript: JSON.stringify([{ id: 'a', role: 'user', content: 'A', modelSourceId: 'source-a', modelLabel: 'Model A' }]) })
  await selectingA
  assert.equal(h.state.activeThreadId, 'B')
  assert.equal(h.state.sessions.B!.sourceId, 'source-b')
  assert.equal(h.state.sessions.A!.messages[0]!.content, 'A')
})

test('deleting a running task aborts it and its finally, metadata fills and stale lists cannot resurrect it', async () => {
  const h = harness()
  const fill = deferred()
  h.deps.fillPageMeta = () => fill.promise
  const first = h.workspace.send('delete me', 'a', 'A')
  const threadId = h.state.activeThreadId
  await tick()
  const run = h.runs.get(threadId)!
  run.callbacks.onToolCallStart('tool', 'updatePageConfig')
  run.callbacks.onToolCallEnd('tool', 'updatePageConfig', { pageCode: 'A' })
  run.callbacks.onToolCallResult('tool', '{}')
  const writesBeforeDelete = h.writes.length
  const stale = deferred<AgentTask[]>()
  h.api.list = () => stale.promise
  const list = h.workspace.loadTasks()
  await h.workspace.deleteTask(h.state.tasks[0]!)
  run.callbacks.onTextDelta('late', 'not saved')
  fill.resolve()
  await first
  stale.resolve([{ threadId, title: 'delete me' }])
  await list
  assert.equal(h.state.tasks.length, 0)
  assert.equal(h.state.activeThreadId, '')
  assert.equal(h.database.has(threadId), false)
  assert.equal(h.state.sessions[threadId], undefined)
  assert.equal(h.writes.length, writesBeforeDelete)
})

test('deletion waits for an in-flight create, then deletes the record without starting the model', async () => {
  const h = harness()
  const created = deferred<AgentTask>()
  h.api.create = input => { h.database.set(input.threadId, { ...input }); return created.promise }
  const running = h.workspace.send('pending create', 'a', 'A')
  const threadId = h.state.activeThreadId
  const deleting = h.workspace.deleteTask(h.state.tasks[0]!)
  await tick()
  assert.equal(h.removed.length, 0)
  created.resolve({ threadId, title: 'pending create' })
  await Promise.all([running, deleting])
  assert.deepEqual(h.removed, [threadId])
  assert.equal(h.runs.size, 0)
  assert.equal(h.database.size, 0)
  assert.equal(h.state.tasks.length, 0)
})

test('initial storage failures prevent model calls, preserve the draft and expose a retryable error', async () => {
  const h = harness()
  const save = h.api.save
  h.api.save = async () => { throw new Error('storage offline') }
  await h.workspace.send('recover this request', 'a', 'A')
  const threadId = h.state.activeThreadId
  assert.equal(h.runs.size, 0)
  assert.equal(h.state.sessions[threadId]!.draft, 'recover this request')
  assert.match(h.state.sessions[threadId]!.storageError, /本轮未执行/)
  assert.equal(h.errors.length, 1)
  h.api.save = save
  await h.workspace.retrySave(threadId)
  assert.equal(h.state.sessions[threadId]!.storageError, '')
  assert.equal(h.runs.size, 0)
  assert.match(h.database.get(threadId)!.transcript!, /本轮未执行/)
})

test('a create timeout that already committed is reconciled without duplicate creation', async () => {
  const h = harness()
  h.api.create = async input => {
    h.database.set(input.threadId, { ...input })
    throw new Error('response lost')
  }
  const running = h.workspace.send('timeout after commit', 'a', 'A')
  const threadId = h.state.activeThreadId
  await tick()
  assert.equal(h.state.sessions[threadId]!.created, true)
  assert.equal(h.errors.length, 0)
  h.runs.get(threadId)!.done.resolve()
  await running
  assert.equal(h.database.size, 1)
})

test('final storage failures retain responses, retry saves without another model run, and failures stay per thread', async () => {
  const h = harness()
  const save = h.api.save
  const first = h.workspace.send('A', 'a', 'A')
  const a = h.state.activeThreadId
  h.workspace.newTask()
  const second = h.workspace.send('B', 'b', 'B')
  const b = h.state.activeThreadId
  await tick()
  h.api.save = async input => {
    if (input.threadId === a) throw new Error('A save failed')
    await save(input)
  }
  h.runs.get(a)!.callbacks.onTextDelta('a', 'A result kept')
  h.runs.get(a)!.done.resolve()
  h.runs.get(b)!.done.resolve()
  await Promise.all([first, second])
  assert.match(h.state.sessions[a]!.storageError, /保存失败/)
  assert.equal(h.state.sessions[b]!.storageError, '')
  h.api.save = save
  await h.workspace.retrySave(a)
  assert.match(h.database.get(a)!.transcript!, /A result kept/)
  assert.equal(h.state.sessions[a]!.storageError, '')
  assert.equal(h.runs.size, 2)
})

test('workspace disposal aborts every client and flushes each partial transcript', async () => {
  const h = harness()
  const first = h.workspace.send('A', 'a', 'A')
  const a = h.state.activeThreadId
  h.workspace.newTask()
  const second = h.workspace.send('B', 'b', 'B')
  const b = h.state.activeThreadId
  await tick()
  h.runs.get(a)!.callbacks.onTextDelta('a', 'partial A')
  await h.workspace.dispose()
  await Promise.all([first, second])
  assert.equal(h.runs.get(a)!.aborted, true)
  assert.equal(h.runs.get(b)!.aborted, true)
  assert.match(h.database.get(a)!.transcript!, /partial A/)
  assert.match(h.database.get(b)!.transcript!, /已停止/)
})

test('creation failures stay visible without starting a model and can be retried on the same thread', async () => {
  const h = harness()
  const create = h.api.create
  h.api.create = async () => { throw new Error('cannot create task') }
  await h.workspace.send('unsent request', 'a', 'A')
  const threadId = h.state.activeThreadId
  assert.equal(h.state.sessions[threadId]!.created, false)
  assert.match(h.state.sessions[threadId]!.storageError, /cannot create task/)
  assert.equal(h.runs.size, 0)
  h.api.create = create
  await h.workspace.retrySave(threadId)
  assert.equal(h.state.sessions[threadId]!.created, true)
  assert.equal(h.state.sessions[threadId]!.storageError, '')
  assert.equal(h.runs.size, 0)
})

test('deletion waits for an outstanding transcript write and prevents its completion from restoring the list', async () => {
  const h = harness()
  const saved = deferred()
  const save = h.api.save
  h.api.save = async input => { await saved.promise; await save(input) }
  const running = h.workspace.send('pending write', 'a', 'A')
  const threadId = h.state.activeThreadId
  await tick()
  const deleting = h.workspace.deleteTask(h.state.tasks[0]!)
  await tick()
  assert.equal(h.removed.length, 0)
  saved.resolve()
  await Promise.all([running, deleting])
  assert.deepEqual(h.removed, [threadId])
  assert.equal(h.state.tasks.length, 0)
  assert.equal(h.database.size, 0)
  assert.equal(h.runs.size, 0)
})

test('a failed server stop stays visible and retryable, keeps the stream open and never marks it stopped', async () => {
  const h = harness()
  const running = h.workspace.send('stop retry', 'a', 'A')
  const threadId = h.state.activeThreadId
  await tick()
  const run = h.runs.get(threadId)!
  const abort = run.abort.bind(run)
  run.abort = async () => { throw new Error('stop unavailable') }
  await assert.rejects(h.workspace.abort(), /stop unavailable/)
  assert.equal(run.aborted, false)
  assert.equal(h.state.sessions[threadId]!.phase, 'running')
  assert.match(h.state.sessions[threadId]!.stopError, /状态未确认/)
  run.callbacks.onTextDelta('text', 'continued while stop failed')
  assert.equal(h.state.sessions[threadId]!.messages.some(message => message.content.includes('已停止')), false)
  run.abort = abort
  await h.workspace.abort()
  await running
  assert.equal(h.state.sessions[threadId]!.stopError, '')
  assert.equal(run.aborted, true)
  assert.match(h.database.get(threadId)!.transcript!, /continued while stop failed/)
  assert.match(h.database.get(threadId)!.transcript!, /已停止/)
})

test('deletion waits for server cancellation acknowledgement before deleting and cannot interrupt another task', async () => {
  const h = harness()
  const first = h.workspace.send('keep A', 'a', 'A')
  const a = h.state.activeThreadId
  h.workspace.newTask()
  const second = h.workspace.send('delete B', 'b', 'B')
  const b = h.state.activeThreadId
  await tick()
  const stopped = deferred()
  const abort = h.runs.get(b)!.abort.bind(h.runs.get(b)!)
  h.runs.get(b)!.abort = async () => { await stopped.promise; await abort() }
  const deleting = h.workspace.deleteTask(h.state.tasks.find(task => task.threadId === b)!)
  await tick()
  assert.equal(h.removed.length, 0)
  assert.equal(h.runs.get(b)!.aborted, false)
  h.runs.get(b)!.callbacks.onTextDelta('during-stop', 'response while cancel pending')
  stopped.resolve()
  await deleting
  await second
  assert.deepEqual(h.removed, [b])
  assert.equal(h.runs.get(a)!.aborted, false)
  assert.equal(h.state.sessions[a]!.phase, 'running')
  h.runs.get(a)!.done.resolve()
  await first
})

test('a failed cancellation prevents deletion and keeps task history and live messages available', async () => {
  const h = harness()
  const running = h.workspace.send('do not delete on failed stop', 'a', 'A')
  const threadId = h.state.activeThreadId
  await tick()
  const run = h.runs.get(threadId)!
  const abort = run.abort.bind(run)
  run.abort = async () => { throw new Error('cancel failed') }
  await assert.rejects(h.workspace.deleteTask(h.state.tasks[0]!), /cancel failed/)
  assert.equal(h.database.has(threadId), true)
  assert.equal(h.removed.length, 0)
  assert.equal(h.state.tasks.length, 1)
  assert.match(h.state.sessions[threadId]!.stopError, /状态未确认/)
  assert.equal(h.state.sessions[threadId]!.phase, 'running')
  run.callbacks.onTextDelta('text', 'task remains live')
  run.abort = abort
  await h.workspace.deleteTask(h.state.tasks[0]!)
  await running
  assert.equal(h.database.has(threadId), false)
})

test('stopAll reports failed cancellation so a route/logout guard can keep the workspace open for retry', async () => {
  const h = harness()
  const running = h.workspace.send('exit guard', 'a', 'A')
  const threadId = h.state.activeThreadId
  await tick()
  const run = h.runs.get(threadId)!
  const abort = run.abort.bind(run)
  run.abort = async () => { throw new Error('stop offline') }
  await assert.rejects(h.workspace.stopAll(), /尚未确认停止/)
  assert.equal(h.workspace.hasPendingRuns(), true)
  run.callbacks.onTextDelta('text', 'view remains active')
  assert.match(h.state.sessions[threadId]!.messages[1]!.content, /view remains active/)
  run.abort = abort
  await h.workspace.stopAll()
  await running
  assert.equal(h.workspace.hasPendingRuns(), false)
})

test('stopping before task creation settles prevents any AG-UI or model request from starting', async () => {
  const h = harness()
  const created = deferred<AgentTask>()
  h.api.create = input => { h.database.set(input.threadId, { ...input }); return created.promise }
  const running = h.workspace.send('stop during setup', 'a', 'A')
  const threadId = h.state.activeThreadId
  await h.workspace.abort()
  created.resolve({ threadId, title: 'stop during setup' })
  await running
  assert.equal(h.runs.size, 0)
  assert.match(h.database.get(threadId)!.transcript!, /已停止/)
})
test('a stream completing during failed delete cancellation still saves its final response and permits stop retry', async () => {
  const h = harness()
  const running = h.workspace.send('finish while cancel pending', 'a', 'A')
  const threadId = h.state.activeThreadId
  await tick()
  const run = h.runs.get(threadId)!
  const cancellation = deferred()
  run.abort = () => cancellation.promise
  const deleting = h.workspace.deleteTask(h.state.tasks[0]!)
  run.callbacks.onTextDelta('text', 'final response before cancellation reply')
  run.done.resolve()
  await tick()
  cancellation.reject(new Error('cancel reply failed'))
  await assert.rejects(deleting, /cancel reply failed/)
  await running
  assert.equal(h.database.has(threadId), true)
  assert.match(h.database.get(threadId)!.transcript!, /final response before cancellation reply/)
  assert.match(h.state.sessions[threadId]!.stopError, /状态未确认/)
  assert.equal(h.state.sessions[threadId]!.messages.some(message => message.content.includes('已停止')), false)
  run.abort = async () => { run.aborted = true }
  await h.workspace.abort()
  assert.equal(h.state.sessions[threadId]!.stopError, '')
  assert.match(h.database.get(threadId)!.transcript!, /final response before cancellation reply/)
  assert.equal(h.workspace.hasPendingRuns(), false)
})
test('RUN_ERROR and EOF arriving before stop acknowledgement are deferred and omitted only after that stop succeeds', async () => {
  for (const failure of ['event', 'eof']) {
    const h = harness()
    const running = h.workspace.send(`stop before ${failure}`, 'a', 'A')
    const threadId = h.state.activeThreadId
    await tick()
    const run = h.runs.get(threadId)!
    const acknowledgement = deferred()
    run.abort = () => acknowledgement.promise
    run.callbacks.onTextDelta('text', 'partial answer retained')
    const stopping = h.workspace.abort()
    if (failure === 'event') {
      run.callbacks.onError('server cancellation before stop ack')
      run.done.resolve()
    } else run.done.reject(new Error('unexpected EOF before stop ack'))
    await tick()
    assert.equal(h.state.sessions[threadId]!.messages.some(message => /执行出错|请求失败|已停止/.test(message.content)), false)
    acknowledgement.resolve()
    await Promise.all([stopping, running])
    const transcript = h.database.get(threadId)!.transcript!
    assert.match(transcript, /partial answer retained/)
    assert.match(transcript, /已停止/)
    assert.doesNotMatch(transcript, /执行出错|请求失败/)
  }
})

test('failed stops restore deferred RUN_ERROR and EOF while ordinary model failures are never suppressed', async () => {
  for (const failure of ['event', 'eof']) {
    const h = harness()
    const running = h.workspace.send(`failed stop with ${failure}`, 'a', 'A')
    const threadId = h.state.activeThreadId
    await tick()
    const run = h.runs.get(threadId)!
    // A real error received before stopping stays visible even if another error is deferred.
    run.callbacks.onError('ordinary provider error before stop')
    const acknowledgement = deferred()
    run.abort = () => acknowledgement.promise
    const stopping = h.workspace.abort()
    if (failure === 'event') {
      run.callbacks.onError('actual provider error while stop pending')
      run.done.resolve()
    } else run.done.reject(new Error('actual EOF while stop pending'))
    await tick()
    acknowledgement.reject(new Error('stop rejected'))
    await assert.rejects(stopping, /stop rejected/)
    await running
    const transcript = h.database.get(threadId)!.transcript!
    assert.match(transcript, /ordinary provider error before stop/)
    assert.match(transcript, failure === 'event' ? /actual provider error while stop pending/ : /actual EOF while stop pending/)
    assert.doesNotMatch(transcript, /已停止/)
    assert.match(h.state.sessions[threadId]!.stopError, /状态未确认/)
    run.abort = async () => undefined
    await h.workspace.abort()
  }
})