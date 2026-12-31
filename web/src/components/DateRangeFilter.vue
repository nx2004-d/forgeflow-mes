<script setup>
import { computed, ref, useId } from 'vue'
import { Calendar } from '@element-plus/icons-vue'
import { factoryDay } from '../production-operations'
import { calendarCells, calendarMonth, dateRange, rangeCaption, shiftCalendarDays } from '../filter-dates'

const props = defineProps({
  modelValue: Object,
  label: { type: String, required: true },
  disabled: Boolean
})
const emit = defineEmits(['update:modelValue'])
const titleId = useId()
const reasonId = titleId + '-unavailable'
const dialog = ref(null)
const today = ref(factoryDay())
const draft = ref(dateRange())
const month = ref(calendarMonth(today.value))
const selectingEnd = ref(false)
const open = ref(false)
const cells = computed(() => calendarCells(month.value))
const monthTitle = computed(() => month.value.slice(0, 4) + '年' + Number(month.value.slice(5, 7)) + '月')
const active = computed(() => !!dateRange(props.modelValue).dateFrom)
const previousAllowed = computed(() => month.value > '1000-01-01')
const nextAllowed = computed(() => month.value < '9999-12-01')
const weeks = ['日', '一', '二', '三', '四', '五', '六']
const shortcuts = [['今天', 0, 0], ['昨天', -1, -1], ['近7天', -6, 0], ['不限', null, null]]

function show() {
  today.value = factoryDay()
  draft.value = dateRange(props.modelValue)
  month.value = calendarMonth(draft.value.dateFrom || today.value)
  selectingEnd.value = false
  dialog.value.showModal()
  open.value = true
}
function dismiss() {
  dialog.value.close()
  open.value = false
}
function choose(iso) {
  if (selectingEnd.value) {
    const first = draft.value.dateFrom
    const [dateFrom, dateTo] = [first, iso].sort()
    draft.value = { dateFrom, dateTo }
  } else {
    draft.value = { dateFrom: iso, dateTo: iso }
  }
  selectingEnd.value = !selectingEnd.value
}
function chooseShortcut(start, end) {
  draft.value = start === null
    ? dateRange()
    : { dateFrom: shiftCalendarDays(today.value, start), dateTo: shiftCalendarDays(today.value, end) }
  month.value = calendarMonth(draft.value.dateFrom || today.value)
  selectingEnd.value = false
}
function apply() {
  const range = dateRange(draft.value)
  dismiss()
  emit('update:modelValue', range)
}
</script>

<template>
  <button class="date-range-trigger" type="button" :class="{ 'is-active': active }"
    :aria-label="label" :title="disabled?'当前正在处理，请稍候':label" aria-haspopup="dialog" :aria-expanded="open"
    :aria-describedby="disabled?reasonId:undefined" :disabled="disabled" @click="show">
    <Calendar aria-hidden="true" />
    <small v-if="disabled" :id="reasonId" class="action-reason date-range-sr">当前正在处理，请稍候。</small>
  </button>
  <Teleport to="body">
    <dialog ref="dialog" class="date-range-sheet" :aria-labelledby="titleId"
      @close="open = false" @click.self="dismiss">
      <section>
        <header>
          <h2 :id="titleId">{{ label }}</h2>
          <button class="date-range-close" type="button" aria-label="关闭日历" autofocus @click="dismiss">×</button>
        </header>
        <div class="date-range-shortcuts" aria-label="快捷日期">
          <button v-for="[text, start, end] in shortcuts" :key="text" type="button"
            @click="chooseShortcut(start, end)">{{ text }}</button>
        </div>
        <nav class="date-range-month" aria-label="切换月份">
          <button v-if="previousAllowed" type="button" aria-label="上个月" @click="month = calendarMonth(month, -1)">‹</button>
          <span v-else aria-hidden="true"></span>
          <strong aria-live="polite">{{ monthTitle }}</strong>
          <button v-if="nextAllowed" type="button" aria-label="下个月" @click="month = calendarMonth(month, 1)">›</button>
          <span v-else aria-hidden="true"></span>
        </nav>
        <div class="date-range-grid">
          <small v-for="week in weeks" :key="week">{{ week }}</small>
          <template v-for="cell in cells" :key="cell.key">
            <button v-if="cell.iso" type="button" :aria-label="cell.iso"
              :aria-current="cell.iso === today ? 'date' : undefined"
              :aria-pressed="cell.iso === draft.dateFrom || cell.iso === draft.dateTo"
              :class="{ 'is-in-range': cell.iso > draft.dateFrom && cell.iso < draft.dateTo }"
              @click="choose(cell.iso)">{{ cell.day }}</button>
            <span v-else aria-hidden="true"></span>
          </template>
        </div>
        <footer>
          <output aria-live="polite">{{ rangeCaption(draft, today) }}</output>
          <button class="date-range-apply" type="button" @click="apply">应用日期</button>
        </footer>
      </section>
    </dialog>
  </Teleport>
