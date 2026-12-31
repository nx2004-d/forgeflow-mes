<template>
  <view class="workbench-page">
    <view class="workbench-header">
      <view>
        <text class="header-kicker">FORGEFLOW MES</text>
        <text class="header-title">工作台</text>
        <text class="header-caption">生产作业与管理功能集中入口</text>
      </view>
      <view class="role-badge">{{ access.roleLabel || '生产员工' }}</view>
    </view>

    <view class="page-shell workbench-content">
      <view class="tool-section surface">
        <view class="section-head">
          <view>
            <text class="section-title">生产作业</text>
            <text class="section-caption">{{access.workshopOnly ? '按岗位查看可用功能' : '扫码上报与个人记录'}}</text>
          </view>
        </view>

        <view class="tool-list">
          <view
            v-for="tool in productionTools"
            :key="tool.key"
            class="tool-row"
            :class="{ disabled: !tool.enabled }"
            hover-class="tool-row-active"
            role="button"
            @tap="openTool(tool)"
          >
            <view class="tool-accent" :class="tool.colorClass"></view>
            <view class="tool-copy">
              <view class="tool-title-line">
                <text class="tool-title">{{ tool.title }}</text>
                <text v-if="tool.badge" class="tool-badge">{{ tool.badge }}</text>
              </view>
              <text v-if="tool.enabled" class="tool-caption">{{ tool.caption }}</text>
              <text v-else class="action-reason">{{ toolReason(tool) }}</text>
            </view>
            <text class="tool-action">{{ tool.enabled ? '进入' : '说明' }}</text>
          </view>
        </view>
      </view>

      <view v-if="!access.workshopOnly" class="tool-section surface">
        <view class="section-head">
          <view>
            <text class="section-title">生产管理</text>
            <text class="section-caption">订单、进度与全公司扫码记录</text>
          </view>
          <text v-if="!access.manager" class="permission-tag">需管理权限</text>
        </view>

        <view class="tool-list">
          <view
            v-for="tool in managerTools"
            :key="tool.key"
            class="tool-row"
            :class="{ disabled: !tool.enabled }"
            hover-class="tool-row-active"
            role="button"
            @tap="openTool(tool)"
          >
            <view class="tool-accent" :class="tool.colorClass"></view>
            <view class="tool-copy">
              <view class="tool-title-line">
                <text class="tool-title">{{ tool.title }}</text>
                <text v-if="tool.badge" class="tool-badge">{{ tool.badge }}</text>
              </view>
              <text v-if="tool.enabled" class="tool-caption">{{ tool.caption }}</text>
              <text v-else class="action-reason">{{ toolReason(tool) }}</text>
            </view>
            <text class="tool-action">{{ tool.enabled ? '进入' : '说明' }}</text>
          </view>
        </view>
      </view>
    </view>
  </view>
</template>

<script>
import { getAccess, requireLogin, updateProfile } from '../../utils/auth'
import { get } from '../../utils/request'

