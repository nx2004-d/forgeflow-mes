<template>
  <main class="public-track-page">
    <section v-if="loading" class="state-panel">
      <i class="el-icon-loading"></i>
      <span>Loading order progress...</span>
    </section>

    <section v-else-if="error" class="state-panel state-panel--error">
      <strong>Order link unavailable</strong>
      <span>{{ error }}</span>
    </section>

    <section v-else class="track-shell">
      <div class="brand-bar">
        <img :src="brandLogo" alt="FORGEFLOW" />
        <span>Order Progress</span>
      </div>
      <header class="track-header">
        <div>
          <p class="eyebrow">Production Progress</p>
          <h1>{{ order.title || order.orderNo }}</h1>
          <p class="order-no">{{ order.orderNo }}</p>
        </div>
        <span class="status-pill" :class="statusClass(order.publicStatus)">
          {{ order.publicStatus || 'In production' }}
        </span>
      </header>

      <section class="summary-grid">
        <div>
          <span>Order Content</span>
          <strong>{{ displayProduct(order) }}</strong>
        </div>
        <div>
          <span>Customer</span>
          <strong>{{ order.customerName || '-' }}</strong>
        </div>
        <div>
          <span>Quantity</span>
          <strong>{{ formatQuantity(order.quantity, order.unitName) }}</strong>
        </div>
        <div>
          <span>Estimated Date</span>
          <strong>{{ order.etaDate || order.dueDate || '-' }}</strong>
        </div>
        <div>
          <span>Last Updated</span>
          <strong>{{ order.lastUpdated || '-' }}</strong>
        </div>
        <div>
          <span>Contact</span>
          <strong>{{ order.contactName || '-' }}</strong>
        </div>
      </section>

      <section v-for="batch in order.batches" :key="batch.cardId || batch.cardCode || batch.batchNo" class="batch-panel">
        <div class="batch-head">
          <div>
            <span class="batch-label">Order</span>
            <h2>{{ batch.itemName || batch.batchNo || order.orderNo }}</h2>
          </div>
          <div class="batch-current">
            <span>Current Department</span>
            <strong>{{ batch.currentStep || 'Not started' }}</strong>
          </div>
        </div>

        <div class="progress-line">
          <span :style="{ width: progressWidth(batch.steps) }"></span>
        </div>

        <ol v-if="batch.steps && batch.steps.length" class="timeline">
          <li v-for="(step, index) in batch.steps" :key="index" :class="stepClass(step.status)">
            <div class="step-dot"></div>
            <div class="step-body">
              <div class="step-title">
                <strong>{{ step.stepName || step.stepCode }}</strong>
                <span>{{ readableStepStatus(step.status) }}</span>
              </div>
              <p>
                <span v-if="step.startedAt">Updated {{ step.completedAt || step.startedAt }}</span>
              </p>
            </div>
          </li>
        </ol>

        <p v-else class="empty-text">This order has not entered production yet.</p>
      </section>

      <section v-if="!order.batches || !order.batches.length" class="batch-panel">
        <p class="empty-text">This order has not entered production yet.</p>
      </section>

      <footer class="track-footer">
        <a v-if="order.contactEmail" :href="'mailto:' + order.contactEmail" class="action-link">
          Contact Sales
        </a>
        <span v-if="order.logisticsNo" class="tracking-no">Tracking No. {{ order.logisticsNo }}</span>
      </footer>
    </section>
  </main>
</template>

<script>
import { getPublicOrder } from '@/api/badge/public'
import brandLogo from '@/assets/logo/forgeflow-wordmark.png'

export default {
  name: 'BadgePublicTrack',
  data() {
    return {
      brandLogo,
      loading: true,
      error: '',
      order: {
        batches: []
      }
    }
  },
  created() {
    this.loadOrder()
  },
  methods: {
    loadOrder() {
      const token = this.$route.params.token
      this.loading = true
      getPublicOrder(token).then(response => {
        this.order = response.data || { batches: [] }
        this.loading = false
      }).catch(() => {
        this.error = 'The progress link is invalid, expired, or not published yet.'
        this.loading = false
      })
    },
    formatQuantity(quantity, unitName) {
      if (quantity === null || quantity === undefined || quantity === '') {
        return '-'
      }
      return unitName ? `${quantity} ${unitName}` : String(quantity)
    },
    displayProduct(order) {
      if (!order) {
        return '-'
      }
      if (order.productName && order.productName !== 'Custom Order') {
        return order.productName
      }
      return order.title || order.orderNo || '-'
    },
    progressWidth(steps) {
      if (!steps || !steps.length) {
        return '0%'
      }
      const done = steps.filter(step => step.status === 'DONE').length
      const active = steps.some(step => step.status === 'IN_PROGRESS') ? 0.5 : 0
      const review = steps.some(step => step.status === 'REWORK') ? 0.5 : 0
      return `${Math.min(100, Math.round(((done + active + review) / steps.length) * 100))}%`
    },
    readableStepStatus(status) {
      const labels = {
        DONE: 'Completed',
        IN_PROGRESS: 'In production',
        REWORK: 'Quality review',
        NOT_STARTED: 'Waiting'
      }
      return labels[status] || status || 'Pending'
    },
    stepClass(status) {
      return {
        'is-done': status === 'DONE',
        'is-active': status === 'IN_PROGRESS',
        'is-rework': status === 'REWORK'
      }
    },
    statusClass(status) {
      const value = (status || '').toLowerCase()
      return {
        'status-pill--done': value.indexOf('finished') >= 0 || value.indexOf('shipped') >= 0,
        'status-pill--paused': value.indexOf('paused') >= 0,
        'status-pill--active': value.indexOf('production') >= 0 || value.indexOf('prepar') >= 0,
        'status-pill--waiting': value.indexOf('waiting') >= 0
      }
    }
  }
}
</script>

