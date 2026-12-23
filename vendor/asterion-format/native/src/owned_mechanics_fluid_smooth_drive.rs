//! Genuine smooth, state-free K06 forcing integrated in the liquid drag
//! substep. Numerical samples and independent interval jets use separate
//! evaluators and both see the original exact source time.
use super::super::*;
use interval::Range;

const ZERO:Range=Range{low:0.,high:0.,defined:true};
struct Contribution{lane:usize,mass:f64,expression:Value}
pub(super) struct Smooth{
    terms:Vec<Contribution>,jet_bounds:[[Range;3];2],nodes:Value,
    clock:Range,start:f64,tolerance:f64,maximum_cells:usize,footprint:u64,
}

fn jet(source:&Value,program:&Value,time:Range,b:&mut Budget,c:&AtomicBool)->Result<[Range;3]>{
    let forbidden=|_|Err("E_SCOPE: liquid force must not access the receiving state".into());
    let state=interval::State{coordinate:&forbidden,velocity:&forbidden,time:Some(time)};
    let (a,z,u)=interval::evaluate_with_second(source,&state,&forbidden,None,program,b,c)?;
    if [a,z,u].iter().any(|bound|!bound.defined){
        return Err("E_EVIDENCE: independently bounded twice differentiable original liquid force required".into());
    }
    Ok([a,z,u])
}
fn magnitude(r:Range)->f64{r.low.abs().max(r.high.abs())}

pub(super) fn admit(source:&Value,program:&Value,start:f64,first:Range,end:Range,b:&mut Budget,c:&AtomicBool)
    ->Result<(f64,f64,Range,[Range;3])>{
    let whole=jet(source,program,Range::interval(first.low,end.high),b,c)?;
    let begin=jet(source,program,first,b,c)?;
    let (a,derivative)=super::super::super::expression::sparse(source,
        super::super::super::expression::State{coordinates:&[],velocity:&[],time:Some(start)},program,b,c)?;
    if a<begin[0].low||a>begin[0].high||derivative.time<begin[1].low||derivative.time>begin[1].high{
        return Err("E_EVIDENCE: actual time-dependent liquid force entry and rate must agree with the separate source jet".into());
    }
    Ok((a,derivative.time,begin[0],whole))
}

impl Smooth{
    pub(super) fn new(policy:&Value,program:&Value,clock:Range,start:f64)->Result<Self>{
        let tolerance=real(&policy["maximumImpulseErrorMetresPerSecond"])?;
        let maximum_cells=size(&policy["maximumQuadratureCells"])?;
        if tolerance<=0.||maximum_cells==0||maximum_cells>1_048_576||!clock.defined{
            return Err("E_SCOPE: signed independent smooth liquid integration work and impulse tolerance".into());
        }
        let nodes=json!({"maximumExpressionNodes":program["maximumExpressionNodes"],"maximumExpressionDepth":program["maximumExpressionDepth"]});
        Ok(Self{terms:Vec::new(),jet_bounds:[[ZERO;3];2],nodes,clock,start,tolerance,maximum_cells,footprint:1024})
    }
    pub(super) fn add(&mut self,lane:usize,source:&Value,mass:f64,jets:[Range;3],b:&mut Budget,c:&AtomicBool)->Result<()>{
        for (sum,term) in self.jet_bounds[lane].iter_mut().zip(jets){
            b.charge(32,c)?;
            *sum=sum.add(term.div(Range::exact(mass)));
            if !sum.defined{return Err("E_NUMERIC: finite aggregate actual smooth force jet".into());}
        }
        let resident=super::super::super::held(source,b,c)?.checked_add(512).ok_or("E_LIMIT: retained original smooth force expression")?;
        self.footprint=self.footprint.checked_add(resident).ok_or("E_LIMIT: summed smooth liquid forcing residency")?;
        b.reserve(resident)?;
        self.terms.push(Contribution{lane,mass,expression:source.clone()});
        Ok(())
    }
    pub(super) fn footprint(&self)->u64{self.footprint}
    pub(super) fn magnitude(&self,lane:usize,order:usize)->f64{magnitude(self.jet_bounds[lane][order])}
    pub(super) fn receipt(&self)->Value{
        json!({"method":"direct-source midpoint quadrature with independently bounded drag-weighted curvature",
            "maximumImpulseErrorMetresPerSecond":self.tolerance,"maximumQuadratureCellsPerNativeSubstep":self.maximum_cells,
            "actualOriginalSourceTermCount":self.terms.len(),"receiverStateRead":false})
    }

