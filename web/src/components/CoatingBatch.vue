<script setup>
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { api } from '../api'
import { useImagePreview } from '../image-preview'
import { progressImageJournal } from '../progress-image-journal'
import { useSession } from '../session'
import CoatingProofPhoto from './CoatingProofPhoto.vue'

const props = defineProps({
  lot: { type:Object, required:true },
  reviewMode:Boolean, proofMode:Boolean, handoffLineId:[String,Number], posting:Boolean, pending:Boolean,
  send:Function, retry:Function, retryError:String
})
const emit = defineEmits(['close','saved'])
const session = useSession()
const action = ref(''), receipt = ref(null), error = ref(''), notice = ref('')
const proofFile = ref(null), proofReady = ref(false), proofPending = ref(null)
const proofSending = ref(false), proofRestoring = ref(false)
const proofJournal = computed(() => progressImageJournal(session.user?.userId || session.user?.userName,
  `coating-proof:${props.lot.returnLineId}`))
const sending = computed(() => props.posting || proofSending.value)
const proofLockReason = computed(() => proofSending.value ? '正在登记凭证，请稍候。'
  : proofRestoring.value ? '正在恢复原凭证，请稍候。'
  : proofPending.value ? '凭证结果待确认，请重试原照片和凭证信息。' : '')
const proofLocked = computed(() => !!proofLockReason.value)
const { url:storedPhotoUrl, error:storedPhotoError, loading:storedPhotoLoading,
  open:openStoredPhoto, close:closeStoredPhoto } = useImagePreview()
let proofGeneration = 0
const form = reactive({ quantity:'', location:'', timestamp:'', packageCode:'', evidenceRef:'', evidenceSource:'',
  evidenceType:'', basis:'', handoffLineId:'' })
const amount = value => Number(value || 0)
const remaining = computed(() => Math.max(0, amount(props.lot.quantity) - amount(props.lot.physicalQuantity)))
const rest = computed(() => props.lot.receivableQuantity == null ? remaining.value : Math.min(remaining.value, amount(props.lot.receivableQuantity)))
const handoffs = computed(() => props.lot.normalHandoffs || [])
const namedHandoff = computed(() => handoffs.value.find(row => String(row.handoffLineId) === String(props.handoffLineId)))
const handoffNeedsApproval = computed(() => !props.reviewMode && props.handoffLineId && amount(props.lot.pendingMakeupQuantity)>0)
const mayReceive = computed(() => !props.reviewMode && !props.proofMode && props.lot.canReceive && rest.value > 0 &&
  !handoffNeedsApproval.value && (!props.handoffLineId || namedHandoff.value && !namedHandoff.value.receivedAt))
const mayProof = computed(() => props.proofMode && props.lot.canReview === true
  && props.lot.checkMode === 'REQUIRED' && amount(props.lot.quantity) > 0
  && amount(props.lot.proofQuantity) === 0 && amount(props.lot.physicalQuantity) === 0
  && !props.lot.receipts?.length)
const availableHandoffs = computed(() => handoffs.value.filter(row => !row.receivedAt))
const handoff = computed(() => availableHandoffs.value.find(row => String(row.handoffLineId) === String(form.handoffLineId)))
const receiveLimit = computed(() => props.handoffLineId && handoff.value
  ? Math.min(rest.value, amount(handoff.value.quantity) - amount(handoff.value.receivedQuantity)) : rest.value)
const reconcileLimit = computed(() => handoff.value ? amount(handoff.value.quantity)
  : amount(props.lot.makeupQuantity ?? props.lot.quantity))
const difference = computed(() => Math.max(0, amount(form.quantity) - amount(receipt.value?.quantity)))
const eventNames = { RECEIVE:'登记实收', ARRIVAL:'异常收货', SEND:'正常交出', MAKEUP:'补报核对',
  ARRIVAL_MATCH:'补报审批通过', COAT_PROOF:'镀层放行凭证' }
const handoffEvents = computed(() => (props.lot.events || []).filter(entry => eventNames[entry.eventType]))

function begin(name, entry = null) {
  const now = new Date()
  const timestamp = new Date(now.getTime() - now.getTimezoneOffset() * 60000).toISOString().slice(0,16)
  action.value = name
  receipt.value = entry
  error.value = ''
  proofFile.value = null
  proofReady.value = false
  Object.assign(form, { quantity:'', location:'', timestamp:name==='proof' ? '' : timestamp,
    packageCode:'', evidenceRef:'', evidenceSource:'', evidenceType:'', basis:'',
    handoffLineId: props.handoffLineId && name==='receive' ? String(props.handoffLineId) : '' })
}
watch(() => props.lot, (lot, old) => {
  if (lot.returnLineId !== old?.returnLineId) notice.value = ''
  else if (!notice.value) notice.value = '原提交已确认。'
  if (!proofPending.value) begin('')
}, { immediate:true })

