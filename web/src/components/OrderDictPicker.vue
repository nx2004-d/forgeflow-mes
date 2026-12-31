<script setup>
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { appendInstructions, applySizeDirection, filterCandidates, formatThickness, parseTokens, toggleToken } from '../order-dict'

const props = defineProps({
  label: { type: String, required: true },
  categories: { type: Array, required: true },
  mode: { type: String, default: 'replace' },
  multiple: { type: Boolean, default: false },
  currentValue: { type: String, default: '' },
  disabled: { type: Boolean, default: false },
  disabledReason: String,
  maxlength: { type: Number, default: 500 },
  maxTags: { type: Number, default: 30 }
})
const emit = defineEmits(['update:currentValue', 'picked'])

const open = ref(false)
const keyword = ref('')
const activeIndex = ref(0)
const message = ref('')
const triggerRef = ref(null)
const panelRef = ref(null)
const searchRef = ref(null)
const panelStyle = ref({})
let frame = 0

const keepOpen = computed(() => props.multiple || props.mode === 'toggle' || props.mode === 'append')
const filtered = computed(() => filterCandidates(props.categories, keyword.value))
const expanded = ref(new Set())
const searchMode = computed(() => keyword.value.trim() !== '')
const customerList = computed(() => props.categories.length === 1 && props.categories[0].code === 'customer')
const groupedRows = computed(() => {
  const map = new Map()
  for (const entry of filtered.value) {
    const key = entry.category.code + '|' + (customerList.value ? '' : entry.item.group || '')
    if (!map.has(key)) {
      const group = entry.item.group
      const heading = group && group !== entry.category.name ? entry.category.name + ' · ' + group : entry.category.name
      map.set(key, { key, heading, items: [] })
    }
    map.get(key).items.push(entry)
  }
  return [...map.values()]
})
const autoExpand = computed(() => searchMode.value || customerList.value)
function isExpanded(key) {
  return autoExpand.value || expanded.value.has(key)
}
function toggleGroup(key) {
  if (autoExpand.value) return
  const next = new Set(expanded.value)
  if (next.has(key)) next.delete(key)
  else next.add(key)
  expanded.value = next
}
const rows = computed(() => {
  const output = []
  for (const group of groupedRows.value) {
    if (!isExpanded(group.key)) continue
    output.push(...group.items)
  }
  return output
})
const rowIndex = computed(() => {
  const map = new Map()
  rows.value.forEach((entry, index) => map.set(entry, index))
  return map
})
const selectedSet = computed(() => {
  if (props.mode !== 'toggle') return new Set()
  return new Set(parseTokens(props.currentValue, props.categories).filter(token => !token.custom && token.zh).map(token => token.zh))
})

