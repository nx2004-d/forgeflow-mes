import { expect } from '@playwright/test'

export const sample = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=', 'base64')
export async function mockPhoto(page,id,title,purpose,version,failFirst = false) {
  const url = '/mes/shipping/orders/'+id+'/photos'
  const operations = []
  await page.route('**/prod-api'+url, route => {
    const bytes = route.request().postDataBuffer()
    expect(bytes.includes(sample)).toBe(true)
    const body = bytes.toString('latin1')
    expect(body).toContain('name="purpose"\r\n\r\n'+purpose)
    expect(body).toContain('name="expectedVersion"\r\n\r\n'+version)
    const operation = body.match(/name="operationId"\r\n\r\n([a-f0-9-]{36})/i)?.[1]
    expect(operation).toBeTruthy()
    operations.push(operation)
    if (failFirst && operations.length === 1) return route.abort('connectionreset')
    return route.fulfill({json:{code:200,data:{photoId:61,contentUrl:url+'/61'}}})
  })
  await page.route('**/prod-api'+url+'/61', route => route.fulfill({contentType:'image/png',body:sample}))
  await page.getByLabel('选择'+title).setInputFiles({name:'sample.png',mimeType:'image/png',buffer:sample})
  await page.getByRole('button',{name:'上传'+title,exact:true}).click()
  if (failFirst) {
    await page.getByRole('button',{name:'重试原照片上传'}).click()
    expect(operations[1]).toBe(operations[0])
  }
  await expect(page.getByRole('button',{ name:'查看'+title+'原图' })).toBeVisible()
}
export async function shipmentData(page, id, quantity) {
  await page.getByLabel('运单号',{ exact:true }).fill('TEST-123')
  await page.getByLabel('实发件数').fill(String(quantity))
  await page.getByLabel('收件人').fill('合成收件人')
  await page.getByLabel('收件地址').fill('合成测试地址')
  await mockPhoto(page,id,'发货照片','SHIPMENT',8)
}
