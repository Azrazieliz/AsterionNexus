//! Global alternative-branch exclusion for the original simultaneous
//! Coulomb impact equations. Neither representative active mode, incoming
//! velocity, the local nonlinear Jacobian, nor iteration order is a premise.
use super::*;

pub(super) struct Observation {pub(super) proved:bool,pub(super) report:Value}
fn upper(x:Range)->Range{
    if x.defined{ex(x.low.abs().max(x.high.abs()))}
    else{Range::interval(f64::NEG_INFINITY,f64::INFINITY)}
}
fn is_positive(x:Range)->bool{x.defined&&x.low>0.}

fn tangent_bounds(rows:&[Vec<f64>;2],mass:&Inertia<'_>,b:&mut Budget,c:&AtomicBool)->Result<Option<(Range,Range)>>{
    let live=rows.each_ref().map(|row|row.iter().any(|v|*v!=0.));
    match live{
        [false,false]=>return Ok(Some((ex(1.),ex(1.)))),
        [true,false]|[false,true]=>{
            let row=&rows[usize::from(live[1])];
            let diagonal=column_pair(row,row,mass,b,c)?;
            return Ok(is_positive(diagonal).then_some((ex(diagonal.low),ex(diagonal.high))));
        }
        _=>(),
    }
    let a=column_pair(&rows[0],&rows[0],mass,b,c)?;
    let z=column_pair(&rows[1],&rows[1],mass,b,c)?;
    let h=column_pair(&rows[0],&rows[1],mass,b,c)?;
    if !is_positive(a)||!is_positive(z)||!h.defined{return Ok(None);}
    let trace=a.add(z);
    let gershgorin=ex(a.low.min(z.low)).sub(upper(h));
    let gershgorin_top=ex(a.high.max(z.high)).add(upper(h));
    let determinant=a.mul(z).sub(h.square());
    let by_det=determinant.div(trace);
    // For SPD H, lambda_min >= det(H)/trace(H). A positive
    // Gershgorin lower bound can instead establish SPD independently.
    let lower=gershgorin.low.max(by_det.low);
    let highest=trace.high.min(gershgorin_top.high);
    if lower.is_finite()&&highest.is_finite()&&lower>0.&&highest>=lower{
        Ok(Some((ex(lower),ex(highest))))
    }else{Ok(None)}
}

fn cross_bound(row:&[f64],i:usize,normals:&[Vec<f64>],charts:&[Option<tangent_impulse::Chart>],mass:&Inertia<'_>,
    b:&mut Budget,c:&AtomicBool)->Result<Range>{
    let mut total=ex(0.);
    for (j,other) in normals.iter().enumerate(){
        if i==j{continue;}
        b.charge(32,c)?;
        total=total.add(upper(column_pair(row,other,mass,b,c)?));
        if let Some(chart)=&charts[j]{
            for tangent in &chart.rows{total=total.add(upper(column_pair(row,tangent,mass,b,c)?));}
        }
    }
    Ok(total)
}

