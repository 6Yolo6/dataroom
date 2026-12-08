<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { modelSourceApi } from '../agent-home/api'
import type { ModelSource, ModelSourceInput, ModelSourceList } from '../agent-home/types'

const emit = defineEmits<{ (e: 'changed'): void }>()
const data = ref<ModelSourceList>({ defaultSourceId: '', sources: [], canManage: false })
const loading = ref(false)
const saving = ref(false)
const editing = ref(false)
const advanced = ref<string[]>([])
const defaults = (): ModelSourceInput => ({ name: '', provider: 'responses', modelName: 'gpt-6.1-sol', baseUrl: '', apiKey: '', enabled: true, stream: true, reasoningEffort: '', enableThinking: false, maxIters: 30, responsesTimeoutSeconds: 300 })
const form = reactive<ModelSourceInput>(defaults())
const load = async () => {
  loading.value = true
  try { data.value = await modelSourceApi.list() }
  catch { /* request interceptor shows the error */ }
  finally { loading.value = false }
}
const openEditor = (source?: ModelSource) => {
  Object.assign(form, defaults(), source || {}, { id: source?.id, apiKey: '' })
  advanced.value = []
  editing.value = true
}
const clearSecret = () => { form.apiKey = '' }
const save = async () => {
  if (!form.name.trim() || !form.modelName.trim() || !form.baseUrl.trim() || (!form.id && !form.apiKey.trim())) {
    ElMessage.warning('请填写显示名称、模型、API 地址及新增来源的 Key')
    return
  }
  saving.value = true
  try {
    await modelSourceApi.save({ ...form })
    form.apiKey = ''
    editing.value = false
    ElMessage.success('模型源已保存，新任务可直接使用')
    await load()
    emit('changed')
  } catch { /* request interceptor shows the error */ }
  finally { saving.value = false }
}
const makeDefault = async (source: ModelSource) => {
  try {
    await modelSourceApi.setDefault(source.id)
    await load()
    emit('changed')
    ElMessage.success('默认模型源已更新')
  } catch { /* request interceptor shows the error */ }
}
const remove = async (source: ModelSource) => {
  try {
    await ElMessageBox.confirm(`删除「${source.name}」？使用它的任务将无法继续调用模型。`, '删除模型源', { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' })
    await modelSourceApi.delete(source.id)
    await load()
    emit('changed')
    ElMessage.success('模型源已删除')
  } catch { /* cancellation or error already displayed */ }
}
onMounted(load)
</script>

<template>
  <section class="model-sources" v-loading="loading">
    <header class="model-sources__header">
      <div><h2>模型源配置</h2><p>保存多个 API 与模型，在新任务中选择使用；保存后立即生效。</p></div>
      <el-button v-if="data.canManage" type="primary" @click="openEditor()">新增模型源</el-button>
    </header>
    <el-alert :closable="false" type="info" show-icon title="API Key 加密保存在服务端，编辑时留空保留原 Key。已有任务继续使用创建时的配置；停用或删除来源后停止后续调用。" />
    <el-empty v-if="!loading && data.sources.length === 0" description="尚未配置模型源">
      <el-button v-if="data.canManage" type="primary" @click="openEditor()">添加第一个模型源</el-button>
      <span v-else>请联系管理员添加模型源</span>
    </el-empty>
    <el-table v-else :data="data.sources" class="model-sources__table" row-key="id">
      <el-table-column label="显示名称 / 模型 ID" min-width="210">
        <template #default="{ row }"><strong>{{ row.name }}</strong><el-tag v-if="row.id === data.defaultSourceId" size="small" class="model-sources__default">默认</el-tag><div class="model-sources__muted">{{ row.modelName }}</div></template>
      </el-table-column>
      <el-table-column label="协议 / API 地址" min-width="250" show-overflow-tooltip>
        <template #default="{ row }"><el-tag size="small" type="info">{{ row.provider === 'openai' ? 'Chat Completions' : row.provider === 'responses' ? 'Responses' : 'DashScope' }}</el-tag><div class="model-sources__muted">{{ row.baseUrl }}</div></template>
      </el-table-column>
      <el-table-column label="状态" width="155"><template #default="{ row }"><el-tag :type="row.enabled ? 'success' : 'info'" size="small">{{ row.enabled ? '已启用' : '已停用' }}</el-tag><div class="model-sources__muted">Key {{ row.apiKeyConfigured ? '已配置' : '未配置' }}</div><div v-if="row.provider === 'responses'" class="model-sources__muted">{{ row.stream ? '事件空闲' : '响应等待' }} {{ row.responsesTimeoutSeconds }} 秒</div></template></el-table-column>
      <el-table-column v-if="data.canManage" label="操作" width="215" fixed="right"><template #default="{ row }">
        <el-button link type="primary" @click="openEditor(row as ModelSource)">编辑</el-button>
        <el-button link type="primary" :disabled="!row.enabled || row.id === data.defaultSourceId" @click="makeDefault(row as ModelSource)">设为默认</el-button>
        <el-button link type="danger" @click="remove(row as ModelSource)">删除</el-button>
      </template></el-table-column>
    </el-table>
    <p class="model-sources__note">一个模型源对应一组地址、协议、模型与 Key。显示名称可自定义后缀，用于区分相同模型的不同来源；模型 ID 单独填写。</p>

    <el-dialog v-model="editing" :title="form.id ? '编辑模型源' : '新增模型源'" width="620px" append-to-body :close-on-click-modal="false" @closed="clearSecret">
      <el-form label-position="top" @submit.prevent="save">
        <el-form-item label="显示名称（来源别名）" required><el-input v-model="form.name" maxlength="80" placeholder="例如：gpt-6.1-sol（源 A）" /></el-form-item>
        <el-form-item label="接口协议" required><el-select v-model="form.provider" style="width: 100%"><el-option value="responses" label="Responses API" /><el-option value="openai" label="Chat Completions（OpenAI 兼容）" /><el-option value="dashscope" label="DashScope（阿里百炼）" /></el-select></el-form-item>
        <el-form-item label="模型 ID（实际请求）" required><el-input v-model="form.modelName" maxlength="160" placeholder="填写服务实际支持的模型 ID" /></el-form-item>
        <el-form-item label="API 基础地址" required><el-input v-model="form.baseUrl" maxlength="2048" placeholder="https://你的服务地址/v1" /><div class="model-sources__hint">Responses 支持根地址、/v1 或完整 /v1/responses；请按提供商实际路径填写。</div></el-form-item>
        <el-form-item :label="form.id ? '更新 API Key（留空保留）' : 'API Key'" :required="!form.id"><el-input v-model="form.apiKey" type="password" show-password autocomplete="new-password" :placeholder="form.id ? '已配置；留空保留原 Key' : '输入 API Key'" maxlength="8192" /></el-form-item>
        <el-form-item label="启用此来源"><el-switch v-model="form.enabled" /></el-form-item>
        <el-collapse v-model="advanced"><el-collapse-item title="高级设置" name="options">
          <el-form-item label="流式输出"><el-switch v-model="form.stream" /></el-form-item>
          <el-form-item v-if="form.provider === 'responses'" label="推理强度"><el-select v-model="form.reasoningEffort"><el-option value="" label="使用服务默认值" /><el-option v-for="value in ['none','minimal','low','medium','high','xhigh']" :key="value" :value="value" :label="value" /></el-select></el-form-item>
          <el-form-item v-if="form.provider === 'responses'" :label="form.stream ? '首个数据事件 / 事件间空闲超时（秒）' : '完整响应等待超时（秒）'">
            <el-input-number v-model="form.responsesTimeoutSeconds" :min="1" :max="1800" />
            <div class="model-sources__hint">{{ form.stream ? '默认 300 秒；从发起请求到首个 SSE 数据事件、以及相邻数据事件之间分别计时，持续输出会重新计时。' : '默认 300 秒；非流式请求需在此时间内返回完整响应。' }} 修改后请新建任务，已有任务保留创建时的配置。</div>
          </el-form-item>
          <el-form-item v-if="form.provider === 'dashscope'" label="思考模式"><el-switch v-model="form.enableThinking" /></el-form-item>
          <el-form-item label="最大工具轮数"><el-input-number v-model="form.maxIters" :min="1" :max="60" /></el-form-item>
        </el-collapse-item></el-collapse>
      </el-form>
      <template #footer><el-button :disabled="saving" @click="editing = false">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存模型源</el-button></template>
    </el-dialog>
  </section>
</template>

<style scoped lang="scss">
.model-sources { padding: 24px; min-width: 0;
  &__header { display: flex; align-items: center; justify-content: space-between; gap: 16px; margin-bottom: 20px; h2 { margin: 0 0 8px; font-size: 22px; } p { margin: 0; color: var(--el-text-color-secondary); } }
  &__table { margin-top: 20px; }
  &__muted { font-size: 12px; line-height: 22px; color: var(--el-text-color-secondary); overflow: hidden; text-overflow: ellipsis; }
  &__default { margin-left: 8px; }
  &__hint, &__note { color: var(--el-text-color-secondary); font-size: 12px; line-height: 20px; }
  &__hint { margin-top: 5px; }
  &__note { margin-top: 18px; }
}
</style>
