<template>
  <view class="page-shell records-page">
    <view class="records-header">
      <view>
        <text class="section-title">扫码记录</text>
        <text class="header-caption">共 {{ total }} 条生产进度记录</text>
      </view>
      <text class="permission-note">{{ access.canDeleteFeedback ? '可管理' : '仅查看' }}</text>
    </view>

    <view class="filter-panel surface">
      <view class="filter-heading">
        <view>
          <text class="filter-title">筛选记录</text>
          <text class="filter-caption">按订单、部门或提交状态查询</text>
        </view>
        <text class="filter-result">{{ total }} 条结果</text>
      </view>
      <view class="filter-row">
        <input
          v-model.trim="filters.orderNo"
          class="field-control compact-field"
          placeholder="订单编号"
          confirm-type="search"
          @confirm="search"
        />
        <input
          v-model.trim="filters.department"
          class="field-control compact-field"
          placeholder="生产部门"
          confirm-type="search"
          @confirm="search"
        />
      </view>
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
        <button class="primary-button search-button" :disabled="loading" @tap="search">查询记录</button>
      </view>
      <text v-if="loading" class="action-reason">正在查询记录，请等加载完成后再筛选或重置。</text>
    </view>

    <view v-if="loading && !records.length" class="surface empty-state result-state">
      <text class="empty-title">正在加载记录</text>
      <text class="empty-caption">请稍候，正在获取最新扫码提交信息</text>
    </view>
    <view v-else-if="!records.length" class="surface empty-state result-state">
      <text class="empty-title">没有符合条件的扫码记录</text>
      <text class="empty-caption">可调整订单、生产部门或状态后重新查询</text>
    </view>
    <view v-else class="record-list">
      <view
        v-for="item in records"
        :key="item.recordId"
        class="record-card surface"
      >
        <view class="record-head">
          <view class="record-code-group">
            <text class="order-number">{{ item.workorderCode }}</text>
            <text class="record-number">{{ item.feedbackCode }}</text>
          </view>
          <text class="status-tag" :class="statusInfo(item.status).className">
            {{ statusInfo(item.status).label }}
          </text>
        </view>
        <text class="order-title">{{ item.workorderName || item.itemName || '-' }}</text>
        <view class="record-grid">
          <view class="grid-item">
            <text class="grid-label">生产部门</text>
            <text class="grid-value">{{ recordDepartment(item) }}</text>
          </view>
          <view class="grid-item">
            <text class="grid-label">本次数量</text>
            <text class="grid-value">{{ formatQuantity(item.quantityFeedback, item.unitName) }}</text>
          </view>
          <view class="grid-item">
            <text class="grid-label">提交人</text>
            <text class="grid-value">{{ item.nickName || item.userName || '-' }}</text>
          </view>
          <view class="grid-item">
            <text class="grid-label">提交时间</text>
            <text class="grid-value">{{ formatDateTime(item.feedbackTime) }}</text>
          </view>
        </view>
        <view v-if="item.remark" class="record-remark">
          <text class="remark-label">备注</text>
          <text class="remark-value">{{ item.remark }}</text>
        </view>
        <view v-if="access.canDeleteFeedback" class="record-actions">
          <button class="delete-button" :disabled="!!deletingId" @tap.stop="confirmDelete(item)">删除记录</button>
        </view>
        <text v-if="access.canDeleteFeedback && deletingId" class="action-reason">正在删除记录，请等待列表更新后再操作。</text>
      </view>
    </view>

    <view v-if="records.length" class="load-state">
      {{ loading ? '正在加载' : hasMore ? '上拉加载更多' : '已加载全部记录' }}
    </view>
  </view>
</template>

<script>
import { getAccess, requireLogin } from '../../utils/auth'
import { feedbackStatus, formatDateTime, formatQuantity } from '../../utils/format'
import { del, get } from '../../utils/request'

export default {
  data() {
    return {
      access: getAccess(),
      records: [],
      total: 0,
      pageNum: 1,
      pageSize: 15,
      loading: false,
      deletingId: null,
      hasMore: true,
      filters: {
        orderNo: '',
        department: '',
        status: '',
      },
      statusOptions: [
        { label: '全部', value: '' },
        { label: '进行中', value: 'APPROVING' },
        { label: '已完成', value: 'FINISHED' },
        { label: '返工', value: 'REWORK' },
      ],
    }
  },
  onLoad(options) {
    if (options && options.orderNo) {
      this.filters.orderNo = decodeURIComponent(options.orderNo)
    }
  },
  onShow() {
    if (!requireLogin()) return
    this.access = getAccess()
    if (!this.ensureManager()) return
    this.loadRecords(true)
  },
  onPullDownRefresh() {
    this.loadRecords(true).finally(() => uni.stopPullDownRefresh())
  },
  onReachBottom() {
    if (!this.loading && this.hasMore) this.loadRecords(false)
  },
  methods: {
    formatDateTime,
    formatQuantity,
    statusInfo: feedbackStatus,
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
    async loadRecords(reset) {
      if (this.loading) return
      if (reset) {
        this.pageNum = 1
        this.hasMore = true
      } else if (!this.hasMore) {
        return
      }

      this.loading = true
      try {
        const response = await get('/badge/mini/manager/records', {
          pageNum: this.pageNum,
          pageSize: this.pageSize,
          orderNo: this.filters.orderNo,
          department: this.filters.department,
          status: this.filters.status,
        })
        const data = response.data || {}
        const rows = data.rows || []
        this.records = reset ? rows : this.records.concat(rows)
        this.total = Number(data.total || 0)
        this.hasMore = this.records.length < this.total
        if (this.hasMore) this.pageNum += 1
      } catch (error) {
        if (error.code !== 401) {
          uni.showToast({ title: error.message, icon: 'none' })
        }
      } finally {
        this.loading = false
      }
    },
    selectStatus(status) {
      if (this.loading) return
      if (this.filters.status === status) return
      this.filters.status = status
      this.loadRecords(true)
    },
    search() {
      this.loadRecords(true)
    },
    resetFilters() {
      if (this.loading) return
      this.filters.orderNo = ''
      this.filters.department = ''
      this.filters.status = ''
      this.loadRecords(true)
    },
    recordDepartment(item) {
      return item.processName || item.workstationName || '生产部门'
    },
    confirmDelete(item) {
      if (!this.access.canDeleteFeedback || this.deletingId) return
      uni.showModal({
        title: '删除扫码记录',
        content: `删除后，${this.recordDepartment(item)}的对应状态可以重新提交，进度看板也会重新计算。确认删除？`,
        confirmText: '删除',
        confirmColor: '#c12e2e',
        success: (result) => {
          if (result.confirm) this.deleteRecord(item.recordId)
        },
      })
    },
    async deleteRecord(recordId) {
      this.deletingId = recordId
      let deleted = false
      uni.showLoading({ title: '正在删除', mask: true })
      try {
        await del(`/badge/mini/manager/records/${recordId}`)
        await this.loadRecords(true)
        deleted = true
      } catch (error) {
        if (error.code !== 401) {
          uni.showModal({
            title: '删除失败',
            content: error.message || '请稍后重试',
            showCancel: false,
          })
        }
      } finally {
        this.deletingId = null
        uni.hideLoading()
      }
      if (deleted) uni.showToast({ title: '已删除', icon: 'success' })
    },
  },
}
</script>

