import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { createRenderer, createSSRApp, reactive, ref, ssrContextKey } from 'vue'
import { renderToString } from 'vue/server-renderer'
import OrderDetail from '../../src/views/OrderDetail.vue'
import ExecutionOrder from '../../src/components/ExecutionOrder.vue'
import { api } from '../../src/api'

const route = reactive({ params:{ id:'11' }, query:{} })
const account = { user:{userId:7}, can:()=>true }
const staged = new Map()
const writes = []
let upload, page
vi.mock('vue-router', () => ({ useRoute:()=>route, useRouter:()=>({}) }))
vi.mock('element-plus', () => ({ ElMessage:{warning:vi.fn()}, ElMessageBox:{} }))
vi.mock('../../src/session', () => ({ useSession:()=>account }))
vi.mock('../../src/api', () => ({ api:vi.fn(), label:String }))
vi.mock('../../src/views/OrderProgress.vue', () => ({default:()=>null}))
vi.mock('../../src/image-preview', () => ({
  useImagePreview:()=>({url:ref(''), loading:ref(false), error:ref(''), open:vi.fn(), close:vi.fn()})
}))
vi.mock('../../src/artwork-store', () => ({
  stageFileBatch:async(user,scope,selections,replace)=>{
    if (replace) staged.delete(replace.key)
    for (const {file} of selections) {
      const key=crypto.randomUUID()
      staged.set(key,{user:String(user),scope,file,key,operationId:key})
    }
  },
  stagedFiles:async(user,scope)=>[...staged.values()].filter(r=>r.scope===scope && r.user===String(user)),
  removeStaged:async record=>staged.delete(record.key),
  markArtworkRejected:async(record,rejected)=>staged.set(record.key,{...record,rejected})
}))

beforeEach(()=>{
  vi.stubGlobal('window',new EventTarget())
  const storage = new Map()
  vi.stubGlobal('sessionStorage',{getItem:k=>storage.get(k), setItem:(k,v)=>storage.set(k,v), removeItem:k=>storage.delete(k)})
  route.params.id='11'
  account.user.userId=7
  staged.clear()
  writes.length=0
  upload=async()=>({data:{artworkId:1}})
  api.mockImplementation(async(path,options)=>{
    if (!options) return {data:{workorderId:Number(path.split('/').at(-1)),orderInfo:{},productionSheet:{},artworks:[],permissions:['mes:order:artwork:upload']}}
    if (path.endsWith('/artworks')) {
      const entry={path,file:options.body.get('file').name,operation:options.body.get('operationId')}
      writes.push(entry)
      return upload(entry)
    }
    writes.push({path,body:options.body})
    return {data:{version:2}}
  })
})
afterEach(()=>{
  page?.unmount()
  page=null
  vi.unstubAllGlobals()
})
const tick=()=>new Promise(resolve=>setTimeout(resolve,0))
const file=name=>new File(['synthetic'],name,{type:'image/png'})
async function openOrder(){
  let view
  const renderer=createRenderer({ insert(){}, remove(){}, createComment:()=>({}) })
  page=renderer.createApp({setup(props,ctx){view=OrderDetail.setup(props,ctx);return ()=>null}})
  page.provide(ssrContextKey,{})
  page.mount({})
  await tick()
  return view
}
it('C01 切单暂停余图，旧回包不碰新单，返回后只向原单续传剩余文件',async()=>{
  const view=await openOrder()
  const first=Promise.withResolvers()
  upload=()=>first.promise
  const selected=[file('11-a.png'),file('11-b.png')]
  const work=view.selectFiles({target:{files:selected}})
  selected.length=0
  await tick()
  expect(staged.size).toBe(2)
  const second=[...staged.values()][1]
  route.params.id='12'
  await tick()
  first.resolve({data:{artworkId:1}})
  await work
  expect(writes.map(w=>w.path)).toEqual(['/mes/orders/11/artworks'])
  expect(view.uploads.value).toEqual([])
  expect(view.order.value.workorderId).toBe(12)
  expect([...staged.values()]).toEqual([second])
  route.params.id='11'
  await tick()
  expect(writes[1]).toEqual({path:'/mes/orders/11/artworks',file:'11-b.png',operation:second.operationId})
  expect(staged.size).toBe(0)
})
it('C01 回执未知时刷新沿用原编号，切换用户不再发送剩余图',async()=>{
  let view=await openOrder()
  upload=async()=>{throw Object.assign(new Error('超时'),{uncertain:true,code:0})}
  await view.uploadPending([file('a.png'),file('b.png')])
  expect(writes).toHaveLength(1)
  expect(view.rejected.value).toEqual([])
  page.unmount()
  upload=async()=>{account.user.userId=8;return {data:{artworkId:1}}}
  view=await openOrder()
  expect(writes).toEqual([writes[0],writes[0]])
  expect([...staged.values()].map(r=>r.file.name)).toEqual(['b.png'])
})
it('C05 明确拒绝一张后继续其余图，刷新不重发坏图，可单独替换或移除',async()=>{
  let view=await openOrder()
  upload=async({file})=>{
    if (file.endsWith('.jpg')) throw Object.assign(new Error('格式不符'),{code:415})
    return {data:{artworkId:2}}
  }
  await view.uploadPending([file('bad.jpg'),file('ok.png')])
  expect(view.rejected.value[0].rejected).toBe('格式不符')
  page.unmount()
  view=await openOrder()
  expect(writes.map(w=>w.file)).toEqual(['bad.jpg','ok.png'])
  await view.uploadPending([file('correct.png')],view.rejected.value[0])
  expect(writes.map(w=>w.file)).toEqual(['bad.jpg','ok.png','correct.png'])
  expect(staged.size).toBe(0)
  await view.uploadPending([file('bad.jpg')])
  await view.removeRejected(view.rejected.value[0])
  expect(staged.size).toBe(0)
})

