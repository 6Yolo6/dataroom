<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { onBeforeRouteLeave, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Expand, Fold } from '@element-plus/icons-vue'
import { v4 as uuidv4 } from 'uuid'
import TaskSidebar from './components/TaskSidebar.vue'
import ChatPanel from './components/ChatPanel.vue'
import { AgentChatClient, extractPageResult } from './chat/AgentChatClient'
import { agentTaskApi, modelSourceApi } from './api'
import { AgentWorkspace, createWorkspaceState, type TaskPhase } from './workspace/AgentWorkspace'
import ModelSourceSettings from '../agent-models/index.vue'
import { pageApi } from '@/dataRoom/page/api'
import type { AgentTask, ModelSourceList, PageResult } from './types'

const router = useRouter()
const state = reactive(createWorkspaceState())
const sidebarCollapsed = ref(false)
const settingsOpen = ref(false)
const sourceList = ref<ModelSourceList>({ defaultSourceId: '', sources: [], canManage: false })
const workspace = new AgentWorkspace(state, {
  api: agentTaskApi,
  newId: uuidv4,
  createClient: (threadId, sourceId) => new AgentChatClient(threadId, sourceId),
  extractPageResult,
  fillPageMeta: async (result: PageResult) => {
    if (result.pageName && result.pageType) return
    try {
      const detail = await pageApi.detail(result.pageCode)
      result.pageName ||= detail.name
      result.pageType ||= detail.pageType
    } catch (error) { console.error('查询页面详情失败:', error) }
  },
  reportError: message => ElMessage.error(message),
})
const currentSession = computed(() => state.sessions[state.activeThreadId])
const messages = computed(() => currentSession.value?.messages || [])
const currentTaskTitle = computed(() => currentSession.value?.task.title || '新任务')
const selectedSourceId = computed({
  get: () => currentSession.value?.sourceId || (state.activeThreadId ? '' : state.draftSourceId),
  set: (id: string) => { if (!state.activeThreadId) state.draftSourceId = id },
})
const draftText = computed({
  get: () => currentSession.value?.draft || (state.activeThreadId ? '' : state.draft),
  set: (value: string) => {
    if (currentSession.value) currentSession.value.draft = value
    else if (!state.activeThreadId) state.draft = value
  },
})
const selectedSource = computed(() => sourceList.value.sources.find(source => source.id === selectedSourceId.value))
const modelName = computed(() => currentSession.value?.modelLabel || selectedSource.value?.name || '未配置模型源')
const running = computed(() => !!currentSession.value && !['idle', 'loading'].includes(currentSession.value.phase))
const taskStates = computed(() => Object.fromEntries(Object.entries(state.sessions).map(([id, session]) =>
  [id, { phase: session.phase, storageError: session.storageError, stopError: session.stopError }])))
const statusLabels: Record<TaskPhase, string> = {
  idle: '', loading: '正在加载任务…', creating: '正在保存任务…', running: '正在执行…',
  stopping: '正在停止当前任务…', saving: '正在保存对话…', deleting: '正在删除任务…',
}
const statusLabel = computed(() => statusLabels[currentSession.value?.phase || 'idle'])
const loadModelSources = async () => {
  try {
    sourceList.value = await modelSourceApi.list()
    if (!sourceList.value.sources.some(source => source.id === state.draftSourceId && source.enabled && source.apiKeyConfigured)) {
      state.draftSourceId = sourceList.value.defaultSourceId
    }
  } catch { /* request interceptor displays errors */ }
}
onMounted(() => {
  void workspace.loadTasks()
  void loadModelSources()
  window.addEventListener('beforeunload', handleBeforeUnload)
})
const handleBeforeUnload = (event: BeforeUnloadEvent) => {
  if (!workspace.hasPendingRuns()) return
  event.preventDefault()
  event.returnValue = ''
}
onBeforeRouteLeave(async () => {
  try { await workspace.stopAll(); return true }
  catch (error) { ElMessage.error(error instanceof Error ? error.message : '请先停止执行中的任务'); return false }
})
onBeforeUnmount(() => {
  window.removeEventListener('beforeunload', handleBeforeUnload)
  void workspace.dispose().catch(error => ElMessage.error(error instanceof Error ? error.message : '任务停止失败'))
})

const handleNewTask = () => workspace.newTask()
const handleSelectTask = (task: AgentTask) => workspace.selectTask(task)
const isMessageBoxCancel = (error: unknown) => error === 'cancel' || error === 'close'
const handleRenameTask = async (task: AgentTask) => {
  try {
    const { value } = await ElMessageBox.prompt('请输入任务名称', '重命名任务', {
      confirmButtonText: '确定', cancelButtonText: '取消', inputValue: task.title,
      inputPattern: /\S+/, inputErrorMessage: '名称不能为空',
    })
    await workspace.renameTask(task, value)
    ElMessage.success('已重命名')
  } catch (error) {
    if (!isMessageBoxCancel(error)) console.error('重命名失败:', error)
  }
}
const handleDeleteTask = async (task: AgentTask) => {
  try {
    await ElMessageBox.confirm(`确定删除任务「${task.title}」吗？正在执行的该任务会停止，对话记录将一并删除。`, '删除任务', {
      confirmButtonText: '删除', cancelButtonText: '取消', type: 'warning',
    })
    await workspace.deleteTask(task)
    ElMessage.success('已删除')
  } catch (error) {
    if (!isMessageBoxCancel(error)) console.error('删除失败:', error)
  }
}
const handleOpenConsole = () => window.open(router.resolve('/dataRoom/page/index').href, '_blank', 'noopener,noreferrer')
const handleOpenDataset = () => window.open(router.resolve('/dataRoom/dataset/index').href, '_blank', 'noopener,noreferrer')
const handleSend = (text: string) => {
  if (!selectedSource.value?.enabled || !selectedSource.value.apiKeyConfigured) {
    ElMessage.warning(state.activeThreadId ? '该任务的模型源未记录、已停用或已删除，请新建任务并选择可用模型源' : '请先添加并选择一个模型源')
    if (!state.activeThreadId && sourceList.value.canManage) settingsOpen.value = true
    return
  }
  void workspace.send(text, selectedSourceId.value, modelName.value)
}
const handleAbort = () => { void workspace.abort().catch(() => { /* The task's stop error remains visible. */ }) }
</script>

