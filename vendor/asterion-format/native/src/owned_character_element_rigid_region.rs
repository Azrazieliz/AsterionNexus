//! Fit signed original garment panels from tracked interior marks. No capture
//! needs to share the rest mesh's vertices or tessellation; withheld marks
//! can validate the selected joint but never choose it.
use super::*;
use std::collections::BTreeMap;

struct Mark{ordinal:usize,rest:Point,observed:Point,error:f64,rest_error:f64}
pub(super) struct RegionalFit{pub faces:BTreeSet<usize>,pub receipt:Value}

fn distance(a:Point,z:Point)->f64{norm(subtract(a,z))}
fn cross(a:Point,z:Point)->Point{[a[1]*z[2]-a[2]*z[1],a[2]*z[0]-a[0]*z[2],a[0]*z[1]-a[1]*z[0]]}
fn face_ordinals(value:&Value,points:usize)->Result<[usize;3]>{
    let row=value.as_array().filter(|v|v.len()==3).ok_or("E_INTEGRITY: exact original regional surface triangle")?;
    let result=[count(&row[0])?,count(&row[1])?,count(&row[2])?];
    if result.iter().any(|&v|v>=points)||result[0]==result[1]||result[0]==result[2]||result[1]==result[2]{
        return Err("E_INTEGRITY: original regional articulation face incidence".into());
    }
    Ok(result)
}
fn read_marks(source:&Value,faces:&[[usize;3]],grant:&BTreeSet<usize>,points:&[Point],settings:&Settings,
    remaining:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<Mark>>{
    let Some(rows)=source.as_array()else{
        if source.is_null(){return Ok(Vec::new());}
        return Err("E_EVIDENCE: original independently tracked garment surface marks".into());
    };
    if rows.len()>1024{return Err("E_LIMIT: signed regional measurement domain".into());}
    *remaining=remaining.checked_sub(rows.len()).ok_or("E_LIMIT: aggregate tracked garment surface observations")?;
    b.reserve(u64::try_from(rows.len())?.checked_mul(96).ok_or("E_LIMIT: retained sparse surface registration")?)?;
    let mut out=Vec::with_capacity(rows.len());
    for row in rows{
        b.charge(128,c)?;
        let ordinal=count(&row["originalFace"])?;
        if !grant.contains(&ordinal)||row["state"]!="observed-registered-metric"{
            return Err("E_SCOPE: sparse mark does not identify an original authorized surface triangle".into());
        }
        let w=tuple::<3>(&row["barycentric"])?;
        let error=positive(&row["maximumPositionErrorMetres"])?;
        if w.iter().any(|&n|!(0. ..=1.).contains(&n))||(w.iter().sum::<f64>()-1.).abs()>16.*f64::EPSILON||error>settings.measurement{
            return Err("E_EVIDENCE: bounded original rest mark and measured metric uncertainty".into());
        }
        let indices=faces[ordinal];
        let rest:Point=std::array::from_fn(|k| (0..3).map(|i| w[i]*points[indices[i]][k]).sum());
        if !rest.iter().all(|v:&f64|v.is_finite()){return Err("E_EVIDENCE: finite reconstructed rest mark".into());}
        let magnitude=indices.iter().flat_map(|&i|points[i].iter()).fold(1f64,|m,n|m.max(n.abs()));
        let rest_error=256.*f64::EPSILON*magnitude;
        out.push(Mark{ordinal,rest,rest_error,observed:tuple::<3>(&row["position"])?,error});
    }
    Ok(out)
}
fn spans(marks:&[Mark],minimum_area:f64,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if marks.len()<3{return Ok(false);}
    let origin=marks[0].rest;
    let mut far=origin;let mut extent=0f64;
    for mark in marks{
        b.charge(32,c)?;let d=distance(mark.rest,origin);if d>extent{far=mark.rest;extent=d;}
    }
    let baseline=subtract(far,origin);
    for mark in marks{
        b.charge(64,c)?;
        let span=norm(cross(baseline,subtract(mark.rest,origin)));
        let magnitude=origin.iter().chain(&far).chain(&mark.rest).fold(1f64,|m,v|m.max(v.abs()));
        if span.is_finite()&&span>minimum_area+4096.*f64::EPSILON*magnitude*magnitude{return Ok(true);}
    }
    Ok(false)
}
fn bounds(bank:&[Matrix],joint:usize,p:Point,measured:Point,error:f64,rest_error:f64)->[f64;2]{
    let m=&bank[joint];let d=distance(transform(m,p),measured);
    let operator=m[..3].iter().map(|r|r[..3].iter().map(|v|v.abs()).sum::<f64>()).sum::<f64>();
    let uncertainty=error+arithmetic_allowance(p,m,m,measured)+rest_error*operator;
    [outward(d-uncertainty,false),outward(d+uncertainty,true)]
}
fn qualified_sample(poses:&[Pose<'_>],marks:&[Vec<Mark>],joint:usize,heldout:bool,limit:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    let mut max=0f64;
    for (pose,marks) in poses.iter().zip(marks).filter(|(p,_)|p.heldout==heldout){
        b.charge(256,c)?;
        let m=&pose.bank[joint];
        let axes:[Point;3]=std::array::from_fn(|col|std::array::from_fn(|row|m[row][col]));
        let tolerance=4096.*f64::EPSILON;
        let proper=dot(cross(axes[0],axes[1]),axes[2]);
        if !proper.is_finite()||(proper-1.).abs()>tolerance||(0..3).any(|i|(0..3).any(|j|
            !dot(axes[i],axes[j]).is_finite()||(dot(axes[i],axes[j])-(if i==j{1.}else{0.})).abs()>tolerance)){
            return Ok(None);
        }
        for mark in marks{
            b.charge(128,c)?;
            let hi=bounds(pose.bank,joint,mark.rest,mark.observed,mark.error,mark.rest_error)[1];
            if !hi.is_finite()||hi>limit{return Ok(None);}
            max=max.max(hi);
        }
    }
    Ok(Some(max))
}
fn excludes(poses:&[Pose<'_>],marks:&[Vec<Mark>],chosen:usize,competitor:usize,s:&Settings,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let mut rejected=0;
    for (pose,marks) in poses.iter().zip(marks).filter(|(p,_)|!p.heldout){
        for mark in marks{
            b.charge(176,c)?;
            let lo=bounds(pose.bank,competitor,mark.rest,mark.observed,mark.error,mark.rest_error)[0];
            let excursion=distance(transform(&pose.bank[chosen],mark.rest),transform(&pose.bank[competitor],mark.rest));
            let pad=arithmetic_allowance(mark.rest,&pose.bank[chosen],&pose.bank[competitor],mark.observed);
            if lo.is_finite()&&lo>s.fit&&excursion.is_finite()&&excursion>s.excitation+pad{
                rejected+=1;break;
            }
        }
    }
    Ok(rejected>=2)
}
fn supported_faces(points:&[Point],faces:&[[usize;3]],grant:&BTreeSet<usize>,marks:&[Vec<Mark>],radius:f64,
    b:&mut Budget,c:&AtomicBool)->Result<BTreeSet<usize>>{
    b.reserve(u64::try_from(grant.len())?.checked_mul(352).ok_or("E_LIMIT: original sparse garment surface adjacency")?)?;
    let mut incident=BTreeMap::<[usize;2],Vec<usize>>::new();
    let edge_keys=|[a,z,k]:[usize;3]|[[a.min(z),a.max(z)],[z.min(k),z.max(k)],[k.min(a),k.max(a)]];
    for &n in grant{for edge in edge_keys(faces[n]){
        b.charge(64,c)?;incident.entry(edge).or_default().push(n);
    }}
    let mut common=grant.clone();
    for capture in marks{
        let reached=b.with_live_scope(|b|->Result<BTreeSet<usize>>{
            b.reserve(u64::try_from(grant.len())?.checked_mul(256).ok_or("E_LIMIT: exact observed original regional support bank")?)?;
            let mut physical=BTreeSet::new();
            for &n in grant{
                let facet=faces[n];
                // A single mark's rest-space ball must enclose the whole
                // source triangle (convexity), not only its centroid.
                for mark in capture{
                    b.charge(112,c)?;
                    let magnitude=facet.iter().flat_map(|&n|points[n].iter()).chain(&mark.rest).fold(1f64,|m,v|m.max(v.abs()));
                    if facet.iter().all(|&v|distance(points[v],mark.rest)+4096.*f64::EPSILON*magnitude+mark.rest_error<radius){
                        physical.insert(n);break;
                    }
                }
            }
            // A nearby coincident sheet alone is not an observation: reach
            // each candidate over the covered original edge graph starting
            // on a genuinely observed source face. Nonmanifold edges do
            // not certify continuation.
            let mut stack=Vec::new();let mut reached=BTreeSet::new();
            for mark in capture{
                b.charge(48,c)?;
                if physical.contains(&mark.ordinal)&&reached.insert(mark.ordinal){stack.push(mark.ordinal);}
            }
            while let Some(n)=stack.pop(){for edge in edge_keys(faces[n]){
                b.charge(96,c)?;
                if let Some(neighbors)=incident.get(&edge).filter(|row|row.len()==2){for &z in neighbors{
                    if physical.contains(&z)&&reached.insert(z){stack.push(z);}
                }}
            }}
            Ok(reached)
        })?;
        b.charge(u64::try_from(common.len())?.checked_mul(64).ok_or("E_LIMIT: exact fit/heldout surface support intersection")?,c)?;
        common.retain(|n|reached.contains(n));
        if common.is_empty(){break;}
    }
    Ok(common)
}
struct Selection{id:String,joint:usize,faces:Vec<usize>,maximum_fit:f64,maximum_check:f64}
pub(super) fn fit(spec:&Value,points:&[Point],source_faces:&[Value],poses:&[Pose<'_>],weights:&mut [Option<Acquired>],
    s:&Settings,remaining:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<RegionalFit>{
    let entries=spec["regions"].as_object().filter(|v|(1..=128).contains(&v.len())).ok_or("E_SCOPE: bounded signed original garment regions")?;
    let maximum=size(&spec["maximumRegionFaces"])?;
    let area=positive(&spec["minimumRestAnchorTwiceAreaSquareMetres"])?;
    let radius=positive(&spec["maximumObservedFaceRadiusMetres"])?;
    if spec["schema"]!="asterion.character-observed-rigid-element-regions/1"||maximum>65536||area>4.||radius>2.{
        return Err("E_SCOPE: exact signed regional articulation bounds".into());
    }
    b.reserve(u64::try_from(source_faces.len())?.checked_mul(80).ok_or("E_LIMIT: registered original regional face incidence")?)?;
    let faces=source_faces.iter().map(|f|{b.charge(48,c)?;face_ordinals(f,points.len())}).collect::<Result<Vec<_>>>()?;
    for pose in poses{
        if !pose.scope["surfaceMeasurements"].is_null(){
            let raw=pose.scope["surfaceMeasurements"].as_object().ok_or("E_EVIDENCE: measured original surface mark groups")?;
            b.charge(u64::try_from(raw.len())?.checked_mul(48).ok_or("E_LIMIT: sparse garment original region keys")?,c)?;
            if raw.keys().any(|id|!entries.contains_key(id)){return Err("E_SCOPE: unauthorized original garment region measurements".into());}
        }
    }
    let mut selected=Vec::new();let mut unresolved=Vec::new();let mut seen=BTreeSet::new();
    let mut count_total=0usize;
    for (id,row) in entries{
        b.charge(48,c)?;b.reserve(1024)?;
        key(&json!(id))?;
        let ordinals=row["originalFaces"].as_array().filter(|v|!v.is_empty()).ok_or("E_SCOPE: original garment face region")?;
        count_total=count_total.checked_add(ordinals.len()).ok_or("E_LIMIT: regional original face bank")?;
        if count_total>maximum{return Err("E_LIMIT: whole signed garment region face bank".into());}
        b.reserve(u64::try_from(ordinals.len())?.checked_mul(128).ok_or("E_LIMIT: exact regional face grants")?)?;
        let mut grant=BTreeSet::new();
        for f in ordinals{
            b.charge(64,c)?;let ordinal=count(f)?;
            if ordinal>=faces.len()||!seen.insert(ordinal)||!grant.insert(ordinal){return Err("E_SCOPE: disjoint exact original region face grants".into());}
        }
        let palette=row["candidateJoints"].as_array().filter(|v|(1..=64).contains(&v.len())).ok_or("E_SCOPE: exact eligible retained rigid joints")?;
        let mut joints=BTreeSet::new();
        for j in palette{
            b.charge(32,c)?;b.reserve(32)?;
            let j=count(j)?;
            if !joints.insert(j)||poses.iter().any(|p|j>=p.bank.len()){return Err("E_SCOPE: exact signed catalogue joint candidates".into());}
        }
        let fit=b.with_live_scope(|b|->Result<Option<Selection>>{
            let marks=poses.iter().map(|pose|read_marks(&pose.scope["surfaceMeasurements"][id],&faces,&grant,points,s,remaining,b,c)).collect::<Result<Vec<_>>>()?;
            for capture in &marks{if !spans(capture,area,b,c)?{return Ok(None);}}
            let mut candidate=None;
            for &joint in &joints{
                if let Some(error)=qualified_sample(poses,&marks,joint,false,s.fit,b,c)?{
                    if candidate.replace((joint,error)).is_some(){return Ok(None);}
                }
            }
            let Some((joint,mut maximum_fit))=candidate else{return Ok(None);};
            for &other in &joints{if other!=joint&&!excludes(poses,&marks,joint,other,s,b,c)?{return Ok(None);}}
            let Some(mut maximum_check)=qualified_sample(poses,&marks,joint,true,s.heldout,b,c)? else{return Ok(None);};
            let mut qualified=Vec::new();
            let supported=supported_faces(points,&faces,&grant,&marks,radius,b,c)?;
            for ordinal in supported{
                let face=faces[ordinal];
                let mut admissible=true;
                for v in face{
                    if weights[v].as_ref().is_some_and(|w|w.count!=1||w.ids[0]!=joint){admissible=false;break;}
                    for pose in poses{
                        b.charge(128,c)?;
                        if let Some(sample)=&pose.samples[v]{
                            let up=bounds(pose.bank,joint,points[v],sample.point,sample.error,0.)[1];
                            if !up.is_finite()||up>(if pose.heldout{s.heldout}else{s.fit}){admissible=false;break;}
                            if pose.heldout{maximum_check=maximum_check.max(up);}else{maximum_fit=maximum_fit.max(up);}
                        }
                    }
                    if !admissible{break;}
                }
                if admissible{qualified.push(ordinal);}
            }
            if qualified.is_empty(){return Ok(None);}
            Ok(Some(Selection{id:id.clone(),joint,faces:qualified,maximum_fit,maximum_check}))
        })?;
        if let Some(hit)=fit{
            b.reserve(u64::try_from(hit.faces.capacity())?.checked_mul(16).and_then(|n|n.checked_add(512)).ok_or("E_LIMIT: retained fitted garment face evidence")?)?;
            selected.push(hit);
        }else{unresolved.push(id.clone());}
    }
    // No invented joints at a shared native vertex. Distinct qualified
    // panels may touch only with identical rigid transforms at that vertex;
    // otherwise both conflicting faces stay unbound (never split topology).
    let mut incidence=BTreeMap::new();let mut conflicting=BTreeSet::new();
    for hit in &selected{for &n in &hit.faces{for &v in &faces[n]{
        b.charge(48,c)?;b.reserve(96)?;
        if incidence.insert(v,hit.joint).is_some_and(|prior|prior!=hit.joint){conflicting.insert(v);}
    }}}
    let mut retained=BTreeSet::new();let mut witnesses=Vec::new();
    for hit in selected{
        let mut retained_faces=Vec::new();
        for n in hit.faces{
            b.charge(80,c)?;
            if faces[n].iter().any(|v|conflicting.contains(v)){continue;}
            retained.insert(n);retained_faces.push(n);
            for &v in &faces[n]{if weights[v].is_none(){
                let w=Acquired{ids:vec![hit.joint],weights:vec![1.],count:1,weight_enclosure:[0.;2],
                    per_joint_enclosure:vec![[1.;2]],max_fit:hit.maximum_fit,max_check:hit.maximum_check};
                b.reserve(w.retained_bytes()?)?;weights[v]=Some(w);
            }}
        }
        if retained_faces.is_empty(){unresolved.push(hit.id);}else{
            witnesses.push(json!({"region":hit.id,"jointOrdinal":hit.joint,"actualOriginalFaces":retained_faces,
                "maximumFitResidualWithUncertaintyMetres":hit.maximum_fit,"maximumHeldoutResidualWithUncertaintyMetres":hit.maximum_check}));
        }
    }
    Ok(RegionalFit{faces:retained,receipt:json!({"profile":"sparse-original-observed-rigid-garment-regions/v1",
        "signedScopeDigest":digest("K01-sparse-original-rigid-garment-region-scope/v1",spec,b,c)?,
        "minimumRestAnchorTwiceAreaSquareMetres":area,"maximumObservedFaceRadiusMetres":radius,
        "supported":witnesses,"unresolvedRegions":unresolved,"conflictingOriginalVertices":conflicting,
        "heldoutUsedForJointSelection":false,"unobservedAnatomyInferred":false,"nonRigidExtrapolationQualified":false})})
}
