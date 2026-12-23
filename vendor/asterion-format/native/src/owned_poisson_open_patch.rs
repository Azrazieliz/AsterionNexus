//! Reconstruct an explicit open depth sheet without a closed isosurface or
//! hidden back face. Connectivity comes from the actual source raster, and
//! first-hit, free-space and mesh checks run on the resulting world surface.
use super::*;
use crate::native_geometry::{Bvh,Interval,Ray as GeometricRay};
use crate::owned_mechanics::interval::Range;
#[path="owned_poisson_character_bank.rs"]mod character_bank;
pub(super) use character_bank::character_surface_bank;

fn camera_center(projection:&Value,rank:f64)->Result<Point>{
    let rows=array(projection)?;
    if rows.len()!=3{return Err("E_CAMERA: actual depth projection rows".into());}
    let matrix=[vector::<4>(&rows[0])?,vector::<4>(&rows[1])?,vector::<4>(&rows[2])?];
    let inv=inverse_with_rank(matrix.map(|r|[r[0],r[1],r[2]]),rank)?;
    Ok(scale(mul(inv,matrix.map(|r|r[3])),-1.))
}

fn source_report_camera<'a>(source:&Value,report:&'a Value)->Result<&'a Value>{
    if source["sha256"]!=report["sha256"]||source["resourcePin"]!=report["resourcePin"]{
        return Err("E_BINDING: actual open-depth camera must belong to the same pinned original capture".into());
    }
    let original=&source["value"]["projection"];
    let derived=&report["calibrationRegistration"];
    if if derived.is_null(){&report["camera"]!=original}
        else{derived["schema"]!="asterion.verified-depth-frame-registration/1"||
            derived["exactOriginalSha256"]!=source["sha256"]||&derived["originalProjection"]!=original||
            derived["targetFrame"]!=report["frame"]||derived["registeredProjection"]!=report["camera"]}{
        return Err("E_BINDING: open-depth reprojection must consume the exact independently registered original camera".into());
    }
    Ok(&report["camera"])
}

fn edge(a:usize,z:usize)->[usize;2]{if a<z{[a,z]}else{[z,a]}}

struct FitView<'a>{projection:[[f64;4];3],width:usize,height:usize,by_pixel:BTreeMap<usize,&'a Sample>}
struct FitPolicy {maximum_pixels:f64,maximum_disagreement:f64,minimum_views:usize,shared_sigma:f64}
impl FitPolicy{
    fn read(value:&Value)->Result<Self>{
        let minimum_views=count(&value["minimumAdditionalFittingViews"])?;
        if minimum_views==0{return Err("E_TYPE: actual positive independent fitting view count".into());}
        let shared_sigma=match value.get("sharedCalibrationSigmaMetres"){
            Some(value)=>value.as_f64().filter(|v|v.is_finite()&&*v>=0.).ok_or("E_TYPE: actual nonnegative shared depth calibration uncertainty")?,
            None=>0.,
        };
        Ok(Self{maximum_pixels:positive(&value["maximumReprojectionPixels"])?,
            maximum_disagreement:positive(&value["maximumDisagreementSigma"])?,minimum_views,shared_sigma})
    }
}
struct RayConsensus{common:[f64;2],moment:f64,weight:f64}
impl RayConsensus{
    fn new()->Self{Self{common:[0.,f64::INFINITY],moment:0.,weight:0.}}
    fn observe(&mut self,ray:f64,sigma:f64,weight:f64,margin:f64)->Result<bool>{
        let outer=Range::exact(margin).mul(Range::exact(sigma));
        let plausible=Range::exact(ray).add(Range::interval(-outer.high,outer.high));
        if !outer.defined||!plausible.defined{return Ok(false);}
        self.common=[self.common[0].max(plausible.low),self.common[1].min(plausible.high)];
        if self.common[0]>self.common[1]||self.common[1]<=0.{return Ok(false);}
        self.moment=finite(self.moment+weight*ray)?;
        self.weight=finite(self.weight+weight)?;
        Ok(true)
    }
    fn estimate(&self)->Result<f64>{
        let ray=finite(self.moment/self.weight)?.clamp(self.common[0],self.common[1]);
        finite(ray)
    }
}
fn project(matrix:[[f64;4];3],point:Point)->Option<[f64;2]>{
    let h=matrix.map(|v|dot([v[0],v[1],v[2]],point)+v[3]);
    if h.iter().any(|v|!v.is_finite())||h[2]<=0.{return None;}
    let pixel=[h[0]/h[2],h[1]/h[2]];
    pixel.iter().all(|v|v.is_finite()).then_some(pixel)
}
fn fitting_depth(original:Point,primary:&Sample,origin:Point,views:&[FitView<'_>],domain:Domain,policy:&FitPolicy,
    min_normal:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<(Point,usize,f64)>>{
    let direction=sub(original,origin);let extent=norm(direction);
    if !extent.is_finite()||extent==0.{return Ok(None);}
    let sigma0=primary.sigma*domain.size/extent;
    let weight0=primary.weight/(sigma0*sigma0);
    if !weight0.is_finite()||weight0<=0.{return Ok(None);}
    let mut consensus=RayConsensus::new();let mut enrolled=0usize;
    if !consensus.observe(1.,sigma0,weight0,policy.maximum_disagreement)?{return Ok(None);}
    for camera in views{
        b.charge(96,c)?;
        let Some(pixel)=project(camera.projection,original)else{continue;};
        let lo=[(pixel[0]-policy.maximum_pixels).ceil().max(0.),(pixel[1]-policy.maximum_pixels).ceil().max(0.)];
        let hi=[(pixel[0]+policy.maximum_pixels).floor().min((camera.width-1)as f64),
            (pixel[1]+policy.maximum_pixels).floor().min((camera.height-1)as f64)];
        if lo[0]>hi[0]||lo[1]>hi[1]{continue;}
        let (mut best,mut ambiguous)=(None::<(f64,f64,f64,f64)>,false);
        for y in lo[1]as usize..=hi[1]as usize{for x in lo[0]as usize..=hi[0]as usize{
            b.charge(96,c)?;
            let Some(sample)=camera.by_pixel.get(&(y*camera.width+x))else{continue;};
            if dot(sample.normal,primary.normal).abs()<min_normal{continue;}
            let point=domain.world(sample.point)?;
            let denom=dot(sample.normal,direction);
            if denom.abs()<=min_normal*extent{continue;}
            // The independently observed tangent plane is a *local*
            // correspondence hypothesis. Comparing both projected support
            // and measured-error neighborhoods prevents treating a distant
            // similarly oriented surface as the same source feature.
            let t=dot(sample.normal,sub(point,origin))/denom;
            let sigma=sample.sigma*domain.size/denom.abs();
            if !t.is_finite()||t<=0.||!sigma.is_finite()||sigma<=0.{continue;}
            let total_sigma=sigma0.hypot(sigma);
            if (t-1.).abs()>policy.maximum_disagreement*total_sigma{continue;}
            let projected=add(origin,scale(direction,t));
            let Some(predicted)=project(camera.projection,projected)else{continue;};
            let error=(predicted[0]-x as f64).hypot(predicted[1]-y as f64);
            if error>policy.maximum_pixels{continue;}
            let score=(pixel[0]-x as f64).hypot(pixel[1]-y as f64);
            let significance=sample.weight/(sigma*sigma);
            if !significance.is_finite()||significance<=0.{continue;}
            if let Some((old_score,old_t,old_sigma,_))=best{
                if (old_t-t).abs()>policy.maximum_disagreement*old_sigma.hypot(sigma){ambiguous=true;}
                if score<old_score{best=Some((score,t,sigma,significance));}
            }else{best=Some((score,t,sigma,significance));}
        }}
        if ambiguous{continue;}
        if let Some((_,t,sigma,significance))=best{
            // Joint visible evidence must have one common primary-ray
            // support interval; agreement with a noisy primary view alone
            // cannot reconcile mutually contradictory secondary originals.
            if !consensus.observe(t,sigma,significance,policy.maximum_disagreement)?{return Ok(None);}
            enrolled+=1;
        }
    }
    if enrolled<policy.minimum_views{return Ok(None);}
    let t=consensus.estimate()?;
    let result=add(origin,scale(direction,t));
    if result.iter().any(|v|!v.is_finite()){return Ok(None);}
    let sigma=(extent/consensus.weight.sqrt()).hypot(policy.shared_sigma);
    Ok(Some((result,enrolled,finite(sigma)?)))
}

pub(super) fn registered_primary_texture(registration:&Value,component:&str,material_index:usize,material:&Value,primary:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    use sha2::{Digest,Sha256};
    if registration["schema"]!="asterion.native-depth-aligned-rgba/1"||registration["component"].as_str()!=Some(component)
        ||count(&registration["materialIndex"])?!=material_index||registration["coordinateConvention"]!="top-left-source-texel-centres"
        ||registration["depthSourceSha256"]!=primary["sha256"]||primary["resourcePin"]["sha256"]!=primary["sha256"]{
        return Err("E_EVIDENCE: exact independently enrolled material and primary depth registration".into());
    }
    digest(&registration["depthSourceSha256"])?;
    let expected=digest(&registration["textureRgbaSha256"])?;
    let original=&primary["value"];
    if original["measurementState"]!="source-asserted-measured"{
        return Err("E_EVIDENCE: registered texture needs the original measured depth camera".into());
    }
    let width=count(&original["width"])?;let height=count(&original["height"])?;
    for key in ["baseTexture","nativeTexture","normalTexture","metallicRoughnessTexture","occlusionTexture","emissiveTexture"]{
        if !material[key].is_null(){return Err("E_SCOPE: unsupported additional original texture atlas during depth reprojection".into());}
    }
    let gltf=&material["gltf"];
    for key in ["normalTexture","occlusionTexture","emissiveTexture","extensions"]{
        if !gltf[key].is_null(){return Err("E_SCOPE: additional original glTF material maps have no depth registration".into());}
    }
    if !gltf["pbrMetallicRoughness"]["baseColorTexture"].is_null()||!gltf["pbrMetallicRoughness"]["metallicRoughnessTexture"].is_null(){
        return Err("E_SCOPE: no reconstruction may reinterpret an unregistered original atlas".into());
    }
    let texture=&material["texture_rgba"];
    if texture.as_object().is_none_or(|row|row.keys().any(|key|!matches!(key.as_str(),"shape"|"values"|"dtype")))
        ||!texture["dtype"].is_null()&&texture["dtype"]!="u8"{
        return Err("E_SCOPE: the retained material must sample its exact native u8 base atlas with the original default coordinates".into());
    }
    let shape=array(&texture["shape"])?;
    if shape.len()!=3||count(&shape[0])?!=height||count(&shape[1])?!=width||count(&shape[2])?!=4{
        return Err("E_BINDING: actual native RGBA texture extent does not match its exact original depth registration".into());
    }
    let len=width.checked_mul(height).and_then(|v|v.checked_mul(4)).ok_or("E_LIMIT: enrolled native material RGBA extent")?;
    let values=array(&texture["values"])?;
    if values.len()!=len{return Err("E_BINDING: exact original source texture byte count".into());}
    let source_hash=b.with_live_scope(|b|->Result<String>{
        b.reserve(8192)?;
        let mut hash=Sha256::new();let mut scratch=[0u8;4096];
        for chunk in values.chunks(scratch.len()){
            b.charge(u64::try_from(chunk.len())?.checked_mul(4).ok_or("E_LIMIT: actual enrolled color byte work")?,c)?;
            for (i,value) in chunk.iter().enumerate(){
                let byte=real(value)?;
                if !(0. ..=255.).contains(&byte)||byte.fract()!=0.{return Err("E_TYPE: exact original u8 atlas sample".into());}
                scratch[i]=byte as u8;
            }
            hash.update(&scratch[..chunk.len()]);
        }
        Ok(format!("{:x}",hash.finalize()))
    })?;
    if source_hash!=expected{return Err("E_INTEGRITY: native color bytes differ from the signed original depth-appearance registration".into());}
    b.reserve(4096)?;
    Ok(json!({"schema":"asterion.native-depth-aligned-rgba/1","depthSourceSha256":registration["depthSourceSha256"],
        "textureRgbaSha256":source_hash,"coordinateConvention":"top-left-source-texel-centres",
        "extent":[width,height],"materialIndex":material_index,"textureCalibrationMutated":false}))
}

// Different cameras from the same event/work (including transitive
// derivatives through a third capture) do not count as independent votes.
fn independent_fit_representatives<'a>(reports:&'a[Value],sources:&'a[Value],primary:usize,
    b:&mut Budget,c:&AtomicBool)->Result<Vec<&'a Value>>{
    fn root(parent:&mut[usize],mut k:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
        while parent[k]!=k{
            b.charge(4,c)?;
            parent[k]=parent[parent[k]];
            k=parent[k];
        }
        Ok(k)
    }
    b.with_live_scope(|b|{
        b.reserve(u64::try_from(sources.len())?.checked_mul(384).ok_or("E_LIMIT: complete independent fitting depth roster")?)?;
        let mut parent=(0..sources.len()).collect::<Vec<_>>();
        let mut clusters=BTreeMap::<(u8,&str),usize>::new();
        let enrolled=reports.iter().any(|r|r["explicitOriginalPartition"]==true);
        let mut bind=|kind:u8,name:&'a str,index:usize,b:&mut Budget|->Result<()>{
            b.charge(24,c)?;
            if let Some(&other)=clusters.get(&(kind,name)){
                let a=root(&mut parent,index,b,c)?;
                let z=root(&mut parent,other,b,c)?;
                parent[a.max(z)]=a.min(z);
            }else{b.reserve(192)?;clusters.insert((kind,name),index);}
            Ok(())
        };
        if enrolled{
            for (index,row) in sources.iter().enumerate(){
                b.charge(16,c)?;
                let raw=&row["value"];
                let partition=&raw["independentPartition"];
                if partition["role"]!="fit"{continue;}
                bind(0,raw["sourceGroup"].as_str().ok_or("E_EVIDENCE: actual depth capture group")?,index,b)?;
                bind(1,partition["sourceWork"].as_str().ok_or("E_EVIDENCE: actual depth work")?,index,b)?;
                for capture in array(&partition["captureLineage"])?{
                    bind(2,capture.as_str().ok_or("E_EVIDENCE: actual depth capture lineage")?,index,b)?;
                }
            }
        }else{
            for row in reports.iter().filter(|r|r["partition"]=="fit"){
                let index=count(&row["source"])?;
                if index>=sources.len(){return Err("E_BINDING: actual fitting depth source index".into());}
                bind(0,row["sourceGroup"].as_str().ok_or("E_EVIDENCE: original fitting capture group")?,index,b)?;
            }
        }
        drop(bind);
        if primary>=sources.len(){return Err("E_BINDING: actual primary depth fitting source".into());}
        let mut chosen=BTreeSet::from([root(&mut parent,primary,b,c)?]);
        let mut candidates=Vec::new();
        for row in reports.iter().filter(|r|r["partition"]=="fit"&&r["state"]=="source-asserted-measured"){
            b.charge(16,c)?;
            let index=count(&row["source"])?;
            if index>=sources.len(){return Err("E_BINDING: native fitting source index".into());}
            candidates.push((index,row));
        }
        let sorted=u64::try_from(candidates.len())?.checked_mul(u64::from(usize::BITS-candidates.len().leading_zeros()))
            .and_then(|v|v.checked_mul(8)).ok_or("E_LIMIT: independent depth fitting order")?;
        b.charge(sorted,c)?;
        candidates.sort_unstable_by_key(|(index,_)|*index);
        let mut distinct=Vec::new();
        for (index,row) in candidates{
            if chosen.insert(root(&mut parent,index,b,c)?){distinct.push(row);}
        }
        Ok(distinct)
    })
}

