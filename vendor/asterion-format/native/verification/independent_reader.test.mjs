/* Future literal-wire regressions; run only in the authorized validation phase. */
import test from 'node:test';
import assert from 'node:assert/strict';
import {CanonicalDocument,ObservationBudget,ObservationFault,crc32c} from './independent_reader.mjs';

const grant=()=>new ObservationBudget({memoryBytes:32<<20,work:10000000,outputBytes:1<<20});
test('full integer domain, float signed zero and explicit tags remain distinct',()=>{
  const budget=grant(),document=new CanonicalDocument(Buffer.from('851bffffffffffffffff3bfffffffffffffffff9800000c100','hex'),budget);
  try{
    const values=document.root.value;
    assert.equal(values[0].kind,'uint');assert.equal(values[0].value,(1n<<64n)-1n);
    assert.equal(values[1].kind,'negative');assert.equal(values[1].value,(1n<<64n)-1n);
    assert.equal(values[2].kind,'float');assert.ok(Object.is(values[2].value,-0));
    assert.equal(values[3].kind,'uint');assert.equal(values[4].value[0],1n);
  }finally{document.close();}assert.equal(budget.live,0n);
});
test('canonical map order uses actual encoded bytes and text keeps BOM',()=>{
  let document=new CanonicalDocument(Buffer.from('a21864002001','hex'),grant());
  try{assert.deepEqual(document.root.value.map(([key])=>key.kind),['uint','negative']);}finally{document.close();}
  assert.throws(()=>new CanonicalDocument(Buffer.from('a22001186400','hex'),grant()),ObservationFault);
  document=new CanonicalDocument(Buffer.from('63efbbbf','hex'),grant());
  try{assert.equal(document.root.value,'\ufeff');}finally{document.close();}
});
test('ambiguous and nonpreferred encodings release their complete reservation',()=>{
  for(const vector of ['1800','9f00ff','fa3f800000','fb3ff0000000000000','f97e01','a201000101','6365cc81','62ffff','0000']){
    const budget=grant();assert.throws(()=>new CanonicalDocument(Buffer.from(vector,'hex'),budget),ObservationFault);assert.equal(budget.live,0n);
  }
});
test('work and cancellation are checked before retaining collection state',()=>{
  const budget=new ObservationBudget({memoryBytes:256,work:1000,outputBytes:1024});
  assert.throws(()=>new CanonicalDocument(Buffer.from('83000102','hex'),budget),error=>error.code==='resource_exhausted');assert.equal(budget.live,0n);
  const stopped=new ObservationBudget({memoryBytes:1<<20,work:1000,outputBytes:1024,cancelled:()=>true});
  assert.throws(()=>new CanonicalDocument(Buffer.from('00','hex'),stopped),error=>error.code==='cancelled');assert.equal(stopped.live,0n);
});
test('CRC32C standard check value',()=>assert.equal(crc32c(Buffer.from('123456789')),0xe3069283));
