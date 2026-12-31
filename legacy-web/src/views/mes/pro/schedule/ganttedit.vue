<template>
  <div v-loading="busy" class="app-container">
    <el-row class="mb8">
      <el-button v-hasPermi="['mes:pro:protask:edit']" type="success" plain icon="el-icon-edit" size="mini" :disabled="busy || !changes.length" @click="handleUpdate">保存</el-button>
      <el-button type="danger" plain icon="el-icon-delete" size="mini" @click="handleClose">关闭</el-button>
      <el-button type="warning" plain icon="el-icon-refresh" size="mini" @click="handleRefresh">重新加载</el-button>
      <span v-if="changes.length">有 {{ changes.length }} 条排产变更待保存</span>
    </el-row>
    <GanttChar class="chart" :opt-type="canEdit && !busy ? 'edit' : 'view'" :tasks="tasks" @change="recordChange" />
  </div>
</template>

<script>
import GanttChar from './ganttx.vue'
import { listGanttTaskList, updateProtask } from '@/api/mes/pro/protask'

export default {
  name: 'GanttEdit',
  components: { GanttChar },
  data() {
    return { tasks: { data: [], links: [] }, changes: [], busy: false }
  },
  computed: {
    canEdit() {
      return this.checkPermission(['mes:pro:protask:edit'])
    }
  },
  created() {
    this.loadTasks()
  },
  methods: {
    async loadTasks() {
      this.busy = true
      try {
        const response = await listGanttTaskList({})
        this.tasks = response.data
        this.changes = []
      } finally {
        this.busy = false
      }
    },
    recordChange(change) {
      if (!this.canEdit || this.busy) return
      const task = this.tasks.data.find(item => item.id === change.taskId)
      if (!task || task.type !== 'task') return
      task.start_date = change.startTime
      task.duration = change.duration
      this.$set(task, 'end_date', change.endTime)
      this.changes = this.changes.filter(item => item.taskId !== change.taskId)
      this.changes.push(change)
    },
    async handleUpdate() {
      if (this.busy || !this.canEdit || !this.changes.length) return
      this.busy = true
      try {
        while (this.changes.length) {
          await updateProtask(this.changes[0])
          this.changes.shift()
        }
        this.$modal.msgSuccess('保存成功')
      } catch (error) {
        this.$modal.msgError('仍有 ' + this.changes.length + ' 条排产未保存，请重试')
      } finally {
        this.busy = false
      }
    },
    async handleRefresh() {
      if (this.changes.length) await this.$modal.confirm('重新加载会放弃未保存的排产变更，是否继续？')
      return this.loadTasks()
    },
    async handleClose() {
      if (this.changes.length) await this.$modal.confirm('关闭会放弃未保存的排产变更，是否继续？')
      this.$tab.closeOpenPage({ path: '/mes/pro/proschedule' })
    }
  }
}
</script>

<style scoped>
.chart { height: 700px; }
</style>