function review(designNo='SYN-A',version=1){
  return {workorderId:11,serialNo:'000027',execution:{state:'WAIT_ARTWORK',canEdit:true,version},
    productionSheet:{designNo},permissions:['mes:order:artwork:read'],artworks:[{artworkId:42,originalName:'B.png'}]}
}
async function renderReview(order,prepare){
  let view
  const app=createSSRApp({...ExecutionOrder,setup(props,ctx){
    view=ExecutionOrder.setup(props,ctx)
    prepare?.(view)
    return view
  }},{order})
  app.component('RouterLink',()=>null)
  return {html:await renderToString(app),view}
}
function confirm(view){
  view.inspected.value=true
  view.acknowledged.value=true
}
function mountReview(order,drafts){
  page?.unmount()
  let view
  const renderer=createRenderer({insert(){},remove(){},createComment:()=>({})})
  page=renderer.createApp({setup(_,ctx){view=ExecutionOrder.setup({order},ctx);return ()=>null}})
  page.provide(ssrContextKey,{})
  page.provide('executionReview',{drafts,saved:ref(null)})
  page.mount({})
  return view
}
it('I01 切页签或切单后只恢复本人原单的修改，换图时必须重新核对',async()=>{
  const drafts=new Map()
  const current=mountReview(review(),drafts)
  current.sheet.value.designNo='SYN-B'
  current.model.value.material='铜'
  confirm(current)
  const other=mountReview({...review('OTHER'),workorderId:12},drafts)
  expect(other.sheet.value.designNo).toBe('OTHER')
  expect(other.unsaved.value).toBe(false)
  account.user.userId=8
  expect(mountReview(review(),drafts).unsaved.value).toBe(false)
  account.user.userId=7
  const restored=mountReview({...review(),artworks:[{artworkId:78}]},drafts)
  expect(restored.sheet.value.designNo).toBe('SYN-B')
  expect(restored.model.value.material).toBe('铜')
  expect(restored.acknowledged.value).toBe(false)
  expect(restored.inspected.value).toBe(false)
  confirm(restored)
  await restored.save('bind')
  expect(writes).toHaveLength(0)
  restored.discardDraft()
  expect(mountReview(review(),drafts).unsaved.value).toBe(false)
})
it('I01 服务器版本变化时不套用旧草稿，明确放弃后重新核对',async()=>{
  const drafts=new Map()
  mountReview(review(),drafts).sheet.value.designNo='SYN-B'
  const current=mountReview(review('SYN-C',2),drafts)
  expect(current.sheet.value.designNo).toBe('SYN-C')
  confirm(current)
  expect(current.binding.value).toContain('SYN-B')
  await current.save('bind')
  await current.save('change')
  expect(writes).toHaveLength(0)
  current.discardDraft()
  expect(current.binding.value).toContain('打开本单原图')
  confirm(current)
  await current.save('bind')
  expect(writes[0].body).toMatchObject({expectedVersion:2,designNo:'SYN-C'})
})
it('I01 变更回执成功后重读不会复活旧草稿',async()=>{
  const drafts=new Map()
  mountReview(review(),drafts).sheet.value.designNo='SYN-B'
  const current=mountReview(review(),drafts)
  current.note.value='本单核实变更'
  await current.save('change')
  const refreshed=mountReview(review('SYN-B',2),drafts)
  expect(refreshed.unsaved.value).toBe(false)
  expect(refreshed.changedVersion.value).toBe(false)
  expect(drafts.size).toBe(0)
})
it('I01 核定始终显示保存图号，收起草稿不能绑定，放弃后需再次核对',async()=>{
  const {html,view}=await renderReview(review(),v=>{
    v.toggle('edit')
    v.sheet.value.designNo='SYN-B'
    v.toggle('edit')
    confirm(v)
  })
  expect(html).toContain('流水号 000027 · 图号 SYN-A')
  expect(html).toMatch(/disabled[^>]*>核定本版图稿/)
  await view.save('bind')
  expect(writes).toHaveLength(0)
  view.toggle('edit')
  expect(view.sheet.value.designNo).toBe('SYN-B')
  view.toggle('edit')
  view.discardDraft()
  expect(view.binding.value).toContain('打开本单原图')
  confirm(view)
  await view.save('bind')
  expect(writes[0].body).toMatchObject({designNo:'SYN-A',artworkId:42,expectedVersion:1})
})
it('I01 提交变更，重读本单后使用新图号和新版本',async()=>{
  const {view}=await renderReview(review())
  view.toggle('edit')
  view.sheet.value.designNo='SYN-B'
  view.note.value='变更图号'
  await view.save('change')
  expect(writes[0].body.draft.productionSheet.designNo).toBe('SYN-B')
  const saved=await renderReview(review('SYN-B',2),confirm)
  expect(saved.html).toContain('流水号 000027 · 图号 SYN-B')
  await saved.view.save('bind')
  expect(writes[1].body).toMatchObject({designNo:'SYN-B',expectedVersion:2})
})