watch([() => props.proofMode, () => props.lot.returnLineId], async ([proofMode]) => {
  const generation = ++proofGeneration
  closeStoredPhoto()
  proofPending.value = null
  proofSending.value = proofRestoring.value = false
  if (!proofMode) return
  begin('')
  proofRestoring.value = true
  try {
    const record = await proofJournal.value.read()
    if (generation !== proofGeneration || !record) return
    proofPending.value = record
    proofFile.value = record.file
    action.value = 'proof'
    Object.assign(form, { evidenceType:record.proof.evidenceType, basis:record.proof.basis,
      timestamp:record.proof.actualAt || '', evidenceRef:record.proof.evidenceRef || '', evidenceSource:record.proof.evidenceSource || '' })
  } catch {
    if (generation === proofGeneration) error.value = '无法恢复原凭证照片，请检查浏览器存储。'
  } finally {
    if (generation === proofGeneration) proofRestoring.value = false
  }
}, { immediate:true })

function showProofPhoto(photo) {
  const lotId = String(props.lot.returnLineId), photoId = String(photo.photoId)
  if (![lotId,photoId].every(id => /^[1-9]\d*$/.test(id))) return
  const path = `/mes/coating/lots/${lotId}/proof-photos/${photoId}/content`
  if (photo.contentUrl !== path) return
  void openStoredPhoto(path, { originalOnly:true, filename:photo.originalName || '镀层凭证照片' })
}

async function sendProof(body) {
  if (proofSending.value || proofRestoring.value || props.pending || props.posting) return
  const generation = proofGeneration, lotId = props.lot.returnLineId, journal = proofJournal.value
  proofSending.value = true
  error.value = ''
  let record = proofPending.value
  try {
    record ||= await journal.prepare(proofFile.value, { proof:body })
    if (generation === proofGeneration) proofPending.value = record
    const data = new FormData()
    for (const [key,value] of Object.entries(record.proof)) data.append(key, String(value))
    data.append('operationId',record.operationId)
    data.append('files',record.file,record.file.name)
    const response = await api(`/mes/coating/lots/${lotId}/proof`, {
      method:'POST', body:data, timeoutMs:120000, headers:{ 'Idempotency-Key':record.operationId }
    })
    if (String(response.data?.returnLineId) !== String(lotId) || !response.data.proofPhotos?.length) {
      throw new Error('凭证照片结果尚未确认，请重试原提交。')
    }
    await journal.clear(record)
    if (generation !== proofGeneration) return
    proofPending.value = null
    notice.value = '已登记镀层放行凭证。'
    emit('saved',response)
  } catch (failure) {
    if (record && failure.code >= 400 && failure.code < 500 && failure.code !== 401 && !failure.uncertain) {
      try {
        await journal.clear(record)
        if (generation === proofGeneration) proofPending.value = null
      } catch { /* Keep the original request recoverable when browser storage cannot be accessed. */ }
    }
    if (generation === proofGeneration) error.value = failure.message
  } finally {
    if (generation === proofGeneration) proofSending.value = false
  }
}

onBeforeUnmount(() => { proofGeneration++ })

function stamp(value) {
  return value ? String(value).replace('T',' ').slice(0,19) : '—'
}
function canReconcile(entry) {
  return !props.proofMode && props.lot.canMakeup && entry.canReconcile === true && amount(entry.linkedQuantity)<amount(entry.quantity)
}
function chooseHandoff() {
  if (!handoff.value) {
    form.quantity = ''
    form.evidenceRef = ''
    return
  }
  form.quantity = amount(handoff.value.quantity)
  form.evidenceRef = 'H-' + handoff.value.handoffLineId
  if (handoff.value.handoffAt) form.timestamp = String(handoff.value.handoffAt).replace(' ','T').slice(0,16)
}

