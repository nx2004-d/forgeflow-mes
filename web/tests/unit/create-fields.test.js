import {describe,it,expect} from 'vitest'
import {creationFields,creationSheet,legacyDraftExtras} from '../../src/create-sheet-fields'
describe('original production sheet creation fields',()=>{
 it('includes exactly the 16 original fields and description',()=>{expect(creationFields.map(x=>x[1])).toEqual(['图号','数量','客户','下单','交期','产品','类型','工艺','背面','抛光','电镀','配件','包装','尺寸','材料','厚度','说明'])})
 it('preserves current customer mapping while excluding legacy extras from new requests',()=>{const v=creationSheet({clientCode:'C-1',clientName:'old customer',deliveryNote:'old note',platingRequirements:'镍',designNo:'A-1'});expect(v.clientCode).toBe('C-1');expect(v.platingRequirements).toBe('镍');expect(v.designNo).toBe('A-1');expect(v).not.toHaveProperty('clientName');expect(v).not.toHaveProperty('deliveryNote');expect(Object.keys(v)).toHaveLength(17)})
 it('retains separate old draft and in-flight values for backup',()=>{expect(legacyDraftExtras({clientName:'A',deliveryNote:'B'},{clientName:'C'})).toEqual({draft:{clientName:'A',deliveryNote:'B'},pending:{clientName:'C'}});expect(legacyDraftExtras({clientName:null},{})).toBeNull()})
})