</template>

<style scoped>
button.date-range-trigger {
  --date-trigger-size:max(44px,var(--control-height,44px));
  display:inline-flex;align-items:center;justify-content:center;flex:0 0 var(--date-trigger-size);
  width:var(--date-trigger-size);min-width:var(--date-trigger-size);height:var(--date-trigger-size);
  padding:0;border:1px solid #b9c9c3;
  border-radius:8px;color:#155a48;background:#fff;cursor:pointer;
}
button.date-range-trigger.is-active {border-color:#94c6b3;background:#e2f3eb;color:#00563f}
.date-range-trigger svg {display:block;width:21px;height:21px}
.date-range-sr {position:absolute;width:1px;height:1px;overflow:hidden;clip-path:inset(50%);white-space:nowrap}
.date-range-sheet {
  --calendar-green:#00543f;--calendar-soft:#dff2ea;
  box-sizing:border-box;border:0;border-radius:16px;padding:0;
  width:min(100% - 24px,424px);max-width:none;max-height:calc(100dvh - 24px);
  color:#153c34;background:white;line-height:1.4;overscroll-behavior:contain;
}
.date-range-sheet::backdrop {background:rgba(12,25,21,.52)}
.date-range-sheet section {padding:14px 16px 16px}
.date-range-sheet :is(header,footer,.date-range-month) {display:flex;align-items:center;justify-content:space-between;gap:8px}
.date-range-sheet h2 {margin:0;font-size:19px}
.date-range-sheet button {
  border:0;border-radius:8px;min-height:40px;padding:4px 8px;
  background:transparent;color:inherit;font:inherit;cursor:pointer;
}
.date-range-sheet button:focus-visible,.date-range-trigger:focus-visible {outline:2px solid #12694e;outline-offset:2px}
.date-range-sheet button:disabled {opacity:.36;cursor:default}
.date-range-sheet .date-range-close {min-width:44px;font-size:24px}
.date-range-shortcuts {display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:6px;margin:8px 0}
.date-range-shortcuts button {background:#f0f5f2;font-size:14px}
.date-range-month :is(button,span) {width:42px;font-size:24px}
.date-range-grid {display:grid;grid-template-columns:repeat(7,minmax(0,1fr));text-align:center;margin:5px 0 12px}
.date-range-grid small {padding:4px 0;color:#546d64}
.date-range-grid button {min-width:0;padding:0;border-radius:0}
.date-range-grid button.is-in-range {background:var(--calendar-soft)}
.date-range-grid button[aria-current=date] {font-weight:750;text-decoration:underline;text-underline-offset:3px}
.date-range-grid button[aria-pressed=true] {background:var(--calendar-green);color:white;border-radius:8px}
.date-range-sheet footer {border-top:1px solid #dfe8e4;padding-top:11px}
.date-range-sheet output {font-size:14px;font-variant-numeric:tabular-nums}
.date-range-sheet .date-range-apply {background:var(--calendar-green);color:white;font-weight:700;padding-inline:16px}
@media (max-width:700px) {
  .date-range-sheet {position:fixed;inset:auto 0 0;margin:0;width:100%;max-height:calc(100dvh - 10px);border-radius:16px 16px 0 0}
  .date-range-sheet section {padding-bottom:calc(14px + env(safe-area-inset-bottom,0px))}
  .date-range-sheet footer {position:sticky;bottom:0;background:white}
}
</style>
