//! Exact shared optional deep image-flow growth over an acquired E01/E02.
//! Resource planning and allocation are separate native authority decisions.
//! This module preserves existing coordinate systems, production graph
//! cuts, original objectives, canonical slots and optimizer policy.
use crate::{Result,operative::Budget};
use serde_json::{json,Value};
use std::collections::BTreeSet;

const PLAN:&str="asterion.native-component-expansion-plan/1";
const RECORD:&str="asterion.native-component-expansion/1";

fn roles(arch:&Value)->Result<(&'static str,&'static str)>{
    if arch["source"]["imageProfile"].get("corpusFlowProjection").is_none(){
        return Err("E_MODEL: acquired Artwork corpus growth only".into());
    }
    let flow=match arch["profile"].as_str(){
        Some("E01")=>"image-flow",Some("E02")=>"realistic-image-flow",
        _=>return Err("E_MODEL: E01/E02 deep flow growth identity".into())
    };
    Ok((flow,"native-conditioning"))
}
fn edge(g:&Value,name:&str)->Result<(usize,Value)>{
    let rows=g["nodes"].as_array().ok_or("E_MODEL: actual acquired flow graph")?;
    let i=rows.iter().position(|v|v["id"]==name).ok_or("E_MODEL: actual acquired flow feature")?;
    if name!=format!("value/{i:08}"){return Err("E_MODEL: exact acquired flow edge identity".into());}
    Ok((i,rows[i]["shape"].clone()))
}
fn feature(g:&Value,b:&mut Budget<'_>)->Result<(String,Value)>{
    let rows=g["nodes"].as_array().ok_or("E_MODEL: acquired Artwork flow graph")?;
    b.charge(rows.len()as u64,0)?;
    let norm=rows.iter().enumerate().filter(|(_,r)|r["op"]=="rms_norm"&&r["inputs"][1]=="parameter/output_norm.weight").map(|(i,_)|i).collect::<Vec<_>>();
    let Some(&i)=norm.first().filter(|_|norm.len()==1)else{return Err("E_MODEL: exact acquired final flow normalization".into());};
    let feature=rows[i]["inputs"][0].as_str().ok_or("E_MODEL: acquired Artwork final latent token feature")?.to_owned();
    let (at,shape)=edge(g,&feature)?;
    let dimensions=shape.as_array().filter(|v|v.len()==3&&v[0]==1&&v[1].as_u64().is_some_and(|n|n>0)&&v[2].as_u64().is_some_and(|n|n>0))
        .ok_or("E_SHAPE: shared Artwork latent token width")?;
    let n=dimensions[1].as_u64().unwrap();let width=dimensions[2].as_u64().unwrap();
    let velocity=g["outputs"]["velocity"].as_str().ok_or("E_MODEL: exact acquired Artwork velocity")?;
    let (combined,out_shape)=edge(g,velocity)?;
    let out=if super::coarse_velocity::graph_has_branch(g){super::coarse_velocity::base_output(g,b)?}else{combined};
    let input=rows.iter().position(|r|r["op"]=="conv"&&r["inputs"][1]=="parameter/input.weight").ok_or("E_MODEL: actual Artwork flow input")?;
    // The chosen feature is internal to the flow on both branches. It
    // cannot cross context encoding, the detached codec, or the protected
    // endpoint. Prove the existing actual tail transforms token width to
    // NCHW and evaluates the very same learned output convolution.
    let state=&g["inputs"]["state"]["shape"];
    let h=state[2].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: actual Artwork latent height")?;
    let w=state[3].as_u64().filter(|v|*v>0).ok_or("E_SHAPE: actual Artwork latent width")?;
    if !(input<at&&at<i){return Err("E_MODEL: Artwork specialist crossed its production cut".into());}
    if n!=h.checked_mul(w).ok_or("E_LIMIT: actual Artwork latent extent")?||out!=i+3||out_shape!=*state||
        rows[i]["shape"]!=shape||rows[i+1]["op"]!="transpose"||rows[i+1]["inputs"]!=json!([rows[i]["id"]])||
        rows[i+1]["attrs"]["permutation"]!=json!([0,2,1])||rows[i+1]["shape"]!=json!([1,width,n])||
        rows[i+2]["op"]!="reshape"||rows[i+2]["inputs"]!=json!([rows[i+1]["id"]])||rows[i+2]["shape"]!=json!([1,width,h,w])||
        rows[out]["op"]!="conv"||rows[out]["inputs"][0]!=rows[i+2]["id"]||rows[out]["inputs"][1]!="parameter/output.weight"{
        return Err("E_MODEL: exact acquired Artwork flow output correspondence".into());
    }
    Ok((feature,shape))
}

