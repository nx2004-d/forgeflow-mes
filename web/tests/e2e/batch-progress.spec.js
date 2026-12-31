import {test,expect} from '@playwright/test'
import {PNG} from 'pngjs'
import {backend,login} from './fixtures'
test.skip(process.env.VITE_ENABLE_BATCH_PROGRESS==='false','批量报工需启用 VITE_ENABLE_BATCH_PROGRESS')
const file={name:'BW-01.png',mimeType:'image/png',buffer:Buffer.from('synthetic evidence only')}
const candidate=(id=100,version=0)=>({workorderId:id,serialNo:String(100001+id-100),designNo:'BW-01',currentStageId:id===100?1:11,attemptNo:1,version,eligible:true})
const item=(id=1,decision='AUTO_READY',candidates=[candidate()])=>({itemId:id,originalFilename:'BW-01.png',designNo:'BW-01',hasFullArtwork:true,decision,candidates})
const receipt=(body)=>({status:'SUCCESS',operationId:body.operationId,workorderId:body.workorderId,serialNo:'100001',designNo:'BW-01',stageId:body.stageId,attemptNo:body.attemptNo,version:body.expectedVersion+2,receivedAt:'2026-11-16 10:00:00',completedAt:'2026-11-16 10:00:01',nextStageId:2,nextStageName:'模具照片',nextAttemptNo:1,nextEligible:true,progressApplied:true})
async function open(page,kind='BW') {await login(page,'/orders');await page.getByRole('button',{name:kind==='BW'?'黑白稿批量报工':'模具照片报工',exact:true}).click()}

test('T19 旧批量报工收到新版订单的自动匹配建议时禁止自动提交',async({page})=>{
 await backend(page)
 let completions=0
 const modern = {...candidate(),templateVersion:'explicit-v1'}
 await page.route('**/prod-api/mes/batch-progress/uploads',route=>route.fulfill({json:{code:200,data:{uploadId:1,items:[item(1,'AUTO_READY',[modern])]}}}))
 await page.route('**/prod-api/mes/batch-progress/items/*/complete',route=>{completions++;return route.fulfill({json:{code:409}})})
 await open(page)
 await page.getByLabel('批量工序文件',{exact:true}).setInputFiles(file)
 await expect(page.getByText(/新版订单请在专用工作台/).first()).toBeVisible()
 expect(completions).toBe(0)
})

test('confirmed image annotation displays its scope and rationale without reporting',async({page})=>{
 await backend(page);let completions=0
 await page.route('**/prod-api/mes/batch-progress/uploads',route=>route.fulfill({json:{code:200,data:{uploadId:1,recognitionMetadata:{confirmedAnnotations:[{serialNo:'620585',labelScope:'ORDER_CANDIDATE',rationale:'核对顶部光线和颜色'}]},items:[item(1,'CONFIRM',[])]}}}))
 await page.route('**/prod-api/mes/batch-progress/items/*/complete',route=>{completions++;return route.fulfill({json:{code:500}})})
 await open(page);await page.getByLabel('批量工序文件',{exact:true}).setInputFiles(file)
 await expect(page.getByText('此原图的人工确认记录')).toBeVisible();await expect(page.getByText(/620585.*核对顶部光线和颜色/)).toBeVisible();expect(completions).toBe(0)
})

test('knowledge excerpts require separate consent and results remain manual',async({page})=>{
 await backend(page);let request='',completions=0
 await page.route('**/prod-api/mes/batch-progress/uploads',route=>{request=route.request().postDataBuffer().toString();return route.fulfill({json:{code:200,data:{uploadId:1,analysisState:'READY',recognitionMetadata:{knowledgeReview:{status:'REVIEWED',citations:[{source:'培训资料',location:'第 1 段',excerpt:'模具'}],suggestion:{candidates:[]}}},items:[item(1,'CONFIRM',[])]}}})})
 await page.route('**/prod-api/mes/batch-progress/items/*/complete',route=>{completions++;return route.fulfill({json:{code:500,msg:'must not report'}})})
 await open(page,'MOULD');const knowledge=page.getByLabel(/我同意识别不确定时/);await expect(knowledge).toBeDisabled()
 await page.getByRole('checkbox',{name:/我确认已获授权/}).check();await knowledge.check()
 await page.getByLabel('批量工序文件',{exact:true}).setInputFiles(file)
 await expect(page.getByText('知识辅助复核（需人工确认）')).toBeVisible();expect(request).toContain('name="knowledgeConsent"');expect(completions).toBe(0)
})

