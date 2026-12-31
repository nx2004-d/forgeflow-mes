<script setup>
import {computed, onBeforeUnmount, ref, watch} from 'vue'
import {api} from '../api'
import {downloadOriginalImage} from '../image-preview'
import {useSession} from '../session'
import ImageGallery from './ImageGallery.vue'

const props = defineProps({orderId:{type:[String,Number], required:true}})
const session = useSession()
const data = ref(null), message = ref(''), category = ref(''), busy = ref(false)
const gallery = ref(null), selected = ref(null), saving = ref(null), failure = ref('')
const categories = computed(() => [...new Set(data.value?.entries.map(row => row.category))])
const entries = computed(() => (data.value?.entries || []).filter(row => !category.value || category.value === row.category))
const serial = computed(() => data.value?.serialNo || data.value?.orderNo)
const base = computed(() => '/mes/orders/' + props.orderId + '/evidence')
const path = row => base.value + '/' + row.kind + '/' + row.recordId
let request

function clear() {
  request?.abort()
  gallery.value?.close()
  data.value = selected.value = saving.value = null
  category.value = failure.value = message.value = ''
  busy.value = false
}
async function refresh() {
  clear()
  if (!session.user?.userId) return
  const current = request = new AbortController()
  busy.value = true
  try {
    const response = await api(base.value, {signal:current.signal})
    if (current.signal.aborted) return
    if (String(response.data?.orderId) !== String(props.orderId) || !Array.isArray(response.data?.entries))
      throw new Error('附件清单与当前订单不符，请刷新后重新核对。')
    data.value = response.data
  } catch (error) {
    if (!current.signal.aborted) message.value = error.message || '未能读取附件，请刷新重试。'
  } finally {
    if (!current.signal.aborted) busy.value = false
  }
}
watch([() => props.orderId, () => session.user?.userId, () => session.token], refresh, {immediate:true})
onBeforeUnmount(clear)

function describe(row) {
  return [
    row.designNo && '图号 ' + row.designNo,
    row.revision && '订单版本 ' + row.revision,
    row.artworkId && '原稿 #' + row.artworkId,
    row.ruleId && '检查标准 #' + row.ruleId,
    row.checkId && '质检 #' + row.checkId,
    row.screenVersion && '网版版本 ' + row.screenVersion,
    row.stageName, row.mouldSet && '第 ' + row.mouldSet + ' 套模具',
    row.batchNo && '批次 ' + row.batchNo,
    row.attemptNo && '工序第 ' + row.attemptNo + ' 轮',
    row.sampleRound && '打样第 ' + row.sampleRound + ' 轮',
    row.roundNo && '批内第 ' + row.roundNo + ' 轮'
  ].filter(Boolean).join('，') || '原记录缺少版本或批次信息'
}
function preview(row, original = false) {
  selected.value = {...row, original}
  gallery.value.open()
}
const list = () => [{id:selected.value.recordId, originalName:selected.value.name, record:selected.value}]
const loadImage = ({record}, thumbnail, signal) => api(path(record), {
  query:{page:record.page || 1, download:record.original || undefined}, responseType:'blob', timeoutMs:60000, signal
})

async function download(row) {
  if (saving.value || !data.value?.canDownload) return
  failure.value = ''
  saving.value = row
  const signal = request.signal
  const filename = [serial.value, row.category, row.recordId].join('-').replace(/[^\w\u4e00-\u9fff-]/g, '_')
  try {
    if (row.kind !== 'screen') {
      await downloadOriginalImage(path(row), {
        query:{download:true}, filename,
        client:async (url, options) => {
          const file = await api(url, {...options, signal})
          if (signal.aborted) throw new Error('已切换订单')
          return file
        }
      })
      return
    }
    const blob = await api(path(row), {query:{download:true}, responseType:'blob', timeoutMs:90000, signal})
    if (signal.aborted) return
    if (blob.type !== 'application/octet-stream' || blob.size !== Number(row.sizeBytes)) throw new Error('网版文件不完整，请刷新后重试。')
    const link = document.createElement('a')
    const suffix = row.name?.match(/\.(pdf|ai|cdr|eps|psd|svg|tiff?|webp|bmp|png|jpe?g)$/i)?.[0] || '.bin'
    link.download = filename + suffix
    link.href = URL.createObjectURL(blob)
    link.click()
    setTimeout(() => URL.revokeObjectURL(link.href), 1000)
  } catch (error) {
    if (!signal.aborted) failure.value = error.message || '下载失败，请刷新后重试。'
  } finally {
    if (!signal.aborted) saving.value = null
  }
}
</script>

