//! Fit full-resolution detail, conditional on support at a coarser scale.
//! The coefficient is estimated once per work, so neither the number of
//! tiles nor the number of pixels gives a single original extra votes.
use crate::{operative::Budget,visual_transfer::Rgb,Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};
#[path="visual_induction.rs"] mod induction;
#[path="visual_illumination.rs"] mod illumination;

#[derive(Clone,serde::Serialize,serde::Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Field{
    // Spatial cells for Theme, orientation for Style, paired gain
    // for Methodology. None means insufficient or conflicting evidence.
    #[serde(default,skip_serializing_if="Option::is_none")]
    pub(crate) lift:Option<crate::visual_lift::Predictor>,
    #[serde(default,skip_serializing_if="Option::is_none")]
    pub(crate) chroma_lift:Option<crate::visual_lift::ChromaticPredictor>,
    #[serde(default,skip_serializing_if="Option::is_none")]
    pub(crate) native_contour:Option<crate::visual_structure::contour::NativeContour>,
    #[serde(default,skip_serializing_if="Option::is_none")]
    program:Option<induction::Program>,
    #[serde(default,skip_serializing_if="Option::is_none")]
    illumination:Option<illumination::Study>,
    estimates:Vec<Option<[f64;3]>>,
}
impl Field{
    // A refinement tile is not a new composition. Its parent layout has
    // already received the lighting law in whole-image coordinates.
    pub(crate) fn local_only(&mut self){self.illumination=None;}
    pub(crate) fn check(&self,role:&str)->bool{
        self.native_contour.as_ref().is_none_or(|m|role=="K04"&&m.check())&&self.illumination.as_ref().is_none_or(|m|m.check(role))&&
        self.program.as_ref().is_none_or(|p|p.check(role))&&self.lift.as_ref().is_none_or(|m|role=="K04"&&m.check())&&self.chroma_lift.as_ref().is_none_or(|m|role=="K04"&&m.check())&&self.estimates.len()==(if role=="K04"{4}else{16})&&self.estimates.iter().flatten().all(|v|
            v.iter().all(|x|x.is_finite()&&x.abs()<=16.)&&v[1]>=0.&&v[2]>=0.)
    }
}
fn median(v:&mut [f64])->f64{
    v.sort_by(f64::total_cmp);
    (v[v.len()/2]+v[(v.len()-1)/2])*0.5
}
fn dimension(row:&Value,name:&str)->Result<u64>{
    row[name].as_u64().filter(|n|(1..=1048576).contains(n)).ok_or_else(||"E_SHAPE: source dimension".into())
}
// The sealed source rows remain in ingestion order. Extra room covers the
// signed object and its encoding, actual signature/index data and fitting
// scratch. K01 may need every pair of 48 landmark positions per view.
// No limit is inferred from the size of the *original image*.
pub(crate) fn survey_workspace(bank:&Value,role:&str,b:&mut Budget<'_>)->Result<u64>{
    let rows=bank.as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: empty raster survey")?;
    let n=rows.len()as u64;
    let per_row=match role{
        "K01"=>16_384+48*47/2*16, // capacity for the 1128 ratio series
        "K02"|"K03"|"K04"=>16_384,
        _=>return Err("E_SCOPE: this derivative cannot consume visual surveys".into())
    };
    // The signed profile / observation program is one CBOR record. Keep
    // its original item limit; reject even the minimum cells if impossible.
    if rows.len()>crate::neutral::cbor::Limits::default().items/(16*14){
        return Err("E_LIMIT: full regional bank exceeds the signed record format".into())
    }
    b.charge(n.checked_mul(2048).ok_or("E_LIMIT: survey accounting")?,0)?;
    let mut footprint=0u64;
    for row in rows{
        b.check()?;
        let size=crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?;
        footprint=footprint.checked_add(size).ok_or("E_LIMIT: survey tree extent")?;
    }
    footprint.checked_mul(2).and_then(|t|t.checked_add(n.checked_mul(per_row)?))
        .filter(|t|*t<=b.limits.memory_bytes)
        .ok_or_else(||"E_RESOURCE_EXHAUSTED: all survey descriptors, index and signed readback must fit".into())
}

