import { describe,it,expect } from 'vitest'
import { idSet, menuIndex, checkState, toggleMenu, visibleMenuRows } from '../../src/role-menu-selection'
const tree=[{id:1,label:'父级',children:[{id:2,label:'子级A'},{id:3,label:'子级B'}]},{id:4,label:'旧父项',children:[{id:5,label:'未授权'}]}]
const index=menuIndex(tree)
describe('raw permissions',()=>{
  it('preserves parent-only and retired grants while applying linked changes',()=>{
    const raw=idSet([2,4,99])
    const next=toggleMenu(index,raw,3,true,true)
    expect([...next].sort()).toEqual(['1','2','3','4','99'])
    expect(checkState(index,next,1,true)).toEqual({checked:true,mixed:false})
    expect([...toggleMenu(index,next,2,false,true)].sort()).toEqual(['1','3','4','99'])
  })
  it('strict mode changes the node only and visibility never changes selection',()=>{
    const raw=idSet([4,99])
    const next=toggleMenu(index,raw,2,true,false)
    expect([...next]).toEqual(['4','99','2'])
    expect(visibleMenuRows(tree,index,next,new Set(),'子级B',false).map(n=>n.id)).toEqual(['1','3'])
    expect(visibleMenuRows(tree,index,next,new Set(),'',true).map(n=>n.id)).toEqual(['1','2','4'])
    expect([...next]).toEqual(['4','99','2'])
  })
})
