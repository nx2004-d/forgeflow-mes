// One draft per server-issued scope. Coordinates refer to the original artwork, never a thumbnail or an evidence crop.
export function artDraft(rule) {
  if (!rule) return undefined
  return {scope:rule.scope, ready:false, verdicts:(rule.items || []).map((_,item)=>({item,pass:null}))}
}

export function artPoint(box,x,y) {
  if (!box || ![box.left,box.top,box.width,box.height,x,y].every(Number.isFinite) || box.width<=0 || box.height<=0) return null
  const u=(x-box.left)/box.width, v=(y-box.top)/box.height
  if (u<0 || v<0 || u>1 || v>1) return null
  return {x:Math.round(u*10000),y:Math.round(v*10000)}
}

export function artIssue(rule,draft,rejected) {
  if (!rule) return draft ? '图稿检查要求已变化，请重新进入当前批次。' : ''
  if (rule.issue) return rule.issue
  if (!draft || !rule.scope || draft.scope!==rule.scope || !rule.items?.length || draft.verdicts?.length!==rule.items.length)
    return '图稿版本或批次已变化，请刷新后核对。'
  if (!draft.ready) return '请等当前图稿加载完成，打不开时请重试。'
  let failed=false
  for (const [i,item] of rule.items.entries()) {
    const answer=draft.verdicts[i]
    if (answer?.item!==i || typeof answer.pass!=='boolean') return '请核对「'+item.name+'」并选择合格或不良。'
    if (!answer.pass) {
      failed=true
      if (![answer.x,answer.y].every(n=>Number.isInteger(n) && n>=0 && n<=10000))
        return '请在图稿上点选「'+item.name+'」的不良位置。'
      if (answer.note && (typeof answer.note!=='string' || answer.note.length>120)) return '标注说明不能超过 120 字。'
    }
  }
  if (failed !== (Number(rejected)>0)) return failed ? '已标记不良，请登记实际不良件数。' : '已填写不良件数，请逐项标记问题位置。'
  return ''
}

export function artBody(draft) {
  return {scope:draft.scope,verdicts:draft.verdicts.map(({item,pass,x,y,note})=>
    pass ? {item,pass} : {item,pass,x,y,note:note?.trim() || ''})}
}

export function artVersion(rule) {
  return rule.phase==='LEGACY' ? '原稿 #'+rule.artworkId : (rule.phase==='SAMPLE'?'样品第 '+rule.sampleRound+' 轮':'大货')+' · 第 '+rule.revision+' 版'
}

export function ruleProblem(items) {
  if (!items.length || items.length>20) return '请设置 1 至 20 个检查项。'
  const names=new Set()
  for (const [i,item] of items.entries()) {
    const name=item.name.trim()
    if (!name || !item.standard.trim()) return '请补齐第 '+(i+1)+' 项的名称和检查标准。'
    if (names.has(name)) return '「'+name+'」已存在，请合并重复的检查项。'
    names.add(name)
  }
  return ''
}
