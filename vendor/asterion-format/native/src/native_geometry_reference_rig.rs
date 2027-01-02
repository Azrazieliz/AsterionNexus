//! Carry acquired rest-rig pivot translations with independently supported
//! source surface displacement. This is a rig-context proposal, not an
//! observed skeleton, inferred articulation range or canonical character.
use super::*;
use crate::owned_spatial_corpus_surface::rig::{identity,inverse,mul,reconstruct,Matrix};
type Point=[f64;3];
fn sub(a:Point,z:Point)->Point{std::array::from_fn(|i|a[i]-z[i])}
fn translation(m:Matrix)->Point{std::array::from_fn(|i|m[i][3])}
fn transform(m:Matrix,v:Point)->Point{std::array::from_fn(|i|m[i][3]+(0..3).map(|k|m[i][k]*v[k]).sum::<f64>())}
fn direction(m:Matrix,v:Point)->Point{std::array::from_fn(|i|(0..3).map(|k|m[i][k]*v[k]).sum::<f64>())}
fn square(a:Point)->f64{a.iter().map(|v|v*v).sum()}
fn matrix(v:&Value)->Option<Matrix>{let a=v.as_array().filter(|a|a.len()==4)?;Some([vector(&a[0]).ok()?,vector(&a[1]).ok()?,vector(&a[2]).ok()?,vector(&a[3]).ok()?])}
fn noncollinear(samples:&[Sample])->bool{
    let mut points=samples.iter().map(|s|s.old);
    let Some(a)=points.next()else{return false};let Some(z)=points.find(|z|*z!=a)else{return false};
    let u=sub(z,a);let length= square(u).sqrt();if !length.is_finite()||length==0.{return false;}
    let u=u.map(|v|v/length);
    points.any(|p|{let v=sub(p,a);let l=square(v).sqrt();if !l.is_finite()||l==0.{return false;}let v=v.map(|n|n/l);
        square([u[1]*v[2]-u[2]*v[1],u[2]*v[0]-u[0]*v[2],u[0]*v[1]-u[1]*v[0]])>f64::EPSILON})
}
#[derive(Clone,Copy)]
struct Sample{old:Point,delta:Point,weight:f64}
struct PivotFit{shift:Point,prior:[f64;2],next:[f64;2],counts:[usize;2],aliases:usize}
fn residual(world_inverse:Matrix,sample:&Sample,shift:Point)->f64{square(direction(world_inverse,sub(sample.delta,shift)))}
fn fit(samples:&[Sample],world_inverse:Matrix,b:&mut Budget,c:&AtomicBool)->Result<Option<PivotFit>>{
    if samples.len()<6{return Ok(None);}
    b.with_live_scope(|b|{
        // Mesh rows are not independent physical observations. UV, material
        // and normal chart aliases at an exact source point share a witness.
        // Divergent observed displacements at that point cannot justify one
        // pivot transport. Take the largest genuine influence once.
        let mut unique=BTreeMap::<[u64;3],Sample>::new();
        for &sample in samples {b.charge(32,c)?;
            if !sample.old.iter().chain(&sample.delta).all(|x|x.is_finite())||!sample.weight.is_finite()||sample.weight<=0.{return Ok(None);}
            let key=sample.old.map(|v|if v==0.{0}else{v.to_bits()});
            if let Some(prior)=unique.get_mut(&key){if prior.delta!=sample.delta{return Ok(None);}prior.weight=prior.weight.max(sample.weight);}
            else {b.reserve(128)?;unique.insert(key,sample);}
        }
        if unique.len()<6{return Ok(None);}
        let aliases=samples.len()-unique.len();
        let mut lo=[f64::INFINITY;3];let mut hi=[f64::NEG_INFINITY;3];
        for sample in unique.values(){b.charge(16,c)?;for i in 0..3{lo[i]=lo[i].min(sample.old[i]);hi[i]=hi[i].max(sample.old[i]);}}
        let spread=sub(hi,lo);if spread.iter().any(|v|!v.is_finite()){return Ok(None);}
        let axis=(0..3).max_by(|&a,&z|spread[a].total_cmp(&spread[z]).then_with(||z.cmp(&a))).unwrap();
        let n=unique.len();b.reserve((n as u64).checked_mul(64).ok_or("E_LIMIT: physical point partition")?)?;
        let mut points=unique.into_values().collect::<Vec<_>>();
        b.charge((n as u64).saturating_mul(1+n.ilog2() as u64),c)?;
        points.sort_unstable_by(|a,z|a.old[axis].total_cmp(&z.old[axis]).then_with(||a.old[(axis+1)%3].total_cmp(&z.old[(axis+1)%3])).then_with(||a.old[(axis+2)%3].total_cmp(&z.old[(axis+2)%3])));
        let (training,held)=points.split_at(n/2);
        if !noncollinear(training)||!noncollinear(held){return Ok(None);}
        let mut shift=[0.;3];let mut weight=0.;
        for sample in training{b.charge(16,c)?;weight+=sample.weight;for i in 0..3{shift[i]+=sample.delta[i]*sample.weight;}}
        shift=shift.map(|v|v/weight);
        if shift.iter().any(|v|!v.is_finite())||shift==[0.;3]{return Ok(None);}
        let mut prior=[0.;2];let mut next=[0.;2];
        for (partition,points) in [training,held].into_iter().enumerate(){for sample in points{b.charge(64,c)?;
            let old=residual(world_inverse,sample,[0.;3]);let new=residual(world_inverse,sample,shift);
            // Every distinct observed source point must retain its prior
            // joint-local offsets. The spatial held partition did not derive
            // the fitted displacement. This is not a measured joint label.
            if !old.is_finite()||!new.is_finite()||new>old{return Ok(None);}
            prior[partition]+=old*sample.weight;next[partition]+=new*sample.weight;
        }}
        if prior.iter().chain(&next).any(|v|!v.is_finite())||next[0]>=prior[0]||next[1]>=prior[1]{return Ok(None);}
        Ok(Some(PivotFit{shift,prior,next,counts:[training.len(),held.len()],aliases}))
    })
}
pub(super) fn refine(original:&Value,candidate:&mut Value,support:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if original["componentCoordinates"]!="bind-world"||original["skinConvention"]!="world-joint-times-inverse-bind"||original["matrixConvention"]!="row-major"||
        candidate["joints"]!=original["joints"]||candidate["inverse_bind_matrices"]!=original["inverse_bind_matrices"]{return Ok(Value::Null);}
    let Some(joints)=original["joints"].as_array().filter(|v|!v.is_empty())else{return Ok(Value::Null)};
    let n=joints.len();let Some(binds)=original["inverse_bind_matrices"].as_array().filter(|v|v.len()==n)else{return Ok(Value::Null)};
    let old=rows(&original["components"])?;let new=rows(&candidate["components"])?;
    let Some(support)=support.as_array().filter(|s|s.len()==old.len()&&s.len()==new.len())else{return Ok(Value::Null)};
    let result=b.with_live_scope(|b|->Result<Option<(Value,Value,Value)>>{
        b.reserve((n as u64).checked_mul(4096).ok_or("E_LIMIT: reference rig hierarchy workspace")?)?;
        let mut names=BTreeMap::new();for(i,j)in joints.iter().enumerate(){if names.insert(j["id"].as_str().ok_or("E_TYPE: actual source joint identity")?,i).is_some(){return Ok(None);}}
        let mut parents=Vec::new();let mut children=vec![vec![];n];let mut roots=BTreeSet::new();
        let mut local=Vec::new();let mut source_inverse=Vec::new();
        for (i,j) in joints.iter().enumerate(){b.charge(128,c)?;
            let parent=if j["parent"].is_null(){None}else{let Some(p)=j["parent"].as_u64().and_then(|v|usize::try_from(v).ok()).or_else(||j["parent"].as_str().and_then(|v|names.get(v).copied())).filter(|p|*p<n&&*p!=i)else{return Ok(None)};Some(p)};
            parents.push(parent);if let Some(p)=parent{children[p].push(i);}else{roots.insert(i);}
            let (Ok(t),Ok(q),Ok(s))=(vector::<3>(&j["translation"]),vector::<4>(&j["rotation"]),vector::<3>(&j["scale"]))else{return Ok(None)};
            if (q.iter().map(|v|v*v).sum::<f64>()-1.).abs()>1e-9||s.iter().any(|v|*v<=0.){return Ok(None);}
            local.push(reconstruct(t,q,s));let Some(m)=matrix(&binds[i])else{return Ok(None)};source_inverse.push(m);
        }
        let mut order=Vec::new();let mut world=vec![identity();n];
        while let Some(i)=roots.pop_first(){b.charge(128,c)?;world[i]=parents[i].map_or(local[i],|p|mul(world[p],local[i]));order.push(i);roots.extend(children[i].iter().copied());}
        if order.len()!=n{return Ok(None);}
        let valid_matrix=|m:Matrix|m.iter().flatten().all(|v|v.is_finite());
        let close=|a:Matrix,z:Matrix,t:f64|(0..4).all(|i|(0..4).all(|j|(a[i][j]-z[i][j]).abs()<=t));
        if (0..n).any(|i|!valid_matrix(world[i])||!close(mul(world[i],source_inverse[i]),identity(),1e-9)){return Ok(None);}
        let mut samples=(0..n).map(|_|Vec::<Sample>::new()).collect::<Vec<_>>();let mut missing=vec![false;n];
        for ((old,new),support) in old.iter().zip(new).zip(support){b.charge(32,c)?;
            if old["id"]!=new["id"]||old["id"]!=support["component"]||old["weights"]!=new["weights"]||old["joint_indices"]!=new["joint_indices"]||old["triangles"]!=new["triangles"]{return Ok(None);}
            let positions=rows(&old["vertices"])?;let fitted=rows(&new["vertices"])?;let weight=rows(&old["weights"])?;let indices=rows(&old["joint_indices"])?;
            if weight.is_empty()&&indices.is_empty(){continue;}
            let Some(evidence)=support["vertices"].as_array().filter(|r|r.len()==positions.len())else{return Ok(None)};
            if positions.len()!=fitted.len()||weight.len()!=positions.len()||indices.len()!=positions.len(){return Ok(None);}
            for i in 0..positions.len(){b.charge(32,c)?;
                let p=vector(&positions[i])?;let d=sub(vector(&fitted[i])?,p);let w=rows(&weight[i])?;let ids=rows(&indices[i])?;
                if w.len()!=ids.len(){return Ok(None);}
                let mut used=BTreeSet::new();
                for (weight,index) in w.iter().zip(ids){let weight=scalar(weight)?;let index=count(index)?;
                    if weight<0.||index>=n||!used.insert(index){return Ok(None);}
                    if weight==0.{continue;}
                    if evidence[i]["vertex"].as_u64()!=Some(i as u64)||evidence[i]["state"]!="heldout-point-supported"{missing[index]=true;continue;}
                    b.reserve(128)?;samples[index].push(Sample{old:p,delta:d,weight});
                }
            }
        }
        let mut offsets=vec![[0.;3];n];let mut reports=Vec::new();
        for j in 0..n{if missing[j]{continue;}
            if let Some(fit)=fit(&samples[j],source_inverse[j],b,c)?{
                offsets[j]=fit.shift;reports.push(json!({"joint":j,"shift":fit.shift,"fitSurfaceSamples":fit.counts[0],"heldoutSurfaceSamples":fit.counts[1],"collapsedSourcePointAliases":fit.aliases,
                    "fitJointLocalOffsetSseBefore":fit.prior[0],"fitJointLocalOffsetSseAfter":fit.next[0],"heldoutJointLocalOffsetSseBefore":fit.prior[1],"heldoutJointLocalOffsetSseAfter":fit.next[1]}));
            }
        }
        if reports.is_empty(){return Ok(None);}
        // Translate only the supported pivots. A nonobserved descendant
        // retains its original absolute rest frame; reconstruct its local
        // offset against the new parent, without inventing a displacement.
        let desired=world.iter().zip(&offsets).map(|(m,s)|{let mut m=*m;for k in 0..3{m[k][3]+=s[k];}m}).collect::<Vec<_>>();
        let mut updated=joints.clone();let mut rebuilt=vec![identity();n];let mut inverses=source_inverse.clone();let mut max_error=0f64;
        for &i in &order{b.charge(512,c)?;let parent=parents[i];
            let unchanged_local=parent.map_or(offsets[i]==[0.;3],|p|offsets[p]==offsets[i]);
            let t=if unchanged_local{translation(local[i])}else if let Some(p)=parent{let Ok(inv)=inverse(rebuilt[p])else{return Ok(None)};transform(inv,translation(desired[i]))}else{translation(desired[i])};
            let mut m=local[i];for k in 0..3{m[k][3]=t[k];}
            rebuilt[i]=parent.map_or(m,|p|mul(rebuilt[p],m));
            if !valid_matrix(rebuilt[i])||!close(rebuilt[i],desired[i],1e-9){return Ok(None);}
            let Ok(inv)=inverse(rebuilt[i])else{return Ok(None)};
            if !close(mul(rebuilt[i],inv),identity(),1e-9){return Ok(None);}
            // Check actual float32 reconstruction of the hierarchy and
            // inverse binds as the portable E03 exporter will consume them.
            inverses[i]=if offsets[i]==[0.;3]&&close(mul(rebuilt[i],source_inverse[i]),identity(),1e-9){source_inverse[i]}else{inv};
            if !unchanged_local{updated[i]["translation"]=json!(t);}
        }
        let mut portable=vec![identity();n];
        for &i in &order{b.charge(512,c)?;
            let (Ok(t),Ok(q),Ok(s))=(vector::<3>(&updated[i]["translation"]),vector::<4>(&updated[i]["rotation"]),vector::<3>(&updated[i]["scale"]))else{return Ok(None)};
            let mut q=q.map(|v|v as f32);let norm=q.iter().map(|v|v*v).sum::<f32>().sqrt();if !norm.is_finite()||norm==0.{return Ok(None);}for x in &mut q{*x/=norm;}
            let m=reconstruct(t.map(|v|v as f32 as f64),q.map(f64::from),s.map(|v|v as f32 as f64));
            portable[i]=parents[i].map_or(m,|p|mul(portable[p],m));
            let product=mul(portable[i],inverses[i].map(|row|row.map(|v|v as f32 as f64)));
            if !valid_matrix(product)||!close(product,identity(),1e-5){return Ok(None);}
            for r in 0..4{for z in 0..4{max_error=max_error.max((product[r][z]-identity()[r][z]).abs());}}
        }
        Ok(Some((json!(updated),json!(inverses),json!({"schema":"asterion.e03-reference-rig-transport/1","joints":reports,
            "unobservedWorldPivotsRetained":true,"jointRotationScaleAndSkinWeightsRetained":true,"maximumPortableBindResidual":max_error,
            "independentSurfacePointEvidence":true,"sourcePointSpatialPartition":true,"heldoutSurfaceSamplesUsedForPivotFit":false,"directJointMeasurementEstablished":false,
            "posedDeformationQualityVerified":false}))))
    })?;
    let Some((joints,matrices,report))=result else{return Ok(Value::Null)};
    b.reserve(crate::native_program::value_bytes(&joints,b.max_bytes,0)?.checked_add(crate::native_program::value_bytes(&matrices,b.max_bytes,0)?).and_then(|n|n.checked_add(crate::native_program::value_bytes(&report,b.max_bytes,0).ok()?)).ok_or("E_LIMIT: acquired reference rig output")?)?;
    candidate["joints"]=joints;candidate["inverse_bind_matrices"]=matrices;Ok(report)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn independently_supported_child_pivot_tracks_actual_fitted_skin_without_moving_other_branches()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let vertices=[[0.,0.,0.],[0.,0.5,0.],[1.,0.,0.],[1.,0.5,0.],[0.,1.,0.],[0.,1.5,0.]];
        let joint=|id:&str,parent:Value,t:[f64;3]|json!({"id":id,"parent":parent,"translation":t,"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]});
        let root=joint("root",Value::Null,[0.,0.,0.]);let child=joint("child",json!(0),[0.5,0.,0.]);let sibling=joint("unsupported",json!(1),[0.,2.,0.]);
        let original=json!({"componentCoordinates":"bind-world","skinConvention":"world-joint-times-inverse-bind","matrixConvention":"row-major",
            "components":[{"id":"body","vertices":vertices,"triangles":[[0,2,4],[1,3,5]],"weights":vec![[1.];6],"joint_indices":vec![[1];6]}],
            "joints":[root,child,sibling],"inverse_bind_matrices":[identity(),reconstruct([-0.5,0.,0.],[0.,0.,0.,1.],[1.;3]),reconstruct([-0.5,-2.,0.],[0.,0.,0.,1.],[1.;3])]});
        let mut candidate=original.clone();candidate["components"][0]["vertices"]=json!(vertices.map(|p|[p[0]+0.25,p[1],p[2]]));
        let support=json!([{"component":"body","vertices":(0..6).map(|i|json!({"vertex":i,"state":"heldout-point-supported"})).collect::<Vec<_>>()}]);
        let report=refine(&original,&mut candidate,&support,&mut b,&c)?;
        assert_eq!(report["joints"].as_array().unwrap().len(),1);
        assert_eq!(report["joints"][0]["joint"],1);assert_eq!(report["joints"][0]["heldoutJointLocalOffsetSseAfter"],0.);
        assert_eq!(candidate["joints"][1]["translation"],json!([0.75,0.,0.]));
        assert_eq!(candidate["joints"][2]["translation"],json!([-0.25,2.,0.]));
        assert_eq!(candidate["inverse_bind_matrices"][2],original["inverse_bind_matrices"][2]);
        assert_eq!(candidate["components"][0]["weights"],original["components"][0]["weights"]);
        let mut unresolved=original.clone();unresolved["components"][0]["vertices"]=candidate["components"][0]["vertices"].clone();
        let mut missing=support.clone();missing[0]["vertices"][1]["state"]=json!("unobserved");
        assert!(refine(&original,&mut unresolved,&missing,&mut b,&c)?.is_null());
        let mut differing=original.clone();differing["components"][0]["vertices"]=candidate["components"][0]["vertices"].clone();
        differing["components"][0]["vertices"][1][0]=json!(-0.25);
        assert!(refine(&original,&mut differing,&support,&mut b,&c)?.is_null());Ok(())
    }
    #[test]fn repeated_chart_rows_cannot_qualify_their_own_pivot()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let repeated=[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]].into_iter().flat_map(|p|[Sample{old:p,delta:[0.25,0.,0.],weight:1.};2]).collect::<Vec<_>>();
        // Both old parity partitions would have contained precisely the same
        // three noncollinear points; no independent held point exists.
        assert!(fit(&repeated,identity(),&mut b,&c)?.is_none());
        let mut samples=vec![];for y in [0.,1.,2.,3.] {for x in [0.,1.] {samples.push(Sample{old:[x,y,0.],delta:[0.25,0.,0.],weight:1.});}}
        let before=fit(&samples,identity(),&mut b,&c)?.unwrap();
        let duplicates=samples.clone();samples.extend(duplicates);samples.reverse();
        let after=fit(&samples,identity(),&mut b,&c)?.unwrap();
        assert_eq!(before.shift,after.shift);assert_eq!(before.counts,after.counts);assert_eq!(before.prior,after.prior);assert_eq!(before.next,after.next);assert_eq!(after.aliases,8);
        samples[0].delta[0]+=0.125;assert!(fit(&samples,identity(),&mut b,&c)?.is_none());Ok(())
    }
    #[test]#[ignore = "requires independent CC0 RobotExpressive source GLB"]
    fn independently_authored_skin_charts_hold_disjoint_actual_surface_points()->Result<()>{
        let path=std::env::var("ASTERION_TEST_COMPLEX_MORPH_GLB")?;let bytes=std::fs::read(path)?;let glb=gltf::Gltf::from_slice(&bytes)?;let bin=glb.blob.as_ref().ok_or("source BIN")?;
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<28);let mut admitted=0;let mut rejected=0;let mut aliases=0;let mut fit_count=0;let mut held_count=0;let mut max_error=0f64;
        for node in glb.nodes().filter(|n|n.skin().is_some()){
            let skin=node.skin().unwrap();let mesh=node.mesh().ok_or("source skinned geometry")?;let mut groups=BTreeMap::<usize,Vec<Sample>>::new();
            // Actual geometry positions, primitive charts and skin weights are
            // independently authored. A controlled constant translation
            // supplies the test displacement, not a measured pose or body label.
            let shift=[0.25,-0.125,0.0625];
            for primitive in mesh.primitives(){let reader=primitive.reader(|_|Some(bin));
                let positions=reader.read_positions().ok_or("source positions")?;
                let joints=reader.read_joints(0).ok_or("source joint indices")?.into_u16();
                let weights=reader.read_weights(0).ok_or("source skin weights")?.into_f32();
                for ((position,joint),weight) in positions.zip(joints).zip(weights){for (j,w) in joint.into_iter().zip(weight){if w>0.{groups.entry(j as usize).or_default().push(Sample{old:position.map(f64::from),delta:shift,weight:f64::from(w)});}}}
            }
            for (j,mut samples) in groups{assert!(j<skin.joints().len());
                let Some(result)=fit(&samples,identity(),&mut b,&c)? else{rejected+=1;continue;};admitted+=1;
                aliases+=result.aliases;fit_count+=result.counts[0];held_count+=result.counts[1];
                max_error=max_error.max(square(sub(result.shift,shift)).sqrt());
                let duplicate=samples[0];samples.push(duplicate);samples.reverse();
                let reorder=fit(&samples,identity(),&mut b,&c)?.ok_or("physical sample duplication changed admission")?;
                assert_eq!(result.shift,reorder.shift);assert_eq!(result.counts,reorder.counts);assert_eq!(result.prior,reorder.prior);assert_eq!(result.next,reorder.next);
                samples[0].delta[0]+=0.125;assert!(fit(&samples,identity(),&mut b,&c)?.is_none());
            }
        }
        assert!(admitted>0);assert!(aliases>0);assert!(fit_count>0&&held_count>0);assert!(max_error<1e-12);
        eprintln!("independent authored skin chart geometry: {admitted} admitted joint supports, {rejected} conservatively unqualified, {aliases} original aliased rows, {fit_count} unique fitting points, {held_count} disjoint held points, max imposed translation error {max_error:.12}");Ok(())
    }

}
