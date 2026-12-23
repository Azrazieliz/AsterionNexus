//! A finite, explicitly scoped family of competing hidden-wall completions.
//! Thickness is not inferred from absence of a depth hit. Each actual mesh is
//! checked separately; an ordering or smaller displacement never selects it.
use super::*;
use sha2::{Digest,Sha256};
const HARMONIC_FAMILY:&str="asterion.hidden-solid-harmonic-families/1";
const CURVATURE_FAMILY:&str="asterion.hidden-solid-measured-curvature-families/1";
const LOCAL_VECTOR_FAMILY:&str="asterion.hidden-solid-displacement-families/1";
const HIDDEN_CHANNEL_FAMILY:&str="asterion.hidden-solid-channel-families/1";
const HIDDEN_TOPOLOGY_FAMILY:&str="asterion.hidden-solid-topology-families/1";
const HIDDEN_CAVITY_FAMILY:&str="asterion.hidden-solid-cavity-families/1";
const HIDDEN_LAMINAR_FAMILY:&str="asterion.hidden-solid-laminar-families/1";
pub(super) const SHELL_RAYS:[Point;6]=[[1.,0.4375,0.3125],[0.25,1.,-0.1875],[-0.625,0.375,1.],
    [-1.,0.1875,-0.3125],[0.3125,-1.,0.5625],[0.1875,0.625,-1.]];
#[path="owned_poisson_completion_topology.rs"]mod topology;
#[path="owned_poisson_completion_harmonic.rs"]mod harmonic;
#[path="owned_poisson_completion_curvature.rs"]mod curvature;

pub(super) fn observe_reopened_laminar(spec:&Value,triangles:&[[Point;3]],h:&Bvh,witness:&Value,
    rays:&BTreeMap<(usize,usize),extract::ReopenedDepthHit>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    topology::observe_reopened_laminar(spec,triangles,h,witness,rays,b,c)
}

pub(super) fn observe_extracted_shells(points:&[Point],faces:&[[usize;3]],h:&Bvh,expected:usize,originals:&[&Evidence],
    domain:Domain,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
    topology::observe_extracted_shells(points,faces,h,expected,originals,domain,p,b,c)
}

pub(super) fn check_reopened_free_space_geometry(triangles:&[[Point;3]],h:&Bvh,pairs:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    topology::check_reopened_free_space_geometry(triangles,h,pairs,b,c)
}

pub(super) fn resolved(study:&Value)->bool{
    if study["mode"]=="generated-harmonic-hidden-continuation"||study["mode"]=="generated-measured-curvature-hidden-continuation"||study["mode"]=="local-vector-hidden-displacement-with-fixed-measured-faces"||
        study["mode"]=="local-hidden-topology-patches-with-fixed-measured-faces"{
        !study["selectedCandidate"].is_null()
    }else{!study["selectedOffsetMetres"].is_null()}
}
use crate::native_geometry::Bvh;
use extract::{checked_depth_hit,closed_free_interval,DepthHit,FreeInterval};

pub(super) fn split(
    evidence:&mut Evidence,spec:&Value,p:&Policy,b:&mut Budget,c:&AtomicBool,
)->Result<Evidence>{
    if (spec["schema"]!="asterion.hidden-solid-completions/1"&&spec["schema"]!=LOCAL_VECTOR_FAMILY&&spec["schema"]!=HARMONIC_FAMILY&&spec["schema"]!=CURVATURE_FAMILY&&spec["schema"]!=HIDDEN_TOPOLOGY_FAMILY&&spec["schema"]!=HIDDEN_CHANNEL_FAMILY&&spec["schema"]!=HIDDEN_CAVITY_FAMILY&&spec["schema"]!=HIDDEN_LAMINAR_FAMILY)
        ||p.closed_heldout_first_hit_sigma.is_none(){
        return Err("E_EVIDENCE: hidden completions require independent original first-hit verification".into());
    }
    let indices=array(&spec["selectionDepthSources"])?;
    if spec["schema"]==CURVATURE_FAMILY&&indices.is_empty(){
        return Err("E_EVIDENCE: measured hidden curvature needs an independent selecting original".into());
    }
    if (spec["schema"]==HIDDEN_CAVITY_FAMILY||spec["schema"]==HIDDEN_LAMINAR_FAMILY)&&indices.len()==1{
        return Err("E_EVIDENCE: enclosed void comparison requires two separately enrolled selecting originals".into());
    }
    let mut ids=BTreeSet::new();
    for index in indices{
        b.charge(96,c)?;
        let id=count(index)?;
        if !ids.insert(id)||!evidence.reports.iter().any(|r|r["source"]==id&&r["partition"]=="heldout"){
            return Err("E_EVIDENCE: distinct selected original depth captures must already be held out".into());
        }
    }
    let mut lineages=BTreeMap::new();
    for report in &evidence.reports{
        let selecting=ids.contains(&count(&report["source"])?);
        let scope=&report["independentCaptureScope"];
        for (kind,v) in [(0,&report["sourceGroup"]),(1,&scope["sourceWork"])].into_iter()
            .chain(array(&scope["captureLineage"])?.iter().map(|x|(2,x))){
            b.charge(32,c)?;
            if lineages.insert((kind,original_depth_label(v,p)?),selecting).is_some_and(|prior|prior!=selecting){
                return Err("E_EVIDENCE: selection view shares original work or capture lineage with base reconstruction".into());
            }
        }
        if selecting{
            let id=count(&report["source"])?;
            let mut observed=false;
            for sample in &evidence.samples{
                b.charge(4,c)?;
                if sample.source==id&&sample.heldout&&sample.depth_camera.is_some(){observed=true;break;}
            }
            if !observed{
                // A signed interval explicitly cleared in the original depth
                // capture can falsify an alternate shell, even when no depth
                // pixel supplies a reliable fitted surface normal.
                for ray in &evidence.rays{
                    b.charge(4,c)?;
                    if ray.source==id&&ray.heldout&&ray.origin!=ray.end{observed=true;break;}
                }
            }
            if report["state"]!="source-asserted-measured"||!observed{
                return Err("E_EVIDENCE: selecting original needs measured first-hit depth or an explicit calibrated free-space interval".into());
            }
        }
    }
    drop(lineages);
    // Validate the retained held-out authority before mutating either
    // partition. A rejected split must leave the original bank intact.
    let mut retained_heldout=0usize;
    for sample in &evidence.samples{
        b.charge(4,c)?;
        if sample.heldout&&!ids.contains(&sample.source){
            retained_heldout=retained_heldout.checked_add(1).ok_or("E_LIMIT: retained original held-out count")?;
        }
    }
    if retained_heldout<p.minimum_heldout{
        return Err("E_EVIDENCE: selection cannot remove the required original base held-out support".into());
    }
    let mut selection=Evidence{samples:vec![],rays:vec![],reports:vec![]};
    evidence.samples.retain(|s|{if ids.contains(&s.source){selection.samples.push(s.clone());false}else{true}});
    evidence.rays.retain(|r|{if ids.contains(&r.source){selection.rays.push(r.clone());false}else{true}});
    evidence.reports.retain(|r|{if count(&r["source"]).is_ok_and(|i|ids.contains(&i)){selection.reports.push(r.clone());false}else{true}});
    Ok(selection)
}