export default {
  data() {
    return {
      access: getAccess(),
      refreshing: false,
    }
  },
  computed: {
    productionTools() {
      const tools = [
        ...(this.access.canUseLots ? [{key:'lots',title:'批次作业',caption:'领取、清点、专检与交接',colorClass:'icon-green',enabled:true}] : []),
        ...(this.access.canViewAlerts ? [{key:'alerts',title:'我的提醒',caption:'交接、超时及待处理事项',colorClass:'icon-cyan',enabled:true}] : []),
        {key:'flowQueue',title:'我的部门任务',caption:'待接收、生产中与返工任务',colorClass:'icon-green',enabled:true,badge:''},
        {
          key: 'coloring',
          title: '上色作业',
          caption: this.access.coloringOperate ? '收料、质检拍照、确认报工' : '查看全部上色进度（只读）',
          colorClass: 'icon-cyan',
          enabled: Boolean(this.access.coloringQuery),
          badge: this.access.coloringOperate ? '' : this.access.coloringQuery ? '只读' : '无权限',
        },
        {
          key: 'scan',
          title: '扫码识别',
          caption: '识别订单，按允许操作接单、完工',
          colorClass: 'icon-blue',
          enabled: true,
          badge: '',
        },
        {
          key: 'myRecords',
          title: '我的提交',
          caption: '查看本人上传的状态、数量和备注',
          colorClass: 'icon-green',
          enabled: true,
          badge: '',
        },
        {
          key: 'departments',
          title: '部门管理',
          caption: '查看生产部门及当前账号的部门分配',
          colorClass: 'icon-violet',
          enabled: true,
          badge: '',
        },
      ]
      if (!this.access.workshopOnly) return tools
      return tools.filter(tool => tool.enabled && !['flowQueue','myRecords'].includes(tool.key)
        && (tool.key !== 'scan' || this.access.canUseLots))
    },
    managerTools() {
      const manager = Boolean(this.access.manager)
      return [
        {
          key: 'orders',
          title: '订单管理',
          caption: '查询订单、客户、交期和生产状态',
          colorClass: 'icon-orange',
          enabled: manager,
          badge: manager ? '' : '管理权限',
        },
        {
          key: 'progress',
          title: '进度追踪',
          caption: '查看订单总进度和各生产部门状态',
          colorClass: 'icon-cyan',
          enabled: manager,
          badge: manager ? '' : '管理权限',
        },
        {
          key: 'managerRecords',
          title: '扫码记录管理',
          caption: '筛选全公司的扫码上传明细',
          colorClass: 'icon-red',
          enabled: manager,
          badge: this.access.canDeleteFeedback ? '可删除错误记录' : manager ? '只读' : '管理权限',
        },
      ]
    },
  },
  onShow() {
    if (!requireLogin()) return
    this.access = getAccess()
    this.refreshAccess()
  },
  onPullDownRefresh() {
    this.refreshAccess().finally(() => uni.stopPullDownRefresh())
  },
  methods: {
    async refreshAccess() {
      if (this.refreshing || this.access.workshopOnly) return
      this.refreshing = true
      try {
        const response = await get('/badge/mini/me')
        if (!updateProfile(response.data)) return
        this.access = getAccess()
      } catch (error) {
        if (error.code !== 401) {
          uni.showToast({ title: error.message, icon: 'none' })
        }
      } finally {
        this.refreshing = false
      }
    },
    toolReason(tool) {
      if (tool.key === 'scan') return '未分配生产部门，请联系管理员分配。'
      if (tool.key === 'coloring') return '缺少上色查询权限，请联系管理员开通。'
      return '缺少手机生产管理权限，请联系管理员开通。'
    },
    openTool(tool) {
      if (!tool.enabled) {
        uni.showModal({
          title: '暂不可用',
          content: this.toolReason(tool),
          showCancel: false,
        })
        return
      }

      const routes = {
        lots: '/pages/lots/index',
        alerts: '/pages/alerts/index',
        flowQueue: '/pages/flow/queue',
        coloring: '/pages/coloring/index',
        scan: '/pages/scan/index',
        myRecords: '/pages/records/index',
        departments: '/pages/departments/index',
        orders: '/pages/manager/index',
        progress: '/pages/progress/index',
        managerRecords: '/pages/manager/records',
      }
      const url = routes[tool.key]
      if (url) uni.navigateTo({ url })
    },
  },
}
</script>

<style scoped>
.workbench-page {
  min-height: 100vh;
}