/// For fixed external wrenches, the material disk minimizer p(u,r) is
/// 1/m-Lipschitz in drive u, from strong monotonicity of the VI. It is
/// L/m-Lipschitz in radius r: on a sliding branch with A=H+eta I,
/// ||dp/dr||=r||A^-1 p||/(p^T A^-1 p) <= (L+eta)/(m+eta).
/// It is constant on the interior branch and continuous at r=0 and the
/// transition. Thus the local compressive normal residual has strictly
/// positive slope bound w-||c||*(||c||/m + mu*L/m) without choosing a
/// branch. The simultaneous map of independent local solves is globally
/// contractive if their directed cross-response bounds are below one.
pub(super) fn observe(normals:&[Vec<f64>],charts:&[Option<tangent_impulse::Chart>],mass:&Inertia<'_>,
    b:&mut Budget,c:&AtomicBool)->Result<Observation>{
    let n=normals.len();
    if charts.len()!=n||normals.iter().any(|row|row.len()!=mass.len())||
        charts.iter().flatten().any(|chart|chart.rows.iter().any(|row|row.len()!=mass.len())){
        return Err("E_INVARIANT: global algebraic Coulomb original coordinate rosters".into());
    }
    if charts.iter().all(Option::is_none){
        return Ok(Observation{proved:true,report:Value::Null});
    }
    b.with_live_scope(|b|{
        b.reserve(bytes(n,4096)?)?;
        let mut records=Vec::new();records.try_reserve_exact(n)?;
        let mut key=0f64;let mut all_proved=true;
        for (i,normal) in normals.iter().enumerate(){
            let w=column_pair(normal,normal,mass,b,c)?;
            let n_cross=cross_bound(normal,i,normals,charts,mass,b,c)?;
            let mut observed=json!({"sourceConstraintIndex":i,"actualNormalMobilityEnclosure":bounds(w)});
            if !is_positive(w)||!n_cross.defined{
                observed["state"]=json!("positive-normal-response-not-proved");
                all_proved=false;records.push(observed);continue;
            }
            let factor=if let Some(chart)=&charts[i]{
                let Some((m,l))=tangent_bounds(&chart.rows,mass,b,c)?else{
                    observed["state"]=json!("positive-original-tangent-mobility-not-proved");
                    all_proved=false;records.push(observed);continue;
                };
                // L1 bounds the Euclidean vector norm. Taking row sums
                // in the complete generalized impulse sup norm also
                // handles an external block at either cone boundary.
                let coupled=upper(column_pair(normal,&chart.rows[0],mass,b,c)?)
                    .add(upper(column_pair(normal,&chart.rows[1],mass,b,c)?));
                let tangent_cross=cross_bound(&chart.rows[0],i,normals,charts,mass,b,c)?
                    .add(cross_bound(&chart.rows[1],i,normals,charts,mass,b,c)?);
                let tangent_response=if chart.rows.iter().flatten().all(|v|*v==0.){ex(0.)}
                    else{coupled.div(m).add(ex(chart.coefficient).mul(l.div(m)))};
                let margin=w.sub(coupled.mul(tangent_response));
                observed["originalLocalTangentialMobilityLower"]=json!(m.low);
                observed["originalLocalTangentialMobilityUpper"]=json!(l.high);
                observed["normalTangentCouplingNormUpper"]=json!(coupled.defined.then_some(coupled.high));
                observed["compressiveNormalResidualSlopeLower"]=json!(margin.defined.then_some(margin.low));
                if !is_positive(margin)||!tangent_cross.defined{
                    observed["state"]=json!("global-sticking-sliding-normal-order-not-proved");
                    all_proved=false;records.push(observed);continue;
                }
                let normal_response=n_cross.add(coupled.div(m).mul(tangent_cross)).div(margin);
                let material_response=tangent_cross.div(m).add(tangent_response.mul(normal_response));
                if !normal_response.defined||!material_response.defined{
                    observed["state"]=json!("unbounded-directed-coulomb-cross-response");
                    all_proved=false;records.push(observed);continue;
                }
                ex(normal_response.high.max(material_response.high))
            }else{n_cross.div(w)};
            let proved=factor.defined&&factor.high<1.;
            all_proved&=proved;
            key=key.max(if factor.defined{factor.high}else{1.});
            observed["state"]=json!(if proved{"strict-global-block-response"}else{"possible-competing-global-response"});
            observed["worstOtherBlocksImpulseResponseUpper"]=json!(factor.defined.then_some(factor.high));
            records.push(observed);
        }
        Ok(Observation{proved:all_proved,report:json!({"schema":"asterion.native-global-algebraic-coulomb-branch-observation/1",
            "state":if all_proved{"proved-unique-across-all-active-coulomb-regimes"}else{"global-competing-regimes-not-excluded"},
            "actualDirectedGlobalContractionUpper":all_proved.then_some(key),"signedCompleteOriginalContactCount":n,
            "neitherRepresentativeModeNorSeedIsAPremise":true,"originalSourceBlocks":records})})
    })
}

