<script setup>
import { computed, onBeforeUnmount, ref } from 'vue'
import { api } from '../api'

const path='/mes/mcp/grants'
const dialog=ref(), view=ref(null), busy=ref(''), error=ref(''), notice=ref('')
const owner=ref(''), serials=ref(''), hours=ref(1), tools=ref([]), issued=ref('')
const pending=ref(false), activeOnly=ref(false)
const root=(import.meta.env.VITE_API_BASE_URL || (import.meta.env.DEV ? '/dev-api' : '/prod-api')).replace(/\/$/,'')
const endpoint=window.location.origin+root+'/mcp/mes'
const selected=computed(()=>serials.value.trim().split(/[\s,，]+/).filter(Boolean))
const warning=computed(()=>{
  if (busy.value) return busy.value
  if (pending.value) return '上次操作结果待核，请先刷新授权记录。'
  if (!/^[1-9]\d{0,18}$/.test(owner.value)) return '请填有生产统筹或工单管理权限的账号编号。'
  const values=selected.value
  if (values.length<1 || values.length>20 || values.some(no=>!/^[1-9]\d{0,18}$/.test(no))) return '请填 1 至 20 个完整生产流水号。'
  if (new Set(values).size!==values.length) return '请去掉重复的流水号。'
  if (!tools.value.length) return '请勾选本次允许查询的内容。'
  return ''
})
let generation=0
function clear() {
  generation++
  issued.value=''
  notice.value=''
  view.value=null
  error.value=''
  busy.value=''
  tools.value=[]
  pending.value=false
  activeOnly.value=false
  owner.value=''
  serials.value=''
  hours.value=1
}
onBeforeUnmount(clear)
async function run(message,action,before,filter=activeOnly.value) {
  if (busy.value) return
  const n=++generation
  busy.value=message
  error.value=''
  notice.value=''
  issued.value=''
  try {
    if (action) {
      const response=await action()
      if (n!==generation) return
      if (response.data?.token) {
        issued.value=response.data.token
        notice.value='授权已签发，请立即保存到受信任客户端。关闭后无法再次查看。'
        tools.value=[]
        serials.value=''
      } else notice.value='已撤销，后续调用将被拒绝。'
    }
    const {data}=await api(path,{query:{before,activeOnly:filter||undefined}})
    if(n!==generation) return
    if (before) data.grants=[...view.value.grants,...data.grants]
    else pending.value=false
    activeOnly.value=filter
    view.value=data
  } catch(e) {
    if (n===generation && e.uncertain) pending.value=true
    if (n===generation) error.value=e.uncertain ? '结果未确认，请先刷新授权记录。未收到令牌时应撤销该条授权后再签发。' : e.message
  } finally {
    if (n===generation) busy.value=''
  }
}
function open() { clear(); dialog.value.showModal(); run('正在读取授权记录') }
function issue() {
  if(warning.value) return
  const body={ownerId:owner.value,hours:hours.value,serials:selected.value,tools:[...tools.value]}
  run('正在签发，请勿重复提交',()=>api(path,{method:'POST',body}))
}
function revoke(id) {
  if (window.confirm('确认立即撤销这条授权？使用它的客户端将无法继续查询。'))
    run('正在撤销授权',()=>api(path+'/'+id,{method:'DELETE'}))
}
</script>

