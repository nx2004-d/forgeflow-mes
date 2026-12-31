<script setup>
import { ref, watch, onMounted, onBeforeUnmount } from 'vue'
import { api } from '../api'
import { crafts, materials, printMethods, serialError, showSequence, stages } from '../order-execution'
import { validateSheet } from '../order-model'

const props = defineProps({ body:Object, reorder:Boolean, locked:Boolean, reason:String })
const emit = defineEmits(['picked'])
const model = defineModel({type:Object,required:true})
const editSets = ref(false)
const options = ref({}), optionsError = ref(''), routeError = ref(''), preview = ref(), checking = ref(false)
let timer, request
async function loadOptions() {
  optionsError.value = ''
  try { options.value = (await api('/mes/orders/execution/options')).data }
  catch (err) { optionsError.value = err.message }
}
async function check(body) {
  const current = request = new AbortController()
  try {
    const {data} = await api('/mes/orders/execution/preview',{method:'POST',body,signal:current.signal})
    if (!current.signal.aborted) preview.value = data
  } catch (err) {
    if (!current.signal.aborted) routeError.value = err.message
  } finally { if (!current.signal.aborted) checking.value = false }
}
function reset() {
  clearTimeout(timer)
  request?.abort()
}
function schedule() {
  reset()
  checking.value = false
  if (props.locked) return
  preview.value = null
  routeError.value = ''
  if (!props.body || validateSheet(props.body.productionSheet || {}) || (props.body.serialNo && serialError(props.body.serialNo))) return
  checking.value = true
  timer = setTimeout(() => check(props.body),300)
}
watch(() => [props.body,props.locked],schedule,{immediate:true,deep:true})
onMounted(loadOptions)
onBeforeUnmount(reset)
</script>

<template>
  <section class="execution-fields" aria-label="工序选择">
    <h2 v-if="!$slots.order">工艺与生产路线</h2>
    <small v-if="locked && !$slots.order" class="action-reason">{{ reason || '请等待当前操作完成。' }}</small>
    <p v-if="optionsError" role="alert">{{ optionsError }} <button type="button" @click="loadOptions">重试读取人员</button></p>
    <slot name="order" :sales="options.sales" />
    <fieldset :disabled="locked">
      <div class="details">
        <label v-if="!$slots.order">业务员<select aria-label="业务员" v-model="model.salesUserId">
          <option :value="undefined">请选择</option>
          <option v-for="person in options.sales" :key="person.userId" :value="person.userId">{{ person.name }}</option>
        </select></label>
        <label>主工艺<select aria-label="主工艺" v-model="model.craft" @change="emit('picked','craft',model.craft)">
          <option value="">待核</option><option v-for="name in crafts" :key="name">{{ name }}</option>
        </select></label>
        <label>制胚材料<select aria-label="制胚材料" v-model="model.material" @change="emit('picked','material',model.material)">
          <option value="">待核</option><option v-for="name in materials" :key="name">{{ name }}</option>
        </select></label>
      </div>
      <small v-if="options.sales && !options.sales.length" class="action-reason">没有可选业务员，请管理员在员工与部门中添加已启用的业务员账号。</small>
      <p v-if="!$slots.order">逐项确认需要的工序。未确认的项目可先留待核对。</p>
      <div class="choices">
        <div v-for="(label,key) in stages" :key="key" class="switch" role="group" :aria-label="label">
          <strong>{{ label }}</strong>
          <button v-for="[value,title] in [[true,'需要'],[false,'不需要'],[null,'待核']]" :key="title"
            type="button" :aria-pressed="(model[key] ?? null)===value" @click="model[key]=value">{{ title }}</button>
        </div>
      </div>
      <div class="details">
        <label v-if="showSequence(model)">电镀与上色顺序<select aria-label="电镀与上色顺序" v-model="model.sequence">
          <option :value="undefined">请核对先后顺序</option><option value="PLATE_FIRST">先电镀后上色</option><option value="COLOR_FIRST">先上色后电镀</option>
        </select></label>
        <label v-if="model.craft?.includes('3D')">立体图核对<select aria-label="立体图核对" v-model="model.artwork3d">
          <option :value="undefined">待核</option><option :value="true">已核对</option><option :value="false">尚未核对</option>
        </select></label>
        <template v-if="model.blank">
          <label>刻模人员<select aria-label="刻模人员" v-model="model.mouldUserId">
            <option :value="undefined">请选择</option>
            <option v-for="person in options.mould" :key="person.userId" :value="person.userId">{{ person.name }}</option>
          </select></label>
          <div v-if="model.mouldCount===1 && !editSets" class="check" style="flex-wrap:wrap">
            模具 1 套<button type="button" @click="editSets=true">改为多套</button>
          </div>
          <label v-else>模具套数（不是产品件数）<input aria-label="模具套数" type="number" v-model.number="model.mouldCount" min="1" step="1" inputmode="numeric" /></label>
          <label v-if="reorder" class="check"><input type="checkbox" v-model="model.reuse">申请刻模部门核旧模</label>
        </template>
        <label v-if="model.plating">指定电镀厂<input v-model="model.platingFactory" maxlength="100"></label>
        <label v-if="model.coloring">上色颜色与色号<input v-model="model.colorNote" maxlength="500"></label>
        <template v-if="model.print">
          <label>实际印刷人<input aria-label="实际印刷人" v-model="model.printOperator" maxlength="64" placeholder="填写印刷人员"></label>
          <label>印刷工艺<select aria-label="印刷工艺" v-model="model.printMethod"><option :value="undefined">请选择</option><option v-for="name in printMethods" :key="name">{{name}}</option></select></label>
          <label>印刷颜色与色号<input v-model="model.printColorNote" maxlength="500"></label>
        </template>
        <template v-if="model.sample">
          <label>打样件数<input type="number" v-model.number="model.sampleQuantity" min="1" step="1" inputmode="numeric"></label>
          <label>客户确认方式<select aria-label="客户确认方式" v-model="model.confirmation"><option :value="undefined">请选择</option><option value="STAGED">分阶段确认</option><option value="FINAL">最终统一确认</option></select></label>
        </template>
      </div>
    </fieldset>
    <div class="execution-preview" role="status">
      <h3>路线预览 <span v-if="preview?.phase">{{ preview.phase==='SAMPLE' ? '先做样品' : '大货' }}</span></h3>
      <small v-if="!body">填写产品后自动预览</small>
      <small v-else-if="checking">正在核对生产路线…</small>
      <p v-if="routeError" role="alert">{{ routeError }} <button type="button" @click="schedule">重新预览</button></p>
      <ol v-if="preview?.route?.length" class="rt-path"><li v-for="item in preview.route" :key="item.code">{{item.name}}</li></ol>
      <ul v-if="preview?.issues?.length" class="action-reason"><li v-for="item in preview.issues" :key="item">{{ item }}</li></ul>
    </div>
  </section>
