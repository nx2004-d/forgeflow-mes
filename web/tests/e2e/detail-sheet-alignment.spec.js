import {test,expect} from '@playwright/test'
import {backend,login} from './fixtures'
test('screen fields have aligned labels and equal control heights',async({page})=>{
 await backend(page);await login(page,'/orders/100?tab=sheet')
 const table=page.locator('.excel-header');await expect(table).toBeVisible()
 for(const width of [1600,1280,768,390]){
  await page.setViewportSize({width,height:900})
  const result=await table.evaluate(el=>{
   const controls=[...el.querySelectorAll('td > input, td > textarea, td > .sheet-date-editor')]
   const xs=[...el.rows].map(r=>r.cells[0].getBoundingClientRect().left)
   return {heights:[...new Set(controls.map(c=>c.getBoundingClientRect().height))],offset:Math.max(...xs)-Math.min(...xs),
    plain:[...el.querySelectorAll('th')].every(c=>getComputedStyle(c).backgroundColor==='rgba(0, 0, 0, 0)'),overflow:el.scrollWidth-el.clientWidth}
  })
  expect(result).toEqual({heights:[34],offset:0,plain:true,overflow:0})
  if(width===1600){
   const positions=await table.locator('tr:last-child th').evaluateAll(nodes=>nodes.map(n=>{
    const r=n.getBoundingClientRect();return {x:r.left,y:r.top+r.height/2}
   }))
   expect(positions).toHaveLength(6)
   expect(Math.max(...positions.map(p=>p.y))-Math.min(...positions.map(p=>p.y))).toBeLessThan(2)
   expect(positions.every((p,i)=>!i||p.x>positions[i-1].x)).toBe(true)
  }
 }
})
