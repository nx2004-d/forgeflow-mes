import {get,post} from './request'
import {getUser,getAccess} from './auth'
import {operationJournal,resolveOrder} from './flow-core'
export * from './flow-core'
const storage={getItem:key=>uni.getStorageSync(key)||null,setItem:(key,value)=>uni.setStorageSync(key,value),removeItem:key=>uni.removeStorageSync(key)}
export const journalFor=id=>operationJournal(storage,getUser()?.userId,id)
export const sendPending=journal=>journal.send(post)
export const resolve=(orderNo,serial=false)=>resolveOrder(get,orderNo,serial)
function orderPath(code){
 return '/pages/flow/order?'+(/^serialNo=\d{1,18}$/.test(code)?code:'orderNo='+encodeURIComponent(code))
}
export function rememberOrder(orderNo){uni.setStorageSync('forgeflow-mini-return-order',orderNo)}
export function resumeOrder(){
 const key='forgeflow-mini-lot-return:'+getUser()?.userId+':order'
 const id=uni.getStorageSync(key)
 uni.removeStorageSync(key)
 const orderNo=uni.getStorageSync('forgeflow-mini-return-order')
 uni.removeStorageSync('forgeflow-mini-return-order')
 if(getAccess().canUseLots && /^[1-9]\d*$/.test(String(id)))uni.reLaunch({url:'/pages/lots/index?id='+id})
 else if(orderNo)uni.reLaunch({url:orderPath(orderNo)})
 else uni.switchTab({url:'/pages/home/index'})
}
export function openOrder(orderNo){
 uni.navigateTo({url:orderPath(orderNo)})
}