</template>

<style scoped>
.execution-fields { color:#183d32; font-size:14px; min-width:0; overflow-wrap:anywhere }
h2,h3,p,fieldset { margin:0 }
h2 { font-size:17px }
h3 { font-size:15px }
h3 span { margin-left:6px; color:#14604a; font-size:13px }
fieldset { padding:0; border:0; min-width:0 }
fieldset, .execution-fields { display:grid; gap:12px }
.details,.choices { display:grid; grid-template-columns:repeat(auto-fit,minmax(min(225px,100%),1fr)); gap:9px 14px }
.details:empty { display:none }
label { display:grid; gap:5px; min-width:0 }
input,select,button { border:1px solid #bed0c8; border-radius:6px; min-width:0; min-height:40px; padding:5px 8px; color:inherit; font:inherit; background:#fff; box-sizing:border-box }
input,select { width:100% }
.check { display:flex; align-items:center; align-self:end; min-height:40px }
.check input { width:18px; accent-color:#185b47 }
button { cursor:pointer }
.switch { display:grid; align-items:center; grid-template-columns:45px 1fr 1.25fr 1fr; gap:3px }
.switch button { padding-inline:3px }
[aria-pressed=true] { color:white; background:#14604a; border-color:#14604a }
[aria-pressed=true]:last-child { color:#764b12; background:#fcf1dc; border-color:#ddc08d }
:disabled { opacity:.65; cursor:default }
fieldset:disabled { opacity:1 }
.execution-preview { padding:12px; background:#f2f7f4; border-left:3px solid #14604a }
.rt-path { display:flex; flex-wrap:wrap; gap:5px; list-style:none; padding:0; margin:8px 0 }
.rt-path li:not(:last-child)::after { content:' →'; color:#638273 }
ul { margin:8px 0 0; padding-left:18px }
[role=alert] { color:#a02f20 }
@media (min-width:360px) and (max-width:600px) {
  .details { grid-template-columns:repeat(2,minmax(0,1fr)); gap:10px }
  .execution-fields:not(.order-entry) .details:first-child label:first-child { grid-column:1/-1 }
  .details label { font-size:13px; align-content:end }
  .details input,.details select { min-height:42px; padding-inline:6px }
  fieldset,.execution-fields { gap:10px }
}
/* 开单页与订单详情共用工序选择，紧凑布局只用于开单。 */
.order-entry { container-type:inline-size }
.order-entry label { font-size:13px; font-weight:600; color:#36534c }
.order-entry :is(input,select) { font-weight:400; height:42px; border-color:#d9e4df }
.order-entry .details:first-child { grid-template-columns:repeat(2,minmax(0,1fr)) }
.order-entry .choices { grid-template-columns:repeat(auto-fit,minmax(min(240px,100%),1fr)); gap:8px 14px }
.order-entry .switch { grid-template-columns:46px 1fr 1.25fr 1fr; gap:0; font-size:13px }
.order-entry .switch button { border-radius:0; border-color:#d9e4df }
.order-entry .switch button:first-of-type { border-radius:7px 0 0 7px }
.order-entry .switch button:last-child { border-radius:0 7px 7px 0 }
.order-entry .switch button + button { margin-left:-1px }
.order-entry .switch button:focus-visible { z-index:1; outline:2px solid #14604a }
.order-entry .switch [aria-pressed=true] { font-weight:600; border-color:transparent }
.order-entry .execution-preview { border-radius:0 7px 7px 0; padding:10px 12px }
.order-entry .execution-preview h3 { display:inline; margin-right:10px; font-size:14px }
.order-entry .execution-preview small { color:#507264 }
@container (min-width: 710px) {
  .order-entry .choices { grid-template-columns:repeat(5,minmax(0,1fr)); gap:12px }
  .order-entry .switch { grid-template-columns:1fr 1.25fr 1fr; row-gap:5px }
  .order-entry .switch strong { grid-column:1/-1 }
}
@container (max-width: 340px) {
  .order-entry .details:first-child { gap:10px }
  .order-entry :is(select,input),.order-entry .switch button { min-height:44px }
}
</style>
