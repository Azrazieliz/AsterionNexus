//! Original generated singing form continuity. Retain only coarse register,
//! dynamic and effort statistics from our own authored plan, not any reference
//! score, melody, recording or phrase transcription. Candidate notes and
//! alignments always come unchanged from the admitted native decoders.
use crate::Result;
use serde_json::{json,Value};
use super::singing;
#[path="voice_original_music_memory.rs"]mod musical;
#[path="voice_original_relation_memory.rs"]mod relation;
pub(super) const POLICY:&str="asterion.voice-original-form-continuity/1";
pub(super) const CUMULATIVE_POLICY:&str="asterion.voice-original-form-continuity/2";
pub(super) const RELATIONAL_POLICY:&str="asterion.voice-original-form-continuity/3";
fn summary(score:&Value)->Result<[i64;4]>{
    let notes=score["notes"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: original vocal form notes")?;
    let (mut total,mut register,mut dynamic,mut effort)=(0.,0.,0.,0.);
    let bin=|n:&Value|->Result<f64>{
        let hz=n["frequency_hz"].as_f64().filter(|v|v.is_finite()&&*v>0.).ok_or("E_CLOCK: original vocal register")?;
        Ok(4.*libm::log2(hz/100.))
    };
    for n in notes{
        let d=n["duration"]["denominator"].as_u64().filter(|v|*v>0).ok_or("E_CLOCK: original note duration")?;
        let l=n["duration"]["numerator"].as_u64().filter(|v|*v>0).ok_or("E_CLOCK: original note duration")? as f64/d as f64;
        register+=l*bin(n)?;dynamic+=l*n["dynamics"].as_f64().filter(|v|v.is_finite()&&(0.0..=1.0).contains(v)).ok_or("E_TYPE: original vocal dynamics")?;
        effort+=l*n["effort"].as_f64().filter(|v|v.is_finite()&&(0.0..=1.0).contains(v)).ok_or("E_TYPE: original vocal effort")?;total+=l;
    }
    if !total.is_finite()||total<=0.{return Err("E_CLOCK: original vocal form extent".into())}
    Ok([(register/total).round()as i64,bin(notes.last().unwrap())?.round()as i64,
        (16.*dynamic/total).round()as i64,(16.*effort/total).round()as i64])
}
pub(super) struct Form<'a>{ordinal:u64,revision:&'a str,previous:Option<[i64;4]>,prior:Value,policy:&'static str,musical:Option<musical::Memory>,relational:Option<relation::Memory>}
impl<'a> Form<'a>{
    pub(super) fn open(request:&Value,revision:&'a str)->Result<Option<Self>>{
        let Some(row)=request.get("originalForm")else{return Ok(None)};
        let ordinal=row["ordinal"].as_u64().ok_or("E_CLOCK: original vocal form ordinal")?;
        let policy=match row["policy"].as_str(){Some(POLICY)=>POLICY,Some(CUMULATIVE_POLICY)=>CUMULATIVE_POLICY,Some(RELATIONAL_POLICY)=>RELATIONAL_POLICY,_=>return Err("E_SCOPE: original vocal form policy".into())};
        if row.as_object().is_none_or(|v|v.len()!=3){return Err("E_SCOPE: original vocal form policy fields".into())}
        let prior=row["previous"].clone();
        let previous=if ordinal==0{
            if !prior.is_null(){return Err("E_CLOCK: opening original vocal form has no prior".into())}None
        }else{
            let body=&prior["body"];
            if body["policy"]!=policy||body["revision"]!=revision||body["through"]!=ordinal||body.as_object().is_none_or(|v|v.len()!=if policy==RELATIONAL_POLICY{6}else if policy==CUMULATIVE_POLICY{5}else{4})||
                prior["digest"]!=crate::operative::digest("original-vocal-form",body)?{
                return Err("E_INTEGRITY: retained original vocal form".into())
            }
            let values=body["summary"].as_array().filter(|v|v.len()==4).ok_or("E_EVIDENCE: original vocal form summary")?;
            let mut s=[0i64;4];for(i,v)in values.iter().enumerate(){s[i]=v.as_i64().filter(|n|if i<2{(-40..=64).contains(n)}else{(0..=16).contains(n)}).ok_or("E_TYPE: original vocal form statistics")?;}
            Some(s)
        };
        let musical=if matches!(policy,CUMULATIVE_POLICY|RELATIONAL_POLICY){
            Some(if ordinal==0{musical::Memory::default()}else{musical::Memory::open(&prior["body"]["musical"],ordinal)?})
        }else{None};
        let relational=if policy==RELATIONAL_POLICY{
            Some(if ordinal==0{relation::Memory::default()}else{relation::Memory::open(&prior["body"]["relational"],ordinal)?})
        }else{None};
        Ok(Some(Self{ordinal,revision,previous,prior,policy,musical,relational}))
    }
    pub(super) fn rank(&self,rows:&[Value],text:&str,rate:usize,capacity:usize,maximum:usize)->Result<Vec<(usize,f64,f64)>>{
        let mut ranked=Vec::new();
        for(i,row)in rows.iter().enumerate(){
            let score=&row["value"];
            if singing::score(score,text,rate,capacity,maximum).is_err(){continue}
            let log=row["log_probability"].as_f64().filter(|v|v.is_finite()&&*v<=0.).ok_or("E_EVIDENCE: actual acquired original score probability")?;
            let tokens=row["tokens"].as_array().filter(|v|!v.is_empty()&&v.iter().all(|id|id.as_u64().is_some())).ok_or("E_EVIDENCE: actual acquired original score token count")?.len();
            let nll=-log/tokens as f64;let current=summary(score)?;
            let penalty=if let Some(previous)=self.previous{
                // Small transparent register/dynamics continuity prior over
                // alternatives. This is not learned confidence or human
                // musical evaluation, and does not impose a pitch ceiling.
                let first=score["notes"][0]["frequency_hz"].as_f64().unwrap();
                let first=(4.*libm::log2(first/100.)).round()as i64;
                0.06*((current[0]-previous[0]).abs() as f64/4.+(first-previous[1]).abs()as f64/4.)
                    +0.025*((current[2]-previous[2]).abs()+(current[3]-previous[3]).abs())as f64/16.
            }else{0.};
            let penalty=penalty+self.musical.as_ref().map(|m|m.penalty(score)).transpose()?.unwrap_or(0.)
                +self.relational.as_ref().map(|m|m.penalty(score)).transpose()?.unwrap_or(0.);
            ranked.push((i,nll,penalty));
        }
        ranked.sort_by(|a,z|(a.1+a.2).total_cmp(&(z.1+z.2)).then_with(||a.0.cmp(&z.0)));Ok(ranked)
    }
    pub(super) fn receipt(&self,score:&Value,rank:(usize,f64,f64),tried:usize)->Result<Value>{
        let mut body=json!({"policy":self.policy,"revision":self.revision,"through":self.ordinal.checked_add(1).ok_or("E_LIMIT: original vocal form ordinal")?,
            "summary":summary(score)?});
        if let Some(musical)=&self.musical{body["musical"]=musical.updated(score)?;}
        if let Some(relational)=&self.relational{body["relational"]=relational.updated(score)?;}
        let next=json!({"digest":crate::operative::digest("original-vocal-form",&body)?,"body":body});
        Ok(json!({"policy":self.policy,"ordinal":self.ordinal,"previous":self.prior,"next":next,
            "nativeScoreCandidate":rank.0,"meanTokenNll":rank.1,"continuityPrior":rank.2,"alignmentCandidatesTried":tried,
            "claimsIndependentMusicalQuality":false}))
    }
}
#[cfg(test)]mod tests{
    use super::*;
    fn candidate(hz:f64,log:f64)->Value{
        let note=json!({"id":"a","start":{"numerator":0,"denominator":1000},"duration":{"numerator":20,"denominator":1000},"frequency_hz":hz,
            "text_start":0,"text_end":1,"register":"generic","effort":0.5,"dynamics":0.5});
        json!({"value":{"kind":"singing","notes":[note]},"log_probability":log,"tokens":vec![1;100]})
    }
    #[test]fn original_prior_prefers_coherent_acquired_alternative_without_changing_any_note()->Result<()>{
        let r="b".repeat(64);let request=json!({"originalForm":{"policy":POLICY,"ordinal":0,"previous":null}});
        let opening=Form::open(&request,&r)?.unwrap();let source=candidate(200.,-10.);
        let first=opening.receipt(&source["value"],(0,0.1,0.),1)?;
        let req=json!({"originalForm":{"policy":POLICY,"ordinal":1,"previous":first["next"]}});
        let next=Form::open(&req,&r)?.unwrap();let alternatives=[candidate(800.,-9.),candidate(215.,-10.)];
        let ranked=next.rank(&alternatives,"a",16000,8,16000)?;assert_eq!(ranked[0].0,1);
        let receipt=next.receipt(&alternatives[1]["value"],ranked[0],2)?;
        assert_eq!(receipt["previous"],first["next"]);assert_eq!(receipt["next"]["body"]["through"],2);
        let mut tamper=req.clone();tamper["originalForm"]["previous"]["body"]["summary"][0]=json!(33);
        assert!(Form::open(&tamper,&r).is_err());Ok(())
    }
    #[test]fn cumulative_native_alternatives_use_actual_original_history_without_changing_score()->Result<()>{
        let r="c".repeat(64);let mut prior=Value::Null;
        let source=candidate(180.,-10.);
        for ordinal in 0..12{
            let form=Form::open(&json!({"originalForm":{"policy":CUMULATIVE_POLICY,"ordinal":ordinal,"previous":prior}}),&r)?.unwrap();
            prior=form.receipt(&source["value"],(0,0.1,0.),1)?["next"].clone();
        }
        let req=json!({"originalForm":{"policy":CUMULATIVE_POLICY,"ordinal":12,"previous":prior}});
        let form=Form::open(&req,&r)?.unwrap();
        // Both generic single-frequency alternatives have the same native
        // token likelihood; the aggregate own-score memory prefers coherent
        // pitch class without altering the candidate or its exact clock.
        let alternatives=[candidate(188.,-9.9),candidate(180.,-10.)];
        let exact=alternatives[1].clone();
        let ranked=form.rank(&alternatives,"a",16000,8,16000)?;assert_eq!(ranked[0].0,1);
        let receipt=form.receipt(&alternatives[1]["value"],ranked[0],1)?;
        assert_eq!(alternatives[1],exact);
        assert_eq!(receipt["next"]["body"]["musical"]["notes"],13);
        let mut tamper=req;tamper["originalForm"]["previous"]["body"]["musical"]["pitch"][0]=json!(1);
        assert!(Form::open(&tamper,&r).is_err());Ok(())
    }

    #[test]fn relational_form_preserves_prior_version_and_exact_reopened_original_candidates()->Result<()>{
        let r="d".repeat(64);let source=candidate(200.,-10.);
        let open=|policy:&str,n:u64,previous:Value|json!({"originalForm":{"policy":policy,"ordinal":n,"previous":previous}});
        let old=Form::open(&open(CUMULATIVE_POLICY,0,Value::Null),&r)?.unwrap();
        let historical=old.receipt(&source["value"],(0,0.1,0.),1)?;
        assert!(historical["next"]["body"].get("relational").is_none());
        assert!(Form::open(&open(CUMULATIVE_POLICY,1,historical["next"].clone()),&r)?.is_some());
        let new=Form::open(&open(RELATIONAL_POLICY,0,Value::Null),&r)?.unwrap();
        let ranked=new.rank(&[source.clone()],"a",16000,8,16000)?;
        let first=new.receipt(&source["value"],ranked[0],1)?;
        let retained=first["next"].clone();
        assert_eq!(retained["body"]["relational"]["through"],1);
        assert_eq!(retained["body"]["relational"]["events"],0);
        let reopened=Form::open(&open(RELATIONAL_POLICY,1,retained.clone()),&r)?.unwrap();
        let choices=[candidate(202.,-8.),candidate(500.,-8.)];
        let exact=choices.clone();
        let rank=reopened.rank(&choices,"a",16000,8,16000)?;
        assert_eq!(rank[0].0,0);assert_eq!(choices,exact);
        assert_eq!(reopened.receipt(&choices[0]["value"],rank[0],1)?["previous"],retained);
        let mut tampered=retained;tampered["body"]["relational"]["events"]=json!(99);
        assert!(Form::open(&open(RELATIONAL_POLICY,1,tampered),&r).is_err());Ok(())
    }

}
