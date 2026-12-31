<template>
  <view class="progress-page">
    <view class="progress-header">
      <view class="header-topline">
        <text class="header-kicker">FORGEFLOW MES</text>
        <text class="header-role">{{ access.roleLabel || '生产管理员' }}</text>
      </view>
      <text class="header-title">进度追踪</text>
      <text class="header-caption">订单整体进度与生产部门状态</text>
    </view>

    <view class="page-shell progress-content">
      <view class="summary-panel surface">
        <view class="summary-head">
          <text class="section-title">进度概览</text>
          <text class="summary-time">{{ refreshedAt ? `更新 ${refreshedAt}` : '正在更新' }}</text>
        </view>
        <view class="summary-grid">
          <view class="summary-item">
            <text class="summary-value">{{ summary.totalOrders }}</text>
            <text class="summary-label">全部订单</text>
          </view>
          <view class="summary-item">
            <text class="summary-value pending-value">{{ summary.pendingOrders }}</text>
            <text class="summary-label">待生产</text>
          </view>
          <view class="summary-item">
            <text class="summary-value progress-value">{{ summary.inProgressOrders }}</text>
            <text class="summary-label">生产中</text>
          </view>
          <view class="summary-item">
            <text class="summary-value finished-value">{{ summary.finishedOrders }}</text>
            <text class="summary-label">已完成</text>
          </view>
          <view class="summary-item">
            <text class="summary-value rework-value">{{ summary.reworkOrders }}</text>
            <text class="summary-label">有返工</text>
          </view>
          <view class="summary-item">
            <text class="summary-value overdue-value">{{ summary.overdueOrders }}</text>
            <text class="summary-label">已逾期</text>
          </view>
        </view>
      </view>

      <view class="filter-panel surface">
        <view class="filter-heading">
          <view>
            <text class="filter-title">筛选进度</text>
            <text class="filter-caption">快速定位指定订单的生产状态</text>
          </view>
          <text class="filter-result">{{ total }} 个结果</text>
        </view>
        <input
          v-model.trim="filters.orderNo"
          class="field-control compact-field"
          placeholder="输入订单编号"
          confirm-type="search"
          @confirm="search"
        />
        <scroll-view class="status-scroll" scroll-x :show-scrollbar="false">
          <view class="status-segments">
            <view
              v-for="option in statusOptions"
              :key="option.value"
              class="segment-item"
              :class="{ active: filters.status === option.value }"
              @tap="selectStatus(option.value)"
            >
              {{ option.label }}
            </view>
          </view>
        </scroll-view>
        <view class="filter-actions">
        <button class="secondary-button reset-button" :disabled="loading" @tap="resetFilters">重置</button>
          <button class="primary-button search-button" :disabled="loading" @tap="search">追踪进度</button>
        </view>
      <text v-if="loading" class="action-reason">正在查询进度，请等加载完成后再筛选或重置。</text>
      </view>

      <view class="list-heading">
        <view>
          <text class="section-title">订单进度</text>
          <text class="list-count">当前查询共 {{ total }} 个订单</text>
        </view>
      </view>

      <view v-if="loading && !orders.length" class="surface empty-state result-state">
        <text class="empty-title">正在加载进度</text>
        <text class="empty-caption">请稍候，正在汇总各生产部门状态</text>
      </view>
      <view v-else-if="!orders.length" class="surface empty-state result-state">
        <text class="empty-title">没有符合条件的订单进度</text>
        <text class="empty-caption">可调整订单编号或状态后重新查询</text>
      </view>
      <view v-else class="order-list">
        <view
          v-for="order in orders"
          :key="order.workorderId"
          class="order-card surface"
          @tap="openOrder(order.orderNo)"
        >
          <view class="order-head">
            <text class="order-number">{{ order.orderNo }}</text>
            <text class="status-tag" :class="orderStatusInfo(order).className">
              {{ orderStatusInfo(order).label }}
            </text>
          </view>
          <text class="order-title">{{ order.orderTitle || '-' }}</text>
          <view class="order-tags">
            <text v-if="hasRework(order)" class="alert-tag rework-tag">返工</text>
            <text v-if="isOverdue(order)" class="alert-tag overdue-tag">逾期</text>
          </view>
          <view class="progress-heading">
            <text class="current-department">{{ order.currentDepartment || '未开始' }}</text>
            <text class="progress-number">{{ order.progressPercent || 0 }}%</text>
          </view>
          <view class="progress-track">
            <view class="progress-fill" :style="{ width: `${order.progressPercent || 0}%` }"></view>
          </view>
          <view class="order-meta">
            <text class="customer-name">{{ order.customerName || '-' }}</text>
            <text class="due-date">交期 {{ formatDate(order.dueDate) }}</text>
          </view>
          <view class="order-foot">
            <text class="order-quantity">{{ formatQuantity(order.quantity, order.unitName, '开单数量未填写') }}</text>
            <text class="order-updated">更新 {{ formatDateTime(order.lastUpdated) }}</text>
          </view>
        </view>
      </view>

      <view v-if="orders.length" class="load-state">
        {{ loading ? '正在加载' : hasMore ? '上拉加载更多' : '已加载全部进度' }}
      </view>
    </view>
  </view>
