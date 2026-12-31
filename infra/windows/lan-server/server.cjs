'use strict'
const http = require('http')
const fs = require('fs')
const path = require('path')
const { createGzip } = require('node:zlib')
const { pipeline } = require('node:stream')
const { isIPv4 } = require('node:net')
const types = {'.html':'text/html; charset=utf-8','.js':'text/javascript; charset=utf-8','.css':'text/css; charset=utf-8','.svg':'image/svg+xml','.png':'image/png','.jpg':'image/jpeg','.jpeg':'image/jpeg','.ico':'image/x-icon','.woff2':'font/woff2','.woff':'font/woff'}

function acceptsGzip(header = '') {
  let wildcard = false
  for (const item of header.split(',')) {
    const [coding, ...options] = item.trim().toLowerCase().split(';')
    const weight = options.map(s => s.trim()).find(s => /^q\s*=/.test(s))
    const allowed = !weight || Number(weight.split('=')[1]) > 0
    if (coding.trim() === 'gzip') return allowed
    if (coding.trim() === '*') wildcard = allowed
  }
  return wildcard
}

function waitLimit(req) {
  const route=(req.url || '').split('?')[0]
  if (/\/recognition-loop\/preview\/?$/.test(route)) return 435000
  if (/\/recognition(?:-loop)?\//.test(route)) return 135000
  if (req.method==='GET' || req.method==='HEAD') return 35000
  if (/multipart\/form-data|application\/octet-stream/i.test(req.headers['content-type'] || '')) return 135000
  return 65000
}

// No implicit retries. A lost reply does not establish whether a write committed.
function proxy(req,res,upstreamPort=48080,timeoutMs=waitLimit(req)) {
  const headers={...req.headers,host:'127.0.0.1:'+upstreamPort}
  let incoming,done=false
  const upstream=http.request({
    host:'127.0.0.1',port:upstreamPort,method:req.method,
    path:req.url.replace(/^\/prod-api(?=\/|\?|$)/,'') || '/',headers
  },response=>{
    if(done) return response.destroy()
    incoming=response
    response.on('aborted',()=>finish(502))
    response.on('error',()=>finish(502))
    res.writeHead(response.statusCode,response.headers)
    response.pipe(res)
  })
  const deadline=setTimeout(()=>finish(504),timeoutMs)
  function finish(status) {
    if(done) return
    done=true
    clearTimeout(deadline)
    if(status===200) return
    req.unpipe(upstream)
    if(!req.complete) req.resume()
    upstream.destroy()
    incoming?.destroy()
    if(res.destroyed || res.writableEnded || status===0) return
    if(res.headersSent) return res.destroy()
    const read=req.method==='GET'||req.method==='HEAD'
    const msg=read ? (status===504?'读取超时，请稍后刷新':'系统服务暂不可用')
      : '提交结果待核对，请查询原操作回执，切勿重复办理。'
    res.writeHead(status,{'Content-Type':'application/json; charset=utf-8','Cache-Control':'no-store'})
    res.end(JSON.stringify({code:status,msg}))
  }
  upstream.on('error',()=>finish(502))
  req.on('aborted',()=>finish(0))
  req.on('error',()=>finish(0))
  res.on('error',()=>finish(0))
  res.on('finish',()=>finish(200))
  res.on('close',()=>finish(res.writableFinished ? 200 : 0))
  req.pipe(upstream)
}

function createGateway(root,{testPrefix,handlePackagingTest}={}) {
  return http.createServer((req,res)=>{
    const raw=(req.url || '').split('?')[0]
    if(raw==='/_gateway/ready' && req.method==='GET') {
      return fs.stat(path.join(root,'index.html'),(error,entry)=>{
        const ready=!error && entry.isFile() && entry.size>0
        res.writeHead(ready?200:503,{'Cache-Control':'no-store','Content-Type':'text/plain; charset=utf-8'})
        res.end(ready?'FORGEFLOW LAN READY':'UNAVAILABLE')
      })
    }
    if(testPrefix && (raw===testPrefix || raw.startsWith(testPrefix+'/'))) return handlePackagingTest(req,res,raw)
    if (/^\/prod-api(?:\/|$)/.test(raw)) return proxy(req,res)
    if (!['GET','HEAD'].includes(req.method)) {res.writeHead(405);return res.end()}
    let pathname
    try {pathname=decodeURIComponent(raw)} catch {res.writeHead(400);return res.end()}
    if (pathname.includes('\\') || pathname.includes('\0') || pathname.split('/').some(part=>part==='..'||part.startsWith('.'))) {res.writeHead(400);return res.end()}
    let target=path.resolve(root,'.'+pathname)
    if (!target.startsWith(root+path.sep) && target!==root) {res.writeHead(403);return res.end()}
    try { if (!fs.statSync(target).isFile()) throw Error() }
    catch { if(path.extname(pathname)) {res.writeHead(404);return res.end()} target=path.join(root,'index.html') }
    const ext=path.extname(target).toLowerCase()
    fs.stat(target,(err,stat)=>{
      if(err || !stat.isFile()){res.writeHead(404);return res.end()}
      const headers={'Content-Type':types[ext]||'application/octet-stream','X-Content-Type-Options':'nosniff','Cache-Control':ext==='.html'?'no-cache':'public, max-age=3600'}
      if (/^\/public\/track(?:\/|$)/i.test(pathname)) {
        headers['Cache-Control']='no-store'
        headers['Referrer-Policy']='no-referrer'
      }
      const compressible=stat.size>=1024 && ['.js','.css','.svg'].includes(ext)
      if(compressible)headers.Vary='Accept-Encoding'
      const gzip=compressible && acceptsGzip(req.headers['accept-encoding'])
      if(gzip)headers['Content-Encoding']='gzip'
      else headers['Content-Length']=stat.size
      res.writeHead(200,headers)
      if(req.method==='HEAD')return res.end()
      const stream=fs.createReadStream(target)
      const done=err=>{if(err&&!res.destroyed)res.destroy()}
      if(gzip)pipeline(stream,createGzip({level:6}),res,done)
      else pipeline(stream,res,done)
    })
  })
}

if (require.main===module) {
  const host=process.env.FORGEFLOW_LAN_ADDRESS || '127.0.0.1'
  const port=Number(process.env.FORGEFLOW_LAN_PORT || 48182)
  const root=path.resolve(__dirname,'../../../web/dist')
  if (!isIPv4(host) || !(host==='127.0.0.1' || /^(10\.|172\.(1[6-9]|2\d|3[01])\.|192\.168\.)/.test(host)) ||
      !Number.isInteger(port) || port<1 || port>65535) throw Error('LAN address or port is invalid')
  createGateway(root).listen(port,host,()=>process.stdout.write('ForgeFlow listening on '+host+':'+port+'\n'))
}
module.exports={proxy,waitLimit,createGateway}
