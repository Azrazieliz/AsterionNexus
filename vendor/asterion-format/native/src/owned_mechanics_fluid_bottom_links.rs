//! Reciprocal compliant links between whole-cell rigid bottom bodies. These
//! are internal forces, never prescribed extra liquid or external body work.
use super::*;

struct Anchors{indices:[usize;2],axis:usize,original:[f64;2],horizontal:[f64;2],rest:f64}
pub(super) struct Link{pub a:usize,pub z:usize,pub name_a:String,pub name_z:String,pub k:f64,pub damping:f64,offset_rest:f64,anchors:Option<Anchors>}
impl Link{
    fn extension(&self,states:&[State])->f64{
        if let Some(q)=&self.anchors{
            (q.original[1]+states[self.z].offset)-(q.original[0]+states[self.a].offset)-q.rest
        }else{states[self.z].offset-states[self.a].offset-self.offset_rest}
    }
    fn observed_extension(&self,states:&[State])->Range{
        let e=Range::exact;
        if let Some(q)=&self.anchors{
            // Observation uses represented absolute attachment coordinates,
            // just as native body output does, not a nominal zero-rest offset.
            e(q.original[1]+states[self.z].offset).sub(e(q.original[0]+states[self.a].offset)).sub(e(q.rest))
        }else{e(states[self.z].offset).sub(e(states[self.a].offset)).sub(e(self.offset_rest))}
    }
    fn displacement(&self,endpoint:usize,old:&[State],new:&[State])->Range{
        let e=Range::exact;
        let at=if endpoint==0{self.a}else{self.z};
        if let Some(q)=&self.anchors{
            e(q.original[endpoint]+new[at].offset).sub(e(q.original[endpoint]+old[at].offset))
        }else{e(new[at].offset).sub(e(old[at].offset))}
    }
    pub(super) fn has_anchor(&self)->bool{self.anchors.is_some()}
    pub(super) fn anchor_record(&self)->Value{
        self.anchors.as_ref().map_or(Value::Null,|a|json!({
            "firstVertex":a.indices[0],"secondVertex":a.indices[1],"verticalWorldAxis":a.axis,
            "originalVerticalPositionsMetres":a.original,"sharedHorizontalWorldMetres":a.horizontal,
            "restSignedVerticalSeparationMetres":a.rest}))
    }
}
pub(super) fn read(raw:&Value,bodies:&[Body],q:&[f64],original:Option<&[Value]>,axis:usize,b:&mut Budget,c:&AtomicBool)->Result<Vec<Link>>{
    if raw.is_null(){return Ok(Vec::new());}
    let rows=array(raw)?;
    let limit=bodies.len().checked_mul(bodies.len().saturating_sub(1)).ok_or("E_LIMIT: moving bottom pair population")?/2;
    if rows.len()>limit{return Err("E_LIMIT: distinct reciprocal bottom pairs".into());}
    b.reserve(bytes(rows.len(),384)?)?;
    let mut keys=BTreeSet::new();
    let mut links=Vec::with_capacity(rows.len());
    for r in rows{
        b.charge(bytes(bodies.len(),8)?.checked_add(48).ok_or("E_LIMIT: moving bottom link lookup")?,c)?;
        let find=|value:&Value|bodies.iter().position(|p|value.as_str()==Some(p.name.as_str())).ok_or("E_BINDING: reciprocal link requires actual moving endpoint");
        let(a,z)=(find(&r["firstComponent"])?,find(&r["secondComponent"])?);
        if a==z||!keys.insert((a.min(z),a.max(z))){return Err("E_BINDING: isolated unique unordered moving-bottom link".into());}
        let k=real(&r["stiffnessNewtonsPerMetre"])?;
        let damping=real(&r["dampingNewtonSecondsPerMetre"])?;
        let vertex=&r["worldAnchors"];
        let (offset_rest,anchors)=if vertex.is_null(){(real(&r["restOffsetDifferenceMetres"])?,None)}else{
            if !r["restOffsetDifferenceMetres"].is_null()||axis>=3{return Err("E_BINDING: one actual rest law and vertical anchor axis".into());}
            let ids=[size(&vertex["firstVertex"])?,size(&vertex["secondVertex"])?];
            let pos=|body:&Body,index:usize|->Result<[f64;3]>{
                let slots=body.vertices.get(&index).ok_or("E_BINDING: suspension anchor is not an owned original rigid body vertex")?;
                let read=|slot:usize|->Result<f64>{
                    if let Some(source)=original{real(source.get(slot).ok_or("E_BINDING: restored suspension original coordinate")?)}
                    else{q.get(slot).copied().ok_or_else(||"E_BINDING: suspension original world coordinate".into())}
                };
                Ok([read(slots[0])?,read(slots[1])?,read(slots[2])?])
            };
            let x=pos(&bodies[a],ids[0])?;
            let y=pos(&bodies[z],ids[1])?;
            b.charge(42,c)?;
            let mut horizontal=[0.;2];
            let mut at=0;
            for i in 0..3{
                if i==axis{continue;}
                if x[i]!=y[i]{return Err("E_UNIDENTIFIED: actual suspension world anchors need one exact vertical line of action".into());}
                horizontal[at]=x[i];at+=1;
            }
            let rest=real(&vertex["restSignedVerticalSeparationMetres"])?;
            (0.,Some(Anchors{indices:ids,axis,original:[x[axis],y[axis]],horizontal,rest}))
        };
        if k<0.||damping<0.||(k==0.&&damping==0.){return Err("E_SCOPE: passive nontrivial suspension link".into());}
        b.reserve(u64::try_from(bodies[a].name.len().checked_add(bodies[z].name.len()).ok_or("E_LIMIT: reciprocal names")?)?)?;
        links.push(Link{a,z,name_a:bodies[a].name.clone(),name_z:bodies[z].name.clone(),k,damping,offset_rest,anchors});
    }
    Ok(links)
}

