//! Local generated-rig skin correction using actual decoded topology and
//! articulation ranges. The stress poses are generated geometry exercises,
//! never independent physical observations. Keep learned influence support,
//! protected features and the complete editable bind mesh unchanged.
use crate::{owned_inference::Budget,owned_spatial_corpus_surface::rig::{identity,mul,reconstruct,Matrix},Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
type P=[f64;3];type Q=[f64;4];
fn rows(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: actual generated skin rows".into())}
fn idx(v:&Value)->Option<usize>{v.as_u64().and_then(|v|usize::try_from(v).ok())}
fn vec<const N:usize>(v:&Value)->Option<[f64;N]>{let r=v.as_array().filter(|r|r.len()==N)?;let mut out=[0.;N];for(i,n)in r.iter().enumerate(){out[i]=n.as_f64().filter(|v|v.is_finite())?;}Some(out)}
fn matrix(v:&Value)->Option<Matrix>{let r=v.as_array().filter(|r|r.len()==4)?;Some([vec(&r[0])?,vec(&r[1])?,vec(&r[2])?,vec(&r[3])?])}
fn sub(a:P,z:P)->P{std::array::from_fn(|i|a[i]-z[i])}
fn norm(p:P)->f64{p[0].hypot(p[1]).hypot(p[2])}
fn cross(a:P,z:P)->P{[a[1]*z[2]-a[2]*z[1],a[2]*z[0]-a[0]*z[2],a[0]*z[1]-a[1]*z[0]]}
fn area(p:[P;3])->f64{norm(cross(sub(p[1],p[0]),sub(p[2],p[0])))}
fn affine(m:Matrix,p:P)->P{std::array::from_fn(|i|m[i][3]+(0..3).map(|k|m[i][k]*p[k]).sum::<f64>())}
fn qmul(a:Q,z:Q)->Q{let [x,y,z0,w]=a;let [u,v,r,s]=z;[w*u+x*s+y*r-z0*v,w*v-x*r+y*s+z0*u,w*r+x*v-y*u+z0*s,w*s-x*u-y*v-z0*r]}
struct Joint{parent:Option<usize>,t:P,q:Q,s:P,axis:P,limits:[f64;2],inverse:Matrix}
struct Pose{matrices:Vec<Matrix>,joint:usize,angle:f64,held:bool}
struct Skin{ids:Vec<usize>,prior:Vec<f64>,trial:Vec<f64>,marked:bool}
struct Mesh{points:Vec<P>,faces:Vec<[usize;3]>,skin:Vec<Skin>}
fn rigs(asset:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Joint>>>{
    let catalog=rows(&asset["joints"])?;let bind=rows(&asset["inverse_bind_matrices"])?;
    if catalog.len()!=bind.len()||catalog.is_empty(){return Ok(None);}
    b.reserve((catalog.len()as u64).checked_mul(512).ok_or("E_LIMIT: generated pose joint roster")?)?;
    let names=catalog.iter().enumerate().map(|(i,v)|v["id"].as_str().map(|v|(v,i))).collect::<Option<BTreeMap<_,_>>>();
    let Some(names)=names.filter(|v|v.len()==catalog.len())else{return Ok(None)};
    let mut joints=Vec::new();for(i,j)in catalog.iter().enumerate(){b.charge(128,c)?;
        let p=if j["parent"].is_null(){None}else{let Some(p)=idx(&j["parent"]).or_else(||j["parent"].as_str().and_then(|v|names.get(v).copied())).filter(|p|*p<i)else{return Ok(None)};Some(p)};
        let (Some(t),Some(q),Some(s),Some(axis),Some(limits),Some(inverse))=(vec(&j["translation"]),vec::<4>(&j["rotation"]),vec(&j["scale"]),vec::<3>(&j["axis"]),vec::<2>(&j["limits"]),matrix(&bind[i]))else{return Ok(None)};
        if (q.iter().map(|v|v*v).sum::<f64>()-1.).abs()>1e-9||s.iter().any(|v|*v<=0.)||limits[0]>limits[1]{return Ok(None);}
        joints.push(Joint{parent:p,t,q,s,axis,limits,inverse});
    }
    let rest=pose(&joints,None,b,c)?;if rest.iter().any(|m|(0..4).any(|r|(0..4).any(|k|!m[r][k].is_finite()||(m[r][k]-identity()[r][k]).abs()>1e-9))){return Ok(None);}Ok(Some(joints))
}
fn pose(joints:&[Joint],rotation:Option<(usize,f64)>,b:&mut Budget,c:&AtomicBool)->Result<Vec<Matrix>>{
    let mut worlds=Vec::with_capacity(joints.len());let mut skin=Vec::with_capacity(joints.len());
    for(i,j)in joints.iter().enumerate(){b.charge(512,c)?;
        let q=if let Some((_,angle))=rotation.filter(|(k,_)|*k==i){let length=norm(j.axis);let(s,z)=(angle*0.5).sin_cos();let a=j.axis.map(|v|v*s/length);qmul(j.q,[a[0],a[1],a[2],z])}else{j.q};
        let local=reconstruct(j.t,q,j.s);let world=j.parent.map_or(local,|p|mul(worlds[p],local));worlds.push(world);skin.push(mul(world,j.inverse));
    }Ok(skin)
}
fn meshes(asset:&Value,joints:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Mesh>>>{
    let components=rows(&asset["components"])?;let mut output=Vec::new();
    let Some(requirements)=asset["surfaceConstruction"]["components"].as_array()else{return Ok(None)};
    for part in components{
        let points=rows(&part["vertices"])?;let triangles=rows(&part["triangles"])?;let n=points.len();
        let scratch=(n as u64).checked_mul(320).and_then(|v|v.checked_add((triangles.len()as u64).checked_mul(512)?)).ok_or("E_LIMIT: generated local skin proposals")?;
        b.reserve(scratch)?;
        let Some(points)=points.iter().map(vec::<3>).collect::<Option<Vec<_>>>()else{return Ok(None)};
        let mut faces=Vec::new();for row in triangles{b.charge(32,c)?;let Some(r)=row.as_array().filter(|r|r.len()==3)else{return Ok(None)};
            let(Some(a),Some(z),Some(q))=(idx(&r[0]),idx(&r[1]),idx(&r[2]))else{return Ok(None)};
            if [a,z,q].iter().any(|v|*v>=n)||area([points[a],points[z],points[q]])<=0.{return Ok(None);}faces.push([a,z,q]);}
        let weight=rows(&part["weights"])?;let indices=rows(&part["joint_indices"])?;
        let mut skin=Vec::<Skin>::new();
        if !weight.is_empty()||!indices.is_empty(){
            if weight.len()!=n||indices.len()!=n{return Ok(None);}
            for (w,j)in weight.iter().zip(indices){let w=rows(w)?;let j=rows(j)?;
                if w.len()!=j.len()||w.is_empty(){return Ok(None);}b.reserve((w.len()as u64).checked_mul(32).ok_or("E_LIMIT: actual skin row support")?)?;
                let (Some(ids),Some(values))=(j.iter().map(idx).collect::<Option<Vec<_>>>(),w.iter().map(|v|v.as_f64().filter(|v|v.is_finite()&&*v>=0.)).collect::<Option<Vec<_>>>())else{return Ok(None)};
                let mut unique=BTreeSet::new();if ids.iter().any(|i|*i>=joints||!unique.insert(*i))||(values.iter().sum::<f64>()-1.).abs()>1e-9{return Ok(None);}
                skin.push(Skin{ids,prior:values.clone(),trial:values,marked:false});
            }
            let Some(req)=requirements.iter().find(|r|r["component"]==part["id"])else{return Ok(None)};
            let Some(labels)=req["faceLabels"].as_array().filter(|v|v.len()==faces.len())else{return Ok(None)};
            let Some(protected)=req["protectedVertices"].as_array()else{return Ok(None)};
            let Some(features)=req["featureEdges"].as_array()else{return Ok(None)};
            let mut fixed=BTreeSet::new();for v in protected.iter().chain(features.iter().flat_map(|r|r["vertices"].as_array().into_iter().flatten())){let Some(i)=idx(v).filter(|v|*v<n)else{return Ok(None)};fixed.insert(i);}
            let mats=part["faceMaterials"].as_array();if mats.is_some_and(|m|m.len()!=faces.len()){return Ok(None);}
            let mut incident=vec![Vec::<usize>::new();n];let mut neighbors=vec![BTreeSet::<usize>::new();n];
            for(i,f)in faces.iter().enumerate(){b.charge(32,c)?;for k in 0..3{let a=f[k];let z=f[(k+1)%3];incident[a].push(i);neighbors[a].insert(z);neighbors[z].insert(a);}}
            let homogeneous=|i:usize|->bool{let Some(&first)=incident[i].first()else{return false};incident[i].iter().all(|&q|labels[first]==labels[q]&&mats.is_none_or(|r|r[first]==r[q]))};
            // Proposal uses only existing same-role and same positive
            // influence-support neighbors, preserving every existing
            // boundary, explicit feature and unsupported skin mechanism.
            for i in 0..n{if fixed.contains(&i)||!homogeneous(i)||skin[i].prior.iter().filter(|v|**v>0.).count()<2{continue;}
                let mut mean=vec![0.;skin[i].prior.len()];let mut observed=0usize;
                for &j in &neighbors[i]{b.charge(mean.len()as u64*8+16,c)?;
                    if fixed.contains(&j)||!homogeneous(j)||skin[i].ids!=skin[j].ids||skin[i].prior.iter().zip(&skin[j].prior).any(|(a,z)|(*a>0.)!=(*z>0.))||
                        labels[incident[i][0]]!=labels[incident[j][0]]||mats.is_some_and(|m|m[incident[i][0]]!=m[incident[j][0]]){continue;}
                    observed+=1;for k in 0..mean.len(){mean[k]+=skin[j].prior[k];}
                }
                if observed<2{continue;}
                for k in 0..mean.len(){mean[k]=0.5*skin[i].prior[k]+0.5*mean[k]/observed as f64;}
                let sum=mean.iter().sum::<f64>();if !sum.is_finite()||sum<=0.{continue;}
                mean.iter_mut().for_each(|v|*v/=sum);
                if mean.iter().zip(&skin[i].prior).all(|(a,z)|a.is_finite()&&(*a>0.)==(*z>0.)){skin[i].trial=mean;}
            }
        }
        output.push(Mesh{points,faces,skin});
    }
    Ok(Some(output))
}
fn points(mesh:&Mesh,pose:&Pose,trial:bool,marked:bool,b:&mut Budget,c:&AtomicBool)->Result<Vec<P>>{
    if mesh.skin.is_empty(){return Ok(mesh.points.clone());}
    let mut result=Vec::with_capacity(mesh.points.len());
    for (p,row)in mesh.points.iter().zip(&mesh.skin){let weights=if trial&&(!marked||row.marked){&row.trial}else{&row.prior};let mut value=[0.;3];
        for (&joint,&weight)in row.ids.iter().zip(weights){b.charge(32,c)?;let projected=affine(pose.matrices[joint],*p);for k in 0..3{value[k]+=weight*projected[k];}}
        result.push(value);
    }Ok(result)
}
fn loss(rest:[P;3],posed:[P;3])->(f64,bool){
    let a=area(rest);let z=area(posed);let ratio=z/a;
    if !ratio.is_finite(){return(f64::INFINITY,true);}
    let collapse=ratio<=f64::EPSILON.sqrt();let mut score=ratio.max(f64::MIN_POSITIVE).ln().powi(2);
    for k in 0..3{let a=norm(sub(rest[k],rest[(k+1)%3]));let z=norm(sub(posed[k],posed[(k+1)%3]));let r=z/a;
        if !r.is_finite(){return(f64::INFINITY,true);}score+=r.max(f64::MIN_POSITIVE).ln().powi(2);
    }(score,collapse)
}
fn contact(meshes:&[Mesh],old:&[Vec<P>],new:&[Vec<P>],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    use crate::native_geometry::{Bvh,Triangle};
    b.with_live_scope(|b|{
        let count=meshes.iter().try_fold(0usize,|v,m|v.checked_add(m.faces.len()).ok_or("E_LIMIT: actual posed skin face roster"))?;
        b.reserve((count as u64).checked_mul(192).ok_or("E_LIMIT: actual posed skin contact workspace")?)?;
        let mut before=Vec::<Triangle>::new();let mut after=Vec::<Triangle>::new();let mut faces=Vec::new();let mut domains=Vec::new();let mut offset=0;
        for (domain,mesh) in meshes.iter().enumerate(){
            // No newly proposed within-component skin can self-intersect.
            let tree=Bvh::build(mesh.faces.len(),8,|i|Ok(mesh.faces[i].map(|v|new[domain][v])),b,c)?;
            let pairs=mesh.faces.len().checked_mul(mesh.faces.len()).ok_or("E_LIMIT: posed skin pairs")?;
            let result=tree.surface_intersections(&mesh.faces,pairs.max(1),1,b,c);b.release(tree.resident_bytes());
            if !result?.1.is_empty(){return Ok(false);}
            for f in &mesh.faces{b.charge(48,c)?;before.push(f.map(|v|old[domain][v]));after.push(f.map(|v|new[domain][v]));faces.push(f.map(|v|offset+v));domains.push(domain);}
            offset=offset.checked_add(mesh.points.len()).ok_or("E_LIMIT: posed skin vertex roster")?;
        }
        if meshes.len()>1{let a=Bvh::build(count,8,|i|Ok(before[i]),b,c)?;let z=Bvh::build(count,8,|i|Ok(after[i]),b,c)?;
            if a.cross_contact_delta(&z,&faces,&domains,b,c)?["sameExactFaceContactIncidence"]!=true{return Ok(false);}
        }Ok(true)
    })
}
pub(crate) fn refine(mut asset:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if asset["componentCoordinates"]!="bind-world"||asset["skinConvention"]!="world-joint-times-inverse-bind"||asset["matrixConvention"]!="row-major"||
        !asset["solidReconstruction"].is_null(){return Ok(json!({"asset":asset,"receipt":null}));}
    let result=b.with_live_scope(|b|->Result<Value>{
        let Some(joints)=rigs(&asset,b,c)?else{return Ok(Value::Null)};
        let Some(mut meshes)=meshes(&asset,joints.len(),b,c)?else{return Ok(Value::Null)};
        let mut affected=BTreeSet::new();for mesh in &meshes{for row in &mesh.skin{if row.trial!=row.prior{for (&i,&w) in row.ids.iter().zip(&row.prior){if w>0.{let mut j=Some(i);while let Some(p)=j{affected.insert(p);j=joints[p].parent;}}}}}}
        if affected.is_empty(){return Ok(Value::Null);}
        let mut tests=Vec::new();for i in affected{let j=&joints[i];if j.limits[0]>0.||j.limits[1]<0.||(!norm(j.axis).is_finite()||norm(j.axis)<=f64::EPSILON){continue;}
            for angle in j.limits{if angle!=0.&&angle.is_finite(){tests.push((i,angle*0.5,false));tests.push((i,angle,true));}}
        }
        if tests.is_empty(){return Ok(Value::Null);}
        let bytes=(tests.len()as u64).checked_mul(joints.len()as u64).and_then(|v|v.checked_mul(128)).ok_or("E_LIMIT: actual generated pose bank")?;
        let work=(tests.len()as u64).saturating_mul(joints.len()as u64*512+meshes.iter().map(|m|m.faces.len()as u64*128+m.skin.iter().map(|r|r.ids.len()as u64*128).sum::<u64>()).sum::<u64>());
        if bytes>b.max_bytes.saturating_sub(b.live_bytes)||work>b.max_work.saturating_sub(b.work)/3{return Ok(Value::Null);}
        b.reserve(bytes)?;let poses=tests.into_iter().map(|(joint,angle,held)|Ok(Pose{matrices:pose(&joints,Some((joint,angle)),b,c)?,joint,angle,held})).collect::<Result<Vec<_>>>()?;
        let n=meshes.iter().map(|m|m.points.len()as u64).sum::<u64>();b.reserve(n.checked_mul(64).ok_or("E_LIMIT: posed skin comparison points")?)?;
        // Find the actual strained faces helped by the proposed local
        // skin blend in fitting poses. Only implicated learned rows change.
        for pose in poses.iter().filter(|p|!p.held){for mesh in &mut meshes{if mesh.skin.is_empty(){continue;}
            let old=points(mesh,pose,false,false,b,c)?;let new=points(mesh,pose,true,false,b,c)?;
            for f in &mesh.faces{b.charge(64,c)?;let rest=f.map(|i|mesh.points[i]);let (a,_)=loss(rest,f.map(|i|old[i]));let (z,collapsed)=loss(rest,f.map(|i|new[i]));
                if z<a&&!collapsed{for &i in f{if mesh.skin[i].trial!=mesh.skin[i].prior{mesh.skin[i].marked=true;}}}
            }
        }}
        let changed=meshes.iter().flat_map(|m|&m.skin).filter(|r|r.marked).count();if changed==0{return Ok(Value::Null);}
        let mut before=[0.;2];let mut after=[0.;2];let mut reports=Vec::new();
        for pose in &poses{
            let old=meshes.iter().map(|m|points(m,pose,false,true,b,c)).collect::<Result<Vec<_>>>()?;
            let new=meshes.iter().map(|m|points(m,pose,true,true,b,c)).collect::<Result<Vec<_>>>()?;
            let(mut a,mut z,mut old_bad,mut new_bad)=(0.,0.,0usize,0usize);
            for(i,mesh)in meshes.iter().enumerate(){let(mut x,mut y)=(0.,0.);let(mut prior_bad,mut next_bad)=(0usize,0usize);let(mut old_max,mut new_max)=(0f64,0f64);
                for f in &mesh.faces{b.charge(64,c)?;let rest=f.map(|i|mesh.points[i]);let(old,prior)=loss(rest,f.map(|j|old[i][j]));let(new,next)=loss(rest,f.map(|j|new[i][j]));
                    if next&&!prior{return Ok(Value::Null);}
                    x+=old;y+=new;old_max=old_max.max(old);new_max=new_max.max(new);prior_bad+=usize::from(prior);next_bad+=usize::from(next);}
                if !x.is_finite()||!y.is_finite()||y>x||new_max>old_max||next_bad>prior_bad{return Ok(Value::Null);}
                a+=x;z+=y;old_bad+=prior_bad;new_bad+=next_bad;
            }
            if old!=new&&!contact(&meshes,&old,&new,b,c)?{return Ok(Value::Null);}
            let partition=usize::from(pose.held);before[partition]+=a;after[partition]+=z;
            reports.push(json!({"joint":pose.joint,"radians":pose.angle,"heldoutGeneratedStress":pose.held,"edgeAreaStrainBefore":a,"edgeAreaStrainAfter":z,
                "collapsedFacesBefore":old_bad,"collapsedFacesAfter":new_bad}));
        }
        if !(after[0]<before[0]&&after[1]<before[1]){return Ok(Value::Null);}
        for (part,mesh) in asset["components"].as_array_mut().unwrap().iter_mut().zip(&meshes){if mesh.skin.is_empty(){continue;}
            for (i,row)in mesh.skin.iter().enumerate(){if row.marked{part["weights"][i]=json!(row.trial);}}
        }
        Ok(json!({"schema":"asterion.e03-generated-skin-stress-refinement/1","actualCorrectedRows":changed,"generatedPoseChecks":reports,
            "fittingStrainBefore":before[0],"fittingStrainAfter":after[0],"heldoutStrainBefore":before[1],"heldoutStrainAfter":after[1],
            "geometryJointTransformsAndPositiveInfluenceSupportPreserved":true,"semanticFeaturesUnchanged":true,"independentMotionCapture":false,
            "continuousPoseRangeVerified":false,"independentDeformationQualityVerified":false}))
    });
    let receipt=match result{Ok(v)=>v,Err(e)if ["E_LIMIT:","E_RESOURCE_EXHAUSTED:","E_GEOMETRY:","E_TOPOLOGY:","E_NUMERIC:"].iter().any(|prefix|e.to_string().starts_with(prefix))=>Value::Null,Err(e)=>return Err(e)};
    Ok(json!({"asset":asset,"receipt":receipt}))
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn actual_generated_articulation_repairs_local_skin_strain_without_changing_bind_shape()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<29);
        let root=json!({"id":"root","parent":null,"translation":[0.,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.],"axis":[0.,0.,1.],"limits":[0.,0.]});
        let tip=json!({"id":"hinge","parent":0,"translation":[0.,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.],"axis":[0.,0.,1.],"limits":[0.,0.5]});
        let asset=json!({"componentCoordinates":"bind-world","skinConvention":"world-joint-times-inverse-bind","matrixConvention":"row-major",
            "joints":[root,tip],"inverse_bind_matrices":[identity(),identity()],
            "components":[{"id":"panel","vertices":[[1.,-0.2,0.],[2.,-0.2,0.],[2.,0.2,0.],[1.,0.2,0.]],"triangles":[[0,1,2],[0,2,3]],
                "weights":[[0.9,0.1],[0.1,0.9],[0.9,0.1],[0.1,0.9]],"joint_indices":vec![[0,1];4],"material":0}],
            "surfaceConstruction":{"components":[{"component":"panel","faceLabels":["panel","panel"],"protectedVertices":[],"featureEdges":[]}]}});
        let out=refine(asset.clone(),&mut b,&c)?;let receipt=&out["receipt"];
        assert!(receipt["actualCorrectedRows"].as_u64().unwrap_or(0)>0);
        assert!(receipt["heldoutStrainAfter"].as_f64().unwrap()<receipt["heldoutStrainBefore"].as_f64().unwrap());
        assert_eq!(out["asset"]["components"][0]["vertices"],asset["components"][0]["vertices"]);
        assert_eq!(out["asset"]["components"][0]["joint_indices"],asset["components"][0]["joint_indices"]);
        assert_eq!(out["asset"]["joints"],asset["joints"]);assert_eq!(receipt["independentMotionCapture"],false);
        println!("actual local skin rows {} heldout generated strain {} -> {}",receipt["actualCorrectedRows"],receipt["heldoutStrainBefore"],receipt["heldoutStrainAfter"]);
        Ok(())
    }
}