// A strict coordinate match is not transitive. Keep *only* the same first
// representatives as the historical scan. Each indexed coordinate is a
// necessary condition, never proof. The 1/128 buckets are wider than the
// 1/255 distance, so the containing and two adjacent buckets cannot lose
// a match, even at zero, signed boundaries or a negative coordinate.
pub(crate) struct SurveyGroups{
    values:Vec<Box<[f64]>>,
    columns:[BTreeMap<i16,Vec<usize>>;6],
    width:usize,
}
impl SurveyGroups{
    pub(crate) fn new(width:usize)->Self{
        Self{values:Vec::new(),columns:std::array::from_fn(|_|BTreeMap::new()),width}
    }
    pub(crate) fn into_values(self)->Vec<Box<[f64]>>{self.values}
    pub(crate) fn insert(&mut self,v:Vec<f64>,b:&mut Budget<'_>)->Result<bool>{
        if v.len()!=self.width||!matches!(self.width,64|128|144)||
            v.iter().any(|x|!x.is_finite()||x.abs()>16.){
            return Err("E_INTEGRITY: invalid regional fingerprint".into())
        }
        let keys:[i16;6]=std::array::from_fn(|k|(128.*v[(11+37*k)%self.width]).floor()as i16);
        let mut best=usize::MAX;let mut axis=0;
        b.charge(2048,0)?;
        for (k,slot) in keys.into_iter().enumerate(){
            let size=self.columns[k].range(slot-1..=slot+1).map(|(_,ids)|ids.len()).sum::<usize>();
            if size<best{best=size;axis=k;}
        }
        let slot=keys[axis];
        for (_,ids) in self.columns[axis].range(slot-1..=slot+1){
            for chunk in ids.chunks(32){
                b.charge((chunk.len()*self.width*6)as u64,0)?;
                if chunk.iter().any(|&i|self.values[i].iter().zip(&v).all(|(x,y)|(x-y).abs()<1./255.)){
                    return Ok(false)
                }
            }
        }
        let i=self.values.len();
        self.values.try_reserve(1)?;
        for (column,key) in self.columns.iter_mut().zip(keys){
            let ids=column.entry(key).or_default();ids.try_reserve(1)?;ids.push(i);
        }
        self.values.push(v.into_boxed_slice());Ok(true)
    }
}

