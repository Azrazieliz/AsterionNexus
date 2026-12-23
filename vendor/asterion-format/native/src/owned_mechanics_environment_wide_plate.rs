//! One measured finite-inertia rigid panel over several original pressure
//! faces, not independent pistons joined only at playback. Each patch changes
//! its own reservoirs and contributes signed virtual work to the same body.
use super::*;

#[derive(Clone,Copy)]
pub(super) struct Patch{pub(super) cell:usize,pub(super) peer:Option<usize>,pub(super) area:f64}

pub(super) fn additional_patches(entry:&Value,auth:&Value,domain:&PanelDomain,first:Patch,axis:usize,upper:bool,
    occupied:&mut BTreeSet<(usize,usize,bool)>,blocked:&mut BTreeSet<(usize,usize)>,b:&mut Budget,c:&AtomicBool)->Result<Vec<Patch>>{
    let rows=array(&entry["additionalCells"])?;
    let maximum=size(&auth["maximumRigidDiaphragmFaces"])?;
    if rows.is_empty()||rows.len()>=maximum||rows.len()>=domain.n{
        return Err("E_LIMIT: actual signed pressure diaphragm face population".into());
    }
    b.reserve(bytes(rows.len()+1,48)?)?;
    let mut patches=Vec::new();patches.try_reserve_exact(rows.len()+1)?;
    patches.push(first);
    let initial=coords(domain.dim,first.cell);
    for value in rows{
        b.charge(116,c)?;b.reserve(96)?;
        let cell=size(value)?;
        if cell>=domain.n||coords(domain.dim,cell)[axis]!=initial[axis]{
            return Err("E_BINDING: original multi-cell plate faces must share one grid plane".into());
        }
        let peer=if first.peer.is_some(){
            let peer=interior_peer(domain.dim,domain.n,cell,axis)?;
            if !blocked.insert((cell,axis)){return Err("E_BINDING: competing pressure plate, rigid wall or duplicate original patch".into());}
            Some(peer)
        }else{
            if (if upper{initial[axis]+1!=domain.dim[axis]}else{initial[axis]!=0})||
                !occupied.insert((cell,axis,upper)){
                return Err("E_BINDING: competing absorber or duplicate original pressure plate exterior patch".into());
            }
            None
        };
        patches.push(Patch{cell,peer,area:domain.area[axis]});
    }
    b.charge(bytes(patches.len(),24)?.checked_mul(1+u64::from(usize::BITS-patches.len().leading_zeros()))
        .ok_or("E_LIMIT: exact original aperture ordering")?,c)?;
    patches.sort_unstable_by_key(|p|p.cell);
    Ok(patches)
}

