//! Exact-clock discrete Coulomb response for measured deformable material.
//! This is an endpoint velocity correction with the normal XPBD impulse
//! held fixed. No impulse is retroactively smeared over the incoming path.
use super::*;
use super::super::{friction,interval::Range,metric::Metric};

const LAW:&str="asterion.native-deformable-terminal-coulomb/1";
const RECEIPT:&str="asterion.native-deformable-terminal-friction/1";
#[derive(Clone,Copy)]
struct Policy{coefficient:f64,seat_error:f64,slip_error:f64,impulse_error:f64,hard_error:f64}
impl Policy{
    fn read(value:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if value["schema"]!=LAW||value.as_object().is_none_or(|v|v.len()!=8)||
            !matches!(value["bodyOffsetKinematics"].as_str(),Some("centre-sheets-only"|"normal-offset-body-material-sheet")){
            return Err("E_TYPE: actual measured terminal material Coulomb policy".into());
        }
        let policy=Self{coefficient:real(&value["coefficient"])?,seat_error:real(&value["maximumSeatErrorMetres"])?,
            slip_error:real(&value["maximumSlipResidualMetresPerSecond"])?,
            impulse_error:real(&value["maximumImpulseResidualNewtonSeconds"])?,
            hard_error:real(&value["maximumProtectedVelocityResidual"])?};
        if [policy.coefficient,policy.seat_error,policy.slip_error,policy.impulse_error,policy.hard_error].iter().any(|&v|v<=0.){
            return Err("E_TYPE: positive physically enrolled friction coefficient and residual bounds".into());
        }
        let evidence=rows(&value["parameterEvidence"],"E_UNIDENTIFIED: actual measured contact-law references")?;
        if evidence.is_empty(){return Err("E_UNIDENTIFIED: positive material friction cannot be guessed".into());}
        for item in evidence{b.charge(16,c)?;if item.as_str().is_none_or(str::is_empty){return Err("E_BINDING: exact measured friction parameter lineage".into());}}
        Ok(policy)
    }
}
pub(in super::super) fn read_policy<'a>(source:&'a Value,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<&'a Value>>{
    let Some(value)=super::super::optional(source,"friction")else{return Ok(None);};
    let physics=Policy::read(value,b,c)?;
    if program["allowMeasuredTerminalMaterialFriction"]!=true||
        physics.seat_error>=real(&source["searchDistanceMetres"])?||
        physics.seat_error>real(&source["maximumProjectionMismatchMetres"])?{
        return Err("E_SCOPE: measured terminal Coulomb needs signed calibration no broader than finite seat placement".into());
    }
    Ok(Some(value))
}
pub(in super::super) fn uses(row:&Value)->bool{row["friction"]["frame"]["schema"]==LAW}
pub(in super::super) fn admits(row:&Value,inputs:&Value,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if !uses(row){return Ok(());}
    let law=&row["friction"];let frame=Policy::read(&law["frame"],b,c)?;
    if program["frictionSolve"]["allowMeasuredTerminalMaterialFriction"]!=true||program["warmStart"]==true||
        program["collision"]["allowBoundSurfaceContact"]!=true||program["collision"]["contactLawWindows"].is_array()||
        !program["continuous"]["forceBalance"].is_null()||!inputs["viscousMetric"].is_null()||
        !inputs["initialContactImpact"].is_null()||!inputs["discoverContactImpact"].is_null()||
        inputs["signedBallisticFlight"]==true||inputs["clock"].is_null()||
        row["nativeMaterialComponent"]!=law["geometryBinding"]["first"]["component"]||
        law["geometryBinding"]["normal"]!="oriented-second-face"||real(&law["coefficient"])?!=frame.coefficient||
        real(&law["compliance"])?!=0.||
        !friction::independently_admits_boundary(row,&inputs["collisionGeometry"],b,c)?{
        return Err("E_SCOPE: exact-clock discrete material Coulomb needs an actual independently rebound fibre/body pair and no competing force or impact clock".into());
    }
    Ok(())
}
#[derive(Clone,Copy)]
enum SeatEvidence{Ordinary,SimultaneousOriginalMaterialPoints}
fn certified_seat(proof:&Value,first:usize,second:usize,id:&str,corner:usize,b:&mut Budget,c:&AtomicBool)->Result<Option<SeatEvidence>>{
    let pairs=rows(&proof["pairs"],"E_BINDING: complete independent original swept pair roster")?;
    let key=[first.min(second),first.max(second)];
    for pair in pairs{
        b.charge(32,c)?;
        let ids=&pair["triangles"];
        if ids[0].as_u64()!=Some(u64::try_from(key[0])?)||ids[1].as_u64()!=Some(u64::try_from(key[1])?){continue;}
        let Some(cell)=pair["intervals"].as_array().and_then(|v|v.last())else{return Ok(None);};
        if cell["parameter"][1].as_f64()!=Some(1.){return Ok(None);}
        let simultaneous=&cell["exactMeasuredTerminalMaterialPoints"];
        if !simultaneous.is_null(){
            if cell["classification"]!="proved-open-incoming-flight-with-simultaneous-measured-terminal-points"||
                simultaneous["bodyTriangle"].as_u64()!=Some(u64::try_from(first)?)||
                simultaneous["supportTriangle"].as_u64()!=Some(u64::try_from(second)?)||
                &simultaneous["actualTriangles"]!=ids||simultaneous["strictOpenPhaseClearanceForAllOriginalCorners"]!=true||
                simultaneous["noContinuousFrictionForceClaim"]!=true||simultaneous["pressureDistributionIdentified"]!=false{
                return Ok(None);
            }
            let lanes=rows(&simultaneous["lanes"],"E_INVARIANT: independent actual simultaneous terminal material points")?;
            if !matches!(lanes.len(),2|3){return Ok(None);}
            let mut selected=false;let mut previous=None;
            for (i,lane) in lanes.iter().enumerate(){
                b.charge(32,c)?;
                let vertex=size(&lane["originalBodyCorner"])?;
                let binding=identity(lane,"constraint")?;
                let weight=rows(&lane["actualTerminalMaterialWeights"],"E_INVARIANT: certified terminal original material coordinates")?;
                if vertex>=3||previous.is_some_and(|p|p>=vertex)||lane["onlyAtTerminalClock"]!=true||weight.len()!=3||
                    lanes[..i].iter().any(|entry|entry["constraint"]==binding){return Ok(None);}
                for range in weight{
                    let [lo,hi]=finite::<2>(range)?;
                    if lo<=0.||hi>=1.||hi<lo{return Ok(None);}
                }
                previous=Some(vertex);
                selected|=binding==id&&vertex==corner;
            }
            return Ok(selected.then_some(SeatEvidence::SimultaneousOriginalMaterialPoints));
        }
        for field in ["movingVertexFaceContact","coplanarContactWitness","exactZeroSheetEndpoint","exactTerminalContactAfterApproaching",
            "exactFiniteEnvelope","exactMovingAnchorEnvelope","exactNormalizedAnchorEnvelope","exactRotatingAnchorEnvelope","parallelThicknessEnvelope"]{
            b.charge(8,c)?;
            if cell[field]["admittedConstraint"]==id&&
                !(field=="exactZeroSheetEndpoint"&&cell[field]["atInitialBoundary"]!=false){
                return Ok(Some(SeatEvidence::Ordinary));
            }
        }
        return Ok(None);
    }
    Ok(None)
}
struct FrozenRow{coordinate:Vec<f64>,bias:f64}
fn inner(a:&[f64],z:&[f64],b:&mut Budget,c:&AtomicBool)->Result<f64>{
    b.charge(bytes(a.len(),8)?,c)?;super::super::dot(a,z)
}
impl FrozenRow{
    fn new(n:usize,bias:f64,b:&mut Budget)->Result<Self>{b.reserve(bytes(n,8)?)?;Ok(Self{coordinate:vec![0.;n],bias})}
    fn law(term:&Value,state:expression::State<'_>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let (_,g)=expression::sparse(term,state,program,b,c)?;
        if !g.velocity.is_empty(){return Err("E_SCOPE: terminal material chart positions cannot depend on incoming velocity".into());}
        let mut row=Self::new(state.coordinates.len(),g.time,b)?;
        for &(i,v) in &g.coordinates{row.coordinate[i]=v;}
        let extent=g.bytes()?;drop(g);b.release(extent);
        Ok(row)
    }
    fn speed(&self,v:&[f64],b:&mut Budget,c:&AtomicBool)->Result<f64>{let t=self.bias+inner(&self.coordinate,v,b,c)?;
        if !t.is_finite(){return Err("E_NUMERIC: finite actual relative material speed".into());}Ok(t)}
    fn sum(&mut self,row:&Self,k:f64,b:&mut Budget,c:&AtomicBool)->Result<()>{
        add_scaled(&mut self.coordinate,&row.coordinate,k,b,c)?;self.bias+=row.bias*k;
        if !self.bias.is_finite(){return Err("E_NUMERIC: finite actual material chart time partial".into());}Ok(())
    }
}
fn add_scaled(a:&mut [f64],z:&[f64],k:f64,b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(bytes(a.len(),8)?,c)?;
    for (x,y) in a.iter_mut().zip(z){*x+=k*y;if !x.is_finite(){return Err("E_NUMERIC: finite actual mass virtual work".into());}}
    Ok(())
}
struct Protected{raw:Vec<f64>,direction:Vec<f64>,norm:f64,scale:f64}
fn protected(admitted:&[Value],normal:&[f64],state:expression::State<'_>,metric:&Metric,program:&Value,b:&mut Budget,c:&AtomicBool)
    ->Result<(Vec<Protected>,Vec<(Vec<f64>,f64)>)>{
    let mut basis:Vec<Protected>=Vec::new();let mut original=Vec::new();
    b.reserve(bytes(admitted.len(),192)?)?;
    for (row,&impulse) in admitted.iter().zip(normal){
        b.charge(24,c)?;
        if real(&row["compliance"])?!=0.||row["kind"]!="equal"&&!(row["kind"]=="nonnegative"&&impulse>0.){continue;}
        let raw=FrozenRow::law(&row["expression"],state,program,b,c)?.coordinate;
        let scale=real(&row["residualScale"])?;
        if scale<=0.{return Err("E_TYPE: actual protected hard velocity scale".into());}
        let mut direction=metric.inverse(&raw,b,c)?;
        let original_norm=inner(&raw,&direction,b,c)?;
        if original_norm<0.{return Err("E_NUMERIC: actual positive protected inertia".into());}
        let mut chart=raw.clone();b.reserve(bytes(raw.len(),8)?)?;
        // Modified Gram-Schmidt with two passes in the kinetic metric.
        for _ in 0..2{for prior in &basis{
            let k=-inner(&prior.raw,&direction,b,c)?/prior.norm;
            add_scaled(&mut chart,&prior.raw,k,b,c)?;
            add_scaled(&mut direction,&prior.direction,k,b,c)?;
        }}
        let norm=inner(&chart,&direction,b,c)?;
        if norm>128.*f64::EPSILON*original_norm&&norm.is_finite(){
            basis.push(Protected{raw:chart,direction,norm,scale});
        }else{b.release(bytes(raw.len(),16)?);}
        original.push((raw,scale));
    }
    Ok((basis,original))
}
fn constrained(metric:&Metric,row:&[f64],hard:&[Protected],b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
    let mut out=metric.inverse(row,b,c)?;
    for _ in 0..2{for prior in hard{
        let scale=-inner(&prior.raw,&out,b,c)?/prior.norm;
        if prior.scale<=0.{return Err("E_INVARIANT: actual protected friction row scale".into());}
        add_scaled(&mut out,&prior.direction,scale,b,c)?;
    }}
    Ok(out)
}
struct MaterialContact<'a>{index:usize,id:&'a str,model:Policy,a:FaceKey<'a>,z:FaceKey<'a>,corner:usize,
    weight:Vector,numeric_gap:f64, radius:f64, seat:SeatEvidence,rows:[FrozenRow;2], directions:[Vec<f64>;2],matrix:[f64;3], impulse:[f64;2]}