pub(crate) fn fit(bank:&Value,role:&str,prior:&Value,previous:&Value,b:&mut Budget<'_>)->Result<(Option<Field>,Value)>{
    let rows=bank.as_array().filter(|r|!r.is_empty()).ok_or("E_LIMIT: invalid raster collection")?;
    let paired=role=="K02";let style=role=="K04";let theme=role=="K03";let bins=if style{4}else{16};
    let mut ids=BTreeSet::new();let mut clusters=SurveyGroups::new(if paired{128}else{64});
    let mut accepted=Vec::new();let mut duplicates=Vec::new();let mut pixels=0u64;let mut pending=None;
    let mut focus=Vec::new();
    for (index,row) in rows.iter().enumerate(){
        b.charge(16384,0)?;
        let w=dimension(row,"width")?;let h=dimension(row,"height")?;
        let root=row["sha256"].as_str().ok_or("E_TYPE: original digest")?;
        let _:crate::neutral::identity::Digest=root.parse()?;
        let _:crate::neutral::identity::Digest=crate::operative::field(row,"coverageDigest")?.parse()?;
        if row["schema"]!="asterion.raster-survey/1"||row["covered"]!=w*h||!ids.insert(root){
            return Err("E_EVIDENCE: duplicate or incomplete original".into())
        }
        pixels=pixels.checked_add(w*h).ok_or("E_LIMIT: cumulative survey pixels")?;
        let cells:Vec<[f64;14]>=serde_json::from_value(row["cells"].clone())?;
        if cells.len()!=16||cells.iter().flatten().any(|x|!x.is_finite()||x.abs()>4.){
            return Err("E_INTEGRITY: raster summary".into())
        }
        let mut signature=Vec::new();let mut sample=vec![None;bins];
        let mut angular=[0.;4];let mut edge=0.;
        for (i,c) in cells.iter().enumerate(){
            if c[4]<0.||c[5]<0.||c[7]<0.||c[10..].iter().any(|x|*x<0.){return Err("E_RANGE: raster energy".into())}
            signature.extend_from_slice(&c[1..4]);signature.push(libm::sqrt(c[4]));
            for k in 0..4{angular[k]+=c[10+k];edge+=c[10+k];}
            if !style&&c[5]>1e-7{
                let ratio=libm::sqrt(c[4]/c[5]).clamp(0.01,4.);
                let coherence=(c[6]/libm::sqrt((c[4]*c[5]).max(1e-16))).clamp(-1.,1.);
                let material=libm::sqrt(c[7]/(c[5]+1e-6)).min(4.);
                sample[i]=Some([libm::log(ratio),coherence,material]);
            }
        }
        if style&&edge>1e-6{
            for k in 0..4{
                // Weight each cell by its gradient contribution in this
                // direction, instead of learning the subject's silhouette.
                let mut m=[0.;3];let mut mass=0.;
                for c in &cells{
                    if c[5]<1e-7{continue}
                    let weight=c[10+k];
                    m[0]+=weight*libm::log(libm::sqrt(c[4]/c[5]).clamp(0.01,4.));
                    m[1]+=weight*(c[6]/libm::sqrt((c[4]*c[5]).max(1e-16))).clamp(-1.,1.);
                    m[2]+=weight*libm::sqrt(c[7]/(c[5]+1e-6)).min(4.);
                    mass+=weight;
                }
                if mass>1e-7&&angular[k]>edge*0.001{sample[k]=Some(m.map(|v|v/mass));}
            }
        }
        if paired&&index%2==0{pending=Some((w,h,sample,signature));continue}
        if let Some((a,z,input,before))=pending.take(){
            if (w,h)!=(a,z){return Err("E_FRAME: aligned pair extents differ".into())}
            signature.extend(before);
            for (p,q) in sample.iter_mut().zip(input){
                *p=match (*p,q){(Some(y),Some(x))=>Some([y[0]-x[0],y[1],y[2]]),_=>None};
            }
        }
        if !clusters.insert(signature,b)?{
            duplicates.push(index);continue
        }
        accepted.push((index,sample));
        if focus.len()<8{focus.push(json!({"source":root,"point":row["focus"],"size":[w,h]}));}
    }
    drop(clusters);
    if pending.is_some(){return Err("E_INCOMPLETE: missing paired source".into())}
    let mut report=json!({"originals":rows.len(),"pixels":pixels,"independentGroups":accepted.len(),
        "nearDuplicates":duplicates,"focus":focus,"supported":0,"conflicts":[]});
    if accepted.len()<3||!matches!(role,"K02"|"K03"|"K04"){return Ok((None,report))}
    let all_indices=accepted.iter().map(|r|r.0).collect::<Vec<_>>();
    // The full-resolution detail bank is append-only. A retained final
    // comparison is not allowed to become a training original simply
    // because new works appeared at the end of the bank.
    let mut previous_controls=BTreeSet::<String>::new();
    let previous_count=if style||theme{previous["surveys"].as_array().map_or(0,Vec::len)}else{0};
    if previous_count>0{
        let old=&previous["evaluation"]["survey"];
        if let Some(roots)=old[if style{"styleDetailPartition"}else{"themeDetailPartition"}]["heldRoots"].as_array(){
            for root in roots{
                let root=root.as_str().ok_or("E_EVIDENCE: exact retained style detail control")?;
                if !rows[..previous_count].iter().any(|r|r["sha256"]==root)||!previous_controls.insert(root.into()){
                    return Err("E_EVIDENCE: changed retained style detail controls".into())
                }
            }
        }else if let Some(i)=old["selectionIndex"].as_u64(){
            // The earlier signed study did not retain an explicit roster.
            // Recover only the actual selected source, never infer labels
            // or re-designate any earlier teaching row.
            if i>=previous_count as u64{return Err("E_EVIDENCE: retained regional selection index".into())}
            previous_controls.insert(crate::operative::field(&rows[i as usize],"sha256")?.to_owned());
            // Legacy fits skipped an unavailable moment vector. Their
            // actual last available row was therefore potentially another
            // original, independently recoverable from the signed order
            // and exact recorded duplicate exclusions. Reserve it too.
            let excluded=old["nearDuplicates"].as_array().into_iter().flatten().filter_map(Value::as_u64).collect::<BTreeSet<_>>();
            for (name,qualified) in [("lift",style&&old["lift"]["distinct"].as_u64().unwrap_or(0)>=3),
                ("chromaLift",style&&(old["chromaLift"]["redGreen"]["distinct"].as_u64().unwrap_or(0)>=3||
                    old["chromaLift"]["blueGreen"]["distinct"].as_u64().unwrap_or(0)>=3))]{
                if qualified{
                    if let Some((_,row))=rows[..previous_count].iter().enumerate().rev().find(|(j,row)|
                        !excluded.contains(&(*j as u64))&&row.get(name).is_some()){
                        previous_controls.insert(crate::operative::field(row,"sha256")?.to_owned());
                    }
                }
            }
        }
    }
    let old_indices=all_indices.iter().copied().filter(|&i|rows[i]["sha256"].as_str().is_some_and(|s|previous_controls.contains(s))).collect::<BTreeSet<_>>();
    if old_indices.len()!=previous_controls.len(){return Err("E_EVIDENCE: a retained regional detail control lost its distinct source".into())}
    let previous_regional_controls=if theme{accepted.iter().filter(|(i,_)|old_indices.contains(i)).cloned().collect::<Vec<_>>()}else{vec![]};
    if (style||theme)&&previous_count>0{
        accepted.retain(|(i,_)|!old_indices.contains(i));
        if accepted.len()<3||accepted.last().is_none_or(|(i,_)|*i<previous_count){
            let retained=prior.pointer("/structure/field").map(|v|serde_json::from_value::<Field>(v.clone())).transpose()?;
            report[if style{"styleDetailPartition"}else{"themeDetailPartition"}]=json!({
                "schema":if style{"asterion.k04-detail-partition/1"}else{"asterion.k03-detail-partition/1"},"heldRoots":previous_controls,
                "newDistinctControl":false,"earlierControlsNonRegressed":true,"newControlImproved":false,
                "priorControlsUsedForFitting":false});
            if theme{
                // These separate signed mechanisms and their original
                // independently reserved comparison roots remain exact.
                for key in ["illumination","induction"]{if let Some(value)=previous["evaluation"]["survey"].get(key){report[key]=value.clone();}}
                report["retainedThemeFieldWithoutNewControl"]=json!(true);
            }
            return Ok((retained,report))
        }
    }
    let (check,train)=accepted.split_last().ok_or("E_INCOMPLETE: regional comparison")?;
    report["selectionIndex"]=json!(check.0);
    if style||theme{
        let mut held=previous_controls.clone();
        let selection_root=crate::operative::field(&rows[check.0],"sha256")?;
        held.insert(selection_root.to_owned());
        let fit_roots=train.iter().map(|r|rows[r.0]["sha256"].clone()).collect::<Vec<_>>();
        report[if style{"styleDetailPartition"}else{"themeDetailPartition"}]=json!({
            "schema":if style{"asterion.k04-detail-partition/1"}else{"asterion.k03-detail-partition/1"},"heldRoots":held,"selectedRoot":selection_root,
            "fitRoots":fit_roots,"newDistinctControl":true,"priorControlsUsedForFitting":false});
    }
    let mut estimates=vec![None;bins];let mut conflicts=Vec::new();
    for j in 0..bins{
        let mut v=train.iter().filter_map(|r|r.1[j]).collect::<Vec<_>>();
        let Some(reference)=check.1[j]else{continue};
        if v.len()<2{continue}
        let mut estimate=[0.;3];
        for i in 0..3{estimate[i]=median(&mut v.iter().map(|x|x[i]).collect::<Vec<_>>());}
        for item in &mut v{item[0]=(item[0]-estimate[0]).abs();}
        let mad=median(&mut v.iter().map(|x|x[0]).collect::<Vec<_>>());
        if (reference[0]-estimate[0]).abs()>3.*mad.max(0.05)||mad>0.5||
            (paired&&(reference[0]-estimate[0]).abs()>=reference[0].abs()){
            conflicts.push(j);continue
        }
        estimates[j]=Some([estimate[0],(1.+estimate[1]).clamp(0.,2.)/(2.+mad),estimate[2]]);
    }
    if theme{
        // The prior regional held-out originals are not training inputs in
        // a later revision. Protect each previously usable cell against
        // loss of evidence and against regression on its actual prior and
        // fresh independent controls; protect the two measured components
        // separately (log fine/broad ratio and material residual).
        let old=prior.pointer("/structure/field").map(|v|serde_json::from_value::<Field>(v.clone())).transpose()?;
        if old.as_ref().is_some_and(|f|!f.check(role)){return Err("E_INTEGRITY: retained Theme field".into())}
        let mut decisions=Vec::new();let mut improved=0usize;
        if let Some(old)=old.as_ref(){
            for j in 0..bins{
                let Some(incumbent)=old.estimates[j]else{continue};
                let proposal=estimates[j];
                let mut old_controls=0usize;let mut safe=true;let mut strict=false;
                let mut worst_prior_delta=[f64::NEG_INFINITY;2];let mut fresh_comparison=Value::Null;
                if let Some(candidate)=proposal{
                    for (i,actual) in previous_regional_controls.iter().map(|(i,s)|(*i,s[j]))
                        .chain(std::iter::once((check.0,check.1[j]))){
                        b.charge(1,0)?;
                        let Some(reference)=actual else{continue};
                        let prior_loss=[(incumbent[0]-reference[0]).abs(),(incumbent[2]-reference[2]).abs()];
                        let next_loss=[(candidate[0]-reference[0]).abs(),(candidate[2]-reference[2]).abs()];
                        let passed=(0..2).all(|k|next_loss[k]<=prior_loss[k]+1e-12);
                        if i!=check.0{
                            old_controls+=1;
                            for k in 0..2{worst_prior_delta[k]=worst_prior_delta[k].max(next_loss[k]-prior_loss[k]);}
                        }else{
                            if passed&&(0..2).any(|k|next_loss[k]+1e-12<prior_loss[k]){strict=true;}
                            fresh_comparison=json!({"source":rows[i]["sha256"],"priorLoss":prior_loss,"proposalLoss":next_loss,"nonRegression":passed});
                        }
                        safe&=passed;
                    }
                }
                let adopt=proposal.is_some()&&safe&&strict&&old_controls>0&&check.1[j].is_some();
                if adopt{improved+=1;}else{estimates[j]=Some(incumbent);}
                decisions.push(json!({"cell":j,"decision":if adopt{"updated"}else{"retained"},
                    "earlierControls":old_controls,"worstEarlierLossChange":if old_controls>0{json!(worst_prior_delta)}else{Value::Null},
                    "newControlImproved":adopt,"newControlComparison":fresh_comparison}));
            }
        }
        report["themeDetailPartition"]["earlierControlsNonRegressed"]=json!(true);
        report["themeDetailPartition"]["newControlImproved"]=json!(improved>0);
        report["themeDetailPartition"]["cellComparisons"]=json!(decisions);
    }
    report["supported"]=json!(estimates.iter().flatten().count());report["conflicts"]=json!(conflicts);
    let lift=if style{
        let old=prior.pointer("/structure/field/lift").map(|v|serde_json::from_value::<crate::visual_lift::Predictor>(v.clone())).transpose()?;
        if old.as_ref().is_some_and(|p|!p.check()){return Err("E_INTEGRITY: previous reconstruction filter".into())}
        let (predictor,selection)=crate::visual_lift::fit(rows,accepted.iter().map(|r|r.0),old.as_ref(),b)?;
        report["lift"]=selection;predictor
    }else{None};
    let indices=accepted.iter().map(|r|r.0).collect::<Vec<_>>();
    let chroma_lift=if style{
        let old=prior.pointer("/structure/field/chroma_lift").map(|v|serde_json::from_value::<crate::visual_lift::ChromaticPredictor>(v.clone())).transpose()?;
        if old.as_ref().is_some_and(|p|!p.check()){return Err("E_INTEGRITY: previous chromatic detail law".into());}
        let (model,selection)=crate::visual_lift::fit_chromatic(rows,&indices,old.as_ref(),b)?;
        if indices.iter().any(|&i|rows[i].get("chromaLift").is_some())||old.is_some(){report["chromaLift"]=selection;}
        model
    }else{None};
    let illumination=if matches!(role,"K03"|"K04"){
        let (study,observation)=illumination::learn(rows,if style||theme{&all_indices}else{&indices},role,prior,b)?;
        report["illumination"]=observation;
        study
    }else{None};
    let native_contour=if style{
        let old=prior.pointer("/structure/field/native_contour").map(|v|serde_json::from_value(v.clone())).transpose()?;
        let (law,evidence)=crate::visual_structure::contour::fit_original(rows,&indices,old,b)?;
        report["nativeContour"]=evidence;law
    }else{None};
    // Preserve the induction program's separately recorded held works
    // across editions too. They remain the final two comparison rows of
    // that program, irrespective of how much new source data arrived.
    let induction_indices=if style||theme{
        let old=previous["evaluation"]["survey"]["induction"]["selection"].as_array();
        let mut order=indices.clone();
        if let Some(old)=old{
            let retained=old.iter().map(|r|->Result<usize>{
                let root=crate::operative::field(r,"source")?;
                all_indices.iter().copied().find(|&i|rows[i]["sha256"]==root).ok_or_else(||"E_EVIDENCE: prior regional program control changed".into())
            }).collect::<Result<Vec<_>>>()?;
            if retained.len()==2&&retained[0]!=retained[1]{
                order.retain(|i|!retained.contains(i));order.extend(retained);
            }
        }
        order
    }else{indices};
    let (program,selection)=induction::discover(rows,induction_indices,role,prior,b)?;
    report["induction"]=selection;
    let field=Field{estimates,lift,chroma_lift,native_contour,program,illumination};
    if style{
        let previous_field=prior.pointer("/structure/field").map(|v|serde_json::from_value::<Field>(v.clone())).transpose()?;
        let controls=old_indices.iter().map(|&i|&rows[i]).collect::<Vec<_>>();
        let (safe,comparison)=crate::visual_lift::retained_controls(&controls,
            previous_field.as_ref().and_then(|f|f.lift.as_ref()),field.lift.as_ref(),
            previous_field.as_ref().and_then(|f|f.chroma_lift.as_ref()),field.chroma_lift.as_ref(),b)?;
        let supported=|report:&Value|report["directions"].as_array().is_some_and(|rows|rows.iter().any(|r|
            r["decision"]=="updated"&&r["generalization"]["finalControlPassed"]==true));
        let gain=supported(&report["lift"])||supported(&report["chromaLift"]["redGreen"])||supported(&report["chromaLift"]["blueGreen"]);
        report["styleDetailPartition"]["earlierControlsNonRegressed"]=json!(safe);
        report["styleDetailPartition"]["newControlImproved"]=json!(gain);
        report["styleDetailPartition"]["earlierControlComparisons"]=comparison;
        if !safe{return Ok((previous_field,report))}
    }
    Ok((Some(field),report))
}

