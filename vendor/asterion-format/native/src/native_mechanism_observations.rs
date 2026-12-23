//! Admitted workloads, not an arbitrary number of observations. Source
//! grants, protected-family limits, and evidence uniqueness remain separate.
use super::*;

// One alias belongs to exactly one connected work component. Moving the
// smaller set into the larger bounds moves to log2(alias_count) per alias.
// Final order is last-touched order, matching the historical remove-and-
// append algorithm so an old discovery checkpoint retains its scope digest.
struct Family<'a>{selection:bool,last:usize,aliases:BTreeSet<&'a str>}
#[derive(Default)]
pub(super) struct Families<'a>{
    by_alias:BTreeMap<&'a str,usize>,families:Vec<Family<'a>>,ordinal:usize,
}
impl<'a> Families<'a>{
    pub(super) fn insert(&mut self,selection:bool,groups:&'a BTreeSet<String>,b:&mut Budget<'_>)->Result<()>{
        if groups.is_empty(){return Err("E_EVIDENCE: no independently identified source group".into())}
        let mut current=None;
        for alias in groups{
            b.charge(1+alias.len()as u64,0)?;
            if let Some(&index)=self.by_alias.get(alias.as_str()){
                if self.families[index].selection!=selection{
                    return Err("E_EVIDENCE: transitive original-source leakage across induction partitions".into())
                }
                current=Some(index);
            }
        }
        let mut active=if let Some(index)=current{index}else{
            self.families.push(Family{selection,last:self.ordinal,aliases:BTreeSet::new()});
            self.families.len()-1
        };
        for group in groups{
            let alias=group.as_str();
            if let Some(&index)=self.by_alias.get(alias){
                if index==active{continue}
                let mut other=index;
                if self.families[other].aliases.len()>self.families[active].aliases.len(){
                    std::mem::swap(&mut active,&mut other);
                }
                for key in std::mem::take(&mut self.families[other].aliases){
                    b.charge(1+key.len()as u64,0)?;
                    self.by_alias.insert(key,active);
                    self.families[active].aliases.insert(key);
                }
            }else{
                self.by_alias.insert(alias,active);
                self.families[active].aliases.insert(alias);
            }
        }
        self.families[active].last=self.ordinal;
        self.ordinal=self.ordinal.checked_add(1).ok_or("E_LIMIT: original lineage ordinals")?;
        Ok(())
    }
    pub(super) fn finish(mut self,b:&mut Budget<'_>)->Result<Vec<(bool,BTreeSet<&'a str>)>>{
        let count=self.families.len()as u64;
        b.charge(count.saturating_mul(count.max(1).ilog2()as u64+1),0)?;
        self.families.retain(|f|!f.aliases.is_empty());
        self.families.sort_unstable_by_key(|f|f.last);
        Ok(self.families.into_iter().map(|f|(f.selection,f.aliases)).collect())
    }
}

