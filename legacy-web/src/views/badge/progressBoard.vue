<template>
  <div class="app-container progress-board">
    <el-form
      ref="queryForm"
      :model="queryParams"
      size="small"
      :inline="true"
      class="board-filter"
    >
      <el-form-item label="订单编号" prop="workorderCode">
        <el-input
          v-model="queryParams.workorderCode"
          placeholder="请输入订单编号"
          clearable
          @keyup.enter.native="handleQuery"
        />
      </el-form-item>
      <el-form-item label="订单内容" prop="workorderName">
        <el-input
          v-model="queryParams.workorderName"
          placeholder="请输入订单内容"
          clearable
          @keyup.enter.native="handleQuery"
        />
      </el-form-item>
      <el-form-item label="客户名称" prop="clientName">
        <el-input
          v-model="queryParams.clientName"
          placeholder="请输入客户名称"
          clearable
          @keyup.enter.native="handleQuery"
        />
      </el-form-item>
      <el-form-item label="状态" prop="status">
        <el-select v-model="queryParams.status" placeholder="全部状态" clearable>
          <el-option label="草稿" value="PREPARE" />
          <el-option label="已确认" value="CONFIRMED" />
          <el-option label="已完成" value="FINISHED" />
          <el-option label="已取消" value="CANCELED" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" icon="el-icon-search" size="mini" @click="handleQuery">搜索</el-button>
        <el-button icon="el-icon-refresh" size="mini" @click="resetQuery">重置</el-button>
      </el-form-item>
    </el-form>

    <section class="board-summary">
      <div>
        <span>订单数</span>
        <strong>{{ total }}</strong>
      </div>
      <div>
        <span>有进度</span>
        <strong>{{ summary.started }}</strong>
      </div>
      <div>
        <span>已完成</span>
        <strong>{{ summary.finished }}</strong>
      </div>
      <div>
        <span>生产部门</span>
        <strong>{{ departments.length }}</strong>
      </div>
    </section>

    <el-table
      v-loading="loading"
      :data="rows"
      border
      class="board-table"
      row-key="workorderId"
    >
      <el-table-column label="订单" fixed min-width="250">
        <template slot-scope="scope">
          <div class="order-cell">
            <strong>{{ scope.row.orderNo }}</strong>
            <span>{{ scope.row.orderTitle || '-' }}</span>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="客户" fixed min-width="140" prop="customerName" :show-overflow-tooltip="true" />
      <el-table-column label="数量" width="120" align="center">
        <template slot-scope="scope">
          {{ formatQuantity(scope.row.quantity, scope.row.unitName) }}
        </template>
      </el-table-column>
      <el-table-column label="当前部门" width="130" align="center" prop="currentDepartment" />
      <el-table-column label="总进度" width="150" align="center">
        <template slot-scope="scope">
          <el-progress
            :percentage="scope.row.progressPercent || 0"
            :stroke-width="8"
            :show-text="true"
          />
        </template>
      </el-table-column>
      <el-table-column label="交期" width="120" align="center" prop="dueDate" />
      <el-table-column label="状态" width="100" align="center">
        <template slot-scope="scope">
          <el-tag :type="orderStatusType(scope.row.status)" size="mini">
            {{ orderStatusText(scope.row.status) }}
          </el-tag>
        </template>
      </el-table-column>

      <el-table-column
        v-for="department in departments"
        :key="department.departmentId"
        :label="department.departmentName"
        min-width="190"
        align="center"
      >
        <template slot-scope="scope">
          <div class="dept-cell" :class="cellClass(cellFor(scope.row, department))">
            <span class="dept-status">{{ cellStatusText(cellFor(scope.row, department)) }}</span>
            <small v-if="cellFor(scope.row, department).quantityReported">
              上传 {{ formatNumber(cellFor(scope.row, department).quantityReported) }}
            </small>
            <small v-if="cellFor(scope.row, department).lastUpdated">
              {{ cellFor(scope.row, department).lastUpdated }}
            </small>
          </div>
        </template>
      </el-table-column>

      <el-table-column label="最后更新" width="170" align="center" prop="lastUpdated" />
    </el-table>

    <pagination
      v-show="total > 0"
      :total="total"
      :page.sync="queryParams.pageNum"
      :limit.sync="queryParams.pageSize"
      @pagination="getList"
    />
  </div>
</template>

<script>
import { getOrderProgressBoard } from '@/api/badge/progress'

