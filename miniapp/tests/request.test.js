import test from 'node:test'
import assert from 'node:assert/strict'
import {readFile} from 'node:fs/promises'
const state=new Map();let response,transportError,lastRequest,redirects=0
globalThis.uni={getStorageSync:k=>state.get(k),setStorageSync:(k,v)=>state.set(k,v),removeStorageSync:k=>state.delete(k),reLaunch:()=>redirects++,request:options=>{lastRequest=options;if(transportError)options.fail({errMsg:'request:fail timeout'});else options.success(response)}}
const authUrl=new URL('../src/utils/auth.js',import.meta.url).href
const src=(await readFile(new URL('../src/utils/request.js',import.meta.url),'utf8')).replace("'./auth'",JSON.stringify(authUrl))
function loadRequest(base) {
  const define = base === undefined ? '' : 'const __FORGEFLOW_API_BASE_URL__ = ' + JSON.stringify(base) + '\n'
  return import('data:text/javascript;base64,' + Buffer.from(define + src).toString('base64'))
}
const {request, API_BASE_URL} = await loadRequest()

test('base URL falls back locally and respects an explicit public endpoint', async () => {
  assert.equal(API_BASE_URL, 'http://127.0.0.1:48080')
  assert.equal((await loadRequest('')).API_BASE_URL, API_BASE_URL)
  const configured = await loadRequest('https://fixture.invalid/prod-api///')
  assert.equal(configured.API_BASE_URL, 'https://fixture.invalid/prod-api')
})

test('request uses logged-in bearer and leaves successful response intact',async()=>{state.set('forgeflow_mini_token','token');response={statusCode:200,data:{code:200,data:{version:4}}};assert.equal((await request({url:'/badge/flow/resolve'})).data.version,4);assert.equal(lastRequest.header.Authorization,'Bearer token')})
test('business 409 is definitive and transport timeout uncertain',async()=>{response={statusCode:200,data:{code:409,msg:'conflict'}};await assert.rejects(request({url:'/badge/flow/orders/1/close',method:'POST'}),e=>e.code===409&&!e.uncertain);transportError=true;await assert.rejects(request({url:'/badge/flow/orders/1/close',method:'POST'}),e=>e.uncertain===true);transportError=false})
test('HTTP500 and unreadable mutation response are uncertain',async()=>{for(const data of [{code:500},'<html>gateway</html>']){response={statusCode:500,data};await assert.rejects(request({url:'/badge/flow/orders/1/close',method:'POST'}),e=>e.uncertain===true)}})
test('HTTP401 clears session and starts login even for nonJSON error',async()=>{response={statusCode:401,data:'unauthorized'};await assert.rejects(request({url:'/badge/flow/resolve'}),e=>e.code===401);assert.equal(state.has('forgeflow_mini_token'),false);assert.equal(redirects,1)})
