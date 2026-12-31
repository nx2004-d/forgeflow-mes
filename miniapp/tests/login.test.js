import test from 'node:test'
import assert from 'node:assert/strict'
import {readFile} from 'node:fs/promises'
const vue=await readFile(new URL('../src/pages/login/index.vue',import.meta.url),'utf8')
const script=vue.split('<script>')[1].split('</script>')[0].replace(/^import .*$/gm,'').replace('export default','return')
function loginHarness(responses){
 const calls=[],completed=[],errors=[]
 const options=new Function('post','saveSession','uni','isLoggedIn','resumeOrder',script)(
 async(...args)=>{calls.push(args);return responses.shift()},()=>{}, {login:opts=>opts.success({code:'wx-code'}),showToast:()=>{}},()=>false,()=>{})
 const vm={...options.data(),...options.methods,completeLogin:data=>completed.push(data),showError:error=>errors.push(error)}
 return{vm,calls,completed,errors}
}
test('WeChat unbound login keeps sessionTicket and binds with original API',async()=>{
 const h=loginHarness([{data:{needBinding:true,sessionTicket:'one-time-ticket'}},{data:{token:'bound-token'}}])
 await h.vm.wechatLogin();assert.equal(h.vm.bindingRequired,true);assert.equal(h.vm.sessionTicket,'one-time-ticket');assert.equal(h.completed.length,0)
 h.vm.bindCode='2345-6789';await h.vm.bindAccount()
 assert.deepEqual(h.calls[0],['/badge/mini/auth/login',{code:'wx-code'},{auth:false}])
 assert.deepEqual(h.calls[1],['/badge/mini/auth/bind',{sessionTicket:'one-time-ticket',bindCode:'2345-6789'},{auth:false}])
 assert.equal(h.completed[0].token,'bound-token');assert.equal(h.errors.length,0)
})
test('bound WeChat login completes existing session without binding again',async()=>{
 const h=loginHarness([{data:{token:'existing-token',user:{userId:7}}}]);await h.vm.wechatLogin()
 assert.equal(h.vm.bindingRequired,false);assert.equal(h.completed[0].user.userId,7);assert.equal(h.calls.length,1)
})
test('password fallback keeps original authenticated employee contract',async()=>{
 const h=loginHarness([{data:{token:'password-token'}}]);h.vm.passwordForm={username:'employee',password:'fixture'}
 await h.vm.passwordLogin();assert.deepEqual(h.calls[0],['/badge/mini/auth/password',{username:'employee',password:'fixture'},{auth:false}])
 assert.equal(h.completed[0].token,'password-token')
})
