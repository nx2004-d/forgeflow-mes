'use strict'
const test=require('node:test')
const assert=require('node:assert/strict')
const http=require('node:http')
const {once}=require('node:events')
const fs=require('node:fs')
const path=require('node:path')
const os=require('node:os')
const {proxy,waitLimit,createGateway}=require('./server.cjs')

async function listen(t,server){
  server.listen(0,'127.0.0.1')
  await once(server,'listening')
  t.after(()=>{server.closeAllConnections();server.close()})
  return server.address().port
}
async function pair(t,backend,ms=4000) {
  const api=await listen(t,http.createServer(backend))
  return listen(t,http.createServer((req,res)=>proxy(req,res,api,ms)))
}
function request(port,route,method='GET',body='',headers={}){
  return new Promise((resolve,reject)=>{
    const req=http.request({host:'127.0.0.1',port,path:route,method,headers},res=>{
      const data=[]
      res.on('data',chunk=>data.push(chunk))
      res.on('aborted',()=>reject(new Error('truncated')))
      res.on('error',reject)
      res.on('end',()=>resolve({code:res.statusCode,text:Buffer.concat(data).toString(),headers:res.headers}))
    })
    req.on('error',reject)
    req.end(body)
  })
}

test('按接口设置等待上限，识别预览覆盖前端等待时间',()=>{
  const duration=(url,method='POST',mime='application/json')=>waitLimit({url,method,headers:{'content-type':mime}})
  assert.equal(duration('/prod-api/list','GET'),35000)
  assert.equal(duration('/prod-api/reports'),65000)
  assert.equal(duration('/prod-api/photos','POST','multipart/form-data; boundary=test'),135000)
  assert.ok(duration('/prod-api/mes/orders/recognition-loop/preview?a=1')>420000)
})

for(const stage of ['uploading','waiting','streaming']){
  test('客户端离开会收回上游连接 '+stage,{timeout:8000},async t=>{
    let ready
    const started=new Promise(resolve=>{ready=resolve})
    let notify
    const closed=new Promise(resolve=>{notify=resolve})
    const port=await pair(t,(req,res)=>{
      res.on('close',()=>notify(res.writableFinished))
      req.on('error',()=>{})
      if(stage==='uploading') req.once('data',()=>ready())
      req.on('end',()=>{
        if(stage==='streaming')res.write('started')
        if(stage==='waiting')ready()
      })
      req.resume()
    })
    const req=http.request({host:'127.0.0.1',port,method:'POST',path:'/prod-api/mock'},r=>{
      r.on('error',()=>{})
      r.once('data',()=>ready())
    })
    req.on('error',()=>{})
    req.write(Buffer.alloc(4096,1))
    if(stage!=='uploading')req.end()
    await started
    req.destroy()
    assert.equal(await closed,false)
  })
}

test('写入后回包超时只处理一次，可凭原编号查回执',{timeout:8500},async t=>{
  const entries=[]
  const port=await pair(t,(req,res)=>{
    if(req.method==='GET')return res.end(JSON.stringify(entries))
    req.setEncoding('utf8')
    let data=''
    req.on('data',part=>data+=part)
    req.on('end',()=>entries.push(JSON.parse(data).operationId))
  },600)
  const result=await request(port,'/prod-api/progress','POST',JSON.stringify({operationId:'original-1'}))
  assert.equal(result.code,504)
  assert.match(result.text,/原操作回执/)
  assert.deepEqual(JSON.parse((await request(port,'/prod-api/receipt')).text),['original-1'])
})

test('完整图片流、慢读取和上游半途断流',{timeout:8000},async t=>{
  const port=await pair(t,(req,res)=>{
    if(req.url==='/broken'){
      res.writeHead(200,{'content-length':4096})
      res.write('partial')
      return setTimeout(()=>res.destroy(),100)
    }
    let length=0
    req.on('data',b=>length+=b.length)
    req.on('end',()=>setTimeout(()=>res.end(String(length)),70))
  })
  const image=Buffer.alloc(3*1024*1024,123)
  assert.equal((await request(port,'/prod-api/photo','POST',image)).text,String(image.length))
  assert.equal((await request(port,'/prod-api/list')).code,200)
  await assert.rejects(request(port,'/prod-api/broken'),/truncated|aborted|reset/i)
})

test('两个监听分别检查入口文件，静态 gzip 和包装试用路径保留',async t=>{
  const root=fs.mkdtempSync(path.join(os.tmpdir(),'forgeflow-gateway-'))
  const index=path.join(root,'index.html'),asset=path.join(root,'app.js')
  t.after(()=>{for(const f of [index,asset])if(fs.existsSync(f))fs.unlinkSync(f);fs.rmdirSync(root)})
  const create=()=>createGateway(root,{testPrefix:'/mock',handlePackagingTest:(req,res)=>res.end('fixture')})
  const ports=[await listen(t,create()),await listen(t,create())]
  for(const p of ports)assert.equal((await request(p,'/_gateway/ready')).code,503)
  fs.writeFileSync(index,'<title>FORGEFLOW</title>')
  fs.writeFileSync(asset,'a'.repeat(3000))
  for(const p of ports){
    assert.equal((await request(p,'/_gateway/ready')).text,'FORGEFLOW LAN READY')
    assert.match((await request(p,'/scan/upload?orderNo=T')).text,/FORGEFLOW/)
    assert.equal((await request(p,'/app.js','GET','',{'accept-encoding':'gzip'})).headers['content-encoding'],'gzip')
    assert.equal((await request(p,'/mock/photo')).text,'fixture')
  }
})