<style scoped>
.records-page {
  min-height: 100vh;
  padding-top: 24rpx;
  background: #f2f6f8;
}

.records-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 24rpx;
  margin-bottom: 22rpx;
  padding: 28rpx 30rpx;
  border: 1rpx solid #2f7280;
  border-radius: 18rpx;
  background: linear-gradient(135deg, #123d70 0%, #176578 100%);
  box-shadow: 0 10rpx 28rpx rgba(31, 68, 91, 0.12);
}

.records-header .section-title {
  color: #ffffff;
  font-size: 34rpx;
}

.header-caption {
  display: block;
  margin-top: 8rpx;
  color: #d8e9ef;
  font-size: 23rpx;
  line-height: 1.5;
}

.permission-note {
  flex-shrink: 0;
  padding: 8rpx 14rpx;
  border: 1rpx solid rgba(219, 245, 239, 0.5);
  border-radius: 999rpx;
  background: rgba(11, 92, 92, 0.24);
  color: #e6f5f2;
  font-size: 21rpx;
  font-weight: 650;
}

.filter-panel {
  padding: 28rpx;
  border-top: 6rpx solid #1d6f78;
}

.filter-panel.surface,
.record-card.surface,
.result-state.surface {
  border-color: #dce7ec;
  border-radius: 18rpx;
  box-shadow: 0 10rpx 28rpx rgba(31, 68, 91, 0.06);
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

.filter-row,
.filter-actions {
  display: flex;
  gap: 16rpx;
}

.filter-row {
  flex-direction: column;
}

.compact-field {
  min-width: 0;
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

.result-state,
.record-list {
  margin-top: 22rpx;
}

.record-list {
  display: flex;
  gap: 20rpx;
  flex-direction: column;
}

.record-card {
  padding: 27rpx 28rpx 25rpx;
  border-left: 6rpx solid #1d7b75;
}

.record-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 20rpx;
}

.record-code-group {
  display: flex;
  min-width: 0;
  flex-direction: column;
}

.order-number {
  overflow: hidden;
  color: #1d6098;
  font-size: 25rpx;
  font-weight: 700;
  letter-spacing: 0.5rpx;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.record-number {
  margin-top: 7rpx;
  overflow: hidden;
  color: #7b8998;
  font-size: 20rpx;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.order-title {
  display: block;
  margin-top: 16rpx;
  color: #172b3f;
  font-size: 29rpx;
  font-weight: 700;
  line-height: 1.45;
  word-break: break-all;
}

.record-grid {
  display: flex;
  padding: 14rpx 20rpx;
  margin-top: 22rpx;
  border: 1rpx solid #e1eaee;
  border-radius: 12rpx;
  background: #f7fafb;
  flex-direction: column;
}

.grid-item {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 24rpx;
  min-height: 66rpx;
  padding: 14rpx 0;
  border-bottom: 1rpx solid #e4ebef;
}

.grid-item:last-child {
  border-bottom: 0;
}

.grid-label,
.remark-label {
  flex-shrink: 0;
  color: #7b8998;
  font-size: 21rpx;
}

.grid-value {
  min-width: 0;
  color: #30465a;
  font-size: 23rpx;
  font-weight: 650;
  line-height: 1.45;
  text-align: right;
  word-break: break-all;
}

.record-remark {
  display: flex;
  gap: 20rpx;
  margin-top: 20rpx;
  padding: 18rpx 20rpx;
  border-left: 5rpx solid #4a8e97;
  border-radius: 0 10rpx 10rpx 0;
  background: #f2f7f8;
}

.remark-value {
  min-width: 0;
  color: #405368;
  font-size: 23rpx;
  line-height: 1.5;
  word-break: break-all;
}

.record-actions {
  display: flex;
  justify-content: flex-end;
  margin-top: 22rpx;
  padding-top: 18rpx;
  border-top: 1rpx solid #e3eaee;
}

.delete-button {
  min-height: 68rpx;
  padding: 0 24rpx;
  border: 1rpx solid #fecaca;
  border-radius: 10rpx;
  background: #ffffff;
  color: #c12e2e;
  font-size: 23rpx;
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
