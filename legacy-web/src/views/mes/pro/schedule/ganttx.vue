<template>
  <div class="schedule-chart">
    <div v-if="!chart.rows.length" class="empty">暂无排产任务</div>
    <div v-else class="viewport">
      <div class="sheet" :style="{ width: 580 + width + 'px' }">
        <div class="line header">
          <div class="grid">
            <span>任务名</span><span>工作站</span><span>工序</span><span>开始时间</span><span>结束时间</span>
          </div>
          <div v-for="day in chart.days" :key="day.date" class="day" :class="{ weekend: day.weekend }">
            <small>{{ chart.step === 1 ? day.week : chart.step + ' 天' }}</small>
            <strong>{{ day.date }}</strong>
            <div v-if="chart.step === 1" class="hours"><span>00:00</span><span>08:00</span><span>16:00</span></div>
          </div>
        </div>
        <div v-for="row in chart.rows" :key="row.task.id" class="line" @dblclick="details(row)">
          <div class="grid" :title="label(row)">
            <div class="name" :style="{ paddingLeft: row.depth * 14 + 'px' }">
              <button v-if="row.children.length" type="button" :aria-expanded="!collapsed.includes(row.task.id)" :aria-label="'展开或收起' + row.task.text" @click="toggle(row.task.id)">
                {{ collapsed.includes(row.task.id) ? '▸' : '▾' }}
              </button>
              <button type="button" @click="details(row)">{{ row.task.text }}</button>
            </div>
            <span>{{ row.task.workstation }}</span><span>{{ row.task.process }}</span>
            <span>{{ format(row.start).slice(0, 16) }}</span><span>{{ format(row.end).slice(0, 16) }}</span>
          </div>
          <div class="track" :class="{ grouped: chart.step > 1 }">
            <button
              v-if="row.width > 0"
              type="button"
              class="bar"
              :class="{ project: row.task.type === 'project', editable: editable(row) }"
              :style="barStyle(row)"
              :title="label(row)"
              @pointerdown="beginDrag($event, row)"
              @pointermove="moveDrag"
              @pointerup="finishDrag(row)"
              @pointercancel="drag = null"
              @keydown.enter="details(row)"
            >
              <i :style="{ width: Math.min(row.progress, 100) + '%' }" />
              <span>{{ row.progress }}% {{ row.task.process }} {{ row.task.text }}</span>
              <template v-if="editable(row)">
                <b data-edge="start" title="调整开始时间" />
                <b data-edge="end" title="调整结束时间" />
              </template>
            </button>
          </div>
        </div>
        <div v-if="chart.today >= 0 && chart.today < width" class="today" :style="{ left: 580 + chart.today + 'px' }">今天</div>
      </div>
    </div>
    <el-dialog :visible.sync="visible" title="排产详情" width="420px" append-to-body>
      <template v-if="selected">
        <p>{{ label(selected) }}</p>
        <p v-if="selected.task.workstation">工作站 {{ selected.task.workstation }}</p>
        <template v-if="editable(selected)">
          <p>拖动任务条可移动排产，拖动两端可调整时长。</p>
          <el-form label-width="100px">
            <el-form-item label="开始时间">
              <el-date-picker v-model="startTime" type="datetime" value-format="yyyy-MM-dd HH:mm:ss" />
            </el-form-item>
            <el-form-item label="班次（8小时）">
              <el-input-number v-model="duration" :min="1" :precision="0" />
            </el-form-item>
          </el-form>
          <el-button type="primary" :disabled="!draft" @click="apply(draft)">确定</el-button>
        </template>
        <p v-else>{{ format(selected.start) || '未排产' }} — {{ format(selected.end) }}</p>
      </template>
    </el-dialog>
  </div>
</template>

<script>
import { SHIFT, schedule, timestamp, format, updateTimes } from './timeline'