    fn cells(&self,drag:f64,dt:f64,b:&mut Budget,c:&AtomicBool)->Result<(usize,[f64;2])>{
        let s=Range::exact;let k=s(drag);let t=s(dt);
        let mut numerator=[ZERO;2];
        for i in 0..2{
            // The product derivative after multiplying the time law by
            // exp(-drag*(dt-x)); the positive envelope is at most one.
            let curve=s(self.magnitude(i,2)).add(k.mul(s(2.)).mul(s(self.magnitude(i,1))))
                .add(k.square().mul(s(self.magnitude(i,0))));
            numerator[i]=curve.mul(t.square()).mul(t).div(s(24.));
        }
        let mut cells=1usize;
        loop{
            b.charge(96,c)?;
            let n=s(cells as f64);
            let ranges=numerator.map(|v|v.div(n.square()));
            if ranges.iter().all(|v|v.defined&&v.high<=self.tolerance){
                return Ok((cells,ranges.map(|v|v.high)));
            }
            if cells==self.maximum_cells{return Err("E_EVIDENCE: signed liquid impulse accuracy not reachable within the actual smooth source quadrature budget".into());}
            cells=cells.checked_mul(2).unwrap_or(self.maximum_cells).min(self.maximum_cells);
        }
    }

    pub(super) fn numerical(&self,elapsed:f64,drag:f64,dt:f64,b:&mut Budget,c:&AtomicBool)->Result<[f64;2]>{
        let (cells,_)=self.cells(drag,dt,b,c)?;
        let h=dt/cells as f64;let mut out=[0.;2];
        for k in 0..cells{
            b.charge(96,c)?;
            let mid=h*(k as f64+0.5);
            let weight=h*libm::exp(-drag*(dt-mid));
            let time=self.start+elapsed+mid;
            for source in &self.terms{
                let v=super::super::super::expression::scalar(&source.expression,super::super::super::expression::State{
                    coordinates:&[],velocity:&[],time:Some(time)},&self.nodes,b,c)?;
                out[source.lane]+=weight*(v/source.mass);
            }
        }
        if out.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual smooth liquid source impulse".into());}
        Ok(out)
    }

    pub(super) fn independent(&self,elapsed:f64,drag:f64,dt:f64,b:&mut Budget,c:&AtomicBool)->Result<[Range;2]>{
        let (cells,residual)=self.cells(drag,dt,b,c)?;
        let s=Range::exact;let h=s(dt).div(s(cells as f64));
        let mut out=[ZERO;2];
        let forbidden=|_|Err("E_SCOPE: original smooth source observation cannot consult receiving state".into());
        for k in 0..cells{
            b.charge(96,c)?;
            let mid=h.mul(s(k as f64+0.5));
            let weight=h.mul(interval::exp_range(s(drag).mul(mid.sub(s(dt))),b,c)?);
            let time=self.clock.add(s(elapsed)).add(mid);
            for source in &self.terms{
                let state=interval::State{coordinate:&forbidden,velocity:&forbidden,time:Some(time)};
                let v=interval::evaluate(&source.expression,&state,&self.nodes,b,c)?;
                out[source.lane]=out[source.lane].add(weight.mul(v.div(s(source.mass))));
            }
        }
        for k in 0..2{out[k]=out[k].add(Range::interval(-residual[k],residual[k]));}
        if out.iter().any(|v|!v.defined){return Err("E_EVIDENCE: independent smooth liquid force integral could not be bounded".into());}
        Ok(out)
    }
}


#[cfg(test)]
mod future_smooth_force_fixtures{
    use super::*;
    #[test]
    fn exact_sine_drag_convolution_lies_in_the_independent_force_enclosure(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<29);
        let clock=Range::exact(0.);let end=Range::exact(1.);
        let program=json!({"maximumExpressionNodes":32,"maximumExpressionDepth":8});
        let force=json!({"op":"sin","args":[{"op":"time"}]});
        let (_,_,_,jets)=admit(&force,&program,0.,clock,end,&mut b,&c).unwrap();
        let grant=json!({"maximumImpulseErrorMetresPerSecond":1e-6,"maximumQuadratureCells":1024});
        let mut schedule=Smooth::new(&grant,&program,clock,0.).unwrap();
        schedule.add(0,&force,2.,jets,&mut b,&c).unwrap();
        let dt=0.25;let drag=0.5;
        let expected=(drag*libm::sin(dt)-libm::cos(dt)+libm::exp(-drag*dt))/(2.*(1.+drag*drag));
        let actual=schedule.numerical(0.,drag,dt,&mut b,&c).unwrap();
        let independent=schedule.independent(0.,drag,dt,&mut b,&c).unwrap();
        assert!((actual[0]-expected).abs()<1e-6&&actual[1]==0.);
        assert!(independent[0].low<=expected&&expected<=independent[0].high);
        assert!(independent[0].high-independent[0].low<2.1e-6);
    }
}
