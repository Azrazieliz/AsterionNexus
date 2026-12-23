//! Independently observe authored graph-ordered spatial actions. A
//! program can repeat actions or observe different contacts concurrently;
//! they are verified on the same actual native mechanical trajectory.
use super::{anchor,boundary,bytes,clock_projection,controls,distance_json,nonlinear,norm2,observe_transformed_segment,prove,relative,
    shape,threshold,visibility,facing,material_lock,Gate,Budget,Range,Result,Value,ZERO};
use serde_json::json;
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
struct Plan<'a>{actions:&'a[Value],precedence:&'a[Value]}
fn plan(value:&Value,maximum:usize)->Result<Plan<'_>>{
    if !shape(value,&["schema","id","actions","precedence"])||value["schema"]!="asterion.spatial-anchor-action-program/1"
        ||value["id"].as_str().is_none_or(str::is_empty){
        return Err("E_TYPE: actual typed spatial action program and precedence relations".into());
    }
    let actions=value["actions"].as_array().filter(|v|!v.is_empty()&&v.len()<=maximum)
        .ok_or("E_SCOPE: actual finite authored spatial action catalog")?;
    let count=actions.len().checked_mul(actions.len()).ok_or("E_LIMIT: actual spatial action precedence extent")?;
    let precedence=value["precedence"].as_array().filter(|v|v.len()<=count).ok_or("E_SCOPE: actual authored spatial action precedence")?;
    Ok(Plan{actions,precedence})
}
fn window(action:&Value,times:&[Value],b:&mut Budget,c:&AtomicBool)->Result<(usize,usize)>{
    let required=["id","kind","actor","target","window","distance"];
    let actual=action.as_object().ok_or("E_TYPE: actual typed spatial action window")?;
    if !required.iter().all(|key|actual.contains_key(*key))||actual.keys().any(|key|
        !required.contains(&key.as_str())&&!matches!(key.as_str(),"solverConstraint"|"visibility"|"facing"|"mechanicalSupport"|"materialLock"))||action["id"].as_str().is_none_or(str::is_empty)
        ||!shape(&action["window"],&["start","end"])||!shape(&action["distance"],&["nearMetres","farMetres"]){
        return Err("E_TYPE: actual typed spatial action, bound material anchors and exact window".into());
    }
    if let Some(solver)=action.get("solverConstraint").filter(|v|!v.is_null()){
        let kind=action["kind"].as_str().ok_or("E_TYPE: actual action kind")?;
        let moving=matches!(kind,"approach"|"separate");
        let fields=if moving{shape(solver,&["schema","marginMetres","residualScale","looseMetres"])}
            else{shape(solver,&["schema","marginMetres","residualScale"])};
        let margin=super::real(&solver["marginMetres"])?;
        let near=super::real(&action["distance"]["nearMetres"])?;
        let far=super::real(&action["distance"]["farMetres"])?;
        let upper=matches!(kind,"hold"|"approach");
        let separation=if upper{near-margin}else{far+margin};
        if !fields||solver["schema"]!="asterion.spatial-distance-solver-authority/1"||
            !matches!(kind,"hold"|"clear"|"approach"|"separate")||margin<=0.||super::real(&solver["residualScale"])?<=0.||
            near<=0.||far<=near||!separation.is_finite()||
            (upper&&(separation<=0.||separation>=near))||(!upper&&separation<=far){
            return Err("E_TYPE: actual authorized spatial distance solver envelope".into());
        }
        if moving{
            let loose=super::real(&solver["looseMetres"])?;
            if (upper&&loose<=far)||(!upper&&(loose<=0.||loose>=near)){
                return Err("E_TYPE: actual relaxed starting envelope for spatial motion".into());
            }
        }
    }
    if let Some(scope)=action.get("facing").filter(|v|!v.is_null()){facing::check(scope)?;}
    if let Some(scope)=action.get("materialLock").filter(|v|!v.is_null()){
        if action["kind"]!="hold"{return Err("E_SCOPE: a relative material lock requires an explicit hold phase".into())}
        material_lock::check(scope)?;
    }
    if let Some(scope)=action.get("mechanicalSupport").filter(|v|!v.is_null()){
        let single=scope["schema"]=="asterion.native-load-bearing-hold/1";
        let handoff=scope["schema"]=="asterion.native-load-bearing-handoff/1";
        let valid=if single{
            shape(scope,&["schema","constraint","minimumNewtons"])&&scope["constraint"].as_str().is_some_and(|s|!s.is_empty())
        }else if handoff{
            shape(scope,&["schema","constraints","minimumNewtons"])&&scope["constraints"].as_array().is_some_and(|rows|
                (2..=64).contains(&rows.len())&&rows.iter().all(|id|id.as_str().is_some_and(|s|!s.is_empty()&&s.len()<=256))
                &&rows.windows(2).all(|pair|pair[0].as_str()<pair[1].as_str()))
        }else if scope["schema"]=="asterion.native-aggregate-load-bearing-hold/1"{
            shape(scope,&["schema","supports","minimumNewtons"])&&scope["supports"].as_array().is_some_and(|rows|
                (2..=64).contains(&rows.len())&&rows.iter().all(|row|shape(row,&["constraint","target"])
                    &&row["constraint"].as_str().is_some_and(|v|!v.is_empty()&&v.len()<=256)
                    &&shape(&row["target"],&["component","triangle"])
                    &&row["target"]["component"].as_str().is_some_and(|v|!v.is_empty()&&v.len()<=256)
                    &&row["target"]["triangle"].as_u64().is_some())
                &&rows.windows(2).all(|pair|pair[0]["constraint"].as_str()<pair[1]["constraint"].as_str()))
        }else{false};
        if action["kind"]!="hold"||!valid||super::real(&scope["minimumNewtons"])?<=0.{
            return Err("E_SCOPE: mechanically load-bearing hold requires exact signed finite support constraints".into());
        }
    }
    let start=boundary(times,&action["window"]["start"],b,c)?;
    let end=boundary(times,&action["window"]["end"],b,c)?;
    if start>=end{return Err("E_CLOCK: actual spatial action interval is empty or reversed".into());}
    Ok((start,end))
}
pub(super) fn extent(value:&Value,times:&[Value],maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<(usize,usize)>{
    let plan=plan(value,maximum)?;let mut start=times.len();let mut end=0;
    for action in plan.actions{
        let (a,z)=window(action,times,b,c)?;start=start.min(a);end=end.max(z);
    }
    Ok((start,end))
}
// A handoff is certified from the combined geometry-and-force receipt,
// not from the geometry row alone. A loading interval may change its
// named supporting constraint without claiming a net force direction or
// adding two reactions whose normals need not agree.
fn handoff_support(scope:&Value,pair:[usize;2],certified:&[Value],start:usize,end:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let minimum=super::real(&scope["minimumNewtons"])?;
    let wanted=scope["constraints"].as_array().ok_or("E_SCOPE: exact signed handoff constraint roster")?;
    let actual_pair=json!(pair);let mut lower=f64::INFINITY;let mut checked=0usize;let mut complete=true;
    for frame in certified.get(start..end).ok_or("E_BINDING: actual support handoff frame extent")?{
        b.charge(96,c)?;
        let proof=&frame["continuousVerification"]["continuousManifoldForceBalance"];
        let valid=proof["state"]=="proved"&&proof["coverageComplete"]==true&&proof["solverMultipliersUsed"]==false&&
            proof["finiteSupportClockConstrained"]==true;
        let (Some(ids),Some(rows))=(proof["constraintIds"].as_array(),proof["intervals"].as_array().filter(|v|!v.is_empty()))else{
            complete=false;continue;
        };
        if !valid{complete=false;continue;}
        let (mut clock,mut covered)=(0.,true);
        for row in rows{
            b.charge(96,c)?;
            let limits=&row["parameter"];
            let (Some(left),Some(right))=(limits[0].as_f64(),limits[1].as_f64())else{covered=false;break;};
            if left!=clock||!right.is_finite()||right<=left||right>1.||row["state"]!="proved"{covered=false;break;}
            clock=right;
            let Some(seats)=row["actualFiniteLoadSupport"].as_array()else{covered=false;break;};
            let mut observed=0f64;
            for seat in seats{
                b.charge(48,c)?;
                let candidate=&seat["constraint"];
                b.charge(u64::try_from(wanted.len().checked_mul(282).ok_or("E_LIMIT: support roster matching")?)?,c)?;
                if seat["actualTriangles"]!=actual_pair||!wanted.contains(candidate){continue;}
                let (Some(from),Some(until))=(seat["sourceParameter"][0].as_f64(),seat["sourceParameter"][1].as_f64())else{continue;};
                if !from.is_finite()||!until.is_finite()||from>left||until<right{continue;}
                b.charge(u64::try_from(ids.len().checked_mul(282).ok_or("E_LIMIT: independent support dual matching")?)?,c)?;
                let mut candidates=ids.iter().enumerate().filter(|(_,name)|*name==candidate);
                let Some((index,_))=candidates.next()else{continue;};
                if candidates.next().is_some(){continue;}
                let dual=&row["dualCoefficientsNewtons"][index];
                if *dual!=seat["normalLoadNewtons"]{continue;}
                let (Some(lo),Some(hi))=(dual[0].as_f64(),dual[1].as_f64())else{continue;};
                if lo.is_finite()&&hi.is_finite()&&hi>=lo&&lo>=minimum{observed=observed.max(lo);}
            }
            if observed<minimum{covered=false;break;}
            lower=lower.min(observed);checked+=1;
        }
        complete&=covered&&clock==1.;
    }
    Ok(json!({"complete":complete&&checked>0,"signedConstraintRoster":wanted,"actualFacePair":pair,
        "minimumRequestedNormalSupportNewtons":minimum,
        "minimumIndependentlyRecoveredSupportNewtons":(complete&&checked>0).then_some(lower),
        "checkedContinuousForceCells":checked,"solverMultipliersUsed":false,
        "scope":"at least one enrolled and independently recovered normal support on this actual face pair throughout every force cell; no force sum, grasp or torque inferred"}))
}
// A combined solver receipt is indivisible: its exact member roster
// must match the independently enrolled actor/support pairs throughout
// the interval. An action can claim a total but never an individual load.
fn aggregate_support(scope:&Value,action:&Value,geometry:&Value,certified:&[Value],start:usize,end:usize,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.with_live_scope(|b|{
        let minimum=super::real(&scope["minimumNewtons"])?;
        let roster=scope["supports"].as_array().filter(|v|(2..=64).contains(&v.len()))
            .ok_or("E_SCOPE: closed finite aggregate support roster")?;
        let triangles=geometry["triangles"].as_array().ok_or("E_BINDING: actual held-face universe")?;
        let locate=|anchor:&Value,b:&mut Budget|->Result<usize>{
            let mut selected=None;
            for (i,t) in triangles.iter().enumerate(){
                b.charge(96,c)?;
                if t["source"]["component"]==anchor["component"]&&t["source"]["triangle"]==anchor["triangle"]&&selected.replace(i).is_some(){
                    return Err("E_BINDING: duplicate active aggregate support face".into());
                }
            }
            selected.ok_or_else(||"E_BINDING: missing enrolled aggregate support face".into())
        };
        let actor=locate(&action["actor"],b)?;
        let primary=locate(&action["target"],b)?;
        b.reserve(8192)?;
        let mut pairs=BTreeMap::new();let mut targets=BTreeSet::new();
        for row in roster{
            let target=locate(&row["target"],b)?;
            let id=row["constraint"].as_str().ok_or("E_BINDING: actual enrolled aggregate constraint name")?;
            if !targets.insert(target)||target==actor||pairs.insert(id,[target.min(actor),target.max(actor)]).is_some(){
                return Err("E_BINDING: each aggregate support must bind a distinct opposing triangle".into());
            }
        }
        if !targets.contains(&primary){return Err("E_SCOPE: aggregate omits the action's actual primary support".into());}
        let mut observed=f64::INFINITY;let mut checked=0usize;let mut all=true;
        for frame in certified.get(start..end).ok_or("E_BINDING: aggregate support proof frame extent")?{
            b.charge(96,c)?;
            let proof=&frame["continuousVerification"]["continuousManifoldForceBalance"];
            let Some(rows)=proof["intervals"].as_array().filter(|v|!v.is_empty())else{all=false;break;};
            if proof["state"]!="proved"||proof["coverageComplete"]!=true||proof["solverMultipliersUsed"]!=false||
                proof["finiteSupportClockConstrained"]!=true{all=false;break;}
            let mut cursor=0.;
            for row in rows{
                b.charge(96,c)?;
                let (Some(left),Some(right))=(row["parameter"][0].as_f64(),row["parameter"][1].as_f64())else{all=false;break;};
                if left!=cursor||!right.is_finite()||right<=left||right>1.||row["state"]!="proved"{all=false;break;}
                cursor=right;
                let Some(groups)=row["combinedFiniteNormalReaction"].as_array()else{all=false;break;};
                let Some(seats)=row["actualFiniteLoadSupport"].as_array()else{all=false;break;};
                let mut hit=None;
                for group in groups{
                    b.charge(96,c)?;
                    if group["individualAllocation"]!="indeterminate"||group["basis"]!="identical exact affine generalized normal columns"{continue;}
                    let (Some(ids),Some(actual))=(group["constraints"].as_array(),group["actualTriangles"].as_array())else{continue;};
                    if ids.len()!=pairs.len()||actual.len()!=pairs.len(){continue;}
                    let valid=b.with_live_scope(|b|->Result<bool>{
                        let mut examined=BTreeSet::new();
                        for (id,face) in ids.iter().zip(actual){
                            b.charge(160,c)?;b.reserve(64)?;
                            let Some(id)=id.as_str()else{return Ok(false);};
                            if pairs.get(id).is_none_or(|pair|face.as_array().is_none_or(|ids|ids.len()!=2||
                                ids[0].as_u64()!=Some(pair[0]as u64)||ids[1].as_u64()!=Some(pair[1]as u64)))||
                                !examined.insert(id){return Ok(false);}
                            let mut matches=0usize;
                            for seat in seats{
                                b.charge(48,c)?;
                                if seat["constraint"]==id&&seat["actualTriangles"]==*face&&seat["combinedNormalReactionGroup"]==group["group"]
                                    &&seat["normalLoadNewtons"].is_null()&&seat["sourceParameter"][0].as_f64().is_some_and(|v|v.is_finite()&&v<=left)
                                    &&seat["sourceParameter"][1].as_f64().is_some_and(|v|v.is_finite()&&v>=right){matches+=1;}
                            }
                            if matches!=1{return Ok(false);}
                        }
                        Ok(true)
                    })?;
                    if !valid{continue;}
                    let (Some(lo),Some(hi))=(group["totalNormalLoadNewtons"][0].as_f64(),group["totalNormalLoadNewtons"][1].as_f64())else{all=false;break;};
                    if !lo.is_finite()||!hi.is_finite()||hi<lo||hit.replace(lo).is_some(){all=false;break;}
                }
                let Some(lower)=hit else{all=false;break;};
                if !all||lower<minimum{all=false;break;}
                observed=observed.min(lower);checked+=1;
            }
            if cursor!=1.{all=false;}
            if !all{break;}
        }
        Ok(json!({"complete":all&&checked>0,"minimumRequestedNormalSupportNewtons":minimum,
            "minimumIndependentlyRecoveredSupportNewtons":(all&&checked>0).then_some(observed),
            "signedCombinedSupport":roster,"individualAllocation":"indeterminate",
            "checkedContinuousForceCells":checked,"solverMultipliersUsed":false,
            "scope":"one independently recovered total normal reaction at a time; no named individual support load, force sum, grasp or torque inferred"}))
    })
}
fn support(scope:&Value,action:&Value,geometry:&Value,certified:&[Value],start:usize,end:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    if scope["schema"]=="asterion.native-aggregate-load-bearing-hold/1"{
        return aggregate_support(scope,action,geometry,certified,start,end,b,c);
    }
    let law=&scope["constraint"];let minimum=super::real(&scope["minimumNewtons"])?;
    let triangles=geometry["triangles"].as_array().ok_or("E_BINDING: signed load-bearing triangle universe")?;
    let mut pair=[usize::MAX;2];
    for (i,triangle) in triangles.iter().enumerate(){
        b.charge(32,c)?;
        for (axis,anchor) in [&action["actor"],&action["target"]].into_iter().enumerate(){
            if triangle["source"]["component"]==anchor["component"]&&triangle["source"]["triangle"]==anchor["triangle"]{
                if pair[axis]!=usize::MAX{return Err("E_BINDING: ambiguous actual load-bearing oriented face".into());}
                pair[axis]=i;
            }
        }
    }
    if pair.contains(&usize::MAX)||pair[0]==pair[1]{return Err("E_BINDING: complete distinct load-bearing material faces".into());}
    pair.sort_unstable();
    if scope["schema"]=="asterion.native-load-bearing-handoff/1"{return handoff_support(scope,pair,certified,start,end,b,c);}
    let mut load=f64::INFINITY;let mut complete=true;let mut checked=0usize;
    for frame in certified.get(start..end).ok_or("E_BINDING: actual mechanical hold proof interval extent")?{
        b.charge(64,c)?;
        let proof=&frame["continuousVerification"];
        let mut adjacent=None;
        if let Some(rows)=proof["geometry"]["pairs"].as_array(){for row in rows{
            b.charge(8,c)?;
            if row["triangles"]==json!(pair){adjacent=Some(row);break;}
        }}
        let geometric=adjacent.is_some_and(|row|row["state"]=="proved"&&row["coverageComplete"]==true);
        let allowed_paths=["/coplanarContactWitness/admittedConstraint","/parallelThicknessEnvelope/admittedConstraint",
            "/exactRotatingAnchorEnvelope/admittedConstraint","/exactFiniteEnvelope/admittedConstraint",
            "/exactMovingAnchorEnvelope/admittedConstraint","/exactNormalizedAnchorEnvelope/admittedConstraint",
            "/movingAnchoredEdgeContact/admittedConstraint"];
        let mut bound_pair=geometric;
        if let Some(rows)=adjacent.and_then(|row|row["intervals"].as_array()).filter(|v|!v.is_empty()){
            for row in rows{
                b.charge(36,c)?;
                bound_pair&=allowed_paths.iter().any(|path|row.pointer(path)==Some(law));
            }
        }else{bound_pair=false;}
        let continuous=&proof["continuousManifoldForceBalance"];
        let index=continuous["constraintIds"].as_array().and_then(|v|v.iter().position(|id|id==law));
        if !bound_pair||continuous["state"]!="proved"||continuous["coverageComplete"]!=true||continuous["solverMultipliersUsed"]!=false{
            complete=false;continue;
        }
        let Some(index)=index else{complete=false;continue};
        if let Some(rows)=continuous["intervals"].as_array().filter(|v|!v.is_empty()){
            for row in rows{
                b.charge(48,c)?;
                let lower=row["dualCoefficientsNewtons"].as_array().and_then(|v|v.get(index))
                    .and_then(|v|v[0].as_f64());
                if row["state"]!="proved"||lower.is_none_or(|v|!v.is_finite()||v<minimum){
                    complete=false;
                }else if let Some(value)=lower{load=load.min(value);checked+=1;}
            }
        }else{complete=false;}
    }
    Ok(json!({"complete":complete&&checked>0,"signedConstraint":law,"actualFacePair":pair,
        "minimumRequestedNormalSupportNewtons":minimum,"minimumIndependentlyRecoveredSupportNewtons":load.is_finite().then_some(load),
        "checkedContinuousForceCells":checked,"solverMultipliersUsed":false,
        "scope":"normal load on independently bound actual material face pair; no grasp, torque or transfer inferred"}))
}

#[cfg(test)]
fn observe(value:&Value,geometry:&Value,times:&[Value],states:&[Value],cubic:bool,depth:u32,min:f64,maximum:usize,
    program:&Value,view:&Value,viewport:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    observe_with_mask(value,geometry,times,states,cubic,depth,min,maximum,program,view,viewport,None,&[],b,c)
}
pub(super) fn observe_with_mask(value:&Value,geometry:&Value,times:&[Value],states:&[Value],cubic:bool,depth:u32,min:f64,maximum:usize,
    program:&Value,view:&Value,viewport:&Value,masks:Option<&visibility::MaskTimeline<'_>>,certified:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let baseline=b.live_bytes;
    let result=(||->Result<_>{
        let Plan{actions,precedence}=plan(value,maximum)?;
        b.reserve(bytes(actions.len(),8192)?.checked_add(bytes(precedence.len(),512)?).ok_or("E_LIMIT: actual spatial action observation")?)?;
        let mut schedules=BTreeMap::new();let mut ordered=Vec::new();ordered.try_reserve_exact(actions.len())?;
        for action in actions{
            b.charge(16,c)?;
            let id=action["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_SCOPE: unique actual spatial action identity")?;
            let timing=window(action,times,b,c)?;
            if schedules.insert(id,timing).is_some(){return Err("E_SCOPE: repeated spatial action identity".into());}
            ordered.push(timing);
        }
        let mut certified_links=Vec::new();let mut used=BTreeSet::new();let mut complete=true;
        for link in precedence{
            b.charge(48,c)?;
            if !shape(link,&["before","after"]){return Err("E_SCOPE: actual spatial precedence edge".into());}
            let a=link["before"].as_str().ok_or("E_SCOPE: retained predecessor action")?;
            let z=link["after"].as_str().ok_or("E_SCOPE: retained successor action")?;
            let before=schedules.get(a).ok_or("E_BINDING: unknown predecessor action")?;
            let after=schedules.get(z).ok_or("E_BINDING: unknown successor action")?;
            if !used.insert((a,z)){return Err("E_SCOPE: repeated retained action precedence edge".into());}
            let passed=before.1<=after.0;
            complete&=passed;
            certified_links.push(json!({"before":a,"after":z,"ordered":passed,
                "predecessorEnd":&times[before.1],"successorStart":&times[after.0]}));
        }
        let mut observed=Vec::new();
        for (request,(start,end)) in actions.iter().zip(ordered){
            let live=b.live_bytes;
            let kind=request["kind"].as_str().ok_or("E_TYPE: actual spatial action kind")?;
            let gate=match kind{"approach"=>Gate::Closing,"separate"=>Gate::Opening,"hold"=>Gate::Hold,"clear"=>Gate::Clear,
                _=>return Err("E_TYPE: unsupported spatial action relation".into())};
            if request["actor"]["component"]==request["target"]["component"]&&request["actor"]["triangle"]==request["target"]["triangle"]{
                return Err("E_SCOPE: actual spatial action needs separate bound material faces".into());
            }
            let a=anchor(&request["actor"],geometry,program,b,c)?;
            let z=anchor(&request["target"],geometry,program,b,c)?;
            let band=threshold(&request["distance"]["nearMetres"],&request["distance"]["farMetres"],depth,min,maximum)?;
            let mut first=ZERO;let mut last=ZERO;let mut covered=true;let mut visited=0usize;
            for step in start..end{
                b.charge(512,c)?;
                let (time,dt)=clock_projection(&times[step],&times[step+1])?;
                let (initial,final_,proof,count)=if nonlinear(&a)||nonlinear(&z){
                    observe_transformed_segment(&a,&z,&states[step],&states[step+1],time,dt,cubic,gate,&band,program,b,c)?
                }else{
                    let curve=relative(controls(&a,&states[step],&states[step+1],dt,cubic)?,
                        controls(&z,&states[step],&states[step+1],dt,cubic)?);
                    let (proof,count)=prove(&curve,gate,&band,b,c)?;
                    (norm2(curve[0]),norm2(curve[3]),proof,count)
                };
                if step==start{first=initial;}last=final_;
                covered&=proof;visited=visited.checked_add(count).ok_or("E_LIMIT: actual spatial action subdivisions")?;
            }
            let endpoints=first.defined&&last.defined&&match gate{
                Gate::Closing=>first.low>band.far.high&&last.high<band.near.low,
                Gate::Opening=>first.high<band.near.low&&last.low>band.far.high,
                Gate::Hold=>first.high<band.near.low&&last.high<band.near.low,
                Gate::Clear=>first.low>band.far.high&&last.low>band.far.high,
            };
            let visibility=request.get("visibility").filter(|v|!v.is_null()).map(|scope|->Result<Value>{
                let bound=visibility::Scope::read_action(scope,request,&a,&z,geometry,view,viewport,b,c)?;
                visibility::observe(&bound,geometry,times,states,start,end,cubic,program,depth,min,maximum,masks,b,c)
            }).transpose()?;
            let facing=request.get("facing").filter(|v|!v.is_null()).map(|scope|
                facing::observe(scope,request,geometry,times,states,start,end,cubic,program,depth,min,maximum,b,c)).transpose()?;
            let material_lock=request.get("materialLock").filter(|v|!v.is_null()).map(|scope|
                material_lock::observe(scope,request,geometry,times,states,start,end,cubic,program,depth,min,maximum,b,c)).transpose()?;
            let physical=request.get("mechanicalSupport").filter(|v|!v.is_null()).map(|scope|
                support(scope,request,geometry,certified,start,end,b,c)).transpose()?;
            let proved=endpoints&&covered&&visibility.as_ref().is_none_or(|value|value["complete"]==true)
                &&facing.as_ref().is_none_or(|value|value["complete"]==true)
                &&material_lock.as_ref().is_none_or(|value|value["complete"]==true)
                &&physical.as_ref().is_none_or(|value|value["complete"]==true);
            complete&=proved;
            let proof=json!({"id":request["id"],"kind":kind,"state":if proved{"proved"}else{"unresolved"},
                "geometricVisibility":visibility,"materialFacing":facing,"relativeMaterialLock":material_lock,"mechanicalSupport":physical,
                "clock":{"start":&times[start],"end":&times[end],"units":"s"},"solverIntervals":end-start,
                "visitedSubcells":visited,"endpointsProved":endpoints,"fullIntervalPredicateProved":covered,
                "startDistanceSquaredMetres":distance_json(first),"endDistanceSquaredMetres":distance_json(last)});
            b.live_bytes=live;
            let retained=super::super::held(&proof,b,c)?;b.reserve(retained.checked_add(128).ok_or("E_LIMIT: actual action proof row")?)?;
            observed.push(proof);
        }
        Ok(json!({"id":value["id"],"complete":complete,"observed":observed,"observedPrecedence":certified_links,
            "model":"variable-native-spatial-action-graph","independentHoldNormalLoadObserved":observed.iter().any(|v|v["mechanicalSupport"]["complete"]==true),
            "graspProved":false}))
    })();
    b.live_bytes=baseline;
    if let Ok(value)=&result{let retained=super::super::held(value,b,c)?;b.reserve(retained)?;}
    result
}

#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn variable_action_does_not_pass_when_its_actual_bound_subject_is_occluded()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<26);
        let point=|position|json!({"position":position});
        let mut points=[
            point([-0.5,-0.5,0.]),point([0.5,-0.5,0.]),point([0.,0.5,0.]),
            point([0.75,-0.3,0.]),point([1.25,-0.3,0.]),point([1.,0.2,0.]),
            point([10.,-1.,1.]),point([12.,-1.,1.]),point([11.,1.,1.])];
        let model=|points:&[Value]|json!({"vertices":points.iter().enumerate().map(|(i,value)|json!({
            "position":value["position"],"source":{"component":(["subject","target","obstruction"][i/3]),"vertex":i%3}})).collect::<Vec<_>>(),
            "sourceBindings":[],"triangles":[
            {"source":{"component":"subject","triangle":0},"vertices":[0,1,2]},
            {"source":{"component":"target","triangle":0},"vertices":[3,4,5]},
            {"source":{"component":"obstruction","triangle":0},"vertices":[6,7,8]}]});
        let view=json!({"camera":{"projection":"perspective","position":[0.,0.,2.],"target":[0.,0.,0.],
            "up":[0.,1.,0.],"verticalFovDegrees":60.,"near":0.1,"far":10.}});
        let extent=json!([128,128]);
        let time=|n|json!({"numerator":n,"denominator":1});
        let anchor=|name|json!({"component":name,"triangle":0,"weights":[1,1,2],"denominator":4});
        let rule=json!({"schema":"asterion.spatial-anchor-action-program/1","id":"visible-contact-study","precedence":[],"actions":[
            {"id":"near-subject","kind":"hold","actor":anchor("subject"),"target":anchor("target"),
                "window":{"start":time(0),"end":time(1)},"distance":{"nearMetres":2.,"farMetres":3.},
                "visibility":{"schema":"asterion.native-spatial-action-visibility/1","subject":"actor",
                    "minimumScreenMarginPixels":1.,"maximumTriangles":3}}]});
        let states=[json!({"coordinates":[0.],"velocity":[0.]}),json!({"coordinates":[0.],"velocity":[0.]})];
        let times=[time(0),time(1)];
        let program=json!({"maximumExpressionNodes":64,"maximumExpressionDepth":16});
        let mut rule=rule;
        rule["actions"][0]["facing"]=json!({"schema":"asterion.native-spatial-facing/1",
            "mode":"aligned","minimumCosine":0.95,"solverAuthority":null});
        let proof=observe(&rule,&model(&points),&times,&states,false,12,0.001,32,&program,&view,&extent,&mut b,&c)?;
        assert_eq!(proof["complete"],true);
        assert_eq!(proof["observed"][0]["materialFacing"]["complete"],true);
        rule["actions"][0]["facing"]["mode"]=json!("opposed");
        let wrong=observe(&rule,&model(&points),&times,&states,false,12,0.001,32,&program,&view,&extent,&mut b,&c)?;
        assert_eq!(wrong["complete"],false);
        assert_eq!(wrong["observed"][0]["materialFacing"]["violating"],true);
        rule["actions"][0]["facing"]["mode"]=json!("aligned");
        assert_eq!(proof["observed"][0]["geometricVisibility"]["independentTriangleUniverse"],3);
        points[6]=point([-1.,-1.,1.]);points[7]=point([1.,-1.,1.]);points[8]=point([0.,1.,1.]);
        let denied=observe(&rule,&model(&points),&times,&states,false,12,0.001,32,&program,&view,&extent,&mut b,&c)?;
        assert_eq!(denied["complete"],false);
        assert_eq!(denied["observed"][0]["fullIntervalPredicateProved"],true);
        assert_eq!(denied["observed"][0]["geometricVisibility"]["intervals"][0]["observedGeometricSegmentObstruction"],true);
        Ok(())
    }
}