function optionValue(row) {
  return row.category.code === 'thickness' ? formatThickness(row.item.zh) : row.item.zh
}
function isSelected(row) {
  const item = row.item
  const current = String(props.currentValue ?? '').trim()
  if (props.mode === 'toggle') return selectedSet.value.has(item.zh)
  if (props.mode === 'append') return current.includes(item.zh)
  if (props.mode === 'size') return false
  return current === optionValue(row)
}
function subOf(item) {
  if (item.en) return item.en
  return (item.aliases || []).join('、')
}
function schedulePosition() {
  if (frame) return
  frame = requestAnimationFrame(() => { frame = 0; positionPanel() })
}
function onViewportChange(event) {
  if (event && event.type === 'scroll' && panelRef.value && event.target && event.target.nodeType === 1 && panelRef.value.contains(event.target)) return
  schedulePosition()
}
function addListeners() {
  window.addEventListener('resize', onViewportChange)
  window.addEventListener('scroll', onViewportChange, true)
}
function removeListeners() {
  window.removeEventListener('resize', onViewportChange)
  window.removeEventListener('scroll', onViewportChange, true)
  if (frame) { cancelAnimationFrame(frame); frame = 0 }
}
function positionPanel() {
  if (!triggerRef.value || !window.matchMedia) return
  if (window.matchMedia('(max-width:600px)').matches) { panelStyle.value = {}; return }
  const rect = triggerRef.value.parentElement.getBoundingClientRect()
  const width = Math.min(Math.max(300, rect.width), 420, window.innerWidth - 16)
  const panelHeight = 360
  const left = Math.max(8, Math.min(rect.right - width, window.innerWidth - width - 8))
  const below = rect.bottom + 6
  const maxTop = Math.max(8, window.innerHeight - panelHeight - 8)
  const useBelow = below >= 8 && window.innerHeight - below >= 180
  const rawTop = useBelow ? below : rect.top - panelHeight - 6
  const top = Math.max(8, Math.min(rawTop, maxTop))
  panelStyle.value = { left: left + 'px', right: 'auto', top: top + 'px', width: width + 'px' }
}
function openPanel() {
  message.value = ''
  keyword.value = ''
  activeIndex.value = 0
  expanded.value = new Set()
  open.value = true
  addListeners()
  nextTick(() => {
    positionPanel()
    searchRef.value?.focus()
  })
}
function close() {
  if (!open.value) return
  open.value = false
  removeListeners()
}
function togglePanel() {
  if (props.disabled) return
  if (open.value) close()
  else openPanel()
}
function choose(row) {
  const item = row.item
  if (props.mode === 'replace') {
    emit('update:currentValue', optionValue(row))
    emit('picked', item)
    close()
    return
  }
  if (props.mode === 'size') {
    emit('update:currentValue', applySizeDirection(props.currentValue, item.zh))
    emit('picked', item)
    close()
    return
  }
  if (props.mode === 'append') {
    const next = appendInstructions(props.currentValue, item.zh)
    if (next === props.currentValue) { message.value = '该常用语已在说明中'; return }
    if (next.length > props.maxlength) { message.value = `已达字段上限 ${props.maxlength} 字`; return }
    message.value = ''
    emit('update:currentValue', next)
    emit('picked', item)
    return
  }
  const result = toggleToken(props.currentValue, item.zh, props.categories, { maxLength: props.maxlength, maxTags: props.maxTags })
  if (result.error) { message.value = result.error; return }
  message.value = ''
  if (result.value !== props.currentValue) emit('update:currentValue', result.value)
  emit('picked', item)
}
function onSearchKeydown(event) {
  if (event.isComposing || event.keyCode === 229) return
  const list = rows.value
  if (event.key === 'ArrowDown') {
    event.preventDefault()
    if (list.length) activeIndex.value = (activeIndex.value + 1) % list.length
  } else if (event.key === 'ArrowUp') {
    event.preventDefault()
    if (list.length) activeIndex.value = (activeIndex.value - 1 + list.length) % list.length
  } else if (event.key === 'Enter') {
    event.preventDefault()
    const row = list[activeIndex.value]
    if (row) choose(row)
  } else if (event.key === 'Escape') {
    event.preventDefault()
    close()
  } else if (event.key === 'Tab') {
    close()
  }
}
watch(() => props.disabled, value => { if (value) close() })
watch(activeIndex, () => {
  nextTick(() => {
    const active = panelRef.value?.querySelector('.dict-option.active')
    if (active && active.scrollIntoView) active.scrollIntoView({ block: 'nearest' })
  })
})
onBeforeUnmount(removeListeners)

defineExpose({ close })
</script>

<template>
<button ref="triggerRef" type="button" class="dict-trigger" :disabled="disabled" :aria-label="'打开' + label + '词典选项'" :title="disabled ? disabledReason : '打开' + label + '词典选项'" :aria-description="disabled ? disabledReason : undefined" aria-haspopup="listbox" :aria-expanded="open ? 'true' : 'false'" @click.stop="togglePanel">
  <small v-if="disabled" class="action-reason">锁定</small>
  <svg v-else viewBox="0 0 16 16" fill="none" aria-hidden="true"><path d="m4 6 4 4 4-4" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"/></svg>
