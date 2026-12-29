//! An actual authored multi-action clock over acquired local curves. Never
//! invent a destination pose or contact: each subsequent observed curve is
//! entered from the prior real endpoint, with measured local root travel
//! preserved in its parent-coordinate metric.
use super::*;
use crate::{owned_spatial_rotation as rotation,owned_spatial_translation as travel};
pub(crate) const SCHEMA:&str="asterion.e04-direct-learned-action-clock/1";
pub(crate) const TRANSITION:&str="motion-scaled-ease-rejoin/1";
#[derive(Clone)]
pub(crate) struct Action{pub first:usize,pub end:usize,pub text:String}
/// The actual acquired text context and actual named joint prompt prefix
/// determine the budget. Preserve exact UTF-8 in subdivisions.
fn chunks(text:&str,maximum:usize)->Result<Vec<String>>{
    if maximum==0||text.trim().is_empty(){return Err("E_CLOCK: actual direct action text".into());}
    let mut out=Vec::new();let mut from=0;
    while from<text.len(){
        let tail=&text[from..];let mut last=0;let mut boundary=0;
        for(i,ch)in tail.char_indices(){let end=i+ch.len_utf8();if end>maximum{break;}last=end;if ch.is_whitespace(){boundary=end;}}
        if last==0{return Err("E_CLOCK: actual joint prompt cannot carry this action character".into());}
        let extent=if last<tail.len()&&boundary>last/2{boundary}else{last};
        out.push(tail[..extent].to_owned());from+=extent;
    }
    Ok(out)
}
/// Explicit textual succession is a real authored direction boundary even
/// when the whole phrase fits one text context. No action is inferred from
/// ordinary conjunctions or a description of the same pose.
fn explicit_successions(text:&str)->Vec<&str>{
    let mut out=Vec::new();let mut first=0usize;
    for (i,_)in text.char_indices(){
        if i<=first{continue;}
        let Some(word)=text.get(i..i.saturating_add(4))else{continue};
        if !word.eq_ignore_ascii_case("then"){continue;}
        let after=&text[i+4..];
        if !after.chars().next().is_some_and(char::is_whitespace)||after.trim().is_empty(){continue;}
        let prior=&text[first..i];
        let p=prior.trim_end();
        let separated=p.ends_with([',',';','.','!','?'])||p.split_whitespace().last().is_some_and(|w|w.eq_ignore_ascii_case("and"));
        if separated&&!p.is_empty(){out.push(prior);first=i;}
    }
    out.push(&text[first..]);out
}
pub(crate) fn clock(value:&Value,frames:usize,capacity:usize,prefix:usize)->Result<Vec<Action>>{
    let max=capacity.checked_sub(prefix).and_then(|n|n.checked_sub(2)).filter(|&n|n>0).ok_or("E_CLOCK: actual learned joint prompt extent")?;
    let rows=rows(value)?;let mut cursor=0;let mut actions=Vec::new();
    for row in rows{
        let first=index(&row["first"])?;let end=index(&row["end"])?;
        if first!=cursor||end<=first||end>frames{return Err("E_CLOCK: contiguous actual authored action intervals required".into());}
        let text=crate::operative::field(row,"text")?;
        let mut pieces=Vec::new();for clause in explicit_successions(text){pieces.extend(chunks(clause,max)?);}
        let minimum=pieces.len().checked_mul(2).ok_or("E_LIMIT: authored action sample extent")?;
        let duration=end-first;if duration<minimum{return Err("E_CLOCK: actual changing local curves need distinct temporal samples for each authored direction".into());}
        let extra=duration-minimum;let weight=pieces.iter().map(|p|p.chars().count()).sum::<usize>();
        let mut part=first;let mut consumed=0usize;let mut distributed=0usize;
        for piece in pieces{
            consumed+=piece.chars().count();
            let target=usize::try_from((extra as u128)*(consumed as u128)/(weight as u128))?;
            let len=2+target-distributed;let until=part.checked_add(len).ok_or("E_LIMIT: actual authored action clock")?;
            actions.push(Action{first:part,end:until,text:piece});part=until;distributed=target;
        }
        if part!=end{return Err("E_CLOCK: exact authored interval allocation".into());}cursor=end;
    }
    if cursor!=frames||actions.is_empty(){return Err("E_CLOCK: actual complete authored action clock".into());}Ok(actions)
}
/// Blend between the exact prior endpoint and the actual next learned
/// curve. The mismatch is measured in orientation or metric-local travel;
/// the bridge duration derives from that curve's own total movement rather
/// than a universal transition duration. An easing blend has zero initial
/// velocity and rejoins the acquired motion with zero blend derivative.
fn bridge<const N:usize>(
    keys:&[(f64,[f64;N])],previous:[f64;N],frames:usize,
    distance:impl Fn([f64;N],[f64;N])->f64,
    interpolate:impl Fn(&[(f64,[f64;N])],f64)->Result<[f64;N]>,
    blend:impl Fn([f64;N],[f64;N],f64)->Result<[f64;N]>,
    b:&mut Numeric,c:&AtomicBool)->Result<Option<(Vec<(f64,[f64;N])>,usize)>>{
    if frames<2||keys.len()<2{return Err("E_CLOCK: actual learned action bridge extent".into());}
    let mismatch=distance(previous,keys[0].1);
    let path=keys.windows(2).map(|p|distance(p[0].1,p[1].1)).sum::<f64>();
    if !mismatch.is_finite()||!path.is_finite()||mismatch<0.||path<0.{return Err("E_NUMERIC: actual local bridge movement".into());}
    if mismatch<=1e-12{return Ok(None);}
    let sample=1./(frames-1)as f64;
    let end=if path>0.{(mismatch/path).clamp(sample,1.)}else{1.};
    let frame_count=(end*(frames-1)as f64).ceil().min((frames-1)as f64)as usize;
    let extent=keys.len().checked_add(frame_count).and_then(|n|n.checked_add(2)).ok_or("E_LIMIT: actual learned continuity keys")?;
    let bytes=(extent as u64).checked_mul(96+(N as u64)*32).ok_or("E_LIMIT: actual learned continuity workset")?;
    let work=(extent as u64).checked_mul(240).ok_or("E_LIMIT: actual learned continuity work")?;
    // A real grant shortage must not discard an otherwise usable direct
    // action. The prior endpoint-only behavior remains the truthful
    // fallback, with no smooth-transition claim.
    if bytes>b.max_bytes.saturating_sub(b.live_bytes)/2||work>b.max_work.saturating_sub(b.work)/2{return Ok(None);}
    b.reserve(bytes)?;
    let mut phases=keys.iter().filter(|(phase,_)|*phase<=end).map(|(phase,_)|*phase).collect::<Vec<_>>();
    for step in 1..=frame_count{let t=step as f64/(frames-1)as f64;if t<end{phases.push(t);}}
    phases.push(end);phases.sort_by(f64::total_cmp);phases.dedup_by(|a,z|*a==*z);
    let mut result=Vec::with_capacity(extent);
    for t in phases{
        b.charge(240,c)?;
        let value=if t==0.{previous}else{
            let u=t/end;let ease=u*u*(3.-2.*u);
            blend(previous,interpolate(keys,t)?,ease)?
        };
        result.push((t,value));
    }
    let count=result.len();
    // The true selected source samples after the bridge remain byte-for-
    // byte numeric values; do not smear the remainder or invent motion in
    // channels absent from the source action.
    result.extend(keys.iter().copied().filter(|(phase,_)|*phase>end));
    if result.last().map(|(phase,_)|*phase)!=Some(1.)||result.windows(2).any(|p|p[0].0>=p[1].0){
        return Err("E_CLOCK: actual learned continuity clock".into());
    }
    Ok(Some((result,count)))
}
fn rotation_distance(a:[f64;4],z:[f64;4])->f64{
    2.*a.iter().zip(z).map(|(x,y)|x*y).sum::<f64>().abs().clamp(0.,1.).acos()
}
fn translation_distance(a:[f64;3],z:[f64;3])->f64{norm(sub(a,z))}

