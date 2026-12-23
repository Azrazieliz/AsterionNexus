//! Continuous bind-space proof for actual authored or reopened morph tracks.
//! After the affine field prerequisite, the diagonal is interchangeable
//! throughout precisely those spans where the posed plane stays rank two.
use crate::{native_geometry::exact_affine_enclosure,owned_inference::Budget,owned_mechanics::interval::Range,Result};
use serde_json::Value;
use std::sync::atomic::AtomicBool;

const ZERO:Range=Range{low:0.,high:0.,defined:true};
type Edge=[Range;3];
type Controls=[[Edge;4];2];
type Minors=[[Range;7];3];

fn array(v:&Value)->Result<&[Value]>{Ok(v.as_array().ok_or("E_TYPE: actual diagonal morph path array")?)}
fn finite(v:&Value)->Result<f64>{super::exact_scalar(v)}

pub(crate) struct Track<'a>{pub(super) mode:&'a str,pub(super) clock:&'a [Value],samples:&'a [Value],native:bool,width:usize}
impl<'a> Track<'a>{
    pub(super) fn read(value:&'a Value,clock:&'a Value,native:bool,width:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let mode=value["interpolation"].as_str().filter(|s|matches!(*s,"LINEAR"|"STEP"|"CUBICSPLINE"))
            .ok_or("E_BINDING: actual supported diagonal morph interpolation")?;
        let clock=array(clock)?;let samples=array(&value["samples"])?;
        let factor=if !native&&mode=="CUBICSPLINE"{3}else{1};
        if clock.is_empty()||width==0||clock.len().checked_mul(factor)!=Some(samples.len())||
            !native&&value["sampleWidth"].as_u64()!=Some(u64::try_from(width)?){
            return Err("E_BINDING: complete diagonal morph path clock and target extent".into());
        }
        let track=Self{mode,clock,samples,native,width};
        let mut previous=None::<Range>;
        for i in 0..clock.len(){
            let time=track.time(i)?;
            if !time.defined||time.low<0.||previous.is_some_and(|p|p.high>=time.low){
                return Err("E_CLOCK: directed, strictly increasing diagonal morph times".into());
            }
            previous=Some(time);
            let slots=if mode=="CUBICSPLINE"{3}else{1};
            for slot in 0..slots{
                for value in track.sample(i,slot)?{b.charge(8,c)?;finite(value)?;}
            }
        }
        Ok(track)
    }
    pub(super) fn value_slot(&self)->usize{usize::from(self.mode=="CUBICSPLINE")}
    pub(super) fn sample(&self,k:usize,slot:usize)->Result<&'a [Value]>{
        let row=if self.mode!="CUBICSPLINE"{&self.samples[k]}else if self.native{
            let triplet=array(&self.samples[k])?;
            if triplet.len()!=3{return Err("E_BINDING: exact ordered native morph tangent/value/tangent".into());}
            &triplet[slot]
        }else{&self.samples[k*3+slot]};
        let row=array(row)?;
        if row.len()!=self.width{return Err("E_BINDING: actual diagonal morph control width".into());}
        Ok(row)
    }
    pub(super) fn time(&self,i:usize)->Result<Range>{
        let row=&self.clock[i];
        if self.native&&row.is_object(){
            let n=row["numerator"].as_u64().ok_or("E_CLOCK: exact nonnegative morph clock numerator")?;
            let d=row["denominator"].as_u64().filter(|d|*d>0).ok_or("E_CLOCK: positive morph clock denominator")?;
            if n==0{return Ok(ZERO);}
            let enclosed_u64=|v:u64|{
                // Exact halves fit in binary64; direct the recombination of
                // the integer instead of treating a rounded cast as exact.
                Range::exact((v>>32) as f64).mul(Range::exact(4_294_967_296.))
                    .add(Range::exact((v&0xffff_ffff) as f64))
            };
            let q=enclosed_u64(n).div(enclosed_u64(d));
            return Ok(Range::interval(q.low.max(0.),q.high));
        }
        Ok(Range::exact(finite(row)?))
    }
    fn encoded_time(&self,i:usize)->Result<f64>{
        let row=&self.clock[i];
        let value=if row.is_object(){
            row["numerator"].as_u64().ok_or("E_CLOCK: actual authored clock numerator")? as f64/
                row["denominator"].as_u64().filter(|n|*n>0).ok_or("E_CLOCK: actual authored clock denominator")? as f64
        }else{finite(row)?};
        let result=f64::from(value as f32);
        if !result.is_finite(){return Err("E_CLOCK: authored time cannot use the GLB binary32 clock".into());}
        Ok(result)
    }
}

