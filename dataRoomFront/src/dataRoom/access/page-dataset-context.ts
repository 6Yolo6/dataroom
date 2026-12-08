/** Context supplied by the active page route; authorization always happens on the server. */
export function pageDatasetContext(route: { name?: unknown; params: Record<string, unknown> } | undefined) {
  if (!route) return undefined
  const { pageCode, pageStatus } = route.params
  if (typeof pageCode !== 'string' || !pageCode) return undefined
  if (route.name === 'visualScreenPreview' || route.name === 'pagePreviewer') {
    if (typeof pageStatus !== 'string') return undefined
    return { pageCode, pageStatus }
  }
  if (route.name === 'visualScreenDesigner' || route.name === 'pageDesigner') {
    return { pageCode, pageStatus: 'design' }
  }
  return undefined
}
