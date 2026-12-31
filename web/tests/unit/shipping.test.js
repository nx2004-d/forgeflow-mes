import { it, expect } from 'vitest'
import { actionSpecs, label } from '../../src/api'
import { shipmentIssue, customerStatus, finalPhotoRequired, initialShippedQuantity } from '../../src/shipping'

const order = { quantity:1000, version:5, canShip:true, qualifiedQuantity:1020, boxedQuantity:1000,
  artworks:[{ artworkId:12 }] }
const draft = { artworkId:12, carrier:'UPS', trackingNo:'T123', shippedQuantity:1000,
  recipient:'合成收件人', address:'测试地址', photoId:61 }

it('仅在终检足量、装箱与订购一致且允许发货时带入实发件数，留厂备用不计入', () => {
  expect(initialShippedQuantity(order)).toBe(1000)
  for (const patch of [
    { canShip:false }, { stageStatus:'BLOCKED' }, { version:undefined },
    { boxedQuantity:980 }, { boxedQuantity:1020 }, { boxedQuantity:null },
    { qualifiedQuantity:999 }, { qualifiedQuantity:null }, { qualifiedQuantity:1000.5 },
    { quantity:0, boxedQuantity:0 }
  ]) expect(initialShippedQuantity({ ...order, ...patch })).toBe('')
})
it('T30 每项缺失单独阻止发货，付款、重量和费用并非条件', () => {
  expect(shipmentIssue(order, draft)).toBe('')
  for (const [key, name] of Object.entries({ artworkId:'图稿',carrier:'快递公司',trackingNo:'运单号',
    shippedQuantity:'实发',recipient:'收件人',address:'地址',photoId:'发货照片' })) {
    expect(shipmentIssue(order, { ...draft, [key]:' ' })).toContain(name)
  }
})
it('T31 只发有效订购量，足数、装箱和终检缺一不可', () => {
  for (const shippedQuantity of [980,1020,1000.5,0,'']) expect(shipmentIssue(order,{ ...draft, shippedQuantity })).toContain('实发')
  for (const key of ['qualifiedQuantity','boxedQuantity']) {
    expect(shipmentIssue({ ...order,[key]:980 },draft)).toContain('20')
    expect(shipmentIssue({ ...order,[key]:null },draft)).toBeTruthy()
  }
  expect(shipmentIssue({ ...order,canShip:false,blockedReason:'请由包装员确认本箱' },draft)).toContain('包装员')
  expect(shipmentIssue({ ...order,boxedQuantity:1020 },draft)).toContain('装箱多出 20')
  expect(shipmentIssue({ ...order,version:undefined },draft)).toBeTruthy()
  expect(shipmentIssue({ ...order,artworks:[{artworkId:23}] },draft)).toContain('图稿')
})
it('T32 T38 旧关单不代填客户确认，车间无通用关单动作', () => {
  expect(actionSpecs.CLOSE).toBeUndefined()
  expect(label('SHIPPED')).toContain('待客户确认')
  expect(customerStatus('LEGACY')).toContain('历史')
  expect(customerStatus()).not.toContain('已确认')
  expect(customerStatus('AFTER_SALES')).toContain('售后')
})
it('T28 最后一次放行才需要成品照片，部分返工在复检时核验', () => {
  const current = { remainingExpected:50, remainingInitial:50 }
  expect(finalPhotoRequired(current,{actual:50,expected:50,photoPass:true,quantityPass:true})).toBe(true)
  expect(finalPhotoRequired(current,{actual:50,expected:50,photoPass:false,quantityPass:true,rejected:3})).toBe(false)
  expect(finalPhotoRequired(current,{actual:20,expected:20,photoPass:true,quantityPass:true})).toBe(false)
  expect(finalPhotoRequired({ remainingExpected:3,remainingInitial:0 },{readyToRelease:3})).toBe(true)
  expect(finalPhotoRequired({ remainingExpected:3,remainingInitial:0 },{readyToRelease:2})).toBe(false)
})