struct Geometry{vertices:Vec<Point>,normals:Vec<Point>,volume:f64,pairs:usize}
fn validate(
    vertices:Vec<Point>,base:&[Point],faces:&[[usize;3]],domain:Domain,p:&Policy,b:&mut Budget,c:&AtomicBool,
)->Result<Option<Geometry>>{
    let mut normals=vec![[0.;3];vertices.len()];
    let mut volume=0.;
    let anchor=domain.origin;
    for face in faces{
        b.charge(64,c)?;
        let old=face.map(|i|base[i]);
        let current=face.map(|i|vertices[i]);
        let n=cross(sub(current[1],current[0]),sub(current[2],current[0]));
        let prior=cross(sub(old[1],old[0]),sub(old[2],old[0]));
        if norm(n)/domain.size/domain.size<=p.min_area||finite(dot(n,prior))?<=0.{return Ok(None);}
        let q=current.map(|v|sub(v,anchor));
        volume=finite(volume+dot(q[0],cross(q[1],q[2]))/6.)?;
        for &i in face{normals[i]=add(normals[i],n);}
    }
    if volume/domain.size/domain.size/domain.size<p.minimum_component_volume{return Ok(None);}
    for n in &mut normals{
        b.charge(16,c)?;
        let a=finite(norm(*n))?;
        if a==0.{return Ok(None);}
        *n=scale(*n,1./a);
    }
    let bv=Bvh::build(faces.len(),8,|i|Ok(faces[i].map(|v|vertices[v])),b,c)?;
    let result=bv.surface_intersections(faces,p.pairs,1,b,c);
    b.release(bv.resident_bytes());
    let(pairs,findings)=result?;
    if !findings.is_empty(){return Ok(None);}
    Ok(Some(Geometry{vertices,normals,volume,pairs}))
}

enum OriginalCheck{Compatible(Value),Contradicted,Unresolved}

fn original_checks(
    h:&Bvh,reference:Option<&Bvh>,retained_faces:Option<&[Option<usize>]>,evidence:&Evidence,
    domain:Domain,limit:f64,b:&mut Budget,c:&AtomicBool,
)->Result<OriginalCheck>{
    let mut rays=vec![];
    let mut uncertain=false;
    let mut max_error=0f64;
    let mut fit=0;
    for sample in &evidence.samples{
        b.charge(16,c)?;
        let Some(origin)=sample.depth_camera else{continue};
        let point=domain.world(sample.point)?;
        let sigma=finite(sample.sigma*domain.size)?;
        if !sample.heldout{
            // Preserve each already-supported frontmost fitting face, not
            // merely a point elsewhere within the same depth tolerance.
            if let Some(base)=reference{
                if let DepthHit::Exact{hit:prior,..}=checked_depth_hit(base,origin,point,sigma,limit,b,c)?{
                    match checked_depth_hit(h,origin,point,sigma,limit,b,c)?{
                        DepthHit::Exact{hit,..} if retained_faces.map_or(Some(hit.index),|faces|faces.get(hit.index).copied().flatten())==Some(prior.index)=>fit+=1,
                        DepthHit::Unresolved=>uncertain=true,
                        _=>return Ok(OriginalCheck::Contradicted),
                    }
                }
            }
            continue;
        }
        let error=match checked_depth_hit(h,origin,point,sigma,limit,b,c)?{
            DepthHit::Exact{error,..}=>error,
            DepthHit::Miss|DepthHit::Outside=>return Ok(OriginalCheck::Contradicted),
            DepthHit::Unresolved=>{uncertain=true;continue;}
        };
        max_error=max_error.max(error);
        b.reserve(768)?;
        rays.push(json!({"originalSourceIndex":sample.source,"originalPixel":sample.pixel,
            "cameraMetres":origin,"pointMetres":point,"coordinateSigmaMetres":sigma}));
    }
    let mut free=Vec::new();
    for ray in &evidence.rays{
        b.charge(16,c)?;
        let origin=domain.world(ray.origin)?;
        let end=domain.world(ray.end)?;
        match closed_free_interval(h,[origin,end],b,c)?{
            FreeInterval::Clear=>{}
            FreeInterval::Occupied=>return Ok(OriginalCheck::Contradicted),
            FreeInterval::Unresolved=>{uncertain=true;continue;}
        }
        b.reserve(768)?;
        free.push(json!({"originalSourceIndex":ray.source,"originalPixel":ray.pixel,"cameraMetres":origin,"endMetres":end}));
    }
    if uncertain{return Ok(OriginalCheck::Unresolved);}
    Ok(OriginalCheck::Compatible(json!({"originalHeldoutRays":rays,"maximumErrorSigma":limit,"observedMaximumErrorSigma":max_error,
        "retainedFirstHitFitFaces":fit,"verifiedOriginalFreeSpaceRays":evidence.rays.len(),"originalFreeSpaceRays":free})))
}

fn retain_selection_free_space(common:&mut Value,selection:&mut Value)->Result<()>{
    let rows=selection["originalFreeSpaceRays"].as_array_mut().ok_or("E_INVARIANT: selecting free-space witnesses")?;
    let count=rows.len();
    let retained=common["originalFreeSpaceRays"].as_array_mut().ok_or("E_INVARIANT: base free-space witnesses")?;
    retained.append(rows);
    let total=retained.len();
    common["verifiedOriginalFreeSpaceRays"]=json!(total);
    common["selectingOriginalFreeSpaceRays"]=json!(count);
    Ok(())
}

