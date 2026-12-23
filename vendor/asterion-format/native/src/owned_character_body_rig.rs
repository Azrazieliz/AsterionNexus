//! Metric body/rig binding from exact rest surface, independently observed
//! alternate poses and compatible source joint support. No general anatomy,
//! ownership or skin atlas is invented for unsupported vertices or parts.
use super::{count,key,lineage,positive,size};
use super::super::{digest_pin,tuple,Point};
use crate::{native_geometry::{orientation_2d,Bvh},owned_inference::Budget,owned_skin,operative::canonical,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{cmp::Ordering,collections::BTreeSet,sync::atomic::AtomicBool};
type Matrix=[[f64;4];4];
#[path="owned_character_body_rig_multi.rs"]mod multi;
#[path="owned_character_body_marker_pose.rs"]mod marker_pose;
#[path="owned_character_element_skin.rs"]mod element_skin;

pub(super) fn acquire_element_skin(element:&Value,body:&Value,records:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    element_skin::acquire(element,body,records,policy,b,c)
}


pub(super) fn digest(domain:&str,value:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    b.with_live_scope(|b|{
        let (live,encoded)=crate::native_program::canonical_extent(value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(live.checked_mul(2).and_then(|n|n.checked_add(encoded.checked_mul(2)?)).and_then(|n|n.checked_add(1024))
            .ok_or("E_LIMIT: exact body, rig and registered pose content digest")?)?;
        b.charge(encoded.checked_add(1).ok_or("E_LIMIT: actual body rig digest work")?,c)?;
        let bytes=canonical(value)?;
        let mut hash=Sha256::new();hash.update(b"ASTERION/request/v1\0");hash.update(u64::try_from(domain.len())?.to_le_bytes());
        hash.update(domain.as_bytes());hash.update(u64::try_from(bytes.len())?.to_le_bytes());hash.update(bytes);
        Ok(format!("{:x}",hash.finalize()))
    })
}
pub(super) fn body_geometry_digest(body:&Value,b:&mut Budget,c:&AtomicBool)->Result<String>{
    b.with_live_scope(|b|{
        let components=body["components"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual editable assembled body components")?;
        let source_size=crate::native_program::value_bytes(&body["components"],b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(source_size.checked_add(1024).ok_or("E_LIMIT: exact measured editable body geometry digest extent")?)?;
        b.charge(source_size.div_ceil(16)+1,c)?;
        let rational=components.iter().any(|part|!part["sourceAuthority"]["rationalRefinement"].is_null());
        let shape=json!({"frame":body["frame"],"units":body["units"],"components":components.iter().map(|part|{
            let mut value=json!({"id":part["id"],"vertices":part["vertices"],"triangles":part["triangles"]});
            if rational{value["rationalRefinement"]=part["sourceAuthority"]["rationalRefinement"].clone();}
            value
        }).collect::<Vec<_>>()});
        digest(if rational{"K01-measured-body-bind-geometry-and-exact-rational-source/v2"}
            else{"K01-measured-body-bind-geometry/v1"},&shape,b,c)
    })
}
struct Settings{
    excitation:f64,measurement:f64,fit:f64,heldout:f64,width:f64,vertices:usize,samples:usize,pairs:usize,
}
impl Settings {
    fn read(value:&Value)->Result<Self>{
        if value["schema"]!="asterion.character-measured-body-rig-policy/1"{
            return Err("E_SCOPE: exact separately measured and retained Character body rig enrollment".into());
        }
        let s=Self{excitation:positive(&value["minimumJointExcitationMetres"])?,
            measurement:positive(&value["maximumMeasurementErrorMetres"])?,
            fit:positive(&value["maximumFitErrorMetres"])?,heldout:positive(&value["maximumHeldoutErrorMetres"])?,
            width:positive(&value["maximumWeightInferenceInterval"])?,
            vertices:size(&value["maximumBoundVertices"])?,samples:size(&value["maximumMeasuredSamples"])?,
            pairs:size(&value["maximumPoseIntersectionPairs"])?};
        if s.excitation>2.||s.measurement>=s.fit.min(s.heldout)||s.fit>0.1||s.heldout>0.1||s.width>0.5
            ||s.vertices>65536||s.samples>524288||s.pairs>4194304{
            return Err("E_LIMIT: metric body pose, visibility uncertainty and retained geometric admission".into());
        }
        Ok(s)
    }
}
fn source_scope(v:&Value,p:&Value,request:&Value)->bool{
    v["characterForm"]==p["characterForm"]&&v["frame"]==request["frame"]&&v["units"]=="m"
        &&v["bareConfigurationSha256"]==p["bareConfigurationSha256"]&&v["restPoseSha256"]==p["restPoseSha256"]
        &&v["bindingGeometryDigest"]==p["bindingGeometryDigest"]&&v["rigCatalogDigest"]==p["rigCatalogDigest"]
}
fn source_identity<'a>(row:&'a Value,pins:&mut BTreeSet<&'a str>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.reserve(384)?;pins.insert(key(&row["evidenceRoot"])?);pins.insert(key(&row["sourceWork"])?);
    pins.insert(digest_pin(&row["sourceMediaSha256"])?);lineage(row,pins,b,c)
}
fn keys_equal(a:&Value,b:&Value)->bool{
    match (a.as_object(),b.as_object()){(Some(a),Some(b))=>a.len()==b.len()&&a.keys().all(|k|b.contains_key(k)),_=>false}
}
fn transform(matrix:&Matrix,p:Point)->Point{
    std::array::from_fn(|i|matrix[i][3]+(0..3).map(|k|matrix[i][k]*p[k]).sum::<f64>())
}
fn subtract(x:Point,y:Point)->Point{std::array::from_fn(|k|x[k]-y[k])}
fn dot(a:Point,z:Point)->f64{(0..3).map(|k|a[k]*z[k]).sum()}
fn norm(a:Point)->f64{a[0].hypot(a[1]).hypot(a[2])}
struct Observation{point:Point,error:f64}
type Samples=Vec<Option<Observation>>;
#[derive(Clone,Copy)]
struct Pose<'a>{scope:&'a Value,bank:&'a[Matrix],samples:&'a[Option<Observation>],heldout:bool}
struct Acquired{
    ids:Vec<usize>,weights:Vec<f64>,count:usize,weight_enclosure:[f64;2],per_joint_enclosure:Vec<[f64;2]>,
    max_fit:f64,max_check:f64,
}
impl Acquired{
    fn retained_bytes(&self)->Result<u64>{
        [self.ids.capacity().checked_mul(std::mem::size_of::<usize>()),self.weights.capacity().checked_mul(8),
            self.per_joint_enclosure.capacity().checked_mul(16)].into_iter().try_fold(128u64,|total,size|{
                let size=size.ok_or("E_LIMIT: retained measured skin vectors")?;
                total.checked_add(u64::try_from(size)?).ok_or_else(||"E_LIMIT: retained measured skin vectors".into())
            })
    }
    fn deformed(&self,p:Point,bank:&[Matrix])->Point{
        let a=transform(&bank[self.ids[0]],p);if self.count==1{return a;}
        let mut result=a.map(|x|x*self.weights[0]);
        for i in 1..self.count{
            let z=transform(&bank[self.ids[i]],p);
            for k in 0..3{result[k]+=self.weights[i]*z[k];}
        }
        result
    }
}
fn arithmetic_allowance(coordinates:Point,a:&Matrix,z:&Matrix,actual:Point)->f64{
    let magnitude=a.iter().chain(z).fold(1f64,|extent,row|extent.max(
        row[3].abs()+(0..3).map(|k|(row[k]*coordinates[k]).abs()).sum::<f64>()));
    actual.iter().fold(magnitude,|m,v|m.max(v.abs()))*4096.*f64::EPSILON
}
fn outward(x:f64,up:bool)->f64{
    if !x.is_finite(){return x;}
    if x==0.{return if up{f64::from_bits(1)}else{-f64::from_bits(1)};}
    f64::from_bits(if (x>0.)==up{x.to_bits()+1}else{x.to_bits()-1})
}
fn fit_vertex(p:Point,id:usize,support:&Value,poses:&[Pose<'_>],s:&Settings,maximum_influences:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Acquired>>{
    if support.is_null(){return Ok(None);}
    let declared=support.as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact authorized retained joint palette, absent support must remain null")?;
    if declared.len()>maximum_influences||poses.first().is_none_or(|pose|declared.len()>pose.bank.len()){return Ok(None);}
    b.with_live_scope(|b|{
        b.reserve(u64::try_from(declared.len())?.checked_mul(32).ok_or("E_LIMIT: exact authored joint identity vector")?)?;
        let mut palette=Vec::new();palette.try_reserve_exact(declared.len())?;
        for joint in declared{
            b.charge(20+u64::try_from(palette.len())?*8,c)?;
            let joint=count(joint)?;
            if palette.contains(&joint)||poses.iter().any(|pose|joint>=pose.bank.len()){
                return Err("E_EVIDENCE: unambiguous actual native joint palette".into());
            }
            palette.push(joint);
        }
        fit_palette(p,id,&palette,poses,s,b,c)
    })
}
fn fit_palette(p:Point,id:usize,palette:&[usize],poses:&[Pose<'_>],s:&Settings,b:&mut Budget,c:&AtomicBool)->Result<Option<Acquired>>{
    b.with_live_scope(|b|fit_palette_scoped(p,id,palette,poses,s,b,c))
}
fn fit_palette_scoped(p:Point,id:usize,palette:&[usize],poses:&[Pose<'_>],s:&Settings,b:&mut Budget,c:&AtomicBool)->Result<Option<Acquired>>{
    let count_joints=palette.len();
    if count_joints>2{return multi::fit(p,id,palette,poses,s,b,c);}
    let one=palette[0];let two=if count_joints>1{palette[1]}else{one};
    let mut lo=0f64;let mut hi=1f64;let mut numerator=0f64;let mut denominator=0f64;let mut excited=0usize;
    for pose in poses.iter().filter(|v|!v.heldout){
        b.charge(96,c)?;
        let Some(sample)=pose.samples[id].as_ref()else{return Ok(None);};
        let a=transform(&pose.bank[one],p);let z=transform(&pose.bank[two],p);
        let direction=subtract(z,a);let length=norm(direction);
        let bound=arithmetic_allowance(p,&pose.bank[one],&pose.bank[two],sample.point);
        if !length.is_finite()||!bound.is_finite(){return Ok(None);}
        if count_joints==1{continue;}
        let u=subtract(sample.point,a);let d=length*length;let n=dot(u,direction);
        if d.is_finite()&&n.is_finite(){numerator+=n;denominator+=d;}else{return Ok(None);}
        if length>=s.excitation+bound{
            let estimate=n/d;
            // Expand by metrology and conservative finite matrix arithmetic;
            // no positioning or part schedule can use withheld samples here.
            let around=outward((sample.error+bound)/(length-bound),true)+outward(bound*(1.+estimate.abs())/(length-bound),true);
            if !estimate.is_finite()||!around.is_finite(){return Ok(None);}
            lo=lo.max(outward(estimate-around,false));hi=hi.min(outward(estimate+around,true));
            excited+=1;
        }
    }
    let w=if count_joints==1{lo=0.;hi=0.;0.}else{
        if excited<2||!denominator.is_finite()||denominator<=0.||!numerator.is_finite()||lo>hi||outward(hi-lo,true)>s.width{
            return Ok(None);
        }
        (numerator/denominator).clamp(lo,hi)
    };
    let primary=if count_joints==1{[1.;2]}else{[outward(1.-hi,false).max(0.),outward(1.-lo,true).min(1.)]};
    b.reserve(256)?;
    let mut out=Acquired{ids:palette.to_vec(),weights:[1.-w,w][..count_joints].to_vec(),count:count_joints,weight_enclosure:[lo,hi],
        per_joint_enclosure:[primary,[lo,hi]][..count_joints].to_vec(),max_fit:0.,max_check:0.};
    for pose in poses{
        b.charge(128,c)?;
        let Some(sample)=pose.samples[id].as_ref()else{return Ok(None);};
        let predicted=out.deformed(p,pose.bank);
        let error=outward(norm(subtract(sample.point,predicted))+sample.error+
            arithmetic_allowance(p,&pose.bank[one],&pose.bank[two],sample.point),true);
        if !error.is_finite()||error>(if pose.heldout{s.heldout}else{s.fit}){return Ok(None);}
        if pose.heldout{out.max_check=out.max_check.max(error);}else{out.max_fit=out.max_fit.max(error);}
    }
    Ok(Some(out))
}
#[derive(Clone,Copy)]
struct PaletteSearch{choices:usize,subsets:usize,minimum_weight:f64,alternative_iterations:usize}
impl PaletteSearch{
    fn read(policy:&Value)->Result<Option<Self>>{
        let Some(v)=policy.get("jointSupportSearch")else{return Ok(None)};
        if v["schema"]!="asterion.character-observed-joint-palette-search/1"||v.as_object().is_none_or(|m|m.keys().any(|key|
            !matches!(key.as_str(),"schema"|"maximumCandidateJointsPerVertex"|"maximumPalettesPerVertex"|
                "minimumIndependentlySupportedInfluenceWeight"|"maximumAlternativeExclusionIterations"))){
            return Err("E_SCOPE: separately signed measured rig palette search".into());
        }
        let choices=size(&v["maximumCandidateJointsPerVertex"])?;
        let subsets=size(&v["maximumPalettesPerVertex"])?;
        let minimum_weight=positive(&v["minimumIndependentlySupportedInfluenceWeight"])?;
        let alternative_iterations=v.get("maximumAlternativeExclusionIterations").map(size).transpose()?.unwrap_or(0);
        if !(2..=256).contains(&choices)||subsets>262144||minimum_weight>1.||alternative_iterations>128{
            return Err("E_LIMIT: actual candidate joint identities, subsets and support threshold".into());
        }
        Ok(Some(Self{choices,subsets,minimum_weight,alternative_iterations}))
    }

    fn infer(self,p:Point,vertex:usize,authority:&Value,fit:&[Pose<'_>],check:&[Pose<'_>],
        maximum_influences:usize,s:&Settings,b:&mut Budget,c:&AtomicBool)->Result<Option<Acquired>>{
        if authority.as_object().is_none_or(|v|v.len()!=1)||fit.len()<2||check.is_empty(){
            return Err("E_SCOPE: fit-only articulated palette selection and separately withheld source poses".into());
        }
        let original=authority["candidateJoints"].as_array().filter(|v|v.len()>=2&&v.len()<=self.choices)
            .ok_or("E_SCOPE: bounded authorized measured joint candidates for this exact vertex")?;
        b.with_live_scope(|b|{
            b.reserve(u64::try_from(original.len())?.checked_mul(48).and_then(|v|v.checked_add(256))
                .ok_or("E_LIMIT: acquired joint candidate search workspace")?)?;
            let mut choices=Vec::new();choices.try_reserve_exact(original.len())?;
            for entry in original{
                b.charge(64+u64::try_from(choices.len()+fit.len()+check.len())?*8,c)?;
                let joint=count(entry)?;
                if choices.contains(&joint)||fit.iter().chain(check).any(|pose|joint>=pose.bank.len()){
                    return Err("E_BINDING: actual unique joint identity universe for palette induction".into());
                }
                choices.push(joint);
            }
            b.charge(u64::try_from(choices.len())?*u64::from(usize::BITS-choices.len().leading_zeros())*12,c)?;
            choices.sort_unstable();
            let mut tested=0usize;let mut selected=None;let mut indeterminate=false;
            let maximum=maximum_influences.min(choices.len());
            b.reserve(u64::try_from(maximum)?.checked_mul(32).ok_or("E_LIMIT: actual joint combination frontier")?)?;
            let mut indices=Vec::new();indices.try_reserve_exact(maximum)?;
            let mut joint=vec![0;maximum];
            for n in 1..=maximum{
                indices.clear();indices.extend(0..n);
                loop{
                    b.charge(64+u64::try_from(n)?*12,c)?;
                    tested=tested.checked_add(1).filter(|value|*value<=self.subsets)
                        .ok_or("E_LIMIT: complete authorized joint-subset comparison exceeds its source grant")?;
                    for k in 0..n{joint[k]=choices[indices[k]];}
                    let candidate=fit_palette(p,vertex,&joint[..n],fit,s,b,c)?.filter(|candidate|
                        candidate.per_joint_enclosure[..n].iter().all(|range|range[0]>=self.minimum_weight));
                    if let Some(candidate)=candidate{
                        if selected.is_some(){return Ok(None);}
                        b.reserve(candidate.retained_bytes()?)?;
                        selected=Some(candidate);
                    }else if !multi::support_excluded(p,vertex,&joint[..n],fit,self.minimum_weight,s,b,c)?
                        &&!multi::joint_fit_separation(p,vertex,&joint[..n],fit,self.minimum_weight,self.alternative_iterations,s,b,c)?{
                        indeterminate=true;
                    }
                    let Some(pivot)=(0..n).rev().find(|&i|indices[i]<choices.len()-n+i)else{break;};
                    indices[pivot]+=1;
                    for k in pivot+1..n{indices[k]=indices[k-1]+1;}
                }
            }
            let Some(mut selected)=selected.filter(|_|!indeterminate)else{return Ok(None);};
            // A contradiction vetoes this candidate, rather than letting the
            // withheld captures choose a different joint subset.
            if !multi::verify(p,vertex,&mut selected,check,s,b,c)?{return Ok(None);}
            Ok(Some(selected))
        })
    }
}

struct Part{label:String,vertices:Vec<Point>,faces:Vec<[usize;3]>,binding:Vec<Acquired>}
fn read_samples(v:&Value,count_vertices:usize,s:&Settings,remaining:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Samples>{
    let Some(rows)=v.as_array().filter(|r|r.len()==count_vertices)else{return Err("E_EVIDENCE: explicit full body measurement domains with missing positions as null".into());};
    *remaining=remaining.checked_sub(rows.len()).ok_or("E_LIMIT: complete independent body pose measurement count")?;
    b.reserve(u64::try_from(rows.len())?.checked_mul(96).ok_or("E_LIMIT: actual signed body pose samples")?)?;
    rows.iter().map(|value|{
        b.charge(32,c)?;
        if value.is_null(){return Ok(None);}
        let error=positive(&value["maximumPositionErrorMetres"])?;
        if error>s.measurement||value["state"]!="observed-registered-metric"{return Err("E_EVIDENCE: actual calibrated observed pose correspondence".into());}
        Ok(Some(Observation{point:tuple(&value["position"])?,error}))
    }).collect()
}
fn measured_collision(parts:&[Part],pose:&Pose<'_>,s:&Settings,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let total=parts.iter().try_fold(0usize,|sum,part|sum.checked_add(part.faces.len()))
            .ok_or("E_LIMIT: exact heldout body pose geometry")?;
        b.reserve(u64::try_from(total)?.checked_mul(160).ok_or("E_LIMIT: geometric comparison of independently measured alternate body pose")?)?;
        let mut triangles=Vec::new();let mut incidence=Vec::new();let mut offset=0usize;
        for part in parts{
            let mut points=Vec::new();
            b.reserve(u64::try_from(part.vertices.len())?.checked_mul(48).ok_or("E_LIMIT: actual alternative posed native vertices")?)?;
            for (&p,bind) in part.vertices.iter().zip(&part.binding){
                b.charge(96+u64::try_from(bind.count)?*96,c)?;points.push(bind.deformed(p,pose.bank));
            }
            for &tri in &part.faces{
                b.charge(32,c)?;
                let triangle=tri.map(|v|points[v]);let mut valid=false;
                for k in 0..3{
                    if orientation_2d(triangle.map(|p|[p[(k+1)%3],p[(k+2)%3]]),b,c)?!=Ordering::Equal{valid=true;break;}
                }
                if !valid{
                    return Ok(json!({"registeredPoseSha256":pose.scope["registeredPoseSha256"],"component":part.label,
                        "state":"actual-heldout-emitted-degenerate-body-face","nonintersecting":false,"heldoutUsedForFitting":false}));
                }
                triangles.push(triangle);incidence.push(tri.map(|v|v+offset));
            }
            offset=offset.checked_add(part.vertices.len()).ok_or("E_LIMIT: distinct actual posed component topology")?;
        }
        let tree=Bvh::build(total,4,|i|Ok(triangles[i]),b,c)?;
        let (tested,found)=tree.surface_intersections(&incidence,s.pairs,1,b,c)?;
        Ok(json!({"registeredPoseSha256":pose.scope["registeredPoseSha256"],"actualTrianglePairsChecked":tested,
            "nonintersecting":found.is_empty(),"firstConflict":found.first(),"heldoutUsedForFitting":false}))
    })
}

fn only_translation(first:&Value,last:&Value,a:&[Matrix],z:&[Matrix],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let first=first["joints"].as_array().filter(|v|v.len()==a.len()).ok_or("E_BINDING: first exact source pose joints")?;
    let last=last["joints"].as_array().filter(|v|v.len()==z.len()).ok_or("E_BINDING: terminal exact source pose joints")?;
    if a.len()!=z.len(){return Err("E_BINDING: same retained pose transform scope".into());}
    for (((one,two),a),z) in first.iter().zip(last).zip(a).zip(z){
        b.charge(128,c)?;
        if one["id"]!=two["id"]||one["rotation"]!=two["rotation"]||one["scale"]!=two["scale"]||
            !one["rotation"].is_array()||!one["scale"].is_array()||!one["translation"].is_array()||!two["translation"].is_array()
            ||(0..3).any(|i|a[i][..3]!=z[i][..3])||a[3]!=z[3]{
            return Ok(false);
        }
    }
    Ok(true)
}
fn independently_sweep(parts:&[Part],records:&[Value],bank:&[Vec<Matrix>],rig:&Value,policy:&Value,s:&Settings,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let translation=policy.get("continuousHeldoutTranslation");
    let articulated=policy.get("continuousHeldoutTRS");
    if translation.is_some()&&articulated.is_some(){return Err("E_SCOPE: one independently enrolled body path law".into());}
    let Some(scope)=translation.or(articulated)else{return Ok(Value::Null);};
    let trs=articulated.is_some();
    let schema=if trs{"asterion.character-retained-heldout-directed-trs-spans/1"}else{"asterion.character-retained-heldout-translation-spans/1"};
    if scope["schema"]!=schema||scope.as_object().is_none_or(|v|v.len()!=if trs{5}else{4}){
        return Err("E_SCOPE: actual signed heldout translation envelope".into());
    }
    let cells=size(&scope["maximumPairTemporalCells"])?;let depth=size(&scope["maximumDepth"])?;
    let limits=if trs{
        let max=size(&scope["maximumIntervalCells"])?;
        if max>65536{return Err("E_LIMIT: actual directed K01 interval-cell count".into());}
        json!({"maximumIntervalCells":max,"maximumPairIntervalCells":cells,"maximumSubdivisionDepth":depth,
            "maximumSweptPairs":s.pairs.min(size(&policy["skinPolicy"]["maximumPairChecks"])?)})
    }else{Value::Null};
    if cells>4096||depth>24||records.len()!=bank.len(){return Err("E_LIMIT: bounded native measured body sweep".into());}
    let spans=scope["spans"].as_array().filter(|v|!v.is_empty()&&v.len()<=records.len().saturating_mul(records.len().saturating_sub(1)))
        .ok_or("E_SCOPE: unique actual selected spans between the same heldout source domain")?;
    let locate=|name:&Value|->Result<usize>{
        let id=key(name)?;
        records.iter().position(|row|row["partition"]=="heldout"&&row["evidenceRoot"]==id)
            .ok_or_else(||"E_SCOPE: continuous geometry must start and finish on independently enrolled heldout poses".into())
    };
    let mut by_span=Vec::new();let mut used=BTreeSet::new();
    for law in spans{
        b.charge(256,c)?;b.reserve(192)?;
        let first=locate(&law["firstEvidenceRoot"])?;let last=locate(&law["lastEvidenceRoot"])?;
        if first==last||!used.insert((first,last))||law.as_object().is_none_or(|v|v.len()!=2){
            return Err("E_BINDING: exact distinct heldout affine span endpoints".into());
        }
        if !trs&&!only_translation(&records[first],&records[last],&bank[first],&bank[last],b,c)?{
            return Ok(json!({"state":"unresolved","reason":"heldout-endpoints-change-nontranslation-rig-state",
                "first":records[first]["registeredPoseSha256"],"last":records[last]["registeredPoseSha256"]}));
        }
        let span=b.with_live_scope(|b|->Result<Value>{
            let (vertices,faces)=parts.iter().try_fold((0usize,0usize),|(n,f),part|Some((n.checked_add(part.vertices.len())?,f.checked_add(part.faces.len())?)))
                .ok_or("E_LIMIT: actual retained whole-body boundary incidence")?;
            let extent=u64::try_from(vertices)?.checked_mul(64).and_then(|n|n.checked_add(u64::try_from(faces).ok()?.checked_mul(40)?))
                .ok_or("E_LIMIT: admitted heldout whole-body affine endpoint storage")?;
            b.reserve(extent)?;
            let mut a=Vec::with_capacity(vertices);let mut z=Vec::with_capacity(vertices);let mut incidence=Vec::with_capacity(faces);
            let mut rest=Vec::new();let mut indices=Vec::new();let mut weights=Vec::new();
            if trs{
                b.reserve(u64::try_from(vertices)?.checked_mul(416).ok_or("E_LIMIT: actual retained directed body skin inputs")?)?;
                rest.try_reserve_exact(vertices)?;indices.try_reserve_exact(vertices)?;weights.try_reserve_exact(vertices)?;
            }
            for part in parts{
                let offset=a.len();
                for (&p,bind) in part.vertices.iter().zip(&part.binding){
                    b.charge(192+u64::try_from(bind.count)?*192,c)?;a.push(bind.deformed(p,&bank[first]));z.push(bind.deformed(p,&bank[last]));
                    if trs{b.reserve(u64::try_from(bind.count)?*128)?;rest.push(p);indices.push(json!(&bind.ids[..bind.count]));weights.push(json!(&bind.weights[..bind.count]));}
                }
                for face in &part.faces{b.charge(24,c)?;incidence.push(face.map(|i|offset+i));}
            }
            let swept=if trs{
                match owned_skin::observe_retained_body_trs(rig,&records[first],&records[last],&rest,&a,&z,&indices,&weights,&incidence,
                    &limits,&policy["skinPolicy"],b,c){
                    Ok(value)=>value,
                    Err(error) if error.to_string().starts_with("E_UNIDENTIFIED:")=>json!({"state":"unresolved","reason":error.to_string()}),
                    Err(error)=>return Err(error),
                }
            }else{crate::owned_mechanics::verify_reopened_affine_shell(&a,&z,&incidence,s.pairs,cells,depth,b,c)?};
            let proved=if trs{swept["state"]=="independently-checked-directed-retained-trs-surface"&&
                swept["completeSweptShellWithoutAdditionalIntersection"]==true}else{swept["state"]=="proved"&&swept["coverageComplete"]==true};
            let mut span=json!({"first":records[first]["registeredPoseSha256"],"last":records[last]["registeredPoseSha256"],
                "firstOriginal":records[first]["sourceMediaSha256"],"lastOriginal":records[last]["sourceMediaSha256"],
                "parameter":[0,1],"law":if trs{"directed local shortest arcs and positive affine translation and scale"}
                    else{"owned linear local translations with fixed actual rotations and scales"},
                "state":if proved{"proved-indexed-body-surface"}else{"unresolved"}});
            span["actualBoundaryProof"]=swept;
            Ok(span)
        })?;
        let retained=crate::native_program::value_bytes(&span,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(retained)?;
        if span["state"]!="proved-indexed-body-surface"{return Ok(json!({"state":"unresolved","actualConflict":span}));}
        by_span.push(span);
    }
    let mut result=json!({"state":"proved","scope":"retained bound body surface only; no inferred intermediate capture or solid occupancy"});
    result["spans"]=Value::Array(by_span);
    Ok(result)
}

pub(super) fn bind_composed<'a>(composition:&Value,request:&'a Value,policy:&Value,membership:&Value,
    occupied:&BTreeSet<&'a str>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let stitched=request["useExactSeamJoinedBodyForRig"]==true;
    if policy.get("measuredAttachmentRegion").is_some(){
        if stitched{return Err("E_SCOPE: choose independently enrolled local attachment or exact-seam body rig, never both".into());}
        let local=b.with_live_scope(|b|->Result<Value>{
            let body=super::attachment::selected_body(composition,policy,membership,b,c)?;
            if body.is_null(){
                return Ok(json!({"state":"unresolved-no-exact-selected-character-body-attachment-for-rig","nativeRiggedBody":null,
                    "bodySurface":"local-measured-attachment","unstitchedFallbackAutomaticallySubstituted":false,"canonicalMutation":false}));
            }
            let mut bound=bind(&body,request,policy,membership,occupied,b,c)?;
            b.reserve(512)?;
            bound["bodySurface"]=json!("local-measured-attachment");
            bound["unstitchedFallbackAutomaticallySubstituted"]=json!(false);
            Ok(bound)
        })?;
        b.reserve(crate::native_program::value_bytes(&local,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        return Ok(local);
    }
    let surface=if stitched{&composition["exactSeamJoinedBody"]["nativeBody"]}else{&composition["nativeBody"]};
    if stitched&&(composition["exactSeamJoinedBody"]["state"]!="independently-checked-exact-from-measured-body-seams"||surface.is_null()){
        b.reserve(1024)?;
        return Ok(json!({"state":"unresolved-no-independently-verified-exact-seam-for-rig","bodySurface":"exact-measured-seam",
            "unstitchedFallbackAutomaticallySubstituted":false,"canonicalMutation":false}));
    }
    let mut binding=bind(surface,request,policy,membership,occupied,b,c)?;
    b.reserve(256)?;
    binding["bodySurface"]=json!(if stitched{"exact-measured-seam"}else{"unstitched-independently-observed"});
    Ok(binding)
}

pub(super) fn bind(body:&Value,request:&Value,policy:&Value,membership:&Value,occupied:&BTreeSet<&str>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let result=b.with_live_scope(|b|->Result<Value>{
        let s=Settings::read(policy)?;
        let search=PaletteSearch::read(policy)?;
        if policy["restPoseSha256"]!=membership["registeredPoseSha256"]||policy["characterForm"]!=membership["characterForm"]
            ||policy["bareConfigurationSha256"]!=membership["bareConfigurationSha256"]{
            return Err("E_SCOPE: captured static body must be the exact same configured Character in its signed rig rest pose".into());
        }
        if body.is_null(){return Ok(json!({"state":"unresolved-no-independently-assembled-body","nativeRiggedBody":null,"canonicalMutation":false}));}
        let bundle=&request["bodyRigBinding"];let rig=&bundle["rig"];
        if !source_scope(rig,policy,request)||rig["schema"]!="asterion.character-measured-rest-body-rig/1"
            ||rig["bindRole"]!="measured-rig-rest"||rig["evidenceRoot"]!=policy["rig"]["evidenceRoot"]
            ||rig["sourceMediaSha256"]!=policy["rig"]["sourceMediaSha256"]{
            return Err("E_SCOPE: exact authorized Character same-form rest rig and compatible local pose evidence".into());
        }
        let components=body["components"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual editable assembled body components")?;
        let source_size=crate::native_program::value_bytes(&body["components"],b.max_bytes.saturating_sub(b.live_bytes),0)?;
        let catalog_bytes=["joints","inverse_bind_matrices"].iter().try_fold(0u64,|sum,key|->Result<u64>{
            let measured=crate::native_program::value_bytes(&rig[*key],b.max_bytes.saturating_sub(b.live_bytes),0)?;
            sum.checked_add(measured).ok_or_else(||"E_LIMIT: exact authorized rig catalog extent".into())
        })?;
        b.reserve(source_size.checked_add(catalog_bytes).and_then(|v|v.checked_mul(4))
            .ok_or("E_LIMIT: actual native body binding incidence hash representation")?)?;
        let exact_rig=json!({"joints":rig["joints"],"inverse_bind_matrices":rig["inverse_bind_matrices"],"matrixConvention":rig["matrixConvention"]});
        if body_geometry_digest(body,b,c)?!=digest_pin(&policy["bindingGeometryDigest"])?
            ||digest("K01-measured-body-rig-catalog/v1",&exact_rig,b,c)?!=digest_pin(&policy["rigCatalogDigest"])?{
            return Err("E_EVIDENCE: signed measured poses must bind actual stable editable body geometry and retained rig bytes".into());
        }
        let records=bundle["poses"].as_array().filter(|v|(3..=16).contains(&v.len())).ok_or("E_EVIDENCE: signed independently observed native body pose bank")?;
        if policy["posePins"].as_object().is_none_or(|v|v.len()!=records.len()){
            return Err("E_EVIDENCE: no omitted or substituted pose records in the admitted independent bank".into());
        }
        let mut seen=BTreeSet::new();source_identity(rig,&mut seen,b,c)?;
        if seen.iter().any(|pin|occupied.contains(pin)){
            return Err("E_EVIDENCE: measured rest rig must remain independent of the geometry reconstruction originals".into());
        }
        let mut poses_seen=BTreeSet::new();
        let mut countfit=0usize;let mut countheld=0usize;
        for pose in records{
            let root=key(&pose["evidenceRoot"])?;let pin=&policy["posePins"][root];
            let angle=digest_pin(&pose["registeredPoseSha256"])?;
            let captured_markers=pose["schema"]==marker_pose::schema();
            if (!captured_markers&&pose["schema"]!="asterion.character-measured-alternate-body-pose/1")||!source_scope(pose,policy,request)
                ||pose["partition"]!=pin["role"]||pose["sourceMediaSha256"]!=pin["sourceMediaSha256"]
                ||pose["registeredPoseSha256"]!=pin["registeredPoseSha256"]||pose["registeredPoseSha256"]==policy["restPoseSha256"]
                ||!captured_markers&&digest("K01-measured-body-alternate-local-pose/v1",&pose["joints"],b,c)?!=angle||!poses_seen.insert(angle)
                ||pose["epistemic"]!="measured-metric-native-correspondence"||!keys_equal(&rig["jointSupport"],&pose["measurements"]){
                return Err("E_EVIDENCE: actual exact independent measured body pose and complete registered joint domain".into());
            }
            let mut pins=BTreeSet::new();source_identity(pose,&mut pins,b,c)?;
            if pins.iter().any(|key|seen.contains(key)||occupied.contains(key)){
                return Err("E_EVIDENCE: measured fit and heldout body rig sources must be independent of each other and the reconstruction originals".into());
            }
            seen.extend(pins);
            match pose["partition"].as_str(){Some("fit")=>countfit+=1,Some("heldout")=>countheld+=1,
                _=>return Err("E_EVIDENCE: exact calibrated measured pose partition".into())}
        }
        if countfit<2||countheld<1{return Err("E_EVIDENCE: observed alternate fit and independently withheld pose measurements".into());}
        // Original joint marker subset and original surface measurements are
        // independently authorized. Resolve local pose input only once, then
        // reuse the same actual controls for fit, independent residuals and skin.
        let seen_bytes=seen.iter().chain(occupied).try_fold(0u64,|sum,id|sum.checked_add(id.len()as u64+128).ok_or("E_LIMIT: actual independent articulated source index"))?;
        b.reserve(seen_bytes)?;
        let mut source_pins=seen.iter().map(|id|(*id).to_owned()).collect::<BTreeSet<_>>();
        let resolved=if records.iter().any(|value|value["schema"]==marker_pose::schema()){
            let mut exclusion=source_pins.clone();exclusion.extend(occupied.iter().map(|id|(*id).to_owned()));
            b.reserve(seen_bytes)?;
            let mut actual=Vec::new();
            for record in records{
                let size=crate::native_program::value_bytes(record,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.reserve(size.checked_mul(2).and_then(|v|v.checked_add(1024)).ok_or("E_LIMIT: native observed body pose staging")?)?;
                let mut value=record.clone();
                if value["schema"]==marker_pose::schema(){
                    let recovered=marker_pose::recover(rig,record,policy,&mut exclusion,b,c)?;
                    value["joints"]=recovered["joints"].clone();value["jointMarkerRecovery"]=recovered;
                }
                actual.push(value);
            }
            source_pins.extend(exclusion.into_iter().filter(|id|!occupied.contains(id.as_str())));
            Some(actual)
        }else{None};
        let records=resolved.as_deref().unwrap_or(records);
        let bank=owned_skin::retained_skin_transform_bank(rig,records,&policy["skinPolicy"],b,c)?;
        for (i,current) in bank.iter().enumerate(){for earlier in &bank[..i]{
            b.charge(u64::try_from(current.len())?.checked_mul(16).ok_or("E_LIMIT: actual distinct measured rig pose check")?,c)?;
            if current==earlier{return Err("E_EVIDENCE: re-labeled identical operative rig pose is not an independent alternate state".into());}
        }}
        let support=rig["jointSupport"].as_object().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual scoped native body component support")?;
        for component in support.keys(){
            b.charge(u64::try_from(components.len())?,c)?;
            if !components.iter().any(|v|v["id"].as_str()==Some(component.as_str())){
                return Err("E_SCOPE: measured rig support addresses a nonexistent independently assembled body component".into());
            }
        }
        let mut sources=Vec::new();let mut receipts=Vec::new();let mut extent=s.vertices;let mut measurements=s.samples;
        let maximum_influences=size(&policy["skinPolicy"]["maximumInfluences"])?;
        for part in components{
            let name=key(&part["id"])?;
            let Some(support)=rig["jointSupport"].get(name)else{
                b.reserve(512)?;receipts.push(json!({"component":name,"state":"unresolved-no-owned-joint-support"}));continue;};
            let vertices=part["vertices"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: actual named body component vertex witness")?;
            extent=extent.checked_sub(vertices.len()).ok_or("E_LIMIT: complete registered body component vertex admission")?;
            let supports=support.as_array().filter(|r|r.len()==vertices.len());
            let whole_component=if supports.is_none(){
                let search=search.ok_or("E_SCOPE: a component-wide joint universe requires separately enrolled induction")?;
                let mode=support.as_object().filter(|m|m.len()==1).ok_or("E_INTEGRITY: exact native source rig support and independently assembled vertex incidence")?;
                if mode.get("allCatalogJoints")==Some(&Value::Bool(true)){
                    let joints=bank.first().map_or(0,Vec::len);
                    if joints<2||joints>search.choices{return Err("E_LIMIT: actual complete component joint catalogue exceeds the signed search grant".into());}
                    Some(joints)
                }else if mode.contains_key("candidateJoints"){None}
                else{return Err("E_BINDING: authorized component joint universe must identify candidate joints or the exact complete catalogue".into());}
            }else{None};
            let (candidate,report)=b.with_live_scope(|b|->Result<(Option<Part>,Value)>{
                b.reserve(u64::try_from(vertices.len())?.checked_mul(256).ok_or("E_LIMIT: bound body supports and true candidate weights")?)?;
                let catalog_support=if let Some(joints)=whole_component{
                    b.reserve(u64::try_from(joints)?.checked_mul(64).and_then(|v|v.checked_add(512))
                        .ok_or("E_LIMIT: exact shared native joint catalogue candidate buffer")?)?;
                    b.charge(u64::try_from(joints)?*48,c)?;
                    Some(json!({"candidateJoints":(0..joints).collect::<Vec<_>>()}))
                }else{None};
                let positions=vertices.iter().map(|v|{b.charge(32,c)?;tuple::<3>(v)}).collect::<Result<Vec<_>>>()?;
                let samples=records.iter().map(|v|read_samples(&v["measurements"][name],vertices.len(),&s,&mut measurements,b,c)).collect::<Result<Vec<_>>>()?;
                let poses=samples.iter().enumerate().map(|(i,v)|Pose{scope:&records[i],bank:&bank[i],samples:v,
                    heldout:records[i]["partition"]=="heldout"}).collect::<Vec<_>>();
                let mut binding=Vec::new();let mut lost=Vec::new();let mut learned_palettes=0usize;
                let (fits,checks):(Vec<_>,Vec<_>)=if search.is_some(){
                    b.reserve(u64::try_from(poses.len())?.checked_mul(160).ok_or("E_LIMIT: separate measured body fit and holdout pose views")?)?;
                    poses.iter().copied().partition(|pose|!pose.heldout)
                }else{(Vec::new(),Vec::new())};
                for (i,&point) in positions.iter().enumerate(){
                    let authority=supports.map(|rows|&rows[i]).or(catalog_support.as_ref()).unwrap_or(support);
                    let automatic=authority.is_object();
                    let weight=if automatic{
                        search.ok_or("E_SCOPE: authored candidate joints need separately signed palette induction")?
                            .infer(point,i,authority,&fits,&checks,maximum_influences,&s,b,c)?
                    }else{fit_vertex(point,i,authority,&poses,&s,maximum_influences,b,c)?};
                    if let Some(weight)=weight{b.reserve(weight.retained_bytes()?)?;binding.push(weight);if automatic{learned_palettes+=1;}}
                    else{lost.push(i);}
                }
                if !lost.is_empty(){
                    b.reserve(u64::try_from(lost.len())?.checked_mul(64).ok_or("E_LIMIT: unresolved measured native body vertex indices")?)?;
                    return Ok((None,json!({"component":name,"state":"unresolved-not-every-vertex-independently-measured","unresolvedVertices":lost})));
                }
                let faces=part["triangles"].as_array().ok_or("E_INTEGRITY: actual immutable body triangle incidence")?;
                b.reserve(u64::try_from(faces.len())?.checked_mul(64).ok_or("E_LIMIT: actual measured rig source topology")?)?;
                let faces=faces.iter().map(|v|{
                    b.charge(32,c)?;let tri=v.as_array().filter(|v|v.len()==3).ok_or("E_INTEGRITY: actual body triangles")?;
                    let row=[count(&tri[0])?,count(&tri[1])?,count(&tri[2])?];
                    if row.iter().any(|i|*i>=positions.len()){return Err("E_INTEGRITY: native body pose source vertex extent".into());}
                    Ok(row)
                }).collect::<Result<Vec<_>>>()?;
                let report=json!({"component":name,"state":"actual-complete-measured-weight-candidate",
                    "fitInducedUniquePalettes":learned_palettes,
                    "sharedSourceJointUniverse":supports.is_none(),"completePinnedRigCatalogAdmitted":whole_component.is_some(),
                    "maxFitPositionErrorWithUncertaintyMetres":binding.iter().fold(0f64,|m,row|m.max(row.max_fit)),
                    "maxHeldoutPositionErrorWithUncertaintyMetres":binding.iter().fold(0f64,|m,row|m.max(row.max_check))});
                Ok((Some(Part{label:name.into(),vertices:positions,faces,binding}),report))
            })?;
            let bytes=crate::native_program::value_bytes(&report,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(bytes.checked_add(256).ok_or("E_LIMIT: actual native body rig candidate observation")?)?;
            receipts.push(report);
            if let Some(part)=candidate{
                for weight in &part.binding{b.reserve(weight.retained_bytes()?)?;}
                b.reserve(u64::try_from(part.vertices.capacity())?.checked_mul(24)
                    .and_then(|v|v.checked_add(u64::try_from(part.binding.capacity()).ok()?.checked_mul(u64::try_from(std::mem::size_of::<Acquired>()).ok()?)?))
                    .and_then(|v|v.checked_add(u64::try_from(part.faces.capacity()).ok()?.checked_mul(24)?))
                    .and_then(|v|v.checked_add(512)).ok_or("E_LIMIT: actual retained measured rig parts")?)?;
                sources.push(part);
            }
        }
        if sources.is_empty(){
            return Ok(json!({"state":"unresolved-no-complete-measured-body-rig-components","nativeRiggedBody":null,
                "components":receipts,"preservedUnboundBody":true,"canonicalMutation":false}));
        }
        let mut observations=Vec::new();
        for (i,pose) in records.iter().enumerate().filter(|(_,r)|r["partition"]=="heldout"){
            let checked=measured_collision(&sources,&Pose{scope:pose,bank:&bank[i],samples:&[],heldout:true},&s,b,c)?;
            if checked["nonintersecting"]!=true{
                return Ok(json!({"state":"unresolved-heldout-independent-body-pose-surface-conflict","nativeRiggedBody":null,
                    "actualHeldoutConflict":checked,"preservedUnboundBody":true,"canonicalMutation":false}));
            }
            b.reserve(1024)?;observations.push(checked);
        }
        let swept=independently_sweep(&sources,records,&bank,rig,policy,&s,b,c)?;
        if !swept.is_null()&&swept["state"]!="proved"{
            return Ok(json!({"state":"unresolved-heldout-directed-body-sweep","nativeRiggedBody":null,
                "actualHeldoutSweep":swept,"preservedUnboundBody":true,"canonicalMutation":false}));
        }
        let mut output_parts=Vec::new();
        let mut requirements=Vec::new();
        let mut uncertainties=Vec::new();
        for part in &sources{
            for row in &part.binding{b.reserve(u64::try_from(row.count)?.checked_mul(512).ok_or("E_LIMIT: persistent complete measured influence wire extent")?)?;}
            b.reserve(u64::try_from(part.vertices.len())?.checked_mul(1152).and_then(|n|n.checked_add(u64::try_from(part.faces.len()).ok()?.checked_mul(288)?))
                .ok_or("E_LIMIT: retained measured body skin incidence and numerical support")?)?;
            let ids=part.binding.iter().map(|row|&row.ids[..row.count]).collect::<Vec<_>>();
            let weights=part.binding.iter().map(|row|&row.weights[..row.count]).collect::<Vec<_>>();
            output_parts.push(json!({"id":part.label,"vertices":part.vertices,"triangles":part.faces,"joint_indices":ids,"weights":weights}));
            requirements.push(json!({"component":part.label,"mode":"articulated"}));
            uncertainties.push(json!({"component":part.label,"fittedWeightIntervals":part.binding.iter().map(|row|row.weight_enclosure).collect::<Vec<_>>(),
                "perJointIntervals":part.binding.iter().map(|row|json!({"jointIndices":&row.ids[..row.count],
                    "weightBounds":&row.per_joint_enclosure[..row.count]})).collect::<Vec<_>>()}));
        }
        let rigged=json!({"frame":request["frame"],"units":"m","space":"rig-bind-world","matrixConvention":"row-major","materials":[],
            "characterForm":membership["characterForm"],"restPoseSha256":policy["restPoseSha256"],"bindingGeometryDigest":policy["bindingGeometryDigest"],
            "joints":rig["joints"],"inverse_bind_matrices":rig["inverse_bind_matrices"],"components":output_parts});
        let heldout=records.iter().filter(|r|r["partition"]=="heldout").map(|r|json!({"id":r["registeredPoseSha256"],
            "partition":"heldout","independent":true,"evidence":[r["evidenceRoot"]],"joints":r["joints"]})).collect::<Vec<_>>();
        let normal_verification=match owned_skin::execute(&rigged,&json!({"components":requirements,"jointAnchors":[],"poses":heldout}),
            &policy["skinPolicy"],false,b,c){
            Ok(result)=>result,
            Err(error)=>{
                b.charge(0,c)?;
                let text=error.to_string();
                if text.starts_with("E_UNACCEPTED:")||text.starts_with("E_TOPOLOGY:"){
                    return Ok(json!({"state":"unresolved-ordinary-native-skin-deformation-check","nativeRiggedBody":null,
                        "failure":text,"actualHeldoutSurfaceObservations":observations,"preservedUnboundBody":true,"canonicalMutation":false}));
                }
                return Err(error);
            }
        };
        let mut output=json!({"state":"exact-body-rig-bound-to-independently-measured-alternate-poses",
             "characterForm":membership["characterForm"],"frame":request["frame"],"restPoseSha256":policy["restPoseSha256"],
            "bareConfigurationSha256":membership["bareConfigurationSha256"],
            "bindingGeometryDigest":policy["bindingGeometryDigest"],"actualRigCatalogDigest":policy["rigCatalogDigest"],
            "sourceRigCapturePins":source_pins,
            "bodyComponentReceipts":receipts,"actualHeldoutSurfaceObservations":observations,"actualWeightInferenceIntervals":uncertainties,
            "bindingProfile":if sources.iter().any(|part|part.binding.iter().any(|row|row.count>2)){
                "bounded independently conditioned multi-joint blend from measured original fit and withheld pose; exact retained rig"
            }else{"bounded-measured-one-or-two-joint-linear-blend; exact named retained rig, not new anatomy"},
            "heldoutUsedForFitting":false,"preservedUnboundBody":true,"empiricalRenderOrAnatomicalAcceptance":false,
            "rigAltered":false,"canonicalMutation":false});
        if !swept.is_null(){
            let key=if policy.get("continuousHeldoutTRS").is_some(){"actualHeldoutTRSSweep"}else{"actualHeldoutTranslationSweep"};
            output[key]=swept;
        }
        let mut library=Vec::new();
        for record in records{
            let proof=&record["jointMarkerRecovery"];
            let limit=b.max_bytes.saturating_sub(b.live_bytes);
            let bytes=crate::native_program::value_bytes(&record["joints"],limit,0)?.checked_add(crate::native_program::value_bytes(proof,limit,0)?)
                .and_then(|n|n.checked_mul(2)).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: portable measured pose controls/provenance")?;
            b.reserve(bytes)?;
            library.push(json!({"id":record["registeredPoseSha256"],"partition":record["partition"],
                "joints":record["joints"],"controlDigest":digest("K01-measured-body-alternate-local-pose/v1",&record["joints"],b,c)?,
                "evidenceRoot":record["evidenceRoot"],"sourceMediaSha256":record["sourceMediaSha256"],
                "sourceWork":record["sourceWork"],"captureLineage":record["captureLineage"],
                "nativeJointMarkerObservations":proof["actualJointMarkerObservations"],
                "directlyConsumableByOwnedRig":true,"inverseBindUnchanged":true,"receiverTrainingRequired":false}));
        }
        output["measuredPoseLibrary"]=Value::Array(library);
        output["nativeRiggedBody"]=rigged;output["ordinaryNativeSkinVerification"]=normal_verification["witness"].clone();Ok(output)
    })?;
    let retained=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retained)?;Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    fn digest_fixture(domain:&str,value:&Value)->String{
        digest(domain,value,&mut Budget::new(1<<24,1<<24),&AtomicBool::new(false)).unwrap()
    }
    fn fixtures(mismatch:bool,unobserved:bool)->(Value,Value,Value,Value){
        let xyz=[[0.,0.,1.],[1.,0.,1.],[0.,1.,1.]];
        let weights=[0.2,0.6,0.4];
        let body=json!({"frame":"registered-world","units":"m","components":[{"id":"measured-part",
            "vertices":xyz,"triangles":[[0,1,2]]}]});
        let geometry=digest_fixture("K01-measured-body-bind-geometry/v1",&body);
        let joint=|name:&str,d:[f64;3]|json!({"id":name,"parent":null,"translation":d,"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]});
        let rest=[joint("protected-root",[0.;3]),joint("protected-local",[0.;3])];
        let identity=[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.],[0.,0.,0.,1.]];
        let exact=json!({"joints":rest,"inverse_bind_matrices":[identity,identity],"matrixConvention":"row-major"});
        let catalog=digest_fixture("K01-measured-body-rig-catalog/v1",&exact);
        let pose0="a".repeat(64);let configuration="c".repeat(64);
        let scope=||json!({"characterForm":"observed-form","frame":"registered-world","units":"m",
            "bareConfigurationSha256":configuration,"restPoseSha256":pose0,"bindingGeometryDigest":geometry,"rigCatalogDigest":catalog});
        let mut rig=scope();
        rig["schema"]=json!("asterion.character-measured-rest-body-rig/1");rig["bindRole"]=json!("measured-rig-rest");
        rig["evidenceRoot"]=json!("rig-catalog-root");rig["sourceWork"]=json!("signed-rig-source");
        rig["captureLineage"]=json!(["rig-catalog-source"]);rig["sourceMediaSha256"]=json!("d".repeat(64));
        rig["joints"]=exact["joints"].clone();rig["inverse_bind_matrices"]=exact["inverse_bind_matrices"].clone();
        rig["matrixConvention"]=json!("row-major");rig["jointSupport"]=json!({"measured-part":[[0,1],[0,1],[0,1]]});
        let mut poses=Vec::new();let mut pins=serde_json::Map::new();
        for (i,d) in [[0.4,0.,0.],[0.,0.4,0.],[0.,0.,0.25]].into_iter().enumerate(){
            let role=if i<2{"fit"}else{"heldout"};
            let mut observed=scope();let name=format!("actual-measured-pose-{i}");
            observed["schema"]=json!("asterion.character-measured-alternate-body-pose/1");
            observed["evidenceRoot"]=json!(name);
            observed["sourceWork"]=json!(format!("source-independent-work-{i}"));
            observed["captureLineage"]=json!([format!("signed-independent-capture-{i}")]);
            observed["sourceMediaSha256"]=json!(['e','f','b'][i].to_string().repeat(64));
            observed["partition"]=json!(role);observed["epistemic"]=json!("measured-metric-native-correspondence");
            observed["joints"]=json!([joint("protected-root",[0.;3]),joint("protected-local",d)]);
            observed["registeredPoseSha256"]=json!(digest_fixture("K01-measured-body-alternate-local-pose/v1",&observed["joints"]));
            observed["measurements"]=json!({"measured-part":xyz.into_iter().zip(weights).enumerate().map(|(vertex,(base,w))|{
                if unobserved&&i==2&&vertex==1{return Value::Null;}
                let mut p:Point=std::array::from_fn(|k|base[k]+d[k]*w);
                if mismatch&&i==2&&vertex==1{p[2]+=0.1;}
                json!({"state":"observed-registered-metric","position":p,"maximumPositionErrorMetres":0.00001})
            }).collect::<Vec<_>>()});
            pins.insert(name,json!({"role":role,"sourceMediaSha256":observed["sourceMediaSha256"],
                "registeredPoseSha256":observed["registeredPoseSha256"]}));
            poses.push(observed);
        }
        let skin=json!({"maximumVertices":16,"maximumFaces":32,"maximumJoints":2,"maximumInfluences":2,
            "maximumComponents":4,"maximumPoses":3,"maximumIterations":64,"maximumPairChecks":128,"maximumPolarIterations":32,
            "minimumEdgeLength":0.0001,"minimumDoubleArea":0.0001,"minimumScale":0.1,"maximumScale":2.,
            "weightTolerance":1e-8,"quaternionTolerance":1e-8,"matrixTolerance":1e-8,"inverseTolerance":1e-12,
            "polarTolerance":1e-10,"solverTolerance":1e-10,"minimumEdgeRatio":0.8,"maximumEdgeRatio":1.2,
            "minimumAreaRatio":0.8,"maximumAreaRatio":1.2,"maximumDualLinearDifference":0.0001});
        let policy=json!({"schema":"asterion.character-measured-body-rig-policy/1","restPoseSha256":pose0,
            "characterForm":"observed-form","bareConfigurationSha256":configuration,
            "rig":{"evidenceRoot":"rig-catalog-root","sourceMediaSha256":"d".repeat(64)},"posePins":pins,"skinPolicy":skin,
            "bindingGeometryDigest":geometry,"rigCatalogDigest":catalog,"maximumBoundVertices":32,"maximumMeasuredSamples":100,
            "maximumPoseIntersectionPairs":128,"minimumJointExcitationMetres":0.1,"maximumMeasurementErrorMetres":0.00002,
            "maximumFitErrorMetres":0.001,"maximumHeldoutErrorMetres":0.001,"maximumWeightInferenceInterval":0.001});
        let request=json!({"frame":"registered-world","bodyRigBinding":{"rig":rig,"poses":poses}});
        let membership=json!({"characterForm":"observed-form","registeredPoseSha256":pose0,"bareConfigurationSha256":configuration});
        (body,request,policy,membership)
    }
    fn run(body:&Value,request:&Value,policy:&Value,membership:&Value)->Result<Value>{
        bind(body,request,policy,membership,&BTreeSet::new(),&mut Budget::new(1<<29,1<<28),&AtomicBool::new(false))
    }
    #[test]
    fn retained_metric_body_uses_the_same_registered_pose_solver_and_refuses_reused_geometry_evidence()->Result<()>{
        let (mut body,mut request,mut policy,membership)=fixtures(false,false);
        body["components"][0]["vertices"].as_array_mut().unwrap().push(json!([0.,0.,2.]));
        body["components"][0]["triangles"]=json!([[0,2,1],[0,1,3],[0,3,2],[1,2,3]]);
        let actual=digest_fixture("K01-measured-body-bind-geometry/v1",&body);
        policy["bindingGeometryDigest"]=json!(actual);
        request["bodyRigBinding"]["rig"]["bindingGeometryDigest"]=json!(actual);
        request["bodyRigBinding"]["rig"]["jointSupport"]["measured-part"].as_array_mut().unwrap().push(json!([0,1]));
        for pose in request["bodyRigBinding"]["poses"].as_array_mut().unwrap(){
            pose["bindingGeometryDigest"]=json!(actual);
            let shift=tuple::<3>(&pose["joints"][1]["translation"])?;
            let measured:Point=std::array::from_fn(|i|[0.,0.,2.][i]+0.4*shift[i]);
            pose["measurements"]["measured-part"].as_array_mut().unwrap().push(json!({"state":"observed-registered-metric",
                "position":measured,"maximumPositionErrorMetres":0.00001}));
        }
        let mut candidate=json!({"state":"retained-supported-metric-surface","canonicalMutation":false,
            "scope":{"canonicalForm":membership["characterForm"],"registeredPose":membership["registeredPoseSha256"],
                "registeredConfigurationSha256":membership["bareConfigurationSha256"],"component":"measured-part","frame":body["frame"]},
            "representation":{"frame":body["frame"],"units":"m","topology":{"boundaryLoops":0},
                "vertices":body["components"][0]["vertices"],"triangles":body["components"][0]["triangles"]},
            "source":{"candidateDigest":"1".repeat(64)},"rigBindingGeometryDigest":actual,
            "constructiveEvidence":[{"sourceGroup":"metric-first-group","sha256":"2".repeat(64),
                "capture":{"sourceWork":"independent-depth-fit","captureLineage":["metric-construction"]}}],
            "validationEvidence":[{"sourceGroup":"metric-second-group","sha256":"3".repeat(64),
                "capture":{"sourceWork":"independent-depth-check","captureLineage":["metric-validation"]}}]});
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<29,1<<28);
        let output=super::super::bind_metric_body(&candidate,&request,&policy,&mut b,&c)?;
        assert_eq!(output["state"],"exact-body-rig-bound-to-independently-measured-alternate-poses");
        assert_eq!(output["geometryMutated"],false);
        assert_eq!(output["nativeRiggedBody"]["components"][0]["vertices"],candidate["representation"]["vertices"]);
        candidate["validationEvidence"][0]["capture"]["captureLineage"]=json!(["signed-independent-capture-2"]);
        assert!(super::super::bind_metric_body(&candidate,&request,&policy,&mut b,&c).unwrap_err().to_string().contains("independent"));
        Ok(())
    }

    #[test]
    fn observed_open_character_rig_reopens_an_original_patch_without_claiming_appearance_or_hidden_anatomy()->Result<()>{
        let (body,request,policy,membership)=fixtures(false,false);
        let mut candidate=json!({"state":"retained-independently-observed-open-metric-surface","canonicalMutation":false,
            "scope":{"canonicalForm":membership["characterForm"],"registeredPose":membership["registeredPoseSha256"],
                "registeredConfigurationSha256":membership["bareConfigurationSha256"],"component":"measured-part","frame":body["frame"]},
            "representation":{"frame":body["frame"],"units":"m","topology":{"connectedComponents":1,
                "boundaryLoops":1,"genusSum":0,"closedVertexLinkTopology":false},
                "reconstructionEvidence":{"schema":"asterion.open-depth-sheet-kept-observations/1"},
                "vertices":body["components"][0]["vertices"],"triangles":body["components"][0]["triangles"],
                "normals":vec![[0.,0.,1.];3]},
            "source":{"candidateDigest":"1".repeat(64)},"rigBindingGeometryDigest":policy["bindingGeometryDigest"],
            "targetEdgeLengthMetres":0.5,"constructiveEvidence":[{"sourceGroup":"depth-fit","sha256":"2".repeat(64),
                "capture":{"sourceWork":"depth-construct","captureLineage":["metric-construction"]}}],
            "validationEvidence":[{"sourceGroup":"depth-holdout","sha256":"3".repeat(64),
                "capture":{"sourceWork":"depth-check","captureLineage":["metric-validation"]}}],
            "originalOpenDepthEvidence":{"schema":"asterion.open-depth-export-evidence/1","components":[{"component":"measured-part",
                "maximumHeldoutRayErrorSigma":2.,"minimumFacingCosine":0.8,"free":[],
                "heldout":[{"origin":[0.,0.,0.],"direction":[0.25,0.25,1.],"sigmaParameter":0.001,
                    "normal":[0.,0.,1.],"originalPixel":1,"originalSource":5}],
                "pinnedCaptures":[{"source":4,"partition":"fit","measurementState":"source-asserted-measured",
                    "resourcePin":{"namespace":"depth","revision":"exact","object":"depth:fit","sha256":"2".repeat(64)}},
                    {"source":5,"partition":"heldout","measurementState":"source-asserted-measured",
                    "resourcePin":{"namespace":"depth","revision":"exact","object":"depth:heldout","sha256":"3".repeat(64)}}]}]}});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<28);
        let rig=super::super::bind_metric_body(&candidate,&request,&policy,&mut b,&c)?;
        assert_eq!(rig["state"],"exact-body-rig-bound-to-independently-measured-alternate-poses");
        let scene=super::super::combine_metric_body(&rig,&Value::Null,&mut b,&c)?;
        let result=&scene["nativeRiggedAppearanceBody"];
        assert_eq!(scene["state"],"native-measured-open-surface-rig-with-diagnostic-appearance");
        assert_eq!(scene["supportedNativeFaces"],0);
        assert_eq!(scene["wholeCharacterCoverageCertified"],false);
        assert_eq!(result["components"][0]["triangles"],body["components"][0]["triangles"]);
        assert_eq!(result["components"][0]["weights"],rig["nativeRiggedBody"]["components"][0]["weights"]);
        assert_eq!(result["originalOpenDepthEvidence"],candidate["originalOpenDepthEvidence"]);
        let mut reused_calibration=candidate.clone();
        let same_original=&request["bodyRigBinding"]["rig"]["sourceMediaSha256"];
        reused_calibration["constructiveEvidence"][0]["calibrationSources"]=json!([{
            "evidenceRoot":"separate-labelled-world-calibration","sourceMediaSha256":same_original,
            "sourceWork":"calibration-only-work","captureLineage":["calibration-only-original"]}]);
        assert!(super::super::bind_metric_body(&reused_calibration,&request,&policy,&mut b,&c).is_err());
        candidate["originalOpenDepthEvidence"]["components"][0]["heldout"][0]["direction"][2]=json!(1.2);
        assert!(super::super::bind_metric_body(&candidate,&request,&policy,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn actual_pose_evidence_induces_a_unique_joint_subset_without_using_heldout_for_selection(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let shift=|v:Point|[[1.,0.,0.,v[0]],[0.,1.,0.,v[1]],[0.,0.,1.,v[2]],[0.,0.,0.,1.]];
        let bank=[shift([0.;3]),shift([1.,0.,0.]),shift([0.,1.,0.])];
        let rotated=[shift([0.;3]),shift([0.,0.,1.]),shift([0.,1.,0.])];
        let zero=shift([0.;3]);
        let scope=json!("original registered body pose");
        let error=1e-6;
        let fit_samples=[[Some(Observation{point:[0.25,0.,0.],error})],[Some(Observation{point:[0.,0.,0.25],error})]];
        let probes=[Pose{scope:&scope,bank:&bank,samples:&fit_samples[0],heldout:false},
            Pose{scope:&scope,bank:&rotated,samples:&fit_samples[1],heldout:false}];
        let selection=json!({"candidateJoints":[2,0,1]});
        let advisory=PaletteSearch{choices:8,subsets:16,minimum_weight:0.05,alternative_iterations:16};
        let s=Settings{excitation:0.1,measurement:1e-5,fit:1e-4,heldout:1e-4,width:0.01,vertices:8,samples:20,pairs:64};
        let held=[[Some(Observation{point:[0.25,0.,0.],error})],[Some(Observation{point:[0.5,0.,0.],error})]];
        let run=|sample:usize,b:&mut Budget|{
            advisory.infer([0.;3],0,&selection,&probes,
                &[Pose{scope:&scope,bank:&bank,samples:&held[sample],heldout:true}],2,&s,b,&c)
        };
        let inferred=run(0,&mut b).unwrap().unwrap();
        assert_eq!(&inferred.ids[..inferred.count],&[0,1]);
        assert!((inferred.weights[1]-0.25).abs()<1e-8);
        assert!(run(1,&mut b).unwrap().is_none());
        let ambiguous=[zero,bank[1],bank[1]];let ambiguous_rotation=[zero,rotated[1],rotated[1]];
        let ambiguous_probes=[Pose{bank:&ambiguous,..probes[0]},Pose{bank:&ambiguous_rotation,..probes[1]}];
        assert!(advisory.infer([0.;3],0,&selection,&ambiguous_probes,
            &[Pose{scope:&scope,bank:&bank,samples:&held[0],heldout:true}],2,&s,&mut b,&c).unwrap().is_none());
    }

    #[test]
    fn coupled_fit_evidence_can_exclude_a_palette_even_when_every_axis_alone_overlaps(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let shift=|v:Point|[[1.,0.,0.,v[0]],[0.,1.,0.,v[1]],[0.,0.,1.,v[2]],[0.,0.,0.,1.]];
        let first=[shift([0.;3]),shift([1.,0.,0.])];
        let second=[shift([0.;3]),shift([0.,1.,0.])];
        let scope=json!("coupled registered fit evidence");
        let rows=[[Some(Observation{point:[0.25,0.,0.],error:1e-6})],[Some(Observation{point:[0.,0.75,0.],error:1e-6})]];
        let fit=[Pose{scope:&scope,bank:&first,samples:&rows[0],heldout:false},
            Pose{scope:&scope,bank:&second,samples:&rows[1],heldout:false}];
        let s=Settings{excitation:0.1,measurement:1e-5,fit:1e-4,heldout:1e-4,width:0.01,vertices:8,samples:20,pairs:64};
        assert!(!multi::support_excluded([0.;3],0,&[0,1],&fit,0.05,&s,&mut b,&c).unwrap());
        assert!(multi::joint_fit_separation([0.;3],0,&[0,1],&fit,0.05,8,&s,&mut b,&c).unwrap());
    }

    #[test]
    fn an_unexcited_alternative_is_not_used_as_evidence_of_unique_joint_authority(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let shift=|v:Point|[[1.,0.,0.,v[0]],[0.,1.,0.,v[1]],[0.,0.,1.,v[2]],[0.,0.,0.,1.]];
        let bank=[shift([0.;3]),shift([1.,0.,0.]),shift([0.24,0.,0.]),shift([0.26,0.,0.])];
        let alternate=[shift([0.;3]),shift([0.,0.,1.]),shift([0.,0.,0.24]),shift([0.,0.,0.26])];
        let error=1e-6;let scope=json!("measured alternatives");
        let rows=[[Some(Observation{point:[0.25,0.,0.],error})],[Some(Observation{point:[0.,0.,0.25],error})]];
        let fit=[Pose{scope:&scope,bank:&bank,samples:&rows[0],heldout:false},
            Pose{scope:&scope,bank:&alternate,samples:&rows[1],heldout:false}];
        let held=[Pose{heldout:true,..fit[0]}];
        let s=Settings{excitation:0.1,measurement:1e-5,fit:1e-4,heldout:1e-4,width:0.01,vertices:8,samples:20,pairs:64};
        let search=PaletteSearch{choices:8,subsets:16,minimum_weight:0.05,alternative_iterations:16};
        assert!(fit_palette([0.;3],0,&[2,3],&fit,&s,&mut b,&c).unwrap().is_none());
        assert!(!multi::support_excluded([0.;3],0,&[2,3],&fit,0.05,&s,&mut b,&c).unwrap());
        assert!(search.infer([0.;3],0,&json!({"candidateJoints":[0,1,2,3]}),&fit,&held,2,&s,&mut b,&c).unwrap().is_none());
    }

    #[test]
    fn one_signed_component_catalogue_can_induce_measured_support_without_manual_vertex_palettes(){
        let (body,mut request,mut policy,membership)=fixtures(false,false);
        request["bodyRigBinding"]["rig"]["jointSupport"]["measured-part"]=json!({"allCatalogJoints":true});
        policy["jointSupportSearch"]=json!({"schema":"asterion.character-observed-joint-palette-search/1",
            "maximumCandidateJointsPerVertex":2,"maximumPalettesPerVertex":3,"minimumIndependentlySupportedInfluenceWeight":0.05});
        let actual=run(&body,&request,&policy,&membership).unwrap();
        assert_eq!(actual["state"],"exact-body-rig-bound-to-independently-measured-alternate-poses");
        let report=&actual["bodyComponentReceipts"][0];
        assert_eq!(report["fitInducedUniquePalettes"],3);
        assert_eq!(report["sharedSourceJointUniverse"],true);
        assert_eq!(report["completePinnedRigCatalogAdmitted"],true);
        let complete=&actual["nativeRiggedBody"]["components"][0]["weights"];
        assert!((complete[0][1].as_f64().unwrap()-0.2).abs()<1e-8);
        assert!((complete[1][1].as_f64().unwrap()-0.6).abs()<1e-8);
        request["bodyRigBinding"]["rig"]["jointSupport"]["measured-part"]=json!({"allCatalogJoints":false});
        assert!(run(&body,&request,&policy,&membership).is_err());
    }

    #[test]
    fn measured_character_native_consumer_uses_induced_palettes_in_actual_rigged_body(){
        let (body,mut request,mut policy,membership)=fixtures(false,false);
        request["bodyRigBinding"]["rig"]["jointSupport"]["measured-part"]=json!([
            {"candidateJoints":[1,0]},{"candidateJoints":[0,1]},{"candidateJoints":[1,0]}]);
        assert!(run(&body,&request,&policy,&membership).unwrap_err().to_string().contains("signed palette induction"));
        policy["jointSupportSearch"]=json!({"schema":"asterion.character-observed-joint-palette-search/1",
            "maximumCandidateJointsPerVertex":2,"maximumPalettesPerVertex":3,"minimumIndependentlySupportedInfluenceWeight":0.05});
        let actual=run(&body,&request,&policy,&membership).unwrap();
        assert_eq!(actual["state"],"exact-body-rig-bound-to-independently-measured-alternate-poses");
        assert_eq!(actual["bodyComponentReceipts"][0]["fitInducedUniquePalettes"],3);
        assert_eq!(actual["nativeRiggedBody"]["components"][0]["joint_indices"],json!([[0,1],[0,1],[0,1]]));
        assert_eq!(actual["heldoutUsedForFitting"],false);
        policy["jointSupportSearch"]["maximumPalettesPerVertex"]=json!(2);
        assert!(run(&body,&request,&policy,&membership).unwrap_err().to_string().contains("joint-subset comparison"));
    }

    #[test]
    fn exact_seam_rig_port_rechecks_signed_shape_and_never_uses_unstitched_fallback_implicitly(){
        let (body,mut request,policy,membership)=fixtures(false,false);
        request["useExactSeamJoinedBodyForRig"]=json!(true);
        let mut composition=json!({"nativeBody":body,"exactSeamJoinedBody":{
            "state":"independently-checked-exact-from-measured-body-seams","nativeBody":body}});
        let resolve=|composition:&Value|{
            bind_composed(composition,&request,&policy,&membership,&BTreeSet::new(),
                &mut Budget::new(1<<28,1<<28),&AtomicBool::new(false))
        };
        let verified=resolve(&composition).unwrap();
        assert_eq!(verified["bodySurface"],"exact-measured-seam");
        assert!(verified["nativeRiggedBody"].is_object());
        composition["exactSeamJoinedBody"]["nativeBody"]["components"][0]["id"]=json!("new-unpinned-stitch-topology");
        assert!(resolve(&composition).unwrap_err().to_string().contains("stable editable body geometry"));
        composition["exactSeamJoinedBody"]=Value::Null;
        let unavailable=resolve(&composition).unwrap();
        assert_eq!(unavailable["state"],"unresolved-no-independently-verified-exact-seam-for-rig");
        assert_eq!(unavailable["unstitchedFallbackAutomaticallySubstituted"],false);
        assert!(composition["nativeBody"].is_object());
    }
    #[test]
    fn exact_local_character_attachment_uses_measured_poses_and_never_substitutes_another_body(){
        let (mut body,mut request,mut policy,membership)=fixtures(false,false);
        const ID:&str="body-measured-local-attachment-0";
        body["components"][0]["id"]=json!(ID);
        let geometry=digest_fixture("K01-measured-body-bind-geometry/v1",&body);
        policy["measuredAttachmentRegion"]=json!(0);
        policy["bindingGeometryDigest"]=json!(geometry);
        let binding=&mut request["bodyRigBinding"];
        binding["rig"]["bindingGeometryDigest"]=json!(geometry);
        let support=binding["rig"]["jointSupport"]["measured-part"].take();
        binding["rig"]["jointSupport"]=json!({(ID):support});
        for pose in binding["poses"].as_array_mut().unwrap(){
            pose["bindingGeometryDigest"]=json!(geometry);
            let observed=pose["measurements"]["measured-part"].take();
            pose["measurements"]=json!({(ID):observed});
        }
        let mut composition=json!({"nativeBody":body,"actualLocallyAttachedMeasuredSurfaces":{"patches":[{
            "mixedRegionIndex":0,"geometryDigest":geometry,"attachment":{
                "state":"independently-verified-local-attached-surface","native":{"frame":body["frame"],
                    "vertices":body["components"][0]["vertices"],"triangles":body["components"][0]["triangles"]}}}]}});
        let resolve=|composition:&Value,request:&Value|{
            bind_composed(composition,request,&policy,&membership,&BTreeSet::new(),
                &mut Budget::new(1<<28,1<<28),&AtomicBool::new(false))
        };
        let attached=resolve(&composition,&request).unwrap();
        assert_eq!(attached["bodySurface"],"local-measured-attachment");
        assert_eq!(attached["nativeRiggedBody"]["components"][0]["id"],ID);
        assert_eq!(attached["heldoutUsedForFitting"],false);
        request["useExactSeamJoinedBodyForRig"]=json!(true);
        assert!(resolve(&composition,&request).is_err());
        request["useExactSeamJoinedBodyForRig"]=json!(false);
        composition["actualLocallyAttachedMeasuredSurfaces"]["patches"][0]["attachment"]["native"]["vertices"][0][2]=json!(1.1);
        assert!(resolve(&composition,&request).unwrap_err().to_string().contains("changes its enrolled geometry"));
        composition["actualLocallyAttachedMeasuredSurfaces"]=Value::Null;
        assert_eq!(resolve(&composition,&request).unwrap()["unstitchedFallbackAutomaticallySubstituted"],false);
    }

    #[test]
    fn actual_known_rest_geometry_fits_only_measured_alternate_poses_and_returns_native_weights_and_a_retained_rig(){
        let (body,request,policy,membership)=fixtures(false,false);
        let result=run(&body,&request,&policy,&membership).unwrap();
        assert_eq!(result["state"],"exact-body-rig-bound-to-independently-measured-alternate-poses");
        let component=&result["nativeRiggedBody"]["components"][0];
        assert_eq!(component["vertices"],body["components"][0]["vertices"]);
        assert_eq!(component["triangles"],body["components"][0]["triangles"]);
        assert_eq!(component["joint_indices"],json!([[0,1],[0,1],[0,1]]));
        for (i,v) in [0.2,0.6,0.4].into_iter().enumerate(){
            assert!((component["weights"][i][1].as_f64().unwrap()-v).abs()<1e-10);
        }
        assert_eq!(result["actualHeldoutSurfaceObservations"][0]["nonintersecting"],true);
        assert!(result["ordinaryNativeSkinVerification"]["poses"].is_array());
        assert_eq!(result["heldoutUsedForFitting"],false);
        assert_eq!(result["canonicalMutation"],false);
    }
    #[test]
    fn ordinary_character_rig_fits_regional_skin_from_original_marker_poses_and_retains_authentic_local_controls(){
        let (body,mut request,mut policy,membership)=fixtures(false,false);
        let bank=&mut request["bodyRigBinding"];
        let catalog=json!({"protected-root":{"origin":[0.,0.,0.],"x":[0.2,0.,0.],"y":[0.,0.2,0.],"z":[0.,0.,0.2]},
            "protected-local":{"origin":[0.,0.,0.],"x":[0.2,0.,0.],"y":[0.,0.2,0.],"z":[0.,0.,0.2]}});
        bank["rig"]["jointMarkerCatalog"]=catalog.clone();
        policy["markerPoseRecovery"]=json!({"schema":"asterion.character-observed-joint-pose-recovery-policy/1",
            "restMarkerCatalogDigest":digest_fixture("K01-rest-rig-local-joint-marker-catalog/v1",&catalog),
            "maximumMarkersPerJoint":8,"maximumMarkersPerPose":16,"maximumMarkerErrorMetres":0.0001,
            "registration":{"schema":"asterion.character-proper-rigid-differential-registration/1",
                "maximumJacobiRotations":128,"normalizedEigenTolerance":1e-12,"minimumNormalizedEigenGap":0.00001,
                "maximumRotationRadians":3.,"maximumTranslationMetres":2.,"maximumFitErrorMetres":0.001,
                "maximumHeldoutErrorMetres":0.001,"minimumIndependentAlignmentChecks":1,"minimumIndependentAlignmentCaptures":1}});
        let update_markers=|request:&mut Value,policy:&mut Value,heldout_turn:f64|{
        for (i,(record,d)) in request["bodyRigBinding"]["poses"].as_array_mut().unwrap().iter_mut()
            .zip([[0.4,0.,0.],[0.,0.4,0.],[0.,0.,0.25]]).enumerate(){
            record["schema"]=json!(marker_pose::schema());record["joints"]=Value::Null;
            let turn=if i==2{heldout_turn}else{0.};
            let orient=|p:Point,angle:f64|[angle.cos()*p[0]-angle.sin()*p[1],angle.sin()*p[0]+angle.cos()*p[1],p[2]];
            let records=|label:&str,offset:Point,angle:f64|{
                let expected=[("origin",false),("x",false),("y",false),("z",true)];
                json!(expected.iter().map(|(marker,heldout)|{
                    let local=orient(tuple::<3>(&catalog[label][*marker]).unwrap(),angle);let position:Point=std::array::from_fn(|k|local[k]+offset[k]);
                    let cohort=usize::from(*heldout);let source=format!("pose-{i}-marker-capture-{cohort}");
                    json!({"marker":marker,"partition":if *heldout{"heldout"}else{"fit"},"evidence":source,
                        "sourceWork":format!("marker-work-{i}-{cohort}"),"sourceMediaSha256":format!("{:064x}",20+2*i+cohort),
                        "captureLineage":[format!("original-camera-{i}-{cohort}")],
                        "worldPositionMetres":position,"maximumPositionErrorMetres":0.00001})
                }).collect::<Vec<_>>())
            };
            record["jointMarkerObservations"]=json!({"protected-root":records("protected-root",[0.;3],0.),
                "protected-local":records("protected-local",d,turn)});
            for (index,weight) in [0.2,0.6,0.4].into_iter().enumerate(){
                let p=tuple::<3>(&body["components"][0]["vertices"][index]).unwrap();
                let posed=orient(p,turn);let actual:Point=std::array::from_fn(|k|p[k]*(1.-weight)+(posed[k]+d[k])*weight);
                record["measurements"]["measured-part"][index]["position"]=json!(actual);
            }
            let id=digest_fixture("K01-measured-body-alternate-joint-marker-pose/v1",&record["jointMarkerObservations"]);
            record["registeredPoseSha256"]=json!(id);
            policy["posePins"][record["evidenceRoot"].as_str().unwrap()]["registeredPoseSha256"]=json!(id);
        }
        };
        // At unit radius, 0.12 rad contracts this weighted linear surface by
        // over a millimetre compared with normalized dual-quaternion skin.
        // Keep that as an explicit refusal under the unchanged 0.1 mm limit.
        update_markers(&mut request,&mut policy,0.12);
        let incompatible=run(&body,&request,&policy,&membership).unwrap();
        assert_eq!(incompatible["state"],"unresolved-ordinary-native-skin-deformation-check");
        assert!(incompatible["failure"].as_str().unwrap().contains("conventional exported skin"));
        assert!(incompatible["nativeRiggedBody"].is_null());
        // A nonzero measured 0.012 rad turn retains the authored control
        // and produces less than 0.1 mm of conventional/native divergence.
        update_markers(&mut request,&mut policy,0.012);
        let result=run(&body,&request,&policy,&membership).unwrap();
        assert_eq!(result["state"],"exact-body-rig-bound-to-independently-measured-alternate-poses","{}",result["failure"]);
        assert_eq!(result["measuredPoseLibrary"].as_array().unwrap().len(),3);
        let original=&result["measuredPoseLibrary"][2];
        assert_eq!(original["partition"],"heldout");
        assert!((original["joints"][1]["translation"][2].as_f64().unwrap()-0.25).abs()<1e-10);
        assert!((original["joints"][1]["rotation"][2].as_f64().unwrap().abs()-0.006_f64.sin()).abs()<1e-10);
        assert!(original["nativeJointMarkerObservations"][1]["maximumReopenedOriginalResidualWithUncertaintyMetres"].as_f64().unwrap()<0.001);
        assert_eq!(result["heldoutUsedForFitting"],false);
        // Even a signed held-out replacement must fail its independent check,
        // rather than changing the actual fitted local articulation.
        let altered=&mut request["bodyRigBinding"]["poses"][2];
        altered["jointMarkerObservations"]["protected-local"][3]["worldPositionMetres"][2]=json!(0.9);
        let id=digest_fixture("K01-measured-body-alternate-joint-marker-pose/v1",&altered["jointMarkerObservations"]);
        altered["registeredPoseSha256"]=json!(id);
        policy["posePins"][altered["evidenceRoot"].as_str().unwrap()]["registeredPoseSha256"]=json!(id);
        assert!(run(&body,&request,&policy,&membership).is_err());
    }
    #[test]
    fn separately_captured_garment_acquires_and_reopens_a_native_skin_without_body_geometry(){
        let (body,request,policy,membership)=fixtures(false,false);
        let actual=run(&body,&request,&policy,&membership).unwrap();
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<28);
        let xyz=[[0.,0.,1.4],[1.,0.,1.4],[0.,1.,1.4]];
        let raw=json!({"frame":"registered-world","units":"m","space":"world","deformation":"final","vertices":xyz,
            "faces":[[0,1,2]],"faceOwnership":[["independent-coat"]],"material":{"baseColor":[0.2,0.3,0.4,1.]}});
        let rest=crate::owned_element::isolate(&raw,&json!("independent-coat"),&mut b,&c).unwrap();
        let rest_id=digest_fixture("K01-independent-isolated-element-rig-rest/v1",&rest);
        let source=json!({"element":"independent-coat","role":"clothing","native":rest,"canonicalMutation":false,"evidenceRoot":"independent-coat-rest-capture"});
        let mut rows=Vec::new();let mut pins=serde_json::Map::new();
        for (i,pose) in actual["measuredPoseLibrary"].as_array().unwrap().iter().enumerate(){
            let id=format!("coat-capture-{i}");let sha=format!("{:064x}",i+60);
            let d=tuple::<3>(&pose["joints"][1]["translation"]).unwrap();
            let measurements=xyz.iter().zip([0.20,0.60,0.40]).map(|(p,weight)|{
                let observed:Point=std::array::from_fn(|k|p[k]+weight*d[k]);
                json!({"state":"observed-registered-metric","position":observed,"maximumPositionErrorMetres":0.00001})
            }).collect::<Vec<_>>();
            pins.insert(id.clone(),json!({"partition":pose["partition"],"registeredPoseSha256":pose["id"],"sourceMediaSha256":sha}));
            rows.push(json!({"schema":"asterion.character-independent-measured-element-pose/1","elementIdentity":"independent-coat",
                "characterForm":actual["characterForm"],"bodyRigCatalogDigest":actual["actualRigCatalogDigest"],
                "bodyGeometryDigest":actual["bindingGeometryDigest"],"restElementDigest":rest_id,"equippedConfigurationSha256":"1".repeat(64),
                "frame":"registered-world","units":"m","measurementState":"source-asserted-measured-isolated-element",
                "partition":pose["partition"],"registeredPoseSha256":pose["id"],"sourceMediaSha256":sha,
                "evidenceRoot":id,"sourceWork":format!("coat-independent-work-{i}"),"captureLineage":[format!("coat-original-lineage-{i}")],
                "measurements":measurements}));
        }
        let authority=json!({"schema":"asterion.character-independently-measured-element-rig/1","elementIdentity":"independent-coat",
            "elementRole":"clothing","characterForm":actual["characterForm"],"registeredRestPoseSha256":actual["restPoseSha256"],
            "equippedConfigurationSha256":"1".repeat(64),"restElementDigest":rest_id,"bodyRigCatalogDigest":actual["actualRigCatalogDigest"],
            "bodyGeometryDigest":actual["bindingGeometryDigest"],"fitting":policy,"captures":pins,"jointSupport":[[0,1],[0,1],[0,1]]});
        let measured=acquire_element_skin(&source,&actual,&json!(rows),&authority,&mut b,&c).unwrap();
        assert_eq!(measured["state"],"independently-observed-portable-element-skin");
        assert_eq!(measured["native"]["vertices"],json!(xyz));
        assert_eq!(measured["native"]["material"],source["native"]["material"]);
        assert_eq!(measured["native"]["isolation"]["bodyGeometryIncluded"],false);
        assert_eq!(measured["native"]["joint_indices"],json!([[0,1],[0,1],[0,1]]));
        assert_eq!(measured["heldoutUsedForFitting"],false);
        assert_eq!(measured["actualReopenedIsolatedSkinVerification"]["state"],"exact-reopened-isolated-native-pose-bank");
        assert_eq!(measured["actualReopenedIsolatedSkinVerification"]["originalPoseCount"],rows.len());
        let rig=&actual["nativeRiggedBody"];
        let skeletal=json!({"matrixConvention":rig["matrixConvention"],"joints":rig["joints"],
            "inverse_bind_matrices":rig["inverse_bind_matrices"],"components":[{"vertices":xyz,"triangles":[[0,1,2]],
            "joint_indices":measured["native"]["joint_indices"],"weights":measured["native"]["weights"]}]});
        let poses=actual["measuredPoseLibrary"].as_array().unwrap();
        let skin_policy=&policy["skinPolicy"];
        assert!(element_skin::reopen_isolated_skin(&skeletal,&measured["native"],poses,skin_policy,&mut b,&c).is_ok());
        let mut forged=measured["native"].clone();
        forged["weights"][0]=json!([0.5,0.5]);
        assert!(element_skin::reopen_isolated_skin(&skeletal,&forged,poses,skin_policy,&mut b,&c).is_err());
        forged=measured["native"].clone();forged["joints"][1]["parent"]=json!(0);
        assert!(element_skin::reopen_isolated_skin(&skeletal,&forged,poses,skin_policy,&mut b,&c).is_err());
        forged=measured["native"].clone();forged["inverse_bind_matrices"][1][0][3]=json!(0.125);
        assert!(element_skin::reopen_isolated_skin(&skeletal,&forged,poses,skin_policy,&mut b,&c).is_err());
        // Remove an irrelevant original sibling and independently reopen
        // actual retained parent edges on the unchanged enrolled controls.
        let mut enlarged=skeletal.clone();
        let sibling=json!({"id":"unused-garment-test-joint","parent":0,"translation":[0.,0.,0.],
            "rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.]});
        enlarged["joints"].as_array_mut().unwrap().push(sibling.clone());
        enlarged["inverse_bind_matrices"].as_array_mut().unwrap().push(rig["inverse_bind_matrices"][0].clone());
        let enlarged_poses=poses.iter().cloned().map(|mut pose|{
            pose["joints"].as_array_mut().unwrap().push(sibling.clone());pose
        }).collect::<Vec<_>>();
        let mut enlarged_policy=skin_policy.clone();enlarged_policy["maximumJoints"]=json!(3);
        let reopened=element_skin::reopen_isolated_skin(&enlarged,&measured["native"],&enlarged_poses,&enlarged_policy,&mut b,&c).unwrap();
        assert_eq!(reopened["originalJointCount"],3);
        assert_eq!(reopened["retainedJointCount"],2);
        let mut observed=actual.clone();
        observed["bodySurface"]=json!("retained-independently-verified-open-metric-surface");
        observed["actualIndependentRestDepthReplay"]=json!({"state":"verified-reopened-open-depth-surface"});
        observed["nativeRiggedBody"]["retainedGeometryCoverage"]=json!({"observedOpenPatchOnly":true,
            "wholeCharacterCoverageCertified":false});
        observed["originalOpenGeometryCapturePins"]=json!(["exact-original-open-body-fit-work","exact-original-open-body-heldout-work"]);
        let attached=acquire_element_skin(&source,&observed,&json!(rows),&authority,&mut b,&c).unwrap();
        assert_eq!(attached["receivingRigObservedSurfaceOnly"],true);
        assert_eq!(attached["native"]["faceOwnership"],source["native"]["faceOwnership"]);
        assert_eq!(attached["originalElementPoseEvidence"][2]["partition"],"heldout");
        let mut renamed=rows.clone();renamed[2]["sourceWork"]=json!("exact-original-open-body-heldout-work");
        assert!(acquire_element_skin(&source,&observed,&json!(renamed),&authority,&mut b,&c).unwrap_err().to_string().contains("overlap"));
        // The same ordinary E09 rig fitter may preserve the complete
        // original coat while binding only the independently seen panel.
        let mut partial_raw=raw.clone();
        partial_raw["vertices"]=json!([xyz[0],xyz[1],xyz[2],[1.,1.,1.4]]);
        partial_raw["faces"]=json!([[0,1,2],[2,1,3]]);
        partial_raw["faceOwnership"]=json!([["independent-coat"],["independent-coat"]]);
        let partial_rest=crate::owned_element::isolate(&partial_raw,&json!("independent-coat"),&mut b,&c).unwrap();
        let partial_id=digest_fixture("K01-independent-isolated-element-rig-rest/v1",&partial_rest);
        let mut partial_source=source.clone();partial_source["native"]=partial_rest;
        let mut partial_authority=authority.clone();partial_authority["restElementDigest"]=json!(partial_id);
        partial_authority["jointSupport"]=json!([[0,1],[0,1],[0,1],[0,1]]);
        partial_authority["partialSurface"]=json!({"schema":"asterion.character-observed-partial-element-skin/1",
            "minimumQualifiedFaces":1,"minimumQualifiedFractionPpm":400000});
        let mut partial_rows=rows.clone();
        for row in &mut partial_rows{
            row["restElementDigest"]=json!(partial_id);row["measurements"].as_array_mut().unwrap().push(Value::Null);
        }
        let partial=acquire_element_skin(&partial_source,&actual,&json!(partial_rows),&partial_authority,&mut b,&c).unwrap();
        assert_eq!(partial["state"],"independently-observed-partial-element-skin");
        assert_eq!(partial["native"],partial_source["native"]);
        assert_eq!(partial["partialNative"]["vertices"],json!(xyz));
        assert_eq!(partial["partialNative"]["joint_indices"],json!([[0,1],[0,1],[0,1]]));
        assert_eq!(partial["observedSurfaceScope"]["originalFaces"],json!([0]));
        assert_eq!(partial["observedSurfaceScope"]["unresolvedOriginalFaces"],json!([1]));
        assert_eq!(partial["heldoutUsedForFitting"],false);
        assert_eq!(partial["actualReopenedIsolatedSkinVerification"]["actualEffectiveMatricesExactlyEqual"],true);
        assert_eq!(partial["actualReopenedIsolatedSkinVerification"]["actualPositiveInfluenceVertices"],3);
        // Different tracked interior locations in each independently
        // captured garment pose, with no shared rest vertex sampling.
        let mut sparse_authority=partial_authority.clone();
        sparse_authority.as_object_mut().unwrap().remove("jointSupport");
        sparse_authority["observedRigidRegions"]=json!({"schema":"asterion.character-observed-rigid-element-regions/1",
            "maximumRegionFaces":2,"minimumRestAnchorTwiceAreaSquareMetres":0.02,"maximumObservedFaceRadiusMetres":1.25,
            "regions":{"coat-panel":{"originalFaces":[1],"candidateJoints":[0,1]}}});
        let sparse_triangle=[xyz[2],xyz[1],[1.,1.,1.4]];
        let mut sparse_rows=partial_rows.clone();
        for (i,(capture,pose)) in sparse_rows.iter_mut().zip(actual["measuredPoseLibrary"].as_array().unwrap()).enumerate(){
            capture.as_object_mut().unwrap().remove("measurements");
            let shift=tuple::<3>(&pose["joints"][1]["translation"]).unwrap();
            let offset=i as f64*0.015;
            capture["surfaceMeasurements"]=json!({"coat-panel":([[0.6+offset,0.2-offset,0.2],[0.2,0.6+offset,0.2-offset],[0.2,0.2,0.6]].map(|w|{
                let point:Point=std::array::from_fn(|k| (0..3).map(|v| sparse_triangle[v][k]*w[v]).sum::<f64>()+shift[k]);
                json!({"originalFace":1,"barycentric":w,"state":"observed-registered-metric","position":point,
                    "maximumPositionErrorMetres":0.00001})
            }))});
        }
        let sparse=acquire_element_skin(&partial_source,&actual,&json!(sparse_rows),&sparse_authority,&mut b,&c).unwrap();
        assert_eq!(sparse["native"],partial_source["native"]);
        assert_eq!(sparse["state"],"independently-observed-partial-element-skin");
        assert_eq!(sparse["observedSurfaceScope"]["originalFaces"],json!([1]));
        assert_eq!(sparse["observedSurfaceScope"]["unresolvedOriginalFaces"],json!([0]));
        assert_eq!(sparse["partialNative"]["isolation"]["sourceFaces"],json!([0]));
        let map=&sparse["partialNative"]["originalArticulationCorrespondence"];
        assert_eq!(map["originalFaces"],json!([1]));
        assert_eq!(map["originalVertices"],json!([1,2,3]));
        assert_eq!(map["originalRestElementDigest"],json!(partial_id));
        assert_eq!(map["originalTriangleWindingPreserved"],true);
        assert_eq!(sparse["partialNative"]["faces"],json!([[1,0,2]]));
        assert_eq!(sparse["observedSurfaceScope"]["originalCorrespondenceDigest"],
            json!(digest_fixture("K01-observed-element-original-correspondence/v1",map)));
        // Isolation compacts the actual independently selected palette.
        // Resolve its local indices against the reopened joint identity,
        // rather than mistaking a local ordinal for a body-rig ordinal.
        assert_eq!(sparse["observedSurfaceScope"]["rigidRegionalFit"]["supported"][0]["jointOrdinal"],1);
        let retained=&sparse["partialNative"];
        let expected_joint=&actual["nativeRiggedBody"]["joints"][1]["id"];
        for row in retained["joint_indices"].as_array().unwrap(){
            let ids=row.as_array().unwrap();
            assert_eq!(ids.len(),1);
            let ordinal=ids[0].as_u64().unwrap() as usize;
            assert_eq!(&retained["joints"][ordinal]["id"],expected_joint);
        }
        assert_eq!(sparse["observedSurfaceScope"]["rigidRegionalFit"]["heldoutUsedForJointSelection"],false);
        sparse_rows[2]["surfaceMeasurements"]["coat-panel"][1]["position"][2]=json!(1.9);
        let conflict=acquire_element_skin(&partial_source,&actual,&json!(sparse_rows),&sparse_authority,&mut b,&c).unwrap();
        assert_eq!(conflict["native"],partial_source["native"]);
        assert!(conflict["partialNative"].is_null());
        assert_eq!(conflict["observedSurfaceScope"]["rigidRegionalFit"]["unresolvedRegions"],json!(["coat-panel"]));
        partial_authority["partialSurface"]["minimumQualifiedFractionPpm"]=json!(700000);
        let below=acquire_element_skin(&partial_source,&actual,&json!(partial_rows),&partial_authority,&mut b,&c).unwrap();
        assert_eq!(below["native"],partial_source["native"]);
        assert!(below["partialNative"].is_null());
        rows[2]["measurements"][0]["position"][2]=json!(1.9);
        assert!(acquire_element_skin(&source,&actual,&json!(rows),&authority,&mut b,&c).is_err());
    }
    #[test]
    fn actual_missing_or_conflicting_heldout_pose_does_not_replace_static_independent_geometry(){
        for (offset,missing) in [(true,false),(false,true)]{
            let (body,request,policy,membership)=fixtures(offset,missing);
            let result=run(&body,&request,&policy,&membership).unwrap();
            assert_eq!(result["state"],"unresolved-no-complete-measured-body-rig-components");
            assert!(result["nativeRiggedBody"].is_null());
            assert_eq!(result["preservedUnboundBody"],true);
            assert_eq!(body["components"][0]["triangles"],json!([[0,1,2]]));
        }
    }
    #[test]
    fn a_reused_fitted_capture_cannot_validate_another_measured_pose(){
        let (body,mut request,policy,membership)=fixtures(false,false);
        request["bodyRigBinding"]["poses"][2]["captureLineage"]=json!(["signed-independent-capture-0"]);
        assert!(run(&body,&request,&policy,&membership).unwrap_err().to_string().contains("must be independent"));
    }
    #[test]
    fn heldout_body_sweep_rebinds_translation_before_continuous_intersection_verification(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let motion=|z|[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,z],[0.,0.,0.,1.]];
        let joint=|id,z|json!({"id":id,"rotation":[0.,0.,0.,1.],"scale":[1.,1.,1.],"translation":[0.,0.,z]});
        let capture=|id:&str,tip:f64|json!({"evidenceRoot":id,"registeredPoseSha256":id,"sourceMediaSha256":id,
            "partition":"heldout","joints":[joint("fixed",0.),joint("moving",tip)]});
        let first=capture("actual-original-a",0.);
        let mut last=capture("actual-original-b",0.25);
        let policy=json!({"continuousHeldoutTranslation":{
            "schema":"asterion.character-retained-heldout-translation-spans/1","maximumPairTemporalCells":48,"maximumDepth":8,
            "spans":[{"firstEvidenceRoot":"actual-original-a","lastEvidenceRoot":"actual-original-b"}]}});
        let s=Settings{excitation:0.1,measurement:1e-5,fit:1e-4,heldout:1e-4,width:0.01,vertices:16,samples:24,pairs:16};
        let binding=|id|Acquired{ids:vec![id],weights:vec![1.],count:1,weight_enclosure:[0.,0.],
            per_joint_enclosure:vec![[1.,1.]],max_fit:0.,max_check:0.};
        let fixed=Part{label:"fixed".into(),vertices:vec![[0.,0.,0.],[2.,0.,0.],[0.,2.,0.]],faces:vec![[0,1,2]],
            binding:(0..3).map(|_|binding(0)).collect()};
        let moving=Part{label:"moving".into(),vertices:vec![[0.25,0.25,1.],[1.,0.25,1.],[0.25,1.,1.]],faces:vec![[0,1,2]],
            binding:(0..3).map(|_|binding(1)).collect()};
        let geometry=[fixed,moving];
        let independent=independently_sweep(&geometry,&[first.clone(),last.clone()],
            &[vec![motion(0.),motion(0.)],vec![motion(0.),motion(0.25)]],&Value::Null,&policy,&s,&mut b,&c).unwrap();
        assert_eq!(independent["state"],"proved");
        last["joints"][1]["translation"][2]=json!(-2.);
        let crossed=independently_sweep(&geometry,&[first.clone(),last.clone()],
            &[vec![motion(0.),motion(0.)],vec![motion(0.),motion(-2.)]],&Value::Null,&policy,&s,&mut b,&c).unwrap();
        assert_eq!(crossed["state"],"unresolved");
        last["joints"][1]["rotation"]=json!([0.,0.,1.,0.]);
        let unsupported=independently_sweep(&geometry,&[first,last],
            &[vec![motion(0.),motion(0.)],vec![motion(0.),motion(0.25)]],&Value::Null,&policy,&s,&mut b,&c).unwrap();
        assert_eq!(unsupported["reason"],"heldout-endpoints-change-nontranslation-rig-state");
    }

}
