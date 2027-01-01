//! Independently generated native high-band state. The base latent cannot
//! encode every original pixel phase; this conditional rectified flow learns
//! a distinct stochastic detail field from actual visible original samples.
//! It observes every pixel in each small subcell, not a low-resolution proxy
//! image or a generated target. The old codec, flow and decoder stay intact.
use crate::{Result,operative::Budget,owned_inference::{self,Tensor}};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
use sha2::{Digest,Sha256};
pub(crate) const POLICY:&str="exact-original-independent-detail-flow/1";
pub(crate) const ID:&str="detail-flow";
pub(crate) const CONDITION_POLICY:&str="exact-original-detail-coarse-condition-course/1";
pub(crate) const CONDITION_GAIN:&str="detail_condition_gain";
pub(crate) const SEMANTIC_POLICY:&str="exact-reviewed-semantic-detail-conditioning/1";
pub(crate) const SEMANTIC:&str="detail_semantic";
pub(crate) const SEMANTIC_SUPPORT:&str="detail_semantic_support";
pub(crate) const RADIANCE_POLICY:&str="exact-original-highband-linear-light-opponent-endpoint/1";
pub(crate) const RADIANCE_OUTPUT:&str="observed_detail_radiance_endpoint";
const RADIANCE_ANCHOR:&str="detail_radiance_encoded_cell_mean";
const RADIANCE_LINEAR:&str="detail_radiance_linear_cell_mean";
const RADIANCE_TARGET:&str="detail_radiance_target";
const RADIANCE_VALID:&str="detail_radiance_valid";
pub(crate) fn radiance_enabled(p:&Value)->bool{p["corpusFlowProjection"]["selfSupervision"]["detailRadianceEndpoint"]==RADIANCE_POLICY}
pub(crate) fn detail_objective(name:&str)->bool{matches!(name,OUTPUT|RADIANCE_OUTPUT)}
const SEMANTIC_PREFIX:&str="parameter/codec.stochastic_detail.semantic.";
pub(crate) fn semantic(p:&Value)->bool{p["corpusFlowProjection"]["selfSupervision"]["detailSemanticCondition"]==SEMANTIC_POLICY}
pub(crate) fn robust(p:&Value)->bool{p["corpusFlowProjection"]["selfSupervision"]["detailConditionCourse"]==CONDITION_POLICY}
pub(crate) const STATE:&str="detail_flow_state";
pub(crate) const TIME:&str="detail_flow_time";
pub(crate) const TARGET:&str="detail_flow_target";
pub(crate) const VALIDITY:&str="detail_flow_valid";
pub(crate) const OUTPUT:&str="observed_detail_flow_velocity";
const PREFIX:&str="parameter/codec.stochastic_detail.";
pub(crate) fn enabled(p:&Value)->bool{p["corpusFlowProjection"]["selfSupervision"]["independentDetailFlow"]==POLICY}
fn rows(g:&Value)->Result<&Vec<Value>>{g["nodes"].as_array().ok_or("E_MODEL: actual independent detail flow graph".into())}
fn edge(i:usize)->String{format!("value/{i:08}")}
#[derive(Clone,Copy,Debug,Eq,PartialEq)]
pub(crate) struct Grid{pub(crate) c:usize,pub(crate) h:usize,pub(crate) w:usize,l:usize,pub(crate) lh:usize,pub(crate) lw:usize,pub(crate) f:usize,pub(crate) sub:usize,r:usize}
impl Grid{
    fn phase(self)->usize{self.f/self.sub}
    fn p(self)->Result<usize>{self.phase().checked_mul(self.phase()).and_then(|v|v.checked_mul(3)).ok_or("E_LIMIT: independent visual phase extent".into())}
    fn state(self)->Result<Vec<usize>>{Ok(vec![1,self.p()?,self.lh,self.lw])}
    fn offset(self,c:usize,py:usize,px:usize,cy:usize,cx:usize)->usize{(((c*self.phase()+py)*self.phase()+px)*self.lh+cy)*self.lw+cx}
}
fn grid(g:&Value)->Result<(Grid,String)>{
    let seq=rows(g)?;let cut=seq.iter().position(|r|r["op"]=="conv"&&r["inputs"][1]=="parameter/codec.decoder.0.weight").filter(|v|*v>0).ok_or("E_MODEL: exact acquired detail conditioning cut")?;
    let latent=seq[cut]["inputs"][0].as_str().ok_or("E_MODEL: actual base detail conditioning latent")?;
    if seq[cut-1]["id"]!=latent{return Err("E_MODEL: exact source codec latent".into());}
    let [1,c,h,w]:[usize;4]=serde_json::from_value(g["inputs"]["media"]["shape"].clone())? else{return Err("E_SHAPE: actual source image".into());};
    let [1,l,lh,lw]:[usize;4]=serde_json::from_value(seq[cut-1]["shape"].clone())? else{return Err("E_SHAPE: actual acquired latent".into());};
    let mut f=1usize;for row in &seq[..cut]{if row["op"]=="conv"{let [y,x]:[usize;2]=serde_json::from_value(row["attrs"]["stride"].clone())?;
        if y!=x||x==0{return Err("E_MODEL: actual codec stride".into());}f=f.checked_mul(x).ok_or("E_LIMIT: exact codec stride")?;}}
    let r=g["parameters"]["parameter/codec.encoder.0.weight"]["shape"][0].as_u64().and_then(|v|usize::try_from(v).ok()).ok_or("E_MODEL: actual codec detail rank")?;
    // A second, finer independent latent at two-pixel observed incidence,
    // retaining the deterministic decoder's within-subcell pixel detail.
    // This is a versioned representation, not a user's resolution ceiling.
    let sub=if f>=4&&f%2==0{2}else{1};
    if !matches!(c,3|4)||[h,w,l,lh,lw,r].contains(&0)||f<=1||h.div_ceil(f)!=lh||w.div_ceil(f)!=lw{return Err("E_MODEL: exact independent detail grid".into());}
    let g=Grid{c,h,w,l,lh,lw,f,sub,r};owned_inference::extent(&g.state()?)?;Ok((g,latent.into()))
}
fn declarations(g:Grid)->Result<BTreeMap<String,Value>>{
    let p=g.p()?;let fan=p.checked_add(g.l).and_then(|v|v.checked_add(1)).ok_or("E_LIMIT: independent detail lift")?;
    let directional=g.r.checked_mul(3).ok_or("E_LIMIT: independent detail spatial fan")?;
    let mut m=BTreeMap::new();for(name,shape,fanin,zero)in [
        ("lift.weight",json!([g.r,fan,1,1]),fan,false),
        ("horizontal.weight",json!([g.r,g.r,1,3]),directional,false),
        ("vertical.weight",json!([g.r,g.r,3,1]),directional,false),
        ("project.weight",json!([p,g.r,1,1]),g.r,true)]{
        m.insert(format!("{PREFIX}{name}"),json!({"dtype":"f32le","shape":shape,"trainable":true,"initializer":if zero{json!({"kind":"constant","value":0.0})}else{json!({"kind":"normal","mean":0.0,"standard_deviation":1./libm::sqrt(fanin as f64)})}}));
    }Ok(m)
}
fn desc(name:&str,d:&Value)->Value{json!({"shape":d["shape"],"dtype":"f32le","owned_name":name.strip_prefix("parameter/").unwrap()})}
fn inputs(g:Grid)->Result<BTreeMap<String,Value>>{Ok(BTreeMap::from([(STATE.into(),json!({"shape":g.state()?,"dtype":"f32le"})),(TIME.into(),json!({"shape":[1],"dtype":"f32le"}))]))}
fn branch(g:Grid,latent:&str,start:usize,b:&mut Budget<'_>)->Result<(Vec<Value>,String)>{
    let mut nodes=Vec::new();let mut add=|op:&str,args:Vec<String>,shape:Value,attrs:Value|->Result<String>{
        b.branch()?;owned_inference::extent(&owned_inference::integers(&shape)?)?;
        let id=edge(start.checked_add(nodes.len()).ok_or("E_LIMIT: independent detail field ordinal")?);
        nodes.push(json!({"id":id,"op":op,"inputs":args,"shape":shape,"attrs":attrs}));Ok(id)
    };
    let hidden=json!([1,g.r,g.lh,g.lw]);let clock=json!([1,1,g.lh,g.lw]);
    let t=add("reshape",vec![TIME.into()],json!([1,1,1,1]),json!({"shape":[1,1,1,1]}))?;
    let t=add("expand",vec![t],clock.clone(),json!({"shape":clock}))?;
    let z=add("concat",vec![STATE.into(),latent.into(),t],json!([1,g.p()?+g.l+1,g.lh,g.lw]),json!({"axis":1}))?;
    let param=|s:&str|format!("{PREFIX}{s}");
    let x=add("conv",vec![z,param("lift.weight")],hidden.clone(),json!({"stride":[1,1],"padding":[0,0]}))?;
    let x=add("silu",vec![x],hidden.clone(),json!({}))?;
    let y=add("conv",vec![x.clone(),param("horizontal.weight")],hidden.clone(),json!({"stride":[1,1],"padding":[0,1]}))?;
    let y=add("silu",vec![y],hidden.clone(),json!({}))?;
    let y=add("conv",vec![y,param("vertical.weight")],hidden.clone(),json!({"stride":[1,1],"padding":[1,0]}))?;
    let y=add("silu",vec![y],hidden.clone(),json!({}))?;
    let z=add("add",vec![x,y],hidden,json!({}))?;
    let out=add("conv",vec![z,param("project.weight")],json!(g.state()?),json!({"stride":[1,1],"padding":[0,0]}))?;
    Ok((nodes,out))
}
/// Learn robustness to the missing local detail in independently generated
/// base latent. Exact original encoder state is reduced to disjoint observed
/// 2x2 means with true partial-edge mass, then mixed back into its own
/// representation. Only the detail conditioning changes; original high-band
/// target, support, all codec outputs and original observation remain intact.
fn condition(g:Grid,latent:&str,start:usize,b:&mut Budget<'_>)->Result<(Vec<Value>,String)>{
    let mut rows=Vec::new();let mut add=|op:&str,args:Vec<String>,shape:Value,attrs:Value|->Result<String>{
        b.branch()?;owned_inference::extent(&owned_inference::integers(&shape)?)?;
        let id=edge(start+rows.len());rows.push(json!({"id":id,"op":op,"inputs":args,"shape":shape,"attrs":attrs}));Ok(id)
    };
    let (gh,gw)=(g.lh.div_ceil(2),g.lw.div_ceil(2));let p=gh.checked_mul(gw).and_then(|v|v.checked_mul(g.l)).ok_or("E_LIMIT: coarse detail condition")?;
    let original=json!([1,g.l,g.lh,g.lw]);let padded=json!([1,g.l,gh*2,gw*2]);let dense=json!([1,g.l,gh,gw]);
    let x=add("pad",vec![latent.into()],padded.clone(),json!({"shape":padded,"start":[0,0,0,0]}))?;
    let shape=json!([g.l,gh,2,gw,2]);let x=add("reshape",vec![x],shape.clone(),json!({"shape":shape}))?;
    let x=add("transpose",vec![x],json!([g.l,gh,gw,2,2]),json!({"permutation":[0,1,3,2,4]}))?;
    let x=add("reshape",vec![x],json!([p,4,1]),json!({"shape":[p,4,1]}))?;
    let x=add("adaptive_avg_pool",vec![x],json!([p,1,1]),json!({"length":1}))?;
    let x=add("reshape",vec![x],dense.clone(),json!({"shape":dense}))?;
    let mut mass=Vec::with_capacity(gh*gw);
    for y in 0..gh{for x in 0..gw{mass.push(4./((g.lh-y*2).min(2)*(g.lw-x*2).min(2))as f64);}}
    let m=add("constant",vec![],json!([1,1,gh,gw]),json!({"shape":[1,1,gh,gw],"values":mass}))?;
    let m=add("expand",vec![m],dense.clone(),json!({"shape":dense}))?;
    let x=add("mul",vec![x,m],dense.clone(),json!({}))?;
    let shape=json!([g.l,gh,gw,1,1]);let x=add("reshape",vec![x],shape.clone(),json!({"shape":shape}))?;
    let shape=json!([g.l,gh,gw,2,2]);let x=add("expand",vec![x],shape.clone(),json!({"shape":shape}))?;
    let x=add("transpose",vec![x],json!([g.l,gh,2,gw,2]),json!({"permutation":[0,1,3,2,4]}))?;
    let x=add("reshape",vec![x],padded.clone(),json!({"shape":padded}))?;
    let x=add("slice",vec![x],original.clone(),json!({"shape":original,"start":[0,0,0,0]}))?;
    let x=add("sub",vec![x,latent.into()],original.clone(),json!({}))?;
    let q=add("reshape",vec![CONDITION_GAIN.into()],json!([1,1,1,1]),json!({"shape":[1,1,1,1]}))?;
    let q=add("expand",vec![q],original.clone(),json!({"shape":original}))?;
    let d=add("mul",vec![x,q],original.clone(),json!({}))?;
    let out=add("add",vec![latent.into(),d],original,json!({}))?;
    Ok((rows,out))
}
fn curriculum_branch(g:Grid,latent:&str,start:usize,use_robust:bool,b:&mut Budget<'_>)->Result<(Vec<Value>,String)>{
    let(mut rows,conditioned)=if use_robust{condition(g,latent,start,b)?}else{(vec![],latent.to_owned())};
    let (field,out)=branch(g,&conditioned,start+rows.len(),b)?;rows.extend(field);Ok((rows,out))
}
fn gain_input()->Value{json!({"shape":[1],"dtype":"f32le"})}
/// Deterministically include clean original latent, partial degradation and
/// full local coarsening. It is a counterfactual conditioning intervention,
/// not an actual generated output or a teaching original.
pub(crate) fn conditioning_gain(seed:&Value)->Result<f32>{
    let mut hash=Sha256::new();hash.update(CONDITION_POLICY.as_bytes());hash.update(serde_json::to_vec(seed)?);let d=hash.finalize();
    Ok(match d[0]%4{0|1=>0.,2=>0.25+0.5*(d[1]as f32/255.),_=>1.})
}
// Signed capacity derives from the actual codec rank. Stable hashed
// literal features are not learned identities or object labels; the new
// independent learned residual is the only interpretation.
fn semantic_width(g:Grid)->Result<usize>{g.r.checked_mul(2).ok_or("E_LIMIT: detail semantic width".into())}
fn semantic_inputs(g:Grid)->Result<BTreeMap<String,Value>>{Ok(BTreeMap::from([
    (SEMANTIC.into(),json!({"shape":[1,semantic_width(g)?,g.lh,g.lw],"dtype":"f32le"})),
    (SEMANTIC_SUPPORT.into(),json!({"shape":[1,1,g.lh,g.lw],"dtype":"f32le"}))]))}
