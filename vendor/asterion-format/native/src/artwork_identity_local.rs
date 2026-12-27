//! Reciprocal local correspondences in actual acquired encoder features.
//! No reference pixel, coordinate, named part or pose is copied. A parent
//! location receives only a direction corroborated by independent views.
use crate::{Result,operative::Budget};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use super::Moments;
pub(super) const SCHEMA:&str="asterion.artwork-k01-local-latent-consensus/1";
#[derive(Clone,Debug)]
pub(crate) struct LocalMap{c:usize,w:usize,h:usize,values:Vec<f64>,support:Vec<f64>,moments:Moments}
impl LocalMap{
    pub fn read(latent:&Value,alpha:&[f32],w:usize,h:usize,moments:Moments,b:&mut Budget<'_>)->Result<Self>{
        let [1,c,lh,lw]:[usize;4]=serde_json::from_value(latent["shape"].clone())?else{return Err("E_SHAPE: actual K01 local features".into());};
        let cells=lw.checked_mul(lh).filter(|n|*n>0).ok_or("E_LIMIT: actual K01 local feature extent")?;
        if c==0||w==0||h==0||alpha.len()!=w.checked_mul(h).ok_or("E_LIMIT: actual local K01 support")?||
            moments.mean.len()!=c||moments.spread.len()!=c{return Err("E_SHAPE: actual local K01 feature support".into());}
        let mut support=vec![0.;cells];
        for y in 0..lh{b.check()?;for x in 0..lw{
            let(x0,x1,y0,y1)=(x*w/lw,((x+1)*w).div_ceil(lw).min(w),y*h/lh,((y+1)*h).div_ceil(lh).min(h));let mut sum=0.;
            for yy in y0..y1{for xx in x0..x1{let a=alpha[yy*w+xx];if !a.is_finite()||!(0.0..=1.0).contains(&a){return Err("E_NUMERIC: actual local K01 alpha".into());}sum+=a as f64;}}
            support[y*lw+x]=sum/((x1-x0)*(y1-y0))as f64;
        }}
        let values=latent["values"].as_array().filter(|v|cells.checked_mul(c)==Some(v.len())).ok_or("E_SHAPE: actual local K01 field")?.iter()
            .map(|v|v.as_f64().filter(|x|x.is_finite()).ok_or("E_NUMERIC: actual local K01 code".into())).collect::<Result<Vec<_>>>()?;
        b.charge((values.len() as u64).checked_mul(8).ok_or("E_LIMIT: actual local K01 feature work")?,0)?;
        Ok(Self{c,w:lw,h:lh,values,support,moments})
    }
    pub(crate) fn retained_bytes(&self)->Result<u64>{
        let values=(self.values.capacity()as u64).checked_add(self.support.capacity()as u64)
            .and_then(|v|v.checked_add(self.moments.mean.capacity()as u64)).and_then(|v|v.checked_add(self.moments.spread.capacity()as u64))
            .and_then(|v|v.checked_mul(8)).ok_or("E_LIMIT: retained acquired local feature bank")?;
        Ok(values)
    }
    fn value(&self,k:usize,i:usize)->f64{self.values[k*self.support.len()+i]}
    fn normalized(&self)->Vec<f64>{
        let n=self.support.len();let mut result=vec![0.;self.values.len()];
        for k in 0..self.c{
            let scale=self.moments.spread[k];if scale<=0.{continue}
            for i in 0..n{result[k*n+i]=(self.value(k,i)-self.moments.mean[k])/scale;}
        }result
    }
    fn scale(&self,k:usize,i:usize)->f64{
        let x=i%self.w;let y=i/self.w;let mut total=0.;let mut sum=0.;let mut square=0.;
        for yy in y.saturating_sub(1)..=(y+1).min(self.h-1){for xx in x.saturating_sub(1)..=(x+1).min(self.w-1){
            let j=yy*self.w+xx;let a=self.support[j];let value=self.value(k,j);total+=a;sum+=a*value;square+=a*value*value;
        }}
        let local=if total>0.{libm::sqrt((square/total-(sum/total).powi(2)).max(0.))}else{0.};
        if local>0.{local}else{self.moments.spread[k]}
    }
}
#[derive(Clone,Copy)]struct Nearest{index:usize,best:f64,second:f64}
impl Nearest{
    fn new()->Self{Self{index:usize::MAX,best:f64::INFINITY,second:f64::INFINITY}}
    fn update(&mut self,i:usize,d:f64){if d<self.best{self.second=self.best;self.index=i;self.best=d}else if d<self.second{self.second=d;}}
    fn unique(&self)->bool{self.index!=usize::MAX&&self.best.is_finite()&&self.second.is_finite()&&self.best<self.second}
    fn confidence(&self)->f64{if self.unique()&&self.second>0.{(1.-self.best/self.second).clamp(0.,1.)}else{0.}}
}
fn reciprocal(a:&LocalMap,z:&LocalMap,b:&mut Budget<'_>)->Result<Vec<Option<(usize,f64)>>>{
    if a.c!=z.c{return Err("E_SHAPE: actual K01 local feature channel agreement".into());}
    let shared=(0..a.c).filter(|&k|a.moments.spread[k]>0.&&z.moments.spread[k]>0.).collect::<Vec<_>>();
    let mut aa=vec![Nearest::new();a.support.len()];let mut zz=vec![Nearest::new();z.support.len()];
    if shared.is_empty(){return Ok(vec![None;aa.len()]);}
    let pa=a.normalized();let pz=z.normalized();let an=a.support.len();let zn=z.support.len();
    let z_indices=(0..zn).filter(|&i|z.support[i]>0.).collect::<Vec<_>>();
    for i in 0..an{if a.support[i]<=0.{continue;}b.check()?;
        b.charge((z_indices.len()as u64).checked_mul(shared.len()as u64*8+8).ok_or("E_LIMIT: actual local K01 reciprocal feature search")?,0)?;
        for &j in &z_indices{
            let d=shared.iter().map(|&k|{let v=pa[k*an+i]-pz[k*zn+j];v*v}).sum::<f64>()/shared.len()as f64;
            if !d.is_finite(){return Err("E_NUMERIC: actual K01 local correspondence".into());}
            aa[i].update(j,d);zz[j].update(i,d);
        }
    }
    Ok(aa.iter().enumerate().map(|(i,m)|{
        if !m.unique(){return None}let z=zz[m.index];
        (z.unique()&&z.index==i).then(||(m.index,m.confidence().min(z.confidence())))
    }).collect())
}
pub(super) const RECOVERY:&str="asterion.artwork-k01-local-affine-recovery/1";
type Matches=Vec<Option<(usize,f64)>>;
#[derive(Clone)]struct Recovered{parent:usize,source:usize,confidence:f64,residual:f64,anchors:Vec<[usize;2]>}
fn point(index:usize,w:usize)->[f64;2]{[(index%w)as f64,(index/w)as f64]}
fn cross(a:[f64;2],z:[f64;2])->f64{a[0]*z[1]-a[1]*z[0]}
fn sub(a:[f64;2],z:[f64;2])->[f64;2]{[a[0]-z[0],a[1]-z[1]]}
fn barycentric(target:[f64;2],p:[[f64;2];3])->Option<[f64;3]>{
    let a=sub(p[1],p[0]);let z=sub(p[2],p[0]);let determinant=cross(a,z);
    if determinant==0.{return None}
    let t=sub(target,p[0]);let u=cross(t,z)/determinant;let v=cross(a,t)/determinant;
    Some([1.-u-v,u,v])
}
fn apply(weights:[f64;3],p:[[f64;2];3])->[f64;2]{std::array::from_fn(|k|(0..3).map(|i|weights[i]*p[i][k]).sum())}
fn recover_geometry(target:usize,anchors:&[[usize;2]],w:usize,h:usize)->Option<(usize,f64)>{
    if anchors.len()<4{return None}let actual=point(target,w);
    let mut confirmed=None::<usize>;let mut worst=0f64;
    for i in 0..anchors.len(){for j in i+1..anchors.len(){for k in j+1..anchors.len(){
        let selected=[i,j,k];let a=selected.map(|n|point(anchors[n][0],w));let z=selected.map(|n|point(anchors[n][1],w));
        // Local deformation may rotate, scale, shear or reflect; it may
        // not collapse a genuinely two-dimensional observed neighborhood.
        if cross(sub(z[1],z[0]),sub(z[2],z[0]))==0.{continue}
        let Some(weights)=barycentric(actual,a)else{continue};
        // No extrapolation beyond the independently observed parent
        // neighborhood: the target must lie inside the anchor triangle.
        if weights.iter().any(|q|*q< -1e-12||*q>1.+1e-12){continue}
        let mut residual=0f64;let mut coherent=true;
        for (n,pair) in anchors.iter().enumerate(){if selected.contains(&n){continue}
            let observed=point(pair[1],w);let prediction=apply(barycentric(point(pair[0],w),a)?,z);
            let d=sub(prediction,observed);let e=d[0].abs().max(d[1].abs());
            if e>1.+1e-12{coherent=false;break}residual=residual.max(e);
        }
        if !coherent{continue}
        let p=apply(weights,z);let [x,y]=p.map(f64::round);
        // Half-cell ties remain ambiguous, and every independently
        // observed transform has to agree on the same actual source cell.
        if (p[0]-x).abs()>=0.5-1e-12||(p[1]-y).abs()>=0.5-1e-12||x<0.||y<0.||x>=w as f64||y>=h as f64{return None}
        let source=y as usize*w+x as usize;
        if confirmed.is_some_and(|old|old!=source){return None}
        confirmed=Some(source);worst=worst.max(residual);
    }}}
    confirmed.map(|i|(i,worst))
}
fn recoverable_count(parent:&LocalMap,matched:&Matches)->u64{
    (0..matched.len()).filter(|&i|{
        if matched[i].is_some()||parent.support[i]<=0.{return false}
        let x=i%parent.w;let y=i/parent.w;let mut count=0;
        for yy in y.saturating_sub(1)..=(y+1).min(parent.h-1){for xx in x.saturating_sub(1)..=(x+1).min(parent.w-1){
            count+=usize::from(matched[yy*parent.w+xx].is_some());
        }}count>=4
    }).count()as u64
}
fn recover_neighbors(parent:&LocalMap,reference:&LocalMap,matched:&mut Matches,b:&mut Budget<'_>)->Result<Option<Vec<Recovered>>>{
    if parent.w<3||parent.h<3{return Ok(Some(Vec::new()))}
    let candidates=recoverable_count(parent,matched);
    if candidates==0{return Ok(Some(Vec::new()))}
    let estimate=candidates.checked_mul(8192+parent.c as u64*128).and_then(|w|w.checked_add((matched.len()as u64).checked_mul(parent.c as u64*16+32)?));
    if estimate.is_none_or(|n|n>b.limits.work.saturating_sub(b.work)){return Ok(None)}
    // The actual acquired normalized point features remain an independent
    // check on any spatial proposal. A geometrical coincidence alone is
    // never a correspondence. No reference pixels are transferred.
    let pn=parent.normalized();let rn=reference.normalized();let shared=(0..parent.c).filter(|&k|parent.moments.spread[k]>0.&&reference.moments.spread[k]>0.).collect::<Vec<_>>();
    if shared.is_empty(){return Ok(Some(Vec::new()))}
    let distance=|i:usize,j:usize|->f64{shared.iter().map(|&k|(pn[k*matched.len()+i]-rn[k*reference.support.len()+j]).powi(2)).sum::<f64>()/shared.len()as f64};
    b.charge((matched.len()as u64).checked_mul(parent.c as u64*16+32).ok_or("E_LIMIT: actual affine feature preparation")?,0)?;
    let occupied=matched.iter().flatten().map(|(j,_)|*j).collect::<BTreeSet<_>>();
    let mut proposals=Vec::new();let mut counts=BTreeMap::new();
    for i in 0..matched.len(){if matched[i].is_some()||parent.support[i]<=0.{continue}b.check()?;
        let x=i%parent.w;let y=i/parent.w;let mut anchors=Vec::new();let mut trust=1f64;
        for yy in y.saturating_sub(1)..=(y+1).min(parent.h-1){for xx in x.saturating_sub(1)..=(x+1).min(parent.w-1){
            let p=yy*parent.w+xx;if let Some((z,confidence))=matched[p]{anchors.push([p,z]);trust=trust.min(confidence);}
        }}
        if anchors.len()<4||trust<=0.{continue}
        b.charge(8192+parent.c as u64*128,0)?;
        let Some((source,residual))=recover_geometry(i,&anchors,parent.w,parent.h)else{continue};
        if parent.support[i]<=0.||reference.support[source]<=0.||occupied.contains(&source){continue}
        let d=distance(i,source);let allowed=anchors.iter().map(|[p,z]|distance(*p,*z)).fold(0f64,f64::max);
        if !d.is_finite()||!allowed.is_finite(){return Err("E_NUMERIC: actual affine recovered feature evidence".into());}
        if d>allowed+1e-12{continue}
        let confidence=trust/(1.+residual)*if allowed>0.{allowed/(allowed+d)}else{1.};
        if confidence<=0.{continue}*counts.entry(source).or_insert(0usize)+=1;
        proposals.push(Recovered{parent:i,source,confidence,residual,anchors});
    }
    proposals.retain(|p|counts[&p.source]==1);
    for p in &proposals{matched[p.parent]=Some((p.source,p.confidence));}
    Ok(Some(proposals))
}
pub(super) fn plan(references:&[LocalMap],parent:&LocalMap,b:&mut Budget<'_>)->Result<Value>{plan_mode(references,parent,false,false,b)}
pub(super) fn plan_assessed(references:&[LocalMap],parent:&LocalMap,b:&mut Budget<'_>)->Result<Value>{plan_mode(references,parent,true,false,b)}
pub(super) fn plan_recovered(references:&[LocalMap],parent:&LocalMap,assess:bool,b:&mut Budget<'_>)->Result<Value>{plan_mode(references,parent,assess,true,b)}
fn plan_mode(references:&[LocalMap],parent:&LocalMap,assess:bool,recovery:bool,b:&mut Budget<'_>)->Result<Value>{
    b.check()?;
    if references.iter().any(|r|r.c!=parent.c||r.w!=parent.w||r.h!=parent.h){return Err("E_SHAPE: actual same-producer K01 local features".into());}
    let grids=references.iter().map(|r|[r.w,r.h]).collect::<Vec<_>>();
    let envelope=|status:&str,cells:Vec<Value>|json!({"schema":SCHEMA,"status":status,"grid":[parent.w,parent.h],"referenceGrids":grids,"cells":cells,"claimsNamedPart":false,"claimsIdentity":false});
    let visible=parent.support.iter().filter(|v|**v>0.).count()as u64;
    let c=parent.c as u64;let views=references.len()as u64;
    // A real reciprocal search requires all visible candidate cells. Do
    // not silently truncate the source or produce a partly searched best
    // match. Preserve the existing global reference proposal when the
    // actual signed resource grant cannot admit the complete local search.
    let estimate=(||->Option<(u64,u64)>{
        let mut work=0u64;for r in references{
            let z=r.support.iter().filter(|v|**v>0.).count()as u64;
            let shared=(0..parent.c).filter(|&k|parent.moments.spread[k]>0.&&r.moments.spread[k]>0.).count()as u64;
            work=work.checked_add(visible.checked_mul(z)?.checked_mul(shared.checked_mul(8)?.checked_add(8)?)?)?;
        }
        let bytes=visible.checked_mul(c.checked_mul(40)?.checked_add(views.checked_mul(32)?)?.checked_add(128)?)?.checked_add(1024)?;
        work=work.checked_add(visible.checked_mul(views)?.checked_mul(c.checked_mul(32)?.checked_add(16)?)?)?.checked_add(bytes.checked_mul(3)?)?;
        Some((work,bytes))
    })();
    if estimate.is_none_or(|(work,bytes)|work>b.limits.work.saturating_sub(b.work)||bytes>b.limits.output_bytes||bytes>b.limits.memory_bytes){
        return Ok(envelope("resource-deferred",Vec::new()));
    }
    let mut correspondence=Vec::new();for r in references{b.check()?;correspondence.push(reciprocal(parent,r,b)?);}
    let mut recovered=BTreeMap::<(usize,usize),Recovered>::new();let mut recovery_deferred=false;
    if recovery{
        // A complete independently supported intervention must fit its real
        // transport allowance. No partially searched claim or fixed count.
        let census=(parent.support.len()as u64).checked_mul(views).and_then(|n|n.checked_mul(16)).ok_or("E_LIMIT: affine neighborhood census")?;
        let base=estimate.unwrap().1;
        let remaining_core=visible.checked_mul(views).and_then(|n|n.checked_mul(c.checked_mul(32)?.checked_add(16)?)).and_then(|n|n.checked_add(base.checked_mul(3)?));
        let potential=if remaining_core.and_then(|n|n.checked_add(census)).is_some_and(|n|n<=b.limits.work.saturating_sub(b.work)){
            b.charge(census,0)?;correspondence.iter().try_fold(0u64,|n,rows|n.checked_add(recoverable_count(parent,rows)))
        }else{None};
        let bytes=potential.and_then(|n|n.checked_mul(512));
        if bytes.is_none_or(|n|n>b.limits.output_bytes.saturating_sub(base)||n>b.limits.memory_bytes.saturating_sub(base))||
            remaining_core.is_none_or(|n|n>b.limits.work.saturating_sub(b.work)){
            recovery_deferred=true;
        }else{
            // Preserve the work of the still outstanding ordinary source
            // consensus, even if optional geometry consumes its admission.
            let mut trial=correspondence.clone();let original_limit=b.limits.work;
            b.limits.work=original_limit-remaining_core.unwrap();
            let result=(||->Result<()>{for (view,r) in references.iter().enumerate(){match recover_neighbors(parent,r,&mut trial[view],b)?{
                Some(rows)=>for row in rows{recovered.insert((row.parent,view),row);},
                None=>{recovery_deferred=true;break;}
            }}Ok(())})();
            b.limits.work=original_limit;result?;
            if recovery_deferred{recovered.clear()}else{correspondence=trial}
        }
    }
    let mut cells=Vec::new();let mut intervals=Vec::new();let mut recovery_proof=Vec::new();
    let recovery_bytes=if recovery&&!recovery_deferred{(recovered.len()as u64).saturating_mul(512)}else{0};
    let retain=assess&&if recovery{
        estimate.is_some_and(|(_,bytes)|visible.checked_mul(views.saturating_mul(32).saturating_add(768)).and_then(|n|bytes.checked_add(n)).and_then(|n|n.checked_add(recovery_bytes)).is_some_and(|n|n<=b.limits.output_bytes&&n<=b.limits.memory_bytes)&&visible.checked_mul(views).and_then(|n|n.checked_mul(c.checked_mul(32)?.checked_add(16)?)).and_then(|n|n.checked_add(bytes.checked_mul(3)?)).and_then(|n|n.checked_add(visible.saturating_mul(1024))).is_some_and(|n|n<=b.limits.work.saturating_sub(b.work)))
    }else{
        estimate.is_some_and(|(work,bytes)|visible.checked_mul(768).and_then(|n|bytes.checked_add(n)).is_some_and(|n|n<=b.limits.output_bytes&&n<=b.limits.memory_bytes)&&work.checked_add(visible.saturating_mul(1024)).is_some_and(|n|n<=b.limits.work.saturating_sub(b.work)))
    };
    for i in 0..parent.support.len(){b.check()?;
        let agreed=correspondence.iter().enumerate().filter_map(|(view,rows)|rows[i].map(|(cell,confidence)|(view,cell,confidence))).collect::<Vec<_>>();
        if agreed.len()<2{continue;}
        b.charge((agreed.len()as u64).checked_mul(parent.c as u64*32+16).ok_or("E_LIMIT: actual local K01 consensus work")?,0)?;
        let confidence=agreed.iter().map(|(_,_,c)|*c).fold(1.,f64::min);
        let mut direction=Vec::with_capacity(parent.c);let mut strongest:Option<(f64,Value)>=None;
        for k in 0..parent.c{
            let low=agreed.iter().map(|(v,j,_)|references[*v].value(k,*j)).fold(f64::INFINITY,f64::min);
            let high=agreed.iter().map(|(v,j,_)|references[*v].value(k,*j)).fold(f64::NEG_INFINITY,f64::max);
            let mut spread=agreed.iter().map(|(v,j,_)|references[*v].scale(k,*j)).collect::<Vec<_>>();spread.sort_by(f64::total_cmp);
            let scale=(spread[(spread.len()-1)/2]+spread[spread.len()/2])*0.5;
            let p=parent.value(k,i);if ![low,high,scale,p].iter().all(|v|v.is_finite())||scale<0.{return Err("E_NUMERIC: local K01 source envelope".into());}
            let range=high-low;
            let d=if scale>0.&&range<=scale{(p.clamp(low,high)-p).clamp(-scale,scale)*0.35*(1.-range/scale)*confidence}else{0.};
            direction.push(d);
            if retain&&scale>0.&&range<scale{
                let trust=confidence*(1.-range/scale)*agreed.iter().map(|(v,j,_)|references[*v].support[*j]).fold(parent.support[i],f64::min);
                if trust>0.&&strongest.as_ref().is_none_or(|(old,_)|trust>*old){
                    strongest=Some((trust,json!({"index":i,"channel":k,"low":low,"high":high,"scale":scale,"confidence":trust,"witnesses":agreed.iter().map(|(v,j,_)|[*v,*j]).collect::<Vec<_>>()})));
                }
            }
        }
        let has_interval=strongest.is_some();let has_direction=direction.iter().any(|d|*d!=0.);
        if has_interval||has_direction{for (view,_,_) in &agreed{if let Some(row)=recovered.get(&(i,*view)){
            recovery_proof.push(json!({"index":i,"view":view,"cell":row.source,"anchors":row.anchors,"heldOutResidualCells":row.residual}));
        }}}
        if let Some((_,row))=strongest{intervals.push(row);}
        if has_direction{
            cells.push(json!({"index":i,"delta":direction,"witnesses":agreed.iter().map(|(v,j,_)|[*v,*j]).collect::<Vec<_>>() }));
        }
    }
    let mut result=envelope("measured",cells);
    if recovery{result["recovery"]=json!({"schema":RECOVERY,"status":if recovery_deferred{"resource-deferred"}else{"measured"},"witnesses":recovery_proof});}
    if assess&&retain{result["assessment"]=json!({"schema":"asterion.artwork-k01-local-appearance/1","selection":"strongest-stable-channel-per-corroborated-cell","cells":intervals});}
    Ok(result)
}
pub(super) struct Field{w:usize,h:usize,cells:BTreeMap<usize,Vec<f64>>}
impl Field{
    pub fn parse(raw:&Value,c:usize,views:usize)->Result<Self>{
        if raw["schema"]!=SCHEMA||raw["claimsNamedPart"]!=false||raw["claimsIdentity"]!=false||raw.as_object().is_none_or(|m|m.len()!=7+usize::from(m.contains_key("assessment"))+usize::from(m.contains_key("recovery")))||!matches!(raw["status"].as_str(),Some("measured"|"resource-deferred"))||raw["status"]=="resource-deferred"&&raw["cells"].as_array().is_none_or(|v|!v.is_empty()){
            return Err("E_SCOPE: exact source-observed local K01 field".into());
        }
        let [w,h]:[usize;2]=serde_json::from_value(raw["grid"].clone())?;
        let extent=w.checked_mul(h).filter(|n|*n>0).ok_or("E_LIMIT: actual local K01 field grid")?;
        let reference:Vec<[usize;2]>=serde_json::from_value(raw["referenceGrids"].clone())?;
        if reference.len()!=views||reference.iter().any(|v|*v!=[w,h]){return Err("E_SHAPE: actual K01 same acquired local reference grid".into());}
        let reference=reference.iter().map(|[u,v]|u.checked_mul(*v).filter(|n|*n>0).ok_or("E_LIMIT: actual local K01 reference grid")).collect::<std::result::Result<Vec<_>,_>>()?;
        let mut cells=BTreeMap::new();let mut prior=None;
        for row in raw["cells"].as_array().ok_or("E_SHAPE: actual local K01 fields")?{
            if row.as_object().is_none_or(|v|v.len()!=3){return Err("E_MODEL: actual local K01 field entry".into());}
            let i=row["index"].as_u64().and_then(|v|usize::try_from(v).ok()).filter(|v|*v<extent&&prior.is_none_or(|p|p<*v)).ok_or("E_INTEGRITY: ordered bounded local K01 field")?;prior=Some(i);
            let delta=row["delta"].as_array().filter(|v|v.len()==c).ok_or("E_SHAPE: local K01 direction channels")?.iter().map(|v|v.as_f64().filter(|x|x.is_finite()).ok_or("E_NUMERIC: local K01 direction")).collect::<std::result::Result<Vec<_>,_>>()?;
            let witnesses:Vec<[usize;2]>=serde_json::from_value(row["witnesses"].clone())?;let mut distinct=BTreeSet::new();
            if witnesses.len()<2||witnesses.iter().any(|[view,cell]|!distinct.insert(*view)||reference.get(*view).is_none_or(|n|*cell>=*n))||delta.iter().all(|v|*v==0.){
                return Err("E_EVIDENCE: actual independent local K01 witnesses".into());}
            cells.insert(i,delta);
        }if raw.get("assessment").is_some(){validate_intervals(raw,c,views)?;}
        if let Some(recovery)=raw.get("recovery"){
            if recovery["schema"]!=RECOVERY||!matches!(recovery["status"].as_str(),Some("measured"|"resource-deferred")){return Err("E_SCOPE: actual affine recovery protocol".into());}
            let rows=recovery["witnesses"].as_array().ok_or("E_TYPE: actual affine witnesses")?;
            if recovery["status"]=="resource-deferred"&&!rows.is_empty(){return Err("E_EVIDENCE: deferred affine recovery cannot claim witnesses".into());}
            let mut incidence=BTreeSet::new();
            for entry in raw["cells"].as_array().into_iter().flatten().chain(raw["assessment"]["cells"].as_array().into_iter().flatten()){
                let i=usize::try_from(entry["index"].as_u64().ok_or("E_TYPE: local witness index")?)?;
                for [v,j] in serde_json::from_value::<Vec<[usize;2]>>(entry["witnesses"].clone())?{incidence.insert((i,v,j));}
            }
            let mut seen=BTreeSet::new();
            for row in rows{
                let i=usize::try_from(row["index"].as_u64().ok_or("E_TYPE: affine parent cell")?)?;
                let v=usize::try_from(row["view"].as_u64().ok_or("E_TYPE: affine source view")?)?;
                let j=usize::try_from(row["cell"].as_u64().ok_or("E_TYPE: affine source cell")?)?;
                let anchors:Vec<[usize;2]>=serde_json::from_value(row["anchors"].clone())?;
                let mut a=BTreeSet::new();let mut z=BTreeSet::new();
                if i>=extent||v>=views||j>=extent||anchors.len()<4||!seen.insert((i,v))||
                    row["heldOutResidualCells"].as_f64().is_none_or(|r|!(0.0..=1.+1e-12).contains(&r))||
                    anchors.iter().any(|[p,q]|*p>=extent||*q>=extent||*p==i||*q==j||!a.insert(*p)||!z.insert(*q)||
                        (p%w).abs_diff(i%w)>1||(p/w).abs_diff(i/w)>1)||
                    !incidence.contains(&(i,v,j)){
                    return Err("E_EVIDENCE: exact independent affine recovery witness".into());
                }
            }
        }
        Ok(Self{w,h,cells})
    }
    pub fn grid(&self)->(usize,usize){(self.w,self.h)}
    /// Accumulate only positively observed local directions. Unknown cells
    /// retain the existing whole-reference candidate, never fabricated detail.
    pub fn accumulate(&self,u:f64,v:f64,alpha:f64,out:&mut BTreeMap<usize,f64>){
        let x=(u*self.w as f64-0.5).clamp(0.,self.w as f64-1.);let y=(v*self.h as f64-0.5).clamp(0.,self.h as f64-1.);
        let(i,j)=(x.floor()as usize,y.floor()as usize);let(a,z)=(x-i as f64,y-j as f64);
        for(xx,sx)in[(i,1.-a),((i+1).min(self.w-1),a)]{for(yy,sy)in[(j,1.-z),((j+1).min(self.h-1),z)]{
            let n=yy*self.w+xx;let w=sx*sy*alpha;if w>0.&&self.cells.contains_key(&n){*out.entry(n).or_default()+=w;}
        }}
    }
    pub fn direction(&self,k:usize,weights:&BTreeMap<usize,f64>)->(f64,f64){
        let mut sum=0.;let mut mass=0.;for (i,w)in weights{if let Some(row)=self.cells.get(i){sum+=w*row[k];mass+=w;}}(sum,mass)
    }
}

fn validate_intervals(raw:&Value,c:usize,views:usize)->Result<Vec<(usize,usize,f64,f64,f64,f64)>>{
    let [w,h]:[usize;2]=serde_json::from_value(raw["grid"].clone())?;
    let n=w.checked_mul(h).ok_or("E_LIMIT: actual local evidence grid")?;
    let a=&raw["assessment"];
    if a["schema"]!="asterion.artwork-k01-local-appearance/1"||a["selection"]!="strongest-stable-channel-per-corroborated-cell"||a.as_object().is_none_or(|m|m.len()!=3){return Err("E_INTEGRITY: local reference evidence schema".into());}
    let mut prior=None;let mut out=Vec::new();
    for row in a["cells"].as_array().ok_or("E_TYPE: local reference intervals")?{
        let i=row["index"].as_u64().and_then(|v|usize::try_from(v).ok()).filter(|v|*v<n&&prior.is_none_or(|p|*v>p)).ok_or("E_INTEGRITY: ordered source cells")?;prior=Some(i);
        let k=row["channel"].as_u64().and_then(|v|usize::try_from(v).ok()).filter(|v|*v<c).ok_or("E_SHAPE: source interval channel")?;
        let f=|key:&str|row[key].as_f64().filter(|v|v.is_finite()).ok_or("E_NUMERIC: source interval");
        let(lo,hi,scale,trust)=(f("low")?,f("high")?,f("scale")?,f("confidence")?);
        let witnesses:Vec<[usize;2]>=serde_json::from_value(row["witnesses"].clone())?;let mut distinct=BTreeSet::new();
        if row.as_object().is_none_or(|m|m.len()!=7)||lo>hi||scale<=0.||hi-lo>=scale||trust<=0.||trust>1.||witnesses.len()<2||witnesses.iter().any(|[v,j]|*v>=views||*j>=n||!distinct.insert(*v)){return Err("E_EVIDENCE: independent stable local source interval".into());}
        out.push((i,k,lo,hi,scale,trust));
    }Ok(out)
}
pub(super) fn assess(raw:&Value,observed:&LocalMap,views:usize,b:&mut Budget<'_>)->Result<Option<Value>>{
    if raw.get("assessment").is_none(){return Ok(None)}
    if raw["grid"]!=json!([observed.w,observed.h]){return Err("E_SHAPE: actual candidate local grid".into())}
    let intervals=validate_intervals(raw,observed.c,views)?;
    let mut measured=Vec::new();
    for &(i,k,lo,hi,scale,trust) in &intervals{
        b.branch()?;if observed.support[i]<=0.{continue}
        let v=observed.value(k,i);let distance=(v-v.clamp(lo,hi)).abs()/scale;
        if !distance.is_finite(){return Err("E_NUMERIC: local source residual".into())}
        measured.push(json!({"index":i,"channel":k,"support":observed.support[i],"confidence":trust,"distance":distance}));
    }
    Ok(Some(json!({"schema":"asterion.artwork-k01-local-appearance/1","sourceCells":intervals.len(),"cells":measured,"claimsIdentity":false,"claimsNamedPart":false})))
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn observed(values:Vec<f64>,support:Vec<f64>)->LocalMap{
        let total=support.iter().sum::<f64>();let mean=values.iter().zip(&support).map(|(v,a)|v*a).sum::<f64>()/total;
        let spread=libm::sqrt(values.iter().zip(&support).map(|(v,a)|a*(v-mean).powi(2)).sum::<f64>()/total);
        LocalMap{c:1,w:values.len(),h:1,values,support,moments:Moments{mean:vec![mean],spread:vec![spread]}}
    }
    #[test]fn independently_anchored_local_affine_recovers_ambiguous_visible_cell_without_copying_pose()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let (w,h)=(5,5);let center=2*w+2;let source=center+1;
        let mut parent=LocalMap{c:1,w,h,values:(0..w*h).map(|i|i as f64).collect(),support:vec![1.;w*h],moments:Moments{mean:vec![0.],spread:vec![1.]}};
        let mut reference=parent.clone();let mut matches=vec![None;w*h];let mut anchors=Vec::new();
        for y in 1..4{for x in 1..4{
            let i=y*w+x;reference.values[i+1]=parent.values[i];
            if i!=center{matches[i]=Some((i+1,0.9));anchors.push([i,i+1]);}
        }}
        let (predicted,residual)=recover_geometry(center,&anchors,w,h).unwrap();assert_eq!(predicted,source);assert!(residual<1e-12);
        let mut corrupted=anchors.clone();corrupted[0][1]=24;
        assert!(recover_geometry(center,&corrupted,w,h).is_none());
        let original=matches.clone();
        let rows=recover_neighbors(&parent,&reference,&mut matches,&mut b)?.unwrap();
        let found=rows.iter().find(|r|r.parent==center).unwrap();
        assert_eq!(found.source,source);assert_eq!(found.anchors.len(),8);
        assert_eq!(matches[center].unwrap().0,source);
        let mut failed=original.clone();reference.values[source]=999.;
        assert!(recover_neighbors(&parent,&reference,&mut failed,&mut b)?.unwrap().iter().all(|r|r.parent!=center));
        reference.values[source]=parent.values[center];parent.support[center]=0.;
        let mut hidden=original;
        assert!(recover_neighbors(&parent,&reference,&mut hidden,&mut b)?.unwrap().iter().all(|r|r.parent!=center));
        Ok(())
    }
    #[test]fn local_consensus_follows_observed_features_not_reference_positions()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let parent=observed(vec![10.,20.,30.,40.],vec![1.;4]);
        let a=observed(vec![0.,1.,2.,3.],vec![1.;4]);let z=observed(vec![3.,0.,2.,1.],vec![1.;4]);
        let q=plan(&[a,z],&parent,&mut b)?;
        let rows=q["cells"].as_array().unwrap();assert_eq!(rows.len(),4);
        assert_eq!(rows[0]["witnesses"],json!([[0,0],[1,1]]));assert_eq!(rows[3]["witnesses"],json!([[0,3],[1,0]]));
        assert!(rows.iter().all(|v|v["delta"][0].as_f64().unwrap()<0.));
        assert_ne!(rows[0]["delta"],rows[1]["delta"]);assert_eq!(q["claimsNamedPart"],false);
        let field=Field::parse(&q,1,2)?;let mut weights=BTreeMap::new();field.accumulate(0.125,0.5,1.,&mut weights);
        let(dir,mass)=field.direction(0,&weights);assert_eq!(mass,1.);assert_eq!(dir,rows[0]["delta"][0].as_f64().unwrap());
        let mut tamper=q.clone();tamper["cells"][0]["witnesses"]=json!([[0,0],[0,1]]);assert!(Field::parse(&tamper,1,2).is_err());
        Ok(())
    }
    #[test]fn local_source_observations_distinguish_equal_global_means()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let a=observed(vec![0.,1.,2.,3.],vec![1.;4]);let z=observed(vec![3.,0.,2.,1.],vec![1.;4]);
        let parent=observed(vec![0.,1.,2.,3.],vec![1.;4]);let q=plan_assessed(&[a,z],&parent,&mut b)?;
        let good=assess(&q,&parent,2,&mut b)?.unwrap();
        let moved=observed(vec![3.,2.,1.,0.],vec![1.;4]);let bad=assess(&q,&moved,2,&mut b)?.unwrap();
        assert_eq!(parent.moments.mean,moved.moments.mean);
        assert!(good["cells"].as_array().unwrap().len()>0);
        assert!(good["cells"].as_array().unwrap().iter().all(|r|r["distance"]==0.));
        assert!(bad["cells"].as_array().unwrap().iter().any(|r|r["distance"].as_f64().unwrap()>0.));
        Ok(())
    }
    #[test]fn repeated_or_hidden_features_are_not_invented_correspondences()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let a=observed(vec![1.,1.,2.,2.],vec![1.;4]);let z=observed(vec![2.,1.,2.,1.],vec![1.;4]);
        let parent=observed(vec![10.,10.,20.,20.],vec![1.;4]);assert!(plan(&[a,z],&parent,&mut b)?["cells"].as_array().unwrap().is_empty());
        let a=observed(vec![0.,1.,2.,3.],vec![0.,1.,1.,1.]);let z=observed(vec![3.,0.,2.,1.],vec![1.,0.,1.,1.]);
        let parent=observed(vec![10.,20.,30.,40.],vec![0.,1.,1.,1.]);
        let q=plan(&[a,z],&parent,&mut b)?;assert!(q["cells"].as_array().unwrap().iter().all(|r|r["index"]!=0));
        Ok(())
    }
    #[test]fn inadequate_actual_work_grant_preserves_global_fallback_without_partial_matches()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:10,..Default::default()},&stop);
        let parent=observed(vec![10.,20.,30.,40.],vec![1.;4]);
        let a=observed(vec![0.,1.,2.,3.],vec![1.;4]);let z=observed(vec![3.,0.,2.,1.],vec![1.;4]);
        let q=plan(&[a,z],&parent,&mut b)?;
        assert_eq!(q["status"],"resource-deferred");assert!(q["cells"].as_array().unwrap().is_empty());Field::parse(&q,1,2)?;Ok(())
    }

}