</template>

<script>
import { getAccess, requireLogin } from '../../utils/auth'
import {
  formatDate,
  formatDateTime,
  formatQuantity,
  hasRework,
  isOverdue,
  orderStatus,
} from '../../utils/format'
import { get } from '../../utils/request'

const emptySummary = () => ({
  totalOrders: 0,
  pendingOrders: 0,
  inProgressOrders: 0,
  finishedOrders: 0,
  reworkOrders: 0,
  overdueOrders: 0,
})

export default {
  data() {
    return {
      access: getAccess(),
      summary: emptySummary(),
      orders: [],
      total: 0,
      pageNum: 1,
      pageSize: 10,
      loading: false,
      hasMore: true,
      refreshedAt: '',
      filters: {
        orderNo: '',
        status: '',
      },
      statusOptions: [
        { label: '全部', value: '' },
        { label: '已确认', value: 'CONFIRMED' },
        { label: '已完成', value: 'FINISHED' },
      ],
    }
  },
  onShow() {
    if (!requireLogin()) return
    this.access = getAccess()
    if (!this.ensureManager()) return
    this.loadProgress(true)
  },
  onPullDownRefresh() {
    if (!this.ensureManager()) {
      uni.stopPullDownRefresh()
      return
    }
    this.loadProgress(true).finally(() => uni.stopPullDownRefresh())
  },
  onReachBottom() {
    if (!this.loading && this.hasMore) this.loadProgress(false)
  },
  methods: {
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
    async loadProgress(reset) {
      if (this.loading) return
      if (reset) {
        this.pageNum = 1
        this.hasMore = true
      } else if (!this.hasMore) {
        return
      }

      this.loading = true
      try {
        const response = await get('/badge/mini/manager/board', {
          pageNum: this.pageNum,
          pageSize: this.pageSize,
          orderNo: this.filters.orderNo,
          status: this.filters.status,
        })
        const data = response.data || {}
        const board = data.board || {}
        const rows = board.rows || []
        this.orders = reset ? rows : this.orders.concat(rows)
        this.total = Number(board.total || 0)
        this.summary = data.summary || emptySummary()
        this.hasMore = this.orders.length < this.total
        if (this.hasMore) this.pageNum += 1
        const now = new Date()
        this.refreshedAt = `${String(now.getHours()).padStart(2, '0')}:${String(now.getMinutes()).padStart(2, '0')}`
      } catch (error) {
        if (error.code === 403) {
          this.access = { ...this.access, manager: false }
          this.ensureManager()
        } else if (error.code !== 401) {
          uni.showToast({ title: error.message, icon: 'none' })
        }
      } finally {
        this.loading = false
      }
    },
    selectStatus(status) {
      if (this.loading || this.filters.status === status) return
      this.filters.status = status
      this.loadProgress(true)
    },
    search() {
      this.loadProgress(true)
    },
    resetFilters() {
      if (this.loading) return
      this.filters.orderNo = ''
      this.filters.status = ''
      this.loadProgress(true)
    },
    openOrder(orderNo) {
      uni.navigateTo({
        url: `/pages/manager/order?orderNo=${encodeURIComponent(orderNo)}`,
      })
    },
  },
}
</script>

