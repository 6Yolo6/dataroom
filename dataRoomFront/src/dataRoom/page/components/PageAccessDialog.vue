<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Delete, Plus, Refresh } from '@element-plus/icons-vue'
import { pageApi, type PageAccessUser, type PageEntity } from '@/dataRoom/page/api'
import { isViewerOnlySubject, validatePageGrants, type PageAccessGrant, type PageGrantPermission } from '@/dataRoom/access/permissions'

const props = defineProps<{ modelValue: boolean; page?: PageEntity | null }>()
const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  saved: []
}>()
interface GrantRow extends PageAccessGrant { key: number }

const visible = computed({
  get: () => props.modelValue,
  set: (value: boolean) => emit('update:modelValue', value),
})
const rows = ref<GrantRow[]>([])
const loading = ref(false)
const saving = ref(false)
const ready = ref(false)
const loadFailed = ref(false)
const searchingUsers = ref(false)
const foundUsers = ref<PageAccessUser[]>([])
const cachedUsers = ref<Record<string, PageAccessUser>>({})
let nextRowKey = 0
let detailVersion = 0
let searchVersion = 0

const roles = [
  { value: 'manager', label: '管理员' },
  { value: 'developer', label: '开发者' },
  { value: 'sharer', label: '访问者' },
]
const permissionOptions: { value: PageGrantPermission; label: string }[] = [
  { value: 'VIEW', label: '查看' },
  { value: 'EDIT', label: '编辑' },
  { value: 'PUBLISH', label: '发布' },
  { value: 'DELETE', label: '删除' },
  { value: 'SHARE', label: '分享' },
]
const isAllowedPermission = (permission: PageGrantPermission) => props.page?.pageType !== 'directory' || (permission !== 'PUBLISH' && permission !== 'SHARE')
const permissions = computed(() => permissionOptions.filter((permission) => isAllowedPermission(permission.value)))
const userOptions = computed(() => {
  const options = new Map(foundUsers.value.map((user) => [user.id, user]))
  for (const row of rows.value) {
    if (row.subjectType !== 'USER' || !row.subjectId) continue
    options.set(row.subjectId, cachedUsers.value[row.subjectId] || { id: row.subjectId, account: row.subjectId, username: '用户', role: '' })
  }
  return [...options.values()]
})
const userLabel = (user: PageAccessUser) => user.username && user.username !== user.account ? `${user.username}（${user.account}）` : user.account
const viewerOnly = (row: GrantRow) => isViewerOnlySubject(row, cachedUsers.value[row.subjectId]?.role)
const rememberUsers = (users: PageAccessUser[]) => {
  for (const user of users) cachedUsers.value[user.id] = user
  foundUsers.value = users
}

const loadDetail = async () => {
  const pageCode = props.page?.code
  const version = ++detailVersion
  ready.value = false
  loadFailed.value = false
  rows.value = []
  if (!pageCode) { loadFailed.value = true; return }
  loading.value = true
  try {
    const [detail, users] = await Promise.all([pageApi.accessDetail(pageCode), pageApi.accessUsers()])
    if (version !== detailVersion || !props.modelValue) return
    rememberUsers(users || [])
    rows.value = (detail.grants || []).map((grant) => ({ ...grant, permissions: grant.permissions.filter(isAllowedPermission), key: ++nextRowKey }))
    ready.value = true
  } catch {
    if (version === detailVersion) loadFailed.value = true
  } finally {
    if (version === detailVersion) loading.value = false
  }
}

const searchUsers = async (keyword: string) => {
  const version = ++searchVersion
  searchingUsers.value = true
  try {
    const users = await pageApi.accessUsers(keyword.trim())
    if (version === searchVersion && props.modelValue) rememberUsers(users || [])
  } catch {
    if (version === searchVersion) ElMessage.error('用户查询失败，请重试')
  } finally {
    if (version === searchVersion) searchingUsers.value = false
  }
}

const resetSubject = (row: GrantRow) => {
  row.subjectId = ''
  row.permissions = ['VIEW']
}
const updateSubject = (row: GrantRow) => {
  if (viewerOnly(row)) row.permissions = ['VIEW']
}
const addRow = () => rows.value.push({ key: ++nextRowKey, subjectType: 'USER', subjectId: '', permissions: ['VIEW'] })
const removeRow = (key: number) => { rows.value = rows.value.filter((row) => row.key !== key) }

