//! Pressure continuity in original intercell circuits. This is the equivalent
//! displaced fluid volume of the linearized compressible system, not
//! nonlinear mass transport. A screen carries flux, a diaphragm does not.
use super::*;

const SCHEMA:&str="asterion.independent-environment-pressure-continuity/1";

pub(super) struct Circuits{cell_to_circuit:Vec<usize>,count:usize}
fn root(sets:&mut [(usize,usize)],mut i:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
    while sets[i].0!=i{
        b.charge(16,c)?;
        let grandparent=sets[sets[i].0].0;
        sets[i].0=grandparent;i=grandparent;
    }
    Ok(i)
}
impl Circuits{
    pub(super) fn read(n:usize,faces:&[Face],b:&mut Budget,c:&AtomicBool)->Result<Self>{
        b.reserve(bytes(n,8)?)?;
        b.with_live_scope(|b|{
            b.reserve(bytes(n,24)?)?;
            let mut sets:Vec<_>=(0..n).map(|i|(i,1usize)).collect();
            for f in faces{
                b.charge(48,c)?;
                let mut a=root(&mut sets,f.a,b,c)?;
                let mut z=root(&mut sets,f.z,b,c)?;
                if a==z{continue;}
                if sets[a].1<sets[z].1{std::mem::swap(&mut a,&mut z);}
                sets[a].1=sets[a].1.checked_add(sets[z].1).ok_or("E_LIMIT: actual pressure circuit population")?;
                sets[z].0=a;
            }
            let mut ids=vec![usize::MAX;n];let mut labels=Vec::with_capacity(n);let mut count=0usize;
            for i in 0..n{
                b.charge(28,c)?;
                let a=root(&mut sets,i,b,c)?;
                if ids[a]==usize::MAX{ids[a]=count;count+=1;}
                labels.push(ids[a]);
            }
            Ok(Self{cell_to_circuit:labels,count})
        })
    }
    fn lane(&self,cell:usize)->usize{self.cell_to_circuit[cell]}
}

