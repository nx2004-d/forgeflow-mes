<script setup>
import { ref, watch } from 'vue'
import QRCode from 'qrcode'
import { headerRows,columnRatios,sheetFields,displayedDate } from '../order-model'
const props=defineProps({model:{type:Object,required:true},order:Object,readonly:Boolean,images:{type:Array,default:()=>[]},printing:Boolean,notesOnly:Boolean})
const qr=ref(''),qrError=ref(''),qrTask=ref(Promise.resolve())
const total=columnRatios.reduce((a,b)=>a+b,0)
watch(()=>[props.order?.qrPayload,props.order?.qrWarning],([value,warning],_,onCleanup)=>{
  let active=true
  onCleanup(()=>{active=false})
  qr.value=''
  qrError.value=warning||''
  qrTask.value=(async()=>{
    if (!value || warning) return
    try {
      const image=await QRCode.toDataURL(value,{width:720,margin:4,errorCorrectionLevel:'M'})
      if (active) qr.value=image
    } catch { if(active) qrError.value='二维码无法生成，请联系管理员' }
  })()
},{immediate:true})
const field = key => sheetFields.find(([name])=>name===key)
const value = key => key==='orderDate'||key==='requestDate' ? displayedDate(props.model[key]) : (props.model[key]??'')
function downloadQR(){const a=document.createElement('a');a.href=qr.value;a.download=`FORGEFLOW-${props.order.serialNo||props.order.orderNo}.png`;a.click()}
defineExpose({awaitQr:async()=>{await qrTask.value;if(qrError.value)throw new Error(qrError.value);if(props.order?.qrPayload&&!qr.value)throw new Error('二维码加载失败')}})
</script>
<template><article class="production-sheet" :class="{'is-print':printing,'notes-only':notesOnly}" data-testid="production-sheet">
<div class="production-title"><strong>FORGEFLOW 生产单</strong><span v-if="printing">{{ order?.serialNo ? '流水号 '+order.serialNo : '原编号 '+order?.orderNo }}</span><span v-else>{{ order?'已保存订单':'填写生产单' }}</span></div>
<div class="production-paper">
<div class="sheet-left"><table class="excel-header"><colgroup><col v-for="(width,i) in columnRatios" :key="i" :style="{width:100*width/total+'%'}"></colgroup><tbody>
<tr v-for="(row,index) in headerRows" :key="index"><template v-for="([label,key,labelSpan,inputSpan],n) in row" :key="n"><th :colspan="labelSpan" :class="{'handwritten-label':!key}">{{ label }}</th><td :colspan="inputSpan" :data-field="key||'handwritten'">
<span v-if="!key" class="handwritten-blank" aria-label="打印后人工填写"></span>
<span v-else-if="readonly" class="saved-value">{{ value(key) }}</span>
<el-date-picker v-else-if="key==='orderDate'||key==='requestDate'" v-model="model[key]" class="sheet-date-editor" type="date" value-format="YYYY-MM-DD" format="YYYY-MM-DD" :aria-label="field(key)[1]" placeholder="选择日期" />
<textarea v-else-if="['processRequirements','backRequirements','platingRequirements','accessoryRequirements','packagingRequirements','sizeDescription','materialDescription','thicknessDescription'].includes(key)" v-model="model[key]" :aria-label="field(key)[1]" :maxlength="field(key)[2]" rows="2"></textarea>
<input v-else v-model="model[key]" :aria-label="field(key)[1]" :maxlength="field(key)[2]" :inputmode="key==='quantity'?'decimal':'text'" autocomplete="off">
</td></template></tr></tbody></table>
<section class="sheet-explanation"><strong>说明：</strong><p v-if="readonly" class="instructions">{{ model.productionInstructions }}</p><textarea v-else v-model="model.productionInstructions" aria-label="说明" maxlength="10000" rows="3" placeholder="填写生产说明，并在下方插入设计图稿"></textarea></section>
<section class="sheet-artwork"><slot name="artwork-controls"></slot><div v-if="!images.length" class="artwork-empty">{{ printing?'':'图稿区域' }}</div><figure v-for="(image,index) in images" :key="image.key||image.artworkId||index" class="artwork-figure"><img :src="image.url" :alt="image.caption||image.originalName||'订单图稿'" @click="$emit('preview',image)"><figcaption v-if="image.caption">{{ image.caption }}</figcaption><slot name="artwork-actions" :image="image"></slot></figure></section>
</div>
<aside class="sheet-tracking"><template v-if="order"><div class="serial-panel"><span>流水号</span><strong>{{ order.serialNo || '旧订单' }}</strong><small v-if="!order.serialNo">{{ order.orderNo }}</small></div><img v-if="qr" :src="qr" alt="订单固定二维码" class="sheet-qr" data-testid="order-qr"><p v-if="qrError" class="qr-error">{{ qrError }}</p><p v-if="qr" class="scan-note">扫码登录后<br>查看订单及进度</p><button v-if="qr&&!printing" type="button" class="text-button no-print" @click="downloadQR">下载二维码</button></template></aside>
</div></article></template>
<style>
.excel-header .sheet-date-editor.el-date-editor{width:100%;min-width:0}.excel-header .sheet-date-editor .el-input__wrapper{min-width:0;padding:0 3px}
.production-sheet{width:100%;min-width:860px;max-width:1100px;background:white;color:#203047;padding:20px;border-radius:8px}.production-title{display:flex;justify-content:space-between;align-items:center;margin-bottom:16px}.production-title strong{font-size:23px;color:#194d76;letter-spacing:1px}.production-title span{font-size:12px;color:#718096}.production-paper{display:grid;grid-template-columns:154fr 36fr;border:1px solid #30485c}.sheet-left{min-width:0}.excel-header{width:100%;table-layout:fixed;border-collapse:collapse}.excel-header tr{height:62px}.excel-header th,.excel-header td{border-right:1px solid #30485c;border-bottom:1px solid #30485c;padding:3px;text-align:center;font-weight:normal;font-size:12px;overflow-wrap:anywhere}.excel-header th{background:#eef3f8;line-height:1.25}.excel-header th.handwritten-label{background:#fff5ce}.excel-header td:last-child{border-right:0}.excel-header input,.excel-header textarea{width:100%;min-width:0;border:0;background:transparent;outline:none;color:inherit;font:inherit;text-align:center;padding:5px 0;resize:vertical}.excel-header input:focus,.excel-header textarea:focus{background:#f2f8ff;box-shadow:inset 0 -2px #3180b8}.saved-value{white-space:pre-wrap;line-height:1.5;display:block}.handwritten-blank{display:block;min-height:24px}.sheet-explanation{padding:12px;min-height:92px;border-bottom:1px solid #dbe3e9;font-size:13px}.sheet-explanation textarea{display:block;width:100%;border:0;outline:0;resize:vertical;font:inherit;line-height:1.7;margin-top:7px}.instructions{white-space:pre-wrap;overflow-wrap:anywhere;line-height:1.6;margin:8px 0}.sheet-artwork{padding:14px;min-height:380px}.artwork-figure{margin:0 0 20px;text-align:center;break-inside:avoid}.artwork-figure img{max-width:100%;max-height:600px;object-fit:contain;cursor:zoom-in}.artwork-figure figcaption{white-space:pre-wrap;font-size:12px;color:#59697b;margin-top:8px}.artwork-empty{height:320px;display:grid;place-items:center;color:#a7b1bd;font-size:13px}.sheet-tracking{border-left:1px solid #30485c;text-align:center;min-width:0}.serial-panel{background:#eef3f8;min-height:62px;border-bottom:1px solid #30485c;display:flex;flex-direction:column;align-items:center;justify-content:center;font-size:15px;padding:8px;overflow-wrap:anywhere}.serial-panel strong{font-size:19px;font-weight:500;line-height:1.6}.serial-panel small{font-size:10px}.sheet-qr{display:block;width:100%;aspect-ratio:1;object-fit:contain;margin:12px auto 0}.scan-note{font-size:12px;line-height:1.7;margin:5px}.text-button{border:0;background:none;color:#1c679c;cursor:pointer;padding:8px}.qr-error{font-size:12px;color:#c42a2a}.sheet-scroll{overflow-x:auto;padding-bottom:8px}.is-print.production-sheet{width:190mm;min-width:190mm;max-width:190mm;padding:0;border-radius:0}.is-print .production-title{height:12mm;margin-bottom:4mm}.is-print .production-title strong{font-size:16pt}.is-print .production-paper{grid-template-columns:154mm 36mm}.is-print .excel-header tr{height:15mm}.is-print .excel-header tr:first-child{height:16mm}.is-print .excel-header th,.is-print .excel-header td{font-size:10.5pt;padding:1mm}.is-print .excel-header{break-inside:avoid}.is-print .sheet-explanation{min-height:22mm;font-size:10.5pt;padding:2mm}.is-print .sheet-artwork{min-height:150mm;padding:2mm}.is-print .artwork-figure{margin:0}.is-print .artwork-figure img{max-width:150mm;max-height:145mm;cursor:default}.is-print .artwork-empty{height:145mm}.is-print .serial-panel{height:16mm;min-height:16mm;font-size:11pt;padding:1mm}.is-print .serial-panel strong{font-size:12pt}.is-print .sheet-qr{width:34mm;height:34mm;margin:2mm auto}.is-print .scan-note{font-size:9pt}.is-print .artwork-figure figcaption{font-size:9pt}.is-print .sheet-tracking{width:36mm}.is-print .production-paper{box-sizing:content-box;width:190mm}
.is-print.notes-only .sheet-artwork{display:none}.is-print.notes-only .sheet-explanation{min-height:180mm}

/* Keep the tracking panel within the header; notes and artwork span the sheet. */
.is-print .sheet-left{display:contents}
.is-print .excel-header{grid-column:1;grid-row:1;align-self:stretch;height:100%}
.is-print .sheet-tracking{grid-column:2;grid-row:1}
.is-print .sheet-qr{margin:1mm auto}
.is-print .scan-note{line-height:1.25;margin:0}
.is-print .sheet-explanation{grid-column:1 / -1;grid-row:2;border-top:1px solid #30485c;border-bottom:1px solid #30485c}
.is-print .sheet-artwork{grid-column:1 / -1;grid-row:3}
.is-print .excel-header tr:last-child th,.is-print .excel-header tr:last-child td{border-bottom:0}
</style>
