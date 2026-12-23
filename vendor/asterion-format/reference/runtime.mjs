// Asterion v0.1 reference kernel (ES2022, no dependencies)
export function createRuntime(){
  const MAGIC=[65,83,84,69,82,73,79,78,0,1,0,0]; // ASTERION, format 0.1.0, flags 0
  const MAX_MANIFEST=8*1024*1024, MAX_BLOCKS=100000, MAX_DEPTH=96;
  const name=/^[A-Za-z][A-Za-z0-9._-]{0,127}$/;
  const typeName=/^[a-z][a-z0-9._-]*:[a-z][a-z0-9._-]*$/;
  const hex=/^[0-9a-f]{64}$/;
  const profiles=new Set(["intelligence","knowledge","asset","model","state"]);
  const types=new Set(["core:data","core:operator","core:gap","core:representation"]);
  const fail=(code,msg)=>{const e=new Error(msg);e.code=code;throw e;};
  const check=(c,code,msg)=>{if(!c)fail(code,msg);};
  const own=(o,k)=>Object.prototype.hasOwnProperty.call(o,k);
  const rec=o=>o!==null&&typeof o==="object"&&!Array.isArray(o)&&[Object.prototype,null].includes(Object.getPrototypeOf(o));
  const arr=x=>Array.isArray(x);
  const fields=(o,required,optional=[])=>{check(rec(o),"E_SCHEMA","Expected object");for(const k of required)check(own(o,k),"E_SCHEMA","Missing "+k);for(const k of Object.keys(o))check(required.includes(k)||optional.includes(k),"E_SCHEMA","Unknown field "+k);};
  const str=x=>typeof x==="string";
  const validId=x=>str(x)&&name.test(x);
  const fullId=x=>str(x)&&x.split("/").length===2&&x.split("/").every(validId);
  const digest=x=>str(x)&&hex.test(x);
  const int=x=>Number.isSafeInteger(x);
  const safe=x=>{check(int(x),"E_TYPE","Unsafe or non-integer arithmetic");return x;};
  function canonical(x,d=0){
    check(d<=MAX_DEPTH,"E_LIMIT","JSON nesting");
    if(x===null||typeof x==="boolean")return String(x);
    if(str(x))return JSON.stringify(x).replace(/[\u007f-\uffff]/g,c=>"\\u"+c.charCodeAt(0).toString(16).padStart(4,"0"));
    if(typeof x==="number"){check(int(x),"E_SCHEMA","Only safe integers in core JSON");return String(x);}
    if(arr(x))return "["+x.map(v=>canonical(v,d+1)).join(",")+"]";
    check(rec(x),"E_SCHEMA","Non-JSON value");
    return "{"+Object.keys(x).sort().map(k=>canonical(k,d+1)+":"+canonical(x[k],d+1)).join(",")+"}";
  }
  function ascii(s){const a=new Uint8Array(s.length);for(let i=0;i<s.length;i++){check(s.charCodeAt(i)<128,"E_ENCODING","Non-ASCII canonical data");a[i]=s.charCodeAt(i);}return a;}
  function decode(a){let s="";for(let i=0;i<a.length;i+=8192){const p=a.subarray(i,i+8192);for(const b of p)check(b<128,"E_ENCODING","Non-ASCII canonical data");s+=String.fromCharCode(...p);}return s;}
  function parse(a){let v;const s=decode(a);try{v=JSON.parse(s);}catch{fail("E_ENCODING","Invalid JSON");}check(canonical(v)===s,"E_ENCODING","Noncanonical JSON");return v;}
  // SHA-256, streaming by 64-byte block; no external crypto, no whole-file padding copy.
  function sha256(bytes){
    check(bytes instanceof Uint8Array,"E_TYPE","Expected bytes");
    const K=[0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2];
    let h=[0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19];
    const w=new Uint32Array(64), total=Math.ceil((bytes.length+9)/64)*64, bitlen=bytes.length*8;
    const ro=(x,n)=>(x>>>n)|(x<<(32-n));
    for(let off=0;off<total;off+=64){
      for(let j=0;j<16;j++){let v=0;for(let k=0;k<4;k++){const p=off+j*4+k;let b=0;if(p<bytes.length)b=bytes[p];else if(p===bytes.length)b=128;else if(p>=total-8)b=Math.floor(bitlen/2**(8*(total-1-p)))%256;v=(v<<8)|b;}w[j]=v;}
      for(let j=16;j<64;j++){const a=w[j-15],b=w[j-2];w[j]=(w[j-16]+(ro(a,7)^ro(a,18)^(a>>>3))+w[j-7]+(ro(b,17)^ro(b,19)^(b>>>10)))>>>0;}
      let [a,b,c,d,e,f,g,z]=h;
      for(let j=0;j<64;j++){const t1=(z+(ro(e,6)^ro(e,11)^ro(e,25))+((e&f)^(~e&g))+K[j]+w[j])>>>0,t2=((ro(a,2)^ro(a,13)^ro(a,22))+((a&b)^(a&c)^(b&c)))>>>0;z=g;g=f;f=e;e=(d+t1)>>>0;d=c;c=b;b=a;a=(t1+t2)>>>0;}
      h=h.map((x,j)=>(x+[a,b,c,d,e,f,g,z][j])>>>0);
    }
    return h.map(x=>x.toString(16).padStart(8,"0")).join("");
  }
  function object(o){
    fields(o,["id","type","value","refs"]);
    check(validId(o.id)&&str(o.type)&&typeName.test(o.type)&&arr(o.refs),"E_SCHEMA","Invalid object");
    if(o.type.startsWith("core:"))check(types.has(o.type),"E_SCHEMA","Unknown core type "+o.type);
    for(const r of o.refs){fields(r,["relation","target","type"]);check(validId(r.relation)&&fullId(r.target)&&str(r.type)&&typeName.test(r.type),"E_SCHEMA","Invalid typed relation");}
    if(o.type==="core:operator"){
      fields(o.value,["inputs","output","body"],["requires","ensures"]);
      check(rec(o.value.inputs)&&sig(o.value.output),"E_SCHEMA","Invalid signature");
      for(const [k,v] of Object.entries(o.value.inputs))check(validId(k)&&k!=="result"&&sig(v),"E_SCHEMA","Invalid input signature");
      for(const k of ["requires","ensures"])if(own(o.value,k))check(arr(o.value[k]),"E_SCHEMA","Expected assertion array");
    }
    if(o.type==="core:gap"){fields(o.value,["reason"]);check(str(o.value.reason)&&o.value.reason.length>0,"E_SCHEMA","Empty gap");}
    canonical(o);return o;
  }
  const sig=t=>["int","bool","string","json"].includes(t);
  const matches=(v,t)=>t==="json"?true:t==="int"?int(v):t==="bool"?typeof v==="boolean":str(v);
  function pack(source,resources={}){
    fields(source,["id","profile","objects"],["dependencies","metadata","entrypoints","revision"]);
    check(validId(source.id)&&profiles.has(source.profile)&&arr(source.objects),"E_SCHEMA","Invalid package");
    check(rec(resources),"E_SCHEMA","Invalid resources");
    const blocks=new Map(), os=[], rs=[], ids=new Set();
    function block(bytes){check(bytes instanceof Uint8Array,"E_TYPE","Resource must be bytes");const hash=sha256(bytes);if(!blocks.has(hash))blocks.set(hash,bytes);return hash;}
    for(const o of source.objects){object(o);check(!ids.has(o.id),"E_COLLISION","Duplicate object "+o.id);ids.add(o.id);os.push({id:o.id,type:o.type,hash:block(ascii(canonical(o)))});}
    for(const k of Object.keys(resources)){check(validId(k),"E_SCHEMA","Invalid resource id");rs.push({id:k,hash:block(resources[k])});}
    let offset=0;const index=[];
    const sorted=[...blocks].sort((a,b)=>a[0]<b[0]?-1:a[0]>b[0]?1:0);
    for(const [hash,bytes] of sorted){index.push({hash,offset,length:bytes.length});offset+=bytes.length;check(int(offset),"E_LIMIT","Payload overflow");}
    const sortId=(a,b)=>a.id<b.id?-1:a.id>b.id?1:0;
    const m={id:source.id,profile:source.profile,dependencies:[...(source.dependencies??[])].sort(sortId),objects:os.sort(sortId),resources:rs.sort(sortId),blocks:index,metadata:source.metadata??{},entrypoints:[...(source.entrypoints??[])].sort(),revision:source.revision??null};
    validateManifest(m,offset);
    const mb=ascii(canonical(m));check(mb.length<=MAX_MANIFEST,"E_LIMIT","Manifest too large");
    const out=new Uint8Array(16+mb.length+offset);out.set(MAGIC);new DataView(out.buffer).setUint32(12,mb.length,false);out.set(mb,16);
    let at=16+mb.length;for(const [,bytes] of sorted){out.set(bytes,at);at+=bytes.length;}return out;
  }
  function validateManifest(m,size){
    fields(m,["id","profile","dependencies","objects","resources","blocks","metadata","entrypoints","revision"]);
    check(validId(m.id)&&profiles.has(m.profile)&&rec(m.metadata),"E_SCHEMA","Invalid manifest identity");
    for(const k of ["dependencies","objects","resources","blocks","entrypoints"])check(arr(m[k])&&m[k].length<=MAX_BLOCKS,"E_LIMIT","Invalid or oversized index "+k);
    const uniq=(xs,key)=>{let prev=null;for(const x of xs){const k=key(x);check(prev===null||prev<k,"E_ENCODING","Unsorted/duplicate index");prev=k;}};
    let offset=0;const hs=new Set();
    for(const b of m.blocks){fields(b,["hash","offset","length"]);check(digest(b.hash)&&int(b.offset)&&int(b.length)&&b.length>=0&&b.offset===offset,"E_INDEX","Invalid block extent");offset+=b.length;check(int(offset)&&offset<=size,"E_INDEX","Block out of bounds");hs.add(b.hash);}
    check(offset===size,"E_INDEX","Unindexed bytes");uniq(m.blocks,b=>b.hash);
    const oi=new Set(), referenced=new Set();
    for(const o of m.objects){fields(o,["id","type","hash"]);check(validId(o.id)&&str(o.type)&&typeName.test(o.type)&&hs.has(o.hash),"E_INDEX","Invalid object index");oi.add(o.id);referenced.add(o.hash);}
    for(const r of m.resources){fields(r,["id","hash"]);check(validId(r.id)&&hs.has(r.hash),"E_INDEX","Invalid resource index");referenced.add(r.hash);}
    check(referenced.size===hs.size,"E_INDEX","Unreferenced block");uniq(m.objects,x=>x.id);uniq(m.resources,x=>x.id);
    for(const dep of m.dependencies){fields(dep,["id","hash"]);check(validId(dep.id)&&dep.id!==m.id&&digest(dep.hash),"E_DEP","Invalid dependency");}uniq(m.dependencies,d=>d.id);
    for(const e of m.entrypoints)check(oi.has(e)&&m.objects.find(o=>o.id===e).type==="core:operator","E_SCHEMA","Invalid entrypoint");uniq(m.entrypoints,x=>x);
    if(m.revision!==null){fields(m.revision,["parent","reason"]);check(digest(m.revision.parent)&&str(m.revision.reason)&&m.revision.reason.length>0,"E_SCHEMA","Invalid revision");}
  }
  function open(input){
    check(input instanceof Uint8Array&&input.length>=16,"E_HEADER","Truncated package");
    // Own the input to prevent mutable external buffers invalidating verified data.
    const bytes=Uint8Array.from(input);
    check(MAGIC.every((v,i)=>bytes[i]===v),"E_HEADER","Unsupported magic/version/flags");
    const n=new DataView(bytes.buffer).getUint32(12,false);
    check(n>0&&n<=MAX_MANIFEST&&16+n<=bytes.length,"E_HEADER","Invalid manifest length");
    const m=parse(bytes.subarray(16,16+n));validateManifest(m,bytes.length-16-n);
    const index=new Map(m.blocks.map(b=>[b.hash,b]));
    const cache=new Map();
    function block(hash){const b=index.get(hash);check(b,"E_INDEX","Unknown block");const a=bytes.subarray(16+n+b.offset,16+n+b.offset+b.length);check(sha256(a)===hash,"E_INTEGRITY","Block hash mismatch "+hash);return Uint8Array.from(a);}
    function get(id){const e=m.objects.find(o=>o.id===id);check(e,"E_DEP","Unknown object "+id);if(!cache.has(id)){const o=object(parse(block(e.hash)));check(o.id===e.id&&o.type===e.type,"E_INTEGRITY","Object index mismatch");cache.set(id,o);}return JSON.parse(canonical(cache.get(id)));}
    return Object.freeze({manifest:()=>JSON.parse(canonical(m)),hash:()=>sha256(bytes),get,resource:id=>{const r=m.resources.find(x=>x.id===id);check(r,"E_DEP","Unknown resource "+id);return block(r.hash);},verify:()=>{for(const b of m.blocks)block(b.hash);for(const o of m.objects)get(o.id);return true;}});
  }
  function compose(root,packages){
    check(validId(root)&&arr(packages),"E_DEP","Invalid composition");
    const all=new Map();for(const bytes of packages){const p=open(bytes),m=p.manifest();check(!all.has(m.id),"E_COLLISION","Duplicate package "+m.id);all.set(m.id,{p,m,hash:p.hash()});}
    const active=new Map(),visiting=new Set();
    function visit(id){check(!visiting.has(id),"E_DEP","Dependency cycle "+id);if(active.has(id))return;const x=all.get(id);check(x,"E_DEP","Missing package "+id);visiting.add(id);for(const d of x.m.dependencies){const y=all.get(d.id);check(y&&y.hash===d.hash,"E_DEP","Missing or mismatched dependency "+d.id);visit(d.id);}visiting.delete(id);active.set(id,x);}
    visit(root);
    const objects=new Map();
    for(const [id,x] of active){x.p.verify();for(const o of x.m.objects)objects.set(id+"/"+o.id,x.p.get(o.id));}
    function resolve(caller,target,expected){check(fullId(target),"E_DEP","Invalid object reference");const owner=target.split("/")[0],p=active.get(caller);check(p&&(owner===caller||p.m.dependencies.some(d=>d.id===owner)),"E_SCOPE","Undeclared dependency "+target);const o=objects.get(target);check(o,"E_DEP","Missing object "+target);if(expected)check(o.type===expected,"E_TYPE","Reference type mismatch "+target);return o;}
    for(const [id,o] of objects)for(const r of o.refs)resolve(id.split("/")[0],r.target,r.type);
    function run(id,inputs={},options={}){
      check(fullId(id)&&id.split("/")[0]===root&&active.get(root).m.entrypoints.includes(id.split("/")[1]),"E_SCOPE","Not a root entrypoint");
      check(rec(inputs),"E_TYPE","Inputs must be an object");canonical(inputs);
      let steps=0;const max=options.maxSteps??10000, seed=options.seed??0, trace=[];
      check(int(max)&&max>0&&max<=1000000&&int(seed)&&seed>=0&&seed<=0xffffffff,"E_LIMIT","Invalid execution budget or seed");
      let rng=seed>>>0;
      const charge=()=>check(++steps<=max,"E_LIMIT","Execution step budget");
      const bool=v=>{check(typeof v==="boolean","E_TYPE","Expected boolean");return v;};
      const getPath=(v,path)=>{check(arr(path),"E_SCHEMA","Invalid field path");for(const k of path){check((str(k)||int(k))&&v!==null&&typeof v==="object"&&own(v,k),"E_GAP","Missing field "+k);v=v[k];}return v;};
      function evalExpr(e,env,owner,depth){
        charge();check(depth<=MAX_DEPTH,"E_LIMIT","Expression depth");check(rec(e)&&str(e.op),"E_SCHEMA","Invalid expression");
        const go=x=>evalExpr(x,env,owner,depth+1);
        const args=(n)=>{fields(e,["op","args"]);check(arr(e.args)&&e.args.length===n,"E_SCHEMA","Invalid operand count");return e.args.map(go);};
        switch(e.op){
          case "lit":fields(e,["op","value"]);return e.value;
          case "input":fields(e,["op","name"]);check(str(e.name)&&own(env,e.name),"E_GAP","Missing input "+e.name);return env[e.name];
          case "read":{fields(e,["op","target","path"]);const o=resolve(owner,e.target);if(o.type==="core:gap")fail("E_GAP",o.value.reason);check(o.type==="core:data","E_TYPE","read requires core:data");return getPath(o.value,e.path);}
          case "gap":fields(e,["op","reason"]);fail("E_GAP",String(e.reason));break;
          case "if":fields(e,["op","cond","then","else"]);return go(bool(go(e.cond))?e.then:e.else);
          case "add":{const [a,b]=args(2);return safe(safe(a)+safe(b));}
          case "sub":{const [a,b]=args(2);return safe(safe(a)-safe(b));}
          case "mul":{const [a,b]=args(2);return safe(safe(a)*safe(b));}
          case "lt":{const [a,b]=args(2);return safe(a)<safe(b);}
          case "eq":{const [a,b]=args(2);return canonical(a)===canonical(b);}
          case "and":{fields(e,["op","args"]);check(arr(e.args)&&e.args.length===2,"E_SCHEMA","Invalid and");return bool(go(e.args[0]))&&bool(go(e.args[1]));}
          case "or":{fields(e,["op","args"]);check(arr(e.args)&&e.args.length===2,"E_SCHEMA","Invalid or");return bool(go(e.args[0]))||bool(go(e.args[1]));}
          case "not":return !bool(args(1)[0]);
          case "array":fields(e,["op","items"]);check(arr(e.items),"E_SCHEMA","Invalid array");return e.items.map(go);
          case "record":fields(e,["op","items"]);check(rec(e.items),"E_SCHEMA","Invalid record");return Object.fromEntries(Object.keys(e.items).sort().map(k=>[k,go(e.items[k])]));
          case "field":fields(e,["op","value","path"]);return getPath(go(e.value),e.path);
          case "random32":fields(e,["op"]);rng=(Math.imul(rng,1664525)+1013904223)>>>0;return rng;
          case "call":{fields(e,["op","target","inputs"]);check(rec(e.inputs),"E_SCHEMA","Invalid call inputs");resolve(owner,e.target,"core:operator");return invoke(e.target,Object.fromEntries(Object.keys(e.inputs).sort().map(k=>[k,go(e.inputs[k])])),depth+1);}
          default:fail("E_CAPABILITY","Unsupported operator "+e.op);
        }
      }
      function invoke(target,params,depth){
        charge();check(depth<=MAX_DEPTH,"E_LIMIT","Call depth");
        const owner=target.split("/")[0], o=objects.get(target);check(o&&o.type==="core:operator","E_TYPE","Invalid operator "+target);
        const v=o.value;check(Object.keys(params).length===Object.keys(v.inputs).length,"E_TYPE","Input arity");
        for(const [k,t] of Object.entries(v.inputs))check(own(params,k)&&matches(params[k],t),"E_TYPE","Input type "+k);
        trace.push({event:"enter",target});
        for(const c of v.requires??[])check(bool(evalExpr(c,params,owner,depth+1)),"E_CONSTRAINT","Precondition "+target);
        const result=evalExpr(v.body,params,owner,depth+1);check(matches(result,v.output),"E_TYPE","Output type "+target);canonical(result);
        for(const c of v.ensures??[])check(bool(evalExpr(c,{...params,result},owner,depth+1)),"E_CONSTRAINT","Postcondition "+target);
        trace.push({event:"exit",target});return result;
      }
      const result=invoke(id,inputs,0);
      return {entrypoint:id,seed,inputs:JSON.parse(canonical(inputs)),result:JSON.parse(canonical(result)),dependencies:[...active].map(([id,x])=>({id,hash:x.hash})).sort((a,b)=>a.id<b.id?-1:a.id>b.id?1:0),steps,trace};
    }
    return Object.freeze({query:()=>[...objects].sort((a,b)=>a[0]<b[0]?-1:a[0]>b[0]?1:0).map(([id,o])=>({id,type:o.type,refs:JSON.parse(canonical(o.refs))})),run});
  }
  return Object.freeze({canonical,ascii,sha256,pack,open,compose});
}
export const runtime = createRuntime();