type FaceKey<'a>=(&'a str,usize);
fn world(source:&[Value],state:expression::State<'_>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Vector>{
    let mut p=[0.;3];for (out,term)in p.iter_mut().zip(source){*out=expression::scalar(term,state,program,b,c)?;}Ok(p)
}
fn corners<'a>(geometry:&Geometry<'a>,id:FaceKey<'a>)->Result<[&'a [Value];3]>{
    let indices=geometry.faces.get(&id).ok_or("E_BINDING: actual friction body/garment collision triangles")?;
    Ok([geometry.point(id.0,indices[0])?,geometry.point(id.0,indices[1])?,geometry.point(id.0,indices[2])?])
}
#[allow(clippy::too_many_arguments)]
fn reopen<'a>(index:usize,row:&'a Value,normal:f64,dt:f64,scene:&'a Value,geometry:&Geometry<'a>,indices:&BTreeMap<FaceKey<'a>,usize>,
    collision:&Value,state:expression::State<'_>,metric:&Metric,hard:&[Protected],program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<MaterialContact<'a>>>{
    let id=identity(row,"id")?;let law=&row["friction"];let enrollment=&law["geometryBinding"];let model=Policy::read(&law["frame"],b,c)?;
    let first=(identity(&enrollment["first"],"component")?,size(&enrollment["first"]["triangle"])?);
    let second=(identity(&enrollment["second"],"component")?,size(&enrollment["second"]["triangle"])?);
    let radius=real(&scene["surfacePhysics"][second.0]["thickness"])?;
        if real(&scene["surfacePhysics"][first.0]["thickness"])?!=0.||radius<0.||
        radius>0.&&law["frame"]["bodyOffsetKinematics"]!="normal-offset-body-material-sheet"{
        return Err("E_SCOPE: terminal friction needs the garment material sheet and a physically identified offset body skin, not invented cloth-envelope spin".into());
    }
    let a_index=*indices.get(&first).ok_or("E_BINDING: actual original garment friction face index")?;
    let z_index=*indices.get(&second).ok_or("E_BINDING: actual original body friction face index")?;
    let first_weight=finite::<3>(&enrollment["anchors"]["first"]["barycentric"])?;
    let Some(corner)=first_weight.iter().position(|v|*v==1.)else{return Ok(None);};
    if first_weight.iter().enumerate().any(|(i,&w)|if i==corner{w!=1.}else{w!=0.}){return Ok(None);}
    let Some(seat)=certified_seat(collision,a_index,z_index,id,corner,b,c)?else{return Ok(None);};
    let a=corners(geometry,first)?;let z=corners(geometry,second)?;
    let p=world(a[corner],state,program,b,c)?;
    let posed=[world(z[0],state,program,b,c)?,world(z[1],state,program,b,c)?,world(z[2],state,program,b,c)?];
    let Some((distance,weight))=rest_contact_seat(p,posed,radius+model.seat_error,radius-model.seat_error,model.seat_error,b,c)?
        else{return Ok(None);};
    let _=friction::basis(law,row,state,program,b,c)?;
    let n=state.coordinates.len();
    let mut relative=[FrozenRow::new(n,0.,b)?,FrozenRow::new(n,0.,b)?,FrozenRow::new(n,0.,b)?];
    for axis in 0..3{
        relative[axis]=FrozenRow::law(&a[corner][axis],state,program,b,c)?;
        b.release(bytes(n,8)?);
        for k in 0..3{
            let rhs=FrozenRow::law(&z[k][axis],state,program,b,c)?;
            relative[axis].sum(&rhs,-weight[k],b,c)?;b.release(bytes(n,8)?);
        }
        if radius!=0.{
            // The body surface was explicitly enrolled as an offset moving
            // material shell. Differentiate that same offset at fixed
            // current material weights, never the tangent basis or weights.
            let surface_normal=FrozenRow::law(&law["normalVector"][axis],state,program,b,c)?;
            relative[axis].sum(&surface_normal,-radius,b,c)?;b.release(bytes(n,8)?);
        }
    }
    let mut rows_tangent=[FrozenRow::new(n,0.,b)?,FrozenRow::new(n,0.,b)?];
    for (i,out) in rows_tangent.iter_mut().enumerate(){
        let direction=world(triple(&law["basisVectors"][i])?,state,program,b,c)?;
        for k in 0..3{out.sum(&relative[k],direction[k],b,c)?;}
    }
    drop(relative);b.release(bytes(n,24)?);
    let d0=constrained(metric,&rows_tangent[0].coordinate,hard,b,c)?;
    let d1=constrained(metric,&rows_tangent[1].coordinate,hard,b,c)?;
    let cross=0.5*inner(&rows_tangent[0].coordinate,&d1,b,c)?+0.5*inner(&rows_tangent[1].coordinate,&d0,b,c)?;
    let matrix=[inner(&rows_tangent[0].coordinate,&d0,b,c)?,cross,inner(&rows_tangent[1].coordinate,&d1,b,c)?];
    let cap=model.coefficient*(normal/dt);
    if !cap.is_finite()||cap<=0.||matrix[0]<0.||matrix[2]<0.{return Err("E_NUMERIC: positive finite actual tangent inertia and impulse cone".into());}
    Ok(Some(MaterialContact{index,id,model,a:first,z:second,corner,weight,numeric_gap:distance-radius,
        radius:cap,seat,rows:rows_tangent,directions:[d0,d1],matrix,impulse:[0.;2]}))
}
fn norm(v:[f64;2])->f64{libm::hypot(v[0],v[1])}
fn minimize(matrix:[f64;3],rhs:[f64;2],cap:f64,pivot:f64,maximum:usize,epsilon:f64,b:&mut Budget,c:&AtomicBool)->Result<[f64;2]>{
    if rhs==[0.;2]{return Ok([0.;2]);}
    let free=friction::solve_disk_linear_system(matrix,rhs,0.,pivot)?;
    if let Some(answer)=free.filter(|v|norm(*v)<=cap){return Ok(answer);}
    for (a,z) in [(0,1),(1,0)]{
        let diagonal=matrix[2*a];
        if matrix[1]==0.&&matrix[2*z]==0.&&diagonal>0.&&rhs[z]==0.{
            let mut answer=[0.;2];answer[a]=(rhs[a]/diagonal).clamp(-cap,cap);return Ok(answer);
        }
    }
    let mut high=norm(rhs)/cap;
    let mut upper=None;
    for _ in 0..maximum{
        b.charge(64,c)?;
        if !high.is_finite()||high<=0.{return Err("E_NUMERIC: bounded actual Coulomb metric shift".into());}
        if let Some(value)=friction::solve_disk_linear_system(matrix,rhs,high,pivot)?.filter(|v|norm(*v)<=cap){
            upper=Some(value);break;
        }
        high*=2.;
    }
    let mut answer=upper.ok_or("E_UNIDENTIFIED: no finite dissipative Coulomb disk candidate under the signed work bound")?;
    let mut low=0.;
    for _ in 0..maximum{
        b.charge(64,c)?;
        let mid=low+(high-low)*0.5;
        if mid<=low||mid>=high{break;}
        match friction::solve_disk_linear_system(matrix,rhs,mid,pivot)?.filter(|v|norm(*v)<=cap){
            Some(value)=>{answer=value;high=mid;},None=>low=mid,
        }
        if cap-norm(answer)<=epsilon{break;}
    }
    Ok(answer)
}
fn slip(row:&MaterialContact<'_>,velocity:&[f64],b:&mut Budget,c:&AtomicBool)->Result<[f64;2]>{
    Ok([row.rows[0].speed(velocity,b,c)?,row.rows[1].speed(velocity,b,c)?])
}
fn kkt(momentum:[f64;2],speed:[f64;2],cap:f64,policy:Policy)->bool{
    let magnitude=norm(momentum);let sliding=norm(speed);
    if magnitude>cap+policy.impulse_error{return false;}
    if sliding<=policy.slip_error{return true;}
    let wanted=speed.map(|s|-s*cap/sliding);
    norm([momentum[0]-wanted[0],momentum[1]-wanted[1]])<=policy.impulse_error
}
fn work_bound(impulse:[f64;2],start:[f64;2],end:[f64;2])->Range{
    (0..2).fold(Range::exact(0.),|value,i|value.add(Range::exact(impulse[i])
        .mul(Range::exact(start[i]).add(Range::exact(end[i])).mul(Range::exact(0.5)))))
}

