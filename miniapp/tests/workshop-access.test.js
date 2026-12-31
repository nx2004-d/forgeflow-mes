import test from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import * as auth from '../src/utils/auth.js'
import { feedbackStatus, formatQuantity } from '../src/utils/format.js'

const store = new Map()
globalThis.uni = {
  getStorageSync: key => store.get(key),
  setStorageSync: (key, value) => store.set(key, value),
  removeStorageSync: key => store.delete(key),
  showToast() {},
}
const profile = (roles, manager=false, userId=45) => ({
  user: { userId }, departments: [{departmentId: 20}],
  access: { roles, manager, canUseLots: true, canViewAlerts: true },
})
const login = data => auth.saveSession({...data, token: 'fixture'})

// Exercise the actual page refresh methods with a recording transport.
function page(name, get) {
  const source = readFileSync(new URL('../src/pages/'+name+'/index.vue', import.meta.url), 'utf8')
  const script = source.split('<script>')[1].split('</script>')[0]
    .replace(/^import [\s\S]*? from '[^']+'$/gm, '').replace('export default', 'return')
  const deps = {...auth, feedbackStatus, formatQuantity, get}
  const options = Function(...Object.keys(deps),script)(...Object.values(deps))
  const vm = {...options.data(), ...options.methods}
  for (const [key, getter] of Object.entries(options.computed || {}))
    Object.defineProperty(vm,key,{get:getter})
  return vm
}

test('专岗仅显示本岗工具，首页、工作台、个人页和部门页不拉取管理接口', async () => {
  const calls = []
  const get = async path => { calls.push(path); return { data: {} } }
  for (const role of ['stamping_operator','stamping_alloy_operator','stamping_other_operator',
    'packaging_qc_operator','shipping_operator','coloring_operator','printing_operator',
    'plating_operator','plating_manager','mould_intake']) {
    login(profile([role, 'department_manager'], true))
    const work = page('workbench', get)
    const departments = page('departments', get)
    await page('home', get).refreshPage()
    await work.refreshAccess()
    await page('profile', get).refreshProfile()
    await departments.loadDepartments()
    assert.deepEqual(calls, [], role)
    assert.deepEqual(work.productionTools.map(t => t.key), ['lots','alerts','scan','departments'])
    assert.deepEqual(departments.displayedDepartments, [{departmentId:20}])
    assert.equal(departments.access.manager, false)
  }
})

test('一般员工、主管和系统管理员保留现有首页与工作台能力', async () => {
  for (const data of [profile(['employee']),profile(['department_manager'],true),profile(['plating_operator'],true,1)]) {
    login(data)
    const calls = []
    const get = async path => { calls.push(path); return { data } }
    await page('home',get).refreshPage()
    assert.deepEqual(calls,['/badge/mini/me',data.access.manager ? '/badge/mini/manager/board' : '/badge/mini/recent'])
    assert.ok(page('workbench',get).productionTools.some(t => t.key==='flowQueue'))
  }
})

test('身份失效或刷新中途换为专岗，旧请求不能覆盖当前账号或继续查询', async () => {
  const previous = profile(['employee'])
  for (const result of [401,403,'changed']) {
    login(previous)
    const calls = []
    const home = page('home',async path => {
      calls.push(path)
      if (result==='changed') {
        login(profile(['packaging_qc_operator'],false,98))
        return {data:previous}
      }
      throw Object.assign(new Error('禁止访问'),{code:result})
    })
    await home.refreshPage()
    assert.deepEqual(calls,['/badge/mini/me'])
    if (result==='changed') {
      assert.equal(auth.getUser().userId,98)
      assert.ok(auth.getAccess().workshopOnly)
    }
  }
})
