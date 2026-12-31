<template>
  <view class="departments-page">
    <view class="department-header">
      <text class="header-kicker">PRODUCTION DEPARTMENTS</text>
      <view class="header-title-row">
        <text class="header-title">部门管理</text>
        <text class="read-only-badge">只读查看</text>
      </view>
      <text class="header-caption">
        {{ access.manager ? '查看全部生产部门与当前账号分配' : '查看当前账号已分配的生产部门' }}
      </text>
    </view>

    <view class="page-shell department-content">
      <view class="summary-card surface">
        <view>
          <text class="summary-label">{{ access.manager ? '生产部门' : '已分配部门' }}</text>
          <text class="summary-value">{{ displayedDepartments.length }}</text>
        </view>
        <view class="role-copy">
          <text class="role-label">当前身份</text>
          <text class="role-value">{{ access.roleLabel || '生产员工' }}</text>
        </view>
      </view>

      <view class="department-panel surface">
        <view class="panel-title-row">
          <text class="section-title">{{ access.manager ? '全部生产部门' : '我的生产部门' }}</text>
          <text v-if="loading" class="loading-text">正在更新</text>
        </view>

        <view v-if="!loading && !displayedDepartments.length" class="empty-state">
          暂无可显示的生产部门
        </view>
        <view v-else class="department-list">
          <view
            v-for="department in displayedDepartments"
            :key="department.departmentId"
            class="department-row"
          >
            <view class="department-mark"></view>
            <view class="department-copy">
              <text class="department-name">{{ department.departmentName }}</text>
              <text class="department-code">{{ department.departmentCode || '未设置部门编码' }}</text>
            </view>
            <view class="department-tags">
              <text v-if="isAssigned(department)" class="assigned-tag">已分配</text>
              <text v-if="isPrimary(department)" class="primary-tag">默认</text>
            </view>
          </view>
        </view>
      </view>

      <view class="maintenance-note surface">
        <text class="note-title">维护说明</text>
        <text class="note-content">
          小程序用于查看生产部门和账号分配。部门的新建、停用及人员分配仍由管理后台统一维护。
        </text>
      </view>

    </view>
  </view>
</template>

<script>
import {
  getAccess,
  getDepartments,
  requireLogin,
  updateProfile,
} from '../../utils/auth'
import { get } from '../../utils/request'

export default {
  data() {
    return {
      access: getAccess(),
      assignedDepartments: getDepartments(),
      allDepartments: [],
      loading: false,
    }
  },
  computed: {
    displayedDepartments() {
      if (this.access.manager && this.allDepartments.length) {
        return this.allDepartments
      }
      return this.assignedDepartments
    },
  },
  onShow() {
    if (!requireLogin()) return
    this.access = getAccess()
    this.assignedDepartments = getDepartments()
    this.loadDepartments()
  },
  onPullDownRefresh() {
    this.loadDepartments().finally(() => uni.stopPullDownRefresh())
  },
  methods: {
    async loadDepartments() {
      if (this.access.workshopOnly) {
        this.allDepartments = []
        return
      }
      if (this.loading) return
      this.loading = true
      try {
        const profileResponse = await get('/badge/mini/me')
        if (!updateProfile(profileResponse.data)) return
        this.access = getAccess()
        this.assignedDepartments = (profileResponse.data && profileResponse.data.departments) || []

        if (this.access.manager) {
          const boardResponse = await get('/badge/mini/manager/board', {
            pageNum: 1,
            pageSize: 1,
          })
          const data = boardResponse.data || {}
          const board = data.board || {}
          this.allDepartments = board.departments || []
        } else {
          this.allDepartments = []
        }
      } catch (error) {
        if (error.code !== 401) {
          uni.showToast({ title: error.message, icon: 'none' })
        }
      } finally {
        this.loading = false
      }
    },
    normalizeId(department) {
      return String(department && department.departmentId != null ? department.departmentId : '')
    },
    isAssigned(department) {
      const id = this.normalizeId(department)
      return this.assignedDepartments.some((item) => this.normalizeId(item) === id)
    },
    isPrimary(department) {
      const id = this.normalizeId(department)
      return this.assignedDepartments.some((item) => this.normalizeId(item) === id && item.primary)
    },
  },
}
</script>

