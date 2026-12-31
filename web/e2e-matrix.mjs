// Run from web: node e2e-matrix.mjs off | on | standard | all | summary [--workers=2]
import { execFileSync, spawnSync } from 'node:child_process'
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { resolve, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { isDeepStrictEqual } from 'node:util'

process.chdir(fileURLToPath(new URL('.',import.meta.url)))
const [profile,...args]=process.argv.slice(2)
const env=process.env
const profiles=['off','on','standard']
const output=resolve(env.FORGEFLOW_E2E_OUTPUT || 'test-results/matrix')
const dist=resolve(env.FORGEFLOW_E2E_DIST || '.cache/matrix')
const sha=execFileSync('git',['rev-parse','HEAD'],{encoding:'utf8'}).trim()
const expected=env.FORGEFLOW_E2E_SHA || sha
const proof=env.FORGEFLOW_PROOF_ID ? {id:env.FORGEFLOW_PROOF_ID,sha:env.FORGEFLOW_PROOF_SHA,files:env.FORGEFLOW_PROOF_FILES} : null
if(proof&&(!/^[0-9a-f]{32}$/.test(proof.id)||proof.sha!==sha||!/^[0-9a-f]{64}$/.test(proof.files)))throw new Error('验收标识不完整或版本不匹配')
if(!/^[0-9a-f]{7,40}$/.test(expected)||!sha.startsWith(expected))throw new Error('FORGEFLOW_E2E_SHA 与当前工作区 HEAD 不匹配')
const read=file=>JSON.parse(readFileSync(file,'utf8'))
const write=(file,data)=>writeFileSync(file,JSON.stringify(data,null,2)+'\n')

function flags(name){
  const enabled=String(name!=='off')
  return {
    VITE_API_BASE_URL:'/prod-api',
    VITE_ENABLE_PROGRESS_IMAGES:enabled,
    VITE_ENABLE_BATCH_PROGRESS:enabled,
    VITE_ENABLE_STAGE_HANDOFF:enabled,
    VITE_ENABLE_STAGE_HANDOFF_TRIAL:'false',
    VITE_ENABLE_PLATING_MOBILE:enabled,
    VITE_ENABLE_PLATING_MOBILE_HOME:String(name==='on')
  }
}

// The default suite declares all cases, including skips. Only rerun affected suites with the pilots enabled.
const onCases=[
  '(batch-progress|progress-features|lan-sha256|progress-image-recognition|progress-image-retry)\\.spec\\.js',
  '(coloring-receipts|plating-focus|plating-simple|plating-tasks|printing-handoff-review|specialized-stage-handoffs)\\.spec\\.js',
  'coloring-v2\\.spec\\.js.*(去签收直接定位|待核对和指定他人签收|待签收|签收资格)',
  'printing\\.spec\\.js.*printing detail shows report first'
].join('|')
function filter(name){
  if(name==='on')return ['--grep',onCases]
  if(name==='standard')return ['--grep','标准电镀页面保持原样，独立分批测试地址仍可使用并返回']
  return []
}

function cases(report){
  const list=[]
  function visit(suite,parents){
    for(const spec of suite.specs||[])for(const test of spec.tests){
      const result=test.results.at(-1)
      const reason=[...test.annotations||[],...result?.annotations||[]].find(a=>a.type==='skip'&&a.description)?.description
      list.push({
        name:[spec.file.replaceAll('\\','/'),...parents,spec.title].join(' › '),
        status:result?.status||'missing',attempts:test.results.length,
        reason:reason || result?.error?.message?.split('\n')[0] || undefined
      })
    }
    for(const child of suite.suites||[])visit(child,[...parents,child.title])
  }
  for(const suite of report.suites||[])visit(suite,[])
  return list
}
function summarize(){
  const errors=[],runs={},index=new Map()
  for(const name of profiles){
    try{
      const folder=join(output,name)
      const meta=read(join(folder,'run.json'))
      if(meta.sha!==sha||meta.profile!==name||!isDeepStrictEqual(meta.flags,flags(name))||
        !isDeepStrictEqual(meta.filter,filter(name))||meta.exitCode!==0)errors.push(name+' 版本、开关、筛选或运行结果不符')
      const source=read(join(folder,'inventory.json'))
      const inventory=cases(source).map(t=>t.name).sort()
      const report=read(join(folder,'report.json'))
      if(proof){
        if(!isDeepStrictEqual(meta.proof,proof))errors.push(name+' 验收批次不符')
        for(const document of [source,report]){
          const stamp=Date.parse(document.stats?.startTime)
          if(!isDeepStrictEqual(document.config?.metadata?.forgeflow,{...proof,profile:name})||
            !(Date.parse(meta.startedAt)<=stamp&&stamp<=Date.parse(meta.finishedAt))||document.errors?.length)
            errors.push(name+' 原始报告批次或时间不符')
        }
      }
      const items=cases(report)
      if(!inventory.length||!isDeepStrictEqual(inventory,items.map(t=>t.name).sort())||
        new Set(inventory).size!==inventory.length||report.errors?.length)errors.push(name+' 用例缺失、重复或存在运行器错误')
      const counts={}
      for(const item of items){
        counts[item.status]=(counts[item.status]||0)+1
        if(!['passed','skipped'].includes(item.status)||item.attempts!==1||
          (item.status==='skipped'&&!item.reason))errors.push(name+' '+item.status+' '+item.name)
        if(!index.has(item.name))index.set(item.name,{})
        index.get(item.name)[name]={status:item.status,reason:item.reason}
      }
      runs[name]={...meta,counts}
    }catch(e){errors.push(name+' 无法核验运行记录。'+e.message)}
  }
  const uncovered=[...index].filter(([,results])=>!Object.values(results).some(r=>r.status==='passed')).map(([key])=>key)
  if(uncovered.length)errors.push('存在所有配置均未通过的用例')
  const summary={sha,environment:'Chromium, mocked API, no physical device',runs,
    unique:index.size,covered:index.size-uncovered.length,uncovered,errors,results:Object.fromEntries(index)}
  write(join(output,'summary.json'),summary)
  console.log(JSON.stringify({sha,counts:Object.fromEntries(Object.entries(runs).map(([k,v])=>[k,v.counts])),
    unique:summary.unique,covered:summary.covered,uncovered,errors},null,2))
  if(errors.length)process.exitCode=1
}

async function run(){
  if(args.some(arg=>!/^--workers=[1-9]\d*$/.test(arg)))throw new Error('只接受 --workers=N，不允许缩小验收范围')
  const folder=join(output,profile),outDir=join(dist,profile)
  mkdirSync(folder,{recursive:true})
  const meta={profile,sha,proof,flags:flags(profile),filter:filter(profile),outDir,startedAt:new Date().toISOString(),exitCode:null}
  const record=()=>write(join(folder,'run.json'),meta)
  record()
  Object.assign(env,meta.flags,{FORGEFLOW_E2E_PROFILE:profile,FORGEFLOW_E2E_PREBUILT:'true',FORGEFLOW_E2E_BUILD:outDir,npm_config_offline:'true'})
  const {build}=await import('vite')
  await build({build:{outDir,emptyOutDir:false},logLevel:'warn'})
  function playwright(report,options){
    const result=spawnSync(process.execPath,['node_modules/playwright/cli.js','test',...meta.filter,...options],{
      stdio:'inherit',env:{...env,FORGEFLOW_E2E_REPORT:join(folder,report)}
    })
    if(result.error)throw result.error
    return result.status??1
  }
  const listed=playwright('inventory.json',['--list'])
  meta.exitCode=listed||playwright('report.json',['--output',join(folder,'artifacts'),...args])
  meta.finishedAt=new Date().toISOString()
  record()
  process.exitCode=meta.exitCode
}

if(profile==='preview'&&env.FORGEFLOW_E2E_BUILD) {
  const {preview}=await import('vite')
  await preview({build:{outDir:env.FORGEFLOW_E2E_BUILD},preview:{host:'127.0.0.1',port:Number(env.FORGEFLOW_E2E_PORT||4173),strictPort:true,proxy:{}}})
}else if(profile==='all'){
  for(const name of profiles){
    const result=spawnSync(process.execPath,['e2e-matrix.mjs',name,...args],{stdio:'inherit',env})
    if(result.error)throw result.error
    if(result.status!==0)process.exit(result.status??1)
  }
  summarize()
}else if(profile==='plan'){
  console.log(JSON.stringify(Object.fromEntries(profiles.map(name=>[name,{flags:flags(name),filter:filter(name)}]))))
}else if(profile==='summary'){
  mkdirSync(output,{recursive:true})
  summarize()
}else if(profiles.includes(profile))await run()
else throw new Error('请选择 off、on、standard、all、plan 或 summary')
