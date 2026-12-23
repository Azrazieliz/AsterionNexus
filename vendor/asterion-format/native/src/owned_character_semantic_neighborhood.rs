//! Fit-only candidate propagation over independently measured native surface.
//! Withheld geometry and sparse independently registered marks can accept or
//! veto a candidate; they can neither choose a feature nor make anatomy.
use super::*;
use std::{cmp::Ordering,collections::BinaryHeap};

#[derive(Clone,Copy)]
pub(super) struct Policy{radius:f64,normal:f64,separation:f64,per_target:usize,total:usize,minimum_geometry:usize,minimum_typed:usize}
impl Policy{
    pub(super) fn read(raw:&Value)->Result<Option<Self>>{
        if raw.is_null(){return Ok(None);}
        if raw["schema"]!="asterion.character-measured-semantic-neighborhood/1"{return Err("E_SCOPE: exact original measured semantic-neighborhood authority".into());}
        let radius=raw["maximumMeasuredPathMetres"].as_f64().filter(|v|v.is_finite()&&*v>0.&&*v<=4.)
            .ok_or("E_SCOPE: bounded local original metric surface distance")?;
        let value=Self{radius,normal:unit(&raw["minimumSharedFaceNormalCosine"])?,
            separation:unit(&raw["minimumWithheldRaySeparationSine"])?,
            per_target:positive_size(&raw["maximumFacesPerNeighborhood"])?,
            total:positive_size(&raw["maximumRecoveredFaces"])?,
            minimum_geometry:positive_size(&raw["minimumMeasuredDepthPixelsPerView"])?,
            minimum_typed:positive_size(&raw["minimumWithheldTypedPixelsPerView"])?};
        if value.normal<=0.||value.separation<=0.||value.separation>=1.||value.per_target>4096||
            value.total>65536||value.minimum_geometry<3||value.minimum_typed>value.minimum_geometry{
            return Err("E_SCOPE: bounded original semantic recovery with actual spatial and withheld support".into());
        }
        Ok(Some(value))
    }
}
#[derive(Default)]
struct Domain<'a>{hint:Option<&'a str>,mixed:bool,seed:bool,fit_depth:Vec<usize>}
fn independent(view:&Capture<'_>,works:&BTreeSet<&str>,pins:&BTreeSet<&str>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(u64::try_from(view.lineage.len())?.checked_mul(48).and_then(|n|n.checked_add(32)).ok_or("E_LIMIT: original region capture lineage")?,c)?;
    Ok(!works.contains(view.work)&&view.lineage.iter().all(|pin|!pins.contains(pin)))
}
fn fit_domain<'a>(collector:&Collector<'a>,face:usize,geometry:&[(usize,Measured)],p:Policy,b:&mut Budget,c:&AtomicBool)->Result<Domain<'a>>{
    let mut out=b.with_live_scope(|b|->Result<Domain<'a>>{
        let mut out=Domain::default();let mut works=BTreeSet::new();let mut pins=BTreeSet::new();
        let mut coverage=0u8;
        for &(capture,measured) in geometry{
            let view=&collector.views[capture];
            b.charge(32,c)?;
            if view.heldout||measured.pixels<p.minimum_geometry||measured.coverage==0||!independent(view,&works,&pins,b,c)?{continue;}
            b.reserve(u64::try_from(view.lineage.len())?.checked_mul(96).and_then(|n|n.checked_add(144)).ok_or("E_LIMIT: measured fit region cohort")?)?;
            works.insert(view.work);pins.extend(view.lineage.iter().copied());
            out.fit_depth.push(capture);coverage|=measured.coverage;
        }
        if coverage!=7||out.fit_depth.len()<collector.settings.minimum_fit{out.fit_depth.clear();return Ok(out);}
        let mut type_works=BTreeSet::new();let mut type_pins=BTreeSet::new();let mut type_coverage=0u8;
        for record in &collector.rows[face]{
            let view=&collector.views[record.capture];
            b.charge(24,c)?;
            if view.heldout{continue;}
            let (name,stats)=match record.vote{Vote::Mixed=>{out.mixed=true;break;},
                Vote::Supported(id,stats)|Vote::Incomplete(id,stats)=>(id,stats)};
            if out.hint.replace(name).is_some_and(|before|before!=name){out.mixed=true;break;}
            // Candidate roots are chosen only from actual fit-label rays
            // themselves; unlabeled depth supports the graph, not a seed.
            if stats.pixels<collector.settings.minimum_pixels||!independent(view,&type_works,&type_pins,b,c)?{continue;}
            let typed=stats.corners.iter().enumerate().fold(0u8,|m,(i,p)|if p.is_some(){m|(1<<i)}else{m});
            if typed==0{continue;}
            b.reserve(u64::try_from(view.lineage.len())?.checked_mul(96).and_then(|n|n.checked_add(128)).ok_or("E_LIMIT: typed measured fit seeds")?)?;
            type_works.insert(view.work);type_pins.extend(view.lineage.iter().copied());type_coverage|=typed;
        }
        out.seed=!out.mixed&&out.hint.is_some()&&type_coverage==7&&type_works.len()>=collector.settings.minimum_fit;
        Ok(out)
    })?;
    if out.fit_depth.is_empty(){out.fit_depth=Vec::new();}
    b.reserve(u64::try_from(out.fit_depth.capacity())?.checked_mul(16).and_then(|n|n.checked_add(96)).ok_or("E_LIMIT: measured regional fit state")?)?;
    Ok(out)
}
fn cross(a:[Range;3],z:[Range;3])->[Range;3]{std::array::from_fn(|i|a[(i+1)%3].mul(z[(i+2)%3]).sub(a[(i+2)%3].mul(z[(i+1)%3])))}
fn add(a:[Range;3],z:[Range;3])->[Range;3]{std::array::from_fn(|i|a[i].add(z[i]))}
fn sub(a:[Range;3],z:[Range;3])->[Range;3]{std::array::from_fn(|i|a[i].sub(z[i]))}
fn scale(a:[Range;3],n:Range)->[Range;3]{a.map(|v|v.mul(n))}
fn norm(a:[Range;3],b:&mut Budget,c:&AtomicBool)->Result<Range>{
    sqrt_range(a.into_iter().fold(Range::exact(0.),|sum,v|sum.add(v.square())),b,c)
}
struct Face{centre:[Range;3],normal:[Range;3],length:Range}
fn geometry(vertices:&[[f64;3]],triangles:&[[usize;3]],adjacency:&[[Option<usize>;3]],domain:&[Domain<'_>],p:Policy,
    b:&mut Budget,c:&AtomicBool)->Result<Vec<[Option<f64>;3]>>{
    b.reserve(u64::try_from(triangles.len())?.checked_mul(384).ok_or("E_LIMIT: exact measured region graph incidence")?)?;
    let mut local=Vec::with_capacity(triangles.len());
    for (face,tri) in triangles.iter().enumerate(){
        b.charge(128,c)?;
        if domain[face].fit_depth.is_empty(){local.push(None);continue;}
        let [a,z,q]=tri.map(|v|vertices[v].map(Range::exact));
        let centre=add(add(a,z),q).map(|v|v.div(Range::exact(3.)));
        let normal=cross(sub(z,a),sub(q,a));let length=norm(normal,b,c)?;
        local.push(length.defined.then_some(Face{centre,normal,length}).filter(|v|v.length.low>0.));
    }
    let mut graph=vec![[None;3];triangles.len()];
    for face in 0..triangles.len(){for edge in 0..3{
        b.charge(64,c)?;
        let Some(other)=adjacency[face][edge]else{continue;};
        let(Some(a),Some(z))=(&local[face],&local[other])else{continue;};
        let dot=(0..3).fold(Range::exact(0.),|sum,i|sum.add(a.normal[i].mul(z.normal[i])));
        let cosine=dot.div(a.length.mul(z.length));
        if !cosine.defined||cosine.low<p.normal{continue;}
        let [u,v]=[edge,(edge+1)%3].map(|k|vertices[triangles[face][k]].map(Range::exact));
        let shared=scale(add(u,v),Range::exact(0.5));
        // This is a realizable path along the two actual oriented faces; it
        // cannot jump across a gap, nearby shell, or unmeasured old geometry.
        let path=norm(sub(a.centre,shared),b,c)?.add(norm(sub(z.centre,shared),b,c)?);
        if path.defined&&path.low>0.&&path.high<=p.radius{graph[face][edge]=Some(path.high);}
    }}
    Ok(graph)
}
#[derive(Clone,Copy)]
struct Entry{distance:f64,face:usize}
impl PartialEq for Entry{fn eq(&self,z:&Self)->bool{self.cmp(z)==Ordering::Equal}}
impl Eq for Entry{}
impl PartialOrd for Entry{fn partial_cmp(&self,z:&Self)->Option<Ordering>{Some(self.cmp(z))}}
impl Ord for Entry{fn cmp(&self,z:&Self)->Ordering{z.distance.total_cmp(&self.distance).then(z.face.cmp(&self.face))}}
struct Candidate<'a>{feature:&'a str,path:Vec<usize>,distance:f64}
fn discover<'a>(target:usize,domains:&[Domain<'a>],adjacency:&[[Option<usize>;3]],graph:&[[Option<f64>;3]],p:Policy,
    b:&mut Budget,c:&AtomicBool)->Result<Option<Candidate<'a>>>{
    let mut open=BinaryHeap::new();let mut visited=BTreeMap::<usize,(f64,Option<usize>)>::new();
    b.reserve(256)?;open.push(Entry{distance:0.,face:target});visited.insert(target,(0.,None));
    let mut named=None;let mut found=None;
    while let Some(Entry{distance,face})=open.pop(){
        b.charge(128,c)?;
        if distance!=visited[&face].0{continue;}
        let slot=&domains[face];
        if slot.mixed{return Ok(None);}
        if let Some(label)=slot.hint{
            if named.replace(label).is_some_and(|old|old!=label){return Ok(None);}
            if slot.seed&&found.is_none(){found=Some((face,distance));}
        }
        for (neighbor,cost) in adjacency[face].iter().zip(&graph[face]){
            let (Some(peer),Some(step))=(*neighbor,*cost)else{continue;};
            let distance=Range::exact(distance).add(Range::exact(step)).high;
            if !distance.is_finite()||distance>p.radius||visited.get(&peer).is_some_and(|old|old.0<=distance){continue;}
            if !visited.contains_key(&peer)&&visited.len()>=p.per_target{
                // An incomplete original frontier could conceal a competing
                // actual fit feature; therefore never return a best guess.
                return Ok(None);
            }
            b.reserve(192)?;visited.insert(peer,(distance,Some(face)));open.push(Entry{distance,face:peer});
        }
    }
    let (Some(feature),Some((seed,distance)))=(named,found)else{return Ok(None);};
    let mut path=Vec::new();let mut next=Some(seed);
    while let Some(face)=next{
        b.charge(24,c)?;b.reserve(32)?;path.push(face);next=visited[&face].1;
    }
    Ok(Some(Candidate{feature,path,distance}))
}
fn check<'a>(collector:&Collector<'a>,target:usize,feature:&str,domain:&Domain<'_>,geometry:&[(usize,Measured)],
    p:Policy,fit_works:&BTreeSet<&str>,fit_lineage:&BTreeSet<&str>,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    use super::super::super::reconstructed_semantics::{different_rays,ray_bank};
    let mut marks=BTreeMap::<usize,LabelStats>::new();
    for record in &collector.rows[target]{
        b.charge(48,c)?;
        if !collector.views[record.capture].heldout{continue;}
        match record.vote{
            Vote::Mixed=>return Ok(None),
            Vote::Supported(id,stats)|Vote::Incomplete(id,stats)=>{
                if id!=feature{return Ok(None);}
                if stats.pixels>=p.minimum_typed{
                    b.reserve(432)?;marks.insert(record.capture,stats);
                }
            }
        }
    }
    let mut works=BTreeSet::new();let mut pins=BTreeSet::new();let mut coverage=0u8;let mut accepted=Vec::new();
    for &(index,geometry_bank) in geometry{
        b.charge(64,c)?;
        let view=&collector.views[index];
        if !view.heldout||geometry_bank.pixels<p.minimum_geometry||geometry_bank.coverage==0||
            !independent(view,fit_works,fit_lineage,b,c)?||!independent(view,&works,&pins,b,c)?{continue;}
        let Some(typed)=marks.get(&index)else{continue;};
        let Some(matrix)=view.matrix else{continue;};
        let mut physical=None;
        'direction: for (corner,original) in typed.corners.iter().enumerate(){
            let Some(original)=original else{continue;};
            for &(fit,cells) in geometry{
                b.charge(48,c)?;
                if !domain.fit_depth.contains(&fit){continue;}
                let (Some(fit_ray),Some(camera))=(cells.corners[corner],collector.views[fit].matrix)else{continue;};
                let angle=different_rays(ray_bank(&camera,fit_ray.pixel),ray_bank(&matrix,original.pixel),b,c)?;
                if angle.defined&&angle.low>p.separation{
                    physical=Some((original,fit,fit_ray,angle));break 'direction;
                }
            }
        }
        let Some((ray,fit,fit_ray,angle))=physical else{continue;};
        works.insert(view.work);pins.extend(view.lineage.iter().copied());coverage|=geometry_bank.coverage;
        b.reserve(u64::try_from(view.lineage.len())?.checked_mul(96).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: retained withheld semantic region evidence")?)?;
        accepted.push(json!({"root":view.root,"sourceMediaSha256":view.original,"typedSupportPixels":typed.pixels,
            "measuredDepthPixels":geometry_bank.pixels,"measuredCornerMask":geometry_bank.coverage,
            "observedTypedRay":ray.payload(),"differentFitCameraRoot":collector.views[fit].root,"differentFitRay":fit_ray.payload(),
            "physicalRaySeparationSine":[angle.low,angle.high.min(1.)]}));
    }
    Ok((works.len()>=collector.settings.minimum_check&&coverage==7).then(||json!(accepted)))
}

