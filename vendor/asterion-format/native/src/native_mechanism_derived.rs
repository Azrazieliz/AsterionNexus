//! Bridge a retained signed program's STRUCTURED outputs into subsequent
//! scalar induction. A previous law may obtain a track by joining measured
//! rows or reconstructing a representation. Borrow that column to search;
//! bind the real producer once in every surviving program. No observation
//! value or private measurement name may become a runtime input.
use super::*;

const BINDING:&str="inducedObservationRows";

// The empty pointer is private to this borrowed array search. Original
// measurement paths must begin with '/', and a retained source has already
// passed exact input correspondence, lineage and pure expansion in reuse.
fn lower(template:&mut Value,b:&mut Budget<'_>,depth:u32)->Result<bool>{
    b.charge(1,0)?;
    if depth>b.limits.depth.min(96){return Err("E_LIMIT: cumulative numeric term depth".into())}
    if template["op"]=="const"{return Ok(false)}
    if template["op"]=="input"{
        if template["path"]!=""{return Ok(false)}
        *template=json!({"op":"var","name":BINDING});
        return Ok(true)
    }
    let mut used=false;
    match template{
        Value::Array(values)=>for child in values{used|=lower(child,b,depth+1)?;},
        Value::Object(map)=>for child in map.values_mut(){used|=lower(child,b,depth+1)?;},
        _=>{}
    }
    Ok(used)
}

