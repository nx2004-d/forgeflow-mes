<template>
  <view class="page-shell report-page">
    <view v-if="loadingOrder" class="surface loading-panel">正在读取订单</view>

    <template v-else-if="order">
      <view class="order-summary surface">
        <view class="summary-head">
          <view class="order-title-wrap">
            <text class="order-number">{{ order.orderNo }}</text>
            <text class="order-title">{{ order.orderTitle || '-' }}</text>
          </view>
          <text class="order-state">{{ orderStatusLabel }}</text>
        </view>

        <view class="summary-grid">
          <view class="summary-item">
            <text class="summary-label">客户</text>
            <text class="summary-value">{{ order.customerName || '-' }}</text>
          </view>
          <view class="summary-item">
            <text class="summary-label">订单数量</text>
            <text class="summary-value">{{ formatQuantity(order.quantity, order.unitName) }}</text>
          </view>
          <view class="summary-item summary-full">
            <text class="summary-label">交期</text>
            <text class="summary-value">{{ formatDate(order.dueDate) }}</text>
          </view>
        </view>
      </view>

      <view class="report-form surface">
        <view class="form-heading">
          <view>
            <text class="section-title">填写生产进度</text>
            <text class="section-caption">确认部门和状态后提交本次处理数量</text>
          </view>
          <text class="form-step">第 3 步</text>
        </view>

        <view class="form-section">
          <view class="field-heading">
            <text class="field-label">生产部门</text>
            <text v-if="access.canReportAnyDepartment" class="field-scope">
              管理员可选全部部门
            </text>
          </view>
          <view v-if="departmentsLoading" class="locked-field muted-field">
            正在加载生产部门
          </view>
          <view v-else-if="!departments.length" class="locked-field empty-field">
            暂无可用生产部门
          </view>
          <view
            v-else-if="!access.canReportAnyDepartment && departments.length === 1"
            class="locked-field"
          >
            {{ departments[0].departmentName }}
          </view>
          <picker
            v-else
            :range="departments"
            range-key="departmentName"
            :value="departmentIndex"
            @change="changeDepartment"
          >
            <view class="picker-field" :class="{ placeholder: departmentIndex < 0 }">
              {{ selectedDepartmentName }}
              <text class="picker-action">{{ selectedDepartment ? '切换' : '选择' }}</text>
            </view>
          </picker>
          <text v-if="departmentReason" class="action-reason">{{ departmentReason }}</text>
          <button v-if="departmentLoadFailed && !departmentsLoading" @tap="loadDepartments">重新加载部门</button>
          <text v-else-if="!access.canReportAnyDepartment && departments.length === 1" class="action-reason">
            账号只分配了该部门，需更换请联系管理员。
          </text>
          <text v-else class="field-help">
            {{ access.canReportAnyDepartment ? '本次进度只计入所选部门。' : '部门范围由管理员在账号中分配。' }}
          </text>
        </view>

        <view class="form-section">
          <text class="field-label">进度状态</text>
          <view class="status-options">
            <button
              v-for="option in statusOptions"
              :key="option.value"
              class="status-option"
              :class="[`option-${option.value.toLowerCase()}`, { active: form.progressStatus === option.value }]"
              @tap="form.progressStatus = option.value"
            >
              {{ option.label }}
            </button>
          </view>
        </view>

        <view class="form-section">
          <text class="field-label">本次数量</text>
          <view class="quantity-field">
            <input
              v-model="form.quantity"
              class="field-control quantity-input"
              type="digit"
              placeholder="请输入本次处理数量"
            />
            <text class="quantity-unit">{{ order.unitName || '个' }}</text>
          </view>
        </view>

        <view class="form-section">
          <text class="field-label">现场备注</text>
          <textarea
            v-model="form.remark"
            class="remark-control"
            maxlength="500"
            placeholder="选填：异常、返工原因或完成说明"
          />
          <text class="remark-count">{{ form.remark.length }}/500</text>
        </view>

        <view v-if="orderCanReport" class="once-notice">
          同一订单、同一部门、同一状态只能提交一次
        </view>

        <button
          class="primary-button submit-button"
          :disabled="!!submitReason"
          :loading="submitting"
          @tap="confirmSubmit"
        >
          提交进度
        </button>
        <text v-if="submitReason" class="action-reason">{{ submitReason }}</text>
      </view>
    </template>

    <view v-else class="surface error-panel">
      <text class="error-title">订单读取失败</text>
      <text class="error-message">{{ loadError || '没有找到订单' }}</text>
      <button class="secondary-button retry-button" @tap="loadOrder">重新读取</button>
    </view>
  </view>
</template>

