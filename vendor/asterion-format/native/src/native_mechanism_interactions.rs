//! Fit-only interaction search for a residual left by simpler mechanisms.
//! Learn either a continuous change of slope or a saturating response.
//! Only the ordinary, inspectable arithmetic AST leaves this module.
use super::*;

// Modified Gram-Schmidt with column normalization and a second pass.
// Reject a numerically unresolved direction instead of assigning it an
// arbitrary coefficient. No normal equations or selection targets.
fn solve(rows:&[[f64;4]],y:&[f64])->Option<[f64;4]>{
    let mut q:Vec<Vec<f64>>=Vec::new();
    let mut r=[[0.0;4];4];let mut scale=[0.0;4];let mut rhs=[0.0;4];
    let dot=|a:&[f64],z:&[f64]|a.iter().zip(z).map(|(x,y)|x*y).sum::<f64>();
    for col in 0..4{
        if rows.iter().any(|row|!row[col].is_finite()){return None}
        scale[col]=rows.iter().map(|row|row[col].abs()).fold(0.0,f64::max);
        if scale[col]<=f64::MIN_POSITIVE{return None}
        let mut v=rows.iter().map(|row|row[col]/scale[col]).collect::<Vec<_>>();
        for _ in 0..2{
            for i in 0..col{
                let p=dot(&q[i],&v);r[i][col]+=p;
                for (value,basis) in v.iter_mut().zip(&q[i]){*value-=p*basis;}
            }
        }
        let norm=libm::sqrt(dot(&v,&v));
        if !norm.is_finite()||norm<=1e-9{return None}
        r[col][col]=norm;
        for value in &mut v{*value/=norm;}
        rhs[col]=dot(&v,y);q.push(v);
    }
    for i in (0..4).rev(){
        let mut v=rhs[i];
        for j in i+1..4{v-=r[i][j]*rhs[j];}
        rhs[i]=v/r[i][i];
    }
    for i in 0..4{rhs[i]/=scale[i];}
    rhs.iter().all(|v|v.is_finite()).then_some(rhs)
}

