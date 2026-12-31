<template>
  <view class="page-shell coloring-page">
    <view class="surface header">
      <text class="title">上色作业</text>
      <text v-if="readOnly" class="action-reason">当前账号仅可查看进度，如需操作请联系管理员开通上色操作权限。</text>
      <text v-else class="hint">扫码录入 → 收料 → 分工 → 进度 → 质检 → 报工</text>
    </view>

    <view v-if="error" class="surface error">{{ error }}
      <button v-if="failedPage && !loading" class="quiet-button" @tap="load(failedPage)">重试第 {{ failedPage }} 页</button>
    </view>

    <!-- 上色作业只有生产任务这一个视图。 -->
    <view class="surface box view-tabs">
      <text class="view-tab active">生产任务</text>
    </view>

    <!-- Intake -->
    <view v-if="!readOnly" class="surface box">
      <button class="primary-button" :disabled="saving" :loading="saving" @tap="scan">扫码录入</button>
      <input v-model.trim="manualOrder" class="field-control input" placeholder="或输入工单号" @confirm="intake(manualOrder)" />
      <button class="quiet-button" :disabled="!manualOrder || saving" @tap="intake(manualOrder)">录入</button>
      <text v-if="saving || !manualOrder" class="action-reason">{{ saving ? savingReason : '缺少工单号，请先输入工单号或点“扫码录入”。' }}</text>
      <text v-if="intakeMsg" class="hint">{{ intakeMsg }}</text>
    </view>

    <!-- Filters -->
    <view class="surface box">
      <input v-model.trim="filters.search" class="field-control input" placeholder="工单号 / 型号 / 款号" @confirm="load(1)" />
      <picker :range="statusOptions" range-key="label" @change="onStatusChange">
        <button class="quiet-button">进度：{{ statusLabel }}</button>
      </picker>
      <text v-if="loading" class="hint">正在更新上色任务。</text>
    </view>

    <!-- List -->
    <view v-for="item in rows" :key="item.id" class="surface card" @tap="open(item.id)">
      <view class="row"><text class="name">{{ item.serialNo || item.workOrderNo }}</text><text class="status">{{ item.todo }}</text></view>
      <text class="hint">订单号 {{ item.orderNo || item.workOrderNo }}</text>
      <text class="hint">{{ item.styleName || '上色作业' }} · {{ item.model || '' }}</text>
      <text class="hint">批量 {{ item.quantity }} 件 · 已分工 {{ item.assignedQty || 0 }} 件 · {{ assignmentLabel(item.assignmentPhase) }}</text>
    </view>
    <view v-if="!loading && !rows.length && !error" class="surface empty">暂无上色任务</view>
    <view v-if="page < pageCount && !failedPage" class="surface">
      <button class="quiet-button" :disabled="loading" @tap="load(page+1)">加载更多</button>
      <text v-if="loading" class="action-reason">正在加载任务，请等本页加载完再继续。</text>
    </view>

    <!-- Detail -->
    <view v-if="readingDetail" class="surface box">正在读取任务
      <button v-if="!saving" class="quiet-button" @tap="close">关闭</button>
    </view>
    <view v-if="detail" class="surface detail">
      <view class="row"><text class="title">{{ detail.serialNo || detail.workOrderNo }}</text><button class="quiet-button" :disabled="saving" @tap="close">关闭</button></view>
      <text v-if="saving" class="action-reason">{{ savingReason }}</text>
      <text class="hint">订单号 {{ detail.orderNo || detail.workOrderNo }} · {{ detail.todo }} · {{ detail.styleName || '上色作业' }} · 批量 {{ detail.quantity }} 件</text>
      <text v-if="notice" class="hint ok">{{ notice }}</text>
      <text v-if="detailError" class="hint err">{{ detailError }}</text>

      <!-- Step 1 receive -->
      <view class="step"><text class="step-title">一、收料</text>
        <block v-if="detail.status === 'WAIT_RECEIVE'">
          <text v-if="detailReadOnly" class="action-reason">{{ receiveReason }}</text>
          <block v-else>
            <input v-model="receivedQty" type="number" class="input" placeholder="实收数量" />
            <button class="primary-button" :loading="saving" :disabled="!!receiveReason" @tap="receive">确认收料</button>
            <text v-if="receiveReason" class="action-reason">{{ receiveReason }}</text>
          </block>
        </block>
        <text v-else class="hint">已收料 {{ detail.assignmentSummary?.total ?? detail.received_qty ?? detail.receivedQty ?? detail.quantity }} 件</text>
      </view>

      <!-- Step 2 assignment ledger -->
      <view v-if="detail.status !== 'WAIT_RECEIVE'" class="step"><text class="step-title">二、具体分工（流水记录）</text>
        <text v-if="detail.assignmentSummary" class="hint">总量 {{ detail.assignmentSummary.total }} · 已分配 {{ detail.assignmentSummary.assigned }} · 剩余 {{ detail.assignmentSummary.remain }}</text>
        <text v-if="detail.assignmentSummary?.remain < 0" class="warn">已超出总量 {{ -detail.assignmentSummary.remain }} 个，请核对</text>
        <view v-for="a in detail.assignments" :key="a.id" class="ledger-row">
          <text>{{ a.worker_name }} · {{ a.quantity }} 件</text>
          <text class="hint">{{ a.actor_name }} · {{ a.created_at }}</text>
        </view>
        <text v-if="!detail.assignments?.length" class="hint">尚未分工</text>
        <block v-if="pendingAssignment && !detailReadOnly">
          <text class="action-reason">{{ pendingAssignment.workerName }} {{ pendingAssignment.quantity }} 件分工待确认。请先查询原分工回执，勿重复追加。</text>
          <button class="quiet-button" :disabled="saving" @tap="checkOriginalAssignment">查询原分工回执</button>
          <button class="quiet-button" :disabled="saving" @tap="assign">重试原分工</button>
        </block>
        <text v-else-if="detailReadOnly && detail.status !== 'DONE'" class="action-reason">{{ assignReason }}</text>
        <block v-else-if="detail.status !== 'DONE'">
          <input v-model.trim="assignForm.workerName" class="input" placeholder="人员姓名（如 张三）" />
          <input v-model="assignForm.quantity" type="number" class="input" placeholder="分配数量" />
          <button v-if="remainingToAssign" class="quiet-button" :disabled="saving"
            @tap="assignForm.quantity=remainingToAssign">填入剩余 {{ remainingToAssign }} 件</button>
          <button class="quiet-button" :loading="saving" :disabled="!!assignReason" @tap="assign">{{ detail.assignments?.length ? '追加分工' : '添加分工' }}</button>
          <text v-if="assignReason" class="action-reason">{{ assignReason }}</text>
        </block>
      </view>

      <!-- Step 3 inspection -->
      <view class="step"><text class="step-title">三、质检</text>
        <text v-if="detail.status !== 'WAIT_RECEIVE' && detail.status !== 'WAIT_ASSIGN'" class="hint">待检 {{ pendingInspect }} 件 · 合格 {{ passedTotal }} 件</text>
        <block v-if="canInspect">
          <block v-if="!individualInspection">
            <input v-model="inspectForm.passedQty" type="number" class="input" placeholder="合格数量" />
            <input v-model="inspectForm.rejectedQty" type="number" class="input" placeholder="不合格数量" />
            <input v-model="inspectForm.reworkQty" type="number" class="input" placeholder="其中返工" />
            <input v-model.trim="inspectForm.reason" class="input" placeholder="原因（可选）" />
          </block>
          <button class="quiet-button" :loading="saving" :disabled="!!inspectionReason" @tap="inspect">确认质检</button>
        </block>
        <text v-if="inspectionReason" class="action-reason">{{ inspectionReason }}</text>
      </view>

      <!-- Step 4 report -->
      <view class="step"><text class="step-title">四、报工</text>
        <text v-if="reportReason" class="action-reason">{{ reportReason }}</text>
        <block v-for="r in pendingReports" :key="r.inspection_id">
          <text class="hint">质检 #{{ r.inspection_id }} · 合格 {{ r.passed_qty }} 件</text>
          <button class="primary-button" :disabled="!!reportReason" @tap="report(r.inspection_id)">确认报工</button>
        </block>
        <text v-if="!pendingReports.length && !reportReason" class="hint">{{ detail.status === 'DONE' ? '本批已完成报工' : '暂无待报工质检记录' }}</text>
      </view>
    </view>
  </view>
