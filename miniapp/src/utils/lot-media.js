import { API_BASE_URL } from './request'
import { clearSession, getToken, goToLogin } from './auth'
import { lotUrl } from './lot-journal'
import { actionChoices, lotContext } from '../../../web/src/lot-actions.js'

function validateStatus(token,result,body) {
  if (!token || token!==getToken()) throw new Error('登录已变化，请重新进入本单。')
  if (result.statusCode===401 || Number(body?.code)===401) {
    clearSession()
    goToLogin()
    throw Object.assign(new Error('请重新登录后核实本次照片。'),{code:401})
  }
  if (result.statusCode!==200 || (body && Number(body.code)!==200))
    throw new Error(body?.msg || '无法核实本单照片，请稍后重试。')
}
export async function loadLotImage(order,photoId) {
  const token=getToken(),base=lotUrl(order.workorderId)
  const path=photoId ? base+'/photos/'+photoId : base+'/artwork'
  if (!token || (photoId ? (!Number.isSafeInteger(photoId) || photoId<1) : path!==order.artworkUrl))
    throw new Error('当前无可核对的原图。')
  const result=await new Promise((resolve,reject)=>uni.downloadFile({
    url:API_BASE_URL+path,header:{Authorization:'Bearer '+token},timeout:60000,
    success:resolve,fail:()=>reject(new Error('原图读取失败，请检查网络。'))
  }))
  validateStatus(token,result)
  if (!result.tempFilePath) throw new Error('未能读取原图，请刷新。')
  return result.tempFilePath
}
export async function readLotImage(order,photoId) {
  uni.previewImage({urls:[await loadLotImage(order,photoId)]})
}
export async function uploadLotImage(order,target,filePath,operationId) {
  const {row,body}=lotContext(order,target)
  const token=getToken(),path=lotUrl(order.workorderId)+'/photos'
  if (!token || !actionChoices(row).includes('CHECK')) throw new Error('当前批次不可上传专检照片。')
  const res=await new Promise((resolve,reject)=>uni.uploadFile({
    url:API_BASE_URL+path,name:'file',filePath,header:{Authorization:'Bearer '+token},timeout:120000,
    formData:{...body,purpose:'INSPECT',operationId},success:resolve,
    fail:()=>reject(new Error('上传结果待核对，请重试原照片。'))
  }))
  const value=typeof res.data==='string'?JSON.parse(res.data):res.data
  validateStatus(token,res,value)
  const id=value?.data?.photoId
  if (!Number.isSafeInteger(id) || id<1 || value.data.contentUrl!==path+'/'+id)
    throw new Error('未能确认本单照片，请重试原上传。')
  return id
}
