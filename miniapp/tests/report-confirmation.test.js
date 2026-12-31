import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'

const script = readFileSync(new URL('../src/pages/report/index.vue', import.meta.url),'utf8')
  .split('<script>')[1].split('</script>')[0].replace(/^import [\s\S]*? from '[^']+'$/gm,'').replace('export default','return')
function report(resolve = async orderNo=>({kind:'legacy',data:{orderNo}})) {
  const calls=[], dialogs=[]
  const uni={showModal:data=>dialogs.push(data),showToast:data=>dialogs.push(data)}
  const options=new Function('uni','getUser','getAccess','resolve','post','formatDate','formatQuantity',script)(
    uni,()=>({userId:5}),()=>({}),resolve,async(url,body)=>calls.push(body))
  const vm={...options.data(),...options.methods,loadingOrder:false,order:{orderNo:'TEST-A',status:'CONFIRMED'},
    departments:[{departmentId:7,departmentName:'甲'},{departmentId:8,departmentName:'乙'}],departmentIndex:0}
  vm.form.quantity='10'
  for(const [name,get] of Object.entries(options.computed)) Object.defineProperty(vm,name,{get})
  return {vm,calls,dialogs}
}
const tick=()=>new Promise(done=>setImmediate(done))
test('刷新未完或失败时不能使用缓存部门提交',()=>{
  const {vm,dialogs}=report()
  vm.departmentsLoading=true
  vm.confirmSubmit()
  assert.match(vm.submitReason,/加载生产部门/)
  vm.departmentsLoading=false
  vm.departmentLoadFailed=true
  vm.confirmSubmit()
  assert.match(vm.submitReason,/加载失败/)
  assert.equal(dialogs.length,0)
})
test('确认前后部门、订单、数量改变时均需重核，明确指定后如实提交一次',async()=>{
  for(const change of [vm=>vm.departmentIndex=1,vm=>vm.form.quantity='11',vm=>vm.order.orderNo='TEST-B']){
    const {vm,calls,dialogs}=report()
    vm.confirmSubmit()
    vm.confirmSubmit()
    assert.equal(dialogs.length,1)
    assert.match(dialogs[0].content,/TEST-A.*甲.*10/)
    change(vm)
    dialogs[0].success({confirm:true})
    await tick()
    assert.equal(calls.length,0)
    assert.match(dialogs.at(-1).title,/重新确认/)
  }
  const {vm,calls,dialogs}=report()
  vm.changeDepartment({detail:{value:1}})
  vm.confirmSubmit()
  assert.match(dialogs[0].content,/乙/)
  dialogs[0].success({confirm:true})
  await tick()
  assert.deepEqual(calls,[{orderNo:'TEST-A',workshopId:8,progressStatus:'DONE',quantity:10,remark:''}])
})
test('服务器回查期间变更或已走新流程均不能继续旧报工',async()=>{
  for(const moved of [true,false]){
    let done
    const {vm,calls,dialogs}=report(()=>new Promise(resolve=>{done=resolve}))
    vm.confirmSubmit()
    dialogs[0].success({confirm:true})
    if(!moved) vm.departmentIndex=1
    done({kind:moved?'flow':'legacy',data:{orderNo:'TEST-A'}})
    await tick()
    assert.equal(calls.length,0)
    assert.equal(dialogs.at(-1).title,'提交失败')
  }
})

test('同号换单、单位变化或原工单标识丢失时必须重新核对',async()=>{
  const order={workorderId:100,orderNo:'TEST-A',unitName:'件',status:'CONFIRMED'}
  for(const changes of [{workorderId:101},{workorderId:null},{unitName:'套'}]){
    const {vm,calls,dialogs}=report(async()=>({kind:'legacy',data:{...order,...changes}}))
    vm.order={...order}
    vm.confirmSubmit()
    assert.match(dialogs[0].content,/TEST-A.*甲.*10 件/)
    dialogs[0].success({confirm:true})
    await tick()
    assert.equal(calls.length,0)
    assert.match(dialogs.at(-1).content,/重新确认/)
  }
  const {vm,calls,dialogs}=report(async()=>({kind:'legacy',data:{...order,workorderId:'100'}}))
  vm.order={...order}
  vm.confirmSubmit()
  dialogs[0].success({confirm:true})
  await tick()
  assert.deepEqual(calls,[{orderNo:'TEST-A',workorderId:100,workshopId:7,progressStatus:'DONE',quantity:10,remark:''}])
})
