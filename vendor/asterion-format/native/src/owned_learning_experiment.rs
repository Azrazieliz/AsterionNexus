//! Signed, per-checkpoint matched interventions. Every arm borrows the same
//! immutable pre-update generation. Only the chosen update reaches lineage.
//! These are construction observations. No sealed evaluator data is consumed.
use super::*;

impl Parameters<'_> {
    #[allow(clippy::too_many_arguments)]
    pub(in super::super) fn investigate(&self,graph:&Value,stage:&Value,sample:&Value,step:u64,ordinal:u64,
        active:&BTreeSet<String>,catalog:&Rows,source:&dyn ParameterSource,parse:&Parse<'_>,
        controls:[f64;6],guard:Option<(&Value,&Value,&Value,u64)>,component:Option<u64>,b:&mut Budget,c:&AtomicBool)
        ->Result<(f64,Value)>{
        // Re-run the exact streamed forward/objective path with updates off.
        // Copies contain only authenticated descriptors. Scratch collection
        // protects the source even when it was created earlier in this slice.
        let arm=|factor:f64,attenuate:Option<&str>,choose:Option<u64>,b:&mut Budget|->Result<((f64,Option<f64>),Option<String>)>{
            b.with_live_scope(|b|{
                b.reserve(self.held)?;
                b.charge(self.held.div_ceil(16)+1,c)?;
                let mut trial=Parameters{store:self.store,rows:self.rows.clone(),held:self.held,protected:Some(&self.rows),transfer:self.transfer,deferred_optimizer:self.deferred_optimizer};
                let mut lineage=LineageBatch::default();
                let mut changed=BTreeSet::new();
                let mut policy=controls;
                if factor>0.0{
                    policy[0]*=factor;
                    trial.step(graph,stage,sample,step,ordinal,active,catalog,source,parse,policy,attenuate,
                        &mut changed,&mut lineage,b,c)?;
                }
                let none=BTreeSet::new();
                let mut observe=|g:&Value,s:&Value,x:&Value,i:u64|->Result<f64>{
                    let observed=trial.step(g,s,x,step,i,&none,catalog,source,parse,policy,None,
                        &mut changed,&mut lineage,b,c)?;
                    Ok(observed["loss"].as_f64().filter(|v|v.is_finite()).ok_or("E_NUMERIC: matched loss")?)
                };
                let fit=observe(graph,stage,sample,ordinal)?;
                let other=guard.map(|(g,s,x,i)|observe(g,s,x,i)).transpose()?;
                // Rotate only over actual non-disconnected gradients. The
                // draw depends on the signed slice index, never on loss.
                let key=if let Some(index)=choose.filter(|_|changed.len()>1){
                    b.charge(changed.len()as u64+1,c)?;
                    let key=changed.iter().nth((index%changed.len()as u64)as usize)
                        .ok_or("E_INVARIANT: isolated parameter choice")?;
                    if key.len()>512{return Err("E_LIMIT: isolated parameter identity".into())}
                    Some(key.clone())
                }else{None};
                Ok(((fit,other),key))
            })
        };
        let control=arm(0.0,None,None,b)?.0;
        let (declared,key)=arm(1.0,None,component.filter(|_|controls[0]>=2e-10),b)?;
        let reduced=if controls[0]>=2e-10{Some(arm(0.5,None,None,b)?.0)}else{None};
        let tolerance=|x:f64|1e-7*(1.0+x.abs());
        // Require strict fit gain over both controls, plus no observable
        // deterioration on the second role when one is present.
        let prefer=reduced.is_some_and(|(fit,other)|{
            fit+tolerance(control.0)<control.0.min(declared.0)&&
            match (control.1,declared.1,other){
                (Some(a),Some(z),Some(v))=>v<=a.min(z)+tolerance(a),
                (None,None,None)=>true,
                _=>false
            }
        });
        let isolated=if let Some(name)=key.as_deref(){Some(arm(1.0,Some(name),None,b)?.0)}else{None};
        let select=if let (Some((fit,guarded)),Some(half))=(isolated,reduced){
            fit+tolerance(control.0)<control.0.min(declared.0).min(half.0)&&
            match (control.1,declared.1,half.1,guarded){
                (Some(a),Some(d),Some(h),Some(v))=>v<=a.min(d).min(h)+tolerance(a),
                (None,None,None,None)=>true,
                _=>false,
            }
        }else{false};
        let factor=if prefer&&!select{0.5}else{1.0};
        let mut receipt=json!({"schema":"asterion.matched-optimizer-observation/1",
            "step":step+1,"stage":stage["name"],"sample":ordinal,
            "guard":guard.map(|(_,s,_,i)|json!({"stage":s["name"],"sample":i})),
            "noUpdate":control,"declared":declared,"halfRate":reduced,
            "declaredRate":controls[0],"selectedFactor":factor,
            "outcome":if prefer{"smaller-step-supported"}else{"inconclusive-retain-policy"},
            "independentQualification":false,"causalClaim":false});
        if let Some(index)=component{
            receipt["component"]=json!({"protocol":"component-step/1","rotation":index,"parameter":key,
                "arm":isolated,"factor":0.5,"selected":select,"clipping":"whole-gradient"});
            if select{receipt["outcome"]=json!("isolated-step-supported");}
        }
        self.prune(&Records::new(),&Records::new(),&Records::new(),b,c)?;
        Ok((factor,receipt))
    }
}