<script>
import {
  getAccess,
  getUser,
  requireLogin,
  updateProfile,
} from '../../utils/auth'
import { findDepartmentIndex, loadReportDepartments } from '../../utils/departments'
import { formatDate, formatQuantity } from '../../utils/format'
import { resolve, rememberOrder } from '../../utils/flow'
import { get, post } from '../../utils/request'

export default {
  data() {
    return {
      orderNo: '',
      order: null,
      access: getAccess(),
      departments: [],
      departmentIndex: -1,
      preferredDepartmentId: '',
      departmentSelectionError: '',
      departmentsLoading: false,
      loadingOrder: true,
      submitting: false,
      confirming: false,
      departmentLoadFailed: false,
      loadError: '',
      form: {
        progressStatus: 'DONE',
        quantity: '',
        remark: '',
      },
      statusOptions: [
        { label: '已完成', value: 'DONE' },
        { label: '进行中', value: 'IN_PROGRESS' },
        { label: '返工', value: 'REWORK' },
      ],
    }
  },
  computed: {
    selectedDepartment() {
      return this.departmentIndex >= 0 ? this.departments[this.departmentIndex] : null
    },
    selectedDepartmentName() {
      return this.selectedDepartment ? this.selectedDepartment.departmentName : '请选择生产部门'
    },
    departmentReason() {
      if (this.departmentsLoading) return '正在加载生产部门，请等待列表更新。'
      if (this.departmentLoadFailed) return '部门加载失败，请重试后再提交。'
      if (!this.departments.length) return '暂无可用生产部门，请联系管理员核对部门分配。'
      if (this.departmentSelectionError && !this.access.canReportAnyDepartment && this.departments.length === 1) {
        return '原扫码部门已不可用，请返回重新扫码，核对当前分配的部门。'
      }
      return this.departmentSelectionError
    },
    submitReason() {
      if (this.submitting) return '正在提交进度，请等待结果，勿重复提交。'
      if (this.confirming) return '请先核对本次报工内容。'
      if (this.loadingOrder) return '正在核对订单，请稍候。'
      if (!this.orderCanReport) {
        if (this.order?.status === 'PREPARE') return '订单还是草稿，请联系订单负责人确认订单后再报工。'
        return `订单${this.orderStatusLabel}，无法新增进度，请联系负责人核对订单编号和状态。`
      }
      if (this.departmentReason) return this.departmentReason
      if (!this.selectedDepartment) return '未选择生产部门，请在上方选择本次报工部门。'
      if (!this.form.progressStatus) return '未选择进度状态，请按实际进度选择状态。'
      const quantity = Number(this.form.quantity)
      if (!Number.isFinite(quantity) || quantity <= 0) return '本次数量为空或无效，请填写大于 0 的实际处理数量。'
      return ''
    },
    orderCanReport() {
      return Boolean(
        this.order &&
        !['PREPARE', 'CANCELED', 'FINISHED'].includes(this.order.status)
      )
    },
    orderStatusLabel() {
      const labels = {
        PREPARE: '草稿',
        CONFIRMED: '已确认',
        APPROVING: '生产中',
        APPROVED: '生产中',
        FINISHED: '已完成',
        CANCELED: '已取消',
      }
      return labels[this.order && this.order.status] || (this.order && this.order.status) || '生产中'
    },
  },
  onLoad(options) {
    rememberOrder(options.orderNo || '')
    if (!requireLogin()) return
    this.orderNo = decodeURIComponent(options.orderNo || '').trim()
    this.preferredDepartmentId = decodeURIComponent(options.departmentId || '').trim()
    this.access = getAccess()
    this.initialize()
  },
  methods: {
    formatDate,
    formatQuantity,
    async initialize() {
      await Promise.all([this.loadDepartments(), this.loadOrder()])
    },
    async loadDepartments() {
      if (this.departmentsLoading || this.submitting) return
      this.departmentsLoading = true
      this.departmentLoadFailed = false
      this.departmentIndex = -1
      try {
        const response = await get('/badge/mini/me')
        updateProfile(response.data)
        this.access = (response.data && response.data.access) || getAccess()
        this.departments = await loadReportDepartments()
        const preferredIndex = findDepartmentIndex(
          this.departments,
          this.preferredDepartmentId,
          Boolean(this.preferredDepartmentId)
        )
        this.departmentIndex = this.access.canReportAnyDepartment
          && !this.preferredDepartmentId
          && this.departments.length > 1
          ? -1
          : preferredIndex
        this.departmentSelectionError = this.preferredDepartmentId
          && preferredIndex < 0
          ? '扫码时选择的部门已不可用，请重新选择本次生产部门。'
          : ''
      } catch (error) {
        this.departments = []
        this.departmentLoadFailed = true
        if (error.code !== 401) {
          uni.showToast({ title: error.message, icon: 'none' })
        }
      } finally {
        this.departmentsLoading = false
      }
    },
    async loadOrder() {
      if (!this.orderNo) {
        this.loadingOrder = false
        this.loadError = '缺少订单编号'
        return
      }
      this.loadingOrder = true
      this.loadError = ''
      try {
        const resolved = await resolve(this.orderNo)
        if (resolved.kind === 'flow') {
          this.order = null
          uni.redirectTo({url:'/pages/flow/order?orderNo='+encodeURIComponent(this.orderNo)})
          return
        }
        if (resolved.kind !== 'legacy' || resolved.data?.orderNo !== this.orderNo) throw new Error('订单已变化，请重新扫码。')
        this.order = resolved.data
        this.form.quantity = String(resolved.data.quantity || '')
      } catch (error) {
        this.order = null
        this.loadError = error.message
      } finally {
        this.loadingOrder = false
      }
    },
    changeDepartment(event) {
      this.departmentIndex = Number(event.detail.value)
      this.departmentSelectionError = ''
    },
    reportSnapshot() {
      if (!this.order || !this.selectedDepartment) return null
      return {
        userId: getUser()?.userId,
        departmentName: this.selectedDepartment.departmentName,
        unitName: this.order.unitName || '个',
        body: {
          ...(this.order.workorderId != null ? { workorderId: this.order.workorderId } : {}),
          orderNo: this.order.orderNo,
          workshopId: this.selectedDepartment.departmentId,
          progressStatus: this.form.progressStatus,
          quantity: Number(this.form.quantity),
          remark: this.form.remark.trim(),
        },
      }
    },
    confirmSubmit() {
      if (this.submitReason) return
      const snapshot = this.reportSnapshot()
      const status = this.statusOptions.find(item => item.value === snapshot.body.progressStatus)
      if (!status || !snapshot.userId) return uni.showToast({title:'请重新登录并核对进度。', icon:'none'})
      this.confirming = true
      uni.showModal({
        title: '确认提交',
        content: `${snapshot.body.orderNo} · ${snapshot.departmentName} · ${status.label} · ${snapshot.body.quantity} ${snapshot.unitName}`,
        confirmText: '确认提交',
        success: (result) => {
          this.confirming = false
          if (result.confirm) this.submitReport(snapshot)
        },
        fail: () => { this.confirming = false },
      })
    },
    async submitReport(snapshot) {
      if (this.submitting) return
      const changed = () => JSON.stringify(snapshot) !== JSON.stringify(this.reportSnapshot())
      if (this.submitReason || changed()) {
        uni.showToast({title:'报工内容已变化，请重新确认。', icon:'none'})
        return
      }
      this.submitting = true
      try {
        const resolved = await resolve(snapshot.body.orderNo)
        if (resolved.kind !== 'legacy') throw new Error('新流程订单必须使用接单/完工操作，请重新扫码')
        if (changed() || this.departmentReason || this.loadingOrder || resolved.data?.orderNo !== snapshot.body.orderNo
            || String(resolved.data.workorderId ?? '') !== String(snapshot.body.workorderId ?? '')
            || (resolved.data.unitName || '个') !== snapshot.unitName
            || ['PREPARE','CANCELED','FINISHED'].includes(resolved.data.status)) {
          throw new Error('部门、订单、计量单位或报工内容已变化，请核对后重新确认。')
        }
        await post('/badge/mini/report', snapshot.body)
        uni.showModal({
          title: '提交成功',
          content: '生产进度已经更新',
          showCancel: false,
          success: () => {
            uni.switchTab({ url: '/pages/home/index' })
          },
        })
      } catch (error) {
        uni.showModal({
          title: '提交失败',
          content: error.message || '请稍后重试',
          showCancel: false,
        })
      } finally {
        this.submitting = false
      }
    },
  },
}
</script>

