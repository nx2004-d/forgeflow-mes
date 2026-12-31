<template>
  <view class="page-shell records-page">
    <view class="records-summary surface">
      <view>
        <text class="section-title">我的提交记录</text>
        <text class="summary-caption">查看本人提交的状态、数量和时间</text>
      </view>
      <view class="summary-actions">
        <text class="record-count">{{ total }} 条</text>
        <button class="refresh-button" :disabled="loading" @tap="loadRecords(true)">刷新</button>
        <text v-if="loading" class="action-reason">更新中，请稍候</text>
      </view>
    </view>

    <view v-if="loading && !records.length" class="surface state-card">
      <text class="state-title">正在加载记录</text>
      <text class="state-caption">请稍候，正在获取最新提交信息</text>
    </view>
    <view v-else-if="!records.length" class="surface state-card">
      <text class="state-title">暂无提交记录</text>
      <text class="state-caption">完成生产进度提交后，记录会显示在这里</text>
    </view>
    <view v-else class="record-list">
        <view v-for="item in records" :key="item.recordId" class="record-item surface">
          <view class="record-head">
            <text class="order-number">{{ item.workorderCode }}</text>
            <text class="status-tag" :class="statusInfo(item.status).className">
              {{ statusInfo(item.status).label }}
            </text>
          </view>
          <text class="order-name">{{ item.workorderName || item.itemName || '-' }}</text>
          <view class="record-details">
            <view class="detail-row">
              <text class="detail-label">生产部门</text>
              <text class="detail-value">{{ recordDepartment(item) }}</text>
            </view>
            <view class="detail-row">
              <text class="detail-label">本次数量</text>
              <text class="detail-value">{{ formatQuantity(item.quantityFeedback, item.unitName) }}</text>
            </view>
            <view class="detail-row">
              <text class="detail-label">提交时间</text>
              <text class="detail-value">{{ formatDateTime(item.feedbackTime) }}</text>
            </view>
            <view v-if="item.remark" class="detail-row remark-row">
              <text class="detail-label">备注</text>
              <text class="detail-value">{{ item.remark }}</text>
            </view>
          </view>
        </view>
    </view>

    <view v-if="records.length" class="load-state">
      {{ loading ? '正在加载' : hasMore ? '上拉加载更多' : '已加载全部记录' }}
    </view>
  </view>
</template>

<script>
import { requireLogin } from '../../utils/auth'
import { feedbackStatus, formatDateTime, formatQuantity } from '../../utils/format'
import { get } from '../../utils/request'

export default {
  data() {
    return {
      records: [],
      total: 0,
      pageNum: 1,
      pageSize: 15,
      loading: false,
      hasMore: true,
      initialized: false,
    }
  },
  onShow() {
    if (!requireLogin()) return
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
        const response = await get('/badge/mini/recent', {
          pageNum: this.pageNum,
          pageSize: this.pageSize,
        })
        const data = response.data || {}
        const rows = data.rows || []
        this.records = reset ? rows : this.records.concat(rows)
        this.total = Number(data.total || 0)
        this.hasMore = this.records.length < this.total
        if (this.hasMore) this.pageNum += 1
        this.initialized = true
      } catch (error) {
        if (error.code !== 401) {
          uni.showToast({ title: error.message, icon: 'none' })
        }
      } finally {
        this.loading = false
      }
    },
    recordDepartment(item) {
      return item.processName || item.workstationName || '生产部门'
    },
  },
}
</script>

<style scoped>
.records-page {
  padding-top: 24rpx;
}

.records-summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 24rpx;
  margin-bottom: 22rpx;
  padding: 28rpx;
}

.summary-caption {
  display: block;
  margin-top: 8rpx;
  color: #596377;
  font-size: 23rpx;
  line-height: 1.5;
}

.summary-actions {
  display: flex;
  align-items: flex-end;
  flex-shrink: 0;
  flex-direction: column;
}

.record-count {
  margin-bottom: 10rpx;
  padding: 7rpx 12rpx;
  border-radius: 999rpx;
  background: #edf1f6;
  color: #596377;
  font-size: 21rpx;
  font-weight: 600;
}

.refresh-button {
  display: flex;
  align-items: center;
  justify-content: center;
  min-width: 116rpx;
  min-height: 88rpx;
  padding: 0 22rpx;
  border: 1rpx solid #cdd7e5;
  border-radius: 12rpx;
  background: #f9fbfe;
  color: #2563eb;
  font-size: 24rpx;
  font-weight: 650;
}

.refresh-button[disabled] {
  color: #697386;
}

.record-list {
  display: flex;
  gap: 18rpx;
  flex-direction: column;
}

.record-item {
  padding: 28rpx;
}

.record-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20rpx;
}

.order-number {
  min-width: 0;
  overflow: hidden;
  color: #1d57c8;
  font-size: 26rpx;
  font-weight: 700;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.order-name {
  display: block;
  margin-top: 12rpx;
  color: #172033;
  font-size: 30rpx;
  font-weight: 650;
  line-height: 1.4;
}

.record-details {
  margin-top: 22rpx;
  padding-top: 18rpx;
  border-top: 1rpx solid #edf0f4;
}

.detail-row {
  display: flex;
  align-items: flex-start;
  flex-wrap: wrap;
  gap: 22rpx;
  justify-content: space-between;
  margin-top: 13rpx;
  line-height: 1.5;
}

.detail-row:first-child {
  margin-top: 0;
}

.detail-label {
  flex-shrink: 0;
  color: #596377;
  font-size: 23rpx;
}

.detail-value {
  flex: 1;
  min-width: 240rpx;
  color: #3d475a;
  font-size: 24rpx;
  line-height: 1.5;
  text-align: right;
  word-break: break-all;
}

.remark-row .detail-value {
  max-width: 480rpx;
  word-break: break-all;
}

.load-state {
  padding: 30rpx 0 12rpx;
  color: #697386;
  font-size: 22rpx;
  text-align: center;
  line-height: 1.5;
}

.state-card {
  padding: 64rpx 28rpx;
  text-align: center;
}

.state-title,
.state-caption {
  display: block;
}

.state-title {
  color: #25324a;
  font-size: 28rpx;
  font-weight: 650;
}

.state-caption {
  margin-top: 12rpx;
  color: #596377;
  font-size: 23rpx;
  line-height: 1.6;
}

@media screen and (max-width: 360px) {
  .records-summary {
    align-items: flex-start;
    padding: 24rpx;
  }

  .summary-actions {
    margin-left: 8rpx;
  }

  .record-item {
    padding: 24rpx;
  }

  .detail-value {
    min-width: 190rpx;
  }
}
</style>
