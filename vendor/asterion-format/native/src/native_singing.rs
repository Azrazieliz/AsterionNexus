//! Exact admissible monotone alignment of file-owned phones and musical notes.
//! Linguistic roles, duration preferences, and evidence are furnished by the
//! producer; no phone alphabet or stylistic defaults are part of the kernel.
use crate::{owned_inference::Budget, Result};
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet};
use std::sync::atomic::AtomicBool;

fn size(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: exact sung alignment extent")?)?)}
fn list(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_TYPE: actual sung alignment rows".into())}
fn text(v:&Value)->Result<&str>{v.as_str().filter(|s|!s.is_empty()).ok_or_else(||"E_TYPE: sung alignment identity".into())}
#[derive(Clone,Copy,PartialEq,Eq)]
enum Role{Nucleus,Onset,Coda,Flexible}
#[derive(Clone,Copy)]
struct Phone{start:usize,end:usize,role:Role,min:usize,max:Option<usize>,preferred:usize,weight:i128}
struct Note<'a>{id:&'a str,start:usize,end:usize,from:usize,to:usize}
#[derive(Clone,Copy,Ord,PartialOrd,PartialEq,Eq)]
struct Segment{phone:usize,note:usize,samples:usize}
struct Path{cost:u128,segments:Vec<Segment>,bytes:u64}
fn marginal(phone:Phone,sample:usize)->Result<i128>{
    let delta=(sample as i128-phone.preferred as i128).checked_mul(2).and_then(|n|n.checked_add(1)).ok_or("E_LIMIT: note duration marginal")?;
    phone.weight.checked_mul(delta).ok_or_else(||"E_LIMIT: note duration marginal".into())
}
fn allocation(phones:&[Phone],duration:usize,maximum_lead:usize,maximum_coda:usize,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<(u128,Vec<usize>)>> {
    let high=|p:Phone|->usize {
        let span=match p.role{Role::Onset=>maximum_lead,Role::Coda=>maximum_coda,_=>duration};
        duration.min(p.max.unwrap_or(duration)).min(span)
    };
    let mut minimum=0usize;let mut maximum=0usize;
    let mut low_margin=i128::MAX;let mut high_margin=i128::MIN;
    for &p in phones {
        b.charge(13,c)?;
        let hi=high(p);if hi<p.min{return Ok(None);}
        let Some(next)=minimum.checked_add(p.min)else{return Ok(None);};minimum=next;
        maximum=maximum.saturating_add(hi).min(duration);
        if hi>p.min{low_margin=low_margin.min(marginal(p,p.min)?);high_margin=high_margin.max(marginal(p,hi-1)?);}
    }
    if minimum>duration||maximum<duration{return Ok(None);}
    let extra=duration-minimum;
    let count_below=|p:Phone,threshold:i128,equal:bool|->Result<usize>{
        let hi=high(p);if hi==p.min{return Ok(0);}
        let rhs=if equal{threshold}else{threshold.saturating_sub(1)};
        // W*(2*(x-preferred)+1) <= rhs, integer arithmetic throughout.
        let x=(rhs.div_euclid(p.weight).saturating_sub(1)).div_euclid(2).saturating_add(p.preferred as i128);
        Ok(x.saturating_sub(p.min as i128).saturating_add(1).clamp(0,(hi-p.min)as i128)as usize)
    };
    let mut threshold=low_margin;
    if extra>0 {
        while threshold<high_margin {
            let middle=threshold.checked_add(high_margin.checked_sub(threshold).ok_or("E_LIMIT: duration threshold range")?/2)
                .ok_or("E_LIMIT: note duration threshold")?;
            let mut selected=0usize;
            for &p in phones {b.charge(8,c)?;selected=selected.saturating_add(count_below(p,middle,true)?);}
            if selected>=extra{high_margin=middle;}else{threshold=middle+1;}
        }
    }
    let mut durations=Vec::with_capacity(phones.len());let mut used=minimum;let mut cost=0u128;
    for &p in phones {
        let next=if extra==0{p.min}else{p.min.checked_add(count_below(p,threshold,false)?).ok_or("E_LIMIT: exact note duration")?};
        used=used.checked_add(next-p.min).ok_or("E_LIMIT: combined note durations")?;durations.push(next);
    }
    // Equal marginal costs are distributed in literal phoneme order. This
    // canonicalizes only an equivalent allocation convention, not a distinct
    // rendering with a different note-to-phoneme assignment.
    for (&p,samples) in phones.iter().zip(&mut durations) {
        b.charge(9,c)?;
        if used<duration&&*samples<high(p)&&marginal(p,*samples)?==threshold{
            used+=1;*samples+=1;
        }
        let delta=samples.abs_diff(p.preferred)as u128;
        cost=cost.checked_add(delta.checked_mul(delta).and_then(|x|x.checked_mul(p.weight as u128))
            .ok_or("E_LIMIT: voice alignment exact duration cost")?).ok_or("E_LIMIT: aggregate voice alignment cost")?;
    }
    if used!=duration{return Err("E_INTEGRITY: exact musical duration allocation".into());}
    Ok(Some((cost,durations)))
}
fn add_path(target:&mut Vec<Path>,previous:&Path,steps:&[usize],begin:usize,note:usize,cost:u128,
    maximum_segments:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let cost=cost.checked_add(previous.cost).ok_or("E_LIMIT: aggregate sung alignment cost")?;
    if target.first().is_some_and(|p|p.cost<cost){return Ok(());}
    if target.first().is_some_and(|p|p.cost>cost){for p in target.drain(..){b.release(p.bytes);}}
    if target.len()>=2{return Ok(());}
    let n=previous.segments.len().checked_add(steps.len()).ok_or("E_LIMIT: sung alignment segments")?;
    if n>maximum_segments{return Err("E_BUDGET: complete sung alignment exceeds segment profile".into());}
    let bytes=(n as u64).checked_mul(64).and_then(|n|n.checked_add(256)).ok_or("E_LIMIT: sung path memory")?;
    b.reserve(bytes)?;b.charge(n as u64+1,c)?;
    let mut segments=Vec::with_capacity(n);segments.extend_from_slice(&previous.segments);
    segments.extend(steps.iter().enumerate().map(|(i,&samples)|Segment{phone:begin+i,note,samples}));
    if target.iter().any(|p|p.segments==segments){b.release(bytes);return Ok(());}
    target.push(Path{cost,segments,bytes});Ok(())
}

// An explicitly supplied late release is a local edit of one existing
// nucleus/coda pair. Do not retime any other segment or change the score.
fn resolve_release(edit:&Value,segments:&mut [Segment],phones:&[Phone],notes:&[Note<'_>],
                   lead:usize,coda:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let note_id=text(&edit["note"])?;
    let proposal=size(&edit["proposedStartSample"])?;
    let index=segments.iter().rposition(|s|notes[s.note].id==note_id)
        .ok_or("E_SCOPE: release edit note absent")?;
    b.charge(segments.len()as u64+32,c)?;
    let prior=index.checked_sub(1).ok_or("E_SCOPE: release edit without preceding nucleus")?;
    let left=segments[prior];let right=segments[index];
    if left.note!=right.note||left.phone.checked_add(1)!=Some(right.phone)
        ||phones[left.phone].role!=Role::Nucleus||phones[right.phone].role!=Role::Coda{
        return Err("E_SCOPE: release edit must select a contiguous terminal nucleus and coda".into());
    }
    let end=notes[right.note].end;
    let span=left.samples.checked_add(right.samples).ok_or("E_LIMIT: release window")?;
    let start=end.checked_sub(span).ok_or("E_SCOPE: release window")?;
    if proposal<=start||proposal>=end||end-proposal>=phones[right.phone].min{
        return Err("E_SCOPE: proposed release must leave too little actual coda support".into());
    }
    let pair=&phones[left.phone..=right.phone];
    b.reserve(6144)?;
    let (_,solved)=allocation(pair,span,lead,coda,b,c)?.ok_or("E_SCOPE: no admissible local release correction")?;
    let boundary=start.checked_add(solved[0]).ok_or("E_LIMIT: resolved support")?;
    if boundary>=proposal||solved[1]!=end-boundary{return Err("E_INTEGRITY: late release was not corrected".into());}
    segments[prior].samples=solved[0];segments[index].samples=solved[1];
    let law=|p:Phone,cap:usize|json!({"minimum":p.min,"maximum":p.max.unwrap_or(span).min(cap).min(span),
        "preferred":p.preferred,"weight":p.weight as u64});
    Ok(json!({"note":note_id,"startSample":start,"endSample":end,"priorBoundary":proposal,
        "correctedBoundary":boundary,"nucleus":law(pair[0],span),"coda":law(pair[1],coda)}))
}

pub fn align(policy:&Value,request:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let revision=text(&policy["revision"])?;
    if policy["schema"]!="asterion.sung-phonetic-alignment/1"||list(&policy["evidence"])?.is_empty(){
        return Err("E_SCOPE: exact evidence-bound sung alignment policy".into());
    }
    let basis=crate::native_program::value_bytes(policy,b.max_bytes,0)?.checked_add(
        crate::native_program::value_bytes(request,b.max_bytes,0)?).ok_or("E_LIMIT: sung alignment source")?;
    b.reserve(basis.checked_mul(4).ok_or("E_LIMIT: sung alignment source index")?)?;
    b.charge(basis/8+1,c)?;
    let words=list(&request["units"])?;let score=list(&request["notes"])?;
    let max_steps=size(&policy["maximumTransitions"])?;let max_segments=size(&policy["maximumSegments"])?;
    if max_steps==0||max_segments==0||words.is_empty()||score.is_empty()||words.len()>max_segments||score.len()>size(&policy["maximumNotes"])?{
        return Err("E_BUDGET: complete sung alignment frontier".into());
    }
    let max_lead=size(&policy["maximumOnsetSamples"])?;let max_coda=size(&policy["maximumCodaSamples"])?;
    let allowed_no_nucleus=policy["allowConsonantalNotes"].as_bool().ok_or("E_TYPE: explicit consonantal note policy")?;
    let allow_rest_sustain=policy["allowRestSustain"].as_bool().ok_or("E_TYPE: explicit melisma across rest policy")?;
    let proposal_penalty=policy["unproposedPairPenalty"].as_u64().ok_or("E_TYPE: exact trained proposal prior penalty")? as u128;
    let mut rules=BTreeMap::new();
    for row in list(&policy["phones"])?{
        let id=size(&row["phone"])?;let min=size(&row["minimumSamples"])?;let preferred=size(&row["preferredSamples"])?;
        let max=row.get("maximumSamples").filter(|n|!n.is_null()).map(size).transpose()?;
        let weight=row["durationWeight"].as_u64().filter(|w|*w>0).ok_or("E_RANGE: positive exact sung duration priority")?as i128;
        let role=match text(&row["role"])?{"nucleus"=>Role::Nucleus,"onset"=>Role::Onset,"coda"=>Role::Coda,"flexible"=>Role::Flexible,
            _=>return Err("E_TYPE: owned sung phonetic role".into())};
        if id==0||min==0||preferred<min||max.is_some_and(|v|v<preferred)||rules.insert(id,(role,min,max,preferred,weight)).is_some(){
            return Err("E_SCOPE: distinct phones and consistent sourced sung duration bounds".into());
        }
    }
    let phones=words.iter().map(|row|{
        let start=size(&row["start"])?;let end=size(&row["end"])?;
        let &(role,min,max,preferred,weight)=rules.get(&size(&row["phone"])?).ok_or("E_SCOPE: no acquired sung phonetic role for this phone")?;
        if start>=end{return Err("E_SCOPE: sung pronunciation needs literal support".into());}
        Ok(Phone{start,end,role,min,max,preferred,weight})
    }).collect::<Result<Vec<_>>>()?;
    let mut previous_end=0;let mut ids=BTreeSet::new();
    let mut notes=Vec::new();
    for note in score {
        let id=text(&note["id"])?;let start=size(&note["startSample"])?;let end=size(&note["endSample"])?;
        let from=size(&note["text_start"])?;let to=size(&note["text_end"])?;
        if !ids.insert(id)||start<previous_end||end<=start||from>=to{
            return Err("E_SCOPE: actual note clock, identity and lyric bounds".into());
        }
        notes.push(Note{id,start,end,from,to});previous_end=end;
    }
    let mut proposals=BTreeSet::new();
    for row in list(&request["proposals"])?{
        b.charge(8,c)?;
        let phone=size(&row["phone_index"])?;let anchor=text(&row["note_id"])?;
        if phone<phones.len()&&ids.contains(anchor){proposals.insert((phone,anchor));}
    }
    let width=phones.len().checked_add(1).ok_or("E_LIMIT: sung alignment frontier")?;
    let slots=(width as u64).checked_mul(2*std::mem::size_of::<Vec<Path>>() as u64+16).ok_or("E_LIMIT: sung alignment frontier")?;
    b.reserve(slots)?;
    let mut frontier=(0..width).map(|_|Vec::<Path>::new()).collect::<Vec<_>>();
    b.reserve(256)?;frontier[0].push(Path{cost:0,segments:Vec::new(),bytes:256});
    let mut trans=0usize;
    for (nj,note) in notes.iter().enumerate() {
        let mut next=(0..width).map(|_|Vec::<Path>::new()).collect::<Vec<_>>();
        let has_next=nj+1<notes.len();
        for (start,alternatives) in frontier.iter().enumerate().take(phones.len()) {
            if alternatives.is_empty(){continue;}
            let mut nucleus=false;let mut penalty=0u128;
            for end in start..phones.len(){
                b.charge(20,c)?;
                let phone=phones[end];
                if phone.start.max(note.from)>=phone.end.min(note.to){break;}
                trans=trans.checked_add(1).ok_or("E_LIMIT: sung alignment frontier")?;
                if trans>max_steps{return Err("E_BUDGET: complete sung alignment needs more admitted transitions".into());}
                nucleus|=phone.role==Role::Nucleus;
                if !proposals.is_empty()&&!proposals.contains(&(end,note.id)){
                    penalty=penalty.checked_add(proposal_penalty).ok_or("E_LIMIT: exact sung proposal ranking")?;
                }
                if !nucleus&&!allowed_no_nucleus{continue;}
                let scratch=(end-start+1).checked_mul(std::mem::size_of::<usize>()).ok_or("E_LIMIT: sung allocation scratch")?as u64;
                b.reserve(scratch)?;
                let result=allocation(&phones[start..=end],note.end-note.start,max_lead,max_coda,b,c)?;
                if let Some((cost,durations))=result{
                    let cost=cost.checked_add(penalty).ok_or("E_LIMIT: exact musical alignment ranking")?;
                    for source in alternatives{
                        add_path(&mut next[end+1],source,&durations,start,nj,cost,max_segments,b,c)?;
                        if has_next&&phone.role==Role::Nucleus&&(notes[nj+1].start==note.end||allow_rest_sustain) {
                            add_path(&mut next[end],source,&durations,start,nj,cost,max_segments,b,c)?;
                        }
                    }
                }
                b.release(scratch);
            }
        }
        for states in frontier{for path in states{b.release(path.bytes);}}
        frontier=next;
    }
    let best=&frontier[phones.len()];
    let mut values=Vec::new();
    for path in best {
        b.reserve((path.segments.len()as u64).checked_mul(1792).ok_or("E_LIMIT: retained sung mapping")?)?;
        let mut scoped=path.segments.clone();
        let mut alignment=json!({"method":"exact-monotone-duration-optimization","policyRevision":revision,
            "exactBoundaries":true,"usedTrainedProposalPrior":!proposals.is_empty(),"exactCost":path.cost.to_string()});
        if let Some(edit)=request.get("releaseEdit").filter(|v|!v.is_null()){
            alignment["releaseRepair"]=resolve_release(edit,&mut scoped,&phones,&notes,max_lead,max_coda,b,c)?;
        }
        let segments=scoped.iter().map(|segment|json!({"phone_index":segment.phone,"note_id":notes[segment.note].id,
            "weight":segment.samples})).collect::<Vec<_>>();
        values.push(json!({"value":{"segments":segments,"alignment":alignment}}));
    }
    Ok(json!({"complete":true,"values":values,"state":if best.is_empty(){"no-admissible-scored-phonetic-alignment"}
        else if best.len()>1{"material-alignment-tie"}else{"grounded-scored-phonetic-alignment"},
        "tiedOptimumWitnessesCapped":best.len()>1,"transitions":trans,"independentAudibleAcceptance":false}))
}

#[cfg(test)]
mod future_acceptance {
    use super::*;
    fn policy()->Value{
        json!({"schema":"asterion.sung-phonetic-alignment/1","revision":"heldout-fixture:1","evidence":["analytic-phonology-fixture"],
            "maximumTransitions":100,"maximumSegments":8,"maximumNotes":4,"maximumOnsetSamples":20,"maximumCodaSamples":20,
            "allowConsonantalNotes":false,"allowRestSustain":false,"unproposedPairPenalty":1,
            "phones":[{"phone":1,"role":"onset","minimumSamples":5,"preferredSamples":10,"durationWeight":1},
                {"phone":2,"role":"nucleus","minimumSamples":20,"preferredSamples":90,"durationWeight":1},
                {"phone":3,"role":"coda","minimumSamples":5,"preferredSamples":10,"durationWeight":1}]})
    }
    fn score()->Value{
        json!({"units":[{"phone":1,"start":0,"end":1},{"phone":2,"start":1,"end":2},{"phone":3,"start":2,"end":3}],
            "notes":[{"id":"one","startSample":0,"endSample":100,"text_start":0,"text_end":3},
                {"id":"two","startSample":100,"endSample":200,"text_start":0,"text_end":3}],"proposals":[]})
    }
    #[test]
    fn exact_melisma_preserves_phone_coverage_anchors_onset_and_coda(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let got=align(&policy(),&score(),&mut b,&cancel).unwrap();
        assert_eq!(got["values"].as_array().unwrap().len(),1);
        assert_eq!(got["values"][0]["value"]["segments"],json!([
            {"phone_index":0,"note_id":"one","weight":10},{"phone_index":1,"note_id":"one","weight":90},
            {"phone_index":1,"note_id":"two","weight":90},{"phone_index":2,"note_id":"two","weight":10}]));
        let mut rested=score();rested["notes"][1]["startSample"]=json!(101);
        assert_eq!(align(&policy(),&rested,&mut b,&cancel).unwrap()["values"],json!([]));
        let mut unadmitted=policy();unadmitted["maximumTransitions"]=json!(1);
        assert!(align(&unadmitted,&score(),&mut b,&cancel).is_err());
    }
    #[test]
    fn convex_duration_solver_agrees_with_independent_integer_enumeration(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let a=Phone{start:0,end:1,role:Role::Onset,min:5,max:None,preferred:20,weight:1};
        let m=Phone{start:1,end:2,role:Role::Nucleus,min:10,max:None,preferred:20,weight:2};
        let (cost,durations)=allocation(&[a,m],45,24,24,&mut b,&cancel).unwrap().unwrap();
        let best=(5..=24).map(|a:usize|(a.abs_diff(20).pow(2)+2*(45-a).abs_diff(20).pow(2),a)).min().unwrap();
        assert_eq!(cost,best.0 as u128);
        assert_eq!(durations,vec![best.1,45-best.1]);
    }
}
