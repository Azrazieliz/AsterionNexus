//! Fuse differently sampled registered Character depth rasters into one
//! editable sheet. Only original fitting surfaces propose geometry; every
//! retained face needs continuous original chart support and a separate
//! original first-hit on the finished triangulation.
use super::*;
use crate::{native_geometry::{Bvh,Ray},owned_poisson::registered_chart::{
    compatibility,covered_footprint,direction,projected_boundary,sample,MAX_VIEWS,Sample as ChartSample}};

type Face=[usize;3];

struct Grant{step:f64,thickness:f64,nodes:usize}
impl Grant{
    fn read(value:&Value)->Result<Self>{
        if value["schema"]!="asterion.character-registered-open-overlap/1"||value.as_object().map_or(0,|v|v.len())!=4{
            return Err("E_SCOPE: exact signed Character overlap refinement policy".into());
        }
        let out=Self{step:positive(&value["gridSpacingMetres"])?,thickness:positive(&value["maximumOverlapThicknessMetres"])?,
            nodes:count(&value["maximumGridNodes"])?};
        if out.step>0.1||out.thickness>0.05||!(4..=262_144).contains(&out.nodes){
            return Err("E_LIMIT: bounded registered Character micromesh spacing, overlap thickness and planar work".into());
        }
        Ok(out)
    }
}

struct Input{source:usize,geometry:Vec<[Point;3]>,pixels:Vec<Face>}
fn input(chart:&Value,source:usize,b:&mut Budget,c:&AtomicBool)->Result<Input>{
    let vertices=array(&chart["vertices"])?;let ids=array(&chart["fitPixels"])?;let triangles=array(&chart["triangles"])?;
    if vertices.len()!=ids.len()||triangles.is_empty(){
        return Err("E_BINDING: exact original fitting positions and raster incidence".into());
    }
    b.reserve(u64::try_from(triangles.len())?.checked_mul(240).ok_or("E_LIMIT: complete original fitting facets and raster membership")?)?;
    let mut geometry=Vec::with_capacity(triangles.len());let mut pixels=Vec::with_capacity(triangles.len());
    for row in triangles{
        b.charge(96,c)?;
        let row=array(row)?;
        if row.len()!=3{return Err("E_BINDING: original nonmatching chart face extent".into());}
        let mut points=[[0.;3];3];let mut raster=[0;3];
        for i in 0..3{
            let j=count(&row[i])?;
            points[i]=vector(vertices.get(j).ok_or("E_BINDING: original chart point")?)?;
            raster[i]=count(ids.get(j).ok_or("E_BINDING: original chart pixel")?)?;
        }
        geometry.push(points);pixels.push(raster);
    }
    Ok(Input{source,geometry,pixels})
}

struct Fitted{vertices:Vec<Point>,faces:Vec<Face>,source_authority:Vec<Value>,masks:Vec<u16>,
    compared:usize,projection_pairs:usize,axis:usize,views:Vec<usize>}