test('unique evidence completes only its captured stage; next requires employee selection and only receives',async({page})=>{
 await backend(page);const complete=[],next=[]
 await page.route('**/prod-api/mes/batch-progress/uploads',route=>route.fulfill({json:{code:200,data:{uploadId:1,items:[item(),{...item(2,'CONFIRM',[candidate(101,5),candidate(102,5)]),designNo:'DUP-02'},item(3,'NOT_FOUND',[])]}}}))
 await page.route('**/prod-api/mes/batch-progress/items/*/complete',route=>{const body=route.request().postDataJSON();complete.push(body);return route.fulfill({json:{code:200,data:receipt(body)}})})
 await page.route('**/prod-api/mes/batch-progress/items/*/next',route=>{const body=route.request().postDataJSON();next.push(body);return route.fulfill({json:{code:200,data:{status:'SUCCESS',...body,stageId:body.nextStageId,version:body.expectedVersion+1,stageStatus:'IN_PROGRESS',receivedAt:'2026-11-16 10:01:00',progressApplied:true}}})})
 await open(page)
 await page.getByLabel('批量工序文件',{exact:true}).setInputFiles(file)
 await expect(page.getByText('流水号 100001 · 已完成本工序',{exact:true})).toBeVisible()
 expect(complete).toHaveLength(1);expect(complete[0]).toMatchObject({workorderId:100,stageId:1,attemptNo:1,expectedVersion:0,manualConfirmed:false});expect(next).toHaveLength(0)
 await page.getByLabel('下一工序',{exact:true}).selectOption('2')
 await page.getByRole('button',{name:'确认接收下一工序',exact:true}).click()
 await expect(page.getByText(/未自动完工/)).toBeVisible()
 expect(next).toHaveLength(1);expect(next[0]).toMatchObject({workorderId:100,nextStageId:2,attemptNo:1,expectedVersion:2})
 const ambiguous=page.locator('.batch-item').filter({hasText:'DUP-02'})
 await ambiguous.getByLabel('候选订单流水号',{exact:true}).selectOption('101')
 await ambiguous.getByRole('button',{name:'确认此流水号并报工',exact:true}).click()
 await expect.poll(()=>complete.length).toBe(2);expect(complete[1]).toMatchObject({workorderId:101,stageId:11,attemptNo:1,expectedVersion:5,manualConfirmed:true})
})

test('lost completion response restores the original server receipt after reload without repeating a write',async({page})=>{
 await backend(page);let completeCount=0,known
 await page.route('**/prod-api/mes/batch-progress/uploads',route=>route.fulfill({json:{code:200,data:{uploadId:1,items:[item()]}}}))
 await page.route('**/prod-api/mes/batch-progress/uploads/1',route=>route.fulfill({json:{code:200,data:{uploadId:1,items:[item(1,'STATE_MISMATCH',[])]}}}))
 await page.route('**/prod-api/mes/batch-progress/items/1/complete',route=>{completeCount++;known=receipt(route.request().postDataJSON());return route.abort('connectionreset')})
 await page.route('**/prod-api/mes/batch-progress/operations/*',route=>route.fulfill({json:{code:200,data:known}}))
 await open(page);await page.getByLabel('批量工序文件',{exact:true}).setInputFiles(file)
 await expect(page.getByRole('button',{name:'重试原报工请求',exact:true})).toBeVisible()
 await page.reload();await page.getByRole('button',{name:'黑白稿批量报工',exact:true}).click()
 await expect(page.getByText('流水号 100001 · 已完成本工序',{exact:true})).toBeVisible()
 expect(completeCount).toBe(1)
})

