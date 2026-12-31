<script setup>
import { computed, reactive, ref } from 'vue'
import { useSession } from '../session'
import { api } from '../api'
import { operationJournal } from '../operations'
import { customerStatus } from '../shipping'
import { formatMinute } from '../format-minute'
import { useImagePreview } from '../image-preview'
import ShippingPhoto from './ShippingPhoto.vue'

const props = defineProps({ order:{type:Object,required:true}, loading:Boolean })
const emit = defineEmits(['busy','refresh'])
const session = useSession()
const order = props.order
const path = '/mes/shipping/customers/' + order.workorderId
const journal = operationJournal(sessionStorage, session.user.userId, 'customer:'+order.workorderId)
const pending = ref(journal.read()), busy = ref(false), error = ref(''), reporting = ref(false)
const received = ref(false), clear = ref(false)
const report = reactive({feedback:'',batchRef:'',photoId:null})
const decisions = reactive(Object.fromEntries((order.complaints || []).map(c => [c.id,{responsibility:'',decision:'',result:''}])))
const sales = session.permissions.includes('mes:sales:work')
const judge = session.permissions.includes('mes:service:judge')
const canReport = sales && order.canReport
const canClose = sales && (order.canConfirm || order.canReport) && !order.confirmedAt && order.flowStatus !== 'CLOSED' && !['CLOSED','LEGACY'].includes(order.customerStatus)
const traceAllowed = session.can('mes:pro:workorder:list')
const source = c => order.batches?.find(b => b.batchRef === c.batchRef)
const artworkAllowed = session.permissions.includes('mes:order:artwork:read') && order.artworkUrl === path+'/artwork'
const { url:artwork, error:artError, loading:artLoading, open:preview, close:closeArtwork } = useImagePreview()
const wait = computed(() => props.loading ? '正在刷新订单，请稍候。' : busy.value ? '正在保存，请等待结果。'
  : pending.value ? '上次结果待确认，请重试原操作核对回执。'
  : !Number.isSafeInteger(order.version) ? '缺少订单版本，请刷新后重新核对。' : '')
const confirmIssue = computed(() => wait.value ||
  (reporting.value || report.feedback.trim() || report.photoId ? '正在登记售后，请先提交处理，或核实后清空未提交资料。' : '') ||
  (order.customerStatus === 'AFTER_SALES' ? '售后尚未解决，请主管判责、业务员登记处理结果后再核实。'
    : !order.canConfirm || order.customerStatus !== 'PENDING' ? '请业务员核实发货和售后记录后再办理。'
      : !received.value || !clear.value ? '请业务员向客户核实收货及质量情况。客户未回复时保留待办。' : ''))
const reportIssue = computed(() => wait.value || (!report.feedback.trim() ? '请填写客户反馈。'
  : !report.photoId ? '请上传本次问题照片。' : ''))
const resolved = c => !!c.result || c.status === 'RESOLVED'
const canJudge = c => judge && !resolved(c) && !c.decision && !c.judgeBlockedReason && (c.canJudge ?? order.canJudge)
const canResolve = c => sales && !resolved(c) && !!c.decision && !c.resolveBlockedReason && (c.canResolve ?? order.canResolve)
function issue(c) {
  const d = decisions[c.id]
  if (wait.value) return wait.value
  if (canJudge(c)) return d.responsibility.trim() && d.decision.trim() ? '' : '请主管填写责任工序与判责意见。'
  if (canResolve(c)) return d.result.trim() ? '' : '请业务员核实后填写处理结果。'
  return ''
}
const messages = {confirm:'客户收货及质量已核实，业务员已关单。',complaints:'已登记售后，待主管判责。',judge:'判责已保存，待业务员核实处理结果。',resolve:'已保存售后处理结果。'}

