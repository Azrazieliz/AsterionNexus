//! Reciprocal sub-grid drag coupling of an immersed rigid tracer with its
//! resident shallow-liquid cell or locally admitted adjacent cell pair.
//! A separate one-column route admits measured immersed solid occupancy;
//! analytic authored vertical yaw may be admitted in the same fixed column.
//! Cross-column occupied hulls can exchange passive axial drag. Fluid-driven
//! free-body torque, buoyancy dynamics and arbitrary walls are not inferred.
//! A separate anchored rotor admits passive tangential torque in one cell.
use super::*;
use interval::Range;
#[path="owned_mechanics_fluid_particle_pair.rs"]mod pair;
#[path="owned_mechanics_fluid_particle_displacement.rs"]pub(super) mod displacement;
#[path="owned_mechanics_fluid_particle_cross.rs"]pub(super) mod cross;
#[path="owned_mechanics_fluid_particle_rotor.rs"]pub(super) mod rotor;
pub(super) const PARTIAL_FLOOR_LAW:&str="independently proved actual continuous swept tracer support beneath the two-subarea liquid head and above every reached original moving-floor patch";
pub(super) fn bind_partial_support(config:&Value,exchange:&Value,steps:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let particle=&config["immersedParticle"];
    let proof=&exchange["partialMovingFloorSupport"];
    if particle.is_null(){
        if !proof.is_null(){return Err("E_BINDING: no authored tracer partial-floor support".into());}
        return Ok(());
    }
    let coupling=&config["movingBottomCoupling"];
    let lanes=&particle["adjacentWetSupport"];
    let primary=size(&particle["cell"])?;
    let mut enrolled=false;
    if !coupling.is_null(){
        for body in array(&coupling["bodies"])?{
            let raw=&body["partialFootprint"];
            if raw.is_null(){continue;}
            for patch in array(&raw["patches"])?{
                b.charge(22,c)?;
                let cell=size(&patch["cell"])?;
                enrolled|=cell==primary||match lanes["schema"].as_str(){
                    Some("asterion.native-two-cell-immersed-drag-support/1")=>size(&lanes["neighbourCell"])?==cell,
                    Some("asterion.native-wet-lane-immersed-drag-support/1")=>{
                        let rows=array(&lanes["cells"])?;
                        b.charge(bytes(rows.len(),3)?,c)?;
                        rows.iter().any(|v|v.as_u64()==Some(cell as u64))
                    },
                    _=>false,
                };
            }
        }
    }
    if enrolled{
        if proof["law"]!=PARTIAL_FLOOR_LAW||size(&proof["observedSubsteps"])?!=steps{
            return Err("E_BINDING: retained tracer lacks all original partial-floor wet-support observations".into());
        }
    }else if !proof.is_null(){return Err("E_BINDING: unexpected retained partial moving-floor support".into());}
    Ok(())
}