pub(super) fn resolve<'a>(collector:&Collector<'a>,p:Policy,vertices:&[[f64;3]],triangles:&[[usize;3]],adjacency:&[[Option<usize>;3]],
    fit_works:&BTreeSet<&str>,fit_lineage:&BTreeSet<&str>,assigned:&mut [Option<&'a str>],quality:&mut [&'static str],diagnostics:&mut [Value],
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    let evidence=collector.measured.as_ref().ok_or("E_INTEGRITY: actual first-hit measured region domain")?;
    let domains=evidence.iter().enumerate().map(|(face,records)|fit_domain(collector,face,records,p,b,c)).collect::<Result<Vec<_>>>()?;
    let graph=geometry(vertices,triangles,adjacency,&domains,p,b,c)?;
    let mut retained=0usize;
    for target in 0..triangles.len(){
        b.charge(24,c)?;
        if assigned[target].is_some()||domains[target].fit_depth.is_empty()||domains[target].mixed||domains[target].seed{continue;}
        if retained>=p.total{break;}
        let proof=b.with_live_scope(|b|->Result<Option<(&'a str,Value)>>{
            let Some(candidate)=discover(target,&domains,adjacency,&graph,p,b,c)?else{return Ok(None);};
            let Some(check)=check(collector,target,candidate.feature,&domains[target],&evidence[target],p,fit_works,fit_lineage,b,c)?else{return Ok(None);};
            let mut chain=Vec::new();
            for face in candidate.path{
                let roots=u64::try_from(domains[face].fit_depth.len())?;
                b.charge(roots.checked_mul(48).and_then(|n|n.checked_add(96)).ok_or("E_LIMIT: retained measured chain original roots")?,c)?;
                b.reserve(roots.checked_mul(768).and_then(|n|n.checked_add(1024)).ok_or("E_LIMIT: retained measured chain original roots")?)?;
                chain.push(json!({"nativeFace":face,"fitDepthSources":domains[face].fit_depth.iter().map(|&i|
                    json!({"root":collector.views[i].root,"sourceMediaSha256":collector.views[i].original})).collect::<Vec<_>>()}));
            }
            Ok(Some((candidate.feature,json!({"fitMeasuredSurfaceChain":chain,"fitPathUpperMetres":candidate.distance,
                "independentWithheldGeometryAndTypedMarks":check,"maximumAdmittedPathMetres":p.radius,
                "nativeFace":target,"feature":candidate.feature,"withheldUsedForCandidateSelection":false,
                "wholeSurfaceWasNotIndependentTypedObservation":true,"unknownAnatomyInferred":false,"canonicalMutation":false}))))
        })?;
        if let Some((feature,proof))=proof{
            let bytes=crate::native_program::value_bytes(&proof,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(bytes.checked_mul(2).ok_or("E_LIMIT: retained measured candidate and original evidence")?)?;
            diagnostics[target]["measuredNeighborhoodRecovery"]=proof;
            diagnostics[target]["state"]=json!("measured-neighborhood-withheld-confirmed-feature-candidate");
            assigned[target]=Some(feature);quality[target]="measured-neighborhood-withheld-confirmed-feature-candidate";
            retained+=1;
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;

    #[test]
    fn two_measured_fit_views_and_an_oblique_sparse_heldout_mark_bind_only_supported_native_faces(){
        let make=|withheld:Option<&str>,oblique:bool,competitor:bool,bridge_measured:bool|{
            let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<27);
            let layer=json!("anatomy");
            let scope=json!({"characterForm":"registered","layers":{"anatomy":{"features":{"forehead":"character:forehead","hairline":"character:hairline"}}},
                "minimumFitViews":2,"minimumHeldoutViews":1,"minimumPixelsPerFacePerView":3,"minimumRegisteredConfidence":0.9,
                "corroborateLocalizedFeatureAnchors":true,"measuredNeighborhoodRecovery":{
                    "schema":"asterion.character-measured-semantic-neighborhood/1","maximumMeasuredPathMetres":0.3,
                    "minimumSharedFaceNormalCosine":0.9,"minimumWithheldRaySeparationSine":0.15,
                    "maximumFacesPerNeighborhood":8,"maximumRecoveredFaces":3,"minimumMeasuredDepthPixelsPerView":3,
                    "minimumWithheldTypedPixelsPerView":1}});
            let anterior=[[100.,0.,50.,0.],[0.,100.,50.,0.],[0.,0.,1.,0.]];
            let lateral=[[-50.,0.,100.,0.],[-50.,100.,0.,0.],[-1.,0.,0.,0.]];
            let roots=["fit-a","fit-b","heldout"];let media=["original-fit-a","original-fit-b","original-check"];
            let sources=roots.map(|view|json!({"sourceWork":view,"captureLineage":[format!("distinct-{view}")],
                "camera":if oblique&&view=="heldout"{lateral}else{anterior}}));
            let triangles=[[0,1,2],[2,1,3],[2,3,4]];
            let vertices=[[0.,0.,0.],[0.05,0.,0.],[0.,0.05,0.],[0.05,0.05,0.],[0.05,0.10,0.]];
            let mut collector=Collector::new(Settings::read(&scope,&layer).unwrap(),triangles.len(),&mut b).unwrap();
            for v in 0..3{
                let mut observations=PixelVotes::new();
                for face in 0..3{
                    if face==1&&!bridge_measured&&v<2{continue;}
                    for corner in 0..3{
                        let xyz=std::array::from_fn(|i|if i==corner{0.6}else{0.2});
                        let bounds=std::array::from_fn(|i|if i==corner{[0.59,0.61]}else{[0.19,0.21]});
                        let location=Locator{pixel:[49+corner,49],barycentric:Some(xyz),bounds,
                            shell_depth:[2.490,2.510],observed_depth:[2.480,2.520]};
                        observations.measure(face,1<<corner,location,&mut b,&c).unwrap();
                        let ty=if face==0{Some("forehead")}
                            else if face==2&&competitor&&v<2{Some("hairline")}
                            else if face==1&&v==2&&corner==0{withheld}else{None};
                        if let Some(ty)=ty{
                            let mark=json!({"semanticLayers":{"anatomy":{"state":"registered-visible-feature","feature":ty,"confidence":0.98}}});
                            let observed=collector.settings().observation(&mark).unwrap().unwrap();
                            observations.add(face,observed,1<<corner,Some(location),&mut b,&c).unwrap();
                        }
                    }
                }
                collector.retain(&sources[v],roots[v],media[v],v==2,observations,&mut b,&c).unwrap();
            }
            collector.finish(&vertices,&triangles,&mut b,&c).unwrap()
        };
        let evidence=make(Some("forehead"),true,false,true);
        let candidate=&evidence["faceAssignments"][1];
        assert_eq!(candidate["feature"],"character:forehead");
        assert_eq!(candidate["sourceQualification"],"measured-neighborhood-withheld-confirmed-feature-candidate");
        assert_eq!(candidate["measuredNeighborhoodRecovery"]["fitMeasuredSurfaceChain"][0]["nativeFace"],0);
        assert_eq!(candidate["measuredNeighborhoodRecovery"]["fitMeasuredSurfaceChain"][1]["nativeFace"],1);
        assert_eq!(candidate["measuredNeighborhoodRecovery"]["wholeSurfaceWasNotIndependentTypedObservation"],true);
        assert!(evidence["faceAssignments"][2].is_null());
        for (mark,oblique,rival,measured) in [(None,true,false,true),(Some("hairline"),true,false,true),
            (Some("forehead"),false,false,true),(Some("forehead"),true,true,true),(Some("forehead"),true,false,false)]{
            assert!(make(mark,oblique,rival,measured)["faceAssignments"][1].is_null());
        }
    }
}
