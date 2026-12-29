//! Ordinary-image compositional control learning. No caption, annotation,
//! identity verdict or selected exemplar is a prerequisite. Coarse controls
//! are deliberately many-to-one observations of *whole* original extent,
//! not a low-resolution copy of an illustration. The ordinary detached
//! source-free flow and its actual decoder endpoint learn to realize these
//! controls using exactly the original target. The same literal/typed
//! condition interfaces already used by native production consume them.
use crate::{Result,operative::Budget,owned_inference::Tensor};
use serde_json::{json,Value};
use std::collections::BTreeSet;

pub(crate) const POLICY:&str="ordinary-whole-composition-controls/1";
pub(crate) fn enabled(profile:&Value)->bool{
    profile["corpusFlowProjection"]["selfSupervision"]["ordinaryCompositionControls"]==POLICY
}
#[derive(Clone,Debug)]
pub(crate) struct Observation{pub(crate) fields:Value,pub(crate) terms:Vec<String>}

fn linear(v:f64)->f64{
    if v<=0.04045{v/12.92}else{libm::pow((v+0.055)/1.055,2.4)}
}
fn code(v:f32)->f64{(f64::from(v)+1.)*0.5}
fn ordinal<'a>(v:f64,lo:f64,hi:f64,labels:[&'a str;3])->&'a str{
    if v<lo{labels[0]}else if v>hi{labels[2]}else{labels[1]}
}
#[derive(Clone,Copy,Default)]
struct Pixel{rgb:[f64;3],luma:f64,alpha:f64}
impl Pixel{
    fn at(media:&Tensor,valid:&Tensor,c:usize,n:usize,i:usize)->Self{
        if valid.values[i]==0.{return Self::default()}
        let alpha=if c==4{code(media.values[3*n+i])}else{1.};
        if alpha<=0.{return Self::default()}
        let rgb=[code(media.values[i]),code(media.values[n+i]),code(media.values[2*n+i])];
        let luma=0.2126*linear(rgb[0])+0.7152*linear(rgb[1])+0.0722*linear(rgb[2]);
        Self{rgb,luma,alpha}
    }
    fn difference(self,other:Self)->f64{
        // Premultiplied contrast, including an opaque/transparent boundary.
        // Hidden RGB does not carry any energy.
        let rgb=(0..3).map(|k|(self.alpha*self.rgb[k]-other.alpha*other.rgb[k]).abs()).sum::<f64>()/3.;
        (rgb+(self.alpha*self.luma-other.alpha*other.luma).abs()+(self.alpha-other.alpha).abs())/3.
    }
}
/// Compute only structural appearance properties, not semantic importance.
/// Coordinates are on the *observed* frame, so letterboxing does not teach
/// a spurious black border. Fractional transparency weights color and
/// luminance; transparent pixels never define palette.
pub(crate) fn observe(media:&Tensor,valid:&Tensor,b:&mut Budget<'_>)->Result<Option<Observation>>{
    let [1,c,h,w]=media.shape.as_slice()else{return Err("E_SHAPE: whole Artwork composition input".into())};
    let(c,h,w)=(*c,*h,*w);
    if !matches!(c,3|4)||valid.shape!=media.shape||h<2||w<2{return Err("E_SHAPE: whole Artwork composition extent".into())}
    let n=h.checked_mul(w).ok_or("E_LIMIT: actual Artwork composition extent")?;
    let count=c.checked_mul(n).ok_or("E_LIMIT: actual Artwork composition samples")?;
    if valid.values.len()!=count||media.values.len()!=count||
        media.values.iter().any(|v|!v.is_finite()||!(-1.0..=1.0).contains(v))||
        valid.values.iter().any(|v|*v!=0.&&*v!=1.){
        return Err("E_EVIDENCE: exact original composition coverage".into())
    }
    b.charge((n as u64).checked_mul(96).ok_or("E_LIMIT: actual Artwork composition work")?,0)?;
    let(mut left,mut top,mut right,mut bottom)=(w,h,0,0);
    for y in 0..h{
        b.check()?;
        for x in 0..w{
            let i=y*w+x;let observed=valid.values[i];
            if (1..c).any(|k|valid.values[k*n+i]!=observed){return Err("E_EVIDENCE: inconsistent original composition channels".into())}
            if observed>0.{left=left.min(x);top=top.min(y);right=right.max(x+1);bottom=bottom.max(y+1)}
        }
    }
    if right<=left||bottom<=top{return Ok(None)}
    let (width,height)=((right-left)as f64,(bottom-top)as f64);
    let mut support=0.;let mut mass=0.;let mut luma=0.;let mut square=0.;
    let mut saturation=0.;let mut warmth=0.;let mut edge_x=0.;let mut edge_y=0.;
    let mut pairs_x=0.;let mut pairs_y=0.;let mut center_x=0.;let mut center_y=0.;
    let mut moment_x=0.;let mut moment_y=0.;
    let norm_x=|x:usize|(x as f64+0.5-left as f64)/width;
    let norm_y=|y:usize|(y as f64+0.5-top as f64)/height;
    // A streaming O(pixels) summary, no feature raster or duplicate decode.
    // Two scanline buffers ensure linear-light conversion is done once per
    // pixel, rather than recalculating it separately for each gradient.
    let width_pixels=right-left;
    let row_bytes=(width_pixels as u64).checked_mul(2*std::mem::size_of::<Pixel>()as u64).ok_or("E_LIMIT: composition scanline workspace")?;
    if row_bytes>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: exact composition scanlines".into())}
    let mut previous=vec![Pixel::default();width_pixels];let mut row=previous.clone();
    for y in top..bottom{
        b.check()?;
        for (x,pixel) in (left..right).zip(row.iter_mut()){
            *pixel=Pixel::at(media,valid,c,n,y*w+x);
        }
        for x in left..right{
            let i=y*w+x;
            if valid.values[i]==0.{continue}
            let p=row[x-left];support+=1.;mass+=p.alpha;
            luma+=p.alpha*p.luma;square+=p.alpha*p.luma*p.luma;
            let high=p.rgb.into_iter().fold(0.,f64::max);let low=p.rgb.into_iter().fold(1.,f64::min);
            saturation+=p.alpha*(high-low);
            warmth+=p.alpha*(p.rgb[0]-p.rgb[2]);
            let mut add_edge=|q:Pixel,x_pos:f64,y_pos:f64,axis:&mut f64,pairs:&mut f64|{
                let delta=p.difference(q);*axis+=delta;*pairs+=1.;
                center_x+=delta*x_pos;center_y+=delta*y_pos;
                moment_x+=delta*x_pos*x_pos;moment_y+=delta*y_pos*y_pos;
            };
            // Same observed frame support only; never compare to padding.
            if x>left&&valid.values[i-1]>0.{
                add_edge(row[x-left-1],(norm_x(x)+norm_x(x-1))/2.,norm_y(y),&mut edge_x,&mut pairs_x);
            }
            if y>top&&valid.values[i-w]>0.{
                add_edge(previous[x-left],norm_x(x),(norm_y(y)+norm_y(y-1))/2.,&mut edge_y,&mut pairs_y);
            }
        }
        std::mem::swap(&mut previous,&mut row);
    }
    if mass<=0.||support<=0.{return Ok(None)}
    let brightness=luma/mass;
    let contrast=libm::sqrt((square/mass-brightness*brightness).max(0.));
    let saturation=saturation/mass;let warmth=warmth/mass;
    let ex=if pairs_x>0.{edge_x/pairs_x}else{0.};
    let ey=if pairs_y>0.{edge_y/pairs_y}else{0.};
    let energy=edge_x+edge_y;
    let mut fields=json!({"schema":POLICY,"unit":"normalized-observed-frame",
        "meanLinearLuminance":brightness,"luminanceSpread":contrast,
        "colorRange":saturation,"redBlueBalance":warmth,"horizontalGradient":ex,
        "verticalGradient":ey,"visibleCoverage":mass/support});
    let mut terms=vec![
        format!("composition exposure {}",ordinal(brightness,0.12,0.45,["dark","mid","light"])),
        format!("composition contrast {}",ordinal(contrast,0.12,0.27,["soft","balanced","strong"])),
        format!("composition color {}",ordinal(saturation,0.12,0.42,["muted","balanced","vivid"])),
        format!("composition palette {}",ordinal(warmth,-0.06,0.06,["cool","neutral","warm"])),
    ];
    // Contrast support is not the asserted location of a Character. A
    // practically uniform frame has no reliable evidence of such a center.
    if energy>0.005*(pairs_x+pairs_y).max(1.){
        let x=center_x/energy;let y=center_y/energy;
        fields["contrastCenterX"]=json!(x);fields["contrastCenterY"]=json!(y);
        fields["contrastSpreadX"]=json!(libm::sqrt((moment_x/energy-x*x).max(0.)));
        fields["contrastSpreadY"]=json!(libm::sqrt((moment_y/energy-y*y).max(0.)));
        terms.push(format!("composition contrast focus {}",ordinal(x,0.40,0.60,["left","center","right"])));
        terms.push(format!("composition vertical focus {}",ordinal(y,0.40,0.60,["upper","middle","lower"])));
        let ratio=(ex-ey)/(ex+ey);
        terms.push(format!("composition edge direction {}",ordinal(ratio,-0.25,0.25,["horizontal","mixed","vertical"])));
    }
    Ok(Some(Observation{fields,terms}))
}