#[derive(Clone,Copy)]
struct Transfer{inlet:Range,outlet:Range,absolute:Range}
pub(super) struct Transport{rows:Vec<Transfer>}
fn read_range(v:&Value)->Result<Range>{
    let lanes=array(v)?;
    if lanes.len()!=2{return Err("E_BINDING: exact directed pressure continuity interval".into());}
    let a=Range::interval(real(&lanes[0])?,real(&lanes[1])?);
    if !a.defined{return Err("E_EVIDENCE: invalid pressure continuity interval".into());}
    Ok(a)
}
impl Transport{
    pub(super) fn new(plan:&Plan<'_>,b:&mut Budget)->Result<Self>{
        b.reserve(bytes(plan.circuits.count,96)?)?;
        Ok(Self{rows:vec![Transfer{inlet:e(0.),outlet:e(0.),absolute:e(0.)};plan.circuits.count]})
    }
    pub(super) fn reopen(plan:&Plan<'_>,v:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if v["schema"]!=SCHEMA{return Err("E_BINDING: retained independently checked environmental pressure continuity".into());}
        let rows=array(&v["circuits"])?;
        if rows.len()!=plan.circuits.count{return Err("E_BINDING: exact reopened original pressure circuit extent".into());}
        let mut result=Self::new(plan,b)?;
        for (i,(out,r)) in result.rows.iter_mut().zip(rows).enumerate(){
            b.charge(112,c)?;
            if size(&r["circuit"])?!=i{return Err("E_BINDING: exact reopened pressure circuit identity".into());}
            *out=Transfer{inlet:read_range(&r["numericallyIntegratedSourceCubicMetres"])?,outlet:read_range(&r["signedOutgoingAbsorberCubicMetres"])?,
                absolute:read_range(&r["absoluteLocalContinuityDefectBoundCubicMetres"])?};
            if out.absolute.low<0.{return Err("E_EVIDENCE: actual unsigned pressure continuity defect bound".into());}
        }
        Ok(result)
    }
    pub(super) fn observe(&mut self,plan:&Plan<'_>,cell:usize,source:Range,outgoing:Range,error:Range,
        b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(170,c)?;
        let x=&mut self.rows[plan.circuits.lane(cell)];
        if !error.defined{return Err("E_EVIDENCE: no finite independent actual circuit continuity discrepancy".into());}
        x.inlet=x.inlet.add(source);x.outlet=x.outlet.add(outgoing);
        x.absolute=x.absolute.add(e(abs(error)));
        if !x.inlet.defined||!x.outlet.defined||!x.absolute.defined{
            return Err("E_EVIDENCE: no finite cumulative original pressure transport enclosure".into());}
        Ok(())
    }
    // Independently recompute storage from the separate reopened pressure
    // and original-pose registers, not the velocity used to solve each face.
    fn inventory(plan:&Plan<'_>,state:&State,b:&mut Budget,c:&AtomicBool)->Result<Vec<Range>>{
        b.reserve(bytes(plan.circuits.count,32)?)?;
        let mut stored=vec![e(0.);plan.circuits.count];
        for (i,(&p,cell)) in state.press.iter().zip(&plan.cells).enumerate(){
            b.charge(60,c)?;
            let lane=plan.circuits.lane(i);
            stored[lane]=stored[lane].add(e(p).div(e(cell.bulk)).mul(e(plan.volume)));
        }
        for (panel,phase) in plan.panels.iter().zip(&state.panels){
            for patch in panel.patches(){
                b.charge(72,c)?;
                // The original mode's actual displacement changes each
                // pressure circuit by its own occupied face area.
                let volume=e(phase[0]).mul(e(patch.area));
                let a=plan.circuits.lane(patch.cell);
                let peer=patch.peer.map(|j|plan.circuits.lane(j));
                if peer!=Some(a){
                    stored[a]=stored[a].add(volume);
                    if let Some(z)=peer{stored[z]=stored[z].sub(volume);}
                }
            }
        }
        Ok(stored)
    }
    pub(super) fn report(&self,plan:&Plan<'_>,terminal:&State,keys:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let retained=bytes(self.rows.len(),1536)?.checked_add(bytes(plan.cells.len(),48)?)
            .ok_or("E_LIMIT: independently retained environmental pressure circulation observation")?;
        b.reserve(retained)?;
        b.with_live_scope(|b|{
            let initial=Self::inventory(plan,&plan.initial,b,c)?;
            let last=Self::inventory(plan,terminal,b,c)?;
            b.reserve(bytes(self.rows.len(),160)?)?;
            let mut physical_clock=vec![e(0.);self.rows.len()];
            let mut exact_clock_defect=vec![e(0.);self.rows.len()];
            let mut half_defect_cap=vec![e(0.);self.rows.len()];
            let mut has_outlet=vec![false;self.rows.len()];
            let per_cell=e(plan.limits.law_error).mul(e(plan.volume));
            for f in &plan.faces{
                b.charge(26,c)?;
                let lane=plan.circuits.lane(f.a);
                half_defect_cap[lane]=half_defect_cap[lane].add(per_cell.mul(e(2.)));
            }
            for port in &plan.sources{
                b.charge(20,c)?;
                let lane=plan.circuits.lane(port.cell);
                half_defect_cap[lane]=half_defect_cap[lane].add(per_cell);
            }
            for boundary in &plan.outlets{
                b.charge(30,c)?;
                let lane=plan.circuits.lane(boundary.cell);
                half_defect_cap[lane]=half_defect_cap[lane].add(per_cell);
                has_outlet[lane]=true;
            }
            for panel in &plan.panels{
                for patch in panel.patches(){
                    b.charge(58,c)?;
                    let modal=per_cell.add(e(plan.limits.law_error).mul(e(panel.travel)).mul(e(patch.area)));
                    let lane=plan.circuits.lane(patch.cell);
                    half_defect_cap[lane]=half_defect_cap[lane].add(modal);
                    if let Some(peer)=patch.peer{
                        let lane=plan.circuits.lane(peer);
                        half_defect_cap[lane]=half_defect_cap[lane].add(modal);
                    }
                }
            }
            let mut half_steps=0usize;
            for i in 0..keys{
                b.charge(148,c)?;
                let (_,duration,ticks,dt)=plan.clock(i,b,c)?;
                half_steps=half_steps.checked_add(ticks.checked_mul(2).ok_or("E_LIMIT: actual pressure half steps")?)
                    .ok_or("E_LIMIT: complete actual pressure half steps")?;
                let a=cycle::rational(&plan.times[i])?;let z=cycle::rational(&plan.times[i+1])?;
                // The exact clock can have huge absolute time versus its
                // interval. Project the exact difference rather than taking
                // the difference of two independently rounded timestamps.
                let exact=exact_duration(a,z)?;
                if !exact.defined||!duration.is_finite(){return Err("E_CLOCK: directed exact pressure volume source interval".into());}
                let numerical=e(dt).mul(unsigned_enclosure(u128::try_from(ticks)?)).mul(e(2.));
                for source in &plan.sources{
                    b.charge(78,c)?;
                    let j=plan.circuits.lane(source.cell);
                    let flow=e(source.flow[i]);
                    physical_clock[j]=physical_clock[j].add(exact.mul(flow));
                    exact_clock_defect[j]=exact_clock_defect[j].add(numerical.sub(exact).mul(flow));
                }
            }
            let count=unsigned_enclosure(u128::try_from(half_steps)?);
            let mut rows=Vec::with_capacity(self.rows.len());
            for (i,x) in self.rows.iter().enumerate(){
                b.charge(192,c)?;
                let injected=physical_clock[i];let roundoff=exact_clock_defect[i];
                let clock_error=x.inlet.sub(injected).sub(roundoff);
                // This cross-check needs overlap, not identical interval
                // widths: repeated addition and multiplication enclose the
                // same source integral using independently evaluated forms.
                let delta=last[i].sub(initial[i]);
                let difference=delta.sub(injected).add(x.outlet).sub(roundoff);
                let cap=half_defect_cap[i].mul(count);
                if !cap.defined||x.absolute.high>cap.high||!has_outlet[i]&&(x.outlet.low!=0.||x.outlet.high!=0.)||
                    !clock_error.defined||clock_error.low>0.||clock_error.high<0.||
                    !difference.defined||difference.low>x.absolute.high||difference.high< -x.absolute.high{
                    return Err("E_EVIDENCE: reopened circuit storage disagrees with independently integrated authored ports, original moving boundaries or signed outgoing transport".into());
                }
                rows.push(json!({"circuit":i,"initialStoredCompressionAndBoundaryCubicMetres":row(initial[i]),
                    "terminalStoredCompressionAndBoundaryCubicMetres":row(last[i]),"exactAuthoredSourceCubicMetres":row(injected),
                    "discreteClockProjectionDefectCubicMetres":row(roundoff),"numericallyIntegratedSourceCubicMetres":row(x.inlet),
                    "signedOutgoingAbsorberCubicMetres":row(x.outlet),"absoluteLocalContinuityDefectBoundCubicMetres":row(x.absolute),
                    "preAdmittedAccumulatedContinuityDefectCapCubicMetres":row(cap),
                    "independentTerminalContinuityResidualCubicMetres":row(difference)}));
            }
            Ok(json!({"schema":SCHEMA,"cellToCircuit":plan.circuits.cell_to_circuit,"circuits":rows,
                "scope":"linearized equivalent displaced fluid volume, not nonlinear mass",
                "sameCircuitIntercellFluxCancels":true,"impermeableDiaphragmNotAFluidExchange":true}))
        })
    }
}
fn exact_duration(a:Rational,z:Rational)->Result<Range>{
    let num=i128::from(z.numerator).checked_mul(i128::from(a.denominator))
        .and_then(|x|x.checked_sub(i128::from(a.numerator).checked_mul(i128::from(z.denominator))?))
        .filter(|v|*v>0).ok_or("E_CLOCK: exact positive original pressure source interval")?;
    let den=u128::from(z.denominator)*u128::from(a.denominator);
    Ok(unsigned_enclosure(u128::try_from(num)?).div(unsigned_enclosure(den)))
}
fn unsigned_enclosure(x:u128)->Range{
    let f=x as f64;
    // The integer is at most the product of two u64 values, smaller
    // than 2^128. Saturating back at 2^128 is not proof of exactness.
    let back=f as u128;
    match back.cmp(&x){
        std::cmp::Ordering::Less=>Range::interval(f,f64::from_bits(f.to_bits()+1)),
        std::cmp::Ordering::Greater=>Range::interval(f64::from_bits(f.to_bits()-1),f),
        std::cmp::Ordering::Equal if f==2f64.powi(128)=>Range::interval(f64::from_bits(f.to_bits()-1),f),
        std::cmp::Ordering::Equal=>e(f),
    }
}
