//! Conservative K01 metric silhouette carving with independent view checks.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;

#[path="owned_character_triangulation.rs"]mod triangulation;
#[path="owned_character_appearance.rs"]mod appearance;
#[path="owned_character_texture_preview.rs"]mod texture_preview;
#[path="owned_character_reflectance_view.rs"]mod reflectance_view;
#[path="owned_character_mask.rs"]mod mask;
#[path="owned_character_depth.rs"]mod depth;
#[path="owned_character_patch_occlusion.rs"]mod patch_occlusion;

pub(crate) fn attach_hidden_completion(completed:&Value,request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    appearance::attach_hidden_completion(completed,request,policy,b,c)
}

pub(crate) fn export_editable_reconstruction(request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    appearance::export_editable_reconstruction(request,policy,b,c)
}

pub(crate) fn edit_hidden_completion(request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    appearance::edit_hidden_completion(request,policy,b,c)
}

pub(crate) fn verify_hidden_patch(request:&Value,policy:&Value,vertices:&[[f64;3]],faces:&[[usize;3]],boundary:&[bool],
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    patch_occlusion::verify(request,policy,vertices,faces,boundary,b,c)
}

pub(crate) fn transfer_hidden_patch_texture(request:&Value,policy:&Value,occlusion:&Value,occlusion_policy:&Value,
    vertices:&[[f64;3]],faces:&[[usize;3]],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    appearance::transfer_hidden_texture(request,policy,occlusion,occlusion_policy,vertices,faces,b,c)
}

pub(crate) fn triangulate(request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    triangulation::triangulate(request,policy,b,c)
}