/// Joining keys adapts only the measured local transition prefix, or
/// rebases a real root's local translation to retain actual relative travel.
/// All later acquired rotation/child-translation keys remain exact.
pub(super) fn join(plan:&Value,frames:usize,fps:usize,roots:&BTreeSet<usize>,b:&mut Numeric,c:&AtomicBool)->Result<(Value,Value)>{
    if plan["schema"]!=SCHEMA||index(&plan["frames"])?!=frames||index(&plan["fps"])?!=fps||frames<2||fps==0{
        return Err("E_CLOCK: exact learned action clock binding".into());
    }
    let ease=match plan.get("transitionPolicy"){
        None=>false,Some(value)if value==TRANSITION=>true,_=>return Err("E_TYPE: actual learned action transition policy".into())
    };
    let actions=rows(&plan["actions"])?;let mut cursor=0usize;
    let mut catalogue=BTreeMap::<(usize,String),Value>::new();
    let mut incidence=Vec::<BTreeMap<(usize,String),&Value>>::new();
    for action in actions{
        let first=index(&action["first"])?;let end=index(&action["end"])?;
        if first!=cursor||end.checked_sub(first).is_none_or(|n|n<2)||end>frames{return Err("E_CLOCK: actual acquired action sample interval".into());}
        if action["instruction"].as_str().is_none_or(str::is_empty){return Err("E_EVIDENCE: actual authored action direction not retained".into());}
        let mut own=BTreeMap::new();
        for track in rows(&action["tracks"])?{
            b.charge(16,c)?;
            let node=index(&track["node"])?;let kind=crate::operative::field(track,"kind")?;
            if !matches!(kind,"rotation"|"translation"){return Err("E_TYPE: actual acquired local channel".into());}
            let key=(node,kind.to_owned());
            if own.insert(key.clone(),track).is_some(){return Err("E_BINDING: duplicate action joint channel".into());}
            if let Some(old)=catalogue.get(&key){if old!=&track["joint"]{return Err("E_BINDING: learned action joint context differs".into());}}
            else{catalogue.insert(key,track["joint"].clone());}
        }
        if own.is_empty(){return Err("E_EVIDENCE: actual authored action has no acquired local motion".into());}
        incidence.push(own);cursor=end;
    }
    if cursor!=frames||catalogue.is_empty(){return Err("E_CLOCK: actual acquired whole action clock".into());}
    let mut tracks=Vec::new();let mut bridges=0usize;let mut held=0usize;let mut rebased=0usize;
    let mut eased=0usize;let mut eased_keys=0usize;
    let denominator=(frames-1)as f64;
    for ((node,kind),joint)in catalogue{
        let mut keys=Vec::new();let mut previous_rotation=QID;let mut previous_translation=ZERO;
        for (i,(action,observed))in actions.iter().zip(&incidence).enumerate(){
            b.charge(128,c)?;let first=index(&action["first"])?;let end=index(&action["end"])?;
            let phase=|t:f64| (first as f64+(end-first-1)as f64*t)/denominator;
            let source=observed.get(&(node,kind.clone()));
            if kind=="rotation"{
                let mut local=if let Some(source)=source{rotation::read_keys(&source["curve"])?}
                    else{held+=1;vec![(0.,previous_rotation),(1.,previous_rotation)]};
                if i>0&&source.is_some(){
                    let x=local[0].1;
                    let mismatch=if ease{rotation_distance(x,previous_rotation)>1e-6}
                        else{(0..4).map(|k|x[k]*previous_rotation[k]).sum::<f64>().abs()<1.-1e-12};
                    if mismatch{
                        bridges+=1;
                        let proposal=if ease{b.with_live_scope(|b|bridge(&local,previous_rotation,end-first,rotation_distance,
                            rotation::interpolate,rotation::slerp,b,c))?}else{None};
                        if let Some((next,count))=proposal{
                            local=next;eased+=1;eased_keys=eased_keys.checked_add(count).ok_or("E_LIMIT: actual rotation transition keys")?;
                        }else{local[0].1=previous_rotation;}
                    }else{local[0].1=previous_rotation;}
                }
                previous_rotation=local.last().unwrap().1;
                b.reserve((local.len()as u64).checked_mul(384).ok_or("E_LIMIT: acquired rotation action keys")?)?;
                for (t,v)in local{keys.push(json!([phase(t),v[0],v[1],v[2],v[3]]));}
            }else{
                let mut local=if let Some(source)=source{travel::read_keys(&source["curve"])?}
                    else{held+=1;vec![(0.,previous_translation),(1.,previous_translation)]};
                if i>0&&source.is_some(){
                    if roots.contains(&node){
                        let offset=sub(previous_translation,local[0].1);
                        if norm(offset)>0.{rebased+=1;}
                        for (_,v)in &mut local{*v=add(*v,offset);}
                        local[0].1=previous_translation; // exact boundary under portable rounding
                    }else{
                        if translation_distance(previous_translation,local[0].1)>(if ease{1e-12}else{0.}){
                            bridges+=1;
                            let proposal=if ease{b.with_live_scope(|b|bridge(&local,previous_translation,end-first,translation_distance,
                                |keys,t|Ok(travel::interpolate(keys,t)),
                                |a,z,u|Ok(add(a,scale(sub(z,a),u))),b,c))?}else{None};
                            if let Some((next,count))=proposal{
                                local=next;eased+=1;eased_keys=eased_keys.checked_add(count).ok_or("E_LIMIT: actual translation transition keys")?;
                            }else{local[0].1=previous_translation;}
                        }else{local[0].1=previous_translation;}
                    }
                }
                previous_translation=local.last().unwrap().1;
                b.reserve((local.len()as u64).checked_mul(352).ok_or("E_LIMIT: acquired translation action keys")?)?;
                for (t,v)in local{keys.push(json!([phase(t),v[0],v[1],v[2]]));}
            }
        }
        let curve=json!({"keys":keys});
        if kind=="rotation"{rotation::read_keys(&curve)?;}else{travel::read_keys(&curve)?;}
        tracks.push(json!({"node":node,"joint":joint,"kind":kind,"curve":curve}));
    }
    let result=json!({"schema":rotation::MARKER,"sourceSha256":plan["sourceSha256"],"rigDigest":plan["rigDigest"],
        "travelMetricDigest":plan["travelMetricDigest"],"tracks":tracks});
    let intervals=actions.iter().map(|a|->Result<Value>{Ok(json!({"first":a["first"],"end":a["end"],
        "instructionDigest":crate::operative::digest("e04-authored-direct-action/1",&a["instruction"])?,
        "acquiredChannels":a["tracks"].as_array().map_or(0,Vec::len)}))}).collect::<Result<Vec<_>>>()?;
    let mut witness=json!({"schema":SCHEMA,"frames":frames,"fps":fps,"actions":intervals,
        "continuousEndpointBridges":bridges,"heldUnobservedActionChannels":held,"rootRelativeTravelRebases":rebased,
        "contactIndependentlyObserved":false,"inventedContactConstraints":false,"independentMotionQualityVerified":false});
    if ease{
        witness["transitionPolicy"]=json!(TRANSITION);witness["motionScaledEaseRejoinBridges"]=json!(eased);
        witness["easedTransitionKeys"]=json!(eased_keys);witness["endpointOnlyResourceFallbacks"]=json!(bridges-eased);
    }
    Ok((result,witness))
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn actual_action_endpoints_and_relative_root_travel_join_without_untargeted_motion()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<24,1<<24);
        let q=2f64.sqrt()/2.;let rt=|node,kind,keys:Value|json!({"node":node,"kind":kind,"joint":{"joint":format!("joint-{node}")},"curve":{"keys":keys}});
        let plan=json!({"schema":SCHEMA,"frames":12,"fps":24,"sourceSha256":"original","rigDigest":"rig","travelMetricDigest":"metric","actions":[
            {"first":0,"end":4,"instruction":"walk","tracks":[rt(0,"translation",json!([[0.,0.,0.,0.],[1.,2.,0.,0.]])),
                rt(1,"rotation",json!([[0.,0.,0.,0.,1.],[1.,0.,q,0.,q]]))]},
            {"first":4,"end":9,"instruction":"reach","tracks":[rt(0,"translation",json!([[0.,10.,0.,0.],[1.,11.,0.,0.]])),
                rt(2,"translation",json!([[0.,0.,0.,0.],[1.,0.,1.,0.]]))]},
            {"first":9,"end":12,"instruction":"lower","tracks":[rt(1,"rotation",json!([[0.,0.,1.,0.,0.],[1.,0.,0.,0.,1.]]))]}
        ]});
        let (merged,witness)=join(&plan,12,24,&BTreeSet::from([0]),&mut b,&c)?;
        let tracks=rows(&merged["tracks"])?;
        assert_eq!(tracks.len(),3);let root=travel::read_keys(&tracks.iter().find(|v|v["node"]==0).unwrap()["curve"])?;
        for (frame,wanted)in [(3,2.),(4,2.),(8,3.),(9,3.),(11,3.)]{assert_eq!(travel::interpolate(&root,frame as f64/11.)[0],wanted);}
        let arm=rotation::read_keys(&tracks.iter().find(|v|v["node"]==1).unwrap()["curve"])?;
        for frame in [3,4,8,9]{
            let actual=rotation::interpolate(&arm,frame as f64/11.)?;
            assert!((actual[1].abs()-q).abs()<1e-10&&(actual[3].abs()-q).abs()<1e-10);
        }
        assert_eq!(witness["rootRelativeTravelRebases"],1);assert!(witness["heldUnobservedActionChannels"].as_u64().unwrap()>0);
        assert_eq!(witness["contactIndependentlyObserved"],false);
        let mut malformed=plan.clone();malformed["actions"][1]["first"]=json!(5);
        assert!(join(&malformed,12,24,&BTreeSet::from([0]),&mut b,&c).is_err());Ok(())
    }
    #[test]fn measured_local_easing_preserves_end_and_acquired_tail_without_instantaneous_jump()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Numeric::new(1<<24,1<<24);
        let source=[(0.,[0.,0.,0.]),(0.5,[2.,0.,0.]),(1.,[4.,0.,0.])];
        let (actual,count)=bridge(&source,[-1.,0.,0.],21,translation_distance,
            |keys,t|Ok(travel::interpolate(keys,t)),|a,z,t|Ok(add(a,scale(sub(z,a),t))),&mut b,&cancel)?.unwrap();
        assert_eq!(actual[0],(0.,[-1.,0.,0.]));
        assert!(count>2);
        // Full path magnitude 4, prior mismatch 1 gives 1/4 bridge.
        // At that point original path position 1 is reached.
        assert!(actual.iter().any(|(t,v)|(*t-0.25).abs()<1e-12&&(v[0]-1.).abs()<1e-12));
        assert!(actual.contains(&source[1])&&actual.contains(&source[2]));
        let first=actual[1].1[0];assert!((first+1.).abs()<0.2);
        Ok(())
    }
    #[test]fn actual_unicode_action_text_and_owner_clock_survive_joint_specific_subdivision()->Result<()>{
        let text="Walk through a gate. 空を見て。 Turn left.";
        let directions=json!([{"first":0,"end":24,"text":text},{"first":24,"end":32,"text":"stop"}]);
        let actions=clock(&directions,32,24,8)?;
        let first=actions.iter().filter(|a|a.first<24).map(|a|a.text.clone()).collect::<String>();
        assert_eq!(first,text);assert_eq!(actions.first().unwrap().first,0);assert_eq!(actions.last().unwrap().end,32);
        assert!(actions.windows(2).all(|a|a[0].end==a[1].first));assert!(actions.iter().all(|a|a.text.len()<=14&&a.end-a.first>=2));
        let one=json!([{"first":0,"end":24,"text":"Walk forward, then stand."}]);
        let actual=clock(&one,24,128,8)?;assert_eq!(actual.len(),2);assert_eq!(actual[0].text,"Walk forward, ");assert_eq!(actual[1].text,"then stand.");
        assert_eq!(actual[0].end,actual[1].first);assert_eq!(actual[1].end,24);Ok(())
    }
}
