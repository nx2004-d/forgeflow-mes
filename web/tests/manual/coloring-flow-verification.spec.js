import { expect, test } from '@playwright/test'
import fs from 'fs'
import path from 'path'
import { COLORING_OPERATOR, requireOperator } from './credentials'

const BASE = 'http://127.0.0.1:49082'
const ORDER = 'TEST-SAMPLE-05'

async function login(page, userName, password) {
  await page.goto(BASE + '/login')
  await page.getByLabel('账号').fill(userName)
  await page.getByLabel('密码').fill(password)
  await page.getByRole('button', { name: '登录' }).click()
  await page.waitForTimeout(2000)
}

async function openJob(page, orderNo = ORDER) {
  await page.goto(BASE + '/coloring')
  await page.waitForTimeout(2000)
  const row = page.locator('tbody tr', { hasText: orderNo })
  await row.first().click()
  await page.waitForTimeout(2500)
  return page.locator('dialog.coloring-detail')
}

test('端到端 收料→分工修改作废→照片→质检→报工', async ({ page }) => {
  test.setTimeout(120000)
  const errors = []
  page.on('pageerror', e => errors.push('PAGEERROR ' + e.message))
  const missing = requireOperator()
  test.skip(!!missing, missing)
  await login(page, COLORING_OPERATOR.userName, COLORING_OPERATOR.password)

  const dialog = await openJob(page)
  console.log('=== 1. 详情可见:', await dialog.isVisible())

  // 收料
  await dialog.getByLabel('实收数量').fill('12')
  await dialog.getByRole('button', { name: '确认收料' }).click()
  await page.waitForTimeout(2500)
  console.log('=== 2. 收料后状态:', (await dialog.locator('.step').first().innerText()).replace(/\s+/g, ' ').slice(0, 60))

  // 添加分工
  await dialog.getByLabel('人员姓名').fill('员工丙')
  await dialog.getByLabel('分配数量').fill('7')
  await dialog.getByRole('button', { name: /添加分工|追加分工/ }).click()
  await page.waitForTimeout(2500)
  await dialog.getByLabel('人员姓名').fill('员工丁')
  await dialog.getByLabel('分配数量').fill('5')
  await dialog.getByRole('button', { name: /添加分工|追加分工/ }).click()
  await page.waitForTimeout(2500)
  console.log('=== 3. 分工后汇总:', (await dialog.locator('.step').nth(1).innerText()).replace(/\s+/g, ' ').slice(0, 70))

  // 修改第一条
  await dialog.getByRole('button', { name: '修改', exact: true }).first().click()
  await page.waitForTimeout(500)
  const inputs = dialog.locator('.edit-row input')
  await inputs.nth(0).fill('员工丙改')
  await inputs.nth(1).fill('9')
  await dialog.getByRole('button', { name: '保存修改' }).click()
  await page.waitForTimeout(2500)
  const firstLine = (await dialog.locator('.history li').first().innerText()).replace(/\s+/g, ' ')
  console.log('=== 4. 修改后首行:', firstLine.slice(0, 60))
  console.log('=== 4b. 已修改标签:', await dialog.locator('.tag-edited').count())

  // 作废第二条
  page.once('dialog', d => d.accept())
  await dialog.getByRole('button', { name: '作废', exact: true }).last().click()
  await page.waitForTimeout(2500)
  console.log('=== 5. 作废标签:', await dialog.locator('.tag-void').count())
  console.log('=== 5b. 作废后汇总:', (await dialog.locator('.step').nth(1).innerText()).replace(/\s+/g, ' ').slice(0, 70))
  await page.screenshot({ path: 'test-results/e2e-1-assign.png' })

  // 上传进度照片
  const png = Buffer.from(
    'iVBORw0KGgoAAAANSUhEUgAAAAoAAAAKCAYAAACNMs+9AAAAFUlEQVR42mNk+M9Qz0AEYBxVSF+FABJADveWkH6oAAAAAElFTkSuQmCC',
    'base64')
  const tmp = path.join('test-results', 'e2e-upload.png')
  fs.writeFileSync(tmp, png)

  const nodes = dialog.locator('.progress-node')
  console.log('=== 6. 进度节点数:', await nodes.count())
  for (let i = 0; i < await nodes.count(); i++) {
    const title = (await nodes.nth(i).locator('h4').innerText()).replace(/\s+/g, ' ')
    const fileInput = nodes.nth(i).locator('input[type=file]').first()
    const hasInput = await fileInput.count()
    console.log(`  节点${i}: ${title} | 上传入口:${hasInput}`)
    if (hasInput) {
      await fileInput.setInputFiles(tmp)
      await page.waitForTimeout(3000)
    }
  }
  console.log('=== 6b. 上传后图片数:', await dialog.locator('.photo-frame img').count())
  console.log('=== 6c. 节点状态:', JSON.stringify(await dialog.locator('.progress-node h4').allTextContents()))

  // 完成两个进度节点
  for (let i = 0; i < 2; i++) {
    const btn = dialog.getByRole('button', { name: /^标记.*完成$/ }).first()
    if (await btn.count()) {
      console.log(`  点击完成按钮: ${await btn.innerText()}`)
      await btn.click()
      await page.waitForTimeout(4000)
      console.log('  当前节点:', JSON.stringify(await dialog.locator('.progress-node h4').allTextContents()))
    } else {
      console.log('  没有可点的完成按钮')
    }
  }
  console.log('=== 7. 完成后节点:', JSON.stringify(await dialog.locator('.progress-node h4').allTextContents()))
  await page.screenshot({ path: 'test-results/e2e-2-progress.png' })

  // 质检：上传照片
  const inspectForm = dialog.locator('form').filter({ hasText: '合格数量' }).first()
  console.log('=== 8. 质检表单:', await inspectForm.count())
  if (await inspectForm.count()) {
    await inspectForm.locator('input[type=number]').first().fill('12')
    const qcInput = inspectForm.locator('input[type=file]').first()
    await qcInput.setInputFiles(tmp)
    await page.waitForTimeout(600)
    await inspectForm.getByRole('button', { name: '确认质检' }).click()
    await page.waitForTimeout(4000)
  }
  console.log('=== 8b. 质检后节点:', JSON.stringify(await dialog.locator('.progress-node h4').allTextContents()))
  console.log('=== 8c. 质检照片框:', await dialog.locator('.photo-frame').count())
  await page.screenshot({ path: 'test-results/e2e-3-inspect.png' })

  // 报工
  const doneBtn = dialog.getByRole('button', { name: '已完成', exact: true })
  console.log('=== 9. 报工已完成按钮:', await doneBtn.count())
  console.log('=== 9b. 报工区照片:', await dialog.locator('.report-photos .photo-frame').count())
  if (await doneBtn.count()) {
    await doneBtn.click()
    await page.waitForTimeout(3500)
    console.log('=== 9c. 报工后提示:', (await dialog.locator('.feedback[role=status]').allTextContents()).join(' | ').slice(0, 80))
  }
  await page.screenshot({ path: 'test-results/e2e-4-report.png' })
  console.log('=== 报错:', JSON.stringify(errors.slice(0, 6)))
})