async function submit(action = '', fields = {}, problem = '') {
  if (busy.value || props.loading || problem || (action && wait.value)) return
  if (!action && !pending.value) return
  error.value = ''
  busy.value = true
  emit('busy',true)
  let notice = ''
  try {
    if (action) journal.prepare(path + '/' + action, {expectedVersion:order.version,...fields})
    const operation = journal.read()
    const suffix = operation?.url?.slice(path.length + 1) || ''
    if (!operation?.url?.startsWith(path+'/') || !/^(confirm|complaints|complaints\/[1-9]\d*\/(judge|resolve))$/.test(suffix)
      || operation.method || !operation.body?.operationId) throw new Error('待确认记录异常，请联系主管核对本单。')
    await journal.send(api, ({data}) => {
      if (String(data?.workorderId) !== String(order.workorderId) || data?.operationId !== operation.body.operationId)
        throw new Error('回执与本单不匹配，请重试原操作。')
    })
    notice = '流水号 ' + order.serialNo + ' · ' + messages[suffix.split('/').at(-1)]
  } catch (e) {
    error.value = e.message
    if (e.code === 409) notice = '订单状态已变化，请核对最新记录后再操作。'
  } finally {
    pending.value = journal.read()
    busy.value = false
    emit('busy',false)
  }
  if (notice) emit('refresh', notice)
}
function addComplaint() {
  if (!canReport) return
  submit('complaints', { feedback:report.feedback.trim(),photoId:report.photoId,
    ...(report.batchRef ? {batchRef:report.batchRef} : {}) }, reportIssue.value)
}
function decide(c) {
  const d = decisions[c.id]
  if (canJudge(c)) submit('complaints/'+c.id+'/judge',{responsibility:d.responsibility.trim(),decision:d.decision.trim()},issue(c))
  else if (canResolve(c)) submit('complaints/'+c.id+'/resolve',{result:d.result.trim()},issue(c))
}
</script>

<template>
  <article class="customer-order">
    <header>
      <h2>流水号 {{ order.serialNo }} <span>{{ customerStatus(order.customerStatus) }}</span></h2>
      <p>图号 {{ order.designNo || '待核' }} · 实发 {{ order.shippedQuantity ?? '待核' }} 件 · <time>{{ formatMinute(order.shippedAt) }}</time></p>
      <p v-if="order.artworkId">发货核对图稿 #{{ order.artworkId }}</p>
      <template v-if="artworkAllowed">
        <button type="button" :disabled="artLoading" @click="preview(order.artworkUrl,{originalOnly:true})">查看发货时核对的原稿</button>
        <small v-if="artLoading" class="action-reason">正在读取本单快照，请稍候。</small>
        <p v-if="artError" role="alert">{{ artError }}</p>
        <el-dialog v-if="artwork" :model-value="true" title="发货时核对的原稿" width="min(96vw, 960px)" append-to-body @close="closeArtwork">
          <img :src="artwork" alt="发货时核对的原稿" style="display:block;max-width:100%;margin:auto">
        </el-dialog>
      </template>
      <p v-if="order.confirmedAt">原关单时间 {{ formatMinute(order.confirmedAt) }} <span v-if="order.confirmedBy"> · {{ order.confirmedBy }}</span></p>
      <router-link v-if="traceAllowed" :to="{name:'order',params:{id:order.workorderId},query:{tab:'progress'}}">查看原单图稿和检验历史</router-link>
      <p v-if="wait" class="action-reason" role="status">{{ wait }}</p>
      <button v-if="pending" :disabled="busy || loading" @click="submit()">重试原操作</button>
      <p v-if="error" role="alert">{{ error }}</p>
    </header>

    <section v-if="canReport">
      <button :disabled="!!wait" :aria-expanded="reporting" @click="reporting = !reporting">{{ reporting ? '收起售后登记' : '登记售后' }}</button>
      <form v-if="reporting" @submit.prevent="addComplaint">
        <fieldset :disabled="!!wait">
          <label>客户反馈<textarea v-model="report.feedback" rows="3" maxlength="1000"></textarea></label>
          <label>问题批次
            <select v-model="report.batchRef">
              <option value="">来源待核</option>
              <option v-for="b in order.batches" :key="b.batchRef" :value="b.batchRef">{{ b.label }}</option>
            </select>
          </label>
          <ShippingPhoto v-model="report.photoId" :order-id="order.workorderId" :version="order.version" purpose="COMPLAINT" :disabled="!!wait" :disabled-reason="wait"/>
        </fieldset>
        <small v-if="reportIssue" class="action-reason">{{ reportIssue }}</small>
        <button class="primary" :disabled="!!reportIssue">提交售后</button>
        <button type="button" :disabled="!!wait" @click="report.feedback = report.batchRef = ''; report.photoId = null; reporting = false">取消本次登记</button>
      </form>
    </section>
    <section v-for="c in order.complaints" :key="c.id">
      <h3>售后 #{{ c.id }} · {{ resolved(c) ? '已解决' : c.decision ? '待核实结果' : '待主管判责' }}</h3>
      <small>{{ formatMinute(c.createdAt) }} · {{ source(c)?.label || c.batchRef || '来源待核' }} <span v-if="c.createdBy"> · 登记人 #{{ c.createdBy }}</span></small>
      <p v-if="source(c)?.inspections">检验记录 #{{ source(c).inspections }} · 合格 {{ source(c).qualified ?? '待核' }} 件</p>
      <details v-if="source(c)?.inspectionHistory?.length">
        <summary>查看本批检验历史</summary>
        <p v-for="record in source(c).inspectionHistory" :key="record.id">
          #{{ record.id }} · {{ formatMinute(record.inspectedAt) }} · 实检 {{ record.quantity ?? '待核' }} 件 ·
          合格 {{ record.qualified ?? '待核' }} 件 · 返镀 {{ record.replate ?? '待核' }} 件 · 不良 {{ record.defects ?? '待核' }} 件
        </p>
      </details>
      <p>客户反馈　{{ c.feedback }}</p>
      <ShippingPhoto v-if="c.photoId" :order-id="order.workorderId" :model-value="c.photoId" purpose="COMPLAINT" readonly />
      <p>责任工序　{{ c.responsibility || '待核' }}</p>
      <p v-if="c.decision">判责意见　{{ c.decision }} <small v-if="c.judgedBy"> · 主管 #{{ c.judgedBy }} · {{ formatMinute(c.judgedAt) }}</small></p>
      <p v-if="resolved(c)">处理结果　{{ c.result }} <small v-if="c.resolvedBy"> · 业务员 #{{ c.resolvedBy }} · {{ formatMinute(c.resolvedAt) }}</small></p>
      <form v-else-if="canJudge(c) || canResolve(c)" @submit.prevent="decide(c)">
        <fieldset :disabled="!!wait">
          <template v-if="canJudge(c)">
            <label>责任工序<input v-model="decisions[c.id].responsibility" maxlength="80"></label>
            <label>判责意见<textarea v-model="decisions[c.id].decision" maxlength="500" rows="2"></textarea></label>
          </template>
          <label v-else>处理结果<textarea v-model="decisions[c.id].result" maxlength="1000" rows="3"></textarea></label>
        </fieldset>
        <small v-if="issue(c)" class="action-reason">{{ issue(c) }}</small>
        <button class="primary" :disabled="!!issue(c)">{{ canJudge(c) ? '提交判责' : '确认售后已解决' }}</button>
      </form>
      <template v-else-if="judge && !c.decision && c.judgeBlockedReason">
        <small class="action-reason">{{ c.judgeBlockedReason }}</small>
        <button type="button" class="primary" disabled>提交判责</button>
      </template>
      <template v-else-if="sales && c.decision && c.resolveBlockedReason">
        <small class="action-reason">{{ c.resolveBlockedReason }}</small>
        <button type="button" class="primary" disabled>确认售后已解决</button>
      </template>
    </section>
    <section v-if="canClose">
      <h3>核实客户收货</h3>
      <fieldset v-if="order.canConfirm && order.customerStatus === 'PENDING'" :disabled="!!wait">
        <label class="check"><input v-model="received" type="checkbox">客户已确认收货</label>
        <label class="check"><input v-model="clear" type="checkbox">客户已确认无质量问题</label>
      </fieldset>
      <small v-if="confirmIssue" class="action-reason">{{ confirmIssue }}</small>
      <button class="primary" :disabled="!!confirmIssue" @click="submit('confirm',{received:true,noQualityIssue:true},confirmIssue)">业务员确认关单</button>
    </section>
  </article>
