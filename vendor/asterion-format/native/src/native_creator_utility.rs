//! An additional veto on measured downstream cases. The signed reviewer
//! owns the target and the gain threshold. The producer receives neither.
//! No measurement replaces the independent downstream utility witness.
use super::*;

const VERSION:&str="asterion.consumer-reference/1";
fn specification(plan:&Value)->Result<(&str,f64)>{
    let digest=operative::field(plan,"referenceDigest")?;
    Digest::from_str(digest)?;
    let gain=plan["minimumGain"].as_f64().filter(|n|(0.0..=1.0).contains(n)).ok_or("E_RANGE: consumer gain")?;
    if plan["schema"]!=VERSION||plan.as_object().is_none_or(|m|m.len()!=3){
        return Err("E_TYPE: exact downstream reference policy".into())
    }
    Ok((digest,gain))
}
pub(super) fn validate(plan:&Value)->Result<()>{specification(plan).map(|_|())}
pub(super) fn reference(scope:&Value,case:&Value,b:&mut Budget<'_>)->Result<()>{
    let Some(plan)=scope.get("outcomeMeasure")else{
        if case.get("outcomeReference").is_some(){return Err("E_SCOPE: outcome reference without prospective policy".into())}
        return Ok(())
    };
    let (digest,_)=specification(plan)?;
    let rows=&case["outcomeReference"];
    if operative::digest_metered("native-downstream-reference/1",rows,&mut |n|b.charge(n,0))?!=digest{
        return Err("E_STALE: consumer reference changed".into())
    }
    let rows=rows.as_array().filter(|r|!r.is_empty()&&(r.len()as u64)<=b.limits.memory_bytes/2048)
        .ok_or("E_RESOURCE: downstream reference extent")?;
    let mut paths=BTreeSet::new();
    for row in rows{
        let path=pointer(&row["path"])?;
        b.charge(path.len()as u64+64,0)?;
        if !paths.insert(path)||row["expected"].is_null(){return Err("E_TYPE: distinct labelled output paths".into())}
        let size=row.as_object().map_or(0,|obj|obj.len());
        match row["metric"].as_str(){
            Some("exact")if size==3=>{},
            Some("absolute")if size==4&&row["scale"].as_f64().is_some_and(|x|x.is_finite()&&x>0.)&&
                row["expected"].as_f64().is_some_and(f64::is_finite)=>{},
            Some("brier")if size==3&&row["expected"].is_boolean()=>{},
            _=>return Err("E_TYPE: invalid consumer reference metric or units".into())
        }
    }
    Ok(())
}
pub(super) fn observe(plan:&Value,case:&Value,actual:&Value,b:&mut Budget<'_>)->Result<Value>{
    let (digest,_)=specification(plan)?;
    let rows=case["outcomeReference"].as_array().ok_or("E_INTEGRITY: outcome reference missing")?;
    let mut errors=Vec::with_capacity(rows.len());
    for row in rows{
        b.charge(64+pointer(&row["path"])?.len()as u64,0)?;
        let observed=selected(actual,&row["path"])?;
        if observed.is_null(){return Err("E_INCOMPLETE: missing downstream reference observation".into())}
        let expected=&row["expected"];
        let error=match row["metric"].as_str(){
            Some("exact")=>{
                b.charge(crate::native_program::value_bytes(observed,b.limits.memory_bytes,0)?,0)?;
                if observed==expected{0.}else{1.}
            },
            Some("absolute")=>{
                let delta=(observed.as_f64().ok_or("E_TYPE: numeric downstream result")?-
                    expected.as_f64().ok_or("E_TYPE: numeric outcome")?).abs();
                let scale=row["scale"].as_f64().ok_or("E_RANGE: reference scale")?;
                if !delta.is_finite(){return Err("E_NUMERIC: consumer distance overflow".into())}
                // d/(d+s), with overflow-safe evaluation in both tails.
                if delta>scale{1./(1.+scale/delta)}else{let ratio=delta/scale;ratio/(1.+ratio)}
            },
            Some("brier")=>{
                let p=observed.as_f64().filter(|n|(0.0..=1.0).contains(n)).ok_or("E_RANGE: downstream probability")?;
                (p-if expected==true{1.}else{0.}).powi(2)
            },
            _=>return Err("E_TYPE: downstream metric".into())
        };
        errors.push(error);
    }
    Ok(json!({"referenceDigest":digest,"errors":errors}))
}

fn errors<'a>(row:&'a Value,digest:&str)->Result<&'a [Value]>{
    let result=&row["measuredOutcome"];
    if row["completed"]!=true||result["referenceDigest"]!=digest{return Err("E_INCOMPLETE: measured consumer output".into())}
    result["errors"].as_array().filter(|r|!r.is_empty()).map(Vec::as_slice).ok_or_else(||"E_INCOMPLETE: consumer loss vector".into())
}
pub(super) fn compare(scope:&Value,rows:&[Value])->Result<Value>{
    let (digest,minimum)=specification(&scope["outcomeMeasure"])?;
    let candidate=rows.iter().find(|r|r["variant"]=="candidate").ok_or("E_INCOMPLETE: candidate outcome")?;
    let next=errors(candidate,digest)?;
    let read=|v:&Value|v.as_f64().filter(|n|(0.0..=1.0).contains(n)).ok_or("E_RANGE: downstream loss");
    let mut regressions=0usize;let mut controls=0usize;let mut weakest=1f64;
    let mut absence=false;let mut predecessor=false;
    for control in rows.iter().filter(|r|r["variant"]!="candidate"){
        if control["operator"]!=candidate["operator"]||control["outsideInputDigest"]!=candidate["outsideInputDigest"]{
            return Err("E_INTEGRITY: unmatched downstream inputs".into())
        }
        let prior=errors(control,digest)?;
        if prior.len()!=next.len(){return Err("E_INTEGRITY: inconsistent measured outcomes".into())}
        let mut gain=0.;
        for (old,new) in prior.iter().zip(next){
            let delta=read(old)?-read(new)?;
            regressions+=usize::from(delta<0.);
            gain+=delta;
        }
        absence|=control["variant"]=="without";predecessor|=control["variant"]=="predecessor";
        controls+=1;weakest=weakest.min(gain/next.len()as f64);
    }
    if !absence||predecessor!=(!scope["predecessor"].is_null())||controls<2+usize::from(predecessor){
        return Err("E_INCOMPLETE: all consumer control arms required".into())
    }
    Ok(json!({"referenceDigest":digest,"observables":next.len(),"controls":controls,
        "regressions":regressions,"minimumGain":minimum,"weakestMeanGain":weakest,
        "meetsFloor":regressions==0&&weakest>=minimum,"independentAcceptance":false}))
}
