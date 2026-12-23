// Future standalone fixture: node --test tests/wp09_pinned_text_context.fixture.cjs
const assert=require("node:assert/strict"), test=require("node:test");
const {readFileSync}=require("node:fs"), {resolve}=require("node:path"), vm=require("node:vm");
const studio=readFileSync(resolve(__dirname,"../asterion/web/studio.js"),"utf8");
const node=tag=>({tag,children:[],append(...items){this.children.push(...items);},replaceChildren(...items){this.children=items;}});
const context=vm.createContext({
  location:{hash:"",pathname:"/"},sessionStorage:{getItem(){},setItem(){}},history:{replaceState(){}},
  document:{getElementById(){return {};},addEventListener(){},createElement:node,createTextNode(text){return {textContent:text};}},
  fetch(){return new Promise(()=>{});}
});
vm.runInContext(studio,context);
const route={namespace:"owner",revision:"original",object:"writing",outputView:true};
test("read-only written result page and Unicode selection keep the exact returned route",()=>{
  const read={...route,operation:"read",textPath:"/payload/text",sha256:"pin",start:0};
  const page={...read,protocol:"asterion.native-text/1",offsetUnit:"unicode-scalar",structure:[]};
  assert.equal(context.requirePinnedNativeText(read,page),page);
  assert.throws(()=>context.requirePinnedNativeText(read,{...page,outputView:undefined}),/route/);
  const captured={...route,operation:"select",textPath:read.textPath,sha256:read.sha256,start:1,end:3,text:"🦉雪"};
  const selection={...route,textRange:{path:read.textPath,sha256:read.sha256,start:1,end:3,text:"🦉雪",links:[
    {kind:"attributed-source-evidence",path:"/payload/factualContext/assertions/one",start:1,end:3,native:{role:"source assertion"}},
    {kind:"conditional-source-inference",path:"/payload/factualContext/conclusions/two",start:1,end:3,native:{role:"conditional"}}
  ]}};
  const response={...route,operation:"select",protocol:page.protocol,selection};
  assert.equal(context.requirePinnedNativeText(captured,response).selection.textRange.links.length,2);
  assert.throws(()=>context.requirePinnedNativeText(captured,{...response,selection:{...selection,textRange:{...selection.textRange,end:4}}}),/literal interval/);
  assert.throws(()=>context.requirePinnedNativeText(captured,{...response,selection:{...selection,outputView:undefined}}),/literal interval/);
});
test("the visible passage context keeps factual and conditional records distinct",()=>{
  const links=[{kind:"attributed-source-evidence",start:0,end:2,path:"/payload/assertions/one",native:{literal:"Source statement"}},
    {kind:"conditional-source-inference",start:0,end:2,path:"/payload/conclusions/two",native:{literal:"If given context"}}];
  const view=context.nativeSelectedTextContext({text:"雪よ",links});
  assert.equal(view.children[1].textContent,"雪よ");
  const [fact,inference]=view.children[3].children;
  for(const entry of [fact,inference]){entry.open=true;entry.ontoggle();}
  assert.equal(fact.children[1].textContent,"/payload/assertions/one");
  assert.match(fact.children[2].textContent,/not a finding of truth/);
  assert.match(inference.children[2].textContent,/not an asserted source fact/);
});
