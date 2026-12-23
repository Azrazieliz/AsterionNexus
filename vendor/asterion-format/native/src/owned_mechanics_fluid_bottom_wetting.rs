//! Shared free surface over two independently measured/authorized subareas.
//! The moving plate's real geometry remains flat. The front is an active-set
//! change between these two subareas, not a propagated arbitrary contour.
use super::*;

pub(super) fn surface(z:f64,moving:f64,h:f64,f:f64)->Result<f64>{
    if !z.is_finite()||!moving.is_finite()||!h.is_finite()||h<0.||!f.is_finite()||f<=0.||f>=1.{
        return Err("E_TYPE: finite partially wet liquid cross section".into());
    }
    let q=moving-z;
    let s=1.-f;
    let head=if q>=0.&&h<=s*q {z+h/s}
        else if q<=0.&&h<=-f*q{moving+h/f}
        else{z+f*q+h};
    if !head.is_finite(){return Err("E_NUMERIC: finite partially wet free surface".into());}
    Ok(head)
}
pub(super) fn bed(z:f64,q:f64,h:f64,f:f64)->Result<f64>{
    let out=surface(z,z+q,h,f)?-h;
    if !out.is_finite(){return Err("E_NUMERIC: finite mass-equivalent bed at a partial active set".into());}
    Ok(out)
}
/// Compute the mass-equivalent bed directly, without first adding a
/// potentially much larger water depth to the small terrain displacement
/// and subtracting it again. The older partial-only recipe retains its
/// historical represented surface/bed arithmetic for exact replay.
pub(super) fn mixed_bed(z:f64,offset:f64,h:f64,f:f64)->Result<f64>{
    let moving=z+offset;
    if [z,moving,h,f].into_iter().any(|v|!v.is_finite())||h<0.||!(0.<f&&f<1.){
        return Err("E_TYPE: finite mixed partially wet liquid cross section".into());
    }
    let q=moving-z;
    let s=1.-f;
    if !q.is_finite(){return Err("E_NUMERIC: valid original mixed floor displacement".into());}
    let out=if q>=0.&&h<=s*q{
        f.mul_add(h/s,z)
    }else if q<=0.&&h<=-f*q{
        s.mul_add(h/f,moving)
    }else{
        f.mul_add(q,z)
    };
    if !out.is_finite(){return Err("E_NUMERIC: finite stable mixed hydrostatic equivalent floor".into());}
    Ok(out)
}
pub(super) fn mean_numeric(h:f64,f:f64,x:f64,y:f64)->Result<f64>{
    if h==0.{return Ok(0.);}
    let cap=h/f;
    let a=h-(1.-f)*x;
    let d=h-(1.-f)*y;
    if !a.is_finite()||!d.is_finite()||!cap.is_finite(){return Err("E_NUMERIC: actual partially wetted force sweep".into());}
    let mut keys=[0.;4];let mut len=1;
    if a!=d{
        for v in [0.,cap]{
            let u=(v-a)/(d-a);
            if u>0.&&u<1.{keys[len]=u;len+=1;}
        }
    }
    keys[len]=1.;len+=1;
    keys[..len].sort_by(f64::total_cmp);
    let mut mean=0.;
    let value=|u:f64|(a+(d-a)*u).clamp(0.,cap);
    for pair in keys[..len].windows(2){mean+=(pair[1]-pair[0])*(0.5*value(pair[0])+0.5*value(pair[1]));}
    if !mean.is_finite(){return Err("E_NUMERIC: finite integrated partially wetted panel depth".into());}
    Ok(mean)
}
fn clip(x:Range,lo:f64,hi:f64)->Range{
    if !x.defined||lo>hi{return Range::interval(f64::NEG_INFINITY,f64::INFINITY);}
    Range::interval(x.low.clamp(lo,hi),x.high.clamp(lo,hi))
}
fn nonnegative(r:Range)->Range{
    if !r.defined{return r;}
    Range::interval(r.low.max(0.),r.high.max(0.))
}
fn min(a:Range,z:Range)->Range{
    if !a.defined||!z.defined{return Range::interval(f64::NEG_INFINITY,f64::INFINITY);}
    Range::interval(a.low.min(z.low),a.high.min(z.high))
}
fn max(a:Range,z:Range)->Range{
    if !a.defined||!z.defined{return Range::interval(f64::NEG_INFINITY,f64::INFINITY);}
    Range::interval(a.low.max(z.low),a.high.max(z.high))
}
fn average_clipped(a:f64,z:f64,cap:f64)->Range{
    let e=Range::exact;
    let(lo,hi)=(a.min(z),a.max(z));
    if lo==hi{return e(lo.clamp(0.,cap));}
    // Exact integration in depth-space, instead of the solver's time
    // breakpoints. The flat tail and trapezoid never subtract squares.
    let lower=lo.clamp(0.,cap);
    let upper=hi.clamp(0.,cap);
    let ramp=e(upper).sub(e(lower)).mul(e(0.5).mul(e(lower).add(e(upper))));
    let flat=nonnegative(e(hi).sub(e(lo.max(cap)))).mul(e(cap));
    let regular=ramp.add(flat).div(e(hi).sub(e(lo)));
    // A very narrow representable range can underflow in denominator
    // enclosure. Monotonic endpoints still conservatively bound its mean.
    if regular.defined{clip(regular,lo.clamp(0.,cap),hi.clamp(0.,cap))}
    else{Range::interval(lo.clamp(0.,cap),hi.clamp(0.,cap))}
}
pub(super) fn independent_mean(z:f64,moving:[f64;2],h:f64,f:f64)->Result<Range>{
    let e=Range::exact;
    let s=e(1.).sub(e(f));
    let cap=e(h).div(e(f));
    let samples=moving.map(|p|e(h).sub(s.mul(e(p).sub(e(z)))));
    if !cap.defined||samples.iter().any(|v|!v.defined){return Err("E_NUMERIC: directed partially wet force sweep".into());}
    let lo=average_clipped(samples[0].low,samples[1].low,cap.low.max(0.));
    let hi=average_clipped(samples[0].high,samples[1].high,cap.high);
    let range=Range::interval(lo.low,hi.high);
    if !range.defined{return Err("E_NUMERIC: directed collected partially wetted pressure".into());}
    Ok(range)
}
pub(super) fn independent_depths(z:f64,moving:f64,h:f64,f:f64)->Result<[Range;2]>{
    let e=Range::exact;
    if !z.is_finite()||!moving.is_finite()||!h.is_finite()||h<0.||f<=0.||f>=1.{
        return Err("E_TYPE: actual independent partially wetted slice".into());
    }
    let s=e(1.).sub(e(f));let q=e(moving).sub(e(z));
    let d=min(max(e(h).sub(s.mul(q)),e(0.)),e(h).div(e(f)));
    let remainder=min(max(e(h).add(e(f).mul(q)),e(0.)),e(h).div(s));
    if !d.defined||!remainder.defined{return Err("E_NUMERIC: independently resolved partially wet depths".into());}
    Ok([nonnegative(d),nonnegative(remainder)])
}
pub(in crate::owned_mechanics::fluid) fn potential(z:f64,moving:f64,h:f64,f:f64,datum:f64)->Result<Range>{
    let e=Range::exact;
    let [panel,remainder]=independent_depths(z,moving,h,f)?;
    let height=|d:Range,bed:f64|d.mul(e(bed).sub(e(datum)).add(e(0.5).mul(d)));
    let u=e(f).mul(height(panel,moving)).add(e(1.).sub(e(f)).mul(height(remainder,z)));
    if !u.defined{return Err("E_NUMERIC: directed physical volume-weighted gravitational potential".into());}
    Ok(u)
}
pub(super) fn volume(z:f64,moving:f64,h:f64,f:f64)->Result<Range>{
    let e=Range::exact;
    let [panel,static_floor]=independent_depths(z,moving,h,f)?;
    let v=e(f).mul(panel).add(e(1.).sub(e(f)).mul(static_floor));
    if !v.defined{return Err("E_NUMERIC: independently observed two-subarea volume".into());}
    Ok(v)
}
pub(super) fn dry_flags(z:f64,moving:f64,h:f64,f:f64,b:&mut Budget,c:&AtomicBool)->Result<[bool;2]>{
    if h==0.{return Ok([true,true]);}
    let e=Range::exact;
    let d=e(moving).sub(e(z));
    let s=e(1.).sub(e(f));
    let probes=[s.mul(d).sub(e(h)),e(f).mul(d.neg()).sub(e(h))];
    if probes.iter().all(|p|p.defined&&(p.low>=0.||p.high<0.)){return Ok(probes.map(|p|p.low>=0.));}
    // Exact binary64 dyadics only at threshold ambiguity. No display
    // rounding turns equality into a wet or dry claim.
    use crate::owned_mechanics::affine_impact::dyadic_scaled as d64;
    b.charge(96_000,c)?;
    let one=d64(1.);
    let part=d64(f);
    let offset=d64(moving)-d64(z);
    let depth=d64(h)<<1074usize;
    Ok([(&one-&part)*&offset>=depth,-part*offset>=depth])
}
pub(super) fn average_load(p:&Plan,body:&Body,state:State,next:f64,water:&[[f64;4]],g:f64,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    if body.partial_faces.is_empty(){return Ok(partial::load(p,body,state,water,g,b,c)?.0);}
    let scale=p.density*g*p.area;
    let mut total=0.;
    for &(cell,_) in &body.faces{
        b.charge(90,c)?;
        let f=p.fraction(cell);
        let z=p.base[cell];
        let depth=water[cell][0];
        let mean=if f==1.{depth}
            else if p.wetting.contains_key(&cell){mean_numeric(depth,f,(z+state.offset)-z,(z+next)-z)?}
            else{depth-(1.-f)*(0.5*state.offset+0.5*next)};
        if !mean.is_finite()||mean<0.{return Err("E_NUMERIC: valid hydrostatic moving subarea pressure".into());}
        total+=scale*f*mean;
    }
    if !total.is_finite(){return Err("E_NUMERIC: finite wet/dry swept hydrostatic load".into());}
    Ok(total)
}
pub(super) fn trial(p:&Plan,states:&[State],water:&[[f64;4]],g:f64,dt:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<State>>{
    b.reserve(bytes(states.len(),std::mem::size_of::<State>())?)?;
    let mut out=Vec::with_capacity(states.len());
    for (i,(body,state)) in p.bodies.iter().zip(states).enumerate(){
        if body.partial_faces.is_empty(){
            let (pressure,_)=partial::load(p,body,*state,water,g,b,c)?;
            let v=state.velocity+dt*(body.force-pressure)/body.mass;
            out.push(State{offset:state.offset+0.5*dt*(state.velocity+v),velocity:v});
            continue;
        }
        if !body.partial_faces.iter().any(|r|p.wetting.get(&r.cell)==Some(&i)){
            let (pressure,slope)=partial::load(p,body,*state,water,g,b,c)?;
            let half=0.5*dt;
            let inertia=body.mass-half*half*slope;
            if !inertia.is_finite()||inertia<=0.5*body.mass{return Err("E_NUMERIC: applicable strictly wet midpoint inertia".into());}
            let w=(body.mass*state.velocity+half*(body.force-pressure))/inertia;
            out.push(State{offset:state.offset+dt*w,velocity:2.*w-state.velocity});
            continue;
        }
        let scale=p.density*g*p.area;
        let mut maximum=0.;
        let mut slope=0.;
        for &(cell,_) in &body.faces{
            b.charge(18,c)?;
            let fraction=p.fraction(cell);
            maximum+=scale*water[cell][0];
            slope+=scale*fraction*(1.-fraction);
        }
        let half=0.5*dt;
        if !maximum.is_finite()||!slope.is_finite()||dt*dt*slope>2.*body.mass{
            return Err("E_NUMERIC: actual partially wet active-set monotone momentum grant".into());
        }
        let residual=|w:f64,b:&mut Budget|->Result<f64>{
            let next=state.offset+dt*w;
            let integral=average_load(p,body,*state,next,water,g,b,c)?;
            let r=body.mass*(w-state.velocity)-half*(body.force-integral);
            if !r.is_finite(){return Err("E_NUMERIC: finite partially wet momentum residual".into());}
            Ok(r)
        };
        // Any physical partial force is downward and bounded by the
        // weight of the entire mobile volume in its owned cells.
        let mut lo=state.velocity+half*(body.force-maximum)/body.mass;
        let mut hi=state.velocity+half*body.force/body.mass;
        if !lo.is_finite()||!hi.is_finite()||lo>hi{return Err("E_NUMERIC: valid partially wet root bracket".into());}
        let mut candidate=lo;
        let mut best=residual(lo,b)?.abs();
        let top=residual(hi,b)?.abs();
        if top<best{candidate=hi;best=top;}
        for _ in 0..80{
            b.charge(16,c)?;
            let mid=0.5*lo+0.5*hi;
            if mid==lo||mid==hi{break;}
            let r=residual(mid,b)?;
            if r.abs()<best{candidate=mid;best=r.abs();}
            if r>0.{hi=mid;}else if r<0.{lo=mid;}else{break;}
        }
        if best>0.125*p.impulse_limit{return Err("E_EVIDENCE: actual partially wet force interval cannot resolve body momentum".into());}
        let next=State{offset:state.offset+dt*candidate,velocity:2.*candidate-state.velocity};
        if !next.offset.is_finite()||!next.velocity.is_finite(){return Err("E_NUMERIC: actual partially wet moving panel state".into());}
        out.push(next);
    }
    if out.iter().any(|x|!x.offset.is_finite()||!x.velocity.is_finite()){return Err("E_NUMERIC: finite resolved independent panel state".into());}
    Ok(out)
}


#[cfg(test)]
mod future_mixed_depth_fixtures{
    use super::*;
    #[test]
    fn stable_mixed_bed_preserves_displacement_in_deep_water_and_each_wet_side(){
        let small=2f64.powi(-30);
        assert_eq!(mixed_bed(0.,small,2f64.powi(20),0.5).unwrap(),0.5*small);
        assert_eq!(bed(0.,small,2f64.powi(60),0.5).unwrap(),0.);
        assert_eq!(mixed_bed(0.,1.,0.25,0.5).unwrap(),0.25);
        assert_eq!(mixed_bed(0.,-1.,0.25,0.5).unwrap(),-0.75);
        assert_eq!(mixed_bed(0.,1.,0.5,0.5).unwrap(),0.5);
        assert_eq!(mixed_bed(0.,-1.,0.5,0.5).unwrap(),-0.5);
    }
}
