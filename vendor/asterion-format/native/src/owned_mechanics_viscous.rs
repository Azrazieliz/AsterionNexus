//! Axis-local mixed second- and first-order native dynamics. M+dt C is
//! the discrete constraint metric even on a truly zero-inertia mode.
//! Never represent massless cloth by a pinned or fictitiously massive DOF.
use super::{bytes,expression,interval::Range,metric,optional,real,vector,Budget,Result,Value};
use serde_json::json;
use std::sync::atomic::AtomicBool;

pub(super) struct Viscous{mass:Vec<f64>,drag:Vec<f64>,massless:usize}
#[derive(Clone,Copy)]
struct Reaction<'a>{constraint:&'a Value,pivot:usize,maximum:f64,gap:f64,pivot_floor:f64,unilateral:bool,finite_proof:bool}

/// Continuous load is admitted only on two independently observed finite
/// surfaces with an exact active boundary covering the whole source cell.
/// A geometric separation, admitted endpoint impact or "possibly touching"
/// normal envelope can never supply unilateral load authority.
fn complete_active_contact(geometry:&Value,inputs:&Value,source:&Value,id:&str,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if geometry["state"]!="proved"||geometry["coverageComplete"]!=true{return Ok(false);}
    let facets=inputs["collisionGeometry"]["triangles"].as_array().ok_or("E_BINDING: active mixed reaction actual triangle incidence")?;
    let pins=source.as_array().filter(|v|v.len()==2&&v[0]!=v[1]).ok_or("E_BINDING: two actual finite mixed contact source triangles")?;
    let mut resolved=[None;2];
    for (i,facet) in facets.iter().enumerate(){for j in 0..2{
        b.charge(32,c)?;
        if facet["source"]==pins[j]&&resolved[j].replace(i).is_some(){
            return Err("E_BINDING: ambiguous original finite mixed reaction triangle".into());
        }
    }}
    let [Some(a),Some(z)]=resolved else{return Ok(false);};
    let pair=json!([a.min(z),a.max(z)]);
    let rows=geometry["pairs"].as_array().ok_or("E_BINDING: actual finite mixed contact pair output")?;
    let mut found=None;
    for row in rows{
        b.charge(32,c)?;
        if row["triangles"]==pair&&found.replace(row).is_some(){
            return Err("E_BINDING: duplicate independently observed mixed contact pair".into());
        }
    }
    let Some(row)=found else{return Ok(false);};
    if row["coverageComplete"]!=true||row["state"]!="proved"{return Ok(false);}
    let mut cursor=0.;
    let records=row["intervals"].as_array().ok_or("E_BINDING: actual complete signed active contact partition")?;
    for entry in records{
        b.charge(64,c)?;
        let condition=match entry["classification"].as_str(){
            Some("proved-admitted-opposed-zero-thickness-contact")=>entry["coplanarContactWitness"]["admittedConstraint"]==id,
            Some("proved-admitted-unique-moving-edge-crossing-contact")=>entry["movingAnchoredEdgeContact"]["admittedConstraint"]==id,
            Some("proved-admitted-normal-only-finite-sliding-edge-contact")=>entry["normalOnlySlidingEdgeContact"]["admittedConstraint"]==id,
            Some("proved-admitted-moving-vertex-open-face-contact")=>entry["movingVertexFaceContact"]["admittedConstraint"]==id,
            Some("proved-admitted-moving-edge-contact")=>entry["movingBoundaryContact"]["admittedConstraint"]==id,
            Some("proved-admitted-isolated-point-contact")=>entry["isolatedPointContact"]["admittedConstraint"]==id,
            Some("proved-admitted-thickness-boundary-contact")=>[
                "exactFiniteEnvelope","exactMovingAnchorEnvelope","exactNormalizedAnchorEnvelope","exactRotatingAnchorEnvelope",
                "parallelThicknessEnvelope"
            ].into_iter().any(|key|entry[key]["admittedConstraint"]==id
                &&entry[key]["gapVersusExactThicknessSum"]=="equal"),
            _=>false,
        };
        let lo=real(&entry["parameter"][0])?;let hi=real(&entry["parameter"][1])?;
        if !condition||lo!=cursor||hi<=lo||hi>1.{return Ok(false);}
        cursor=hi;
    }
    Ok(cursor==1.)
}
/// Solve the actual virtual-work rows at every state of one directed
/// trajectory cell. Each interval elimination stage must have an original
/// signed pivot separated from zero. Row exchanges change only equation
/// ordering and never swap the contact identities of the load columns.
fn coupled_normal_pivots(matrix:&mut [Range],loads:&mut [Range],grants:&[Reaction<'_>],
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let n=grants.len();
    let mut pivot_rows=0usize;
    for k in 0..n{
        let floor=grants[k].pivot_floor;
        let mut selected=None;let mut best=0f64;
        for row in k..n{
            b.charge(32,c)?;
            let p=matrix[row*n+k];
            if !p.defined{continue;}
            let minimum=if p.low>=floor{p.low}else if p.high<= -floor{-p.high}else{0.};
            if minimum>best{selected=Some(row);best=minimum;}
        }
        let Some(row)=selected else{return Ok(false);};
        if row!=k{
            b.charge(u64::try_from(n)?.checked_mul(16).ok_or("E_LIMIT: actual mixed pivot exchange")?,c)?;
            for col in k..n{matrix.swap(row*n+col,k*n+col);}
            loads.swap(row,k);
        }
        let diag=matrix[k*n+k];let head=loads[k];
        for row in k+1..n{
            b.charge(64,c)?;
            let mult=matrix[row*n+k].div(diag);
            if !mult.defined{return Ok(false);}
            // Elimination is an exact change of equations for each
            // represented state, even though its interval implementation
            // conservatively loses dependency between separate entries.
            matrix[row*n+k]=Range::exact(0.);
            for col in k+1..n{
                b.charge(64,c)?;
                let reduced=matrix[row*n+col].sub(mult.mul(matrix[k*n+col]));
                if !reduced.defined{return Ok(false);}
                matrix[row*n+col]=reduced;
            }
            loads[row]=loads[row].sub(mult.mul(head));
            if !loads[row].defined{return Ok(false);}
        }
        pivot_rows+=1;
    }
    for k in (0..pivot_rows).rev(){
        b.charge(48,c)?;
        let mut rhs=loads[k];
        for col in k+1..n{
            b.charge(48,c)?;
            rhs=rhs.sub(matrix[k*n+col].mul(loads[col]));
        }
        let load=rhs.div(matrix[k*n+k]);
        if !load.defined||load.low<0.||load.high>grants[k].maximum{return Ok(false);}
        loads[k]=load;
    }
    Ok(true)
}
/// Independent mixed normals may share the existing physical finite-window
/// solver, but only under a separately signed complete observation contract.
pub(super) fn finite_window_policy(program:&Value)->Result<Option<&Value>>{
    let policy=&program["forceSolve"]["independentViscousContinuousBalance"];
    if policy["requireFiniteLoadSupportWindows"]!=true{return Ok(None);}
    if policy["schema"]!="asterion.native-independent-mixed-viscous-continuous-balance/1"
        ||!policy["activeUnilateralReactions"].is_array()||program.get("continuous").is_none()
        ||optional(&program["continuous"],"forceBalance").is_some(){
        return Err("E_SCOPE: finite mixed contact requires its own independent normal observation and swept geometry".into());
    }
    Ok(Some(policy))
}
impl Viscous{
    pub(super) fn read(inputs:&Value,program:&Value,n:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let Some(row)=optional(inputs,"viscousMetric")else{return Ok(None);};
        let manifold=optional(&program["continuous"],"forceBalance");
        let supported_manifold=manifold.is_some_and(|policy|
            policy["schema"]=="asterion.native-affine-manifold-force-balance-policy/1"&&
            policy["requireFiniteLoadSupportWindows"]==true&&policy["allowMixedViscousFiniteManifold"]==true&&
            optional(&program["forceSolve"],"independentViscousContinuousBalance").is_none());
        if row["schema"]!="asterion.native-mixed-inertial-viscous-metric/1"||row.as_object().is_none_or(|v|v.len()!=3)
            ||program["forceSolve"]["allowMixedInertialViscousMetric"]!=true
            ||optional(inputs,"inverseMass").is_some()||optional(inputs,"massMatrix").is_some()
            ||real(&inputs["damping"])?!=0.||inputs["signedBallisticFlight"]==true
            ||optional(inputs,"initialContactImpact").is_some()||optional(inputs,"discoverContactImpact").is_some()
            ||manifold.is_some()&&!supported_manifold{
            return Err("E_SCOPE: mixed viscous metric has no separately signed finite continuous load law, or competes with inertia, damping, or impact authority".into());
        }
        for (field,unit) in [("coordinateUnits","m"),("forceUnits","N")]{
            let rows=inputs[field].as_array().filter(|v|v.len()==n)
                .ok_or("E_BINDING: actual mixed linear mechanics unit extent")?;
            for value in rows{b.charge(16,c)?;if value!=unit{return Err("E_BINDING: mixed linear mechanics uses metres and newtons".into());}}
        }
        let mass=vector(&row["diagonalMassKg"],n,b)?;
        let drag=vector(&row["diagonalDragKgPerSecond"],n,b)?;
        let mut massless=0;
        for (&m,&d) in mass.iter().zip(&drag){
            b.charge(16,c)?;
            if m<0.||d<0.||m==0.&&d==0.{return Err("E_TYPE: actual passive mixed inertia and strictly positive massless damping".into());}
            massless+=usize::from(m==0.);
        }
        if massless==0{return Err("E_SCOPE: mixed viscous metric must include an actual overdamped coordinate".into());}
        Ok(Some(Self{mass,drag,massless}))
    }

    /// Independent continuous generalized demand. Use the original admitted
    /// mass and drag, never M+dtD, inverse effective mass, or solver multipliers.
    pub(super) fn observed_demand(&self,acceleration:&[Range],state:&super::interval::State<'_>,
        b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<Range>>>{
        if acceleration.len()!=self.mass.len(){return Err("E_BINDING: exact mixed viscous demand coordinate extent".into());}
        b.reserve(bytes(acceleration.len(),std::mem::size_of::<Range>())?)?;
        let mut demand=Vec::new();demand.try_reserve_exact(acceleration.len())?;
        for (i,&a) in acceleration.iter().enumerate(){
            b.charge(96,c)?;
            let velocity=(state.velocity)(i)?;
            let force=Range::exact(self.mass[i]).mul(a).add(Range::exact(self.drag[i]).mul(velocity));
            if !force.defined{return Ok(None);}
            demand.push(force);
        }
        Ok(Some(demand))
    }

    pub(super) fn effective(&self,dt:f64,b:&mut Budget,c:&AtomicBool)->Result<metric::Metric>{
        let n=self.mass.len();b.reserve(bytes(n,8)?)?;
        let mut values=Vec::new();values.try_reserve_exact(n)?;
        for (&m,&d) in self.mass.iter().zip(&self.drag){
            b.charge(24,c)?;
            let effective=m+dt*d;
            let inverse=1./effective;
            if effective<=0.||!effective.is_finite()||inverse<=0.||!inverse.is_finite(){
                return Err("E_NUMERIC: effective mixed time-discrete kinetic metric".into());
            }
            values.push(inverse);
        }
        metric::Metric::from_effective_inverse(values,b)
    }

    pub(super) fn predict(&self,actual:&metric::Metric,prior:&[f64],forces:&[f64],dt:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
        b.reserve(bytes(self.mass.len(),8)?)?;
        let mut impulse=Vec::new();impulse.try_reserve_exact(self.mass.len())?;
        for (i,&m) in self.mass.iter().enumerate(){
            b.charge(32,c)?;
            let moment=m*prior[i]+dt*forces[i];
            if !moment.is_finite(){return Err("E_NUMERIC: actual mixed momentum right side".into());}
            impulse.push(moment);
        }
        let result=actual.inverse(&impulse,b,c);
        let held=bytes(impulse.capacity(),8)?;
        drop(impulse);
        b.release(held);
        result
    }

    pub(super) fn observe(&self,inputs:&Value,program:&Value,state:expression::State<'_>,prior:&[f64],dt:f64,impulses:&[f64],
        scale:&[f64],b:&mut Budget,c:&AtomicBool)->Result<(Vec<f64>,Vec<f64>,f64)>{
        let actual=metric::forces(inputs,state,program,b,c)?;
        let n=self.mass.len();b.reserve(bytes(n,8)?)?;
        let s=Range::exact;
        let mut residual=Vec::new();residual.try_reserve_exact(n)?;
        let mut maximum=0f64;
        for i in 0..n{
            b.charge(128,c)?;
            // Independently recover the original inertia and dissipative
            // force, not the combined numerical preconditioner M+dt C.
            let inertia=s(self.mass[i]).mul(s(state.velocity[i]).sub(s(prior[i])).div(s(dt)));
            let drag=s(self.drag[i]).mul(s(state.velocity[i]));
            let error=inertia.add(drag).sub(s(actual[i])).sub(s(impulses[i]).div(s(dt)));
            let scaled=error.div(s(scale[i]));
            if !scaled.defined{return Err("E_NUMERIC: independently enclosed mixed viscous force balance".into());}
            maximum=maximum.max(scaled.low.abs()).max(scaled.high.abs());
            residual.push(error.low*0.5+error.high*0.5);
        }
        Ok((actual,residual,maximum))
    }

    pub(super) fn observe_continuous(&self,inputs:&Value,program:&Value,path:&super::continuous::Path<'_>,geometry:&Value,
        b:&mut Budget,c:&AtomicBool)->Result<Value>{
        use super::{interval,size};
        let Some(policy)=optional(&program["forceSolve"],"independentViscousContinuousBalance")else{return Ok(Value::Null);};
        let threshold=real(&policy["maximumAbsoluteResidualNewtons"])?;
        let maximum=size(&policy["maximumIntervals"])?;
        let depth_limit=size(&policy["maximumDepth"])?;
        let axes=policy["coordinates"].as_array().filter(|v|!v.is_empty()&&v.len()<=self.mass.len())
            .ok_or("E_BINDING: signed actual mixed continuous-equation coordinate scope")?;
        if policy["schema"]!="asterion.native-independent-mixed-viscous-continuous-balance/1"
            ||threshold<=0.||maximum==0||depth_limit==0||depth_limit>53{
            return Err("E_TYPE: actual independent mixed equation continuous work and residual grant".into());
        }
        let start=if optional(inputs,"clock").is_some(){
            interval::rational_clock_key(super::cycle::rational(&inputs["clock"]["start"])?)
        }else{Range::exact(real(&inputs["time"])?)};
        let threshold=Range::exact(threshold);
        let mut selected=std::collections::BTreeSet::new();
        let mut reports=Vec::new();
        let mut checked=0usize;let mut complete=true;
        let constraints=inputs["constraints"].as_array().ok_or("E_BINDING: actual continuous mixed constraint incidence")?;
        let expressions=optional(inputs,"forceExpressions").map(|v|v.as_array().filter(|v|v.len()==self.mass.len())
            .ok_or("E_BINDING: actual continuous mixed force expression extent")).transpose()?;
        let force=optional(inputs,"forces").map(|v|v.as_array().filter(|v|v.len()==self.mass.len())
            .ok_or("E_BINDING: actual continuous mixed force extent")).transpose()?;
        let potential=optional(inputs,"potentialExpression");
        let timed=finite_window_policy(program)?.map(|_|
            super::collision::contact_windows(&program["collision"],inputs,b,c)).transpose()?;
        let equality=optional(policy,"activeEqualityReaction");
        let unilateral=optional(policy,"activeUnilateralReaction");
        let group=optional(policy,"activeUnilateralReactions").map(|v|v.as_array()
            .filter(|v|if timed.is_some(){!v.is_empty()&&v.len()<=constraints.len()}else{v.len()>=2&&v.len()<=axes.len()})
            .ok_or("E_SCOPE: exact original mixed finite contact roster")).transpose()?;
        if timed.as_ref().is_some_and(|windows|windows.is_empty()||group.is_none()
            ||windows.values().flatten().any(|range|*range!=[0.,1.])){
            return Err("E_CLOCK: mixed finite support needs a signed exact whole-child contact roster".into());
        }
        if usize::from(equality.is_some())+usize::from(unilateral.is_some())+usize::from(group.is_some())>1{
            return Err("E_SCOPE: choose a single mixed-reaction form".into());
        }
        let coupled=match policy.get("simultaneousPivotMode").and_then(Value::as_str){
            None if policy.get("simultaneousPivotMode").is_none()=>false,
            Some("separable") if group.is_some()=>false,
            Some("directed-coupled") if group.is_some()=>true,
            _=>return Err("E_SCOPE: explicit recognized simultaneous mixed pivot mode with signed group".into()),
        };
        let count=group.map_or(usize::from(equality.is_some()||unilateral.is_some()),Vec::len);
        b.reserve(bytes(count,256)?)?;
        let specs=group.map(Vec::as_slice).unwrap_or_else(||
            equality.or(unilateral).map_or(&[],std::slice::from_ref));
        let mut prescribed=Vec::new();prescribed.try_reserve_exact(count)?;
        let mut ids=std::collections::BTreeSet::new();
        let mut pivots=std::collections::BTreeSet::new();
        for spec in specs{
            b.charge(u64::try_from(constraints.len())?.checked_add(u64::try_from(axes.len())?)
                .and_then(|n|n.checked_mul(96)).ok_or("E_LIMIT: mixed reaction source selection")?,c)?;
            let id=spec["constraint"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: signed actual mixed reaction identity")?;
            let pivot=size(&spec["pivotCoordinate"])?;
            let maximum_force=real(&spec["maximumAbsoluteReactionNewtons"])?;
            let maximum_gap=real(&spec["maximumConstraintResidualMetres"])?;
            let minimum_pivot=real(&spec["minimumAbsolutePivotGradient"])?;
            let mut rows=constraints.iter().filter(|row|row["id"]==id);
            let row=rows.next().ok_or("E_BINDING: signed mixed reaction missing from actual constraints")?;
            let positive=unilateral.is_some()||group.is_some();
            let schema=if positive{"asterion.native-independent-mixed-unilateral-normal-reaction/1"}
                else{"asterion.native-independent-mixed-equality-reaction/1"};
            if spec["schema"]!=schema
                ||rows.next().is_some()||pivot>=self.mass.len()||!axes.iter().any(|node|node.as_u64()==Some(pivot as u64))
                ||!ids.insert(id)
                ||maximum_force<=0.||maximum_gap<0.||minimum_pivot<=0.||row["kind"]!=(if positive{"nonnegative"}else{"equal"})||row["unit"]!="m"
                ||real(&row["compliance"])?!=0.
                ||(if positive{!optional(row,"friction").is_some_and(|law|law["coefficient"].as_f64()==Some(0.))}
                    else{optional(row,"friction").is_some()})
                ||optional(row,"normalDampingNewtonSecondsPerMetre").is_some()||optional(row,"prescribedCompliance").is_some(){
                return Err("E_SCOPE: distinct explicit hard frictionless equations and separately measured mixed pivots are required".into());
            }
            if let Some(windows)=&timed{
                match windows.get(id){
                    Some(None)=>continue, // the same exact signed child mask drives the numerical solver
                    Some(Some(_))=>(),
                    None=>return Err("E_SCOPE: every mixed finite reaction needs its original dated support law".into()),
                }
            }
            if !pivots.insert(pivot){return Err("E_BINDING: active mixed contacts need distinct certified pivots".into());}
            let finite_proof=!positive||complete_active_contact(geometry,inputs,&spec["sourceTriangles"],id,b,c)?;
            prescribed.push(Reaction{constraint:row,pivot,maximum:maximum_force,gap:maximum_gap,
                pivot_floor:minimum_pivot,unilateral:positive,finite_proof});
        }
        if timed.as_ref().is_some_and(|windows|windows.len()!=ids.len()
            ||windows.keys().any(|id|!ids.contains(id))){
            return Err("E_SCOPE: exact numerical and independent mixed contact rosters do not agree".into());
        }
        let legacy=prescribed.first().copied().filter(|_|group.is_none());
        let all_supports=prescribed.iter().all(|row|row.finite_proof);
        b.reserve(bytes(depth_limit+2,86)?.checked_add(bytes(axes.len(),2048)?)
            .ok_or("E_LIMIT: actual mixed continuous proof workspace")?)?;
        for coordinate in axes{
            b.charge(96,c)?;
            let index=size(coordinate)?;
            if index>=self.mass.len()||!selected.insert(index){return Err("E_BINDING: unique actual mixed coordinate in continuous observer".into());}
            let mut work=Vec::new();work.try_reserve_exact(depth_limit+2)?;work.push(([0.,1.],0usize));
            let mut verified=0usize;let mut maximum_error=0f64;let mut maximum_reaction=0f64;let mut unresolved=None;
            while let Some((cell,depth))=work.pop(){
                b.charge(16,c)?;
                if checked==maximum{unresolved=Some((cell,"signed-proof-work-limit"));break;}
                checked+=1;
                let u=Range::interval(cell[0],cell[1]);
                let coordinates=|axis|path.value(axis,u,false);
                let velocity=|axis|path.value(axis,u,true);
                let state=interval::State{coordinate:&coordinates,velocity:&velocity,time:Some(start.add(u.mul(Range::exact(path.dt))))};
                let unaffected=|degree:usize,b:&mut Budget|->Result<bool>{
                    for constraint in constraints{
                        b.charge(48,c)?;
                        let signed=constraint["id"].as_str().is_some_and(|id|ids.contains(id));
                        if signed{continue;}
                        let (gap,partial)=interval::evaluate_with_coordinate_partial(&constraint["expression"],&state,degree,program,b,c)?;
                        if constraint["kind"]=="nonnegative"&&gap.defined&&gap.low>0.{
                            // A strictly open unilateral gap carries neither
                            // the normal reaction nor its Coulomb drag.
                            continue;
                        }
                        if !partial.defined||partial.low!=0.||partial.high!=0.{return Ok(false);}
                        if let Some(law)=optional(constraint,"friction"){
                            let tangent=law["expressions"].as_array().ok_or("E_BINDING: actual mixed constraint tangent expression incidence")?;
                            for equation in tangent{
                                let (_,v)=interval::evaluate_with_coordinate_partial(equation,&state,degree,program,b,c)?;
                                if !v.defined||v.low!=0.||v.high!=0.{return Ok(false);}
                            }
                        }
                    }
                    Ok(true)
                };
                let original_residual=|degree:usize,b:&mut Budget|->Result<Range>{
                    let mut authored=Range::exact(force.map(|row|real(&row[degree])).transpose()?.unwrap_or(0.));
                    if let Some(rows)=expressions{authored=authored.add(interval::evaluate(&rows[degree],&state,program,b,c)?);}
                    if let Some(expression)=potential{
                        let (_,gradient)=interval::evaluate_with_coordinate_partial(expression,&state,degree,program,b,c)?;
                        authored=authored.sub(gradient);
                    }
                    let inertia=Range::exact(self.mass[degree]).mul(path.acceleration(degree,u)?);
                    let drag=Range::exact(self.drag[degree]).mul(velocity(degree)?);
                    Ok(inertia.add(drag).sub(authored))
                };
                let mut reason="not-proved-uncoupled-from-continuous-constraint-load";
                let mut definitely_outside=false;
                let candidate=if !unaffected(index,b)?{None}
                    else if prescribed.is_empty(){Some((original_residual(index,b)?,0.))}
                    else{
                        reason="unproved-actual-hard-boundary-or-conditioned-reaction";
                        // A separate physical pivot may explain one load
                        // only if every other signed contact is exactly
                        // absent from its virtual-work column throughout
                        // this cell. A coupled reaction system must not
                        // inherit a sum of independent scalar proofs.
                        let recover=|b:&mut Budget|->Result<Option<(Range,f64)>>{
                            if !all_supports{return Ok(None);}
                            let mut effect=Range::exact(0.);
                            let mut maximum=0f64;
                            for active in &prescribed{
                                b.charge(96,c)?;
                                let pivot=active.pivot;
                                let constraint=&active.constraint["expression"];
                                let (gap,axis)=interval::evaluate_with_coordinate_partial(constraint,&state,pivot,program,b,c)?;
                                if !gap.defined||gap.low< -active.gap||gap.high>active.gap||!axis.defined
                                    ||!(axis.low>=active.pivot_floor||axis.high<= -active.pivot_floor)||
                                    (pivot!=index&&!unaffected(pivot,b)?){return Ok(None);}
                                for other in &prescribed{
                                    if other.pivot==pivot{continue;}
                                    let (_,cross)=interval::evaluate_with_coordinate_partial(
                                        &other.constraint["expression"],&state,pivot,program,b,c)?;
                                    if !cross.defined||cross.low!=0.||cross.high!=0.{return Ok(None);}
                                }
                                let load=original_residual(pivot,b)?.div(axis);
                                if !load.defined||load.low<(if active.unilateral{0.}else{-active.maximum})
                                    ||load.high>active.maximum{return Ok(None);}
                                maximum=maximum.max(load.low.abs()).max(load.high.abs());
                                if !pivots.contains(&index){
                                    let (_,gradient)=interval::evaluate_with_coordinate_partial(constraint,&state,index,program,b,c)?;
                                    effect=effect.add(gradient.mul(load));
                                }
                            }
                            let r=if pivots.contains(&index){Range::exact(0.)}
                                else{original_residual(index,b)?.sub(effect)};
                            Ok(Some((r,maximum)))
                        };
                        if !coupled{recover(b)?}else{
                            reason="unproved-actual-hard-boundary-or-coupled-pivot-load";
                            b.with_live_scope(|b|->Result<Option<(Range,f64)>>{
                                if !all_supports{return Ok(None);}
                                let n=prescribed.len();
                                let extent=n.checked_mul(n).ok_or("E_LIMIT: actual mixed coupled pivot matrix")?;
                                b.reserve(bytes(extent,std::mem::size_of::<Range>())?
                                    .checked_add(bytes(n,std::mem::size_of::<Range>())?)
                                    .ok_or("E_LIMIT: actual coupled mixed contact proof workspace")?)?;
                                let mut matrix=Vec::new();matrix.try_reserve_exact(extent)?;
                                let mut loads=Vec::new();loads.try_reserve_exact(n)?;
                                for row in &prescribed{
                                    b.charge(96,c)?;
                                    if row.pivot!=index&&!unaffected(row.pivot,b)?{return Ok(None);}
                                    let rhs=original_residual(row.pivot,b)?;
                                    if !rhs.defined{return Ok(None);}
                                    loads.push(rhs);
                                    for column in &prescribed{
                                        b.charge(96,c)?;
                                        let (gap,gradient)=interval::evaluate_with_coordinate_partial(
                                            &column.constraint["expression"],&state,row.pivot,program,b,c)?;
                                        if !gap.defined||gap.low< -column.gap||gap.high>column.gap||!gradient.defined{
                                            return Ok(None);
                                        }
                                        matrix.push(gradient);
                                    }
                                }
                                if !coupled_normal_pivots(&mut matrix,&mut loads,&prescribed,b,c)?{return Ok(None);}
                                let mut maximum=0f64;let mut effect=Range::exact(0.);
                                for (contact,load) in prescribed.iter().zip(loads){
                                    b.charge(64,c)?;
                                    maximum=maximum.max(load.low.abs()).max(load.high.abs());
                                    if !pivots.contains(&index){
                                        let (_,gradient)=interval::evaluate_with_coordinate_partial(
                                            &contact.constraint["expression"],&state,index,program,b,c)?;
                                        effect=effect.add(gradient.mul(load));
                                    }
                                }
                                let residual=if pivots.contains(&index){Range::exact(0.)}
                                    else{original_residual(index,b)?.sub(effect)};
                                Ok(Some((residual,maximum)))
                            })?
                        }
                    };
                if let Some((residual,load))=candidate{
                    if residual.defined&&residual.low>= -threshold.low&&residual.high<=threshold.low{
                        maximum_error=maximum_error.max(residual.low.abs()).max(residual.high.abs());
                        maximum_reaction=maximum_reaction.max(load);
                        verified+=1;continue;
                    }
                    definitely_outside=residual.defined&&(residual.low>threshold.high||residual.high< -threshold.high);
                    reason=if definitely_outside{"continuous-equation-residual-violates-grant"}else{"continuous-equation-residual-not-bounded"};
                }
                let mid=cell[0]+(cell[1]-cell[0])*0.5;
                if definitely_outside||depth==depth_limit||!(cell[0]<mid&&mid<cell[1]){
                    unresolved=Some((cell,reason));break;
                }
                work.push(([mid,cell[1]],depth+1));work.push(([cell[0],mid],depth+1));
            }
            complete&=unresolved.is_none();
            reports.push(json!({"coordinate":index,"provedCells":verified,"maximumObservedAbsoluteResidualNewtons":maximum_error,
                 "completePartition":unresolved.is_none(),"maximumObservedAbsoluteEqualityReactionNewtons":legacy.filter(|v|!v.unilateral).is_some().then_some(maximum_reaction),
                "maximumObservedAbsoluteUnilateralReactionNewtons":legacy.filter(|v|v.unilateral).is_some().then_some(maximum_reaction),
                "maximumObservedAbsoluteSimultaneousReactionNewtons":group.is_some().then_some(maximum_reaction),
                "firstUnprovedCell":unresolved.map(|(cell,reason)|json!({"parameter":cell,"reason":reason}))}));
        }
        Ok(json!({"schema":"asterion.native-mixed-viscous-continuous-observation/1",
            "state":if complete{"proved"}else{"unresolved"},"wholeIntervalCovered":complete,"actualObservedCells":checked,
            "maximumAbsoluteResidualNewtons":threshold.low,"actualCoordinateReports":reports,
             "independentlyReconstructedEquality":legacy.filter(|v|!v.unilateral).map(|row|json!({"constraint":row.constraint["id"],
                "forcePivotCoordinate":row.pivot,"source":"retained-pivot-trajectory-and-original-SI-forces-not-producer-multipliers"})),
            "independentlyReconstructedUnilateralNormal":legacy.filter(|v|v.unilateral).map(|row|json!({
                "constraint":row.constraint["id"],"forcePivotCoordinate":row.pivot,"exactFiniteBoundaryThroughout":row.finite_proof,
                "loadNonnegativeThroughout":complete&&row.finite_proof,"frictionInferred":false,
                "source":"retained-pivot-trajectory-and-original-SI-forces-not-producer-multipliers"})),
            "independentlyReconstructedSimultaneousUnilateralNormals":group.map(|_|json!({
                "allCrossPivotVirtualWorkIdenticallyZero":complete&&!coupled,"loadsNonnegativeThroughout":complete&&all_supports,
                "coupledDirectedPivotSolveWholeInterval":complete&&coupled,
                "pivotMode":if coupled{"directed-coupled"}else{"separable"},
                "frictionInferred":false,"source":"retained-pivot-trajectories-and-original-SI-forces-not-producer-multipliers",
                "supports":prescribed.iter().map(|row|json!({"constraint":row.constraint["id"],
                    "forcePivotCoordinate":row.pivot,"exactFiniteBoundaryThroughout":row.finite_proof})).collect::<Vec<_>>()})),
            "finiteSupportClockConstrained":timed.is_some(),
            "timedFiniteNormalRoster":timed.map(|windows|json!({
                "active":prescribed.iter().map(|row|json!({"constraint":row.constraint["id"],"exactFiniteBoundaryThroughout":row.finite_proof})).collect::<Vec<_>>(),
                "inactive":windows.iter().filter_map(|(id,phase)|phase.is_none().then_some(*id)).collect::<Vec<_>>(),
                "wholeActiveLoadProof":complete&&all_supports,"actualExactSourceClock":inputs["clock"],"loadHandoffInferred":false})),
            "unobservedConstraintLoadsInferred":false,"exactForceIdentityOrTruncationErrorClaimed":false}))
    }

    pub(super) fn receipt(&self)->Value{
        json!({"physicalInertialMassKg":self.mass,"physicalViscousDragKgPerSecond":self.drag,
            "trueZeroInertiaCoordinateCount":self.massless,"exactDiscreteBalance":"M delta-v / dt + D v = F + constraint impulse / dt",
            "artificialMassAdded":false,"continuousForceOrImpactCertified":false})
    }
}


#[cfg(test)]
mod future_mixed_motion_fixtures{
    use super::*;
    use crate::owned_mechanics::execute;

    fn program()->Value{
        json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"constrained-step",
            "maximumExpressionNodes":64,"maximumExpressionDepth":8,"maximumIterations":16,"residualTolerance":1e-10,
            "forceSolve":{"allowMixedInertialViscousMetric":true,"maximumIterations":64,"residualTolerance":1e-9,
                "relaxation":1.,"maximumForceIterationsPerStage":1}})
    }
    fn input()->Value{
        json!({"state":{"coordinates":[0.,0.],"velocity":[123.,1.],"multipliers":[]},"time":0.,"dt":0.125,
            "damping":0.,"forces":[2.,3.],"forceExpressions":null,"constraints":[],
            "coordinateUnits":["m","m"],"forceUnits":["N","N"],"stateScale":[1.,1.,1.,1.],"forceScale":[1.,1.],
            "viscousMetric":{"schema":"asterion.native-mixed-inertial-viscous-metric/1",
                "diagonalMassKg":[0.,2.],"diagonalDragKgPerSecond":[4.,0.]},
            "trajectory":{"interpolation":"cubic-hermite"}})
    }
    fn run(p:&Value,q:&Value)->Result<Value>{
        execute(p,q,&mut Budget::new(1<<27,1<<28),&AtomicBool::new(false))
    }
    #[test]
    fn zero_inertia_is_a_movable_dissipative_coordinate_not_a_pin(){
        let mut q=input();
        let actual=run(&program(),&q).unwrap();
        assert_eq!(actual["converged"],true);
        assert_eq!(actual["state"]["velocity"],json!([0.5,1.1875]));
        assert_eq!(actual["state"]["coordinates"],json!([0.0625,0.1484375]));
        assert_eq!(actual["integration"]["viscousMetric"]["trueZeroInertiaCoordinateCount"],1);
        assert_eq!(actual["integration"]["viscousMetric"]["artificialMassAdded"],false);
        q["constraints"]=json!([{"id":"cloth-root-contact","kind":"equal","compliance":0.,
            "residualScale":1.,"unit":"m","expression":{"op":"sub","args":[{"op":"coordinate","index":0},0.125]}}]);
        let projected=run(&program(),&q).unwrap();
        assert_eq!(projected["converged"],true);
        assert_eq!(projected["state"]["velocity"][0],1.);
        assert_eq!(projected["constraintGeneralizedImpulse"][0],0.25);
        q["initialContactImpact"]=json!({"id":"not-an-inertial-contact"});
        assert!(run(&program(),&q).unwrap_err().to_string().contains("viscous metric"));
    }
    #[test]
    fn continuous_original_viscous_equilibrium_requires_the_actual_entry_and_exit_velocities(){
        let mut p=program();
        p["forceSolve"]["independentViscousContinuousBalance"]=json!({
            "schema":"asterion.native-independent-mixed-viscous-continuous-balance/1",
            "coordinates":[0],"maximumAbsoluteResidualNewtons":1e-8,"maximumIntervals":128,"maximumDepth":16});
        let mut q=input();
        q["state"]["velocity"][0]=json!(0.5);
        let accepted=run(&p,&q).unwrap();
        assert_eq!(accepted["converged"],true);
        assert_eq!(accepted["integration"]["independentViscousContinuousBalance"]["wholeIntervalCovered"],true);
        assert_eq!(accepted["integration"]["independentViscousContinuousBalance"]["actualCoordinateReports"][0]["provedCells"],1);
        q["state"]["velocity"][0]=json!(5.);
        let refused=run(&p,&q).unwrap();
        assert_eq!(refused["forceVerification"]["state"],"converged");
        assert_eq!(refused["state"]["velocity"][0],0.5);
        assert_eq!(refused["converged"],false);
        assert_eq!(refused["integration"]["independentViscousContinuousBalance"]["wholeIntervalCovered"],false);
    }
    #[test]
    fn one_actual_equality_reaction_explains_both_mixed_dynamic_coordinates(){
        let mut p=program();
        p["forceSolve"]["independentViscousContinuousBalance"]=json!({
            "schema":"asterion.native-independent-mixed-viscous-continuous-balance/1","coordinates":[0,1],
            "maximumAbsoluteResidualNewtons":1e-8,"maximumIntervals":512,"maximumDepth":16,
            "activeEqualityReaction":{"schema":"asterion.native-independent-mixed-equality-reaction/1",
                "constraint":"coupled-root","pivotCoordinate":0,"maximumAbsoluteReactionNewtons":2.01,
                "maximumConstraintResidualMetres":0.001,"minimumAbsolutePivotGradient":0.5}});
        let mut q=input();
        q["state"]["velocity"]=json!([0.5,0.]);q["forces"]=json!([0.,-2.]);
        q["constraints"]=json!([{"id":"coupled-root","kind":"equal","compliance":0.,
            "residualScale":1.,"unit":"m","expression":{"op":"sub","args":[{"op":"add","args":[
                {"op":"coordinate","index":0},{"op":"coordinate","index":1}]},
                {"op":"mul","args":[0.5,{"op":"time"}]}]}}]);
        let actual=run(&p,&q).unwrap();
        assert_eq!(actual["converged"],true);
        assert!(real(&actual["state"]["velocity"][1]).unwrap().abs()<1e-12);
        let proof=&actual["integration"]["independentViscousContinuousBalance"];
        assert_eq!(proof["independentlyReconstructedEquality"]["constraint"],"coupled-root");
        for row in proof["actualCoordinateReports"].as_array().unwrap(){
            assert_eq!(row["completePartition"],true);
            assert!((real(&row["maximumObservedAbsoluteEqualityReactionNewtons"]).unwrap()-2.).abs()<1e-8);
        }
        p["forceSolve"]["independentViscousContinuousBalance"]["activeEqualityReaction"]["maximumAbsoluteReactionNewtons"]=json!(1.9);
        let refused=run(&p,&q).unwrap();
        assert_eq!(refused["forceVerification"]["state"],"converged");
        assert_eq!(refused["converged"],false);
    }

    #[test]
    fn actual_unilateral_mixed_load_requires_the_complete_named_active_surface_partition(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let triangles=json!([{"component":"body","triangle":8},{"component":"garment","triangle":2}]);
        let inputs=json!({"collisionGeometry":{"triangles":[{"source":triangles[0]},{"source":triangles[1]}]}});
        let mut geometry=json!({"state":"proved","coverageComplete":true,"pairs":[{"state":"proved",
            "coverageComplete":true,"triangles":[0,1],"intervals":[
                {"parameter":[0.,0.5],"classification":"proved-admitted-normal-only-finite-sliding-edge-contact",
                    "normalOnlySlidingEdgeContact":{"admittedConstraint":"contact"}},
                {"parameter":[0.5,1.],"classification":"proved-admitted-thickness-boundary-contact",
                    "exactFiniteEnvelope":{"admittedConstraint":"contact","gapVersusExactThicknessSum":"equal"}}]}]});
        assert!(complete_active_contact(&geometry,&inputs,&triangles,"contact",&mut b,&c).unwrap());
        assert!(!complete_active_contact(&geometry,&inputs,&triangles,"other-law",&mut b,&c).unwrap());
        geometry["pairs"][0]["intervals"][1]["exactFiniteEnvelope"]["gapVersusExactThicknessSum"]=json!("at-least");
        assert!(!complete_active_contact(&geometry,&inputs,&triangles,"contact",&mut b,&c).unwrap());
        geometry["pairs"][0]["intervals"][1]["classification"]=json!("proved-separated");
        assert!(!complete_active_contact(&geometry,&inputs,&triangles,"contact",&mut b,&c).unwrap());
    }
    #[test]
    fn mixed_observer_requires_separately_proved_frictionless_pivots_for_simultaneous_finite_loads()->Result<()>{
        use super::super::continuous::Path;
        let mut p=program();
        let locator=|component:&str|json!({"component":component,"triangle":0});
        let a=[locator("cloth-a"),locator("support-a")];let z=[locator("cloth-z"),locator("support-z")];
        let reaction=|id:&str,axis:usize,triangles:&[Value;2]|json!({
            "schema":"asterion.native-independent-mixed-unilateral-normal-reaction/1",
            "constraint":id,"pivotCoordinate":axis,"maximumAbsoluteReactionNewtons":4.,
            "maximumConstraintResidualMetres":0.001,"minimumAbsolutePivotGradient":0.5,
            "sourceTriangles":triangles});
        p["forceSolve"]["independentViscousContinuousBalance"]=json!({
            "schema":"asterion.native-independent-mixed-viscous-continuous-balance/1",
            "coordinates":[0,1],"maximumAbsoluteResidualNewtons":1e-8,"maximumIntervals":16,"maximumDepth":4,
            "activeUnilateralReactions":[reaction("first",0,&a),reaction("last",1,&z)]});
        let mut q=input();
        let axis=|index:usize|json!({"op":"coordinate","index":index});
        let constraint=|id:&str,index:usize|json!({"id":id,"kind":"nonnegative","unit":"m","compliance":0.,
            "expression":axis(index),"friction":{"coefficient":0.}});
        q["forces"]=json!([-2.,-3.]);q["constraints"]=json!([constraint("first",0),constraint("last",1)]);
        q["collisionGeometry"]=json!({"triangles":[{"source":a[0]},{"source":a[1]},{"source":z[0]},{"source":z[1]}]});
        // Isolated observer fixture. This is the actual independently verified
        // geometry contract, not a purported end-to-end independently solved scene.
        let receipt=|id:&str,first:usize|json!({"state":"proved","coverageComplete":true,
            "triangles":[first,first+1],"intervals":[{"parameter":[0.,1.],
                "classification":"proved-admitted-opposed-zero-thickness-contact",
                "coplanarContactWitness":{"admittedConstraint":id}}]});
        let geometry=json!({"state":"proved","coverageComplete":true,"pairs":[receipt("first",0),receipt("last",2)]});
        let zero=[0.;2];
        let path=Path{previous:&zero,previous_velocity:&zero,current:&zero,current_velocity:&zero,dt:0.125,cubic:true};
        let run=|p:&Value,q:&Value,geometry:&Value|->Result<Value>{
            let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
            Viscous::read(q,p,2,&mut b,&c)?.ok_or("actual mixed source")?
                .observe_continuous(q,p,&path,geometry,&mut b,&c)
        };
        let observed=run(&p,&q,&geometry)?;
        assert_eq!(observed["wholeIntervalCovered"],true);
        assert_eq!(observed["independentlyReconstructedSimultaneousUnilateralNormals"]["loadsNonnegativeThroughout"],true);
        assert_eq!(observed["actualCoordinateReports"][0]["maximumObservedAbsoluteSimultaneousReactionNewtons"],3.);
        let mut missing=geometry.clone();missing["pairs"][1]["intervals"][0]["parameter"]=json!([0.25,1.]);
        assert_eq!(run(&p,&q,&missing)?["wholeIntervalCovered"],false);
        q["constraints"][1]["expression"]=json!({"op":"add","args":[axis(0),axis(1)]});
        assert_eq!(run(&p,&q,&geometry)?["wholeIntervalCovered"],false);
        p["forceSolve"]["independentViscousContinuousBalance"]["simultaneousPivotMode"]=json!("directed-coupled");
        // R=(5 N, 3 N); the first column enters only pivot 0 while the
        // second enters both. The unique normal loads are 2 N and 3 N.
        q["forces"]=json!([-5.,-3.]);
        let coupled=run(&p,&q,&geometry)?;
        assert_eq!(coupled["wholeIntervalCovered"],true);
        assert_eq!(coupled["independentlyReconstructedSimultaneousUnilateralNormals"]["coupledDirectedPivotSolveWholeInterval"],true);
        assert_eq!(coupled["independentlyReconstructedSimultaneousUnilateralNormals"]["allCrossPivotVirtualWorkIdenticallyZero"],false);
        assert_eq!(coupled["actualCoordinateReports"][0]["maximumObservedAbsoluteSimultaneousReactionNewtons"],3.);
        assert_eq!(run(&p,&q,&missing)?["wholeIntervalCovered"],false);
        q["constraints"][0]["expression"]=q["constraints"][1]["expression"].clone();
        assert_eq!(run(&p,&q,&geometry)?["wholeIntervalCovered"],false);
        q["constraints"][0]=constraint("first",0);
        q["forces"]=json!([-2.,-3.]);  // the unique coupled first load is now -1 N
        assert_eq!(run(&p,&q,&geometry)?["wholeIntervalCovered"],false);
        q["constraints"][1]=constraint("last",1);q["forces"][1]=json!(1.);
        assert_eq!(run(&p,&q,&geometry)?["wholeIntervalCovered"],false);
        Ok(())
    }

    #[test]
    fn resumed_actual_state_dependent_overdamped_step_matches_direct_solve(){
        let mut q=input();
        q["forceExpressions"]=json!([{"op":"mul","args":[-4.,{"op":"coordinate","index":0}]},0.]);
        let p=program();
        let whole=run(&p,&q).unwrap();
        assert_eq!(whole["converged"],true);
        assert!((real(&whole["state"]["coordinates"][0]).unwrap()-1./18.).abs()<1e-9);
        let mut staged=p.clone();staged["operation"]=json!("constrained-step-stage");
        let mut completed=None;
        for ordinal in 0..64{
            let part=run(&staged,&q).unwrap();
            if part["state"]=="completed"{assert!(ordinal>0);completed=Some(part["solution"].clone());break;}
            assert_eq!(part["state"],"yielded");
            if ordinal==0{
                let mut substituted=q.clone();
                substituted["frontier"]=part["frontier"].clone();
                substituted["viscousMetric"]["diagonalDragKgPerSecond"][0]=json!(5.);
                assert!(run(&staged,&substituted).unwrap_err().to_string().contains("different step"));
            }
            q["frontier"]=part["frontier"].clone();
        }
        let resumed=completed.unwrap();
        assert_eq!(resumed["state"],whole["state"]);
        assert_eq!(resumed["forceVerification"],whole["forceVerification"]);
    }
}
