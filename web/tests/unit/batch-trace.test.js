import { describe,expect,it } from 'vitest'
import { batchTrace } from '../../src/batch-trace'

const stage={stageId:8,attemptNo:2}
const data={
  stages:[{...stage,step:3}],dispatches:[{...stage,dispatchLineId:'1',batchKey:'A',quantity:40},
    {...stage,dispatchLineId:'2',batchKey:'A',quantity:60},{...stage,attemptNo:1,dispatchLineId:'3',quantity:100}],
  returns:[{dispatchLineId:'1',returnLineId:'a',quantity:40,replate:0},
    {dispatchLineId:'1',returnLineId:'b',sourceReturnLineId:'a',quantity:5,replate:true}],
  platingInspections:[{returnLineId:'a',inspectionId:'11',qualified:35},{returnLineId:'b',inspectionId:'12',qualified:5}],
  receipts:[{returnLineId:'a',inspectionId:'11',quantity:35,received:35,receivedAt:'08:00'},
    {returnLineId:'b',inspectionId:'12',quantity:5,received:5,receivedAt:'09:00'}],
  packaging:[{...stage,quantity:60,approved:1},{...stage,quantity:40,approved:true,releaseKind:'RECHECK'},
    {...stage,quantity:40,approved:0},{...stage,attemptNo:1,quantity:40,approved:true}],
  shipped:[{...stage,quantity:99}]
}
describe('分批核对',()=>{
  it('T28 新发货凭证与留厂数核对，历史差异不补造备用',()=>{
    const issued={...stage,quantity:99,recordedQuantity:99,spareQuantity:1}
    expect(batchTrace({...data,shipped:[issued]})).toMatchObject({shipped:99,spare:1,difference:0})
    expect(batchTrace(data)).toMatchObject({spare:null,difference:-1})
    expect(batchTrace({...data,shipped:[{...issued,recordedQuantity:null}]})).toMatchObject({spare:null,difference:-1})
  })
  it('同名送出行按真实关联区分，返镀不重复累计，历史轮次与未通过包装不计入',()=>{
    const trace=batchTrace(data)
    expect(trace.batches).toHaveLength(2)
    expect(trace.batches[0]).toMatchObject({first:40,reworked:5,received:40,mismatch:false})
    expect(trace.batches[1]).toMatchObject({first:null,received:null,lines:[]})
    expect(trace).toMatchObject({packed:100,shipped:99,difference:-1})
  })
  it('派单未签、不一致与未知数量分别提示，不以计划数量填补',()=>{
    const trace=batchTrace({...data,receipts:[{...data.receipts[0],received:34},{...data.receipts[1],receivedAt:null}],
      packaging:[{...stage,approved:true,quantity:null}]})
    expect(trace.batches[0]).toMatchObject({pending:1,received:34,mismatch:true})
    expect(trace).toMatchObject({packed:null,difference:null})
  })
  it('不展示无权限、旧接口无关联、已调整工序的推算批次',()=>{
    expect(batchTrace({stages:[]})).toBeNull()
    expect(batchTrace({stages:data.stages,dispatches:[stage]})).toBeNull()
    expect(batchTrace({...data,stages:[{...stage,step:0}]})).toBeNull()
  })
  it('回厂与品检编号不匹配时不得计作签收',()=>{
    const trace=batchTrace({...data,receipts:[{...data.receipts[1],returnLineId:'a'}]})
    expect(trace.batches[0].received).toBeNull()
  })
})
