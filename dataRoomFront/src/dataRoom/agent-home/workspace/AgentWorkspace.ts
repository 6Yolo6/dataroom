import type { AgentTask, ChatMessage, PageResult } from '../types'
import type { AgentRunCallbacks } from '../chat/AgentChatClient'

export type TaskPhase = 'idle' | 'loading' | 'creating' | 'running' | 'stopping' | 'saving' | 'deleting'
export interface TaskSession {
  task: AgentTask
  messages: ChatMessage[]
  sourceId: string
  modelLabel: string
  draft: string
  phase: TaskPhase
  storageError: string
  stopError: string
  loadError: string
  created: boolean
}
export interface AgentWorkspaceState {
  tasks: AgentTask[]
  sessions: Record<string, TaskSession>
  activeThreadId: string
  draft: string
  draftSourceId: string
  listLoading: boolean
  listError: string
}
export const createWorkspaceState = (): AgentWorkspaceState => ({
  tasks: [], sessions: {}, activeThreadId: '', draft: '', draftSourceId: '', listLoading: false, listError: '',
})
interface TaskApi {
  list(): Promise<AgentTask[]>
  detail(threadId: string): Promise<AgentTask>
  create(input: { threadId: string; title: string }): Promise<AgentTask>
  save(input: { threadId: string; transcript: string }): Promise<unknown>
  rename(threadId: string, title: string): Promise<unknown>
  delete(threadId: string): Promise<unknown>
}
interface ChatClient {
  run(text: string, callbacks: AgentRunCallbacks): Promise<void>
  abort(): Promise<void>
}
interface WorkspaceDependencies {
  api: TaskApi
  newId(): string
  createClient(threadId: string, sourceId: string): ChatClient
  extractPageResult(toolName: string, args: Record<string, unknown>, content: string): PageResult | null
  fillPageMeta(result: PageResult): Promise<void>
  reportError(message: string): void
}
interface SessionRuntime {
  client?: ChatClient
  run?: Promise<void>
  creation?: Promise<AgentTask>
  saving?: Promise<void>
  stopping?: Promise<void>
  deleting: boolean
  deleted: boolean
  abortRequested: boolean
  finished: boolean
}
const errorText = (error: unknown) => error instanceof Error ? error.message : String(error)
const parseTranscript = (transcript?: string): ChatMessage[] => {
  if (!transcript) return []
  const messages: unknown = JSON.parse(transcript)
  if (!Array.isArray(messages)) throw new Error('任务记录格式无效')
  if (!messages.every(message => !!message && typeof message.id === 'string'
    && ['user', 'assistant', 'tool'].includes(message.role) && typeof message.content === 'string')) {
    throw new Error('任务记录包含无效消息')
  }
  return messages
}

/** Each run closes over its own session. Selecting a task never redirects another run's callbacks. */
export class AgentWorkspace {
  private readonly state: AgentWorkspaceState
  private readonly deps: WorkspaceDependencies
  private readonly runtimes = new Map<string, SessionRuntime>()
  private readonly deletedThreads = new Set<string>()
  private listRequest = 0
  private disposed = false

