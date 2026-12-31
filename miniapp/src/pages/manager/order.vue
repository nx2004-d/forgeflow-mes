<template>
  <view class="page-shell order-page">
    <view v-if="loading && !order" class="surface empty-state result-state">
      <text class="empty-title">正在加载订单</text>
      <text class="empty-caption">请稍候，正在汇总订单和部门进度</text>
    </view>
    <view v-else-if="!order" class="surface empty-state result-state">
      <text class="empty-title">未找到该订单</text>
      <text class="empty-caption">请返回后确认订单编号并重新进入</text>
    </view>
    <template v-else>
      <view class="order-header surface">
        <text class="order-context">订单进度详情</text>
        <view class="order-header-top">
          <text class="order-number">{{ order.orderNo }}</text>
          <text class="status-tag" :class="orderStatusInfo(order).className">
            {{ orderStatusInfo(order).label }}
          </text>
        </view>
        <text class="order-title">{{ order.orderTitle || '-' }}</text>
        <view class="alert-row">
          <text v-if="hasRework(order)" class="alert-tag rework-tag">存在返工</text>
          <text v-if="isOverdue(order)" class="alert-tag overdue-tag">交期已逾期</text>
        </view>
      </view>

      <view class="order-info surface">
        <view class="card-heading">
          <text class="section-title">订单概况</text>
          <text class="card-caption">交付与生产信息</text>
        </view>
        <view class="info-grid">
          <view class="info-item">
            <text class="info-label">客户</text>
            <text class="info-value">{{ order.customerName || '-' }}</text>
          </view>
          <view class="info-item">
            <text class="info-label">订单数量</text>
            <text class="info-value">{{ formatQuantity(order.quantity, order.unitName, '开单数量未填写') }}</text>
          </view>
          <view class="info-item">
            <text class="info-label">交期</text>
            <text class="info-value">{{ formatDate(order.dueDate) }}</text>
          </view>
          <view class="info-item">
            <text class="info-label">当前部门</text>
            <text class="info-value">{{ order.currentDepartment || '未开始' }}</text>
          </view>
        </view>
        <view class="overall-progress">
          <view class="progress-head">
            <text>总进度</text>
            <text class="progress-percent">{{ order.progressPercent || 0 }}%</text>
          </view>
          <view class="progress-track">
            <view class="progress-fill" :style="{ width: `${order.progressPercent || 0}%` }"></view>
          </view>
          <text class="updated-time">最后更新 {{ formatDateTime(order.lastUpdated) }}</text>
        </view>
      </view>

      <view class="department-panel surface">
        <view class="panel-heading">
          <text class="section-title">部门进度</text>
          <text class="department-count">{{ departmentRows.length }} {{ order.flowStatus ? '道工序' : '个部门' }}</text>
        </view>
        <view v-if="!departmentRows.length" class="empty-state">尚未配置生产部门</view>
        <view v-else class="timeline-list">
          <view
            v-for="(item, index) in departmentRows"
            :key="item.rowKey"
            class="timeline-item"
          >
            <view class="timeline-axis">
              <view class="timeline-dot" :class="`dot-${item.status || 'NOT_STARTED'}`"></view>
              <view v-if="index < departmentRows.length - 1" class="timeline-line"></view>
            </view>
            <view class="timeline-content">
              <view class="department-head">
                <text class="department-name">{{ item.departmentName }}</text>
                <text class="status-tag" :class="departmentStatusInfo(item.status).className">
                  {{ departmentStatusInfo(item.status).label }}
                </text>
              </view>
              <view v-if="item.status !== 'NOT_STARTED'" class="department-details">
                <view class="detail-row">
                  <text class="detail-label">提交数量</text>
                  <text class="detail-value">{{ formatQuantity(item.quantityReported, order.unitName, '未报数量') }}</text>
                </view>
                <view v-if="item.operatorName" class="detail-row">
                  <text class="detail-label">提交人</text>
                  <text class="detail-value">{{ item.operatorName || '-' }}</text>
                </view>
                <view class="detail-row">
                  <text class="detail-label">更新时间</text>
                  <text class="detail-value">{{ formatDateTime(item.lastUpdated) }}</text>
                </view>
              </view>
              <text v-else class="waiting-copy">等待该部门扫码提交</text>
            </view>
          </view>
        </view>
      </view>

    </template>
  </view>
