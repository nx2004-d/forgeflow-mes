import {describe,it,expect} from 'vitest'
import {recognitionPatch,boundedCrop,cropSelectionFingerprint,dimensionUnitWarnings} from '../../src/order-image-recognition'

it('fills a recognized date over the default while preserving a manually entered date',()=>{
 const sheet={orderDate:'2026-11-18'}, result={fields:{orderDate:'2026-11-17'},review:[{field:'orderDate',status:'recognized'}]}
 expect(recognitionPatch(sheet,result,{orderDate:'default'})).toEqual({orderDate:'2026-11-17'})
 expect(recognitionPatch(sheet,result,{orderDate:'manual'})).toEqual({})
 expect(recognitionPatch(sheet,{...result,review:[{field:'orderDate',status:'uncertain'}]},{orderDate:'default'})).toEqual({})
})
describe('order-image review preserves employee decisions and source geometry',()=>{
 it('preserves entered zero, default dates and employee values, excludes uncertain quantity',()=>{
  const patch=recognitionPatch({productName:'员工产品',quantity:'0',orderDate:'2026-11-16'},{fields:{productName:'图片产品',quantity:'150',orderDate:'2026-10-30',sizeDescription:'25mm',materialDescription:'锌合金'},review:[{field:'quantity',rawValue:'150+',status:'uncertain'}]})
  expect(patch).toEqual({sizeDescription:'25mm',materialDescription:'锌合金'})
  expect(recognitionPatch({}, {fields:{quantity:'50+'}})).toEqual({})
 })
 it('uses an explicit image date only over a default, preserving manual dates',()=>{
  const result={fields:{orderDate:'2026-10-30'},review:[{field:'orderDate',status:'recognized'}]}
  expect(recognitionPatch({orderDate:'2026-11-18'},result,{orderDate:'default'})).toEqual({orderDate:'2026-10-30'})
  expect(recognitionPatch({orderDate:'2026-11-18'},result,{orderDate:'manual'})).toEqual({})
  expect(recognitionPatch({orderDate:'2026-11-18'},{...result,review:[{field:'orderDate',status:'uncertain'}]},{orderDate:'default'})).toEqual({})
 })
 it('clamps pixel bounds while retaining partial edge pixels',()=>{
  expect(boundedCrop({x:-3.4,y:8.2,width:30,height:40},{width:20,height:30})).toEqual({x:0,y:8,width:20,height:22})
 })
 it('changes adoption identity when order, selection or range changes',()=>{
  const regions=[{id:'front',x:10,y:20,width:30,height:40,label:'正面'},{id:'back',x:50,y:20,width:30,height:40,label:'背面'}]
  const first=cropSelectionFingerprint('source',regions)
  expect(cropSelectionFingerprint('source',[...regions].reverse())).not.toBe(first)
  expect(cropSelectionFingerprint('source',regions.map((r,i)=>i?{...r,selected:false}:r))).not.toBe(first)
  expect(cropSelectionFingerprint('source',regions.map((r,i)=>i?r:{...r,width:31}))).not.toBe(first)
 })
 it('keeps the explicitly recognized unit with a numeric size and thickness',()=>{
  expect(recognitionPatch({}, {fields:{sizeDescription:'5',thicknessDescription:'3.0'},review:[{field:'sizeDescription',status:'recognized',unit:'英寸'},{field:'thicknessDescription',status:'recognized',unit:'mm'}]})).toEqual({sizeDescription:'5 英寸',thicknessDescription:'3.0 mm'})
 })
 it('preserves dimensional text that already contains units without appending them twice',()=>{
  expect(recognitionPatch({}, {fields:{sizeDescription:'25mm × 40mm',thicknessDescription:'小件1.5mm，大件2.0mm'},review:[{field:'sizeDescription',status:'recognized',unit:'mm'},{field:'thicknessDescription',status:'recognized',unit:'mm'}]})).toEqual({sizeDescription:'25mm × 40mm',thicknessDescription:'小件1.5mm，大件2.0mm'})
 })
 it('does not change employee dimensional values even when the picture has an explicit unit',()=>{
  expect(recognitionPatch({sizeDescription:'员工确认25 mm',thicknessDescription:'员工确认2 mm'}, {fields:{sizeDescription:'5',thicknessDescription:'3.0'},review:[{field:'sizeDescription',status:'recognized',unit:'英寸'},{field:'thicknessDescription',status:'recognized',unit:'mm'}]})).toEqual({})
 })
 it('leaves numeric dimensions unfilled when their unit is missing or ambiguous',()=>{
  const result={fields:{sizeDescription:'5',thicknessDescription:'3.0'},review:[{field:'sizeDescription',status:'recognized',value:'5',rawValue:'5',unit:null},{field:'thicknessDescription',status:'recognized',value:'3.0',rawValue:'3.0',unit:'mm?'}]}
  expect(recognitionPatch({},result)).toEqual({});expect(dimensionUnitWarnings(result)).toHaveLength(2)
  expect(result.review[1].rawValue).toBe('3.0')
 })
})
