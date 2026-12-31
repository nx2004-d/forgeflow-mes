<script setup>
import { ref,onMounted,onBeforeUnmount,nextTick } from 'vue'
import '../styles/core-pages.css'
import { useRoute } from 'vue-router'
import { api } from '../api'
import ProductionSheet from '../components/ProductionSheet.vue'
import { printPages,packArtworkRows } from '../print-layout'
import {drawRules} from '../print-rules'
const route=useRoute(),order=ref(null),images=ref([]),ready=ref(false),error=ref(''),sheets=ref([]),pages=ref([])
onMounted(async()=>{document.body.classList.add('production-print-ready');try{order.value=(await api('/mes/orders/'+route.params.id+'/production-sheet')).data;for(const image of order.value.artworks||[]){const blob=await api(`/mes/orders/${route.params.id}/artworks/${image.artworkId}/content`,{responseType:'blob'});images.value.push({...image,url:URL.createObjectURL(blob)})}pages.value=printPages(order.value,images.value);await nextTick();await Promise.all(sheets.value.map(sheet=>sheet.awaitQr()));await nextTick();await document.fonts.ready;await Promise.all(Array.from(document.querySelectorAll('.print-view img')).map(img=>img.decode()));await paginate();drawRules();window.addEventListener('beforeprint',drawRules);ready.value=true}catch(e){error.value=e.message}})
onBeforeUnmount(()=>{window.removeEventListener('beforeprint',drawRules);document.body.classList.remove('production-print-ready');images.value.forEach(image=>URL.revokeObjectURL(image.url))})
async function paginate(){
 const part=pages.value.at(-1)
 if(part.images.length<2)return
 const page=document.querySelector('.print-view .print-page:last-child')
 const section=page.querySelector('.sheet-artwork'),sheet=page.querySelector('.production-sheet'),footer=page.querySelector('footer')
 const pxPerMm=sheet.getBoundingClientRect().width/190
 const style=getComputedStyle(section)
 const available=277*pxPerMm-(section.getBoundingClientRect().top-sheet.getBoundingClientRect().top)-footer.getBoundingClientRect().height-5*pxPerMm-parseFloat(style.paddingTop)-parseFloat(style.paddingBottom)
 const groups=packArtworkRows(part.images,[...section.querySelectorAll('figure')].map(f=>f.getBoundingClientRect().height),available,parseFloat(style.rowGap))
 pages.value=[...pages.value.slice(0,-1),...groups.map(images=>({...part,images}))]
 await nextTick();await Promise.all(sheets.value.map(s=>s.awaitQr()));await nextTick()
 await Promise.all([...document.querySelectorAll('.print-view img')].map(img=>img.decode()))
}
function print(){if(ready.value)window.print()}
</script>
<template><div class="core-page print-screen"><Teleport defer to="#order-detail-header"><div class="print-heading"><h1>生产单打印预览</h1><div class="print-actions"><router-link class="print-back" :to="'/orders/'+route.params.id">返回订单详情</router-link><el-button class="print-action" type="primary" :disabled="!ready" :loading="!ready&&!error" @click="print">打印生产单</el-button>
<small v-if="!ready" class="action-reason no-print" role="status">{{ error ? '生产单加载失败，请返回订单详情核对资料后重新打开打印预览。' : '正在排版生产单，请等图稿和二维码加载完成。' }}</small></div></div></Teleport><el-alert v-if="error" :title="error" type="error" :closable="false" class="no-print print-error" />
<div v-if="order" class="print-view"><section v-for="(part,index) in pages" :key="index" class="print-page" :class="{'notes-page':part.notesOnly,'pack-art':!part.notesOnly&&images.length>1}"><ProductionSheet ref="sheets" :model="part.model" :order="order" :images="part.images" :notes-only="part.notesOnly" readonly printing/><footer class="production-page-number">{{ index+1 }} / {{ pages.length }} · FORGEFLOW MES</footer></section></div></div></template>
<style>.print-heading{display:flex;align-items:center;justify-content:space-between;gap:20px;min-height:44px;min-width:0}.print-heading h1{margin:0;color:#173c32;font-size:22px;font-weight:700;line-height:1.3;letter-spacing:.01em}.print-actions{display:flex;align-items:center;justify-content:flex-end;gap:10px;flex-wrap:wrap}.print-back{display:inline-flex;align-items:center;justify-content:center;gap:8px;min-height:38px;padding:0 14px;border:1px solid #d6e3de;border-radius:8px;background:#fff;color:#365a50;font-size:13px;font-weight:500;transition:background .15s,border-color .15s}.print-back::before{content:'←';font-size:16px;line-height:1}.print-back:hover{background:#f2f8f5;border-color:#a8c8ba}.print-back:focus-visible,.print-action:focus-visible{outline:3px solid #8bcbb8;outline-offset:2px}.print-actions .print-action{height:38px;padding:0 14px;border-radius:8px;font-size:13px;font-weight:600}.print-error{margin-bottom:16px}@media(max-width:600px){.print-heading{gap:10px;flex-wrap:wrap}.print-heading h1{font-size:19px}.print-actions{margin-left:auto}.print-back,.print-actions .print-action{min-height:36px;height:36px}}@media screen{.print-screen{min-width:0}.print-screen .print-view{max-width:100%;background:#edf2f1;border-radius:12px;padding:20px;box-sizing:border-box}.print-screen .print-page{flex-shrink:0}.print-screen .core-caption{margin:0 0 14px}@media(max-width:540px){.print-screen .print-view{padding:12px}}}.print-controls{margin-bottom:24px}.print-view{overflow-x:auto}.print-page{background:white;width:210mm;min-height:297mm;padding:10mm;margin:0 auto 20px;box-shadow:0 2px 20px #22334412;box-sizing:border-box}.production-page-number{font-size:8pt;color:#718096;text-align:right;margin-top:3mm}.print-view .production-paper{box-sizing:border-box!important;grid-template-columns:154fr 36fr!important}.print-view .sheet-tracking{width:auto!important}@page{size:A4 portrait;margin:10mm}@media print{html,body{width:auto!important;height:auto!important;background:white!important}body:not(.production-print-ready) .shell{display:none!important}.production-print-ready .sidebar,.production-print-ready .topbar,.production-print-ready .no-print{display:none!important}.production-print-ready .workspace{margin:0!important}.production-print-ready main{max-width:none!important;margin:0!important;padding:0!important}.production-print-ready .print-view{overflow:visible}.production-print-ready .print-page{width:190mm;min-height:0;padding:0;margin:0;box-shadow:none;break-after:page}.production-print-ready .print-page:last-child{break-after:auto}.production-print-ready .production-sheet{padding:0!important}.production-print-ready .sheet-explanation{break-inside:avoid}.production-print-ready .sheet-artwork{break-inside:avoid}.production-print-ready .production-page-number{margin-top:2mm}}
/* Single physical stroke per edge, including the QR column and the two full-width rules. */
.print-view .is-print{--rule:.75pt solid transparent}
.print-view .is-print .production-paper{border:var(--rule)}
.print-view .is-print .excel-header{border-collapse:separate;border-spacing:0}
.print-view .is-print .excel-header :is(th,td){border:0;border-right:var(--rule);border-bottom:var(--rule)}
.print-view .is-print .excel-header tr>:last-child{border-right:0}
.print-view .is-print .excel-header tr:last-child>*{border-bottom:0}
.print-view .is-print .sheet-tracking{border-left:var(--rule)}
.print-view .is-print .serial-panel{border-bottom:var(--rule)}
.print-view .is-print .sheet-explanation{border-block:var(--rule)}
.print-view .pack-art .sheet-artwork{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));align-content:start;align-items:start;gap:3mm}
.print-view .pack-art figure{min-width:0}.print-view .pack-art figure img{display:block;max-width:100%;max-height:100mm;width:auto;height:auto;margin:auto}
.print-view .notes-page .is-print.notes-only .sheet-explanation{min-height:0}
</style>
