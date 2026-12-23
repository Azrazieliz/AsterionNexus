//! Independently observe the material-boundary orientation of actual
//! separated closed shells, not the sign of their combined total volume.
use super::*;
use crate::native_geometry::{shell_orientation,Bvh,ShellLocation};
use std::cmp::Ordering;

const DIR:[[f64;3];5]=[[1.,0.4375,0.3125],[0.25,1.,-0.1875],[-0.625,0.375,1.],[-1.,0.125,-0.75],[0.375,-1.,0.5625]];
struct Domain{point:usize,faces:Vec<[Point;3]>,lower:Point,upper:Point,sense:Ordering}
pub(super) fn observe(mesh:&Mesh,topology:&Topology,wanted:&Value,maximum_pairs:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let mode=&wanted["solidBoundary"];
    if mode.is_null(){return Ok(Value::Null);}
    if mode!="alternating-material-nesting"||!topology.boundaries.is_empty()||topology.components==0{
        return Err("E_EVIDENCE: an enrolled volumetric material boundary must have actual closed oriented manifold shells".into());
    }
    let report=b.with_live_scope(|b|->Result<Value>{
        b.reserve(u64::try_from(mesh.vertices.len())?.checked_mul(32)
            .and_then(|v|v.checked_add(u64::try_from(mesh.faces.len()).ok()?.checked_mul(160)?))
            .and_then(|v|v.checked_add(u64::try_from(topology.components).ok()?.checked_mul(2048)?))
            .ok_or("E_LIMIT: actual nested solid observation domain")?)?;
        let mut ownership=vec![usize::MAX;mesh.vertices.len()];
        let mut domains=Vec::new();domains.try_reserve_exact(topology.components)?;
        let mut active=Vec::new();active.try_reserve_exact(mesh.vertices.len())?;
        for (root,v) in mesh.vertices.iter().enumerate(){
            b.charge(16,c)?;
            if !v.active||ownership[root]!=usize::MAX{continue;}
            let key=domains.len();
            let(mut low,mut high)=([f64::INFINITY;3],[f64::NEG_INFINITY;3]);
            ownership[root]=key;active.push(root);
            while let Some(i)=active.pop(){
                b.charge(64,c)?;
                let position=mesh.vertices[i].position;
                for k in 0..3{low[k]=low[k].min(position[k]);high[k]=high[k].max(position[k]);}
                for &j in &topology.neighbors[i]{
                    b.charge(16,c)?;
                    if ownership[j]==usize::MAX{ownership[j]=key;active.push(j);}
                    else if ownership[j]!=key{return Err("E_INVARIANT: original independent shell topology incidence".into());}
                }
            }
            domains.push(Domain{point:root,faces:Vec::new(),lower:low,upper:high,sense:Ordering::Equal});
        }
        if domains.len()!=topology.components{return Err("E_INVARIANT: actual solid boundary connected shells disagreed".into());}
        for face in &mesh.faces{
            b.charge(48,c)?;
            let id=ownership[face.vertices[0]];
            if face.vertices.iter().any(|&v|ownership[v]!=id){return Err("E_INVARIANT: original shell face crosses topology domains".into());}
            let shell=domains.get_mut(id).ok_or("E_BINDING: every active closed boundary face belongs to a shell")?;
            shell.faces.push(face.vertices.map(|i|mesh.vertices[i].position));
        }
        for domain in &mut domains{
            domain.sense=shell_orientation(&domain.faces,b,c)?;
            if domain.sense==Ordering::Equal{return Err("E_EVIDENCE: an actual connected closed solid shell has no signed volume".into());}
        }
        let mut containing=(0..domains.len()).map(|_|Vec::<usize>::new()).collect::<Vec<_>>();
        let mut rays=0usize;
        let mut probes=0usize;
        let mut examined=0usize;
        for (target,outer) in domains.iter().enumerate(){
            let potentially_inside=|query:Point|(0..3).all(|k|outer.lower[k]<=query[k]&&query[k]<=outer.upper[k]);
            let own=mesh.vertices[outer.point].position;
            let mut candidates=Vec::new();candidates.try_reserve_exact(domains.len())?;
            for (inner,d) in domains.iter().enumerate(){
                if inner==target{continue;}
                b.charge(24,c)?;
                examined=examined.checked_add(1).filter(|n|*n<=maximum_pairs).ok_or("E_BUDGET: actual possible connected solid-nesting pairs")?;
                let q=mesh.vertices[d.point].position;
                if potentially_inside(q){
                    // Coincident coordinates of genuinely separate shells
                    // should already have failed complete self-intersection.
                    if q==own{return Err("E_EVIDENCE: ambiguous coincident solid-boundary shells".into());}
                    candidates.push((inner,q));
                }
            }
            if candidates.is_empty(){continue;}
            b.with_live_scope(|b|->Result<()>{
                let tree=Bvh::build(outer.faces.len(),8,|i|Ok(outer.faces[i]),b,c)?;
                for (id,q) in candidates{
                    probes+=1;
                    let admitted=maximum_pairs.saturating_sub(rays);
                    if admitted==0{return Err("E_BUDGET: actual solid containment ray workset".into());}
                    let (mut location,attempts)=tree.strict_shell_location(q,&DIR[..admitted.min(DIR.len())],b,c)?;
                    rays+=attempts;
                    // If the default directions hit a seam/vertex, a bounded
                    // exact integer parabola of alternate directions supplies
                    // new planes rather than counting a degenerate crossing.
                    let mut k=2usize;
                    while location==ShellLocation::Unresolved&&rays<maximum_pairs{
                        let t=k as f64;
                        if k>1<<26{break;}
                        let (result,count)=tree.strict_shell_location(q,&[[1.,t,t*t]],b,c)?;
                        location=result;rays+=count;k+=1;
                    }
                    match location{
                        ShellLocation::Inside=>{b.reserve(32)?;containing[id].push(target);},
                        ShellLocation::Outside=>{},
                        ShellLocation::Unresolved=>return Err("E_EVIDENCE: actual preserved solid containment remains unresolved".into()),
                    }
                }
                Ok(())
            })?;
        }
        let mut shells=Vec::new();shells.try_reserve_exact(domains.len())?;
        for (i,(domain,outer_shells)) in domains.iter().zip(containing).enumerate(){
            let depth=outer_shells.len();
            let expected=if depth%2==0{Ordering::Greater}else{Ordering::Less};
            if expected!=domain.sense{
                return Err("E_EVIDENCE: original nested solid shell winding disagrees with exact occupied/void parity".into());
            }
            shells.push(json!({"connectedShell":i,"representativeVertex":domain.point,"nestingDepth":depth,
                "containingShells":outer_shells,"faceCount":domain.faces.len(),"orientation":if expected==Ordering::Greater{"outward"}else{"inward"},
                "materialSide":if depth%2==0{"encloses-material"}else{"encloses-cavity"}}));
        }
        Ok(json!({"schema":"asterion.native-nested-material-boundary-observation/1",
            "shells":shells,"observedBoundaryPairs":examined,"actualContainmentQueries":probes,"exactRays":rays,
            "basis":"actual post-topology separated closed boundaries and per-shell signed volume"}))
    })?;
    let size=crate::native_program::value_bytes(&report,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(size)?;
    Ok(report)
}

#[cfg(test)]
mod future_exact_nested_material_fixtures{
    use super::*;

    fn shells(invert_cavity:bool)->(Mesh,Topology){
        let mut vertices=Vec::new();let mut faces=Vec::new();
        for (i,(a,z)) in [(0.,4.),(1.,3.),(1.5,2.5)].into_iter().enumerate(){
            let start=vertices.len();
            for point in [[a,a,a],[z,a,a],[z,z,a],[a,z,a],[a,a,z],[z,a,z],[z,z,z],[a,z,z]]{
                vertices.push(Vertex{position:point,uv:[0.;2],weights:BTreeMap::new(),sources:vec![],active:true,basis:None});
            }
            for ids in [[0,2,1],[0,3,2],[4,5,6],[4,6,7],[0,1,5],[0,5,4],
                [1,2,6],[1,6,5],[2,3,7],[2,7,6],[3,0,4],[3,4,7]]{
                let mut ids=ids.map(|j|j+start);
                if i==1&&invert_cavity{ids.swap(1,2);}
                faces.push(Face{vertices:ids,label:"actual-authored-closed-boundary".into(),material:None,sources:vec![]});
            }
        }
        let mut neighbors=vec![BTreeSet::new();vertices.len()];
        for face in &faces{
            for i in 0..3{
                neighbors[face.vertices[i]].insert(face.vertices[(i+1)%3]);
                neighbors[face.vertices[(i+1)%3]].insert(face.vertices[i]);
            }
        }
        let n=vertices.len();
        let mesh=Mesh{vertices,faces,fixed:BTreeSet::new(),features:BTreeMap::new(),target:1.,
            expected_components:3,expected_boundaries:Some(0),expected_genus:Some(0),recover_uv:false,exact_appearance:false,
            morph_scope:MorphScope::None,history:vec![],deviation:0.};
        let topology=Topology{edges:BTreeMap::new(),neighbors,incident:vec![vec![];n],boundaries:vec![],components:3,genus:0};
        (mesh,topology)
    }

    #[test]
    fn original_cavity_and_nested_solid_island_require_their_own_direction_not_the_total_volume_sign()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
        let mode=json!({"solidBoundary":"alternating-material-nesting"});
        let (mesh,topology)=shells(true);
        let proof=observe(&mesh,&topology,&mode,256,&mut b,&cancel)?;
        let rows=array(&proof["shells"])?;
        assert_eq!(rows.iter().map(|r|count(&r["nestingDepth"])).collect::<Result<Vec<_>>>()?,vec![0,1,2]);
        assert_eq!(rows[1]["orientation"],"inward");
        assert_eq!(rows[1]["containingShells"],json!([0]));
        assert_eq!(rows[2]["containingShells"],json!([0,1]));
        assert_eq!(rows[2]["orientation"],"outward");
        let (wrong,topology)=shells(false);
        // All three point out; total signed volume is positive. It is not
        // a material void and must fail its stated nested-solid contract.
        assert!(observe(&wrong,&topology,&mode,256,&mut b,&cancel).is_err());
        assert_eq!(observe(&wrong,&topology,&Value::Null,256,&mut b,&cancel)?,Value::Null);
        Ok(())
    }
}
