//! Reconstruct an inferred K01 surface patch from owned chart incidence and
//! observed boundaries. Independent check points are never Dirichlet anchors.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{cmp::Ordering,collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
#[path="owned_character_patch_registration.rs"]mod registration;
pub(crate) use registration::{align as register_original_metric_frame,fit_seed as fit_original_metric_seed,
    independent_sources as independent_metric_captures};

fn rows<'a>(v:&'a Value,key:&str)->Result<&'a[Value]>{
    Ok(v[key].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: complete Character patch rows")?)
}
fn count(v:&Value,key:&str)->Result<usize>{Ok(usize::try_from(v[key].as_u64().filter(|v|*v>0).ok_or("E_TYPE: bounded positive patch count")?)?)}
fn positive(v:&Value,key:&str)->Result<f64>{v[key].as_f64().filter(|v|v.is_finite()&&*v>0.).ok_or_else(||"E_TYPE: positive calibrated patch tolerance".into())}
fn tuple<const N:usize>(v:&Value)->Result<[f64;N]>{
    let list=v.as_array().filter(|v|v.len()==N).ok_or("E_TYPE: complete actual patch coordinates")?;
    let mut result=[0.;N];for i in 0..N{result[i]=list[i].as_f64().filter(|v|v.is_finite()).ok_or("E_TYPE: finite actual patch coordinate")?;}Ok(result)
}
fn norm(delta:[f64;3])->f64{delta[0].hypot(delta[1]).hypot(delta[2])}
fn pending(reason:&str,detail:Value)->Value{json!({"state":"unresolved","reason":reason,"details":detail,"representation":null,"canonicalMutation":false})}

fn harmonic<const N:usize>(values:&mut [[f64;N]],moving:&[usize],boundary:&BTreeSet<usize>,
    adjacency:&[BTreeMap<usize,f64>],maximum:usize,tolerance:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    let mut center=[0.;N];let divisor=boundary.len()as f64;
    for j in boundary{for k in 0..N{center[k]+=values[*j][k]/divisor;}}
    for i in moving{values[*i]=center;}
    let estimate=|i:usize,values:&[[f64;N]],b:&mut Budget|->Result<[f64;N]>{
        b.charge(u64::try_from(adjacency[i].len())?.checked_mul(32).ok_or("E_LIMIT: actual surface solve work")?,c)?;
        let sum=adjacency[i].values().sum::<f64>();
        if !sum.is_finite()||sum<=0.{return Err("E_NUMERIC: actual positive patch operator row".into());}
        let mut estimate=[0.;N];
        for (j,w) in &adjacency[i]{for k in 0..N{estimate[k]+=values[*j][k]*(w/sum);}}
        if estimate.iter().any(|x|!x.is_finite()){return Err("E_NUMERIC: actual patch estimate is not finite".into());}
        Ok(estimate)
    };
    for _ in 0..maximum{
        for i in moving{let value=estimate(*i,values,b)?;values[*i]=value;}
        let mut worst=0f64;
        for i in moving{
            let value=estimate(*i,values,b)?;
            let distance=(0..N).fold(0f64,|norm,k|norm.hypot(value[k]-values[*i][k]));
            worst=worst.max(distance);
        }
        if worst<=tolerance{return Ok(Some(worst));}
    }
    Ok(None)
}
/// Symmetric positive metric chart extension using the actual sparse
/// Dirichlet operator. No held-out or uncovered point is used as a target.
fn sparse_harmonic<const N:usize>(values:&mut [[f64;N]],moving:&[usize],boundary:&BTreeSet<usize>,
    adjacency:&[BTreeMap<usize,f64>],source_weights:Option<&[BTreeMap<usize,crate::owned_mechanics::interval::Range>]>,
    maximum:usize,tolerance:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<f64>>{
    b.with_live_scope(|b|{
        let count=moving.len();
        let work=values.len().checked_mul(std::mem::size_of::<usize>()).and_then(|v|v.checked_add(count.checked_mul(8*7)?))
            .ok_or("E_LIMIT: sparse native patch workspace")?;
        b.reserve(u64::try_from(work)?)?;
        let mut local=vec![usize::MAX;values.len()];
        let mut diagonal=vec![0f64;count];
        let mut center=[0.;N];
        for &index in boundary{
            b.charge(u64::try_from(N)?,c)?;
            for k in 0..N{center[k]+=values[index][k]/boundary.len()as f64;}
        }
        for (row,&index) in moving.iter().enumerate(){
            b.charge(u64::try_from(adjacency[index].len())?.saturating_mul(24),c)?;
            if boundary.contains(&index)||local[index]!=usize::MAX{return Err("E_INVARIANT: repeated or locked sparse patch solve vertex".into());}
            local[index]=row;
            let mut sum=0.;
            for (&neighbor,&weight) in &adjacency[index]{
                if !weight.is_finite()||source_weights.is_none()&&weight<=0.||adjacency[neighbor].get(&index)!=Some(&weight){
                    return Err("E_INVARIANT: actual metric patch operator is not its admitted symmetric chart law".into());
                }
                sum+=weight;
            }
            if !sum.is_finite()||sum<=0.{return Err("E_NUMERIC: actual metric patch diagonal".into());}
            diagonal[row]=sum;
            values[index]=center;
        }
        let residual_at=|index:usize,axis:usize,field:&[[f64;N]],b:&mut Budget|->Result<f64>{
            let mut total=0.;
            for (&neighbor,&weight) in &adjacency[index]{
                b.charge(16,c)?;
                total+=weight*(field[neighbor][axis]-field[index][axis]);
            }
            if !total.is_finite(){return Err("E_NUMERIC: actual patch residual overflow".into());}
            Ok(total)
        };
        let mut residual=vec![0.;count];let mut direction=vec![0.;count];let mut applied=vec![0.;count];
        let threshold=tolerance/(N as f64).sqrt();
        for axis in 0..N{
            let mut norm=0.;
            for (row,&index) in moving.iter().enumerate(){
                residual[row]=residual_at(index,axis,values,b)?;
                direction[row]=residual[row]/diagonal[row];
                norm+=residual[row]*direction[row];
            }
            for iteration in 0..=maximum{
                b.charge(u64::try_from(count)?.saturating_mul(12),c)?;
                if residual.iter().zip(&diagonal).all(|(error,d)|error.abs()/d<=threshold){break;}
                if iteration==maximum||!norm.is_finite()||norm<=0.{return Ok(None);}
                let mut quadratic=0.;
                for (row,&i) in moving.iter().enumerate(){
                    let mut result=0.;
                    for (&neighbor,&weight) in &adjacency[i]{
                        b.charge(24,c)?;
                        let column=local[neighbor];
                        let next=if column==usize::MAX{0.}else{direction[column]};
                        result+=weight*(direction[row]-next);
                    }
                    applied[row]=result;
                    quadratic+=result*direction[row];
                }
                let alpha=norm/quadratic;
                if !alpha.is_finite()||alpha<=0.{return Ok(None);}
                let mut next_norm=0.;
                for (row,&index) in moving.iter().enumerate(){
                    values[index][axis]+=alpha*direction[row];
                    residual[row]-=alpha*applied[row];
                    next_norm+=residual[row]*(residual[row]/diagonal[row]);
                }
                let beta=next_norm/norm;
                if !beta.is_finite()||beta<0.{return Ok(None);}
                for row in 0..count{direction[row]=residual[row]/diagonal[row]+beta*direction[row];}
                norm=next_norm;
            }
        }
        // Independent outward arithmetic re-evaluates the source metric
        // equations. Recursive solver residuals cannot certify this field
        // and a nearly canceled equation cannot pass by rounding to zero.
        use crate::owned_mechanics::interval::{Range,sqrt_range};
        let mut worst=0f64;
        for &index in moving{
            let mut den=Range::exact(0.);
            let mut errors=[Range::exact(0.);N];
            for (&neighbor,&weight) in &adjacency[index]{
                b.charge(u64::try_from(N)?.saturating_mul(24).saturating_add(16),c)?;
                let w=if let Some(source)=source_weights{
                    *source[index].get(&neighbor).ok_or("E_INVARIANT: exact original signed cotangent coefficient enclosure")?
                }else{Range::exact(weight)};
                den=den.add(w);
                for axis in 0..N{
                    if values[neighbor][axis]==values[index][axis]{continue;}
                    errors[axis]=errors[axis].add(w.mul(Range::exact(values[neighbor][axis]).sub(Range::exact(values[index][axis]))));
                }
            }
            if !den.defined||den.low<=0.{return Ok(None);}
            let norm_squared=errors.into_iter().fold(Range::exact(0.),|bound,error|bound.add(error.div(den).square()));
            let length=sqrt_range(norm_squared,b,c)?;
            if !length.defined{return Ok(None);}
            worst=worst.max(length.high);
        }
        Ok((worst<=tolerance).then_some(worst))
    })
}
type ChartWeights=Vec<BTreeMap<usize,f64>>;
type ChartEnclosures=Vec<BTreeMap<usize,crate::owned_mechanics::interval::Range>>;
type CotangentOperator=(ChartWeights,Option<ChartEnclosures>);

fn cotangent_operator(chart:&[[f64;2]],faces:&[[usize;3]],locked:&[bool],fem:bool,
    b:&mut Budget,c:&AtomicBool)->Result<Option<CotangentOperator>>{
    use crate::owned_mechanics::interval::Range;
    let mut weights=BTreeMap::<[usize;2],(Range,usize)>::new();
    let edge=|a:usize,z:usize|-> [Range;2]{
        std::array::from_fn(|i|if chart[a][i]==chart[z][i]{Range::exact(0.)}
            else{Range::exact(chart[z][i]).sub(Range::exact(chart[a][i]))})
    };
    for &[a,z,q] in faces{
        for (x,y,opposite) in [(a,z,q),(z,q,a),(q,a,z)]{
            b.charge(192,c)?;
            if locked[x]&&locked[y]{continue;}
            let u=edge(opposite,x);let v=edge(opposite,y);
            let det=u[0].mul(v[1]).sub(u[1].mul(v[0]));
            let area=if det.low>0.{det}else if det.high<0.{det.neg()}else{return Ok(None);};
            let ratio=u[0].mul(v[0]).add(u[1].mul(v[1])).div(area);
            if !ratio.defined{return Ok(None);}
            let mut key=[x,y];key.sort_unstable();
            if !weights.contains_key(&key){b.reserve(160)?;}
            let value=weights.entry(key).or_insert((Range::exact(0.),0));
            value.0=value.0.add(ratio);value.1+=1;
            if value.1>2{return Ok(None);}
        }
    }
    b.reserve(u64::try_from(chart.len())?.checked_mul(if fem{64}else{32}).ok_or("E_LIMIT: cotangent chart rows")?)?;
    let mut result=vec![BTreeMap::new();chart.len()];
    let mut source=fem.then(||vec![BTreeMap::new();chart.len()]);
    for ([x,y],(value,_)) in weights{
        b.charge(32,c)?;
        if !value.defined||!fem&&value.low<=0.{return Ok(None);}
        // Finite-element energy is assembled over the actual triangles.
        // An obtuse analytic edge term can be negative even though the
        // anchored reduced operator has positive total energy. The source
        // enclosure is kept for the independent residual calculation.
        let weight=value.low*0.5+value.high*0.5;
        if !weight.is_finite()||!fem&&weight<=0.{return Ok(None);}
        b.reserve(192)?;result[x].insert(y,weight);result[y].insert(x,weight);
        if let Some(source)=source.as_mut(){
            b.reserve(256)?;source[x].insert(y,value);source[y].insert(x,value);
        }
    }
    Ok(Some((result,source)))
}
fn diffuse_albedo(v:&Value)->Result<[f64;3]>{
    let value=tuple::<3>(&v["rgb"])?;
    if v["schema"]!="asterion.character-calibrated-diffuse/1"||v["colorSpace"]!="linear-srgb"||
        v["kind"]!="diffuse-albedo"||value.iter().any(|x|!(0. ..=1.).contains(x)){
        return Err("E_TYPE: actual calibrated linear diffuse observation".into());
    }
    Ok(value)
}

#[path="owned_character_completion_chart.rs"]mod reference_chart;
struct ShapePrior<'a>{
    source:&'a Value, positions:Vec<[f64;3]>, maximum:f64, minimum_checks:usize, correspondence:Value,
}
fn shape_prior<'a>(request:&'a Value,policy:&Value,vertices:&[Value],faces:&[Value],b:&mut Budget,c:&AtomicBool)
    ->Result<Option<ShapePrior<'a>>>{
    let Some(active)=request.get("retainReferenceDifferential").filter(|v|!v.is_null())else{
        if !request["shapeReference"].is_null(){return Err("E_SCOPE: unrequested native differential shape reference".into());}
        return Ok(None);
    };
    if active==false{
        if !request["shapeReference"].is_null(){return Err("E_SCOPE: disabled differential cannot consume retained geometry".into());}
        return Ok(None);
    }
    if active!=true{return Err("E_TYPE: explicit native differential shape selection".into());}
    let grant=&policy["shapeReference"];let source=&request["shapeReference"];
    if grant["schema"]!="asterion.character-owned-differential-surface-policy/1"||
        ["registeredReferenceStateSha256","registeredTargetStateSha256"].into_iter().any(|key|
            grant[key].as_str().is_none_or(|v|v.len()!=64||!v.bytes().all(|v|matches!(v,b'0'..=b'9'|b'a'..=b'f'))))||
        grant["characterForm"].as_str().is_none_or(str::is_empty)||grant["component"].as_str().is_none_or(str::is_empty)||
        source["schema"]!="asterion.character-owned-differential-surface/1"||
        source["positionAuthority"]!="observed-metric-native-topology"||source["units"]!="m"||
        source["frame"]!=request["frame"]||source["evidenceRoot"]!=grant["evidenceRoot"]||
        source["characterForm"]!=grant["characterForm"]||source["component"]!=grant["component"]||
        source["component"]!=request["component"]||source["registeredStateSha256"]!=grant["registeredReferenceStateSha256"]||
        source["acquisitionRevision"].as_str().is_none_or(str::is_empty){
        return Err("E_SCOPE: exact authorized same-form differential native geometry and registered reference state".into());
    }
    let pairs=rows(source,"vertices")?;
    let incidence=rows(source,"faces")?;
    let origin=source["sourceMediaSha256"].as_str().filter(|v|v.len()==64&&v.bytes().all(|v|matches!(v,b'0'..=b'9'|b'a'..=b'f')))
        .ok_or("E_EVIDENCE: exact differential reference original bytes")?;
    let mut exact_indexed=pairs.len()==vertices.len()&&incidence.len()==faces.len();
    if exact_indexed{
        for (a,z) in incidence.iter().zip(faces){
            b.charge(32,c)?;
            if a!=z{exact_indexed=false;break;}
        }
        if exact_indexed{for (a,z) in pairs.iter().zip(vertices){
            b.charge(64,c)?;
            if a["id"]!=z["id"]||a["chart"]!=z["chart"]{exact_indexed=false;break;}
        }}
    }
    if !exact_indexed{
        let scoped=grant.get("chartRefinement").ok_or("E_BINDING: different target triangulation requires enrolled original chart reparameterization")?;
        let (positions,correspondence)=reference_chart::project(source,request,scoped,b,c)?;
        return Ok(Some(ShapePrior{source,positions,maximum:positive(grant,"maximumRegistrationCorrectionMetres")?,
            minimum_checks:count(grant,"minimumIndependentChecksPerPatch")?,correspondence}));
    }
    let mut positions=Vec::new();b.reserve(u64::try_from(pairs.len())?.checked_mul(64).ok_or("E_LIMIT: retained reference positional field")?)?;
    positions.try_reserve_exact(pairs.len())?;
    for (reference,target) in pairs.iter().zip(vertices){
        b.charge(96,c)?;
        if reference["id"]!=target["id"]||reference["chart"]!=target["chart"]||
            reference["epistemic"]!="measured-metric"||reference["sourceMediaSha256"].as_str()!=Some(origin){
            return Err("E_BINDING: rebind exact original feature vertex, chart and metric observation".into());
        }
        positions.push(tuple::<3>(&reference["position"])?);
    }
    for (a,z) in incidence.iter().zip(faces){
        b.charge(32,c)?;
        if a!=z{return Err("E_BINDING: the reference source is not the same indexed chart incidence".into());}
    }
    Ok(Some(ShapePrior{source,positions,maximum:positive(grant,"maximumRegistrationCorrectionMetres")?,
        minimum_checks:count(grant,"minimumIndependentChecksPerPatch")?,correspondence:Value::Null}))
}

