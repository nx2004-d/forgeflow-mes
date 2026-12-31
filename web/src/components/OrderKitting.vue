<script setup>
import { computed, nextTick, onMounted, ref } from 'vue'
import { api } from '../api'
import { useSession } from '../session'
import { formatMinute } from '../format-minute'
import { operationJournal } from '../operations'
import { actions, substitution, quantity, state, start, problem } from '../order-kitting'

const props = defineProps({ orderId:{ type:[Number,String], required:true } })
const emit = defineEmits(['changed'])
const path = '/mes/operations/kitting/' + encodeURIComponent(props.orderId)
const journal = operationJournal(sessionStorage, useSession().user.userId, 'kitting-' + props.orderId)
const data = ref(null), busy = ref(false), error = ref(''), notice = ref('')
const retry = ref(journal.read()), form = ref(null), editor = ref(null), chosen = ref(null)
const locked = computed(() => busy.value || !!retry.value)
const reason = computed(() => form.value ? problem(form.value) : '')
const unused = computed(() => {
  const linked = new Set(data.value?.items.map(row => row.bomLineId))
  return data.value?.bom.filter(b => !linked.has(b.bomLineId)) || []
})
const history = computed(() => (data.value?.events || []).map(e => ({ ...e, item:JSON.parse(e.snapshot) })))

async function load() {
  if (busy.value) return
  busy.value = true
  error.value = notice.value = ''
  try { data.value = (await api(path)).data; form.value = null }
  catch (e) { error.value = e.message }
  finally { busy.value = false }
}
onMounted(load)

async function begin(action,item) {
  chosen.value = item
  form.value = start(action,item)
  error.value = notice.value = ''
  await nextTick()
  editor.value?.scrollIntoView({block:'nearest'})
}

async function save() {
  if (busy.value || (!retry.value && (!form.value || reason.value))) return
  busy.value = true
  error.value = notice.value = ''
  try {
    if (!retry.value) journal.prepare(path,form.value)
    const result = await journal.send((url,{method,body:{operationId,...fields}}) => {
      if (url !== path || method !== 'POST') throw new Error('原操作与本工单不符，请刷新核对')
      return api(path,{method,body:{...fields,requestId:operationId}})
    })
    data.value = result.data
    form.value = null
    notice.value = '已保存，可在变更记录查看凭证。'
    emit('changed')
  } catch (e) { error.value = e.message }
  finally { retry.value = journal.read(); busy.value = false }
}
</script>