<style scoped>
.public-track-page {
  min-height: 100vh;
  background: #f5f7fb;
  color: #182235;
  padding: 32px 16px;
  font-family: Inter, Arial, "PingFang SC", "Microsoft YaHei", sans-serif;
}

.track-shell,
.state-panel {
  max-width: 980px;
  margin: 0 auto;
}

.brand-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  min-height: 44px;
  margin-bottom: 12px;
}

.brand-bar img {
  width: 112px;
  height: 40px;
  object-fit: contain;
}

.brand-bar span {
  color: #475467;
  font-size: 13px;
  font-weight: 600;
}

.state-panel {
  min-height: 280px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 12px;
  background: #ffffff;
  border: 1px solid #e3e8f2;
  border-radius: 8px;
  color: #3d4a5f;
}

.state-panel--error {
  color: #a61b1b;
}

.track-header {
  display: flex;
  justify-content: space-between;
  gap: 20px;
  align-items: flex-start;
  background: #ffffff;
  border: 1px solid #e3e8f2;
  border-radius: 8px;
  padding: 28px;
}

.eyebrow,
.order-no,
.batch-label {
  margin: 0;
  font-size: 13px;
  color: #667085;
}

.eyebrow {
  text-transform: uppercase;
  letter-spacing: 0;
}

.track-header h1,
.batch-head h2 {
  margin: 6px 0;
  font-size: 28px;
  line-height: 1.2;
  font-weight: 700;
}

.batch-head h2 {
  font-size: 20px;
}

.status-pill {
  flex: 0 0 auto;
  border-radius: 999px;
  padding: 8px 14px;
  background: #eef2f7;
  color: #344054;
  font-weight: 700;
  font-size: 13px;
}

.status-pill--active {
  background: #e8f1ff;
  color: #175cd3;
}

.status-pill--done {
  background: #e9f8ef;
  color: #087443;
}

.status-pill--paused {
  background: #fff4e5;
  color: #a15c00;
}

.status-pill--waiting {
  background: #eef2f7;
  color: #475467;
}

.summary-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  margin-top: 16px;
}

.summary-grid div,
.batch-panel {
  background: #ffffff;
  border: 1px solid #e3e8f2;
  border-radius: 8px;
}

.summary-grid div {
  padding: 16px;
}

.summary-grid span,
.batch-current span {
  display: block;
  color: #667085;
  font-size: 12px;
  margin-bottom: 6px;
}

.summary-grid strong,
.batch-current strong {
  display: block;
  color: #182235;
  font-size: 15px;
  line-height: 1.35;
  overflow-wrap: anywhere;
}

.batch-panel {
  margin-top: 16px;
  padding: 22px;
}

.batch-head {
  display: flex;
  justify-content: space-between;
  gap: 16px;
  align-items: flex-start;
}

.batch-current {
  text-align: right;
}

.progress-line {
  height: 8px;
  background: #e7ecf4;
  border-radius: 999px;
  overflow: hidden;
  margin: 18px 0 20px;
}

.progress-line span {
  display: block;
  height: 100%;
  background: #2563eb;
}

.timeline {
  list-style: none;
  padding: 0;
  margin: 0;
}

.timeline li {
  display: grid;
  grid-template-columns: 18px 1fr;
  gap: 12px;
  padding: 0 0 18px;
}

.timeline li:last-child {
  padding-bottom: 0;
}

.step-dot {
  width: 12px;
  height: 12px;
  margin-top: 4px;
  border-radius: 50%;
  background: #9ca3af;
}

.is-active .step-dot {
  background: #2563eb;
}

.is-done .step-dot {
  background: #16a34a;
}

.is-rework .step-dot {
  background: #dc2626;
}

.step-title {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  align-items: baseline;
}

.step-title strong {
  font-size: 15px;
}

.step-title span {
  color: #667085;
  font-size: 13px;
}

.step-body p,
.empty-text {
  margin: 5px 0 0;
  color: #667085;
  font-size: 13px;
  line-height: 1.5;
}

.step-body p span + span {
  margin-left: 16px;
}

.track-footer {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  align-items: center;
  margin-top: 18px;
  color: #667085;
}

.action-link {
  display: inline-flex;
  align-items: center;
  min-height: 40px;
  padding: 0 16px;
  border-radius: 8px;
  background: #182235;
  color: #ffffff;
  text-decoration: none;
  font-weight: 700;
}

.tracking-no {
  font-size: 14px;
}

@media (max-width: 720px) {
  .public-track-page {
    padding: 16px 12px;
  }

  .track-header,
  .batch-head,
  .track-footer {
    display: block;
  }

  .track-header {
    padding: 22px;
  }

  .track-header h1 {
    font-size: 23px;
  }

  .status-pill {
    display: inline-flex;
    margin-top: 14px;
  }

  .summary-grid {
    grid-template-columns: 1fr;
  }

  .batch-current {
    margin-top: 12px;
    text-align: left;
  }

  .step-title {
    display: block;
  }

  .step-title span {
    display: block;
    margin-top: 4px;
  }

  .step-body p span {
    display: block;
  }

  .step-body p span + span {
    margin-left: 0;
  }

  .action-link,
  .tracking-no {
    margin-top: 10px;
  }
}
</style>
