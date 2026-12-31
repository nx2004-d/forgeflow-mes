import assert from 'node:assert/strict'
import test from 'node:test'
import {nativeCandidate,extractOrderNo} from '../src/utils/scan.js'

test('native camera results require a consistent typed identity',()=>{
  assert.equal(nativeCandidate({result:'123',path:'/scan/upload?serialNo=123'}),'serialNo=123')
  assert.equal(nativeCandidate({result:'123',path:'/scan/upload?orderNo=123'}),'')
  assert.equal(nativeCandidate({result:'WO-123',path:'/scan/upload?orderNo=WO-456'}),'')
  assert.equal(nativeCandidate({result:'/scan/upload?orderNo=123'}),'orderNo=123')
  assert.equal(nativeCandidate({result:'WO-123',path:'?code=WO-123'}),'WO-123')
  assert.equal(extractOrderNo({orderNo:'WO-1',q:'?serialNo=1'},true),'')
  assert.equal(extractOrderNo({orderNo:['WO-1','WO-2']},true),'')
  assert.equal(extractOrderNo({orderNo:'WO-1',code:'WO-2'},true),'')
  assert.equal(extractOrderNo({orderNo:'WO-1',SerialNo:'1'},true),'')
  assert.equal(extractOrderNo({q:'?serialNo=1',scene:'?orderNo=WO-1'},true),'')
})
