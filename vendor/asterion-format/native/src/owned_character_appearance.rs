//! Candidate face diffuse reconstruction from signed, depth-registered captures.
//! Each calibrated pixel centre is independently traced against the emitted hull;
//! neither its nearest image-space projection nor a caller-supplied face is evidence.
use super::{count,positive,tuple,values,Matrix,Point,View};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
#[path="owned_character_semantic_regions.rs"]mod semantic_regions;
use semantic_regions::{Collector,Locator,Observation,PixelVotes};
#[path="owned_character_texture.rs"]mod texture;
#[path="owned_character_reflectance.rs"]mod reflectance;
#[path="owned_character_depth_observation.rs"]mod depth_observation;
#[path="owned_character_hidden_texture.rs"]mod hidden_texture;
#[path="owned_character_equipment_membership.rs"]mod equipment_membership;

pub(super) fn semantic_surface_studies(request:&Value,field:&Value,diffuse:&Value,vertices:&[Point],triangles:&[[usize;3]],
    frame:&str,component:&str,limit:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    semantic_regions::surface_studies(request,field,diffuse,vertices,triangles,frame,component,limit,b,c)
}

pub(super) fn export_editable_reconstruction(request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    equipment_membership::export_editable_reconstruction(request,policy,b,c)
}

pub(super) fn edit_hidden_completion(request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    equipment_membership::edit_hidden_completion(request,policy,b,c)
}

pub(super) fn attach_hidden_completion(completed:&Value,request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    equipment_membership::attach_hidden_completion(completed,request,policy,b,c)
}

pub(super) fn fit_creator_metric_appearance(candidate:&Value,request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    equipment_membership::fit_creator_metric_appearance(candidate,request,policy,b,c)
}
pub(super) fn combine_metric_body(rig:&Value,appearance:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    equipment_membership::combine_metric_body(rig,appearance,b,c)
}

pub(super) fn bind_metric_rig(candidate:&Value,request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    equipment_membership::bind_metric_body(candidate,request,policy,b,c)
}

pub(super) fn acquire_element_skin(element:&Value,body:&Value,records:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    equipment_membership::acquire_element_skin(element,body,records,policy,b,c)
}

pub(super) fn extract_creator_equipment(bare:&Value,equipped:&Value,request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    equipment_membership::extract_creator_equipment(bare,equipped,request,policy,b,c)
}

pub(super) fn separate_body_equipment(request:&Value,policy:&Value,raw:&[Value],vertices:&[Point],triangles:&[[usize;3]],texture:&Value,near:f64,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    equipment_membership::separate(request,policy,raw,vertices,triangles,texture,near,b,c)
}

pub(super) fn transfer_hidden_texture(request:&Value,policy:&Value,occlusion:&Value,occlusion_policy:&Value,
    vertices:&[Point],triangles:&[[usize;3]],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    hidden_texture::transfer(request,policy,occlusion,occlusion_policy,vertices,triangles,b,c)
}