fn extent(part:&Value)->Result<usize>{
    part.get("morphTargets").or_else(||part.get("morph_targets")).map(|v|array(v).map(|rows|rows.len())).unwrap_or(Ok(0))
}

pub(crate) fn native_track<'a>(timeline:&'a Value,component:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Track<'a>>>{
    if timeline["channels"].is_null(){return Ok(None);}
    let mut result=None;
    for row in array(&timeline["channels"])?{
        b.charge(24,c)?;
        if row["path"]!="weights"||row["target"]["id"]!=component["id"]{continue;}
        if row["target"]["kind"]!="component"||result.is_some(){
            return Err("E_BINDING: one actual native morph path per protected diagonal component".into());
        }
        result=Some(Track::read(row,row.get("times").unwrap_or(&timeline["times"]),true,extent(component)?,b,c)?);
    }
    Ok(result)
}

pub(crate) fn reopened_track<'a>(decoded:&'a Value,mesh:usize,component:&Value,native:Option<&Track<'_>>,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Track<'a>>>{
    let width=extent(component)?;
    let mut node=None;
    for row in array(&decoded["nodes"])?{
        b.charge(8,c)?;
        if row["mesh"].as_u64()==Some(u64::try_from(mesh)?)&&node.replace(row["index"].as_u64()
            .ok_or("E_EXPORT: actual protected morph owner node")?).is_some(){
            return Err("E_EXPORT: ambiguous protected morph component instance".into());
        }
    }
    let node=node.ok_or("E_EXPORT: missing actual protected morph component node")?;
    let mut actual=None;
    if !decoded["animations"].is_null(){
        for animation in array(&decoded["animations"])?{
            for row in array(&animation["channels"])?{
                b.charge(24,c)?;
                if row["target"]["node"].as_u64()!=Some(node)||row["target"]["path"]!="weights"{continue;}
                if actual.is_some(){return Err("E_EXPORT: extra animation drives the protected diagonal's morphs".into());}
                actual=Some(Track::read(row,&row["times"],false,width,b,c)?);
            }
        }
    }
    compare_reopened(native,actual.as_ref(),b,c)?;
    Ok(actual)
}

pub(super) fn compare_reopened(native:Option<&Track<'_>>,actual:Option<&Track<'_>>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    match (native,actual){
        (None,None)=>return Ok(()),
        (Some(native),Some(actual))=>{
            if native.mode!=actual.mode||native.clock.len()!=actual.clock.len()||native.width!=actual.width{
                return Err("E_EXPORT: changed interpolation or exact protected morph clock/width".into());
            }
            for i in 0..native.clock.len(){
                b.charge(16,c)?;
                if native.encoded_time(i)?!=finite(&actual.clock[i])?{
                    return Err("E_EXPORT: changed actual diagonal morph clock key".into());
                }
                let slots=if native.mode=="CUBICSPLINE"{3}else{1};
                for slot in 0..slots{
                    for (a,z) in native.sample(i,slot)?.iter().zip(actual.sample(i,slot)?){
                        b.charge(16,c)?;
                        if f64::from(finite(a)? as f32)!=finite(z)?{
                            return Err("E_EXPORT: changed actual diagonal morph extent/tangent control".into());
                        }
                    }
                }
            }
        },
        _=>return Err("E_EXPORT: omitted or introduced active protected diagonal morph path".into()),
    }
    Ok(())
}