/// Materialize explicit admissible windows into actual existing solver
/// knots. Only precedence, author limits and the chosen native clock
/// determine scheduling; motion/visibility still need their own proof.
pub(crate) fn schedule(requirements:&Value,times:&[Value],maximum:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let requests=requirements.as_array().filter(|v|v.len()<=maximum).ok_or("E_SCOPE: bounded actual spatial scheduling requests")?;
    if times.len()<2{return Err("E_CLOCK: schedule needs actual available solver knots".into());}
    for (i,key) in times.iter().enumerate(){
        b.charge(24,c)?;let now=super::ratio(key)?;
        if i>0&&super::cmp(super::ratio(&times[i-1])?,now)!=std::cmp::Ordering::Less{
            return Err("E_CLOCK: actual signed scheduler knots are not strictly increasing".into());
        }
    }
    let mut all=Vec::new();
    for request in requests{
        let mut resolved=super::super::copy(request,b,c)?;
        if request["schema"]=="asterion.spatial-anchor-action-program/1"{
            let typed=plan(request,maximum)?;
            let n=typed.actions.len();
            b.reserve(bytes(n,640)?.checked_add(bytes(typed.precedence.len(),64)?).ok_or("E_LIMIT: actual native action graph workset")?)?;
            let mut keys=BTreeMap::new();
            let mut spans=Vec::new();
            for (i,action) in typed.actions.iter().enumerate(){
                b.charge(32,c)?;
                let action_id=action["id"].as_str().filter(|v|!v.is_empty()).ok_or("E_IDENTITY: actual optional native action scheduling id")?;
                if keys.insert(action_id,i).is_some(){return Err("E_IDENTITY: duplicate scheduled action".into());}
                if let Some(available)=action.get("schedule"){
                    if action.get("window").is_some()||!shape(available,&["earliest","latest","minimumIntervals"]){
                        return Err("E_SCOPE: actual scheduling authority must choose either fixed window or enclosed flexibility".into());
                    }
                    let a=boundary(times,&available["earliest"],b,c)?;
                    let z=boundary(times,&available["latest"],b,c)?;
                    let span=super::size(&available["minimumIntervals"])?;
                    if span==0||a.checked_add(span).is_none_or(|v|v>z){
                        return Err("E_UNIDENTIFIED: no room for the admitted native action interval".into());
                    }
                    spans.push((a,z,span,false));
                }else{
                    let (a,z)=window(action,times,b,c)?;spans.push((a,z,z-a,true));
                }
            }
            let mut counts=vec![0usize;n];let mut next=vec![Vec::<usize>::new();n];let mut unique=BTreeSet::new();
            for edge in typed.precedence{
                b.charge(48,c)?;
                if !shape(edge,&["before","after"]){return Err("E_SCOPE: actual typed scheduler precedence edge".into());}
                let a=*keys.get(edge["before"].as_str().ok_or("E_IDENTITY: scheduler predecessor name")?).ok_or("E_BINDING: missing predecessor action")?;
                let z=*keys.get(edge["after"].as_str().ok_or("E_IDENTITY: scheduler successor name")?).ok_or("E_BINDING: missing successor action")?;
                if a==z||!unique.insert((a,z)){return Err("E_SCOPE: duplicate or self-dependent native action".into());}
                counts[z]+=1;next[a].push(z);
            }
            let mut ready=counts.iter().enumerate().filter(|(_,n)|**n==0)
                .map(|(i,_)|(typed.actions[i]["id"].as_str().unwrap_or(""),i)).collect::<BTreeSet<_>>();
            let mut lower=vec![0usize;n];let mut written=0usize;
            while let Some((_,i))=ready.pop_first(){
                b.charge(48,c)?;
                let (first,last,width,fixed)=spans[i];
                let start=first.max(lower[i]);let end=start.checked_add(width).ok_or("E_LIMIT: actual scheduler end knot")?;
                if end>last||fixed&&start!=first{return Err("E_UNIDENTIFIED: precedence and actual enrolled native action windows conflict".into());}
                let selected=&mut resolved["actions"][i];
                selected.as_object_mut().ok_or("E_BINDING: actual scheduled action")?.remove("schedule");
                selected["window"]=json!({"start":times[start],"end":times[end]});
                window(selected,times,b,c)?;
                written+=1;
                for &z in &next[i]{
                    b.charge(24,c)?;
                    lower[z]=lower[z].max(end);counts[z]-=1;
                    if counts[z]==0{ready.insert((typed.actions[z]["id"].as_str().unwrap_or(""),z));}
                }
            }
            if written!=n{return Err("E_UNIDENTIFIED: authored native spatial action graph contains a directed cycle".into());}
        }
        all.push(resolved);
    }
    Ok(json!({"requirements":all}))
}