<style scoped>
.departments-page {
  min-height: 100vh;
}

.department-header {
  min-height: 220rpx;
  padding: 36rpx 36rpx 58rpx;
  background: linear-gradient(135deg, #164a9b 0%, #2563bf 100%);
  color: #ffffff;
}

.header-kicker,
.header-title,
.header-caption,
.summary-label,
.summary-value,
.role-label,
.role-value,
.note-title,
.note-content {
  display: block;
}

.header-kicker {
  color: #cfe0ff;
  font-size: 20rpx;
  font-weight: 600;
  letter-spacing: 2rpx;
}

.header-title {
  font-size: 40rpx;
  font-weight: 700;
  line-height: 1.3;
}

.header-title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 16rpx;
  margin-top: 9rpx;
}

.read-only-badge {
  padding: 8rpx 14rpx;
  border: 1rpx solid rgba(255, 255, 255, 0.38);
  border-radius: 999rpx;
  background: rgba(255, 255, 255, 0.14);
  color: #ffffff;
  font-size: 21rpx;
  font-weight: 600;
}

.header-caption {
  margin-top: 12rpx;
  color: #dce8ff;
  font-size: 24rpx;
  line-height: 1.5;
}

.department-content {
  margin-top: -24rpx;
}

.summary-card {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 28rpx;
  padding: 30rpx 32rpx;
}

.summary-label,
.role-label {
  color: #596377;
  font-size: 22rpx;
}

.summary-value {
  margin-top: 6rpx;
  color: #164a9b;
  font-size: 44rpx;
  font-weight: 650;
}

.role-copy {
  text-align: right;
}

.role-value {
  margin-top: 9rpx;
  color: #18784d;
  font-size: 25rpx;
  font-weight: 600;
  line-height: 1.4;
}

.department-panel {
  margin-top: 24rpx;
  padding: 28rpx;
}

.panel-title-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-bottom: 22rpx;
  border-bottom: 1rpx solid #e5e9ef;
}

.loading-text {
  padding: 7rpx 12rpx;
  border-radius: 999rpx;
  background: #edf1f6;
  color: #596377;
  font-size: 22rpx;
}

.department-row {
  display: flex;
  align-items: center;
  min-height: 118rpx;
  padding: 12rpx 0;
  border-bottom: 1rpx solid #edf0f4;
}

.department-row:last-child {
  border-bottom: 0;
}

.department-mark {
  width: 12rpx;
  height: 44rpx;
  flex-shrink: 0;
  border-radius: 4rpx;
  background: #2f7ce6;
}

.department-copy {
  display: flex;
  flex: 1;
  min-width: 0;
  margin-left: 20rpx;
  flex-direction: column;
}

.department-name {
  color: #25324a;
  font-size: 28rpx;
  font-weight: 650;
  line-height: 1.45;
  word-break: break-all;
}

.department-code {
  margin-top: 7rpx;
  color: #596377;
  font-size: 22rpx;
  line-height: 1.4;
}

.department-tags {
  display: flex;
  flex-shrink: 0;
  gap: 8rpx;
  margin-left: 16rpx;
}

.assigned-tag,
.primary-tag {
  padding: 8rpx 12rpx;
  border-radius: 999rpx;
  font-size: 20rpx;
  font-weight: 600;
}

.assigned-tag {
  background: #e7f7ef;
  color: #18784d;
}

.primary-tag {
  background: #e9f0ff;
  color: #1d57c8;
}

.maintenance-note {
  margin-top: 24rpx;
  padding: 26rpx 28rpx;
  border-color: #f0d38f;
  border-left: 7rpx solid #d98b00;
  background: #fffaf0;
}

.note-title {
  color: #765300;
  font-size: 24rpx;
  font-weight: 600;
}

.note-content {
  margin-top: 8rpx;
  color: #6f571f;
  font-size: 23rpx;
  line-height: 1.6;
}

@media screen and (max-width: 360px) {
  .department-header {
    padding-right: 28rpx;
    padding-left: 28rpx;
  }

  .summary-card,
  .department-panel {
    padding-right: 24rpx;
    padding-left: 24rpx;
  }

  .summary-value {
    font-size: 40rpx;
  }

  .department-tags {
    flex-direction: column;
    align-items: flex-end;
  }
}

</style>
