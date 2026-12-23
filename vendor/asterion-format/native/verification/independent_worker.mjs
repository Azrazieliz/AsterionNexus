/* One bounded read-only observation in a host-owned validation worker.
 * The host passes a regular-file descriptor. No package-supplied path, code,
 * process arguments, modules or network capability is interpreted here.
 * Starting this worker belongs to the separately authorized execution phase.
 */
import {readSync,writeSync} from 'node:fs';
import {IndependentPackageReader,ObservationBudget,ObservationFault} from './independent_reader.mjs';

const CONTROL_MAX=1<<20;
function control() {
  const data=Buffer.alloc(CONTROL_MAX+1);let length=0;
  while(length<data.length) {const count=readSync(0,data,length,data.length-length,null);if(!count)break;length+=count;}
  if(length>CONTROL_MAX)throw new ObservationFault('resource_exhausted','Independent worker control envelope exceeds its host bound');
  let value;
  try {value=JSON.parse(new TextDecoder('utf-8',{fatal:true,ignoreBOM:true}).decode(data.subarray(0,length)),(_key,value)=>{
    if(value&&typeof value==='object'&&!Array.isArray(value)&&Object.keys(value).length===1&&typeof value.nativeInteger==='string'&&/^(?:0|[1-9][0-9]*)$/.test(value.nativeInteger))return BigInt(value.nativeInteger);
    return value;
  });}catch(error){throw new ObservationFault('invalid_request','Independent worker requires exact JSON control bytes');}
  return {value,bytes:length};
}
function send(value,maximum,budget=null) {
  function stringLength(text) {
    let bytes=2;
    for(let i=0;i<text.length;++i){const c=text.codePointAt(i);
      bytes+=c===34||c===92?2:c<32?(c===8||c===9||c===10||c===12||c===13?2:6):c<128?1:c<2048?2:c<=65535?3:4;
      if(c>65535)++i;
    }return bytes;
  }
  function length(value,depth=0){
    if(depth>128)throw new ObservationFault('resource_exhausted','Independent response depth');
    budget?.charge({work:1});
    if(value===null)return 4;if(value===true)return 4;if(value===false)return 5;
    if(typeof value==='string')return stringLength(value);
    if(typeof value==='bigint')return value<=BigInt(Number.MAX_SAFE_INTEGER)?String(value).length:20+String(value).length;
    if(typeof value==='number'){if(!Number.isFinite(value))throw new ObservationFault('invalid_observation','Nonfinite response number');return String(value).length;}
    let result=2,first=true;
    if(Array.isArray(value)){for(const item of value){result+=(first?0:1)+length(item,depth+1);first=false;if(result>maximum)break;}}
    else if(value&&typeof value==='object'){for(const key of Object.keys(value)){result+=(first?0:1)+stringLength(key)+1+length(value[key],depth+1);first=false;if(result>maximum)break;}}
    else throw new ObservationFault('invalid_observation','Unsupported observation response type');
    return result;
  }
  const admitted=length(value);
  if(admitted>maximum)throw new ObservationFault('resource_exhausted','Independent worker response exceeds its host output grant');
  budget?.charge({reserve:BigInt(admitted)*4n+65536n,output:admitted,work:admitted});
  const encoded=JSON.stringify(value,(_key,value)=>typeof value==='bigint'?(value<=BigInt(Number.MAX_SAFE_INTEGER)?Number(value):{nativeInteger:String(value)}):value);
  const actual=Buffer.byteLength(encoded);
  if(actual!==admitted)throw new ObservationFault('invalid_observation','Independent response serialization extent differs from admission');
  const bytes=Buffer.from(encoded);let at=0;
  while(at<bytes.length)at+=writeSync(1,bytes,at,Math.min(65536,bytes.length-at));
}
let reader=null;
try {
  if(process.argv.length!==3||!/^\d+$/.test(process.argv[2]))throw new ObservationFault('invalid_request','One host-opened ordinary descriptor is required');
  const {value:request,bytes}=control();
  if(request.executionAuthorized!==true||request.independentEvaluation!==true)throw new ObservationFault('execution_not_authorized','Independent readers require the later authorized validation phase');
  const budget=new ObservationBudget(request.budget);
  budget.charge({reserve:BigInt(bytes)*32n+BigInt(CONTROL_MAX)+65536n,work:bytes});
  reader=new IndependentPackageReader(Number(process.argv[2]),budget,request.reader);
  const closure=reader.closure(request.closure),tables=request.semanticTables===true?reader.verifySemanticTables():{};
  const report=reader.report();reader.unchangedSource();
  const result={report,closure,semanticTables:tables,effectObservation:'none; reader does not execute mechanisms',budget:budget.receipt()};
  send({ok:true,result},Number(budget.outputMaximum>BigInt(CONTROL_MAX*16)?BigInt(CONTROL_MAX*16):budget.outputMaximum),budget);
} catch(error) {
  const value=error instanceof ObservationFault?{code:error.code,message:error.message,details:error.details}:{code:'independent_reader_failure',message:'Independent worker failed to complete its actual observation'};
  try{send({ok:false,error:value},65536);}catch(_){}
  process.exitCode=2;
} finally {reader?.close();}