/// Preserves regular tagged and unconditional learning; exposes an ordinary
/// unlabeled source's real structural controls, and mixes controls with
/// whatever attributed tags are available. Rotate whole clauses so rare
/// descriptions are not systematically hidden behind earlier tags.
pub(crate) struct Course{pub(crate) terms:Vec<String>,pub(crate) mode:&'static str,pub(crate) observe_structure:bool}
pub(crate) fn course(tags:&[String],composition:Option<&Observation>,visit:u64,allow_unlabeled:bool)->Course{
    let mut tags=tags.to_vec();
    let mut controls=composition.map(|v|v.terms.clone()).unwrap_or_default();
    if !tags.is_empty(){let len=tags.len();tags.rotate_left((visit/4%len as u64)as usize)}
    if !controls.is_empty(){let len=controls.len();controls.rotate_left((visit/4%len as u64)as usize)}
    let mode=visit%4;
    if mode==3&&allow_unlabeled{return Course{terms:Vec::new(),mode:"unconditioned",observe_structure:false}}
    if !controls.is_empty()&&(mode==0||tags.is_empty()){
        return Course{terms:controls,mode:"observed-composition",observe_structure:true}
    }
    if !controls.is_empty()&&mode==1{
        let mut terms=Vec::with_capacity(tags.len()+controls.len());
        let mut tags=tags.into_iter();let mut controls=controls.into_iter();
        // Alternate both sources; page pressure cannot always remove the
        // locally measured controls or the semantic source observations.
        loop{
            let(a,z)=(tags.next(),controls.next());if a.is_none()&&z.is_none(){break}
            if let Some(a)=a{terms.push(a)}if let Some(z)=z{terms.push(z)}
        }
        return Course{terms,mode:"mixed-observation",observe_structure:true}
    }
    Course{terms:tags,mode:"observed-metadata",observe_structure:false}
}
/// Retain only complete measured-control clauses literally present in the
/// actual encoder window. A split prefix is not exposure to the full control.
pub(crate) fn complete_controls(literal:&str,selection:&Value,measured:&Observation)->Result<Vec<String>>{
    let start=usize::try_from(selection["page"]["startByte"].as_u64().ok_or("E_INTEGRITY: literal control page start")?)?;
    let end=usize::try_from(selection["page"]["endByte"].as_u64().ok_or("E_INTEGRITY: literal control page end")?)?;
    if start>end||end>literal.len()||!literal.is_char_boundary(start)||!literal.is_char_boundary(end){
        return Err("E_INTEGRITY: actual composition literal page".into())
    }
    let mut offset=0usize;let mut result=Vec::new();
    for clause in literal.split("; "){
        let after=offset.checked_add(clause.len()).ok_or("E_LIMIT: exact composition clause extent")?;
        if offset>=start&&after<=end&&measured.terms.iter().any(|term|term==clause){
            result.push(clause.to_owned());
        }
        offset=after.saturating_add(2);
    }
    result.sort();result.dedup();Ok(result)
}
fn dimension(term:&str)->Option<&'static str>{
    [("composition exposure ",["dark","mid","light"]),("composition contrast ",["soft","balanced","strong"]),
        ("composition color ",["muted","balanced","vivid"]),("composition palette ",["cool","neutral","warm"]),
        ("composition contrast focus ",["left","center","right"]),("composition vertical focus ",["upper","middle","lower"]),
        ("composition edge direction ",["horizontal","mixed","vertical"])].into_iter()
        .find_map(|(prefix,choices)|term.strip_prefix(prefix).filter(|v|choices.contains(v)).map(|_|prefix))
}
fn valid_term(term:&str)->bool{dimension(term).is_some()}

