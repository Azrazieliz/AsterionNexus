//! E09's source-authored K03 spectral scene acquisition. No ordinary
//! photograph is treated as calibrated radiometry; only explicit, original
//! source records with known spectral units and target bindings can teach
//! a measured physical parameter. The resulting material proposal is still
//! conditional on its authored model and must undergo normal review.
use crate::{owned_inference::Budget,owned_mechanics::interval::{Range,log_range,exp_range},Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
const BASE:&str="asterion.authored-theme-radiometric-scene-source/1";
const MEASURE:&str="asterion.authored-theme-spectral-measurement/1";
const PHYSICAL:&str="asterion.theme-radiometric-scene/1";

fn sha(raw:&[u8])->String{format!("{:x}",Sha256::digest(raw))}
fn pin(v:&Value)->bool{v.as_str().is_some_and(|s|s.len()==64&&s.bytes().all(|n|n.is_ascii_digit()||matches!(n,b'a'..=b'f')))}
fn retained(v:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let n=crate::native_program::value_bytes(v,b.max_bytes,0)?;
    b.reserve(n.checked_add(256).ok_or("E_LIMIT: E09 physical acquisition representation")?)?;
    b.charge(n.div_ceil(8)+1,c)
}
fn exact_document(row:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let Some(root)=row["root"].as_str()else{return Ok(None)};
    let mut originals=row["native"]["observations"].as_array().into_iter().flatten().filter_map(|o|o["selection"]["text"].as_str());
    let Some(raw)=originals.next()else{return Ok(None)};
    if originals.next().is_some()||!raw.trim_start().starts_with('{')||(!raw.contains(BASE)&&!raw.contains(MEASURE)){return Ok(None)}
    b.charge(raw.len()as u64+1,c)?;
    if row["sha256"]!=root||row["bytes"]!=raw.len()as u64||sha(raw.as_bytes())!=root{return Ok(None)}
    let parsed=b.with_live_scope(|b|{
        b.reserve((raw.len()as u64).checked_mul(32).ok_or("E_LIMIT: authored radiometric source parse")?)?;
        Ok(serde_json::from_str::<Value>(raw).ok())
    })?;
    if let Some(value)=parsed.as_ref(){retained(value,b,c)?;}
    Ok(parsed.filter(|v|matches!(v["schema"].as_str(),Some(BASE|MEASURE))))
}
fn finite(v:&Value)->Option<f64>{v.as_f64().filter(|n|n.is_finite())}
fn exact_positive(v:&Value)->Option<f64>{finite(v).filter(|n|*n>0.)}
fn field(v:&Value)->Option<&str>{v.as_str().filter(|s|!s.trim().is_empty())}
fn actual_range(value:f64,error:f64,positive:bool)->Option<Range>{
    if value<0.||error<0.||!value.is_finite()||!error.is_finite(){return None}
    let lo=Range::exact(value).sub(Range::exact(error));let hi=Range::exact(value).add(Range::exact(error));
    if !lo.defined||!hi.defined||positive&&lo.low<=0.{return None}
    let range=Range::interval(lo.low.max(0.),hi.high);
    range.defined.then_some(range)
}
fn pi()->Range{let p=std::f64::consts::PI;Range::interval(f64::from_bits(p.to_bits()-1),f64::from_bits(p.to_bits()+1))}
fn pair(a:Range,z:Range)->Option<Range>{
    if !a.defined||!z.defined{return None}
    let result=Range::interval(a.low.max(z.low),a.high.min(z.high));
    result.defined.then_some(result)
}
#[derive(Clone,Copy,PartialEq,Eq)]
enum Model{Lambert,Absorption}
impl Model{
    fn parse(value:&str)->Option<Self>{match value{"lambertian-passive-diffuse-reflectance"=>Some(Self::Lambert),"homogeneous-nonemitting-unscattered-transmission"=>Some(Self::Absorption),_=>None}}
    fn units(self)->(&'static str,&'static str){match self{Self::Lambert=>("spectral-irradiance-per-nm","reflected-spectral-radiance-per-nm"),Self::Absorption=>("open-spectral-radiance-per-nm","transmitted-spectral-radiance-per-nm")}}
    fn coefficient(self)->&'static str{match self{Self::Lambert=>"dimensionless-reflectance",Self::Absorption=>"inverse-metres"}}
    fn infer(self,input:Range,output:Range,length:Option<Range>,b:&mut Budget,c:&AtomicBool)->Result<Option<Range>>{
        let r=output.div(input);if !r.defined{return Ok(None)}
        let result=match self{
            Self::Lambert=>pair(r.mul(pi()),Range::interval(0.,1.)),
            Self::Absorption=>{
                let Some(length)=length else{return Ok(None)};
                if output.low<=0.||r.low<=0.{return Ok(None)} // unresolved or underflowing transmission does not identify a finite coefficient
                let Some(r)=pair(r,Range::interval(f64::from_bits(1),1.))else{return Ok(None)};
                let estimate=log_range(r,b,c)?.neg().div(length);
                if estimate.defined{pair(estimate,Range::interval(0.,f64::MAX))}else{None}
            }
        };
        Ok(result)
    }
    fn predict(self,input:Range,coefficient:f64,length:Option<Range>,b:&mut Budget,c:&AtomicBool)->Result<Option<Range>>{
        let x=Range::exact(coefficient);
        let prediction=match self{Self::Lambert=>input.mul(x).div(pi()),Self::Absorption=>{
            let Some(length)=length else{return Ok(None)};input.mul(exp_range(x.mul(length).neg(),b,c)?)
        }};
        Ok(prediction.defined.then_some(prediction))
    }
}
#[derive(Clone)]
struct Base{root:String,version:String,scene:Value}
struct Sample{root:String,fit:bool,id:String,condition:String,inputs:Vec<Range>,outputs:Vec<Range>,length:Option<Range>}
struct Revision{base:Base,fitted:Value,laws:Vec<Value>,unresolved:Vec<Value>}
fn exact_band_array(v:&Value,n:usize)->Option<Vec<f64>>{
    v.as_array().filter(|a|a.len()==n)?.iter().map(finite).collect()
}
fn bands(v:&Value)->Option<Vec<f64>>{
    let a=v.as_array()?;if a.is_empty(){return None}
    let result=exact_band_array(v,a.len())?;
    if result[0]<=0.||result.windows(2).any(|w|w[0]>=w[1]){return None}Some(result)
}
fn validate_target<'a>(base:&'a Base,target:&Value)->Option<(Model,&'a Value,usize)>{
    if target["baseSourceRoot"]!=base.root||target["versionId"]!=base.version||base.scene["schema"]!=PHYSICAL||
        base.scene["scene"]["lengthUnit"]!="m"||base.scene["scene"]["spectralUnit"]!="per-nm"||base.scene["transport"]["schema"]!="asterion.transport/1"||
        base.scene["transport"]["numericPolicy"]!="strict-reference-v1"||target["wavelengthsNm"]!=base.scene["transport"]["wavelengthsNm"]{return None}
    let n=bands(&target["wavelengthsNm"])?.len();let model=Model::parse(field(&target["model"])?)?;
    let path=field(&target["parameterPath"])?;let mut parts=path.strip_prefix("/scene/")?.split('/');
    let family=parts.next()?;let index=parts.next()?;let slot=index.parse::<usize>().ok()?;if slot.to_string()!=index{return None}
    let name=parts.next()?;if parts.next().is_some(){return None}
    let item=base.scene["scene"].get(family)?.as_array()?.get(slot)?;
    let v=item.get(name)?;
    match model{
        Model::Lambert=>if family!="materials"||name!="albedo"||item["kind"]!="diffuse"||!item["interiorMedium"].is_null()||
            item["fields"].get("albedo").is_some()||item["fields"].get("normal").is_some()||item["fields"].get("emissionRadiance").is_some()||
            exact_band_array(&item["emissionRadiance"],n)?.iter().any(|x|*x!=0.){return None},
        Model::Absorption=>if family!="media"||name!="absorptionPerMeter"||item.get("grid").is_some_and(|v|!v.is_null())||
            exact_band_array(&item["scatteringPerMeter"],n)?.iter().any(|x|*x!=0.)||
            item.get("emissionRadiancePerMeter").is_some_and(|a|exact_band_array(a,n).is_none_or(|a|a.iter().any(|x|*x!=0.))){return None}
    }
    exact_band_array(v,n)?;
    Some((model,v,n))
}
fn sample(row:&Value,root:&str,fit:bool,model:Model,n:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Sample>>{
    b.charge(n as u64+1,c)?;
    let Some(id)=field(&row["id"])else{return Ok(None)};
    let(Some(a),Some(z),Some(ae),Some(ze))=(exact_band_array(&row["input"],n),exact_band_array(&row["output"],n),
        exact_band_array(&row["inputAbsoluteUncertainty"],n),exact_band_array(&row["outputAbsoluteUncertainty"],n))else{return Ok(None)};
    let mut inputs=Vec::new();let mut outputs=Vec::new();
    for i in 0..n{
        b.charge(1,c)?;let(Some(input),Some(output))=(actual_range(a[i],ae[i],true),actual_range(z[i],ze[i],false))else{return Ok(None)};
        inputs.push(input);outputs.push(output);
    }
    let length=if model==Model::Absorption{
        let(Some(distance),Some(error))=(finite(&row["pathLengthMetres"]),finite(&row["pathLengthAbsoluteUncertaintyMetres"]))else{return Ok(None)};
        let Some(range)=actual_range(distance,error,true)else{return Ok(None)};Some(range)
    }else{
        if row.get("pathLengthMetres").is_some(){return Ok(None)}None
    };
    let condition=crate::operative::digest_metered("theme-spectral-condition/1",&json!({"input":row["input"],"pathLengthMetres":row["pathLengthMetres"]}),&mut|n|b.charge(n,c))?;
    b.reserve((n as u64).checked_mul(64).and_then(|v|v.checked_add(id.len()as u64+root.len()as u64+192)).ok_or("E_LIMIT: measured theme sample")?)?;
    Ok(Some(Sample{root:root.into(),fit,id:id.into(),condition,inputs,outputs,length}))
}
fn reject(reason:&str)->Value{json!({"state":"unresolved","reason":reason,"independentlyAccepted":false})}
fn fit(base:&Base,target:&Value,docs:&[(String,Value)],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let Some((model,prior,n))=validate_target(base,target)else{return Ok(reject("unsupported-or-mismatched-exact-authored-physical-target"))};
    let Some(max_width)=exact_positive(&target["maximumCoefficientWidth"])else{return Ok(reject("missing-authored-identification-width"))};
    let units=model.units();let mut calibration=BTreeSet::<String>::new();let mut acquisitions=BTreeSet::<String>::new();
    let mut ids=BTreeSet::<String>::new();let mut samples=Vec::new();
    for(root,doc)in docs{
        b.charge(1,c)?;
        let fit=match doc["partition"].as_str(){Some("fit")=>true,Some("heldout")=>false,_=>return Ok(reject("unknown-measurement-partition"))};
        let Some(acquisition)=field(&doc["acquisitionId"])else{return Ok(reject("missing-actual-acquisition-identity"))};
        if doc["target"]!=*target||doc["inputUnit"]!=units.0||doc["outputUnit"]!=units.1||doc["unclipped"]!=true||
            !pin(&doc["calibrationSha256"])||!acquisitions.insert(acquisition.into()){
            return Ok(reject("incompatible-or-repeated-original-acquisition"))
        }
        calibration.insert(doc["calibrationSha256"].as_str().unwrap().into());
        let Some(rows)=doc["measurements"].as_array().filter(|a|!a.is_empty())else{return Ok(reject("missing-actual-spectral-measurement"))};
        for row in rows{
            let Some(sample)=sample(row,root,fit,model,n,b,c)?else{return Ok(reject("unresolved-measurement-value-or-uncertainty"))};
            if !ids.insert(sample.id.clone()){return Ok(reject("repeated-measurement-identity"))}
            samples.push(sample);
        }
    }
    let fit_rows=samples.iter().filter(|s|s.fit).collect::<Vec<_>>();
    let check_rows=samples.iter().filter(|s|!s.fit).collect::<Vec<_>>();
    let fit_roots=fit_rows.iter().map(|s|s.root.as_str()).collect::<BTreeSet<_>>();
    let held_roots=check_rows.iter().map(|s|s.root.as_str()).collect::<BTreeSet<_>>();
    let conditions=fit_rows.iter().map(|s|s.condition.as_str()).collect::<BTreeSet<_>>();
    if fit_rows.is_empty()||check_rows.is_empty()||!fit_roots.is_disjoint(&held_roots)||
        !check_rows.iter().any(|s|!conditions.contains(s.condition.as_str())){
        return Ok(reject("missing-distinct-heldout-original-and-new-measurement-condition"))
    }
    let mut coefficient=Vec::new();let mut bounds=Vec::new();
    for band in 0..n{
        b.charge(1,c)?;
        let mut envelope=None;
        for sample in &fit_rows{
            let Some(range)=model.infer(sample.inputs[band],sample.outputs[band],sample.length,b,c)?else{return Ok(reject("fit-observation-does-not-resolve-passive-law"))};
            envelope=if let Some(previous)=envelope{pair(previous,range)}else{Some(range)};
            if envelope.is_none(){return Ok(reject("fit-observations-disagree-on-declared-physical-law"))}
        }
        let range=envelope.unwrap();
        if range.high-range.low>max_width{return Ok(reject("fit-coefficient-not-identified-within-authored-uncertainty"))}
        let value=range.low+(range.high-range.low)*0.5;
        if !value.is_finite(){return Ok(reject("fit-coefficient-not-finite"))}
        coefficient.push(value);bounds.push([range.low,range.high]);
    }
    let mut heldout=Vec::new();let mut supported=true;
    for sample in &check_rows{
        let mut prediction=Vec::new();
        for band in 0..n{
            b.charge(1,c)?;
            let Some(predicted)=model.predict(sample.inputs[band],coefficient[band],sample.length,b,c)?else{return Ok(reject("unresolved-heldout-physical-prediction"))};
            let observed=sample.outputs[band];let matches=pair(predicted,observed).is_some();supported&=matches;
            prediction.push(json!({"predictedRange":[predicted.low,predicted.high],"observedRange":[observed.low,observed.high],"compatible":matches}));
        }
        let entry=json!({"sourceRoot":sample.root,"measurementId":sample.id,"newCondition":!conditions.contains(sample.condition.as_str()),"spectralComparisons":prediction});
        retained(&entry,b,c)?;heldout.push(entry);
    }
    Ok(json!({"state":if supported{"fit-and-distinct-heldout-conditionally-compatible"}else{"heldout-incompatible"},
        "target":target,"priorValue":prior,"selectedCoefficient":coefficient,"coefficientFitBounds":bounds,"coefficientUnit":model.coefficient(),
        "fitSourceRoots":fit_roots,"heldoutSourceRoots":held_roots,"calibrationPins":calibration,"heldoutPredictions":heldout,
        "heldoutUsedForFitting":false,"independentlyAccepted":false,"physicalTruthEstablished":false,"canonicalWrite":false}))
}
fn acquire(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vec<Revision>>{
    let Some(rows)=context["task"]["evidence"].as_array()else{return Ok(Vec::new())};
    let mut counts=BTreeMap::<&str,usize>::new();for row in rows{b.charge(1,c)?;if let Some(root)=row["root"].as_str(){*counts.entry(root).or_default()+=1;}}
    let mut bases=Vec::<Base>::new();let mut measures=BTreeMap::<(String,String),Vec<(String,Value)>>::new();
    for row in rows{
        b.charge(1,c)?;let Some(root)=row["root"].as_str()else{continue};if counts.get(root)!=Some(&1){continue}
        let Some(doc)=exact_document(row,b,c)?else{continue};
        if doc["schema"]==BASE{
            if let Some(version)=field(&doc["versionId"]){bases.push(Base{root:root.into(),version:version.into(),scene:doc["physicalScene"].clone()});}
        }else if doc["schema"]==MEASURE{
            if let(Some(base),Some(path))=(field(&doc["target"]["baseSourceRoot"]),field(&doc["target"]["parameterPath"])){
                measures.entry((base.into(),path.into())).or_default().push((root.into(),doc));
            }
        }
    }
    let mut revisions=Vec::new();
    for base in bases{
        let mut fitted=base.scene.clone();let mut laws=Vec::new();let mut unresolved=Vec::new();
        for((root,path),docs)in measures.iter().filter(|((root,_),_)|root==&base.root){
            b.charge(1,c)?;let _=root;
            let target=&docs[0].1["target"];
            let result=b.with_live_scope(|b|fit(&base,target,docs,b,c))?;
            retained(&result,b,c)?;
            if result["state"]=="fit-and-distinct-heldout-conditionally-compatible"{
                let Some(slot)=fitted.pointer_mut(path)else{return Err("E_INTEGRITY: validated physical target disappeared".into())};
                *slot=result["selectedCoefficient"].clone();laws.push(result);
            }else{unresolved.push(json!({"target":target,"result":result}));}
        }
        retained(&fitted,b,c)?;
        revisions.push(Revision{base,fitted,laws,unresolved});
    }
    Ok(revisions)
}
pub(crate) fn summarize(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let revisions=acquire(context,b,c)?;
    if revisions.is_empty(){return Ok(None)}
    let rows=revisions.into_iter().map(|r|json!({"baseSourceRoot":r.base.root,"versionId":r.base.version,
        "conditionallyFittedLaws":r.laws,"unresolved":r.unresolved,"physicalTruthEstablished":false})).collect::<Vec<_>>();
    let result=json!({"schema":"asterion.theme-source-spectral-acquisition/1","versions":rows,"canonicalTruth":false,"independentlyAccepted":false});
    retained(&result,b,c)?;Ok(Some(result))
}
struct Projection{index:usize,operation:String,program:Value,root:Option<Value>}
/// Lower an exact owner-version reference into the actual acquired
/// constructor. It reads the live signed profile at invocation; no frozen
/// measurement snapshot can override a later authorized source edit.
fn projection(candidate:&Value,operation:&str,versions:&[String],task:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<Projection>>{
    let Some(key)=candidate["operations"][operation]["nativeRef"].as_str()else{return Ok(None)};
    let Some(export)=candidate["exports"].get(operation).filter(|v|v["object"]==candidate["operations"][operation])else{return Ok(None)};
    let Some(rows)=candidate["mechanisms"].as_array()else{return Ok(None)};
    let mut matched=rows.iter().enumerate().filter(|(_,r)|r["key"]==key);
    let Some((index,row))=matched.next()else{return Ok(None)};
    if matched.next().is_some()||row["kernel"]!="native.program"||row["program"]["schema"]!="asterion.program/1"||
        row["program"]["numericPolicy"]!="strict-reference-v1"||!row["program"]["body"].is_object(){return Ok(None)}
    let contract=&row["contract"];
    if if task{contract["inputs"].get("request").is_none()||contract["outputs"].get("nativeState").is_none()}
        else{contract["inputs"].get("version").is_none()||contract["outputs"].get("solutions").is_none()}{return Ok(None)}
    let Some(roots)=export["closureRoots"].as_array()else{return Ok(None)};
    let root=json!({"table":"objects","id":{"nativeRef":"$profile"}});
    let additional_root=(!roots.contains(&root)).then_some(root.clone());
    let constant=|v:Value|json!({"op":"const","value":v});
    let var=|name:&str|json!({"op":"var","name":name});
    let get=|v:Value,path:&str|json!({"op":"get","value":v,"path":path});
    let optional=|v:Value,path:&str|json!({"op":"get","value":v,"path":path,"default":{"op":"const","value":null}});
    let record=|fields:Value|json!({"op":"record","fields":fields});
    let merge=|a:Value,z:Value|json!({"op":"merge","replace":true,"args":[a,z]});
    let compare=|operator:&str,a:Value,z:Value|json!({"op":"compare","operator":operator,"args":[a,z]});
    let owner=var("__creator_physical_page");
    let base_output=var("__creator_physical_result");
    let raw_scene=var("__creator_physical_scene");
    let source_scene=json!({"op":"if","condition":compare("eq",optional(raw_scene.clone(),"/schema"),constant(json!(PHYSICAL))),
        "then":raw_scene.clone(),"else":constant(Value::Null)});
    let version=json!({"op":"input","path":if task{"/request/version"}else{"/version"}});
    let attach=|output:Value|merge(output.clone(),record(json!({"solutions":{"op":"map","value":get(output,"/solutions"),
        "itemName":"__creator_physical_solution","body":merge(var("__creator_physical_solution"),record(json!({"native":
            merge(get(var("__creator_physical_solution"),"/native"),record(json!({"physicalScene":source_scene.clone()})))})))}})));
    let solution_output=if task{
        let state=optional(base_output.clone(),"/nativeState");
        json!({"op":"if","condition":compare("ne",optional(state.clone(),"/solutions"),constant(Value::Null)),
            "then":merge(base_output.clone(),record(json!({"nativeState":attach(state)}))),"else":base_output.clone()})
    }else{attach(base_output.clone())};
    let versions_expr=get(json!({"op":"at","value":get(owner.clone(),"/records"),"key":constant(json!(0))}),"/payload/data/theme/versions");
    let physical=optional(json!({"op":"at","value":versions_expr,"key":version.clone()}),"/physicalScene");
    let live=json!({"op":"let","bindings":[{"name":"__creator_physical_page","value":{"op":"native.query","request":record(json!({
        "operation":constant(json!("get")),"kind":constant(json!("objects")),"revision":constant(json!("self")),
        "id":constant(json!({"nativeRef":"$profile"})),"limit":constant(json!(1))}))}},
        {"name":"__creator_physical_scene","value":{"op":"assert","condition":compare("eq",json!({"op":"length","value":get(owner,"/records")}),constant(json!(1))),
            "value":physical,"code":"exact-authored-physical-theme-profile"}}],
        "body":solution_output});
    let mut program=row["program"].clone();let original=program["body"].take();
    program["body"]=json!({"op":"let","bindings":[{"name":"__creator_physical_result","value":original}],
        "body":{"op":"if","condition":compare("in",version,constant(json!(versions))),"then":live,"else":base_output}});
    retained(&program,b,c)?;
    Ok(Some(Projection{index,operation:operation.into(),program,root:additional_root}))
}
/// Materialize only a native learned K03 version explicitly matching an
/// authored original and its exact calibrated target. Never alter other
/// geometry, camera, textures, materials, versions or canonical authority.
pub(crate) fn enact(candidate:&mut Value,context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if candidate["derivative"]!="K03"{return Ok(Value::Null)}
    let Some(versions)=candidate["data"]["theme"]["versions"].as_object()else{return Ok(Value::Null)};
    let proposal=b.with_live_scope(|b|{
        let revisions=acquire(context,b,c)?;
        let mut counts=BTreeMap::new();for r in &revisions{*counts.entry(r.base.version.as_str()).or_insert(0usize)+=1;}
        let mut replacements=Vec::<(String,Value)>::new();let mut applied=Vec::new();
        for revision in &revisions{
            b.charge(1,c)?;
            if revision.laws.is_empty()||counts.get(revision.base.version.as_str())!=Some(&1){continue}
            let Some(version)=versions.get(&revision.base.version)else{continue};
            if !version.is_object(){continue}
            // An independently authored variant that differs from the original
            // surveyed scene needs its own calibration. Do not overwrite it.
            if !version["physicalScene"].is_null()&&version["physicalScene"]!=revision.base.scene&&version["physicalScene"]!=revision.fitted{continue}
            let new=version["physicalScene"]!=revision.fitted;
            if new{retained(&revision.fitted,b,c)?;replacements.push((revision.base.version.clone(),revision.fitted.clone()));}
            let entry=json!({"baseSourceRoot":revision.base.root,"versionId":revision.base.version,"laws":revision.laws,
                "changedOnlyExactAuthorSceneAndMeasuredParameters":true,"deterministicMaterialization":new,
                "artisticQualityVerified":false,"independentlyAccepted":false});
            retained(&entry,b,c)?;applied.push(entry);
        }
        let receipt=if applied.is_empty(){Value::Null}else{json!({"schema":"asterion.theme-authored-spectral-enactment/1","versions":applied,
            "physicalTruthEstablished":false,"canonicalWrite":false})};
        Ok((replacements,receipt))
    });
    let pending=|error:&str|json!({"schema":"asterion.theme-authored-spectral-enactment/1","state":"resource-pending","reason":error,
        "physicalTruthEstablished":false,"canonicalWrite":false});
    let resource=|error:&str|["E_BUDGET","E_RESOURCE","E_LIMIT"].iter().any(|prefix|error.starts_with(prefix));
    let(replacements,receipt)=match proposal{
        Ok(proposal)=>proposal,
        Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&resource(&error.to_string())=>return Ok(pending(&error.to_string())),
        Err(error)=>return Err(error)
    };
    // Admit the complete replacement tree and receipt before touching the
    // candidate. On real grant exhaustion no partial scene escapes.
    let mut bytes=crate::native_program::value_bytes(&receipt,b.max_bytes,0)?;
    for(_,scene)in &replacements{bytes=bytes.checked_add(crate::native_program::value_bytes(scene,b.max_bytes,0)?).ok_or("E_LIMIT: physical replacement tree")?;}
    if let Err(error)=b.reserve(bytes.checked_add(256).ok_or("E_LIMIT: physical enactment receipt")?){
        if resource(&error.to_string()){return Ok(pending(&error.to_string()))}return Err(error)
    }
    if receipt.is_null(){return Ok(receipt)}
    let enrolled=receipt["versions"].as_array().into_iter().flatten().filter_map(|v|v["versionId"].as_str().map(str::to_owned)).collect::<Vec<_>>();
    let ordinary=match projection(candidate,"theme.construct",&enrolled,false,b,c){
        Ok(Some(ordinary))=>ordinary,
        Ok(None)=>return Ok(json!({"schema":"asterion.theme-authored-spectral-enactment/1","state":"unresolved",
            "reason":"actual-owned-theme-construct-program-not-enrolled","canonicalWrite":false,"physicalTruthEstablished":false})),
        Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&resource(&error.to_string())=>return Ok(pending(&error.to_string())),
        Err(error)=>return Err(error)
    };
    let continuation=match projection(candidate,"theme.construct-task",&enrolled,true,b,c){
        Ok(continuation)=>continuation.filter(|task|task.index!=ordinary.index),
        Err(error)if !c.load(std::sync::atomic::Ordering::Relaxed)&&resource(&error.to_string())=>return Ok(pending(&error.to_string())),
        Err(error)=>return Err(error)
    };
    // Every actual plan mutation is now admitted. Preserve the learned
    // constructor body and its contract, wrapping only version projection.
    let versions=candidate["data"]["theme"]["versions"].as_object_mut().ok_or("E_INTEGRITY: authorized physical version roster changed")?;
    for(id,scene)in replacements{versions.get_mut(&id).ok_or("E_INTEGRITY: authorized physical version disappeared")?["physicalScene"]=scene;}
    let mut actions=Vec::new();
    for patch in std::iter::once(ordinary).chain(continuation){
        candidate["mechanisms"][patch.index]["program"]=patch.program;
        if let Some(root)=patch.root{candidate["exports"][&patch.operation]["closureRoots"].as_array_mut().ok_or("E_INTEGRITY: physical projection roots")?.push(root);}
        actions.push(patch.operation);
    }
    let mut receipt=receipt;receipt["actualProjectionOperations"]=json!(actions);receipt["liveVersionProjectionEnrolled"]=json!(true);
    Ok(receipt)
}

#[cfg(test)]mod tests{
    use super::*;
    fn document(v:Value)->Value{
        let text=serde_json::to_string(&v).unwrap();let root=sha(text.as_bytes());
        json!({"root":root,"sha256":root,"bytes":text.len(),"native":{"observations":[{"selection":{"text":text}}]}})
    }
    fn base()->Value{
        document(json!({"schema":BASE,"versionId":"scene-v1","physicalScene":{"schema":PHYSICAL,
            "scene":{"lengthUnit":"m","spectralUnit":"per-nm","materials":[{"kind":"diffuse","albedo":[0.8,0.8],"emissionRadiance":[0.,0.],"interiorMedium":null}],
                "media":[{"absorptionPerMeter":[0.,0.],"scatteringPerMeter":[0.,0.],"refractiveIndex":[1.33,1.34],"emissionRadiancePerMeter":[0.,0.]}],
                "triangles":[{"vertices":[[0,0,1],[1,0,1],[0,1,1]],"material":0,"object":0}],"pointLights":[],"environmentRadiance":[0.,0.]},
            "camera":{"position":[0,0,0],"target":[0,0,1]},"display":{"encoding":"sRGB","toneMapping":"linear","exposure":1},
            "transport":{"schema":"asterion.transport/1","numericPolicy":"strict-reference-v1","wavelengthsNm":[450,650]}}}))
    }
    fn measurement(base:&Value,model:Model,fit:bool,bad:bool)->Value{
        let (name,path,input,output)=match model{
            Model::Lambert=>{
                let input=if fit{[3.,5.]}else{[8.,2.]};
                let output=[0.25*input[0]/std::f64::consts::PI,0.6*input[1]/std::f64::consts::PI];
                ("lambertian-passive-diffuse-reflectance","/scene/materials/0/albedo",input,output)
            },
            Model::Absorption=>{
                let input=[1.,2.];let distance=if fit{1.}else{2.};
                let output=[input[0]*libm::exp(-0.2*distance),input[1]*libm::exp(-0.7*distance)];
                ("homogeneous-nonemitting-unscattered-transmission","/scene/media/0/absorptionPerMeter",input,output)
            }
        };
        let suffix=if fit{"fit"}else{"heldout"};
        let mut sample=json!({"id":format!("{name}-{suffix}"),"input":input,"output":if bad{[0.01,0.01]}else{output},
            "inputAbsoluteUncertainty":[0.00001,0.00001],"outputAbsoluteUncertainty":[0.0001,0.0001]});
        if model==Model::Absorption{sample["pathLengthMetres"]=json!(if fit{1.}else{2.});sample["pathLengthAbsoluteUncertaintyMetres"]=json!(0.00001);}
        let units=model.units();
        document(json!({"schema":MEASURE,"target":{"baseSourceRoot":base["root"],"versionId":"scene-v1","parameterPath":path,"model":name,
                "wavelengthsNm":[450,650],"maximumCoefficientWidth":0.01},"partition":suffix,"acquisitionId":format!("{name}-{suffix}"),
            "calibrationSha256":"a".repeat(64),"unclipped":true,"inputUnit":units.0,"outputUnit":units.1,"measurements":[sample]}))
    }
    fn candidate()->Value{
        let marker=json!({"nativeRef":"construct"});
        json!({"derivative":"K03","data":{"theme":{"versions":{"scene-v1":{"other":"preserve-me"},"scene-v2":{"other":"independent"}}}},
            "operations":{"theme.construct":marker},"exports":{"theme.construct":{"object":marker,"closureRoots":[{"table":"mechanisms","id":marker}]}},
            "mechanisms":[{"key":"construct","kernel":"native.program","contract":{"inputs":{"version":{}},"outputs":{"solutions":{}}},
                "program":{"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},
                    "body":{"op":"const","value":{"version":"scene-v1","solutions":[{"native":{"geometry":"original"}}]}}}}]})
    }
    #[test]fn separate_original_spectral_laws_recover_actual_coefficients_and_project_live_version()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let source=base();let raw=serde_json::from_str::<Value>(source["native"]["observations"][0]["selection"]["text"].as_str().unwrap())?;
        let rows=json!([source,measurement(&source,Model::Lambert,true,false),measurement(&source,Model::Lambert,false,false),
            measurement(&source,Model::Absorption,true,false),measurement(&source,Model::Absorption,false,false)]);
        let context=json!({"task":{"evidence":rows}});
        let summary=summarize(&context,&mut b,&c)?.unwrap();
        assert_eq!(summary["versions"][0]["conditionallyFittedLaws"].as_array().unwrap().len(),2);
        let mut proposal=candidate();let original_body=proposal["mechanisms"][0]["program"]["body"].clone();
        let receipt=enact(&mut proposal,&context,&mut b,&c)?;
        assert_eq!(receipt["liveVersionProjectionEnrolled"],true);
        assert_eq!(receipt["actualProjectionOperations"],json!(["theme.construct"]));
        let scene=&proposal["data"]["theme"]["versions"]["scene-v1"]["physicalScene"];
        assert_eq!(scene["camera"],raw["physicalScene"]["camera"]);
        assert_eq!(scene["scene"]["triangles"],raw["physicalScene"]["scene"]["triangles"]);
        let albedo=scene["scene"]["materials"][0]["albedo"].as_array().unwrap();
        let absorption=scene["scene"]["media"][0]["absorptionPerMeter"].as_array().unwrap();
        assert!((albedo[0].as_f64().unwrap()-0.25).abs()<0.0001);
        assert!((albedo[1].as_f64().unwrap()-0.6).abs()<0.0001);
        assert!((absorption[0].as_f64().unwrap()-0.2).abs()<0.0001);
        assert!((absorption[1].as_f64().unwrap()-0.7).abs()<0.0001);
        assert!(proposal["data"]["theme"]["versions"]["scene-v2"].get("physicalScene").is_none());
        let program=&proposal["mechanisms"][0]["program"];
        assert_eq!(program["body"]["bindings"][0]["value"],original_body);
        assert!(program.to_string().contains("native.query"));
        assert!(program.to_string().contains("physicalScene"));
        for law in receipt["versions"][0]["laws"].as_array().unwrap(){assert_eq!(law["heldoutUsedForFitting"],false);assert_eq!(law["independentlyAccepted"],false);}
        Ok(())
    }
    #[test]fn altered_holdout_and_divergent_or_unconnected_scene_are_never_promoted()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let source=base();
        let context=json!({"task":{"evidence":[source,measurement(&source,Model::Lambert,true,false),measurement(&source,Model::Lambert,false,true)]}});
        let summary=summarize(&context,&mut b,&c)?.unwrap();
        assert_eq!(summary["versions"][0]["unresolved"][0]["result"]["state"],"heldout-incompatible");
        let mut proposal=candidate();assert_eq!(enact(&mut proposal,&context,&mut b,&c)?,Value::Null);
        let good=json!({"task":{"evidence":[source,measurement(&source,Model::Lambert,true,false),measurement(&source,Model::Lambert,false,false)]}});
        let mut no_constructor=candidate();no_constructor["operations"]=json!({});
        let report=enact(&mut no_constructor,&good,&mut b,&c)?;
        assert_eq!(report["reason"],"actual-owned-theme-construct-program-not-enrolled");
        assert!(no_constructor["data"]["theme"]["versions"]["scene-v1"].get("physicalScene").is_none());
        let mut different=candidate();different["data"]["theme"]["versions"]["scene-v1"]["physicalScene"]=json!({"different":true});
        assert_eq!(enact(&mut different,&good,&mut b,&c)?,Value::Null);
        assert_eq!(different["data"]["theme"]["versions"]["scene-v1"]["physicalScene"],json!({"different":true}));
        Ok(())
    }
}
