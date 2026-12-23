//! Numeric switching laws. An observed scalar, including a reused output,
//! can alter the response to a different unit-compatible measurement.
//! Only fit rows determine cut brackets and coefficients.
use super::*;

#[derive(Clone,Copy,Default)]
struct Moments { n:usize,x:f64,y:f64,xx:f64,xy:f64 }
impl Moments {
    fn push(&mut self,x:f64,y:f64){
        self.n+=1;
        let dx=x-self.x;
        self.x+=dx/self.n as f64;
        self.y+=(y-self.y)/self.n as f64;
        self.xx+=dx*(x-self.x);
        self.xy+=dx*(y-self.y);
    }
    fn line(self)->Option<(f64,f64)>{
        if self.n<3||!self.xx.is_finite()||self.xx<=f64::MIN_POSITIVE{return None}
        let a=self.xy/self.xx;let offset=self.y-a*self.x;
        (a.is_finite()&&offset.is_finite()).then_some((a,offset))
    }
}
fn formula(x:&Value,(a,d):(f64,f64))->Value{
    ar("add",vec![scaled_expression(x.clone(),a),constant(json!(d))])
}
pub(super) fn extend(beam:&mut Vec<Candidate>,triggers:&[MeasuredNumeric],predictors:&[(Value,Vec<f64>)],
        target:&[f64],samples:&[Sample<'_>],tolerance:f64,b:&mut Budget<'_>)->Result<Value>{
    let mut fit=samples.iter().enumerate().filter_map(|(i,s)|(!s.selection).then_some(i)).collect::<Vec<_>>();
    let n=fit.len();let size=samples.len()as u64;
    let room=b.limits.memory_bytes/96;
    if n<6||n+2>samples.len()||room<size*256+16384{return Ok(Value::Null)}
    let mut work=b.limits.work.saturating_sub(b.work)/12;
    let mut branches=b.limits.branches.saturating_sub(b.branches)/10;
    let mut attempts=0u64;let mut unsupported=0u64;
    let mut retained=Vec::new();let mut partial=false;
    let mut suffix=vec![Moments::default();n+1];
    // Round-robin across trigger and predictor indices prevents exhausting
    // all comparisons on derived bases of the first measurement.
    'frontier:for offset in 0..predictors.len(){
        for (port,trigger) in triggers.iter().enumerate(){
            let (expr,x)=&predictors[(port+offset)%predictors.len()];
            let cost=size*(64+u64::from(n.ilog2()));
            if cost>work||branches==0{partial=true;break 'frontier}
            b.charge(cost,0)?;work-=cost;
            if fit.iter().any(|&i|!trigger.values[i].is_finite()||!x[i].is_finite()){continue}
            fit.sort_unstable_by(|&i,&j|trigger.values[i].total_cmp(&trigger.values[j]).then(i.cmp(&j)));
            for k in (0..n).rev(){
                let i=fit[k];let mut row=suffix[k+1];row.push(x[i],target[i]);suffix[k]=row;
            }
            let mut prefix=Moments::default();
            for k in 1..=n-3{
                let i=fit[k-1];prefix.push(x[i],target[i]);
                let lo=trigger.values[i];let hi=trigger.values[fit[k]];
                if hi<=lo{continue}
                let (Some(left),Some(right))=(prefix.line(),suffix[k].line())else{continue};
                if left==right{continue}
                let cost=32*size+128;
                if cost>work||branches==0{partial=true;break 'frontier}
                work-=cost;branches-=1;b.charge(cost,0)?;b.branch()?;attempts+=1;
                let mid=lo*0.5+hi*0.5;
                let cut=if mid>=hi||mid<lo{lo}else{mid};
                let predict=|i:usize|{
                    let(a,d)=if trigger.values[i]>cut{right}else{left};a*x[i]+d
                };
                if fit.iter().any(|&i|{
                    let residual=predict(i)-target[i];!residual.is_finite()||residual.abs()>tolerance
                }){continue}
                // Coverage is a gate, never a choice of coefficients or cut.
                let mut coverage=[0usize;2];
                for (i,_) in samples.iter().enumerate().filter(|(_,s)|s.selection){
                    if trigger.values[i].is_finite()&&x[i].is_finite(){coverage[usize::from(trigger.values[i]>cut)]+=1;}
                }
                if coverage.contains(&0){unsupported+=1;continue}
                let extent=value_bytes(&trigger.expr,b.limits.memory_bytes,0)?
                    .saturating_add(value_bytes(expr,b.limits.memory_bytes,0)?.saturating_mul(2))
                    .saturating_add(8192+size*8);
                if extent>room/(BEAM as u64+1)||extent>work{partial=true;continue}
                b.charge(extent,0)?;work-=extent;
                let body=json!({"op":"if","condition":{"op":"compare","operator":"gt","args":[trigger.expr,constant(json!(cut))]},
                    "then":formula(expr,right),"else":formula(expr,left)});
                check_discovered_term(&body,b,0)?;
                let predictions=(0..samples.len()).map(predict).collect();
                offer(&mut retained,body,predictions,12,target,samples);
            }
        }
    }
    let count=retained.len();
    for candidate in retained{
        if !beam.iter().any(|v|v.expr==candidate.expr){beam.push(candidate)}
    }
    Ok(json!({"splitFits":attempts,"fitAlternatives":count,"missingBranchCoverage":unsupported,
        "boundedEarly":partial,"minimumFitRowsPerArm":3,"selectionLabelsUsedForFit":false,
        "cutConvention":"midpoint-between-distinct-fit-observations","trueBoundaryIdentified":false}))
}
