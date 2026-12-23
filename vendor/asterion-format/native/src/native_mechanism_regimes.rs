//! Learn an input-dependent correction to a fit-only hypothesis. Split
//! positions, leaf values and recursion are functions of construction rows
//! only. A frozen branch without selection coverage cannot enter the beam.
use super::*;

struct Region {
    expression:Value,
    predictions:Vec<f64>,
    splits:usize,
    covered:bool,
    held:u64,
}

struct Search<'a,'s>{
    samples:&'a [Sample<'s>],
    coordinates:&'a [MeasuredNumeric],
    residual:Vec<f64>,
    remaining:u64,
    attempts:u64,
    capacity:u64,
}

impl Search<'_,'_>{
    fn region(&mut self,indices:&[usize],depth:u32,b:&mut Budget<'_>)->Result<Region>{
        b.branch()?;
        let n=self.samples.len();
        let fit=indices.iter().copied().filter(|&i|!self.samples[i].selection).collect::<Vec<_>>();
        let count=fit.len();
        let sum=fit.iter().map(|&i|self.residual[i]).sum::<f64>();
        let mean=sum/count as f64;
        let mut leaf=Region{expression:constant(json!(mean)),predictions:vec![mean;n],splits:0,
            covered:count<indices.len(),held:1024+n as u64*8};
        if count<6||depth==0||!mean.is_finite(){return Ok(leaf)}
        let sse=fit.iter().map(|&i|{let v=self.residual[i]-mean;v*v}).sum::<f64>();
        if !sse.is_finite()||sse<=f64::MIN_POSITIVE{return Ok(leaf)}
        let mut best=None;
        let mut gain=0.0;
        for (port,feature) in self.coordinates.iter().enumerate(){
            let cost=(count as u64)*(32+u64::from(count.ilog2()));
            if cost>self.remaining{break}
            self.remaining-=cost;
            b.charge(cost,0)?;
            if fit.iter().any(|&i|!feature.values[i].is_finite()){continue}
            let mut sorted=fit.clone();
            sorted.sort_unstable_by(|&i,&j|feature.values[i].total_cmp(&feature.values[j]).then(i.cmp(&j)));
            let mut left=0.0;
            for k in 1..count{
                left+=self.residual[sorted[k-1]];
                if k<3||count-k<3{continue}
                let lo=feature.values[sorted[k-1]];
                let hi=feature.values[sorted[k]];
                if hi<=lo{continue}
                self.attempts+=1;
                // Reduction in squared residual about the two means.
                let difference=left/k as f64-(sum-left)/(count-k)as f64;
                let reduction=difference*difference*(k*(count-k))as f64/count as f64;
                if reduction.is_finite()&&reduction>gain{
                    let mid=lo*0.5+hi*0.5;
                    best=Some((port,if mid>=hi||mid<lo{lo}else{mid}));
                    gain=reduction;
                }
            }
        }
        let Some((port,cut))=best else{return Ok(leaf)};
        if gain<=sse*f64::EPSILON*count as f64{return Ok(leaf)}
        let feature=&self.coordinates[port];
        let (yes,no):(Vec<_>,Vec<_>)=indices.iter().copied().partition(|&i|feature.values[i]>cut);
        let yes_region=self.region(&yes,depth-1,b)?;
        let no_region=self.region(&no,depth-1,b)?;
        let feature=&self.coordinates[port];
        let extent=value_bytes(&feature.expr,b.limits.memory_bytes,0)?;
        let held=yes_region.held.checked_add(no_region.held).and_then(|v|v.checked_add(extent+4096))
            .ok_or("E_LIMIT: residual partition expression")?;
        if held>self.capacity{return Ok(leaf)}
        for &i in &yes{leaf.predictions[i]=yes_region.predictions[i];}
        for &i in &no{leaf.predictions[i]=no_region.predictions[i];}
        leaf.expression=json!({"op":"if","condition":{"op":"compare","operator":"gt","args":[feature.expr,constant(json!(cut))]},
            "then":yes_region.expression,"else":no_region.expression});
        leaf.held=held;
        leaf.splits=yes_region.splits+no_region.splits+1;
        leaf.covered=yes_region.covered&&no_region.covered;
        Ok(leaf)
    }
}

pub(super) fn extend(beam:&mut Vec<Candidate>,coordinates:&[MeasuredNumeric],target:&[f64],
    samples:&[Sample<'_>],tolerance:f64,b:&mut Budget<'_>)->Result<Value>{
    let count=samples.iter().filter(|s|!s.selection).count();
    let capacity=b.limits.memory_bytes/64;
    let per_level=(samples.len()as u64)*128+8192;
    let depth=(b.limits.depth.min(96).saturating_sub(12)/4)
        .min((count/3).saturating_sub(1)as u32).min((capacity/per_level).min(96)as u32);
    let mut remaining=b.limits.work.saturating_sub(b.work)/12;
    let mut branches=b.limits.branches.saturating_sub(b.branches)/8;
    let mut offered=Vec::new();let mut attempted=0u64;let mut held=0u64;
    let mut uncovered=0;
    let indices=(0..samples.len()).collect::<Vec<_>>();
    // Always include the zero reference. It can expose a discontinuity
    // hidden by an overfit global law. Do not rank with selection labels.
    for seed in std::iter::once(None).chain(beam.iter().map(Some)){
        if depth==0||remaining<per_level||branches<(2*count)as u64{break}
        if seed.is_some_and(|s|s.fit<=tolerance){continue}
        let residual=target.iter().enumerate().map(|(i,&t)|if samples[i].selection{0.0}
            else{t-seed.map_or(0.0,|s|s.values[i])}).collect::<Vec<_>>();
        if residual.iter().any(|r|!r.is_finite()){continue}
        let before=b.branches;
        let mut search=Search{samples,coordinates,residual,remaining,attempts:0,capacity};
        let region=search.region(&indices,depth,b)?;
        attempted+=search.attempts;remaining=search.remaining;
        branches=branches.saturating_sub(b.branches-before);
        if region.splits==0{continue}
        if !region.covered{uncovered+=1;continue}
        let predicted=region.predictions.iter().enumerate().map(|(i,&v)|v+seed.map_or(0.0,|s|s.values[i])).collect::<Vec<_>>();
        let fit=error(&predicted,target,samples,false);
        if !fit.is_finite()||seed.is_some_and(|s|fit>=s.fit){continue}
        let seed_cost=seed.map(|s|value_bytes(&s.expr,b.limits.memory_bytes,0)).transpose()?.unwrap_or(0);
        held=held.checked_add(region.held+seed_cost+2048).ok_or("E_LIMIT: residual mechanism alternatives")?;
        if held>capacity{break}
        let expr=if let Some(seed)=seed{ar("add",vec![seed.expr.clone(),region.expression])}else{region.expression};
        check_discovered_term(&expr,b,0)?;
        let complexity=region.splits*5+seed.map_or(1,|s|s.complexity+1);
        offer(&mut offered,expr,predicted,complexity,target,samples);
    }
    let additions=offered.len();
    for candidate in offered{
        if !beam.iter().any(|old|old.expr==candidate.expr){beam.push(candidate)}
    }
    Ok(json!({"splitComparisons":attempted,"supportedAlternatives":additions,
        "uncoveredPartitions":uncovered,"minimumFitRowsPerLeaf":3,
        "selectionLabelsUsedForFit":false,"causalClaim":false}))
}
