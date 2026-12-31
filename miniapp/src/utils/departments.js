import { get } from './request'

function normalizeId(value) {
  return String(value == null ? '' : value)
}

export async function loadReportDepartments() {
  const response = await get('/badge/mini/report-departments')
  return Array.isArray(response.data) ? response.data : []
}

export function findDepartmentIndex(departments, preferredId, strictPreferred = false) {
  if (!Array.isArray(departments) || !departments.length) return -1
  const normalizedPreferredId = normalizeId(preferredId)
  if (normalizedPreferredId) {
    const preferredIndex = departments.findIndex(
      (item) => normalizeId(item && item.departmentId) === normalizedPreferredId
    )
    if (preferredIndex >= 0) return preferredIndex
    if (strictPreferred) return -1
  }

  const primaryIndex = departments.findIndex((item) => item && item.primary)
  return primaryIndex >= 0 ? primaryIndex : 0
}