fn registered_chart_witness(evidence:&Evidence,sources:&Value,domain:Domain,original:&Value,
    maximum_sigma:f64,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let sources=array(sources)?;let mut cameras=BTreeMap::new();let mut pins=Vec::new();
    for report in &evidence.reports{
        b.charge(128,c)?;
        let id=count(&report["source"])?;
        let original=sources.get(id).ok_or("E_EVIDENCE: exact registered chart original")?;
        let projection=source_report_camera(original,report)?;
        let measured=report["state"]=="source-asserted-measured";
        let heldout=report["partition"]=="heldout";
        let registered=!report["calibrationRegistration"].is_null();
        if heldout&&!measured{return Err("E_EVIDENCE: inferred depth cannot validate the combined native Character chart".into());}
        let centre=if heldout||registered{Some(camera_center(projection,p.rank)?)}else{None};
        b.reserve(512)?;
        if cameras.insert(id,(heldout,measured,centre)).is_some(){
            return Err("E_EVIDENCE: duplicate registered chart source identity".into());
        }
        let row=json!({"source":id,"partition":report["partition"],"resourcePin":report["resourcePin"],
            "measurementState":report["state"],"registeredCamera":registered.then(||json!({
                "originalSha256":report["sha256"],"positiveCameraRankThreshold":p.rank,
                "registeredProjection":report["camera"],"rasterExtent":[report["width"],report["height"]],
                "calibrationLandmarks":report["calibrationRegistration"]["actualCalibrationWorldLandmarks"]
            }))});
        b.reserve(crate::native_program::value_bytes(&row,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
        pins.push(row);
    }
    let mut heldout=Vec::new();let mut free=Vec::new();
    for sample in evidence.samples.iter().filter(|v|v.heldout){
        b.charge(128,c)?;
        let (_,_,origin)=cameras.get(&sample.source).filter(|(heldout,measured,_)|*heldout&&*measured)
            .ok_or("E_EVIDENCE: actual disjoint measured validation original")?;
        let origin=origin.ok_or("E_CAMERA: actual held-out chart projection centre")?;
        let direction=sub(domain.world(sample.point)?,origin);
        let sigma_parameter=finite(sample.sigma*domain.size/norm(direction))?;
        if sigma_parameter<=0.{return Err("E_EVIDENCE: actual independent chart depth uncertainty".into());}
        b.reserve(768)?;
        heldout.push(json!({"origin":origin,"direction":direction,"sigmaParameter":sigma_parameter,"normal":sample.normal,
            "originalSource":sample.source,"originalPixel":sample.pixel}));
    }
    if heldout.is_empty(){return Err("E_EVIDENCE: combined Character chart requires independent original measured rays".into());}
    for ray in &evidence.rays{
        b.charge(64,c)?;
        let (_,measured,centre)=cameras.get(&ray.source).ok_or("E_EVIDENCE: original chart free-space identity")?;
        if !*measured{continue;}
        let origin=match centre{Some(centre)=>*centre,None=>domain.world(ray.origin)?};
        b.reserve(640)?;
        free.push(json!({"origin":origin,"direction":sub(domain.world(ray.end)?,origin),"originalSource":ray.source,"originalPixel":ray.pixel}));
    }
    Ok(json!({"component":original["id"],"maximumHeldoutRayErrorSigma":maximum_sigma,
        "minimumFacingCosine":p.min_normal,"heldout":heldout,"free":free,"pinnedCaptures":pins}))
}

/// Select real triangles from the fitted patch, never connect two islands with
/// an unmeasured face. This is candidate selection, not the final verifier:
/// the compact mesh is checked again against *every* original ray below.
fn measured_face_subset(vertices:&[Point],faces:&[[usize;3]],evidence:&Evidence,domain:Domain,
    measured:&BTreeSet<usize>,holding:&BTreeMap<usize,Point>,registered_centers:&BTreeMap<usize,Point>,
    component_count:usize,max_sigma:f64,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<(Vec<usize>,usize,usize)>{
    let initial=b.live_bytes;
    let computed=(||->Result<_>{
        b.reserve(u64::try_from(faces.len())?.checked_mul(1280).ok_or("E_LIMIT: connected measured Character subset workspaces")?)?;
        let bvh=Bvh::build(faces.len(),8,|i|Ok(faces[i].map(|v|vertices[v])),b,c)?;
        let mut not_free=vec![true;faces.len()];
        for ray in &evidence.rays{
            b.charge(64,c)?;
            if !measured.contains(&ray.source){continue;}
            let origin=if let Some(origin)=registered_centers.get(&ray.source){*origin}else{domain.world(ray.origin)?};
            let direction=sub(domain.world(ray.end)?,origin);
            let ray=GeometricRay{origin,direction};
            // At most one extra successful traversal per discarded face
            // over all rays. A nearer rejected layer cannot hide another.
            while let Some(hit)=bvh.closest_filtered(ray,Interval::closed(0.,1.),&[],Some(&not_free),b,c)?{
                not_free[hit.index]=false;
            }
        }
        let mut positive=vec![false;faces.len()];
        let mut contradicted=vec![false;faces.len()];
        for observed in evidence.samples.iter().filter(|s|s.heldout){
            b.charge(128,c)?;
            let origin=*holding.get(&observed.source).ok_or("E_EVIDENCE: exact independent Character selection ray")?;
            let direction=sub(domain.world(observed.point)?,origin);
            let sigma=observed.sigma*domain.size/norm(direction);
            if !sigma.is_finite()||sigma<=0.{return Err("E_EVIDENCE: actual independent Character selection ray uncertainty".into());}
            let Some(hit)=bvh.closest_filtered(GeometricRay{origin,direction},Interval::open(0.,f64::INFINITY),&[],Some(&not_free),b,c)?
                else{continue;};
            let error=finite((hit.parameter_bounds[0]-1.).abs().max((hit.parameter_bounds[1]-1.).abs())/sigma)?;
            let [a,z,u]=faces[hit.index].map(|i|vertices[i]);let normal=cross(sub(z,a),sub(u,a));
            let aligned=dot(normal,observed.normal).abs()/norm(normal);
            if error>max_sigma||!aligned.is_finite()||aligned<p.min_normal{
                contradicted[hit.index]=true;
            }else if hit.barycentric_bounds.iter().all(|bounds|bounds[0]>0.){
                positive[hit.index]=true;
            }
        }
        let unsupported=positive.iter().zip(&not_free).zip(&contradicted).filter(|((ok,free),bad)|!**ok&&**free&&!**bad).count();
        let rejected=not_free.iter().zip(&contradicted).filter(|(free,bad)|!**free||**bad).count();
        let mut adjacency=vec![Vec::new();faces.len()];
        let mut prior=BTreeMap::<[usize;2],usize>::new();
        for (i,face) in faces.iter().enumerate(){
            b.charge(96,c)?;
            if !positive[i]||!not_free[i]||contradicted[i]{continue;}
            for k in 0..3{
                let edge=edge(face[k],face[(k+1)%3]);
                if let Some(other)=prior.insert(edge,i){adjacency[i].push(other);adjacency[other].push(i);}
            }
        }
        let mut visited=vec![false;faces.len()];let mut components=Vec::new();
        for i in 0..faces.len(){
            b.charge(2,c)?;
            if visited[i]||!positive[i]||!not_free[i]||contradicted[i]{continue;}
            let mut queue=vec![i];let mut face_ids=Vec::new();let mut area=0.;
            visited[i]=true;
            while let Some(face)=queue.pop(){
                b.charge(42,c)?;
                face_ids.push(face);
                let [a,z,u]=faces[face].map(|i|vertices[i]);
                area=finite(area+norm(cross(sub(z,a),sub(u,a))))?;
                for &neighbor in &adjacency[face]{
                    if !visited[neighbor]{visited[neighbor]=true;queue.push(neighbor);}
                }
            }
            components.push((area,i,face_ids));
        }
        if component_count==0||components.len()<component_count{
            return Err("E_UNACCEPTED: insufficient connected original first-hit Character coverage".into());
        }
        b.charge(u64::try_from(components.len())?.checked_mul(u64::from(usize::BITS)*8)
            .ok_or("E_LIMIT: observed patch island ordering")?,c)?;
        // Greatest actually verified metric area, stable fitting-raster face
        // order only to decide equal coverage. No hypotheses are compared.
        components.sort_unstable_by(|a,z|z.0.total_cmp(&a.0).then_with(||a.1.cmp(&z.1)));
        let mut selected=vec![false;faces.len()];
        for (_,_,row) in components.into_iter().take(component_count){for i in row{
            b.charge(4,c)?;selected[i]=true;
        }}
        Ok((selected.into_iter().enumerate().filter_map(|(i,keep)|keep.then_some(i)).collect::<Vec<_>>(),unsupported,rejected))
    })();
    b.live_bytes=initial;
    let (selected,unsupported,rejected)=computed?;
    b.reserve(u64::try_from(selected.capacity())?.checked_mul(8).ok_or("E_LIMIT: exact selected Character face IDs")?)?;
    Ok((selected,unsupported,rejected))
}

pub(super) fn surface(evidence:&Evidence,sources:&Value,domain:Domain,original:&Value,request:&Value,
    role:&str,p:&Policy,appearance:Option<Value>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    surface_impl(evidence,sources,domain,original,request,role,p,appearance,false,b,c)
}

fn fitting_chart(evidence:&Evidence,sources:&Value,domain:Domain,original:&Value,request:&Value,
    role:&str,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    surface_impl(evidence,sources,domain,original,request,role,p,None,true,b,c)
}

fn surface_impl(evidence:&Evidence,sources:&Value,domain:Domain,original:&Value,request:&Value,
    role:&str,p:&Policy,appearance:Option<Value>,fit_only:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let primary=count(&request["topologySource"])?;
    let maximum_edge=positive(&request["maximumPatchEdgeMetres"])?;
    let partial_cells=match request.get("allowTriangularObservedCells"){
        Some(value)=>value.as_bool().ok_or("E_TYPE: signed three-corner open depth cell admission")?,
        None=>false,
    };
    let max_sigma=positive(&request["maximumHeldoutRayErrorSigma"])?;
    let selected_character_subset=request["retainObservedCharacterPatch"]==true&&request["keepIndependentlyObservedSubset"]==true;
    if (!selected_character_subset||!request["boundaryLoops"].is_null())&&count(&request["boundaryLoops"])?==0{
        return Err("E_TYPE: open depth reconstruction requires an admitted boundary".into());
    }
    let selected=evidence.reports.iter().find(|r|r["source"].as_u64()==Some(primary as u64)&&r["partition"]=="fit")
        .ok_or("E_EVIDENCE: exact primary fitting view for a native open depth patch")?;
    let fit_state=selected["state"].as_str().filter(|state|matches!(*state,"source-asserted-measured"|"owned-inferred"))
        .ok_or("E_BINDING: exact primary fitting source measurement authority")?;
    b.reserve(u64::try_from(evidence.reports.len())?.checked_mul(96).ok_or("E_LIMIT: exact measured original depth scope")?)?;
    let mut measured=BTreeSet::new();
    for row in &evidence.reports{
        b.charge(16,c)?;
        if row["state"]=="source-asserted-measured"{measured.insert(count(&row["source"])?);}
    }
    let width=count(&selected["width"])?;let height=count(&selected["height"])?;
    let sources=array(sources)?;
    let mut holding=BTreeMap::new();let mut registered_centers=BTreeMap::new();
    for report in &evidence.reports{
        b.charge(128,c)?;
        let index=count(&report["source"])?;
        if fit_only&&report["partition"]=="heldout"{continue;}
        let source=sources.get(index).ok_or("E_EVIDENCE: actual independent patch capture")?;
        let projection=source_report_camera(source,report)?;
        let is_registered=!report["calibrationRegistration"].is_null();
        let is_heldout=report["partition"]=="heldout";
        if is_registered||is_heldout{
            let centre=camera_center(projection,p.rank)?;
            if is_registered{b.reserve(128)?;registered_centers.insert(index,centre);}
            if is_heldout{
                if report["state"]!="source-asserted-measured"{
                    return Err("E_EVIDENCE: inferred depth is not independent measured open-surface support".into());
                }
                b.reserve(128)?;holding.insert(index,centre);
            }
        }
    }
    if !fit_only&&holding.is_empty(){return Err("E_EVIDENCE: an independent calibrated open-surface view is required".into());}
    let by_pixel=evidence.samples.iter().filter(|v|v.source==primary&&!v.heldout).map(|s|(s.pixel,s)).collect::<BTreeMap<_,_>>();
    let fusion=request.get("fitViewFusion").filter(|v|!v.is_null()).map(FitPolicy::read).transpose()?;
    let mut fused=BTreeMap::new();
    if let Some(fusion)=fusion.as_ref(){
        if fit_state!="source-asserted-measured"{
            return Err("E_EVIDENCE: inferred primary depth is an original hypothesis, not a measured multiview fit contributor".into());
        }
        let scratch=b.live_bytes;
        let mut views=Vec::new();let mut view_index=BTreeMap::new();
        let representatives=independent_fit_representatives(&evidence.reports,sources,primary,b,c)?;
        b.reserve(u64::try_from(representatives.len())?.checked_mul(16).ok_or("E_LIMIT: retained independent fit representative pointers")?)?;
        for row in representatives{
            let source=count(&row["source"])?;
            let raw=array(source_report_camera(sources.get(source).ok_or("E_EVIDENCE: actual secondary fitting capture")?,row)?)?;
            if raw.len()!=3{return Err("E_CAMERA: actual secondary fitting camera".into());}
            let projection=[vector(&raw[0])?,vector(&raw[1])?,vector(&raw[2])?];
            b.reserve(384)?;
            view_index.insert(source,views.len());
            views.push(FitView{projection,width:count(&row["width"])?,height:count(&row["height"])?,by_pixel:BTreeMap::new()});
        }
        if views.len()<fusion.minimum_views{
            return Err("E_EVIDENCE: insufficient distinct measured fitting views for requested open-patch fusion".into());
        }
        for sample in &evidence.samples{
            b.charge(16,c)?;
            if sample.heldout{continue;}
            if let Some(&index)=view_index.get(&sample.source){
                b.reserve(96)?;
                if views[index].by_pixel.insert(sample.pixel,sample).is_some(){
                    return Err("E_BINDING: duplicate actual original secondary fitting pixel".into());
                }
            }
        }
        let origin=camera_center(source_report_camera(sources.get(primary).ok_or("E_EVIDENCE: exact primary fitting view")?,selected)?,p.rank)?;
        for (&pixel,sample) in &by_pixel{
            b.charge(32,c)?;
            if let Some(point)=fitting_depth(domain.world(sample.point)?,sample,origin,&views,domain,fusion,p.min_normal,b,c)?{
                b.reserve(128)?;fused.insert(pixel,point);
            }
        }
        drop((views,view_index));b.live_bytes=scratch;
        b.reserve(u64::try_from(fused.len())?.checked_mul(128).ok_or("E_LIMIT: retained fused original depth rays")?)?;
    }
    let mut mapped=BTreeMap::<usize,usize>::new();
    let mut vertices=Vec::<Point>::new();let mut fit_pixels=Vec::new();let mut multi_view_support=Vec::new();let mut normals=Vec::<Point>::new();
    let mut faces=Vec::<[usize;3]>::new();
    let mut counter=0usize;let mut triangular_cells=0usize;
    for y in 0..height.saturating_sub(1){for x in 0..width.saturating_sub(1){
        b.charge(56,c)?;
        let a=y.checked_mul(width).and_then(|v|v.checked_add(x)).ok_or("E_LIMIT: open depth cell incidence")?;
        let ids=[a,a+1,a+width+1,a+width];
        let samples=ids.map(|i|by_pixel.get(&i).copied().filter(|_|fusion.is_none()||fused.contains_key(&i)));
        let mut supported=[0usize;4];let mut available=0usize;
        for (index,sample) in samples.iter().enumerate(){
            if sample.is_some(){supported[available]=index;available+=1;}
        }
        if available<3||available==3&&!partial_cells{continue;}
        let mut world=[[0.;3];4];
        for &i in &supported[..available]{
            let sample=samples[i].ok_or("E_INVARIANT: retained measured open surface source corner")?;
            let (original,uncertainty)=if let Some((point,_,error))=fused.get(&ids[i]){(*point,*error)}else{
                (domain.world(sample.point)?,sample.sigma*domain.size)
            };
            world[i]=original.map(|value|f64::from(value as f32));
            let displacement=norm(sub(original,world[i]));
            if !displacement.is_finite()||displacement>uncertainty{
                return Err("E_RANGE: conventional precision exceeds actual measured open patch uncertainty".into());
            }
        }
        let score=|triangles:&[[usize;3]]| -> Option<f64>{
            let mut max=0f64;
            for &face in triangles{
                let [a,z,u]=face.map(|i|world[i]);
                let cross=cross(sub(z,a),sub(u,a));let length=norm(cross);
                if !length.is_finite()||length<=p.min_area*domain.size*domain.size{return None;}
                let normal=scale(cross,1./length);let reference=dot(normal,samples[face[0]]?.normal);
                for k in face{
                    if dot(normal,samples[k]?.normal)*reference.signum()<p.min_normal{return None;}
                }
                for e in [[a,z],[z,u],[u,a]]{let length=norm(sub(e[0],e[1]));
                    if !length.is_finite()||length>maximum_edge{return None;}max=max.max(length);}
            }
            Some(max)
        };
        let full=[[[0,1,2],[0,2,3]],[[0,1,3],[1,2,3]]];
        let observed=[[supported[0],supported[1],supported[2]]];
        let selected:&[[usize;3]]=if available==3{
            if score(&observed).is_none(){continue;}
            triangular_cells+=1;&observed
        }else{
            let scores=[score(&full[0]),score(&full[1])];
            match scores{
                [Some(a),Some(z)]=>if a<=z{&full[0]}else{&full[1]},
                [Some(_),None]=>&full[0],[None,Some(_)]=>&full[1],[None,None]=>continue,
            }
        };
        for &face in selected{
            b.charge(64,c)?;
            if faces.len()>=p.faces{return Err("E_LIMIT: complete explicit open patch triangle extent".into());}
            let [a,z,u]=face.map(|i|world[i]);
            let normal=cross(sub(z,a),sub(u,a));
            let mut face=face;
            let source=samples[face[0]].ok_or("E_INVARIANT: retained open surface face source corner")?;
            if dot(normal,source.normal)<0.{face.swap(1,2);}
            let mut actual=[0;3];
            for (slot,i) in face.into_iter().enumerate(){
                let pix=ids[i];
                let index=if let Some(value)=mapped.get(&pix){*value}else{
                    let index=vertices.len();
                    if index>=p.vertices{return Err("E_LIMIT: complete explicit open patch vertex extent".into());}
                    mapped.insert(pix,index);vertices.push(world[i]);fit_pixels.push(pix);
                    multi_view_support.push(fused.get(&pix).map(|(_,views,error)|json!({
                        "additionalFittingViews":views,"localAssimilationScaleMetres":error})).unwrap_or(Value::Null));
                    normals.push([0.;3]);index
                };
                actual[slot]=index;
            }
            let oriented=cross(sub(vertices[actual[1]],vertices[actual[0]]),sub(vertices[actual[2]],vertices[actual[0]]));
            for i in actual{normals[i]=add(normals[i],oriented);}
            faces.push(actual);
        }
        counter+=1;
    }}
    if faces.is_empty(){return Err("E_UNACCEPTED: actual fitting depth contains no supported open patch cells".into());}
    if fit_only{
        if fit_state!="source-asserted-measured"||fusion.is_some(){
            return Err("E_EVIDENCE: registered shared chart needs the actual original fitting rasters, not a pre-fused estimate".into());
        }
        let needed=u64::try_from(vertices.len())?.checked_mul(240).and_then(|n|n.checked_add(u64::try_from(faces.len()).ok()?.checked_mul(180)?))
            .ok_or("E_LIMIT: exact original fitting chart output")?;
        b.reserve(needed)?;b.charge(needed.div_ceil(16)+1,c)?;
        return Ok(json!({"vertices":vertices,"triangles":faces,"fitPixels":fit_pixels}));
    }
    let mut edges=BTreeMap::<[usize;2],(usize,Option<(usize,usize)>)>::new();
    for face in &faces{for k in 0..3{
        b.charge(8,c)?;
        let a=face[k];let z=face[(k+1)%3];let entry=edges.entry(edge(a,z)).or_insert((0,None));
        if entry.0>=2||entry.1==Some((a,z)){return Err("E_TOPOLOGY: actual open patch has incoherent shared edge incidence".into());}
        entry.0+=1;entry.1=Some((a,z));
    }}
    let mut candidate_coverage=Value::Null;
    if selected_character_subset{
        let total=faces.len();
        let (retained,unseen,contradicted)=measured_face_subset(&vertices,&faces,evidence,domain,&measured,&holding,
            &registered_centers,count(&request["connectedComponents"])?,max_sigma,p,b,c)?;
        let removed=total-retained.len();
        candidate_coverage=json!({"fittedCandidateFaces":total,"retainedFittingRasterFaceIds":retained,
            "omittedWithoutIndependentFirstHitFaces":unseen,"omittedContradictedByOriginalFaces":contradicted,
            "omittedOtherIndependentlySupportedIslandFaces":removed.checked_sub(unseen+contradicted)
                .ok_or("E_INVARIANT: exclusive observed patch candidate outcomes")?,
            "omittedGeometryState":"not-constructed-in-retained-representation","wholeCharacterCoverageCertified":false});
        if removed>0{
            b.reserve(u64::try_from(vertices.len())?.checked_mul(144).and_then(|n|
                n.checked_add(u64::try_from(retained.len()).ok()?.checked_mul(32)?))
                .ok_or("E_LIMIT: old and compact Character measured patch arrays")?)?;
            let mut remap=vec![usize::MAX;vertices.len()];
            let mut next_vertices=Vec::new();let mut next_pixels=Vec::new();let mut next_support=Vec::new();
            let mut next_faces=Vec::new();next_faces.try_reserve_exact(retained.len())?;
            for id in retained{
                b.charge(64,c)?;
                let mut row=faces[id];
                for v in &mut row{
                    let old=*v;
                    if remap[old]==usize::MAX{
                        remap[old]=next_vertices.len();next_vertices.push(vertices[old]);
                        next_pixels.push(fit_pixels[old]);next_support.push(std::mem::take(&mut multi_view_support[old]));
                    }
                    *v=remap[old];
                }
                next_faces.push(row);
            }
            vertices=next_vertices;fit_pixels=next_pixels;multi_view_support=next_support;faces=next_faces;
            normals=vec![[0.;3];vertices.len()];
            edges.clear();
            for face in &faces{
                b.charge(36,c)?;
                let [a,z,u]=face.map(|v|vertices[v]);let normal=cross(sub(z,a),sub(u,a));
                for &v in face{normals[v]=add(normals[v],normal);}
                for k in 0..3{edges.entry(edge(face[k],face[(k+1)%3])).or_insert((0,None)).0+=1;}
            }
        }
    }
    let boundary_edges=edges.values().filter(|(count,_)|*count==1).count();
    if boundary_edges==0{return Err("E_TOPOLOGY: independent open depth patch may not manufacture a closed surface".into());}
    for normal in &mut normals{
        b.charge(8,c)?;let length=norm(*normal);
        if !length.is_finite()||length==0.{return Err("E_TOPOLOGY: open patch shading orientation is unresolved".into());}
        *normal=scale(*normal,1./length);
    }
    let retained_topology=if request["retainObservedCharacterPatch"]==true{
        let actual=crate::owned_surface::inspect_measured_open_topology(&vertices,&faces,b,c)?;
        if actual[0]!=count(&request["connectedComponents"])?
            || (!request["boundaryLoops"].is_null()&&actual[1]!=count(&request["boundaryLoops"])?)
            || (!request["genusSum"].is_null()&&actual[2]!=count(&request["genusSum"])?){
            return Err("E_UNACCEPTED: measured open Character patch disagrees with its enrolled topology".into());
        }
        Some(actual)
    }else{None};
    let bvh=Bvh::build(faces.len(),8,|i|Ok(faces[i].map(|v|vertices[v])),b,c)?;
    let verdict=(||->Result<_>{
        let (pairs,hits)=bvh.surface_intersections(&faces,p.pairs,1,b,c)?;
        if !hits.is_empty(){return Err("E_UNACCEPTED: actual open depth triangles self-intersect".into());}
        let mut checks=vec![0usize;faces.len()];let mut no_coverage=0usize;let mut boundary_only=0usize;let mut max_error=0f64;
        let mut samples=Vec::new();let mut free=Vec::new();
        for sample in evidence.samples.iter().filter(|s|s.heldout){
            b.charge(128,c)?;
            let origin=*holding.get(&sample.source).ok_or("E_EVIDENCE: actual independent open surface viewing ray")?;
            let direction=sub(domain.world(sample.point)?,origin);let length=norm(direction);
            let sigma=sample.sigma*domain.size/length;
            if !sigma.is_finite()||sigma<=0.{return Err("E_EVIDENCE: actual independent ray uncertainty".into());}
            samples.push(json!({"origin":origin,"direction":direction,"sigmaParameter":sigma,"normal":sample.normal,
                "originalSource":sample.source,"originalPixel":sample.pixel}));
            let Some(hit)=bvh.closest(GeometricRay{origin,direction},Interval::open(0.,f64::INFINITY),&[],b,c)?else{no_coverage+=1;continue;};
            let as_sigma=|t:f64|->Result<f64>{finite((t-1.).abs()/sigma)};
            let error=as_sigma(hit.parameter_bounds[0])?.max(as_sigma(hit.parameter_bounds[1])?);
            if error>max_sigma{return Err("E_UNACCEPTED: independently reopened open-surface first hit violates its depth uncertainty".into());}
            let [a,z,u]=faces[hit.index].map(|i|vertices[i]);let normal=cross(sub(z,a),sub(u,a));
            let aligned=dot(normal,sample.normal).abs()/norm(normal);
            if !aligned.is_finite()||aligned<p.min_normal{
                return Err("E_UNACCEPTED: actual first-hit tangent plane disagrees with independent normal observation".into());
            }
            max_error=max_error.max(error);
            if hit.barycentric_bounds.iter().any(|v|v[0]<=0.){boundary_only+=1;continue;}
            checks[hit.index]=checks[hit.index].checked_add(1).ok_or("E_LIMIT: actual open surface support count")?;
        }
        if checks.iter().any(|v|*v==0){
            return Err("E_UNACCEPTED: not every explicit open triangle is independently visible and verified".into());
        }
        let mut non_measured_free=0usize;
        for ray in &evidence.rays{
            b.charge(64,c)?;
            if !measured.contains(&ray.source){non_measured_free+=1;continue;}
            let origin=if let Some(origin)=registered_centers.get(&ray.source){*origin}else{domain.world(ray.origin)?};
            let end=domain.world(ray.end)?;
            let direction=sub(end,origin);
            free.push(json!({"origin":origin,"direction":direction,"originalSource":ray.source,"originalPixel":ray.pixel}));
            if direction.iter().all(|v|*v==0.){return Err("E_EVIDENCE: open-surface free-space ray has no extent".into());}
            if bvh.closest(GeometricRay{origin,direction},Interval::closed(0.,1.),&[],b,c)?.is_some(){
                return Err("E_UNACCEPTED: actual open surface intrudes into measured free space".into());
            }
        }
        Ok((pairs,checks,no_coverage,boundary_only,max_error,samples,free,non_measured_free))
    })();
    let held=bvh.resident_bytes();drop(bvh);b.release(held);
    let(pairs,checks,no_coverage,boundary_only,max_error,samples,free,non_measured_free)=verdict?;
    let measured_free=free.len();
    let mut uv=Vec::new();uv.try_reserve_exact(fit_pixels.len())?;
    let mut texel_error=0f64;
    for pixel in &fit_pixels{
        b.charge(32,c)?;
        let (x,y)=((*pixel%width)as f64,(*pixel/width)as f64);
        if appearance.is_some(){
            let coordinate=[(x+0.5)/width as f64,(y+0.5)/height as f64];
            let error=[width as f64,height as f64].into_iter().zip(coordinate).zip([x+0.5,y+0.5])
                .map(|((extent,uv),center)|(extent*f64::from(uv as f32)-center).abs()).fold(0f64,f64::max);
            if !error.is_finite()||error>=0.5{return Err("E_RANGE: conventional UV projection leaves the independently registered original texel".into());}
            texel_error=texel_error.max(error);uv.push(coordinate);
        }else{uv.push([x/(width-1)as f64,y/(height-1)as f64]);}
    }
    let component=json!({"id":original["id"],"vertices":vertices,"triangles":faces,"normals":normals,"uv":uv,
        "material":original["material"],"weights":[],"joint_indices":[],"faceLabels":vec![role;checks.len()],
        "reconstructionEvidence":{"schema":"asterion.open-depth-sheet-kept-observations/1","fittingView":primary,
            "fitMeasurementAuthority":fit_state,"maximumPortableUvProjectionErrorTexels":appearance.is_some().then_some(texel_error),
            "registeredOriginalAppearance":appearance,"fitPixels":fit_pixels,"multiViewPerVertex":multi_view_support,"heldoutHitsPerFace":checks,"maximumHeldoutRaySigma":max_error,
            "fittingOriginalSubsetCoverage":candidate_coverage,
            "faceIndexSpace":"retained original world patch; omitted candidates have no geometric authority",
            "canonicalFact":false,"unobservedRegionAuthority":"not constructed by this open depth operation"}});
    Ok(json!({"component":component,"exportEvidence":{"component":original["id"],"maximumHeldoutRayErrorSigma":max_sigma,
            "minimumFacingCosine":p.min_normal,"heldout":samples,"free":free,
            "registeredSourceAppearance":appearance.as_ref().map(|source|json!({
                "registration":source,"fitDepthSource":primary,"fitPixels":fit_pixels})),
            "pinnedCaptures":evidence.reports.iter().map(|report|json!({"source":report["source"],"partition":report["partition"],
                "resourcePin":report["resourcePin"],"measurementState":report["state"],
                "registeredCamera":(!report["calibrationRegistration"].is_null()).then(||json!({
                    "originalSha256":report["sha256"],"positiveCameraRankThreshold":p.rank,
                    "registeredProjection":report["camera"],"rasterExtent":[report["width"],report["height"]],
                "calibrationLandmarks":report["calibrationRegistration"]["actualCalibrationWorldLandmarks"]
                }))})).collect::<Vec<_>>()},
        "report":{"kind":"registered-open-depth-patch","supportedCells":counter,"threeCornerObservedCells":triangular_cells,
        "boundaryEdges":boundary_edges,"verifiedObservedCharacterTopology":retained_topology.map(|[components,boundaries,genus]|json!({
            "connectedComponents":components,"boundaryLoops":boundaries,"genusSum":genus,"closedVertexLinkTopology":false})),
        "actualSelfIntersectionPairChecks":pairs,"outsideHoldoutRays":no_coverage,
        "multiViewFitRequested":fusion.is_some(),"multiViewFitJointRaySupport":fusion.is_some(),
        "sharedOriginalCalibrationSigmaMetres":fusion.as_ref().map(|v|v.shared_sigma),"supportedFittingVerticesBeforeMeshing":if fusion.is_some(){Some(fused.len())}else{None},"boundaryOnlyHoldoutRays":boundary_only,
        "eachTriangleIndependentlyObserved":true,"freeSpaceRayChecks":measured_free,
        "freeSpaceHypothesesNotUsedForIndependentProof":non_measured_free,
        "maximumHeldoutRayErrorSigma":max_error,"independentAcceptance":"pending"}}))
}

pub(crate) fn observe_reopened_texture(witness:&Value,component:&Value,decoded_uv:&Value,decoded_material_hashes:&Value,tolerance:f64,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let source=&witness["registeredSourceAppearance"];
    if source.is_null(){return Ok(None);}
    let registration=&source["registration"];
    if registration["schema"]!="asterion.native-depth-aligned-rgba/1"||registration["coordinateConvention"]!="top-left-source-texel-centres"
        ||registration["materialIndex"]!=component["material"]||component["uvMode"]!="preserved"||!tolerance.is_finite()||tolerance<0.{
        return Err("E_EXPORT: exact enrolled original color atlas scope did not survive preparation".into());
    }
    let depth_hash=digest(&registration["depthSourceSha256"])?;
    let primary=count(&source["fitDepthSource"])?;
    let mut original_authority=None;
    for capture in array(&witness["pinnedCaptures"])?{
        b.charge(32,c)?;
        if count(&capture["source"])?!=primary{continue;}
        if original_authority.is_some()||capture["partition"]!="fit"||capture["measurementState"]!="source-asserted-measured"
            ||capture["resourcePin"]["sha256"].as_str()!=Some(depth_hash){
            return Err("E_EXPORT: original texture camera no longer matches its retained measured depth authority".into());
        }
        original_authority=Some(capture);
    }
    let authority=original_authority.ok_or("E_EXPORT: exact registered original depth capture is missing")?;
    let registered_hash=digest(&registration["textureRgbaSha256"])?;
    let material=count(&registration["materialIndex"])?;
    if decoded_material_hashes.get(material).and_then(Value::as_str)!=Some(registered_hash){
        return Err("E_EXPORT: independently decoded material does not match original registered RGBA bytes".into());
    }
    let extent=array(&registration["extent"])?;
    if extent.len()!=2{return Err("E_BINDING: original atlas extent".into());}
    let width=count(&extent[0])?;let height=count(&extent[1])?;
    let pixels=width.checked_mul(height).filter(|v|*v>0).ok_or("E_LIMIT: actual original registered texture extent")?;
    let source_pixels=array(&source["fitPixels"])?;
    b.with_live_scope(|b|->Result<()>{
        let registered=&authority["registeredCamera"];
        let excluded=if registered.is_null(){BTreeSet::new()}else{
            if registered["originalSha256"].as_str()!=Some(depth_hash){
                return Err("E_EXPORT: retained original texture camera is not for its exact decoded original".into());
            }
            frame_registration::camera_aperture(array(&registered["calibrationLandmarks"])?,
                Some([width,height]),b,c)?.0
        };
        let mut seen=BTreeSet::new();
        for original in source_pixels{
            b.charge(16,c)?;
            let index=count(original)?;
            if index>=pixels||excluded.contains(&index)||seen.contains(&index){
                return Err("E_BINDING: original registered pixel incidence is repeated, used in camera calibration or out of bounds".into());
            }
            b.reserve(96)?;seen.insert(index);
        }
        Ok(())
    })?;
    let actual=array(decoded_uv)?;let ancestry=array(&component["sourceVertexWeights"])?;
    if actual.len()!=ancestry.len(){return Err("E_EXPORT: registered appearance ancestry does not cover decoded UVs".into());}
    for (uv,origins) in actual.iter().zip(ancestry){
        let actual=vector::<2>(uv)?;
        let weights=array(origins)?;
        if weights.is_empty(){return Err("E_BINDING: independently bound original texture vertex ancestry".into());}
        let mut expected=[Range::exact(0.);2];let mut sum=Range::exact(0.);
        for row in weights{
            b.charge(48,c)?;
            let row=array(row)?;
            if row.len()!=2{return Err("E_BINDING: actual planar original source-weight record".into());}
            let index=count(&row[0])?;
            let pixel=count(source_pixels.get(index).ok_or("E_BINDING: original registered source pixel index")?)?;
            if pixel>=pixels{return Err("E_BINDING: original registered pixel falls outside its enrolled image".into());}
            let weight=real(&row[1])?;
            if !(0. ..=1.).contains(&weight){return Err("E_BINDING: actual nonnegative native appearance source weights".into());}
            let weight=Range::exact(weight);sum=sum.add(weight);
            for (k,(at,extent)) in [(pixel%width,width),(pixel/width,height)].into_iter().enumerate(){
                if weights.len()==1&&weight.low==1.&&weight.high==1.{
                    let decoded=Range::exact(actual[k]).mul(Range::exact(extent as f64));
                    if !decoded.defined||decoded.low<at as f64||decoded.high>=(at+1)as f64{
                        return Err("E_EXPORT: decoded unchanged vertex left its original measured texel".into());
                    }
                }
                let normalized=Range::exact(at as f64).add(Range::exact(0.5)).div(Range::exact(extent as f64));
                expected[k]=expected[k].add(weight.mul(normalized));
            }
        }
        if !sum.defined||sum.low<1.-1e-8||sum.high>1.+1e-8{
            return Err("E_EXPORT: registered texture source weights no longer partition unity".into());
        }
        for i in 0..2{
            let error=Range::exact(actual[i]).sub(expected[i]);
            if !error.defined||error.low< -tolerance||error.high>tolerance{
                return Err("E_EXPORT: decoded native texture coordinate departed from its exact original source pixel blend".into());
            }
        }
    }
    b.reserve(2048)?;
    Ok(Some(json!({"state":"independently-rebound-original-registered-texture-coordinates",
        "decodedVertices":actual.len(),"textureRgbaSha256":registration["textureRgbaSha256"],
        "materialIndex":registration["materialIndex"],"coordinateScope":"source-texel-centres-with-independently-checked-topology-ancestry"})))
}

// Deliberately replay the original admitted independent rays against the
// actual prepared, material-partition-reassembled conventional geometry.
// An initial patch result, a prior native mesh or a selected hit at a shared
// edge does not establish a final decoded face's depth support.
struct ReopenedCapture{
    heldout:bool,measured:bool,centre:Option<Point>,calibration_pixels:BTreeSet<usize>
}
impl ReopenedCapture{
    fn check_ray(&self,ray:&Value)->Result<Point>{
        let origin=vector(&ray["origin"])?;
        if let Some(centre)=self.centre{
            if centre!=origin||self.calibration_pixels.contains(&count(&ray["originalPixel"])?){
                return Err("E_BINDING: reopened ray no longer starts at its derived camera or reuses a calibration pixel".into());
            }
        }
        Ok(origin)
    }
}
pub(crate) fn observe_reopened(witness:&Value,vertices:&[Point],faces:&[[usize;3]],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let cap=positive(&witness["maximumHeldoutRayErrorSigma"])?;
    let cosine=positive(&witness["minimumFacingCosine"])?;
    if cosine>1.||vertices.is_empty()||faces.is_empty(){return Err("E_TYPE: actual reopened open-depth mesh and angular tolerance".into());}
    let baseline=b.live_bytes;
    let result=(||->Result<Value>{
    let mut capture=BTreeMap::new();
    for row in array(&witness["pinnedCaptures"])?{
        b.charge(64,c)?;b.reserve(224)?;
        let index=count(&row["source"])?;
        let pin=&row["resourcePin"];
        digest(&pin["sha256"])?;
        let heldout=row["partition"]=="heldout";
        let measured=match row["measurementState"].as_str(){
            Some("source-asserted-measured")=>true,
            Some("owned-inferred") if !heldout=>false,
            None if row["measurementState"].is_null()=>heldout, // Prior signed writer only admitted measured held-out rows.
            _=>return Err("E_BINDING: exact reopened original depth measurement role".into()),
        };
        let registered=&row["registeredCamera"];
        let mut calibration_pixels=BTreeSet::new();
        let centre=if registered.is_null(){None}else{
            if !measured||registered["originalSha256"]!=pin["sha256"]{return Err("E_BINDING: registered ray source lost its exact original measurement".into());}
            let rank=positive(&registered["positiveCameraRankThreshold"])?;
            if rank>=1.{return Err("E_SCOPE: original camera rank admission".into());}
            let raster=registered.get("rasterExtent").filter(|v|!v.is_null()).map(|value|->Result<_>{
                let values=array(value)?;
                if values.len()!=2{return Err("E_BINDING: exact source camera raster dimensions".into());}
                Ok([count(&values[0])?,count(&values[1])?])
            }).transpose()?;
            calibration_pixels=frame_registration::camera_aperture(array(&registered["calibrationLandmarks"])?,
                raster,b,c)?.0;
            if calibration_pixels.is_empty(){return Err("E_BINDING: registered camera omitted its original calibration aperture".into());}
            Some(camera_center(&registered["registeredProjection"],rank)?)
        };
        if pin["revision"].as_str().is_none_or(|v|v.is_empty()||v=="self")||
            pin["namespace"].as_str().is_none_or(str::is_empty)||pin["object"].as_str().is_none_or(str::is_empty)||
            !matches!(row["partition"].as_str(),Some("fit"|"heldout"))||
            capture.insert(index,ReopenedCapture{heldout,measured,centre,calibration_pixels}).is_some(){
            return Err("E_BINDING: exact independent original open-depth capture identity".into());
        }
    }
        b.reserve(u64::try_from(faces.len())?.checked_mul(64).ok_or("E_LIMIT: actual decoded open-depth coverage table")?)?;
        let tree=Bvh::build(faces.len(),8,|i|Ok(faces[i].map(|v|vertices[v])),b,c)?;
        let mut covered=vec![0usize;faces.len()];let mut edge_only=0usize;let mut outside=0usize;let mut error=0f64;
        for row in array(&witness["heldout"])?{
            b.charge(128,c)?;
            let source=capture.get(&count(&row["originalSource"])?).filter(|r|r.heldout&&r.measured)
                .ok_or("E_BINDING: only original measured held-out captures may qualify final open faces")?;
            let origin=source.check_ray(row)?;let direction=vector(&row["direction"])?;
            let sigma=positive(&row["sigmaParameter"])?;let normal=vector(&row["normal"])?;
            if norm(direction)<=0.||!(0.99..=1.01).contains(&norm(normal)){
                return Err("E_EVIDENCE: actual retained original depth ray and observed unit normal".into());
            }
            let Some(hit)=tree.closest(GeometricRay{origin,direction},Interval::open(0.,f64::INFINITY),&[],b,c)?
                else{outside+=1;continue;};
            let residual=finite((hit.parameter_bounds[0]-1.).abs().max((hit.parameter_bounds[1]-1.).abs())/sigma)?;
            if residual>cap{return Err("E_UNACCEPTED: actual decoded open surface contradicts independently measured first-hit depth".into());}
            let [a,z,u]=faces[hit.index].map(|i|vertices[i]);
            let native=cross(sub(z,a),sub(u,a));
            let aligned=dot(native,normal).abs()/norm(native);
            if !aligned.is_finite()||aligned<cosine{
                return Err("E_UNACCEPTED: actual decoded open-surface tangent contradicts original independent observation".into());
            }
            error=error.max(residual);
            if hit.barycentric_bounds.iter().any(|v|v[0]<=0.){edge_only+=1;continue;}
            covered[hit.index]=covered[hit.index].checked_add(1).ok_or("E_LIMIT: decoded face independent hit count")?;
        }
        if covered.iter().any(|v|*v==0){
            return Err("E_UNACCEPTED: some final decoded open-surface faces lack a strictly interior independent measured first hit".into());
        }
        let mut free_count=0usize;let mut skipped_unproved_free=0usize;
        for row in array(&witness["free"])?{
            b.charge(64,c)?;
            let source=capture.get(&count(&row["originalSource"])?)
                .ok_or("E_BINDING: actual open-surface free-space measurement is not from its original captures")?;
            if !source.measured{skipped_unproved_free+=1;continue;}
            let origin=source.check_ray(row)?;let direction=vector(&row["direction"])?;
            if norm(direction)<=0.||tree.closest(GeometricRay{origin,direction},Interval::closed(0.,1.),&[],b,c)?.is_some(){
                return Err("E_UNACCEPTED: actual decoded open surface contradicts signed measured free space".into());
            }
            free_count+=1;
        }
        Ok(json!({"state":"verified-reopened-open-depth-surface","decodedTriangles":faces.len(),
            "strictInteriorHeldoutHitsPerDecodedFace":covered,"maximumHeldoutRayErrorSigma":error,"checkedFreeSpaceRays":free_count,
            "freeSpaceHypothesesNotUsedForIndependentProof":skipped_unproved_free,
            "boundaryOnlyHoldoutRays":edge_only,"outsideHoldoutRays":outside,
            "independentlyReboundRegisteredCameraCount":capture.values().filter(|r|r.centre.is_some()).count(),
            "scope":"original calibrated held-out first-hit replay against actual decoded world geometry"}))
    })();
    b.live_bytes=baseline;
    let value=result?;
    let size=crate::native_program::value_bytes(&value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(size)?;b.charge(size.div_ceil(16)+1,c)?;Ok(value)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn original_open_depth_color_binding_checks_exact_coenrolled_rgba_bytes(){
        use sha2::{Digest,Sha256};
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<24);
        let depth="c".repeat(64);let colors=[96u8;36];
        let primary=json!({"sha256":depth,"resourcePin":{"sha256":depth},"value":{"measurementState":"source-asserted-measured","width":3,"height":3}});
        let registration=json!({"schema":"asterion.native-depth-aligned-rgba/1","component":"sheet","materialIndex":0,
            "coordinateConvention":"top-left-source-texel-centres","depthSourceSha256":depth,"textureRgbaSha256":format!("{:x}",Sha256::digest(colors))});
        let mut material=json!({"texture_rgba":{"shape":[3,3,4],"values":colors.to_vec()}});
        assert_eq!(registered_primary_texture(&registration,"sheet",0,&material,&primary,&mut b,&c).unwrap()["extent"],json!([3,3]));
        material["texture_rgba"]["values"][0]=json!(95);
        assert!(registered_primary_texture(&registration,"sheet",0,&material,&primary,&mut b,&c).is_err());
    }
    #[test]
    fn decoded_open_sheet_must_preserve_the_actual_registered_original_pixel_blend(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<24);
        let witness=json!({"registeredSourceAppearance":{"registration":{
            "schema":"asterion.native-depth-aligned-rgba/1","coordinateConvention":"top-left-source-texel-centres",
            "materialIndex":0,"depthSourceSha256":"a".repeat(64),"textureRgbaSha256":"b".repeat(64),
            "extent":[4,4]},"fitDepthSource":0,"fitPixels":[0,2]},
            "pinnedCaptures":[{"source":0,"partition":"fit","measurementState":"source-asserted-measured",
                "resourcePin":{"sha256":"a".repeat(64)}}]});
        let component=json!({"material":0,"uvMode":"preserved","sourceVertexWeights":[[[0,0.5],[1,0.5]]]});
        let actual_bytes=json!(["b".repeat(64)]);
        assert!(observe_reopened_texture(&witness,&component,&json!([[0.375,0.125]]),&actual_bytes,1e-6,&mut b,&c).unwrap().is_some());
        assert!(observe_reopened_texture(&witness,&component,&json!([[0.625,0.125]]),&actual_bytes,1e-6,&mut b,&c).is_err());
        assert!(observe_reopened_texture(&witness,&component,&json!([[0.375,0.125]]),&json!(["e".repeat(64)]),1e-6,&mut b,&c).is_err());
        let mut contaminated=witness.clone();
        contaminated["pinnedCaptures"][0]["registeredCamera"]=json!({"originalSha256":"a".repeat(64),
            "calibrationLandmarks":[{"pixel":5,"localCalibrationStencilPixels":[0,1,2,4,5,6,8,9,10]}]});
        assert!(observe_reopened_texture(&contaminated,&component,&json!([[0.375,0.125]]),&actual_bytes,1e-6,&mut b,&c).is_err());
        let unchanged=json!({"material":0,"uvMode":"preserved","sourceVertexWeights":[[[0,1.]]]});
        assert!(observe_reopened_texture(&witness,&unchanged,&json!([[0.275,0.125]]),&actual_bytes,0.2,&mut b,&c).is_err());
    }
    #[test]
    fn actual_distinct_fitting_view_adjusts_the_primary_depth_but_not_to_unrelated_geometry(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let sample=|point|Sample{point,depth_camera:None,pixel:0,source:1,heldout:false,normal:[0.,0.,-1.],area:0.01,sigma:0.01,weight:1.};
        let primary=sample([0.2,0.2,0.5]);let observed=sample([0.2,0.2,0.51]);
        let different=sample([0.2,0.2,0.7]);
        let make=|row|FitView{projection:[[100.,0.,0.,-20.],[0.,100.,0.,-20.],[0.,0.,1.,0.]],
            width:3,height:3,by_pixel:BTreeMap::from([(0,row)])};
        let domain=Domain{origin:[0.,0.,0.],size:1.};
        let policy=FitPolicy{maximum_pixels:1.25,maximum_disagreement:1.5,minimum_views:1,shared_sigma:0.};
        let fitted=fitting_depth(primary.point,&primary,[0.;3],&[make(&observed)],domain,&policy,0.05,&mut b,&c).unwrap().unwrap();
        assert_eq!(fitted.1,1);
        assert!(fitted.0[2]>0.5&&fitted.0[2]<0.51);
        assert!(fitting_depth(primary.point,&primary,[0.;3],&[make(&different)],domain,&policy,0.05,&mut b,&c).unwrap().is_none());
    }
    #[test]
    fn actual_thin_native_surface_has_no_closed_back_and_requires_independent_first_hits(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let sample=|point,pixel,source,heldout|Sample{point,depth_camera:None,pixel,source,heldout,normal:[0.,0.,-1.],area:0.01,sigma:0.01,weight:1.};
        let mut evidence=Evidence{samples:vec![
            sample([0.2,0.2,0.5],0,0,false),sample([0.4,0.2,0.5],1,0,false),
            sample([0.2,0.4,0.5],3,0,false),sample([0.4,0.4,0.5],4,0,false),
            sample([0.32,0.23,0.5],0,1,true),sample([0.23,0.32,0.5],1,1,true),
            sample([0.36,0.33,0.5],2,1,true),sample([0.26,0.37,0.5],3,1,true),
        ],rays:vec![Ray{origin:[0.,0.,0.],end:[0.24,0.23,0.44],source:1,pixel:2,heldout:true}],
            reports:vec![json!({"source":0,"partition":"fit","width":3,"height":3,"state":"source-asserted-measured",
                    "resourcePin":{"namespace":"fixture","object":"fitting","revision":"exact-fit","sha256":"a".repeat(64)}}),
                json!({"source":1,"partition":"heldout","width":3,"height":3,"state":"source-asserted-measured",
                    "resourcePin":{"namespace":"fixture","object":"checking","revision":"exact-check","sha256":"b".repeat(64)}})]};
        let projection=json!([[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.]]);
        let sources=Value::Array(evidence.reports.iter_mut().map(|report|{
            report["camera"]=projection.clone();report["frame"]=json!("world");
            report["sha256"]=report["resourcePin"]["sha256"].clone();
            json!({"value":{"projection":projection},"sha256":report["sha256"],"resourcePin":report["resourcePin"]})
        }).collect());
        let request=json!({"topologySource":0,"maximumPatchEdgeMetres":0.5,"maximumHeldoutRayErrorSigma":2.,"boundaryLoops":1});
        let p=Policy::read(&super::super::tests::policy()).unwrap();
        let domain=Domain{origin:[0.,0.,0.],size:1.};let prior=json!({"id":"cloth","material":null});
        let result=surface(&evidence,&sources,domain,&prior,&request,"fabric",&p,None,&mut b,&c).unwrap();
        assert_eq!(result["report"]["boundaryEdges"],4);
        assert_eq!(result["component"]["triangles"].as_array().unwrap().len(),2);
        assert_eq!(result["report"]["eachTriangleIndependentlyObserved"],true);
        // The fitting square still contains both triangles, but the held-out
        // source only actually supports the first one in this narrower crop.
        let mut cropped=Evidence{samples:evidence.samples.clone(),rays:evidence.rays.clone(),reports:evidence.reports.clone()};
        cropped.samples.retain(|row|!row.heldout||row.pixel==0);
        assert!(surface(&cropped,&sources,domain,&prior,&request,"fabric",&p,None,&mut b,&c).is_err());
        let mut k01=request.clone();
        k01["retainObservedCharacterPatch"]=json!(true);
        k01["keepIndependentlyObservedSubset"]=json!(true);
        k01["connectedComponents"]=json!(1);
        k01["boundaryLoops"]=Value::Null;
        let kept=surface(&cropped,&sources,domain,&prior,&k01,"fabric",&p,None,&mut b,&c).unwrap();
        let part=&kept["component"];
        let coverage=&part["reconstructionEvidence"]["fittingOriginalSubsetCoverage"];
        assert_eq!(coverage["retainedFittingRasterFaceIds"],json!([0]));
        assert_eq!(coverage["omittedWithoutIndependentFirstHitFaces"],1);
        assert_eq!(part["reconstructionEvidence"]["fitPixels"],json!([0,4,1]));
        assert_eq!(kept["report"]["verifiedObservedCharacterTopology"]["boundaryLoops"],1);
        let vertices=array(&part["vertices"]).unwrap().iter().map(vector::<3>).collect::<Result<Vec<_>>>().unwrap();
        let observed=observe_reopened(&kept["exportEvidence"],&vertices,&[[0,1,2]],&mut b,&c).unwrap();
        assert_eq!(observed["strictInteriorHeldoutHitsPerDecodedFace"],json!([1]));
        cropped.samples.retain(|row|!row.heldout);
        assert!(surface(&cropped,&sources,domain,&prior,&k01,"fabric",&p,None,&mut b,&c).is_err());

        let mut partial=Evidence{samples:evidence.samples.clone(),rays:evidence.rays.clone(),reports:evidence.reports.clone()};
        partial.samples.retain(|sample|sample.heldout||sample.pixel!=4);
        assert!(surface(&partial,&sources,domain,&prior,&request,"fabric",&p,None,&mut b,&c).is_err());
        let mut enrolled=request.clone();enrolled["allowTriangularObservedCells"]=json!(true);
        enrolled["retainObservedCharacterPatch"]=json!(true);
        enrolled["connectedComponents"]=json!(1);
        let triangle=surface(&partial,&sources,domain,&prior,&enrolled,"fabric",&p,None,&mut b,&c).unwrap();
        assert_eq!(triangle["report"]["threeCornerObservedCells"],1);
        assert_eq!(triangle["report"]["verifiedObservedCharacterTopology"],json!({
            "connectedComponents":1,"boundaryLoops":1,"genusSum":0,"closedVertexLinkTopology":false}));
        enrolled["boundaryLoops"]=json!(2);
        assert!(surface(&partial,&sources,domain,&prior,&enrolled,"fabric",&p,None,&mut b,&c).is_err());
        assert_eq!(triangle["component"]["triangles"].as_array().unwrap().len(),1);
        assert!(!triangle["component"]["reconstructionEvidence"]["fitPixels"].as_array().unwrap().contains(&json!(4)));
        let mut world=serde_json::from_value::<Vec<Point>>(result["component"]["vertices"].clone()).unwrap();
        let indices=serde_json::from_value::<Vec<[usize;3]>>(result["component"]["triangles"].clone()).unwrap();
        let retained=&result["exportEvidence"];
        assert_eq!(observe_reopened(retained,&world,&indices,&mut b,&c).unwrap()["state"],"verified-reopened-open-depth-surface");
        // Exercise producer-to-reopened-camera binding independently of
        // the registered original fixture that tests pose recovery.
        let mut local=sources.clone();
        local[1]["value"]["projection"][0][3]=json!(-0.25);
        let mut registered=Evidence{samples:evidence.samples.clone(),rays:evidence.rays.clone(),reports:evidence.reports.clone()};
        registered.reports[1]["calibrationRegistration"]=json!({"schema":"asterion.verified-depth-frame-registration/1",
            "originalProjection":local[1]["value"]["projection"],"targetFrame":"world","exactOriginalSha256":local[1]["sha256"],
            "registeredProjection":projection,"actualCalibrationWorldLandmarks":[{"pixel":8}]});
        let produced=surface(&registered,&local,domain,&prior,&request,"fabric",&p,None,&mut b,&c).unwrap();
        let signed=&produced["exportEvidence"];
        assert_eq!(observe_reopened(signed,&world,&indices,&mut b,&c).unwrap()["independentlyReboundRegisteredCameraCount"],1);
        let mut wrong=signed.clone();
        wrong["heldout"][0]["originalPixel"]=json!(8);
        assert!(observe_reopened(&wrong,&world,&indices,&mut b,&c).is_err());
        let mut false_camera=signed.clone();
        false_camera["heldout"][0]["origin"][0]=json!(0.25);
        assert!(observe_reopened(&false_camera,&world,&indices,&mut b,&c).is_err());
        let mut forged=retained.clone();
        forged["pinnedCaptures"][1]["measurementState"]=json!("owned-inferred");
        assert!(observe_reopened(&forged,&world,&indices,&mut b,&c).is_err());
        for point in &mut world{point[2]+=0.12;}
        assert!(observe_reopened(retained,&world,&indices,&mut b,&c).is_err());
        let mut edge_only=evidence.samples[..4].to_vec();
        edge_only.push(sample([0.3,0.3,0.5],7,1,true));
        let shared_edge_only=Evidence{samples:edge_only,rays:Vec::new(),reports:evidence.reports.clone()};
        assert!(surface(&shared_edge_only,&sources,domain,&prior,&request,"fabric",&p,None,&mut b,&c).is_err());
        // A contradictory depth on the same calibrated original pixel must
        // travel along its viewing ray. Moving z alone shifts this off-axis
        // ray outside the observed patch (at z=0.5, y is then below 0.2).
        // Preserve the original direction and measurement uncertainty.
        evidence.samples[4].point=scale(evidence.samples[4].point,0.58/0.5);
        assert!(surface(&evidence,&sources,domain,&prior,&request,"fabric",&p,None,&mut b,&c).is_err());
    }
}


#[cfg(test)]
mod future_ray_consensus_fixtures{
    #[test]
    fn an_unselected_original_cannot_hide_transitive_capture_dependence()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<22,1<<24);
        let source=|work:&str,lineage:&[&str]|json!({"value":{"sourceGroup":work,
            "independentPartition":{"sourceWork":work,"role":"fit","captureLineage":lineage}}});
        let reports=[3,2,0].map(|i|json!({"source":i,"partition":"fit","state":"source-asserted-measured",
            "explicitOriginalPartition":true}));
        let mut sources=[source("primary",&["left"]),source("not-selected",&["left","right"]),
            source("appears-independent",&["right"]),source("independent",&["separate"])];
        let chosen=independent_fit_representatives(&reports,&sources,0,&mut b,&c)?;
        assert_eq!(chosen.len(),1);assert_eq!(chosen[0]["source"],3);
        sources[1]["value"]["independentPartition"]["captureLineage"]=json!(["left"]);
        let chosen=independent_fit_representatives(&reports,&sources,0,&mut b,&c)?;
        assert_eq!(chosen.iter().map(|v|v["source"].as_u64().unwrap()).collect::<Vec<_>>(),vec![2,3]);
        Ok(())
    }

    use super::*;
    #[test]
    fn noisy_primary_cannot_turn_two_conflicting_original_depths_into_one_supported_prediction(){
        let mut agreed=RayConsensus::new();
        assert!(agreed.observe(1.,0.2,25.,1.).unwrap());
        assert!(agreed.observe(0.9,0.01,10000.,1.).unwrap());
        assert!(!agreed.observe(1.1,0.01,10000.,1.).unwrap());
        let mut consistent=RayConsensus::new();
        assert!(consistent.observe(1.,0.2,25.,1.).unwrap());
        assert!(consistent.observe(0.9,0.03,100.,1.).unwrap());
        assert!(consistent.observe(0.925,0.02,100.,1.).unwrap());
        assert!((0.905..=0.93).contains(&consistent.estimate().unwrap()));
    }
}
