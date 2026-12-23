//! Variable-projection search over a typed measured coordinate. Frequency
//! is not supplied by the caller and the coordinate need not be a clock.
//! This emits the same arithmetic AST used by direct numerical discovery.
//! A compatible periodic explanation is not proof that the source repeats.
use super::*;
use std::f64::consts::TAU;

#[derive(Clone,Copy)]
struct Profile{
    cycles:f64,omega:f64,origin:f64,order:usize,coeff:[f64;5],loss:f64,
}
impl Profile{
    fn predict(&self,x:f64)->f64{
        let phase=self.omega*(x-self.origin);
        let mut y=self.coeff[0];
        for k in 1..=self.order{
            let a=k as f64*phase;
            if !a.is_finite(){return f64::NAN}
            y+=self.coeff[2*k-1]*libm::sin(a);
            y+=self.coeff[2*k]*libm::cos(a);
        }
        y
    }
    fn lower(&self,x:&Value)->Value{
        // Bind the measured coordinate once, even for expensive nested
        // collection reductions. omega is per declared source unit, and
        // baseline and amplitudes are in the declared response unit.
        let phase=scaled_expression(ar("sub",vec![x.clone(),constant(json!(self.origin))]),self.omega);
        let mut sum=vec![constant(json!(self.coeff[0]))];
        for k in 1..=self.order{
            let a=scaled_expression(json!({"op":"var","name":"measuredResponsePhase"}),k as f64);
            sum.push(scaled_expression(ar("sin",vec![a.clone()]),self.coeff[2*k-1]));
            sum.push(scaled_expression(ar("cos",vec![a]),self.coeff[2*k]));
        }
        json!({"op":"let","bindings":[{"name":"measuredResponsePhase","value":phase}],"body":ar("add",sum)})
    }
}
struct Axis<'a>{
    x:&'a[f64],y:&'a[f64],fit:&'a[usize],origin:f64,span:f64,scale:f64,order:usize,
}
impl Axis<'_>{
    // Online Givens QR. The live factor is at most 5 x 6, never a matrix
    // squared in the condition number or a copy of the observation set.
    fn solve(&self,cycles:f64,b:&mut Budget<'_>)->Result<Option<Profile>>{
        let omega=TAU*cycles/self.span;
        if !omega.is_finite()||omega<=0.{return Ok(None)}
        let n=1+2*self.order;
        let mut r=[[0f64;6];5];
        let mut loss=0.;
        for (i,&row) in self.fit.iter().enumerate(){
            if i%32==0{b.check()?;}
            let phase=omega*(self.x[row]-self.origin);
            let mut u=[0.;6];u[0]=1.;u[n]=self.y[row]/self.scale;
            for k in 1..=self.order{
                let a=k as f64*phase;
                if !a.is_finite(){return Ok(None)}
                u[2*k-1]=libm::sin(a);u[2*k]=libm::cos(a);
            }
            for j in 0..n{
                if u[j]==0.{continue}
                let h=libm::hypot(r[j][j],u[j]);
                let (c,s)=(r[j][j]/h,u[j]/h);
                r[j][j]=h;
                for k in j+1..=n{
                    let (v,w)=(r[j][k],u[k]);
                    r[j][k]=c*v+s*w;
                    u[k]=c*w-s*v;
                }
            }
            loss+=u[n]*u[n];
        }
        if !loss.is_finite(){return Ok(None)}
        let mut coeff=[0.;5];
        for j in (0..n).rev(){
            if r[j][j].abs()<=1e-10*r[0][0]{return Ok(None)}
            let mut rhs=r[j][n];
            for k in j+1..n{rhs-=r[j][k]*coeff[k];}
            coeff[j]=rhs/r[j][j];
        }
        for v in &mut coeff[..n]{
            *v*=self.scale;
            if !v.is_finite(){return Ok(None)}
        }
        Ok(Some(Profile{cycles,omega,origin:self.origin,order:self.order,coeff,loss}))
    }
}
struct Search{
    work_end:u64,branch_end:u64,attempts:u64,rank_failures:u64,bounded:bool,
}
impl Search{
    fn admit(&mut self,b:&mut Budget<'_>,cost:u64)->Result<bool>{
        if b.branches>=self.branch_end||cost>=self.work_end.saturating_sub(b.work){
            self.bounded=true;
            return Ok(false)
        }
        b.branch()?;b.charge(cost,0)?;Ok(true)
    }
    fn trial(&mut self,axis:&Axis<'_>,cycles:f64,b:&mut Budget<'_>,best:&mut Option<Profile>)->Result<f64>{
        let cost=1024+(axis.fit.len()as u64)*(256+192*axis.order as u64);
        if !self.admit(b,cost)?{return Ok(f64::INFINITY)}
        self.attempts+=1;
        let Some(p)=axis.solve(cycles,b)?else{self.rank_failures+=1;return Ok(f64::INFINITY)};
        if best.is_none_or(|prev|p.loss<prev.loss){*best=Some(p);}
        Ok(p.loss)
    }
    fn discover(&mut self,axis:&Axis<'_>,gap:f64,b:&mut Budget<'_>)->Result<Option<Profile>>{
        // Observe a whole cycle. Do not let even the highest included
        // harmonic turn through more than half a cycle across a fit gap.
        let upper=axis.span/gap/(2*axis.order)as f64;
        if !upper.is_finite()||upper<1.{return Ok(None)}
        let steps=libm::ceil((upper-1.)*(8*axis.order)as f64).max(1.)as usize;
        let width=(upper-1.)/steps as f64;
        let mut best=None;
        for i in 0..=steps{
            self.trial(axis,1.+i as f64*width,b,&mut best)?;
            if self.bounded{return Ok(None)}
        }
        let Some(seed)=best else{return Ok(None)};
        // Refine the most explanatory frequency, not a period rounded
        // to a row count. No selection value ranks or shifts the basin.
        let mut lo=(seed.cycles-width).max(1.);
        let mut hi=(seed.cycles+width).min(upper);
        let t=(libm::sqrt(5.)-1.)/2.;
        let mut x=hi-t*(hi-lo);let mut y=lo+t*(hi-lo);
        let mut a=self.trial(axis,x,b,&mut best)?;
        let mut c=self.trial(axis,y,b,&mut best)?;
        for _ in 0..(2*f64::MANTISSA_DIGITS){
            if self.bounded||!(lo<x&&x<y&&y<hi){break}
            if a<=c{
                hi=y;y=x;c=a;x=hi-t*(hi-lo);
                a=self.trial(axis,x,b,&mut best)?;
            }else{
                lo=x;x=y;a=c;y=lo+t*(hi-lo);
                c=self.trial(axis,y,b,&mut best)?;
            }
        }
        Ok(best)
    }
}

