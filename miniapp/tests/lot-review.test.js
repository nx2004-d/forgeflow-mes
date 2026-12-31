import test from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {compile,createSSRApp} from 'vue'
import {renderToString} from 'vue/server-renderer'
import * as lots from '../../web/src/lot-actions.js'

// 直接渲染小程序批次页，校验确认区和回执使用的字段；数量计算由共享模块测试。
const source=readFileSync(new URL('../src/pages/lots/index.vue',import.meta.url),'utf8')
const script=source.split('<script>')[1].split('</script>')[0]
  .replace(/^import [\s\S]*? from '[^']+'$/gm,'').replace('export default','return')
const options=Function('uni',...Object.keys(lots),script)({},...Object.values(lots))
const render=compile(source.slice(source.indexOf('<template>')+10,source.lastIndexOf('</template>')),{
  isCustomElement:tag=>['view','text','picker','checkbox','checkbox-group','image'].includes(tag)
})
const issue={lotId:12,issueId:7,stageId:2,attemptNo:1,kind:'CORRECT',firstReceipt:true,correctionMax:100,
  receivedQuantity:90,quantity:85,reason:'来料复点少五件',actions:['APPROVE','REJECT']}
const lot={lotId:12,batchNo:'B12',name:'上色',quantity:10,state:'DIFFERENCE',attemptNo:1}
function panel({target=issue,action='',receipt=null,fields={}}={}){
  const order={workorderId:1,serialNo:'SYNTH',version:2,revision:1,quantity:100,required:100,issues:[target],lots:[lot],...fields}
  return renderToString(createSSRApp({...options,render,data:()=>({...options.data(),id:'1',allowed:true,
    order,action,target,draft:{reason:'主管本次复核'},receipt})}))
}
test('关单后保留批次历史，过期动作和笼统的暂停提示不再显示',async()=>{
  const reason='工单已暂停、结束或取消，请联系主管核对'
  const fields={lots:[{...lot,code:'FORGEFLOW-N005',state:'WAIT_CHECK',actions:['CHECK'],reason}],reason}
  assert.match(await panel({fields}),/提交专检/)
  const html=await panel({fields:{...fields,flowStatus:'CLOSED'}})
  assert.match(html,/已关单/)
  assert.match(html,/B12 · 上色 · 10 件/)
  assert.doesNotMatch(html,/暂停、结束或取消|提交专检|本次需上传|>批准<|>驳回</)
})
test('待办保留相邻的 18 位文本流水号，旧数字回执仍可显示',async()=>{
  const rows=['900719925474099300','900719925474099301'].map((serialNo,i)=>({serialNo,workorderId:i+1,designNo:'图稿'+i}))
  const html=await renderToString(createSSRApp({...options,render,data:()=>({...options.data(),allowed:true,rows})}))
  for(const row of rows) assert.ok(html.includes('#'+row.serialNo+' · '+row.designNo))
  assert.match(await panel({receipt:{serialNo:128,action:'RECEIVE',quantity:8}}),/#128 · .*已记录 · 8 件/)
})
test('第一道更正申请卡片、批准及驳回面板区分申请数量、申请原因和主管说明',async()=>{
  assert.match(await panel(),/首站实收更正申请 · 申请实收 85 件/)
  for (const action of ['APPROVE','REJECT']) {
    const html=await panel({action})
    assert.match(html,/原计划 100 件，原实收 90 件。申请更正为 85 件，批准后还需补收 15 件/)
    assert.match(html,/申请原因　来料复点少五件/)
    assert.match(html,/主管本次办理说明[\s\S]*<textarea[^>]*>主管本次复核<\/textarea>/)
    assert.doesNotMatch(html,/本批.*10 件/)
  }
  assert.doesNotMatch(await panel({action:'APPROVE',target:{...issue,reason:'  '}}),/申请原因/)
  assert.doesNotMatch(await panel({action:'APPROVE',target:{...issue,kind:'PARTIAL'}}),/首站实收更正申请|主管本次办理说明|来料复点少五件/)
})
test('更正回执显示决定后的实收与待补，不把关联差异批数量当成审批数量',async()=>{
  for (const action of ['APPROVE','REJECT']) {
    const receipt={serialNo:'SYNTH',action,quantity:10,firstReceipt:true,requestedQuantity:85,
      receivedQuantity:action==='APPROVE'?85:90,differenceQuantity:action==='APPROVE'?15:10}
    const html=await panel({receipt})
    assert.match(html,action==='APPROVE'?/#SYNTH · 已批准更正，实收 85 件，待补 15 件/:/#SYNTH · 已驳回更正，实收 90 件，待补 10 件/)
    assert.doesNotMatch(html,/已记录 · 10 件/)
  }
  assert.doesNotMatch(await panel({receipt:{serialNo:'SYNTH',action:'REJECT',quantity:10}}),/已记录 · 10 件/)
  assert.match(await panel({receipt:{serialNo:'SYNTH',action:'RECEIVE',quantity:8}}),/#SYNTH · .*已记录 · 8 件/)
})
