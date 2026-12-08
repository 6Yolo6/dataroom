export type AppRole = 'manager' | 'developer' | 'sharer'
export type AccessLevel = 'signedIn' | 'developer' | 'manager'

export const getUserRoles = (role?: string | null): Set<string> => {
  const roles = new Set((role || '').split(',').map((item) => item.trim()).filter(Boolean))
  if (roles.has('manager')) roles.add('developer')
  if (roles.has('developer')) roles.add('sharer')
  return roles
}

export const hasUserRole = (role: string | null | undefined, required: AppRole) => getUserRoles(role).has(required)

export const isAccessLevel = (value: unknown): value is AccessLevel =>
  value === 'signedIn' || value === 'developer' || value === 'manager'

export const getAccessRedirect = (role: string | null | undefined, access: AccessLevel): string | null => {
  if (access === 'signedIn' || hasUserRole(role, access)) return null
  return access === 'manager' ? '/dataRoom/console/profile' : '/dataRoom/published'
}

export interface PagePermissions {
  view: boolean
  edit: boolean
  publish: boolean
  delete: boolean
  share: boolean
  manage: boolean
}

export type PageAction = 'rename' | 'design' | 'preview' | 'publish' | 'offline' | 'copy' | 'share' | 'delete' | 'access'

interface PageAccessSource {
  pageType?: string
  pageStatus?: string
  permissions?: Partial<PagePermissions>
}

export const canOpenPublishedPage = (page: Pick<PageAccessSource, 'pageType' | 'pageStatus'>): boolean =>
  (page.pageType === 'page' || page.pageType === 'visualScreen') && page.pageStatus?.toLowerCase() === 'published'

export const canPageAction = (page: PageAccessSource, action: PageAction): boolean => {
  const permissions = page.permissions
  if (!permissions) return false
  const directory = page.pageType === 'directory'
  const published = page.pageStatus?.toLowerCase() === 'published'
  switch (action) {
    case 'rename': return permissions.edit === true
    case 'design':
    case 'copy': return !directory && permissions.edit === true
    case 'preview': return !directory && permissions.view === true && (published || permissions.publish === true)
    case 'publish': return !directory && !published && permissions.publish === true
    case 'offline': return !directory && published && permissions.publish === true
    case 'share': return !directory && permissions.share === true
    case 'delete': return permissions.delete === true
    case 'access': return permissions.manage === true
  }
}

export const PAGE_GRANT_PERMISSIONS = ['VIEW', 'EDIT', 'PUBLISH', 'DELETE', 'SHARE'] as const
export type PageGrantPermission = typeof PAGE_GRANT_PERMISSIONS[number]
export type PageGrantSubjectType = 'USER' | 'ROLE'

export interface PageAccessGrant {
  subjectType: PageGrantSubjectType
  subjectId: string
  permissions: PageGrantPermission[]
}

export const isViewerOnlySubject = (grant: Pick<PageAccessGrant, 'subjectType' | 'subjectId'>, userRole?: string): boolean => {
  if (grant.subjectType === 'ROLE') return grant.subjectId === 'sharer'
  return !!userRole && hasUserRole(userRole, 'sharer') && !hasUserRole(userRole, 'developer')
}

export const validatePageGrants = (grants: PageAccessGrant[], userRoles: Record<string, string> = {}): string | null => {
  const subjects = new Set<string>()
  for (const [index, grant] of grants.entries()) {
    if (!grant.subjectId.trim()) return `第 ${index + 1} 行请选择授权对象`
    if (!grant.permissions.length) return `第 ${index + 1} 行请至少选择一项权限`
    const subject = `${grant.subjectType}:${grant.subjectId}`
    if (subjects.has(subject)) return '同一用户或角色只能添加一次'
    subjects.add(subject)
    if (isViewerOnlySubject(grant, userRoles[grant.subjectId]) && grant.permissions.some((item) => item !== 'VIEW')) {
      return '访问者只能授予查看权限'
    }
  }
  return null
}