fn sticking_alternative(normals:&[Vec<f64>],charts:&[Option<tangent_impulse::Chart>],active:&[usize],
    demand:&[Range],incoming:&[Range],mass:&Inertia<'_>,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    b.with_live_scope(|b|{
        let result=match joint_sticking(normals,charts,active,demand,incoming,None,mass,b,c){
            Ok(value)=>value,
            Err(error) if matches!(error.to_string().as_str(),
                "E_EVIDENCE: exact-root active contact Gram does not prove a positive independent pivot"|
                "E_EVIDENCE: exact-root active kinetic block produced an unbounded load")=>return Ok(None),
            Err(error)=>return Err(error),
        };
        let mut proof=Vec::new();proof.try_reserve_exact(normals.len())?;
        for (i,row) in normals.iter().enumerate(){
            let support=active.binary_search(&i).is_ok();
            if support&&!is_positive(result.normals[i]){return Ok(None);}
            let mut relative_slack=demand[i].neg();
            for (j,other) in normals.iter().enumerate(){
                relative_slack=relative_slack.add(column_pair(row,other,mass,b,c)?.mul(result.normals[j]));
                if let (Some((load,_)),Some(chart))=(result.tangents[j],charts[j].as_ref()){
                    for axis in 0..2{
                        relative_slack=relative_slack.add(column_pair(row,&chart.rows[axis],mass,b,c)?.mul(load[axis]));
                    }
                }
            }
            if !relative_slack.defined||(!support&&relative_slack.low<0.){return Ok(None);}
            let mut cone=Value::Null;
            if let Some(chart)=&charts[i]{
                let (p,_)=result.tangents[i].ok_or("E_INVARIANT: actual alternative sticking source tangent")?;
                if support{
                    let radius=ex(chart.coefficient).mul(result.normals[i]);
                    let strength=p[0].square().add(p[1].square());
                    let radius2=radius.square();
                    // Strict interior is important: zero-slip boundary
                    // contact is not evidence of a separate sliding mode.
                    if !is_positive(radius)||!strength.defined||!radius2.defined||strength.high>=radius2.low{return Ok(None);}
                    cone=json!({"strictInterior":true,"physicalRadius":bounds(radius),"physicalTangentLoads":p.map(bounds)});
                }
            }
            proof.push(json!({"sourceConstraintIndex":i,"activeNormal":support,"physicalNormalLoad":bounds(result.normals[i]),
                "physicalNormalSlack":bounds(relative_slack),"strictStickingContact":cone}));
        }
        Ok(Some(json!({"schema":"asterion.native-distinct-sticking-algebraic-branch/1",
            "activeNormalConstraintIndices":active,"originalContactResponses":proof,
            "actualDirectedCombinedKineticSystem":result.proof,
            "authorizesOperation":false})))
    })
}

/// This is intentionally a one-sided independent search. A verified
/// alternate is definite ambiguity; failure to find an all-sticking
/// alternate says nothing about additional nonlinear slipping roots.
pub(super) fn observe_sticking_alternatives(observation:&mut Observation,normals:&[Vec<f64>],charts:&[Option<tangent_impulse::Chart>],
    current:&[usize],representatives:&[&Value],demand:&[Range],incoming:&[Range],mass:&Inertia<'_>,grant:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let n=normals.len();
    let exhaustive=u32::try_from(n).ok().and_then(|width|1usize.checked_shl(width)).and_then(|all|all.checked_sub(1))
        .filter(|&count|count<=grant);
    let currently_sliding=current.iter().any(|&i|charts[i].is_some()&&representatives[i]["kind"]=="sliding");
    let maximum=exhaustive.unwrap_or(grant.min(n.checked_add(1).ok_or("E_LIMIT: algebraic branch probe frontier")?));
    let mut attempted=0usize;
    for index in 0..maximum{
        b.charge(192,c)?;
        let proof=b.with_live_scope(|b|{
            b.reserve(bytes(n,16)?)?;
            let active=if exhaustive.is_some(){
                let mask=index+1;
                (0..n).filter(|i|mask&(1usize<<*i)!=0).collect::<Vec<_>>()
            }else if index==0{current.to_vec()}else{
                let changed=index-1;
                (0..n).filter(|&i|current.binary_search(&i).is_ok()!=(i==changed)).collect::<Vec<_>>()
            };
            if active.is_empty()||active==current&&!currently_sliding{return Ok(None);}
            attempted+=1;
            sticking_alternative(normals,charts,&active,demand,incoming,mass,b,c)
        })?;
        if let Some(proof)=proof{
            let retained=super::super::super::super::held(&proof,b,c)?;
            b.reserve(retained)?;
            observation.report["state"]=json!("competing-original-active-regimes-certified");
            observation.report["independentAlternativeBranch"]=proof;
            break;
        }
    }
    observation.report["independentStickingAlternativeSearch"]=json!({"actualDistinctSupportCandidatesChecked":attempted,
        "signedCandidateGrant":grant,"modeScope":"strict-all-sticking-active-subsets-only",
        "allSubsetsWithinEnumerationGrant":exhaustive.is_some(),"noAlternateResultProvesGlobalUniqueness":false});
    Ok(())
}