/// Both actual signed flow stages own the same feature semantics and can
/// receive one shared learned optional branch. Never infer a feature role
/// merely because an arbitrary graph happens to have the same tensor rank.
pub(crate) fn anchors(proposal:&Value,b:&mut Budget<'_>)->Result<Value>{
    let arch=&proposal["architecture"];let (flow,source)=roles(arch)?;
    let(a,shape)=feature(&arch["programs"][flow],b)?;let(z,other)=feature(&arch["programs"][source],b)?;
    if shape!=other{return Err("E_MODEL: same shared Artwork flow/source feature extent required".into());}
    Ok(json!({"schema":"asterion.artwork-shared-deep-flow-anchor/1","flow":{"graph":flow,"edge":a},
        "source":{"graph":source,"edge":z},"shape":shape}))
}

/// Numeric extent choices come from the independent hardware/quality
/// planner. No fallback to a tiny hardcoded architecture or dense weights.
pub(crate) fn plan(proposal:&Value,specialists:&Value,b:&mut Budget<'_>)->Result<Value>{
    let common=anchors(proposal,b)?;
    let rows=specialists.as_array().filter(|v|!v.is_empty()).ok_or("E_MODEL: actual Artwork deep specialist plan")?;
    let mut ids=BTreeSet::new();let mut components=Vec::new();
    for row in rows{
        b.branch()?;
        let id=row["id"].as_str().filter(|v|!v.is_empty()&&v.len()<=128&&v.bytes().all(|c|c.is_ascii_alphanumeric()||matches!(c,b'.'|b'_'|b'-')))
            .ok_or("E_MODEL: actual Artwork specialist identity")?;
        if !ids.insert(id)||row["width"].as_u64().is_none_or(|v|v==0)||row["depth"].as_u64().is_none_or(|v|v<2){
            return Err("E_MODEL: distinct deep Artwork specialist with actual hidden depth".into());
        }
        let mut component=json!({"id":id,"graph":common["flow"]["graph"],"edge":common["flow"]["edge"],
            "width":row["width"],"depth":row["depth"],"attentionHeads":0,"causal":false,
            "optionalSpecialist":true,"deepResidual":true,"mirrors":[common["source"].clone()]});
        crate::owned_contextual_growth::fields(row,row["width"].as_u64().unwrap(),&mut component)?;
        components.push(component);
    }
    Ok(json!({"schema":PLAN,"components":components}))
}
fn equal_except(a:&Value,z:&Value,ignored:&[&str])->bool{
    let(Some(a),Some(z))=(a.as_object(),z.as_object())else{return false};
    a.iter().filter(|(k,_)|!ignored.contains(&k.as_str())).all(|(k,v)|z.get(k)==Some(v))&&
        z.keys().filter(|k|!ignored.contains(&k.as_str())).all(|k|a.contains_key(k))
}
fn profile_compatible(a:&Value,z:&Value)->bool{
    if !equal_except(a,z,&["corpusFlowProjection"]){return false;}
    let(a,z)=(&a["corpusFlowProjection"],&z["corpusFlowProjection"]);
    if !equal_except(a,z,&["stageWeights","selfSupervision"]){return false;}
    let(a,z)=(&a["selfSupervision"],&z["selfSupervision"]);
    if a==z{return true}
    let policies=[("localDetail","observed-texture-residual-priority/1"),("reviewedRegions","exact-owner-reviewed-region-priority/1"),
        ("orientedDetail","exact-observed-grid-dihedral/1")];
    equal_except(a,z,&["localDetail","reviewedRegions","orientedDetail"])&&policies.iter().all(|(key,value)|match a.get(*key){
        Some(before)=>z.get(*key)==Some(before),None=>z.get(*key).is_none_or(|after|after==*value)})&&
        (z.get("reviewedRegions").is_none()&&z.get("orientedDetail").is_none()||z["localDetail"]=="observed-texture-residual-priority/1")
}
fn stage_compatible(before:&Value,after:&Value)->bool{
    let(Some(a),Some(z))=(before.as_array(),after.as_array())else{return false};
    a.len()==z.len()&&a.iter().zip(z).all(|(a,z)|equal_except(a,z,&["weight"]))
}

