#!/usr/bin/env python3
"""Reproduce the exact native E07 lexical-context research study.

Provide the four original public-domain Gutenberg text files explicitly.
They are not shipped or downloaded by this script, and no held text is
learning input. This small host compilation exercises the actual native
foundation module with a bounded host budget adapter, not Android, signed
package admission or complete E07 semantic competence.
"""
from __future__ import annotations
import argparse, hashlib, json, os, shutil, subprocess, tempfile
from pathlib import Path
ROOT = Path(__file__).resolve().parents[1]
NATIVE = ROOT/'vendor/asterion-format/native'
CORPUS = {
    619: ('Anthony Trollope','construction','3ea53c010a5c318b95ffbed57728ea2edbb38b3082d641c9219a313a57875fc6'),
    225: ('George MacDonald','construction','08d62720578fb5849aeefe1d55218049b875ff3898ce1ddd526e0ed14597a3c4'),
    583: ('Wilkie Collins','held','373037407a30534af0556660a45b8e48f6002d237668b6da8be2b2947a873843'),
    1874: ('E. Nesbit','held','cfc0022dc1e0626fa2120109a20aa79d3bda512bb92e61af6e8f6054f91539ae'),
}
RUST = r'''
pub type Result<T>=std::result::Result<T,Box<dyn std::error::Error>>;
pub mod operative {
 use crate::Result;use std::sync::atomic::{AtomicBool,Ordering};
 pub struct Limits{pub work:u64,pub read_bytes:u64,pub output_bytes:u64,pub memory_bytes:u64,pub branches:u64,pub depth:usize}
 pub struct Budget<'a>{pub limits:Limits,pub work:u64,cancel:&'a AtomicBool}
 impl<'a> Budget<'a>{pub fn new(limits:Limits,cancel:&'a AtomicBool)->Self{Self{limits,work:0,cancel}}
  pub fn check(&self)->Result<()>{if self.cancel.load(Ordering::Relaxed){Err("cancelled".into())}else{Ok(())}}
  pub fn charge(&mut self,work:u64,_read:u64)->Result<()>{self.check()?;self.work=self.work.checked_add(work).ok_or("work overflow")?;if self.work>self.limits.work{Err("work grant exhausted".into())}else{Ok(())}}}
}
#[path=MODULE_PATH] mod lexical;
use std::{path::Path,sync::atomic::AtomicBool,time::Instant};
use serde_json::{json,Value};use sha2::{Sha256,Digest};
fn hash(raw:&[u8])->String{format!("{:x}",Sha256::digest(raw))}
fn budget(cancel:&AtomicBool)->operative::Budget<'_>{operative::Budget::new(operative::Limits{work:10_000_000_000,read_bytes:4<<30,output_bytes:2<<30,memory_bytes:1<<30,branches:10_000_000_000,depth:64},cancel)}
fn main()->Result<()>{
 let base=std::env::args().nth(1).ok_or("source directory")?;let base=Path::new(&base);let roster:Vec<Value>=serde_json::from_slice(&std::fs::read(base.join("source-roster.json"))?)?;
 let mut construction=Vec::new();let mut held_paths=Vec::new();
 for row in &roster{let id=row["id"].as_u64().ok_or("source id")?;let path=base.join(format!("body-{id}.txt"));
  if row["split"]=="construction"{let bytes=std::fs::read(&path)?;assert_eq!(hash(&bytes),row["bodySha256"]);construction.push(String::from_utf8(bytes)?);}else{held_paths.push((path,row.clone()));}
 }
 assert_eq!(construction.len(),2);assert_eq!(held_paths.len(),2);
 let cancel=AtomicBool::new(false);let mut b=budget(&cancel);let started=Instant::now();let mut learner=lexical::Learner::new(512<<20)?;
 assert!(learner.observe(&construction[0],&mut b)?);let first=learner.finish(&mut b)?.value()?;
 std::fs::write(base.join("construction-checkpoint.json"),serde_json::to_vec(&first)?)?;
 let reopened:Value=serde_json::from_slice(&std::fs::read(base.join("construction-checkpoint.json"))?)?;
 let mut learner=lexical::Learner::resume(&reopened,512<<20,&mut b)?;
 assert!(!learner.observe(&construction[0],&mut b)?);assert!(learner.observe(&construction[1],&mut b)?);
 let model=learner.finish(&mut b)?;let exact=model.value()?;let fit_seconds=started.elapsed().as_secs_f64();
 let model_path=base.join("lexical-context-research.json");std::fs::write(&model_path,serde_json::to_vec(&exact)?)?;
 let mut verify=budget(&cancel);let mut direct=lexical::Learner::new(512<<20)?;for text in &construction{direct.observe(text,&mut verify)?;}
 assert_eq!(direct.finish(&mut verify)?.value()?["sha256"],exact["sha256"]);
 let rebuilt:Value=serde_json::from_slice(&std::fs::read(&model_path)?)?;let model=lexical::Foundation::from_value(&rebuilt,&mut verify)?;
 println!("{}",json!({"fitOnly":true,"sourceWorks":model.source_count(),"actualTokens":model.token_count(),"observedDirectionalEdges":model.edge_count(),"vocabulary":model.vocabulary(),"modelSha256":exact["sha256"],"retainedBytes":std::fs::metadata(&model_path)?.len(),"fitWallSeconds":fit_seconds,"resumeEqualsDirect":true,"duplicateWasNotRecounted":true}));
 let mut results=Vec::new();for(path,source)in held_paths{
  let raw=std::fs::read(path)?;assert_eq!(hash(&raw),source["bodySha256"]);let text=String::from_utf8(raw)?;
  let mut eval=budget(&cancel);let started=Instant::now();let assessment=model.assess_context(&text,&mut eval)?;
  println!("{}",json!({"author":source["author"],"nativeAssessment":assessment,"wallSeconds":started.elapsed().as_secs_f64(),"noHeldTraining":true}));results.push(assessment);
 }
 std::fs::write(base.join("assessment.json"),serde_json::to_vec(&results)?)?;Ok(())
}
'''

