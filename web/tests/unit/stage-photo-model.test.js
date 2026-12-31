import {describe,it,expect} from 'vitest'
import {stagePhotoContentPath,latestStagePhoto} from '../../src/stage-photo-model'

describe('stage photos remain bound to their order and rework attempt',()=>{
 it('selects only the latest picture from this exact stage and attempt',()=>{
  const stage={stageId:12,attemptNo:2}
  const current={stageId:12,attemptNo:2,photoId:8,createdAt:'2026-11-18 12:10:00'}
  expect(latestStagePhoto(stage,[{...current,attemptNo:1,createdAt:'2026-11-18 13:00:00'},{...current,stageId:13,createdAt:'2026-11-18 13:10:00'},{...current,photoId:7},current])).toEqual(current)
  expect(latestStagePhoto(stage,[{...current,attemptNo:1}])).toBeNull()
 })
 it('accepts authenticated stage evidence and this order private photo paths only',()=>{
  expect(stagePhotoContentPath(42,{contentUrl:'/mes/batch-progress/evidence/8/content'})).toBe('/mes/batch-progress/evidence/8/content')
  expect(stagePhotoContentPath(42,{contentUrl:'/mes/orders/42/stage-photos/9/content'})).toBe('/mes/orders/42/stage-photos/9/content')
  for(const contentUrl of ['/mes/orders/43/stage-photos/9/content','https://example.test/photo.jpg','/uploads/raw.jpg','/mes/orders/42/stage-photos/9/content?download=1','/mes/orders/42/stage-photos/../private'])expect(()=>stagePhotoContentPath(42,{contentUrl})).toThrow()
 })
})
