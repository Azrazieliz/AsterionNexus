//! Fit weighted, reusable pronunciation edges from source-bound alignments.
//! Deduplicate work votes and measure on wholly separate literal utterances.
use super::*;
use crate::operative;

struct Learned {
    edge:Value,
    roots:BTreeSet<String>,
    works:BTreeSet<String>,
    condition_key:String,
}

pub(crate) fn fit(model:&Value,observations:&Value,policy:&Value,budget:&mut Budget,cancel:&AtomicBool)->Result<Value>{
    if model["schema"]!="asterion.pronunciation-fit/1"{return Err("E_TYPE: lexical acquisition profile".into());}
    let locale=text(&model["locale"])?;
    let phonetic=&policy["latticePolicy"];
    let max_edges=extent(&phonetic["maximumEdges"])?;
    let max_units=extent(&policy["maximumUnits"])?;
    let min_support=extent(&policy["minimumDistinctFitWorks"])?;
    let required=extent(&policy["minimumSelectionWorks"])?;
    let scale=policy["costScale"].as_u64().filter(|n|*n>0).ok_or("E_RANGE: pronunciation cost scale")?;
    let minimum=policy["minimumExactPermille"].as_u64().filter(|n|*n<=1000).ok_or("E_RANGE: pronunciation selection threshold")?;
    let samples=rows(observations)?;
    if min_support==0||required==0||max_edges==0||max_units==0||samples.len()>extent(&policy["maximumObservations"])?{
        return Err("E_BUDGET: pronunciation acquisition population and support".into());
    }
    let capture_bytes=crate::native_program::value_bytes(observations,budget.max_bytes,0)?;
    let model_bytes=crate::native_program::value_bytes(model,budget.max_bytes,0)?;
    budget.reserve(capture_bytes.checked_mul(10).and_then(|n|n.checked_add(model_bytes.checked_mul(4)?))
        .and_then(|n|n.checked_add(bytes(samples.len(),4096).ok()?)).ok_or("E_LIMIT: pronunciation observations and fitted model")?)?;
    budget.charge(capture_bytes/8+model_bytes/8+1,cancel)?;
    let mut inventory=BTreeSet::new();
    for phone in rows(&model["phones"])?{
        if !inventory.insert(phone.as_u64().filter(|p|*p>0).ok_or("E_TYPE: admitted phone identity")?){
            return Err("E_IDENTITY: duplicate admitted phone identity".into());
        }
    }
    if inventory.is_empty(){return Err("E_TYPE: acquired locale has no usable phone inventory".into());}
    let mut identities=BTreeSet::new();
    let mut partitions=BTreeMap::<&str,&str>::new();
    let mut originals=BTreeMap::<&str,&str>::new();
    let mut cases=Vec::new();
    let mut fits=BTreeMap::<String,Learned>::new();
    for row in samples{
        budget.charge(32,cancel)?;
        let id=text(&row["id"])?;let root=text(&row["sourceRoot"])?;
        let work=text(&row["sourceWork"])?;let digest=text(&row["sourceSha256"])?;
        let partition=text(&row["partition"])?;
        if row["locale"]!=locale||!identities.insert(id)||!["fit","selection"].contains(&partition)||
            !digest.bytes().all(|c|c.is_ascii_hexdigit())||digest.len()!=64||
            partitions.insert(work,partition).is_some_and(|prior|prior!=partition)||
            originals.insert(digest,partition).is_some_and(|prior|prior!=partition){
            return Err("E_EVIDENCE: duplicate lexical identity, unsupported locale or cross-partition work/source leakage".into());
        }
        if let Some(media)=row.get("audioSourceSha256").filter(|v|!v.is_null()){
            let media=text(media)?;
            if media.len()!=64||!media.bytes().all(|c|c.is_ascii_hexdigit())||
                originals.insert(media,partition).is_some_and(|prior|prior!=partition){
                return Err("E_EVIDENCE: repeated actual recording crossed pronunciation fit and independent selection".into());
            }
        }
        let surface=text(&row["surface"])?;
        if surface.chars().count()>extent(&phonetic["maximumScalars"])?||rows(&row["units"])?.len()>max_units{
            return Err("E_BUDGET: actual pronunciation alignment extent".into());
        }
        if partition=="selection"{
            let target=json!({"id":id,"surface":surface,"scope":"grapheme","cost":0,
                "evidence":[root],"units":row["units"]});
            edge(&target,&inventory)?;
            cases.push(row);continue;
        }
        let scope=text(&row["scope"])?;
        let mut candidate=json!({"id":id,"surface":surface,"scope":scope,"cost":0,"evidence":[root],"units":row["units"]});
        for field in ["conditions","silenceKind"]{
            if let Some(value)=row.get(field){candidate[field]=value.clone();}
        }
        edge(&candidate,&inventory)?;
        let cond=json!({"surface":surface,"scope":scope,"conditions":candidate["conditions"]});
        let condition_key=operative::digest("pronunciation-lexical-context",&cond)?;
        let key=operative::digest("pronunciation-lexical-route",&json!({
            "context":cond,"units":candidate["units"],"silenceKind":candidate["silenceKind"]}))?;
        let entry=fits.entry(key).or_insert_with(||Learned{edge:candidate,works:BTreeSet::new(),roots:BTreeSet::new(),condition_key});
        entry.works.insert(work.to_owned());entry.roots.insert(root.to_owned());
    }
    let mut totals=BTreeMap::<String,u64>::new();
    for fit in fits.values(){
        budget.charge(8,cancel)?;
        let n=totals.entry(fit.condition_key.clone()).or_default();
        *n=n.checked_add(fit.works.len()as u64).ok_or("E_LIMIT: lexical work support")?;
    }
    let mut fitted_rows=Vec::new();let mut unsupported=0usize;
    for (key,mut fit) in fits{
        budget.charge(16,cancel)?;
        if fit.works.len()<min_support{unsupported+=1;continue;}
        if fitted_rows.len()==max_edges{return Err("E_BUDGET: complete fitted lexical route population".into());}
        let total=*totals.get(&fit.condition_key).ok_or("E_INTEGRITY: fitted lexical population")?;
        let votes=fit.works.len()as u64;
        let cost=scale.checked_mul(total-votes).ok_or("E_LIMIT: finite fitted pronunciation cost")?.div_ceil(votes+1);
        fit.edge["id"]=json!(key);fit.edge["evidence"]=json!(fit.roots);fit.edge["cost"]=json!(cost);
        fitted_rows.push(fit.edge);
    }
    let mut lattice=json!({"schema":"asterion.pronunciation-lattice/1","locale":locale,"phones":inventory,"rows":fitted_rows});
    lattice["revision"]=json!(operative::digest("acquired-pronunciation-lattice",&lattice)?);
    let mut outcomes=BTreeMap::<&str,(u64,u64)>::new();
    if !fitted_rows.is_empty(){
        for row in cases{
            let request=json!({"text":row["surface"],"locale":locale,"context":row.get("context").cloned().unwrap_or(json!([]))});
            let max=budget.max_bytes.saturating_sub(budget.live_bytes);
            let mut workspace=Budget::new(max,budget.max_work.saturating_sub(budget.work));
            let resolution=resolve(&lattice,&request,phonetic,&mut workspace,cancel);
            budget.charge(workspace.work,cancel)?;
            budget.reserve(workspace.peak_bytes)?;budget.release(workspace.peak_bytes);
            let resolution=resolution?;
            let candidates=rows(&resolution["values"])?;
            let mut exact=false;
            if resolution["complete"]==true&&candidates.len()==1{
                let expected=rows(&row["units"])?;
                let actual=rows(&candidates[0]["value"]["units"])?;
                budget.charge(expected.len()as u64*24+1,cancel)?;
                exact=expected.len()==actual.len()&&expected.iter().zip(actual).all(|(want,got)|
                    ["phone","start","end","boundary"].iter().all(|key|want[*key]==got[*key])&&
                    got["stress"].as_f64()==want["stressMilli"].as_u64().map(|n|n as f64/1000.));
            }
            let scope=outcomes.entry(text(&row["sourceWork"])?).or_default();
            scope.0+=u64::from(exact);scope.1+=1;
        }
    }
    // Every independent work must satisfy the frozen floor. Duplicated
    // easy rows in another recording cannot outvote a failed work.
    let valid=outcomes.len()>=required&&outcomes.values().all(|(good,n)|*good as u128*1000>=*n as u128*minimum as u128);
    let value=valid.then(||json!({"model":lattice,"policy":phonetic}));
    Ok(json!({"state":if valid{"fitted"}else{"underconstrained"},"lattice":value,"locale":locale,
        "selectionWorks":outcomes,"unsupportedRoutes":unsupported,
        "assessment":"independent literal phone-order, span, stress and boundary selection; acoustic intelligibility pending"}))
}