fn measure(v:&[Rgb],i:usize,w:usize,h:usize)->(Rgb,f64,usize){
    let (x,y)=(i%w,i/w);
    let light=|p:Rgb|p[0]*0.2126+p[1]*0.7152+p[2]*0.0722;
    let around=|r:usize|[v[y*w+x.saturating_sub(r)],v[y*w+(x+r).min(w-1)],v[y.saturating_sub(r)*w+x],v[(y+r).min(h-1)*w+x]];
    let a=around(1);let wide=around(4);
    let dx=light(a[1])-light(a[0]);let dy=light(a[3])-light(a[2]);
    let dir=if dx.abs()>2.*dy.abs(){0}else if dy.abs()>2.*dx.abs(){1}else if dx*dy<0.{2}else{3};
    let fine=std::array::from_fn(|c|v[i][c]-0.25*a.iter().map(|p|p[c]).sum::<f64>());
    (fine,light(v[i])-wide.map(light).iter().sum::<f64>()*0.25,dir)
}
// The trained residual uses both fine and broad cross stencils. A missing
// sample is not a zero-colour observation; no estimate is made there.
fn field_support(i:usize,w:usize,h:usize,visible:Option<&[bool]>)->bool{
    let Some(mask)=visible else{return true};
    if !mask[i]{return false}
    let (x,y)=(i%w,i/w);
    [1usize,4].into_iter().all(|r|[
        y*w+x.saturating_sub(r),y*w+(x+r).min(w-1),
        y.saturating_sub(r)*w+x,(y+r).min(h-1)*w+x
    ].into_iter().all(|j|mask[j]))
}
pub(crate) fn render(source:&[Rgb],target:&mut [Rgb],w:usize,h:usize,fields:&[(&str,&Field,f64)],b:&mut Budget<'_>)->Result<()>{
    render_visible(source,target,w,h,fields,None,b)
}
pub(crate) fn render_visible(source:&[Rgb],target:&mut [Rgb],w:usize,h:usize,fields:&[(&str,&Field,f64)],visible:Option<&[bool]>,b:&mut Budget<'_>)->Result<()>{
    if fields.is_empty()||w.min(h)<9{return Ok(())}
    b.charge(source.len()as u64*1200,0)?;
    let control=induction::control(source,w,h,fields,visible,b)?;
    let mut energies=[[0f64;2];20];
    for i in 0..source.len(){
        if i%2048==0{b.check()?}
        if !field_support(i,w,h,visible){continue}
        let (p,broad,dir)=measure(source,i,w,h);
        let fine=p[0]*0.2126+p[1]*0.7152+p[2]*0.0722;
        for j in [4*(4*(i/w)/h)+4*(i%w)/w,16+dir]{energies[j][0]+=fine*fine;energies[j][1]+=broad*broad;}
    }
    for (i,p) in target.iter_mut().enumerate(){
        if i%2048==0{b.check()?}
        if !field_support(i,w,h,visible){continue}
        let (fine,_,dir)=measure(source,i,w,h);
        let cell=4*(4*(i/w)/h)+4*(i%w)/w;
        let mut sum=0.;let mut mass=1.;let mut chroma=0.;
        for &(role,field,g) in fields{
            let j=if role=="K04"{dir}else{cell};
            let Some([aim,confidence,material])=field.estimates[j]else{continue};
            let [a,z]=energies[if role=="K04"{16+j}else{j}];
            if a<1e-8||z<1e-8{continue}
            let residual=if role=="K02"{aim}else{aim-0.5*libm::log(a/z)};
            sum+=confidence*g*residual.clamp(-0.7,0.7);mass+=confidence*g;
            chroma+=confidence*g*material/(1.+material);
        }
        let gain=libm::exp(sum/mass+control[cell])-1.;
        let y=0.2126*fine[0]+0.7152*fine[1]+0.0722*fine[2];
        for c in 0..3{p[c]=(p[c]+gain*(y+(fine[c]-y)*chroma/mass)).clamp(0.,1.);}
    }
    if visible.is_some(){Ok(())}else{illumination::apply(target,w,h,fields,b)}
}

