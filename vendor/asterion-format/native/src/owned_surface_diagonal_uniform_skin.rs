//! A constant spatial palette defines one affine position map, but the
//! weighted linear part can still become singular. Observe the actual
//! asynchronous hierarchy and GLB controls over the entire admitted clock.
use super::{admit_partition,control,cubic,rows,Joint,Palette,Rig,Track};
use crate::{owned_inference::Budget,owned_mechanics::interval::{sqrt_range,Range},
    owned_skin::RotationArc,Result};
use serde_json::json;
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
const Z:Range=Range{low:0.,high:0.,defined:true};
const O:Range=Range{low:1.,high:1.,defined:true};
type M=[[Range;3];3];
fn mul(a:M,b:M)->M{
    std::array::from_fn(|i|std::array::from_fn(|j|(0..3).fold(Z,|sum,k|sum.add(a[i][k].mul(b[k][j])))))
}
fn det(a:M)->Range{
    (0..3).fold(Z,|sum,i|{let j=(i+1)%3;let k=(i+2)%3;
        sum.add(a[0][i].mul(a[1][j].mul(a[2][k]).sub(a[1][k].mul(a[2][j]))))})
}
fn strict(r:Range)->bool{r.defined&&(r.low>0.||r.high<0.)}
fn hull(a:Range,z:Range)->Range{
    if !a.defined||!z.defined{Range::interval(1.,0.)}else{Range::interval(a.low.min(z.low),a.high.max(z.high))}
}
fn include<const N:usize>(out:&mut Option<[Range;N]>,a:[Range;N]){
    *out=Some(match *out{None=>a,Some(old)=>std::array::from_fn(|i|hull(old[i],a[i]))});
}
fn parameter(a:Range,z:Range,t:Range)->Range{
    let u=t.sub(a).div(z.sub(a));
    if u.defined{Range::interval(u.low.max(0.),u.high.min(1.))}else{u}
}
fn bezier<const N:usize>(mut v:[[Range;N];4],degree:usize,u:Range)->[Range;N]{
    // Directed de Casteljau: retain the actual source controls rather than
    // substituting sampled cubic values or a different interpolant.
    for n in (1..=degree).rev(){for i in 0..n{for k in 0..N{
        v[i][k]=v[i][k].mul(O.sub(u)).add(v[i+1][k].mul(u));
    }}}
    v[0]
}
fn track_ranges<const N:usize>(track:&Track<'_>,t:Range,b:&mut Budget,c:&AtomicBool,
    mut span:impl FnMut(usize,Range,&mut Budget,&AtomicBool)->Result<[Range;N]>,
    mut key:impl FnMut(usize,&mut Budget,&AtomicBool)->Result<[Range;N]>)->Result<[Range;N]>{
    let last=track.clock.len()-1;let mut result=None;
    if t.low<=track.time(0)?.high{include(&mut result,key(0,b,c)?);}
    if t.high>=track.time(last)?.low{include(&mut result,key(last,b,c)?);}
    for i in 0..last{
        b.charge(16,c)?;
        let a=track.time(i)?;let z=track.time(i+1)?;
        if t.high<a.low||t.low>z.high{continue;}
        if track.mode=="STEP"{
            // A step has two one-sided values at a clock boundary. Keep
            // both in the enclosure; unresolved cells cannot pass.
            include(&mut result,key(i,b,c)?);
            if t.high>=z.low{include(&mut result,key(i+1,b,c)?);}
        }else{
            include(&mut result,span(i,parameter(a,z,t),b,c)?);
        }
    }
    result.ok_or_else(||"E_CLOCK: no actual control coverage of diagonal skin cell".into())
}
fn scales(j:&Joint<'_>,t:Option<Range>,b:&mut Budget,c:&AtomicBool)->Result<[Range;3]>{
    let (Some(track),Some(t))=(&j.scale_path,t)else{return Ok(j.scale.map(Range::exact));};
    let slot=track.value_slot();
    track_ranges(track,t,b,c,|i,u,b,c|{
        b.charge(48,c)?;
        let a=control::<3>(track,i,slot)?;let z=control::<3>(track,i+1,slot)?;
        Ok(if track.mode=="CUBICSPLINE"{bezier(cubic(track,i,a,z)?,3,u)}
            else{bezier([a,z,[Z;3],[Z;3]],1,u)})
    },|i,_,_|control::<3>(track,i,slot))
}
fn rotation(q:[Range;4],b:&mut Budget,c:&AtomicBool)->Result<M>{
    let length=sqrt_range(q.into_iter().fold(Z,|sum,v|sum.add(v.square())),b,c)?;
    if !length.defined||length.low<=0.{return Ok([[Range::interval(1.,0.);3];3]);}
    let [x,y,z,w]=q.map(|v|v.div(length));let two=Range::exact(2.);
    let d=|a:Range,z:Range|O.sub(two.mul(a.square().add(z.square())));
    let term=|a:Range,z:Range|two.mul(a.add(z));
    Ok([[d(y,z),term(x.mul(y),z.mul(w).neg()),term(x.mul(z),y.mul(w))],
        [term(x.mul(y),z.mul(w)),d(x,z),term(y.mul(z),x.mul(w).neg())],
        [term(x.mul(z),y.mul(w).neg()),term(y.mul(z),x.mul(w)),d(x,y)]])
}
fn rotations(j:&Joint<'_>,t:Option<Range>,b:&mut Budget,c:&AtomicBool)->Result<M>{
    let (Some(track),Some(t))=(&j.rotation_path,t)else{return rotation(j.rotation.map(Range::exact),b,c);};
    let slot=track.value_slot();
    let flat=|m:M|std::array::from_fn::<_,9,_>(|i|m[i/3][i%3]);
    let v=track_ranges(track,t,b,c,|i,u,b,c|{
        if !u.defined{return Ok([Range::interval(1.,0.);9]);}
        let a=control::<4>(track,i,slot)?;let z=control::<4>(track,i+1,slot)?;
        if track.mode=="CUBICSPLINE"{
            Ok(flat(rotation(bezier(cubic(track,i,a,z)?,3,u),b,c)?))
        }else{
            let first=json!({"rotation":track.sample(i,slot)?});
            let last=json!({"rotation":track.sample(i+1,slot)?});
            Ok(flat(RotationArc::read(&first,&last,b,c)?.matrix(u,b,c)?))
        }
    },|i,b,c|Ok(flat(rotation(control::<4>(track,i,slot)?,b,c)?)))?;
    Ok(std::array::from_fn(|i|std::array::from_fn(|k|v[3*i+k])))
}
fn cell(joints:&BTreeMap<usize,Joint<'_>>,weights:&BTreeMap<usize,f64>,t:Option<Range>,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    b.with_live_scope(|b|{
        let mut world=BTreeMap::<usize,M>::new();let mut mixed=[[Z;3];3];
        for (&id,j) in joints{
            b.charge(256,c)?;b.reserve(512)?;
            let s=scales(j,t,b,c)?;let r=rotations(j,t,b,c)?;
            let local=std::array::from_fn(|i|std::array::from_fn(|k|r[i][k].mul(s[k])));
            let w=if let Some(p)=j.parent{mul(*world.get(&p).ok_or("E_BINDING: complete diagonal ancestry")?,local)}else{local};
            world.insert(id,w);
            if let Some(weight)=weights.get(&id){
                let inverse=j.inverse.ok_or("E_BINDING: actual uniform skin inverse")?;
                let linear=std::array::from_fn(|i|std::array::from_fn(|k|Range::exact(inverse[i][k])));
                let m=mul(w,linear);
                for i in 0..3{for k in 0..3{mixed[i][k]=mixed[i][k].add(m[i][k].mul(Range::exact(*weight)));}}
            }
        }
        Ok(det(mixed))
    })
}
pub(super) fn certify(rig:Rig<'_>,palette:&Palette,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    let weights=&palette[0];
    if weights.is_empty()||palette.iter().any(|r|r!=weights){return Err("E_BINDING: actual uniform diagonal skin palette required".into());}
    // Scene evaluation divides by the positive total weight. For an
    // identical spatial palette that denominator is common to all four
    // corners, so rank is exactly the rank of the unnormalized numerator.
    // Reopened binary32 weights may not sum to exactly one even when the
    // authored decimal partition is accepted and all actual slots match.
    // All positive weights were checked by palette admission; retain the
    // ordinary normalization band without requiring exact binary32 unity.
    admit_partition(weights,b,c)?;
    let mut joints=BTreeMap::new();let mut needed=BTreeSet::new();
    needed.extend(weights.keys().copied());
    while let Some(id)=needed.pop_last(){
        b.charge(32,c)?;
        if joints.contains_key(&id){continue;}
        b.reserve(1024)?;
        let j=rig.read_joint_policy(id,weights.contains_key(&id),true,true,b,c)?;
        if let Some(p)=j.parent{needed.insert(p);}
        joints.insert(id,j);
    }
    // A single influence is a composition of individually invertible TRS
    // maps; read_joint_policy already checks all actual scale/rotation keys
    // and cubic normalization throughout every original track.
    if weights.len()==1{
        let j=joints.get(weights.keys().next().unwrap()).ok_or("E_BINDING: actual single support")?;
        let i=j.inverse.ok_or("E_BINDING: actual single inverse bind")?;
        let a=i.map(|row|[row[0],row[1],row[2]]);
        if super::orientation_3d([[0.;3],a[0],a[1],a[2]],b,c)?==std::cmp::Ordering::Equal{
            return Err("E_UNIDENTIFIED: single support inverse bind is singular".into());
        }
        return Ok(1);
    }
    if !strict(cell(&joints,weights,None,b,c)?){
        return Err("E_UNIDENTIFIED: actual default uniform skin blend is singular or unresolved".into());
    }
    let mut end=0f64;
    for j in joints.values(){
        for track in [j.scale_path.as_ref(),j.rotation_path.as_ref()].into_iter().flatten(){
            end=end.max(track.time(track.clock.len()-1)?.high);
        }
    }
    if end==0.{return Ok(1);}
    // The global clock covers independently timed tracks with endpoint
    // holds. Adaptive subdivision is charged to the existing native grant.
    b.reserve(64)?;
    let mut pending=vec![(0f64,end)];let mut accepted=1usize;
    while let Some((lo,hi))=pending.pop(){
        b.charge(32,c)?;
        if strict(cell(&joints,weights,Some(Range::interval(lo,hi)),b,c)?){
            accepted=accepted.checked_add(1).ok_or("E_LIMIT: uniform skin proof cells")?;
            continue;
        }
        for t in [lo,hi]{
            if !strict(cell(&joints,weights,Some(Range::exact(t)),b,c)?){
                return Err("E_UNIDENTIFIED: uniform skin collapses or is unresolved at actual clock boundary".into());
            }
        }
        let mid=lo+(hi-lo)*0.5;
        if mid==lo||mid==hi{return Err("E_UNIDENTIFIED: unresolved uniform skin rank on actual continuous clock".into());}
        let growth=pending.len().checked_add(2).ok_or("E_LIMIT: uniform skin frontier")?.saturating_sub(pending.capacity());
        if growth!=0{b.reserve(u64::try_from(growth)?.checked_mul(32).ok_or("E_LIMIT: uniform skin frontier")?)?;pending.try_reserve_exact(2)?;}
        pending.push((mid,hi));pending.push((lo,mid));
    }
    Ok(accepted)
}