test('version conflict requires explicit refresh and confirmation, never automatic fresh-version retry',async({page})=>{
 await backend(page);const writes=[]
 await page.route('**/prod-api/mes/batch-progress/uploads',route=>route.fulfill({json:{code:200,data:{uploadId:1,items:[item()]}}}))
 await page.route('**/prod-api/mes/batch-progress/uploads/1',route=>route.fulfill({json:{code:200,data:{uploadId:1,items:[item(1,'AUTO_READY',[candidate(100,1)])]}}}))
 await page.route('**/prod-api/mes/batch-progress/items/1/complete',route=>{const body=route.request().postDataJSON();writes.push(body);return writes.length===1?route.fulfill({json:{code:409,msg:'版本冲突'}}):route.fulfill({json:{code:200,data:receipt(body)}})})
 await open(page);await page.getByLabel('批量工序文件',{exact:true}).setInputFiles(file)
 await expect(page.getByText(/没有自动重试/)).toBeVisible();expect(writes).toHaveLength(1)
 await page.getByRole('button',{name:'重新核对当前状态',exact:true}).click()
 await expect(page.getByText('已重新核对，请再次选择流水号并确认。',{exact:true})).toBeVisible();expect(writes).toHaveLength(1)
 await page.getByLabel('候选订单流水号',{exact:true}).selectOption('100')
 await page.getByRole('button',{name:'确认此流水号并报工',exact:true}).click()
 await expect.poll(()=>writes.length).toBe(2)
 expect(writes[1].operationId).not.toBe(writes[0].operationId);expect(writes[1].expectedVersion).toBe(1);expect(writes[1].manualConfirmed).toBe(true)
})

test('filename screenshot consent and mould state rejection keep unsupported writes out',async({page})=>{
 await backend(page);let uploads=0,completions=0
 await page.route('**/prod-api/mes/batch-progress/uploads',route=>{uploads++;return route.fulfill({json:{code:200,data:{uploadId:1,items:[{...item(1,'STATE_MISMATCH',[{...candidate(),eligible:false,reason:'模具工序尚未接收'}]),hasFullArtwork:true,reason:'模具工序尚未接收'}]}}})})
 await page.route('**/prod-api/mes/batch-progress/items/*/complete',route=>{completions++;return route.fulfill({json:{code:500,msg:'should not write'}})})
 await open(page,'MOULD');await page.getByLabel('批量工序文件',{exact:true}).setInputFiles(file)
 await expect(page.getByText('请先勾选下方的图片识别授权，再重新选择照片；未授权时不会上传或报工。',{exact:true})).toBeVisible();expect(uploads).toBe(0)
 await page.getByRole('checkbox',{name:/我确认已获授权/}).check();await page.getByLabel('批量工序文件',{exact:true}).setInputFiles(file)
 await expect(page.getByText('模具工序尚未接收',{exact:true}).first()).toBeVisible();expect(uploads).toBe(1);expect(completions).toBe(0)
})

test('processing upload survives refresh and retries the exact original request without clearing the batch',async({page})=>{
 await backend(page);const bodies=[];let completions=0
 await page.route('**/prod-api/mes/batch-progress/uploads',route=>{bodies.push(route.request().postDataBuffer().toString());return route.fulfill({json:{code:200,data:bodies.length===1?{uploadId:1,analysisState:'PROCESSING',items:[]}:{uploadId:1,analysisState:'MANUAL_REQUIRED',analysisReason:'原识别已中断，请人工核对；未重复外发。',items:[item(1,'CONFIRM',[])]}}})})
 await page.route('**/prod-api/mes/batch-progress/uploads/1',route=>route.fulfill({json:{code:200,data:{uploadId:1,analysisState:'PROCESSING',items:[]}}}))
 await page.route('**/prod-api/mes/batch-progress/items/*/complete',route=>{completions++;return route.fulfill({json:{code:500,msg:'must not complete'}})})
 await open(page);await page.getByLabel('批量工序文件',{exact:true}).setInputFiles(file)
 await expect(page.getByText('识别处理中，尚未报工',{exact:true})).toBeVisible()
 await page.getByRole('button',{name:'新建本地批次',exact:true}).click()
 await expect(page.getByText('仍有结果待确认的请求，请先查询回执或重试原操作。',{exact:true})).toBeVisible()
 await page.reload();await page.getByRole('button',{name:'黑白稿批量报工',exact:true}).click()
 await expect(page.getByRole('button',{name:'查询识别状态',exact:true})).toBeVisible()
 await page.getByRole('button',{name:'查询识别状态',exact:true}).click()
 expect(bodies).toHaveLength(1);expect(completions).toBe(0)
 await page.getByRole('button',{name:'重试原文件',exact:true}).click()
 await expect(page.getByText('原识别已中断，请人工核对；未重复外发。',{exact:true})).toBeVisible()
 expect(bodies).toHaveLength(2);expect(completions).toBe(0)
 const operation=body=>body.match(/name="operationId"\r\n\r\n([^\r]+)/)?.[1]
 expect(operation(bodies[0])).toBeTruthy();expect(operation(bodies[1])).toBe(operation(bodies[0]))
 expect(bodies[1]).toContain('synthetic evidence only')
})

