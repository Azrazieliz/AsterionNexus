//! Directed geometric checks between actual decoded cap poses under a
//! scoped affine translation-only joint path. Endpoints themselves are
//! independently materialized with the active decoded rig and weights.
use super::{count,Point,Policy};
use crate::{owned_inference::Budget,owned_mechanics::interval::{Range,sqrt_range},Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

pub(super) type Vec3=[Range;3];
pub(super) fn sub(a:Vec3,z:Vec3)->Vec3{std::array::from_fn(|i|a[i].sub(z[i]))}
pub(super) fn exact(v:Point)->Vec3{v.map(Range::exact)}
fn cross(a:Vec3,z:Vec3)->Vec3{std::array::from_fn(|i|{let j=(i+1)%3;let k=(i+2)%3;a[j].mul(z[k]).sub(a[k].mul(z[j]))})}
fn norm(v:Vec3,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    let squared=v.into_iter().fold(Range::exact(0.),|sum,k|sum.add(k.square()));
    if !squared.defined{return Ok(squared);}
    sqrt_range(Range::interval(squared.low.max(0.),squared.high),b,c)
}
fn hull(a:Range,z:Range)->Range{
    if !a.defined||!z.defined{return Range::interval(f64::INFINITY,f64::NEG_INFINITY);}
    Range::interval(a.low.min(z.low),a.high.max(z.high))
}
fn lerp(a:Range,z:Range,t:f64)->Range{
    if t==0.{a}else if t==1.{z}else if a.defined&&z.defined&&a.low==a.high&&a.low==z.low&&z.low==z.high{a}
    else{a.mul(Range::exact(1.).sub(Range::exact(t))).add(z.mul(Range::exact(t)))}
}
fn band(a:Vec3,z:Vec3,lo:f64,hi:f64)->Vec3{
    std::array::from_fn(|i|hull(lerp(a[i],z[i],lo),lerp(a[i],z[i],hi)))
}
fn allowed(observed:Range,baseline:Range,limits:[f64;2],minimum:f64)->bool{
    let ratio=observed.div(baseline);
    ratio.defined&&observed.low>minimum&&ratio.low>=limits[0]&&ratio.high<=limits[1]
}
pub(super) fn same_linear_transform(first:&[[[f64;4];4]],last:&[[[f64;4];4]],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if first.len()!=last.len(){return Ok(false);}
    for (a,z) in first.iter().zip(last){
        b.charge(36,c)?;
        for i in 0..4{for j in 0..4{
            if i<3&&j==3{continue;}
            if a[i][j]!=z[i][j]{return Ok(false);}
        }}
    }
    Ok(true)
}
/// If the actual skin weights partition exactly and the decoded rig has
/// one common root, changing only the root's rotation/translation is a
/// single rigid action on every skinned vertex. This is an algebraic
/// whole-domain proof, not bounds inferred from matching endpoint meshes.
pub(super) fn common_rigid_action(rig:&Value,first:&[Value],last:&[Value],weights:&[Value],
    b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let joints=super::array(&rig["joints"])?;
    if first.len()!=joints.len()||last.len()!=joints.len()||joints.is_empty()||
        !joints[0]["parent"].is_null()||first[0]["scale"]!=last[0]["scale"]{
        return Ok(None);
    }
    for (i,joint) in joints.iter().enumerate().skip(1){
        b.charge(48,c)?;
        if joint["parent"].as_u64().is_none_or(|p|p>=i as u64)||
            ["translation","rotation","scale"].into_iter().any(|axis|first[i][axis]!=last[i][axis]){
            return Ok(None);
        }
    }
    for values in weights{
        let row=super::array(values)?;
        if row.is_empty()||row.len()>16{return Ok(None);}
        let mut actual=[0.;16];
        for (out,value) in actual.iter_mut().zip(row){
            b.charge(8,c)?;*out=super::number(value)?;
            if *out<0.{return Ok(None);}
        }
        let sum=crate::native_geometry::exact_affine_enclosure(&[1.;16][..row.len()],&actual[..row.len()],-1.,b,c)?;
        if sum!=[0.,0.]{return Ok(None);}
    }
    Ok(Some(json!({"state":"independently-bound-common-rigid-between-pose-cap",
        "decodedCommonRoot":joints[0]["id"],"actualWeightsPartitionExactly":true,
        "nativeLaw":"single-root-shortest-arc-unit-rotation-and-linear-translation",
        "allCapAreasEdgesAndWholeShellIncidenceInvariant":true})))
}

pub(super) fn proof_limits(limits:&Value,p:&Policy)->Result<[usize;4]>{
    let max_cells=count(&limits["maximumIntervalCells"])?;
    let max_pair_cells=count(&limits["maximumPairIntervalCells"])?;
    let depth=count(&limits["maximumSubdivisionDepth"])?;
    let max_pairs=count(&limits["maximumSweptPairs"])?;
    if max_cells==0||max_pair_cells==0||max_pairs==0||max_pairs>p.pairs||!(1..=24).contains(&depth){
        return Err("E_SCOPE: bounded continuous reopened cap proof limits".into());
    }
    Ok([max_cells,max_pair_cells,depth,max_pairs])
}
pub(super) fn observe_curve(base:&[[Point;3]],faces:&[[usize;3]],caps:&[usize],p:&Policy,admission:[usize;4],
    mut edge:impl FnMut(usize,usize,f64,f64,&mut Budget)->Result<Vec3>,b:&mut Budget,c:&AtomicBool)->Result<(usize,usize)>{
    let [max_cells,_,depth,_]=admission;
    b.reserve(u64::try_from(depth)?.checked_add(3).and_then(|n|n.checked_mul(128)).ok_or("E_LIMIT: directed cap interval stack")?)?;
    let mut checks=0usize;let mut leaves=0usize;
    for &face in caps{
        let f=*faces.get(face).ok_or("E_BINDING: actual retained cap topology face")?;
        let source=base.get(face).ok_or("E_BINDING: actual original cap angle reference")?.map(exact);
        let source_area=norm(cross(sub(source[1],source[0]),sub(source[2],source[0])),b,c)?;
        let mut source_edges=[Range::exact(0.);3];
        for i in 0..3{source_edges[i]=norm(sub(source[(i+1)%3],source[i]),b,c)?;}
        let mut stack=vec![(0.,1.,0usize)];
        while let Some((lo,hi,level))=stack.pop(){
            if checks==max_cells{return Err("E_UNIDENTIFIED: continuous cap geometry exceeds admitted interval cells".into());}
            checks+=1;b.charge(288,c)?;
            let mut edges=[[Range::exact(0.);3];3];
            let mut edges_ok=true;
            for i in 0..3{
                edges[i]=edge(f[i],f[(i+1)%3],lo,hi,b)?;
                let observed=norm(edges[i],b,c)?;
                edges_ok&=allowed(observed,source_edges[i],[p.minimum_edge_ratio,p.maximum_edge_ratio],p.minimum_edge);
            }
            let second=edge(f[0],f[2],lo,hi,b)?;
            let area=norm(cross(edges[0],second),b,c)?;
            if edges_ok&&allowed(area,source_area,[p.minimum_area_ratio,p.maximum_area_ratio],p.minimum_area){leaves+=1;continue;}
            if level==depth{return Err("E_UNIDENTIFIED: between-pose cap area or edge ratios cannot be independently bounded".into());}
            let middle=lo+(hi-lo)*0.5;
            stack.push((middle,hi,level+1));stack.push((lo,middle,level+1));
        }
    }
    Ok((checks,leaves))
}
/// Check geometric ratios against the original triangle for an independently
/// supplied box around each actual decoded vertex on one full time cell.
pub(super) fn cap_cell_bounds(points:&[Vec3],base:&[[Point;3]],faces:&[[usize;3]],caps:&[usize],p:&Policy,
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    for &face in caps{
        b.charge(256,c)?;
        let ids=*faces.get(face).ok_or("E_BINDING: actual directed cap face index")?;
        let original=base.get(face).ok_or("E_BINDING: actual directed cap original face")?.map(exact);
        let locate=|i:usize|points.get(i).copied().ok_or("E_BINDING: actual directed cap vertex index");
        let actual=[locate(ids[0])?,locate(ids[1])?,locate(ids[2])?];
        for i in 0..3{
            let j=(i+1)%3;
            if !allowed(norm(sub(actual[j],actual[i]),b,c)?,norm(sub(original[j],original[i]),b,c)?,
                [p.minimum_edge_ratio,p.maximum_edge_ratio],p.minimum_edge){return Ok(false);}
        }
        let area=|triangle:[Vec3;3],b:&mut Budget|norm(cross(sub(triangle[1],triangle[0]),sub(triangle[2],triangle[0])),b,c);
        if !allowed(area(actual,b)?,area(original,b)?,[p.minimum_area_ratio,p.maximum_area_ratio],p.minimum_area){return Ok(false);}
    }
    Ok(true)
}
pub(super) fn observe(first:&[Point],last:&[Point],base:&[[Point;3]],faces:&[[usize;3]],caps:&[usize],
    limits:&Value,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let admission=proof_limits(limits,p)?;
    let [_,max_pair_cells,depth,max_pairs]=admission;
    let endpoint=|points:&[Point],i:usize|->Result<Vec3>{points.get(i).copied().map(exact).ok_or_else(||"E_BINDING: actual cap endpoint incidence".into())};
    let (checks,leaves)=observe_curve(base,faces,caps,p,admission,|a,z,lo,hi,_|{
        let first=sub(endpoint(first,z)?,endpoint(first,a)?);
        let last=sub(endpoint(last,z)?,endpoint(last,a)?);
        Ok(band(first,last,lo,hi))
    },b,c)?;
    let swept=crate::owned_mechanics::verify_reopened_affine_shell(first,last,faces,max_pairs,max_pair_cells,depth,b,c)?;
    if swept["state"]!="proved"||swept["coverageComplete"]!=true{
        return Err("E_UNIDENTIFIED: continuous decoded cap shell intersections are unresolved".into());
    }
    Ok(json!({"state":"independently-checked-affine-between-pose-cap","directedGeometryCells":checks,"coveredCapCells":leaves,
        "sweptShellCoverage":swept,"nativeLaw":"linear-local-translation-with-fixed-joint-rotation-and-scale"}))
}

#[cfg(test)]
mod future_affine_path_fixtures{
    use super::*;
    #[test]
    fn verifies_actual_translated_shell_and_rejects_between_pose_fold(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<28);
        let p=Policy{vertices:32,faces:64,joints:4,influences:4,components:1,poses:4,iterations:4,pairs:1024,polar_iterations:8,
            minimum_edge:1e-6,minimum_area:1e-8,minimum_scale:1e-3,maximum_scale:100.,
            weight_tolerance:1e-8,quaternion_tolerance:1e-8,matrix_tolerance:1e-8,
            inverse_tolerance:1e-8,polar_tolerance:1e-8,solver_tolerance:1e-8,
            minimum_edge_ratio:0.1,maximum_edge_ratio:10.,minimum_area_ratio:0.1,maximum_area_ratio:10.,maximum_skin_difference:0.01};
        let source=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.],[0.,0.,1.]];
        let topology=[[0,2,1],[0,1,3],[0,3,2],[1,2,3]];
        let base=topology.map(|row|row.map(|v|source[v]));
        let moved=source.map(|p|[p[0]+0.125,p[1],p[2]]);
        let config=json!({"schema":"asterion.native-decoded-cap-affine-path-proof/1","maximumIntervalCells":128,
            "maximumPairIntervalCells":64,"maximumSubdivisionDepth":8,"maximumSweptPairs":64});
        assert_eq!(observe(&source,&moved,&base,&topology,&[0],&config,&p,&mut b,&c).unwrap()["state"],
            "independently-checked-affine-between-pose-cap");
        let collapsed=source.map(|p|[-p[0],-p[1],p[2]]);
        assert!(observe(&source,&collapsed,&base,&topology,&[0],&config,&p,&mut b,&c).is_err());
    }
    #[test]
    fn recognizes_a_common_rigid_root_not_arbitrary_moving_skin_weights(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<21,1<<22);
        let rig=json!({"joints":[{"id":"root","parent":null},{"id":"child","parent":0}]});
        let shared=json!({"id":"child","translation":[0,1,0],"scale":[1,1,1],"rotation":[0,0,0,1]});
        let original=[json!({"id":"root","translation":[0,0,0],"scale":[1,1,1],"rotation":[0,0,0,1]}),shared.clone()];
        let mut target=[json!({"id":"root","translation":[0,2,0],"scale":[1,1,1],"rotation":[0,0,1,0]}),shared];
        let weights=[json!([1.]),json!([0.25,0.75])];
        assert!(common_rigid_action(&rig,&original,&target,&weights,&mut b,&c).unwrap().is_some());
        let misnormalized=[json!([1.]),json!([0.24,0.75])];
        assert!(common_rigid_action(&rig,&original,&target,&misnormalized,&mut b,&c).unwrap().is_none());
        target[1]["translation"][0]=json!(0.25);
        assert!(common_rigid_action(&rig,&original,&target,&weights,&mut b,&c).unwrap().is_none());
    }

}