const formReason = computed(() => {
  if (action.value==='proof') {
    if (proofLocked.value) return proofLockReason.value
    if (!mayProof.value) return '本批暂不能登记凭证，请联系主管核对放行和收货记录。'
    if (form.evidenceType === 'ORIGINAL') {
      if (!form.evidenceSource.trim()) return '请填写原始凭证来源。'
      if (!form.evidenceRef.trim()) return '请填写原始凭证编号。'
      if (!form.timestamp) return '请选择凭证实际时间。'
    } else if (form.evidenceType !== 'INSPECT_NOW') return '请先选择凭证方式。'
    if (!form.basis.trim()) return '请填写核实依据。'
    return proofReady.value ? '' : proofFile.value ? '请等待照片预览，打不开时请重新选择。' : '请拍照或从相册添加凭证照片。'
  }
  const receiving = action.value === 'receive'
  if (!receiving && (action.value !== 'reconcile' || !receipt.value)) return '请先选择要核对的收货回执。'
  const limit = receiving ? receiveLimit.value : reconcileLimit.value
  const quantity = Number(form.quantity)
  if (!(limit > 0)) return '本批没有可登记的件数，请核对交接和实收记录。'
  if (!Number.isSafeInteger(quantity) || quantity <= 0) return '请填写' + (receiving ? '实收' : '交出') + '件数，须为 1 到 ' + limit + ' 的整数。'
  if (quantity > limit) return '超出可登记数量 ' + (quantity - limit) + ' 件，请核对后填写，最多 ' + limit + ' 件。'
  if (receiving && !form.location.trim()) return '请填写实物所在工位。'
  if (!form.timestamp) return receiving ? '请选择实际到货时间。' : '请选择实际交接时间。'
  if (!receiving && !form.evidenceRef.trim()) return '请填写依据编号或包件标识。'
  if (!receiving && !form.basis.trim()) return '请填写核对依据。'
  return ''
})
const valid = computed(() => !formReason.value)
async function submit() {
  if (sending.value || props.pending || !valid.value) return
  const mode = action.value
  const body = {quantity:Number(form.quantity), actualAt:form.timestamp}
  if (form.handoffLineId) body.handoffLineId = Number(form.handoffLineId)
  let actionPath
  if (mode === 'receive') {
    actionPath = 'exception-receive'
    body.location = form.location.trim()
    if (form.packageCode.trim()) body.packageCode = form.packageCode.trim()
  } else if (mode === 'proof') {
    body.quantity = amount(props.lot.quantity)
    body.evidenceType = form.evidenceType
    body.basis = form.basis.trim()
    if (form.evidenceType === 'ORIGINAL') {
      body.evidenceSource = form.evidenceSource.trim()
      body.evidenceRef = form.evidenceRef.trim()
    } else {
      delete body.actualAt
    }
    await sendProof(body)
    return
  } else {
    actionPath = 'reconcile'
    body.receiptId = receipt.value.receiptId
    body.evidenceRef = form.evidenceRef.trim()
    body.basis = form.basis.trim()
  }
  try {
    const response = await props.send('/mes/coating/lots/' + props.lot.returnLineId + '/' + actionPath, body)
    notice.value = mode === 'receive' ? '已保存异常收货。' : '补报审批已通过。'
    emit('saved',response)
  } catch (failure) {
    error.value = failure.message
  }
}
</script>