#[cfg(test)]
mod survey_index_tests{
    use super::*;
    use crate::operative::Limits;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn indexed_groups_equal_ingestion_order_scan_across_signed_boundaries_and_long_banks()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:1_000_000_000,..Limits::default()},&cancel);
        for width in [64,128,144]{
            let mut groups=SurveyGroups::new(width);
            let mut expected=Vec::<Vec<f64>>::new();
            for i in -350..351{
                let position=i as f64/128.;
                for delta in [0.,0.75/255.,1./255.,-0.25/255.]{
                    let row=(0..width).map(|axis|if axis==11{position+delta}else{0.}).collect::<Vec<_>>();
                    let first=!expected.iter().any(|p|p.iter().zip(&row).all(|(x,y)|(x-y).abs()<1./255.));
                    assert_eq!(groups.insert(row.clone(),&mut b)?,first);
                    if first{expected.push(row);}
                }
            }
            let kept=groups.into_values();
            assert!(kept.len()>512);
            assert_eq!(kept.len(),expected.len());
            for (actual,ref_row) in kept.iter().zip(expected){assert_eq!(actual.as_ref(),ref_row.as_slice());}
        }
        Ok(())
    }
    #[test]
    fn near_duplicate_cannot_bridge_two_distinct_works_or_exhaust_an_unmetered_search()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits::default(),&cancel);
        let mut groups=SurveyGroups::new(64);
        let mut row=vec![0.;64];
        assert!(groups.insert(row.clone(),&mut b)?);
        row[60]=0.75/255.;
        assert!(!groups.insert(row.clone(),&mut b)?);
        row[60]=1.25/255.;
        assert!(groups.insert(row.clone(),&mut b)?);
        b.limits.work=b.work;
        assert!(groups.insert(row,&mut b).is_err());
        Ok(())
    }
}


