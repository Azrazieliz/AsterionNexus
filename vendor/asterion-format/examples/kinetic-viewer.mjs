import {runtime as R} from '../reference/runtime.mjs';
const $=id=>document.getElementById(id);
const names=['Aperture.asterion','Mechanism.astk','Motion.astk','Palette.asta'];
let env=null,receipt=null,timer=null;
function stop(){if(timer!==null)clearInterval(timer);timer=null;$('play').textContent='Play';}
function status(s){$('status').textContent=s;}
function fail(e){stop();env=null;receipt=null;for(const id of ['tick','play','export'])$(id).disabled=true;$('view').replaceChildren();$('deps').replaceChildren();$('receipt').textContent='';for(const id of ['phase','radius','area','steps'])$(id).textContent='—';status((e.code??'E_VIEW')+': '+e.message);}
function svg(tag,attrs){const el=document.createElementNS('http://www.w3.org/2000/svg',tag);for(const [k,v] of Object.entries(attrs))el.setAttribute(k,String(v));return el;}
function color(s){if(typeof s!=='string'||!/^#[0-9a-f]{6}$/i.test(s))throw Error('Invalid flat color');return s;}
function points(p){if(!Array.isArray(p)||p.length<3||p.length>64||p.some(x=>!Array.isArray(x)||x.length!==2||x.some(n=>!Number.isSafeInteger(n)||Math.abs(n)>10000)))throw Error('Invalid polygon');return p.map(x=>x.join(',')).join(' ');}
function render(t){
  if(!env)return;
  try{
    receipt=env.run('Aperture/frame',{tick:t});const f=receipt.result;
    if(f.kind!=='kinetic.aperture.frame.v1'||!Array.isArray(f.sectors)||f.sectors.length!==8)throw Error('Unsupported representation');
    const p=f.palette,children=[svg('rect',{width:320,height:320,fill:color(p.background)})];
    for(const sector of f.sectors)children.push(svg('polygon',{points:points(sector.points),fill:color(sector.color),stroke:color(p.background),'stroke-width':1.5,'stroke-linejoin':'round'}));
    children.push(svg('polygon',{points:points(f.outer),fill:'none',stroke:color(p.outline),'stroke-width':1.5}));
    children.push(svg('polygon',{points:points(f.inner),fill:color(p.opening),stroke:color(p.hub),'stroke-width':1.5}));
    $('view').replaceChildren(...children);
    $('tickValue').value=String(t);$('phase').textContent=f.phase;$('radius').textContent=f.radius;$('area').textContent=f.openingArea;$('steps').textContent=receipt.steps;$('receipt').textContent=JSON.stringify(receipt,null,2);
  }catch(e){fail(e);}
}
function mount(bytes){stop();env=R.compose('Aperture',bytes);$('tick').value=0;render(0);if(!env)return;
  $('deps').replaceChildren(...receipt.dependencies.map(d=>{const li=document.createElement('li'),b=document.createElement('strong'),c=document.createElement('code');b.textContent=d.id;c.textContent=d.hash;li.append(b,document.createElement('br'),c);return li;}));
  for(const id of ['tick','play','export'])$(id).disabled=false;status('Loaded, integrity-checked and composed four pinned packages.');
}
$('load').addEventListener('click',async()=>{try{const bytes=await Promise.all(names.map(async n=>{const res=await fetch('./kinetic/'+n);if(!res.ok)throw Error('Cannot read '+n);return new Uint8Array(await res.arrayBuffer());}));mount(bytes);}catch(e){fail(e);}});
$('files').addEventListener('change',async e=>{try{const selected=[...e.target.files];if(selected.length!==4)throw Error('Select exactly four binary packages.');mount(await Promise.all(selected.map(async f=>new Uint8Array(await f.arrayBuffer()))));}catch(e){fail(e);}});
$('tick').addEventListener('input',()=>{stop();render(Number($('tick').value));});
$('play').addEventListener('click',()=>{if(timer!==null){stop();return;}if(!env)return;$('play').textContent='Pause';timer=setInterval(()=>{const t=(Number($('tick').value)+1)%21;$('tick').value=t;render(t);},80);});
$('export').addEventListener('click',()=>{if(!receipt)return;const url=URL.createObjectURL(new Blob([JSON.stringify(receipt,null,2)],{type:'application/json'}));const a=document.createElement('a');a.href=url;a.download='aperture-frame-'+receipt.inputs.tick+'.json';a.click();setTimeout(()=>URL.revokeObjectURL(url),1000);});
