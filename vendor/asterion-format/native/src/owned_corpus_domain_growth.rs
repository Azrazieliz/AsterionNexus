//! Ordinary-corpus deep semantic growth for E03/E04/E05. Shared branch
//! selection is derived from actual acquired parameter consumers and exact
//! teaching/production mirrors, not from a parameter count or graph ordinal.
//! The generic native constructor supplies the independently validated
//! production cuts; this module validates the domain-specific relationship.
use crate::{operative::Budget,Result};
use serde_json::{json,Value};
use std::collections::BTreeSet;

const PLAN:&str="asterion.native-component-expansion-plan/1";
const RECORD:&str="asterion.native-component-expansion/1";
#[derive(Clone,Copy)]
struct Family{key:&'static str,roles:&'static[&'static str],parameter:&'static str,norm:bool,causal:bool}
const GEOMETRY:&[Family]=&[
    Family{key:"geometry-reconstruction",roles:&["geometry","reference-reconstruction"],parameter:"parameter/program.blocks.*.ff.down.weight",norm:false,causal:false},
    Family{key:"surface-construction",roles:&["native-conditioning","native-surface","solid-depth-construction"],parameter:"parameter/native_structure.blocks.*.ff.down.weight",norm:false,causal:false},
    Family{key:"view-correspondence",roles:&["reference-correspondence"],parameter:"parameter/reference_observation.blocks.*.ff.down.weight",norm:false,causal:false},
    Family{key:"material-field",roles:&["surface-flow"],parameter:"parameter/surface_texture.blocks.*.ff.down.weight",norm:false,causal:false},
];
const ANIMATION:&[Family]=&[
    Family{key:"spatial-composition",roles:&["temporal-flow","native-conditioning"],parameter:"parameter/blocks.*.ff.down.weight",norm:false,causal:false},
    Family{key:"articulated-action",roles:&["spatial-motion"],parameter:"parameter/spatial_plan.blocks.*.ff.down.weight",norm:false,causal:false},
    Family{key:"scene-construction",roles:&["spatial-construction"],parameter:"parameter/spatial_scene.blocks.*.ff.down.weight",norm:false,causal:false},
    Family{key:"artwork-motion",roles:&["artwork-correspondence"],parameter:"parameter/artwork_plan.blocks.*.ff.down.weight",norm:false,causal:false},
    Family{key:"controlled-edit",roles:&["edit-localization"],parameter:"parameter/edit.blocks.*.ff.down.weight",norm:false,causal:false},
];
const SOUND:&[Family]=&[
    Family{key:"sound-form",roles:&["long-form-sound"],parameter:"parameter/long_form.norm.weight",norm:true,causal:true},
    Family{key:"sound-score",roles:&["sound-structure","audio-flow","audio-continuation","native-conditioning"],parameter:"parameter/structure.norm.weight",norm:true,causal:true},
];
fn catalog(profile:&Value)->Result<&'static[Family]>{match profile.as_str(){Some("E03")=>Ok(GEOMETRY),Some("E04")=>Ok(ANIMATION),Some("E05")=>Ok(SOUND),_=>Err("E_MODEL: ordinary semantic domain growth identity".into())}}
fn matches_parameter(pattern:&str,actual:&str)->bool{
    if let Some((prefix,suffix))=pattern.split_once('*'){
        actual.strip_prefix(prefix).and_then(|v|v.strip_suffix(suffix)).is_some_and(|v|!v.is_empty()&&v.bytes().all(|c|c.is_ascii_digit()))
    }else{pattern==actual}
}
fn dimensions(v:&Value)->Result<[u64;3]>{
    let rows=v.as_array().filter(|v|v.len()==3).ok_or("E_SHAPE: rank-three domain semantic feature")?;
    let mut result=[0;3];for(i,v)in rows.iter().enumerate(){result[i]=v.as_u64().filter(|n|*n>0).ok_or("E_SHAPE: positive semantic feature extent")?;}Ok(result)
}
fn resolve(proposal:&Value,family:Family,b:&mut Budget<'_>)->Result<Option<Value>>{
    let arch=&proposal["architecture"];
    let programs=arch["programs"].as_object().ok_or("E_MODEL: actual domain program catalog")?;
    let mut targets=Vec::new();let mut parameter=None::<String>;let mut channels=0;let mut shape=Value::Null;let mut positions=0u64;
    for &role in family.roles{
        let Some(graph)=programs.get(role)else{return Ok(None)};
        let rows=graph["nodes"].as_array().ok_or("E_MODEL: acquired domain graph nodes")?;
        b.charge(rows.len()as u64,0)?;
        let candidates=rows.iter().enumerate().filter(|(_,r)|r["inputs"][1].as_str().is_some_and(|x|matches_parameter(family.parameter,x))).collect::<Vec<_>>();
        let Some(&(i,anchor))=candidates.last()else{return Ok(None)};
        let key=anchor["inputs"][1].as_str().ok_or("E_MODEL: exact domain learned semantic parameter")?;
        if candidates.iter().filter(|(_,r)|r["inputs"][1]==key).count()!=1||!graph["parameters"].as_object().is_some_and(|m|m.contains_key(key))||
            parameter.as_ref().is_some_and(|other|other!=key){return Ok(None)}
        parameter=Some(key.to_owned());
        let edge=if family.norm{
            if anchor["op"]!="rms_norm"{return Ok(None)};anchor
        }else{
            if anchor["op"]!="linear"{return Ok(None)};
            let Some(next)=rows.get(i+1)else{return Ok(None)};
            if next["op"]!="add"||!next["inputs"].as_array().is_some_and(|a|a.iter().any(|v|v==&anchor["id"])){return Ok(None)};next
        };
        let shape_now=dimensions(&edge["shape"])?;
        let index=if family.norm{i}else{i+1};
        if edge["id"]!=format!("value/{index:08}"){return Ok(None)};
        if channels!=0&&channels!=shape_now[2]{return Ok(None)};channels=shape_now[2];
        let count=shape_now[0].checked_mul(shape_now[1]).ok_or("E_LIMIT: exact domain activation extent")?;
        if count>positions{positions=count;shape=edge["shape"].clone();}
        targets.push(json!({"graph":role,"edge":edge["id"],"shape":edge["shape"]}));
    }
    let Some(parameter)=parameter else{return Ok(None)};
    // Every actual consumer graph must be a mirror. A new or stale serving
    // role is not silently left behind when the foundation changes.
    let mut shared=BTreeSet::new();
    for (name,graph) in programs{b.branch()?;if graph["parameters"].get(&parameter).is_some(){shared.insert(name.as_str());}}
    if shared!=family.roles.iter().copied().collect(){return Ok(None)}
    if let Some(stages)=proposal["acquisition"]["stages"].as_array(){
        if family.roles.iter().any(|role|!stages.iter().any(|r|r["entry"]==*role)){return Ok(None)}
    }
    Ok(Some(json!({"schema":"asterion.corpus-domain-specialist-anchor/1","profile":arch["profile"],"family":family.key,
        "parameter":parameter,"targets":targets,"shape":shape,"positions":positions,"channels":channels,"causal":family.causal})))
}
/// Stable semantic family discovery independent of an ability to fund growth.
pub(crate) fn families(proposal:&Value,b:&mut Budget<'_>)->Result<Vec<String>>{
    let mut found=Vec::new();for family in catalog(&proposal["architecture"]["profile"])?{
        if resolve(proposal,*family,b)?.is_some(){found.push(family.key.to_owned());}
    }Ok(found)
}
pub(crate) fn rotating_family(proposal:&Value,ordinal:u64,b:&mut Budget<'_>)->Result<String>{
    let actual=families(proposal,b)?;if actual.is_empty(){return Err("E_MODEL: no exact acquired domain specialist family".into());}
    Ok(actual[(ordinal%(actual.len()as u64))as usize].clone())
}
pub(crate) fn anchors(proposal:&Value,family:Option<&str>,b:&mut Budget<'_>)->Result<Value>{
    for choice in catalog(&proposal["architecture"]["profile"])?{
        if family.is_some_and(|key|key!=choice.key){continue;}
        if let Some(value)=resolve(proposal,*choice,b)?{return Ok(value)}
    }Err("E_MODEL: exact acquired domain specialty feature unavailable".into())
}
pub(crate) fn plan(proposal:&Value,family:&str,specs:&Value,b:&mut Budget<'_>)->Result<Value>{
    let anchor=anchors(proposal,Some(family),b)?;let targets=anchor["targets"].as_array().ok_or("E_MODEL: actual domain specialty mirrors")?;
    let mut components=Vec::new();let mut ids=BTreeSet::new();
    for row in specs.as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual domain deep specialist dimensions")?{
        b.branch()?;
        let id=row["id"].as_str().filter(|v|!v.is_empty()&&v.len()<=128&&v.bytes().all(|c|c.is_ascii_alphanumeric()||matches!(c,b'.'|b'_'|b'-'))).ok_or("E_MODEL: specialist identity")?;
        if !ids.insert(id)||row["width"].as_u64().is_none_or(|v|v==0)||row["depth"].as_u64().is_none_or(|v|v<2){return Err("E_MODEL: distinct deep specialist dimensions".into())}
        let primary=&targets[0];let mut component=json!({"id":id,"graph":primary["graph"],"edge":primary["edge"],"width":row["width"],"depth":row["depth"],
            "attentionHeads":0,"causal":anchor["causal"],"optionalSpecialist":true,"deepResidual":true});
        crate::owned_contextual_growth::fields(row,row["width"].as_u64().unwrap(),&mut component)?;
        if targets.len()>1{component["mirrors"]=json!(targets.iter().skip(1).map(|t|json!({"graph":t["graph"],"edge":t["edge"]})).collect::<Vec<_>>());}
        components.push(component);
    }Ok(json!({"schema":PLAN,"components":components}))
}
fn equal_except(a:&Value,z:&Value,ignored:&[&str])->bool{
    let(Some(a),Some(z))=(a.as_object(),z.as_object())else{return false};
    a.iter().filter(|(k,_)|!ignored.contains(&k.as_str())).all(|(k,v)|z.get(k)==Some(v))&&z.keys().filter(|k|!ignored.contains(&k.as_str())).all(|k|a.contains_key(k))
}
fn stage_compatible(a:&Value,z:&Value)->bool{
    let(Some(a),Some(z))=(a.as_array(),z.as_array())else{return false};a.len()==z.len()&&a.iter().zip(z).all(|(a,z)|equal_except(a,z,&["weight"]))
}
/// `rebuilt` is the output of the actual generic native constructor,
/// which already independently executes the profile's production extractor.
/// No caller-supplied shape/count declaration can establish a successor.
pub(crate) fn exact_successor(old:&Value,new:&Value,rebuilt:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let(a,z,r)=(&old["architecture"],&new["architecture"],&rebuilt["architecture"]);
    let record=&z["source"]["nativeEvolution"];
    if record["schema"]!=RECORD||record["empiricallyQualified"]!=false||record["behaviorAtInitialization"]!="residual-identity-over-finite-operands"||
        record==&a["source"]["nativeEvolution"]||r["source"]["nativeEvolution"]!=*record{return Err("E_INCOMPATIBLE: independently reconstructed neutral domain expansion".into())}
    let components=record["plan"]["components"].as_array().filter(|v|!v.is_empty()).ok_or("E_MODEL: acquired deep domain components")?;
    let specs=json!(components.iter().map(crate::owned_contextual_growth::spec).collect::<Vec<_>>());
    let mut family=None;
    for key in families(old,b)?{if plan(old,&key,&specs,b)?==record["plan"]{if family.is_some(){return Err("E_MODEL: ambiguous actual semantic family".into())}family=Some(key);}}
    let key=family.ok_or("E_INCOMPATIBLE: unknown semantic family or missing serving mirror")?;
    if !equal_except(r,z,&["source"])||!equal_except(&r["source"],&z["source"],&["namespace","revision","seed","evidence","objective"]){return Err("E_INCOMPATIBLE: changed retained domain semantics".into())}
    if !equal_except(&old["acquisition"],&new["acquisition"],&["steps","seed","checkpoint_every","maximum_sample_bytes","stages"])||
        !stage_compatible(&old["acquisition"]["stages"],&new["acquisition"]["stages"]){return Err("E_INCOMPATIBLE: prior acquisition objectives/optimizer changed".into())}
    let old_params=a["parameters"].as_object().ok_or("E_MODEL: prior domain learned slots")?;
    let new_params=z["parameters"].as_object().ok_or("E_MODEL: expanded domain learned slots")?;
    if old_params.iter().any(|(k,v)|new_params.get(k)!=Some(v)){return Err("E_INCOMPATIBLE: retained learned parameter changed".into())}
    let extra=new_params.keys().filter(|k|!old_params.contains_key(*k)).cloned().collect::<BTreeSet<_>>();
    let declared=record["newParameters"].as_array().ok_or("E_MODEL: exact deep domain roster")?;
    let actual=declared.iter().map(|v|v.as_str().map(str::to_owned).ok_or("E_MODEL: actual new parameter identity")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
    if extra.is_empty()||extra!=actual||actual.len()!=declared.len(){return Err("E_MODEL: exact retained and new parameter partition".into())}
    let anchor=anchors(old,Some(&key),b)?;let c=anchor["channels"].as_u64().ok_or("E_MODEL: real domain channels")?;
    let mut measured=BTreeSet::new();let mut capacity=0u64;
    for component in components{
        let id=component["id"].as_str().ok_or("E_MODEL: actual domain specialist identity")?;
        let w=component["width"].as_u64().ok_or("E_MODEL: actual specialist width")?;let d=component["depth"].as_u64().ok_or("E_MODEL: actual specialist depth")?;
        let prefix=format!("parameter/evolution.{id}.deep.");
        let slot=|name:&str,shape:Value,zero:bool|->Result<String>{let k=format!("{prefix}{name}");let row=new_params.get(&k).ok_or("E_MODEL: actual deep specialist slot")?;
            if !extra.contains(&k)||row["shape"]!=shape||row["trainable"]!=true||row["dtype"]!="f32le"||
                z["source"]["parameterNames"][&k].as_str()!=k.strip_prefix("parameter/")||
                zero&&!(row["initializer"]["kind"]=="constant"&&row["initializer"]["value"].as_f64()==Some(0.)){return Err("E_MODEL: actual learned domain shape or neutral terminal".into())}Ok(k)};
        measured.insert(slot("base.norm",json!([c]),false)?);measured.insert(slot("lift.weight",json!([w,c]),false)?);measured.insert(slot("project.weight",json!([c,w]),true)?);
        let rank=if component.get("attentionRank").is_some(){crate::owned_contextual_growth::rank(component,w)?.unwrap_or(0)}else{0};
        let hidden_rank=crate::owned_contextual_growth::hidden_rank(component,w)?.unwrap_or(0);
        for layer in 0..d-1{
            b.branch()?;measured.insert(slot(&format!("block.{layer}.norm"),json!([w]),false)?);if hidden_rank>0{
                measured.insert(slot(&format!("block.{layer}.factor.down.weight"),json!([hidden_rank,w]),false)?);
                measured.insert(slot(&format!("block.{layer}.factor.up.weight"),json!([w,hidden_rank]),false)?);
            }else{measured.insert(slot(&format!("block.{layer}.weight"),json!([w,w]),false)?);}
            if rank>0{
                for port in ["query","key","value"]{measured.insert(slot(&format!("block.{layer}.attention.{port}.weight"),json!([rank,w]),false)?);}
                measured.insert(slot(&format!("block.{layer}.attention.output.weight"),json!([w,rank]),false)?);
            }
        }
        let base=c.checked_mul(w).and_then(|n|n.checked_mul(2)).and_then(|n|n.checked_add(c)).ok_or("E_LIMIT: domain branch endpoint parameters")?;
        let hidden=crate::owned_contextual_growth::layer_elements(w,rank,hidden_rank)?.checked_mul(d-1).ok_or("E_LIMIT: domain branch hidden parameters")?;
        capacity=capacity.checked_add(base).and_then(|n|n.checked_add(hidden)).ok_or("E_LIMIT: actual new learned domain capacity")?;
    }
    if measured!=extra||record["newLearnedParameters"]!=capacity{return Err("E_MODEL: exact domain capacity differs from native graph slots".into())}
    let roles=anchor["targets"].as_array().ok_or("E_MODEL: actual acquired serving mirrors")?.iter().map(|r|r["graph"].as_str().ok_or("E_MODEL: serving role")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
    for(name,graph)in z["programs"].as_object().ok_or("E_MODEL: actual domain program catalog")?{
        b.branch()?;let reached=graph["parameters"].as_object().ok_or("E_MODEL: actual domain graph parameter catalog")?.keys().filter(|k|extra.contains(*k)).cloned().collect::<BTreeSet<_>>();
        if roles.contains(name.as_str()){
            if reached!=extra{return Err("E_MODEL: missing domain serving mirror parameter".into());}
        }else if !reached.is_empty()||a["programs"][name]!=*graph{return Err("E_MODEL: unrelated acquired domain graph changed".into())}
    }
    Ok(extra)
}

#[cfg(test)]mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn fixture(encoded:&[u8])->Result<Value>{
        let source:Value=serde_json::from_reader(flate2::read::GzDecoder::new(encoded))?;
        let wire=&source["programs"].as_array().unwrap().iter().find(|r|r["operation"]==source["architecture"]).unwrap()["program"];
        let bindings=wire["body"]["bindings"].as_array().unwrap();
        let constant=|name:&str|bindings.iter().find(|r|r["name"]==name).unwrap()["value"]["args"][0]["value"].clone();
        let mut architecture=constant("architecture");architecture["source"]=constant("source");
        // Architecture-only proof: no numerical teacher, grant or initialized
        // weights. Role declarations come from the actual source graph roster.
        let stages=architecture["programs"].as_object().unwrap().keys().map(|name|json!({"entry":name,"corpus":name})).collect::<Vec<_>>();
        Ok(json!({"architecture":architecture,"acquisition":{"stages":stages}}))
    }
    #[test]fn every_ordinary_domain_family_reaches_real_production_cuts()->Result<()>{
        let cancel=AtomicBool::new(false);
        for (profile,bytes,expected)in[("E03",include_bytes!("geometry_training_seed.json.gz").as_slice(),4),
            ("E04",include_bytes!("animation_training_seed.json.gz").as_slice(),5),("E05",include_bytes!("sound_training_seed.json.gz").as_slice(),2)]{
            let original=fixture(bytes)?;assert_eq!(original["architecture"]["profile"],profile);
            let mut b=Budget::new(crate::operative::Limits{work:10_000_000_000,memory_bytes:512<<20,read_bytes:128<<20,output_bytes:128<<20,..Default::default()},&cancel);
            let keys=families(&original,&mut b)?;assert_eq!(keys.len(),expected);
            for (ordinal,key)in keys.iter().enumerate(){
                assert_eq!(rotating_family(&original,ordinal as u64,&mut b)?,*key);
                let selected=plan(&original,key,&json!([{"id":"domain-proof","width":64,"depth":4}]),&mut b)?;
                let next=crate::native_session::construct_architecture(&original,&selected,&mut b)?;
                let rebuilt=crate::native_session::construct_architecture(&original,&selected,&mut b)?;
                let fresh=exact_successor(&original,&next,&rebuilt,&mut b)?;assert_eq!(fresh.len(),9);
                let mut bad=next.clone();bad["architecture"]["source"]["nativeEvolution"]["newLearnedParameters"]=json!(2);
                assert!(exact_successor(&original,&bad,&rebuilt,&mut b).is_err());
                // Subsequent independent family growth must begin from the
                // retained successor, not rebuild the initial architecture.
                if ordinal==0{
                    let subsequent=rotating_family(&next,1,&mut b)?;
                    let later_plan=plan(&next,&subsequent,&json!([{"id":"domain-retained-proof","width":32,"depth":3}]),&mut b)?;
                    let later=crate::native_session::construct_architecture(&next,&later_plan,&mut b)?;
                    let regenerated=crate::native_session::construct_architecture(&next,&later_plan,&mut b)?;
                    let added=exact_successor(&next,&later,&regenerated,&mut b)?;
                    assert_eq!(added.len(),7);assert!(added.is_disjoint(&fresh));
                }
            }
        }Ok(())
    }
}