</template>

<style scoped>
.customer-order { margin-top:12px; background:#fff; border:1px solid #d4e1d9; border-top:3px solid #175e4a; border-radius:8px; overflow-wrap:anywhere }
header, section, fieldset, form, label { display:grid; gap:8px; min-width:0; justify-items:stretch }
header, section { padding:14px; border-bottom:1px solid #e0eae5 }
header { background:#f4f8f5 }
h2, h3, p, fieldset { margin:0 }
h2 { display:flex; gap:8px; flex-wrap:wrap; justify-content:space-between; font-size:19px }
h2 span, h3 { font-size:16px }
time { white-space:nowrap }
p, small { line-height:1.6 }
fieldset { padding:0; border:0 }
input, textarea, select, button { min-width:0; width:100%; box-sizing:border-box; color:inherit; border:1px solid #c5d9cf; border-radius:6px; background:white; padding:9px; font:inherit; min-height:44px }
button { font-weight:600; cursor:pointer }
.check { display:flex; align-items:center; min-height:40px }
.check input { width:19px; height:19px; min-height:0; accent-color:#175e4a }
summary { min-height:40px; cursor:pointer; color:#175e4a; line-height:40px }
.primary { color:white; background:#175e4a; border-color:#175e4a }
button:disabled { opacity:.55; cursor:default }
[role=alert] { color:#aa3118 }
</style>
