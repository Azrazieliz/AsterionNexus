//! Contextual discriminant trained on uncertainty-preserving ordered acoustic
//! state posteriors, never a fixed list of pronunciation exceptions. This
//! model is experimental and may not establish regional labels or identity.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;
use super::{D,Feature,Source,Model,emissions,states,logsum,finite,uint,rows};
use std::collections::BTreeMap;
const OFFSETS:[isize;5]=[-4,-2,0,2,4];const INPUT:usize=D*OFFSETS.len();const BATCH:usize=128;
fn context(frames:&[Feature],i:usize)->[f32;INPUT]{let mut out=[0.;INPUT];for (j,d) in OFFSETS.iter().enumerate(){let t=i.saturating_add_signed(*d).min(frames.len()-1);for k in 0..D{out[j*D+k]=frames[t][k]as f32;}}out}
#[derive(Clone)]pub(super) struct Net{hidden:usize,output:usize,w1:Vec<f32>,b1:Vec<f32>,w2:Vec<f32>,b2:Vec<f32>}
fn rand(s:&mut u64)->u64{*s^=*s<<13;*s^=*s>>7;*s^=*s<<17;*s}
fn weights(n:usize,scale:f32,s:&mut u64)->Vec<f32>{(0..n).map(|_|((rand(s)>>40)as f32/16777215.*2.-1.)*scale).collect()}
fn count(hidden:usize,output:usize)->Result<usize>{hidden.checked_mul(INPUT+1).and_then(|v|v.checked_add(output.checked_mul(hidden.checked_add(1)?)?)).ok_or_else(||"E_LIMIT: actual contextual acoustic architecture".into())}
impl Net{
    fn new(hidden:usize,output:usize,mut seed:u64)->Result<Self>{let _=count(hidden,output)?;if seed==0{seed=0x9e3779b97f4a7c15;}Ok(Self{hidden,output,
        w1:weights(hidden*INPUT,(6./(hidden+INPUT)as f32).sqrt(),&mut seed),b1:vec![0.;hidden],w2:weights(output*hidden,(6./(output+hidden)as f32).sqrt(),&mut seed),b2:vec![0.;output]})}
    fn forward(&self,x:&[f32;INPUT],h:&mut[f32],y:&mut[f32]){for (i,w) in self.w1.chunks_exact(INPUT).enumerate(){h[i]=(self.b1[i]+w.iter().zip(x).map(|(a,z)|a*z).sum::<f32>()).max(0.);}for(i,w)in self.w2.chunks_exact(self.hidden).enumerate(){y[i]=self.b2[i]+w.iter().zip(h.iter()).map(|(a,z)|a*z).sum::<f32>();}}
    pub(super) fn scores(&self,x:&[Feature],b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
        let values=x.len().checked_mul(self.output).ok_or("E_LIMIT: contextual acoustic score extent")?;b.reserve((values as u64).checked_mul(8).and_then(|v|v.checked_add(((self.hidden+self.output)as u64).checked_mul(4)?)).ok_or("E_LIMIT: contextual acoustic score memory")?)?;
        let mut out=Vec::with_capacity(values);let mut h=vec![0.;self.hidden];let mut y=vec![0.;self.output];let step=count(self.hidden,self.output)?as u64*4;
        for i in 0..x.len(){b.charge(step,c)?;self.forward(&context(x,i),&mut h,&mut y);let high=y.iter().copied().fold(f32::NEG_INFINITY,f32::max);let z=high+y.iter().map(|x|(x-high).exp()).sum::<f32>().ln();for p in &y{let v=(*p-z)as f64;if !v.is_finite(){return Err("E_NUMERIC: valid acoustic contextual posterior".into());}out.push(v);}}Ok(out)
    }
    pub(super) fn value(&self)->Value{json!({"policy":"asterion.voice-ordered-context-discriminant/1","hidden":self.hidden,"output":self.output,"w1":self.w1,"b1":self.b1,"w2":self.w2,"b2":self.b2,"offsets":OFFSETS})}
    pub(super) fn read(v:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if v["policy"]!="asterion.voice-ordered-context-discriminant/1"||v["offsets"]!=json!(OFFSETS){return Err("E_INTEGRITY: exact contextual acoustic model".into())}
        let hidden=uint(&v["hidden"])?;let output=uint(&v["output"])?;if hidden==0||output==0{return Err("E_SHAPE: numeric acoustic contextual architecture".into())}
        b.reserve((count(hidden,output)?as u64).checked_mul(4).ok_or("E_LIMIT: contextual acoustic tensor memory")?)?;let read=|v:&Value,n:usize,b:&mut Budget|->Result<Vec<f32>>{let r=rows(v)?;if r.len()!=n{return Err("E_SHAPE: exact contextual acoustic tensor".into())}b.charge(n as u64*4,c)?;r.iter().map(|x|{let v=finite(x)?as f32;if !v.is_finite(){return Err("E_NUMERIC: finite contextual acoustic tensor".into())}Ok(v)}).collect()};
        Ok(Self{hidden,output,w1:read(&v["w1"],hidden*INPUT,b)?,b1:read(&v["b1"],hidden,b)?,w2:read(&v["w2"],output*hidden,b)?,b2:read(&v["b2"],output,b)?})
    }
    pub(super) fn output(&self)->usize{self.output}
}
struct Posterior{states:Vec<usize>,mass:Vec<f32>}
fn posterior(row:&Source,ids:&BTreeMap<u64,usize>,m:&Model,b:&mut Budget,c:&AtomicBool)->Result<Posterior>{
    let labels=states(row,ids)?;let n=labels.len();let t=row.frames.len();let cells=n.checked_mul(t).ok_or("E_LIMIT: weak target posterior")?;b.reserve(cells as u64*4+n as u64*8)?;
    b.with_live_scope(|b|{let e=emissions(&row.frames,&labels,m,b,c)?;b.reserve(cells as u64*8+n as u64*16)?;let mut forward=vec![f64::NEG_INFINITY;cells];forward[0]=e[0];for i in 1..t{b.charge(n as u64*40,c)?;for j in 0..n{let same=forward[(i-1)*n+j];let advance=if j>0{forward[(i-1)*n+j-1]}else{f64::NEG_INFINITY};forward[i*n+j]=e[i*n+j]+logsum(same,advance);}}
        let complete=forward[cells-1];if !complete.is_finite(){return Err("E_EVIDENCE: legal ordered acoustic path".into());}let mut backward=vec![f64::NEG_INFINITY;n];backward[n-1]=0.;let mut next=backward.clone();let mut mass=vec![0.;cells];
        for i in (0..t).rev(){b.charge(n as u64*48,c)?;let mut total=0.;for j in 0..n{let w=(forward[i*n+j]+backward[j]-complete).exp().clamp(0.,1.);mass[i*n+j]=w as f32;total+=w;}if total<=0.{return Err("E_NUMERIC: complete posterior frame mass".into())}for j in 0..n{mass[i*n+j]/=total as f32;}
            if i>0{for j in 0..n{let same=e[i*n+j]+backward[j];let advance=if j+1<n{e[i*n+j+1]+backward[j+1]}else{f64::NEG_INFINITY};next[j]=logsum(same,advance);}std::mem::swap(&mut backward,&mut next);}}
        Ok(Posterior{states:labels,mass})})
}
struct Adam{g:Vec<f32>,m:Vec<f32>,v:Vec<f32>}
impl Adam{fn new(n:usize)->Self{Self{g:vec![0.;n],m:vec![0.;n],v:vec![0.;n]}}
    fn update(&mut self,w:&mut[f32],n:usize,rate:f32,t:u32){let k1=1.-0.9f32.powi(t.min(i32::MAX as u32)as i32);let k2=1.-0.999f32.powi(t.min(i32::MAX as u32)as i32);for i in 0..w.len(){let g=self.g[i]/n as f32;self.m[i]=0.9*self.m[i]+0.1*g;self.v[i]=0.999*self.v[i]+0.001*g*g;w[i]-=rate*(self.m[i]/k1)/((self.v[i]/k2).sqrt()+1e-8);self.g[i]=0.;}}
}
pub(super) fn train(fit:&[Source],ids:&BTreeMap<u64,usize>,m:&Model,config:&Value,b:&mut Budget,c:&AtomicBool)->Result<Net>{
    let hidden=uint(&config["hiddenWidth"])?;let epochs=uint(&config["epochs"])?;let rate=finite(&config["learningRate"])?as f32;let mut seed=config["seed"].as_u64().ok_or("E_MODEL: deterministic contextual acoustic initialization")?;if seed==0{seed=0x9e3779b97f4a7c15;}
    let output=ids.len().checked_mul(2).ok_or("E_LIMIT: actual contextual classes")?;if hidden==0||epochs==0||!rate.is_finite()||rate<=0.||rate>=1.{return Err("E_MODEL: effective contextual acoustic training control".into());}
    let n=count(hidden,output)?;b.reserve((n as u64).checked_mul(4).ok_or("E_LIMIT: contextual acoustic parameters")?)?;
    b.with_live_scope(|b|{let frames=fit.iter().try_fold(0usize,|at,row|at.checked_add(row.frames.len()).ok_or("E_LIMIT: contextual training frame roster"))?;
        b.reserve((n as u64).checked_mul(12).and_then(|v|v.checked_add((frames as u64).checked_mul(16)?)).and_then(|v|v.checked_add(((hidden+output)as u64).checked_mul(16)?)).ok_or("E_LIMIT: contextual acoustic optimizer memory")?)?;
        let mut net=Net::new(hidden,output,seed)?;let mut targets=Vec::new();let mut order=Vec::with_capacity(frames);for(i,row)in fit.iter().enumerate(){targets.push(posterior(row,ids,m,b,c)?);for t in 0..row.frames.len(){order.push((i,t));}}
        let(mut a1,mut a2,mut a3,mut a4)=(Adam::new(net.w1.len()),Adam::new(net.b1.len()),Adam::new(net.w2.len()),Adam::new(net.b2.len()));let mut h=vec![0.;hidden];let mut y=vec![0.;output];let mut dh=vec![0.;hidden];let mut clock=0u32;
        for _ in 0..epochs{for i in (1..order.len()).rev(){b.charge(6,c)?;let j=(rand(&mut seed)as usize)%(i+1);order.swap(i,j);}for batch in order.chunks(BATCH){
            for &(s,t)in batch{b.charge(n as u64*12,c)?;let x=context(&fit[s].frames,t);net.forward(&x,&mut h,&mut y);let high=y.iter().copied().fold(f32::NEG_INFINITY,f32::max);let total=y.iter_mut().map(|v|{*v=(*v-high).exp();*v}).sum::<f32>();if !total.is_finite()||total<=0.{return Err("E_NUMERIC: fitted acoustic contextual softmax".into());}for v in &mut y{*v/=total;}
                let target=&targets[s];let width=target.states.len();for(j,&state)in target.states.iter().enumerate(){y[state]-=target.mass[t*width+j];}dh.fill(0.);for(i,&g)in y.iter().enumerate(){a4.g[i]+=g;let at=i*hidden;for k in 0..hidden{a3.g[at+k]+=g*h[k];dh[k]+=g*net.w2[at+k];}}for i in 0..hidden{let g=if h[i]>0.{dh[i]}else{0.};a2.g[i]+=g;let at=i*INPUT;for k in 0..INPUT{a1.g[at+k]+=g*x[k];}}}
            b.charge(n as u64*30,c)?;clock=clock.saturating_add(1);a1.update(&mut net.w1,batch.len(),rate,clock);a2.update(&mut net.b1,batch.len(),rate,clock);a3.update(&mut net.w2,batch.len(),rate,clock);a4.update(&mut net.b2,batch.len(),rate,clock);}}
        if net.w1.iter().chain(&net.b1).chain(&net.w2).chain(&net.b2).any(|x|!x.is_finite()){return Err("E_NUMERIC: finite contextual fitted model".into());}Ok(net)})
}
