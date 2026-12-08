<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { Refresh, Search, View } from '@element-plus/icons-vue'
import { pageApi, type PageEntity } from '@/dataRoom/page/api'
import { getPagePreviewPath } from '@/dataRoom/page/page-route'
import { getPageThumbnailSrc } from '@/dataRoom/page/page-thumbnail'
import { canOpenPublishedPage } from '@/dataRoom/access/permissions'
import { PageType } from '@/dataRoom/constants/PageType'
import visualScreenPlaceholder from '@/dataRoom/page/assets/image/大屏占位符.png'
import pagePlaceholder from '@/dataRoom/page/assets/image/仪表盘占位符.png'

const router = useRouter()
const searchName = ref('')
const pages = ref<PageEntity[]>([])
const loading = ref(false)
const failed = ref(false)
let requestVersion = 0

const getPlaceholder = (pageType?: string) => pageType === PageType.VISUAL_SCREEN ? visualScreenPlaceholder : pagePlaceholder
const getThumbnail = (page: PageEntity) => getPageThumbnailSrc(page, getPlaceholder)
const getTypeName = (pageType: string) => pageType === PageType.VISUAL_SCREEN ? '大屏' : 'PC端看板'

const loadPages = async () => {
  const version = ++requestVersion
  loading.value = true
  failed.value = false
  try {
    const name = searchName.value.trim()
    const result = await pageApi.published(name ? { name } : undefined)
    if (version !== requestVersion) return
    pages.value = (result || []).filter(canOpenPublishedPage)
  } catch {
    if (version !== requestVersion) return
    pages.value = []
    failed.value = true
  } finally {
    if (version === requestVersion) loading.value = false
  }
}

const openPage = (page: PageEntity) => {
  if (!canOpenPublishedPage(page)) return
  const path = getPagePreviewPath(page)
  if (path) window.open(router.resolve({ path }).href, '_blank', 'noopener')
}

onMounted(() => { void loadPages() })
onUnmounted(() => { requestVersion += 1 })
</script>

<template>
  <section class="dr-published">
    <div class="published-header">
      <div>
        <h1>我的看板</h1>
        <p>查看已获授权的已发布看板</p>
      </div>
      <form class="search-form" @submit.prevent="loadPages">
        <el-input v-model="searchName" placeholder="搜索看板名称" :prefix-icon="Search" clearable aria-label="看板名称" @clear="loadPages" />
        <el-button :icon="Search" native-type="submit" :loading="loading">查询</el-button>
      </form>
    </div>
    <div class="published-content" v-loading="loading" element-loading-text="正在加载看板">
      <el-result v-if="failed && !loading" icon="error" title="看板加载失败" sub-title="请稍后重试">
        <template #extra><el-button type="primary" :icon="Refresh" @click="loadPages">重试</el-button></template>
      </el-result>
      <el-scrollbar v-else>
        <div class="published-grid" v-if="pages.length">
          <button v-for="page in pages" :key="page.code" type="button" class="published-card" :aria-label="`打开看板：${page.name}`" @click="openPage(page)">
            <div class="card-cover">
              <el-image :src="getThumbnail(page)" fit="contain" lazy>
                <template #error><img :src="getPlaceholder(page.pageType)" alt="看板封面" /></template>
              </el-image>
              <span class="open-hint"><el-icon><View /></el-icon>打开看板</span>
            </div>
            <div class="card-info">
              <span class="type-label">{{ getTypeName(page.pageType) }}</span>
              <span class="page-name" :title="page.name">{{ page.name }}</span>
            </div>
          </button>
        </div>
        <el-empty v-else-if="!loading" :description="searchName.trim() ? '未找到匹配的看板' : '暂无可查看的已发布看板'" :image-size="160" />
      </el-scrollbar>
    </div>
  </section>
</template>

<style scoped lang="scss">
.dr-published {
  display: flex;
  flex-direction: column;
  gap: 20px;
  min-width: 0;
}
.published-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  h1 { margin: 0; font-size: 20px; font-weight: 600; }
  p { margin: 6px 0 0; font-size: 13px; color: var(--el-text-color-secondary); }
}
.search-form {
  display: flex;
  gap: 10px;
  width: min(420px, 50%);
}
.published-content { flex: 1; min-height: 180px; overflow: hidden; }
.published-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(260px, 1fr));
  gap: 20px;
  padding: 2px 2px 20px;
}
.published-card {
  padding: 0;
  min-width: 0;
  text-align: left;
  font: inherit;
  color: var(--el-text-color-primary);
  background: var(--el-fill-color-blank);
  border: 1px solid var(--el-border-color-light);
  border-radius: 8px;
  overflow: hidden;
  cursor: pointer;
  transition: border-color 0.2s ease;
  &:hover, &:focus-visible {
    border-color: var(--el-color-primary);
    outline: 2px solid var(--el-color-primary-light-8);
    .open-hint { opacity: 1; }
  }
}
.card-cover {
  position: relative;
  height: 190px;
  padding: 16px;
  box-sizing: border-box;
  background: var(--el-fill-color-lighter);
  .el-image { width: 100%; height: 100%; }
  img { width: 100%; height: 100%; object-fit: contain; }
}
.open-hint {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--el-color-primary);
  background: var(--el-color-primary-light-9);
  font-size: 14px;
  opacity: 0;
  transition: opacity 0.2s ease;
}
.card-info { display: flex; align-items: center; gap: 12px; padding: 14px 16px; border-top: 1px solid var(--el-border-color-lighter); }
.type-label { flex-shrink: 0; padding: 2px 8px; border-radius: 20px; font-size: 12px; color: var(--el-color-primary); background: var(--el-color-primary-light-9); }
.page-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 14px; font-weight: 600; }
@media (max-width: 680px) {
  .published-header { align-items: stretch; flex-direction: column; }
  .search-form { width: 100%; }
}
</style>
