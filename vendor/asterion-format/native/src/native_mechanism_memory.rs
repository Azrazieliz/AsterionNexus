//! E09 induction of a fading response to irregular ordered observations.
//! The scale is in the declared coordinate, not in rows. Predictors use
//! the actual native reduction, including both stages of a cascade. The
//! fit partition alone determines search range, gain, bias and scale.
use super::*;
use crate::native_program::row_path;

#[derive(Clone,Copy)]
struct Fit{
    scale:f64,gain:f64,bias:f64,loss:f64,maximum:f64,
}
struct Search{
    work:u64,branches:u64,attempts:u64,limited:bool,controls:u64,
}
impl Search{
    fn allow(&mut self,cost:u64,b:&mut Budget<'_>)->Result<bool>{
        b.check()?;
        if self.limited||b.branches>=self.branches||cost>=self.work.saturating_sub(b.work){
            self.limited=true;
            return Ok(false)
        }
        b.branch()?;
        Ok(true)
    }
}
struct Data<'a,'r>{
    histories:&'a[&'r[Value]],samples:&'a[Sample<'r>],target:&'a[f64],
    factor:f64,normalizer:f64,tolerance:f64,
    fit_rows:u64,all_rows:u64,
}

impl Data<'_,'_>{
    // Refit both nuisance parameters for every control. A distinguishable
    // law must explain more than a scaled endpoint or initial condition.
    fn fit(&self,x:&[f64],scale:f64)->Option<Fit>{
        let (gain,bias)=regression(x,self.target,self.samples)?;
        if gain==0.{return None}
        let (mut loss,mut maximum)=(0.,0f64);
        for ((&v,&y),s) in x.iter().zip(self.target).zip(self.samples){
            if s.selection{continue}
            let residual=gain*v+bias-y;
            if !residual.is_finite(){return None}
            maximum=maximum.max(residual.abs());
            let scaled=residual/self.normalizer;
            loss+=scaled*scaled;
        }
        loss.is_finite().then_some(Fit{scale,gain,bias,loss,maximum})
    }
    fn trial(&self,term:&mut Value,position:f64,search:&mut Search,b:&mut Budget<'_>)->Result<Option<Fit>>{
        let scale=libm::exp(position);
        if !scale.is_finite()||scale<=0.{return Ok(None)}
        term["memoryScale"]=json!(scale);
        let overhead=512+96*self.samples.len()as u64;
        if !search.allow(row_path::work(term,self.fit_rows)?.saturating_add(overhead),b)?{return Ok(None)}
        b.charge(overhead,0)?;
        search.attempts+=1;
        let mut x=Vec::with_capacity(self.samples.len());
        for (history,s) in self.histories.iter().zip(self.samples){
            if s.selection{x.push(f64::NAN);continue}
            let Some(v)=row_path::measure(term,history,b)?else{return Ok(None)};
            x.push(self.factor*v);
        }
        Ok(self.fit(&x,scale))
    }
    fn discover(&self,term:&mut Value,low:f64,high:f64,search:&mut Search,b:&mut Budget<'_>)->Result<Option<(Fit,[f64;2])>>{
        // A log grid spans all observed interval scales. Refine within
        // the best interior basin only; a boundary optimum is unresolved.
        let steps=libm::ceil((high-low)*4./std::f64::consts::LN_2).max(4.)as usize;
        let dx=(high-low)/steps as f64;
        let mut best:Option<Fit>=None;
        let mut consider=|x:f64,search:&mut Search,b:&mut Budget<'_>|->Result<f64>{
            let Some(candidate)=self.trial(term,x,search,b)?else{return Ok(f64::INFINITY)};
            if best.is_none_or(|old|candidate.loss<old.loss){best=Some(candidate)}
            Ok(candidate.loss)
        };
        let mut center=0;
        let mut least=f64::INFINITY;
        for i in 0..=steps{
            let loss=consider(low+i as f64*dx,search,b)?;
            if search.limited{return Ok(None)}
            if loss<least{least=loss;center=i;}
        }
        if center==0||center==steps{return Ok(None)}
        let mut left=low+(center-1)as f64*dx;
        let mut right=low+(center+1)as f64*dx;
        let k=(libm::sqrt(5.)-1.)*0.5;
        let mut a=right-k*(right-left);
        let mut z=left+k*(right-left);
        let mut va=consider(a,search,b)?;
        let mut vz=consider(z,search,b)?;
        for _ in 0..2*f64::MANTISSA_DIGITS{
            if search.limited||!(left<a&&a<z&&z<right){break}
            if va<=vz{
                right=z;z=a;vz=va;a=right-k*(right-left);va=consider(a,search,b)?;
            }else{
                left=a;a=z;va=vz;z=left+k*(right-left);vz=consider(z,search,b)?;
            }
        }
        let Some(best)=best else{return Ok(None)};
        if search.limited||best.maximum>self.tolerance{return Ok(None)}
        let mut margins=[0.;2];
        for (slot,change) in margins.iter_mut().zip([-std::f64::consts::LN_2,std::f64::consts::LN_2]){
            let Some(control)=self.trial(term,libm::log(best.scale)+change,search,b)?else{return Ok(None)};
            *slot=control.maximum;
            if control.maximum<=self.tolerance||control.loss<=best.loss{
                search.controls+=1;
                return Ok(None)
            }
        }
        Ok(Some((best,margins)))
    }
}

