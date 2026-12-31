<template>
  <view class="profile-page">
    <view class="profile-hero">
      <text class="profile-kicker">FORGEFLOW MES</text>
      <view class="profile-header">
        <view class="avatar">{{ initials }}</view>
        <view class="profile-copy">
          <text class="profile-name">{{ displayName }}</text>
          <text class="profile-account">账号：{{ user && user.userName ? user.userName : '-' }}</text>
          <text class="profile-role">{{ access.roleLabel || '生产员工' }}</text>
        </view>
      </view>
    </view>

    <view class="page-shell profile-content">
      <view class="department-panel surface">
        <view class="panel-title-row">
          <text class="section-title">生产部门</text>
          <text class="department-count">{{ departments.length }} 个</text>
        </view>
        <view v-if="departments.length" class="department-list">
          <view
            v-for="department in departments"
            :key="department.departmentId"
            class="department-row"
          >
            <view class="department-mark"></view>
            <view class="department-copy">
              <text class="department-name">{{ department.departmentName }}</text>
              <text v-if="department.departmentCode" class="department-code">
                {{ department.departmentCode }}
              </text>
            </view>
            <text v-if="department.primary" class="primary-tag">默认</text>
          </view>
        </view>
        <view v-else class="empty-state compact-empty">暂未分配生产部门</view>
      </view>

      <view class="account-panel surface">
        <view class="account-row">
          <text class="account-label">手机端身份</text>
          <text class="account-value role-value">{{ access.roleLabel || '生产员工' }}</text>
        </view>
        <view class="account-row">
          <text class="account-label">系统</text>
          <text class="account-value">FORGEFLOW MES</text>
        </view>
        <view class="account-row">
          <text class="account-label">手机端版本</text>
          <text class="account-value">1.1.0</text>
        </view>
      </view>

      <button class="danger-button logout-button" @tap="confirmLogout">退出登录</button>
    </view>
  </view>
</template>

<script>
import { clearSession, getAccess, getDepartments, getUser, requireLogin, updateProfile } from '../../utils/auth'
import { get } from '../../utils/request'

export default {
  data() {
    return {
      user: null,
      departments: [],
      access: getAccess(),
    }
  },
  computed: {
    displayName() {
      if (!this.user) return 'FORGEFLOW 员工'
      return this.user.nickName || this.user.userName || 'FORGEFLOW 员工'
    },
    initials() {
      const name = this.displayName.trim()
      return name ? name.slice(0, 1).toUpperCase() : 'H'
    },
  },
  onShow() {
    if (!requireLogin()) return
    this.user = getUser()
    this.departments = getDepartments()
    this.access = getAccess()
    this.refreshProfile()
  },
  methods: {
    async refreshProfile() {
      if (this.access.workshopOnly) return
      try {
        const response = await get('/badge/mini/me')
        if (!updateProfile(response.data)) return
        this.user = response.data.user
        this.departments = response.data.departments || []
        this.access = getAccess()
      } catch (error) {
        if (error.code !== 401) {
          uni.showToast({ title: error.message, icon: 'none' })
        }
      }
    },
    confirmLogout() {
      uni.showModal({
        title: '退出登录',
        content: '确认退出当前员工账号？',
        confirmColor: '#c12e2e',
        success: (result) => {
          if (!result.confirm) return
          clearSession(true)
          uni.reLaunch({ url: '/pages/login/index' })
        },
      })
    },
  },
}
</script>

<style scoped>
.profile-page {
  min-height: 100vh;
}

.profile-hero {
  min-height: 226rpx;
  padding: 36rpx 36rpx 58rpx;
  background: linear-gradient(135deg, #164a9b 0%, #2563bf 100%);
  color: #ffffff;
}

.profile-kicker {
  display: block;
  color: #cfe0ff;
  font-size: 20rpx;
  font-weight: 600;
  letter-spacing: 2rpx;
}

.profile-header {
  display: flex;
  align-items: center;
  margin-top: 20rpx;
}

.avatar {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 108rpx;
  height: 108rpx;
  flex-shrink: 0;
  border-radius: 50%;
  border: 6rpx solid rgba(255, 255, 255, 0.36);
  background: #ffffff;
  color: #164a9b;
  box-shadow: 0 8rpx 22rpx rgba(12, 41, 88, 0.2);
  font-size: 42rpx;
  font-weight: 700;
}

.profile-copy {
  display: flex;
  min-width: 0;
  margin-left: 26rpx;
  flex-direction: column;
}

.profile-name {
  overflow: hidden;
  color: #ffffff;
  font-size: 36rpx;
  font-weight: 700;
  line-height: 1.35;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.profile-account {
  margin-top: 10rpx;
  color: #dce8ff;
  font-size: 24rpx;
  line-height: 1.45;
}

.profile-role {
  align-self: flex-start;
  margin-top: 12rpx;
  padding: 8rpx 14rpx;
  border: 1rpx solid rgba(255, 255, 255, 0.36);
  border-radius: 999rpx;
  background: rgba(255, 255, 255, 0.14);
  color: #ffffff;
  font-size: 21rpx;
  font-weight: 600;
}

.profile-content {
  margin-top: -26rpx;
}

.department-panel,
.account-panel {
  padding: 28rpx;
}

.account-panel {
  margin-top: 24rpx;
}

.panel-title-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-bottom: 22rpx;
  border-bottom: 1rpx solid #e5e9ef;
}

.department-count {
  padding: 7rpx 12rpx;
  border-radius: 999rpx;
  background: #edf1f6;
  color: #596377;
  font-size: 23rpx;
  font-weight: 600;
}

.department-row {
  display: flex;
  align-items: center;
  min-height: 114rpx;
  padding: 10rpx 0;
  border-bottom: 1rpx solid #edf0f4;
}

.department-row:last-child {
  border-bottom: 0;
}

.department-mark {
  width: 12rpx;
  height: 42rpx;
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
  margin-top: 6rpx;
  color: #596377;
  font-size: 22rpx;
}

.primary-tag {
  flex-shrink: 0;
  padding: 7rpx 12rpx;
  margin-left: 14rpx;
  border-radius: 999rpx;
  background: #e9f0ff;
  color: #1d57c8;
  font-size: 21rpx;
  font-weight: 600;
}

.account-panel {
  padding-top: 4rpx;
  padding-bottom: 4rpx;
}

.account-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  min-height: 92rpx;
  gap: 24rpx;
  border-bottom: 1rpx solid #edf0f4;
}

.account-row:last-child {
  border-bottom: 0;
}

.account-label {
  color: #4b5568;
  font-size: 26rpx;
}

.account-value {
  color: #596377;
  font-size: 24rpx;
  text-align: right;
}

.role-value {
  color: #18784d;
  font-weight: 600;
}

.logout-button {
  width: 100%;
  margin-top: 32rpx;
}

.compact-empty {
  padding-top: 48rpx;
  padding-bottom: 42rpx;
}

@media screen and (max-width: 360px) {
  .profile-hero {
    padding-right: 28rpx;
    padding-left: 28rpx;
  }

  .avatar {
    width: 96rpx;
    height: 96rpx;
  }

  .profile-copy {
    margin-left: 20rpx;
  }

  .profile-name {
    font-size: 33rpx;
  }

  .department-panel,
  .account-panel {
    padding-right: 24rpx;
    padding-left: 24rpx;
  }
}
</style>
