<script setup>
import { useSlots } from 'vue'
import { useMobile, useListDate } from '../use-mobile'
import { label } from '../api'
import { formatMinute } from '../format-minute'
import { useSession } from '../session'
import MobileOrderArt from './MobileOrderArt.vue'
import OrderArtworkCell from './OrderArtworkCell.vue'
import OrderListStatus from './OrderListStatus.vue'
const session=useSession()
const mobile=useMobile()
const listDate=useListDate(mobile)
const props = defineProps({rows:{type:Array,default:()=>[]},showGallery:Boolean})
const detailTarget=row=>({path:'/orders/'+row.workorderId,query:props.showGallery?{tab:'progress',from:'board'}:{}})
const slots = useSlots()
const dueDays = row => slots.statusFilter && row.dueInDays
function stageNotes(row) {
  const stage = row.currentStage
  if (slots.statusFilter && !stage) return []
  const notes = []
  if (!(dueDays(row) < 0 && stage?.stageStatus === 'IN_PROGRESS')) notes.push(label(stage?.stageStatus))
  if (props.showGallery && stage?.attemptNo > 1) notes.push('返工第 ' + stage.attemptNo + ' 轮')
  return notes
}
const serial=row=>row.serialPending ? '流水号读取中' : (row.serialUnavailable ? '流水号暂不可用' : (row.serialNo ?? '暂无流水号'))
const department=row=>row.currentStage?.workshopNameSnapshot || (row.flowStatus==='WAIT_CLOSE'?'待核对发货':'—')
const status=row=>row.statusPending ? '状态读取中' : (row.displayStatusUnavailable ? '状态暂不可用' : label(row.displayStatus || row.flowStatus))
</script>
<template>
<div v-if="mobile" class="board-list">
  <div v-if="$slots.statusFilter" class="board-filter"><slot name="statusFilter" /></div>
  <p v-if="!rows.length" class="empty-note">暂无订单</p>
  <article v-for="row in rows" :key="row.workorderId">
    <OrderArtworkCell v-if="showGallery && session.can('mes:order:artwork:read')" :order-id="row.workorderId" :serial-no="serial(row)" :orders="rows" compact discover />
    <MobileOrderArt v-if="!showGallery" :order-id="row.workorderId" :serial-no="serial(row)" :orders="rows" />
    <router-link :to="detailTarget(row)">
      <strong>{{ serial(row) }}</strong>
      <OrderListStatus :due-in-days="dueDays(row)" overdue-class="board-state">
        <span class="board-state" :class="{issue:row.flowStatus==='ON_HOLD',ended:['SHIPPED','CLOSED','CANCELED','FINISHED'].includes(row.flowStatus)}">{{ showGallery && row.routeProgress ? row.routeProgress.status : status(row) }}</span>
        <small v-if="showGallery && row.routeProgress?.note">{{row.routeProgress.note}}</small>
      </OrderListStatus>
      <small v-if="row.serialUnavailable && row.orderNo">订单号 {{ row.orderNo }}</small>
      <small>{{ [department(row), ...stageNotes(row)].join(' · ') }}</small>
      <small>{{ listDate(formatMinute(row.createdAt)) }}</small>
    </router-link>
    <router-link v-if="showGallery" class="board-progress" aria-label="查看全流程图" :to="{path:'/orders/'+row.workorderId,query:{tab:'progress',gallery:'1',from:'board'}}">全程图</router-link>
    <el-progress :percentage="row.progressPercent || 0" :stroke-width="6" />
  </article>
</div>
<el-table v-else :data="rows" stripe border empty-text="暂无订单" style="width:100%"><el-table-column label="流水号" :min-width="showGallery?260:125"><template #default="{row}"><div class="serial-artwork">
  <router-link :to="detailTarget(row)">{{ serial(row) }}
    <small v-if="row.serialUnavailable && row.orderNo" class="muted">订单号 {{ row.orderNo }}</small>
  </router-link>
  <OrderArtworkCell v-if="showGallery&&session.can('mes:order:artwork:read')" :key="row.workorderId" :order-id="row.workorderId" :serial-no="serial(row)" :orders="rows" discover />
</div></template></el-table-column>
<el-table-column label="状态" min-width="125">
  <template #header><slot name="statusFilter">状态</slot></template>
  <template #default="{row}">
    <OrderListStatus :due-in-days="dueDays(row)" overdue-class="flow-table-status">
      <template v-if="showGallery && row.routeProgress">
        <span class="flow-table-status">{{ row.routeProgress.status }}</span>
        <div v-if="row.routeProgress.note" class="muted">{{ row.routeProgress.note }}</div>
      </template>
      <span v-else class="flow-table-status" :class="{'status-unavailable':row.displayStatusUnavailable||row.statusPending}">{{ status(row) }}</span>
    </OrderListStatus>
  </template>
</el-table-column>
<el-table-column label="当前部门" min-width="170"><template #default="{row}">{{ department(row) }}
  <div class="muted">{{ stageNotes(row).join(' · ') }}</div>
</template></el-table-column>
<el-table-column label="阶段进度" min-width="170"><template #default="{row}"><el-progress :percentage="row.progressPercent || 0" :stroke-width="7" /></template></el-table-column>
<el-table-column label="创建时间" min-width="170"><template #default="{row}">{{ formatMinute(row.createdAt) }}</template></el-table-column>
<el-table-column v-if="showGallery" label="流程与照片" min-width="148"><template #default="{row}"><el-button @click.stop="$router.push({path:'/orders/'+row.workorderId,query:{tab:'progress',gallery:'1',from:'board'}})">查看全流程图</el-button></template></el-table-column>
</el-table></template>
<style scoped>
.board-filter { display:flex; align-items:center; justify-content:space-between; gap:8px }
.board-list article { display:flex; flex-wrap:wrap; align-items:center; gap:6px 10px; padding:10px 0; font-size:13px; overflow-wrap:anywhere }
.board-list article+article { border-top:1px solid var(--mes-line) }
.board-list a { flex:1; min-width:0 }
.board-list strong { font-size:18px; color:#153d36; margin-right:6px }
.board-list small { display:block; color:#536c65; font-size:13px; margin-top:3px }
.board-list .el-progress { flex-basis:100% }
.board-list .board-progress { display:grid; place-items:center; background:#e6f4ef; border-radius:6px; min-height:44px; flex:none; min-width:0; padding:0 8px }
.board-state { font-size:12px; color:#006345; background:#dcf6ea; padding:2px 5px; border-radius:4px }
.board-filter ~ article .board-state { display:inline-block; max-width:100% }
.board-state.issue { color:#b42318; background:#ffebe9 }
.board-state.ended { color:#535c65; background:#eceef0 }

.serial-artwork{display:flex;align-items:center;gap:12px;flex-wrap:wrap}.serial-artwork a{white-space:nowrap}
.serial-artwork small{display:block;white-space:normal;overflow-wrap:anywhere}
</style>