<style scoped>
.report-page {
  padding-bottom: calc(48rpx + env(safe-area-inset-bottom));
}

.loading-panel,
.error-panel {
  padding: 80rpx 30rpx;
  color: #697386;
  text-align: center;
}

.order-summary,
.report-form {
  padding: 30rpx;
}

.summary-head {
  display: flex;
  gap: 24rpx;
  align-items: flex-start;
  justify-content: space-between;
  padding-bottom: 26rpx;
  border-bottom: 1rpx solid #e4e8ef;
}

.order-title-wrap {
  display: flex;
  flex: 1;
  min-width: 0;
  flex-direction: column;
}

.order-number {
  color: #2563eb;
  font-size: 25rpx;
  font-weight: 650;
}

.order-title {
  margin-top: 10rpx;
  color: #172033;
  font-size: 34rpx;
  font-weight: 650;
  line-height: 1.4;
}

.order-state {
  flex-shrink: 0;
  padding: 8rpx 14rpx;
  border-radius: 6rpx;
  background: #e9f0ff;
  color: #1d57c8;
  font-size: 22rpx;
  font-weight: 600;
}

.summary-grid {
  display: flex;
  flex-wrap: wrap;
  padding-top: 24rpx;
}

.summary-item {
  display: flex;
  width: 50%;
  padding: 10rpx 12rpx 10rpx 0;
  flex-direction: column;
}

