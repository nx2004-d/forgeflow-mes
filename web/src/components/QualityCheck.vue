<script setup>
import { computed, onBeforeUnmount, reactive, ref } from 'vue'
import { Camera, Picture } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'
import { api } from '../api'
import { qualityModes, qualityIssue, qualityBody, needsPhoto, reasons, dispositions, qualitySaved } from '../quality-check'
import { isSupportedProgressImage } from '../progress-image-upload'
import PhotoCropDialog from './PhotoCropDialog.vue'
import QualityArtwork from './QualityArtwork.vue'
import { artDraft } from '../quality-artwork.js'

const { prompt } = defineProps({ prompt:{ type:Object, required:true } })
// 原生模态详情打开时，浏览器禁止与详情外的自检和裁剪窗口交互。
const dialogContainer = document.querySelector('dialog.coloring-detail[open]')
const data = prompt.data
const fixed = data.existingRejected > 0
const form = reactive({
  abnormal:fixed || !!data.reportedDefects, rejected:data.reportedDefects || (fixed ? data.existingRejected : ''), reason:'', targetStageId:data.sampleTarget || '', artCheck:artDraft(data.artCheck),
  disposition:fixed ? 'REWORK' : '', remark:'', file:null
})
const camera = ref(), album = ref(), preview = ref(''), ready = ref(false), crop = ref(false)
const busy = ref(false), uncertain = ref(false), error = ref('')
const locked = computed(() => busy.value || uncertain.value)
const required = computed(() => needsPhoto(data, form.abnormal))
const accepted = computed(() => {
  const n = Number(form.rejected)
  return Number.isInteger(n) && n > 0 && n <= data.quantity ? data.quantity - n : null
})
const issue = computed(() => qualityIssue(data, form) || (form.file && !ready.value ? '请等待照片加载或重新选择照片。' : ''))
const submitText = computed(() => {
  if (busy.value) return '正在保存…'
  if (uncertain.value) return '重试原质检记录'
  if (fixed) return '补齐记录并继续原质检'
  if (form.abnormal) return '保存异常，暂缓交接'
  return data.recheck ? '复检全部合格' : '全部合格并继续'
})

function photo(file) {
  crop.value = false
  if (locked.value) return
  if (preview.value) URL.revokeObjectURL(preview.value)
  ready.value = false
  const valid = file?.size && isSupportedProgressImage(file)
  form.file = valid ? file : null
  preview.value = valid ? URL.createObjectURL(file) : ''
  error.value = file && !valid ? '请选择 10 MB 以内的 JPEG 或 PNG 照片。' : ''
}
function choose(event) {
  const file = event.target.files?.[0]
  event.target.value = ''
  if (file) photo(file)
}
onBeforeUnmount(() => { if (preview.value) URL.revokeObjectURL(preview.value) })

let body
async function submit() {
  if (busy.value || issue.value) return
  if (!prompt.isCurrent()) return prompt.cancel()
  busy.value = true
  error.value = ''
  try {
    if (!uncertain.value) body = qualityBody(data, form)
    const result = await api('/mes/quality/checks', {
      method:'POST', body, headers:{ 'Idempotency-Key':body.get('operationId') }, timeoutMs:60000
    })
    if (!prompt.isCurrent()) return prompt.cancel()
    if (typeof result.data?.passed !== 'boolean') {
      uncertain.value = true
      error.value = '质检结果尚未确认，请重试原记录。'
      return
    }
    if (!result.data.passed && !data.recheck) ElMessage.warning(qualitySaved)
    prompt.finish(result.data)
  } catch (e) {
    uncertain.value = !!e.uncertain
    error.value = e.message
  } finally { busy.value = false }
}
</script>