<template>
  <section class="kitting">
    <div class="buttons">
      <strong>物料齐套</strong>
      <button type="button" :disabled="busy" @click="load">刷新</button>
      <button v-if="data && !data.readOnly && !form && !retry" type="button" :disabled="busy" @click="begin('create')">新增需求</button>
    </div>
    <small>账面库存按物料编号和单位查询，含冻结库存。本单实测单独登记，不占用或扣减库存。</small>
    <p v-if="error" class="warn" role="alert">{{ error }}</p>
    <p v-if="busy || notice" role="status" :class="{'action-reason':busy}">{{ busy ? '正在处理齐套记录，请稍候。' : notice }}</p>
    <p v-if="retry" class="warn">上次{{ actions[retry.body.action] }}结果待核实，请重试原操作。
      <button type="button" :disabled="busy" @click="save">重试原操作</button>
    </p>
    <form v-if="form && !retry" ref="editor" @submit.prevent="save">
      <fieldset :disabled="locked">
        <legend>{{ actions[form.action] }} · {{ chosen?.material || '手工登记' }}</legend>
        <template v-if="form.action==='create'">
          <label>物料名称及规格<input v-model.trim="form.material" maxlength="255" :readonly="!!form.bomLineId"></label>
          <label>物料编号（选填，查库存用）<input v-model.trim="form.materialCode" maxlength="64" :readonly="!!form.bomLineId"></label>
          <label>单位<input v-model.trim="form.unit" maxlength="64" :readonly="!!form.bomLineId"></label>
        </template>
        <template v-if="'owner' in form">
          <label>需求量<input v-model.trim="form.requiredQty" inputmode="decimal" maxlength="17"></label>
          <label>跟进责任人<input v-model.trim="form.owner" maxlength="64"></label>
        </template>
        <template v-if="form.action==='verify'">
          <label>本单实测总量（{{ chosen.unit }}）<input v-model.trim="form.confirmedQty" inputmode="decimal" maxlength="17"></label>
          <label>本项实际总额（元，空为未知）<input v-model.trim="form.actualCost" inputmode="decimal" maxlength="15"></label>
        </template>
        <template v-if="form.action==='apply'">
          <label>替代物料（同单位 {{ chosen.unit }}）<input v-model.trim="form.substitute" maxlength="255"></label>
          <label>替代编号（选填）<input v-model.trim="form.substituteCode" maxlength="64"></label>
          <label>原料适用批次范围<input v-model.trim="form.oldScope" maxlength="255"></label>
          <label>新料适用批次范围<input v-model.trim="form.newScope" maxlength="255"></label>
        </template>
        <p v-if="form.action==='approve'" class="warn">本行将改用 {{ chosen.substitute }}（{{ chosen.newScope }}），原实测和成本仅保留在履历中，请重新确认。</p>
        <label>依据或来源凭证<textarea v-model.trim="form.evidence" maxlength="500" rows="2" placeholder="填写单据号、实测依据或审批说明"></textarea></label>
        <small v-if="reason" class="warn action-reason">{{ reason }}</small>
        <div class="buttons">
          <button type="submit" :disabled="!!reason || locked">{{ actions[form.action] }}</button>
          <button type="button" @click="form=null">取消</button>
        </div>
      </fieldset>
    </form>
    <template v-if="data">
      <p v-if="data.readOnly" class="warn">历史未启用或已取消的工单仅供查看。</p>
      <p v-if="!data.items.length" class="warn">尚未建立需求清单，齐套情况未知。</p>
      <details v-if="data.bom.length" :open="!!unused.length">
        <summary>工单 BOM · 另有 {{ unused.length }} 项未登记</summary>
        <small v-if="busy && !data.readOnly && unused.length && !form && !retry" class="action-reason">正在核对物料，请稍后登记。</small>
        <article v-for="b in data.bom" :key="b.bomLineId">
          {{ b.material }} {{ b.materialCode }} {{ b.specification }} · 预计 {{ quantity(b.requiredQty) }} {{ b.unit }} · 账面 {{ quantity(b.ledgerQty) }}
          <button v-if="!data.readOnly && unused.includes(b) && !form && !retry" type="button" :disabled="busy" @click="begin('create',b)">核对并登记</button>
        </article>
      </details>
      <article v-for="row in data.items" :key="row.id">
        <div class="buttons">
          <strong>{{ row.material }} {{ row.materialCode }}</strong>
          <b :class="{warn:state(row)!=='数量已足'}">{{ state(row) }}</b>
        </div>
        <p>需求 {{ quantity(row.requiredQty) }} {{ row.unit }} · 实测 {{ quantity(row.confirmedQty) }} · 账面 {{ quantity(row.ledgerQty) }}</p>
        <p>责任人 {{ row.owner }} · 实际总额 {{ row.actualCost == null ? '未知' : row.actualCost+' 元' }}</p>
        <p v-if="row.substitute">{{ substitution[row.substitutionStatus] }} · {{ row.substitute }} {{ row.substituteCode }}<br>原批次 {{ row.oldScope }} → 新批次 {{ row.newScope }}</p>
        <div v-if="!data.readOnly && !form && !retry" class="buttons">
          <button v-for="act in (row.substitutionStatus==='PENDING' ? ['approve','reject'] : ['verify','revise','apply'])"
            :key="act" type="button" :disabled="busy" @click="begin(act,row)">{{ actions[act] }}</button>
          <small v-if="busy" class="action-reason">正在更新记录，请稍候。</small>
        </div>
      </article>
      <details v-if="history.length">
        <summary>变更记录与凭证（{{ history.length }}）</summary>
        <article v-for="e in history" :key="e.lineId+'-'+e.revision">
          <strong>{{ actions[e.action] }} · {{ e.item.material }} {{ e.item.materialCode }}</strong>
          <p>{{ formatMinute(e.createdAt) }} · {{ e.actor }} · 第 {{ e.revision }} 版</p>
          <p>责任人 {{ e.item.owner }} · 需求 {{ quantity(e.item.requiredQty) }} {{ e.item.unit }} · 实测 {{ quantity(e.item.confirmedQty) }} · 成本 {{ e.item.actualCost ?? '未知' }}</p>
          <p v-if="e.action==='apply'">申请改用 {{ e.item.substitute }} {{ e.item.substituteCode }}，{{ e.item.oldScope }} → {{ e.item.newScope }}</p>
          <p>凭证 {{ e.evidence }}</p>
        </article>
      </details>
    </template>
  </section>
</template>

<style scoped>
.kitting { display:grid; gap:10px; min-width:0; overflow-wrap:anywhere; font-size:14px; line-height:1.55 }
.buttons { display:flex; gap:8px; align-items:center; flex-wrap:wrap }
article, fieldset { min-width:0; margin:0; padding:12px; border:1px solid #dce4ec; border-radius:10px; background:#fff }
fieldset, label { display:grid; gap:6px }
p { margin:4px 0 }
summary { cursor:pointer; padding:6px 0 }
input, textarea, button { font:inherit; min-height:40px; padding:6px 10px; border-radius:7px; border:1px solid #b6c6d4; background:white; color:inherit }
input, textarea { width:100%; box-sizing:border-box; min-width:0; font-size:16px }
button { cursor:pointer; color:#115577; font-weight:600 }
button[type=submit] { background:#105d76; color:#fff }
button:disabled { opacity:.58; cursor:wait }
.warn { color:#b42524; font-size:13px }
</style>
