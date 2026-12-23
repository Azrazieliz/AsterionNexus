import {readFileSync,writeFileSync} from 'node:fs';
import {runtime as R} from './runtime.mjs';
const [cmd,...args]=process.argv.slice(2);
const read=p=>new Uint8Array(readFileSync(p));
const print=x=>console.log(JSON.stringify(x,null,2));
try {
  if(cmd==='pack'&&args.length===2){const source=JSON.parse(readFileSync(args[0],'utf8'));const bytes=R.pack(source);writeFileSync(args[1],bytes,{flag:'wx'});print({hash:R.sha256(bytes),bytes:bytes.length});}
  else if(cmd==='inspect'&&args.length===1){const p=R.open(read(args[0]));print(p.manifest());}
  else if(cmd==='verify'&&args.length===1){const p=R.open(read(args[0]));p.verify();print({verified:true,hash:p.hash()});}
  else if(cmd==='query'&&args.length>=1){const b=read(args[0]),root=R.open(b).manifest().id;print(R.compose(root,[b,...args.slice(1).map(read)]).query());}
  else if(cmd==='run'&&args.length>=3){const b=read(args[0]),root=R.open(b).manifest().id;print(R.compose(root,[b,...args.slice(3).map(read)]).run(args[1],JSON.parse(args[2])));}
  else {console.error('Usage: pack source.json new-file | inspect file | verify file | query root [deps...] | run root entrypoint inputs.json-literal [deps...]');process.exitCode=2;}
}catch(e){console.error(JSON.stringify({code:e.code??'E_HOST',message:e.message}));process.exitCode=1;}