pub(super) fn extend(beam:&mut Vec<Candidate>,basis:&[MeasuredStructural],context:&[MeasuredNumeric],
    out:&Field<'_>,target:&[f64],samples:&[Sample<'_>],b:&mut Budget<'_>)->Result<Value>{
    b.check()?;
    let cap=b.limits.memory_bytes/8;
    let n=samples.len()as u64;
    let mut held=0u64;
    let mut projections=Vec::new();
    let mut retained=Vec::new();
    let mut limited=false;
    let until=b.work+b.limits.work.saturating_sub(b.work)/3;
    let branches=b.branches+b.limits.branches.saturating_sub(b.branches)/3;
    for source in basis.iter().filter(|v|v.declaration["kind"]=="array"){
        if b.work>=until||b.branches>=branches||n.saturating_mul(128)>cap/4{
            limited=true;break
        }
        b.branch()?;b.charge(n*64+128,0)?;
        if source.values.len()!=samples.len(){
            return Err("E_INTEGRITY: derived observation roster changed".into())
        }
        let source_size=value_bytes(&source.expr,b.limits.memory_bytes,0)?;
        if source_size+32768>cap/2{limited=true;continue}
        let field=Field{path:"",kind:"array",semantic:operative::field(&source.declaration,"semanticType")?,
            unit:&source.declaration["unit"],tolerance:0.,row_ports:row_ports(&source.declaration,false)?,
            temporal:None,graph_search:None,row_laws:None};
        let views=samples.iter().zip(&source.values).map(|(s,v)|Sample{input:v,..*s}).collect::<Vec<_>>();
        let inputs=std::slice::from_ref(&field);
        // Keep the derived column borrowed. Only per-observation aggregate
        // summaries enter the bounded numerical search, not copies of rows.
        let (mut measured,report)=composition::aggregates(inputs,&views,b)?;
        let summaries=measured.len();
        // Direct scalar ports can modulate the reduced signal. Retained
        // input expressions here are exact current measurement paths, not
        // literal reproductions of either the source's or target's output.
        for value in context.iter().filter(|v|v.expr["op"]=="input"){
            let path=operative::field(&value.expr,"path")?;
            if !path.starts_with('/')||value.values.len()!=samples.len(){
                return Err("E_INTEGRITY: invalid scalar transfer context".into())
            }
            b.charge(n+64,0)?;
            measured.push(value.clone());
        }
        let (base,factors,pairs)=measured_terms(&measured,out.unit,&views,b)?;
        let (mut candidates,trials)=numeric_frontier(target,&views,&base,&factors,MAX_CANDIDATES,b)?;
        candidates.extend(joint_affine(target,&views,&base,b)?);
        if candidates.iter().all(|p|p.fit>out.tolerance){
            numeric_paths::extend(&mut candidates,inputs,out.unit,target,&views,out.tolerance,b)?;
        }
        if candidates.iter().all(|p|p.fit>out.tolerance){
            memory::extend(&mut candidates,inputs,out.unit,target,&views,out.tolerance,b)?;
        }
        let mut supported=0usize;
        for mut c in candidates.into_iter().filter(|p|p.fit<=out.tolerance){
            if !lower(&mut c.expr,b,0)?{continue}
            let extent=value_bytes(&c.expr,b.limits.memory_bytes,0)?.saturating_add(source_size+8192+n*8);
            if extent>cap.saturating_sub(held){limited=true;continue}
            b.charge(extent.div_ceil(16)+1,0)?;
            let body=json!({"op":"let","bindings":[{"name":BINDING,"value":source.expr}],"body":c.expr});
            check_discovered_term(&body,b,0)?;
            let exact=value_bytes(&body,b.limits.memory_bytes,0)?.saturating_add(n*8+256);
            if exact>cap.saturating_sub(held){limited=true;continue}
            held+=exact;
            supported+=1;
            offer(&mut retained,body,c.values,c.complexity+2,target,samples);
        }
        let digest=operative::digest_metered("native-reused-mechanism-term/1",&source.expr,&mut |w|b.charge(w,0))?;
        let witness=json!({"derivedTermDigest":digest,"scalarSummaries":summaries,
            "borrowedRows":report["borrowedRows"],"dimensionalPairs":pairs,
            "expressionTrials":trials,"supportedOnFit":supported});
        let bytes=value_bytes(&witness,b.limits.memory_bytes,0)?;
        if bytes>cap.saturating_sub(held){limited=true;break}
        held+=bytes;
        projections.push(witness);
    }
    if projections.is_empty()&&!limited{return Ok(Value::Null)}
    let count=retained.len();
    for c in retained{if !beam.iter().any(|v|v.expr==c.expr){beam.push(c)}}
    Ok(json!({"schema":"asterion.derived-numeric-observations/1","projections":projections,
        "retained":count,"boundedEarly":limited,"selectionLabelsUsedForFit":false,
        "replay":"bound-native-producer","independentlyQualified":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn source()->Result<Value>{
        let prior=json!({"op":"record","fields":{"exposures":{"op":"map","value":input("/raw"),
            "itemName":"signal","body":{"op":"record","fields":{"density":
                scaled_expression(json!({"op":"var","name":"signal"}),2.)}}}}});
        let native=json!({"payload":{"schema":"asterion.program/1","numericPolicy":"strict-reference-v1",
            "body":prior,"functions":{},"induction":{"schema":"asterion.induced-mechanism/1",
            "expandedBodyDigest":operative::digest("induced-expanded-body",&prior)?,
            "sourceWorkPartitions":{"original":false},"sourceRoots":["prior-source"],"searchScope":"prior",
            "measurementScope":{"inputs":[{"path":"/raw","kind":"array","semanticType":"raw-exposure","unit":"1"}],
            "outputs":[{"path":"/exposures","kind":"array","semanticType":"observed-series","unit":"1",
                "rowPorts":[{"path":"/density","kind":"number","semanticType":"density","unit":"density-units"}]}]}}}});
        Ok(json!({"epistemic":"retained-signed-native-source","rightsReceipt":"fixture",
            "native":native,"root":operative::digest("native-creator-evidence-record",&native)?}))
    }
    #[test]
    fn retained_rows_become_a_scalar_law_without_an_extra_runtime_argument()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:100_000_000,..Default::default()},&cancel);
        let ins=json!([{"path":"/fresh","kind":"array","semanticType":"raw-exposure","unit":"1"}]);
        let outs=json!([{"path":"/total","kind":"number","semanticType":"total","unit":"density-units","tolerance":1e-10}]);
        let inputs=fields(&ins,false)?;
        let outputs=fields(&outs,true)?;
        let pairs=(1..=12).map(|i|{
            let x=i*i%11;let y=i*7%13;
            (json!({"fresh":[x,y,i]}),json!({"total":2*(x+y+i)}))
        }).collect::<Vec<_>>();
        let samples=pairs.iter().enumerate().map(|(i,(x,y))|Sample{input:x,output:y,selection:i>=9,id:"o",root:"fresh"}).collect::<Vec<_>>();
        let prior=source()?;
        let (scalars,columns,lineage)=reuse::acquire(std::slice::from_ref(&prior),&inputs,&samples,&BTreeMap::new(),&mut b)?;
        assert!(scalars.is_empty());assert_eq!(columns.len(),1);
        assert_eq!(lineage["sources"][0]["inputCorrespondence"]["/raw"],"/fresh");
        let (term,witness,variable)=numeric_law_with_basis(&outputs[0],&inputs,&samples,&scalars,&columns,None,&mut b)?;
        assert!(variable);
        assert_eq!(term["op"],"let");
        assert_eq!(witness["aggregateBasis"]["derivedObservations"]["selectionLabelsUsedForFit"],false);
        let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":term});
        let actual=crate::native_program::execute(&program,&json!({"fresh":[3,11,0,9]}),&mut b,&mut |_,_,_,_|Err("no effects".into()))?;
        assert_eq!(numeric(&actual)?,46.);
        let (_,declined,receipt)=reuse::acquire(&[prior],&inputs,&samples,&BTreeMap::from([("original",true)]),&mut b)?;
        assert!(declined.is_empty());
        assert_eq!(receipt["unavailable"][0]["reason"],"prior-discovery-exposed-current-selection-lineage");
        Ok(())
    }
    #[test]
    fn private_projections_cannot_rewrite_literals_or_real_inputs()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancel);
        let mut tree=ar("add",vec![input("/x"),input(""),constant(input(""))]);
        assert!(lower(&mut tree,&mut b,0)?);
        assert_eq!(tree["args"][0],input("/x"));
        assert_eq!(tree["args"][1],json!({"op":"var","name":BINDING}));
        assert_eq!(tree["args"][2],constant(input("")));
        Ok(())
    }
}
