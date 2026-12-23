//! Source-bound weighted screened Poisson solid reconstruction.
//!
//! The file owns the component choice, source scope, numerical tolerances and
//! uncertainty policy. This kernel back-projects actual decoded depth values,
//! solves the stated gradient-plus-sample objective on a balanced adaptive
//! octree and extracts an editable explicit surface. It does not infer that an
//! external source's asserted calibration or identity is canonical truth.
//! Mathematical objective: Kazhdan & Hoppe, Screened Poisson Surface
//! Reconstruction, https://hhoppe.com/proj/screenedpoisson/ . The discretization
//! here is conforming piecewise-linear tetrahedral FEM over the octree, with
//! sparse Galerkin aggregation multigrid; no TSDF is substituted for the solve.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
#[path="owned_poisson_tree.rs"]mod tree;
#[path="owned_poisson_solve.rs"]mod solve;
#[path="owned_poisson_extract.rs"]mod extract;
#[path="owned_poisson_completion.rs"]mod completion;
#[path="owned_poisson_depth.rs"]mod depth;
#[path="owned_poisson_capture_color.rs"]pub(crate) mod capture_color;
#[path="owned_poisson_bearing.rs"]pub(crate) mod bearing;
#[path="owned_poisson_direct_plan.rs"]pub(crate) mod direct_plan;
#[path="owned_poisson_task.rs"]pub(crate) mod task;
#[path="owned_poisson_frame.rs"]mod frame_registration;
#[path="owned_poisson_open_patch.rs"]mod open_patch;
#[path="owned_registered_chart.rs"]pub(crate) mod registered_chart;
#[path="owned_character_bare_overlay.rs"]pub(crate) mod registered_overlay;
pub use depth::conditioning;
pub(crate) use open_patch::{observe_reopened as observe_reopened_open_depth,
    observe_reopened_texture as observe_reopened_open_depth_texture};
#[cfg(test)]#[path="owned_poisson_tests.rs"]mod tests;
type Point=[f64;3];
fn array(v:&Value)->Result<&Vec<Value>>{v.as_array().ok_or_else(||"E_TYPE: actual Poisson evidence array".into())}
fn real(v:&Value)->Result<f64>{let x=v.as_f64().filter(|x|x.is_finite()).ok_or("E_TYPE: finite Poisson scalar")?;
    if v.as_i64().is_some_and(|n|x as i128!=n as i128)||v.as_u64().is_some_and(|n|x as i128!=n as i128){return Err("E_NUMERIC: inexact Poisson integer conversion".into());}Ok(x)}