fn factor(matrix:&mut[f64],n:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    for i in 0..n{for j in 0..=i{
        b.charge(bytes(j+1,3)?,c)?;
        let r=matrix[i*n+j]-(0..j).map(|k|matrix[i*n+k]*matrix[j*n+k]).sum::<f64>();
        if i==j{
            if !r.is_finite()||r<=0.{return Err("E_NUMERIC: unresolved linked moving bottom midpoint pivot".into());}
            matrix[i*n+i]=r.sqrt();
        }else{matrix[i*n+j]=r/matrix[j*n+j];}
    }}
    Ok(())
}
fn solve_factor(matrix:&[f64],rhs:&mut[f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let n=rhs.len();
    for i in 0..n{
        b.charge(bytes(i+1,3)?,c)?;
        rhs[i]=(rhs[i]-(0..i).map(|j|matrix[i*n+j]*rhs[j]).sum::<f64>())/matrix[i*n+i];
    }
    for i in (0..n).rev(){
        b.charge(bytes(n-i,3)?,c)?;
        rhs[i]=(rhs[i]-(i+1..n).map(|j|matrix[j*n+i]*rhs[j]).sum::<f64>())/matrix[i*n+i];
    }
    Ok(())
}
fn passive_links(p:&Plan,states:&[State],matrix:&mut[f64],rhs:&mut[f64],half:f64,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let n=states.len();
    for l in &p.links{
        b.charge(26,c)?;
        let(a,z)=(l.a,l.z);
        let weight=half*(l.damping+half*l.k);
        matrix[a*n+a]+=weight;matrix[z*n+z]+=weight;
        matrix[a*n+z]-=weight;matrix[z*n+a]-=weight;
        let load=half*l.k*l.extension(states);
        rhs[a]+=load;rhs[z]-=load;
    }
    Ok(())
}
pub(super) fn trial(p:&Plan,states:&[State],water:&[[f64;4]],gravity:f64,dt:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<State>>{
    let n=states.len();
    b.reserve(bytes(n,16)?)?;
    b.with_live_scope(|b|{
        let cells=n.checked_mul(n).ok_or("E_LIMIT: linked bottom matrix")?;
        b.reserve(bytes(cells,8)?.checked_add(bytes(n,16)?).ok_or("E_LIMIT: linked bottom matrix and rhs")?)?;
        let mut matrix=vec![0.;cells];
        let mut rhs=vec![0.;n];
        let half=dt*0.5;
        for (i,(body,s)) in p.bodies.iter().zip(states).enumerate(){
            let(pressure,slope)=partial::load(p,body,*s,water,gravity,b,c)?;
            matrix[i*n+i]=body.mass-half*half*slope;
            if !matrix[i*n+i].is_finite()||matrix[i*n+i]<=0.5*body.mass{
                return Err("E_NUMERIC: actual partial-floor midpoint leaves its positive inertial grant".into());
            }
            rhs[i]=body.mass*s.velocity+half*(body.force-pressure);
        }
        passive_links(p,states,&mut matrix,&mut rhs,half,b,c)?;
        // Positive mass plus a passive graph Laplacian is SPD. Failure to
        // represent that at the actual grant/precision fails closed.
        factor(&mut matrix,n,b,c)?;
        solve_factor(&matrix,&mut rhs,b,c)?;
        let out=states.iter().zip(rhs).map(|(s,w)|State{offset:s.offset+dt*w,velocity:2.*w-s.velocity}).collect::<Vec<_>>();
        if out.iter().any(|s|!s.offset.is_finite()||!s.velocity.is_finite()){
            return Err("E_NUMERIC: finite actual linked bottom pose".into());
        }
        Ok(out)
    })
}
pub(super) fn coupled_wetting(p:&Plan,states:&[State],water:&[[f64;4]],g:f64,dt:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<State>>{
    let n=states.len();
    b.reserve(bytes(n,std::mem::size_of::<State>())?)?;
    b.with_live_scope(|b|{
        let cells=n.checked_mul(n).ok_or("E_LIMIT: actual coupled wetting matrix")?;
        b.reserve(bytes(cells,16)?.checked_add(bytes(n,48)?).ok_or("E_LIMIT: actual coupled wetting workspace")?)?;
        let mut matrix=vec![0.;cells];
        let mut base=vec![0.;n];
        let mut rhs=vec![0.;n];
        let mut w=Vec::with_capacity(n);
        let half=0.5*dt;
        let e=Range::exact;
        let hydro=e(p.area).mul(e(p.density)).mul(e(g));
        for (i,(body,s)) in p.bodies.iter().zip(states).enumerate(){
            matrix[i*n+i]=body.mass;
            base[i]=body.mass*s.velocity+half*body.force;
            w.push(s.velocity);
        }
        passive_links(p,states,&mut matrix,&mut base,half,b,c)?;
        for (i,body) in p.bodies.iter().enumerate(){
            let mut dominance=e(matrix[i*n+i]);
            for j in 0..n{
                b.charge(14,c)?;
                if j!=i{
                    let a=matrix[i*n+j];
                    if a>0.||!a.is_finite(){return Err("E_NUMERIC: passive suspension row lost its signed incidence".into());}
                    dominance=dominance.sub(e(a.abs()));
                }
            }
            let mut slope=e(0.);
            for patch in &body.partial_faces{
                b.charge(37,c)?;
                slope=slope.add(hydro.mul(e(patch.fraction)).mul(e(1.).sub(e(patch.fraction))));
            }
            // P_avg has slope no greater than the full-wet local law in
            // terminal displacement, and its linear sweep averages that
            // derivative by 1/2. With M+L a strictly row-dominant M-matrix,
            // this establishes a <=1/2 fixed-point contraction in sup norm.
            let perturbation=e(half).square().mul(slope);
            if !dominance.defined||dominance.low<=0.||!perturbation.defined||perturbation.high>0.5*dominance.low{
                return Err("E_UNIDENTIFIED: actual coupled wetting/suspension exceeds its monotone midpoint grant".into());
            }
        }
        b.charge(bytes(cells,2)?,c)?;
        let mut cholesky=matrix.clone();
        factor(&mut cholesky,n,b,c)?;
        let right=|w:&[f64],out:&mut[f64],b:&mut Budget|->Result<()>{
            for (i,(body,s)) in p.bodies.iter().zip(states).enumerate(){
                b.charge(14,c)?;
                let pressure=wetting::average_load(p,body,*s,s.offset+dt*w[i],water,g,b,c)?;
                out[i]=base[i]-half*pressure;
                if !out[i].is_finite(){return Err("E_NUMERIC: finite actual coupled wetting load vector".into());}
            }
            Ok(())
        };
        let mut accepted=false;
        for _ in 0..96{
            right(&w,&mut rhs,b)?;
            let mut residual=0f64;
            for i in 0..n{
                b.charge(bytes(n,4)?,c)?;
                let projected=matrix[i*n..(i+1)*n].iter().zip(&w).map(|(a,v)|a*v).sum::<f64>();
                let r=(projected-rhs[i]).abs();
                if !r.is_finite(){return Err("E_NUMERIC: valid actual joint wetting suspension residual".into());}
                residual=residual.max(r);
            }
            if residual<=p.impulse_limit*0.125{accepted=true;break;}
            solve_factor(&cholesky,&mut rhs,b,c)?;
            if rhs.iter().any(|v|!v.is_finite())||w==rhs{break;}
            std::mem::swap(&mut w,&mut rhs);
        }
        if !accepted{return Err("E_EVIDENCE: nonlinear wetting and suspension did not resolve actual midpoint momentum".into());}
        let result=states.iter().zip(w).map(|(s,w)|State{offset:s.offset+dt*w,velocity:2.*w-s.velocity}).collect::<Vec<_>>();
        if result.iter().any(|s|!s.offset.is_finite()||!s.velocity.is_finite()){
            return Err("E_NUMERIC: finite jointly coupled moving bottom state".into());
        }
        Ok(result)
    })
}

/// Bound each body's speed from the entire coupled mechanical energy. All
/// water mass bounds any held hydrostatic load during the split; passive
/// damping cannot feed the suspension. For discrete midpoint steps its
/// work identity gives the same energy increment bound as the continuous law.
pub(super) fn restrict(p:&Plan,states:&[State],volume:Range,g:f64,remaining:f64,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    let e=Range::exact;
    let mut twice_energy=e(0.);
    let mut drive_squared=e(0.);
    let pressure=e(p.density).mul(e(g)).mul(volume);
    for (body,s) in p.bodies.iter().zip(states){
        b.charge(42,c)?;
        twice_energy=twice_energy.add(e(body.mass).mul(e(s.velocity).square()));
        drive_squared=drive_squared.add(e(body.force.abs()).add(pressure).square().div(e(body.mass)));
    }
    for l in &p.links{
        b.charge(24,c)?;
        twice_energy=twice_energy.add(e(l.k).mul(l.observed_extension(states).square()));
    }
    let root=|r:Range,b:&mut Budget|interval::sqrt_range(if r.defined{Range::interval(r.low.max(0.),r.high)}else{r},b,c);
    let s=root(twice_energy,b)?.add(e(remaining).mul(root(drive_squared,b)?));
    if !s.defined{return Err("E_NUMERIC: conservative suspension travel energy".into());}
    let mut dt=p.step.min(remaining);
    for body in &p.bodies{
        let speed=s.div(root(e(body.mass),b)?);
        if !speed.defined{return Err("E_NUMERIC: conservative linked bottom body speed".into());}
        if speed.high>0.{dt=dt.min(p.travel/speed.high);}
    }
    Ok(dt)
}

#[derive(Clone,Copy)]
pub(super) struct Exchange{pub impulse:Range,pub stores:Range,pub dissipation:Range,pub residual:Range,pub count:usize}
impl Exchange{
    pub(super) fn new()->Self{let z=Range::exact(0.);Self{impulse:z,stores:z,dissipation:z,residual:z,count:0}}
    pub(super) fn wire(self)->Value{
        let w=|x:Range|json!([x.low,x.high]);
        json!({"schema":"asterion.native-reciprocal-bottom-suspension-observation/1","observedLinkHalfUpdates":self.count,
            "signedFirstEndpointImpulseNewtonSeconds":w(self.impulse),"signedElasticEnergyChangeJoules":w(self.stores),
            "dissipatedEnergyJoules":w(self.dissipation),"absolutePairWorkResidualJoules":w(self.residual)})
    }
}
pub(super) fn observe(p:&Plan,old:&[State],new:&[State],dt:f64,ledger:&mut Exchange,
    impulse:&mut[Range],work:&mut[Range],b:&mut Budget,c:&AtomicBool)->Result<()>{
    let e=Range::exact;
    for l in &p.links{
        b.charge(158,c)?;
        let(a,z)=(l.a,l.z);
        let x=l.observed_extension(old);
        let y=l.observed_extension(new);
        let midpoint=|i:usize|e(old[i].velocity).add(e(new[i].velocity)).mul(e(0.5));
        let relative=midpoint(z).sub(midpoint(a));
        let half_stiffness=e(0.5).mul(e(l.k));
        let force=half_stiffness.mul(x.add(y)).add(e(l.damping).mul(relative));
        let j=force.mul(e(dt));
        let wa=force.mul(l.displacement(0,old,new));
        let wz=force.neg().mul(l.displacement(1,old,new));
        let elastic=half_stiffness.mul(y.square().sub(x.square()));
        let mut diss=e(l.damping).mul(relative.square()).mul(e(dt));
        if diss.defined{diss.low=diss.low.max(0.);}
        let balance=wa.add(wz).add(elastic).add(diss);
        if [j,wa,wz,elastic,diss,balance].iter().any(|v|!v.defined)||balance.low.abs().max(balance.high.abs())>p.work_limit{
            return Err("E_EVIDENCE: independently observed reciprocal suspension work and dissipation".into());
        }
        impulse[a]=impulse[a].add(j);impulse[z]=impulse[z].sub(j);
        work[a]=work[a].add(wa);work[z]=work[z].add(wz);
        ledger.impulse=ledger.impulse.add(j);
        ledger.stores=ledger.stores.add(elastic);
        ledger.dissipation=ledger.dissipation.add(diss);
        ledger.residual=ledger.residual.add(e(balance.low.abs().max(balance.high.abs())));
        ledger.count=ledger.count.checked_add(1).ok_or("E_LIMIT: suspension observation population")?;
        if [ledger.impulse,ledger.stores,ledger.dissipation,ledger.residual].iter().any(|r|!r.defined)||ledger.residual.high>p.total_work_limit{
            return Err("E_EVIDENCE: cumulative independent suspension energy closure".into());
        }
    }
    Ok(())
}
pub(super) fn bind(receipt:&Value,policy:&Value,steps:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let raw=&policy["suspensionLinks"];
    if raw.is_null()||raw.as_array().is_some_and(Vec::is_empty){
        if !receipt.is_null(){return Err("E_BINDING: unauthored reciprocal suspension evidence".into());}
        return Ok(());
    }
    let rows=array(raw)?;
    let count=steps.checked_mul(rows.len()).and_then(|v|v.checked_mul(2)).ok_or("E_LIMIT: retained reciprocal suspension half updates")?;
    if receipt["schema"]!="asterion.native-reciprocal-bottom-suspension-observation/1"||size(&receipt["observedLinkHalfUpdates"])?!=count||
        array(&receipt["orderedEndpoints"])?.len()!=rows.len(){return Err("E_BINDING: reciprocal suspension frontier population".into());}
    for (r,observed) in rows.iter().zip(array(&receipt["orderedEndpoints"])?){
        b.charge(16,c)?;
        if observed[0]!=r["firstComponent"]||observed[1]!=r["secondComponent"]{return Err("E_BINDING: original reciprocal suspension endpoints changed".into());}
    }
    let pins=&receipt["ownedWorldAnchors"];
    if rows.iter().any(|r|!r["worldAnchors"].is_null()){
        if array(pins)?.len()!=rows.len(){return Err("E_BINDING: actual reciprocal world anchor frontier".into());}
        for (r,observed) in rows.iter().zip(array(pins)?){
            b.charge(21,c)?;
            let anchor=&r["worldAnchors"];
            if anchor.is_null(){
                if !observed.is_null(){return Err("E_BINDING: unauthored suspension world anchor".into());}
                continue;
            }
            if ["firstVertex","secondVertex","restSignedVerticalSeparationMetres"].iter().any(|k|observed[*k]!=anchor[*k])
                ||size(&observed["verticalWorldAxis"])? >=3 {
                return Err("E_BINDING: signed original world anchor authority".into());
            }
            for name in ["originalVerticalPositionsMetres","sharedHorizontalWorldMetres"]{
                let v=array(&observed[name])?;
                if v.len()!=2{return Err("E_BINDING: actual suspension anchor coordinates".into());}
                real(&v[0])?;real(&v[1])?;
            }
        }
    }else if !pins.is_null(){return Err("E_BINDING: unauthored suspension world anchors".into());}
    for key in ["signedFirstEndpointImpulseNewtonSeconds","signedElasticEnergyChangeJoules","dissipatedEnergyJoules","absolutePairWorkResidualJoules"]{
        let v=array(&receipt[key])?;
        if v.len()!=2||real(&v[0])?>real(&v[1])?||(key=="dissipatedEnergyJoules"||key=="absolutePairWorkResidualJoules")&&real(&v[0])?<0.||
            key=="absolutePairWorkResidualJoules"&&real(&v[1])?>real(&policy["maximumCumulativeWorkResidualJoules"])?{
            return Err("E_BINDING: authentic retained suspension exchange enclosure".into());
        }
    }
    Ok(())
}
pub(super) fn bind_original(source:&Value,receipt:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let pins=&receipt["ownedWorldAnchors"];
    if pins.is_null(){return Ok(());}
    let bindings=array(&source["bindings"])?;
    let coordinates=array(&source["initial"]["coordinates"])?;
    let axis=size(&source["channel"]["verticalAxis"])?;
    let declared=array(&source["channel"]["movingBottomCoupling"]["suspensionLinks"])?;
    if axis>=3||bindings.len()!=coordinates.len()||array(pins)?.len()!=declared.len(){
        return Err("E_BINDING: recovered original anchor world population".into());
    }
    for (r,observed) in declared.iter().zip(array(pins)?){
        if observed.is_null()!=r["worldAnchors"].is_null(){
            return Err("E_BINDING: exact recovered world-anchor population".into());
        }
        if observed.is_null(){continue;}
        if size(&observed["verticalWorldAxis"])?!=axis{return Err("E_BINDING: original reciprocal anchor vertical axis".into());}
        let mut world=[[None;3];2];
        for (i,key) in ["first","second"].into_iter().enumerate(){
            let component=&r[if key=="first"{"firstComponent"}else{"secondComponent"}];
            let vertex=&r["worldAnchors"][if key=="first"{"firstVertex"}else{"secondVertex"}];
            for (bind,value) in bindings.iter().zip(coordinates){
                b.charge(13,c)?;
                if &bind["id"]!=component||&bind["vertex"]!=vertex{continue;}
                let k=size(&bind["axis"])?;
                if k>=3||bind["kind"]!="component"||bind["frame"]!="world"||bind["unit"]!="m"||world[i][k].replace(real(value)?).is_some(){
                    return Err("E_BINDING: recovered exact original anchor coordinate incidence".into());
                }
            }
        }
        let mut other=0;
        for k in 0..3{
            let x=world[0][k].ok_or("E_BINDING: original first anchor position")?;
            let y=world[1][k].ok_or("E_BINDING: original second anchor position")?;
            if k==axis{
                if x!=real(&observed["originalVerticalPositionsMetres"][0])?||y!=real(&observed["originalVerticalPositionsMetres"][1])?{
                    return Err("E_BINDING: recovered original vertical anchor positions changed".into());
                }
            }else{
                if x!=y||x!=real(&observed["sharedHorizontalWorldMetres"][other])?{
                    return Err("E_BINDING: recovered original common anchor line changed".into());
                }
                other+=1;
            }
        }
    }
    Ok(())
}
pub(super) fn merge(before:&mut Value,after:&Value,limit:f64)->Result<()>{
    if before.is_null()&&after.is_null(){return Ok(());}
    if before["schema"]!=after["schema"]||before["orderedEndpoints"]!=after["orderedEndpoints"]||before["ownedWorldAnchors"]!=after["ownedWorldAnchors"]{
        return Err("E_BINDING: shared reciprocal suspension and world anchor authority".into());
    }
    before["observedLinkHalfUpdates"]=json!(size(&before["observedLinkHalfUpdates"])?.checked_add(size(&after["observedLinkHalfUpdates"])?).ok_or("E_LIMIT: total reciprocal link updates")?);
    for key in ["signedFirstEndpointImpulseNewtonSeconds","signedElasticEnergyChangeJoules","dissipatedEnergyJoules","absolutePairWorkResidualJoules"]{
        let parse=|v:&Value|->Result<Range>{Ok(Range::interval(real(&v[0])?,real(&v[1])?))};
        let r=parse(&before[key])?.add(parse(&after[key])?);
        if !r.defined||key=="absolutePairWorkResidualJoules"&&r.high>limit{return Err("E_EVIDENCE: cumulative suspended bottom link exchange".into());}
        before[key]=json!([r.low,r.high]);
    }
    Ok(())
}
