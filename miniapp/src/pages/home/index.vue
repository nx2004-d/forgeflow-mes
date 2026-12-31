<template>
  <view class="home-page">
    <view class="home-header">
      <view class="header-copy">
        <text class="header-kicker">FORGEFLOW MES</text>
        <text class="greeting">{{ displayName }}</text>
        <text class="department-line">{{ departmentText }}</text>
      </view>
      <view class="header-side">
        <image class="header-logo" src="/static/forgeflow-logo.png" mode="aspectFit" />
        <text class="role-label">{{ access.roleLabel || '生产员工' }}</text>
      </view>
    </view>

    <view class="page-shell home-content">
      <view v-if="access.workshopOnly" class="quick-panel surface">
        <button class="primary-button" @tap="openWorkbench">进入岗位工作台</button>
        <text class="section-caption">请在工作台查看本岗位可用的功能。</text>
      </view>
      <view v-else class="quick-panel surface">
        <button class="primary-button" @tap="openFlowQueue">我的部门任务 · 接单与完工</button>
        <view class="section-header">
          <view>
            <text class="section-title">快捷入口</text>
            <text class="section-caption">常用生产功能</text>
          </view>
          <view
            class="link-action"
            hover-class="link-action-active"
            role="button"
            @tap="openWorkbench"
          >
            全部功能
          </view>
        </view>

        <view class="quick-grid">
          <view
            class="quick-item"
            :class="{ disabled: !access.manager }"
            hover-class="quick-item-active"
            role="button"
            @tap="openOrders"
          >
            <view class="quick-accent order-accent"></view>
            <text class="quick-title">订单管理</text>
            <text v-if="access.manager" class="quick-caption">查询生产订单</text>
            <text v-else class="action-reason">无管理权限，请管理员开通</text>
          </view>

          <view
            class="quick-item"
            hover-class="quick-item-active"
            role="button"
            @tap="openDepartments"
          >
            <view class="quick-accent department-accent"></view>
            <text class="quick-title">部门管理</text>
            <text class="quick-caption">查看部门分配</text>
          </view>

          <view
            class="quick-item"
            
            hover-class="quick-item-active"
            role="button"
            @tap="openScan"
          >
            <view class="quick-accent scan-accent"></view>
            <text class="quick-title">扫码识别</text>
            <text class="quick-caption">接单、完工及旧订单报工</text>
          </view>
        </view>
      </view>

      <view v-if="!access.workshopOnly" class="progress-panel surface">
        <view class="section-header">
          <view>
            <text class="section-title">{{ access.manager ? '进度追踪' : '我的提交' }}</text>
            <text class="section-caption">
              {{ access.manager ? '订单整体进度与最新状态' : '我的最近生产进度提交' }}
            </text>
          </view>
          <view
            class="link-action"
            hover-class="link-action-active"
            role="button"
            @tap="openAllProgress"
          >
            {{ access.manager ? '查看全部' : '查看记录' }}
          </view>
        </view>

        <view v-if="access.manager" class="summary-strip">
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
        </view>

        <view v-if="loadingProgress" class="empty-state compact-empty">正在更新进度</view>

        <template v-else-if="access.manager">
          <view v-if="!managerOrders.length" class="empty-state compact-empty">暂无生产订单</view>
          <view v-else class="progress-list">
            <view
              v-for="order in managerOrders"
              :key="order.workorderId || order.orderNo"
              class="progress-row"
              hover-class="progress-row-active"
              role="button"
              @tap="openOrder(order.orderNo)"
            >
              <view class="progress-copy">
                <view class="progress-title-line">
                  <text class="order-number">{{ order.orderNo }}</text>
                  <text class="progress-percent">{{ order.progressPercent || 0 }}%</text>
                </view>
                <text class="order-title">{{ order.orderTitle || '-' }}</text>
                <view class="progress-track">
                  <view
                    class="progress-fill"
                    :style="{ width: `${order.progressPercent || 0}%` }"
                  ></view>
                </view>
                <text class="progress-meta">{{ order.currentDepartment || '未开始' }}</text>
              </view>
              <text class="row-action">查看</text>
            </view>
          </view>
        </template>

        <template v-else>
          <view v-if="!recentRecords.length" class="empty-state compact-empty">暂无提交记录</view>
          <view v-else class="progress-list">
            <view
              v-for="item in recentRecords"
              :key="item.recordId"
              class="progress-row"
              hover-class="progress-row-active"
              role="button"
              @tap="openRecords"
            >
              <view class="progress-copy">
                <view class="progress-title-line">
                  <text class="order-number">{{ item.workorderCode }}</text>
                  <text class="status-tag" :class="statusInfo(item.status).className">
                    {{ statusInfo(item.status).label }}
                  </text>
                </view>
                <text class="order-title">{{ item.workorderName || item.itemName || '-' }}</text>
                <text class="progress-meta">
                  {{ recordDepartment(item) }} · {{ formatQuantity(item.quantityFeedback, item.unitName) }}
                </text>
              </view>
              <text class="row-action">查看</text>
            </view>
          </view>
        </template>
      </view>
    </view>
  </view>