#[cfg(test)]mod source_partitions{
    use super::*;
    #[test]fn ordinary_style_retakes_do_not_consume_previous_control()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits::default(),&cancel);
        let rows=(0..7).map(|i|{
            // Distinct exact source descriptors, not actual image fixtures or
            // artistic quality claims. Only exercise immutable split logic.
            let cells=vec![[1.,0.04*i as f64,0.2,0.3,0.2,0.2,0.01,0.1,0.,0.,0.1,0.1,0.1,0.1];16];
            json!({"schema":"asterion.raster-survey/1","width":64,"height":64,"covered":4096,
                "sha256":format!("{:064x}",i+1),"coverageDigest":format!("{:064x}",i+17),"cells":cells})
        }).collect::<Vec<_>>();
        let old=rows[..4].to_vec();
        let(_,first)=fit(&json!(old),"K04",&Value::Null,&Value::Null,&mut b)?;
        let prior=json!({"surveys":old,"evaluation":{"survey":first}});
        let(_,next)=fit(&json!(rows),"K04",&Value::Null,&prior,&mut b)?;
        let partition=&next["styleDetailPartition"];
        let fitted_roots=partition["fitRoots"].as_array().unwrap();
        let held=partition["heldRoots"].as_array().unwrap();
        assert_eq!(held.len(),2);
        assert!(held.iter().any(|r|r==&rows[3]["sha256"]));
        assert!(held.iter().any(|r|r==&rows[6]["sha256"]));
        assert!(fitted_roots.iter().all(|r|!held.contains(r)));
        assert_eq!(partition["newDistinctControl"],true);
        let(_,duplicate)=fit(&json!(old),"K04",&Value::Null,&prior,&mut b)?;
        assert_eq!(duplicate["styleDetailPartition"]["newDistinctControl"],false);
        Ok(())
    }
}