test('correcting an unreadable filename preserves original evidence and requires serial confirmation',async({page})=>{
 await backend(page);let identified,completions=0
 await page.route('**/prod-api/mes/batch-progress/uploads',route=>route.fulfill({json:{code:200,data:{uploadId:1,items:[{...item(1,'CONFIRM',[]),designNo:null,originalFilename:'微信照片.png'}]}}}))
 await page.route('**/prod-api/mes/batch-progress/items/1/identify',route=>{identified=route.request().postDataJSON();return route.fulfill({json:{code:200,data:{...item(1,'AUTO_READY'),originalFilename:'微信照片.png',designNo:identified.designNo}}})})
 await page.route('**/prod-api/mes/batch-progress/items/1/complete',route=>{completions++;return route.fulfill({json:{code:200,data:receipt(route.request().postDataJSON())}})})
 await open(page);await page.getByLabel('批量工序文件',{exact:true}).setInputFiles(file)
 await page.getByText('单独校正此项图号',{exact:true}).click()
 await page.getByLabel('人工核对图号',{exact:true}).fill('BW-01')
 await page.getByRole('button',{name:'保存校正并重新匹配',exact:true}).click()
 await expect(page.getByText('图号已人工校正，请选择流水号并确认报工；未自动推进。',{exact:true})).toBeVisible()
 expect(identified).toEqual({designNo:'BW-01'});expect(completions).toBe(0)
 await expect(page.getByText('微信照片.png',{exact:true})).toBeVisible()
 await page.getByLabel('候选订单流水号',{exact:true}).selectOption('100')
 await page.getByRole('button',{name:'确认此流水号并报工',exact:true}).click()
 await expect.poll(()=>completions).toBe(1)
})

