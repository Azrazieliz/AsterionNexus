//! Reciprocal local correspondences in actual acquired encoder features.
//! No reference pixel, coordinate, named part or pose is copied. A parent
//! location receives only a direction corroborated by independent views.
use crate::{Result,operative::Budget};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use super::Moments;
#[path="artwork_identity_projective.rs"]mod projective;
#[path="artwork_identity_curved.rs"]mod curved;
#[path="artwork_identity_context.rs"]mod context;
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
pub(super) const PERSPECTIVE:&str="asterion.artwork-k01-local-perspective-recovery/1";
type Matches=Vec<Option<(usize,f64)>>;
#[derive(Clone)]struct Recovered{parent:usize,source:usize,confidence:f64,residual:f64,anchors:Vec<[usize;2]>,model:&'static str}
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
        proposals.push(Recovered{parent:i,source,confidence,residual,anchors,model:"affine"});
    }
    proposals.retain(|p|counts[&p.source]==1);
    for p in &proposals{matched[p.parent]=Some((p.source,p.confidence));}
    Ok(Some(proposals))
}
// Connected observed alpha support prevents a chart from borrowing
// landmarks across entirely disconnected apertures. No projected pose or
// unseen region is inferred from a missing cell.
fn components(map:&LocalMap)->Vec<usize>{
    let mut labels=vec![usize::MAX;map.support.len()];
    let mut stack=Vec::new();
    for i in 0..labels.len(){if map.support[i]<=0.||labels[i]!=usize::MAX{continue}
        labels[i]=i;stack.push(i);
        while let Some(j)=stack.pop(){let x=j%map.w;let y=j/map.w;
            for k in [x.checked_sub(1).map(|_|j-1),(x+1<map.w).then_some(j+1),y.checked_sub(1).map(|_|j-map.w),(y+1<map.h).then_some(j+map.w)].into_iter().flatten(){
                if labels[k]==usize::MAX&&map.support[k]>0.{labels[k]=i;stack.push(k);}
            }
        }
    }labels
}
fn direction_sector(target:usize,anchor:usize,w:usize)->usize{
    let[x,y]=point(target,w);let[p,q]=point(anchor,w);let sign=|v:f64|if v<0.{0}else if v>0.{2}else{1};sign(p-x)+3*sign(q-y)
}
fn perspective_neighbors(parent:&LocalMap,reference:&LocalMap,original:&Matches,matched:&mut Matches,curvature:bool,b:&mut Budget<'_>)->Result<Option<Vec<Recovered>>>{
    let unresolved=(0..matched.len()).filter(|&i|matched[i].is_none()&&parent.support[i]>0.).count()as u64;
    if unresolved==0{return Ok(Some(Vec::new()))}
    let n=matched.len()as u64;
    // Search all actual reciprocal correspondences, not every vacant
    // latent cell for each new target. A sparse or partially visible
    // reference cannot be made expensive by an empty producer grid.
    let anchors_count=original.iter().flatten().count()as u64;
    if anchors_count<(if curvature{7}else{5}){return Ok(Some(Vec::new()))}
    let anchor_work=anchors_count.checked_mul(24).ok_or("E_LIMIT: chart anchor work")?;
    // Every leave-out chart fit is metered, no truncation to a lucky subset.
    let chart_work=if curvature{30_000}else{120_000};
    let estimate=unresolved.checked_mul(anchor_work.checked_add(chart_work+parent.c as u64*128).ok_or("E_LIMIT: projective chart work")?)
        .and_then(|v|v.checked_add(n.checked_mul(parent.c as u64*16+128)?));
    if estimate.is_none_or(|v|v>b.limits.work.saturating_sub(b.work)){return Ok(None)}
    b.charge(n.checked_mul(parent.c as u64*16+128).ok_or("E_LIMIT: projective feature geometry")?,0)?;
    let pcomp=components(parent);let rcomp=components(reference);
    let pn=parent.normalized();let rn=reference.normalized();
    let shared=(0..parent.c).filter(|&k|parent.moments.spread[k]>0.&&reference.moments.spread[k]>0.).collect::<Vec<_>>();
    if shared.is_empty(){return Ok(Some(Vec::new()))}
    let distance=|i:usize,j:usize|shared.iter().map(|&k|(pn[k*original.len()+i]-rn[k*reference.support.len()+j]).powi(2)).sum::<f64>()/shared.len()as f64;
    let occupied=matched.iter().flatten().map(|(j,_)|*j).collect::<BTreeSet<_>>();
    let actual_anchors=original.iter().enumerate().filter_map(|(j,m)|m.map(|(z,confidence)|(j,z,confidence))).collect::<Vec<_>>();
    let mut counts=BTreeMap::new();let mut proposals=Vec::new();
    for i in 0..original.len(){if matched[i].is_some()||parent.support[i]<=0.{continue}
        b.check()?;b.charge(anchor_work+chart_work+parent.c as u64*128,0)?;
        let mut sectors:[Option<(f64,usize,usize,f64)>;9]=[None;9];
        let target=point(i,parent.w);
        for &(j,z,confidence) in &actual_anchors{
            if pcomp[j]!=pcomp[i]||confidence<=0.{continue}
            let p=point(j,parent.w);let dx=p[0]-target[0];let dy=p[1]-target[1];
            let sector=direction_sector(i,j,parent.w);if sector==4{continue}
            let d=dx*dx+dy*dy;
            if sectors[sector].is_none_or(|old|d<old.0){sectors[sector]=Some((d,j,z,confidence));}
        }
        let chart=sectors.into_iter().flatten().collect::<Vec<_>>();if chart.len()<(if curvature{7}else{5}){continue}
        let anchors=chart.iter().map(|r|[r.1,r.2]).collect::<Vec<_>>();
        let prediction=if curvature{curved::recover(i,&anchors,parent.w,parent.h)}else{projective::recover(i,&anchors,parent.w,parent.h)};
        let Some((source,residual))=prediction else{continue};
        if reference.support[source]<=0.||occupied.contains(&source)||anchors.iter().any(|a|rcomp[a[1]]!=rcomp[source]){continue}
        let observed=distance(i,source);let allowed=anchors.iter().map(|[a,z]|distance(*a,*z)).fold(0f64,f64::max);
        if !observed.is_finite()||!allowed.is_finite(){return Err("E_NUMERIC: actual projective recovered feature evidence".into());}
        if observed>allowed+1e-12{continue}
        let trust=chart.iter().map(|r|r.3).fold(1f64,f64::min);
        let confidence=trust/(1.+residual)*if allowed>0.{allowed/(allowed+observed)}else{1.};
        if confidence<=0.{continue}*counts.entry(source).or_insert(0usize)+=1;
        proposals.push(Recovered{parent:i,source,confidence,residual,anchors,model:if curvature{"curved"}else{"projective"}});
    }
    proposals.retain(|p|counts[&p.source]==1);
    for p in &proposals{matched[p.parent]=Some((p.source,p.confidence));}Ok(Some(proposals))
}
pub(super) fn plan(references:&[LocalMap],parent:&LocalMap,b:&mut Budget<'_>)->Result<Value>{plan_mode(references,parent,false,false,false,b)}
pub(super) fn plan_assessed(references:&[LocalMap],parent:&LocalMap,b:&mut Budget<'_>)->Result<Value>{plan_mode(references,parent,true,false,false,b)}
pub(super) fn plan_recovered(references:&[LocalMap],parent:&LocalMap,assess:bool,b:&mut Budget<'_>)->Result<Value>{plan_mode(references,parent,assess,true,false,b)}
pub(super) fn plan_perspective(references:&[LocalMap],parent:&LocalMap,assess:bool,b:&mut Budget<'_>)->Result<Value>{plan_mode(references,parent,assess,true,true,b)}
fn plan_mode(references:&[LocalMap],parent:&LocalMap,assess:bool,recovery:bool,perspective:bool,b:&mut Budget<'_>)->Result<Value>{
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
    let dense=estimate.is_some_and(|(work,bytes)|work<=b.limits.work.saturating_sub(b.work)&&bytes<=b.limits.output_bytes&&bytes<=b.limits.memory_bytes);
    // Large acquired grids often cannot admit a complete quadratic search,
    // even though the exact globally unique ordinal index and all subsequent
    // calibrated directions fit. Do not lose that genuinely observed local
    // evidence just because the independent dense mechanism is unaffordable.
    // It uses the same source rings and destination brackets, never approximate
    // nearest points, a subset search, fabricated coordinates or raw tones.
    let mut ordinal_context=BTreeSet::new();
    let (mut correspondence,estimate)=if dense{
        let mut rows=Vec::new();for r in references{b.check()?;rows.push(reciprocal(parent,r,b)?);}(rows,estimate)
    }else{
        let base=(||->Option<u64>{visible.checked_mul(c.checked_mul(40)?.checked_add(views.checked_mul(32)?)?.checked_add(128)?)?.checked_add(1024)})();
        let core=base.and_then(|bytes|visible.checked_mul(views)?.checked_mul(c.checked_mul(32)?.checked_add(16)?)?.checked_add(bytes.checked_mul(3)?));
        let calibration=visible.checked_mul(views.saturating_add(1)).and_then(|n|n.checked_mul(c)).and_then(|n|n.checked_mul(256));
        let scan=(parent.support.len()as u64).checked_mul(views).and_then(|v|v.checked_mul(16));
        let reserve=core.zip(calibration).zip(scan).and_then(|((v,r),scan)|v.checked_add(r)?.checked_add(scan));
        let (Some(base),Some(core),Some(reserve),Some(scan))=(base,core,reserve,scan)else{return Ok(envelope("resource-deferred",Vec::new()));};
        if base>b.limits.output_bytes||base>=b.limits.memory_bytes||reserve>=b.limits.work.saturating_sub(b.work){return Ok(envelope("resource-deferred",Vec::new()));}
        let work_limit=b.limits.work;let memory_limit=b.limits.memory_bytes;
        b.limits.work=work_limit-reserve;b.limits.memory_bytes=memory_limit-base;
        let measured=context::ordinal_consensus(parent,references,b);
        b.limits.work=work_limit;b.limits.memory_bytes=memory_limit;
        let Some(rows)=measured? else{return Ok(envelope("resource-deferred",Vec::new()));};
        b.charge(scan,0)?;
        for i in 0..parent.support.len(){if i%parent.w==0{b.check()?;}if rows.iter().filter(|r|r[i].is_some()).count()>=2{ordinal_context.insert(i);}}
        (rows,Some((core,base)))
    };
    let original=(perspective&&dense).then(||correspondence.clone());
    let mut recovered=BTreeMap::<(usize,usize),Recovered>::new();let mut recovery_deferred=recovery&&!dense;let mut perspective_deferred=perspective&&!dense;let mut curved_deferred=perspective&&!dense;
    if recovery&&dense{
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
    if let Some(original)=original{
        let base=estimate.unwrap().1;
        let core=visible.checked_mul(views).and_then(|n|n.checked_mul(c.checked_mul(32)?.checked_add(16)?)).and_then(|n|n.checked_add(base.checked_mul(3)?));
        let potential=visible.checked_mul(views).and_then(|v|v.checked_mul(512));
        if core.is_none_or(|v|v>b.limits.work.saturating_sub(b.work))||potential.is_none_or(|v|v>b.limits.output_bytes.saturating_sub(base)||v>b.limits.memory_bytes.saturating_sub(base)){
            perspective_deferred=true;curved_deferred=true;
        }else{
            let mut trial=correspondence.clone();let original_limit=b.limits.work;b.limits.work=original_limit-core.unwrap();
            let mut rows=BTreeMap::new();
            let result=(||->Result<()>{for (v,r) in references.iter().enumerate(){match perspective_neighbors(parent,r,&original[v],&mut trial[v],false,b)?{
                Some(found)=>for row in found{rows.insert((row.parent,v),row);},
                None=>{perspective_deferred=true;break;}
            }}Ok(())})();b.limits.work=original_limit;result?;
            if !perspective_deferred{correspondence=trial;recovered.extend(rows);}
            // A genuinely curved deformation may not admit an affine or
            // homography chart. Try independently held nonfolding curved
            // geometry only on remaining unmatched actual visible cells.
            let potential=visible.checked_mul(views).and_then(|v|v.checked_mul(512));
            if core.is_none_or(|v|v>b.limits.work.saturating_sub(b.work))||
                potential.is_none_or(|v|v>b.limits.output_bytes.saturating_sub(base)||v>b.limits.memory_bytes.saturating_sub(base)){
                curved_deferred=true;
            }else{
                let mut trial=correspondence.clone();let original_limit=b.limits.work;b.limits.work=original_limit-core.unwrap();
                let mut rows=BTreeMap::new();
                let result=(||->Result<()>{for(v,r)in references.iter().enumerate(){match perspective_neighbors(parent,r,&original[v],&mut trial[v],true,b)?{
                    Some(found)=>for row in found{rows.insert((row.parent,v),row);},
                    None=>{curved_deferred=true;break;}
                }}Ok(())})();b.limits.work=original_limit;result?;
                if !curved_deferred{correspondence=trial;recovered.extend(rows);}
            }

        }
    }
    // Independent context closes reference cycles across actual views.
    // Keep ordinary consensus, its already affordable assessment and
    // output work reserved. Optional local evidence may not starve
    // existing observation or alter an independently held chart.
    let base=estimate.unwrap().1;
    let core=visible.checked_mul(views).and_then(|n|n.checked_mul(c.checked_mul(32)?.checked_add(16)?))
        .and_then(|n|n.checked_add(base.checked_mul(3)?));
    let available=b.limits.work.saturating_sub(b.work);
    let mut contextual=BTreeSet::new();
    if let Some(core)=core.filter(|n|dense&&*n<=available){
        let evaluation=if recovery{core}else{estimate.unwrap().0};
        let reserve=if assess{evaluation.checked_add(visible.saturating_mul(1024)).filter(|n|*n<=available).unwrap_or(core).max(core)}else{core};
        let limit=b.limits.work;b.limits.work=limit-reserve;
        let result=(||->Result<()>{
            if let Some(context)=context::consensus(parent,references,b)?{
                let protected=recovered.keys().copied().collect::<BTreeSet<_>>();
                contextual=context::reconcile(&mut correspondence,&context,&protected,b)?;
            }
            // Optional partial silhouettes cannot supersede the complete
            // contextual cycles or independently held geometry. Retain the
            // same raw source-envelope gate for actually applied directions.
            let mut partial_context=BTreeSet::new();
            if let Some(partial)=context::partial_consensus(parent,references,b)?{
                let mut protected=recovered.keys().copied().collect::<BTreeSet<_>>();
                for &i in &contextual{for v in 0..references.len(){protected.insert((i,v));}}
                partial_context=context::reconcile(&mut correspondence,&partial,&protected,b)?;
            }
            // Exact ordering can recover nonlinear positive tones. Never
            // displace already corroborated full/partial contrast or held
            // geometry. Rank equality is not absolute appearance agreement.
            if let Some(order)=context::ordinal_consensus(parent,references,b)?{
                let mut protected=recovered.keys().copied().collect::<BTreeSet<_>>();
                for &i in contextual.iter().chain(partial_context.iter()){for v in 0..references.len(){protected.insert((i,v));}}
                b.charge((parent.support.len()as u64).checked_mul(views).and_then(|n|n.checked_mul(28)).ok_or("E_LIMIT: ordinal protection scan")?,0)?;
                // The added witness must not replace any existing measured
                // two-source direction. A single uncorroborated match has
                // not contributed appearance to the ordinary creation.
                for i in 0..parent.support.len(){if correspondence.iter().filter(|rows|rows[i].is_some()).count()>=2{
                    for v in 0..references.len(){protected.insert((i,v));}
                }}
                // Same-key agreement at already protected cells is not an
                // additional calibrated intervention.
                let mut order=order;
                for i in 0..parent.support.len(){if (0..references.len()).any(|v|protected.contains(&(i,v))){for rows in &mut order{rows[i]=None;}}}
                ordinal_context=context::reconcile(&mut correspondence,&order,&protected,b)?;
            }
            Ok(())
        })();
        b.limits.work=limit;result?;
    }
    let mut cells=Vec::new();let mut intervals=Vec::new();let mut recovery_proof=Vec::new();
    let recovery_bytes=if recovery{(recovered.len()as u64).saturating_mul(512)}else{0};
    // When the indexed-only mechanism is selected, keep enough work for
    // its actual appearance calibration before optional diagnostic records.
    // Otherwise an affordable exact correspondence could be found, then
    // silently lose all its directions just because an assessment fit alone.
    let indexed_calibration=if dense{Some(0)}else{(ordinal_context.len()as u64).checked_mul(views.saturating_add(1)).and_then(|n|n.checked_mul(c)).and_then(|n|n.checked_mul(256))};
    let retain=assess&&if recovery{
        estimate.is_some_and(|(_,bytes)|visible.checked_mul(views.saturating_mul(32).saturating_add(768)).and_then(|n|bytes.checked_add(n)).and_then(|n|n.checked_add(recovery_bytes)).is_some_and(|n|n<=b.limits.output_bytes&&n<=b.limits.memory_bytes)&&visible.checked_mul(views).and_then(|n|n.checked_mul(c.checked_mul(32)?.checked_add(16)?)).and_then(|n|n.checked_add(bytes.checked_mul(3)?)).and_then(|n|n.checked_add(visible.saturating_mul(1024))).and_then(|n|n.checked_add(indexed_calibration?)).is_some_and(|n|n<=b.limits.work.saturating_sub(b.work)))
    }else{
        estimate.is_some_and(|(work,bytes)|visible.checked_mul(768).and_then(|n|bytes.checked_add(n)).is_some_and(|n|n<=b.limits.output_bytes&&n<=b.limits.memory_bytes)&&work.checked_add(visible.saturating_mul(1024)).and_then(|n|n.checked_add(indexed_calibration?)).is_some_and(|n|n<=b.limits.work.saturating_sub(b.work)))
    };
    // Source-relative appearance is an additional material observation,
    // available only after independent context cycles close. Admit its
    // complete per-cell/channel/ring work without consuming the original
    // measured consensus or optional assessment grant.
    let relative_work=(contextual.len()as u64).checked_mul(views.saturating_add(1)).and_then(|n|n.checked_mul(c)).and_then(|n|n.checked_mul(64));
    let relative_enabled=relative_work.zip(core).is_some_and(|(work,ordinary)|{
        let needed=if retain{ordinary.checked_add(visible.saturating_mul(1024))}else{Some(ordinary)};
        needed.and_then(|n|n.checked_add(work)).is_some_and(|n|n<=b.limits.work.saturating_sub(b.work))
    });
    let ordinal_work=(ordinal_context.len()as u64).checked_mul(views.saturating_add(1)).and_then(|n|n.checked_mul(c)).and_then(|n|n.checked_mul(256));
    let ordinal_enabled=ordinal_work.zip(core).is_some_and(|(work,ordinary)|{
        let needed=if retain{ordinary.checked_add(visible.saturating_mul(1024))}else{Some(ordinary)};
        needed.and_then(|n|n.checked_add(work)).and_then(|n|n.checked_add(if relative_enabled{relative_work.unwrap_or(0)}else{0})).is_some_and(|n|n<=b.limits.work.saturating_sub(b.work))
    });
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
            let mut d=if scale>0.&&range<=scale{(p.clamp(low,high)-p).clamp(-scale,scale)*0.35*(1.-range/scale)*confidence}else{0.};
            let mut interval=(scale>0.&&range<scale).then_some((low,high,scale,false));
            if ordinal_context.contains(&i){
                // The source lighting may be nonlinear: the exact ordering
                // alone never authorizes raw tone or relative-contrast transfer.
                d=0.;interval=None;
                if ordinal_enabled{
                b.charge((agreed.len()as u64+1).checked_mul(256).ok_or("E_LIMIT: local ordinal calibration work")?,0)?;
                let bracket=if dense{context::ordinal_envelope(parent,k,i,references,&agreed)}else{context::ordinal_envelope_resilient(parent,k,i,references,&agreed)};
                if let Some((lo,hi,parent_scale))=bracket{
                    d=(p.clamp(lo,hi)-p).clamp(-parent_scale,parent_scale)*0.35*(1.-(hi-lo)/parent_scale)*confidence;
                    interval=Some((lo,hi,parent_scale,false));
                }
                }
            }
            if interval.is_none()&&relative_enabled&&contextual.contains(&i){
                // If independent raw appearance disagrees (for instance
                // due to lighting, color grade or style), transfer only
                // measured relative structure from the corroborated ring.
                // No absolute reference value or invented hidden geometry.
                b.charge((agreed.len()as u64+1).checked_mul(64).ok_or("E_LIMIT: local contrast appearance work")?,0)?;
                if let Some((observed,parent_scale))=context::center_contrast(parent,k,i){
                    let contrast=agreed.iter().map(|(v,j,_)|context::center_contrast(&references[*v],k,*j).map(|p|p.0)).collect::<Option<Vec<_>>>();
                    if let Some(contrast)=contrast{
                        let lo=contrast.iter().copied().fold(f64::INFINITY,f64::min);
                        let hi=contrast.iter().copied().fold(f64::NEG_INFINITY,f64::max);
                        if hi-lo<1.{
                            d=(observed.clamp(lo,hi)-observed).clamp(-1.,1.)*parent_scale*0.35*(1.-(hi-lo))*confidence;
                            if !d.is_finite(){return Err("E_NUMERIC: relative K01 appearance direction".into());}
                            interval=Some((lo,hi,1.,true));
                        }
                    }
                }
            }
            direction.push(d);
            if retain{if let Some((lo,hi,scale,relative))=interval{
                let trust=confidence*(1.-(hi-lo)/scale)*agreed.iter().map(|(v,j,_)|references[*v].support[*j]).fold(parent.support[i],f64::min);
                if trust>0.&&strongest.as_ref().is_none_or(|(old,_)|trust>*old){
                    let mut row=json!({"index":i,"channel":k,"low":lo,"high":hi,"scale":scale,"confidence":trust,"witnesses":agreed.iter().map(|(v,j,_)|[*v,*j]).collect::<Vec<_>>()});
                    if relative{row["observation"]=json!("source-ring-contrast/1");}
                    else if ordinal_context.contains(&i){row["observation"]=json!("source-ordinal-bracket/1");}
                    strongest=Some((trust,row));
                }
            }}
        }
        let has_interval=strongest.is_some();let has_direction=direction.iter().any(|d|*d!=0.);
        if has_interval||has_direction{for (view,_,_) in &agreed{if let Some(row)=recovered.get(&(i,*view)){
            let mut proof=json!({"index":i,"view":view,"cell":row.source,"anchors":row.anchors,"heldOutResidualCells":row.residual});
            if perspective{proof["model"]=json!(row.model);}recovery_proof.push(proof);
        }}}
        if let Some((_,row))=strongest{intervals.push(row);}
        if has_direction{
            cells.push(json!({"index":i,"delta":direction,"witnesses":agreed.iter().map(|(v,j,_)|[*v,*j]).collect::<Vec<_>>() }));
        }
    }
    let mut result=envelope("measured",cells);
    if recovery{result["recovery"]=json!({"schema":if perspective{PERSPECTIVE}else{RECOVERY},"status":if recovery_deferred&&(!perspective||perspective_deferred&&curved_deferred){"resource-deferred"}else{"measured"},"witnesses":recovery_proof});
        if perspective{result["recovery"]["perspectiveStatus"]=json!(if perspective_deferred{"resource-deferred"}else{"measured"});
            result["recovery"]["curvedStatus"]=json!(if curved_deferred{"resource-deferred"}else{"measured"});}}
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
            let perspective=recovery["schema"]==PERSPECTIVE;
            if (!perspective&&recovery["schema"]!=RECOVERY)||perspective&&!matches!(recovery["perspectiveStatus"].as_str(),Some("measured"|"resource-deferred"))||!matches!(recovery["status"].as_str(),Some("measured"|"resource-deferred")){return Err("E_SCOPE: actual affine recovery protocol".into());}
            if recovery.get("curvedStatus").is_some()&&(!perspective||!matches!(recovery["curvedStatus"].as_str(),Some("measured"|"resource-deferred"))){return Err("E_SCOPE: actual curved geometry status".into());}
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
                let projective=perspective&&row["model"]=="projective";let curved=perspective&&row["model"]=="curved";let chart=projective||curved;
                if perspective&&!matches!(row["model"].as_str(),Some("affine"|"projective"|"curved"))||projective&&recovery["perspectiveStatus"]!="measured"||curved&&recovery["curvedStatus"]!="measured"{return Err("E_EVIDENCE: actual projective recovery status".into());}
                if i>=extent||v>=views||j>=extent||anchors.len()<(if curved{7}else if projective{5}else{4})||!seen.insert((i,v))||
                    row["heldOutResidualCells"].as_f64().is_none_or(|r|!(0.0..=1.+1e-12).contains(&r))||
                    anchors.iter().any(|[p,q]|*p>=extent||*q>=extent||*p==i||*q==j||!a.insert(*p)||!z.insert(*q)||
                        !chart&&((p%w).abs_diff(i%w)>1||(p/w).abs_diff(i/w)>1))||
                    !incidence.contains(&(i,v,j)){
                    return Err("E_EVIDENCE: exact independent affine recovery witness".into());
                }
                // The actual expensive held-out chart was constructed before
                // the private signed plan. Each window verifies its digest
                // and exact distinct sector/feature incidence, avoiding
                // repeating every source chart fit for each output tile.
                if chart{
                    let mut sectors=BTreeSet::new();
                    if anchors.len()>8||anchors.iter().any(|a|!sectors.insert(direction_sector(i,a[0],w))){
                        return Err("E_EVIDENCE: actual projective chart directional support".into());
                    }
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

fn validate_intervals(raw:&Value,c:usize,views:usize)->Result<Vec<(usize,usize,f64,f64,f64,f64,&'static str)>>{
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
        let observation=match row.get("observation").map(Value::as_str){None=>"absolute",Some(Some("source-ring-contrast/1"))=>"source-ring-contrast/1",Some(Some("source-ordinal-bracket/1"))=>"source-ordinal-bracket/1",_=>return Err("E_INTEGRITY: unknown local observation".into())};
        if row.as_object().is_none_or(|m|m.len()!=7+usize::from(observation!="absolute"))||observation=="source-ring-contrast/1"&&scale!=1.||
            lo>hi||scale<=0.||hi-lo>=scale||trust<=0.||trust>1.||witnesses.len()<2||witnesses.iter().any(|[v,j]|*v>=views||*j>=n||!distinct.insert(*v)){return Err("E_EVIDENCE: independent stable local source interval".into());}
        out.push((i,k,lo,hi,scale,trust,observation));
    }Ok(out)
}
pub(super) fn assess(raw:&Value,observed:&LocalMap,views:usize,b:&mut Budget<'_>)->Result<Option<Value>>{
    if raw.get("assessment").is_none(){return Ok(None)}
    if raw["grid"]!=json!([observed.w,observed.h]){return Err("E_SHAPE: actual candidate local grid".into())}
    let intervals=validate_intervals(raw,observed.c,views)?;
    let mut measured=Vec::new();
    for &(i,k,lo,hi,scale,trust,observation) in &intervals{
        b.branch()?;if observed.support[i]<=0.{continue}
        let v=if observation=="source-ring-contrast/1"{
            b.charge(64,0)?;
            let Some((v,_))=context::center_contrast(observed,k,i)else{continue};v
        }else{observed.value(k,i)};
        let distance=(v-v.clamp(lo,hi)).abs()/scale;
        if !distance.is_finite(){return Err("E_NUMERIC: local source residual".into())}
        let mut row=json!({"index":i,"channel":k,"support":observed.support[i],"confidence":trust,"distance":distance});
        if observation!="absolute"{row["observation"]=json!(observation);}
        measured.push(row);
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
    #[test]fn ordinary_reference_plan_produces_local_direction_for_curved_cross_source_pose()->Result<()>{
        // Two full 33×33 reference searches plus the independent affine,
        // projective and curved chart fits have a >300M work preflight.
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:1_000_000_000,..Default::default()},&stop);
        let w=33usize;let center=16i32;let target=(center as usize)*w+center as usize;
        let mut p=vec![10.;w*w];let mut z=vec![0.;w*w];let mut a=vec![0.;w*w];
        let mut v=1.;
        for y in [-8i32,0,8]{for x in [-8i32,0,8]{
            if x==0&&y==0{continue}
            let index=((center+y)as usize)*w+(center+x)as usize;p[index]+=v;
            let sx=center+x+3*y*y/64;let sy=center+y+3*x*x/64;
            z[sy as usize*w+sx as usize]=v;
            let sx=center+x-3*y*y/64;let sy=center+y+3*x*x/64;
            a[sy as usize*w+sx as usize]=v;v+=1.;
        }}
        let map=|values|{let mut result=observed(values,vec![1.;w*w]);result.w=w;result.h=w;result};
        let parent=map(p);let sources=[map(z),map(a)];
        assert!(reciprocal(&parent,&sources[0],&mut b)?[target].is_none());
        let plan=plan_perspective(&sources,&parent,true,&mut b)?;
        let row=plan["cells"].as_array().unwrap().iter().find(|r|r["index"]==json!(target)).expect("ordinary curved identity direction");
        assert!(row["delta"][0].as_f64().unwrap()<0.);
        assert_eq!(row["witnesses"],json!([[0,target],[1,target]]));
        let witnesses=plan["recovery"]["witnesses"].as_array().unwrap();
        assert_eq!(witnesses.iter().filter(|r|r["index"]==json!(target)&&r["model"]=="curved").count(),2);
        let field=Field::parse(&plan,1,2)?;let mut weights=BTreeMap::new();
        field.accumulate((center as f64+0.5)/w as f64,(center as f64+0.5)/w as f64,1.,&mut weights);
        let (direction,mass)=field.direction(0,&weights);assert!(mass>0.&&direction<0.);
        let mut tamper=plan.clone();tamper["recovery"]["curvedStatus"]=json!("resource-deferred");assert!(Field::parse(&tamper,1,2).is_err());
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

    #[test]fn indexed_local_appearance_retains_exact_large_grid_observations_when_dense_search_is_unaffordable()->Result<()>{
        let w=65usize;let n=w*w;let center=(w/2)*w+w/2;
        let values=(0..n).map(|i|{let v=(i as u64+1).wrapping_mul(0x9e3779b97f4a7c15);0.1+((v^(v>>23)).rotate_left(17)%65519)as f64/65519.}).collect::<Vec<_>>();
        let map=|values:Vec<f64>|{let mut result=observed(values,vec![1.;n]);result.w=w;result.h=w;result};
        let exact=values[center];let mut changed=values.clone();changed[center]+=0.4;
        let parent=map(changed);let first=map(values.iter().map(|v|v.powf(3.2)).collect());let second=map(values.iter().map(|v|v.powf(0.31)).collect());
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:75_000_000,memory_bytes:128<<20,output_bytes:16<<20,..Default::default()},&stop);
        let plan=plan_perspective(&[first.clone(),second.clone()],&parent,true,&mut b)?;
        assert_eq!(plan["status"],"measured");assert_eq!(plan["recovery"]["status"],"resource-deferred");assert_eq!(plan["recovery"]["curvedStatus"],"resource-deferred");
        assert!(plan["recovery"]["witnesses"].as_array().unwrap().is_empty());
        let field=Field::parse(&plan,1,2)?;let mut weights=BTreeMap::new();field.accumulate((w/2)as f64/w as f64+0.5/w as f64,(w/2)as f64/w as f64+0.5/w as f64,1.,&mut weights);
        let (direction,mass)=field.direction(0,&weights);assert!(mass>0.&&direction<0.);
        assert!(((parent.value(0,center)+direction)-exact).abs()<(parent.value(0,center)-exact).abs());
        let row=plan["cells"].as_array().unwrap().iter().find(|r|r["index"]==json!(center)).unwrap();assert_eq!(row["witnesses"],json!([[0,center],[1,center]]));
        let unrelated=map((0..n).map(|i|{let v=(i as u64+47).wrapping_mul(i as u64+101).wrapping_mul(0xbf58476d1ce4e5b9);0.1+((v^(v>>21)).rotate_right(11)%65521)as f64/65521.}).collect());
        let mut b=Budget::new(crate::operative::Limits{work:75_000_000,memory_bytes:128<<20,output_bytes:16<<20,..Default::default()},&stop);
        let negative=plan_perspective(&[first,unrelated],&parent,true,&mut b)?;
        assert!(negative["cells"].as_array().unwrap().iter().all(|r|r["index"]!=json!(center)));
        Ok(())
    }

}
