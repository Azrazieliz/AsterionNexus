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
pub(crate) const MATCHED:&str="asterion.k04-coarse-matched-detail/1";
pub(crate) struct DetailCorrection{pub high:Vec<f64>,pub observed:u64,pub changed:u64}
/// Apply the same observed coarse-domain residual law used by native
/// original surveys. The learned candidate is the signal, not the earlier
/// already-detailed parent; parent alpha is only the exact visible support.
/// Do not add the predicted residual a second time when it already exists.
pub(crate) fn matched_detail(predictor:&Predictor,values:&[Value],parent:&[u8],w:usize,h:usize,strength:f64,b:&mut Budget<'_>)->Result<DetailCorrection>{
    let n=w.checked_mul(h).ok_or("E_LIMIT: actual matched K04 detail area")?;
    if [w,h].contains(&0)||n.checked_mul(4)!=Some(parent.len())||
        (n.checked_mul(3)!=Some(values.len())&&n.checked_mul(4)!=Some(values.len()))||!predictor.check()||
        !strength.is_finite()||!(0.0..=1.0).contains(&strength){return Err("E_SHAPE: actual matched K04 fine detail".into());}
    let mut high=vec![0.;n];let mut observed=0;let mut changed=0;
    if strength==0.||w<9||h<9{return Ok(DetailCorrection{high,observed,changed})}
    let rgb=|i:usize|->Result<[f64;3]>{
        let mut rgb=[0.;3];for k in 0..3{rgb[k]=(values[k*n+i].as_f64().filter(|x|x.is_finite()).ok_or("E_NUMERIC: actual matched K04 proposal sample")?.clamp(-1.,1.)+1.)*0.5;}Ok(rgb)
    };
    let alpha=|i:usize|f64::from(parent[i*4+3])/255.;
    let mut luminance=vec![0.;n];
    for i in 0..n{if i%2048==0{b.check()?;}if alpha(i)>0.{let p=rgb(i)?;luminance[i]=0.2126*p[0]+0.7152*p[1]+0.0722*p[2];}}
    b.charge((n as u64).checked_mul(64).ok_or("E_LIMIT: actual K04 coarse observation")?,0)?;
    let mut smooth=vec![f64::NAN;n];
    // The original study's binomial 3x3 filter. Never fabricate a
    // neighboring pixel beyond a tile; overlapping windows own interiors.
    for y in 1..h-1{b.check()?;for x in 1..w-1{
        let(mut sum,mut weight)=(0.,0.);
        for (dy,wy) in [(-1isize,1.),(0,2.),(1,1.)]{for(dx,wx)in[(-1isize,1.),(0,2.),(1,1.)]{
            let i=(y as isize+dy)as usize*w+(x as isize+dx)as usize;
            let k=alpha(i)*wy*wx;sum+=k*luminance[i];weight+=k;
        }}
        if weight>0.{smooth[y*w+x]=sum/weight.max(1e-12);}
    }}
    let mut correction=vec![0.;n];let mut supported=vec![false;n];
    for y in 2..h-2{b.check()?;for x in 2..w-2{
        let i=y*w+x;if alpha(i)==0.{continue}
        let at=|dx:isize,dy:isize|smooth[(y as isize+dy)as usize*w+(x as isize+dx)as usize];
        if (-1..=1).any(|dy|(-1..=1).any(|dx|!at(dx,dy).is_finite())){continue}
        let Some(predicted)=predictor.predict(at)else{continue};
        let existing=luminance[i]-smooth[i];let p=rgb(i)?;
        // Equal channel shift preserves the decoded proposal's chroma;
        // the feasible interval comes from its actual RGB code, not a
        // fixed sharpening allowance. No candidate may add detail twice.
        let minimum=p.into_iter().fold(1.,f64::min);let maximum=p.into_iter().fold(0.,f64::max);
        correction[i]=(strength*(predicted-existing)).clamp(-minimum,1.-maximum)*255.;
        supported[i]=true;observed+=1;
    }}
    b.charge((n as u64).checked_mul(128).ok_or("E_LIMIT: matched K04 local residual")?,0)?;
    // Add HP(Correction) to HP(Decoded)-HP(Parent), exactly as though the
    // decoded proposal itself had been corrected before the existing
    // 5x5 alpha-aware fine compositor. Do not import a new light field.
    let kernel=[(-2isize,1.),(-1,4.),(0,6.),(1,4.),(2,1.)];
    for y in 4..h-4{b.check()?;for x in 4..w-4{
        let i=y*w+x;if !supported[i]{continue}
        let(mut sum,mut mass)=(0.,0.);
        for (dy,wy) in kernel{for(dx,wx)in kernel{
            let j=(y as isize+dy)as usize*w+(x as isize+dx)as usize;
            let weight=alpha(j)*wy*wx/256.;sum+=weight*correction[j];mass+=weight;
        }}
        if mass>0.{high[i]=correction[i]-sum/mass;changed+=u64::from(high[i]!=0.);}
    }}
    Ok(DetailCorrection{high,observed,changed})
}
pub(crate) struct ChromaticCorrection{pub high:Vec<[f64;3]>,pub observed:u64,pub changed:u64}
/// Exact inverse opponent direction with zero luminance. Apply one common
/// gamut admission factor so neither hue axis can invent a light change.
fn opponent_delta(rgb:[f64;3],op:[f64;2])->[f64;3]{
    let rg=2.*op[0];let bg=2.*op[1];let green= -0.2126*rg-0.0722*bg;
    let d=[green+rg,green,green+bg];
    let gain=(0..3).map(|k|if d[k]>0.{(1.-rgb[k])/d[k]}else if d[k]<0.{-rgb[k]/d[k]}else{1.}).fold(1.,f64::min).clamp(0.,1.);
    d.map(|v|v*gain)
}
pub(crate) fn matched_chromatic(predictor:&ChromaticPredictor,values:&[Value],parent:&[u8],w:usize,h:usize,strength:f64,b:&mut Budget<'_>)->Result<ChromaticCorrection>{
    let n=w.checked_mul(h).ok_or("E_LIMIT: matched chromatic detail area")?;
    if [w,h].contains(&0)||n.checked_mul(4)!=Some(parent.len())||(n.checked_mul(3)!=Some(values.len())&&n.checked_mul(4)!=Some(values.len()))||
        !predictor.check()||!strength.is_finite()||!(0.0..=1.0).contains(&strength){return Err("E_SHAPE: actual K04 chromatic detail".into());}
    let mut high=vec![[0.;3];n];let mut observed=0;let mut changed=0;
    if strength==0.||w<9||h<9{return Ok(ChromaticCorrection{high,observed,changed})}
    let rgb=|i:usize|->Result<[f64;3]>{let mut p=[0.;3];for k in 0..3{p[k]=(values[k*n+i].as_f64().filter(|v|v.is_finite()).ok_or("E_NUMERIC: actual opponent proposal")?.clamp(-1.,1.)+1.)*0.5;}Ok(p)};
    let alpha=|i:usize|f64::from(parent[i*4+3])/255.;
    let mut signal=vec![[0.;2];n];let mut coarse=vec![[f64::NAN;2];n];
    b.charge((n as u64).checked_mul(128).ok_or("E_LIMIT: matched chromatic coarse observation")?,0)?;
    for i in 0..n{if i%2048==0{b.check()?;}if alpha(i)>0.{signal[i]=opponent(rgb(i)?);}}
    for y in 1..h-1{b.check()?;for x in 1..w-1{
        let(mut sum,mut weight)=([0.;2],0.);
        for (dy,wy) in [(-1isize,1.),(0,2.),(1,1.)]{for(dx,wx)in[(-1isize,1.),(0,2.),(1,1.)]{
            let i=(y as isize+dy)as usize*w+(x as isize+dx)as usize;let k=alpha(i)*wy*wx;
            for c in 0..2{sum[c]+=k*signal[i][c];}weight+=k;
        }}
        if weight>0.{coarse[y*w+x]=sum.map(|v|v/weight.max(1e-12));}
    }}
    let mut correction=vec![[0.;3];n];let mut supported=vec![false;n];
    for y in 2..h-2{b.check()?;for x in 2..w-2{
        let i=y*w+x;if alpha(i)==0.{continue}
        let mut proposed=[0.;2];let mut any=false;
        for k in 0..2{let Some(p)=&predictor.opponents[k]else{continue};
            let at=|dx:isize,dy:isize|coarse[(y as isize+dy)as usize*w+(x as isize+dx)as usize][k];
            if (-1..=1).any(|dy|(-1..=1).any(|dx|!at(dx,dy).is_finite())){continue}
            let Some(target)=p.predict(at)else{continue};
            proposed[k]=strength*(target-(signal[i][k]-coarse[i][k]));any=true;
        }
        if any{correction[i]=opponent_delta(rgb(i)?,proposed).map(|v|255.*v);supported[i]=true;observed+=1;}
    }}
    b.charge((n as u64).checked_mul(256).ok_or("E_LIMIT: matched chromatic fine residual")?,0)?;
    let kernel=[(-2isize,1.),(-1,4.),(0,6.),(1,4.),(2,1.)];
    for y in 4..h-4{b.check()?;for x in 4..w-4{
        let i=y*w+x;if !supported[i]{continue}let(mut sum,mut mass)=([0.;3],0.);
        for (dy,wy) in kernel{for(dx,wx)in kernel{let j=(y as isize+dy)as usize*w+(x as isize+dx)as usize;
            let weight=alpha(j)*wy*wx/256.;for k in 0..3{sum[k]+=weight*correction[j][k];}mass+=weight;
        }}
        if mass>0.{high[i]=std::array::from_fn(|k|correction[i][k]-sum[k]/mass);changed+=u64::from(high[i].iter().any(|v|*v!=0.));}
    }}
    Ok(ChromaticCorrection{high,observed,changed})
}
pub(crate) fn fit(rows:&[Value],indices:impl Iterator<Item=usize>,prior:Option<&Predictor>,b:&mut Budget<'_>)->Result<(Option<Predictor>,Value)>{
    let indices=indices.collect::<Vec<_>>();
    // The designated final source is a real, separate control. Missing
    // moments cannot silently promote the previous teaching source to it.
    if indices.last().is_none_or(|&i|rows[i].get("lift").is_none()){
        return Ok((prior.cloned(),json!({"state":"heldout-moments-unavailable","directions":[],"distinct":0})))
    }
    let mut studies=Vec::<Moments>::new();
    for index in indices{
        if let Some(m)=rows[index].get("lift"){
            b.charge(16384,0)?;
            studies.push(serde_json::from_value(m.clone())?);
        }
    }
    fit_moments(studies,prior,b)
}
pub(crate) const CHROMATIC:&str="asterion.k04-opponent-detail/1";
#[derive(Clone,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct ChromaticPredictor{opponents:[Option<Predictor>;2]}
impl ChromaticPredictor{
    pub(crate) fn check(&self)->bool{self.opponents.iter().flatten().all(Predictor::check)&&self.opponents.iter().any(Option::is_some)}
}
pub(crate) fn opponent(rgb:[f64;3])->[f64;2]{[(rgb[0]-rgb[1]+1.)*0.5,(rgb[2]-rgb[1]+1.)*0.5]}
/// Each distinct original votes once. Both opponent axes use the exact
/// same held-out law selection and retained operator non-regression as
/// luminance; older sources never supply fabricated chromatic statistics.
pub(crate) fn fit_chromatic(rows:&[Value],indices:&[usize],prior:Option<&ChromaticPredictor>,b:&mut Budget<'_>)->Result<(Option<ChromaticPredictor>,Value)>{
    if indices.last().is_none_or(|&i|rows[i].get("chromaLift").is_none()){
        return Ok((prior.cloned(),json!({"schema":CHROMATIC,"state":"heldout-moments-unavailable"})))
    }
    let mut studies:[Vec<Moments>;2]=[Vec::new(),Vec::new()];
    for &i in indices{if let Some(raw)=rows[i].get("chromaLift"){
        b.charge(32768,0)?;let [a,z]:[Moments;2]=serde_json::from_value(raw.clone())?;studies[0].push(a);studies[1].push(z);
    }}
    let [a,z]=studies;
    let (a,ar)=fit_moments(a,prior.and_then(|p|p.opponents[0].as_ref()),b)?;
    let (z,zr)=fit_moments(z,prior.and_then(|p|p.opponents[1].as_ref()),b)?;
    let report=json!({"schema":CHROMATIC,"redGreen":ar,"blueGreen":zr,"actualDistinctSourceStatistics":true});
    Ok(((a.is_some()||z.is_some()).then_some(ChromaticPredictor{opponents:[a,z]}),report))
}
/// Earlier withheld originals never re-enter fitting. Measure a proposed
/// kernel directly on their retained complete sufficient statistics and
/// compare against the exact prior kernel (or the neutral unmodified law).
pub(crate) fn retained_controls(rows:&[&Value],old:Option<&Predictor>,next:Option<&Predictor>,
    old_color:Option<&ChromaticPredictor>,next_color:Option<&ChromaticPredictor>,b:&mut Budget<'_>)->Result<(bool,Value)>{
    let mut safe=true;let mut records=Vec::new();
    for row in rows{
        b.charge(4096,0)?;let mut checks=Vec::new();
        let mut compare=|channel:&str,raw:&Moments,old:Option<&Predictor>,next:Option<&Predictor>|->Result<()>{
            for axis in 0..4{
                let m=unpack(&raw[axis])?;
                if m[6][6]<=1e-10{continue}
                let a=old.and_then(|law|law.filters[axis]).unwrap_or([0.;6]);
                let z=next.and_then(|law|law.filters[axis]).unwrap_or([0.;6]);
                let prior=loss(&m,&a);let proposed=loss(&m,&z);
                let pass=proposed.is_finite()&&proposed>=-1e-10&&proposed<=prior+1e-12;
                safe&=pass;
                checks.push(json!({"channel":channel,"axis":axis,"priorMse":prior,"candidateMse":proposed,"nonRegressing":pass}));
            }
            Ok(())
        };
        if let Some(raw)=row.get("lift"){
            let m:Moments=serde_json::from_value(raw.clone())?;compare("luminance",&m,old,next)?;
        }
        if let Some(raw)=row.get("chromaLift"){
            let m:[Moments;2]=serde_json::from_value(raw.clone())?;
            for i in 0..2{compare(if i==0{"red-green"}else{"blue-green"},&m[i],
                old_color.and_then(|v|v.opponents[i].as_ref()),next_color.and_then(|v|v.opponents[i].as_ref()))?;}
        }
        records.push(json!({"sha256":row["sha256"],"comparisons":checks}));
    }
    Ok((safe,json!(records)))
}
// Each full source contributes equally in the fit, and source-specific
// validation subtracts that source's sufficient statistics rather than
// decoding or replaying the source.  This makes assessment of a proposed
// kernel on unfamiliar works linear in the number of sources.
fn source_normalized(m:&Matrix)->Option<Matrix>{
    let energy=m[6][6];
    (energy>1e-10).then(||std::array::from_fn(|i|std::array::from_fn(|j|m[i][j]/energy)))
}
fn leave_one_out(fit:&Matrix,works:&[Matrix],ridge:f64,baseline:&Kernel,b:&mut Budget<'_>)->Result<Option<(f64,usize)>>{
    if works.len()<2{return Ok(None)}
    let mut total=0.;let mut improved=0usize;
    for m in works{
        b.charge(6144,0)?;
        let other:Matrix=std::array::from_fn(|i|std::array::from_fn(|j|fit[i][j]-m[i][j]));
        let Some(kernel)=solve(&other,ridge)else{return Ok(None)};
        let before=loss(m,baseline);
        let after=loss(m,&kernel);
        if !after.is_finite()||after < -1e-10||after>before+1e-10{return Ok(None)}
        total+=after.max(0.);
        if after+1e-10<before{improved+=1;}
    }
    Ok((improved>0).then_some((total/works.len()as f64,improved)))
}
fn fit_moments(studies:Vec<Moments>,prior:Option<&Predictor>,b:&mut Budget<'_>)->Result<(Option<Predictor>,Value)>{
    let mut report=json!({"distinct":studies.len(),"directions":[]});
    if studies.len()<3{return Ok((prior.cloned(),report))}
    let mut filters=[None;4];
    for axis in 0..4{
        b.charge(200000+studies.len()as u64*8192,0)?;
        let mut matrices=Vec::new();
        for row in &studies{matrices.push(unpack(&row[axis])?);}
        let hold=matrices.pop().ok_or("E_INCOMPLETE: detail confirmation")?;
        let normalized=matrices.iter().filter_map(source_normalized).collect::<Vec<_>>();
        let mut fit=[[0.;7];7];let works=normalized.len();
        for m in &normalized{for i in 0..7{for j in 0..7{fit[i][j]+=m[i][j];}}}
        let inherited=prior.and_then(|m|m.filters[axis]);
        let old=inherited.unwrap_or([0.;6]);
        let mut chosen=inherited;
        let mut best=loss(&hold,&old);
        let mut decision=if chosen.is_some(){"retained"}else{"insufficient"};
        let mut generalization=Value::Null;
        if hold[6][6]>1e-10&&works>=2{
            // A conflicting new source can be retained as an observation,
            // but must not erase a previously usable direction.
            // Select the learning regularizer entirely from the fitting
            // sources' out-of-source predictions, never from the final
            // control. The final control can only veto the frozen choice.
            let mut candidates=Vec::new();
            for ridge in [0.001,0.01,0.1]{
                let Some((cv,gains))=leave_one_out(&fit,&normalized,ridge,&old,b)?else{continue};
                let Some(kernel)=solve(&fit,ridge)else{continue};
                // Previous fit originals are not a generalization test;
                // they remain a per-original nonregression requirement.
                if matrices.iter().any(|m|loss(m,&kernel)>loss(m,&old)+1e-12){continue}
                candidates.push((cv,gains,ridge,kernel));
            }
            candidates.sort_by(|x,y|x.0.total_cmp(&y.0).then_with(||x.2.total_cmp(&y.2)));
            if let Some((cv,gains,ridge,kernel))=candidates.first(){
                let candidate_loss=loss(&hold,kernel);
                let pass=candidate_loss.is_finite()&&candidate_loss>=-1e-10&&candidate_loss+1e-12<best&&candidate_loss+1e-12<hold[6][6];
                generalization=json!({"policy":"source-balanced-leave-one-work-out/1",
                    "selectionWorks":works,"improvedSelectionWorks":gains,"meanNormalizedHeldWorkMse":cv,
                    "ridge":ridge,"finalControlConsumedBySelection":false,"finalControlMse":candidate_loss,"finalControlPassed":pass});
                if pass{chosen=Some(*kernel);best=candidate_loss.max(0.);decision="updated";}
                else if inherited.is_none(){decision="conflicting";}
            }else if inherited.is_none(){decision="conflicting";}
        }
        filters[axis]=chosen;
        report["directions"].as_array_mut().unwrap().push(json!({"axis":axis,"decision":decision,
            "unmodifiedMse":hold[6][6],"priorMse":loss(&hold,&old),"selectedMse":best,"fitWorks":works,
            "generalization":generalization}));
    }
    report["active"]=json!(filters.iter().flatten().count());
    Ok((filters.iter().any(Option::is_some).then_some(Predictor{filters}),report))
}

