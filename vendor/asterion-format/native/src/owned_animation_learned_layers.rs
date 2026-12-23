//! Retain actual learned layer probes at signed pixels across a native window
//! join. Temporal agreement is candidate consistency, not truth about hidden
//! source material. The measurable final composite has a separate gate.
use super::{count,finite,product,Budget,Result,Value};
use serde_json::json;
use sha2::{Digest,Sha256};
use std::collections::{BTreeMap,BTreeSet};

struct Policy{regions:usize,pixels:usize,rms:f64,max:f64,anchored:bool,temporal_rest:bool}
impl Policy{
    fn read(value:&Value,width:usize,height:usize,b:&mut Budget<'_>)->Result<Self>{
        let (anchored,temporal_rest)=match value["schema"].as_str(){
            Some("asterion.native-planar-learned-layer-policy/1")=>(false,false),
            Some("asterion.native-planar-learned-layer-policy/2") if value["materialCoordinateDomain"]=="original-rest-canvas"
                &&value["retainedAppearance"]=="first-reference-conditioned-phase"=>(true,false),
            Some("asterion.native-planar-learned-layer-policy/3") if value["materialCoordinateDomain"]=="original-rest-canvas"
                &&value["retainedAppearance"]=="signed-temporal-per-region-flow"=>(false,true),
            _=>return Err("E_BINDING: exact learned layer overlap enrollment and coordinate domain".into()),
        };
        let regions=count(&value["maximumRegions"])?;
        let rows=value["overlapProbePixels"].as_array().filter(|v|!v.is_empty()&&v.len()<=1024)
            .ok_or("E_LIMIT: bounded native learned layer overlap probe population")?;
        let mut previous=None;
        for row in rows{
            b.charge(32,0)?;
            let xy=row.as_array().filter(|v|v.len()==2).ok_or("E_BINDING: exact layer overlap raster coordinate")?;
            let x=count(&xy[0])?;let y=count(&xy[1])?;
            if x>=width||y>=height||previous.is_some_and(|p|p>=(y,x)){
                return Err("E_BINDING: unique ordered material probe pixels on actual authored canvas".into());
            }
            previous=Some((y,x));
        }
        let rms=finite(&value["maximumLayerOverlapRms"])?;let max=finite(&value["maximumLayerOverlapAbsolute"])?;
        if !(1..=64).contains(&regions)||!(0. ..=2.).contains(&rms)||!(0. ..=2.).contains(&max){
            return Err("E_SCOPE: independently calibrated signed-unit layer overlap bounds".into());
        }
        Ok(Self{regions,pixels:rows.len(),rms,max,anchored,temporal_rest})
    }
}
fn digest(value:&Value)->Result<&str>{
    value.as_str().filter(|s|s.len()==64&&s.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f')))
        .ok_or_else(||"E_BINDING: exact learned region conditioning identity".into())
}
fn signed_unit(value:&Value)->Result<f64>{
    let value=finite(value)?;
    if !(-1.000001..=1.000001).contains(&value){return Err("E_BINDING: actual learned signed-unit layer probe".into());}
    Ok(value)
}
pub(super) fn workspace(policy:&Value,packet:&Value,previous:&Value,shape:[usize;5],growing:bool,b:&mut Budget<'_>)->Result<u64>{
    if packet.is_null(){
        if !previous.is_null(){return Err("E_BINDING: learned layer probes cannot disappear after a durable commit".into());}
        return Ok(0);
    }
    let [channels,_,overlap,width,height]=shape;
    let policy=Policy::read(policy,width,height,b)?;
    let rows=packet["regions"].as_array().filter(|rows|(growing&&policy.anchored||!rows.is_empty())&&rows.len()<=policy.regions)
        .ok_or("E_BINDING: expected actual bounded learned layer probe roster")?;
    let tail_bytes=product(&[channels,if policy.anchored{1}else{overlap},policy.pixels,rows.len(),64])?;
    Ok(u64::try_from(tail_bytes.checked_add(product(&[rows.len(),4096])?)
        .and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: retained layer overlap samples and rosters")?)?)
}
#[cfg(test)]
fn observe(policy:&Value,packet:&Value,previous:&Value,shape:[usize;5],state:[usize;4],b:&mut Budget<'_>)->Result<(Value,Value)>{
    observe_scoped(policy,packet,previous,shape,state,false,&Value::Null,b)
}
pub(super) fn observe_scoped(policy:&Value,packet:&Value,previous:&Value,shape:[usize;5],
    state:[usize;4],growing:bool,parent_roster:&Value,b:&mut Budget<'_>)->Result<(Value,Value)>{
    if packet.is_null(){
        if !previous.is_null(){return Err("E_BINDING: exact prior layer overlap roster missing".into());}
        return Ok((Value::Null,Value::Null));
    }
    let [channels,frames,overlap,width,height]=shape;
    let [offset,skip,append,total]=state;
    let next=offset.checked_add(append).ok_or("E_LIMIT: actual learned layer continuation clock")?;
    let end=skip.checked_add(append).ok_or("E_LIMIT: actual learned layer window extent")?;
    let origin=offset.checked_sub(skip).ok_or("E_BINDING: no unsigned learned-layer preroll")?;
    let limits=Policy::read(policy,width,height,b)?;
    if growing&&!limits.anchored||!parent_roster.is_null()&&!growing{
        return Err("E_BINDING: an expanding learned roster needs a signed immutable rest-material anchor".into());
    }
    let packet_schema=if limits.temporal_rest{"asterion.native-planar-learned-layer-probes/3"}
        else if limits.anchored{"asterion.native-planar-learned-layer-probes/2"}else{"asterion.native-planar-learned-layer-probes/1"};
    let tail_schema=if limits.temporal_rest{"asterion.native-planar-learned-layer-probe-tail/3"}
        else if limits.anchored{"asterion.native-planar-learned-layer-probe-tail/2"}else{"asterion.native-planar-learned-layer-probe-tail/1"};
    if next>total||end>frames||overlap==0||overlap>=frames||offset!=0&&skip!=overlap||
        offset==0&&skip!=0||packet["schema"]!=packet_schema||
        (limits.anchored||limits.temporal_rest)&&packet["materialCoordinateDomain"]!="original-rest-canvas"||
        limits.anchored&&packet["anchorFrame"]!=0||limits.temporal_rest&&!packet["anchorFrame"].is_null()||
        count(&packet["firstFrame"])?!=origin{
        return Err("E_BINDING: exact learned layer sample clock".into());
    }
    let rows=packet["regions"].as_array().filter(|v|(growing||!v.is_empty())&&v.len()<=limits.regions)
        .ok_or("E_BINDING: complete actual learned layer roster")?;
    let shared=if offset==0{
        if !previous.is_null(){return Err("E_BINDING: no invented initial inferred layer tail".into());}
        None
    }else{
        if previous["schema"]!=tail_schema||limits.anchored&&previous["anchorFrame"]!=0||
            limits.temporal_rest&&previous["materialCoordinateDomain"]!="original-rest-canvas"||
            count(&previous["firstFrame"])?!=origin||count(&previous["committedAt"])?!=offset{
            return Err("E_BINDING: reopen exact authenticated learned layer probe frontier".into());
        }
        Some(previous["regions"].as_array().filter(|v|if growing{v.len()<=rows.len()}else{v.len()==rows.len()})
            .ok_or("E_BINDING: committed learned material roster cannot shrink or disappear")?)
    };
    let live_frames=if limits.anchored{1}else{frames};
    let tail_frames=if limits.anchored{1}else{overlap};
    let span=product(&[channels,live_frames,limits.pixels])?;
    let tail_span=product(&[channels,tail_frames,limits.pixels])?;
    let mut ids=BTreeSet::new();let mut conditions=BTreeSet::new();let mut next_rows=Vec::new();
    let mut comparisons=Vec::new();
    let mut digest_state=Sha256::new();
    digest_state.update(if limits.temporal_rest{b"ASTERION/E04/learned-temporal-rest-material/v1\0" as &[u8]}
        else if limits.anchored{b"ASTERION/E04/learned-rest-material-anchor/v1\0" as &[u8]}
        else{b"ASTERION/E04/learned-layer-committed-probes/v1\0"});
    for length in [channels,limits.pixels,rows.len(),offset,append]{
        digest_state.update(u64::try_from(length)?.to_le_bytes());
    }
    for (i,row) in rows.iter().enumerate(){
        b.charge(96,0)?;
        let id=row["region"].as_str().filter(|r|!r.is_empty()&&r.len()<=256).ok_or("E_BINDING: exact learned layer region")?;
        let depth=count(&row["layer"])?;
        let condition=digest(&row["conditionDigest"])?;
        if !ids.insert(id)||!conditions.insert(condition){
            return Err("E_BINDING: unique learned region and independent conditional invocation".into());
        }
        let live=row["samples"].as_array().filter(|v|v.len()==span).ok_or("E_BINDING: actual scoped complete layer probe tensor")?;
        let old=shared.and_then(|rows|rows.get(i)).map(|prior|->Result<&[Value]>{
            if prior["region"]!=id||count(&prior["layer"])?!=depth||digest(&prior["conditionDigest"])?!=condition{
                return Err("E_BINDING: retained original learned material ordering or conditioning changed".into());
            }
            Ok(prior["samples"].as_array().filter(|v|v.len()==tail_span)
                .ok_or("E_BINDING: complete retained material probe tensor")?.as_slice())
        }).transpose()?;
        digest_state.update(u64::try_from(id.len())?.to_le_bytes());
        digest_state.update(id.as_bytes());
        digest_state.update(u64::try_from(depth)?.to_le_bytes());
        digest_state.update(condition.as_bytes());
        let selected=if limits.anchored{0..1}else{skip..end};
        for ch in 0..channels{for local in selected.clone(){
            b.charge(u64::try_from(limits.pixels)?.checked_mul(16).ok_or("E_LIMIT: committed layer probe digest work")?,0)?;
            let index=(ch*live_frames+local)*limits.pixels;
            for value in &live[index..index+limits.pixels]{
                digest_state.update(signed_unit(value)?.to_bits().to_le_bytes());
            }
        }}
        let mut squares=0.;let mut absolute=0f64;
        let compared=if limits.anchored{usize::from(old.is_some())}else{skip};
        for ch in 0..channels{for sample in 0..compared*limits.pixels{
            if sample%256==0{b.charge(u64::try_from((compared*limits.pixels-sample).min(256))?*16,0)?;}
            let stored=old.ok_or("E_BINDING: actual layer overlap missing")?;
            let delta=(signed_unit(&live[ch*live_frames*limits.pixels+sample])?-
                signed_unit(&stored[ch*tail_frames*limits.pixels+sample])?).abs();
            squares+=delta*delta;absolute=absolute.max(delta);
        }}
        if old.is_some(){
            let rms=(squares/(tail_span as f64)).sqrt();
            if !rms.is_finite()||rms>limits.rms||absolute>limits.max||limits.anchored&&absolute!=0.{
                return Err("E_UNACCEPTED: actual hidden-layer overlap exceeds independently enrolled bounds".into());
            }
            comparisons.push(json!({"region":id,"layer":depth,"sharedSamples":tail_span,"rms":rms,"maximum":absolute}));
        }
        if next<total{
            let selected=if limits.anchored{0..1}else{
                let first=end.checked_sub(overlap).ok_or("E_BINDING: complete actual material overlap after yield")?;
                first..end
            };
            let mut retained=Vec::new();retained.try_reserve_exact(tail_span)?;
            for ch in 0..channels{for local in selected.clone(){
                b.charge(u64::try_from(limits.pixels)?.checked_mul(16).ok_or("E_LIMIT: retained layer material probes")?,0)?;
                for px in 0..limits.pixels{
                    let value=if !limits.anchored&&local<skip{&old.ok_or("E_BINDING: previously committed learned overlap is missing")?[(ch*tail_frames+local)*limits.pixels+px]}
                        else{&live[(ch*live_frames+local)*limits.pixels+px]};
                    signed_unit(value)?;
                    retained.push(value.clone());
                }
            }}
            next_rows.push(json!({"region":id,"layer":depth,"conditionDigest":condition,"samples":retained}));
        }
    }
    let frontier=if next==total{Value::Null}else{
        let mut value=json!({"schema":tail_schema,"firstFrame":next.checked_sub(overlap)
            .ok_or("E_LIMIT: actual retained layer frame")?,"committedAt":next,"regions":next_rows});
        if limits.anchored{value["anchorFrame"]=json!(0);}
        if limits.temporal_rest{value["materialCoordinateDomain"]=json!("original-rest-canvas");}
        value
    };
    // A selective correction may expose additional unknown paint. Verify
    // the parent's *ordered*, authenticated set independently rather than
    // comparing the new expanded set's hash to a different scope.
    let parent_digest=if parent_roster.is_null(){None}else{
        let roster=parent_roster.as_array().filter(|v|v.len()<=rows.len())
            .ok_or("E_BINDING: complete ordered historical native layer scope")?;
        let mut current=BTreeMap::new();
        for row in rows{
            b.charge(96,0)?;
            current.insert(row["region"].as_str().ok_or("E_BINDING: current learned region")?,row);
        }
        let mut hash=Sha256::new();
        hash.update(b"ASTERION/E04/learned-rest-material-anchor/v1\0");
        for value in [channels,limits.pixels,roster.len(),offset,append]{hash.update(u64::try_from(value)?.to_le_bytes());}
        let mut names=BTreeSet::new();
        for entry in roster{
            b.charge(96,0)?;
            let id=entry["region"].as_str().filter(|s|!s.is_empty()&&s.len()<=256).ok_or("E_BINDING: historical learned region")?;
            let row=current.get(id).ok_or("E_BINDING: historical learned material cannot be dropped during correction")?;
            let depth=count(&entry["layer"])?;
            if !names.insert(id)||count(&row["layer"])?!=depth{return Err("E_BINDING: distinct exact historical material layer".into());}
            hash.update(u64::try_from(id.len())?.to_le_bytes());
            hash.update(id.as_bytes());
            hash.update(u64::try_from(depth)?.to_le_bytes());
            hash.update(digest(&row["conditionDigest"])?.as_bytes());
            let samples=row["samples"].as_array().ok_or("E_BINDING: actual historical material probe tensor")?;
            b.charge(u64::try_from(samples.len())?.checked_mul(16).ok_or("E_LIMIT: historical material probe work")?,0)?;
            for item in samples{hash.update(signed_unit(item)?.to_bits().to_le_bytes());}
        }
        Some(format!("{:x}",hash.finalize()))
    };
    Ok((frontier,json!({"schema":"asterion.native-planar-learned-layer-overlap-observation/1",
        "probePixels":limits.pixels,"verifiedRegions":rows.len(),"checks":comparisons,
        "firstComparedFrame":origin,"comparedFrames":skip,
        "committedProbeSha256":format!("{:x}",digest_state.finalize()),
        "restMaterialAnchorReused":limits.anchored,"anchorProbeExactlyCompared":limits.anchored&&shared.is_some_and(|p|!p.is_empty()),
        "appendedDemandRegions":if growing{rows.len()-shared.map_or(0,Vec::len)}else{0},
        "reopenedParentProbeSha256":parent_digest,"temporalRestMaterial":limits.temporal_rest,
        "scope":if limits.temporal_rest{"calibrated shared-clock rest-chart probe overlap; independent visible paint checked separately"}
            else if limits.anchored{"same reference-conditioned task-local texture at exact rest material probe addresses; not observed source paint"}
            else{"calibrated shared-clock candidate consistency at measured probe addresses; not source appearance evidence"}})))
}

#[cfg(test)]
mod future_learned_layer_overlap_fixtures{
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn same_rest_anchor_reopens_with_one_texture_probe_and_detects_tiny_drift()->Result<()>{
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let policy=json!({"schema":"asterion.native-planar-learned-layer-policy/2","maximumRegions":1,
            "materialCoordinateDomain":"original-rest-canvas","retainedAppearance":"first-reference-conditioned-phase",
            "overlapProbePixels":[[0,0]],"maximumLayerOverlapRms":0.1,"maximumLayerOverlapAbsolute":0.1});
        let first=json!({"schema":"asterion.native-planar-learned-layer-probes/2","firstFrame":0,"anchorFrame":0,
            "materialCoordinateDomain":"original-rest-canvas","regions":[{"region":"near","layer":2,
                "conditionDigest":"c".repeat(64),"samples":[0.25,-0.5,0.75]}]});
        let shape=[3,3,2,1,1];
        let (prior,_)=observe(&policy,&first,&Value::Null,shape,[0,0,3,4],&mut b)?;
        assert_eq!(prior["regions"][0]["samples"].as_array().unwrap().len(),3);
        let mut later=first.clone();later["firstFrame"]=json!(1);
        let (_,verified)=observe(&policy,&later,&prior,shape,[3,2,1,4],&mut b)?;
        assert_eq!(verified["anchorProbeExactlyCompared"],true);
        later["regions"][0]["samples"][0]=json!(f64::from_bits(0.25_f64.to_bits()+1));
        assert!(observe(&policy,&later,&prior,shape,[3,2,1,4],&mut b).is_err());
        Ok(())
    }

    #[test]
    fn bounded_windows_admit_late_material_without_discarding_an_earlier_anchor_or_parent_digest()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&cancel);
        let policy=json!({"schema":"asterion.native-planar-learned-layer-policy/2","maximumRegions":2,
            "materialCoordinateDomain":"original-rest-canvas","retainedAppearance":"first-reference-conditioned-phase",
            "overlapProbePixels":[[0,0]],"maximumLayerOverlapRms":0.1,"maximumLayerOverlapAbsolute":0.1});
        let packet=|first,regions:Value|json!({"schema":"asterion.native-planar-learned-layer-probes/2","firstFrame":first,
            "anchorFrame":0,"windowDemandRoster":true,"materialCoordinateDomain":"original-rest-canvas","regions":regions});
        let part=|region:&str,layer,letter:&str,value|json!({"region":region,"layer":layer,
            "conditionDigest":letter.repeat(64),"samples":[value,0.1,0.2]});
        let first=part("earlier material",1,"a",0.125);
        let next=part("later reveal",2,"b",0.25);
        let shape=[3,3,2,1,1];
        let (empty,_)=observe_scoped(&policy,&packet(0,json!([])),&Value::Null,shape,[0,0,3,5],true,&Value::Null,&mut b)?;
        assert_eq!(empty["regions"],json!([]));
        let (prior,early)=observe_scoped(&policy,&packet(1,json!([first])),&empty,shape,[3,2,1,5],true,&Value::Null,&mut b)?;
        assert_eq!(prior["regions"].as_array().map(Vec::len),Some(1));
        assert_eq!(early["appendedDemandRegions"],1);
        assert_eq!(early["anchorProbeExactlyCompared"],false);
        let (_,historical)=observe_scoped(&policy,&packet(2,json!([first])),&prior,shape,[4,2,1,5],true,&Value::Null,&mut b)?;
        let roster=json!([{"region":"earlier material","layer":1}]);
        let mut reopened=packet(2,json!([first,next]));
        let (_,receipt)=observe_scoped(&policy,&reopened,&prior,shape,[4,2,1,5],true,&roster,&mut b)?;
        assert_eq!(receipt["anchorProbeExactlyCompared"],true);
        assert_eq!(receipt["appendedDemandRegions"],1);
        assert_eq!(receipt["reopenedParentProbeSha256"],historical["committedProbeSha256"]);
        assert_ne!(receipt["committedProbeSha256"],historical["committedProbeSha256"]);
        reopened["regions"][0]["samples"][0]=json!(f64::from_bits(0.125_f64.to_bits()+1));
        assert!(observe_scoped(&policy,&reopened,&prior,shape,[4,2,1,5],true,&roster,&mut b).is_err());
        assert!(observe_scoped(&policy,&packet(2,json!([next])),&prior,shape,[4,2,1,5],true,&roster,&mut b).is_err());
        assert!(observe_scoped(&policy,&packet(2,json!([])),&prior,shape,[4,2,1,5],true,&roster,&mut b).is_err());
        Ok(())
    }

    #[test]
    fn retaining_hidden_layer_windows_checks_overlap_even_if_opaque_composite_stays_unchanged(){
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<22,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:32<<20,depth:64,branches:10_000},&c);
        let policy=json!({"schema":"asterion.native-planar-learned-layer-policy/1","maximumRegions":2,
            "overlapProbePixels":[[0,0]],"maximumLayerOverlapRms":0.001,"maximumLayerOverlapAbsolute":0.002});
        let make=|first|json!({"schema":"asterion.native-planar-learned-layer-probes/1","firstFrame":first,
            "regions":[{"region":"foreground","layer":2,"conditionDigest":"a".repeat(64),"samples":vec![0.25;9]},
                {"region":"hidden-material","layer":1,"conditionDigest":"b".repeat(64),"samples":vec![-0.25;9]}]});
        let shape=[3,3,2,1,1];
        let (prior,_)=observe(&policy,&make(0),&Value::Null,shape,[0,0,3,5],&mut b).unwrap();
        let same=make(1);
        let (next,receipt)=observe(&policy,&same,&prior,shape,[3,2,1,5],&mut b).unwrap();
        assert_eq!(next["firstFrame"],2);
        assert_eq!(receipt["checks"][1]["sharedSamples"],6);
        assert_eq!(receipt["checks"][1]["maximum"],0.);
        let (_,replayed)=observe(&policy,&same,&prior,shape,[3,2,1,5],&mut b).unwrap();
        assert_eq!(receipt["committedProbeSha256"],replayed["committedProbeSha256"]);
        let mut edited_hidden=same.clone();
        edited_hidden["regions"][1]["samples"][2]=json!(-0.2);
        let (_,edited_receipt)=observe(&policy,&edited_hidden,&prior,shape,[3,2,1,5],&mut b).unwrap();
        assert_ne!(receipt["committedProbeSha256"],edited_receipt["committedProbeSha256"]);

        let mut hidden_drift=same.clone();
        hidden_drift["regions"][1]["samples"][1]=json!(-0.2);
        assert!(observe(&policy,&hidden_drift,&prior,shape,[3,2,1,5],&mut b).is_err());
        let mut wrong_condition=same;
        wrong_condition["regions"][1]["conditionDigest"]=json!("c".repeat(64));
        assert!(observe(&policy,&wrong_condition,&prior,shape,[3,2,1,5],&mut b).is_err());
        assert!(observe(&policy,&Value::Null,&prior,shape,[3,2,1,5],&mut b).is_err());
    }
}
