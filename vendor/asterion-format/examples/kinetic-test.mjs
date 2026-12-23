import {readFileSync} from 'node:fs';
import {runtime as R} from '../reference/runtime.mjs';
import {kineticPackages,kineticTests} from './kinetic-fixture.mjs';
const expected=kineticPackages(R);
const files=Object.fromEntries(Object.keys(expected).map(name=>[name,new Uint8Array(readFileSync(new URL('./kinetic/'+name,import.meta.url)))]));
for(const [name,bytes] of Object.entries(files)){if(R.sha256(bytes)!==R.sha256(expected[name]))throw Error('Golden binary mismatch: '+name);}
const report=kineticTests(R,files);
for(const t of report.results)console.log((t.passed?'PASS ':'FAIL ')+t.name+(t.detail?' — '+t.detail:''));
console.log(JSON.stringify({hashes:report.hashes,first:report.first,middle:report.middle,last:report.last},null,2));
if(report.results.some(t=>!t.passed))process.exitCode=1;