</template>

<script>
import { getAccess, requireLogin } from '../../utils/auth'
import {
  departmentStatus,
  formatDate,
  formatDateTime,
  formatQuantity,
  hasRework,
  isOverdue,
  orderStatus,
  progressDepartments,
} from '../../utils/format'
import { get } from '../../utils/request'

export default {
  data() {
    return {
      access: getAccess(),
      orderNo: '',
      order: null,
      departments: [],
      loading: false,
    }
  },
  computed: {
    departmentRows() {
      return progressDepartments(this.order, this.departments)
    },
  },
  onLoad(options) {
    this.orderNo = options && options.orderNo ? decodeURIComponent(options.orderNo) : ''
  },
  onShow() {
    if (!requireLogin()) return
    this.access = getAccess()
    if (!this.ensureManager()) return
    this.loadOrder()
  },
  onPullDownRefresh() {
    this.loadOrder().finally(() => uni.stopPullDownRefresh())
  },
  methods: {
    departmentStatusInfo: departmentStatus,
    formatDate,
    formatDateTime,
    formatQuantity,
    hasRework,
    isOverdue,
    orderStatusInfo: orderStatus,
    ensureManager() {
      if (this.access.manager) return true
      uni.showModal({
        title: '没有管理权限',
        content: '当前账号未开通手机生产管理权限。',
        showCancel: false,
        success: () => uni.switchTab({ url: '/pages/home/index' }),
      })
      return false
    },
    async loadOrder() {
      if (this.loading || !this.orderNo) return
      this.loading = true
      try {
        const response = await get('/badge/mini/manager/board', {
          pageNum: 1,
          pageSize: 1,
          orderNo: this.orderNo,
        })
        const board = (response.data && response.data.board) || {}
        this.order = (board.rows || []).find(row => row.orderNo === this.orderNo) || null
        this.departments = board.departments || []
      } catch (error) {
        if (error.code !== 401) {
          uni.showToast({ title: error.message, icon: 'none' })
        }
      } finally {
        this.loading = false
      }
    },
  },
}
</script>

<style scoped>
.order-page {
  min-height: 100vh;
  padding-top: 24rpx;
  background: #f2f6f8;
}

.order-header,
.order-info,
.department-panel {
  padding: 30rpx;
}

.order-info,
.department-panel {
  margin-top: 22rpx;
}

.order-header.surface,
.order-info.surface,
.department-panel.surface,
.result-state.surface {
  border-color: #dce7ec;
  border-radius: 18rpx;
  box-shadow: 0 10rpx 28rpx rgba(31, 68, 91, 0.06);
}

.order-header {
  border-top: 6rpx solid #2673a8;
  background: linear-gradient(145deg, #ffffff 0%, #f5fafb 100%);
}

.order-info {
  border-top: 6rpx solid #1d7b75;
}

.order-context {
  display: block;
  margin-bottom: 15rpx;
  color: #597184;
  font-size: 21rpx;
  font-weight: 650;
  letter-spacing: 1rpx;
}

.order-header-top,
.department-head,
.progress-head,
.panel-heading,
.detail-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20rpx;
}

.order-number {
  min-width: 0;
  overflow: hidden;
  color: #1d6098;
  font-size: 26rpx;
  font-weight: 700;
  letter-spacing: 0.5rpx;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.order-title {
  display: block;
  margin-top: 16rpx;
  color: #172b3f;
  font-size: 35rpx;
  font-weight: 700;
  line-height: 1.45;
  word-break: break-all;
}

.alert-row {
  display: flex;
  gap: 10rpx;
  margin-top: 16rpx;
}

.alert-tag {
  padding: 7rpx 12rpx;
  border-radius: 999rpx;
  font-size: 21rpx;
  font-weight: 600;
}

.rework-tag {
  background: #feeceb;
  color: #bd2d2d;
}

.overdue-tag {
  background: #fff1df;
  color: #a75600;
}

.card-heading {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 20rpx;
  padding-bottom: 22rpx;
}

.card-caption {
  color: #718092;
  font-size: 21rpx;
}

.info-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10rpx;
}