fn fit(inputs:Vec<Input>,grant:&Grant,edge_limit:f64,min_area:f64,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Fitted>{
    if !(2..=MAX_VIEWS).contains(&inputs.len()){
        return Err("E_LIMIT: actual registered Character fitting view count".into());
    }
    b.reserve(1024)?;
    let mut banks=Vec::new();let mut rasters=Vec::new();let mut views=Vec::new();
    for row in inputs{banks.push(row.geometry);rasters.push(row.pixels);views.push(row.source);}
    let (axis,positive_side)=direction(&banks,b,c)?.ok_or("E_UNACCEPTED: calibrated fits do not identify a common directed open chart")?;
    let [u,v]=[(axis+1)%3,(axis+2)%3];
    let mut low=[f64::INFINITY;3];let mut high=[f64::NEG_INFINITY;3];
    let mut projections=Vec::new();let mut trees=Vec::new();let mut projection_pairs=0usize;
    for bank in &banks{
        let remaining=p.pairs.checked_sub(projection_pairs).filter(|v|*v>0).ok_or("E_LIMIT: original chart projected pairs")?;
        let (boundary,used)=projected_boundary(bank,axis,positive_side,remaining,b,c)?
            .ok_or("E_UNACCEPTED: original Character chart projection folds or intersects")?;
        projection_pairs=projection_pairs.checked_add(used).ok_or("E_LIMIT: complete registered chart projection pairs")?;
        projections.push(boundary);trees.push(Bvh::build(bank.len(),8,|i|Ok(bank[i]),b,c)?);
        for triangle in bank{for point in triangle{
            b.charge(24,c)?;
            for k in 0..3{low[k]=low[k].min(point[k]);high[k]=high[k].max(point[k]);}
        }}
    }
    let origin=[low[u],low[v]];
    let dimensions=[u,v].map(|k|((high[k]-low[k])/grant.step).floor());
    let start=if positive_side{high[axis]+edge_limit}else{low[axis]-edge_limit};
    if !start.is_finite()||start<=high[axis]&&positive_side||start>=low[axis]&&!positive_side||
        dimensions.iter().any(|&v|!v.is_finite()||v<1.||v>=grant.nodes as f64){
        return Err("E_LIMIT: resolvable calibrated Character refinement extent".into());
    }
    let [nx,ny]=dimensions.map(|n|n as usize);
    let [width,height]=[nx+1,ny+1];
    let total=width.checked_mul(height).filter(|v|*v<=grant.nodes)
        .ok_or("E_LIMIT: signed registered Character grid node count")?;
    let agreement=compatibility::Index::build(&banks,axis,origin,grant.step,[nx,ny],b,c)?;
    b.reserve(u64::try_from(total)?.checked_mul(448).ok_or("E_LIMIT: simultaneous registered metric capture nodes")?)?;
    let mut nodes=Vec::<Option<ChartSample>>::with_capacity(total);let mut remap=vec![None;total];
    let ray=|xy:[f64;2]|{
        let mut o=[0.;3];o[u]=xy[0];o[v]=xy[1];o[axis]=start;
        let mut d=[0.;3];d[axis]=if positive_side{-1.}else{1.};Ray{origin:o,direction:d}
    };
    for y in 0..height{for x in 0..width{
        b.charge(32,c)?;
        let lattice=[origin[0]+x as f64*grant.step,origin[1]+y as f64*grant.step];
        let stored=lattice.map(|x|f64::from(x as f32));
        if stored.iter().zip(lattice).any(|(&s,l)|!s.is_finite()||(s-l).abs()>grant.step/1024.){
            return Err("E_RANGE: conventional precision cannot retain this original Character chart resolution".into());
        }
        let mut ambiguous=false;
        let mut fit=sample(ray(stored),&trees,axis,grant.thickness,&mut ambiguous,b,c)?;
        // Test the actually stored value, not ideal samples used only in fitting.
        if let Some(point)=fit.as_mut(){point.point[axis]=f64::from(point.point[axis] as f32);}
        nodes.push(fit);
    }}
    let mut out=Fitted{vertices:Vec::new(),faces:Vec::new(),source_authority:Vec::new(),masks:Vec::new(),
        compared:0,projection_pairs,axis,views};
    for y in 0..ny{for x in 0..nx{
        let k=y*width+x;
        for mut ids in [[k,k+1,k+width+1],[k,k+width+1,k+width]]{
            b.charge(64,c)?;
            if !positive_side{ids.swap(1,2);}
            let [Some(a),Some(z),Some(u0)]=ids.map(|j|nodes[j])else{continue;};
            let points=[a.point,z.point,u0.point];
            let mut mask=a.mask&z.mask&u0.mask;
            if mask==0||norm(cross(sub(points[1],points[0]),sub(points[2],points[0])))<=min_area||
                (0..3).any(|j|norm(sub(points[j],points[(j+1)%3]))>edge_limit){continue;}
            let footprint=points.map(|p|[p[u],p[v]]);
            for (i,boundary) in projections.iter().enumerate(){
                if mask&(1<<i)!=0&&!covered_footprint(footprint,boundary,b,c)?{mask&=!(1<<i);}
            }
            if mask==0{continue;}
            // Confirm actual facing and unique original support at an interior
            // witness; continuous affine enclosure checks the entire patch below.
            let center=std::array::from_fn(|i|footprint[0][i]+((footprint[1][i]-footprint[0][i])+
                (footprint[2][i]-footprint[0][i]))/3.);
            let mut ambiguous=false;
            let Some(interior)=sample(ray(center),&trees,axis,grant.thickness,&mut ambiguous,b,c)?else{continue;};
            mask&=interior.mask;
            if mask==0{continue;}
            let (compatible,compared)=agreement.check(x,y,points,&banks,grant.thickness,b,c)?;
            out.compared=out.compared.checked_add(compared).ok_or("E_LIMIT: actual registered overlap comparisons")?;
            if !compatible{continue;}
            if out.faces.len()>=p.faces{return Err("E_LIMIT: actual registered Character chart faces".into());}
            let mut face=[0;3];
            for (i,j) in ids.into_iter().enumerate(){
                face[i]=if let Some(index)=remap[j]{index}else{
                    if out.vertices.len()>=p.vertices{return Err("E_LIMIT: actual retained registered Character vertices".into());}
                    let index=out.vertices.len();
                    let observed=nodes[j].ok_or("E_INTEGRITY: actual original chart node")?;
                    let mut references=Vec::new();
                    for (capture,maybe_face) in observed.source[..out.views.len()].iter().enumerate(){
                        b.charge(24,c)?;
                        if let Some(f)=*maybe_face{
                            b.reserve(768)?;
                            references.push(json!({"fittingSource":out.views[capture],"sourceTriangle":f,
                                "originalOrderedVertexPixels":rasters[capture][f],
                                "originalSurfacePositionMetres":observed.originals[capture]}));
                        }
                    }
                    b.reserve(1024)?;
                    out.source_authority.push(json!({"gridNode":j,"originalSurfaceHits":references,
                        "sourceAxialEnclosureMetres":[observed.low,observed.high]}));
                    out.vertices.push(observed.point);remap[j]=Some(index);index
                };
            }
            b.reserve(96)?;out.faces.push(face);out.masks.push(mask);
        }
    }}
    let mut links=[0u16;MAX_VIEWS];
    let mut shared=0;
    for &mask in &out.masks{
        b.charge(24,c)?;
        if mask.count_ones()>1{shared+=1;}
        for (i,link) in links[..out.views.len()].iter_mut().enumerate(){if mask&(1<<i)!=0{*link|=mask;}}
    }
    let mut active=1u16;
    for _ in 0..out.views.len(){
        b.charge(24,c)?;
        active=links.iter().enumerate().fold(active,|found,(i,&mask)|if found&(1<<i)!=0{found|mask}else{found});
    }
    if shared==0||active!=(1u16<<out.views.len())-1{
        return Err("E_UNACCEPTED: no jointly corroborated overlap connects the enrolled original Character charts".into());
    }
    Ok(out)
}

fn fitting_inputs(evidence:&Evidence,sources:&Value,domain:Domain,original:&Value,request:&Value,
    role:&str,p:&Policy,selected:&[usize],b:&mut Budget,c:&AtomicBool)->Result<Vec<Input>>{
    if request.get("fitViewFusion").is_some()||selected.len()>MAX_VIEWS{
        return Err("E_SCOPE: registered nonmatching original Character fusion must not start from pre-fused camera estimates".into());
    }
    let mut captured=Vec::new();
    b.reserve(u64::try_from(selected.len())?.checked_mul(96).ok_or("E_LIMIT: admitted source chart roster")?)?;
    for &source in selected{
        b.charge(64,c)?;
        let proposal=b.with_live_scope(|b|{
            let size=crate::native_program::value_bytes(request,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(size.checked_add(512).ok_or("E_LIMIT: one open Character fitting chart request")?)?;
            let mut local=request.clone();local["topologySource"]=json!(source);
            let chart=fitting_chart(evidence,sources,domain,original,&local,role,p,b,c)?;
            input(&chart,source,b,c)
        })?;
        b.reserve(u64::try_from(proposal.geometry.len())?.checked_mul(240).ok_or("E_LIMIT: combined actual original chart facets")?)?;
        captured.push(proposal);
    }
    Ok(captured)
}

pub(super) fn surface(evidence:&Evidence,sources:&Value,domain:Domain,original:&Value,request:&Value,
    role:&str,p:&Policy,selected:&[usize],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let grant=Grant::read(&request["registeredCharacterOverlap"])?;
    let result=b.with_live_scope(|b|{
        let captured=fitting_inputs(evidence,sources,domain,original,request,role,p,selected,b,c)?;
        let fitted=fit(captured,&grant,positive(&request["maximumPatchEdgeMetres"])?,p.min_area*domain.size*domain.size,p,b,c)?;
        let topology=crate::owned_surface::inspect_measured_open_topology(&fitted.vertices,&fitted.faces,b,c)?;
        for (i,key) in ["connectedComponents","boundaryLoops","genusSum"].iter().enumerate(){
            if !request[*key].is_null()&&count(&request[*key])?!=topology[i]{
                return Err("E_UNACCEPTED: registered Character chart topology differs from signed enrollment".into());
            }
        }
        let pairs=b.with_live_scope(|b|{
            let remaining=p.pairs.checked_sub(fitted.projection_pairs).filter(|v|*v>0).ok_or("E_LIMIT: independent reopened chart pairs")?;
            let tree=Bvh::build(fitted.faces.len(),8,|i|Ok(fitted.faces[i].map(|v|fitted.vertices[v])),b,c)?;
            let (pairs,hits)=tree.surface_intersections(&fitted.faces,remaining,1,b,c)?;
            if !hits.is_empty(){return Err("E_UNACCEPTED: registered Character chart self-intersection".into());}
            Ok(pairs)
        })?;
        let witness=registered_chart_witness(evidence,sources,domain,original,
            positive(&request["maximumHeldoutRayErrorSigma"])?,p,b,c)?;
        let heldout=observe_reopened(&witness,&fitted.vertices,&fitted.faces,b,c)?;
        let v=fitted.vertices.len();let f=fitted.faces.len();
        b.reserve(u64::try_from(v)?.checked_mul(512).and_then(|n|n.checked_add(u64::try_from(f).ok()?.checked_mul(384)?))
            .ok_or("E_LIMIT: retained editable registered Character chart")?)?;
        let mut normals=vec![[0.;3];v];
        for row in &fitted.faces{
            b.charge(48,c)?;
            let [a,z,u]=row.map(|i|fitted.vertices[i]);let area=cross(sub(z,a),sub(u,a));
            for &i in row{normals[i]=add(normals[i],area);}
        }
        for normal in &mut normals{
            b.charge(16,c)?;
            let l=finite(norm(*normal))?;
            if l==0.{return Err("E_UNACCEPTED: missing registered Character shading direction".into());}
            *normal=scale(*normal,1./l);
        }
        let chart=json!({"schema":"asterion.character-registered-original-overlap-proof/1","originalFittingSources":fitted.views,
            "metricChartAxis":fitted.axis,"gridSpacingMetres":grant.step,"maximumOverlapThicknessMetres":grant.thickness,
            "coobservedFittingBankConnected":true,"independentlyCheckedSourceProjectionPairs":fitted.projection_pairs,
            "completeOriginalProjectedDepthDomainsCompared":fitted.compared,"sourceSupportMasksByOutputFace":fitted.masks,
            "originalSurfacePointsByOutputVertex":fitted.source_authority,"continuousOriginalFootprintRequired":true,
            "heldoutUsedForProposals":false,"unobservedBridgeConstructed":false,"wholeCharacterCoverageCertified":false});
        Ok(json!({"component":{"id":original["id"],"vertices":fitted.vertices,"triangles":fitted.faces,"normals":normals,
            "uv":vec![[0.;2];v],"material":null,"weights":[],"joint_indices":[],"faceLabels":vec![role;f],
            "reconstructionEvidence":{"schema":"asterion.open-depth-sheet-kept-observations/1","registeredOriginalOverlap":chart,
                "heldoutHitsPerFace":heldout["strictInteriorHeldoutHitsPerDecodedFace"],
                "maximumHeldoutRaySigma":heldout["maximumHeldoutRayErrorSigma"],
                "canonicalFact":false,"unobservedRegionAuthority":"not constructed by registered original overlap"}},
            "exportEvidence":witness,
            "report":{"kind":"registered-nonmatching-original-character-depth-charts",
                "verifiedObservedCharacterTopology":{"connectedComponents":topology[0],"boundaryLoops":topology[1],
                    "genusSum":topology[2],"closedVertexLinkTopology":false},
                "eachTriangleIndependentlyObserved":true,"actualSelfIntersectionPairChecks":pairs,
                "heldoutReopenedAgainstCompleteNativeUnion":heldout,"unobservedBridgeConstructed":false,"independentAcceptance":"pending"}}))
    })?;
    b.reserve(crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
    Ok(result)
}


/// A fold can wrap or have mixed directions relative to every single image
/// axis. Construct a common arrangement separately on each *actual* material
/// plane, conform shared boundaries in exact arithmetic, then reopen the
/// complete oriented surface against disjoint original capture rays.
pub(super) fn folded(evidence:&Evidence,sources:&Value,domain:Domain,original:&Value,request:&Value,
    role:&str,p:&Policy,selected:&[usize],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let grant=&request["registeredCharacterFold"];
    let maximum=count(&grant["maximumProofSteps"])?;
    let source_limit=count(&grant["maximumSourceFaces"])?;
    let coordinate_tolerance=positive(&grant["maximumCoordinatePresentationErrorMetres"])?;
    if grant["schema"]!="asterion.character-registered-folded-overlap/1"||grant.as_object().map_or(0,|v|v.len())!=4||
        !(1..=16_777_216).contains(&maximum)||!(2..=4096).contains(&source_limit)||coordinate_tolerance>0.001{
        return Err("E_SCOPE: bounded independently observed folded Character partition policy".into());
    }
    let result=b.with_live_scope(|b|{
        let captured=fitting_inputs(evidence,sources,domain,original,request,role,p,selected,b,c)?;
        let count_faces=captured.iter().map(|v|v.geometry.len()).sum::<usize>();
        if count_faces>source_limit||count_faces>p.faces{
            return Err("E_LIMIT: actual registered Character folded fitting facets".into());
        }
        b.reserve(u64::try_from(count_faces)?.checked_mul(112).ok_or("E_LIMIT: exact enrolled folded chart coordinates")?)?;
        let bits=captured.iter().map(|input|input.geometry.iter().map(|f|
            f.map(|p|p.map(|v|if v==0.{0}else{v.to_bits()}))).collect::<Vec<_>>()).collect::<Vec<_>>();
        let source_bits=bits.iter().map(Vec::as_slice).collect::<Vec<_>>();
        let refined=crate::owned_poisson::registered_overlay::refine(&source_bits,maximum,coordinate_tolerance,false,
            source_limit,b,c)?.ok_or("E_UNACCEPTED: original folded charts do not prove one complete compatible refinement")?;
        let v=refined.points.len();let f=refined.faces.len();
        if v>p.vertices||f>p.faces||refined.pairs>p.pairs||refined.planes<2{
            return Err("E_UNACCEPTED: actual editable folded Character state exceeds limits or contains no observed fold".into());
        }
        let topology=crate::owned_surface::inspect_measured_open_topology(&refined.points,&refined.faces,b,c)?;
        for (i,key) in ["connectedComponents","boundaryLoops","genusSum"].iter().enumerate(){
            if !request[*key].is_null()&&count(&request[*key])?!=topology[i]{
                return Err("E_UNACCEPTED: registered folded Character topology differs from signed enrollment".into());
            }
        }
        let witness=registered_chart_witness(evidence,sources,domain,original,
            positive(&request["maximumHeldoutRayErrorSigma"])?,p,b,c)?;
        let heldout=observe_reopened(&witness,&refined.points,&refined.faces,b,c)?;
        b.reserve(u64::try_from(v)?.checked_mul(512).and_then(|n|n.checked_add(u64::try_from(f).ok()?.checked_mul(384)?))
            .ok_or("E_LIMIT: retained editable registered folded Character geometry")?)?;
        let mut normals=vec![[0.;3];v];let mut lineage=Vec::new();
        for (row,references) in refined.faces.iter().zip(refined.provenance){
            b.charge(48,c)?;
            let [a,z,u]=row.map(|i|refined.points[i]);let area=cross(sub(z,a),sub(u,a));
            for &i in row{normals[i]=add(normals[i],area);}
            let mut originals=Vec::new();
            for (cap,face,direct) in references{
                let source=captured[cap].source;
                b.charge(48,c)?;b.reserve(768)?;
                originals.push(json!({"fittingSource":source,"sourceTriangle":face,
                    "originalOrderedVertexPixels":captured[cap].pixels[face],
                    "relation":if direct{"exact-original-triangle"}else{"exact-oriented-partition-of-original"}}));
            }
            lineage.push(originals);
        }
        for normal in &mut normals{
            b.charge(16,c)?;
            let l=finite(norm(*normal))?;
            if l==0.{return Err("E_UNACCEPTED: unable to resolve the actual folded Character normal".into());}
            *normal=scale(*normal,1./l);
        }
        let proof=json!({"schema":"asterion.character-registered-folded-original-proof/1","originalFittingSources":selected,
            "actualSupportingPlanes":refined.planes,"actualCommonSupportingPlanes":refined.common_planes,
            "exactSharedOrientedFaces":refined.shared,"actualUniqueExtensionFaces":refined.extension,
            "actualCompletePartitionWork":refined.work,"retainedOriginalFaceSources":lineage,
            "rationalRefinement":refined.rational,"oneGlobalChartAxisRequired":false,
            "heldoutUsedForProposals":false,"unobservedBridgeConstructed":false,"wholeCharacterCoverageCertified":false});
        Ok(json!({"component":{"id":original["id"],"vertices":refined.points,"triangles":refined.faces,"normals":normals,
            "uv":vec![[0.;2];v],"material":null,"weights":[],"joint_indices":[],"faceLabels":vec![role;f],
            "reconstructionEvidence":{"schema":"asterion.open-depth-sheet-kept-observations/1","registeredOriginalFoldProof":proof,
                "heldoutHitsPerFace":heldout["strictInteriorHeldoutHitsPerDecodedFace"],
                "maximumHeldoutRaySigma":heldout["maximumHeldoutRayErrorSigma"],
                "canonicalFact":false,"unobservedRegionAuthority":"not constructed by exact folded original refinement"}},
            "exportEvidence":witness,
            "report":{"kind":"registered-exact-multiplane-original-character-fold",
                "verifiedObservedCharacterTopology":{"connectedComponents":topology[0],"boundaryLoops":topology[1],
                    "genusSum":topology[2],"closedVertexLinkTopology":false},
                "eachTriangleIndependentlyObserved":true,"actualSelfIntersectionPairChecks":refined.pairs,
                "heldoutReopenedAgainstCompleteNativeUnion":heldout,"unobservedBridgeConstructed":false,"independentAcceptance":"pending"}}))
    })?;
    b.reserve(crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
    Ok(result)
}