<template>
  <el-dialog :model-value="true" :title="proofMode ? '镀层放行凭证' : reviewMode ? '补报审批' : '异常收货'" width="min(94vw,570px)" append-to-body
    :close-on-click-modal="false" :close-on-press-escape="!sending" :show-close="!sending" @close="emit('close')">
    <div class="plating-detail receipt-detail">
      <dl class="plating-identity">
        <div><dt>流水号</dt><dd>{{ lot.serialNo }}</dd></div>
        <div><dt>批次</dt><dd>{{ lot.sourceBatch }} · R-{{ lot.returnLineId }}</dd></div>
        <div><dt>上一站</dt><dd>{{ lot.sourceName || '电镀' }}</dd></div>
        <div><dt>收货工序</dt><dd>{{ lot.targetName || '上色' }}</dd></div>
      </dl>
      <div class="plating-metrics">
        <span>实收 <b>{{ amount(lot.physicalQuantity) }}</b></span>
        <span>上游交出 <b>{{ amount(lot.sentQuantity) }}</b></span>
        <span>已关联交接 <b>{{ amount(lot.handedQuantity) }}</b></span>
        <span v-if="lot.differenceQuantity > 0">差额待核对 <b>{{ lot.differenceQuantity }}</b></span>
      </div>
      <p v-if="proofMode && lot.checkMode === 'REQUIRED'">本批实回 {{ lot.quantity }} 件 · 已登记凭证 {{ amount(lot.proofQuantity) }} 件</p>
      <p v-else-if="proofMode" class="plating-help">本批无需登记镀层放行凭证。</p>
      <section v-if="proofMode && lot.proofPhotos?.length" class="plating-form-line" aria-label="已留存凭证照片">
        <strong>已留存凭证照片 {{ lot.proofPhotos.length }} 张</strong>
        <div class="plating-detail-actions">
          <button v-for="(photo,index) in lot.proofPhotos" :key="photo.photoId" type="button" class="plating-secondary"
            @click="showProofPhoto(photo)">查看凭证原图 {{ index + 1 }}</button>
          <button v-if="storedPhotoUrl" type="button" class="plating-secondary" @click="closeStoredPhoto">收起原图</button>
        </div>
        <p v-if="storedPhotoLoading" role="status">正在读取凭证原图…</p>
        <p v-if="storedPhotoError" role="alert">{{ storedPhotoError }}</p>
        <img v-if="storedPhotoUrl" :src="storedPhotoUrl" alt="镀层凭证原图" class="stored-proof-photo">
      </section>
      <p v-if="lot.releaseBlockReason" class="plating-notice error">{{ lot.releaseBlockReason }}</p>
      <p v-if="handoffNeedsApproval" class="plating-notice error">该批已有异常收货回执，请由高级职工关联原交接并审批。</p>
      <p v-if="!reviewMode && !proofMode && rest < remaining" class="action-reason" role="status">本批含已派给其他人的交接，请由指定人员本人签收。当前账号可收 {{ rest }} 件。</p>
      <p v-if="lot.needsPackageReview" class="plating-notice error">{{ lot.reviewReason || '请联系班组长核对交接记录和实物包件。' }}</p>
      <p v-if="notice" class="plating-notice success" role="status">{{ notice }}</p>
      <p v-if="pending" class="plating-notice error" role="status">上次提交结果待确认。<button type="button" :disabled="posting" @click="retry">重试原提交</button>
        <small v-if="posting" class="action-reason" role="status">正在核对原提交，请稍候。</small>
      </p>
      <p v-if="retryError || error" class="plating-notice error" role="alert">{{ retryError || error }}</p>

      <button v-if="mayReceive && !action && !pending" type="button" class="plating-primary" @click="begin('receive')">
        {{ handoffLineId || amount(lot.sentQuantity)>0 ? '登记实物实收' : '实物已到，上一道未报' }}
      </button>
      <button v-if="mayProof && !action && !pending" type="button" class="plating-primary" :disabled="proofRestoring" @click="begin('proof')">登记镀层放行凭证</button>
      <small v-if="mayProof && !action && !pending && proofRestoring" class="action-reason" role="status">{{ proofLockReason }}</small>

      <section v-for="entry in lot.receipts" :key="entry.receiptId" class="plating-form-line">
        <strong>收货回执 #{{ entry.receiptId }} · 实收 {{ entry.quantity }} 件</strong>
        <span v-if="amount(entry.linkedQuantity)<amount(entry.quantity)">待补报审批 {{ amount(entry.quantity)-amount(entry.linkedQuantity) }} 件</span>
        <span v-else>已关联交接 {{ entry.linkedQuantity }} 件</span>
        <span v-if="entry.location">实物所在工位 {{ entry.location }}</span>
        <span v-if="entry.packageCode">包件标识 {{ entry.packageCode }}</span>
        <span>收货人 {{ entry.actorName || entry.actorId || '—' }} · 到货 {{ stamp(entry.actualAt) }} · 登记 {{ stamp(entry.enteredAt) }}</span>
        <div v-if="canReconcile(entry) && !pending && action!=='reconcile'" class="plating-detail-actions">
          <button type="button" class="plating-primary" @click="begin('reconcile',entry)">核对此笔收货</button>
        </div>
      </section>

      <form v-if="action && !pending" class="plating-form receipt-form" @submit.prevent="submit">
        <template v-if="action==='receive'">
          <label>实收件数<input v-model.number="form.quantity" type="number" min="1" step="1" :max="receiveLimit" inputmode="numeric" required></label>
          <label>实物所在工位<input v-model.trim="form.location" type="text" maxlength="160" placeholder="如上色一组待料架" required></label>
          <label>包件标识（如有）<input v-model.trim="form.packageCode" type="text" maxlength="120"></label>
          <label>实际到货时间<input v-model="form.timestamp" type="datetime-local" required></label>
        </template>
        <template v-else-if="action==='proof'">
          <p>放行数量按本批实际回厂数量登记，共 {{ lot.quantity }} 件。</p>
          <label>凭证方式<select v-model="form.evidenceType" :disabled="proofLocked" required>
            <option value="">请选择</option>
            <option value="ORIGINAL">核对原始凭证</option>
            <option value="INSPECT_NOW">现场实检</option>
          </select></label>
          <small v-if="proofLocked" class="action-reason" role="status">{{ proofLockReason }}</small>
          <template v-if="form.evidenceType==='ORIGINAL'">
            <label>原始凭证来源<input v-model.trim="form.evidenceSource" maxlength="120" :disabled="proofLocked" required></label>
            <label>原始凭证编号<input v-model.trim="form.evidenceRef" maxlength="120" :disabled="proofLocked" required></label>
            <label>凭证实际时间<input v-model="form.timestamp" type="datetime-local" :disabled="proofLocked" required></label>
          </template>
          <p v-if="form.evidenceType==='INSPECT_NOW'" class="plating-help">按提交时的现场实检时间登记。</p>
          <label>核实依据<textarea v-model.trim="form.basis" rows="2" maxlength="250" :disabled="proofLocked" required></textarea></label>
          <CoatingProofPhoto v-model:file="proofFile" :disabled="proofLocked" :disabled-reason="proofLockReason" @ready="proofReady = $event" />
        </template>
        <template v-else>
          <strong>核对收货回执 #{{ receipt.receiptId }} · 实收 {{ receipt.quantity }} 件</strong>
          <label v-if="availableHandoffs.length">上游后补的交接记录<select v-model="form.handoffLineId" @change="chooseHandoff">
            <option value="">填写新补报</option>
            <option v-for="line in availableHandoffs" :key="line.handoffLineId" :value="String(line.handoffLineId)">H-{{ line.handoffLineId }} · 交出 {{ line.quantity }} 件</option>
          </select></label>
          <label>实际交出件数<input v-model.number="form.quantity" type="number" min="1" step="1" :max="reconcileLimit" inputmode="numeric" required></label>
          <p v-if="difference" class="plating-help">实收仍为 {{ receipt.quantity }} 件，差额 {{ difference }} 件待核对。</p>
          <label>实际交接时间<input v-model="form.timestamp" type="datetime-local" required></label>
          <label>依据编号或包件标识<input v-model.trim="form.evidenceRef" type="text" maxlength="120" required></label>
          <label>核对依据<textarea v-model.trim="form.basis" rows="2" maxlength="350" placeholder="如核对原交接单和包件标识" required></textarea></label>
        </template>
        <div class="plating-detail-actions">
          <button v-if="action==='proof' && proofPending" type="button" class="plating-primary" :disabled="sending" @click="sendProof()">
            {{ proofSending ? '正在登记凭证…' : '重试原凭证提交' }}
          </button>
          <button v-else type="submit" class="plating-primary" :disabled="sending || !valid">{{ action==='receive' ? '保存异常收货' : action==='proof' ? '确认登记凭证' : '确认补报审批' }}</button>
          <button type="button" class="plating-secondary" :disabled="sending || (action==='proof' && !!proofPending)" @click="begin('')">取消填写</button>
        </div>
        <small v-if="sending || formReason" class="action-reason" role="status">
          {{ sending ? '正在提交，请稍候。' : action==='proof' && proofPending ? '原凭证结果待确认，暂不能取消，请先重试。' : formReason }}
        </small>
      </form>

      <details v-if="handoffEvents.length" class="plating-record">
        <summary>交接及登记记录</summary>
        <div v-for="entry in handoffEvents" :key="entry.eventId" class="plating-line">
          <strong>{{ eventNames[entry.eventType] }} · {{ entry.quantity }} 件</strong>
          <p>{{ entry.actorName || entry.actorId }} · 实际 {{ stamp(entry.actualAt) }} · 登记 {{ stamp(entry.enteredAt) }}</p>
          <p v-if="entry.receiptId">收货回执 #{{ entry.receiptId }}</p>
          <p v-if="entry.basis">{{ entry.basis }}</p>
        </div>
      </details>
    </div>
    <template #footer>
      <button type="button" class="plating-secondary" :disabled="sending" @click="emit('close')">返回工作台</button>
      <small v-if="sending" class="action-reason" role="status">请等提交完成后再返回。</small>
    </template>
  </el-dialog>
</template>

<style scoped src="../views/plating-workspace.css"></style>
<style scoped>
.receipt-form { max-height:none; overflow:visible; padding:10px; border:1px solid #d1ddd4; border-radius:9px; }
.receipt-detail { max-height:66dvh; }
.stored-proof-photo { display:block; max-width:100%; max-height:55vh; object-fit:contain; margin:auto; }
</style>
