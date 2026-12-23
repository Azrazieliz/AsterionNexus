//! A single original closed hull straddling several Eulerian columns.
//! Retain independently solved water-only volumes during each body hold.
//! The cap pressure supplies the generalized force; the independently
//! clipped original exterior is a separate numerical witness, not reused
//! as the solver. No claim of closed whole-domain horizontal momentum:
//! transmitted hydrostatic potential is distinct from measured drag recoil.
use super::*;

fn wet_states(h:&Hull<'_>,state:State,water:&[[f64;4]],bed:&[f64],p:Policy,b:&mut Budget,c:&AtomicBool)->Result<Vec<Wet>>{
    b.reserve(bytes(h.cells.len(),std::mem::size_of::<Wet>())?)?;
    let mut wet=Vec::new();wet.try_reserve_exact(h.cells.len())?;
    for i in 0..h.cells.len(){
        b.charge(96,c)?;
        wet.push(wet_at(h,state,i,h.water_column(i,water,bed)?,p,b,c)?);
    }
    let (_,original,_)=h.geometry.cross_column_authority();
    let volume=wet.iter().fold(e(0.),|r,w|r.add(w.volume));
    let uncertainty=e(h.area).mul(e(p.error)).mul(e(wet.len() as f64)).mul(e(2.));
    if !volume.defined||!uncertainty.defined||volume.low<0.||volume.high>original.high+uncertainty.high{
        return Err("E_EVIDENCE: clipped wet column partition overcounts actual complete original rigid hull".into());
    }
    Ok(wet)
}
pub(super) fn occupied(h:&Hull<'_>,state:State,water:&[[f64;4]],bed:&[f64],p:Policy,b:&mut Budget,c:&AtomicBool)->Result<Vec<Range>>{
    b.reserve(bytes(h.cells.len(),std::mem::size_of::<Range>())?)?;
    b.with_live_scope(|b|Ok(wet_states(h,state,water,bed,p,b,c)?.into_iter().map(|w|w.volume).collect()))
}
pub(super) fn render(h:&Hull<'_>,state:State,water:&[[f64;4]],bed:&[f64],p:Policy,witness:bool,b:&mut Budget,c:&AtomicBool)->Result<(Vec<f64>,Value)>{
    let (result,wire)=b.with_live_scope(|b|{
        let wet=wet_states(h,state,water,bed,p,b,c)?;
        b.reserve(bytes(h.cells.len(),8)?)?;
        let mut floors=Vec::new();floors.try_reserve_exact(h.cells.len())?;
        let mut rows=Vec::new();
        if witness{b.reserve(bytes(h.cells.len(),8192)?)?;rows.try_reserve_exact(h.cells.len())?;}
        let (_,_,geometry_error)=h.geometry.cross_column_authority();
        for (i,w) in wet.into_iter().enumerate(){
            b.charge(228,c)?;
            let q=h.water_column(i,water,bed)?;
            let gain=w.volume.div(e(q.area));
            let floor=occupancy::represented_column_floor(q.original_floor,Range::interval(gain.low.max(0.),gain.high),geometry_error)?;
            if !inside(e(floor).add(e(q.water_depth)).sub(w.head),geometry_error+p.error){
                return Err("E_EVIDENCE: exact clipped floating hull projection does not retain original water-only head".into());
            }
            floors.push(floor);
            if witness{
                rows.push(json!({"schema":"asterion.native-floating-hull-wet-state/1","originalCell":h.cells[i],
                    "verticalDisplacementMetres":state.height(),"actualWaterOnlyDepthMetres":q.water_depth,
                    "physicalFreeSurfaceHeadMetres":row(w.head),"wetOriginalVolumeCubicMetres":row(w.volume),
                    "excludedVerticalFirstMomentRelativeToFloor":row(w.moment),"waterOnlyCapacityResidualCubicMetres":row(w.residual)}));
            }
        }
        let wire=if witness{json!({"schema":"asterion.native-floating-hull-wet-column-partition/1",
            "verticalDisplacementMetres":state.height(),"actualOriginalColumns":rows})}else{Value::Null};
        Ok((h.bed_for(&floors,bed,b,c)?,wire))
    })?;
    b.reserve(bytes(result.len(),8)?)?;
    if witness{b.reserve(bytes(h.cells.len(),8192)?)?;}
    Ok((result,wire))
}
fn pressure_force(h:&Hull<'_>,middle:State,wet:&[Wet],rg:Range,b:&mut Budget,c:&AtomicBool)->Result<[Range;3]>{
    let (source,_,_)=h.geometry.cross_column_authority();
    let mut force=[e(0.);3];
    for face in &h.faces{
        b.charge(112,c)?;
        let k=face.lane;let j=1-k;
        let left=wet[face.a].head;let right=wet[face.z].head;
        if left.low==right.high&&left.high==right.low{continue;}
        let strip=(h.axes[j],face.strip,middle.position[j]);
        let section=|head,b:&mut Budget|occupancy::wet_section_pressure(source,h.axes[k],face.level,middle.position[k],strip,
            h.vertical,head,middle.height(),b,c);
        force[k]=force[k].add(section(left,b)?.sub(section(right,b)?));
    }
    force[2]=wet.iter().fold(e(0.),|r,w|r.add(w.volume));
    Ok(force.map(|f|f.mul(rg)))
}
fn work_parts(h:&Hull<'_>,old:State,new:State,water:&[[f64;4]],bed:&[f64],p:Policy,rg:Range,b:&mut Budget,c:&AtomicBool)
    ->Result<([Range;3],[Wet;2])>{
    // Average both orders of integrating the native pressure potential
    // around the endpoint rectangle. Its planar and heave contributions
    // telescope exactly to the actual total water potential difference.
    let a=wet_states(h,old,water,bed,p,b,c)?;
    let x=wet_states(h,State{vertical:old.vertical,..new},water,bed,p,b,c)?;
    let y=wet_states(h,State{vertical:new.vertical,..old},water,bed,p,b,c)?;
    let z=wet_states(h,new,water,bed,p,b,c)?;
    let mut parts=[e(0.);3];
    for (i,(((a,x),y),z)) in a.iter().zip(&x).zip(&y).zip(&z).enumerate(){
        b.charge(248,c)?;
        let mean=|p:Range,q:Range|p.add(q).mul(e(0.5));
        let floor=e(h.water_column(i,water,bed)?.original_floor);
        let change=|a:&Wet,z:&Wet|e(h.area).mul(e(0.5)).mul(z.head.sub(a.head))
            .mul(z.head.sub(floor).add(a.head.sub(floor))).sub(z.moment.sub(a.moment));
        if old.position!=new.position{
            parts[0]=parts[0].add(mean(change(a,x),change(y,z)));
            parts[2]=parts[2].add(mean(absolute(x.volume.sub(a.volume)),absolute(z.volume.sub(y.volume))));
        }
        if old.height()!=new.height(){parts[1]=parts[1].add(mean(change(a,y),change(x,z)));}
    }
    // Crossing-volume measure: each wet fraction leaving one enrolled
    // Eulerian column and entering another is not counted twice.
    let moved=parts[2].mul(e(0.5));
    let moved=if moved.defined{Range::interval(moved.low.max(0.),moved.high)}else{moved};
    Ok(([parts[0].mul(rg),parts[1].mul(rg),moved],[summary(&a),summary(&z)]))
}
fn absolute(r:Range)->Range{
    if !r.defined{return r;}
    Range::interval(if r.low>=0.{r.low}else if r.high<=0.{-r.high}else{0.},magnitude(r))
}
fn summary(wet:&[Wet])->Wet{
    // One whole-body dry/partial/full census at each observed instant;
    // head and capacity residual fields preserve the worst *local* bound.
    let mut result=wet[0];result.volume=e(0.);
    for w in wet{
        result.volume=result.volume.add(w.volume);
        if e(w.head.high).sub(e(w.head.low)).high>e(result.head.high).sub(e(result.head.low)).high{result.head=w.head;}
        if magnitude(w.residual)>magnitude(result.residual){result.residual=w.residual;}
    }
    result
}
pub(super) fn pressure(h:&Hull<'_>,before:State,water:&[[f64;4]],bed:&[f64],gravity:f64,dt:f64,reconstruct:bool,
    ledger:&mut super::super::Ledger,authority:buoyancy::Policy,p:Policy,b:&mut Budget,c:&AtomicBool)->Result<(State,Option<Vec<f64>>)>{
    let s=h.spec;let rg=e(s.density).mul(e(gravity));let weight=e(-s.mass).mul(e(gravity)).mul(e(dt));
    let initial=before.vertical.ok_or("E_BINDING: actual finite-mass multi-column floating phase")?;
    let v0=[before.velocity[0],before.velocity[1],initial.speed];
    let x0=[before.position[0],before.position[1],initial.displacement];
    let mut velocity=[v0[0],v0[1],v0[2]-gravity*dt];
    let phase=|speed:[f64;3],fraction:f64|->Result<State>{
        let interval=e(dt).mul(e(fraction));
        let sample=std::array::from_fn::<_,3,_>(|k|e(x0[k]).add(interval.mul(e(v0[k]).add(
            e(speed[k]).sub(e(v0[k])).mul(e(0.5*fraction))))));
        let x=sample.map(representative);
        if sample.iter().zip(x).any(|(r,q)|!inside(e(q).sub(*r),s.position_error)){
            return Err("E_EVIDENCE: independently observed native multi-column pressure drift exceeds signed tolerance".into());
        }
        let state=State{position:[x[0],x[1]],velocity:std::array::from_fn(|k|v0[k]+fraction*(speed[k]-v0[k])),
            vertical:Some(buoyancy::Phase{displacement:x[2],speed:v0[2]+fraction*(speed[2]-v0[2])}),yaw:None,rigid:None};
        // At endpoint retain the solved velocity bits, not a numerically
        // different re-evaluation of v0+(v1-v0).
        let state=if fraction==1.{State{velocity:[speed[0],speed[1]],vertical:Some(buoyancy::Phase{displacement:x[2],speed:speed[2]}),..state}}else{state};
        h.check(state)?;
        Ok(state)
    };
    let next=b.with_live_scope(|b|{
        let reserve=bytes(h.cells.len(),std::mem::size_of::<Wet>())?;
        for _ in 0..s.pressure.iterations{
            b.charge(256,c)?;
            let middle=phase(velocity,0.5)?;
            let wet=wet_states(h,middle,water,bed,p,b,c)?;
            let mut expected=pressure_force(h,middle,&wet,rg,b,c)?.map(|f|f.mul(e(dt)));
            if expected[2].defined{expected[2]=Range::interval(expected[2].low.max(0.),expected[2].high);}
            let impulse=std::array::from_fn::<_,3,_>(|k|e(s.mass).mul(e(velocity[k]).sub(e(v0[k]))));
            let loads=[expected[0],expected[1],expected[2].add(weight)];
            let residual=std::array::from_fn::<_,3,_>(|k|impulse[k].sub(loads[k]));
            if residual.iter().all(|r|inside(*r,s.pressure.impulse_error)){
                let next=phase(velocity,1.)?;
                let x1=[next.position[0],next.position[1],next.height()];
                let sweep=std::array::from_fn::<_,3,_>(|k|{
                    let bound=e(x0[k]).add(Range::interval(0.,dt).mul(Range::interval(v0[k].min(velocity[k]),v0[k].max(velocity[k]))));
                    if bound.defined{Range::interval(bound.low.min(x1[k]),bound.high.max(x1[k]))}else{bound}
                });
                h.clearance([sweep[0],sweep[1]],sweep[2],water,bed,b,c)?;
                let mut exterior=Wrench::zero();
                for (i,w) in wet.iter().enumerate(){
                    exterior=exterior.add(exterior_at(h,middle,i,h.water_column(i,water,bed)?,*w,gravity,b,c)?);
                }
                let exterior=exterior.mul(e(dt));
                let error=std::array::from_fn::<_,3,_>(|k|if k==h.vertical{exterior.force[k].sub(expected[2])}
                    else{exterior.force[k].sub(expected[usize::from(k==h.axes[1])])});
                if !exterior.defined()||error.iter().any(|r|!inside(*r,s.pressure.impulse_error)){
                    return Err("E_EVIDENCE: original independently clipped wet exterior disproves observed multi-column cap force or wet-volume buoyancy".into());
                }
                for k in 0..3{
                    let axis=if k==2{h.vertical}else{h.axes[k]};
                    let load=if k==2{weight}else{e(0.)};
                    if !inside(impulse[k].sub(exterior.force[axis].add(load)),s.pressure.impulse_error){
                        return Err("E_EVIDENCE: actual solved floating rigid velocity disagrees with independently clipped exterior and weight".into());
                    }
                }
                let mid=summary(&wet);
                b.release(reserve);
                drop(wet);
                let ([horizontal,vertical,moved],[start,end])=work_parts(h,before,next,water,bed,p,rg,b,c)?;
                let kinetic=std::array::from_fn::<_,3,_>(|k|e(0.5).mul(impulse[k]).mul(e(v0[k]).add(e(velocity[k]))));
                let body=e(s.mass).mul(e(gravity)).mul(e(next.height()).sub(e(before.height())));
                ledger.float.observe(exterior.force[h.vertical],weight,kinetic[2],body,vertical,[start,mid,end],residual[2],authority.work_limit,h)?;
                ledger.observe([impulse[0],impulse[1]],exterior,expected[2],[horizontal,kinetic[0].add(kinetic[1]),moved],
                    [residual[0],residual[1]],error,s.work)?;
                return Ok(next);
            }
            b.release(reserve);
            drop(wet);
            let candidate=std::array::from_fn::<_,3,_>(|k|v0[k]+representative(loads[k])/s.mass);
            if candidate==velocity||candidate.iter().any(|v|!v.is_finite()){break;}
            velocity=candidate;
        }
        Err("E_EVIDENCE: multi-column floating pressure did not converge within signed budget".into())
    })?;
    Ok((next,if reconstruct{Some(render(h,next,water,bed,p,false,b,c)?.0)}else{None}))
}