.workbench-header {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  min-height: 214rpx;
  padding: 36rpx 36rpx 58rpx;
  background: linear-gradient(135deg, #164a9b 0%, #2563bf 100%);
  color: #ffffff;
}

.header-kicker,
.header-title,
.header-caption {
  display: block;
}

.header-kicker {
  color: #cfe0ff;
  font-size: 21rpx;
  font-weight: 600;
  letter-spacing: 2rpx;
}

.header-title {
  margin-top: 8rpx;
  font-size: 42rpx;
  font-weight: 700;
  line-height: 1.3;
}

.header-caption {
  margin-top: 10rpx;
  color: #dce8ff;
  font-size: 24rpx;
  line-height: 1.5;
}

.role-badge {
  flex-shrink: 0;
  margin-left: 24rpx;
  max-width: 220rpx;
  padding: 12rpx 18rpx;
  border: 1rpx solid rgba(255, 255, 255, 0.35);
  border-radius: 999rpx;
  background: rgba(255, 255, 255, 0.14);
  font-size: 22rpx;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.workbench-content {
  margin-top: -24rpx;
}

.tool-section {
  margin-bottom: 24rpx;
  padding: 28rpx;
}

.section-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 20rpx;
  padding-bottom: 24rpx;
  border-bottom: 1rpx solid #e7ebf1;
}

.section-caption {
  display: block;
}

.permission-tag {
  flex-shrink: 0;
  padding: 8rpx 12rpx;
  border-radius: 999rpx;
  background: #edf1f6;
  color: #596377;
  font-size: 21rpx;
  font-weight: 600;
}

.tool-list {
  padding-top: 2rpx;
}

.tool-row {
  display: flex;
  align-items: center;
  min-height: 126rpx;
  margin-top: 14rpx;
  padding: 16rpx 18rpx;
  border: 1rpx solid #e3e9f1;
  border-radius: 16rpx;
  background: #f9fbfe;
}

.tool-row-active {
  border-color: #bfd2f4;
  background: #eef4ff;
}

.tool-row.disabled {
  border-color: #e5e9ef;
  background: #f5f7fa;
}

.tool-accent {
  width: 8rpx;
  height: 62rpx;
  flex-shrink: 0;
  border-radius: 999rpx;
}

.icon-blue {
  background: #2563eb;
}

.icon-green {
  background: #1f9d55;
}

.icon-violet {
  background: #7c3aed;
}

.icon-orange {
  background: #d97706;
}

.icon-cyan {
  background: #0891b2;
}

.icon-red {
  background: #d13a3a;
}

.tool-copy {
  display: flex;
  flex: 1;
  min-width: 0;
  margin-left: 20rpx;
  flex-direction: column;
}

.tool-title-line {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12rpx;
}

.tool-title {
  color: #25324a;
  font-size: 29rpx;
  font-weight: 700;
}

.tool-badge {
  padding: 6rpx 11rpx;
  border-radius: 999rpx;
  background: #edf1f6;
  color: #596377;
  font-size: 20rpx;
  font-weight: 600;
}

.tool-caption {
  margin-top: 9rpx;
  color: #596377;
  font-size: 23rpx;
  line-height: 1.45;
}

.tool-action {
  flex-shrink: 0;
  margin-left: 14rpx;
  padding: 10rpx 14rpx;
  border-radius: 10rpx;
  background: #eef4ff;
  color: #1d57c8;
  font-size: 21rpx;
  font-weight: 650;
}

.tool-row.disabled .tool-title,
.tool-row.disabled .tool-caption {
  color: #697386;
}

.tool-row.disabled .tool-action {
  background: #e9edf2;
  color: #596377;
}

@media screen and (max-width: 360px) {
  .workbench-header {
    padding-right: 28rpx;
    padding-left: 28rpx;
  }

  .role-badge {
    max-width: 180rpx;
    margin-left: 16rpx;
    padding-right: 14rpx;
    padding-left: 14rpx;
  }

  .tool-section {
    padding: 24rpx;
  }

  .tool-row {
    padding-right: 14rpx;
    padding-left: 14rpx;
  }

  .tool-copy {
    margin-left: 16rpx;
  }

  .tool-action {
    margin-left: 10rpx;
  }
}
</style>
