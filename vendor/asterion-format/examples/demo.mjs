import {mkdirSync,writeFileSync} from 'node:fs';
import {runtime as R} from '../reference/runtime.mjs';
function demoSpec(R){
 const lit=value=>({op:"lit",value}),input=name=>({op:"input",name});
 const dep=R.pack({id:"Concept",profile:"knowledge",objects:[{id:"Crystal",type:"core:data",value:{scale:3,description:"Illustrative concept parameter, not artistic theory"},refs:[]}]});
 const root=R.pack({id:"Executor",profile:"intelligence",dependencies:[{id:"Concept",hash:R.sha256(dep)}],entrypoints:["scale"],objects:[{id:"scale",type:"core:operator",refs:[{relation:"uses",target:"Concept/Crystal",type:"core:data"}],value:{inputs:{x:"int"},output:"int",body:{op:"mul",args:[input("x"),{op:"read",target:"Concept/Crystal",path:["scale"]}]},requires:[{op:"lt",args:[lit(0),input("x")]}],ensures:[{op:"lt",args:[lit(0),input("result")]}]}}]});
 return {dep,root};
}
const {dep,root}=demoSpec(R);const dir=new URL('./generated/',import.meta.url);mkdirSync(dir,{recursive:true});writeFileSync(new URL('Concept.astk',dir),dep);writeFileSync(new URL('Executor.asterion',dir),root);console.log(JSON.stringify(R.compose('Executor',[root,dep]).run('Executor/scale',{x:7}),null,2));