fn semantic_declarations(g:Grid)->Result<BTreeMap<String,Value>>{
    let width=semantic_width(g)?;let mut names=BTreeMap::new();
    for (key,shape,fan,zero) in [("lift.weight",json!([g.r,width,1,1]),width,false),("join.weight",json!([g.r,2*g.r,1,1]),2*g.r,false),
        ("project.weight",json!([g.p()?,g.r,1,1]),g.r,true)]{
        names.insert(format!("{SEMANTIC_PREFIX}{key}"),json!({"dtype":"f32le","shape":shape,"trainable":true,"initializer":if zero{json!({"kind":"constant","value":0.0})}else{json!({"kind":"normal","mean":0.0,"standard_deviation":1./libm::sqrt(fan as f64)})}}));
    }Ok(names)
}
fn semantic_branch(g:Grid,hidden:&str,base:&str,start:usize,b:&mut Budget<'_>)->Result<(Vec<Value>,String)>{
    let mut rows=Vec::new();let mut add=|op:&str,args:Vec<String>,shape:Value,attrs:Value|->Result<String>{
        b.branch()?;owned_inference::extent(&owned_inference::integers(&shape)?)?;
        let id=edge(start+rows.len());rows.push(json!({"id":id,"op":op,"inputs":args,"shape":shape,"attrs":attrs}));Ok(id)
    };
    let h=json!([1,g.r,g.lh,g.lw]);let state=json!(g.state()?);let attrs=json!({"stride":[1,1],"padding":[0,0]});
    let z=add("conv",vec![SEMANTIC.into(),format!("{SEMANTIC_PREFIX}lift.weight")],h.clone(),attrs.clone())?;
    let z=add("silu",vec![z],h.clone(),json!({}))?;
    let z=add("concat",vec![hidden.into(),z],json!([1,2*g.r,g.lh,g.lw]),json!({"axis":1}))?;
    let z=add("conv",vec![z,format!("{SEMANTIC_PREFIX}join.weight")],h.clone(),attrs.clone())?;
    let z=add("silu",vec![z],h,json!({}))?;
    let z=add("conv",vec![z,format!("{SEMANTIC_PREFIX}project.weight")],state.clone(),attrs)?;
    let mask=add("expand",vec![SEMANTIC_SUPPORT.into()],state.clone(),json!({"shape":state}))?;
    let z=add("mul",vec![z,mask],state.clone(),json!({}))?;
    let out=add("add",vec![base.into(),z],state,json!({}))?;Ok((rows,out))
}
/// A semantic cue is an exact literal and optional independently supported
/// image-plane aperture. No unobserved geometry or inferred material class.
#[derive(Clone)]pub(crate) struct Cue{pub(crate) term:String,pub(crate) bounds:Option<[f64;4]>}
fn term(category:&str,value:&Value)->Option<String>{value.as_str().map(str::trim).filter(|s|!s.is_empty()&&!s.chars().any(char::is_control)).map(|s|format!("{category} {s}"))}
pub(crate) fn cues(construction:&Value,whole:bool,local:bool)->Vec<Cue>{
    let mut out=Vec::new();
    let mut append=|category:&str,value:&Value,bounds:Option<[f64;4]>|{if let Some(term)=term(category,value){out.push(Cue{term,bounds});}};
    if whole{
        for row in construction["characters"].as_array().into_iter().flatten(){append("character",&row["id"],None);}
        for value in construction["scene"]["tags"].as_array().into_iter().flatten(){append("observed tag",value,None);}
        for key in ["themeStudy","themeVersionLabel","styleStudy"]{append("observed tag",&construction[key],None);}
    }
    if local{
        for key in ["artworkObservation","reviewedLocalApertures"]{
            let actual=&construction["scene"][key];
            if actual["schema"]!="asterion.artwork-reviewed-source-geometry/1"{continue}
            for row in actual["regions"].as_array().into_iter().flatten(){
                let Ok(bounds)=serde_json::from_value::<[f64;4]>(row["bounds"].clone())else{continue;};
                append("local character",&row["characterIdentity"],Some(bounds));
            }
        }
    }
    out
}
/// Absolute source-plane location and scale are learned from ordinary
/// original pixels; no new semantic vocabulary or ground-truth object label.
pub(crate) const POSITION_POLICY:&str="exact-observed-global-local-detail-position/1";
pub(crate) fn positioned(p:&Value)->bool{p["corpusFlowProjection"]["selfSupervision"]["detailGlobalCoordinates"]==POSITION_POLICY}
#[derive(Clone,Copy)]
pub(crate) struct PositionFrame{
    view:[usize;4],frame:[usize;4],valid:[usize;2],pixel_cell:usize,orientation:Option<super::orientation::Orientation>
}
impl PositionFrame{
    pub(crate) fn serving(view:[usize;4],frame:[usize;4],pixel_cell:usize)->Result<Self>{
        if [view[2],view[3],frame[2],frame[3],pixel_cell].contains(&0)||
            view[0].checked_add(view[2]).is_none()||view[1].checked_add(view[3]).is_none()||
            frame[0].checked_add(frame[2]).is_none()||frame[1].checked_add(frame[3]).is_none(){
            return Err("E_SHAPE: exact global detail position scope".into())
        }
        Ok(Self{view,frame,valid:[view[2],view[3]],pixel_cell,orientation:None})
    }
    fn basis(self,j:usize,i:usize)->Option<[f32;13]>{
        let [vx,vy,vw,vh]=self.view;let [fx,fy,fw,fh]=self.frame;
        let f=self.pixel_cell;
        let (l,t)=(i.checked_mul(f)?,j.checked_mul(f)?);
        if l>=vw||t>=vh{return None}
        let (r,z)=(l.checked_add(f)?.min(vw),t.checked_add(f)?.min(vh));
        let map=|x:usize,y:usize|self.orientation.map_or([x as f64,y as f64],|o|o.source_edge(x as f64,y as f64));
        let (a,b)=(map(l,t),map(r,z));
        let left=(vx as f64+a[0].min(b[0]).max(0.)).max(fx as f64);
        let right=(vx as f64+a[0].max(b[0]).min(self.valid[0]as f64)).min((fx+fw)as f64);
        let top=(vy as f64+a[1].min(b[1]).max(0.)).max(fy as f64);
        let bottom=(vy as f64+a[1].max(b[1]).min(self.valid[1]as f64)).min((fy+fh)as f64);
        if right<=left||bottom<=top{return None}
        let x=((left+right)*0.5-fx as f64)/fw as f64;
        let y=((top+bottom)*0.5-fy as f64)/fh as f64;
        // Continuous, shared coordinate basis: global composition position,
        // two Fourier frequencies, actual local footprint and frame aspect.
        // Width and height are only relative scale, never scene identities.
        let pi=std::f64::consts::PI;
        Some([2.*x-1.,2.*y-1.,libm::sin(pi*x),libm::cos(pi*x),libm::sin(pi*y),libm::cos(pi*y),
            libm::sin(2.*pi*x),libm::cos(2.*pi*x),libm::sin(2.*pi*y),libm::cos(2.*pi*y),
            1./(1.+libm::log(fw as f64/(right-left))),1./(1.+libm::log(fh as f64/(bottom-top))),
            libm::tanh(libm::log(fw as f64/fh as f64))].map(|v|v as f32))
    }
}
pub(super) fn position_course(seed:&Value)->Result<bool>{
    let d=Sha256::digest(serde_json::to_vec(seed)?);Ok(d[13]%4!=0)
}
/// Use the actual signed original view, not the current tile's dimensions
/// as a surrogate whole image. Overview's visible aspect-fitted raster is
/// a different coordinate system from native original detail. Padding
/// never becomes a positional teacher, including after exact augmentation.
pub(super) fn training_position(codec:&Value,observed:&Value,orientation:Option<super::orientation::Orientation>)->Result<PositionFrame>{
    let(g,_)=grid(codec)?;
    let v=&observed["window"];
    let triple=|name:&str|->Result<[usize;3]>{Ok(serde_json::from_value(v[name].clone())?)};
    let [c,h,w]=triple("sourceShape")?;let [zero,y,x]=triple("start")?;
    let [vc,vh,vw]=triple("validExtent")?;
    if c!=g.c||vc!=c||zero!=0||[h,w,vh,vw].contains(&0)||vh>g.h||vw>g.w{return Err("E_EVIDENCE: exact original detail position extent".into())}
    let mut position=if observed["nativeWindowPreserved"]==true&&v["coordinateSystem"]=="original-source-index"{
        if x.checked_add(vw).is_none_or(|z|z>w)||y.checked_add(vh).is_none_or(|z|z>h){return Err("E_EVIDENCE: native detail outside original plane".into())}
        PositionFrame::serving([x,y,g.w,g.h],[0,0,w,h],g.f)?
    }else if observed["nativeWindowPreserved"]==false&&observed["artworkScale"]=="overview"&&
        v["coordinateSystem"]=="whole-original-aspect-preserving-projection"&&x==0&&y==0&&
        v["outputCanvas"]==json!([vw,vh])&&observed["nativeMetadata"]["conditioning"]["sourceWindow"]==json!([0,0,w,h])&&
        observed["nativeMetadata"]["conditioning"]["globalOutputGrid"]["canvas"]==json!([vw,vh]){
        PositionFrame::serving([0,0,g.w,g.h],[0,0,vw,vh],g.f)?
    }else{return Err("E_EVIDENCE: exact whole or local original position scope".into())};
    position.orientation=orientation;position.valid=[vw,vh];Ok(position)
}
/// Semantic terms use the same literal direction vocabulary as the main
/// visual model, on separate stable signed feature coordinates. Spatial
/// conditioning applies only to fully exclusive actual apertures; mixed
/// cells remain global. Training and production share this function.
pub(crate) fn semantic_field(width:usize,lh:usize,lw:usize,cues:&[Cue],window:[usize;4],canvas:[usize;2],b:&mut Budget<'_>)->Result<(Value,Value,usize)>{
    let (a,z,n,_)=semantic_field_positioned(width,lh,lw,cues,window,canvas,None,b)?;Ok((a,z,n))
}
pub(crate) fn semantic_field_positioned(width:usize,lh:usize,lw:usize,cues:&[Cue],window:[usize;4],canvas:[usize;2],position:Option<PositionFrame>,b:&mut Budget<'_>)->Result<(Value,Value,usize,Vec<bool>)>{
    let[x,y,w,h]=window;let[cw,ch]=canvas;
    if [width,lh,lw,w,h,cw,ch].contains(&0){return Err("E_SHAPE: actual semantic detail aperture".into())}
    let area=lh.checked_mul(lw).ok_or("E_LIMIT: semantic detail grid")?;let count=area.checked_mul(width).ok_or("E_LIMIT: semantic detail fields")?;
    if(count as u64).checked_mul(24).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: actual semantic detail field".into())}
    let mut terms=BTreeMap::<String,(Vec<(usize,f32)>,Option<[f64;4]>)>::new();
    for cue in cues{
        b.check()?;if cue.bounds.is_some_and(|a|a.iter().any(|v|!v.is_finite()||!(0.0..=1.).contains(v))||a[0]>=a[2]||a[1]>=a[3]){continue}
        let k=format!("{}:{}",cue.term,serde_json::to_string(&cue.bounds)?);if terms.contains_key(&k){continue}
        let mut hash=Sha256::new();hash.update(SEMANTIC_POLICY.as_bytes());hash.update(cue.term.as_bytes());let h=hash.finalize();
        let projection=(0..4).map(|i|{let n=u64::from_le_bytes(h[i*8..i*8+8].try_into().unwrap());((n%width as u64)as usize,if n>>63==0{0.5}else{-0.5})}).collect();
        terms.insert(k,(projection,cue.bounds));
    }
    b.charge((count as u64).checked_mul(4).ok_or("E_LIMIT: semantic detail normalization and transport")?,0)?;
    let mut features=vec![0f32;count];let mut support=vec![0f32;area];let mut active=0usize;
    let mut position_support=if position.is_some(){vec![false;area]}else{Vec::new()};
    let positions=if position.is_some(){
        let mut occupied=BTreeSet::new();
        (0..13).map(|i|{
            let mut h=Sha256::new();h.update(POSITION_POLICY.as_bytes());h.update((i as u64).to_le_bytes());
            let hash=h.finalize();let n=u64::from_le_bytes(hash[..8].try_into().unwrap());
            let mut channel=(n%width as u64)as usize;
            if occupied.len()<width{while !occupied.insert(channel){channel=(channel+1)%width;}}
            (channel,if n>>63==0{1f32}else{-1f32})
        }).collect::<Vec<_>>()
    }else{Vec::new()};
    for j in 0..lh{b.check()?;for i in 0..lw{
        let bounds=[(x as f64+i as f64*w as f64/lw as f64)/cw as f64,(y as f64+j as f64*h as f64/lh as f64)/ch as f64,
            (x as f64+(i+1)as f64*w as f64/lw as f64)/cw as f64,(y as f64+(j+1)as f64*h as f64/lh as f64)/ch as f64];
        let k=j*lw+i;let mut local=Vec::new();let mut n=0usize;
        b.charge((terms.len()as u64).checked_mul(24).ok_or("E_LIMIT: semantic detail cells")?,0)?;
        for (v,scope) in terms.values(){if let Some(a)=scope{
            // An intersecting second aperture (even partial) means this
            // cell must not be given a single Character identity.
            if a[0]<bounds[2]&&a[2]>bounds[0]&&a[1]<bounds[3]&&a[3]>bounds[1]{local.push((v,a));}
        }else{for (p,z) in v{features[*p*area+k]+=*z;}n+=1;}}
        if local.len()==1{let(v,a)=local[0];if a[0]<=bounds[0]&&a[1]<=bounds[1]&&a[2]>=bounds[2]&&a[3]>=bounds[3]{
            for(p,z)in v{features[*p*area+k]+=*z;}n+=1;
        }}
        if let Some(basis)=position.and_then(|scope|scope.basis(j,i)){
            // Existing learned semantic fusion receives a stable new
            // continuous coordinate vector of comparable norm to one cue.
            // No position is added when the actual cell has no source extent.
            b.charge(96,0)?;let norm=libm::sqrt(13.)as f32;
            for (dim,(channel,sign)) in basis.into_iter().zip(&positions){features[*channel*area+k]+=dim*(*sign)/norm;}
            position_support[k]=true;n+=1;
        }
        if n>0{let norm=libm::sqrt(n as f64)as f32;for p in 0..width{features[p*area+k]/=norm;}support[k]=1.;active+=1;}
    }}
    Ok((crate::native_kernels::compact_f32_record(&[1,width,lh,lw],features)?,crate::native_kernels::compact_f32_record(&[1,1,lh,lw],support)?,active,position_support))
}
pub(crate) fn training_semantics(codec:&Value,construction:&Value,whole:bool,local:bool,ordinary_controls:&[String],b:&mut Budget<'_>)->Result<(Value,Value,usize)>{
    let(a,z,n,_)=training_semantics_positioned(codec,construction,whole,local,ordinary_controls,None,b)?;Ok((a,z,n))
}
pub(crate) fn training_semantics_positioned(codec:&Value,construction:&Value,whole:bool,local:bool,ordinary_controls:&[String],position:Option<PositionFrame>,b:&mut Budget<'_>)->Result<(Value,Value,usize,Vec<bool>)>{
    let(g,_)=grid(codec)?;let mut cues=cues(construction,whole,local);
    // Exact measurable whole-image appearance controls work even when no
    // Character/scene attribution is present. The same acquired highband
    // field receives them as independent global appearance cues, not as
    // guessed semantic identities. Existing authored/reviewed cues remain.
    cues.extend(ordinary_controls.iter().map(|term|Cue{term:term.clone(),bounds:None}));
    semantic_field_positioned(semantic_width(g)?,g.lh,g.lw,&cues,[0,0,g.w,g.h],[g.w,g.h],position,b)
}
fn radiance_inputs(g:Grid)->BTreeMap<String,Value>{
    let desc=json!({"shape":[1,3,g.lh,g.lw],"dtype":"f32le"});
    BTreeMap::from([(RADIANCE_ANCHOR.into(),desc.clone()),(RADIANCE_LINEAR.into(),desc)])
}
/// Teacher-only actual endpoint decode in signed RGB phase space. The
/// pooled source's encoded mean is an original-bound teacher operand, not
/// an additional serving input. Convert the predicted subcell colours to
/// linear light and compare jointly coupled luminance and opponent contrast.
fn radiance_suffix(g:Grid,velocity:&str,start:usize)->Result<(Vec<Value>,String)>{
    let mut rows=Vec::new();let mut add=|op:&str,args:Vec<String>,shape:Value,attrs:Value|->Result<String>{
        owned_inference::extent(&owned_inference::integers(&shape)?)?;
        let id=edge(start+rows.len());rows.push(json!({"id":id,"op":op,"inputs":args,"shape":shape,"attrs":attrs}));Ok(id)
    };
    let phase=g.phase()*g.phase();let state=json!(g.state()?);let single=json!([1,phase,g.lh,g.lw]);
    let tiled=json!([1,3,phase,g.lh,g.lw]);let anchors=json!([1,3,1,g.lh,g.lw]);
    let one=add("constant",vec![],json!([1]),json!({"shape":[1],"values":[1.0]}))?;
    let remaining=add("sub",vec![one,TIME.into()],json!([1]),json!({}))?;
    let remaining=add("reshape",vec![remaining],json!([1,1,1,1]),json!({"shape":[1,1,1,1]}))?;
    let delta=add("mul",vec![remaining,velocity.into()],state.clone(),json!({}))?;
    let endpoint=add("add",vec![STATE.into(),delta],state.clone(),json!({}))?;
    let mean=add("reshape",vec![RADIANCE_ANCHOR.into()],anchors.clone(),json!({"shape":anchors}))?;
    let mean=add("expand",vec![mean],tiled.clone(),json!({"shape":tiled}))?;
    let mean=add("reshape",vec![mean],state.clone(),json!({"shape":state}))?;
    let rgb=add("add",vec![endpoint,mean],state.clone(),json!({}))?;
    let rgb=add("add",vec![rgb],state.clone(),json!({"scalar":1.0}))?;
    let rgb=add("mul",vec![rgb],state.clone(),json!({"scalar":0.5}))?;
    let unit=add("clamp",vec![rgb],state.clone(),json!({"min":0.0,"max":1.0}))?;
    let low=add("div",vec![unit.clone()],state.clone(),json!({"scalar":12.92}))?;
    let high=add("add",vec![unit.clone()],state.clone(),json!({"scalar":0.055}))?;
    let high=add("div",vec![high],state.clone(),json!({"scalar":1.055}))?;
    let high=add("log",vec![high],state.clone(),json!({}))?;
    let high=add("mul",vec![high],state.clone(),json!({"scalar":2.4}))?;
    let high=add("exp",vec![high],state.clone(),json!({}))?;
    let select=add("sub",vec![unit],state.clone(),json!({"scalar":0.04045}))?;
    let select=add("relu",vec![select],state.clone(),json!({}))?;
    let select=add("not_equal",vec![select],state.clone(),json!({"scalar":0.0}))?;
    let diff=add("sub",vec![high,low.clone()],state.clone(),json!({}))?;
    let diff=add("mul",vec![diff,select],state.clone(),json!({}))?;
    let linear=add("add",vec![low,diff],state.clone(),json!({}))?;
    let mean=add("reshape",vec![RADIANCE_LINEAR.into()],anchors.clone(),json!({"shape":anchors}))?;
    let mean=add("expand",vec![mean],tiled.clone(),json!({"shape":tiled}))?;
    let mean=add("reshape",vec![mean],state.clone(),json!({"shape":state}))?;
    let x=add("sub",vec![linear,mean],state.clone(),json!({}))?;
    let r=add("slice",vec![x.clone()],single.clone(),json!({"shape":single,"start":[0,0,0,0]}))?;
    let z=add("slice",vec![x.clone()],single.clone(),json!({"shape":single,"start":[0,phase,0,0]}))?;
    let bl=add("slice",vec![x],single.clone(),json!({"shape":single,"start":[0,phase*2,0,0]}))?;
    let rg=add("sub",vec![r.clone(),z.clone()],single.clone(),json!({}))?;
    let bg=add("sub",vec![bl.clone(),z.clone()],single.clone(),json!({}))?;
    let r=add("mul",vec![r],single.clone(),json!({"scalar":0.2126}))?;
    let z=add("mul",vec![z],single.clone(),json!({"scalar":0.7152}))?;
    let bl=add("mul",vec![bl],single.clone(),json!({"scalar":0.0722}))?;
    let y=add("add",vec![r,z],single.clone(),json!({}))?;
    let y=add("add",vec![y,bl],single,json!({}))?;
    let out=add("concat",vec![y,rg,bg],state,json!({"axis":1}))?;
    Ok((rows,out))
}
fn radiance_objective()->Value{json!({"kind":"l1","output":RADIANCE_OUTPUT,"target":RADIANCE_TARGET,"validity":RADIANCE_VALID,"weight":0.25})}