  constructor(state: AgentWorkspaceState, deps: WorkspaceDependencies) {
    this.state = state
    this.deps = deps
  }
  private runtime(threadId: string) {
    let runtime = this.runtimes.get(threadId)
    if (!runtime) {
      runtime = { deleting: false, deleted: false, abortRequested: false, finished: false }
      this.runtimes.set(threadId, runtime)
    }
    return runtime
  }
  private upsert(task: AgentTask) {
    this.state.tasks = [task, ...this.state.tasks.filter(item => item.threadId !== task.threadId)]
  }
  private report(message: string) {
    if (!this.disposed) this.deps.reportError(message)
  }
  async loadTasks() {
    const request = ++this.listRequest
    this.state.listLoading = true
    this.state.listError = ''
    try {
      const tasks = await this.deps.api.list()
      if (this.disposed || request !== this.listRequest) return
      const known = new Set(tasks.map(task => task.threadId))
      const localOnly = this.state.tasks.filter(task => !known.has(task.threadId))
      this.state.tasks = [...localOnly, ...tasks].filter(task => !this.deletedThreads.has(task.threadId))
      this.state.tasks = this.state.tasks.map(task => this.state.sessions[task.threadId]?.task || task)
    } catch (error) {
      if (request === this.listRequest) {
        this.state.listError = `加载任务列表失败：${errorText(error)}`
        this.report(this.state.listError)
      }
    } finally {
      if (request === this.listRequest) this.state.listLoading = false
    }
  }
  newTask() {
    this.state.activeThreadId = ''
    this.state.draft = ''
  }
  async selectTask(task: AgentTask) {
    if (this.disposed || this.deletedThreads.has(task.threadId)) return
    this.state.activeThreadId = task.threadId
    let session = this.state.sessions[task.threadId]
    if (session && !session.loadError) return
    if (!session) {
      this.state.sessions[task.threadId] = {
        task: { ...task }, messages: [], sourceId: '', modelLabel: '', draft: '', phase: 'loading',
        storageError: '', stopError: '', loadError: '', created: true,
      }
      session = this.state.sessions[task.threadId]!
    }
    session.phase = 'loading'
    session.loadError = ''
    const requestedTitle = session.task.title
    try {
      const detail = await this.deps.api.detail(task.threadId)
      if (this.disposed || this.runtime(task.threadId).deleted || this.runtime(task.threadId).deleting) return
      session.messages = parseTranscript(detail.transcript)
      session.task = { ...session.task, ...detail,
        title: session.task.title === requestedTitle ? detail.title : session.task.title }
      const source = session.messages.find(message => message.role === 'user' && message.modelSourceId)
      session.sourceId = source?.modelSourceId || ''
      session.modelLabel = source?.modelLabel || '旧任务（未记录模型源）'
      session.messages.forEach(message => {
        if (message.toolStatus === 'running') message.toolStatus = 'error'
      })
    } catch (error) {
      if (this.runtime(task.threadId).deleted || this.runtime(task.threadId).deleting) return
      session.loadError = `加载任务失败：${errorText(error)}`
      this.report(session.loadError)
    } finally {
      if (!this.runtime(task.threadId).deleted && !this.runtime(task.threadId).deleting) session.phase = 'idle'
    }
  }
  async renameTask(task: AgentTask, title: string) {
    await this.deps.api.rename(task.threadId, title)
    const session = this.state.sessions[task.threadId]
    if (session) session.task.title = title
    const item = this.state.tasks.find(item => item.threadId === task.threadId)
    if (item) item.title = title
  }
  async deleteTask(task: AgentTask) {
    const runtime = this.runtime(task.threadId)
    if (runtime.deleting || runtime.deleted) return
    const session = this.state.sessions[task.threadId]
    runtime.deleting = true
    if (session) session.phase = 'deleting'
    try {
      await this.abort(task.threadId)
      if (session) session.phase = 'deleting'
      // Outstanding creation and writes settle before deletion; the run's finally cannot save it again.
      await runtime.creation?.catch(() => undefined)
      await runtime.saving?.catch(() => undefined)
      if (!session || session.created) await this.deps.api.delete(task.threadId)
      runtime.deleted = true
      this.deletedThreads.add(task.threadId)
      this.state.tasks = this.state.tasks.filter(item => item.threadId !== task.threadId)
      delete this.state.sessions[task.threadId]
      if (this.state.activeThreadId === task.threadId) this.newTask()
    } catch (error) {
      runtime.deleting = false
      if (session) {
        session.phase = runtime.finished || !runtime.run ? 'idle' : 'running'
        // The stream may have completed while deletion suppressed its final save.
        // Preserve that response even when cancellation failed and still needs a retry.
        if (runtime.finished) {
          try { await this.persist(session, runtime) }
          catch (saveError) {
            session.storageError = `保存失败，对话仍保留在当前页面：${errorText(saveError)}`
            this.report(session.storageError)
          }
        }
        if (!session.stopError && !session.storageError) session.storageError = `删除失败，任务记录仍保留：${errorText(error)}`
      }
      this.report(`删除任务失败：${errorText(error)}`)
      throw error
    }
  }
  send(text: string, sourceId: string, modelLabel: string): Promise<void> {
    if (this.disposed || !text.trim()) return Promise.resolve()
    let threadId = this.state.activeThreadId
    if (threadId) {
      const current = this.state.sessions[threadId]
      if (!current || current.phase !== 'idle' || current.loadError || current.stopError || this.runtime(threadId).run) return Promise.resolve()
    } else {
      threadId = this.deps.newId()
      this.state.sessions[threadId] = {
        task: { threadId, title: text.slice(0, 30), createDate: new Date().toISOString() },
        messages: [], sourceId, modelLabel, draft: '', phase: 'creating', storageError: '', stopError: '', loadError: '', created: false,
      }
      this.state.activeThreadId = threadId
      this.state.draft = ''
      this.upsert(this.state.sessions[threadId]!.task)
    }
    const session = this.state.sessions[threadId]!
    const runtime = this.runtime(threadId)
    if (!session.sourceId || runtime.deleting || runtime.deleted) return Promise.resolve()
    session.draft = ''
    session.phase = session.created ? 'running' : 'creating'
    runtime.abortRequested = false
    runtime.finished = false
    const run = this.run(session, runtime, text)
    runtime.run = run
    void run.finally(() => { if (runtime.run === run) runtime.run = undefined })
    return run
  }
  private async ensureCreated(session: TaskSession, runtime: SessionRuntime) {
    if (session.created) return
    runtime.creation = (async () => {
      try { return await this.deps.api.create({ threadId: session.task.threadId, title: session.task.title }) }
      catch (error) {
        // A timed-out create may have committed. Reconcile by this user's own thread before retrying.
        try { return await this.deps.api.detail(session.task.threadId) }
        catch { throw error }
      }
    })()
    try {
      const created = await runtime.creation
      session.created = true
      session.task = { ...session.task, ...created }
      if (!runtime.deleted && !runtime.deleting) this.upsert(session.task)
    } finally {
      runtime.creation = undefined
    }
  }
  private async persist(session: TaskSession, runtime: SessionRuntime) {
    if (!session.created || runtime.deleting || runtime.deleted) return
    await runtime.saving?.catch(() => undefined)
    if (runtime.deleting || runtime.deleted) return
    const save = this.deps.api.save({ threadId: session.task.threadId, transcript: JSON.stringify(session.messages) })
      .then(() => { session.storageError = '' })
    runtime.saving = save
    try {
      await save
      session.task.updateDate = new Date().toISOString()
      if (!runtime.deleting && !runtime.deleted) this.upsert(session.task)
    } finally {
      if (runtime.saving === save) runtime.saving = undefined
    }
  }
  async retrySave(threadId: string) {
    const session = this.state.sessions[threadId]
    const runtime = this.runtime(threadId)
    if (!session || session.phase !== 'idle' || runtime.deleting || runtime.deleted) return
    session.phase = 'saving'
    try {
      await this.ensureCreated(session, runtime)
      await this.persist(session, runtime)
    } catch (error) {
      session.storageError = `保存失败，对话仍保留在当前页面：${errorText(error)}`
      this.report(session.storageError)
    } finally {
      if (!runtime.deleted && !runtime.deleting) session.phase = 'idle'
    }
  }
  private async run(session: TaskSession, runtime: SessionRuntime, text: string) {
    const messages = session.messages
    messages.push({ id: this.deps.newId(), role: 'user', content: text,
      modelSourceId: session.sourceId, modelLabel: session.modelLabel })
    messages.push({ id: this.deps.newId(), role: 'assistant', content: '' })
    const placeholderIndex = messages.length - 1
    let placeholderUsed = false
    const assistantIndexes = new Map<string, number>()
    const toolMessageIndexes = new Map<string, number>()
    const toolArgs = new Map<string, { toolName: string; args: Record<string, unknown> }>()
    const pendingFills: Promise<void>[] = []
    const pendingErrors: Promise<void>[] = []
    const acceptsEvents = () => !this.disposed && !runtime.deleted && !runtime.abortRequested
    const assistant = (messageId: string) => {
      let index = assistantIndexes.get(messageId)
      if (index === undefined) {
        if (!placeholderUsed) { index = placeholderIndex; placeholderUsed = true }
        else { messages.push({ id: this.deps.newId(), role: 'assistant', content: '' }); index = messages.length - 1 }
        assistantIndexes.set(messageId, index)
      }
      return messages[index]!
    }
    const showRunError = (kind: 'event' | 'request', message: string) => {
      const show = () => {
        if (runtime.deleted || this.disposed) return
        if (kind === 'request') assistant('run-failed').content = `请求失败：${message}`
        else {
          const current = assistant('run-error')
          current.content += `${current.content ? '\n' : ''}执行出错：${message}`
        }
      }
      // Server cancellation can close AG-UI before its stop acknowledgement arrives.
      // Defer only errors received during that particular stop; failed stops retain them.
      if (runtime.stopping) pendingErrors.push(runtime.stopping.then(() => undefined, show))
      else show()
    }
    let started = false
    try {
      await this.ensureCreated(session, runtime)
      await this.persist(session, runtime)
      if (!acceptsEvents() || runtime.deleting) return
      runtime.client = this.deps.createClient(session.task.threadId, session.sourceId)
      session.phase = 'running'
      started = true
      await runtime.client.run(text, {
        onTextDelta: (id, delta) => { if (acceptsEvents()) assistant(id).content += delta },
        onReasoningDelta: (id, delta) => {
          if (!acceptsEvents()) return
          const message = assistant(id)
          message.reasoning = (message.reasoning || '') + delta
        },
        onToolCallStart: (id, name) => {
          if (!acceptsEvents()) return
          messages.push({ id: this.deps.newId(), role: 'tool', content: '', toolName: name, toolStatus: 'running' })
          toolMessageIndexes.set(id, messages.length - 1)
        },
        onToolCallEnd: (id, toolName, args) => { if (acceptsEvents()) toolArgs.set(id, { toolName, args }) },
        onToolCallResult: (id, content) => {
          if (!acceptsEvents()) return
          const index = toolMessageIndexes.get(id)
          if (index === undefined) return
          const message = messages[index]!
          message.toolStatus = 'success'
          const pending = toolArgs.get(id)
          if (!pending) return
          const result = this.deps.extractPageResult(pending.toolName, pending.args, content)
          if (!result) return
          pendingFills.push(this.deps.fillPageMeta(result).then(() => {
            if (!runtime.deleted) message.pageResult = result
          }).catch(() => {
            if (!runtime.deleted) message.pageResult = result
          }))
        },
        onError: message => {
          if (!acceptsEvents()) return
          showRunError('event', message)
        },
      })
    } catch (error) {
      if (!runtime.deleted && !runtime.abortRequested && !this.disposed) {
        if (!started) {
          if (!runtime.deleting) {
            session.storageError = `任务建档或保存失败，本轮未执行：${errorText(error)}`
            assistant('run-not-started').content = '本轮未执行，请在保存恢复后重新发送需求。'
            session.draft = text
            this.report(session.storageError)
          }
        } else showRunError('request', errorText(error))
      }
    } finally {
      runtime.finished = true
      await runtime.stopping?.catch(() => undefined)
      await Promise.all(pendingErrors)
      if (!session.stopError) runtime.client = undefined
      for (const index of toolMessageIndexes.values()) {
        const message = messages[index]
        if (message?.toolStatus === 'running') message.toolStatus = 'error'
      }
      if (runtime.abortRequested && !runtime.deleting && !runtime.deleted) assistant('run-stopped').content = '已停止本轮执行。'
      await Promise.allSettled(pendingFills)
      if (!runtime.deleting && !runtime.deleted) {
        if (started || !session.storageError) {
          session.phase = 'saving'
          try { await this.persist(session, runtime) }
          catch (error) {
            if (!runtime.deleting && !runtime.deleted) {
              session.storageError = `保存失败，对话仍保留在当前页面：${errorText(error)}`
              this.report(session.storageError)
            }
          }
        }
        if (!runtime.deleting && !runtime.deleted) session.phase = 'idle'
      }
    }
  }
  abort(threadId = this.state.activeThreadId): Promise<void> {
    const runtime = this.runtimes.get(threadId)
    const session = this.state.sessions[threadId]
    if (!runtime || !session || runtime.deleted || (!runtime.run && !session.stopError)) return Promise.resolve()
    if (runtime.stopping) return runtime.stopping
    if (runtime.finished && !session.stopError) return Promise.resolve()
    session.phase = 'stopping'
    if (!runtime.client) {
      // No AG-UI request exists yet; the run checks this flag before constructing its client.
      runtime.abortRequested = true
      return Promise.resolve()
    }
    session.stopError = ''
    const stopping = runtime.client.abort().then(() => {
      runtime.abortRequested = true
      session.stopError = ''
      if (runtime.finished && !runtime.deleting && !runtime.deleted) runtime.client = undefined
    }).catch(error => {
      session.stopError = `停止失败，服务端执行状态未确认，请重试停止：${errorText(error)}`
      this.report(session.stopError)
      throw error
    }).finally(() => {
      runtime.stopping = undefined
      if (!runtime.deleting && !runtime.deleted) {
        session.phase = runtime.finished ? 'idle' : (runtime.abortRequested ? 'stopping' : 'running')
      }
    })
    runtime.stopping = stopping
    return stopping
  }
  hasPendingRuns() {
    return [...this.runtimes.entries()].some(([threadId, runtime]) => !runtime.deleted
      && (!!runtime.run || !!this.state.sessions[threadId]?.stopError))
  }
  async stopAll() {
    const results = await Promise.allSettled([...this.runtimes.keys()].map(threadId => this.abort(threadId)))
    if (results.some(result => result.status === 'rejected')) throw new Error('部分任务尚未确认停止，请重试停止后离开')
    await Promise.allSettled([...this.runtimes.values()].map(runtime => runtime.run).filter(Boolean))
  }
  /** Route changes await stopAll first; this is a fallback for other component teardown paths. */
  async dispose() {
    try { await this.stopAll() }
    finally { this.disposed = true }
  }
}
