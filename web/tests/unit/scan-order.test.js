import { expect,it } from 'vitest'
import { orderNoFromQr } from '../../src/mould-intake'
import { PNG } from 'pngjs'
import QRCode from 'qrcode'
import jsQR from 'jsqr'
import { framePayload,stableScan } from '../../src/scan-frame'
import { exactLot,coloringScanMatch,scanTarget,scanSummary } from '../../src/scan-order'

async function image(...values) {
  const frame=new PNG({width:780,height:400})
  frame.data.fill(255)
  for(const [i,value] of values.entries()){
    const qr=PNG.sync.read(await QRCode.toBuffer(value,{width:190}))
    PNG.bitblt(qr,frame,0,0,190,190,i?540:295,105)
  }
  return ()=>framePayload(new Uint8ClampedArray(frame.data),frame.width,frame.height,jsQR)
}
it('checks the centre and the remaining pixels for other or duplicate labels',async()=>{
  expect((await image('WO-57'))()).toBe('WO-57')
  expect(await image('WO-57','WO-58')).toThrow(/多个二维码/)
  expect(await image('WO-57','WO-57')).toThrow(/多个二维码/)
})
it('never selects a centre label when the remaining labels form a row, column or grid',async()=>{
  for(const [count,columns] of [[3,1],[3,2],[3,3],[5,1],[5,5]]){
    const frame=new PNG({width:216*columns,height:216*Math.ceil(count/columns)})
    frame.data.fill(255)
    for(let i=0;i<count;i++){
      const qr=PNG.sync.read(await QRCode.toBuffer('WO-'+(120+i),{width:198}))
      PNG.bitblt(qr,frame,0,0,qr.width,qr.height,i%columns*216+9,Math.floor(i/columns)*216+9)
    }
    expect(()=>framePayload(new Uint8ClampedArray(frame.data),frame.width,frame.height,jsQR)).toThrow(/多个二维码/)
  }
},15000)
it('needs two consistent live reads and rejects a switch',()=>{
  const scan=stableScan()
  expect(scan('WO-57')).toBe('')
  expect(scan('')).toBe('')
  expect(()=>scan('WO-58')).toThrow(/不一致/)
  const retry=stableScan()
  expect(retry('WO-58')).toBe('')
  expect(retry('WO-58')).toBe('WO-58')
})
it('distinguishes serials and numeric legacy codes and rejects conflicting query keys',()=>{
  expect(orderNoFromQr('/scan/upload?orderNo=WO-1&code=WO-2')).toBe('')
  expect(orderNoFromQr('/scan/upload?orderNo=WO-1&SerialNo=1')).toBe('')
  expect(scanTarget('00123')).toEqual({serialNo:'00123'})
  expect(scanTarget('/scan/upload?orderNo=00123')).toEqual({orderNo:'00123'})
  for(const value of ['000','https://test.invalid?orderNo=7','/scan/upload?serialNo=9&orderNo=9','/scan/upload?orderNo=7&orderNo=7',
    '/scan/upload?orderNo=7#serialNo=7','/scan/upload?orderNo=7&code=2','/scan/upload?serialNo=NaN']) expect(scanTarget(value)).toBeNull()
})
it('does not accept partial or mismatched orders and task boards',()=>{
  const row={workorderId:11,serialNo:'123',orderNo:'WO-1'}
  expect(exactLot([row],{serialNo:'00123'})).toBe(row)
  expect(()=>exactLot([row],{orderNo:'WO-2'})).toThrow(/不一致/)
  expect(()=>exactLot([row,row],{serialNo:'123'})).toThrow(/多个结果/)
  expect(()=>exactLot([{...row,serialNo:9007199254740992}],{serialNo:'9007199254740992'})).toThrow()
  expect(()=>coloringScanMatch({rows:[{...row,payload:'WO-2'}],total:1},{serialNo:'123'})).toThrow(/不一致/)
  expect(coloringScanMatch({rows:[{...row,orderNo:'WO-10'},row],total:2},{orderNo:'WO-1'})).toBe(row)
  expect(()=>coloringScanMatch({rows:[row],total:2},{orderNo:'WO-1'})).toThrow()
  expect(()=>coloringScanMatch({rows:[row,row],total:2},{orderNo:'WO-1'})).toThrow()
})
it('omits restricted rows and never suggests an action after closure',()=>{
  const lots=[{lotId:31,canRead:false,quantity:7,actions:['RECEIVE']}]
  expect(scanSummary({lots,reason:'等待前序交接'})).toEqual({next:'',batches:[],reason:expect.stringContaining('未到本工序')})
  expect(scanSummary({flowStatus:'CLOSED',actions:['CLAIM']})).toMatchObject({next:'',reason:expect.stringContaining('已处理')})
})