</button>
<Teleport to="body">
  <div v-if="open" class="dict-layer" @mousedown.self="close">
    <div ref="panelRef" class="dict-panel" :style="panelStyle" role="dialog" :aria-label="label + '词典选项'" @mousedown.stop>
      <div class="dict-search-row">
        <input ref="searchRef" v-model="keyword" class="dict-search" type="text" :placeholder="customerList ? '搜索客户名称或编号' : '搜索' + label + '选项'" aria-label="搜索选项" @input="activeIndex = 0" @keydown="onSearchKeydown">
      </div>
      <div class="dict-list" role="listbox" :aria-multiselectable="keepOpen ? 'true' : undefined">
        <section v-for="group in groupedRows" :key="group.key" class="dict-section">
          <button v-if="!customerList" type="button" class="dict-group-toggle" :aria-expanded="isExpanded(group.key) ? 'true' : 'false'" @click="toggleGroup(group.key)">
            <span class="dict-group-title">{{ group.heading }}</span>
            <span class="dict-group-count">{{ group.items.length }}</span>
            <span class="dict-group-arrow" aria-hidden="true">▸</span>
          </button>
          <template v-if="isExpanded(group.key)">
            <button v-for="row in group.items" :key="row.category.code + '|' + row.item.zh" type="button" class="dict-option" :class="{ selected: isSelected(row), active: rowIndex.get(row) === activeIndex }" role="option" :aria-selected="isSelected(row) ? 'true' : 'false'" @click="choose(row)" @mouseenter="activeIndex = rowIndex.get(row)">
              <span class="dict-option-main">
                <span class="dict-option-zh">{{ row.item.zh }}</span>
                <span v-if="subOf(row.item)" class="dict-option-sub">{{ subOf(row.item) }}</span>
              </span>
              <span v-if="customerList && row.item.customerNumber && row.item.customerNumber !== row.item.zh" class="dict-customer-number">{{ row.item.customerNumber }}</span>
              <span v-if="isSelected(row)" class="dict-option-check" aria-hidden="true">✓</span>
            </button>
          </template>
        </section>
        <p v-if="!groupedRows.length" class="dict-empty">没有匹配的选项，可直接在上方输入框填写。</p>
      </div>
      <div class="dict-foot">
        <span v-if="message" class="dict-message" role="status">{{ message }}</span>
        <span v-else class="dict-tip">{{ mode === 'append' ? '点击常用语会在末尾追加，不覆盖原文。' : mode === 'toggle' ? '点击选项追加或取消，已选 ' + selectedSet.size + ' 项' : mode === 'size' ? '示例：圆 25mm、上下 30mm、最大尺寸 40mm' : '也可以直接在上方填写，选择不会改动其他文字' }}</span>
        <button v-if="keepOpen" type="button" class="dict-done" @click="close">完成</button>
      </div>
    </div>
  </div>
</Teleport>
</template>

