//! Reciprocal vertical displacement by actual rigid moving bottom panels.
//! The Saint-Venant cell stores fluid depth above the moving impermeable
//! bottom. Hydrostatic pressure is integrated over the independently
//! recovered original panel areas, not inferred from a tracer drag law.
//! Split transport/pressure work preserves water and dye mass. This is a
//! hydrostatic moving-boundary model, not a three-dimensional inertial fluid.
use super::*;
use std::collections::{BTreeMap,BTreeSet};
use interval::Range;
#[path="owned_mechanics_fluid_bottom_links.rs"]mod links;
#[path="owned_mechanics_fluid_bottom_footprint.rs"]mod footprint;
#[path="owned_mechanics_fluid_bottom_partial.rs"]mod partial;
#[path="owned_mechanics_fluid_bottom_wetting.rs"]pub(super) mod wetting;

#[derive(Clone,Copy,Debug,PartialEq)]
pub(super) struct State{pub offset:f64,pub velocity:f64}
impl State{
    fn read(v:&Value)->Result<Self>{Ok(Self{offset:real(&v["offsetMetres"])?,velocity:real(&v["velocityMetresPerSecond"])?})}
    fn wire(self)->Value{json!({"offsetMetres":self.offset,"velocityMetresPerSecond":self.velocity})}
}
fn project_footprint(body:&Body,face:&Value,vertices:&[Value],q:&[f64],axes:[usize;2],vertical:usize,
    b:&mut Budget,c:&AtomicBool)->Result<Option<([[f64;2];3],[f64;3])>>{
    let ids=array(&face["vertices"])?;
    if ids.len()!=3{return Err("E_BINDING: original moving footprint triangular incidence".into());}
    let mut flat=[[0.;2];3];let mut height=[0.;3];
    for (i,id) in ids.iter().enumerate(){
        b.charge(55,c)?;
        let r=vertices.get(size(id)?).ok_or("E_BINDING: original moving footprint vertex ordinal")?;
        if r["source"]["component"]!=body.name{return Err("E_BINDING: original moving mesh footprint crosses rigid body authority".into());}
        let local=body.vertices.get(&size(&r["source"]["vertex"])?).ok_or("E_BINDING: actual moving footprint vertex slots")?;
        flat[i]=[q[local[axes[0]]],q[local[axes[1]]]];
        height[i]=q[local[vertical]];
    }
    Ok(Some((flat,height)))
}
pub(super) struct Resume<'a>{pub states:&'a Value,pub original_coordinates:&'a [Value]}
struct Body{
    name:String,mass:f64,force:f64,entry:State,coordinates:Vec<(usize,f64)>,
    faces:Vec<(usize,Option<[usize;2]>)>,vertices:BTreeMap<usize,[usize;3]>,mesh_footprint:Option<Vec<usize>>,
    partial_faces:Vec<partial::Patch>,
}
pub(super) struct Plan{
    bodies:Vec<Body>,density:f64,step:f64,travel:f64,impulse_limit:f64,work_limit:f64,
    total_work_limit:f64,axis:usize,base:Vec<f64>,area:f64,
    links:Vec<links::Link>,partial_fractions:BTreeMap<usize,f64>,volume_limit:f64,wetting:BTreeMap<usize,usize>,
    partial_support:BTreeMap<usize,Vec<[[f64;2];3]>>,partial_body:BTreeMap<usize,usize>,
    partial_grid:Option<([f64;2],[f64;2],usize)>,
}
impl Plan{
    pub(super) fn read(input:&Value,axis:usize,bindings:&[Value],q:&[f64],v:&[f64],
        resume:Option<Resume<'_>>,b:&mut Budget,c:&AtomicBool)->Result<Option<Self>>{
        let config=&input["channel"];let raw=&config["movingBottomCoupling"];
        if raw.is_null(){if resume.is_some(){return Err("E_BINDING: unauthored moving bottom frontier".into());}return Ok(None);}
        if raw["schema"]!="asterion.native-reciprocal-moving-bottom/1"||input["periodic"]!=false||
            config["grid"].is_null()||config["energyVerification"].is_null()||config["momentumVerification"].is_null(){
            return Err("E_SCOPE: moving bottom needs actual grid and independent fluid energy and momentum laws; periodic body closure is not established".into());
        }
        let density=real(&raw["liquidDensityKgPerCubicMetre"])?;
        let step=real(&raw["maximumStepSeconds"])?;
        let travel=real(&raw["maximumBottomTravelMetresPerSubstep"])?;
        let impulse_limit=real(&raw["maximumImpulseResidualNewtonSeconds"])?;
        let work_limit=real(&raw["maximumWorkResidualJoules"])?;
        let total_work_limit=real(&raw["maximumCumulativeWorkResidualJoules"])?;
        if [density,step,travel,impulse_limit,work_limit,total_work_limit].into_iter().any(|x|x<=0.){
            return Err("E_SCOPE: explicit positive reciprocal moving-bottom work, clock and physical parameters".into());
        }
        let cells=array(&config["initialState"])?.len();
        let rows=array(&raw["bodies"])?.len();
        if rows==0||rows>cells{return Err("E_LIMIT: actual moving-bottom body population".into());}
        let targets=array(&config["coordinateTargets"])?;
        b.reserve(bytes(cells,128)?.checked_add(bytes(bindings.len(),192)?).and_then(|v|v.checked_add(bytes(rows,512).ok()?))
            .ok_or("E_LIMIT: original moving-bottom incidence")?)?;
        let mut base=vec![None;cells];
        for row in targets{
            b.charge(32,c)?;
            let cell=size(&row["cell"])?;let h=real(&row["bedLevelMetres"])?;
            let slot=base.get_mut(cell).ok_or("E_BINDING: original moving-bottom cell")?;
            if slot.is_some_and(|x|x!=h){return Err("E_BINDING: contradictory original bed".into());}*slot=Some(h);
        }
        let base=base.into_iter().collect::<Option<Vec<_>>>().ok_or("E_BINDING: complete original bottom datum")?;
        let mut names=BTreeSet::new();let mut used=BTreeSet::new();let mut bodies=Vec::new();
        let mut partial_fractions=BTreeMap::new();
        let mut wetting=BTreeMap::new();
        let mut partial_body=BTreeMap::new();
        let original=resume.as_ref().map(|r|r.original_coordinates);
        if original.is_some_and(|r|r.len()!=q.len())||resume.as_ref().is_some_and(|r|r.states.as_array().is_none_or(|a|a.len()!=rows)){
            return Err("E_BINDING: exact recovered original moving-bottom population".into());
        }
        for (i,row) in array(&raw["bodies"])?.iter().enumerate(){
            b.charge(96,c)?;
            let name=row["component"].as_str().filter(|x|!x.is_empty()).ok_or("E_BINDING: original moving bottom component")?;
            if config["component"]==name||config["immersedParticle"]["component"]==name||!names.insert(name){
                return Err("E_BINDING: exclusive native moving bottom body".into());
            }
            let mass=real(&row["massKg"])?;let force=real(&row["externalForceNewtons"])?;
            if mass<=0.{return Err("E_SCOPE: actual finite moving bottom mass".into());}
            let restored=if let Some(r)=&resume{
                if r.states[i]["component"]!=name{return Err("E_BINDING: recovered moving bottom identity".into());}
                Some(State::read(&r.states[i])?)
            }else{None};
            let mut coordinates=Vec::new();let mut vertices=BTreeMap::new();let mut speed=None;
            for (at,bind) in bindings.iter().enumerate(){
                b.charge(16,c)?;if bind["id"]!=name{continue;}
                let k=size(&bind["axis"])?;
                if bind["kind"]!="component"||bind["frame"]!="world"||bind["unit"]!="m"||k>=3{
                    return Err("E_BINDING: complete actual moving bottom world coordinates".into());
                }
                let index=size(&bind["vertex"])?;let slots=vertices.entry(index).or_insert([usize::MAX;3]);
                if slots[k]!=usize::MAX{return Err("E_BINDING: duplicate original body coordinate".into());}slots[k]=at;
                let origin=if let Some(r)=original{real(&r[at])?}else{q[at]};
                if k==axis{
                    if let Some(state)=restored{if q[at]!=origin+state.offset{return Err("E_BINDING: recovered native bottom pose differs from physical frontier".into());}}
                    else if speed.replace(v[at]).is_some_and(|s|s!=v[at]){return Err("E_BINDING: rigid body vertices require one initial vertical speed".into());}
                    coordinates.push((at,origin));
                }else if q[at]!=origin||v[at]!=0.{return Err("E_BINDING: actual moving bottom has nonvertical body movement".into());}
            }
            if vertices.is_empty()||vertices.values().any(|slots|slots.contains(&usize::MAX)){
                return Err("E_BINDING: actual complete XYZ moving bottom mesh bindings".into());
            }
            let entry=restored.unwrap_or(State{offset:0.,velocity:speed.unwrap_or(0.)});
            let mut faces=Vec::new();let mut triangle_ids=BTreeSet::new();
            let mut partial_faces=Vec::new();
            // One rigid component can cover complete cells in its interior
            // and independently enrolled partial cells at its boundary.
            // Each pressure/collision face and hydraulic cell is still owned
            // exactly once; a partial patch cannot stack over a full cell.
            if !row["partialFootprint"].is_null(){
                partial_faces=partial::read(&row["partialFootprint"],cells,array(&input["collisionGeometry"]["triangles"])?.len(),b,c)?;
                let active_set=&row["partialFootprint"]["allowSubareaWettingAndDrying"];
                if !active_set.is_null()&&active_set.as_bool().is_none(){return Err("E_TYPE: optional partial wetting grant".into());}
                for patch in &partial_faces{
                    if !used.insert(patch.cell){return Err("E_BINDING: only one independently confirmed moving patch per hydraulic cell".into());}
                    for &triangle in &patch.triangles{
                        b.charge(16,c)?;
                        if !triangle_ids.insert(triangle){return Err("E_BINDING: duplicate original partial moving-bottom triangle".into());}
                    }
                    partial_fractions.insert(patch.cell,patch.fraction);
                    partial_body.insert(patch.cell,i);
                    if active_set==true{wetting.insert(patch.cell,i);}
                    faces.push((patch.cell,None));
                }
            }
            let mesh_footprint=if row["meshFootprint"].is_null(){
                if !row["cellFaces"].is_null(){for cell in array(&row["cellFaces"])?{
                    b.charge(64,c)?;
                    let at=size(&cell["cell"])?;
                    let tri=array(&cell["triangles"])?;
                    if at>=cells||tri.len()!=2||!used.insert(at){return Err("E_BINDING: distinct full-cell moving bottom incidence".into());}
                    let pair=[size(&tri[0])?,size(&tri[1])?];
                    if !triangle_ids.insert(pair[0])||!triangle_ids.insert(pair[1]){return Err("E_BINDING: repeated original moving bottom triangle".into());}
                    faces.push((at,Some(pair)));
                }}
                None
            }else{
                if !row["cellFaces"].is_null(){return Err("E_BINDING: one actual full-cell moving-bottom footprint authority".into());}
                let footprint=&row["meshFootprint"];
                let occupied=array(&footprint["cells"])?;
                let original=array(&footprint["triangles"])?;
                if occupied.is_empty()||occupied.len()>cells||original.is_empty()
                    ||original.len()>array(&input["collisionGeometry"]["triangles"])?.len(){
                    return Err("E_SCOPE: actual global moving bottom mesh footprint population".into());
                }
                b.reserve(bytes(original.len(),96)?.checked_add(bytes(occupied.len(),64)?).ok_or("E_LIMIT: retained global bottom footprint")?)?;
                for cell in occupied{
                    b.charge(28,c)?;
                    let at=size(cell)?;
                    if at>=cells||!used.insert(at){return Err("E_BINDING: exclusive hydraulic authority of a moving whole-cell mesh footprint".into());}
                    faces.push((at,None));
                }
                let mut selected=Vec::with_capacity(original.len());
                for face in original{
                    b.charge(25,c)?;
                    let index=size(face)?;
                    if !triangle_ids.insert(index){return Err("E_BINDING: duplicate original mesh footprint triangle".into());}
                    selected.push(index);
                }
                Some(selected)
            };
            if faces.is_empty(){return Err("E_BINDING: original moving bottom needs actual full-cell faces".into());}
            bodies.push(Body{name:name.into(),mass,force,entry,coordinates,faces,vertices,mesh_footprint,partial_faces});
        }
        let links=links::read(&raw["suspensionLinks"],&bodies,q,original,axis,b,c)?;
        if !partial_fractions.is_empty()&&!config["immersedParticle"].is_null()&&real(&config["immersedParticle"]["liquidDensityKgPerCubicMetre"])?!=density{
            return Err("E_BINDING: partial floor and tracer exchange must use one actual liquid density".into());
        }
        let volume_limit=if partial_fractions.is_empty(){0.}else{real(&config["maximumVolumeResidualCubicMetres"])?};
        if !partial_fractions.is_empty()&&volume_limit<=0.{return Err("E_SCOPE: positive partial-cell conserved volume grant".into());}
        Ok(Some(Self{bodies,density,step,travel,impulse_limit,work_limit,total_work_limit,axis,base,area:0.,links,
            partial_fractions,volume_limit,wetting,partial_support:BTreeMap::new(),partial_body,partial_grid:None}))
    }
    pub(super) fn owns(&self,id:&Value)->bool{self.bodies.iter().any(|p|id.as_str()==Some(p.name.as_str()))}
    pub(super) fn locate(&mut self,geometry:&Value,q:&[f64],origin:[f64;2],spacing:[f64;2],columns:usize,
        b:&mut Budget,c:&AtomicBool)->Result<()>{
        self.area=spacing[0]*spacing[1];
        if !self.area.is_finite()||self.area<=0.||columns==0{return Err("E_NUMERIC: moving bottom actual cell area".into());}
        if !self.partial_fractions.is_empty(){self.partial_grid=Some((origin,spacing,columns));}
        let axes=(0..3).filter(|k|*k!=self.axis).collect::<Vec<_>>();
        let source_vertices=array(&geometry["vertices"])?;let source_triangles=array(&geometry["triangles"])?;
        for body in &self.bodies{for patch in &body.partial_faces{
            b.reserve(bytes(patch.triangles.len(),56)?.checked_add(128).ok_or("E_LIMIT: retained native wet particle footprint bounds")?)?;
        }}
        b.with_live_scope(|b|{
            b.reserve(bytes(source_vertices.len(),96)?.checked_add(bytes(source_triangles.len(),96)?).ok_or("E_LIMIT: actual moving bottom mesh index")?)?;
            let mut triangle_map=BTreeMap::new();
            for row in source_triangles{
                b.charge(32,c)?;
                let name=row["source"]["component"].as_str().ok_or("E_BINDING: actual collision mesh component")?;
                if self.bodies.iter().any(|p|p.name==name)&&triangle_map.insert((name,size(&row["source"]["triangle"])?),row).is_some(){
                    return Err("E_BINDING: duplicate original moving body triangle".into());
                }
            }
            for body in &self.bodies{
                let mut seen=BTreeSet::new();
                for row in source_vertices{
                    b.charge(32,c)?;if row["source"]["component"]!=body.name{continue;}
                    let vertex=size(&row["source"]["vertex"])?;
                    let slots=body.vertices.get(&vertex).ok_or("E_BINDING: unbound actual moving bottom vertex")?;
                    let p=array(&row["position"])?;
                    if p.len()!=3||!seen.insert(vertex){return Err("E_BINDING: exact moving bottom collision vertex incidence".into());}
                    for k in 0..3{if p[k]["op"]!="coordinate"||size(&p[k]["index"])?!=slots[k]{
                        return Err("E_BINDING: moving bottom collision geometry must track the actual native coordinate".into());
                    }}
                }
                if seen.len()!=body.vertices.len(){return Err("E_BINDING: moving body collision mesh omits native vertices".into());}
                // The original body may include vertical sides and dry
                // geometry. A horizontal source facet with positive open
                // area at an actual wet bed datum cannot move unnoticed
                // merely because the request omitted its triangle ID.
                let selected_count=body.faces.len().checked_mul(2).and_then(|n|n.checked_add(
                    body.mesh_footprint.as_ref().map_or(0,Vec::len))).and_then(|n|
                    body.partial_faces.iter().try_fold(n,|sum,patch|sum.checked_add(patch.triangles.len())))
                    .ok_or("E_LIMIT: actual enrolled moving floor source face population")?;
                b.with_live_scope(|b|{
                    b.reserve(bytes(selected_count,96)?)?;
                    let mut selected=BTreeSet::new();
                    for faces in body.faces.iter().filter_map(|(_,pair)|*pair){
                        b.charge(14,c)?;
                        selected.extend(faces);
                    }
                    if let Some(mesh)=&body.mesh_footprint{
                        b.charge(bytes(mesh.len(),8)?,c)?;
                        selected.extend(mesh.iter().copied());
                    }
                    for partial in &body.partial_faces{
                        b.charge(bytes(partial.triangles.len(),8)?,c)?;
                        selected.extend(partial.triangles.iter().copied());
                    }
                    let mut unassigned=Vec::new();
                    for (&(name,index),&face) in &triangle_map{
                        b.charge(19,c)?;
                        if name!=body.name||selected.contains(&index){continue;}
                        let Some((projected,elevations))=project_footprint(body,face,source_vertices,q,[axes[0],axes[1]],self.axis,b,c)?else{continue;};
                        if elevations==[elevations[0];3]{
                            b.reserve(128)?;
                            unassigned.push((projected,elevations[0]));
                        }
                    }
                    footprint::reject_unassigned_bed(&unassigned,&self.base,body.entry.offset,columns,origin,spacing,b,c)
                })?;
                if !body.partial_faces.is_empty(){
                    partial::locate(body,&triangle_map,source_vertices,q,[axes[0],axes[1]],self.axis,origin,spacing,columns,&self.base,
                        &mut self.partial_support,b,c)?;
                }
                if let Some(selected)=&body.mesh_footprint{
                    b.with_live_scope(|b|{
                        b.reserve(bytes(selected.len(),160)?.checked_add(bytes(body.faces.len(),24)?).ok_or("E_LIMIT: actual planar moving footprint vertices")?)?;
                        let full=||body.faces.iter().filter(|(cell,_)|!self.partial_fractions.contains_key(cell));
                        let mut cells=Vec::with_capacity(body.faces.len());
                        for &(cell,_) in full(){
                            b.charge(24,c)?;
                            let current=self.base[cell]+body.entry.offset;
                            if !current.is_finite(){return Err("E_NUMERIC: original moving mesh footprint plane".into());}
                            cells.push((cell,self.base[cell],current));
                        }
                        let mut coverage=Vec::with_capacity(selected.len());
                        for &identity in selected{
                            let face=triangle_map.get(&(body.name.as_str(),identity)).ok_or("E_BINDING: actual original moving footprint face missing")?;
                            if real(&face["thickness"])?!=0.{return Err("E_UNIDENTIFIED: plane-bound impermeable moving footprint".into());}
                            let (projection,heights)=project_footprint(body,face,source_vertices,q,[axes[0],axes[1]],self.axis,b,c)?
                                .ok_or("E_BINDING: original moving mesh footprint projection")?;
                            if heights!=[heights[0];3]{return Err("E_BINDING: a moving floor pressure facet must lie on an actual horizontal cell datum".into());}
                            coverage.push((projection,heights[0]));
                        }
                        footprint::prove_terraces(&coverage,&cells,self.base.len(),columns,origin,spacing,b,c)?;
                        Ok(())
                    })?;
                    continue;
                }
                for &(cell,pair) in &body.faces{
                    if self.partial_fractions.contains_key(&cell){continue;}
                    let pair=pair.ok_or("E_BINDING: actual legacy moving-bottom cell triangles")?;
                    let center=[origin[0]+(cell%columns)as f64*spacing[0],origin[1]+(cell/columns)as f64*spacing[1]];
                    let limits=[[center[0]-0.5*spacing[0],center[0]+0.5*spacing[0]],[center[1]-0.5*spacing[1],center[1]+0.5*spacing[1]]];
                    let bed=self.base[cell]+body.entry.offset;let mut masks=[0u8;2];
                    for (i,triangle) in pair.into_iter().enumerate(){
                        let face=triangle_map.get(&(body.name.as_str(),triangle)).ok_or("E_BINDING: actual original moving bottom face missing")?;
                        let ids=array(&face["vertices"])?;
                        if ids.len()!=3||real(&face["thickness"])?!=0.{return Err("E_BINDING: actual impermeable moving bottom face".into());}
                        for id in ids{
                            b.charge(64,c)?;
                            let v=source_vertices.get(size(id)?).ok_or("E_BINDING: original bottom vertex ordinal")?;
                            if v["source"]["component"]!=body.name{return Err("E_BINDING: moving bottom face crosses body authority".into());}
                            let slots=body.vertices.get(&size(&v["source"]["vertex"])?).ok_or("E_BINDING: original bottom vertex slots")?;
                            if q[slots[self.axis]]!=bed{return Err("E_BINDING: moving boundary must coincide with the actual cell bed".into());}
                            let mut bit=0;
                            for k in 0..2{
                                let value=q[slots[axes[k]]];
                                if value==limits[k][1]{bit|=1<<k;}else if value!=limits[k][0]{return Err("E_BINDING: moving bottom does not exactly cover a physical cell corner".into());}
                            }
                            masks[i]|=1<<bit;
                        }
                    }
                    if masks.iter().any(|m|m.count_ones()!=3)||(masks[0]|masks[1])!=15||![6,9].contains(&(masks[0]&masks[1])){
                        return Err("E_BINDING: actual moving bottom faces must partition the full cell without overlap".into());
                    }
                }
            }
            Ok(())
        })
    }
    pub(super) fn entry(&self)->Vec<State>{self.bodies.iter().map(|p|p.entry).collect()}
    pub(super) fn states(&self,states:&[State])->Value{
        json!(self.bodies.iter().zip(states).map(|(p,s)|{
            let mut row=s.wire();row["component"]=json!(p.name);row}).collect::<Vec<_>>())
    }
    pub(super) fn beds(&self,states:&[State])->Result<Vec<f64>>{
        self.beds_for(states,|_|Err("E_BINDING: partially wet bed needs actual liquid volume".into()))
    }
    pub(super) fn beds_for(&self,states:&[State],depth:impl Fn(usize)->Result<f64>)->Result<Vec<f64>>{
        if states.len()!=self.bodies.len(){return Err("E_BINDING: moving bottom state population".into());}
        let mut result=self.base.clone();
        for (p,s) in self.bodies.iter().zip(states){for &(cell,_) in &p.faces{result[cell]+=self.fraction(cell)*s.offset;}}
        for (&cell,&body) in &self.wetting{
            let formula=if self.bodies[body].partial_faces.len()!=self.bodies[body].faces.len(){wetting::mixed_bed}
                else{wetting::bed};
            result[cell]=formula(self.base[cell],states[body].offset,depth(cell)?,self.fraction(cell))?;
        }
        if result.iter().any(|x|!x.is_finite()){return Err("E_NUMERIC: actual moving liquid bed".into());}Ok(result)
    }
    pub(super) fn wet_geometry(&self,states:&[State],cell:usize)->Option<(f64,f64,f64)>{
        self.wetting.get(&cell).map(|&body|(self.base[cell],self.base[cell]+states[body].offset,self.fraction(cell)))
    }
    pub(super) fn contains_partial_support(&self,cell:usize)->bool{self.partial_body.contains_key(&cell)}
    pub(super) fn particle_occupies_partial_cell(&self,particle:&super::particle::Plan<'_>,cell:usize,d:Range)->Result<bool>{
        if !self.contains_partial_support(cell){return Ok(false);}
        let (origin,spacing,columns)=self.partial_grid.ok_or("E_BINDING: proven physical partial-floor tracer grid")?;
        let corridor=particle.corridor(self.axis,d)?;
        let column=[cell%columns,cell/columns];
        Ok((0..2).all(|i|{
            let centre=origin[i]+column[i] as f64*spacing[i];
            corridor[i].low<=centre+0.5*spacing[i]&&corridor[i].high>=centre-0.5*spacing[i]
        }))
    }
    pub(super) fn particle_clearance(&self,states:&[State],particle:&super::particle::Plan<'_>,cell:usize,
        depth:f64,displacement:Range,b:&mut Budget,c:&AtomicBool)->Result<Option<(Range,Range)>>{
        let Some(&body)=self.partial_body.get(&cell)else{return Ok(None);};
        let region=self.partial_support.get(&cell).ok_or("E_BINDING: actual verified original moving patch support geometry missing")?;
        let corridor=particle.corridor(self.axis,displacement)?.map(|axis|[axis.low,axis.high]);
        let mut under_patch=false;
        for &r in region{
            if footprint::may_touch_corridor(r,corridor,b,c)?{
                under_patch=true;
                break;
            }
        }
        let e=Range::exact;
        let datum=self.base[cell];
        let offset=states.get(body).ok_or("E_BINDING: actual moving patch state for immersed support")?.offset;
        let moving=datum+offset;
        let [panel,remainder]=wetting::independent_depths(datum,moving,depth,self.fraction(cell))?;
        let head=if panel.low>0.{e(moving).add(panel)}else if remainder.low>0.{e(datum).add(remainder)}
            else{return Err("E_EVIDENCE: actual partial cell cannot supply a submerged tracer reservoir".into());};
        let floor=if under_patch{e(datum.max(moving))}else{e(datum)};
        Ok(Some((head,floor)))
    }
    pub(super) fn project(&self,states:&Value,output:&mut[f64],b:&mut Budget,c:&AtomicBool)->Result<()>{
        let rows=array(states)?;
        if rows.len()!=self.bodies.len(){return Err("E_BINDING: solved moving body population".into());}
        for (p,s) in self.bodies.iter().zip(rows){
            if s["component"]!=p.name{return Err("E_BINDING: solved actual moving body identity".into());}
            let s=State::read(s)?;
            for &(at,origin) in &p.coordinates{
                b.charge(16,c)?;
                let q=origin+s.offset;if !q.is_finite(){return Err("E_NUMERIC: actual moving body world pose".into());}
                output[at]=q;
            }
        }
        Ok(())
    }
    pub(super) fn substep(&self,states:&[State],water:&[[f64;4]],gravity:f64,remaining:f64,b:&mut Budget,c:&AtomicBool)->Result<f64>{
        let mut dt=self.step.min(remaining);
        if !self.partial_fractions.is_empty(){dt=dt.min(partial::stable_clock(self,gravity,b,c)?);}
        let mut volume=Range::exact(0.);
        for row in water{b.charge(16,c)?;volume=volume.add(Range::exact(row[0]).mul(Range::exact(self.area)));}
        if !self.links.is_empty(){return Ok(dt.min(links::restrict(self,states,volume,gravity,remaining,b,c)?));}
        for (p,s) in self.bodies.iter().zip(states){
            b.charge(64,c)?;
            // All the liquid volume is a conservative upper pressure-force
            // bound even if transport moves water into this body's cells.
            let a=Range::exact(p.force.abs()).add(Range::exact(self.density).mul(Range::exact(gravity)).mul(volume))
                .div(Range::exact(p.mass));
            if !a.defined{return Err("E_NUMERIC: actual bottom acceleration bound".into());}
            let speed=Range::exact(s.velocity.abs()).add(a.mul(Range::exact(remaining)));
            if !speed.defined{return Err("E_NUMERIC: actual bottom speed bound".into());}
            if speed.high>0.{dt=dt.min(self.travel/speed.high);}
        }
        Ok(dt)
    }
    pub(super) fn half(&self,states:&mut[State],water:&[[f64;4]],gravity:f64,dt:f64,ledger:&mut Ledger,b:&mut Budget,c:&AtomicBool)->Result<()>{
        if !dt.is_finite()||dt<=0.{return Err("E_NUMERIC: positive moving boundary half-step clock".into());}
        if states.len()!=self.bodies.len(){return Err("E_BINDING: actual coupled moving-bottom state population".into());}
        b.with_live_scope(|b|{
            b.reserve(bytes(states.len(),std::mem::size_of::<State>())?)?;
            b.charge(bytes(states.len(),4)?,c)?;
            let mut candidate=states.to_vec();
            let mut evidence=*ledger;
            self.half_scoped(&mut candidate,water,gravity,dt,&mut evidence,b,c)?;
            b.charge(bytes(states.len(),4)?,c)?;
            states.copy_from_slice(&candidate);
            *ledger=evidence;
            Ok(())
        })
    }
    fn half_scoped(&self,states:&mut[State],water:&[[f64;4]],gravity:f64,dt:f64,ledger:&mut Ledger,b:&mut Budget,c:&AtomicBool)->Result<()>{
        let e=Range::exact;
        let pressure_factor=e(self.density).mul(e(gravity)).mul(e(self.area));
        let dt_range=e(dt);
        let(mut suspension_impulse,mut suspension_work)=(Vec::new(),Vec::new());
        let trial=if self.links.is_empty()&&self.partial_fractions.is_empty(){None}else{
            b.reserve(bytes(states.len(),2*std::mem::size_of::<Range>())?)?;
            suspension_impulse.resize(states.len(),e(0.));
            suspension_work.resize(states.len(),e(0.));
            let trial=if self.wetting.is_empty(){links::trial(self,states,water,gravity,dt,b,c)?}
                else if self.links.is_empty(){wetting::trial(self,states,water,gravity,dt,b,c)?}
                else{links::coupled_wetting(self,states,water,gravity,dt,b,c)?};
            links::observe(self,states,&trial,dt,&mut ledger.links,&mut suspension_impulse,&mut suspension_work,b,c)?;
            Some(trial)
        };
        for (i,(p,s)) in self.bodies.iter().zip(states).enumerate(){
            let mut depth=0.;let mut independent=Range::exact(0.);
            for &(cell,_) in &p.faces{
                b.charge(64,c)?;
                let h=water[cell][0];
                if !h.is_finite()||h<0.{return Err("E_NUMERIC: actual depth over moving boundary".into());}
                depth+=h;independent=independent.add(e(h));
            }
            let pressure=self.density*gravity*self.area*depth;
            let load=p.force-pressure;let a=load/p.mass;
            let(next_q,next_v)=if let Some(row)=&trial{(row[i].offset,row[i].velocity)}else{
                let speed=s.velocity+dt*a;
                (s.offset+dt*0.5*(s.velocity+speed),speed)
            };
            if !next_v.is_finite()||!next_q.is_finite(){return Err("E_NUMERIC: actual moving bottom state".into());}
            let shift=e(next_q).sub(e(s.offset));let independent_pressure=pressure_factor.mul(independent);
            let reaction=independent_pressure.neg().mul(dt_range);
            let impulse=e(p.mass).mul(e(next_v).sub(e(s.velocity))).sub(e(p.force).mul(dt_range).add(reaction)
                .add(suspension_impulse.get(i).copied().unwrap_or(e(0.))));
            let mut liquid_work=Range::exact(0.);let mut volume=Range::exact(0.);
            let mut patch_impulse=Range::exact(0.);
            for &(cell,_) in &p.faces{
                b.charge(96,c)?;
                let part=self.fraction(cell);
                if part!=1.{
                    let next=State{offset:next_q,velocity:next_v};
                    let observed=if self.wetting.contains_key(&cell){partial::observe_transition(self,cell,water[cell][0],*s,next,gravity,dt,&mut ledger.partial,b,c)?}
                        else{partial::observe(self,cell,water[cell][0],*s,next,gravity,dt,&mut ledger.partial,b,c)?};
                    volume=volume.add(observed.0);
                    liquid_work=liquid_work.add(observed.1);
                    patch_impulse=patch_impulse.add(observed.2);
                    continue;
                }
                // Independently use the represented actual elevations,
                // rather than the solver's nominal rigid displacement.
                let old=self.base[cell]+s.offset;let new=self.base[cell]+next_q;
                let bed_shift=e(new).sub(e(old));
                volume=volume.add(e(self.area).mul(bed_shift));
                let cell_pressure=pressure_factor.mul(e(water[cell][0]));
                liquid_work=liquid_work.add(cell_pressure.mul(bed_shift));
                patch_impulse=patch_impulse.add(cell_pressure.neg().mul(dt_range));
            }
            // Replace the nominal whole-cell hydrostatic terms by the sum of
            // independently observed full-cell and actual partial-area tractions.
            let reaction=if p.partial_faces.is_empty(){reaction}else{patch_impulse};
            let impulse=if p.partial_faces.is_empty(){impulse}else{
                e(p.mass).mul(e(next_v).sub(e(s.velocity))).sub(e(p.force).mul(dt_range).add(reaction)
                    .add(suspension_impulse.get(i).copied().unwrap_or(e(0.))))
            };
            let kinetic=e(0.5).mul(e(p.mass)).mul(e(next_v).square().sub(e(s.velocity).square()));
            let work=kinetic.add(liquid_work).sub(e(p.force).mul(shift)).sub(suspension_work.get(i).copied().unwrap_or(e(0.)));
            let max=|r:Range|r.low.abs().max(r.high.abs());
            if !shift.defined||max(shift)>self.travel||!impulse.defined||max(impulse)>self.impulse_limit||
                !work.defined||max(work)>self.work_limit||!volume.defined||!liquid_work.defined||!reaction.defined{
                return Err("E_EVIDENCE: independent moving-bottom displacement, impulse or exchanged energy residual exceeds its grant".into());
            }
            ledger.pressure_impulse=ledger.pressure_impulse.add(reaction);
            ledger.liquid_work=ledger.liquid_work.add(liquid_work);
            ledger.displaced=ledger.displaced.add(volume);
            ledger.error=ledger.error.add(e(max(work)));
            ledger.max_impulse=ledger.max_impulse.max(max(impulse));
            if !ledger.error.defined||ledger.error.high>self.total_work_limit||
                [ledger.pressure_impulse,ledger.liquid_work,ledger.displaced].iter().any(|r|!r.defined){
                return Err("E_EVIDENCE: cumulative actual reciprocal moving-bottom work".into());
            }
            ledger.half_updates=ledger.half_updates.checked_add(1).ok_or("E_LIMIT: actual moving bottom updates")?;
            *s=State{offset:next_q,velocity:next_v};
        }
        Ok(())
    }
    pub(super) fn receipt(&self,l:Ledger,b:&mut Budget,c:&AtomicBool)->Result<Value>{
        let name_bytes=self.links.iter().try_fold(0u64,|sum,link|->Result<u64>{
            b.charge(6,c)?;
            let names=link.name_a.len().checked_add(link.name_z.len()).ok_or("E_LIMIT: linked bottom evidence names")?;
            sum.checked_add(bytes(names,4)?).ok_or_else(||"E_LIMIT: total linked bottom evidence names".into())
        })?;
        b.reserve(bytes(self.links.len(),2048)?.checked_add(bytes(self.bodies.len(),512)?).ok_or("E_LIMIT: bottom evidence population")?
            .checked_add(name_bytes).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: bottom evidence extent")?)?;
        let wire=|r:Range|json!([r.low,r.high]);
        let mut receipt=json!({"schema":"asterion.native-moving-bottom-observation/1",
            "components":self.bodies.iter().map(|p|p.name.as_str()).collect::<Vec<_>>(),
            "observedBodyHalfUpdates":l.half_updates,"bodyPressureImpulseNewtonSeconds":wire(l.pressure_impulse),
            "liquidBoundaryWorkJoules":wire(l.liquid_work),"signedDisplacedVolumeCubicMetres":wire(l.displaced),
            "absoluteWorkResidualJoules":wire(l.error),"maximumMomentumResidualNewtonSeconds":l.max_impulse,
            "maximumCumulativeWorkResidualJoules":self.total_work_limit,
            "model":"hydrostatic finite-volume moving impermeable bottom; no vertical fluid inertial momentum or arbitrary immersed-solid topology claim"});
        if !self.links.is_empty(){
            let mut observed=l.links.wire();
            observed["orderedEndpoints"]=json!(self.links.iter().map(|link|[link.name_a.as_str(),link.name_z.as_str()]).collect::<Vec<_>>());
            if self.links.iter().any(links::Link::has_anchor){
                observed["ownedWorldAnchors"]=json!(self.links.iter().map(links::Link::anchor_record).collect::<Vec<_>>());
            }
            receipt["reciprocalSuspension"]=observed;
        }
        let mut verified=Vec::new();
        for p in &self.bodies{
            let Some(selected)=&p.mesh_footprint else{continue;};
            let count=selected.len().checked_add(p.faces.len()).ok_or("E_LIMIT: moving footprint wire population")?;
            b.reserve(bytes(count,96)?.checked_add(1536).ok_or("E_LIMIT: retained moving mesh footprint proof")?)?;
            b.charge(bytes(count,12)?,c)?;
            verified.push(json!({"component":p.name,"cells":p.faces.iter().filter_map(|(i,_)|(!self.partial_fractions.contains_key(i)).then_some(*i)).collect::<Vec<_>>(),
                "triangles":selected,"cellAreaSquareMetres":self.area,
                "proof":"exact-cell-union-area-with-independent-positive-area-exclusivity"}));
        }
        if !verified.is_empty(){receipt["verifiedMeshFootprints"]=json!(verified);}
        let mut mixed=Vec::new();
        for p in &self.bodies{
            if p.partial_faces.is_empty()||p.partial_faces.len()==p.faces.len(){continue;}
            b.reserve(bytes(p.faces.len(),96)?.checked_add(512).ok_or("E_LIMIT: retained mixed hydraulic pressure cells")?)?;
            b.charge(bytes(p.faces.len(),16)?,c)?;
            mixed.push(json!({"component":p.name,"wholeCells":p.faces.iter()
                .filter_map(|(i,_)|(!self.partial_fractions.contains_key(i)).then_some(*i)).collect::<Vec<_>>(),
                "partialCells":p.partial_faces.iter().map(|patch|patch.cell).collect::<Vec<_>>(),
                "law":"one rigid state bears both whole and physically clipped subarea impulses",
                "switchingBedRepresentation":"direct equivalent datum without subtracting represented fluid depth"}));
        }
        if !mixed.is_empty(){receipt["verifiedMixedPressureIncidence"]=json!(mixed);}
        if !self.partial_fractions.is_empty(){receipt["partialHydrostaticExchange"]=partial::receipt(self,l.partial,b,c)?;}
        Ok(receipt)
    }
    fn fraction(&self,cell:usize)->f64{self.partial_fractions.get(&cell).copied().unwrap_or(1.)}
}
#[derive(Clone,Copy)]
pub(super) struct Ledger{pressure_impulse:Range,liquid_work:Range,displaced:Range,error:Range,max_impulse:f64,half_updates:usize,links:links::Exchange,partial:partial::Ledger}
impl Ledger{
    pub(super) fn new()->Self{Self{pressure_impulse:Range::exact(0.),liquid_work:Range::exact(0.),displaced:Range::exact(0.),error:Range::exact(0.),max_impulse:0.,half_updates:0,links:links::Exchange::new(),partial:partial::Ledger::new()}}
}
pub(super) fn bind_receipt(conservation:&Value,config:&Value,steps:usize,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let policy=&config["movingBottomCoupling"];let receipt=&conservation["movingBottomExchange"];
    if policy.is_null(){
        if !receipt.is_null(){return Err("E_BINDING: no original moving bottom exchange authority".into());}return Ok(());
    }
    let bodies=array(&policy["bodies"])?;
    let count=steps.checked_mul(bodies.len()).and_then(|v|v.checked_mul(2)).ok_or("E_LIMIT: actual pressure half-step population")?;
    let limit=real(&policy["maximumCumulativeWorkResidualJoules"])?;
    if receipt["schema"]!="asterion.native-moving-bottom-observation/1"||size(&receipt["observedBodyHalfUpdates"])?!=count||
        real(&receipt["maximumCumulativeWorkResidualJoules"])?!=limit||
        real(&receipt["maximumMomentumResidualNewtonSeconds"])?<0.||
        real(&receipt["maximumMomentumResidualNewtonSeconds"])? >real(&policy["maximumImpulseResidualNewtonSeconds"])?{
        return Err("E_BINDING: retained moving bottom exchange grant or physical substep population changed".into());
    }
    let components=array(&receipt["components"])?;
    if components.len()!=bodies.len()||components.iter().zip(bodies).any(|(a,z)|a!=&z["component"]){
        return Err("E_BINDING: retained moving bottom exchange identity".into());
    }
    for field in ["bodyPressureImpulseNewtonSeconds","liquidBoundaryWorkJoules","signedDisplacedVolumeCubicMetres","absoluteWorkResidualJoules"]{
        let r=array(&receipt[field])?;
        if r.len()!=2||real(&r[0])?>real(&r[1])?||
            field=="absoluteWorkResidualJoules"&&(real(&r[0])?<0.||real(&r[1])?>limit){
            return Err("E_BINDING: retained actual moving bottom impulse and work enclosure".into());
        }
    }
    links::bind(&receipt["reciprocalSuspension"],policy,steps,b,c)?;
    partial::bind(&receipt["partialHydrostaticExchange"],config,steps,b,c)?;
    let h=&receipt["verifiedMeshFootprints"];
    if bodies.iter().any(|r|!r["meshFootprint"].is_null()){
        let dx=real(&config["cellLengthMetres"])?;
        let rows=size(&config["grid"]["rows"])?;
        let dz=real(&config["channelWidthMetres"])?/rows as f64;
        if rows==0||!dz.is_finite()||dz<=0.||dx<=0.{return Err("E_BINDING: actual moved mesh footprint cell area".into());}
        let expected=dx*dz;
        let mut recorded=array(h)?.iter();
        for body in bodies.iter().filter(|v|!v["meshFootprint"].is_null()){
            b.charge(96,c)?;
            let fact=recorded.next().ok_or("E_BINDING: omitted verified original rigid footprint")?;
            if fact["component"]!=body["component"]||fact["cells"]!=body["meshFootprint"]["cells"]||
                fact["triangles"]!=body["meshFootprint"]["triangles"]||real(&fact["cellAreaSquareMetres"])?!=expected||
                fact["proof"]!="exact-cell-union-area-with-independent-positive-area-exclusivity"{
                return Err("E_BINDING: verified rigid bottom footprint differs from original mesh and cell authority".into());
            }
        }
        if recorded.next().is_some(){return Err("E_BINDING: unexpected retained rigid bottom mesh footprint".into());}
    }else if !h.is_null(){return Err("E_BINDING: no original rigid bottom mesh footprint authority".into());}
    let mut records=receipt["verifiedMixedPressureIncidence"].as_array().into_iter().flatten();
    let mut count=0usize;
    for body in bodies{
        if body["partialFootprint"].is_null(){continue;}
        let (whole,mesh)=if !body["meshFootprint"].is_null(){(array(&body["meshFootprint"]["cells"])?,true)}
            else if !body["cellFaces"].is_null(){(array(&body["cellFaces"])?,false)}else{continue;};
        if whole.is_empty(){continue;}
        let patches=array(&body["partialFootprint"]["patches"])?;
        let observed=records.next().ok_or("E_BINDING: omitted retained mixed hydraulic pressure incidence")?;
        let full=array(&observed["wholeCells"])?;
        let partial=array(&observed["partialCells"])?;
        if observed["component"]!=body["component"]||full.len()!=whole.len()||partial.len()!=patches.len()
            ||observed["law"]!="one rigid state bears both whole and physically clipped subarea impulses"
            ||observed["switchingBedRepresentation"]!="direct equivalent datum without subtracting represented fluid depth"{
            return Err("E_BINDING: wrong retained mixed hydraulic pressure authority".into());
        }
        for (x,y) in full.iter().zip(whole){
            b.charge(16,c)?;
            if x!=(if mesh{y}else{&y["cell"]}){return Err("E_BINDING: changed mixed full-cell incidence".into());}
        }
        for (x,y) in partial.iter().zip(patches){
            b.charge(16,c)?;
            if x!=&y["cell"]{return Err("E_BINDING: changed mixed partial-cell incidence".into());}
        }
        count+=1;
    }
    if records.next().is_some()||count==0&&!receipt["verifiedMixedPressureIncidence"].is_null(){
        return Err("E_BINDING: unexpected retained mixed hydraulic pressure receipt".into());
    }
    let base=array(&conservation["actualCellBedLevelsMetres"])?;
    let check=|states:&Value,levels:&Value,water:&Value,b:&mut Budget|->Result<()>{
        let states=array(states)?;let levels=array(levels)?;
        let water=array(water)?;
        if states.len()!=bodies.len()||levels.len()!=base.len()||water.len()!=base.len(){return Err("E_BINDING: recovered actual moving bottom field extent".into());}
        b.reserve(bytes(base.len(),16)?)?;
        let mut offsets=vec![0.;base.len()];
        let mut untouched=vec![true;base.len()];
        let mut wetting=BTreeMap::new();
        for (row,body) in states.iter().zip(bodies){
            let state=State::read(row)?;
            if row["component"]!=body["component"]{return Err("E_BINDING: recovered actual moving bottom state identity".into());}
            let whole=if !body["meshFootprint"].is_null(){!array(&body["meshFootprint"]["cells"])?.is_empty()}
                else if !body["cellFaces"].is_null(){!array(&body["cellFaces"])?.is_empty()}else{false};
            let mut add=|i:usize,f:f64,switching:bool,b:&mut Budget|->Result<()>{
                b.charge(32,c)?;
                let slot=offsets.get_mut(i).ok_or("E_BINDING: recovered actual moving bottom cell")?;
                if !std::mem::replace(&mut untouched[i],false)|| !(0.<f&&f<=1.){
                    return Err("E_BINDING: recovered moving bottom geometry cannot double-own a hydraulic cell".into());
                }
                *slot=f*state.offset;
                if switching{
                    b.reserve(128)?;
                    wetting.insert(i,(state.offset,f,whole));
                }
                Ok(())
            };
            if !body["meshFootprint"].is_null(){
                for cell in array(&body["meshFootprint"]["cells"])?{add(size(cell)?,1.,false,b)?;}
            }
            if !body["cellFaces"].is_null(){
                for cell in array(&body["cellFaces"])?{add(size(&cell["cell"])?,1.,false,b)?;}
            }
            if !body["partialFootprint"].is_null(){
                let switching=body["partialFootprint"]["allowSubareaWettingAndDrying"]==true;
                for cell in array(&body["partialFootprint"]["patches"])?{
                    add(size(&cell["cell"])?,real(&cell["areaFraction"])?,switching,b)?;
                }
            }
        }
        for (i,((a,z),d)) in base.iter().zip(levels).zip(offsets).enumerate(){
            b.charge(16,c)?;
            let bed=if let Some(&(q,f,whole))=wetting.get(&i){
                let formula=if whole{wetting::mixed_bed}else{wetting::bed};
                formula(real(a)?,q,real(&water[i][0])?,f)?
            }else{real(a)?+d};
            if bed!=real(z)?{return Err("E_BINDING: retained actual moving bottom level differs from its original body pose and liquid occupancy".into());}
        }
        Ok(())
    };
    b.with_live_scope(|b|check(&conservation["initialMovingBottomStates"],&conservation["initialActualBedLevelsMetres"],&conservation["initialState"],b))?;
    for frame in array(&conservation["frames"])?{
        b.with_live_scope(|b|check(&frame["movingBottomStates"],&frame["actualBedLevelsMetres"],&frame["state"],b))?;
    }
    Ok(())
}
pub(super) fn bind_original(source:&Value,conservation:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let config=&source["channel"];
    let policy=&config["movingBottomCoupling"];
    if policy.is_null(){return Ok(());}
    let declared=array(&policy["bodies"])?;
    let retained=array(&conservation["initialMovingBottomStates"])?;
    let source_water=array(&config["initialState"])?;
    let retained_water=array(&conservation["initialState"])?;
    let datums=array(&conservation["actualCellBedLevelsMetres"])?;
    let targets=array(&config["coordinateTargets"])?;
    let bindings=array(&source["bindings"])?;
    let velocities=array(&source["initial"]["velocity"])?;
    let axis=size(&config["verticalAxis"])?;
    if retained.len()!=declared.len()||bindings.len()!=velocities.len()||axis>=3||source_water.len()!=retained_water.len()
        ||datums.len()!=source_water.len(){
        return Err("E_BINDING: recovered initial hydraulic and moving body population".into());
    }
    b.with_live_scope(|b|{
        b.reserve(bytes(declared.len(),192)?.checked_add(bytes(datums.len(),4)?).ok_or("E_LIMIT: retained original pressure datum observation")?)?;
        let mut seen=vec![false;datums.len()];
        for target in targets{
            b.charge(26,c)?;
            let cell=size(&target["cell"])?;
            let datum=datums.get(cell).ok_or("E_BINDING: original hydraulic datum cell index")?;
            if real(datum)?!=real(&target["bedLevelMetres"])?{
                return Err("E_BINDING: recovered pressure baselines do not match independently enrolled source beds".into());
            }
            seen[cell]=true;
        }
        if seen.iter().any(|v|!*v){return Err("E_BINDING: complete retained hydraulic bed provenance".into());}
        for (a,z) in source_water.iter().zip(retained_water){
            b.charge(48,c)?;
            let (a,z)=(array(a)?,array(z)?);
            if a.len()!=4||z.len()!=4{return Err("E_BINDING: recovered hydraulic initial state extent".into());}
            for (known,observed) in a.iter().zip(z){
                if real(known)?!=real(observed)?{return Err("E_BINDING: source hydraulic initial state was replaced during recovery".into());}
            }
        }
        let mut source_speeds=BTreeMap::new();
        for (body,state) in declared.iter().zip(retained){
            b.charge(36,c)?;
            let name=body["component"].as_str().ok_or("E_BINDING: original moving body identity")?;
            let s=State::read(state)?;
            if state["component"]!=name||s.offset!=0.||source_speeds.insert(name,(s.velocity,false)).is_some(){
                return Err("E_BINDING: recovered originally stationary offset and ordered moving body identities".into());
            }
        }
        for (bind,value) in bindings.iter().zip(velocities){
            b.charge(19,c)?;
            let Some(name)=bind["id"].as_str()else{continue;};
            let Some((speed,observed))=source_speeds.get_mut(name)else{continue;};
            let direction=size(&bind["axis"])?;
            if direction>=3||bind["kind"]!="component"||bind["frame"]!="world"||bind["unit"]!="m"{
                return Err("E_BINDING: actual original moving floor velocity coordinates".into());
            }
            let v=real(value)?;
            if direction==axis{
                if v!=*speed{return Err("E_BINDING: original rigid moving-floor velocity was replaced during recovery".into());}
                *observed=true;
            }else if v!=0.{return Err("E_BINDING: original moving floor has nonvertical velocity".into());}
        }
        if source_speeds.values().any(|(_,observed)|!*observed){
            return Err("E_BINDING: missing enrolled body-specific initial velocity".into());
        }
        Ok(())
    })?;
    links::bind_original(source,&conservation["movingBottomExchange"]["reciprocalSuspension"],b,c)
}

pub(super) fn merge(before:&mut Value,after:&Value)->Result<()>{
    if before.is_null()&&after.is_null(){return Ok(());}
    for field in ["schema","components","maximumCumulativeWorkResidualJoules","model","verifiedMeshFootprints","verifiedMixedPressureIncidence"]{
        if before[field]!=after[field]{return Err("E_BINDING: moving bottom continuation authority".into());}
    }
    let count=size(&before["observedBodyHalfUpdates"])?.checked_add(size(&after["observedBodyHalfUpdates"])?).ok_or("E_LIMIT: moving bottom total work")?;
    before["observedBodyHalfUpdates"]=json!(count);
    for field in ["bodyPressureImpulseNewtonSeconds","liquidBoundaryWorkJoules","signedDisplacedVolumeCubicMetres","absoluteWorkResidualJoules"]{
        let read=|v:&Value|->Result<Range>{let a=real(&v[0])?;let z=real(&v[1])?;if a>z{return Err("E_BINDING: reversed moving bottom ledger interval".into());}Ok(Range::interval(a,z))};
        let sum=read(&before[field])?.add(read(&after[field])?);
        if !sum.defined||field=="absoluteWorkResidualJoules"&&sum.high>real(&before["maximumCumulativeWorkResidualJoules"])?{
            return Err("E_EVIDENCE: aggregate moving bottom work across actual source windows".into());
        }
        before[field]=json!([sum.low,sum.high]);
    }
    before["maximumMomentumResidualNewtonSeconds"]=json!(real(&before["maximumMomentumResidualNewtonSeconds"])?.max(real(&after["maximumMomentumResidualNewtonSeconds"])?));
    if !before["reciprocalSuspension"].is_null()||!after["reciprocalSuspension"].is_null(){
        let limit=real(&before["maximumCumulativeWorkResidualJoules"])?;
        links::merge(&mut before["reciprocalSuspension"],&after["reciprocalSuspension"],limit)?;
    }
    if !before["partialHydrostaticExchange"].is_null()||!after["partialHydrostaticExchange"].is_null(){
        partial::merge(&mut before["partialHydrostaticExchange"],&after["partialHydrostaticExchange"])?;
    }
    Ok(())
}
#[cfg(test)]
mod fixtures{
    use super::*;
    #[test]
    fn one_mixed_rigid_panel_observes_full_and_partially_wet_pressure() {
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<24,1<<25);
        let patches=partial::read(&json!({"stationaryRemainderAtOriginalDatum":true,
            "patches":[{"cell":1,"areaFraction":0.5,"triangles":[2]}]}),2,3,&mut b,&c).unwrap();
        let p=Plan{bodies:vec![Body{name:"floor".into(),mass:2.,force:8.,entry:State{offset:0.,velocity:0.},
            coordinates:vec![],faces:vec![(0,Some([0,1])),(1,None)],vertices:BTreeMap::new(),mesh_footprint:None,
            partial_faces:patches}],density:1.,step:0.125,travel:0.125,impulse_limit:1e-8,work_limit:1e-8,
            total_work_limit:1e-6,axis:1,base:vec![0.,0.],area:1.,links:vec![],
            partial_fractions:BTreeMap::from([(1,0.5)]),volume_limit:1e-8,wetting:BTreeMap::from([(1,0)]),
            partial_support:BTreeMap::new(),partial_body:BTreeMap::from([(1,0)]),partial_grid:None};
        let water=[[0.5,0.,0.,0.];2];
        let mut state=p.entry();let mut ledger=Ledger::new();
        p.half(&mut state,&water,8.,0.125,&mut ledger,&mut b,&c).unwrap();
        // Full cell gives 4 N and the half cell 2 - 2*offset N.
        // On this still-wet interval the exact midpoint linearization
        // recovers w with (m - (dt/2)^2*k)w = (dt/2)(8 - 6).
        let w=0.125/(2.-2.*0.0625*0.0625);
        assert!((state[0].offset-0.125*w).abs()<1e-12);
        assert!((state[0].velocity-2.*w).abs()<1e-12);
        let expected=-(6.-state[0].offset)*0.125;
        let evidence=p.receipt(ledger,&mut b,&c).unwrap();
        let interval=&evidence["bodyPressureImpulseNewtonSeconds"];
        assert!(real(&interval[0]).unwrap()-1e-14<=expected&&expected<=real(&interval[1]).unwrap()+1e-14);
        assert_eq!(evidence["partialHydrostaticExchange"]["observedPatchHalfUpdates"],1);
    }
    #[test]
    fn actual_pressure_displaces_volume_and_returns_body_work(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<20);
        let p=Plan{bodies:vec![Body{name:"floor".into(),mass:2.,force:8.,entry:State{offset:0.,velocity:0.},coordinates:vec![],
            faces:vec![(0,Some([0,1]))],vertices:BTreeMap::new(),mesh_footprint:None,partial_faces:vec![]}],density:1.,step:0.125,travel:0.125,impulse_limit:1e-8,work_limit:1e-8,
            total_work_limit:1e-6,axis:1,base:vec![0.],area:1.,links:vec![],partial_fractions:BTreeMap::new(),volume_limit:0.,wetting:BTreeMap::new(),partial_support:BTreeMap::new(),partial_body:BTreeMap::new(),partial_grid:None};
        let water=[[0.5,0.,0.25,0.]];
        let mut state=p.entry();let mut ledger=Ledger::new();
        p.half(&mut state,&water,8.,0.125,&mut ledger,&mut b,&c).unwrap();
        assert_eq!(state[0].velocity,0.25);assert_eq!(state[0].offset,0.015625);
        assert_eq!(p.beds(&state).unwrap(),vec![0.015625]);
        let evidence=p.receipt(ledger,&mut b,&c).unwrap();
        assert!(evidence["bodyPressureImpulseNewtonSeconds"][1].as_f64().unwrap()<0.);
        assert!(evidence["liquidBoundaryWorkJoules"][0].as_f64().unwrap()>0.);
        assert!(evidence["signedDisplacedVolumeCubicMetres"][0].as_f64().unwrap()>0.);
        assert_eq!(water[0][0],0.5);
    }
    #[test]
    fn reciprocal_suspension_conserves_antisymmetric_midpoint_and_retained_exchange(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let bodies=["a","z"].into_iter().enumerate().map(|(i,name)|Body{name:name.into(),mass:1.,force:8.,
            entry:State{offset:0.,velocity:if i==0{1.}else{-1.}},coordinates:vec![],faces:vec![(i,Some([2*i,2*i+1]))],vertices:BTreeMap::new(),mesh_footprint:None,partial_faces:vec![]}).collect::<Vec<_>>();
        let policy=json!({"maximumCumulativeWorkResidualJoules":1e-6,
            "suspensionLinks":[{"firstComponent":"a","secondComponent":"z","stiffnessNewtonsPerMetre":4.,
                "dampingNewtonSecondsPerMetre":1.,"restOffsetDifferenceMetres":0.}]});
        let actual_links=links::read(&policy["suspensionLinks"],&bodies,&[],None,1,&mut b,&c).unwrap();
        let p=Plan{bodies,density:1.,step:0.125,travel:0.5,impulse_limit:1e-8,work_limit:1e-8,
            total_work_limit:1e-6,axis:1,base:vec![0.,0.],area:1.,links:actual_links,partial_fractions:BTreeMap::new(),volume_limit:0.,wetting:BTreeMap::new(),partial_support:BTreeMap::new(),partial_body:BTreeMap::new(),partial_grid:None};
        let water=[[1.,0.,0.25,0.];2];
        let mut state=p.entry();let mut ledger=Ledger::new();
        let dt=0.125;
        assert!(p.substep(&state,&water,8.,dt,&mut b,&c).unwrap()>0.);
        p.half(&mut state,&water,8.,dt,&mut ledger,&mut b,&c).unwrap();
        // Hydrostatic and external force cancel for each panel. In the
        // antisymmetric mode the two-body system reduces to one closed form.
        let w=1./(1.+dt+2.*dt*dt);
        assert!((state[0].offset-dt*w).abs()<1e-13);
        assert!((state[0].velocity-(2.*w-1.)).abs()<1e-13);
        assert!((state[0].velocity+state[1].velocity).abs()<1e-13);
        let one=p.receipt(ledger,&mut b,&c).unwrap();
        let pair=&one["reciprocalSuspension"];
        assert!(real(&pair["dissipatedEnergyJoules"][0]).unwrap()>0.);
        assert!(real(&pair["signedElasticEnergyChangeJoules"][0]).unwrap()>0.);
        let mut pair_joined=pair.clone();
        links::merge(&mut pair_joined,pair,1e-6).unwrap();
        links::bind(&pair_joined,&policy,1,&mut b,&c).unwrap();
        pair_joined["orderedEndpoints"][0][1]=json!("falsified");
        assert!(links::bind(&pair_joined,&policy,1,&mut b,&c).is_err());
        let before=state.clone();
        let denied=AtomicBool::new(true);
        assert!(p.half(&mut state,&water,8.,dt,&mut ledger,&mut b,&denied).is_err());
        assert_eq!(state,before);
        assert_eq!(ledger.links.count,1);
    }
    #[test]
    fn original_world_anchor_preload_moves_both_panels_and_rebinds_exactly(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let bodies=["a","z"].into_iter().enumerate().map(|(i,name)|Body{name:name.into(),mass:1.,force:8.,
            entry:State{offset:0.,velocity:0.},coordinates:vec![],faces:vec![(i,Some([2*i,2*i+1]))],
            vertices:BTreeMap::from([(0,[i*3,i*3+1,i*3+2])]),mesh_footprint:None,partial_faces:vec![]}).collect::<Vec<_>>();
        let raw=json!([{"firstComponent":"a","secondComponent":"z","stiffnessNewtonsPerMetre":4.,
            "dampingNewtonSecondsPerMetre":0.,"worldAnchors":{"firstVertex":0,"secondVertex":0,"restSignedVerticalSeparationMetres":1.}}]);
        let original=[1.,0.25,2.,1.,0.75,2.];
        let links=links::read(&raw,&bodies,&original,None,1,&mut b,&c).unwrap();
        let p=Plan{bodies,density:1.,step:0.125,travel:0.5,impulse_limit:1e-8,work_limit:1e-8,
            total_work_limit:1e-6,axis:1,base:vec![0.25,0.75],area:1.,links,partial_fractions:BTreeMap::new(),volume_limit:0.,wetting:BTreeMap::new(),partial_support:BTreeMap::new(),partial_body:BTreeMap::new(),partial_grid:None};
        let dt=0.125;
        let mut state=p.entry();let mut ledger=Ledger::new();
        p.half(&mut state,&[[1.,0.,0.,0.];2],8.,dt,&mut ledger,&mut b,&c).unwrap();
        // The geometric separation is 0.5 m, versus an admitted signed
        // 1 m rest length, so the preloaded force starts at -2 N on panel a.
        let w=-dt/(1.+2.*dt*dt);
        assert!((state[0].offset-dt*w).abs()<1e-13);
        assert!((state[1].offset+dt*w).abs()<1e-13);
        let mut receipt=p.receipt(ledger,&mut b,&c).unwrap();
        let bindings=["a","z"].into_iter().flat_map(|id|(0..3).map(move |axis|json!({
            "id":id,"kind":"component","frame":"world","unit":"m","vertex":0,"axis":axis
        }))).collect::<Vec<_>>();
        let source=json!({"bindings":bindings,"initial":{"coordinates":original},"channel":{"verticalAxis":1,
            "movingBottomCoupling":{"suspensionLinks":raw}}});
        assert_eq!(receipt["reciprocalSuspension"]["ownedWorldAnchors"][0]["originalVerticalPositionsMetres"],json!([0.25,0.75]));
        links::bind_original(&source,&receipt["reciprocalSuspension"],&mut b,&c).unwrap();
        receipt["reciprocalSuspension"]["ownedWorldAnchors"][0]["originalVerticalPositionsMetres"][1]=json!(0.8);
        assert!(links::bind_original(&source,&receipt["reciprocalSuspension"],&mut b,&c).is_err());
        let mut mismatched=original;mismatched[3]=0.5;
        assert!(links::read(&raw,&p.bodies,&mismatched,None,1,&mut b,&c).is_err());
    }
    #[test]
    fn hydrostatic_partial_plate_has_the_analytic_depth_force_and_conserved_volume(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<24);
        let patches=partial::read(&json!({"stationaryRemainderAtOriginalDatum":true,
            "patches":[{"cell":0,"areaFraction":0.5,"triangles":[0]}]}),1,1,&mut b,&c).unwrap();
        let p=Plan{bodies:vec![Body{name:"floor".into(),mass:2.,force:4.,entry:State{offset:0.,velocity:0.},
            coordinates:vec![],faces:vec![(0,None)],vertices:BTreeMap::new(),mesh_footprint:None,partial_faces:patches}],
            density:1.,step:0.125,travel:0.5,impulse_limit:1e-8,work_limit:1e-8,total_work_limit:1e-6,
            axis:1,base:vec![0.],area:1.,links:vec![],partial_fractions:BTreeMap::from([(0,0.5)]),volume_limit:1e-8,wetting:BTreeMap::new(),partial_support:BTreeMap::new(),partial_body:BTreeMap::new(),partial_grid:None};
        let dt=0.125;
        let mut state=p.entry();let mut ledger=Ledger::new();
        p.half(&mut state,&[[0.5,0.,0.,0.]],8.,dt,&mut ledger,&mut b,&c).unwrap();
        // Net initial upward force is 4 - rho*g*0.5*0.5 = 2.
        // As the half-cell plate rises, local water depth falls by q/2,
        // hence the net load grows by (rho*g/4)*q = 2*q.
        let midpoint=dt/(2.-0.5*dt*dt);
        let expected=dt*midpoint;
        assert!((state[0].offset-expected).abs()<1e-13);
        assert!((state[0].velocity-2.*midpoint).abs()<1e-13);
        assert!((p.beds(&state).unwrap()[0]-0.5*expected).abs()<1e-13);
        assert!(ledger.displaced.low<=0.5*expected&&ledger.displaced.high>=0.5*expected);
        let empty=State{offset:1.,velocity:0.};
        let mut checked=partial::Ledger::new();
        assert!(partial::observe(&p,0,0.25,empty,empty,8.,dt,&mut checked,&mut b,&c).is_err());
    }
    #[test]
    fn moving_half_cell_drains_and_rewets_with_resolved_pressure_work(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let patches=partial::read(&json!({"stationaryRemainderAtOriginalDatum":true,
            "patches":[{"cell":0,"areaFraction":0.5,"triangles":[0]}]}),1,1,&mut b,&c).unwrap();
        let p=Plan{bodies:vec![Body{name:"floor".into(),mass:2.,force:0.,entry:State{offset:0.25,velocity:4.},
            coordinates:vec![],faces:vec![(0,None)],vertices:BTreeMap::new(),mesh_footprint:None,partial_faces:patches}],
            density:1.,step:0.125,travel:0.75,impulse_limit:1e-8,work_limit:1e-8,total_work_limit:1e-6,
            axis:1,base:vec![0.],area:1.,links:vec![],partial_fractions:BTreeMap::from([(0,0.5)]),volume_limit:1e-8,
            wetting:BTreeMap::from([(0,0)]),partial_support:BTreeMap::new(),partial_body:BTreeMap::new(),partial_grid:None};
        let dt=0.125;
        let mut observed=partial::Ledger::new();
        let lo=State{offset:0.25,velocity:4.};let hi=State{offset:0.75,velocity:4.};
        let (swept,work,force)=partial::observe_transition(&p,0,0.25,lo,hi,8.,dt,&mut observed,&mut b,&c).unwrap();
        // Panel wets from q=.25 to .50 then dries; absolute swept volume
        // .5*.25, load average .125N, and work .0625J are derived separately.
        let includes=|r:Range,x:f64|r.low<=x&&x<=r.high;
        assert!(includes(swept,0.125)&&includes(work,0.0625)&&includes(force,-0.125*dt));
        let (_,return_work,_)=partial::observe_transition(&p,0,0.25,hi,lo,8.,dt,&mut observed,&mut b,&c).unwrap();
        assert!(includes(return_work,-0.0625));
        let (_,stationary_work,_)=partial::observe_transition(&p,0,0.25,
            State{offset:-0.25,velocity:-4.},State{offset:-0.75,velocity:-4.},8.,dt,&mut observed,&mut b,&c).unwrap();
        assert!(includes(stationary_work,-0.9375));
        let witness=partial::receipt(&p,observed,&mut b,&c).unwrap();
        assert_eq!(witness["subareaTransitions"]["movingBoundaryCrossings"],2);
        assert_eq!(witness["subareaTransitions"]["stationaryBoundaryCrossings"],1);
        let water=[[0.25,0.,0.,0.]];
        let mut state=p.entry();let mut ledger=Ledger::new();
        p.half(&mut state,&water,8.,dt,&mut ledger,&mut b,&c).unwrap();
        assert!(state[0].offset>0.5&&state[0].offset<0.75);
        assert_eq!(p.beds_for(&state,|_|Ok(0.25)).unwrap()[0],0.25);
        let measured=p.receipt(ledger,&mut b,&c).unwrap();
        assert_eq!(measured["partialHydrostaticExchange"]["subareaTransitions"]["movingBoundaryCrossings"],1);
    }
    #[test]
    fn falling_pressure_transfers_momentum_through_a_passive_link_during_drainage(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let patches=partial::read(&json!({"stationaryRemainderAtOriginalDatum":true,
            "patches":[{"cell":0,"areaFraction":0.5,"triangles":[0]}]}),2,1,&mut b,&c).unwrap();
        let bodies=vec![
            Body{name:"a".into(),mass:2.,force:0.,entry:State{offset:0.25,velocity:4.},
                coordinates:vec![],faces:vec![(0,None)],vertices:BTreeMap::new(),mesh_footprint:None,partial_faces:patches},
            Body{name:"z".into(),mass:2.,force:2.,entry:State{offset:0.,velocity:0.},
                coordinates:vec![],faces:vec![(1,Some([0,1]))],vertices:BTreeMap::new(),mesh_footprint:None,partial_faces:vec![]}];
        let raw=json!([{"firstComponent":"a","secondComponent":"z","stiffnessNewtonsPerMetre":4.,
            "dampingNewtonSecondsPerMetre":1.,"restOffsetDifferenceMetres":0.}]);
        let links=links::read(&raw,&bodies,&[],None,1,&mut b,&c).unwrap();
        let p=Plan{bodies,density:1.,step:0.125,travel:0.75,impulse_limit:1e-8,work_limit:1e-8,total_work_limit:1e-6,
            axis:1,base:vec![0.,0.],area:1.,links,partial_fractions:BTreeMap::from([(0,0.5)]),volume_limit:1e-8,
            wetting:BTreeMap::from([(0,0)]),partial_support:BTreeMap::new(),partial_body:BTreeMap::new(),partial_grid:None};
        let dt=0.125;
        let mut state=p.entry();let mut ledger=Ledger::new();
        p.half(&mut state,&[[0.25,0.,0.,0.];2],8.,dt,&mut ledger,&mut b,&c).unwrap();
        assert!(state[0].offset>0.5&&state[0].offset<0.75);
        assert!(state[1].offset>0.&&state[1].velocity>0.);
        let witness=p.receipt(ledger,&mut b,&c).unwrap();
        assert_eq!(witness["partialHydrostaticExchange"]["subareaTransitions"]["movingBoundaryCrossings"],1);
        assert_eq!(witness["partialHydrostaticExchange"]["subareaTransitions"]["reciprocalSuspensionCoupled"],true);
        assert!(real(&witness["reciprocalSuspension"]["dissipatedEnergyJoules"][0]).unwrap()>0.);
        // The spring/damper exchanges cancel in the total body momentum.
        // Only the two measured hydraulic loads and target z's supplied
        // clean +2 N external force can change their combined momentum.
        let combined=2.*(state[0].velocity-4.)+2.*state[1].velocity-2.*dt;
        assert!(combined>=ledger.pressure_impulse.low-2e-8&&combined<=ledger.pressure_impulse.high+2e-8);
    }
    #[test]
    fn actual_tracer_uses_the_wet_stationary_corridor_beside_a_dry_native_plate(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<25);
        let initial=[0.35,0.12,0.12,0.45,0.22,0.22];
        let bindings=(0..2).flat_map(|i|(0..3).map(move |axis|json!({
            "id":"runner","kind":"component","frame":"world","unit":"m","vertex":i,"axis":axis}))).collect::<Vec<_>>();
        let source=json!({"periodic":false,"channel":{"component":"water","grid":{"rows":2,"columns":2},
            "energyVerification":{},"momentumVerification":{},"immersedParticle":{"schema":"asterion.native-two-way-immersed-tracer/1",
                "component":"runner","cell":0,"worldAxis":0,"massKg":1.,"liquidDensityKgPerCubicMetre":1.,"dragKgPerSecond":1.,"minimumSubmersionMetres":0.1}}});
        let prog=json!({"continuous":{"maximumDepth":20},"fluid":{"maximumCells":4,"immersedParticlePolicy":{
            "schema":"asterion.native-two-way-immersed-tracer-policy/1","maximumExchangeMomentumResidualNewtonSeconds":1e-8,
            "maximumExchangeEnergyResidualJoules":1e-8,"maximumExchangePositionResidualMetres":1e-8,"maximumDragKgPerSecond":2.}}});
        let mut runner=super::super::particle::Plan::read(&source,&prog,1,&bindings,&initial,&[0.;6],None,&mut b,&c).unwrap().unwrap();
        runner.locate(&source["channel"]["grid"],[0.5,0.5],[1.,1.],[0,2],&mut b,&c).unwrap();
        let mut floor=Plan{bodies:vec![],density:1.,step:0.1,travel:1.,impulse_limit:1e-8,work_limit:1e-8,total_work_limit:1e-6,
            axis:1,base:vec![0.],area:1.,links:vec![],partial_fractions:BTreeMap::from([(0,0.5)]),volume_limit:1e-8,
            wetting:BTreeMap::from([(0,0)]),partial_body:BTreeMap::from([(0,0)]),partial_grid:None,
            partial_support:BTreeMap::from([(0,vec![[[0.,0.5],[1.,0.5],[1.,1.]]])])};
        let upper=[State{offset:0.75,velocity:0.}];
        let observed=floor.particle_clearance(&upper,&runner,0,0.25,Range::exact(0.),&mut b,&c).unwrap().unwrap();
        assert!(observed.0.low<=0.5&&observed.0.high>=0.5);
        assert_eq!(observed.1.high,0.);
        runner.verify_clearance(observed.0,observed.1,1).unwrap();
        let mut water=[0.25,0.125,0.,0.];
        let (next,impulse,energy)=runner.exchange_with_clearance(runner.entry,&mut water,0.25,0.25,Some(observed),
            1,1.,0.1,&mut b,&c).unwrap();
        assert!(next.displacement>0.&&energy.low>=0.);
        assert!((water[1]+next.velocity-0.125).abs()<1e-9);
        assert!(impulse.low>0.);
        floor.partial_support.insert(0,vec![[[0.,0.],[1.,0.],[0.,0.5]]]);
        let blocked=floor.particle_clearance(&upper,&runner,0,0.25,Range::exact(0.),&mut b,&c).unwrap().unwrap();
        assert!(runner.verify_clearance(blocked.0,blocked.1,1).is_err());
    }
}