<template>
  <button type="button" @click="open">只读查询授权</button>
  <Teleport to="body">
    <dialog ref="dialog" class="mcp-dialog" aria-label="只读查询授权" @close="clear">
      <div class="mcp-top"><h2>只读查询授权</h2><button type="button" @click="dialog.close()">关闭</button></div>
      <p>仅限受信任的 MCP 客户端。选择具体工单和查询内容。不能报工、写入或读取附件。</p>
      <code>{{ endpoint }}</code>
      <p v-if="error" role="alert">{{ error }}</p>
      <p v-if="notice" role="status">{{ notice }}</p>
      <div v-if="issued" class="mcp-once">
        <label>一次性显示的令牌<input :value="issued" readonly autocomplete="off" @focus="$event.target.select()"></label>
        <button @click="issued='';notice=''">我已保存，隐藏令牌</button>
      </div>
      <p v-if="busy" role="status" class="action-reason">{{ busy }}</p>
      <form v-if="view && !issued" @submit.prevent="issue">
        <div class="mcp-grid">
          <label>账号编号<input v-model.trim="owner" inputmode="numeric" maxlength="19" placeholder="管理员或已授权主管"></label>
          <label>有效期<select v-model="hours"><option v-for="n in [1,4,8,24]" :key="n" :value="n">{{ n }} 小时</option></select></label>
        </div>
        <button type="button" v-if="view.currentOwner" @click="owner=view.currentOwner">填入当前账号 #{{ view.currentOwner }}</button>
        <label>生产流水号<input v-model="serials" maxlength="420" autocomplete="off" placeholder="多个流水号用逗号或空格隔开"></label>
        <fieldset><legend>允许查询的内容</legend>
          <label v-for="(description,name) in view.tools" :key="name">
            <input v-model="tools" type="checkbox" :value="name">{{ description }}
          </label>
        </fieldset>
        <p>每条授权每分钟最多 {{ view.perMinute }} 次。账号停用、权限撤销或到期后失效。</p>
        <button type="submit" class="mcp-action" :disabled="!!warning">签发只读令牌</button>
        <small v-if="warning" class="action-reason">{{ warning }}</small>
      </form>
      <div class="mcp-top"><h3>授权记录</h3><button v-if="!issued" :disabled="!!busy" @click="run('正在刷新')">刷新</button></div>
      <template v-if="view">
        <button v-if="!issued" :disabled="!!busy" @click="run('正在刷新',null,null,!activeOnly)">{{ activeOnly ? '查看全部授权' : '只看生效中' }}</button>
        <p v-if="!view.grants.length">{{ activeOnly ? '当前无生效授权。' : '尚未签发授权。' }}</p>
        <article v-for="grant in view.grants" :key="grant.grantId">
          <div class="mcp-top"><strong>#{{ grant.grantId }} · {{ grant.ownerName || grant.ownerId }} · {{ grant.state }}</strong>
            <button v-if="grant.state==='生效中' && !issued" :disabled="!!busy || pending"
              :aria-describedby="busy || pending ? 'mcp-reason-'+grant.grantId : undefined" @click="revoke(grant.grantId)">撤销</button>
          </div>
          <small v-if="grant.state==='生效中' && !issued && (busy || pending)" :id="'mcp-reason-'+grant.grantId" class="action-reason">
            {{ busy || '上次操作结果未确认，请先刷新授权记录。' }}
          </small>
          <p>工单 {{ grant.serials }} · 到期 {{ grant.expiresAt }}</p>
          <small>{{ grant.tools.split(',').map(key=>view.tools[key]).join('、') }}</small>
        </article>
        <button v-if="view.before && !issued" :disabled="!!busy || pending" @click="run('正在读取更多授权',null,view.before)">加载更早的授权</button>
        <details><summary>最近 50 条调用和授权记录</summary>
          <p v-if="!view.audit.length">尚无记录。</p>
          <article v-for="row in view.audit" :key="row.auditId">
            {{ row.atTime }} · {{ row.grantId ? '授权 #'+row.grantId : '未授权请求' }} ·
            {{ view.tools[row.operation] || row.operation }} · {{ row.outcome }}
            <small v-if="row.reportDay">统计日期 {{ row.reportDay }}</small>
          </article>
        </details>
      </template>
    </dialog>
  </Teleport>
</template>

<style scoped>
.mcp-dialog{box-sizing:border-box;width:min(620px,96vw);max-height:90dvh;overflow:auto;padding:20px;color:#183f38;border:0;border-radius:14px;overflow-wrap:anywhere}
.mcp-dialog::backdrop{background:#0a292880}
.mcp-top,.mcp-grid{display:flex;align-items:center;justify-content:space-between;gap:10px}
.mcp-dialog h2,.mcp-dialog h3{margin:8px 0;font-size:18px}
.mcp-dialog label{display:block;flex:1;min-width:0;margin:9px 0;font-size:14px}
.mcp-dialog :is(select,button,input:not([type=checkbox])){font:inherit;color:inherit;border:1px solid #afc9c2;border-radius:8px;background:#fff;min-height:42px;padding:6px 10px}
.mcp-dialog :is(select,input:not([type=checkbox])){display:block;box-sizing:border-box;width:100%;margin-top:6px}
.mcp-dialog [type=checkbox]{margin:0 9px 0 0;width:18px;height:18px;vertical-align:middle;accent-color:#006b59}
.mcp-dialog fieldset{border:1px solid #d6e5e0;border-radius:10px}
.mcp-dialog p,.mcp-dialog small{display:block;font-size:14px;line-height:1.55;margin:6px 0}
.mcp-dialog [role=alert],.mcp-dialog .action-reason{color:#a82520}
.mcp-dialog .mcp-action{background:#006b59;color:#fff;border:0}
.mcp-dialog button:disabled{opacity:.62}
.mcp-dialog button:not(:disabled),.mcp-dialog summary{cursor:pointer}
.mcp-dialog article{border-top:1px solid #d6e5e0;padding:10px 0;font-size:14px}
.mcp-dialog details,.mcp-dialog form,.mcp-once{margin:14px 0}
.mcp-dialog code,.mcp-once{background:#ecf5f1;padding:10px;display:block;border-radius:8px}
</style>
