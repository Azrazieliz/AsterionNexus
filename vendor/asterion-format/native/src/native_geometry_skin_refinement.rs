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
struct Pose{matrices:Vec<Matrix>}
#[derive(Clone)]struct Stress{rotations:Vec<(usize,f64)>,held:bool}
struct Skin{ids:Vec<usize>,prior:Vec<f64>,trial:Vec<f64>,marked:bool,positive:Vec<(usize,usize)>}
// The conventional editable interchange stores vertices, weights, TRS and
// bind matrices as binary32 data. Evaluate their actual portable values,
// rather than treating an f64-only improvement as delivered deformation.
fn portable(v:f64)->f64{f64::from(v as f32)}
fn qportable(mut q:Q)->Result<Q>{
    q=q.map(portable);let n=q.iter().map(|v|v*v).sum::<f64>().sqrt();
    if !n.is_finite()||n<=0.{return Err("E_NUMERIC: actual portable generated quaternion".into());}
    Ok(q.map(|v|v/n))
}
fn bits(v:f64)->u32{let x=v as f32;if x==0.{0}else{x.to_bits()}}
fn changed(row:&Skin)->bool{row.prior.iter().zip(&row.trial).any(|(&a,&z)|bits(a)!=bits(z))}
fn same_positive(a:&Skin,z:&Skin)->bool{a.positive.len()==z.positive.len()&&a.positive.iter().zip(&z.positive).all(|(x,y)|x.0==y.0)}
fn keeps_portable_support(a:&Skin,z:&[f64])->bool{a.prior.iter().zip(z).all(|(&before,&after)|after.is_finite()&&
    (before>0.)==(after>0.)&&(before as f32>0.)==(after as f32>0.)&&(!(before>0.)||after as f32>0.))}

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
    let rest=pose(&joints,&[],false,b,c)?;if rest.iter().any(|m|(0..4).any(|r|(0..4).any(|k|!m[r][k].is_finite()||(m[r][k]-identity()[r][k]).abs()>1e-9))){return Ok(None);}Ok(Some(joints))
}
fn pose(joints:&[Joint],rotations:&[(usize,f64)],binary32:bool,b:&mut Budget,c:&AtomicBool)->Result<Vec<Matrix>>{
    let mut worlds=Vec::with_capacity(joints.len());let mut skin=Vec::with_capacity(joints.len());
    for(i,j)in joints.iter().enumerate(){b.charge(512,c)?;
        let base=if binary32{qportable(j.q)?}else{j.q};
        let q=if let Some((_,angle))=rotations.iter().copied().find(|(k,_)|*k==i){
            let length=norm(j.axis);let(s,z)=(angle*0.5).sin_cos();let a=j.axis.map(|v|v*s/length);
            let q=qmul(base,[a[0],a[1],a[2],z]);if binary32{qportable(q)?}else{q}
        }else{base};
        let (t,scale,inverse)=if binary32{(j.t.map(portable),j.s.map(portable),j.inverse.map(|r|r.map(portable)))}else{(j.t,j.s,j.inverse)};
        if t.iter().chain(&scale).any(|v|!v.is_finite())||scale.iter().any(|v|*v<=0.)||
            inverse.iter().flatten().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual portable bind extent".into());}
        let local=reconstruct(t,q,scale);let world=j.parent.map_or(local,|p|mul(worlds[p],local));worlds.push(world);skin.push(mul(world,inverse));
    }Ok(skin)
}
fn meshes(asset:&Value,joints:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Mesh>>>{
    let components=rows(&asset["components"])?;let mut output=Vec::new();
    let Some(requirements)=asset["surfaceConstruction"]["components"].as_array()else{return Ok(None)};
    for part in components{
        let points=rows(&part["vertices"])?;let triangles=rows(&part["triangles"])?;let n=points.len();
        let scratch=(n as u64).checked_mul(320).and_then(|v|v.checked_add((triangles.len()as u64).checked_mul(512)?)).ok_or("E_LIMIT: generated local skin proposals")?;
        b.reserve(scratch)?;
        let Some(points)=points.iter().map(|v|vec::<3>(v).map(|v|v.map(portable))).collect::<Option<Vec<_>>>()else{return Ok(None)};
        if points.iter().flatten().any(|v|!v.is_finite()){return Ok(None);}
        let mut faces=Vec::new();for row in triangles{b.charge(32,c)?;let Some(r)=row.as_array().filter(|r|r.len()==3)else{return Ok(None)};
            let(Some(a),Some(z),Some(q))=(idx(&r[0]),idx(&r[1]),idx(&r[2]))else{return Ok(None)};
            if [a,z,q].iter().any(|v|*v>=n){return Ok(None);}let extent=area([points[a],points[z],points[q]]);
            if !extent.is_finite()||extent<=0.{return Ok(None);}faces.push([a,z,q]);}
        let weight=rows(&part["weights"])?;let indices=rows(&part["joint_indices"])?;
        let mut skin=Vec::<Skin>::new();
        if !weight.is_empty()||!indices.is_empty(){
            if weight.len()!=n||indices.len()!=n{return Ok(None);}
            for (w,j)in weight.iter().zip(indices){let w=rows(w)?;let j=rows(j)?;
                if w.len()!=j.len()||w.is_empty(){return Ok(None);}b.reserve((w.len()as u64).checked_mul(64).ok_or("E_LIMIT: actual skin row support")?)?;
                let (Some(ids),Some(values))=(j.iter().map(idx).collect::<Option<Vec<_>>>(),w.iter().map(|v|v.as_f64().filter(|v|v.is_finite()&&*v>=0.)).collect::<Option<Vec<_>>>())else{return Ok(None)};
                let mut unique=BTreeSet::new();if ids.iter().any(|i|*i>=joints||!unique.insert(*i))||(values.iter().sum::<f64>()-1.).abs()>1e-9{return Ok(None);}
                let mut positive=ids.iter().enumerate().filter(|(k,_)|values[*k]>0.).map(|(k,&id)|(id,k)).collect::<Vec<_>>();
                positive.sort_unstable();
                skin.push(Skin{ids,prior:values.clone(),trial:values,marked:false,positive});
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
            for i in 0..n{if fixed.contains(&i)||!homogeneous(i)||skin[i].positive.len()<2||
                !keeps_portable_support(&skin[i],&skin[i].prior){continue;}
                let mut mean=vec![0.;skin[i].prior.len()];let mut observed=0usize;
                for &j in &neighbors[i]{b.charge(mean.len()as u64*8+16,c)?;
                    if fixed.contains(&j)||!homogeneous(j)||!same_positive(&skin[i],&skin[j])||
                        labels[incident[i][0]]!=labels[incident[j][0]]||mats.is_some_and(|m|m[incident[i][0]]!=m[incident[j][0]]){continue;}
                    // Palette order and zero-padding are not different
                    // learned skin support. Resolve by actual joint ID.
                    observed+=1;for (&(_,a),&(_,z)) in skin[i].positive.iter().zip(&skin[j].positive){mean[a]+=skin[j].prior[z];}
                }
                if observed<2{continue;}
                for k in 0..mean.len(){mean[k]=0.5*skin[i].prior[k]+0.5*mean[k]/observed as f64;}
                let sum=mean.iter().sum::<f64>();if !sum.is_finite()||sum<=0.{continue;}
                mean.iter_mut().for_each(|v|*v/=sum);
                if keeps_portable_support(&skin[i],&mean){skin[i].trial=mean;}
            }
        }
        output.push(Mesh{points,faces,skin});
    }
    Ok(Some(output))
}
type Member=(usize,usize);
/// An exact coincident portable vertex and equal original positive skin
/// map already deform together under every pose. Preserve that relation
/// even when UV/material splits put copies in separate components; no
/// inferred weld, mesh topology change or near-coordinate matching.
fn preserve_copies(meshes:&mut [Mesh],b:&mut Budget,c:&AtomicBool)->Result<Vec<Vec<Member>>>{
    type Key=([u32;3],Vec<(usize,u32)>);
    let mut roster=BTreeMap::<Key,Vec<Member>>::new();
    for(mi,m)in meshes.iter().enumerate(){for(vi,row)in m.skin.iter().enumerate(){
        b.charge((row.positive.len()as u64).checked_mul(96).and_then(|v|v.checked_add(128)).ok_or("E_LIMIT: portable skin copy work")?,c)?;
        b.reserve((row.positive.len()as u64).checked_mul(48).and_then(|v|v.checked_add(160)).ok_or("E_LIMIT: portable skin copy index")?)?;
        let key=(m.points[vi].map(bits),row.positive.iter().filter_map(|&(id,k)|{
            let v=bits(row.prior[k]);(v!=0).then_some((id,v))
        }).collect::<Vec<_>>());
        roster.entry(key).or_default().push((mi,vi));
    }}
    let mut groups=Vec::new();
    for ((_,support),members) in roster{
        if members.len()<2||!members.iter().any(|&(m,v)|changed(&meshes[m].skin[v])){continue;}
        // An unchanged/protected copy prevents one-sided correction. Only
        // identical original support and independently eligible proposals
        // may agree on one shared corrected weight map.
        let eligible=members.iter().all(|&(m,v)|{
            let row=&meshes[m].skin[v];changed(row)&&row.positive.len()==support.len()&&keeps_portable_support(row,&row.trial)
        });
        if !eligible{for &(m,v)in &members{let row=&mut meshes[m].skin[v];row.trial.clone_from(&row.prior);}continue;}
        let mut mean=vec![0.;support.len()];
        for &(m,v)in &members{let row=&meshes[m].skin[v];b.charge((mean.len()as u64).checked_mul(16).ok_or("E_LIMIT: copied skin proposal")?,c)?;
            for (k,&(_,at))in row.positive.iter().enumerate(){mean[k]+=row.trial[at];}}
        let total=mean.iter().sum::<f64>();if !total.is_finite()||total<=0.{return Err("E_NUMERIC: actual coincident skin proposal".into());}
        mean.iter_mut().for_each(|x|*x/=total);
        for &(m,v)in &members{
            let row=&mut meshes[m].skin[v];let mut candidate=vec![0.;row.prior.len()];
            for(k,&(_,at))in row.positive.iter().enumerate(){candidate[at]=mean[k];}
            if !keeps_portable_support(row,&candidate){return Err("E_NUMERIC: coincident portable skin support changed".into());}row.trial=candidate;
        }
        groups.push(members);
    }
    Ok(groups)
}
fn moving(j:&Joint)->bool{
    j.limits[0]<=0.&&j.limits[1]>=0.&&j.limits.iter().any(|a|*a!=0.&&a.is_finite())&&norm(j.axis).is_finite()&&norm(j.axis)>f64::EPSILON
}
fn add_ancestors(mut i:Option<usize>,joints:&[Joint],out:&mut BTreeSet<usize>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    while let Some(id)=i{b.charge(48,c)?;if moving(&joints[id]){out.insert(id);}i=joints[id].parent;}Ok(())
}
/// Same-surface joint pairs come from actual positive influence ancestry
/// of every face with a proposed correction. Include adjacent unmodified
/// influences if they participate in that face; testing them jointly is
/// materially different from adding two independent single-joint scores.
fn stresses(meshes:&[Mesh],joints:&[Joint],b:&mut Budget,c:&AtomicBool)->Result<(Vec<Stress>,usize)>{
    let mut affected=BTreeSet::new();let mut pairs=BTreeSet::<(usize,usize)>::new();
    for mesh in meshes{for row in &mesh.skin{if changed(row){for &(joint,_)in &row.positive{add_ancestors(Some(joint),joints,&mut affected,b,c)?;}}}}
    if affected.is_empty(){return Ok((Vec::new(),0));}
    for mesh in meshes{
        if mesh.skin.is_empty(){continue;}
        for face in &mesh.faces{
            b.charge(32,c)?;
            if !face.iter().any(|&v|changed(&mesh.skin[v])){continue;}
            let mut support=BTreeSet::new();
            for &v in face{for &(joint,_)in &mesh.skin[v].positive{add_ancestors(Some(joint),joints,&mut support,b,c)?;}}
            for &a in &support{for &z in support.range((std::ops::Bound::Excluded(a),std::ops::Bound::Unbounded)){
                b.charge(64,c)?;if (affected.contains(&a)||affected.contains(&z))&&pairs.insert((a,z)){b.reserve(96)?;}
            }}
        }
    }
    let mut tests=Vec::new();
    let mut add=|rotations:Vec<(usize,f64)>,held:bool,b:&mut Budget|->Result<()>{
        // Retain the actual per-pose comparison receipt as well as the
        // two-joint (or one-joint) stress declaration.
        b.reserve(768)?;b.charge(64,c)?;tests.push(Stress{rotations,held});Ok(())
    };
    for i in affected{for a in joints[i].limits{if a!=0.&&a.is_finite(){
        add(vec![(i,a*0.5)],false,b)?;add(vec![(i,a)],true,b)?;
    }}}
    let pair_count=pairs.len();
    for (i,j) in pairs{for a in joints[i].limits{if a==0.||!a.is_finite(){continue;}
        for z in joints[j].limits{if z==0.||!z.is_finite(){continue;}
            add(vec![(i,a*0.5),(j,z*0.5)],false,b)?;
            add(vec![(i,a),(j,z)],true,b)?;
        }
    }}
    Ok((tests,pair_count))
}
fn points(mesh:&Mesh,pose:&Pose,trial:bool,marked:bool,b:&mut Budget,c:&AtomicBool)->Result<Vec<P>>{
    if mesh.skin.is_empty(){return Ok(mesh.points.clone());}
    let mut result=Vec::with_capacity(mesh.points.len());
    for (p,row)in mesh.points.iter().zip(&mesh.skin){let weights=if trial&&(!marked||row.marked){&row.trial}else{&row.prior};let mut value=[0.;3];
        for (&joint,&weight)in row.ids.iter().zip(weights){b.charge(32,c)?;let projected=affine(pose.matrices[joint],*p);for k in 0..3{value[k]+=portable(weight)*projected[k];}}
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
        let mut before=Vec::<Triangle>::new();let mut after=Vec::<Triangle>::new();let mut faces=Vec::new();let mut offset=0;
        for (domain,mesh) in meshes.iter().enumerate(){
            for f in &mesh.faces{b.charge(48,c)?;before.push(f.map(|v|old[domain][v]));after.push(f.map(|v|new[domain][v]));faces.push(f.map(|v|offset+v));}
            offset=offset.checked_add(mesh.points.len()).ok_or("E_LIMIT: posed skin vertex roster")?;
        }
        // Scope every distinct face separately so the same exact incidence
        // comparison traverses ALL original face pairs, within one part
        // and across parts. Original shared vertex/edge incidence remains
        // explicit. Existing seams and intentional contacts are not
        // mislabeled as new intersections; no added or lost pair allowed.
        let all_faces=(0..count).collect::<Vec<_>>();
        let a=Bvh::build(count,8,|i|Ok(before[i]),b,c)?;let z=Bvh::build(count,8,|i|Ok(after[i]),b,c)?;
        Ok(a.cross_contact_delta(&z,&faces,&all_faces,b,c)?["sameExactFaceContactIncidence"]==true)
    })
}
/// Binary32 export can make mathematically identical f64 rest matrices
/// slightly nonidentity. Require the actual corrected rest vertices to
/// retain their original portable position within the error scale of the
/// contributing arithmetic, and preserve exact geometry contact incidence.
fn rest_preserved(meshes:&[Mesh],rest:&Pose,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let old=meshes.iter().map(|m|points(m,rest,false,true,b,c)).collect::<Result<Vec<_>>>()?;
    let new=meshes.iter().map(|m|points(m,rest,true,true,b,c)).collect::<Result<Vec<_>>>()?;
    for (m,mesh)in meshes.iter().enumerate(){
        for (i,row)in mesh.skin.iter().enumerate().filter(|(_,r)|r.marked){
            let mut extent=norm(mesh.points[i]);
            for &(joint,_)in &row.positive{b.charge(64,c)?;extent=extent.max(norm(affine(rest.matrices[joint],mesh.points[i])));}
            let error=norm(sub(old[m][i],new[m][i]));
            if !extent.is_finite()||!error.is_finite()||error>64.*f64::from(f32::EPSILON)*extent.max(f64::MIN_POSITIVE){return Ok(false);}
        }
        for face in &mesh.faces{b.charge(64,c)?;
            let (_,a)=loss(face.map(|i|mesh.points[i]),face.map(|i|old[m][i]));
            let (_,z)=loss(face.map(|i|mesh.points[i]),face.map(|i|new[m][i]));
            if z&&!a{return Ok(false);}
        }
    }
    if old!=new&&!contact(meshes,&old,&new,b,c)?{return Ok(false);}
    Ok(true)
}
pub(crate) fn refine(mut asset:Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if asset["componentCoordinates"]!="bind-world"||asset["skinConvention"]!="world-joint-times-inverse-bind"||asset["matrixConvention"]!="row-major"||
        !asset["solidReconstruction"].is_null(){return Ok(json!({"asset":asset,"receipt":null}));}
    // This optional correction cannot exhaust mandatory editable output.
    // Actual pair and surface populations determine the admitted work;
    // there is no fixed maximum joints, faces, or supported pose count.
    let work_limit=b.max_work;b.max_work=b.work.saturating_add(work_limit.saturating_sub(b.work)/3);
    let result=b.with_live_scope(|b|->Result<Value>{
        let Some(joints)=rigs(&asset,b,c)?else{return Ok(Value::Null)};
        let Some(mut meshes)=meshes(&asset,joints.len(),b,c)?else{return Ok(Value::Null)};
        let groups=preserve_copies(&mut meshes,b,c)?;
        let (tests,pair_count)=stresses(&meshes,&joints,b,c)?;
        if tests.is_empty(){return Ok(Value::Null);}
        let point_work=meshes.iter().try_fold(0u64,|n,m|{
            let face=(m.faces.len()as u64).checked_mul(128)?;
            let influences=m.skin.iter().try_fold(0u64,|v,r|v.checked_add((r.ids.len()as u64).checked_mul(128)?))?;
            n.checked_add(face)?.checked_add(influences)
        }).ok_or("E_LIMIT: complete generated stress work")?;
        let per_pose=(joints.len()as u64).checked_mul(512).and_then(|v|v.checked_add(point_work)).ok_or("E_LIMIT: generated stress pose work")?;
        let work=(tests.len()as u64).checked_mul(per_pose).ok_or("E_LIMIT: complete generated stress roster")?;
        if work>b.max_work.saturating_sub(b.work){return Ok(Value::Null);}
        // A single actual pose matrix roster is live at a time. Replaying
        // deterministic joint arithmetic is far smaller than retaining
        // all joint-by-combination matrices throughout a large rig.
        b.reserve((joints.len()as u64).checked_mul(256).ok_or("E_LIMIT: generated portable pose workspace")?)?;
        let n=meshes.iter().try_fold(0u64,|v,m|v.checked_add(m.points.len()as u64)).ok_or("E_LIMIT: posed skin vertex count")?;
        b.reserve(n.checked_mul(64).ok_or("E_LIMIT: actual posed skin comparison points")?)?;
        // Fit only interior generated ranges. Held full ranges, including
        // both active joints, never determine which skin rows are marked.
        for stress in tests.iter().filter(|p|!p.held){
            let pose=Pose{matrices:pose(&joints,&stress.rotations,true,b,c)?};
            for mesh in &mut meshes{if mesh.skin.is_empty(){continue;}
                let old=points(mesh,&pose,false,false,b,c)?;let new=points(mesh,&pose,true,false,b,c)?;
                for f in &mesh.faces{b.charge(64,c)?;let rest=f.map(|i|mesh.points[i]);let (a,_)=loss(rest,f.map(|i|old[i]));let (z,collapsed)=loss(rest,f.map(|i|new[i]));
                    if z<a&&!collapsed{for &i in f{if changed(&mesh.skin[i]){mesh.skin[i].marked=true;}}}
                }
            }
        }
        // The exact original coincident deformation relation must not
        // tear because the fitting exercise implicated only one copy.
        let mut marked_groups=0usize;
        for group in &groups{if group.iter().any(|&(m,v)|meshes[m].skin[v].marked){
            marked_groups+=1;for &(m,v)in group{let row=&mut meshes[m].skin[v];row.marked=changed(row);}
        }}
        let changed_rows=meshes.iter().flat_map(|m|&m.skin).filter(|r|r.marked).count();
        if changed_rows==0{return Ok(Value::Null);}
        let rest=Pose{matrices:pose(&joints,&[],true,b,c)?};
        if !rest_preserved(&meshes,&rest,b,c)?{return Ok(Value::Null);}
        drop(rest);
        // Separate single-joint versus compound fit and untouched held
        // exercises. Every supported compound pair and every declared
        // nonzero endpoint combination must be considered, or no change.
        let mut before=[0.;4];let mut after=[0.;4];let mut counts=[0usize;4];let mut reports=Vec::new();
        for stress in &tests{
            let pose=Pose{matrices:pose(&joints,&stress.rotations,true,b,c)?};
            let old=meshes.iter().map(|m|points(m,&pose,false,true,b,c)).collect::<Result<Vec<_>>>()?;
            let new=meshes.iter().map(|m|points(m,&pose,true,true,b,c)).collect::<Result<Vec<_>>>()?;
            let(mut a,mut z,mut old_bad,mut new_bad)=(0.,0.,0usize,0usize);
            for(i,mesh)in meshes.iter().enumerate(){let(mut x,mut y)=(0.,0.);let(mut prior_bad,mut next_bad)=(0usize,0usize);let(mut old_max,mut new_max)=(0f64,0f64);
                for f in &mesh.faces{b.charge(64,c)?;let rest=f.map(|i|mesh.points[i]);let(old,prior)=loss(rest,f.map(|j|old[i][j]));let(new,next)=loss(rest,f.map(|j|new[i][j]));
                    if next&&!prior{return Ok(Value::Null);}
                    x+=old;y+=new;old_max=old_max.max(old);new_max=new_max.max(new);prior_bad+=usize::from(prior);next_bad+=usize::from(next);}
                if !x.is_finite()||!y.is_finite()||y>x||new_max>old_max||next_bad>prior_bad{return Ok(Value::Null);}
                a+=x;z+=y;old_bad+=prior_bad;new_bad+=next_bad;
            }
            if old!=new&&!contact(&meshes,&old,&new,b,c)?{return Ok(Value::Null);}
            let compound=stress.rotations.len()>1;
            let partition=usize::from(stress.held)+2*usize::from(compound);
            before[partition]+=a;after[partition]+=z;counts[partition]+=1;
            let mut report=json!({"rotations":stress.rotations.iter().map(|&(joint,angle)|json!({"joint":joint,"radians":angle})).collect::<Vec<_>>(),
                "compoundGeneratedStress":compound,"heldoutGeneratedStress":stress.held,"edgeAreaStrainBefore":a,"edgeAreaStrainAfter":z,
                "collapsedFacesBefore":old_bad,"collapsedFacesAfter":new_bad});
            if !compound{let(joint,angle)=stress.rotations[0];report["joint"]=json!(joint);report["radians"]=json!(angle);}
            reports.push(report);
        }
        if !(counts[0]>0&&counts[1]>0&&after[0]<before[0]&&after[1]<before[1])||
            pair_count>0&&!(counts[2]>0&&counts[3]>0&&after[2]<before[2]&&after[3]<before[3])||
            before.iter().chain(&after).any(|x|!x.is_finite()){return Ok(Value::Null);}
        for (part,mesh) in asset["components"].as_array_mut().unwrap().iter_mut().zip(&meshes){if mesh.skin.is_empty(){continue;}
            for (i,row)in mesh.skin.iter().enumerate(){if row.marked{part["weights"][i]=json!(row.trial);}}
        }
        Ok(json!({"schema":"asterion.e03-generated-skin-stress-refinement/1","actualCorrectedRows":changed_rows,"generatedPoseChecks":reports,
            "fittingStrainBefore":before[0]+before[2],"fittingStrainAfter":after[0]+after[2],
            "heldoutStrainBefore":before[1]+before[3],"heldoutStrainAfter":after[1]+after[3],
            "singleFitPoseChecks":counts[0],"singleHeldPoseChecks":counts[1],"compoundFitPoseChecks":counts[2],"compoundHeldPoseChecks":counts[3],
            "actualCoInfluencedJointPairs":pair_count,"compoundHeldoutStrainBefore":if pair_count>0{Some(before[3])}else{None},
            "compoundHeldoutStrainAfter":if pair_count>0{Some(after[3])}else{None},
            "actualCoincidentPortableSkinGroupsPreserved":marked_groups,"actualPortableRestNonregression":true,"binary32PortableStressEvaluation":true,
            "sameExactAllFaceContactIncidence":true,
            "geometryJointTransformsAndPositiveInfluenceSupportPreserved":true,"semanticFeaturesUnchanged":true,"independentMotionCapture":false,
            "continuousPoseRangeVerified":false,"independentDeformationQualityVerified":false}))
    });
    b.max_work=work_limit;
    let receipt=match result{Ok(v)=>v,Err(e)if ["E_LIMIT:","E_RESOURCE_EXHAUSTED:","E_BUDGET:","E_GEOMETRY:","E_TOPOLOGY:","E_NUMERIC:"].iter().any(|prefix|e.to_string().starts_with(prefix))=>Value::Null,Err(e)=>return Err(e)};
    Ok(json!({"asset":asset,"receipt":receipt}))
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn actual_generated_articulation_repairs_local_skin_strain_without_changing_bind_shape()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<29);
        let root=json!({"id":"root","parent":null,"translation":[0.,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.],"axis":[0.,0.,1.],"limits":[0.,0.]});
        let tip=json!({"id":"hinge","parent":0,"translation":[0.,0.,0.],"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.],"axis":[0.,0.,1.],"limits":[0.,0.15]});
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
        // The formerly used endpoint folds the actual adjacent faces,
        // creating overlap. Do not remove that established contact
        // merely to improve strain metrics.
        let mut folded=asset;folded["joints"][1]["limits"]=json!([0.,0.5]);
        let rejected=refine(folded.clone(),&mut b,&c)?;
        assert_eq!(rejected["asset"],folded);assert!(rejected["receipt"].is_null());
        Ok(())
    }
}