fn expression(x:&Value,z:&Value,knot:Option<f64>,[d,a,b,c]:[f64;4])->Value{
    let line=ar("add",vec![constant(json!(d)),scaled_expression(x.clone(),a)]);
    if let Some(k)=knot{
        let hinge=ar("max",vec![constant(json!(0.0)),ar("sub",vec![z.clone(),constant(json!(k))])]);
        let slope=ar("add",vec![constant(json!(b)),scaled_expression(x.clone(),c)]);
        ar("add",vec![line,ar("mul",vec![hinge,slope])])
    }else{
        let square=ar("mul",vec![z.clone(),z.clone()]);
        let top=ar("add",vec![line,scaled_expression(square.clone(),b)]);
        let bottom=ar("add",vec![constant(json!(1.0)),scaled_expression(square,c)]);
        ar("div",vec![top,bottom])
    }
}
pub(super) fn extend(beam:&mut Vec<Candidate>,predictors:&[(Value,Vec<f64>)],factors:&[(Value,Vec<f64>)],
        target:&[f64],samples:&[Sample<'_>],tolerance:f64,b:&mut Budget<'_>)->Result<Value>{
    let fit=samples.iter().enumerate().filter_map(|(i,s)|(!s.selection).then_some(i)).collect::<Vec<_>>();
    let n=fit.len();let bytes=b.limits.memory_bytes/128;
    if n<8||samples.len()<n+2||predictors.is_empty()||factors.is_empty()||bytes<65536+n as u64*256{return Ok(Value::Null)}
    let y=fit.iter().map(|&i|target[i]).collect::<Vec<_>>();
    let mut work=b.limits.work.saturating_sub(b.work)/12;
    let mut branches=b.limits.branches.saturating_sub(b.branches)/12;
    let mut retained=Vec::new();let mut bounded=false;
    let (mut attempted,mut rank_rejected,mut poles,mut unsupported)=(0u64,0u64,0u64,0u64);
    // Compare direct and reused predictors early. Test a no-pole rational
    // law before interior order statistics of each observed trigger.
    'basis:for offset in 0..factors.len(){
        for (port,(x_expr,x)) in predictors.iter().enumerate(){
            let (z_expr,z)=&factors[(port+offset)%factors.len()];
            let cost=samples.len()as u64*32;
            if work<cost||branches==0{bounded=true;break 'basis}
            b.charge(cost,0)?;work-=cost;
            if fit.iter().any(|&i|!z[i].is_finite()||!x[i].is_finite()){continue}
            let mut observed=fit.iter().map(|&i|z[i]).collect::<Vec<_>>();
            observed.sort_by(f64::total_cmp);observed.dedup();
            if observed.len()<4{continue}
            let mut knots=vec![None];
            for index in [observed.len()/2,observed.len()/4,3*observed.len()/4]{
                let lo=observed[index-1];let hi=observed[index];
                for cut in [lo*0.5+hi*0.5,hi]{
                    let left=fit.iter().filter(|&&i|z[i]<=cut).count();
                    if left>=3&&n-left>=3&&!knots.contains(&Some(cut)){knots.push(Some(cut));}
                }
            }
            for knot in knots{
                let cost=512*samples.len()as u64;
                if work<cost||branches==0{bounded=true;break 'basis}
                b.branch()?;branches-=1;b.charge(cost,0)?;work-=cost;attempted+=1;
                let rows=fit.iter().map(|&i|if let Some(k)=knot{
                    let h=(z[i]-k).max(0.0);[1.0,x[i],h,x[i]*h]
                }else{let t=z[i]*z[i];[1.0,x[i],t,-target[i]*t]}).collect::<Vec<_>>();
                let Some(coeff)=solve(&rows,&y)else{rank_rejected+=1;continue};
                let [d,a,s,c]=coeff;
                // With c>0 the real denominator is >= 1. A floating
                // overflow is still a failed prediction, including at replay.
                if knot.is_none()&&c<=0.0{poles+=1;continue}
                let predict=|i:usize|{
                    if !x[i].is_finite()||!z[i].is_finite(){return f64::NAN}
                    let line=d+a*x[i];
                    if let Some(k)=knot{line+(z[i]-k).max(0.0)*(s+c*x[i])}
                    else{let t=z[i]*z[i];let denom=1.0+c*t;
                        if denom.is_finite(){(line+s*t)/denom}else{f64::NAN}}
                };
                if fit.iter().any(|&i|{let e=predict(i)-target[i];!e.is_finite()||e.abs()>tolerance}){continue}
                if let Some(k)=knot{
                    let mut sides=[false;2];
                    for (i,s) in samples.iter().enumerate(){if s.selection&&z[i].is_finite(){sides[usize::from(z[i]>k)]=true;}}
                    if sides.contains(&false){unsupported+=1;continue}
                }
                let extent=value_bytes(x_expr,b.limits.memory_bytes,0)?.saturating_mul(2)
                    .saturating_add(value_bytes(z_expr,b.limits.memory_bytes,0)?.saturating_mul(4))
                    .saturating_add(16384+samples.len()as u64*8);
                if extent>bytes/(BEAM as u64+1)||extent>work{bounded=true;continue}
                b.charge(extent,0)?;work-=extent;
                let body=expression(x_expr,z_expr,knot,coeff);
                check_discovered_term(&body,b,0)?;
                offer(&mut retained,body,(0..samples.len()).map(predict).collect(),16,target,samples);
            }
        }
    }
    let count=retained.len();
    for candidate in retained{if !beam.iter().any(|v|v.expr==candidate.expr){beam.push(candidate)}}
    Ok(json!({"attempted":attempted,"fitCandidates":count,"rankRejected":rank_rejected,"denominatorRejected":poles,
        "uncoveredHinges":unsupported,"boundedEarly":bounded,"fitRows":n,"selectionLabelsUsedForFit":false}))
}

// After selecting the measured frontier, design a discriminating observation
// by changing ONE scalar inside its fit range. This never contributes a
// sample to fitting, selection, controlled observations or acceptance.
pub(super) fn experiment(out:&Field<'_>,ins:&[Field<'_>],samples:&[Sample<'_>],contract:&Contract,
        alternatives:&[Value],b:&mut Budget<'_>)->Result<Value>{
    if alternatives.len()<2{return Ok(Value::Null)}
    // Restrict the optional experiment to scalar arithmetic. Collection
    // access and partial solvers have additional applicability conditions.
    fn scalar(v:&Value)->bool{
        match v{
            Value::Object(map)=>match v["op"].as_str(){
                Some("const"|"input")=>true,
                Some("arithmetic"|"if"|"compare")=>map.values().all(scalar),
                _=>false,
            },
            Value::Array(a)=>a.iter().all(scalar),
            _=>true,
        }
    }
    let mut programs=Vec::new();
    let ceiling=b.limits.memory_bytes/128;
    for (i,row) in alternatives.iter().enumerate(){
        let body=&row["body"];
        let bytes=value_bytes(body,b.limits.memory_bytes,0)?;
        if bytes>ceiling/10||!scalar(body){if i==0{return Ok(Value::Null)}continue}
        b.charge(bytes,0)?;
        programs.push((i,json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":body})));
        if programs.len()==5{break}
    }
    if programs.len()<2{return Ok(Value::Null)}
    let start=b.work;let allowance=b.limits.work.saturating_sub(start)/32;
    let branch_limit=b.branches+b.limits.branches.saturating_sub(b.branches)/32;
    let mut result=Value::Null;let mut gap=2.0*out.tolerance;
    'features:for f in ins.iter().filter(|v|v.kind=="number"){
        let mut points=Vec::new();
        for sample in samples.iter().filter(|s|!s.selection){
            b.charge(1,0)?;points.push((numeric(typed(sample.input,f)?)?,sample));
        }
        points.sort_by(|a,z|a.0.total_cmp(&z.0));
        let Some(pair)=points.windows(2).max_by(|a,z|(a[1].0-a[0].0).total_cmp(&(z[1].0-z[0].0)))else{continue};
        let (lo,anchor)=pair[0];let hi=pair[1].0;
        if lo>=hi{continue}
        let extent=value_bytes(anchor.input,b.limits.memory_bytes,0)?;
        if extent>ceiling||(b.work-start).saturating_add(extent)>allowance||b.branches>=branch_limit{break}
        b.charge(extent,0)?;
        let mut input=anchor.input.clone();
        for fraction in [0.5,0.25,0.75]{
            let at=(1.0-fraction)*lo+fraction*hi;
            if !at.is_finite()||at<=lo||at>=hi{continue}
            if b.work-start>allowance||b.branches>=branch_limit{break 'features}
            b.branch()?;
            *input.pointer_mut(f.path).ok_or("E_PATH: scalar intervention")?=json!(at);
            let mut legal=true;
            for pre in &contract.preconditions{if contracts::predicate(pre,&input,b)?!=Truth::True{legal=false;break}}
            if !legal{continue}
            let mut reference=None;
            for (index,program) in &programs{
                if b.work-start>allowance||b.branches>=branch_limit{break 'features}
                let value=match super::super::execute(program,&input,b,&mut |_,_,_,_|Err("E_EFFECT: scalar experiment is pure".into())){
                    Ok(v)=>numeric(&v)?,
                    Err(e) if e.to_string().starts_with("E_NUMERIC")||e.to_string().starts_with("E_RANGE")=>{
                        if *index==0{break}continue
                    },
                    Err(e)=>return Err(e),
                };
                if *index==0{reference=Some(value);continue}
                let Some(prediction)=reference else{break};
                let distance=(prediction-value).abs();
                if distance.is_finite()&&distance>gap{
                    gap=distance;
                    result=json!({"status":"requested-observation-only","anchor":anchor.id,"root":anchor.root,
                        "inputPath":f.path,"replacement":at,"outputPath":out.path,"alternativeIndices":[0,index],
                        "predictions":[prediction,value],"separation":gap,"tolerance":out.tolerance,
                        "inputPreconditionsMet":true,"physicalFeasibilityEstablished":false,"evidence":false});
                }
            }
        }
    }
    Ok(result)
}