</template>

<script>
import {
  getAccess,
  getDepartments,
  getUser,
  requireLogin,
  updateProfile,
} from '../../utils/auth'
import { feedbackStatus, formatQuantity } from '../../utils/format'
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
      user: null,
      departments: [],
      access: getAccess(),
      summary: emptySummary(),
      managerOrders: [],
      recentRecords: [],
      loadingProgress: false,
    }
  },
  computed: {
    displayName() {
      if (!this.user) return 'FORGEFLOW 员工'
      return this.user.nickName || this.user.userName || 'FORGEFLOW 员工'
    },
    departmentText() {
      if (!this.departments.length) return '未分配生产部门'
      return this.departments.map((item) => item.departmentName).join('、')
    },
  },
  onShow() {
    if (!requireLogin()) return
    this.user = getUser()
    this.departments = getDepartments()
    this.access = getAccess()
    this.refreshPage()
  },
  onPullDownRefresh() {
    this.refreshPage().finally(() => uni.stopPullDownRefresh())
  },
  methods: {
    formatQuantity,
    statusInfo: feedbackStatus,
    async refreshPage() {
      if (this.access.workshopOnly) return
      if (await this.refreshProfile()) await this.loadProgress()
    },
    async refreshProfile() {
      try {
        const response = await get('/badge/mini/me')
        if (!updateProfile(response.data)) return
        this.user = response.data.user
        this.departments = response.data.departments || []
        this.access = getAccess()
        return true
      } catch (error) {
        if (error.code !== 401) {
          uni.showToast({ title: error.message, icon: 'none' })
        }
      }
    },
    async loadProgress() {
      if (this.loadingProgress || this.access.workshopOnly) return
      this.loadingProgress = true
      try {
        if (this.access.manager) {
          const response = await get('/badge/mini/manager/board', {
            pageNum: 1,
            pageSize: 3,
          })
          const data = response.data || {}
          const board = data.board || {}
          this.summary = data.summary || emptySummary()
          this.managerOrders = board.rows || []
          this.recentRecords = []
        } else {
          const response = await get('/badge/mini/recent', {
            pageNum: 1,
            pageSize: 3,
          })
          const data = response.data || {}
          this.recentRecords = data.rows || []
          this.managerOrders = []
          this.summary = emptySummary()
        }
      } catch (error) {
        if (error.code !== 401) {
          uni.showToast({ title: error.message, icon: 'none' })
        }
      } finally {
        this.loadingProgress = false
      }
    },
    openOrders() {
      if (!this.access.manager) {
        this.showPermissionNotice('当前账号未开通手机生产管理权限。')
        return
      }
      uni.navigateTo({ url: '/pages/manager/index' })
    },
    openDepartments() {
      uni.navigateTo({ url: '/pages/departments/index' })
    },
    openFlowQueue() { uni.navigateTo({url:'/pages/flow/queue'}) },
    openScan() {
      uni.navigateTo({ url: '/pages/scan/index' })
    },
    openWorkbench() {
      uni.switchTab({ url: '/pages/workbench/index' })
    },
    openAllProgress() {
      if (this.access.manager) {
        uni.navigateTo({ url: '/pages/progress/index' })
      } else {
        this.openRecords()
      }
    },
    openOrder(orderNo) {
      uni.navigateTo({
        url: `/pages/manager/order?orderNo=${encodeURIComponent(orderNo)}`,
      })
    },
    openRecords() {
      uni.navigateTo({ url: '/pages/records/index' })
    },
    recordDepartment(item) {
      return item.processName || item.workstationName || '生产部门'
    },
    showPermissionNotice(content) {
      uni.showModal({
        title: '暂不可用',
        content,
        showCancel: false,
      })
    },
  },
}
</script>

<style scoped>
.home-page {
  min-height: 100vh;
}

.home-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  min-height: 214rpx;
  padding: 36rpx 36rpx 58rpx;
  background: linear-gradient(135deg, #164a9b 0%, #2563bf 100%);
  color: #ffffff;
}

.header-copy {
  display: flex;
  flex: 1;
  min-width: 0;
  flex-direction: column;
}

.header-kicker {
  color: #cfe0ff;
  font-size: 20rpx;
  font-weight: 600;
  letter-spacing: 2rpx;
}

.greeting {
  margin-top: 8rpx;
  font-size: 40rpx;
  font-weight: 700;
  line-height: 1.3;
}

.department-line {
  max-width: 500rpx;
  margin-top: 12rpx;
  overflow: hidden;
  color: #dbe8ff;
  font-size: 24rpx;
  line-height: 1.5;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.header-side {
  display: flex;
  align-items: center;
  margin-left: 20rpx;
  flex-direction: column;
}

.header-logo {
  width: 82rpx;
  height: 82rpx;
  padding: 6rpx;
  border-radius: 16rpx;
  background: #ffffff;
  box-shadow: 0 8rpx 22rpx rgba(12, 41, 88, 0.2);
}

.role-label {
  margin-top: 10rpx;
  color: #ffffff;
  font-size: 21rpx;
  font-weight: 600;
}

.home-content {
  margin-top: -24rpx;
}

.quick-panel,
.progress-panel {
  padding: 28rpx;
}

.progress-panel {
  margin-top: 24rpx;
}

.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  min-height: 82rpx;
  gap: 20rpx;
}