// Only include fields admitted for the actual role of each input. A caller
// supplies the topology and ID of an occluded vertex, not an original
// observation. Nor can surplus fields on a metric witness or the depth-only
// foreground camera masquerade as additional verified media.
fn retained_completion_sources(request:&Value,genesis:bool,b:&mut Budget,c:&AtomicBool)->Result<Vec<Value>>{
    let metric=rows(request,"vertices")?.iter()
        .filter(|v|matches!(v["visibility"].as_str(),Some("boundary"|"revealed"|"check")))
        .map(|v|(v,"evidence",true,&[][..]));
    let occluder=std::iter::once((&request["occlusionCapture"],"evidenceRoot",true,&["nativeDepth"][..]));
    let shape=request.get("shapeReference").filter(|v|!v.is_null()).into_iter()
        .map(|v|(v,"evidenceRoot",true,&[][..]));
    let texture=request["textureCaptures"].as_array().into_iter().flatten()
        .map(|v|(v,"evidenceRoot",false,&["nativeDepth","nativeColor"][..]));
    let mut sources=Vec::new();
    for (original,root,has_metric_digest,channels) in metric.chain(occluder).chain(shape).chain(texture){
        b.charge(32,c)?;
        let mut row=serde_json::Map::new();
        for key in [root,"sourceWork","captureLineage"].into_iter()
            .chain(has_metric_digest.then_some("sourceMediaSha256")){
            let value=original.get(key).filter(|v|!v.is_null())
                .ok_or("E_INTEGRITY: missing admitted hidden completion source identity")?;
            let bytes=crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(bytes.checked_add(96).ok_or("E_LIMIT: retained completion capture authority")?)?;
            row.insert(key.into(),value.clone());
        }
        if genesis{
            if let Some(group)=original.get("sourceGroup").filter(|v|!v.is_null()){
                let bytes=crate::native_program::value_bytes(group,b.max_bytes.saturating_sub(b.live_bytes),0)?;
                b.reserve(bytes.checked_add(96).ok_or("E_LIMIT: retained hidden completion source group")?)?;
                row.insert("sourceGroup".into(),group.clone());
            }
        }
        for &channel in channels{
            let media=&original[channel];
            let pins=json!({"sourceRoot":media["sourceRoot"],"sha256":media["sha256"]});
            let bytes=crate::native_program::value_bytes(&pins,b.max_bytes.saturating_sub(b.live_bytes),0)?;
            b.reserve(bytes.checked_add(96).ok_or("E_LIMIT: retained completion media authority")?)?;
            row.insert(channel.into(),pins);
        }
        b.reserve(64)?;
        sources.push(Value::Object(row));
    }
    Ok(sources)
}

// Legacy metric observations may lack registration metadata. A known pin
// is never ignored, and two observed configurations cannot share one solve.
fn bind_optional_registration<'a>(cohort:&mut Option<&'a str>,value:&'a Value,digest:bool)->Result<()>{
    if value.is_null(){return Ok(());}
    let actual=value.as_str().filter(|v|!v.is_empty()&&v.len()<=256&&(!digest||
        v.len()==64&&v.bytes().all(|v|matches!(v,b'0'..=b'9'|b'a'..=b'f'))))
        .ok_or("E_EVIDENCE: exact optional metric witness registration pin")?;
    if cohort.is_some_and(|enrolled|enrolled!=actual){
        return Err("E_EVIDENCE: ordinary metric witness differs in Character form, component, or registered state".into());
    }
    *cohort=Some(actual);Ok(())
}