pub(super) fn extend(beam:&mut Vec<Candidate>,features:&[MeasuredNumeric],unit:&Value,
        target:&[f64],samples:&[Sample<'_>],tolerance:f64,b:&mut Budget<'_>)->Result<Value>{
    b.check()?;
    let count=samples.len()as u64;
    let share=b.limits.memory_bytes/32;
    if count<10||share<32768+count*64||linear_unit(unit)?.is_none(){return Ok(Value::Null)}
    let mut fit=samples.iter().enumerate().filter_map(|(i,s)|(!s.selection).then_some(i)).collect::<Vec<_>>();
    if fit.len()<8||samples.len()<fit.len()+2{return Ok(Value::Null)}
    let scale=fit.iter().map(|&i|target[i].abs()).fold(0.,f64::max);
    if !scale.is_finite()||scale<=tolerance{return Ok(Value::Null)}
    let mut search=Search{work_end:b.work+b.limits.work.saturating_sub(b.work)/8,
        branch_end:b.branches+b.limits.branches.saturating_sub(b.branches)/8,
        attempts:0,rank_failures:0,bounded:false};
    let (mut axes,mut sparse,mut alias,mut memory_limited)=(0u64,0u64,0u64,false);
    let mut retained=Vec::new();
    let mut records=Vec::new();
    'feature:for (index,feature)in features.iter().enumerate(){
        if !search.admit(b,1024+64*count)?{break}
        if linear_unit(&feature.unit)?.is_none()||fit.iter().any(|&i|!feature.values[i].is_finite()){continue}
        let bytes=value_bytes(&feature.expr,b.limits.memory_bytes,0)?.saturating_add(98_304+8*count);
        if bytes>(share-64*count)/(BEAM as u64+2){memory_limited=true;continue}
        let x=&feature.values;
        fit.sort_unstable_by(|&i,&j|x[i].total_cmp(&x[j]).then(i.cmp(&j)));
        let origin=x[fit[0]];let span=x[*fit.last().unwrap()]-origin;
        let (mut distinct,mut gap,mut low,mut high)=(1,0f64,target[fit[0]],target[fit[0]]);
        for pair in fit.windows(2){
            let delta=x[pair[1]]-x[pair[0]];
            let y=target[pair[1]];
            if delta==0.{
                low=low.min(y);high=high.max(y);
                if high-low>2.*tolerance{alias+=1;continue 'feature}
            }else{
                gap=gap.max(delta);distinct+=1;low=y;high=y;
            }
        }
        if distinct<8||!(span.is_finite()&&span>0.&&gap>0.){sparse+=1;continue}
        axes+=1;
        for order in 1..=2{
            if distinct<4+4*order{continue}
            let axis=Axis{x,y:target,fit:&fit,origin,span,scale,order};
            let Some(p)=search.discover(&axis,gap,b)?else{
                if search.bounded{break 'feature}
                continue
            };
            if search.bounded{break 'feature}
            // A zero fundamental does not establish a longer-period law.
            if (1..=order).any(|k|libm::hypot(p.coeff[2*k-1],p.coeff[2*k])<=tolerance.max(scale*1e-12)){
                continue
            }
            if !search.admit(b,256*count)?{break 'feature}
            let values=x.iter().copied().map(|v|p.predict(v)).collect::<Vec<_>>();
            if error(&values,target,samples,false)>tolerance{continue}
            if !search.admit(b,bytes)?{break 'feature}
            let body=p.lower(&feature.expr);
            check_discovered_term(&body,b,0)?;
            let digest=operative::digest_metered("asterion.mechanism.periodic-response/1",&body,&mut |n|b.charge(n,0))?;
            if records.len()<BEAM{
                records.push(json!({"featureOrdinal":index,"expressionSha256":digest,"distinctFitCoordinates":distinct,
                    "origin":origin,"span":span,"maximumGap":gap,"periodInSourceUnits":span/p.cycles,
                    "harmonics":order,"coefficientsInResponseUnits":&p.coeff[..1+2*order]}));
            }
            offer(&mut retained,body,values,6+4*order,target,samples);
            break
        }
    }
    let survivors=retained.len();
    for candidate in retained{if !beam.iter().any(|v|v.expr==candidate.expr){beam.push(candidate)}}
    Ok(json!({"typedAxes":axes,"unsupportedCoverage":sparse,"contradictoryAxes":alias,"attempts":search.attempts,
        "unresolvedFrequencies":search.rank_failures,"fitCandidates":survivors,"firstFits":records,
        "selectionLabelsUsedForFit":false,"boundedEarly":memory_limited||search.bounded,
        "physicalPeriodicityEstablished":false,"independentlyQualified":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn unit()->Value{
        json!({"dimensions":{"time":1},"scale":{"numerator":1,"denominator":1000},
            "offset":{"numerator":0,"denominator":1}})
    }
    fn signal(x:f64,second:bool)->f64{
        let phase=TAU/2.41*(x-1e6);
        3.1+0.8*libm::sin(phase)-0.3*libm::cos(phase)+if second{0.22*libm::cos(2.*phase)}else{0.}
    }
    #[test]
    fn irregular_measurement_lowers_and_selection_does_not_change_the_fit()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:1_000_000_000,..Default::default()},&cancel);
        let x=(0..30).map(|i|1e6+i as f64*0.31+if i%3==1{0.03}else{0.}).collect::<Vec<_>>();
        let features=[MeasuredNumeric{expr:input("/x"),values:x.clone(),unit:unit()}];
        let rows=x.iter().map(|v|json!({"x":v})).collect::<Vec<_>>();
        let samples=rows.iter().enumerate().map(|(i,r)|Sample{input:r,output:r,selection:i>=26,id:"m",root:"r"}).collect::<Vec<_>>();
        for second in [false,true]{
            let mut y=x.iter().map(|&v|signal(v,second)).collect::<Vec<_>>();
            let mut beam=Vec::new();
            let report=extend(&mut beam,&features,&json!("1"),&y,&samples,1e-9,&mut b)?;
            assert_eq!(report["selectionLabelsUsedForFit"],false);
            let p=beam.first().ok_or("no measured period")?;
            assert!(error(&p.values,&y,&samples,true)<1e-9);
            let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":p.expr});
            let value=crate::native_program::execute(&program,&json!({"x":1000011.2}),&mut b,&mut |_,_,_,_|Err("no effects".into()))?;
            assert!((numeric(&value)?-signal(1000011.2,second)).abs()<1e-9);
            y[29]+=10.;
            let mut changed=Vec::new();
            extend(&mut changed,&features,&json!("1"),&y,&samples,1e-9,&mut b)?;
            assert_eq!(changed[0].expr,p.expr);
            assert!(error(&changed[0].values,&y,&samples,true)>9.);
        }
        Ok(())
    }
    #[test]
    fn contradictory_axis_and_cancelled_search_are_not_explanations()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits::default(),&cancel);
        let rows=vec![Value::Null;12];
        let samples=rows.iter().enumerate().map(|(i,r)|Sample{input:r,output:r,selection:i>=10,id:"m",root:"r"}).collect::<Vec<_>>();
        let features=[MeasuredNumeric{expr:input("/x"),unit:unit(),values:(0..12).map(|i|i.min(8)as f64).collect()}];
        let y=(0..12).map(|i|i as f64).collect::<Vec<_>>();
        let mut beam=Vec::new();
        let report=extend(&mut beam,&features,&json!("1"),&y,&samples,1e-10,&mut b)?;
        assert_eq!(report["contradictoryAxes"],1);assert!(beam.is_empty());
        cancel.store(true,std::sync::atomic::Ordering::Release);
        assert!(extend(&mut beam,&features,&json!("1"),&y,&samples,1e-10,&mut b).is_err());
        Ok(())
    }
}