fn count(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: actual Poisson extent")?)?)}
fn positive(v:&Value)->Result<f64>{let x=real(v)?;if x<=0.{return Err("E_TYPE: positive Poisson policy".into());}Ok(x)}
fn vector<const N:usize>(v:&Value)->Result<[f64;N]>{let row=array(v)?;if row.len()!=N{return Err("E_TYPE: Poisson vector extent".into());}let mut out=[0.;N];for(i,x)in row.iter().enumerate(){out[i]=real(x)?;}Ok(out)}
fn add(a:Point,z:Point)->Point{std::array::from_fn(|i|a[i]+z[i])}
fn sub(a:Point,z:Point)->Point{std::array::from_fn(|i|a[i]-z[i])}
fn scale(a:Point,s:f64)->Point{a.map(|x|x*s)}
fn dot(a:Point,z:Point)->f64{(0..3).map(|i|a[i]*z[i]).sum()}
fn cross(a:Point,z:Point)->Point{[a[1]*z[2]-a[2]*z[1],a[2]*z[0]-a[0]*z[2],a[0]*z[1]-a[1]*z[0]]}
fn norm(a:Point)->f64{a[0].hypot(a[1]).hypot(a[2])}
fn finite(x:f64)->Result<f64>{if x.is_finite(){Ok(x)}else{Err("E_NUMERIC: screened Poisson arithmetic overflow".into())}}
fn label(v:&Value,p:&Policy)->Result<String>{Ok(v.as_str().filter(|x|!x.is_empty()&&x.len()<=p.label_bytes).ok_or("E_TYPE: bounded actual source/component identity")?.into())}
fn digest(v:&Value)->Result<&str>{v.as_str().filter(|s|s.len()==64&&s.bytes().all(|b|b.is_ascii_digit()||(b'a'..=b'f').contains(&b))).ok_or_else(||"E_EVIDENCE: actual decoded source SHA-256".into())}

#[derive(Clone)]struct Policy{
    sources:usize,pixels:usize,samples:usize,components:usize,cells:usize,nodes:usize,tetrahedra:usize,nonzeros:usize,stencil:usize,
    vertices:usize,faces:usize,pairs:usize,support:usize,free_cells:usize,depth:u8,minimum_depth:u8,balance:usize,
    iterations:usize,levels:usize,smoothing:usize,coarse_sweeps:usize,label_bytes:usize,holdout_stride:usize,minimum_fit:usize,minimum_heldout:usize,
    iso:f64,screen:f64,support_scale:f64,resolution_sigma:f64,normal_scale:f64,residual:f64,absolute_residual:f64,
    fit_rms:f64,heldout_rms:f64,min_confidence:f64,min_normal:f64,max_depth_jump:f64,min_depth:f64,min_area:f64,
    rank:f64,barycentric:f64,free_sigma:f64,maximum_sigma:f64,field_separation:f64,minimum_component_volume:f64,explicit_depth_partition:bool,closed_heldout_first_hit_sigma:Option<f64>,
}
impl Policy{
    fn read(v:&Value)->Result<Self>{let p=Self{
        sources:count(&v["maximumSources"])?,pixels:count(&v["maximumDepthPixels"])?,samples:count(&v["maximumSamples"])?,components:count(&v["maximumComponents"])?,
        cells:count(&v["maximumCells"])?,nodes:count(&v["maximumNodes"])?,tetrahedra:count(&v["maximumTetrahedra"])?,nonzeros:count(&v["maximumNonzeros"])?,stencil:count(&v["maximumStencil"])?,
        vertices:count(&v["maximumVertices"])?,faces:count(&v["maximumFaces"])?,pairs:count(&v["maximumPairChecks"])?,support:count(&v["maximumSupportLeaves"])?,free_cells:count(&v["maximumFreeCells"])?,
        depth:u8::try_from(count(&v["maximumDepth"])?)?,minimum_depth:u8::try_from(count(&v["minimumDepth"])?)?,balance:count(&v["maximumBalancePasses"])?,
        iterations:count(&v["maximumIterations"])?,levels:count(&v["maximumLevels"])?,smoothing:count(&v["smoothingSweeps"])?,coarse_sweeps:count(&v["coarseSweeps"])?,
        label_bytes:count(&v["maximumLabelBytes"])?,holdout_stride:count(&v["holdoutStride"])?,minimum_fit:count(&v["minimumFittingSamples"])?,minimum_heldout:count(&v["minimumHeldoutSamples"])?,
        iso:positive(&v["isovalue"])?,screen:positive(&v["screeningWeight"])?,support_scale:positive(&v["normalSupportScale"])?,resolution_sigma:positive(&v["resolutionSigmaScale"])?,normal_scale:positive(&v["normalFieldScale"])?,
        residual:positive(&v["relativeResidualTolerance"])?,absolute_residual:positive(&v["absoluteResidualTolerance"])?,fit_rms:positive(&v["maximumFitPotentialRms"])?,heldout_rms:positive(&v["maximumHeldoutPotentialRms"])?,
        min_confidence:positive(&v["minimumConfidence"])?,min_normal:positive(&v["minimumFacingCosine"])?,max_depth_jump:positive(&v["maximumRelativeDepthJump"])?,min_depth:positive(&v["minimumPositiveDepth"])?,min_area:positive(&v["minimumDoubleArea"])?,
        rank:positive(&v["cameraRankTolerance"])?,barycentric:positive(&v["barycentricTolerance"])?,free_sigma:positive(&v["freeSpaceSigmaMargin"])?,maximum_sigma:positive(&v["maximumNormalizedSigma"])?,
        field_separation:positive(&v["minimumIsovalueSeparation"])?,minimum_component_volume:positive(&v["minimumComponentVolume"])?,
        explicit_depth_partition:v.get("requireExplicitDepthPartition").map(|v|v.as_bool().ok_or("E_SCOPE: typed original depth partition policy")).transpose()?.unwrap_or(false),
        closed_heldout_first_hit_sigma:v.get("maximumClosedHeldoutFirstHitSigma").map(positive).transpose()?,};
        if [p.sources,p.pixels,p.samples,p.components,p.cells,p.nodes,p.tetrahedra,p.nonzeros,p.stencil,p.vertices,p.faces,p.pairs,p.support,p.free_cells,p.balance,p.iterations,p.levels,p.smoothing,p.coarse_sweeps,p.label_bytes,p.minimum_fit].contains(&0)
            ||p.closed_heldout_first_hit_sigma.is_some()&&(!p.explicit_depth_partition||p.minimum_heldout==0)
            ||p.depth==0||p.depth>20||p.minimum_depth>p.depth||p.holdout_stride<2||p.iso>=1.||p.min_confidence>1.||p.min_normal>1.||p.rank>=1.||p.barycentric>=0.01||p.residual>=1.||p.field_separation>=p.iso{
            return Err("E_TYPE: complete bounded screened Poisson policy".into());}Ok(p)
    }
    fn workspace(&self,input:u64)->Result<u64>{
        let levels=u64::try_from(self.levels)?;
        [(self.samples,4096u64),(self.cells,2048),(self.nodes,2048),(self.tetrahedra,512),(self.vertices,2048),(self.faces,1536)]
            .into_iter().try_fold(input.checked_mul(4).ok_or("E_LIMIT: Poisson input copies")?,|a,(n,w)|a.checked_add((n as u64).checked_mul(w).ok_or("E_LIMIT: Poisson workspace")?).ok_or("E_LIMIT: Poisson workspace"))?
            .checked_add((self.nonzeros as u64).checked_mul(128).and_then(|n|n.checked_mul(levels)).ok_or("E_LIMIT: multigrid hierarchy workspace")?)
            .and_then(|n|n.checked_add((self.nodes as u64).checked_mul(levels)?.checked_mul(192)?)).and_then(|n|n.checked_add(4<<20)).ok_or_else(||"E_LIMIT: complete screened Poisson workspace".into())
    }
}
#[derive(Clone)]struct Sample{point:Point,depth_camera:Option<Point>,normal:Point,area:f64,sigma:f64,weight:f64,source:usize,pixel:usize,heldout:bool}
#[derive(Clone)]struct Ray{origin:Point,end:Point,source:usize,pixel:usize,heldout:bool}
struct Evidence{samples:Vec<Sample>,rays:Vec<Ray>,reports:Vec<Value>}
#[derive(Clone,Copy)]struct Domain{origin:Point,size:f64}
impl Domain{
    fn read(v:&Value)->Result<Self>{let out=Self{origin:vector(&v["origin"])?,size:positive(&v["size"])?};
        if out.origin.iter().any(|x|!(*x+out.size).is_finite()||*x+out.size==*x){return Err("E_RANGE: resolvable actual reconstruction domain".into());}Ok(out)}
    fn local(&self,v:Point)->Point{scale(sub(v,self.origin),1./self.size)}
    fn world(&self,v:Point)->Result<Point>{let p=add(self.origin,scale(v,self.size));if p.iter().any(|x|!x.is_finite()){return Err("E_NUMERIC: actual explicit surface coordinate".into());}Ok(p)}
}
fn inverse(a:[Point;3],p:&Policy)->Result<[Point;3]>{inverse_with_rank(a,p.rank)}
fn inverse_with_rank(a:[Point;3],rank:f64)->Result<[Point;3]>{let s=a.iter().flat_map(|r|r.iter()).fold(0f64,|x,v|x.max(v.abs()));if s==0.{return Err("E_CAMERA: singular depth projection".into());}
    let a=a.map(|r|scale(r,1./s));let determinant=dot(a[0],cross(a[1],a[2]));if !determinant.is_finite()||determinant.abs()<=rank{return Err("E_CAMERA: depth backprojection requires a resolved perspective camera".into());}
    let columns=[cross(a[1],a[2]),cross(a[2],a[0]),cross(a[0],a[1])];let out=std::array::from_fn(|i|std::array::from_fn(|j|columns[j][i]/determinant/s));
    Ok(out)
}
fn mul(a:[Point;3],x:Point)->Point{a.map(|r|dot(r,x))}

