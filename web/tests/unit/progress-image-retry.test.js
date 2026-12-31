import { describe, expect, it } from 'vitest'
import { progressImageJournal } from '../../src/progress-image-journal'

describe('pending photo requests retain their exact payload', () => {
  function storage() {
    let rows = [], sequence = 0
    return {
      stagedFiles: async (user,scope) => rows.filter(row=>row.user===user&&row.scope===scope),
      stageFile: async (user,scope,file,caption='',metadata={}) => { const row={...metadata,user,scope,file,operationId:'operation-'+(++sequence)};rows.push(row);return row },
      removeStaged: async row => {rows=rows.filter(saved=>saved!==row)}
    }
  }
  it('restores an identical file and operation after reopening the journal', async () => {
    const saved=storage(), first=progressImageJournal(7,'order:42',saved)
    const original=await first.prepare(new File(['original pixels'],'mould.jpg',{type:'image/jpeg'}))
    const reopened=progressImageJournal(7,'order:42',saved)
    const retry=await reopened.prepare(new File(['original pixels'],'mould.jpg',{type:'image/jpeg'}))
    expect(retry.operationId).toBe(original.operationId)
    expect(retry.file).toBe(original.file)
    await expect(reopened.prepare(new File(['changed pixels'],'mould.jpg',{type:'image/jpeg'}))).rejects.toThrow('尚未确认')
    await expect(reopened.prepare(new File(['original pixels'],'renamed.jpg',{type:'image/jpeg'}))).rejects.toThrow('尚未确认')
    expect((await reopened.read()).operationId).toBe(original.operationId)
  })
  it('creates a fresh operation only after the prior outcome was confirmed and cleared', async () => {
    const saved=storage(), journal=progressImageJournal(7,'global',saved)
    const first=await journal.prepare(new File(['first'],'photo.png',{type:'image/png'}))
    await journal.clear(first)
    const next=await journal.prepare(new File(['second'],'photo.png',{type:'image/png'}))
    expect(next.operationId).not.toBe(first.operationId)
    expect(next.scope).toBe('progress-image:global')
  })
  it('keeps the unknown original and its exact bytes when a replacement is selected and reloaded', async () => {
    const saved=storage(), first=progressImageJournal(7,'global',saved)
    const original=await first.prepare(new File(['wrong photo'],'original.png',{type:'image/png'}))
    await first.markSubmitted(original)
    const replacement=await first.replace(new File(['correct photo'],'replacement.png',{type:'image/png'}),original)
    expect(replacement.operationId).not.toBe(original.operationId)
    expect(replacement.localOnly).toBe(true)
    const reopened=progressImageJournal(7,'global',saved), history=await reopened.history()
    expect((await reopened.read()).operationId).toBe(replacement.operationId)
    expect(history).toHaveLength(2)
    expect(history[0].operationId).toBe(original.operationId)
    expect(await history[0].file.text()).toBe('wrong photo')
    expect(history[0].state).toBe('UNKNOWN')
    expect(history[1].state).toBe('LOCAL_ONLY')
  })
  it('does not reactivate an older unknown request after the replacement result is confirmed', async () => {
    const saved=storage(), journal=progressImageJournal(7,'global',saved)
    const original=await journal.prepare(new File(['old'],'old.png',{type:'image/png'}))
    const replacement=await journal.replace(new File(['new'],'new.png',{type:'image/png'}),original)
    const receipt={progressApplied:false,progressApplyReason:'仅识别，未报工'}
    await journal.confirm(replacement,receipt)
    expect(await journal.read()).toBeNull()
    expect((await journal.history()).map(row=>row.state)).toEqual(['UNKNOWN','CONFIRMED'])
    expect((await journal.history())[1].outcome).toEqual(receipt)
    await journal.confirm(replacement,receipt)
    expect((await journal.history())).toHaveLength(2)
  })
  it('rejects a replacement if another replacement already became current',async()=>{
    const saved=storage(), journal=progressImageJournal(7,'global',saved)
    const original=await journal.prepare(new File(['old'],'old.png',{type:'image/png'}))
    await journal.replace(new File(['new'],'new.png',{type:'image/png'}),original)
    await expect(journal.replace(new File(['third'],'third.png',{type:'image/png'}),original)).rejects.toThrow('记录已变化')
    expect(await journal.history()).toHaveLength(2)
  })
})
