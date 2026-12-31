import { describe,it,expect,vi } from 'vitest'
import { createClient,ApiError } from '../../src/api'
import { businessColumns,headerRows,sheetFields,changedFields,financeFields,displayedDate } from '../../src/order-model'
import { operationJournal } from '../../src/operations'
describe('order form and data contracts',()=>{
 it('omits retired fields and preserves the 20-column header including three paper-only slots',()=>{
  expect(businessColumns).toHaveLength(27)
  expect(businessColumns.map(column=>column[0])).not.toContain('businessProcessNote')
  for(const row of headerRows)expect(row.reduce((sum,[, ,a,b])=>sum+a+b,0)).toBe(20)
  const handwriting=headerRows.flat().filter(([,key])=>key===null).map(([label])=>label)
  expect(handwriting).toEqual(['首检','电镀','审单'])
  expect(sheetFields.filter(([key])=>key==='platingRequirements')).toHaveLength(1)
 })
 it('keeps zero distinct from clearing a value and omits unchanged finance fields',()=>{
  expect(changedFields({amount:'12.00',paidAmount:'0',unitPrice:'1.2500'},{amount:'',paidAmount:'0',unitPrice:'1.2500'},financeFields)).toEqual({amount:null})
  expect(displayedDate('2026-10-28')).toBe('2026\n10-28')
 })
 it('sends multipart without inventing a JSON content type while keeping Bearer authorization',async()=>{
  const transport=vi.fn(async()=>new Response('{"code":200,"data":{"artworkId":1}}'))
  const client=createClient({base:'/api',token:()=> 'test-token',transport}),form=new FormData();form.append('operationId','test-uuid');form.append('file',new Blob(['image'],{type:'image/png'}),'synthetic.png')
  await client('/mes/orders/1/artworks',{method:'POST',body:form})
  expect(transport.mock.calls[0][1].body).toBe(form);expect(transport.mock.calls[0][1].headers['Content-Type']).toBeUndefined();expect(transport.mock.calls[0][1].headers.Authorization).toBe('Bearer test-token')
 })
 it('downloads private binary content but still recognizes a JSON session-expired response',async()=>{
  const expired=vi.fn(),responses=[new Response(new Uint8Array([1,2,3]),{headers:{'Content-Type':'image/png'}}),new Response('{"code":401}',{headers:{'Content-Type':'application/json'}})]
  const client=createClient({base:'/api',token:()=>'',expired,transport:async()=>responses.shift()})
  expect((await client('/content',{responseType:'blob'})).size).toBe(3)
  await expect(client('/content',{responseType:'blob'})).rejects.toMatchObject({code:401});expect(expired).toHaveBeenCalledOnce()
 })
 it('retains the PATCH method and exact version/data across ambiguous failures',async()=>{
  const m=new Map(),storage={getItem:k=>m.get(k)||null,setItem:(k,v)=>m.set(k,v),removeItem:k=>m.delete(k)},journal=operationJournal(storage,1,'data:1',()=> 'stable-uuid')
  journal.prepare('/mes/orders/1',{expectedDataVersion:7,productionSheet:{designNo:'A'}},false,'PATCH')
  await expect(journal.send(async()=>{throw new ApiError('timeout',0,true)})).rejects.toThrow()
  const client=vi.fn(async()=>({code:200}));await journal.send(client)
  expect(client.mock.calls[0][1]).toMatchObject({method:'PATCH',body:{expectedDataVersion:7,productionSheet:{designNo:'A'},operationId:'stable-uuid'}})
 })
})

import { printPages } from '../../src/print-layout'
describe('portrait continuation layout',()=>{
 it('keeps ordinary fields in place and all artworks ready for measured pagination',()=>{const pages=printPages({productionSheet:{productName:'徽章',productionInstructions:'确认后生产'}},[{artworkId:1},{artworkId:2}]);expect(pages).toHaveLength(1);expect(pages[0].model.productName).toBe('徽章');expect(pages[0].images).toHaveLength(2)})
 it('preserves oversized fields and instructions on explicit continuation pages instead of shrinking or clipping',()=>{const material='材料要求'.repeat(90),instructions='生产说明'.repeat(500),pages=printPages({productionSheet:{materialDescription:material,productionInstructions:instructions}},[{artworkId:1}]);expect(pages.length).toBeGreaterThan(2);const text=pages.filter(p=>p.notesOnly).map(p=>p.model.productionInstructions).join('').replace(/\n/g,'');expect(text).toContain(material);expect(text).toContain(instructions);expect(pages.at(-1).model.materialDescription).toBe('见续页')})
})