pub(super) fn extend(beam:&mut Vec<Candidate>,fields:&[Field<'_>],unit:&Value,
    target:&[f64],samples:&[Sample<'_>],tolerance:f64,b:&mut Budget<'_>)->Result<Value>{
    b.check()?;
    let n=samples.len()as u64;
    let share=b.limits.memory_bytes/32;
    if n<8||share<196608*(BEAM as u64+1)+256*n||linear_unit(unit)?.is_none(){return Ok(Value::Null)}
    b.charge(32*n,0)?;
    let fit=samples.iter().filter(|s|!s.selection).count();
    if fit<6||samples.len()-fit<2{return Ok(Value::Null)}
    let (mut low,mut high)=(f64::INFINITY,f64::NEG_INFINITY);
    for (&y,s)in target.iter().zip(samples){
        if !s.selection{low=low.min(y);high=high.max(y)}
    }
    let normalizer=low.abs().max(high.abs());
    if !normalizer.is_finite()||high-low<=2.*tolerance{return Ok(Value::Null)}
    let mut search=Search{work:b.work+b.limits.work.saturating_sub(b.work)/5,
        branches:b.branches+b.limits.branches.saturating_sub(b.branches)/5,
        attempts:0,limited:false,controls:0};
    let mut retained=Vec::new();
    let mut receipts=Vec::new();
    let mut excluded=0u64;
    'scan:for field in fields.iter().filter(|f|f.kind=="array"&&f.row_ports.len()>=2){
        if !search.allow(64*n,b)?{break}
        b.charge(64*n,0)?;
        let mut fit_rows=0u64;
        let mut all_rows=0u64;
        let mut histories=Vec::with_capacity(samples.len());
        for s in samples{
            let rows=typed(s.input,field)?.as_array().ok_or("E_TYPE: ordered observation histories")?;
            let cost=rows.len()as u64+2;
            if !s.selection{fit_rows=fit_rows.checked_add(cost).ok_or("E_LIMIT: fitted histories")?;}
            all_rows=all_rows.checked_add(cost).ok_or("E_LIMIT: ordered histories")?;
            histories.push(rows.as_slice());
        }
        let ports=field.row_ports.iter().filter(|p|matches!(p.kind,"number"|"integer")&&!p.path.is_empty()).collect::<Vec<_>>();
        'axis:for axis in &ports{
            let review=fit_rows.saturating_mul(64+axis.path.len()as u64);
            if !search.allow(review,b)?{break 'scan}
            b.charge(review,0)?;
            if linear_unit(axis.unit)?.is_none(){continue}
            let (mut gap,mut span)=(f64::INFINITY,0f64);
            for (history,s) in histories.iter().zip(samples){
                if s.selection{continue}
                if history.len()<2{excluded+=1;continue 'axis}
                let Ok(start)=numeric(port_value(&history[0],axis)?)else{continue 'axis};
                let mut last=start;
                for (i,row)in history[1..].iter().enumerate(){
                    if i%128==0{b.check()?}
                    let Ok(t)=numeric(port_value(row,axis)?)else{continue 'axis};
                    let delta=t-last;
                    if delta<=0.||!delta.is_finite(){excluded+=1;continue 'axis}
                    gap=gap.min(delta);last=t;
                }
                span=span.max(last-start);
            }
            if !gap.is_finite()||!span.is_finite()||span<=0.{continue}
            let lower=libm::log(gap)-2.*std::f64::consts::LN_2;
            let upper=libm::log(span)+2.*std::f64::consts::LN_2;
            'signal:for signal in &ports{
                if signal.path==axis.path||linear_unit(signal.unit)?.is_none(){continue}
                let Some(factor)=dimensional_conversion(signal.unit,None,unit)?else{continue};
                let data=Data{histories:&histories,samples,target,factor,normalizer,tolerance,fit_rows,all_rows};
                let review=n*(512+2*signal.path.len()as u64);
                if !search.allow(review,b)?{break 'scan}
                b.charge(review,0)?;
                let mut first=Vec::with_capacity(samples.len());
                let mut last=Vec::with_capacity(samples.len());
                let mut dynamic=0;
                for (history,s) in histories.iter().zip(samples){
                    if s.selection{first.push(f64::NAN);last.push(f64::NAN);continue}
                    let Ok(a)=numeric(port_value(&history[0],signal)?)else{continue 'signal};
                    let Ok(z)=numeric(port_value(&history[history.len()-1],signal)?)else{continue 'signal};
                    first.push(factor*a);last.push(factor*z);
                    if history.len()>=3{dynamic+=1}
                }
                if dynamic<3{excluded+=1;continue}
                if [&first,&last].iter().any(|x|data.fit(x,0.).is_some_and(|p|p.maximum<=tolerance)){
                    search.controls+=1;continue
                }
                for method in row_path::MEMORY{
                    let mut term=json!({"op":"statistics.row-path","method":method.name(),"value":input(field.path),
                        "axis":{"path":axis.path,"kind":axis.kind},"signal":{"path":signal.path,"kind":signal.kind},"memoryScale":1.});
                    let Some((best,controls))=data.discover(&mut term,lower,upper,&mut search,b)?else{
                        if search.limited{break 'scan}
                        continue
                    };
                    term["memoryScale"]=json!(best.scale);
                    let overhead=32768+128*n;
                    if !search.allow(row_path::work(&term,data.all_rows)?.saturating_add(overhead),b)?{break 'scan}
                    b.charge(overhead,0)?;
                    let mut values=Vec::with_capacity(samples.len());
                    for history in &histories{
                        let value=row_path::measure(&term,history,b)?.unwrap_or(f64::NAN);
                        values.push(best.gain*(factor*value)+best.bias);
                    }
                    let body=ar("add",vec![scaled_expression(scaled_expression(term,factor),best.gain),constant(json!(best.bias))]);
                    check_discovered_term(&body,b,0)?;
                    let digest=operative::digest_metered("asterion.mechanism.ordered-response/1",&body,&mut |n|b.charge(n,0))?;
                    if receipts.len()<BEAM{
                        receipts.push(json!({"expressionSha256":digest,"method":method.name(),
                            "scaleInSourceUnits":best.scale,"minimumGap":gap,"maximumSpan":span,
                            "gain":best.gain,"biasInOutputUnits":best.bias,"refitHalfAndDoubleScaleMaximumErrors":controls}));
                    }
                    offer(&mut retained,body,values,if method==row_path::Method::Cascade{12}else{10},target,samples);
                }
            }
        }
    }
    let count=retained.len();
    for c in retained{if !beam.iter().any(|v|v.expr==c.expr){beam.push(c)}}
    Ok(json!({"attempts":search.attempts,"unsupportedHistories":excluded,"controlRejections":search.controls,
        "firstFits":receipts,"retained":count,"boundedEarly":search.limited,"endStamped":true,
        "selectionLabelsUsedForFit":false,"causalityEstablished":false,"independentlyQualified":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;

    fn history(i:usize)->Value{
        let mut rows=Vec::new();
        let mut t=1000.+i as f64;
        for j in 0..3+i%5{
            t+=0.1+((i*3+j*5)%9)as f64*0.17;
            let v=((i+3)*(j+7)%17)as f64-6.;
            rows.push(json!({"t":t,"v":v}));
        }
        json!({"track":rows})
    }
    fn observed(record:&Value,method:row_path::Method)->f64{
        let rows=record["track"].as_array().unwrap();
        let mut state=rows[0]["v"].as_f64().unwrap();
        let mut cascade=state;
        for pair in rows.windows(2){
            let interval=pair[1]["t"].as_f64().unwrap()-pair[0]["t"].as_f64().unwrap();
            let remaining=libm::exp(-interval/1.125);
            state=remaining*state+(1.-remaining)*pair[1]["v"].as_f64().unwrap();
            cascade=remaining*cascade+(1.-remaining)*state;
        }
        let v=match method{
            row_path::Method::Innovation=>rows.last().unwrap()["v"].as_f64().unwrap()-state,
            row_path::Method::Cascade=>cascade,
            _=>state,
        };
        1.75*v-2.125
    }
    #[test]
    fn scale_is_fit_only_and_portable_through_the_actual_vm()->Result<()>{
        let scope=json!([{"path":"/track","kind":"array","semanticType":"samples","unit":"1",
            "rowPorts":[{"path":"/t","kind":"number","semanticType":"observed-axis","unit":"1"},
                {"path":"/v","kind":"number","semanticType":"observed-value","unit":"1"}]}]);
        let inputs=fields(&scope,false)?;
        let records=(0..14).map(history).collect::<Vec<_>>();
        let samples=records.iter().enumerate().map(|(i,x)|Sample{input:x,output:x,selection:i>=11,id:"i",root:"r"}).collect::<Vec<_>>();
        let cancel=AtomicBool::new(false);
        for method in row_path::MEMORY{
            let mut budget=Budget::new(operative::Limits{work:1_000_000_000,..Default::default()},&cancel);
            let mut target=records.iter().map(|r|observed(r,method)).collect::<Vec<_>>();
            let mut proposals=Vec::new();
            let report=extend(&mut proposals,&inputs,&json!("1"),&target,&samples,1e-8,&mut budget)?;
            assert_eq!(report["selectionLabelsUsedForFit"],false);
            let candidate=proposals.iter().find(|p|error(&p.values,&target,&samples,true)<1e-8)
                .ok_or("missing fitted response law")?;
            let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":candidate.expr});
            let novel=history(37);
            let actual=crate::native_program::execute(&program,&novel,&mut budget,&mut |_,_,_,_|Err("no effects".into()))?;
            assert!((numeric(&actual)?-observed(&novel,method)).abs()<1e-8);
            target[13]+=5.;
            let mut changed=Vec::new();
            extend(&mut changed,&inputs,&json!("1"),&target,&samples,1e-8,&mut budget)?;
            assert!(changed.iter().any(|p|p.expr==candidate.expr&&error(&p.values,&target,&samples,true)>4.99));
        }
        Ok(())
    }
    #[test]
    fn scales_and_every_interval_are_required_even_when_endpoint_values_match()->Result<()>{
        let mut term=json!({"op":"statistics.row-path","method":"interval-innovation","value":input("/track"),
            "axis":{"path":"/t","kind":"number"},"signal":{"path":"/v","kind":"number"},"memoryScale":1.});
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancel);
        let mut rows=vec![json!({"t":0,"v":0}),json!({"t":1,"v":1}),json!({"t":41,"v":2})];
        assert!(row_path::measure(&term,&rows,&mut b)?.unwrap()>0.);
        rows[1]["t"]=json!(0);
        assert!(row_path::measure(&term,&rows,&mut b)?.is_none());
        rows[1]["t"]=json!(45);
        assert!(row_path::measure(&term,&rows,&mut b)?.is_none());
        term["memoryScale"]=json!(-1.);
        assert!(row_path::check(&term).is_err());
        term["method"]=json!("endpoint-rate");
        assert!(row_path::check(&term).is_err());
        term["method"]=json!("interval-response");term["memoryScale"]=json!(1.);
        cancel.store(true,std::sync::atomic::Ordering::Release);
        assert!(row_path::measure(&term,&rows,&mut b).is_err());
        Ok(())
    }
}