#[allow(clippy::too_many_arguments)]
pub(in super::super) fn apply(program:&Value,inputs:&Value,collision:&Value,coordinates:&[f64],velocity:&[f64],
    normal:&[f64],dt:f64,time:f64,b:&mut Budget,c:&AtomicBool)->Result<Option<(Vec<f64>,Value)>>{
    let source=rows(&inputs["constraints"],"E_BINDING: original material response rows")?;
    if source.len()!=normal.len(){return Err("E_INVARIANT: measured friction must use complete actual normal impulse state".into());}
    let mut active=0usize;
    for (row,&value) in source.iter().zip(normal){b.charge(4,c)?;if uses(row)&&value>0.{active+=1;}}
    if active==0{return Ok(None);}
    if collision["state"]!="proved"||collision["coverageComplete"]!=true{
        return Err("E_UNIDENTIFIED: unproved original swept geometry does not authorize measured tangential response".into());
    }
    let output=b.with_live_scope(|b|{
        let scene=&inputs["collisionGeometry"];
        let geometry=Geometry::read(scene,b,c)?;
        let state=expression::State{coordinates,velocity,time:Some(time)};
        let metric=Metric::parse(inputs,state,program,b,c)?;
        let (hard,all_protected)=protected(source,normal,state,&metric,program,b,c)?;
        let original=rows(&scene["triangles"],"E_BINDING: complete actual friction source faces")?;
        b.reserve(bytes(original.len(),128)?)?;
        let mut indices=BTreeMap::new();
        for (i,row) in original.iter().enumerate(){
            b.charge(32,c)?;
            let id=(identity(&row["source"],"component")?,size(&row["source"]["triangle"])?);
            if indices.insert(id,i).is_some(){return Err("E_BINDING: actual friction source triangles are unique".into());}
        }
        let mut contacts=Vec::new();contacts.try_reserve_exact(active)?;b.reserve(bytes(active,768)?)?;
        for (i,(row,&value)) in source.iter().zip(normal).enumerate(){
            if !uses(row)||value<=0.{continue;}
            let law=reopen(i,row,value,dt,scene,&geometry,&indices,collision,state,&metric,&hard,program,b,c)?
                .ok_or("E_UNIDENTIFIED: active garment XPBD normal has no independently witnessed finite terminal material contact for friction")?;
            contacts.push(law);
        }
        let numerics=&program["frictionSolve"];
        let maximum=size(&numerics["maximumIterations"])?;
        let pivot=real(&numerics["pivotTolerance"])?;
        if maximum==0||pivot<=0.||pivot>=1.{return Err("E_TYPE: actual bounded material friction iteration/pivot policy".into());}
        let n=velocity.len();
        b.reserve(bytes(n,40)?)?;
        let mut after=velocity.to_vec();let mut converged=false;let mut iterations=0;
        for sweep in 0..maximum{
            b.charge(1,c)?;iterations=sweep+1;
            for row in &mut contacts{
                b.charge(64,c)?;
                let [a,z]=slip(row,&after,b,c)?;
                let [p,q]=row.impulse;let w=row.matrix;
                let rhs=[w[0]*p+w[1]*q-a,w[1]*p+w[2]*q-z];
                if rhs.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual finite generalized tangent preference".into());}
                let next=minimize(w,rhs,row.radius,pivot,maximum,row.model.impulse_error,b,c)?;
                add_scaled(&mut after,&row.directions[0],next[0]-p,b,c)?;
                add_scaled(&mut after,&row.directions[1],next[1]-q,b,c)?;
                row.impulse=next;
            }
            converged=true;
            for row in &contacts{converged&=kkt(row.impulse,slip(row,&after,b,c)?,row.radius,row.model);}
            if converged{break;}
        }
        if !converged{return Err("E_UNIDENTIFIED: simultaneous measured Coulomb velocity solve did not meet signed exact endpoint residuals".into());}
        let changes=after.iter().zip(velocity).map(|(z,a)|z-a).collect::<Vec<_>>();
        let mut rebuilt=vec![0.;n];
        let mut total=Range::exact(0.);let mut rows=Vec::new();
        rows.try_reserve_exact(contacts.len())?;
        let mut impulse_limit=f64::INFINITY;let mut hard_limit=f64::INFINITY;
        for row in &contacts{
            let before=slip(row,velocity,b,c)?;let end=slip(row,&after,b,c)?;
            if !kkt(row.impulse,end,row.radius,row.model){
                return Err("E_UNIDENTIFIED: independent terminal Coulomb slip/cone check disagrees".into());
            }
            let work=work_bound(row.impulse,before,end);
            let final_power=work_bound(row.impulse,end,end);
            if !work.defined||!final_power.defined||final_power.high>0.{
                return Err("E_UNIDENTIFIED: measured terminal Coulomb would assist actual slip".into());
            }
            total=total.add(work);
            impulse_limit=impulse_limit.min(row.model.impulse_error);hard_limit=hard_limit.min(row.model.hard_error);
            for (p,d) in row.impulse.into_iter().zip(&row.directions){add_scaled(&mut rebuilt,d,p,b,c)?;}
            b.reserve(3072)?;
            rows.push(json!({"constraint":row.id,"sourceConstraintIndex":row.index,"clothFace":[row.a.0,json!(row.a.1)],
                "bodyFace":[row.z.0,json!(row.z.1)],"originalClothCorner":row.corner,"reopenedBodyMaterialWeights":row.weight,
                "sameFaceSimultaneousOriginalMaterialPoint":matches!(row.seat,SeatEvidence::SimultaneousOriginalMaterialPoints),
                "metreSeatResidual":row.numeric_gap,"signedSeatCalibrationMetres":row.model.seat_error,
                "coefficient":row.model.coefficient,"sourceNormalImpulseNewtonSeconds":normal[row.index]/dt,
                "coulombRadiusNewtonSeconds":row.radius,"tangentImpulseNewtonSeconds":row.impulse,
                "relativeVelocityBeforeMetresPerSecond":before,"relativeVelocityAfterMetresPerSecond":end,
                "effectiveInverseMass":row.matrix,"relativeWorkJoulesEnclosure":[work.low,work.high],
                "regime":if norm(end)<=row.model.slip_error{"stick-within-signed-velocity-calibration"}else{"opposing-slip"}}));
        }
        if !total.defined||total.high>0.{
            return Err("E_UNIDENTIFIED: terminal coupled Coulomb update lacks a nonpositive relative work bound".into());
        }
        let diff=changes.iter().zip(&rebuilt).map(|(a,z)|a-z).collect::<Vec<_>>();
        let momentum_error=metric.momentum(&diff,b,c)?.iter().map(|x|x.abs()).fold(0.,f64::max);
        if !momentum_error.is_finite()||momentum_error>impulse_limit{
            return Err("E_UNIDENTIFIED: independent kinetic momentum replay disagrees with proposed terminal impulse".into());
        }
        let mut hard_residual: f64=0.;
        for (original,scale) in &all_protected{hard_residual=hard_residual.max((inner(original,&changes,b,c)?/scale).abs());}
        if hard_residual>hard_limit{return Err("E_UNIDENTIFIED: terminal friction would disturb a hard attachment or active normal velocity".into());}
        let momentum=metric.momentum(&changes,b,c)?;
        b.reserve(bytes(n,128)?.checked_add(4096).ok_or("E_LIMIT: retained terminal friction phase receipt")?)?;
        let receipt=json!({"schema":RECEIPT,"state":"proved-discrete-dissipative-material-impulse",
            "sourceClock":inputs["clock"]["end"],"originalVelocity":velocity,"actualPostFrictionVelocity":after,
            "actualVelocityChange":changes,"generalizedMomentumChange":momentum,
             "normalReactionSource":"actual XPBD normal impulse; not a continuous force or pressure estimate",
            "energyScope":"relative contact work; independently prescribed body/attachment motion can exchange actuator work",
            "solverSweeps":iterations,"relativeWorkJoulesEnclosure":[total.low,total.high],
            "replayedImpulseMaximumResidualNewtonSeconds":momentum_error,"protectedVelocityMaximumScaledResidual":hard_residual,
            "wholeSceneSweptGeometryVerifiedBeforeImpulse":true,"incomingPositionPathRewritten":false,
            "contacts":rows,"continuousFrictionForceCertified":false,"empiricalAcceptance":"pending"});
        Ok((after,receipt))
    })?;
    let retained=bytes(output.0.capacity(),8)?.checked_add(held(&output.1,b,c)?).ok_or("E_LIMIT: retained terminal material friction")?;
    b.reserve(retained)?;
    Ok(Some(output))
}

