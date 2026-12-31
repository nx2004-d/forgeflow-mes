// Credentials for the manual coloring checks.
//
// The manual specs drive a running environment, so they need real accounts.
// No password is stored in the repository: the values come from the
// environment, and the specs are skipped when they are missing.
//
//   FORGEFLOW_COLORING_ADMIN_PASSWORD  password of the coloring operator account
//   FORGEFLOW_ADMIN_PASSWORD            password of the system administrator
//
// Use isolated test accounts only.

const operatorUser = process.env.FORGEFLOW_COLORING_USER || ''
const operatorPassword = process.env.FORGEFLOW_COLORING_ADMIN_PASSWORD || ''
const adminUser = process.env.FORGEFLOW_ADMIN_USER || ''
const adminPassword = process.env.FORGEFLOW_ADMIN_PASSWORD || ''

export const COLORING_OPERATOR = { userName: operatorUser, password: operatorPassword }
export const COLORING_ADMIN = { userName: adminUser, password: adminPassword }

/** Skip the calling test when the operator credentials are not configured. */
export function requireOperator() {
  if (!operatorUser || !operatorPassword) {
    return 'Set FORGEFLOW_COLORING_USER and FORGEFLOW_COLORING_ADMIN_PASSWORD in the isolated environment'
  }
  return null
}

/** Skip the calling test when the administrator credentials are not configured. */
export function requireAdmin() {
  if (!adminUser || !adminPassword) {
    return 'Set FORGEFLOW_ADMIN_USER and FORGEFLOW_ADMIN_PASSWORD in the isolated environment'
  }
  return null
}