#[cfg(test)]mod matched_tests{
    use super::*;
    #[test]fn withheld_work_cannot_choose_regularization_or_override_conflicting_fit_sources()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:200_000_000,..Default::default()},&cancel);
        // All fitting works observe a consistent detail relation. The
        // final control may establish or reject it, but cannot select a
        // different regularizer. Opposing teaching relations are not
        // conflated with a universal treatment.
        let make=|scale:f64,offset:usize|->Moments{
            let mut m=[[0.;28];4];
            for i in 0..192{
                let at=|dx:isize,dy:isize|((i*37+(dx+1)as usize*17+(dy+1)as usize*29+offset)%101)as f64/100.;
                let (_,f)=features(at);
                observe(&mut m,at,at(0,0)+scale*f[0],1./192.);
            }
            m
        };
        let a=make(0.3,1);let z=make(0.3,11);
        let (_,yes)=fit_moments(vec![a,z,make(0.3,31)],None,&mut b)?;
        let (_,no)=fit_moments(vec![a,z,make(-0.3,31)],None,&mut b)?;
        let yes=yes["directions"].as_array().unwrap();let no=no["directions"].as_array().unwrap();
        assert!(yes.iter().zip(no).any(|(y,n)|y["generalization"]["finalControlPassed"]==true&&n["generalization"]["finalControlPassed"]==false));
        for (y,n) in yes.iter().zip(no){assert_eq!(y["generalization"]["ridge"],n["generalization"]["ridge"]);}
        let (_,conflict)=fit_moments(vec![a,make(-0.3,11),make(0.3,31)],None,&mut b)?;
        assert_eq!(conflict["active"],0);
        Ok(())
    }

    #[test]fn coarse_matched_style_corrects_only_actual_remaining_proposal_detail_and_respects_hidden_support()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let(w,h)=(13,11);let n=w*h;let center=5*w+6;
        let predictor=Predictor{filters:[Some([0.;6]);4]};
        let mut parent=vec![255u8;n*4];
        let mut values=vec![json!(0.);n*3];
        // An already flat proposal satisfies the zero missing-detail law.
        let flat=matched_detail(&predictor,&values,&parent,w,h,1.,&mut b)?;
        assert!(flat.high.iter().all(|x|x.abs()<1e-10));
        // The predictor is zero, but the actual proposal has too much
        // local residual. It now receives a real corrective negative
        // high-frequency contribution; blindly adding a predicted zero
        // as the old compositor did would leave the excess untouched.
        for k in 0..3{values[k*n+center]=json!(1.);}
        let corrected=matched_detail(&predictor,&values,&parent,w,h,1.,&mut b)?;
        assert!(corrected.high[center]<0.&&corrected.changed>0&&corrected.observed>=corrected.changed);
        assert!(corrected.high[..4*w].iter().all(|x|*x==0.));
        let half=matched_detail(&predictor,&values,&parent,w,h,0.5,&mut b)?;
        assert!((half.high[center]-corrected.high[center]*0.5).abs()<1e-9);
        let hidden=center+1;parent[hidden*4+3]=0;
        let before=matched_detail(&predictor,&values,&parent,w,h,1.,&mut b)?;
        for k in 0..3{values[k*n+hidden]=json!(-1.);}
        let after=matched_detail(&predictor,&values,&parent,w,h,1.,&mut b)?;
        assert_eq!(before.high,after.high);assert_eq!(after.high[hidden],0.);
        let disabled=matched_detail(&predictor,&values,&parent,w,h,0.,&mut b)?;
        assert_eq!(disabled.observed,0);assert!(disabled.high.iter().all(|x|*x==0.));
        Ok(())
    }
}

