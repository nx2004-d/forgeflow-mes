import { expect, test } from '@playwright/test'
import QRCode from 'qrcode'
import { PNG } from 'pngjs'
import { login } from './fixtures'

test('mould queue shows compact readable cards and preserves actions', async ({ page }) => {
  await page.setViewportSize({ width:390, height:844 })
  const requests = []
  const artwork = await QRCode.toBuffer('test artwork preview')
  const portrait = new PNG({ width:105, height:252 })
  portrait.data.fill(255)
  const portraitArtwork = PNG.sync.write(portrait)
  const rows = Array.from({ length:36 }, (_, index) => ({
    orderNo:`TC26-${1000 + index}`, serialNo:String(621000 + index), hasArtwork:index !== 1,
    orderDate:index === 0 ? '2026-06-09' : null,
    photoCount:index === 2 ? 2 : 0, stageStatus:index === 3 ? 'BLOCKED' : 'WAIT_RECEIVE'
  }))
  await page.route('**/prod-api/**', route => {
    const url = new URL(route.request().url())
    const path = url.pathname.replace(/^\/prod-api/, '')
    const reply = fields => route.fulfill({ json:{ code:200, ...fields } })
    if (path === '/captchaImage') return reply({ captchaEnabled:false })
    if (path === '/login') return reply({ token:'fixture' })
    if (path === '/getInfo') return reply({ user:{ userId:8, userName:'fixture' }, roles:['mould_intake'], permissions:['mes:mould:intake'] })
    if (path === '/getRouters') return reply({ data:[] })
    if (path === '/mes/mould-intake/pending') {
      requests.push(Object.fromEntries(url.searchParams))
      return reply({ data:{ rows, total:90 } })
    }
    if (/^\/mes\/mould-intake\/pending\/\d+\/artworks$/.test(path)) return reply({data:[{artworkId:1}]})
    if (/^\/mes\/mould-intake\/pending\/\d+\/artwork$/.test(path)) {
      const body = path.endsWith('/621000/artwork') ? portraitArtwork : artwork
      return route.fulfill({ contentType:'image/png', body })
    }
    return reply({ code:404, msg:'Unexpected route ' + path })
  })
  await login(page, '/mould-intake')
  const cards = page.locator('.queue-row')
  await expect(cards).toHaveCount(36)
  await expect(cards.nth(0)).toContainText('TC26-1000')
  await expect(cards.nth(0)).toContainText('#621000')
  await expect(cards.first().locator('time')).toHaveAttribute('datetime','2026-06-09')
  await expect(cards.nth(1)).toContainText('无图稿')
  await expect(cards.nth(2)).toContainText('已传 2 张')
  await expect(cards.nth(3)).toContainText('未到刻模')
  await expect(cards.nth(0).getByRole('button', { name:'上传图片 TC26-1000' })).toBeVisible()
  const portraitImage = cards.first().locator('.thumb img')
  await expect(portraitImage).toHaveJSProperty('naturalHeight', 252)
  for (const width of [320,390,520,900,901,1024,1440]) {
    await page.setViewportSize({ width, height:844 })
    const layout = await cards.evaluateAll(nodes => {
      const boxes = nodes.map(node => node.getBoundingClientRect())
      return {
        columns:boxes.filter(box => box.top === boxes[0].top).length,
        imageWidth:nodes[0].querySelector('.thumb').getBoundingClientRect().width,
        pageWidth:document.documentElement.scrollWidth
      }
    })
    await expect(cards.first().locator('time')).toHaveText(width <= 900 ? '06/09' : '2026-06-09')
    expect(layout.columns).toBe(1)
    expect(layout.imageWidth).toBeGreaterThanOrEqual(width <= 900 ? 60 : 64)
    if(width<=900){
      const [thumb,serial,action]=await Promise.all(['.thumb','.serial','.row-actions button'].map(sel=>cards.first().locator(sel).boundingBox()))
      expect(thumb.x+thumb.width).toBeLessThan(serial.x)
      expect(serial.x+serial.width).toBeLessThan(action.x)
      expect(action.y).toBeLessThan(thumb.y+thumb.height)
    }
    if (width > 900) {
      const headers = page.locator('.order-columns span')
      for (const [i,sel] of ['.thumb','.order-identity','.order-date','.pieces','.row-status','.row-actions button'].entries()) {
        const cell = await cards.first().locator(sel).boundingBox()
        expect(Math.abs(cell.x - (await headers.nth(i).boundingBox()).x)).toBeLessThan(1)
      }
    }
    const search = page.getByRole('searchbox', { name:'订单号或流水号' })
    expect((await search.boundingBox()).height).toBe(44)
    expect((await cards.first().getByRole('button', {name:'上传图片 TC26-1000'}).boundingBox()).height).toBeGreaterThanOrEqual(width <= 900 ? 44 : 34)
    expect(layout.pageWidth).toBeLessThanOrEqual(width)
    const thumbnail = await portraitImage.evaluate(image => {
      const frame = image.parentElement
      return {
        imageHeight:image.getBoundingClientRect().height,
        frameHeight:frame.clientHeight,
        fit:getComputedStyle(image).objectFit
      }
    })
    expect(thumbnail.imageHeight).toBeLessThanOrEqual(thumbnail.frameHeight + 1)
    expect(thumbnail.fit).toBe('contain')
  }
  await page.getByRole('button', { name:'查看订单 TC26-1000 的图稿' }).click()
  await expect(page.getByRole('dialog',{name:'订单图稿'}).getByRole('heading')).toContainText('621000')
  await expect(page.getByAltText('第 1 张图稿')).toBeVisible()
  await page.keyboard.press('Escape')
  await page.getByRole('button', { name:'下一页', exact:true }).click()
  await expect.poll(() => requests.at(-1)).toMatchObject({ pageNum:'2', pageSize:'36' })
})
