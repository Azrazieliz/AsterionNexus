//! Finite-volume immersed rigid hull with two freely translating horizontal
//! degrees. Exact geometry has no rounded translated vertices: independently
//! clip the original shell into grid cells and both families of shared
//! vertical faces. An explicit fully submerged buoyancy grant can resolve
//! independent vertical body translation, not vertical fluid momentum or
//! angular response from the depth-averaged model.
use super::*;
use particle::{cross,displacement::{self,occupancy::{self,Column,WaterColumn,Wrench}}};
use crate::native_geometry::Triangle;

const SCHEMA:&str="asterion.native-reciprocal-immersed-planar-solid/1";
fn e(v:f64)->interval::Range{interval::Range::exact(v)}
use interval::Range;
#[path="owned_mechanics_fluid_planar_vertical.rs"]mod buoyancy;
#[path="owned_mechanics_fluid_planar_float.rs"]mod floating;
#[path="owned_mechanics_fluid_planar_bearing.rs"]mod bearing;
#[path="owned_mechanics_fluid_planar_rigid.rs"]mod rigid;
#[cfg(test)]
pub(super) use rigid::observation_rows;
fn inside(r:Range,eps:f64)->bool{r.defined&&r.low>= -eps&&r.high<=eps}
fn magnitude(r:Range)->f64{r.low.abs().max(r.high.abs())}
fn row(v:Range)->[f64;2]{[v.low,v.high]}
fn directed(v:&Value)->Result<Range>{
    let x=array(v)?;
    if x.len()!=2{return Err("E_BINDING: actual planar hull directed residual shape".into());}
    let r=Range::interval(real(&x[0])?,real(&x[1])?);
    if !r.defined{return Err("E_NUMERIC: valid planar hull directed residual".into());}
    Ok(r)
}
fn pair(v:&Value)->Result<[f64;2]>{
    let x=array(v)?;
    if x.len()!=2{return Err("E_BINDING: actual two-axis original hull planar state".into());}
    Ok([real(&x[0])?,real(&x[1])?])
}
#[derive(Clone,Copy,Debug,PartialEq)]
pub(super) struct State{position:[f64;2],velocity:[f64;2],vertical:Option<buoyancy::Phase>,yaw:Option<bearing::Phase>,rigid:Option<rigid::Phase>}
impl State{
    pub(super) fn wire(self)->Value{
        let mut v=json!({"horizontalDisplacementMetres":self.position,"horizontalVelocityMetresPerSecond":self.velocity});
        if let Some(phase)=self.vertical{v["verticalPhase"]=phase.wire();}
        if let Some(yaw)=self.yaw{v["fixedBearingPhase"]=yaw.wire();}
        if let Some(rigid)=self.rigid{v["spatialRigidPhase"]=rigid.wire();}
        v
    }
    pub(super) fn read(record:&Value)->Result<Self>{
        let vertical=record.get("verticalPhase").map(buoyancy::Phase::read).transpose()?;
        let yaw=record.get("fixedBearingPhase").map(bearing::Phase::read).transpose()?;
        let rigid=record.get("spatialRigidPhase").map(rigid::Phase::read).transpose()?;
        if record.as_object().is_none_or(|x|x.len()!=2+usize::from(vertical.is_some())+usize::from(yaw.is_some())+usize::from(rigid.is_some())){

            return Err("E_BINDING: exact authenticated planar hull phase".into());
        }
        Ok(Self{position:pair(&record["horizontalDisplacementMetres"])?,velocity:pair(&record["horizontalVelocityMetresPerSecond"])?,vertical,yaw,rigid})
    }
    fn height(self)->f64{self.rigid.map_or_else(||self.vertical.map_or(0.,|p|p.displacement),|p|p.vertical)}
    fn vertical_speed(self)->f64{self.rigid.map_or_else(||self.vertical.map_or(0.,|p|p.speed),|p|p.vertical_speed)}
}
pub(super) struct Resume<'a>{pub state:&'a Value,pub originals:&'a [Value]}
#[derive(Clone,Copy)]
struct Spec{mass:f64,density:f64,drag:f64,minimum:f64,speed:f64,volume_error:f64,work:f64,
    pressure:cross::pressure::Policy,drag_momentum:f64,drag_energy:f64,position_error:f64,vertical:Option<buoyancy::Policy>,yaw:Option<bearing::Policy>,rigid:Option<rigid::Policy>}