#[cfg(test)]
mod deferred{
    use super::*;
    fn unit(phone:u64,start:u64)->Value{json!({"phone":phone,"start":start,"end":start+1,"stressMilli":500,"boundary":"syllable"})}
    fn row(identity:&str,work:&str,digest:char,literal:&str,partition:&str,units:Vec<Value>)->Value{
        json!({"id":identity,"sourceRoot":identity,"sourceWork":work,"sourceSha256":digest.to_string().repeat(64),
            "locale":"fixture","partition":partition,"surface":literal,"scope":"grapheme","units":units})
    }

    #[test]
    fn held_out_literal_composes_fitted_routes_without_source_work_leakage()->Result<()>{
        let absent=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1_000_000);
        let model=json!({"schema":"asterion.pronunciation-fit/1","locale":"fixture","phones":[1,2]});
        let limits=json!({"maximumObservations":8,"maximumUnits":8,"minimumDistinctFitWorks":1,
            "minimumSelectionWorks":1,"minimumExactPermille":1000,"costScale":30,
            "latticePolicy":{"maximumEdges":8,"maximumScalars":32,"maximumTransitions":64,"maximumAlternatives":4,"ambiguityCost":0}});
        let mut observations=json!([row("fit-a","work-a",'a',"a","fit",vec![unit(1,0)]),
            row("fit-b","work-b",'b',"b","fit",vec![unit(2,0)]),
            row("unseen","work-c",'c',"ba","selection",vec![unit(2,0),unit(1,1)])]);
        let report=fit(&model,&observations,&limits,&mut b,&absent)?;
        assert_eq!(report["state"],"fitted");
        assert_eq!(report["selectionWorks"]["work-c"],json!([1,1]));
        observations[2]["sourceWork"]=json!("work-b");
        assert!(fit(&model,&observations,&limits,&mut Budget::new(1<<24,1_000_000),&absent).is_err());
        Ok(())
    }
}