/// Lightweight independent phase binding. Consumers still require the
/// original solver-generated receipt and exact incoming path separately.
pub(crate) fn matches_phase(receipt:&Value,clock:&Value,incoming:&Value,outgoing:&Value)->bool{
    let work=&receipt["relativeWorkJoulesEnclosure"];
    let admissible=work.as_array().is_some_and(|v|v.len()==2)&&
        work[0].as_f64().zip(work[1].as_f64()).is_some_and(|(lo,hi)|lo.is_finite()&&hi.is_finite()&&lo<=hi&&hi<=0.);
    admissible&&receipt["contacts"].as_array().is_some_and(|v|!v.is_empty())&&
        receipt["schema"]==RECEIPT&&receipt["state"]=="proved-discrete-dissipative-material-impulse"&&
        receipt["sourceClock"]==*clock&&receipt["originalVelocity"]==*incoming&&receipt["actualPostFrictionVelocity"]==*outgoing&&
        receipt["wholeSceneSweptGeometryVerifiedBeforeImpulse"]==true&&receipt["incomingPositionPathRewritten"]==false
}

#[cfg(test)]
mod future_terminal {
    use super::*;
    fn case(b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
        let q=|i:usize|json!({"op":"coordinate","index":i});
        let cloth=[[q(0),json!(0.5),q(1)],[json!(1.125),json!(0.25),json!(0.375)],
            [json!(0.25),json!(1.125),json!(0.375)]];
        let body=[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.]].map(|row|row.map(|v|json!(v)));
        let vertices=cloth.iter().chain(&body).enumerate().map(|(i,row)|
            json!({"id":i,"source":{"component":if i<3{"fabric"}else{"skin"},"vertex":i%3},"position":row})).collect::<Vec<_>>();
        let source=json!({"schema":"asterion.mechanical-collision-geometry/1","positionUnit":"m","frame":"world",
            "vertices":vertices,"surfacePhysics":{"fabric":{"domain":"surface","thickness":0.},"skin":{"domain":"surface","thickness":0.}},
            "triangles":[{"id":0,"source":{"component":"fabric","triangle":0},"vertices":[0,1,2],"thickness":0.},
                {"id":1,"source":{"component":"skin","triangle":0},"vertices":[3,4,5],"thickness":0.}]});
        let calibration=json!({"schema":LAW,"coefficient":0.5,"maximumSeatErrorMetres":1e-8,
            "maximumSlipResidualMetresPerSecond":1e-8,"maximumImpulseResidualNewtonSeconds":1e-8,
            "maximumProtectedVelocityResidual":1e-8,"parameterEvidence":["independent-material-coulomb-fixture"],
            "bodyOffsetKinematics":"centre-sheets-only"});
        let law=compile_contact(&source,"fabric",0,cloth.each_ref().map(|v|&v[..]),"skin",0,body.each_ref().map(|v|&v[..]),
            0,[0.4375,0.3125,0.25],0.,1e-8,"moving cloth normal",json!({}),Some(&calibration),b,c)?;
        let start=json!({"numerator":0,"denominator":1});let end=json!({"numerator":1,"denominator":1});
        let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"constrained-step",
            "maximumExpressionNodes":2048,"maximumExpressionDepth":32,"maximumIterations":32,"residualTolerance":1e-8,"warmStart":false,
            "frictionSolve":{"basisTolerance":1e-8,"pivotTolerance":1e-9,"maximumIterations":32,"multiplierTolerance":1e-9,
                "allowMeasuredTerminalMaterialFriction":true},
            "forceSolve":{"maximumForceIterationsPerStage":1},
            "continuous":{"maximumIntervals":64,"maximumDepth":10,"minimumParameterWidth":0.0001,"scaledTolerance":1e-8,
                "allowVariableContactNormalization":true,"automaticFiniteFaceFeatures":{"maximumPointFeatures":3,"maximumPlaneRoots":12}},
            "collision":{"maximumVertices":6,"maximumTriangles":2,"maximumPairs":1,"maximumCoverageCells":8,
                "leafTriangles":2,"maximumIntervals":64,"maximumDepth":10,"minimumParameterWidth":0.0001,"allowBoundSurfaceContact":true}});
        let inputs=json!({"dt":1.,"time":0.,"damping":0.,"clock":{"start":start,"end":end,"units":"s"},
            "trajectory":{"interpolation":"linear"},"inverseMass":{"diagonal":[1.,1.]},
            "forces":[0.,0.],"coordinateUnits":["m","m"],"state":{"coordinates":[0.5,0.125],"velocity":[0.125,-0.25]},
            "collisionGeometry":source,"constraints":[law]});
        Ok((program,inputs))
    }

    #[test]
    fn actual_mechanical_terminal_slip_dissipates_and_replays_without_rewriting_incoming_position()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let (mut program,inputs)=case(&mut b,&cancel)?;
        let run=super::super::super::execute;
        let direct=run(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(direct["converged"],true);
        assert_eq!(direct["state"]["coordinates"],json!([0.625,0.]));
        assert_eq!(direct["continuousVerification"]["path"]["endVelocity"],json!([0.125,-0.125]));
        assert_eq!(direct["state"]["velocity"],json!([0.0625,-0.125]));
        let terminal=&direct["integration"]["terminalMaterialFriction"];
        assert_eq!(terminal["contacts"][0]["tangentImpulseNewtonSeconds"],json!([-0.0625,0.]));
        assert!(terminal["relativeWorkJoulesEnclosure"][1].as_f64().unwrap()<0.);
        assert_eq!(terminal["continuousFrictionForceCertified"],false);
        assert!(matches_phase(terminal,&inputs["clock"]["end"],
            &direct["continuousVerification"]["path"]["endVelocity"],&direct["state"]["velocity"]));
        assert!(!matches_phase(terminal,&inputs["clock"]["start"],
            &direct["continuousVerification"]["path"]["endVelocity"],&direct["state"]["velocity"]));
        program["operation"]=json!("constrained-step-stage");
        let staged=run(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(staged["state"],"completed");
        assert_eq!(staged["solution"]["integration"]["terminalMaterialFriction"],*terminal);
        assert_eq!(staged["solution"]["state"],direct["state"]);
        program["frictionSolve"]["allowMeasuredTerminalMaterialFriction"]=Value::Bool(false);
        assert!(run(&program,&inputs,&mut b,&cancel).is_err());
        Ok(())
    }

    #[test]
    fn simultaneous_original_terminal_points_apply_opposing_measured_tangent_impulses()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<32);
        let (mut program,mut inputs)=case(&mut b,&cancel)?;
        let q=|i:usize|json!({"op":"coordinate","index":i});
        let cloth=[
            [q(0),json!(0.5),q(1)],
            [q(2),json!(0.5),q(3)],
            [json!(0.25),json!(1.125),json!(0.375)],
        ];
        let body=[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.]].map(|row|row.map(|v|json!(v)));
        for (i,p) in cloth.iter().enumerate(){inputs["collisionGeometry"]["vertices"][i]["position"]=json!(p);}
        let calibration=inputs["constraints"][0]["friction"]["frame"].clone();
        let geometry=&inputs["collisionGeometry"];
        let mut contacts=Vec::new();
        for (corner,(id,weights)) in [("edge-A",[0.4375,0.3125,0.25]),("edge-B",[0.3125,0.4375,0.25])].into_iter().enumerate(){
            contacts.push(compile_contact(geometry,"fabric",0,cloth.each_ref().map(|v|&v[..]),"skin",0,body.each_ref().map(|v|&v[..]),
                corner,weights,0.,1e-8,id,json!({}),Some(&calibration),&mut b,&cancel)?);
        }
        inputs["constraints"]=json!(contacts);
        inputs["state"]["coordinates"]=json!([0.5,0.125,1.,0.125]);
        inputs["state"]["velocity"]=json!([0.125,-0.25,-0.125,-0.25]);
        inputs["inverseMass"]["diagonal"]=json!([1.,1.,1.,1.]);
        inputs["coordinateUnits"]=json!(["m","m","m","m"]);inputs["forces"]=json!([0.,0.,0.,0.]);
        program["collision"]["allowMeasuredSimultaneousTerminalMaterialPoints"]=json!(true);
        program["collision"]["measuredTerminalSupportDirections"]=json!({"edge-A":[0.,0.,1.],"edge-B":[0.,0.,1.]});
        let run=super::super::super::execute;
        let direct=run(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(direct["converged"],true);
        assert_eq!(direct["state"]["coordinates"],json!([0.625,0.,0.875,0.]));
        assert_eq!(direct["continuousVerification"]["path"]["endVelocity"],json!([0.125,-0.125,-0.125,-0.125]));
        assert_eq!(direct["state"]["velocity"],json!([0.0625,-0.125,-0.0625,-0.125]));
        let witness=&direct["continuousVerification"]["geometry"]["pairs"][0]["intervals"][0]["exactMeasuredTerminalMaterialPoints"];
        assert_eq!(witness["independentNormalWorkMinor"]["coordinates"],json!([1,3]));
        assert_eq!(witness["strictOpenPhaseClearanceForAllOriginalCorners"],true);
        assert_eq!(witness["pressureDistributionIdentified"],false);
        let response=&direct["integration"]["terminalMaterialFriction"];
        let rows=response["contacts"].as_array().unwrap();
        assert_eq!(rows.len(),2);
        for (row,(index,tangent)) in rows.iter().zip([(0,-0.0625),(1,0.0625)]){
            assert_eq!(row["originalClothCorner"],json!(index));
            assert_eq!(row["sameFaceSimultaneousOriginalMaterialPoint"],true);
            assert_eq!(row["tangentImpulseNewtonSeconds"],json!([tangent,0.]));
            assert!(row["relativeWorkJoulesEnclosure"][1].as_f64().is_some_and(|x|x<0.));
        }
        assert!(matches_phase(response,&inputs["clock"]["end"],
            &direct["continuousVerification"]["path"]["endVelocity"],&direct["state"]["velocity"]));
        assert_eq!(response["continuousFrictionForceCertified"],false);
        program["operation"]=json!("constrained-step-stage");
        let stage=run(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(stage["state"],"completed");
        assert_eq!(stage["solution"]["integration"]["terminalMaterialFriction"],*response);
        let mut earlier_overlap=inputs.clone();
        earlier_overlap["state"]["coordinates"][3]=json!(-0.125);
        assert!(!matches!(run(&program,&earlier_overlap,&mut b,&cancel),Ok(v) if v["solution"]["converged"]==true));
        program["collision"]["measuredTerminalSupportDirections"]["edge-B"]=json!([0.,0.,-1.]);
        assert!(run(&program,&inputs,&mut b,&cancel).is_err());
        Ok(())
    }

    #[test]
    fn coupled_tangential_mass_minimizer_uses_different_generalized_directions_and_never_adds_relative_energy()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<23);
        let w=[2.,0.5,1.];
        let before=[2.,1.];
        let p=minimize(w,[-before[0],-before[1]],0.25,1e-10,32,1e-10,&mut b,&cancel)?;
        let after=[before[0]+w[0]*p[0]+w[1]*p[1],before[1]+w[1]*p[0]+w[2]*p[1]];
        assert!(norm(p)<=0.25&&p[0]<0.&&p[1]<0.);
        let independent=work_bound(p,before,after);
        assert!(independent.defined&&independent.high<0.);
        Ok(())
    }
}