<style scoped>
.dict-trigger{flex:none;display:inline-flex;align-items:center;justify-content:center;width:34px;min-height:34px;border:0;border-radius:5px;background:transparent;padding:0;margin:3px 3px 3px 0;color:#52786b;cursor:pointer;transition:background .15s,color .15s}
.dict-trigger svg{width:18px;height:18px;flex:none;transition:transform .15s}
.dict-trigger:hover:not(:disabled),.dict-trigger[aria-expanded="true"]{background:#e1f0e7;color:#0f5744}
.dict-trigger[aria-expanded="true"] svg{transform:rotate(180deg)}
.dict-trigger:active:not(:disabled){background:#d1e9dc}
.dict-trigger:focus-visible{outline:2px solid #8bc9ae;outline-offset:-2px}
.dict-trigger:disabled{opacity:.45;cursor:not-allowed}
.dict-layer{position:fixed;inset:0;z-index:3000}
.dict-panel{position:fixed;z-index:3001;display:flex;flex-direction:column;background:#fff;border:1px solid #d9e5e0;border-radius:12px;box-shadow:0 14px 38px rgba(17,45,43,.2);overflow:hidden;max-height:360px}
.dict-search-row{padding:10px 12px 9px;border-bottom:1px solid #edf3f0}
.dict-search{width:100%;box-sizing:border-box;border:1px solid #d9e4df;border-radius:8px;background:#fff;color:#243d36;padding:8px 11px;font-size:13px;line-height:1.4;outline:none}
.dict-search:focus{border-color:#2d816c;box-shadow:0 0 0 3px rgba(45,129,108,.13)}
.dict-list{overflow-y:auto;overscroll-behavior:contain;scrollbar-width:thin;scrollbar-color:#c5d9d0 transparent;padding:6px 6px 8px;flex:1;min-height:0;-webkit-overflow-scrolling:touch}
.dict-section + .dict-section{border-top:1px solid #eef4f1;margin-top:4px;padding-top:4px}
.dict-section .dict-option{padding-left:12px}
.dict-group-toggle{display:flex;align-items:center;gap:8px;width:100%;border:0;background:transparent;padding:9px 10px;margin:0;border-radius:7px;text-align:left;cursor:pointer;color:#365b50;font:inherit;font-size:12px;font-weight:600;line-height:1.4}
.dict-group-toggle:hover{background:#f2f9f5}
.dict-group-toggle:focus-visible{outline:2px solid #8bc9ae;outline-offset:-2px}
.dict-group-title{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.dict-group-count{flex-shrink:0;min-width:20px;height:18px;padding:0 6px;display:inline-flex;align-items:center;justify-content:center;border-radius:999px;background:#edf5f1;color:#6d867d;font-size:11px;font-weight:600}
.dict-group-arrow{flex-shrink:0;color:#7d978e;font-size:11px;line-height:1;transition:transform .15s ease}
.dict-group-toggle[aria-expanded="true"] .dict-group-arrow{transform:rotate(90deg)}
.dict-option{display:flex;align-items:center;justify-content:space-between;gap:10px;width:100%;min-height:38px;border:0;background:transparent;padding:7px 10px;border-radius:7px;text-align:left;cursor:pointer;color:#243d36;font-size:13px;line-height:1.4}
.dict-option:hover,.dict-option.active{background:#eef7f2}
.dict-option.selected{background:#f1f9f4}
.dict-option.selected .dict-option-zh{color:#145d52;font-weight:600}
.dict-option-main{min-width:0;display:flex;flex-direction:column;gap:1px}
.dict-option-zh{font-size:13px}
.dict-option-sub{font-size:11.5px;color:#7a908a;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.dict-option-check{color:#145d52;font-weight:700;font-size:13px;flex-shrink:0}
.dict-customer-number{margin-left:auto;color:#52786b;background:#edf5f1;border-radius:5px;padding:3px 7px;font-size:12px;max-width:45%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.dict-empty{margin:0;padding:18px 10px;text-align:center;color:#718096;font-size:12.5px}
.dict-foot{display:flex;align-items:center;justify-content:space-between;gap:8px;padding:9px 12px;border-top:1px solid #edf3f0;background:#fbfdfc}
.dict-tip,.dict-message{font-size:11.5px;line-height:1.5;color:#718096}
.dict-message{color:#b24a3a}
.dict-done{border:1px solid #b8d5c7;background:#f3faf6;color:#175e4a;border-radius:7px;padding:5px 14px;font-size:12px;font-weight:600;cursor:pointer;flex-shrink:0}
.dict-done:hover{background:#e8f5ed}
@media (max-width:600px){
  .dict-layer{background:rgba(17,45,43,.28)}
  .dict-panel{left:0;right:0;bottom:0;top:auto;width:auto;max-height:60vh;border-radius:14px 14px 0 0;border-left:0;border-right:0;border-bottom:0}
  .dict-option{min-height:44px}
  .dict-trigger{width:44px;min-height:44px;margin:2px 2px 2px 0}
}
</style>
