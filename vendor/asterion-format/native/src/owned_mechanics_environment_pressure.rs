//! Bounded, signed small-signal 3D compressible environment for E04.
//! Real staggered intercell volume flux propagates pressure; passive
//! boundary impedance and moving original full-face diaphragms exchange
//! independently conserved perturbation energy. This is not a nonlinear
//! gas, shock, combustion or turbulence model.
use super::{bytes,cycle,interval::{self,Range},real,size,Budget,Result};
use crate::operative::contracts::Rational;
use num_bigint::BigUint;
use serde_json::{json,Value};
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};
#[path="owned_mechanics_environment_impedance.rs"]mod impedance;
#[path="owned_mechanics_environment_continuity.rs"]mod continuity;
#[path="owned_mechanics_environment_panel.rs"]mod original_panel;
use continuity::{Circuits,Transport};
#[path="owned_mechanics_environment_wide_plate.rs"]mod wide_plate;
use wide_plate::Patch;
#[path="owned_mechanics_environment_initial_phase.rs"]mod initial_phase;
pub(super) const SCHEMA:&str="asterion.native-small-signal-environment-pressure/1";
const FRONTIER:&str="asterion.native-liquid-window-frontier/2";
fn e(x:f64)->Range{Range::exact(x)}
fn abs(x:Range)->f64{if x.defined{x.low.abs().max(x.high.abs())}else{f64::INFINITY}}
fn inside(r:Range,x:f64)->bool{r.defined&&r.low>= -x&&r.high<=x}
fn row(r:Range)->[f64;2]{[r.low,r.high]}
fn nonnegative_enclosure(r:Range)->Range{
    if r.defined{Range::interval(r.low.max(0.),r.high)}else{r}
}
fn array(v:&Value)->Result<&[Value]>{super::array(v)}
fn vec3(v:&Value)->Result<[f64;3]>{let r=array(v)?;if r.len()!=3{return Err("E_BINDING: actual pressure raster XYZ extent".into());}Ok([real(&r[0])?,real(&r[1])?,real(&r[2])?])}
fn positive(v:&Value)->Result<f64>{let x=real(v)?;if x<=0.{return Err("E_SCOPE: actual positive pressure-field coefficient".into());}Ok(x)}
#[derive(Clone,Copy)]struct Cell{rho:f64,bulk:f64,c:f64}
#[derive(Clone,Copy)]struct Face{a:usize,z:usize,axis:usize,area:f64,length:f64,rho:f64,screen:Option<usize>}
struct Boundary{cell:usize,area:f64}
struct Port{cell:usize,flow:Vec<f64>}
struct Panel<'a>{
    component:&'a str,cell:usize,peer:Option<usize>,axis:usize,orientation:f64,area:f64,full_area:f64,mass:f64,spring:f64,loss:f64,travel:f64,
    coords:Vec<usize>,membrane:Option<Membrane<'a>>,wide:Vec<Patch>,celerity:f64,
}
impl Panel<'_>{
    fn patches(&self)->impl Iterator<Item=Patch>+'_{
        self.wide.is_empty().then_some(Patch{cell:self.cell,peer:self.peer,area:self.area})
            .into_iter().chain(self.wide.iter().copied())
    }
}
const MEMBRANE:&str="asterion.native-original-tensioned-pressure-membrane/1";
#[derive(Clone,Copy)]struct MembraneMaterial<'a>{id:&'a str,source:&'a str,areal_mass:f64,tension:f64,areal_damping:f64}
struct Membrane<'a>{material:MembraneMaterial<'a>,area_square:f64,gradient_square:f64}
fn membrane_materials<'a>(policy:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<&'a str,MembraneMaterial<'a>>>{
    if policy["schema"]!=MEMBRANE{return Err("E_PERMISSION: actual signed tensioned pressure membrane material authority".into());}
    let mut roster=BTreeMap::new();let source=array(&policy["materials"])?;
    if source.is_empty()||source.len()>size(&policy["maximumMaterials"])?{
        return Err("E_LIMIT: original tensioned membrane authorizations".into());
    }
    for v in source{
        b.charge(170,c)?;b.reserve(196)?;
        let id=v["id"].as_str().filter(|r|!r.is_empty()).ok_or("E_BINDING: original membrane material identity")?;
        let source=v["measurementSha256"].as_str()
            .filter(|s|s.len()==64&&s.bytes().all(|x|x.is_ascii_digit()||(b'a'..=b'f').contains(&x)))
            .ok_or("E_EVIDENCE: exact signed original membrane material measurement pin")?;
        let areal_mass=positive(&v["arealMassKgPerSquareMetre"])?;
        let tension=positive(&v["prestressNewtonsPerMetre"])?;
        let areal_damping=real(&v["arealDampingNewtonSecondsPerCubicMetre"])?;
        if v.as_object().is_none_or(|r|r.len()!=5)||areal_damping<0.||roster.insert(id,MembraneMaterial{id,source,areal_mass,tension,areal_damping}).is_some(){
            return Err("E_BINDING: exact unique passive original membrane material calibration".into());
        }
    }
    Ok(roster)
}
struct Limits{max_steps:usize,step:f64,fraction:f64,mach:f64,residual:f64,cumulative:f64,law_error:f64}
const REPLAY:&str="asterion.native-acoustic-diaphragm-midpoint-replay/1";
struct Replay{max_segments:usize,position:f64,speed:f64}
struct Plan<'a>{
    cells:Vec<Cell>,faces:Vec<Face>,outlets:Vec<Boundary>,panels:Vec<Panel<'a>>,sources:Vec<Port>,
    screens:Vec<impedance::Screen<'a>>,circuits:Circuits,volume:f64,limits:Limits,replay:Option<Replay>,times:&'a[Value],collision:&'a Value,rest:Vec<f64>,initial:State,initial_motion:Value,
}
impl Replay{
    fn read(trajectory:&Value,auth:&Value)->Result<Option<Self>>{
        match trajectory["interpolation"].as_str(){
            Some("linear")=>Ok(None),
            Some("cubic-hermite") if auth["schema"]==REPLAY=>{
                let max_segments=size(&auth["maximumSegments"])?;
                if max_segments==0{return Err("E_LIMIT: actual signed acoustic replay segment capacity".into());}
                Ok(Some(Self{max_segments,position:positive(&auth["maximumMidpointPositionDefectMetres"])?,
                    speed:positive(&auth["maximumMidpointSpeedDefectMetresPerSecond"])?}))
            }
            _=>Err("E_SCOPE: actual linear display keys or independently bounded signed diaphragm midpoint replay".into()),
        }
    }
}
fn partition(first:Rational,last:Rational,i:usize,n:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(15,c)?;
    if i==0||i==n{return Ok(json!(if i==0{first}else{last}));}
    // All operands are bounded to the existing rational key domain and the
    // signed substep count. Intermediate products may exceed 128 bits even
    // when the reduced result requires only a few bits.
    b.with_live_scope(|b|{
        b.reserve(1024)?;
        let na=BigUint::from(u64::try_from(first.numerator)?);
        let nz=BigUint::from(u64::try_from(last.numerator)?);
        let da=BigUint::from(first.denominator);let dz=BigUint::from(last.denominator);
        let num=na*&dz*BigUint::from(n-i)+nz*&da*BigUint::from(i);
        let den=da*dz*BigUint::from(n);
        let mut x=num.clone();let mut y=den.clone();
        while y!=BigUint::default(){b.charge(24,c)?;let r=&x%&y;x=y;y=r;}
        let (a,z)=(num/&x,den/x);
        if a.bits()>63||z.bits()>64{return Err("E_CLOCK: actual acoustic half-key cannot use the native rational clock wire".into());}
        Ok(json!(Rational::new(a.to_u64_digits().first().copied().unwrap_or_default() as i64,
            z.to_u64_digits().first().copied().ok_or("E_CLOCK: acoustic half-key denominator")?)?))
    })
}
struct State{press:Vec<f64>,speed:Vec<f64>,panels:Vec<[f64;2]>}
impl State{
    fn wire(&self)->Value{json!({"cellPressurePascals":self.press,"interiorFaceVelocityMetresPerSecond":self.speed,"panelDisplacementsAndVelocities":self.panels})}
    fn read(v:&Value,p:&Plan<'_>,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        if v.as_object().is_none_or(|r|r.len()!=3){return Err("E_BINDING: exact authenticated environmental pressure phase shape".into());}
        let mut s=Self{press:super::super::vector(&v["cellPressurePascals"],p.cells.len(),b)?,
            speed:super::super::vector(&v["interiorFaceVelocityMetresPerSecond"],p.faces.len(),b)?,panels:Vec::new()};
        let source=array(&v["panelDisplacementsAndVelocities"])?;
        if source.len()!=p.panels.len(){return Err("E_BINDING: complete original diaphragm phase population".into());}
        b.reserve(bytes(source.len(),32)?)?;s.panels.try_reserve_exact(source.len())?;
        for phase in source{
            b.charge(48,c)?;let x=array(phase)?;
            if x.len()!=2{return Err("E_BINDING: recovered diaphragm displacement and velocity".into());}
            s.panels.push([real(&x[0])?,real(&x[1])?]);
        }
        p.check(&s,b,c)?;
        Ok(s)
    }
}
#[derive(Clone,Copy)]struct Ledger{source:Range,loss:Range,screen_loss:Range,route:f64,count:usize,absolute:Range}
impl Ledger{
    fn empty()->Self{Self{source:e(0.),loss:e(0.),screen_loss:e(0.),absolute:e(0.),route:0.,count:0}}
    fn observed(&mut self,delta:Range,source:Range,loss:Range,limits:&Limits)->Result<()>{
        // Each caller supplies only a passive coefficient times squared
        // measured velocity/pressure. Directed multiplication around zero
        // may otherwise put -minSubnormal in a recoverably nonnegative loss.
        let loss=nonnegative_enclosure(loss);
        let error=delta.sub(source).add(loss);
        self.route=self.route.max(abs(error));self.absolute=self.absolute.add(e(abs(error)));
        self.source=self.source.add(source);self.loss=self.loss.add(loss);
        if !inside(error,limits.residual)||!self.source.defined||!self.loss.defined||!self.absolute.defined||self.absolute.high>limits.cumulative{
            return Err("E_EVIDENCE: actual pressure-field perturbation energy or diaphragm/source work violates signed local or aggregate conservation".into());
        }
        Ok(())
    }
    fn wire(self,p:&Plan<'_>)->Value{let mut out=json!({"schema":"asterion.independent-environment-pressure-energy/1",
        "observedSubsteps":self.count,"signedVolumeFlowSourceWorkJoules":row(self.source),"passiveAbsorptionAndPanelDampingLossJoules":row(self.loss),
        "absoluteEnergyResidualJoules":row(self.absolute),"maximumObservedLocalResidualJoules":self.route,
        "maximumAllowedLocalResidualJoules":p.limits.residual,"maximumAllowedCumulativeResidualJoules":p.limits.cumulative,
        "nonlinearGasOrVelocityFieldClaimed":false});
        if !p.screens.is_empty(){out["includedAcousticScreenLossJoules"]=json!(row(self.screen_loss));}
        out
    }
    fn read(v:&Value,p:&Plan<'_>)->Result<Self>{
        let interval=|k:&str|->Result<Range>{let a=array(&v[k])?;
            if a.len()!=2{return Err("E_BINDING: actual retained compact environmental work interval".into());}
            let r=Range::interval(real(&a[0])?,real(&a[1])?);
            if !r.defined{return Err("E_EVIDENCE: retained pressure work interval invalid".into());}Ok(r)};
        let screen_loss=if p.screens.is_empty(){
            if !v["includedAcousticScreenLossJoules"].is_null(){return Err("E_BINDING: acoustic material loss without an original admitted screen".into());}
            e(0.)
        }else{interval("includedAcousticScreenLossJoules")?};
        let s=Self{source:interval("signedVolumeFlowSourceWorkJoules")?,loss:interval("passiveAbsorptionAndPanelDampingLossJoules")?,screen_loss,
            absolute:interval("absoluteEnergyResidualJoules")?,route:real(&v["maximumObservedLocalResidualJoules"])?,
            count:size(&v["observedSubsteps"])?};
        if v["schema"]!="asterion.independent-environment-pressure-energy/1"||v["nonlinearGasOrVelocityFieldClaimed"]!=false||
            real(&v["maximumAllowedLocalResidualJoules"])?!=p.limits.residual||
            real(&v["maximumAllowedCumulativeResidualJoules"])?!=p.limits.cumulative||s.loss.low<0.||s.absolute.low<0.||
            s.screen_loss.low<0.||s.screen_loss.high>s.loss.high||
            s.absolute.high>p.limits.cumulative||s.route<0.||s.route>p.limits.residual||s.count>p.limits.max_steps{
            return Err("E_BINDING: original environmental pressure numerical authority changed at recovery".into());
        }
        Ok(s)
    }
}
fn index(dim:[usize;3],xyz:[usize;3])->usize{(xyz[2]*dim[1]+xyz[1])*dim[0]+xyz[0]}
fn coords(dim:[usize;3],at:usize)->[usize;3]{[at%dim[0],at/dim[0]%dim[1],at/dim[0]/dim[1]]}
fn sides(v:&Value,dimensions:[usize;3],n:usize)->Result<(usize,usize,bool)>{
    let i=size(&v["cell"])?;let k=size(&v["axis"])?;
    let upper=match v["side"].as_str(){Some("upper")=>true,Some("lower")=>false,_=>return Err("E_TYPE: actual pressure domain side incidence".into())};
    if i>=n||k>=3||(if upper{coords(dimensions,i)[k]+1!=dimensions[k]}else{coords(dimensions,i)[k]!=0}){
        return Err("E_BINDING: original environment boundary is not an actual exterior grid face".into());
    }
    Ok((i,k,upper))
}
fn interior_peer(dim:[usize;3],n:usize,lower:usize,axis:usize)->Result<usize>{
    if lower>=n||axis>=3{return Err("E_BINDING: original interior pressure face indices".into());}
    let mut location=coords(dim,lower);
    if location[axis]+1>=dim[axis]{return Err("E_BINDING: original interior pressure face needs an adjacent upper cell".into());}
    location[axis]+=1;
    Ok(index(dim,location))
}
impl<'a> Plan<'a>{
    fn read(program:&'a Value,source:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let value=&source["channel"];let auth=&program["fluid"]["environmentPressurePolicy"];
        let clipped=&source["clippedForceWindows"];
        if source.get("environmentPressureContinuation").is_some(){
            return Err("E_PERMISSION: authored source cannot substitute pressure recovery state".into());
        }
        if value["schema"]!=SCHEMA||auth["schema"]!=SCHEMA||
            value.as_object().is_none_or(|r|r.len()!=14+r.contains_key("passiveInteriorScreens") as usize+
                r.contains_key("initialDiaphragmVelocityEvidence") as usize)||
            source["periodic"]!=false||
            source["collidingNativeSurface"]!=true||program["continuous"].is_null()||program["collision"].is_null()||
            (!clipped.is_null()&&!clipped.as_array().is_some_and(Vec::is_empty)){
            return Err("E_SCOPE: signed nonperiodic native environment pressure geometry; no unowned applied force fields or competing contact authority".into());
        }
        let replay=Replay::read(&source["trajectory"],&auth["midpointReplayPolicy"])?;
        let max_steps=size(&auth["maximumSubsteps"])?;
        let maximum_size=size(&auth["maximumCells"])?;
        let step=positive(&value["maximumSubstepSeconds"])?;
        let fraction=positive(&auth["maximumPressureFractionOfBulkModulus"])?;
        let mach=positive(&auth["maximumVelocityFractionOfSoundSpeed"])?;
        let residual=positive(&value["maximumLocalEnergyResidualJoules"])?;
        let cumulative=positive(&value["maximumCumulativeEnergyResidualJoules"])?;
        let law_error=positive(&value["maximumLocalDimensionlessLawResidual"])?;
        if step>positive(&auth["maximumSubstepSeconds"])?||fraction>0.05||mach>0.05||
            residual>positive(&auth["maximumLocalEnergyResidualJoules"])?||
            cumulative>positive(&auth["maximumCumulativeEnergyResidualJoules"])?||
            law_error>positive(&auth["maximumLocalDimensionlessLawResidual"])?{
            return Err("E_SCOPE: signed bounded linear environmental pressure regime and numerical budgets".into());
        }
        let times=array(&source["times"])?;
        if times.len()<2||times.len()-1>max_steps||cycle::rational(&times[0])?.numerator!=0{
            return Err("E_CLOCK: exact nonperiodic environmental pressure source window".into());
        }
        let xyz=array(&value["dimensions"])?;
        if xyz.len()!=3{return Err("E_BINDING: actual bounded 3D pressure raster extent".into());}
        let dim=[size(&xyz[0])?,size(&xyz[1])?,size(&xyz[2])?];
        let n=dim.into_iter().try_fold(1usize,|r,x|r.checked_mul(x)).filter(|v|*v>=2&&*v<=maximum_size)
            .ok_or("E_LIMIT: finite signed environment pressure cell population")?;
        let [origin,spacing]=[vec3(&value["originMetres"])?,vec3(&value["cellSizeMetres"])?];
        let area=std::array::from_fn::<_,3,_>(|k|spacing[(k+1)%3]*spacing[(k+2)%3]);
        let volume=spacing[0]*spacing[1]*spacing[2];
        if spacing.iter().chain(&area).chain([&volume]).any(|v|!v.is_finite()||*v<=0.){
            return Err("E_EVIDENCE: actual finite physical pressure domain cell measures".into());
        }
        let cell_rows=array(&value["cells"])?;
        if cell_rows.len()!=n{return Err("E_BINDING: complete original pressure-grid constitutive cells".into());}
        b.reserve(bytes(n,296)?)?;
        let mut cells=Vec::new();let mut press=Vec::new();
        let fastest=positive(&auth["maximumSoundSpeedMetresPerSecond"])?;
        for r in cell_rows{
            b.charge(186,c)?;
            if r.as_object().is_none_or(|v|v.len()!=3){return Err("E_TYPE: independent original equilibrium density, bulk modulus and pressure departure".into());}
            let rho=positive(&r["densityKgPerCubicMetre"])?;let bulk=positive(&r["bulkModulusPascals"])?;
            let celerity=interval::sqrt_range(e(bulk).div(e(rho)),b,c)?;
            if !celerity.defined||celerity.low<=0.||celerity.high>fastest{return Err("E_SCOPE: actual finite signed small-signal environmental sound speed".into());}
            cells.push(Cell{rho,bulk,c:celerity.low});press.push(real(&r["initialPressurePascals"])?);
        }
        // The implicit exchanges are stable for any h, but select a
        // conservative physical resolution clock rather than accepting
        // arbitrarily large steps that hide acoustic propagation.
        let maximum_clock=spacing.into_iter().fold(f64::INFINITY,f64::min)/(4.*fastest);
        let mut limits=Limits{max_steps,step:step.min(maximum_clock),fraction,mach,residual,cumulative,law_error};
        let mut blocks=BTreeSet::new();
        for wall in array(&value["blockedInteriorFaces"])?{
            b.charge(72,c)?;b.reserve(96)?;
            let a=size(&wall["lowerCell"])?;let axis=size(&wall["axis"])?;
            if wall.as_object().is_none_or(|r|r.len()!=2)||interior_peer(dim,n,a,axis).is_err()||!blocks.insert((a,axis)){
                return Err("E_BINDING: actual named internal rigid pressure baffle must be unique grid interface".into());
            }
        }
        let mut occupied=BTreeSet::new();let mut outlets=Vec::new();
        for out in array(&value["absorbingExteriorFaces"])?{
            b.charge(96,c)?;b.reserve(112)?;
            let (cell,axis,upper)=sides(out,dim,n)?;
            if out.as_object().is_none_or(|r|r.len()!=3)||!occupied.insert((cell,axis,upper)){
                return Err("E_BINDING: actual passive environmental outlet must be one distinct original exterior face".into());
            }
            outlets.push(Boundary{cell,area:area[axis]});
        }
        let mut sources=Vec::new();let mut cells_with_sources=BTreeSet::new();
        let maximum_flow=positive(&auth["maximumVolumeFlowCubicMetresPerSecond"])?;
        for port in array(&value["volumeFlowSources"])?{
            let cell=size(&port["cell"])?;
            let flow=super::super::vector(&port["cubicMetresPerSecondByInterval"],times.len()-1,b)?;
            b.reserve(112)?;b.charge(bytes(flow.len(),16)?,c)?;
            if port.as_object().is_none_or(|r|r.len()!=2)||cell>=n||!cells_with_sources.insert(cell)||
                flow.iter().any(|v|v.abs()>maximum_flow){
                return Err("E_SCOPE: one bounded original authored volume-flow channel per environmental pressure cell".into());
            }
            sources.push(Port{cell,flow});
        }
        let dimension=size(&source["coordinates"])?;let bindings=array(&source["bindings"])?;
        let rest=super::super::vector(&source["initial"]["coordinates"],dimension,b)?;
        let initial_velocity=super::super::vector(&source["initial"]["velocity"],dimension,b)?;
        let collision=&source["collisionGeometry"];
        if bindings.len()!=dimension||source["bindings"]!=collision["sourceBindings"]||
            array(&source["initial"]["multipliers"])?.len()!=0{
            return Err("E_BINDING: independent reference geometry and complete direct pressure body coordinates".into());
        }
        let areas=PanelDomain{dim,n,origin,spacing,area};
        let mut panels=Vec::new();let mut names=BTreeSet::new();
        let mut materials=None;
        for entry in array(&value["diaphragms"])?{
            b.charge(120,c)?;b.reserve(256)?;
            let (cell,axis,upper,peer)=if entry["side"]=="interior"{
                if auth["allowInteriorDiaphragms"]!=true{
                    return Err("E_PERMISSION: signed acoustic authority does not admit two-reservoir original diaphragm interfaces".into());
                }
                let cell=size(&entry["cell"])?;let axis=size(&entry["axis"])?;
                let peer=interior_peer(dim,n,cell,axis)?;
                // A moving original interface is the sole transfer route for this face.
                // Reject any competing authored (rigid or moving) face rather than
                // removing one silently or applying fluid and panel flux twice.
                if !blocks.insert((cell,axis)){
                    return Err("E_BINDING: original interior diaphragm conflicts with another panel or a rigid baffle".into());
                }
                (cell,axis,true,Some(peer))
            }else{
                let (cell,axis,upper)=sides(entry,dim,n)?;
                if !occupied.insert((cell,axis,upper)){
                    return Err("E_BINDING: original exterior diaphragm conflicts with absorber or another panel".into());
                }
                (cell,axis,upper,None)
            };
            let component=entry["component"].as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual independent environmental diaphragm component")?;
            let travel=positive(&entry["maximumTravelMetres"])?;
            if travel>=0.25*spacing[axis]||!names.insert(component){
                return Err("E_BINDING: unique signed finite original diaphragm geometry and limited cell motion".into());
            }
            let mut wide=Vec::new();
            let full_area=area[axis];
            let (shape,effective_area,mass,spring,loss,membrane)=if let Some(mode)=entry.get("tensionedMembrane"){
                let permission=&auth["tensionedMembranePolicy"];
                if mode["schema"]!=MEMBRANE||mode.as_object().is_none_or(|v|v.len()!=2)||
                    entry.as_object().is_none_or(|v|v.len()!=6)||entry.get("massKg").is_some()||
                    entry.get("stiffnessNewtonsPerMetre").is_some()||entry.get("dampingNewtonSecondsPerMetre").is_some(){
                    return Err("E_SCOPE: signed original tensioned membrane cannot compete with authored piston mass or springs".into());
                }
                if materials.is_none(){materials=Some(membrane_materials(permission,b,c)?);}
                let id=mode["material"].as_str().ok_or("E_BINDING: native membrane material identity")?;
                let material=materials.as_ref().and_then(|set|set.get(id)).copied()
                    .ok_or("E_PERMISSION: original membrane material is not signed for this pressure program")?;
                let max_integral=positive(&permission["maximumModalIntegralRelativeError"])?;
                let max_slope=positive(&permission["maximumLinearSlopeMagnitude"])?;
                if max_integral>1e-6||max_slope>0.2{return Err("E_SCOPE: actual membrane linear gradient and integral accuracy".into());}
                let (shape,integrals)=panel_geometry(component,cell,axis,upper,&areas,bindings,&rest,collision,Some(max_integral),law_error,b,c)?;
                let [area,area_square,gradient_square,half_span]=integrals.ok_or("E_BINDING: complete original tensioned membrane mode basis")?;
                if !inside(e(travel).div(e(half_span)),max_slope){
                    return Err("E_SCOPE: original tensioned membrane leaves its signed linear gradient regime".into());
                }
                (shape,area,material.areal_mass*area_square,material.tension*gradient_square,material.areal_damping*area_square,
                    Some(Membrane{material,area_square,gradient_square}))
            }else{
                let mass=positive(&entry["massKg"])?;let spring=positive(&entry["stiffnessNewtonsPerMetre"])?;
                let loss=real(&entry["dampingNewtonSecondsPerMetre"])?;
                let additional=entry.get("additionalCells").is_some();
                if entry.as_object().is_none_or(|v|v.len()!=8+additional as usize){
                    return Err("E_TYPE: finite original piston pressure material".into());
                }
                let (shape,active_area)=if additional{
                    wide=wide_plate::additional_patches(entry,auth,&areas,Patch{cell,peer,area:full_area},axis,upper,&mut occupied,&mut blocks,b,c)?;
                    let shape=wide_plate::geometry(component,&wide,axis,upper,&areas,bindings,&rest,collision,law_error,b,c)?;
                    (shape,full_area*wide.len() as f64)
                }else{
                    (panel_geometry(component,cell,axis,upper,&areas,bindings,&rest,collision,None,law_error,b,c)?.0,full_area)
                };
                (shape,active_area,mass,spring,loss,None)
            };
            if [effective_area,mass,spring].iter().any(|v|!v.is_finite()||*v<=0.)||!loss.is_finite()||loss<0.{
                return Err("E_EVIDENCE: actual finite passive pressure diaphragm dynamics".into());
            }
            let sound=|a:usize,z:Option<usize>|cells[a].c.min(z.map_or(f64::INFINITY,|i|cells[i].c));
            let mut celerity=sound(cell,peer);
            if membrane.is_some()||!wide.is_empty(){
                let coupled=if wide.is_empty(){
                    spring+effective_area*effective_area*(cells[cell].bulk+peer.map_or(0.,|i|cells[i].bulk))/volume
                }else{
                    let mut stiffness=spring;
                    for p in &wide{
                        b.charge(70,c)?;
                        celerity=celerity.min(sound(p.cell,p.peer));
                        stiffness+=(cells[p.cell].bulk+p.peer.map_or(0.,|i|cells[i].bulk))*p.area*p.area/volume;
                    }
                    stiffness
                };
                let natural=0.25*libm::sqrt(mass/coupled);
                let step=if loss>0.{natural.min(0.25*(mass/loss))}else{natural};
                if !coupled.is_finite()||!step.is_finite()||step<=0.{
                    return Err("E_CLOCK: actual tensioned material and adjacent gas stiffness need a finite integration scale".into());
                }
                limits.step=limits.step.min(step);
            }
            panels.push(Panel{component,cell,peer,axis,orientation:if upper{1.}else{-1.},area:effective_area,full_area,
                mass,spring,loss,travel,coords:shape,membrane,wide,celerity});
        }
        if panels.is_empty(){return Err("E_BINDING: visual E04 pressure requires at least one actual original responsive diaphragm".into());}
        let mut screens=Vec::new();let mut by_face=BTreeMap::new();
        if let Some(material)=value.get("passiveInteriorScreens"){
            let rows=array(material)?;let permission=&auth["interiorScreenPolicy"];
            let maximum=size(&permission["maximumScreens"])?;
            if rows.is_empty()||rows.len()>maximum||rows.len()>n.saturating_mul(3){
                return Err("E_LIMIT: actual pressure material interface population".into());
            }
            let pins=impedance::grant_pins(permission,maximum,b,c)?;
            b.reserve(bytes(rows.len(),256)?)?;
            screens.try_reserve_exact(rows.len())?;
            for entry in rows{
                b.charge(190,c)?;
                let cell=size(&entry["lowerCell"])?;let axis=size(&entry["axis"])?;
                interior_peer(dim,n,cell,axis)?;
                if blocks.contains(&(cell,axis))||by_face.insert((cell,axis),screens.len()).is_some(){
                    return Err("E_BINDING: acoustic material cannot double-count a rigid wall, moving diaphragm or another face law".into());
                }
                let material=impedance::read(entry,permission,&pins,b,c)?;
                if !names.insert(material.component){
                    return Err("E_BINDING: original acoustic material must bind an exclusive static component".into());
                }
                b.with_live_scope(|b|panel_geometry(material.component,cell,axis,true,&areas,bindings,&rest,collision,None,law_error,b,c).map(|_|()))?;
                screens.push(material);
            }
        }
        let mut faces=Vec::new();
        for a in 0..n{for axis in 0..3{
            b.charge(82,c)?;
            let mut x=coords(dim,a);
            if x[axis]+1>=dim[axis]||blocks.contains(&(a,axis)){continue;}
            x[axis]+=1;let z=index(dim,x);
            let face=Face{a,z,axis,area:area[axis],length:spacing[axis],rho:0.5*cells[a].rho+0.5*cells[z].rho,
                screen:by_face.get(&(a,axis)).copied()};
            if let Some(i)=face.screen{
                let screen=&screens[i];
                let areal_mass=face.rho*face.length+screen.inertia;
                let relaxation=0.25*(areal_mass/screen.resistance);
                if !areal_mass.is_finite()||!relaxation.is_finite()||relaxation<=0.{
                    return Err("E_CLOCK: finite calibrated acoustic material relaxation scale".into());
                }
                limits.step=limits.step.min(relaxation);
            }
            faces.push(face);
        }}
        let source_speed=super::super::vector(&value["initialInteriorFaceVelocityMetresPerSecond"],faces.len(),b)?;
        let (panel_phase,initial_motion)=initial_phase::bind(value,&auth["initialDiaphragmMotionPolicy"],&panels,&initial_velocity,b,c)?;
        let initial=State{press,speed:source_speed,panels:panel_phase};
        let circuits=Circuits::read(cells.len(),&faces,b,c)?;
        let plan=Self{cells,faces,outlets,panels,sources,screens,circuits,volume,limits,replay,times,collision,rest,initial,initial_motion};
        plan.check(&plan.initial,b,c)?;Ok(plan)
    }
    fn check(&self,s:&State,b:&mut Budget,c:&AtomicBool)->Result<()>{
        for (p,cell) in s.press.iter().zip(&self.cells){
            b.charge(35,c)?;
            if !p.is_finite()||!inside(e(*p).div(e(cell.bulk)),self.limits.fraction){
                return Err("E_EVIDENCE: pressure excursion leaves signed small-signal environmental approximation".into());
            }
        }
        for (speed,f) in s.speed.iter().zip(&self.faces){
            b.charge(38,c)?;
            if !speed.is_finite()||!inside(e(*speed).div(e(self.cells[f.a].c.min(self.cells[f.z].c))),self.limits.mach){
                return Err("E_EVIDENCE: actual intercell velocity leaves signed small-signal regime".into());
            }
        }
        for (r,p) in s.panels.iter().zip(&self.panels){
            b.charge(38,c)?;
            if !r[0].is_finite()||r[0].abs()>p.travel||!inside(e(r[1]).div(e(self.panel_celerity(p))),self.limits.mach){
                return Err("E_EVIDENCE: actual responsive environmental diaphragm leaves signed travel or acoustic small-signal path".into());
            }
        }
        Ok(())
    }
    fn energy(&self,s:&State,b:&mut Budget,c:&AtomicBool)->Result<Range>{
        let mut exact=e(0.);
        for (p,cell) in s.press.iter().zip(&self.cells){b.charge(45,c)?;exact=exact.add(self.potential(*p,*cell));}
        for (v,f) in s.speed.iter().zip(&self.faces){b.charge(45,c)?;exact=exact.add(self.velocity_energy(*v,*f));}
        for (r,p) in s.panels.iter().zip(&self.panels){b.charge(45,c)?;exact=exact.add(self.panel_energy(*r,p));}
        if !exact.defined{return Err("E_NUMERIC: finite actual complete acoustic energy".into());}
        Ok(Range::interval(exact.low.max(0.),exact.high))
    }
    fn potential(&self,p:f64,c:Cell)->Range{e(0.5).mul(e(self.volume)).mul(e(p).square()).div(e(c.bulk))}
    fn areal_mass(&self,f:Face)->Range{
        e(f.rho).mul(e(f.length)).add(f.screen.map_or(e(0.),|i|e(self.screens[i].inertia)))
    }
    fn velocity_energy(&self,v:f64,f:Face)->Range{
        let scale=e(0.5).mul(e(f.area));
        if f.screen.is_some(){scale.mul(self.areal_mass(f)).mul(e(v).square())}
        else{scale.mul(e(f.rho)).mul(e(f.length)).mul(e(v).square())}
    }
    fn panel_energy(&self,[x,v]:[f64;2],p:&Panel<'_>)->Range{
        e(0.5).mul(e(p.mass).mul(e(v).square()).add(e(p.spring).mul(e(x).square())))
    }
    fn panel_celerity(&self,p:&Panel<'_>)->f64{p.celerity}
    fn rigid_topology(&self,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let mut rows=Vec::new();
        for p in &self.panels{
            b.charge(44,c)?;
            if p.membrane.is_some(){continue;}
            b.reserve(bytes(p.coords.len(),48)?.checked_add(512).ok_or("E_LIMIT: actual rigid pressure aperture receipt")?)?;
            b.charge(bytes(p.coords.len(),16)?,c)?;
            rows.try_reserve(1)?;
            let mut row=json!({"component":p.component,"axis":p.axis,"areaSquareMetres":p.area,
                "signedWorldNormal":p.orientation,"movedOriginalNormalCoordinates":p.coords,
                "fullOriginalPlanarPartition":true,"retessellatedOriginal":false});
            if !p.wide.is_empty(){
                b.reserve(bytes(p.wide.len(),392)?)?;b.charge(bytes(p.wide.len(),54)?,c)?;
                row["sharedRigidBodyPressureFaces"]=json!(p.patches().map(|face|json!({"cell":face.cell,"otherCell":face.peer,
                    "faceAreaSquareMetres":face.area})).collect::<Vec<_>>());
                row["wholePanelMassKg"]=json!(p.mass);
                row["poseStatesPerPanel"]=json!(1);
            }
            rows.push(row);
        }
        Ok(if rows.is_empty(){Value::Null}else{Value::Array(rows)})
    }
    fn interior_topology(&self,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let mut rows=Vec::new();
        for panel in &self.panels{
            b.charge(38,c)?;
            for patch in panel.patches(){
                b.charge(30,c)?;
                if let Some(upper)=patch.peer{
                    b.reserve(bytes(panel.component.len(),1)?.checked_add(512).ok_or("E_LIMIT: authentic pressure interface receipt")?)?;
                    rows.try_reserve(1)?;
                    rows.push(json!({"component":panel.component,"axis":panel.axis,"lowerCell":patch.cell,"upperCell":upper,
                        "faceAreaSquareMetres":panel.full_area,"positiveDisplacement":"lower-expands-upper-compresses",
                        "directInteriorFlux":false,"powerObservation":"independent-signed-each-reservoir-and-body"}));
                }
            }
        }
        Ok(if rows.is_empty(){Value::Null}else{Value::Array(rows)})
    }
    fn membrane_topology(&self,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let mut rows=Vec::new();
        for p in &self.panels{
            b.charge(42,c)?;
            if let Some(mode)=&p.membrane{
                let text=bytes(p.component.len().checked_add(mode.material.id.len()).ok_or("E_LIMIT: actual pressure material identity")?,1)?;
                b.reserve(text.checked_add(1024).ok_or("E_LIMIT: actual tensioned membrane proof wire")?)?;
                rows.try_reserve(1)?;
                rows.push(json!({"schema":MEMBRANE,"component":p.component,"material":mode.material.id,
                    "materialMeasurementSha256":mode.material.source,"axis":p.axis,"cell":p.cell,"otherCell":p.peer,
                    "normalCoordinate":p.coords[0],"fixedPerimeter":true,"originalFacets":4,"faceAreaSquareMetres":p.full_area,
                    "virtualWorkAreaSquareMetres":p.area,"squaredModeAreaSquareMetres":mode.area_square,
                    "squaredGradientAreaIntegral":mode.gradient_square,"generalizedMassKg":p.mass,
                    "generalizedStiffnessNewtonsPerMetre":p.spring,"generalizedDampingNewtonSecondsPerMetre":p.loss}));
            }
        }
        Ok(if rows.is_empty(){Value::Null}else{Value::Array(rows)})
    }
    fn screen_topology(&self,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        if self.screens.is_empty(){return Ok(Value::Null);}
        b.reserve(bytes(self.screens.len(),32)?)?;
        let mut rows=Vec::new();rows.try_reserve_exact(self.screens.len())?;
        for (i,&f) in self.faces.iter().enumerate(){
            b.charge(38,c)?;
            if let Some(j)=f.screen{
                let s=&self.screens[j];
                b.reserve(bytes(s.component.len(),1)?.checked_add(1024).ok_or("E_LIMIT: acoustic screen observation")?)?;
                rows.push(json!({"schema":impedance::SCHEMA,"component":s.component,"axis":f.axis,"lowerCell":f.a,"upperCell":f.z,
                    "normalVelocityStateIndex":i,"faceAreaSquareMetres":f.area,"specificResistancePascalSecondsPerMetre":s.resistance,
                    "addedMassKgPerSquareMetre":s.inertia,"calibrationEvidenceSha256":s.evidence,"observationRosterSha256":s.roster,
                    "observedPressureDropResidualPascals":s.error,"observations":s.samples}));
            }
        }
        Ok(Value::Array(rows))
    }
    fn face(&self,s:&mut State,i:usize,dt:f64,ledger:&mut Ledger,transport_ledger:&mut Transport,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(520,c)?;
        let f=self.faces[i];let a=self.cells[f.a];let z=self.cells[f.z];
        let screen=f.screen.map(|i|&self.screens[i]);
        let [p0,q0,v0]=[s.press[f.a],s.press[f.z],s.speed[i]];
        let rate=f.area/self.volume;
        let resistance=screen.map_or(0.,|s|s.resistance);
        let inv=1./(f.rho*f.length+screen.map_or(0.,|s|s.inertia));
        let mid=(v0+0.5*dt*inv*(p0-q0))/(1.+0.25*dt*dt*(a.bulk+z.bulk)*rate*inv+0.5*dt*resistance*inv);
        let [p,q,v]=[p0-dt*a.bulk*rate*mid,q0+dt*z.bulk*rate*mid,2.*mid-v0];
        let before=self.potential(p0,a).add(self.potential(q0,z)).add(self.velocity_energy(v0,f));
        let after=self.potential(p,a).add(self.potential(q,z)).add(self.velocity_energy(v,f));
        let midpoint=e(v0).add(e(v)).mul(e(0.5));
        let transport=e(dt).mul(e(f.area)).mul(midpoint);
        let flux=e(dt).mul(e(f.area)).div(e(self.volume)).mul(midpoint);
        let p_residual=e(p).sub(e(p0)).div(e(a.bulk)).add(flux);
        let q_residual=e(q).sub(e(q0)).div(e(z.bulk)).sub(flux);
        let lower_mid=e(p0).add(e(p)).mul(e(0.5));let upper_mid=e(q0).add(e(q)).mul(e(0.5));
        let pressure_drop=lower_mid.sub(upper_mid);
        let force=if screen.is_some(){pressure_drop.sub(e(resistance).mul(midpoint)).mul(e(dt)).div(self.areal_mass(f))}
            else{e(p0).add(e(p)).sub(e(q0).add(e(q))).mul(e(0.5)).mul(e(dt)).div(self.areal_mass(f))};
        let velocity=e(v).sub(e(v0)).sub(force).div(e(a.c.min(z.c)));
        if !inside(p_residual,self.limits.law_error)||!inside(q_residual,self.limits.law_error)||
            !inside(velocity,self.limits.law_error)||!inside(e(p).div(e(a.bulk)),self.limits.fraction)||
            !inside(e(q).div(e(z.bulk)),self.limits.fraction)||!inside(e(v).div(e(a.c.min(z.c))),self.limits.mach){
            return Err("E_EVIDENCE: actual signed volume flux and independently verified pressure-difference forcing disagree".into());
        }
        let mut loss=e(0.);
        if screen.is_some(){
            b.charge(415,c)?;
            loss=nonnegative_enclosure(e(dt).mul(e(f.area)).mul(e(resistance)).mul(midpoint.square()));
            // Independent partition of the pressure work; matching the global
            // sum alone would not certify reflection/transmission loading.
            let left=self.potential(p,a).sub(self.potential(p0,a));
            let right=self.potential(q,z).sub(self.potential(q0,z));
            let inertia=self.velocity_energy(v,f).sub(self.velocity_energy(v0,f));
            if !inside(left.add(lower_mid.mul(transport)),self.limits.residual)||
                !inside(right.sub(upper_mid.mul(transport)),self.limits.residual)||
                !inside(inertia.add(loss).sub(pressure_drop.mul(transport)),self.limits.residual){
                return Err("E_EVIDENCE: original acoustic screen signed transmitted volume, inertial work or measured passive material loss disagrees".into());
            }
            ledger.screen_loss=ledger.screen_loss.add(loss);
        }
        ledger.observed(after.sub(before),e(0.),loss,&self.limits)?;
        transport_ledger.observe(self,f.a,e(0.),e(0.),p_residual.add(q_residual).mul(e(self.volume)),b,c)?;
        s.press[f.a]=p;s.press[f.z]=q;s.speed[i]=v;Ok(())
    }
    fn drive(&self,s:&mut State,port:&Port,step:usize,dt:f64,ledger:&mut Ledger,transport_ledger:&mut Transport,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(275,c)?;
        let cell=self.cells[port.cell];let old=s.press[port.cell];let q=port.flow[step];
        let p=old+dt*cell.bulk*q/self.volume;
        let displacement=e(dt).mul(e(q));
        let residual=e(p).sub(e(old)).div(e(cell.bulk)).sub(displacement.div(e(self.volume)));
        let work=e(p).add(e(old)).mul(e(0.5)).mul(displacement);
        if !inside(residual,self.limits.law_error)||!inside(e(p).div(e(cell.bulk)),self.limits.fraction){
            return Err("E_EVIDENCE: actual prescribed volume-flow work or pressure excursion is not admitted".into());
        }
        ledger.observed(self.potential(p,cell).sub(self.potential(old,cell)),work,e(0.),&self.limits)?;
        transport_ledger.observe(self,port.cell,displacement,e(0.),residual.mul(e(self.volume)),b,c)?;
        s.press[port.cell]=p;Ok(())
    }
    fn absorb(&self,s:&mut State,boundary:&Boundary,dt:f64,ledger:&mut Ledger,transport_ledger:&mut Transport,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(300,c)?;
        let a=self.cells[boundary.cell];let before=s.press[boundary.cell];
        let impedance=a.rho*a.c;
        let damping=dt*boundary.area*a.bulk/(2.*impedance*self.volume);
        if !damping.is_finite()||!(0. ..1.).contains(&damping){return Err("E_CLOCK: passive outgoing linear absorber needs its signed substep scale".into());}
        let after=before*(1.-damping)/(1.+damping);
        let p=e(after).add(e(before)).mul(e(0.5));
        let displaced=e(dt).mul(e(boundary.area)).div(e(impedance)).mul(p);
        let residual=e(after).sub(e(before)).div(e(a.bulk)).add(displaced.div(e(self.volume)));
        if !inside(residual,self.limits.law_error){return Err("E_EVIDENCE: independently observed passive outgoing acoustic characteristic".into());}
        let loss=e(dt).mul(e(boundary.area)).div(e(impedance)).mul(p.square());
        ledger.observed(self.potential(after,a).sub(self.potential(before,a)),e(0.),loss,&self.limits)?;
        transport_ledger.observe(self,boundary.cell,e(0.),displaced,residual.mul(e(self.volume)),b,c)?;
        s.press[boundary.cell]=after;Ok(())
    }
    fn diaphragm(&self,s:&mut State,i:usize,dt:f64,ledger:&mut Ledger,transport_ledger:&mut Transport,b:&mut Budget,c:&AtomicBool)->Result<()>{
        b.charge(595,c)?;
        let p=&self.panels[i];
        if !p.wide.is_empty(){return wide_plate::respond(self,s,i,dt,ledger,transport_ledger,b,c);}
        let a=self.cells[p.cell];let pressure=s.press[p.cell];let [x0,v0]=s.panels[i];
        // Positive travel expands the admitted lower/reference cell and
        // compresses its upper neighbor by exactly the same signed first-order
        // swept volume. An exterior panel has zero exterior gauge pressure.
        let peer=p.peer.map(|id|(id,self.cells[id],s.press[id]));
        let over=peer.map_or(0.,|(_,_,q)|q);
        let coupled=p.spring+a.bulk*p.area*p.area/self.volume+
            peer.map_or(0.,|(_,z,_)|z.bulk*p.area*p.area/self.volume);
        let middle=(p.mass*v0+0.5*dt*(p.area*(pressure-over)-p.spring*x0))/
            (p.mass+0.5*dt*p.loss+0.25*dt*dt*coupled);
        let next=[x0+dt*middle,2.*middle-v0];
        let after=pressure-dt*a.bulk*p.area*middle/self.volume;
        let peer_after=peer.map(|(_,z,q)|q+dt*z.bulk*p.area*middle/self.volume);
        let v=e(next[1]).add(e(v0)).mul(e(0.5));
        let x=e(next[0]).add(e(x0)).mul(e(0.5));
        let p_mid=e(after).add(e(pressure)).mul(e(0.5));
        let opposing_mid=peer_after.map_or(e(0.),|z|e(z).add(e(over)).mul(e(0.5)));
        let displacement=e(dt).mul(v);
        let wet_displacement=displacement.mul(e(p.area));
        let residual=e(after).sub(e(pressure)).div(e(a.bulk)).add(wet_displacement.div(e(self.volume)));
        let force=e(p.area).mul(p_mid.sub(opposing_mid));
        let impulse=e(dt).mul(force.sub(e(p.spring).mul(x)).sub(e(p.loss).mul(v)));
        let sound=e(self.panel_celerity(p));
        let defect=e(p.mass).mul(e(next[1]).sub(e(v0))).sub(impulse).div(e(p.mass).mul(sound));
        let travel=e(x0).add(Range::interval(0.,dt).mul(Range::interval(v0.min(next[1]),v0.max(next[1]))));
        if !inside(residual,self.limits.law_error)||!inside(defect,self.limits.law_error)||
            !inside(e(next[0]).sub(e(x0)).sub(displacement).div(e(p.travel)),self.limits.law_error)||
            !inside(travel,p.travel)||!inside(e(after).div(e(a.bulk)),self.limits.fraction)||
            !inside(e(next[1]).div(sound),self.limits.mach){
            return Err("E_EVIDENCE: actual reciprocal diaphragm pressure impulse, signed volume work or swept panel travel disagrees".into());
        }
        let loss=e(dt).mul(e(p.loss)).mul(v.square());
        let lower_work=self.potential(after,a).sub(self.potential(pressure,a));
        let panel_work=self.panel_energy(next,p).sub(self.panel_energy([x0,v0],p));
        if p.membrane.is_some(){
            b.charge(310,c)?;
            if !inside(lower_work.add(p_mid.mul(wet_displacement)),self.limits.residual)||
                !inside(panel_work.add(loss).sub(force.mul(displacement)),self.limits.residual){
                return Err("E_EVIDENCE: original tensioned membrane signed pressure and material work do not independently agree".into());
            }
        }
        // Compare actual endpoint geometry independently of the midpoint
        // velocity the local reciprocal pressure/work equations rely on.
        let physical_volume=e(next[0]).sub(e(x0)).mul(e(p.area));
        let lower=e(after).sub(e(pressure)).div(e(a.bulk)).mul(e(self.volume)).add(physical_volume);
        transport_ledger.observe(self,p.cell,e(0.),e(0.),lower,b,c)?;
        let mut aggregate=lower_work.add(panel_work);
        if let (Some((id,z,q)),Some(q_after))=(peer,peer_after){
            b.charge(410,c)?;
            let upper_work=self.potential(q_after,z).sub(self.potential(q,z));
            let upper_volume=e(q_after).sub(e(q)).div(e(z.bulk)).sub(wet_displacement.div(e(self.volume)));
            // Observe every term from the resulting independent state of each
            // reservoir and the actual body. A matching global sum alone
            // would not detect an incorrect transfer across the material face.
            if !inside(upper_volume,self.limits.law_error)||!inside(e(q_after).div(e(z.bulk)),self.limits.fraction)||
                !inside(lower_work.add(p_mid.mul(wet_displacement)),self.limits.residual)||
                !inside(upper_work.sub(opposing_mid.mul(wet_displacement)),self.limits.residual)||
                !inside(panel_work.add(loss).sub(force.mul(displacement)),self.limits.residual){
                return Err("E_EVIDENCE: independently observed two-reservoir diaphragm pressure/volume or work transfer disagrees".into());
            }
            let upper=e(q_after).sub(e(q)).div(e(z.bulk)).mul(e(self.volume)).sub(physical_volume);
            transport_ledger.observe(self,id,e(0.),e(0.),upper,b,c)?;
            aggregate=aggregate.add(upper_work);
            ledger.observed(aggregate,e(0.),loss,&self.limits)?;
            s.press[id]=q_after;
        }else{
            ledger.observed(aggregate,e(0.),loss,&self.limits)?;
        }
        s.panels[i]=next;s.press[p.cell]=after;Ok(())
    }
    fn clock(&self,step:usize,b:&mut Budget,c:&AtomicBool)->Result<(f64,f64,usize,f64)>{
        let (time,duration)=cycle::clock_projection(&self.times[step],&self.times[step+1])?;
        let ticks=self.ticks(duration)?;
        let dt=if self.replay.is_some(){
            let pieces=ticks.checked_mul(2).ok_or("E_LIMIT: actual acoustic replay subdivisions")?;
            let first=cycle::rational(&self.times[step])?;let end=cycle::rational(&self.times[step+1])?;
            let next=partition(first,end,1,pieces,b,c)?;
            cycle::clock_projection(&self.times[step],&next)?.1
        }else{duration/ticks as f64*0.5};
        if !dt.is_finite()||dt<=0.||2.*dt>self.limits.step*(1.+8.*f64::EPSILON){
            return Err("E_CLOCK: finite environmental wave resolution clock".into());
        }
        Ok((time,duration,ticks,dt))
    }
    fn interval(&self,step:usize,s:&mut State,ledger:&mut Ledger,transport:&mut Transport,previous:&Value,program:&Value,b:&mut Budget,c:&AtomicBool)
        ->Result<(Value,Value)>{
        let (time,duration,ticks,dt)=self.clock(step,b,c)?;
        if ticks>self.limits.max_steps.saturating_sub(ledger.count){
            return Err("E_LIMIT: shared bounded acoustic clock requires more signed execution substeps".into());
        }
        let mut emitted:Vec<Value>=Vec::new();let mut previous_clock=Value::Null;
        let schedule=if let Some(replay)=&self.replay{
            let pieces=ticks.checked_mul(2).ok_or("E_LIMIT: actual acoustic replay subdivisions")?;
            if ledger.count.checked_mul(2).and_then(|n|n.checked_add(pieces)).is_none_or(|n|n>replay.max_segments){
                return Err("E_LIMIT: complete acoustic midpoint playback exceeds signed retained segment scope".into());
            }
            let first=cycle::rational(&self.times[step])?;let end=cycle::rational(&self.times[step+1])?;
            b.reserve(bytes(pieces,48)?)?;emitted.try_reserve_exact(pieces)?;
            previous_clock=super::super::copy(&self.times[step],b,c)?;
            Some((first,end,pieces))
        }else{None};
        for tick in 0..ticks{
            ledger.count=ledger.count.checked_add(1).ok_or("E_LIMIT: actual pressure wave substep count")?;
            for x in &self.sources{self.drive(s,x,step,dt,ledger,transport,b,c)?;}
            for x in &self.outlets{self.absorb(s,x,dt,ledger,transport,b,c)?;}
            for i in 0..self.panels.len(){self.diaphragm(s,i,dt,ledger,transport,b,c)?;}
            for i in 0..self.faces.len(){self.face(s,i,dt,ledger,transport,b,c)?;}
            self.check(s,b,c)?;
            if let Some((first,end,pieces))=schedule{
                let next=partition(first,end,tick*2+1,pieces,b,c)?;
                let old=emitted.last().map_or(previous,|frame|&frame["state"]);
                let piece=self.midpoint_frame(s,old,program,&previous_clock,&next,dt,b,c)?;
                previous_clock=next;emitted.push(piece);
            }
            for i in (0..self.faces.len()).rev(){self.face(s,i,dt,ledger,transport,b,c)?;}
            for i in (0..self.panels.len()).rev(){self.diaphragm(s,i,dt,ledger,transport,b,c)?;}
            for x in self.outlets.iter().rev(){self.absorb(s,x,dt,ledger,transport,b,c)?;}
            for x in self.sources.iter().rev(){self.drive(s,x,step,dt,ledger,transport,b,c)?;}
            self.check(s,b,c)?;
            if let Some((first,end,pieces))=schedule{
                let next=partition(first,end,tick*2+2,pieces,b,c)?;
                let old=emitted.last().map_or(previous,|frame|&frame["state"]);
                let piece=self.midpoint_frame(s,old,program,&previous_clock,&next,dt,b,c)?;
                previous_clock=next;emitted.push(piece);
            }
        }
        let phase=if schedule.is_some(){
            if previous_clock!=self.times[step+1]||emitted.is_empty(){
                return Err("E_CLOCK: complete signed original acoustic midpoint playback clock".into());
            }
            let last=super::super::copy(&emitted.last().ok_or("E_CLOCK: final actual acoustic midpoint key")?["state"],b,c)?;
            b.reserve(512)?;
            json!({"state":last,"converged":true,"segmentFrames":emitted,
                "integration":{"method":"native-3d-small-signal-pressure-and-reciprocal-diaphragm","startTime":time,"dt":duration,
                    "sourceClock":{"start":self.times[step],"end":self.times[step+1],"units":"s"},
                    "independentlyVerifiedMidpointSegments":ticks*2}})
        }else{self.surface_frame(s,previous,program,time,duration,step,b,c)?.1};
        let frame=json!({"time":self.times[step+1],"pressureState":s.wire(),"mechanicalState":phase["state"]});
        let held=super::super::held(&frame,b,c)?;b.reserve(held)?;
        Ok((phase,frame))
    }
    fn ticks(&self,duration:f64)->Result<usize>{
        let raw=(duration/self.limits.step).ceil();
        if !raw.is_finite()||raw<1.||raw>self.limits.max_steps as f64{
            return Err("E_LIMIT: shared bounded acoustic clock requires more signed execution substeps".into());
        }
        Ok(raw as usize)
    }
    fn elapsed_ticks(&self,keys:usize,b:&mut Budget,c:&AtomicBool)->Result<usize>{
        let mut count=0usize;
        for step in 0..keys{
            b.charge(124,c)?;
            let (_,duration)=cycle::clock_projection(&self.times[step],&self.times[step+1])?;
            count=count.checked_add(self.ticks(duration)?).filter(|v|*v<=self.limits.max_steps)
                .ok_or("E_LIMIT: exact recovered pressure integration count")?;
        }
        Ok(count)
    }
    fn presentation(&self,s:&State,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
        b.reserve(bytes(self.rest.len(),8)?)?;
        let mut coords=self.rest.clone();
        for (i,port) in self.panels.iter().enumerate(){
            for &k in &port.coords{
                b.charge(42,c)?;
                coords[k]=self.rest[k]+port.orientation*s.panels[i][0];
                if !coords[k].is_finite(){return Err("E_EVIDENCE: finite actual membrane solved world coordinate".into());}
            }
        }
        Ok(coords)
    }
    fn presentation_velocity(&self,s:&State,b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
        b.reserve(bytes(self.rest.len(),8)?)?;
        let mut velocity=vec![0.;self.rest.len()];
        for (i,panel) in self.panels.iter().enumerate(){
            for &k in &panel.coords{
                b.charge(20,c)?;
                velocity[k]=panel.orientation*s.panels[i][1];
            }
        }
        Ok(velocity)
    }
    fn midpoint_frame(&self,s:&State,previous:&Value,program:&Value,first:&Value,last:&Value,dt:f64,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let n=self.rest.len();let replay=self.replay.as_ref().ok_or("E_PERMISSION: actual original acoustic midpoint playback authority")?;
        let (time,actual_dt)=cycle::clock_projection(first,last)?;
        if actual_dt!=dt||time+dt<=time{
            return Err("E_CLOCK: acoustic half-key duration differs from actual numerical operator interval".into());
        }
        let retained=b.with_live_scope(|b|{
            let end=self.presentation(s,b,c)?;let velocity=self.presentation_velocity(s,b,c)?;
            let start=super::super::vector(&previous["coordinates"],n,b)?;
            let start_velocity=super::super::vector(&previous["velocity"],n,b)?;
            let mut maximum_position=0.0f64;let mut maximum_speed=0.0f64;
            for (((q0,q1),v0),v1) in start.iter().zip(&end).zip(&start_velocity).zip(&velocity){
                b.charge(148,c)?;
                if q0==q1&&*v0==0.&&*v1==0.{continue;}
                let defect=e(*q1).sub(e(*q0)).sub(e(dt).mul(e(*v0).add(e(*v1))).mul(e(0.5)));
                // Hermite differs from the exact constant-acceleration
                // midpoint trajectory only by (3u²−2u³)*defect. Its
                // derivative in real time is at most 1.5*|defect|/dt.
                let speed=defect.mul(e(1.5)).div(e(dt));
                if !inside(defect,replay.position)||!inside(speed,replay.speed){
                    return Err("E_EVIDENCE: original Hermite trajectory exceeds signed midpoint position/speed defect".into());
                }
                maximum_position=maximum_position.max(abs(defect));maximum_speed=maximum_speed.max(abs(speed));
            }
            b.reserve(bytes(n,192)?)?;
            let clock=json!({"start":first,"end":last,"units":"s"});
            let settings=json!({"trajectory":{"interpolation":"cubic-hermite"},"constraints":[],
                "coordinateUnits":vec!["m";n],"collisionGeometry":super::super::copy(self.collision,b,c)?,
                "time":time,"dt":dt,"clock":clock});
            let proof=super::super::continuous::verify_basis(program,&settings,&start,&start_velocity,&end,&velocity,b,c)?;
            if proof["state"]!="proved"||proof["geometry"]["coverageComplete"]!=true{
                return Err("E_EVIDENCE: actual cubic acoustic diaphragm sweep fails independent original geometry".into());
            }
            Ok(json!({"state":{"coordinates":end,"velocity":velocity},"converged":true,
                "integration":{"method":"native-acoustic-diaphragm-midpoint-half-step","startTime":time,"dt":dt,"sourceClock":clock,
                    "initialContactImpact":null,"acousticMidpointReplay":{"schema":REPLAY,
                    "observedPositionDefectMetres":maximum_position,"observedSpeedDefectMetresPerSecond":maximum_speed,
                    "scope":"continuous diaphragm midpoint approximation, not a simultaneous analytic acoustic field"}},
                "continuousVerification":proof}))
        })?;
        let held=super::super::held(&retained,b,c)?;
        b.reserve(held)?;
        Ok(retained)
    }
    fn surface_frame(&self,s:&State,previous:&Value,program:&Value,time:f64,dt:f64,step:usize,b:&mut Budget,c:&AtomicBool)
        ->Result<(Vec<f64>,Value)>{
        let n=self.rest.len();let end=self.presentation(s,b,c)?;
        let start=super::super::vector(&previous["coordinates"],n,b)?;
        let velocity=super::super::vector(&previous["velocity"],n,b)?;
        b.reserve(bytes(n,192)?)?;
        let chord=end.iter().zip(&start).map(|(z,a)|(z-a)/dt).collect::<Vec<_>>();
        let clock=json!({"start":self.times[step],"end":self.times[step+1],"units":"s"});
        let proof=b.with_live_scope(|b|{
            let original=super::super::copy(self.collision,b,c)?;
            let settings=json!({"trajectory":{"interpolation":"linear"},"constraints":[],"coordinateUnits":vec!["m";n],
                "collisionGeometry":original,"time":time,"dt":dt,"clock":clock});
            super::super::continuous::verify_basis(program,&settings,&start,&velocity,&end,&chord,b,c)
        })?;
        if proof["state"]!="proved"||proof["geometry"]["coverageComplete"]!=true{
            return Err("E_EVIDENCE: actual displayed environmental pressure diaphragm chord fails independent original surface sweep".into());
        }
        let retained=super::super::held(&proof,b,c)?;
        b.reserve(retained)?;
        let frame=json!({"state":{"coordinates":end,"velocity":chord},"converged":true,
            "integration":{"method":"native-3d-small-signal-pressure-and-reciprocal-diaphragm","startTime":time,"dt":dt,
                "sourceClock":clock,"initialContactImpact":null,
                "visualBasis":"original membrane world coordinates follow actual solved pressure-motion keys; conventional chord separately verified"},
            "continuousVerification":proof});
        Ok((end,frame))
    }
}
struct PanelDomain{dim:[usize;3],n:usize,origin:[f64;3],spacing:[f64;3],area:[f64;3]}
fn panel_geometry(component:&str,cell:usize,axis:usize,upper:bool,domain:&PanelDomain,bindings:&[Value],positions:&[f64],
    geometry:&Value,membrane_error:Option<f64>,measure_error:f64,b:&mut Budget,c:&AtomicBool)->Result<(Vec<usize>,Option<[f64;4]>)>{
    if cell>=domain.n{return Err("E_BINDING: actual original diaphragm cell range".into());}
    let cell=coords(domain.dim,cell);
    let basis=[(axis+1)%3,(axis+2)%3];
    let low=std::array::from_fn::<_,3,_>(|k|domain.origin[k]+cell[k]as f64*domain.spacing[k]);
    let high=std::array::from_fn::<_,3,_>(|k|domain.origin[k]+(cell[k]+1)as f64*domain.spacing[k]);
    if low.iter().zip(high).any(|(a,z)|!a.is_finite()||!z.is_finite()||*a>=z)||domain.area[axis]<=0.{
        return Err("E_EVIDENCE: actual noncollapsed resident panel face geometry".into());
    }
    let normal=if upper{high[axis]}else{low[axis]};
    let physical_area=e(high[basis[0]]).sub(e(low[basis[0]])).mul(e(high[basis[1]]).sub(e(low[basis[1]])));
    if !inside(physical_area.sub(e(domain.area[axis])).div(e(domain.area[axis])),measure_error){
        return Err("E_EVIDENCE: actual original pressure aperture area disagrees with the signed grid measure".into());
    }
    let Some(error)=membrane_error else{
        let moved=original_panel::rectangular(component,axis,normal,low,high,bindings,positions,geometry,b,c)?;
        return Ok((moved,None));
    };
    let centre={
        let mut centre=[0.;2];
        for (i,&k) in basis.iter().enumerate(){
            let [a,z]=crate::native_geometry::exact_affine_enclosure(&[0.5,0.5],&[low[k],high[k]],0.,b,c)?;
            if a!=z||a<=low[k]||a>=high[k]{return Err("E_EVIDENCE: exact native original membrane midpoint".into());}
            centre[i]=a;
        }
        centre
    };
    let vertices=array(&geometry["vertices"])?;
    let mut physical=BTreeMap::new();let mut corners=BTreeSet::new();let mut source_ids=BTreeSet::new();
    let mut moved=Vec::new();let mut all=BTreeSet::new();
    for (i,vertex) in vertices.iter().enumerate(){
        b.charge(72,c)?;
        if vertex["source"]["component"]!=component{continue;}
        let v=array(&vertex["position"])?;
        if v.len()!=3||vertex["id"]["component"]!=component||vertex["id"]["vertex"]!=vertex["source"]["vertex"]||
            !source_ids.insert(size(&vertex["source"]["vertex"])?){
            return Err("E_BINDING: original physical diaphragm vertex provenance and complete XYZ".into());
        }
        b.reserve(512)?;
        let mut xyz=[0.;3];let mut p=[0usize;3];
        for k in 0..3{
            let slot=size(&v[k]["index"])?;
            let bind=bindings.get(slot).ok_or("E_BINDING: physical diaphragm coordinate belongs to original channel")?;
            if v[k]["op"]!="coordinate"||bind["id"]!=component||bind["vertex"]!=vertex["source"]["vertex"]||
                bind["kind"]!="component"||bind["axis"].as_u64()!=Some(k as u64)||bind["unit"]!="m"||bind["frame"]!="world"||!all.insert(slot){
                return Err("E_BINDING: original full-face diaphragm needs direct editable world geometry without arbitrary force redirection".into());
            }
            p[k]=slot;xyz[k]=positions[slot];
        }
        let corner=|k:usize|->Result<u8>{if xyz[k]==low[k]{Ok(0u8)}else if xyz[k]==high[k]{Ok(1u8)}
            else{Err("E_EVIDENCE: original diaphragm corners must cover exact signed cell face".into())}};
        let key=if centre==[xyz[basis[0]],xyz[basis[1]]]{(2,2)}
            else{(corner(basis[0])?,corner(basis[1])?)};
        if xyz[axis]!=normal||!corners.insert(key){
            return Err("E_EVIDENCE: diaphragm vertices do not form one exact original pressure interface".into());
        }
        physical.insert(i,key);
        if key==(2,2){moved.push(p[axis]);}
    }
    if moved.len()!=1||corners.len()!=5||
        bindings.iter().filter(|v|v["id"]==component).count()!=all.len(){
        return Err("E_BINDING: actual responsive diaphragm requires a complete and exclusive original boundary and enrolled moving coordinates".into());
    }
    let mut faces=Vec::new();
    for triangle in array(&geometry["triangles"])?{
        b.charge(61,c)?;
        if triangle["source"]["component"]!=component{continue;}
        let v=array(&triangle["vertices"])?;
        if v.len()!=3||faces.len()>=4{return Err("E_EVIDENCE: exact original full pressure face triangulation".into());}
        let mut corners=BTreeSet::new();
        for key in v{corners.insert(*physical.get(&size(key)?).ok_or("E_BINDING: actual panel triangle does not use its original membrane vertices")?);}
        if corners.len()!=3{return Err("E_EVIDENCE: original diaphragm pressure triangle has degenerate vertices".into());}
        b.reserve(512)?;faces.push(corners);
    }
    {
        if faces.len()!=4{return Err("E_EVIDENCE: all four original membrane facets are required".into());}
        let mut edges=BTreeSet::new();
        let mut integral=[e(0.);3];
        let width=basis.map(|k|e(high[k]).sub(e(low[k])));
        let half=width.map(|v|v.mul(e(0.5)));
        for face in &faces{
            b.charge(195,c)?;
            if !face.contains(&(2,2)){return Err("E_EVIDENCE: membrane face is not incident to the original moving centre".into());}
            let mut edge=face.iter().filter(|&&p|p!=(2,2)).copied();
            let a=edge.next().ok_or("E_BINDING: exact membrane perimeter vertex")?;
            let z=edge.next().ok_or("E_BINDING: exact adjacent membrane perimeter vertex")?;
            let fixed=if a.0==z.0{0}else if a.1==z.1{1}else{return Err("E_EVIDENCE: membrane cannot overlap a perimeter facet or use a diagonal instead of an edge".into());};
            if !edges.insert((a,z)){return Err("E_EVIDENCE: duplicate original membrane perimeter edge".into());}
            let projected=width[1-fixed].mul(half[fixed]).mul(e(0.5));
            // Exact barycentric hat: integral factors 1/3 and 1/6;
            // its constant gradient's magnitude is the reciprocal height.
            integral[0]=integral[0].add(projected.div(e(3.)));
            integral[1]=integral[1].add(projected.div(e(6.)));
            integral[2]=integral[2].add(projected.div(half[fixed].square()));
        }
        let w=high[basis[0]]-low[basis[0]];let h=high[basis[1]]-low[basis[1]];
        let area=domain.area[axis];
        let analytic=[area/3.,area/6.,2.*(w/h+h/w)];
        for (actual,expected) in integral.into_iter().zip(analytic){
            if !expected.is_finite()||expected<=0.||!inside(actual.sub(e(expected)).div(e(expected)),error){
                return Err("E_EVIDENCE: independently integrated original membrane area, modal mass or prestress gradient changes its signed analytical coefficients".into());
            }
        }
        return Ok((moved,Some([analytic[0],analytic[1],analytic[2],half[0].low.min(half[1].low)])));
    }
}

fn confirm(p:&Plan<'_>,s:&State,proof:Ledger,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let error=p.energy(s,b,c)?.sub(p.energy(&p.initial,b,c)?).sub(proof.source).add(proof.loss);
    if !error.defined||error.low>proof.absolute.high||error.high< -proof.absolute.high{
        return Err("E_EVIDENCE: independently decoded full environmental energy disagrees with retained work and loss".into());
    }
    Ok(())
}
fn conservation(p:&Plan<'_>,s:&State,proof:Ledger,transport:&Transport,frames:Vec<Value>,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    confirm(p,s,proof,b,c)?;
    let continuity=transport.report(p,s,frames.len(),b,c)?;
    b.reserve(4096)?;
    let mut observation=json!({"state":"native-3d-small-signal-pressure-and-reciprocal-diaphragm",
        "environmentPressureSchema":SCHEMA,"closureRequired":false,"verifiedSubsteps":proof.count,
        "actualCellCount":p.cells.len(),"actualInteriorFluxCount":p.faces.len(),"actualAbsorbingFaceCount":p.outlets.len(),
        "actualDiaphragms":p.panels.iter().map(|r|r.component).collect::<Vec<_>>(),
        "initialEnergyJoules":row(p.energy(&p.initial,b,c)?),"verifiedTerminalEnergyJoules":row(p.energy(s,b,c)?),
        "mechanicalEnergy":proof.wire(p),"fluidContinuity":continuity,"exactSourceClock":&p.times[..=frames.len()],"frames":frames,
        "scope":"linear heterogeneous compressible pressure exchange; verified perturbation work, not nonlinear flow or pressure-wave visual raster equivalence"});
    if !p.initial_motion.is_null(){observation["originalInitialPressureBoundaryMotion"]=super::super::copy(&p.initial_motion,b,c)?;}
    let rigid=p.rigid_topology(b,c)?;
    if !rigid.is_null(){observation["originalRigidPressureApertures"]=rigid;}
    let topology=p.interior_topology(b,c)?;
    if !topology.is_null(){observation["reciprocalInteriorDiaphragms"]=topology;}
    let membranes=p.membrane_topology(b,c)?;
    if !membranes.is_null(){observation["tensionedMembraneTopology"]=membranes;}
    let screens=p.screen_topology(b,c)?;
    if !screens.is_null(){observation["passiveInteriorScreenTopology"]=screens;}
    if p.replay.is_some(){
        observation["acousticReplay"]=json!({"schema":REPLAY,"geometrySegments":proof.count.checked_mul(2)
            .ok_or("E_LIMIT: actual completed pressure replay count")?,"continuousGeometryClaim":"verified-native-cubic-midpoint-sweeps",
            "pressureFieldClaim":"operator-split samples, not simultaneous exact continuous solution"});
    }
    Ok(observation)
}
pub(super) fn animate(program:&Value,source:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let p=Plan::read(program,source,b,c)?;
    let mut s=State::read(&p.initial.wire(),&p,b,c)?;
    let mut proof=Ledger::empty();
    let mut transport=Transport::new(&p,b)?;
    let mut frames=Vec::new();let mut native=Vec::new();
    b.reserve(bytes(p.times.len()-1,256)?)?;
    frames.try_reserve_exact(p.times.len()-1)?;native.try_reserve_exact(p.times.len()-1)?;
    let mut last=super::super::copy(&source["initial"],b,c)?;
    for step in 0..p.times.len()-1{
        let (frame,signal)=p.interval(step,&mut s,&mut proof,&mut transport,&last,program,b,c)?;
        last=super::super::copy(&frame["state"],b,c)?;
        native.push(frame);frames.push(signal);
    }
    let conservation=conservation(&p,&s,proof,&transport,frames,b,c)?;
    Ok(json!({"state":last,"initial":source["initial"],"frames":native,"converged":true,"conservation":conservation}))
}
pub(super) fn stage(program:&Value,input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let source=&input["source"];let prior=&input["frontier"];
    let p=Plan::read(program,source,b,c)?;
    let identity=super::super::integration::journal_digest(program,source,b,c)?;
    let (step,mut s,mut proof,mut transport,mut frames,last)=if prior.is_null(){
        (0,State::read(&p.initial.wire(),&p,b,c)?,Ledger::empty(),Transport::new(&p,b)?,Vec::new(),super::super::copy(&source["initial"],b,c)?)
    }else{
        let i=size(&prior["sourceStep"])?;
        let retained=&prior["conservation"];
        let frames=array(&retained["frames"])?;
        if !(1..p.times.len()-1).contains(&i)||prior["schema"]!=FRONTIER||prior["planDigest"]!=identity||
            retained["environmentPressureSchema"]!=SCHEMA||prior["clock"]!=p.times[i]||
            retained["originalInitialPressureBoundaryMotion"]!=p.initial_motion||
            retained["originalRigidPressureApertures"]!=p.rigid_topology(b,c)?||
            retained["reciprocalInteriorDiaphragms"]!=p.interior_topology(b,c)?||
            retained["tensionedMembraneTopology"]!=p.membrane_topology(b,c)?||
            retained["passiveInteriorScreenTopology"]!=p.screen_topology(b,c)?||
            retained["exactSourceClock"].as_array().is_none_or(|r|r.as_slice()!=&p.times[..=i])||
            frames.len()!=i||frames[i-1]["time"]!=p.times[i]||frames[i-1]["mechanicalState"]!=prior["state"]||
            frames[i-1]["pressureState"]!=prior["pressureState"]{
            return Err("E_BINDING: stale, mismatched or incomplete environmental pressure checkpoint".into());
        }
        let s=State::read(&prior["pressureState"],&p,b,c)?;
        let phase=super::super::vector(&prior["state"]["coordinates"],p.rest.len(),b)?;
        if p.presentation(&s,b,c)?!=phase{return Err("E_BINDING: recovered pressure-driven diaphragm does not match its exact native visual key".into());}
        let proof=Ledger::read(&retained["mechanicalEnergy"],&p)?;
        if proof.count!=p.elapsed_ticks(i,b,c)?||size(&retained["verifiedSubsteps"])?!=proof.count{
            return Err("E_CLOCK: actual cumulative environmental pressure work clock".into());
        }
        if let Some(policy)=&p.replay{
            let actual_velocity=super::super::vector(&prior["state"]["velocity"],p.rest.len(),b)?;
            let local=&retained["acousticReplay"];
            let segments=proof.count.checked_mul(2).ok_or("E_LIMIT: recovered acoustic midpoint replay segment count")?;
            if p.presentation_velocity(&s,b,c)?!=actual_velocity||local["schema"]!=REPLAY||segments>policy.max_segments||
                size(&local["geometrySegments"])?!=segments{
                return Err("E_BINDING: recovered acoustic phase no longer matches the actual native cubic terminal tangent or clock".into());
            }
        }else if !retained["acousticReplay"].is_null(){
            return Err("E_BINDING: recovered linear pressure plan cannot substitute midpoint playback authority".into());
        }
        confirm(&p,&s,proof,b,c)?;
        let transport=Transport::reopen(&p,&retained["fluidContinuity"],b,c)?;
        b.with_live_scope(|b|->Result<()>{
            if transport.report(&p,&s,i,b,c)?!=retained["fluidContinuity"]{
                return Err("E_EVIDENCE: retained original environmental volume continuity or circuit changed after reopen".into());
            }
            Ok(())
        })?;
        let copied=frames.iter().map(|r|super::super::copy(r,b,c)).collect::<Result<Vec<_>>>()?;
        (i,s,proof,transport,copied,super::super::copy(&prior["state"],b,c)?)
    };
    let (frame,snapshot)=p.interval(step,&mut s,&mut proof,&mut transport,&last,program,b,c)?;
    b.reserve(256)?;frames.try_reserve(1)?;
    frames.push(snapshot);
    let conservation=conservation(&p,&s,proof,&transport,frames,b,c)?;
    if step+2==p.times.len(){
        Ok(json!({"complete":true,"frame":frame,"frontier":null,"conservation":conservation,"solution":null}))
    }else{
        let frontier=json!({"schema":FRONTIER,"planDigest":identity,"sourceStep":step+1,"clock":p.times[step+1],"state":frame["state"],
            "pressureState":s.wire(),"conservation":conservation});
        Ok(json!({"complete":false,"frame":frame,"frontier":frontier,"conservation":null,"solution":null}))
    }
}

#[cfg(test)]
mod authored_fixtures{
    use super::*;
    fn source()->Value{
        let p=[[2.,0.,0.],[2.,1.,0.],[2.,1.,1.],[2.,0.,1.]];
        let mut bindings=Vec::new();let mut vertices=Vec::new();
        for v in 0..4{
            for a in 0..3{bindings.push(json!({"kind":"component","id":"membrane","vertex":v,"axis":a,"unit":"m","frame":"world"}));}
            vertices.push(json!({"id":{"component":"membrane","vertex":v},"source":{"component":"membrane","vertex":v},
                "position":(0..3).map(|a|json!({"op":"coordinate","index":3*v+a})).collect::<Vec<_>>() }));
        }
        let triangles=[[0,1,2],[0,2,3]].into_iter().enumerate().map(|(i,p)|json!({
            "id":{"component":"membrane","triangle":i},"source":{"component":"membrane","triangle":i},
            "vertices":p,"thickness":0.})).collect::<Vec<_>>();
        json!({"channel":{"schema":SCHEMA,"dimensions":[2,1,1],"originMetres":[0,0,0],"cellSizeMetres":[1,1,1],
                    "cells":[{"densityKgPerCubicMetre":1,"bulkModulusPascals":4,"initialPressurePascals":0.02},
                    {"densityKgPerCubicMetre":1,"bulkModulusPascals":4,"initialPressurePascals":0}],
                    "blockedInteriorFaces":[],"absorbingExteriorFaces":[{"cell":0,"axis":0,"side":"lower"}],
                    "volumeFlowSources":[{"cell":0,"cubicMetresPerSecondByInterval":[0.01,0]}],
                    "diaphragms":[{"component":"membrane","cell":1,"axis":0,"side":"upper","massKg":1,
                        "stiffnessNewtonsPerMetre":1,"dampingNewtonSecondsPerMetre":0.2,"maximumTravelMetres":0.1}],
                    "initialInteriorFaceVelocityMetresPerSecond":[0],"maximumSubstepSeconds":0.03125,
                    "maximumLocalEnergyResidualJoules":1e-12,"maximumCumulativeEnergyResidualJoules":1e-10,
                    "maximumLocalDimensionlessLawResidual":1e-12},
                "times":[{"numerator":0,"denominator":1},{"numerator":1,"denominator":8},{"numerator":1,"denominator":4}],
                "trajectory":{"interpolation":"linear"},"periodic":false,"collidingNativeSurface":true,
                "coordinates":12,"bindings":bindings,"initial":{"coordinates":p.into_iter().flatten().collect::<Vec<_>>(),
                    "velocity":vec![0.;12],"multipliers":[]},
                "collisionGeometry":{"schema":"asterion.mechanical-collision-geometry/1","frame":"world","positionUnit":"m",
                    "sourceBindings":bindings,"vertices":vertices,"triangles":triangles,
                    "surfacePhysics":{"membrane":{"domain":"surface"}}}})
    }
    fn grant()->Value{
        json!({"fluid":{"environmentPressurePolicy":{"schema":SCHEMA,"maximumSubsteps":48,"maximumCells":8,
                "maximumSoundSpeedMetresPerSecond":4.,"maximumSubstepSeconds":0.0625,"maximumPressureFractionOfBulkModulus":0.02,
                "maximumVelocityFractionOfSoundSpeed":0.03,"maximumLocalEnergyResidualJoules":1e-10,
                "maximumCumulativeEnergyResidualJoules":1e-8,"maximumLocalDimensionlessLawResidual":1e-10,
                "maximumVolumeFlowCubicMetresPerSecond":0.02}},
            "maximumExpressionNodes":16,"maximumExpressionDepth":4,
            "continuous":{"maximumIntervals":32,"maximumDepth":8,"minimumParameterWidth":0.01,"scaledTolerance":0.},
            "collision":{"maximumVertices":8,"maximumTriangles":4,"maximumPairs":16,"leafTriangles":2,"maximumCoverageCells":32,
                "maximumDepth":8,"maximumIntervals":32,"minimumParameterWidth":0.01}})
    }
    #[test]
    fn ordinary_native_pressure_propagates_and_moves_original_panel_with_independent_work(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<28);
        let program=grant();let source=source();
        let native=animate(&program,&source,&mut b,&c).unwrap();
        let energy=&native["conservation"]["mechanicalEnergy"];
        let signal=&native["conservation"]["frames"][1]["pressureState"];
        assert!(real(&signal["cellPressurePascals"][1]).unwrap()>0.);
        assert!(real(&signal["interiorFaceVelocityMetresPerSecond"][0]).unwrap()>0.);
        assert!(real(&native["frames"][1]["state"]["coordinates"][0]).unwrap()>2.);
        assert!(real(&energy["signedVolumeFlowSourceWorkJoules"][0]).unwrap()>0.);
        assert!(real(&energy["passiveAbsorptionAndPanelDampingLossJoules"][0]).unwrap()>0.);
        let first=stage(&program,&json!({"source":source,"frontier":null}),&mut b,&c).unwrap();
        let finished=stage(&program,&json!({"source":source,"frontier":first["frontier"]}),&mut b,&c).unwrap();
        assert_eq!(finished["frame"],native["frames"][1]);
        assert_eq!(finished["conservation"],native["conservation"]);
        let mut stale=first["frontier"].clone();
        stale["conservation"]["mechanicalEnergy"]["signedVolumeFlowSourceWorkJoules"]=json!([0.1,0.1]);
        assert!(stage(&program,&json!({"source":source,"frontier":stale}),&mut b,&c).is_err());
        let mut gap=source.clone();
        gap["channel"]["blockedInteriorFaces"]=json!([{"lowerCell":0,"axis":0}]);
        gap["channel"]["initialInteriorFaceVelocityMetresPerSecond"]=json!([]);
        let blocked=animate(&program,&gap,&mut b,&c).unwrap();
        assert_eq!(real(&blocked["frames"][1]["state"]["coordinates"][0]).unwrap(),2.);
    }
    #[test]
    fn independent_circuit_volume_closes_exact_non_dyadic_ports_and_rejects_forged_reopen(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<29);
        let mut program=grant();let mut input=source();
        program["schema"]=json!("asterion.mechanics/1");
        program["numericPolicy"]=json!("strict-reference-v1");
        program["operation"]=json!("conserved-liquid-channel");
        input["times"]=json!([{"numerator":0,"denominator":1},{"numerator":1,"denominator":7},{"numerator":2,"denominator":7}]);
        input["channel"]["volumeFlowSources"][0]["cubicMetresPerSecondByInterval"]=json!([0.01,-0.005]);
        let ordinary=crate::owned_mechanics::execute(&program,&input,&mut b,&c).unwrap();
        let result=&ordinary["conservation"]["fluidContinuity"];
        assert_eq!(result["cellToCircuit"],json!([0,0]));
        let proof=&result["circuits"][0];
        let encloses=|v:&Value,x:f64|real(&v[0]).unwrap()<=x&&x<=real(&v[1]).unwrap();
        assert!(encloses(&proof["exactAuthoredSourceCubicMetres"],0.005/7.));
        assert!(real(&proof["signedOutgoingAbsorberCubicMetres"][0]).unwrap()>0.);
        // Independently total the terminal gauge compressions and the
        // physical X displacement of the whole original exterior panel.
        let last=&ordinary["conservation"]["frames"][1];
        let p=&last["pressureState"]["cellPressurePascals"];
        let displacement=real(&last["mechanicalState"]["coordinates"][0]).unwrap()-2.;
        let actual=(real(&p[0]).unwrap()+real(&p[1]).unwrap())/4.+displacement;
        let residual=actual-0.02/4.-0.005/7.+real(&proof["signedOutgoingAbsorberCubicMetres"][0]).unwrap();
        assert!(residual.abs()<1e-13);
        program["operation"]=json!("conserved-liquid-channel-stage");
        let first=crate::owned_mechanics::execute(&program,&json!({"source":input,"frontier":null}),&mut b,&c).unwrap();
        let second=crate::owned_mechanics::execute(&program,&json!({"source":input,"frontier":first["frontier"]}),&mut b,&c).unwrap();
        assert_eq!(second["frame"],ordinary["frames"][1]);
        assert_eq!(second["conservation"],ordinary["conservation"]);
        for key in ["numericallyIntegratedSourceCubicMetres","signedOutgoingAbsorberCubicMetres","absoluteLocalContinuityDefectBoundCubicMetres"]{
            let mut corrupted=first["frontier"].clone();
            corrupted["conservation"]["fluidContinuity"]["circuits"][0][key]=json!([0.1,0.1]);
            assert!(crate::owned_mechanics::execute(&program,&json!({"source":input,"frontier":corrupted}),&mut b,&c).is_err());
        }
    }
    #[test]
    fn ordinary_original_pressure_translates_every_independently_covered_aperture_vertex(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<26,1<<29);
        let mut program=grant();let mut input=source();
        let two_faces=super::super::animate(&program,&input,&mut b,&c).unwrap();
        input["coordinates"]=json!(15);
        input["initial"]["coordinates"].as_array_mut().unwrap().extend([json!(2.),json!(0.375),json!(0.)]);
        input["initial"]["velocity"].as_array_mut().unwrap().extend([json!(0.),json!(0.),json!(0.)]);
        for axis in 0..3{
            input["bindings"].as_array_mut().unwrap().push(json!({
                "kind":"component","id":"membrane","vertex":4,"axis":axis,"frame":"world","unit":"m"}));
        }
        input["collisionGeometry"]["sourceBindings"]=input["bindings"].clone();
        input["collisionGeometry"]["vertices"].as_array_mut().unwrap().push(json!({
            "id":{"component":"membrane","vertex":4},"source":{"component":"membrane","vertex":4},
            "position":[{"op":"coordinate","index":12},{"op":"coordinate","index":13},{"op":"coordinate","index":14}]}));
        input["collisionGeometry"]["triangles"]=json!([[0,4,3],[4,2,3],[4,1,2]].into_iter().enumerate()
            .map(|(i,p)|json!({"id":{"component":"membrane","triangle":i},"source":{"component":"membrane","triangle":i},
                "vertices":p,"thickness":0.})).collect::<Vec<_>>());
        program["schema"]=json!("asterion.mechanics/1");
        program["numericPolicy"]=json!("strict-reference-v1");
        program["operation"]=json!("conserved-liquid-channel");
        let direct=crate::owned_mechanics::execute(&program,&input,&mut b,&c).unwrap();
        let bound=&direct["conservation"]["originalRigidPressureApertures"][0];
        assert_eq!(bound["movedOriginalNormalCoordinates"],json!([0,3,6,9,12]));
        assert_eq!(bound["areaSquareMetres"],1.);
        for i in 0..2{
            let posed=&direct["frames"][i]["state"]["coordinates"];
            assert_eq!(posed[12],posed[0]);
            assert_eq!(posed[13],0.375);
            assert!(real(&posed[12]).unwrap()>2.);
            assert_eq!(direct["conservation"]["frames"][i]["pressureState"],two_faces["conservation"]["frames"][i]["pressureState"]);
        }
        program["operation"]=json!("conserved-liquid-channel-stage");
        let first=crate::owned_mechanics::execute(&program,&json!({"source":input,"frontier":null}),&mut b,&c).unwrap();
        let last=crate::owned_mechanics::execute(&program,&json!({"source":input,"frontier":first["frontier"]}),&mut b,&c).unwrap();
        assert_eq!(last["frame"],direct["frames"][1]);assert_eq!(last["conservation"],direct["conservation"]);
        let mut stale=first["frontier"].clone();
        stale["conservation"]["originalRigidPressureApertures"][0]["movedOriginalNormalCoordinates"][4]=json!(14);
        assert!(crate::owned_mechanics::execute(&program,&json!({"source":input,"frontier":stale}),&mut b,&c).is_err());

        program["operation"]=json!("conserved-liquid-channel");
        let mut missing=input.clone();
        // No change to input source facts or whole-rectangle bounding box:
        // remove one actual enrolled interior triangle and observe refusal.
        missing["collisionGeometry"]["triangles"].as_array_mut().unwrap().remove(1);
        assert!(crate::owned_mechanics::execute(&program,&missing,&mut b,&c).is_err());
        let mut overlapped=input.clone();
        overlapped["collisionGeometry"]["triangles"][1]["vertices"]=json!([4,1,2]);
        assert!(crate::owned_mechanics::execute(&program,&overlapped,&mut b,&c).is_err());
        let mut lifted=input.clone();
        lifted["initial"]["coordinates"][12]=json!(2.0001);
        assert!(crate::owned_mechanics::execute(&program,&lifted,&mut b,&c).is_err());
    }
    #[test]
    fn captured_moving_original_aperture_itself_excites_a_quiet_pressure_field_through_recovery(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<29);
        let mut input=source();let mut program=grant();
        let pin="0123456789abcdef".repeat(4);
        input["channel"]["cells"][0]["initialPressurePascals"]=json!(0.);
        input["channel"]["absorbingExteriorFaces"]=json!([]);
        input["channel"]["volumeFlowSources"]=json!([]);
        for lane in [0,3,6,9]{input["initial"]["velocity"][lane]=json!(0.01);}
        input["channel"]["initialDiaphragmVelocityEvidence"]=json!([{"component":"membrane","captureSha256":pin}]);
        input["trajectory"]["interpolation"]=json!("cubic-hermite");
        program["schema"]=json!("asterion.mechanics/1");
        program["numericPolicy"]=json!("strict-reference-v1");
        program["operation"]=json!("conserved-liquid-channel");
        program["fluid"]["environmentPressurePolicy"]["midpointReplayPolicy"]=json!({"schema":REPLAY,"maximumSegments":32,
            "maximumMidpointPositionDefectMetres":1e-12,"maximumMidpointSpeedDefectMetresPerSecond":1e-10});
        assert!(crate::owned_mechanics::execute(&program,&input,&mut b,&c).is_err());
        program["fluid"]["environmentPressurePolicy"]["initialDiaphragmMotionPolicy"]=json!({
            "schema":"asterion.source-metered-pressure-boundary-velocity/1","maximumObservations":1,"maximumUncertaintyMetresPerSecond":0.0001,
            "observations":[{"component":"membrane","captureSha256":pin,"time":{"numerator":0,"denominator":1},
            "observedOutwardNormalVelocityMetresPerSecond":0.01001,"uncertaintyMetresPerSecond":0.00002}]});
        let direct=crate::owned_mechanics::execute(&program,&input,&mut b,&c).unwrap();
        assert_eq!(direct["initial"],input["initial"]);
        let last=&direct["conservation"]["frames"][1]["pressureState"]["cellPressurePascals"];
        assert!(real(&last[0]).unwrap()<0.&&real(&last[1]).unwrap()<0.);
        let initial=&direct["conservation"]["initialEnergyJoules"];
        let work=0.5*0.01f64.powi(2);
        assert!(real(&initial[0]).unwrap()<=work&&work<=real(&initial[1]).unwrap());
        assert_eq!(direct["conservation"]["mechanicalEnergy"]["signedVolumeFlowSourceWorkJoules"],json!([0.,0.]));
        let receipt=&direct["conservation"]["originalInitialPressureBoundaryMotion"]["observations"][0];
        assert_eq!(receipt["captureSha256"],pin);
        assert_eq!(receipt["consumedOutwardNormalVelocityMetresPerSecond"],0.01);
        assert_eq!(receipt["rawMediaDecodedByPressureKernel"],false);
        let mut unowned=input.clone();unowned["initial"]["velocity"][1]=json!(0.01);
        let mut one_lane=input.clone();one_lane["initial"]["velocity"][9]=json!(0.00999);
        let mut wrong_pin=input.clone();wrong_pin["channel"]["initialDiaphragmVelocityEvidence"][0]["captureSha256"]=json!("1".repeat(64));
        let mut wrong_meter=input.clone();
        for lane in [0,3,6,9]{wrong_meter["initial"]["velocity"][lane]=json!(0.03);}
        for bad in [unowned,one_lane,wrong_pin,wrong_meter]{
            assert!(crate::owned_mechanics::execute(&program,&bad,&mut b,&c).is_err());
        }

        program["operation"]=json!("conserved-liquid-channel-stage");
        let first=crate::owned_mechanics::execute(&program,&json!({"source":input,"frontier":null}),&mut b,&c).unwrap();
        let last=crate::owned_mechanics::execute(&program,&json!({"source":input,"frontier":first["frontier"]}),&mut b,&c).unwrap();
        assert_eq!(last["frame"],direct["frames"][1]);assert_eq!(last["conservation"],direct["conservation"]);
        let mut corrupt=first["frontier"].clone();
        corrupt["conservation"]["originalInitialPressureBoundaryMotion"]["observations"][0]["consumedOutwardNormalVelocityMetresPerSecond"]=json!(0.);
        assert!(crate::owned_mechanics::execute(&program,&json!({"source":input,"frontier":corrupt}),&mut b,&c).is_err());
    }
    #[test]
    fn original_midpoint_half_keys_replay_actual_pressure_tangents_before_and_after_resume(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<30);
        let mut source=source();
        source["trajectory"]["interpolation"]=json!("cubic-hermite");
        assert!(super::super::animate(&grant(),&source,&mut b,&c).is_err());
        let mut program=grant();
        program["fluid"]["environmentPressurePolicy"]["midpointReplayPolicy"]=json!({"schema":REPLAY,"maximumSegments":32,
            "maximumMidpointPositionDefectMetres":1e-12,"maximumMidpointSpeedDefectMetresPerSecond":1e-10});
        let ordinary=super::super::animate(&program,&source,&mut b,&c).unwrap();
        let pieces=ordinary["frames"][0]["segmentFrames"].as_array().unwrap();
        assert_eq!(pieces.len(),8);
        assert_eq!(pieces[0]["integration"]["sourceClock"]["end"],json!({"numerator":1,"denominator":64}));
        let mut start=&source["initial"];let mut found_non_chord=false;
        for outer in ordinary["frames"].as_array().unwrap(){
            for piece in outer["segmentFrames"].as_array().unwrap(){
                let path=&piece["continuousVerification"]["path"];
                assert_eq!(path["kind"],"cubic-hermite-coordinate");
                let dt=real(&piece["integration"]["dt"]).unwrap();
                let n=|s:&Value,key:&str|real(&s[key][0]).unwrap();
                let end=&piece["state"];
                let dx=n(end,"coordinates")-n(start,"coordinates");
                let v0=n(start,"velocity");let v1=n(end,"velocity");
                assert!((dx-dt*(v0+v1)/2.).abs()<1e-13);
                found_non_chord|=(v1-dx/dt).abs()>1e-8;
                start=end;
            }
        }
        assert!(found_non_chord);
        assert_eq!(ordinary["conservation"]["acousticReplay"]["geometrySegments"],16);
        let paused=super::super::stage(&program,&json!({"source":source,"frontier":null}),&mut b,&c).unwrap();
        let resumed=super::super::stage(&program,&json!({"source":source,"frontier":paused["frontier"]}),&mut b,&c).unwrap();
        assert_eq!(resumed["frame"],ordinary["frames"][1]);
        assert_eq!(resumed["conservation"],ordinary["conservation"]);
        let mut corrupt=paused["frontier"].clone();
        corrupt["state"]["velocity"][0]=json!(0.01);
        let substituted=corrupt["state"].clone();
        corrupt["conservation"]["frames"][0]["mechanicalState"]=substituted;
        assert!(super::super::stage(&program,&json!({"source":source,"frontier":corrupt}),&mut b,&c).is_err());
        let mut count=paused["frontier"].clone();
        count["conservation"]["verifiedSubsteps"]=json!(3);
        count["conservation"]["acousticReplay"]["geometrySegments"]=json!(6);
        count["conservation"]["mechanicalEnergy"]["observedSubsteps"]=json!(3);
        assert!(super::super::stage(&program,&json!({"source":source,"frontier":count}),&mut b,&c).is_err());
        program["fluid"]["environmentPressurePolicy"]["midpointReplayPolicy"]["maximumSegments"]=json!(7);
        assert!(super::super::animate(&program,&source,&mut b,&c).is_err());
    }
    #[test]
    fn calibrated_original_membrane_flexes_its_centre_and_moves_only_modal_volume(){
        let mut program=grant();let mut input=source();
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<30);
        input["channel"]["diaphragms"][0]=json!({"component":"membrane","cell":1,"axis":0,"side":"upper",
            "maximumTravelMetres":0.05,"tensionedMembrane":{"schema":MEMBRANE,"material":"measured-film"}});
        input["channel"]["blockedInteriorFaces"]=json!([{"lowerCell":0,"axis":0}]);
        input["channel"]["initialInteriorFaceVelocityMetresPerSecond"]=json!([]);
        input["channel"]["absorbingExteriorFaces"]=json!([]);
        input["channel"]["volumeFlowSources"]=json!([]);
        input["channel"]["cells"][1]["initialPressurePascals"]=json!(0.035);
        input["coordinates"]=json!(15);
        input["initial"]["coordinates"].as_array_mut().unwrap().extend([json!(2.),json!(0.5),json!(0.5)]);
        input["initial"]["velocity"].as_array_mut().unwrap().extend([json!(0.),json!(0.),json!(0.)]);
        for axis in 0..3{input["bindings"].as_array_mut().unwrap().push(json!({
            "kind":"component","id":"membrane","vertex":4,"axis":axis,"frame":"world","unit":"m"}));}
        let original=input["bindings"].clone();
        input["collisionGeometry"]["sourceBindings"]=original;
        input["collisionGeometry"]["vertices"].as_array_mut().unwrap().push(json!({"id":{"component":"membrane","vertex":4},
            "source":{"component":"membrane","vertex":4},"position":(12..15).map(|i|json!({"op":"coordinate","index":i})).collect::<Vec<_>>() }));
        input["collisionGeometry"]["triangles"]=json!([[0,1,4],[1,2,4],[2,3,4],[3,0,4]].into_iter().enumerate()
            .map(|(i,face)|json!({"id":{"component":"membrane","triangle":i},
                "source":{"component":"membrane","triangle":i},"vertices":face,"thickness":0.})).collect::<Vec<_>>());
        assert!(super::super::animate(&program,&input,&mut b,&c).is_err());
        program["fluid"]["environmentPressurePolicy"]["tensionedMembranePolicy"]=json!({"schema":MEMBRANE,
            "maximumMaterials":3,"maximumModalIntegralRelativeError":1e-9,"maximumLinearSlopeMagnitude":0.16,
            "materials":[{"id":"measured-film","measurementSha256":"a".repeat(64),"arealMassKgPerSquareMetre":6.,
                "prestressNewtonsPerMetre":0.5,"arealDampingNewtonSecondsPerCubicMetre":0.3}]});
        let direct=super::super::animate(&program,&input,&mut b,&c).unwrap();
        let native=&direct["conservation"]["tensionedMembraneTopology"][0];
        assert_eq!(native["generalizedMassKg"],1.);
        assert_eq!(native["generalizedStiffnessNewtonsPerMetre"],2.);
        assert_eq!(native["normalCoordinate"],12);
        for frame in direct["conservation"]["frames"].as_array().unwrap(){
            let position=frame["mechanicalState"]["coordinates"].as_array().unwrap();
            let original=input["initial"]["coordinates"].as_array().unwrap();
            assert_eq!(&position[..12],&original[..12]);
            let x=real(&position[12]).unwrap()-2.;
            assert!(x>0.);
            let p=real(&frame["pressureState"]["cellPressurePascals"][1]).unwrap();
            assert!((p-(0.035-4.*x/3.)).abs()<1e-14);
        }
        let first=super::super::stage(&program,&json!({"source":input,"frontier":null}),&mut b,&c).unwrap();
        let resumed=super::super::stage(&program,&json!({"source":input,"frontier":first["frontier"]}),&mut b,&c).unwrap();
        assert_eq!(resumed["frame"],direct["frames"][1]);
        assert_eq!(resumed["conservation"],direct["conservation"]);
        let mut bad=first["frontier"].clone();
        bad["conservation"]["tensionedMembraneTopology"][0]["fixedPerimeter"]=json!(false);
        assert!(super::super::stage(&program,&json!({"source":input,"frontier":bad}),&mut b,&c).is_err());
        let mut offset=input.clone();
        offset["initial"]["coordinates"][13]=json!(0.4);
        assert!(super::super::animate(&program,&offset,&mut b,&c).is_err());
        let mut fictitious=input.clone();
        fictitious["channel"]["diaphragms"][0]["massKg"]=json!(2.);
        assert!(super::super::animate(&program,&fictitious,&mut b,&c).is_err());
    }
    #[test]
    fn solved_pressure_cubic_midpoint_plays_in_the_native_renderer_and_reopened_standard_glb(){
        use crate::scene_asset::{self,NativeAsset,NativeView,RenderBudget};
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<30);
        let mut input=source();
        input["trajectory"]["interpolation"]=json!("cubic-hermite");
        input["channel"]["cells"][1]["initialPressurePascals"]=json!(0.05);
        input["collisionGeometry"]["jointEnvelopes"]=json!([]);
        let mut program=grant();
        program["schema"]=json!("asterion.mechanics/1");
        program["numericPolicy"]=json!("strict-reference-v1");
        program["operation"]=json!("conserved-liquid-channel");
        program["fluid"]["environmentPressurePolicy"]["midpointReplayPolicy"]=json!({"schema":REPLAY,
            "maximumSegments":32,"maximumMidpointPositionDefectMetres":1e-12,"maximumMidpointSpeedDefectMetresPerSecond":1e-10});
        let solved=crate::owned_mechanics::execute(&program,&input,&mut b,&c).unwrap();
        // Use the same retained frames/fields that the ordinary E04
        // motion.flatten-solver-frames and motion.timeline operations consume.
        let pieces=solved["frames"].as_array().unwrap().iter()
            .flat_map(|outer|outer["segmentFrames"].as_array().unwrap()).cloned().collect::<Vec<_>>();
        let mut keys=vec![input["times"][0].clone()];let mut states=vec![solved["initial"].clone()];let mut segments=Vec::new();
        for piece in &pieces{
            let basis=&piece["integration"];
            keys.push(basis["sourceClock"]["end"].clone());states.push(piece["state"].clone());
            segments.push(json!({"sourceClock":basis["sourceClock"],"startTime":basis["startTime"],"dt":basis["dt"]}));
        }
        let vertices=states[0]["coordinates"].as_array().unwrap().chunks_exact(3).collect::<Vec<_>>();
        let mut scene=json!({"frame":"world","units":"m","matrixConvention":"row-major","skinConvention":"world-joint-times-inverse-bind",
            "componentCoordinates":"bind-world","joints":[],"inverse_bind_matrices":[],
            "components":[{"id":"membrane","vertices":vertices,"triangles":[[0,1,2],[0,2,3]],"material":0}],
            "materials":[{"id":"surface","base_color":[0.7,0.3,0.2,1.],"metallic":0.,"roughness":0.6}],
            "timeline":{"duration":keys.last().unwrap(),"times":keys,"channels":[],"cloth":[],"periodic":false,
                "units":{"position":"m","time":"s","rotation":"unit-quaternion-xyzw"},"timeUnit":"s","encoding":"rational",
                "coordinatePath":{"schema":"asterion.mechanical-coordinate-trajectory/1","interpolation":"cubic-hermite",
                    "bindings":input["bindings"],"states":states,"segments":segments}}});
        let geometry=&input["collisionGeometry"];
        let witness=crate::owned_mechanics::pose_binding::verify_continuous_binding(&scene["timeline"],&json!(pieces),geometry,&mut b,&c).unwrap();
        let segment_count=usize::try_from(witness["segments"].as_u64().unwrap()).unwrap();
        assert_eq!(segment_count,16);
        scene["timeline"]["coordinateProofBinding"]=witness;
        let track=&scene["timeline"]["coordinatePath"];
        let q=|key:usize,name:&str|real(&track["states"][key][name][0]).unwrap();
        let time=13./128.;
        let dt=1./64.;
        let expected_x=q(6,"coordinates")+(dt/2.)*q(6,"velocity")+(dt/8.)*(q(7,"velocity")-q(6,"velocity"));
        assert!(expected_x>2.00001);
        let view=json!({"time":time,"animation":0,"loopAnimation":false,"background":[0,0,0,0],
            "camera":{"projection":"perspective","position":[4.,0.5,0.5],"target":[2.,0.5,0.5],"up":[0.,1.,0.],
                "near":0.01,"far":10.,"verticalFovDegrees":50.},
            "lighting":{"ambient":[0.1,0.1,0.1],"directional":[{"direction":[1.,0.,0.],"radiance":[1.,1.,1.]}],
                "exposure":1.,"toneMap":"linear"}});
        let render_budget=RenderBudget::default();
        let mut work=0;
        let bind=json!({"maximumExpressionNodes":16,"maximumExpressionDepth":4,"absoluteMetres":1e-5,"relative":4e-6});
        let rendered=scene_asset::rasterize_native_scene_bound(&scene,&view,48,48,&render_budget,
            &|_,_,_|Err("E_EVIDENCE: fixture has no exterior resources".into()),&c,&mut work,Some((geometry,&bind))).unwrap();
        assert_eq!(rendered.metadata["collisionPositionBinding"]["state"],"observed-agreement");
        let codec=json!({"schema":"asterion.codec/1","format":"glb","input":"media","optionalMechanicalExport":true});
        let artifact=crate::owned_codec::encode(&codec,&json!({"media":scene}),&mut b,&c).unwrap();
        assert_eq!(artifact["state"],"available");
        let bounds=&artifact["status"]["morphShading"]["componentBounds"][0];
        assert_eq!(bounds["decodedGeometryUnresolvedVertexSegments"],0);
        assert_eq!(bounds["decodedGeometryBoundedVertexSegments"],segment_count*4);
        let raw=artifact["artifact"]["bytes"]["nativeBytes"].as_array().unwrap().iter()
            .map(|v|u8::try_from(v.as_u64().unwrap()).unwrap()).collect::<Vec<_>>();
        let decoded=gltf::Gltf::from_slice(&raw).unwrap();
        let animation=decoded.animations().next().unwrap();
        assert_eq!(animation.channels().next().unwrap().sampler().interpolation(),gltf::animation::Interpolation::CubicSpline);
        let portable=NativeAsset::load(&raw,&Value::Null,json!({}),&render_budget,&c).unwrap()
            .render(48,48,&NativeView::from_value(&view).unwrap(),&render_budget,&c).unwrap();
        let pixel=24*48+24;
        assert_ne!(rendered.face_ids[pixel],u32::MAX);
        assert_ne!(portable.face_ids()[pixel],u32::MAX);
        assert!((f64::from(rendered.depth[pixel])-(4.-expected_x)).abs()<4e-6);
        assert!((f64::from(portable.depth()[pixel])-(4.-expected_x)).abs()<4e-6);
    }

    #[test]
    fn original_moving_partition_couples_two_heterogeneous_pressure_reservoirs(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<25,1<<28);
        let mut source=source();
        source["channel"]["diaphragms"][0]["side"]=json!("interior");
        source["channel"]["diaphragms"][0]["cell"]=json!(0);
        source["channel"]["initialInteriorFaceVelocityMetresPerSecond"]=json!([]);
        source["channel"]["absorbingExteriorFaces"]=json!([]);
        source["channel"]["volumeFlowSources"]=json!([]);
        source["channel"]["cells"][1]=json!({"densityKgPerCubicMetre":2.,"bulkModulusPascals":6.,
            "initialPressurePascals":0.001});
        for v in [0,3,6,9]{source["initial"]["coordinates"][v]=json!(1.);}
        assert!(super::super::animate(&grant(),&source,&mut b,&c).is_err());
        let mut program=grant();
        program["fluid"]["environmentPressurePolicy"]["allowInteriorDiaphragms"]=json!(true);
        let ordinary=super::super::animate(&program,&source,&mut b,&c).unwrap();
        let topology=&ordinary["conservation"]["reciprocalInteriorDiaphragms"][0];
        assert_eq!(topology["lowerCell"],0);assert_eq!(topology["upperCell"],1);
        assert_eq!(topology["directInteriorFlux"],false);
        assert_eq!(ordinary["conservation"]["actualInteriorFluxCount"],0);
        let continuity=&ordinary["conservation"]["fluidContinuity"];
        assert_eq!(continuity["cellToCircuit"],json!([0,1]));
        for row in continuity["circuits"].as_array().unwrap(){
            assert_eq!(row["exactAuthoredSourceCubicMetres"],json!([0.,0.]));
            assert_eq!(row["signedOutgoingAbsorberCubicMetres"],json!([0.,0.]));
        }
        for key in ordinary["conservation"]["frames"].as_array().unwrap(){
            let delta=real(&key["mechanicalState"]["coordinates"][0]).unwrap()-1.;
            let pressure=&key["pressureState"]["cellPressurePascals"];
            assert!(delta>0.);
            // Integrate the two cell volume/compressibility laws independently
            // from the authentic rendered displacement, not a kernel receipt.
            assert!((real(&pressure[0]).unwrap()-(0.02-4.*delta)).abs()<1e-14);
            assert!((real(&pressure[1]).unwrap()-(0.001+6.*delta)).abs()<1e-14);
            for v in [3,6,9]{assert_eq!(key["mechanicalState"]["coordinates"][0],key["mechanicalState"]["coordinates"][v]);}
        }
        let first=super::super::stage(&program,&json!({"source":source,"frontier":null}),&mut b,&c).unwrap();
        let last=super::super::stage(&program,&json!({"source":source,"frontier":first["frontier"]}),&mut b,&c).unwrap();
        assert_eq!(last["frame"],ordinary["frames"][1]);
        assert_eq!(last["conservation"],ordinary["conservation"]);
        let mut bad=first["frontier"].clone();
        bad["conservation"]["reciprocalInteriorDiaphragms"][0]["upperCell"]=json!(0);
        assert!(super::super::stage(&program,&json!({"source":source,"frontier":bad}),&mut b,&c).is_err());
        let mut reverse=source.clone();
        reverse["channel"]["cells"][1]["initialPressurePascals"]=json!(0.03);
        let opposite=super::super::animate(&program,&reverse,&mut b,&c).unwrap();
        assert!(real(&opposite["frames"][1]["state"]["coordinates"][0]).unwrap()<1.);
        let mut duplicate=source.clone();
        duplicate["channel"]["blockedInteriorFaces"]=json!([{"lowerCell":0,"axis":0}]);
        assert!(super::super::animate(&program,&duplicate,&mut b,&c).is_err());
        let mut no_face=source.clone();
        no_face["channel"]["diaphragms"][0]["cell"]=json!(1);
        assert!(super::super::animate(&program,&no_face,&mut b,&c).is_err());
    }
    #[test]
    fn one_original_wide_plate_loads_four_distinct_reservoirs_and_reopens_its_shared_pose(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<29);
        let mut input=source();let mut program=grant();
        input["channel"]["dimensions"]=json!([2,2,1]);
        let pressure=[0.02,0.006,0.03,0.001];
        let modulus=[4.0,6.0,5.0,8.0];
        input["channel"]["cells"]=json!((0..4).map(|i|json!({"densityKgPerCubicMetre":2.,
            "bulkModulusPascals":modulus[i],"initialPressurePascals":pressure[i]})).collect::<Vec<_>>());
        input["channel"]["initialInteriorFaceVelocityMetresPerSecond"]=json!([]);
        input["channel"]["blockedInteriorFaces"]=json!([{"lowerCell":0,"axis":1},{"lowerCell":1,"axis":1}]);
        input["channel"]["absorbingExteriorFaces"]=json!([]);
        input["channel"]["volumeFlowSources"]=json!([]);
        input["channel"]["diaphragms"][0]["side"]=json!("interior");
        input["channel"]["diaphragms"][0]["cell"]=json!(0);
        input["channel"]["diaphragms"][0]["additionalCells"]=json!([2]);
        input["initial"]["coordinates"]=json!([1.,0.,0.,1.,2.,0.,1.,2.,1.,1.,0.,1.]);
        program["schema"]=json!("asterion.mechanics/1");
        program["numericPolicy"]=json!("strict-reference-v1");
        program["operation"]=json!("conserved-liquid-channel");
        program["fluid"]["environmentPressurePolicy"]["allowInteriorDiaphragms"]=json!(true);
        assert!(crate::owned_mechanics::execute(&program,&input,&mut b,&c).is_err());
        program["fluid"]["environmentPressurePolicy"]["maximumRigidDiaphragmFaces"]=json!(2);
        let direct=crate::owned_mechanics::execute(&program,&input,&mut b,&c).unwrap();
        assert_eq!(direct["conservation"]["fluidContinuity"]["cellToCircuit"],json!([0,1,2,3]));
        let whole=&direct["conservation"]["originalRigidPressureApertures"][0];
        assert_eq!(whole["areaSquareMetres"],2.);
        assert_eq!(whole["poseStatesPerPanel"],1);
        assert_eq!(whole["sharedRigidBodyPressureFaces"],json!([
            {"cell":0,"otherCell":1,"faceAreaSquareMetres":1.0},{"cell":2,"otherCell":3,"faceAreaSquareMetres":1.0}]));
        for key in direct["conservation"]["frames"].as_array().unwrap(){
            let x=real(&key["mechanicalState"]["coordinates"][0]).unwrap()-1.;
            assert!(x>0.);
            for vertex in [3,6,9]{assert_eq!(key["mechanicalState"]["coordinates"][vertex],key["mechanicalState"]["coordinates"][0]);}
            let full=&key["pressureState"]["panelDisplacementsAndVelocities"];
            assert_eq!(full.as_array().unwrap().len(),1);
            assert!((real(&full[0][0]).unwrap()-x).abs()<1e-15);
            let cells=&key["pressureState"]["cellPressurePascals"];
            for i in 0..4{
                let expected=pressure[i]+if i%2==0{-modulus[i]*x}else{modulus[i]*x};
                assert!((real(&cells[i]).unwrap()-expected).abs()<2e-14);
            }
        }
        program["operation"]=json!("conserved-liquid-channel-stage");
        let first=crate::owned_mechanics::execute(&program,&json!({"source":input,"frontier":null}),&mut b,&c).unwrap();
        let resumed=crate::owned_mechanics::execute(&program,&json!({"source":input,"frontier":first["frontier"]}),&mut b,&c).unwrap();
        assert_eq!(resumed["frame"],direct["frames"][1]);
        assert_eq!(resumed["conservation"],direct["conservation"]);
        let mut stale=first["frontier"].clone();
        stale["conservation"]["originalRigidPressureApertures"][0]["sharedRigidBodyPressureFaces"][1]["otherCell"]=json!(1);
        assert!(crate::owned_mechanics::execute(&program,&json!({"source":input,"frontier":stale}),&mut b,&c).is_err());
        program["operation"]=json!("conserved-liquid-channel");
        let mut competing=input.clone();
        competing["channel"]["blockedInteriorFaces"].as_array_mut().unwrap().push(json!({"lowerCell":2,"axis":0}));
        assert!(crate::owned_mechanics::execute(&program,&competing,&mut b,&c).is_err());
        let mut repeated=input.clone();
        repeated["channel"]["diaphragms"][0]["additionalCells"]=json!([0]);
        assert!(crate::owned_mechanics::execute(&program,&repeated,&mut b,&c).is_err());
    }
    #[test]
    fn original_static_screen_transmits_pressure_and_dissipates_material_work_across_recovery(){
        use sha2::{Digest,Sha256};
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<27,1<<29);
        let mut source=source();let mut program=grant();
        for vertex in 0usize..4{
            for axis in 0usize..3{
                source["bindings"].as_array_mut().unwrap().push(json!({
                    "kind":"component","id":"screen","vertex":vertex,"axis":axis,"unit":"m","frame":"world"}));
            }
            let original=source["initial"]["coordinates"].as_array().unwrap()[3*vertex..3*vertex+3].to_vec();
            source["initial"]["coordinates"].as_array_mut().unwrap().extend([json!(1.),original[1].clone(),original[2].clone()]);
            source["initial"]["velocity"].as_array_mut().unwrap().extend([json!(0.),json!(0.),json!(0.)]);
            source["collisionGeometry"]["vertices"].as_array_mut().unwrap().push(json!({
                "id":{"component":"screen","vertex":vertex},"source":{"component":"screen","vertex":vertex},
                "position":(0..3).map(|a|json!({"op":"coordinate","index":12+3*vertex+a})).collect::<Vec<_>>() }));
        }
        for (i,v) in [[4,5,6],[4,6,7]].into_iter().enumerate(){
            source["collisionGeometry"]["triangles"].as_array_mut().unwrap().push(json!({
                "id":{"component":"screen","triangle":i},"source":{"component":"screen","triangle":i},"vertices":v,"thickness":0.}));
        }
        source["collisionGeometry"]["surfacePhysics"]["screen"]=json!({"domain":"surface"});
        let bindings=source["bindings"].clone();
        source["collisionGeometry"]["sourceBindings"]=bindings;
        source["coordinates"]=json!(24);
        let open=super::super::animate(&program,&source,&mut b,&c).unwrap();
        let evidence="a".repeat(64);
        let mut digest=Sha256::new();
        digest.update(b"asterion.native-calibrated-acoustic-screen-observation-roster/1\0");digest.update(evidence.as_bytes());
        let inputs:[[f64;3];3]=[[0.0625,0.,0.125],[0.,0.125,0.0625],[-0.03125,0.0625,-0.03125]];
        let observations=inputs.into_iter().enumerate().map(|(i,[v,a,p])|{
            let id=format!("{:064x}",i+1);digest.update(id.as_bytes());digest.update([u8::from(i==2)]);
            for x in [v,a,p]{digest.update(x.to_le_bytes());}
            json!({"sourceSha256":id,"partition":if i==2{"held-out"}else{"construction"},
                "normalVelocityMetresPerSecond":v,"normalAccelerationMetresPerSecondSquared":a,"pressureDropPascals":p})
        }).collect::<Vec<_>>();
        let roster=format!("{:x}",digest.finalize());
        source["channel"]["passiveInteriorScreens"]=json!([{"schema":impedance::SCHEMA,"lowerCell":0,"axis":0,
            "component":"screen","resistancePascalSecondsPerMetre":2.,"addedMassKgPerSquareMetre":0.5,
            "calibrationEvidenceSha256":evidence,"observationRosterSha256":roster,"observations":observations}]);
        assert!(super::super::animate(&program,&source,&mut b,&c).is_err());
        program["fluid"]["environmentPressurePolicy"]["interiorScreenPolicy"]=json!({"schema":impedance::SCHEMA,"maximumScreens":1,
            "maximumPressureErrorPascals":1e-10,"maximumResistancePascalSecondsPerMetre":4.,"maximumAddedMassKgPerSquareMetre":3.,
            "maximumCalibrationObservations":4,"authorizedEvidence":[{"calibrationEvidenceSha256":evidence,"observationRosterSha256":roster}]});
        let screened=super::super::animate(&program,&source,&mut b,&c).unwrap();
        let peer_pressure=|output:&Value|real(&output["conservation"]["frames"][0]["pressureState"]["cellPressurePascals"][1]).unwrap();
        assert!(peer_pressure(&screened)>0.&&peer_pressure(&screened)<peer_pressure(&open));
        assert!(real(&screened["conservation"]["mechanicalEnergy"]["includedAcousticScreenLossJoules"][0]).unwrap()>0.);
        let pose=&screened["frames"][1]["state"]["coordinates"];
        assert!(real(&pose[0]).unwrap()>2.);
        for i in [12,15,18,21]{assert_eq!(pose[i],1.);}
        let first=super::super::stage(&program,&json!({"source":source,"frontier":null}),&mut b,&c).unwrap();
        let second=super::super::stage(&program,&json!({"source":source,"frontier":first["frontier"]}),&mut b,&c).unwrap();
        assert_eq!(second["frame"],screened["frames"][1]);assert_eq!(second["conservation"],screened["conservation"]);
        let mut mutated=source.clone();
        mutated["channel"]["passiveInteriorScreens"][0]["observations"][2]["pressureDropPascals"]=json!(0.2);
        assert!(super::super::animate(&program,&mutated,&mut b,&c).is_err());
        let mut stale=first["frontier"].clone();
        stale["conservation"]["passiveInteriorScreenTopology"][0]["normalVelocityStateIndex"]=json!(1);
        assert!(super::super::stage(&program,&json!({"source":source,"frontier":stale}),&mut b,&c).is_err());
    }
}
