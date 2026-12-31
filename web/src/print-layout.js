// Only the saved production sheet enters this print model. Never include orderInfo or finance.
const capacity = { designNo:48, productName:22, businessOrderType:22, clientCode:16, processRequirements:34, backRequirements:34, polishingRequirements:22, platingRequirements:22, accessoryRequirements:34, packagingRequirements:34, sizeDescription:14, materialDescription:14, thicknessDescription:22 }
const titles = { designNo:'单号（图号）', productName:'产品', businessOrderType:'类型', clientCode:'客户', processRequirements:'工艺', backRequirements:'背面', polishingRequirements:'抛光', platingRequirements:'电镀要求', accessoryRequirements:'配件', packagingRequirements:'包装', sizeDescription:'尺寸', materialDescription:'材料', thicknessDescription:'厚度' }
const width = text => Array.from(String(text || '')).reduce((sum,c) => sum + (c.charCodeAt(0)<128 ? 0.55 : 1), 0)
function lines(text, max=34) {
  const out=[]
  let line='', used=0
  for (const c of Array.from(text || '')) {
    if (c==='\n') { out.push(line); line=''; used=0; continue }
    const w=c.charCodeAt(0)<128 ? 0.55 : 1
    if (used+w>max && line) { out.push(line); line=''; used=0 }
    line+=c; used+=w
  }
  out.push(line)
  return out
}
export function printPages(order, images) {
  const model={...order.productionSheet}, supplement=[]
  for (const [key,max] of Object.entries(capacity)) {
    if (width(model[key])>max || String(model[key] || '').split('\n').length>3) {
      supplement.push(`【${titles[key]}】\n${model[key]}`)
      model[key]='见续页'
    }
  }
  const original=model.productionInstructions || ''
  const longInstructions=lines(original).length>3
  if (longInstructions) supplement.push('【完整生产说明】\n'+original)
  const printableImages=images.map((image,index) => {
    if (lines(image.caption || '').length<=2) return image
    supplement.push(`【图稿 ${index+1} 说明】\n${image.caption}`)
    return {...image, caption:`图稿 ${index+1}：完整说明见字段／说明续页。`}
  })
  const pages=[], noteLines=lines(supplement.join('\n\n'))
  if (supplement.length) {
    for (let i=0; i<noteLines.length; i+=26) {
      pages.push({model:{...model,productionInstructions:noteLines.slice(i,i+26).join('\n')}, images:[], notesOnly:true})
    }
  }
  model.productionInstructions=(longInstructions ? '完整生产说明见前面的说明续页。' : original)+(supplement.length ? '\n长字段的完整内容见同流水号字段／说明续页。' : '')
  // The print view measures the decoded figures before splitting this candidate page.
  pages.push({model:{...model},images:printableImages,notesOnly:false})
  return pages
}

export function packArtworkRows(images, heights, capacity, gap) {
  const groups=[];let group=[],used=0
  for(let i=0;i<images.length;i+=2){
    const h=Math.max(...heights.slice(i,i+2))
    if(group.length && used+gap+h>capacity){groups.push(group);group=[];used=0}
    used+=(group.length?gap:0)+h;group.push(...images.slice(i,i+2))
  }
  if(group.length)groups.push(group)
  return groups
}