// Integral of the exponential speed relaxation, normalized to the whole
// interval. The alternating series avoids subtracting two nearly equal
// numbers in the weak-coupling limit. Terms through order 9/10 separately
// bound the exact integral for 0 <= x <= 1/8.
fn mean_relaxation(rate:Range,time:f64,b:&mut Budget,c:&AtomicBool)->Result<Range>{
    let s=Range::exact;
    if time==0.{return Ok(s(1.));}
    let x=rate.mul(s(time));
    if x.defined&&x.low>=0.&&x.high<=0.125{
        let mut term=s(1.);let mut sum=term;let mut lower=sum;
        for n in 1..=10{
            b.charge(6,c)?;
            term=term.mul(x.neg()).div(s((n+1)as f64));
            sum=sum.add(term);
            if n==9{lower=sum;}
        }
        Ok(Range::interval(lower.low.max(0.),sum.high.min(1.)))
    }else{
        let decay=interval::exp_range(x.neg(),b,c)?;
        Ok(s(1.).sub(decay).div(x))
    }
}
fn displacement_at(origin:Range,initial:Range,steady:Range,rate:Range,time:f64,
    b:&mut Budget,c:&AtomicBool)->Result<Range>{
    let fraction=mean_relaxation(rate,time,b,c)?;
    Ok(origin.add(steady.add(initial.sub(steady).mul(fraction)).mul(Range::exact(time))))
}
fn speed_at(initial:Range,steady:Range,rate:Range,time:f64,
    b:&mut Budget,c:&AtomicBool)->Result<Range>{
    if time==0.{return Ok(initial);}
    let attenuation=interval::exp_range(rate.mul(Range::exact(-time)),b,c)?;
    Ok(steady.add(initial.sub(steady).mul(attenuation)))
}
fn certify_residence(bounds:[f64;2],origin:Range,initial:Range,steady:Range,rate:Range,dt:f64,
    depth_limit:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let inside=|r:Range|r.defined&&r.low>bounds[0]&&r.high<bounds[1];
    // There is at most one reversal: the speed is monotone. Keep a single
    // unresolved bracket and prove the other slices from their endpoints.
    // If both sides' speed enclosures straddle zero, fail rather than guess.
    let mut time=[0.,dt];let mut first=origin;
    let mut last=displacement_at(origin,initial,steady,rate,dt,b,c)?;
    let mut v_first=initial;let mut v_last=speed_at(initial,steady,rate,dt,b,c)?;
    for level in 0..=depth_limit{
        b.charge(64,c)?;
        if !inside(first)||!inside(last)||!v_first.defined||!v_last.defined{break;}
        let velocity=Range::interval(v_first.low.min(v_last.low),v_first.high.max(v_last.high));
        if velocity.low>=0.||velocity.high<=0.{return Ok(());}
        let elapsed=Range::exact(time[1]).sub(Range::exact(time[0]));
        if inside(first.add(velocity.mul(Range::interval(0.,elapsed.high)))){return Ok(());}
        if level==depth_limit{break;}
        let middle=time[0]+(time[1]-time[0])*0.5;
        if !(time[0]<middle&&middle<time[1]){break;}
        let centre=displacement_at(origin,initial,steady,rate,middle,b,c)?;
        let v=speed_at(initial,steady,rate,middle,b,c)?;
        if !inside(centre)||!v.defined{break;}
        if (v.low>=0.&&v_first.low>=0.)||(v.high<=0.&&v_first.high<=0.){
            time[0]=middle;first=centre;v_first=v;
        }else if (v.low>=0.&&v_last.low>=0.)||(v.high<=0.&&v_last.high<=0.){
            time[1]=middle;last=centre;v_last=v;
        }else{break;}
    }
    Err("E_EVIDENCE: complete physical tracer path can leave its signed cell clearance".into())
}
fn swept_displacement(origin:Range,initial:Range,steady:Range,rate:Range,dt:f64,depth:usize,
    b:&mut Budget,c:&AtomicBool)->Result<Range>{
    let e=Range::exact;
    let mut time=[0.,dt];let mut first=origin;
    let mut last=displacement_at(origin,initial,steady,rate,dt,b,c)?;
    let mut v_first=initial;let mut v_last=speed_at(initial,steady,rate,dt,b,c)?;
    if [first,last,v_first,v_last].iter().any(|r|!r.defined){return Err("E_NUMERIC: valid continuous tracer sweep endpoints".into());}
    let mut low=first.low.min(last.low);let mut high=first.high.max(last.high);
    for level in 0..=depth.min(12){
        b.charge(42,c)?;
        let speeds=Range::interval(v_first.low.min(v_last.low),v_first.high.max(v_last.high));
        if speeds.low>=0.||speeds.high<=0.{return Ok(Range::interval(low,high));}
        let mid=time[0]+0.5*(time[1]-time[0]);
        if level<depth.min(12)&&time[0]<mid&&mid<time[1]{
            let vm=speed_at(initial,steady,rate,mid,b,c)?;
            let x=displacement_at(origin,initial,steady,rate,mid,b,c)?;
            if vm.defined&&x.defined{
                low=low.min(x.low);high=high.max(x.high);
                // Only one possible reversal under fixed passive drag.
                // Slices whose endpoint speeds share a sign are bounded
                // by their already retained position endpoints.
                if (vm.low>=0.&&v_first.low>=0.)||(vm.high<=0.&&v_first.high<=0.){
                    time[0]=mid;first=x;v_first=vm;continue;
                }
                if (vm.low>=0.&&v_last.low>=0.)||(vm.high<=0.&&v_last.high<=0.){
                    time[1]=mid;last=x;v_last=vm;continue;
                }
            }
        }
        let span=e(time[1]).sub(e(time[0]));
        let live=first.add(speeds.mul(Range::interval(0.,span.high)));
        let reverse=last.sub(speeds.mul(Range::interval(0.,span.high)));
        if !span.defined||!live.defined||!reverse.defined{return Err("E_NUMERIC: bounded actual interior tracer reversal".into());}
        let cross=Range::interval(live.low.max(reverse.low),live.high.min(reverse.high));
        if !cross.defined{return Err("E_NUMERIC: inconsistent independent tracer sweep enclosures".into());}
        return Ok(Range::interval(low.min(cross.low),high.max(cross.high)));
    }
    Err("E_LIMIT: actual tracer wet corridor sweep".into())
}