<template>
  <div class="agent-home">
    <div class="agent-home__sidebar" :class="{ 'agent-home__sidebar--collapsed': sidebarCollapsed }">
      <TaskSidebar
        :tasks="state.tasks"
        :current-thread-id="state.activeThreadId"
        :loading="state.listLoading"
        :task-states="taskStates"
        :error="state.listError"
        :before-logout="() => workspace.stopAll()"
        @retry="workspace.loadTasks()"
        @new-task="handleNewTask"
        @select="handleSelectTask"
        @rename="handleRenameTask"
        @delete="handleDeleteTask"
        @open-console="handleOpenConsole"
        @open-dataset="handleOpenDataset"
      />
    </div>
    <div class="agent-home__main">
      <header class="agent-home__header">
        <el-icon
          class="agent-home__collapse-btn"
          :title="sidebarCollapsed ? '展开侧边栏' : '收起侧边栏'"
          @click="sidebarCollapsed = !sidebarCollapsed"
        >
          <Expand v-if="sidebarCollapsed" />
          <Fold v-else />
        </el-icon>
        <span class="agent-home__title" :title="currentTaskTitle">{{ currentTaskTitle }}</span>
        <el-button v-if="sourceList.canManage" class="agent-home__model-settings" text :disabled="running" @click="settingsOpen = true">模型配置</el-button>
      </header>
      <el-alert v-if="currentSession?.loadError" class="agent-home__notice" type="error" :closable="false" :title="currentSession.loadError">
        <el-button text type="primary" @click="workspace.selectTask(currentSession.task)">重新加载</el-button>
      </el-alert>
      <el-alert v-if="currentSession?.storageError" class="agent-home__notice" type="error" :closable="false" :title="currentSession.storageError">
        <el-button text type="primary" :disabled="running" @click="workspace.retrySave(state.activeThreadId)">重试保存</el-button>
      </el-alert>
      <el-alert v-if="currentSession?.stopError" class="agent-home__notice" type="error" :closable="false" :title="currentSession.stopError">
        <el-button text type="primary" :disabled="currentSession.phase === 'stopping'" @click="handleAbort">重试停止</el-button>
      </el-alert>
      <ChatPanel v-model:draft-text="draftText" :messages="messages" :running="running" :disabled="currentSession?.phase === 'loading' || !!currentSession?.loadError || !!currentSession?.stopError" :status-label="statusLabel" :model-name="modelName" :sources="sourceList.sources" :source-id="selectedSourceId" :source-locked="!!state.activeThreadId" @source-change="selectedSourceId = $event" @send="handleSend" @abort="handleAbort" />
      <el-drawer v-model="settingsOpen" title="模型源管理" size="min(1050px, 95vw)" destroy-on-close>
        <ModelSourceSettings @changed="loadModelSources" />
      </el-drawer>
    </div>
  </div>
</template>

<style scoped lang="scss">
.agent-home {
  display: flex;
  height: 100vh;
  width: 100%;
  overflow: hidden;
  background: var(--el-bg-color-page);

  // 侧边栏折叠动画：外层容器宽度 260px -> 0，内部侧栏保持原宽度被裁剪，形成滑动收起效果
  &__sidebar {
    width: 260px;
    height: 100%;
    flex-shrink: 0;
    overflow: hidden;
    transition: width 0.25s ease;

    &--collapsed {
      width: 0;
    }
  }

  &__main {
    display: flex;
    flex-direction: column;
    flex: 1;
    min-width: 0;
    height: 100%;
  }

  // 固定头部：位于滚动区外，消息列表滚动时保持不动
  &__header {
    position: relative;
    display: flex;
    align-items: center;
    height: 48px;
    flex-shrink: 0;
    padding: 0 16px;
    border-bottom: 1px solid var(--el-border-color-light);
    background: var(--el-bg-color);
  }

  &__notice { flex-shrink: 0; border-radius: 0; }

  &__model-settings { margin-left: auto; z-index: 1; }

  &__collapse-btn {
    font-size: 18px;
    color: var(--el-text-color-regular);
    cursor: pointer;

    &:hover {
      color: var(--el-color-primary);
    }
  }

  // 标题绝对居中，不受左侧图标宽度影响；超长省略
  &__title {
    position: absolute;
    left: 50%;
    max-width: 60%;
    transform: translateX(-50%);
    font-size: 14px;
    font-weight: 600;
    color: var(--el-text-color-primary);
    line-height: 22px;
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
}
</style>