/// Assess only an exact requested and exposed literal control against a new
/// generated projection. Any absent measurable property remains unknown,
/// not a failed semantic identity or a beauty judgment.
pub(crate) fn review_observation(requested:&Value,vocabulary:&Value,media:&Tensor,valid:&Tensor,b:&mut Budget<'_>)->Result<Value>{
    use std::collections::BTreeMap;
    if vocabulary["schema"]!=POLICY||vocabulary["qualityAccepted"]!=false||
        vocabulary["actualControlAccuracyVerified"]!=false{
        return Err("E_EVIDENCE: exact acquired ordinary composition vocabulary".into())
    }
    let allowed=vocabulary["trainedVocabulary"].as_array().ok_or("E_EVIDENCE: actual composition vocabulary")?;
    let requested=requested.as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: requested literal composition controls")?;
    let mut dimensions=BTreeSet::new();
    for term in requested{
        let axis=dimension(term.as_str().ok_or("E_TYPE: literal composition term")?).ok_or("E_TYPE: expected known visual control")?;
        if !allowed.contains(term)||!dimensions.insert(axis){return Err("E_SCOPE: untrained or contradictory requested composition control".into())}
    }
    let observed=observe(media,valid,b)?;
    let mut status=BTreeMap::new();
    for term in requested{
        let literal=term.as_str().unwrap();
        let axis=dimension(literal).unwrap();
        let measured=observed.as_ref().and_then(|row|row.terms.iter().find(|t|dimension(t)==Some(axis)));
        status.insert(literal,match measured{Some(v) if v==literal=>"matched",Some(_)=>"unmet",None=>"unknown"});
    }
    Ok(json!({"schema":POLICY,"requested":requested,"observedControls":observed.map(|v|v.terms),"status":status,
        "actualControlAccuracyVerified":false,"qualityAccepted":false,"artisticAcceptance":"unreviewed"}))
}
fn sha(v:&Value)->bool{v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')))}
fn actor(sample:&Value,checkpoint:&Value,detail:bool)->bool{
    // Both the actual literal conditioning parameters and the producing
    // image field must include this successfully consumed source evidence.
    // Detail uses the exact three acquired semantic highband slots; merely
    // optimizing its ordinary codec cannot establish this separate course.
    let Some(sample)=sample.as_str()else{return false};
    let names:&[&str]=if detail{&["parameter/codec.stochastic_detail.semantic.lift.weight",
        "parameter/codec.stochastic_detail.semantic.join.weight","parameter/codec.stochastic_detail.semantic.project.weight"]}
        else{&["parameter/intent.tokens.weight","parameter/output.weight"]};
    names.iter().all(|&name|{
        let p=&checkpoint["parameters"][name];
        p["step"].as_u64().is_some_and(|n|n>0)&&p["acquisition"]["updates"].as_u64().is_some_and(|n|n>0)&&
            p["acquisition"]["objectives"].as_array().is_some_and(|rows|!rows.is_empty())&&
            // The numerical lineage writer retains sorted unique roots.
            // Avoid rescanning millions of prior originals per new sample.
            p["acquisition"]["evidence"].as_array().is_some_and(|rows|
                rows.binary_search_by(|row|row.as_str().unwrap_or("").cmp(sample)).is_ok())
    })
}
fn disjoint(a:&Value,z:&Value)->bool{
    a["originalSha256"]!=z["originalSha256"]&&a["sampleDigest"]!=z["sampleDigest"]&&
        a["groupHashes"].as_array().zip(z["groupHashes"].as_array()).is_some_and(|(a,z)|
            !a.is_empty()&&!z.is_empty()&&a.iter().all(|v|!z.contains(v)))
}
fn add_proof(out:&mut Value,term:&str,proof:Value)->Result<()>{
    if !valid_term(term){return Err("E_INTEGRITY: unknown ordinary composition literal control".into())}
    if out.is_null(){*out=json!({})}
    if out.get(term).is_none(){out[term]=json!([])}
    let proofs=out[term].as_array_mut().ok_or("E_INTEGRITY: retained ordinary composition control evidence")?;
    // Two witnesses suffice for exposing measured *course coverage*. We
    // deliberately do not accumulate unlimited redundant provenance here;
    // the original immutable consumed journal continues to record all
    // optimizer occurrences. No assertion of actual control accuracy.
    if proofs.len()<2&&proofs.iter().all(|prior|disjoint(prior,&proof)){proofs.push(proof)}
    Ok(())
}
/// Only a successfully committed ordinary source-free flow step can teach a
/// literal control. Neither the existence of the source policy nor a queued
/// training sample confers that evidence.
pub(crate) fn record_consumed(out:&mut Value,sample:&Value,graph:&str,step:u64,checkpoint:&Value,b:&mut Budget<'_>)->Result<()>{
    if !super::foundation::role(graph)||sample["partition"]!="construction"{return Ok(())}
    let direction=&sample["artworkDirection"];
    if direction["schema"]!=POLICY||direction["sourcePixelTargetUnchanged"]!=true||
        direction["actualMeasuredComposition"]["schema"]!=POLICY||!actor(&sample["sampleDigest"],checkpoint,false){return Ok(())}
    let Some(terms)=direction["completeObservedControlClauses"].as_array().filter(|v|!v.is_empty())else{return Ok(())};
    let original=&direction["originalSha256"];
    if !sha(original)||!sha(&sample["sampleDigest"])||sample["evidence"].as_array().is_none_or(|rows|!rows.contains(original)){
        return Err("E_INTEGRITY: exact consumed ordinary composition original".into())
    }
    let groups=sample["groups"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_INTEGRITY: exact ordinary composition work groups")?;
    let mut hashes=BTreeSet::new();
    for group in groups{
        b.branch()?;
        hashes.insert(crate::operative::digest_metered("ordinary-composition-source-group",group,&mut |n|b.charge(n,0))?);
    }
    let proof=json!({"schema":POLICY,"sampleDigest":sample["sampleDigest"],"originalSha256":original,
        "groupHashes":hashes,"step":step,"literalPageSha256":direction["contextSelection"]["page"]["literalSha256"]});
    if !sha(&proof["literalPageSha256"]){return Err("E_INTEGRITY: complete measured literal control page digest".into())}
    for term in terms{
        b.branch()?;
        add_proof(out,term.as_str().ok_or("E_TYPE: actual measured literal control")?,proof.clone())?;
    }
    Ok(())
}
/// Ordinary unlabelled full-frame highband lessons can supply exact
/// appearance context. Require the actual visible support and all three
/// semantic highband slot updates, separate from source-free layout.
pub(crate) fn record_detail_consumed(out:&mut Value,sample:&Value,graph:&str,step:u64,checkpoint:&Value,b:&mut Budget<'_>)->Result<()>{
    if graph!="codec"||sample["partition"]!="construction"{return Ok(())}
    let observed=&sample["artworkIndependentDetailObservation"]["ordinaryCompositionControls"];
    if observed["schema"]!=POLICY||observed["qualityAccepted"]!=false||observed["claimsCanonicalTruth"]!=false||
        !actor(&sample["sampleDigest"],checkpoint,true){return Ok(())}
    let active=super::stochastic_detail::source_cells(sample)?;
    if active==0||observed["actualSupportedCells"]!=active{return Ok(())}
    let original=&observed["originalSha256"];
    if !sha(original)||!sha(&sample["sampleDigest"])||sample["evidence"].as_array().is_none_or(|rows|!rows.contains(original)){
        return Err("E_INTEGRITY: exact consumed detail composition original".into())
    }
    let groups=sample["groups"].as_array().filter(|rows|!rows.is_empty()).ok_or("E_INTEGRITY: actual ordinary detail source groups")?;
    let mut hashes=BTreeSet::new();
    for group in groups{
        b.branch()?;
        hashes.insert(crate::operative::digest_metered("ordinary-composition-source-group",group,&mut |n|b.charge(n,0))?);
    }
    let proof=json!({"schema":POLICY,"sampleDigest":sample["sampleDigest"],"originalSha256":original,
        "groupHashes":hashes,"step":step,"actualSupportedCells":active});
    for term in observed["literalControls"].as_array().ok_or("E_INTEGRITY: ordinary measured detail controls")?{
        b.branch()?;
        add_proof(out,term.as_str().ok_or("E_TYPE: actual measured detail composition control")?,proof.clone())?;
    }
    Ok(())
}
/// Reuse evidence only when the exact numerical bank still contains the
/// relevant acquired input and output roots. Signed predecessor retention
/// is evidence continuity, not an independent new teaching observation.
fn retained_role(current:&Value,inherited:&Value,checkpoint:&Value,detail:bool,b:&mut Budget<'_>)->Result<Value>{
    let mut out=Value::Null;
    for bank in [inherited,current]{
        for (term,proofs) in bank.as_object().into_iter().flat_map(|m|m.iter()){
            for proof in proofs.as_array().into_iter().flatten(){
                b.branch()?;
                if proof["schema"]==POLICY&&sha(&proof["sampleDigest"])&&sha(&proof["originalSha256"])&&
                    actor(&proof["sampleDigest"],checkpoint,detail){add_proof(&mut out,term,proof.clone())?}
            }
        }
    }
    Ok(out)
}
pub(crate) fn retained(current:&Value,inherited:&Value,checkpoint:&Value,b:&mut Budget<'_>)->Result<Value>{
    retained_role(current,inherited,checkpoint,false,b)
}
pub(crate) fn retained_detail(current:&Value,inherited:&Value,checkpoint:&Value,b:&mut Budget<'_>)->Result<Value>{
    retained_role(current,inherited,checkpoint,true,b)
}
fn trained_terms(actual:&Value)->Vec<&String>{
    actual.as_object().into_iter().flat_map(|m|m.iter()).filter(|(_,r)|
        r.as_array().is_some_and(|v|v.len()==2&&disjoint(&v[0],&v[1])))
        .map(|(term,_)|term).collect()
}
pub(crate) fn detail_vocabulary(current:&Value,inherited:&Value,checkpoint:&Value,b:&mut Budget<'_>)->Result<Value>{
    let actual=retained_detail(current,inherited,checkpoint,b)?;
    Ok(json!(trained_terms(&actual)))
}
pub(crate) fn vocabulary(current:&Value,inherited:&Value,checkpoint:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let actual=retained(current,inherited,checkpoint,b)?;
    let vocabulary=trained_terms(&actual);
    if vocabulary.is_empty(){return Ok(None)}
    Ok(Some(json!({"schema":POLICY,"trainedVocabulary":vocabulary,
        "independentConsumedSourcesPerControl":2,"actualControlAccuracyVerified":false,
        "qualityAccepted":false,"claimsCanonicalTruth":false})))
}
/// Exact explicitly requested controls and the actual detail-specific
/// acquisition vocabulary must overlap. A generic full-source exposure
/// alone does not authorize an unlearned highband semantic intervention.
pub(crate) fn detail_cues(requested:&Value,vocabulary:&Value)->Result<Vec<super::stochastic_detail::Cue>>{
    let trained=vocabulary["trainedDetailVocabulary"].as_array().ok_or("E_SCOPE: actual acquired detail vocabulary")?;
    let base=vocabulary["trainedVocabulary"].as_array().ok_or("E_SCOPE: actual acquired source-free vocabulary")?;
    let rows=requested.as_array().ok_or("E_TYPE: explicit detail composition controls")?;
    let mut axes=BTreeSet::new();let mut result=Vec::new();
    for value in rows{
        let term=value.as_str().ok_or("E_TYPE: literal detail composition control")?;
        let axis=dimension(term).ok_or("E_TYPE: known detail composition control")?;
        if !axes.insert(axis)||!trained.contains(value)||!base.contains(value){return Err("E_SCOPE: contradictory or unacquired detail composition control".into())}
        result.push(super::stochastic_detail::Cue{term:term.to_owned(),bounds:None});
    }
    Ok(result)
}
/// A signed teacher-only successor admits more genuine ordinary observations
/// through the same actual learning graph and all inherited parameter states.
pub(crate) fn construct(old:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let a=&old["architecture"];
    if !matches!(a["profile"].as_str(),Some("E01"|"E02")){return Ok(None)}
    let profile=&a["source"]["imageProfile"];
    let policy=&profile["corpusFlowProjection"]["selfSupervision"];
    if !super::foundation_context::enabled(profile)||!super::typed_observation::numeric_enabled(profile)||
        policy.get("ordinaryCompositionControls").is_some(){return Ok(None)}
    crate::native_session::verify_artwork_corpus_heads(a,b)?;
    let size=crate::native_program::value_bytes(old,b.limits.memory_bytes,0)?;
    if size.checked_mul(3).and_then(|v|v.checked_add(65536)).is_none_or(|v|v>b.limits.memory_bytes){
        return Err("E_RESOURCE_EXHAUSTED: ordinary composition teacher metadata".into())
    }
    let mut next=old.clone();
    next["architecture"]["source"]["imageProfile"]["corpusFlowProjection"]["selfSupervision"]["ordinaryCompositionControls"]=json!(POLICY);
    Ok(Some(next))
}
pub(crate) fn exact_successor(old:&Value,next:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    if construct(old,b)?.as_ref()!=Some(next){
        return Err("E_INCOMPATIBLE: ordinary composition teacher changed the retained graph or optimizer".into())
    }
    Ok(BTreeSet::new())
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]fn ordinary_controls_follow_observed_not_padded_extent()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let shape=vec![1,4,8,12];let n=96;
        let mut media=Tensor::new(shape.clone(),vec![-1.;4*n])?;
        let mut valid=Tensor::new(shape,vec![0.;4*n])?;
        for y in 1..7{for x in 2..10{
            let i=y*12+x;
            for k in 0..4{valid.values[k*n+i]=1.}
            media.values[3*n+i]=1.;
            // A narrow bright line in the left half, no semantic labels.
            if x==3{for k in 0..3{media.values[k*n+i]=1.;}}
        }}
        let a=observe(&media,&valid,&mut b)?.unwrap();
        assert!(a.terms.contains(&"composition contrast focus left".to_owned()));
        // Change just unobserved padding, not the actual original.
        for i in 0..n{if valid.values[i]==0.{for k in 0..4{media.values[k*n+i]=1.}}}
        let z=observe(&media,&valid,&mut b)?.unwrap();
        assert_eq!(a.fields,z.fields);assert_eq!(a.terms,z.terms);
        // Same pixels shifted to the opposite side should teach a different
        // composition rather than share the same source control.
        for y in 1..7{for x in 2..10{let i=y*12+x;for k in 0..3{media.values[k*n+i]=if x==8{1.}else{-1.};}}}
        let z=observe(&media,&valid,&mut b)?.unwrap();
        assert!(z.terms.contains(&"composition contrast focus right".to_owned()));
        Ok(())
    }
    #[test]fn complete_control_exposure_needs_actual_numeric_update_and_two_disjoint_originals()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits::default(),&stop);
        let term="composition exposure dark";let other="composition palette warm";
        let observed=Observation{fields:json!({"schema":POLICY}),terms:vec![term.into(),other.into()]};
        let literal=format!("{term}; {other}");
        let partial=json!({"page":{"startByte":1,"endByte":literal.len()}});
        assert_eq!(complete_controls(&literal,&partial,&observed)?,vec![other.to_owned()]);
        let sample=|i:usize,group:&str|{
            let root=format!("{i:064x}");let original=format!("{:064x}",i+100);
            json!({"sampleDigest":root,"partition":"construction","groups":[group],"evidence":[original,root],
                "artworkDirection":{"schema":POLICY,"sourcePixelTargetUnchanged":true,
                    "actualMeasuredComposition":observed.fields,"completeObservedControlClauses":[term],
                    "originalSha256":original,"contextSelection":{"page":{"literalSha256":"a".repeat(64)}}}})
        };
        let acquired=|i:usize|json!({"step":1,"acquisition":{"updates":1,"objectives":["actual"],"evidence":(1..=i).map(|i|format!("{i:064x}")).collect::<Vec<_>>()}});
        let cp=json!({"parameters":{"parameter/intent.tokens.weight":acquired(3),"parameter/output.weight":acquired(2)}});
        let mut proofs=Value::Null;
        record_consumed(&mut proofs,&sample(1,"source-group-A"),"image-flow",1,&cp,&mut b)?;
        record_consumed(&mut proofs,&sample(2,"source-group-A"),"image-flow",2,&cp,&mut b)?;
        // A genuine independent original without actual output update is not
        // a learned exposure. Two rotations of the same group are not two.
        record_consumed(&mut proofs,&sample(3,"source-group-B"),"image-flow",3,&cp,&mut b)?;
        assert!(vocabulary(&proofs,&Value::Null,&cp,&mut b)?.is_none());
        let next=json!({"parameters":{"parameter/intent.tokens.weight":acquired(3),"parameter/output.weight":acquired(3)}});
        record_consumed(&mut proofs,&sample(3,"source-group-B"),"image-flow",3,&next,&mut b)?;
        let actual=vocabulary(&proofs,&Value::Null,&next,&mut b)?.unwrap();
        assert_eq!(actual["trainedVocabulary"],json!([term]));
        assert_eq!(actual["actualControlAccuracyVerified"],false);
        // Retained predecessor evidence is admitted only by the actual
        // compatible later checkpoint. Its absence cannot be synthesized.
        assert!(vocabulary(&Value::Null,&proofs,&next,&mut b)?.is_some());
        assert!(vocabulary(&Value::Null,&proofs,&cp,&mut b)?.is_none());
        Ok(())
    }
    #[test]fn ordinary_control_course_never_requires_tags_or_suppresses_existing_routes(){
        let sample=Observation{fields:json!({}),terms:vec!["composition contrast soft".into(),"composition palette warm".into()]};
        assert_eq!(course(&[],Some(&sample),0,true).terms,sample.terms);
        let tags=vec!["observed tag fog".into(),"character literal".into()];
        let both=course(&tags,Some(&sample),1,true);
        assert!(both.observe_structure&&both.terms.contains(&tags[0])&&both.terms.contains(&sample.terms[0]));
        assert_eq!(course(&tags,Some(&sample),2,true).terms,tags);
        assert_eq!(course(&tags,Some(&sample),3,true).mode,"unconditioned");
        assert!(!course(&tags,Some(&sample),3,false).terms.is_empty());
        assert_eq!(course(&tags,None,0,false).terms,tags);
    }
}
