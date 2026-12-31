import { uuidV4 } from './uuid'
// Pending originals remain local to this browser until an order is successfully saved.
// The stable UUID is kept alongside the File so reload/network retries do not duplicate uploads.
function database(){return new Promise((resolve,reject)=>{const r=indexedDB.open('forgeflow-order-artwork-staging',1);r.onupgradeneeded=()=>r.result.createObjectStore('files',{keyPath:'key'});r.onsuccess=()=>resolve(r.result);r.onerror=()=>reject(r.error)})}
async function transaction(mode, work) {
  const db = await database()
  return new Promise((resolve, reject) => {
    const tx = db.transaction('files', mode)
    let result, failure
    tx.oncomplete = () => { db.close(); resolve(result) }
    tx.onabort = () => { db.close(); reject(failure || tx.error) }
    try {
      const request = work(tx.objectStore('files'))
      if (request) request.onsuccess = () => { result = request.result }
    } catch (error) {
      failure = error
      tx.abort()
    }
  })
}

export async function stageFileBatch(user, scope, selections, replace = null) {
  const records = selections.map(({file, caption='', metadata={}}) => {
    const operationId = uuidV4()
    return {...metadata, key:`${user}:${operationId}`, user:String(user), scope:String(scope), operationId, file, caption, createdAt:Date.now()}
  })
  if (records.length) await transaction('readwrite', store => {
    if (replace) {
      if (!replace.rejected || replace.user !== String(user) || replace.scope !== String(scope) || records.length !== 1)
        throw new Error('只能替换本单上传被拒绝的图稿')
      store.delete(replace.key)
    }
    let lastRequest
    for (const record of records) lastRequest = store.put(record)
    return lastRequest
  })
  return records
}

export async function markArtworkRejected(record, message) {
  await transaction('readwrite', store => {
    const request = store.get(record.key)
    request.onsuccess = () => {
      const saved = request.result
      if (saved?.scope === record.scope && saved.user === record.user && saved.operationId === record.operationId)
        store.put({ ...saved, rejected: message })
    }
  })
}

export async function stageFile(user, scope, file, caption='', metadata={}) {
  const [record] = await stageFileBatch(user, scope, [{file,caption,metadata}])
  return record
}
export async function stagedFiles(user,scope){return (await transaction('readonly',s=>s.getAll())).filter(r=>r.user===String(user)&&r.scope===String(scope)).sort((a,b)=>(a.position??a.createdAt??0)-(b.position??b.createdAt??0))}
export async function removeStaged(record){await transaction('readwrite',s=>s.delete(record.key))}

// 操作和原图一起落盘。多个标签页不能为同一待确认请求各自生成新号。
export function pendingFileRequest(user,scope) {
  const key = String(user)+':request:'+scope
  return {
    read: () => transaction('readonly', store => store.get(key)),
    async prepare(fields, operationId=uuidV4()) {
      const record = {...fields, key, user:String(user), scope, operationId}
      await transaction('readwrite', store => store.add(record))
      return record
    },
    async clear(operationId) {
      await transaction('readwrite', store => {
        const request = store.get(key)
        request.onsuccess = () => {
          if (request.result?.operationId === operationId) store.delete(key)
        }
      })
    }
  }
}

export async function clearShippingPhotos(user) {
  if (typeof indexedDB === 'undefined') return
  await transaction('readwrite', store => {
    const cursor = store.openCursor(IDBKeyRange.bound(user+':', user+':\uffff'))
    cursor.onsuccess = () => {
      const row = cursor.result
      if (!row) return
      if (row.value.user === String(user) && row.value.scope?.startsWith('progress-image:shipping:')) row.delete()
      row.continue()
    }
  })
}
export async function reorderStaged(user,scope,keys){const records=await stagedFiles(user,scope);if(keys.length!==records.length||new Set(keys).size!==records.length||keys.some(key=>!records.some(row=>row.key===key)))throw new Error('附件已变化，请刷新预览后重新排序');for(const [position,key] of keys.entries()){const record=records.find(row=>row.key===key);record.position=position;await transaction('readwrite',store=>store.put(record))}}
export async function assignStaged(user,draft,id){for(const record of await stagedFiles(user,draft)){record.scope='order:'+id;await transaction('readwrite',s=>s.put(record))}}
