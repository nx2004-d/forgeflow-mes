// Original production sheet fields. Existing order details may retain additional fields.
export const creationFields = [
  ['designNo','图号',128,'填写设计图编号'],['quantity','数量',18,'例如：1000'],['clientCode','客户',64,'填写客户'],['orderDate','下单',10,'YYYY-MM-DD'],['requestDate','交期',10,'YYYY-MM-DD'],
  ['productName','产品',255,'例如：金属徽章'],['businessOrderType','类型',32,'例如：新订'],['processRequirements','工艺',500],['backRequirements','背面',500],
  ['polishingRequirements','抛光',500],['platingRequirements','电镀',500],['accessoryRequirements','配件',500],['packagingRequirements','包装',500],
  ['sizeDescription','尺寸',255],['materialDescription','材料',255],['thicknessDescription','厚度',255],['productionInstructions','说明',10000]
]
export function creationSheet(sheet){return Object.fromEntries(creationFields.map(([key])=>[key,sheet[key]??null]))}
export function legacyDraftExtras(sheet,pendingSheet){
 const pick = source => Object.fromEntries(['clientName','deliveryNote'].filter(k=>source?.[k]!==null&&source?.[k]!==undefined&&source?.[k]!=='').map(k=>[k,source[k]]))
 const draft=pick(sheet),pending=pick(pendingSheet)
 return Object.keys(draft).length||Object.keys(pending).length?{draft,pending}:null
}