fn edges(component:&Value,quad:[usize;4],targets:&[Value],key:&[Value],rate:bool,work:&mut [f64],
    b:&mut Budget,c:&AtomicBool)->Result<[Edge;2]>{
    let mut points=[[ZERO;3];3];
    for (i,vertex) in quad.into_iter().take(3).enumerate(){
        for axis in 0..3{
            let base=if rate{0.}else{finite(&component["vertices"][vertex][axis])?};
            for (slot,(w,delta)) in key.iter().zip(targets).enumerate(){
                b.charge(24,c)?;
                work[slot]=finite(w)?;
                work[slot+targets.len()]=if delta["positions"].is_null(){0.}
                    else{finite(&delta["positions"][vertex][axis])?};
            }
            let (weights,terms)=work.split_at(targets.len());
            let [lo,hi]=exact_affine_enclosure(weights,terms,base,b,c)?;
            points[i][axis]=Range::interval(lo,hi);
        }
    }
    Ok(std::array::from_fn(|j|std::array::from_fn(|k|points[j+1][k].sub(points[0][k]))))
}

fn choose(n:usize,k:usize)->usize{
    (0..k).fold(1,|x,i|x*(n-i)/(i+1))
}
fn minors(edges:&Controls,degree:usize,b:&mut Budget,c:&AtomicBool)->Result<Minors>{
    let mut result=[[ZERO;7];3];
    for axis in 0..3{
        let (i,j)=((axis+1)%3,(axis+2)%3);
        for k in 0..=2*degree{
            for p in k.saturating_sub(degree)..=k.min(degree){
                b.charge(48,c)?;
                let q=k-p;
                let coefficient=Range::exact((choose(degree,p)*choose(degree,q)) as f64)
                    .div(Range::exact(choose(2*degree,k) as f64));
                let tangent=edges[0][p][i].mul(edges[1][q][j]).sub(edges[0][p][j].mul(edges[1][q][i]));
                result[axis][k]=result[axis][k].add(tangent.mul(coefficient));
            }
        }
    }
    Ok(result)
}
fn strict(r:Range)->bool{r.defined&&(r.low>0.||r.high<0.)}
fn split(mut control:[Range;7],degree:usize)->([Range;7],[Range;7]){
    let mut left=[ZERO;7];let mut right=[ZERO;7];
    left[0]=control[0];right[degree]=control[degree];
    for step in 1..=degree{
        for i in 0..=degree-step{control[i]=control[i].add(control[i+1]).mul(Range::exact(0.5));}
        left[step]=control[0];right[degree-step]=control[degree-step];
    }
    (left,right)
}
fn prove<const N:usize>(mut root:[[Range;7];N],degree:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    type Cell<const N:usize>=(f64,f64,[[Range;7];N]);
    let cell_bytes=u64::try_from(std::mem::size_of::<Cell<N>>())?.checked_mul(2).ok_or("E_LIMIT: diagonal finite curve frontier")?;
    b.with_live_scope(|b|->Result<usize>{
        b.reserve(cell_bytes.checked_mul(3).ok_or("E_LIMIT: diagonal curve scratch")?)?;
        // DFS retains at most one waiting sibling per representable bisection.
        // Popping does not release its Vec capacity: charge growth only.
        let mut stack=vec![(0f64,1f64,root)];let mut leaves=0usize;
        while let Some((lo,hi,controls))=stack.pop(){
            b.charge(64*u64::try_from(N)?,c)?;
            if controls.iter().any(|a|a[..=degree].iter().all(|v|v.defined&&v.low>0.)||
                a[..=degree].iter().all(|v|v.defined&&v.high<0.)){
                leaves=leaves.checked_add(1).ok_or("E_LIMIT: actual diagonal curve proof leaf count")?;
                continue;
            }
            if [0,degree].into_iter().any(|i|!controls.iter().any(|r|strict(r[i]))){
                return Err("E_UNIDENTIFIED: diagonal morph track contains collapse or unresolved rank at an exact curve boundary".into());
            }
            let mid=lo+(hi-lo)*0.5;
            if mid==lo||mid==hi{return Err("E_UNIDENTIFIED: unresolved diagonal morph rank on actual continuous clock".into());}
            let growth=stack.len().checked_add(2).ok_or("E_LIMIT: diagonal curve frontier")?.saturating_sub(stack.capacity());
            if growth!=0{
                b.reserve(cell_bytes.checked_mul(u64::try_from(growth)?).ok_or("E_LIMIT: diagonal curve frontier")?)?;
                stack.try_reserve_exact(2)?;
            }
            let mut right=[[ZERO;7];N];
            for i in 0..N{let (left,z)=split(controls[i],degree);root[i]=left;right[i]=z;}
            stack.push((mid,hi,right));stack.push((lo,mid,root));
        }
        Ok(leaves)
    })
}

