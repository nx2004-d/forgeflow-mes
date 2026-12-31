import { expect, test } from '@playwright/test'
import { login } from './fixtures'

for (const station of ['mould-intake','printing']) {
  test(station + ' keeps the current order and artwork together when switching on desktop and phone', async ({ page }) => {
    const mould = station === 'mould-intake'
    const rows = Array.from({length:6}, (_,i) => ({
      id:i+1, assignmentId:i+1, workorderId:i+1, serialNo:String(622340+i), orderNo:'TEST-'+i, designNo:'TEST-'+i,
      stageId:200+i, attemptNo:1, flowVersion:1, stageStatus:'WAIT_RECEIVE', hasArtwork:i !== 2, quantity:200+i,
      personName:'测试员', type:'SAMPLE', status:'READY', overallStatus:'OPEN', targetQty:3, completedQty:0
    }))
    await page.route('**/prod-api/**', route => {
      const url = new URL(route.request().url())
      const path = url.pathname.slice('/prod-api'.length)
      const reply = fields => route.fulfill({ json:{ code:200, ...fields } })
      if (path === '/captchaImage') return reply({captchaEnabled:false})
      if (path === '/login') return reply({ token:'fixture' })
      if (path === '/getInfo') return reply({ user:{userId:8,userName:'fixture'},
        roles:[mould ? 'mould_intake' : 'printing_operator'], permissions:[mould ? 'mes:mould:intake' : 'mes:printing:work'] })
      if (path === '/mes/production-arrivals') return reply({data:{cursor:'0',arrivals:[]}})
      if (path === '/mes/mould-intake/pending' || path === '/mes/printing/tasks') return reply({ data:{rows,total:rows.length} })
      if (path.endsWith('/artwork')) {
        const i = Number(path.split('/').at(-2)) - (mould ? 622340 : 1)
        return route.fulfill({ contentType:'image/svg+xml',
          body:'<svg xmlns="http://www.w3.org/2000/svg" width="' + (240+i) + '" height="240"><circle cx="120" cy="120" r="90" fill="#007b65" stroke="#c69b4e" stroke-width="8"/></svg>' })
      }
      return reply({data:[]})
    })
    await page.setViewportSize({width:1346,height:883})
    await login(page,'/'+station)
    const focus = page.getByRole('region',{name:'当前订单'})
    const job = focus.locator('.press-job')
    const artwork = job.locator('.thumb img')
    const number = job.locator('.order-number')
    const list = page.locator(mould ? '#mould-orders' : '#printing-orders')
    const capture = async width => {
      if (process.env.PRESS_TEST_OUTPUT) await page.screenshot({path:process.env.PRESS_TEST_OUTPUT+'/'+station+width+'.png'})
    }
    await page.setViewportSize({width:2256,height:1251})
    await expect(list.locator(':scope > li')).toHaveCount(6)
    await expect(focus).toHaveCount(0)
    const boxes = await list.locator(':scope > li').evaluateAll(items => items.map(el => el.getBoundingClientRect()))
    expect(boxes.every((r,i) => r.height <= 90 && (!i || r.y >= boxes[i-1].bottom))).toBe(true)
    await capture('list2256')
    await page.getByRole('button',{name:'单笔查看'}).click()
    await expect(list).toHaveCount(0)
    await expect(focus.getByText('本页订单')).toHaveCount(0)
    await expect(artwork).toHaveJSProperty('naturalWidth',240)
    await expect(number).toHaveText('622340')
    const font = await number.evaluate(el => parseFloat(getComputedStyle(el).fontSize))
    const action = job.locator('.button.primary')
    const frame = await artwork.boundingBox()
    expect(font).toBeLessThanOrEqual(30)
    expect((await action.boundingBox()).width).toBeLessThanOrEqual(160)
    expect(frame.width).toBeLessThanOrEqual(240)
    expect(frame.x + frame.width).toBeLessThan((await number.boundingBox()).x)
    await page.setViewportSize({width:1346,height:883})
    await capture(1346)
    await focus.getByRole('button',{name:'下一单'}).click()
    await expect(number).toHaveText('622341')
    await expect(artwork).toHaveJSProperty('naturalWidth',241)
    await page.setViewportSize({width:2256,height:1251})
    await focus.getByRole('button',{name:'下一单'}).click()
    await expect(number).toHaveText('622342')
    await expect(job.getByText(mould ? '无图稿' : '开单图稿待核对')).toBeVisible()
    expect((await job.boundingBox()).height).toBeLessThan(250)
    await capture('empty2256')
    await page.getByRole('button',{name:'返回列表'}).click()
    await expect(focus).toHaveCount(0)
    await expect(list).toBeVisible()
    await page.getByRole('button',{name:'单笔查看'}).click()
    await expect(number).toHaveText('622342')
    for (const width of [320,390]) {
      await page.setViewportSize({width,height:844})
      const rail = focus.getByRole('group',{name:'按流水号切换'})
      expect(await rail.evaluate(el => [...el.children].filter(b => b.offsetLeft - el.firstElementChild.offsetLeft < el.clientWidth).length)).toBe(4)
      expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width)
      await expect(list).toHaveCount(0)
      expect((await job.locator('.thumb').boundingBox()).height).toBeLessThan(44)
      await capture(width)
    }
    await focus.getByRole('button',{name:'切换到 622345'}).click()
    await expect(number).toHaveText('622345')
    await expect(artwork).toHaveJSProperty('naturalWidth',245)
    await page.getByRole('button',{name:'返回列表'}).click()
    await expect(list).toBeVisible()
    await capture('list390')
    if (!mould) {
      await page.setViewportSize({width:320,height:800})
      const toggle = page.getByRole('button',{name:'单笔查看'})
      const batch = page.getByRole('button',{name:'批量报工'})
      expect((await toggle.boundingBox()).y).toBe((await batch.boundingBox()).y)
      await toggle.click()
      await batch.click()
      await expect(focus).toHaveCount(0)
      await expect(page.locator('.printing-list .order-details')).toHaveCount(6)
    }
  })
}
