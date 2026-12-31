import { workshopPersonalOnly } from '../../../web/src/workshop-access.js'

const TOKEN_KEY = 'forgeflow_mini_token'
const USER_KEY = 'forgeflow_mini_user'
const DEPARTMENTS_KEY = 'forgeflow_mini_departments'
const ACCESS_KEY = 'forgeflow_mini_access'

export function getToken() {
  return uni.getStorageSync(TOKEN_KEY) || ''
}

export function getUser() {
  return uni.getStorageSync(USER_KEY) || null
}

export function getDepartments() {
  const departments = uni.getStorageSync(DEPARTMENTS_KEY)
  return Array.isArray(departments) ? departments : []
}

export function getAccess() {
  const access = uni.getStorageSync(ACCESS_KEY)
  if (workshopPersonalOnly({user:getUser(), roles:access?.roles})) {
    return { ...access, workshopOnly:true, manager:false }
  }
  return access && typeof access === 'object'
    ? access
    : {
        manager: false,
        managerLevel: 'EMPLOYEE',
        roleLabel: '生产员工',
        canReport: getDepartments().length > 0,
        canReportAnyDepartment: false,
        canDeleteFeedback: false,
        coloringQuery: false,
        coloringOperate: false,
        roles: [],
      }
}

function cleanLotDrafts(nextUser) {
  for (const key of uni.getStorageInfoSync?.()?.keys || []) {
    const match=/^forgeflow-mini-(?:lots|lot-photo|lot-return):([^:]+):/.exec(key)
    if (match && match[1]!==String(nextUser||'')) uni.removeStorageSync(key)
  }
}

export function saveSession(data) {
  if (!data || !data.token) {
    throw new Error('登录结果中缺少访问令牌')
  }
  cleanLotDrafts(data.user?.userId)
  uni.setStorageSync(TOKEN_KEY, data.token)
  uni.setStorageSync(USER_KEY, data.user || null)
  uni.setStorageSync(DEPARTMENTS_KEY, data.departments || [])
  uni.setStorageSync(ACCESS_KEY, data.access || null)
}

export function updateProfile(data) {
  // A late response on a shared phone must never replace the new operator's scope.
  if (!getToken() || !data?.user?.userId || data.user.userId !== getUser()?.userId) return false
  uni.setStorageSync(USER_KEY, data.user)
  if (Array.isArray(data.departments)) {
    uni.setStorageSync(DEPARTMENTS_KEY, data.departments)
  }
  if (data.access) uni.setStorageSync(ACCESS_KEY, data.access)
  return true
}

export function clearSession(explicit=false) {
  if (explicit) cleanLotDrafts()
  uni.removeStorageSync(TOKEN_KEY)
  uni.removeStorageSync(USER_KEY)
  uni.removeStorageSync(DEPARTMENTS_KEY)
  uni.removeStorageSync(ACCESS_KEY)
}

export function isLoggedIn() {
  return Boolean(getToken())
}

let openingLogin = false
export function goToLogin() {
  if (openingLogin) return
  openingLogin = true
  uni.reLaunch({
    url: '/pages/login/index',
    fail(error) { uni.showToast({ title: '无法打开登录页，请重新进入小程序', icon: 'none' }) },
    complete() { setTimeout(() => { openingLogin = false }, 500) },
  })
}

export function requireLogin() {
  if (isLoggedIn()) return true
  goToLogin()
  return false
}