// Reserve linear scratch for fitted vectors, switch projections, duplicated
// search bases, replay receipts and the actual output/contrast scopes. No
// evidence is dropped to fit a grant. Each original must still be checked.
pub(super) fn workspace(packages:&[MeasuredPackage<'_>],b:&mut Budget<'_>)->Result<u64>{
    let mut bytes=0u64;
    let mut branches=0u64;
    for p in packages{
        b.check()?;
        let package=p.package.as_ref();
        let rows=package["observations"].as_array().ok_or("E_EVIDENCE: actual mechanism observations")?;
        let outputs=package["outputs"].as_array().map_or(0,Vec::len)as u64;
        let controls=package.get("controlledInterventions").and_then(Value::as_array).map_or(0,Vec::len)as u64;
        branches=branches.saturating_add(rows.len()as u64).saturating_add(controls);
        let scratch=8*(8*MAX_JOINT_TERMS+4*MAX_FIELDS+12*BEAM+MAX_SWITCHES)as u64;
        let replay=(2*(8192+p.root.len()as u64)).saturating_add(outputs.saturating_mul(4096));
        let contrasts=controls.saturating_mul(8192u64.saturating_add(outputs.saturating_mul(8192)));
        bytes=bytes.saturating_add((rows.len()as u64).saturating_mul(scratch.saturating_add(replay))).saturating_add(contrasts);
        if bytes>b.limits.memory_bytes||branches>b.limits.branches.saturating_sub(b.branches){
            return Err("E_RESOURCE_EXHAUSTED: full signed measurement roster does not fit this search grant".into())
        }
    }
    Ok(bytes)
}

// Rejected hypotheses can dwarf the actual observations: one copied root,
// ID and partition per failed row *per candidate*. Encode dense failures by
// exact zero-based ordinal in the field's complete ordered residual roster.
// A null number means a non-finite prediction, not a measured zero. Neither
// max-error acceptance nor the inventory of failures depends on this choice.
pub(super) fn rejected(candidates:&[(Candidate,f64)],target:&[f64],samples:&[Sample<'_>],
        tolerance:f64,b:&mut Budget<'_>)->Result<Vec<Value>>{
    let cap=b.limits.memory_bytes/8;
    let mut remaining=cap;
    let mut retained=Vec::new();
    let mut raw_estimate=0u64;
    let mut reject_count=0u64;
    for (candidate,selection) in candidates{
        if candidate.fit<=tolerance&&*selection<=tolerance{continue}
        reject_count+=1;
        b.charge(samples.len()as u64,0)?;
        for ((s,v),t) in samples.iter().zip(&candidate.values).zip(target){
            let d=v-t;
            if !d.is_finite()||d.abs()>tolerance{
                raw_estimate=raw_estimate.saturating_add(3072+s.id.len()as u64+s.root.len()as u64);
            }
        }
    }
    let compact=raw_estimate>cap/3;
    if compact&&reject_count.saturating_mul(8192u64.saturating_add((samples.len()as u64).saturating_mul(128)))>cap{
        return Err("E_RESOURCE_EXHAUSTED: complete numerical rejection columns".into())
    }
    for (c,e)in candidates{
        if c.fit<=tolerance&&*e<=tolerance{continue}
        b.charge(1+samples.len()as u64,0)?;
        let mut rows=Vec::new();
        let mut ordinals=Vec::new();
        let mut residuals=Vec::new();
        for (i,((s,v),t))in samples.iter().zip(&c.values).zip(target).enumerate(){
            let d=v-t;
            if d.is_finite()&&d.abs()<=tolerance{continue}
            let residual=if d.is_finite(){json!(d)}else{Value::Null};
            if compact{
                ordinals.push(json!(i));residuals.push(residual);
            }else{
                rows.push(json!({"observation":s.id,"root":s.root,"partition":if s.selection{"selection"}else{"fit"},"residual":residual}));
            }
        }
        if compact{
            let mut columns=json!({"schema":"asterion.mechanism-counterexample-columns/1",
                "ordinalBase":0,"observationRoster":"residuals","nonFiniteResidual":Value::Null});
            columns["observationOrdinals"]=Value::Array(ordinals);
            columns["signedResiduals"]=Value::Array(residuals);
            rows.push(columns);
        }
        let mut witness=json!({"body":c.expr,"fitMaximumError":if c.fit.is_finite(){json!(c.fit)}else{Value::Null},
            "selectionMaximumError":if e.is_finite(){json!(e)}else{Value::Null}});
        witness["counterexamples"]=Value::Array(rows);
        let n=value_bytes(&witness,remaining,0)?;
        b.charge(n.div_ceil(32),0)?;
        remaining=remaining.checked_sub(n).ok_or("E_RESOURCE_EXHAUSTED: complete numerical rejection inventory")?;
        retained.push(witness);
    }
    Ok(retained)
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn transitive_union_preserves_both_scope_order_and_original_partitions()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(operative::Limits::default(),&cancel);
        let sets=[vec!["a","alias-a"],vec!["b"],vec!["c"],vec!["alias-a","c"],vec!["d"],vec!["b","d"]]
            .map(|v|v.into_iter().map(str::to_string).collect::<BTreeSet<_>>());
        let mut groups=Families::default();
        for row in &sets{groups.insert(false,row,&mut b)?;}
        assert!(groups.insert(true,&sets[2],&mut b).is_err());
        assert_eq!(json!(groups.finish(&mut b)?),json!([[false,["a","alias-a","c"]],[false,["b","d"]]]));
        Ok(())
    }
    #[test]
    fn dense_failures_keep_every_ordinal_and_nonfinite_result()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:10_000_000,memory_bytes:8<<20,..Default::default()},&cancel);
        let source=vec![Value::Null;1024];
        let samples=source.iter().enumerate().map(|(i,v)|Sample{input:v,output:v,id:"o",root:"r",selection:i>=513}).collect::<Vec<_>>();
        let mut values=vec![1.;samples.len()];values[3]=0.;values[513]=f64::NAN;
        let candidate=Candidate{expr:input("/measure"),values,fit:1.,complexity:1};
        let columns=rejected(&[(candidate,f64::INFINITY)],&vec![0.;samples.len()],&samples,0.,&mut b)?;
        let c=&columns[0]["counterexamples"][0];
        assert_eq!(c["observationOrdinals"].as_array().unwrap().len(),1023);
        assert_eq!(c["observationOrdinals"][3],4);
        assert_eq!(c["observationOrdinals"][512],513);
        assert!(c["signedResiduals"][512].is_null());
        assert_eq!(c["signedResiduals"][1022],1.);
        Ok(())
    }
    #[test]
    fn observation_grant_depends_on_real_workload_not_an_ordinal_cutoff()->Result<()>{
        let cancel=AtomicBool::new(false);
        let package=json!({"observations":vec![Value::Null;1024],"outputs":[{}]});
        let rows=[MeasuredPackage{root:"signed",groups:BTreeSet::new(),package:Cow::Borrowed(&package),
            references:BTreeSet::new(),bindings:Vec::new(),observation_groups:BTreeMap::new()}];
        let mut strong=Budget::new(operative::Limits::default(),&cancel);
        let mut small=Budget::new(operative::Limits{memory_bytes:8<<20,..Default::default()},&cancel);
        let mut short=Budget::new(operative::Limits{branches:1000,..Default::default()},&cancel);
        assert!(workspace(&rows,&mut strong)?>0);
        assert!(workspace(&rows,&mut small).is_err());
        assert!(workspace(&rows,&mut short).is_err());
        Ok(())
    }
}