pub(super) fn verify_registered_depth(views:&[View<'_>],vertices:&[Point],triangles:&[[usize;3]],near:f64,policy:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    depth_observation::verify(views,vertices,triangles,near,policy,b,c)
}


#[derive(Clone,Copy)]
struct Interval{lo:f64,hi:f64}
impl Interval{
    fn exact(v:f64)->Self{Self{lo:v,hi:v}}
    fn enclosing(lo:f64,hi:f64)->Self{
        if !lo.is_finite()||!hi.is_finite(){return Self{lo:f64::NEG_INFINITY,hi:f64::INFINITY};}
        let adjacent=|v:f64,up:bool| if v==0.{if up{f64::from_bits(1)}else{-f64::from_bits(1)}}
            else if (v>0.)==up{f64::from_bits(v.to_bits()+1)}else{f64::from_bits(v.to_bits()-1)};
        Self{lo:adjacent(lo,false),hi:adjacent(hi,true)}
    }
    fn finite(self)->bool{self.lo.is_finite()&&self.hi.is_finite()&&self.lo<=self.hi}
    fn add(self,z:Self)->Self{Self::enclosing(self.lo+z.lo,self.hi+z.hi)}
    fn sub(self,z:Self)->Self{Self::enclosing(self.lo-z.hi,self.hi-z.lo)}
    fn mul(self,z:Self)->Self{
        if !self.finite()||!z.finite(){return Self{lo:f64::NEG_INFINITY,hi:f64::INFINITY};}
        let p=[self.lo*z.lo,self.lo*z.hi,self.hi*z.lo,self.hi*z.hi];
        if p.iter().any(|v|!v.is_finite()){return Self{lo:f64::NEG_INFINITY,hi:f64::INFINITY};}
        Self::enclosing(p.iter().copied().fold(f64::INFINITY,f64::min),p.iter().copied().fold(f64::NEG_INFINITY,f64::max))
    }
    fn div(self,z:Self)->Self{
        if !z.finite()||z.lo<=0.&&z.hi>=0.{return Self{lo:f64::NEG_INFINITY,hi:f64::INFINITY};}
        self.mul(Self::enclosing(1./z.hi,1./z.lo))
    }
    fn sign(self)->i8{if !self.finite(){0}else if self.lo>0.{1}else if self.hi<0.{-1}else{0}}
}
type Screen=[Interval;2];
fn orient(a:Screen,z:Screen,q:Screen)->Interval{
    z[0].sub(a[0]).mul(q[1].sub(a[1])).sub(z[1].sub(a[1]).mul(q[0].sub(a[0])))
}
fn camera_sign(matrix:&Matrix)->i8{
    let [a,z,q]:[[Interval;3];3]=matrix.map(|r|[r[0],r[1],r[2]].map(Interval::exact));
    a[0].mul(z[1].mul(q[2]).sub(z[2].mul(q[1])))
        .add(a[1].mul(z[2].mul(q[0]).sub(z[0].mul(q[2]))))
        .add(a[2].mul(z[0].mul(q[1]).sub(z[1].mul(q[0])))).sign()
}
#[derive(Clone,Copy)]
struct Projected{uv:Screen,axial:Interval}
fn project(matrix:&Matrix,p:Point,near:f64)->Option<Projected>{
    let h=matrix.map(|row|(0..3).fold(Interval::exact(row[3]),|a,k|
        a.add(Interval::exact(row[k]).mul(Interval::exact(p[k])))));
    if !h[2].finite()||h[2].lo<=near{return None;}
    let uv=[h[0].div(h[2]),h[1].div(h[2])];
    uv.iter().all(|v|v.finite()).then_some(Projected{uv,axial:h[2]})
}

#[derive(Clone,Copy)]
struct Hit{face:usize,axial:Interval,outward:bool,coverage:u8,barycentric:[Interval;3]}
struct Pixel<'a>{x:usize,depth:[f64;2],rgb:Option<Point>,semantic:Option<Observation<'a>>,nearest:Option<Hit>,other_lower:f64}
impl Pixel<'_>{
    fn trace(&mut self,hit:Hit){
        let Some(old)=self.nearest else{self.nearest=Some(hit);return;};
        if hit.axial.hi<old.axial.lo{
            self.other_lower=self.other_lower.min(old.axial.lo);self.nearest=Some(hit);
        }else{self.other_lower=self.other_lower.min(hit.axial.lo);}
    }
    fn uncertain(&mut self,depth_lower:f64){self.other_lower=self.other_lower.min(depth_lower);}
}
struct Settings{
    maximum_samples:usize, minimum_pixels:usize, minimum_fit:usize, minimum_heldout:usize,
    registration:f64, observation_width:f64, fit_error:f64, heldout_error:f64, maximum_uncertainty:f64,
}
impl Settings{
    fn read(value:&Value)->Result<Self>{
        let result=Self{maximum_samples:count(&value["maximumSamples"])?,
            minimum_pixels:count(&value["minimumPixelsPerFacePerView"])?,
            minimum_fit:count(&value["minimumFitViews"])?,
            minimum_heldout:count(&value["minimumHeldoutViews"])?,
            registration:positive(&value["maximumRegistrationErrorMetres"])?,
            observation_width:positive(&value["maximumDepthIntervalMetres"])?,
            fit_error:positive(&value["maximumFitChannelError"])?,
            heldout_error:positive(&value["maximumHeldoutChannelError"])?,
            maximum_uncertainty:positive(&value["maximumCalibratedChannelUncertainty"])?};
        if result.minimum_pixels<3||result.minimum_fit<2||result.minimum_heldout==0||
            result.maximum_samples<result.minimum_pixels||result.fit_error>1.||result.heldout_error>1.||
            result.maximum_uncertainty>result.fit_error.min(result.heldout_error){
            return Err("E_TYPE: bounded and independently repeated Character diffuse fit policy".into());
        }
        Ok(result)
    }
}
fn digest_pin(v:&Value)->Result<&str>{
    v.as_str().filter(|s|s.len()==64&&s.bytes().all(|v|matches!(v,b'0'..=b'9'|b'a'..=b'f')))
        .ok_or_else(||"E_EVIDENCE: exact original calibrated appearance digest".into())
}
fn load_pixels<'a>(v:&Value,view:&View<'_>,settings:&Settings,semantic:Option<&semantic_regions::Settings<'a>>,
    measured_channel:Option<&str>,require_observed_native_depth:bool,remaining:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<usize,Vec<Pixel<'a>>>>{
    let samples=v["samples"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual calibrated depth and diffuse samples")?;
    *remaining=remaining.checked_sub(samples.len()).ok_or("E_LIMIT: aggregate Character appearance sample grant")?;
    let per_pixel=u64::try_from(std::mem::size_of::<Pixel<'_>>())?.checked_mul(4)
        .and_then(|n|n.checked_add(192)).ok_or("E_LIMIT: depth-fused appearance row capacity")?;
    b.reserve(u64::try_from(samples.len())?.checked_mul(per_pixel).ok_or("E_LIMIT: depth-fused appearance sample workspace")?)?;
    let mut pixels=BTreeMap::<usize,Vec<Pixel<'a>>>::new();let mut last=None;
    for sample in samples{
        b.charge(96,c)?;
        let pixel=values(&sample["pixel"],2)?;let x=count(&pixel[0])?;let y=count(&pixel[1])?;
        if x>=view.width||y>=view.height||!view.silhouette[y*view.width+x]||last.is_some_and(|p|p>=(y,x)){
            return Err("E_EVIDENCE: strictly ordered unique measured foreground appearance pixels".into());
        }
        let rgb=measured_channel.map(|key|tuple::<3>(&sample[key])).transpose()?;
        let semantic=if let Some(settings)=semantic{settings.observation(sample)?}else{None};
        let mut depth=tuple::<2>(&sample["firstHitAxialDepthMetres"])?;
        if rgb.is_some_and(|v|v.iter().any(|v|!(0. ..=1.).contains(v)))||depth[0]<=0.||depth[1]<depth[0]||
            Interval::exact(depth[1]).sub(Interval::exact(depth[0])).hi>settings.observation_width{
            return Err("E_EVIDENCE: narrow calibrated metric first-hit interval and bounded linear RGB".into());
        }
        let actual_depth=view.front_depth.as_ref().and_then(|field|field.metric_bounds(y*view.width+x));
        last=Some((y,x));
        if require_observed_native_depth&&actual_depth.is_none(){continue;}
        if let Some([lower,upper])=actual_depth{
            if depth[1]<lower||depth[0]>upper{return Err("E_EVIDENCE: registered diffuse first hit disagrees with the same capture's metric depth interval".into());}
            depth[0]=depth[0].max(lower);depth[1]=depth[1].min(upper);
        }
        pixels.entry(y).or_default().push(Pixel{x,depth,rgb,semantic,nearest:None,other_lower:f64::INFINITY});
    }
    Ok(pixels)
}
fn trace(projected:&[Projected],triangles:&[[usize;3]],sign:i8,rows:&mut BTreeMap<usize,Vec<Pixel<'_>>>,view:&View<'_>,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    trace_with_uncertainty(projected,triangles,sign,rows,view.width,view.height,0.,b,c)
}
fn trace_with_uncertainty(projected:&[Projected],triangles:&[[usize;3]],sign:i8,rows:&mut BTreeMap<usize,Vec<Pixel<'_>>>,
    width:usize,height:usize,pixel_radius:f64,b:&mut Budget,c:&AtomicBool)->Result<()>{
    for (face,ids) in triangles.iter().enumerate(){
        b.charge(128,c)?;
        let triangle=ids.map(|i|projected[i]);let uv=triangle.map(|p|p.uv);
        let xlo=uv.iter().map(|p|p[0].lo).fold(f64::INFINITY,f64::min);
        let xhi=uv.iter().map(|p|p[0].hi).fold(f64::NEG_INFINITY,f64::max);
        let ylo=uv.iter().map(|p|p[1].lo).fold(f64::INFINITY,f64::min);
        let yhi=uv.iter().map(|p|p[1].hi).fold(f64::NEG_INFINITY,f64::max);
        // The signed registration error expands the search as well as the
        // emitted hit interval: a competing triangle at any possible sample
        // coordinate must remain eligible to veto the result.
        let (xlo,ylo,xhi,yhi)=if pixel_radius>0.{
            (Interval::exact(xlo).sub(Interval::exact(pixel_radius)).lo,
             Interval::exact(ylo).sub(Interval::exact(pixel_radius)).lo,
             Interval::exact(xhi).add(Interval::exact(pixel_radius)).hi,
             Interval::exact(yhi).add(Interval::exact(pixel_radius)).hi)
        }else{(xlo,ylo,xhi,yhi)};
        if xhi<0.||yhi<0.||xlo>=width as f64||ylo>=height as f64{continue;}
        // Deliberately include boundary pixels in the raster query. Only an
        // independently strict perspective-correct interior hit can emit color.
        let minx=xlo.floor().max(0.)as usize;let maxx=xhi.floor().min((width-1)as f64)as usize;
        let miny=ylo.floor().max(0.)as usize;let maxy=yhi.floor().min((height-1)as f64)as usize;
        let denominator=orient(uv[0],uv[1],uv[2]);let winding=denominator.sign();
        let lower=triangle.iter().map(|p|p.axial.lo).fold(f64::INFINITY,f64::min);
        for (&y,row) in rows.range_mut(miny..=maxy){
            b.charge(64,c)?;
            let start=row.partition_point(|p|p.x<minx);let stop=row.partition_point(|p|p.x<=maxx);
            for pixel in &mut row[start..stop]{
                b.charge(192,c)?;
                let position=[pixel.x,y].map(|cell|{
                    let centre=cell as f64+0.5;
                    if pixel_radius==0.{Interval::exact(centre)}
                    else{Interval::enclosing(centre-pixel_radius,centre+pixel_radius)}
                });
                let edges=[orient(uv[1],uv[2],position),orient(uv[2],uv[0],position),orient(uv[0],uv[1],position)];
                if winding!=0&&edges.iter().any(|e|e.sign()==-winding){continue;}
                if winding==0||edges.iter().any(|e|e.sign()!=winding){pixel.uncertain(lower);continue;}
                let weights=std::array::from_fn::<_,3,_>(|i|edges[i].div(denominator).div(triangle[i].axial));
                let inverse_depth=weights.iter().fold(Interval::exact(0.),|a,value|a.add(*value));
                let axial=Interval::exact(1.).div(inverse_depth);
                if !axial.finite(){pixel.uncertain(lower);continue;}
                // These are actual perspective-correct coordinates. Demand
                // support in the three corner neighborhoods, not a crop of
                // one favorable patch of an otherwise unobserved face.
                let barycentric=weights.map(|value|value.mul(axial));
                let coverage=(0..3).fold(0u8,|mask,i|
                    if barycentric[i].lo>0.5{mask|(1<<i)}else{mask});
                pixel.trace(Hit{face,axial,outward:winding==-sign,coverage,barycentric});
            }
        }
    }
    Ok(())
}

fn semantic_locator(hit:Hit,pixel:[usize;2],measured:[f64;2])->Option<Locator>{
    if hit.barycentric.iter().any(|w|!w.finite()){return None;}
    let bounds=hit.barycentric.map(|v|[v.lo.max(0.),v.hi.min(1.)]);
    if bounds.iter().any(|v|v[0]>v[1]){return None;}
    let center=bounds.map(|v|v[0]*0.5+v[1]*0.5);let last=1.-center[0]-center[1];
    let center=[center[0],center[1],last];
    let inside=(0..3).all(|k|(bounds[k][0]..=bounds[k][1]).contains(&center[k]));
    Some(Locator{pixel,barycentric:inside.then_some(center),bounds,
        shell_depth:[hit.axial.lo,hit.axial.hi],observed_depth:measured})
}
fn barycentric_localization(hit:Hit)->Option<(Point,f64)>{
    if hit.barycentric.iter().any(|w|!w.finite()||w.lo<0.||w.hi>1.){return None;}
    let mut weights=hit.barycentric.map(|v|v.lo*0.5+v.hi*0.5);
    let sum=weights.iter().sum::<f64>();if !sum.is_finite()||sum<=0.{return None;}
    for weight in &mut weights{*weight/=sum;}
    let localization=(0..3).fold(Interval::exact(0.),|a,k|{
        let error=hit.barycentric[k].sub(Interval::exact(weights[k]));
        a.add(Interval::exact(error.lo.abs().max(error.hi.abs())))
    });
    localization.finite().then_some((weights,localization.hi))
}
fn texture_sample(hit:Hit,rgb:Point)->Option<texture::Sample>{
    let (weights,localization_error)=barycentric_localization(hit)?;
    Some(texture::Sample{rgb,weights,localization_error,coverage:hit.coverage})
}

// A measured ray whose localization envelope straddles a cell edge cannot
// establish covered area. The n² small triangles tile an actual source face.
fn coverage_cell(weights:Point,localization_error:f64,n:usize)->Option<usize>{
    let resolution=n as f64;
    let u=weights[0]*resolution;let v=weights[1]*resolution;
    let error=localization_error*resolution+resolution*64.*f64::EPSILON;
    let i=u.floor();let j=v.floor();
    if u-error<=i||v-error<=j||u+error>=i+1.||v+error>=j+1.||i+j>=resolution{return None;}
    let diagonal=(u-i)+(v-j);
    let second=if diagonal+error<1.{false}else if diagonal-error>1.&&i+j+1.<resolution{true}else{return None;};
    Some(2*(i as usize*n+j as usize)+usize::from(second))
}

#[derive(Clone,Copy)]
struct ColorStats{samples:usize,coverage:u8,sum:Point,lo:Point,hi:Point}
impl ColorStats{
    fn new()->Self{Self{samples:0,coverage:0,sum:[0.;3],lo:[1.;3],hi:[0.;3]}}
    fn add(&mut self,rgb:Point,coverage:u8){
        self.coverage|=coverage;
        for k in 0..3{self.sum[k]+=rgb[k];self.lo[k]=self.lo[k].min(rgb[k]);self.hi[k]=self.hi[k].max(rgb[k]);}
        self.samples+=1;
    }
    fn center(self)->Point{self.sum.map(|v|v/self.samples as f64)}
    fn error(self,rgb:Point,uncertainty:f64)->f64{
        let residual=(0..3).fold(0f64,|e,k|{
            let lo=Interval::exact(self.lo[k]).sub(Interval::exact(rgb[k]));
            let hi=Interval::exact(self.hi[k]).sub(Interval::exact(rgb[k]));
            e.max(lo.lo.abs()).max(lo.hi.abs()).max(hi.lo.abs()).max(hi.hi.abs())
        });
        Interval::exact(residual).add(Interval::exact(uncertainty)).hi
    }
}
struct Support<'a>{stats:ColorStats,root:&'a str,work:&'a str,lineage:Vec<&'a str>,uncertainty:f64,heldout:bool}
fn distinct_indices(views:&[&Support<'_>],b:&mut Budget,c:&AtomicBool)->Result<Vec<usize>>{
    // Require a conservative lower bound on truly independent work/capture
    // support, not the number of aliases or duplicated color samples.
    let space=views.iter().try_fold(0u64,|total,row|->Result<u64>{
        b.charge(1,c)?;
        let extra=u64::try_from(row.lineage.len())?.checked_add(1).and_then(|n|n.checked_mul(96)).ok_or("E_LIMIT: diffuse independence scratch")?;
        Ok(total.checked_add(extra).ok_or("E_LIMIT: diffuse independence scratch")?)
    })?;
    b.reserve(space)?;
    let mut works=BTreeSet::new();let mut captures=BTreeSet::new();let mut distinct=Vec::new();
    for (index,row) in views.iter().enumerate(){
        b.charge(u64::try_from(row.lineage.len())?.checked_mul(64).and_then(|n|n.checked_add(64)).ok_or("E_LIMIT: actual diffuse lineage work")?,c)?;
        if works.contains(row.work)||row.lineage.iter().any(|v|captures.contains(v)){continue;}
        works.insert(row.work);captures.extend(row.lineage.iter().copied());distinct.push(index);
    }
    drop(works);drop(captures);b.release(space);
    Ok(distinct)
}
pub(super) fn infer<'a>(raw:&'a [Value],views:&[View<'a>],vertices:&[Point],triangles:&[[usize;3]],policy:&'a Value,
    component:&str,near:f64,infer_color:bool,infer_texture:bool,continue_texture:bool,infer_reflectance:bool,semantic_layer:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let settings=Settings::read(policy)?;
    if continue_texture&&(!infer_texture||semantic_layer.is_null()){
        return Err("E_SCOPE: inferred texture continuity requires enrolled texture and actual independently supported semantic layer".into());
    }
    let mut remaining=settings.maximum_samples;
    let mut semantic=if semantic_layer.is_null(){None}else{
        let checked=semantic_regions::Settings::read(&policy["semanticRegions"],semantic_layer)?;
        if checked.uses_measured_neighborhood()&&policy["requireNativeDepthForSemanticSamples"]!=true{
            return Err("E_SCOPE: measured neighborhood classification requires verified original depth".into());
        }
        Some(Collector::new(checked,triangles.len(),b)?)
    };
    let mut texture=if infer_texture{
        let checked=texture::Settings::read(&policy["texture"])?;
        Some(texture::Collector::new(checked,triangles.len(),b)?)
    }else{None};
    let mut reflectance=if infer_reflectance{
        if semantic.is_none(){return Err("E_SCOPE: regional reflectance needs an applicable signed Character feature compartment".into());}
        Some(reflectance::Collector::new(reflectance::Settings::read(&policy["reflectance"])?,triangles.len(),b)?)
    }else{None};
    let light_visibility=if infer_reflectance{
        Some(crate::native_geometry::Bvh::build(triangles.len(),8,|face|Ok(triangles[face].map(|i|vertices[i])),b,c)?)
    }else{None};
    let memory=u64::try_from(triangles.len())?.checked_mul(if infer_color{4096}else{96})
        .and_then(|v|v.checked_add(u64::try_from(vertices.len()).ok()?.checked_mul(96)?))
        .ok_or("E_LIMIT: bounded Character diffuse inference workspace")?;
    b.reserve(memory)?;
    let mut support=(0..if infer_color{triangles.len()}else{0}).map(|_|Vec::<Support<'_>>::new()).collect::<Vec<_>>();
    let mut digests=BTreeSet::new();let mut calibration=None;let mut diagnostics=Vec::new();
    for (source,view) in raw.iter().zip(views){
        b.charge(1,c)?;
        let v=&source["surfaceAppearance"];if v.is_null(){continue;}
        let use_color=(infer_color||infer_texture)&&v["kind"]=="opaque-first-hit-diffuse-albedo";
        let use_semantic=semantic.is_some()&&!v["characterForm"].is_null();
        let use_reflectance=infer_reflectance&&v["kind"]=="opaque-first-hit-controlled-linear-radiance";
        let schema_matches=match v["kind"].as_str(){
            Some("opaque-first-hit-diffuse-albedo")=>v["schema"]=="asterion.character-depth-diffuse-capture/1",
            Some("opaque-first-hit-registered-semantics")=>v["schema"]=="asterion.character-depth-semantic-capture/1",
            Some("opaque-first-hit-controlled-linear-radiance")=>v["schema"]=="asterion.character-depth-controlled-radiance-capture/1",
            _=>false,
        };
        if !schema_matches||v["sampleConvention"]!="top-left-pixel-centre"||
            v["captureRoot"]!=source["evidenceRoot"]||v["frame"]!=source["frame"]||v["component"]!=source["component"]||
            v["extent"]!=source["extent"]||v["depthUnit"]!="m"||
            ((0..3).map(|k|view.matrix[2][k].powi(2)).sum::<f64>()-1.).abs()>1e-8{
            return Err("E_EVIDENCE: depth-diffuse samples must bind the exact signed opaque calibrated silhouette capture".into());
        }
        if v["kind"]=="opaque-first-hit-registered-semantics"&&semantic.is_some()&&!use_semantic{
            return Err("E_EVIDENCE: semantic first-hit records must name their signed Character form".into());
        }
        if !use_color&&!use_semantic&&!use_reflectance{continue;}
        if use_semantic{
            semantic.as_ref().ok_or("E_INVARIANT: requested semantic collector")?.settings().validate_capture(v)?;
        }
        let uncertainty=if use_color{
            if v["colorSpace"]!="linear-srgb"{return Err("E_EVIDENCE: actual calibrated linear diffuse samples required".into());}
            let rgb_reference=digest_pin(&v["calibrationSha256"])?;
            if calibration.is_some_and(|v|v!=rgb_reference){return Err("E_EVIDENCE: incompatible linear diffuse calibration reference".into());}
            calibration=Some(rgb_reference);
            let uncertainty=super::scalar(&v["calibratedChannelUncertainty"])?;
            if !(0. ..=settings.maximum_uncertainty).contains(&uncertainty){
                return Err("E_EVIDENCE: diffuse capture uncertainty exceeds the admitted calibration".into());
            }
            uncertainty
        }else{0.};
        let original=digest_pin(&v["sourceMediaSha256"])?;
        if !digests.insert(original){return Err("E_EVIDENCE: repeated actual original appearance bytes".into());}
        b.reserve(256)?;
        let rows_before=b.live_bytes;
        let use_settings=if use_semantic{semantic.as_ref().map(Collector::settings)}else{None};
        let capture=if use_reflectance{
            b.reserve(u64::try_from(source["captureLineage"].as_array().map_or(0,Vec::len))?.checked_mul(64)
                .and_then(|n|n.checked_add(512)).ok_or("E_LIMIT: photometric capture read workspace")?)?;
            Some(reflectance::Capture::read(reflectance.as_ref().ok_or("E_INVARIANT: requested reflectance collector")?.settings(),v,source,view,original)?)
        }else{None};
        let oriented=reflectance.as_ref().is_some_and(|r|r.settings().uses_oriented());
        let measured_channel=if use_reflectance{Some("linearRadianceRgb")}else if use_color{Some("linearRgb")}else{None};
        let mut rows=load_pixels(v,view,&settings,use_settings,measured_channel,
            use_semantic&&policy["requireNativeDepthForSemanticSamples"]==true,&mut remaining,b,c)?;
        if view.width>(1usize<<30)||view.height>(1usize<<30){return Err("E_LIMIT: representable appearance raster coordinates".into());}
        let mut projected=Vec::with_capacity(vertices.len());
        let sign=camera_sign(&view.matrix);
        for &vertex in vertices{
            b.charge(128,c)?;
            if let Some(value)=project(&view.matrix,vertex,near){projected.push(value);}else{break;}
        }
        if sign==0||projected.len()!=vertices.len(){
            drop(rows);drop(projected);b.live_bytes=rows_before;
            b.reserve(512)?;diagnostics.push(json!({"source":view.source,"state":"unresolved-camera-or-near-plane"}));continue;
        }
        trace(&projected,triangles,sign,&mut rows,view,b,c)?;
        let mut contributing=BTreeMap::<usize,ColorStats>::new();
        let mut votes=PixelVotes::new();
        let mut texels=BTreeMap::new();let mut pending_texels=0usize;
        let mut light_rows=BTreeMap::<usize,Vec<reflectance::Sample>>::new();
        let mut accepted=0usize;
        let mut accepted_semantics=0usize;
        for (&y,row) in &rows{for pixel in row{
            b.charge(32,c)?;
            let Some(hit)=pixel.nearest else{continue;};
            let measured=Interval::exact(pixel.depth[0]).sub(Interval::exact(settings.registration));
            let deepest=Interval::exact(pixel.depth[1]).add(Interval::exact(settings.registration));
            if !hit.outward||hit.axial.hi>=pixel.other_lower||hit.axial.lo<measured.hi||hit.axial.hi>deepest.lo{continue;}
            if let Some(rgb)=pixel.rgb{
                accepted+=1;
                if infer_color&&use_color{
                    if !contributing.contains_key(&hit.face){b.reserve(128)?;}
                    contributing.entry(hit.face).or_insert_with(ColorStats::new).add(rgb,hit.coverage);
                }
                if let Some(texture)=texture.as_ref().filter(|_|use_color){
                    if let Some(sample)=texture_sample(hit,rgb){
                        texture.add_sample(&mut texels,hit.face,sample,&mut pending_texels,b,c)?;
                    }
                }
                if let (Some(capture),Some(sample))=(capture.as_ref(),texture_sample(hit,rgb)){
                    b.charge(if oriented{256}else{96},c)?;
                    if let Some((row,ray))=reflectance::Sample::at(capture,vertices,triangles[hit.face],sample.weights,sample.localization_error,rgb,hit.coverage,oriented){
                        let visibility=light_visibility.as_ref().ok_or("E_INVARIANT: actual material illuminant geometry")?;
                        // Already certified the measured camera's nearest hit.
                        // Independently preclude self-shadow along the actual
                        // controlled light direction at this surface point.
                        if visibility.closest(ray,crate::native_geometry::Interval::open(0.,f64::INFINITY),&[hit.face],b,c)?.is_none(){
                            b.reserve(352)?;light_rows.entry(hit.face).or_default().push(row);
                        }
                    }
                }
            }
            let measured_neighborhood=use_settings.is_some_and(|scope|scope.uses_measured_neighborhood());
            let locator=if measured_neighborhood||pixel.semantic.is_some(){semantic_locator(hit,[pixel.x,y],pixel.depth)}else{None};
            if measured_neighborhood{
                if let Some(ray)=locator{
                    votes.measure(hit.face,hit.coverage,ray,b,c)?;
                }
            }
            if let Some(observation)=pixel.semantic{
                accepted_semantics+=1;
                votes.add(hit.face,observation,hit.coverage,locator,b,c)?;
            }
        }}
        let work=source["sourceWork"].as_str().ok_or("E_EVIDENCE: exact appearance source work")?;
        let source_lineage=source["captureLineage"].as_array().ok_or("E_EVIDENCE: exact appearance capture lineage")?;
        let mut retained=0u64;
        for (face,stats) in contributing{
            if stats.samples<settings.minimum_pixels||stats.coverage!=0b111{continue;}
            let amount=u64::try_from(source_lineage.len())?.checked_add(1).and_then(|n|n.checked_mul(32))
                .and_then(|n|n.checked_add(384)).ok_or("E_LIMIT: actual retained appearance support")?;
            b.reserve(amount)?;retained=retained.checked_add(amount).ok_or("E_LIMIT: actual retained appearance support")?;
            let mut lineage=source_lineage.iter().map(|row|row.as_str().ok_or("E_EVIDENCE: capture lineage pin"))
                .collect::<std::result::Result<Vec<_>,_>>()?;
            lineage.push(original);
            support[face].push(Support{stats,root:view.source,work,lineage,uncertainty,heldout:view.heldout});
        }
        if let Some(texture)=texture.as_mut().filter(|_|use_color){
            let retained_texels=texture.retain(view.source,work,source_lineage,original,view.heldout,uncertainty,texels,b,c)?;
            retained=retained.checked_add(retained_texels).ok_or("E_LIMIT: retained texture ledger")?;
        }else{drop(texels);}
        if let Some(capture)=capture{
            let photons=reflectance.as_mut().ok_or("E_INVARIANT: actual reflectance collector")?.retain(capture,light_rows,b,c)?;
            retained=retained.checked_add(photons).ok_or("E_LIMIT: retained regional reflectance ledger")?;
        }else{drop(light_rows);}
        if use_semantic{
            let retained_votes=semantic.as_mut().ok_or("E_INVARIANT: requested semantic collector")?
                .retain(source,view.source,original,view.heldout,votes,b,c)?;
            retained=retained.checked_add(retained_votes).ok_or("E_LIMIT: retained first-hit evidence ledger")?;
        }else{drop(votes);}
        drop(rows);drop(projected);b.live_bytes=rows_before.checked_add(retained).ok_or("E_LIMIT: retained appearance ledger")?;
        b.reserve(512)?;diagnostics.push(json!({"source":view.source,"partition":if view.heldout{"heldout"}else{"fit"},
            "state":"geometry-bound-first-hit-compared","admittedDepthAndColorPixels":accepted,"admittedSemanticPixels":accepted_semantics}));
    }
    if let Some(visibility)=light_visibility{let resident=visibility.resident_bytes();drop(visibility);b.release(resident);}
    let mut materials=Vec::new();let mut assignments=Vec::new();let mut face_observations=Vec::new();
    let mut flat_faces=Vec::new();let mut unlit=Vec::new();
    for (face,rows) in support.iter().enumerate().filter(|_|infer_color){
        b.charge(u64::try_from(rows.len())?.checked_mul(192).and_then(|v|v.checked_add(128)).ok_or("E_LIMIT: bounded multiview diffuse fit")?,c)?;
        let (heldout,fit):(Vec<_>,Vec<_>)=rows.iter().partition(|row|row.heldout);
        let basis=distinct_indices(&fit,b,c)?;
        let independent_fit=basis.len();let independent_heldout=distinct_indices(&heldout,b,c)?.len();
        let (state,rgb,fit_error,heldout_error)=if independent_fit<settings.minimum_fit||independent_heldout<settings.minimum_heldout{
            ("unresolved-insufficient-independent-visible-evidence",None,None,None)
        }else{
            // Fit only on the disjoint fitting partition. Each view is
            // weighted equally, regardless of its pixel density. Compare the
            // extreme observed channel deviations as well as mean agreement.
            let rgb:Point=std::array::from_fn(|k|basis.iter()
                .map(|&i|fit[i].stats.center()[k]/basis.len()as f64).sum::<f64>().clamp(0.,1.));
            let fit_error=fit.iter().map(|row|row.stats.error(rgb,row.uncertainty)).fold(0f64,f64::max);
            let heldout_error=heldout.iter().map(|row|row.stats.error(rgb,row.uncertainty)).fold(0f64,f64::max);
            if fit_error>settings.fit_error{("unresolved-nonuniform-or-disagreeing-fit",None,Some(fit_error),Some(heldout_error))}
            else if heldout_error>settings.heldout_error{("unresolved-heldout-diffuse-disagreement",None,Some(fit_error),Some(heldout_error))}
            else{("inferred-heldout-supported-face-diffuse",Some(rgb),Some(fit_error),Some(heldout_error))}
        };
        let material=rgb.map(|[r,g,z]|{
            let i=materials.len();
            materials.push(json!({"model":"piecewise-constant-diffuse-albedo","linearRgb":[r,g,z],"otherOpticalProperties":null}));
            unlit.push(json!({"baseColor":[r,g,z,1.],"unlit":true}));
            flat_faces.push(triangles[face]);
            i
        });
        assignments.push(material);
        b.reserve(u64::try_from(rows.len())?.checked_mul(384).and_then(|n|n.checked_add(512)).ok_or("E_LIMIT: appearance face provenance")?)?;
        face_observations.push(json!({"face":face,"state":state,"material":material,
            "fitIndependentViews":independent_fit,"heldoutIndependentViews":independent_heldout,
            "maximumFitChannelResidual":fit_error,"maximumHeldoutChannelResidual":heldout_error,
            "sources":rows.iter().map(|v|json!({"root":v.root,"actualVisiblePixels":v.stats.samples,"verifiedCornerCoverage":v.stats.coverage,
                "partition":if v.heldout{"heldout"}else{"fit"}})).collect::<Vec<_>>()}));
    }
    let supported=materials.len();
    let diagnostic=if supported==0{Value::Null}else{
        b.reserve(u64::try_from(vertices.len())?.checked_mul(384)
            .and_then(|n|n.checked_add(u64::try_from(supported).ok()?.checked_mul(768)?))
            .ok_or("E_LIMIT: native diffuse diagnostic geometry")?)?;
        let faces=(0..supported).collect::<Vec<_>>();
        json!({"viewPurpose":"unlit supported diffuse only; omitted faces have unknown appearance","materials":unlit,
            "components":[{"id":component,"vertices":vertices,"triangles":flat_faces,"material":0,"faceMaterials":faces}]})
    };
    let semantic=if let Some(regions)=semantic{regions.finish(vertices,triangles,b,c)?}else{Value::Null};
    let texture=if let Some(field)=texture{
        let mut field=field.finish(continue_texture,&semantic,vertices,triangles,b,c)?;field["calibrationSha256"]=json!(calibration);field
    }else{Value::Null};
    let reflectance=if let Some(field)=reflectance{field.finish(&semantic,b,c)?}else{Value::Null};
    Ok(json!({"schema":"asterion.character-surface-diffuse-field/1","colorSpace":"linear-srgb","semanticRegions":semantic,"texture":texture,"reflectance":reflectance,
        "state":if supported==0{"unresolved"}else if supported==triangles.len(){"all-faces-supported"}else{"partially-supported"},
        "faceMaterials":assignments,"materials":materials,"faceObservations":face_observations,
        "calibrationSha256":calibration,"views":diagnostics,"diagnosticNativeMesh":diagnostic,
        "scope":"exact signed calibrated first-hit records independently traced on inferred hull charts; unobserved, specular and transmissive appearance are unresolved",
        "canonicalMutation":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn raw<'a>(root:&'a str,digest:char,partition:&str,x:f64,rgb:Point,depth:[f64;2])->(Value,View<'a>){
        let calibration="a".repeat(64);let source_digest=digest.to_string().repeat(64);
        let samples=[[7,7],[11,7],[7,11]].map(|pixel|json!({"pixel":pixel,"linearRgb":rgb,"firstHitAxialDepthMetres":depth}));
        let source=json!({"extent":[20,20],"frame":"body-rest","component":"cloak","sourceWork":root,"captureLineage":[root],
            "evidenceRoot":root,"surfaceAppearance":{"schema":"asterion.character-depth-diffuse-capture/1","kind":"opaque-first-hit-diffuse-albedo",
            "colorSpace":"linear-srgb","sampleConvention":"top-left-pixel-centre","captureRoot":root,"frame":"body-rest","component":"cloak",
            "extent":[20,20],"depthUnit":"m","calibrationSha256":calibration,"sourceMediaSha256":source_digest,
            "calibratedChannelUncertainty":0.001,"samples":samples}});
        let view=View{width:20,height:20,matrix:[[16.,0.,10.,x],[0.,16.,10.,0.],[0.,0.,1.,0.]],
            integral:vec![],silhouette:vec![true;400],unknown:None,mask_provenance:Value::Null,depth_provenance:Value::Null,front_depth:None,source:root,heldout:partition=="heldout"};
        (source,view)
    }
    #[test]
    fn actual_nearest_depth_and_independent_color_support_bind_exact_hull_faces(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let (a,av)=raw("fit-a",'1',"fit",0.,[0.4,0.2,0.1],[3.999,4.001]);
        let (z,zv)=raw("fit-z",'2',"fit",0.125,[0.42,0.2,0.1],[3.999,4.001]);
        let (check,cv)=raw("check",'3',"heldout",-0.125,[0.41,0.2,0.1],[3.999,4.001]);
        let mut sources=[a,z,check];let views=[av,zv,cv];
        // The farther similar triangle projects onto the same observed pixels.
        // Never paint its surface from the nearer observed first hit.
        let vertices=[[-1.,-1.,4.],[-1.,1.,4.],[1.,-1.,4.],[-1.25,-1.25,5.],[-1.25,1.25,5.],[1.25,-1.25,5.]];
        let faces=[[0,1,2],[3,4,5]];
        let policy=json!({"maximumSamples":24,"minimumPixelsPerFacePerView":3,"minimumFitViews":2,"minimumHeldoutViews":1,
            "maximumRegistrationErrorMetres":0.01,"maximumDepthIntervalMetres":0.02,
            "maximumFitChannelError":0.025,"maximumHeldoutChannelError":0.025,"maximumCalibratedChannelUncertainty":0.01});
        let result=infer(&sources,&views,&vertices,&faces,&policy,"cloak",0.001,true,false,false,false,&Value::Null,&mut b,&c).unwrap();
        assert_eq!(result["state"],"partially-supported");
        assert_eq!(result["faceMaterials"],json!([0,null]));
        assert!((result["materials"][0]["linearRgb"][0].as_f64().unwrap()-0.41).abs()<1e-12);
        assert_eq!(result["diagnosticNativeMesh"]["components"][0]["triangles"],json!([[0,1,2]]));
        assert_eq!(result["faceObservations"][0]["fitIndependentViews"],2);
        // Deliberately conflicting heldout appearance must not influence the estimate.
        for sample in sources[2]["surfaceAppearance"]["samples"].as_array_mut().unwrap(){sample["linearRgb"]=json!([0.6,0.2,0.1]);}
        let result=infer(&sources,&views,&vertices,&faces,&policy,"cloak",0.001,true,false,false,false,&Value::Null,&mut b,&c).unwrap();
        assert_eq!(result["faceMaterials"],json!([null,null]));
        assert_eq!(result["faceObservations"][0]["state"],"unresolved-heldout-diffuse-disagreement");
        // Even a claimed deeper observation cannot be reused behind a candidate occluder.
        for sample in sources[2]["surfaceAppearance"]["samples"].as_array_mut().unwrap(){sample["firstHitAxialDepthMetres"]=json!([4.999,5.001]);}
        let result=infer(&sources,&views,&vertices,&faces,&policy,"cloak",0.001,true,false,false,false,&Value::Null,&mut b,&c).unwrap();
        assert_eq!(result["faceMaterials"],json!([null,null]));
        // A second signed selector over identical originals is not held-out evidence.
        sources[2]["surfaceAppearance"]["sourceMediaSha256"]=sources[0]["surfaceAppearance"]["sourceMediaSha256"].clone();
        assert!(infer(&sources,&views,&vertices,&faces,&policy,"cloak",0.001,true,false,false,false,&Value::Null,&mut b,&c).is_err());
    }

    #[test]
    fn registered_visible_feature_can_be_inferred_without_color_and_never_through_an_occluder(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let (a,av)=raw("fit-a",'1',"fit",0.,[0.4,0.2,0.1],[3.999,4.001]);
        let (z,zv)=raw("fit-z",'2',"fit",0.125,[0.4,0.2,0.1],[3.999,4.001]);
        let (check,cv)=raw("check",'3',"heldout",-0.125,[0.4,0.2,0.1],[3.999,4.001]);
        let mut sources=[a,z,check];let mut views=[av,zv,cv];
        for source in &mut sources{
            let field=&mut source["surfaceAppearance"];
            field["kind"]=json!("opaque-first-hit-registered-semantics");field["characterForm"]=json!("form-a");
            field["schema"]=json!("asterion.character-depth-semantic-capture/1");
            field.as_object_mut().unwrap().remove("calibrationSha256");
            for sample in field["samples"].as_array_mut().unwrap(){
                sample.as_object_mut().unwrap().remove("linearRgb");
                sample["semanticLayers"]=json!({"cloth":{"state":"registered-visible-feature","feature":"cloak","confidence":0.96}});
            }
        }
        let vertices=[[-1.,-1.,4.],[-1.,1.,4.],[1.,-1.,4.],[-1.25,-1.25,5.],[-1.25,1.25,5.],[1.25,-1.25,5.]];
        let faces=[[0,1,2],[3,4,5]];let layer=json!("cloth");
        let mut policy=json!({"maximumSamples":24,"minimumPixelsPerFacePerView":3,"minimumFitViews":2,"minimumHeldoutViews":1,
            "maximumRegistrationErrorMetres":0.01,"maximumDepthIntervalMetres":0.02,
            "maximumFitChannelError":0.025,"maximumHeldoutChannelError":0.025,"maximumCalibratedChannelUncertainty":0.01,
            "semanticRegions":{"characterForm":"form-a","minimumPixelsPerFacePerView":3,"minimumFitViews":2,"minimumHeldoutViews":1,
                "minimumRegisteredConfidence":0.9,"layers":{"cloth":{"features":{"cloak":"char:feature-cloak"}}}}});
        let result=infer(&sources,&views,&vertices,&faces,&policy,"cloak",0.001,false,false,false,false,&layer,&mut b,&c).unwrap();
        assert_eq!(result["semanticRegions"]["faceAssignments"][0]["feature"],"char:feature-cloak");
        assert!(result["semanticRegions"]["faceAssignments"][1].is_null());
        let peer=&result["semanticRegions"]["regions"][0]["correspondenceCandidate"];
        assert_eq!(peer["locator"]["triangle"],0);
        assert_eq!(peer["observedPeer"]["evidenceRoot"],"fit-a");
        assert_eq!(peer["observedPeer"]["ray"]["pixel"],json!([7,7]));
        let first=&peer["locator"]["barycentricEnclosure"][0];
        assert!((first[0].as_f64().unwrap()..=first[1].as_f64().unwrap()).contains(&0.625));
        assert_eq!(result["faceMaterials"],json!([]));
        // A signed semantic annotation with no actual original depth sample
        // must not localize a reconstructed feature by itself.
        policy["requireNativeDepthForSemanticSamples"]=json!(true);
        let without_depth=infer(&sources,&views,&vertices,&faces,&policy,"cloak",0.001,false,false,false,false,&layer,&mut b,&c).unwrap();
        assert_eq!(without_depth["semanticRegions"]["faceAssignments"],json!([null,null]));
        for view in &mut views{
            view.front_depth=Some(super::super::DepthField::Registered(super::super::depth::DepthRaster::fixture(vec![4000;view.width*view.height],0.001,0.,0.001,vec![0])));
        }
        let supported=infer(&sources,&views,&vertices,&faces,&policy,"cloak",0.001,false,false,false,false,&layer,&mut b,&c).unwrap();
        assert_eq!(supported["semanticRegions"]["faceAssignments"][0]["feature"],"char:feature-cloak");
        assert!(supported["semanticRegions"]["faceAssignments"][1].is_null());
        sources[2]["surfaceAppearance"]["characterForm"]=json!("other");
        assert!(infer(&sources,&views,&vertices,&faces,&policy,"cloak",0.001,false,false,false,false,&layer,&mut b,&c).is_err());
    }


    #[test]
    fn texture_fit_recovers_nonuniform_chart_from_actual_reprojected_first_hit_samples(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let mut sources=Vec::new();let mut views=Vec::new();
        for (root,digest,partition,shift) in [("fit-a",'1',"fit",0.),("fit-b",'2',"fit",0.125),("check",'3',"heldout",-0.125)]{
            let (mut source,view)=raw(root,digest,partition,shift,[0.4,0.2,0.1],[3.999,4.001]);
            let rows=[[6,6],[8,6],[10,6],[12,6],[6,8],[8,8],[10,8],[6,10],[8,10],[6,12]].map(|pixel|{
                let v=(pixel[1]as f64+0.5-6.)/8.;
                let w=(pixel[0]as f64+0.5-6.-shift/4.)/8.;
                let u=1.-v-w;
                json!({"pixel":pixel,"linearRgb":[0.2+0.4*v*v+0.1*w,0.45-0.1*u*v,0.3+0.25*u*u],
                    "firstHitAxialDepthMetres":[3.999,4.001]})
            });
            source["surfaceAppearance"]["samples"]=json!(rows);
            sources.push(source);views.push(view);
        }
        let vertices=[[-1.,-1.,4.],[-1.,1.,4.],[1.,-1.,4.],[-1.25,-1.25,5.],[-1.25,1.25,5.],[1.25,-1.25,5.]];
        let faces=[[0,1,2],[3,4,5]];
        let policy=json!({"maximumSamples":40,"minimumPixelsPerFacePerView":3,"minimumFitViews":2,"minimumHeldoutViews":1,
            "maximumRegistrationErrorMetres":0.01,"maximumDepthIntervalMetres":0.02,
            "maximumFitChannelError":0.025,"maximumHeldoutChannelError":0.025,"maximumCalibratedChannelUncertainty":0.01,
            "texture":{"degree":2,"maximumSamples":40,"maximumControlPoints":6,"minimumPixelsPerFacePerView":6,
                "minimumFitViews":2,"minimumHeldoutViews":1,"minimumRelativePivot":1e-9,
                "maximumFitChannelError":0.01,"maximumHeldoutChannelError":0.01}});
        let result=infer(&sources,&views,&vertices,&faces,&policy,"cloak",0.001,false,true,false,false,&Value::Null,&mut b,&c).unwrap();
        assert_eq!(result["texture"]["state"],"partially-supported");
        assert_eq!(result["texture"]["controlExponents"][2],json!([0,2,0]));
        assert!((result["texture"]["charts"][0]["controls"][2][0].as_f64().unwrap()-0.6).abs()<1e-10);
        assert!(result["texture"]["charts"][1]["controls"].is_null());
        sources[2]["surfaceAppearance"]["samples"][0]["linearRgb"]=json!([0.75,0.2,0.3]);
        let result=infer(&sources,&views,&vertices,&faces,&policy,"cloak",0.001,false,true,false,false,&Value::Null,&mut b,&c).unwrap();
        assert_eq!(result["texture"]["charts"][0]["state"],"unresolved-independent-texture-disagreement");
        assert!(result["texture"]["charts"][0]["controls"].is_null());
    }

}
