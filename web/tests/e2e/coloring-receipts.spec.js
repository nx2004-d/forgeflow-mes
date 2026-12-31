import { expect, test } from '@playwright/test'
import { login } from './fixtures'

for (const admin of [false, true]) {
  test((admin ? '管理员代签' : '上色收料') + '可以从首屏找到新单，核对后进入待分工', async ({page}) => {
    test.skip(admin && process.env.VITE_ENABLE_PLATING_MOBILE !== 'true', '管理员代签只用于已开启移动交接的历史批次')
    await page.setViewportSize({width: 375, height: 760})
    const incoming = { serialNo:'490012', handoffId:21, handoffLineId:30, quantity:37,
      sourceBatch:'B-21', handoffAt:'2026-11-20 10:20:00', nextReceiverId:admin?null:7, ownHandoff:admin, adminOverride:admin }
    const posts = []
    let status
    await page.route('**/prod-api/**', route => {
      const request = route.request()
      const {pathname,searchParams} = new URL(request.url())
      const reply = fields => route.fulfill({json:{code:200,...fields}})
      if (pathname.endsWith('/captchaImage')) return reply({captchaEnabled:false})
      if (pathname.endsWith('/login')) return reply({token:'fixture-token'})
      if (pathname.endsWith('/getInfo')) return reply({user:{userId:admin ? 1 : 7}, roles:[admin ? 'admin' : 'coloring_operator'],
        permissions:admin ? ['*:*:*'] : ['mes:coloring:work','badge:flow:receive']})
      if (pathname.endsWith('/getRouters')) return reply({data:[]})
      if (pathname.endsWith('/coloring-receipts')) return reply({data:{rows:posts.length ? [] : [incoming]}})
      if (pathname.endsWith('/handoffs/21/confirm')) {
        posts.push(request.postDataJSON())
        return reply({data:{}})
      }
      if (pathname.endsWith('/task-board')) {
        status = searchParams.get('status')
        const rows = posts.length ? [{...incoming,kind:'PRODUCTION',key:'job1',id:1,todo:'待分工',status:'WAIT_ASSIGN'}] : []
        return reply({data:{rows,total:rows.length,pageNum:1,pageSize:12}})
      }
      return reply({data:{}})
    })
    await login(page,'/coloring')
    const card = page.locator('.incoming-row')
    const action = card.getByRole('button',{name:admin ? '管理员代签收' : '核对签收'})
    const toggle = page.getByRole('button',{name:/新到待签收/})
    await expect(toggle).toHaveAttribute('aria-expanded','false')
    await expect(toggle).toContainText('1')
    await expect(card).toHaveCount(0)
    const toggleLabel = toggle.locator('.receipt-toggle-label')
    const collapsedPosition = await toggleLabel.boundingBox()
    await toggle.click()
    await expect(toggle).toHaveAttribute('aria-expanded','true')
    const expandedPosition = await toggleLabel.boundingBox()
    const sortHint = await toggle.getByText('最新交接在前').boundingBox()
    expect(Math.abs(expandedPosition.x-collapsedPosition.x)).toBeLessThan(1)
    expect(Math.abs(expandedPosition.y-collapsedPosition.y)).toBeLessThan(1)
    expect(sortHint.x+sortHint.width).toBeLessThanOrEqual(expandedPosition.x)
    await expect(action).toBeInViewport()
    await expect(card).toContainText('11/20')
    await expect(card).toContainText('B-21')
    expect((await card.boundingBox()).height).toBeLessThan(110)
    expect((await action.boundingBox()).height).toBeGreaterThanOrEqual(44)
    await page.setViewportSize({width:1280,height:800})
    await expect(card).toContainText('2026-11-20 10:20')
    await page.setViewportSize({width:375,height:760})
    await expect(card).toContainText(incoming.serialNo)
    await toggle.click()
    await expect(card).toHaveCount(0)
    const search = page.getByLabel('搜索工单',{exact:true})
    await search.fill('499999')
    await expect(page.getByText('查看全部待签收（1）')).toBeVisible()
    await search.fill(incoming.serialNo)
    await expect(action).toBeVisible()
    await expect(toggle).toHaveAttribute('aria-expanded','true')
    await expect(page.locator('.search-summary')).toContainText('共 1 条')
    expect(status).toBeNull()
    await expect(page.locator('.task-board .empty')).toHaveCount(0)
    await action.click()
    const dialog = page.getByRole('dialog')
    if (admin) await expect(dialog).toContainText('本人交出')
    const submit = dialog.getByRole('button',{name:admin ? '确认代签收' : '确认实收'})
    await expect(submit).toBeDisabled()
    await dialog.getByRole('spinbutton').fill('38')
    await expect(submit).toBeDisabled()
    await dialog.getByRole('spinbutton').fill('37')
    await submit.click()
    await expect(card).toHaveCount(0)
    await expect(page.locator('.task-card')).toContainText('待分工')
    expect(posts).toHaveLength(1)
    expect(posts[0].adminOverride).toBe(admin ? true : undefined)
    expect(posts[0].lines).toEqual([{handoffLineId:30,receivedQuantity:37}])
  })
}