export default {
  name: 'GanttChar',
  props: {
    tasks: { type: Object, required: true },
    optType: { type: String, default: 'view' }
  },
  data() {
    return {
      collapsed: [],
      drag: null,
      visible: false,
      selected: null,
      startTime: '',
      duration: 1
    }
  },
  computed: {
    chart() {
      return schedule(this.tasks.data || [], this.collapsed, timestamp(this.parseTime(new Date())))
    },
    width() {
      return this.chart.days.length * 162
    },
    draft() {
      return this.selected && updateTimes(this.selected.task, timestamp(this.startTime), this.duration)
    }
  },
  methods: {
    format,
    editable(row) {
      return this.optType === 'edit' && row.task.type === 'task'
    },
    toggle(id) {
      const index = this.collapsed.indexOf(id)
      if (index < 0) this.collapsed.push(id)
      else this.collapsed.splice(index, 1)
    },
    label(row) {
      const type = row.task.type === 'project' ? '生产工单' : '生产任务'
      return type + ' ' + (row.task.process || '') + ' ' + row.task.text + ' 完成比例 ' + row.progress + '%'
    },
    details(row) {
      this.selected = row
      this.startTime = format(row.start)
      this.duration = row.task.duration || 1
      this.visible = true
    },
    barStyle(row) {
      const drag = this.drag && this.drag.id === row.task.id ? this.drag : null
      const offset = drag ? drag.delta * 54 / this.chart.step : 0
      return {
        left: row.left + (drag && drag.edge === 'end' ? 0 : offset) + 'px',
        width: Math.max(4, row.width + (drag && drag.edge === 'start' ? -offset : drag && drag.edge === 'end' ? offset : 0)) + 'px',
        backgroundColor: row.task.color
      }
    },
    beginDrag(event, row) {
      if (!this.editable(row) || event.button !== 0 || !event.isPrimary) return
      event.currentTarget.setPointerCapture(event.pointerId)
      this.drag = { id: row.task.id, edge: event.target.dataset.edge, x: event.clientX, delta: 0, duration: row.task.duration }
    },
    moveDrag(event) {
      if (!this.drag || !event.isPrimary) return
      const { x, edge, duration } = this.drag
      const delta = Math.round((event.clientX - x) * this.chart.step / 54)
      if (edge === 'start') this.drag.delta = Math.min(duration - 1, delta)
      else if (edge === 'end') this.drag.delta = Math.max(1 - duration, delta)
      else this.drag.delta = delta
    },
    finishDrag(row) {
      if (!this.drag) return
      const { delta, edge, duration } = this.drag
      this.drag = null
      if (!delta) return
      const start = row.start + (edge === 'end' ? 0 : delta * SHIFT)
      const shifts = edge === 'end' ? duration + delta : edge === 'start' ? duration - delta : duration
      this.apply(updateTimes(row.task, start, shifts))
    },
    apply(change) {
      if (change && this.optType === 'edit') this.$emit('change', change)
      this.visible = false
    }
  }
}
</script>

<style scoped>
.schedule-chart { height: 100%; color: #34435b; font-size: 12px; }
.empty { padding: 36px; text-align: center; color: #737f92; }
.viewport { height: 100%; overflow: auto; border: 1px solid #dfe6ec; }
.sheet { position: relative; }
.line { display: flex; height: 38px; border-bottom: 1px solid #e3e9ef; }
.line:hover { background: #f1f7fc; }
.grid { display: grid; position: sticky; left: 0; z-index: 2; flex: 0 0 580px; grid-template-columns: 160px 80px 80px 130px 130px; background: white; }
.grid > * { display: flex; align-items: center; justify-content: center; border-right: 1px solid #dfe6ec; overflow: hidden; }
.grid .name { justify-content: flex-start; }
button { font: inherit; border: 0; background: transparent; color: inherit; cursor: pointer; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.name button:hover { color: #1975c4; }
.header { position: sticky; top: 0; z-index: 3; height: 64px; }
.header, .header:hover, .header .grid { background: #f5f7fa; }
.day { width: 162px; text-align: center; line-height: 20px; border-right: 1px solid #dfe6ec; }
.day strong { display: block; }
.weekend { background: #e3eaf3; }
.hours { display: flex; justify-content: space-around; }
.track { position: relative; flex: 1; background: repeating-linear-gradient(to right, transparent 0 53px, #e7edf3 53px 54px); }
.grouped { background: repeating-linear-gradient(to right, transparent 0 161px, #e7edf3 161px 162px); }
.bar { position: absolute; top: 7px; height: 24px; background: #347abe; color: white; border-radius: 5px; padding: 0; }
.bar.project { background: #218478; }
.bar i { position: absolute; left: 0; top: 0; height: 100%; background: rgba(0, 0, 0, .2); }
.bar span { position: relative; pointer-events: none; padding: 0 8px; text-shadow: 0 1px 2px #334; }
.bar.editable { cursor: grab; touch-action: none; }
.bar b { position: absolute; top: 0; width: 9px; height: 100%; cursor: ew-resize; background: rgba(255, 255, 255, .2); }
.bar b:first-of-type { left: 0; }
.bar b:last-of-type { right: 0; }
.today { position: absolute; top: 64px; bottom: 0; color: #b34800; border-left: 2px solid #ef8b26; pointer-events: none; }
@media (max-width: 850px) { .grid { position: static; } }
</style>