<style scoped>
.progress-page {
  min-height: 100vh;
  background: #f2f6f8;
}

.progress-header {
  min-height: 242rpx;
  padding: 36rpx 32rpx 62rpx;
  background: linear-gradient(135deg, #123d70 0%, #176578 100%);
  color: #ffffff;
}

.header-topline {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.header-kicker,
.header-role {
  color: #dcecf2;
  font-size: 22rpx;
}

.header-kicker {
  font-weight: 650;
  letter-spacing: 2rpx;
}

.header-role {
  padding: 8rpx 14rpx;
  border: 1rpx solid rgba(219, 245, 239, 0.5);
  border-radius: 999rpx;
  background: rgba(11, 92, 92, 0.24);
}

.header-title {
  display: block;
  margin-top: 24rpx;
  font-size: 44rpx;
  font-weight: 700;
  letter-spacing: 1rpx;
}

.header-caption {
  display: block;
  margin-top: 10rpx;
  color: #d8e9ef;
  font-size: 24rpx;
  line-height: 1.5;
}

.progress-content {
  margin-top: -34rpx;
}

.summary-panel,
.filter-panel {
  padding: 28rpx;
}

.summary-panel.surface,
.filter-panel.surface,
.order-card.surface,
.result-state.surface {
  border-color: #dce7ec;
  border-radius: 18rpx;
  box-shadow: 0 10rpx 28rpx rgba(31, 68, 91, 0.06);
}

.summary-panel {
  border-top: 6rpx solid #2673a8;
}

.summary-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-bottom: 24rpx;
}

.summary-time {
  padding: 7rpx 12rpx;
  border-radius: 999rpx;
  background: #edf5f6;
  color: #56717a;
  font-size: 21rpx;
}

.summary-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 10rpx;
}

.summary-item {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 118rpx;
  padding: 12rpx 6rpx;
  border: 1rpx solid #e1eaee;
  border-radius: 12rpx;
  background: #f8fafb;
  flex-direction: column;
}

.summary-value {
  color: #19324a;
  font-size: 36rpx;
  font-weight: 700;
}

.summary-label {
  margin-top: 7rpx;
  color: #6f7f90;
  font-size: 21rpx;
}

.pending-value {
  color: #976000;
}

.progress-value {
  color: #1d6098;
}

.finished-value {
  color: #147064;
}

.rework-value,
.overdue-value {
  color: #bd2d2d;
}

.filter-panel {
  margin-top: 22rpx;
  border-top: 6rpx solid #1d6f78;
}

.filter-heading {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 24rpx;
  margin-bottom: 24rpx;
}

.filter-title,
.filter-caption {
  display: block;
}

.filter-title {
  color: #19324a;
  font-size: 29rpx;
  font-weight: 700;
}

.filter-caption {
  margin-top: 7rpx;
  color: #718092;
  font-size: 21rpx;
  line-height: 1.4;
}

.filter-result {
  flex-shrink: 0;
  padding: 7rpx 13rpx;
  border-radius: 999rpx;
  background: #e6f4f2;
  color: #0f6d67;
  font-size: 21rpx;
  font-weight: 650;
}

.compact-field {
  min-height: 80rpx;
  border-color: #cfdae2;
  border-radius: 12rpx;
  background: #f8fafc;
  font-size: 25rpx;
}