<template>
  <el-dialog model-value :append-to="dialogContainer || 'body'" :append-to-body="!dialogContainer"
    width="min(460px, 96vw)" top="4dvh" class="quality-dialog"
    :title="data.stageName + ' · ' + (data.recheck ? '复检' : qualityModes[data.mode])"
    :close-on-click-modal="false" :close-on-press-escape="false" :show-close="false">
    <div class="quality">
      <div class="summary">
        <strong>{{ data.serialNo || data.orderNo }}</strong>
        <b>{{ data.quantity }} 件</b>
        <small v-if="(data.orderNo && data.serialNo) || data.batchKey">
          <span v-if="data.orderNo && data.serialNo">{{ data.orderNo }}</span>
          <span v-if="data.batchKey">批次 {{ data.batchKey }}</span>
        </small>
      </div>
      <small v-if="uncertain && !busy" class="action-reason" role="status">质检结果待确认，暂不能修改，请重试原质检记录。</small>
      <fieldset :disabled="locked">
        <div v-if="fixed" class="notice">
          <strong>合格 {{ accepted }} 件，不良 {{ data.existingRejected }} 件</strong>
          <p v-if="['FORGEFLOW-N005','FORGEFLOW-N020'].includes(data.code)">请补齐返工记录，原表提交后由责任工序在质量中心处理。</p>
          <p v-else>原质检已判定件数。请补齐返工记录，不良件仍由原业务表单处理。</p>
          <p v-if="!required">已关联本批质检照片</p>
        </div>
        <p v-else-if="data.reportedDefects" class="notice">实收 {{ data.quantity }} 件，合格 {{ accepted }} 件，不良 {{ data.reportedDefects }} 件。保存后暂缓交接。</p>
        <button v-else type="button" class="switch" :aria-expanded="form.abnormal"
          @click="form.abnormal = !form.abnormal; error = ''">
          {{ form.abnormal ? '返回全部合格' : '发现不良，登记异常' }}
        </button>
        <QualityArtwork v-if="data.artCheck" v-model="form.artCheck" :rule="data.artCheck" :ticket="data.ticket" :disabled="locked"/>
        <template v-if="form.abnormal">
          <label v-if="!fixed && !data.reportedDefects">不良件数
            <input v-model="form.rejected" type="number" inputmode="numeric" min="1" :max="data.quantity" placeholder="请输入件数">
          </label>
          <p v-if="!fixed && !data.reportedDefects" class="notice">
            <strong v-if="accepted !== null">合格 {{ accepted }} 件。</strong>保存异常后，本次交接将暂缓。
          </p>
          <div :class="{ fields: !fixed }">
            <label>不良原因
              <select v-model="form.reason">
                <option value="" disabled>请选择原因</option>
                <option v-for="name in reasons" :key="name">{{ name }}</option>
              </select>
            </label>
            <label v-if="!fixed">处理方式
              <select v-model="form.disposition">
                <option value="" disabled>请选择处理方式</option>
                <option v-for="(text,code) in dispositions" :key="code" :value="code">{{ text }}</option>
              </select>
            </label>
          </div>
          <p v-if="data.sampleTarget">责任工序沿用本次返工申请，批准后关联原细检照片。</p>
          <label v-else>责任工序
            <select v-model="form.targetStageId">
              <option value="" disabled>请选择工序</option>
              <option v-for="stage in data.targets" :key="stage.stageId" :value="stage.stageId">
                {{ stage.name }}{{ stage.stageId === data.stageId ? '（本工序）' : '' }}
              </option>
            </select>
          </label>
          <p v-if="!data.targets?.length" role="alert">暂无可选责任工序，请联系主管核对本单路线。</p>
          <label>说明{{ form.reason === '其他' ? '（必填）' : '（选填）' }}
            <textarea v-model="form.remark" rows="2" maxlength="300" placeholder="描述问题位置和情况，最多 300 字"></textarea>
          </label>
        </template>
        <template v-if="required || form.file">
          <strong>质检照片{{ required ? '（必拍）' : '' }}</strong>
          <input hidden type="file" ref="camera" aria-label="质检拍照" capture="environment" accept="image/jpeg,image/png" @change="choose">
          <input hidden type="file" ref="album" aria-label="质检相册" accept="image/jpeg,image/png" @change="choose">
          <div class="fields">
            <button type="button" @click="camera.click()"><Camera/>{{ preview ? '重拍' : '拍照' }}</button>
            <button type="button" @click="album.click()"><Picture/>相册</button>
          </div>
          <template v-if="preview">
            <img :key="preview" :src="preview" alt="质检照片预览" @load="ready=true" @error="error='照片无法读取，请重新选择。'">
            <div class="fields">
              <button type="button" :disabled="!ready" @click="crop=true">裁剪照片</button>
              <button type="button" @click="photo(null)">移除照片</button>
            </div>
            <small v-if="!ready" class="action-reason" role="status">请等待照片加载后再裁剪，无法读取时请重新选择。</small>
          </template>
        </template>
      </fieldset>
    </div>
    <template #footer>
      <div class="quality">
        <p v-if="error" class="action-reason" role="alert">{{ error }}</p>
        <small v-if="busy" class="action-reason" role="status">正在保存质检记录，请稍候。</small>
        <small v-else-if="issue && issue!==error" class="action-reason" role="alert">{{ issue }}</small>
        <div class="actions">
          <button type="button" :disabled="busy" @click="prompt.cancel()">取消</button>
          <button type="button" class="save" :disabled="busy || !!issue" @click="submit">{{ submitText }}</button>
        </div>
      </div>
    </template>
    <PhotoCropDialog :file="crop ? form.file : null" :dialog-container="dialogContainer"
      preserve-detail @apply="photo" @close="crop=false" />
  </el-dialog>
</template>

<style scoped>
:global(.quality-dialog.el-dialog){display:flex;flex-direction:column;max-height:92dvh;margin-bottom:0;border-radius:16px}
:global(.quality-dialog .el-dialog__body){overflow:auto;overscroll-behavior:contain}
.quality,fieldset,label{display:grid;gap:10px;min-width:0;text-align:left;color:#163632;font-size:15px}
fieldset{border:0;padding:0;margin:0}
.quality p{margin:0;line-height:1.5}
.summary,.fields,.actions{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:8px}
.summary{align-items:center;padding:12px;background:#edf6f2;border-radius:10px;overflow-wrap:anywhere}
.summary strong,.summary b{font-size:21px}
.summary b{text-align:right}
.summary small{grid-column:1/-1;display:flex;gap:4px 12px;flex-wrap:wrap}
.summary span{min-width:0}
@media(max-width:500px){.quality,fieldset,label{gap:7px}.summary{padding:9px}}
.notice{background:#fff3e3;border-radius:8px;padding:9px;color:#84390a}
.quality button,.quality select,.quality textarea,.quality input:not([hidden]){box-sizing:border-box;width:100%;min-width:0;min-height:44px;border:1px solid #b7cbc6;border-radius:9px;background:white;padding:8px;color:inherit;font:inherit;font-size:16px}
.quality button{display:flex;align-items:center;justify-content:center;gap:6px;cursor:pointer;font-weight:600}
.quality svg{width:20px}
.quality .switch{color:#953821;border-color:#e6b8aa}
.quality img{width:100%;max-height:140px;object-fit:contain}
.actions{grid-template-columns:1fr 2.5fr}
.quality .save{background:#105a4d;color:white;border:0}
.quality button:disabled{opacity:.52;cursor:default}
.quality [role=alert]{color:#ad3225;font-size:13px}
</style>
