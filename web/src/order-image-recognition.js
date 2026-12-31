import {creationFields} from './create-sheet-fields'

const dimensionFields=new Set(['sizeDescription','thicknessDescription'])
const numericValue=value=>/^[+-]?(?:\d+\.?\d*|\.\d+)$/.test(String(value).trim())
function explicitUnit(row){const unit=typeof row?.unit==='string'?row.unit.trim():'';return row?.status==='recognized'&&unit&&unit.length<=32&&!/[?？、,，;；/]|未知|不详|不明|待核对|未识别/.test(unit)?unit:null}
export function dimensionUnitWarnings(result){return (result?.review||[]).filter(row=>dimensionFields.has(row.field)&&row.status==='recognized'&&numericValue(row.value)&&!explicitUnit(row)).map(row=>(row.field==='sizeDescription'?'尺寸':'厚度')+'只识别到数值，单位不明确，未自动填入；请按原图核对。')}

export function recognitionPatch(sheet, result, dateOrigins = {}) {
  const fields=result.fields || {}, review=result.review || []
  const uncertain=new Set(review.filter(row=>row.status!=='recognized').map(row=>row.field))
  const patch={}
  for(const [field,,max] of creationFields){
    const defaultDate = ['orderDate','requestDate'].includes(field) && dateOrigins[field] === 'default'
    if((String(sheet[field]??'').trim()&&!defaultDate)||uncertain.has(field))continue
    const input=fields[field]
    if(input===null||input===undefined)continue
    let value=String(input).trim()
    if(dimensionFields.has(field)&&numericValue(value)){
      const unit=explicitUnit(review.find(row=>row.field===field))
      if(!unit)continue
      value+=' '+unit
    }
    if(!value||value.length>max)continue
    if(field==='quantity'&&!/^\d+(\.\d{1,2})?$/.test(value))continue
    if(['orderDate','requestDate'].includes(field)&&!/^\d{4}-\d{2}-\d{2}$/.test(value))continue
    patch[field]=value
  }
  return patch
}

export function boundedCrop(box, image) {
  const width=Math.max(1,Math.trunc(Number(image.width))),height=Math.max(1,Math.trunc(Number(image.height)))
  const left=Math.max(0,Math.min(width-1,Math.floor(Number(box.x)||0)))
  const top=Math.max(0,Math.min(height-1,Math.floor(Number(box.y)||0)))
  const right=Math.max(left+1,Math.min(width,Math.ceil((Number(box.x)||0)+Math.max(1,Number(box.width)||1))))
  const bottom=Math.max(top+1,Math.min(height,Math.ceil((Number(box.y)||0)+Math.max(1,Number(box.height)||1))))
  return {...box,x:left,y:top,width:right-left,height:bottom-top}
}

export function cropSelectionFingerprint(sourceSha,regions) {
  return JSON.stringify([sourceSha,...regions.filter(region=>region.selected!==false).map(({id,x,y,width,height,label})=>[id,x,y,width,height,label])])
}

export async function cropOriginalPixels(source,regions) {
  const bitmap=await createImageBitmap(source,{imageOrientation:'from-image'})
  try {
    const files=[]
    for(const [index,region] of regions.entries()){
      const box=boundedCrop(region,bitmap)
      const canvas=document.createElement('canvas');canvas.width=box.width;canvas.height=box.height
      const context=canvas.getContext('2d');if(!context)throw new Error('浏览器无法创建截图，请手动添加图稿。')
      context.drawImage(bitmap,box.x,box.y,box.width,box.height,0,0,box.width,box.height)
      const blob=await new Promise(resolve=>canvas.toBlob(resolve,'image/png'))
      if(!blob)throw new Error('截图失败，请缩小范围或手动添加图稿。')
      if(blob.size>10*1024*1024)throw new Error('有截图超过10MB，请缩小范围或分成多个图稿。')
      const clean=value=>String(value).replace(/[\\/:*?"<>|\x00-\x1f]/g,'-')
      const name=clean(source.name.replace(/\.[^.]+$/,'')).slice(0,140)+'-'+clean(region.label||'图稿').slice(0,35)+'-'+clean(region.id||String(index+1)).slice(0,16)+'.png'
      files.push({region:box,file:new File([blob],name,{type:'image/png'}),caption:region.label||'图稿'+(index+1)})
      canvas.width=1;canvas.height=1
    }
    return files
  } finally {bitmap.close()}
}
