<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { api } from '../api'
import { formatMinute } from '../format-minute'
import { printingApi, printingStatus, taskLabel } from '../printing'

const props = defineProps({ task:Object, mode:String, relatedTasks:Array, receipt:Boolean })
const emit = defineEmits(['close'])
const rows = ref([]), busy = ref(false), error = ref('')
const preview = ref(null), zoom = ref(false), fileBusy = ref(false)
const title = computed(() => props.mode === 'screens' ? '印刷网版' : props.receipt ? '报工回执' : '报工历史')
const eventLabels = { REPORT:'报工', CORRECTION:'报工纠正', IMPORT:'分配表导入', IMPORT_REVIEW:'导入复核', TRANSFER:'人员转交', ADJUST:'任务调整', TYPE_CHANGE:'更改生产类型' }
let loadSequence = 0, fileSequence = 0

function clearPreview() {
  fileSequence++
  if (preview.value) URL.revokeObjectURL(preview.value.url)
  preview.value = null
  zoom.value = false
  fileBusy.value = false
}

async function load() {
  const sequence = ++loadSequence
  clearPreview()
  rows.value = []
  error.value = ''
  if (!props.task || !props.mode) { busy.value=false; return }
  busy.value = true
  try {
    const tasks = props.mode==='screens' ? props.relatedTasks || [props.task] : [props.task]
    const data = (await Promise.all(tasks.map(async task => {
      const result = await api(printingApi + '/tasks/' + task.id + '/' + props.mode)
      return (result.data || []).map(row => ({ ...row, taskId:task.id }))
    }))).flat()
    if (sequence === loadSequence) rows.value = props.mode==='screens'
      ? [...new Map(data.map(row => [row.id,row])).values()] : data
  } catch (failure) {
    if (sequence === loadSequence) error.value = failure.message
  } finally {
    if (sequence === loadSequence) busy.value = false
  }
}

async function loadScreen(file, page = 1, original = false) {
  clearPreview()
  const sequence = ++fileSequence
  error.value = ''
  fileBusy.value = true
  try {
    const blob = await api(printingApi + '/tasks/' + file.taskId + '/screens/' + file.id, { responseType:'blob', query:{ page, original } })
    if (sequence !== fileSequence) return
    const mime = blob.type.toLowerCase()
    const name = !original && mime==='image/png' ? file.name.replace(/\.[^.]+$/, '') + '.png' : file.name
    preview.value = { url:URL.createObjectURL(blob), name, mime, file, page, original }
  } catch (failure) {
    if (sequence === fileSequence) error.value = failure.message
  } finally {
    if (sequence === fileSequence) fileBusy.value = false
  }
}

watch(() => [props.task,props.mode,props.relatedTasks], load, { immediate:true })
onBeforeUnmount(() => { loadSequence++; clearPreview() })
</script>