<template>
<section class="core-card evidence" aria-label="订单附件凭证">
  <div class="evidence-bar">
    <h2 v-if="data">流水号 {{ serial }}　图号 {{ data.designNo || '待核对' }}</h2>
    <label v-if="categories.length > 1">分类
      <select v-model="category"><option value="">全部凭证</option><option v-for="type in categories" :key="type">{{ type }}</option></select>
    </label>
    <el-button :loading="busy" @click="refresh">刷新</el-button>
  </div>
  <p v-if="busy" role="status">正在核对本单附件…</p>
  <p v-else-if="message" class="action-reason" role="alert">{{ message }}</p>
  <p v-else-if="!entries.length" role="status">本单暂无可查看的凭证。请在对应工序核对上传及提交记录。</p>
  <template v-else>
    <p>共 {{ entries.length }} 条可见记录。历史附件仅供核对，新一轮生产请到对应工序提交凭证。</p>
    <p v-if="failure" class="action-reason" role="alert">{{ failure }}</p>
    <ol>
      <li v-for="(row, i) in entries" :key="[row.kind,row.recordId,row.revision,i].join('-')">
        <div>
          <strong>{{ row.category }}</strong>
          <span v-if="row.usageLabel" :class="row.usageLabel==='核定图稿' ? 'approved' : 'archived'">{{ row.usageLabel }}</span>
          <div>{{ row.name || '凭证 ' + row.recordId }}</div>
          <small>{{ describe(row) }}</small>
        </div>
        <div>
          <span>{{ row.uploader || (row.userId ? '员工 ' + row.userId : '系统') }}{{ row.kind==='screen' ? '关联' : '上传' }}</span>
          <small>{{ row.atTime || '时间待核对' }}</small>
        </div>
        <div class="actions">
          <el-input-number v-if="row.pages>1" v-model="row.page" :min="1" :max="row.pages" :precision="0" :placeholder="'共'+row.pages+'页'" aria-label="预览页码"/>
          <el-button v-if="row.kind!=='screen' || row.pages>0" @click="preview(row)">预览</el-button>
          <small v-else class="action-reason">此网版只支持查看原件</small>
          <el-button v-if="data.canDownload && row.kind!=='screen'" @click="preview(row,true)">查看原图</el-button>
          <el-button v-if="data.canDownload" link type="primary" :loading="saving===row" :disabled="!!saving" @click="download(row)">下载原件</el-button>
          <small v-if="saving" class="action-reason" role="status">正在下载，请稍候</small>
          <small v-else-if="!data.canDownload && row.kind==='screen' && !row.pages" class="action-reason">请由有下载权限的同事核对</small>
        </div>
      </li>
    </ol>
  </template>
  <ImageGallery ref="gallery" photo :title="[serial, selected?.category, selected?.usageLabel, selected?.original ? '原图' : '预览'].filter(Boolean).join(' ')" :load-list="list" :load-image="loadImage"/>
</section>
</template>

<style scoped>
.evidence { overflow-wrap:anywhere; font-size:14px; line-height:1.6 }
.evidence .evidence-bar,.evidence .actions { display:flex; flex-wrap:wrap; align-items:center; gap:10px }
.evidence .evidence-bar h2 { flex:1 1 250px; margin:0 }
.evidence select { margin-left:6px; min-height:40px; padding:0 12px; border:1px solid #bdcfc8; border-radius:6px; background:white; color:inherit; font:inherit }
.evidence p,.evidence small { font-size:13px; color:#52675e; display:block }
.evidence .action-reason { color:#a33128 }
.evidence ol { padding:0; margin:0; list-style:none }
.evidence li { display:grid; grid-template-columns:minmax(0,1fr) 156px auto; align-items:center; gap:12px; border-top:1px solid #e1eae6; padding:14px 0 }
.evidence .approved,.evidence .archived { margin-left:10px; font-weight:600 }
.evidence .approved { color:#196044 }
.evidence .archived { color:#914710 }
.evidence .actions { justify-content:end; max-width:300px }
.evidence .actions :deep(.el-button) { min-height:40px; margin:0 }
.evidence .actions :deep(.el-input-number) { width:138px }
@media (max-width:840px) {
  .evidence li { grid-template-columns:minmax(0,1fr); gap:6px }
  .evidence .actions { justify-content:start; max-width:none }
  .evidence li > div:nth-child(2) small { display:inline; margin-left:8px }
}
</style>
