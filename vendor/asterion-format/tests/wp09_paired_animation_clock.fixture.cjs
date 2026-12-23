// Source-only regression for the actual Studio timeline. No media or native
// producer is simulated; runtime decoding still needs a retained E04 pair.
const assert=require("node:assert/strict"),test=require("node:test");
const {readFileSync}=require("node:fs"),{resolve}=require("node:path"),vm=require("node:vm");
const studio=readFileSync(resolve(__dirname,"../asterion/web/studio.js"),"utf8");
const ctx=vm.createContext({
  location:{hash:"",pathname:"/"},sessionStorage:{getItem(){},setItem(){}},history:{replaceState(){}},
  document:{getElementById(){return {};},addEventListener(){}},
  fetch(){return new Promise(()=>{});}
});
vm.runInContext(studio,ctx);
test("motion inspection rejects another frame, another track and outside-image overlays",()=>{
  const data={schema:"asterion.native-motion-overlay/1",frame:3,track:2,trackCount:4,
    strokes:[[0,0.2,0.3,0.6,0.7],[1,0.3,0.8,0.3,0.8]],notes:["actual contact"]};
  assert.equal(ctx.checkedMotionStudy(data,3,2),data);
  const bound={...data,dependencies:["Style observed on this posed frame · style @ revision"]};
  assert.equal(ctx.checkedMotionStudy(bound,3,2),bound);
  for(const changed of [{frame:2},{track:1},{trackCount:2},{strokes:[[1,0,1.1,0,0]]},{strokes:[[4,0,0,0,0]]},
      {dependencies:[{}]},{dependencies:Array(7).fill("a")},{dependencies:["a".repeat(401)]}])
    assert.throws(()=>ctx.checkedMotionStudy({...data,...changed},3,2));
});
test("two and three frame sources step forward and back on the union of real cuts",()=>{
  const counts=[2,3],rows=[[0n,0,0],[2n,0,1],[3n,1,1],[4n,1,2]];
  for(const [i,[at,a,b]] of rows.entries()){
    const cut=ctx.inspectedCut(counts,at);
    assert.deepEqual(Array.from(cut.indices),[a,b]);
    assert.equal(cut.previous,rows[Math.max(i-1,0)][0]);
    assert.equal(cut.next,rows[i+1]?.[0]??6n);
  }
  assert.throws(()=>ctx.inspectedCut(counts,6n));
  assert.equal(ctx.inspectedCut([3,3],0n).next,3n);
});
test("non-reduced planar clocks align with spatial clocks; a rounded alias cannot align",()=>{
  const planar={frame:1,frameCount:2,clock:{start:["3","6"],end:["6","6"],duration:["6","6"]}};
  const spatial={frame:1,frameCount:2,sourceTime:["1","2"],sourceDuration:["1","1"],
    mechanicalStart:["1","2"],mechanicalEnd:["3","4"],mechanicalInterval:1};
  const a=ctx.inspectedClock(planar,false),b=ctx.inspectedClock(spatial,true);
  assert.equal(ctx.compareTime(a.duration,b.duration),0n);
  const alias=["9007199254740993","9007199254740992"];
  assert.equal(Number(alias[0])/Number(alias[1]),1);
  assert.notEqual(ctx.compareTime(a.duration,ctx.inspectedTime(alias)),0n);
  assert.throws(()=>ctx.inspectedClock({...spatial,sourceDuration:alias},true));
  assert.throws(()=>ctx.inspectedClock({...spatial,mechanicalEnd:["1","2"]},true));
  assert.throws(()=>ctx.inspectedClock({...planar,clock:{...planar.clock,end:alias}},false));
  assert.throws(()=>ctx.inspectedTime(["1","0"]));
});
test("cold correction review admits only a reopened immutable source",()=>{
  const pin={namespace:"owner",revision:"revision"};
  const sourceTask={task:"before",stage:4,checkpoint:"exact"};
  const receipt={sourceTask,source:"original",construction:"original-program"};
  const output={...pin,object:receipt.source};
  const taskCheckpoint={...sourceTask,newExecution:false,recoveredActualBytes:true};
  const restored={...pin,outputs:[output],construction:receipt.construction,taskCheckpoint};
  ctx.verifyReopenedAnimationSource(receipt,restored,pin);
  for(const changed of [{revision:"other"},{construction:"changed"},{outputs:[output,output]},
    {outputs:[{...output,outputView:true}]},{taskCheckpoint:{...taskCheckpoint,stage:5}},
    {taskCheckpoint:{...taskCheckpoint,checkpoint:"other"}},{taskCheckpoint:{...taskCheckpoint,newExecution:true}}])
    assert.throws(()=>ctx.verifyReopenedAnimationSource(receipt,{...restored,...changed},pin));
});
