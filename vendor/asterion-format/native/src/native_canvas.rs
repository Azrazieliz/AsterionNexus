//! Progressive image synthesis through an existing signed E01/E02. The
//! host supplies exact source windows, never parameters or graph programs.
use super::*;
#[path="native_scene_review.rs"] mod scene_review;
#[path="native_subject_support.rs"] mod subject_support;
#[path="theme_raster_guidance.rs"] mod theme_raster;
#[path="native_canvas_analytic.rs"] mod analytic;
#[path="artwork_identity_reference.rs"] mod identity_reference;
#[path="artwork_global_reference.rs"] mod global_reference;
#[path="artwork_physical_reference.rs"] mod physical_reference;
#[path="artwork_physical_feedback.rs"] mod physical_feedback;
#[path="artwork_physical_packed.rs"] mod physical_packed;
#[path="artwork_scoped_context.rs"] mod scoped_context;
#[path="artwork_structural_lattice.rs"] mod structural_lattice;
#[path="artwork_literal_direction.rs"] pub(super) mod literal_direction;
#[path="artwork_owner_feature_regions.rs"] mod owner_regions;
use sha2::{Digest as _,Sha256};

const REFINEMENT:&str="asterion.canvas-refinement/2";
const PHYSICAL_GLOBAL_COMPOSITION:&str="asterion.artwork-physical-global-composition/1";
fn physical_global_composition(q:&Value,global:bool)->Result<bool>{
    let Some(protocol)=q.get("artworkPhysicalGlobalComposition")else{return Ok(false)};
    let parent=operative::field(&q["artworkPhysicalDetail"],"parentRasterSha256")?;
    if protocol!=PHYSICAL_GLOBAL_COMPOSITION||!global||q["artworkPhase"]!="fine-construction"||
        q["artworkPhysicalDetail"]["schema"]!=physical_reference::DETAIL||q["artworkPhysicalDetail"]["parentContext"]!=physical_reference::CONTEXT||
        q["artworkLateGlobalRefinement"]!="asterion.artwork-late-global-field/1"||q["artworkOverview"]["schema"]!=global_reference::SCHEMA||
        parent.len()!=64||!parent.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f'))||
        q["artworkOverview"]["parentRasterSha256"].as_str()!=Some(parent){
        return Err("E_BINDING: same-parent authored physical and global Artwork context".into());
    }
    Ok(true)
}
const IDENTITY_GLOBAL_COMPOSITION:&str="asterion.artwork-identity-global-composition/1";
/// This is explicitly versioned: historical requests retain their original
/// local-only or global-only path. Only an exact full-parent observation
/// may act as the second acquired context of a Character-conditioned window.
fn identity_global_composition(q:&Value,global:bool)->Result<bool>{
    let Some(protocol)=q.get("artworkIdentityGlobalComposition")else{return Ok(false)};
    let parent=operative::field(q,"artworkIdentityParent")?;
    if protocol!=IDENTITY_GLOBAL_COMPOSITION||!global||q["artworkOverview"]["schema"]!=global_reference::SCHEMA||
        parent.len()!=64||!parent.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f'))||
        q["artworkOverview"]["parentRasterSha256"].as_str()!=Some(parent)||
        !q["artworkIdentityReferencePlans"].as_array().is_some_and(|p|!p.is_empty()){
        return Err("E_BINDING: actual same-parent Artwork local and global context".into());
    }
    Ok(true)
}
/// Learned context is reusable only within the exact pinned native session
/// and exact construction digest, never across revisions or source changes.
pub(super) struct ArtworkGlobalReferenceCache{
    key:String,latent:Value,latent_sha:String,bytes:u64,registration:Value,_reservation:memory::Reservation,
}
pub(super) struct ArtworkPhysicalDetailCache{
    prepared:physical_reference::PreparedDetail,_reservation:memory::Reservation,
}
pub(super) struct ArtworkPhysicalFeatureCache{key:String,latent:Value,_reservation:memory::Reservation}
pub(super) struct ArtworkK01ReferenceCache{
    observed:Vec<identity_reference::Moments>,local:Vec<identity_reference::LocalMap>,proof:Vec<Value>,_reservation:memory::Reservation,
}
pub(super) struct ArtworkContextCache{
    pub(super) key:String,
    pub(super) primary:Value,
    pub(super) pages:Vec<Value>,
    pub(super) bytes:u64,
    pub(super) _reservation:memory::Reservation,
}


#[derive(Clone,Copy,PartialEq,Eq)]
enum ArtworkPhase { Foundation, IdentityGeometry, MaterialLight, FineConstruction, FinalCoherence, Enhancement }
impl ArtworkPhase {
    fn parse(value:&Value)->Result<Option<Self>> {
        let Some(value)=value.get("artworkPhase") else{return Ok(None)};
        Ok(Some(match value.as_str(){
            Some("foundation")=>Self::Foundation,Some("identity-geometry")=>Self::IdentityGeometry,
            Some("material-light")=>Self::MaterialLight,Some("fine-construction")=>Self::FineConstruction,
            Some("final-coherence")=>Self::FinalCoherence,Some("enhancement")=>Self::Enhancement,
            _=>return Err("E_TYPE: Artwork phase".into()),
        }))
    }
    fn global_context_weight(self,late:bool)->Option<f32>{
        match (self,late){
            (Self::IdentityGeometry,false)=>Some(0.30),
            (Self::MaterialLight,false)=>Some(0.20),
            // Fine construction keeps local acquired detail dominant;
            // final coherence has more whole-scene contextual influence.
            (Self::FineConstruction,true)=>Some(0.125),
            (Self::FinalCoherence,true)=>Some(0.25),
            _=>None,
        }
    }
    /// A source-conditioned proposal can modify middle-scale forms/illumination
    /// in the first two continuation passes. Pixel-scale detail is kept distinct.
    /// All later passes retain the low-frequency geometry and coverage of the
    /// established parent. These are operator gains, not artistic ratings.
    fn residual(self,high:f64,full:f64,edge:f64)->f64 {
        let middle=(full-high).clamp(-32.,32.);
        match self {
            Self::Foundation=>high,
            Self::IdentityGeometry=>0.62*high+0.38*middle*(0.25+0.75*edge),
            Self::MaterialLight=>0.48*high+0.52*middle*(1.-0.65*edge),
            Self::FineConstruction=>high*(0.65+0.35*edge),
            Self::FinalCoherence=>0.36*high*(1.-0.5*edge),
            Self::Enhancement=>high*(0.45+0.55*edge),
        }
    }
    // v2 generates a real structural/material proposal from the learned
    // source-conditioned field. Do not clamp large learned geometry changes
    // into a cosmetic detail filter: the host compares the whole candidate
    // against the established construction before choosing a survivor. Later
    // finishing keeps low-frequency structure and parent coverage intact.
    fn creative_residual(self,high:f64,full:f64,edge:f64)->f64{
        let middle=full-high;
        match self{
            Self::IdentityGeometry=>0.7*full+0.3*high,
            Self::MaterialLight=>0.35*high+0.65*middle*(1.-0.65*edge),
            _=>self.residual(high,full,edge),
        }
    }

}


fn axis(v:&Value,max:usize)->Result<usize>{
    v.as_u64().filter(|x|*x>0&&*x<=max as u64).map(|x|x as usize).ok_or_else(||"E_SHAPE: canvas axis".into())
}
fn extent(v:&Value)->Result<[usize;3]>{
    let s=v.as_array().filter(|a|a.len()==4&&a[0]==1).ok_or("E_SHAPE: canvas NCHW")?;
    Ok([axis(&s[1],4096)?,axis(&s[2],4096)?,axis(&s[3],4096)?])
}
fn sample(x:&Value)->Result<f64>{
    x.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_NUMERIC: canvas value".into())
}
pub(super) fn bytes(raw:&str,n:usize)->Result<Vec<u8>>{
    if !raw.is_ascii()||raw.len()!=n*2{return Err("E_SHAPE: canvas input extent".into())}
    raw.as_bytes().chunks_exact(2).map(|v|Ok(u8::from_str_radix(std::str::from_utf8(v)?,16)?)).collect()
}
fn lattice_tensor(raw:&Value,lc:usize,lh:usize,lw:usize,b:&mut Budget<'_>)->Result<Value>{
    let count=lc.checked_mul(lh).and_then(|v|v.checked_mul(lw)).ok_or("E_LIMIT: lattice state extent")?;
    let data=bytes(raw.as_str().ok_or("E_TYPE: exact lattice f32 wire")?,count.checked_mul(4).ok_or("E_LIMIT: lattice wire")?)?;
    b.charge(count as u64*8+1,0)?;
    let mut values=Vec::with_capacity(count);
    for chunk in data.chunks_exact(4){
        let v=f32::from_le_bytes(chunk.try_into()?);
        if !v.is_finite(){return Err("E_NUMERIC: lattice state must remain finite".into());}
        values.push(v);
    }
    Ok(json!({"shape":[1,lc,lh,lw],"values":values}))
}
fn lattice_wire(tensor:&Value,lc:usize,lh:usize,lw:usize,b:&mut Budget<'_>)->Result<String>{
    let count=lc*lh*lw;
    if tensor["shape"]!=json!([1,lc,lh,lw]){return Err("E_SHAPE: acquired lattice velocity".into());}
    let values=tensor["values"].as_array().filter(|v|v.len()==count).ok_or("E_SHAPE: lattice velocity samples")?;
    b.charge(count as u64*8+1,0)?;
    let mut out=String::with_capacity(count*8);let hex=b"0123456789abcdef";
    for row in values{
        let v=sample(row)? as f32;
        if !v.is_finite(){return Err("E_NUMERIC: non-finite lattice velocity".into());}
        for v in v.to_le_bytes(){out.push(hex[(v>>4)as usize]as char);out.push(hex[(v&15)as usize]as char);}
    }
    Ok(out)
}

pub(super) fn gaussian(seed:&Sha256,c:usize,x:usize,y:usize)->f64{
    let mut hash=seed.clone();
    for v in [c,x,y]{hash.update((v as u64).to_le_bytes())}
    let h=hash.finalize();
    let unit=|i:usize|(u32::from_le_bytes([h[i],h[i+1],h[i+2],h[i+3]]) as f64+0.5)/4294967296.;
    libm::sqrt(-2.*libm::log(unit(0)))*libm::cos(std::f64::consts::TAU*unit(4))
}
// Renderer detail helpers: the admitted parent owns output coverage. RGB
// in a fully transparent texel is undefined visual evidence. Normalize it
// before the signed source encoder, but preserve the exact parent bytes when
// writing an unchanged transparent output sample.
fn source_value(pixel:&[u8],channel:usize)->f32{
    let code=if channel<3&&pixel[3]==0{0}else{pixel[channel]};
    code as f32/127.5-1.
}

/// Reproject a wider, actual parent observation to the signed local codec
/// grid. Preserve coverage before colour interpolation; no external model or
/// replacement pixels. This is a second conditioning view of the same scene.
fn artwork_overview(overview:&Value,w:usize,h:usize,cw:usize,ch:usize,channels:usize,b:&mut Budget<'_>)->Result<Value>{
    if !matches!(overview["schema"].as_str(),Some("asterion.artwork-parent-overview/1"|"asterion.artwork-parent-overview/2"|"asterion.artwork-parent-overview/3"|"asterion.artwork-physical-reference/1")){return Err("E_TYPE: Artwork overview protocol".into());}
    let (u,v)=(axis(&overview["width"],w)?,axis(&overview["height"],h)?);
    let extent=overview["frame"].as_array().filter(|v|v.len()==4).ok_or("E_SHAPE: Artwork parent overview frame")?;
    let (x,y,span_w,span_h)=(sample(&extent[0])?,sample(&extent[1])?,sample(&extent[2])?,sample(&extent[3])?);
    if x<0.||y<0.||span_w<=0.||span_h<=0.||x+span_w>cw as f64+1e-8||y+span_h>ch as f64+1e-8{
        return Err("E_SCOPE: Artwork wider overview outside the composed frame".into());
    }
    let raw=bytes(operative::field(overview,"rgba")?,u*v*4)?;
    artwork_overview_pixels(&raw,u,v,w,h,channels,b)
}
fn artwork_overview_pixels(raw:&[u8],u:usize,v:usize,w:usize,h:usize,channels:usize,b:&mut Budget<'_>)->Result<Value>{
    if [u,v,w,h,channels].contains(&0)||u.checked_mul(v).and_then(|n|n.checked_mul(4))!=Some(raw.len())||channels>4{return Err("E_SHAPE: actual Artwork overview pixels".into());}
    let n=w*h;
    b.charge((n as u64).checked_mul(channels as u64*24).ok_or("E_LIMIT: Artwork overview projection")?,0)?;
    let mut values=Vec::with_capacity(n*channels);
    for channel in 0..channels{for iy in 0..h{
        b.check()?;let yf=((iy as f64+0.5)*v as f64/h as f64-0.5).clamp(0.,v as f64-1.);
        let y0=yf as usize;let y1=(y0+1).min(v-1);let dy=yf-y0 as f64;
        for ix in 0..w{
            let xf=((ix as f64+0.5)*u as f64/w as f64-0.5).clamp(0.,u as f64-1.);
            let x0=xf as usize;let x1=(x0+1).min(u-1);let dx=xf-x0 as f64;
            let taps=[(y0*u+x0,(1.-dx)*(1.-dy)),(y0*u+x1,dx*(1.-dy)),(y1*u+x0,(1.-dx)*dy),(y1*u+x1,dx*dy)];
            let alpha=taps.iter().map(|(i,k)|f64::from(raw[4*i+3])*k).sum::<f64>();
            let sample=if channel==3{alpha}else if alpha>0.{
                taps.iter().map(|(i,k)|f64::from(raw[4*i+channel])*f64::from(raw[4*i+3])*k).sum::<f64>()/alpha
            }else{0.};
            values.push((sample/127.5-1.) as f32);
        }
    }}
    Ok(json!({"shape":[1,channels,h,w],"values":values}))
}

/// Reframe the actual camera observation into the exact native layout crop.
/// Both aspect fits are integer and centrally registered. The unobserved
/// native exterior is transparent, not replicated or stretched into a scene.
fn physical_foundation_media(view:&Value,w:usize,h:usize,cw:usize,ch:usize,channels:usize,b:&mut Budget<'_>)->Result<(Value,[usize;4])>{
    let (u,v)=(axis(&view["width"],w)?,axis(&view["height"],h)?);
    let raw=bytes(operative::field(view,"rgba")?,u*v*4)?;
    let fit=global_reference::fit(cw,ch,u,v)?;let native=global_reference::fit(cw,ch,w,h)?;
    if view["fitted"]!=json!(fit)||view["projectionSha256"]!=global_reference::sha(&raw){return Err("E_INTEGRITY: exact native physical foundation projection".into());}
    let [left,top,fw,fh]=fit;let [dx,dy,dw,dh]=native;
    let mut cropped=Vec::with_capacity(fw*fh*4);
    for y in top..top+fh{b.check()?;cropped.extend_from_slice(&raw[(y*u+left)*4..(y*u+left+fw)*4]);}
    let observed=artwork_overview_pixels(&cropped,fw,fh,dw,dh,channels,b)?;
    let values=observed["values"].as_array().ok_or("E_SHAPE: native physical foundation media")?;
    let n=w*h;let count=dw*dh;
    let mut media=vec![json!(-1.);n*channels];
    b.charge((n as u64).checked_mul(channels as u64*12).ok_or("E_LIMIT: physical foundation mapping")?,0)?;
    for k in 0..channels{for y in 0..dh{
        b.check()?;let dst=k*n+(dy+y)*w+dx;let src=k*count+y*dw;
        media[dst..dst+dw].clone_from_slice(&values[src..src+dw]);
    }}
    Ok((json!({"shape":[1,channels,h,w],"values":media}),native))
}

fn luminance(pixel:&[u8])->f64{
    (0.2126*pixel[0]as f64+0.7152*pixel[1]as f64+0.0722*pixel[2]as f64)/255.
}

fn observed_luminance(pixel:&[u8],center:f64)->f64{
    match pixel[3]{
        0=>center,
        255=>luminance(pixel),
        alpha=>center+(luminance(pixel)-center)*f64::from(alpha)/255.,
    }
}

fn refined_detail(parent:&[u8],w:usize,h:usize,i:usize,channel:usize,
                  proposed:impl Fn(usize)->Result<f64>,value:f64,prediction:f64)->Result<f64>{
    let (u,z)=(i%w,i/w);
    let mut mean=0.;let mut old=0.;let mut support=0.;
    let kernel=[(-2isize,1.),(-1,4.),(0,6.),(1,4.),(2,1.)];
    for (dy,wy) in kernel{
        for (dx,wx) in kernel{
            let j=(z as isize+dy).clamp(0,h as isize-1)as usize*w+(u as isize+dx).clamp(0,w as isize-1)as usize;
            let alpha=parent[4*j+3];
            if alpha==0{continue;}
            let opacity=f64::from(alpha)/255.;
            let gaussian=wy*wx;
            support+=gaussian/256.*opacity;
            mean+=(gaussian*(proposed(j)?.clamp(-1.,1.)+1.)*127.5/256.)*opacity;
            old+=(gaussian*f64::from(parent[4*j+channel])/256.)*opacity;
        }
    }
    // A visible center always supplies non-zero support, even when it is
    // the only visible pixel. The normalized opaque kernel remains exact.
    if support==0.{return Err("E_INTEGRITY: visible detail has no parent coverage".into())}
    Ok((value-mean/support)-(f64::from(parent[4*i+channel])-old/support)+prediction)
}

/// Reconcile measured per-Character appearance inside explicitly bound
/// visible subject support, including interacting/overlapping poses.
/// This is an actual optional numerical operator, not identity inference:
/// no guessed placement, global palette application or invented masks.
fn reconcile_artwork_subjects(q:&Value,w:usize,h:usize,b:&mut Budget<'_>)->Result<Value>{
    use sha2::Digest as _;
    let n=w.checked_mul(h).ok_or("E_LIMIT: Artwork composition cells")?;
    let raw=bytes(operative::field(q,"rgba")?,n.checked_mul(4).ok_or("E_LIMIT: Artwork composition bytes")?)?;
    let mut output=raw.clone();
    let characters=q["artworkConstruction"]["characters"].as_array().ok_or("E_TYPE: Artwork subjects")?;
    let scene=&q["artworkConstruction"]["scene"];
    let mut bounds=Vec::new();
    for row in characters{
        b.check()?;let id=operative::field(row,"id")?;
        bounds.push(scene_review::subject_bounds(scene,id,b)?);
    }
    let swatches=if subject_support::intersections(&bounds){
        theme_raster::subject_swatches(&q["artworkConstruction"],&q["knowledge"],b)?
    }else{Vec::new()};
    let mut receipts=Vec::new();
    for (index,row) in characters.iter().enumerate(){
        b.check()?;let id=operative::field(row,"id")?;
        let Some(box_) = bounds[index] else {receipts.push(json!({"identity":id,"state":"unlocalized"}));continue;};
        if row["appearance"].is_null(){receipts.push(json!({"identity":id,"state":"no-measured-appearance","bounds":box_}));continue;}
        if row["appearance"]["identity"].as_str()!=Some(id){return Err("E_INTEGRITY: Artwork subject and acquired appearance identity disagree".into());}
        let support=subject_support::visible(id,index,&bounds,&swatches,&raw,w,h,b)?.ok_or("E_INTEGRITY: bound subject disappeared")?;
        let [x,y,right,bottom]=support.bounds;let (u,v)=(right-x,bottom-y);
        if u<2||v<2||support.visible_count()==0{
            receipts.push(json!({"identity":id,"state":"unresolved-raster-support","bounds":box_,
                "unassignedOverlapPixels":support.overlap-support.observed_overlap}));continue;
        }
        let area=u*v;
        b.charge((area as u64).checked_mul(64).ok_or("E_LIMIT: Artwork regional reconciliation")?,0)?;
        let mut values=Vec::with_capacity(area*4);
        let mut straight=Vec::with_capacity(area*4);
        for c in 0..4{for yy in y..bottom{b.check()?;for xx in x..right{
            let pixel=&raw[4*(yy*w+xx)..4*(yy*w+xx)+4];
            let value=source_value(pixel,c);
            straight.push(json!(value));
            // Match the independent scene observer's neutral matte for
            // spatial correspondence, while applying proposed corrections
            // to actual straight RGB and preserving original alpha.
            values.push(json!(if c<3{value*f32::from(pixel[3])/255.}else{value}));
        }}}
        let source=json!({"shape":[1,4,v,u],"values":values});
        let mut proposed=json!({"shape":[1,4,v,u],"values":straight});
        let model=json!({"model":row["appearance"],"strength":1});
        let constrained=crate::knowledge_appearance::constrain_context_masked(&source,&mut proposed,&model,&q["knowledge"],&q["artworkConstruction"],support.mask.as_deref(),b);
        let cooperation=match constrained{
            Ok(receipt)=>receipt,
            Err(e) if e.to_string().starts_with("E_INCONCLUSIVE:")=>{
                receipts.push(json!({"identity":id,"state":"no-reciprocal-appearance-support","bounds":box_}));continue;
            },
            Err(e)=>return Err(e),
        };
        let p=proposed["values"].as_array().filter(|v|v.len()==area*4).ok_or("E_SHAPE: Artwork regional appearance output")?;
        let distance= support.distance(b)?;
        let mut changed=0u64;
        for yy in 0..v{b.check()?;for xx in 0..u{
            let i=yy*u+xx;let at=4*((y+yy)*w+x+xx);
            if raw[at+3]==0||!support.allows(i){continue;}
            let edge=xx.min(u-1-xx).min(yy.min(v-1-yy))
                .min(distance.as_ref().map_or(usize::MAX,|d|d[i].saturating_sub(1)));
            let feather=(u.min(v)/12).max(1);
            let gain=(edge as f64/feather as f64).min(1.0);
            let mut actual=false;
            for c in 0..3{
                let target=(sample(&p[c*area+i])?.clamp(-1.,1.)+1.)*127.5;
                let old=f64::from(raw[at+c]);
                let value=(old+(target-old)*gain).round().clamp(0.,255.)as u8;
                actual|=value!=raw[at+c];output[at+c]=value;
            }
            if actual{changed+=1;}
        }}
        receipts.push(json!({"identity":id,"state":if support.mask.is_some(){"partially-visible-appearance-proposal"}else{"observed-regional-appearance-proposal"},
            "bounds":box_,"changedPixels":changed,"exclusiveVisiblePixels":support.exclusive,
            "observedOverlapPixels":support.observed_overlap,"unassignedOverlapPixels":support.overlap-support.observed_overlap,
            "styleCooperation":cooperation}));
    }
    b.charge((n as u64).checked_mul(8).ok_or("E_LIMIT: Artwork regional response")?,0)?;
    let hex=b"0123456789abcdef";let mut encoded=String::with_capacity(n*8);
    for v in &output{encoded.push(hex[(v>>4)as usize]as char);encoded.push(hex[(v&15)as usize]as char);}
    Ok(json!({"schema":"asterion.artwork-subject-reconciliation/1","width":w,"height":h,"rgba":encoded,
        "sourceRasterSha256":format!("{:x}",Sha256::digest(&raw)),"candidateRasterSha256":format!("{:x}",Sha256::digest(&output)),
        "subjects":receipts,"canonicalIdentityEstablished":false,"qualityAccepted":false}))
}

