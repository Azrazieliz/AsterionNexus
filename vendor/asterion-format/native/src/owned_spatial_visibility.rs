//! Geometric visibility over the actual retained spatial event path.
//! No sample is allowed to stand for continuous path coverage, and a
//! material can still make a geometrically visible point transparent.
use super::{bytes,clock_projection,evaluate,real,shape,size,Anchor,Budget,Path,Range,Result,State,Value,ZERO};
use crate::scene_asset::{event_camera,production_rotating_axes,EventCamera};
use crate::scene_camera_dolly::{exact_time,Dolly,Interpolation};
use serde_json::json;
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
type Point=[Range;3];
#[derive(Clone,Copy,PartialEq)]
struct CameraStep{eye:[f32;3],axes:Option<[[f64;3];3]>,scale:Option<f64>}
fn exact(p:[f64;3])->Point{p.map(Range::exact)}
fn sub(a:Point,z:Point)->Point{std::array::from_fn(|i|a[i].sub(z[i]))}
fn dot(a:Point,z:Point)->Range{a.into_iter().zip(z).fold(ZERO,|sum,(a,z)|sum.add(a.mul(z)))}
fn cross(a:Point,z:Point)->Point{std::array::from_fn(|i|a[(i+1)%3].mul(z[(i+2)%3]).sub(a[(i+2)%3].mul(z[(i+1)%3])))}