struct Support{centre:Point,inner:f64,outer:f64}
impl Support{
    fn weight(&self,point:Point)->Result<f64>{
        let r=finite(norm(sub(point,self.centre)))?;
        let u=((self.outer-r)/(self.outer-self.inner)).clamp(0.,1.);
        Ok(u*u*(3.-2.*u))
    }
}
enum Association{Offset(f64),Family(String),Generated(usize),Curvature(usize)}
enum Family{
    Harmonic(harmonic::Continuation),
    Curvature(curvature::Model),
    Scalar{support:Support,axis:Point},
    Vector{influence:Vec<Vec<(usize,f64)>>,support_count:usize,maximum:f64},
}
impl Family{
    fn vector(spec:&Value,baseline:&[Point],anchored:&[bool],domain:Domain,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if spec.as_object().is_none_or(|row|row.len()!=5){
            return Err("E_SCOPE: vector hidden hypotheses must bind exact regional support, alternatives and original selection".into());
        }
        let rows=array(&spec["supports"])?;
        let maximum=positive(&spec["maximumDisplacementMetres"])?;
        if rows.is_empty(){return Err("E_SCOPE: bounded regional hidden displacements".into());}
        b.reserve(u64::try_from(rows.len())?.checked_mul(96).ok_or("E_LIMIT: local vector supports")?)?;
        let mut supports=Vec::new();
        let mut unique=BTreeSet::new();
        for row in rows{
            b.charge(48,c)?;
            if row.as_object().is_none_or(|r|r.len()!=3){return Err("E_SCOPE: actual finite hidden region support".into());}
            let centre=vector(&row["centreMetres"])?;
            let inner=positive(&row["fullOffsetRadiusMetres"])?;
            let outer=positive(&row["fixedRimRadiusMetres"])?;
            if outer<=inner||domain.local(centre).iter().any(|x|!x.is_finite()||*x<=0.||*x>=1.)
                ||!unique.insert((centre.map(|x|if x==0.{0}else{x.to_bits()}),inner.to_bits(),outer.to_bits())){
                return Err("E_SCOPE: exact distinct registered local supports with a fixed rim".into());
            }
            supports.push(Support{centre,inner,outer});
        }
        b.reserve(u64::try_from(baseline.len())?.checked_mul(32).ok_or("E_LIMIT: sparse hidden vertex support table")?)?;
        let mut influence=Vec::with_capacity(baseline.len());
        let mut used=vec![false;supports.len()];
        for (point,fixed) in baseline.iter().zip(anchored){
            b.charge(16,c)?;
            let mut active=Vec::new();
            if !fixed{
                for (id,support) in supports.iter().enumerate(){
                    b.charge(32,c)?;
                    let value=support.weight(*point)?;
                    if value>0.{b.reserve(32)?;active.try_reserve_exact(1)?;active.push((id,value));used[id]=true;}
                }
            }
            influence.push(active);
        }
        if used.iter().any(|u|!*u){return Err("E_EVIDENCE: an enrolled local support reaches no unobserved mesh vertex".into());}
        Ok(Self::Vector{influence,support_count:supports.len(),maximum})
    }
}
pub(super) fn apply(
    extracted:&mut Value,spec:&Value,base_evidence:&Evidence,selection:&Evidence,domain:Domain,frame:&Value,
    p:&Policy,b:&mut Budget,c:&AtomicBool,
)->Result<Value>{
    if spec["schema"]==HIDDEN_TOPOLOGY_FAMILY||spec["schema"]==HIDDEN_CHANNEL_FAMILY||spec["schema"]==HIDDEN_CAVITY_FAMILY||spec["schema"]==HIDDEN_LAMINAR_FAMILY{return topology::apply(extracted,spec,base_evidence,selection,domain,frame,p,b,c);}
    b.with_live_scope(|b|{
        let component=&extracted["component"];
        let baseline_rows=array(&component["vertices"])?;
        let face_rows=array(&component["triangles"])?;
        let states=array(&component["reconstructionEvidence"]["faceState"])?;
        if states.len()!=face_rows.len(){return Err("E_INVARIANT: actual fitted face provenance".into());}
        let vector_mode=spec["schema"]==LOCAL_VECTOR_FAMILY;
        let harmonic_mode=spec["schema"]==HARMONIC_FAMILY;
        let curvature_mode=spec["schema"]==CURVATURE_FAMILY;
        let generated=harmonic_mode||curvature_mode;
        let schedule;
        let variants:&[Value]=if harmonic_mode{
            if spec.as_object().is_none_or(|v|v.len()!=7){
                return Err("E_EVIDENCE: exact signed local harmonic support and selection partition".into());
            }
            let maximum=count(&spec["maximumIterations"])?;
            if maximum==0{return Err("E_RANGE: positive bounded hidden continuation iteration count".into());}
            let mut rows=vec![json!(0)];
            let mut step=1usize;
            while step<maximum{
                b.charge(8,c)?;b.reserve(64)?;
                rows.push(json!(step));
                step=step.checked_mul(2).unwrap_or(maximum);
            }
            b.reserve(128)?;rows.push(json!(maximum));
            schedule=rows;
            &schedule[..]
        }else if curvature_mode{
            b.reserve(512)?;
            schedule=(0..=4).map(|level|json!(level)).collect();
            &schedule[..]
        }else{array(if vector_mode{&spec["alternatives"]}else{&spec["offsetsMetres"]})?};
        if variants.len()<2{return Err("E_SCOPE: distinct alternate hidden geometries".into());}
        let count_of=|n:usize| -> Result<u64> {Ok(u64::try_from(n)?)};
        let observed=base_evidence.samples.len().checked_add(selection.samples.len()).ok_or("E_LIMIT: actual combined hidden-completion observations")?;
        let extent=count_of(baseline_rows.len())?.checked_mul(384)
            .and_then(|v|v.checked_add(u64::try_from(face_rows.len()).ok()?.checked_mul(144)?))
            .and_then(|v|v.checked_add(u64::try_from(observed).ok()?.checked_mul(768)?))
            .ok_or("E_LIMIT: simultaneous hidden completion geometry and original ray witnesses")?;
        b.reserve(extent)?;
        let mut baseline=Vec::with_capacity(baseline_rows.len());
        let mut faces=Vec::with_capacity(face_rows.len());
        for v in baseline_rows{b.charge(16,c)?;baseline.push(vector(v)?);}
        let mut anchored=vec![false;baseline.len()];
        for (row,state) in face_rows.iter().zip(states){
            b.charge(32,c)?;
            let indices=array(row)?;
            if indices.len()!=3{return Err("E_INVARIANT: actual hidden solid triangle".into());}
            let face=[count(&indices[0])?,count(&indices[1])?,count(&indices[2])?];
            if face.iter().any(|&v|v>=baseline.len()){return Err("E_INVARIANT: actual hidden solid point ownership".into());}
            if state!="constructed-completion"{for &v in &face{anchored[v]=true;}}
            faces.push(face);
        }
        let mut family=if harmonic_mode{
            // The producer only consumes actual native mesh geometry and its
            // witnessed fitting-face mask. The selecting captures are not
            // inputs to this finite search, and never move the mesh.
            let Some(producer)=harmonic::Continuation::prepare(spec,&baseline,&faces,&anchored,domain,b,c)?else{
                return Ok(json!({"mode":"generated-harmonic-hidden-continuation","selectedCandidate":null,
                    "compatibleCount":0,"selectionAuthority":"unresolved","canonicalFact":false,
                    "reason":"no-active-hidden-region-with-connected-measured-boundary","recipe":spec,
                    "selectionCaptures":selection.reports,"candidateAlternatives":[]}));
            };
            Family::Harmonic(producer)
        }else if curvature_mode{
            let Some(producer)=curvature::prepare(spec,&baseline,&faces,&anchored,base_evidence,domain,p,b,c)?else{
                return Ok(json!({"mode":"generated-measured-curvature-hidden-continuation","selectedCandidate":null,
                    "compatibleCount":0,"selectionAuthority":"unresolved","canonicalFact":false,
                    "reason":"measured-curvature-or-distinct-original-support-not-identifiable","recipe":spec,
                    "selectionCaptures":selection.reports,"candidateAlternatives":[]}));
            };
            Family::Curvature(producer)
        }else if vector_mode{Family::vector(spec,&baseline,&anchored,domain,b,c)?}else{
            let support=Support{centre:vector(&spec["centreMetres"])?,inner:positive(&spec["fullOffsetRadiusMetres"])?,
                outer:positive(&spec["fixedRimRadiusMetres"])?};
            let direction=vector(&spec["wallDirection"])?;
            let length=finite(norm(direction))?;
            if support.outer<=support.inner||length<=0.||!(1./length).is_finite(){
                return Err("E_SCOPE: independent hidden wall offsets and a resolved local fixed rim".into());
            }
            Family::Scalar{support,axis:scale(direction,1./length)}
        };
        let mut weights=Vec::new();
        if let Family::Scalar{support,..}=&family{
            for (point,fixed) in baseline.iter().zip(&anchored){
                b.charge(32,c)?;weights.push(if *fixed{0.}else{support.weight(*point)?});
            }
            if weights.iter().all(|x|*x==0.){return Err("E_EVIDENCE: hidden wall scope moves no unobserved surface".into());}
        }
        let reference=Bvh::build(faces.len(),8,|i|Ok(faces[i].map(|j|baseline[j])),b,c)?;
        let limit=p.closed_heldout_first_hit_sigma.ok_or("E_EVIDENCE: missing original depth comparison grant")?;
        let assumption=if let Some(row)=spec.get("designAssumption"){
            if !selection.reports.is_empty()||row.as_object().is_none_or(|v|v.len()!=2){
                return Err("E_SCOPE: explicit design assumption cannot override a selection capture or imply original recovery".into());
            }
            Some((real(&row["offsetMetres"])?,label(&row["reason"],p)?))
        }else{None};
        let mut offsets=BTreeSet::new();
        let mut labels=BTreeSet::new();
        let mut seen_shapes=BTreeSet::new();
        let mut outcomes=Vec::new();
        let mut winner=None;
        let mut accepted=0usize;let mut unresolved_count=0usize;let mut generated_rejected=0usize;
        for row in variants{
            b.charge(48,c)?;
            let (id,raw_vectors)=match &mut family{
                Family::Harmonic(producer)=>{
                    let iteration=count(row)?;
                    producer.advance(iteration,&baseline,b,c)?;
                    (Association::Generated(iteration),None)
                },
                Family::Curvature(_)=>(Association::Curvature(count(row)?),None),
                Family::Scalar{..}=>{
                    let amount=real(row)?;
                    if !offsets.insert(if amount==0.{0}else{amount.to_bits()}){
                        return Err("E_SCOPE: duplicate physical hidden-wall hypothesis".into());
                    }
                    (Association::Offset(amount),None)
                },
                Family::Vector{support_count,..}=>{
                    if row.as_object().is_none_or(|r|r.len()!=2){
                        return Err("E_SCOPE: bind one actual local vector for every support".into());
                    }
                    let name=label(&row["id"],p)?;
                    if labels.contains(&name){return Err("E_SCOPE: duplicate hidden candidate identity".into());}
                    b.reserve(u64::try_from(name.len())?.checked_mul(4).and_then(|v|v.checked_add(192)).ok_or("E_LIMIT: candidate identities")?)?;
                    labels.insert(name.clone());
                    let values=array(&row["vectorsMetres"])?;
                    if values.len()!=*support_count{return Err("E_SCOPE: actual local support vector count".into());}
                    (Association::Family(name),Some(values))
                }
            };
            let mut distinct=true;
            let candidate=b.with_live_scope(|b|->Result<Option<(Geometry,OriginalCheck,OriginalCheck)>>{
                let mut vectors=Vec::new();
                if let Some(raw)=raw_vectors{
                    let Family::Vector{maximum,..}=&family else{return Err("E_INVARIANT: vector support candidate".into());};
                    b.reserve(u64::try_from(raw.len())?.checked_mul(32).ok_or("E_LIMIT: actual candidate vector table")?)?;
                    for v in raw{
                        b.charge(32,c)?;
                        let displacement=vector(v)?;
                        if finite(norm(displacement))? > *maximum{return Err("E_RANGE: a local hidden vector exceeds the physical displacement bound".into());}
                        vectors.push(displacement);
                    }
                }
                let mut vertices=Vec::with_capacity(baseline.len());
                let mut changed=false;
                let mut hash=Sha256::new();
                let mut in_domain=true;
                for (index,point) in baseline.iter().enumerate(){
                    b.charge(32,c)?;
                    let v=match (&family,&id){
                        (Family::Harmonic(producer),Association::Generated(_))=>producer.point(index),
                        (Family::Curvature(producer),Association::Curvature(level))=>producer.point(index,*point,*level,b,c)?,
                        (Family::Scalar{axis,..},Association::Offset(amount))=>{
                            let w=weights[index];
                            if w==0.||*amount==0.{*point}else{add(*point,scale(*axis,*amount*w))}
                        },
                        (Family::Vector{influence,maximum,..},Association::Family(_))=>{
                            let mut displacement=[0.;3];
                            for &(region,w) in &influence[index]{
                                b.charge(32,c)?;
                                displacement=add(displacement,scale(vectors[region],w));
                            }
                            if norm(displacement)>*maximum{in_domain=false;}
                            // Skip even adding zero to preserve the measured
                            // vertex's exact wire representation and signed zero.
                            if displacement==[0.;3]{*point}else{add(*point,displacement)}
                        },
                        _=>return Err("E_INVARIANT: actual hidden family candidate".into()),
                    };
                    changed|=v!=*point;
                    if v!=*point&&domain.local(v).iter().any(|v|!v.is_finite()||*v<=0.||*v>=1.){in_domain=false;}
                    if vector_mode||generated{
                        for x in v{hash.update((if x==0.{0}else{x.to_bits()}).to_le_bytes());}
                    }
                    vertices.push(v);
                }
                if let Association::Offset(amount)=&id{
                    if *amount!=0.&&!changed{return Err("E_RESOLUTION: distinct hidden offset rounds to identical geometry".into());}
                }else if !changed&&vectors.iter().any(|v|*v!=[0.;3]){
                    return Err("E_RESOLUTION: authored local displacement cancels or rounds to unchanged geometry".into());
                }
                if !in_domain{return Ok(None);}
                if vector_mode||generated{
                    let mut key=[0u8;32];
                    key.copy_from_slice(&hash.finalize());
                    if !seen_shapes.insert(key){
                        if generated{distinct=false;return Ok(None);}
                        return Err("E_RESOLUTION: separate hidden hypotheses realize identical actual vertices".into());
                    }
                }
                let Some(mesh)=validate(vertices,&baseline,&faces,domain,p,b,c)?else{return Ok(None);};
                let h=Bvh::build(faces.len(),8,|i|Ok(faces[i].map(|j|mesh.vertices[j])),b,c)?;
                let common=original_checks(&h,Some(&reference),None,base_evidence,domain,limit,b,c)?;
                if matches!(&common,OriginalCheck::Contradicted){return Ok(None);}
                let followup=original_checks(&h,None,None,selection,domain,limit,b,c)?;
                Ok(Some((mesh,common,followup)))
            })?;
            let mut receipt=match &id{Association::Offset(amount)=>json!({"offsetMetres":amount}),
                Association::Family(name)=>json!({"id":name}),
                Association::Generated(iteration)=>json!({"id":format!("harmonic:{iteration}"),"iterations":iteration}),
                Association::Curvature(level)=>json!({"id":format!("curvature:{level}/4"),"strength":*level as f64/4.})};
            b.reserve(384)?;
            let Some((mesh,common,followup))=candidate else{
                receipt["state"]=json!(if distinct{"incompatible-topology-or-base-originals"}else{"duplicate-realized-geometry"});
                outcomes.push(receipt);continue;
            };
            receipt["checkedPairCount"]=json!(mesh.pairs);
            receipt["worldSignedVolume"]=json!(mesh.volume);
            match (common,followup){
                (baseline,OriginalCheck::Contradicted)=>{
                    if generated&&matches!(baseline,OriginalCheck::Compatible(_)){generated_rejected+=1;}
                    receipt["state"]=json!("incompatible-selection-originals");
                }
                (OriginalCheck::Contradicted,_)=>{
                    receipt["state"]=json!("incompatible-base-originals");
                }
                (OriginalCheck::Unresolved,_)|(_,OriginalCheck::Unresolved)=>{
                    unresolved_count+=1;
                    receipt["state"]=json!("unresolved-original-comparison");
                }
                (OriginalCheck::Compatible(common),OriginalCheck::Compatible(followup))=>{
                    receipt["state"]=json!("compatible");
                    accepted+=1;
                    if let Some((exact,_))=&assumption{
                        if matches!(&id,Association::Offset(amount) if amount==exact){winner=Some((id,mesh,common,followup));}
                    }else if accepted==1{winner=Some((id,mesh,common,followup));}
                    else{winner=None;}
                }
            }
            outcomes.push(receipt);
        }
        if assumption.is_none()&&(unresolved_count!=0||generated&&generated_rejected==0){winner=None;}
        let mut selected_shells=None;
        let mut unmatched_shells=false;
        if let (Some((_,mesh,_,_)),Some(known))=(&winner,extracted["report"].get("orientedMaterialShells")){
            let expected=count(&known["shellCount"])?;
            let (summary,proof)=b.with_live_scope(|b|{
                let h=Bvh::build(faces.len(),8,|i|Ok(faces[i].map(|v|mesh.vertices[v])),b,c)?;
                observe_extracted_shells(&mesh.vertices,&faces,&h,expected,&[base_evidence,selection],domain,p,b,c)
            })?;
            unmatched_shells=summary["provisional"]==true||summary["laminarTopologyDigest"]!=known["laminarTopologyDigest"];
            if unmatched_shells{winner=None;}
            else{
                let n=crate::native_program::value_bytes(&summary,b.max_bytes.saturating_sub(b.live_bytes),0)?
                    .checked_add(crate::native_program::value_bytes(&proof,b.max_bytes.saturating_sub(b.live_bytes),0)?)
                    .ok_or("E_LIMIT: selected hidden geometric shell evidence")?;
                b.reserve(n)?;
                selected_shells=Some((summary,proof));
            }
        }
        if assumption.is_some()&&winner.is_none(){
            return Err("E_UNACCEPTED: declared design alternative is outside the actual compatible completion family".into());
        }
        let unique=if let Some((id,mesh,mut common,mut followup))=winner{
            let original=extracted["component"].as_object_mut().ok_or("E_INVARIANT: explicit completion component")?;
            original.insert("vertices".into(),json!(mesh.vertices));
            original.insert("normals".into(),json!(mesh.normals));
            match &id{
                Association::Offset(amount)=>{original.insert("hiddenCompletionOffsetMetres".into(),json!(amount));}
                Association::Family(name)=>{original.insert("hiddenCompletionCandidate".into(),json!(name));}
                Association::Generated(iteration)=>{original.insert("hiddenCompletionCandidate".into(),json!(format!("harmonic:{iteration}")));}
                Association::Curvature(level)=>{original.insert("hiddenCompletionCandidate".into(),json!(format!("curvature:{level}/4")));}
            }
            original.get_mut("reconstructionEvidence").ok_or("E_INVARIANT: actual completion face provenance")?["unobservedRegionAuthority"]=json!(if assumption.is_some(){"declared design assumption; not recovered original geometry"}
                    else{"selected bounded hypothesis; non-observed geometry is not a canonical fact"});
            if let Some((_,reason))=&assumption{
                let Association::Offset(amount)=&id else{return Err("E_INVARIANT: scalar design alternative".into());};
                original.insert("hiddenCompletionDesignAssumption".into(),json!({"offsetMetres":amount,"reason":reason,"isRecoveredOriginal":false}));
            }
            let rows=followup["originalHeldoutRays"].as_array_mut().ok_or("E_INVARIANT: selection depth ray witness")?;
            common["originalHeldoutRays"].as_array_mut().ok_or("E_INVARIANT: base depth ray witness")?.append(rows);
            retain_selection_free_space(&mut common,&mut followup)?;
            common["maximumFreeSpaceReadbackPairChecks"]=json!(p.pairs);
            if let Some((summary,mut proof))=selected_shells{
                common.as_object_mut().ok_or("E_INVARIANT: actual selected closed depth witness")?
                    .append(proof.as_object_mut().ok_or("E_INVARIANT: actual selected closed shell witness")?);
                extracted["report"]["orientedMaterialShells"]=summary;
            }
            extracted["closedDepthWitness"]=common;
            extracted["report"]["worldVolume"]=json!(mesh.volume);
            extracted["report"]["normalizedSignedVolume"]=json!(mesh.volume/domain.size/domain.size/domain.size);
            extracted["report"]["exactSelfIntersectionPairChecks"]=json!(mesh.pairs);
            extracted["report"]["selectedMeshOriginalEvidence"]=json!({"actualFirstHitRays":extracted["closedDepthWitness"]["originalHeldoutRays"].as_array().map(Vec::len),
                "heldoutUsedForFieldFit":false,"selectionWasRestrictedToDeclaredFamily":true,"baseFieldObservationsDescribeBaseline":true});
            Some(id)
        }else{None};
        let unresolved=unique.is_none();
        let mut study=json!({"compatibleCount":accepted,"unresolvedOriginalComparisons":unresolved_count,"selectionCaptures":selection.reports,"recipe":spec,
            "selectionAuthority":if unresolved{"unresolved"}else if assumption.is_some(){"explicit-design-assumption"}else if selection.samples.is_empty()&&selection.rays.is_empty(){"unique-under-original-base-and-geometry-constraints"}else{"bounded-original-selection-comparison"},
            "comparisonScope":"explicit candidate family only; compatible does not establish original ground truth",
            "canonicalFact":false,"unresolvedIndependentNestedWalls":unmatched_shells});
        if let Family::Harmonic(producer)=&family{
            study["mode"]=json!("generated-harmonic-hidden-continuation");
            study["selectedCandidate"]=json!(match unique{Some(Association::Generated(iteration))=>Some(format!("harmonic:{iteration}")),_=>None});
            study["candidateAlternatives"]=json!(outcomes);
            study["producer"]=producer.report();
            study["originallyContradictedAlternatives"]=json!(generated_rejected);
        }else if let Family::Curvature(producer)=&family{
            study["mode"]=json!("generated-measured-curvature-hidden-continuation");
            study["selectedCandidate"]=json!(match unique{Some(Association::Curvature(level))=>Some(format!("curvature:{level}/4")),_=>None});
            study["candidateAlternatives"]=json!(outcomes);
            study["producer"]=producer.report();
            study["originallyContradictedAlternatives"]=json!(generated_rejected);
        }else if vector_mode{
            study["mode"]=json!("local-vector-hidden-displacement-with-fixed-measured-faces");
            study["selectedCandidate"]=json!(match unique{Some(Association::Family(name))=>Some(name),_=>None});
            study["candidateAlternatives"]=json!(outcomes);
        }else{
            study["mode"]=json!("local-hidden-wall-offset-with-fixed-measured-faces");
            study["selectedOffsetMetres"]=json!(match unique{Some(Association::Offset(amount))=>Some(amount),_=>None});
            study["candidateOffsets"]=json!(outcomes);
        }
        Ok(study)
    })
}