// Consumes the actual exact-revision retained hull representation. The
// file-owned wrapper resolves that capability; the request cannot supply
// either arbitrary material coefficients or a competing scene/shell.
pub(crate) fn evaluate_retained_reflectance(candidate:&Value,request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(1,c)?;
    if candidate["editableMeshCandidate"]!=true||candidate["units"]!="m"
        ||candidate["shellVerification"]["state"]!="closed-oriented-manifold-grid-shell"{
        return Err("E_SCOPE: require an actual verified native Character surface candidate".into());
    }
    let component=candidate["component"].as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: retained material component")?;
    let frame=candidate["frame"].as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: retained material frame")?;
    let positions=candidate["vertices"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: retained native Character geometry")?;
    let incidence=candidate["triangles"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: retained native Character facets")?;
    if incidence.len()>count(&policy["maximumShellFaces"])?||positions.len()>incidence.len().checked_mul(3).ok_or("E_LIMIT: retained material geometry")?{
        return Err("E_LIMIT: retained native material geometry exceeds admitted shell extent".into());
    }
    let result=b.with_live_scope(|b|->Result<Value>{
        let workspace=u64::try_from(positions.len())?.checked_mul(64).and_then(|n|n.checked_add(u64::try_from(incidence.len()).ok()?.checked_mul(64)?))
            .ok_or("E_LIMIT: retained Character material geometry copy")?;
        b.reserve(workspace)?;
        let mut vertices=Vec::new();vertices.try_reserve_exact(positions.len())?;
        for vertex in positions{b.charge(24,c)?;vertices.push(tuple::<3>(vertex)?);}
        let mut triangles=Vec::new();triangles.try_reserve_exact(incidence.len())?;
        for face in incidence{
            b.charge(24,c)?;
            let row=values(face,3)?;let ids=[count(&row[0])?,count(&row[1])?,count(&row[2])?];
            if ids.iter().any(|i|*i>=vertices.len())||ids[0]==ids[1]||ids[1]==ids[2]||ids[2]==ids[0]{
                return Err("E_INTEGRITY: actual verified material facet has invalid vertex incidence".into());
            }
            triangles.push(ids);
        }
        reflectance_view::evaluate(&candidate["regionalReflectance"],&vertices,&triangles,request,policy,component,frame,b,c)
    })?;
    let bytes=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.reserve(bytes)?;Ok(result)
}

type Point=[f64;3];
type Grid=[usize;3];
type Matrix=[[f64;4];3];

fn positive(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()&&*v>0.).ok_or_else(||"E_TYPE: positive calibrated silhouette policy".into())}
fn count(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: actual silhouette count")?)?)}
fn values(v:&Value,n:usize)->Result<&[Value]>{Ok(v.as_array().filter(|v|v.len()==n).ok_or("E_TYPE: actual silhouette coordinate extent")?)}
fn scalar(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_TYPE: finite silhouette coordinate".into())}
fn tuple<const N:usize>(v:&Value)->Result<[f64;N]>{let row=values(v,N)?;let mut result=[0.;N];for i in 0..N{result[i]=scalar(&row[i])?;}Ok(result)}
fn product(grid:Grid)->Result<usize>{grid.into_iter().try_fold(1usize,|a,q|a.checked_mul(q).ok_or_else(||"E_LIMIT: admitted silhouette grid extent".into()))}
fn cross(a:Point,z:Point)->Point{[a[1]*z[2]-a[2]*z[1],a[2]*z[0]-a[0]*z[2],a[0]*z[1]-a[1]*z[0]]}
fn dot(a:Point,z:Point)->f64{(0..3).map(|k|a[k]*z[k]).sum()}
fn normal(a:Point)->Option<Point>{let n=a[0].hypot(a[1]).hypot(a[2]);(n.is_finite()&&n>0.).then(||a.map(|v|v/n))}
fn block(g:Grid,linear:usize)->Grid{[linear%g[0],linear/g[0]%g[1],linear/g[0]/g[1]]}
fn index(g:Grid,p:Grid)->usize{(p[2]*g[1]+p[1])*g[0]+p[0]}

enum DepthField{Lower(Vec<Option<f64>>),Registered(depth::DepthRaster)}
impl DepthField{
    fn interval_work(&self)->u64{match self{Self::Lower(_)=>4,Self::Registered(values)=>values.interval_work()+4}}
    fn metric_bounds(&self,pixel:usize)->Option<[f64;2]>{
        match self{
            Self::Lower(values)=>values[pixel].map(|lower|[lower,f64::INFINITY]),
            Self::Registered(values)=>values.interval(pixel),
        }
    }
}
struct View<'a>{width:usize,height:usize,matrix:Matrix,integral:Vec<u64>,silhouette:Vec<bool>,
    unknown:Option<Vec<bool>>,mask_provenance:Value,depth_provenance:Value,front_depth:Option<DepthField>,source:&'a str,heldout:bool}
impl View<'_>{
    fn area(&self,[x0,y0,x1,y1]:[usize;4])->u64{
        let pitch=self.width+1;
        (self.integral[y1*pitch+x1]-self.integral[y0*pitch+x1])-
            (self.integral[y1*pitch+x0]-self.integral[y0*pitch+x0])
    }
}
#[derive(Default)]
struct FootprintCounts{agreement:usize,overfill:usize,observed:usize,emitted:usize,unknown:usize}
fn heldout_footprint(view:&View<'_>,projected:&[bool],b:&mut Budget,c:&AtomicBool)->Result<FootprintCounts>{
    if projected.len()!=view.silhouette.len()||view.unknown.as_ref().is_some_and(|mask|mask.len()!=projected.len()){
        return Err("E_INTEGRITY: exact heldout footprint raster extent".into());
    }
    let mut result=FootprintCounts::default();
    for (i,(&candidate,&observed)) in projected.iter().zip(&view.silhouette).enumerate(){
        if i%1024==0{b.charge(u64::try_from((projected.len()-i).min(1024))?.checked_mul(6)
            .ok_or("E_LIMIT: calibrated heldout Character footprint work")?,c)?;}
        if view.unknown.as_ref().is_some_and(|mask|mask[i]){
            result.unknown+=usize::from(candidate);continue;
        }
        result.agreement+=usize::from(candidate&&observed);
        result.overfill+=usize::from(candidate&&!observed);
        result.observed+=usize::from(observed);
        result.emitted+=usize::from(candidate);
    }
    Ok(result)
}
fn free_space(view:&View<'_>,bounds:[usize;4],distant:f64,margin:f64,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let Some(depth)=&view.front_depth else{return Ok(false);};
    let [x0,y0,x1,y1]=bounds;
    for y in y0..y1{
        b.charge(u64::try_from(x1-x0)?.checked_mul(depth.interval_work()).ok_or("E_LIMIT: actual certified free-space comparison")?,c)?;
        for i in y*view.width+x0..y*view.width+x1{
            let Some([lower,_])=depth.metric_bounds(i)else{return Ok(false);};
            // Every pixel intersected by the outward cell footprint must
            // independently establish empty space before its actual first hit.
            let roundoff=(lower.abs()+distant.abs())*(8.*f64::EPSILON)+8.*f64::MIN_POSITIVE;
            if !(lower-distant>margin+roundoff){return Ok(false);}
        }
    }
    Ok(true)
}

fn projection(matrix:&Matrix,p:Point)->[f64;3]{
    std::array::from_fn(|r|matrix[r][3]+(0..3).map(|k|p[k]*matrix[r][k]).sum::<f64>())
}
fn centre_ray(matrix:&Matrix,point:Point,near:f64)->Option<Point>{
    let h=projection(matrix,point);
    if h[2]<=near||h.iter().any(|v|!v.is_finite()){return None;}
    let grad=|row:usize|std::array::from_fn(|axis|matrix[row][axis]-h[row]/h[2]*matrix[2][axis]);
    normal(cross(grad(0usize),grad(1usize)))
}
fn projection_enclosure(matrix:&Matrix,p:Point)->Option<[[f64;2];3]>{
    let h=projection(matrix,p);
    let mut bounds=[[0.;2];3];
    for r in 0..3{
        let absolute=matrix[r][3].abs()+(0..3).map(|k|(p[k]*matrix[r][k]).abs()).sum::<f64>();
        // Outward arithmetic allowance above the eight operations per
        // homogeneous coordinate; nonrepresentable scale stays unresolved.
        let error=absolute*(32.*f64::EPSILON)+32.*f64::MIN_POSITIVE;
        bounds[r]=[h[r]-error,h[r]+error];
        if bounds[r].iter().any(|v|!v.is_finite()){return None;}
    }
    Some(bounds)
}

fn projection_box(view:&View<'_>,base:Point,cell:f64,near:f64,margin:f64)->Option<([usize;4],f64)>{
    let mut lo=[f64::INFINITY;2];let mut hi=[f64::NEG_INFINITY;2];let mut maximum_depth=f64::NEG_INFINITY;
    for ordinal in 0..8{
        let p=std::array::from_fn(|k|base[k]+if ordinal&(1<<k)==0{0.}else{cell});
        let h=projection_enclosure(&view.matrix,p)?;
        if h[2][0]<=near{return None;}
        maximum_depth=maximum_depth.max(h[2][1]);
        for k in 0..2{
            for numerator in h[k]{for denominator in h[2]{
                let u=numerator/denominator;if !u.is_finite(){return None;}
                let error=u.abs()*(8.*f64::EPSILON)+8.*f64::MIN_POSITIVE;
                lo[k]=lo[k].min(u-error);hi[k]=hi[k].max(u+error);
            }}
        }
    }
    // A projective ratio over a convex cell with positive depth takes
    // extrema at vertices. Expand before converting to the calibrated pixel
    // domain. Outside-view cells stay unresolved rather than being carved.
    let x0=(lo[0]-margin).floor();let y0=(lo[1]-margin).floor();
    let x1=(hi[0]+margin).floor()+1.;let y1=(hi[1]+margin).floor()+1.;
    if x0<0.||y0<0.||x1>view.width as f64||y1>view.height as f64{return None;}
    Some(([x0 as usize,y0 as usize,x1 as usize,y1 as usize],maximum_depth))
}
fn view<'a>(v:&'a Value,p:&Value,maximum:&mut usize,encoded_masks:&mut usize,encoded_depth:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<View<'a>>{
    if v["schema"]!="asterion.character-calibrated-silhouette/1"||v["completeSilhouette"]!=true||
        v["pixelConvention"]!="top-left-pixel-cell"||v["units"]!="m"{return Err("E_TYPE: complete registered Character silhouette witness".into());}
    let source=v["evidenceRoot"].as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact silhouette source root")?;
    let extent=values(&v["extent"],2)?;let width=count(&extent[0])?;let height=count(&extent[1])?;
    if width==0||height==0{return Err("E_RANGE: positive silhouette raster extent".into());}
    let pixels=width.checked_mul(height).ok_or("E_LIMIT: silhouette pixel domain")?;
    *maximum=maximum.checked_sub(pixels).ok_or("E_LIMIT: aggregate silhouette raster evidence pixel grant")?;
    let pitch=width.checked_add(1).ok_or("E_LIMIT: silhouette integral row")?;
    let integral_size=pitch.checked_mul(height.checked_add(1).ok_or("E_LIMIT: silhouette integral height")?).ok_or("E_LIMIT: silhouette integral extent")?;
    let run_mask=if v["nativeMask"].is_null(){u64::try_from(pixels)?}else{0};
    b.reserve(u64::try_from(integral_size)?.checked_mul(8).and_then(|v|v.checked_add(run_mask))
        .ok_or("E_LIMIT: directed integral and legacy silhouette run mask")?)?;
    let (silhouette,unknown,mask_provenance)=if !v["nativeMask"].is_null(){
        let signed=mask::acquire(v,&p["originalMasks"],width,height,encoded_masks,b,c)?;
        (signed.foreground,Some(signed.unknown),signed.receipt)
    }else{
        if !v["nativeMaskInput"].is_null(){return Err("E_EVIDENCE: unbound mask bytes are not a registered silhouette".into());}
        let mut silhouette=vec![false;pixels];let mut last=None;
        let spans=v["spans"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual silhouette runs or exact signed original mask")?;
        if spans.len()>count(&p["maximumRunsPerView"])?{return Err("E_LIMIT: actual silhouette run count".into());}
        for run in spans{
            let fields=values(run,3)?;let y=count(&fields[0])?;let a=count(&fields[1])?;let z=count(&fields[2])?;
            if y>=height||a>=z||z>width||last.is_some_and(|(previous,stop)|y<previous||y==previous&&a<stop){
                return Err("E_SCOPE: ordered disjoint silhouette runs do not match their source extent".into());
            }
            b.charge(u64::try_from(z-a)?.checked_add(8).ok_or("E_LIMIT: actual silhouette run work")?,c)?;
            silhouette[y*width+a..y*width+z].fill(true);last=Some((y,z));
        }
        (silhouette,None,Value::Null)
    };
    let mut integral=vec![0u64;integral_size];
    for y in 0..height{
        b.charge(u64::try_from(width)?.checked_mul(4).ok_or("E_LIMIT: actual silhouette integral work")?,c)?;
        let mut occupied=0u64;
        for x in 0..width{
            let i=y*width+x;
            occupied+=u64::from(silhouette[i]||unknown.as_ref().is_some_and(|mask|mask[i]));
            integral[(y+1)*pitch+x+1]=integral[y*pitch+x+1]+occupied;
        }
    }
    let rows=values(&v["camera"],3)?;
    let matrix:Matrix=[tuple(&rows[0])?,tuple(&rows[1])?,tuple(&rows[2])?];
    let mut depth_provenance=Value::Null;
    let native_depth=!v["nativeDepth"].is_null();
    if !native_depth&&!v["nativeDepthInput"].is_null(){return Err("E_EVIDENCE: unbound native depth bytes".into());}
    let front_depth=if native_depth{
        if ((0..3).map(|k|matrix[2][k].powi(2)).sum::<f64>()-1.).abs()>1e-8{
            return Err("E_EVIDENCE: registered native depth must use the exact axial metric camera convention".into());
        }
        let observed=depth::acquire(v,&p["originalDepth"],width,height,encoded_depth,b,c)?;
        depth_provenance=observed.receipt;
        Some(DepthField::Registered(observed.raster))
    }else{match v.get("frontDepth").filter(|row|!row.is_null()){
        None=>None,
        Some(depth)=>{
            if depth["schema"]!="asterion.calibrated-front-depth/1"||depth["unit"]!="m"||
                depth["frame"]!=v["frame"]||depth["captureRoot"]!=v["evidenceRoot"]||
                depth["kind"]!="first-visible-axial-depth-lower-bound"||
                ((0..3).map(|k|matrix[2][k].powi(2)).sum::<f64>()-1.).abs()>1e-8{
                return Err("E_EVIDENCE: first-hit depth must bind the same signed metric camera and capture".into());
            }
            let values=values(&depth["values"],pixels)?;
            let workspace=u64::try_from(pixels)?.checked_mul(std::mem::size_of::<Option<f64>>()as u64)
                .ok_or("E_LIMIT: actual registered depth array")?;
            b.reserve(workspace)?;
            let mut observed=Vec::new();observed.try_reserve_exact(pixels)?;
            for row in values.chunks(4096){
                b.charge(u64::try_from(row.len())?.checked_mul(8).ok_or("E_LIMIT: registered depth work")?,c)?;
                for v in row{observed.push(if v.is_null(){None}else{Some(positive(v)?)});}
            }
            Some(DepthField::Lower(observed))
        }
    }};
    let heldout=match v["partition"].as_str(){Some("fit")=>false,Some("heldout")=>true,_=>return Err("E_EVIDENCE: explicit view partition".into())};
    Ok(View{width,height,matrix,integral,silhouette,unknown,mask_provenance,depth_provenance,front_depth,source,heldout})
}
fn unresolved(reason:&str,context:Value)->Value{
    json!({"state":"unresolved","reason":reason,"details":context,"canonicalMutation":false,"representation":null})
}
const SIDES:[[[usize;3];4];6]=[
    [[0,0,0],[0,0,1],[0,1,1],[0,1,0]],[[1,0,0],[1,1,0],[1,1,1],[1,0,1]],
    [[0,0,0],[1,0,0],[1,0,1],[0,0,1]],[[0,1,0],[0,1,1],[1,1,1],[1,1,0]],
    [[0,0,0],[0,1,0],[1,1,0],[1,0,0]],[[0,0,1],[1,0,1],[1,1,1],[0,1,1]],
];
// This checks independently reconstructed incidence, not the producer's
// assumption that every exposed grid face necessarily forms a closed mesh.
fn manifold(triangles:&[[usize;3]],vertices:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let bytes=u64::try_from(triangles.len())?.checked_mul(1536)
        .and_then(|v|v.checked_add(u64::try_from(vertices).ok()?.checked_mul(128)?)).ok_or("E_LIMIT: actual hull incidence workspace")?;
    b.reserve(bytes)?;
    let result=(||->Result<Option<Value>>{
        let mut edges=BTreeMap::<[usize;2],(usize,i32)>::new();
        let mut links=vec![BTreeMap::<usize,Vec<usize>>::new();vertices];
        for (face,&triangle) in triangles.iter().enumerate(){
            b.charge(96,c)?;
            if triangle.iter().any(|id|*id>=vertices)||triangle[0]==triangle[1]||triangle[1]==triangle[2]||triangle[2]==triangle[0]{
                return Ok(Some(json!({"reason":"invalid-face-incidence","face":face})));
            }
            for i in 0..3{
                let [a,z,w]=[triangle[i],triangle[(i+1)%3],triangle[(i+2)%3]];
                let key=[a.min(z),a.max(z)];let edge=edges.entry(key).or_insert((0,0));edge.0+=1;
                edge.1+=if a<z{1}else{-1};
                if edge.0>2{return Ok(Some(json!({"reason":"nonmanifold-edge","edge":key})));}
                links[a].entry(z).or_default().push(w);links[a].entry(w).or_default().push(z);
            }
        }
        for (edge,(uses,orientation)) in edges{
            b.charge(8,c)?;
            if uses!=2||orientation!=0{return Ok(Some(json!({"reason":"open-or-inconsistently-oriented-edge","edge":edge})));}
        }
        for (vertex,link) in links.iter().enumerate(){
            let Some(first)=link.keys().next().copied()else{return Ok(Some(json!({"reason":"unused-vertex","vertex":vertex})));};
            let mut queue=vec![first];let mut visited=BTreeSet::from([first]);
            while let Some(next)=queue.pop(){
                b.charge(24,c)?;
                let degree=link.get(&next).ok_or("E_INVARIANT: actual vertex link must be reciprocal")?;
                if degree.len()!=2||degree[0]==degree[1]{return Ok(Some(json!({"reason":"nonsimple-vertex-link","vertex":vertex})));}
                for &adjacent in degree{if visited.insert(adjacent){queue.push(adjacent);}}
            }
            if visited.len()!=link.len(){return Ok(Some(json!({"reason":"disconnected-vertex-link","vertex":vertex})));}
        }
        Ok(None)
    })();
    b.release(bytes);result
}

fn registered_views<'a>(raw:&'a[Value],policy:&Value,frame:&str,component:&str,membership:Option<&Value>,
    metric_scope:Option<&Value>,b:&mut Budget,c:&AtomicBool)->Result<(Vec<View<'a>>,BTreeSet<&'a str>)>{
    let mut pixels=count(&policy["maximumEvidencePixels"])?;
    let mut encoded_masks=if policy["originalMasks"].is_null(){0}else{count(&policy["originalMasks"]["maximumAggregateEncodedBytes"])?};
    let mut encoded_depth=if policy["originalDepth"].is_null(){0}else{count(&policy["originalDepth"]["maximumAggregateEncodedBytes"])?};
    let mut raw_mask_hashes=BTreeSet::new();let mut raw_depth_hashes=BTreeSet::new();
    let mut views=Vec::new();views.try_reserve_exact(raw.len())?;
    let mut roots=BTreeSet::new();let mut fit_captures=BTreeSet::new();let mut check_captures=BTreeSet::new();
    let mut fit_works=BTreeSet::new();let mut check_works=BTreeSet::new();
    for row in raw{
        b.charge(1,c)?;
        if row["frame"]!=frame||row["component"]!=component{return Err("E_SCOPE: actual registered Character frame and identity differ".into());}
        if membership.is_some_and(|pair_policy|row["characterForm"]!=pair_policy["characterForm"]
            ||row["registeredPoseSha256"]!=pair_policy["registeredPoseSha256"]
            ||row["configurationSha256"]!=pair_policy["equippedConfigurationSha256"]){
            return Err("E_SCOPE: native hull evidence does not establish this Character in the same equipped registered pose".into());
        }
        if metric_scope.is_some_and(|scope|&row["metricScope"]!=scope||row["nativeDepth"].is_null()){
            return Err("E_EVIDENCE: original registered depth/appearance must observe the exact retained Character pose and surface".into());
        }
        let observed=view(row,policy,&mut pixels,&mut encoded_masks,&mut encoded_depth,b,c)?;
        if let Some(hash)=row["nativeMask"]["sha256"].as_str(){
            b.reserve(256)?;
            if !raw_mask_hashes.insert(hash){return Err("E_EVIDENCE: identical actual PNG masks are not independent registered sources".into());}
        }
        if let Some(hash)=row["nativeDepth"]["sha256"].as_str(){
            b.reserve(256)?;
            if !raw_depth_hashes.insert(hash){return Err("E_EVIDENCE: identical actual depth originals are not independent views".into());}
        }
        if !roots.insert(observed.source){return Err("E_EVIDENCE: repeated actual silhouette bytes".into());}
        let (captures,works)=if observed.heldout{(&mut check_captures,&mut check_works)}else{(&mut fit_captures,&mut fit_works)};
        let work=row["sourceWork"].as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or("E_EVIDENCE: actual silhouette source work")?;
        if works.insert(work){b.reserve(384)?;}
        let lineage=row["captureLineage"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: silhouette capture lineage")?;
        for capture in lineage{
            b.charge(64,c)?;let capture=capture.as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or("E_EVIDENCE: actual silhouette capture lineage")?;
            if captures.insert(capture){b.reserve(384)?;}
        }
        views.push(observed);
    }
    if check_works.is_empty()||!fit_works.is_disjoint(&check_works)||!fit_captures.is_disjoint(&check_captures){
        return Err("E_EVIDENCE: independent heldout silhouette lineage is missing or reused".into());
    }
    Ok((views,roots))
}

// Reuse the actual calibrated original-view observer for the exact
// retained native metric mesh. This path never recarves or re-fits it.
pub(crate) fn acquire_element_skin(element:&Value,body:&Value,records:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    appearance::acquire_element_skin(element,body,records,policy,b,c)
}

pub(crate) fn extract_creator_equipment(bare:&Value,equipped:&Value,request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    appearance::extract_creator_equipment(bare,equipped,request,policy,b,c)
}

pub(crate) fn combine_metric_body(rig:&Value,field:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    appearance::combine_metric_body(rig,field,b,c)
}

pub(crate) fn bind_metric_rig(candidate:&Value,request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    appearance::bind_metric_rig(candidate,request,policy,b,c)
}

#[path="owned_character_reconstructed_semantics.rs"]mod reconstructed_semantics;

pub(crate) fn observe_metric_appearance(candidate:&Value,request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    if request["schema"]=="asterion.character-reconstructed-semantic-correspondence/1"{
        return reconstructed_semantics::bind(candidate,request,policy,b,c);
    }
    if policy["schema"]=="asterion.creator-direct-character-metric-material/1"{
        return appearance::fit_creator_metric_appearance(candidate,request,policy,b,c);
    }
    let scope=&candidate["scope"];
    let representation=&candidate["representation"];
    let frame=scope["frame"].as_str().filter(|s|!s.is_empty()).ok_or("E_SCOPE: actual retained Character frame")?;
    let component=scope["component"].as_str().filter(|s|!s.is_empty()).ok_or("E_SCOPE: actual retained metric component")?;
    if candidate["state"]!="retained-supported-metric-surface"||candidate["canonicalMutation"]!=false||
        representation["units"]!="m"||representation["frame"]!=frame||candidate["source"]["candidateDigest"].is_null()
        ||policy["appearance"].is_null()||policy["originalDepth"].is_null(){
        return Err("E_SCOPE: exact retained native metric geometry and original calibrated appearance policy required".into());
    }
    let texture=match request.get("inferTexture"){
        Some(value)=>value.as_bool().ok_or("E_SCOPE: typed metric appearance texture selection")?,
        None=>false,
    };
    if texture&&policy["appearance"]["texture"].is_null(){return Err("E_SCOPE: no enrolled metric texture inference".into());}
    let raw=request["views"].as_array().filter(|v|v.len()>=3).ok_or("E_EVIDENCE: actual calibrated fitting and held-out material captures")?;
    if raw.len()>count(&policy["maximumViews"])?{return Err("E_LIMIT: actual metric appearance view count".into());}
    let native_vertices=representation["vertices"].as_array().filter(|v|!v.is_empty()).ok_or("E_SHAPE: actual retained metric vertices")?;
    let native_triangles=representation["triangles"].as_array().filter(|v|!v.is_empty()).ok_or("E_SHAPE: actual retained metric triangles")?;
    if native_vertices.len()>count(&policy["maximumVertices"])?||native_triangles.len()>count(&policy["maximumFaces"])?{
        return Err("E_LIMIT: admitted retained Character geometry for appearance".into());
    }
    let result=b.with_live_scope(|b|->Result<Value>{
        let scratch=u64::try_from(native_vertices.len().checked_add(native_triangles.len()).ok_or("E_LIMIT: native metric geometry count")?)?
            .checked_mul(32).ok_or("E_LIMIT: actual metric geometry for first-hit observation")?;
        b.reserve(scratch)?;
        let mut vertices=Vec::new();vertices.try_reserve_exact(native_vertices.len())?;
        let mut triangles=Vec::new();triangles.try_reserve_exact(native_triangles.len())?;
        for row in native_vertices{b.charge(4,c)?;vertices.push(tuple::<3>(row)?);}
        for row in native_triangles{
            b.charge(4,c)?;
            let row=values(row,3)?;let face=[count(&row[0])?,count(&row[1])?,count(&row[2])?];
            if face.iter().any(|i|*i>=vertices.len()){return Err("E_GEOMETRY: actual retained metric geometry indices".into());}
            triangles.push(face);
        }
        let fit=candidate["constructiveEvidence"].as_array().filter(|v|!v.is_empty())
            .ok_or("E_EVIDENCE: exact original constructive depth provenance")?;
        let mut constructive=BTreeSet::new();
        for row in fit{
            let lineage=row["capture"]["captureLineage"].as_array().filter(|v|!v.is_empty())
                .ok_or("E_EVIDENCE: actual original constructive capture lineage")?;
            for evidence in [&row["sourceGroup"],&row["sha256"],&row["capture"]["sourceWork"]].into_iter().chain(lineage){
                b.charge(32,c)?;b.reserve(128)?;
                constructive.insert(evidence.as_str().filter(|s|!s.is_empty()).ok_or("E_EVIDENCE: actual constructive depth identity")?);
            }
        }
        for row in raw.iter().filter(|v|v["partition"]=="heldout"){
            let lineage=row["captureLineage"].as_array().filter(|v|!v.is_empty())
                .ok_or("E_EVIDENCE: actual held-out material capture lineage")?;
            for evidence in [&row["sourceWork"],&row["sourceGroup"],&row["nativeDepth"]["sha256"],
                &row["surfaceAppearance"]["sourceMediaSha256"]].into_iter().chain(lineage){
                b.charge(32,c)?;
                if evidence.as_str().is_some_and(|v|constructive.contains(v)){
                    return Err("E_EVIDENCE: held-out material source reuses the original metric geometry fitting capture".into());
                }
            }
        }
        let (views,roots)=registered_views(raw,policy,frame,component,None,Some(scope),b,c)?;
        let near=positive(&policy["minimumDepth"])?;
        let depth=appearance::verify_registered_depth(&views,&vertices,&triangles,near,
            &policy["originalDepth"]["heldoutSurfaceVerification"],b,c)?;
        if depth["state"]!="registered-heldout-depth-supported"{
            return Err("E_EVIDENCE: actual original material cameras do not verify the retained metric surface".into());
        }
        let field=appearance::infer(raw,&views,&vertices,&triangles,&policy["appearance"],component,
            near,true,texture,false,false,&Value::Null,b,c)?;
        let preview=if request["texturePreviewSubdivisions"].is_null(){Value::Null}else{
            let limits=&policy["appearance"]["texture"]["preview"];
            if !texture||limits.is_null(){return Err("E_SCOPE: require enrolled actual metric texture preview".into());}
            if field["texture"].is_null(){json!({"state":"unavailable-no-independently-supported-charts","nativeMesh":null})}
            else{texture_preview::build(&field["texture"],&vertices,&triangles,component,count(&request["texturePreviewSubdivisions"])?,limits,b,c)?}
        };
        let has_diffuse=field["faceMaterials"].as_array().is_some_and(|v|v.iter().any(|face|!face.is_null()));
        let texture_supported=field["texture"]["charts"].as_array().is_some_and(|v|v.iter().any(|row|
            row["state"]=="independently-supported-nonuniform-diffuse-chart"));

        Ok(json!({"state":if has_diffuse||texture_supported{"measured-metric-surface-appearance-candidate"}else{"unresolved-metric-surface-appearance"},"scope":scope,
            "geometrySource":candidate["source"],"registeredFirstHitDepth":depth,"appearance":field,"texturePreview":preview,
            "evidenceRoots":roots,"geometryMutated":false,"canonicalMutation":false,"empiricalAcceptance":"pending"}))
    })?;
    let retained=crate::native_program::value_bytes(&result,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.charge(retained.div_ceil(16)+1,c)?;b.reserve(retained)?;
    Ok(result)
}

// The unlit derived display projection is a separate conventional
// artifact. Reopen the actual binary without substituting native meshes
// or calling the exporter a second time as a verification proxy.
pub(crate) fn verify_metric_preview(preview:&Value,decoded:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    if preview["state"]!="available-derived-unlit-texture-view"{return Err("E_SCOPE: actual admitted metric texture preview".into());}
    let expected=&values(&preview["nativeMesh"]["components"],1)?[0];
    let observed=&values(&decoded["parts"],1)?[0];
    let root=&values(&decoded["nodes"],1)?[0];
    let doc=&decoded["document"];
    let scene=&values(&doc["scenes"],1)?[0];
    let declared=&values(&doc["meshes"],1)?[0];
    let material=&values(&doc["materials"],1)?[0];
    if doc["scene"]!=0||scene["nodes"]!=json!([0])||root["index"]!=0||root["mesh"]!=0
        ||root["name"]!=expected["id"]||declared["name"]!=expected["id"]||observed["mesh"]!=0
        ||observed["primitive"]!=0||observed["material"]!=0||observed["mode"]!="Triangles"||!root["skin"].is_null()||
        root["children"].as_array().is_none_or(|v|!v.is_empty())||
        decoded["skins"].as_array().is_none_or(|v|!v.is_empty())||
        decoded["animations"].as_array().is_none_or(|v|!v.is_empty())||
        !material["extensions"]["KHR_materials_unlit"].is_object()||
        tuple::<4>(&material["pbrMetallicRoughness"]["baseColorFactor"])?!=[1.;4]||
        !material["pbrMetallicRoughness"]["baseColorTexture"].is_null(){
        return Err("E_EXPORT: actual decoded metric preview must be the unlit active source mesh and no other scene".into());
    }
    for (i,row) in values(&root["matrix"],4)?.iter().enumerate(){
        for (j,x) in tuple::<4>(row)?.into_iter().enumerate(){
            b.charge(8,c)?;
            if x!=(if i==j{1.}else{0.}){return Err("E_EXPORT: actual preview world placement changed".into());}
        }
    }
    let source_points=expected["vertices"].as_array().filter(|v|!v.is_empty()).ok_or("E_GEOMETRY: actual metric preview vertices")?;
    let source_faces=expected["triangles"].as_array().filter(|v|!v.is_empty()).ok_or("E_GEOMETRY: actual metric preview faces")?;
    let points=values(&observed["vertices"],source_points.len())?;
    let colors=values(&observed["colors"]["0"],source_points.len())?;
    let source_colors=values(&expected["colors"]["0"],source_points.len())?;
    let indices=values(&observed["indices"],source_faces.len().checked_mul(3).ok_or("E_LIMIT: decoded preview indices")?)?;
    for ((source,actual),(expected_color,actual_color)) in source_points.iter().zip(points).zip(source_colors.iter().zip(colors)){
        b.charge(72,c)?;
        let source=tuple::<3>(source)?;
        let expected_color=tuple::<4>(expected_color)?.map(|x|f64::from(x as f32));
        if tuple::<3>(actual)?!=source||tuple::<4>(actual_color)?!=expected_color{
            return Err("E_EXPORT: decoded metric diagnostic differs from native position or color data".into());
        }
    }
    for (source,actual) in source_faces.iter().zip(indices.chunks_exact(3)){
        b.charge(24,c)?;
        if values(source,3)?.iter().zip(actual).any(|(u,v)|u.as_u64().is_none()||u.as_u64()!=v.as_u64()){
            return Err("E_EXPORT: decoded metric texture preview triangle order changed".into());
        }
    }
    Ok(json!({"state":"verified-actual-unlit-metric-preview","sourceSha256":decoded["sourceSha256"],
        "actualVertices":points.len(),"actualTriangles":source_faces.len(),"linearColorConversionVerified":true,
        "omittedUnresolvedSourceFaces":preview["omittedUnresolvedSourceFaces"],"scope":"derived display only; no canonical, material or rig replacement"}))
}

pub(crate) fn carve(request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let raw=request["views"].as_array().filter(|v|v.len()>=3).ok_or("E_EVIDENCE: multi-view and heldout silhouette witnesses")?;
    let frame=request["frame"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: exact metric reconstruction frame")?;
    let component=request["component"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual Character component scope")?;
    let separate=request["inferBodyEquipmentMembership"]==true;
    let pair_policy=&policy["bodyEquipmentMembership"];
    if separate&&(pair_policy.is_null()||request["component"]!=pair_policy["component"])
        ||!separate&&!request["membershipPairs"].is_null()
        ||request["reconstructBareBodyCounterpart"]==true&&(!separate||pair_policy["bareCounterpart"].is_null())
        ||request["composeIndependentEquipment"]==true&&(!separate||pair_policy["independentEquipment"].is_null()
            ||pair_policy["existingEquipment"]["elementIdentity"].is_null())
        ||request["reuseDetachedEquipment"]==true&&(!separate||request["composeIndependentEquipment"]!=true
            ||pair_policy["independentEquipment"]["detachedOriginal"].is_null()||request["detachedEquipmentOriginal"].is_null())
        ||request["reuseDetachedEquipment"]!=true&&!request["detachedEquipmentOriginal"].is_null()
        ||request["includeIndependentEquipmentGlb"]==true&&(!separate||request["composeIndependentEquipment"]!=true
            ||pair_policy["independentEquipment"]["glb"].is_null())
        ||request["composeIndependentBody"]==true&&(!separate||pair_policy["independentBody"].is_null())
        ||request["includeIndependentBodyGlb"]==true&&(!separate||request["composeIndependentBody"]!=true||pair_policy["independentBody"]["glb"].is_null())
        ||request["includeLocalMeasuredAttachmentGlb"]==true&&(!separate||request["composeIndependentBody"]!=true
            ||pair_policy["independentBody"]["glb"].is_null()||pair_policy["independentBody"]["localAttachmentGlb"].is_null())
        ||request["includeExactSeamJoinedBodyGlb"]==true&&(!separate||request["composeIndependentBody"]!=true
            ||pair_policy["independentBody"]["exactSeamJoining"].is_null()||pair_policy["independentBody"]["glb"].is_null())
        ||request["useExactSeamJoinedBodyForRig"]==true&&(request["bindIndependentBodyRig"]!=true
            ||pair_policy["independentBody"]["exactSeamJoining"].is_null())
        ||request["bindIndependentBodyRig"]==true&&(!separate||request["composeIndependentBody"]!=true||pair_policy["independentBody"]["rigBinding"].is_null())
        ||request["bindIndependentBodyRig"]!=true&&!request["bodyRigBinding"].is_null()
        ||request["combineIndependentBodyRigAndAppearance"]==true&&
            (request["bindIndependentBodyRig"]!=true||request["useExactSeamJoinedBodyForRig"]==true
                ||(request["fitIndependentBodyAppearance"]!=true&&request["transferIndependentBodyAppearance"]!=true)
                ||pair_policy["independentBody"]["rigBinding"]["measuredAttachmentRegion"].is_null()
                ||pair_policy["independentBody"]["retainedAppearance"]["bodySurface"]!="local-measured-attachment")
        ||request["fitIndependentBodyAppearance"]==true&&(!separate||request["composeIndependentBody"]!=true
            ||request["transferIndependentBodyAppearance"]==true
            ||pair_policy["independentBody"]["retainedAppearance"]["fitFieldEvidenceRoot"].is_null())
        ||request["transferIndependentBodyAppearance"]==true&&(!separate||request["composeIndependentBody"]!=true
            ||pair_policy["independentBody"]["retainedAppearance"].is_null()
            ||!pair_policy["independentBody"]["retainedAppearance"]["fitFieldEvidenceRoot"].is_null()
            ||(!pair_policy["independentBody"]["retainedAppearance"]["produceFieldEvidenceRoot"].is_null()&&request["inferTexture"]!=true))
        ||request["fitIndependentBodyAppearance"]!=true&&request["transferIndependentBodyAppearance"]!=true&&(!request["bodyAppearanceBinding"].is_null()
            ||!request["independentBodyTexturePreviewSubdivisions"].is_null()){
        return Err("E_SCOPE: require exact enrolled independently controlled pairs for this actual equipped Character hull".into());
    }
    if raw.len()>count(&policy["maximumViews"])?{return Err("E_LIMIT: actual silhouette view count".into());}
    let origin=tuple::<3>(&request["origin"])?;let cell=positive(&request["cellMetres"])?;
    let axes=values(&request["grid"],3)?;let grid=[count(&axes[0])?,count(&axes[1])?,count(&axes[2])?];
    let cells=product(grid)?;if cells==0||cells>count(&policy["maximumCells"])?{return Err("E_LIMIT: actual silhouette grid".into());}
    for axis in 0..3{
        // Reject extent at floating-point scales at which two distinct grid
        // corners materialize to the same metric point.
        let far=origin[axis]+grid[axis]as f64*cell;
        if !far.is_finite()||origin[axis]+cell<=origin[axis]||far-cell>=far||
            cell<=origin[axis].abs().max(far.abs())*(4.*f64::EPSILON){
            return Err("E_NUMERIC: distinguishable grid corners across the exact metric domain".into());
        }
    }
    let near=positive(&policy["minimumDepth"])?;let margin=positive(&policy["projectionMarginPixels"])?;
    let smallest_angle=positive(&policy["minimumRaySeparationSine"])?;
    let minimum_coverage=positive(&policy["minimumHeldoutCoverage"])?;
    let maximum_overfill=positive(&policy["maximumHeldoutOverfill"])?;
    if smallest_angle>1.||minimum_coverage>1.||maximum_overfill>1.{return Err("E_RANGE: silhouette verification policy".into());}
    let (views,roots)=registered_views(raw,policy,frame,component,separate.then_some(pair_policy),None,b,c)?;
    b.reserve(u64::try_from(views.len())?.checked_mul(64).ok_or("E_LIMIT: actual fit camera direction scratch")?)?;
    let free_margin=if views.iter().any(|v|v.front_depth.is_some()){positive(&policy["minimumFreeSpaceSeparationMetres"])?}else{0.};
    let center=std::array::from_fn(|k|origin[k]+(grid[k]as f64*cell)*0.5);
    let directions=views.iter().filter(|v|!v.heldout).filter_map(|v|centre_ray(&v.matrix,center,near)).collect::<Vec<_>>();
    let mut calibrated=false;
    for (i,&first) in directions.iter().enumerate(){for &second in &directions[i+1..]{
        b.charge(12,c)?;let n=cross(first,second);if dot(n,n)>=smallest_angle*smallest_angle{calibrated=true;}
    }}
    if !calibrated{return Ok(unresolved("unidentifiable-fit-camera-baseline",Value::Null));}
    b.reserve(u64::try_from(cells)?.checked_mul(4).ok_or("E_LIMIT: actual silhouette cell states")?)?;
    let position=|p:Grid|->Point{std::array::from_fn(|k|origin[k]+p[k]as f64*cell)};
    let mut possible=vec![true;cells];let mut unresolved_cells=0usize;let mut free_carved=0usize;
    for (i,keep) in possible.iter_mut().enumerate(){
        let base=position(block(grid,i));let mut covered=false;
        for v in views.iter().filter(|v|!v.heldout){
            b.charge(448,c)?;
            if let Some((bounds,distant))=projection_box(v,base,cell,near,margin){
                covered=true;
                if v.area(bounds)==0{*keep=false;break;}
                if free_space(v,bounds,distant,free_margin,b,c)?{*keep=false;free_carved+=1;break;}
            }
        }
        if *keep&&!covered{unresolved_cells+=1;}
    }
    b.charge(u64::try_from(cells)?,c)?;
    let count_possible=possible.iter().filter(|v|**v).count();
    if count_possible==0||unresolved_cells>0{return Ok(unresolved("inconsistent-silhouette-or-unseen-domain",
        json!({"possibleCells":count_possible,"unseenCells":unresolved_cells})));}
    // No implicit capping by the user-supplied metric domain. If evidence
    // allows possible material on a grid wall, the hull is not identified.
    for (i,_) in possible.iter().enumerate().filter(|(_,keep)|**keep){
        b.charge(4,c)?;let p=block(grid,i);
        if (0..3).any(|axis|p[axis]==0||p[axis]+1==grid[axis]){
            return Ok(unresolved("silhouettes-do-not-bound-the-requested-metric-domain",json!({"boundaryCell":p})));
        }
    }
    let mut checks=Vec::new();
    for v in views.iter().filter(|v|v.heldout){
        let size=v.silhouette.len();let bytes=u64::try_from(size)?;
        b.reserve(bytes)?;let mut projected=vec![false;size];
        for (i,_) in possible.iter().enumerate().filter(|(_,keep)|**keep){
            b.charge(448,c)?;
            let Some((bounds,distant))=projection_box(v,position(block(grid,i)),cell,near,margin)else{
                return Ok(unresolved("heldout-cannot-observe-possible-surface",json!({"source":v.source})));
            };
            if free_space(v,bounds,distant,free_margin,b,c)?{
                return Ok(unresolved("hull-cell-enters-independently-observed-heldout-free-space",
                    json!({"source":v.source,"cell":block(grid,i)})));
            }
            let [x0,y0,x1,y1]=bounds;
            for y in y0..y1{b.charge(u64::try_from(x1-x0)?,c)?;projected[y*v.width+x0..y*v.width+x1].fill(true);}
        }
        let FootprintCounts{agreement,overfill,observed:actual,emitted,unknown:unclassified}=
            heldout_footprint(v,&projected,b,c)?;
        drop(projected);b.release(bytes);
        let coverage=agreement as f64/actual.max(1)as f64;let extra=overfill as f64/emitted.max(1)as f64;
        let unclassified_fraction=unclassified as f64/(emitted+unclassified).max(1)as f64;
        let unresolved_limit=if v.unknown.is_some(){scalar(&policy["originalMasks"]["maximumHeldoutUnknownFraction"])?}
            else{0.};
        if !(0. ..=1.).contains(&unresolved_limit){return Err("E_TYPE: normalized unresolved heldout projection allowance".into());}
        let receipt=json!({"source":v.source,"coverage":coverage,"outerProjectionOverfill":extra,
            "projectedPixels":emitted,"observedPixels":actual,"unclassifiedProjectedPixels":unclassified,
            "unclassifiedProjectedFraction":unclassified_fraction,"unclassifiedUsedAsPositiveAgreement":false});
        if actual==0||coverage<minimum_coverage||extra>maximum_overfill||unclassified_fraction>unresolved_limit{
            return Ok(unresolved("independent-heldout-silhouette-does-not-support-hull",receipt));
        }
        b.reserve(1024)?;checks.push(receipt);
    }
    let max_faces=count(&policy["maximumFaces"])?;let max_vertices=count(&policy["maximumVertices"])?;
    let mut vertices=Vec::new();let mut triangles=Vec::new();let mut indices=BTreeMap::<Grid,usize>::new();
    let mut occupied=Vec::new();
    for (i,_) in possible.iter().enumerate().filter(|(_,keep)|**keep){
        let p=block(grid,i);
        b.reserve(256)?;occupied.push(p);
        for (side,corners) in SIDES.iter().enumerate(){
            b.charge(64,c)?;let axis=side/2;let mut adjacent=p;
            if side%2==0{adjacent[axis]-=1;}else{adjacent[axis]+=1;}
            if possible[index(grid,adjacent)]{continue;}
            if triangles.len().checked_add(2).is_none_or(|n|n>max_faces){return Err("E_LIMIT: actual hull face extent".into());}
            let mut ids=[0usize;4];
            for (i,offset) in corners.iter().enumerate(){
                let key=std::array::from_fn(|axis|p[axis]+offset[axis]);
                if let Some(&known)=indices.get(&key){ids[i]=known;}else{
                    if vertices.len()>=max_vertices{return Err("E_LIMIT: actual hull vertex extent".into());}
                    b.reserve(640)?;let next=vertices.len();let position=position(key);
                    if !position.iter().all(|v|v.is_finite()){return Err("E_NUMERIC: valid metric hull coordinate".into());}
                    vertices.push(position);indices.insert(key,next);ids[i]=next;
                }
            }
            b.reserve(384)?;triangles.extend([[ids[0],ids[1],ids[2]],[ids[0],ids[2],ids[3]]]);
        }
    }
    let defect=manifold(&triangles,vertices.len(),b,c)?;
    let qualified_mesh=defect.is_none();
    let depth_shell=if qualified_mesh{
        appearance::verify_registered_depth(&views,&vertices,&triangles,near,&policy["originalDepth"]["heldoutSurfaceVerification"],b,c)?
    }else{Value::Null};
    if !depth_shell.is_null()&&depth_shell["state"]!="registered-heldout-depth-supported"{
        return Ok(unresolved("heldout-native-depth-does-not-support-the-actual-emitted-shell",
            json!({"silhouetteHeldout":checks,"actualShellDepthVerification":depth_shell})));
    }
    let infer_color=request["inferAppearance"]==true;
    let semantic_layer=&request["semanticLayer"];
    let infer_texture=request["inferTexture"]==true;
    let continue_texture=request["inferTextureCompletion"]==true;
    let infer_reflectance=request["inferRegionalReflectance"]==true;
    if infer_reflectance&&(semantic_layer.is_null()||policy["appearance"]["reflectance"].is_null()){
        return Err("E_SCOPE: enrolled calibrated reflectance and signed semantic layer are required".into());
    }
    if continue_texture&&(!infer_texture||semantic_layer.is_null()){
        return Err("E_SCOPE: actual texture and semantic enrollment is required for inferred chart continuation".into());
    }
    let mut first_hit=if (infer_color||infer_texture||infer_reflectance||!semantic_layer.is_null())&&qualified_mesh{
        appearance::infer(raw,&views,&vertices,&triangles,&policy["appearance"],component,near,infer_color,infer_texture,continue_texture,infer_reflectance,semantic_layer,b,c)?
    }else{Value::Null};
    let semantics=first_hit.get_mut("semanticRegions").map(Value::take).unwrap_or(Value::Null);
    let texture=first_hit.get_mut("texture").map(Value::take).unwrap_or(Value::Null);
    let membership=if separate{
        if qualified_mesh{
            appearance::separate_body_equipment(request,pair_policy,raw,&vertices,&triangles,&texture,near,b,c)?
        }else{json!({"state":"unresolved-no-independently-qualified-equipped-shell","faceAssignments":null,"regions":null,"canonicalMutation":false})}
    }else{Value::Null};
    let reflectance=first_hit.get_mut("reflectance").map(Value::take).unwrap_or(Value::Null);
    let reflectance_result=if request["regionalReflectanceView"].is_null(){Value::Null}else{
        let view=&policy["appearance"]["reflectance"]["view"];
        if !infer_reflectance||view.is_null(){return Err("E_SCOPE: regional reflectance view is not enrolled for this acquisition".into());}
        reflectance_view::evaluate(&reflectance,&vertices,&triangles,&request["regionalReflectanceView"],view,component,frame,b,c)?
    };
    let preview=if request["texturePreviewSubdivisions"].is_null(){Value::Null}else{
        if !infer_texture||policy["appearance"]["texture"]["preview"].is_null(){
            return Err("E_SCOPE: actual calibrated native texture preview not enrolled".into());
        }
        if texture.is_null(){
            json!({"state":"unavailable-no-independently-supported-charts","nativeMesh":null,"canonicalMutation":false})
        }else{texture_preview::build(&texture,&vertices,&triangles,component,count(&request["texturePreviewSubdivisions"])?,
            &policy["appearance"]["texture"]["preview"],b,c)?}
    };
    let diffuse=if infer_color{first_hit}else{Value::Null};
    let semantic_studies=if request["semanticSurfaceRegions"].is_null(){Value::Null}else{
        if semantic_layer.is_null(){return Err("E_SCOPE: choose an independently enrolled semantic layer for native region studies".into());}
        appearance::semantic_surface_studies(&request["semanticSurfaceRegions"],&semantics,&diffuse,&vertices,&triangles,
            frame,component,count(&policy["maximumFaces"])?,b,c)?
    };
    b.reserve(u64::try_from(views.len())?.checked_mul(3072).and_then(|n|n.checked_add(4096))
        .ok_or("E_LIMIT: retained calibrated Character mask provenance")?)?;
    let originals=views.iter().filter(|v|!v.mask_provenance.is_null()).map(|v|json!({
        "evidenceRoot":v.source,"partition":if v.heldout{"heldout"}else{"fit"},"observation":v.mask_provenance})).collect::<Vec<_>>();
    let depth_originals=views.iter().filter(|v|!v.depth_provenance.is_null()).map(|v|json!({
        "evidenceRoot":v.source,"partition":if v.heldout{"heldout"}else{"fit"},"observation":v.depth_provenance})).collect::<Vec<_>>();
    let mut result=json!({"state":"inferred-supported-envelope","canonicalMutation":false,"heldout":checks,"originalMaskObservations":originals,
        "originalDepthObservations":depth_originals,"actualShellDepthVerification":depth_shell,
        "freeSpaceCarvedCells":free_carved,"representation":{"frame":frame,"units":"m","component":component,
            "vertices":qualified_mesh.then_some(vertices),"triangles":qualified_mesh.then_some(triangles),
            "cellMetres":cell,"origin":origin,"grid":grid,"possibleCells":occupied,
            "epistemic":"silhouette-constrained-outer-envelope; concavities and voxel occupancy are not observed",
            "sourceEvidence":roots,"editableMeshCandidate":qualified_mesh,"appearance":diffuse,"semanticRegions":semantics,"semanticSurfaceStudies":semantic_studies,"texture":texture,"texturePreview":preview,"regionalReflectance":reflectance,"regionalReflectanceView":reflectance_result,
            "shellVerification":{"state":if qualified_mesh{"closed-oriented-manifold-grid-shell"}else{"unresolved-nonmanifold-grid-shell"},
                "firstCounterexample":defect,"scope":"directed edge pairs and connected simple vertex links"},
            "qualification":"heldout conservative projection, not material or physical-solid certification"}});
    if separate{result["representation"]["bodyEquipmentMembership"]=membership;}
    Ok(result)
}

// Independent incidence over already reconstructed native cells of one metric
// grid. Conservative envelopes may overlap even when real pieces do not; an
// overlap is kept as uncertainty rather than merging their identities.
pub(crate) fn compare_components(request:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let rows=request["components"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual Character component envelopes")?;
    let exact=[&request["frame"],&request["origin"],&request["grid"],&request["cellMetres"]];
    let grid=values(exact[2],3)?;let grid=[count(&grid[0])?,count(&grid[1])?,count(&grid[2])?];
    let mut support=BTreeMap::<Grid,Vec<&str>>::new();let mut unique=BTreeSet::new();let mut unresolved=Vec::new();
    for row in rows{
        b.charge(32,c)?;
        let name=row["component"].as_str().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual component identity")?;
        if !unique.insert(name){return Err("E_SCOPE: repeated component identity is not a separate surface".into());}
        let result=&row["result"];let shape=&result["representation"];
        if shape.is_null(){b.reserve(768)?;unresolved.push(json!({"component":name,"reason":result["reason"]}));continue;}
        if &shape["frame"]!=exact[0]||tuple::<3>(&shape["origin"])?!=tuple::<3>(exact[1])?||
            &shape["grid"]!=exact[2]||scalar(&shape["cellMetres"])?!=scalar(exact[3])?||shape["component"]!=name{
            return Err("E_SCOPE: component envelope escaped the same actual metric grid".into());}
        let cells=shape["possibleCells"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: complete component incidence")?;
        for cell in cells{
            b.charge(24,c)?;
            let cell=values(cell,3)?;let key=[count(&cell[0])?,count(&cell[1])?,count(&cell[2])?];
            if (0..3).any(|axis|key[axis]>=grid[axis]){return Err("E_SCOPE: cell lies outside same component grid".into());}
            b.reserve(256)?;
            let labels=support.entry(key).or_default();
            if labels.contains(&name){return Err("E_INTEGRITY: duplicate actual component cell".into());}
            labels.push(name);
        }
    }
    let mut shared=0usize;let mut boundary_pairs=0usize;let mut example=None;
    for (&cell,labels) in &support{
        b.charge(16,c)?;
        if labels.len()>1{
            shared+=1;if example.is_none(){b.reserve(1024)?;example=Some(json!({"cell":cell,"components":labels}));}
        }
        // Each directed positive grid side is considered exactly once.
        for axis in 0..3{
            let mut next=cell;next[axis]+=1;
            if let Some(other)=support.get(&next){
                for first in labels{for second in other{b.charge(4,c)?;if first!=second{boundary_pairs=boundary_pairs.checked_add(1)
                    .ok_or("E_LIMIT: actual adjoining envelope pairs")?;}}}
            }
        }
    }
    b.reserve(4096)?;
    Ok(json!({"state":if !unresolved.is_empty(){"incomplete-component-evidence"}else if shared>0{"possible-envelope-overlap"}else{"envelope-interiors-disjoint"},
        "components":unique,"sharedCells":shared,"firstSharedCell":example,"adjoiningOrderedFaces":boundary_pairs,
        "unresolved":unresolved,"physicalContactAuthority":false,"canonicalMutation":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn exact_independent_silhouettes_bound_one_metric_cell_and_detect_disagreement(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let witness=|root:&str,partition:&str,camera:Value,pixel:[usize;3]|json!({
            "schema":"asterion.character-calibrated-silhouette/1","completeSilhouette":true,"pixelConvention":"top-left-pixel-cell",
            "evidenceRoot":root,"sourceWork":root,"captureLineage":[root],"partition":partition,"camera":camera,
            "frame":"part","component":"cloak","units":"m","extent":[18,18],"spans":[pixel]});
        let mut input=json!({"frame":"part","component":"cloak","origin":[0.,0.,0.],"cellMetres":1.,"grid":[7,7,7],"views":[
            witness("xy","fit",json!([[2,0,0,2.25],[0,2,0,2.25],[0,0,0,1]]),[9,9,10]),
            witness("xz","fit",json!([[2,0,0,2.25],[0,0,2,2.25],[0,0,0,1]]),[9,9,10]),
            witness("yz","heldout",json!([[0,2,0,2.25],[0,0,2,2.25],[0,0,0,1]]),[9,9,10])]});
        let policy=json!({"maximumViews":4,"maximumEvidencePixels":2048,"maximumRunsPerView":32,"maximumCells":512,
            "maximumVertices":1024,"maximumFaces":1024,"minimumDepth":0.001,"projectionMarginPixels":0.05,
            "minimumRaySeparationSine":0.1,"minimumHeldoutCoverage":1.,"maximumHeldoutOverfill":0.9});
        let result=carve(&input,&policy,&mut b,&c).unwrap();
        assert_eq!(result["state"],"inferred-supported-envelope");
        assert_eq!(result["representation"]["possibleCells"],json!([[3,3,3]]));
        assert_eq!(result["representation"]["triangles"].as_array().unwrap().len(),12);
        assert_eq!(result["representation"]["shellVerification"]["state"],"closed-oriented-manifold-grid-shell");
        input["views"][2]["spans"]=json!([[1,1,2]]);
        assert_eq!(carve(&input,&policy,&mut b,&c).unwrap()["reason"],"independent-heldout-silhouette-does-not-support-hull");
    }

    #[test]
    fn separate_sheets_sharing_only_a_vertex_cannot_claim_a_manifold_shell(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let faces=[[0,2,1],[0,1,3],[0,3,2],[1,2,3],[0,5,4],[0,4,6],[0,6,5],[4,5,6]];
        assert_eq!(manifold(&faces,7,&mut b,&c).unwrap().unwrap()["reason"],"disconnected-vertex-link");
        assert!(manifold(&faces[..4],4,&mut b,&c).unwrap().is_none());
    }


    #[test]
    fn comparing_distinct_component_envelopes_does_not_merge_shared_geometry(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let row=|id:&str,cell:[usize;3]|json!({"component":id,"result":{"representation":{"frame":"world",
            "component":id,"origin":[0.,0.,0.],"grid":[4,4,4],"cellMetres":1.,"possibleCells":[cell]}}});
        let mut input=json!({"frame":"world","origin":[0.,0.,0.],"grid":[4,4,4],"cellMetres":1.,
            "components":[row("body",[1,1,1]),row("coat",[2,1,1])]});
        let clear=compare_components(&input,&mut b,&c).unwrap();
        assert_eq!(clear["state"],"envelope-interiors-disjoint");
        assert_eq!(clear["adjoiningOrderedFaces"],1);
        assert_eq!(clear["physicalContactAuthority"],false);
        input["components"][1]=row("coat",[1,1,1]);
        let overlap=compare_components(&input,&mut b,&c).unwrap();
        assert_eq!(overlap["state"],"possible-envelope-overlap");
        assert_eq!(overlap["sharedCells"],1);
    }


    #[test]
    fn metric_first_hit_carves_only_when_all_pixels_independently_prove_empty_space(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let mut view=View{width:3,height:2,matrix:[[0.;4];3],integral:vec![],silhouette:vec![],unknown:None,mask_provenance:Value::Null,depth_provenance:Value::Null,
            front_depth:Some(DepthField::Lower(vec![Some(5.),Some(6.),Some(7.),Some(5.),Some(6.),Some(7.)])),source:"actual-depth",heldout:false};
        assert!(free_space(&view,[0,0,3,2],4.,0.1,&mut b,&c).unwrap());
        assert!(!free_space(&view,[0,0,3,2],4.95,0.1,&mut b,&c).unwrap());
        if let Some(DepthField::Lower(rows))=&mut view.front_depth{rows[4]=None;}
        assert!(!free_space(&view,[0,0,3,2],4.,0.1,&mut b,&c).unwrap());
    }


    #[test]
    fn exact_png_masks_retain_antialias_as_unknown_in_carving_and_heldout_agreement(){
        use image::ImageEncoder;
        use sha2::{Digest,Sha256};
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let mut bytes=Vec::new();
        // Alpha states: known background, signed unclassified band, and
        // known foreground. Test-source encoding is not run in this phase.
        image::codecs::png::PngEncoder::new(&mut bytes).write_image(
            &[0,0,0,0, 0,0,0,128, 0,0,0,255],3,1,image::ExtendedColorType::Rgba8).unwrap();
        let digest=format!("{:x}",Sha256::digest(&bytes));
        let policy=json!({"originalMasks":{"maximumEncodedBytesPerMask":1024,"maximumAggregateEncodedBytes":1024,
            "maximumHeldoutUnknownFraction":0.2}});
        let mut witness=json!({"schema":"asterion.character-calibrated-silhouette/1","completeSilhouette":true,"pixelConvention":"top-left-pixel-cell",
            "evidenceRoot":"capture-root","units":"m","frame":"part","component":"coat","extent":[3,1],
            "camera":[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.]],"partition":"heldout",
            "nativeMask":{"schema":"asterion.character-calibrated-original-mask/1","captureRoot":"capture-root",
                "frame":"part","component":"coat","extent":[3,1],"pixelConvention":"top-left-pixel-cell","mime":"image/png",
                "layout":"rgba-alpha","classification":[8,247],"sourceRoot":"raw-authorized-mask","sha256":digest,"encodedBytes":bytes.len()},
            "nativeMaskInput":{"nativeBytes":bytes}});
        let mut pixels=64;let mut encoded=1024;let mut depth=0;
        let observed=view(&witness,&policy,&mut pixels,&mut encoded,&mut depth,&mut b,&cancel).unwrap();
        assert_eq!(observed.silhouette,vec![false,false,true]);
        assert_eq!(observed.area([0,0,1,1]),0); // carves only independently registered background
        assert_eq!(observed.area([1,0,2,1]),1); // uncertain pixel can retain potential volume
        let counts=heldout_footprint(&observed,&[false,true,false],&mut b,&cancel).unwrap();
        assert_eq!((counts.agreement,counts.overfill,counts.observed,counts.emitted,counts.unknown),(0,0,1,0,1));
        assert_eq!(observed.mask_provenance["sourceRoot"],"raw-authorized-mask");
        drop(observed);
        witness["nativeMaskInput"]["nativeBytes"][0]=json!(0);
        let mut pixels=64;let mut encoded=1024;let mut depth=0;
        assert!(view(&witness,&policy,&mut pixels,&mut encoded,&mut depth,&mut b,&cancel).is_err());
    }


    #[test]
    fn exact_sixteen_bit_depth_carves_only_full_footprints_strictly_before_measured_first_hit(){
        use image::ImageEncoder;
        use sha2::{Digest,Sha256};
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let mut bytes=Vec::new();
        let pixels=[2500u16,0,3500].into_iter().flat_map(u16::to_ne_bytes).collect::<Vec<_>>();
        image::codecs::png::PngEncoder::new(&mut bytes).write_image(&pixels,3,1,image::ExtendedColorType::L16).unwrap();
        let digest=format!("{:x}",Sha256::digest(&bytes));
        let policy=json!({"maximumRunsPerView":8,"originalDepth":{"maximumEncodedBytesPerDepth":1024,"maximumAggregateEncodedBytes":1024}});
        let mut witness=json!({"schema":"asterion.character-calibrated-silhouette/1","completeSilhouette":true,"pixelConvention":"top-left-pixel-cell",
            "evidenceRoot":"capture-root","units":"m","frame":"part","component":"coat","extent":[3,1],"spans":[[0,0,3]],
            "camera":[[1.,0.,0.,0.],[0.,1.,0.,0.],[0.,0.,1.,0.]],"partition":"heldout",
            "nativeDepth":{"schema":"asterion.character-calibrated-original-depth/1","captureRoot":"capture-root",
                "frame":"part","component":"coat","extent":[3,1],"pixelConvention":"top-left-pixel-cell","mime":"image/png",
                "kind":"first-visible-axial-depth-rounded","units":"m","metresPerCode":0.001,"offsetMetres":0.,
                "maximumAbsoluteErrorMetres":0.01,"invalidCodes":[0],"sourceRoot":"raw-authorized-depth","sha256":digest,"encodedBytes":bytes.len()},
            "nativeDepthInput":{"nativeBytes":bytes}});
        let mut pixels=64;let mut masks=0;let mut raw_depth=1024;
        let observed=view(&witness,&policy,&mut pixels,&mut masks,&mut raw_depth,&mut b,&cancel).unwrap();
        let depth=observed.front_depth.as_ref().unwrap();
        let range=depth.metric_bounds(0).unwrap();
        assert!(range[0]<2.49&&range[1]>=2.51);
        assert!(depth.metric_bounds(1).is_none());
        assert!(free_space(&observed,[0,0,1,1],2.35,0.1,&mut b,&cancel).unwrap());
        assert!(!free_space(&observed,[0,0,1,1],2.4,0.1,&mut b,&cancel).unwrap());
        assert!(!free_space(&observed,[0,0,2,1],2.35,0.1,&mut b,&cancel).unwrap());
        assert_eq!(observed.depth_provenance["sourceRoot"],"raw-authorized-depth");
        drop(observed);
        witness["nativeDepth"]["maximumAbsoluteErrorMetres"]=json!(0.0001);
        let mut pixels=64;let mut masks=0;let mut raw_depth=1024;
        assert!(view(&witness,&policy,&mut pixels,&mut masks,&mut raw_depth,&mut b,&cancel).is_err());
    }

}

#[cfg(test)]
mod future_metric_preview_archive{
    use super::*;

    #[test]
    fn actual_unlit_metric_preview_reopens_and_detects_a_reencoded_color_change()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<26);
        let program=json!({"schema":"asterion.codec/1","format":"glb","input":"media"});
        let preview=json!({"state":"available-derived-unlit-texture-view","omittedUnresolvedSourceFaces":1,
            "nativeMesh":{"materials":[{"baseColor":[1.,1.,1.,1.],"unlit":true}],
                "components":[{"id":"measured","vertices":[[0.,0.,0.],[1.,0.,0.],[0.,1.,0.]],"triangles":[[0,1,2]],
                    "material":0,"colors":{"0":[[0.13,0.5,0.2,1.],[0.2,0.4,0.6,1.],[0.1,0.3,0.5,1.]]}}]}});
        let encoded=crate::owned_codec::encode(&program,&json!({"media":preview["nativeMesh"]}),&mut b,&c)?;
        let decoded=crate::owned_codec::decode(&program,&json!({"bytes":encoded["bytes"]}),&mut b,&c)?;
        let receipt=verify_metric_preview(&preview,&decoded,&mut b,&c)?;
        assert_eq!(receipt["sourceSha256"],encoded["sha256"]);
        assert_eq!(receipt["omittedUnresolvedSourceFaces"],1);
        let mut changed=preview["nativeMesh"].clone();
        changed["components"][0]["colors"]["0"][1][0]=json!(0.8);
        let encoded=crate::owned_codec::encode(&program,&json!({"media":changed}),&mut b,&c)?;
        let decoded=crate::owned_codec::decode(&program,&json!({"bytes":encoded["bytes"]}),&mut b,&c)?;
        assert!(verify_metric_preview(&preview,&decoded,&mut b,&c).unwrap_err().to_string().contains("color data"));
        Ok(())
    }
}