.summary-full {
  width: 100%;
}

.summary-label {
  color: #7b8495;
  font-size: 22rpx;
}

.summary-value {
  margin-top: 8rpx;
  color: #25324a;
  font-size: 27rpx;
  font-weight: 600;
}

.report-form {
  margin-top: 24rpx;
}

.form-heading {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 24rpx;
  padding-bottom: 26rpx;
  border-bottom: 1rpx solid #e4e8ef;
}

.form-heading .section-title,
.form-heading .section-caption {
  display: block;
}

.form-step {
  flex-shrink: 0;
  padding: 8rpx 14rpx;
  border-radius: 999rpx;
  background: #eef4ff;
  color: #1d57c8;
  font-size: 21rpx;
  font-weight: 650;
}

.form-section {
  margin-top: 30rpx;
}

.field-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20rpx;
}

.field-heading .field-label {
  margin-bottom: 0;
}

.field-scope {
  color: #1d57c8;
  font-size: 21rpx;
  font-weight: 600;
}

.locked-field,
.picker-field {
  display: flex;
  align-items: center;
  min-height: 88rpx;
  padding: 0 24rpx;
  border: 1rpx solid #cfd6e2;
  border-radius: 8rpx;
  color: #172033;
}

.locked-field {
  margin-top: 14rpx;
  border-color: #dbe6fb;
  background: #f3f7ff;
  color: #174fae;
  font-weight: 600;
}

.muted-field {
  border-color: #dfe4ec;
  background: #f7f8fa;
  color: #7b8495;
  font-weight: 500;
}

.empty-field {
  border-color: #f2c8c5;
  background: #fff5f4;
  color: #a03a34;
  font-weight: 600;
}

.picker-field {
  justify-content: space-between;
  margin-top: 14rpx;
  border-radius: 12rpx;
  background: #f9fbfe;
}

.picker-field.placeholder {
  color: #9aa3b2;
}

.picker-action {
  flex-shrink: 0;
  margin-left: 20rpx;
  padding: 10rpx 15rpx;
  border-radius: 8rpx;
  background: #e8f0ff;
  color: #1d57c8;
  font-size: 22rpx;
  font-weight: 650;
}

.field-help {
  display: block;
  margin-top: 10rpx;
  color: #7b8495;
  font-size: 21rpx;
  line-height: 1.5;
}

.status-options {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 14rpx;
}

.status-option {
  min-width: 0;
  min-height: 88rpx;
  padding: 0 8rpx;
  border: 1rpx solid #d4dae4;
  background: #ffffff;
  color: #4c566a;
  font-size: 25rpx;
  font-weight: 600;
}

.status-option.active.option-done {
  border-color: #218a46;
  background: #e8f7ed;
  color: #176d38;
}

.status-option.active.option-in_progress {
  border-color: #d38a00;
  background: #fff4d8;
  color: #8b5d00;
}

.status-option.active.option-rework {
  border-color: #cf4545;
  background: #feeceb;
  color: #b72d2d;
}

.quantity-field {
  position: relative;
}

.quantity-input {
  padding-right: 100rpx;
}

.quantity-unit {
  position: absolute;
  top: 0;
  right: 24rpx;
  display: flex;
  align-items: center;
  height: 88rpx;
  color: #697386;
  font-size: 25rpx;
}

.remark-control {
  width: 100%;
  height: 180rpx;
  padding: 20rpx 22rpx;
  border: 1rpx solid #cfd6e2;
  border-radius: 12rpx;
  background: #fbfcfe;
  color: #172033;
  font-size: 27rpx;
  line-height: 1.5;
}

.remark-count {
  display: block;
  margin-top: 8rpx;
  color: #98a2b3;
  font-size: 21rpx;
  text-align: right;
}

.once-notice {
  margin: 2rpx 0 24rpx;
  padding: 18rpx 20rpx;
  border-left: 6rpx solid #d98b00;
  background: #fff8e8;
  color: #765300;
  font-size: 23rpx;
  line-height: 1.5;
}

.submit-button {
  width: 100%;
}

.error-title,
.error-message {
  display: block;
}

.error-title {
  color: #25324a;
  font-size: 32rpx;
  font-weight: 650;
}

.error-message {
  margin-top: 14rpx;
  line-height: 1.6;
}

.retry-button {
  width: 260rpx;
  margin: 32rpx auto 0;
}
</style>