pub(super) fn geometry(component:&str,patches:&[Patch],axis:usize,upper:bool,domain:&PanelDomain,bindings:&[Value],
    rest:&[f64],original:&Value,error:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<usize>>{
    let mut minimum=coords(domain.dim,patches[0].cell);let mut maximum=minimum;
    for p in patches{
        b.charge(80,c)?;
        let xyz=coords(domain.dim,p.cell);
        for k in 0..3{minimum[k]=minimum[k].min(xyz[k]);maximum[k]=maximum[k].max(xyz[k]);}
    }
    let tangent=[(axis+1)%3,(axis+2)%3];
    let required=(maximum[tangent[0]]-minimum[tangent[0]]+1)
        .checked_mul(maximum[tangent[1]]-minimum[tangent[1]]+1).ok_or("E_LIMIT: exact planar pressure plate domains")?;
    if required!=patches.len()||minimum[axis]!=maximum[axis]{
        return Err("E_BINDING: exact contiguous rectangular original pressure plate requires every enclosed cell face".into());
    }
    let low=std::array::from_fn::<_,3,_>(|k|domain.origin[k]+minimum[k]as f64*domain.spacing[k]);
    let high=std::array::from_fn::<_,3,_>(|k|domain.origin[k]+(maximum[k]+1)as f64*domain.spacing[k]);
    if low.iter().zip(high).any(|(a,z)|!a.is_finite()||!z.is_finite()||*a>=z){
        return Err("E_EVIDENCE: actual noncollapsed original multi-cell aperture".into());
    }
    let whole=e(high[tangent[0]]).sub(e(low[tangent[0]])).mul(e(high[tangent[1]]).sub(e(low[tangent[1]])));
    let area=e(domain.area[axis]).mul(e(f64::from(u32::try_from(required)?)));
    if !inside(whole.sub(area).div(area),error){return Err("E_EVIDENCE: actual original plate area disagrees with sum of enrolled cell patches".into());}
    original_panel::rectangular(component,axis,if upper{high[axis]}else{low[axis]},low,high,bindings,rest,original,b,c)
}

pub(super) fn respond(plan:&Plan<'_>,s:&mut State,index:usize,dt:f64,ledger:&mut Ledger,transport:&mut Transport,
    b:&mut Budget,c:&AtomicBool)->Result<()>{
    let p=&plan.panels[index];
    let [x0,v0]=s.panels[index];
    let mut load=0.;let mut stiffness=p.spring;
    for patch in p.patches(){
        b.charge(105,c)?;
        let cell=plan.cells[patch.cell];let peer=patch.peer.map(|j|(plan.cells[j],s.press[j]));
        load+=patch.area*(s.press[patch.cell]-peer.map_or(0.,|(_,v)|v));
        stiffness+=(cell.bulk+peer.map_or(0.,|(z,_)|z.bulk))*patch.area*patch.area/plan.volume;
    }
    let mid=(p.mass*v0+0.5*dt*(load-p.spring*x0))/(p.mass+0.5*dt*p.loss+0.25*dt*dt*stiffness);
    let next=[x0+dt*mid,2.*mid-v0];
    let mid_v=e(v0).add(e(next[1])).mul(e(0.5));
    let mid_x=e(x0).add(e(next[0])).mul(e(0.5));
    let x_delta=e(next[0]).sub(e(x0));
    let displacement=e(dt).mul(mid_v);
    let travel=e(x0).add(Range::interval(0.,dt).mul(Range::interval(v0.min(next[1]),v0.max(next[1]))));
    if !stiffness.is_finite()||!inside(x_delta.sub(displacement).div(e(p.travel)),plan.limits.law_error)||
        !inside(travel,p.travel)||!inside(e(next[1]).div(e(plan.panel_celerity(p))),plan.limits.mach){
        return Err("E_EVIDENCE: actual multi-cell pressure-diaphragm model or rigid displacement is outside scope".into());
    }

    let mut force=e(0.);let mut stored=e(0.);
    for patch in p.patches(){
        let a=e(patch.area);
        let fluid=e(dt).mul(a).mul(mid_v);
        let actual_swept=x_delta.mul(a);
        // Each participating cell occurs exactly once, so no updated
        // pressure affects the second side of another patch in this body.
        for (lane,sign) in [(Some(patch.cell),1.),(patch.peer,-1.)]{
            let Some(i)=lane else{continue;};
            b.charge(500,c)?;
            let cell=plan.cells[i];let old=s.press[i];
            let after=old-sign*dt*cell.bulk*patch.area*mid/plan.volume;
            let cm=e(after).add(e(old)).mul(e(0.5));
            let d=e(after).sub(e(old)).div(e(cell.bulk));
            let work=plan.potential(after,cell).sub(plan.potential(old,cell));
            let expected=cm.mul(fluid).mul(e(sign));
            if !inside(d.add(fluid.mul(e(sign)).div(e(plan.volume))),plan.limits.law_error)||
                !inside(e(after).div(e(cell.bulk)),plan.limits.fraction)||
                !inside(work.add(expected),plan.limits.residual){
                return Err("E_EVIDENCE: actual local plate pressure, signed exchanged energy or swept volume disagrees".into());
            }
            transport.observe(plan,i,e(0.),e(0.),d.mul(e(plan.volume)).add(actual_swept.mul(e(sign))),b,c)?;
            force=force.add(cm.mul(a).mul(e(sign)));
            stored=stored.add(work);
            s.press[i]=after;
        }
    }
    let j=e(dt).mul(force.sub(e(p.spring).mul(mid_x)).sub(e(p.loss).mul(mid_v)));
    let impulse=e(p.mass).mul(e(next[1]).sub(e(v0)));
    let body=plan.panel_energy(next,p).sub(plan.panel_energy([x0,v0],p));
    let loss=e(dt).mul(e(p.loss)).mul(mid_v.square());
    if !inside(impulse.sub(j).div(e(p.mass).mul(e(plan.panel_celerity(p)))),plan.limits.law_error)||
        !inside(body.add(loss).sub(force.mul(displacement)),plan.limits.residual){
        return Err("E_EVIDENCE: actual shared rigid plate impulse or independent material work disagrees".into());
    }
    ledger.observed(stored.add(body),e(0.),loss,&plan.limits)?;
    s.panels[index]=next;
    Ok(())
}
