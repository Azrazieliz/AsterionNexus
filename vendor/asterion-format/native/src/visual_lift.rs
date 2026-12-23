//! Infer missing luminance detail conditional on a coarse observation.
//! Each source contributes a compact normal matrix, including target
//! energy. This lets a later revision re-evaluate a previous operator on
//! the same signal without replaying or publishing the source pixels.
use crate::{operative::Budget,Result};
use serde_json::{json,Value};

pub(crate) type Moments=[[f64;28];4];
type Matrix=[[f64;7];7];
type Kernel=[f64;6];

#[derive(Clone,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Predictor{
    filters:[Option<Kernel>;4]
}
fn features(at:impl Fn(isize,isize)->f64)->(usize,Kernel){
    let c=at(0,0);
    let (l,r,u,d)=(at(-1,0),at(1,0),at(0,-1),at(0,1));
    let (dx,dy)=(r-l,d-u);
    let axis=if dx.abs()>2.*dy.abs(){0}else if dy.abs()>2.*dx.abs(){1}else if dx*dy<0.{2}else{3};
    let (a,z)=(c-(r+l)*0.5,c-(u+d)*0.5);
    let cross=(at(-1,-1)+at(1,1)-at(1,-1)-at(-1,1))*0.25;
    let (g,h)=(dx.abs(),dy.abs());
    (axis,[a,z,cross,(a+z)*(g+h),(a-z)*(g-h),(a+z)*(2.*c-1.)])
}
pub(crate) fn observe(m:&mut Moments,v:impl Fn(isize,isize)->f64,y:f64,weight:f64){
    let (k,x)=features(&v);
    let y=y-v(0,0);
    let row=[x[0],x[1],x[2],x[3],x[4],x[5],y];
    let mut slot=0;
    for i in 0..7{for j in i..7{m[k][slot]+=weight*row[i]*row[j];slot+=1;}}
}
fn solve(m:&Matrix,penalty:f64)->Option<Kernel>{
    let mut a=*m;
    let trace=(0..6).map(|i|m[i][i]).sum::<f64>();
    if trace<=1e-10{return None}
    for i in 0..6{a[i][i]+=trace*penalty;}
    for i in 0..6{
        let d=a[i][i];
        if d<=1e-14{return None}
        for j in i..7{a[i][j]/=d}
        let pivot=a[i];
        for (r,row) in a[..6].iter_mut().enumerate(){
            if i==r{continue}
            let scale=row[i];
            for j in i..7{row[j]-=scale*pivot[j]}
        }
    }
    let kernel=std::array::from_fn(|i|a[i][6]);
    valid(&kernel).then_some(kernel)
}
fn valid(kernel:&Kernel)->bool{kernel.iter().all(|v|v.is_finite()&&v.abs()<=8.)}
fn loss(m:&Matrix,k:&Kernel)->f64{
    let mut err=m[6][6];
    for i in 0..6{
        err-=2.*k[i]*m[i][6];
        for j in 0..6{err+=k[i]*k[j]*m[i][j];}
    }
    err
}
fn unpack(row:&[f64;28])->Result<Matrix>{
    let mut m=[[0.;7];7];let mut k=0;
    for i in 0..7{for j in i..7{
        let v=row[k];k+=1;
        if !v.is_finite()||v.abs()>16.||(i==j&&v<0.){return Err("E_INTEGRITY: detail moments".into())}
        m[i][j]=v;m[j][i]=v;
    }}
    for i in 0..7{for j in 0..i{
        if m[i][j]*m[i][j]>m[i][i]*m[j][j]+1e-12{return Err("E_INTEGRITY: invalid detail correlation".into())}
    }}
    Ok(m)
}
impl Predictor{
    pub(crate) fn check(&self)->bool{self.filters.iter().flatten().all(valid)}
    pub(crate) fn predict(&self,v:impl Fn(isize,isize)->f64)->Option<f64>{
        let (axis,x)=features(v);
        self.filters[axis].map(|kernel|kernel.iter().zip(x).map(|(a,b)|a*b).sum::<f64>())
    }
}
pub(crate) fn fit(rows:&[Value],indices:impl Iterator<Item=usize>,prior:Option<&Predictor>,b:&mut Budget<'_>)->Result<(Option<Predictor>,Value)>{
    let mut studies=Vec::<Moments>::new();
    for index in indices{
        if let Some(m)=rows[index].get("lift"){
            b.charge(16384,0)?;
            studies.push(serde_json::from_value(m.clone())?);
        }
    }
    let mut report=json!({"distinct":studies.len(),"directions":[]});
    if studies.len()<3{return Ok((prior.cloned(),report))}
    let mut filters=[None;4];
    for axis in 0..4{
        b.charge(200000+studies.len()as u64*8192,0)?;
        let mut matrices=Vec::new();
        for row in &studies{matrices.push(unpack(&row[axis])?);}
        let hold=matrices.pop().ok_or("E_INCOMPLETE: detail confirmation")?;
        let mut fit=[[0.;7];7];
        let mut works=0;
        for m in &matrices{
            if m[6][6]<=1e-10{continue}
            for i in 0..7{for j in 0..7{fit[i][j]+=m[i][j]/m[6][6];}}
            works+=1;
        }
        let inherited=prior.and_then(|m|m.filters[axis]);
        let mut chosen=inherited;
        let old=inherited.unwrap_or([0.;6]);
        let mut best=loss(&hold,&old);
        let mut decision=if chosen.is_some(){"retained"}else{"insufficient"};
        if hold[6][6]>1e-10&&works>=2{
            if best>hold[6][6]{chosen=None;best=hold[6][6];decision="conflicting";}
            for ridge in [0.001,0.01,0.1]{
                let Some(candidate)=solve(&fit,ridge)else{continue};
                let error=loss(&hold,&candidate);
                if error<0.||error>=best{continue}
                // The selection example must improve, and no earlier
                // distinct work may regress against the current operator.
                if matrices.iter().any(|m|loss(m,&candidate)>loss(m,&old)+1e-12){continue}
                chosen=Some(candidate);best=error;decision="updated";
            }
        }
        filters[axis]=chosen;
        report["directions"].as_array_mut().unwrap().push(json!({"axis":axis,"decision":decision,
            "unmodifiedMse":hold[6][6],"priorMse":loss(&hold,&old),"selectedMse":best,"fitWorks":works}));
    }
    report["active"]=json!(filters.iter().flatten().count());
    Ok((filters.iter().any(Option::is_some).then_some(Predictor{filters}),report))
}