/// Rebuild must come from the native deterministic expansion compiler, not
/// any request or host-supplied comparison. Compare exact old state and
/// independently reconstructed topology before initialization/retention.
pub(crate) fn exact_successor(old:&Value,new:&Value,rebuilt:&Value,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let(a,z,r)=(&old["architecture"],&new["architecture"],&rebuilt["architecture"]);
    roles(a)?;
    let record=&z["source"]["nativeEvolution"];
    if record["schema"]!=RECORD||record["empiricallyQualified"]!=false||
        record["behaviorAtInitialization"]!="residual-identity-over-finite-operands"||record==&a["source"]["nativeEvolution"]||
        r["source"]["nativeEvolution"]!=*record{
        return Err("E_INCOMPATIBLE: independently reconstructed neutral Artwork deep expansion required".into());
    }
    let components=record["plan"]["components"].as_array().filter(|v|!v.is_empty()).ok_or("E_MODEL: actual deep Artwork growth plan")?;
    let specs=Value::Array(components.iter().map(crate::owned_contextual_growth::spec).collect());
    // Flow mirrors must be exact and selected from the actual old program;
    // reject a generic expansion elsewhere even if otherwise trainable.
    if plan(old,&specs,b)?!=record["plan"]{return Err("E_INCOMPATIBLE: actual deep Artwork shared latent specialist plan".into());}
    if !equal_except(r,z,&["source"])||!equal_except(&r["source"],&z["source"],
        &["namespace","revision","seed","evidence","objective","imageProfile"])||
        !profile_compatible(&a["source"]["imageProfile"],&z["source"]["imageProfile"]){
        return Err("E_INCOMPATIBLE: expanded Artwork changed existing signed computational or source semantics".into());
    }
    if !equal_except(&old["acquisition"],&new["acquisition"],&["steps","seed","checkpoint_every","maximum_sample_bytes","stages"])||
        !stage_compatible(&old["acquisition"]["stages"],&new["acquisition"]["stages"]){
        return Err("E_INCOMPATIBLE: Artwork deep growth must preserve original acquisition objectives and optimizer".into());
    }
    let old_params=a["parameters"].as_object().ok_or("E_MODEL: original Artwork learned slots")?;
    let new_params=z["parameters"].as_object().ok_or("E_MODEL: expanded Artwork learned slots")?;
    if old_params.iter().any(|(k,v)|new_params.get(k)!=Some(v)){return Err("E_INCOMPATIBLE: prior Artwork parameter identity or initializer changed".into());}
    let extra=new_params.keys().filter(|k|!old_params.contains_key(*k)).cloned().collect::<BTreeSet<_>>();
    let declared=record["newParameters"].as_array().ok_or("E_MODEL: exact new deep specialist roster")?;
    let actual=declared.iter().map(|v|v.as_str().map(str::to_owned).ok_or("E_MODEL: deep specialist parameter identity")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
    if extra.is_empty()||extra!=actual||actual.len()!=declared.len(){return Err("E_MODEL: actual retained and expanded Artwork parameter partition".into());}
    for key in &extra{b.branch()?;if !key.starts_with("parameter/evolution.")||z["source"]["parameterNames"][key].as_str()!=key.strip_prefix("parameter/"){
        return Err("E_MODEL: actual new Artwork specialist parameter identity".into());
    }}
    // Actual hidden matrix capacity and exact zero terminal are not inferred
    // from a desired parameter label. Count the independently declared real
    // slots in every requested branch, including depth-wide transforms.
    let common=anchors(old,b)?;let c=common["shape"][2].as_u64().ok_or("E_MODEL: actual Artwork feature width")?;
    let mut total=0u64;let mut measured=BTreeSet::new();
    for component in components{
        let id=component["id"].as_str().ok_or("E_MODEL: deep Artwork specialist id")?;
        let w=component["width"].as_u64().ok_or("E_MODEL: deep Artwork width")?;
        let d=component["depth"].as_u64().ok_or("E_MODEL: deep Artwork depth")?;
        let prefix=format!("parameter/evolution.{id}.deep.");
        let declared=|name:&str,shape:Value,zero:bool|->Result<String>{
            let key=format!("{prefix}{name}");let row=new_params.get(&key).ok_or("E_MODEL: actual deep Artwork learned slot")?;
            if !extra.contains(&key)||row["shape"]!=shape||row["trainable"]!=true||row["dtype"]!="f32le"||
                zero&&!(row["initializer"]["kind"]=="constant"&&row["initializer"]["value"].as_f64()==Some(0.)){
                return Err("E_MODEL: actual deep Artwork learned extent or neutral terminal".into());
            }Ok(key)
        };
        measured.insert(declared("base.norm",json!([c]),false)?);
        measured.insert(declared("lift.weight",json!([w,c]),false)?);
        measured.insert(declared("project.weight",json!([c,w]),true)?);
        let rank=if component.get("attentionRank").is_some(){crate::owned_contextual_growth::rank(component,w)?.unwrap_or(0)}else{0};
        let hidden_rank=crate::owned_contextual_growth::hidden_rank(component,w)?.unwrap_or(0);
        for layer in 0..d-1{
            b.branch()?;measured.insert(declared(&format!("block.{layer}.norm"),json!([w]),false)?);
            if hidden_rank>0{
                measured.insert(declared(&format!("block.{layer}.factor.down.weight"),json!([hidden_rank,w]),false)?);
                measured.insert(declared(&format!("block.{layer}.factor.up.weight"),json!([w,hidden_rank]),false)?);
            }else{measured.insert(declared(&format!("block.{layer}.weight"),json!([w,w]),false)?);}
            if rank>0{
                for port in ["query","key","value"]{measured.insert(declared(&format!("block.{layer}.attention.{port}.weight"),json!([rank,w]),false)?);}
                measured.insert(declared(&format!("block.{layer}.attention.output.weight"),json!([w,rank]),false)?);
            }
        }
        let ends=c.checked_mul(w).and_then(|v|v.checked_mul(2)).and_then(|v|v.checked_add(c)).ok_or("E_LIMIT: Artwork deep feature projections")?;
        let hidden=crate::owned_contextual_growth::layer_elements(w,rank,hidden_rank)?.checked_mul(d-1).ok_or("E_LIMIT: Artwork actual hidden matrix capacity")?;
        total=total.checked_add(ends).and_then(|v|v.checked_add(hidden)).ok_or("E_LIMIT: actual deep Artwork learned capacity")?;
    }
    if measured!=extra||record["newLearnedParameters"]!=total{return Err("E_MODEL: actual deep Artwork branch capacity differs from signed numerical declaration".into());}
    let (flow,source)=roles(z)?;
    // No new branch may be orphaned, attached to only one production route,
    // or accidentally change the original codec/analytic/detail operators.
    let catalog=z["programs"].as_object().ok_or("E_MODEL: expanded Artwork programs")?;
    for (name,graph) in catalog{
        let reached=graph["parameters"].as_object().ok_or("E_MODEL: actual Artwork graph parameters")?;
        let actual=reached.keys().filter(|k|extra.contains(*k)).cloned().collect::<BTreeSet<_>>();
        if name==flow||name==source{if actual!=extra{return Err("E_MODEL: shared Artwork deep specialist parameters are not in both actual flow stages".into());}}
        else if !actual.is_empty()||a["programs"][name]!=*graph{return Err("E_MODEL: deep flow growth altered an unrelated Artwork graph".into());}
    }
    // Same exact production extractor used for publication, not just a
    // matching training-port shape or a declared capacity count.
    crate::native_session::verify_artwork_corpus_heads(z,b)?;
    Ok(extra)
}

/// Independently count the actual dense base source graph before minting a
/// fresh wider source. Selection is a conservative host resource estimate,
/// not allocated numeric state or a performance/quality qualification.
pub(crate) fn validate_fresh_seed(definition:&Value,tier:&str,store_grant:u64,memory_grant:u64,work_grant:u64,b:&mut Budget<'_>)->Result<()>{
        let capacity=&definition["capacity"];
        let base=&definition["programs"][0]["program"]["body"]["bindings"][2]["value"]["args"][0]["value"];
        let actual_limits=super::packed_growth::exact_resource_limits(base,&json!({"maximum_nodes":1,"maximum_parameters":1,"maximum_tensor_elements":1,"maximum_total_elements":1}),b)?;
        if base["limits"]!=actual_limits||definition["imageProfile"]["architectureLimits"]!=actual_limits{
            return Err("E_INTEGRITY: fresh image source must declare its exact actual topology extent".into());
        }
        let declarations=base["parameters"].as_object().ok_or("E_MODEL: actual fresh image source declarations")?;
        let mut parameters=0u64;
        for row in declarations.values(){
            b.branch()?;
            let n=row["shape"].as_array().ok_or("E_MODEL: actual fresh image parameter shape")?.iter().try_fold(1u64,|sum,axis|->Result<u64>{
                sum.checked_mul(axis.as_u64().filter(|v|*v>0).ok_or("E_MODEL: actual fresh image parameter axis")?).ok_or_else(||"E_LIMIT: actual fresh image parameters".into())
            })?;
            parameters=parameters.checked_add(n).ok_or("E_LIMIT: actual fresh image parameters")?;
        }
        let profile_source=&definition["programs"][0]["program"]["body"]["bindings"][1]["value"]["args"][0]["value"];
        let widths=profile_source["ownedArchitecture"]["codec_widths"].as_array().ok_or("E_MODEL: actual fresh image codec depth")?.len();
        let stride=1u64.checked_shl(widths.try_into()?).ok_or("E_LIMIT: actual fresh image codec stride")?;
        let positions=definition["imageProfile"]["extent"].as_array().filter(|v|v.len()==2).ok_or("E_MODEL: actual fresh image extent")?.iter().try_fold(1u64,|sum,axis|->Result<u64>{
            sum.checked_mul(axis.as_u64().filter(|v|*v>0).ok_or("E_MODEL: actual fresh image extent axis")?.div_ceil(stride)).ok_or_else(||"E_LIMIT: actual fresh image latent extent".into())
        })?;
        let store=parameters.checked_mul(40).ok_or("E_LIMIT: actual fresh image retained model storage")?;
        let workspace=base["limits"]["maximum_tensor_elements"].as_u64().ok_or("E_MODEL: actual fresh image tensor extent")?.checked_mul(32).ok_or("E_LIMIT: actual fresh image workspace")?;
        let work=parameters.checked_mul(positions).and_then(|v|v.checked_mul(8)).ok_or("E_LIMIT: actual fresh image work estimate")?;
        let expected=json!({"schema":"asterion.image-source-capacity/1","tier":tier,"actualDeclaredParameters":parameters,
            "minimumTrialStoreBytes":store,"workspaceEstimateBytes":workspace,"workEstimate":work,
            "actualNativeLatentPositions":positions,"qualityVerified":false,"numericalAllocation":false});
        if capacity!=&expected{return Err("E_INTEGRITY: actual fresh image source capacity estimate".into());}
        if store_grant<store||memory_grant<workspace||work_grant<work{
            return Err("E_RESOURCE_EXHAUSTED: selected fresh image source requires actual model store, workspace and work grant".into());
        }
    Ok(())
}

#[cfg(test)]
pub(crate) fn seed_fixture(profile:&str)->Result<Value>{seed_fixture_tier(profile,"historic")}
#[cfg(test)]
fn seed_fixture_tier(profile:&str,tier:&str)->Result<Value>{
    // Test the actual source-only embedded architecture, not a toy custom
    // graph. Source/evidence/signature fields are unnecessary for this
    // pure topology qualification; no returned fixture can acquire data.
    let encoded:&[u8]=match tier{
        "historic"=>include_bytes!("image_training_seeds.json.gz"),
        "wide"=>include_bytes!("image_training_wide_seeds.json.gz"),
        "deep"=>include_bytes!("image_training_deep_seeds.json.gz"),
        "frontier"=>include_bytes!("image_training_frontier_seeds.json.gz"),
        "studio"=>include_bytes!("image_training_studio_seeds.json.gz"),
        _=>return Err("E_MODEL: image seed fixture tier".into())
    };
    let all:Value=serde_json::from_reader(flate2::read::GzDecoder::new(encoded))?;
    let bank=&all[profile];let program=&bank["programs"][0]["program"];
    let mut architecture=program["body"]["bindings"][2]["value"]["args"][0]["value"].clone();
    let mut source=program["body"]["bindings"][1]["value"]["args"][0]["value"].clone();
    source["imageProfile"]=bank["imageProfile"].clone();architecture["source"]=source;
    let stages=program["body"]["body"]["fields"]["architectureProposal"]["fields"]["acquisition"]["args"][0]["fields"]["stages"]["value"]["value"].clone();
    if architecture["profile"]!=profile||stages.as_array().is_none_or(|v|v.is_empty()){
        return Err("E_MODEL: source-only Artwork fixture changed".into())
    }
    Ok(json!({"architecture":architecture,"acquisition":{"steps":20,"seed":1,"device":"native",
        "learning_rate":0.001,"weight_decay":0.01,"gradient_clip":1.0,"stages":stages}}))
}
#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn actual_fresh_high_base_source_is_direct_and_resource_bound()->Result<()>{
        let stop=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:400_000_000,memory_bytes:512<<20,branches:2_000_000,..Default::default()},&stop);
        for(tier,encoded)in[("wide",include_bytes!("image_training_wide_seeds.json.gz").as_slice()),
            ("deep",include_bytes!("image_training_deep_seeds.json.gz").as_slice()),
            ("frontier",include_bytes!("image_training_frontier_seeds.json.gz").as_slice()),
            ("studio",include_bytes!("image_training_studio_seeds.json.gz").as_slice())]{
            let all:Value=serde_json::from_reader(flate2::read::GzDecoder::new(encoded))?;
            for profile in ["E01","E02"]{
                let definition=&all[profile];let capacity=&definition["capacity"];
                let store=capacity["minimumTrialStoreBytes"].as_u64().unwrap();let memory=capacity["workspaceEstimateBytes"].as_u64().unwrap();
                let work=capacity["workEstimate"].as_u64().unwrap();let count=capacity["actualDeclaredParameters"].as_u64().unwrap();
                assert!(count>match tier{"wide"=>600_000_000,"deep"=>1_500_000_000,"frontier"=>4_000_000_000,"studio"=>8_000_000_000,_=>unreachable!()});
                validate_fresh_seed(definition,tier,store,memory,work,&mut b)?;
                assert!(validate_fresh_seed(definition,tier,store-1,memory,work,&mut b).is_err());
                let proposal=seed_fixture_tier(profile,tier)?;let arch=&proposal["architecture"];
                assert!(arch["parameters"].as_object().unwrap().values().all(|row|matches!(row["initializer"]["kind"].as_str(),Some("normal"|"constant"))));
                assert_eq!(arch["source"]["imageProfile"]["extent"],json!([512,512]));
                let common=anchors(&proposal,&mut b)?;assert_eq!(common["shape"][1],1024);
                crate::native_session::verify_artwork_corpus_heads(arch,&mut b)?;
            }
        }
        Ok(())
    }
    #[test]
    fn actual_shared_final_feature_preserves_both_exact_flow_boundaries()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:100_000_000,..Default::default()},&cancel);
        for profile in ["E01","E02"]{
            let original=seed_fixture(profile)?;
            let common=anchors(&original,&mut b)?;
            assert_eq!(common["shape"],json!([1,1024,384]));
            let requested=json!([{"id":"local-specialty","width":4096,"depth":13},{"id":"global-specialty","width":8192,"depth":16}]);
            let selected=plan(&original,&requested,&mut b)?;
            let components=selected["components"].as_array().unwrap();
            assert!(components.iter().all(|v|v["deepResidual"]==true&&v["optionalSpecialist"]==true&&
                v["mirrors"]==json!([common["source"]])&&v["edge"]==common["flow"]["edge"]));
            let mut altered=original.clone();
            let role=common["source"]["graph"].as_str().unwrap();
            let g=&mut altered["architecture"]["programs"][role];
            let norm=g["nodes"].as_array_mut().unwrap().iter_mut().find(|r|r["inputs"][1]=="parameter/output_norm.weight").unwrap();
            norm["inputs"][0]=json!("state");
            assert!(anchors(&altered,&mut b).is_err());
        }
        Ok(())
    }
}
