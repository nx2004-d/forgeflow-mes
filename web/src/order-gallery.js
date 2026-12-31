import { api } from './api'
import { downloadOriginalImage } from './image-preview'

export function orderGallerySource(row, canDownload) {
  const orderId = row.workorderId ?? row.orderId ?? row.id
  const key = row.galleryKey ?? orderId
  const serial = row.rootSerialNo || row.serialNo || row.orderNo || row.workorderCode || ''
  const label = row.galleryLabel || [serial, row.batchCode, row.rootSerialNo && String(row.serialNo) !== String(row.rootSerialNo) ? `操作流水 ${row.serialNo}` : ''].filter(Boolean).join(' · ')
  const base = '/mes/orders/' + orderId + '/artworks'
  return {
    key, orderId, title: label ? `${label} · 订单图稿` : '订单图稿',
    async loadList() { return (await api(base)).data },
    loadImage(item, thumbnail, signal) {
      return api(`${base}/${item.artworkId}/content`, { query: thumbnail ? {thumbnail:true} : undefined, responseType:'blob', timeoutMs:60000, signal })
    },
    downloadImage: canDownload ? item => downloadOriginalImage(`${base}/${item.artworkId}/content`, {
      query:{download:true}, filename:item.originalName || '订单图稿'
    }) : undefined
  }
}

export function orderGalleryGroup(rows, key, fallback, canDownload) {
  const sources = new Map()
  for (const row of rows || []) {
    const orderId = row.workorderId ?? row.orderId ?? row.id
    const rowKey = row.galleryKey ?? orderId
    if (orderId == null || row.artworkCount === 0 && String(rowKey) !== String(key)) continue
    if (!sources.has(String(rowKey))) sources.set(String(rowKey), orderGallerySource(row, canDownload))
  }
  if (!sources.has(String(key))) sources.set(String(key), fallback)
  return { sources:[...sources.values()], index:[...sources.keys()].indexOf(String(key)) }
}

export function workshopGalleryRow(row) {
  const galleryKey = [row.kind,row.orderId,row.stageId,row.refId,row.handoffLineId].join(':')
  const galleryLabel = [row.rootSerialNo || row.serialNo || row.orderNo,
    row.rootSerialNo && row.serialNo != null && String(row.rootSerialNo) !== String(row.serialNo) ? `操作流水 ${row.serialNo}` : '',
    row.batchCode || row.sourceBatch || row.batchKey, row.stageName,
    row.handoffLineId ? `交接 H-${row.handoffLineId}` : row.refId ? `记录 #${row.refId}` : ''].filter(Boolean).join(' · ')
  return {...row,galleryKey,galleryLabel}
}

export function focusGalleryRow(host, key) {
  if (!host) return
  const scope = host.closest('.quality-group,.ops-list,.task-orders,.printing-list,.queue-list,.ws-list,.el-table,.order-line-list,.rw-list,.rework-page,.plm-list,.incoming .inbox,.mh-grid') || host.closest('main') || host.closest('.management-page') || document
  const target = host.dataset.galleryOrder === String(key) && host.getClientRects().length ? host : [...scope.querySelectorAll('[data-gallery-order]')].find(el => el.dataset.galleryOrder === String(key) && el.getClientRects().length)
  if (!target) return
  const row = target.closest('article,li,tr,.ws-item,.rt-entry,.case-line,.mh-task,.ops-mobile') || target
  scope.querySelectorAll('[data-gallery-selected]').forEach(el => el.removeAttribute('data-gallery-selected'))
  row.setAttribute('data-gallery-selected','true')
  row.scrollIntoView({block:'nearest',behavior:'smooth'})
  target.querySelector('button')?.focus({preventScroll:true})
}

export function indexedGallerySource(key, serial, path, count, canDownload = true) {
  const query = (item, thumbnail) => ({full:!thumbnail, index:item.id > 1 ? item.id : undefined})
  return {
    key, title:`${serial || ''} · 订单图稿`,
    loadList: async () => {
      const total = count == null ? (await api(path+'/count')).data : Number(count)
      return Array.from({length:Math.max(0, total || 0)}, (_, i) => ({id:i+1}))
    },
    loadImage: (item, thumbnail, signal) => api(path,{query:query(item,thumbnail), responseType:'blob', timeoutMs:60000, signal}),
    downloadImage: canDownload ? item => downloadOriginalImage(path,{query:query(item,false),filename:`${serial}-${item.id}`}) : undefined
  }
}

export function scopedGallerySource(key, serial, path, canDownload = true) {
  return {
    key, title:`${serial || ''} · 订单图稿`,
    loadList:async()=> (await api(path+'s')).data,
    loadImage:(item,thumbnail,signal)=>api(path,{query:{artworkId:item.artworkId,full:!thumbnail},responseType:'blob',timeoutMs:60000,signal}),
    downloadImage:canDownload ? item=>downloadOriginalImage(path,{query:{artworkId:item.artworkId,full:true},filename:item.originalName||`${serial}-图稿`}) : undefined
  }
}
