<template>
  <div class="app-container order-qr-page">
    <el-form ref="queryForm" :model="queryParams" size="small" :inline="true" class="qr-filter">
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

    <div class="qr-toolbar">
      <span>每个二维码对应一个订单，生产部门扫码后进入“扫码上传”页面更新进度。</span>
    </div>

    <el-table v-loading="loading" :data="orderList" border class="qr-table">
      <el-table-column label="订单" min-width="260">
        <template slot-scope="scope">
          <div class="order-cell">
            <strong>{{ scope.row.workorderCode }}</strong>
            <span>{{ scope.row.workorderName || '-' }}</span>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="客户" prop="clientName" min-width="130" :show-overflow-tooltip="true" />
      <el-table-column label="数量" width="120" align="center">
        <template slot-scope="scope">
          {{ formatQuantity(scope.row.quantity, scope.row.unitName || scope.row.unitOfMeasure) }}
        </template>
      </el-table-column>
      <el-table-column label="交期" prop="requestDate" width="120" align="center" />
      <el-table-column label="状态" width="100" align="center">
        <template slot-scope="scope">
          <el-tag :type="statusType(scope.row.status)" size="mini">
            {{ statusText(scope.row.status) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="扫码上传二维码" width="170" align="center">
        <template slot-scope="scope">
          <img class="qr-image" :src="qrUrl(scope.row)" :alt="scope.row.workorderCode">
        </template>
      </el-table-column>
      <el-table-column label="扫码地址" min-width="260">
        <template slot-scope="scope">
          <el-input class="scan-url" :value="scanUrl(scope.row)" readonly size="mini" />
        </template>
      </el-table-column>
      <el-table-column label="操作" width="240" align="center" fixed="right">
        <template slot-scope="scope">
          <el-button
            size="mini"
            type="text"
            icon="el-icon-position"
            @click="openScan(scope.row)"
          >打开上传</el-button>
          <el-button
            size="mini"
            type="text"
            icon="el-icon-printer"
            @click="printQr(scope.row)"
          >打印</el-button>
          <el-button
            size="mini"
            type="text"
            icon="el-icon-document-copy"
            v-clipboard:copy="scanUrl(scope.row)"
            v-clipboard:success="clipboardSuccess"
          >复制</el-button>
        </template>
      </el-table-column>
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
import { listWorkorder } from '@/api/mes/pro/workorder'
import { qrImageUrl } from '@/api/badge/scan'

export default {
  name: 'Procard',
  data() {
    return {
      loading: true,
      total: 0,
      orderList: [],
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
  created() {
    this.getList()
  },
  methods: {
    getList() {
      this.loading = true
      listWorkorder(this.queryParams).then(response => {
        this.orderList = response.rows || []
        this.total = response.total || 0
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
    scanBaseUrl() {
      const configuredUrl = process.env.VUE_APP_SCAN_BASE_URL
      if (configuredUrl) {
        return configuredUrl.replace(/\/+$/, '')
      }

      return window.location.origin
    },
    scanUrl(row) {
      return this.scanBaseUrl() + '/scan/upload?orderNo=' + encodeURIComponent(row.workorderCode || '')
    },
    qrUrl(row) {
      return qrImageUrl(this.scanUrl(row))
    },
    openScan(row) {
      window.open(this.scanUrl(row), '_blank')
    },
    printQr(row) {
      const qr = this.qrUrl(row)
      const url = this.scanUrl(row)
      const title = row.workorderCode || '订单二维码'
      const win = window.open('', '_blank')
      if (!win) {
        this.$modal.msgError('浏览器拦截了打印窗口')
        return
      }
      win.document.write(`
        <!doctype html>
        <html>
          <head>
            <meta charset="utf-8">
            <title>${title}</title>
            <style>
              body { font-family: Arial, "Microsoft YaHei", sans-serif; margin: 28px; color: #1f2937; }
              .label { width: 360px; border: 1px solid #d8dee9; padding: 22px; }
              h1 { font-size: 20px; margin: 0 0 10px; }
              p { margin: 4px 0; font-size: 14px; color: #4b5563; }
              img { width: 220px; height: 220px; margin: 18px 0 10px; }
              .url { word-break: break-all; font-size: 11px; color: #6b7280; }
            </style>
          </head>
          <body>
            <div class="label">
              <h1>${title}</h1>
              <p>${row.workorderName || ''}</p>
              <p>客户：${row.clientName || '-'}</p>
              <img src="${qr}" />
              <p>扫码上传生产进度</p>
              <p class="url">${url}</p>
            </div>
          </body>
        </html>
      `)
      win.document.close()
      win.focus()
      setTimeout(() => win.print(), 500)
    },
    clipboardSuccess() {
      this.$modal.msgSuccess('复制成功')
    },
    formatQuantity(quantity, unitName) {
      if (quantity === null || quantity === undefined || quantity === '') {
        return '-'
      }
      return Number(quantity).toLocaleString() + (unitName ? ' ' + unitName : '')
    },
    statusText(status) {
      const map = {
        PREPARE: '草稿',
        CONFIRMED: '已确认',
        FINISHED: '已完成',
        CANCELED: '已取消'
      }
      return map[status] || status || '-'
    },
    statusType(status) {
      const map = {
        PREPARE: 'info',
        CONFIRMED: '',
        FINISHED: 'success',
        CANCELED: 'danger'
      }
      return map[status] || 'info'
    }
  }
}
</script>

<style scoped>
.order-qr-page {
  color: #303133;
}

.qr-filter {
  margin-bottom: 12px;
}

.qr-toolbar {
  display: flex;
  align-items: center;
  min-height: 36px;
  margin-bottom: 10px;
  color: #606266;
  font-size: 13px;
}

.qr-table {
  width: 100%;
}

.order-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
  line-height: 1.35;
}

.order-cell strong {
  color: #1f6feb;
  font-weight: 600;
}

.order-cell span {
  color: #606266;
}

.qr-image {
  display: block;
  width: 108px;
  height: 108px;
  margin: 4px auto;
  border: 1px solid #dcdfe6;
  background: #fff;
}

.scan-url ::v-deep .el-input__inner {
  font-size: 12px;
  color: #606266;
}
</style>
