// Future: node --test tests/wp09_pinned_recognition_page.fixture.cjs
const assert=require("node:assert/strict"), test=require("node:test");
const {readFileSync}=require("node:fs"), {resolve}=require("node:path"), vm=require("node:vm");
const studio=readFileSync(resolve(__dirname,"../asterion/web/studio.js"),"utf8");
const context=vm.createContext({
  location:{hash:"",pathname:"/"},sessionStorage:{getItem(){},setItem(){}},history:{replaceState(){}},
  document:{getElementById(){return {};},addEventListener(){}},
  fetch(){return new Promise(()=>{});}
});
vm.runInContext(studio,context);
const route={namespace:"owner",revision:"original",object:"identification",outputView:true,operation:"read",
  pagePath:"/interpretations/0/partitions/alternativePages/0",pointer:"/content/alternatives"};
const page={resource:"retained-page",sha256:"hash",contentDigest:"actual-content",mime:"application/json",
  kind:"subject-partitions",scope:"original-source",selection:{reading:0,ordinal:0,start:0,count:1}};
const selection={namespace:route.namespace,revision:route.revision,object:route.object,nativePath:route.pagePath,
  evidenceResource:{object:page.resource,sha256:page.sha256,pointer:route.pointer}};
const reply={schema:"asterion.recognition-evidence-read/1",readOnly:true,selection,page,value:[{subjects:[]}]};
test("read and open use the exact retained revision, page, selected field and captured output route",()=>{
  assert.equal(context.requireRetainedEvidenceRoute(reply,route,page).outputView,true);
  assert.throws(()=>context.requireRetainedEvidenceRoute(reply,{...route,revision:"different"},page),/selected result/);
  assert.throws(()=>context.requireRetainedEvidenceRoute(reply,{...route,pointer:"/content"},page),/selected result/);
  assert.throws(()=>context.requireRetainedEvidenceRoute({...reply,readOnly:false},route,page),/selected result/);
  assert.throws(()=>context.requireRetainedEvidenceRoute({...reply,page:{...page,selection:{...page.selection,start:1}}},route,page),/page descriptor/);
  assert.throws(()=>context.requireRetainedEvidenceRoute({...reply,page:{...page,contentDigest:"substitute"}},route,page),/page descriptor/);
  assert.equal(context.requireRetainedEvidenceRoute({readOnly:true,selection,page},{...route,operation:"open"},page).evidenceResource.pointer,route.pointer);
});
test("subject selection resolves only the exact retained hypothesis/region path",()=>{
  const alternatives=[{subjects:[{observations:{"arm/joint":{"~state":"occluded"}}}]},{subjects:[{regions:[3]}]}];
  assert.equal(context.retainedPartitionValue(alternatives,"0/subjects/0/observations/arm~1joint/~0state"),"occluded");
  assert.deepEqual(context.retainedPartitionValue(alternatives,"1/subjects/0/regions"),[3]);
  assert.throws(()=>context.retainedPartitionValue(alternatives,"01/subjects/0"),/not retained/);
  assert.throws(()=>context.retainedPartitionValue(alternatives,"0/subjects/0/__proto__"),/not retained/);
});
