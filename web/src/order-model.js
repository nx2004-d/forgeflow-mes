// Source: the approved 30-column export and the A:T merged production header.
export const sheetFields = [
  ['designNo','单号（图号）',128],['quantity','数量',18],['clientCode','客户',64],['orderDate','下单日期',10],['requestDate','交期',10],
  ['productName','产品',255],['businessOrderType','类型',32],['processRequirements','工艺',500],['backRequirements','背面',500],
  ['polishingRequirements','抛光',500],['platingRequirements','电镀要求',500],['accessoryRequirements','配件',500],['packagingRequirements','包装',500],
  ['sizeDescription','尺寸',255],['materialDescription','材料',255],['thicknessDescription','厚度',255],['productionInstructions','说明',10000],
  ['clientName','客户名称',255],['deliveryNote','交期补充说明',128]
]
export const infoFields = [['purchaseOrderNo','PO#',128],['remark','内部备注（不打印）',500]]
export const financeFields = [['unitPrice','单价'],['moldFee','模费'],['sampleAmount','打样'],['freight','运费'],['amount','金额'],['amountWithSampleFreight','含样运金额'],['paidAmount','已付金额'],['paymentReference','付款交易号'],['currencyCode','币种'],['financeNote','财务补充说明']]
export const headerRows = [
  [['单号','designNo',1,7],['数量','quantity',1,2],['客户','clientCode',1,2],['下单','orderDate',1,2],['交期','requestDate',1,2]],
  [['产品','productName',1,3],['类型','businessOrderType',1,3],['工艺','processRequirements',1,5],['背面','backRequirements',1,5]],
  [['抛光','polishingRequirements',1,3],['电镀','platingRequirements',1,3],['配件','accessoryRequirements',1,5],['包装','packagingRequirements',1,5]],
  [['尺寸','sizeDescription',1,2],['材料','materialDescription',1,2],['厚度','thicknessDescription',1,3],['首检',null,1,3],['电镀',null,1,2],['审单',null,1,2]]
]
export const columnRatios = [31,42,42,42,42,42,42,42,31,40,49,31,28,28,31,35,35,31,35,35]
export const businessColumns = [['businessOrderType','类型'],['productName','产品'],['packagingRequirements','包装'],['processRequirements','工艺'],['orderDate','下单日期'],['requestDate','交期'],['clientCode','客户'],['purchaseOrderNo','PO#'],['designNo','图号'],['quantity','数量'],['artworkCount','图稿'],['remark','备注'],...financeFields.slice(0,8).map(([k,l])=>['finance.'+k,l]),['polishingRequirements','抛光'],['platingRequirements','电镀'],['accessoryRequirements','配件'],['backRequirements','背面'],['sizeDescription','尺寸'],['materialDescription','材料'],['thicknessDescription','厚度']]
export function emptySheet(){ return Object.fromEntries(sheetFields.map(([key])=>[key,key==='productName'?'':null])) }
export function displayedDate(value){ return value ? value.slice(0,4)+'\n'+value.slice(5,10) : '' }
export function validateSheet(sheet){
  if(!sheet.productName?.trim()) return '请填写产品名称'
  for(const key of ['orderDate','requestDate']) if(sheet[key] && !/^\d{4}-\d{2}-\d{2}$/.test(sheet[key])) return '日期请使用 YYYY-MM-DD 格式'
  if(sheet.quantity && !/^\d+(\.\d{1,2})?$/.test(String(sheet.quantity))) return '数量请填写非负数，最多两位小数'
  return ''
}
export function changedFields(before,after,definitions){ return Object.fromEntries(definitions.filter(([key])=> (before[key]??null)!==(after[key]??null)).map(([key])=>[key,after[key]===''?null:after[key]])) }