#[cfg(test)]
mod future_hidden_completion_fixtures{
    use super::*;
    fn rectilinear_solid()->Value{
        // Bottom y/x face is independently measured; the four upper
        // corners form an initially hidden wall with two thickness options.
        json!({"component":{"vertices":[[0.2,0.2,0.2],[0.8,0.2,0.2],[0.8,0.8,0.2],[0.2,0.8,0.2],
                [0.2,0.2,0.8],[0.8,0.2,0.8],[0.8,0.8,0.8],[0.2,0.8,0.8]],
            "triangles":[[0,2,1],[0,3,2],[4,5,6],[4,6,7],[0,1,5],[0,5,4],
                [1,2,6],[1,6,5],[2,3,7],[2,7,6],[3,0,4],[3,4,7]],
            "reconstructionEvidence":{"faceState":(0..12).map(|i|if i<2{"measured-first-hit-fit"}else{"constructed-completion"}).collect::<Vec<_>>()}},
            "report":{}})
    }
    fn depth(source:usize,heldout:bool,camera:Point,point:Point)->Sample{
        Sample{source,pixel:7,point,depth_camera:Some(camera),sigma:0.0001,heldout,
            normal:[0.,0.,if camera[2]<point[2]{-1.}else{1.}],area:1.,weight:1.}
    }
    #[test]
    fn exact_hidden_alternatives_are_not_order_ranked_but_original_interior_resolves_one()->Result<()>{
        let domain=Domain{origin:[0.;3],size:1.};
        let spec=json!({"schema":"asterion.hidden-solid-completions/1","centreMetres":[0.5,0.5,0.8],
            "wallDirection":[0.,0.,1.],"fullOffsetRadiusMetres":0.45,"fixedRimRadiusMetres":0.56,
            "offsetsMetres":[0.,0.04],"selectionDepthSources":[]});
        let base=Evidence{samples:vec![depth(0,false,[0.4,0.5,-1.],[0.4,0.5,0.2]),
            depth(1,true,[0.4,0.5,-1.],[0.4,0.5,0.2])],rays:vec![],reports:vec![]};
        let mut selection=Evidence{samples:vec![],rays:vec![],reports:vec![]};
        let mut p=Policy::read(&tests::policy())?;p.closed_heldout_first_hit_sigma=Some(3.);
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<25);
        let original=rectilinear_solid();
        let mut ambiguous=original.clone();
        let unresolved=apply(&mut ambiguous,&spec,&base,&selection,domain,&json!("registered"),&p,&mut b,&c)?;
        assert_eq!(unresolved["compatibleCount"],2);
        assert!(unresolved["selectedOffsetMetres"].is_null());
        assert_eq!(ambiguous,original);
        // Truly independent ray uses the analytic upper-wall coordinate
        // from the fixture, not a value derived from emitted vertices.
        let mut chosen_spec=spec.clone();
        chosen_spec["designAssumption"]=json!({"offsetMetres":0.04,"reason":"deliberately thicker new design"});
        let mut chosen=original.clone();
        let authored=apply(&mut chosen,&chosen_spec,&base,&selection,domain,&json!("registered"),&p,&mut b,&c)?;
        assert_eq!(authored["selectionAuthority"],"explicit-design-assumption");
        assert_eq!(chosen["component"]["hiddenCompletionDesignAssumption"]["isRecoveredOriginal"],false);
        selection.samples.push(depth(2,true,[0.4,0.5,2.],[0.4,0.5,0.84]));
        let mut resolved=original.clone();
        let picked=apply(&mut resolved,&spec,&base,&selection,domain,&json!("registered"),&p,&mut b,&c)?;
        assert_eq!(picked["compatibleCount"],1);
        assert_eq!(picked["selectedOffsetMetres"],0.04);
        let a=array(&original["component"]["vertices"])?;
        let z=array(&resolved["component"]["vertices"])?;
        assert_eq!(a[..4],z[..4]);
        for v in &z[4..]{assert!((real(&v[2])?-0.84).abs()<2e-15);}
        assert_eq!(array(&resolved["closedDepthWitness"]["originalHeldoutRays"])?.len(),2);
        selection.samples[0]=depth(2,true,[0.4,0.5,2.],[0.4,0.5,0.86]);
        let mut contradicted=original.clone();
        let none=apply(&mut contradicted,&spec,&base,&selection,domain,&json!("registered"),&p,&mut b,&c)?;
        assert_eq!(none["compatibleCount"],0);
        assert!(none["selectedOffsetMetres"].is_null());
        assert_eq!(contradicted,original);
        assert!(apply(&mut contradicted,&spec,&base,&selection,domain,&json!("registered"),&p,&mut b,&AtomicBool::new(true)).is_err());
        Ok(())
    }

    #[test]
    fn one_compatible_wall_does_not_remove_an_unresolved_observed_alternative()->Result<()>{
        let mut original=rectilinear_solid();
        original["component"]["vertices"]=json!([[0.25,0.25,0.25],[0.75,0.25,0.25],[0.75,0.75,0.25],[0.25,0.75,0.25],
            [0.25,0.25,0.75],[0.75,0.25,0.75],[0.75,0.75,0.75],[0.25,0.75,0.75]]);
        let spec=json!({"schema":"asterion.hidden-solid-completions/1","centreMetres":[0.5,0.5,0.75],
            "wallDirection":[0.,0.,1.],"fullOffsetRadiusMetres":0.375,"fixedRimRadiusMetres":0.5,
            "offsetsMetres":[0.,0.125],"selectionDepthSources":[]});
        let domain=Domain{origin:[0.;3],size:1.};
        let base=Evidence{samples:vec![depth(0,false,[0.375,0.5,-0.5],[0.375,0.5,0.25]),
            depth(1,true,[0.375,0.5,-0.5],[0.375,0.5,0.25])],rays:vec![],reports:vec![]};
        let mut observed=depth(2,true,[0.375,0.5,1.5],[0.375,0.5,0.9375]);
        observed.sigma=0.1875;
        let mut selection=Evidence{samples:vec![observed],rays:vec![],reports:vec![]};
        let mut p=Policy::read(&tests::policy())?;p.closed_heldout_first_hit_sigma=Some(1.);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let mut kept=original.clone();
        let unresolved=apply(&mut kept,&spec,&base,&selection,domain,&json!("registered"),&p,&mut b,&c)?;
        assert_eq!(unresolved["compatibleCount"],1);
        assert_eq!(unresolved["unresolvedOriginalComparisons"],1);
        assert_eq!(unresolved["candidateOffsets"][0]["state"],"unresolved-original-comparison");
        assert_eq!(kept,original);
        selection.samples[0].sigma=0.18;
        let selected=apply(&mut kept,&spec,&base,&selection,domain,&json!("registered"),&p,&mut b,&c)?;
        assert_eq!(selected["selectedOffsetMetres"],0.125);
        assert_eq!(selected["unresolvedOriginalComparisons"],0);
        Ok(())
    }

    #[test]
    fn actual_measured_collar_and_separate_original_select_a_generated_shape()->Result<()>{
        let mut original=rectilinear_solid();
        original["component"]["vertices"]=json!([[0.25,0.25,0.25],[0.75,0.25,0.25],[0.75,0.75,0.25],[0.25,0.75,0.25],
            [0.25,0.25,0.75],[0.75,0.25,0.75],[0.75,0.75,0.75],[0.25,0.75,0.75]]);
        let spec=json!({"schema":HARMONIC_FAMILY,"centreMetres":[0.5,0.5,0.75],
            "fullOffsetRadiusMetres":0.375,"fixedRimRadiusMetres":0.5,"maximumDisplacementMetres":0.3,
            "maximumIterations":1,"selectionDepthSources":[2]});
        let domain=Domain{origin:[0.;3],size:1.};
        let base=Evidence{samples:vec![depth(0,false,[0.375,0.5,-0.5],[0.375,0.5,0.25]),
            depth(1,true,[0.375,0.5,-0.5],[0.375,0.5,0.25])],rays:vec![],reports:vec![]};
        // The analytic point at the diagonal midpoint has z=0.65: its two
        // diagonal endpoints each see two fixed lower and three upper
        // neighbours. Do not query a proposed mesh to construct this original.
        let mut observed=depth(2,true,[0.5,0.5,1.5],[0.5,0.5,0.65]);
        observed.sigma=0.001;
        let mut selection=Evidence{samples:vec![observed],rays:vec![],reports:vec![]};
        let mut p=Policy::read(&tests::policy())?;p.closed_heldout_first_hit_sigma=Some(1.);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let mut cold_spec=spec.clone();
        cold_spec["selectionDepthSources"]=json!([]);
        let mut cold=original.clone();
        let provisional=apply(&mut cold,&cold_spec,&base,&Evidence{samples:vec![],rays:vec![],reports:vec![]},
            domain,&json!("registered"),&p,&mut b,&c)?;
        assert_eq!(cold,original);
        assert_eq!(provisional["compatibleCount"],2);
        assert!(!resolved(&provisional));
        let mut actual=original.clone();
        let selected=apply(&mut actual,&spec,&base,&selection,domain,&json!("registered"),&p,&mut b,&c)?;
        assert_eq!(selected["producer"],provisional["producer"]);
        assert_eq!(selected["selectedCandidate"],"harmonic:1");
        assert_eq!(selected["originallyContradictedAlternatives"],1);
        assert_eq!(selected["producer"]["selectionOriginalsUsedForProposal"],false);
        assert_eq!(selected["canonicalFact"],false);
        assert_eq!(array(&actual["component"]["vertices"])?[..4],array(&original["component"]["vertices"])?[..4]);
        assert_ne!(actual["component"]["vertices"],original["component"]["vertices"]);
        // Too broad an original certifies both alternatives, not authority to
        // rank them by greater smoothness or by native iteration count.
        selection.samples[0].sigma=0.2;
        let mut ambiguous=original.clone();
        let study=apply(&mut ambiguous,&spec,&base,&selection,domain,&json!("registered"),&p,&mut b,&c)?;
        assert_eq!(study["compatibleCount"],2);assert!(!resolved(&study));assert_eq!(ambiguous,original);
        let mut without_collar=original.clone();
        without_collar["component"]["reconstructionEvidence"]["faceState"]=json!(vec!["constructed-completion";12]);
        let before=without_collar.clone();
        let study=apply(&mut without_collar,&spec,&base,&selection,domain,&json!("registered"),&p,&mut b,&c)?;
        assert_eq!(study["reason"],"no-active-hidden-region-with-connected-measured-boundary");
        assert_eq!(without_collar,before);
        Ok(())
    }

    #[test]
    fn measured_curvature_candidates_only_commit_with_a_distinguishing_original()->Result<()>{
        let mut actual=rectilinear_solid();
        let mut vertices=actual["component"]["vertices"].as_array().unwrap().clone();
        vertices.push(json!([0.5,0.5,0.75]));
        actual["component"]["vertices"]=json!(vertices);
        actual["component"]["triangles"]=json!([[0,2,1],[0,3,2],[4,5,8],[5,6,8],[6,7,8],[7,4,8],
            [0,1,5],[0,5,4],[1,2,6],[1,6,5],[2,3,7],[2,7,6],[3,0,4],[3,4,7]]);
        actual["component"]["reconstructionEvidence"]["faceState"]=json!((0..14).map(|i|if (2..6).contains(&i){
            "constructed-completion"}else{"measured-first-hit-fit"}).collect::<Vec<_>>());
        let baseline=actual.clone();
        let domain=Domain{origin:[0.;3],size:1.};
        let spec=json!({"schema":CURVATURE_FAMILY,"centreMetres":[0.5,0.5,0.8],"fullOffsetRadiusMetres":0.15,
            "fixedRimRadiusMetres":0.46,"maximumDisplacementMetres":0.075,"minimumFitSamples":8,"maximumFitSamples":32,
            "maximumFitResidualMetres":0.005,"minimumNormalCosine":0.95,"minimumPivotRatio":1e-10,"selectionDepthSources":[3]});
        let mut rows=vec![depth(2,true,[0.39,0.47,-0.9],[0.39,0.47,0.2])];
        for (i,[x,y]) in [[0.2,0.23],[0.2,0.41],[0.2,0.61],[0.2,0.75],[0.8,0.23],[0.8,0.41],[0.8,0.62],[0.8,0.75],
            [0.23,0.2],[0.41,0.2],[0.61,0.2],[0.75,0.2],[0.23,0.8],[0.41,0.8],[0.62,0.8],[0.75,0.8]].into_iter().enumerate(){
            let mut observed=depth(i%2,false,[x,y,1.55+i as f64*0.001],[x,y,0.8]);
            observed.pixel=i;rows.push(observed);
        }
        let reports=(0..2).map(|i|json!({"source":i,"partition":"fit","state":"source-asserted-measured",
            "sourceGroup":format!("visible-group-{i}"),"sha256":(["a","b"][i].repeat(64)),
            "independentCaptureScope":{"sourceWork":format!("separate-visible-work-{i}"),"captureLineage":[format!("capture-{i}")]}})).collect();
        let base=Evidence{samples:rows,rays:vec![],reports};
        let mut p=Policy::read(&tests::policy())?;p.closed_heldout_first_hit_sigma=Some(1.);
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(1<<26,1<<28);
        let witness=depth(3,true,[0.515,0.488,1.65],[0.515,0.488,0.80]);
        let mut selection=Evidence{samples:vec![witness],rays:vec![],reports:vec![]};
        let selected=apply(&mut actual,&spec,&base,&selection,domain,&json!("registered"),&p,&mut budget,&cancel)?;
        assert_eq!(selected["selectedCandidate"],"curvature:4/4");
        assert_eq!(selected["originallyContradictedAlternatives"],4);
        assert!(resolved(&selected));
        assert_eq!(actual["component"]["vertices"].as_array().unwrap()[..8],vertices[..8]);
        assert!((real(&actual["component"]["vertices"][8][2])?-0.8).abs()<1e-9);
        selection.samples[0].sigma=0.08;
        let mut uncertain=baseline.clone();
        let study=apply(&mut uncertain,&spec,&base,&selection,domain,&json!("registered"),&p,&mut budget,&cancel)?;
        assert_eq!(study["producer"],selected["producer"]);
        assert_eq!(uncertain,baseline);
        assert!(!resolved(&study));
        Ok(())
    }

    #[test]
    fn original_interior_rays_distinguish_nonuniform_hidden_shapes_and_keep_measured_front()->Result<()>{
        let original=rectilinear_solid();
        let domain=Domain{origin:[0.;3],size:1.};
        let spec=json!({"schema":LOCAL_VECTOR_FAMILY,"supports":[
            {"centreMetres":[0.2,0.5,0.8],"fullOffsetRadiusMetres":0.31,"fixedRimRadiusMetres":0.37},
            {"centreMetres":[0.8,0.5,0.8],"fullOffsetRadiusMetres":0.31,"fixedRimRadiusMetres":0.37}],
            "maximumDisplacementMetres":0.08,"selectionDepthSources":[],
            "alternatives":[
                {"id":"baseline","vectorsMetres":[[0.,0.,0.],[0.,0.,0.]]},
                {"id":"left-only","vectorsMetres":[[0.,0.,0.04],[0.,0.,0.]]},
                {"id":"right-only","vectorsMetres":[[0.,0.,0.],[0.,0.,-0.03]]},
                {"id":"both","vectorsMetres":[[0.,0.,0.04],[0.,0.,-0.03]]}
            ]});
        let base=Evidence{samples:vec![depth(0,false,[0.42,0.48,-1.],[0.42,0.48,0.2]),
            depth(1,true,[0.42,0.48,-1.],[0.42,0.48,0.2])],rays:vec![],reports:vec![]};
        let mut independent=Evidence{samples:vec![],rays:vec![],reports:vec![]};
        let mut p=Policy::read(&tests::policy())?;p.closed_heldout_first_hit_sigma=Some(3.);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let mut ambiguous=original.clone();
        let no_observation=apply(&mut ambiguous,&spec,&base,&independent,domain,&json!("registered"),&p,&mut b,&c)?;
        assert_eq!(no_observation["compatibleCount"],4);
        assert!(!resolved(&no_observation));assert_eq!(ambiguous,original);
        // Analytic external witness: the two offset edges make an affine z
        // plane. Do not query any candidate geometry to derive these depths.
        for (x,y) in [(0.36,0.35),(0.64,0.4)]{
            let z=0.84-(x-0.2)*0.07/0.6;
            independent.samples.push(depth(2,true,[x,y,2.],[x,y,z]));
        }
        let mut actual=original.clone();
        let study=apply(&mut actual,&spec,&base,&independent,domain,&json!("registered"),&p,&mut b,&c)?;
        assert!(resolved(&study));
        assert_eq!(study["selectedCandidate"],"both");
        assert_eq!(study["compatibleCount"],1);
        assert_eq!(study["selectionAuthority"],"bounded-original-selection-comparison");
        let points=array(&actual["component"]["vertices"])?;
        assert_eq!(points[..4],array(&original["component"]["vertices"])?[..4]);
        for (index,expected) in [(4,0.84),(5,0.77),(6,0.77),(7,0.84)]{
            assert!((real(&points[index][2])?-expected).abs()<2e-15);
        }
        assert_eq!(array(&actual["closedDepthWitness"]["originalHeldoutRays"])?.len(),3);
        let mut overlapping=spec.clone();
        overlapping["supports"][1]=json!({"centreMetres":[0.2,0.5,0.8],
            "fullOffsetRadiusMetres":0.32,"fixedRimRadiusMetres":0.38});
        overlapping["alternatives"][2]["vectorsMetres"][1]=json!([0.,0.,0.04]);
        assert!(apply(&mut original.clone(),&overlapping,&base,&independent,domain,&json!("registered"),&p,&mut b,&c)
            .unwrap_err().to_string().contains("identical actual vertices"));
        Ok(())
    }

    #[test]
    fn shared_original_work_cannot_select_a_hidden_wall_hypothesis()->Result<()>{
        let mut p=Policy::read(&tests::policy())?;
        p.closed_heldout_first_hit_sigma=Some(3.);p.minimum_heldout=1;
        let desc=|id:usize,work:&str|json!({"source":id,"partition":"heldout","state":"source-asserted-measured","sourceGroup":format!("source:{id}"),
            "independentCaptureScope":{"sourceWork":work,"captureLineage":[format!("capture:{id}")] }});
        let mut e=Evidence{samples:vec![depth(0,true,[0.,0.,-1.],[0.,0.,0.2]),depth(1,true,[0.,0.,2.],[0.,0.,0.8])],
            rays:vec![],reports:vec![desc(0,"same"),desc(1,"same")]};
        let spec=json!({"schema":"asterion.hidden-solid-completions/1","selectionDepthSources":[1]});
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<25);
        match split(&mut e,&spec,&p,&mut b,&c){
            Err(e)=>assert!(e.to_string().contains("shares original work or capture lineage"),"{e}"),
            Ok(_)=>panic!("dependent original must not be used for selection"),
        }
        e.reports[1]=desc(1,"different");
        // Separate negative case: independence cannot stand in for measurement.
        e.reports[1]["state"]=json!("owned-inferred");
        match split(&mut e,&spec,&p,&mut b,&c){
            Err(e)=>assert!(e.to_string().contains("needs measured first-hit depth"),"{e}"),
            Ok(_)=>panic!("inferred depth must not authorize selection"),
        }
        e.reports[1]=desc(1,"different");
        p.minimum_heldout=2;
        match split(&mut e,&spec,&p,&mut b,&c){
            Err(e)=>assert!(e.to_string().contains("cannot remove the required original base held-out support"),"{e}"),
            Ok(_)=>panic!("selection must preserve base authority"),
        }
        assert_eq!(e.samples.iter().map(|s|s.source).collect::<Vec<_>>(),vec![0,1]);
        assert_eq!(e.reports.len(),2);
        p.minimum_heldout=1;
        let selected=split(&mut e,&spec,&p,&mut b,&c)?;
        assert_eq!(selected.samples[0].source,1);
        assert_eq!(e.samples[0].source,0);
        Ok(())
    }
}
