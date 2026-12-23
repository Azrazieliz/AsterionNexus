//! Discover response laws over ordered native records using only actual
//! typed ports. A path is a proposal about the declared order, not evidence
//! that two observations have the same identity or that motion is periodic.
use super::*;
use crate::native_program::row_path::{self,Method};

fn scale(method:Method,x:&RowPort<'_>,y:&RowPort<'_>,other:Option<&RowPort<'_>>,unit:&Value)->Result<Option<f64>>{
    if linear_unit(x.unit)?.is_none()||linear_unit(y.unit)?.is_none(){return Ok(None)}
    // A metric between coordinates requires the same physical scale.
    // Never combine mismatched units on a Euclidean track.
    if other.is_some_and(|z|z.unit!=y.unit){return Ok(None)}
    match method{
        Method::Integral=>dimensional_conversion(y.unit,Some((x.unit,false)),unit),
        Method::Mean|Method::Variation|Method::Travel|Method::Response|Method::Innovation|Method::Cascade=>dimensional_conversion(y.unit,None,unit),
        Method::Secant|Method::RmsRate=>dimensional_conversion(y.unit,Some((x.unit,true)),unit),
        Method::Turn=>dimensional_conversion(&json!("1"),None,unit),
        Method::Fan=>dimensional_conversion(y.unit,Some((y.unit,false)),unit),
    }
}
fn descriptor(p:&RowPort<'_>)->Value{json!({"path":p.path,"kind":p.kind})}

pub(super) fn extend(beam:&mut Vec<Candidate>,fields:&[Field<'_>],unit:&Value,
    target:&[f64],samples:&[Sample<'_>],tolerance:f64,b:&mut Budget<'_>)->Result<Value>{
    if !fields.iter().any(|f|f.kind=="array"&&f.row_ports.len()>=2)||linear_unit(unit)?.is_none(){
        return Ok(Value::Null)
    }
    let n=samples.len()as u64;
    let limit=b.work+b.limits.work.saturating_sub(b.work)/12;
    let branches=b.branches+b.limits.branches.saturating_sub(b.branches)/12;
    let room=b.limits.memory_bytes/32;
    let allow_fit=samples.iter().filter(|s|!s.selection).count()>=5;
    let (mut trials,mut undefined,mut affine,mut visited)=(0u64,0u64,0u64,0u64);
    let mut retained=Vec::new();let mut bounded=false;
    // Test both orientations of a signed turn or fan. Distance is symmetric.
    // Scan single-channel terms across the catalog before combining axes.
    'scan:for paired in [false,true]{
        for field in fields.iter().filter(|f|f.kind=="array"){
            let mut count=0u64;
            for s in samples{
                b.charge(1,0)?;
                let rows=typed(s.input,field)?.as_array().ok_or("E_TYPE: observed path records")?;
                count=count.checked_add(rows.len()as u64+2).ok_or("E_LIMIT: observed sample intervals")?;
            }
            let ports=field.row_ports.iter().filter(|p|matches!(p.kind,"number"|"integer")&&!p.path.is_empty()).collect::<Vec<_>>();
            for x in &ports{
                for (i,&y)in ports.iter().enumerate(){
                    if y.path==x.path{continue}
                    for z in 0..(if paired{ports.len()}else{1}){
                        let other=if paired{
                            if ports[z].path==x.path||ports[z].path==y.path{continue}
                            Some(ports[z])
                        }else{None};
                        let methods=if paired{&row_path::PAIRED[..]}else{&row_path::SINGLE[..]};
                        for &method in methods{
                            if method==Method::Travel&&z<i{continue}
                            if b.work.saturating_add(256)>limit||b.branches>=branches{bounded=true;break 'scan}
                            b.branch()?;b.charge(128,0)?;visited+=1;
                            let Some(factor)=scale(method,x,y,other,unit)?else{continue};
                            let mut term=json!({"op":"statistics.row-path","value":input(field.path),
                                "axis":descriptor(x),"signal":descriptor(y),"method":method.name()});
                            if let Some(z)=other{term["other"]=descriptor(z);}
                            let work=row_path::work(&term,count)?.saturating_add(8192+128*n);
                            let size=value_bytes(&term,b.limits.memory_bytes,0)?.saturating_add(32768+8*n);
                            if work>limit.saturating_sub(b.work)||size>room/(BEAM as u64+3){
                                bounded=true;continue
                            }
                            b.charge(8192+128*n,0)?;trials+=1;
                            let values=samples.iter().map(|s|{
                                let rows=typed(s.input,field)?.as_array().ok_or("E_TYPE: observed path records")?;
                                Ok(factor*row_path::measure(&term,rows,b)?.unwrap_or(f64::NAN))
                            }).collect::<Result<Vec<_>>>()?;
                            if values.iter().zip(samples).any(|(v,s)|!s.selection&&!v.is_finite()){
                                undefined+=1;continue
                            }
                            let expr=scaled_expression(term,factor);
                            if error(&values,target,samples,false)<=tolerance{
                                check_discovered_term(&expr,b,0)?;
                                offer(&mut retained,expr,values,4,target,samples);
                            }else if allow_fit{
                                // Response gain is dimensionless, bias is in
                                // the declared outcome unit. Never optimize
                                // either coefficient against selection rows.
                                let Some((gain,bias))=regression(&values,target,samples)else{continue};
                                if gain==0.{continue}
                                let fitted=values.iter().map(|x|gain*x+bias).collect::<Vec<_>>();
                                if error(&fitted,target,samples,false)>tolerance{continue}
                                let body=ar("add",vec![scaled_expression(expr,gain),constant(json!(bias))]);
                                check_discovered_term(&body,b,0)?;
                                offer(&mut retained,body,fitted,8,target,samples);affine+=1;
                            }
                        }
                    }
                }
            }
        }
    }
    let survivors=retained.len();
    for proposal in retained{
        if !beam.iter().any(|c|c.expr==proposal.expr){beam.push(proposal);}
    }
    Ok(json!({"typedCandidatesVisited":visited,"measuredAttempts":trials,"undefinedOnFit":undefined,
        "fittedGainAndBias":affine,"fitSurvivors":survivors,"boundedEarly":bounded,
        "sourceOrder":"declared-strictly-increasing-coordinate","fabricatedIntervals":false,
        "selectionLabelsUsedForFit":false,"identityCorrespondenceAssumed":false,"independentlyQualified":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn typed_interval_integration_converts_units_and_unseen_path_replays()->Result<()>{
        let duration=json!({"dimensions":{"time":1},"scale":{"numerator":1,"denominator":1000},"offset":{"numerator":0,"denominator":1}});
        let velocity=json!({"dimensions":{"time":-1,"length":1},"scale":{"numerator":1,"denominator":1},"offset":{"numerator":0,"denominator":1}});
        let length=json!({"dimensions":{"length":1},"scale":{"numerator":1,"denominator":1},"offset":{"numerator":0,"denominator":1}});
        let declaration=json!([{"path":"/curve","kind":"array","semanticType":"ordered-measurements","unit":"1",
            "rowPorts":[{"path":"/t","kind":"number","semanticType":"sample-time","unit":duration},
                {"path":"/speed","kind":"number","semanticType":"velocity","unit":velocity}]}]);
        let fields=fields(&declaration,false)?;
        let records=(1..=9).map(|n|json!({"curve":[{"t":0,"speed":2},{"t":n*100,"speed":4},{"t":n*100+400,"speed":-1}]})).collect::<Vec<_>>();
        let samples=records.iter().enumerate().map(|(i,r)|Sample{input:r,output:r,selection:i>=7,id:"observed",root:"source"}).collect::<Vec<_>>();
        let target=(1..=9).map(|n|n as f64*0.3+0.6).collect::<Vec<_>>();
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:100_000_000,..Default::default()},&cancel);
        let mut beam=Vec::new();
        let report=extend(&mut beam,&fields,&length,&target,&samples,1e-9,&mut b)?;
        assert_eq!(report["selectionLabelsUsedForFit"],false);
        let exact=beam.iter().find(|p|p.complexity==4&&error(&p.values,&target,&samples,true)<1e-9).ok_or("missing supported dimensional integral")?;
        let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":exact.expr});
        let actual=crate::native_program::execute(&program,&json!({"curve":[{"t":-200,"speed":1},{"t":400,"speed":2}]}),&mut b,&mut |_,_,_,_|Err("no native effects".into()))?;
        assert!((numeric(&actual)?-0.9).abs()<1e-9);
        let mut changed=target.clone();changed[8]+=2.;
        let mut alternate=Vec::new();
        extend(&mut alternate,&fields,&length,&changed,&samples,1e-9,&mut b)?;
        assert!(alternate.iter().any(|p|p.expr==exact.expr&&error(&p.values,&changed,&samples,true)>1.9));
        Ok(())
    }
}