#[derive(Clone,Copy)]
pub(super) struct State{pub displacement:f64,pub velocity:f64}
impl State{
    pub(super) fn wire(self)->Value{json!({"signedDisplacementMetres":self.displacement,"velocityMetresPerSecond":self.velocity})}
    pub(super) fn read(record:&Value)->Result<Self>{Ok(Self{displacement:real(&record["signedDisplacementMetres"])?,
        velocity:real(&record["velocityMetresPerSecond"])?})}
    pub(super) fn rotor_wire(self)->Value{
        json!({"angularPositionRadians":self.displacement,"angularSpeedRadiansPerSecond":self.velocity})
    }
    pub(super) fn read_rotor(record:&Value)->Result<Self>{
        if record.as_object().is_none_or(|v|v.len()!=2){return Err("E_BINDING: exact mounted rotor state schema".into());}
        Ok(Self{displacement:real(&record["angularPositionRadians"])?,velocity:real(&record["angularSpeedRadiansPerSecond"])?})
    }
}
/// The private native stage adapter supplies this borrowed recovery
/// witness only after validating the exact original frontier. It is
/// deliberately not decoded from any authored animation source field.
pub(super) struct Resume<'a>{
    pub name:&'a str,pub state:State,pub original_coordinates:&'a [Value],
}
pub(super) struct Plan<'a>{
    pub name:&'a str,pub cell:usize,pub lane:usize,pub world_axis:usize,pub entry:State,
    pub coordinates:Vec<(usize,f64)>,
    pub lower:[f64;3],pub upper:[f64;3],pub residence:[f64;2],
    pair:Option<pair::Support>,
    displacement:Option<displacement::Proof>,
    yaw:Option<displacement::Yaw>,
    pub(super) rotor:Option<rotor::Rotor>,
    pub(super) cross:Option<cross::Cross>,
    mass:f64,density:f64,drag:f64,maximum_residual:f64,maximum_energy:f64,maximum_position:f64,minimum_submersion:f64,residence_depth:usize,
}
impl<'a> Plan<'a>{
    pub(super) fn read(input:&'a Value,program:&Value,axis:usize,bindings:&[Value],positions:&[f64],velocity:&[f64],
        resume:Option<Resume<'_>>,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let record=&input["channel"]["immersedParticle"];
        if record.is_null(){
            if resume.is_some(){return Err("E_BINDING: unauthored immersed particle frontier".into());}
            return Ok(None);
        }
        Self::read_record(input,program,record,axis,bindings,positions,velocity,resume,false,b,c).map(Some)
    }
    pub(super) fn read_record(input:&'a Value,program:&Value,record:&'a Value,axis:usize,bindings:&[Value],positions:&[f64],
        velocity:&[f64],resume:Option<Resume<'_>>,fleet:bool,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let policy=&program["fluid"]["immersedParticlePolicy"];
        if policy["schema"]!="asterion.native-two-way-immersed-tracer-policy/1"||input["periodic"]!=false||
            input["channel"]["grid"].is_null()||record["schema"]!="asterion.native-two-way-immersed-tracer/1"||
            input["channel"]["momentumVerification"].is_null()||input["channel"]["energyVerification"].is_null(){
            return Err("E_SCOPE: signed immersed tracer needs a nonperiodic grid and independent liquid balance policies".into());
        }
        let name=record["component"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual native immersed particle component")?;
        if input["channel"]["component"]==name{return Err("E_BINDING: distinct original immersed particle and liquid surfaces".into());}
        let world_axis=size(&record["worldAxis"])?;
        let lane=(0..3).filter(|k|*k!=axis).position(|k|k==world_axis)
            .ok_or("E_SCOPE: actual submerged tracer mode is horizontal")?;
        let mass=real(&record["massKg"])?;
        let density=real(&record["liquidDensityKgPerCubicMetre"])?;
        let drag=real(&record["dragKgPerSecond"])?;
        let maximum_residual=real(&policy["maximumExchangeMomentumResidualNewtonSeconds"])?;
        let maximum_energy=real(&policy["maximumExchangeEnergyResidualJoules"])?;
        let maximum_position=real(&policy["maximumExchangePositionResidualMetres"])?;
        let minimum_submersion=real(&record["minimumSubmersionMetres"])?;
        let prescribed=&record["residentDisplacedSolid"]["prescribedCrossColumn"];
        let reciprocal=&record["residentDisplacedSolid"]["reciprocalCrossColumn"];
        if !prescribed.is_null()&&!reciprocal.is_null(){return Err("E_BINDING: a solid cannot combine prescribed and reciprocal lane motion".into());}
        let dynamic=!reciprocal.is_null();
        let cross_record=if dynamic{reciprocal}else{prescribed};
        let cross_requested=!cross_record.is_null();
        let pressure_requested=!reciprocal["hydrostaticPressureRecovery"].is_null();
        let rotor_record=&record["anchoredRotor"];
        let rotary=!rotor_record.is_null();
        if rotary&&(!record["residentDisplacedSolid"].is_null()||!record["adjacentWetSupport"].is_null()||
            !input["channel"]["movingBottomCoupling"].is_null()||!input["channel"]["grid"]["stationaryBaffles"].is_null()||
            input["collisionGeometry"]["surfacePhysics"][name]["domain"]!="surface"){
            return Err("E_SCOPE: reduced mounted rotor needs one stationary unbaffled support without another load or volume law".into());
        }
        if mass<=0.||density<=0.||(if !prescribed.is_null(){drag!=0.}else{drag<0.||drag==0.&&!pressure_requested})||minimum_submersion<=0.||maximum_residual<=0.||maximum_energy<=0.||maximum_position<=0.||
            drag>real(&policy["maximumDragKgPerSecond"])?{
            return Err("E_SCOPE: actual positive bounded mass, density, coupling and independent residual grants".into());
        }
        let pair=if let Some(spec)=record.get("adjacentWetSupport"){
            if policy["allowAdjacentWetSupport"]!=true{
                return Err("E_SCOPE: signed adjacent liquid sampling policy does not grant crossing drag support".into());
            }
            Some(pair::Support::read(spec,size(&record["cell"])?,size(&program["fluid"]["maximumCells"])?,b,c)?)
        }else{None};
        let baseline=resume.as_ref().map(|row|row.original_coordinates);
        if resume.as_ref().is_some_and(|row|row.name!=name||row.original_coordinates.len()!=positions.len()){
            return Err("E_BINDING: exact authenticated immersed tracer source identity and coordinate domain".into());
        }
        let yaw_record=&record["residentDisplacedSolid"]["prescribedYaw"];
        let yaw_requested=!yaw_record.is_null();
        let mut lower=[f64::INFINITY;3];let mut upper=[f64::NEG_INFINITY;3];
        let mut coordinates=Vec::new();let mut vertices=std::collections::BTreeMap::<usize,u8>::new();
        let mut initial_speed=None;
        let mut entry=resume.map_or(State{displacement:0.,velocity:0.},|row|row.state);
        for (i,binding) in bindings.iter().enumerate(){
            b.charge(32,c)?;
            if binding["id"]!=name{continue;}
            if binding["kind"]!="component"||binding["frame"]!="world"||binding["unit"]!="m"{
                return Err("E_BINDING: actual world-metre rigid immersed tracer vertex".into());
            }
            let k=size(&binding["axis"])?;
            if k>=3{return Err("E_BINDING: actual submerged tracer coordinate axis".into());}
            let point=if let Some(source)=baseline{real(&source[i])?}else{positions[i]};
            lower[k]=lower[k].min(point);upper[k]=upper[k].max(point);
            b.reserve(144)?;
            let found=vertices.entry(size(&binding["vertex"])?).or_default();
            if *found&(1<<k)!=0{return Err("E_BINDING: duplicate immersed tracer native axis".into());}
            *found|=1<<k;
            if rotary{continue;}
            if k==world_axis{
                if baseline.is_none()&&initial_speed.replace(velocity[i]).is_some_and(|v|v!=velocity[i]){
                    return Err("E_BINDING: each admitted immersed tracer vertex must have the same rigid velocity".into());
                }
                if !(yaw_requested&&baseline.is_some())&&point+entry.displacement!=positions[i]{
                    return Err("E_BINDING: resumed native immersed tracer pose differs from the original measured offset".into());
                }
                coordinates.push((i,point));
            }else if !(yaw_requested&&baseline.is_some()&&k!=axis)&&(point!=positions[i]||velocity[i]!=0.){
                return Err("E_SCOPE: other immersed tracer axes remain fixed under this actual drag law".into());
            }
        }
        if baseline.is_none(){entry.velocity=initial_speed.unwrap_or(0.);}
        if vertices.is_empty()||vertices.values().any(|&v|v!=7){
            return Err("E_BINDING: complete rigid immersed tracer XYZ surface incidence".into());
        }
        let cell=size(&record["cell"])?;
        let displacement=if !record["residentDisplacedSolid"].is_null(){
            Some(displacement::Proof::read(&record["residentDisplacedSolid"],policy,input,name,cell,bindings,positions,baseline,
                &record["adjacentWetSupport"],b,c)?)
        }else{None};
        let yaw=if yaw_requested{
            let proof=displacement::Yaw::read(yaw_record,policy,input,name,axis,bindings,positions,baseline,b,c)?;
            proof.extend_envelope(&mut lower,&mut upper)?;
            if baseline.is_some(){
                b.with_live_scope(|b|{
                    b.reserve(bytes(positions.len(),16)?)?;
                    b.charge(bytes(positions.len(),2)?,c)?;
                    let mut expected=positions.to_vec();
                    proof.project(&input["times"][0],world_axis,entry.displacement,&mut expected,b,c)?;
                    if expected.as_slice()!=positions{return Err("E_BINDING: recovered displaced solid pose differs from the original rigid yaw law".into());}
                    Ok(())
                })?;
            }
            Some(proof)
        }else{None};
        let rotor=if rotary{
            let proof=rotor::Rotor::read(rotor_record,policy,axis,world_axis,name,bindings,positions,velocity,baseline,b,c)?;
            if baseline.is_none(){entry=proof.entry();}
            proof.check_state(entry)?;
            proof.extend_envelope(&mut lower,&mut upper)?;
            if baseline.is_some(){
                b.with_live_scope(|b|{
                    b.reserve(bytes(positions.len(),16)?)?;
                    b.charge(bytes(positions.len(),2)?,c)?;
                    let mut expected=positions.to_vec();
                    proof.project(entry,&mut expected,b,c)?;
                    if expected.as_slice()!=positions{return Err("E_BINDING: recovered mounted rotor pose differs from the original rigid projection".into());}
                    Ok(())
                })?;
            }
            Some(proof)
        }else{None};
        let cross=if cross_requested{
            if yaw.is_some()||pair.is_some(){return Err("E_SCOPE: original cross-column solid cannot combine yaw and tracer drag authority".into());}
            let cross=cross::Cross::read(cross_record,policy,input,name,world_axis,axis,minimum_submersion,upper,lower,dynamic,fleet,b,c)?;
            if dynamic{cross.check_state(entry)?;}
            else{
                let expected=cross.key_state(&input["times"][0])?;
                if expected.displacement!=entry.displacement||expected.velocity!=entry.velocity{
                    return Err("E_BINDING: recovered immersed-solid pose/velocity differs from prescribed original native clock".into());
                }
            }
            Some(cross)
        }else{None};
        Ok(Self{name,cell:size(&record["cell"])?,lane,world_axis,entry,coordinates,lower,upper,
            residence:[f64::NEG_INFINITY,f64::INFINITY],pair,displacement,yaw,rotor,cross,mass,density,drag,maximum_residual,maximum_energy,maximum_position,minimum_submersion,
            residence_depth:size(&program["continuous"]["maximumDepth"])?})
    }

    pub(super) fn locate(&mut self,grid:&Value,origin:[f64;2],spacing:[f64;2],axes:[usize;2],b:&mut Budget,c:&AtomicBool)->Result<()>{
        let columns=size(&grid["columns"])?;let rows=size(&grid["rows"])?;
        if columns==0||self.cell/columns>=rows{return Err("E_BINDING: signed original immersed tracer grid cell".into());}
        let count=[self.cell%columns,self.cell/columns];
        if let Some(cross)=self.cross.as_mut(){
            cross.locate(self.cell,origin,spacing,axes,[columns,rows],self.lower,self.upper,b,c)?;
            self.residence=cross.bounds();
            if self.entry.displacement<=self.residence[0]||self.entry.displacement>=self.residence[1]{
                return Err("E_EVIDENCE: actual prescribed body starts outside its enrolled hydraulic lane".into());
            }
            return Ok(());
        }
        if let Some(pair)=self.pair.as_mut(){pair.locate(grid,origin,spacing,axes,[columns,rows],self.lane,self.lower,self.upper,b,c)?;}
        for i in 0..2{
            let world=axes[i];let spacing=Range::exact(spacing[i]);
            let center=Range::exact(origin[i]).add(Range::exact(count[i]as f64).mul(spacing));
            let pad=spacing.mul(Range::exact(0.5));
            let low=center.sub(pad).sub(Range::exact(self.lower[world]));
            let high=center.add(pad).sub(Range::exact(self.upper[world]));
            if !low.defined||!high.defined||low.high>=high.low{
                return Err("E_EVIDENCE: original immersed tracer cannot fit its actual resident cell".into());
            }
            if i==self.lane{
                self.residence=if let Some(pair)=&self.pair{pair.residence}else{[low.high,high.low]};
            }
            else if low.high>=0.||high.low<=0.{
                return Err("E_EVIDENCE: actual immersed tracer width leaves its resident cell".into());
            }
        }
        if let Some(displacement)=self.displacement.as_mut(){displacement.locate(origin,spacing,axes,count,b,c)?;}
        let at=if self.rotor.is_some(){0.}else{self.entry.displacement};
        if at<=self.residence[0]||at>=self.residence[1]{
            return Err("E_EVIDENCE: actual immersed tracer starts outside its signed cell clearance".into());
        }
        Ok(())
    }

    pub(super) fn project(&self,state:State,time:&Value,values:&mut [f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
        if let Some(rotor)=&self.rotor{return rotor.project(state,values,b,c);}
        if let Some(yaw)=&self.yaw{return yaw.project(time,self.world_axis,state.displacement,values,b,c);}
        for &(ordinal,source) in &self.coordinates{
            b.charge(16,c)?;
            let at=source+state.displacement;
            if !at.is_finite(){return Err("E_NUMERIC: actual immersed tracer world vertex".into());}
            *values.get_mut(ordinal).ok_or("E_BINDING: actual immersed tracer visible coordinate")?=at;
        }
        Ok(())
    }

    pub(super) fn encode(&self,state:State)->Value{
        if self.rotor.is_some(){state.rotor_wire()}else{state.wire()}
    }
    pub(super) fn decode(&self,v:&Value)->Result<State>{
        if self.rotor.is_some(){State::read_rotor(v)}else{State::read(v)}
    }
    pub(super) fn rotor_playback_model(&self,area:f64)->Option<Value>{
        self.rotor.as_ref().map(|r|r.playback_model(self.name,area,self.density,self.drag))
    }
    pub(super) fn spin(&self,before:State,cells:&mut [[f64;4]],old:&[[f64;4]],bed:&[f64],
        vertical:usize,area:f64,dt:f64,b:&mut Budget,c:&AtomicBool)->Result<(State,rotor::Observation)>{
        let r=self.rotor.as_ref().ok_or("E_BINDING: original mounted immersed rotor")?;
        let q=cells.get_mut(self.cell).ok_or("E_BINDING: actual mounted rotor wet support cell")?;
        let depth=q[0].min(old.get(self.cell).ok_or("E_BINDING: earlier native mounted rotor liquid stage")?[0]);
        let floor=Range::exact(*bed.get(self.cell).ok_or("E_BINDING: actual mounted rotor bed")?);
        self.verify_clearance(floor.add(Range::exact(depth)),floor,vertical)?;
        let axis=if self.lane==0{1}else{3};
        let (end,next,proof)=r.solve(before,q[axis],q[0],self.density,area,self.drag,dt,self.residence_depth,b,c)?;
        q[axis]=next;
        Ok((end,proof))
    }
    pub(super) fn has_distributed_support(&self)->bool{self.pair.is_some()}
    pub(super) fn has_displaced_solid(&self)->bool{self.displacement.is_some()}
    pub(super) fn hydraulic_bed(&self,bed:&mut [f64])->Result<()>{
        if self.cross.is_some(){return Ok(());}
        if let Some(volume)=&self.displacement{
            let original=bed.get_mut(self.cell).ok_or("E_BINDING: original solid resident hydraulic cell")?;
            *original=volume.represented_bed(*original)?;
        }
        Ok(())
    }
    pub(super) fn displacement_receipt(&self)->Result<Value>{
        let mut receipt=if self.cross.is_some(){self.displacement.as_ref().ok_or("E_BINDING: actual independently clipped original solid authority")?.cross_receipt()}
            else{self.displacement.as_ref().map(displacement::Proof::receipt).transpose()?.unwrap_or(Value::Null)};
        if let Some(yaw)=&self.yaw{receipt["prescribedYaw"]=yaw.receipt();}
        Ok(receipt)
    }
    pub(super) fn cross_pressure(&self,previous:State,next:State,water:&[[f64;4]],bed:&[f64],gravity:f64,
        ledger:&mut cross::Ledger,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
        let cross=self.cross.as_ref().ok_or("E_BINDING: actual original prescribed solid actuator")?;
        let (source,volume,error)=self.displacement.as_ref().ok_or("E_BINDING: actual independently verified closed source solid")?.cross_column_authority();
        cross.pressure_split(source,volume,previous,next,water,bed,self.density,gravity,error,ledger,b,c)
    }
    pub(super) fn has_drag(&self)->bool{self.drag>0.}
    pub(super) fn cross_hydrostatic(&self,state:State,water:&[[f64;4]],bed:&[f64],gravity:f64,half_dt:f64,
        ledger:&mut cross::Ledger,b:&mut Budget,c:&AtomicBool)->Result<(State,Vec<f64>)>{
        let route=self.cross.as_ref().ok_or("E_BINDING: actual original hydraulic hull")?;
        let (source,volume,error)=self.displacement.as_ref().ok_or("E_BINDING: original hydrostatic hull geometry")?.cross_column_authority();
        route.hydrostatic_half(source,volume,state,water,bed,self.mass,self.density,gravity,error,half_dt,ledger,b,c)
    }
    pub(super) fn cross_kick(&self,state:State,water:&mut [[f64;4]],half_dt:f64,reverse:bool,
        ledger:&mut cross::Ledger,b:&mut Budget,c:&AtomicBool)->Result<State>{
        let route=self.cross.as_ref().ok_or("E_BINDING: actual original reciprocal hull")?;
        let (source,volume,_)=self.displacement.as_ref().ok_or("E_BINDING: original reciprocal hull geometry")?.cross_column_authority();
        route.kick(source,volume,state,water,if self.lane==0{1}else{3},
            [self.mass,self.density,self.drag,self.maximum_residual,self.maximum_energy],half_dt,reverse,ledger,b,c)
    }
    pub(super) fn cross_initial(&self,water:&[[f64;4]],bed:&[f64],gravity:f64,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
        let cross=self.cross.as_ref().ok_or("E_BINDING: actual prescribed cross-column initial physical bed")?;
        let (source,volume,error)=self.displacement.as_ref().ok_or("E_BINDING: actual original submerged convex shell volume")?.cross_column_authority();
        cross.initial_beds(source,volume,self.entry,water,bed,self.density,gravity,error,b,c)
    }
    pub(super) fn fleet_pressure_columns(&self,state:State,water:&[[f64;4]],bed:&[f64],gravity:f64,half:Option<f64>,
        ledger:&mut cross::Ledger,b:&mut Budget,c:&AtomicBool)->Result<(State,Vec<f64>)>{
        let route=self.cross.as_ref().ok_or("E_BINDING: actual fleet member hydrostatic hull")?;
        let (surface,volume,error)=self.displacement.as_ref().ok_or("E_BINDING: original fleet member solid geometry")?.cross_column_authority();
        if let Some(dt)=half{route.hydrostatic_columns(surface,volume,state,water,bed,self.mass,self.density,gravity,error,dt,ledger,b,c)}
        else{Ok((state,route.pressure_columns(surface,volume,state,state,water,bed,self.density,gravity,error,&mut cross::Ledger::new(),b,c)?))}
    }
    pub(super) fn adjacent_receipt(&self)->Option<Value>{self.pair.as_ref().map(|plan|plan.receipt())}
    pub(super) fn support_cells(&self)->&[usize]{self.pair.as_ref().map_or(std::slice::from_ref(&self.cell),|p|p.cells())}
    pub(super) fn corridor(&self,vertical:usize,displacement:Range)->Result<[Range;2]>{
        let mut out=[Range::exact(0.);2];let mut k=0;
        if vertical>=3{return Err("E_TYPE: actual tracer corridor world axes".into());}
        for axis in 0..3{
            if axis==vertical{continue;}
            let body=Range::interval(self.lower[axis],self.upper[axis]);
            out[k]=if axis==self.world_axis{body.add(displacement)}else{body};
            if !out[k].defined{return Err("E_NUMERIC: valid original immersed body corridor".into());}
            k+=1;
        }
        Ok(out)
    }
    pub(super) fn verify_surface_separation(&self,head:Range,vertical:usize)->Result<()>{
        let clearance=head.sub(Range::exact(self.upper[vertical]));
        if !clearance.defined||clearance.low<self.minimum_submersion{
            return Err("E_EVIDENCE: original direct water surface may intersect actual mounted rotor arc".into());
        }
        Ok(())
    }
    pub(super) fn verify_clearance(&self,head:Range,floor:Range,vertical:usize)->Result<()>{
        let clearance=head.sub(Range::exact(self.upper[vertical]));
        let underside=Range::exact(self.lower[vertical]).sub(floor);
        if !clearance.defined||clearance.low<self.minimum_submersion||!underside.defined||underside.low<=0.{
            return Err("E_EVIDENCE: independently observed native wet corridor cannot clear the moving floor and liquid head".into());
        }
        Ok(())
    }
    pub(super) fn tracer_substep_bound(&self,state:State,liquid_speed:f64,duration:f64)->f64{
        if let Some(cross)=&self.cross{return cross.substep_bound(duration);}
        self.pair.as_ref().map_or(duration,|pair|pair.substep_bound(state.velocity,liquid_speed,duration))
    }
    pub(super) fn exchange_pair(&self,before:State,water:&mut [[f64;4]],old:&[[f64;4]],bed:&[f64],
        vertical:usize,area:f64,dt:f64,b:&mut Budget,c:&AtomicBool)->Result<((State,Range,Range),[usize;2])>{
        self.pair.as_ref().ok_or("E_INVARIANT: actual admitted adjacent wet tracer pair")?
            .exchange(self,before,water,old,bed,vertical,area,dt,b,c)
    }
    pub(super) fn exchange_pair_with_clearance(&self,before:State,water:&mut [[f64;4]],old:&[[f64;4]],bed:&[f64],
        clearance:&dyn Fn(usize,f64,Range,&mut Budget,&AtomicBool)->Result<Option<(Range,Range)>>,
        vertical:usize,area:f64,dt:f64,b:&mut Budget,c:&AtomicBool)->Result<((State,Range,Range),[usize;2])>{
        self.pair.as_ref().ok_or("E_INVARIANT: actual admitted adjacent wet tracer pair")?
            .exchange_with_clearance(self,before,water,old,bed,clearance,vertical,area,dt,b,c)
    }

    pub(super) fn exchange(&self,before:State,cell:&mut [f64;4],old_depth:f64,bed:f64,vertical:usize,area:f64,dt:f64,
        b:&mut Budget,c:&AtomicBool)->Result<(State,Range,Range)>{
        self.exchange_with_clearance(before,cell,old_depth,bed,None,vertical,area,dt,b,c)
    }
    pub(super) fn exchange_with_clearance(&self,before:State,cell:&mut [f64;4],old_depth:f64,bed:f64,
        proof:Option<(Range,Range)>,vertical:usize,area:f64,dt:f64,b:&mut Budget,c:&AtomicBool)->Result<(State,Range,Range)>{
        self.exchange_path(before,cell,old_depth,bed,&|_,_,_,_|Ok(proof),vertical,area,dt,b,c)
    }
    pub(super) fn exchange_path(&self,before:State,cell:&mut [f64;4],old_depth:f64,bed:f64,
        proof:&dyn Fn(f64,Range,&mut Budget,&AtomicBool)->Result<Option<(Range,Range)>>,
        vertical:usize,area:f64,dt:f64,b:&mut Budget,c:&AtomicBool)->Result<(State,Range,Range)>{
        b.charge(384,c)?;
        if cell[0]<=0.{return Err("E_EVIDENCE: actual coupled tracer has no liquid reservoir".into());}
        let axis=if self.lane==0{1}else{3};
        let m=self.density*area*cell[0];
        let u=cell[axis]/cell[0];let v=before.velocity;
        let total=m+self.mass;
        let rate=self.drag*(1./m+1./self.mass);
        let x=rate*dt;
        if ![m,total,rate,x,u].iter().all(|v|v.is_finite())||m<=0.||rate<=0.||x<=0.{
            return Err("E_NUMERIC: finite actual immersed drag and time".into());
        }
        let attenuation= -libm::expm1(-x);
        let change=m*(self.mass/total)*(u-v)*attenuation;
        let prior_discharge=cell[axis];
        let next_discharge=cell[axis]-change/(self.density*area);
        let new_velocity=v+change/self.mass;
        let mean=(m*u+self.mass*v)/total;
        let drift=(mean*dt)+(v-mean)*(attenuation/rate);
        let updated=State{displacement:before.displacement+drift,velocity:new_velocity};
        if updated.displacement<=self.residence[0]||updated.displacement>=self.residence[1]||
            ![updated.velocity,updated.displacement,next_discharge].iter().all(|v|v.is_finite()){
            return Err("E_EVIDENCE: actual native tracer trajectory exits its independently admitted submerged cell".into());
        }
        let s=Range::exact;
        let water_mass=s(self.density).mul(s(area)).mul(s(cell[0]));
        let native_rate=s(self.drag).mul(s(1.).div(water_mass).add(s(1.).div(s(self.mass))));
        let decayed=interval::exp_range(native_rate.mul(s(dt)).neg(),b,c)?;
        let u_before=s(prior_discharge).div(s(cell[0]));let u_after=s(next_discharge).div(s(cell[0]));
        let independent_mean=water_mass.mul(u_before).add(s(self.mass).mul(s(v))).div(water_mass.add(s(self.mass)));
        // Fast convex velocity hull for ordinary well-inside motion. Near a
        // boundary, independently refine the actual monotone exponential
        // speed and its possible interior reversal instead of rejecting an
        // overly large hull or certifying only the visible endpoint chord.
        let range=s(before.displacement).add(Range::interval(u_before.low.min(v).min(0.),u_before.high.max(v).max(0.)).mul(s(dt)));
        if !u_before.defined||!range.defined||range.low<=self.residence[0]||range.high>=self.residence[1]{
            certify_residence(self.residence,s(before.displacement),s(v),independent_mean,native_rate,dt,self.residence_depth,b,c)?;
        }
        let expected_position=displacement_at(s(before.displacement),s(v),independent_mean,native_rate,dt,b,c)?;
        let bounds=swept_displacement(s(before.displacement),s(v),independent_mean,native_rate,dt,self.residence_depth,b,c)?;
        let swept=Range::interval(bounds.low.min(updated.displacement),bounds.high.max(updated.displacement));
        if let Some(solid)=self.displacement.as_ref().filter(|_|self.yaw.is_none()){
            solid.verify_swept_volume(self.world_axis,swept,b,c)?;
        }
        let depth=old_depth.min(cell[0]);
        let (head,floor)=if let Some(observed)=proof(depth,swept,b,c)?{observed}
            else if let Some(solid)=&self.displacement{(solid.physical_head(depth)?,s(solid.datum()))}
            else{(s(bed).add(s(depth)),s(bed))};
        self.verify_clearance(head,floor,vertical)?;
        let position_defect=s(updated.displacement).sub(expected_position);
        if !position_defect.defined||position_defect.low< -self.maximum_position||position_defect.high>self.maximum_position{
            return Err("E_EVIDENCE: independent immersed tracer drift from original coupled law".into());
        }
        let initial_relative=u_before.sub(s(v));
        let final_relative=u_after.sub(s(new_velocity));
        let water_impulse=water_mass.mul(u_after.sub(u_before));
        let solid_impulse=s(self.mass).mul(s(new_velocity).sub(s(v)));
        let momentum=water_impulse.add(solid_impulse);
        let law=final_relative.sub(initial_relative.mul(decayed)).mul(water_mass);
        if [momentum,law].into_iter().any(|r|!r.defined||r.low< -self.maximum_residual||r.high>self.maximum_residual){
            return Err("E_EVIDENCE: actual liquid and immersed body momentum exchange disagrees with the separate physical observer".into());
        }
        let energy_after=water_mass.mul(u_after.square()).add(s(self.mass).mul(s(new_velocity).square())).mul(s(0.5));
        let energy_before=water_mass.mul(u_before.square()).add(s(self.mass).mul(s(v).square())).mul(s(0.5));
        let observed=energy_before.sub(energy_after);
        let reduced=water_mass.mul(s(self.mass).div(water_mass.add(s(self.mass))));
        let expected=s(0.5).mul(reduced).mul(initial_relative.square()).mul(s(1.).sub(decayed.square()));
        let defect=observed.sub(expected);
        if !defect.defined||observed.low< -self.maximum_energy||defect.low< -self.maximum_energy||defect.high>self.maximum_energy{
            return Err("E_EVIDENCE: independently observed actual immersed drag is not energy dissipating".into());
        }
        cell[axis]=next_discharge;
        Ok((updated,solid_impulse,observed))
    }
}


#[cfg(test)]
mod reversal_fixture{
    use super::*;
    #[test]
    fn continuous_residence_distinguishes_reversal_from_safe_endpoint_chord(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<21);
        let s=Range::exact;
        // v(t) = -0.5 + 1.5 exp(-4t), peaks in displacement
        // near t=ln(3)/4 at ~0.1127 m; endpoints stay below 0.1 m.
        assert!(certify_residence([-0.2,0.12],s(0.),s(1.),s(-0.5),s(4.),1.,24,&mut b,&c).is_ok());
        assert!(certify_residence([-0.2,0.10],s(0.),s(1.),s(-0.5),s(4.),1.,24,&mut b,&c).is_err());
        let actual=swept_displacement(s(0.),s(1.),s(-0.5),s(4.),1.,20,&mut b,&c).unwrap();
        let maximum=0.25-0.125*3f64.ln();
        assert!(actual.low<=0.&&actual.high>=maximum&&actual.high<0.12);
        let weak=mean_relaxation(s(1e-14),1.,&mut b,&c).unwrap();
        assert!(weak.defined&&weak.low>0.99999999999999&&weak.high<1.);
    }
}
