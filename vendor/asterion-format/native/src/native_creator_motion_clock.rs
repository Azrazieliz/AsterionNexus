//! Exact dimensional algebra on actual acquired, jointly source-supported
//! Motion clock hypotheses. A new quantitative variable need not be learned
//! again as an unrelated string. The acquired association remains uncertain;
//! no author intent, target identity, or physical motion is invented.
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use sha2::{Digest,Sha256};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
struct Ratio{n:u64,d:u64}
impl Ratio{
    fn new(n:u64,d:u64)->Option<Self>{
        if n==0||d==0{return None}let(mut a,mut z)=(n,d);while z!=0{let r=a%z;a=z;z=r;}
        Some(Self{n:n/a,d:d/a})
    }
    fn mul(self,z:Self)->Option<Self>{
        // Cancel cross terms before the multiplication.
        let a=Self::new(self.n,z.d)?;let b=Self::new(z.n,self.d)?;
        Self::new(a.n.checked_mul(b.n)?,a.d.checked_mul(b.d)?)
    }
    fn inverse(self)->Self{Self{n:self.d,d:self.n}}
    fn wire(self)->Value{json!([self.n,self.d])}
}
fn decimal(s:&str)->Option<Ratio>{
    let s=s.trim();if let Some((a,z))=s.split_once('/'){return Ratio::new(a.trim().parse().ok()?,z.trim().parse().ok()?)}
    if let Some((a,z))=s.split_once('.'){
        if z.is_empty()||!z.bytes().all(|v|v.is_ascii_digit())||!a.bytes().all(|v|v.is_ascii_digit()){return None}
        let den=10u64.checked_pow(u32::try_from(z.len()).ok()?)?;
        let head=if a.is_empty(){0}else{a.parse::<u64>().ok()?};
        return Ratio::new(head.checked_mul(den)?.checked_add(z.parse::<u64>().ok()?)?,den)
    }Ratio::new(s.parse().ok()?,1)
}
fn quantity(raw:&str,dimension:&str)->Option<Ratio>{
    let units:&[(&str,u64,u64)]=match dimension{
        "time"=>&[("milliseconds",1,1000),("millisecond",1,1000),("ms",1,1000),("seconds",1,1),("second",1,1),("sec",1,1),("s",1,1),
            ("minutes",60,1),("minute",60,1),("min",60,1)],
        "frequency"=>&[("cycles/second",1,1),("cycles/s",1,1),("Hz",1,1),("cycles/minute",1,60),("cycles/min",1,60)],
        "count"=>&[("cycles",1,1),("cycle",1,1),("repetitions",1,1),("repetition",1,1)],
        _=>return None
    };
    for &(unit,n,d)in units{if let Some(value)=raw.trim().strip_suffix(unit){
        if let Some(value)=decimal(value).and_then(|v|v.mul(Ratio::new(n,d)?)){return Some(value)}
    }}None
}
fn verified<'a>(record:&Value,key:&str,source:&'a str,b:&mut Budget,c:&AtomicBool)->Result<Option<(&'a str,Value)>>{
    let Some(value)=record["jointFields"][key].as_str()else{return Ok(None)};
    let mut spans=Vec::new();
    for span in record["exactRoleSpans"][key].as_array().into_iter().flatten(){
        b.charge(1,c)?;let(Some(a),Some(z))=(span[0].as_u64().and_then(|v|usize::try_from(v).ok()),span[1].as_u64().and_then(|v|usize::try_from(v).ok()))else{continue};
        if a<z&&source.get(a..z)==Some(value){spans.push((a,z));}
    }
    let Some((a,z))=spans.first().copied()else{return Ok(None)};
    // Same role can occur several times; carry the exact complete roster.
    Ok(Some((&source[a..z],json!(spans))))
}
pub(super) fn summarize(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let goals=&context["task"]["objective"]["goals"];if goals["motionDescription"]!=true{return Ok(None)}
    let Some(root)=goals["authoredConceptSha256"].as_str()else{return Ok(None)};
    let mut candidates=context["task"]["evidence"].as_array().into_iter().flatten().filter(|r|r["root"]==root&&r["sha256"]==root);
    let Some(row)=candidates.next()else{return Ok(None)};if candidates.next().is_some(){return Ok(None)}
    let native=&row["native"];if native["claimsCanonicalTruth"]!=false{return Ok(None)}
    let mut texts=native["observations"].as_array().into_iter().flatten().filter_map(|r|r["selection"]["text"].as_str());
    let Some(source)=texts.next()else{return Ok(None)};if texts.next().is_some()||row["bytes"]!=source.len(){return Ok(None)}
    b.charge(source.len()as u64/8+1,c)?;if format!("{:x}",Sha256::digest(source.as_bytes()))!=root{return Ok(None)}
    let mut result=Vec::new();let mut seen=BTreeSet::new();
    for record in native["semanticRelations"]["textual"]["jointSourceIncidence"].as_array().into_iter().flatten(){
        b.charge(1,c)?;
        let Some((target,target_spans))=verified(record,"target",source,b,c)?else{continue};
        let mut evidence=vec![json!({"role":"target","literal":target,"sourceSpans":target_spans})];
        let mut period=None;let mut frequency=None;let mut duration=None;let mut cycles=None;
        for(key,dim,slot)in [("period","time",&mut period),("frequency","frequency",&mut frequency),
            ("duration","time",&mut duration),("cycleCount","count",&mut cycles)]{
            if let Some((raw,spans))=verified(record,key,source,b,c)?{
                if let Some(value)=quantity(raw,dim){
                    if key=="cycleCount"&&value.d!=1{continue}
                    *slot=Some(value);evidence.push(json!({"role":key,"literal":raw,"sourceSpans":spans,"normalizedRational":value.wire(),"dimension":dim}));
                }
            }
        }
        let mut laws=Vec::new();
        if let Some(value)=period{laws.push(("explicit-period",value));}
        if let Some(value)=frequency{laws.push(("reciprocal-explicit-frequency",value.inverse()));}
        if let (Some(time),Some(count))=(duration,cycles){if let Some(value)=time.mul(count.inverse()){
            laws.push(("duration-divided-by-explicit-cycle-count",value));
        }}
        if laws.is_empty(){continue}
        let consistent=laws.iter().all(|(_,value)|*value==laws[0].1);
        let item=json!({"sourceRoot":root,"target":target,"jointRole":record["role"],"sourceEvidence":evidence,
            "periodHypotheses":laws.iter().map(|(law,value)|json!({"operation":law,"periodSeconds":value.wire()})).collect::<Vec<_>>(),
            "normalizedPeriodSeconds":if consistent{laws[0].1.wire()}else{Value::Null},
            "dimensionalConsistency":if consistent{"consistent"}else{"conflicting-clock-hypotheses"},
            "window":record["window"],"alternative":record["alternative"],"objectPointer":record["objectPointer"],
            "targetIdentityEstablished":false,"authoredIntentVerified":false,"canonicalTruth":false});
        let key=crate::operative::digest_metered("creator-motion-clock-hypothesis/1",&item,&mut |n|b.charge(n,c))?;
        if seen.insert(key){
            let size=crate::native_program::value_bytes(&item,b.max_bytes,0)?;b.reserve(size.checked_add(128).ok_or("E_LIMIT: acquired motion clock witness")?)?;
            result.push(item);
        }
    }
    if result.is_empty(){return Ok(None)}
    Ok(Some(json!({"schema":"asterion.creator-motion-clock-synthesis/1","sourceRoot":root,"hypotheses":result,
        "scope":"exact literal quantity algebra within provisional joint acquired source roles",
        "motionPathEstablished":false,"independentlyAccepted":false,"canonicalTruth":false})))
}
// Exact phase observations provide reusable construction timing instead
// of merely a cycle duration. Zero is valid in phase coordinates even
// though it is not a valid period or frequency.
fn phase_number(raw:&str,dimension:&str)->Option<Ratio>{
    let raw=raw.trim();
    let units:&[(&str,u64,u64)]=if dimension=="phase"{&[("%",1,100),("cycles",1,1),("cycle",1,1),("turns",1,1),("turn",1,1)]}
        else{&[("milliseconds",1,1000),("millisecond",1,1000),("ms",1,1000),("seconds",1,1),("second",1,1),("sec",1,1),("s",1,1),("minutes",60,1),("minute",60,1),("min",60,1)]};
    for &(unit,n,d)in units{
        if let Some(literal)=raw.strip_suffix(unit){
            let literal=literal.trim();
            if !literal.is_empty()&&literal.bytes().all(|v|v==b'0'||v==b'.')&&literal.bytes().filter(|v|*v==b'.').count()<=1&&literal.contains('0'){
                return Some(Ratio{n:0,d:1})
            }
            if let Some(value)=decimal(literal).and_then(|v|v.mul(Ratio::new(n,d)?)){return Some(value)}
        }
    }None
}
pub(super) fn exact_agreed<'a>(record:&Value,key:&str,source:&'a str,graph:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<(&'a str,(usize,usize))>>{
    let Some(value)=record["jointFields"][key].as_str().filter(|v|!v.is_empty())else{return Ok(None)};
    let Some(object)=record["objectPointer"].as_str()else{return Ok(None)};
    let path=format!("{object}/{key}");
    let Some(window)=graph["localAcquiredRoleGraphs"].as_array().into_iter().flatten().find(|w|w["window"]==record["window"]&&w["allAlternativesComplete"]==true)else{return Ok(None)};
    let Some(role)=window["typedRoleHypotheses"].as_array().into_iter().flatten().find(|r|r["path"]==path&&r["value"]==value&&r["unanimousCompleteFrontier"]==true)else{return Ok(None)};
    let mut spans=BTreeSet::new();
    for span in record["exactRoleSpans"][key].as_array().into_iter().flatten(){
        b.charge(1,c)?;
        let(Some(a),Some(z))=(span[0].as_u64().and_then(|v|usize::try_from(v).ok()),span[1].as_u64().and_then(|v|usize::try_from(v).ok()))else{continue};
        if a<z&&source.get(a..z)==Some(value)&&role["candidateLiteralLocations"].as_array().into_iter().flatten().any(|p|p["originalByteSpan"]==*span&&p["allAlternativesSupport"]==true){spans.insert((a,z));}
    }
    if spans.len()!=1{return Ok(None)}
    let(a,z)=*spans.first().unwrap();Ok(Some((&source[a..z],(a,z))))
}
pub(super) fn phase_synthesis(context:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let goals=&context["task"]["objective"]["goals"];if goals["motionDescription"]!=true{return Ok(None)}
    let Some(root)=goals["authoredConceptSha256"].as_str()else{return Ok(None)};
    let mut rows=context["task"]["evidence"].as_array().into_iter().flatten().filter(|r|r["root"]==root&&r["sha256"]==root);
    let Some(row)=rows.next()else{return Ok(None)};if rows.next().is_some(){return Ok(None)}
    let native=&row["native"];if native["claimsCanonicalTruth"]!=false{return Ok(None)}
    let mut texts=native["observations"].as_array().into_iter().flatten().filter_map(|r|r["selection"]["text"].as_str());
    let Some(source)=texts.next()else{return Ok(None)};if texts.next().is_some()||row["bytes"]!=source.len(){return Ok(None)}
    b.charge(source.len()as u64/8+1,c)?;if format!("{:x}",Sha256::digest(source.as_bytes()))!=root{return Ok(None)}
    let graph=&native["semanticRelations"]["textual"];
    let mut tracks=std::collections::BTreeMap::<(String,usize,usize),Vec<(Ratio,Value)>>::new();let mut incompatible=Vec::new();let mut seen=BTreeSet::new();
    for record in graph["jointSourceIncidence"].as_array().into_iter().flatten(){
        b.charge(1,c)?;
        if ["condition","exception"].iter().any(|s|record["jointFields"].get(*s).is_some()){continue}
        let Some((target,ts))=exact_agreed(record,"target",source,graph,b,c)?else{continue};
        let Some((event,es))=exact_agreed(record,"event",source,graph,b,c)?else{continue};
        let phase=exact_agreed(record,"phase",source,graph,b,c)?;
        let time=exact_agreed(record,"cycleTime",source,graph,b,c)?;
        let period=exact_agreed(record,"period",source,graph,b,c)?;
        let mut law=Vec::new();let mut spans=vec![ts,es];let mut evidence=json!({"targetSpan":ts,"eventSpan":es});
        if let Some((raw,span))=phase{
            let Some(value)=phase_number(raw,"phase")else{continue};
            spans.push(span);law.push(value);evidence["phaseSpan"]=json!(span);
        }
        if let(Some((raw,span)),Some((period,ps)))=(time,period){
            let(Some(time),Some(period))=(phase_number(raw,"time"),quantity(period,"time"))else{continue};
            let value=if time.n==0{Some(time)}else{time.mul(period.inverse())};
            let Some(value)=value else{continue};
            spans.extend([span,ps]);law.push(value);evidence["cycleTimeSpan"]=json!(span);evidence["periodSpan"]=json!(ps);
        }
        if law.is_empty(){continue}
        spans.sort_unstable();if spans.windows(2).any(|p|p[0].1>p[1].0){continue}
        let item=json!({"target":target,"event":event,"sourceRoot":root,"sourceEvidence":evidence,"window":record["window"],
            "objectPointer":record["objectPointer"],"phaseHypotheses":law.iter().map(|v|v.wire()).collect::<Vec<_>>()});
        let key=crate::operative::digest_metered("creator-motion-phase-event/1",&item,&mut|n|b.charge(n,c))?;
        if !seen.insert(key){continue}
        b.reserve(crate::native_program::value_bytes(&item,b.max_bytes,0)?.checked_add(512).ok_or("E_LIMIT: source phase event evidence")?)?;
        if law.iter().any(|v|v.n>v.d||*v!=law[0]){incompatible.push(item);continue}
        tracks.entry((target.into(),ts.0,ts.1)).or_default().push((law[0],item));
    }
    let mut timelines=Vec::new();
    for((target,a,z),mut events)in tracks{
        let n=events.len()as u64;b.charge(n.saturating_mul(n.checked_ilog2().unwrap_or(0)as u64+1),c)?;
        events.sort_by(|(a,_),(z,_)|((a.n as u128)*(z.d as u128)).cmp(&((z.n as u128)*(a.d as u128))));
        let(mut groups,mut prior)=(Vec::<Value>::new(),None);
        for(phase,event)in events{
            if prior!=Some(phase){groups.push(json!({"normalizedPhase":phase.wire(),"events":[]}));prior=Some(phase)}
            groups.last_mut().unwrap()["events"].as_array_mut().unwrap().push(event);
        }
        timelines.push(json!({"target":target,"targetSourceSpan":[a,z],"orderedPhaseEvents":groups,
            "simultaneousEventsUnordered":true,"cycleBoundaryPoseClosureEstablished":false}));
    }
    if timelines.is_empty()&&incompatible.is_empty(){return Ok(None)}
    Ok(Some(json!({"schema":"asterion.creator-motion-phase-synthesis/1","sourceRoot":root,
        "timelines":timelines,"inconsistentOrOutsideCycle":incompatible,"sourceRolesUnanimous":true,
        "timingOnly":true,"motionPathEstablished":false,"independentlyAccepted":false,"canonicalTruth":false})))
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn exact_quantity_conversion_and_independent_clock_relationships(){
        assert_eq!(quantity("250 ms","time"),Ratio::new(1,4));
        assert_eq!(quantity("4 Hz","frequency").unwrap().inverse(),Ratio::new(1,4).unwrap());
        assert_eq!(quantity("3 minutes","time").unwrap().mul(quantity("12 cycles","count").unwrap().inverse()),Ratio::new(15,1));
        assert_eq!(quantity("1.5","time"),None);
    }
    #[test]fn real_original_joint_clock_preserves_conflicting_alternatives()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let source="pendulum 250 ms 4 Hz 2 Hz";let root=format!("{:x}",Sha256::digest(source.as_bytes()));
        let record=|frequency:&str,alternative:u64|{let start=source.find(frequency).unwrap();json!({
            "jointFields":{"target":"pendulum","period":"250 ms","frequency":frequency},
            "exactRoleSpans":{"target":[[0,8]],"period":[[9,15]],"frequency":[[start,start+frequency.len()]]},
            "window":"w/0","alternative":alternative,"role":["array-item"],"objectPointer":"/clocks/0"})};
        let q=json!({"task":{"objective":{"goals":{"motionDescription":true,"authoredConceptSha256":root}},"evidence":[{
            "root":root,"sha256":root,"bytes":source.len(),"native":{"claimsCanonicalTruth":false,
                "observations":[{"selection":{"text":source}}],"semanticRelations":{"textual":{"jointSourceIncidence":[record("4 Hz",0),record("2 Hz",1)]}}}
        }] }});
        let actual=summarize(&q,&mut b,&c)?.unwrap();
        assert_eq!(actual["hypotheses"][0]["normalizedPeriodSeconds"],json!([1,4]));
        assert_eq!(actual["hypotheses"][1]["dimensionalConsistency"],"conflicting-clock-hypotheses");
        assert!(actual["hypotheses"][1]["normalizedPeriodSeconds"].is_null());Ok(())
    }
    #[test]fn exact_source_phase_events_order_and_preserve_conflicting_clocks()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(64<<20,10_000_000);
        let source="lever start 0% pivot 250 ms 1 s lift 50% reset 100% conflict 80% 500 ms 1 s";
        let root=format!("{:x}",Sha256::digest(source.as_bytes()));
        let record=|event:&str,phase:Option<&str>,time:Option<&str>,index:usize|{
            let mut fields=json!({"target":"lever","event":event});
            if let Some(v)=phase{fields["phase"]=json!(v)}
            if let Some(v)=time{fields["cycleTime"]=json!(v);fields["period"]=json!("1 s")}
            // Distinguish exact occurrences of 0%/100% and the two periods.
            let spans=fields.as_object().unwrap().iter().map(|(key,value)|{
                let literal=value.as_str().unwrap();let start=if key=="period"&&index==4{source.rfind(literal).unwrap()}else{source.find(literal).unwrap()};
                (key.clone(),json!([[start,start+literal.len()]]))
            }).collect::<serde_json::Map<_,_>>();
            json!({"window":format!("w/{index}"),"alternative":0,"objectPointer":"/event","jointFields":fields,"exactRoleSpans":spans})
        };
        let records=vec![record("start",Some("0%"),None,0),record("pivot",None,Some("250 ms"),1),
            record("lift",Some("50%"),None,2),record("reset",Some("100%"),None,3),record("conflict",Some("80%"),Some("500 ms"),4)];
        let windows=records.iter().map(|r|json!({"window":r["window"],"allAlternativesComplete":true,
            "typedRoleHypotheses":r["jointFields"].as_object().unwrap().iter().map(|(key,value)|json!({
                "path":format!("/event/{key}"),"value":value,"unanimousCompleteFrontier":true,
                "candidateLiteralLocations":[{"originalByteSpan":r["exactRoleSpans"][key][0],"allAlternativesSupport":true}]
            })).collect::<Vec<_>>() })).collect::<Vec<_>>();
        let q=json!({"task":{"objective":{"goals":{"motionDescription":true,"authoredConceptSha256":root}},"evidence":[{
            "root":root,"sha256":root,"bytes":source.len(),"native":{"claimsCanonicalTruth":false,"observations":[{"selection":{"text":source}}],
                "semanticRelations":{"textual":{"jointSourceIncidence":records,"localAcquiredRoleGraphs":windows}}}}]}});
        let actual=phase_synthesis(&q,&mut b,&c)?.unwrap();
        let ordered=actual["timelines"][0]["orderedPhaseEvents"].as_array().unwrap();
        assert_eq!(ordered.iter().map(|v|v["normalizedPhase"].clone()).collect::<Vec<_>>(),vec![json!([0,1]),json!([1,4]),json!([1,2]),json!([1,1])]);
        assert_eq!(actual["inconsistentOrOutsideCycle"].as_array().unwrap().len(),1);
        assert_eq!(actual["timelines"][0]["cycleBoundaryPoseClosureEstablished"],false);Ok(())
    }

}
