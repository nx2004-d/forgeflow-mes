// Geometry only: transparent CSS borders reserve the original space.
// One unfilled SVG path carries every visible rule at the same pen width.
export function drawRules(){
 const ns='http://www.w3.org/2000/svg'
 for(const paper of document.querySelectorAll('.print-view .production-paper')){
  const b=paper.getBoundingClientRect(),w=b.width,h=b.height
  const box=el=>el.getBoundingClientRect(), x=v=>v-b.left,y=v=>v-b.top
  const track=box(paper.querySelector('.sheet-tracking')),notes=box(paper.querySelector('.sheet-explanation'))
  const split=x(track.left)+.5,base=y(notes.top)+.5
  let path='M .5 .5 H '+(w-.5)+' V '+(h-.5)+' H .5 Z'
  const line=(a,c,d,e)=>{path+=' M '+a+' '+c+' L '+d+' '+e}
  const rows=[...paper.querySelectorAll('.excel-header tr')]
  rows.forEach((row,i)=>{
   const r=box(row),top=i?y(r.top)-.5:.5,bottom=i===rows.length-1?base:y(r.bottom)-.5
   for(const cell of [...row.cells].slice(0,-1)){
    const edge=x(box(cell).right)-.5;line(edge,top,edge,bottom)
   }
   if(i<rows.length-1)line(.5,bottom,split,bottom)
  })
  line(split,.5,split,base)
  const serial=y(box(paper.querySelector('.serial-panel')).bottom)-.5
  line(split,serial,w-.5,serial);line(.5,base,w-.5,base)
  if(!paper.closest('.notes-only'))line(.5,y(notes.bottom)-.5,w-.5,y(notes.bottom)-.5)
  let svg=paper.querySelector('.sheet-rule-overlay')
  if(!svg){
   svg=document.createElementNS(ns,'svg');svg.classList.add('sheet-rule-overlay');svg.setAttribute('aria-hidden','true')
   Object.assign(svg.style,{position:'absolute',left:'-1px',top:'-1px',pointerEvents:'none'})
   svg.append(document.createElementNS(ns,'path'));paper.style.position='relative';paper.append(svg)
  }
  svg.setAttribute('width',w);svg.setAttribute('height',h)
  const p=svg.firstElementChild;p.setAttribute('fill','none');p.setAttribute('stroke','#30485c');p.setAttribute('stroke-width','1');p.setAttribute('d',path)
 }
}