fn objective()->Value{json!({"kind":"mse","output":OUTPUT,"target":TARGET,"validity":VALIDITY,"weight":1.0})}
pub(crate) fn verify_tail(p:&Value,g:&Value,start:usize,b:&mut Budget<'_>)->Result<()>{
    let rs=rows(g)?;let params=g["parameters"].as_object().ok_or("E_MODEL: actual independent detail roster")?;
    if !enabled(p){if rs.len()!=start||g["outputs"].get(OUTPUT).is_some()||g["inputs"].get(STATE).is_some()||g["inputs"].get(TIME).is_some()||g["inputs"].get(CONDITION_GAIN).is_some()||g["inputs"].get(SEMANTIC).is_some()||g["inputs"].get(SEMANTIC_SUPPORT).is_some()||g["inputs"].get(RADIANCE_ANCHOR).is_some()||g["inputs"].get(RADIANCE_LINEAR).is_some()||g["outputs"].get(RADIANCE_OUTPUT).is_some()||params.keys().any(|v|v.starts_with(PREFIX)){return Err("E_MODEL: undeclared independent detail flow".into());}return Ok(());}
    let(layout,latent)=grid(g)?;let (mut nodes,mut out)=curriculum_branch(layout,&latent,start,robust(p),b)?;let mut names=declarations(layout)?;
    if semantic(p){let hidden=nodes[nodes.len()-2]["id"].as_str().unwrap();let (tail,last)=semantic_branch(layout,hidden,&out,start+nodes.len(),b)?;nodes.extend(tail);out=last;names.extend(semantic_declarations(layout)?);}
    if radiance_enabled(p){
        let (teacher,last)=radiance_suffix(layout,&out,start+nodes.len())?;for _ in &teacher{b.branch()?;}nodes.extend(teacher);
        if g["outputs"][RADIANCE_OUTPUT]!=last{return Err("E_MODEL: exact actual highband radiance endpoint".into())}
    }else if g["outputs"].get(RADIANCE_OUTPUT).is_some(){return Err("E_MODEL: undeclared highband radiance endpoint".into())}
    if radiance_inputs(layout).iter().any(|(k,v)|if radiance_enabled(p){g["inputs"][k]!=*v}else{g["inputs"].get(k).is_some()}){return Err("E_MODEL: exact actual highband radiance anchors".into())}
    let semantic_ports=semantic_inputs(layout)?;
    if semantic_ports.iter().any(|(k,v)|if semantic(p){g["inputs"][k]!=*v}else{g["inputs"].get(k).is_some()}){return Err("E_MODEL: exact semantic detail inputs".into());}
    if rs.get(start..)!=Some(nodes.as_slice())||g["outputs"][OUTPUT]!=out||inputs(layout)?.iter().any(|(k,v)|g["inputs"][k]!=*v)||
        (if robust(p){g["inputs"][CONDITION_GAIN]!=gain_input()}else{g["inputs"].get(CONDITION_GAIN).is_some()})||
        names.iter().any(|(k,d)|params.get(k)!=Some(&desc(k,d)))||params.keys().any(|v|v.starts_with(PREFIX)&&!names.contains_key(v)){
        return Err("E_MODEL: exact independent acquired detail field".into());
    }Ok(())
}
pub(crate) fn verify(a:&Value)->Result<()>{
    let p=&a["source"]["imageProfile"];let params=a["parameters"].as_object().ok_or("E_MODEL: independent detail parameter catalog")?;
    if enabled(p)&&!super::latent_detail::enabled(p){return Err("E_MODEL: independent detail acquisition preserves original codec detail".into());}
    let mut names=if enabled(p){declarations(grid(&a["programs"]["codec"])?.0)?}else{BTreeMap::new()};
    if semantic(p){names.extend(semantic_declarations(grid(&a["programs"]["codec"])?.0)?);}
    if names.iter().any(|(k,d)|params.get(k)!=Some(d)||a["source"]["parameterNames"][k]!=k.strip_prefix("parameter/").unwrap())||
        params.keys().any(|k|k.starts_with(PREFIX)&&!names.contains_key(k)){return Err("E_MODEL: actual independent detail learned slots".into());}Ok(())
}
pub(crate) fn verify_objectives(p:&Value,stage:&Value)->Result<()>{
    let rows=stage["objectives"].as_array().ok_or("E_MODEL: actual detail flow curriculum")?;
    let count=rows.iter().filter(|r|r["output"]==OUTPUT||r["target"]==format!("/{TARGET}")||r["validity"]==format!("/{VALIDITY}")).count();
    if !enabled(p){if count!=0||stage["inputs"].get(STATE).is_some()||stage["inputs"].get(TIME).is_some(){return Err("E_MODEL: undeclared independent detail teaching".into());}return Ok(());}
    let mut o=objective();o["target"]=json!(format!("/{TARGET}"));o["validity"]=json!(format!("/{VALIDITY}"));
    if [SEMANTIC,SEMANTIC_SUPPORT].iter().any(|k|if semantic(p){stage["inputs"][*k]!=format!("/{k}")}else{stage["inputs"].get(*k).is_some()}){return Err("E_MODEL: actual semantic detail teacher mapping".into());}
    let mut r=radiance_objective();r["target"]=json!(format!("/{RADIANCE_TARGET}"));r["validity"]=json!(format!("/{RADIANCE_VALID}"));
    if [RADIANCE_ANCHOR,RADIANCE_LINEAR].iter().any(|k|if radiance_enabled(p){stage["inputs"][*k]!=format!("/{k}")}else{stage["inputs"].get(*k).is_some()})||
        rows.iter().filter(|v|v["output"]==RADIANCE_OUTPUT).count()!=usize::from(radiance_enabled(p))||
        radiance_enabled(p)&&!rows.contains(&r){return Err("E_MODEL: exact highband radiance objective".into());}
    if count!=1||!rows.contains(&o)||stage["inputs"][STATE]!=format!("/{STATE}")||stage["inputs"][TIME]!=format!("/{TIME}")||
        (if robust(p){stage["inputs"][CONDITION_GAIN]!=format!("/{CONDITION_GAIN}")}else{stage["inputs"].get(CONDITION_GAIN).is_some()}){
        return Err("E_MODEL: exact original independent highband targets".into());}Ok(())
}
pub(crate) fn serving_cut(g:&Value)->Result<(usize,usize,String,String)>{
    let(_,original)=grid(g)?;let rs=rows(g)?;
    let start=rs.iter().position(|r|r["op"]=="reshape"&&r["inputs"]==json!([TIME])).ok_or("E_MODEL: exact independent detail clock cut")?;
    let latent=if g["inputs"].get(CONDITION_GAIN).is_some(){
        // The exact verified teacher prefix is not published as a serving
        // operator. Direct generated latent occupies the same condition port.
        let input=rs.get(start+2).filter(|r|r["op"]=="concat"&&r["inputs"][0]==STATE).and_then(|r|r["inputs"][1].as_str()).ok_or("E_MODEL: exact robustness conditioning cut")?;
        if start==0||rs[start-1]["id"]!=input{return Err("E_MODEL: exact detached conditional intervention".into())}input.to_owned()
    }else{original};
    let output=g["outputs"][OUTPUT].as_str().ok_or("E_MODEL: actual independent detail velocity")?.to_owned();
    let end=rs.iter().position(|r|r["id"]==output).ok_or("E_MODEL: exact independent detail output")?+1;
    Ok((start,end,latent,output))
}
pub(crate) fn teacher_input(g:&Value,name:&str,d:&Value)->Result<bool>{
    if !matches!(name,STATE|TIME|CONDITION_GAIN|SEMANTIC|SEMANTIC_SUPPORT|RADIANCE_ANCHOR|RADIANCE_LINEAR)||g["outputs"].get(OUTPUT).is_none(){return Ok(false);}
    if name==CONDITION_GAIN{return Ok(d==&gain_input());}
    if matches!(name,SEMANTIC|SEMANTIC_SUPPORT){return Ok(semantic_inputs(grid(g)?.0)?.get(name)==Some(d));}
    if matches!(name,RADIANCE_ANCHOR|RADIANCE_LINEAR){return Ok(radiance_inputs(grid(g)?.0).get(name)==Some(d));}
    let expected=inputs(grid(g)?.0)?;Ok(expected.get(name)==Some(d))
}
pub(crate) fn construct(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let a=&old["architecture"];let p=&a["source"]["imageProfile"];
    if !matches!(a["profile"].as_str(),Some("E01"|"E02"))||!super::latent_detail::enabled(p)||p["corpusFlowProjection"]["selfSupervision"].get("independentDetailFlow").is_some(){return Ok(None);}
    verify(a)?;crate::native_session::verify_artwork_corpus_heads(a,b)?;
    let codec=&a["programs"]["codec"];let(g,latent)=grid(codec)?;let(nodes,out)=branch(g,&latent,rows(codec)?.len(),b)?;
    let bytes=crate::native_program::value_bytes(old,b.limits.memory_bytes,0)?;
    if bytes.checked_mul(4).and_then(|v|v.checked_add(65536)).is_none_or(|v|v>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: exact independent highband metadata".into());}
    let mut next=old.clone();let a=&mut next["architecture"];let id=a["profile"].as_str().ok_or("E_MODEL: actual detail profile")?.to_owned();
    for(k,d)in declarations(g)?{
        if a["parameters"].get(&k).is_some(){return Err("E_CONFLICT: independent detail slot identity".into());}
        a["parameters"][&k]=d.clone();a["source"]["parameterNames"][&k]=json!(k.strip_prefix("parameter/").unwrap());
        a["programs"]["codec"]["parameters"][&k]=desc(&k,&d);
    }
    for(k,d)in inputs(g)?{
        a["programs"]["codec"]["inputs"][&k]=d;let mut boundary=a["boundaries"]["codec"]["inputs"]["media"].clone();
        boundary["semantic_id"]=json!(format!("asterion:{id}/{k}"));a["boundaries"]["codec"]["inputs"][&k]=boundary;
    }
    let codec=&mut a["programs"]["codec"];codec["nodes"].as_array_mut().ok_or("E_MODEL: actual detail codec")?.extend(nodes);codec["outputs"][OUTPUT]=json!(out);
    let mut port=a["boundaries"]["codec"]["outputs"]["reconstruction"].clone();port["semantic_id"]=json!(format!("asterion:{id}/{OUTPUT}"));a["boundaries"]["codec"]["outputs"][OUTPUT]=port;
    a["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["independentDetailFlow"]=json!(POLICY);
    a["limits"]=super::packed_growth::exact_resource_limits(a,&a["source"]["imageProfile"]["architectureLimits"],b)?;
    let stage=next["acquisition"]["stages"].as_array_mut().and_then(|v|v.iter_mut().find(|r|r["entry"]=="codec")).ok_or("E_MODEL: actual detail course")?;
    stage["inputs"][STATE]=json!(STATE);stage["inputs"][TIME]=json!(TIME);stage["objectives"].as_array_mut().ok_or("E_MODEL: actual detail objective")?.push(objective());
    verify(&next["architecture"])?;crate::native_session::verify_artwork_corpus_heads(&next["architecture"],b)?;Ok(Some(next))
}
pub(crate) fn exact_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    if construct(old,b)?.as_ref()!=Some(new){return Err("E_INCOMPATIBLE: independent detail evolution modified inherited weight or objective".into());}
    Ok(declarations(grid(&new["architecture"]["programs"]["codec"])?.0)?.into_keys().collect())
}
pub(crate) fn capacity(old:&Value,b:&mut Budget<'_>)->Result<Value>{
    let codec=&old["architecture"]["programs"]["codec"];let(g,l)=grid(codec)?;
    let elems=|v:&Value|->Result<u64>{Ok(u64::try_from(owned_inference::extent(&owned_inference::integers(v)?)?)?)};
    let learned=declarations(g)?.values().try_fold(0u64,|s,d|->Result<u64>{Ok(s.checked_add(elems(&d["shape"])?).ok_or("E_LIMIT: detail field weights")?)})?;
    let (nodes,_)=branch(g,&l,rows(codec)?.len(),b)?;
    let mut total=0u64;let mut largest=0u64;for r in nodes{let n=elems(&r["shape"])?;total=total.checked_add(n).ok_or("E_LIMIT: detail field activations")?;largest=largest.max(n);}
    let state=owned_inference::extent(&g.state()?)? as u64;
    Ok(json!({"schema":POLICY,"identity":ID,"stateShape":g.state()?,"pixelCell":g.f,"subcell":g.sub,"newParameters":learned,"masterAndAdamBytes":learned.checked_mul(20).ok_or("E_LIMIT: detail field durable bytes")?,
        "retainedAndRollbackBytes":learned.checked_mul(40).ok_or("E_LIMIT: detail field rollback")?,"sumOfNewNodeF32Bytes":total.checked_mul(4).ok_or("E_LIMIT: detail field activation")?,
        "largestNewNodeF32Bytes":largest.checked_mul(4).ok_or("E_LIMIT: detail field tensor")?,"newForwardDenseMultiplyAccumulates":u64::try_from(g.lh as u128*g.lw as u128*learned as u128)?,
        "derivedStateTargetSupportBytes":state.checked_mul(24).ok_or("E_LIMIT: exact prepared detail field")?,"fullTrainingWorkspaceMeasured":false,"qualityVerified":false}))
}
pub(crate) fn construct_robust(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let a=&old["architecture"];let p=&a["source"]["imageProfile"];
    if !enabled(p)||p["corpusFlowProjection"]["selfSupervision"].get("detailConditionCourse").is_some(){return Ok(None)}
    verify(a)?;crate::native_session::verify_artwork_corpus_heads(a,b)?;
    let codec=&a["programs"]["codec"];let(g,latent)=grid(codec)?;let(start,_,_,_)=serving_cut(codec)?;
    let (nodes,out)=curriculum_branch(g,&latent,start,true,b)?;
    let mut next=old.clone();let a=&mut next["architecture"];let id=a["profile"].as_str().ok_or("E_MODEL: actual image detail profile")?.to_owned();
    let codec=&mut a["programs"]["codec"];let rows=codec["nodes"].as_array_mut().ok_or("E_MODEL: actual detail codec")?;
    rows.truncate(start);rows.extend(nodes);codec["outputs"][OUTPUT]=json!(out);codec["inputs"][CONDITION_GAIN]=gain_input();
    let mut boundary=a["boundaries"]["codec"]["inputs"]["media"].clone();boundary["semantic_id"]=json!(format!("asterion:{id}/{CONDITION_GAIN}"));a["boundaries"]["codec"]["inputs"][CONDITION_GAIN]=boundary;
    a["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["detailConditionCourse"]=json!(CONDITION_POLICY);
    a["limits"]=super::packed_growth::exact_resource_limits(a,&a["source"]["imageProfile"]["architectureLimits"],b)?;
    let stage=next["acquisition"]["stages"].as_array_mut().and_then(|v|v.iter_mut().find(|r|r["entry"]=="codec")).ok_or("E_MODEL: actual detail course")?;
    stage["inputs"][CONDITION_GAIN]=json!(CONDITION_GAIN);
    verify(&next["architecture"])?;crate::native_session::verify_artwork_corpus_heads(&next["architecture"],b)?;Ok(Some(next))
}
pub(crate) fn exact_robust_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    if construct_robust(old,b)?.as_ref()!=Some(new){return Err("E_INCOMPATIBLE: exact highband condition course migration".into());}Ok(BTreeSet::new())
}
pub(crate) fn robust_capacity(old:&Value,b:&mut Budget<'_>)->Result<Value>{
    let codec=&old["architecture"]["programs"]["codec"];let(g,latent)=grid(codec)?;
    let(rows,_)=condition(g,&latent,0,b)?;
    let(mut bytes,mut largest)=(0u64,0u64);for row in rows{let size=(owned_inference::extent(&owned_inference::integers(&row["shape"])?)?as u64).checked_mul(4).ok_or("E_LIMIT: detail condition workspace")?;bytes=bytes.checked_add(size).ok_or("E_LIMIT: coarse condition activations")?;largest=largest.max(size);}
    Ok(json!({"schema":CONDITION_POLICY,"newParameters":0,"masterAndAdamBytes":0,"retainedAndRollbackBytes":0,"sumOfNewNodeF32Bytes":bytes,"largestNewNodeF32Bytes":largest,
        "newForwardDenseMultiplyAccumulates":0,"derivedStateTargetSupportBytes":4,"qualityVerified":false}))
}

pub(crate) fn construct_semantic(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let a=&old["architecture"];let p=&a["source"]["imageProfile"];
    if !robust(p)||p["corpusFlowProjection"]["selfSupervision"].get("detailSemanticCondition").is_some(){return Ok(None)}
    verify(a)?;crate::native_session::verify_artwork_corpus_heads(a,b)?;
    let codec=&a["programs"]["codec"];let(g,_)=grid(codec)?;let(_,end,_,base)=serving_cut(codec)?;
    let hidden=rows(codec)?[end-2]["id"].as_str().ok_or("E_MODEL: inherited detail hidden state")?;
    let(mut nodes,out)=semantic_branch(g,hidden,&base,end,b)?;
    let radiance=if radiance_enabled(p){let (teacher,last)=radiance_suffix(g,&out,end+nodes.len())?;nodes.extend(teacher);Some(last)}else{None};
    let mut next=old.clone();let a=&mut next["architecture"];let id=a["profile"].as_str().ok_or("E_MODEL: actual visual profile")?.to_owned();
    for(k,d)in semantic_declarations(g)?{a["parameters"][&k]=d.clone();a["source"]["parameterNames"][&k]=json!(k.strip_prefix("parameter/").unwrap());a["programs"]["codec"]["parameters"][&k]=desc(&k,&d);}
    for(k,d)in semantic_inputs(g)?{a["programs"]["codec"]["inputs"][&k]=d;let mut boundary=a["boundaries"]["codec"]["inputs"]["media"].clone();boundary["semantic_id"]=json!(format!("asterion:{id}/{k}"));a["boundaries"]["codec"]["inputs"][&k]=boundary;}
    let rows=a["programs"]["codec"]["nodes"].as_array_mut().ok_or("E_MODEL: actual detail semantic codec")?;rows.truncate(end);rows.extend(nodes);
    if let Some(last)=radiance{a["programs"]["codec"]["outputs"][RADIANCE_OUTPUT]=json!(last);}
    a["programs"]["codec"]["outputs"][OUTPUT]=json!(out);
    a["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["detailSemanticCondition"]=json!(SEMANTIC_POLICY);
    a["limits"]=super::packed_growth::exact_resource_limits(a,&a["source"]["imageProfile"]["architectureLimits"],b)?;
    let stage=next["acquisition"]["stages"].as_array_mut().and_then(|v|v.iter_mut().find(|r|r["entry"]=="codec")).ok_or("E_MODEL: actual semantic detail course")?;
    stage["inputs"][SEMANTIC]=json!(SEMANTIC);stage["inputs"][SEMANTIC_SUPPORT]=json!(SEMANTIC_SUPPORT);
    verify(&next["architecture"])?;crate::native_session::verify_artwork_corpus_heads(&next["architecture"],b)?;Ok(Some(next))
}
pub(crate) fn exact_semantic_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    if construct_semantic(old,b)?.as_ref()!=Some(new){return Err("E_INCOMPATIBLE: exact semantic highband successor".into())}
    Ok(semantic_declarations(grid(&new["architecture"]["programs"]["codec"])?.0)?.into_keys().collect())
}
pub(crate) fn semantic_capacity(old:&Value,b:&mut Budget<'_>)->Result<Value>{
    let codec=&old["architecture"]["programs"]["codec"];let(g,_)=grid(codec)?;
    let(nodes,_)=semantic_branch(g,"hidden","base",0,b)?;let mut bytes=0u64;let mut largest=0u64;
    for r in nodes{let size=owned_inference::extent(&owned_inference::integers(&r["shape"])?)?as u64*4;bytes=bytes.checked_add(size).ok_or("E_LIMIT: semantic detail activations")?;largest=largest.max(size);}
    let params=semantic_declarations(g)?.values().try_fold(0u64,|n,d|->Result<u64>{Ok(n.checked_add(owned_inference::extent(&owned_inference::integers(&d["shape"])?)?as u64).ok_or("E_LIMIT: semantic learned slots")?)})?;
    let area=g.lh as u64*g.lw as u64;
    Ok(json!({"schema":SEMANTIC_POLICY,"newParameters":params,"masterAndAdamBytes":params*20,"retainedAndRollbackBytes":params*40,
        "sumOfNewNodeF32Bytes":bytes,"largestNewNodeF32Bytes":largest,"newForwardDenseMultiplyAccumulates":params*area,
        "derivedStateTargetSupportBytes":(semantic_width(g)?as u64+1)*area*8,"qualityVerified":false}))
}

pub(crate) fn construct_position(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let a=&old["architecture"];let p=&a["source"]["imageProfile"];
    if !semantic(p)||p["corpusFlowProjection"]["selfSupervision"].get("detailGlobalCoordinates").is_some(){return Ok(None)}
    verify(a)?;crate::native_session::verify_artwork_corpus_heads(a,b)?;
    let size=crate::native_program::value_bytes(old,b.limits.memory_bytes,0)?;
    if size.checked_mul(3).and_then(|n|n.checked_add(65536)).is_none_or(|n|n>b.limits.memory_bytes){return Err("E_RESOURCE_EXHAUSTED: exact global detail coordinate curriculum".into())}
    let mut next=old.clone();
    next["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["detailGlobalCoordinates"]=json!(POSITION_POLICY);
    Ok(Some(next))
}
pub(crate) fn exact_position_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    if construct_position(old,b)?.as_ref()!=Some(new){return Err("E_INCOMPATIBLE: global detail coordinate course changed acquired graph".into())}
    Ok(BTreeSet::new())
}

pub(crate) fn construct_radiance(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let a=&old["architecture"];let p=&a["source"]["imageProfile"];
    if !robust(p)||p["corpusFlowProjection"]["selfSupervision"].get("detailRadianceEndpoint").is_some(){return Ok(None)}
    verify(a)?;crate::native_session::verify_artwork_corpus_heads(a,b)?;
    let codec=&a["programs"]["codec"];let(g,_)=grid(codec)?;let(_,end,_,velocity)=serving_cut(codec)?;
    let(nodes,out)=radiance_suffix(g,&velocity,end)?;for _ in &nodes{b.branch()?;}
    let mut next=old.clone();let a=&mut next["architecture"];let id=a["profile"].as_str().ok_or("E_MODEL: actual detail profile")?.to_owned();
    for(k,d)in radiance_inputs(g){a["programs"]["codec"]["inputs"][&k]=d;let mut boundary=a["boundaries"]["codec"]["inputs"]["media"].clone();boundary["semantic_id"]=json!(format!("asterion:{id}/{k}"));a["boundaries"]["codec"]["inputs"][&k]=boundary;}
    a["programs"]["codec"]["nodes"].as_array_mut().ok_or("E_MODEL: actual detail radiance graph")?.extend(nodes);
    a["programs"]["codec"]["outputs"][RADIANCE_OUTPUT]=json!(out);
    let mut port=a["boundaries"]["codec"]["outputs"][OUTPUT].clone();port["semantic_id"]=json!(format!("asterion:{id}/{RADIANCE_OUTPUT}"));a["boundaries"]["codec"]["outputs"][RADIANCE_OUTPUT]=port;
    a["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["detailRadianceEndpoint"]=json!(RADIANCE_POLICY);
    a["limits"]=super::packed_growth::exact_resource_limits(a,&a["source"]["imageProfile"]["architectureLimits"],b)?;
    let stage=next["acquisition"]["stages"].as_array_mut().and_then(|v|v.iter_mut().find(|r|r["entry"]=="codec")).ok_or("E_MODEL: actual radiance detail course")?;
    stage["inputs"][RADIANCE_ANCHOR]=json!(RADIANCE_ANCHOR);stage["inputs"][RADIANCE_LINEAR]=json!(RADIANCE_LINEAR);
    stage["objectives"].as_array_mut().ok_or("E_MODEL: actual detail radiance objective")?.push(radiance_objective());
    verify(&next["architecture"])?;crate::native_session::verify_artwork_corpus_heads(&next["architecture"],b)?;Ok(Some(next))
}
pub(crate) fn exact_radiance_successor(old:&Value,new:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    if construct_radiance(old,b)?.as_ref()!=Some(new){return Err("E_INCOMPATIBLE: exact original detail radiance migration".into());}Ok(BTreeSet::new())
}
pub(crate) fn radiance_capacity(old:&Value,b:&mut Budget<'_>)->Result<Value>{
    let codec=&old["architecture"]["programs"]["codec"];let(g,_)=grid(codec)?;let(rows,_)=radiance_suffix(g,"velocity",0)?;
    let(mut bytes,mut largest)=(0u64,0u64);for row in rows{b.branch()?;let size=(owned_inference::extent(&owned_inference::integers(&row["shape"])?)?as u64)*4;bytes=bytes.checked_add(size).ok_or("E_LIMIT: highband radiance work")?;largest=largest.max(size);}
    let target=(owned_inference::extent(&g.state()?)?as u64).checked_mul(2).and_then(|v|v.checked_add((g.lh as u64).checked_mul(g.lw as u64)?.checked_mul(6)?)).and_then(|v|v.checked_mul(8)).ok_or("E_LIMIT: highband radiance target transport")?;
    Ok(json!({"schema":RADIANCE_POLICY,"newParameters":0,"masterAndAdamBytes":0,"retainedAndRollbackBytes":0,"sumOfNewNodeF32Bytes":bytes,
        "largestNewNodeF32Bytes":largest,"newForwardDenseMultiplyAccumulates":0,"derivedStateTargetSupportBytes":target,"qualityVerified":false}))
}
/// Native source support for independent high-band losses. Alpha remains
/// a valid original observation even when no RGB pixel is visible.
pub(crate) fn visible_source(sample:&Value)->Result<bool>{
    let receipt=&sample["artworkIndependentDetailObservation"];
    if receipt["schema"]!=POLICY||receipt["generatedTeacher"]!=false||receipt["allObservedSubcellPixelsUsed"]!=true{
        return Err("E_EVIDENCE: actual independent original detail support".into());
    }
    let count=receipt["actualVisibleHighbandSamples"].as_u64().ok_or("E_EVIDENCE: actual original highband sample count")?;
    if count>0{return Ok(true)}
    // The exceptional zero-support path validates the actual source-derived
    // tensor, not just a metadata flag. Ordinary nonempty windows do not
    // incur another large tensor decode.
    let weights=crate::native_kernels::tensor_for(&sample["fields"][VALIDITY],&Value::Null)?;
    if weights.values.iter().any(|v|*v!=0.){return Err("E_EVIDENCE: claimed absent highband support disagrees with original samples".into())}
    if let Some(record)=sample["fields"].get(RADIANCE_VALID){
        let weights=crate::native_kernels::tensor_for(record,&Value::Null)?;
        if weights.values.iter().any(|v|*v!=0.){return Err("E_EVIDENCE: highband radiance cannot observe unsupported original RGB".into())}
    }
    Ok(false)
}
pub(crate) fn highband_slot(name:&str)->bool{
    matches!(name.strip_prefix(PREFIX),Some("lift.weight"|"horizontal.weight"|"vertical.weight"|"project.weight"))||semantic_slot(name)
}
/// Remove just the exact independent highband course from an admitted
/// checked graph for an empty RGB aperture. Preserve all earlier codec,
/// alpha, texture and spatial losses; this is never a published architecture.
pub(crate) fn without_highband(graph:&Value,stage:&Value)->Result<(Value,Value)>{
    let rows=rows(graph)?;let(clock,_,_,_)=serving_cut(graph)?;
    let(_,latent)=grid(graph)?;
    let start=if graph["inputs"].get(CONDITION_GAIN).is_some(){
        rows[..clock].iter().rposition(|r|r["op"]=="pad"&&r["inputs"]==json!([latent]))
            .ok_or("E_MODEL: actual original detail conditioning prefix")?
    }else{clock};
    let output_roster=graph["outputs"].as_object().ok_or("E_MODEL: actual detail codec outputs")?;
    // No other output may depend on a removed suffix. All old codec
    // output identities precede the independent teacher course.
    for (port,wire) in output_roster{
        if detail_objective(port){continue;}
        if !rows[..start].iter().any(|r|r["id"]==*wire){return Err("E_MODEL: unrelated acquired output cannot be pruned".into());}
    }
    let mut graph=graph.clone();graph["nodes"].as_array_mut().unwrap().truncate(start);
    graph["outputs"].as_object_mut().unwrap().retain(|k,_|!detail_objective(k));
    let mut stage=stage.clone();stage["objectives"].as_array_mut().ok_or("E_MODEL: actual detail course objectives")?
        .retain(|v|!v["output"].as_str().is_some_and(detail_objective));
    for key in [STATE,TIME,CONDITION_GAIN,SEMANTIC,SEMANTIC_SUPPORT,RADIANCE_ANCHOR,RADIANCE_LINEAR]{
        graph["inputs"].as_object_mut().ok_or("E_MODEL: actual codec input roster")?.remove(key);
        stage["inputs"].as_object_mut().ok_or("E_MODEL: actual codec teaching input roster")?.remove(key);
    }
    graph["parameters"].as_object_mut().ok_or("E_MODEL: actual codec parameter roster")?.retain(|k,_|!highband_slot(k));
    Ok((graph,stage))
}
/// The optional semantic bank is exactly three independently owned slots.
pub(crate) fn semantic_slot(name:&str)->bool{
    matches!(name.strip_prefix(SEMANTIC_PREFIX),Some("lift.weight"|"join.weight"|"project.weight"))
}
fn semantic_names()->BTreeSet<String>{["lift.weight","join.weight","project.weight"].into_iter().map(|name|format!("{SEMANTIC_PREFIX}{name}")).collect()}
/// Exact base projection also applies to checked graphs possessing parameter
/// acquisition aliases. Never drop another learned head or any base node.
pub(crate) fn base_detail_graph(graph:&Value)->Result<Value>{
    let rows=rows(graph)?;let first=rows.iter().position(|row|row["op"]=="conv"&&row["inputs"][1]==format!("{SEMANTIC_PREFIX}lift.weight")).filter(|i|*i>0).ok_or("E_MODEL: exact semantic detail suffix")?;
    let base=rows[first-1]["id"].as_str().ok_or("E_MODEL: actual base highband output")?;
    if rows[first-1]["op"]!="conv"||rows[first-1]["inputs"][1]!=format!("{PREFIX}project.weight")||rows.get(first+8).is_none_or(|r|r["op"]!="add"||r["inputs"][0]!=base||graph["outputs"][OUTPUT]!=r["id"]){
        return Err("E_MODEL: unrelated graph suffix is not optional semantic detail".into());
    }
    let names=graph["parameters"].as_object().ok_or("E_MODEL: actual detail parameter book")?.keys().filter(|name|semantic_slot(name)).cloned().collect::<BTreeSet<_>>();
    if names!=semantic_names(){return Err("E_MODEL: exact optional semantic detail slots".into())}
    let mut out=graph.clone();out["nodes"].as_array_mut().unwrap().truncate(first);out["outputs"][OUTPUT]=json!(base);
    if graph["outputs"].get(RADIANCE_OUTPUT).is_some(){
        let(g,_)=grid(graph)?;let(original,expected)=radiance_suffix(g,rows[first+8]["id"].as_str().unwrap(),first+9)?;
        if rows.get(first+9..)!=Some(original.as_slice())||graph["outputs"][RADIANCE_OUTPUT]!=expected{return Err("E_MODEL: exact teacher suffix after optional semantic branch".into())}
        let(teacher,last)=radiance_suffix(g,base,first)?;out["nodes"].as_array_mut().unwrap().extend(teacher);out["outputs"][RADIANCE_OUTPUT]=json!(last);
    }else if rows.len()!=first+9{return Err("E_MODEL: unregistered suffix after optional semantic branch".into())}

    for key in [SEMANTIC,SEMANTIC_SUPPORT]{out["inputs"].as_object_mut().ok_or("E_MODEL: actual detail graph inputs")?.remove(key);}
    for name in names{out["parameters"].as_object_mut().unwrap().remove(&name);}
    Ok(out)
}
pub(crate) fn base_detail_stage(stage:&Value)->Result<Value>{
    let mut out=stage.clone();let inputs=out["inputs"].as_object_mut().ok_or("E_MODEL: actual detail stage")?;
    for k in [SEMANTIC,SEMANTIC_SUPPORT]{inputs.remove(k).ok_or("E_MODEL: actual semantic detail stage port")?;}
    Ok(out)
}
/// The exact observation is derived from authenticated originals, not caller
/// labels or synthetic target. The sample digest must actually be present in
/// every selected semantic parameter's acquired update lineage.
pub(crate) fn source_cells(sample:&Value)->Result<u64>{
    let proof=&sample["artworkIndependentDetailObservation"];
    let semantic=&proof["semanticCondition"];
    if proof["schema"]!=POLICY||semantic["schema"]!=SEMANTIC_POLICY||semantic["originalTargetUnchanged"]!=true||
        proof["generatedTeacher"]!=false{return Err("E_EVIDENCE: exact original semantic detail observation".into());}
    let n=semantic["actualSourceCellsWithContext"].as_u64().ok_or("E_EVIDENCE: actual semantic detail source extent")?;
    let support=crate::native_kernels::tensor_for(&sample["fields"][SEMANTIC_SUPPORT],&Value::Null)?;
    if support.values.iter().any(|v|!matches!(*v,0.|1.))||support.values.iter().filter(|v|**v==1.).count() as u64!=n{return Err("E_EVIDENCE: semantic detail source support disagrees with actual cells".into());}
    Ok(n)
}
fn actor_proof(sample:&Value,checkpoint:&Value)->bool{
    let rows=&checkpoint["parameters"];
    semantic_names().iter().all(|name|{let row=&rows[name];
        row["step"].as_u64().is_some_and(|n|n>0)&&row["acquisition"]["updates"]==row["step"]&&
        row["acquisition"]["objectives"].as_array().is_some_and(|r|!r.is_empty())&&
        row["acquisition"]["evidence"].as_array().is_some_and(|r|r.contains(sample))})
}
pub(crate) fn actual_teacher(sample:&Value,graph:&str,step:u64,checkpoint:&Value)->Result<Option<Value>>{
    if graph!="codec"||sample["artworkIndependentDetailObservation"]["semanticCondition"]["schema"]!=SEMANTIC_POLICY||source_cells(sample)?==0||
        !actor_proof(&sample["sampleDigest"],checkpoint){return Ok(None)}
    let proof=&sample["artworkIndependentDetailObservation"];
    Ok(Some(json!({"schema":SEMANTIC_POLICY,"sampleDigest":sample["sampleDigest"],"originalSha256":proof["originalSha256"],
        "teacherDigest":crate::operative::digest("actual-source-semantic-highband-teacher/1",&proof["semanticCondition"])?,
        "actualSourceCellsWithContext":source_cells(sample)?,"step":step})))
}
pub(crate) fn eligible(current:&Value,retained:&Value,checkpoint:&Value)->Option<Value>{
    [current,retained].into_iter().find(|proof|proof["schema"]==SEMANTIC_POLICY&&proof["actualSourceCellsWithContext"].as_u64().is_some_and(|n|n>0)&&
        proof["sampleDigest"].as_str().is_some_and(|v|v.len()==64)&&actor_proof(&proof["sampleDigest"],checkpoint)).cloned()
}
/// A global-coordinate course becomes a serving input only after actual
/// retained numerical updates in its independent semantic fusion, in both
/// the whole-original and native-detail coordinate systems. This is exposure
/// to real pixels, not verified positional accuracy or aesthetic quality.
fn position_valid(row:&Value,scale:&str,checkpoint:&Value)->bool{
    row["schema"]==POSITION_POLICY&&row["sourceScale"]==scale&&row["actualObservedPositionCells"].as_u64().is_some_and(|n|n>0)&&
        row["sampleDigest"].as_str().is_some_and(|s|s.len()==64)&&actor_proof(&row["sampleDigest"],checkpoint)
}
pub(crate) fn record_position(bank:&mut Value,sample:&Value,graph:&str,step:u64,checkpoint:&Value)->Result<()>{
    let p=&sample["artworkIndependentDetailObservation"]["semanticCondition"]["globalDetailPosition"];
    let Some(scale)=p["sourceScale"].as_str().filter(|v|matches!(*v,"overview"|"detail"))else{return Ok(())};
    if p["schema"]!=POSITION_POLICY||p["exactOriginalPlane"]!=true||p["claimsCanonicalTruth"]!=false||
        p["actualObservedPositionCells"].as_u64().is_none_or(|v|v==0){return Ok(())}
    let Some(actor)=actual_teacher(sample,graph,step,checkpoint)?else{return Ok(())};
    if actor["originalSha256"]!=p["originalSha256"]||p["actualObservedPositionCells"].as_u64()>actor["actualSourceCellsWithContext"].as_u64(){
        return Err("E_INTEGRITY: exact consumed original global-detail position".into())
    }
    if bank.is_null(){*bank=json!({});}
    bank[scale]=json!({"schema":POSITION_POLICY,"sourceScale":scale,"actualObservedPositionCells":p["actualObservedPositionCells"],
        "originalSha256":actor["originalSha256"],"sampleDigest":actor["sampleDigest"],"step":step});
    Ok(())
}
pub(crate) fn retained_position(current:&Value,retained:&Value,checkpoint:&Value)->Value{
    let mut result=json!({});
    for scale in ["overview","detail"]{
        if let Some(row)=[&current[scale],&retained[scale]].into_iter().find(|row|position_valid(row,scale,checkpoint)){
            result[scale]=row.clone();
        }
    }
    result
}
pub(crate) fn position_publication(current:&Value,retained:&Value,checkpoint:&Value)->Option<Value>{
    let bank=retained_position(current,retained,checkpoint);
    (bank["overview"].is_object()&&bank["detail"].is_object()).then(||
        json!({"schema":POSITION_POLICY,"actualWholeOverviewTeacher":true,"actualNativeDetailTeacher":true,
            "positionAccuracyVerified":false,"qualityAccepted":false,"claimsCanonicalTruth":false}))
}
/// Publish only the independently acquired earlier highband graph if the
/// optional branch lacks actual contextual teacher evidence. The complete
/// signed numerical architecture and optimizer remain privately recoverable.
pub(crate) fn publication_base(arch:&Value,b:&mut Budget<'_>)->Result<Value>{
    let p=&arch["source"]["imageProfile"];if !semantic(p){return Ok(arch.clone());}
    verify(arch)?;crate::native_session::verify_artwork_corpus_heads(arch,b)?;
    let mut out=arch.clone();out["programs"]["codec"]=base_detail_graph(&arch["programs"]["codec"])?;
    for name in semantic_names(){out["parameters"].as_object_mut().unwrap().remove(&name);out["source"]["parameterNames"].as_object_mut().unwrap().remove(&name);}
    for key in [SEMANTIC,SEMANTIC_SUPPORT]{out["boundaries"]["codec"]["inputs"].as_object_mut().unwrap().remove(key);}
    out["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"].as_object_mut().unwrap().remove("detailSemanticCondition");
    out["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"].as_object_mut().unwrap().remove("detailGlobalCoordinates");
    out["limits"]=super::packed_growth::exact_resource_limits(&out,&out["source"]["imageProfile"]["architectureLimits"],b)?;
    verify(&out)?;crate::native_session::verify_artwork_corpus_heads(&out,b)?;Ok(out)
}
/// Same normalized grid for original supervision and serving projection.
pub(crate) fn geometry(media:&[usize],state:&[usize],latent:&[usize],f:usize,sub:usize)->Result<Grid>{
    let [1,c,h,w]=media else{return Err("E_SHAPE: actual base detail raster".into());};let [1,l,lh,lw]=latent else{return Err("E_SHAPE: actual base detail latent".into());};
    if !matches!(*c,3|4)||[*h,*w,*l,*lh,*lw].contains(&0)||f<2||sub==0||f%sub!=0||h.div_ceil(f)!=*lh||w.div_ceil(f)!=*lw{return Err("E_SHAPE: actual independent detail geometry".into());}
    let g=Grid{c:*c,h:*h,w:*w,l:*l,lh:*lh,lw:*lw,f,sub,r:1};
    if g.state()?.as_slice()!=state{return Err("E_SHAPE: exact independent detail output state".into());}Ok(g)
}
pub(crate) fn serving_geometry(codec:&Value)->Result<Value>{let(g,_)=grid(codec)?;let mut result=json!({"schema":POLICY,"state":g.state()?,"pixelCell":g.f,"subcell":g.sub});
    if codec["inputs"].get(SEMANTIC).is_some(){result["semanticCondition"]=json!({"schema":SEMANTIC_POLICY,"width":semantic_width(g)?});}Ok(result)}
fn alpha(g:Grid,media:&Tensor,at:usize)->f64{if g.c==4{(f64::from(media.values[3*g.h*g.w+at])+1.)*0.5}else{1.}}
/// Exact original observed subcell mean relative to its acquired-latent
/// cell mean. Transparent, padding and unobserved pixels do not teach RGB.
pub(crate) fn targets(codec:&Value,media:&Tensor,extent:&Tensor,mask:&[f32],seed:&Value,b:&mut Budget<'_>)->Result<(Tensor,f32,Tensor,Tensor,Vec<(&'static str,Tensor)>)>{
    let(g,_)=grid(codec)?;let shape=g.state()?;let count=owned_inference::extent(&shape)?;
    if media.shape!=vec![1,g.c,g.h,g.w]||media.values.len()!=mask.len()||extent.shape!=media.shape||extent.values.len()!=mask.len(){return Err("E_SHAPE: original detail image and support".into());}
    let radiance=codec["inputs"].get(RADIANCE_ANCHOR).is_some();
    let work=(media.values.len()as u64).checked_mul(if radiance{128}else{32}).ok_or("E_LIMIT: original highband preparation")?;b.charge(work,0)?;
    let mem=(count as u64).checked_mul(if radiance{40}else{24}).and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: original detail flow workspace")?;
    if mem>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: exact observed independent detail targets".into());}
    let mut target=vec![0f32;count];let mut valid=vec![0f32;count];let phase=g.phase();let area=g.h*g.w;
    let latent_area=g.lh*g.lw;
    let mut linear_target=if radiance{vec![0f32;count]}else{Vec::new()};
    let mut encoded_mean=if radiance{vec![0f32;3*latent_area]}else{Vec::new()};
    let mut linear_mean=if radiance{vec![0f32;3*latent_area]}else{Vec::new()};
    for c in 0..3{for cy in 0..g.lh{b.check()?;for cx in 0..g.lw{
        let mut sums=vec![0f64;phase*phase];let mut mass=vec![0f64;phase*phase];let mut emphasis=vec![0f64;phase*phase];let mut total=0.;let mut weight=0.;
        let mut lights=if radiance{vec![0f64;phase*phase]}else{Vec::new()};let mut light_total=0.;
        for dy in 0..g.f.min(g.h-cy*g.f){for dx in 0..g.f.min(g.w-cx*g.f){
            let at=(cy*g.f+dy)*g.w+cx*g.f+dx;let i=c*area+at;
            let m=f64::from(extent.values[i])*alpha(g,media,at);let e=f64::from(mask[i])*alpha(g,media,at);if !m.is_finite()||!e.is_finite()||!(0.0..=1.0).contains(&m)||e<0.||e>m{return Err("E_EVIDENCE: exact visible original detail support".into());}
            let p=dy/g.sub*phase+dx/g.sub;let v=f64::from(media.values[i]);
            if m>0.{sums[p]+=m*v;mass[p]+=m;emphasis[p]+=e;total+=m*v;weight+=m;
                if radiance{let light=f64::from(super::radiance::linear(media.values[i]));lights[p]+=m*light;light_total+=m*light;}}

        }}
        if weight>0.{let mean=total/weight;let light_mean=light_total/weight;
            if radiance{let q=(c*g.lh+cy)*g.lw+cx;encoded_mean[q]=mean as f32;linear_mean[q]=light_mean as f32;}
            for py in 0..phase{for px in 0..phase{
            let p=py*phase+px;let at=g.offset(c,py,px,cy,cx);
            if mass[p]>0.{target[at]=(sums[p]/mass[p]-mean)as f32;valid[at]=(emphasis[p]/(g.sub*g.sub)as f64)as f32;
                if radiance{linear_target[at]=(lights[p]/mass[p]-light_mean)as f32;}}
        }}}
    }}}
    let mut numeric=owned_inference::Budget::new(b.limits.memory_bytes,b.limits.work.saturating_sub(b.work));let c=b.cancellation();
    let result=crate::owned_artwork_flow::coordinates(Tensor::new(shape.clone(),target)?,seed,&mut numeric,c);
    b.record_observed(numeric.work,0,false)?;let (state,t,velocity)=result?;
    let teachers=if radiance{
        // Encode the actually observed linear-light luminance and
        // opponent contrast jointly, with only common visible support.
        let plane=count/3;let mut weights=vec![0f32;count];
        for i in 0..plane{if i%1024==0{b.check()?;}
            let (r,g,bl)=(linear_target[i],linear_target[plane+i],linear_target[plane*2+i]);
            let m=valid[i].min(valid[plane+i]).min(valid[plane*2+i]);
            linear_target[i]=(((f64::from(r)*0.2126)as f32+(f64::from(g)*0.7152)as f32)+(f64::from(bl)*0.0722)as f32)as f32;
            linear_target[plane+i]=r-g;linear_target[plane*2+i]=bl-g;
            weights[i]=m;weights[plane+i]=m;weights[plane*2+i]=m;
        }
        let anchor=vec![1,3,g.lh,g.lw];
        vec![(RADIANCE_ANCHOR,Tensor::new(anchor.clone(),encoded_mean)?),(RADIANCE_LINEAR,Tensor::new(anchor,linear_mean)?),
            (RADIANCE_TARGET,Tensor::new(shape.clone(),linear_target)?),(RADIANCE_VALID,Tensor::new(shape.clone(),weights)?)]
    }else{Vec::new()};
    Ok((state,t,velocity,Tensor::new(shape,valid)?,teachers))
}
/// Independent exact global coordinate noise; overlapping aligned windows
/// observe the same phase state at each shared latent cell.
pub(crate) fn noise(g:Grid,seed:&[u8],x:usize,y:usize,canvas:[usize;2],b:&mut Budget<'_>)->Result<Tensor>{
    if x%g.f!=0||y%g.f!=0{return Err("E_SCOPE: independent detail must use aligned global pixel phases".into());}
    let shape=g.state()?;let mut values=Vec::with_capacity(owned_inference::extent(&shape)?);
    let mut prefix=Sha256::new();prefix.update(b"asterion.independent-original-highband-noise/1");prefix.update(seed);
    for v in canvas{prefix.update((v as u64).to_le_bytes());}
    for c in 0..g.p()?{for j in 0..g.lh{b.check()?;b.charge((g.lw as u64)*128,0)?;for i in 0..g.lw{
        let mut hash=prefix.clone();for v in [c,x/g.f+i,y/g.f+j]{hash.update((v as u64).to_le_bytes());}
        let h=hash.finalize();let unit=|i:usize|(u32::from_le_bytes(h[i..i+4].try_into().unwrap())as f64+0.5)/4294967296.;
        values.push((libm::sqrt(-2.*libm::log(unit(0)))*libm::cos(std::f64::consts::TAU*unit(4)))as f32);
    }}}
    Tensor::new(shape,values)
}
/// Replace only the inter-subcell RGB detail. The actual decoder's
/// intra-subcell spatial detail, weighted coarse cell mean and alpha remain;
/// scaling within signed-unit gamut preserves the coarse mean without clip.
pub(crate) fn apply(g:Grid,base:&Tensor,detail:&Tensor,b:&mut Budget<'_>)->Result<Tensor>{
    if base.shape!=vec![1,g.c,g.h,g.w]||detail.shape!=g.state()?{return Err("E_SHAPE: exact acquired independent detail field".into());}
    let n=base.values.len();b.charge((n as u64).checked_mul(72).ok_or("E_LIMIT: actual native detail composition")?,0)?;
    let mut out=base.clone();let phase=g.phase();let area=g.h*g.w;
    for c in 0..3{for cy in 0..g.lh{b.check()?;for cx in 0..g.lw{
        let mut sum=vec![0.;phase*phase];let mut mass=vec![0.;phase*phase];let mut total=0.;let mut weight=0.;
        let(h,w)=(g.f.min(g.h-cy*g.f),g.f.min(g.w-cx*g.f));
        for dy in 0..h{for dx in 0..w{let at=(cy*g.f+dy)*g.w+cx*g.f+dx;let p=dy/g.sub*phase+dx/g.sub;
            let m=alpha(g,base,at);let v=f64::from(base.values[c*area+at]);if m>0.{sum[p]+=m*v;mass[p]+=m;total+=m*v;weight+=m;}
        }}
        if weight<=0.{continue;}
        let mean=total/weight;let mut new=vec![0.;phase*phase];let mut center=0.;
        for py in 0..phase{for px in 0..phase{let p=py*phase+px;if mass[p]>0.{sum[p]/=mass[p];new[p]=f64::from(detail.values[g.offset(c,py,px,cy,cx)]);center+=mass[p]*new[p];}}}
        center/=weight;
        let mut scale=1.0f64;
        let residual=|dx:usize,dy:usize|{let at=(cy*g.f+dy)*g.w+cx*g.f+dx;let p=dy/g.sub*phase+dx/g.sub;(at,f64::from(base.values[c*area+at])-sum[p]+new[p]-center)};
        for dy in 0..h{for dx in 0..w{let(at,r)=residual(dx,dy);if alpha(g,base,at)>0.{
            if r>0.{scale=scale.min((1.-mean)/r);}else if r<0.{scale=scale.min((-1.-mean)/r);}
        }}}
        for dy in 0..h{for dx in 0..w{let(at,r)=residual(dx,dy);if alpha(g,base,at)>0.{out.values[c*area+at]=(mean+scale.clamp(0.,1.)*r).clamp(-1.,1.)as f32;}}}
    }}}
    Ok(out)
}

#[cfg(test)]mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]fn global_detail_positions_share_absolute_cells_exclude_padding_and_preserve_transform()->Result<()>{
        let frame=[0,0,13,9];
        let a=PositionFrame::serving([0,0,8,8],frame,2)?;
        let z=PositionFrame::serving([4,0,8,8],frame,2)?;
        for j in 0..4{for i in 0..2{assert_eq!(a.basis(j,i+2),z.basis(j,i));}}
        let edge=PositionFrame::serving([10,8,8,8],frame,2)?;
        assert!(edge.basis(0,0).is_some());assert!(edge.basis(1,0).is_none());assert!(edge.basis(0,2).is_none());
        let mut cropped=PositionFrame::serving([0,0,8,8],frame,2)?;
        cropped.valid=[5,3];
        let mut seen=0usize;
        for epoch in 0..8{
            let transform=super::super::orientation::Orientation::select(&[1,4,8,8],&"0".repeat(64),epoch)?;
            cropped.orientation=Some(transform);
            let coverage=(0..4).flat_map(|j|(0..4).map(move|i|(j,i))).filter(|&(j,i)|cropped.basis(j,i).is_some()).count();
            assert_eq!(coverage,6);
            seen+=1;
        }
        assert_eq!(seen,8);
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let (_,_,count,mask)=semantic_field_positioned(24,4,4,&[],[0,0,8,8],[8,8],Some(cropped),&mut b)?;
        assert_eq!(count,6);assert_eq!(mask.iter().filter(|v|**v).count(),6);
        Ok(())
    }
    #[test]fn exact_parent_highband_matches_overlapping_global_cells_and_preserves_coverage()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:10_000_000,..Default::default()},&cancel);
        let g=geometry(&[1,4,4,4],&[1,12,2,2],&[1,2,2,2],2,1)?;
        // Two source windows at globally aligned x offsets 0 and 2, using
        // the SAME shared detail cells. Partial alpha and hidden values are
        // retained; each overlapping cell has the same observed parent data.
        let make=|x:usize|->Result<(Tensor,Tensor)>{
            let mut parent=Vec::new();
            for c in 0..4{for y in 0..4{for i in 0..4{
                let u=x+i;
                parent.push(if c==3{if (u+y)%5==0{-1.}else if (u+y)%3==0{0.}else{1.}}
                    else{(c as f32*0.1+u as f32*0.05-y as f32*0.04).clamp(-1.,1.)});
            }}}
            let mut detail=Vec::new();for c in 0..12{for y in 0..2{for i in 0..2{
                detail.push(((c%4) as f32-1.5)*0.12+(x/2+i+y) as f32*0.015);
            }}}
            Ok((Tensor::new(vec![1,4,4,4],parent)?,Tensor::new(vec![1,12,2,2],detail)?))
        };
        let(a,da)=make(0)?;let(z,dz)=make(2)?;
        let p=apply(g,&a,&da,&mut b)?;let q=apply(g,&z,&dz,&mut b)?;
        assert_ne!(p.values,a.values);
        for c in 0..4{for y in 0..4{for i in 0..2{
            assert_eq!(p.values[c*16+y*4+i+2],q.values[c*16+y*4+i]);
        }}}
        assert_eq!(&p.values[48..],&a.values[48..]);assert_eq!(&q.values[48..],&z.values[48..]);
        Ok(())
    }
    #[test]fn native_independent_detail_field_is_exactly_new_and_recoverable()->Result<()>{
        // Both complete E01/E02 successor graphs, alternate construction
        // order and negative tamper replays share this one fixture grant.
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:200_000_000,branches:2_000_000,..Default::default()},&stop);
        use crate::owned_artwork_corpus as lesson;
        for id in ["E01","E02"]{
            let mut old=lesson::growth::seed_fixture(id)?;
            old["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]=json!({"schema":format!("asterion.{}-same-original-interventions/1",id.to_lowercase()),"regions":true,"contours":id=="E01"});
            let old=lesson::interior::construct(&old,&mut b)?.unwrap();
            let old=lesson::codec_radiance::construct(&old,&mut b)?.unwrap();
            let old=lesson::latent_detail::construct(&old,&mut b)?.unwrap();
            let next=construct(&old,&mut b)?.unwrap();assert_eq!(exact_successor(&old,&next,&mut b)?.len(),4);
            let a=&old["architecture"];let z=&next["architecture"];let prior=&a["programs"]["codec"];let g=&z["programs"]["codec"];
            assert_eq!(rows(g)?.get(..rows(prior)?.len()),Some(rows(prior)?.as_slice()));
            assert!(a["parameters"].as_object().unwrap().iter().all(|(k,v)|z["parameters"][k]==*v));
            assert_eq!(a["programs"]["native-conditioning"],z["programs"]["native-conditioning"]);
            assert_eq!(g["inputs"][STATE]["shape"],json!([1,192,32,32]));
            let cut=serving_cut(g)?;assert_eq!(cut.0,rows(prior)?.len());
            let head=crate::native_session::artwork_corpus_publication_heads(z,&mut b)?;
            let actual=&head[ID]["program"];
            assert_eq!(actual["field"]["inputs"]["latent"]["shape"],json!([1,16,32,32]));
            assert_eq!(actual["field"]["inputs"]["state"]["shape"],json!([1,192,32,32]));
            assert_eq!(actual["field"]["parameters"].as_object().unwrap().len(),4);
            assert_eq!(capacity(&old,&mut b)?["newParameters"],50240);
            // Training-only robustness never changes the actual signed
            // production field or any acquired parameter identity.
            let robust=construct_robust(&next,&mut b)?.expect("exact condition-only curriculum");
            assert!(exact_robust_successor(&next,&robust,&mut b)?.is_empty());
            assert_eq!(next["architecture"]["parameters"],robust["architecture"]["parameters"]);
            let recovered=crate::native_session::artwork_corpus_publication_heads(&robust["architecture"],&mut b)?;
            assert_eq!(actual,&recovered[ID]["program"]);
            let enhanced=construct_semantic(&robust,&mut b)?.expect("independent semantic detail residual");
            assert_eq!(exact_semantic_successor(&robust,&enhanced,&mut b)?.len(),3);
            let earlier=&robust["architecture"];let later=&enhanced["architecture"];
            assert!(earlier["parameters"].as_object().unwrap().iter().all(|(k,v)|later["parameters"][k]==*v));
            assert_eq!(rows(&later["programs"]["codec"])?.get(..rows(&earlier["programs"]["codec"])?.len()),Some(rows(&earlier["programs"]["codec"])?.as_slice()));
            let recovered_context=crate::native_session::artwork_corpus_publication_heads(later,&mut b)?;
            let field=&recovered_context[ID]["program"]["field"];
            assert_eq!(field["inputs"][SEMANTIC]["shape"],json!([1,128,32,32]));
            assert_eq!(field["inputs"][SEMANTIC_SUPPORT]["shape"],json!([1,1,32,32]));
            assert_eq!(field["parameters"].as_object().unwrap().len(),7);
            let base=publication_base(later,&mut b)?;
            assert_eq!(&base,earlier);
            let projected=crate::native_session::artwork_corpus_publication_heads(&base,&mut b)?;
            assert_eq!(&projected[ID]["program"],actual);

            let radiance=construct_radiance(&enhanced,&mut b)?.expect("same-slot physical appearance teacher");
            assert!(exact_radiance_successor(&enhanced,&radiance,&mut b)?.is_empty());
            assert_eq!(radiance["architecture"]["parameters"],enhanced["architecture"]["parameters"]);
            let radiance_program=crate::native_session::artwork_corpus_publication_heads(&radiance["architecture"],&mut b)?;
            assert_eq!(radiance_program[ID]["program"],recovered_context[ID]["program"]);
            let radiance_base=publication_base(&radiance["architecture"],&mut b)?;
            let base_teacher=construct_radiance(&robust,&mut b)?.unwrap();
            assert_eq!(radiance_base,base_teacher["architecture"]);
            let semantic_after=construct_semantic(&base_teacher,&mut b)?.unwrap();
            assert_eq!(radiance["architecture"],semantic_after["architecture"]);
            let full=&radiance["architecture"]["programs"]["codec"];
            let full_stage=radiance["acquisition"]["stages"].as_array().unwrap().iter().find(|row|row["entry"]=="codec").unwrap();
            let (without,without_stage)=without_highband(full,full_stage)?;
            let earlier_stage=old["acquisition"]["stages"].as_array().unwrap().iter().find(|row|row["entry"]=="codec").unwrap();
            assert_eq!(&without,prior);
            assert_eq!(&without_stage,earlier_stage);

            let retained=&robust["architecture"]["programs"]["codec"];
            assert_eq!(rows(retained)?.get(..rows(prior)?.len()),Some(rows(prior)?.as_slice()));
            let mut corrupt=robust.clone();let cut=serving_cut(retained)?;
            corrupt["architecture"]["programs"]["codec"]["nodes"][cut.0-1]["inputs"][0]=json!("texture_source");
            assert!(crate::native_session::verify_artwork_corpus_heads(&corrupt["architecture"],&mut b).is_err());

            let mut tamper=next.clone();
            let next_cut=serving_cut(&next["architecture"]["programs"]["codec"])?;
            tamper["architecture"]["programs"]["codec"]["nodes"][next_cut.0+2]["inputs"][1]=json!("texture_source");
            assert!(crate::native_session::verify_artwork_corpus_heads(&tamper["architecture"],&mut b).is_err());
        }Ok(())
    }
    #[test]fn independent_phase_state_is_globally_aligned_and_preserves_coarse_visible_mean()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let g=geometry(&[1,4,5,7],&[1,12,2,2],&[1,2,2,2],4,2)?;
        let a=noise(g,b"same seed",0,0,[16,16],&mut b)?;
        let z=noise(g,b"same seed",4,0,[16,16],&mut b)?;
        for c in 0..12{for y in 0..2{assert_eq!(a.values[(c*2+y)*2+1].to_bits(),z.values[(c*2+y)*2].to_bits());}}
        let area=35;let mut pixels=vec![0.0f32;area*4];
        for i in 0..area{for c in 0..3{pixels[c*area+i]=(i%7)as f32*0.1-0.35;}pixels[3*area+i]=if i==0{-1.}else if i%5==0{0.}else{1.};}
        let base=Tensor::new(vec![1,4,5,7],pixels)?;
        let changed=apply(g,&base,&a,&mut b)?;
        assert_eq!(base.values[3*area..],changed.values[3*area..]);assert_eq!(base.values[0],changed.values[0]);
        assert!(changed.values!=base.values);
        for c in 0..3{for cy in 0..2{for cx in 0..2{
            let mut old=0.;let mut new=0.;for y in cy*4..((cy+1)*4).min(5){for x in cx*4..((cx+1)*4).min(7){
                let i=y*7+x;let m=alpha(g,&base,i);old+=m*f64::from(base.values[c*area+i]);new+=m*f64::from(changed.values[c*area+i]);
            }}assert!((old-new).abs()<1e-6);
        }}}
        Ok(())
    }
    #[test]fn condition_course_preserves_odd_original_block_means_without_target_changes()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let grid=geometry(&[1,4,5,9],&[1,12,2,3],&[1,2,2,3],4,2)?;
        let(rows,out)=condition(grid,"actual",0,&mut b)?;
        let original=Tensor::new(vec![1,2,2,3],vec![1.,3.,9.,5.,7.,15.,-1.,-3.,-9.,-5.,-7.,-15.])?;
        let evaluate=|gain:f32|->Result<Tensor>{
            let mut vals=BTreeMap::from([("actual".to_owned(),original.clone()),(CONDITION_GAIN.to_owned(),Tensor::new(vec![1],vec![gain])?)]);
            let mut numeric=owned_inference::Budget::new(4<<20,1<<20);
            for row in &rows{
                let inputs=row["inputs"].as_array().unwrap().iter().map(|v|&vals[v.as_str().unwrap()]).collect::<Vec<_>>();
                let tensor=owned_inference::primitive_reference(row["op"].as_str().unwrap(),&inputs,&row["attrs"],&mut numeric,&stop)?;
                assert_eq!(json!(tensor.shape),row["shape"]);vals.insert(row["id"].as_str().unwrap().to_owned(),tensor);
            }Ok(vals.remove(&out).unwrap())
        };
        assert_eq!(evaluate(0.)?.values,original.values);
        assert_eq!(evaluate(1.)?.values,vec![4.,4.,12.,4.,4.,12.,-4.,-4.,-12.,-4.,-4.,-12.]);
        assert_eq!(evaluate(0.5)?.values,vec![2.5,3.5,10.5,4.5,5.5,13.5,-2.5,-3.5,-10.5,-4.5,-5.5,-13.5]);
        let seed=json!({"source":"original-a","step":13});assert_eq!(conditioning_gain(&seed)?,conditioning_gain(&seed)?);
        let gains=(0..128).map(|step|conditioning_gain(&json!({"source":"original-a","step":step})).unwrap()).collect::<Vec<_>>();
        assert!(gains.contains(&0.)&&gains.contains(&1.)&&gains.iter().any(|v|*v>0.&&*v<1.));
        Ok(())
    }
    #[test]fn actual_semantic_scope_retains_global_and_excludes_ambiguous_local_cells()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let cues=vec![Cue{term:"local character A".into(),bounds:Some([0.,0.,0.5,1.])},
            Cue{term:"local character B".into(),bounds:Some([0.25,0.,0.75,1.])}];
        let(fields,mask,n)=semantic_field(128,1,4,&cues,[0,0,4,1],[4,1],&mut b)?;
        assert_eq!(n,2);let support=crate::native_kernels::tensor_for(&mask,&Value::Null)?;assert_eq!(support.values,vec![1.,0.,1.,0.]);
        // Actually cell 1 is shared, cell 2 only B; cell 3 outside.
        let all=crate::native_kernels::tensor_for(&fields,&Value::Null)?;
        let (z,_,_)=semantic_field(128,1,2,&cues,[2,0,2,1],[4,1],&mut b)?;
        let z=crate::native_kernels::tensor_for(&z,&Value::Null)?;
        for c in 0..128{assert_eq!(all.values[c*4+2],z.values[c*2]);assert_eq!(all.values[c*4+3],z.values[c*2+1]);}
        Ok(())
    }
    #[test]fn actual_semantic_source_requires_visible_support_and_all_acquired_rows()->Result<()>{
        let root="a".repeat(64);let original="b".repeat(64);
        let mut sample=json!({"sampleDigest":root,"artworkIndependentDetailObservation":{"schema":POLICY,"originalSha256":original,"generatedTeacher":false,
            "semanticCondition":{"schema":SEMANTIC_POLICY,"actualSourceCellsWithContext":0,"originalTargetUnchanged":true}},
            "fields":{(SEMANTIC_SUPPORT):{"shape":[1,1,1,2],"dtype":"f32le","values":[0.,0.]}}});
        let mut checkpoint=json!({"parameters":{}});
        for name in semantic_names(){checkpoint["parameters"][name]=json!({"step":1,"acquisition":{"updates":1,"evidence":[root],"objectives":["c".repeat(64)]}});}
        assert_eq!(source_cells(&sample)?,0);assert!(actual_teacher(&sample,"codec",1,&checkpoint)?.is_none());
        sample["artworkIndependentDetailObservation"]["semanticCondition"]["actualSourceCellsWithContext"]=json!(1);
        assert!(source_cells(&sample).is_err());
        sample["fields"][SEMANTIC_SUPPORT]["values"]=json!([1.,0.]);
        let proof=actual_teacher(&sample,"codec",2,&checkpoint)?.expect("actual support and per-slot acquired root");
        assert!(eligible(&proof,&Value::Null,&checkpoint).is_some());
        checkpoint["parameters"][format!("{SEMANTIC_PREFIX}project.weight")]["step"]=json!(0);
        assert!(eligible(&proof,&Value::Null,&checkpoint).is_none());
        Ok(())
    }
    #[test]fn actual_highband_endpoint_observes_linear_light_opponent_contrast()->Result<()>{
        let stop=AtomicBool::new(false);
        let g=geometry(&[1,4,4,4],&[1,12,1,1],&[1,2,1,1],4,2)?;
        let (rows,last)=radiance_suffix(g,"velocity",0)?;
        let mut numeric=owned_inference::Budget::new(4<<20,1<<20);
        let rgb=vec![0.4,-0.2,-0.1,-0.1,0.0,0.0,0.0,0.0,-0.4,0.2,0.1,0.1];
        let mut vals=BTreeMap::from([
            (STATE.to_owned(),Tensor::new(g.state()?,rgb.clone())?),
            (TIME.to_owned(),Tensor::new(vec![1],vec![1.])?),
            ("velocity".to_owned(),Tensor::new(g.state()?,vec![0.;12])?),
            (RADIANCE_ANCHOR.to_owned(),Tensor::new(vec![1,3,1,1],vec![0.;3])?),
            (RADIANCE_LINEAR.to_owned(),Tensor::new(vec![1,3,1,1],vec![super::super::radiance::linear(0.);3])?)]);
        for row in rows{
            let args=row["inputs"].as_array().unwrap().iter().map(|v|&vals[v.as_str().unwrap()]).collect::<Vec<_>>();
            let output=owned_inference::primitive_reference(row["op"].as_str().unwrap(),&args,&row["attrs"],&mut numeric,&stop)?;
            assert_eq!(json!(output.shape),row["shape"]);vals.insert(row["id"].as_str().unwrap().to_owned(),output);
        }
        let actual=vals.remove(&last).unwrap();let center=super::super::radiance::linear(0.);
        for i in 0..4{
            let r=super::super::radiance::linear(rgb[i])-center;let z=super::super::radiance::linear(rgb[4+i])-center;let bl=super::super::radiance::linear(rgb[8+i])-center;
            assert!((actual.values[i]-(0.2126*r+0.7152*z+0.0722*bl)).abs()<1e-6);
            assert!((actual.values[4+i]-(r-z)).abs()<1e-6);assert!((actual.values[8+i]-(bl-z)).abs()<1e-6);
        }
        // Equal-magnitude opposite encoded contrasts do not have equal
        // linear-light energy. The actual teacher differentiates them.
        assert!(actual.values[4].abs()>actual.values[8].abs());
        Ok(())
    }
    #[test]fn true_empty_rgb_aperture_never_becomes_highband_training_evidence()->Result<()>{
        let mut row=json!({"artworkIndependentDetailObservation":{"schema":POLICY,"generatedTeacher":false,"allObservedSubcellPixelsUsed":true,
            "actualVisibleHighbandSamples":0},"fields":{(VALIDITY):{"shape":[1,1,1,2],"dtype":"f32le","values":[0.,0.]},
            (RADIANCE_VALID):{"shape":[1,1,1,2],"dtype":"f32le","values":[0.,0.]}}});
        assert!(!visible_source(&row)?);
        row["fields"][RADIANCE_VALID]["values"]=json!([1.,0.]);assert!(visible_source(&row).is_err());
        row["fields"][RADIANCE_VALID]["values"]=json!([0.,0.]);row["fields"][VALIDITY]["values"]=json!([1.,0.]);
        assert!(visible_source(&row).is_err());
        row["artworkIndependentDetailObservation"]["actualVisibleHighbandSamples"]=json!(1);
        assert!(visible_source(&row)?);
        Ok(())
    }
}