</template>

<script>
import { coloringRequest } from '../../utils/request'
import { getAccess, getUser, requireLogin } from '../../utils/auth'
import { assignmentCounts, assignmentSnapshot, checkAssignment, assignmentReceipt } from '../../../../web/src/coloring-assignment.js'

export default {
  data() {
    return {
      rows: [], loading: false, saving: false, error: '', access: getAccess(),
      detail: null, notice: '', detailError: '', page: 1, pageSize: 20, total: 0,
      listRequest:0, appliedFilter:'', failedPage:0, detailRequest:0, readingDetail:false,
      drafts:{}, userId:getUser()?.userId, pendingAssignment:null, assignmentConflict:'',
      filters: { search: '', status: '' }, statusOptions: [
        { value: '', label: '全部进度' }, { value: 'WAIT_RECEIVE', label: '待收料' },
        { value: 'WAIT_ASSIGN', label: '已收料待分工' }, { value: 'WAIT_INSPECT', label: '待质检' },
        { value: 'WAIT_REPORT', label: '待报工' }, { value: 'REWORK', label: '待返工' }, { value: 'DONE', label: '已完成' }
      ],
      manualOrder: '', intakeMsg: '', receivedQty: '',
      assignForm: { workerName: '', quantity: '' },
      inspectForm: { passedQty: '', rejectedQty: '0', reworkQty: '0', reason: '' },
    }
  },
  computed: {
    readOnly() { return !this.access.coloringOperate },
    detailReadOnly() { return this.readOnly || this.detail?.canOperate === false },
    savingReason() { return this.saving ? '正在保存上色记录，请等待结果，勿重复提交。' : '' },
    receiveReason() {
      if (this.detailReadOnly) return '当前账号仅可查看，请上色收料员清点后确认收料。'
      if (this.detail?.stepFlags?.canReceive === false) return '当前阶段无法收料，请刷新任务并核对收料记录。'
      const qty = Number(this.receivedQty)
      if (this.saving) return this.savingReason
      return Number.isInteger(qty) && qty > 0 ? '' : '实收数量为空或无效，请清点后填写大于 0 的整数。'
    },
    remainingToAssign() {
      const count = Number(this.detail?.assignmentSummary?.remain)
      return this.detail?.stepFlags?.canAssign !== false && Number.isSafeInteger(count) && count > 0 ? count : 0
    },
    assignReason() {
      if (this.detailReadOnly) return '当前账号仅可查看，请上色负责人核对分工。'
      if (this.saving) return this.savingReason
      if (this.pendingAssignment) return ''
      if (this.detail.stepFlags?.canAssign === false) {
        return this.detail.stepFlags.canEditAssign
          ? '实收件已全部分配。如需调整，请上色负责人在网页版上色作业修改已有分工。'
          : '已进入质检或报工，无法追加分工。请上色负责人核对分工记录。'
      }
      if (!this.assignForm.workerName) return '缺少分工人员，请填写实际作业人员姓名。'
      const qty = Number(this.assignForm.quantity)
      return Number.isInteger(qty) && qty > 0 ? '' : '分配数量为空或无效，请填大于 0 的整数。'
    },
    statusLabel() { const s = this.statusOptions.find(o => o.value === this.filters.status); return s ? s.label : '全部进度' },
    pageCount() { return Math.max(1, Math.ceil(this.total / this.pageSize)) },
    passedTotal() { return (this.detail?.inspections || []).reduce((s,i)=>s+Number(i.passed_qty || 0),0) },
    pendingInspect() {
      if (!this.detail) return 0
      if (this.detail.inspectionPendingQuantity != null) return this.detail.inspectionPendingQuantity
      const inspections = this.detail.inspections || []
      // 旧的整批质检没有分工编号，逐人待检数没有扣除这类记录。
      const hasLegacyInspection = inspections.some(row => row.assignment_id === null)
      if (this.detail.inspectionProgress?.length && !hasLegacyInspection) {
        return this.detail.inspectionProgress.reduce((sum, row) => sum + Number(row.remaining || 0), 0)
      }
      const received = this.detail.received_qty ?? this.detail.receivedQty ?? this.detail.quantity ?? 0
      const inspected = inspections.reduce((s,i)=>s+Number(i.passed_qty || 0)+Number(i.rejected_qty || 0)-Number(i.rework_qty || 0),0)
      return Math.max(0, received - inspected)
    },
    canInspect() { return !this.detailReadOnly && this.detail && ['WAIT_INSPECT','REWORK'].includes(this.detail.status) && this.pendingInspect > 0 },
    individualInspection() { return Array.isArray(this.detail?.inspectionProgress) },
    platingReason() {
      if (!this.detail?.platingPending) return ''
      const steps = {
        CONFIRM: '待签收，请上色收料员清点后签收',
        HANDOFF_REVIEW: '交接数量有差异，请电镀员与上色收料员核对',
        HANDOFF: '待交接，请电镀员把合格件交给上色',
        INSPECTION: '待质检，请电镀质检员检查后交货',
        REINSPECTION: '待复检，请电镀质检员复检后交货',
        RETURN: '未回货，请电镀员跟进并登记回货',
        REPLATE_RETURN: '返镀未回货，请电镀员跟进并登记回货',
        REPLATE: '待返镀，请电镀员安排返镀外发',
        DISPATCH: '未外发，请电镀员核对收料和暂扣记录',
        DEFECT: '不合格，请主管核对处理办法',
      }
      // 订单总量可能包含已批准的短缺，只展示实际未结记录。
      const rows = Array.isArray(this.detail.platingBlockers) ? this.detail.platingBlockers : []
      const reasons = rows.filter(row => row && typeof steps[row.kind] === 'string' && Number.isSafeInteger(row.quantity) && row.quantity > 0)
        .map(row => `${row.quantity} 件${steps[row.kind]}。`)
      return '电镀交接未完成，' + (reasons.join('') || '请电镀员核对交接记录。')
    },
    inspectionReason() {
      const { status, assignmentSummary, inspectionBlockedReason, stepFlags } = this.detail
      if (status === 'DONE' || (status === 'WAIT_REPORT' && !this.detail.inspectionPendingQuantity)) return ''
      if (this.detailReadOnly) return '当前账号仅可查看，请上色质检员处理质检。'
      if (this.saving) return this.savingReason
      if (inspectionBlockedReason) return inspectionBlockedReason + '。请上色负责人核对后刷新任务。'
      if (status === 'WAIT_RECEIVE') return '尚未收料，请上色收料员先确认实收数量。'
      if (status === 'WAIT_ASSIGN') {
        if (assignmentSummary?.remain > 0) return `还有 ${assignmentSummary.remain} 件未分工，请上色负责人在上方完成分工。`
        if (this.platingReason) return this.platingReason
        return '上色进度尚未完成，请上色负责人在网页版上色作业核对并完成进度。'
      }
      if (stepFlags?.canInspect === false && status !== 'WAIT_REPORT') return '当前阶段未开放质检，请上色负责人核对生产进度。'
      if (status === 'WAIT_REPORT' && this.detail.inspectionPendingQuantity > 0) {
        return `还有 ${this.pendingInspect} 件需补检，请质检员在网页版上色作业按分工录入。`
      }
      if (!this.canInspect) return ''
      // This form only submits totals. Jobs with a per-assignment ledger require inspection items.
      if (this.individualInspection) return this.detail.inspectionProgress.length
        ? `还有 ${this.pendingInspect} 件待检，需按人质检。请质检员在网页版上色作业按分工录入。`
        : '未找到有效分工，请上色负责人核对分工记录后再质检。'
      const quantities = [this.inspectForm.passedQty, this.inspectForm.rejectedQty, this.inspectForm.reworkQty].map(Number)
      if (!quantities.every(q => Number.isInteger(q) && q >= 0)) return '质检数量无效，请填大于或等于 0 的整数。'
      const [passed, rejected, rework] = quantities
      if (passed + rejected < 1) return '请填写合格或不合格数量，合计至少 1 件。'
      if (passed + rejected > this.pendingInspect) return `本次合计超过待检数量，请核对后填写，最多 ${this.pendingInspect} 件。`
      return rework > rejected ? '返工件数超过不合格件数，请核对返工数量。' : ''
    },
    reportReason() {
      const { status, reportBlockedReason, inspectionBlockedReason, stepFlags } = this.detail
      if (status === 'DONE') return this.pendingReports.length ? '本批已完成报工，请核对报工记录，勿重复提交。' : ''
      if (this.detailReadOnly) return '当前账号仅可查看，请有上色操作权限的人员核对后报工。'
      if (this.saving) return this.savingReason
      if (reportBlockedReason) return reportBlockedReason + '。请上色负责人核对后再报工。'
      if (inspectionBlockedReason || ['WAIT_RECEIVE', 'WAIT_ASSIGN'].includes(status)) return '质检尚未完成，请先按上方质检提示处理。'
      if (this.pendingInspect > 0 && (status !== 'WAIT_REPORT' || stepFlags?.canReport === false)) {
        return `还有 ${this.pendingInspect} 件待检，请上色质检员完成质检后再报工。`
      }
      if (status !== 'WAIT_REPORT' || stepFlags?.canReport === false) return '当前阶段未开放报工，请上色负责人核对质检和进度。'
      if (!this.passedTotal && this.detail.inspections?.length) return '暂无合格件，请上色质检员核对质检与返工记录。'
      return ''
    },
    pendingReports() {
      if (!this.detail) return []
      const reported = new Set((this.detail.reports || []).map(r => r.inspection_id))
      return (this.detail.inspections || []).filter(i => i.passed_qty > 0 && !reported.has(i.inspection_id))
    },
  },
  onShow() {
    if (!requireLogin()) return
    const user=getUser()?.userId
    if (this.userId!==user) {
      this.detailRequest++
      this.detail=this.pendingAssignment=null
      this.rows=[]
      this.drafts={}
      this.assignmentConflict=''
      this.userId=user
    }
    this.access=getAccess()
    this.load(1)
  },
  onUnload() { this.detailRequest++; this.listRequest++ },
  onPullDownRefresh() { this.load(1).finally(() => uni.stopPullDownRefresh()) },
  methods: {
    assignmentLabel(phase) { return { UNASSIGNED:'未分工', PARTIAL:'部分分工', FULL:'已全部分工' }[phase] || '' },
    onStatusChange(e) { this.filters.status = this.statusOptions[e.detail.value].value; this.load(1) },
    uuid() { return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => { const r = Math.random()*16|0; return (c==='x'?r:(r&3|8)).toString(16) }) },
    async load(target=1) {
      const { search,status } = this.filters
      const filter = JSON.stringify([search,status])
      const pageNum = this.appliedFilter===filter ? target : 1
      if (pageNum>1 && (this.loading || pageNum!==this.page+1)) return
      const request = ++this.listRequest
      this.loading = true
      this.error = ''
      try {
        const { data } = await coloringRequest('/jobs', { data:{ pageNum,pageSize:this.pageSize,search,status } })
        if (request!==this.listRequest || search!==this.filters.search || status!==this.filters.status) return
        if (!Array.isArray(data?.rows) || (data.pageNum!=null && Number(data.pageNum)!==pageNum))
          throw new Error('任务页码或列表不符')
        const rows = pageNum>1 ? this.rows : []
        const seen = new Set(rows.map(row=>String(row.id)))
        this.rows = rows.concat(data.rows.filter(row=>{
          const key = String(row.id)
          if (seen.has(key)) return false
          seen.add(key)
          return true
        }))
        this.total = data.total || 0
        this.page = pageNum
        this.appliedFilter = filter
        this.failedPage = 0
      } catch (e) {
        if (request===this.listRequest) {
          this.failedPage = pageNum
          const reason = e.message === 'timeout' ? '请求超时' : (e.message || '加载失败')
          this.error = reason+'，请重试第 '+pageNum+' 页。'
        }
      } finally { if (request===this.listRequest) this.loading=false }
    },
    keepDraft() {
      if (!this.detail || this.detailReadOnly) return
      this.drafts[this.detail.id] = {
        snapshot:assignmentSnapshot(this.detail), receivedQty:this.receivedQty,
        assignForm:this.pendingAssignment ? null : {...this.assignForm}, inspectForm:{...this.inspectForm}
      }
    },
    assignmentKey(id) {
      return 'forgeflow-mini-coloring-assignment:'+this.userId+':'+id
    },
    async open(id,confirmed=false) {
      if (this.saving && !confirmed) return
      const request = ++this.detailRequest
      const user = this.userId
      const current = () => request===this.detailRequest && user===getUser()?.userId
      if (!confirmed) {
        this.keepDraft()
        this.notice = ''
      } else delete this.drafts[id]
      this.detailError = this.error = ''
      this.detail = this.pendingAssignment = null
      this.readingDetail = true
      try {
        const { data } = await coloringRequest('/jobs/' + id)
        if (!current()) return
        if (String(data?.id)!==String(id)) throw new Error('上色任务编号不符，请重新打开。')
        const saved = uni.getStorageSync(this.assignmentKey(id))
        const previous=this.drafts[id]
        const draft = previous?.snapshot===assignmentSnapshot(data) ? previous : null
        if (previous && !draft) {
          delete this.drafts[id]
          if (!saved && (previous.assignForm?.workerName || previous.assignForm?.quantity ||
              previous.inspectForm.passedQty || previous.inspectForm.reason))
            this.detailError='实收、分工或质检记录已变化，原草稿未套用。请核对最新件数后重新填写。'
        }
        this.pendingAssignment = saved || null
        this.receivedQty = draft?.receivedQty ?? String(data.receivedQty ?? data.received_qty ?? data.quantity ?? '')
        this.assignForm = saved ? {workerName:saved.workerName,quantity:String(saved.quantity)}
          : draft?.assignForm || { workerName:'', quantity:'' }
        this.inspectForm = draft?.inspectForm || { passedQty:'', rejectedQty:'0', reworkQty:'0', reason:'' }
        this.detail = data
      } catch (e) { if (current()) this.error=[this.notice,e.message||'加载详情失败'].filter(Boolean).join('。') }
      finally { if (request===this.detailRequest) this.readingDetail=false }
    },
    close() {
      if (this.saving) return
      this.keepDraft()
      this.detailRequest++
      this.readingDetail=false
      this.detail=this.pendingAssignment=null
    },
    scan() {
      uni.scanCode({ scanType: ['qrCode'], success: r => this.intake(r.result || ''), fail: e => { if (!String(e.errMsg||'').includes('cancel')) uni.showToast({ title:'扫码失败，可手动输入', icon:'none' }) } })
    },
    async intake(payload) {
      if (!payload || this.saving) return
      this.saving = true; this.intakeMsg = ''
      try {
        const r = await coloringRequest('/scan', { method: 'POST', data: { payload } })
        this.intakeMsg = r.data?.duplicate ? '该二维码已录入' : '扫码录入成功，待确认收料'
        await this.load(1)
        if (r.data?.job?.id) await this.open(r.data.job.id,true)
      } catch (e) { this.intakeMsg = e.message || '扫码录入失败' } finally { this.saving = false }
    },
    async receive() {
      if (!this.detail || this.receiveReason) return
      const qty = Number(this.receivedQty)
      this.detailError = ''; this.notice = ''; this.saving = true
      try {
        await coloringRequest(`/jobs/${this.detail.id}/receive`, { method:'POST', data:{ operationId:this.uuid(), receivedQty:qty } })
        this.notice = '已确认收料，可以进行分工'
        await this.open(this.detail.id,true); await this.load(1)
      } catch (e) { this.detailError = e.message || '收料失败' } finally { this.saving = false }
    },
    async checkOriginalAssignment() {
      if (!this.detail || this.saving || this.detailReadOnly || !this.pendingAssignment || this.userId!==getUser()?.userId) return
      const id=this.detail.id, key=this.assignmentKey(id), request=this.detailRequest
      const payload=this.pendingAssignment
      this.saving=true
      this.detailError=this.notice=''
      try {
        const {data}=await coloringRequest('/jobs/'+id+'/assignments/receipt/'+encodeURIComponent(payload.operationId))
        if (request!==this.detailRequest || this.userId!==getUser()?.userId) return
        const message=assignmentReceipt(data,id,payload)
        if (message===null && this.assignmentConflict!==payload.operationId) {
          this.detailError='尚未查到原分工，请重试原分工，勿另行追加。'
          return
        }
        if (uni.getStorageSync(key)?.operationId===payload.operationId) uni.removeStorageSync(key)
        this.pendingAssignment=null
        this.assignmentConflict=''
        this.notice=message || '原分工提交冲突，已确认未入账。请核对最新分工，确需新增时重新填写。'
        await this.open(id,true)
        await this.load(1)
      } catch (e) {
        if (request===this.detailRequest && this.userId===getUser()?.userId)
          this.detailError='分工结果未确认，已保留原分工。'+(e.message||'请稍后再查。')
      } finally { this.saving=false }
    },
    async assign() {
      if (!this.detail || this.assignReason || this.saving || this.detailReadOnly) return
      const id=this.detail.id, key=this.assignmentKey(id), request=this.detailRequest
      if (!this.userId || this.userId!==getUser()?.userId) { this.detailError='账号已变化，请重新登录。'; return }
      this.detailError = this.notice = ''
      this.saving = true
      let payload, retry=false
      try {
        const saved=uni.getStorageSync(key)
        retry=!!(saved || this.pendingAssignment)
        payload = saved || this.pendingAssignment || {
          operationId:this.uuid(), workerName:this.assignForm.workerName.trim(), quantity:Number(this.assignForm.quantity),
          ...assignmentCounts(this.detail.assignmentSummary)
        }
        if (saved && saved.operationId!==this.pendingAssignment?.operationId) {
          this.pendingAssignment=saved
          this.detailError='有一笔分工待确认，请核对人员和数量，重试原分工。'
          return
        }
        if (!saved) uni.setStorageSync(key,payload)
        this.pendingAssignment = payload
        this.assignmentConflict = ''
        const { data } = await coloringRequest('/jobs/'+id+'/assignments', { method:'POST', data:{...payload} })
        const warning=checkAssignment(data,id,payload)
        if (uni.getStorageSync(key)?.operationId===payload.operationId) uni.removeStorageSync(key)
        if (request!==this.detailRequest || this.userId!==getUser()?.userId) return
        this.pendingAssignment=null
        this.assignmentConflict=''
        this.notice = '已记录 '+payload.workerName+' '+data.quantity+' 件。'+warning
        await this.open(id,true)
        await this.load(1)
      } catch (e) {
        if (request!==this.detailRequest || this.userId!==getUser()?.userId) return
        if (retry && !e.uncertain && e.code===409) this.assignmentConflict=payload.operationId
        if (!retry && !e.uncertain && [400,403,404,409,460].includes(e.code)) {
          if (uni.getStorageSync(key)?.operationId===payload?.operationId) uni.removeStorageSync(key)
          this.pendingAssignment = null
          if (e.code===409) {
            this.notice=(e.message||'分工已变化')+'。请核对最新分工后重新填写。'
            await this.open(id,true)
            return
          }
        }
        this.detailError = this.pendingAssignment ? '分工结果未确认，已保留原分工。请查询原分工回执。'+e.message : e.message || '分工保存失败'
      } finally { this.saving = false }
    },
    async inspect() {
      if (!this.canInspect || this.inspectionReason) return
      const passed = Number(this.inspectForm.passedQty), rejected = Number(this.inspectForm.rejectedQty), rework = Number(this.inspectForm.reworkQty)
      this.detailError = ''; this.notice = ''; this.saving = true
      try {
        await coloringRequest(`/jobs/${this.detail.id}/inspections`, { method:'POST', data:{ operationId:this.uuid(), passedQty:passed, rejectedQty:rejected, reworkQty:rework, reason:this.inspectForm.reason } })
        this.notice = '质检已记录'
        await this.open(this.detail.id,true); await this.load(1)
      } catch (e) { this.detailError = e.message || '质检失败' } finally { this.saving = false }
    },
    async report(inspectionId) {
      if (!this.detail || this.reportReason) return
      this.detailError = ''; this.notice = ''; this.saving = true
      try {
        const r = await coloringRequest(`/jobs/${this.detail.id}/reports`, { method:'POST', data:{ operationId:this.uuid(), inspectionId } })
        this.notice = r.data?.flowAdvanced ? '报工完成，主工单进度已同步' : '报工已保存'
        await this.open(this.detail.id,true); await this.load(1)
      } catch (e) { this.detailError = e.message || '报工失败' } finally { this.saving = false }
    },
  },
}
</script>