.section-title,
.section-caption {
  display: block;
}

.link-action {
  display: flex;
  align-items: center;
  justify-content: center;
  min-width: 120rpx;
  min-height: 88rpx;
  margin: -8rpx -8rpx -8rpx 0;
  padding: 0 16rpx;
  border-radius: 12rpx;
  color: #2563eb;
  font-size: 24rpx;
  font-weight: 650;
}

.link-action-active {
  background: #eef4ff;
}

.quick-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 16rpx;
  margin-top: 22rpx;
}

.quick-item {
  display: flex;
  align-items: flex-start;
  min-width: 0;
  min-height: 176rpx;
  padding: 22rpx 18rpx;
  border: 1rpx solid #e1e8f2;
  border-radius: 16rpx;
  background: #f9fbfe;
  flex-direction: column;
  text-align: left;
}

.quick-item.disabled {
  border-color: #e5e9ef;
  background: #f5f7fa;
}

.quick-item-active {
  border-color: #bfd2f4;
  background: #eef4ff;
}

.quick-accent {
  width: 44rpx;
  height: 7rpx;
  border-radius: 999rpx;
}

.order-accent {
  background: #d97706;
}

.department-accent {
  background: #7c3aed;
}

.scan-accent {
  background: #2563eb;
}

.quick-title {
  margin-top: 24rpx;
  color: #25324a;
  font-size: 27rpx;
  font-weight: 700;
  line-height: 1.35;
}

.quick-caption {
  display: -webkit-box;
  margin-top: 9rpx;
  overflow: hidden;
  color: #596377;
  font-size: 22rpx;
  line-height: 1.4;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
}

.quick-item.disabled .quick-title,
.quick-item.disabled .quick-caption {
  color: #697386;
}

.summary-strip {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  margin-top: 24rpx;
  overflow: hidden;
  border: 1rpx solid #e7ebf1;
  border-radius: 14rpx;
  background: #f9fbfe;
}

.summary-item {
  display: flex;
  align-items: center;
  min-height: 112rpx;
  border-right: 1rpx solid #e7ebf1;
  flex-direction: column;
  justify-content: center;
}

.summary-item:last-child {
  border-right: 0;
}

.summary-value {
  font-size: 32rpx;
  font-weight: 650;
}

.summary-label {
  margin-top: 7rpx;
  color: #596377;
  font-size: 22rpx;
}

.pending-value {
  color: #596377;
}

.progress-value {
  color: #b87800;
}

.finished-value {
  color: #18783a;
}

.compact-empty {
  padding-top: 46rpx;
  padding-bottom: 38rpx;
}

.progress-list {
  margin-top: 22rpx;
  border-top: 1rpx solid #e7ebf1;
}

.progress-row {
  display: flex;
  align-items: center;
  min-height: 150rpx;
  border-bottom: 1rpx solid #edf0f4;
  border-radius: 12rpx;
}

.progress-row-active {
  background: #f4f7fc;
}

.progress-row:last-child {
  border-bottom: 0;
}

.progress-copy {
  display: flex;
  flex: 1;
  min-width: 0;
  padding: 22rpx 0;
  flex-direction: column;
}

.progress-title-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16rpx;
}

.order-number {
  min-width: 0;
  overflow: hidden;
  color: #1d57c8;
  font-size: 24rpx;
  font-weight: 650;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.progress-percent {
  color: #2563eb;
  font-size: 23rpx;
  font-weight: 650;
}

.order-title {
  margin-top: 8rpx;
  overflow: hidden;
  color: #25324a;
  font-size: 26rpx;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.progress-track {
  width: 100%;
  height: 8rpx;
  margin-top: 14rpx;
  overflow: hidden;
  border-radius: 999rpx;
  background: #e7ebf1;
}

.progress-fill {
  height: 100%;
  border-radius: inherit;
  background: #2f7ce6;
}

.progress-meta {
  margin-top: 10rpx;
  color: #596377;
  font-size: 22rpx;
}

.row-action {
  flex-shrink: 0;
  margin-left: 18rpx;
  padding: 10rpx 14rpx;
  border-radius: 10rpx;
  background: #eef4ff;
  color: #1d57c8;
  font-size: 21rpx;
  font-weight: 650;
}

@media screen and (max-width: 360px) {
  .home-header {
    padding-right: 28rpx;
    padding-left: 28rpx;
  }

  .header-logo {
    width: 72rpx;
    height: 72rpx;
  }

  .quick-panel,
  .progress-panel {
    padding: 24rpx;
  }

  .quick-grid {
    gap: 10rpx;
  }

  .quick-item {
    min-height: 170rpx;
    padding-right: 12rpx;
    padding-left: 12rpx;
  }

  .quick-title {
    font-size: 25rpx;
  }

  .quick-caption {
    font-size: 21rpx;
  }
}
</style>