impl NativeSession{
    pub(super) fn canvas_program(&self,op:&str,b:&mut Budget<'_>)->Result<Value>{
        let id=self.source.reader.manifest().manifest.exports.get(op).ok_or("E_INCOMPLETE: signed image operation")?.object.to_string();
        let m=self.source.record("mechanisms",&id,b)?.ok_or("E_INCOMPLETE: image mechanism")?;
        if m["payload"]["acquisitionState"]!="trained_candidate"{return Err("E_UNAVAILABLE: need an acquired image head".into())}
        let pid=operative::field(&m["payload"],"program")?;
        let mut p=self.source.record("objects",pid,b)?.ok_or("E_INCOMPLETE: image graph")?;
        Ok(p["payload"].take())
    }
    /// Encode exact authorized reviewed original windows through the accepted
    /// frozen codec. Both independent evaluation and new reference-conditioned
    /// Create use this same immutable source path, never caller supplied features.
    fn localizer_courses(&self,codec:&str,encoder:&str,role:&str,sources:&[Value],w:usize,h:usize,channels:usize,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Vec<Value>>{
            let mut evidence=Vec::new();let mut resident=0u64;
            for entry in sources{
                b.branch()?;let input=&entry["input"];
                if input["state"]!="observed_input"||input["receiverUnchanged"]!=true{return Err("E_EVIDENCE: actual separately imported query-only original".into());}
                let mut query=json!({"operation":"resourceInfo","id":input["object"]});
                for k in ["namespace","revision","lease","lease_epoch","generation","selector"]{query[k]=input.get(k).ok_or("E_PERMISSION: exact imported original query handle")?.clone();}
                let info=self.query_metered_retained(&query,b,cancel.clone(),"local")?.get("info").cloned().ok_or("E_EVIDENCE: actual imported original resource")?;
                let meta=&info["provenance"]["receipt"];let original=operative::field(&info,"sha256")?;
                if info["sha256"]!=input["sha256"]||info["size"]!=input["size"]||info["mime"]!=input["mime"]||meta["contract"]!="asterion.nexus-corpus/1"||
                    meta["originalSha256"]!=original||meta["purpose"]!="library_read"||meta["snapshotId"]!=entry["snapshotId"]||meta["snapshotRevision"]!=entry["snapshotRevision"]||
                    info["provenance"]["claimsCanonicalTruth"]!=false||meta["metadata"]["knowledgeStatus"]!="exact-source-and-digest-bound"{
                    return Err("E_EVIDENCE: exact authorized independent read-only original and snapshot metadata".into());
                }
                let format=match info["mime"].as_str(){Some("image/png")=>"png",Some("image/jpeg")=>"jpeg",Some("image/webp")=>"webp",Some("image/gif")=>"gif",Some("image/tiff")=>"tiff",Some("image/bmp"|"image/x-ms-bmp")=>"bmp",_=>return Err("E_UNSUPPORTED: actual reviewed original image codec".into())};
                let origin:[usize;2]=serde_json::from_value(entry["origin"].clone())?;
                query["operation"]=json!("conditionImage");query["codec"]=json!(format);query["mode"]=json!("native-source-window");
                query["origin"]=json!(origin);query["conditioningChannels"]=json!(channels);query["conditioningExtent"]=json!([w,h]);query["fullSamplePrecision"]=json!(true);
                query["maximumSourceBytes"]=info["size"].clone();query["maximumPixels"]=entry["maximumPixels"].clone();
                let mut observed=self.query_metered_retained(&query,b,cancel.clone(),"local")?;
                let native=&observed["native"];let condition=&native["conditioning"];
                let extent=[axis(&native["width"],i32::MAX as usize)?,axis(&native["height"],i32::MAX as usize)?];
                let [vw,vh]:[usize;2]=serde_json::from_value(condition["validExtent"].clone())?;
                if observed["sourceSha256"]!=original||condition["origin"]!=json!(origin)||condition["extent"]!=json!([w,h])||
                    condition["padding"]!="zero-conditioning-outside-canvas"||vw==0||vh==0||vw>w||vh>h||
                    native["originalResourcePreserved"]!=true||native["presentationOrientationApplied"]!=true{
                    return Err("E_EVIDENCE: actual native-resolution independent original window".into());
                }
                let observation=json!({"sha256":original,"nativeWindowPreserved":true,"artworkScale":"detail",
                    "window":{"sourceShape":[channels,extent[1],extent[0]],"start":[0,origin[1],origin[0]],"validExtent":[channels,vh,vw],"coordinateSystem":"original-source-index"}});
                let raw=observed["pixels"].take();let media=crate::native_kernels::tensor_for(&raw,&Value::Null)?;
                let area=w.checked_mul(h).ok_or("E_LIMIT: localizer evaluator image grid")?;
                if media.shape!=[1,channels,h,w]{return Err("E_SHAPE: exact evaluator codec input".into());}
                let mut validity=vec![0f32;channels*area];for c in 0..channels{for y in 0..vh{
                    validity[c*area+y*w..c*area+y*w+vw].fill(1.);
                }}
                let valid=crate::owned_inference::Tensor::new(media.shape.clone(),validity)?;
                let mut encoded=self.invoke_metered(&json!({"operation":encoder,"inputs":{"media":raw}}),b,cancel.clone())?;
                self.check_output_retention(&encoded["dependencies"],"local",&cancel)?;
                if encoded["namespace"]!=self.source.namespace()||encoded["revision"]!=self.source.revision(){return Err("E_STALE: evaluator acquired codec changed".into());}
                let latent=crate::native_kernels::tensor_for(&encoded["result"]["outputs"]["latent"].take(),&Value::Null)?;
                let groups=crate::owned_artwork_corpus::subject_localizer::source_group_keys(meta,original)?;
                let admission=json!({"sampleDigest":operative::digest_metered("localizer-reviewed-readonly-source/1",&json!({"source":meta,"window":observation["window"]}),&mut |n|b.charge(n,0))?,
                    "groups":groups,"evidence":[original],"rightsReceipt":input["lease"],"partition":role,"corpus":meta["snapshotId"],"ordinal":entry["ordinal"]});
                if let Some(course)=crate::owned_artwork_corpus::subject_localizer_review_course(codec,original,meta,&observation,&admission,&media,&valid,&latent,b)?{
                    let bytes=crate::native_program::value_bytes(&course,b.limits.memory_bytes,0)?;
                    resident=resident.checked_add(bytes).filter(|v|*v<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: actual independent reviewed localizer course residency")?;
                    evidence.push(course);
                }
            }
        Ok(evidence)
    }
    pub(super) fn canvas(&self,q:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        // Static scene storage belongs only to the actual consecutive native
        // physical detail windows, not to unrelated production/review work.
        if q.get("artworkPhysicalDetail").is_none(){*self.artwork_physical_detail_cache.borrow_mut()=None;}

        let manifest=&self.source.reader.manifest().manifest;
        if !self.compute||self.output_only||self.source.reader.authority()!=AuthorityState::Authorized||
            q["expected"]!=self.source.revision()||!manifest.dependencies.is_empty()||
            !matches!(manifest.profile,Some(Profile::Executable(1|2))){
            return Err("E_PERMISSION: current self-contained signed image intelligence required".into())
        }
        if q["mode"]=="methodologyProcedureObserve"{
            let source=q["source"].as_str().ok_or("E_TYPE: exact Methodology source")?;
            // This is a task-state computation, not a new Knowledge
            // authority. The host reopened the exact selected K02.
            let result=crate::native_program::methodology_procedure::plan(source,&q["intent"],&q["facts"],&q["completed"],b)?;
            b.output(&result)?;return Ok(result)
        }
        let studio=q["artworkStudio"]==true;
        if studio&&!matches!(manifest.profile,Some(Profile::Executable(1|2))){return Err("E_SCOPE: Artwork studio requires a signed image executable".into())}
        let mut choices=manifest.exports.keys().filter_map(|s|s.strip_prefix("owned/")?.strip_suffix("/flow-source"));
        let first=choices.next().ok_or("E_UNAVAILABLE: missing acquired regional flow")?;
        let label=if studio{
            let requested=q.get("artworkHead").and_then(Value::as_str);
            let transport=q["maximumWireBytes"].as_u64().unwrap_or(b.limits.output_bytes).min(b.limits.output_bytes);
            let target=q.get("artworkTarget").map(|v|->Result<(u64,u64)>{
                let dims=v.as_array().filter(|v|v.len()==2).ok_or("E_SHAPE: Artwork frame selection")?;
                let (w,h)=(axis(&dims[0],(i32::MAX as usize-1)/4)? as u64,axis(&dims[1],i32::MAX as usize)? as u64);
                // Global frame coordinates do not allocate a whole-image
                // tensor. Native tiles and the host's measured storage and
                // scanline grants bound the actual work instead.
                if w.checked_mul(h).and_then(|v|v.checked_mul(4)).is_none_or(|v|v>i64::MAX as u64){return Err("E_LIMIT: Artwork frame byte address".into())}
                Ok((w,h))
            }).transpose()?;
            if target.is_some()&&q["mode"]!="inspect"{return Err("E_SCOPE: Artwork target only selects a native head".into())}
            let mut selected=None::<(&str,u64,u64,u64)>;
            for choice in std::iter::once(first).chain(choices){
                b.check()?;
                if requested.is_some_and(|id|id!=choice){continue;}
                let size=self.canvas_program(&format!("owned/{choice}/source-encode"),b);
                let Ok(size)=size else{if requested.is_some(){return Err("E_UNAVAILABLE: selected Artwork head".into())}else{continue}};
                let Ok([channels,h,w])=extent(&size["inputs"]["media"]["shape"])else{continue};
                let Ok(flow)=self.canvas_program(&format!("owned/{choice}/flow-source"),b)else{continue};
                let i=&flow["field"]["inputs"];
                let Ok([lc,lh,lw])=extent(&i["state"]["shape"])else{continue};
                let Ok(slots)=axis(&i["native"]["shape"][1],65536)else{continue};
                let Ok(dim)=axis(&i["native"]["shape"][2],65536)else{continue};
                let pixels=w as u64*h as u64;
                let latent=lc as u64*lh as u64*lw as u64;
                let reserve=pixels*channels as u64*240+latent*192+slots as u64*dim as u64*192+1048576;
                // Tile size follows the actual signed grid, current native
                // working set and host transport envelope, not a demo extent.
                if !matches!(channels,3|4)||w.min(h)<8||pixels*8+65536>transport||reserve>self.available_memory()?.min(b.limits.memory_bytes){continue;}
                // Choose by the actually visible, undistorted composition
                // extent for the requested aspect, then latent capacity.
                let visible=target.map_or(pixels,|(fw,fh)|{
                    let (u,v)=(w as u64,h as u64);
                    if u*fh>v*fw { v*(v*fw/fh).max(1) } else { u*(u*fh/fw).max(1) }
                });
                if selected.is_none_or(|(id,area,cells,full)|(visible,latent,pixels,std::cmp::Reverse(choice))>(area,cells,full,std::cmp::Reverse(id))){
                    selected=Some((choice,visible,latent,pixels));
                }
            }
            selected.ok_or("E_RESOURCE_EXHAUSTED: no acquired Artwork head fits the actual working memory and transport")?.0
        }else{
            if choices.next().is_some(){return Err("E_AMBIGUOUS: regional image head".into())}
            first
        };
        let op=|name:&str|format!("owned/{label}/{name}");
        let [channels,h,w]=extent(&self.canvas_program(&op("source-encode"),b)?["inputs"]["media"]["shape"])?;
        let flow=self.canvas_program(&op("flow-source"),b)?;
        let inputs=&flow["field"]["inputs"];
        let [lc,lh,lw]=extent(&inputs["state"]["shape"])?;
        let slots=axis(&inputs["native"]["shape"][1],65536)?;
        let dim=axis(&inputs["native"]["shape"][2],65536)?;
        let source_lattice_available=channels==4&&inputs["source"]["shape"]==inputs["state"]["shape"]&&flow["field"]["outputs"]["velocity"].is_string();
        let regional_steps=flow["integration"]["steps"].as_u64().ok_or("E_TYPE: image integration steps")?;
        let regional_max=flow["integration"]["maximumSteps"].as_u64().ok_or("E_TYPE: image integration allowance")?;
        // A regular production caller can inspect the exact optional
        // flow roster without materializing any learned weights. Only
        // common identities can be applied across both native flow heads.
        let specialist_catalog=if studio&&q["mode"]=="inspect"&&q["artworkSpecialistCatalog"]==true{
            let ordinary=self.canvas_program(&op("flow"),b)?;
            let roster=|program:&Value|->Result<BTreeSet<String>>{
                program["field"]["nodes"].as_array().ok_or("E_MODEL: actual Artwork flow nodes")?.iter()
                    .filter_map(|row|row["attrs"].get("optionalSpecialist"))
                    .map(|v|v.as_str().map(str::to_owned).ok_or_else(||"E_TYPE: optional Artwork specialist identity".into())).collect()
            };
            let shared=roster(&flow)?.intersection(&roster(&ordinary)?).cloned().collect::<BTreeSet<_>>();
            if shared.is_empty(){Value::Null}else{
                let context=self.canvas_program(&op("context"),b)?;
                let source_policy=&context["artworkCorpusFlowProjection"]["selfSupervision"];
                // These identities are admitted by exact immutable numeric
                // curriculum markers, not inferred from names or arity.
                let hierarchy=[
                    ("globalSceneGrid",crate::owned_artwork_corpus::scene_grid::POLICY,crate::owned_artwork_corpus::scene_grid::ID),
                    ("hierarchicalCoarseVelocity",crate::owned_artwork_corpus::coarse_velocity::POLICY,crate::owned_artwork_corpus::coarse_velocity::ID),
                    ("hierarchicalFineVelocity",crate::owned_artwork_corpus::fine_velocity::POLICY,crate::owned_artwork_corpus::fine_velocity::ID)
                ].into_iter().filter_map(|(key,policy,id)|if source_policy[key]==policy&&shared.contains(id){Some(id)}else{None}).collect::<BTreeSet<_>>();
                let working=self.available_memory()?.min(b.limits.memory_bytes)/2;
                let mut heads=serde_json::Map::new();let mut hierarchy_heads=serde_json::Map::new();let mut hierarchy_deferred=false;
                for (name,program) in [("flow",&ordinary),("flow-source",&flow)]{
                    let mut numeric=crate::owned_inference::Budget::new(working,b.limits.work.saturating_sub(b.work));
                    let (base_graph,base)=crate::owned_inference::route_specialists(&program["field"],&json!([]),&mut numeric,b.cancellation())?;
                    heads.insert(name.to_owned(),json!({"totalParameterElements":base["totalParameterElements"],
                        "baseParameterElements":base["activeParameterElements"]}));
                    if hierarchy.len()>=2&&!hierarchy_deferred{
                        let qualified=numeric.with_live_scope(|numeric|->Result<Value>{
                            let (composed,route)=crate::owned_inference::route_specialists(&program["field"],&json!(hierarchy),numeric,b.cancellation())?;
                            let base_cost=crate::owned_inference::flow_route_resources(&base_graph,numeric,b.cancellation())?;
                            let group_cost=crate::owned_inference::flow_route_resources(&composed,numeric,b.cancellation())?;
                            Ok(json!({"activeParameterElements":route["activeParameterElements"],"activeNodes":route["activeNodes"],
                                "baseResources":base_cost,"composedResources":group_cost}))
                        });
                        match qualified{
                            Ok(actual)=>{hierarchy_heads.insert(name.to_owned(),actual);},
                            Err(err) if err.to_string().contains("E_RESOURCE_EXHAUSTED")=>{hierarchy_deferred=true;},
                            Err(err)=>return Err(err),
                        }
                    }
                    b.charge(numeric.work,0)?;
                }
                let mut catalog=json!({"schema":"asterion.artwork-specialist-catalog/1","shared":shared,"heads":heads,
                    "availableWorkingBytes":working,"competenceVerified":false});
                if hierarchy.len()>=2{
                    if hierarchy_deferred{catalog["hierarchyStatus"]=json!("inspection-resource-deferred");catalog["hierarchyIdentities"]=json!(hierarchy);}
                    else{
                        let (storage,writes)=self.inference_scratch.as_ref().map_or((0,0),|grant|grant.declared_limits());
                        let writes=writes.min(b.limits.output_bytes.saturating_sub(b.output_bytes));
                        catalog["hierarchy"]=json!({"schema":"asterion.artwork-acquired-scene-hierarchy-route/1","identities":hierarchy,"heads":hierarchy_heads,
                            "scratchStorageGrantBytes":storage,"scratchWriteGrantBytes":writes,"measuredDeviceExecution":false,"competenceVerified":false});
                    }
                }
                catalog
            }
        }else{Value::Null};
        drop(flow);
        let artwork=ArtworkPhase::parse(q)?;
        let matched_style=q["artworkStyleDetail"]==crate::visual_lift::MATCHED;
        if q.get("artworkStyleDetail").is_some()&&(!matched_style||!studio||artwork.is_none()){return Err("E_SCOPE: actual K04 coarse-matched detail protocol".into());}
        // An auxiliary signed K04 study supplies only source-derived
        // coarse residuals. It must not enter the ordinary palette/geometry
        // transfer chain or replace the selected authored Style grammar.
        let subordinate_style=q.get("artworkSubordinateStyleLaw");
        if let Some(law)=subordinate_style{
            let attachment=&q["artworkConstruction"]["subordinateStyleAuthority"];
            let authority=&q["artworkConstruction"]["styleAuthority"];
            let field=law.pointer("/structure/field").and_then(Value::as_object).ok_or("E_TYPE: subordinate style detail field")?;
            if !matched_style||law["scope"]!="native-coarse-residual-detail-only"||attachment["scope"]!=law["scope"]||
                law["profile"]!="K04"||authority["profile"]!="K04"||law["sourceAuthority"]!=*authority||
                attachment["authority"]!=*authority||law["namespace"]==authority["namespace"]||
                law.get("model").is_some()||field.is_empty()||field.keys().any(|k|k!="lift"&&k!="chroma_lift")||
                ["profile","namespace","revision","sha256","manifestChunk"].iter().any(|k|law[*k]!=attachment["subordinate"][*k]){
                return Err("E_SCOPE: exact selected style authority and subordinate detail law required".into());
            }
        }

        let correction=q["artworkCorrection"]==true;
        if correction&&(!studio||artwork.is_some()||q["mode"]!="refine"){return Err("E_SCOPE: Artwork correction requires an exact source-conditioned refinement".into());}
        let creative_coverage=match q.get("artworkCompositor"){
            None=>false,
            Some(Value::String(name)) if name=="coverage-native/2"&&studio&&artwork.is_some()=>true,
            _=>return Err("E_SCOPE: exact Artwork creative compositor protocol".into()),
        };
        if artwork.is_some() && (!matches!(manifest.profile,Some(Profile::Executable(1|2))) ||
            !matches!(q["mode"].as_str(),Some("layout"|"refine"))) {
            return Err("E_SCOPE: Artwork passes require native image production".into());
        }
        if artwork.is_some() && ((artwork==Some(ArtworkPhase::Foundation)) != (q["mode"]=="layout")){
            return Err("E_SCOPE: Artwork pass parent".into());
        }
        let steps=q.get("artworkSteps").map(|v|v.as_u64().filter(|n|*n>0&&*n<=regional_max)
            .ok_or("E_RESOURCE_EXHAUSTED: signed image integration allowance")).transpose()?;
        if steps.is_some()&&artwork.is_none(){return Err("E_SCOPE: Artwork steps need a production phase".into())}
        if !matches!(channels,3|4)||w.min(h)<8||!studio&&(w*h>65536||lc*lh*lw>1048576||dim*slots>1048576){
            return Err("E_CAPACITY: regional flow needs a usable 8+ pixel learned grid and bounded working set".into())
        }
        let texture_requested=q["artworkTextureCodec"]==true;
        let complete_direction=q["artworkCompleteDirection"]==literal_direction::SCHEMA;
        if q.get("artworkCompleteDirection").is_some()&&(!complete_direction||!studio||artwork.is_none()||correction||texture_requested||
            q["artworkAnalyticFoundation"]==true||q["artworkLattice"]["kind"]=="decode"||q["artworkParentStructure"]["kind"]=="encode"||q["artworkParentStructure"]["kind"]=="overview-encode"){
            return Err("E_SCOPE: complete literal Artwork direction belongs to actual acquired image flow".into())
        }
        use crate::owned_artwork_corpus::stochastic_detail as independent_detail;
        let independent_requested=q["artworkIndependentDetailFlow"]==independent_detail::POLICY;
        let independent_config=if studio&&(q["mode"]=="inspect"||independent_requested)&&manifest.exports.contains_key(&op("detail-flow")){
            let program=self.canvas_program(&op("detail-flow"),b)?;
            let declared=&program["artworkIndependentDetailFlow"];
            if declared["schema"]!=independent_detail::POLICY||program["field"]["inputs"]["latent"]["shape"]!=json!([1,lc,lh,lw])||
                declared["state"]!=program["field"]["inputs"]["state"]["shape"]||program["field"]["outputs"]["velocity"].as_str().is_none(){return Err("E_INTEGRITY: actual signed independent detail flow".into());}
            let state=crate::owned_inference::integers(&declared["state"])?;
            let f=usize::try_from(declared["pixelCell"].as_u64().ok_or("E_MODEL: actual detail flow pixel cell")?)?;
            let sub=usize::try_from(declared["subcell"].as_u64().ok_or("E_MODEL: actual detail flow subcell")?)?;
            Some((declared.clone(),independent_detail::geometry(&[1,channels,h,w],&state,&[1,lc,lh,lw],f,sub)?))
        }else{None};
        if q.get("artworkIndependentDetailFlow").is_some()&&(!independent_requested||independent_config.is_none()||texture_requested||correction||
            !creative_coverage||!matches!(artwork,Some(ArtworkPhase::Foundation|ArtworkPhase::FineConstruction))||q["artworkLattice"]["kind"]=="velocity"){
            return Err("E_SCOPE: actual independent detail production candidate".into());
        }

        let latent_detail_requested=q["artworkLatentDetail"]==crate::owned_artwork_corpus::latent_detail::POLICY;
        let latent_detail_available=if studio&&(q["mode"]=="inspect"||latent_detail_requested)&&manifest.exports.contains_key(&op("latent-detail")){
            let graph=self.canvas_program(&op("latent-detail"),b)?;
            graph["artworkLatentDetail"]==crate::owned_artwork_corpus::latent_detail::POLICY&&
                graph["inputs"]["latent"]["shape"]==json!([1,lc,lh,lw])&&graph["inputs"]["base"]["shape"]==json!([1,channels,h,w])&&
                graph["inputs"].as_object().is_some_and(|r|r.len()==2)&&graph["outputs"]["media"].is_string()
        }else{false};
        if q.get("artworkLatentDetail").is_some()&&(!latent_detail_requested||!latent_detail_available||!creative_coverage||texture_requested||correction||artwork.is_none()||q["artworkLattice"]["kind"]=="velocity"){
            return Err("E_SCOPE: actual enrolled latent detail decoder".into());
        }
        let physical_packed_requested=q["artworkPhysicalDetail"]["packedResidual"]==physical_packed::SCHEMA;
        if q["artworkPhysicalDetail"].get("packedResidual").is_some()&&!physical_packed_requested{return Err("E_SCOPE: actual packed physical detail protocol".into());}
        let texture_scale=if studio&&(q["mode"]=="inspect"||texture_requested||physical_packed_requested){
            let encode=self.canvas_program(&op("source-encode"),b)?;
            let decode=self.canvas_program(&op("decode"),b)?;
            let curriculum=&encode["artworkTextureCurriculum"];
            if curriculum.is_object()&&curriculum==&decode["artworkTextureCurriculum"]{
                curriculum["scale"].as_u64().filter(|v|*v>=2&&*v<=h.min(w)as u64)
            }else{None}
        }else{None};
        let texture_available=texture_scale.is_some();
        let packed_requested=q["artworkTexturePacked"]==true;
        let trained_texture=q["artworkTrainedTextureInput"]==crate::native_artwork_texture::SERVING;
        if q.get("artworkTrainedTextureInput").is_some()&&(!trained_texture||(!packed_requested&&!physical_packed_requested)){
            return Err("E_SCOPE: actual trained packed texture input".into());
        }
        let mut packed_catalog=Value::Null;let mut packed_base_phase=1usize;
        let packed_available=if texture_available&&(q["mode"]=="inspect"||packed_requested||physical_packed_requested)&&manifest.exports.contains_key(&op("texture-detail")){
            match self.canvas_program(&op("texture-detail"),b){
                Ok(graph)=>{
                    let valid=graph["artworkDetailPacking"]["schema"]=="asterion.artwork-packed-detail/1"&&
                        graph["inputs"]["media"]["shape"]==json!([1,channels,h,w])&&graph["outputs"]["media"].is_string()&&graph["outputs"]["residual"].is_string();
                    if valid{
                        let levels=graph["artworkDetailPacking"]["levels"].as_array().ok_or("E_MODEL: actual signed packed levels")?;
                        let gcd=|mut x:usize,mut y:usize|{while y!=0{let z=x%y;x=y;y=z;}x};
                        let mut phase=1usize;
                        for row in levels{
                            let factor=usize::try_from(row["factor"].as_u64().filter(|v|*v>=2).ok_or("E_MODEL: signed packed base factor")?)?;
                            phase=match (phase/gcd(phase,factor)).checked_mul(factor){Some(v) if v<=w.min(h)=>v,_=>{phase=1;break}};
                        }
                        packed_base_phase=phase;
                    }
                    if valid&&q["mode"]=="inspect"&&(q["artworkSpecialistCatalog"]==true||q["artworkPackedSpecialistCatalog"]==true)&&graph["artworkDetailPacking"]["deepSpecialists"].is_array(){
                        let bytes=self.available_memory()?.min(b.limits.memory_bytes)/2;
                        let mut numeric=crate::owned_inference::Budget::new(bytes,b.limits.work.saturating_sub(b.work));
                        let (_,base)=crate::owned_inference::route_specialists(&graph,&json!([]),&mut numeric,b.cancellation())?;
                        b.charge(numeric.work,0)?;
                        let packing=&graph["artworkDetailPacking"];
                        let base_factors=packing["levels"].as_array().ok_or("E_MODEL: actual signed packed base levels")?.iter()
                            .map(|r|r["factor"].as_u64().filter(|v|*v>=2&&*v<=i32::MAX as u64).ok_or("E_MODEL: signed packed base factor"))
                            .collect::<std::result::Result<Vec<_>,_>>()?;
                        let mut specialist_factors=serde_json::Map::new();
                        for row in packing["deepSpecialists"].as_array().ok_or("E_MODEL: actual packed deep specialist factors")?{
                            let id=operative::field(row,"id")?;
                            let factor=row["factor"].as_u64().filter(|v|*v>=2&&*v<=i32::MAX as u64).ok_or("E_MODEL: signed packed specialist factor")?;
                            if specialist_factors.insert(id.to_owned(),json!(factor)).is_some(){return Err("E_MODEL: repeated signed packed specialist factor".into());}
                        }
                        let declared:BTreeSet<String>=serde_json::from_value(base["declared"].clone())?;
                        if specialist_factors.keys().cloned().collect::<BTreeSet<_>>()!=declared{return Err("E_MODEL: exact packed specialist lattice roster".into());}
                        packed_catalog=json!({"schema":"asterion.artwork-packed-specialist-catalog/1","declared":base["declared"],
                            "baseFactors":base_factors,"specialistFactors":specialist_factors,"grid":[w,h],
                            "totalParameterElements":base["totalParameterElements"],"baseParameterElements":base["activeParameterElements"],
                            "availableWorkingBytes":bytes,"competenceVerified":false});
                    }
                    valid
                },
                Err(error) if !packed_requested&&error.to_string().starts_with("E_UNAVAILABLE")=>false,
                Err(error)=>return Err(error)
            }
        }else{false};
        if trained_texture&&packed_available{
            let scale=texture_scale.ok_or("E_MODEL: actual signed texture reduction")? as usize;
            let(mut a,mut z)=(packed_base_phase,scale);while z!=0{let n=a%z;a=z;z=n;}
            packed_base_phase=(packed_base_phase/a).checked_mul(scale).filter(|v|*v<=w.min(h)).ok_or("E_RESOURCE_EXHAUSTED: actual trained texture grid phase")?;
        }
        let packed_selection=q.get("artworkTextureSpecialists");
        if packed_selection.is_some()&&!packed_requested{return Err("E_SCOPE: packed Artwork specialist selection requires acquired packed enhancement".into());}
        if packed_requested&&(!texture_requested||!packed_available){return Err("E_UNAVAILABLE: acquired packed Artwork detail specialist".into());}
        if texture_requested&&(!texture_available||!creative_coverage||correction||!matches!(artwork,Some(ArtworkPhase::Enhancement|ArtworkPhase::FineConstruction))||q["mode"]!="refine"||q.get("artworkOverview").is_some()){
            return Err("E_SCOPE: acquired same-original Artwork texture codec requires a creative enhancement window".into());
        }
        let mut config=json!({"width":w,"height":h,"channels":channels,"latent":[lw,lh],"revision":self.source.revision(),
            "nativeRefinement":REFINEMENT,"artworkDefaultSteps":regional_steps,"artworkMaximumSteps":regional_max,"reviewResources":{"schema":"asterion.canvas-review-resources/1",
                "maximumWorkingBytes":self.available_memory()?.min(b.limits.memory_bytes)/2,
                "maximumWork":b.limits.work.saturating_sub(b.work)/2,
                "fixedBytes":scene_review::FIXED_BYTES,"sceneBytesPerPixel":scene_review::SCENE_PIXEL_BYTES,
                "sceneBytesPerItem":scene_review::SCENE_ITEM_BYTES,"rasterBytesPerPixel":scene_review::RASTER_PIXEL_BYTES,
                "sceneBaseWorkPerPixel":512,"scenePartWorkPerPixel":256,"sceneLinkWorkPerPixel":32}});
        if studio{
            config["artworkHead"]=json!(label);
            config["artworkIdentityGlobalComposition"]=json!(IDENTITY_GLOBAL_COMPOSITION);
            config["artworkPhysicalGlobalComposition"]=json!(PHYSICAL_GLOBAL_COMPOSITION);
            if q["mode"]=="inspect"&&q["artworkSubjectLocalizer"]==true{
                if let Ok(encoder)=self.canvas_program(&op("source-encode"),b){
                    if let Ok(codec)=crate::owned_artwork_corpus::subject_localizer::serving_codec(&encoder,b){
                        config["artworkSubjectLocalizer"]=json!({"policy":crate::owned_artwork_corpus::subject_localizer::POLICY,"transferPolicy":crate::owned_artwork_corpus::subject_localizer::TRANSFER_POLICY,"areaProjectionPolicy":scoped_context::AREA_PROJECTION,"codec":codec,"requiresQualifiedArtifact":true});
                    }
                }
            }
            if let Some((declared,_))=&independent_config{config["artworkIndependentDetailFlow"]=declared.clone();}
            if independent_config.is_some(){config["artworkSharedIndependentDetail"]=json!("asterion.artwork-shared-independent-detail/1");
                if channels==4&&w%lw==0&&h%lh==0{config["artworkParentDetail"]=json!("asterion.artwork-parent-shared-detail/1");}}

            if latent_detail_available{config["artworkLatentDetail"]=json!(crate::owned_artwork_corpus::latent_detail::POLICY);}
            if !specialist_catalog.is_null(){config["artworkSpecialistCatalog"]=specialist_catalog;}
            if let Some(scale)=texture_scale{config["artworkTextureCodec"]=json!(true);config["artworkTextureScale"]=json!(scale);}
            if packed_available{config["artworkPackedTextureDetail"]=json!(true);config["artworkPackedBasePhase"]=json!(packed_base_phase);}
            if !packed_catalog.is_null(){config["artworkPackedSpecialistCatalog"]=packed_catalog;}
            if manifest.exports.contains_key(&format!("produce/drawing/{label}")){
                config["artworkAnalyticFoundation"]=json!(true);
            }
            if w%lw==0&&h%lh==0&&(lc as u64*lh as u64*lw as u64*8+65536)<=q["maximumWireBytes"].as_u64().unwrap_or(b.limits.output_bytes).min(b.limits.output_bytes){
                config["artworkLattice"]=json!({"schema":"asterion.artwork-shared-heun/1","latentChannels":lc,"pixelStride":[w/lw,h/lh],"wholeFrameVelocity":"asterion.artwork-shared-global-velocity/1"});
                if source_lattice_available{config["artworkParentStructure"]=json!(structural_lattice::SCHEMA);}
            }
        }
        let relational_context=q["artworkRelationalContext"]==crate::native_session::initial_acquisition::RELATIONAL_PAGES;
        let (relational_available,subject_available,literal_available)=if studio&&(q["mode"]=="inspect"||relational_context||complete_direction){
            let context=self.canvas_program(&op("context"),b)?;
            let policy=&context["artworkCorpusFlowProjection"]["selfSupervision"];
            (policy["typedObservedFields"]==crate::owned_artwork_corpus::typed_observation::RELATIONAL_POLICY,policy["subjectPartitionFields"]==crate::owned_artwork_corpus::typed_observation::SUBJECT_POLICY,literal_direction::available(&context))
        }else{(false,false,false)};
        if complete_direction&&!literal_available{return Err("E_UNAVAILABLE: no acquired complete literal visual context".into());}
        if q.get("artworkRelationalContext").is_some()&&(!relational_context||!relational_available||artwork.is_none()||q.get("artworkConstruction").is_none()||texture_requested||correction){
            return Err("E_SCOPE: actual enrolled Artwork relational context".into());
        }
        let scoped_context=q["artworkScopedContext"]==scoped_context::SCHEMA;
        if q.get("artworkScopedContext").is_some()&&(!scoped_context||!relational_context||!(matches!(artwork,Some(ArtworkPhase::FineConstruction|ArtworkPhase::FinalCoherence))||q["artworkParentStructure"]["schema"]==structural_lattice::SCHEMA&&q["artworkParentStructure"]["kind"]=="velocity"&&matches!(artwork,Some(ArtworkPhase::IdentityGeometry|ArtworkPhase::MaterialLight)))||q["mode"]!="refine"){
            return Err("E_SCOPE: actual independently authored local appearance context".into());
        }
        let foundation_scope=q.get("artworkFoundationSubjectContext");
        if foundation_scope.is_some()&&(!subject_available||!relational_context||scoped_context||artwork!=Some(ArtworkPhase::Foundation)||
            q["mode"]!="layout"||q["artworkLattice"]["kind"]!="velocity"){
            return Err("E_SCOPE: actual source-free authored Foundation subject context".into());
        }
        let hybrid_subjects=q["artworkHybridSubjectContext"]==scoped_context::HYBRID;
        if q.get("artworkHybridSubjectContext").is_some()&&(!hybrid_subjects||
            !(scoped_context||foundation_scope.is_some()||q["mode"]=="artworkSubjectLocalizer")){
            return Err("E_SCOPE: exact pinned hybrid subject context".into());
        }
        if q["mode"]=="inspect"{if relational_available{config["artworkRelationalContext"]=json!(crate::native_session::initial_acquisition::RELATIONAL_PAGES);config["artworkScopedContext"]=json!(scoped_context::SCHEMA);config["artworkHybridSubjectContext"]=json!(scoped_context::HYBRID);}
            if subject_available{config["artworkFoundationSubjectContext"]=json!(scoped_context::FOUNDATION);}
            if literal_available{
                config["artworkCompleteDirection"]=json!(literal_direction::SCHEMA);
                let context=self.canvas_program(&op("context"),b)?;
                if context["artworkCorpusFlowProjection"]["selfSupervision"]["ordinaryCompositionControls"]==crate::owned_artwork_corpus::composition::POLICY&&
                    context["artworkCompositionControls"]["schema"]==crate::owned_artwork_corpus::composition::POLICY{
                    config["artworkCompositionControls"]=context["artworkCompositionControls"].clone();
                }
            }return Ok(config)}
        if q["mode"]=="artworkPhysicalReference"{
            if !studio||artwork.is_some()||correction{return Err("E_SCOPE: authored Artwork physical reference observation".into());}
            let dimensions=q["physicalCanvas"].as_array().filter(|v|v.len()==2).ok_or("E_SHAPE: exact physical reference canvas")?;
            let(cw,ch)=(axis(&dimensions[0],(i32::MAX as usize-1)/4)?,axis(&dimensions[1],i32::MAX as usize)?);
            let wire=operative::field(q,"physicalReferenceWire")?;
            b.charge((wire.len()as u64).checked_mul(8).ok_or("E_LIMIT: authored physical reference scope")?,0)?;
            let seed=bytes(operative::field(q,"seed")?,32)?;
            let available=self.available_memory()?.min(b.limits.memory_bytes);
            let workspace=available.checked_sub((wire.len()as u64).checked_mul(4).ok_or("E_LIMIT: authored physical source memory")?).ok_or("E_RESOURCE_EXHAUSTED: exact physical source projection")?;
            let _reservation=self.reserve_external(workspace)?;
            let mut numeric=crate::owned_inference::Budget::new(workspace,b.limits.work.saturating_sub(b.work));
            let result=physical_reference::render(&q["artworkConstruction"],wire,cw,ch,w,h,self.source.revision(),label,&seed,&mut numeric,&cancel);
            b.record_observed(numeric.work,0,false)?;
            let result=result?;b.output(&result)?;return Ok(result)
        }
        if q["mode"]=="artworkPhysicalAppearanceObservation"{
            if !studio||artwork.is_some()||correction{return Err("E_SCOPE: actual authored physical appearance review".into());}
            let canvas=q["canvas"].as_array().filter(|v|v.len()==2).ok_or("E_SHAPE: exact physical comparison canvas")?;
            let(cw,ch)=(axis(&canvas[0],(i32::MAX as usize-1)/4)?,axis(&canvas[1],i32::MAX as usize)?);
            let source=&q["physicalReference"];let candidate=&q["candidateProjection"];
            let receipt=physical_reference::verify(&q["artworkConstruction"],source,self.source.revision(),label,cw,ch)?;
            if candidate["schema"]!=global_reference::SCHEMA{return Err("E_SCOPE: actual whole rendered candidate observation".into());}
            let(u,v)=(axis(&source["width"],w)?,axis(&source["height"],h)?);
            let left=bytes(operative::field(source,"rgba")?,u*v*4)?;let right=bytes(operative::field(candidate,"rgba")?,u*v*4)?;
            let physical=global_reference::Observation::parse(source,&left,cw,ch,u,v,self.source.revision(),label)?;
            let actual=global_reference::Observation::parse(candidate,&right,cw,ch,u,v,self.source.revision(),label)?;
            let mut subjects=Vec::new();
            for row in q["artworkConstruction"]["characters"].as_array().ok_or("E_TYPE: actual Artwork Character roster")?{
                let id=operative::field(row,"id")?;
                subjects.push(scene_review::subject_bounds(&q["artworkConstruction"]["scene"],id,b)?.ok_or("E_INCONCLUSIVE: no exact authored Character aperture for physical appearance comparison")?);
            }
            let workspace=(w as u64).checked_mul(h as u64).and_then(|n|n.checked_mul(280)).and_then(|n|n.checked_add((lc as u64).checked_mul(lh as u64)?.checked_mul(lw as u64)?.checked_mul(96)?)).and_then(|n|n.checked_add(1<<20)).ok_or("E_LIMIT: actual acquired physical appearance workspace")?;
            let _held=match self.reserve_external(workspace){Ok(v)=>v,Err(_)=>{*self.artwork_physical_feature_cache.borrow_mut()=None;self.artwork_k01_reference_cache.borrow_mut().clear();self.reserve_external(workspace)?}};
            let masked=physical_feedback::mask(&left,&right,u,v,physical.fitted,&subjects,b)?;
            if masked.cells==0{return Err("E_INCONCLUSIVE: no independently observed physical non-character support".into());}
            let style_rules=Value::Array(q["knowledge"].as_array().ok_or("E_TYPE: actual physical appearance style")?.iter().filter(|r|r["profile"]=="K04"&&r["model"]["kind"]=="Tone").cloned().collect());
            let key=operative::digest_metered("artwork-physical-appearance-source-bank/1",&json!({"source":receipt["source"],"physicalReceiptSha256":source["physicalReceiptSha256"],"maskedSourceSha256":global_reference::sha(&masked.source),
                "physicalProjectionSha256":physical.projection,"supportSha256":masked.support_sha,"styleRules":style_rules,"producerRevision":self.source.revision(),"artworkHead":label,"canvas":[cw,ch],"grid":[w,h,lc,lw,lh]}),&mut |n|b.charge(n,0))?;
            let encode=|mut media:Value,apply_style:bool,b:&mut Budget<'_>|->Result<Value>{
                if apply_style&&!style_rules.as_array().unwrap().is_empty(){media=crate::visual_transfer::apply_in_frame(media,&style_rules,true,b)?;}
                if channels==3{media["values"].as_array_mut().ok_or("E_SHAPE: actual physical appearance pixels")?.truncate(w*h*3);media["shape"]=json!([1,channels,h,w]);}
                let req=json!({"operation":op("source-encode"),"inputs":{"media":media}});
                let mut answer=match self.invoke_metered(&req,b,cancel.clone()){Ok(v)=>v,Err(e)=>{
                    let msg=e.to_string();if self.artwork_k01_reference_cache.borrow().is_empty()||!(msg.contains("memory")||msg.contains("workspace")||msg.contains("resident")||msg.contains("allocation")){return Err(e);}
                    self.artwork_k01_reference_cache.borrow_mut().clear();self.invoke_metered(&req,b,cancel.clone())?}};
                self.check_output_retention(&answer["dependencies"],"export",&cancel)?;
                if answer["namespace"]!=self.source.namespace()||answer["revision"]!=self.source.revision(){return Err("E_STALE: acquired physical appearance source encoder".into());}
                let latent=answer["result"]["outputs"]["latent"].take();if latent["shape"]!=json!([1,lc,lh,lw]){return Err("E_SHAPE: actual physical appearance source features".into());}Ok(latent)
            };
            let candidate_media=artwork_overview_pixels(&masked.candidate,u,v,w,h,4,b)?;
            let alpha=candidate_media["values"].as_array().filter(|v|v.len()==w*h*4).ok_or("E_SHAPE: actual physical appearance support")?[3*w*h..].iter().map(|v|Ok(((sample(v)?+1.)*0.5)as f32)).collect::<Result<Vec<_>>>()?;
            let cached={let mut bank=self.artwork_physical_feature_cache.borrow_mut();
                if bank.as_ref().is_some_and(|v|v.key==key){bank.take()}else{*bank=None;None}};
            let reused=cached.is_some();
            let(source_latent,reservation)=if let Some(bank)=cached{(bank.latent,Some(bank._reservation))}else{
                let media=artwork_overview_pixels(&masked.source,u,v,w,h,4,b)?;
                (encode(media,true,b)?,None)
            };
            let observed=encode(candidate_media,false,b)?;
            let mut answer=physical_feedback::compare(&source_latent,&observed,&alpha,w,h,b)?;
            if answer["levels"].as_array().is_none_or(Vec::is_empty){return Err("E_INCONCLUSIVE: no actual acquired physical structure observations".into());}
            let retained=reservation.or_else(||crate::native_program::value_bytes(&source_latent,b.limits.memory_bytes,0).ok()
                .and_then(|bytes|bytes.checked_add((std::mem::size_of::<ArtworkPhysicalFeatureCache>()+key.len())as u64)).and_then(|bytes|self.reserve_external(bytes).ok()));let retained_ok=retained.is_some();
            if let Some(reservation)=retained{*self.artwork_physical_feature_cache.borrow_mut()=Some(ArtworkPhysicalFeatureCache{key:key.clone(),latent:source_latent,_reservation:reservation});}
            answer["schema"]=json!(physical_feedback::SCHEMA);answer["source"]=receipt["source"].clone();answer["candidateRasterSha256"]=json!(actual.parent);
            answer["candidateProjectionSha256"]=json!(actual.projection);answer["physicalProjectionSha256"]=json!(physical.projection);answer["physicalReceiptSha256"]=source["physicalReceiptSha256"].clone();
            answer["sourceFeatureKey"]=json!(key);answer["supportSha256"]=json!(masked.support_sha);answer["actualCommonProjectionCells"]=json!(masked.cells);
            answer["sourceEncoderReused"]=json!(reused);answer["sourceBankRetained"]=json!(retained_ok);answer["producerRevision"]=json!(self.source.revision());answer["artworkHead"]=json!(label);
            answer["excludedAuthoredSubjects"]=json!(subjects.len());answer["physicalFiniteDepthBiasPresent"]=receipt["finiteDepthBiasPresent"].clone();
            b.output(&answer)?;return Ok(answer);
        }
        if q["mode"]=="artworkSubjectLocalizerEvaluate"{
            if !studio||artwork.is_some()||correction||self.edit{return Err("E_SCOPE: independent read-only subject localizer evaluator".into());}
            let role=operative::field(q,"stage")?;
            if !matches!(role,"development"|"sealed"){return Err("E_SCOPE: independent localizer evaluation partition".into());}
            let receipt=if let Some(raw)=q["frozenReceipt"].as_str(){serde_json::from_str::<Value>(raw)?}else{q["frozenReceipt"].clone()};
            let mut signed=receipt.clone();let proof=signed.as_object_mut().and_then(|v|v.remove("proof")).ok_or("E_AUTHORITY: original native frozen localizer fit")?;
            signed.as_object_mut().unwrap().remove("receiptJson");
            if receipt["schema"]!="asterion.artwork-identity-localizer-construction-fit/1"||receipt["evaluationAccessed"]!=false||receipt["accepted"]!=false||
                receipt["derivative"]!=if manifest.profile==Some(Profile::Executable(1)){"E01"}else{"E02"}{
                return Err("E_EVIDENCE: actual construction-only localizer fit".into());
            }
            crate::native_session::verify_statement(&self.trust,operative::field(&receipt,"sourceNamespace")?,"artwork-localizer-frozen-fit-receipt/1",&signed,&proof)?;
            let codec=crate::owned_artwork_corpus::subject_localizer::serving_codec(&self.canvas_program(&op("source-encode"),b)?,b)?;
            let frozen=&receipt["frozen"];
            if frozen["codec"]!=codec{return Err("E_STALE: exact accepted localizer codec differs from frozen fit".into());}
            let previous=q.get("calibration").map(|v|->Result<Value>{if let Some(raw)=v.as_str(){Ok(serde_json::from_str::<Value>(raw)?)}else{Ok(v.clone())}}).transpose()?;
            let sources=q["sources"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: independent localizer source handles")?;
            let encoder=op("source-encode");
            let result=if q["transfer"]==true{
                let references=q["referenceSources"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact independent held-identity reference sources")?;
                let refs=self.localizer_courses(&codec,&encoder,role,references,w,h,channels,b,cancel.clone())?;
                let probes=self.localizer_courses(&codec,&encoder,role,sources,w,h,channels,b,cancel.clone())?;
                let count=refs.len()+probes.len();
                let result=crate::owned_artwork_corpus::subject_localizer::evaluate_transfer(&codec,frozen,role,&refs,&probes,previous.as_ref(),b)?;
                (result,count)
            }else{
                let evidence=self.localizer_courses(&codec,&encoder,role,sources,w,h,channels,b,cancel.clone())?;
                let count=evidence.len();
                let result=crate::owned_artwork_corpus::subject_localizer::evaluate_frozen(&codec,frozen,role,&evidence,previous.as_ref(),b)?;
                (result,count)
            };
            let (result,count)=result;
            let artifact_json=result.as_ref().map(serde_json::to_string).transpose()?;
            let answer=json!({"schema":"asterion.artwork-identity-localizer-readonly-evaluation/1","stage":role,"codec":codec,
                "producerRevision":self.source.revision(),"artworkHead":label,"sourceCount":count,
                "result":result,"artifactJson":artifact_json,"optimizerExecuted":false,"canonicalWrite":false,"accepted":false});
            b.output(&answer)?;return Ok(answer);
        }
        if q["mode"]=="artworkSubjectLocalizer"{
            if !studio||artwork.is_some()||correction{return Err("E_SCOPE: optional actual Artwork tentative subject observation".into());}
            let construction=&q["artworkConstruction"];let subjects=construction["characters"].as_array().ok_or("E_EVIDENCE: selected K01 character roster")?;
            let selected=subjects.iter().map(|r|operative::field(r,"id").map(str::to_owned)).collect::<Result<Vec<_>>>()?;
            let (authored,distinct)=scoped_context::authored_apertures(construction,b)?;
            if !distinct||authored.iter().all(Option::is_some)||(!hybrid_subjects&&authored.iter().any(Option::is_some)){return Err("E_SCOPE: tentative subject localization requires unplaced distinct selected subjects".into());}
            let source=&q["candidate"];let parent=operative::field(source,"parentRasterSha256")?;
            let frame:[usize;2]=serde_json::from_value(source["canvas"].clone())?;
            if frame.contains(&0)||source["width"]!=w||source["height"]!=h||parent.len()!=64{return Err("E_SHAPE: exact localizer parent overview".into());}
            let raw=bytes(operative::field(source,"rgba")?,w*h*4)?;
            let projection=format!("{:x}",Sha256::digest(&raw));
            if source["projectionSha256"]!=projection{return Err("E_INTEGRITY: actual localizer candidate bytes".into());}
            let projection_frame=if source.get("projectionPolicy").is_some(){
                if source["projectionPolicy"]!=scoped_context::AREA_PROJECTION||source["schema"]!=global_reference::SCHEMA{
                    return Err("E_SCOPE: exact original-area subject localizer projection".into());
                }
                b.charge((w as u64).checked_mul(h as u64).and_then(|n|n.checked_mul(6)).ok_or("E_LIMIT: actual area-localizer projection verification")?,0)?;
                let observation=global_reference::Observation::parse(source,&raw,frame[0],frame[1],w,h,self.source.revision(),label)?;
                if observation.fitted[2]>frame[0]||observation.fitted[3]>frame[1]||observation.parent!=parent{
                    return Err("E_EVIDENCE: non-enlarging parent-area localizer projection".into());
                }
                Some(json!({"schema":scoped_context::AREA_PROJECTION,"resolution":[w,h],"fitted":observation.fitted}))
            }else{None};
            let codec=crate::owned_artwork_corpus::subject_localizer::serving_codec(&self.canvas_program(&op("source-encode"),b)?,b)?;
            let media=artwork_overview_pixels(&raw,w,h,w,h,channels,b)?;
            let mut actual=self.invoke_metered(&json!({"operation":op("source-encode"),"inputs":{"media":media}}),b,cancel.clone())?;
            self.check_output_retention(&actual["dependencies"],"export",&cancel)?;
            if actual["namespace"]!=self.source.namespace()||actual["revision"]!=self.source.revision(){return Err("E_STALE: exact localizer encoder owner".into());}
            let latent=crate::native_kernels::tensor_for(&actual["result"]["outputs"]["latent"].take(),&Value::Null)?;
            if latent.shape!=[1,lc,lh,lw]||w%lw!=0||h%lh!=0{return Err("E_SHAPE: actual acquired localizer cell grid".into());}
            let artifact=if let Some(raw)=q["artifact"].as_str(){serde_json::from_str::<Value>(raw)?}else{q["artifact"].clone()};
            let mut result=if artifact["schema"]=="asterion.artwork-identity-localizer-transfer/1"{
                let references=q["referenceSources"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual unseen Character reviewed original sources")?;
                let courses=self.localizer_courses(&codec,&op("source-encode"),"serving-reference",references,w,h,channels,b,cancel.clone())?;
                crate::owned_artwork_corpus::subject_localizer::infer_transfer(&codec,&artifact,parent,&latent,&selected,&courses,&q["selectedOriginals"],b)?
            }else{crate::owned_artwork_corpus::subject_localizer::infer_artifact(&codec,&artifact,parent,&latent,&selected,b)?};
            let cells=result["cells"].as_array_mut().ok_or("E_INTEGRITY: actual localizer cells")?;
            let (dx,dy)=(w/lw,h/lh);
            for y in 0..lh{b.check()?;for x in 0..lw{
                if !(y*dy..(y+1)*dy).any(|j|(x*dx..(x+1)*dx).any(|i|raw[(j*w+i)*4+3]>0)){cells[y*lw+x]=Value::Null;}
            }}
            if let Some(projection_frame)=projection_frame{result["projectionFrame"]=projection_frame;}
            if hybrid_subjects||result.get("projectionFrame").is_some(){scoped_context::protect_candidate_support(&mut result,&authored,frame,[lw,lh],b)?;}
            result["projectionSha256"]=json!(projection);result["canvas"]=json!(frame);result["producerRevision"]=json!(self.source.revision());
            result["artworkHead"]=json!(label);result["digest"]=json!(operative::digest_metered("artwork-tentative-subject-support/1",&result,&mut |n|b.charge(n,0))?);
            b.output(&result)?;return Ok(result);
        }
        if matches!(q["mode"].as_str(),Some("artworkIdentityReferencePlan"|"artworkIdentityReferenceObservation")){
            if !studio||artwork.is_some()||correction{return Err("E_SCOPE: acquired K01 visual reference observation".into());}
            let identity=operative::field(q,"identity")?;let scene=&q["artworkConstruction"]["scene"];
            let characters=q["artworkConstruction"]["characters"].as_array().ok_or("E_TYPE: actual Artwork reference subjects")?;
            if characters.iter().filter(|r|r["id"]==identity).count()!=1{return Err("E_SCOPE: actual selected K01 reference subject".into());}
            let bounds=scene_review::subject_bounds(scene,identity,b)?.ok_or("E_INCONCLUSIVE: no unique authored K01 subject bounds")?;
            if q["bounds"].as_array().and_then(|v|v.iter().map(Value::as_f64).collect::<Option<Vec<_>>>()).as_deref()!=Some(bounds.as_slice()){
                return Err("E_STALE: Artwork reference parent crop does not match authored bounds".into());}
            for row in characters{if scene_review::subject_bounds(scene,operative::field(row,"id")?,b)?.is_none(){return Err("E_INCONCLUSIVE: unbound competing Artwork subjects".into());}}
            let workspace=(w as u64).checked_mul(h as u64).and_then(|n|n.checked_mul(200)).and_then(|n|n.checked_add(1<<20)).ok_or("E_LIMIT: Artwork reference encoder workspace")?;
            let _held=match self.reserve_external(workspace){Ok(v)=>v,Err(_)=>{self.artwork_k01_reference_cache.borrow_mut().clear();self.reserve_external(workspace)?}};
            let style=identity_reference::style_pin(&q["knowledge"])?;
            let style_rules=Value::Array(q["knowledge"].as_array().into_iter().flatten().filter(|r|r["profile"]=="K04"&&r["model"]["kind"]=="Tone").cloned().collect());
            let feedback=q["referenceProtocol"]==identity_reference::FEEDBACK_PLAN;
            let evaluating=q["mode"]=="artworkIdentityReferenceObservation";
            let local_protocol=!evaluating&&(q["referenceProtocol"]==identity_reference::LOCAL_PLAN||feedback);
            let overlap_requested=if evaluating{q["plan"].get("overlapSupport").is_some()}else{q["referenceOverlapSupport"]==subject_support::LATENT_OVERLAP};
            if overlap_requested&&!feedback{return Err("E_SCOPE: actual K01 projected overlap requires feedback protocol".into());}
            let overlap_boxes=if overlap_requested{
                characters.iter().map(|row|{let id=operative::field(row,"id")?;Ok((id.to_owned(),scene_review::subject_bounds(scene,id,b)?.ok_or("E_INCONCLUSIVE: unbound projected Character")?))}).collect::<Result<Vec<_>>>()?
            }else{Vec::new()};
            let overlap_swatches=if overlap_requested{theme_raster::subject_swatches(&q["artworkConstruction"],&q["knowledge"],b)?}else{Vec::new()};
            let overlap_receipt=std::cell::RefCell::new(None::<Value>);
            if (evaluating&&!feedback)||(q.get("referenceProtocol").is_some()&&!local_protocol&&!evaluating){return Err("E_SCOPE: actual K01 local reference protocol".into());}
            let rows=if evaluating{&[][..]}else{q["references"].as_array().filter(|r|r.len()>=2).ok_or("E_INCONCLUSIVE: independent K01 visual references required")?.as_slice()};
            let bank=if feedback&&!evaluating{Some(identity_reference::reference_source(&q["knowledgePin"],rows,&style_rules,self.source.revision(),label,[w,h,lc,lw,lh],b)?)}else{None};
            let cached=bank.as_ref().and_then(|(key,_)|self.artwork_k01_reference_cache.borrow_mut().remove(key));
            let reused=cached.is_some();
            let local_assessment=evaluating&&q["plan"]["local"].get("assessment").is_some();
            let _retained_local=if local_protocol||local_assessment{
                let maps=if reused{1}else{(rows.len()as u64).checked_add(1).ok_or("E_LIMIT: actual K01 source count")?};
                let bytes=(lc as u64).checked_mul(lh as u64).and_then(|n|n.checked_mul(lw as u64))
                    .and_then(|n|n.checked_mul(maps)).and_then(|n|n.checked_mul(32)).ok_or("E_LIMIT: actual K01 local feature bank")?;
                Some(match self.reserve_external(bytes){Ok(v)=>v,Err(_)=>{
                    // Existing unrelated feature banks are optional. Admission
                    // is governed by actual memory rather than identity count.
                    self.artwork_k01_reference_cache.borrow_mut().clear();self.reserve_external(bytes)?}})
            }else{None};
            let source_attempts=std::cell::Cell::new(0u64);let parent_attempts=std::cell::Cell::new(0u64);
            let observe=|view:&Value,reference:bool,b:&mut Budget<'_>|->Result<(identity_reference::Moments,Option<identity_reference::LocalMap>,f64,String)>{
                if view["width"].as_u64().is_some_and(|v|v>w as u64)||view["height"].as_u64().is_some_and(|v|v>h as u64){return Err("E_UNAVAILABLE: actual acquired reference encoder grid smaller than observed projection".into());}
                let (u,v)=(axis(&view["width"],w)?,axis(&view["height"],h)?);
                let mut raw=bytes(operative::field(view,"rgba")?,u*v*4)?;
                if view["projectionSha256"]!=format!("{:x}",Sha256::digest(&raw)){return Err("E_INTEGRITY: Artwork reference projection bytes changed".into());}
                let mut projection=json!({"schema":"asterion.artwork-parent-overview/1","width":u,"height":v,"frame":[0,0,w,h],"rgba":view["rgba"]});
                if !reference&&overlap_requested{
                    if view["overlapCandidate"]!=subject_support::LATENT_OVERLAP{return Err("E_EVIDENCE: actual unmasked projected Character aperture".into());}
                    let mut proof=subject_support::projected(identity,bounds,&overlap_boxes,&overlap_swatches,&mut raw,u,v,operative::field(view,"projectionSha256")?,b)?;
                    proof["themeAuthority"]=q["artworkConstruction"]["themeAuthority"].clone();
                    projection["rgba"]=json!(raw.iter().map(|v|format!("{v:02x}")).collect::<String>());
                    *overlap_receipt.borrow_mut()=Some(proof);
                }
                let mut media=artwork_overview(&projection,w,h,w,h,4,b)?;
                if reference&&!style.is_null(){media=crate::visual_transfer::apply_in_frame(media,&style_rules,true,b)?;}
                let pixels=media["values"].as_array_mut().filter(|v|v.len()==w*h*4).ok_or("E_SHAPE: actual Artwork reference projection")?;
                let alpha=pixels[3*w*h..].iter().map(|v|Ok(((sample(v)?+1.)*0.5)as f32)).collect::<Result<Vec<_>>>()?;
                if channels==3{pixels.truncate(w*h*3);media["shape"]=json!([1,channels,h,w]);}
                let request=json!({"operation":op("source-encode"),"inputs":{"media":media}});
                let attempts=if reference{&source_attempts}else{&parent_attempts};attempts.set(attempts.get().checked_add(1).ok_or("E_LIMIT: actual K01 encoder calls")?);
                let mut result=match self.invoke_metered(&request,b,cancel.clone()){Ok(v)=>v,Err(e)=>{
                    let msg=e.to_string();if self.artwork_k01_reference_cache.borrow().is_empty()||!(msg.contains("memory")||msg.contains("workspace")||msg.contains("resident")||msg.contains("allocation")){return Err(e);}
                    self.artwork_k01_reference_cache.borrow_mut().clear();attempts.set(attempts.get().checked_add(1).ok_or("E_LIMIT: actual K01 encoder retries")?);self.invoke_metered(&request,b,cancel.clone())?}};
                self.check_output_retention(&result["dependencies"],"export",&cancel)?;
                if result["namespace"]!=self.source.namespace()||result["revision"]!=self.source.revision(){return Err("E_STALE: Artwork reference encoder changed".into());}
                let latent=result["result"]["outputs"]["latent"].take();
                if latent["shape"]!=json!([1,lc,lh,lw]){return Err("E_SHAPE: acquired K01 reference encoder output".into());}
                let moments=identity_reference::moments(&latent,&alpha,w,h,b)?;
                let local=if local_protocol||local_assessment{Some(identity_reference::LocalMap::read(&latent,&alpha,w,h,moments.clone(),b)?)}else{None};
                let support_sha=format!("{:x}",Sha256::digest(raw.chunks_exact(4).map(|p|p[3]).collect::<Vec<_>>()));
                Ok((moments,local,identity_reference::coverage(&alpha)?,support_sha))
            };
            if evaluating{
                let plan=&q["plan"];
                if plan["identity"]!=identity||plan["knowledge"]!=q["knowledgePin"]||plan["bounds"].as_array().and_then(|v|v.iter().map(Value::as_f64).collect::<Option<Vec<_>>>()).as_deref()!=Some(bounds.as_slice()){
                    return Err("E_SCOPE: exact K01 feedback owner and subject".into());}
                let (moments,local,support,support_sha)=observe(&q["candidate"],false,b)?;
                let mut result=identity_reference::assess(plan,&moments,support,&support_sha,&q["candidate"],self.source.revision(),label,&style,b)?;
                if let Some(map)=local{if let Some(actual)=identity_reference::assess_local(plan,&map,b)?{result["localObservedAppearance"]=actual;}}
                if let Some(proof)=overlap_receipt.borrow_mut().take(){result["overlapSupport"]=proof;}
                b.output(&result)?;return Ok(result);
            }
            let (observed,local_views,proofs,retained)=if let Some(cached)=cached{
                if bank.as_ref().is_none_or(|(_,proof)|*proof!=cached.proof){return Err("E_INTEGRITY: cached K01 reference roster changed".into());}
                (cached.observed,cached.local,cached.proof,Some(cached._reservation))
            }else{
                let mut observed=Vec::new();let mut local_views=Vec::new();let mut proofs=Vec::new();
                for view in rows{b.check()?;let(moments,local,_,_)=observe(view,true,b)?;observed.push(moments);if let Some(local)=local{local_views.push(local);}proofs.push(identity_reference::reference_proof(&q["knowledgePin"],view)?);}
                (observed,local_views,proofs,None)
            };
            // Every phase encodes its actual current parent anew. Only the
            // independently observed K01 source maps are retained.
            let(parent,parent_map,parent_support,_)=observe(&q["parent"],false,b)?;
            let delta=identity_reference::direction(&observed,&parent)?;
            let result=if local_protocol{
                let parent_map=parent_map.ok_or("E_EVIDENCE: exact K01 parent local feature bank")?;
                if feedback&&q["referenceLocalPerspective"]==true{
                    identity_reference::seal_local_perspective(identity,&q["knowledgePin"],&q["parent"],&proofs,bounds,delta,&local_views,&parent_map,self.source.revision(),label,&style,q["referenceLocalAssessment"]==true,b)?
                }else if feedback&&q["referenceLocalGeometry"]==true{
                    identity_reference::seal_local_recovered(identity,&q["knowledgePin"],&q["parent"],&proofs,bounds,delta,&local_views,&parent_map,self.source.revision(),label,&style,q["referenceLocalAssessment"]==true,b)?
                }else{
                    let seal=if feedback&&q["referenceLocalAssessment"]==true{identity_reference::seal_local_assessed}else{identity_reference::seal_local};
                    seal(identity,&q["knowledgePin"],&q["parent"],&proofs,bounds,delta,&local_views,&parent_map,self.source.revision(),label,&style,b)?
                }
            }
                else{identity_reference::seal(identity,&q["knowledgePin"],&q["parent"],&proofs,bounds,delta,self.source.revision(),label,&style,b)?};
            let result=if feedback{identity_reference::seal_feedback(result,&observed,parent_support,b)?}else{result};
            let result=if let Some(proof)=overlap_receipt.borrow_mut().take(){identity_reference::seal_overlap(result,proof,b)?}else{result};
            drop(_retained_local);
            let mut bank_retained=false;
            if let Some((key,_))=&bank{
                let reservation=retained.or_else(||identity_reference::retained_bank_bytes(&observed,&local_views,&proofs,b).ok()
                    .and_then(|bytes|bytes.checked_add((std::mem::size_of::<ArtworkK01ReferenceCache>()+key.len()+4096)as u64))
                    .and_then(|bytes|self.reserve_external(bytes).ok()));
                if let Some(reservation)=reservation{
                    self.artwork_k01_reference_cache.borrow_mut().insert(key.clone(),ArtworkK01ReferenceCache{observed,local:local_views,proof:proofs,_reservation:reservation});bank_retained=true;
                }
            }
            let result=if feedback&&q["referenceAcquisitionReceipt"]==true{
                json!({"plan":result,"referenceAcquisition":{"schema":"asterion.artwork-k01-reference-acquisition/1","bankKey":bank.as_ref().map(|(key,_)|key),
                    "actualIndependentViews":rows.len(),"sourceEncoderCallsThisRun":if reused{0}else{rows.len()},"currentParentEncoderCalls":1,
                    "sourceEncoderAttemptedInvocations":source_attempts.get(),"parentEncoderAttemptedInvocations":parent_attempts.get(),"actualRetainedReferenceReuse":reused,
                    "bankRetained":bank_retained,"parentRasterSha256":q["parent"]["parentRasterSha256"]}})
            }else{result};
            b.output(&result)?;return Ok(result);
        }
        if q["mode"]=="artworkCompositionObservation"{
            if !studio||artwork.is_some()||correction||q["width"]!=json!(w)||q["height"]!=json!(h){
                return Err("E_SCOPE: exact source-free Artwork composition projection".into())
            }
            let context=self.canvas_program(&op("context"),b)?;
            let vocabulary=&context["artworkCompositionControls"];
            if context["artworkCorpusFlowProjection"]["selfSupervision"]["ordinaryCompositionControls"]!=crate::owned_artwork_corpus::composition::POLICY||
                vocabulary["schema"]!=crate::owned_artwork_corpus::composition::POLICY{
                return Err("E_UNAVAILABLE: genuine ordinary composition source course is not acquired".into())
            }
            let [left,top,fw,fh]:[usize;4]=serde_json::from_value(q["fittedRegion"].clone())?;
            if fw==0||fh==0||left.checked_add(fw).is_none_or(|v|v>w)||top.checked_add(fh).is_none_or(|v|v>h){
                return Err("E_SHAPE: exact observed candidate fitted extent".into())
            }
            let n=w.checked_mul(h).ok_or("E_LIMIT: actual composition observation raster")?;
            let workspace=(n as u64).checked_mul(48).and_then(|v|v.checked_add((w as u64).checked_mul(96)?))
                .and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: actual composition observation workspace")?;
            if workspace>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: exact composition observation pixels".into())}
            let _held=self.reserve_external(workspace)?;
            let rgba=bytes(operative::field(q,"rgba")?,n.checked_mul(4).ok_or("E_LIMIT: composition observation RGBA")?)?;
            let values=(0..4).flat_map(|k|rgba.chunks_exact(4).map(move|p|source_value(p,k))).collect::<Vec<_>>();
            let shape=vec![1,4,h,w];let mut area=vec![0f32;n*4];
            for k in 0..4{for y in top..top+fh{b.check()?;area[k*n+y*w+left..k*n+y*w+left+fw].fill(1.);}}
            let media=crate::owned_inference::Tensor::new(shape.clone(),values)?;
            let valid=crate::owned_inference::Tensor::new(shape,area)?;
            let mut answer=crate::owned_artwork_corpus::composition::review_observation(&q["controls"],vocabulary,&media,&valid,b)?;
            answer["revision"]=json!(self.source.revision());answer["artworkHead"]=json!(label);
            answer["projectionRgbaSha256"]=json!(format!("{:x}",Sha256::digest(&rgba)));
            answer["projectionResolution"]=q["width"].as_u64().zip(q["height"].as_u64()).map(|(x,y)|json!([x,y])).unwrap_or(Value::Null);
            answer["fittedRegion"]=q["fittedRegion"].clone();
            b.output(&answer)?;return Ok(answer)
        }
        if q["mode"]=="artworkOwnerReferenceEncode"{
            if !studio||artwork.is_some()||correction||q["width"]!=json!(w)||q["height"]!=json!(h){
                return Err("E_SCOPE: exact owner reference encoder grid".into())
            }
            let original=operative::field(q,"originalSha256")?;
            if original.len()!=64||!original.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')){return Err("E_INTEGRITY: exact owner original identity".into());}
            let pixels=w.checked_mul(h).and_then(|n|n.checked_mul(4)).ok_or("E_LIMIT: owner reference raster")?;
            let workspace=(w as u64).checked_mul(h as u64).and_then(|n|n.checked_mul(channels as u64*40+16)).and_then(|v|v.checked_add(1<<20)).ok_or("E_LIMIT: reference encoder workspace")?;
            if workspace>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: owner reference encoder working set".into());}
            let _held=self.reserve_external(workspace)?;
            let raw=bytes(operative::field(q,"rgba")?,pixels)?;
            let projection=global_reference::sha(&raw);
            if q["projectionSha256"]!=projection{return Err("E_INTEGRITY: exact owner reference projection".into());}
            let values=(0..channels).flat_map(|k|raw.chunks_exact(4).map(move|p|source_value(p,k))).collect::<Vec<_>>();
            let mut observed=self.invoke_metered(&json!({"operation":op("source-encode"),"inputs":{"media":{"shape":[1,channels,h,w],"values":values}}}),b,cancel.clone())?;
            self.check_output_retention(&observed["dependencies"],"local",&cancel)?;
            if observed["namespace"]!=self.source.namespace()||observed["revision"]!=self.source.revision(){return Err("E_STALE: exact owner reference encoder".into());}
            let latent=observed["result"]["outputs"]["latent"].take();
            if latent["shape"]!=json!([1,lc,lh,lw]){return Err("E_SHAPE: owner reference latent".into());}
            let cells=lh.checked_mul(lw).ok_or("E_LIMIT: reference latent cells")?;
            let values=latent["values"].as_array().filter(|v|v.len()==lc*cells).ok_or("E_SHAPE: owner reference latent values")?;
            // The retained v1 regional observation remains reopenable by
            // its exact revision. New sources exclude invisible apertures
            // from both the channel statistics and local feature keys.
            let legacy=match q.get("featureRegionsSchema").map(Value::as_str){
                None|Some(Some(owner_regions::LEGACY))=>true,
                Some(Some(owner_regions::SCHEMA))=>false,
                _=>return Err("E_SCOPE: exact owner reference feature support revision".into())};
            b.charge((values.len()as u64).checked_mul(24).ok_or("E_LIMIT: acquired owner reference moments")?,0)?;
            let wire=lattice_wire(&latent,lc,lh,lw,b)?;
            let _region_hold=self.reserve_external(owner_regions::workspace(lc,lh,lw)?)?;
            let (regions,means,squares)=owner_regions::observe(values,lc,lh,lw,&raw,w,h,legacy,b)?;
            let result=json!({"schema":"asterion.artwork-owner-reference-encoder/2","revision":self.source.revision(),"artworkHead":label,
                "originalSha256":original,"projectionSha256":projection,"nativeShape":[1,lc,lh,lw],
                "latentSha256":global_reference::sha(wire.as_bytes()),"channelMean":means,"channelSquareMean":squares,
                "featureRegions":regions,"actualSourceEncoder":true,"canonicalIdentityEstablished":false,"artisticAcceptance":"unreviewed"});
            b.output(&result)?;return Ok(result)
        }
        if q["mode"]=="artworkPreferenceObservation"{
            if !studio||artwork.is_some()||correction||q["width"]!=json!(w)||q["height"]!=json!(h){
                return Err("E_SCOPE: exact acquired Artwork encoder observation".into());
            }
            let n=w*h;
            let workspace=(n as u64).checked_mul(channels as u64*40+16).and_then(|v|v.checked_add(1<<20))
                .ok_or("E_LIMIT: Artwork preference observation")?;
            if workspace>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: Artwork preference pixels".into());}
            let _held=self.reserve_external(workspace)?;
            let rgba=bytes(operative::field(q,"rgba")?,n*4)?;
            let sha=format!("{:x}",Sha256::digest(&rgba));
            let values=(0..channels).flat_map(|k|rgba.chunks_exact(4).map(move|p|source_value(p,k))).collect::<Vec<_>>();
            let mut answer=self.invoke_metered(&json!({"operation":op("source-encode"),"inputs":{"media":{"shape":[1,channels,h,w],"values":values}}}),b,cancel.clone())?;
            self.check_output_retention(&answer["dependencies"],"export",&cancel)?;
            if answer["namespace"]!=self.source.namespace()||answer["revision"]!=self.source.revision(){return Err("E_STALE: Artwork preference producer".into());}
            let latent=answer["result"]["outputs"]["latent"].take();
            if latent["shape"]!=json!([1,lc,lh,lw]){return Err("E_SHAPE: acquired Artwork preference latent".into());}
            let raw=latent["values"].as_array().filter(|v|v.len()==lc*lh*lw).ok_or("E_SHAPE: learned Artwork preference features")?;
            // Actual signed encoder representation pooled deterministically
            // rather than treating generic saturation/detail as artistic
            // taste. Keep channel statistics and spatial energy separate.
            // No score or preference label is manufactured here.
            let groups=lc.min(32);let mut sums=vec![0.;groups];let mut squares=vec![0.;groups];let mut counts=vec![0u64;groups];
            let mut spatial=[0f64;16];let mut spatial_n=[0u64;16];
            for channel in 0..lc{let group=channel*groups/lc;for y in 0..lh{b.check()?;for x in 0..lw{
                let value=sample(&raw[(channel*lh+y)*lw+x])?;
                // Bounded monotone, signed projection is numerically stable
                // for archives with different latent code magnitude.
                let v=value/(1.+value.abs());sums[group]+=v;squares[group]+=v*v;counts[group]+=1;
                let cell=(y*4/lh)*4+x*4/lw;spatial[cell]+=v*v;spatial_n[cell]+=1;
            }}}
            b.charge((raw.len()as u64).checked_mul(24).ok_or("E_LIMIT: Artwork preference feature work")?,0)?;
            let mut features=Vec::with_capacity(groups*2+16);
            for i in 0..groups{let mean=sums[i]/counts[i]as f64;features.push(mean);features.push(libm::sqrt((squares[i]/counts[i]as f64-mean*mean).max(0.)));}
            for i in 0..16{features.push(if spatial_n[i]==0{0.}else{libm::sqrt(spatial[i]/spatial_n[i]as f64)});}
            let result=json!({"schema":"asterion.artwork-learned-preference-features/1","revision":self.source.revision(),"artworkHead":label,
                "projectionRgbaSha256":sha,"nativeLatentShape":[1,lc,lh,lw],"features":features,"artisticAcceptance":"unreviewed"});
            b.output(&result)?;return Ok(result)
        }
        if q["mode"]=="artworkSubjectReconciliation"{
            if !studio||artwork.is_some()||correction{return Err("E_SCOPE: exact creative Artwork subject review".into());}
            let actual_w=axis(&q["width"],w)?;let actual_h=axis(&q["height"],h)?;
            let workspace=(actual_w as u64).checked_mul(actual_h as u64).and_then(|n|n.checked_mul(400))
                .and_then(|n|n.checked_add(1<<20)).ok_or("E_LIMIT: Artwork region workspace")?;
            if workspace>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: Artwork subject reconciliation".into());}
            let _held=self.reserve_external(workspace)?;
            let mut answer=reconcile_artwork_subjects(q,actual_w,actual_h,b)?;
            answer["revision"]=json!(self.source.revision());answer["artworkHead"]=json!(label);b.output(&answer)?;return Ok(answer)
        }
        if q["mode"]=="reviewRaster"{
            let workspace=scene_review::raster_workspace(q)?;
            if workspace>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: exact raster window review grant".into())}
            let _held=self.reserve_external(workspace)?;
            let mut answer=scene_review::inspect_raster(q,b)?;
            answer["revision"]=json!(self.source.revision());b.output(&answer)?;return Ok(answer)
        }
        if q["mode"]=="review"{
            let workspace=scene_review::workspace(q)?;
            if workspace>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: original-resolution scene review grant".into())}
            let _held=self.reserve_external(workspace)?;
            let mut answer=scene_review::inspect(q,b)?;
            answer["revision"]=json!(self.source.revision());
            b.output(&answer)?;return Ok(answer)
        }
        let stage=q["mode"].as_str().ok_or("E_TYPE: canvas mode")?;
        let overview=matches!(stage,"layout"|"contextProbe"|"flowProbe"|"decodeProbe");
        if !overview&&q["mode"]!="refine"{return Err("E_TYPE: canvas mode".into())}
        // An extended frame only describes global coordinates. It cannot
        // change the acquired tensor grid, output buffer or compute meter.
        let (cw,ch)=if let Some(frame)=q.get("progressiveFrame"){
            if !matches!(stage,"layout"|"refine")||frame["schema"]!="asterion.progressive-frame/1"||
                frame["window"]!=json!([w,h])||frame["revision"]!=self.source.revision(){
                return Err("E_SCOPE: progressive frame requires exact tile and producer".into())
            }
            let (fw,fh)=(axis(&frame["width"],(i32::MAX as usize-1)/4)?,axis(&frame["height"],i32::MAX as usize)?);
            if (fw as u64).checked_mul(fh as u64).and_then(|n|n.checked_mul(4)).is_none_or(|v|v>i64::MAX as u64){return Err("E_LIMIT: decoded RGBA byte address".into())}
            (axis(&q["width"],fw)?,axis(&q["height"],fh)?)
        }else{(axis(&q["width"],8192)?,axis(&q["height"],8192)?)};
        let x=q["x"].as_u64().filter(|n|*n<cw as u64).ok_or("E_FRAME: window x")? as usize;
        let y=q["y"].as_u64().filter(|n|*n<ch as u64).ok_or("E_FRAME: window y")? as usize;
        if q["artworkAnalyticFoundation"]==true{
            if !studio||!creative_coverage||correction||texture_requested||artwork!=Some(ArtworkPhase::Foundation)||stage!="layout"||q.get("artworkLattice").is_some()||q.get("artworkPhysicalFoundation").is_some(){
                return Err("E_SCOPE: acquired analytic Artwork foundation alternative".into());
            }
            return self.artwork_analytic_foundation(q,label,w,h,b,&cancel);
        }
        let owner_layout=q.get("artworkOwnerReferenceLayout");
        if owner_layout.is_some()&&(!studio||!creative_coverage||correction||texture_requested||artwork!=Some(ArtworkPhase::Foundation)||
            stage!="layout"||q.get("artworkLattice").is_some()||q.get("artworkOverview").is_some()||q.get("artworkPhysicalFoundation").is_some()||x!=0||y!=0){
            return Err("E_SCOPE: owner-selected layout reference belongs to the single foundation flow".into());
        }
        let owner_bank=q.get("artworkOwnerReferenceBank");
        if owner_bank.is_some()&&(!studio||!creative_coverage||correction||texture_requested||
            artwork!=Some(ArtworkPhase::MaterialLight)||stage!="refine"||q.get("artworkLattice").is_some()||q.get("artworkParentStructure").is_some()){
            return Err("E_SCOPE: actual owner reference appearance belongs to material-light refinement".into());
        }
        let physical_foundation=q.get("artworkPhysicalFoundation");
        if physical_foundation.is_some()&&(!studio||!creative_coverage||correction||texture_requested||artwork!=Some(ArtworkPhase::Foundation)||stage!="layout"||
            q.get("artworkLattice").is_some()||q.get("artworkOverview").is_some()||x!=0||y!=0){return Err("E_SCOPE: actual authored camera foundation alternative".into());}
        // Post-five-pass actual parent detail, at the exact original
        // resolution. A signed acquired independent fine field is integrated
        // by the host over one common global lattice, not separately inside
        // each overlapping image tile. Actual parent pixels supply the
        // source codec and receive only the learned centered fine band.
        let parent_detail=q.get("artworkParentDetail");
        if parent_detail.is_some()&&q.get("artworkParentStructure").is_some(){return Err("E_SCOPE: distinct shared parent structure and detail fields".into());}
        let parent_detail_kind=if let Some(row)=parent_detail{
            let Some((declared,g))=independent_config.as_ref()else{return Err("E_SCOPE: acquired parent detail field".into())};
            let kind=operative::field(row,"kind")?;
            let [vw,vh]:[usize;2]=serde_json::from_value(row["visibleFrame"].clone())?;
            let sha=operative::field(row,"parentRasterSha256")?;Digest::from_str(sha)?;
            if row["schema"]!="asterion.artwork-parent-shared-detail/1"||!studio||!creative_coverage||correction||texture_requested||
                !independent_requested||channels!=4||artwork!=Some(ArtworkPhase::FineConstruction)||stage!="refine"||
                !matches!(kind,"encode"|"velocity"|"apply")||w%lw!=0||h%lh!=0||w/lw!=g.f||h/lh!=g.f||
                x%g.f!=0||y%g.f!=0||vw==0||vh==0||vw>cw||vh>ch||
                cw!=vw.div_ceil(g.f).checked_mul(g.f).ok_or("E_LIMIT: parent detail frame")?.max(w)||
                ch!=vh.div_ceil(g.f).checked_mul(g.f).ok_or("E_LIMIT: parent detail frame")?.max(h)||
                x.checked_add(w).is_none_or(|v|v>cw)||y.checked_add(h).is_none_or(|v|v>ch)||
                q.get("artworkOverview").is_some()||q.get("artworkIdentityReferencePlans").is_some()||q.get("artworkPhysicalDetail").is_some(){
                return Err("E_SCOPE: exact original aligned shared fine-band parent".into());
            }
            if kind=="velocity"{
                if q.get("rgba").is_some()||q["artworkSharedDetail"]["kind"]!="velocity"||q["artworkLattice"]["kind"]!="decode"{return Err("E_SCOPE: parent detail shared velocity state".into())}
                let base=operative::field(row,"baseLatticeSha256")?;Digest::from_str(base)?;
            }else{
                if q.get("artworkLattice").is_some()||q.get("artworkSharedDetail").is_some(){return Err("E_SCOPE: direct parent detail tile".into())}
                let count=w.checked_mul(h).and_then(|v|v.checked_mul(4)).ok_or("E_LIMIT: actual parent detail raster")?;
                let parent=bytes(operative::field(q,"rgba")?,count)?;
                let tile_sha=global_reference::sha(&parent);
                if row["sourceTileSha256"]!=tile_sha{return Err("E_INTEGRITY: exact parent detail source pixels".into());}
                // Padded cells outside the real requested canvas carry zero
                // observed coverage and no hidden RGB. They cannot change
                // covered boundary statistics or inject a false texture.
                for j in 0..h{b.check()?;for i in 0..w{
                    if (x+i>=vw||y+j>=vh)&&parent[4*(j*w+i)..4*(j*w+i)+4]!=[0;4]{return Err("E_EVIDENCE: parent detail padding is not actual zero coverage".into())}
                }}
                let _resident=self.reserve_external((count as u64).checked_mul(64).ok_or("E_LIMIT: actual parent detail tile workspace")?)?;
                let vals=(0..4).flat_map(|k|parent.chunks_exact(4).map(move|p|source_value(p,k))).collect::<Vec<_>>();
                let mut proof=json!({"schema":"asterion.artwork-parent-shared-detail/1","kind":kind,"parentRasterSha256":sha,
                    "sourceTileSha256":tile_sha,"visibleFrame":[vw,vh],"frame":[cw,ch],"globalCell":[x/g.f,y/g.f],
                    "actualOriginalResolution":true,"claimsCanonicalTruth":false});
                if kind=="encode"{
                    let mut r=self.invoke_metered(&json!({"operation":op("source-encode"),"inputs":{"media":{"shape":[1,4,h,w],"values":vals}}}),b,cancel.clone())?;
                    self.check_output_retention(&r["dependencies"],"export",&cancel)?;
                    if r["namespace"]!=self.source.namespace()||r["revision"]!=self.source.revision(){return Err("E_STALE: parent detail source encoder".into());}
                    let wire=lattice_wire(&r["result"]["outputs"]["latent"].take(),lc,lh,lw,b)?;
                    proof["latentWireSha256"]=json!(global_reference::sha(wire.as_bytes()));proof["latent"]=json!(wire);
                }else{
                    let shape=crate::owned_inference::integers(&declared["state"])?;
                    let base=crate::owned_inference::Tensor::new(vec![1,4,h,w],vals)?;
                    let detail_raw=lattice_tensor(&row["detailState"],shape[1],lh,lw,b)?;
                    let detail=crate::native_kernels::tensor_for(&detail_raw,&Value::Null)?;
                    let base_lattice=operative::field(row,"baseLatticeSha256")?;Digest::from_str(base_lattice)?;
                    let field=operative::field(row,"fieldLatticeSha256")?;Digest::from_str(field)?;
                    let refined=independent_detail::apply(*g,&base,&detail,b)?;
                    let mut pixels=parent.clone();let mut changed=0u64;let mut visible=0u64;
                    for i in 0..w*h{if i%w==0{b.check()?;}if parent[4*i+3]>0{
                        visible+=1;
                        for c in 0..3{let value=((refined.values[c*w*h+i].clamp(-1.,1.)+1.)*127.5).round().clamp(0.,255.)as u8;
                            if pixels[4*i+c]!=value{changed+=1;}pixels[4*i+c]=value;}
                    }}
                    let hex=b"0123456789abcdef";let mut wire=String::with_capacity(pixels.len()*2);
                    for v in &pixels{wire.push(hex[(v>>4)as usize]as char);wire.push(hex[(v&15)as usize]as char);}
                    proof["outputSha256"]=json!(global_reference::sha(&pixels));proof["rgba"]=json!(wire);
                    proof["detailWireSha256"]=json!(global_reference::sha(operative::field(row,"detailState")?.as_bytes()));
                    proof["baseLatticeSha256"]=json!(base_lattice);proof["fieldLatticeSha256"]=json!(field);
                    proof["visiblePixels"]=json!(visible);proof["changedColorSamples"]=json!(changed);proof["actualParentAlphaPreserved"]=json!(true);
                    proof["parentCellMeanConstrained"]=json!(true);proof["baseCodecRedecoded"]=json!(false);
                }
                let answer=json!({"revision":self.source.revision(),"artworkHead":label,"artworkParentDetail":proof,"qualityAccepted":false});
                b.output(&answer)?;return Ok(answer)
            }
            Some(kind)
        }else{None};
        let parent_structure=structural_lattice::Scope::parse(q,[cw,ch],[x,y,w,h],[lw,lh],b)?;
        if let Some(scope)=parent_structure.as_ref(){
            if !source_lattice_available||!studio||!creative_coverage||correction||texture_requested||stage!="refine"||
                !matches!(artwork,Some(ArtworkPhase::IdentityGeometry|ArtworkPhase::MaterialLight))||
                ["artworkOverview","artworkParentDetail","artworkSharedDetail","artworkIdentityReferencePlans","artworkPhysicalDetail",
                 "artworkPhysicalFoundation","artworkTentativeSubjectSupport"].iter().any(|k|q.get(*k).is_some()){
                return Err("E_SCOPE: distinct same-parent structural candidate".into())
            }
            if matches!(scope.kind,"encode"|"overview-encode"){
                let count=w.checked_mul(h).and_then(|v|v.checked_mul(4)).ok_or("E_LIMIT: source structure encode")?;
                let _resident=self.reserve_external((count as u64).checked_mul(64).ok_or("E_LIMIT: source structure encode workspace")?)?;
                let pixels=scope.pixels(q,[x,y,w,h],b)?;
                let values=(0..4).flat_map(|k|pixels.chunks_exact(4).map(move|p|source_value(p,k))).collect::<Vec<_>>();
                let mut r=self.invoke_metered(&json!({"operation":op("source-encode"),"inputs":{"media":{"shape":[1,4,h,w],"values":values}}}),b,cancel.clone())?;
                self.check_output_retention(&r["dependencies"],"export",&cancel)?;
                if r["namespace"]!=self.source.namespace()||r["revision"]!=self.source.revision(){return Err("E_STALE: shared structural parent encoder".into());}
                let wire=lattice_wire(&r["result"]["outputs"]["latent"].take(),lc,lh,lw,b)?;
                let mut proof=scope.proof();proof["latentWireSha256"]=json!(global_reference::sha(wire.as_bytes()));proof["latent"]=json!(wire);
                let answer=json!({"revision":self.source.revision(),"artworkHead":label,"artworkParentStructure":proof,"qualityAccepted":false});
                b.output(&answer)?;return Ok(answer)
            }
        }
        let lattice=q.get("artworkLattice");
        let lattice_kind=if let Some(row)=lattice{
            let parent_velocity=parent_detail_kind==Some("velocity")&&artwork==Some(ArtworkPhase::FineConstruction)&&stage=="refine"&&row["kind"]=="decode";
            if !studio||!creative_coverage||correction||texture_requested||(!parent_velocity&&parent_structure.is_none()&&(artwork!=Some(ArtworkPhase::Foundation)||stage!="layout"))||
                row["schema"]!="asterion.artwork-shared-heun/1"||w%lw!=0||h%lh!=0||x%(w/lw)!=0||y%(h/lh)!=0||
                row["shape"]!=json!([1,lc,lh,lw]){
                return Err("E_SCOPE: exact shared Artwork foundation lattice".into());
            }
            Some(row["kind"].as_str().filter(|v|matches!(*v,"velocity"|"decode")).ok_or("E_TYPE: Artwork lattice action")?)
        }else{None};
        let lattice_velocity=lattice_kind==Some("velocity");
        let lattice_decode=lattice_kind==Some("decode");
        let whole_frame_velocity=lattice.and_then(|row|row.get("wholeFrameVelocity"));
        if let Some(mode)=whole_frame_velocity{
            if mode!="asterion.artwork-shared-global-velocity/1"||!lattice_velocity||x!=0||y!=0||cw<w||ch<h||(cw==w&&ch==h){
                return Err("E_SCOPE: exact shared whole-frame velocity observation".into());
            }
        }
        // Separate signed stochastic detail lattice, using the already
        // acquired base-state slice as its immutable condition. This returns
        // an actual single velocity at the supplied common Heun time, not a
        // privately integrated local tile or source raster.
        // Semantic detail context is derived from the same actual selected
        // K01/K03/K04 construction and observed-source token grammar as the
        // training course. Exact authored regions only, no inferred subject
        // position. Unmatched scope remains global rather than guessed.
        let semantic_inputs=|declared:&Value,b:&mut Budget<'_>|->Result<Option<(Value,Value,usize)>>{
            let Some(semantic)=declared.get("semanticCondition")else{return Ok(None)};
            if semantic["schema"]!=independent_detail::SEMANTIC_POLICY{return Err("E_MODEL: actual semantic detail declaration".into());}
            let width=usize::try_from(semantic["width"].as_u64().ok_or("E_MODEL: actual semantic detail width")?)?;
            let construction=&q["artworkConstruction"];let mut cue=independent_detail::cues(construction,true,false);
            if let Some(requested)=q.get("artworkDetailCompositionControls"){
                // Only those exact owner/project controls that both real
                // source-free and highband courses demonstrably consumed.
                let context=self.canvas_program(&op("context"),b)?;
                cue.extend(crate::owned_artwork_corpus::composition::detail_cues(requested,&context["artworkCompositionControls"])?);
            }
            let crop=if let Some(parent)=parent_detail{
                // Parent detail has an exact top-left original pixel frame,
                // not Foundation's center-first aspect crop. Translate
                // authored subject bounds into the actual padded lattice.
                let [vw,vh]:[usize;2]=serde_json::from_value(parent["visibleFrame"].clone())?;
                Some([0,0,vw,vh])
            }else if let Some(scope)=q.get("artworkDetailSemanticFrame"){if !lattice_decode{return Err("E_SCOPE: shared semantic detail scope".into())}Some(scoped_context::foundation_crop(scope,[cw,ch])?)}else{None};
            if artwork==Some(ArtworkPhase::FineConstruction)||crop.is_some(){
                let mut local=Vec::new();let mut complete=true;
                for character in construction["characters"].as_array().into_iter().flatten(){
                    b.branch()?;let Some(id)=character["id"].as_str().filter(|v|!v.is_empty())else{complete=false;break};
                    let Some(mut rect)=scene_review::subject_bounds(&construction["scene"],id,b)?else{complete=false;break};
                    if let Some([fx,fy,fw,fh])=crop{rect=[(fx as f64+rect[0]*fw as f64)/cw as f64,(fy as f64+rect[1]*fh as f64)/ch as f64,
                        (fx as f64+rect[2]*fw as f64)/cw as f64,(fy as f64+rect[3]*fh as f64)/ch as f64];}
                    local.push(independent_detail::Cue{term:format!("local character {}",id.trim()),bounds:Some(rect)});
                }
                if complete{cue.extend(local);}
            }
            let position=if declared["globalDetailPosition"]["schema"]==independent_detail::POSITION_POLICY&&
                declared["globalDetailPosition"]["actualWholeOverviewTeacher"]==true&&declared["globalDetailPosition"]["actualNativeDetailTeacher"]==true{
                let frame=crop.unwrap_or([0,0,cw,ch]);
                let f=usize::try_from(declared["pixelCell"].as_u64().ok_or("E_INTEGRITY: actual global detail coordinate stride")?)?;
                Some(independent_detail::PositionFrame::serving([x,y,w,h],frame,f)?)
            }else{None};
            let (features,support,active,_)=independent_detail::semantic_field_positioned(width,lh,lw,&cue,[x,y,w,h],[cw,ch],position,b)?;
            Ok(Some((features,support,active)))
        };
        let shared_detail=q.get("artworkSharedDetail");
        if let Some(row)=shared_detail{
            let Some((declared,g))=independent_config.as_ref()else{return Err("E_SCOPE: acquired shared detail field".into())};
            if !lattice_decode||!independent_requested||row["schema"]!="asterion.artwork-shared-independent-detail/1"||
                !matches!(row["kind"].as_str(),Some("velocity"|"decode"))||row["shape"]!=declared["state"]||
                x%g.f!=0||y%g.f!=0||q.get("rgba").is_some()||x.checked_add(w).is_none_or(|v|v>cw)||y.checked_add(h).is_none_or(|v|v>ch){
                return Err("E_SCOPE: exact shared independent detail lattice".into());
            }
            if row["kind"]=="velocity"{
                let shape=crate::owned_inference::integers(&declared["state"])?;
                let count=crate::owned_inference::extent(&shape)? as u64;
                let _detail=self.reserve_external(count.checked_mul(48).ok_or("E_LIMIT: shared independent detail velocity workspace")?)?;
                let time=row["time"].as_f64().filter(|v|v.is_finite()&&(0.0..=1.0).contains(v)).ok_or("E_RANGE: shared detail time")? as f32;
                let state=lattice_tensor(&row["state"],shape[1],lh,lw,b)?;
                let latent=lattice_tensor(&q["artworkLattice"]["state"],lc,lh,lw,b)?;
                let mut tensors=json!({"latent":latent,"state":state,"time":{"shape":[1],"values":[time]}});
                let semantic=semantic_inputs(declared,b)?;let mut semantic_cells=0usize;
                if let Some((features,support,active))=semantic{tensors[independent_detail::SEMANTIC]=features;tensors[independent_detail::SEMANTIC_SUPPORT]=support;semantic_cells=active;}
                let mut r=self.invoke_metered(&json!({"operation":op("detail-flow"),"inputs":{"tensors":tensors,"controls":{"artworkVelocityProbe":true}}}),b,cancel.clone())?;
                self.check_output_retention(&r["dependencies"],"export",&cancel)?;
                if r["namespace"]!=self.source.namespace()||r["revision"]!=self.source.revision()||r["result"]["artworkVelocityProbe"]!=true{
                    return Err("E_INTEGRITY: actual acquired shared independent detail velocity".into());
                }
                let velocity=lattice_wire(&r["result"]["outputs"]["state"].take(),shape[1],lh,lw,b)?;
                let mut answer=json!({"revision":self.source.revision(),"artworkHead":label,"artworkSharedDetail":{
                    "schema":"asterion.artwork-shared-independent-detail/1","kind":"velocity","time":time,"shape":shape,
                    "inputWireSha256":format!("{:x}",Sha256::digest(operative::field(row,"state")?.as_bytes())),
                    "latentWireSha256":format!("{:x}",Sha256::digest(operative::field(&q["artworkLattice"],"state")?.as_bytes())),
                    "globalCell":[x/g.f,y/g.f],"velocity":velocity,"semanticContextCells":semantic_cells},"qualityAccepted":false});
                if let Some(parent)=parent_detail{answer["artworkParentDetail"]=json!({"schema":"asterion.artwork-parent-shared-detail/1","kind":"velocity",
                    "parentRasterSha256":parent["parentRasterSha256"],"visibleFrame":parent["visibleFrame"],"frame":[cw,ch],
                    "baseLatticeSha256":parent["baseLatticeSha256"],"globalCell":[x/g.f,y/g.f],"claimsCanonicalTruth":false});}
                b.output(&answer)?;return Ok(answer)
            }
        }
        let n=w*h;
        let reserve=(n*channels*240+lc*lh*lw*192+slots*dim*192+1048576)as u64;
        let _held=match self.reserve_external(reserve){Ok(v)=>v,Err(_)=>{
            *self.artwork_physical_detail_cache.borrow_mut()=None;*self.artwork_physical_feature_cache.borrow_mut()=None;self.artwork_k01_reference_cache.borrow_mut().clear();self.reserve_external(reserve)?}};
        b.charge((n*1024+lc*lh*lw*2048+slots*dim*12)as u64,0)?;
        let call=|name:&str,input:Value,b:&mut Budget<'_>|->Result<Value>{
            let request=json!({"operation":op(name),"inputs":input});
            let mut r=match self.invoke_metered(&request,b,cancel.clone()){
                Ok(v)=>v,Err(e)=>{
                    let msg=e.to_string();if (self.artwork_physical_detail_cache.borrow().is_none()&&self.artwork_physical_feature_cache.borrow().is_none()&&self.artwork_k01_reference_cache.borrow().is_empty())||
                        !(msg.contains("memory")||msg.contains("workspace")||msg.contains("resident")||msg.contains("allocation")){return Err(e);}
                    // The already admitted input is unchanged. Free optional
                    // physical preparation before retrying the exact same
                    // acquired source/flow/decoder call, never duplicate the
                    // large tensor or substitute a different render.
                    *self.artwork_physical_detail_cache.borrow_mut()=None;*self.artwork_physical_feature_cache.borrow_mut()=None;self.artwork_k01_reference_cache.borrow_mut().clear();
                    self.invoke_metered(&request,b,cancel.clone())?
                }
            };
            self.check_output_retention(&r["dependencies"],"export",&cancel)?;
            if r["namespace"]!=self.source.namespace()||r["revision"]!=self.source.revision(){
                return Err("E_STALE: canvas producer changed".into())
            }
            Ok(r["result"].take())
        };
        // Controlled component substitution across separately admitted
        // revisions. Intermediate activations are ephemeral, never weights.
        // Each call has the same output lease and shape checks as layout.
        let emit=|key:&str,data:Value,b:&mut Budget<'_>|->Result<Value>{
            let mut answer=json!({"revision":self.source.revision(),"qualityAccepted":false});
            answer[key]=data;
            b.output(&answer)?;
            Ok(answer)
        };
        let scene_registration=q.get("artworkSceneRegistration");
        let light_registration=q.get("artworkLightRegistration");
        let style_registration=q.get("artworkStyleRegistration");
        if style_registration.is_some()&&(style_registration.and_then(Value::as_str)!=Some(theme_raster::STYLE_FIELD)||scene_registration.is_some()||light_registration.is_some()||
            artwork!=Some(ArtworkPhase::MaterialLight)||q["artworkOverview"]["schema"]!=global_reference::SCHEMA){return Err("E_SCOPE: actual regional Style field".into());}
        if scene_registration.is_some()&&(!matches!(scene_registration.and_then(Value::as_str),Some(theme_raster::REGISTRATION|theme_raster::AXIS_LAYOUT))||
            artwork!=Some(ArtworkPhase::IdentityGeometry)||q["artworkOverview"]["schema"]!=global_reference::SCHEMA){return Err("E_SCOPE: actual Theme whole-parent scene registration".into());}
        if light_registration.is_some()&&(light_registration.and_then(Value::as_str)!=Some(theme_raster::LIGHT_FIELD)||scene_registration.is_some()||
            artwork!=Some(ArtworkPhase::MaterialLight)||q["artworkOverview"]["schema"]!=global_reference::SCHEMA){return Err("E_SCOPE: actual authored Theme light field".into());}
        let late_global=q.get("artworkLateGlobalRefinement");
        if late_global.is_some()&&(late_global.and_then(Value::as_str)!=Some("asterion.artwork-late-global-field/1")||
            q["artworkOverview"]["schema"]!=global_reference::SCHEMA||q["artworkOverview"]["lateGlobalRefinement"]!="asterion.artwork-late-global-field/1"||
            !matches!(artwork,Some(ArtworkPhase::FineConstruction|ArtworkPhase::FinalCoherence))||scene_registration.is_some()||light_registration.is_some()||style_registration.is_some()){
            return Err("E_SCOPE: actual late whole-parent Artwork context".into());
        }
        let global_band=q["artworkGlobalBand"]==crate::owned_inference::artwork_frame::BAND;
        if q.get("artworkGlobalBand").is_some()&&(!global_band||!matches!(q["artworkOverview"]["schema"].as_str(),Some("asterion.artwork-parent-overview/2"|"asterion.artwork-parent-overview/3"|"asterion.artwork-physical-reference/1"))){
            return Err("E_SCOPE: actual registered Artwork coarse-band velocity".into());
        }
        let global_weight=if q.get("artworkOverview").is_some(){
            if !studio||stage!="refine"||!creative_coverage{return Err("E_SCOPE: Artwork wider parent context needs a creative refinement".into());}
            Some(artwork.and_then(|p|p.global_context_weight(late_global.is_some())).ok_or("E_SCOPE: wider context requires spatial/material or versioned late phase")?)
        }else{None};
        if !matches!(q["artworkOverview"]["schema"].as_str(),Some(global_reference::SCHEMA|physical_reference::VIEW)){*self.artwork_global_reference_cache.borrow_mut()=None;}
        let texture_input=|raster:&[u8],b:&mut Budget<'_>|->Result<Value>{
            let _work=if trained_texture{Some(self.reserve_external((n as u64).checked_mul(channels as u64).and_then(|v|v.checked_mul(2*std::mem::size_of::<Value>()as u64+4)).and_then(|v|v.checked_add((w as u64).checked_mul(160)?)).and_then(|v|v.checked_add(65536+16384+4096)).ok_or("E_LIMIT: actual trained texture input workset")?)?)}else{None};
            let values=(0..channels).flat_map(|k|raster.chunks_exact(4).map(move|p|source_value(p,k))).collect::<Vec<_>>();
            let tensor=json!({"shape":[1,channels,h,w],"values":values});
            if !trained_texture{return Ok(tensor);}
            let scale=texture_scale.ok_or("E_MODEL: actual signed texture reduction")?;
            if x%(scale as usize)!=0||y%(scale as usize)!=0{return Err("E_RESOURCE_EXHAUSTED: globally registered trained texture input phase".into());}
            let valid=json!([channels,h.min(ch.saturating_sub(y)),w.min(cw.saturating_sub(x))]);
            crate::native_artwork_texture::serving_input(&tensor,&valid,&json!(scale),&json!(global_reference::sha(raster)),b)
        };
        let mut relation_receipt=Value::Null;let mut literal_receipt=Value::Null;let mut scoped_receipt=Value::Null;
        let mut source=None;let mut executed_specialist_route=Value::Null;let mut executed_packed_route=Value::Null;let mut packed_raster=None;let mut reference_applied=None;let mut global_reference_receipt=None;let mut physical_reference_receipt=None;let mut physical_detail_receipt=None;let mut physical_foundation_receipt=None;let mut owner_layout_receipt=None;let mut owner_bank_receipt=None;let mut _global_latent_copy=None;
        let mut physical_packed_input=None::<(Vec<u8>,Vec<f32>,Vec<[f64;4]>,memory::Reservation)>;
        let fine_reference=q["artworkFineReference"]==true;
        let compose_identity_global=identity_global_composition(q,global_weight.is_some())?;
        let compose_physical_global=physical_global_composition(q,global_weight.is_some())?;
        let reference_phase=if fine_reference{ArtworkPhase::FineConstruction}else{ArtworkPhase::IdentityGeometry};
        if fine_reference&&q.get("artworkIdentityReferencePlans").is_none(){return Err("E_SCOPE: actual current-parent fine reference plans required".into());}
        if q.get("artworkIdentityReferencePlans").is_some()&&(!studio||!creative_coverage||artwork!=Some(reference_phase)||stage!="refine"||texture_requested||(global_weight.is_some()&&!compose_identity_global)){
            return Err("E_SCOPE: actual K01 reference-conditioned identity or fine candidate".into());}
        let partitioned_physical=q["artworkPhysicalDetail"]["subjectPartition"]==physical_reference::PARTITION;
        if q["artworkPhysicalDetail"].get("subjectPartition").is_some()&&!partitioned_physical{return Err("E_SCOPE: actual physical Character partition protocol".into());}
        if q.get("artworkPhysicalDetail").is_some()&&(!studio||!creative_coverage||correction||texture_requested||(global_weight.is_some()&&!compose_physical_global)||lattice_kind.is_some()||
            artwork!=Some(ArtworkPhase::FineConstruction)||stage!="refine"||(q.get("artworkIdentityReferencePlans").is_some()&&(!partitioned_physical||!fine_reference))){
            return Err("E_SCOPE: actual authored fine-construction local physical hypothesis".into());}
        let specialist_selection=q.get("artworkSpecialists");
        let state=if lattice_decode{
            if let Some(scope)=parent_structure.as_ref(){
                source=Some(scope.pixels(q,[x,y,w,h],b)?);
            }
            lattice_tensor(&q["artworkLattice"]["state"],lc,lh,lw,b)?
        }else if texture_requested{
            let rgba=bytes(operative::field(q,"rgba")?,n*4)?;
            let input=json!({"media":texture_input(&rgba,b)?});
            source=Some(rgba);
            if packed_requested{
                let input=if let Some(active)=packed_selection{json!({"tensors":input,"controls":{"activeSpecialists":active}})}else{input};
                let mut detail=call("texture-detail",input,b)?;
                if let Some(active)=packed_selection{
                    executed_packed_route=detail["specialistRouting"].take();
                    let requested:BTreeSet<String>=serde_json::from_value(active.clone())?;
                    let actual:BTreeSet<String>=serde_json::from_value(executed_packed_route["active"].clone())?;
                    if executed_packed_route["schema"]!="asterion.explicit-specialist-route/1"||requested!=actual{
                        return Err("E_INTEGRITY: actual packed Artwork specialist kernel route".into());
                    }
                }
                let media=detail["outputs"]["media"].take();
                if media["shape"]!=json!([1,channels,h,w])||detail["outputs"]["residual"]["shape"]!=json!([1,channels,h,w]){
                    return Err("E_SHAPE: actual packed Artwork learned reconstruction".into());
                }
                packed_raster=Some(media);Value::Null
            }else{
                let mut encoded=call("source-encode",input,b)?;
                let latent=encoded["outputs"]["latent"].take();
                if latent["shape"]!=json!([1,lc,lh,lw]){return Err("E_SHAPE: acquired texture codec parent".into());}
                latent
            }
        }else if stage=="decodeProbe"{
            let state=&q["state"];
            if state["shape"]!=json!([1,lc,lh,lw])||state["values"].as_array().is_none_or(|a|a.len()!=lc*lh*lw){
                return Err("E_SHAPE: intervention latent".into())
            }
            state.clone()
        }else{
        let supplied=operative::field(q,"instruction")?;
        let independent=supplied.is_empty()&&studio&&artwork.is_some();
        if supplied.trim().is_empty()&&!independent{return Err("E_TYPE: empty image instruction outside independent Artwork production".into())}
        let ordinary=if studio&&artwork.is_some()&&(independent||matches!(supplied,"Original anime illustration"|"Original realistic photograph")){
            let context=self.canvas_program(&op("context"),b)?;
            if complete_direction{crate::owned_artwork_corpus::ordinary_full_direction(&q["artworkConstruction"],&context,b)?}
            else{crate::owned_artwork_corpus::ordinary_direction(&q["artworkConstruction"],&context,b)?}
        }else{None};
        let text=ordinary.as_deref().unwrap_or(supplied);
        let context_key=if (artwork.is_some()||correction) && q.get("artworkConstruction").is_some(){
            let mut identity=json!({"revision":self.source.revision(),"instruction":text,"construction":q["artworkConstruction"],"head":label});
            if complete_direction{identity["literalCourse"]=json!(literal_direction::SCHEMA);identity["suppliedInstruction"]=json!(supplied);}
            Some(operative::digest_metered(if relational_context{"asterion.artwork-native-relational-context/1"}else{"asterion.artwork-native-context/1"},&identity,&mut |n|b.charge(n,0))?)
        }else{None};
        let mut _cached_copy=None;
        let cached={let held=self.artwork_context_cache.borrow();
            if let Some(v)=held.as_ref().filter(|v|context_key.as_ref()==Some(&v.key)){
                _cached_copy=Some(self.reserve_external(v.bytes)?);
                Some((v.primary.clone(),v.pages.clone(),v.bytes))
            }else{None}};
        let (primary,mut construction_pages)=if let Some((primary,pages,bytes))=cached{
            b.charge(bytes.div_ceil(16)+1,0)?;(primary,pages)
        }else{
        let per_page=(slots*dim+slots)as u64*40+8192;
        let page_limit=b.limits.memory_bytes/4;
        let (mut brief_pages,mut literal_course)=if complete_direction{
            let program=self.canvas_program(&op("context"),b)?;
            let spans=literal_direction::pages(text,&program,b)?;
            let page_bytes=per_page.checked_mul(spans.len()as u64).ok_or("E_LIMIT: complete acquired literal context pages")?;
            if page_bytes>page_limit{return Err("E_RESOURCE_EXHAUSTED: complete acquired literal context storage".into())}
            let mut briefs=Vec::new();let mut receipts=Vec::new();
            for span in spans{
                b.check()?;
                let brief=call("context",json!({"text":&text[span.start..span.end]}),b)?;
                if brief["tokenCount"]!=json!(span.tokens){return Err("E_INTEGRITY: actual acquired literal page token extent".into())}
                briefs.push(brief);receipts.push(span.wire(text));
            }
            let disjoint=receipts.iter().filter(|row|row["bridge"]==false).count();
            let proof=json!({"schema":literal_direction::SCHEMA,"suppliedInstructionSha256":global_reference::sha(supplied.as_bytes()),
                "sourceSha256":global_reference::sha(text.as_bytes()),"sourceBytes":text.len(),"ordinaryKnowledgeDirection":ordinary.is_some(),
                "pages":receipts,"disjointPages":disjoint,"bridgePages":briefs.len()-disjoint,"actualAcquiredEncoderPages":briefs.len(),
                "inventedText":false,"truncated":false});
            (briefs,Some(proof))
        }else{
            (vec![if stage=="flowProbe"{q["brief"].clone()}else{call("context",json!({"text":text}),b)?}],None)
        };
        let t=axis(&brief_pages[0]["context"]["shape"][1],slots)?;
        for brief in &mut brief_pages{
            if brief["context"]["shape"]!=json!([1,t,dim])||brief["mask"]["shape"]!=json!([1,1,1,t]){
                return Err("E_SHAPE: visual context".into())
            }
            for (port,stride,shape) in [("context",dim,json!([1,slots,dim])),("mask",1,json!([1,1,1,slots]))]{
                let v=brief[port]["values"].as_array_mut().filter(|v|v.len()==t*stride).ok_or("E_SHAPE: acquired text features")?;
                v.resize(slots*stride,json!(0));brief[port]["shape"]=shape;
            }
        }
        if stage=="contextProbe"{return emit("brief",brief_pages.remove(0),b)}
        let mut construction_pages=Vec::<Value>::new();let mut relation_course=None;
        if let Some(construction)=q.get("artworkConstruction"){
            if artwork.is_none()&&!correction{return Err("E_SCOPE: native Artwork construction is not a generic canvas override".into())}
            let graph=self.canvas_program(&op("native-construction"),b)?;
            let labels=&graph["inputs"]["labels"]["shape"];
            let mut profile=json!({"construction":{"nodes":labels[1],"label_tokens":labels[2]}});
            let encoder=self.canvas_program(&op("context"),b)?;
            // Select actual signed acquired projection, never a caller
            // override; historical model/page contracts remain unchanged.
            if encoder["artworkCorpusFlowProjection"]["selfSupervision"]["preciseNumericFields"]==crate::owned_artwork_corpus::typed_observation::NUMERIC_POLICY{
                profile["corpusFlowProjection"]["selfSupervision"]["preciseNumericFields"]=json!(crate::owned_artwork_corpus::typed_observation::NUMERIC_POLICY);
            }
            if encoder["artworkCorpusFlowProjection"]["selfSupervision"]["subjectPartitionFields"]==crate::owned_artwork_corpus::typed_observation::SUBJECT_POLICY{
                profile["corpusFlowProjection"]["selfSupervision"]["subjectPartitionFields"]=json!(crate::owned_artwork_corpus::typed_observation::SUBJECT_POLICY);
            }
            let native_nodes=axis(&labels[1],slots)?;
            if t.checked_add(native_nodes).is_none_or(|v|v>slots){return Err("E_SHAPE: acquired visual context and construction slots".into())}
            // The Theme projection's exact retained JSON wire authenticates
            // the structured observation at review time. It is not a second
            // artistic instruction or another set of native context tokens.
            let mut _theme_context_reservation=None;
            let semantic_construction=if construction.get("themeRasterWire").is_some()||construction.get("styleReferenceWire").is_some(){
                let extent=crate::native_program::value_bytes(construction,b.limits.memory_bytes,0)?;
                _theme_context_reservation=Some(self.reserve_external(extent)?);
                Some(Value::Object(construction.as_object().ok_or("E_SCOPE: actual Artwork construction")?.iter()
                    .filter(|(key,_)|!matches!(key.as_str(),"themeRasterWire"|"styleReferenceWire")).map(|(key,value)|(key.clone(),value.clone())).collect()))
            }else{None};
            let encode_page=|mut fields:Value,b:&mut Budget<'_>|->Result<()>{
                let size=per_page.checked_mul((construction_pages.len()+if complete_direction&&brief_pages.len()>1{brief_pages.len()}else{0})as u64+1).ok_or("E_LIMIT: artwork context pages")?;
                if size>page_limit{return Err("E_RESOURCE_EXHAUSTED: complete artwork context storage".into())}
                let attributes=fields.as_object_mut().ok_or("E_TYPE: actual typed context fields")?;
                let appearance=attributes.remove("appearanceSubjectIndex");let subject=attributes.remove("subjectScopeIndex");
                let encoded=call("native-construction",fields,b)?;
                let outputs=&encoded["outputs"];
                if outputs["context"]["shape"]!=json!([1,native_nodes,dim])||outputs["mask"]["shape"]!=json!([1,1,1,native_nodes]){
                    return Err("E_SHAPE: learned native artwork context".into())
                }
                // Typed observation pages still carry direct captured text.
                // Distribute exact literal pages across typed pages and keep
                // all literal pages globally too, so no local subject scope
                // can suppress part of a long authored instruction.
                let brief=&brief_pages[construction_pages.len()%brief_pages.len()];
                let mut native=brief["context"].clone();let mut mask=brief["mask"].clone();
                for (target,name,offset,count) in [(&mut native,"context",t*dim,native_nodes*dim),(&mut mask,"mask",t,native_nodes)]{
                    let values=outputs[name]["values"].as_array().filter(|v|v.len()==count).ok_or("E_SHAPE: native artwork context samples")?;
                    let dest=target["values"].as_array_mut().ok_or("E_SHAPE: visual context buffer")?;
                    dest[offset..offset+count].clone_from_slice(values);
                }
                let mut page=json!({"native":native,"native_mask":mask});
                if let Some(index)=appearance{page["appearanceSubjectIndex"]=index;}
                if let Some(index)=subject{page["subjectScopeIndex"]=index;}
                construction_pages.push(page);Ok(())
            };
            let actual=semantic_construction.as_ref().unwrap_or(construction);
            if relational_context{
                let (count,bridges)=crate::native_session::initial_acquisition::visual_scoped_relational_pages(actual,&profile,&encoder["tokenizer"]["merges"],b,encode_page)?;
                relation_course=Some(json!({"schema":crate::native_session::initial_acquisition::RELATIONAL_PAGES,"sourceCurriculum":crate::owned_artwork_corpus::typed_observation::RELATIONAL_POLICY,
                    "basePages":count-bridges,"actualBridgePages":bridges,"totalPages":count,"actualAcquiredEncoderExecuted":true,"originalSegmentsRetained":true}));
                if crate::owned_artwork_corpus::typed_observation::numeric_enabled(&profile){
                    relation_course.as_mut().unwrap()["numericProjection"]=json!(crate::owned_artwork_corpus::typed_observation::NUMERIC_POLICY);
                }
                if crate::owned_artwork_corpus::typed_observation::subject_enabled(&profile){
                    relation_course.as_mut().unwrap()["subjectPartition"]=json!(crate::owned_artwork_corpus::typed_observation::SUBJECT_POLICY);
                }
            }else{crate::native_session::initial_acquisition::visual_field_pages(actual,&profile,&encoder["tokenizer"]["merges"],b,encode_page)?;}
        }
            let typed=!construction_pages.is_empty();
            let mut primary=if !typed{json!({"native":brief_pages[0]["context"],"native_mask":brief_pages[0]["mask"]})}else{construction_pages.remove(0)};
            if let Some(proof)=literal_course.as_mut(){
                // Keep all literal pages globally if there is more than
                // one. The primary typed page is always separately bound;
                // do not falsely count literal pages as acquired geometry.
                let start=if typed{0}else{1};
                let auxiliary=if brief_pages.len()>1{brief_pages.len()-start}else{0};
                let total=construction_pages.len().checked_add(1).and_then(|v|v.checked_add(auxiliary)).ok_or("E_LIMIT: complete Artwork context roster")?;
                if per_page.checked_mul(total as u64).is_none_or(|v|v>page_limit){return Err("E_RESOURCE_EXHAUSTED: combined complete literal and typed Artwork context storage".into())}
                if auxiliary>0{for page in brief_pages.iter().skip(start){
                    construction_pages.push(json!({"native":page["context"],"native_mask":page["mask"]}));
                }}
                proof["auxiliaryGlobalPages"]=json!(auxiliary);proof["completeContextRosterPages"]=json!(total);
                primary["literalDirection"]=proof.clone();
                if let Some(course)=relation_course.as_mut(){course["literalDirectionAuxiliaryPages"]=json!(auxiliary);}
            }
            if let Some(proof)=relation_course{primary["relationalContext"]=proof;}
            if let Some(key)=context_key{
                let size=construction_pages.iter().try_fold(crate::native_program::value_bytes(&primary,b.limits.memory_bytes,0)?,|sum,v|->Result<u64>{
                    sum.checked_add(crate::native_program::value_bytes(v,b.limits.memory_bytes,0)?).ok_or_else(||"E_LIMIT: retained Artwork context".into())})?;
                *self.artwork_context_cache.borrow_mut()=None;
                if let Ok(reservation)=self.reserve_external(size){
                    *self.artwork_context_cache.borrow_mut()=Some(ArtworkContextCache{key,primary:primary.clone(),pages:construction_pages.clone(),bytes:size,_reservation:reservation});
                }
            }
            (primary,construction_pages)
        };
        if complete_direction{literal_receipt=primary.get("literalDirection").filter(|v|v["schema"]==literal_direction::SCHEMA).ok_or("E_EVIDENCE: exact complete literal context course")?.clone();}
        if relational_context{relation_receipt=primary.get("relationalContext").filter(|v|v["schema"]==crate::native_session::initial_acquisition::RELATIONAL_PAGES).ok_or("E_EVIDENCE: actual relational context course")?.clone();}
        let mut _scoped_memory=None;
        let scoped_weights=if scoped_context||foundation_scope.is_some(){
            let key=if foundation_scope.is_some(){"subjectScopeIndex"}else{"appearanceSubjectIndex"};
            let subjects=construction_pages.iter().filter_map(|v|v[key].as_u64()).collect::<std::collections::BTreeSet<_>>().len();
            let bytes=(subjects as u64).checked_mul(lh as u64).and_then(|v|v.checked_mul(lw as u64)).and_then(|v|v.checked_mul(2*(std::mem::size_of::<Value>()as u64+4))).and_then(|v|v.checked_add(construction_pages.len()as u64*64)).ok_or("E_LIMIT: actual local appearance scope workspace")?;
            if bytes>0{_scoped_memory=Some(self.reserve_external(bytes)?);}
            let (pages,weights,proof)=if let Some(frame)=foundation_scope{
                scoped_context::route_foundation(construction_pages,&q["artworkConstruction"],if whole_frame_velocity.is_some(){[0,0,cw,ch]}else{[x,y,w,h]},[cw,ch],[lw,lh],frame,hybrid_subjects,b)?
            }else if let Some(scope)=parent_structure.as_ref(){
                scoped_context::route(construction_pages,&q["artworkConstruction"],
                    if whole_frame_velocity.is_some(){[0,0,cw,ch]}else{[x,y,w,h]},scope.visible,[lw,lh],hybrid_subjects,b)?
            }else if let Some(support)=q.get("artworkTentativeSubjectSupport"){
                if !matches!(artwork,Some(ArtworkPhase::FineConstruction|ArtworkPhase::FinalCoherence))||support["producerRevision"]!=self.source.revision()||
                    support["artworkHead"]!=label||support["candidateSha256"]!=q["artworkTentativeParentSha256"]{
                    return Err("E_STALE: actual tentative subject support belongs to another candidate".into());
                }
                scoped_context::route_tentative(construction_pages,&q["artworkConstruction"],[x,y,w,h],[cw,ch],[lw,lh],support,hybrid_subjects,b)?
            }else{scoped_context::route(construction_pages,&q["artworkConstruction"],[x,y,w,h],[cw,ch],[lw,lh],hybrid_subjects,b)?};
            construction_pages=pages;scoped_receipt=proof;Some(weights)
        }else{
            // Scope annotations are private acquired-page metadata, never
            // a new tensor input or changed legacy field evaluation.
            for page in &mut construction_pages{if let Some(row)=page.as_object_mut(){row.remove("appearanceSubjectIndex");row.remove("subjectScopeIndex");}}
            None
        };
        if lattice_velocity{
            let time=q["artworkLattice"]["time"].as_f64().filter(|v|v.is_finite()&&(0.0..=1.0).contains(v)).ok_or("E_RANGE: lattice time")? as f32;
            let state=lattice_tensor(&q["artworkLattice"]["state"],lc,lh,lw,b)?;
            let digest=format!("{:x}",Sha256::digest(operative::field(&q["artworkLattice"],"state")?.as_bytes()));
            let mut controls=json!({"artworkVelocityProbe":true,"artworkContexts":construction_pages});
            if let Some(weights)=scoped_weights{controls["artworkContextWeights"]=weights;}
            if let Some(steps)=steps{controls["steps"]=json!(steps);}
            if let Some(active)=specialist_selection{controls["activeSpecialists"]=active.clone();}
            let mut tensors=json!({"native":primary["native"],"native_mask":primary["native_mask"],"state":state,"time":{"shape":[1],"values":[time]}});
            let operation=if let Some(scope)=parent_structure.as_ref(){
                tensors["source"]=scope.source(lc,lh,lw,b)?;
                controls["artworkSourceVelocityProbe"]=json!(true);"flow-source"
            }else{"flow"};
            let mut result=call(operation,json!({"tensors":tensors,"controls":controls}),b)?;
            if result["artworkVelocityProbe"]!=true||parent_structure.is_some()&&result["artworkSourceVelocityProbe"]!=true{
                return Err("E_INTEGRITY: acquired flow did not return an actual velocity observation".into());
            }
            let velocity=lattice_wire(&result["outputs"]["state"].take(),lc,lh,lw,b)?;
            let mut answer=json!({"revision":self.source.revision(),"artworkHead":label,"artworkLattice":{"schema":"asterion.artwork-shared-heun/1",
                "kind":"velocity","time":time,"shape":[1,lc,lh,lw],"inputWireSha256":digest,"velocity":velocity},"qualityAccepted":false});
            if let Some(scope)=parent_structure.as_ref(){
                let mut proof=scope.proof();proof["sourceConditionedVelocityExecuted"]=json!(true);
                if scoped_context{
                    if result["artworkScopedContextExecuted"]!=scoped_context::SCHEMA{return Err("E_INTEGRITY: exact parent scoped structural field".into())}
                    proof["subjectContext"]=scoped_receipt.clone();
                }
                answer["artworkParentStructure"]=proof;
            }
            if whole_frame_velocity.is_some(){answer["artworkLattice"]["wholeFrameVelocity"]=json!("asterion.artwork-shared-global-velocity/1");answer["artworkLattice"]["wholeFrame"]=json!([cw,ch]);}
            if specialist_selection.is_some(){answer["artworkSpecialistRouting"]=result["specialistRouting"].take();}
            if relational_context{answer["artworkRelationalContext"]=relation_receipt.clone();}
            if complete_direction{literal_receipt["actualLiteralFlowExecuted"]=json!(true);answer["artworkCompleteDirection"]=literal_receipt.clone();}
            if foundation_scope.is_some(){
                if result["artworkScopedContextExecuted"]!=scoped_context::SCHEMA{return Err("E_INTEGRITY: actual source-free authored subject field was not executed".into());}
                answer["artworkFoundationSubjectContext"]=scoped_receipt;
            }
            b.output(&answer)?;return Ok(answer)
        }
        let seed=bytes(operative::field(q,"seed")?,32)?;
        let mut key=Sha256::new();
        key.update(b"asterion.canvas-noise/1");key.update(seed);
        key.update((cw as u64).to_le_bytes());key.update((ch as u64).to_le_bytes());
        // Coordinates use numerator units of the latent lattice, including
        // origins between cells. Bilinear noise is variance-normalized.
        let mut noise=Vec::with_capacity(lc*lh*lw);
        let (sx,sy)=(x as u64*lw as u64,y as u64*lh as u64);
        let fx=(sx%w as u64)as f64/w as f64;let fy=(sy%h as u64)as f64/h as f64;
        let (ox,oy)=(usize::try_from(sx/w as u64)?,usize::try_from(sy/h as u64)?);
        if ox.checked_add(lw).is_none()||oy.checked_add(lh).is_none(){
            return Err("E_LIMIT: latent lattice coordinate extent".into())
        }
        for c in 0..lc{for j in 0..lh{
            b.check()?;
            for i in 0..lw{
                let u=ox+i;let v=oy+j;
                let mut a=0.;let mut z=0.;
                for (dx,s) in [(0,1.-fx),(1,fx)]{for (dy,r) in [(0,1.-fy),(1,fy)]{
                    if s*r>0.{a+=s*r*gaussian(&key,c,u+dx,v+dy);z+=(s*r).powi(2);}
                }}
                noise.push((a/libm::sqrt(z)) as f32);
            }
        }}
        let mut args=json!({"native":primary["native"],"native_mask":primary["native_mask"],
            "state":{"shape":[1,lc,lh,lw],"values":noise},"time":{"shape":[1],"values":[0]}});
        drop(noise);
        if let Some(view)=owner_layout{
            let original=operative::field(view,"originalSha256")?;
            let raw=bytes(operative::field(view,"rgba")?,n*4)?;
            let projection=global_reference::sha(&raw);
            if view["schema"]!="asterion.artwork-owner-layout/1"||view["projectionSha256"]!=projection||
                view["width"]!=json!(w)||view["height"]!=json!(h)||original.len()!=64||!original.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')){
                return Err("E_INTEGRITY: exact owner layout projection".into());
            }
            let values=(0..channels).flat_map(|k|raw.chunks_exact(4).map(move|p|source_value(p,k))).collect::<Vec<_>>();
            let mut encoded=call("source-encode",json!({"media":{"shape":[1,channels,h,w],"values":values}}),b)?;
            args["source"]=encoded["outputs"]["latent"].take();
            if args["source"]["shape"]!=json!([1,lc,lh,lw]){return Err("E_SHAPE: owner layout encoder latent".into());}
            let wire=lattice_wire(&args["source"],lc,lh,lw,b)?;
            owner_layout_receipt=Some(json!({"schema":"asterion.artwork-owner-layout/1","originalSha256":original,
                "projectionSha256":projection,"latentSha256":global_reference::sha(wire.as_bytes()),"sourceEncoderExecuted":true,"rawSourcePixelsPasted":false}));
        }else if let Some(view)=physical_foundation{
            let receipt=physical_reference::verify(&q["artworkConstruction"],view,self.source.revision(),label,cw,ch)?;
            let u=axis(&view["width"],w)?;let v=axis(&view["height"],h)?;
            let raw=bytes(operative::field(view,"rgba")?,u*v*4)?;
            let observation=global_reference::Observation::parse(view,&raw,cw,ch,u,v,self.source.revision(),label)?;
            drop(raw);
            let (media,crop)=physical_foundation_media(view,w,h,cw,ch,channels,b)?;
            let mut encoded=call("source-encode",json!({"media":media}),b)?;
            args["source"]=encoded["outputs"]["latent"].take();
            if args["source"]["shape"]!=json!([1,lc,lh,lw]){return Err("E_SHAPE: acquired authored camera source latent".into());}
            let wire=lattice_wire(&args["source"],lc,lh,lw,b)?;
            physical_foundation_receipt=Some(json!({"schema":"asterion.artwork-authored-camera-foundation/1","source":receipt["source"],
                "physicalReceiptSha256":view["physicalReceiptSha256"],"projectionSha256":observation.projection,"canvas":[cw,ch],
                "nativeResolution":[w,h],"nativeCrop":crop,"sourceLatentSha256":global_reference::sha(wire.as_bytes()),"sourceEncoderExecuted":true,"rawSourcePixelsPasted":false,
                "artisticAcceptance":"unreviewed"}));
        }else if !overview{
            let rgba=bytes(operative::field(q,"rgba")?,n*4)?;
            let values=(0..channels).flat_map(|k|rgba.chunks_exact(4).map(move|p|source_value(p,k))).collect::<Vec<_>>();
            let mut encoded=call("source-encode",json!({"media":{"shape":[1,channels,h,w],"values":values}}),b)?;
            args["source"]=encoded["outputs"]["latent"].take();
            if args["source"]["shape"]!=json!([1,lc,lh,lw]){return Err("E_SHAPE: encoded parent".into())}
            if let Some(plans)=q.get("artworkIdentityReferencePlans"){
                if !studio||!creative_coverage||artwork!=Some(reference_phase)||stage!="refine"||(global_weight.is_some()&&!compose_identity_global){return Err("E_SCOPE: actual K01 reference-conditioned candidate".into());}
                let scene=&q["artworkConstruction"]["scene"];let mut boxes=Vec::new();
                for row in q["artworkConstruction"]["characters"].as_array().ok_or("E_TYPE: actual Artwork reference subjects")?{
                    let identity=operative::field(row,"id")?;let bounds=scene_review::subject_bounds(scene,identity,b)?.ok_or("E_INCONCLUSIVE: unbound Artwork competing subject")?;boxes.push((identity.to_owned(),bounds));
                }
                let style=identity_reference::style_pin(&q["knowledge"])?;
                for row in plans.as_array().into_iter().flatten(){if let Some(proof)=row.get("overlapSupport"){if proof["themeAuthority"]!=q["artworkConstruction"]["themeAuthority"]{return Err("E_STALE: actual projected Character Theme authority".into());}}}
                let overlap_swatches=if plans.as_array().into_iter().flatten().any(|row|row.get("overlapSupport").is_some()){theme_raster::subject_swatches(&q["artworkConstruction"],&q["knowledge"],b)?}else{Vec::new()};
                reference_applied=Some(identity_reference::apply_mode_overlap(&mut args["source"],&rgba,w,h,x,y,cw,ch,&boxes,plans,self.source.revision(),label,operative::field(q,"artworkIdentityParent")?,&style,fine_reference,&overlap_swatches,b)?);
            }
            if let Some(detail)=q.get("artworkPhysicalDetail"){
                if detail["schema"]!=physical_reference::DETAIL{return Err("E_SCOPE: exact authored physical detail protocol".into());}
                let visibility=detail["visibility"]==physical_reference::VISIBILITY;
                let contextual=detail["parentContext"]==physical_reference::CONTEXT;
                let geometry=detail["subjectGeometry"]==physical_reference::SUBJECT_GEOMETRY;
                if detail.get("subjectGeometry").is_some()&&(!geometry||!contextual){return Err("E_SCOPE: actual physical subject geometry requires registered parent context".into());}
                let registered_subjects=if geometry{
                    let mut boxes=Vec::new();
                    for row in q["artworkConstruction"]["characters"].as_array().ok_or("E_INCONCLUSIVE: no registered physical subjects")?{
                        let identity=operative::field(row,"id")?;
                        let bounds=scene_review::subject_bounds(&q["artworkConstruction"]["scene"],identity,b)?.ok_or("E_INCONCLUSIVE: unbound authored physical subject")?;
                        boxes.push((identity.to_owned(),bounds));
                    }
                    Some(boxes)
                }else{None};
                if detail.get("parentContext").is_some()&&!contextual{return Err("E_SCOPE: actual physical parent context protocol".into());}
                if detail.get("visibility").is_some()&&!visibility{return Err("E_SCOPE: exact physical surface visibility protocol".into());}
                let wire=operative::field(detail,"wire")?;let physical_seed=bytes(operative::field(detail,"seed")?,32)?;
                b.charge((wire.len()as u64).checked_mul(8).ok_or("E_LIMIT: physical detail source scope")?,0)?;
                let _partition_memory=if partitioned_physical{Some(self.reserve_external((lh as u64).checked_mul(lw as u64).ok_or("E_LIMIT: physical Character partition")?)?)}else{None};
                let partition=if partitioned_physical{
                    let mut subjects=Vec::new();
                    for row in q["artworkConstruction"]["characters"].as_array().ok_or("E_INCONCLUSIVE: no authored physical Character apertures")?{
                        let identity=operative::field(row,"id")?;
                        subjects.push(scene_review::subject_bounds(&q["artworkConstruction"]["scene"],identity,b)?.ok_or("E_INCONCLUSIVE: unbound physical Character aperture")?);
                    }
                    let (reserved,count)=physical_reference::subject_partition(&args["source"]["shape"],[x,y,w,h],[cw,ch],&subjects,b)?;
                    Some((reserved,count,subjects.len()))
                }else{None};
                let mut observation={
                    let mut retained=self.artwork_physical_detail_cache.borrow_mut();
                    if let Some(cache)=retained.as_ref(){
                        if !cache.prepared.matches(&q["artworkConstruction"],wire,[cw,ch],self.source.revision(),label)?{*retained=None;}
                    }
                    let available=self.available_memory()?.min(b.limits.memory_bytes);
                    let workspace=available.checked_sub((wire.len()as u64).checked_mul(4).ok_or("E_LIMIT: authored physical detail source")?).ok_or("E_RESOURCE_EXHAUSTED: actual physical detail workspace")?;
                    let mut numeric=crate::owned_inference::Budget::new(workspace,b.limits.work.saturating_sub(b.work));
                    let mut fresh=None;
                    let result={let _held=self.reserve_external(workspace)?;
                        if let Some(cache)=retained.as_mut(){
                            physical_reference::render_detail_subjects(&mut cache.prepared,[x,y,w,h],&physical_seed,true,visibility,registered_subjects.as_deref(),&mut numeric,&cancel)
                        }else{
                            (||->Result<physical_reference::Detail>{
                                let mut prepared=physical_reference::prepare_detail(&q["artworkConstruction"],wire,[cw,ch],self.source.revision(),label,&mut numeric,&cancel)?;
                                let observation=physical_reference::render_detail_subjects(&mut prepared,[x,y,w,h],&physical_seed,false,visibility,registered_subjects.as_deref(),&mut numeric,&cancel)?;
                                if prepared.cacheable(){fresh=Some(prepared);}Ok(observation)
                            })()
                        }
                    };
                    b.record_observed(numeric.work,0,false)?;
                    let mut actual=match result{Ok(v)=>v,Err(e)=>{*retained=None;return Err(e);}};
                    if let Some(prepared)=fresh{
                        if let Ok(reservation)=self.reserve_external(prepared.retained_bytes()){
                            *retained=Some(ArtworkPhysicalDetailCache{prepared,_reservation:reservation});
                        }
                    }
                    actual.receipt["preparedSceneRetained"]=json!(retained.is_some());actual
                };
                let mut receipt=observation.receipt.take();
                let _geometry_memory=if geometry{Some(self.reserve_external((n as u64).checked_add((lh as u64).checked_mul(lw as u64).ok_or("E_LIMIT: subject geometry latent")?).ok_or("E_LIMIT: subject geometry support")?)?)}else{None};
                let mut geometry_reserved=observation.subject_blocked.as_ref().map(|blocked|physical_reference::geometry_partition(&args["source"]["shape"],blocked,w,h,b)).transpose()?;
                if let Some(own)=geometry_reserved.as_mut(){
                    let observed_reserved=own.iter().filter(|v|**v).count();
                    if let Some((previous,_,_))=&partition{for (ours,other) in own.iter_mut().zip(previous){*ours|=*other;}}
                    receipt["subjectGeometry"]["geometryReservedLatentCells"]=json!(observed_reserved);
                    receipt["subjectGeometry"]["totalReservedLatentCells"]=json!(own.iter().filter(|v|**v).count());
                    receipt["subjectGeometry"]["latentGrid"]=json!([lw,lh]);
                }
                let effective_reserved=geometry_reserved.as_deref().or_else(||partition.as_ref().map(|p|p.0.as_slice()));
                let executed=observation.support.iter().any(|v|*v>0.)&&effective_reserved.is_none_or(|reserved|reserved.iter().any(|v|!*v));
                let(cells,codes)=if executed{
                    let held_bytes=(observation.rgba.len()as u64).checked_add((observation.support.len()as u64).checked_mul(4).ok_or("E_LIMIT: physical detail support")?).ok_or("E_LIMIT: retained physical detail source")?;
                    let _detail_memory=match self.reserve_external(held_bytes){Ok(v)=>v,Err(e)=>{
                        if self.artwork_physical_detail_cache.borrow().is_none(){return Err(e);}
                        *self.artwork_physical_detail_cache.borrow_mut()=None;receipt["preparedSceneRetained"]=json!(false);
                        self.reserve_external(held_bytes)?}};
                    let _context_memory=if contextual{Some(self.reserve_external((n as u64).checked_mul(5).ok_or("E_LIMIT: actual physical context workset")?)?)}else{None};
                    let context_raster=if contextual{
                        let (registered,proof)=physical_reference::contextual_source(&rgba,&observation.rgba,&observation.support,w,h,&args["source"]["shape"],effective_reserved,b)?;
                        receipt["parentContext"]=proof;Some(registered)
                    }else{None};
                    let pixels=context_raster.as_deref().unwrap_or(&observation.rgba);
                    let values=(0..channels).flat_map(|k|pixels.chunks_exact(4).map(move|p|source_value(p,k))).collect::<Vec<_>>();
                    let mut encoded=call("source-encode",json!({"media":{"shape":[1,channels,h,w],"values":values}}),b)?;
                    let latent=encoded["outputs"]["latent"].take();
                    if latent["shape"]!=json!([1,lc,lh,lw]){return Err("E_SHAPE: acquired physical local detail encoder output".into());}
                    let actual=if let Some(reserved)=effective_reserved{
                        physical_reference::blend_detail_partitioned(&mut args["source"],&latent,&observation.support,w,h,Some(reserved),b)?
                    }else{physical_reference::blend_detail(&mut args["source"],&latent,&observation.support,w,h,b)?};
                    if physical_packed_requested&&packed_available&&packed_base_phase>1&&x%packed_base_phase==0&&y%packed_base_phase==0{
                        // Protect every authored Character even if no K01
                        // direction was acquired. Unknown aperture defers
                        // only this optional high-frequency physical course.
                        let mut subjects=Vec::new();let mut complete=true;
                        for row in q["artworkConstruction"]["characters"].as_array().into_iter().flatten(){
                            let identity=operative::field(row,"id")?;
                            if let Some(bounds)=scene_review::subject_bounds(&q["artworkConstruction"]["scene"],identity,b)?{subjects.push(bounds)}else{complete=false;break;}
                        }
                        if complete{let packed_source=if trained_texture{context_raster.unwrap_or_else(||std::mem::take(&mut observation.rgba))}else{std::mem::take(&mut observation.rgba)};physical_packed_input=Some((packed_source,std::mem::take(&mut observation.support),subjects,_detail_memory));}
                    }
                    actual
                }else{(0,0)};
                if contextual&&receipt.get("parentContext").is_none(){
                    receipt["parentContext"]=json!({"schema":physical_reference::CONTEXT,"state":"no-supported-aperture","rawSourcePixelsPastedIntoOutput":false});
                }
                if let Some((_,reserved,subjects))=partition{
                    receipt["subjectPartition"]=json!({"schema":physical_reference::PARTITION,"authoredSubjects":subjects,"grid":[lw,lh],"reservedLatentCells":reserved,
                        "actualK01LocalConditioning":reference_applied.is_some(),"physicalCellsDisjointFromAuthoredSubjects":true});
                }
                receipt["changedLatentCells"]=json!(cells);receipt["changedLatentCodes"]=json!(codes);receipt["nativeSourceEncoderExecuted"]=json!(executed);
                if physical_packed_requested{receipt["packedResidual"]=json!({"schema":physical_packed::SCHEMA,"state":if !packed_available{"head-unavailable"}else if packed_base_phase<=1||x%packed_base_phase!=0||y%packed_base_phase!=0{"phase-unavailable"}else{"no-supported-aperture"},"packingPhase":packed_base_phase,"actualObservedSamples":0,"additionalPhysicalRays":0,"rawSourcePixelsPasted":false});}
                physical_detail_receipt=Some(receipt);
            }
            source=Some(rgba);
        }
        if let Some(bank)=owner_bank{
            if bank["schema"]!="asterion.artwork-owner-reference-bank/2"||bank["revision"]!=self.source.revision()||bank["artworkHead"]!=label||
                bank["nativeShape"]!=json!([1,lc,lh,lw])||bank["sourceCount"].as_u64().unwrap_or(0)==0||
                bank["featureRegions"]["sourceCount"]!=bank["sourceCount"]{
                return Err("E_SCOPE: exact owner reference appearance bank".into());
            }
            let identity=operative::field(bank,"bankId")?;
            if identity.len()!=64||!identity.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')){return Err("E_INTEGRITY: owner reference bank identity".into());}
            let moment_digest=operative::digest_metered("artwork-owner-reference-input/2",bank,&mut |n|b.charge(n,0))?;
            let cells=lh.checked_mul(lw).ok_or("E_LIMIT: owner reference latent cells")?;
            // Raw visual feature similarity is not identity localization.
            // Reserve every known authored aperture. Where K01 has been
            // selected but the actual canonical subject aperture cannot
            // be established, abstain rather than alter that subject.
            let mut boxes=Vec::new();
            let characters=q["artworkConstruction"]["characters"].as_array();
            let selected_character=q["knowledge"].as_array().is_some_and(|rows|rows.iter().any(|r|r["profile"]=="K01"));
            let mut uncertain=selected_character&&characters.is_none_or(|rows|rows.is_empty());
            if let Some(rows)=characters{
                for row in rows{
                    let id=operative::field(row,"id")?;
                    if let Some(bounds)=scene_review::subject_bounds(&q["artworkConstruction"]["scene"],id,b)?{boxes.push(bounds);}else{uncertain=true;}
                }
            }
            let protected=if uncertain{vec![true;cells]}else if boxes.is_empty(){vec![false;cells]}
                else{physical_reference::subject_partition(&args["source"]["shape"],[x,y,w,h],[cw,ch],&boxes,b)?.0};
            let parent=args["source"]["values"].as_array_mut().filter(|v|v.len()==lc*cells).ok_or("E_SHAPE: actual parent source latent")?;
            let _region_hold=self.reserve_external(owner_regions::workspace(lc,lh,lw)?)?;
            let visible=if bank["featureRegions"]["schema"]==owner_regions::SCHEMA{
                let pixels=source.as_deref().ok_or("E_EVIDENCE: current visible parent for supported owner reference regions")?;
                Some(owner_regions::coverage(pixels,w,h,lw,lh,b)?)
            }else{None};
            let (changed,amount,region_receipt)=owner_regions::apply(parent,&bank["featureRegions"],lc,lh,lw,&protected,visible.as_deref(),b)?;
            owner_bank_receipt=Some(json!({"schema":"asterion.artwork-owner-reference-bank/2","bankId":identity,
                "sourceCount":bank["sourceCount"],"momentInputDigest":moment_digest,"changedLatentCodes":changed,"absoluteLatentDelta":amount,
                "spatialCodeOrderRetained":true,"canonicalIdentityEstablished":false,"rawSourcePixelsPasted":false,"featureRegions":region_receipt}));
        }
        // Use the runtime's signed flow integration control, not a
        // caller-supplied graph. The kernel bounds steps by its own program.
        if steps.is_some()||!construction_pages.is_empty()||global_weight.is_some()||specialist_selection.is_some()||scoped_weights.is_some(){
            let mut controls=json!({});
            if let Some(active)=specialist_selection{controls["activeSpecialists"]=active.clone();}
            if let Some(steps)=steps{controls["steps"]=json!(steps);}
            if !construction_pages.is_empty()||scoped_weights.is_some(){controls["artworkContexts"]=json!(construction_pages);}
            if let Some(weights)=scoped_weights{controls["artworkContextWeights"]=weights;}
            if let Some(weight)=global_weight{
                let overview=&q["artworkOverview"];
                let whole=if matches!(overview["schema"].as_str(),Some(global_reference::SCHEMA|physical_reference::VIEW)){
                    if overview["schema"]==physical_reference::VIEW{
                        if artwork!=Some(ArtworkPhase::MaterialLight){return Err("E_SCOPE: authored physical reference is a material-light candidate".into());}
                        physical_reference_receipt=Some(physical_reference::verify(&q["artworkConstruction"],overview,self.source.revision(),label,cw,ch)?);
                    }
                    let(u,v)=(axis(&overview["width"],w)?,axis(&overview["height"],h)?);
                    let raw=bytes(operative::field(overview,"rgba")?,u*v*4)?;
                    b.charge((raw.len() as u64).checked_mul(8).ok_or("E_LIMIT: whole Artwork projection verification")?,0)?;
                    let mut observed=global_reference::Observation::parse(overview,&raw,cw,ch,u,v,self.source.revision(),label)?;
                    if scene_registration.is_some()||light_registration.is_some()||style_registration.is_some(){
                        let domain=if style_registration.is_some(){"artwork-observed-regional-style-cache/1"}else if light_registration.is_some(){"artwork-observed-theme-light-cache/1"}else if scene_registration.and_then(Value::as_str)==Some(theme_raster::AXIS_LAYOUT){"artwork-observed-scene-axis-cache/1"}else{"artwork-observed-scene-registration-cache/1"};
                        let mut scope=json!({"parent":observed.key,
                            "theme":q["artworkConstruction"]["themeAuthority"],"themeRasterWire":q["artworkConstruction"]["themeRasterWire"],
                            "actualObservation":q["artworkConstruction"]["scene"]["artworkObservation"],"style":q["artworkConstruction"]["styleAuthority"],
                            "styleRules":q["artworkConstruction"]["styleRules"],"knowledge":q["knowledge"]});
                        if style_registration.is_some(){scope["styleReference"]=q["artworkConstruction"]["styleReferenceAuthority"].clone();scope["styleReferenceWire"]=q["artworkConstruction"]["styleReferenceWire"].clone();}
                        let identity=operative::digest_metered(domain,&scope,&mut |n|b.charge(n,0))?;
                        observed.key=identity;
                    }
                    Some(observed)
                }else{None};
                let cached=if let Some(observation)=&whole{
                    let held=self.artwork_global_reference_cache.borrow();
                    if let Some(v)=held.as_ref().filter(|v|v.key==observation.key){
                        _global_latent_copy=Some(self.reserve_external(v.bytes)?);
                        b.charge(v.bytes.div_ceil(16)+1,0)?;
                        Some((v.latent.clone(),v.latent_sha.clone(),v.registration.clone()))
                    }else{None}
                }else{None};
                let (global,digest,reused,registration)=if let Some((latent,digest,registration))=cached{(latent,digest,true,registration)}else{
                    // Release the previous parent cache before the next
                    // independent source encoding. Only one actual parent
                    // representation is resident for this pinned session.
                    if whole.is_some(){*self.artwork_global_reference_cache.borrow_mut()=None;}
                    let mut registration=Value::Null;
                    let media=if scene_registration.is_some()||light_registration.is_some()||style_registration.is_some(){
                        let observation=whole.as_ref().ok_or("E_EVIDENCE: actual scene registration observation")?;
                        let raw=bytes(operative::field(overview,"rgba")?,observation.u*observation.v*4)?;
                        let workspace=(observation.u as u64).checked_mul(observation.v as u64).and_then(|n|n.checked_mul(192)).and_then(|n|n.checked_add(1<<20)).ok_or("E_LIMIT: source scene registration working memory")?;
                        let _workspace=self.reserve_external(workspace)?;
                        let actual=if style_registration.is_some(){
                            theme_raster::style_correction(&q["artworkConstruction"],&q["knowledge"],&raw,observation.u,observation.v,observation.fitted,b)?
                        }else if light_registration.is_some(){
                            theme_raster::light_correction(&q["artworkConstruction"],&q["knowledge"],&raw,observation.u,observation.v,observation.fitted,b)?
                        }else if scene_registration.and_then(Value::as_str)==Some(theme_raster::AXIS_LAYOUT){
                            // A camera-like shared transform stays preferable
                            // if actual independent anchors substantiate it.
                            // The distinct rigid layout field only replaces
                            // the failed registration hypothesis, not a new candidate.
                            let uniform=theme_raster::register_projection(&q["artworkConstruction"],&q["knowledge"],&raw,observation.u,observation.v,observation.fitted,b)?;
                            if uniform.is_some(){uniform}else{theme_raster::axis_correction(&q["artworkConstruction"],&q["knowledge"],&raw,observation.u,observation.v,observation.fitted,b)?}
                        }else{theme_raster::register_projection(&q["artworkConstruction"],&q["knowledge"],&raw,observation.u,observation.v,observation.fitted,b)?};
                        if let Some((raster,mut proof))=actual{
                            proof["parentRasterSha256"]=json!(observation.parent);proof["projectionSha256"]=json!(observation.projection);
                            proof["registeredProjectionSha256"]=json!(global_reference::sha(&raster));proof["state"]=json!("registered");
                            registration=proof;
                            artwork_overview_pixels(&raster,observation.u,observation.v,w,h,channels,b)?
                        }else{
                            registration=json!({"schema":if style_registration.is_some(){theme_raster::STYLE_FIELD}else if light_registration.is_some(){theme_raster::LIGHT_FIELD}else{scene_registration.and_then(Value::as_str).unwrap_or(theme_raster::REGISTRATION)},"state":"no-independent-registration","parentRasterSha256":observation.parent,"projectionSha256":observation.projection});
                            artwork_overview(overview,w,h,cw,ch,channels,b)?
                        }
                    }else{artwork_overview(overview,w,h,cw,ch,channels,b)?};
                    let mut encoded=call("source-encode",json!({"media":media}),b)?;
                    let global=encoded["outputs"]["latent"].take();
                    if global["shape"]!=json!([1,lc,lh,lw]){return Err("E_SHAPE: acquired wider parent latent".into());}
                    let digest=if let Some(observation)=&whole{
                        let wire=lattice_wire(&global,lc,lh,lw,b)?;
                        let digest=global_reference::sha(wire.as_bytes());
                        let bytes=crate::native_program::value_bytes(&global,b.limits.memory_bytes,0)?.checked_add(crate::native_program::value_bytes(&registration,b.limits.memory_bytes,0)?).ok_or("E_LIMIT: retained scene registration")?;
                        // If memory is genuinely insufficient, the complete
                        // candidate can fall back to its ordinary local field.
                        let reservation=self.reserve_external(bytes)?;
                        *self.artwork_global_reference_cache.borrow_mut()=Some(ArtworkGlobalReferenceCache{key:observation.key.clone(),latent:global.clone(),latent_sha:digest.clone(),bytes,registration:registration.clone(),_reservation:reservation});
                        digest
                    }else{String::new()};
                    (global,digest,false,registration)
                };
                if global["shape"]!=json!([1,lc,lh,lw]){return Err("E_SHAPE: acquired wider parent latent".into());}
                controls["artworkGlobalSource"]=global;controls["artworkGlobalWeight"]=json!(weight);
                if let Some(observation)=whole{
                    let mut bridge_seed=key.clone();bridge_seed.update(b"artwork-whole-parent-field/3");
                    let seed=bridge_seed.finalize().iter().map(|v|format!("{v:02x}")).collect::<String>();
                    controls["artworkGlobalFrame"]=observation.frame(x,y,w,h,cw,ch,lw,lh,&seed)?;
                    if global_band{controls["artworkGlobalFrame"]["schema"]=json!("asterion.artwork-field-frame/2");}
                    let mut receipt=observation.receipt(reused,&digest);
                    if !registration.is_null(){receipt[if style_registration.is_some(){"styleRegistration"}else if light_registration.is_some(){"lightRegistration"}else{"sceneRegistration"}]=registration;}
                    global_reference_receipt=Some(receipt);
                }else if overview["schema"]=="asterion.artwork-parent-overview/2"{
                    let frame=q["artworkOverview"]["frame"].as_array().ok_or("E_SHAPE: wider Artwork frame")?;
                    let(left,top,span_w,span_h)=(sample(&frame[0])?,sample(&frame[1])?,sample(&frame[2])?,sample(&frame[3])?);
                    let mut bridge_seed=key.clone();bridge_seed.update(b"artwork-overview-frame/2");
                    let seed=bridge_seed.finalize().iter().map(|v|format!("{v:02x}")).collect::<String>();
                    controls["artworkGlobalFrame"]=json!({"schema":if global_band{"asterion.artwork-field-frame/2"}else{"asterion.artwork-field-frame/1"},
                        "local":[(x as f64-left)/span_w,(y as f64-top)/span_h,w as f64/span_w,h as f64/span_h],
                        "visible":[w.min(cw-x)as f64/w as f64,h.min(ch-y)as f64/h as f64],
                        "noiseFrame":[left*lw as f64/w as f64,top*lh as f64/h as f64,span_w*lw as f64/w as f64,span_h*lh as f64/h as f64],"seed":seed});
                }
            }
            args=json!({"tensors":args,"controls":controls});
        }
        let mut evolved=call(if overview&&physical_foundation.is_none()&&owner_layout.is_none(){"flow"}else{"flow-source"},args,b)?;
        if matches!(q["artworkOverview"]["schema"].as_str(),Some("asterion.artwork-parent-overview/2"|"asterion.artwork-parent-overview/3"|"asterion.artwork-physical-reference/1"))&&evolved["artworkGlobalFrameExecuted"]!=true{
            return Err("E_INTEGRITY: aligned wider Artwork field was not executed".into());
        }
        if global_band&&evolved["artworkGlobalBandExecuted"]!=crate::owned_inference::artwork_frame::BAND{return Err("E_INTEGRITY: actual Artwork coarse-band velocity was not executed".into());}
        if scoped_context&&evolved["artworkScopedContextExecuted"]!=scoped_context::SCHEMA{return Err("E_INTEGRITY: actual Artwork local appearance course was not executed".into());}

        if specialist_selection.is_some(){executed_specialist_route=evolved["specialistRouting"].take();}
        let state=evolved["outputs"]["state"].take();
        if stage=="flowProbe"{return emit("state",state,b)}
        state
        };
        let mut latent_detail_receipt=Value::Null;
        let independent_latent=independent_requested.then(||state.clone());
        let mut raw=if let Some(media)=packed_raster{media}else{
            let detail_state=if latent_detail_requested{Some(state.clone())}else{None};
            let mut decoded=call("decode",json!({"latent":state}),b)?;
            let base=decoded["outputs"]["media"].take();
            if let Some(latent)=detail_state{
                let memory=(channels as u64).checked_mul(n as u64).and_then(|v|v.checked_mul(64)).ok_or("E_LIMIT: actual latent detail base retention")?;
                // Keep the independently decoded baseline alive. The native
                // learned detail operation consumes only that same state and
                // baseline; neither a Knowledge image nor a training target.
                let outcome=if let Ok(_held)=self.reserve_external(memory){
                    let tail=(n as u64).checked_mul(4096).ok_or("E_LIMIT: final materialization work")?;
                    if tail<b.limits.work.saturating_sub(b.work){
                        let before=b.limits.work;b.limits.work=before-tail;
                        let result=call("latent-detail",json!({"latent":latent,"base":base.clone()}),b);b.limits.work=before;
                        match result{
                            Ok(mut r)=>Some(r["outputs"]["media"].take()),
                            Err(e)=>{b.check()?;let msg=e.to_string();if !(msg.contains("E_RESOURCE")||msg.contains("E_BUDGET")){return Err(e);}None}
                        }
                    }else{None}
                }else{None};
                if let Some(media)=outcome{
                    if media["shape"]!=json!([1,channels,h,w]){return Err("E_SHAPE: actual learned latent detail raster".into());}
                    latent_detail_receipt=json!({"schema":crate::owned_artwork_corpus::latent_detail::POLICY,"state":"actual-acquired-latent-detail","sourceRasterInput":false,"teacherTargetsAllocated":false,"qualityAccepted":false});
                    media
                }else{
                    latent_detail_receipt=json!({"schema":crate::owned_artwork_corpus::latent_detail::POLICY,"state":"resource-deferred-base","sourceRasterInput":false,"teacherTargetsAllocated":false,"qualityAccepted":false});base
                }
            }else{base}
        };
        if raw["shape"]!=json!([1,channels,h,w]){return Err("E_SHAPE: actual decoded region".into())}
        let mut independent_receipt=Value::Null;
        if let(Some(latent),Some((declared,g)))=(independent_latent,independent_config){
            if x%g.f!=0||y%g.f!=0{return Err("E_SCOPE: actual global independent detail phase alignment".into());}
            let state_shape=crate::owned_inference::integers(&declared["state"])?;
            let state_count=crate::owned_inference::extent(&state_shape)? as u64;
            let workspace=state_count.checked_mul(96).ok_or("E_LIMIT: independent detail native state")?;
            // Preserve actual decoded baseline and final application grant.
            // Any failure of model resources leaves the original candidate
            // rather than inventing noise/sharpening or discarding the base.
            let memory=workspace.checked_add((n as u64).checked_mul(channels as u64).and_then(|v|v.checked_mul(48)).ok_or("E_LIMIT: independent detail baseline")?).ok_or("E_LIMIT: detail flow workspace")?;
            let tail=(n as u64).checked_mul(4096).ok_or("E_LIMIT: final detail candidate work")?;
            let mut state="resource-deferred-base";
            let mut observed_semantic=None;
            let shared_wire=if let Some(row)=shared_detail{
                let _shared=self.reserve_external(state_count.checked_mul(24).ok_or("E_LIMIT: shared detail application")?)?;
                let supplied=lattice_tensor(&row["state"],state_shape[1],lh,lw,b)?;
                let detail=crate::native_kernels::tensor_for(&supplied,&Value::Null)?;
                let base=crate::native_kernels::tensor_for(&raw,&Value::Null)?;
                let refined=independent_detail::apply(g,&base,&detail,b)?;
                raw=json!({"shape":refined.shape,"values":refined.values,"dtype":"float32"});
                state="actual-independent-latent-flow";
                Some(format!("{:x}",Sha256::digest(operative::field(row,"state")?.as_bytes())))
            }else{None};
            if shared_wire.is_none()&&tail<b.limits.work.saturating_sub(b.work){
                if let Ok(_hold)=self.reserve_external(memory){
                    let before=b.limits.work;b.limits.work=before-tail;
                    let attempt=(||->Result<Value>{
                        let seed=bytes(operative::field(q,"seed")?,32)?;
                        let initial=independent_detail::noise(g,&seed,x,y,[cw,ch],b)?;
                        let mut args=json!({"tensors":{"latent":latent,"state":crate::native_kernels::compact_f32_record(&initial.shape,initial.values)?,"time":{"shape":[1],"values":[0.0]}},"controls":{"steps":steps.unwrap_or(regional_steps)}});
                        if let Some((features,support,active))=semantic_inputs(&declared,b)?{args["tensors"][independent_detail::SEMANTIC]=features;args["tensors"][independent_detail::SEMANTIC_SUPPORT]=support;observed_semantic=Some(active);}
                        let mut observed=call("detail-flow",args,b)?;
                        let generated=crate::native_kernels::tensor_for(&observed["outputs"]["state"].take(),&Value::Null)?;
                        let base=crate::native_kernels::tensor_for(&raw,&Value::Null)?;
                        let refined=independent_detail::apply(g,&base,&generated,b)?;
                        Ok(json!({"shape":refined.shape,"values":refined.values,"dtype":"float32"}))
                    })();b.limits.work=before;
                    match attempt{Ok(v)=>{raw=v;state="actual-independent-latent-flow";},Err(e)=>{
                        b.check()?;let message=e.to_string();if !["E_RESOURCE","E_BUDGET","E_PENDING","E_UNAVAILABLE"].iter().any(|s|message.contains(s)){return Err(e);}
                    }}
                }
            }
            independent_receipt=json!({"schema":independent_detail::POLICY,"state":state,"field":declared,"actualGlobalPhase":[x/g.f,y/g.f],
                "independentState":true,"sourceRasterInput":false,"teacherTargetsAllocated":false,"baseCellColorMeanRetained":true,"baseCoverageRetained":true,"qualityAccepted":false});
            if let Some(wire)=shared_wire{independent_receipt["sharedStateWireSha256"]=json!(wire);}
            if state=="actual-independent-latent-flow"{if let Some(active)=observed_semantic{independent_receipt["semanticContextCells"]=json!(active);}}

        }

        let global_style=if let Some(frame)=q.get("artworkStyleRankFrame"){
            if !studio||!creative_coverage||!(stage=="refine"||lattice_decode)||artwork.is_none(){return Err("E_SCOPE: global K04 rank belongs to actual progressive Artwork or shared foundation decode".into());}
            Some(crate::visual_transfer::style_rank::GlobalToneRanks::parse(frame,&q["knowledge"],b)?)
        }else{None};
        let planned=crate::visual_transfer::apply_in_artwork_frame(raw,&q["knowledge"],overview,global_style.as_ref(),b)?;
        let v=planned["values"].as_array().filter(|v|v.len()==channels*n).ok_or("E_SHAPE: decoded region samples")?;
        let mut packed_physical_field=None;let mut _physical_packed_field_memory=None;
        if let Some((physical,support,subjects,_held))=physical_packed_input.take(){
            let memory=(n as u64).checked_mul(40).ok_or("E_LIMIT: actual physical packed residual workset")?;
            let tail=(n as u64).checked_mul(4096).ok_or("E_LIMIT: retained final Artwork compositing work")?;
            let mut outcome=json!({"schema":physical_packed::SCHEMA,"state":"resource-deferred","packingPhase":packed_base_phase,"actualObservedSamples":0,"additionalPhysicalRays":0,"rawSourcePixelsPasted":false});
            if tail<b.limits.work.saturating_sub(b.work){
                if let Ok(reservation)=self.reserve_external(memory){
                    let before=b.limits.work;b.limits.work=before-tail;
                    let attempt=(||->Result<_>{
                        let media=texture_input(&physical,b)?;
                        // Explicit base route; no unrelated deep optional
                        // specialist is silently materialized here.
                        let mut packed=call("texture-detail",json!({"tensors":{"media":media},"controls":{"activeSpecialists":[]}}),b)?;
                        let route=packed["specialistRouting"].take();
                        if route["schema"]!="asterion.explicit-specialist-route/1"||route["active"]!=json!([]){return Err("E_INTEGRITY: actual base packed physical specialist route".into());}
                        let parent=source.as_ref().ok_or("E_EVIDENCE: actual physical packed parent")?;
                        let result=if trained_texture{
                            physical_packed::reconstructed_field(&packed["outputs"]["media"],parent,&support,channels,w,h,[x,y],[cw,ch],&subjects,b)?
                        }else{physical_packed::field(&packed["outputs"]["residual"],parent,&support,channels,w,h,[x,y],[cw,ch],&subjects,b)?};
                        Ok((result,route))
                    })();b.limits.work=before;
                    match attempt{
                        Ok((field,route))=>{
                            outcome["state"]=json!(if field.observed>0{"actual-learned-residual"}else{"no-supported-aperture"});
                            outcome["actualObservedSamples"]=json!(field.observed);outcome["baseSpecialistRoute"]=route;
                            if trained_texture{outcome["trainedTextureInput"]=json!({"schema":crate::native_artwork_texture::SERVING,"scale":texture_scale,"actualReconstructedMedia":true,"trainingTargetsAllocated":false});}
                            outcome["styleLuminanceOnly"]=json!(q["artworkConstruction"]["styleAuthority"].is_object()||q["knowledge"].as_array().into_iter().flatten().any(|r|r["profile"]=="K04"&&r["strength"].as_f64().is_some_and(|v|v>0.)));
                            if field.observed>0{_physical_packed_field_memory=Some(reservation);packed_physical_field=Some(field.delta);}
                        }
                        Err(error)=>{let message=error.to_string();if !["E_RESOURCE","E_BUDGET","E_PENDING","E_UNAVAILABLE","memory","workspace","resident","allocation"].iter().any(|s|message.contains(s)){return Err(error);}}
                    }
                }
            }
            if let Some(receipt)=physical_detail_receipt.as_mut(){receipt["packedResidual"]=outcome;}
        }
        let physical_luminance_only=q["artworkConstruction"]["styleAuthority"].is_object()||q["knowledge"].as_array().into_iter().flatten().any(|r|r["profile"]=="K04"&&r["strength"].as_f64().is_some_and(|v|v>0.));
        // Lift the parent in its original spatial frame using a K04
        // predictor admitted on distinct works. Never synthesize a tile
        // border from replicated samples. The overlap owns its interior.
        let mut lift=None;let mut matched_detail=None;let mut style_detail_receipt=None;let mut _matched_memory=None;
        let mut matched_chroma=None;let mut chroma_receipt=None;let mut _chroma_memory=None;
        if matched_style{
            style_detail_receipt=Some(json!({"schema":crate::visual_lift::MATCHED,"state":"phase-not-detail","actualObservedSamples":0,"actualChangedSamples":0}));
            if matches!(artwork,Some(ArtworkPhase::FineConstruction|ArtworkPhase::Enhancement))&&!overview{
                let mut state="no-acquired-law";
                let ordinary=q["knowledge"].as_array().ok_or("E_TYPE: canvas rules")?;
                let style_rules:Vec<&Value>=if let Some(law)=subordinate_style{vec![law]}else{ordinary.iter().collect()};
                for rule in style_rules.iter().copied(){
                    if rule["profile"]=="K04"{
                        if let Some(raw)=rule.pointer("/structure/field/lift"){
                            let filters:crate::visual_lift::Predictor=serde_json::from_value(raw.clone())?;
                            if !filters.check(){return Err("E_INTEGRITY: detail kernel".into())}
                            let strength=sample(&rule["strength"])?;
                            if !(0.0..=1.0).contains(&strength){return Err("E_RANGE: exact K04 detail strength".into());}
                            if strength==0.{state="zero-style-strength";continue}
                            let parent=source.as_ref().ok_or("E_EVIDENCE: actual matched K04 parent coverage")?;
                            let memory=(n as u64).checked_mul(40).ok_or("E_LIMIT: matched K04 fine workset")?;
                            let work=(n as u64).checked_mul(192).ok_or("E_LIMIT: matched K04 fine work")?;
                            if work>b.limits.work.saturating_sub(b.work){state="resource-deferred";continue}
                            _matched_memory=match self.reserve_external(memory){Ok(v)=>Some(v),Err(_)=>{state="resource-deferred";continue}};
                            let detail=crate::visual_lift::matched_detail(&filters,v,parent,w,h,strength,b)?;
                            state="actual-coarse-residual";
                            style_detail_receipt=Some(json!({"schema":crate::visual_lift::MATCHED,"state":state,
                                "sourceStyle":{"namespace":rule["namespace"],"revision":rule["revision"],"sha256":rule["sha256"],"manifestChunk":rule["manifestChunk"]},
                                "actualObservedSamples":detail.observed,"actualChangedSamples":detail.changed,"strength":strength,
                                "coarseStencil":"alpha-binomial-3x3","proposalResidualSubtracted":true,"chromaPreservedBeforeFineCompositing":true,"rawSourcePixelsPasted":false}));
                            if let Some(law)=subordinate_style{if let Some(receipt)=style_detail_receipt.as_mut(){receipt["sourceAuthority"]=law["sourceAuthority"].clone();}}
                            matched_detail=Some(detail.high);
                        }
                    }
                }
                if matched_detail.is_none(){style_detail_receipt=Some(json!({"schema":crate::visual_lift::MATCHED,"state":state,"actualObservedSamples":0,"actualChangedSamples":0}));}
                // Independently acquired opponent-color residual laws can
                // provide fine chroma even when luminance has no viable fit.
                for rule in style_rules.iter().copied(){
                    if rule["profile"]!="K04"{continue}
                    let Some(raw)=rule.pointer("/structure/field/chroma_lift")else{continue};
                    let filters:crate::visual_lift::ChromaticPredictor=serde_json::from_value(raw.clone())?;
                    if !filters.check(){return Err("E_INTEGRITY: actual K04 chromatic law".into());}
                    let strength=sample(&rule["strength"])?;
                    if !(0.0..=1.0).contains(&strength){return Err("E_RANGE: actual K04 chromatic mix".into());}
                    let mut state=if strength==0.{"zero-style-strength"}else{"resource-deferred"};
                    let mut observed=0;let mut changed=0;
                    if strength>0.{
                        let memory=(n as u64).checked_mul(96).ok_or("E_LIMIT: actual chromatic workset")?;
                        let work=(n as u64).checked_mul(384).ok_or("E_LIMIT: actual chromatic detail work")?;
                        if work<=b.limits.work.saturating_sub(b.work){
                            if let Ok(held)=self.reserve_external(memory){
                                _chroma_memory=Some(held);
                                let detail=crate::visual_lift::matched_chromatic(&filters,v,source.as_ref().ok_or("E_EVIDENCE: chromatic parent coverage")?,w,h,strength,b)?;
                                observed=detail.observed;changed=detail.changed;matched_chroma=Some(detail.high);state="actual-opponent-residual";
                            }
                        }
                    }
                    chroma_receipt=Some(json!({"schema":crate::visual_lift::CHROMATIC,"state":state,"sourceStyle":{"namespace":rule["namespace"],"revision":rule["revision"],"sha256":rule["sha256"],"manifestChunk":rule["manifestChunk"]},
                        "actualObservedSamples":observed,"actualChangedSamples":changed,"strength":strength,"coarseStencil":"alpha-binomial-3x3",
                        "proposalResidualSubtracted":true,"luminanceNullBeforeCompositing":true,"rawSourcePixelsPasted":false}));
                    if let Some(law)=subordinate_style{if let Some(receipt)=chroma_receipt.as_mut(){receipt["sourceAuthority"]=law["sourceAuthority"].clone();}}
                }
            }
        }else if !overview{
            for rule in q["knowledge"].as_array().ok_or("E_TYPE: canvas rules")?{
                if rule["profile"]=="K04"{
                    if let Some(raw)=rule.pointer("/structure/field/lift"){
                        let filters:crate::visual_lift::Predictor=serde_json::from_value(raw.clone())?;
                        if !filters.check(){return Err("E_INTEGRITY: detail kernel".into())}
                        lift=Some(filters);
                    }
                }
            }
        }
        // Region supports are in normalized global coordinates. A focus
        // relationship allocates a detail budget continuously across tile
        // boundaries and never changes the low-frequency light field.
        let mut focus=Vec::new();
        if let Some(plan)=q.get("composition"){
            let parts=plan["parts"].as_array().filter(|v|v.len()<=12).ok_or("E_LIMIT: composition")?;
            for e in plan["links"].as_array().filter(|v|v.len()<=32).ok_or("E_LIMIT: composition edges")?{
                let weights:&[(usize,f64)]=match e[1].as_str(){
                    Some("focus")=>&[(0,0.16),(2,-0.18)],
                    Some("path")=>&[(0,0.18),(2,0.04),(3,-0.14)],
                    _=>continue
                };
                for &(idx,gain) in weights{
                    let point=e[idx].as_u64().and_then(|i|parts.get(i as usize)).ok_or("E_RANGE: focus endpoint")?;
                    if point.is_null(){continue}
                    let u=sample(&point["center"][0])?;let v=sample(&point["center"][1])?;
                    let area=sample(&point["area"])?;
                    if [u,v,area].iter().any(|t|!(0.0..=1.0).contains(t)){return Err("E_RANGE: composition".into())}
                    focus.push((u,v,area.max(0.005),gain));
                }
            }
        }
        // The signed Theme's actual projected focus relationships guide
        // the same local refinement field as observed composition. They
        // remain global image-plane coordinates across tile boundaries.
        let theme_focus=theme_raster::focus(&q["artworkConstruction"],&q["knowledge"],b)?;
        let focus_work=(focus.len()as u64).saturating_add(theme_focus.len()as u64).saturating_mul(44);
        b.charge((n as u64).checked_mul(focus_work).ok_or("E_LIMIT: global focus hierarchy field")?,0)?;
        let mut out=String::with_capacity(n*8);let mut innovation=0.;let mut physical_packed_changed=0u64;
        let hex=b"0123456789abcdef";
        for i in 0..n{
            if i%1024==0{b.check()?}
            let [vw,vh]=parent_structure.as_ref().map_or([cw,ch],|scope|scope.visible);
            let px=((x+i%w)as f64+0.5)/vw as f64;
            let py=((y+i/w)as f64+0.5)/vh as f64;
            let gain=focus.iter().fold(0.5f64,|sum,&(u,v,a,g)|
                sum+g/(1.+4.*((px-u).powi(2)+(py-v).powi(2))/a));
            let gain=(gain+theme_focus.bias(px,py)).clamp(0.24,0.74);
            let prediction=matched_detail.as_ref().map(|detail|detail[i]).or_else(||source.as_ref().zip(lift.as_ref()).and_then(|(parent,filter)|{
                let (u,z)=(i%w,i/w);
                if u==0||z==0||u+1==w||z+1==h{return None}
                let center=luminance(&parent[4*i..4*i+4]);
                let at=|dx:isize,dy:isize|{
                    let j=4*((z as isize+dy)as usize*w+(u as isize+dx)as usize);
                    observed_luminance(&parent[j..j+4],center)
                };
                let radius=[at(-1,0),at(1,0),at(0,-1),at(0,1)].into_iter().map(|x|(x-center).abs()).fold(0.,f64::max);
                filter.predict(at).map(|p|255.*p.clamp(-radius,radius))
            }));
            // The first continuation may repair silhouette and coverage on
            // an entirely new artwork. Explicit original edit paths and
            // every later pass retain the exact parent alpha. An RGB head
            // has no learned alpha output and cannot invent one.
            let new_alpha=if let Some(parent)=&source{
                let old=parent[4*i+3]as f64;
                if creative_coverage&&artwork==Some(ArtworkPhase::IdentityGeometry)&&channels==4{
                    let proposal=(sample(&v[3*n+i])?.clamp(-1.,1.)+1.)*127.5;
                    old+(proposal-old)*gain
                }else{old}
            }else{255.};
            let physical_high=if let Some(target)=packed_physical_field.as_ref().map(|v|v[i]).filter(|v|v[3]>0.){
                let parent=source.as_ref().ok_or("E_EVIDENCE: actual physical packed parent")?;
                let mut flow=[0.;3];
                for c in 0..3{let proposed=(sample(&v[c*n+i])?.clamp(-1.,1.)+1.)*127.5;
                    flow[c]=refined_detail(parent,w,h,i,c,|j|sample(&v[c*n+j]),proposed,0.)?;
                }
                Some((flow,physical_packed::blend(flow,target,physical_luminance_only)))
            }else{None};
            let mut packed_changed=false;
            for c in 0..4{
                let mut value=if c<channels{(sample(&v[c*n+i])?.clamp(-1.,1.)+1.)*127.5}else{255.};
                if let Some(parent)=&source{
                    let original=parent[i*4+c]as f64;
                    if c==3{value=new_alpha}
                    else if parent[i*4+3]==0{
                        // Newly covered color is the actual learned proposal,
                        // never the undefined RGB hidden in a transparent parent.
                        if !creative_coverage||new_alpha.round()==0.{value=original}
                    }else{
                        // Replace only the high-frequency residual. Existing
                        // low-frequency placement and illumination come from
                        // the same whole-image plan for all windows.
                        // The parent's straight-alpha coverage gates both
                        // detail signals; arbitrary colors behind the matte
                        // must not bleed onto visible contour pixels.
                        let style_prediction=prediction.unwrap_or(0.)+matched_chroma.as_ref().map_or(0.,|detail|detail[i][c]);
                        let high=if let Some((_,physical))=physical_high{physical[c]+style_prediction}else{refined_detail(parent,w,h,i,c,
                            |j|sample(&v[c*n+j]),value,style_prediction)?};
                        let delta=if let Some(phase)=artwork{
                            let (u,z)=(i%w,i/w);
                            let center=luminance(&parent[4*i..4*i+4]);
                            let edge=[(u.saturating_sub(1),z),((u+1).min(w-1),z),(u,z.saturating_sub(1)),(u,(z+1).min(h-1))]
                                .into_iter().map(|(x,y)|(observed_luminance(&parent[4*(y*w+x)..4*(y*w+x)+4],center)-center).abs())
                                .fold(0.,f64::max).mul_add(4.,0.).min(1.);
                            let delta=if creative_coverage{phase.creative_residual(high,value-original,edge)}else{phase.residual(high,value-original,edge)};
                            if let Some((flow,_))=physical_high{
                                let baseline=flow[c]+style_prediction;
                                let prior=if creative_coverage{phase.creative_residual(baseline,value-original,edge)}else{phase.residual(baseline,value-original,edge)};
                                packed_changed|=(original+prior*gain).round().clamp(0.,255.)!=(original+delta*gain).round().clamp(0.,255.);
                            }
                            delta
                        }else if correction{ArtworkPhase::IdentityGeometry.creative_residual(high,value-original,0.5)}else{high};
                        value=original+delta*gain;
                        innovation+=delta*delta;
                    }
                }
                let code=value.round().clamp(0.,255.)as usize;
                out.push(hex[code>>4]as char);out.push(hex[code&15]as char);
            }
            if packed_changed{physical_packed_changed+=1;}
        }
        if let Some(receipt)=physical_detail_receipt.as_mut(){if let Some(proof)=receipt.get_mut("packedResidual"){proof["actualChangedSamples"]=json!(physical_packed_changed);}}
        let mut answer=json!({"revision":self.source.revision(),"rgba":out,"width":w,"height":h,
            "detailChangeRms":libm::sqrt(innovation/(3*n)as f64),"qualityAccepted":false});
        if !latent_detail_receipt.is_null(){answer["artworkLatentDetail"]=latent_detail_receipt;}
        if !independent_receipt.is_null(){answer["artworkIndependentDetailFlow"]=independent_receipt;}
        if !executed_specialist_route.is_null(){answer["artworkSpecialistRouting"]=executed_specialist_route;}
        if !executed_packed_route.is_null(){answer["artworkTextureSpecialistRouting"]=executed_packed_route;}
        if let Some(actual)=reference_applied{
            let local=q["artworkIdentityReferencePlans"].as_array().into_iter().flatten().any(|r|matches!(r["schema"].as_str(),Some(identity_reference::LOCAL_PLAN|identity_reference::FEEDBACK_PLAN)));
            answer["artworkIdentityReference"]=json!({"schema":if local{"asterion.artwork-k01-latent-reference-applied/2"}else{"asterion.artwork-k01-latent-reference-applied/1"},"parentRasterSha256":q["artworkIdentityParent"],
                "planDigests":q["artworkIdentityReferencePlans"].as_array().into_iter().flatten().map(|r|r["digest"].clone()).collect::<Vec<_>>(),"changedLatentCells":actual.cells,"changedLatentCodes":actual.channels,"subjectCells":actual.identities,"identityEstablished":false});
            if fine_reference{answer["artworkIdentityReference"]["localOnly"]=json!(true);}
            if q["artworkIdentityReferencePlans"].as_array().into_iter().flatten().any(|r|r.get("overlapSupport").is_some()){answer["artworkIdentityReference"]["observedOverlapChangedCells"]=json!(actual.overlap_cells);}
            if local{answer["artworkIdentityReference"]["localChangedCells"]=json!(actual.local_cells);answer["artworkIdentityReference"]["localChangedCodes"]=json!(actual.local_channels);answer["artworkIdentityReference"]["namedPartEstablished"]=json!(false);}
        }
        if let Some(mut proof)=owner_layout_receipt{proof["sourceConditionedFlowExecuted"]=json!(true);proof["nativeDecoderExecuted"]=json!(true);answer["artworkOwnerReferenceLayout"]=proof;}
        if let Some(mut proof)=owner_bank_receipt{proof["sourceConditionedFlowExecuted"]=json!(true);proof["nativeDecoderExecuted"]=json!(true);answer["artworkOwnerReferenceBank"]=proof;}
        if let Some(mut proof)=physical_foundation_receipt{proof["sourceConditionedFlowExecuted"]=json!(true);proof["nativeDecoderExecuted"]=json!(true);answer["artworkPhysicalFoundation"]=proof;}
        if let Some(mut detail)=physical_detail_receipt{detail["preparedSceneRetained"]=json!(self.artwork_physical_detail_cache.borrow().is_some());answer["artworkPhysicalDetail"]=detail;}
        if let Some(frame)=global_style{answer["artworkStyleTransport"]=frame.receipt();}
        if let Some(proof)=style_detail_receipt{answer["artworkStyleDetail"]=proof;}
        if let Some(proof)=chroma_receipt{answer["artworkChromaticDetail"]=proof;}
        if source.is_some(){answer["nativeRefinement"]=json!(REFINEMENT);}
        if let Some(weight)=global_weight{let aligned=matches!(q["artworkOverview"]["schema"].as_str(),Some("asterion.artwork-parent-overview/2"|"asterion.artwork-parent-overview/3"|"asterion.artwork-physical-reference/1"));
            answer["artworkContextFusion"]=json!({"schema":"asterion.artwork-local-global-field/1","globalWeight":weight,"sameStateAndTime":true,
                "coordinateAligned":aligned,"exteriorState":if aligned{"deterministic-parent-conditioned-bridge"}else{"legacy-same-index"}});
            if global_band{answer["artworkContextFusion"]["coarseBandVelocity"]=json!({"schema":crate::owned_inference::artwork_frame::BAND,"actualAreaIncidence":true,"separateLocalVelocityRetained":true,"paddedLocalCellsExcluded":true});}
            if late_global.is_some(){answer["artworkContextFusion"]["lateGlobalRefinement"]=json!("asterion.artwork-late-global-field/1");}
            if let Some(receipt)=global_reference_receipt{answer["artworkContextFusion"]["wholeParent"]=receipt;}
            if let Some(receipt)=physical_reference_receipt{answer["artworkContextFusion"]["physicalReference"]=json!({"schema":physical_reference::RECEIPT,"source":receipt["source"],"projectionSha256":receipt["projectionSha256"],"physicalReceiptSha256":q["artworkOverview"]["physicalReceiptSha256"],"samplingComplete":true,"artisticAcceptance":"unreviewed"});}}
        if compose_physical_global{
            let physical=&answer["artworkPhysicalDetail"];
            let parent=&q["artworkPhysicalDetail"]["parentRasterSha256"];
            let global=&answer["artworkContextFusion"]["wholeParent"];
            if &global["parentRasterSha256"]!=parent||global["latentSha256"].as_str().is_none()||
                physical["nativeSourceEncoderExecuted"].as_bool().is_none()||physical["changedLatentCodes"].as_u64().is_none()||
                answer["artworkContextFusion"]["sameStateAndTime"]!=true||answer["artworkContextFusion"]["coordinateAligned"]!=true{
                return Err("E_INTEGRITY: actual joint physical and global Artwork conditioning missing".into());
            }
            let proof=json!({"schema":PHYSICAL_GLOBAL_COMPOSITION,
                "parentRasterSha256":parent,"projectionSha256":global["projectionSha256"],"wholeParentLatentSha256":global["latentSha256"],
                "physicalSourceEncoderExecuted":physical["nativeSourceEncoderExecuted"],"physicalChangedLatentCodes":physical["changedLatentCodes"],
                "alignedGlobalFieldExecuted":true,"sameStateAndTime":true});
            answer["artworkPhysicalGlobalComposition"]=proof;
        }
        if compose_identity_global{
            let local=&answer["artworkIdentityReference"];
            let global=&answer["artworkContextFusion"]["wholeParent"];
            if local["parentRasterSha256"]!=q["artworkIdentityParent"]||global["parentRasterSha256"]!=q["artworkIdentityParent"]||
                global["latentSha256"].as_str().is_none()||answer["artworkContextFusion"]["sameStateAndTime"]!=true||
                answer["artworkContextFusion"]["coordinateAligned"]!=true{
                return Err("E_INTEGRITY: actual joint local/global Artwork conditioning missing".into());
            }
            // Both inputs reached the same signed flow above, and the same
            // decoded raster. This is actual conditioning, not identity or
            // artistic acceptance; those remain independently evaluated.
            let proof=json!({"schema":IDENTITY_GLOBAL_COMPOSITION,"parentRasterSha256":q["artworkIdentityParent"],
                "projectionSha256":global["projectionSha256"],"planDigests":local["planDigests"],
                "wholeParentLatentSha256":global["latentSha256"],"localCharacterConditioningExecuted":true,
                "alignedGlobalFieldExecuted":true,"sameStateAndTime":true,"canonicalIdentityEstablished":false});
            answer["artworkIdentityGlobalComposition"]=proof;
        }
        if artwork.is_some(){answer["artworkPhase"]=q["artworkPhase"].clone();answer["artworkSteps"]=json!(if texture_requested{0}else{steps.unwrap_or(regional_steps)});if texture_requested{answer["artworkTextureCodec"]=json!(true);if packed_requested{answer["artworkTexturePacked"]=json!(true);if trained_texture{answer["artworkTrainedTextureInput"]=json!({"schema":crate::native_artwork_texture::SERVING,"scale":texture_scale,"trainingTargetsAllocated":false});}}}if creative_coverage{answer["artworkCompositor"]=json!("coverage-native/2");}}
        if studio{answer["artworkHead"]=json!(label);if correction{answer["artworkCorrection"]=json!(true);}}
        if relational_context&&!relation_receipt.is_null(){answer["artworkRelationalContext"]=relation_receipt;}
        if complete_direction&&!literal_receipt.is_null(){literal_receipt["actualLiteralFlowExecuted"]=json!(true);answer["artworkCompleteDirection"]=literal_receipt;}
        if scoped_context&&!scoped_receipt.is_null(){answer["artworkScopedContext"]=scoped_receipt;}


        if lattice_decode{
            if let Some(scope)=parent_structure.as_ref(){
                let mut proof=scope.proof();proof["nativeDecodedProposal"]=json!(true);
                proof["outputSha256"]=json!(global_reference::sha(&bytes(answer["rgba"].as_str().ok_or("E_TYPE: shared structure raster")?,n*4)?));
                answer["artworkParentStructure"]=proof;
            }
            answer["artworkSteps"]=json!(0);
            answer["artworkLattice"]=json!({"schema":"asterion.artwork-shared-heun/1","kind":"decode",
                "inputWireSha256":format!("{:x}",Sha256::digest(operative::field(&q["artworkLattice"],"state")?.as_bytes())), "shape":[1,lc,lh,lw]});
        }
        b.output(&answer)?;Ok(answer)
    }
}

