<template>
  <div class="dashboard-editor-container">
    <el-row :gutter="16" class="summary-row">
      <el-col :xs="24" :sm="12" :lg="6" v-for="item in summaryCards" :key="item.title">
        <el-card class="summary-card" shadow="hover" @click.native="go(item.path)">
          <div class="summary-icon" :class="item.iconClass">
            <i :class="item.icon"></i>
          </div>
          <div class="summary-content">
            <div class="summary-title">{{ item.title }}</div>
            <div class="summary-value">{{ item.value }}</div>
            <div class="summary-note">{{ item.note }}</div>
          </div>
        </el-card>
      </el-col>
    </el-row>

    <el-row :gutter="16" class="shortcut-row">
      <el-col :xs="24" :md="8">
        <el-card class="shortcut-card" shadow="never">
          <div class="shortcut-title">订单管理</div>
          <div class="shortcut-desc">录入客户、订单内容、数量和交期。</div>
          <el-button type="primary" plain icon="el-icon-s-order" @click="go('/mes/pro/workorder')">进入订单</el-button>
        </el-card>
      </el-col>
      <el-col :xs="24" :md="8">
        <el-card class="shortcut-card" shadow="never">
          <div class="shortcut-title">扫码上传</div>
          <div class="shortcut-desc">部门扫码后提交进行中、返工或已完成。</div>
          <el-button type="primary" plain icon="el-icon-upload2" @click="go('/mes/pro/feedback')">进入扫码上传</el-button>
        </el-card>
      </el-col>
      <el-col :xs="24" :md="8">
        <el-card class="shortcut-card" shadow="never">
          <div class="shortcut-title">进度看板</div>
          <div class="shortcut-desc">按生产部门查看每个订单当前进度。</div>
          <el-button type="primary" plain icon="el-icon-data-line" @click="go('/mes/pro/progress-board')">查看看板</el-button>
        </el-card>
      </el-col>
    </el-row>

    <el-card class="progress-card" shadow="never">
      <div slot="header" class="clearfix">
        <span>生产进度</span>
        <el-button class="header-action" type="text" icon="el-icon-refresh" @click="getList">刷新</el-button>
      </div>
      <el-table
        v-loading="loading"
        :data="rows"
        row-key="workorderId">
        <el-table-column label="订单编号" fixed width="180" prop="orderNo">
          <template slot-scope="scope">
            <el-button
              size="mini"
              type="text"
              @click="handleView(scope.row)"
              v-hasPermi="['mes:pro:workorder:query']"
            >{{ scope.row.orderNo }}</el-button>
          </template>
        </el-table-column>
        <el-table-column label="订单内容" min-width="180" prop="orderTitle" :show-overflow-tooltip="true"/>
        <el-table-column label="客户" min-width="140" prop="customerName" :show-overflow-tooltip="true"/>
        <el-table-column label="数量" width="110" align="center">
          <template slot-scope="scope">
            {{ formatQuantity(scope.row.quantity, scope.row.unitName) }}
          </template>
        </el-table-column>
        <el-table-column label="当前部门" width="130" align="center" prop="currentDepartment" />
        <el-table-column label="总进度" width="160" align="center">
          <template slot-scope="scope">
            <el-progress :percentage="scope.row.progressPercent || 0" :stroke-width="8" />
          </template>
        </el-table-column>
        <el-table-column label="交期" width="120" align="center" prop="dueDate" />
        <el-table-column
          v-for="department in departments"
          :key="department.departmentId"
          :label="department.departmentName"
          width="120"
          align="center"
        >
          <template slot-scope="scope">
            <el-tag :type="cellTagType(cellFor(scope.row, department))" size="mini">
              {{ cellStatusText(cellFor(scope.row, department)) }}
            </el-tag>
          </template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<script>
import { getOrderProgressBoard } from '@/api/badge/progress'