export default {
  name: 'BadgeProgressBoard',
  data() {
    return {
      loading: false,
      total: 0,
      departments: [],
      rows: [],
      queryParams: {
        pageNum: 1,
        pageSize: 10,
        workorderCode: null,
        workorderName: null,
        clientName: null,
        status: null
      }
    }
  },
  computed: {
    summary() {
      const started = this.rows.filter(row => (row.progressPercent || 0) > 0).length
      const finished = this.rows.filter(row => row.status === 'FINISHED' || (row.progressPercent || 0) >= 100).length
      return { started, finished }
    }
  },
  created() {
    this.getList()
  },
  methods: {
    getList() {
      this.loading = true
      getOrderProgressBoard(this.queryParams).then(response => {
        const board = response.data || {}
        this.departments = board.departments || []
        this.rows = board.rows || []
        this.total = board.total || 0
        this.loading = false
      }).catch(() => {
        this.loading = false
      })
    },
    handleQuery() {
      this.queryParams.pageNum = 1
      this.getList()
    },
    resetQuery() {
      this.resetForm('queryForm')
      this.handleQuery()
    },
    cellFor(row, department) {
      const key = String(department.departmentId)
      return (row.departmentProgress && row.departmentProgress[key]) || { status: 'NOT_STARTED' }
    },
    cellStatusText(cell) {
      const labels = {
        DONE: '已完成',
        IN_PROGRESS: '进行中',
        REWORK: '返工',
        NOT_STARTED: '未开始'
      }
      return labels[cell.status] || '未开始'
    },
    cellClass(cell) {
      return {
        'is-done': cell.status === 'DONE',
        'is-active': cell.status === 'IN_PROGRESS',
        'is-rework': cell.status === 'REWORK',
        'is-empty': !cell.status || cell.status === 'NOT_STARTED'
      }
    },
    formatQuantity(quantity, unitName) {
      if (quantity === null || quantity === undefined || quantity === '') {
        return '-'
      }
      return unitName ? `${this.formatNumber(quantity)} ${unitName}` : this.formatNumber(quantity)
    },
    formatNumber(value) {
      const numberValue = Number(value)
      if (Number.isNaN(numberValue)) {
        return value
      }
      return numberValue.toLocaleString('zh-CN', {
        maximumFractionDigits: 2
      })
    },
    orderStatusText(status) {
      const labels = {
        PREPARE: '草稿',
        CONFIRMED: '已确认',
        FINISHED: '已完成',
        CANCELED: '已取消'
      }
      return labels[status] || status || '-'
    },
    orderStatusType(status) {
      const types = {
        PREPARE: 'info',
        CONFIRMED: 'primary',
        FINISHED: 'success',
        CANCELED: 'danger'
      }
      return types[status] || 'info'
    }
  }
}
</script>

<style scoped>
.progress-board {
  color: #1f2937;
}

.board-filter {
  padding: 4px 0 10px;
}

.board-summary {
  display: grid;
  grid-template-columns: repeat(4, minmax(120px, 1fr));
  gap: 12px;
  margin: 0 0 14px;
}

.board-summary > div {
  min-height: 68px;
  border: 1px solid #e5e7eb;
  border-radius: 6px;
  background: #ffffff;
  padding: 12px 14px;
}

.board-summary span {
  display: block;
  color: #667085;
  font-size: 12px;
  line-height: 1.4;
}

.board-summary strong {
  display: block;
  margin-top: 4px;
  font-size: 22px;
  color: #111827;
}

.board-table {
  width: 100%;
}

.order-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
  line-height: 1.35;
}

.order-cell strong {
  color: #1769e0;
  font-weight: 700;
}

.order-cell span {
  color: #475467;
}

.dept-cell {
  min-height: 78px;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  justify-content: center;
  gap: 5px;
  text-align: left;
  border-left: 3px solid #d0d5dd;
  padding: 8px 10px;
  background: #f9fafb;
}

.dept-cell strong {
  max-width: 100%;
  color: #1f2937;
  font-size: 13px;
  font-weight: 700;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dept-cell small {
  max-width: 100%;
  color: #667085;
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dept-status {
  display: inline-flex;
  align-items: center;
  height: 22px;
  padding: 0 8px;
  border-radius: 999px;
  background: #eef2f7;
  color: #475467;
  font-size: 12px;
  font-weight: 700;
}

.dept-cell.is-active {
  border-left-color: #2f80ed;
  background: #f0f6ff;
}

.dept-cell.is-active .dept-status {
  background: #dbeafe;
  color: #175cd3;
}

.dept-cell.is-done {
  border-left-color: #12b76a;
  background: #f0fdf4;
}

.dept-cell.is-done .dept-status {
  background: #dcfce7;
  color: #067647;
}

.dept-cell.is-rework {
  border-left-color: #f04438;
  background: #fff4f3;
}

.dept-cell.is-rework .dept-status {
  background: #fee4e2;
  color: #b42318;
}

.dept-cell.is-empty {
  border-left-color: #d0d5dd;
  background: #fbfcfe;
}

@media (max-width: 900px) {
  .board-summary {
    grid-template-columns: repeat(2, minmax(120px, 1fr));
  }
}
</style>
