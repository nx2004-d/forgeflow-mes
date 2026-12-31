<script setup>
import { computed, ref, watch } from 'vue'
import { coreNames, crafts, materials, groups, matchSheet, matchTemplate, templateExtras } from '../route-model'
import '../styles/production-routes.css'

const props = defineProps({ config:Object, sheet:Object, template:Boolean, disabled:Boolean, disabledReason:String })
const emit = defineEmits(['user-change'])
const spec = defineModel({ type:Object, required:true })
const addition = ref(''), department = ref(null), after = ref(''), error = ref('')
const detected = computed(() => matchSheet(props.sheet || {}))
const active = computed(() => !props.sheet || detected.value.relevant || spec.value.manual)
const complete = computed(() => typeof spec.value.print === 'boolean' && spec.value.craft && (props.template ? spec.value.method : spec.value.material))
const matched = computed(() => complete.value && matchTemplate(props.config?.templates || [], spec.value))
const sections = computed(() => groups(spec.value))
const positions = computed(() => sections.value.slice(0,-1))
const extras = computed(() => spec.value.extras || [])
const departments = computed(() => props.config?.departments || [])
const departmentName = id => departments.value.find(d => d.workshopId === id)?.name
const stale = computed(() => !props.template && matched.value && spec.value.templateId &&
  (matched.value.id !== spec.value.templateId || matched.value.version !== spec.value.templateVersion))

function rematch() {
  error.value = after.value = ''
  const t = matched.value
  if (props.template) {
    spec.value.extras = extras.value.filter(x => positions.value.some(p => p.code === x.afterCode))
    return
  }
  Object.assign(spec.value, { templateId:t?.id, templateVersion:t?.version, extras:templateExtras(t, spec.value.reuse) })
}
watch(detected, (next, previous) => {
  if (!props.sheet) return
  if (spec.value.manual) {
    if (next.print == null && previous && previous.print !== null) {
      spec.value.print = null
      rematch()
    }
    return
  }
  const fields = ['craft','material','print']
  if (fields.some(key => spec.value[key] !== next[key])) {
    for (const key of fields) spec.value[key] = next[key]
    rematch()
  }
}, { immediate:true })
watch(() => props.config, () => {
  if (!props.template && !spec.value.templateId) rematch()
}, { immediate:true })
function choose(kind) {
  if (props.sheet) spec.value.manual = true
  if (props.sheet && kind === 'craft' && spec.value.craft) emit('user-change', 'craft', spec.value.craft)
  else if (props.sheet && kind === 'material' && spec.value.material) emit('user-change', 'material', spec.value.material)
  else if (props.sheet && kind === 'print' && (spec.value.print === true || spec.value.print === false)) emit('user-change', 'print', spec.value.print)
  rematch()
}
function followSheet() {
  if (!props.sheet || props.disabled) return
  spec.value.manual = false
  const next = detected.value
  const fields = ['craft', 'material', 'print']
  for (const key of fields) if (spec.value[key] !== next[key]) spec.value[key] = next[key]
  rematch()
}
function insert() {
  const name = addition.value.trim()
  if (extras.value.length >= 30) { error.value='每份路线最多增加 30 道自定义工序。'; return }
  if (!name || coreNames.includes(name)) { error.value = '请填写自定义工序，核心工序由模板安排。'; return }
  if (!after.value || !department.value) { error.value = '请选择插入位置和接收部门。'; return }
  extras.value.push({afterCode:after.value, name, workshopId:department.value})
  addition.value = error.value = ''
}
function move(index, delta) {
  const items = extras.value
  const next = index + delta
  const pos = positions.value.findIndex(p => p.code === items[index].afterCode)
  if (items[next]?.afterCode === items[index].afterCode) items.splice(next,0,items.splice(index,1)[0])
  else if (positions.value[pos+delta]) items[index].afterCode = positions.value[pos+delta].code
  sortExtras()
}
function sortExtras() {
  const codes = positions.value.map(p => p.code)
  extras.value.sort((a,b) => codes.indexOf(a.afterCode) - codes.indexOf(b.afterCode))
}
function value() {
  if (!active.value) return null
  const s = spec.value
  if (props.sheet && (!Number.isSafeInteger(Number(props.sheet.quantity)) || Number(props.sheet.quantity) <= 0 || Number(props.sheet.quantity) > 2147483647)) {
    throw Error('请先核对开单数量，此路线需要正整数件数。')
  }
  if (s.print == null) throw Error('原单印刷要求有冲突，请明确选择是否印刷。')
  if (!complete.value) throw Error('请核实路线工艺和材料，再确认生产路线。')
  if (props.sheet && ((detected.value.craft && s.craft !== detected.value.craft) || (detected.value.material && s.material !== detected.value.material))) {
    throw Error('路线工艺或材料与原单不符，请核实原单并重新匹配。')
  }
  if (!props.template && !matched.value) throw Error('没有匹配的启用模板，请联系路线管理员核对。')
  if (stale.value) throw Error('路线模板已更新，请重新匹配并确认。')
  if (s.reuse && !s.mouldSerial?.trim()) throw Error('请填写历史模具流水号。')
  if (addition.value.trim()) throw Error('请插入填写的新工序，或清空工序名称。')
  if (extras.value.some(x => !departmentName(x.workshopId) || !positions.value.some(p => p.code === x.afterCode))) {
    throw Error('请检查自定义工序的接收部门和位置。')
  }
  sortExtras()
  const {craft,material,print,reuse,mouldSerial,templateId,templateVersion} = s
  return props.template ? {...s} : {craft, material, print:!!print, reuse:!!reuse, mouldSerial:reuse ? mouldSerial.trim() : '', templateId, templateVersion, extras:extras.value}
}
defineExpose({ value, followSheet })
</script>