#[cfg(test)]
mod future_schedule_fixtures{
    use super::*;
    #[test]
    fn chooses_actual_native_knots_after_precedence_and_refuses_cycle(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<22,1<<23);
        let times=(0..=5).map(|n|json!({"numerator":n,"denominator":1})).collect::<Vec<_>>();
        let action=|id:&str,kind:&str|json!({"id":id,"kind":kind,"actor":{},"target":{},
            "schedule":{"earliest":times[0],"latest":times[5],"minimumIntervals":2},
            "distance":{"nearMetres":1.,"farMetres":2.}});
        let mut request=json!([{"schema":"asterion.spatial-anchor-action-program/1","id":"scene",
            "actions":[action("approach","approach"),action("retreat","separate")],
            "precedence":[{"before":"approach","after":"retreat"}]}]);
        let solved=schedule(&request,&times,16,&mut b,&c).unwrap();
        assert_eq!(solved["requirements"][0]["actions"][0]["window"],json!({"start":times[0],"end":times[2]}));
        assert_eq!(solved["requirements"][0]["actions"][1]["window"],json!({"start":times[2],"end":times[4]}));
        request[0]["precedence"].as_array_mut().unwrap().push(json!({"before":"retreat","after":"approach"}));
        assert!(schedule(&request,&times,16,&mut b,&c).is_err());
    }
    #[test]
    fn aggregate_hold_binds_every_signed_face_and_does_not_claim_member_load(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<21);
        let actor=json!({"component":"panel","triangle":0});let one=json!({"component":"floor","triangle":0});
        let two=json!({"component":"floor","triangle":1});
        let geometry=json!({"triangles":[{"source":actor},{"source":one},{"source":two}]});
        let action=json!({"actor":actor,"target":one});
        let scope=json!({"schema":"asterion.native-aggregate-load-bearing-hold/1","minimumNewtons":3.,
            "supports":[{"constraint":"one","target":one},{"constraint":"two","target":two}]});
        let frame=json!({"continuousVerification":{"continuousManifoldForceBalance":{"state":"proved","coverageComplete":true,
            "solverMultipliersUsed":false,"finiteSupportClockConstrained":true,"intervals":[{"parameter":[0.,1.],"state":"proved",
                "combinedFiniteNormalReaction":[{"group":0,"basis":"identical exact affine generalized normal columns",
                    "constraints":["one","two"],"actualTriangles":[[0,1],[0,2]],"individualAllocation":"indeterminate",
                    "totalNormalLoadNewtons":[4.,5.]}],
                "actualFiniteLoadSupport":[{"combinedNormalReactionGroup":0,"constraint":"one","actualTriangles":[0,1],"sourceParameter":[0.,1.],"normalLoadNewtons":null},
                    {"combinedNormalReactionGroup":0,"constraint":"two","actualTriangles":[0,2],"sourceParameter":[0.,1.],"normalLoadNewtons":null}]}]}}});
        let observed=support(&scope,&action,&geometry,&[frame.clone()],0,1,&mut b,&c).unwrap();
        assert_eq!(observed["complete"],true);
        assert_eq!(observed["minimumIndependentlyRecoveredSupportNewtons"],4.);
        assert_eq!(observed["individualAllocation"],"indeterminate");
        let mut incomplete=frame.clone();
        let row=&mut incomplete["continuousVerification"]["continuousManifoldForceBalance"]["intervals"][0];
        row["actualFiniteLoadSupport"][1]["sourceParameter"]=json!([0.25,1.]);
        assert_eq!(support(&scope,&action,&geometry,&[incomplete],0,1,&mut b,&c).unwrap()["complete"],false);
        let mut inflated=frame;
        inflated["continuousVerification"]["continuousManifoldForceBalance"]["intervals"][0]["combinedFiniteNormalReaction"][0]["constraints"][1]=json!("outside-action");
        assert_eq!(support(&scope,&action,&geometry,&[inflated],0,1,&mut b,&c).unwrap()["complete"],false);
    }

    #[test]
    fn finite_support_changes_at_handoff_without_claiming_unbound_force(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<21);
        let scope=json!({"schema":"asterion.native-load-bearing-handoff/1","constraints":["first","second"],"minimumNewtons":1.});
        let actor=json!({"component":"resting-object","triangle":0});let target=json!({"component":"support","triangle":0});
        let geometry=json!({"triangles":[{"source":actor},{"source":target}]});
        let action=json!({"actor":actor,"target":target});
        let verified=json!({"continuousVerification":{"continuousManifoldForceBalance":{"constraintIds":["first","second"],
            "state":"proved","coverageComplete":true,"solverMultipliersUsed":false,"finiteSupportClockConstrained":true,
            "intervals":[{"parameter":[0.,0.5],"state":"proved","dualCoefficientsNewtons":[[2.,3.],[0.,0.]],
                "actualFiniteLoadSupport":[{"actualTriangles":[0,1],"constraint":"first","sourceParameter":[0.,0.5],"normalLoadNewtons":[2.,3.]}]},
               {"parameter":[0.5,1.],"state":"proved","dualCoefficientsNewtons":[[0.,0.],[1.5,2.]],
                "actualFiniteLoadSupport":[{"actualTriangles":[0,1],"constraint":"second","sourceParameter":[0.5,1.],"normalLoadNewtons":[1.5,2.]}]}]}}});
        let positive=support(&scope,&action,&geometry,&[verified.clone()],0,1,&mut b,&c).unwrap();
        assert_eq!(positive["complete"],true);
        assert_eq!(positive["minimumIndependentlyRecoveredSupportNewtons"],1.5);
        for (field,value) in [("actualTriangles",json!([0,2])),("constraint",json!("first")),
            ("sourceParameter",json!([0.625,1.])),("normalLoadNewtons",json!([2.,3.]))]{
            let mut corrupted=verified.clone();
            corrupted["continuousVerification"]["continuousManifoldForceBalance"]["intervals"][1]["actualFiniteLoadSupport"][0][field]=value;
            assert_eq!(support(&scope,&action,&geometry,&[corrupted],0,1,&mut b,&c).unwrap()["complete"],false);
        }
    }

    #[test]
    fn geometric_hold_needs_the_same_signed_pair_and_actual_continuous_newtons(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<21);
        let actor=json!({"component":"resting-object","triangle":0});let target=json!({"component":"support-surface","triangle":0});
        let geometry=json!({"triangles":[{"source":actor},{"source":target}]});
        let action=json!({"actor":actor,"target":target});
        let scope=json!({"constraint":"signed","minimumNewtons":1.});
        let mut frames=[json!({"continuousVerification":{"geometry":{"pairs":[{"triangles":[0,1],"state":"proved",
            "coverageComplete":true,"intervals":[{"parallelThicknessEnvelope":{"admittedConstraint":"signed"}}]}]},
            "continuousManifoldForceBalance":{"constraintIds":["signed"],"state":"proved","coverageComplete":true,
                "solverMultipliersUsed":false,"intervals":[{"state":"proved","dualCoefficientsNewtons":[[2.,3.]]}]}}})];
        assert_eq!(support(&scope,&action,&geometry,&frames,0,1,&mut b,&c).unwrap()["complete"],true);
        frames[0]["continuousVerification"]["geometry"]["pairs"][0]["intervals"][0]["parallelThicknessEnvelope"]["admittedConstraint"]=json!("other");
        assert_eq!(support(&scope,&action,&geometry,&frames,0,1,&mut b,&c).unwrap()["complete"],false);
    }

}
