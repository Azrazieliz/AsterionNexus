// Independently versioned fixture construction. No external dependencies.
export function kineticPackages(R){
  const lit=value=>({op:"lit",value}),input=name=>({op:"input",name}),read=(target,...path)=>({op:"read",target,path});
  const binary=(op,a,b)=>({op,args:[a,b]}),add=(a,b)=>binary("add",a,b),sub=(a,b)=>binary("sub",a,b),mul=(a,b)=>binary("mul",a,b),lt=(a,b)=>binary("lt",a,b),not=a=>({op:"not",args:[a]}),and=(a,b)=>binary("and",a,b),eq=(a,b)=>binary("eq",a,b);
  const rec=items=>({op:"record",items}),array=items=>({op:"array",items}),call=(target,inputs)=>({op:"call",target,inputs}),field=(value,...path)=>({op:"field",value,path});
  const data=(id,value,refs=[])=>({id,type:"core:data",value,refs});
  const operator=(id,inputs,output,body,requires=[],ensures=[],refs=[])=>({id,type:"core:operator",value:{inputs,output,body,requires,ensures},refs});
  const ref=(target,type="core:data",relation="uses")=>({target,type,relation});
  const make=(id,profile,objects,more={})=>R.pack({id,profile,objects,...more});
  const mechanism=make("Mechanism","knowledge",[data("geometry",{center:[160,160],outerRadius:130,outerDiagonal:92,minRadius:20,minDiagonal:14,radialStep:4,diagonalStep:3,peakPhase:10,period:20})],{metadata:{title:"Kinetic aperture geometry",description:"Integer planar geometry; octagonal opening and sector geometry."}});
  const motion=make("Motion","knowledge",[operator("phase",{tick:"int",peak:"int"},"int",{op:"if",cond:lt(input("tick"),input("peak")),then:input("tick"),else:sub(mul(lit(2),input("peak")),input("tick"))},[not(lt(input("tick"),lit(0))),lt(lit(0),input("peak")),not(lt(mul(lit(2),input("peak")),input("tick")))],[not(lt(input("result"),lit(0))),not(lt(input("peak"),input("result")))])],{metadata:{title:"Deterministic triangular motion"}});
  const palette=make("Palette","asset",[data("surface",{background:"#101823",outline:"#a5c5d5",opening:"#0b1119",hub:"#d0e0e7",colors:["#42677c","#5b8796","#7aabb1","#aacac6","#789f9e","#4f798a","#34566f","#2a435a"]})],{metadata:{title:"Eight-sector material/color representation",role:"Illustrative flat colors, not artistic theory"}});
  const g=k=>read("Mechanism/geometry",k),cx=read("Mechanism/geometry","center",0),cy=read("Mechanism/geometry","center",1);
  // vertices clockwise, axis/diagonal distances determined by separate imported geometry.
  const vertices=(r,d)=>[[r,lit(0)],[d,d],[lit(0),r],[sub(lit(0),d),d],[sub(lit(0),r),lit(0)],[sub(lit(0),d),sub(lit(0),d)],[lit(0),sub(lit(0),r)],[d,sub(lit(0),d)]].map(([x,y])=>array([add(cx,x),add(cy,y)]));
  const innerR=add(g("minRadius"),mul(input("phase"),g("radialStep"))),innerD=add(g("minDiagonal"),mul(input("phase"),g("diagonalStep")));
  const outer=vertices(g("outerRadius"),g("outerDiagonal")),inner=vertices(innerR,innerD);
  // Eight sector polygons tile the annulus. Exact opening area is 4*r*d (twice-area = 8*r*d).
  const blades=Array.from({length:8},(_,i)=>rec({id:lit(i),points:array([outer[i],outer[(i+1)%8],inner[(i+1)%8],inner[i]]),color:read("Palette/surface","colors",i)}));
  const construct=operator("construct",{phase:"int",tick:"int"},"json",rec({kind:lit("kinetic.aperture.frame.v1"),tick:input("tick"),phase:input("phase"),center:array([cx,cy]),radius:innerR,diagonal:innerD,openingArea:mul(lit(4),mul(innerR,innerD)),inner:array(inner),outer:array(outer),sectors:array(blades),palette:read("Palette/surface") /* overwritten below */}),[],[]);
  construct.value.body.items.palette=read("Palette/surface");
  // A read with no path selects the whole value. Geometry assertions depend on the imported profile.
  construct.value.requires=[not(lt(input("phase"),lit(0))),not(lt(g("peakPhase"),input("phase"))),lt(lit(0),innerD),lt(innerD,innerR),lt(innerR,mul(lit(2),innerD)),lt(innerR,g("outerRadius")),lt(innerD,g("outerDiagonal"))];
  construct.value.ensures=[eq(field(input("result"),"openingArea"),mul(lit(4),mul(field(input("result"),"radius"),field(input("result"),"diagonal"))))];
  construct.refs=[ref("Mechanism/geometry"),ref("Palette/surface")];
  const frame=operator("frame",{tick:"int"},"json",call("Aperture/construct",{phase:call("Motion/phase",{tick:input("tick"),peak:g("peakPhase")}),tick:input("tick")}),[],[eq(field(input("result"),"tick"),input("tick"))],[ref("Motion/phase","core:operator"),ref("Mechanism/geometry"),ref("Aperture/construct","core:operator")]);
  const dependency=(id,bytes)=>({id,hash:R.sha256(bytes)});
  const root=make("Aperture","intelligence",[frame,construct,{id:"view",type:"core:representation",value:{profile:"example:kinetic-aperture-svg",entrypoint:"Aperture/frame",input:{tick:{minimum:0,maximum:20,step:1}},projection:"sector polygons, explicit aperture boundary and motion-dependent radius"},refs:[ref("Aperture/frame","core:operator","represents")]}],{dependencies:[dependency("Mechanism",mechanism),dependency("Motion",motion),dependency("Palette",palette)],entrypoints:["frame"],metadata:{title:"Kinetic aperture",description:"Reference cross-file computation with interactive 2D motion; not a full Asterion graphics profile."}});
  return {"Aperture.asterion":root,"Mechanism.astk":mechanism,"Motion.astk":motion,"Palette.asta":palette};
}
export function kineticTests(R,files){
  const results=[];const a=(ok,m)=>{if(!ok)throw Error(m);};
  function test(name,f){try{f();results.push({name,passed:true});}catch(e){results.push({name,passed:false,detail:String(e),code:e.code});}}
  const xs=Object.values(files),env=R.compose("Aperture",xs);
  const run=t=>env.run("Aperture/frame",{tick:t});
  const frames=Array.from({length:21},(_,t)=>run(t).result);
  const area2=p=>Math.abs(p.reduce((s,v,i)=>{const w=p[(i+1)%p.length];return s+v[0]*w[1]-v[1]*w[0];},0));
  test("All 21 ticks execute with typed checked state",()=>a(frames.length===21&&frames.every((f,t)=>f.tick===t&&f.sectors.length===8),"frame count"));
  test("Opening grows then closes",()=>a(frames[0].radius===20&&frames[10].radius===60&&frames[20].radius===20,"endpoint"));
  test("Exact polygon area matches declared area",()=>a(frames.every(f=>area2(f.inner)===2*f.openingArea),"area mismatch"));
  test("Sector polygons tile outer annulus by exact shoelace area",()=>a(frames.every(f=>f.sectors.reduce((sum,b)=>sum+area2(b.points),0)===area2(f.outer)-area2(f.inner)),"annulus mismatch"));
  test("Phase symmetry is exact",()=>a(frames.every((f,t)=>R.canonical(f.inner)===R.canonical(frames[20-t].inner)),"symmetry"));
  test("Invalid tick rejected",()=>{let e;try{run(21);}catch(x){e=x;}a(e?.code==="E_CONSTRAINT","out of range accepted");});
  test("All four actual packages are required",()=>{let e;try{R.compose("Aperture",xs.slice(0,-1));}catch(x){e=x;}a(e?.code==="E_DEP","missing dependency accepted");});
  test("Package source hashes remain fixed",()=>{const before=xs.map(R.sha256);run(6);a(R.canonical(before)===R.canonical(xs.map(R.sha256)),"modified source");});
  test("Reordered inputs yield identical full receipts",()=>a(R.canonical(run(7))===R.canonical(R.compose("Aperture",[...xs].reverse()).run("Aperture/frame",{tick:7})),"receipt differs"));
  test("Machine query exposes representation and operations",()=>a(env.query().some(x=>x.id==="Aperture/view"&&x.type==="core:representation")&&env.query().some(x=>x.id==="Motion/phase"),"missing"));
  return {results,hashes:Object.fromEntries(Object.entries(files).map(([k,v])=>[k,R.sha256(v)])),first:{radius:frames[0].radius,area:frames[0].openingArea},middle:{radius:frames[10].radius,area:frames[10].openingArea},last:{radius:frames[20].radius,area:frames[20].openingArea}};
}