<template>
<fieldset class="route-ui route-editor" :disabled="disabled">
  <small v-if="disabled" class="action-reason">{{ disabledReason }}</small>
  <div v-if="sheet" class="rt-line">
    <strong>生产路线</strong>
    <button v-if="!active" type="button" @click="spec.manual=true; rematch()">手动选择路线</button>
    <button v-else-if="spec.manual" type="button" @click="spec.manual=false; Object.assign(spec, detected); rematch()">按原单重新匹配</button>
  </div>
  <p v-if="!active">烤漆、仿珐琅按工艺和材料匹配路线，其他工艺沿用原流程。</p>
  <template v-else>
    <p v-if="sheet && (!complete || spec.manual)" class="rt-note">请核实工艺、材料和印刷要求。路线选择会同步更新上方「工艺 / 材料」中的对应内容，其他文字保持不变。</p>
    <div class="rt-grid">
      <label>路线工艺<select v-model="spec.craft" @change="choose('craft')"><option value="">请选择工艺</option><option v-for="c in crafts" :key="c">{{ c }}</option></select></label>
      <label v-if="template">制胚方式<select v-model="spec.method" @change="choose('method')"><option>压模</option><option>合金模</option></select></label>
      <label v-else>路线材料<select v-model="spec.material" @change="choose('material')"><option value="">请选择材料</option><option v-for="m in materials" :key="m">{{ m }}</option></select></label>
    </div>
    <div class="rt-buttons">
      <label v-if="(sheet && detected.print == null) || spec.print == null">核实印刷要求
        <select v-model="spec.print" @change="choose('print')"><option :value="null">原单有冲突，请选择</option><option :value="true">需要印刷</option><option :value="false">无需印刷</option></select>
      </label>
      <label v-else><input type="checkbox" v-model="spec.print" @change="choose('print')">需要印刷</label>
      <label v-if="!template"><input type="checkbox" v-model="spec.reuse" @change="choose('reuse')">使用已有模具</label>
    </div>
    <label v-if="spec.reuse">历史模具流水号<input v-model="spec.mouldSerial" maxlength="64"></label>
    <p v-if="complete && !template && !matched" class="rt-note">{{ config ? '没有对应的启用模板，请联系路线管理员。' : '等待加载路线模板…' }}</p>
    <div v-else-if="stale" class="rt-note">模板已更新，请重新核对。<button type="button" @click="rematch">重新匹配</button></div>
    <template v-else-if="complete">
      <div class="rt-line"><strong>路线预览</strong><span v-if="!template">{{ matched.name }}</span></div>
      <div class="rt-path">
        <template v-for="g in sections" :key="g.code">
          <span v-for="n in g.names" :key="n">{{ n }}</span>
          <template v-for="(x,i) in extras" :key="i"><span v-if="x.afterCode===g.code" class="rt-custom">{{ x.name }} · {{ departmentName(x.workshopId) }}</span></template>
        </template>
      </div>
      <details :open="extras.length > 0">
        <summary>调整自定义工序（{{ extras.length }}）</summary>
        <p>只可在工序组之间插入。修改路线选项后将重新匹配。</p>
        <div v-for="(x,i) in extras" :key="i" class="rt-line">
          <span>{{ x.name }} · {{ departmentName(x.workshopId) }}</span>
          <div class="rt-buttons">
            <button type="button" @click="move(i,-1)" :disabled="!i && x.afterCode===positions[0].code">上移</button>
            <button type="button" @click="move(i,1)" :disabled="i===extras.length-1 && x.afterCode===positions.at(-1).code">下移</button>
            <button type="button" @click="extras.splice(i,1)">删除</button>
            <small v-if="!disabled && !i && x.afterCode===positions[0].code" class="action-reason">已在最前，可下移或删除。</small>
            <small v-if="!disabled && i===extras.length-1 && x.afterCode===positions.at(-1).code" class="action-reason">已在最后，可上移或删除。</small>
          </div>
        </div>
        <div class="rt-grid">
          <label>插入位置<select v-model="after"><option value="">请选择位置</option><option v-for="g in positions" :key="g.code" :value="g.code">{{ g.names.at(-1) }}后</option></select></label>
          <label>接收部门<select v-model="department"><option :value="null">请选择部门</option><option v-for="d in departments" :key="d.workshopId" :value="d.workshopId">{{ d.name }}</option></select></label>
          <label>自定义工序<input v-model="addition" list="route-presets" maxlength="40"></label>
          <datalist id="route-presets"><option v-for="name in config?.presets" :key="name">{{ name }}</option></datalist>
          <button type="button" @click="insert(); sortExtras()">插入工序</button>
        </div>
        <p v-if="error" class="rt-note" role="alert">{{ error }}</p>
      </details>
    </template>
  </template>
</fieldset>
</template>
