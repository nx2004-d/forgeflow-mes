import { expect, it } from 'vitest'
import { executionValues, serialError, executionDraft, syncExecutionField, crafts, digestArtwork } from '../../src/order-execution'

it('T01 T02 生产流水号保留前导零，新单不用旧单号或浮点数', () => {
  for (const value of ['000012','1','123456789012345678']) expect(serialError(value)).toBe('')
  for (const value of ['','0','000','1.1','-5','1234567890123456789','8e5']) expect(serialError(value)).toContain('流水号')
  expect(serialError('000012',12)).toContain('新流水号')
})

it('T04 T20 八种主工艺只发明确选择，不由名称猜测生产步骤', () => {
  expect(crafts).toEqual(['烤漆','仿珐琅','Die-struck','3D Casting','3D Enamels','Offset Print','UV','UV 3D'])
  for (const craft of crafts) {
    const values = executionValues({craft,plating:false,coloring:null,blank:undefined,print:false,sample:null,sequence:'COLOR_FIRST',material:'铜'})
    expect(values).toEqual({craft,plating:false,print:false,material:'铜'})
    const both = executionValues({craft,plating:true,coloring:true,sequence:'COLOR_FIRST'})
    expect(both.sequence).toBe(['烤漆','仿珐琅'].includes(craft) ? undefined : 'COLOR_FIRST')
  }
})

it('T05 T19 T25 切换工艺后不发送失效的厂家、开模、印刷和打样输入', () => {
  const old = {salesUserId:'54',blank:true,mouldUserId:'82',mouldCount:'2',reuse:true,plating:true,platingFactory:' 测试厂 ',
    print:true,printOperator:'示例印刷员',printMethod:'移印',printColorNote:'印白',coloring:true,colorNote:'上蓝',sample:true,
    sampleQuantity:'5',confirmation:'STAGED',version:3,canApprove:true,artworkId:8,history:[{}]}
  expect(executionValues(old,true)).toEqual({salesUserId:54,blank:true,mouldUserId:82,mouldCount:2,reuse:true,plating:true,
    platingFactory:'测试厂',print:true,printOperator:'示例印刷员',printMethod:'移印',printColorNote:'印白',coloring:true,
    colorNote:'上蓝',sample:true,sampleQuantity:5,confirmation:'STAGED'})
  expect(executionValues(old).reuse).toBeUndefined()
  expect(executionValues({...old,blank:false,plating:false,print:false,coloring:false,sample:false},true)).toEqual({
    salesUserId:54,blank:false,plating:false,print:false,coloring:false,sample:false})
})

it('T03 修改工艺和材料时保留原单说明，避免混入已退出的立体工艺确认',()=>{
  const sheet={processRequirements:'烤漆 保留文字',materialDescription:'铁'}
  syncExecutionField(sheet,'craft','UV 3D')
  syncExecutionField(sheet,'material','锌合金')
  expect(sheet).toEqual({processRequirements:'UV 3D 保留文字',materialDescription:'锌合金'})
  syncExecutionField(sheet,'craft','UV')
  expect(sheet.processRequirements).toBe('UV 保留文字')
  expect(executionValues({craft:'UV',artwork3d:true})).toEqual({craft:'UV'})
  expect(executionValues({craft:'UV 3D',artwork3d:true})).toEqual({craft:'UV 3D',artwork3d:true})
})

it('T03 版本变更只发本单内容，原稿摘要按本次选中原图计算', async () => {
  const sha = await digestArtwork(new Blob(['abc']))
  expect(sha).toBe('ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad')
  const data = executionDraft({productionSheet:{designNo:'DWG'},execution:{print:false,phase:'BULK'},artworkId:42})
  expect(data).toEqual({productionSheet:{designNo:'DWG'},execution:{print:false},artworkId:42})
})