.status-scroll {
  width: 100%;
  margin-top: 22rpx;
  white-space: nowrap;
}

.status-segments {
  display: flex;
  width: 100%;
  min-width: 0;
  padding: 4rpx;
  border-radius: 12rpx;
  background: #edf3f5;
}

.segment-item {
  display: inline-flex;
  flex: 1;
  align-items: center;
  justify-content: center;
  min-width: 0;
  min-height: 64rpx;
  padding: 0 8rpx;
  border-radius: 9rpx;
  color: #536477;
  font-size: 24rpx;
  font-weight: 500;
}

.segment-item.active {
  background: #dff1ef;
  color: #0f6d67;
  font-weight: 700;
  box-shadow: none;
}

.filter-actions {
  display: flex;
  gap: 16rpx;
  margin-top: 24rpx;
}

.reset-button,
.search-button {
  min-height: 80rpx;
  border-radius: 12rpx;
}

.reset-button {
  width: 176rpx;
  border-color: #cbd8df;
  background: #f8fafb;
  color: #405368;
}

.search-button {
  flex: 1;
  background: linear-gradient(135deg, #1f5fa8 0%, #17756f 100%);
  box-shadow: 0 8rpx 18rpx rgba(24, 104, 111, 0.18);
}

.list-heading {
  margin: 34rpx 4rpx 18rpx;
}

.list-count {
  display: block;
  margin-top: 8rpx;
  color: #718092;
  font-size: 22rpx;
}

.order-list {
  display: flex;
  gap: 20rpx;
  flex-direction: column;
}

.order-card {
  padding: 27rpx 28rpx 25rpx;
  border-left: 6rpx solid #1d7b75;
}

.order-head,
.progress-heading,
.order-meta,
.order-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20rpx;
}

.order-number {
  min-width: 0;
  overflow: hidden;
  color: #1d6098;
  font-size: 25rpx;
  font-weight: 700;
  letter-spacing: 0.5rpx;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.order-title {
  display: block;
  margin-top: 14rpx;
  color: #172b3f;
  font-size: 30rpx;
  font-weight: 700;
  line-height: 1.45;
  word-break: break-all;
}

.order-tags {
  display: flex;
  gap: 10rpx;
  margin-top: 13rpx;
}

.alert-tag {
  padding: 6rpx 13rpx;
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

.progress-heading {
  margin-top: 24rpx;
}

.current-department {
  min-width: 0;
  overflow: hidden;
  color: #30465a;
  font-size: 24rpx;
  font-weight: 650;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.progress-number {
  flex-shrink: 0;
  color: #147064;
  font-size: 24rpx;
  font-weight: 700;
}

.progress-track {
  width: 100%;
  height: 14rpx;
  margin-top: 13rpx;
  overflow: hidden;
  border-radius: 999rpx;
  background: #e3ecee;
}

.progress-fill {
  height: 100%;
  border-radius: inherit;
  background: linear-gradient(90deg, #2a70b8 0%, #1b8a7f 100%);
}

.order-meta {
  align-items: flex-start;
  margin-top: 20rpx;
  padding: 18rpx 20rpx;
  border: 1rpx solid #e2eaee;
  border-radius: 12rpx;
  background: #f7fafb;
  color: #405368;
  font-size: 23rpx;
}

.customer-name {
  min-width: 0;
  overflow: hidden;
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.due-date {
  flex-shrink: 0;
  color: #617183;
}

.order-foot {
  align-items: flex-start;
  margin-top: 17rpx;
  color: #748292;
  font-size: 21rpx;
}

.order-quantity {
  flex-shrink: 0;
  color: #176f68;
  font-weight: 650;
}

.order-updated {
  min-width: 0;
  text-align: right;
  line-height: 1.4;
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

.load-state {
  padding: 32rpx 0 12rpx;
  color: #84909f;
  font-size: 22rpx;
  text-align: center;
}
</style>