#[cfg(test)]mod chromatic_tests{
    use super::*;
    #[test]fn distinct_original_opponent_statistics_fit_actual_heldout_law()->Result<()>{
        let stop=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:200_000_000,..Default::default()},&stop);
        let mut rows=Vec::new();
        for source in 0..3{
            let mut moments=[[[0.;28];4];2];
            for axis in 0..2{for i in 0..192{
                let at=|dx:isize,dy:isize|((i*37+(dx+1)as usize*17+(dy+1)as usize*29+source*11+axis*7)%101)as f64/100.;
                let (_,f)=features(at);let y=at(0,0)+0.3*f[0];
                observe(&mut moments[axis],at,y,1./192.);
            }}
            rows.push(json!({"chromaLift":moments}));
        }
        let (law,report)=fit_chromatic(&rows,&[0,1,2],None,&mut b)?;
        let law=law.expect("actual independent color residual law");
        assert!(law.check());assert_eq!(report["redGreen"]["distinct"],3);assert_eq!(report["blueGreen"]["distinct"],3);
        assert!([&report["redGreen"],&report["blueGreen"]].iter().any(|row|row["directions"].as_array().unwrap().iter().any(|v|
            v["selectedMse"].as_f64().unwrap()<v["unmodifiedMse"].as_f64().unwrap())));
        Ok(())
    }
    #[test]fn actual_chromatic_detail_correction_is_luminance_null_and_never_reads_hidden_color()->Result<()>{
        let stop=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let(w,h)=(13,11);let n=w*h;let center=5*w+6;
        let law=ChromaticPredictor{opponents:[Some(Predictor{filters:[Some([0.;6]);4]}),Some(Predictor{filters:[Some([0.;6]);4]})]};
        let mut parent=vec![255u8;n*4];let mut values=vec![json!(0.);n*3];
        // Constant luminance but a true local red/green opponent excess.
        let delta=opponent_delta([0.5;3],[0.2,0.]);
        for k in 0..3{values[k*n+center]=json!(2.*delta[k]);}
        let result=matched_chromatic(&law,&values,&parent,w,h,1.,&mut b)?;
        assert!(result.changed>0&&result.high[center][0]<0.);
        assert!(result.high.iter().all(|p|(p[0]*0.2126+p[1]*0.7152+p[2]*0.0722).abs()<1e-10));
        let hidden=center+1;parent[4*hidden+3]=0;
        let before=matched_chromatic(&law,&values,&parent,w,h,1.,&mut b)?;
        for k in 0..3{values[k*n+hidden]=json!(1.);}
        let after=matched_chromatic(&law,&values,&parent,w,h,1.,&mut b)?;
        assert_eq!(before.high,after.high);assert_eq!(after.high[hidden],[0.;3]);
        Ok(())
    }
}
