import { describe, expect, it } from 'vitest'
import { packagingRejected, resumeInspection } from '../../src/packaging-inspection'

describe('包装原批次', () => {
  const order = { workorderId:8, stageId:20, attemptNo:2 }
  const check = { id:22, orderId:8, stageId:20, attemptNo:2, batchKey:'ALL50', quantity:50, rejected:3,
    source:{ expected:50, quantityPass:true, reason:'包装破损' } }

  it('部分不良按实点数判定，整批退回按实点数全退', () => {
    expect(packagingRejected({ photoPass:false, rejected:'3' }, 50)).toBe(3)
    expect(packagingRejected({ photoPass:false, whole:true }, 48)).toBe(48)
    expect(packagingRejected({ photoPass:true, rejected:12 }, 50)).toBe(0)
    for (const rejected of ['', 0, -1, 2.5, 51])
      expect(() => packagingRejected({ photoPass:false, rejected }, 50)).toThrow('不良件数')
  })

  it('续交沿用原批次和数量，缺原表时保留空值供人工核对', () => {
    expect(resumeInspection(order, check)).toMatchObject({
      batchNo:'ALL50', expected:50, photoPass:false, quantityPass:true, rejected:3, whole:false,
      reason:'包装破损', resume:{ id:22, actual:50, rejected:3, missing:false }
    })
    expect(resumeInspection(order, { ...check, source:{} })).toMatchObject({
      expected:'', quantityPass:null, resume:{ missing:true }
    })
    expect(resumeInspection(order, { ...check, rejected:50, source:{ expected:55, quantityPass:false } }))
      .toMatchObject({ expected:55, variance:'shortage', difference:5, whole:true })
  })

  it('不同订单、工序、轮次或不良数量不合法时不回填', () => {
    for (const changed of [{ orderId:9 }, { stageId:22 }, { attemptNo:1 }, { rejected:0 }, { rejected:51 }])
      expect(() => resumeInspection(order, { ...check, ...changed })).toThrow('刷新核对')
  })

  it('只给实检、数量判定和批次一致的旧请求补齐续交编号', () => {
    const pending = { batchNo:'ALL50', attemptNo:2, expected:50, actual:50, rejected:3,
      photoPass:false, quantityPass:true, reason:'原请求备注' }
    expect(resumeInspection(order,check,pending)).toMatchObject({
      reason:'原请求备注',pending:{ ...pending, resumeCheckId:22 }
    })
    expect(pending.resumeCheckId).toBeUndefined()
    for (const changed of [{batchNo:'B'}, {attemptNo:1}, {resumeCheckId:25}, {actual:52}, {expected:53},
      {rejected:4}, {photoPass:true}, {quantityPass:false}])
      expect(()=>resumeInspection(order,check,{...pending,...changed})).toThrow('本机待确认')
  })
})
