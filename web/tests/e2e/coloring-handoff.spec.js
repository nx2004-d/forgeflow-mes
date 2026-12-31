import { expect, test } from '@playwright/test'
import { backend, login } from './fixtures'

// 交接数量只在「印刷进出厂」环节要求填写：服务端在 allowed-actions 里回传
// printingMovementRequired，前端据此决定完成本部门时要不要填数量。
// 上色工序本身不要求交接数量（上游 669bff5 已把这套语义迁到印刷环节）。

test('requires a handoff quantity only for the printing movement stage', async ({ page }) => {
  const state = await backend(page)
  state.order.currentStage.stageStatus = 'IN_PROGRESS'
  // 当前工序是印刷（FORGEFLOW-N016），服务端要求登记实际送出数量。
  state.order.currentStage.workshopCodeSnapshot = 'FORGEFLOW-N016'
  state.printingMovementRequired = true
  await login(page, '/orders/100?tab=progress')

  // 印刷送出环节，完成按钮的文案改成「登记实际送出」。
  const complete = page.getByRole('button', { name: '登记实际送出' })
  const dialog = page.getByRole('dialog')
  await complete.click()
  const quantity = dialog.getByPlaceholder('填写实际数量')
  await expect(quantity).toBeVisible()
  await dialog.getByRole('button', { name: '确认操作' }).click()
  await expect(dialog.getByText('请填写实际数量')).toBeVisible()
  expect(state.actionBodies.filter(({ path }) => path.endsWith('/complete'))).toHaveLength(0)

  await quantity.fill('100')
  await dialog.getByRole('button', { name: '确认操作' }).click()
  const submitted = state.actionBodies.filter(({ path }) => path.endsWith('/complete'))
  expect(submitted).toHaveLength(1)
  expect(submitted[0].body).toMatchObject({ handoffQuantity: 100 })
})

test('does not ask for a handoff quantity on an ordinary stage', async ({ page }) => {
  const state = await backend(page)
  state.order.currentStage.stageStatus = 'IN_PROGRESS'
  state.printingMovementRequired = false
  await login(page, '/orders/100?tab=progress')

  const complete = page.getByRole('button', { name: '完成本部门' })
  const dialog = page.getByRole('dialog')
  await complete.click()
  await expect(dialog.getByPlaceholder('填写实际数量')).toHaveCount(0)
  await dialog.getByRole('button', { name: '确认操作' }).click()

  const submitted = state.actionBodies.filter(({ path }) => path.endsWith('/complete'))
  expect(submitted).toHaveLength(1)
  expect(submitted[0].body).not.toHaveProperty('handoffQuantity')
})