export default {
  name: 'Index',
  data() {
    return {
      loading: true,
      queryParams: { status: 'CONFIRMED' },
      rows: [],
      departments: [],
      total: 0
    }
  },
  computed: {
    startedCount() {
      return this.rows.filter(row => (row.progressPercent || 0) > 0).length
    },
    finishedCount() {
      return this.rows.filter(row => row.status === 'FINISHED' || (row.progressPercent || 0) >= 100).length
    },
    summaryCards() {
      return [
        {
          title: '已确认订单',
          value: this.total,
          note: '当前生产订单池',
          icon: 'el-icon-s-order',
          iconClass: 'blue',
          path: '/mes/pro/workorder'
        },
        {
          title: '生产部门',
          value: this.departments.length,
          note: '按部门追踪进度',
          icon: 'el-icon-office-building',
          iconClass: 'green',
          path: '/mes/md/workshop'
        },
        {
          title: '有进度',
          value: this.startedCount,
          note: '已有扫码上传记录',
          icon: 'el-icon-upload2',
          iconClass: 'orange',
          path: '/mes/pro/feedback'
        },
        {
          title: '已完成',
          value: this.finishedCount,
          note: '已完成或总进度100%',
          icon: 'el-icon-view',
          iconClass: 'purple',
          path: '/mes/pro/progress-board'
        }
      ];
    }
  },
  created() {
    this.getList();
  },
  methods: {
    getList() {
      this.loading = true;
      getOrderProgressBoard(this.queryParams).then(response => {
        const board = response.data || {};
        this.rows = board.rows || [];
        this.departments = board.departments || [];
        this.total = board.total || 0;
      }).finally(() => {
        this.loading = false;
      });
    },
    go(path) {
      this.$router.push(path).catch(() => {});
    },
    handleView() {
      this.go('/mes/pro/workorder');
    },
    cellFor(row, department) {
      const key = String(department.departmentId);
      return (row.departmentProgress && row.departmentProgress[key]) || { status: 'NOT_STARTED' };
    },
    cellStatusText(cell) {
      const labels = {
        DONE: '已完成',
        IN_PROGRESS: '进行中',
        REWORK: '返工',
        NOT_STARTED: '未开始'
      };
      return labels[cell.status] || '未开始';
    },
    cellTagType(cell) {
      const types = {
        DONE: 'success',
        IN_PROGRESS: 'primary',
        REWORK: 'danger',
        NOT_STARTED: 'info'
      };
      return types[cell.status] || 'info';
    },
    formatQuantity(quantity, unitName) {
      if (quantity === null || quantity === undefined || quantity === '') {
        return '-';
      }
      return unitName ? `${this.formatNumber(quantity)} ${unitName}` : this.formatNumber(quantity);
    },
    formatNumber(value) {
      const numberValue = Number(value);
      if (Number.isNaN(numberValue)) {
        return value;
      }
      return numberValue.toLocaleString('zh-CN', {
        maximumFractionDigits: 2
      });
    }
  }
}
</script>

<style lang="scss" scoped>
.dashboard-editor-container {
  min-height: calc(100vh - 84px);
  padding: 24px;
  background-color: rgb(240, 242, 245);
  position: relative;
}

.summary-row {
  margin-bottom: 16px;
}

.summary-card {
  min-height: 118px;
  margin-bottom: 16px;
  cursor: pointer;

  ::v-deep .el-card__body {
    display: flex;
    align-items: center;
    padding: 22px;
  }
}

.summary-icon {
  width: 54px;
  height: 54px;
  border-radius: 6px;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #fff;
  font-size: 26px;
  margin-right: 18px;
}

.summary-icon.blue {
  background: #3a7afe;
}

.summary-icon.green {
  background: #1f9d72;
}

.summary-icon.orange {
  background: #e59420;
}

.summary-icon.purple {
  background: #6f5bd7;
}

.summary-title {
  color: #606266;
  font-size: 14px;
  line-height: 20px;
}

.summary-value {
  color: #303133;
  font-size: 24px;
  font-weight: 600;
  line-height: 34px;
}

.summary-note {
  color: #909399;
  font-size: 12px;
  line-height: 18px;
}

.shortcut-row {
  margin-bottom: 16px;
}

.shortcut-card {
  margin-bottom: 16px;
}

.shortcut-title {
  color: #303133;
  font-size: 16px;
  font-weight: 600;
  margin-bottom: 8px;
}

.shortcut-desc {
  min-height: 40px;
  color: #606266;
  font-size: 13px;
  line-height: 20px;
  margin-bottom: 14px;
}

.progress-card {
  margin-bottom: 16px;
}

.header-action {
  float: right;
  padding: 3px 0;
}

@media (max-width: 768px) {
  .dashboard-editor-container {
    padding: 12px;
  }

  .summary-card ::v-deep .el-card__body {
    padding: 16px;
  }
}
</style>
