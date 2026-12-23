//! Learn an origin, not a lookup table. Fit-only constrained inverse geometry
//! gives translated range and principal bearing hypotheses for compatible
//! measured coordinates. The ordinary program VM replays the lowered terms.
//! This is an empirical explanatory model, not an asserted physical frame.
use super::*;

#[derive(Clone,Copy,PartialEq)]
enum Law { Range, Bearing }

// Two-column QR with reorthogonalization. Reject a nearly unobservable
// origin rather than inventing a coordinate for a collinear trajectory.
fn solve(rows:&[[f64;3]])->Option<[f64;2]>{
    let dot=|u:&[f64],v:&[f64]|u.iter().zip(v).map(|(a,b)|a*b).sum::<f64>();
    let norm=|u:&[f64]|libm::sqrt(dot(u,u));
    let mut u=rows.iter().map(|r|r[0]).collect::<Vec<_>>();
    let mut v=rows.iter().map(|r|r[1]).collect::<Vec<_>>();
    let t=rows.iter().map(|r|r[2]).collect::<Vec<_>>();
    let r00=norm(&u);
    let extent=r00.max(norm(&v));
    if !extent.is_finite()||r00<=1e-10*extent{return None}
    for x in &mut u{*x/=r00}
    let mut r01=0.;
    for _ in 0..2{
        let d=dot(&u,&v);r01+=d;
        for (x,y) in v.iter_mut().zip(&u){*x-=d*y;}
    }
    let r11=norm(&v);
    if !r11.is_finite()||r11<=1e-10*extent{return None}
    for x in &mut v{*x/=r11}
    let second=dot(&v,&t)/r11;
    let first=(dot(&u,&t)-r01*second)/r00;
    (first.is_finite()&&second.is_finite()).then_some([first,second])
}
fn origin(law:Law,x:&[f64],y:&[f64],target:&[f64],fit:&[usize],factor:f64)->Option<[f64;2]>{
    let first=*fit.first()?;
    let (a,b)=(x[first],y[first]);
    let mut scale=0.0f64;
    for &i in fit{
        if !x[i].is_finite()||!y[i].is_finite()||!target[i].is_finite(){return None}
        scale=scale.max((x[i]-a).abs()).max((y[i]-b).abs());
        if law==Law::Range{
            if target[i]<0.{return None}
            scale=scale.max(target[i]);
        }
    }
    if !scale.is_finite()||scale==0.{return None}
    let mut rows=Vec::with_capacity(fit.len());
    for &i in fit{
        let (u,v)=((x[i]-a)/scale,(y[i]-b)/scale);
        rows.push(match law{
            Law::Range=>{
                // Difference from the anchor cancels the shared quadratic
                // origin term. Normalize before products, never square a
                // raw distance (including the anchor's distance).
                let (r,r0)=(target[i]/scale,target[first]/scale);
                [2.*u,2.*v,u*u+v*v-(r-r0)*(r+r0)]
            },
            Law::Bearing=>{
                let angle=target[i]/factor;
                if !(-std::f64::consts::PI..=std::f64::consts::PI).contains(&angle){return None}
                let (s,c)=(-libm::sin(angle),libm::cos(angle));
                [s,c,s*u+c*v]
            }
        });
    }
    let [u,v]=solve(&rows)?;
    let result=[a+u*scale,b+v*scale];
    result.iter().all(|n|n.is_finite()).then_some(result)
}
fn translate(v:&Value,scale:f64,offset:f64)->Value{
    let scaled=scaled_expression(v.clone(),scale);
    if offset==0.{scaled}else{ar("sub",vec![scaled,constant(json!(offset))])}
}
pub(super) fn extend(beam:&mut Vec<Candidate>,features:&[MeasuredNumeric],unit:&Value,
        target:&[f64],samples:&[Sample<'_>],tolerance:f64,b:&mut Budget<'_>)->Result<Value>{
    b.check()?;
    let fit=samples.iter().enumerate().filter_map(|(i,s)|(!s.selection).then_some(i)).collect::<Vec<_>>();
    if features.len()<2||fit.len()<5||samples.len()<fit.len()+2||linear_unit(unit)?.is_none(){return Ok(Value::Null)}
    let start=b.work;
    let grant=b.limits.work.saturating_sub(start)/16;
    let branch_end=b.branches+b.limits.branches.saturating_sub(b.branches)/16;
    let share=b.limits.memory_bytes/128;
    let count=samples.len()as u64;
    if share<65536+count*256{return Ok(Value::Null)}
    let (mut pairs,mut range,mut bearing,mut unsupported)=(0u64,0u64,0u64,0u64);
    let mut bounded=false;
    let mut retained=Vec::new();
    let angle_scale=dimensional_conversion(&json!("1"),None,unit)?;
    // Visit near neighbours across the whole feature list first, including
    // provenance-checked reusable terms and collection measurements.
    'pairs:for step in 1..features.len(){
        for (i,left) in features.iter().enumerate(){
            let j=(i+step)%features.len();
            let right=&features[j];
            if (b.work-start).saturating_add(128)>grant||b.branches>=branch_end{bounded=true;break 'pairs}
            b.branch()?;b.charge(128,0)?;pairs+=1;
            if linear_unit(&left.unit)?.is_none()||linear_unit(&right.unit)?.is_none(){continue}
            let Some(common)=dimensional_conversion(&right.unit,None,&left.unit)?else{continue};
            for law in [Law::Range,Law::Bearing]{
                let (sx,sy,factor)=match law{
                    Law::Range=>{
                        if j<i{continue}
                        let Some(sx)=dimensional_conversion(&left.unit,None,unit)?else{continue};
                        let Some(sy)=dimensional_conversion(&right.unit,None,unit)?else{continue};
                        (sx,sy,1.)
                    },
                    Law::Bearing=>{
                        let Some(scale)=angle_scale else{continue};
                        (1.,common,scale)
                    }
                };
                let bytes=value_bytes(&left.expr,b.limits.memory_bytes,0)?
                    .saturating_add(value_bytes(&right.expr,b.limits.memory_bytes,0)?)
                    .saturating_add(16384+count*8);
                if bytes>share/(BEAM as u64+1){bounded=true;continue}
                let work=256*count+bytes;
                if (b.work-start).saturating_add(work)>grant||b.branches>=branch_end{bounded=true;break 'pairs}
                b.branch()?;b.charge(work,0)?;
                match law{Law::Range=>range+=1,Law::Bearing=>bearing+=1}
                let x=left.values.iter().map(|v|v*sx).collect::<Vec<_>>();
                let y=right.values.iter().map(|v|v*sy).collect::<Vec<_>>();
                let learned=origin(law,&x,&y,target,&fit,factor);
                if learned.is_none(){unsupported+=1}
                for center in std::iter::once([0.,0.]).chain(learned){
                    let predict=|i:usize|{
                        let u=if center[0]==0.{x[i]}else{x[i]-center[0]};
                        let v=if center[1]==0.{y[i]}else{y[i]-center[1]};
                        if !u.is_finite()||!v.is_finite(){return f64::NAN}
                        match law{
                            Law::Range=>libm::hypot(u,v),
                            Law::Bearing if u==0.&&v==0.=>f64::NAN,
                            Law::Bearing=>factor*libm::atan2(v,u)
                        }
                    };
                    if fit.iter().any(|&i|{let e=predict(i)-target[i];!e.is_finite()||e.abs()>tolerance}){continue}
                    let u=translate(&left.expr,sx,center[0]);
                    let v=translate(&right.expr,sy,center[1]);
                    let body=match law{
                        Law::Range=>ar("hypot",vec![u,v]),
                        Law::Bearing=>scaled_expression(ar("atan2",vec![v,u]),factor),
                    };
                    check_discovered_term(&body,b,0)?;
                    let complexity=3+2*center.iter().filter(|v|**v!=0.).count();
                    offer(&mut retained,body,(0..samples.len()).map(predict).collect(),complexity,target,samples);
                }
            }
        }
    }
    let survivors=retained.len();
    for candidate in retained{if !beam.iter().any(|v|v.expr==candidate.expr){beam.push(candidate)}}
    Ok(json!({"typedPairsVisited":pairs,"translatedRangeAttempts":range,"principalBearingAttempts":bearing,
        "unresolvedOrigins":unsupported,"fitCandidates":survivors,"fitRows":fit.len(),"boundedEarly":bounded,
        "selectionLabelsUsedForFit":false,"observedPhysicalOrigin":false,"independentlyQualified":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;

    fn length(denominator:i64)->Value{
        json!({"dimensions":{"length":1},"scale":{"numerator":1,"denominator":denominator},
            "offset":{"numerator":0,"denominator":1}})
    }

    #[test]
    fn typed_translated_geometry_replays_the_program_and_does_not_fit_holdouts()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(operative::Limits{work:100_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let xy=[(-4.,2.),(7.,-4.),(1.,9.),(5.,3.),(-3.,-4.),(0.,2.),(3.,7.),(8.,-6.)];
        let features=[
            MeasuredNumeric{expr:input("/x"),values:xy.iter().map(|p|p.0).collect(),unit:length(1)},
            MeasuredNumeric{expr:input("/y"),values:xy.iter().map(|p|p.1*100.).collect(),unit:length(100)}
        ];
        let rows=xy.iter().map(|(x,y)|json!({"x":x,"y":100.*y})).collect::<Vec<_>>();
        let samples=rows.iter().enumerate().map(|(i,row)|Sample{input:row,output:row,selection:i>=6,id:"m",root:"r"}).collect::<Vec<_>>();
        for law in [Law::Range,Law::Bearing]{
            let target=xy.iter().map(|(x,y)|match law{
                Law::Range=>libm::hypot(x-2.,y+1.),
                Law::Bearing=>libm::atan2(y+1.,x-2.)
            }).collect::<Vec<_>>();
            let unit=if law==Law::Range{length(1)}else{json!("1")};
            let mut candidates=Vec::new();
            let report=extend(&mut candidates,&features,&unit,&target,&samples,1e-10,&mut budget)?;
            assert_eq!(report["selectionLabelsUsedForFit"],false);
            let accepted=candidates.iter().find(|c|error(&c.values,&target,&samples,true)<1e-10).ok_or("missing typed law")?;
            let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":accepted.expr});
            let value=crate::native_program::execute(&program,&json!({"x":5.,"y":300.}),&mut budget,
                &mut |_,_,_,_|Err("no effects".into()))?;
            let expected=if law==Law::Range{5.}else{libm::atan2(4.,3.)};
            assert!((numeric(&value)?-expected).abs()<1e-10);
            let mut changed=target.clone();changed[6]+=1.;
            let mut alternate=Vec::new();
            extend(&mut alternate,&features,&unit,&changed,&samples,1e-10,&mut budget)?;
            assert!(alternate.iter().any(|c|c.expr==accepted.expr));
            assert!(alternate.iter().all(|c|error(&c.values,&changed,&samples,true)>0.9));
        }
        Ok(())
    }
    #[test]
    fn collinear_ranges_do_not_imply_a_unique_origin(){
        let x=[1.,2.,3.,4.,5.];
        assert!(origin(Law::Range,&x,&x,&x,&[0,1,2,3,4],1.).is_none());
    }
}