/// A vector is proved nonzero when some component hull has one strict
/// sign in each directed time cell; no endpoint-only normalization bypass.
pub(super) fn prove_direction<const N:usize>(controls:[[Range;N];4],degree:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    if !matches!(degree,1|3){return Err("E_TYPE: actual diagonal direction curve degree".into());}
    let mut components=[[ZERO;7];N];
    for axis in 0..N{for k in 0..=degree{components[axis][k]=controls[k][axis];}}
    prove(components,degree,b,c)
}

/// Positive scalar Bernstein curve, including products of cubic controls.
pub(super) fn prove_positive_scalar(controls:[Range;7],degree:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if degree>6||!controls[0].defined||controls[0].low<=0.{
        return Err("E_UNIDENTIFIED: actual diagonal scalar cone margin is not strictly positive at its boundary".into());
    }
    prove([controls],degree,b,c)?;
    Ok(())
}

/// Shared geometric kernel: both callers reconstruct the actual edges.
pub(super) fn prove_edges(controls:[[[Range;3];4];2],degree:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    if !matches!(degree,1|3){return Err("E_TYPE: actual diagonal curve degree".into());}
    prove(minors(&controls,degree,b,c)?,degree*2,b,c)
}

/// Every retained sample, every linear/cubic interval, and every STEP hold
/// uses the same current ordered delta accessors as the actual component.
pub(crate) fn certify(component:&Value,quad:[usize;4],track:Option<&Track<'_>>,b:&mut Budget,c:&AtomicBool)->Result<(usize,usize,usize)>{
    let Some(t)=track else{return Ok((0,0,0));};
    let targets=array(component.get("morphTargets").or_else(||component.get("morph_targets"))
        .ok_or("E_BINDING: actual protected morph targets")?)?;
    if targets.len()!=t.width{return Err("E_BINDING: actual protected morph path target order extent".into());}
    b.with_live_scope(|b|->Result<(usize,usize,usize)>{
        b.reserve(u64::try_from(targets.len())?.checked_mul(16).ok_or("E_LIMIT: actual diagonal morph edge workset")?)?;
        let mut work=vec![0.;targets.len()*2];let mut spans=0usize;let mut cells=0usize;
        let mut a=edges(component,quad,targets,t.sample(0,t.value_slot())?,false,&mut work,b,c)?;
        for k in 0..t.clock.len(){
            if k+1==t.clock.len()||t.mode=="STEP"{
                let mut control=[[[ZERO;3];4];2];
                for j in 0..2{control[j][0]=a[j];}
                if !minors(&control,0,b,c)?.iter().any(|r|strict(r[0])){
                    return Err("E_UNIDENTIFIED: actual diagonal morph path key could not prove rank two".into());
                }
            }
            if k+1==t.clock.len(){break;}
            let z=edges(component,quad,targets,t.sample(k+1,t.value_slot())?,false,&mut work,b,c)?;
            if t.mode!="STEP"{
                let mut control=[[[ZERO;3];4];2];
                let degree=if t.mode=="LINEAR"{1}else{3};
                for j in 0..2{control[j][0]=a[j];control[j][degree]=z[j];}
                if degree==3{
                    let width=t.time(k+1)?.sub(t.time(k)?).div(Range::exact(3.));
                    let outgoing=edges(component,quad,targets,t.sample(k,2)?,true,&mut work,b,c)?;
                    let incoming=edges(component,quad,targets,t.sample(k+1,0)?,true,&mut work,b,c)?;
                    for j in 0..2{for axis in 0..3{
                        control[j][1][axis]=a[j][axis].add(outgoing[j][axis].mul(width));
                        control[j][2][axis]=z[j][axis].sub(incoming[j][axis].mul(width));
                    }}
                }
                cells=cells.checked_add(prove_edges(control,degree,b,c)?)
                    .ok_or("E_LIMIT: actual diagonal morph leaf count")?;
                spans=spans.checked_add(1).ok_or("E_LIMIT: actual diagonal morph span count")?;
            }
            a=z;
        }
        Ok((spans,if t.mode=="STEP"{t.clock.len()-1}else{0},cells))
    })
}

