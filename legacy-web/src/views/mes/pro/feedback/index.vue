<template>
  <div class="app-container scan-upload-page">
    <section class="scan-entry">
      <el-form size="small" :inline="true" @submit.native.prevent>
        <el-form-item label="订单二维码/编号">
          <el-input
            ref="scanInput"
            v-model="scanCode"
            class="scan-input"
            placeholder="扫码或输入订单编号"
            clearable
            @keyup.enter.native="loadOrder"
          />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" icon="el-icon-search" @click="loadOrder">识别订单</el-button>
          <el-button icon="el-icon-refresh" @click="resetScan">清空</el-button>
        </el-form-item>
      </el-form>

      <div v-if="currentOrder" class="order-strip">
        <div>
          <span>订单编号</span>
          <strong>{{ currentOrder.orderNo }}</strong>
        </div>
        <div>
          <span>订单内容</span>
          <strong>{{ currentOrder.orderTitle || '-' }}</strong>
        </div>
        <div>
          <span>客户</span>
          <strong>{{ currentOrder.customerName || '-' }}</strong>
        </div>
        <div>
          <span>数量</span>
          <strong>{{ formatQuantity(currentOrder.quantity, currentOrder.unitName) }}</strong>
        </div>
        <div>
          <span>交期</span>
          <strong>{{ currentOrder.dueDate || '-' }}</strong>
        </div>
      </div>
    </section>

    <section class="report-section">
      <el-form
        ref="reportForm"
        :model="reportForm"
        :rules="reportRules"
        label-width="96px"
        size="small"
      >
        <el-row :gutter="18">
          <el-col :xs="24" :sm="12" :lg="8">
            <el-form-item label="生产部门" prop="workstationId">
              <el-select
                v-model="reportForm.workstationId"
                filterable
                placeholder="请选择本次扫码所在生产部门"
                style="width: 100%"
                @change="handleStationChange"
              >
                <el-option
                  v-for="station in departmentOptions"
                  :key="station.workstationId"
                  :label="departmentLabel(station)"
                  :value="station.workstationId"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12" :lg="8">
            <el-form-item label="进度状态" prop="progressStatus">
              <el-radio-group v-model="reportForm.progressStatus">
                <el-radio-button label="DONE">已完成</el-radio-button>
                <el-radio-button label="IN_PROGRESS">进行中</el-radio-button>
                <el-radio-button label="REWORK">返工</el-radio-button>
              </el-radio-group>
            </el-form-item>
          </el-col>
          <el-col :xs="24" :sm="12" :lg="8">
            <el-form-item label="上传数量" prop="quantity">
              <el-input-number
                v-model="reportForm.quantity"
                :min="1"
                :max="99999999"
                :precision="0"
                controls-position="right"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
        </el-row>

        <div v-if="selectedStation" class="station-strip">
          <span>当前生产部门：{{ departmentLabel(selectedStation) }}</span>
        </div>

        <el-form-item label="现场备注" prop="remark">
          <el-input
            v-model="reportForm.remark"
            type="textarea"
            :rows="3"
            maxlength="500"
            show-word-limit
            placeholder="可填写异常、返工、缺料、已完成说明等"
          />
        </el-form-item>

        <el-form-item>
          <el-button
            type="primary"
            icon="el-icon-upload2"
            :loading="submitting"
            :disabled="!currentOrder"
            @click="submitProgress"
          >提交进度</el-button>
          <el-button icon="el-icon-data-line" @click="openBoard">查看进度看板</el-button>
        </el-form-item>
      </el-form>
    </section>

    <section class="record-section">
      <div class="record-header">
        <strong>最近上传记录</strong>
        <el-form ref="recordQueryForm" :model="recordQuery" size="mini" :inline="true">
          <el-form-item label="订单编号" prop="workorderCode">
            <el-input
              v-model="recordQuery.workorderCode"
              placeholder="订单编号"
              clearable
              @keyup.enter.native="handleRecordQuery"
            />
          </el-form-item>
          <el-form-item label="生产部门" prop="workstationName">
            <el-input
              v-model="recordQuery.workstationName"
              placeholder="生产部门"
              clearable
              @keyup.enter.native="handleRecordQuery"
            />
          </el-form-item>
          <el-form-item label="状态" prop="status">
            <el-select v-model="recordQuery.status" placeholder="全部" clearable>
              <el-option label="进行中" value="APPROVING" />
              <el-option label="已完成" value="FINISHED" />
              <el-option label="返工" value="REWORK" />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button type="primary" icon="el-icon-search" @click="handleRecordQuery">搜索</el-button>
            <el-button icon="el-icon-refresh" @click="resetRecordQuery">重置</el-button>
          </el-form-item>
        </el-form>
      </div>

      <el-table v-loading="loadingRecords" :data="feedbackList" border class="record-table">
        <el-table-column label="订单编号" prop="workorderCode" min-width="150" />
        <el-table-column label="订单内容" prop="workorderName" min-width="200" :show-overflow-tooltip="true" />
        <el-table-column label="生产部门" min-width="180">
          <template slot-scope="scope">
            <div class="station-cell">
              <strong>{{ scope.row.workstationName || scope.row.processName || '-' }}</strong>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="数量" prop="quantityFeedback" width="100" align="center" />
        <el-table-column label="上传人" prop="nickName" width="110" align="center" />
        <el-table-column label="上传时间" width="170" align="center">
          <template slot-scope="scope">
            {{ parseTime(scope.row.feedbackTime, '{y}-{m}-{d} {h}:{i}:{s}') }}
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100" align="center">
          <template slot-scope="scope">
            <el-tag :type="feedbackStatusType(scope.row.status)" size="mini">
              {{ feedbackStatusText(scope.row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="备注" prop="remark" min-width="180" :show-overflow-tooltip="true" />
        <el-table-column label="操作" width="90" align="center" fixed="right">
          <template slot-scope="scope">
            <el-button
              size="mini"
              type="text"
              icon="el-icon-delete"
              @click="handleDeleteRecord(scope.row)"
            >删除</el-button>
          </template>
        </el-table-column>
      </el-table>

      <pagination
        v-show="recordTotal > 0"
        :total="recordTotal"
        :page.sync="recordQuery.pageNum"
        :limit.sync="recordQuery.pageSize"
        @pagination="getRecords"
      />
    </section>
  </div>
</template>

<script>
import { listFeedback, delFeedback } from '@/api/mes/pro/feedback'
import { getScanOptions, getScanOrder, submitScanProgress } from '@/api/badge/scan'

export default {
  name: 'Feedback',
  data() {
    return {
      scanCode: '',
      currentOrder: null,
      workstations: [],
      feedbackList: [],
      recordTotal: 0,
      loadingRecords: false,
      submitting: false,
      reportForm: {
        workorderId: null,
        orderNo: null,
        workstationId: null,
        processId: null,
        progressStatus: 'DONE',
        quantity: 1,
        remark: null,
        evidenceUrls: null
      },
      reportRules: {
        workstationId: [
          { required: true, message: '请选择生产部门', trigger: 'change' }
        ],
        progressStatus: [
          { required: true, message: '请选择进度状态', trigger: 'change' }
        ],
        quantity: [
          { required: true, message: '请输入上传数量', trigger: 'blur' }
        ]
      },
      recordQuery: {
        pageNum: 1,
        pageSize: 10,
        workorderCode: null,
        workstationName: null,
        status: null
      }
    }
  },
  computed: {
    departmentOptions() {
      const options = []
      const seen = {}
      this.workstations.forEach(station => {
        const key = station.workshopId || station.workstationId
        if (!seen[key]) {
          seen[key] = true
          options.push(station)
        }
      })
      return options
    },
    selectedStation() {
      return this.workstations.find(item => item.workstationId === this.reportForm.workstationId)
    }
  },
  watch: {
    '$route.query.orderNo'(value) {
      if (value && value !== this.scanCode) {
        this.scanCode = value
        this.loadOrder()
      }
    }
  },
  created() {
    this.scanCode = this.$route.query.orderNo || this.$route.query.code || ''
    this.getOptions()
    this.getRecords()
    if (this.scanCode) {
      this.loadOrder()
    }
  },
  mounted() {
    if (!this.scanCode && this.$refs.scanInput) {
      this.$refs.scanInput.focus()
    }
  },
  methods: {
    getOptions() {
      getScanOptions().then(response => {
        const data = response.data || {}
        this.workstations = data.workstations || []
      })
    },
    loadOrder() {
      const orderNo = this.normalizeScanCode(this.scanCode)
      if (!orderNo) {
        this.$modal.msgError('请先扫码或输入订单编号')
        return
      }
      getScanOrder(orderNo).then(response => {
        this.currentOrder = response.data
        this.scanCode = response.data.orderNo
        this.reportForm.workorderId = response.data.workorderId
        this.reportForm.orderNo = response.data.orderNo
        this.reportForm.quantity = this.safeQuantity(response.data.quantity)
        this.recordQuery.workorderCode = response.data.orderNo
        this.getRecords()
      })
    },
    normalizeScanCode(value) {
      if (!value) {
        return ''
      }
      const text = String(value).trim()
      const match = text.match(/[?&]orderNo=([^&]+)/)
      return match ? decodeURIComponent(match[1]) : text
    },
    resetScan() {
      this.scanCode = ''
      this.currentOrder = null
      this.reportForm.workorderId = null
      this.reportForm.orderNo = null
      this.reportForm.quantity = 1
      this.reportForm.remark = null
      if (this.$refs.scanInput) {
        this.$nextTick(() => this.$refs.scanInput.focus())
      }
    },
    handleStationChange() {
      if (this.selectedStation) {
        this.reportForm.processId = this.selectedStation.processId
      }
    },
    submitProgress() {
      if (!this.currentOrder) {
        this.$modal.msgError('请先识别订单')
        return
      }
      this.$refs.reportForm.validate(valid => {
        if (!valid) {
          return
        }
        this.submitting = true
        submitScanProgress(this.reportForm).then(response => {
          this.$modal.msgSuccess(response.msg || '进度已上传')
          this.reportForm.remark = null
          this.getRecords()
          this.submitting = false
        }).catch(() => {
          this.submitting = false
        })
      })
    },
    getRecords() {
      this.loadingRecords = true
      listFeedback(this.recordQuery).then(response => {
        this.feedbackList = response.rows || []
        this.recordTotal = response.total || 0
        this.loadingRecords = false
      }).catch(() => {
        this.loadingRecords = false
      })
    },
    handleRecordQuery() {
      this.recordQuery.pageNum = 1
      this.getRecords()
    },
    resetRecordQuery() {
      this.resetForm('recordQueryForm')
      this.handleRecordQuery()
    },
    handleDeleteRecord(row) {
      this.$modal.confirm('是否确认删除这条进度记录？删除后进度看板会按剩余记录重新计算。').then(function() {
        return delFeedback(row.recordId)
      }).then(() => {
        this.getRecords()
        this.$modal.msgSuccess('删除成功')
      }).catch(() => {})
    },
    openBoard() {
      this.$router.push({ path: '/mes/pro/progress-board' })
    },
    departmentLabel(station) {
      return station.workshopName || station.workstationName || station.workstationCode
    },
    safeQuantity(value) {
      const numberValue = Number(value)
      return Number.isFinite(numberValue) && numberValue > 0 ? Math.round(numberValue) : 1
    },
    formatQuantity(quantity, unitName) {
      if (quantity === null || quantity === undefined || quantity === '') {
        return '-'
      }
      return Number(quantity).toLocaleString() + (unitName ? ' ' + unitName : '')
    },
    feedbackStatusText(status) {
      const map = {
        PREPARE: '草稿',
        APPROVING: '进行中',
        UNCHECK: '待检测',
        FINISHED: '已完成',
        REWORK: '返工',
        CANCELED: '已取消'
      }
      return map[status] || status || '-'
    },
    feedbackStatusType(status) {
      const map = {
        PREPARE: 'info',
        APPROVING: 'warning',
        UNCHECK: 'warning',
        FINISHED: 'success',
        REWORK: 'danger',
        CANCELED: 'danger'
      }
      return map[status] || 'info'
    }
  }
}
</script>

<style scoped>
.scan-upload-page {
  color: #303133;
}

.scan-entry,
.report-section,
.record-section {
  border-bottom: 1px solid #e4e7ed;
  padding-bottom: 16px;
  margin-bottom: 16px;
}

.scan-input {
  width: 360px;
}

.order-strip,
.station-strip {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  align-items: center;
  padding: 12px 14px;
  background: #f7f9fc;
  border: 1px solid #e4e7ed;
  border-radius: 4px;
}

.order-strip div {
  min-width: 150px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.order-strip span,
.station-strip {
  color: #606266;
  font-size: 12px;
}

.order-strip strong {
  color: #1f2937;
  font-size: 14px;
  font-weight: 600;
}

.station-strip {
  margin: -2px 0 14px 96px;
}

.station-strip span {
  color: #303133;
}

.record-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
  margin-bottom: 10px;
}

.record-header strong {
  line-height: 28px;
  color: #303133;
}

.record-table {
  width: 100%;
}

.station-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
  line-height: 1.35;
}

.station-cell strong {
  color: #303133;
  font-weight: 600;
}

.station-cell span {
  color: #606266;
}

@media (max-width: 768px) {
  .scan-input {
    width: 100%;
  }

  .station-strip {
    margin-left: 0;
  }

  .record-header {
    display: block;
  }
}
</style>