impl Spec{
    fn read(value:&Value,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Self>{
        let p=&program["fluid"]["immersedParticlePolicy"];
        let vertical=buoyancy::Policy::read(&value["verticalResponse"],p)?;
        let yaw=bearing::Policy::read(&value["angularResponse"],p)?;
        let body_mass=real(&value["massKg"])?;
        let rigid=rigid::Policy::read(&value["spatialRigidResponse"],p,body_mass,b,c)?;
        if value["schema"]!=SCHEMA||value.as_object().is_none_or(|v|v.len()!=12+usize::from(vertical.is_some())+usize::from(yaw.is_some())+usize::from(rigid.is_some()))||
            p["allowReciprocalPlanarSolid"]!=true||p["allowReciprocalCrossColumn"]!=true{
            return Err("E_SCOPE: signed genuine planar submerged-solid computation grant".into());
        }
        let s=Self{mass:body_mass,density:real(&value["liquidDensityKgPerCubicMetre"])?,
            drag:real(&value["dragKgPerSecond"])?,minimum:real(&value["minimumSubmersionMetres"])?,
            speed:real(&value["maximumSpeedMetresPerSecond"])?,volume_error:real(&value["maximumPartitionErrorCubicMetres"])?,
            work:real(&value["maximumUnresolvedPressureWorkJoules"])?,
            pressure:cross::pressure::Policy::read(&value["hydrostaticPressureRecovery"],p)?
                .ok_or("E_SCOPE: actual finite-mass planar hydrostatic recoil authority")?,
            drag_momentum:real(&p["maximumExchangeMomentumResidualNewtonSeconds"])?,
            drag_energy:real(&p["maximumExchangeEnergyResidualJoules"])?,
            position_error:real(&p["maximumExchangePositionResidualMetres"])?,vertical,yaw,rigid};
        if rigid.is_some()&&(vertical.is_some()||yaw.is_some()||s.drag!=0.){
            return Err("E_SCOPE: fully free isotropic rigid response cannot combine separate vertical, bearing or drag authority".into());
        }
        if yaw.is_some()&&(vertical.is_some()||s.drag!=0.){
            return Err("E_SCOPE: fixed bearing admits inviscid fully submerged pressure, not conflicting drag or body translation authority".into());
        }
        if [s.mass,s.density,s.minimum,s.speed,s.volume_error,s.work,s.drag_momentum,s.drag_energy,s.position_error].iter().any(|v|*v<=0.)||
            s.drag<0.||s.drag>real(&p["maximumDragKgPerSecond"])?||s.speed>real(&p["maximumReciprocalCrossColumnSpeedMetresPerSecond"])?||
            s.volume_error>real(&p["maximumCrossColumnPartitionErrorCubicMetres"])?||
            s.work>real(&p["maximumReciprocalCrossColumnUnresolvedPressureWorkJoules"])?{
            return Err("E_SCOPE: positive bounded original planar solid physical grants".into());
        }
        Ok(s)
    }
}
struct Face{lane:usize,a:usize,z:usize,level:f64,strip:[f64;2]}
pub(super) struct Hull<'a>{
    pub name:&'a str,pub entry:State,axes:[usize;2],vertical:usize,cells:Vec<usize>,columns:Vec<Column>,faces:Vec<Face>,
    geometry:displacement::Proof,bindings:Vec<(usize,usize,f64)>,extent:[[f64;2];3],limits:[[f64;2];2],
    area:f64,spec:Spec,spacing:[f64;2],bearing:Option<bearing::Binding>,rigid:Option<rigid::Binding>,
    stationary_obstacles:Vec<[Range;3]>,
}
// Only complete, independently signed static lateral baffle primitives
// can become physical hold obstacles. The separate hydraulic binding still
// verifies their original rectangles against the exact shared grid faces.
fn bind_stationary_obstacles(geometry:&Value,baffles:&Value,hull:&str,liquid:&str,program:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Vec<[Range;3]>>{
    use std::collections::BTreeSet;
    let triangles=array(&geometry["triangles"])?;
    let vertices=array(&geometry["vertices"])?;
    let result=b.with_live_scope(|b|->Result<_>{
        let mut wanted=BTreeSet::new();
        if !baffles.is_null(){
            if triangles.len()>size(&program["collision"]["maximumTriangles"])?||
                vertices.len()>size(&program["collision"]["maximumVertices"])?{
                return Err("E_BUDGET: original stationary physical hold obstacle geometry".into());
            }
            for row in array(baffles)?{
                let component=row["component"].as_str().filter(|v|!v.is_empty()&&*v!=hull&&*v!=liquid)
                    .ok_or("E_BINDING: independent stationary physical obstacle owner")?;
                if geometry["surfacePhysics"][component]["domain"]!="surface"{
                    return Err("E_SCOPE: stationary lateral obstacles require an original surface domain".into());
                }
                let faces=array(&row["triangles"])?;
                if faces.len()!=2{return Err("E_BINDING: original stationary obstacle face pair".into());}
                for face in faces{
                    b.charge(72,c)?;b.reserve(96)?;
                    if !wanted.insert((component,size(face)?)){
                        return Err("E_BINDING: original stationary physical obstacle face is reused".into());
                    }
                }
            }
        }
        let mut seen=BTreeSet::new();let mut result=Vec::new();
        b.reserve(bytes(wanted.len(),std::mem::size_of::<[Range;3]>())?)?;
        result.try_reserve_exact(wanted.len())?;
        for face in triangles{
            b.charge(48,c)?;
            let component=face["source"]["component"].as_str().ok_or("E_BINDING: original planar hull collision component")?;
            if component==hull||component==liquid{continue;}
            if !wanted.remove(&(component,size(&face["source"]["triangle"])?))||real(&face["thickness"])?!=0.{
                return Err("E_SCOPE: planar hull cannot ignore original obstructing collision surfaces".into());
            }
            let corners=array(&face["vertices"])?;
            if corners.len()!=3{return Err("E_BINDING: exact stationary physical obstacle triangle".into());}
            let mut low=[f64::INFINITY;3];let mut high=[f64::NEG_INFINITY;3];
            for index in corners{
                b.charge(128,c)?;
                let index=size(index)?;
                let vertex=vertices.get(index).ok_or("E_BINDING: original stationary physical obstacle corner")?;
                let xyz=array(&vertex["position"])?;
                if vertex["source"]["component"]!=component||xyz.len()!=3{
                    return Err("E_BINDING: exact independent original stationary obstacle XYZ source".into());
                }
                // Initially admit only finite literal world metres, never
                // a sampled position of a driven or time-based expression.
                for k in 0..3{
                    let q=real(&xyz[k])?;
                    low[k]=low[k].min(q);high[k]=high[k].max(q);
                }
                if !seen.contains(&index){b.reserve(64)?;seen.insert(index);}
            }
            result.push(std::array::from_fn(|k|Range::interval(low[k],high[k])));
        }
        if !wanted.is_empty(){return Err("E_BINDING: missing signed original stationary physical obstacle face".into());}
        for (i,v) in vertices.iter().enumerate(){
            b.charge(48,c)?;
            let component=v["source"]["component"].as_str().ok_or("E_BINDING: original planar hull collision component")?;
            if component!=hull&&component!=liquid&&!seen.contains(&i){
                return Err("E_SCOPE: planar hull cannot ignore original obstructing collision surfaces".into());
            }
        }
        Ok(result)
    })?;
    b.reserve(bytes(result.capacity(),std::mem::size_of::<[Range;3]>())?)?;
    Ok(result)
}
impl<'a> Hull<'a>{
    pub(super) fn read(input:&'a Value,program:&Value,vertical:usize,bindings:&[Value],positions:&[f64],velocity:&[f64],
        resume:Option<Resume<'_>>,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let channel=&input["channel"];let raw=&channel["immersedPlanarSolid"];
        if raw.is_null(){
            if resume.is_some(){return Err("E_BINDING: unauthored planar immersed hull recovery".into());}
            return Ok(None);
        }
        if input["periodic"]!=false||vertical>=3||channel["grid"].is_null()||channel["energyVerification"].is_null()||
            channel["momentumVerification"].is_null()||
            !channel["immersedFleet"].is_null()||!channel["immersedParticle"].is_null()||!channel["movingBottomCoupling"].is_null(){
            return Err("E_SCOPE: planar immersed solid needs one independent original shared unbaffled liquid domain".into());
        }
        let spec=Spec::read(raw,program,b,c)?;
        // This admits only candidates for the later original-geometry
        // exact wet-strip disjointness and shared-flux verification.
        let baffles=&channel["grid"]["stationaryBaffles"];
        if !baffles.is_null(){
            if !spec.rigid.is_some_and(|p|p.free_surface_error().is_some())||
                program["fluid"]["allowOriginalStationaryLateralBypass"]!=true{
                return Err("E_SCOPE: original stationary lateral baffles require signed six-axis free-surface hull authority".into());
            }
            let rows=array(baffles)?;
            if rows.is_empty(){return Err("E_BINDING: original stationary lateral baffles cannot be empty".into());}
            for row in rows{
                b.charge(32,c)?;
                if row["allowLateralBypass"]!=true||(!row["allowOvertopping"].is_null()&&row["allowOvertopping"]!=false){
                    return Err("E_SCOPE: mixed hull transport admits only original stationary non-overtopping lateral baffles".into());
                }
            }
        }
        let policy=&program["fluid"]["immersedParticlePolicy"];
        let name=raw["component"].as_str().filter(|s|!s.is_empty()).ok_or("E_BINDING: actual planar hull surface identity")?;
        let liquid=channel["component"].as_str().ok_or("E_BINDING: actual planar hull liquid surface identity")?;
        if name==liquid{return Err("E_BINDING: independent hull and liquid original exterior identities".into());}
        let mut horizontal=(0..3).filter(|v|*v!=vertical);
        let axes=[horizontal.next().ok_or("E_BINDING: original horizontal axes")?,horizontal.next().ok_or("E_BINDING: original horizontal axes")?];
        let raw_cells=array(&raw["cells"])?;
        let floating=spec.vertical.is_some_and(|s|s.floating.is_some());
        if (if floating{raw_cells.is_empty()}else{raw_cells.len()<4})||raw_cells.len()>size(&policy["maximumPlanarSolidCells"])?{
            return Err("E_LIMIT: signed native planar hull grid support".into());
        }
        b.reserve(bytes(raw_cells.len(),384)?)?;
        let mut cells=Vec::new();cells.try_reserve_exact(raw_cells.len())?;
        for cell in raw_cells{
            b.charge(42,c)?;
            let cell=size(cell)?;
            if cells.last().is_some_and(|p|*p>=cell){return Err("E_BINDING: complete strictly ordered native planar cell rectangle".into());}
            cells.push(cell);
        }
        let stationary_obstacles=bind_stationary_obstacles(&input["collisionGeometry"],baffles,name,liquid,program,b,c)?;
        let baseline=resume.as_ref().map(|r|r.originals);
        let mut entry=if let Some(row)=&resume{
            if row.originals.len()!=positions.len(){return Err("E_BINDING: exact original planar hull source extent".into());}
            State::read(row.state)?
        }else{State{position:[0.;2],velocity:[0.;2],vertical:spec.vertical.map(|_|buoyancy::Phase{displacement:0.,speed:0.}),
            yaw:spec.yaw.map(|_|bearing::Phase{angle:0.,omega:0.}),rigid:spec.rigid.map(|_|rigid::Phase::initial())}};
        if entry.vertical.is_some()!=spec.vertical.is_some()||entry.yaw.is_some()!=spec.yaw.is_some()||entry.rigid.is_some()!=spec.rigid.is_some(){return Err("E_BINDING: actual third hull translation degree changed in staged phase".into());}
        let solid=&raw["residentDisplacedSolid"];
        if solid.as_object().is_none_or(|v|v.len()!=2){
            return Err("E_BINDING: original planar shell cannot declare an independent pressure, yaw or support authority".into());
        }
        let geometry=displacement::Proof::read(solid,policy,input,name,cells[0],bindings,positions,baseline,
            &Value::Null,b,c)?;
        let mut extent=[[f64::INFINITY,f64::NEG_INFINITY];3];
        let mut route=Vec::new();let mut speeds=[None;2];let mut vertical_speed=None;
        for (i,v) in bindings.iter().enumerate(){
            b.charge(24,c)?;
            if v["id"]!=name{continue;}
            let world=size(&v["axis"])?;
            if world>=3||v["kind"]!="component"||v["frame"]!="world"||v["unit"]!="m"{
                return Err("E_BINDING: exact actual planar rigid exterior world coordinate".into());
            }
            let old=if let Some(source)=baseline{real(&source[i])?}else{positions[i]};
            extent[world][0]=extent[world][0].min(old);extent[world][1]=extent[world][1].max(old);
            if let Some(lane)=axes.iter().position(|&a|a==world){
                b.reserve(64)?;
                if spec.yaw.is_none()&&spec.rigid.is_none()&&old+entry.position[lane]!=positions[i]{return Err("E_BINDING: actual source planar pose was changed or restored with the wrong coordinates".into());}
                if baseline.is_none()&&speeds[lane].replace(velocity[i]).is_some_and(|v|v!=velocity[i]){
                    return Err("E_BINDING: original planar velocity must translate the complete rigid hull".into());
                }
                route.push((i,lane,old));
            }else if let Some(phase)=entry.vertical{
                b.reserve(64)?;
                if old+phase.displacement!=positions[i]||
                    baseline.is_none()&&vertical_speed.replace(velocity[i]).is_some_and(|v|v!=velocity[i]){
                    return Err("E_BINDING: original vertical hull pose or starting rigid velocity was substituted".into());
                }
                route.push((i,2,old));
            }else if spec.rigid.is_none()&&(positions[i]!=old||velocity[i]!=0.){
                return Err("E_SCOPE: planar hull without vertical authority maintains its original height".into());
            }
        }
        if extent.iter().any(|r|!r[0].is_finite()||!r[1].is_finite()||r[0]>=r[1]){
            return Err("E_BINDING: complete actual original planar immersed solid three-axis bounding geometry".into());
        }
        if baseline.is_none(){
            for i in 0..2{entry.velocity[i]=speeds[i].ok_or("E_BINDING: actual original planar hull velocity")?;}
            if let Some(p)=entry.vertical.as_mut(){p.speed=vertical_speed.ok_or("E_BINDING: original rigid hull vertical velocity")?;}
        }
        let bearing=if let (Some(p),Some(angle))=(spec.yaw,entry.yaw){
            Some(bearing::Binding::read(p,name,vertical,bindings,positions,baseline,velocity,angle,b,c)?)
        }else{None};
        let rigid=if let Some(p)=spec.rigid{
            Some(rigid::Binding::read(p,name,bindings,positions,baseline,velocity,axes,vertical,entry,
                geometry.cross_column_authority().0,spec.mass,&raw["spatialRigidResponse"],b,c)?)
        }else{None};
        Ok(Some(Self{name,entry,axes,vertical,cells,columns:Vec::new(),faces:Vec::new(),geometry,bindings:route,
            extent,limits:[[0.;2];2],area:0.,spec,spacing:[0.;2],bearing,rigid,stationary_obstacles}))
    }
    pub(super) fn locate(&mut self,grid:&Value,origin:[f64;2],spacing:[f64;2],b:&mut Budget,c:&AtomicBool)->Result<()>{
        let columns=size(&grid["columns"])?;let rows=size(&grid["rows"])?;
        if columns<2||rows<2||spacing.iter().any(|v|!v.is_finite()||*v<=0.){return Err("E_SCOPE: actual planar hull needs original positive two-axis grid spacing".into());}
        let first=self.cells[0];let last=*self.cells.last().ok_or("E_BINDING: exact planar hull support rectangle")?;
        let [x0,z0]=[first%columns,first/columns];let [x1,z1]=[last%columns,last/columns];
        let floating=self.spec.vertical.is_some_and(|p|p.floating.is_some());
        if x1<x0||z1<z0||(!floating&&(x1==x0||z1==z0))||z1>=rows||
            (x1-x0+1).checked_mul(z1-z0+1)!=Some(self.cells.len()){
            return Err("E_BINDING: complete original contiguous planar hull cell rectangle".into());
        }
        let width=x1-x0+1;
        self.columns.try_reserve_exact(self.cells.len())?;self.faces.try_reserve_exact(self.cells.len().checked_mul(2).ok_or("E_LIMIT: hull strip population")?)?;
        for(z,row)in (z0..=z1).enumerate(){for(x,col)in (x0..=x1).enumerate(){
            b.charge(80,c)?;
            let i=z*width+x;
            let at=row.checked_mul(columns).and_then(|n|n.checked_add(col)).ok_or("E_LIMIT: actual planar hull rectangle index")?;
            if self.cells[i]!=at{return Err("E_BINDING: actual planar hull cell rectangle omits an original interior cell".into());}
            let indices=[col,row];
            let extent=std::array::from_fn(|k|[origin[k]+(indices[k] as f64-0.5)*spacing[k],
                origin[k]+(indices[k] as f64+0.5)*spacing[k]]);
            if extent.iter().any(|r|!r[0].is_finite()||!r[1].is_finite()||r[0]>=r[1]){
                return Err("E_NUMERIC: actual planar hull cell world bounds".into());
            }
            self.columns.push(Column{axes:self.axes,extents:extent});
            if col<x1{self.faces.push(Face{lane:0,a:i,z:i+1,level:extent[0][1],strip:extent[1]});}
            if row<z1{self.faces.push(Face{lane:1,a:i,z:i+width,level:extent[1][1],strip:extent[0]});}
        }}
        for k in 0..2{
            let bounds=self.extent[self.axes[k]];
            let a=e(self.columns[0].extents[k][0]).sub(e(bounds[0]));
            let z=e(self.columns[self.columns.len()-1].extents[k][1]).sub(e(bounds[1]));
            if !a.defined||!z.defined||a.high>=z.low{return Err("E_EVIDENCE: original hull may not fit the two-axis wet region".into());}
            self.limits[k]=[a.high,z.low];
        }
        self.spacing=spacing;self.area=spacing[0]*spacing[1];
        if !self.area.is_finite()||self.area<=0.{return Err("E_NUMERIC: actual planar liquid column section".into());}
        if let Some(bearing)=&self.bearing{bearing.check_domain(self)?;}
        self.check(self.entry)
    }
    fn check(&self,state:State)->Result<()>{
        if state.yaw.is_some()!=self.spec.yaw.is_some(){return Err("E_BINDING: original fixed bearing phase identity changed".into());}
        if let (Some(policy),Some(yaw))=(self.spec.yaw,state.yaw){
            if state.position!=[0.;2]||state.velocity!=[0.;2]||state.vertical.is_some(){
                return Err("E_BINDING: fixed bearing cannot introduce unauthorised rigid translation".into());
            }
            policy.check(yaw)?;
            self.bearing.as_ref().ok_or("E_BINDING: original fixed bearing render proof is missing")?.check_rim_speed(yaw,self.spec.speed)?;
        }
        if state.rigid.is_some()!=self.spec.rigid.is_some(){return Err("E_BINDING: original spatial rigid phase identity changed".into());}
        if let (Some(p),Some(part))=(self.spec.rigid,state.rigid){p.check(part)?;}
        let squared=e(state.velocity[0]).square().add(e(state.velocity[1]).square()).add(e(state.vertical_speed()).square());
        let signed=e(self.spec.speed).square();
        if state.position.iter().zip(self.limits).any(|(v,r)|!v.is_finite()||*v<=r[0]||*v>=r[1])||
            !squared.defined||!signed.defined||squared.high>signed.low||
            state.vertical.is_some()!=self.spec.vertical.is_some()||!state.height().is_finite(){
            return Err("E_EVIDENCE: actual planar hull exceeds signed complete swept rectangle or resultant speed".into());
        }
        Ok(())
    }
    pub(super) fn cells(&self)->&[usize]{&self.cells}
    pub(super) fn has_fixed_bearing(&self)->bool{self.bearing.is_some()}
    pub(super) fn has_spatial_rigid(&self)->bool{self.rigid.is_some()}
    pub(super) fn can_cross_surface(&self)->bool{self.spec.vertical.is_some_and(|p|p.floating.is_some())||
        self.spec.rigid.and_then(rigid::Policy::free_surface_error).is_some()}
    pub(super) fn spatial_replay_model(&self)->Option<Value>{self.rigid.as_ref().map(|r|r.replay_model(self))}
    pub(super) fn spatial_replay_hold(&self,initial:State,terminal:State,clock:[f64;2],dt:f64,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let r=self.rigid.as_ref().ok_or("E_BINDING: actual spatial hull pressure hold exists without its native solver")?;
        b.reserve(4096)?;b.charge(480,c)?;
        Ok(json!({"rangeSeconds":clock,"integratedHalfStepSeconds":dt,
            "initial":r.replay_phase(self,initial)?,"terminal":r.replay_phase(self,terminal)?}))
    }
    pub(super) fn free_surface_wave_factor(&self,b:&mut Budget,c:&AtomicBool)->Result<f64>{
        if let Some(route)=&self.rigid{return route.wave_factor(self,b,c);}
        if self.can_cross_surface(){floating::wave_factor(self,b,c)}else{Ok(1.)}
    }
    pub(super) fn has_rigid_transport_apertures(&self)->bool{
        self.spec.rigid.is_some_and(|r|r.free_surface_error().is_some())
    }
    pub(super) fn transport_face_openings(&self,state:State,water:&[[f64;4]],bed:&[f64],baffles:&grid::BarrierMap,b:&mut Budget,c:&AtomicBool)
        ->Result<grid::HullOpenings>{
        if !self.has_rigid_transport_apertures(){return Ok(Default::default());}
        self.rigid.as_ref().ok_or("E_BINDING: original free rigid body aperture owner")?.transport_face_openings(self,state,water,bed,baffles,b,c)
    }
    pub(super) fn free_surface_transport_potential(&self,state:State,cell:usize,floor:f64,depth:[f64;2],datum:f64,
        b:&mut Budget,c:&AtomicBool)->Result<Option<[Range;2]>>{
        if let Some(route)=&self.rigid{return route.transport_potential(self,state,cell,floor,depth,datum,b,c);}
        let Some(policy)=self.spec.vertical.and_then(|v|v.floating)else{return Ok(None);};
        let Ok(index)=self.cells.binary_search(&cell)else{return Ok(None);};
        b.charge(96,c)?;
        floating::transport_potential(self,state,index,floor,depth,datum,policy,b,c).map(Some)
    }
    pub(super) fn wet_interface_faces(&self,input:&Value,liquid:&str,b:&mut Budget,c:&AtomicBool)->Result<Vec<usize>>{
        if !self.can_cross_surface(){return Err("E_BINDING: original free-surface interface not independently authorized".into());}
        let channel=&input["channel"];let geom=&input["collisionGeometry"];
        let bindings=array(&input["bindings"])?;let vertices=array(&geom["vertices"])?;
        let faces=array(&geom["triangles"])?;
        let mut target=std::collections::BTreeSet::new();
        for row in array(&channel["coordinateTargets"])?{
            b.charge(42,c)?;
            if self.cells.binary_search(&size(&row["cell"])?).is_ok(){
                b.reserve(64)?;
                target.insert(size(&row["coordinate"])?);
            }
        }
        let mut permitted=Vec::new();
        for (i,face) in faces.iter().enumerate(){
            b.charge(48,c)?;
            if face["source"]["component"]!=liquid{continue;}
            let corners=array(&face["vertices"])?;
            if corners.len()!=3{return Err("E_BINDING: actual original water interface triangle".into());}
            let mut inside=true;
            for corner in corners{
                b.charge(36,c)?;
                let vertex=vertices.get(size(corner)?).ok_or("E_BINDING: actual originating fluid interface vertex")?;
                let term=vertex["position"].get(self.vertical).ok_or("E_BINDING: actual fluid interface height expression")?;
                if vertex["source"]["component"]!=liquid||term["op"]!="coordinate"{
                    inside=false;continue;
                }
                let index=size(&term["index"])?;
                let source=bindings.get(index).ok_or("E_BINDING: actual fluid interface direct height incidence")?;
                inside&=target.contains(&index)&&source["id"]==liquid&&source["vertex"]==vertex["source"]["vertex"]&&
                    size(&source["axis"])?==self.vertical&&source["kind"]=="component"&&source["unit"]=="m"&&source["frame"]=="world";
            }
            if inside{b.reserve(24)?;permitted.push(i);}
        }
        if permitted.is_empty(){
            return Err("E_BINDING: no original direct water surface triangles belong to the independently observed float support rectangle".into());
        }
        Ok(permitted)
    }
    pub(super) fn render_beds(&self,state:State,water:&[[f64;4]],bed:&[f64],b:&mut Budget,c:&AtomicBool)->Result<(Vec<f64>,Value)>{
        if let Some(route)=&self.rigid{
            self.check(state)?;
            return rigid::render(self,route,state,water,bed,true,b,c);
        }
        if let Some(policy)=self.spec.vertical.and_then(|v|v.floating){
            self.check(state)?;
            self.clearance(state.position.map(e),e(state.height()),water,bed,b,c)?;
            return floating::render_wet(self,state,water,bed,policy,b,c);
        }
        Ok((self.beds(state,water,bed,b,c)?,Value::Null))
    }
    pub(super) fn step(&self,duration:f64)->(f64,f64){
        (duration.min(2.*self.spec.pressure.max_half_step)
            .min(0.25*self.spacing[0].min(self.spacing[1])/self.spec.speed),self.spec.speed)
    }
    pub(super) fn project(&self,state:State,out:&mut [f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
        self.check(state)?;
        if let (Some(route),Some(yaw))=(&self.bearing,state.yaw){return route.project(yaw,out,self.vertical,b,c);}
        if let Some(route)=&self.rigid{return route.project(self,state,out,b,c);}
        for &(i,axis,point) in &self.bindings{
            b.charge(16,c)?;
            let q=point+if axis==2{state.height()}else{state.position[axis]};
            if !q.is_finite(){return Err("E_NUMERIC: actual planar hull world vertex".into());}
            *out.get_mut(i).ok_or("E_BINDING: actual planar hull world output index")?=q;
        }
        Ok(())
    }
    fn translate(&self,position:[f64;2])->[f64;3]{
        let mut world=[0.;3];for k in 0..2{world[self.axes[k]]=position[k];}world
    }
    fn occupied(&self,source:&[Triangle],volume:Range,at:[f64;2],b:&mut Budget,c:&AtomicBool)->Result<Vec<Range>>{
        occupancy::partition_spatial(source,&self.columns,volume,self.spec.volume_error,self.translate(at),b,c)
    }
    fn water_column(&self,k:usize,water:&[[f64;4]],bed:&[f64])->Result<WaterColumn>{
        let i=self.cells[k];
        let q=water.get(i).ok_or("E_BINDING: physical liquid support for actual planar hull")?;
        let floor=*bed.get(i).ok_or("E_BINDING: original planar hull floor")?;
        if q[0]<0.{return Err("E_EVIDENCE: actual planar hull hydraulic support has negative water depth".into());}
        Ok(WaterColumn{area:self.area,original_floor:floor,water_depth:q[0]})
    }
    fn clearance(&self,path:[Range;2],vertical:Range,water:&[[f64;4]],bed:&[f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
        let limit=self.limits;
        let xz:[Range;2]=std::array::from_fn(|k|{
            Range::interval(self.extent[self.axes[k]][0],self.extent[self.axes[k]][1]).add(path[k])
        });
        if path.iter().enumerate().any(|(i,p)|!p.defined||p.low<=limit[i][0]||p.high>=limit[i][1])||xz.iter().any(|r|!r.defined){
            return Err("E_EVIDENCE: whole continuous two-axis hull path may leave original wet rectangle".into());
        }
        let [bottom,top]=self.extent[self.vertical].map(|original|e(original).add(vertical));
        for (i,col) in self.columns.iter().enumerate(){
            b.charge(40,c)?;
            if (0..2).any(|k|xz[k].high<col.extents[k][0]||xz[k].low>col.extents[k][1]){continue;}
            let p=self.water_column(i,water,bed)?;
            let above=bottom.sub(e(p.original_floor));
            let under=e(p.original_floor).add(e(p.water_depth)).sub(top);
            let may_cross=self.spec.vertical.is_some_and(|v|v.floating.is_some());
            if !above.defined||above.low<=0.||!under.defined||(!may_cross&&under.low<self.spec.minimum){
                return Err("E_EVIDENCE: swept planar solid may meet the original floor or leave actual wet support".into());
            }
        }
        Ok(())
    }
    fn bed_for(&self,values:&[f64],original:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
        if values.len()!=self.cells.len(){return Err("E_BINDING: original planar hull represented bed population".into());}
        b.reserve(bytes(original.len(),8)?)?;b.charge(bytes(original.len(),8)?,c)?;
        let mut bed=original.to_vec();
        for (&cell,&height) in self.cells.iter().zip(values){
            b.charge(24,c)?;
            *bed.get_mut(cell).ok_or("E_BINDING: actual planar hull represented cell")?=height;
        }
        Ok(bed)
    }
    pub(super) fn beds(&self,state:State,water:&[[f64;4]],bed:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Vec<f64>>{
        self.check(state)?;
        if let (Some(route),Some(yaw))=(&self.bearing,state.yaw){return bearing::beds(self,route,yaw,water,bed,b,c);}
        if let Some(route)=&self.rigid{return rigid::beds(self,route,state,water,bed,b,c);}
        self.clearance(state.position.map(e),e(state.height()),water,bed,b,c)?;
        if let Some(policy)=self.spec.vertical.and_then(|v|v.floating){
            return floating::beds(self,state,water,bed,policy,b,c);
        }
        let (source,volume,error)=self.geometry.cross_column_authority();
        let occupancy=self.occupied(source,volume,state.position,b,c)?;
        b.reserve(bytes(self.cells.len(),16)?)?;
        let rows=self.cells.iter().enumerate().map(|(i,_)|{
            b.charge(48,c)?;
            let x=self.water_column(i,water,bed)?;
            let u=occupancy[i].div(e(self.area));
            occupancy::represented_column_floor(x.original_floor,Range::interval(u.low.max(0.),u.high),error)
        }).collect::<Result<Vec<_>>>()?;
        let out=self.bed_for(&rows,bed,b,c)?;
        b.release(bytes(self.cells.len(),16+std::mem::size_of::<Range>())?);
        Ok(out)
    }
    fn heads(&self,source:&[Triangle],volume:Range,x:[f64;2],water:&[[f64;4]],bed:&[f64],datum:f64,
        b:&mut Budget,c:&AtomicBool)->Result<Vec<Range>>{
        let mut volumes=self.occupied(source,volume,x,b,c)?;
        for (i,h) in volumes.iter_mut().enumerate(){
            b.charge(54,c)?;
            let q=self.water_column(i,water,bed)?;
            *h=e(q.original_floor).sub(e(datum)).add(e(q.water_depth)).add(h.div(e(self.area)));
            if !h.defined{return Err("E_NUMERIC: actual planar original pressure head".into());}
        }
        Ok(volumes)
    }
    fn force(&self,source:&[Triangle],volume:Range,x:[f64;2],water:&[[f64;4]],bed:&[f64],gravity:f64,
        b:&mut Budget,c:&AtomicBool)->Result<[Range;2]>{
        b.with_live_scope(|b|{
            let h=self.heads(source,volume,x,water,bed,self.extent[self.vertical][0],b,c)?;
            let mut force=[e(0.);2];
            for face in &self.faces{
                b.charge(96,c)?;
                let k=face.lane;let j=1-k;let delta=h[face.a].sub(h[face.z]);
                if delta.low==0.&&delta.high==0.{continue;}
                let area=occupancy::section_strip(source,self.axes[k],face.level,x[k],Some((self.axes[j],face.strip,x[j])),b,c)?;
                force[k]=force[k].add(area.mul(delta));
            }
            let force=force.map(|v|v.mul(e(self.spec.density)).mul(e(gravity)));
            if force.iter().any(|r|!r.defined){return Err("E_NUMERIC: finite pressure forces through both exact planar grid strip families".into());}
            Ok(force)
        })
    }
    fn exterior(&self,source:&[Triangle],volume:Range,x:[f64;2],rise:f64,water:&[[f64;4]],bed:&[f64],gravity:f64,
        b:&mut Budget,c:&AtomicBool)->Result<Wrench>{
        b.with_live_scope(|b|{
            let datum=self.extent[self.vertical][0];
            let heads=self.heads(source,volume,x,water,bed,datum,b,c)?;
            let mut result=Wrench::zero();
            let mut shift=self.translate(x);shift[self.vertical]=rise;
            for (&column,&head) in self.columns.iter().zip(&heads){
                b.charge(72,c)?;
                result=result.add(occupancy::exterior_spatial_wrench(source,column,self.vertical,shift,head,datum,self.spec.minimum,b,c)?);
            }
            let value=result.mul(e(self.spec.density).mul(e(gravity)));
            if !value.defined(){return Err("E_EVIDENCE: actual original full exterior planar pressure wrench".into());}
            Ok(value)
        })
    }
    fn drag(&self,before:State,water:&mut [[f64;4]],bed:&[f64],dt:f64,reverse:bool,ledger:&mut Ledger,b:&mut Budget,c:&AtomicBool)->Result<State>{
        self.check(before)?;
        if self.spec.drag==0.{return Ok(before);}
        let s=self.spec;let(source,volume,_)=self.geometry.cross_column_authority();
        let float_policy=s.vertical.and_then(|v|v.floating);
        let occupancy=if let Some(policy)=float_policy{floating::occupied(self,before,water,bed,policy,b,c)?}
            else{self.occupied(source,volume,before.position,b,c)?};
        if float_policy.is_some()&&occupancy.iter().all(|w|w.high==0.){
            b.release(bytes(occupancy.len(),std::mem::size_of::<Range>())?);
            return Ok(before);
        }
        let mut next=before;
        for slot in 0..2{
            let k=if reverse{1-slot}else{slot};
            let v=particle::State{displacement:before.position[k],velocity:next.velocity[k]};
            let cap=interval::sqrt_range(e(s.speed).square().sub(e(next.velocity[1-k]).square()).sub(e(next.vertical_speed()).square()),b,c)?;
            if !cap.defined||cap.low<=0.{return Err("E_EVIDENCE: no signed resultant speed remaining on planar drag axis".into());}
            next.velocity[k]=cross::kick_columns(&self.cells,&occupancy,volume,v,water,if k==0{1}else{3},
                [s.mass,s.density,s.drag,s.drag_momentum,s.drag_energy],self.area,cap.low,dt,reverse,float_policy.is_some(),&mut ledger.drag[k],b,c)?.velocity;
            self.check(next)?;
        }
        b.release(bytes(occupancy.len(),std::mem::size_of::<Range>())?);
        self.check(next)?;Ok(next)
    }
    pub(super) fn half(&self,start:State,water:&mut [[f64;4]],bed:&[f64],gravity:f64,dt:f64,reverse:bool,
        ledger:&mut Ledger,b:&mut Budget,c:&AtomicBool)->Result<(State,Option<Vec<f64>>)>{
        if !dt.is_finite()||dt<=0.||dt>self.spec.pressure.max_half_step{return Err("E_CLOCK: signed actual planar hydrostatic half-step".into());}
        let before=if reverse{start}else{self.drag(start,water,bed,dt,false,ledger,b,c)?};
        let (next,beds)=self.pressure(before,water,bed,gravity,dt,!reverse,ledger,b,c)?;
        let next=if reverse{self.drag(next,water,bed,dt,true,ledger,b,c)?}else{next};
        Ok((next,beds))
    }
    fn pressure(&self,before:State,water:&mut [[f64;4]],bed:&[f64],gravity:f64,dt:f64,reconstruct:bool,
        ledger:&mut Ledger,b:&mut Budget,c:&AtomicBool)->Result<(State,Option<Vec<f64>>)>{
        self.check(before)?;
        let s=self.spec;let policy=s.pressure;
        if let Some(route)=&self.bearing{return bearing::pressure(self,route,before,water,bed,gravity,dt,reconstruct,ledger,b,c);}
        if let Some(route)=&self.rigid{return rigid::pressure(self,route,before,water,bed,gravity,dt,reconstruct,ledger,b,c);}
        if let Some(authority)=s.vertical{
            if let Some(floating)=authority.floating{
                return floating::pressure(self,before,water,bed,gravity,dt,reconstruct,ledger,authority,floating,b,c);
            }
        }
        let (source,volume,error)=self.geometry.cross_column_authority();
        let vertical=before.vertical.map(|phase|buoyancy::drift(phase,volume,s,gravity,dt)).transpose()?;
        let midpoint_vertical=vertical.as_ref().map(|plan|buoyancy::Phase{
            displacement:plan.midpoint,speed:0.5*before.vertical_speed()+0.5*plan.next.speed});
        let mut velocity=before.velocity;
        for _ in 0..policy.iterations{
            b.charge(192,c)?;
            let average:[f64;2]=std::array::from_fn(|k|0.5*before.velocity[k]+0.5*velocity[k]);
            let middle=std::array::from_fn(|k|before.position[k]+0.5*dt*average[k]);
            self.check(State{position:middle,velocity:average,vertical:midpoint_vertical,yaw:None,rigid:None})?;
            let force=self.force(source,volume,middle,water,bed,gravity,b,c)?;
            let impulse:[Range;2]=std::array::from_fn(|k|e(s.mass).mul(e(velocity[k]).sub(e(before.velocity[k]))));
            let residual:[Range;2]=std::array::from_fn(|k|impulse[k].sub(force[k].mul(e(dt))));
            if residual.iter().all(|r|inside(*r,policy.impulse_error)){
                let next=State{position:std::array::from_fn(|k|before.position[k]+dt*average[k]),velocity,
                    vertical:vertical.as_ref().map(|plan|plan.next),yaw:None,rigid:None};
                self.check(next)?;
                for k in 0..2{
                    b.charge(96,c)?;
                    let average=e(before.velocity[k]).add(e(next.velocity[k])).mul(e(0.5));
                    let step=average.mul(e(dt));
                    let initial=e(before.position[k]);
                    if !inside(e(next.position[k]).sub(initial.add(step)),s.position_error)||
                        !inside(e(middle[k]).sub(initial.add(step.mul(e(0.5)))),s.position_error){
                        return Err("E_EVIDENCE: independently observed two-axis midpoint and endpoint drift disagree".into());
                    }
                }
                let swept:[Range;2]=std::array::from_fn(|k|{
                    let r=Range::interval(before.velocity[k].min(velocity[k]),before.velocity[k].max(velocity[k]));
                    let bound=e(before.position[k]).add(Range::interval(0.,dt).mul(r));
                    if bound.defined{Range::interval(bound.low.min(next.position[k]),bound.high.max(next.position[k]))}else{bound}
                });
                let height=vertical.as_ref().map_or(e(0.),|p|p.swept);
                self.clearance(swept,height,water,bed,b,c)?;
                let wrench=self.exterior(source,volume,middle,midpoint_vertical.map_or(0.,|p|p.displacement),water,bed,gravity,b,c)?.mul(e(dt));
                let buoyancy=volume.mul(e(s.density)).mul(e(gravity)).mul(e(dt));
                let discrepancy:[Range;3]=std::array::from_fn(|k|if k==self.vertical{wrench.force[k].sub(buoyancy)}
                    else{wrench.force[k].sub(impulse[usize::from(k==self.axes[1])])});
                if discrepancy.iter().any(|r|!inside(*r,policy.impulse_error)){
                    return Err("E_EVIDENCE: original separately clipped 3D hull exterior disproves pressure impulse from either planar face family".into());
                }
                let body=(0..2).fold(e(0.),|value,k|value.add(e(0.5).mul(impulse[k]).mul(e(next.velocity[k]).add(e(before.velocity[k])))));
                let (columns,work,moved)=b.with_live_scope(|b|->Result<_>{
                    let a=self.occupied(source,volume,before.position,b,c)?;
                    let z=self.occupied(source,volume,next.position,b,c)?;
                    b.reserve(bytes(self.cells.len(),64)?)?;
                    let support=(0..self.cells.len()).map(|i|self.water_column(i,water,bed)).collect::<Result<Vec<_>>>()?;
                    let change=occupancy::exchange(&a,&z,&support,volume,s.density,gravity,s.volume_error,error,b,c)?;
                    Ok((change.represented_after,change.prescribed_work,change.moved_volume))
                })?;
                b.reserve(bytes(columns.len(),8)?)?;
                let out=if reconstruct{Some(self.bed_for(&columns,bed,b,c)?)}else{None};
                b.release(bytes(columns.len(),8)?);
                ledger.observe(impulse,wrench,buoyancy,[work,body,moved],residual,discrepancy,s.work)?;
                if let (Some(vertical),Some(policy))=(vertical.as_ref(),s.vertical){
                    ledger.vertical.observe(vertical,wrench.force[self.vertical],volume,s,gravity,policy)?;
                }
                return Ok((next,out));
            }
            let candidate=std::array::from_fn(|k|before.velocity[k]+dt*(0.5*force[k].low+0.5*force[k].high)/s.mass);
            if candidate==velocity{break;}
            velocity=candidate;
        }
        Err("E_EVIDENCE: two-axis actual planar hydrostatic recoil did not converge within signed budget".into())
    }
    pub(super) fn receipt(&self,ledger:Ledger,steps:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        b.reserve(24576)?;b.charge(512,c)?;
        let (mut kicks,mut pairs)=([0usize;2],[0usize;2]);let (mut water,mut body,mut energy)=([e(0.);2],[e(0.);2],[e(0.);2]);
        for k in 0..2{(kicks[k],pairs[k],water[k],body[k],energy[k])=cross::drag_receipt(ledger.drag[k]);}
        let mut value=json!({"schema":RECEIPT,"scope":SCOPE,"component":self.name,"horizontalWorldAxes":self.axes,"verticalWorldAxis":self.vertical,
            "originalCoveredCells":self.cells,"originalSolid":self.geometry.cross_receipt(),"sharedTransportSubsteps":steps,
            "pressureHalfSteps":ledger.steps,"dragHalfStepsPerAxis":kicks,"occupiedDragPairsPerAxis":pairs,
            "horizontalPressureImpulseNewtonSeconds":ledger.impulse.map(row),
            "spatialExteriorForceImpulseNewtonSeconds":ledger.wrench.force.map(row),
            "spatialExteriorMomentImpulseAboutWorldOrigin":ledger.wrench.moment.map(row),
            "originalSolidBuoyancyImpulseNewtonSeconds":row(ledger.buoyancy),
            "liquidDragImpulseNewtonSeconds":water.map(row),"bodyDragImpulseNewtonSeconds":body.map(row),
            "dissipatedDragEnergyJoules":energy.map(row),"actualColumnPressurePotentialWorkJoules":row(ledger.work[0]),
            "actualBodyPressureKineticWorkJoules":row(ledger.work[1]),"movedSolidVolumeCubicMetres":row(ledger.work[2]),
            "absolutePressureResidualWorkJoules":row(ledger.absolute),
            "maximumImplicitImpulseResidualNewtonSeconds":ledger.maximum_implicit,
            "maximumIndependentExteriorResidualNewtonSeconds":ledger.maximum_exterior,
            "wholeFluidHullHydrostaticMomentumClosed":false,"verticalOrAngularResponseApplied":self.spec.vertical.is_some()||self.spec.yaw.is_some()||self.spec.rigid.is_some(),
            "verticalResponseApplied":self.spec.vertical.is_some()||self.spec.rigid.is_some(),"angularResponseApplied":self.spec.yaw.is_some()||self.spec.rigid.is_some(),"freeSurfaceCrossingAllowed":self.can_cross_surface()});

        if let Some(plan)=self.spec.vertical{
            value["verticalResponse"]=if let Some(policy)=plan.floating{ledger.float.receipt(plan,policy,self.cells.len()>1)}
                else{ledger.vertical.receipt(plan)};
        }
        if let Some(policy)=self.spec.yaw{value["angularResponse"]=ledger.yaw.receipt(policy,self.vertical);}
        if let Some(policy)=self.spec.rigid{value["spatialRigidResponse"]=ledger.rigid.receipt(policy);}
        Ok(value)
    }
}

const RECEIPT:&str="asterion.independent-planar-immersed-pressure-and-drag/1";
const SCOPE:&str="full original two-axis wet rectangle; native pressure/transport/pressure; actual exterior wrench, pressure work and passive drag independently verified";
#[derive(Clone,Copy)]
pub(super) struct Ledger{steps:usize,impulse:[Range;2],wrench:Wrench,buoyancy:Range,work:[Range;3],absolute:Range,
    maximum_implicit:[f64;2],maximum_exterior:[f64;3],drag:[cross::Ledger;2],vertical:buoyancy::Ledger,float:floating::Ledger,yaw:bearing::Ledger,rigid:rigid::Ledger}
impl Ledger{
    pub(super) fn new()->Self{Self{steps:0,impulse:[e(0.);2],wrench:Wrench::zero(),buoyancy:e(0.),work:[e(0.);3],absolute:e(0.),
        maximum_implicit:[0.;2],maximum_exterior:[0.;3],drag:[cross::Ledger::new();2],vertical:buoyancy::Ledger::new(),float:floating::Ledger::new(),yaw:bearing::Ledger::new(),rigid:rigid::Ledger::new()}}
    fn observe(&mut self,impulse:[Range;2],wrench:Wrench,buoyancy:Range,work:[Range;3],residual:[Range;2],exterior:[Range;3],limit:f64)->Result<()>{
        self.steps=self.steps.checked_add(1).ok_or("E_LIMIT: verified planar pressure substeps")?;
        self.wrench=self.wrench.add(wrench);
        self.buoyancy=self.buoyancy.add(buoyancy);
        let discrepancy=work[0].add(work[1]);
        self.absolute=self.absolute.add(e(magnitude(discrepancy)));
        for k in 0..3{
            self.work[k]=self.work[k].add(work[k]);
            self.maximum_exterior[k]=self.maximum_exterior[k].max(magnitude(exterior[k]));
        }
        for k in 0..2{
            self.impulse[k]=self.impulse[k].add(impulse[k]);
            self.maximum_implicit[k]=self.maximum_implicit[k].max(magnitude(residual[k]));
        }
        if !discrepancy.defined||!self.wrench.defined()||!self.absolute.defined||!self.buoyancy.defined||self.absolute.high>limit||
            self.work.iter().chain(&self.impulse).any(|r|!r.defined){
            return Err("E_EVIDENCE: independently observed planar hull work exceeds the signed cumulative pressure balance".into());
        }
        Ok(())
    }
}

const ENCLOSURES:[(&str,usize);10]=[
    ("horizontalPressureImpulseNewtonSeconds",2),("spatialExteriorForceImpulseNewtonSeconds",3),
    ("spatialExteriorMomentImpulseAboutWorldOrigin",3),("liquidDragImpulseNewtonSeconds",2),("bodyDragImpulseNewtonSeconds",2),
    ("dissipatedDragEnergyJoules",2),("originalSolidBuoyancyImpulseNewtonSeconds",0),("actualColumnPressurePotentialWorkJoules",0),
    ("actualBodyPressureKineticWorkJoules",0),("movedSolidVolumeCubicMetres",0)];
fn add_count(a:&Value,z:&Value)->Result<usize>{size(a)?.checked_add(size(z)?).ok_or_else(||"E_LIMIT: accumulated original planar step extent".into())}
pub(super) fn merge(before:&mut Value,after:&Value)->Result<()>{
    if before.is_null()&&after.is_null(){return Ok(());}
    if before["schema"]!=RECEIPT||after["schema"]!=RECEIPT||before["scope"]!=SCOPE||after["scope"]!=SCOPE||
        ["component","originalCoveredCells","horizontalWorldAxes","verticalWorldAxis","originalSolid","verticalOrAngularResponseApplied",
             "wholeFluidHullHydrostaticMomentumClosed","verticalResponseApplied","angularResponseApplied","freeSurfaceCrossingAllowed"].into_iter().any(|k|before[k]!=after[k]){
        return Err("E_BINDING: unchanged exact original planar hull, force analog and clipping geometry on resumption".into());
    }
    if !before["verticalResponse"].is_null()||!after["verticalResponse"].is_null(){
        if before["freeSurfaceCrossingAllowed"]==true{
            floating::merge(&mut before["verticalResponse"],&after["verticalResponse"])?;
        }else{buoyancy::merge(&mut before["verticalResponse"],&after["verticalResponse"])?;}
    }
    bearing::merge(&mut before["angularResponse"],&after["angularResponse"])?;
    if before["angularResponse"].is_null(){before.as_object_mut().ok_or("E_BINDING: native planar exchange receipt shape")?.remove("angularResponse");}
    rigid::merge(&mut before["spatialRigidResponse"],&after["spatialRigidResponse"])?;
    if before["spatialRigidResponse"].is_null(){before.as_object_mut().ok_or("E_BINDING: native planar exchange receipt shape")?.remove("spatialRigidResponse");}
    for k in ["sharedTransportSubsteps","pressureHalfSteps"]{before[k]=json!(add_count(&before[k],&after[k])?);}
    for k in ["dragHalfStepsPerAxis","occupiedDragPairsPerAxis"]{
        for i in 0..2{before[k][i]=json!(add_count(&before[k][i],&after[k][i])?);}
    }
    for (field,width) in [("maximumImplicitImpulseResidualNewtonSeconds",2),("maximumIndependentExteriorResidualNewtonSeconds",3)]{
        for k in 0..width{before[field][k]=json!(real(&before[field][k])?.max(real(&after[field][k])?));}
    }
    let merge=|a:&Value,z:&Value|->Result<Value>{
        let r=directed(a)?.add(directed(z)?);
        if !r.defined{return Err("E_NUMERIC: valid aggregate planar load, work or torque".into());}
        Ok(json!(row(r)))
    };
    for (name,width) in ENCLOSURES.into_iter().chain([("absolutePressureResidualWorkJoules",0)]){
        if width==0{before[name]=merge(&before[name],&after[name])?;}
        else{for i in 0..width{before[name][i]=merge(&before[name][i],&after[name][i])?;}}
    }
    Ok(())
}
pub(super) fn bind(config:&Value,program:&Value,result:&Value,steps:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let source=&config["immersedPlanarSolid"];let proof=&result["immersedPlanarSolidExchange"];
    if source.is_null(){return if proof.is_null(){Ok(())}else{Err("E_BINDING: unauthored planar hull exchange".into())};}
    let s=Spec::read(source,program,b,c)?;
    let vertical=size(&config["verticalAxis"])?;
    if vertical>=3{return Err("E_BINDING: actual original planar hull vertical axis".into());}
    let mut axes=(0..3).filter(|v|*v!=vertical);
    let axes=[axes.next().ok_or("E_BINDING: actual planar hull first axis")?,axes.next().ok_or("E_BINDING: actual planar hull second axis")?];
    let phases=array(&result["frames"])?;
    let start=State::read(&result["initialImmersedPlanarSolid"])?;
    let terminal=State::read(&phases.last().ok_or("E_BINDING: actual shared planar hull terminal state")?["immersedPlanarSolid"])?;
    let count=steps.checked_mul(2).ok_or("E_LIMIT: actual planar pressure half-step census")?;
    if proof["schema"]!=RECEIPT||proof["scope"]!=SCOPE||proof["component"]!=source["component"]||
        proof["originalCoveredCells"]!=source["cells"]||proof["horizontalWorldAxes"]!=json!(axes)||
        size(&proof["verticalWorldAxis"])?!=vertical||size(&proof["sharedTransportSubsteps"])?!=steps||
        size(&proof["pressureHalfSteps"])?!=count||proof["wholeFluidHullHydrostaticMomentumClosed"]!=false||
        proof["verticalOrAngularResponseApplied"]!=(s.vertical.is_some()||s.yaw.is_some()||s.rigid.is_some())||
        proof["verticalResponseApplied"]!=(s.vertical.is_some()||s.rigid.is_some())||proof["angularResponseApplied"]!=(s.yaw.is_some()||s.rigid.is_some()){
        return Err("E_BINDING: actual full planar pressure half-step source schedule".into());
    }
    let floating=s.vertical.and_then(|v|v.floating);
    let rigid_wet=s.rigid.and_then(rigid::Policy::free_surface_error);
    if proof["freeSurfaceCrossingAllowed"]!=(floating.is_some()||rigid_wet.is_some()){return Err("E_BINDING: exact original hull wetting scope changed".into());}
    let residual=directed(&proof["absolutePressureResidualWorkJoules"])?;
    let work=directed(&proof["actualColumnPressurePotentialWorkJoules"])?.add(directed(&proof["actualBodyPressureKineticWorkJoules"])?);
    let moved=directed(&proof["movedSolidVolumeCubicMetres"])?;
    if !residual.defined||residual.low<0.||residual.high>s.work||!work.defined||work.low>residual.high||work.high< -residual.high||moved.low<0.{
        return Err("E_EVIDENCE: actual shared planar hull cumulative volume or pressure work grant exceeded".into());
    }
    let cells=array(&source["cells"])?;
    for (k,name) in ["maximumImplicitImpulseResidualNewtonSeconds","maximumIndependentExteriorResidualNewtonSeconds"].into_iter().enumerate(){
        let peaks=array(&proof[name])?;
        if peaks.len()!=k+2||peaks.iter().map(real).any(|p|p.map_or(true,|p|p<0.||p>s.pressure.impulse_error)){
            return Err("E_BINDING: actual native planar force disagreement outside signed bound".into());
        }
    }
    let exterior=array(&proof["spatialExteriorForceImpulseNewtonSeconds"])?;
    let torque=array(&proof["spatialExteriorMomentImpulseAboutWorldOrigin"])?;
    if exterior.len()!=3||torque.len()!=3{return Err("E_BINDING: independently observed full native force and angular impulse".into());}
    for v in torque{directed(v)?;}
    let impulse_eps=e(s.pressure.impulse_error).mul(e(count as f64));
    let expected_buoyancy=directed(&proof["originalSolidBuoyancyImpulseNewtonSeconds"])?;
    if !inside(directed(&exterior[vertical])?.sub(expected_buoyancy),impulse_eps.high)||expected_buoyancy.low<0.{
        return Err("E_EVIDENCE: retained planar hull exterior fails original-volume buoyancy impulse".into());
    }
    let overlap=|a:Range,z:Range|a.defined&&z.defined&&a.low<=z.high&&z.low<=a.high;
    let spatial_drag=if let Some(p)=s.rigid{p.distributed_drag(&proof["spatialRigidResponse"],count,cells.len(),vertical)?.0}else{[e(0.);3]};
    for k in 0..2{
        b.charge(96,c)?;
        let pressure=directed(&proof["horizontalPressureImpulseNewtonSeconds"][k])?;
        let drag=directed(&proof["bodyDragImpulseNewtonSeconds"][k])?;
        let water=directed(&proof["liquidDragImpulseNewtonSeconds"][k])?;
        let dissipated=directed(&proof["dissipatedDragEnergyJoules"][k])?;
        let kicks=size(&proof["dragHalfStepsPerAxis"][k])?;
        let pairs=size(&proof["occupiedDragPairsPerAxis"][k])?;
        let kicks_valid=if floating.is_some()&&s.drag>0.{kicks<=count&&kicks==size(&proof["dragHalfStepsPerAxis"][1-k])?}
            else{kicks==(if s.drag>0.{count}else{0})};
        let expected=if s.yaw.is_some(){e(0.)}else{directed(&exterior[axes[k]])?};
        if !kicks_valid||pairs<kicks||
            pairs>kicks.checked_mul(cells.len()).ok_or("E_LIMIT: observed original closed planar drag pairs")?||
            !inside(pressure.sub(expected),impulse_eps.high)||
            !inside(drag.add(water),e(s.drag_momentum).mul(e(pairs as f64)).high)||
            dissipated.low< -e(s.drag_energy).mul(e(pairs as f64)).high||
            !overlap(pressure.add(drag).add(spatial_drag[axes[k]]),e(s.mass).mul(e(terminal.velocity[k]).sub(e(start.velocity[k])))){
            return Err("E_EVIDENCE: actual two-axis original planar hull endpoint, recoil, or reciprocal drag impulse disagrees".into());
        }
    }
    if let Some(policy)=s.yaw{
        bearing::bind(&proof["angularResponse"],policy,vertical,start.yaw,terminal.yaw,exterior,torque,count,impulse_eps.high)?;
    }else if !proof["angularResponse"].is_null()||start.yaw.is_some()||terminal.yaw.is_some(){
        return Err("E_BINDING: unauthorised fixed hydrostatic bearing response on original translating hull".into());
    }
    let solid=directed(&proof["originalSolid"]["actualSolidVolumeCubicMetres"])?;
    if solid.low<=0.{return Err("E_BINDING: actual measurable original planar volume".into());}
    let rows=size(&config["grid"]["rows"])?;
    if rows<2{return Err("E_BINDING: original native planar liquid support grid".into());}
    let width=real(&config["channelWidthMetres"])?/rows as f64;
    let area=e(real(&config["cellLengthMetres"])?).mul(e(width));
    let head_error=real(&source["residentDisplacedSolid"]["maximumEquivalentBedErrorMetres"])?;
    let allowed=e(s.volume_error).add(area.mul(e(head_error)).mul(e(cells.len() as f64)));
    let base=array(&result["actualCellBedLevelsMetres"])?;
    let clock=array(&result["exactSourceClock"])?;
    let (_,seconds)=cycle::clock_projection(clock.first().ok_or("E_CLOCK: original planar interval start")?,
        clock.last().ok_or("E_CLOCK: actual planar interval terminal key")?)?;
    let gravity=real(&config["gravityMetresPerSecondSquared"])?;
    if let Some(policy)=s.rigid{
        rigid::bind(&proof["spatialRigidResponse"],policy,s,start,terminal,axes,vertical,exterior,torque,gravity,seconds,count,cells.len(),
            &source["spatialRigidResponse"],b,c)?;
    }else if !proof["spatialRigidResponse"].is_null()||start.rigid.is_some()||terminal.rigid.is_some(){
        return Err("E_BINDING: unauthorised spatial rigid hull response on original planar source".into());
    }
    if let (Some(authority),Some(policy))=(s.vertical,floating){
        floating::bind(&proof["verticalResponse"],s,authority,policy,start.vertical,terminal.vertical,solid,gravity,seconds,
            directed(&exterior[vertical])?,area,count,cells.len())?;
    }else{
        buoyancy::bind(&proof["verticalResponse"],s,start.vertical,terminal.vertical,solid,gravity,seconds,directed(&exterior[vertical])?,count)?;
    }
    let vertical_work=solid.mul(e(s.density)).mul(e(gravity)).mul(e(seconds));
    let bound_full=expected_buoyancy.high<=vertical_work.high+impulse_eps.high;
    if (floating.is_none()&&rigid_wet.is_none()&&!inside(expected_buoyancy.sub(vertical_work),impulse_eps.high))||
        ((floating.is_some()||rigid_wet.is_some())&&!bound_full)||
        head_error<=0.||!area.defined||area.low<=0.||!allowed.defined{
        return Err("E_EVIDENCE: actual complete planar buoyancy evidence or original volume/clock mass grant".into());
    }
    b.with_live_scope(|b|{
        let mut ids=std::collections::BTreeSet::new();
        for cell in cells{
            b.charge(20,c)?;b.reserve(64)?;
            let id=size(cell)?;
            if id>=base.len()||!ids.insert(id){return Err("E_BINDING: overlapping or invalid retained planar hydraulic support".into());}
        }
        let check=|beds:&Value,phase:State,water:&Value,witness:&Value,b:&mut Budget|->Result<()>{
            let bed_wire=beds;
            let beds=array(beds)?;
            if beds.len()!=base.len()||phase.velocity[0].hypot(phase.velocity[1]).hypot(phase.vertical_speed())>s.speed||
                phase.vertical.is_some()!=s.vertical.is_some()||phase.yaw.is_some()!=s.yaw.is_some()||phase.rigid.is_some()!=s.rigid.is_some(){
                return Err("E_BINDING: exact actually solved planar hydraulic presentation".into());
            }
            if let (Some(policy),Some(yaw))=(s.yaw,phase.yaw){
                policy.check(yaw)?;
                if phase.position!=[0.;2]||phase.velocity!=[0.;2]{
                    return Err("E_BINDING: original staged fixed bearing cannot translate".into());
                }
            }
            if let (Some(policy),Some(rigid))=(s.rigid,phase.rigid){policy.check(rigid)?;}
            let mut total=e(0.);
            for (i,(a,z)) in base.iter().zip(beds).enumerate(){
                b.charge(26,c)?;
                let [a,z]=[real(a)?,real(z)?];
                if ids.contains(&i){
                    if z<a{return Err("E_EVIDENCE: immersed solid cannot lower original physical bed".into());}
                    total=total.add(e(z).sub(e(a)).mul(area));
                }else if a!=z{return Err("E_BINDING: actual planar hull changed an unenrolled hydraulic cell".into());}
            }
            let sensible=if let Some(error)=floating.map(|p|p.error).or(rigid_wet){
                let support=*ids.first().ok_or("E_BINDING: original floating hull resident hydraulic column")?;
                if cells.len()==1{
                    floating::verify_wet(witness,water,bed_wire,base,support,phase,area,solid,error,head_error)?;
                }else{floating::verify_columns(witness,water,bed_wire,base,cells,phase,area,solid,error,head_error,b,c)?;}
                if let Some(policy)=s.rigid{rigid::verify_wet_moments(witness,base,cells,vertical,phase,policy,b,c)?;}
                total.defined&&total.low>=0.&&total.high<=solid.high+allowed.low
            }else{witness.is_null()&&inside(total.sub(solid),allowed.low)};
            if !sensible{
                return Err("E_EVIDENCE: retained planar equivalent-bed occupancy does not conserve original exact hull volume".into());
            }
            Ok(())
        };
        check(&result["initialActualBedLevelsMetres"],start,&result["initialState"],&result["initialFloatingHullWetState"],b)?;
        for phase in phases{
            check(&phase["actualBedLevelsMetres"],State::read(&phase["immersedPlanarSolid"])?,&phase["state"],&phase["floatingHullWetState"],b)?;
        }
        Ok(())
    })
}