#[cfg(test)]
mod fixtures{
    use super::*;
    use serde_json::json;
    #[test]
    fn protected_curve_can_change_its_certified_projection_without_folding(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let part=json!({"id":"panel","vertices":[[0.,0.,0.],[1.,0.,0.],[1.,1.,0.],[0.,1.,0.]],
            "morphTargets":[{"positions":[[0.,0.,0.],[-1.,0.,1.],[-1.,0.,1.],[0.,0.,0.]]}],"morphWeights":[0.]});
        let timeline=json!({"times":[0.,1.],"channels":[{"target":{"kind":"component","id":"panel"},
            "path":"weights","interpolation":"LINEAR","samples":[[0.],[1.]]}]});
        let track=native_track(&timeline,&part,&mut b,&c).unwrap().unwrap();
        let (spans,holds,cells)=certify(&part,[0,1,2,3],Some(&track),&mut b,&c).unwrap();
        assert_eq!((spans,holds),(1,0));
        assert!(cells>=2); // xy becomes edge-on; yet yz is then nonzero.
    }

    #[test]
    fn identical_safe_keys_do_not_hide_an_interior_cubic_collapse(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let part=json!({"id":"panel","vertices":[[0.,0.,0.],[1.,0.,0.],[1.,1.,0.],[0.,1.,0.]],
            "morphTargets":[{"positions":[[0.,0.,0.],[-1.,0.,0.],[-1.,0.,0.],[0.,0.,0.]]}],"morphWeights":[0.]});
        let mut timeline=json!({"times":[0.,1.],"channels":[{"target":{"kind":"component","id":"panel"},
            "path":"weights","interpolation":"CUBICSPLINE","samples":[[[0.],[0.],[4.]],[[-4.],[0.],[0.]]]}]});
        let track=native_track(&timeline,&part,&mut b,&c).unwrap().unwrap();
        assert!(certify(&part,[0,1,2,3],Some(&track),&mut b,&c).is_err());
        timeline["channels"][0]["samples"][0][2][0]=json!(2.);
        timeline["channels"][0]["samples"][1][0][0]=json!(-2.);
        let track=native_track(&timeline,&part,&mut b,&c).unwrap().unwrap();
        let (spans,holds,_)=certify(&part,[0,1,2,3],Some(&track),&mut b,&c).unwrap();
        assert_eq!((spans,holds),(1,0));
        let mut reopened=json!({"nodes":[{"index":0,"mesh":0}],"animations":[{"channels":[
            {"target":{"node":0,"path":"weights"},"times":[0.,1.],"sampleWidth":1,"interpolation":"CUBICSPLINE",
                "samples":[[0.],[0.],[2.],[-2.],[0.],[0.]]}]}]});
        let actual=reopened_track(&reopened,0,&part,Some(&track),&mut b,&c).unwrap().unwrap();
        assert_eq!(certify(&part,[0,1,2,3],Some(&actual),&mut b,&c).unwrap().0,1);
        assert!(reopened_track(&reopened,0,&part,None,&mut b,&c).is_err());
        reopened["animations"][0]["channels"][0]["samples"][2][0]=json!(4.);
        assert!(reopened_track(&reopened,0,&part,Some(&track),&mut b,&c).is_err());
        reopened["animations"]=json!([]);
        assert!(reopened_track(&reopened,0,&part,Some(&track),&mut b,&c).is_err());
    }
}