pub fn complete(request:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    if matches!(request["schema"].as_str(),Some("asterion.character-export-editable-reconstruction/1"|
        "asterion.character-export-adjusted-reconstruction/1"|"asterion.character-export-frozen-metric-diffuse/1")){
        return crate::owned_character_hull::export_editable_reconstruction(request,policy,b,c);
    }
    if request["schema"]=="asterion.character-edit-inferred-reconstruction/1"{
        return crate::owned_character_hull::edit_hidden_completion(request,policy,b,c);
    }
    if request["schema"]!="asterion.character-hidden-surface/1"||request["units"]!="m"||
        request["frame"].as_str().is_none_or(str::is_empty){
        return Err("E_TYPE: scoped metric Character surface completion request".into());
    }
    let occlusion_scope=policy.get("occludedViewVerification").filter(|v|!v.is_null());
    let attach=request["attachToIndependentBody"]==true;
    if request.get("attachedBodySamples").is_some_and(|samples|!attach||!samples.is_array()){
        return Err("E_SCOPE: source correspondence queries require an actual enrolled attached body".into());
    }
    if request["inspectAttachedBodyRigBinding"]==true&&!attach{
        return Err("E_SCOPE: native rig binding inspection needs the actual enrolled retained body attachment".into());
    }
    let attachment=policy.get("bodyAttachment").filter(|v|!v.is_null());
    if request["prepareEditableAttachedBody"]==true&&(!attach||attachment.is_none_or(|v|v["editableBody"].is_null())){
        return Err("E_SCOPE: editable reconstructed body requires the actual enrolled anatomy, source charts and display grant".into());
    }
    let editable_rest_inputs=&request["retainedBodyAttachment"]["editableRestAppearance"];
    let editable_rest_requested=request["prepareEditableAttachedBody"]==true&&request["verifyAttachedBodyMaterial"]!=true
        &&attachment.is_some_and(|v|!v["editableBody"]["restAppearance"].is_null());
    if editable_rest_requested==editable_rest_inputs.is_null(){
        return Err("E_SCOPE: editable diffuse uses separately enrolled exact same-state originals, not caller pixels".into());
    }
    let prior=request["includePriorHiddenCompletions"]==true;
    let retained_prior=&request["retainedBodyAttachment"]["priorHiddenCompletions"];
    if prior&&(!attach||attachment.is_none_or(|v|v["priorHiddenCompletions"].is_null())||retained_prior.is_null())||
        !prior&&!retained_prior.is_null(){
        return Err("E_SCOPE: separately enrolled retained independent completion roster for one actual body".into());
    }
    let combined_rig=request["verifyAttachedBodyRig"]==true;
    if combined_rig&&(!attach||attachment.is_none_or(|v|v["rigPoseReadback"].is_null())||
        request["retainedBodyAttachment"]["rigPoseReadback"].is_null())||
        !combined_rig&&!request["retainedBodyAttachment"]["rigPoseReadback"].is_null(){
        return Err("E_SCOPE: separately enrolled combined rig fit and heldout originals".into());
    }
    let extension=&request["retainedBodyAttachment"]["rigPoseReadback"]["measuredRigExtension"];
    let extension_requested=combined_rig&&attachment.is_some_and(|v|!v["rigPoseReadback"]["measuredRigExtension"].is_null());
    if extension_requested==extension.is_null(){
        return Err("E_SCOPE: measured rig extension needs the exact separately enrolled original body rig result".into());
    }
    let material=request["verifyAttachedBodyMaterial"]==true;
    let material_records=&request["retainedBodyAttachment"]["materialReplay"];
    if material&&(!combined_rig||attachment.is_none_or(|v|v["materialReplay"].is_null())||material_records.is_null())||
        !material&&(!material_records.is_null()||!request["attachedBodyMaterialPreviewSubdivisions"].is_null()){
        return Err("E_SCOPE: composed rest material and actual separately observed pose require the enrolled native rig and source fields".into());
    }
    let sweep=request["verifyAttachedBodyRigSweep"]==true;
    let sweep_record=&request["retainedBodyAttachment"]["rigPoseReadback"]["sweep"];
    if sweep&&(!combined_rig||attachment.is_none_or(|v|v["rigPoseReadback"]["sweep"].is_null())||sweep_record.is_null())||
        !sweep&&(!sweep_record.is_null()||!request["attachedRigSampleTimesMicroseconds"].is_null()){
        return Err("E_SCOPE: separately enrolled time-resolved combined skin with explicit native sweep request".into());
    }
    let equipment=request["verifyAttachedBodyEquipment"]==true;
    let equipment_sweep=request["verifyAttachedBodyEquipmentSweep"]==true;
    let rig_records=&request["retainedBodyAttachment"]["rigPoseReadback"];
    let equipment_records=&rig_records["carriedEquipment"];
    let roster_records=&rig_records["carriedEquipmentRoster"];
    let single=!equipment_records.is_null();let roster=!roster_records.is_null();
    if single&&roster||equipment!= (single||roster)||equipment&&!combined_rig||equipment_sweep&&(!equipment||!sweep){
        return Err("E_SCOPE: separately enrolled carried equipment geometry, pose pairs and applicable body sweep".into());
    }
    if single{
        if attachment.is_none_or(|v|v["rigPoseReadback"]["carriedEquipment"].is_null()||
            !v["rigPoseReadback"]["carriedEquipmentRoster"].is_null())||
            equipment_sweep!=!equipment_records["sweep"].is_null()||
            equipment_sweep&&attachment.is_none_or(|v|v["rigPoseReadback"]["equipmentSweep"].is_null()){
            return Err("E_SCOPE: single carried equipment requires its separately enrolled original and applicable timed record".into());
        }
    }
    if roster{
        let policy=attachment.and_then(|v|v["rigPoseReadback"]["carriedEquipmentRoster"]["elements"].as_array())
            .ok_or("E_SCOPE: separately enrolled complete carried equipment roster")?;
        let originals=roster_records.as_array().filter(|v|!v.is_empty()&&v.len()==policy.len())
            .ok_or("E_BINDING: complete separately enrolled carried equipment roster originals")?;
        for (row,grant) in originals.iter().zip(policy){
            b.charge(32,c)?;
            if equipment_sweep!=!row["sweep"].is_null()||equipment_sweep&&grant["equipmentSweep"].is_null(){
                return Err("E_SCOPE: every equipment sweep original must bind its own enrolled record and the common body interval".into());
            }
        }
    }
    let collar=request["useRegisteredAttachmentCollar"]==true;
    if collar&&(!attach||attachment.is_none_or(|v|v["registrationCollar"].is_null())||
        request["retainedBodyAttachment"]["registrationCollar"].is_null())||
        !collar&&!request["retainedBodyAttachment"]["registrationCollar"].is_null(){
        return Err("E_SCOPE: separately enrolled fit and heldout originals for registered attachment collar".into());
    }
    let pose=request["sampleAttachedBodyPose"]==true;
    if pose&&(!attach||attachment.is_none_or(|v|v["poseObservation"].is_null()&&v["poseObservationBank"].is_null())||
        request["retainedBodyAttachment"]["poseObservation"].is_null()||
        request["attachedBodySamples"].as_array().is_none_or(|rows|rows.is_empty()&&attachment.is_none_or(|v|v["poseObservationBank"].is_null())))||
        !pose&&!request["retainedBodyAttachment"]["poseObservation"].is_null(){
        return Err("E_SCOPE: exact separately enrolled alternate pose and actual attached body samples".into());
    }
    if attach&&(attachment.is_none()||occlusion_scope.is_none()||request["retainedBodyAttachment"].is_null())||
        !attach&&!request["retainedBodyAttachment"].is_null(){
        return Err("E_SCOPE: separately enrolled actual retained measured body and hidden patch".into());
    }
    if let Some(grant)=attachment.filter(|_|attach){
        let strict=occlusion_scope.ok_or("E_SCOPE: independent target occlusion proof")?;
        if strict["characterForm"]!=grant["characterForm"]||strict["component"]!=grant["component"]||
            strict["registeredStateSha256"]!=grant["registeredTargetStateSha256"]{
            return Err("E_BINDING: original measured body attachment and hidden-patch registration authority".into());
        }
    }
    if occlusion_scope.is_none()&&!request["occlusionCapture"].is_null(){
        return Err("E_SCOPE: unrelated caller-supplied target depth cannot certify this hidden patch".into());
    }
    let transfer_texture=request["transferTexture"]==true;
    let texture_policy=policy.get("hiddenTexture").filter(|p|!p.is_null());
    if transfer_texture&&(texture_policy.is_none()||occlusion_scope.is_none())
        ||!transfer_texture&&(!request["textureCaptures"].is_null()||!request["hiddenTexturePreviewSubdivisions"].is_null()
            ||request.get("hiddenTextureSamples").is_some_and(|v|v.as_array().is_none_or(|rows|!rows.is_empty()))){
        return Err("E_SCOPE: require separately enrolled exact same-state originals and independently verified hidden patch".into());
    }
    let vertices=rows(request,"vertices")?;let faces=rows(request,"faces")?;
    let max_steps=count(policy,"maximumIterations")?;
    let sparse=match policy.get("geometryLinearSolver"){
        None=>false,
        Some(value) if value=="metric-pcg"=>true,
        Some(_)=>return Err("E_SCOPE: exact enrolled Character geometry linear solver".into()),
    };
    let (cotangent,fem)=match policy.get("geometryChartOperator"){
        None=>(false,false),
        Some(value) if value=="positive-cotangent"=>(true,false),
        Some(value) if value=="finite-element-cotangent"&&sparse=>(true,true),
        Some(_)=>return Err("E_SCOPE: exact enrolled Character metric chart operator and compatible solver".into()),
    };
    let residual_limit=positive(policy,"maximumEquationErrorMetres")?;
    let heldout_limit=positive(policy,"maximumHeldoutErrorMetres")?;
    let min_edge=positive(policy,"minimumChartEdge")?;
    let minimum=count(policy,"minimumBoundaryAnchors")?;
    if minimum<3||vertices.len()>count(policy,"maximumVertices")?||faces.len()>count(policy,"maximumFaces")?{
        return Err("E_LIMIT: bounded topology and actual 2D boundary support".into());
    }
    let grant=rows(policy,"evidence")?;
    let mut prior=shape_prior(request,policy,vertices,faces,b,c)?;
    let total=vertices.len().checked_mul(1536).and_then(|n|n.checked_add(faces.len().checked_mul(768)?))
        .and_then(|n|n.checked_add(16384)).ok_or("E_LIMIT: Character patch and evidence working memory")?;
    b.reserve(u64::try_from(total)?)?;
    let infer_appearance=request["inferAppearance"]==true;
    let appearance_policy=if infer_appearance{Some((positive(policy,"maximumAppearanceEquationError")?,
        positive(policy,"maximumHeldoutAppearanceError")?))}else{None};
    let mut appearance=if infer_appearance{vec![[0.;3];vertices.len()]}else{Vec::new()};
    let mut appearance_checks=BTreeMap::new();let mut calibration:Option<&str>=None;
    let mut appearance_reason=if infer_appearance{"independent-calibration-unavailable"}else{"not-requested"};
    let mut appearance_ready=infer_appearance;
    let mut appearance_worst=0f64;
    let mut chart=Vec::new();chart.try_reserve_exact(vertices.len())?;
    let mut positions=Vec::new();positions.try_reserve_exact(vertices.len())?;
    let mut locked=vec![false;vertices.len()];let mut outer=vec![false;vertices.len()];
    let mut revealed=Vec::new();
    let mut fit_media=BTreeSet::new();let mut check_media=BTreeSet::new();
    let mut check=BTreeMap::new();let mut fit_roots=BTreeSet::new();
    let mut fit_works=BTreeSet::new();let mut check_works=BTreeSet::new();
    let mut fit_capture=BTreeSet::new();let mut check_capture=BTreeSet::new();
    let mut vertex_ids=BTreeSet::new();
    let mut ordinary_form=None;let mut ordinary_component=None;let mut ordinary_state=None;
    let ordinary=occlusion_scope.is_none()&&prior.is_none();
    if ordinary{
        bind_optional_registration(&mut ordinary_form,&policy["ordinaryCharacterForm"],false)?;
        bind_optional_registration(&mut ordinary_component,&request["component"],false)?;
    }
    for (i,vertex) in vertices.iter().enumerate(){
        b.charge(u64::try_from(grant.len())?.checked_mul(64).and_then(|n|n.checked_add(96)).ok_or("E_LIMIT: actual patch evidence work")?,c)?;
        let name=vertex["id"].as_str().filter(|s|!s.is_empty()&&s.len()<=256).ok_or("E_TYPE: stable patch vertex identity")?;
        if !vertex_ids.insert(name){return Err("E_IDENTITY: duplicate actual patch vertex".into());}
        chart.push(tuple::<2>(&vertex["chart"])?);
        if vertex["visibility"]=="occluded"{
            if !vertex["position"].is_null(){return Err("E_EVIDENCE: occluded patch geometry is not an observed boundary position".into());}
            positions.push([0.;3]);continue;
        }
        let root=vertex["evidence"].as_str().filter(|s|!s.is_empty()&&s.len()<=256).ok_or("E_EVIDENCE: independent metric patch witness pin")?;
        if !grant.iter().any(|v|v.as_str()==Some(root)){return Err("E_PERMISSION: Character patch witness is outside the actual evidence grant".into());}
        let work=vertex["sourceWork"].as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or("E_EVIDENCE: exact metric source work")?;
        let lineage=rows(vertex,"captureLineage")?;
        let observed=tuple::<3>(&vertex["position"])?;
        let role=vertex["visibility"].as_str();
        if ordinary{
            b.charge(96,c)?;
            bind_optional_registration(&mut ordinary_form,&vertex["observationCharacterForm"],false)?;
            bind_optional_registration(&mut ordinary_component,&vertex["observationComponent"],false)?;
            bind_optional_registration(&mut ordinary_state,&vertex["observationRegisteredState"],true)?;
            let expected=match role{Some("boundary")=>"boundary",Some("check")=>"independent-check",
                _=>return Err("E_EVIDENCE: actual ordinary patch boundary or heldout observation role".into())};
            if !vertex["measurementRole"].is_null()&&vertex["measurementRole"]!=expected||
                !vertex["observationFrame"].is_null()&&vertex["observationFrame"]!=request["frame"]{
                return Err("E_EVIDENCE: ordinary metric witness uses a different signed measurement role or frame".into());
            }
        }
        if prior.is_some(){
            let scope=&policy["shapeReference"];
            let measurement=if role==Some("check"){"independent-check"}else if role==Some("revealed"){"revealed-counterpart"}else{"boundary"};
            if vertex["measurementRole"]!=measurement||vertex["observationCharacterForm"]!=scope["characterForm"]
                ||vertex["observationComponent"]!=scope["component"]||vertex["observationRegisteredState"]!=scope["registeredTargetStateSha256"]
                ||vertex["observationFrame"]!=request["frame"]||
                !matches!(vertex["observationState"].as_str(),Some("measured-metric"|"triangulated-from-pinned-observations")){
                return Err("E_EVIDENCE: actual target differential anchors and check points must share authorized form, frame and state".into());
            }
            let media=vertex["sourceMediaSha256"].as_str().filter(|v|v.len()==64&&v.bytes().all(|v|matches!(v,b'0'..=b'9'|b'a'..=b'f')))
                .ok_or("E_EVIDENCE: actual differential target observations require original capture digests")?;
            if role==Some("check"){check_media.insert(media);}else{fit_media.insert(media);}
        }
        if let Some(strict)=occlusion_scope{
            let expected=match role{Some("boundary")=>"boundary",Some("revealed")=>"revealed-counterpart",Some("check")=>"independent-check",
                _=>return Err("E_EVIDENCE: actual enrolled hidden patch measurement role".into())};
            if vertex["measurementRole"]!=expected||vertex["observationCharacterForm"]!=strict["characterForm"]
                ||vertex["observationComponent"]!=strict["component"]||vertex["observationRegisteredState"]!=strict["registeredStateSha256"]
                ||vertex["observationFrame"]!=request["frame"]
                ||!matches!(vertex["observationState"].as_str(),Some("measured-metric"|"triangulated-from-pinned-observations")){
                return Err("E_EVIDENCE: acquired metric observations must retain their exact same-form registered state, frame and role".into());
            }
            let media=vertex["sourceMediaSha256"].as_str().filter(|v|v.len()==64&&v.bytes().all(|v|matches!(v,b'0'..=b'9'|b'a'..=b'f')))
                .ok_or("E_EVIDENCE: exact original media capture of strict hidden patch metric observation")?;
            if role==Some("check"){check_media.insert(media);}else{fit_media.insert(media);}
        }
        let captures=match role{
            Some("boundary")=>{positions.push(observed);locked[i]=true;outer[i]=true;fit_roots.insert(root);fit_works.insert(work);&mut fit_capture},
            Some("revealed") if occlusion_scope.is_some()=>{
                positions.push(observed);locked[i]=true;fit_roots.insert(root);fit_works.insert(work);
                b.reserve(1024)?;
                revealed.push(json!({"vertex":i,"vertexId":name,"evidenceRoot":root,"sourceMediaSha256":vertex["sourceMediaSha256"],
                    "acquisitionRevision":vertex["observationRevision"],"positionState":vertex["observationState"],
                    "positionalAuthority":"same-form and same-state native metric counterpart from another observed view"}));
                &mut fit_capture
            },
            Some("check")=>{positions.push([0.;3]);check.insert(i,(observed,root));check_works.insert(work);&mut check_capture},
            _=>return Err("E_TYPE: explicit patch boundary, signed revealed counterpart, heldout support or occlusion".into()),
        };
        if infer_appearance{
            let observation=&vertex["appearance"];
            let pin=observation["calibration"].as_str().filter(|pin|!pin.is_empty()&&pin.len()<=256);
            match pin{
                Some(pin) if calibration.is_none_or(|current|current==pin)=>{
                    calibration=Some(pin);let value=diffuse_albedo(observation)?;
                    if locked[i]{appearance[i]=value;}else{appearance_checks.insert(i,(value,root));}
                }
                _=>{appearance_ready=false;}
            }
        }
        for source in lineage{
            let original=source.as_str().filter(|v|!v.is_empty()&&v.len()<=256).ok_or("E_EVIDENCE: known original metric capture lineage")?;
            b.charge(u64::try_from(original.len())?.checked_add(128).ok_or("E_LIMIT: capture lineage work")?,c)?;
            if !captures.contains(original){b.reserve(384)?;captures.insert(original);}
        }
    }
    if check.values().any(|(_,source)|fit_roots.contains(source))||!fit_works.is_disjoint(&check_works)
        ||!fit_capture.is_disjoint(&check_capture)||!fit_media.is_disjoint(&check_media)
        ||!fit_media.is_disjoint(&check_capture)||!check_media.is_disjoint(&fit_capture){
        return Err("E_EVIDENCE: a heldout surface root, work or original capture was reused for fitting".into());
    }
    if let Some(prior)=&prior{
        let source=prior.source;
        let root=source["evidenceRoot"].as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact differential source root")?;
        let work=source["sourceWork"].as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: exact differential work")?;
        let media=source["sourceMediaSha256"].as_str().ok_or("E_EVIDENCE: exact differential original")?;
        if !grant.iter().all(|v|v.as_str()!=Some(root))||check.values().any(|(_,v)|*v==root)||check_works.contains(work)||
            check_media.contains(media)||check_capture.contains(media)||
            occlusion_scope.is_some_and(|s|s["evidenceRoot"]==root||s["originalDepthRoot"]==root||s["sha256"]==media){
            return Err("E_EVIDENCE: differential reference cannot be the independently enrolled check or target occluder".into());
        }
        for value in rows(source,"captureLineage")?{
            let capture=value.as_str().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual differential acquisition lineage")?;
            b.charge(96,c)?;
            if check_capture.contains(capture)||check_media.contains(capture){
                return Err("E_EVIDENCE: independently checking differential shape cannot reuse original fit capture lineage".into());
            }
        }
    }
    if let Some(strict)=occlusion_scope{
        if revealed.len()<count(strict,"minimumRevealedVertices")?{
            return Ok(pending("unidentified-interior-without-independent-revealing-view-support",
                json!({"revealedVertices":revealed.len(),"required":strict["minimumRevealedVertices"]})));
        }
    }
    let mut adjacency=vec![BTreeMap::<usize,f64>::new();vertices.len()];
    let mut duplicates=BTreeSet::new();
    let mut incidence=Vec::new();incidence.try_reserve_exact(faces.len())?;
    for face in faces{
        b.charge(96,c)?;
        let list=face.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual patch triangle")?;
        let mut ids=[0usize;3];
        for i in 0..3{
            ids[i]=usize::try_from(list[i].as_u64().ok_or("E_TYPE: actual patch triangle index")?)?;
            if ids[i]>=vertices.len(){return Err("E_GEOMETRY: invalid patch topology".into());}
        }
        let mut key=ids;key.sort_unstable();
        if key[0]==key[1]||key[1]==key[2]||!duplicates.insert(key)||
            crate::native_geometry::orientation_2d(ids.map(|i|chart[i]),b,c)?==Ordering::Equal{
            return Err("E_GEOMETRY: degenerate or repeated actual patch triangle".into());
        }
        incidence.push(ids);
        for i in 0..3{
            let x=ids[i];let y=ids[(i+1)%3];
            let length=(chart[x][0]-chart[y][0]).hypot(chart[x][1]-chart[y][1]);
            if !length.is_finite()||length<min_edge{return Err("E_GEOMETRY: unidentifiable actual patch chart edge".into());}
            let weight=1./length;if !weight.is_finite()||weight<=0.{return Err("E_NUMERIC: valid positive patch Dirichlet weight".into());}
            adjacency[x].insert(y,weight);adjacency[y].insert(x,weight);
        }
    }
    let geometry_operator=if cotangent{
        let Some((rows,source))=b.with_live_scope(|b|cotangent_operator(&chart,&incidence,&locked,fem,b,c))?else{
            return Ok(pending("original-chart-does-not-prove-the-requested-cotangent-operator",Value::Null));
        };
        let edges=rows.iter().try_fold(0usize,|n,row|n.checked_add(row.len()).ok_or("E_LIMIT: retained native cotangent incidence"))?;
        b.reserve(u64::try_from(rows.capacity())?.checked_mul(if fem{64}else{32})
            .and_then(|v|v.checked_add(u64::try_from(edges).ok()?.checked_mul(if fem{224}else{96})?))
            .ok_or("E_LIMIT: retained native cotangent rows")?)?;
        Some((rows,source))
    }else{None};
    let source_weights=geometry_operator.as_ref().and_then(|v|v.1.as_deref());
    let geometry_operator=geometry_operator.as_ref().map_or(adjacency.as_slice(),|v|v.0.as_slice());
    let scope=&policy["shapeReference"];
    let rigid_model=scope.get("rigidAlignment").filter(|v|!v.is_null());
    let metric_model=scope.get("metricAlignment").filter(|v|!v.is_null());
    if rigid_model.is_some()&&metric_model.is_some(){
        return Err("E_SCOPE: one signed differential registration model per retained patch".into());
    }
    for (model,schema) in [(rigid_model,"asterion.character-proper-rigid-differential-registration/1"),
        (metric_model,"asterion.character-positive-similarity-differential-registration/1")]{
        if model.is_some_and(|m|m["schema"]!=schema){return Err("E_SCOPE: exact signed Character registration field/model pairing".into());}
    }
    let differential_registration=if let (Some(prior),Some(model))=(&mut prior,rigid_model.or(metric_model)){
        let original_capture_groups=registration::independent_sources(check.keys().map(|&i|&vertices[i]),b,c)?;
        let result=b.with_live_scope(|b|registration::align(model,&mut prior.positions,&positions,&outer,&check,original_capture_groups,b,c))?;
        let Some(receipt)=result else{return Ok(pending(if metric_model.is_some(){
            "positive-metric-reference-alignment-not-supported-by-originals"
        }else{"proper-rigid-reference-alignment-not-supported-by-originals"},Value::Null));};
        let held=crate::native_program::value_bytes(&receipt,b.max_bytes.saturating_sub(b.live_bytes),0)?;
        b.reserve(held)?;receipt
    }else{Value::Null};
    let mut saved_boundary=Vec::new();
    if let Some(prior)=&prior{
        b.reserve(u64::try_from(vertices.len())?.checked_mul(64).ok_or("E_LIMIT: actual protected differential anchors")?)?;
        for (i,&is_anchor) in locked.iter().enumerate(){
            b.charge(64,c)?;
            if is_anchor{
                let observed=positions[i];
                let correction=std::array::from_fn(|k|observed[k]-prior.positions[i][k]);
                let error=norm(correction);
                if !error.is_finite()||error>prior.maximum{return Ok(pending("differential-reference-outside-original-registration",json!({"vertex":i,"correctionMetres":error}))); }
                saved_boundary.push((i,observed));positions[i]=correction;
            }
        }
    }
    let mut visited=vec![false;vertices.len()];
    let mut checked_components=0usize;let mut geometry_residual=0f64;
    for start in 0..vertices.len(){
        if visited[start]||locked[start]{continue;}
        let mut queue=vec![start];visited[start]=true;
        let mut moving=Vec::new();let mut boundary=BTreeSet::new();
        let mut heldout_count=0usize;
        while let Some(i)=queue.pop(){
            b.charge(u64::try_from(adjacency[i].len())?.checked_mul(24).ok_or("E_LIMIT: actual patch connectivity")?,c)?;
            moving.push(i);if check.contains_key(&i){heldout_count+=1;}
            for &j in adjacency[i].keys(){
                if locked[j]{boundary.insert(j);}
                else if !visited[j]{visited[j]=true;queue.push(j);}
            }
        }
        let actual_boundary=boundary.iter().filter(|i|outer[**i]).count();
        if actual_boundary<minimum||heldout_count<prior.as_ref().map_or(1,|p|p.minimum_checks){return Ok(pending("unidentified-component-without-actual-boundary-and-heldout-support",
            json!({"start":start,"boundaryVertices":actual_boundary,"measuredInteriorAnchors":boundary.len()-actual_boundary,"heldout":heldout_count}))); }
        let mut iter=boundary.iter().copied().filter(|i|outer[*i]);
        let a=iter.next().ok_or("E_INVARIANT: actual boundary coverage")?;
        let z=iter.find(|i|chart[*i]!=chart[a]).ok_or("E_GEOMETRY: collapsed patch boundary chart")?;
        let mut spans=false;
        for i in boundary.iter().copied().filter(|i|outer[*i]){
            if crate::native_geometry::orientation_2d([chart[a],chart[z],chart[i]],b,c)?!=Ordering::Equal{spans=true;break;}
        }
        if !spans{return Ok(pending("collinear-boundary-support",json!({"start":start}))); }
        // Fitting and held-out verification use the same positive operator;
        // the independently observed check rows never become Dirichlet anchors.
        moving.sort_unstable();
        let residual=if sparse{
            sparse_harmonic(&mut positions,&moving,&boundary,geometry_operator,source_weights,max_steps,residual_limit,b,c)?
        }else{harmonic(&mut positions,&moving,&boundary,geometry_operator,max_steps,residual_limit,b,c)?};
        let Some(error)=residual else{
            return Ok(pending("bounded-surface-equation-defect",json!({"start":start})));
        };
        geometry_residual=geometry_residual.max(error);
        if let Some((limit,_))=appearance_policy.filter(|_|appearance_ready){
            match harmonic(&mut appearance,&moving,&boundary,&adjacency,max_steps,limit,b,c)?{
                Some(error)=>appearance_worst=appearance_worst.max(error),
                None=>{appearance_ready=false;appearance_reason="bounded-appearance-equation-defect";}
            }
        }
        checked_components+=1;
    }
    if checked_components==0{return Ok(pending("no-requested-unobserved-patch",Value::Null));}
    let mut worst_correction=0f64;
    if let Some(prior)=&prior{
        for i in 0..positions.len(){
            b.charge(48,c)?;
            let error=norm(positions[i]);
            if !error.is_finite()||error>prior.maximum{return Ok(pending("actual-bounded-differential-extension-not-registered",json!({"vertex":i,"correctionMetres":error}))); }
            worst_correction=worst_correction.max(error);
            if !locked[i]{
                positions[i]=std::array::from_fn(|k|positions[i][k]+prior.positions[i][k]);
                if positions[i].iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: retained metric differential position".into());}
            }
        }
        // The offset solve may not round or repaint an authoritative anchor.
        for (i,observed) in saved_boundary{positions[i]=observed;}
    }
    let mut checks=Vec::new();
    for (i,(known,root)) in &check{
        b.charge(32,c)?;
        let error=norm(std::array::from_fn(|k|positions[*i][k]-known[k]));
        if !error.is_finite()||error>heldout_limit{return Ok(pending("independent-surface-geometry-disagrees",json!({"vertex":i,"source":root,"errorMetres":error}))); }
        checks.push(json!({"vertex":i,"evidence":root,"errorMetres":error}));
    }
    for (surface,ids) in incidence.iter().enumerate(){
        let triangle=ids.map(|i|positions[i]);
        let mut area=false;
        for axis in 0..3{
            if crate::native_geometry::orientation_2d(triangle.map(|point|[point[(axis+1)%3],point[(axis+2)%3]]),b,c)?!=Ordering::Equal{
                area=true;break;}
        }
        if !area{return Ok(pending("inferred-surface-folded-to-a-degenerate-face",json!({"face":surface})));}
    }
    let tree=crate::native_geometry::Bvh::build(incidence.len(),4,|i|Ok(incidence[i].map(|j|positions[j])),b,c)?;
    let(tested,overlap)=tree.surface_intersections(&incidence,count(policy,"maximumValidationPairs")?,1,b,c)?;
    if !overlap.is_empty(){return Ok(pending("inferred-surface-self-intersection",json!({"facePair":overlap[0]})));}
    let resident=tree.resident_bytes();drop(tree);b.release(resident);
    let trapped=if let Some(strict)=occlusion_scope{
        let observation=crate::owned_character_hull::verify_hidden_patch(request,strict,&positions,&incidence,&outer,b,c)?;
        if observation["state"]!="independently-observed-target-foreground-over-supported-patch-interior"{
            return Ok(pending("independent-target-occluder-does-not-support-the-actual-hidden-patch",observation));
        }
        observation
    }else{Value::Null};
    let mut spatial_texture=if let Some(scoped)=texture_policy.filter(|_|transfer_texture){
        crate::owned_character_hull::transfer_hidden_patch_texture(request,scoped,&trapped,occlusion_scope
            .ok_or("E_INVARIANT: actual target-view-hidden-patch qualification")?,&positions,&incidence,b,c)?
    }else{Value::Null};
    let hidden_texture=spatial_texture.get_mut("field").map(Value::take).unwrap_or(Value::Null);
    let hidden_texture_preview=spatial_texture.get_mut("preview").map(Value::take).unwrap_or(Value::Null);
    let mut checked_appearance=Vec::new();
    if let Some((_,limit))=appearance_policy.filter(|_|appearance_ready){
        for (i,(known,root)) in &appearance_checks{
            b.charge(32,c)?;
            let error=norm(std::array::from_fn(|k|appearance[*i][k]-known[k]));
            if !error.is_finite()||error>limit{appearance_ready=false;appearance_reason="independent-diffuse-appearance-disagrees";break;}
            checked_appearance.push(json!({"vertex":i,"source":root,"linearRgbError":error}));
        }
        if checked_appearance.is_empty(){appearance_ready=false;}
    }
    if appearance_ready{
        // A positive harmonic operator cannot take the result outside its
        // diffuse observations' convex range. Only machine round-off at
        // the code-domain endpoints is projected back onto that range.
        for rgb in &mut appearance{
            b.charge(6,c)?;
            if rgb.iter().any(|v|*v < -1e-12||*v > 1.+1e-12){return Err("E_NUMERIC: diffuse harmonic convex range".into());}
            for value in rgb{*value=value.clamp(0.,1.);}
        }
    }
    let render_colors=if appearance_ready{
        let projected=appearance.iter().map(|[r,g,b]|[*r,*g,*b,1.]).collect::<Vec<_>>();
        json!({"0":projected})
    }else{Value::Null};
    let field=if appearance_ready{json!({"schema":"asterion.character-surface-appearance/1","kind":"vertex-diffuse-albedo",
        "colorSpace":"linear-srgb","calibration":calibration,"valuePerVertex":appearance,
        "interpolation":"barycentric","inferredVerticesNeverObserved":true,"observedBoundary":outer,
        "measuredCounterpartSupport":revealed})}else{Value::Null};
    let mut out=json!({"state":"inferred-supported-candidate","method":if prior.is_some(){"observed-native-differential-with-bounded-Dirichlet-registration"}else{"positive-metric-chart-Dirichlet-extension"},
        "canonicalMutation":false,"heldout":checks,"connectedUnknownRegions":checked_components,
        "nativeGeometryEquation":{"solver":if sparse{"metric-pcg"}else{"metric-ordered-relaxation"},
            "operator":if fem{"unmodified-cotangent-finite-elements-on-original-chart"}else if cotangent{"positive-cotangent-from-original-metric-chart"}else{"symmetric-inverse-chart-edge-length"},
            "maximumReevaluatedResidualMetres":geometry_residual,
            "residualArithmetic":if sparse{"directed-independent-original-metric-equations"}else{"actual-numerical-equation-replay"},
            "heldoutUsedForFitting":false},
        "targetOcclusionVerification":trapped,"revealedCounterpartVertices":revealed,
        "inputAuthority":"arithmetic over supplied observations; exact signed record binding is checked by the enrolled K01 operation",
        "independentSurfaceObservation":{"nondegenerateFaces":faces.len(),"exactTestedPairs":tested,"selfIntersection":false},
        "representation":{"frame":request["frame"],"units":"m","faces":faces,"uv":chart,"vertices":positions,
            "vertexIds":vertices.iter().map(|v|&v["id"]).collect::<Vec<_>>(),
            "observedBoundary":outer,"directlyMeasuredOrAnchored":locked,"sourceEvidence":fit_roots,"inferredVerticesNeverObserved":true,"appearance":field,
            "colors":render_colors}});
    if let Some(prior)=prior{
        out["shapeReferenceVerification"]=json!({"source":prior.source["evidenceRoot"],"sourceWork":prior.source["sourceWork"],
            "originalSha256":prior.source["sourceMediaSha256"],"revision":prior.source["acquisitionRevision"],
            "registeredReferenceStateSha256":prior.source["registeredStateSha256"],
            "maximumActualCorrectionMetres":worst_correction,"heldoutUsedForFitting":false,"targetInteriorInferred":true,
            "originalChartRefinement":prior.correspondence,
            "properRigidAlignment":if rigid_model.is_some(){&differential_registration}else{&Value::Null},
            "positiveMetricSimilarityAlignment":if metric_model.is_some(){&differential_registration}else{&Value::Null}});
    }
    out["representation"]["hiddenTexture"]=hidden_texture;
    out["representation"]["hiddenTexturePreview"]=hidden_texture_preview;
    out["hiddenTextureVerification"]=spatial_texture;
    out["appearanceVerification"]=json!({"state":if appearance_ready{"inferred-supported-candidate"}else{appearance_reason},
        "maximumIndependentEquationResidual":if appearance_ready{Some(appearance_worst)}else{None},
        "heldout":checked_appearance,"canonicalMutation":false});
    out["uncertainty"]=json!({"observedResidualToleranceMetres":residual_limit,"heldoutScope":"separate exact source; not a confidence guarantee for occluded interiors"});
    // Store the exact target scope and original observation identities with
    // the reusable independent completion. A later body assembly can fetch
    // this immutable result and bind its chart without treating inferred
    // vertices as measured anatomy or using its withheld evidence as new fit.
    if let Some(strict)=occlusion_scope{
        let sources=retained_completion_sources(request,attachment.is_some_and(|grant|grant["creatorGenesis"]==true),b,c)?;
        b.reserve(2048)?;
        out["retainedCompletionScope"]=json!({"schema":"asterion.character-retained-hidden-completion-scope/1",
            "characterForm":strict["characterForm"],"component":strict["component"],
            "registeredTargetStateSha256":strict["registeredStateSha256"],"frame":request["frame"],"units":"m",
            "sourceCaptureAuthority":sources,"epistemic":"inferred-supported-candidate",
            "heldoutUsedForFitting":false,"canonicalMutation":false});
    }
    if let Some(grant)=attachment.filter(|_|attach){
        let candidate=crate::owned_character_hull::attach_hidden_completion(&out,request,grant,b,c)?;
        out["independentBodyCompletionCandidate"]=candidate;
    }
    Ok(out)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn exact_chart_law_reconstructs_an_affine_field_at_an_irregular_held_out_point(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<22,1<<24);
        let chart=[[0.,0.],[3.,0.],[3.,2.],[0.,2.],[1.125,0.875]];
        let faces=[[0,1,4],[1,2,4],[2,3,4],[3,0,4]];
        let locked=[true,true,true,true,false];
        let (operator,_)=cotangent_operator(&chart,&faces,&locked,false,&mut b,&c).unwrap().unwrap();
        let mut values=chart.map(|[x,y]|[2.*x+3.*y+1.]);values[4]=[100.];
        let result=sparse_harmonic(&mut values,&[4],&BTreeSet::from([0,1,2,3]),&operator,None,4,1e-8,&mut b,&c).unwrap();
        assert!(result.is_some());
        assert!((values[4][0]-5.875).abs()<1e-8);
    }

    #[test]
    fn obtuse_chart_keeps_signed_finite_element_energy_and_reproduces_the_affine_field()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<23,1<<25);
        let chart=[[2.,0.],[1.,0.2],[-1.,0.],[1.,-0.2],[0.,0.]];
        let faces=[[0,1,4],[1,2,4],[2,3,4],[3,0,4]];
        let boundary=[true,true,true,true,false];
        assert!(cotangent_operator(&chart,&faces,&boundary,false,&mut b,&c)?.is_none());
        let (matrix,source)=cotangent_operator(&chart,&faces,&boundary,true,&mut b,&c)?.unwrap();
        assert!(matrix[4][&0]<0.);
        assert!(source.as_ref().unwrap()[4][&0].high<0.);
        let mut values=chart.map(|p|[0.7+2.*p[0]-3.*p[1]]);
        values[4]=[0.];
        let checked=sparse_harmonic(&mut values,&[4],&BTreeSet::from([0,1,2,3]),&matrix,source.as_deref(),
            3,1e-9,&mut b,&c)?;
        assert!(checked.is_some());assert!((values[4][0]-0.7).abs()<1e-9);
        Ok(())
    }

    #[test]
    fn sparse_metric_extension_recovers_original_boundary_law_in_one_exact_axis_step(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<24);
        let mut values=[[0.],[123.],[456.],[3.]];
        let adjacency=[BTreeMap::from([(1,1.)]),BTreeMap::from([(0,1.),(2,1.)]),
            BTreeMap::from([(1,1.),(3,1.)]),BTreeMap::from([(2,1.)])];
        let result=sparse_harmonic(&mut values,&[1,2],&BTreeSet::from([0,3]),&adjacency,None,2,1e-9,&mut b,&c).unwrap().unwrap();
        assert!(result<1e-9);
        assert_eq!(values,[[0.],[1.],[2.],[3.]]);
        assert_eq!(b.live_bytes,0);
    }
    #[test]
    fn inferred_patch_does_not_use_heldout_geometry_to_move_the_prediction(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<23);
        let witness=|id,chart,position,visibility,source|json!({"id":id,"chart":chart,"position":position,"visibility":visibility,
            "evidence":source,"sourceWork":format!("work-{source}"),"captureLineage":[format!("capture-{source}")]});
        let mut input=json!({"schema":"asterion.character-hidden-surface/1","frame":"part","units":"m",
            "vertices":[witness("a",[0.,0.],json!([0,0,1]),"boundary","fit"),
                witness("b",[1.,0.],json!([1,0,1]),"boundary","fit"),
                witness("c",[1.,1.],json!([1,1,1]),"boundary","fit"),
                witness("d",[0.,1.],json!([0,1,1]),"boundary","fit"),
                witness("center",[0.5,0.5],json!([0.5,0.5,1.]),"check","heldout")],
            "faces":[[0,1,4],[1,2,4],[2,3,4],[3,0,4]]});
        let policy=json!({"evidence":["fit","heldout"],"maximumIterations":64,"maximumVertices":16,
            "maximumFaces":16,"maximumEquationErrorMetres":1e-8,"maximumHeldoutErrorMetres":1e-4,
            "minimumChartEdge":0.001,"minimumBoundaryAnchors":3,"maximumValidationPairs":64});
        let outcome=complete(&input,&policy,&mut b,&cancel).unwrap();
        assert_eq!(outcome["state"],"inferred-supported-candidate");
        assert_eq!(outcome["representation"]["observedBoundary"][4],false);
        let mut enrolled=policy.clone();enrolled["ordinaryCharacterForm"]=json!("same-form");
        let mut registered=input.clone();registered["component"]=json!("torso");
        for (i,row) in registered["vertices"].as_array_mut().unwrap().iter_mut().enumerate(){
            row["observationCharacterForm"]=json!("same-form");
            row["observationComponent"]=json!("torso");
            row["observationRegisteredState"]=json!("e".repeat(64));
            row["observationFrame"]=json!("part");
            row["measurementRole"]=json!(if i<4{"boundary"}else{"independent-check"});
        }
        let fitted=complete(&registered,&enrolled,&mut b,&cancel).unwrap();
        assert_eq!(fitted["representation"],outcome["representation"]);
        for (field,foreign) in [("observationCharacterForm",json!("different-form")),
            ("observationComponent",json!("sleeve")),("observationRegisteredState",json!("f".repeat(64))),
            ("observationFrame",json!("other-frame")),("measurementRole",json!("boundary"))]{
            let mut unrelated=registered.clone();unrelated["vertices"][4][field]=foreign;
            let error=complete(&unrelated,&enrolled,&mut b,&cancel).unwrap_err().to_string();
            assert!(error.contains("ordinary metric witness"),"{field}: {error}");
        }
        input["vertices"][4]["position"][2]=json!(2);
        let unsupported=complete(&input,&policy,&mut b,&cancel).unwrap();
        assert_eq!(unsupported["reason"],"independent-surface-geometry-disagrees");
        assert!(unsupported["representation"].is_null());
    }

    #[test]
    fn actual_revealed_counterpart_points_are_retained_only_behind_a_distinct_observed_foreground(){
        use image::ImageEncoder;
        use sha2::{Digest,Sha256};
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(1<<28,1<<27);
        let make_depth=|code:u16|{
            let samples=(0..24*24).flat_map(|_|code.to_ne_bytes()).collect::<Vec<_>>();
            let mut out=Vec::new();
            image::codecs::png::PngEncoder::new(&mut out).write_image(&samples,24,24,image::ExtendedColorType::L16).unwrap();
            let hash=format!("{:x}",Sha256::digest(&out));(out,hash)
        };
        let crown=|id:&str,chart:[f64;2],position:[f64;3],role:&str,source:&str,media:char|json!({
            "id":id,"chart":chart,"position":position,"visibility":role,"evidence":source,"sourceMediaSha256":media.to_string().repeat(64),
            "sourceWork":format!("work-{source}"),"captureLineage":[format!("capture-{source}")],"observationRevision":"signed-previous-metric-revision",
            "observationCharacterForm":"canonical-cloak-form","observationComponent":"cloak","observationFrame":"part",
            "observationState":"measured-metric","observationRegisteredState":"e".repeat(64),
            "measurementRole":if role=="revealed"{"revealed-counterpart"}else if role=="check"{"independent-check"}else{"boundary"}});
        let root=10f64.sqrt();
        let denominator=2./root+1./2f64.sqrt()+1.;
        // The independent geometry fixture has analytic five-neighbor data,
        // never inserted as an anchor. One actual revealed anchor is not
        // coplanar with the old outer boundary.
        let expected=[(4./root+2.)/denominator,(4./root+4./2f64.sqrt()+2.)/denominator,4.+0.01/denominator];
        let (raw,hash)=make_depth(200);
        let mut input=json!({"schema":"asterion.character-hidden-surface/1","frame":"part","component":"cloak","units":"m",
            "vertices":[
                crown("a",[0.,0.],[0.,0.,4.],"boundary","fit",'a'),
                crown("b",[4.,0.],[4.,0.,4.],"boundary","fit",'a'),
                crown("c",[4.,4.],[4.,4.,4.],"boundary","fit",'a'),
                crown("d",[0.,4.],[0.,4.,4.],"boundary","fit",'a'),
                crown("e",[1.,1.],[1.,1.,4.02],"revealed","revealed",'b'),
                crown("f",[3.,1.],[3.,1.,4.],"revealed","revealed",'b'),
                crown("g",[3.,3.],[3.,3.,4.],"revealed","revealed",'b'),
                crown("h",[1.,3.],expected,"check","independent",'c')
            ],"faces":[[0,1,5],[0,5,4],[1,2,6],[1,6,5],[2,3,7],[2,7,6],[3,0,7],[0,4,7],[4,5,6],[4,6,7]],
            "occlusionCapture":{"schema":"asterion.character-hidden-patch-target-occluder/1","evidenceRoot":"target-record",
                "characterForm":"canonical-cloak-form","registeredStateSha256":"e".repeat(64),"frame":"part","component":"cloak","units":"m","pixelConvention":"top-left-pixel-cell",
                "observedOccluder":"opaque-nearer-surface-observed","sourceWork":"separate-foreground-work",
                "captureLineage":["separate-foreground-capture"],"sourceMediaSha256":"d".repeat(64),
                "camera":[[8,0,8,0],[0,8,8,0],[0,0,1,0]],"extent":[24,24],
                "nativeDepth":{"schema":"asterion.character-calibrated-original-depth/1","captureRoot":"target-record",
                    "frame":"part","component":"cloak","extent":[24,24],"pixelConvention":"top-left-pixel-cell","mime":"image/png",
                    "kind":"first-visible-axial-depth-rounded","units":"m","sourceRoot":"original-depth","sha256":hash,
                    "encodedBytes":raw.len(),"metresPerCode":0.01,"offsetMetres":0.0,"maximumAbsoluteErrorMetres":0.01,"invalidCodes":[0]},
                "nativeDepthInput":{"nativeBytes":raw}}});
        let mut policy=json!({"evidence":["fit","revealed","independent"],"maximumIterations":64,"maximumVertices":16,
            "maximumFaces":24,"maximumEquationErrorMetres":1e-8,"maximumHeldoutErrorMetres":1e-5,
            "minimumChartEdge":0.001,"minimumBoundaryAnchors":3,"maximumValidationPairs":128,
            "occludedViewVerification":{"schema":"asterion.character-depth-patch-occlusion-policy/1","evidenceRoot":"target-record",
                "originalDepthRoot":"original-depth","sha256":hash,"component":"cloak","characterForm":"canonical-cloak-form","registeredStateSha256":"e".repeat(64),
                "encodedBytes":raw.len(),"maximumPixels":576,"maximumRasterComparisons":16384,"minimumRevealedVertices":2,
                "minimumOccludedInteriorFaces":1,"minimumAxialDepthMetres":0.01,"minimumForegroundSeparationMetres":0.05,
                "maximumPositionExpansionMetres":0.01,"projectionMarginPixels":0.01}});
        // Surplus request fields on real metric rows and unknown vertices
        // must never claim independent source authority in the retained body.
        input["vertices"][0]["nativeDepth"]=json!({"sourceRoot":"not-an-admitted-depth","sha256":"9".repeat(64)});
        input["vertices"][0]["evidenceRoot"]=json!("not-an-admitted-root");
        input["occlusionCapture"]["nativeColor"]=json!({"sourceRoot":"not-an-admitted-color","sha256":"8".repeat(64)});
        let legitimate=complete(&input,&policy,&mut b,&cancel).unwrap();
        assert_eq!(legitimate["state"],"inferred-supported-candidate");
        let originals=legitimate["retainedCompletionScope"]["sourceCaptureAuthority"].as_array().unwrap();
        assert_eq!(originals[0]["evidence"],"fit");
        assert!(originals[0].get("nativeDepth").is_none());
        assert!(originals[0].get("evidenceRoot").is_none());
        assert!(originals.last().unwrap().get("nativeColor").is_none());
        assert_eq!(originals.last().unwrap()["nativeDepth"]["sourceRoot"],"original-depth");
        let mut caller_unknown=input.clone();
        caller_unknown["vertices"].as_array_mut().unwrap().push(json!({
            "id":"topology-only","visibility":"occluded","chart":[0.,0.],
            "evidence":"not_an_original","sourceWork":"not_a_work","captureLineage":["not_a_capture"],
            "nativeMask":{"sourceRoot":"not_a_mask","sha256":"7".repeat(64)}}));
        assert_eq!(&retained_completion_sources(&caller_unknown,false,&mut b,&cancel).unwrap(),originals);
        assert_eq!(legitimate["representation"]["vertices"][4],json!([1.0,1.0,4.02]));
        assert_eq!(legitimate["representation"]["observedBoundary"][4],false);
        assert_eq!(legitimate["representation"]["directlyMeasuredOrAnchored"][4],true);
        assert_eq!(legitimate["revealedCounterpartVertices"].as_array().unwrap().len(),3);
        assert_eq!(legitimate["targetOcclusionVerification"]["checkedCompletelyInteriorFaces"].as_array().unwrap().len(),2);
        assert_eq!(legitimate["targetOcclusionVerification"]["unobservedShapeProvedAsAnatomy"],false);

        let mut coupled=input.clone();
        coupled["occlusionCapture"]["captureLineage"]=json!(["capture-revealed"]);
        assert!(complete(&coupled,&policy,&mut b,&cancel).unwrap_err().to_string().contains("share a capture lineage"));

        let (wrong,new_hash)=make_depth(450);
        input["occlusionCapture"]["nativeDepth"]["sha256"]=json!(new_hash);
        input["occlusionCapture"]["nativeDepth"]["encodedBytes"]=json!(wrong.len());
        input["occlusionCapture"]["nativeDepthInput"]=json!({"nativeBytes":wrong});
        policy["occludedViewVerification"]["sha256"]=json!(new_hash);
        policy["occludedViewVerification"]["encodedBytes"]=input["occlusionCapture"]["nativeDepth"]["encodedBytes"].clone();
        let rejected=complete(&input,&policy,&mut b,&cancel).unwrap();
        assert_eq!(rejected["reason"],"independent-target-occluder-does-not-support-the-actual-hidden-patch");
        assert!(rejected["representation"].is_null());
    }

    #[test]
    fn heldout_calibrated_diffuse_disagreement_does_not_replace_valid_geometry(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let witness=|id,chart,position,visibility,source,rgb|json!({"id":id,"chart":chart,"position":position,"visibility":visibility,
            "evidence":source,"sourceWork":format!("work-{source}"),"captureLineage":[format!("capture-{source}")],
            "appearance":{"schema":"asterion.character-calibrated-diffuse/1","kind":"diffuse-albedo","colorSpace":"linear-srgb",
                "calibration":"pinned-calibration","rgb":rgb}});
        let mut input=json!({"schema":"asterion.character-hidden-surface/1","frame":"part","units":"m","inferAppearance":true,
            "vertices":[witness("a",[0.,0.],[0.,0.,1.],"boundary","fit",[0.,0.,0.]),
                witness("b",[1.,0.],[1.,0.,1.],"boundary","fit",[1.,0.,0.]),
                witness("c",[1.,1.],[1.,1.,1.],"boundary","fit",[1.,0.,0.]),
                witness("d",[0.,1.],[0.,1.,1.],"boundary","fit",[0.,0.,0.]),
                witness("center",[0.5,0.5],[0.5,0.5,1.],"check","check",[0.5,0.,0.])],
            "faces":[[0,1,4],[1,2,4],[2,3,4],[3,0,4]]});
        let policy=json!({"evidence":["fit","check"],"maximumIterations":64,"maximumVertices":16,
            "maximumFaces":16,"maximumEquationErrorMetres":1e-8,"maximumHeldoutErrorMetres":1e-4,
            "minimumChartEdge":0.001,"minimumBoundaryAnchors":3,"maximumValidationPairs":64,
            "maximumAppearanceEquationError":1e-8,"maximumHeldoutAppearanceError":1e-4});
        let result=complete(&input,&policy,&mut b,&c).unwrap();
        assert_eq!(result["appearanceVerification"]["state"],"inferred-supported-candidate");
        let colors=&result["representation"]["colors"]["0"];
        assert_eq!(colors[4][3],1.);
        assert_eq!(colors[4][0],result["representation"]["appearance"]["valuePerVertex"][4][0]);
        assert!((result["representation"]["appearance"]["valuePerVertex"][4][0].as_f64().unwrap()-0.5).abs()<1e-8);
        input["vertices"][4]["appearance"]["rgb"]=json!([0.75,0.,0.]);
        let result=complete(&input,&policy,&mut b,&c).unwrap();
        assert_eq!(result["state"],"inferred-supported-candidate");
        assert_eq!(result["appearanceVerification"]["state"],"independent-diffuse-appearance-disagrees");
        assert!(result["representation"]["appearance"].is_null());
        assert!(result["representation"]["colors"].is_null());
    }

    #[test]
    fn registered_differential_preserves_a_measured_prior_bulge_without_fitting_the_new_check(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<25);
        let original=[("l",[0.,0.],[0.,0.,1.]),("r",[1.,0.],[1.,0.,1.]),("t",[0.,1.],[0.,1.,1.]),
            ("tip",[0.25,0.25],[0.25,0.25,1.25])];
        let faces=json!([[0,1,3],[1,2,3],[2,0,3]]);
        let prior_media="1".repeat(64);let fit_media="2".repeat(64);let check_media="3".repeat(64);
        let reference_state="4".repeat(64);let target_state="5".repeat(64);
        let rows=original.iter().enumerate().map(|(i,(id,chart,point))|{
            let heldout=i==3;
            let role=if heldout{"independent-check"}else{"boundary"};
            let source=if heldout{"check"}else{"fit"};
            json!({"id":id,"chart":chart,"position":[point[0]+0.125,point[1],point[2]],"visibility":if heldout{"check"}else{"boundary"},
                "evidence":source,"sourceWork":source,"captureLineage":[source],"sourceMediaSha256":if heldout{&check_media}else{&fit_media},
                "measurementRole":role,"observationCharacterForm":"formA","observationComponent":"coat",
                "observationRegisteredState":target_state,"observationFrame":"world","observationState":"measured-metric"})
        }).collect::<Vec<_>>();
        let reference=json!({"schema":"asterion.character-owned-differential-surface/1","units":"m","frame":"world",
            "positionAuthority":"observed-metric-native-topology","characterForm":"formA","component":"coat",
            "evidenceRoot":"prior","sourceWork":"prior-work","captureLineage":["prior-capture"],"sourceMediaSha256":prior_media,
            "acquisitionRevision":"exact-prior","registeredStateSha256":reference_state,
            "vertices":original.iter().map(|(id,chart,position)|json!({"id":id,"chart":chart,"position":position,
                "epistemic":"measured-metric","sourceMediaSha256":prior_media})).collect::<Vec<_>>(),"faces":faces});
        let mut input=json!({"schema":"asterion.character-hidden-surface/1","units":"m","frame":"world","component":"coat",
            "retainReferenceDifferential":true,"shapeReference":reference,"vertices":rows,"faces":faces});
        let policy=json!({"evidence":["fit","check"],"maximumIterations":64,"maximumVertices":16,"maximumFaces":16,
            "maximumEquationErrorMetres":1e-8,"maximumHeldoutErrorMetres":1e-4,"minimumChartEdge":0.001,
            "minimumBoundaryAnchors":3,"maximumValidationPairs":64,
            "shapeReference":{"schema":"asterion.character-owned-differential-surface-policy/1","evidenceRoot":"prior",
                "characterForm":"formA","component":"coat","registeredReferenceStateSha256":reference_state,
                "registeredTargetStateSha256":target_state,"maximumRegistrationCorrectionMetres":0.2,"minimumIndependentChecksPerPatch":1}});
        let accepted=complete(&input,&policy,&mut b,&c).unwrap();
        assert_eq!(accepted["state"],"inferred-supported-candidate");
        assert_eq!(accepted["representation"]["vertices"][3][2],1.25);
        assert_eq!(accepted["representation"]["directlyMeasuredOrAnchored"][3],false);
        let mut scaled=input.clone();
        for (i,(_,_,point)) in original.iter().enumerate(){
            scaled["vertices"][i]["position"]=json!([point[0]*1.125+0.25,point[1]*1.125-0.125,point[2]*1.125]);
        }
        let mut metric_policy=policy.clone();
        metric_policy["shapeReference"]["metricAlignment"]=json!({
            "schema":"asterion.character-positive-similarity-differential-registration/1",
            "minimumIsotropicScale":1.05,"maximumIsotropicScale":1.2,"maximumRotationRadians":0.1,
            "maximumTranslationMetres":0.5,"maximumFitErrorMetres":1e-8,"maximumHeldoutErrorMetres":1e-8,
            "maximumJacobiRotations":96,"normalizedEigenTolerance":1e-12,"minimumNormalizedEigenGap":0.001,
            "minimumIndependentAlignmentChecks":1,"minimumIndependentAlignmentCaptures":1});
        let registered=complete(&scaled,&metric_policy,&mut b,&c).unwrap();
        assert_eq!(registered["state"],"inferred-supported-candidate");
        let receipt=&registered["shapeReferenceVerification"]["positiveMetricSimilarityAlignment"];
        assert!((receipt["isotropicScale"].as_f64().unwrap()-1.125).abs()<1e-8);
        assert_eq!(receipt["heldoutUsedForFitting"],false);
        assert_eq!(registered["representation"]["directlyMeasuredOrAnchored"][3],false);
        assert!((registered["representation"]["vertices"][3][2].as_f64().unwrap()-1.40625).abs()<1e-8);
        scaled["vertices"][3]["position"][2]=json!(1.5);
        assert_eq!(complete(&scaled,&metric_policy,&mut b,&c).unwrap()["reason"],
            "positive-metric-reference-alignment-not-supported-by-originals");
        input["vertices"][3]["position"][2]=json!(1.5);
        assert_eq!(complete(&input,&policy,&mut b,&c).unwrap()["reason"],"independent-surface-geometry-disagrees");
        input["shapeReference"]["captureLineage"]=json!(["check"]);
        assert!(complete(&input,&policy,&mut b,&c).is_err());
    }

}
