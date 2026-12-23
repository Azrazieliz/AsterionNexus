//! Measured open bare-body counterpart behind independently identified
//! equipment. Fit rays create only actually covered cells. Separate held-out
//! paired originals are re-observed against the emitted first-hit triangles.
use super::{count,positive,size,BareRay,BareRays,Pair};
use super::super::{camera_sign,project,Interval,Matrix,Pixel,Point};
use crate::{native_geometry::{exact_triangle_envelopes,orientation_2d,Bvh},owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{cmp::Ordering,collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
#[path="owned_character_bare_near.rs"]mod near_support;
#[path="owned_character_bare_partial.rs"]mod partial_support;
#[path="owned_character_bare_fusion.rs"]mod surface_fusion;
#[path="owned_character_bare_folded.rs"]mod folded;

pub(super) struct Settings{
    primary:String,alternates:Vec<String>,near_support:Option<near_support::Limits>,exact_partial_support:bool,exact_planar_overlay_steps:usize,exact_planar_projection_tolerance:f64,supplemental_checks:usize,supplemental_triangles:usize,supplemental_gap:f64,stride:usize,max_rays:usize,max_vertices:usize,max_faces:usize,max_pairs:usize,min_fit_pixels:usize,
    min_check_pixels:usize,min_check_pairs:usize,max_span:f64,max_edge:f64,max_vertex_error:f64,max_disagreement:f64,
}
impl Settings {
    pub(super) fn read(scope:&Value,pairs:&[Pair<'_>])->Result<Self>{
        if scope["schema"]!="asterion.character-measured-bare-counterpart-policy/1"{
            return Err("E_SCOPE: actual enrolled bare counterpart reconstruction on equipped-pair witnesses".into());
        }
        let primary=scope["primaryFitPair"].as_str().filter(|v|pairs.iter().any(|pair|pair.root==*v&&!pair.heldout))
            .ok_or("E_EVIDENCE: exact primary fit original must not be a heldout pair")?;
        let mut alternates=Vec::new();
        if let Some(rows)=scope.get("alternateFitPairs"){
            let rows=rows.as_array().filter(|v|!v.is_empty()&&v.len()<pairs.len()).ok_or("E_LIMIT: admitted alternate bare-body fit source count")?;
            for row in rows{
                let root=row.as_str().filter(|v|*v!=primary&&pairs.iter().any(|pair|pair.root==*v&&!pair.heldout))
                    .ok_or("E_EVIDENCE: exact alternate bare-body source must be a different fit original")?;
                if alternates.iter().any(|v|v==root){return Err("E_EVIDENCE: do not repeat alternate bare-body fit originals".into());}
                alternates.push(root.to_string());
            }
        }
        let supplemental_checks=if alternates.is_empty(){0}else{size(&scope["maximumSupplementalPatchComparisons"])?};
        let supplemental_gap=if alternates.is_empty(){0.}else{positive(&scope["minimumSupplementalSeparationMetres"])?};
        let supplemental_triangles=if scope["maximumSupplementalTrianglePairs"].is_null(){0}else{size(&scope["maximumSupplementalTrianglePairs"])?};
        if supplemental_checks>1048576||supplemental_gap>0.1||supplemental_triangles>4194304||(alternates.is_empty()&&supplemental_triangles>0){return Err("E_LIMIT: admitted disjoint bare-body supplemental work and separation".into());}
        let near_support=if scope["crossViewNearSupport"].is_null(){None}else{
            if alternates.is_empty(){return Err("E_SCOPE: actual separate fit originals for cross-view near support".into());}
            Some(near_support::Limits::read(&scope["crossViewNearSupport"])?)
        };
        let exact_partial_support=match scope.get("exactPartialSupport"){
            Some(v)=>v.as_bool().ok_or("E_TYPE: explicit partial registered body chart authority")?,
            None=>false,
        };
        if exact_partial_support&&(alternates.is_empty()||supplemental_triangles==0){
            return Err("E_SCOPE: partial chart composition needs independent alternate originals and triangle proof admission".into());
        }
        let exact_planar_overlay_steps=scope.get("maximumExactPlanarOverlaySteps").map(size).transpose()?.unwrap_or(0);
        if exact_planar_overlay_steps>0&&(!exact_partial_support||exact_planar_overlay_steps>supplemental_triangles||exact_planar_overlay_steps>1_048_576){
            return Err("E_SCOPE: signed exact planar refinement must be contained by the registered composition grant".into());
        }
        let exact_planar_projection_tolerance=scope.get("maximumExactPlanarProjectionErrorMetres").map(positive).transpose()?.unwrap_or(0.);
        if exact_planar_projection_tolerance>0.&&(exact_planar_overlay_steps==0||exact_planar_projection_tolerance>1e-6){
            return Err("E_SCOPE: optional portable projection of exact rational chart geometry needs a signed metric bound".into());
        }
        let out=Self{primary:primary.into(),alternates,near_support,exact_partial_support,exact_planar_overlay_steps,exact_planar_projection_tolerance,supplemental_checks,supplemental_triangles,supplemental_gap,stride:size(&scope["sampleStridePixels"])?,max_rays:size(&scope["maximumWitnessRaysPerView"])?,
            max_vertices:size(&scope["maximumCandidateVertices"])?,max_faces:size(&scope["maximumCandidateFaces"])?,
            max_pairs:size(&scope["maximumIntersectionPairs"])?,min_fit_pixels:size(&scope["minimumFitPixelsPerFace"])?,
            min_check_pixels:size(&scope["minimumHeldoutPixelsPerFace"])?,min_check_pairs:size(&scope["minimumHeldoutPairs"])?,
            max_span:positive(&scope["maximumCellAxialSpanMetres"])?,max_edge:positive(&scope["maximumEdgeMetres"])?,
            max_vertex_error:positive(&scope["maximumVertexUncertaintyMetres"])?,
            max_disagreement:positive(&scope["maximumFirstHitDisagreementMetres"])?};
        if !(2..=32).contains(&out.stride)||out.max_rays>500000||out.max_vertices>262144||out.max_faces>524288
            ||out.min_check_pairs>pairs.iter().filter(|v|v.heldout).count()||out.max_pairs>16_777_216
            ||out.min_fit_pixels>1024||out.min_check_pixels>1024||out.max_span>0.5||out.max_edge>1.
            ||out.max_vertex_error>0.05||out.max_disagreement>0.05{
            return Err("E_LIMIT: conservative covered-cell and actual reprojection limits for bare-body counterpart".into());
        }
        Ok(out)
    }
    pub(super) fn retention_for(&self,pair:&Pair<'_>)->Option<usize>{
        (pair.heldout||pair.root==self.primary||self.alternates.iter().any(|root|root.as_str()==pair.root)).then_some(self.max_rays)
    }
}
#[derive(Clone,Copy)]
struct Backprojected{xyz:Point,uncertainty:f64,pixel:usize,depth:[f64;2]}
fn inverse_camera(matrix:&Matrix)->Option<[[Interval;3];3]>{
    let a=matrix.map(|row|[row[0],row[1],row[2]].map(Interval::exact));
    let cofactors=a.map(|_|[Interval::exact(0.);3]);
    let mut cofactors=cofactors;
    for i in 0..3{for j in 0..3{
        let (r,s)=((i+1)%3,(i+2)%3);let (k,l)=((j+1)%3,(j+2)%3);
        cofactors[i][j]=a[r][k].mul(a[s][l]).sub(a[r][l].mul(a[s][k]));
    }}
    let det=(0..3).fold(Interval::exact(0.),|value,k|value.add(a[0][k].mul(cofactors[0][k])));
    if det.sign()==0{return None;}
    let inverse=std::array::from_fn(|i|std::array::from_fn(|j|cofactors[j][i].div(det)));
    inverse.iter().flatten().all(|cell|cell.finite()).then_some(inverse)
}
fn unproject(pair:&Pair<'_>,inverse:&[[Interval;3];3],pixel:usize,depth:[f64;2],limit:f64)->Option<Backprojected>{
    let x=(pixel%pair.width) as f64+0.5;let y=(pixel/pair.width) as f64+0.5;
    let z=Interval::enclosing(depth[0],depth[1]);
    // All three homogeneous coordinates carry the SAME measured depth.
    // Transform the original ray direction before multiplying that depth;
    // boxing each homogeneous coordinate independently falsely widens
    // calibrated principal-point cancellation in oblique cameras.
    let ray=[Interval::enclosing(x-pair.radius,x+pair.radius),Interval::enclosing(y-pair.radius,y+pair.radius),Interval::exact(1.)];
    let intervals=inverse.map(|row|{
        let direction=(0..3).fold(Interval::exact(0.),|a,k|a.add(row[k].mul(ray[k])));
        let origin=(0..3).fold(Interval::exact(0.),|a,k|a.add(row[k].mul(Interval::exact(pair.matrix[k][3]))));
        direction.mul(z).sub(origin)
    });
    if intervals.iter().any(|iv|!iv.finite()){return None;}
    let xyz=intervals.map(|r|r.lo*0.5+r.hi*0.5);
    let extent=intervals.iter().zip(xyz).map(|(r,v)|r.sub(Interval::exact(v))).fold(Interval::exact(0.),|a,z|
        a.add(Interval::exact(z.lo.abs().max(z.hi.abs()))));
    (extent.finite()&&extent.hi<=limit).then_some(Backprojected{xyz,uncertainty:extent.hi,pixel,depth})
}
#[derive(Clone,Copy)]
struct Face{vertices:[usize;3],region:usize,complete_fit_cell_depth_bound:f64,complete_fit_rays:usize}
struct Mesh{vertices:Vec<Backprojected>,faces:Vec<Face>}
// Complete qualified parent faces retain their original region seed. Each
// connected partial element instead receives a separate reconstruction-local
// key and keeps its actual source face and cell incidence explicitly. This
// must not allow a ray straddling a child boundary to borrow the parent's role.
struct RegionMap{
    whole:Vec<Option<usize>>,
    partial:BTreeMap<(usize,usize),usize>,
    partial_groups:BTreeMap<usize,(usize,usize)>, // key -> (group ordinal, real seed face)
}
impl RegionMap{
    fn resolve(&self,ray:&BareRay)->Option<usize>{
        self.whole.get(ray.source_face).copied().flatten().or_else(||
            ray.source_subcell.and_then(|cell|self.partial.get(&(ray.source_face,cell)).copied()))
    }
    fn lookup_work(&self)->u64{32+u64::from(usize::BITS-self.partial.len().leading_zeros())*24}
    fn read(regions:&Value,partial:&Value,faces:usize,subdivisions:usize,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        b.reserve(u64::try_from(faces)?.checked_mul(64).ok_or("E_LIMIT: actual accepted equipment-face domain")?)?;
        let mut map=Self{whole:vec![None;faces],partial:BTreeMap::new(),partial_groups:BTreeMap::new()};
        for region in regions.as_array().ok_or("E_INTEGRITY: actual verified equipment region incidence")?{
            if region["hypothesis"]!="separable-equipment"{continue;}
            let key=count(&region["regionSeedSourceFace"])?;
            if key>=faces{return Err("E_BINDING: original equipment region seed is not a source face".into());}
            for face in region["sourceFaceIndices"].as_array().ok_or("E_INTEGRITY: original equipped face indices")?{
                b.charge(16,c)?;
                let slot=map.whole.get_mut(count(face)?).ok_or("E_INTEGRITY: retained equipment geometry source face")?;
                if slot.replace(key).is_some(){return Err("E_INTEGRITY: conflicting actual classified equipment regions".into());}
            }
        }
        if partial.is_null(){return Ok(map);}
        let valid=super::all_subcells(subdivisions).collect::<BTreeSet<_>>();
        let groups=partial["nativeConnectedSubregions"].as_array().ok_or("E_BINDING: actual separately witnessed partial element groups")?;
        for (ordinal,group) in groups.iter().enumerate(){
            b.charge(32,c)?;
            if group["role"]!="separable-equipment"{continue;}
            let native=&group["nativeIndependentSurface"];
            let parents=native["sourceFaces"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual equipment child source faces")?;
            let cells=native["sourceSubcells"].as_array().filter(|v|v.len()==parents.len()).ok_or("E_BINDING: actual equipment child source cells")?;
            if native["triangles"].as_array().is_none_or(|v|v.len()!=parents.len()){
                return Err("E_BINDING: qualified partial element topology differs from its source cells".into());
            }
            let key=faces.checked_add(ordinal).ok_or("E_LIMIT: actual partial equipment region identity")?;
            let mut seed=usize::MAX;
            b.reserve(192)?;
            for (parent,cell) in parents.iter().zip(cells){
                b.charge(128,c)?;
                let face=count(parent)?;let cell=count(cell)?;
                if face>=faces||map.whole[face].is_some()||!valid.contains(&cell){
                    return Err("E_BINDING: partial equipment cell must belong to an unresolved original face".into());
                }
                b.reserve(160)?;
                if map.partial.insert((face,cell),key).is_some(){return Err("E_BINDING: conflicting qualified partial equipment cells".into());}
                seed=seed.min(face);
            }
            map.partial_groups.insert(key,(ordinal,seed));
        }
        Ok(map)
    }
}
// Two consistent image-space triangulations of a registered rectangular
// footprint. All lattice samples on the diagonal belong to both faces.
const RASTER_DIAGONALS:[[[usize;3];2];2]=[[[0,1,2],[0,2,3]],[[0,1,3],[1,2,3]]];
fn raster_support(i:usize,j:usize,w:usize,h:usize)->[bool;4]{
    // Tile extents are bounded by the signed stride (at most 32).
    let dx=i*h;let dy=j*w;let reverse=dx+dy;
    [dy<=dx,dy>=dx,reverse<=w*h,reverse>=w*h]
}

// The signed edge extent is a metric Euclidean length. The retained L1
// positional uncertainty bounds Euclidean displacement as well, so subtract
// both endpoint uncertainty radii before the exact squared-distance check.
// This is not a relaxation of the edge limit or the camera uncertainty.
fn native_edge_with_uncertainty(a:Backprojected,z:Backprojected,limit:f64)->bool{
    let remaining=Interval::exact(limit).sub(Interval::exact(a.uncertainty)).sub(Interval::exact(z.uncertainty));
    if !remaining.finite()||remaining.lo<=0.{return false;}
    let squared=(0..3).fold(Interval::exact(0.),|total,k|{
        let d=Interval::exact(a.xyz[k]).sub(Interval::exact(z.xyz[k]));
        let upper=d.lo.abs().max(d.hi.abs());
        total.add(Interval::exact(upper).mul(Interval::exact(upper)))
    });
    let allowed=Interval::exact(remaining.lo).mul(Interval::exact(remaining.lo));
    squared.finite()&&allowed.finite()&&squared.hi<=allowed.lo
}
fn candidates(spec:&Settings,pair:&Pair<'_>,cloud:&BareRays,regions:&RegionMap,b:&mut Budget,c:&AtomicBool)->Result<Mesh>{
    let Some(inverse)=inverse_camera(&pair.matrix)else{return Ok(Mesh{vertices:Vec::new(),faces:Vec::new()});};
    let stride=spec.stride;let mut mesh=Mesh{vertices:Vec::new(),faces:Vec::new()};
    let mut index=BTreeMap::<(usize,usize),usize>::new();
    let edge_admitted=|a:Backprojected,z:Backprojected|native_edge_with_uncertainty(a,z,spec.max_edge);
    let outward=camera_sign(&pair.matrix)>0;
    // Sparse original pixels nominate actual incident grid cells. A missing
    // top-left corner must not suppress the opposite observed triangle;
    // trailing partial tiles cover the otherwise dropped image margin.
    let mut tiles=BTreeSet::new();
    let last_x=pair.width.saturating_sub(1);let last_y=pair.height.saturating_sub(1);
    if last_x==0||last_y==0{return Ok(mesh);}
    for (&pixel,ray) in cloud{
        b.charge(regions.lookup_work(),c)?;
        if regions.resolve(ray).is_none(){continue;}
        let x=pixel%pair.width;let y=pixel/pair.width;
        let a=x/stride*stride;let z=y/stride*stride;
        for i in [Some(a),(x==a).then(||a.checked_sub(stride)).flatten()].into_iter().flatten(){
            for j in [Some(z),(y==z).then(||z.checked_sub(stride)).flatten()].into_iter().flatten(){
                b.charge(32,c)?;
                if i<last_x&&j<last_y&&!tiles.contains(&(j,i)){b.reserve(96)?;tiles.insert((j,i));}
            }
        }
    }
    for (y,x) in tiles{
        b.charge(96,c)?;
        let w=stride.min(last_x-x);let h=stride.min(last_y-y);
        let corners=[y*pair.width+x,y*pair.width+x+w,(y+h)*pair.width+x+w,(y+h)*pair.width+x];
        let corner= corners.map(|pixel|cloud.get(&pixel).and_then(|row|Some((
            regions.resolve(row)?,unproject(pair,&inverse,pixel,row.bare,spec.max_vertex_error)?))));
        let mut valid=[None;4];
        let mut allowed=[None;4];
        for (diagonal,faces) in RASTER_DIAGONALS.iter().enumerate(){for (side,&tri) in faces.iter().enumerate(){
            let face=diagonal*2+side;
            let [Some(a),Some(z),Some(u)]=tri.map(|k|corner[k])else{continue;};
            if a.0!=z.0||a.0!=u.0{continue;}
            let [p,q,r]=[a.1,z.1,u.1];
            if [(p,q),(q,r),(r,p)].iter().any(|&(a,z)|!edge_admitted(a,z)){continue;}
            let points=[p.xyz,q.xyz,r.xyz];
            let mut nondegenerate=false;
            for k in 0..3{
                if orientation_2d(points.map(|v|[v[(k+1)%3],v[(k+2)%3]]),b,c)?!=Ordering::Equal{nondegenerate=true;break;}
            }
            if !nondegenerate{continue;}
            let [Some(p),Some(q),Some(r)]=points.map(|v|project(&pair.matrix,v,0.))else{continue;};
            let lo=p.axial.lo.min(q.axial.lo).min(r.axial.lo);
            let hi=p.axial.hi.max(q.axial.hi).max(r.axial.hi);
            allowed[face]=Some((a.0,Interval::enclosing(lo,hi),f64::INFINITY,f64::NEG_INFINITY,0usize));
        }}
        // Each candidate requires complete measured coverage of its own
        // footprint, including edges. No interpolation across an unobserved
        // pixel, a limb boundary, or the other half's measured depth band.
        for j in 0..=h{for i in 0..=w{
            b.charge(regions.lookup_work()+48,c)?;
            if allowed.iter().all(Option::is_none){break;}
            let sample=cloud.get(&((y+j)*pair.width+x+i)).and_then(|r|Some((regions.resolve(r)?,r.bare)));
            for (face,included) in raster_support(i,j,w,h).into_iter().enumerate(){
                if !included{continue;}
                let Some((region,axial,lo,hi,rays))=allowed[face]else{continue;};
                allowed[face]=sample.filter(|(source,_)|*source==region)
                    .map(|(_,depth)|(region,axial,lo.min(depth[0]),hi.max(depth[1]),rays+1));
            }
        }}
        for (i,row) in allowed.into_iter().enumerate(){
            let Some((region,axial,lo,hi,rays))=row else{continue;};
            if Interval::exact(hi).sub(Interval::exact(lo)).hi>spec.max_span{continue;}
            let error=axial.sub(Interval::enclosing(lo,hi));let bound=error.lo.abs().max(error.hi.abs());
            if error.finite()&&bound<=spec.max_disagreement{valid[i]=Some((region,bound,rays));}
        }
        let score=|diagonal:usize|{
            let rows=&valid[diagonal*2..diagonal*2+2];
            (rows.iter().flatten().count(),rows.iter().flatten().map(|(_,bound,_)|*bound).fold(0f64,f64::max))
        };
        let (a,z)=(score(0),score(1));
        let chosen=usize::from(z.0>a.0||z.0==a.0&&z.1<a.1);
        for (side,&tri) in RASTER_DIAGONALS[chosen].iter().enumerate(){
            let Some((region,full_cell_fit,complete_fit_rays))=valid[chosen*2+side]else{continue;};
            if mesh.faces.len()>=spec.max_faces{return Err("E_LIMIT: actual editable bare counterpart faces".into());}
            let mut ids=[0;3];
            for (k,i) in tri.into_iter().enumerate(){
                let (_,point)=corner[i].ok_or("E_INTEGRITY: independently observed native raster corner")?;
                ids[k]=if let Some(&known)=index.get(&(region,point.pixel)){known}else{
                    if mesh.vertices.len()>=spec.max_vertices{return Err("E_LIMIT: actual editable bare counterpart vertices".into());}
                    b.reserve(384)?;let id=mesh.vertices.len();mesh.vertices.push(point);index.insert((region,point.pixel),id);id
                };
            }
            if outward{ids.swap(1,2);}
            b.reserve(208)?;mesh.faces.push(Face{vertices:ids,region,complete_fit_cell_depth_bound:full_cell_fit,complete_fit_rays});
        }
    }
    Ok(mesh)
}
#[path="owned_character_bare_reprojection.rs"]mod reprojection;
#[derive(Default)]
struct FitCheck{fit_count:usize,heldout_pairs:usize,contradicted:bool,max_fit:f64,max_check:f64}
fn observe(mesh:&Mesh,incidence:&[[usize;3]],pair:&Pair<'_>,cloud:&BareRays,regions:&RegionMap,counts:&mut[FitCheck],
    spec:&Settings,near:f64,band:usize,distributed:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let result=b.with_live_scope(|b|->Result<Value>{
        b.reserve(u64::try_from(mesh.faces.len())?.checked_mul(64).ok_or("E_LIMIT: actual independent fit coverage")?)?;
        let chart=reprojection::Chart::new(mesh,incidence,&pair.matrix,near,b,c)?;
        let mut seen=vec![0usize;mesh.faces.len()];let mut residual=vec![0f64;mesh.faces.len()];let mut conflicts=vec![false;mesh.faces.len()];
        let mut coverage=if distributed{vec![0u8;mesh.faces.len()]}else{Vec::new()};
        let pixel_bytes=u64::try_from(std::mem::size_of::<Pixel<'_>>())?.checked_mul(3).and_then(|v|v.checked_add(64))
            .ok_or("E_LIMIT: actual heldout paired-source ray bytes")?;
        let mut ray_count=0usize;let mut behind_original=0usize;let mut foreign_free_space=0usize;
        let mut same_region_unresolved_occlusion=0usize;
        for start in (0..pair.height).step_by(band){
            let end=(start+band).min(pair.height);
            let mut rows=BTreeMap::<usize,Vec<Pixel<'_>>>::new();
            let baseline=b.live_bytes;
            for (&pixel,row) in cloud.range(start*pair.width..end*pair.width){
                b.charge(regions.lookup_work(),c)?;
                let x=pixel%pair.width;let y=pixel/pair.width;
                if !rows.contains_key(&y){b.reserve(384)?;}
                b.reserve(pixel_bytes)?;
                rows.entry(y).or_default().push(Pixel{x,depth:row.bare,rgb:None,semantic:None,nearest:None,other_lower:f64::INFINITY});
            }
            chart.trace(&mut rows,pair.width,pair.height,pair.radius,b,c)?;
            for (&y,row) in &rows{for ray in row{
                b.charge(64,c)?;
                let Some(hit)=ray.nearest else{continue;};
                if !hit.outward||hit.axial.hi>=ray.other_lower{continue;}
                let original=&cloud[&(y*pair.width+ray.x)];
                b.charge(regions.lookup_work(),c)?;
                let same=Some(mesh.faces[hit.face].region)==regions.resolve(original);
                let observed=Interval::enclosing(ray.depth[0],ray.depth[1]);
                let difference=hit.axial.sub(observed);
                if !difference.finite(){continue;}
                let error=difference.lo.abs().max(difference.hi.abs());
                // Original depth ahead of the candidate occludes it; it
                // cannot be positive evidence or contradictory free space.
                // A candidate definitely before an original return is
                // inconsistent even if that original is a different region.
                if difference.lo>spec.max_disagreement{
                    behind_original+=1;
                    // In a distributed reciprocal equivalence check, an
                    // unexplained nearer return belonging to the very same
                    // original region prevents promotion of the entire face.
                    // Ordinary partial acquisition may still preserve the
                    // independently visible portion; this is not free space.
                    if distributed&&same{conflicts[hit.face]=true;same_region_unresolved_occlusion+=1;}
                    continue;
                }
                if difference.hi< -spec.max_disagreement{
                    conflicts[hit.face]=true;
                    if !same{foreign_free_space+=1;}
                    continue;
                }
                if same&&error<=spec.max_disagreement{
                    seen[hit.face]+=1;residual[hit.face]=residual[hit.face].max(error);ray_count+=1;
                    if distributed{
                        if let Some((weights,uncertainty))=super::super::barycentric_localization(hit){
                            if let Some(cell)=super::super::coverage_cell(weights,uncertainty,2){
                                coverage[hit.face]|=1u8<<cell;
                            }
                        }
                    }
                }
            }}
            drop(rows);b.live_bytes=baseline;
        }
        let minimum=if pair.heldout{spec.min_check_pixels}else{spec.min_fit_pixels};
        let mut supported=0usize;let mut contradicted=0usize;
        for (face,data) in counts.iter_mut().enumerate(){
            b.charge(16,c)?;
            data.contradicted|=conflicts[face];contradicted+=usize::from(conflicts[face]);
            if seen[face]>=minimum&&!conflicts[face]&&(!distributed||coverage[face].count_ones()==4){
                supported+=1;
                if pair.heldout{data.heldout_pairs+=1;data.max_check=data.max_check.max(residual[face]);}
                else{data.fit_count=seen[face];data.max_fit=data.max_fit.max(residual[face]);}
            }
        }
        Ok(json!({"root":pair.root,"partition":if pair.heldout{"heldout"}else{"fit"},
            "state":"actually-compared-bare-counterpart-first-hits","supportedFaces":supported,"contradictedFaces":contradicted,
            "definiteMeasurementMatches":ray_count,"requiredFourFaceSubcells":distributed,
            "cameraProjection":chart.receipt(),"originalForegroundOccludedRays":behind_original,
            "unresolvedSameRegionForegroundInReciprocalProof":same_region_unresolved_occlusion,
            "incompatibleObservedFreeSpaceFromOtherRegions":foreign_free_space,"sourceBareRoot":pair.record["bare"]["nativeDepth"]["sourceRoot"],
            "sourceBareSha256":pair.record["bare"]["nativeDepth"]["sha256"]}))
    })?;
    let retained=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retained)?;Ok(result)
}

fn extract(mesh:&Mesh,counts:&[FitCheck],s:&Settings,frame:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.reserve(u64::try_from(mesh.faces.len())?.checked_mul(1536).ok_or("E_LIMIT: admitted actual reconstructed open-region topology")?)?;
    let mut edges=BTreeMap::<(usize,[usize;2]),(usize,Option<usize>)>::new();
    let mut links=vec![[None;3];mesh.faces.len()];
    // A small original raster triangle can have complete measured coverage
    // and no strict interior lattice point. Count its verified original fit
    // footprint separately from independent heldout observations.
    let fit_rays=|i:usize|counts[i].fit_count.max(mesh.faces[i].complete_fit_rays);
    let accepted=|i:usize|!counts[i].contradicted&&fit_rays(i)>=s.min_fit_pixels&&counts[i].heldout_pairs>=s.min_check_pairs;
    for (i,face) in mesh.faces.iter().enumerate().filter(|(i,_)|accepted(*i)){
        for k in 0..3{
            b.charge(48,c)?;
            let mut edge=[face.vertices[k],face.vertices[(k+1)%3]];edge.sort_unstable();
            let key=(face.region,edge);
            if let Some((peer,second))=edges.get_mut(&key){
                if second.replace(i).is_some(){return Err("E_GEOMETRY: nonmanifold actual bare counterpart edge".into());}
                let adjacent=mesh.faces[*peer].vertices;
                let other=(0..3).find(|j|adjacent[*j]==face.vertices[(k+1)%3]&&adjacent[(*j+1)%3]==face.vertices[k])
                    .ok_or("E_GEOMETRY: actual opposite open-surface edge directions")?;
                links[i][k]=Some(*peer);links[*peer][other]=Some(i);
            }else{edges.insert(key,(i,None));}
        }
    }
    let mut patches=Vec::new();let mut visited=vec![false;mesh.faces.len()];
    for seed in 0..mesh.faces.len(){
        b.charge(12,c)?;
        if visited[seed]||!accepted(seed){continue;}
        let mut queue=vec![seed];let mut component=Vec::new();visited[seed]=true;
        while let Some(face)=queue.pop(){
            b.charge(32,c)?;component.push(face);
            for &peer in links[face].iter().flatten(){
                if !visited[peer]{visited[peer]=true;queue.push(peer);}
            }
        }
        let mut local=BTreeMap::new();let mut vertices=Vec::new();let mut triangles=Vec::new();let mut pixels=Vec::new();let mut proof=Vec::new();
        let mut boundary=BTreeMap::new();let mut arrivals=BTreeSet::new();let mut coherent=true;
        for face in component{
            let mut row=[0;3];
            for (i,&id) in mesh.faces[face].vertices.iter().enumerate(){
                b.charge(64,c)?;
                row[i]=*local.entry(id).or_insert_with(||{
                    let ordinal=vertices.len();let source=mesh.vertices[id];vertices.push(source.xyz);
                    pixels.push(json!({"pixelIndex":source.pixel,"bareFirstHitAxialMetres":source.depth,
                        "worldCoordinateL1UncertaintyMetres":source.uncertainty}));ordinal
                });
            }
            for (side,peer) in links[face].iter().enumerate(){
                if peer.is_none(){
                    let from=row[side];let to=row[(side+1)%3];
                    if boundary.insert(from,to).is_some()||!arrivals.insert(to){coherent=false;}
                }
            }
            triangles.push(row);
            proof.push(json!({"sourceCandidateFace":face,"independentHeldoutPairs":counts[face].heldout_pairs,
                "fitRayComparisons":fit_rays(face),"strictInteriorFitRayComparisons":counts[face].fit_count,
                "completeFitFootprintRayComparisons":mesh.faces[face].complete_fit_rays,
                "worstFitAxialDisagreementMetres":counts[face].max_fit.max(mesh.faces[face].complete_fit_cell_depth_bound),
                "completeFitCellAxialDisagreementBoundMetres":mesh.faces[face].complete_fit_cell_depth_bound,
                "worstHeldoutAxialDisagreementMetres":counts[face].max_check}));
        }
        if !coherent||boundary.is_empty()||boundary.keys().copied().collect::<BTreeSet<_>>()!=arrivals{continue;}
        let mut loops=Vec::new();
        while let Some(&start)=boundary.keys().next(){
            let mut ring=vec![start];let mut next=start;
            loop{
                b.charge(16,c)?;
                next=boundary.remove(&next).ok_or("E_GEOMETRY: ordered actual open-region boundary")?;
                if next==start{break;}
                ring.push(next);
            }
            if ring.len()<3{return Err("E_GEOMETRY: degenerate actual open counterpart boundary".into());}
            loops.push(ring);
        }
        patches.push(json!({"priorEquippedRegionSeedFace":mesh.faces[seed].region,"geometry":{"vertices":vertices,"triangles":triangles,
            "frame":frame,"units":"m","closed":false},"actualSourceVertexRays":pixels,"actualFaceEvidence":proof,"orientedBoundaryLoops":loops,
            "inventedBoundaryCaps":false,"intrinsicAnatomicalPartInferred":false,"rigRestored":false}));
    }
    Ok(Value::Array(patches))
}

pub(super) fn construct(s:&Settings,pairs:&[Pair<'_>],clouds:&[BareRays],regions:&Value,partial:&Value,faces:usize,subdivisions:usize,near:f64,band:usize,frame:&Value,fusion_policy:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let result=b.with_live_scope(|b|->Result<Value>{
        if pairs.len()!=clouds.len(){return Err("E_INTEGRITY: actual paired capture records and measured rays correspond".into());}
        let primary=pairs.iter().position(|v|!v.heldout&&v.root==s.primary).ok_or("E_EVIDENCE: exact fit source for reconstructed bare body")?;
        let mapping=RegionMap::read(regions,partial,faces,subdivisions,b,c)?;
        let mut output=construct_chart(s,pairs,clouds,primary,&mapping,near,band,frame,b,c)?;
        if !s.alternates.is_empty(){
            let mut charts=Vec::new();
            for root in &s.alternates{
                b.charge(0,c)?;
                let i=pairs.iter().position(|v|!v.heldout&&v.root==root.as_str()).ok_or("E_EVIDENCE: exact alternate bare-body fit pair")?;
                let chart=construct_chart(s,pairs,clouds,i,&mapping,near,band,frame,b,c)?;
                b.reserve(256)?;
                charts.push(chart);
            }
            let cross=s.near_support.as_ref().map(|limits|near_support::Context{limits,settings:s,pairs,clouds,regions:&mapping,near,band});
            let supplemental=select_supplement(&output["patches"],&charts,s.supplemental_checks,s.supplemental_triangles,s.supplemental_gap,
                cross.as_ref(),s.exact_partial_support,s.exact_planar_overlay_steps,s.exact_planar_projection_tolerance,b,c)?;
            let mut supplemental=supplemental;
            if let Some(limits)=surface_fusion::Limits::read(fusion_policy)?{
                let groups=fuse_competing_charts(&output["patches"],&charts,&supplemental,pairs,clouds,
                    &mapping,s,&limits,near,band,frame,b,c)?;
                if !groups.is_empty(){
                    let original=std::mem::replace(&mut output["patches"],Value::Null);
                    let retained=crate::native_program::value_bytes(&original,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                    b.reserve(retained)?;
                    let mut next=original.as_array().ok_or("E_BINDING: actual unmodified primary original charts")?.clone();
                    let mut locators=Vec::new();let mut remeshed=false;
                    let mut consumed_alternates=BTreeSet::new();
                    for (primary,patch) in groups{
                        for original in patch["checkedSurfaceFusion"]["originalFitLocators"].as_array()
                            .ok_or("E_BINDING: actual fused chart original locators")?{
                            b.charge(32,c)?;
                            if let Some(chart)=original.get("alternateChart"){
                                b.reserve(96)?;
                                if !consumed_alternates.insert((count(chart)?,count(&original["alternatePatch"])?)){
                                    return Err("E_BINDING: one accepted fusion per alternate body chart patch".into());
                                }
                            }
                        }
                        remeshed|=patch["checkedSurfaceFusion"]["schema"]=="asterion.character-checked-metric-surface-fusion/1";
                        b.reserve(1024)?;
                        locators.push(json!({"primaryPatch":primary,"originalFitLocators":patch["checkedSurfaceFusion"]["originalFitLocators"],
                            "unchangedOriginalRepresentative":patch["checkedSurfaceFusion"]["originalRepresentativeGeometryUnchanged"]==true}));
                        next[primary]=patch;
                    }
                    let direct=supplemental["patches"].as_array_mut()
                        .ok_or("E_BINDING: actual independently separated supplemental patches")?;
                    for locator in direct.iter(){
                        b.charge(u64::from(usize::BITS-consumed_alternates.len().leading_zeros())*16+32,c)?;
                        count(&locator["chart"])?;count(&locator["patch"])?;
                    }
                    direct.retain(|locator| !locator["chart"].as_u64().zip(locator["patch"].as_u64())
                        .is_some_and(|(chart,patch)| consumed_alternates.contains(&(chart as usize,patch as usize))));
                    output["patches"]=Value::Array(next);
                    output["unmodifiedPrimaryPatches"]=original;
                    supplemental["state"]=json!("independently-checked-nonmatching-surface-fusion");
                    supplemental["overlapFusionIsDerivedNotOriginal"]=json!(remeshed);
                    supplemental["overlappingAlternativesRetainedInFull"]=json!(true);
                    supplemental["independentlyFusedLocalCharts"]=Value::Array(locators);
                    supplemental["noncoincidentFoldBridgesConstructed"]=json!(false);
                }
            }
            output["alternateFitCharts"]=Value::Array(charts);
            output["multiViewSupplement"]=supplemental;
            if output["multiViewSupplement"]["patches"].as_array().is_some_and(|v|!v.is_empty())
                ||output["multiViewSupplement"]["partialExactSupportMerges"].as_array().is_some_and(|v|!v.is_empty()){
                output["state"]=json!("independently-supported-editable-open-bare-body-counterpart");
            }
        }
        b.reserve(768)?;
        output["actualQualifiedPartialEquipmentRegions"]=json!(mapping.partial_groups.len());
        output["actualQualifiedPartialEquipmentCells"]=json!(mapping.partial.len());
        output["unlocalizedRaysCanAuthorizePartialEquipment"]=json!(false);
        Ok(output)
    })?;
    let retained=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retained)?;Ok(result)
}

/// Split the actual spatial competition graph. No region hints can remove
/// a competing original: an unclassified/folded/different-region component
/// stays an unresolved original, while another disjoint cohort may proceed.
fn fuse_competing_charts(primary:&Value,charts:&[Value],supplemental:&Value,pairs:&[Pair<'_>],clouds:&[BareRays],
    mapping:&RegionMap,s:&Settings,limits:&surface_fusion::Limits,near:f64,band:usize,frame:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Vec<(usize,Value)>>{
    let candidates=b.with_live_scope(|b|->Result<Vec<(usize,Value)>>{
        let primary=primary.as_array().ok_or("E_BINDING: actual primary measured charts")?;
        let mut catalog=Vec::new();
        for (index,patch) in primary.iter().enumerate(){
            b.reserve(256)?;catalog.push((patch,None,index,measured_bounds(patch,b,c)?));
        }
        for (capture,chart) in charts.iter().enumerate(){
            for (patch,record) in chart["patches"].as_array().ok_or("E_BINDING: actual alternate measured charts")?.iter().enumerate(){
                b.reserve(256)?;catalog.push((record,Some(capture),patch,measured_bounds(record,b,c)?));
            }
        }
        let mut eligible=BTreeSet::new();
        let direct=supplemental["patches"].as_array().into_iter().flatten();
        let overlapping=supplemental["overlappingAlternatives"].as_array().into_iter().flatten().map(|row|&row["candidate"]);
        for locator in direct.chain(overlapping){
            b.charge(32,c)?;b.reserve(96)?;
            eligible.insert((count(&locator["chart"])?,count(&locator["patch"])?));
        }
        if primary.is_empty()||eligible.is_empty(){return Ok(Vec::new());}
        let mut reserved_primary=BTreeSet::new();
        for (key,anchor) in [("partialExactSupportMerges","primary"),("exactSupportReconciliations","representative"),
            ("crossVerifiedNearSupportReconciliations","representative")]{
            for row in supplemental[key].as_array().into_iter().flatten(){
                b.charge(32,c)?;
                if let Some(p)=row[anchor].get("primaryPatch"){
                    b.reserve(96)?;reserved_primary.insert(count(p)?);
                }
            }
        }
        let mut done=BTreeSet::new();let mut output=Vec::new();let mut examined=0usize;let mut triangle_work=0usize;
        // Any source within the permitted chart displacement must be
        // governed by the same local proof, even where a legacy supplemental
        // grant used a smaller pure-separation margin.
        let exclusion_gap=Interval::exact(s.supplemental_gap).add(Interval::exact(limits.worst_local_motion())).hi;
        'cohorts:for start in 0..primary.len(){
            b.charge(16,c)?;
            if done.contains(&start)||reserved_primary.contains(&start){continue;}
            let mut members=vec![start];let mut seen=BTreeSet::from([start]);let mut at=0;
            while at<members.len(){
                let i=members[at];at+=1;
                for (j,&(patch_j,_,_,bounds_j)) in catalog.iter().enumerate(){
                    if seen.contains(&j){continue;}
                    if examined>=s.supplemental_checks{break 'cohorts;}
                    examined+=1;b.charge(64,c)?;
                    if separated_axis(catalog[i].3,bounds_j,exclusion_gap){continue;}
                    if s.supplemental_triangles>0{
                        match triangle_separation(catalog[i].0,patch_j,exclusion_gap,&mut triangle_work,s.supplemental_triangles,b,c)?{
                            Separation::Strict=>continue,
                            Separation::Exhausted=>break 'cohorts,
                            Separation::Competing=>{},
                        }
                    }
                    if j<primary.len()||members.len()>=limits.views||done.contains(&j){
                        continue 'cohorts;
                    }
                    let (_,capture,patch,_)=catalog[j];
                    if capture.is_none_or(|view|!eligible.contains(&(view,patch))){continue 'cohorts;}
                    b.reserve(96)?;seen.insert(j);members.push(j);
                }
            }
            if members.len()<2{continue;}
            let group=b.with_live_scope(|b|->Result<Option<Value>>{
                let mut selected=Vec::new();let mut originals=Vec::new();let mut fit_ids=Vec::new();let mut locators=Vec::new();
                let mut captures=BTreeSet::new();
                for &group_index in &members{
                    let (record,capture,index,_)=catalog[group_index];
                    if !captures.insert(capture){return Ok(None);}
                    let Some(proof)=exact_patch(record,b,c)?else{return Ok(None);};
                    let ordinal=pairs.iter().position(|v|!v.heldout&&v.root==proof.root)
                        .ok_or("E_EVIDENCE: exact authorized fit original of competing registered body chart")?;
                    b.reserve(384)?;
                    fit_ids.push(ordinal);selected.push(proof);originals.push(record);
                    locators.push(if let Some(view)=capture{json!({"alternateChart":view,"alternatePatch":index})}
                        else{json!({"primaryPatch":index})});
                }
                let patch=surface_fusion::fuse_bank(&selected,&originals,&fit_ids,pairs,clouds,mapping,s,limits,near,band,frame,b,c)?;
                let patch=if patch.is_some(){patch}else{
                    let (depth,cells)=limits.folded_qualification();
                    let stripped=folded::extend(&selected,&originals,&fit_ids,pairs,clouds,mapping,s,limits.worst_local_motion()*0.5,
                        depth,cells,near,band,b,c)?;
                    if stripped.is_some(){stripped}else{
                        folded::retain(&selected,&originals,&fit_ids,pairs,clouds,mapping,s,limits.worst_local_motion()*0.5,
                            depth,cells,near,band,b,c)?
                    }
                };
                Ok(patch.map(|mut p|{
                    p["checkedSurfaceFusion"]["originalFitLocators"]=Value::Array(locators);p
                }))
            })?;
            if let Some(fused)=group{
                b.reserve(crate::native_program::value_bytes(&fused,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
                for member in members{b.reserve(96)?;done.insert(member);}
                output.push((start,fused));
            }
        }
        Ok(output)
    })?;
    for (_,patch) in &candidates{
        b.reserve(crate::native_program::value_bytes(patch,b.max_bytes.saturating_sub(b.live_bytes),0)?)?;
    }
    Ok(candidates)
}

pub(super) fn reopen_partial_fold(patch:&Value,originals:&[&Value],pairs:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    folded::reopen_partial(patch,originals,pairs,b,c)
}

fn construct_chart(s:&Settings,pairs:&[Pair<'_>],clouds:&[BareRays],primary:usize,mapping:&RegionMap,near:f64,band:usize,frame:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let result=b.with_live_scope(|b|->Result<Value>{
        let fit=&pairs[primary];let mesh=candidates(s,fit,&clouds[primary],mapping,b,c)?;
        if mesh.faces.is_empty(){
            return Ok(json!({"state":"unresolved-no-observed-continuous-bare-counterpart-cells","patches":[],"sourceFitPair":fit.root,
                "canonicalMutation":false,"filledUnknownRegions":false}));
        }
        b.reserve(u64::try_from(mesh.faces.len())?.checked_mul(128).ok_or("E_LIMIT: actual bare candidate mesh and comparison incidence")?)?;
        let incidence=mesh.faces.iter().map(|f|f.vertices).collect::<Vec<_>>();
        let tree=Bvh::build(incidence.len(),4,|i|Ok(incidence[i].map(|v|mesh.vertices[v].xyz)),b,c)?;
        let (tested,overlap)=tree.surface_intersections(&incidence,s.max_pairs,1,b,c)?;
        let resident=tree.resident_bytes();drop(tree);b.release(resident);
        if !overlap.is_empty(){
            return Ok(json!({"state":"unresolved-actual-bare-counterpart-self-intersection","patches":[],"sourceFitPair":fit.root,
                "surfacePair":overlap[0],"canonicalMutation":false,"filledUnknownRegions":false}));
        }
        let mut counts=(0..mesh.faces.len()).map(|_|FitCheck::default()).collect::<Vec<_>>();
        let mut independent=Vec::new();
        for (id,pair) in pairs.iter().enumerate().filter(|(i,p)|*i==primary||p.heldout){
            let receipt=observe(&mesh,&incidence,pair,&clouds[id],mapping,&mut counts,s,near,band,false,b,c)?;
            b.reserve(256)?;independent.push(receipt);
        }
        let mut patches=extract(&mesh,&counts,s,frame,b,c)?;
        for patch in patches.as_array_mut().ok_or("E_INTEGRITY: actual independently checked bare-body patches")?{
            b.charge(24,c)?;b.reserve(768)?;
            patch["sourceFitPair"]=json!(fit.root);
            patch["sourceFitBareSha256"]=fit.record["bare"]["nativeDepth"]["sha256"].clone();
            let key=count(&patch["priorEquippedRegionSeedFace"])?;
            patch["priorEquippedRegionKey"]=json!(key);
            if let Some(&(group,seed))=mapping.partial_groups.get(&key){
                b.reserve(512)?;
                patch["priorEquippedRegionSeedFace"]=json!(seed);
                patch["priorEquippedMeasuredSubregion"]=json!({"nativeConnectedSubregionIndex":group,
                    "actualSeedSourceFace":seed,"reconstructionLocalRegionKey":key});
            }
            for ray in patch["actualSourceVertexRays"].as_array_mut().ok_or("E_BINDING: actual measured bare vertex rays")?{
                b.charge(mapping.lookup_work(),c)?;b.reserve(256)?;
                let source=clouds[primary].get(&count(&ray["pixelIndex"])?).ok_or("E_BINDING: actual original paired source ray")?;
                if mapping.resolve(source)!=Some(key){return Err("E_BINDING: reconstructed bare vertex left the exact equipped source domain".into());}
                ray["equippedSourceFace"]=json!(source.source_face);
                ray["equippedSourceSubcell"]=json!(source.source_subcell);
            }
        }
        let mut receipt=json!({"schema":"asterion.character-measured-bare-body-counterpart/1",
            "state":if patches.as_array().is_some_and(|p|!p.is_empty()){"independently-supported-editable-open-bare-body-counterpart"}else{"unresolved-insufficient-independent-bare-first-hits-or-open-topology"},
            "actualCandidateFaces":mesh.faces.len(),"actualSelfIntersectionPairsChecked":tested,"sourceFitPair":fit.root,
            "sourceFitPixelExtent":[fit.width,fit.height],"sourceFitBareSha256":fit.record["bare"]["nativeDepth"]["sha256"],
            "sourcePartition":"fit-only-chart-construction","surfaceSampling":"complete-triangular-original-neighborhoods",
            "adaptiveSourceDiagonals":true,"unsupportedRasterFootprintsRemainUnresolved":true,
            "maximumFirstHitDisagreementMetres":s.max_disagreement,
            "minimumIndependentHeldoutPairsPerFace":s.min_check_pairs,
            "scope":"Real measured bare-body first hits behind named or anonymous equipped regions at this registered pose. Unknown geometry and anatomical identity are not synthesized.",
            "filledUnknownRegions":false,"canonicalMutation":false});
        receipt["patches"]=patches;receipt["observations"]=Value::Array(independent);Ok(receipt)
    })?;
    let retained=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(retained)?;Ok(result)
}

/// Conservative whole-patch spatial separation includes every measured
/// vertex's signed-camera/RGB-D reconstruction uncertainty. No surface
/// matching or selected winner is inferred from spatially conflicting charts.
fn measured_bounds(patch:&Value,b:&mut Budget,c:&AtomicBool)->Result<[Interval;3]>{
    let positions=patch["geometry"]["vertices"].as_array().filter(|v|!v.is_empty())
        .ok_or("E_INTEGRITY: actual independently measured supplemental positions")?;
    let rays=patch["actualSourceVertexRays"].as_array().filter(|v|v.len()==positions.len())
        .ok_or("E_INTEGRITY: measured positional uncertainty for every supplemental vertex")?;
    let mut lo=[f64::INFINITY;3];let mut hi=[f64::NEG_INFINITY;3];
    for (p,ray) in positions.iter().zip(rays){
        b.charge(42,c)?;
        let p=super::super::tuple::<3>(p)?;
        let error=ray["worldCoordinateL1UncertaintyMetres"].as_f64().filter(|v|v.is_finite()&&*v>=0.)
            .ok_or("E_INTEGRITY: actual measured positional uncertainty")?;
        for i in 0..3{
            lo[i]=lo[i].min(Interval::exact(p[i]).sub(Interval::exact(error)).lo);
            hi[i]=hi[i].max(Interval::exact(p[i]).add(Interval::exact(error)).hi);
        }
    }
    let out=std::array::from_fn(|i|Interval::enclosing(lo[i],hi[i]));
    if out.iter().any(|v|!v.finite()){return Err("E_INTEGRITY: finite reconstructed position enclosures".into());}
    Ok(out)
}

fn separated_axis(a:[Interval;3],z:[Interval;3],gap:f64)->bool{
    (0..3).any(|axis|Interval::exact(a[axis].lo).sub(Interval::exact(z[axis].hi)).lo>gap
        ||Interval::exact(z[axis].lo).sub(Interval::exact(a[axis].hi)).lo>gap)
}
type MeasuredFace=([Point;3],f64,[Interval;3]);
fn measured_triangles(patch:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<MeasuredFace>>{
    let p=patch["geometry"]["vertices"].as_array().ok_or("E_INTEGRITY: measured supplemental triangle positions")?;
    let rays=patch["actualSourceVertexRays"].as_array().filter(|v|v.len()==p.len())
        .ok_or("E_INTEGRITY: every actual supplemental vertex must retain its uncertainty")?;
    let faces=patch["geometry"]["triangles"].as_array().filter(|v|!v.is_empty())
        .ok_or("E_INTEGRITY: actual measured supplemental triangle incidence")?;
    b.reserve(u64::try_from(faces.len())?.checked_mul(192).ok_or("E_LIMIT: actual supplemental triangle proof workspace")?)?;
    let mut result=Vec::new();result.try_reserve_exact(faces.len())?;
    for row in faces{
        b.charge(72,c)?;
        let corners=row.as_array().filter(|v|v.len()==3).ok_or("E_INTEGRITY: measured three-corner face")?;
        let mut points=[[0.;3];3];let mut error=0f64;
        for i in 0..3{
            let index=count(&corners[i])?;
            points[i]=super::super::tuple::<3>(p.get(index).ok_or("E_INTEGRITY: measured native supplemental face index")?)?;
            let uncertainty=rays[index]["worldCoordinateL1UncertaintyMetres"].as_f64().filter(|v|v.is_finite()&&*v>=0.)
                .ok_or("E_INTEGRITY: admitted metric supplemental uncertainty")?;
            error=error.max(uncertainty);
        }
        let bounds=std::array::from_fn(|axis|{
            let lo=points.iter().map(|p|p[axis]).fold(f64::INFINITY,f64::min);
            let hi=points.iter().map(|p|p[axis]).fold(f64::NEG_INFINITY,f64::max);
            Interval::enclosing(lo,hi).add(Interval::enclosing(-error,error))
        });
        if bounds.iter().any(|v|!v.finite()){return Err("E_INTEGRITY: finite actual supplemental triangle envelope".into());}
        result.push((points,error,bounds));
    }
    Ok(result)
}
enum Separation{Strict,Competing,Exhausted}
fn triangle_separation(a:&Value,z:&Value,gap:f64,triangles:&mut usize,maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Separation>{
    b.with_live_scope(|b|{
        let first=measured_triangles(a,b,c)?;
        let second=measured_triangles(z,b,c)?;
        for &(one,ra,ab) in &first{for &(two,rz,zb) in &second{
            b.charge(24,c)?;
            if *triangles==maximum{return Ok(Separation::Exhausted);}
            *triangles+=1;
            if separated_axis(ab,zb,gap){continue;}
            // Barycentric deformation can move any point at most the
            // maximum enrolled vertex uncertainty. Testing against the
            // outward sum proves disjoint whole patches without aligning
            // views, identifying a seam, or welding conflicting geometry.
            let enlarged=Interval::exact(ra).add(Interval::exact(gap));
            if !enlarged.finite(){return Ok(Separation::Competing);}
            if exact_triangle_envelopes(one,two,[enlarged.hi,rz],None,None,b,c)?.thickness!=Ordering::Greater{
                return Ok(Separation::Competing);
            }
        }}
        Ok(Separation::Strict)
    })
}
type MetricPosition=[u64;3];
type MetricTriangle=[MetricPosition;3];
struct ExactPatch<'a>{
    root:&'a str,media:&'a str,frame:&'a str,region:usize,region_seed:usize,
    positions:Vec<MetricPosition>,oriented:Vec<MetricTriangle>,face_ids:BTreeMap<MetricTriangle,usize>,
}
fn canonical_triangle(v:MetricTriangle)->MetricTriangle{
    let i=if v[0]<=v[1]&&v[0]<=v[2]{0}else if v[1]<=v[2]{1}else{2};
    [v[i],v[(i+1)%3],v[(i+2)%3]]
}
fn exact_patch<'a>(patch:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<Option<ExactPatch<'a>>>{
    let (Some(root),Some(media),Some(frame),Some(region_seed))=(patch["sourceFitPair"].as_str(),patch["sourceFitBareSha256"].as_str(),
        patch["geometry"]["frame"].as_str(),patch["priorEquippedRegionSeedFace"].as_u64().and_then(|v|usize::try_from(v).ok()))else{return Ok(None);};
    let region=patch.get("priorEquippedRegionKey").map(count).transpose()?.unwrap_or(region_seed);
    if let Some(subregion)=patch.get("priorEquippedMeasuredSubregion"){
        if count(&subregion["actualSeedSourceFace"])?!=region_seed||
            count(&subregion["reconstructionLocalRegionKey"])?!=region{return Ok(None);}
    }else if region!=region_seed{return Ok(None);}
    if root.is_empty()||frame.is_empty()||super::super::digest_pin(&patch["sourceFitBareSha256"]).is_err()
        ||patch["geometry"]["units"]!="m"||patch["geometry"]["closed"]!=false{return Ok(None);}
    let (Some(vertices),Some(triangles),Some(evidence))=(patch["geometry"]["vertices"].as_array(),
        patch["geometry"]["triangles"].as_array(),patch["actualFaceEvidence"].as_array())else{return Ok(None);};
    if vertices.is_empty()||triangles.is_empty()||triangles.len()!=evidence.len(){return Ok(None);}
    let space=u64::try_from(vertices.len())?.checked_mul(192)
        .and_then(|v|v.checked_add(u64::try_from(triangles.len()).ok()?.checked_mul(384)?))
        .ok_or("E_LIMIT: exact measured counterpart oriented incidence correspondence")?;
    b.reserve(space)?;
    let mut positions=Vec::new();let mut unique=BTreeSet::new();
    for row in vertices{
        b.charge(96,c)?;
        let p=super::super::tuple::<3>(row)?.map(|v|if v==0.{0}else{v.to_bits()});
        if !unique.insert(p){return Ok(None);}
        positions.push(p);
    }
    let mut face_ids=BTreeMap::new();let mut oriented=Vec::new();let mut used=BTreeSet::new();
    for (i,(face,proof)) in triangles.iter().zip(evidence).enumerate(){
        b.charge(128,c)?;
        if proof["independentHeldoutPairs"].as_u64().unwrap_or(0)==0||proof["fitRayComparisons"].as_u64().unwrap_or(0)==0{return Ok(None);}
        let Some(ids)=face.as_array().filter(|v|v.len()==3)else{return Ok(None);};
        let ids=[count(&ids[0])?,count(&ids[1])?,count(&ids[2])?];
        if ids.iter().any(|&v|v>=positions.len())||ids[0]==ids[1]||ids[1]==ids[2]||ids[0]==ids[2]{return Ok(None);}
        used.extend(ids);
        let tri=ids.map(|j|positions[j]);
        if face_ids.insert(canonical_triangle(tri),i).is_some(){return Ok(None);}
        oriented.push(tri);
    }
    if used.len()!=vertices.len(){return Ok(None);}
    Ok(Some(ExactPatch{root,media,frame,region,region_seed,positions,oriented,face_ids}))
}
fn exact_patch_key(proof:&ExactPatch<'_>,b:&mut Budget,c:&AtomicBool)->Result<String>{
    use sha2::{Digest,Sha256};
    let mut hash=Sha256::new();
    hash.update(b"ASTERION/K01/exact-oriented-bare-first-hit-patch/v1\0");
    hash.update(u64::try_from(proof.frame.len())?.to_le_bytes());hash.update(proof.frame.as_bytes());
    hash.update(u64::try_from(proof.region)?.to_le_bytes());
    for face in proof.face_ids.keys(){
        b.charge(128,c)?;
        for p in face.iter().flatten(){hash.update(p.to_le_bytes());}
    }
    Ok(format!("{:x}",hash.finalize()))
}
fn exact_support_correspondence(one:&ExactPatch<'_>,representative:&ExactPatch<'_>,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    if one.region!=representative.region||one.region_seed!=representative.region_seed||one.frame!=representative.frame||one.positions.len()!=representative.positions.len()
        ||one.face_ids.len()!=representative.face_ids.len(){return Ok(None);}
    b.reserve(u64::try_from(one.positions.len())?.checked_mul(192)
        .and_then(|v|v.checked_add(u64::try_from(one.oriented.len()).ok()?.checked_mul(192)?))
        .ok_or("E_LIMIT: exact correspondence between eligible bare-body support meshes")?)?;
    let rep_index=representative.positions.iter().enumerate().map(|(i,&point)|(point,i)).collect::<BTreeMap<_,_>>();
    let mut vertices=Vec::new();let mut faces=Vec::new();
    for point in &one.positions{
        b.charge(48,c)?;
        let Some(&j)=rep_index.get(point)else{return Ok(None);};
        vertices.push(j);
    }
    for &face in &one.oriented{
        b.charge(64,c)?;
        let Some(&j)=representative.face_ids.get(&canonical_triangle(face))else{return Ok(None);};
        let target=representative.oriented[j];
        let Some(rotation)=target.iter().position(|v|*v==face[0])else{return Ok(None);};
        if face!=[target[rotation],target[(rotation+1)%3],target[(rotation+2)%3]]{return Ok(None);}
        faces.push(json!({"representativeFace":j,"representativeCornerRotation":rotation}));
    }
    Ok(Some(json!({"sourceVertexToRepresentativeVertex":vertices,"sourceFaceToRepresentativeFace":faces})))
}

#[cfg(test)]
fn select_disjoint(primary:&Value,alternate:&[Value],maximum:usize,maximum_triangles:usize,gap:f64,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    select_disjoint_observed(primary,alternate,maximum,maximum_triangles,gap,None,b,c)
}
#[cfg(test)]
fn select_disjoint_observed(primary:&Value,alternate:&[Value],maximum:usize,maximum_triangles:usize,gap:f64,
    cross:Option<&near_support::Context<'_,'_>>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    select_supplement(primary,alternate,maximum,maximum_triangles,gap,cross,false,0,0.,b,c)
}
fn select_supplement(primary:&Value,alternate:&[Value],maximum:usize,maximum_triangles:usize,gap:f64,
    cross:Option<&near_support::Context<'_,'_>>,exact_partial_support:bool,exact_planar_overlay_steps:usize,exact_planar_projection_tolerance:f64,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let mut candidates=Vec::new();
        let mut envelope=Vec::new();
        for patch in primary.as_array().ok_or("E_INTEGRITY: primary exact bare-body patches")?{
            b.reserve(128)?;envelope.push((patch,measured_bounds(patch,b,c)?));
        }
        let fixed=envelope.len();
        for (i,chart) in alternate.iter().enumerate(){
            let patches=chart["patches"].as_array().ok_or("E_INTEGRITY: alternate measured fit chart patches")?;
            for (p,patch) in patches.iter().enumerate(){
                b.reserve(256)?;
                candidates.push((i,p));
                envelope.push((patch,measured_bounds(patch,b,c)?));
            }
        }
        let locator=|i:usize|{
            let p=envelope[i].0;
            if i<fixed{json!({"primaryPatch":i,"sourceFitPair":p["sourceFitPair"],"sourceFitBareSha256":p["sourceFitBareSha256"]})}
            else{
                let (chart,patch)=candidates[i-fixed];
                json!({"chart":chart,"patch":patch,"sourceFitPair":alternate[chart]["sourceFitPair"],
                    "sourceFitBareSha256":alternate[chart]["sourceFitBareSha256"]})
            }
        };
        // Full geometry equality is confirmed by exact incidence maps,
        // never merely by this digest used for candidate grouping.
        let mut keys=BTreeMap::<String,Vec<usize>>::new();
        let mut proofs=Vec::new();
        let mut representative=Vec::new();
        for (i,&(patch,_)) in envelope.iter().enumerate(){
            b.charge(32,c)?;b.reserve(384)?;
            let proof=exact_patch(patch,b,c)?;
            if let Some(proof)=&proof{keys.entry(exact_patch_key(proof,b,c)?).or_default().push(i);}
            proofs.push(proof);representative.push(i);
        }
        let mut exact_reconciliations=Vec::new();
        let mut aliases=BTreeMap::<usize,Vec<usize>>::new();
        let mut exact_pair_checks=0usize;
        for (key,indices) in keys{
            b.charge(u64::try_from(indices.len())?.checked_mul(16).ok_or("E_LIMIT: qualified counterpart duplicate groups")?,c)?;
            if indices.len()<2{continue;}
            if indices.iter().filter(|&&i|i<fixed).count()>1||indices.len()-1>maximum-exact_pair_checks{continue;}
            b.reserve(u64::try_from(indices.len())?.checked_mul(192).ok_or("E_LIMIT: actual independent exact alias roster")?)?;
            let mut work=BTreeSet::new();let mut originals=BTreeSet::new();
            let supports=indices.iter().map(|&i|proofs[i].as_ref().ok_or("E_INTEGRITY: exact measured counterpart topology index"))
                .collect::<std::result::Result<Vec<_>,_>>()?;
            if !supports.iter().all(|v|work.insert(v.root)&&originals.insert(v.media)){continue;}
            let selected=indices[0];
            let mut mappings=Vec::new();let mut complete=true;
            for k in 1..indices.len(){
                b.charge(64,c)?;
                exact_pair_checks+=1;
                let Some(mapping)=exact_support_correspondence(supports[k],supports[0],b,c)?else{complete=false;break;};
                b.reserve(1024)?;
                mappings.push(json!({"source":locator(indices[k]),"actualCorrespondence":mapping}));
            }
            if complete{
                for &i in &indices[1..]{representative[i]=selected;}
                aliases.insert(selected,indices);
                exact_reconciliations.push(json!({"scope":"same-complete-oriented-regional-native-support",
                    "geometricIncidenceDigest":key,"representative":locator(selected),
                    "independentlyHeldoutVerifiedAliases":mappings,"allFittingAndHeldoutOriginalObservationsRetained":true,
                    "geometryAveragedOrWelded":false,"actualMetricPositionsChanged":false}));
            }
        }
        let mut planar_pair_checks=exact_pair_checks;let mut planar_triangle_checks=0usize;
        if exact_partial_support{
            let extent=|proof:&ExactPatch<'_>,b:&mut Budget|->Result<[[f64;2];3]>{
                let mut extent=[[f64::INFINITY,f64::NEG_INFINITY];3];
                for p in &proof.positions{
                    b.charge(16,c)?;
                    for k in 0..3{let value=f64::from_bits(p[k]);extent[k][0]=extent[k][0].min(value);extent[k][1]=extent[k][1].max(value);}
                }
                Ok(extent)
            };
            'planar:for a in 0..fixed{
                if representative[a]!=a||aliases.contains_key(&a){continue;}
                let Some(first)=&proofs[a]else{continue;};
                let same_extent=extent(first,b)?;
                let mut members=vec![a];let mut reconciled=Vec::new();
                let mut originals=BTreeSet::from([first.media]);let mut fit_roots=BTreeSet::from([first.root]);
                let mut bounded=true;
                for z in fixed..envelope.len(){
                    b.charge(24,c)?;
                    if planar_pair_checks==maximum||planar_triangle_checks==maximum_triangles{bounded=false;break;}
                    planar_pair_checks+=1;
                    if representative[z]!=z||aliases.contains_key(&z){continue;}
                    let Some(second)=&proofs[z]else{continue;};
                    if first.frame!=second.frame||first.region!=second.region||first.region_seed!=second.region_seed||originals.contains(second.media)||fit_roots.contains(second.root)||
                        extent(second,b)?!=same_extent{continue;}
                    let needed=first.oriented.len().checked_mul(first.oriented.len().saturating_sub(1))
                        .and_then(|v|v.checked_add(second.oriented.len().checked_mul(second.oriented.len().saturating_sub(1))?))
                        .ok_or("E_LIMIT: exact planar-domain pair admission")?;
                    let given=(maximum_triangles-planar_triangle_checks).min(needed.max(2));
                    if given<2{bounded=false;break;}
                    let proof=partial_support::same_planar_domain(first,second,given,b,c)?;
                    let spent=proof.as_ref().and_then(|v|v["independentOriginalSurfacePairTests"].as_u64())
                        .and_then(|v|usize::try_from(v).ok()).unwrap_or(given);
                    planar_triangle_checks=planar_triangle_checks.checked_add(spent).filter(|v|*v<=maximum_triangles)
                        .ok_or("E_LIMIT: aggregate measured coplanar proof pair count")?;
                    if let Some(proof)=proof{
                        b.reserve(1024)?;
                        originals.insert(second.media);fit_roots.insert(second.root);members.push(z);
                        reconciled.push(json!({"source":locator(z),"actualCorrespondence":proof}));
                    }
                }
                if planar_pair_checks==maximum||planar_triangle_checks==maximum_triangles&&!bounded{break 'planar;}
                if !bounded||members.len()==1{continue;}
                for &source in &members[1..]{representative[source]=a;}
                aliases.insert(a,members);
                exact_reconciliations.push(json!({"scope":"exact-same-oriented-planar-domain-different-native-tessellation",
                    "representative":locator(a),"independentlyHeldoutVerifiedAliases":reconciled,
                    "allFittingAndHeldoutOriginalObservationsRetained":true,"geometryAveragedOrWelded":false,"actualMetricPositionsChanged":false}));
            }
        }
        let mut near_reconciliations=Vec::new();let mut near_patch_checks=0usize;let mut near_vertex_checks=0usize;
        let mut near_exhausted=false;
        if let Some(context)=cross{
            let mut candidates_near=BTreeMap::new();
            let mut matched=BTreeMap::<usize,Vec<usize>>::new();
            'near_groups:for a in 0..envelope.len(){
                b.charge(16,c)?;
                if representative[a]!=a||aliases.contains_key(&a){continue;}
                let Some(proof)=&proofs[a]else{continue;};
                for z in a.saturating_add(1).max(fixed)..envelope.len(){
                    b.charge(24,c)?;
                    if near_patch_checks==context.limits.patch_pairs{near_exhausted=true;break 'near_groups;}
                    near_patch_checks+=1;
                    if representative[z]!=z||aliases.contains_key(&z)||separated_axis(envelope[a].1,envelope[z].1,gap){continue;}
                    let Some(other)=&proofs[z]else{continue;};
                    match near_support::compare(proof,envelope[a].0,other,envelope[z].0,context,&mut near_vertex_checks,b,c)?{
                        near_support::Proof::Unsupported=>{},
                        near_support::Proof::Exhausted=>{near_exhausted=true;break 'near_groups;},
                        near_support::Proof::Verified(proof)=>{
                            b.reserve(1024)?;
                            matched.entry(a).or_default().push(z);matched.entry(z).or_default().push(a);
                            candidates_near.insert((a,z),proof);
                        }
                    }
                }
            }
            if !near_exhausted{
                let mut seen=BTreeSet::new();
                for &start in matched.keys(){
                    b.charge(16,c)?;
                    if seen.contains(&start){continue;}
                    let mut todo=vec![start];let mut members=Vec::new();
                    while let Some(at)=todo.pop(){
                        b.charge(24,c)?;
                        if !seen.insert(at){continue;}
                        b.reserve(192)?;
                        members.push(at);
                        for &neighbor in &matched[&at]{b.charge(8,c)?;if !seen.contains(&neighbor){
                            b.reserve(24)?;todo.push(neighbor);
                        }}
                    }
                    if members.len()<2{continue;}
                    members.sort_unstable();
                    if !near_support::consistent_clique(&members,&candidates_near,b,c)?{continue;}
                    let root=members[0];
                    let mut direct=Vec::new();
                    for &source in &members[1..]{
                        let proof=&candidates_near[&(root,source)];
                        let bytes=crate::native_program::value_bytes(proof,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                        b.reserve(bytes.checked_mul(2).and_then(|v|v.checked_add(2048)).ok_or("E_LIMIT: retained mutually verified near patch evidence")?)?;
                        representative[source]=root;
                        direct.push(json!({"source":locator(source),"evidence":proof}));
                    }
                    let mut pair_checks=Vec::new();
                    for (i,&a) in members[1..].iter().enumerate(){for &z in &members[i+2..]{
                        b.charge(32,c)?;
                        let proof=&candidates_near[&(a,z)];
                        let bytes=crate::native_program::value_bytes(proof,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                        b.reserve(bytes.checked_add(2048).ok_or("E_LIMIT: retained nonrepresentative reciprocal evidence")?)?;
                        pair_checks.push(json!({"representative":locator(a),"source":locator(z),"evidence":proof}));
                    }}
                    near_reconciliations.push(json!({"scope":"nonidentical-complete-oriented-regional-support-reciprocally-observed",
                        "representative":locator(root),"source":direct[0]["source"],"evidence":direct[0]["evidence"],
                        "allVerifiedDirectAliases":direct,"otherIndependentlyCheckedPairs":pair_checks,"pairwiseConsistentMaterialCorrespondence":true,
                        "allFittingAndHeldoutOriginalObservationsRetained":true,"geometryAveragedOrWelded":false,"actualMetricPositionsChanged":false}));
                    aliases.insert(root,members);
                }
            }
        }
        // Close the whole spatially competing component before authorizing
        // any merge. An unverified, aliased, or wrong-region member blocks the
        // whole component; a convenient exact pair cannot hide that conflict.
        let mut partial=Vec::new();
        let mut partial_comparisons=planar_pair_checks;
        let mut triangles=planar_triangle_checks;
        'merges:for a in 0..(if exact_partial_support{fixed}else{0}){
            if aliases.contains_key(&a)||representative[a]!=a{continue;}
            let Some(first)=&proofs[a]else{continue;};
            b.reserve(192)?;
            let mut group=vec![a];let mut members=BTreeSet::from([a]);
            let mut roots=BTreeSet::from([first.root]);let mut originals=BTreeSet::from([first.media]);
            let mut frontier=0usize;
            while frontier<group.len(){
                let current=group[frontier];frontier+=1;
                for (z,&(_,bounds)) in envelope.iter().enumerate(){
                    if members.contains(&z){continue;}
                    if partial_comparisons==maximum{break 'merges;}
                    partial_comparisons+=1;b.charge(24,c)?;
                    if separated_axis(envelope[current].1,bounds,gap){continue;}
                    if z<fixed||representative[z]!=z||aliases.contains_key(&z){continue 'merges;}
                    let Some(other)=&proofs[z]else{continue 'merges;};
                    if first.frame!=other.frame||first.region!=other.region||first.region_seed!=other.region_seed||roots.contains(other.root)||originals.contains(other.media){
                        continue 'merges;
                    }
                    b.reserve(256)?;roots.insert(other.root);originals.insert(other.media);members.insert(z);group.push(z);
                }
            }
            if group.len()<2{continue;}
            let input=group.iter().map(|&at|Ok((proofs[at].as_ref().ok_or("E_INTEGRITY: admitted measured chart proof")?,envelope[at].0)))
                .collect::<Result<Vec<_>>>()?;
            let count=input.iter().try_fold(0usize,|sum,(p,_)|sum.checked_add(p.oriented.len())).ok_or("E_LIMIT: exact partial chart face count")?;
            // A source T-junction requires original edge-pair tests and may
            // increase the number of independently checked output triangles.
            // A bound derived only from source face pairs starves valid
            // subdivisions even when the signed aggregate grant is sufficient.
            let possible=count.checked_mul(count).ok_or("E_LIMIT: exact partial chart support pair allowance")?;
            let edge_pairs=possible.checked_mul(9).ok_or("E_LIMIT: original chart edge pair allowance")?;
            let vertices=count.checked_mul(3).ok_or("E_LIMIT: original chart vertex allowance")?;
            let refined=count.checked_add(vertices.checked_mul(vertices).ok_or("E_LIMIT: subdivided chart face allowance")?)
                .ok_or("E_LIMIT: subdivided chart face allowance")?;
            let bound=possible.saturating_add(edge_pairs.saturating_mul(2))
                .saturating_add(refined.saturating_mul(refined.saturating_sub(1))/2);
            let available=maximum_triangles-triangles;
            // Keep a separately signed fallback overlay allowance when
            // requested; neither route can exceed the aggregate grant.
            let overlay_reserve=(available/2).min(exact_planar_overlay_steps);
            let admitted=(available-overlay_reserve).min(bound.max(1));
            if admitted==0{break;}
            let mut proof=None;
            let mut checked_near_topology=false;
            if input.len()==2&&!near_exhausted{
                if let Some(context)=cross{
                    if near_patch_checks<context.limits.patch_pairs{
                        near_patch_checks+=1;
                        match near_support::partial(input[0].0,input[0].1,input[1].0,input[1].1,context,&mut near_vertex_checks,b,c)?{
                            near_support::Proof::Unsupported=>{},
                            near_support::Proof::Exhausted=>near_exhausted=true,
                            near_support::Proof::Verified(witness)=>{
                                checked_near_topology=true;
                                proof=partial_support::stitch_near(input[0].0,input[1].0,input[0].1,input[1].1,&witness,admitted,b,c)?;
                            }
                        }
                    }
                }
            }
            if !checked_near_topology{
                proof=if input.len()==2{partial_support::stitch(input[0].0,input[1].0,input[0].1,input[1].1,admitted,b,c)?}
                    else{partial_support::stitch_multi(&input,admitted,b,c)?};
            }
            let mut charged=proof.as_ref().and_then(|v|v["actualCombinedProofPairWork"].as_u64())
                .and_then(|n|usize::try_from(n).ok()).unwrap_or(admitted);
            if proof.is_none()&&!checked_near_topology&&input.len()==2&&exact_planar_overlay_steps>0{
                let available=maximum_triangles.saturating_sub(triangles.saturating_add(charged)).min(exact_planar_overlay_steps);
                if available>0{
                    proof=partial_support::stitch_overlay(input[0].0,input[1].0,input[0].1,input[1].1,available,exact_planar_projection_tolerance,b,c)?;
                    let used=proof.as_ref().and_then(|v|v["actualCombinedProofPairWork"].as_u64())
                        .and_then(|that|usize::try_from(that).ok()).unwrap_or(available);
                    charged=charged.checked_add(used).ok_or("E_LIMIT: exact partial source chart aggregate proof steps")?;
                }
            }
            triangles=triangles.checked_add(charged).filter(|n|*n<=maximum_triangles)
                .ok_or("E_LIMIT: exact joined counterpart total proof allowance")?;
            if let Some(proof)=proof{
                b.reserve(u64::try_from(group.len())?.checked_mul(1024).ok_or("E_LIMIT: actual source chart group")?)?;
                let extensions=group[1..].iter().map(|&index|locator(index)).collect::<Vec<_>>();
                for &member in &group[1..]{representative[member]=a;}
                partial.push(json!({"primary":locator(a),"extension":extensions.first(),"extensions":extensions,"evidence":proof}));
            }
        }
        let mut retained=Vec::new();let mut rejected=Vec::new();let mut comparisons=partial_comparisons;
        let exhausted=|comparisons:usize,triangles:usize|json!({"state":"unresolved-incomplete-supplemental-spatial-verification",
            "patches":[],"comparisons":comparisons,"trianglePairsInspected":triangles,"exactSupportReconciliations":exact_reconciliations,
            "crossVerifiedNearSupportReconciliations":near_reconciliations,"crossNearPairEnumerationIncomplete":near_exhausted,
            "partialExactSupportMerges":partial,"partialSharedOriginalFacesCoalesced":!partial.is_empty(),
            "allAlternateChartsRetained":true,"overlappingGeometryMerged":!partial.is_empty()});
        for i in 0..candidates.len(){
            let full=fixed+i;
            if representative[full]!=full{continue;}
            let members=aliases.get(&full).map_or_else(||std::slice::from_ref(&full),Vec::as_slice);
            let mut witness=None;
            'pairs:for &member in members{
                let (candidate,a)=envelope[member];
                for (other,&(geometry,z)) in envelope.iter().enumerate(){
                    if representative[other]==full{continue;}
                    if comparisons==maximum{return Ok(exhausted(comparisons,triangles));}
                    comparisons+=1;b.charge(64,c)?;
                    if separated_axis(a,z,gap){continue;}
                    if maximum_triangles>0{
                        match triangle_separation(candidate,geometry,gap,&mut triangles,maximum_triangles,b,c)?{
                            Separation::Strict=>continue,
                            Separation::Exhausted=>return Ok(exhausted(comparisons,triangles)),
                            Separation::Competing=>{}
                        }
                    }
                    witness=Some(other);break 'pairs;
                }
            }
            b.reserve(1536)?;
            if let Some(other)=witness{
                rejected.push(json!({"candidate":locator(full),"competesWithinUncertaintyWith":locator(other)}));
            }else{retained.push(locator(full));}
        }
        let accepted=retained.len();
        Ok(json!({"state":if accepted>0{"independent-disjoint-supplemental-bare-body-available"}else{"unresolved-no-independently-separated-extra-patches"},
            "patches":retained,"overlappingAlternatives":rejected,"minimumSeparationMetres":gap,"comparisons":comparisons,
            "trianglePairsInspected":triangles,"exactSupportReconciliations":exact_reconciliations,
            "crossVerifiedNearSupportReconciliations":near_reconciliations,"crossNearPairEnumerationIncomplete":near_exhausted,
            "crossNearPatchPairsInspected":near_patch_checks,"crossNearVertexPairsInspected":near_vertex_checks,
            "partialExactSupportMerges":partial,"partialSharedOriginalFacesCoalesced":!partial.is_empty(),
            "allAlternateChartsRetained":true,"overlappingGeometryMerged":!partial.is_empty()}))
    }).and_then(|result|{
        let bytes=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(bytes)?;Ok(result)
    })
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn metric_edge_admission_does_not_confuse_l1_uncertainty_with_edge_length(){
        let point=|xyz,uncertainty|Backprojected{xyz,uncertainty,pixel:0,depth:[1.,1.]};
        assert!(native_edge_with_uncertainty(point([0.,0.,1.],0.001),point([0.25,0.25,1.],0.001),0.5));
        assert!(!native_edge_with_uncertainty(point([0.,0.,1.],0.001),point([0.5,0.,1.],0.001),0.5));
        assert!(!native_edge_with_uncertainty(point([0.,0.,1.],0.),point([0.4,0.4,1.],0.),0.5));
    }
    #[test]
    fn ordinary_cohort_fusion_keeps_two_separately_observed_regional_charts(){
        let sheet=|x:f64,z:f64,region:usize,root:&str,sha:&str|json!({
            "geometry":{"vertices":[[x,0.2,z],[x+0.8,0.2,z],[x+0.8,1.,z],[x,1.,z]],
                "triangles":[[0,2,1],[0,3,2]],"units":"m","frame":"body","closed":false},
            "sourceFitPair":root,"sourceFitBareSha256":sha.repeat(64),"priorEquippedRegionSeedFace":region,
            "actualSourceVertexRays":vec![json!({"worldCoordinateL1UncertaintyMetres":0.00005});4],
            "actualFaceEvidence":vec![json!({"fitRayComparisons":24,"independentHeldoutPairs":1});2]});
        let primary=json!([sheet(0.2,1.,0,"fit-a","a"),sheet(1.65,1.,1,"fit-a","a")]);
        let alternate=[json!({"sourceFitPair":"fit-z","sourceFitBareSha256":"b".repeat(64),
            "patches":[sheet(0.55,1.0003,0,"fit-z","b"),sheet(2.,1.0003,1,"fit-z","b")]})];
        let ids=[("fit-a","a"),("fit-z","b"),("check","c")];
        let records=ids.map(|(root,hash)|json!({"bare":{"nativeDepth":{"sha256":hash.repeat(64),"sourceRoot":root}}}));
        let pairs=std::array::from_fn::<_,3,_>(|i|Pair{root:ids[i].0,record:&records[i],width:144,height:80,
            matrix:[[40.,0.,0.,0.],[0.,40.,0.,0.],[0.,0.,1.,0.]],radius:1e-6,heldout:i==2});
        let clouds=std::array::from_fn::<_,3,_>(|view|{
            let z=[1.,1.0003,1.00015][view];
            (0..11520).map(|p|(p,BareRay{source_face:usize::from(p%144>=60),source_subcell:None,
                bare:[z-0.00001,z+0.00001]})).collect::<BareRays>()
        });
        let s=Settings{primary:"fit-a".into(),alternates:vec!["fit-z".into()],near_support:None,exact_partial_support:false,
            exact_planar_overlay_steps:0,exact_planar_projection_tolerance:0.,supplemental_checks:256,supplemental_triangles:2048,
            supplemental_gap:0.0001,stride:8,max_rays:11520,max_vertices:2048,max_faces:2048,max_pairs:16384,
            min_fit_pixels:2,min_check_pixels:2,min_check_pairs:1,max_span:0.02,max_edge:1.,
            max_vertex_error:0.01,max_disagreement:0.002};
        let limits=surface_fusion::Limits::read(&json!({"schema":"asterion.character-depth-surface-fusion/1",
            "gridSpacingMetres":0.1,"maximumOverlapThicknessMetres":0.001,"maximumGridNodes":512})).unwrap().unwrap();
        let mapping=RegionMap{whole:vec![Some(0),Some(1)],partial:BTreeMap::new(),partial_groups:BTreeMap::new()};
        let mut b=Budget::new(1<<33,1<<30);let c=AtomicBool::new(false);
        let unresolved=select_supplement(&primary,&alternate,256,2048,0.0001,None,false,0,0.,&mut b,&c).unwrap();
        assert_eq!(unresolved["patches"].as_array().unwrap().len(),2);
        let actual=fuse_competing_charts(&primary,&alternate,&unresolved,&pairs,&clouds,&mapping,&s,&limits,
            0.001,8,&json!("body"),&mut b,&c).unwrap();
        assert_eq!(actual.iter().map(|(primary,_)|*primary).collect::<Vec<_>>(),vec![0,1]);
        for (i,patch) in actual{
            let proof=&patch["checkedSurfaceFusion"];
            assert_eq!(proof["originalFitLocators"],json!([{"primaryPatch":i},{"alternateChart":0,"alternatePatch":i}]));
            assert_eq!(proof["coobservedFitBankConnected"],true);
            assert_eq!(proof["unobservedFilled"],false);
        }
    }

    #[test]
    fn original_foreground_occludes_and_foreign_observed_free_space_can_disprove_a_face(){
        let record=json!({"bare":{"nativeDepth":{"sha256":"c".repeat(64),"sourceRoot":"held"}}});
        let pair=Pair{record:&record,root:"held",width:8,height:8,
            matrix:[[8.,0.,0.,0.],[0.,8.,0.,0.],[0.,0.,1.,0.]],radius:1e-6,heldout:true};
        let mapping=RegionMap{whole:vec![Some(0),Some(1)],partial:BTreeMap::new(),partial_groups:BTreeMap::new()};
        let settings=Settings{primary:"fit".into(),alternates:vec![],near_support:None,exact_partial_support:false,
            exact_planar_overlay_steps:0,exact_planar_projection_tolerance:0.,supplemental_checks:0,supplemental_triangles:0,
            supplemental_gap:0.,stride:6,max_rays:128,max_vertices:128,max_faces:128,max_pairs:128,
            min_fit_pixels:1,min_check_pixels:1,min_check_pairs:1,max_span:0.02,max_edge:1.,
            max_vertex_error:0.01,max_disagreement:0.002};
        let triangles=[[0,2,1]];
        let mesh=Mesh{vertices:[[0.,0.,1.],[0.75,0.,1.],[0.,0.75,1.]].into_iter().enumerate().map(|(pixel,xyz)|
            Backprojected{xyz,uncertainty:0.,pixel,depth:[1.,1.]}).collect(),
            faces:vec![Face{vertices:triangles[0],region:0,complete_fit_cell_depth_bound:0.,complete_fit_rays:0}]};
        let original=|d:f64|BTreeMap::from([(9,BareRay{source_face:1,source_subcell:None,bare:[d-0.00001,d+0.00001]})]);
        let mut b=Budget::new(1<<28,1<<26);let c=AtomicBool::new(false);
        let mut counts=[FitCheck::default()];
        let blocked=observe(&mesh,&triangles,&pair,&original(0.97),&mapping,&mut counts,&settings,
            0.001,8,false,&mut b,&c).unwrap();
        assert_eq!(blocked["originalForegroundOccludedRays"],1);
        assert!(!counts[0].contradicted&&counts[0].heldout_pairs==0);
        let impossible=observe(&mesh,&triangles,&pair,&original(1.03),&mapping,&mut counts,&settings,
            0.001,8,false,&mut b,&c).unwrap();
        assert_eq!(impossible["incompatibleObservedFreeSpaceFromOtherRegions"],1);
        assert!(counts[0].contradicted&&counts[0].heldout_pairs==0);
    }

    #[test]
    fn actual_partial_original_chart_keeps_only_the_supported_diagonal_and_requires_heldout_pixels(){
        // Omit the northwest return: only the triangle on the other side
        // of the opposite diagonal is actually covered by this fit source.
        let row=|sha:&str|json!({"bare":{"nativeDepth":{"sha256":sha.repeat(64),"sourceRoot":sha}}});
        let originals=[row("a"),row("b")];
        let camera=[[40.,0.,0.,0.],[0.,40.,0.,0.],[0.,0.,1.,0.]];
        let pairs=[
            Pair{record:&originals[0],root:"fit",width:9,height:9,matrix:camera,radius:1e-5,heldout:false},
            Pair{record:&originals[1],root:"heldout",width:9,height:9,matrix:camera,radius:1e-5,heldout:true}];
        let mapping=RegionMap{whole:vec![Some(1),Some(2)],partial:BTreeMap::new(),partial_groups:BTreeMap::new()};
        let settings=Settings{primary:"fit".into(),alternates:vec![],near_support:None,exact_partial_support:false,
            exact_planar_overlay_steps:0,exact_planar_projection_tolerance:0.,supplemental_checks:0,supplemental_triangles:0,
            supplemental_gap:0.,stride:8,max_rays:128,max_vertices:128,max_faces:128,max_pairs:128,
            min_fit_pixels:2,min_check_pixels:2,min_check_pairs:1,max_span:0.02,max_edge:1.,
            max_vertex_error:0.01,max_disagreement:0.002};
        let samples=|depth:[f64;2]| (1..81).map(|p|(p,BareRay{source_face:0,source_subcell:None,bare:depth})).collect::<BareRays>();
        let fit=samples([0.99999,1.00001]);let check=samples([0.99999,1.00001]);
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<26);
        let mesh=candidates(&settings,&pairs[0],&fit,&mapping,&mut b,&c).unwrap();
        assert_eq!(mesh.faces.len(),1);
        assert_eq!(mesh.vertices.iter().map(|v|v.pixel).collect::<BTreeSet<_>>(),BTreeSet::from([8,72,80]));
        let result=construct_chart(&settings,&pairs,&[fit,check],0,&mapping,0.001,8,&json!("body"),&mut b,&c).unwrap();
        assert_eq!(result["patches"].as_array().unwrap().len(),1);
        assert_eq!(result["patches"][0]["actualFaceEvidence"][0]["independentHeldoutPairs"],1);
        assert_eq!(result["filledUnknownRegions"],false);

        let bad=construct_chart(&settings,&pairs,&[samples([0.99999,1.00001]),samples([1.01999,1.02001])],
            0,&mapping,0.001,8,&json!("body"),&mut b,&c).unwrap();
        assert_eq!(bad["actualCandidateFaces"],1);
        assert_eq!(bad["patches"],json!([]));

        let mut mixed=samples([0.99999,1.00001]);
        // A distinct identified region inside the proposed face does not
        // become a generic continuity observation, even with equal depth.
        mixed.get_mut(&60).unwrap().source_face=1;
        let disputed=candidates(&settings,&pairs[0],&mixed,&mapping,&mut b,&c).unwrap();
        assert!(disputed.faces.is_empty());
    }
    fn patch(x:f64)->Value{
        json!({"geometry":{"vertices":[[x,0.,1.],[x+0.5,0.,1.],[x,1.,1.]]},
            "actualSourceVertexRays":[{"worldCoordinateL1UncertaintyMetres":0.001},
                {"worldCoordinateL1UncertaintyMetres":0.001},{"worldCoordinateL1UncertaintyMetres":0.001}]})
    }
    fn verified_patch(x:f64,region:usize,fit:&str,media:char,renumber:bool)->Value{
        let p=[[x,0.,1.],[x+0.5,0.,1.],[x,1.,1.]];
        let (points,triangle)=if renumber{([p[1],p[2],p[0]],[1,2,0])}else{(p,[0,1,2])};
        let mut value=patch(x);
        value["geometry"]=json!({"vertices":points,"triangles":[triangle],"frame":"body","units":"m","closed":false});
        value["priorEquippedRegionSeedFace"]=json!(region);
        value["sourceFitPair"]=json!(fit);
        value["sourceFitBareSha256"]=json!(media.to_string().repeat(64));
        value["actualFaceEvidence"]=json!([{"fitRayComparisons":8,"independentHeldoutPairs":1}]);
        value
    }
    #[test]
    fn exact_planar_overlay_coalesces_crossing_original_tessellations_and_rebinds_body_incidence(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<31);
        let square=|x,second,fit,media|{
            let mut chart=verified_patch(x,2,fit,media,false);
            chart["geometry"]["vertices"]=json!([[x,0.,1.],[x+2.,0.,1.],[x+2.,2.,1.],[x,2.,1.]]);
            chart["geometry"]["triangles"]=if second{json!([[0,1,3],[1,2,3]])}else{json!([[0,1,2],[0,2,3]])};
            chart["actualSourceVertexRays"]=json!(vec![json!({"worldCoordinateL1UncertaintyMetres":0.001});4]);
            chart["actualFaceEvidence"]=json!([{"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":7},
                {"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":8}]);
            chart
        };
        let first=square(0.,false,"primary",'a');let second=square(1.,true,"alternate",'b');
        let primary=json!([first]);let alternates=[json!({"sourceFitPair":"alternate","sourceFitBareSha256":"b".repeat(64),"patches":[second]})];
        let support=select_supplement(&primary,&alternates,128,4096,0.001,None,true,4000,0.,&mut b,&c).unwrap();
        let proof=&support["partialExactSupportMerges"][0]["evidence"];
        assert_eq!(proof["commonRefinement"],"exact-dyadic-planar-common-refinement");
        assert!(proof["geometry"]["vertices"].as_array().unwrap().iter().any(|v|*v==json!([1.5,1.5,1.])));
        assert!(proof["actualUniqueExtensionFaces"].as_u64().unwrap()>0);
        let observed=json!({"state":"independently-supported-editable-open-bare-body-counterpart","patches":primary,
            "alternateFitCharts":alternates,"multiViewSupplement":support});
        let policy=json!({"schema":"asterion.character-independent-body-composition-policy/1","maximumSourceParts":8,
            "maximumSourceVertices":128,"maximumSourceFaces":128,"maximumOutputParts":8,
            "maximumCrossIntersectionPairs":8192,"maximumConflictPairs":32});
        let bind=|value:&Value,b:&mut Budget|super::super::independent_body::compose(&json!([]),value,
            &json!({"frame":"body"}),&json!({"characterForm":"observed"}),&policy,b,&c);
        let actual=bind(&observed,&mut b).unwrap();
        assert_eq!(actual["nativeBody"]["components"][0]["triangles"].as_array().unwrap().len(),
            proof["geometry"]["triangles"].as_array().unwrap().len());
        assert!(actual["partSourceEvidence"][0]["actualPartialChartOriginalFaces"].as_array().unwrap()
            .iter().any(|row|row.as_array().is_some_and(|origins|origins.len()==2)));
        let mut forged=observed;
        forged["multiViewSupplement"]["partialExactSupportMerges"][0]["evidence"]["actualIndependentFaceSources"][0][0]["actualFaceEvidence"]["sourceCandidateFace"]=json!(99);
        assert!(bind(&forged,&mut b).is_err());
        let first=square(0.,false,"primary",'a');let mut folded=square(1.,true,"alternate",'b');
        folded["geometry"]["vertices"].as_array_mut().unwrap().push(json!([3.,0.,2.]));
        folded["geometry"]["triangles"].as_array_mut().unwrap().push(json!([1,0,4]));
        folded["actualSourceVertexRays"].as_array_mut().unwrap().push(json!({"worldCoordinateL1UncertaintyMetres":0.001}));
        folded["actualFaceEvidence"].as_array_mut().unwrap().push(json!({"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":9}));
        let x=exact_patch(&first,&mut b,&c).unwrap().unwrap();let z=exact_patch(&folded,&mut b,&c).unwrap().unwrap();
        let folded_proof=partial_support::stitch_overlay(&x,&z,&first,&folded,8192,0.,&mut b,&c).unwrap().unwrap();
        assert_eq!(folded_proof["actualSupportingPlanes"],2);
        let observed_fold_children=folded_proof["actualIndependentFaceSources"].as_array().unwrap().iter().filter(|row|
            row.as_array().unwrap().iter().any(|origin|origin["inputChart"]==1&&origin["actualPatchFace"]==2)).count();
        assert_eq!(observed_fold_children,2);
        let first=square(0.,false,"primary",'a');let mut moved=square(1.,true,"alternate",'b');
        for v in moved["geometry"]["vertices"].as_array_mut().unwrap(){v[2]=json!(1.125);}
        let x=exact_patch(&first,&mut b,&c).unwrap().unwrap();let z=exact_patch(&moved,&mut b,&c).unwrap().unwrap();
        assert!(partial_support::stitch_overlay(&x,&z,&first,&moved,1024,0.,&mut b,&c).unwrap().is_none());
    }

    #[test]
    fn nondyadic_chart_crossing_reopens_exact_authority_beneath_bounded_native_projection(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<31);
        let make=|lo:f64,hi:f64,alternate,root,media|{
            let mut chart=verified_patch(lo,2,root,media,false);
            chart["geometry"]["vertices"]=json!([[lo,0.,1.],[hi,0.,1.],[hi,2.,1.],[lo,2.,1.]]);
            chart["geometry"]["triangles"]=if alternate{json!([[0,1,3],[1,2,3]])}else{json!([[0,1,2],[0,2,3]])};
            chart["actualSourceVertexRays"]=json!(vec![json!({"worldCoordinateL1UncertaintyMetres":0.001});4]);
            chart["actualFaceEvidence"]=json!([{"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":7},
                {"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":8}]);
            chart
        };
        let a=make(0.,2.,false,"primary",'a');let z=make(1.,4.,true,"alternate",'b');
        let first=exact_patch(&a,&mut b,&c).unwrap().unwrap();
        let second=exact_patch(&z,&mut b,&c).unwrap().unwrap();
        assert!(partial_support::stitch_overlay(&first,&second,&a,&z,8192,0.,&mut b,&c).unwrap().is_none());
        let proof=partial_support::stitch_overlay(&first,&second,&a,&z,8192,1e-8,&mut b,&c).unwrap().unwrap();
        assert_eq!(proof["commonRefinement"],"exact-rational-planar-common-refinement");
        assert!(proof["rationalRefinement"]["exactVertices"].as_array().unwrap().iter().any(|v|v["denominator"]=="5"));
        let retained=json!({"state":"independently-supported-editable-open-bare-body-counterpart","patches":[a],
            "alternateFitCharts":[{"sourceFitPair":"alternate","sourceFitBareSha256":"b".repeat(64),"patches":[z]}],
            "multiViewSupplement":{"partialExactSupportMerges":[{"primary":{"primaryPatch":0,"sourceFitPair":"primary","sourceFitBareSha256":"a".repeat(64)},
                "extension":{"chart":0,"patch":0,"sourceFitPair":"alternate","sourceFitBareSha256":"b".repeat(64)},
                "extensions":[{"chart":0,"patch":0,"sourceFitPair":"alternate","sourceFitBareSha256":"b".repeat(64)}],"evidence":proof}]}});
        let policy=json!({"schema":"asterion.character-independent-body-composition-policy/1","maximumSourceParts":8,
            "maximumSourceVertices":128,"maximumSourceFaces":128,"maximumOutputParts":8,
            "maximumCrossIntersectionPairs":8192,"maximumConflictPairs":32});
        let authority=json!({"characterForm":"observed","bareCounterpart":{"maximumExactPlanarProjectionErrorMetres":1e-8}});
        let bind=|v:&Value,grant:&Value,b:&mut Budget|super::super::independent_body::compose(&json!([]),v,
            &json!({"frame":"body"}),grant,&policy,b,&c);
        let body=bind(&retained,&authority,&mut b).unwrap();
        assert_eq!(body["bodyContainsIndependentlyRetainedRationalSource"],true);
        assert!(body["nativeBody"]["components"][0]["sourceAuthority"]["rationalRefinement"]["exactVertices"].is_array());
        assert!(bind(&retained,&json!({"characterForm":"observed"}),&mut b).is_err());
        let mut forged=retained;
        forged["multiViewSupplement"]["partialExactSupportMerges"][0]["evidence"]["rationalRefinement"]["exactVertices"][0]=
            json!({"numerators":["1","1","1"],"denominator":"3"});
        assert!(bind(&forged,&authority,&mut b).is_err());
    }

    #[test]
    fn measured_chart_provenance_can_span_six_enrolled_originals_without_truncating_overlap(){
        let triangle=|i:usize|->[[usize;3];3]{
            let x=i/2;
            if i%2==0{[[x,0,1],[x+1,0,1],[x,1,1]]}
            else{[[x+1,0,1],[x+1,1,1],[x,1,1]]}
        };
        let a=|chart:usize|->Value{
            let id=format!("fit-view-{chart}");let hash=(b'a'+chart as u8)as char;
            let mut patch=verified_patch(0.,2,&id,hash,false);
            let mut vertices=Vec::new();let mut lookup=BTreeMap::new();
            let faces=(chart..chart+2).map(|i|triangle(i).map(|p|*lookup.entry(p).or_insert_with(||{
                let id=vertices.len();vertices.push(p);id
            }))).collect::<Vec<_>>();
            patch["geometry"]["vertices"]=json!(vertices);patch["geometry"]["triangles"]=json!(faces);
            patch["actualSourceVertexRays"]=Value::Array(vec![json!({"worldCoordinateL1UncertaintyMetres":0.001});vertices.len()]);
            patch["actualFaceEvidence"]=json!((chart..chart+2).map(|i|json!({"fitRayComparisons":8,
                "independentHeldoutPairs":1,"sourceCandidateFace":i})).collect::<Vec<_>>());
            patch
        };
        let primary=json!([a(0)]);
        let alternate=(1..6).map(|i|{
            let patch=a(i);
            json!({"sourceFitPair":patch["sourceFitPair"],"sourceFitBareSha256":patch["sourceFitBareSha256"],"patches":[patch]})
        }).collect::<Vec<_>>();
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<29);
        let support=select_supplement(&primary,&alternate,256,2048,0.001,None,true,0,0.,&mut b,&c).unwrap();
        let merge=&support["partialExactSupportMerges"][0];
        assert_eq!(merge["evidence"]["originalChartCount"],6);
        assert_eq!(merge["extensions"].as_array().unwrap().len(),5);
        assert_eq!(merge["evidence"]["geometry"]["triangles"].as_array().unwrap().len(),7);
        let observed=json!({"state":"independently-supported-editable-open-bare-body-counterpart","patches":primary,
            "alternateFitCharts":alternate,"multiViewSupplement":support});
        let policy=json!({"schema":"asterion.character-independent-body-composition-policy/1","maximumSourceParts":16,
            "maximumSourceVertices":64,"maximumSourceFaces":64,"maximumOutputParts":16,"maximumCrossIntersectionPairs":128,
            "maximumConflictPairs":16});
        let run=|candidate:&Value,b:&mut Budget|super::super::independent_body::compose(&json!([]),candidate,&json!({"frame":"body"}),
            &json!({"characterForm":"measured-component"}),&policy,b,&c);
        let result=run(&observed,&mut b).unwrap();
        assert_eq!(result["nativeBody"]["components"][0]["triangles"].as_array().unwrap().len(),7);
        let mut tampered=observed;
        tampered["multiViewSupplement"]["partialExactSupportMerges"][0]["extensions"].as_array_mut().unwrap().pop();
        assert!(run(&tampered,&mut b).is_err());
    }

    #[test]
    fn complementary_open_originals_can_close_one_outward_measured_component_without_caps(){
        check_complementary_closed_originals(true);
        check_complementary_closed_originals(false);
    }

    fn check_complementary_closed_originals(shared_face:bool){
        let a=verified_patch(0.,2,"fit-a",'a',false);
        let z=verified_patch(0.,2,"fit-z",'b',false);
        let source=|mut row:Value,faces:Vec<[usize;3]>,offset:usize|{
            row["geometry"]["vertices"]=json!([[0.,0.,1.],[1.,0.,1.],[0.,1.,1.],[0.,0.,2.]]);
            row["actualSourceVertexRays"]=Value::Array(vec![json!({"worldCoordinateL1UncertaintyMetres":0.001});4]);
            row["actualFaceEvidence"]=json!((0..faces.len()).map(|n|json!({"fitRayComparisons":8,
                "independentHeldoutPairs":1,"sourceCandidateFace":offset+n})).collect::<Vec<_>>());
            row["geometry"]["triangles"]=json!(faces);
            row
        };
        let primary=json!([source(a,vec![[0,2,1],[0,1,3]],10)]);
        let mut upper=vec![[1,2,3],[2,0,3]];
        if shared_face{upper.insert(0,[0,2,1]);}
        let alternate=[json!({"sourceFitPair":"fit-z","sourceFitBareSha256":"b".repeat(64),
            "patches":[source(z,upper,20)]})];
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<29);
        let support=select_supplement(&primary,&alternate,64,256,0.001,None,true,0,0.,&mut b,&c).unwrap();
        let evidence=&support["partialExactSupportMerges"][0]["evidence"];
        assert_eq!(evidence["geometry"]["closed"],true);
        assert_eq!(evidence["exactSharedOrientedFaces"],if shared_face{1}else{0});
        assert_eq!(evidence["exactJoinedBoundaryEdges"],if shared_face{0}else{4});
        assert_eq!(evidence["boundaryEdges"],0);
        let observed=json!({"state":"independently-supported-editable-open-bare-body-counterpart","patches":primary,
            "alternateFitCharts":alternate,"multiViewSupplement":support});
        let policy=json!({"schema":"asterion.character-independent-body-composition-policy/1","maximumSourceParts":8,
            "maximumSourceVertices":32,"maximumSourceFaces":32,"maximumOutputParts":8,"maximumCrossIntersectionPairs":128,
            "maximumConflictPairs":16});
        let compose=|candidate:&Value,b:&mut Budget|super::super::independent_body::compose(&json!([]),candidate,
            &json!({"frame":"body"}),&json!({"characterForm":"observed"}),&policy,b,&c);
        let result=compose(&observed,&mut b).unwrap();
        let native=&result["nativeBody"]["components"][0];
        assert_eq!(native["triangles"].as_array().unwrap().len(),4);
        assert_eq!(native["closed"],true);
        assert_eq!(native["sourceAuthority"]["reopenedMeasuredClosure"]["totalGenus"],0);
        assert_eq!(native["sourceAuthority"]["reopenedMeasuredClosure"]["syntheticCaps"],false);
        assert_eq!(result["wholeBodyCoverageCertified"],false);
        if !shared_face{
            let mut falsified=observed.clone();
            falsified["multiViewSupplement"]["partialExactSupportMerges"][0]["evidence"]["exactJoinedBoundaryEdges"]=json!(3);
            assert!(compose(&falsified,&mut b).unwrap_err().to_string().contains("reopened original face catalog"));
        }
        let mut tampered=observed;
        tampered["multiViewSupplement"]["partialExactSupportMerges"][0]["evidence"]["inventedFaces"]=json!(1);
        assert!(compose(&tampered,&mut b).is_err());
    }

    #[test]
    fn exact_originals_can_reuse_a_real_midpoint_at_a_t_junction_without_welding_near_points(){
        let mut a=verified_patch(0.,2,"one",'a',false);
        a["geometry"]["vertices"]=json!([[0.,0.,1.],[1.,0.,1.],[0.,1.,1.]]);
        a["actualFaceEvidence"][0]["sourceCandidateFace"]=json!(7);
        let mut z=verified_patch(0.,2,"two",'b',false);
        z["geometry"]["vertices"]=json!([[1.,0.,1.],[0.5,0.,1.],[0.,0.,1.],[1.,-1.,1.25]]);
        z["geometry"]["triangles"]=json!([[0,1,3],[1,2,3]]);
        z["actualSourceVertexRays"]=json!(vec![json!({"worldCoordinateL1UncertaintyMetres":0.001});4]);
        z["actualFaceEvidence"]=json!([
            {"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":20},
            {"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":21}]);
        let primary=json!([a]);let alternatives=[json!({"sourceFitPair":"two","sourceFitBareSha256":"b".repeat(64),"patches":[z]})];
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<29);
        let run=|alternative:&[Value],b:&mut Budget|select_supplement(&primary,alternative,128,512,0.001,None,true,0,0.,b,&c);
        let support=run(&alternatives,&mut b).unwrap();
        let evidence=&support["partialExactSupportMerges"][0]["evidence"];
        assert_eq!(evidence["exactJoinedBoundaryEdges"],2);
        assert_eq!(evidence["originalBoundaryFacesRetessellated"],1);
        assert_eq!(evidence["inventedFaces"],0);
        let retained=json!({"state":"independently-supported-editable-open-bare-body-counterpart","patches":primary,
            "alternateFitCharts":alternatives,"multiViewSupplement":support});
        let policy=json!({"schema":"asterion.character-independent-body-composition-policy/1","maximumSourceParts":8,
            "maximumSourceVertices":32,"maximumSourceFaces":32,"maximumOutputParts":8,"maximumCrossIntersectionPairs":128,
            "maximumConflictPairs":16});
        let body=super::super::independent_body::compose(&json!([]),&retained,&json!({"frame":"body"}),
            &json!({"characterForm":"observed"}),&policy,&mut b,&c).unwrap();
        assert_eq!(body["nativeBody"]["components"][0]["triangles"].as_array().unwrap().len(),4);
        let mut wrong=alternatives;
        wrong[0]["patches"][0]["geometry"]["vertices"][1][1]=json!(0.0001);
        let rejected=run(&wrong,&mut b).unwrap();
        assert_eq!(rejected["partialExactSupportMerges"],json!([]));
    }

    #[test]
    fn exact_partial_bare_chart_extends_actual_native_body_and_retains_each_original_face(){
        let mut a=verified_patch(0.,2,"primary",'a',false);
        a["actualFaceEvidence"][0]["sourceCandidateFace"]=json!(7);
        let mut extension=verified_patch(0.,2,"alternate",'b',false);
        extension["geometry"]["vertices"].as_array_mut().unwrap().push(json!([0.5,1.0,1.0]));
        extension["actualSourceVertexRays"].as_array_mut().unwrap().push(json!({"worldCoordinateL1UncertaintyMetres":0.001}));
        extension["geometry"]["triangles"]=json!([[0,1,2],[1,3,2]]);
        extension["actualFaceEvidence"]=json!([{"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":9},
            {"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":12}]);
        let primary=json!([a]);let alternate=[json!({"sourceFitPair":"alternate","sourceFitBareSha256":"b".repeat(64),"patches":[extension]})];
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let support=select_supplement(&primary,&alternate,64,32,0.001,None,true,0,0.,&mut b,&c).unwrap();
        let proof=&support["partialExactSupportMerges"][0]["evidence"];
        assert_eq!(proof["actualUniqueExtensionFaces"],1);
        assert_eq!(proof["exactSharedOrientedFaces"],1);
        assert_eq!(proof["actualIndependentFaceSources"][0].as_array().unwrap().len(),2);
        let observed=json!({"state":"independently-supported-editable-open-bare-body-counterpart","patches":primary,
            "alternateFitCharts":alternate,"multiViewSupplement":support});
        let policy=json!({"schema":"asterion.character-independent-body-composition-policy/1","maximumSourceParts":8,
            "maximumSourceVertices":32,"maximumSourceFaces":32,"maximumOutputParts":8,"maximumCrossIntersectionPairs":128,
            "maximumConflictPairs":16});
        let body=super::super::independent_body::compose(&json!([]),&observed,&json!({"frame":"body"}),
            &json!({"characterForm":"observed"}),&policy,&mut b,&c).unwrap();
        assert_eq!(body["nativeBody"]["components"][0]["triangles"].as_array().unwrap().len(),2);
        assert_eq!(body["partSourceEvidence"][0]["actualPartialChartOriginalFaces"][1][0]["sourceFitPair"],"alternate");
        let mut refined=alternate.clone();
        let patch=&mut refined[0]["patches"][0];
        patch["geometry"]["vertices"].as_array_mut().unwrap().push(json!([0.25,0.,1.]));
        patch["actualSourceVertexRays"].as_array_mut().unwrap().push(json!({"worldCoordinateL1UncertaintyMetres":0.001}));
        patch["geometry"]["triangles"]=json!([[0,4,2],[4,1,2],[1,3,2]]);
        patch["actualFaceEvidence"]=json!([{"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":9},
            {"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":10},
            {"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":12}]);
        let complete=select_supplement(&primary,&refined,64,32,0.001,None,true,0,0.,&mut b,&c).unwrap();
        let tessellation=&complete["partialExactSupportMerges"][0]["evidence"];
        assert_eq!(tessellation["independentlyRetessellatedPrimaryFaces"],1);
        assert_eq!(tessellation["exactSharedOrientedFaces"],0);
        let retessellated=json!({"state":"independently-supported-editable-open-bare-body-counterpart","patches":primary,
            "alternateFitCharts":refined,"multiViewSupplement":complete});
        let composed=super::super::independent_body::compose(&json!([]),&retessellated,&json!({"frame":"body"}),
            &json!({"characterForm":"observed"}),&policy,&mut b,&c).unwrap();
        assert_eq!(composed["nativeBody"]["components"][0]["triangles"].as_array().unwrap().len(),3);
        let competitor=[alternate[0].clone(),json!({"sourceFitPair":"third","sourceFitBareSha256":"c".repeat(64),
            "patches":[verified_patch(0.25,2,"third",'c',false)]})];
        let doubtful=select_supplement(&primary,&competitor,64,32,0.001,None,true,0,0.,&mut b,&c).unwrap();
        assert_eq!(doubtful["partialExactSupportMerges"],json!([]));
    }
    #[test]
    fn three_originals_extend_a_connected_chain_of_exact_measured_overlaps(){
        let mut a=verified_patch(0.,2,"primary",'a',false);
        a["actualFaceEvidence"][0]["sourceCandidateFace"]=json!(7);
        let mut b=verified_patch(0.,2,"bridge",'b',false);
        b["geometry"]["vertices"]=json!([[0.,0.,1.],[0.5,0.,1.],[0.,1.,1.],[0.5,1.,1.]]);
        b["geometry"]["triangles"]=json!([[0,1,2],[1,3,2]]);
        b["actualSourceVertexRays"].as_array_mut().unwrap().push(json!({"worldCoordinateL1UncertaintyMetres":0.001}));
        b["actualFaceEvidence"]=json!([{"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":9},
            {"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":12}]);
        let mut z=b.clone();
        z["sourceFitPair"]=json!("third");z["sourceFitBareSha256"]=json!("c".repeat(64));
        z["geometry"]["vertices"]=json!([[0.5,0.,1.],[0.5,1.,1.],[0.,1.,1.],[1.,0.,1.]]);
        z["geometry"]["triangles"]=json!([[0,1,2],[0,3,1]]);
        let primary=json!([a]);let alternates=[json!({"sourceFitPair":"bridge","sourceFitBareSha256":"b".repeat(64),"patches":[b]}),
            json!({"sourceFitPair":"third","sourceFitBareSha256":"c".repeat(64),"patches":[z]})];
        let c=AtomicBool::new(false);let mut budget=Budget::new(1<<25,1<<27);
        let support=select_supplement(&primary,&alternates,128,128,0.001,None,true,0,0.,&mut budget,&c).unwrap();
        let receipt=&support["partialExactSupportMerges"][0];
        assert_eq!(receipt["extensions"].as_array().unwrap().len(),2);
        assert_eq!(receipt["evidence"]["exactSharedOrientedFaces"],2);
        let observed=json!({"state":"independently-supported-editable-open-bare-body-counterpart","patches":primary,
            "alternateFitCharts":alternates,"multiViewSupplement":support});
        let policy=json!({"schema":"asterion.character-independent-body-composition-policy/1","maximumSourceParts":8,
            "maximumSourceVertices":32,"maximumSourceFaces":32,"maximumOutputParts":8,"maximumCrossIntersectionPairs":128,
            "maximumConflictPairs":16});
        let body=super::super::independent_body::compose(&json!([]),&observed,&json!({"frame":"body"}),
            &json!({"characterForm":"observed"}),&policy,&mut budget,&c).unwrap();
        assert_eq!(body["nativeBody"]["components"][0]["triangles"].as_array().unwrap().len(),3);
        assert_eq!(body["partSourceEvidence"][0]["actualPartialChartOriginalFaces"][2][0]["sourceFitPair"],"third");
        let mut forged=observed.clone();
        forged["multiViewSupplement"]["partialExactSupportMerges"][0]["evidence"]["actualIndependentFaceSources"][1][1]["actualPatchFace"]=json!(1);
        assert!(super::super::independent_body::compose(&json!([]),&forged,&json!({"frame":"body"}),
            &json!({"characterForm":"observed"}),&policy,&mut budget,&c).is_err());

        let mut refined=observed.clone();
        let third=&mut refined["alternateFitCharts"][1]["patches"][0];
        third["geometry"]["vertices"].as_array_mut().unwrap().push(json!([0.375,0.5,1.0]));
        third["actualSourceVertexRays"].as_array_mut().unwrap().push(json!({"worldCoordinateL1UncertaintyMetres":0.001}));
        third["geometry"]["triangles"]=json!([[0,1,4],[1,2,4],[2,0,4],[0,3,1]]);
        third["actualFaceEvidence"]=json!([{"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":9},
            {"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":10},
            {"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":11},
            {"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":12}]);
        let rebuilt=select_supplement(&refined["patches"],refined["alternateFitCharts"].as_array().unwrap(),
            128,128,0.001,None,true,0,0.,&mut budget,&c).unwrap();
        assert_eq!(rebuilt["partialExactSupportMerges"][0]["evidence"]["independentlyRetessellatedSourceDomains"],1);
        refined["multiViewSupplement"]=rebuilt;
        let body=super::super::independent_body::compose(&json!([]),&refined,&json!({"frame":"body"}),
            &json!({"characterForm":"observed"}),&policy,&mut budget,&c).unwrap();
        assert_eq!(body["nativeBody"]["components"][0]["triangles"].as_array().unwrap().len(),5);
        assert_eq!(body["partSourceEvidence"][0]["actualPartialChartOriginalFaces"][1][0]["relation"],
            "exact-oriented-partition-of-original");
    }
    #[test]
    fn reciprocal_near_interior_keeps_exact_measured_extension_seam(){
        let mut first=verified_patch(0.,2,"primary",'a',false);
        first["actualFaceEvidence"][0]["sourceCandidateFace"]=json!(7);
        let mut alt=verified_patch(0.,2,"second",'b',false);
        alt["geometry"]["vertices"]=json!([[0.0001,0.,1.],[0.5,0.,1.],[0.,1.,1.],[0.5,1.,1.]]);
        alt["geometry"]["triangles"]=json!([[0,1,2],[1,3,2]]);
        alt["actualSourceVertexRays"].as_array_mut().unwrap().push(json!({"worldCoordinateL1UncertaintyMetres":0.001}));
        alt["actualFaceEvidence"]=json!([{"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":9},
            {"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":12}]);
        let witnesses=json!({"pairs":[{"primaryFace":0,"alternateFace":0,"primaryCornerRotation":0}],
            "maximumAdmittedVertexDifferenceMetres":0.001,"everyMatchedFaceVerifiedInBothOriginals":true,
            "reciprocalOriginalViews":[{"root":"second","sourceBareSha256":"b".repeat(64),"requiredFourFaceSubcells":true},
                {"root":"primary","sourceBareSha256":"a".repeat(64),"requiredFourFaceSubcells":true}]});
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let a=exact_patch(&first,&mut b,&c).unwrap().unwrap();let z=exact_patch(&alt,&mut b,&c).unwrap().unwrap();
        let proof=partial_support::stitch_near(&a,&z,&first,&alt,&witnesses,64,&mut b,&c).unwrap().unwrap();
        let receipt=json!({"primary":{"primaryPatch":0,"sourceFitPair":"primary","sourceFitBareSha256":"a".repeat(64)},
            "extension":{"chart":0,"patch":0,"sourceFitPair":"second","sourceFitBareSha256":"b".repeat(64)},
            "evidence":proof});
        let input=json!({"state":"independently-supported-editable-open-bare-body-counterpart","patches":[first],
            "alternateFitCharts":[{"patches":[alt]}],"multiViewSupplement":{"partialExactSupportMerges":[receipt]}});
        let policy=json!({"schema":"asterion.character-independent-body-composition-policy/1","maximumSourceParts":8,
            "maximumSourceVertices":32,"maximumSourceFaces":32,"maximumOutputParts":8,"maximumCrossIntersectionPairs":128,
            "maximumConflictPairs":16});
        let actual=super::super::independent_body::compose(&json!([]),&input,&json!({"frame":"body"}),
            &json!({"characterForm":"observed"}),&policy,&mut b,&c).unwrap();
        assert_eq!(actual["nativeBody"]["components"][0]["vertices"][0],json!([0.,0.,1.]));
        assert_eq!(actual["partSourceEvidence"][0]["actualPartialChartOriginalFaces"][0][1]["relation"],
            "reciprocal-registered-original-triangle");
        let mut changed=alt.clone();
        changed["geometry"]["vertices"][1][2]=json!(1.0001);
        let changed_patch=exact_patch(&changed,&mut b,&c).unwrap().unwrap();
        assert!(partial_support::stitch_near(&a,&changed_patch,&first,&changed,&witnesses,64,&mut b,&c).unwrap().is_none());
        let mut corrected=witnesses;
        corrected["sourceAlternateVertexToPrimaryVertex"]=json!([0,1,2,null]);
        corrected["seamRebinding"]=json!({"vertices":[{"alternateVertex":1,"primaryVertex":1,
            "originalAlternatePointMeters":[0.5,0.,1.0001],"actualRetainedPrimaryPointMeters":[0.5,0.,1.]}],
            "affectedOriginalFaces":[{"alternateFace":1,"actualOriginalFitComparisons":12,"independentHeldoutPairs":1}],
            "bothIncidentOriginalsReobserved":true,
            "affectedPrimaryFaces":[{"primaryFace":0,"actualOriginalFitComparisons":12,"independentHeldoutPairs":1}],
            "newlyObservedPrimaryOriginalView":{"partition":"fit","root":"primary","sourceBareSha256":"a".repeat(64),
                "requiredFourFaceSubcells":true},
            "newlyObservedOriginalViews":[{"partition":"fit","root":"second","sourceBareSha256":"b".repeat(64),"requiredFourFaceSubcells":true},
                {"partition":"heldout","root":"third","sourceBareSha256":"c".repeat(64),"requiredFourFaceSubcells":true}]});
        let revised=partial_support::stitch_near(&a,&changed_patch,&first,&changed,&corrected,64,&mut b,&c).unwrap().unwrap();
        let mut rebound=input;
        rebound["alternateFitCharts"][0]["patches"][0]=changed;
        rebound["multiViewSupplement"]["partialExactSupportMerges"][0]["evidence"]=revised;
        let checked=super::super::independent_body::compose(&json!([]),&rebound,&json!({"frame":"body"}),
            &json!({"characterForm":"observed"}),&policy,&mut b,&c).unwrap();
        assert_eq!(checked["partSourceEvidence"][0]["actualPartialChartOriginalFaces"][1][0]["relation"],
            "reciprocal-registered-seam-rebound-triangle");
        let mut omitted=rebound.clone();
        omitted["multiViewSupplement"]["partialExactSupportMerges"][0]["evidence"]["reciprocalPartialMatch"]["seamRebinding"]
            ["affectedPrimaryFaces"]=json!([]);
        assert!(super::super::independent_body::compose(&json!([]),&omitted,&json!({"frame":"body"}),
            &json!({"characterForm":"observed"}),&policy,&mut b,&c).is_err());
        let mut replaced=rebound.clone();
        replaced["multiViewSupplement"]["partialExactSupportMerges"][0]["evidence"]["reciprocalPartialMatch"]["seamRebinding"]
            ["newlyObservedPrimaryOriginalView"]["sourceBareSha256"]=json!("b".repeat(64));
        assert!(super::super::independent_body::compose(&json!([]),&replaced,&json!({"frame":"body"}),
            &json!({"characterForm":"observed"}),&policy,&mut b,&c).is_err());
        rebound["multiViewSupplement"]["partialExactSupportMerges"][0]["evidence"]["reciprocalPartialMatch"]["seamRebinding"]
            ["newlyObservedOriginalViews"][1]["sourceBareSha256"]=json!("b".repeat(64));
        assert!(super::super::independent_body::compose(&json!([]),&rebound,&json!({"frame":"body"}),
            &json!({"characterForm":"observed"}),&policy,&mut b,&c).is_err());
    }
    #[test]
    fn crossing_native_diagonals_do_not_duplicate_one_exact_measured_planar_domain(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<25);
        let chart=|first:bool|{
            let mut value=verified_patch(0.,2,if first{"primary"}else{"alternate"},if first{'a'}else{'b'},false);
            value["geometry"]["vertices"]=json!([[0.,0.,1.],[1.,0.,1.],[1.,1.,1.],[0.,1.,1.]]);
            value["geometry"]["triangles"]=if first{json!([[0,1,2],[0,2,3]])}else{json!([[0,1,3],[1,2,3]])};
            value["actualSourceVertexRays"].as_array_mut().unwrap().push(json!({"worldCoordinateL1UncertaintyMetres":0.001}));
            value["actualFaceEvidence"]=json!([{"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":1},
                {"fitRayComparisons":8,"independentHeldoutPairs":1,"sourceCandidateFace":2}]);
            value
        };
        let primary=json!([chart(true)]);
        let mut alternative=[json!({"sourceFitPair":"alternate","sourceFitBareSha256":"b".repeat(64),"patches":[chart(false)]})];
        let solved=select_supplement(&primary,&alternative,64,64,0.001,None,true,0,0.,&mut b,&c).unwrap();
        assert_eq!(solved["exactSupportReconciliations"][0]["scope"],"exact-same-oriented-planar-domain-different-native-tessellation");
        assert_eq!(solved["overlappingAlternatives"],json!([]));
        alternative[0]["patches"][0]["geometry"]["vertices"][3][2]=json!(1.0001);
        let rejected=select_supplement(&primary,&alternative,64,64,0.001,None,true,0,0.,&mut b,&c).unwrap();
        assert_eq!(rejected["exactSupportReconciliations"],json!([]));
    }
    #[test]
    fn exact_renumbering_keeps_one_body_patch_and_retains_independent_geometry_correspondence(){
        let primary=json!([verified_patch(0.,2,"primary", 'a',false)]);
        let alternate=[json!({"sourceFitPair":"alternate","sourceFitBareSha256":"b".repeat(64),
            "patches":[verified_patch(0.,2,"alternate",'b',true)]})];
        let result=select_disjoint(&primary,&alternate,64,0,0.001,&mut Budget::new(1<<24,1<<18),&AtomicBool::new(false)).unwrap();
        assert_eq!(result["patches"],json!([]));
        assert_eq!(result["overlappingAlternatives"],json!([]));
        let group=&result["exactSupportReconciliations"][0];
        assert_eq!(group["representative"]["primaryPatch"],0);
        let alias=&group["independentlyHeldoutVerifiedAliases"][0];
        assert_eq!(alias["source"]["sourceFitPair"],"alternate");
        assert_eq!(alias["actualCorrespondence"]["sourceVertexToRepresentativeVertex"],json!([1,2,0]));
        assert_eq!(alias["actualCorrespondence"]["sourceFaceToRepresentativeFace"][0]["representativeCornerRotation"],2);
        assert_eq!(group["geometryAveragedOrWelded"],false);
    }
    #[test]
    fn complete_exact_alias_groups_use_grants_instead_of_a_five_capture_ceiling(){
        let primary=json!([verified_patch(0.,2,"primary",'a',false)]);
        let alternate=b"bcdef0".iter().copied().map(|salt|{
            let salt=char::from(salt);let identity=format!("fit-{salt}");
            json!({"sourceFitPair":identity,"sourceFitBareSha256":salt.to_string().repeat(64),
                "patches":[verified_patch(0.,2,&identity,salt,false)]})
        }).collect::<Vec<_>>();
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let accepted=select_disjoint(&primary,&alternate,64,0,0.001,&mut b,&c).unwrap();
        assert_eq!(accepted["exactSupportReconciliations"][0]["independentlyHeldoutVerifiedAliases"].as_array().unwrap().len(),6);
        assert_eq!(accepted["comparisons"],6);
        assert_eq!(accepted["patches"],json!([]));
        assert_eq!(accepted["overlappingAlternatives"],json!([]));
        let short=select_disjoint(&primary,&alternate,5,0,0.001,&mut b,&c).unwrap();
        assert_eq!(short["exactSupportReconciliations"],json!([]));
        assert_eq!(short["patches"],json!([]));
    }

    #[test]
    fn exact_duplicate_alternate_fits_contribute_only_one_new_native_patch(){
        let primary=json!([verified_patch(6.,2,"primary", 'a',false)]);
        let alternate=[
            json!({"sourceFitPair":"first","sourceFitBareSha256":"b".repeat(64),"patches":[verified_patch(0.,2,"first",'b',true)]}),
            json!({"sourceFitPair":"second","sourceFitBareSha256":"c".repeat(64),"patches":[verified_patch(0.,2,"second",'c',false)]})];
        let result=select_disjoint(&primary,&alternate,64,0,0.001,&mut Budget::new(1<<24,1<<18),&AtomicBool::new(false)).unwrap();
        assert_eq!(result["patches"].as_array().unwrap().len(),1);
        assert_eq!(result["patches"][0]["chart"],0);
        assert_eq!(result["exactSupportReconciliations"][0]["independentlyHeldoutVerifiedAliases"][0]["source"]["chart"],1);
    }
    #[test]
    fn exact_alias_does_not_discard_its_wider_uncertainty_when_testing_another_source(){
        let primary=json!([verified_patch(0.52,2,"primary", 'a',false)]);
        let mut wider=verified_patch(0.,2,"wide",'c',false);
        for ray in wider["actualSourceVertexRays"].as_array_mut().unwrap(){
            ray["worldCoordinateL1UncertaintyMetres"]=json!(0.02);
        }
        let alternate=[
            json!({"sourceFitPair":"narrow","sourceFitBareSha256":"b".repeat(64),"patches":[verified_patch(0.,2,"narrow",'b',true)]}),
            json!({"sourceFitPair":"wide","sourceFitBareSha256":"c".repeat(64),"patches":[wider]})];
        let result=select_disjoint(&primary,&alternate,64,0,0.01,&mut Budget::new(1<<24,1<<18),&AtomicBool::new(false)).unwrap();
        assert_eq!(result["exactSupportReconciliations"].as_array().unwrap().len(),1);
        assert!(result["patches"].as_array().unwrap().is_empty());
        assert_eq!(result["overlappingAlternatives"][0]["competesWithinUncertaintyWith"]["primaryPatch"],0);
    }
    #[test]
    fn near_or_different_region_or_reversed_or_unverified_geometry_never_reconciles(){
        let primary=json!([verified_patch(0.,2,"primary", 'a',false)]);
        let mut reverse=verified_patch(0.,2,"one",'b',false);
        reverse["geometry"]["triangles"]=json!([[1,0,2]]);
        let mut fit_only=verified_patch(0.,2,"one",'b',false);
        fit_only["actualFaceEvidence"][0]["independentHeldoutPairs"]=json!(0);
        for patch in [reverse,fit_only,verified_patch(0.,3,"one",'b',false),verified_patch(0.0001,2,"one",'b',false),
            verified_patch(0.,2,"one",'a',false)]{
            let alternate=[json!({"sourceFitPair":"one","patches":[patch]})];
            let result=select_disjoint(&primary,&alternate,64,0,0.001,&mut Budget::new(1<<24,1<<18),&AtomicBool::new(false)).unwrap();
            assert_eq!(result["exactSupportReconciliations"],json!([]));
            assert_eq!(result["overlappingAlternatives"][0]["competesWithinUncertaintyWith"]["primaryPatch"],0);
        }
    }
    #[test]
    fn supplemental_adds_only_disjoint_measured_extent_and_preserves_a_near_alternative(){
        let primary=json!([patch(0.)]);
        let charts=[json!({"sourceFitPair":"alternate-measured-native-view","sourceFitBareSha256":"a".repeat(64),
            "patches":[patch(0.5025),patch(2.)]})];
        let result=select_disjoint(&primary,&charts,64,0,0.001,&mut Budget::new(1<<24,1<<18),&AtomicBool::new(false)).unwrap();
        assert_eq!(result["patches"][0]["patch"],1);
        assert_eq!(result["overlappingAlternatives"][0]["candidate"]["patch"],0);
        assert_eq!(result["overlappingAlternatives"][0]["competesWithinUncertaintyWith"]["primaryPatch"],0);
        assert_eq!(result["overlappingGeometryMerged"],false);
    }
    #[test]
    fn exact_triangle_extent_separates_overlapping_broad_bounds_without_merging_charts(){
        let patch=|vertices:[[f64;3];3],error:f64|json!({
            "geometry":{"vertices":vertices,"triangles":[[0,1,2]]},
            "actualSourceVertexRays":vec![json!({"worldCoordinateL1UncertaintyMetres":error});3]
        });
        let primary=json!([patch([[0.,0.,1.],[2.,0.,1.],[0.,2.,1.]],0.001)]);
        let alternate=[[2.,2.,1.],[0.5,2.,1.],[2.,0.5,1.]];
        let chart=|error|[json!({"sourceFitPair":"other-exact-camera", "patches":[patch(alternate,error)]})];
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let broad=select_disjoint(&primary,&chart(0.001),64,0,0.01,&mut b,&c).unwrap();
        assert_eq!(broad["patches"],json!([]));
        let exact=select_disjoint(&primary,&chart(0.001),64,1,0.01,&mut b,&c).unwrap();
        assert_eq!(exact["patches"][0]["patch"],0);
        assert_eq!(exact["trianglePairsInspected"],1);
        assert_eq!(exact["overlappingGeometryMerged"],false);
        let with_large_uncertainty=select_disjoint(&primary,&chart(0.4),64,1,0.01,&mut b,&c).unwrap();
        assert_eq!(with_large_uncertainty["patches"],json!([]));
    }

    #[test]
    fn bounded_supplement_never_uses_an_incomplete_disjoint_proof(){
        let primary=json!([patch(0.)]);
        let charts=[json!({"sourceFitPair":"fresh","patches":[patch(2.),patch(4.)]})];
        let result=select_disjoint(&primary,&charts,1,0,0.001,&mut Budget::new(1<<24,1<<18),&AtomicBool::new(false)).unwrap();
        assert_eq!(result["state"],"unresolved-incomplete-supplemental-spatial-verification");
        assert!(result["patches"].as_array().unwrap().is_empty());
    }
}
