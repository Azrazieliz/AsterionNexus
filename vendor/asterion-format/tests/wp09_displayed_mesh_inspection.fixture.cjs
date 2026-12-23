// Future standalone fixture: node --test tests/wp09_displayed_mesh_inspection.fixture.cjs
// Loads the actual Studio source with only document startup stubbed; no renderer
// or network is substituted into the pick-envelope checks.
const assert=require("node:assert/strict"), test=require("node:test");
const {readFileSync}=require("node:fs"), {resolve}=require("node:path"), vm=require("node:vm");
const studio=readFileSync(resolve(__dirname,"../asterion/web/studio.js"),"utf8");
const context=vm.createContext({
  location:{hash:"",pathname:"/"},sessionStorage:{getItem(){},setItem(){}},history:{replaceState(){}},
  document:{getElementById(){return {};},addEventListener(){}},
  fetch(){return new Promise(()=>{});}
});
vm.runInContext(studio,context);
const plain=value=>JSON.parse(JSON.stringify(value));
test("pick uses the rendered native pose and scaled pixel, not the next requested controls",()=>{
  const displayed={pin:{namespace:"owner",revision:"shown",expected:"shown",outputView:true},object:"asset",
    width:640,height:360,view:{yaw:.4,zoom:1.5,mode:"material",time:.25,animation:2,isolation:[{node:3,primitive:1}]}};
  const bounds={left:10,top:20,width:320,height:180};
  const nextControls={yaw:1.4,time:.75,mode:"topology"};
  const request=context.meshDisplayedPickRequest(displayed,bounds,170,65);
  assert.deepEqual(plain(request),{...displayed.pin,object:"asset",address:"asset",width:640,height:360,...displayed.view,x:320,y:90});
  assert.notEqual(request.time,nextControls.time);
  assert.equal(context.meshDisplayedPickRequest(displayed,bounds,330,65),null);
  const match={namespace:"owner",revision:"shown",object:"asset",viewport:[640,360],pixel:[320,90],selection:{node:3,primitive:1,triangle:8}};
  assert.deepEqual(plain(context.requireDisplayedMeshPick(match,request)),match.selection);
  for(const wrong of [{namespace:"other"},{revision:"new"},{pixel:[321,90]},{viewport:[320,180]}])
    assert.throws(()=>context.requireDisplayedMeshPick({...match,...wrong},request),/displayed frame/);
});
test("material facts preserve actual zero-valued factors and authored texture UVs",()=>{
  const facts=plain(context.meshMaterialFacts({materialState:{activeLaw:"ordinary-metallic-roughness",
    slot:0,roughness:0,metalness:null,baseTexture:{width:512,height:256,uvSet:3}}}));
  assert.deepEqual(facts,[["Active law","Ordinary metallic roughness"],["Material slot","0"],["Roughness","0"],["Base texture","512 × 256 · UV 3"]]);
  assert.deepEqual(plain(context.meshMaterialFacts({})),[]);
});