const save = async () => {
  if (!ready.value || !props.page?.code || saving.value) return
  const grants = rows.value.map(({ subjectType, subjectId, permissions }) => ({ subjectType, subjectId, permissions: permissions.filter(isAllowedPermission) }))
  const userRoles = Object.fromEntries(Object.values(cachedUsers.value).map((user) => [user.id, user.role]))
  const error = validatePageGrants(grants, userRoles)
  if (error) { ElMessage.warning(error); return }
  saving.value = true
  try {
    await pageApi.saveAccess({ pageCode: props.page.code, grants })
    ElMessage.success('授权已保存')
    emit('saved')
    visible.value = false
  } catch {
    // The request layer displays the server's validation error.
  } finally {
    saving.value = false
  }
}
const beforeClose = (done: () => void) => { if (!saving.value) done() }

watch([() => props.modelValue, () => props.page?.code], ([open]) => {
  if (open) {
    cachedUsers.value = {}
    foundUsers.value = []
    void loadDetail()
  } else {
    detailVersion += 1
    searchVersion += 1
    loading.value = false
    searchingUsers.value = false
    ready.value = false
  }
})
</script>

<template>
  <el-dialog v-model="visible" title="页面授权" width="min(960px, calc(100vw - 32px))" class="page-access-dialog" :close-on-click-modal="false" :close-on-press-escape="!saving" :before-close="beforeClose">
    <div class="access-page-name">{{ page?.name }}</div>
    <el-alert class="access-help" type="info" :closable="false" title="查看仅限已发布页面；编辑仅对开发者生效。目录授权不继承到下级页面。" />
    <p class="access-effective">用户与角色权限合并生效；管理员始终拥有页面支持的全部权限。</p>
    <div class="access-body" v-loading="loading">
      <el-result v-if="loadFailed" icon="error" title="授权加载失败" sub-title="重试后再编辑授权">
        <template #extra><el-button :icon="Refresh" @click="loadDetail">重试</el-button></template>
      </el-result>
      <template v-else-if="ready">
        <el-empty v-if="rows.length === 0" :image-size="90" description="暂无额外授权" />
        <div class="grant-list" v-else>
          <div v-for="row in rows" :key="row.key" class="grant-row">
            <div class="grant-subject">
              <el-select v-model="row.subjectType" aria-label="授权对象类型" class="subject-type" :disabled="saving" @change="resetSubject(row)">
                <el-option label="用户" value="USER" /><el-option label="角色" value="ROLE" />
              </el-select>
              <el-select v-if="row.subjectType === 'USER'" v-model="row.subjectId" class="subject-value" aria-label="授权用户" placeholder="搜索姓名或账号" filterable remote :remote-method="searchUsers" :loading="searchingUsers" :disabled="saving" @change="updateSubject(row)">
                <el-option v-for="user in userOptions" :key="user.id" :value="user.id" :label="userLabel(user)" />
              </el-select>
              <el-select v-else v-model="row.subjectId" class="subject-value" aria-label="授权角色" placeholder="选择角色" :disabled="saving" @change="updateSubject(row)">
                <el-option v-for="role in roles" :key="role.value" :value="role.value" :label="role.label" />
              </el-select>
              <el-button class="remove-grant" :icon="Delete" :disabled="saving" text type="danger" aria-label="移除授权" @click="removeRow(row.key)" />
            </div>
            <el-checkbox-group v-model="row.permissions" class="grant-permissions" :disabled="saving">
              <el-checkbox v-for="permission in permissions" :key="permission.value" :value="permission.value" :disabled="viewerOnly(row) && permission.value !== 'VIEW'">{{ permission.label }}</el-checkbox>
            </el-checkbox-group>
          </div>
        </div>
        <el-button :icon="Plus" :disabled="saving" @click="addRow">添加授权</el-button>
      </template>
    </div>
    <template #footer>
      <el-button :disabled="saving" @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="saving" :disabled="!ready || loading" @click="save">保存授权</el-button>
    </template>
  </el-dialog>
</template>

<style scoped lang="scss">
.access-page-name { margin: 0 0 14px; font-size: 16px; font-weight: 600; word-break: break-all; }
.access-help { margin-bottom: 20px; }
.access-effective { margin: -8px 0 18px; color: var(--el-text-color-secondary); font-size: 13px; }
.access-body { min-height: 180px; }
.grant-list { display: flex; flex-direction: column; gap: 12px; margin-bottom: 16px; max-height: 52vh; overflow-y: auto; }
.grant-row { padding: 14px 16px; border: 1px solid var(--el-border-color-light); border-radius: 6px; }
.grant-subject { display: flex; align-items: center; gap: 12px; }
.subject-type { width: 100px; flex-shrink: 0; }
.subject-value { flex: 1; min-width: 0; }
.remove-grant { flex-shrink: 0; }
.grant-permissions { margin: 10px 0 0 112px; }
@media (max-width: 680px) {
  .grant-row { padding: 12px; }
  .grant-subject { gap: 8px; }
  .subject-type { width: 80px; }
  .grant-permissions { margin-left: 0; }
}
</style>