pub(super) struct Scope<'a>{camera:EventCamera,dolly:Option<Dolly>,subject:&'a Value,chosen:&'a Anchor<'a>,phases:BTreeSet<&'a str>,margin:f64,triangles:Vec<[usize;3]>,target:usize}
impl<'a> Scope<'a>{
    pub(super) fn read(scope:&'a Value,request:&'a Value,actor:&'a Anchor<'a>,target:&'a Anchor<'a>,recovery:&'a Anchor<'a>,geometry:&Value,
        view:&Value,extent:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if !shape(scope,&["schema","subject","phases","minimumScreenMarginPixels","maximumTriangles"])||
            scope["schema"]!="asterion.native-spatial-event-visibility/1"{
            return Err("E_TYPE: actual signed spatial event visibility scope".into());
        }
        let (subject,chosen)=match scope["subject"].as_str(){
            Some("actor")=>(&request["actor"],actor),Some("target")=>(&request["target"],target),Some("recoveryAnchor")=>(&request["recoveryAnchor"],recovery),
            _=>return Err("E_SCOPE: visibility must name an actual bound event material point".into()),
        };
        let mut phases=BTreeSet::new();
        for row in scope["phases"].as_array().filter(|v|!v.is_empty()&&v.len()<=5).ok_or("E_SCOPE: actual visibility event phases")?{
            b.charge(4,c)?;b.reserve(64)?;
            let phase=row.as_str().filter(|v|super::PHASES.contains(v)).ok_or("E_SCOPE: visibility phase is not an enrolled event phase")?;
            if !phases.insert(phase){return Err("E_SCOPE: repeated active visibility phase".into());}
        }
        Self::bind(scope,subject,chosen,phases,geometry,view,extent,b,c)
    }
    pub(super) fn read_action(scope:&Value,request:&'a Value,actor:&'a Anchor<'a>,target:&'a Anchor<'a>,geometry:&Value,
        view:&Value,extent:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if !shape(scope,&["schema","subject","minimumScreenMarginPixels","maximumTriangles"])||
            scope["schema"]!="asterion.native-spatial-action-visibility/1"{
            return Err("E_TYPE: actual signed variable spatial action visibility scope".into());
        }
        let (subject,chosen)=match scope["subject"].as_str(){
            Some("actor")=>(&request["actor"],actor),Some("target")=>(&request["target"],target),
            _=>return Err("E_SCOPE: action visibility must name its actual bound actor or target".into()),
        };
        Self::bind(scope,subject,chosen,BTreeSet::new(),geometry,view,extent,b,c)
    }
    pub(super) fn read_persistent(scope:&'a Value,chosen:&'a Anchor<'a>,geometry:&Value,view:&Value,
        extent:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        Self::bind(scope,&scope["anchor"],chosen,BTreeSet::new(),geometry,view,extent,b,c)
    }
    fn bind(scope:&Value,subject:&'a Value,chosen:&'a Anchor<'a>,phases:BTreeSet<&'a str>,geometry:&Value,
        view:&Value,extent:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if chosen.weights.iter().any(|v|!v.defined||v.low<=0.){
            return Err("E_SCOPE: continuous visible anchor must lie strictly inside its actual oriented face".into());
        }
        let camera=event_camera(view,extent)?;
        let dolly=if view["cameraDolly"].is_null(){None}else{
            let count=Dolly::count(&view["cameraDolly"])?;
            b.reserve(bytes(count,192)?)?;b.charge(u64::try_from(count)?.checked_mul(96).ok_or("E_LIMIT: moving camera evidence admission")?,c)?;
            let track=Dolly::read(&view["cameraDolly"],c)?;
            if let Some(basis)=track.sample_basis(0.,Some([0,1]))?{
                let [right,up,forward]=production_rotating_axes(basis);
                if [right,up,forward].into_iter().flatten().zip([camera.right,camera.up,camera.forward].into_iter().flatten())
                    .any(|(a,z)|(a-z).abs()>3e-6){
                    return Err("E_BINDING: initial stepped moving view differs from the original production basis".into());
                }
            }
            if track.keys[0].eye.map(f64::from)!=camera.eye{
                return Err("E_BINDING: actual moving visibility eye starts outside the authored view basis".into());
            }
            if (camera.orthographic&&track.has_lens())||track.keys[0].fov.is_some_and(|fov|fov!=camera.vertical_fov_degrees){
                return Err("E_BINDING: signed visibility optical trajectory starts outside the production lens".into());
            }
            Some(track)
        };
        let margin=real(&scope["minimumScreenMarginPixels"])?;
        if margin<=0.||margin>=0.5*camera.width.min(camera.height){return Err("E_SCOPE: positive open viewport margin for continuous visibility".into());}
        let rows=geometry["triangles"].as_array().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual visibility triangle universe")?;
        if rows.len()>size(&scope["maximumTriangles"])?{return Err("E_BUDGET: actual visibility occluder universe exceeds its signed grant".into());}
        let vertices=geometry["vertices"].as_array().ok_or("E_BINDING: actual visibility position universe")?.len();
        b.reserve(bytes(rows.len(),std::mem::size_of::<[usize;3]>())?)?;
        let mut triangles=Vec::new();triangles.try_reserve_exact(rows.len())?;
        let mut target=None;
        for (i,row) in rows.iter().enumerate(){
            b.charge(16,c)?;
            if row["source"]["component"]==subject["component"]&&row["source"]["triangle"]==subject["triangle"]&&target.replace(i).is_some(){
                return Err("E_BINDING: duplicate actual material visibility face".into());
            }
            let v=row["vertices"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual visibility triangle indices")?;
            let indices=[size(&v[0])?,size(&v[1])?,size(&v[2])?];
            if indices.iter().any(|i|*i>=vertices){return Err("E_BINDING: visibility surface escapes actual native vertex incidence".into());}
            triangles.push(indices);
        }
        Ok(Self{camera,dolly,subject,chosen,phases,margin,triangles,target:target.ok_or("E_BINDING: actual visibility target face disappeared")?})
    }
    pub(super) fn applies(&self,phase:&str)->bool{self.phases.contains(phase)}
    pub(super) fn identity(&self)->Value{json!({"subject":self.subject,"nativeViewBasisPinned":true,
        "projection":if self.camera.orthographic{"orthographic"}else{"perspective"},"minimumScreenMarginPixels":self.margin,"geometryOnly":true,
        "movingCameraEyeBound":self.dolly.is_some()})}
}
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
enum AlphaSupport{Solid,Hidden,Unresolved}
#[derive(Clone,Copy)]
enum BoundAlpha<'a>{Solid,Unresolved,Threshold{factor:f64,texture:[f64;2],inline:Option<&'a Value>,cutoff:f64,blend:bool}}
fn exact_texture_alpha(texture:&Value,b:&mut Budget,c:&AtomicBool)->Result<[f64;2]>{
    if texture.get("resource").is_some()||texture.get("bytes").is_some(){return Ok([0.,1.]);}
    let mut extrema=[255u8,0u8];
    let mut record=|a:u8|{extrema[0]=extrema[0].min(a);extrema[1]=extrema[1].max(a);};
    if let Some(shape)=texture["shape"].as_array().filter(|v|v.len()==3){
        let channels=size(&shape[2])?;
        let pixels=size(&shape[0])?.checked_mul(size(&shape[1])?).filter(|v|*v>0).ok_or("E_LIMIT: actual texture alpha extent")?;
        let extent=pixels.checked_mul(channels).ok_or("E_LIMIT: actual texture alpha channel incidence")?;
        let values=texture["values"].as_array().filter(|v|v.len()==extent).ok_or("E_SHAPE: complete actual native texture color samples")?;
        if matches!(channels,1|3){return Ok([1.,1.]);}
        if channels!=4{return Err("E_SHAPE: actual native texture RGB or RGBA".into());}
        for pixel in values.chunks_exact(4){
            b.charge(8,c)?;
            let a=real(&pixel[3])?;
            if !(0. ..=255.).contains(&a)||a.fract()!=0.{return Err("E_RANGE: exact native HWC alpha octet".into());}
            record(a as u8);
        }
    }else if let Some(rows)=texture.get("rgba").unwrap_or(texture).as_array().filter(|v|!v.is_empty()){
        let width=rows[0].as_array().map(Vec::len).filter(|v|*v>0).ok_or("E_SHAPE: actual native alpha rows")?;
        let byte_values=texture["dtype"]=="u8";
        let maximum=if byte_values{255.}else{1.};
        for row in rows{
            for pixel in row.as_array().filter(|v|v.len()==width).ok_or("E_SHAPE: complete native RGBA alpha row")?{
                b.charge(12,c)?;
                let a=real(pixel.as_array().filter(|v|v.len()==4).ok_or("E_SHAPE: actual inline RGBA texture sample")?.get(3)
                    .ok_or("E_SHAPE: actual alpha value")?)?;
                if !(0. ..=maximum).contains(&a){return Err("E_RANGE: actual native texture alpha sample".into());}
                record((a*if byte_values{1.}else{255.}).round()as u8);
            }
        }
    }else{return Ok([0.,1.]);}
    // The renderer uses convex sampling/mipmap averages of actual alpha.
    Ok(extrema.map(|v|f64::from(f32::from(v)/255.)))
}
fn alpha_source<'a>(material:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<BoundAlpha<'a>>{
    let gltf=material.get("gltf").filter(|v|v.is_object());
    let scoped=gltf.unwrap_or(material);
    if !material["nativeRayTransmission"].is_null()||!material["nativeVolumeAbsorption"].is_null(){
        return Ok(BoundAlpha::Unresolved);
    }
    let blend=scoped["alphaMode"]=="BLEND";
    if !blend&&scoped["alphaMode"]!="MASK"{return Ok(BoundAlpha::Solid);}
    let base=if gltf.is_some(){material.get("base_color").or_else(||scoped["pbrMetallicRoughness"].get("baseColorFactor"))}
        else{material.get("baseColor").or_else(||material.get("base_color"))};
    let factor=base.map_or(Ok(1.),|v|->Result<f64>{
        let row=v.as_array().filter(|v|v.len()==4).ok_or("E_SHAPE: authored MASK base color")?;
        let value=real(&row[3])?;
        if !(0. ..=1.).contains(&value){return Err("E_RANGE: actual MASK base alpha".into());}
        Ok(f64::from(value as f32))
    })?;
    let cutoff=scoped.get("alphaCutoff").map(real).transpose()?.unwrap_or(0.5);
    if !(0. ..=f64::from(f32::MAX)).contains(&cutoff){return Err("E_RANGE: actual MASK alpha cutoff".into());}
    let inline=if gltf.is_some(){material.get("texture_rgba")}else{material.get("baseTexture").or_else(||material.get("texture_rgba"))};
    let texture=if let Some(inline)=inline{exact_texture_alpha(inline,b,c)?}
        else if gltf.is_some()&&!scoped["pbrMetallicRoughness"]["baseColorTexture"].is_null(){[0.,1.]}
        else{[1.,1.]};
    Ok(BoundAlpha::Threshold{factor,texture,inline,cutoff:f64::from(cutoff as f32),blend})
}
#[derive(Clone,Copy)]
enum Wrap{Clamp,Repeat,Mirror}
fn wrap(v:&Value)->Result<Wrap>{
    match (v.as_str(),v.as_u64()){
        (Some("clamp"|"clamp-to-edge"),_)|(_,Some(33071))=>Ok(Wrap::Clamp),
        (Some("repeat"),_)|(_,Some(10497))=>Ok(Wrap::Repeat),
        (Some("mirror"|"mirrored-repeat"),_)|(_,Some(33648))=>Ok(Wrap::Mirror),
        _ if v.is_null()=>Ok(Wrap::Repeat),
        _=>Err("E_TYPE: exact localized alpha sampler wrapping".into()),
    }
}
fn possible_indices(uv:Range,size:usize,mode:Wrap,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<usize>>>{
    if !uv.defined||uv.low.abs().max(uv.high.abs())>1e5{return Ok(None);}
    let n=i64::try_from(size)?;
    // The admitted width and UV bounds keep this exact integer range
    // away from Rust's saturating float casts. Widen for raster f32
    // perspective arithmetic, both base-level filter supports and wrap.
    let guard=256.*f64::from(f32::EPSILON)*(1.+uv.low.abs().max(uv.high.abs()))*size as f64+2.;
    let lo=(uv.low*size as f64-0.5-guard).floor()as i64;
    let hi=(uv.high*size as f64+0.5+guard).floor()as i64;
    let map=|index:i64|match mode{
        Wrap::Clamp=>index.clamp(0,n-1),
        Wrap::Repeat=>index.rem_euclid(n),
        Wrap::Mirror=>{let index=index.rem_euclid(2*n);if index<n{index}else{2*n-index-1}},
    };
    let mut values=BTreeSet::new();
    if matches!(mode,Wrap::Clamp){
        let a=map(lo);let z=map(hi);
        if z-a>=4096{return Ok(None);}
        for i in a..=z{b.charge(4,c)?;b.reserve(64)?;values.insert(i as usize);}
    }else if hi-lo>=2*n{
        if size>4096{return Ok(None);}
        for i in 0..size{b.charge(4,c)?;b.reserve(64)?;values.insert(i);}
    }else{
        if hi-lo>=8192{return Ok(None);}
        for raw in lo..=hi{
            b.charge(8,c)?;
            let index=map(raw)as usize;
            if !values.contains(&index){b.reserve(64)?;values.insert(index);}
        }
    }
    Ok(Some(values.into_iter().collect()))
}
fn localized_texture_alpha(owner:&Value,face:usize,source:&Value,animated_offset:Option<[Range;2]>,weights:Option<[Range;3]>,
    b:&mut Budget,c:&AtomicBool)->Result<Option<[f64;2]>>{
    let sampler=&source["sampler"];
    if !matches!(sampler["min"].as_str(),Some("nearest"|"linear"))||source.get("resource").is_some()||source.get("bytes").is_some(){
        return Ok(None);
    }
    let Some(shape)=source["shape"].as_array().filter(|v|v.len()==3&&v[2].as_u64()==Some(4))else{return Ok(None)};
    let height=size(&shape[0])?;let width=size(&shape[1])?;
    if height==0||width==0||width>1<<20||height>1<<20{return Ok(None);}
    let all=source["values"].as_array().filter(|v|height.checked_mul(width).and_then(|n|n.checked_mul(4))==Some(v.len()))
        .ok_or("E_SHAPE: actual texture alpha source rows")?;
    let coord=source.get("texCoord").or_else(||source.get("uvSet")).map(size).transpose()?.unwrap_or(0);
    if let (Some(a),Some(z))=(source.get("texCoord"),source.get("uvSet")){if a!=z{return Err("E_BINDING: texture UV aliases differ".into());}}
    let key=coord.to_string();
    let uv=owner["texcoords"].get(&key).or_else(||(coord==0&&!owner["uv"].is_null()).then(||&owner["uv"]));
    let Some(uv)=uv.and_then(Value::as_array)else{return Ok(None)};
    let faces=owner["faces"].as_array().ok_or("E_BINDING: actual retained localized-mask face incidence")?;
    let tri=faces.get(face).and_then(Value::as_array).filter(|v|v.len()==3).ok_or("E_BINDING: actual localized alpha triangle")?;
    let pair=|name:&str,default:[f32;2]|->Result<[f32;2]>{
        let Some(v)=source.get(name)else{return Ok(default)};
        let row=v.as_array().filter(|v|v.len()==2).ok_or("E_SHAPE: actual sampled UV transform pair")?;
        Ok([real(&row[0])? as f32,real(&row[1])? as f32])
    };
    let extent=pair("scale",[1.;2])?;
    let angle=source.get("rotation").map(real).transpose()?.unwrap_or(0.)as f32;
    if !angle.is_finite()||extent.iter().any(|x|!x.is_finite()){return Ok(None);}
    let (cos,sin)=(angle.cos(),angle.sin());
    let transform=[[cos*extent[0],-sin*extent[1]],[sin*extent[0],cos*extent[1]]];
    let offset=if let Some(value)=animated_offset{value}else{pair("offset",[0.;2])?.map(|v|Range::exact(f64::from(v)))};
    let mut low=[f64::INFINITY;2];let mut high=[f64::NEG_INFINITY;2];
    let mut local=[ZERO;2];
    for (i,v) in tri.iter().enumerate(){
        b.charge(48,c)?;
        let source=uv.get(size(v)?).and_then(Value::as_array).filter(|v|v.len()==2).ok_or("E_BINDING: actual texture UV corner")?;
        let data=[real(&source[0])? as f32,real(&source[1])? as f32].map(|v|Range::exact(f64::from(v)));
        for k in 0..2{
            let [a,z]=transform[k].map(|v|Range::exact(f64::from(v)));
            let magnitude=a.low.abs()*data[0].low.abs()+z.low.abs()*data[1].low.abs()+offset[k].low.abs().max(offset[k].high.abs());
            if !magnitude.is_finite()||magnitude>1e8{return Ok(None);}
            let round=256.*f64::from(f32::EPSILON)*(1.+magnitude);
            let point=a.mul(data[0]).add(z.mul(data[1])).add(offset[k]).add(Range::interval(-round,round));
            if !point.defined{return Ok(None);}
            if let Some(weights)=weights{local[k]=local[k].add(point.mul(weights[i]));}
            else{low[k]=low[k].min(point.low);high[k]=high[k].max(point.high);}
        }
    }
    if weights.is_some(){
        if local.iter().any(|v|!v.defined){return Ok(None);}
        low=local.map(|v|v.low);high=local.map(|v|v.high);
    }
    let Some(x)=possible_indices(Range::interval(low[0],high[0]),width,wrap(&sampler["wrapS"])?,b,c)?else{return Ok(None)};
    let Some(y)=possible_indices(Range::interval(low[1],high[1]),height,wrap(&sampler["wrapT"])?,b,c)?else{return Ok(None)};
    let pixels=x.len().checked_mul(y.len()).ok_or("E_LIMIT: bounded local texture alpha")?;
    if pixels>4096||pixels==0{return Ok(None);}
    let mut extrema=[255f64,0f64];
    for row in y{for &col in &x{
        b.charge(12,c)?;
        let value=real(&all[(row*width+col)*4+3])?;
        if !(0. ..=255.).contains(&value)||value.fract()!=0.{return Err("E_RANGE: actual local RGBA alpha octet".into());}
        extrema[0]=extrema[0].min(value);extrema[1]=extrema[1].max(value);
    }}
    Ok(Some(extrema.map(|a|f64::from((a as f32)/255.))))
}
fn face_alpha(owner:&Value,face:usize,alpha:BoundAlpha<'_>,animated_offset:Option<[Range;2]>,b:&mut Budget,c:&AtomicBool)->Result<AlphaSupport>{
    face_alpha_at(owner,face,alpha,animated_offset,None,b,c)
}
fn face_alpha_at(owner:&Value,face:usize,alpha:BoundAlpha<'_>,animated_offset:Option<[Range;2]>,weights:Option<[Range;3]>,b:&mut Budget,c:&AtomicBool)->Result<AlphaSupport>{
    let BoundAlpha::Threshold{factor,mut texture,inline,cutoff,blend}=alpha else{
        return Ok(if matches!(alpha,BoundAlpha::Unresolved){AlphaSupport::Unresolved}else{AlphaSupport::Solid});
    };
    let mut vertex:[f64;2]=[1.;2];
    let colors=owner.get("colors").filter(|v|!v.is_null()).and_then(|v|if v.is_object(){v.get("0")}else{Some(v)});
    if let Some(colors)=colors{
        let values=colors.as_array().ok_or("E_SHAPE: actual native vertex alpha rows")?;
        let tri=owner["faces"].as_array().and_then(|v|v.get(face)).and_then(Value::as_array).filter(|v|v.len()==3)
            .ok_or("E_BINDING: actual rendered triangle indices for native vertex alpha")?;
        vertex=[1.,0.];
        let mut local=ZERO;
        for (i,index) in tri.iter().enumerate(){
            b.charge(16,c)?;
            let row=values.get(size(index)?).and_then(Value::as_array).filter(|v|v.len()==4)
                .ok_or("E_BINDING: actual rendered vertex alpha source")?;
            let alpha=real(&row[3])?;
            if !(0. ..=1.).contains(&alpha){return Err("E_RANGE: actual native vertex alpha".into());}
            let alpha=f64::from(alpha as f32);
            if let Some(weights)=weights{local=local.add(Range::exact(alpha).mul(weights[i]));}
            vertex[0]=vertex[0].min(alpha);vertex[1]=vertex[1].max(alpha);
        }
        if weights.is_some()&&vertex[0]!=vertex[1]{
            if !local.defined{return Ok(AlphaSupport::Unresolved);}
            vertex=[local.low.max(0.),local.high.min(1.)];
        }
    }
    if texture[0]!=texture[1]{
        if let Some(inline)=inline{
            let local=b.with_live_scope(|b|localized_texture_alpha(owner,face,inline,animated_offset,weights,b,c))?;
            if let Some(local)=local{texture=local;}
        }
    }
    if blend{
        // Blend is not a binary mask. Admit only genuinely zero source
        // factors or a truly unit factor at all actual source contributors.
        // Unknown/animated alpha and transmitting optics are not opaque.
        return Ok(if factor==0.||vertex[1]==0.||texture[1]==0.{AlphaSupport::Hidden}
            else if factor==1.&&vertex[0]==1.&&texture[0]==1.{AlphaSupport::Solid}
            else{AlphaSupport::Unresolved});
    }
    let low=factor*vertex[0]*texture[0];let high=factor*vertex[1]*texture[1];
    // Widen for binary32 interpolation, filter and mipmap rounding.
    let round=0.005+32.*f64::from(f32::EPSILON);
    Ok(if high+round<cutoff{AlphaSupport::Hidden}else if low-round>=cutoff{AlphaSupport::Solid}else{AlphaSupport::Unresolved})
}
/// Rebind each actual collision triangle to its rendered source
/// material slot. Filter only a proved whole-face native MASK gate:
/// heterogeneous/undecoded alpha support stays unresolved unless the
/// complete admitted material envelope is on one side of the cutoff.
#[derive(Clone,Copy)]
struct FaceAlphaSource<'a>{
    owner:&'a Value,ordinal:usize,bound:BoundAlpha<'a>,
    offsets:Option<&'a [Value]>,opacity:Option<&'a [Value]>,
}
impl FaceAlphaSource<'_>{
    fn bound_on_cell(&self,key:usize,b:&mut Budget,c:&AtomicBool)->Result<BoundAlpha<'_>>{
        let Some(keys)=self.opacity else{return Ok(self.bound);};
        let first=keys.get(key).ok_or("E_CLOCK: retained ray opacity cell does not exist")?;
        let last=keys.get(key+1).unwrap_or(first);
        b.charge(32,c)?;
        let a=real(&first[0])?;let z=real(&last[0])?;
        // Do not infer the extremes from rounded alphas. An exactly
        // constant enrolled factor is the only supported animated
        // binary observation; partial/varying alpha remains unproved.
        if a!=z||(a!=0.&&a!=1.){return Ok(BoundAlpha::Unresolved);}
        if let BoundAlpha::Threshold{texture,inline,cutoff,blend:true,..}=self.bound{
            Ok(BoundAlpha::Threshold{factor:a,texture,inline,cutoff,blend:true})
        }else{Ok(BoundAlpha::Unresolved)}
    }
    fn offset_on_cell(&self,key:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<[Range;2]>>{
        let Some(keys)=self.offsets else{return Ok(None);};
        let first=keys.get(key).ok_or("E_CLOCK: retained ray material cell does not exist")?;
        let last=keys.get(key+1).unwrap_or(first);
        let mut output=[ZERO;2];
        for (i,d) in output.iter_mut().enumerate(){
            b.charge(32,c)?;
            let a=f64::from(real(&first[i])? as f32);let z=f64::from(real(&last[i])? as f32);
            // Both enrolled interpolants (linear and monotone Hermite
            // ease-in/out) are convex combinations on one interval. The
            // terminal key uses a singleton; no unrelated frame enters.
            let round=(1.+a.abs().max(z.abs()))*16.*f64::from(f32::EPSILON);
            *d=Range::interval(a.min(z),a.max(z)).add(Range::interval(-round,round));
        }
        Ok(Some(output))
    }
}
pub(super) struct MaskTimeline<'a>{
    tracks:Vec<Option<&'a [Value]>>,changes:Vec<bool>,alpha:Vec<AlphaSupport>,double_sided:Vec<bool>,
    sources:Vec<FaceAlphaSource<'a>>,
}
impl<'a> MaskTimeline<'a>{
    pub(super) fn read(timeline:&'a Value,appearance:&'a Value,geometry:&Value,times:&[Value],force:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let authored=&timeline["materialChannels"];
        let channels=authored["channels"].as_array().map(Vec::as_slice).unwrap_or(&[]);
        let changing=channels.iter().any(|row|matches!(row["property"].as_str(),Some("surface-visibility"|"base-color-uv-offset"|"blend-opacity")));
        let needs_alpha=|row:&Value|matches!(row["alphaMode"].as_str(),Some("MASK"|"BLEND"))||
            matches!(row["gltf"]["alphaMode"].as_str(),Some("MASK"|"BLEND"))||
            !row["nativeRayTransmission"].is_null()||!row["nativeVolumeAbsorption"].is_null();
        let material_scope=appearance["materials"].as_array().is_some_and(|rows|rows.iter().any(needs_alpha))||
            appearance["components"].as_array().is_some_and(|parts|
                parts.iter().any(|part|part["faceMaterials"].is_null()&&part["material"].is_object()&&needs_alpha(&part["material"])));
        if !force&&!changing&&!material_scope{return Ok(None);}
        let original=if changing{authored["times"].as_array().filter(|v|v.len()==times.len()).ok_or("E_CLOCK: signed material visibility shares the actual path clock")?.as_slice()}else{&[]};
        for (one,two) in original.iter().zip(times){
            b.charge(32,c)?;
            if super::cmp(super::ratio(one)?,super::ratio(two)?)!=std::cmp::Ordering::Equal{
                return Err("E_CLOCK: exact native visibility mask moved off its actual retained path clock".into());
            }
        }
        let materials=appearance["materials"].as_array().ok_or("E_BINDING: actual native material authority for typed visibility")?;
        let components=appearance["components"].as_array().ok_or("E_BINDING: actual native face/material authority for typed visibility")?;
        b.reserve(bytes(materials.len(),128)?)?;
        let alpha_sources=materials.iter().map(|m|alpha_source(m,b,c)).collect::<Result<Vec<_>>>()?;
        let mut curves=BTreeMap::new();let mut applicable=BTreeSet::new();
        let mut moved_uv=BTreeMap::new();
        let mut opacity_tracks=BTreeMap::new();
        for row in channels.iter().filter(|row|row["property"]=="blend-opacity"){
            b.charge(32,c)?;b.reserve(128)?;
            let id=row["component"].as_str().ok_or("E_BINDING: actual animated opacity component")?;
            if !matches!(row["interpolation"].as_str(),Some("linear"|"smooth-c1")){
                return Err("E_TYPE: authored native blend uses linear or smooth explicit factor keys".into());
            }
            let keys=row["values"].as_array().filter(|v|v.len()==times.len())
                .ok_or("E_CLOCK: exact authored opacity keys cover the retained timeline")?;
            for key in keys{
                b.charge(12,c)?;
                let scalar=key.as_array().filter(|v|v.len()==1).ok_or("E_SHAPE: typed blend opacity key")?;
                if !(0. ..=1.).contains(&real(&scalar[0])?){return Err("E_RANGE: actual blend factor".into());}
            }
            if opacity_tracks.insert((id,size(&row["material"])?),keys.as_slice()).is_some(){
                return Err("E_BINDING: duplicate animated opacity authority".into());
            }
        }
        for row in channels.iter().filter(|row|row["property"]=="base-color-uv-offset"){
            b.charge(32,c)?;b.reserve(128)?;
            let id=row["component"].as_str().ok_or("E_BINDING: actual sampled UV component")?;
            if !matches!(row["interpolation"].as_str(),Some("linear"|"smooth-c1")){
                return Err("E_SCOPE: actual local alpha needs known interpolation of UV offsets".into());
            }
            let mut low=[f64::INFINITY;2];let mut high=[f64::NEG_INFINITY;2];
            let offsets=row["values"].as_array().filter(|v|v.len()==times.len()).ok_or("E_CLOCK: sampled native UV offset keys")?;
            for pair in offsets{
                b.charge(12,c)?;
                let pair=pair.as_array().filter(|v|v.len()==2).ok_or("E_SHAPE: actual signed UV offset")?;
                for k in 0..2{
                    let value=f64::from(real(&pair[k])? as f32);
                    if !value.is_finite(){return Err("E_RANGE: actual native UV offset".into());}
                    low[k]=low[k].min(value);high[k]=high[k].max(value);
                }
            }
            let extent=std::array::from_fn(|k|Range::interval(low[k],high[k]));
            if moved_uv.insert((id,size(&row["material"])?),(extent,offsets.as_slice())).is_some(){
                return Err("E_BINDING: conflicting actual native UV-offset authorship".into());
            }
        }
        b.reserve(bytes(times.len(),std::mem::size_of::<bool>())?)?;
        let mut changes=vec![false;times.len()];
        for row in channels.iter().filter(|row|row["property"]=="surface-visibility"){
            b.charge(48,c)?;b.reserve(256)?;
            let id=row["component"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual native visibility component")?;
            let material=size(&row["material"])?;
            let record=materials.get(material).ok_or("E_BINDING: actual owned MASK slot")?;
            let original_mode=record.get("gltf").filter(|v|v.is_object()).unwrap_or(record);
            if row["interpolation"]!="step"||original_mode["alphaMode"]!="MASK"{
                return Err("E_SCOPE: visibility event needs an actual independently rebound whole MASK step".into());
            }
            let values=row["values"].as_array().filter(|v|v.len()==times.len())
                .ok_or("E_CLOCK: native MASK steps cover the complete actual event clock")?;
            for (i,key) in values.iter().enumerate(){
                b.charge(12,c)?;
                let valid=key.as_array().is_some_and(|v|v.len()==1&&(v[0]==0.||v[0]==1.));
                if !valid{return Err("E_BINDING: exact binary material visibility key".into());}
                if i>0&&key!=&values[i-1]{changes[i]=true;}
            }
            if curves.insert((id,material),values.as_slice()).is_some(){
                return Err("E_BINDING: more than one actual native visibility law on a rendered material".into());
            }
        }
        let mut parts=BTreeMap::new();
        for part in components{
            b.charge(12,c)?;b.reserve(128)?;
            let id=part["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: exact actual renderer component domain")?;
            if parts.insert(id,part).is_some(){return Err("E_BINDING: duplicate native material visibility component identity".into());}
        }
        let triangles=geometry["triangles"].as_array().ok_or("E_BINDING: actual collision face universe for visibility masks")?;
        b.reserve(bytes(triangles.len(),std::mem::size_of::<Option<&[Value]>>())?)?;
        let mut tracks=Vec::new();tracks.try_reserve_exact(triangles.len())?;
        b.reserve(bytes(triangles.len(),std::mem::size_of::<AlphaSupport>())?)?;
        let mut alpha=Vec::new();alpha.try_reserve_exact(triangles.len())?;
        b.reserve(bytes(triangles.len(),8)?)?;
        let mut double_sided=Vec::new();double_sided.try_reserve_exact(triangles.len())?;
        b.reserve(bytes(triangles.len(),std::mem::size_of::<FaceAlphaSource<'_>>())?)?;
        let mut sources=Vec::new();sources.try_reserve_exact(triangles.len())?;
        for triangle in triangles{
            b.charge(24,c)?;
            let source=&triangle["source"];
            let name=source["component"].as_str().ok_or("E_BINDING: actual rendered collision face owner")?;
            let owner=parts.get(name).ok_or("E_BINDING: collision visibility face missing from native rendering surface")?;
            let face=size(&source["triangle"])?;
            let count=size(&owner["faceCount"])?;
            if face>=count{return Err("E_BINDING: collision visibility face outside actual rendering surface".into());}
            let material=if owner["faceMaterials"].is_null(){&owner["material"]}else{
                &owner["faceMaterials"].as_array().filter(|v|v.len()==count).ok_or("E_BINDING: complete actual face material assignment")?[face]
            };
            let inline=owner["faceMaterials"].is_null()&&material.is_object();
            let target=if inline{None}else{optional_material(material)?};
            let bound=if let Some(slot)=target{
                *alpha_sources.get(slot).ok_or("E_BINDING: actual alpha material slot")?
            }else if inline{alpha_source(material,b,c)?}else{BoundAlpha::Solid};
            let opacity=target.and_then(|slot|opacity_tracks.get(&(name,slot)).copied());
            let actual=if inline{Some(material)}else{target.and_then(|slot|materials.get(slot))};
            double_sided.push(actual.is_some_and(|row|
                row.get("gltf").filter(|v|v.is_object()).unwrap_or(row)["doubleSided"]==true));
            let track=target.and_then(|slot|moved_uv.get(&(name,slot)).copied());
            let global=if opacity.is_some(){BoundAlpha::Unresolved}else{bound};
            alpha.push(face_alpha(owner,face,global,track.map(|(extent,_)|extent),b,c)?);
            sources.push(FaceAlphaSource{owner,ordinal:face,bound,offsets:track.map(|(_,keys)|keys),opacity});
            let curve=target.and_then(|slot|curves.get(&(name,slot)).map(|&keys|(slot,keys)));
            if let Some((slot,_))=curve{
                if applicable.insert((name,slot)){b.reserve(144)?;}
            }
            tracks.push(curve.map(|(_,keys)|keys));
        }
        if applicable.len()!=curves.len(){return Err("E_BINDING: a spatial mask curve has no actual admitted rendered face".into());}
        Ok(Some(Self{tracks,changes,alpha,double_sided,sources}))
    }
    fn alpha(&self,face:usize,key:usize)->AlphaSupport{
        if self.tracks.get(face).and_then(|v|*v).and_then(|keys|keys.get(key)).is_some_and(|v|v[0]==0.){
            return AlphaSupport::Hidden;
        }
        self.alpha.get(face).copied().unwrap_or(AlphaSupport::Unresolved)
    }
    fn alpha_at(&self,face:usize,key:usize,weights:[Range;3],b:&mut Budget,c:&AtomicBool)->Result<AlphaSupport>{
        let global=self.alpha(face,key);
        if global!=AlphaSupport::Unresolved{return Ok(global);}
        let source=self.sources.get(face).ok_or("E_BINDING: actual ray must identify a native source triangle")?;
        let offset=source.offset_on_cell(key,b,c)?;
        face_alpha_at(source.owner,source.ordinal,source.bound_on_cell(key,b,c)?,offset,Some(weights),b,c)
    }
    fn hidden(&self,face:usize,key:usize)->bool{self.alpha(face,key)==AlphaSupport::Hidden}
}
fn optional_material(value:&Value)->Result<Option<usize>>{if value.is_null(){Ok(None)}else{Ok(Some(size(value)?))}}
#[derive(Clone,Copy,PartialEq,Eq)]
enum ResultCell{Clear,Unknown,Obstructed}
fn ray_contact(eye:Point,p:Point,tri:[Point;3],near:f64)->(ResultCell,Option<[Range;3]>){
    if eye.iter().chain(&p).chain(tri.iter().flatten()).any(|v|!v.defined){return (ResultCell::Unknown,None);}
    for i in 0..3{
        let min=tri.iter().map(|v|v[i].low).fold(f64::INFINITY,f64::min);
        let max=tri.iter().map(|v|v[i].high).fold(f64::NEG_INFINITY,f64::max);
        if eye[i].low.min(p[i].low)>max||eye[i].high.max(p[i].high)<min{return (ResultCell::Clear,None);}
    }
    let [a,z,q]=tri;
    let e1=sub(z,a);let e2=sub(q,a);
    let toward=sub(p,eye);let from=sub(eye,a);
    let normal=cross(e1,e2);
    let front=dot(normal,from);let back=dot(normal,sub(p,a));
    if front.defined&&back.defined&&(front.low>0.&&back.low>0.||front.high<0.&&back.high<0.){
        return (ResultCell::Clear,None);
    }
    let axis=cross(toward,e2);let determinant=dot(e1,axis);
    if !determinant.defined||determinant.low<=0.&&determinant.high>=0.{return (ResultCell::Unknown,None);}
    let v=cross(from,e1);
    let t=dot(e2,v).div(determinant);let u=dot(from,axis).div(determinant);let r=dot(toward,v).div(determinant);
    let w=Range::exact(1.).sub(u).sub(r);
    if [t,u,r,w].iter().any(|v|!v.defined){return (ResultCell::Unknown,None);}
    if t.high<0.||t.low>1.||[u,r,w].iter().any(|v|v.high<0.){return (ResultCell::Clear,None);}
    // Camera-space ray origins have depth zero. Occlusion must lie on
    // the actual clipped production frustum, not between eye and near plane.
    let hit_depth=t.mul(p[2]);
    if hit_depth.defined&&hit_depth.high<near{return (ResultCell::Clear,None);}
    if hit_depth.defined&&hit_depth.low>near&&t.low>0.&&t.high<1.&&[u,r,w].iter().all(|v|v.low>0.){
        return (ResultCell::Obstructed,Some([w,u,r]));
    }
    (ResultCell::Unknown,None)
}

fn cell(scope:&Scope<'_>,vertices:&[Value],path:&Path<'_>,time:f64,u:Range,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<ResultCell>{
    cell_with_masks(scope,vertices,path,time,u,program,None,None,b,c)
}
fn cell_with_masks(scope:&Scope<'_>,vertices:&[Value],path:&Path<'_>,time:f64,u:Range,program:&Value,masks:Option<(&MaskTimeline<'_>,usize)>,
    step_view:Option<CameraStep>,b:&mut Budget,c:&AtomicBool)->Result<ResultCell>{
    let live=b.live_bytes;
    let result=(||->Result<ResultCell>{
        let coordinates=|i|path.value(i,u,false);let velocity=|i|path.value(i,u,true);
        let state=State{coordinate:&coordinates,velocity:&velocity,time:Some(Range::exact(time).add(u.mul(Range::exact(path.dt))))};
        b.reserve(bytes(vertices.len(),std::mem::size_of::<Point>())?)?;
        let mut world=Vec::new();world.try_reserve_exact(vertices.len())?;
        for vertex in vertices{
            b.charge(6,c)?;
            let row=vertex["position"].as_array().filter(|v|v.len()==3).ok_or("E_BINDING: actual occluding position expression")?;
            world.push([evaluate(&row[0],&state,program,b,c)?,evaluate(&row[1],&state,program,b,c)?,evaluate(&row[2],&state,program,b,c)?]);
        }
        let [a,z,q]=scope.triangles[scope.target].map(|i|world[i]);
        let weights=scope.chosen.weights;
        let p=std::array::from_fn(|i|a[i].mul(weights[0]).add(z[i].mul(weights[1])).add(q[i].mul(weights[2])));
        let eye=if let Some(value)=step_view{exact(value.eye.map(f64::from))}
            else if let Some(track)=&scope.dolly{
                let clock=state.time.ok_or("E_CLOCK: continuous actual camera/geometry time binding")?;
                track.linear_eye_range(clock,b,c)?
            }else{exact(scope.camera.eye)};
        if eye.iter().any(|axis|!axis.defined){return Ok(ResultCell::Unknown);}
        let [right,up,forward]=if let Some(axes)=step_view.and_then(|v|v.axes){
            axes.map(exact)
        }else if let Some(track)=scope.dolly.as_ref().filter(|v|v.has_orientation()&&v.interpolation==Interpolation::Linear){
            let clock=state.time.ok_or("E_CLOCK: rotating optical axes need the actual scene clock")?;
            let Some(axes)=track.linear_basis_range(clock,b,c)?else{return Ok(ResultCell::Unknown);};
            axes
        }else{[scope.camera.right,scope.camera.up,scope.camera.forward].map(exact)};
        let project=|point|{let v=sub(point,eye);[dot(v,right),dot(v,up),dot(v,forward)]};
        let projected=project(p);
        let depth=projected[2];
        let orthographic=scope.camera.orthographic;
        // The inverse of the actual raster XY projection has this
        // direction, even when its quantized basis is not exactly orthogonal.
        let parallel_to_viewer=cross(right,up);
        let towards_viewer=|point|if orthographic{parallel_to_viewer}else{sub(eye,point)};
        let axis=dot(cross(sub(z,a),sub(q,a)),towards_viewer(a));
        if !depth.defined||depth.low<=scope.camera.near||depth.high>=scope.camera.far||!axis.defined||axis.low<=0.{
            return Ok(ResultCell::Unknown);
        }
        let scale=if let Some(value)=step_view.and_then(|v|v.scale){Range::exact(value)}
            else if let Some(track)=scope.dolly.as_ref().filter(|v|v.has_lens()){
                let clock=state.time.ok_or("E_CLOCK: moving perspective needs the actual scene clock")?;
                let Some(scale)=track.linear_optical_scale(clock,scope.camera.height as u32,b,c)?else{return Ok(ResultCell::Unknown);};
                scale
            }else{Range::exact(scope.camera.scale)};
        let divisor=if orthographic{Range::exact(1.)}else{depth};
        let x=Range::exact(scope.camera.width*0.5).add(scale.mul(projected[0]).div(divisor));
        let y=Range::exact(scope.camera.height*0.5).sub(scale.mul(projected[1]).div(divisor));
        let ray_start=if orthographic{[projected[0],projected[1],ZERO]}else{[ZERO;3]};
        if !x.defined||!y.defined||x.low<=scope.margin||x.high>=scope.camera.width-scope.margin
            ||y.low<=scope.margin||y.high>=scope.camera.height-scope.margin{return Ok(ResultCell::Unknown);}
        // A ray blocker cannot certify an authored material-point
        // occlusion if the target point was itself masked away or if
        // target transparency would make its existence ambiguous.
        if let Some((m,key))=masks{
            if m.alpha_at(scope.target,key,scope.chosen.weights,b,c)?!=AlphaSupport::Solid{
                return Ok(ResultCell::Unknown);
            }
        }
        let mut complete=true;
        for (i,triangle) in scope.triangles.iter().enumerate(){
            let alpha=masks.map_or(AlphaSupport::Solid,|(m,key)|m.alpha(i,key));
            if i==scope.target||alpha==AlphaSupport::Hidden{continue;}
            b.charge(384,c)?;
            let corner=triangle.map(|v|world[v]);
            let front=dot(cross(sub(corner[1],corner[0]),sub(corner[2],corner[0])),towards_viewer(corner[0]));
            let corner_camera=corner.map(project);
            if corner_camera.iter().all(|p|p[2].defined&&p[2].high<scope.camera.near){continue;}
            let two_sided=masks.is_some_and(|(m,_)|m.double_sided.get(i).copied()==Some(true));
            // An unambiguously backfacing single-sided surface does not
            // obscure the actual native production viewport.
            if masks.is_some()&&!two_sided&&front.defined&&front.high<0.{continue;}
            let (hit,weights)=ray_contact(ray_start,projected,corner_camera,scope.camera.near);
            match hit{
                ResultCell::Clear=>(),ResultCell::Unknown=>complete=false,
                ResultCell::Obstructed=>{
                    let sampled=if let (Some((m,key)),Some(weights))=(masks,weights){
                        m.alpha_at(i,key,weights,b,c)?
                    }else{alpha};
                    if sampled==AlphaSupport::Solid&&(two_sided||masks.is_none()||front.defined&&front.low>0.){
                        return Ok(ResultCell::Obstructed);
                    }
                    if sampled!=AlphaSupport::Hidden{complete=false;}
                }
            }
        }
        Ok(if complete{ResultCell::Clear}else{ResultCell::Unknown})
    })();
    b.live_bytes=live;result
}
pub(super) fn observe(scope:&Scope<'_>,geometry:&Value,times:&[Value],states:&[Value],start:usize,end:usize,cubic:bool,program:&Value,
    depth:u32,min:f64,maximum:usize,masks:Option<&MaskTimeline<'_>>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    observe_state(scope,geometry,times,states,start,end,cubic,program,depth,min,maximum,masks,false,b,c)
}
pub(super) fn observe_state(scope:&Scope<'_>,geometry:&Value,times:&[Value],states:&[Value],start:usize,end:usize,cubic:bool,program:&Value,
    depth:u32,min:f64,maximum:usize,masks:Option<&MaskTimeline<'_>>,occluded:bool,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let expected=if occluded{ResultCell::Obstructed}else{ResultCell::Clear};
    let baseline=b.live_bytes;
    let result=(||->Result<_>{
        let vertices=geometry["vertices"].as_array().ok_or("E_BINDING: complete raw visibility domain")?;
        b.reserve(bytes(end.saturating_sub(start),1024)?.checked_add(bytes(depth as usize+2,64)?).ok_or("E_LIMIT: actual visibility output history")?)?;
        let mut intervals=Vec::new();let mut complete=true;
        if let Some(track)=&scope.dolly{
            track.validate_extent(times.first().ok_or("E_CLOCK: visibility start")?,times.last().ok_or("E_CLOCK: visibility end")?)?;
            track.check_step_knots(times,b,c)?;
        }
        for step in start..end{
            let target_hidden=masks.is_some_and(|m|m.hidden(scope.target,step)||m.hidden(scope.target,step+1));
            if target_hidden{
                b.charge(24,c)?;b.reserve(1024)?;complete=false;
                intervals.push(json!({"solverInterval":step,"complete":false,"actualMaterialVisibilityGateClosed":true,
                    "geometricPathEvaluated":false,"visitedSubcells":0}));
                continue;
            }
            let numeric=b.live_bytes;
            let load=|value:&Value,key:&str,b:&mut Budget|->Result<Vec<f64>>{
                let values=value[key].as_array().ok_or("E_BINDING: actual retained visibility coordinates")?;
                b.reserve(bytes(values.len(),8)?)?;
                let mut out=Vec::new();out.try_reserve_exact(values.len())?;
                for v in values{b.charge(4,c)?;out.push(real(v)?);}Ok(out)
            };
            let (time,dt)=clock_projection(&times[step],&times[step+1])?;
            let (left_view,right_view)=if let Some(track)=scope.dolly.as_ref().filter(|v|v.interpolation==Interpolation::Step){
                let sampled=|clock:&Value|->Result<CameraStep>{
                    let source=exact_time(clock)?;
                    let basis=track.sample_basis(0.,Some(source))?.map(production_rotating_axes);
                    let scale=track.sample_lens(0.,Some(source))?.map(|fov|crate::scene_camera_dolly::lens_scale(scope.camera.height as u32,fov))
                        .transpose()?.map(f64::from);
                    Ok(CameraStep{eye:track.step_eye(source),axes:basis,scale})
                };
                (Some(sampled(&times[step])?),Some(sampled(&times[step+1])?))
            }else{(None,None)};
            let (a,z,av,zv)=(load(&states[step],"coordinates",b)?,load(&states[step+1],"coordinates",b)?,
                load(&states[step],super::outgoing_key(&states[step]),b)?,load(&states[step+1],"velocity",b)?);
            if a.len()!=z.len()||a.len()!=av.len()||a.len()!=zv.len(){return Err("E_BINDING: actual visibility phase space".into());}
            let path=Path{previous:&a,current:&z,previous_velocity:&av,current_velocity:&zv,dt,cubic};
            let mut work=Vec::new();work.try_reserve_exact(depth as usize+2)?;work.push((0.,1.,0u32));
            let (mut verified,mut obstruction,mut count,mut cursor)=(true,false,0usize,0.);
            while let Some((a,z,level))=work.pop(){
                b.charge(12,c)?;
                let proof=if count<maximum{count+=1;cell_with_masks(scope,vertices,&path,time,Range::interval(a,z),program,masks.map(|m|(m,step)),left_view,b,c)?}
                    else{ResultCell::Unknown};
                if proof==ResultCell::Unknown&&count<maximum&&level<depth&&z-a>min{
                    let mid=a+(z-a)*0.5;
                    if mid>a&&mid<z{work.push((mid,z,level+1));work.push((a,mid,level+1));continue;}
                }
                if a!=cursor||z<=a{return Err("E_INVARIANT: incomplete spatial geometric-visibility interval coverage".into());}
                cursor=z;verified&=proof==expected;obstruction|=proof==ResultCell::Obstructed;
            }
            if cursor!=1.{return Err("E_INVARIANT: geometric visibility did not cover an actual solver interval".into());}
            let changed=masks.is_some_and(|m|m.changes[step+1]);
            let camera_changed=left_view!=right_view;
            let true_end_checked=if changed||camera_changed{
                // Sample both independent authored STEP authorities at
                // the same exact right endpoint, not their left limits.
                if count<maximum{
                    count+=1;
                    let proof=cell_with_masks(scope,vertices,&path,time,Range::exact(1.),program,masks.map(|m|(m,step+1)),right_view,b,c)?;
                    verified&=proof==expected;obstruction|=proof==ResultCell::Obstructed;true
                }else{verified=false;false}
            }else{false};
            drop((a,z,av,zv,work));b.live_bytes=numeric;
            b.reserve(1024)?;complete&=verified;
            intervals.push(json!({"solverInterval":step,"complete":verified,"observedGeometricSegmentObstruction":obstruction,
                "actualMaterialVisibilityGateClosed":false,"rightEndpointMaterialStateChanged":changed,
                "rightEndpointMaterialStateChecked":changed&&true_end_checked,"rightEndpointCameraStateChanged":camera_changed,
                "rightEndpointCameraStateChecked":camera_changed&&true_end_checked,"visitedSubcells":count}));
        }
        Ok(json!({"complete":complete,"independentTriangleUniverse":scope.triangles.len(),"intervals":intervals,
            "signedViewScope":scope.identity(),"expectedState":if occluded{"opaque-foreground-occlusion"}else{"visible"},"wholeFaceMaskTransitionsBound":masks.is_some_and(|m|m.tracks.iter().any(Option::is_some)),
            "wholeTextureAlphaRangeBound":masks.is_some(),
            "fixedBasisDollyIntervalsBound":scope.dolly.as_ref().is_some_and(|track|!track.has_orientation()),
            "rotatingCameraBasisIntervalsBound":scope.dolly.as_ref().is_some_and(Dolly::has_orientation),
            "animatedPerspectiveIntervalsBound":scope.dolly.as_ref().is_some_and(Dolly::has_lens),
            "rasterPixelVisibilityProved":false}))
    })();
    b.live_bytes=baseline;
    if let Ok(value)=&result{let e=super::super::held(value,b,c)?;b.reserve(e)?;}
    result
}

#[cfg(test)]
mod tests{
    use super::*;
    use super::super::Axis;
    #[test]
    fn orthographic_parallel_columns_and_near_clipping_bind_actual_visibility(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let point=|position|json!({"position":position});
        let mut vertices=[
            point([0.75,-0.25,0.]),point([1.25,-0.25,0.]),point([1.,0.5,0.]),
            point([0.75,-0.25,1.]),point([1.25,-0.25,1.]),point([1.,0.5,1.])];
        let geometry=json!({"vertices":vertices,"triangles":[
            {"source":{"component":"subject","triangle":0},"vertices":[0,1,2]},
            {"source":{"component":"obstruction","triangle":0},"vertices":[3,4,5]}]});
        let a=Anchor{axes:[[Axis::Static(ZERO);3];3],weights:[Range::exact(1.).div(Range::exact(3.));3]};
        let request=json!({"actor":{"component":"subject","triangle":0}});
        let rule=json!({"schema":"asterion.native-spatial-event-visibility/1","subject":"actor","phases":["hold"],
            "minimumScreenMarginPixels":1.,"maximumTriangles":2});
        let mut view=json!({"camera":{"projection":"orthographic","position":[0.,0.,2.],"target":[0.,0.,0.],
            "up":[0.,1.,0.],"height":4.,"near":0.1,"far":10.}});
        let extent=json!([128,128]);
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[0.],current_velocity:&[0.],dt:1.,cubic:false};
        let program=json!({"maximumExpressionNodes":64,"maximumExpressionDepth":16});
        let orthographic=Scope::read(&rule,&request,&a,&a,&a,&geometry,&view,&extent,&mut b,&c).unwrap();
        assert_eq!(orthographic.identity()["projection"],"orthographic");
        let u=Range::interval(0.,1.);
        assert!(cell(&orthographic,&vertices,&path,0.,u,&program,&mut b,&c).unwrap()==ResultCell::Obstructed);
        view["camera"]["projection"]=json!("perspective");
        view["camera"]["verticalFovDegrees"]=json!(90.);
        let perspective=Scope::read(&rule,&request,&a,&a,&a,&geometry,&view,&extent,&mut b,&c).unwrap();
        assert!(cell(&perspective,&vertices,&path,0.,u,&program,&mut b,&c).unwrap()==ResultCell::Clear);
        vertices[3]=point([-2.,-2.,1.99]);vertices[4]=point([2.,-2.,1.99]);vertices[5]=point([0.,2.,1.99]);
        assert!(cell(&orthographic,&vertices,&path,0.,u,&program,&mut b,&c).unwrap()==ResultCell::Clear);
        assert!(cell(&perspective,&vertices,&path,0.,u,&program,&mut b,&c).unwrap()==ResultCell::Clear);
    }
    #[test]
    fn actual_event_visibility_covers_all_geometry_and_rejects_an_obstructing_face(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let point=|position|json!({"position":position});
        let mut vertices=[
            point([-1.,-1.,0.]),point([1.,-1.,0.]),point([0.,1.,0.]),
            point([10.,-1.,1.]),point([12.,-1.,1.]),point([11.,1.,1.])];
        let geometry=|vertices:&[Value]|json!({"vertices":vertices,"triangles":[
            {"source":{"component":"subject","triangle":0},"vertices":[0,1,2]},
            {"source":{"component":"obstruction","triangle":0},"vertices":[3,4,5]}]});
        let a=Anchor{axes:[[Axis::Static(ZERO);3];3],weights:[Range::exact(1.).div(Range::exact(3.));3]};
        let request=json!({"actor":{"component":"subject","triangle":0}});
        let rule=json!({"schema":"asterion.native-spatial-event-visibility/1","subject":"actor","phases":["hold"],
            "minimumScreenMarginPixels":1.,"maximumTriangles":2});
        let view=json!({"camera":{"projection":"perspective","position":[0.,0.,2.],"target":[0.,0.,0.],
            "up":[0.,1.,0.],"verticalFovDegrees":60.,"near":0.1,"far":10.}});
        let extent=json!([128,128]);
        let path=Path{previous:&[0.],previous_velocity:&[0.],current:&[0.],current_velocity:&[0.],dt:1.,cubic:false};
        let program=json!({"maximumExpressionNodes":64,"maximumExpressionDepth":16});
        let first=geometry(&vertices);
        let scope=Scope::read(&rule,&request,&a,&a,&a,&first,&view,&extent,&mut b,&c).unwrap();
        assert!(scope.applies("hold")&&!scope.applies("rest"));
        assert!(cell(&scope,&vertices,&path,0.,Range::interval(0.,1.),&program,&mut b,&c).unwrap()==ResultCell::Clear);
        vertices[3]=point([-1.,-1.,1.]);vertices[4]=point([1.,-1.,1.]);vertices[5]=point([0.,1.,1.]);
        assert!(cell(&scope,&vertices,&path,0.,Range::interval(0.,1.),&program,&mut b,&c).unwrap()==ResultCell::Obstructed);
        let second=geometry(&vertices);
        let appearance=json!({"materials":[{"alphaMode":"MASK"},{"alphaMode":"MASK"}],
            "components":[{"id":"subject","faceCount":1,"material":0},{"id":"obstruction","faceCount":1,"material":1}]});
        let key=|i:usize|json!({"numerator":i,"denominator":1});let times=vec![key(0),key(1)];
        let states=[json!({"coordinates":[0.],"velocity":[0.]}),json!({"coordinates":[0.],"velocity":[0.]})];
        let no_timeline=Value::Null;
        let mut materials=appearance.clone();
        materials["materials"][0]=json!({"alphaMode":"OPAQUE"});
        materials["materials"][1]=json!({"alphaMode":"OPAQUE"});
        let bound=MaskTimeline::read(&no_timeline,&materials,&second,&times,true,&mut b,&c).unwrap().unwrap();
        let hidden=observe_state(&scope,&second,&times,&states,0,1,false,&program,3,0.001,16,Some(&bound),true,&mut b,&c).unwrap();
        assert_eq!(hidden["complete"],true);
        assert_eq!(hidden["expectedState"],"opaque-foreground-occlusion");
        // BLEND alone defaults to unit alpha and can still be opaque.
        // This negative witness must actually carry non-unit alpha.
        materials["materials"][1]=json!({"alphaMode":"BLEND","base_color":[1.,1.,1.,0.5]});
        let bound=MaskTimeline::read(&no_timeline,&materials,&second,&times,true,&mut b,&c).unwrap().unwrap();
        let unproved=observe_state(&scope,&second,&times,&states,0,1,false,&program,3,0.001,16,Some(&bound),true,&mut b,&c).unwrap();
        assert_eq!(unproved["complete"],false);
        let mut timeline=json!({"materialChannels":{"schema":"asterion.native-material-timeline/1","times":times,
            "channels":[{"component":"obstruction","material":1,"property":"surface-visibility","interpolation":"step","values":[[0.],[0.]]}]}});
        let masks=MaskTimeline::read(&timeline,&appearance,&second,&times,false,&mut b,&c).unwrap().unwrap();
        let cleared=observe(&scope,&second,&times,&states,0,1,false,&program,3,0.001,16,Some(&masks),&mut b,&c).unwrap();
        assert_eq!(cleared["complete"],true);
        assert_eq!(cleared["wholeFaceMaskTransitionsBound"],true);
        timeline["materialChannels"]["channels"][0]["values"][1]=json!([1.]);
        let masks=MaskTimeline::read(&timeline,&appearance,&second,&times,false,&mut b,&c).unwrap().unwrap();
        let endpoint=observe(&scope,&second,&times,&states,0,1,false,&program,3,0.001,16,Some(&masks),&mut b,&c).unwrap();
        assert_eq!(endpoint["complete"],false);
        assert_eq!(endpoint["intervals"][0]["rightEndpointMaterialStateChecked"],true);
        timeline["materialChannels"]["channels"][0]=json!({"component":"subject","material":0,"property":"surface-visibility",
            "interpolation":"step","values":[[1.],[0.]]});
        let masks=MaskTimeline::read(&timeline,&appearance,&second,&times,false,&mut b,&c).unwrap().unwrap();
        let concealed=observe(&scope,&second,&times,&states,0,1,false,&program,3,0.001,16,Some(&masks),&mut b,&c).unwrap();
        assert_eq!(concealed["complete"],false);
        assert_eq!(concealed["intervals"][0]["actualMaterialVisibilityGateClosed"],true);
        let mut moving=view.clone();
        moving["cameraDolly"]=json!({"schema":"asterion.native-fixed-basis-camera-dolly/1",
            "times":[key(0),key(1)],"positions":[[0.,0.,2.],[0.25,0.,2.]],"interpolation":"linear"});
        let tracking=Scope::read(&rule,&request,&a,&a,&a,&first,&moving,&extent,&mut b,&c).unwrap();
        let travel=observe(&tracking,&first,&times,&states,0,1,false,&program,3,0.001,16,None,&mut b,&c).unwrap();
        assert_eq!(travel["complete"],true);
        assert_eq!(travel["fixedBasisDollyIntervalsBound"],true);
        moving["cameraDolly"]["interpolation"]=json!("step");
        moving["cameraDolly"]["positions"][1]=json!([20.,0.,2.]);
        let cut=Scope::read(&rule,&request,&a,&a,&a,&first,&moving,&extent,&mut b,&c).unwrap();
        let endpoint=observe(&cut,&first,&times,&states,0,1,false,&program,3,0.001,16,None,&mut b,&c).unwrap();
        assert_eq!(endpoint["complete"],false);
        assert_eq!(endpoint["intervals"][0]["rightEndpointCameraStateChecked"],true);
        moving["cameraDolly"]["schema"]=json!("asterion.native-camera-transform-track/1");
        moving["cameraDolly"]["positions"][1]=json!([0.,0.,2.]);
        moving["cameraDolly"]["orientations"]=json!([[0.,0.,0.,1.],[0.,1.,0.,0.]]);
        let rotation=Scope::read(&rule,&request,&a,&a,&a,&first,&moving,&extent,&mut b,&c).unwrap();
        let endpoint=observe(&rotation,&first,&times,&states,0,1,false,&program,3,0.001,16,None,&mut b,&c).unwrap();
        assert_eq!(endpoint["complete"],false);
        assert_eq!(endpoint["intervals"][0]["rightEndpointCameraStateChecked"],true);
        moving["cameraDolly"]["interpolation"]=json!("linear");
        moving["cameraDolly"]["orientations"][1]=json!([0.,0.015624364,0.,0.999877932]);
        let continuous=Scope::read(&rule,&request,&a,&a,&a,&first,&moving,&extent,&mut b,&c).unwrap();
        let around=observe(&continuous,&first,&times,&states,0,1,false,&program,9,0.00001,256,None,&mut b,&c).unwrap();
        assert_eq!(around["complete"],true);
        assert_eq!(around["rotatingCameraBasisIntervalsBound"],true);
        moving["cameraDolly"]["orientations"][1]=json!([0.,1.,0.,0.]);
        let opposite=Scope::read(&rule,&request,&a,&a,&a,&first,&moving,&extent,&mut b,&c).unwrap();
        let not_visible=observe(&opposite,&first,&times,&states,0,1,false,&program,9,0.00001,256,None,&mut b,&c).unwrap();
        assert_eq!(not_visible["complete"],false);
        moving["cameraDolly"]=json!({"schema":"asterion.native-fixed-basis-camera-dolly/1",
            "times":[key(0),key(1)],"positions":[[0.,0.,2.],[0.,0.,2.]],"interpolation":"linear",
            "verticalFovDegrees":[60.,50.]});
        let zoom=Scope::read(&rule,&request,&a,&a,&a,&first,&moving,&extent,&mut b,&c).unwrap();
        let scoped=observe(&zoom,&first,&times,&states,0,1,false,&program,9,0.00001,256,None,&mut b,&c).unwrap();
        assert_eq!(scoped["complete"],true);
        assert_eq!(scoped["animatedPerspectiveIntervalsBound"],true);
        moving["cameraDolly"]["interpolation"]=json!("step");
        moving["cameraDolly"]["verticalFovDegrees"][1]=json!(6.);
        let cropped=Scope::read(&rule,&request,&a,&a,&a,&first,&moving,&extent,&mut b,&c).unwrap();
        let scoped=observe(&cropped,&first,&times,&states,0,1,false,&program,9,0.00001,256,None,&mut b,&c).unwrap();
        assert_eq!(scoped["complete"],false);
        assert_eq!(scoped["intervals"][0]["rightEndpointCameraStateChecked"],true);
        let mut isolated=view;isolated["isolation"]=json!([0]);
        assert!(Scope::read(&rule,&request,&a,&a,&a,&first,&isolated,&extent,&mut b,&c).is_err());
    }
    #[test]
    fn exact_actual_texture_or_vertex_alpha_cannot_fake_opaque_obstruction(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<21);
        let owner=json!({"faces":[[0,1,2]],"colors":[[1,1,1,1],[1,1,1,1],[1,1,1,1]]});
        let material=|octets:[u8;2]|json!({"alphaMode":"MASK","alphaCutoff":0.5,
            "baseTexture":{"shape":[1,2,4],"values":[255,255,255,octets[0],255,255,255,octets[1]]}});
        let ranges=[[0,0],[255,255],[0,255]];
        for (range,expected) in ranges.into_iter().zip([AlphaSupport::Hidden,AlphaSupport::Solid,AlphaSupport::Unresolved]){
            let original=material(range);
            let bound=alpha_source(&original,&mut b,&c).unwrap();
            assert_eq!(face_alpha(&owner,0,bound,None,&mut b,&c).unwrap(),expected);
        }
        let mut transparent=owner.clone();
        for i in 0..3{transparent["colors"][i][3]=json!(0.);}
        let original=material([255;2]);
        let bound=alpha_source(&original,&mut b,&c).unwrap();
        assert_eq!(face_alpha(&transparent,0,bound,None,&mut b,&c).unwrap(),AlphaSupport::Hidden);
    }

    #[test]
    fn admitted_clamp_footprint_can_resolve_mixed_texture_without_ignoring_uv_motion(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<21,1<<23);
        let values=(0..8).flat_map(|_|(0..32).flat_map(|x|[255u8,255,255,if x<16{0}else{255}])).collect::<Vec<_>>();
        let mat=json!({"alphaMode":"MASK","baseTexture":{"shape":[8,32,4],"values":values,
            "sampler":{"min":"linear","mag":"linear","wrapS":"clamp","wrapT":"clamp"}}});
        let part=json!({"faces":[[0,1,2],[3,4,5]],"uv":[[0.05,0.2],[0.125,0.3],[0.1,0.4],
            [0.8,0.2],[0.9,0.3],[0.85,0.4]]});
        let source=alpha_source(&mat,&mut b,&c).unwrap();
        assert_eq!(face_alpha(&part,0,source,None,&mut b,&c).unwrap(),AlphaSupport::Hidden);
        assert_eq!(face_alpha(&part,1,source,None,&mut b,&c).unwrap(),AlphaSupport::Solid);
        assert_eq!(face_alpha(&part,0,source,Some([Range::interval(0.,0.75),Range::exact(0.)]),&mut b,&c).unwrap(),AlphaSupport::Unresolved);
    }

}

#[cfg(test)]
mod actual_ray_mask_fixtures{
    use super::*;
    #[test]
    fn static_blend_proves_only_unit_and_zero_actual_alpha_contributors()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        for (opacity,outcome) in [(0.,AlphaSupport::Hidden),(0.5,AlphaSupport::Unresolved),(1.,AlphaSupport::Solid)]{
            let material=json!({"alphaMode":"BLEND","base_color":[1.,1.,1.,opacity]});
            assert_eq!(face_alpha(&Value::Null,0,alpha_source(&material,&mut b,&c)?,None,&mut b,&c)?,outcome);
        }
        let material=json!({"alphaMode":"BLEND","base_color":[1.,1.,1.,1.],"nativeRayTransmission":{"opaqueFlat":false}});
        assert_eq!(face_alpha(&Value::Null,0,alpha_source(&material,&mut b,&c)?,None,&mut b,&c)?,AlphaSupport::Unresolved);
        Ok(())
    }

    #[test]
    fn inline_render_materials_are_not_mistaken_for_default_opaque_geometry()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let source=json!({"materials":[],"components":[{"id":"cloth","faceCount":1,
            "material":{"alphaMode":"BLEND","base_color":[1.,1.,1.,0.5],"doubleSided":true}}]});
        let geometry=json!({"triangles":[{"source":{"component":"cloth","triangle":0}}]});
        let actual=MaskTimeline::read(&Value::Null,&source,&geometry,&[],false,&mut b,&c)?.unwrap();
        assert_eq!(actual.alpha(0,0),AlphaSupport::Unresolved);
        assert!(actual.double_sided[0]);
        Ok(())
    }
    #[test]
    fn actual_blend_keys_bind_only_exact_opaque_or_invisible_plateaux()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let keys=json!([[1.],[1.],[0.],[0.]]);
        let material=json!({"alphaMode":"BLEND","base_color":[1.,1.,1.,0.5]});
        let face=FaceAlphaSource{owner:&Value::Null,ordinal:0,bound:alpha_source(&material,&mut b,&c)?,offsets:None,
            opacity:Some(keys.as_array().unwrap())};
        for (i,wanted) in [(0,AlphaSupport::Solid),(1,AlphaSupport::Unresolved),(2,AlphaSupport::Hidden)]{
            let bound=face.bound_on_cell(i,&mut b,&c)?;
            assert_eq!(face_alpha(&Value::Null,0,bound,None,&mut b,&c)?,wanted);
        }
        Ok(())
    }
    #[test]
    fn texture_scroll_is_bounded_by_its_actual_two_retained_keys()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let keyframes=json!([[0.,0.],[0.0625,0.125],[5.,7.]]);
        let face=FaceAlphaSource{owner:&Value::Null,ordinal:0,bound:BoundAlpha::Solid,
            offsets:Some(keyframes.as_array().unwrap()),opacity:None};
        let first=face.offset_on_cell(0,&mut b,&c)?.unwrap();
        assert!(first[0].low<=0.&&first[0].high>=0.0625&&first[0].high<0.063);
        let terminal=face.offset_on_cell(2,&mut b,&c)?.unwrap();
        assert!(terminal[1].low<7.&&terminal[1].high>7.&&terminal[1].low>6.999);
        Ok(())
    }
    #[test]
    fn actual_ray_can_prove_distinct_solid_and_clear_charts_on_one_masked_face()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let width=32;
        let values=(0..width).flat_map(|x|[0,0,0,if x<16{0}else{255}]).collect::<Vec<_>>();
        let source=json!({"alphaMode":"MASK","alphaCutoff":0.5,"base_color":[1.,1.,1.,1.],
            "baseTexture":{"shape":[1,width,4],"values":values,
                "sampler":{"min":"linear","wrapS":"clamp","wrapT":"clamp"}}});
        let owner=json!({"faces":[[0,1,2]],"uv":[[0.,0.],[1.,0.],[0.,0.]]});
        let alpha=alpha_source(&source,&mut b,&cancel)?;
        assert_eq!(face_alpha(&owner,0,alpha,None,&mut b,&cancel)?,AlphaSupport::Unresolved);
        let tri=[[-1.,-1.,1.],[1.,-1.,1.],[-1.,1.,1.]].map(exact);
        let (hit,weights)=ray_contact([ZERO;3],exact([1.6,-1.7,2.]),tri,0.1);
        assert!(hit==ResultCell::Obstructed);
        assert_eq!(face_alpha_at(&owner,0,alpha,None,weights,&mut b,&cancel)?,AlphaSupport::Solid);
        let (hit,weights)=ray_contact([ZERO;3],exact([-1.8,-1.8,2.]),tri,0.1);
        assert!(hit==ResultCell::Obstructed);
        assert_eq!(face_alpha_at(&owner,0,alpha,None,weights,&mut b,&cancel)?,AlphaSupport::Hidden);
        let (_,weights)=ray_contact([ZERO;3],exact([0.,-1.6,2.]),tri,0.1);
        assert_eq!(face_alpha_at(&owner,0,alpha,None,weights,&mut b,&cancel)?,AlphaSupport::Unresolved);
        Ok(())
    }
}