.info-item {
  display: flex;
  min-height: 116rpx;
  justify-content: center;
  padding: 18rpx 20rpx;
  border: 1rpx solid #e1eaee;
  border-radius: 12rpx;
  background: #f8fafb;
  flex-direction: column;
}

.info-label {
  color: #7b8998;
  font-size: 21rpx;
}

.info-value {
  max-width: 100%;
  margin-top: 8rpx;
  overflow: hidden;
  color: #30465a;
  font-size: 25rpx;
  font-weight: 650;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.overall-progress {
  margin-top: 28rpx;
  padding: 22rpx;
  border: 1rpx solid #dbe8e9;
  border-radius: 14rpx;
  background: #f5faf9;
}

.progress-head {
  color: #30465a;
  font-size: 24rpx;
  font-weight: 650;
}

.progress-percent {
  color: #147064;
  font-weight: 700;
}

.progress-track {
  width: 100%;
  height: 14rpx;
  margin-top: 14rpx;
  overflow: hidden;
  border-radius: 999rpx;
  background: #dfeaec;
}

.progress-fill {
  height: 100%;
  border-radius: inherit;
  background: linear-gradient(90deg, #2a70b8 0%, #1b8a7f 100%);
}

.updated-time {
  display: block;
  margin-top: 12rpx;
  color: #748493;
  font-size: 21rpx;
}

.panel-heading {
  padding-bottom: 24rpx;
  border-bottom: 1rpx solid #e1eaee;
}

.department-count {
  padding: 7rpx 12rpx;
  border-radius: 999rpx;
  background: #e6f4f2;
  color: #0f6d67;
  font-size: 22rpx;
  font-weight: 650;
}

.timeline-list {
  padding-top: 28rpx;
}

.timeline-item {
  display: flex;
  min-height: 156rpx;
}

.timeline-axis {
  display: flex;
  width: 38rpx;
  align-items: center;
  flex-shrink: 0;
  flex-direction: column;
}

.timeline-dot {
  width: 20rpx;
  height: 20rpx;
  flex-shrink: 0;
  border: 5rpx solid #ffffff;
  border-radius: 50%;
  background: #8998a7;
  box-shadow: 0 0 0 2rpx #c7d3d9;
}

.dot-IN_PROGRESS {
  background: #2a70b8;
  box-shadow: 0 0 0 2rpx #91bad6;
}

.dot-REWORK {
  background: #d13a3a;
  box-shadow: 0 0 0 2rpx #e99898;
}

.dot-DONE {
  background: #178273;
  box-shadow: 0 0 0 2rpx #8fc7be;
}

.timeline-line {
  width: 2rpx;
  min-height: 116rpx;
  flex: 1;
  background: #d7e3e7;
}

.timeline-content {
  min-width: 0;
  flex: 1;
  margin: -4rpx 0 20rpx 16rpx;
  padding: 20rpx 22rpx;
  border: 1rpx solid #e1eaee;
  border-radius: 14rpx;
  background: #f8fafb;
}

.department-name {
  min-width: 0;
  overflow: hidden;
  color: #243b50;
  font-size: 28rpx;
  font-weight: 700;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.department-details {
  margin-top: 18rpx;
  padding-top: 15rpx;
  border-top: 1rpx solid #e3eaee;
}

.detail-row {
  align-items: flex-start;
  margin-top: 11rpx;
}

.detail-label,
.waiting-copy {
  color: #7b8998;
  font-size: 22rpx;
}

.detail-value {
  min-width: 0;
  color: #405368;
  font-size: 22rpx;
  line-height: 1.45;
  text-align: right;
  word-break: break-all;
}

.waiting-copy {
  display: block;
  margin-top: 16rpx;
  line-height: 1.5;
}

.result-state {
  border-style: dashed;
  background: #fbfdfd;
}

.empty-title,
.empty-caption {
  display: block;
}

.empty-title {
  color: #405368;
  font-size: 27rpx;
  font-weight: 650;
}

.empty-caption {
  margin-top: 10rpx;
  color: #84909f;
  font-size: 22rpx;
}

</style>
