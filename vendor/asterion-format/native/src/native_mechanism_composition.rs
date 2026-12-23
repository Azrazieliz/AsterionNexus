//! Dimensionally typed higher-order search over actual measurement ports.
//! This is an extension of E09's ordinary native term discovery, not a
//! domain-specific prediction model. The same collection reductions work
//! over measured visual regions, mesh/rig data, audio event observations,
//! linguistic records and motion traces when their declared ports apply.
//! No target label, source filename or row-index identity enters the basis.
use super::*;

const MAX_AGGREGATES:usize=160;
const MAX_HIGHER_TERMS:usize=128;
const MAX_FACTORS:usize=32;
const MAX_HIGHER_ATTEMPTS:usize=6144;
const MAX_ORDER:usize=4;
const MAX_INTERMEDIATE:usize=384;

fn variable(name:&str)->Value{json!({"op":"var","name":name})}
fn get(value:Value,path:&str)->Value{if path.is_empty(){value}else{json!({"op":"get","value":value,"path":path})}}
fn size(value:Value)->Value{json!({"op":"length","value":value})}
fn fold(collection:Value,initial:Value,body:Value)->Value{
    json!({"op":"fold","value":collection,"initial":initial,"itemName":"measuredAggregateRow","accumulatorName":"measuredAggregateAcc","body":body})
}
fn dimensionless()->Value{json!("1")}
fn unit_value(dimensions:BTreeMap<String,i16>)->Result<Value>{
    Ok(serde_json::to_value(contracts::Unit{dimensions,scale:contracts::Rational::new(1,1)?,offset:contracts::Rational::new(0,1)?})?)
}
fn squared_unit(unit:&Value)->Result<Option<(Value,f64)>>{
    let Some(unit)=linear_unit(unit)?else{return Ok(None);};
    let mut dimensions=BTreeMap::new();
    for(axis,power)in unit.dimensions{dimensions.insert(axis,power.checked_mul(2).ok_or("E_LIMIT: second moment dimension")?);}
    let scale=scale_value(&unit.scale);let factor=scale*scale;
    Ok((factor.is_finite()&&factor>0.0).then(||unit_value(dimensions).map(|v|(v,factor))).transpose()?)
}
// The original observations are already pinned by the discovery request.
// Borrow them directly. Never duplicate a numeric column (or both sides of
// a join) in the fit heap. A second pass is intentional: accumulating the
// raw second moment and subtracting the squared mean would not reproduce
// the signed program's centered arithmetic, especially for large offsets.
fn visit(rows:&[Value],work:u64,b:&mut Budget<'_>,mut f:impl FnMut(&Value)->Result<()>)->Result<()>{
    for block in rows.chunks(256){
        b.charge(block.len()as u64*work,0)?;
        for row in block{f(row)?;}
    }
    Ok(())
}
struct Stats{sum:f64,mean:f64,min:f64,max:f64,variance:f64}
fn column(rows:&[Value],port:&RowPort<'_>,second:bool,b:&mut Budget<'_>)->Result<Stats>{
    b.branch()?;
    let mut sum=0.;let mut min=f64::INFINITY;let mut max=f64::NEG_INFINITY;
    visit(rows,6,b,|row|{
        let x=numeric(port_value(row,port)?).unwrap_or(f64::NAN);
        sum+=x;min=min.min(x);max=max.max(x);
        if !x.is_finite(){min=f64::NAN;max=f64::NAN;}
        Ok(())
    })?;
    // A nonexact integer cannot be silently cast into a measured extremum.
    // Empty sets still supply their count and an empty sum, but no mean.
    if rows.is_empty()||sum.is_nan(){min=f64::NAN;max=f64::NAN;}
    let n=rows.len()as f64;
    let mean=sum/n;
    let mut squared=0.;
    if second{
        visit(rows,6,b,|row|{
            let d=numeric(port_value(row,port)?).unwrap_or(f64::NAN)-mean;
            squared+=d*d;
            Ok(())
        })?;
    }
    Ok(Stats{sum,mean,min,max,variance:squared/n})
}
struct Joint{covariance:f64,separation:f64}
fn joint(rows:&[Value],left:&RowPort<'_>,right:&RowPort<'_>,b:&mut Budget<'_>)->Result<Joint>{
    b.branch()?;
    let pair=|row:&Value|->Result<(f64,f64)>{
        Ok((numeric(port_value(row,left)?).unwrap_or(f64::NAN),
            numeric(port_value(row,right)?).unwrap_or(f64::NAN)))
    };
    let n=rows.len()as f64;
    let(mut sx,mut sy,mut distance)=(0.,0.,0.);
    visit(rows,12,b,|row|{
        let(x,y)=pair(row)?;
        sx+=x;sy+=y;distance+=(x-y).abs();
        Ok(())
    })?;
    let(mx,my)=(sx/n,sy/n);
    let mut cross=0.;
    visit(rows,12,b,|row|{
        let(x,y)=pair(row)?;
        cross+=(x-mx)*(y-my);
        Ok(())
    })?;
    Ok(Joint{covariance:cross/n,separation:distance/n})
}
fn push(terms:&mut Vec<MeasuredNumeric>,term:MeasuredNumeric,samples:&[Sample<'_>],extent:&mut u64,b:&mut Budget<'_>)->Result<()>{
    if terms.len()>=MAX_AGGREGATES||terms.iter().any(|old|old.expr==term.expr)||
        term.values.iter().zip(samples).any(|(x,s)|!s.selection&&!x.is_finite()){return Ok(());}
    let cost=value_bytes(&term.expr,b.limits.memory_bytes,0)?.checked_add(value_bytes(&term.unit,b.limits.memory_bytes,0)?)
        .and_then(|n|n.checked_add(term.values.len()as u64*8+128)).ok_or("E_LIMIT: typed aggregate basis")?;
    *extent=extent.checked_add(cost).filter(|n|*n<=b.limits.memory_bytes/12).ok_or("E_RESOURCE_EXHAUSTED: typed aggregate basis")?;
    b.charge(cost.div_ceil(16)+1,0)?;terms.push(term);Ok(())
}
/// Derive measured collection reductions from declared semantic ports only.
/// Ordered samples are never turned into positional identity correspondences.
/// Counts remain meaningful on empty collections; extrema/mean are partial
/// laws and are not proposed if a fitting observation is empty.
pub(super) fn aggregates(fields:&[Field<'_>],samples:&[Sample<'_>],b:&mut Budget<'_>)->Result<(Vec<MeasuredNumeric>,Value)>{
    let mut terms=Vec::new();let mut extent=0u64;let mut ports=0usize;let mut arrays=0usize;
    let mut total_rows=0u64;let mut partial=false;
    let working=(samples.len()as u64).checked_mul(128).ok_or("E_LIMIT: streamed aggregate summaries")?;
    if working>b.limits.memory_bytes/16&&fields.iter().any(|f|f.kind=="array"){return Err("E_RESOURCE_EXHAUSTED: streamed aggregate summaries".into())}
    for field in fields.iter().filter(|f|f.kind=="array"){
        b.check()?;if terms.len()>=MAX_AGGREGATES{break;}
        arrays+=1;
        let collection=input(field.path);
        let counts=samples.iter().map(|s|{
            let n=typed(s.input,field)?.as_array().ok_or("E_TYPE: measured collection")?.len();
            total_rows=total_rows.checked_add(n as u64).ok_or("E_LIMIT: measured collection length")?;
            Ok(n as f64)
        }).collect::<Result<Vec<_>>>()?;
        push(&mut terms,MeasuredNumeric{expr:size(collection.clone()),values:counts,unit:dimensionless()},samples,&mut extent,b)?;
        for port in &field.row_ports{
            if terms.len()>=MAX_AGGREGATES{break;}
            b.branch()?;ports+=1;
            let row=get(variable("measuredAggregateRow"),port.path);
            if port.kind=="boolean"{
                let counts=samples.iter().map(|s|{
                    let rows=typed(s.input,field)?.as_array().ok_or("E_TYPE: measured collection")?;
                    let mut n=0u64;
                    visit(rows,2,b,|value|{
                        if port_value(value,port)?==&Value::Bool(true){n+=1;}
                        Ok(())
                    })?;
                    Ok(n as f64)
                }).collect::<Result<Vec<_>>>()?;
                let expression=fold(collection.clone(),constant(json!(0.0)),ar("add",vec![variable("measuredAggregateAcc"),
                    json!({"op":"if","condition":row,"then":constant(json!(1.0)),"else":constant(json!(0.0))})]));
                push(&mut terms,MeasuredNumeric{expr:expression,values:counts,unit:dimensionless()},samples,&mut extent,b)?;
                continue;
            }
            if !matches!(port.kind,"number"|"integer"){continue;}
            let second=squared_unit(port.unit)?;
            let values=samples.iter().map(|s|{
                let rows=typed(s.input,field)?.as_array().ok_or("E_TYPE: measured collection")?;
                column(rows,port,second.is_some(),b)
            }).collect::<Result<Vec<_>>>()?;
            let sum=fold(collection.clone(),constant(json!(0.0)),ar("add",vec![variable("measuredAggregateAcc"),row.clone()]));

            // Summing absolute affine coordinates (e.g. Celsius) is not
            // physically invariant under a change of origin. Mean and
            // extrema are still meaningful in their declared coordinate.
            if linear_unit(port.unit)?.is_some()||!port.unit.is_object(){
                push(&mut terms,MeasuredNumeric{expr:sum.clone(),values:values.iter().map(|v|v.sum).collect(),unit:port.unit.clone()},samples,&mut extent,b)?;
            }
            let mean=ar("div",vec![sum,size(collection.clone())]);

            push(&mut terms,MeasuredNumeric{expr:mean.clone(),values:values.iter().map(|v|v.mean).collect(),unit:port.unit.clone()},samples,&mut extent,b)?;
            let first=get(json!({"op":"at","value":collection.clone(),"key":constant(json!(0))}),port.path);
            for operator in ["min","max"]{
                let expression=fold(collection.clone(),first.clone(),ar(operator,vec![variable("measuredAggregateAcc"),row.clone()]));
                let prediction=values.iter().map(|v|if operator=="min"{v.min}else{v.max}).collect();
                push(&mut terms,MeasuredNumeric{expr:expression,values:prediction,unit:port.unit.clone()},samples,&mut extent,b)?;
            }
            if let Some((unit,scale))=second{
                // Central second moment: bind the actual mean once. All
                // values are from the same declared numeric role.
                let centered=ar("sub",vec![row.clone(),variable("measuredAggregateMean")]);
                let square=ar("mul",vec![centered.clone(),centered]);
                let expression=json!({"op":"let","bindings":[{"name":"measuredAggregateMean","value":mean}],
                    "body":scaled_expression(ar("div",vec![fold(collection.clone(),constant(json!(0.0)),
                        ar("add",vec![variable("measuredAggregateAcc"),square])),size(collection.clone())]),scale)});
                let variances=values.iter().map(|v|scale*v.variance).collect();
                push(&mut terms,MeasuredNumeric{expr:expression,values:variances,unit},samples,&mut extent,b)?;
            }
        }
    }
    // Port pairs refer to the SAME measured row. Do not zip unrelated
    // collections by ordinal. A joint signal can exist even when the two
    // marginal distributions are indistinguishable across all examples.
    let original_count=terms.len();
    let mut remaining=b.limits.work.saturating_sub(b.work)/32;
    'relations:for field in fields.iter().filter(|f|f.kind=="array"){
        let collection=input(field.path);
        let mut count=0u64;
        for sample in samples{
            count=count.checked_add(typed(sample.input,field)?.as_array().ok_or("E_TYPE: row relationship")?.len()as u64)
                .ok_or("E_LIMIT: measured relation length")?;
        }
        let cost=count.checked_mul(96).and_then(|w|w.checked_add(samples.len()as u64*256+8192))
            .ok_or("E_LIMIT: measured relation work")?;
        for (i,left) in field.row_ports.iter().enumerate().filter(|(_,r)|matches!(r.kind,"number"|"integer")){
            for right in field.row_ports.iter().skip(i+1).filter(|r|matches!(r.kind,"number"|"integer")){
                if terms.len()>=MAX_AGGREGATES||cost>remaining||b.limits.branches.saturating_sub(b.branches)<samples.len()as u64*4+32||
                    extent+65536>=b.limits.memory_bytes/12{partial=true;break 'relations}
                remaining-=cost;b.charge(cost/2,0)?;
                let (Some(a),Some(z))=(linear_unit(left.unit)?,linear_unit(right.unit)?)else{continue};
                let scale=scale_value(&a.scale)*scale_value(&z.scale);
                if !scale.is_finite()||scale<=0.0{continue}
                let unit=unit_value(dimensions(&a.dimensions,&z.dimensions,false)?)?;
                let measurements=samples.iter().map(|s|{
                    let rows=typed(s.input,field)?.as_array().ok_or("E_TYPE: measured relationship")?;
                    joint(rows,left,right,b)
                }).collect::<Result<Vec<_>>>()?;
                let u=get(variable("measuredAggregateRow"),left.path);
                let v=get(variable("measuredAggregateRow"),right.path);
                let average=|term:Value|ar("div",vec![fold(collection.clone(),constant(json!(0.0)),
                    ar("add",vec![variable("measuredAggregateAcc"),term])),size(collection.clone())]);
                let cross=ar("mul",vec![ar("sub",vec![u.clone(),variable("measuredMeanX")]),
                    ar("sub",vec![v.clone(),variable("measuredMeanY")])]);
                let covariance=json!({"op":"let","bindings":[{"name":"measuredMeanX","value":average(u.clone())},
                    {"name":"measuredMeanY","value":average(v.clone())}],"body":scaled_expression(average(cross),scale)});
                let observed=measurements.iter().map(|v|scale*v.covariance).collect();
                push(&mut terms,MeasuredNumeric{expr:covariance,values:observed,unit},samples,&mut extent,b)?;
                if left.semantic==right.semantic&&left.unit==right.unit{
                    let separation=average(ar("abs",vec![ar("sub",vec![u,v])]));
                    let observed=measurements.iter().map(|v|v.separation).collect();
                    push(&mut terms,MeasuredNumeric{expr:separation,values:observed,unit:left.unit.clone()},samples,&mut extent,b)?;
                }
            }
        }
    }
    // Keep the established reductions first. A remaining work/branch
    // share may propose a dimensionless relation even when neither
    // coordinate by itself predicts a response. No outcome is consulted.
    let old_terms=terms.len();
    let mut share=b.limits.work.saturating_sub(b.work)/64;
    'correlations:for field in fields.iter().filter(|f|f.kind=="array"){
        let mut count=0u64;
        for sample in samples{
            let n=typed(sample.input,field)?.as_array().ok_or("E_TYPE: paired observations")?.len();
            count=count.checked_add(n as u64).ok_or("E_LIMIT: paired observation extent")?;
        }
        for (i,left) in field.row_ports.iter().enumerate().filter(|(_,r)|matches!(r.kind,"number"|"integer")){
            for right in field.row_ports.iter().skip(i+1).filter(|r|matches!(r.kind,"number"|"integer")){
                if left.path.is_empty()||right.path.is_empty(){continue}
                let axis=|p:&RowPort<'_>|json!({"path":p.path,"kind":p.kind});
                let expr=json!({"op":"statistics.row-correlation","value":input(field.path),
                    "left":axis(left),"right":axis(right)});
                let cost=super::super::row_correlation::work(&expr,count)?.saturating_add(8192);
                if terms.len()>=MAX_AGGREGATES||cost>share||b.limits.branches.saturating_sub(b.branches)<=32||
                    extent+65536>=b.limits.memory_bytes/12{partial=true;break 'correlations}
                share-=cost;b.branch()?;
                let values=samples.iter().map(|s|{
                    let rows=typed(s.input,field)?.as_array().ok_or("E_TYPE: paired observations")?;
                    Ok(super::super::row_correlation::measure(&expr,rows,b)?.unwrap_or(f64::NAN))
                }).collect::<Result<Vec<_>>>()?;
                push(&mut terms,MeasuredNumeric{expr,values,unit:dimensionless()},samples,&mut extent,b)?;
            }
        }
    }
    let report=json!({"sameRowRelationships":terms.len()-original_count,"schema":"asterion.native-measured-aggregate-basis/1","collections":arrays,"typedPorts":ports,
        "terms":terms.len(),"retainedBytes":extent,"boundedFrontier":partial||terms.len()>=MAX_AGGREGATES,
        "centeredCorrelations":terms.len()-old_terms,"borrowedRows":total_rows,"additionalColumnStorage":"per-observation-summaries",
        "orderedIdentityAssumed":false,"independentAcceptance":false});
    Ok((terms,report))
}

#[derive(Clone)]
struct Factor{expr:Value,values:Vec<f64>,dimensions:BTreeMap<String,i16>,powers:Vec<i8>}
fn dimensions(a:&BTreeMap<String,i16>,z:&BTreeMap<String,i16>,divide:bool)->Result<BTreeMap<String,i16>>{
    let mut output=a.clone();
    for(axis,power)in z{
        let old=output.get(axis).copied().unwrap_or(0);
        let next=if divide{old.checked_sub(*power)}else{old.checked_add(*power)}.ok_or("E_LIMIT: compositional unit exponent")?;
        if next==0{output.remove(axis);}else{output.insert(axis.clone(),next);}
    }
    Ok(output)
}
fn is_variable(values:&[f64],samples:&[Sample<'_>])->bool{
    let mut fit=values.iter().zip(samples).filter(|(_,s)|!s.selection).map(|(x,_)|*x);
    let Some(first)=fit.next()else{return false;};
    first.is_finite()&&fit.any(|x|x!=first)
}
fn factor_size(f:&Factor,b:&Budget<'_>)->Result<u64>{
    value_bytes(&f.expr,b.limits.memory_bytes,0)?.checked_add(f.values.len()as u64*8)
        .and_then(|n|n.checked_add(f.powers.len()as u64+128)).ok_or_else(||"E_LIMIT: compositional term extent".into())
}
/// Search a bounded, typed product/quotient lattice to fourth order.
/// Unlike a pair-only search, intermediate dimensions need not equal the
/// target. No dimensional coefficient is fitted from selection evidence.
/// Intermediate exact dimension signatures remain diverse; emitted terms
/// are ordinary arithmetic ASTs that participate in the existing fit beam.
pub(super) fn higher(features:&[MeasuredNumeric],unit:&Value,samples:&[Sample<'_>],b:&mut Budget<'_>)->Result<(Vec<(Value,Vec<f64>)>,Vec<(Value,Vec<f64>)>,Value)>{
    let Some(target)=linear_unit(unit)?else{return Ok((Vec::new(),Vec::new(),json!({"state":"opaque-or-affine-target-unit","attempts":0})));};
    let mut leaves=Vec::new();
    for f in features{
        b.branch()?;
        if leaves.len()>=MAX_FACTORS{break;}
        if !is_variable(&f.values,samples)||f.values.iter().zip(samples).any(|(x,s)|!s.selection&&!x.is_finite()){continue;}
        let Some(unit)=linear_unit(&f.unit)?else{continue;};
        let scale=scale_value(&unit.scale);
        let values=f.values.iter().map(|x|x*scale).collect::<Vec<_>>();
        if values.iter().zip(samples).any(|(x,s)|!s.selection&&!x.is_finite()){continue;}
        leaves.push(Factor{expr:scaled_expression(f.expr.clone(),scale),values,dimensions:unit.dimensions,powers:vec![]});
    }
    let count=leaves.len();
    let mut storage=0u64;
    for (i,f) in leaves.iter_mut().enumerate(){f.powers=vec![0;count];f.powers[i]=1;storage=storage.checked_add(factor_size(f,b)?).ok_or("E_LIMIT: composition leaves")?;}
    let cap=b.limits.memory_bytes/12;
    if storage>cap{return Err("E_RESOURCE_EXHAUSTED: typed higher-order basis leaves".into());}
    let mut frontier=leaves.clone();let mut seen=BTreeSet::<Vec<i8>>::new();
    for f in &leaves{seen.insert(f.powers.clone());}
    let mut terms=Vec::new();let mut factors=Vec::new();let mut attempted=0usize;let mut reached=1usize;
    let mut retained=0u64;let mut capped=false;
    for order in 2..=MAX_ORDER{
        let mut next=Vec::<Factor>::new();let mut by_signature=BTreeMap::<BTreeMap<String,i16>,usize>::new();let mut next_bytes=0u64;
        let order_end=attempted.saturating_add(MAX_HIGHER_ATTEMPTS/(MAX_ORDER-1)).min(MAX_HIGHER_ATTEMPTS);
        'frontier:for f in &frontier{
            for (index,leaf) in leaves.iter().enumerate(){
                for divide in [false,true]{
                    if attempted>=order_end{capped=true;break 'frontier;}
                    attempted+=1;b.branch()?;
                    let mut powers=f.powers.clone();
                    let previous=powers[index];
                    if (divide&&previous>0)||(!divide&&previous<0){continue;}
                    powers[index]+=if divide{-1}else{1};
                    if !seen.insert(powers.clone()){continue;}
                    let dims=dimensions(&f.dimensions,&leaf.dimensions,divide)?;
                    // Keep products and quotients as actual source terms;
                    // a failed fit-domain division cannot become a law.
                    b.charge(samples.len()as u64*2+1,0)?;
                    let values=f.values.iter().zip(&leaf.values).map(|(x,y)|if divide{x/y}else{x*y}).collect::<Vec<_>>();
                    if values.iter().zip(samples).any(|(x,s)|!s.selection&&!x.is_finite()){continue;}
                    let candidate=Factor{expr:ar(if divide{"div"}else{"mul"},vec![f.expr.clone(),leaf.expr.clone()]),
                        values,dimensions:dims.clone(),powers};
                    if order>=3{
                        for (dimension,scale,dest) in [(&target.dimensions,1.0/scale_value(&target.scale),&mut terms),(&BTreeMap::new(),1.0,&mut factors)]{
                            if &dims!=dimension||dest.len()>=MAX_HIGHER_TERMS||!scale.is_finite(){continue;}
                            let term=scaled_expression(candidate.expr.clone(),scale);
                            let values=candidate.values.iter().map(|v|v*scale).collect::<Vec<_>>();
                            let bytes=value_bytes(&term,cap,0)?.checked_add(values.len()as u64*8+128).ok_or("E_LIMIT: higher-order output basis")?;
                            if retained.checked_add(bytes).is_none_or(|n|n>cap){capped=true;continue;}
                            if values.iter().zip(samples).any(|(x,s)|!s.selection&&!x.is_finite()){continue;}
                            retained+=bytes;dest.push((term,values));
                        }
                    }
                    // Bound breadth and preserve alternatives in each unit
                    // signature. A dimensionally unrelated early term cannot
                    // consume the entire intermediate frontier.
                    if order<MAX_ORDER&&next.len()<MAX_INTERMEDIATE&&by_signature.get(&dims).copied().unwrap_or(0)<24{
                        let bytes=factor_size(&candidate,b)?;
                        if storage.checked_add(next_bytes).and_then(|n|n.checked_add(bytes)).is_some_and(|n|n<=cap){
                            next_bytes+=bytes;*by_signature.entry(dims).or_default()+=1;next.push(candidate);
                        }else{capped=true;}
                    }else if order<MAX_ORDER{capped=true;}
                }
            }
        }
        reached=order;
        if next.is_empty()||attempted>=MAX_HIGHER_ATTEMPTS{break;}
        frontier=next;storage=next_bytes;for f in &leaves{storage=storage.checked_add(factor_size(f,b)?).ok_or("E_LIMIT: retained higher-order basis")?;}
    }
    let report=json!({"schema":"asterion.native-higher-order-basis/1","attempts":attempted,"sourceFactors":count,
        "maximumOrder":MAX_ORDER,"reachedOrder":reached,"targetTerms":terms.len(),"dimensionlessTerms":factors.len(),
        "boundedFrontier":capped,"fitLabelsUsed":false,"selectionLabelsUsed":false,"independentAcceptance":false});
    Ok((terms,factors,report))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn collection_mean_generalizes_across_unseen_cardinalities()->Result<()>{
        let declaration=json!([{"path":"/regions","kind":"array","semanticType":"observed-regions","unit":"1",
            "rowPorts":[{"path":"/mass","kind":"number","semanticType":"mass","unit":"kg"}]}]);
        let fields=fields(&declaration,false)?;
        let records=[json!({"regions":[{"mass":1.0},{"mass":3.0}]}),json!({"regions":[{"mass":2.0}]}),
            json!({"regions":[{"mass":2.0},{"mass":4.0},{"mass":6.0}]})];
        let samples=records.iter().enumerate().map(|(i,r)|Sample{input:r,output:r,selection:i==2,id:"observation",root:"work"}).collect::<Vec<_>>();
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:10_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let (terms,_)=aggregates(&fields,&samples,&mut b)?;
        let mean=terms.iter().find(|f|f.expr["operator"]=="div"&&f.unit=="kg").ok_or("missing actual mean law")?;
        assert_eq!(mean.values,vec![2.0,2.0,4.0]);
        let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":mean.expr});
        assert_eq!(super::super::super::execute(&program,&records[2],&mut b,&mut |_,_,_,_|Err("unexpected host call".into()))?,json!(4.0));
        Ok(())
    }
    #[test]fn streamed_large_centered_port_pairs_replay_on_real_row_values()->Result<()>{
        let declaration=json!([{"path":"/observations","kind":"array","semanticType":"measurements","unit":"1",
            "rowPorts":[{"path":"/x","kind":"number","semanticType":"position","unit":"1"},
                {"path":"/y","kind":"number","semanticType":"position","unit":"1"}]}]);
        let fields=fields(&declaration,false)?;
        let rows=(0..5000).map(|i|{
            let q=if i%2==0{1.0}else{-1.0};
            json!({"x":1e10+q,"y":1e10-2.*q})
        }).collect::<Vec<_>>();
        let record=json!({"observations":rows});
        let samples=[Sample{input:&record,output:&record,selection:false,id:"measurement",root:"work"}];
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:500_000_000,memory_bytes:128<<20,branches:1_000_000,..Default::default()},&cancel);
        let(terms,report)=aggregates(&fields,&samples,&mut b)?;
        assert_eq!(report["borrowedRows"],5000);
        let cross=terms.iter().find(|f|f.values==vec![-2.0]).ok_or("missing measured covariance")?;
        let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":cross.expr});
        let actual=super::super::super::execute(&program,&record,&mut b,&mut |_,_,_,_|Err("unexpected host call".into()))?;
        assert_eq!(actual,json!(-2.0));
        let mut small=Budget::new(operative::Limits{work:1000,memory_bytes:128<<20,..Default::default()},&cancel);
        assert!(aggregates(&fields,&samples,&mut small).is_err());
        Ok(())
    }
    #[test]fn normalized_relation_has_no_unit_and_abstains_on_constant_unseen_axis()->Result<()>{
        let declaration=json!([{"path":"/measurements","kind":"array","semanticType":"observations","unit":"1",
            "rowPorts":[{"path":"/x","kind":"number","semanticType":"time","unit":"s"},
                {"path":"/y","kind":"number","semanticType":"length","unit":"m"}]}]);
        let fields=fields(&declaration,false)?;
        let records=[
            json!({"measurements":[{"x":-1e308,"y":2e-250},{"x":0.,"y":0.},{"x":1e308,"y":-2e-250}]}),
            json!({"measurements":[{"x":0.1,"y":1.},{"x":0.1,"y":2.},{"x":0.1,"y":3.}]})
        ];
        let samples=records.iter().enumerate().map(|(i,r)|Sample{input:r,output:r,selection:i==1,id:"measurement",root:"work"}).collect::<Vec<_>>();
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:10_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let (all,report)=aggregates(&fields,&samples,&mut b)?;
        assert_eq!(report["centeredCorrelations"],1);
        let term=all.iter().find(|f|f.expr["op"]=="statistics.row-correlation").ok_or("missing dimensionless measure")?;
        assert_eq!(term.unit,"1");assert!((term.values[0]+1.).abs()<1e-12);assert!(!term.values[1].is_finite());
        check_discovered_term(&term.expr,&mut b,0)?;
        let mut invalid=term.expr.clone();invalid["right"]["path"]=json!("/x");
        assert!(check_discovered_term(&invalid,&mut b,0).is_err());
        let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},"body":term.expr});
        let actual=super::super::super::execute(&program,&records[0],&mut b,&mut |_,_,_,_|Err("unexpected host call".into()))?;
        assert_eq!(actual,json!(term.values[0]));
        assert!(super::super::super::execute(&program,&records[1],&mut b,&mut |_,_,_,_|Err("unexpected host call".into())).is_err());
        Ok(())
    }
    #[test]fn dimensional_three_factor_law_requires_intermediate_non_target_units()->Result<()>{
        let unit=|d:Value|json!({"dimensions":d,"scale":{"numerator":1,"denominator":1},"offset":{"numerator":0,"denominator":1}});
        let time=unit(json!({"time":1}));let acceleration=unit(json!({"length":1,"time":-2}));let distance=unit(json!({"length":1}));
        let empty=json!({});let samples=(0..5).map(|i|Sample{input:&empty,output:&empty,selection:i>=3,id:"observation",root:"work"}).collect::<Vec<_>>();
        let features=[MeasuredNumeric{expr:input("/acceleration"),values:vec![1.,2.,3.,5.,8.],unit:acceleration},
            MeasuredNumeric{expr:input("/time"),values:vec![2.,3.,4.,5.,6.],unit:time}];
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:10_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let (terms,_,_)=higher(&features,&distance,&samples,&mut b)?;
        assert!(terms.iter().any(|(_,v)|v==&vec![4.,18.,48.,125.,288.]));Ok(())
    }
}
