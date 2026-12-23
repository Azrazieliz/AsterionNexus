//! Independently measured flat moving bed patches over a stated stationary
//! datum. A cell free surface is horizontal and shared by two submerged
//! subareas. Crossing a local wet/dry front is not represented by this law.
use super::*;

pub(super) struct Patch{pub cell:usize,pub fraction:f64,pub(super) triangles:Vec<usize>}
pub(super) fn read(raw:&Value,cells:usize,maximum_triangles:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<Patch>>{
    if raw["stationaryRemainderAtOriginalDatum"]!=true{return Err("E_SCOPE: stated stationary partial-floor complement".into());}
    let rows=array(&raw["patches"])?;
    if rows.is_empty()||rows.len()>cells{return Err("E_LIMIT: actual partial cell footprint population".into());}
    b.reserve(bytes(rows.len(),192)?)?;
    let(mut used,mut faces)=(BTreeSet::new(),BTreeSet::new());
    let mut out=Vec::with_capacity(rows.len());
    for r in rows{
        b.charge(42,c)?;
        let cell=size(&r["cell"])?;
        let fraction=real(&r["areaFraction"])?;
        let raw=array(&r["triangles"])?;
        if cell>=cells||fraction<=0.||fraction>=1.||raw.is_empty()||raw.len()>maximum_triangles||!used.insert(cell){
            return Err("E_SCOPE: unique, strictly partial hydraulic cell and actual original patch faces".into());
        }
        b.reserve(bytes(raw.len(),96)?)?;
        let mut triangles=Vec::with_capacity(raw.len());
        for tri in raw{
            b.charge(21,c)?;
            let id=size(tri)?;
            if !faces.insert(id){return Err("E_BINDING: duplicated original partial-floor geometry".into());}
            triangles.push(id);
        }
        out.push(Patch{cell,fraction,triangles});
    }
    Ok(out)
}

pub(super) fn locate(body:&Body,map:&BTreeMap<(&str,usize),&Value>,vertices:&[Value],q:&[f64],axes:[usize;2],vertical:usize,
    origin:[f64;2],spacing:[f64;2],columns:usize,base:&[f64],support:&mut BTreeMap<usize,Vec<[[f64;2];3]>>,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    for patch in &body.partial_faces{
        let projected=b.with_live_scope(|b|{
            b.reserve(bytes(patch.triangles.len(),192)?)?;
            let plane=base[patch.cell]+body.entry.offset;
            let mut selected=Vec::with_capacity(patch.triangles.len());
            for &id in &patch.triangles{
                let face=map.get(&(body.name.as_str(),id)).ok_or("E_BINDING: original partial moving floor face is missing")?;
                if real(&face["thickness"])?!=0.{return Err("E_UNIDENTIFIED: planar impermeable partial patch thickness".into());}
                selected.push(project_footprint(body,face,vertices,q,axes,vertical,b,c)?
                    .filter(|v|v.1==[plane;3]).ok_or("E_BINDING: original partial floor plane mismatch")?.0);
            }
            footprint::prove_fraction(&selected,patch.cell,patch.fraction,base.len(),columns,origin,spacing,b,c)?;
            let ids=patch.triangles.iter().copied().collect::<BTreeSet<_>>();
            for (&(name,index),&face) in map{
                b.charge(19,c)?;
                if name!=body.name||ids.contains(&index){continue;}
                let Some((projected,elevations))=project_footprint(body,face,vertices,q,axes,vertical,b,c)?else{continue;};
                if elevations==[plane;3]{footprint::reject_extra_in_cell(projected,patch.cell,columns,origin,spacing,b,c)?;}
            }
            // Hold the original projection after its area/coverage proof,
            // so clearance uses actual triangle edges, not cell membership.
            Ok::<_,Box<dyn std::error::Error>>(selected)
        })?;
        if support.insert(patch.cell,projected).is_some(){return Err("E_BINDING: duplicate retained moving-floor particle support".into());}
    }
    Ok(())
}

pub(super) fn stable_clock(p:&Plan,g:f64,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let e=Range::exact;
    let factor=e(p.area).mul(e(p.density)).mul(e(g));
    let mut time=p.step;
    for body in &p.bodies{
        let mut slope=e(0.);
        for patch in &body.partial_faces{
            b.charge(22,c)?;
            slope=slope.add(factor.mul(e(patch.fraction)).mul(e(1.).sub(e(patch.fraction))));
        }
        if !slope.defined{return Err("E_NUMERIC: valid hydrostatic partial-floor depth slope".into());}
        if slope.high>0.{
            // The midpoint matrix subtracts dt²*slope/4. Keep at least
            // half the positive body inertia even before link stiffness.
            let ratio=e(2.).mul(e(body.mass)).div(e(slope.high));
            let grant=interval::sqrt_range(ratio,b,c)?;
            if !grant.defined||grant.low<=0.{return Err("E_NUMERIC: partial-floor midpoint stable clock".into());}
            time=time.min(grant.low);
        }
    }
    Ok(time)
}
pub(super) fn load(p:&Plan,body:&Body,state:State,water:&[[f64;4]],gravity:f64,b:&mut Budget,c:&AtomicBool)->Result<(f64,f64)>{
    if body.partial_faces.is_empty(){
        let mut depth=0.;
        for &(cell,_) in &body.faces{b.charge(6,c)?;depth+=water[cell][0];}
        return Ok((p.density*gravity*p.area*depth,0.));
    }
    let mut pressure=0.;
    let mut slope=0.;
    let factor=p.area*p.density*gravity;
    for &(cell,_) in &body.faces{
        b.charge(20,c)?;
        let fraction=p.fraction(cell);
        let wet=water[cell][0]-(1.-fraction)*state.offset;
        pressure+=factor*fraction*wet;
        slope+=factor*fraction*(1.-fraction);
    }
    if !pressure.is_finite()||!slope.is_finite()||pressure<0.||slope<0.||factor<=0.{
        return Err("E_NUMERIC: finite physical partial-floor pressure and depth derivative".into());
    }
    Ok((pressure,slope))
}

#[derive(Clone,Copy)]
pub(super) struct Ledger{count:usize,moving:f64,stationary:f64,maximum_volume_residual:f64,switching_count:usize,
    moving_transitions:usize,stationary_transitions:usize,maximum_potential_error:f64,maximum_crossing_width:f64}
impl Ledger{
    pub(super) fn new()->Self{Self{count:0,moving:f64::MAX,stationary:f64::MAX,maximum_volume_residual:0.,
        switching_count:0,moving_transitions:0,stationary_transitions:0,maximum_potential_error:0.,maximum_crossing_width:0.}}
}
pub(super) fn observe(p:&Plan,cell:usize,depth:f64,old:State,new:State,g:f64,dt:f64,record:&mut Ledger,
    b:&mut Budget,c:&AtomicBool)->Result<(Range,Range,Range)>{
    b.charge(136,c)?;
    let e=Range::exact;
    let f=p.fraction(cell);
    let z=p.base[cell];
    let section=|s:State|{
        let moving=z+s.offset;
        let effective=z+f*s.offset;
        let head=e(effective).add(e(depth));
        (head.sub(e(moving)),head.sub(e(z)),moving,effective)
    };
    let(a,b0,p0,z0)=section(old);
    let(d,b1,p1,z1)=section(new);
    // Linear displacement within the split midpoint half-step and one
    // fixed volume/free-surface plane per cell make both local depths
    // affine. Strictly wet endpoints prove no unresolved interior front.
    if [a,b0,d,b1].iter().any(|r|!r.defined||r.low<=0.){
        return Err("E_UNIDENTIFIED: partial-floor subarea reaches a continuous wet/dry boundary".into());
    }
    let area=e(p.area).mul(e(f));
    let load=e(p.density).mul(e(g)).mul(area).mul(e(0.5).mul(a.add(d)));
    let displacement=e(p1).sub(e(p0));
    let volume=area.mul(displacement);
    let mean_volume=e(p.area).mul(e(z1).sub(e(z0)));
    let closure=volume.sub(mean_volume);
    let residual=closure.low.abs().max(closure.high.abs());
    let work=load.mul(displacement);
    let reaction=load.neg().mul(e(dt));
    if [work,reaction,volume,closure].iter().any(|x|!x.defined)||residual>p.volume_limit{
        return Err("E_EVIDENCE: partial moving-floor volume and pressure-work closure".into());
    }
    record.count=record.count.checked_add(1).ok_or("E_LIMIT: partial hydraulic observation population")?;
    record.moving=record.moving.min(a.low.min(d.low));
    record.stationary=record.stationary.min(b0.low.min(b1.low));
    record.maximum_volume_residual=record.maximum_volume_residual.max(residual);
    Ok((volume,work,reaction))
}
pub(super) fn observe_transition(p:&Plan,cell:usize,depth:f64,old:State,new:State,g:f64,dt:f64,record:&mut Ledger,
    b:&mut Budget,c:&AtomicBool)->Result<(Range,Range,Range)>{
    b.charge(560,c)?;
    let e=Range::exact;
    let f=p.fraction(cell);
    let z=p.base[cell];
    let original=z+old.offset;let moved=z+new.offset;
    let h0=wetting::independent_depths(z,original,depth,f)?;
    let h1=wetting::independent_depths(z,moved,depth,f)?;
    let a=wetting::dry_flags(z,original,depth,f,b,c)?;
    let v=wetting::dry_flags(z,moved,depth,f,b,c)?;
    let factor=e(p.area).mul(e(p.density)).mul(e(g));
    let mean=wetting::independent_mean(z,[original,moved],depth,f)?;
    let load=factor.mul(e(f)).mul(mean);
    let reaction=load.neg().mul(e(dt));
    let work=load.mul(e(moved).sub(e(original)));
    let before=wetting::potential(z,original,depth,f,z)?;
    let after=wetting::potential(z,moved,depth,f,z)?;
    let error=after.sub(before).mul(factor).sub(work);
    let potential_error=error.low.abs().max(error.high.abs());
    let va=wetting::volume(z,original,depth,f)?.sub(e(depth)).mul(e(p.area));
    let vz=wetting::volume(z,moved,depth,f)?.sub(e(depth)).mul(e(p.area));
    let volume_residual=va.low.abs().max(va.high.abs()).max(vz.low.abs()).max(vz.high.abs());
    let clipped=|q:Range,front:Range|Range::interval(q.low.min(front.low),q.high.min(front.high));
    let swept=if depth==0.{e(0.)}else{
        let front=e(depth).div(e(1.).sub(e(f)));
        if !front.defined{return Err("E_NUMERIC: independently located vertical wetting threshold".into());}
        e(p.area).mul(e(f)).mul(clipped(e(moved).sub(e(z)),front).sub(clipped(e(original).sub(e(z)),front)))
    };
    if [reaction,work,error,va,vz,swept].iter().any(|r|!r.defined)||volume_residual>p.volume_limit||potential_error>p.work_limit{
        return Err("E_EVIDENCE: partially wet swept pressure fails independent volume or gravitational work closure".into());
    }
    for slot in 0..2{
        if a[slot]==v[slot]{continue;}
        b.charge(42,c)?;
        let threshold=if slot==0{e(depth).div(e(1.).sub(e(f)))}else{e(depth).neg().div(e(f))};
        let fraction=threshold.sub(e(original).sub(e(z))).div(e(moved).sub(e(original)));
        let enclosed=Range::interval(fraction.low.max(0.),fraction.high.min(1.));
        if !fraction.defined||!enclosed.defined{
            return Err("E_UNIDENTIFIED: cannot enclose the continuous partial subarea crossing clock".into());
        }
        record.maximum_crossing_width=record.maximum_crossing_width.max(enclosed.high-enclosed.low);
    }
    record.count=record.count.checked_add(1).ok_or("E_LIMIT: actual partial hydraulic half updates")?;
    record.switching_count=record.switching_count.checked_add(1).ok_or("E_LIMIT: partially wet active-set observation population")?;
    record.moving_transitions=record.moving_transitions.checked_add(usize::from(a[0]!=v[0])).ok_or("E_LIMIT: moving dry/wet sweep events")?;
    record.stationary_transitions=record.stationary_transitions.checked_add(usize::from(a[1]!=v[1])).ok_or("E_LIMIT: stationary dry/wet sweep events")?;
    record.moving=record.moving.min(h0[0].low.min(h1[0].low));
    record.stationary=record.stationary.min(h0[1].low.min(h1[1].low));
    record.maximum_volume_residual=record.maximum_volume_residual.max(volume_residual);
    record.maximum_potential_error=record.maximum_potential_error.max(potential_error);
    Ok((swept,work,reaction))
}

pub(super) fn receipt(p:&Plan,l:Ledger,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.reserve(3072)?;
    let mut patches=Vec::new();
    for body in &p.bodies{
        for wall in &body.partial_faces{
            b.reserve(bytes(wall.triangles.len(),72)?.checked_add(1024).ok_or("E_LIMIT: retained partial-floor footprint proof")?)?;
            b.charge(bytes(wall.triangles.len(),8)?.checked_add(30).ok_or("E_LIMIT: retained partial-floor source coverage")?,c)?;
            let mut proof=json!({"component":body.name,"cell":wall.cell,"areaFraction":wall.fraction,"triangles":wall.triangles});
            if p.wetting.contains_key(&wall.cell){proof["allowsSubareaWettingAndDrying"]=json!(true);}
            patches.push(proof);
        }
    }
    let mut out=json!({"schema":"asterion.native-partial-hydrostatic-bottom-observation/1",
        "observedPatchHalfUpdates":l.count,"minimumMovingSubareaDepthMetres":l.moving,
        "minimumStationarySubareaDepthMetres":l.stationary,"maximumSubcellVolumeResidualCubicMetres":l.maximum_volume_residual,
        "maximumAllowedVolumeResidualCubicMetres":p.volume_limit,"exactPatchAreaBindings":patches,
        "law":"hydrostatic shared cell free surface; stationary remainder at authored datum; lateral flux uses equivalent mean bed"});
    if !p.wetting.is_empty(){
        out["subareaTransitions"]=json!({"observedSwitchingPatchHalfUpdates":l.switching_count,
            "movingBoundaryCrossings":l.moving_transitions,"stationaryBoundaryCrossings":l.stationary_transitions,
            "maximumGravitationalWorkResidualJoules":l.maximum_potential_error,
            "maximumCrossingParameterIntervalWidth":l.maximum_crossing_width,
            "reciprocalSuspensionCoupled":!p.links.is_empty(),
            "clock":"active-set path within fixed-volume midpoint half updates; occupancy changes during lateral transport use separate cell energy observation"});
    }
    Ok(out)
}
pub(super) fn bind(receipt:&Value,config:&Value,steps:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let mut count=0usize;let mut switches=0usize;
    for body in array(&config["movingBottomCoupling"]["bodies"])?{
        if !body["partialFootprint"].is_null(){
            let size=array(&body["partialFootprint"]["patches"])?.len();
            count=count.checked_add(size).ok_or("E_LIMIT: retained partial hydrostatic patch population")?;
            if body["partialFootprint"]["allowSubareaWettingAndDrying"]==true{
                switches=switches.checked_add(size).ok_or("E_LIMIT: retained switching patch population")?;
            }
        }
    }
    if count==0{
        if !receipt.is_null(){return Err("E_BINDING: no admitted partial hydraulic patch".into());}
        return Ok(());
    }
    let limit=real(&config["maximumVolumeResidualCubicMetres"])?;
    let samples=count.checked_mul(steps).and_then(|n|n.checked_mul(2)).ok_or("E_LIMIT: retained partial hydraulic half updates")?;
    let rows=array(&receipt["exactPatchAreaBindings"])?;
    let residual=real(&receipt["maximumSubcellVolumeResidualCubicMetres"])?;
    if receipt["schema"]!="asterion.native-partial-hydrostatic-bottom-observation/1"||rows.len()!=count
        ||size(&receipt["observedPatchHalfUpdates"])?!=samples||residual<0.||residual>limit
        ||real(&receipt["maximumAllowedVolumeResidualCubicMetres"])?!=limit
        ||["minimumMovingSubareaDepthMetres","minimumStationarySubareaDepthMetres"].iter().any(|&field|receipt[field].as_f64().is_none_or(|x|x<0.||switches==0&&x==0.)){
        return Err("E_BINDING: retained partial hydrostatic split population or conservation policy".into());
    }
    let mut matching=rows.iter();
    for body in array(&config["movingBottomCoupling"]["bodies"])?{
        if body["partialFootprint"].is_null(){continue;}
        for r in array(&body["partialFootprint"]["patches"])?{
            b.charge(28,c)?;
            let actual=matching.next().ok_or("E_BINDING: original partial patch coverage")?;
            if actual["component"]!=body["component"]||["cell","areaFraction","triangles"].iter().any(|&n|actual[n]!=r[n])
                ||(actual["allowsSubareaWettingAndDrying"]==true)!=(body["partialFootprint"]["allowSubareaWettingAndDrying"]==true){
                return Err("E_BINDING: retained original actual partial-floor area and face identities".into());
            }
        }
    }
    let transition=&receipt["subareaTransitions"];
    if switches==0{
        if !transition.is_null(){return Err("E_BINDING: original patch grant has no wet/dry switching".into());}
    }else{
        let n=switches.checked_mul(steps).and_then(|n|n.checked_mul(2)).ok_or("E_LIMIT: exact retained subarea switching observations")?;
        let work=real(&transition["maximumGravitationalWorkResidualJoules"])?;
        let width=real(&transition["maximumCrossingParameterIntervalWidth"])?;
        let linked=config["movingBottomCoupling"]["suspensionLinks"].as_array().is_some_and(|links|!links.is_empty());
        if size(&transition["observedSwitchingPatchHalfUpdates"])?!=n||size(&transition["movingBoundaryCrossings"])? >n||
            size(&transition["stationaryBoundaryCrossings"])? >n||transition["reciprocalSuspensionCoupled"]!=linked
            ||!(0. ..=1.).contains(&width)||work<0.||work>real(&config["movingBottomCoupling"]["maximumWorkResidualJoules"])?{
            return Err("E_BINDING: independently retained wet/dry subarea event population and work".into());
        }
    }
    Ok(())
}
pub(super) fn merge(before:&mut Value,after:&Value)->Result<()>{
    for key in ["schema","law","exactPatchAreaBindings","maximumAllowedVolumeResidualCubicMetres"]{
        if before[key]!=after[key]{return Err("E_BINDING: shared partial moving floor proof".into());}
    }
    before["observedPatchHalfUpdates"]=json!(size(&before["observedPatchHalfUpdates"])?.checked_add(size(&after["observedPatchHalfUpdates"])?)
        .ok_or("E_LIMIT: staged partial moving floor observation population")?);
    for key in ["minimumMovingSubareaDepthMetres","minimumStationarySubareaDepthMetres"]{
        before[key]=json!(real(&before[key])?.min(real(&after[key])?));
    }
    before["maximumSubcellVolumeResidualCubicMetres"]=json!(real(&before["maximumSubcellVolumeResidualCubicMetres"])?
        .max(real(&after["maximumSubcellVolumeResidualCubicMetres"])?));
    let earlier=&mut before["subareaTransitions"];
    let later=&after["subareaTransitions"];
    if !earlier.is_null()||!later.is_null(){
        if earlier["clock"]!=later["clock"]||earlier["reciprocalSuspensionCoupled"]!=later["reciprocalSuspensionCoupled"]{
            return Err("E_BINDING: shared partially wet observation clock and joint body authority".into());
        }
        for key in ["observedSwitchingPatchHalfUpdates","movingBoundaryCrossings","stationaryBoundaryCrossings"]{
            earlier[key]=json!(size(&earlier[key])?.checked_add(size(&later[key])?).ok_or("E_LIMIT: staged subarea crossings")?);
        }
        earlier["maximumGravitationalWorkResidualJoules"]=json!(real(&earlier["maximumGravitationalWorkResidualJoules"])?
            .max(real(&later["maximumGravitationalWorkResidualJoules"])?));
        earlier["maximumCrossingParameterIntervalWidth"]=json!(real(&earlier["maximumCrossingParameterIntervalWidth"])?
            .max(real(&later["maximumCrossingParameterIntervalWidth"])?));
    }
    Ok(())
}
