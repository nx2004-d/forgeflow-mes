<script setup>
import { computed, ref } from 'vue'

const props = defineProps({ snapshot: { type: Object, required: true } })
const search = ref('')
const stage = ref('')
const stages = computed(() => [...new Set(props.snapshot.rows.map(row => row.currentStage).filter(Boolean))])
const filteredRows = computed(() => {
  const term = search.value.trim().toLowerCase()
  return props.snapshot.rows.filter(row => {
    if (stage.value && row.currentStage !== stage.value) return false
    return !term || [row.serialNo, row.orderNo, row.designNo]
      .some(value => String(value ?? '').toLowerCase().includes(term))
  })
})
</script>

<template>
  <section class="snapshot" aria-labelledby="coloring-design-heading">
    <h2 id="coloring-design-heading">上色设计订单</h2>
    <div class="snapshot-dates">
      <p>订单日期 <time :datetime="snapshot.rangeStart">{{ snapshot.rangeStart }}</time> 至 <time :datetime="snapshot.rangeEnd">{{ snapshot.rangeEnd }}</time></p>
      <p>固定快照 <time :datetime="snapshot.capturedAt.replace(' ', 'T')">{{ snapshot.capturedAt }}</time></p>
    </div>

    <div class="snapshot-filters" role="group" aria-label="设计订单筛选">
      <label>
        搜索设计订单
        <input v-model="search" type="search" placeholder="流水号、订单号或图号" enterkeyhint="search">
      </label>
      <label>
        记录时工序
        <select v-model="stage">
          <option value="">全部工序</option>
          <option v-for="item in stages" :key="item" :value="item">{{ item }}</option>
        </select>
      </label>
    </div>

    <p class="snapshot-count" role="status">显示 {{ filteredRows.length }} / {{ snapshot.rows.length }} 单</p>
    <ul v-if="filteredRows.length" class="snapshot-list" role="list" aria-label="上色设计订单明细">
      <li v-for="row in filteredRows" :key="row.serialNo + '/' + row.orderNo">
        <dl>
          <div><dt>流水号</dt><dd class="snapshot-serial">{{ row.serialNo || '—' }}</dd></div>
          <div><dt>订单号</dt><dd>{{ row.orderNo || '—' }}</dd></div>
          <div><dt>订单日期</dt><dd><time v-if="row.orderDate" :datetime="row.orderDate">{{ row.orderDate }}</time><template v-else>—</template></dd></div>
          <div><dt>图号</dt><dd>{{ row.designNo || '—' }}</dd></div>
          <div><dt>数量</dt><dd>{{ row.quantity ?? '—' }}</dd></div>
          <div class="snapshot-stage"><dt>记录时工序</dt><dd>{{ row.currentStage || '—' }}</dd></div>
          <div class="snapshot-requirement"><dt>工艺要求</dt><dd>{{ row.processRequirement || '—' }}</dd></div>
        </dl>
      </li>
    </ul>
    <p v-else class="snapshot-empty">{{ snapshot.rows.length ? '没有匹配的设计订单' : '本期快照无设计订单' }}</p>
  </section>
</template>

<style scoped>
.snapshot {
  container-type: inline-size;
  margin-top: 16px;
  padding: clamp(12px, 2vw, 20px);
  background: #fff;
  border: 1px solid #dfe9e3;
  border-radius: 10px;
}
.snapshot h2 { margin: 0; font-size: 20px; }
.snapshot-dates { display: flex; flex-wrap: wrap; column-gap: 20px; margin: 7px 0 16px; }
.snapshot-dates p { margin: 2px 0; color: #52675e; font-size: 13px; }
.snapshot-dates time, .snapshot-list dd { font-variant-numeric: tabular-nums; }
.snapshot-filters { display: grid; gap: 10px; }
.snapshot-filters label { display: grid; gap: 5px; min-width: 0; color: #52675e; font-size: 13px; }
.snapshot-filters input, .snapshot-filters select {
  width: 100%;
  min-height: 44px;
  padding: 6px 9px;
  border: 1px solid #bfcec6;
  border-radius: 6px;
  background: #fff;
  color: #182f29;
  font: inherit;
  font-size: 16px;
}
.snapshot-filters :focus-visible { outline: 2px solid #17634f; outline-offset: 2px; }
.snapshot-count { margin: 14px 0 7px; color: #52675e; font-size: 13px; }
.snapshot-list { margin: 0; padding: 0; border-bottom: 1px solid #e0eae4; list-style: none; }
.snapshot-list li { border-top: 1px solid #e0eae4; }
.snapshot-list dl {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px 12px;
  margin: 0;
  padding: 10px 0;
}
.snapshot-list dt { color: #52675e; font-size: 12px; }
.snapshot-list dd { margin: 1px 0 0; font-size: 14px; overflow-wrap: anywhere; }
.snapshot-list .snapshot-serial { color: #145745; font-weight: 700; }
.snapshot-requirement { grid-column: 1 / -1; }
.snapshot-requirement dd { white-space: pre-wrap; }
.snapshot-empty { margin: 0; padding: 20px 0; text-align: center; color: #52675e; }

@container (min-width: 340px) {
  .snapshot-filters { grid-template-columns: minmax(0, 2fr) minmax(0, 1fr); }
}
@container (min-width: 700px) {
  .snapshot-list dl {
    grid-template-columns: minmax(60px, .75fr) minmax(86px, 1fr) minmax(88px, .85fr) minmax(65px, .9fr) minmax(42px, .5fr) minmax(92px, .95fr) minmax(140px, 1.6fr);
  }
  .snapshot-requirement { grid-column: auto; }
}
</style>