test('marked mould scope requires an explicit confirmation and associated black-white preview stays private',async({page})=>{
 await backend(page);let writes=[],referenceReads=0
 const png=new PNG({width:40,height:30});png.data.fill(255)
 const marked={...item(1,'AUTO_READY',[{...candidate(),referenceEvidenceId:88,referenceContentUrl:'/mes/batch-progress/evidence/88/content'}]),matchingMethod:'ASSOCIATED_BLACK_WHITE_VISUAL',suggestion:{reason:'圈内空白，背景匹配须核对本次处理范围。',processingScopeNeedsConfirmation:true,regions:[{x:100,y:200,width:300,height:400}]}}
 await page.route('**/prod-api/mes/batch-progress/uploads',route=>route.fulfill({json:{code:200,data:{uploadId:1,items:[marked]}}}))
 await page.route('**/prod-api/mes/batch-progress/evidence/88/content',route=>{referenceReads++;return route.fulfill({contentType:'image/png',body:PNG.sync.write(png)})})
 await page.route('**/prod-api/mes/batch-progress/items/1/complete',route=>{const body=route.request().postDataJSON();writes.push(body);return route.fulfill({json:{code:200,data:receipt(body)}})})
 await open(page,'MOULD')
 await page.getByRole('checkbox',{name:/我确认已获授权/}).check()
 await page.getByLabel('批量工序文件',{exact:true}).setInputFiles({name:'marked-mould.png',mimeType:'image/png',buffer:PNG.sync.write(png)})
 await expect(page.getByText('圈内空白，背景匹配须核对本次处理范围。',{exact:true})).toBeVisible()
 await expect(page.getByRole('img',{name:'本项模具在来源原图中的位置',exact:true})).toBeVisible()
 expect(writes).toHaveLength(0)
 await page.getByLabel('候选订单流水号',{exact:true}).selectOption('100')
 await expect(page.getByRole('button',{name:'确认此流水号并报工',exact:true})).toBeDisabled()
 await expect(page.getByRole('img',{name:'订单已关联黑白稿 · 流水号 100001',exact:true})).toBeVisible()
 await expect.poll(()=>referenceReads).toBe(1)
 await page.getByRole('button',{name:'查看流水号 100001 的关联黑白稿',exact:true}).click()
 await expect(page.getByRole('dialog',{name:'本单已关联的黑白稿',exact:true})).toBeVisible()
 expect(referenceReads).toBe(2);expect(writes).toHaveLength(0)
 await page.getByRole('dialog',{name:'本单已关联的黑白稿',exact:true}).locator('.el-dialog__headerbtn').click()
 await page.getByRole('checkbox',{name:/我已核对圈选范围及本次处理的模具/}).check()
 await page.getByRole('button',{name:'确认此流水号并报工',exact:true}).click()
 await expect.poll(()=>writes.length).toBe(1)
 expect(writes[0]).toMatchObject({manualConfirmed:true,processingScopeConfirmed:true,workorderId:100,stageId:1,attemptNo:1,expectedVersion:0})
})

test('explicit candidate serial scope is immutable during unknown outcomes and never auto-completes',async({page})=>{
 await backend(page);const requests=[];let completions=0
 await page.route('**/prod-api/mes/batch-progress/uploads',route=>{requests.push(route.request().postDataBuffer().toString());return route.fulfill({json:{code:200,data:requests.length===1?{uploadId:1,analysisState:'PROCESSING',items:[]}:{uploadId:1,analysisState:'READY',items:[item()]}}})})
 await page.route('**/prod-api/mes/batch-progress/uploads/1',route=>route.fulfill({json:{code:200,data:{uploadId:1,analysisState:'PROCESSING',items:[]}}}))
 await page.route('**/prod-api/mes/batch-progress/items/*/complete',route=>{completions++;return route.fulfill({json:{code:500,msg:'must require confirmation'}})})
 await open(page,'MOULD')
 await page.getByLabel('限定候选流水号',{exact:true}).fill('100003，100001, 100003')
 await page.getByRole('checkbox',{name:/我确认已获授权/}).check()
 await page.getByLabel('批量工序文件',{exact:true}).setInputFiles(file)
 await expect(page.getByText('识别处理中，尚未报工',{exact:true})).toBeVisible()
 await expect(page.getByLabel('限定候选流水号',{exact:true})).toBeDisabled()
 expect(completions).toBe(0)
 await page.reload();await page.getByRole('button',{name:'模具照片报工',exact:true}).click()
 await expect(page.getByLabel('限定候选流水号',{exact:true})).toHaveValue('100001,100003')
 await expect(page.getByLabel('限定候选流水号',{exact:true})).toBeDisabled()
 await expect(page.getByRole('checkbox',{name:/我确认已获授权/})).toBeChecked()
 await page.getByRole('button',{name:'重试原文件',exact:true}).click()
 await expect(page.getByText(/仅比较指定流水号：100001,100003/)).toBeVisible()
 expect(requests).toHaveLength(2);expect(completions).toBe(0)
 const field=(body,name)=>body.match(new RegExp('name="'+name+'"\\r\\n\\r\\n([^\\r]+)'))?.[1]
 expect(field(requests[0],'candidateSerialNos')).toBe('100001,100003')
 expect(field(requests[1],'candidateSerialNos')).toBe('100001,100003')
 expect(field(requests[1],'operationId')).toBe(field(requests[0],'operationId'))
 await expect(page.getByRole('button',{name:'确认此流水号并报工',exact:true})).toBeVisible()
})