#[derive(Clone,Copy)]
struct Partitions{explicit:bool}
fn original_depth_label<'a>(value:&'a Value,p:&Policy)->Result<&'a str>{
    value.as_str().filter(|s|!s.is_empty()&&s.len()<=p.label_bytes)
        .ok_or_else(||"E_EVIDENCE: actual original depth acquisition identities".into())
}
fn admit_depth_identity<'a>(declarations:&mut BTreeMap<(u8,&'a str),bool>,kind:u8,identity:&'a str,heldout:bool,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(32,c)?;b.reserve(192)?;
    if declarations.insert((kind,identity),heldout).is_some_and(|prior|prior!=heldout){
        return Err("E_EVIDENCE: an original depth work, group or capture lineage crosses the independent partition".into());
    }
    Ok(())
}
fn admitted_depth_partitions(sources:&[Value],p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<(Partitions,Vec<bool>)>{
    if sources.len()>p.sources{return Err("E_LIMIT: actual original depth capture count".into());}
    let explicit=p.explicit_depth_partition||sources.iter().any(|row|row["value"].get("independentPartition").is_some());
    let roles=b.with_live_scope(|b|->Result<Vec<bool>>{
        b.reserve(u64::try_from(sources.len())?.checked_mul(384).ok_or("E_LIMIT: actual independent depth source roster")?)?;
        let mut declarations=BTreeMap::<(u8,&str),bool>::new();let mut originals=BTreeSet::new();let mut roles=Vec::new();
        for (index,row) in sources.iter().enumerate(){
            b.charge(96,c)?;
            let source=&row["value"];
            if source["schema"]!="asterion.depth-observations/1"||!originals.insert(digest(&row["sha256"])?){
                return Err("E_EVIDENCE: each fitting or heldout depth view must be an actual distinct original".into());
            }
            let partition=&source["independentPartition"];
            let heldout=if explicit{
                if partition["schema"]!="asterion.depth-independent-partition/1"||partition.as_object().is_none_or(|m|m.len()!=4){
                    return Err("E_EVIDENCE: no positional split mixed with actual signed original depth partitions".into());
                }
                match partition["role"].as_str(){Some("fit")=>false,Some("heldout")=>true,
                    _=>return Err("E_EVIDENCE: actual original fit or heldout depth role".into())}
            }else{index%p.holdout_stride==p.holdout_stride-1};
            if heldout&&source["measurementState"]!="source-asserted-measured"{
                return Err("E_EVIDENCE: generated or inferred depth cannot be an independent original heldout view".into());
            }
            // IDs are scoped by kind and cannot cross the admitted
            // independent fit/evaluation boundary on any source index.
            admit_depth_identity(&mut declarations,0,original_depth_label(&source["sourceGroup"],p)?,heldout,b,c)?;
            if explicit{
                admit_depth_identity(&mut declarations,1,original_depth_label(&partition["sourceWork"],p)?,heldout,b,c)?;
                let captures=partition["captureLineage"].as_array().filter(|v|!v.is_empty())
                    .ok_or("E_EVIDENCE: actual immutable original depth capture lineage")?;
                let mut unique=BTreeSet::new();
                for member in captures{
                    let id=original_depth_label(member,p)?;
                    if !unique.insert(id){return Err("E_EVIDENCE: original depth capture lineage repeats an identity".into());}
                    admit_depth_identity(&mut declarations,2,id,heldout,b,c)?;
                }
            }
            roles.push(heldout);
        }
        Ok(roles)
    })?;
    b.reserve(u64::try_from(roles.capacity())?.checked_add(64).ok_or("E_LIMIT: retained actual depth role catalog")?)?;
    Ok((Partitions{explicit},roles))
}
#[cfg(test)]
fn evidence(selected:&Value,sources:&Value,domain:Domain,p:&Policy,one_sided_signal:Option<f64>,b:&mut Budget,c:&AtomicBool)->Result<Evidence>{
    let sources=array(sources)?;
    let admitted=admitted_depth_partitions(sources,p,b,c)?;
    selected_evidence(selected,sources,domain,p,one_sided_signal,&admitted,&Value::Null,b,c)
}

fn selected_evidence(selected:&Value,sources:&[Value],domain:Domain,p:&Policy,one_sided_signal:Option<f64>,
    admitted:&(Partitions,Vec<bool>),protection:&Value,b:&mut Budget,c:&AtomicBool)->Result<Evidence>{
    let selected=array(selected)?;
    if selected.is_empty()||selected.len()>p.sources||sources.len()>p.sources||admitted.1.len()!=sources.len(){
        return Err("E_EVIDENCE: bounded original depth source set".into());
    }
    let (partition,roles)=admitted;
    let (extra,extra_bytes)=direct_plan::extra_protection(protection,sources,p,b,c)?;
    let mut calibration_protected=BTreeSet::new();
    if sources.iter().any(|source|source.get("frameRegistration").is_some_and(|x|!x.is_null())){
        for id in &extra{
            b.charge(32,c)?;b.reserve(112)?;calibration_protected.insert(id.as_str());
        }
        // A registered camera cannot use *any* enrolled reconstruction
        // original (including a heldout view outside this component)
        // as its independent world reference or via a shared lineage.
        for source in sources{
            let depth=&source["value"];let source_partition=&depth["independentPartition"];
            let sha=digest(&source["sha256"])?;
            b.charge(24,c)?;
            if !calibration_protected.contains(sha){b.reserve(112)?;calibration_protected.insert(sha);}
            for key in std::iter::once(&depth["sourceGroup"])
                .chain((!source_partition.is_null()).then_some(&source_partition["sourceWork"]))
                .chain(source_partition["captureLineage"].as_array().into_iter().flatten()){
                b.charge(24,c)?;
                let id=original_depth_label(key,p)?;
                if !calibration_protected.contains(id){b.reserve(112)?;calibration_protected.insert(id);}
            }
        }
    }
    let mut used=BTreeSet::new();let mut samples=Vec::new();let mut rays=Vec::new();let mut reports=Vec::new();let mut pixels_total=0usize;
    for id in selected{b.charge(1,c)?;let id=count(id)?;if !used.insert(id){return Err("E_EVIDENCE: duplicate source in a solid fit".into());}
        let source=sources.get(id).ok_or("E_EVIDENCE: selected actual depth source is absent")?;let hash=digest(&source["sha256"])?;
        let heldout=roles[id];let v=&source["value"];
        if v["schema"]!="asterion.depth-observations/1"||v["depthConvention"]!="projective-denominator"||v["imageOrigin"]!="top-left-pixel-centers"||v["lengthUnit"]!="m"{
            return Err("E_TYPE: actual native depth, camera and coordinate convention".into());}
        let group=label(&v["sourceGroup"],p)?;
        let original_frame=label(&v["frame"],p)?;let state=v["measurementState"].as_str().filter(|s|matches!(*s,"source-asserted-measured"|"owned-inferred")).ok_or("E_TYPE: explicit depth uncertainty and source authority")?;
        if v["calibration"].as_object().is_none_or(|v|v.is_empty()){return Err("E_EVIDENCE: original depth needs its actual stated camera/uncertainty calibration evidence".into());}
        let width=count(&v["width"])?;let height=count(&v["height"])?;let n=width.checked_mul(height).ok_or("E_LIMIT: depth sample image extent")?;
        pixels_total=pixels_total.checked_add(n).ok_or("E_LIMIT: complete selected depth extent")?;
        if width<3||height<3||pixels_total>p.pixels{return Err("E_LIMIT: actual complete depth image bounds".into());}
        let depth=array(&v["depth"])?;let sigma=array(&v["sigma"])?;let valid=array(&v["valid"])?;let confidence=array(&v["confidence"])?;let free=array(&v["freeDepth"])?;
        if [depth.len(),sigma.len(),valid.len(),confidence.len(),free.len()].iter().any(|n_|*n_!=n){return Err("E_TYPE: every original depth pixel retains mask, uncertainty, confidence and free-space support".into());}
        let projection=array(&v["projection"])?;if projection.len()!=3{return Err("E_CAMERA: actual depth projection rows".into());}let mut rows=[[0.;4];3];for(i,r)in projection.iter().enumerate(){rows[i]=vector(r)?;}
        let registration=frame_registration::measure(source,rows,&calibration_protected,p,b,c)?;
        if let Some(registration)=&registration{rows=registration.rows;}
        let frame=registration.as_ref().map_or(original_frame.as_str(),|r|r.frame.as_str());
        let camera=inverse(rows.map(|r|[r[0],r[1],r[2]]),p)?;let translation=rows.map(|r|r[3]);let origin=scale(mul(camera,translation),-1.);let local_origin=domain.local(origin);
        let mut points=vec![None::<Point>;n];let mut uncertainties=vec![0.;n];let mut probabilities=vec![0.;n];let mut rejected=BTreeMap::<String,usize>::new();
        for pixel in 0..n{b.charge(64,c)?;let active=valid[pixel].as_bool().ok_or("E_TYPE: actual depth observation mask")?;if !active{continue;}
            if registration.as_ref().is_some_and(|r|r.excluded.contains(&pixel)){
                *rejected.entry("independent-camera-calibration-pixel".into()).or_default()+=1;
                continue;
            }
            let z=positive(&depth[pixel])?;let dz=positive(&sigma[pixel])?;let probability=real(&confidence[pixel])?;
            if !(0. ..=1.).contains(&probability){return Err("E_TYPE: actual depth confidence range".into());}
            if z<=p.min_depth||probability<p.min_confidence{*rejected.entry("insufficient-depth-or-confidence".into()).or_default()+=1;continue;}
            let ray=mul(camera,[(pixel%width)as f64,(pixel/width)as f64,1.]);let point=add(origin,scale(ray,z));let point=domain.local(point);let error=norm(ray)*dz/domain.size;
            if !error.is_finite()||error>p.maximum_sigma{*rejected.entry("uncertainty-exceeds-fit-scope".into()).or_default()+=1;continue;}
            if point.iter().any(|x|!x.is_finite()||*x<=0.||*x>=1.){return Err("E_DOMAIN: supported depth lies outside the actual owned solid domain".into());}
            points[pixel]=Some(point);uncertainties[pixel]=error;probabilities[pixel]=probability;
            if !free[pixel].is_null(){let end=positive(&free[pixel])?;
                if end>z-p.free_sigma*dz{return Err("E_EVIDENCE: free-space interval reaches the uncertain measured surface".into());}
                let end=domain.local(add(origin,scale(ray,end)));if end.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: free-space backprojection".into());}
                rays.push(Ray{origin:local_origin,end,source:id,pixel,heldout});if rays.len()>p.samples{return Err("E_LIMIT: actual depth free-space rays".into());}
            }
        }
        let begin=samples.len();
        let signal=one_sided_signal.filter(|_|state=="source-asserted-measured");
        let mut asymmetric=0usize;
        let outer=usize::from(signal.is_none());
        for y in outer..height-outer{for x in outer..width-outer{
            b.charge(96,c)?;let i=y*width+x;
            let Some(point)=points[i]else{continue;};
            let center=real(&depth[i])?;
            let allowed=|other:usize|depth[other].as_f64().is_some_and(|z|(z-center).abs()<=p.max_depth_jump*center);
            let sides=[
                [x.checked_sub(1).map(|z|y*width+z),(x+1<width).then(||i+1)],
                [y.checked_sub(1).map(|z|z*width+x),(y+1<height).then(||i+width)],
            ];
            let mut neighbors_absent=false;let mut jumps=false;let mut weak=false;
            let mut tangent=[[0.;3];2];let mut used_asymmetric=false;
            for (axis,[left,right]) in sides.into_iter().enumerate(){
                let before=left.and_then(|index|points[index].map(|point|(index,point)));
                let after=right.and_then(|index|points[index].map(|point|(index,point)));
                neighbors_absent|=before.is_none()||after.is_none();
                jumps|=before.is_some_and(|(native,_)|!allowed(native))||after.is_some_and(|(native,_)|!allowed(native));
                let first=before.filter(|(native,_)|allowed(*native));
                let second=after.filter(|(native,_)|allowed(*native));
                tangent[axis]=match (first,second,signal){
                    (Some((_,a)),Some((_,z)),_)=>scale(sub(z,a),0.5),
                    (Some((native,a)),None,Some(floor))=>{
                        let delta=sub(point,a);let sigma=uncertainties[i]+uncertainties[native];
                        if norm(delta)<=floor*sigma{weak=true;}
                        used_asymmetric=true;delta
                    },
                    (None,Some((native,z)),Some(floor))=>{
                        let delta=sub(z,point);let sigma=uncertainties[i]+uncertainties[native];
                        if norm(delta)<=floor*sigma{weak=true;}
                        used_asymmetric=true;delta
                    },
                    _=>{weak=true;[0.;3]},
                };
            }
            if weak{
                let reason=if jumps{"depth-edge-normal-uncertainty"}else if used_asymmetric{"one-sided-tangent-below-source-uncertainty"}
                    else if neighbors_absent{"missing-normal-neighborhood"}else{"unresolved-source-tangent"};
                *rejected.entry(reason.into()).or_default()+=1;continue;
            }
            let [du,dv]=tangent;let mut normal=cross(du,dv);let area=norm(normal);
            if !area.is_finite()||area<=p.min_area{*rejected.entry("unresolved-local-surface-area".into()).or_default()+=1;continue;}normal=scale(normal,1./area);
            let direction=sub(local_origin,point);let distance=norm(direction);if distance==0.||!distance.is_finite(){return Err("E_CAMERA: surface at the depth camera center".into());}
            let facing=dot(normal,scale(direction,1./distance));if facing<0.{normal=scale(normal,-1.);}if facing.abs()<p.min_normal{*rejected.entry("grazing-normal-support".into()).or_default()+=1;continue;}
            if used_asymmetric{asymmetric+=1;}
            samples.push(Sample{point,depth_camera:(state=="source-asserted-measured").then_some(origin),normal,area,sigma:uncertainties[i],weight:probabilities[i],source:id,pixel:i,heldout});
            if samples.len()>p.samples{return Err("E_LIMIT: complete oriented source sample set".into());}
        }}
        reports.push(json!({"source":id,"handle":source["handle"],"resourcePin":source["resourcePin"],"sha256":hash,"sourceGroup":group,"frame":frame,"state":state,
            "partition":if heldout{"heldout"}else{"fit"},"explicitOriginalPartition":partition.explicit,
            "independentCaptureScope":v["independentPartition"],"width":width,"height":height,"orientedSamples":samples.len()-begin,
            "oneSidedMeasuredNormals":asymmetric,"rejected":rejected,
            "camera":if registration.is_some(){json!(rows)}else{v["projection"].clone()},
            "originalCamera":registration.as_ref().map(|_|&v["projection"]),"calibrationRegistration":registration.as_ref().map(|r|&r.receipt),
            "calibrationSource":{"sha256":hash,"pointer":"/calibration"},"sourceAuthority":"asserted original depth/calibration retained; not a canonical fact"}));
        if let Some(registration)=registration{let retained=registration.retained_bytes;drop(registration);b.release(retained);}
    }
    let blocked_bytes=u64::try_from(calibration_protected.len())?.checked_mul(112).ok_or("E_LIMIT: actual calibration exclusion ledger")?;
    drop(calibration_protected);b.release(blocked_bytes);
    drop(extra);b.release(extra_bytes);
    let fitting=samples.iter().filter(|s|!s.heldout).count();if fitting<p.minimum_fit||samples.len()-fitting<p.minimum_heldout{return Err("E_EVIDENCE: actual independent depth support is below its declared requirement".into());}
    if reports.iter().map(|r|r["frame"].as_str()).collect::<BTreeSet<_>>().len()!=1{return Err("E_FRAME: depth sources require one explicit calibrated world frame".into());}
    Ok(Evidence{samples,rays,reports})
}

/// Every returned face is real explicit geometry. The caller subsequently
/// executes its constrained remeshing/UV/export/independent inspection path.
#[derive(Clone,Copy)]
struct OpenWork{samples:u64,vertices:u64,faces:u64,largest_source:u64}
fn open_work(rows:&[Value],sources:&[Value],p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<OpenWork>{
    let extent=|index:usize|->Result<[u64;2]>{
        let source=sources.get(index).ok_or("E_EVIDENCE: the open depth bound references an absent source")?;
        let dimensions=[u64::try_from(count(&source["value"]["width"])?)?,u64::try_from(count(&source["value"]["height"])?)?];
        if dimensions.iter().any(|v|*v<3){return Err("E_LIMIT: actual original depth image extent".into());}
        Ok(dimensions)
    };
    let mut work=OpenWork{samples:0,vertices:0,faces:0,largest_source:0};
    for row in rows{
        let primary=count(&row["topologySource"])?;
        let chart_sources=row.get("characterObservedChartSources").map(array).transpose()?;
        if let Some(overlap)=row.get("registeredCharacterOverlap"){
            let nodes=u64::try_from(count(&overlap["maximumGridNodes"])?)?;
            if chart_sources.is_none()||!(4..=262_144).contains(&nodes){
                return Err("E_SCOPE: registered nonmatching refinement requires a bounded original chart bank".into());
            }
            work.vertices=work.vertices.checked_add(nodes).ok_or("E_LIMIT: anticipated Character registered vertices")?;
            work.faces=work.faces.checked_add(nodes.checked_mul(2).ok_or("E_LIMIT: anticipated Character registered faces")?)
                .ok_or("E_LIMIT: anticipated total open depth output")?;
        }
        if let Some(fold)=row.get("registeredCharacterFold"){
            let proof=u64::try_from(count(&fold["maximumProofSteps"])?)?;
            let input_faces=count(&fold["maximumSourceFaces"])?;
            if chart_sources.is_none()||row.get("registeredCharacterOverlap").is_some()||
                !(1..=16_777_216).contains(&proof)||!(2..=4096).contains(&input_faces){
                return Err("E_SCOPE: registered folded refinement needs a bounded original chart bank and exact work grant".into());
            }
            // The exact arrangement charges real live partitions, vertices
            // and output references separately. A proof-step limit is work,
            // not an allocation of that many faces or vertices in advance.
        }
        if chart_sources.is_some_and(|bank|bank.len()<2||bank.len()>p.sources){
            return Err("E_LIMIT: actual complementary Character chart extent".into());
        }
        let mut selected=BTreeSet::new();
        let mut add_chart=|index:usize,b:&mut Budget|->Result<()>{
            b.charge(32,c)?;
            if !selected.insert(index){return Err("E_BINDING: repeated complementary original depth chart".into());}
            let [w,h]=extent(index)?;
            let pixels=w.checked_mul(h).ok_or("E_LIMIT: actual primary open-sheet pixel count")?;
            work.vertices=work.vertices.checked_add(pixels).ok_or("E_LIMIT: actual open-sheet potential vertices")?;
            let faces=(w-1).checked_mul(h-1).and_then(|v|v.checked_mul(2)).ok_or("E_LIMIT: actual open-sheet grid face bound")?;
            work.faces=work.faces.checked_add(faces).ok_or("E_LIMIT: actual open-sheet potential faces")?;
            Ok(())
        };
        if let Some(bank)=chart_sources{for index in bank{add_chart(count(index)?,b)?;}}else{add_chart(primary,b)?;}
        drop(add_chart);
        if !selected.contains(&primary){return Err("E_BINDING: actual primary source absent from measured chart bank".into());}
        let mut used_primary=false;
        for source in array(&row["depthSources"])?{
            b.charge(32,c)?;
            let id=count(source)?;
            used_primary|=id==primary;
            selected.remove(&id);
            let [w,h]=extent(id)?;
            let pixels=w.checked_mul(h).ok_or("E_LIMIT: actual original depth table bound")?;
            work.samples=work.samples.checked_add(pixels).ok_or("E_LIMIT: actual decoded source sample bound")?;
            work.largest_source=work.largest_source.max(pixels);
        }
        if !used_primary||!selected.is_empty(){
            return Err("E_BINDING: open depth bound must include every selected registered Character chart original".into());
        }
    }
    work.samples=work.samples.min(u64::try_from(p.samples)?);
    work.vertices=work.vertices.min(u64::try_from(p.vertices)?);
    work.faces=work.faces.min(u64::try_from(p.faces)?);
    Ok(work)
}

// Bound the whole requested FEM lattice, without first pessimistically
// reserving the profile's theoretical maximum for every ordinary capture.
// Fitting samples only increase the requested cell width through uncertainty;
// balancing splits a coarser leaf, never above the deepest seeded level.
fn actual_closed_workspace(rows:&[Value],sources:&[Value],p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Policy>{
    let capped_add=|a:usize,z:usize,maximum:usize|a.saturating_add(z).min(maximum);
    let extent=|d:u8|1usize.checked_shl(u32::from(d)).unwrap_or(usize::MAX);
    let mut capped=p.clone();
    capped.cells=0;capped.nodes=0;capped.tetrahedra=0;capped.nonzeros=0;capped.samples=0;
    let (mut base_vertices,mut base_faces)=(0usize,0usize);
    for row in rows{
        b.charge(96,c)?;
        let domain=Domain::read(&row["domain"])?;
        let target=positive(&row["targetCellSize"])?/domain.size;
        if !(0.<target&&target<1.){return Err("E_RANGE: actual solid cell scale".into());}
        let mut depth=p.minimum_depth;
        while depth<p.depth&&(1./extent(depth) as f64)>target{b.charge(16,c)?;depth+=1;}
        let width=extent(depth);
        let leaves=width.saturating_pow(3);
        // Full octree descendants; the half-grid includes both face centers
        // and cell centers. Each leaf has at most six faces, four patches on
        // each balanced face and sixteen tetrahedra on each face patch.
        let cells=(0..=depth).fold(0usize,|sum,d|sum.saturating_add(extent(d).saturating_pow(3)));
        let tets=leaves.saturating_mul(6*4*16).min(p.tetrahedra);
        let nodes=width.saturating_mul(2).saturating_add(1).saturating_pow(3).min(p.nodes);
        capped.cells=capped_add(capped.cells,cells,p.cells);
        capped.nodes=capped_add(capped.nodes,nodes,p.nodes);
        capped.tetrahedra=capped_add(capped.tetrahedra,tets,p.tetrahedra);
        capped.nonzeros=capped_add(capped.nonzeros,nodes.saturating_mul(p.stencil),p.nonzeros);
        base_vertices=capped_add(base_vertices,tets.saturating_mul(6),p.vertices);
        base_faces=capped_add(base_faces,tets.saturating_mul(2),p.faces);
        for id in array(&row["depthSources"])?{
            b.charge(24,c)?;
            let original=sources.get(count(id)?).ok_or("E_EVIDENCE: actual planned depth source ordinal")?;
            let n=count(&original["value"]["width"])?.checked_mul(count(&original["value"]["height"])?)
                .ok_or("E_LIMIT: actual planned depth raster extent")?;
            capped.samples=capped_add(capped.samples,n,p.samples);
        }
    }
    if rows.iter().all(|row|row["hiddenCompletions"].is_null()){
        capped.vertices=base_vertices;capped.faces=base_faces;
    }
    Ok(capped)
}

pub fn reconstruct(asset:&Value,request:&Value,sources:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(1,c)?;let p=Policy::read(policy)?;let rows=array(&request["components"])?;let originals=array(&asset["components"])?;
    if rows.is_empty()||rows.len()>p.components||asset["lengthUnit"]!="m"{return Err("E_TYPE: explicit supported solid component request".into());}
    let input=crate::native_program::value_bytes(asset,b.max_bytes.saturating_sub(b.live_bytes),0)?.checked_add(crate::native_program::value_bytes(sources,b.max_bytes.saturating_sub(b.live_bytes),0)?)
        .and_then(|n|n.checked_add(crate::native_program::value_bytes(request,b.max_bytes.saturating_sub(b.live_bytes),0).ok()?)).ok_or("E_LIMIT: Poisson native source extent")?;
    b.charge(input.checked_add(1).ok_or("E_LIMIT: Poisson source scan")?,c)?;let baseline=b.live_bytes;
    let open_only=rows.iter().all(|v|v["mode"]=="open-depth-patch");
    let workspace=if open_only{
        let bound=open_work(rows,array(sources)?,&p,b,c)?;
        // The policy limits remain hard. Small already admitted originals
        // need not reserve the whole maximum language envelope in advance.
        input.checked_mul(4).and_then(|v|v.checked_add(bound.samples.checked_mul(3584)?))
            .and_then(|v|v.checked_add(bound.vertices.checked_mul(1536)?))
            .and_then(|v|v.checked_add(bound.faces.checked_mul(2048)?))
            .and_then(|v|v.checked_add(bound.largest_source.checked_mul(64)?))
            .and_then(|v|v.checked_add(4<<20)).ok_or("E_LIMIT: actual open depth reconstruction workspace")?
    }else if rows.iter().all(|r|r["mode"].is_null()){
        actual_closed_workspace(rows,array(sources)?,&p,b,c)?.workspace(input)?
    }else{p.workspace(input)?};
    b.reserve(workspace)?;
    let result=(||->Result<Value>{let sources_catalog=array(sources)?;
        let admitted=admitted_depth_partitions(sources_catalog,&p,b,c)?;
        let mut output=asset.clone();let mut reports=Vec::new();let mut open_evidence=Vec::new();let mut closed_evidence=Vec::new();let mut used=BTreeSet::new();let mut consumed=BTreeSet::new();let mut remaining=p.clone();
        let mut completion_studies=Vec::new();let mut provisional=false;
        for row in rows{b.charge(1,c)?;let component=label(&row["component"],&p)?;if !used.insert(component.clone()){return Err("E_SCOPE: solid component was requested twice".into());}
            let selected=originals.iter().enumerate().filter(|(_,v)|v["id"].as_str()==Some(component.as_str())).collect::<Vec<_>>();if selected.len()!=1{return Err("E_SCOPE: solid replacement requires one actual named native component".into());}
            let(index,original)=selected[0];if !array(&original["weights"])?.is_empty()||!array(&original["joint_indices"])?.is_empty(){return Err("E_UNSUPPORTED: reconstructing an already bound skin requires its explicit skin-transfer fit".into());}
            let targets=array(&asset["surfaceConstruction"]["components"])?.iter().filter(|r|r["component"].as_str()==Some(component.as_str())).collect::<Vec<_>>();
            if targets.len()!=1||!array(&targets[0]["protectedVertices"])?.is_empty()||!array(&targets[0]["featureEdges"])?.is_empty(){
                return Err("E_SCOPE: protected prior points or feature loops require actual correspondence before solid topology replacement".into());}
            let open=row["mode"]=="open-depth-patch";
            if !open&&!row["mode"].is_null(){return Err("E_TYPE: actual supported depth reconstruction mode".into());}
            if !open&&(row.get("registeredCharacterFold").is_some()||row.get("registeredCharacterOverlap").is_some()){
                return Err("E_SCOPE: registered original chart refinement is an explicit open surface operation".into());
            }
            let domain=Domain::read(&row["domain"])?;let role=label(&row["surfaceRole"],&p)?;
            let one_sided=row.get("oneSidedMeasuredNormals").filter(|v|!v.is_null()).map(|spec|{
                if !open{return Err("E_SCOPE: one-sided measured normals only apply to explicitly registered open-sheet geometry".into());}
                positive(&spec["minimumTangentSignalSigma"])
            }).transpose()?;
            let mut evidence=selected_evidence(&row["depthSources"],sources_catalog,domain,&remaining,one_sided,&admitted,
                &request["calibrationProtection"],b,c)?;
            let completion_spec=row.get("hiddenCompletions").filter(|v|!v.is_null());
            let selection=if let Some(spec)=completion_spec{
                if open{return Err("E_SCOPE: hidden wall completion is a scoped closed native solid operation".into());}
                Some(completion::split(&mut evidence,spec,&remaining,b,c)?)
            }else{None};
            for source in array(&row["depthSources"])?{consumed.insert(count(source)?);}
            if evidence.reports[0]["frame"]!=asset["frame"]{return Err("E_FRAME: original depth and native asset frames require an explicit transformation".into());}
            if !open&&p.closed_heldout_first_hit_sigma.is_some()&&evidence.reports.iter()
                .chain(selection.iter().flat_map(|x|x.reports.iter())).any(|r|
                r["resourcePin"]["sha256"]!=r["sha256"]||r["resourcePin"]["revision"].as_str().is_none_or(|v|v.is_empty()||v=="self")){
                return Err("E_EVIDENCE: independent first-hit depth needs exact pinned originals".into());
            }
            let (mut extracted,details)=if open{
                if evidence.reports.iter().any(|r|r["resourcePin"]["sha256"]!=r["sha256"]||r["resourcePin"]["revision"].as_str().is_none_or(|v|v.is_empty()||v=="self")){
                    return Err("E_EVIDENCE: open-surface source evidence requires exact pinned original calibrated captures".into());
                }
                if original["faceMaterials"].as_array().is_some_and(|v|!v.is_empty())||
                    original["morphTargets"].as_array().is_some_and(|v|!v.is_empty())||
                    original["morph_targets"].as_array().is_some_and(|v|!v.is_empty()){
                    return Err("E_SCOPE: open topology reconstruction cannot silently replace old face/deformation ownership".into());
                }
                let mut retained_appearance=None;
                if !original["material"].is_null(){
                    let material_index=count(&original["material"])?;
                    let material=array(&asset["materials"])?.get(material_index)
                        .ok_or("E_SCOPE: actual open-surface original material")?;
                    let needs_transfer=|v:&Value|["texture_rgba","baseTexture","nativeTexture","normalTexture",
                        "metallicRoughnessTexture","occlusionTexture","emissiveTexture"].iter().any(|key|!v[*key].is_null())
                        ||!v["pbrMetallicRoughness"]["baseColorTexture"].is_null()||!v["pbrMetallicRoughness"]["metallicRoughnessTexture"].is_null();
                    if needs_transfer(material)||needs_transfer(&material["gltf"]){
                        let registration=policy["openTextureRegistrations"].get(component.as_str())
                            .ok_or("E_SCOPE: open topology material needs an explicitly registered original texture rather than old UV authority")?;
                        let primary=array(sources)?.get(count(&row["topologySource"])?)
                            .ok_or("E_BINDING: actual primary for original texture registration")?;
                        retained_appearance=Some(open_patch::registered_primary_texture(registration,&component,material_index,material,primary,b,c)?);
                    }
                }
                let actual=if row.get("characterObservedChartSources").is_some(){
                    if retained_appearance.is_some(){
                        return Err("E_SCOPE: complementary original charts cannot reuse an unrelated single-camera texture atlas".into());
                    }
                    open_patch::character_surface_bank(&evidence,sources,domain,original,row,&role,&remaining,b,c)?
                }else{open_patch::surface(&evidence,sources,domain,original,row,&role,&remaining,retained_appearance,b,c)?};
                (actual,json!({"method":"registered-open-depth-patch","fitTopologyView":row["topologySource"]}))
            }else{
                let target=positive(&row["targetCellSize"])?/domain.size;
                if target<=0.||target>=1.{return Err("E_RANGE: actual solid cell scale".into());}
                let hierarchy=tree::Tree::build(&evidence.samples,target,&remaining,b,c)?;
                let mut grid=tree::Grid::build(&hierarchy,&remaining,b,c)?;grid.constrain_free_space(&hierarchy,&evidence.rays,&remaining,b,c)?;
                let solution=solve::solve(&hierarchy,&grid,&evidence.samples,target,&remaining,b,c)?;
                let extracted=extract::surface(&hierarchy,&grid,&solution,&evidence,domain,original,&role,&remaining,b,c)?;
                let actual=&extracted["report"];
                if !row["connectedComponents"].is_null()&&count(&actual["connectedComponents"])?!=count(&row["connectedComponents"])?
                    ||!row["genusSum"].is_null()&&count(&actual["genusSum"])?!=count(&row["genusSum"])?{
                    return Err("E_UNACCEPTED: actual closed depth topology differs from its enrolled scope".into());
                }
                remaining.cells=remaining.cells.checked_sub(hierarchy.cells.len()).ok_or("E_LIMIT: retained solid tree cells")?;
                remaining.nodes=remaining.nodes.checked_sub(grid.points.len()).ok_or("E_LIMIT: retained solid field nodes")?;
                remaining.tetrahedra=remaining.tetrahedra.checked_sub(grid.tetrahedra.len()).ok_or("E_LIMIT: retained solid field elements")?;
                let retained=solution.retained(&grid);
                (extracted,json!({"octree":hierarchy.report(),"solve":solution.report,"field":retained}))
            };
            if let (Some(spec),Some(selected))=(completion_spec,&selection){
                let study=completion::apply(&mut extracted,spec,&evidence,selected,domain,&asset["frame"],&remaining,b,c)?;
                let ambiguous=!completion::resolved(&study);
                provisional|=ambiguous;
                let disputed=if ambiguous{
                    // Explicit native base and recipe are inspectable study
                    // state, never silently promoted to chosen geometry.
                    let component=extracted["component"].as_object().ok_or("E_INVARIANT: actual completion study base")?;
                    json!({"vertices":component.get("vertices"),"triangles":component.get("triangles"),
                        "vertexFaceEvidence":component.get("reconstructionEvidence")})
                }else{Value::Null};
                completion_studies.push(json!({"component":component,"study":study,"unselectedBaseline":disputed}));
            }
            if !open&&extracted["report"]["orientedMaterialShells"]["provisional"]==true{
                provisional=true;
                if completion_spec.is_none(){
                    let actual=&extracted["component"];
                    completion_studies.push(json!({"component":component,
                        "study":{"mode":"frozen-extracted-material-shells","selectedCandidate":null,
                            "reason":"nested-shells-lack-separate-independent-boundary-originals",
                            "shells":extracted["report"]["orientedMaterialShells"],"canonicalFact":false},
                        "unselectedBaseline":{"vertices":actual["vertices"],"triangles":actual["triangles"],
                            "vertexFaceEvidence":actual["reconstructionEvidence"]}}));
                }
            }
            let total_samples=evidence.samples.len().checked_add(selection.as_ref().map_or(0,|v|v.samples.len())).ok_or("E_LIMIT: retained depth sample rows")?;
            let total_rays=evidence.rays.len().checked_add(selection.as_ref().map_or(0,|v|v.rays.len())).ok_or("E_LIMIT: retained depth free-space rows")?;
            remaining.samples=remaining.samples.checked_sub(total_samples.max(total_rays)).ok_or("E_LIMIT: retained depth evidence rows")?;
            remaining.vertices=remaining.vertices.checked_sub(array(&extracted["component"]["vertices"])?.len()).ok_or("E_LIMIT: retained explicit depth surface vertices")?;
            remaining.faces=remaining.faces.checked_sub(array(&extracted["component"]["triangles"])?.len()).ok_or("E_LIMIT: retained explicit depth surface faces")?;
            let keep_registered_uv=open&&!extracted["exportEvidence"]["registeredSourceAppearance"].is_null();
            let verified_open=&extracted["report"]["verifiedObservedCharacterTopology"];
            let admitted_open=|field:&str| if let Some(value)=verified_open.get(field){value.clone()}else{row[field].clone()};
            let requirements=json!({"component":component,"faceLabels":vec![role.clone();array(&extracted["component"]["triangles"])?.len()],
                "protectedVertices":[],"featureEdges":[],"targetEdgeLength":row["targetEdgeLength"],
                "connectedComponents":if open{admitted_open("connectedComponents")}else{extracted["report"]["connectedComponents"].clone()},
                "boundaryLoops":if open{admitted_open("boundaryLoops")}else{json!(0)},
                "genusSum":if open{admitted_open("genusSum")}else{extracted["report"]["genusSum"].clone()},
                "uvMode":if keep_registered_uv{"preserve"}else{"recover"},
                "solidBoundary":if open{Value::Null}else{json!("alternating-material-nesting")}});
            // Both measured open sheets and volumetric components can be
            // large. Transfer the original produced JSON trees, not copies
            // held concurrently with the original extraction workspace.
            output["components"][index]=extracted.get_mut("component").map(Value::take)
                .ok_or("E_INVARIANT: actual reconstructed component ownership")?;
            if open{open_evidence.push(extracted.get_mut("exportEvidence").map(Value::take)
                .ok_or("E_INVARIANT: exact open reconstruction witness ownership")?);}
            if !open&&p.closed_heldout_first_hit_sigma.is_some(){
                let mut witness=extracted.get_mut("closedDepthWitness").map(Value::take)
                    .filter(Value::is_object).ok_or("E_INVARIANT: exact closed reconstruction witness ownership")?;
                witness["component"]=json!(component);
                closed_evidence.push(witness);
            }
            let requirements_rows=output["surfaceConstruction"]["components"].as_array_mut().ok_or("E_TYPE: existing operative surface requirements")?;
            let wanted=requirements_rows.iter_mut().filter(|r|r["component"].as_str()==Some(component.as_str())).collect::<Vec<_>>();if wanted.len()!=1{return Err("E_SCOPE: reconstructed topology target must replace exactly its own component requirements".into());}
            *wanted.into_iter().next().ok_or("E_INVARIANT: native solid requirements")?=requirements;
            let Evidence{reports:source_reports,samples,rays}=evidence;
            drop((samples,rays));
            let surface=extracted.get_mut("report").map(Value::take).ok_or("E_INVARIANT: actual reconstructed surface report")?;
            let extent=json!({"samplesAndRays":total_samples.max(total_rays),"octreeCells":details["octree"]["cells"].as_u64().unwrap_or(0),
                 "latticeNodes":details["field"]["nodes"].as_array().map_or(0,Vec::len),
                 "tetrahedra":details["field"]["tetrahedra"].as_array().map_or(0,Vec::len)});
            let mut report=json!({"component":component,"sources":null,"domain":row["domain"],"targetCellSize":row["targetCellSize"],"resourceExtents":extent,
                "surface":null,"sourceComponent":original,"sourceRequest":row,"canonicalFactsCreated":false,
                "independentGeometryAcceptance":"pending"});
            report["sources"]=Value::Array(source_reports);
            report["surface"]=surface;
            let Value::Object(details)=details else{return Err("E_INVARIANT: actual depth reconstruction detail record".into());};
            report.as_object_mut().ok_or("E_INVARIANT: actual depth reconstruction source receipt")?.extend(details);
            reports.push(report);
        }
        let unconsumed=(0..array(sources)?.len()).filter(|i|!consumed.contains(i)).collect::<Vec<_>>();
        let mut result=json!({"state":if provisional{"provisional-hidden-completion"}else{"reconstructed"},"asset":null,"components":null,"method":if open_only{"registered-open-depth-patches"}else if rows.iter().any(|v|v["mode"]=="open-depth-patch"){
                "per-component-closed-solid-or-open-depth-patch"}else{"weighted-screened-poisson-conforming-FEM"},"unconsumedDepthSources":unconsumed,
            "openDepthEvidence":null,"closedDepthEvidence":null,"hiddenCompletionStudies":completion_studies,
            "observedVersusCompleted":"actual source samples retained; all extracted surfaces are fits or constructed completions","empiricalAcceptance":"pending"});
        if !provisional{result["asset"]=output;}
        result["components"]=Value::Array(reports);
        if !open_evidence.is_empty(){
            let mut witness=json!({"schema":"asterion.open-depth-export-evidence/1","components":null});
            witness["components"]=Value::Array(open_evidence);
            result["openDepthEvidence"]=witness;
        }
        if !closed_evidence.is_empty(){
            result["closedDepthEvidence"]=json!({"schema":"asterion.closed-depth-export-evidence/1","components":null});
            result["closedDepthEvidence"]["components"]=Value::Array(closed_evidence);
        }
        Ok(result)
    })();b.live_bytes=baseline;if let Ok(v)=&result{let n=crate::native_program::value_bytes(v,b.max_bytes.saturating_sub(b.live_bytes),0)?;b.charge(n.div_ceil(16)+1,c)?;b.reserve(n)?;}result
}

pub(crate) fn observe_reopened_closed_depth(witness:&Value,triangles:&[[Point;3]],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    extract::observe_reopened_depth(witness,triangles,b,c)
}


#[cfg(test)]
mod future_open_work_fixtures{
    use super::*;
    #[test]
    fn small_original_open_sheet_does_not_reserve_an_unrelated_large_policy_envelope(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<24);
        let mut p=Policy::read(&tests::policy()).unwrap();
        p.samples=1_000_000;p.vertices=1_000_000;p.faces=1_000_000;
        let rows=[json!({"topologySource":0,"depthSources":[0,1]})];
        let sources=[json!({"value":{"width":11,"height":13}}),json!({"value":{"width":7,"height":5}})];
        let bound=open_work(&rows,&sources,&p,&mut b,&c).unwrap();
        assert_eq!([bound.samples,bound.vertices,bound.faces,bound.largest_source],[178,143,240,143]);
        let invalid=[json!({"topologySource":0,"depthSources":[1]})];
        assert!(open_work(&invalid,&sources,&p,&mut b,&c).is_err());
    }
}
