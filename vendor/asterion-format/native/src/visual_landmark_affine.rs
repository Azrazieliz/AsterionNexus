//! Recurring positive-view affine geometry. Separate from rigid alignment
//! and from calibrated identity. A wider geometric family is retained only
//! when it supports previously missed, source-disjoint originals.
use super::{Point,parse,nearest,register,held,root,root_from_chart};
use crate::{operative::Budget,Result};
use serde_json::{json,Value};
use std::collections::BTreeSet;

#[path="visual_landmark_articulated.rs"]mod articulated;
pub(super) fn learn_articulated(rows:&[Value],distinct:&[usize],b:&mut Budget<'_>)->Result<Option<Value>>{articulated::learn(rows,distinct,b)}
pub(super) fn compare_articulated(atlas:&Value,query:&Value,b:&mut Budget<'_>)->Result<Value>{articulated::compare(atlas,query,b)}
#[path="visual_landmark_polar_atlas.rs"]mod polar_atlas;
pub(super) fn learn_polar(rows:&[Value],distinct:&[usize],b:&mut Budget<'_>)->Result<Option<Value>>{polar_atlas::learn(rows,distinct,b)}
pub(super) fn compare_polar(atlas:&Value,query:&Value,b:&mut Budget<'_>)->Result<Value>{polar_atlas::compare(atlas,query,b)}
pub(super) fn learn_chromatic(rows:&[Value],distinct:&[usize],b:&mut Budget<'_>)->Result<Option<Value>>{polar_atlas::learn_chromatic(rows,distinct,b)}
pub(super) fn compare_chromatic(atlas:&Value,query:&Value,b:&mut Budget<'_>)->Result<Value>{polar_atlas::compare_chromatic(atlas,query,b)}
pub(super) fn compare_scaled_polar(atlas:&Value,query:&Value,b:&mut Budget<'_>)->Result<Value>{polar_atlas::compare_scaled(atlas,query,b)}
pub(super) fn compare_partial_polar(atlas:&Value,query:&Value,b:&mut Budget<'_>)->Result<Value>{polar_atlas::compare_partial(atlas,query,b)}
#[path="visual_landmark_registered.rs"]mod registered;
pub(super) fn learn_registered(rows:&[Value],distinct:&[usize],b:&mut Budget<'_>)->Result<Option<Value>>{registered::learn(rows,distinct,b)}
pub(super) fn compare_registered(atlas:&Value,query:&Value,b:&mut Budget<'_>)->Result<Value>{registered::compare(atlas,query,b)}
pub(super) fn learn_registered_angular(rows:&[Value],distinct:&[usize],b:&mut Budget<'_>)->Result<Option<Value>>{registered::learn_angular(rows,distinct,b)}
#[path="visual_landmark_curved.rs"]mod curved;
pub(super) fn learn_curved(rows:&[Value],distinct:&[usize],b:&mut Budget<'_>)->Result<Option<Value>>{curved::learn(rows,distinct,b)}
pub(super) fn compare_curved(atlas:&Value,query:&Value,b:&mut Budget<'_>)->Result<Value>{curved::compare(atlas,query,b)}
const SCHEMA:&str="asterion.character-affine-view-atlas/1";
type Pair=(usize,usize);
#[derive(Clone,Copy)]
struct Matrix{a:f64,b:f64,c:f64,d:f64}
impl Matrix{
    fn apply(self,[x,y]:[f64;2])->[f64;2]{[self.a*x+self.b*y,self.c*x+self.d*y]}
    fn det(self)->f64{self.a*self.d-self.b*self.c}
    fn invert(self)->Option<Self>{
        let det=self.det();if !det.is_finite()||det.abs()<=f64::MIN_POSITIVE{return None;}
        let m=Self{a:self.d/det,b:-self.b/det,c:-self.c/det,d:self.a/det};
        [m.a,m.b,m.c,m.d].iter().all(|v|v.is_finite()).then_some(m)
    }
    fn mul(self,m:Self)->Self{Self{a:self.a*m.a+self.b*m.c,b:self.a*m.b+self.b*m.d,c:self.c*m.a+self.d*m.c,d:self.c*m.b+self.d*m.d}}
    // Elliptical symmetric localization uncertainty. A highly stretched
    // direction cannot justify a large residual along a compressed axis.
    fn residual(self,[x,y]:[f64;2])->f64{
        let a=1.+self.a*self.a+self.b*self.b;
        let d=1.+self.c*self.c+self.d*self.d;
        let c=self.a*self.c+self.b*self.d;
        let det=a*d-c*c;
        if !det.is_finite()||det<=0.{return f64::INFINITY;}
        (d*x*x-2.*c*x*y+a*y*y)/det
    }
}
fn diff(a:Point,z:Point)->[f64;2]{[a.x-z.x,a.y-z.y]}
fn len2([x,y]:[f64;2])->f64{x*x+y*y}
fn basis(p:Point,q:Point,r:Point)->Option<Matrix>{
    let [a,c]=diff(q,p);let [b,d]=diff(r,p);
    let matrix=Matrix{a,b,c,d};
    // All triangle altitudes must be resolvable at the original pixel
    // uncertainty. A narrow or tiny triangle cannot define a 2D transform.
    let max=len2([a,c]).max(len2([b,d])).max(len2([a-b,c-d]));
    (max>=144.&&matrix.det().powi(2)>=64.*max).then_some(matrix)
}
fn reciprocal(a:&[Point],z:&[Point])->Vec<Pair>{
    let reverse=z.iter().map(|&p|nearest(p,a)).collect::<Vec<_>>();
    a.iter().enumerate().filter_map(|(i,&p)|nearest(p,z).filter(|&j|reverse[j]==Some(i)).map(|j|(i,j))).collect()
}
fn work_bound(a:usize,z:usize)->u64{
    let p=a.min(z)as u64;
    let triples=p.saturating_mul(p.saturating_sub(1)).saturating_mul(p.saturating_sub(2))/6;
    (a as u64).saturating_mul(z as u64).saturating_mul(64)
        .saturating_add(triples.saturating_mul(256+p.saturating_mul(96))).saturating_add(4096)
}
fn left(b:&Budget<'_>)->u64{b.limits.work.saturating_sub(b.work)}
fn fit(a:&[Point],z:&[Point],b:&mut Budget<'_>)->Result<Option<Vec<Pair>>>{
    if a.len()<5||z.len()<5{return Ok(Some(vec![]));}
    if (a.len()as u64).saturating_mul(z.len()as u64).saturating_mul(64)>left(b){return Ok(None);}
    b.charge((a.len()*z.len()*64)as u64,0)?;
    let pairs=reciprocal(a,z);
    fit_pairs(a,z,&pairs,b)
}
fn fit_pairs(a:&[Point],z:&[Point],pairs:&[Pair],b:&mut Budget<'_>)->Result<Option<Vec<Pair>>>{
    if pairs.len()<5{return Ok(Some(vec![]));}
    let n=pairs.len()as u64;
    let worst=n*(n-1)*(n-2)/6*(256+n*96);
    if worst>left(b){return Ok(None);}
    let mut best=Vec::new();let mut tied=false;
    for i in 0..pairs.len()-2{
        b.check()?;
        for j in i+1..pairs.len()-1{
            for k in j+1..pairs.len(){
                let cost=256+(pairs.len()as u64)*96;
                if cost>left(b){return Ok(None);}
                b.charge(cost,0)?;
                let (p,u)=pairs[i];let (q,v)=pairs[j];let (r,w)=pairs[k];
                let Some(src)=basis(a[p],a[q],a[r])else{continue;};
                let Some(dst)=basis(z[u],z[v],z[w])else{continue;};
                if src.det().is_sign_positive()!=dst.det().is_sign_positive(){continue;}
                let Some(inv)=src.invert()else{continue;};
                let transform=dst.mul(inv);
                let Some(reverse)=transform.invert()else{continue;};
                if transform.det()<=0.{continue;}
                let mut support=Vec::new();
                for &(s,h) in pairs{
                    let predicted=transform.apply(diff(a[s],a[p]));let observed=diff(z[h],z[u]);
                    let residual=[predicted[0]-observed[0],predicted[1]-observed[1]];
                    let original=reverse.apply(observed);let target=diff(a[s],a[p]);
                    let backward=[original[0]-target[0],original[1]-target[1]];
                    if transform.residual(residual)<=9.&&reverse.residual(backward)<=9.{support.push((s,h));}
                }
                // Three parameters fit a triangle; two additional reciprocal
                // points must independently support one shared hypothesis.
                if support.len()<5{continue;}
                if support.len()>best.len(){best=support;tied=false;}
                else if support.len()==best.len()&&support!=best{tied=true;}
                if best.len()==pairs.len(){return Ok(Some(best));}
            }
        }
    }
    Ok(Some(if tied{vec![]}else{best}))
}
fn chart(rows:&[Value],points:&[Vec<Point>],anchor:usize,train:&[usize],b:&mut Budget<'_>)->Result<Option<Value>>{
    let a=&points[anchor];let mut counts=vec![0usize;a.len()];let mut supported=Vec::new();
    for &i in train{
        if i==anchor{continue;}
        let Some(pairs)=fit(a,&points[i],b)?else{return Ok(None);};
        if pairs.len()<5{continue;}
        for(k,_)in pairs{counts[k]+=1;}
        supported.push(root(&rows[i])?);
    }
    let stable=counts.iter().enumerate().filter(|(_,count)|**count>=2)
        .map(|(i,_)|rows[anchor]["landmarks"][i].clone()).collect::<Vec<_>>();
    if stable.len()<5{return Ok(Some(Value::Null));}
    Ok(Some(json!({"reference":root(&rows[anchor])?,"width":rows[anchor]["width"],"height":rows[anchor]["height"],
        "landmarks":stable,"supportingViews":supported})))
}
fn rigid_bound(a:usize,z:usize)->u64{
    let p=a.min(z)as u64;(a as u64)*(z as u64)*42+p*p*(p+1)*32+4096
}
pub(super) fn learn(rows:&[Value],distinct:&[usize],b:&mut Budget<'_>)->Result<Option<Value>>{
    let mut train=Vec::new();let mut test=Vec::new();let mut seen=BTreeSet::new();
    let projected=rows.len()as u64*256+distinct.len()as u64*48*64;
    let Some(mut free)=b.limits.memory_bytes.checked_sub(projected)else{return Ok(None);};
    let mut points=vec![Vec::<Point>::new();rows.len()];
    for &i in distinct{
        b.check()?;let row=rows.get(i).ok_or("E_SCOPE: actual affine original")?;
        let source=root(row)?;if !seen.insert(source){return Err("E_CONFLICT: repeated affine original".into());}
        points[i]=parse(row)?;
        if points[i].len()<5{continue;}
        if held(source){test.push(i)}else{train.push(i)}
    }
    if train.len()<3||test.is_empty(){return Ok(None);}
    train.sort_by_key(|&i|root(&rows[i]).unwrap_or(""));test.sort_by_key(|&i|root(&rows[i]).unwrap_or(""));
    let validation=train.iter().map(|&i|test.iter().map(|&j|work_bound(points[i].len(),points[j].len())
        .saturating_add(rigid_bound(points[i].len(),points[j].len()))).fold(0,u64::saturating_add)).max().unwrap_or(0);
    let mut charts=Vec::new();let mut covered=BTreeSet::<String>::new();
    let mut complete=true;
    for &anchor in &train{
        if covered.contains(root(&rows[anchor])?){continue;}
        let reserve=validation.saturating_mul(charts.len()as u64+1);
        let work=train.iter().filter(|&&i|i!=anchor).map(|&i|work_bound(points[anchor].len(),points[i].len())).fold(0,u64::saturating_add);
        if reserve.saturating_add(work)>left(b){complete=false;break;}
        let Some(candidate)=chart(rows,&points,anchor,&train,b)?else{complete=false;break;};
        if candidate.is_null(){continue;}
        let Ok(bytes)=crate::native_program::value_bytes(&candidate,free,0)else{complete=false;break;};
        let Some(remaining)=free.checked_sub(bytes+128)else{complete=false;break;};free=remaining;
        covered.insert(root(&rows[anchor])?.to_owned());
        for v in candidate["supportingViews"].as_array().into_iter().flatten(){if let Some(source)=v.as_str(){covered.insert(source.to_owned());}}
        charts.push(candidate);
    }
    if charts.is_empty()||validation.saturating_mul(charts.len()as u64)>left(b){return Ok(None);}
    let mut measured=Vec::new();let mut gained=0usize;let mut regression=0usize;
    for &i in &test{
        let mut rigid=0usize;let mut affine=0usize;let mut selected=Value::Null;
        for chart in &charts{
            let a=parse(chart)?;let z=&points[i];
            rigid=rigid.max(register(&a,z,b)?.len());
            let Some(pairs)=fit(&a,z,b)?else{return Ok(None);};
            if pairs.len()>affine{affine=pairs.len();selected=chart["reference"].clone();}
        }
        // Never substitute affine evidence for an independently supported
        // rigid view. It is an additional witness only.
        if rigid<4&&affine>=5{gained+=1;}
        if rigid>=5&&affine<rigid{regression+=1;}
        let entry=json!({"source":root(&rows[i])?,"rigidAligned":rigid,"affineAligned":affine,"affineReference":selected});
        let Ok(bytes)=crate::native_program::value_bytes(&entry,free,0)else{return Ok(None);};
        let Some(remaining)=free.checked_sub(bytes+64)else{return Ok(None);};free=remaining;
        measured.push(entry);
    }
    if gained==0||regression>0{return Ok(None);}
    Ok(Some(json!({"schema":SCHEMA,"charts":charts,"assessment":{"sourceDisjoint":true,
        "partition":"source-first-hex-nibble-mod4/1","state":"held-out-affine-view-coverage-gain",
        "fitOriginals":train.len(),"fitFrontierComplete":complete,"heldOutOriginals":test.len(),
        "newlySupportedOriginals":gained,"rigidOnlyOrStrongerOriginals":regression,"heldOut":measured,
        "independentNegativeIdentityEvidence":false,"identityClaim":false}})))
}
pub(super) fn compare(atlas:&Value,query:&Value,b:&mut Budget<'_>)->Result<Value>{
    let assessment=&atlas["assessment"];
    if atlas["schema"]!=SCHEMA||assessment["sourceDisjoint"]!=true||assessment["identityClaim"]!=false||
        assessment["state"]!="held-out-affine-view-coverage-gain"||assessment["newlySupportedOriginals"].as_u64().is_none_or(|n|n==0){
        return Err("E_INTEGRITY: independently assessed affine view atlas".into());
    }
    let charts=atlas["charts"].as_array().filter(|c|!c.is_empty()).ok_or("E_EVIDENCE: actual affine charts")?;
    let z=parse(query)?;
    let mut best=Vec::new();let mut selected=Value::Null;let mut receipts=Vec::new();let mut seen=BTreeSet::new();
    let root_query=root(query)?;
    let mut complete=true;
    let mut free=b.limits.memory_bytes;
    for chart in charts{
        let source=root_from_chart(chart)?;if !seen.insert(source){return Err("E_INTEGRITY: repeated affine view chart".into());}
        let supporters=chart["supportingViews"].as_array().ok_or("E_INTEGRITY: affine supporting originals")?;
        let mut support_seen=BTreeSet::new();
        for v in supporters{
            let original=v.as_str().ok_or("E_INTEGRITY: affine original digest")?;
            let _:crate::neutral::Digest=original.parse()?;
            if original==source||!support_seen.insert(original){return Err("E_INTEGRITY: repeated affine supporting original".into());}
        }
        if support_seen.len()<2{return Err("E_INTEGRITY: recurring affine support".into());}
        if source==root_query||support_seen.contains(root_query){continue;}
        let a=parse(chart)?;
        let Some(pairs)=fit(&a,&z,b)?else{complete=false;break;};
        let candidate=json!({"reference":source,"aligned":pairs.len()});
        let Ok(bytes)=crate::native_program::value_bytes(&candidate,free,0)else{complete=false;break;};
        let Some(remaining)=free.checked_sub(bytes+64)else{complete=false;break;};free=remaining;
        receipts.push(candidate);
        if pairs.len()>best.len(){
            best=pairs.iter().map(|&(i,j)|json!({"reference":[a[i].x,a[i].y],"observed":[z[j].x,z[j].y],
                "differentBits":(a[i].bits^z[j].bits).count_ones()})).collect();
            selected=json!(source);
        }
    }
    // A partial traversal cannot claim that the best observed chart is the
    // best available chart. Even a complete positive-only result is not an
    // identity likelihood or rejection rule.
    Ok(json!({"schema":SCHEMA,"state":if !complete{"resource-pending"}else if best.len()>=5{"positive-geometric-witness"}else{"no-positive-geometric-witness"},
        "complete":complete,"reference":selected,"aligned":best,"charts":receipts,
        "independentNegativeIdentityEvidence":false,"identityClaim":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn view(source:char,mode:u8)->Value{
        let descriptors=[0xaaaaaaaaaaaaaaaau64,0xcccccccccccccccc,0xf0f0f0f0f0f0f0f0,
            0x3333333333333333,0x00ff00ff00ff00ff,0x5555aaaa5555aaaa];
        let positions=[[20,20],[80,20],[20,80],[80,80],[50,45],[100,65]];
        json!({"sha256":source.to_string().repeat(64),"width":400,"height":400,
            "landmarks":positions.iter().zip(descriptors).enumerate().map(|(i,(p,descriptor))|{
                let [x,y]=p.map(|v|v as f64);
                let (u,v)=match mode{
                    1=>(1.6*x+1.1*y+20.,0.1*x+0.45*y+40.), // strong foreshortening/shear
                    2=>(250.-x,y+20.), // reflection: not the accepted geometry
                    3=>{let samples=[[10.,10.],[350.,100.],[190.,30.],[70.,350.],[350.,360.],[180.,200.]];(samples[i][0],samples[i][1])},
                    _=>(x,y),
                };
                json!([u.round()as u64,v.round()as u64,format!("{descriptor:016x}"),1.])
            }).collect::<Vec<_>>()})
    }
    #[test]fn train_only_affine_atlas_recovers_heldout_foreshortening_without_promoting_identity(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:10_000_000,memory_bytes:16<<20,..Default::default()},&cancel);
        let rows=vec![view('1',0),view('2',0),view('3',0),view('4',1)];
        let model=super::super::recurring(&rows,&[0,1,2,3],&mut b).unwrap();
        assert_eq!(model["affineAtlas"]["assessment"]["newlySupportedOriginals"],1);
        assert!(model["affineAtlas"]["charts"].as_array().unwrap().iter().all(|c|c["reference"]!="4".repeat(64)));
        let query=super::super::correspondence(&model,&view('5',1),&mut b).unwrap();
        assert!(query["aligned"].as_array().unwrap().len()<4);
        assert_eq!(query["affineEvidence"]["aligned"].as_array().unwrap().len(),6);
        assert_eq!(query["affineEvidence"]["identityClaim"],false);
        assert_eq!(query["affineEvidence"]["independentNegativeIdentityEvidence"],false);
        for mode in [2,3]{
            let query=super::super::correspondence(&model,&view('6',mode),&mut b).unwrap();
            assert!(query["affineEvidence"]["aligned"].as_array().unwrap().is_empty());
        }
    }
    #[test]fn no_independent_affine_gain_does_not_change_rigid_result(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:10_000_000,memory_bytes:16<<20,..Default::default()},&cancel);
        let rows=vec![view('1',0),view('2',0),view('3',0),view('4',0)];
        let model=super::super::recurring(&rows,&[0,1,2,3],&mut b).unwrap();
        assert!(model.get("affineAtlas").is_none());
        let query=super::super::correspondence(&model,&view('5',0),&mut b).unwrap();
        assert!(query.get("affineEvidence").is_none());assert_eq!(query["aligned"].as_array().unwrap().len(),6);
    }
}