<style scoped>
.page-shell{padding:16px;background:#f4f6f8;min-height:100vh}
.surface{background:#fff;border-radius:10px;padding:14px;margin-bottom:12px;box-shadow:0 1px 3px rgba(0,0,0,.05)}
.header .title{font-size:18px;font-weight:600;display:block}
.hint{font-size:12px;color:#6b7280;display:block;margin-top:4px}
.hint.ok{color:#1b7a3d}.hint.err{color:#b3261e}
.warn{font-size:12px;color:#b45309;background:#fff7ed;padding:8px;border-radius:6px;display:block;margin:6px 0}
.error{color:#b3261e}
.card .row{display:flex;justify-content:space-between;align-items:center}
.card .name{font-size:15px;font-weight:600}.card .status{font-size:12px;color:#17634f}
.step{border-top:1px solid #eef0f3;padding-top:10px;margin-top:10px}
.step-title{font-size:14px;font-weight:600;display:block;margin-bottom:8px}
.input{border:1px solid #d1d5db;border-radius:6px;padding:8px;margin-bottom:8px;width:100%;box-sizing:border-box}
.field-control{font-size:14px}
.primary-button,.quiet-button{border:0;border-radius:6px;padding:9px 14px;margin:4px 0;font-size:14px}
.primary-button{background:#17634f;color:#fff}.quiet-button{background:#edf4f0;color:#285747}
.view-tabs{display:flex;gap:8px;padding:6px}
.view-tab{border-radius:8px;padding:8px 16px;font-size:14px;font-weight:600;color:#285747}
.view-tab.active{background:#17634f;color:#fff}
.ledger-row{padding:8px;background:#f8fafc;border-radius:6px;margin-bottom:6px;font-size:13px}
.empty{text-align:center;color:#9ca3af;padding:16px}
</style>