<template>
  <el-dialog :model-value="Boolean(task && mode)" :title="title" width="min(680px, calc(100vw - 24px))"
    top="5vh" append-to-body @close="emit('close')">
    <div v-if="task" class="printing-detail">
      <p class="detail-label">{{ taskLabel(task) }}</p>
      <p v-if="task.colorRaw && task.colorRaw !== task.color" class="detail-label">原始色号 {{ task.colorRaw }}</p>
      <p v-if="busy" role="status">正在读取…</p>
      <p v-if="error" class="detail-error" role="alert">{{ error }}</p>
      <template v-if="!busy && mode==='screens'">
        <p v-if="!rows.length && !error">缺少网版或待确认</p>
        <ul v-if="rows.length" class="detail-list">
          <li v-for="file in rows" :key="file.id">
            <div>
              <strong>{{ file.name }}</strong>
              <small v-if="file.version">版本 {{ file.version }}<template v-if="file.active===false || file.active===0"> · 历史版本</template></small>
              <small v-if="!file.previewable">此专业格式需要专用软件</small>
            </div>
            <el-button :disabled="fileBusy" @click="loadScreen(file,1,!file.previewable)">{{ file.previewable ? '查看' : '取原件' }}</el-button>
          </li>
        </ul>
        <small v-if="fileBusy" class="action-reason" role="status">正在加载网版，请等加载完成再打开其他文件。</small>
        <div v-if="preview" class="screen-preview">
          <div v-if="preview.mime.startsWith('image/')" class="preview-viewport">
            <img :src="preview.url" :alt="preview.name" :class="{ enlarged:zoom }">
          </div>
          <iframe v-else-if="preview.mime.startsWith('application/pdf')" :src="preview.url" :title="preview.name"></iframe>
          <div class="detail-actions">
            <template v-if="!preview.original && preview.file.pages>1">
              <el-button :disabled="preview.page<=1" @click="loadScreen(preview.file,preview.page-1)">上一张</el-button>
              <span>{{ preview.page }} / {{ preview.file.pages }}</span>
              <el-button :disabled="preview.page>=preview.file.pages" @click="loadScreen(preview.file,preview.page+1)">下一张</el-button>
            </template>
            <el-button v-if="preview.mime.startsWith('image/')" @click="zoom=!zoom">{{ zoom ? '缩小' : '放大' }}</el-button>
            <el-button v-if="!preview.original" @click="loadScreen(preview.file,1,true)">取原件</el-button>
            <a v-else class="el-button" :href="preview.url" :download="preview.name">下载原件</a>
            <small v-if="!preview.original && preview.file.pages>1 && (preview.page<=1 || preview.page>=preview.file.pages)" class="action-reason action-reason--row" role="status">
              {{ preview.page<=1 ? '已是第一张，请点下一张。' : '已是最后一张，请点上一张。' }}
            </small>
          </div>
        </div>
      </template>
      <template v-if="!busy && mode==='history'">
        <p v-if="!rows.length && !error">暂无报工记录</p>
        <ol v-else class="detail-list history-list">
          <li v-for="(event,index) in rows" :key="event.id || index">
            <div>
              <strong>{{ printingStatus(event.oldStatus) }} → {{ printingStatus(event.newStatus) }}</strong>
              <small>{{ eventLabels[event.eventType] || event.eventType }} · {{ event.operatorName }} · {{ formatMinute(event.occurredAt) }}</small>
              <small v-if="event.personName">派送人员 {{ event.personName }}</small>
              <small v-if="event.startedAt">开始 {{ formatMinute(event.startedAt) }}</small>
              <small v-if="event.completedAt">完成 {{ formatMinute(event.completedAt) }}</small>
              <small v-if="Number(event.quantity)>0">本次完成数量 {{ event.quantity }}</small>
              <small v-if="event.remark">{{ event.remark }}</small>
            </div>
          </li>
        </ol>
      </template>
    </div>
  </el-dialog>
</template>

<style scoped>
.printing-detail { overflow-wrap:anywhere; }
.detail-label { margin:0 0 8px; font-size:14px; color:#3b5c4d; }
.detail-error { color:#943724; }
.detail-list { margin:0; padding:0; list-style:none; }
.detail-list li { display:flex; justify-content:space-between; align-items:center; gap:8px; padding:8px 0; border-bottom:1px solid #dfe7df; }
.detail-list small { display:block; margin-top:3px; color:#56675e; white-space:pre-wrap; }
.detail-list :deep(.el-button), .detail-actions :deep(.el-button) { min-height:44px; }
.screen-preview { margin-top:12px; }
.preview-viewport { overflow:auto; max-height:56dvh; background:white; border:1px solid #dfe7df; }
.preview-viewport img { display:block; width:100%; height:auto; }
.preview-viewport img.enlarged { width:200%; max-width:none; }
.screen-preview iframe { width:100%; height:48dvh; background:white; border:1px solid #dfe7df; }
.detail-actions { display:flex; align-items:center; flex-wrap:wrap; justify-content:flex-end; gap:8px; margin-top:8px; }
.detail-actions :deep(.el-button + .el-button) { margin-left:0; }
</style>