test('同工单两条电镀交接通过滑图定位后只签收选中的明细',async({page})=>{
 await page.setViewportSize({width:390,height:844})
 const rows=[30,31].map((id,i)=>({workorderId:100,serialNo:'490012',handoffId:21+i,handoffLineId:id,quantity:37+i,sourceBatch:'B-'+id,handoffAt:'2026-11-20 10:20:00'}))
 const posts=[]
 await page.route('**/prod-api/**',route=>{
  const path=new URL(route.request().url()).pathname
  const reply=data=>route.fulfill({json:{code:200,...data}})
  if(path.endsWith('/captchaImage'))return reply({captchaEnabled:false})
  if(path.endsWith('/login'))return reply({token:'fixture-token'})
  if(path.endsWith('/getInfo'))return reply({user:{userId:1},roles:['admin'],permissions:['*:*:*']})
  if(path.endsWith('/getRouters'))return reply({data:[]})
  if(path.endsWith('/coloring-receipts'))return reply({data:{rows:rows.filter(row=>!posts.some(post=>post.lines[0].handoffLineId===row.handoffLineId))}})
  if(path.endsWith('/handoffs/22/confirm')){posts.push(route.request().postDataJSON());return reply({data:{}})}
  if(path.endsWith('/task-board'))return reply({data:{rows:[],total:0,pageNum:1,pageSize:12}})
  if(path.endsWith('/orders/100/artworks'))return reply({data:[{artworkId:8}]})
  if(path.includes('/orders/100/artworks/8/content'))return route.fulfill({contentType:'image/svg+xml',body:'<svg xmlns="http://www.w3.org/2000/svg" width="64" height="64"><circle cx="32" cy="32" r="28"/></svg>'})
  return reply({data:{}})
 })
 await login(page,'/coloring')
 await page.getByRole('button',{name:/新到待签收/}).click()
 const first=page.locator('.incoming-row').filter({hasText:'H-30'}),second=page.locator('.incoming-row').filter({hasText:'H-31'})
 await first.getByRole('button',{name:/预览图稿/}).click()
 const gallery=page.getByRole('dialog',{name:'订单图稿'})
 await expect(gallery.locator('h3')).toContainText('H-30')
 await gallery.getByRole('button',{name:'下一张'}).click()
 await expect(gallery.locator('h3')).toContainText('H-31')
 await expect(gallery.locator('.gallery-viewport img')).toBeVisible()
 await gallery.getByRole('button',{name:'关闭'}).click()
 await expect(second).toHaveAttribute('data-gallery-selected','true')
 await second.getByRole('button',{name:'核对签收'}).click()
 const dialog=page.getByRole('dialog',{name:'核对电镀交接'})
 await expect(dialog).toContainText('H-31')
 await dialog.getByRole('spinbutton').fill('38')
 await dialog.getByRole('button',{name:'确认实收'}).click()
 await expect.poll(()=>posts.length).toBe(1)
 expect(posts[0].lines).toEqual([{handoffLineId:31,receivedQuantity:38}])
 await expect(first).toBeVisible()
})