def sha(raw): return hashlib.sha256(raw).hexdigest()

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--corpus-directory',required=True,type=Path,
        help='Exact public-domain files gutenberg-619.txt, gutenberg-225.txt, gutenberg-583.txt, gutenberg-1874.txt')
    parser.add_argument('--cargo',default='cargo')
    args=parser.parse_args()
    corpus=args.corpus_directory.resolve(strict=True)
    with tempfile.TemporaryDirectory(prefix='nexus-e07-lexical-context-') as name:
        base=Path(name);host=base/'host';(host/'src').mkdir(parents=True)
        rows=[]
        for id,(author,split,pin) in CORPUS.items():
            raw=(corpus/f'gutenberg-{id}.txt').read_bytes()
            if sha(raw)!=pin: raise ValueError(f'Exact public-domain original changed: {id}')
            lines=raw.decode('utf-8-sig').splitlines(keepends=True)
            starts=[i for i,line in enumerate(lines) if line.startswith('*** START OF THE PROJECT GUTENBERG EBOOK')]
            ends=[i for i,line in enumerate(lines) if line.startswith('*** END OF THE PROJECT GUTENBERG EBOOK')]
            if len(starts)!=1 or len(ends)!=1 or starts[0]>=ends[0]:raise ValueError(f'Public source boundary changed: {id}')
            body=''.join(lines[starts[0]+1:ends[0]]).encode('utf-8');(base/f'body-{id}.txt').write_bytes(body)
            rows.append({'id':id,'author':author,'split':split,'source':f'https://www.gutenberg.org/cache/epub/{id}/pg{id}.txt','rawSha256':pin,'bodySha256':sha(body),'bodyBytes':len(body)})
        (base/'source-roster.json').write_text(json.dumps(rows))
        (host/'Cargo.toml').write_text('[package]\nname="e07_lexical_public_context_study"\nversion="0.1.0"\nedition="2024"\n[dependencies]\nserde={version="=1.0.229",features=["derive"]}\nserde_json="=1.0.154"\nsha2="=0.10.9"\n')
        shutil.copyfile(NATIVE/'Cargo.lock',host/'Cargo.lock')
        (host/'src/main.rs').write_text(RUST.replace('MODULE_PATH',json.dumps(str(NATIVE/'src/writing_lexical_foundation.rs'))))
        subprocess.run([args.cargo,'run','--offline','-j1','--',str(base)],cwd=host,check=True)
        result=json.loads((base/'assessment.json').read_bytes());count=sum(x['frequencyMatchedPairs'] for x in result)
        wins=sum(x['wins'] for x in result);losses=sum(x['losses'] for x in result);ties=sum(x['ties'] for x in result)
        print(json.dumps({'scope':'frequency-matched actual held lexical context discrimination, not entailment or professional writing','actualHeldTokens':sum(x['totalLexicalTokens'] for x in result),'frequencyMatchedPairs':count,'wins':wins,'losses':losses,'ties':ties,'halfTiePairAccuracy':(wins+.5*ties)/count if count else None,'baselinePairAccuracy':.5,'generalCompetenceQualified':False},sort_keys=True))
if __name__=='__main__':main()