#[cfg(test)]
mod coverage_tests{
    #[test]fn composition_requires_exact_current_whole_parent_and_local_plan_roster(){
        use super::{identity_global_composition,IDENTITY_GLOBAL_COMPOSITION};
        let parent="a".repeat(64);
        let mut q=serde_json::json!({"artworkIdentityParent":parent,"artworkIdentityReferencePlans":[{"digest":"fixture"}],
            "artworkOverview":{"schema":"asterion.artwork-parent-overview/3","parentRasterSha256":parent}});
        assert!(!identity_global_composition(&q,true).unwrap());
        q["artworkIdentityGlobalComposition"]=serde_json::json!(IDENTITY_GLOBAL_COMPOSITION);
        assert!(identity_global_composition(&q,true).unwrap());
        assert!(identity_global_composition(&q,false).is_err());
        q["artworkOverview"]["parentRasterSha256"]=serde_json::json!("b".repeat(64));
        assert!(identity_global_composition(&q,true).is_err());
        q["artworkOverview"]["parentRasterSha256"]=serde_json::json!(parent);
        q["artworkIdentityReferencePlans"]=serde_json::json!([]);
        assert!(identity_global_composition(&q,true).is_err());
    }
    #[test]fn physical_and_whole_parent_conditioning_require_same_exact_parent_and_fine_stage(){
        use super::{physical_global_composition,PHYSICAL_GLOBAL_COMPOSITION,physical_reference};
        let parent="a".repeat(64);
        let mut q=serde_json::json!({"artworkPhase":"fine-construction","artworkLateGlobalRefinement":"asterion.artwork-late-global-field/1",
            "artworkPhysicalDetail":{"schema":physical_reference::DETAIL,"parentContext":physical_reference::CONTEXT,"parentRasterSha256":parent},
            "artworkOverview":{"schema":"asterion.artwork-parent-overview/3","parentRasterSha256":parent}});
        assert!(!physical_global_composition(&q,true).unwrap());
        q["artworkPhysicalGlobalComposition"]=serde_json::json!(PHYSICAL_GLOBAL_COMPOSITION);
        assert!(physical_global_composition(&q,true).unwrap());
        assert!(physical_global_composition(&q,false).is_err());
        q["artworkPhysicalDetail"]["parentRasterSha256"]=serde_json::json!("b".repeat(64));
        assert!(physical_global_composition(&q,true).is_err());
        q["artworkPhysicalDetail"]["parentRasterSha256"]=serde_json::json!(parent);
        q["artworkPhase"]=serde_json::json!("material-light");
        assert!(physical_global_composition(&q,true).is_err());
    }
    #[test]fn late_global_context_is_explicit_and_retains_local_dominance(){
        use super::ArtworkPhase::*;
        assert_eq!(IdentityGeometry.global_context_weight(false),Some(0.30));
        assert_eq!(MaterialLight.global_context_weight(false),Some(0.20));
        assert_eq!(FineConstruction.global_context_weight(false),None);
        assert_eq!(FinalCoherence.global_context_weight(false),None);
        assert_eq!(FineConstruction.global_context_weight(true),Some(0.125));
        assert_eq!(FinalCoherence.global_context_weight(true),Some(0.25));
        assert_eq!(IdentityGeometry.global_context_weight(true),None);
        assert_eq!(Enhancement.global_context_weight(true),None);
    }

    #[test]fn actual_canvas_reconciles_exclusive_overlapping_character_regions_without_touching_intersection()->Result<()>{
        let c=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(operative::Limits{work:1_000_000_000,memory_bytes:128<<20,..Default::default()},&c);
        let reference=|right:bool|(0..1024).map(|i|{
            let x=i%32;let y=i/32;
            let (a,z)=if right{(18,26)}else{(5,14)};
            if (a..a+5).contains(&x)&&(8..21).contains(&y){[0.8,0.2,0.2]}
            else if (z..z+5).contains(&x)&&(8..21).contains(&y){[0.2,0.8,0.2]}
            else{[0.45;3]}
        }).collect::<Vec<_>>();
        let a=reference(false);let z=reference(true);
        let (a,_)=crate::knowledge_appearance::construct("CH1",&[a.clone(),a.clone(),a],&mut b)?;
        let (z,_)=crate::knowledge_appearance::construct("CH2",&[z.clone(),z.clone(),z],&mut b)?;
        let (w,h)=(64,32);let raw=(0..w*h).flat_map(|i|{
            let x=i%w;let y=i/w;let band=(8..21).contains(&y);
            if band&&((7..13).contains(&x)||(46..52).contains(&x)){[168,50,45,255]}
            else if band&&((18..24).contains(&x)||(56..62).contains(&x)){[45,165,45,255]}
            else{[115,115,115,255]}
        }).collect::<Vec<_>>();
        let hex=raw.iter().map(|x|format!("{x:02x}")).collect::<String>();
        let q=json!({"rgba":hex,"artworkConstruction":{"characters":[{"id":"CH1","appearance":a},{"id":"CH2","appearance":z}],
            "scene":{"subjects":[{"characterIdentity":"CH1","bounds":[0.,0.,0.625,1.]},{"characterIdentity":"CH2","bounds":[0.375,0.,1.,1.]}]}}});
        let result=reconcile_artwork_subjects(&q,w,h,&mut b)?;
        let out=bytes(result["rgba"].as_str().unwrap(),raw.len())?;
        for y in 0..h{for x in 24..40{let i=4*(y*w+x);assert_eq!(&out[i..i+4],&raw[i..i+4]);}}
        for row in result["subjects"].as_array().unwrap(){assert_eq!(row["state"],"partially-visible-appearance-proposal","{row}");
            assert!(row["changedPixels"].as_u64().unwrap()>0,"{row}");assert_eq!(row["unassignedOverlapPixels"],16*h);}
        assert_eq!(result["qualityAccepted"],false);Ok(())
    }

    #[test]
    fn exact_f32_lattice_wire_has_no_implicit_quantization_or_nonfinite_values()->Result<()>{
        use std::sync::atomic::AtomicBool;
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancel);
        let tensor=json!({"shape":[1,1,2,2],"values":[-0.0,1.25,-300.5,0.125]});
        let wire=lattice_wire(&tensor,1,2,2,&mut b)?;
        let result=lattice_tensor(&json!(wire),1,2,2,&mut b)?;
        for i in 0..4{assert_eq!((result["values"][i].as_f64().unwrap()as f32).to_bits(),(tensor["values"][i].as_f64().unwrap()as f32).to_bits());}
        assert!(lattice_tensor(&json!("0000c07f"),1,1,1,&mut b).is_err());
        Ok(())
    }

    use super::*;

    #[test]
    fn authored_camera_foundation_maps_complete_aspect_crop_without_exterior_repetition()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let mut raw=vec![0u8;4*4*4];
        for y in 1..3{for x in 0..4{raw[4*(y*4+x)..4*(y*4+x)+4].copy_from_slice(if x<2{&[255,0,0,255]}else{&[0,0,255,255]});}}
        let view=json!({"width":4,"height":4,"fitted":[0,1,4,2],"projectionSha256":global_reference::sha(&raw),"rgba":raw.iter().map(|v|format!("{v:02x}")).collect::<String>()});
        let (media,crop)=physical_foundation_media(&view,8,8,400,200,4,&mut b)?;
        assert_eq!(crop,[0,2,8,4]);assert_eq!(media["shape"],json!([1,4,8,8]));
        let values=media["values"].as_array().unwrap();
        for y in 0..8{for x in 0..8{
            let i=y*8+x;
            if !(2..6).contains(&y){for k in 0..4{assert_eq!(values[k*64+i],-1.);}}
            else{assert_eq!(values[3*64+i],1.);if x==0{assert_eq!(values[i],1.);assert_eq!(values[2*64+i],-1.);}if x==7{assert_eq!(values[i],-1.);assert_eq!(values[2*64+i],1.);}}
        }}
        let mut stale=view.clone();stale["projectionSha256"]=json!("0".repeat(64));
        assert!(physical_foundation_media(&stale,8,8,400,200,4,&mut b).is_err());Ok(())
    }

    #[test]
    fn e01_paged_artwork_passes_have_distinct_numeric_responsibilities(){
        let identity=ArtworkPhase::IdentityGeometry.residual(8.,24.,0.8);
        let lighting=ArtworkPhase::MaterialLight.residual(8.,24.,0.8);
        let fine=ArtworkPhase::FineConstruction.residual(8.,24.,0.8);
        let final_pass=ArtworkPhase::FinalCoherence.residual(8.,24.,0.8);
        assert_ne!(identity,lighting);assert_ne!(lighting,fine);assert_ne!(fine,final_pass);
        assert!(final_pass.abs()<fine.abs());
        // High-detail finishing does not introduce a low-frequency shift.
        assert_eq!(ArtworkPhase::FineConstruction.residual(0.,24.,0.8),0.);
        assert_eq!(ArtworkPhase::Enhancement.residual(0.,24.,0.8),0.);
        assert!(ArtworkPhase::IdentityGeometry.creative_residual(0.,100.,0.5)>ArtworkPhase::IdentityGeometry.residual(0.,100.,0.5));
        assert!(ArtworkPhase::MaterialLight.creative_residual(0.,100.,0.0)>ArtworkPhase::MaterialLight.residual(0.,100.,0.0));
        assert_eq!(ArtworkPhase::FineConstruction.creative_residual(0.,100.,0.0),0.);
    }

    #[test]
    fn transparent_rgb_is_not_encoder_or_lift_evidence(){
        let hidden=[255,172,46,0];
        let none=[0,0,0,0];
        let visible=[255,172,46,128];
        for channel in 0..4{assert_eq!(source_value(&hidden,channel),source_value(&none,channel));}
        assert_eq!(source_value(&visible,0),1.);
        assert_eq!(source_value(&visible,3),128./127.5-1.);
        assert_eq!(observed_luminance(&hidden,0.27),0.27);
        assert_eq!(observed_luminance(&none,0.27),0.27);
        let full=[255,172,46,255];
        assert_eq!(observed_luminance(&full,0.27),luminance(&full));
        assert!(observed_luminance(&visible,0.27)<luminance(&visible));
    }

    #[test]
    fn hidden_parent_or_proposal_can_never_change_a_visible_detail_residual()->Result<()>{
        let mut a=[0u8;100];
        a[4*12..4*12+4].copy_from_slice(&[80,100,120,255]);
        a[4*13..4*13+4].copy_from_slice(&[110,130,150,128]);
        let mut z=a;
        for pixel in z.chunks_exact_mut(4){
            if pixel[3]==0{pixel[..3].copy_from_slice(&[255,31,197]);}
        }
        let proposal=|i|(match i{12=>100.,13=>80.,_=>10.})/127.5-1.;
        let replacement=|i|(match i{12=>100.,13=>80.,_=>250.})/127.5-1.;
        let start=refined_detail(&a,5,5,12,0,|i|Ok(proposal(i)),100.,0.)?;
        let end=refined_detail(&z,5,5,12,0,|i|Ok(replacement(i)),100.,0.)?;
        assert_eq!(start,end);
        let coverage=(36.*255.+24.*128.)/255.;
        let expected=(24.*128./255.)*50./coverage;
        assert!((start-expected).abs()<1e-12);
        // No visible neighbour: there is no high-frequency evidence, not
        // a gradient from treating transparency as black.
        a[4*13+3]=0;
        assert!(refined_detail(&a,5,5,12,0,|i|Ok(proposal(i)),100.,0.)?.abs()<1e-12);
        Ok(())
    }

    #[test]
    fn opaque_parent_keeps_original_gaussian_detail_contract()->Result<()>{
        let mut a=[255u8;100];
        for i in 0..25{a[4*i]=((i*i+7*i)%191+5)as u8;}
        let proposal=|i:usize|((i*i*13+i*2)%211+3)as f64/113.-1.;
        let kernel=[1.,4.,6.,4.,1.];
        let (mut original_mean,mut proposal_mean)=(0.,0.);
        for i in 0..25{
            let gaussian=kernel[i/5]*kernel[i%5];
            original_mean+=gaussian*f64::from(a[4*i])/256.;
            proposal_mean+=gaussian*(proposal(i).clamp(-1.,1.)+1.)*127.5/256.;
        }
        // Preserve the old operation order as well as the structural lift.
        let value=(proposal(12).clamp(-1.,1.)+1.)*127.5;
        let expected=(value-proposal_mean)-(f64::from(a[48])-original_mean)+1.25;
        assert_eq!(refined_detail(&a,5,5,12,0,|i|Ok(proposal(i)),value,1.25)?,expected);
        Ok(())
    }
}
