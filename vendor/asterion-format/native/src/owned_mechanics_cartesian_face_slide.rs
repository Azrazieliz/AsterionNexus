//! Sustained friction at a material point moving over an original finite
//! support triangle with a fixed or independently prescribed proper carrier.
//! The changing barycentric coordinates locate contact; they are held fixed
//! when taking material velocity and virtual work.
use super::{bytes,expression,interval::{self,Range,State},real,size,Budget,Result,Value};
use std::{collections::BTreeMap,sync::atomic::AtomicBool};
const SCHEMA:&str="asterion.native-moving-cartesian-face-material-coulomb/1";
const OBLIQUE_SCHEMA:&str="asterion.native-moving-fixed-normal-face-material-coulomb/1";
const SOLVED_INDEPENDENT_PROPER_SPATIAL_SCHEMA:&str="asterion.native-solved-independent-proper-spatial-pivot-face-coulomb/1";
const INDEPENDENT_PROPER_SPATIAL_SCHEMA:&str="asterion.native-independent-proper-spatial-pivot-face-coulomb/1";
const PROPER_SPATIAL_SCHEMA:&str="asterion.native-prescribed-proper-spatial-face-coulomb/1";
const ROTATING_SCHEMA:&str="asterion.native-co-rotating-face-material-coulomb/1";
const INDEPENDENT_ROTATING_SCHEMA:&str="asterion.native-independent-rotating-pivot-face-coulomb/1";
const SOLVED_OFF_PIVOT_ROTOR_SCHEMA:&str="asterion.native-solved-off-pivot-rotor-finite-face-coulomb/1";
const OFF_PIVOT_ROTOR_SCHEMA:&str="asterion.native-off-pivot-rotor-finite-face-coulomb/1";
const TRANSPORT:&str="reopen-actual-support-material-point";
#[derive(Clone,Copy,Debug)]
pub(super) struct Chart{pub axis:usize,pub sign:f64,pub direction:Option<[f64;3]>,pub rotation_axis:Option<usize>,pub body_rotation_axis:Option<usize>,pub body_local_rotor_axis:Option<usize>,pub impact_pivot_corner:Option<usize>,axial_impact:bool,proper_spatial:bool,independent_body_spatial:bool,solved_spatial_body:bool,solved_rotor:bool,reference_axis:Option<usize>}
impl Chart{
    pub(super) fn verified_fixed_direction(direction:[f64;3])->Result<Self>{
        let mut axis=0;
        for i in 1..3{if direction[i].abs()>direction[axis].abs(){axis=i;}}
        if direction[axis]==0.||direction.iter().any(|x|!x.is_finite()){
            return Err("E_TYPE: actual nonzero signed finite terminal support direction".into());
        }
        Ok(Self{axis,sign:direction[axis].signum(),direction:Some(direction),rotation_axis:None,body_rotation_axis:None,
            body_local_rotor_axis:None,impact_pivot_corner:None,axial_impact:false,proper_spatial:false,
            independent_body_spatial:false,solved_spatial_body:false,solved_rotor:false,reference_axis:None})
    }
    pub fn direction(self)->[f64;3]{self.direction.unwrap_or_else(||std::array::from_fn(|i|if i==self.axis{self.sign}else{0.}))}
    fn tangent(self)->[usize;2]{[(self.axis+1)%3,(self.axis+2)%3]}
    fn scale(self,row:usize)->f64{if row==0{1.}else{self.sign}}
}
pub(super) fn chart(source:&Value)->Result<Option<Chart>>{
    let frame=&source["frame"];
    if !uses(source){return Ok(None);}
    if frame["transport"]!=TRANSPORT||
        frame["id"].as_str().is_none_or(str::is_empty)||frame["parameterEvidence"].as_array().is_none_or(|v|v.is_empty()||
            v.iter().any(|item|item.as_str().is_none_or(str::is_empty))){
        return Err("E_BINDING: identified fixed-normal support transport and measured material friction".into());
    }
    if frame["schema"]==OBLIQUE_SCHEMA{
        let direction=components(&frame["worldNormalDirection"])?;
        let direction=[real(&direction[0])?,real(&direction[1])?,real(&direction[2])?];
        let mut axis=0;
        for i in 1..3{if direction[i].abs()>direction[axis].abs(){axis=i;}}
        if direction[axis]==0.{return Err("E_BINDING: nonzero signed world face normal direction".into());}
        let reference_axis=super::optional(frame,"worldTangentReferenceAxis").map(size).transpose()?;
        if reference_axis.is_some_and(|i|i>=3||(direction[(i+1)%3]==0.&&direction[(i+2)%3]==0.)){
            return Err("E_BINDING: world axis used for a signed tangent chart cannot be parallel to its normal".into());
        }
        return Ok(Some(Chart{axis,sign:direction[axis].signum(),direction:Some(direction),rotation_axis:None,body_rotation_axis:None,body_local_rotor_axis:None,impact_pivot_corner:None,axial_impact:false,proper_spatial:false,independent_body_spatial:false,solved_spatial_body:false,solved_rotor:false,reference_axis}));
    }
    if matches!(frame["schema"].as_str(),Some(PROPER_SPATIAL_SCHEMA|INDEPENDENT_PROPER_SPATIAL_SCHEMA|SOLVED_INDEPENDENT_PROPER_SPATIAL_SCHEMA)){
        let axis=size(&frame["localNormalAxis"])?;let sign=real(&frame["localNormalSign"])?;
        if axis>=3||!matches!(sign,1.|-1.)||frame.get("worldRotationAxis").is_some()||frame.get("bodyWorldRotationAxis").is_some(){
            return Err("E_BINDING: proper spatial carrier declares its actual local normal, not a fictional world rotation axis".into());
        }
        return Ok(Some(Chart{axis,sign,direction:None,rotation_axis:None,body_rotation_axis:None,body_local_rotor_axis:None,
            impact_pivot_corner:None,axial_impact:false,proper_spatial:true,independent_body_spatial:frame["schema"]!=PROPER_SPATIAL_SCHEMA,
            solved_spatial_body:frame["schema"]==SOLVED_INDEPENDENT_PROPER_SPATIAL_SCHEMA,solved_rotor:false,reference_axis:None}));
    }
    if matches!(frame["schema"].as_str(),Some(ROTATING_SCHEMA|INDEPENDENT_ROTATING_SCHEMA|OFF_PIVOT_ROTOR_SCHEMA|SOLVED_OFF_PIVOT_ROTOR_SCHEMA)){
        let axis=size(&frame["localNormalAxis"])?;let sign=real(&frame["localNormalSign"])?;
        let rotation=size(&frame["worldRotationAxis"])?;
        // Axial support spin preserves the normal, not the material tangent
        // chart. A turntable must still use its actual rotating material.
        if axis>=3||rotation>=3||!matches!(sign,1.|-1.){
            return Err("E_BINDING: signed local material normal and proper world carrier axis".into());
        }
        let body_rotation_axis=if frame["schema"]==INDEPENDENT_ROTATING_SCHEMA{Some(size(&frame["bodyWorldRotationAxis"])?)}
            else{None};
        let body_local_rotor_axis=if matches!(frame["schema"].as_str(),Some(OFF_PIVOT_ROTOR_SCHEMA|SOLVED_OFF_PIVOT_ROTOR_SCHEMA)){Some(size(&frame["bodyLocalRotorAxis"])?)}
            else{None};
        if body_rotation_axis.is_some_and(|i|i>=3)||body_local_rotor_axis.is_some_and(|i|i>=3){
            return Err("E_BINDING: actual independent or local body rotation axis".into());
        }
        return Ok(Some(Chart{axis,sign,direction:None,rotation_axis:Some(rotation),body_rotation_axis,body_local_rotor_axis,impact_pivot_corner:None,axial_impact:false,proper_spatial:false,independent_body_spatial:false,solved_spatial_body:false,solved_rotor:frame["schema"]==SOLVED_OFF_PIVOT_ROTOR_SCHEMA,reference_axis:None}));
    }
    let axis=size(&frame["worldNormalAxis"])?;let sign=real(&frame["worldNormalSign"])?;
    if axis>2||!matches!(sign,1.|-1.){
        return Err("E_BINDING: signed Cartesian world face normal".into());
    }
    Ok(Some(Chart{axis,sign,direction:None,rotation_axis:None,body_rotation_axis:None,body_local_rotor_axis:None,impact_pivot_corner:None,axial_impact:false,proper_spatial:false,independent_body_spatial:false,solved_spatial_body:false,solved_rotor:false,reference_axis:None}))
}
/// Instantaneous original finite impact only; never a sustained force.
pub(super) fn impact_chart(source:&Value)->Result<Option<Chart>>{
    let frame=&source["frame"];
    let independent=frame["schema"]=="asterion.native-independent-axial-finite-impact/1";
    let pivot=frame["schema"]=="asterion.native-independent-pivot-finite-impact/1";
    if !independent&&!pivot&&frame["schema"]!="asterion.native-proper-carrier-finite-impact/1"{return Ok(None);}
    let axis=size(&frame["localNormalAxis"])?;let sign=real(&frame["localNormalSign"])?;
    let rotation=size(&frame["worldRotationAxis"])?;
    let (body_rotation_axis,impact_pivot_corner)=if pivot{
        let body=size(&frame["bodyWorldRotationAxis"])?;let corner=size(&frame["firstVertexCorner"])?;
        if body>=3||body==rotation||corner>=3||real(&source["coefficient"])?!=0.{
            return Err("E_SCOPE: independently tilted finite pivot impact needs nonparallel proper axes, a material corner and a frictionless law".into());
        }
        (Some(body),Some(corner))
    }else{(None,None)};
    if axis>=3||rotation>=3||(axis==rotation)!=independent||!matches!(sign,1.|-1.)||
        frame["id"].as_str().is_none_or(str::is_empty)||frame["parameterEvidence"].as_array().is_none_or(|v|v.is_empty()||
            v.iter().any(|v|v.as_str().is_none_or(str::is_empty))){
        return Err("E_BINDING: original rotating finite impact chart and calibrated material evidence".into());
    }
    Ok(Some(Chart{axis,sign,direction:None,rotation_axis:Some(rotation),body_rotation_axis,
        body_local_rotor_axis:None,impact_pivot_corner,axial_impact:independent,proper_spatial:false,independent_body_spatial:false,solved_spatial_body:false,solved_rotor:false,reference_axis:None}))
}
/// A whole original smooth bearing region, not a labelled focal seat.
pub(super) fn bearing_chart(source:&Value)->Result<Option<Chart>>{
    let frame=&source["frame"];
    if frame["schema"]!="asterion.native-co-rotating-deforming-bearing/1"{return Ok(None);}
    let axis=size(&frame["localNormalAxis"])?;let sign=real(&frame["localNormalSign"])?;
    let rotation=size(&frame["worldRotationAxis"])?;
    if axis>2||rotation>2||axis==rotation||!matches!(sign,1.|-1.)||real(&source["coefficient"])?!=0.||
        frame["id"].as_str().is_none_or(str::is_empty)||frame["parameterEvidence"].as_array().is_none_or(|e|e.is_empty()||
            e.iter().any(|v|v.as_str().is_none_or(str::is_empty))){
        return Err("E_BINDING: signed frictionless original deforming bearing and varying proper world normal".into());
    }
    Ok(Some(Chart{axis,sign,direction:None,rotation_axis:Some(rotation),body_rotation_axis:None,body_local_rotor_axis:None,impact_pivot_corner:None,axial_impact:false,proper_spatial:false,independent_body_spatial:false,solved_spatial_body:false,solved_rotor:false,reference_axis:None}))
}

impl Chart{
    pub(super) fn material_carrier(self)->bool{self.rotation_axis.is_some()||self.proper_spatial}
    pub(super) fn proper_spatial(self)->bool{self.proper_spatial}
    pub(super) fn solved_rotor(self)->bool{self.solved_rotor}
    pub(super) fn solved_spatial_body(self)->bool{self.solved_spatial_body}
    pub(super) fn independent_body(self)->bool{self.body_rotation_axis.is_some()||self.independent_body_spatial}
    pub(super) fn independent_spatial_body(self)->bool{self.independent_body_spatial}
    pub(super) fn independent_body_scope(self)->Option<Option<usize>>{self.independent_body().then_some(self.body_rotation_axis)}
    pub(super) fn carrier_scope(self)->Option<[Option<usize>;2]>{
        self.material_carrier().then_some([self.rotation_axis,Some(self.axis)])
    }
    pub(super) fn independent_axial_impact(self)->bool{self.axial_impact}
    pub(super) fn impact_metric_reference(self)->&'static str{
        if self.impact_pivot_corner.is_some(){"exact-original-independent-oblique-pivot-support-metric"}
        else if self.independent_axial_impact(){"exact-original-independent-axial-world-metric"}
        else{"exact-original-proper-carrier-local-metric"}
    }
}
pub(super) fn uses(source:&Value)->bool{
    matches!(source["frame"]["schema"].as_str(),Some(SCHEMA|OBLIQUE_SCHEMA|ROTATING_SCHEMA|INDEPENDENT_ROTATING_SCHEMA|OFF_PIVOT_ROTOR_SCHEMA|SOLVED_OFF_PIVOT_ROTOR_SCHEMA|PROPER_SPATIAL_SCHEMA|INDEPENDENT_PROPER_SPATIAL_SCHEMA|SOLVED_INDEPENDENT_PROPER_SPATIAL_SCHEMA))
}
pub(super) fn uses_fixed(source:&Value)->bool{matches!(source["frame"]["schema"].as_str(),Some(SCHEMA|OBLIQUE_SCHEMA))}
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub(super) enum Transition{Approach,Entry,Release}
pub(super) fn transition(program:&Value,inputs:&Value,id:&str,b:&mut Budget,c:&AtomicBool)->Result<Option<Transition>>{
    let policy=&program["continuous"]["forceBalance"];
    if policy["requireFiniteLoadSupportWindows"]!=true||policy["allowSignedFixedNormalContactTransitions"]!=true{return Ok(None);}
    let clocks=program["collision"]["contactLawWindows"].as_array().ok_or("E_SCOPE: signed contact transition clock roster")?;
    let mut authored=None;
    for row in clocks{
        b.charge(16,c)?;
        if row["constraint"]==id&&authored.replace(row).is_some(){
            return Err("E_BINDING: duplicate actual contact transition clock".into());
        }
    }
    let Some(authored)=authored else{return Ok(None);};
    let clock=&inputs["clock"];
    let parse=super::cycle::rational;
    let [start,end,seat_start,seat_finish]=[parse(&clock["start"])?,parse(&clock["end"])?,parse(&authored["startClock"])?,parse(&authored["endClock"])?];
    let phase=if end==seat_start{Some(Transition::Approach)}
        else if start==seat_start{Some(Transition::Entry)}
        else if start==seat_finish{Some(Transition::Release)}else{None};
    if phase.is_some(){
        super::cycle::validate_step_clock(inputs)?;
        let [a,z]=[start,end].map(interval::rational_clock_key);
        let dt=real(&inputs["dt"])?;
        if !a.defined||!z.defined||a.low!=a.high||z.low!=z.high||a.low+dt!=z.low||
            crate::native_geometry::exact_affine_enclosure(&[-1.,1.],&[a.low,z.low],0.,b,c)?!=[dt,dt]{
            return Err("E_CLOCK: seating transition needs original exact source phase endpoints and duration".into());
        }
    }
    Ok(phase)
}

/// Only the already enrolled zero-restitution impulse may start a seated
/// finite ring. Existing impact verification reopens the exact current
/// authored anchor and the true approach/momentum/work.
pub(super) fn admits_seating_impulse(program:&Value,inputs:&Value,timed:&BTreeMap<&str,bool>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let Some(law)=super::optional(inputs,"initialContactImpact")else{return Ok(false);};
    if program["continuous"]["forceBalance"]["allowSignedFixedNormalContactTransitions"]!=true{return Ok(false);}
    let requests=match law["schema"].as_str(){
        Some("asterion.native-initial-coulomb-contact-impact/1")=>std::slice::from_ref(law),
        Some("asterion.native-initial-coulomb-impact-manifold/1")=>law["contacts"].as_array().map(Vec::as_slice).unwrap_or(&[]),
        _=>return Ok(false),
    };
    if requests.is_empty(){return Ok(false);}
    let rows=inputs["constraints"].as_array().ok_or("E_BINDING: signed seating actual contact roster")?;
    for request in requests{
        b.charge(16,c)?;
        let id=request["constraint"].as_str().ok_or("E_BINDING: signed seating impulse constraint")?;
        let mut source=None;
        for row in rows{
            b.charge(8,c)?;
            if row["id"]==id&&source.replace(row).is_some(){return Ok(false);}
        }
        if real(&request["restitution"])?!=0.||timed.get(id)!=Some(&true)||!source.is_some_and(|row|uses_fixed(&row["friction"]))||
            transition(program,inputs,id,b,c)?!=Some(Transition::Entry){
            return Ok(false);
        }
    }
    Ok(true)
}

/// Rebind every required detached boundary to the freshly verified
/// original collision receipt. A phase that missed a signed event and
/// happened to remain disjoint is not a successful seating transition.
pub(super) fn detached_endpoints(program:&Value,inputs:&Value,geometry:&Value,b:&mut Budget,c:&AtomicBool)
    ->Result<Option<Vec<Value>>>{
    let mut actual=Vec::new();
    if program["continuous"]["forceBalance"]["allowSignedFixedNormalContactTransitions"]!=true{return Ok(Some(actual));}
    let pairs=geometry["pairs"].as_array().map(Vec::as_slice).unwrap_or(&[]);
    for row in inputs["constraints"].as_array().into_iter().flatten(){
        b.charge(8,c)?;
        if !uses_fixed(&row["friction"]){continue;}
        let key=row["id"].as_str().ok_or("E_BINDING: signed transition source identity")?;
        let begins=match transition(program,inputs,key,b,c)?{
            Some(Transition::Approach)=>false,Some(Transition::Release)=>true,_=>continue,
        };
        if geometry["state"]!="proved"||geometry["coverageComplete"]!=true{return Ok(None);}
        let mut found=None;
        for pair in pairs{
            b.charge(8,c)?;
            for cell in pair["intervals"].as_array().into_iter().flatten(){
                b.charge(8,c)?;
                let examples=std::iter::once(&cell["exactSignedFixedNormalSeatingEndpoint"])
                    .chain(cell["exactSignedFiniteFlightEndpoints"].as_array().into_iter().flatten());
                for witness in examples{
                    if witness["constraint"]==key&&witness["atInitialBoundary"]==begins{
                        if found.replace(witness).is_some(){return Err("E_INVARIANT: multiple finite endpoint witnesses for one signed transition".into());}
                    }
                }
            }
        }
        let Some(witness)=found else{return Ok(None);};
        b.reserve(128)?;
        actual.push(super::copy(witness,b,c)?);
    }
    Ok(Some(actual))
}

fn components(value:&Value)->Result<&[Value]>{
    Ok(value.as_array().filter(|v|v.len()==3).ok_or("E_SHAPE: actual moving-face source expression")?)
}
fn args<'a>(value:&'a Value,op:&str,n:usize)->Result<&'a [Value]>{
    if value["op"]!=op{return Err("E_BINDING: exact original authored point and triangle position expressions".into());}
    Ok(value["args"].as_array().filter(|v|v.len()==n).ok_or("E_BINDING: exact original moving-face expression shape")?)
}
/// Read T/|T| as represented in the actual signed equations, not rounded
/// sample tangents. This preserves exact orthogonality even when the unit
/// tangent itself cannot be represented as a binary float.
fn normalized_raw(row:&[Value])->Result<[&Value;3]>{
    let norm=&args(&row[0],"div",2)?[1];
    let squares=args(&args(norm,"sqrt",1)?[0],"add",3)?;
    let mut result=[&Value::Null;3];
    for i in 0..3{
        let item=args(&row[i],"div",2)?;
        if &item[1]!=norm{return Err("E_BINDING: all fixed tangent components must share their own exact norm".into());}
        let factors=args(&squares[i],"mul",2)?;
        if factors[0]!=item[0]||factors[1]!=item[0]{
            return Err("E_BINDING: fixed tangent norm must use the actual signed direction".into());
        }
        result[i]=&item[0];
    }
    Ok(result)
}
fn literal(v:&Value)->Result<f64>{
    if v["op"]!="constant"{return Err("E_BINDING: signed fixed chart direction coefficients must be literal".into());}
    real(&v["value"])
}

fn bind_cross(vector:[&Value;3],first:impl Fn(&Value,usize)->Result<bool>,second:impl Fn(&Value,usize)->Result<bool>)
    ->Result<()>{
    for (k,v) in vector.into_iter().enumerate(){
        let root=args(v,"sub",2)?;
        let one=args(&root[0],"mul",2)?;let two=args(&root[1],"mul",2)?;
        let i=(k+1)%3;let j=(k+2)%3;
        if !first(&one[0],i)?||!second(&one[1],j)?||!first(&two[0],j)?||!second(&two[1],i)?{
            return Err("E_BINDING: actual tangent does not use the signed right-handed world chart construction".into());
        }
    }
    Ok(())
}

pub(super) struct FixedNormalGap<'a>{
    pub base:f64,pub norm:f64,pub terms:Vec<(&'a Value,f64)>,
}
impl FixedNormalGap<'_>{
    pub fn held(&self)->Result<u64>{bytes(self.terms.capacity(),std::mem::size_of::<(&Value,f64)>())}
    /// Exact affine normal-coordinate endpoints and independently
    /// differentiated clock slopes of the *original* reduced gap. The
    /// positive normalization can be omitted when proving gap signs.
    pub fn affine_endpoint(&self,coordinates:&[f64],velocity:&[f64],time:f64,b:&mut Budget,c:&AtomicBool)
        ->Result<Option<[Range;2]>>{
        use crate::native_geometry::exact_affine_enclosure;
        b.with_live_scope(|b|{
            let n=self.terms.len();
            b.reserve(bytes(n,24)?)?;
            let (mut coefficients,mut values,mut slopes)=(Vec::new(),Vec::new(),Vec::new());
            coefficients.try_reserve_exact(n)?;values.try_reserve_exact(n)?;slopes.try_reserve_exact(n)?;
            for &(term,k) in &self.terms{
                b.charge(12,c)?;
                let (value,rate)=match term["op"].as_str(){
                    Some("coordinate")=>{
                        let i=size(&term["index"])?;
                        (*coordinates.get(i).ok_or("E_BINDING: original seating focal coordinate")?,
                            *velocity.get(i).ok_or("E_BINDING: original seating focal velocity")?)
                    },
                    Some("time")=>(time,1.),
                    _=>return Ok(None),
                };
                coefficients.push(k);values.push(value);slopes.push(rate);
            }
            let [lo,hi]=exact_affine_enclosure(&coefficients,&values,self.base,b,c)?;
            let [dl,dh]=exact_affine_enclosure(&coefficients,&slopes,0.,b,c)?;
            Ok(Some([Range::interval(lo,hi),Range::interval(dl,dh)]))
        })
    }
    /// Reopen the exact affine source law on the actual retained path.
    /// Two zero endpoint values establish a zero linear gap; for Hermite
    /// curves both exact endpoint rates must also vanish. This determines
    /// the complete polynomial, not just its start and end samples.
    pub fn closes_on_affine_path(&self,path:&super::continuous::Path<'_>,start:f64,b:&mut Budget,c:&AtomicBool)->Result<bool>{
        use crate::native_geometry::exact_affine_enclosure;
        let [end,high]=exact_affine_enclosure(&[1.,1.],&[start,path.dt],0.,b,c)?;
        if end!=high{return Ok(false);}
        let zero=|v:Range|v.defined&&v.low==0.&&v.high==0.;
        let Some([first,first_rate])=self.affine_endpoint(path.previous,path.previous_velocity,start,b,c)?else{return Ok(false);};
        let Some([last,last_rate])=self.affine_endpoint(path.current,path.current_velocity,end,b,c)?else{return Ok(false);};
        Ok(zero(first)&&zero(last)&&(!path.cubic||zero(first_rate)&&zero(last_rate)))
    }

    pub fn evaluate(&self,state:expression::State<'_>,rate_scale:f64,with_gradient:bool,
        program:&Value,b:&mut Budget,c:&AtomicBool)->Result<(f64,Vec<(usize,f64)>)>{
        let result=b.with_live_scope(|b|{
            let mut sum=self.base;let mut gradient=BTreeMap::<usize,f64>::new();
            for &(term,coefficient) in &self.terms{
                b.charge(16,c)?;
                let value=if with_gradient{
                    let (value,part)=expression::position_gradient(term,state,rate_scale,program,b,c)?;
                    for (index,v) in part{
                        b.charge(8,c)?;
                        if !gradient.contains_key(&index){b.reserve(128)?;}
                        *gradient.entry(index).or_default()+=coefficient*v;
                    }
                    value
                }else{expression::scalar(term,state,program,b,c)?};
                sum+=coefficient*value;
            }
            b.reserve(bytes(gradient.len(),std::mem::size_of::<(usize,f64)>())?)?;
            let gradient=gradient.into_iter().filter(|(_,x)|*x!=0.).map(|(i,x)|(i,x/self.norm)).collect::<Vec<_>>();
            let value=sum/self.norm;
            if !value.is_finite()||gradient.iter().any(|(_,v)|!v.is_finite()){
                return Err("E_NUMERIC: actual source-reduced fixed-normal contact equation".into());
            }
            Ok((value,gradient))
        })?;
        b.reserve(bytes(result.1.capacity(),std::mem::size_of::<(usize,f64)>())?)?;
        Ok(result)
    }
}

#[derive(Clone,Copy)]
pub(super) struct Feature<'a>{
    chart:Chart,
    p:[&'a Value;3],
    body:[[&'a Value;3];3],
    basis:[&'a [Value];2],
    world:Option<[[&'a Value;3];6]>,
    focal:usize,
}
impl<'a> Feature<'a>{
    pub fn read(source:&'a Value)->Result<Option<Self>>{
        let Some(chart)=chart(source)?else{return Ok(None);};
        let binding=&source["geometryBinding"];
        let values=components(&binding["anchors"]["first"]["barycentric"])?;
        let mut first=[0.;3];for (v,s) in first.iter_mut().zip(values){*v=real(s)?;}
        let Some(corner)=first.iter().position(|v|*v==1.)else{return Err("E_SCOPE: exact original focal vertex required for moving fixed-normal face".into());};
        if first.iter().enumerate().any(|(i,&w)|i!=corner&&w!=0.)||
            binding["normal"]!="oriented-second-face"||
            source["normalOffset"]["op"]!="constant"||real(&source["normalOffset"]["value"])?!=0.||
            real(&source["coefficient"])?<0.||real(&source["compliance"])?!=0.{
            return Err("E_SCOPE: original rigid zero-sheet material vertex and moving finite opposing face required".into());
        }
        let basis=source["basisVectors"].as_array().filter(|v|v.len()==2).ok_or("E_BINDING: actual declared face friction chart")?;
        let basis=[components(&basis[0])?,components(&basis[1])?];
        if chart.direction.is_none()&&!chart.material_carrier(){
            for (i,direction) in basis.iter().enumerate(){
                for (j,component) in direction.iter().enumerate(){
                    let measure=if component["op"]=="constant"{real(&component["value"])?}else{real(component)?};
                    if measure!=if j==chart.tangent()[i]{chart.scale(i)}else{0.}{
                        return Err("E_BINDING: actual signed orthonormal Cartesian tangents must match their native chart".into());
                    }
                }
            }
        }
        // Exact source geometry independently validates this original bound
        // anchor AST before this extraction is consumed by any solver.
        let mut world=[[&Value::Null;3];6];
        for (axis,d) in components(&source["relativeDisplacement"])?.iter().enumerate(){
            let delta=args(d,"sub",2)?;
            for side in 0..2{
                let terms=args(&delta[side],"add",3)?;
                for i in 0..3{world[side*3+i][axis]=&args(&terms[i],"mul",2)?[1];}
            }
        }
        let local=|axes:[&'a Value;3]|->Result<[&'a Value;3]>{
            if !chart.material_carrier(){return Ok(axes);}
            let sum=args(axes[0],"add",4)?;
            Ok([&args(&sum[0],"mul",2)?[1],&args(&sum[1],"mul",2)?[1],&args(&sum[2],"mul",2)?[1]])
        };
        let p=if chart.independent_body(){
            let point=args(world[corner][0],"add",4)?;
            let offsets=[&args(&point[0],"mul",2)?[1],&args(&point[1],"mul",2)?[1],&args(&point[2],"mul",2)?[1]];
            let shift=[&point[3],&args(world[corner][1],"add",4)?[3],&args(world[corner][2],"add",4)?[3]];
            local(super::rotating_face::focal_world_target(shift,offsets)?)?
        }else{local(world[corner])?};
        let body=[local(world[3])?,local(world[4])?,local(world[5])?];
        Ok(Some(Self{chart,p,body,basis,world:chart.material_carrier().then_some(world),focal:corner}))
    }
    pub fn admit_fixed_tangents(self,source:&Value,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
        use crate::native_geometry::exact_affine_enclosure;
        let anchor=components(&source["geometryBinding"]["anchors"]["second"]["barycentric"])?;
        let weights=[real(&anchor[0])?,real(&anchor[1])?,real(&anchor[2])?];
        if weights.iter().any(|v|*v<0.||*v>1.)||exact_affine_enclosure(&[1.;3],&weights,-1.,b,c)?!=[0.,0.]{
            return Err("E_BINDING: original fixed-normal face anchor must preserve exact affine translation".into());
        }
        if let Some(world)=self.world{
            let carrier=super::rotating_face::Carrier::read(world,self.chart,0,self.focal,program,b,c)?;
            carrier.tangent_binding(self.basis,self.chart,b,c)?;
            return Ok(());
        }
        let Some(normal)=self.chart.direction else{return Ok(());};
        for row in self.basis{
            for expression in row{let extent=super::held(expression,b,c)?;b.charge(extent,c)?;}
        }
        let a=normalized_raw(self.basis[0])?;
        let z=normalized_raw(self.basis[1])?;
        if let Some(reference)=self.chart.reference_axis{
            // e_ref × n and n × (e_ref × n) are analytically orthogonal
            // and positively oriented for every nonparallel signed axis.
            // The source really computes those expressions, including
            // separate exact Euclidean norms, rather than supplying rounded
            // approximate tangent components.
            bind_cross(a,|term,i|Ok(literal(term)?==if i==reference{1.}else{0.}),
                |term,i|Ok(literal(term)?==normal[i]))?;
            bind_cross(z,|term,i|Ok(literal(term)?==normal[i]),|term,i|Ok(term==a[i]))?;
            return Ok(());
        }
        let a=[literal(a[0])?,literal(a[1])?,literal(a[2])?];
        let z=[literal(z[0])?,literal(z[1])?,literal(z[2])?];
        if a==[0.;3]||z==[0.;3]{return Err("E_BINDING: nonzero fixed tangent directions".into());}
        for (first,second) in [(a,normal),(z,normal),(a,z)]{
            if exact_affine_enclosure(&first,&second,0.,b,c)?!=[0.,0.]{
                return Err("E_BINDING: exact world tangent basis must be orthogonal to its actual fixed-normal family".into());
            }
        }
        let [i,j]=self.chart.tangent();
        let p=exact_affine_enclosure(&[a[i],-a[j]],&[z[j],z[i]],0.,b,c)?;
        if !(if self.chart.sign>0.{p[0]>0.}else{p[1]<0.}){
            return Err("E_BINDING: actual fixed material tangent frame must be positively oriented".into());
        }
        Ok(())
    }
    pub fn prepare_normal_gap(self,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<FixedNormalGap<'a>>>{
        if self.chart.direction.is_none()&&!self.chart.material_carrier(){return Ok(None);}
        super::collision::prepare_fixed_normal_gap(self.p,self.body,self.chart.direction(),program,b,c)
    }
    pub fn fixed_normal_direction(self)->Option<[f64;3]>{self.chart.direction}
    pub fn rotating_scope(self)->Option<[Option<usize>;2]>{self.chart.carrier_scope()}
    pub fn independent_body_rotation(self)->Option<Option<usize>>{self.chart.independent_body_scope()}
    pub fn body_local_rotor(self)->Option<usize>{self.chart.body_local_rotor_axis}
    pub fn solved_rotor(self)->bool{self.chart.solved_rotor()}
    pub fn solved_spatial_body(self)->bool{self.chart.solved_spatial_body()}
    fn numerical_weights(self,state:expression::State<'_>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<[f64;3]>{
        let [i,j]=self.chart.tangent();
        let delta=|terms:[&Value;3],b:&mut Budget|->Result<[f64;3]>{
            let mut out=[0.;3];
            for k in 0..3{
                if self.chart.direction.is_some()||k!=self.chart.axis{
                    out[k]=expression::scalar(terms[k],state,program,b,c)?;
                }
            }
            Ok(out)
        };
        let p=delta(self.p,b)?;let a=delta(self.body[0],b)?;let z=delta(self.body[1],b)?;let w=delta(self.body[2],b)?;
        let sub=|a:[f64;3],z:[f64;3]|-> [f64;3]{std::array::from_fn(|k|a[k]-z[k])};
        let det=|a:[f64;3],z:[f64;3]|a[i]*z[j]-a[j]*z[i];
        let (u,v,mut p)=(sub(z,a),sub(w,a),sub(p,a));
        // The Newton/XPBD trial can open the hard gap. Follow the
        // *orthogonal* material projection so that a trial normal
        // correction cannot invent in-plane contact motion. The independent
        // retained-clock geometry permits use of the same chart only after
        // strict, exact focal reprojection to the actual finite sheet.
        if let Some(direction)=self.chart.direction{
            let scale=direction[self.chart.axis].abs();
            let n=direction.map(|x|x/scale);
            let factor=super::dot(&n,&p)?/super::dot(&n,&n)?;
            for k in 0..3{p[k]-=factor*n[k];}
        }
        let area=det(u,v);
        if !area.is_finite()||area*self.chart.sign<=0.{return Err("E_UNIDENTIFIED: actual fixed-normal support face orientation or metric lost".into());}
        let x=det(p,v)/area;let y=det(u,p)/area;
        let row=[1.-x-y,x,y];
        if row.iter().any(|&v|!(0.<v&&v<1.)){
            return Err("E_UNIDENTIFIED: active friction vertex does not reopen strictly on its actual finite body face".into());
        }
        Ok(row)
    }
    fn oblique_incremental(self,row:usize,weights:[f64;3],state:expression::State<'_>,start:expression::State<'_>,
        with_gradient:bool,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<(f64,Vec<(usize,f64)>)>{
        use crate::native_geometry::exact_affine_enclosure;
        let components=normalized_raw(self.basis[row])?;
        let mut raw=[0.;3];
        for (out,term) in raw.iter_mut().zip(components){*out=expression::scalar(term,state,program,b,c)?;}
        let norm=libm::hypot(libm::hypot(raw[0],raw[1]),raw[2]);
        if !norm.is_finite()||norm<=0.{return Err("E_NUMERIC: actual fixed tangent norm".into());}
        let project=|value:[f64;3],b:&mut Budget|->Result<f64>{
            let [low,high]=exact_affine_enclosure(&raw,&value,0.,b,c)?;
            Ok((low+(high-low)*0.5)/norm)
        };
        let mut value=0.;let mut gradient=BTreeMap::<usize,f64>::new();
        for (terms,weight) in [self.p,self.body[0],self.body[1],self.body[2]].into_iter()
            .zip([1.,-weights[0],-weights[1],-weights[2]]){
            let (increment,part)=b.with_live_scope(|b|{
                let mut movement=[0.;3];let mut partials=BTreeMap::<usize,[f64;3]>::new();
                for (axis,term) in terms.into_iter().enumerate(){
                    b.charge(16,c)?;
                    if raw[axis]==0.{continue;}
                    let origin=expression::scalar(term,start,program,b,c)?;
                    if with_gradient{
                        let (position,partial)=expression::position_gradient(term,state,0.,program,b,c)?;
                        movement[axis]=position-origin;
                        for (i,entry) in partial{
                            b.charge(12,c)?;
                            if !partials.contains_key(&i){b.reserve(128)?;}
                            partials.entry(i).or_insert([0.;3])[axis]=entry;
                        }
                    }else{movement[axis]=expression::scalar(term,state,program,b,c)?-origin;}
                }
                b.reserve(bytes(partials.len(),std::mem::size_of::<(usize,f64)>())?)?;
                let mut result=Vec::new();result.try_reserve_exact(partials.len())?;
                for (i,entry) in partials{
                    let projected=project(entry,b)?;
                    if projected!=0.{result.push((i,projected));}
                }
                Ok((project(movement,b)?,result))
            })?;
            let retained=bytes(part.capacity(),std::mem::size_of::<(usize,f64)>())?;
            b.reserve(retained)?;
            value+=weight*increment;
            for (index,v) in part{
                b.charge(8,c)?;
                if !gradient.contains_key(&index){b.reserve(128)?;}
                *gradient.entry(index).or_default()+=weight*v;
            }
            b.release(retained);
        }
        b.reserve(bytes(gradient.len(),std::mem::size_of::<(usize,f64)>())?)?;
        let result=gradient.into_iter().filter(|(_,v)|*v!=0.).collect::<Vec<_>>();
        if !value.is_finite()||result.iter().any(|(_,v)|!v.is_finite()){
            return Err("E_NUMERIC: actual oblique material increment or virtual work".into());
        }
        Ok((value,result))
    }
    pub fn incremental(self,row:usize,state:expression::State<'_>,start:expression::State<'_>,with_gradient:bool,
        program:&Value,b:&mut Budget,c:&AtomicBool)->Result<(f64,Vec<(usize,f64)>)>{
        let result=b.with_live_scope(|b|{
            let weights=self.numerical_weights(state,program,b,c)?;
            if self.chart.direction.is_some(){return self.oblique_incremental(row,weights,state,start,with_gradient,program,b,c);}
            let mut value=0.;let mut covector=BTreeMap::<usize,f64>::new();
            for axis in 0..3{
                let tangent=if self.chart.tangent()[row]==axis{self.chart.scale(row)}else{0.};
                if tangent==0.{continue;}
                let terms=[self.p[axis],self.body[0][axis],self.body[1][axis],self.body[2][axis]];
                for (term,w) in terms.into_iter().zip([1.,-weights[0],-weights[1],-weights[2]]){
                    b.charge(32,c)?;
                    let direction=w*tangent;
                    let origin=expression::scalar(term,start,program,b,c)?;
                    if with_gradient{
                        let (v,g)=expression::position_gradient(term,state,0.,program,b,c)?;
                        value+=direction*(v-origin);
                        for (index,x) in g{
                            b.charge(16,c)?;if !covector.contains_key(&index){b.reserve(128)?;}
                            *covector.entry(index).or_default()+=direction*x;
                        }
                    }else{value+=direction*(expression::scalar(term,state,program,b,c)?-origin);}
                }
            }
            let result=covector.into_iter().filter(|(_,v)|*v!=0.).collect::<Vec<_>>();
            if !value.is_finite()||result.iter().any(|(_,v)|!v.is_finite()){
                return Err("E_NUMERIC: actual weighted face material increment or virtual work".into());
            }
            Ok((value,result))
        })?;
        b.reserve(bytes(result.1.capacity(),std::mem::size_of::<(usize,f64)>())?)?;
        Ok(result)
    }

    fn narrowed_weights(self,guard:[Range;3],state:&State<'_>,program:&Value,b:&mut Budget,c:&AtomicBool)
        ->Result<Option<[Range;3]>>{
        let [i,j]=self.chart.tangent();
        let plane=|terms:[&Value;3],b:&mut Budget|->Result<[Range;2]>{
            Ok([interval::evaluate(terms[i],state,program,b,c)?,interval::evaluate(terms[j],state,program,b,c)?])
        };
        let p=plane(self.p,b)?;let a=plane(self.body[0],b)?;let z=plane(self.body[1],b)?;let w=plane(self.body[2],b)?;
        let sub=|a:[Range;2],z:[Range;2]|[a[0].sub(z[0]),a[1].sub(z[1])];
        let det=|a:[Range;2],z:[Range;2]|a[0].mul(z[1]).sub(a[1].mul(z[0]));
        let (u,v,p)=(sub(z,a),sub(w,a),sub(p,a));
        let area=det(u,v);let orientation=area.mul(Range::exact(self.chart.sign));
        // A wide local independent enclosure need not disprove the more
        // correlated whole collision cell. Use the borrowed proof in that
        // case; never narrow with an undefined or backwards observation.
        if orientation.defined&&orientation.high<=0.{return Ok(None);}
        if !orientation.defined||orientation.low<=0.{return Ok(Some(guard));}
        let x=det(p,v).div(area);let y=det(u,p).div(area);
        let row=[Range::exact(1.).sub(x).sub(y),x,y];
        let covered=std::array::from_fn(|i|if row[i].defined{
            Range::interval(guard[i].low.max(row[i].low),guard[i].high.min(row[i].high))
        }else{guard[i]});
        Ok(covered.iter().all(|v|v.defined).then_some(covered))
    }

    pub fn continuous(self,weights:[Range;3],state:&State<'_>,n:usize,program:&Value,b:&mut Budget,c:&AtomicBool)
        ->Result<Option<([Range;2],[Vec<Range>;2])>>{
        let zero=Range::exact(0.);
        if weights.iter().any(|x|!x.defined||x.low<=0.||x.high>=1.){return Ok(None);}
        let Some(weights)=self.narrowed_weights(weights,state,program,b,c)?else{return Ok(None);};
        let mut slip=[zero;2];
        b.reserve(bytes(n,2*std::mem::size_of::<Range>())?)?;
        let mut columns=[vec![zero;n],vec![zero;n]];
        for row in 0..2{
            for axis in 0..3{
                let tangent=if self.chart.direction.is_some(){interval::evaluate(&self.basis[row][axis],state,program,b,c)?}
                    else if self.chart.tangent()[row]==axis{Range::exact(self.chart.scale(row))}else{zero};
                if !tangent.defined{return Ok(None);}
                if tangent.low==0.&&tangent.high==0.{continue;}
                let delta=[self.p[axis],self.body[0][axis],self.body[1][axis],self.body[2][axis]];
                // Differentiate the fixed-current-weight material point,
                // not the contact chart trajectory. A common translation
                // cancels before multiplying by widened barycentrics.
                let relative=|[p,a,z,w]:[Range;4]|p.sub(a)
                    .sub(weights[1].mul(z.sub(a))).sub(weights[2].mul(w.sub(a))).mul(tangent);
                let mut rates=[zero;4];
                for (term,v) in delta.into_iter().zip(&mut rates){
                    b.charge(24,c)?;
                    *v=interval::evaluate_with_rate(term,state,&|_|Ok(zero),program,b,c)?.1;
                }
                slip[row]=slip[row].add(relative(rates));
                for (j,out) in columns[row].iter_mut().enumerate(){
                    let mut partials=[zero;4];
                    for (term,v) in delta.into_iter().zip(&mut partials){
                        b.charge(12,c)?;
                        *v=interval::evaluate_with_coordinate_partial(term,state,j,program,b,c)?.1;
                    }
                    *out=out.add(relative(partials));
                    if !out.defined{return Ok(None);}
                }
            }
            if !slip[row].defined{return Ok(None);}
        }
        Ok(Some((slip,columns)))
    }
}

#[cfg(test)]
mod future_sustained_friction{
    use super::*;
    use serde_json::json;
    #[derive(Clone, Copy)]
    enum CarrierClock { Steady, Reversing, AxialReversing, Spatial, ReflectedSpatial, SolvedRotor, SolvedSpatialBody }
    fn scene_with_carrier(tilted:bool,oblique:bool,rotating:bool,independent:bool,off_pivot:bool)->(Value,Value){
        scene_with_carrier_clock(tilted,oblique,rotating,independent,off_pivot,CarrierClock::Steady)
    }
    fn scene_with_carrier_clock(tilted:bool,oblique:bool,rotating:bool,independent:bool,off_pivot:bool,clock:CarrierClock)->(Value,Value){
        let e=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let c=|value:f64|json!({"op":"constant","value":value});
        let q=|i:usize|json!({"op":"coordinate","index":i});
        let normalized=|raw:[Value;3]|{
            let length=e("sqrt",vec![e("add",raw.iter().map(|v|e("mul",vec![v.clone(),v.clone()])).collect())]);
            raw.map(|v|e("div",vec![v,length.clone()]))
        };
        let cross=|a:&[Value;3],z:&[Value;3]|std::array::from_fn(|k|{
            let i=(k+1)%3;let j=(k+2)%3;
            e("sub",vec![e("mul",vec![a[i].clone(),z[j].clone()]),e("mul",vec![a[j].clone(),z[i].clone()])])
        });
        let time=json!({"op":"time"});
        let profile=|rate:f64,offset:f64|{
            let linear=e("mul",vec![c(rate),time.clone()]);
            match clock{
                CarrierClock::Steady|CarrierClock::Spatial|CarrierClock::ReflectedSpatial|CarrierClock::SolvedRotor|CarrierClock::SolvedSpatialBody if offset==0.=>linear,
                CarrierClock::Steady|CarrierClock::Spatial|CarrierClock::ReflectedSpatial|CarrierClock::SolvedRotor|CarrierClock::SolvedSpatialBody=>e("add",vec![c(offset),linear]),
                // θ(t) = offset + rate·t·(1−4t), so θ′ changes
                // sign at the exact interior source time t=1/8 s.
                _=>e("add",vec![c(offset),e("mul",vec![linear,e("sub",vec![c(1.),e("mul",vec![c(4.),time.clone()])])])]),
            }
        };
        let angle=profile(0.5,0.);
        let sine=e("sin",vec![angle.clone()]);let cosine=e("cos",vec![angle]);
        let carrier_axis=if matches!(clock,CarrierClock::AxialReversing){2}else{1};
        let carrier=if carrier_axis==2{
            [[cosine.clone(),e("neg",vec![sine.clone()]),c(0.)],
                [sine,cosine,c(0.)],[c(0.),c(0.),c(1.)]]
        }else{
            [[cosine.clone(),c(0.),sine.clone()],
                [c(0.),c(1.),c(0.)],[e("neg",vec![sine]),c(0.),cosine]]
        };
        let solved_spatial_body=matches!(clock,CarrierClock::SolvedSpatialBody);
        let spatial=matches!(clock,CarrierClock::Spatial|CarrierClock::ReflectedSpatial)||solved_spatial_body;
        let carrier=if spatial{
            let roll=profile(0.375,-0.0625);
            let rs=e("sin",vec![roll.clone()]);let rc=e("cos",vec![roll]);
            let cross_axis=if matches!(clock,CarrierClock::ReflectedSpatial){
                [[c(-1.),c(0.),c(0.)],[c(0.),c(1.),c(0.)],[c(0.),c(0.),c(1.)]]
            }else{
                [[c(1.),c(0.),c(0.)],[c(0.),rc.clone(),e("neg",vec![rs.clone()])],[c(0.),rs,rc]]
            };
            std::array::from_fn(|i|std::array::from_fn(|j|{
                let mut terms=(0..3).map(|k|e("mul",vec![cross_axis[i][k].clone(),carrier[k][j].clone()])).collect::<Vec<_>>();
                terms.push(e("mul",vec![c(0.),c(0.)]));
                e("add",terms)
            }))
        }else{carrier};
        let body_angle=profile(0.25,0.125);
        let body_sine=e("sin",vec![body_angle.clone()]);let body_cosine=e("cos",vec![body_angle]);
        let body_carrier=[[c(1.),c(0.),c(0.)],[c(0.),body_cosine.clone(),e("neg",vec![body_sine.clone()])],
            [c(0.),body_sine,body_cosine]];
        let body_carrier=if spatial&&independent{
            let yaw=if solved_spatial_body{e("mul",vec![c(1.),q(4)])}else{profile(-0.25,0.0625)};
            let cs=e("cos",vec![yaw.clone()]);let sn=e("sin",vec![yaw]);
            let secondary=[[cs.clone(),e("neg",vec![sn.clone()]),c(0.)],
                [sn,cs,c(0.)],[c(0.),c(0.),c(1.)]];
            std::array::from_fn(|i|std::array::from_fn(|j|{
                let mut terms=(0..3).map(|k|e("mul",vec![body_carrier[i][k].clone(),secondary[k][j].clone()])).collect::<Vec<_>>();
                terms.push(e("mul",vec![c(0.),c(0.)]));
                e("add",terms)
            }))
        }else{body_carrier};
        let solved_rotor=matches!(clock,CarrierClock::SolvedRotor);
        // Original generalized angular arc length, explicitly scaled here
        // by one radian per metre rather than a fictitious external pose.
        let rotor_angle=if solved_rotor{e("mul",vec![c(1.),q(4)])}else{profile(0.375,0.0625)};
        let rotor_sine=e("sin",vec![rotor_angle.clone()]);let rotor_cosine=e("cos",vec![rotor_angle]);
        let local_rotor=[[rotor_cosine.clone(),c(0.),rotor_sine.clone()],[c(0.),c(1.),c(0.)],
            [e("neg",vec![rotor_sine]),c(0.),rotor_cosine]];
        let shift=[e("mul",vec![c(0.5),time.clone()]),c(0.),e("mul",vec![c(-0.25),time])];
        let axis=if rotating{
            std::array::from_fn(|j|std::array::from_fn(|i|carrier[i][j].clone()))
        }else if oblique{
            let normal=[c(4.),c(0.),c(3.)];let x=cross(&[c(0.),c(1.),c(0.)],&normal);let y=cross(&normal,&x);
            [normalized(x),normalized(y)]
        }else{[[c(1.),c(0.),c(0.)],[c(0.),c(1.),c(0.)]]};
        fn scale(source:&Value,value:f64)->Value{
            let literal=|x:f64|json!({"op":"constant","value":x});
            match source["op"].as_str(){
                Some("constant")=>literal(value*source["value"].as_f64().unwrap()),
                Some("add")=>json!({"op":"add","args":source["args"].as_array().unwrap().iter().map(|v|scale(v,value)).collect::<Vec<_>>()}),
                Some("mul") if source["args"][0]["op"]=="constant"=>
                    scale(&source["args"][1],value*source["args"][0]["value"].as_f64().unwrap()),
                _=>json!({"op":"mul","args":[literal(value),source]})
            }
        }
        let world=|local:[Value;3]| if rotating{
            std::array::from_fn(|i|{
                let mut terms=(0..3).map(|j|e("mul",vec![carrier[i][j].clone(),local[j].clone()])).collect::<Vec<_>>();
                terms.push(shift[i].clone());
                e("add",terms)
            })
        }else if oblique{
            // Integer raw chart avoids rounding geometry to a merely near
            // plane. Its physical material metric is five metres per chart unit.
            let first=e("add",vec![scale(&local[0],3.),scale(&local[2],4.)]);
            let third=e("add",vec![scale(&local[0],-4.),scale(&local[2],3.)]);
            [first,local[1].clone(),third]
        }else{local};
        let mut vertices=Vec::new();let mut triangles=Vec::new();let mut constraints=Vec::new();let mut windows=Vec::new();
        let mut physics=serde_json::Map::new();
        let start=json!({"numerator":0,"denominator":1});let end=json!({"numerator":1,"denominator":4});
        for (slot,(origin,body,ground,rate)) in [(0.,"left","surface-A",0.125),(4.,"right","surface-B",0.0625)].into_iter().enumerate(){
            let qx=2*slot;let qz=qx+1;
            let local=[[q(qx),c(0.5),q(qz)],
                [e("add",vec![q(qx),c(0.25)]),c(0.5),e("add",vec![q(qz),c(0.25)])],
                [q(qx),c(0.75),e("add",vec![q(qz),c(0.25)])]];
            let point=if off_pivot{
                let anchor=[0.,0.,0.25];
                let rotated_normal=e("add",(0..3).map(|j|e("mul",vec![local_rotor[2][j].clone(),c(anchor[j])])).collect());
                // Ordinary contact-actuator placement adjusts only the
                // signed normal coordinate. It does not cancel any of
                // the material point's in-plane rotational speed.
                let qnormal=if tilted&&slot==1{q(qz)}else{e("sub",vec![q(qz),rotated_normal])};
                let center=[q(qx),c(0.5),qnormal];
                [[0.,0.,0.],[0.25,0.,0.25],[0.,0.25,0.25]].map(|relative|{
                    let local=std::array::from_fn(|i|{
                        let mut terms=(0..3).map(|j|e("mul",vec![local_rotor[i][j].clone(),c(anchor[j]+relative[j])])).collect::<Vec<_>>();
                        terms.push(center[i].clone());e("add",terms)
                    });
                    world(local)
                })
            }else if independent{
                let pivot=world(local[0].clone());
                let body_anchor=[1.,-0.25,0.5];
                let origin: [Value;3]=std::array::from_fn(|i|{
                    let offset=e("add",(0..3).map(|j|e("mul",vec![body_carrier[i][j].clone(),c(body_anchor[j])])).collect());
                    e("sub",vec![pivot[i].clone(),offset])
                });
                let offset=if solved_spatial_body{0.015625}else if tilted&&slot==1{-0.25}else{0.25};
                [[0.,0.,0.],[0.25,0.,offset],[0.,0.25,0.25]].map(|relative|{
                    std::array::from_fn(|i|{
                        let mut terms=(0..3).map(|j|e("mul",vec![body_carrier[i][j].clone(),c(body_anchor[j]+relative[j])])).collect::<Vec<_>>();
                        terms.push(origin[i].clone());
                        e("add",terms)
                    })
                })
            }else{local.map(world)};
            let translation=e("mul",vec![c(rate),json!({"op":"time"})]);
            let shear=e("mul",vec![c(0.125),json!({"op":"time"})]);
            let out=if tilted&&!independent&&!off_pivot&&slot==1{e("mul",vec![c(0.125),json!({"op":"time"})])}else{c(0.)};
            let support=[[e("add",vec![c(origin),translation.clone()]),c(0.),c(0.)],
                [e("add",vec![c(origin+2.),translation.clone(),shear]),c(0.),c(0.)],
                [e("add",vec![c(origin),translation.clone()]),c(2.),out]].map(world);
            for (name,shape) in [(body,&point),(ground,&support)]{
                let offset=vertices.len();
                physics.insert(name.into(),json!({"domain":"surface","thickness":0.}));
                for (i,position) in shape.iter().enumerate(){
                    vertices.push(json!({"id":offset+i,"source":{"component":name,"vertex":i},"position":position}));
                }
                triangles.push(json!({"id":name,"source":{"component":name,"triangle":0},"vertices":[offset,offset+1,offset+2],"thickness":0.}));
            }
            let weights=[[1.,0.,0.],[0.5,0.25,0.25]];
            let bary=|face:&[[Value;3];3],w:[f64;3],i:usize|
                e("add",(0..3).map(|k|e("mul",vec![c(w[k]),face[k][i].clone()])).collect());
            let delta=(0..3).map(|i|
                e("sub",vec![bary(&point,weights[0],i),bary(&support,weights[1],i)])).collect::<Vec<_>>();
            let edge=|i:usize,k:usize|e("sub",vec![support[i][k].clone(),support[0][k].clone()]);
            let raw=(0..3).map(|k|{let i=(k+1)%3;let j=(k+2)%3;
                e("sub",vec![e("mul",vec![edge(1,i),edge(2,j)]),e("mul",vec![edge(1,j),edge(2,i)])])
            }).collect::<Vec<_>>();
            let length=e("sqrt",vec![e("add",raw.iter().map(|v|e("mul",vec![v.clone(),v.clone()])).collect())]);
            let normal=raw.into_iter().map(|v|e("div",vec![v,length.clone()])).collect::<Vec<_>>();
            let project=|basis:&[Value]|e("add",(0..3).map(|k|e("mul",vec![basis[k].clone(),delta[k].clone()])).collect());
            let frame=if off_pivot{json!({"schema":if solved_rotor{SOLVED_OFF_PIVOT_ROTOR_SCHEMA}else{OFF_PIVOT_ROTOR_SCHEMA},
                "transport":TRANSPORT,"id":ground,
                "localNormalAxis":2,"localNormalSign":1,"worldRotationAxis":carrier_axis,"bodyLocalRotorAxis":1,
                "parameterEvidence":["calibrated actual driven rotor translation and material contact"]})}
            else if independent&&spatial{json!({"schema":if solved_spatial_body{SOLVED_INDEPENDENT_PROPER_SPATIAL_SCHEMA}
                    else{INDEPENDENT_PROPER_SPATIAL_SCHEMA},"transport":TRANSPORT,"id":ground,
                "localNormalAxis":2,"localNormalSign":1,
                "parameterEvidence":["independent proper original support and body orientation fields with measured material pivot"]})}
            else if independent{json!({"schema":INDEPENDENT_ROTATING_SCHEMA,"transport":TRANSPORT,"id":ground,
                "localNormalAxis":2,"localNormalSign":1,"worldRotationAxis":carrier_axis,"bodyWorldRotationAxis":0,
                "parameterEvidence":["actual independently calibrated support and body motions"]})}
            else if spatial{json!({"schema":PROPER_SPATIAL_SCHEMA,"transport":TRANSPORT,"id":ground,
                "localNormalAxis":2,"localNormalSign":1,
                "parameterEvidence":["independent non-collinear original orientation histories and material coefficient"]})}
            else if rotating{json!({"schema":ROTATING_SCHEMA,"transport":TRANSPORT,"id":ground,
                "localNormalAxis":2,"localNormalSign":1,"worldRotationAxis":carrier_axis,
                "parameterEvidence":["actual calibrated nonzero carrier rotation and material coefficient"]})}
            else if oblique{json!({"schema":OBLIQUE_SCHEMA,"transport":TRANSPORT,"id":ground,
                "worldNormalDirection":[4.,0.,3.],"worldTangentReferenceAxis":1,"parameterEvidence":["actual original oblique moving calibration"]})}
            else{json!({"schema":SCHEMA,"transport":TRANSPORT,"id":ground,"worldNormalAxis":2,"worldNormalSign":1,
                "parameterEvidence":["actual original moving material fixture calibration"]})};
            constraints.push(json!({"id":body,"kind":"nonnegative","unit":"m","compliance":0.,"residualScale":1.,"continuousTolerance":1e-8,
                "expression":e("add",vec![project(&normal),c(0.)]),
                "friction":{"coefficient":0.5,"basis":"orthonormal-material-displacement","unit":"m","compliance":0.,"residualScale":1.,"multiplierScale":1.,
                    "frame":frame,
                    "geometryBinding":{"frame":"world","units":"m","normal":"oriented-second-face",
                        "first":{"component":body,"triangle":0},"second":{"component":ground,"triangle":0},
                        "anchors":{"first":{"component":body,"triangle":0,"barycentric":weights[0]},
                            "second":{"component":ground,"triangle":0,"barycentric":weights[1]}}},
                    "normalOffset":c(0.),"normalVector":normal,"relativeDisplacement":delta,"basisVectors":axis,
                    "expressions":[project(&axis[0]),project(&axis[1])]}}));
            windows.push(json!({"constraint":body,"startClock":start,"endClock":end}));
        }
        let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"constrained-step",
            "maximumExpressionNodes":8192,"maximumExpressionDepth":40,"maximumIterations":32,"residualTolerance":1e-8,"warmStart":false,
            "frictionSolve":{"allowMovingCartesianFaceTransport":true,"allowMovingFixedNormalFaceTransport":true,"allowCoRotatingFaceTransport":true,"allowIndependentRotatingFaceTransport":true,"allowOffPivotRotorFaceTransport":true,
                "basisTolerance":0.08,"pivotTolerance":1e-9,
                "maximumIterations":32,"multiplierTolerance":1e-9},"forceSolve":{"maximumForceIterationsPerStage":1},
            "continuous":{"maximumIntervals":64,"maximumDepth":10,"minimumParameterWidth":1e-6,"scaledTolerance":1e-8,
                "forceBalance":{"schema":"asterion.native-affine-manifold-force-balance-policy/1","maximumCoordinates":4,"maximumConstraints":2,
                    "absoluteToleranceNewtons":1e-5,"requireFiniteLoadSupportWindows":true}},
            "collision":{"maximumVertices":12,"maximumTriangles":4,"maximumPairs":6,"maximumCoverageCells":16,
                "leafTriangles":2,"maximumIntervals":64,"maximumDepth":10,"minimumParameterWidth":1e-6,
                "allowBoundSurfaceContact":true,"contactLawWindows":windows}});
        // This fixture reverses angular motion, not the signed material
        // slip needed by its constant left drive. The extra linear speed
        // keeps the off-pivot contact sliding forward even at peak
        // backward rotor speed. Other authored motion cases are unchanged.
        let left_speed=if off_pivot&&matches!(clock,CarrierClock::Reversing){0.28125}else{0.25};
        let inputs=json!({"dt":0.25,"time":0.,"damping":0.,"clock":{"start":start,"end":end,"units":"s"},
            "trajectory":{"interpolation":"linear"},"inverseMass":{"diagonal":[1.,1.,1.,1.]},"coordinateUnits":vec!["m";4],
            "forceUnits":vec!["N";4],"forces":if oblique{[5.,-10.,-7.5,-15.]}else{[1.,-2.,-1.5,-3.]},
            "state":{"coordinates":[0.5,0.,4.75,0.],"velocity":[left_speed,0.,-0.125,0.]},
            "collisionGeometry":{"schema":"asterion.mechanical-collision-geometry/1","positionUnit":"m","frame":"world",
                "vertices":vertices,"triangles":triangles,"surfacePhysics":physics},"constraints":constraints});
        (program,inputs)
    }
    fn scene(tilted:bool,oblique:bool)->(Value,Value){scene_with_carrier(tilted,oblique,false,false,false)}

    #[test]
    fn prescribed_rotating_world_faces_reopen_actual_material_slip_and_loads()->Result<()>{
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(1<<29,1<<32);
        let (mut program,inputs)=scene_with_carrier(false,false,true,false,false);
        let direct=super::super::execute(&program,&inputs,&mut budget,&cancel)?;
        assert_eq!(direct["converged"],true);
        assert_eq!(direct["state"]["coordinates"],json!([0.5625,0.,4.71875,0.]));
        let proof=&direct["continuousVerification"]["continuousManifoldForceBalance"];
        assert_eq!(proof["solverMultipliersUsed"],false);
        assert_eq!(proof["loadedFiniteCoulombProved"],true);
        for row in proof["intervals"].as_array().unwrap(){
            let seats=row["actualFiniteLoadSupport"].as_array().unwrap();
            assert_eq!(seats.len(),2);
            for (seat,(force,tangent)) in seats.iter().zip([(2.,-1.),(3.,1.5)]){
                assert_eq!(seat["kind"],super::super::collision::FINITE_ROTATING_FACE_SLIDE_KIND);
                assert_eq!(seat["actualCoRotatingMaterialAxes"],json!([1,2]));
                let contains=|v:&Value,x:f64|v[0].as_f64().zip(v[1].as_f64()).is_some_and(|(a,z)|a<=x&&x<=z);
                assert!(contains(&seat["normalLoadNewtons"],force)&&contains(&seat["tangentLoadNewtons"][0],tangent));
            }
        }
        let geometry=&direct["continuousVerification"]["geometry"];
        let cells=geometry["pairs"].as_array().unwrap().iter().flat_map(|v|v["intervals"].as_array().unwrap());
        let observed=cells.filter_map(|v|v["exactFiniteLoadSupport"]["actualCoRotatingMaterialFrame"].as_object()).collect::<Vec<_>>();
        assert!(!observed.is_empty());
        assert!(observed.iter().any(|v|v["signedWorldUnitNormalBounds"][0][1].as_f64().is_some_and(|x|x>0.1)));
        assert!(observed.iter().all(|v|v["angleRateRadiansPerSecond"][0].as_f64().is_some_and(|x|x>0.)));
        program["operation"]=json!("constrained-step-stage");
        let stage=super::super::execute(&program,&inputs,&mut budget,&cancel)?;
        assert_eq!(stage["state"],"completed");
        assert_eq!(stage["solution"]["continuousVerification"],direct["continuousVerification"]);
        let (bad_program,bad_inputs)=scene_with_carrier(true,false,true,false,false);
        assert!(!matches!(super::super::execute(&bad_program,&bad_inputs,&mut budget,&cancel),Ok(v) if v["converged"]==true));
        Ok(())
    }

    #[test]
    fn actual_distinct_moving_supports_share_one_kinetically_coupled_finite_normal_projection()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<33);
        let (mut program,mut inputs)=scene_with_carrier(false,false,true,false,false);
        // Both actual normal generalized coordinates interact through the
        // physical dense inverse inertia. Unrelated x/slope and material
        // velocities are still the two original moving source surfaces.
        inputs["inverseMass"]=json!({"matrix":[[1.,0.,0.,0.],[0.,2.,0.,1.],[0.,0.,1.,0.],[0.,1.,0.,2.]]});
        program["maximumIterations"]=json!(1);
        let direct=super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(direct["converged"],true);
        assert_eq!(direct["state"]["coordinates"],json!([0.5625,0.,4.71875,0.]));
        assert_eq!(direct["state"]["multipliers"],json!([0.125,0.1875]));
        let projection=&direct["forceVerification"]["finiteContactProjection"];
        assert_eq!(projection["lastProjectionSweepUsedJointNormalSolve"],true);
        assert_eq!(projection["jointCandidateVerifiedByIndependentManifold"],true);
        let witness=&direct["continuousVerification"]["continuousManifoldForceBalance"];
        assert_eq!(witness["solverMultipliersUsed"],false);
        for p in witness["intervals"].as_array().unwrap(){
            let actual=p["actualFiniteLoadSupport"].as_array().unwrap();
            assert_eq!(actual.len(),2);
            assert_ne!(actual[0]["actualTriangles"],actual[1]["actualTriangles"]);
            for (lane,exact_load) in actual.iter().zip([2.,3.]){
                let bounds=&lane["normalLoadNewtons"];
                assert!(bounds[0].as_f64().zip(bounds[1].as_f64()).is_some_and(|(lo,hi)|lo<=exact_load&&exact_load<=hi));
            }
        }
        let mut scalar=program.clone();
        scalar["forceSolve"]["jointFiniteNormalProjection"]=json!(false);
        // The rejected scalar receipt is only a negative probe and is
        // dropped before staging. Retain the successful direct receipt,
        // but revoke this temporary receipt's allocation, not its work.
        assert!(b.with_live_scope(|b|Ok(!matches!(
            super::super::execute(&scalar,&inputs,b,&cancel),Ok(v) if v["converged"]==true)))?);
        program["operation"]=json!("constrained-step-stage");
        let staged=super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(staged["state"],"completed");
        assert_eq!(staged["solution"]["continuousVerification"],direct["continuousVerification"]);
        assert_eq!(staged["solution"]["state"],direct["state"]);
        Ok(())
    }

    #[test]
    fn loaded_rotating_support_stays_seated_through_independent_angular_reversals()->Result<()>{
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(1<<29,1<<32);
        for (clock,axis,independent,local_rotor,kind) in [
            (CarrierClock::AxialReversing,2,false,false,super::super::collision::FINITE_ROTATING_FACE_SLIDE_KIND),
            (CarrierClock::Reversing,1,true,false,super::super::collision::FINITE_INDEPENDENT_ROTATING_FACE_SLIDE_KIND),
            (CarrierClock::Reversing,1,false,true,super::super::collision::FINITE_OFF_PIVOT_ROTOR_FACE_KIND),
        ]{
            // The retained states are compared within this trial and then
            // dropped. Keep cumulative work but discard their live charge.
            budget.with_live_scope(|budget|->Result<()>{
                let (mut program,inputs)=scene_with_carrier_clock(false,false,true,independent,local_rotor,clock);
                let direct=super::super::execute(&program,&inputs,budget,&cancel)?;
                assert_eq!(direct["converged"],true);
                let proof=&direct["continuousVerification"]["continuousManifoldForceBalance"];
                assert_eq!(proof["solverMultipliersUsed"],false);
                assert_eq!(proof["loadedFiniteCoulombProved"],true);
                for row in proof["intervals"].as_array().unwrap(){
                    let slots=row["actualFiniteLoadSupport"].as_array().unwrap();
                    assert_eq!(slots.len(),2);
                    for (seat,(force,tangent)) in slots.iter().zip([(2.,-1.),(3.,1.5)]){
                        assert_eq!(seat["kind"],kind);
                        assert_eq!(seat["actualCoRotatingMaterialAxes"],json!([axis,2]));
                        let contains=|v:&Value,x:f64|v[0].as_f64().zip(v[1].as_f64()).is_some_and(|(lo,hi)|lo<=x&&x<=hi);
                        assert!(contains(&seat["normalLoadNewtons"],force)&&contains(&seat["tangentLoadNewtons"][0],tangent));
                    }
                }
                let rates=|field:&str|->Vec<[f64;2]>{
                    direct["continuousVerification"]["geometry"]["pairs"].as_array().unwrap().iter()
                        .flat_map(|pair|pair["intervals"].as_array().unwrap())
                        .filter_map(|cell|{
                            let rate=&cell["exactFiniteLoadSupport"]["actualCoRotatingMaterialFrame"][field];
                            Some([rate[0].as_f64()?,rate[1].as_f64()?])
                        }).collect()
                };
                let reversal=|field:&str|{
                    let data=rates(field);
                    assert!(data.iter().any(|[lo,_]|*lo<0.));
                    assert!(data.iter().any(|[_,hi]|*hi>0.));
                    assert!(data.iter().any(|[lo,hi]|*lo<=0.&&*hi>=0.));
                };
                reversal("angleRateRadiansPerSecond");
                if independent{reversal("independentBodyAngleRateRadiansPerSecond");}
                if local_rotor{reversal("actualRotorAngularRateRadiansPerSecond");}
                program["operation"]=json!("constrained-step-stage");
                let stage=super::super::execute(&program,&inputs,budget,&cancel)?;
                assert_eq!(stage["state"],"completed");
                assert_eq!(stage["solution"]["continuousVerification"],direct["continuousVerification"]);
                Ok(())
            })?;
        }
        let (program,mut inputs)=scene_with_carrier_clock(false,false,true,false,false,CarrierClock::AxialReversing);
        // The extra geometric domain cannot silently turn a wrong authored
        // material tangent into a valid frame.
        inputs["constraints"][0]["friction"]["basisVectors"][0][0]=json!({"op":"constant","value":1.});
        assert!(!matches!(super::super::execute(&program,&inputs,&mut budget,&cancel),Ok(v) if v["converged"]==true));
        Ok(())
    }

    #[test]
    fn off_pivot_actual_slip_reversal_does_not_certify_the_wrong_constant_traction()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<32);
        let (program,mut inputs)=scene_with_carrier_clock(false,false,true,false,true,CarrierClock::Reversing);
        // At t=1/4 the actual left point speed is
        // .25 − .09375*cos(.0625), below the actual support point's
        // .125 + .125*barycentric[1]. The unchanged constant forward
        // drive cannot be balanced by Coulomb friction after that reversal.
        inputs["state"]["velocity"][0]=json!(0.25);
        let actual=super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(actual["continuousVerification"]["geometry"]["state"],"proved");
        assert_eq!(actual["forceVerification"]["state"],"converged");
        assert_ne!(actual["continuousVerification"]["continuousManifoldForceBalance"]["state"],"proved");
        assert_eq!(actual["converged"],false);
        Ok(())
    }

    #[test]
    fn spatially_tumbling_proper_material_support_replays_the_same_real_load()->Result<()>{
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(1<<30,1<<36);
        let (mut program,inputs)=scene_with_carrier_clock(false,false,true,false,false,CarrierClock::Spatial);
        // Expanding both non-collinear proper rotations in all three
        // normal components gives more than the axial fixture's 8192
        // authored expression nodes. Verify that the smaller signed
        // grant still fails closed, then admit the complete spatial law.
        let rejected=super::super::execute(&program,&inputs,&mut budget,&cancel);
        assert!(matches!(rejected,Err(error) if error.to_string()=="E_BUDGET: admitted compliant source expression"));
        const SPATIAL_NODES:usize=32768;
        program["maximumExpressionNodes"]=json!(SPATIAL_NODES);
        let direct=super::super::execute(&program,&inputs,&mut budget,&cancel)?;
        assert_eq!(direct["converged"],true);
        assert_eq!(direct["state"]["coordinates"],json!([0.5625,0.,4.71875,0.]));
        let witness=&direct["continuousVerification"];
        assert_eq!(witness["frictionFrames"]["state"],"proved");
        for row in witness["frictionFrames"]["sourceContacts"].as_array().unwrap(){
            assert_eq!(row["properWholePathMaterialFrameProof"],"analytic-carrier-and-original-oriented-support-per-collision-cell");
        }
        let loads=&witness["continuousManifoldForceBalance"];
        assert_eq!(loads["loadedFiniteCoulombProved"],true);
        assert_eq!(loads["solverMultipliersUsed"],false);
        for row in loads["intervals"].as_array().unwrap(){
            let slots=row["actualFiniteLoadSupport"].as_array().unwrap();
            assert_eq!(slots.len(),2);
            for (seat,(force,tangent)) in slots.iter().zip([(2.,-1.),(3.,1.5)]){
                assert_eq!(seat["actualCoRotatingMaterialAxes"],json!([null,2]));
                let contains=|v:&Value,x:f64|v[0].as_f64().zip(v[1].as_f64()).is_some_and(|(lo,hi)|lo<=x&&x<=hi);
                assert!(contains(&seat["normalLoadNewtons"],force)&&contains(&seat["tangentLoadNewtons"][0],tangent));
            }
        }
        let metric_frames=witness["geometry"]["pairs"].as_array().unwrap().iter()
            .flat_map(|pair|pair["intervals"].as_array().unwrap())
            .map(|cell|&cell["exactFiniteLoadSupport"]["actualCoRotatingMaterialFrame"])
            .filter(|frame|frame["originalPrescribedProperSpatialCarrier"]==true).collect::<Vec<_>>();
        assert!(!metric_frames.is_empty());
        assert!(metric_frames.iter().all(|v|v["angleRateRadiansPerSecond"].is_null()));
        assert!(metric_frames.iter().any(|v|v["signedWorldUnitNormalBounds"][0][1].as_f64().is_some_and(|x|x>0.1)));
        assert!(metric_frames.iter().any(|v|v["signedWorldUnitNormalBounds"][1][1].as_f64().is_some_and(|x|x>0.05)));
        program["operation"]=json!("constrained-step-stage");
        let stage=super::super::execute(&program,&inputs,&mut budget,&cancel)?;
        assert_eq!(stage["state"],"completed");
        assert_eq!(stage["solution"]["continuousVerification"],*witness);
        let (mut program,reflected)=scene_with_carrier_clock(false,false,true,false,false,CarrierClock::ReflectedSpatial);
        program["maximumExpressionNodes"]=json!(SPATIAL_NODES);
        assert!(!matches!(super::super::execute(&program,&reflected,&mut budget,&cancel),Ok(v) if v["converged"]==true));
        Ok(())
    }

    #[test]
    fn separate_full_spatial_original_orientations_keep_the_true_finite_body_pivot()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<32,1<<37);
        let (mut program,input)=scene_with_carrier_clock(false,false,true,true,false,CarrierClock::Spatial);
        program["maximumExpressionNodes"]=json!(65536);
        let solved=super::super::execute(&program,&input,&mut b,&cancel)?;
        assert_eq!(solved["converged"],true);
        assert_eq!(solved["state"]["coordinates"],json!([0.5625,0.,4.71875,0.]));
        let checked=&solved["continuousVerification"];
        assert_eq!(checked["frictionFrames"]["state"],"proved");
        let observer=&checked["continuousManifoldForceBalance"];
        assert_eq!(observer["loadedFiniteCoulombProved"],true);
        assert_eq!(observer["solverMultipliersUsed"],false);
        for cell in observer["intervals"].as_array().unwrap(){
            let lanes=cell["actualFiniteLoadSupport"].as_array().unwrap();
            assert_eq!(lanes.len(),2);
            for (lane,(force,tangent)) in lanes.iter().zip([(2.,-1.),(3.,1.5)]){
                assert_eq!(lane["kind"],super::super::collision::FINITE_INDEPENDENT_ROTATING_FACE_SLIDE_KIND);
                assert_eq!(lane["actualCoRotatingMaterialAxes"],json!([null,2]));
                assert_eq!(lane["actualIndependentPrescribedProperSpatialBody"],true);
                assert!(lane["actualIndependentWorldBodyRotationAxis"].is_null());
                let contains=|v:&Value,x:f64|v[0].as_f64().zip(v[1].as_f64()).is_some_and(|(lo,hi)|lo<=x&&x<=hi);
                assert!(contains(&lane["normalLoadNewtons"],force)&&contains(&lane["tangentLoadNewtons"][0],tangent));
            }
        }
        let world=checked["geometry"]["pairs"].as_array().unwrap().iter().flat_map(|pair|pair["intervals"].as_array().unwrap())
            .map(|cell|&cell["exactFiniteLoadSupport"]["actualCoRotatingMaterialFrame"])
            .filter(|value|value["originalIndependentPrescribedProperSpatialBody"]==true).collect::<Vec<_>>();
        assert!(!world.is_empty());
        for value in world{
            assert!(value["independentBodyAngleRateRadiansPerSecond"].is_null());
            assert_eq!(value["actualIndependentBodyMaterialAnchorMetres"],json!([1.,-0.25,0.5]));
            assert!(value["actualIndependentBodyCornerNormalGapMetres"].as_array().unwrap()
                .iter().all(|v|v[0].as_f64().is_some_and(|x|x>0.)));
        }
        program["operation"]=json!("constrained-step-stage");
        let stage=super::super::execute(&program,&input,&mut b,&cancel)?;
        assert_eq!(stage["state"],"completed");
        assert_eq!(stage["solution"]["continuousVerification"],*checked);
        let (mut program,crossing)=scene_with_carrier_clock(true,false,true,true,false,CarrierClock::Spatial);
        program["maximumExpressionNodes"]=json!(65536);
        assert!(!matches!(super::super::execute(&program,&crossing,&mut b,&cancel),Ok(v) if v["converged"]==true));
        Ok(())
    }

    #[test]
    fn actual_solved_body_orientation_changes_nonfocal_clearance_not_virtual_work_at_pivot()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<32,1<<37);
        let (mut program,mut input)=scene_with_carrier_clock(false,false,true,true,false,CarrierClock::SolvedSpatialBody);
        program["frictionSolve"]["allowSolvedIndependentSpatialBodyFaceTransport"]=json!(true);
        program["continuous"]["forceBalance"]["maximumCoordinates"]=json!(5);
        program["maximumExpressionNodes"]=json!(65536);
        input["coordinateUnits"]=json!(["m","m","m","m","m"]);
        input["forceUnits"]=json!(["N","N","N","N","N"]);
        input["inverseMass"]["diagonal"]=json!([1.,1.,1.,1.,1.]);
        input["forces"]=json!([1.,-2.,-1.5,-3.,0.]);
        input["state"]["coordinates"]=json!([0.5,0.,4.75,0.,0.0625]);
        input["state"]["velocity"]=json!([0.25,0.,-0.125,0.,0.125]);
        let solved=super::super::execute(&program,&input,&mut b,&cancel)?;
        assert_eq!(solved["converged"],true);
        // The signed yaw coordinate is free about this true focal
        // contact: neither normal nor tangential force is misapplied
        // to an artificial lever arm about its own material pivot.
        assert_eq!(solved["state"]["coordinates"],json!([0.5625,0.,4.71875,0.,0.09375]));
        let checked=&solved["continuousVerification"];
        assert_eq!(checked["continuousManifoldForceBalance"]["loadedFiniteCoulombProved"],true);
        let witnessed=checked["geometry"]["pairs"].as_array().unwrap().iter().flat_map(|pair|pair["intervals"].as_array().unwrap())
            .map(|cell|&cell["exactFiniteLoadSupport"])
            .filter(|value|value["actualCoRotatingMaterialFrame"]["originalIndependentSolvedProperSpatialBody"]==true)
            .collect::<Vec<_>>();
        assert!(!witnessed.is_empty());
        for actual in witnessed{
            assert_eq!(actual["focalNormalGradientBounds"][4],json!([0.,0.]));
            let geometry=&actual["actualCoRotatingMaterialFrame"];
            assert_eq!(geometry["originalIndependentPrescribedProperSpatialBody"],false);
            assert!(geometry["actualIndependentBodyCornerNormalGapMetres"].as_array().unwrap().iter()
                .all(|v|v[0].as_f64().is_some_and(|x|x>0.)));
        }
        let mut crossing=input.clone();
        // Keep both pivot paths, initial rates and all signed original
        // geometry identical. Only the solved yaw changes. The small
        // first opposing original corner now penetrates both tilted
        // support planes later in the retained phase.
        crossing["state"]["coordinates"][4]=json!(3.125);
        assert!(!matches!(super::super::execute(&program,&crossing,&mut b,&cancel),Ok(v) if v["converged"]==true));
        program["operation"]=json!("constrained-step-stage");
        let stage=super::super::execute(&program,&input,&mut b,&cancel)?;
        assert_eq!(stage["state"],"completed");
        assert_eq!(stage["solution"]["continuousVerification"],*checked);
        Ok(())
    }

    #[test]
    fn independent_world_body_rotation_reopens_a_sliding_pivot_and_rejects_an_actual_swept_corner()->Result<()>{
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(1<<29,1<<32);
        let (mut program,inputs)=scene_with_carrier(false,false,true,true,false);
        let direct=super::super::execute(&program,&inputs,&mut budget,&cancel)?;
        assert_eq!(direct["converged"],true);
        assert_eq!(direct["state"]["coordinates"],json!([0.5625,0.,4.71875,0.]));
        let proof=&direct["continuousVerification"]["continuousManifoldForceBalance"];
        assert_eq!(proof["solverMultipliersUsed"],false);
        assert_eq!(proof["loadedFiniteCoulombProved"],true);
        for row in proof["intervals"].as_array().unwrap(){
            let seats=row["actualFiniteLoadSupport"].as_array().unwrap();
            assert_eq!(seats.len(),2);
            for (seat,(load,slide)) in seats.iter().zip([(2.,-1.),(3.,1.5)]){
                assert_eq!(seat["kind"],super::super::collision::FINITE_INDEPENDENT_ROTATING_FACE_SLIDE_KIND);
                assert_eq!(seat["actualIndependentWorldBodyRotationAxis"],json!(0));
                assert_eq!(seat["frictionRegime"],"slide-on-current-original-independent-rotating-body-pivot");
                let contains=|v:&Value,x:f64|v[0].as_f64().zip(v[1].as_f64()).is_some_and(|(a,z)|a<=x&&x<=z);
                assert!(contains(&seat["normalLoadNewtons"],load)&&contains(&seat["tangentLoadNewtons"][0],slide));
            }
        }
        let geometry=&direct["continuousVerification"]["geometry"];
        let body_proofs=geometry["pairs"].as_array().unwrap().iter().flat_map(|v|v["intervals"].as_array().unwrap())
            .filter_map(|v|v["exactFiniteLoadSupport"]["actualCoRotatingMaterialFrame"]["actualIndependentBodyCornerNormalGapMetres"].as_array())
            .collect::<Vec<_>>();
        assert!(!body_proofs.is_empty());
        assert!(body_proofs.iter().all(|rows|rows.iter().all(|bound|bound[0].as_f64().is_some_and(|x|x>0.))));
        let material=geometry["pairs"].as_array().unwrap().iter().flat_map(|v|v["intervals"].as_array().unwrap())
            .find_map(|cell|cell["exactFiniteLoadSupport"]["actualCoRotatingMaterialFrame"].as_object()).unwrap();
        assert_eq!(material["actualIndependentBodyMaterialAnchorMetres"],json!([1.,-0.25,0.5]));
        // Nomination must reopen the independently rotating pivot and world
        // opening margins, not compare fake copies in the support chart.
        let n=inputs["state"]["coordinates"].as_array().ok_or("actual original phase")?.len();
        let q0=super::super::vector(&inputs["state"]["coordinates"],n,&mut budget)?;
        let v0=super::super::vector(&inputs["state"]["velocity"],n,&mut budget)?;
        let q1=super::super::vector(&direct["state"]["coordinates"],n,&mut budget)?;
        let v1=super::super::vector(&direct["state"]["velocity"],n,&mut budget)?;
        let path=super::super::continuous::Path{previous:&q0,previous_velocity:&v0,
            current:&q1,current_velocity:&v1,dt:real(&inputs["dt"])?,
            cubic:inputs["trajectory"]["interpolation"]=="cubic-hermite"};
        for constraint in inputs["constraints"].as_array().ok_or("actual independent world pivot roster")?{
            let friction=&constraint["friction"];
            let local=chart(friction)?.ok_or("actual independent world chart")?;
            let originals=super::super::affine_impact::original_signed_finite_corners(
                &inputs["collisionGeometry"],&friction["geometryBinding"],&mut budget,&cancel)?;
            let corners=std::array::from_fn(|i|std::array::from_fn(|axis|&originals[i/3][i%3][axis]));
            let Some((corner,receipt))=super::super::collision::nominate_swept_source_focal(
                corners,local,&path,real(&inputs["time"])?,[512,12],&program,&mut budget,&cancel)?else{
                return Err("independent actual world pivot did not supply its original material nomination".into());
            };
            assert_eq!(corner,0);
            assert_eq!(receipt["originalIndependentWorldPivotCorner"],0);
            assert_eq!(receipt["independentWorldNonfocalMarginsUsed"],true);
            assert_eq!(receipt["completeContinuousCoverage"],true);
        }
        program["operation"]=json!("constrained-step-stage");
        let stage=super::super::execute(&program,&inputs,&mut budget,&cancel)?;
        assert_eq!(stage["state"],"completed");
        assert_eq!(stage["solution"]["continuousVerification"],direct["continuousVerification"]);
        let (bad_program,bad_inputs)=scene_with_carrier(true,false,true,true,false);
        assert!(!matches!(super::super::execute(&bad_program,&bad_inputs,&mut budget,&cancel),Ok(v) if v["converged"]==true));
        Ok(())
    }

    #[test]
    fn off_pivot_original_angular_motion_is_kept_in_the_actual_coulomb_slip()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<32);
        let (mut program,inputs)=scene_with_carrier(false,false,true,false,true);
        let direct=super::super::execute(&program,&inputs,&mut b,&c)?;
        assert_eq!(direct["converged"],true);
        let proof=&direct["continuousVerification"]["continuousManifoldForceBalance"];
        assert_eq!(proof["solverMultipliersUsed"],false);
        assert_eq!(proof["loadedFiniteCoulombProved"],true);
        for interval in proof["intervals"].as_array().unwrap(){
            let found=interval["actualFiniteLoadSupport"].as_array().unwrap();
            assert_eq!(found.len(),2);
            for (row,normal) in found.iter().zip([2.,3.]){
                assert_eq!(row["kind"],super::super::collision::FINITE_OFF_PIVOT_ROTOR_FACE_KIND);
                assert_eq!(row["actualBodyLocalRotorAxis"],json!(1));
                assert_eq!(row["frictionRegime"],"slide-on-current-original-off-pivot-rotor-material-point");
                assert!(row["normalLoadNewtons"][0].as_f64().zip(row["normalLoadNewtons"][1].as_f64()).is_some_and(|(a,z)|a<=normal&&z>=normal));
            }
        }
        let geometry=&direct["continuousVerification"]["geometry"];
        let witness=geometry["pairs"].as_array().unwrap().iter().flat_map(|pair|pair["intervals"].as_array().unwrap())
            .map(|interval|&interval["exactFiniteLoadSupport"]["actualCoRotatingMaterialFrame"])
            .filter(|frame|frame["bodyLocalRotorAxis"]==1).collect::<Vec<_>>();
        assert!(!witness.is_empty());
        for frame in witness{
            assert_eq!(frame["actualRotorAnchorFromAxisOriginMetres"],json!([0.,0.,0.25]));
            assert!(frame["actualRotorTangentMaterialVelocityMetresPerSecond"][0][0].as_f64().is_some_and(|v|v>0.09));
        }
        // Reach the same original off-axis corner via the actual
        // whole-clock automatic nomination on the solved reference path.
        let n=inputs["state"]["coordinates"].as_array().ok_or("actual original phase")?.len();
        let q0=super::super::vector(&inputs["state"]["coordinates"],n,&mut b)?;
        let v0=super::super::vector(&inputs["state"]["velocity"],n,&mut b)?;
        let q1=super::super::vector(&direct["state"]["coordinates"],n,&mut b)?;
        let v1=super::super::vector(&direct["state"]["velocity"],n,&mut b)?;
        let path=super::super::continuous::Path{previous:&q0,previous_velocity:&v0,
            current:&q1,current_velocity:&v1,dt:real(&inputs["dt"])?,
            cubic:inputs["trajectory"]["interpolation"]=="cubic-hermite"};
        for constraint in inputs["constraints"].as_array().ok_or("actual original rotor seat roster")?{
            let friction=&constraint["friction"];
            let local=chart(friction)?.ok_or("actual original local rotor chart")?;
            let originals=super::super::affine_impact::original_signed_finite_corners(
                &inputs["collisionGeometry"],&friction["geometryBinding"],&mut b,&c)?;
            let corners=std::array::from_fn(|i|std::array::from_fn(|axis|&originals[i/3][i%3][axis]));
            let Some((corner,receipt))=super::super::collision::nominate_swept_source_focal(
                corners,local,&path,real(&inputs["time"])?,[512,12],&program,&mut b,&c)?else{
                return Err("actual finite local rotor did not supply its original material nomination".into());
            };
            assert_eq!(corner,0);
            assert_eq!(receipt["originalOffAxisRotorCorner"],json!({"localAxis":1,"corner":0}));
            assert_eq!(receipt["completeContinuousCoverage"],true);
        }
        program["operation"]=json!("constrained-step-stage");
        let staged=super::super::execute(&program,&inputs,&mut b,&c)?;
        assert_eq!(staged["state"],"completed");
        assert_eq!(staged["solution"]["continuousVerification"],direct["continuousVerification"]);
        let (unsolved,without_normal_placement)=scene_with_carrier(true,false,true,false,true);
        assert!(!matches!(super::super::execute(&unsolved,&without_normal_placement,&mut b,&c),Ok(v) if v["converged"]==true));
        Ok(())
    }

    #[test]
    fn actual_solved_rotor_reopens_generalized_angular_work_from_selected_material_radius()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<35);
        let (mut program,mut input)=scene_with_carrier_clock(false,false,true,false,true,CarrierClock::SolvedRotor);
        program["frictionSolve"]["allowSolvedOffPivotRotorFaceTransport"]=json!(true);
        program["continuous"]["forceBalance"]["maximumCoordinates"]=json!(5);
        program["continuous"]["maximumIntervals"]=json!(1024);
        input["coordinateUnits"]=json!(["m","m","m","m","m"]);
        input["forceUnits"]=json!(["N","N","N","N","N"]);
        input["inverseMass"]["diagonal"]=json!([1.,1.,1.,1.,1.]);
        input["forces"]=json!([1.,-2.,-1.5,-3.,0.]);
        // Independently known steady path. A separate calibrated actuator
        // counteracts the net friction torque in the fifth virtual-work
        // channel: ((-1)+1.5)*.25*cos(q), not a prescribed actual angle.
        input["forceExpressions"]=json!([0.,0.,0.,0.,{"op":"mul","args":[-0.125,{"op":"cos","args":[{"op":"coordinate","index":4}]}]}]);
        let q0=[0.5,0.,4.75,0.,0.0625];let q1=[0.5625,0.,4.71875,0.,0.09375];
        let velocity=[0.25,0.,-0.125,0.,0.125];
        input["state"]["coordinates"]=json!(q0);input["state"]["velocity"]=json!(velocity);
        let start=expression::State{coordinates:&q0,velocity:&velocity,time:Some(0.)};
        let end=expression::State{coordinates:&q1,velocity:&velocity,time:Some(0.25)};
        let body=Feature::read(&input["constraints"][0]["friction"])?.unwrap();
        let (_,gradient)=body.incremental(0,end,start,true,&program,&mut b,&cancel)?;
        let angular=gradient.iter().find_map(|&(i,value)|(i==4).then_some(value)).unwrap();
        assert!((angular-0.25*libm::cos(0.09375)).abs()<1e-12);
        let proof=super::super::continuous::verify(&program,&input,&q0,&velocity,&q1,&velocity,&mut b,&cancel)?;
        assert_eq!(proof["state"],"proved");
        let observer=&proof["continuousManifoldForceBalance"];
        assert_eq!(observer["loadedFiniteCoulombProved"],true);
        assert_eq!(observer["solverMultipliersUsed"],false);
        for cell in observer["intervals"].as_array().unwrap(){
            let lanes=cell["actualFiniteLoadSupport"].as_array().unwrap();
            assert_eq!(lanes.len(),2);
            assert!(lanes.iter().all(|lane|lane["actualConfigurationDrivenLocalRotor"]==true));
        }
        let body_frames=proof["geometry"]["pairs"].as_array().unwrap().iter().flat_map(|p|p["intervals"].as_array().unwrap())
            .map(|cell|&cell["exactFiniteLoadSupport"]["actualCoRotatingMaterialFrame"])
            .filter(|value|value["actualConfigurationDrivenLocalRotor"]==true).collect::<Vec<_>>();
        assert!(!body_frames.is_empty());
        assert!(body_frames.iter().all(|frame|{
            let rate=&frame["actualRotorAngularRateRadiansPerSecond"];
            rate[0].as_f64().zip(rate[1].as_f64()).is_some_and(|(lo,hi)|lo<=0.125&&0.125<=hi)
        }));
        input["forceExpressions"][4]=json!(0.);
        let missing=super::super::continuous::verify(&program,&input,&q0,&velocity,&q1,&velocity,&mut b,&cancel)?;
        assert_ne!(missing["state"],"proved");
        program["frictionSolve"]["allowSolvedOffPivotRotorFaceTransport"]=json!(false);
        assert!(super::super::continuous::verify(&program,&input,&q0,&velocity,&q1,&velocity,&mut b,&cancel).is_err());
        Ok(())
    }

    fn simultaneous_finite_edge_inputs(alias:bool,penetration:bool,coefficient:f64,opposed:bool,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
        let (mut program,mut input)=scene(false,false);
        input["collisionGeometry"]["vertices"].as_array_mut().unwrap().truncate(6);
        input["collisionGeometry"]["triangles"].as_array_mut().unwrap().truncate(2);
        let physics=input["collisionGeometry"]["surfacePhysics"].as_object_mut().unwrap();
        physics.remove("right");physics.remove("surface-B");
        input["collisionGeometry"]["vertices"][1]["position"][2]=json!({"op":"coordinate","index":if alias{1}else{2}});
        if penetration{input["collisionGeometry"]["vertices"][2]["position"][2]=json!({"op":"add","args":[
            {"op":"coordinate","index":1},{"op":"constant","value":-0.25}]});}
        input["forces"]=if alias{json!([0.,-2.,0.])}else{json!([0.,-2.,-3.])};
        input["coordinateUnits"]=json!(["m","m","m"]);input["forceUnits"]=json!(["N","N","N"]);
        input["state"]["coordinates"]=json!([0.5,0.,0.]);input["state"]["velocity"]=json!([0.25,0.,0.]);
        input["inverseMass"]["diagonal"]=json!([1.,1.,1.]);
        if coefficient>0.{
            input["forces"]=json!([coefficient*5.,-2.,-3.]);
            if opposed{
                input["collisionGeometry"]["vertices"][1]["position"][0]=json!({"op":"coordinate","index":3});
                input["coordinateUnits"]=json!(["m","m","m","m"]);input["forceUnits"]=json!(["N","N","N","N"]);
                input["inverseMass"]["diagonal"]=json!([1.,1.,1.,1.]);
                input["forces"]=json!([coefficient*2.,-2.,-3.,-coefficient*3.]);
                input["state"]["coordinates"]=json!([0.5,0.,0.,0.875]);
                input["state"]["velocity"]=json!([0.25,0.,0.,-0.25]);
            }
        }
        let mut template=input["constraints"][0].clone();
        template["friction"]["coefficient"]=json!(coefficient);
        let geometry=&input["collisionGeometry"];
        let source=super::super::affine_impact::original_signed_finite_corners(geometry,&template["friction"]["geometryBinding"],b,c)?;
        let mut rows=Vec::new();
        for (corner,(id,weights)) in [
            ("original-edge-A",[0.5,0.25,0.25]),
            ("original-edge-B",[0.375,0.375,0.25]),
        ].into_iter().enumerate(){
            let mut row=super::super::affine_impact::rebind_signed_finite_corner(&template,geometry,source,corner,weights,b,c)?;
            row["id"]=json!(id);rows.push(row);
        }
        input["constraints"]=json!(rows);
        let windows=program["collision"]["contactLawWindows"].as_array_mut().unwrap();
        windows[0]["constraint"]=json!("original-edge-A");windows[1]["constraint"]=json!("original-edge-B");
        program["collision"]["allowSignedSimultaneousFiniteEdgeSeats"]=json!(true);
        program["collision"]["allowSignedSimultaneousFiniteEdgeTraction"]=json!(coefficient>0.);
        Ok((program,input))
    }
    #[test]
    fn actual_moving_edge_maintains_two_independently_actuated_finite_loads()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<32);
        let (mut program,input)=simultaneous_finite_edge_inputs(false,false,0.,false,&mut b,&cancel)?;
        let direct=super::super::execute(&program,&input,&mut b,&cancel)?;
        assert_eq!(direct["converged"],true);
        assert_eq!(direct["state"]["coordinates"],json!([0.5625,0.,0.]));
        let checked=&direct["continuousVerification"];
        let geom=&checked["geometry"]["pairs"][0];
        assert_eq!(geom["state"],"proved");
        for cell in geom["intervals"].as_array().unwrap(){
            let edge=&cell["exactCoupledFiniteEdgeSupport"];
            assert_eq!(edge["originalCornerOrder"],json!([0,1]));
            assert_eq!(edge["unsupportedCorner"],json!(2));
            assert_eq!(edge["independentNormalWorkMinor"]["coordinates"],json!([1,2]));
            assert!(edge["contactEdgeLengthMetres"][0].as_f64().is_some_and(|x|x>0.));
            assert!(edge["remainingCornerPositiveNormalClearanceMetres"][0].as_f64().is_some_and(|x|x>0.));
            assert_eq!(edge["pressureDistributionIdentified"],false);
        }
        let observer=&checked["continuousManifoldForceBalance"];
        assert_eq!(observer["state"],"proved");
        assert_eq!(observer["solverMultipliersUsed"],false);
        for cell in observer["intervals"].as_array().unwrap(){
            let seats=cell["actualFiniteLoadSupport"].as_array().unwrap();
            assert_eq!(seats.len(),2);
            for (lane,(id,force)) in seats.iter().zip([("original-edge-A",2.),("original-edge-B",3.)]){
                assert_eq!(lane["constraint"],id);
                assert_eq!(lane["kind"],super::super::collision::FINITE_COUPLED_EDGE_NORMAL_KIND);
                let found=&lane["normalLoadNewtons"];
                assert!(found[0].as_f64().zip(found[1].as_f64()).is_some_and(|(lo,hi)|lo<=force&&force<=hi));
                assert!(lane["combinedNormalReactionGroup"].is_null());
                assert!(lane["certifiedGeometricOverlapAreaSquareMetres"].is_null());
            }
        }
        program["operation"]=json!("constrained-step-stage");
        let stage=super::super::execute(&program,&input,&mut b,&cancel)?;
        assert_eq!(stage["state"],"completed");
        assert_eq!(stage["solution"]["continuousVerification"],*checked);
        for (alias,penetration) in [(true,false),(false,true)]{
            let (program,input)=simultaneous_finite_edge_inputs(alias,penetration,0.,false,&mut b,&cancel)?;
            assert!(!matches!(super::super::execute(&program,&input,&mut b,&cancel),Ok(v) if v["converged"]==true));
        }
        Ok(())
    }

    #[test]
    fn actual_edge_traction_requires_one_consistent_relative_material_slip_field()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<32);
        let (mut program,input)=simultaneous_finite_edge_inputs(false,false,0.5,false,&mut b,&cancel)?;
        let direct=super::super::execute(&program,&input,&mut b,&cancel)?;
        assert_eq!(direct["converged"],true);
        let checked=&direct["continuousVerification"];
        let observer=&checked["continuousManifoldForceBalance"];
        assert_eq!(observer["state"],"proved");
        assert_eq!(observer["solverMultipliersUsed"],false);
        assert_eq!(observer["loadedFiniteCoulombProved"],true);
        for cell in observer["intervals"].as_array().unwrap(){
            let seats=cell["actualFiniteLoadSupport"].as_array().unwrap();
            assert_eq!(seats.len(),2);
            for (lane,(force,friction)) in seats.iter().zip([(2.,-1.),(3.,-1.5)]){
                assert_eq!(lane["kind"],super::super::collision::FINITE_COUPLED_EDGE_COULOMB_KIND);
                let contains=|v:&Value,x:f64|v[0].as_f64().zip(v[1].as_f64()).is_some_and(|(lo,hi)|lo<=x&&x<=hi);
                assert!(contains(&lane["normalLoadNewtons"],force));
                assert!(contains(&lane["tangentLoadNewtons"][0],friction));
                assert!(lane["certifiedGeometricOverlapAreaSquareMetres"].is_null());
            }
        }
        program["operation"]=json!("constrained-step-stage");
        let stage=super::super::execute(&program,&input,&mut b,&cancel)?;
        assert_eq!(stage["state"],"completed");
        assert_eq!(stage["solution"]["continuousVerification"],*checked);
        let (program,opposed)=simultaneous_finite_edge_inputs(false,false,0.5,true,&mut b,&cancel)?;
        assert!(!matches!(super::super::execute(&program,&opposed,&mut b,&cancel),Ok(v) if v["converged"]==true));
        let (program,mut different)=simultaneous_finite_edge_inputs(false,false,0.5,false,&mut b,&cancel)?;
        different["constraints"][1]["friction"]["coefficient"]=json!(0.25);
        assert!(!matches!(super::super::execute(&program,&different,&mut b,&cancel),Ok(v) if v["converged"]==true));
        Ok(())
    }

    fn simultaneous_finite_face_inputs(coefficient:f64,reversed:bool,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
        let (mut program,mut input)=simultaneous_finite_edge_inputs(false,false,coefficient,false,b,c)?;
        let q=|i:usize|json!({"op":"coordinate","index":i});
        let constant=|x:f64|json!({"op":"constant","value":x});
        let x_add=json!({"op":"add","args":[q(0),constant(0.25)]});
        let (a,z)=if reversed{([x_add,constant(0.5)],[q(0),constant(0.75)])}
            else{([q(0),constant(0.75)],[x_add,constant(0.5)])};
        input["collisionGeometry"]["vertices"][1]["position"]=json!([a[0],a[1],q(2)]);
        input["collisionGeometry"]["vertices"][2]["position"]=json!([z[0],z[1],q(3)]);
        input["forces"]=json!([coefficient*10.,-2.,-3.,-5.]);
        input["coordinateUnits"]=json!(["m","m","m","m"]);input["forceUnits"]=json!(["N","N","N","N"]);
        input["state"]["coordinates"]=json!([0.5,0.,0.,0.]);input["state"]["velocity"]=json!([0.25,0.,0.,0.]);
        input["inverseMass"]["diagonal"]=json!([1.,1.,1.,1.]);
        let template=&input["constraints"][0];let geometry=&input["collisionGeometry"];
        let corners=super::super::affine_impact::original_signed_finite_corners(geometry,&template["friction"]["geometryBinding"],b,c)?;
        let ids=["face-A","face-B","face-C"];
        let weights=[[0.5,0.25,0.25],[0.375,0.25,0.375],[0.375,0.375,0.25]];
        let mut rows=Vec::new();
        for corner in 0..3{
            let mut row=super::super::affine_impact::rebind_signed_finite_corner(template,geometry,corners,corner,weights[corner],b,c)?;
            row["id"]=json!(ids[corner]);rows.push(row);
        }
        input["constraints"]=json!(rows);
        let mut base=program["collision"]["contactLawWindows"][0].clone();
        base["constraint"]=json!("face-A");
        program["collision"]["contactLawWindows"]=json!(ids.map(|name|{
            let mut row=base.clone();row["constraint"]=json!(name);row
        }));
        program["collision"]["allowSignedSimultaneousFiniteFaceSeats"]=json!(true);
        program["collision"]["allowSignedSimultaneousFiniteFaceTraction"]=json!(coefficient>0.);
        program["continuous"]["forceBalance"]["maximumConstraints"]=json!(3);
        Ok((program,input))
    }
    #[test]
    fn actual_finite_face_patch_reopens_three_separate_corner_loads_and_area()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<33);
        for coefficient in [0.,0.5]{
            let (mut program,input)=simultaneous_finite_face_inputs(coefficient,false,&mut b,&cancel)?;
            let direct=super::super::execute(&program,&input,&mut b,&cancel)?;
            assert_eq!(direct["converged"],true);
            let checked=&direct["continuousVerification"];
            for cell in checked["geometry"]["pairs"][0]["intervals"].as_array().unwrap(){
                let area=&cell["exactCoupledFiniteFaceSupport"];
                assert_eq!(area["originalCornerOrder"],json!([0,1,2]));
                assert_eq!(area["independentNormalWorkMinor"]["coordinates"],json!([1,2,3]));
                let m=&area["certifiedGeometricContactAreaSquareMetres"];
                assert!(m[0].as_f64().zip(m[1].as_f64()).is_some_and(|(lo,hi)|0.<lo&&lo<=0.03125&&0.03125<=hi));
                assert_eq!(area["pressureDistributionIdentified"],false);
            }
            let observer=&checked["continuousManifoldForceBalance"];
            assert_eq!(observer["state"],"proved");
            assert_eq!(observer["solverMultipliersUsed"],false);
            for cell in observer["intervals"].as_array().unwrap(){
                let seats=cell["actualFiniteLoadSupport"].as_array().unwrap();
                assert_eq!(seats.len(),3);
                for (lane,force) in seats.iter().zip([2.,3.,5.]){
                    let kind=if coefficient==0.{super::super::collision::FINITE_COUPLED_FACE_NORMAL_KIND}
                        else{super::super::collision::FINITE_COUPLED_FACE_COULOMB_KIND};
                    let contains=|v:&Value,x:f64|v[0].as_f64().zip(v[1].as_f64()).is_some_and(|(lo,hi)|lo<=x&&x<=hi);
                    assert_eq!(lane["kind"],kind);
                    assert!(contains(&lane["normalLoadNewtons"],force));
                    assert_eq!(lane["pressureDistributionIdentified"],false);
                    if coefficient>0.{assert!(contains(&lane["tangentLoadNewtons"][0],-coefficient*force));}
                }
            }
            program["operation"]=json!("constrained-step-stage");
            let stage=super::super::execute(&program,&input,&mut b,&cancel)?;
            assert_eq!(stage["state"],"completed");
            assert_eq!(stage["solution"]["continuousVerification"],*checked);
        }
        let (program,input)=simultaneous_finite_face_inputs(0.,true,&mut b,&cancel)?;
        assert!(!matches!(super::super::execute(&program,&input,&mut b,&cancel),Ok(v) if v["converged"]==true));
        Ok(())
    }

    fn sequential_contact_setup(impact:bool,b:&mut Budget,c:&AtomicBool)->Result<(Value,Value)>{
        let (mut program,mut input)=scene(false,false);
        let k=|n,d|json!({"numerator":n,"denominator":d});
        input["collisionGeometry"]["vertices"].as_array_mut().unwrap().truncate(6);
        input["collisionGeometry"]["triangles"].as_array_mut().unwrap().truncate(2);
        let surface=input["collisionGeometry"]["surfacePhysics"].as_object_mut().unwrap();
        surface.remove("right");surface.remove("surface-B");
        let intercept=if impact{0.875}else{0.5};
        let slope=if impact{1.5}else{1.};
        input["collisionGeometry"]["vertices"][1]["position"][2]=json!({"op":"sub","args":[
            {"op":"add","args":[{"op":"coordinate","index":1},{"op":"constant","value":intercept}]},
            {"op":"mul","args":[{"op":"constant","value":slope},{"op":"time"}]}]});
        let original=&input["constraints"][0];
        let geometry=&input["collisionGeometry"];
        let points=super::super::affine_impact::original_signed_finite_corners(geometry,
            &original["friction"]["geometryBinding"],b,c)?;
        let mut early=super::super::affine_impact::rebind_signed_finite_corner(original,geometry,points,0,[0.5,0.25,0.25],b,c)?;
        early["id"]=json!("early");
        if impact{early["friction"]["coefficient"]=json!(0.125);}
        let mut late=super::super::affine_impact::rebind_signed_finite_corner(&early,geometry,points,0,[0.25,0.5,0.25],b,c)?;
        late["id"]=json!("late");input["constraints"]=json!([early,late]);
        input["state"]=json!({"coordinates":[if impact{0.1796875}else{0.5},0.],"velocity":[0.25,0.]});
        input["inverseMass"]=json!({"diagonal":[1.,1.]});
        input["coordinateUnits"]=json!(["m","m"]);input["forceUnits"]=json!(["N","N"]);
        input["trajectory"]["interpolation"]=json!("cubic-hermite");
        input["forces"]=json!([if impact{0.25}else{1.},-2.]);
        program["collision"]["contactLawWindows"]=json!([
            {"constraint":"early","startClock":k(0,1),"endClock":k(1,4)},
            {"constraint":"late","startClock":k(3,4),"endClock":k(1,1)}]);
        program["continuous"]["forceBalance"]["allowSignedFixedNormalContactTransitions"]=json!(true);
        program["continuous"]["forceBalance"]["automaticFiniteFocalSelection"]=json!({
            "constraints":["early","late"],"maximumIntervalsPerPair":128,"maximumDepth":12});
        Ok((program,input))
    }

    #[test]
    fn force_driven_original_impact_is_consumed_once_at_the_later_selected_seat()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<32);
        let k=|n,d|json!({"numerator":n,"denominator":d});
        let (mut program,mut input)=sequential_contact_setup(true,&mut b,&c)?;
        program["operation"]=json!("constrained-step-stage");
        program["continuous"]["maximumImpactWorkResidualJoules"]=json!(1e-7);
        program["continuous"]["forceBalance"]["automaticFiniteContactSubdivision"]=json!({
            "maximumSegments":3,"phaseForces":[
                {"startClock":k(0,1),"endClock":k(1,4),"forces":[0.25,-2.]},
                {"startClock":k(1,4),"endClock":k(3,4),"forces":[0.,2.]},
                {"startClock":k(3,4),"endClock":k(1,1),"forces":[0.25,-2.]}],
            "phaseImpacts":[{"startClock":k(3,4),"law":{"schema":"asterion.native-initial-coulomb-contact-impact/1",
                "constraint":"late","restitution":0.,"maximumMomentumResidualNewtonSeconds":1e-7,
                "maximumNormalSpeedResidualMetresPerSecond":1e-7}}]});
        // The same signed program is also used by the ordinary E04
        // sequence of separate outer Motion steps. A key at the end of
        // an approach belongs to the next step; unrelated source rows
        // must not block the current step or reapply that impulse.
        let mut explicit=input.clone();
        for (index,(time,dt,start,end)) in [
            (0.,0.25,k(0,1),k(1,4)),(0.25,0.5,k(1,4),k(3,4)),(0.75,0.25,k(3,4),k(1,1)),
            (1.,0.25,k(1,1),k(5,4))].into_iter().enumerate(){
            explicit["time"]=json!(time);explicit["dt"]=json!(dt);
            explicit["clock"]=json!({"start":start,"end":end,"units":"s"});
            explicit["forces"]=json!([0.,2.]);
            let result=super::super::execute(&program,&explicit,&mut b,&c)?;
            assert_eq!(result["state"],"completed");
            let solution=&result["solution"];
            assert_eq!(solution["converged"],true);
            assert_eq!(solution["integration"]["initialContactImpact"].is_object(),index==2);
            if index==3{assert!(solution["segmentFrames"].is_null());}
            explicit["state"]=solution["state"].clone();
        }
        input["dt"]=json!(1.);input["clock"]=json!({"start":k(0,1),"end":k(1,1),"units":"s"});
        let first=super::super::execute(&program,&input,&mut b,&c)?;
        assert_eq!(first["state"],"yielded");
        input["frontier"]=first["frontier"].clone();
        let gap=super::super::execute(&program,&input,&mut b,&c)?;
        assert_eq!(gap["state"],"yielded");
        let flight=&gap["frontier"]["frames"][1];
        assert_eq!(flight["state"]["coordinates"],json!([0.3671875,0.25]));
        assert_eq!(flight["state"]["velocity"],json!([0.25,1.]));
        assert!(flight["integration"]["initialContactImpact"].is_null());
        input["frontier"]=gap["frontier"].clone();
        let outcome=super::super::execute(&program,&input,&mut b,&c)?;
        assert_eq!(outcome["state"],"completed");
        let solution=&outcome["solution"];let later=&solution["segmentFrames"][2];
        let impulse=&later["integration"]["initialContactImpact"];
        assert_eq!(impulse["exactOriginalFiniteSheetContact"],true);
        assert_eq!(impulse["signedConstraint"],"late");
        assert_eq!(impulse["originalVelocity"],flight["state"]["velocity"]);
        assert_eq!(impulse["actualPostImpactVelocity"],json!([0.1875,1.5]));
        assert_eq!(impulse["impulseNewtonSeconds"],json!(0.5));
        assert_eq!(impulse["workBalance"]["state"],"proved-to-signed-joule-tolerance");
        assert_eq!(later["continuousVerification"]["continuousManifoldForceBalance"]["loadedFiniteCoulombProved"],true);
        let selected=&later["integration"]["originalSweptFocalSelection"]["selectedFiniteRelations"][0];
        assert_eq!(selected["chosenOriginalCorner"],json!(1));
        assert_eq!(selected["actualInstantaneousImpactFaceWeights"],json!([0.5,0.25,0.25]));
        let handoff=&solution["integration"]["finiteContactSubdivision"]["independentlyReboundOriginalFiniteFeatureHandoffs"][1];
        assert_eq!(handoff["actualNamedMomentumImpulseAtHandoff"],true);
        assert_eq!(solution["integration"]["finiteContactSubdivision"]["independentlyVerifiedScheduledImpulseChildIndices"],json!([2]));

        // One different clock cannot repurpose the actual closing witness.
        let mut wrong=program;
        wrong["continuous"]["forceBalance"]["automaticFiniteContactSubdivision"]["phaseImpacts"][0]["startClock"]=k(1,4);
        input["frontier"]=Value::Null;
        assert!(super::super::execute(&wrong,&input,&mut b,&c).is_err());
        Ok(())
    }

    #[test]
    fn original_affine_focal_gap_does_not_certify_bowed_interpolation_at_equal_endpoints()->Result<()>{
        use super::super::continuous::Path;
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<28);
        let coordinate=json!({"op":"coordinate","index":0});let time=json!({"op":"time"});
        let gap=FixedNormalGap{base:0.5,norm:1.,terms:vec![(&coordinate,1.),(&time,-1.)]};
        let exact=Path{previous:&[0.25],current:&[0.5],previous_velocity:&[1.],current_velocity:&[1.],dt:0.25,cubic:true};
        assert!(gap.closes_on_affine_path(&exact,0.75,&mut b,&c)?);
        let not_seated=Path{previous_velocity:&[0.],..exact};
        assert!(!gap.closes_on_affine_path(&not_seated,0.75,&mut b,&c)?);
        Ok(())
    }

    #[test]
    fn two_original_source_corners_seat_on_each_side_of_a_certified_open_flight()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<29,1<<32);
        let k=|n,d|json!({"numerator":n,"denominator":d});
        let (mut program,mut input)=sequential_contact_setup(false,&mut b,&c)?;
        let mut signed_program=program.clone();
        signed_program["operation"]=json!("constrained-step-stage");
        signed_program["continuous"]["forceBalance"]["automaticFiniteContactSubdivision"]=json!({
            "maximumSegments":3,"phaseForces":[
                {"startClock":k(0,1),"endClock":k(1,4),"forces":[1.,-2.]},
                {"startClock":k(1,4),"endClock":k(3,4),"forces":[0.,2.]},
                {"startClock":k(3,4),"endClock":k(1,1),"forces":[1.,-2.]}]});
        let mut outer=input.clone();
        outer["dt"]=json!(1.);outer["clock"]=json!({"start":k(0,1),"end":k(1,1),"units":"s"});
        let stage1=super::super::execute(&signed_program,&outer,&mut b,&c)?;
        assert_eq!(stage1["state"],"yielded");
        outer["frontier"]=stage1["frontier"].clone();
        let stage2=super::super::execute(&signed_program,&outer,&mut b,&c)?;
        assert_eq!(stage2["state"],"yielded");
        outer["frontier"]=stage2["frontier"].clone();
        let complete=super::super::execute(&signed_program,&outer,&mut b,&c)?;
        assert_eq!(complete["state"],"completed");
        let compound=&complete["solution"]["integration"]["finiteContactSubdivision"];
        assert_eq!(compound["segmentCount"],json!(3));
        assert_eq!(compound["usesSignedOriginalChildNewtonForces"],true);
        let handoffs=compound["independentlyReboundOriginalFiniteFeatureHandoffs"].as_array().unwrap();
        assert_eq!(handoffs.len(),2);
        assert_eq!(handoffs[0]["resolvedOriginalCorner"],json!(0));
        assert_eq!(handoffs[1]["resolvedOriginalCorner"],json!(1));
        // The first retained child is steadily seated. Copying an actual
        // detached endpoint from the second child into it cannot supply
        // additional original evidence even when its physical path and
        // complete independent geometry receipt are untouched.
        b.with_live_scope(|b|->Result<()>{
            let mut invented=outer.clone();
            assert!(invented["frontier"]["frames"][0]["integration"]["signedFixedNormalSeatTransition"].is_null());
            let endpoint=invented["frontier"]["frames"][1]["integration"]["signedFixedNormalSeatTransition"]
                ["detachedFiniteBoundaries"].as_array().unwrap().iter()
                .find(|row|row["atInitialBoundary"]==true).unwrap().clone();
            invented["frontier"]["frames"][0]["integration"]["signedFixedNormalSeatTransition"]=json!({
                "detachedFiniteBoundaries":[endpoint],"independentlyBound":true,
                "detachedRowsApplyNoLoad":true,"oneSeatingImpulseAtAuthorizedStart":false});
            let failed=super::super::execute(&signed_program,&invented,b,&c);
            assert!(matches!(failed,Err(error) if error.to_string().contains("claims an absent original approach, release or seating boundary")));
            Ok(())
        })?;
        let mut forged=outer;
        forged["frontier"]["frames"][1]["integration"]["signedFixedNormalSeatTransition"]["detachedFiniteBoundaries"][1]["vertexCorner"]=json!(0);
        assert!(super::super::execute(&signed_program,&forged,&mut b,&c).is_err());

        let first=super::super::execute(&program,&input,&mut b,&c)?;
        assert_eq!(first["converged"],true);
        assert_eq!(first["integration"]["originalSweptFocalSelection"]["selectedFiniteRelations"][0]["chosenOriginalCorner"],json!(0));

        let mut flight_input=input.clone();
        flight_input["state"]=first["state"].clone();
        flight_input["time"]=json!(0.25);flight_input["dt"]=json!(0.5);
        flight_input["clock"]=json!({"start":k(1,4),"end":k(3,4),"units":"s"});
        flight_input["forces"]=json!([0.,2.]);
        program["operation"]=json!("constrained-step-stage");
        let gap_stage=super::super::execute(&program,&flight_input,&mut b,&c)?;
        assert_eq!(gap_stage["state"],"completed");
        let flight=&gap_stage["solution"];
        assert_eq!(flight["converged"],true);
        assert_eq!(flight["state"]["coordinates"][1],json!(0.25));
        assert_eq!(flight["state"]["velocity"][1],json!(1.));
        assert!(flight["integration"]["initialContactImpact"].is_null());
        let witness=&flight["integration"]["signedFixedNormalSeatTransition"]["detachedFiniteBoundaries"];
        assert_eq!(witness[0]["constraint"],"early");assert_eq!(witness[0]["vertexCorner"],json!(0));
        assert_eq!(witness[1]["constraint"],"late");assert_eq!(witness[1]["vertexCorner"],json!(1));
        assert!(flight["continuousVerification"]["continuousManifoldForceBalance"]["intervals"].as_array().unwrap()
            .iter().all(|interval|interval["actualFiniteLoadSupport"].as_array().is_some_and(Vec::is_empty)));

        let mut next_input=input;
        next_input["state"]=flight["state"].clone();
        next_input["time"]=json!(0.75);next_input["dt"]=json!(0.25);
        next_input["clock"]=json!({"start":k(3,4),"end":k(1,1),"units":"s"});
        let last=super::super::execute(&program,&next_input,&mut b,&c)?;
        assert_eq!(last["state"],"completed");
        assert_eq!(last["solution"]["converged"],true);
        let other=&last["solution"]["integration"]["originalSweptFocalSelection"]["selectedFiniteRelations"][0];
        assert_eq!(other["constraint"],"late");assert_eq!(other["chosenOriginalCorner"],json!(1));
        assert!(last["solution"]["integration"]["initialContactImpact"].is_null());

        flight_input["forces"]=json!([0.,1.75]);
        assert!(!matches!(super::super::execute(&program,&flight_input,&mut b,&c),Ok(v) if v["solution"]["converged"]==true));
        Ok(())
    }

    #[test]
    fn ordinary_native_repeated_steps_rebind_obsolete_focal_corner_and_refuse_a_switch()->Result<()>{
        let cancellation=AtomicBool::new(false);let mut budget=Budget::new(1<<29,1<<32);
        let (mut program,mut input)=scene(false,false);
        program["continuous"]["forceBalance"]["automaticFiniteFocalSelection"]=json!({
            "constraints":["left","right"],"maximumIntervalsPerPair":256,"maximumDepth":12});
        let clock=|n,d|json!({"numerator":n,"denominator":d});
        for phase in program["collision"]["contactLawWindows"].as_array_mut().unwrap(){
            phase["endClock"]=clock(1,2);
        }
        // Preserve original vertex identity and winding, but arrange the
        // actual finite source so the authorized seed's example corner is
        // not the mechanically closest one in either body triangle.
        input["collisionGeometry"]["triangles"][0]["vertices"]=json!([1,2,0]);
        input["collisionGeometry"]["triangles"][2]["vertices"]=json!([7,8,6]);
        let rebind_seed=|input:&mut Value,b:&mut Budget|->Result<()>{
            for index in 0..2{
                let prior=&input["constraints"][index];
                let geometry=&input["collisionGeometry"];
                let points=super::super::affine_impact::original_signed_finite_corners(geometry,
                    &prior["friction"]["geometryBinding"],b,&cancellation)?;
                let rebuilt=super::super::affine_impact::rebind_signed_finite_corner(prior,geometry,points,0,[0.5,0.25,0.25],b,&cancellation)?;
                input["constraints"][index]=rebuilt;
            }
            Ok(())
        };
        rebind_seed(&mut input,&mut budget)?;
        let first=super::super::execute(&program,&input,&mut budget,&cancellation)?;
        assert_eq!(first["converged"],true);
        let selection=&first["integration"]["originalSweptFocalSelection"];
        assert_eq!(selection["state"],"proved");
        let actual=selection["selectedFiniteRelations"].as_array().unwrap();
        assert_eq!(actual.len(),2);
        assert!(actual.iter().all(|row|row["chosenOriginalCorner"]==2&&
            row["independentlyVerifiedResolvedSweep"]["completeContinuousCoverage"]==true));
        assert_eq!(first["continuousVerification"]["continuousManifoldForceBalance"]["loadedFiniteCoulombProved"],true);
        // Keep the exact independently observed reactions, but express the
        // first body inertia as M_xx = 1 + z². At its actual seated path
        // z = dz/dt = 0, not at every possible original configuration.
        budget.with_live_scope(|b|->Result<()>{
            let mut variable=input.clone();variable.as_object_mut().unwrap().remove("inverseMass");
            let mut coupled=program.clone();
            coupled["forceSolve"]=json!({"maximumIterations":8,"residualTolerance":1e-8,"relaxation":1.});
            let constant=|v:f64|json!({"op":"constant","value":v});
            let z=json!({"op":"coordinate","index":1});
            let inertia=json!({"op":"add","args":[constant(1.),{"op":"mul","args":[z.clone(),z]}]});
            variable["massMatrix"]=json!({"entries":[
                [inertia,constant(0.),constant(0.),constant(0.)],
                [constant(0.),constant(1.),constant(0.),constant(0.)],
                [constant(0.),constant(0.),constant(1.),constant(0.)],
                [constant(0.),constant(0.),constant(0.),constant(1.)]]});
            variable["stateScale"]=json!(vec![1.;8]);variable["forceScale"]=json!(vec![1.;4]);
            let solved=super::super::execute(&coupled,&variable,b,&cancellation)?;
            assert_eq!(solved["converged"],true);
            let actual=&solved["integration"]["originalSweptFocalSelection"];
            assert_eq!(actual["originalFreePreviewLaw"],"original-configuration-inertia-first-free-iterate");
            assert!(actual["selectedFiniteRelations"].as_array().unwrap().iter().all(|row|
                row["chosenOriginalCorner"]==2&&row["resolvedCompressiveLoadThroughout"]==true));
            let proof=&solved["continuousVerification"]["continuousManifoldForceBalance"];
            assert_eq!(proof["solverMultipliersUsed"],false);
            assert_eq!(proof["loadedFiniteCoulombProved"],true);
            Ok(())
        })?;
        input["state"]=first["state"].clone();
        input["time"]=json!(0.25);input["clock"]=json!({"start":clock(1,4),"end":clock(1,2),"units":"s"});
        program["operation"]=json!("constrained-step-stage");
        let next=super::super::execute(&program,&input,&mut budget,&cancellation)?;
        assert_eq!(next["state"],"completed");
        assert_eq!(next["solution"]["converged"],true);
        assert_eq!(next["solution"]["integration"]["originalSweptFocalSelection"]["state"],"proved");
        let mut changing=input;
        // The real first body's next-lowest corner now crosses the signed
        // original corner mid-phase. No candidate may erase the tie or
        // invent authority for a switch.
        changing["collisionGeometry"]["vertices"][1]["position"][2]=json!({"op":"sub","args":[
            {"op":"add","args":[{"op":"coordinate","index":1},{"op":"constant","value":0.375}]},{"op":"time"}]});
        rebind_seed(&mut changing,&mut budget)?;
        assert!(!matches!(super::super::execute(&program,&changing,&mut budget,&cancellation),Ok(v) if v["solution"]["converged"]==true));
        Ok(())
    }

    #[test]
    fn simultaneous_slip_reopens_two_actual_moving_face_points_and_independently_observes_opposed_tractions()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let (mut program,inputs)=scene(false,false);
        let direct=super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(direct["converged"],true);
        assert_eq!(direct["state"]["coordinates"],json!([0.5625,0.,4.71875,0.]));
        let proof=&direct["continuousVerification"]["continuousManifoldForceBalance"];
        assert_eq!(proof["solverMultipliersUsed"],false);
        assert_eq!(proof["loadedFiniteCoulombProved"],true);
        let covers=|v:&Value,target:f64|v[0].as_f64().zip(v[1].as_f64()).is_some_and(|(l,h)|l<=target&&target<=h);
        for interval in proof["intervals"].as_array().unwrap(){
            let support=interval["actualFiniteLoadSupport"].as_array().unwrap();
            assert_eq!(support.len(),2);
            for (row,(normal,friction)) in support.iter().zip([(2.,-1.),(3.,1.5)]){
                assert_eq!(row["kind"],super::super::collision::FINITE_CARTESIAN_FACE_SLIDE_KIND);
                assert!(covers(&row["normalLoadNewtons"],normal)&&covers(&row["tangentLoadNewtons"][0],friction));
                assert!(row["actualReopenedFaceMaterialWeights"].as_array().is_some_and(|row|row.len()==3));
                assert_eq!(row["frictionRegime"],"slide-on-current-original-finite-body-material-point");
            }
        }
        program["operation"]=json!("constrained-step-stage");
        let staged=super::super::execute(&program,&inputs,&mut b,&cancel)?;
        assert_eq!(staged["state"],"completed");
        assert_eq!(staged["solution"]["continuousVerification"],direct["continuousVerification"]);
        let (bad_program,bad_inputs)=scene(true,false);
        let bad=super::super::continuous::verify(&bad_program,&bad_inputs,&[0.5,0.,4.75,0.],&[0.25,0.,-0.125,0.],
            &[0.5625,0.,4.71875,0.],&[0.25,0.,-0.125,0.],&mut b,&cancel)?;
        assert_ne!(bad["state"],"proved");
        Ok(())
    }
    #[test]
    fn actual_oblique_direct_and_staged_steps_use_the_same_bound_world_friction()->Result<()>{
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(1<<28,1<<31);
        let (mut program,inputs)=scene(false,true);
        let direct=super::super::execute(&program,&inputs,&mut budget,&cancel)?;
        assert_eq!(direct["converged"],true);
        assert_eq!(direct["state"]["coordinates"],json!([0.5625,0.,4.71875,0.]));
        assert_eq!(direct["continuousVerification"]["continuousManifoldForceBalance"]["loadedFiniteCoulombProved"],true);
        program["operation"]=json!("constrained-step-stage");
        let staged=super::super::execute(&program,&inputs,&mut budget,&cancel)?;
        assert_eq!(staged["state"],"completed");
        assert_eq!(staged["solution"]["state"],direct["state"]);
        assert_eq!(staged["solution"]["continuousVerification"],direct["continuousVerification"]);
        Ok(())
    }

    #[test]
    fn continuous_force_reopens_signed_oblique_moving_material_in_world_metres()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let (program,inputs)=scene(false,true);
        let certify=|inputs:&Value,b:&mut Budget|super::super::continuous::verify(&program,inputs,
            &[0.5,0.,4.75,0.],&[0.25,0.,-0.125,0.],&[0.5625,0.,4.71875,0.],&[0.25,0.,-0.125,0.],b,&c);
        let observed=certify(&inputs,&mut b)?;
        assert_eq!(observed["state"],"proved");
        let proof=&observed["continuousManifoldForceBalance"];
        assert_eq!(proof["solverMultipliersUsed"],false);
        assert_eq!(proof["loadedFiniteCoulombProved"],true);
        let contains=|v:&Value,target:f64|v[0].as_f64().zip(v[1].as_f64()).is_some_and(|(l,h)|l<=target&&target<=h);
        for interval in proof["intervals"].as_array().unwrap(){
            for (row,(normal,friction)) in interval["actualFiniteLoadSupport"].as_array().unwrap().iter().zip([(2.,-1.),(3.,1.5)]){
                assert_eq!(row["kind"],super::super::collision::FINITE_OBLIQUE_FACE_SLIDE_KIND);
                assert_eq!(row["actualFixedWorldNormalDirection"],json!([4.,0.,3.]));
                assert!(contains(&row["normalLoadNewtons"],normal)&&contains(&row["tangentLoadNewtons"][0],friction));
            }
        }
        let (_,tilted)=scene(true,true);
        assert_ne!(certify(&tilted,&mut b)?["state"],"proved");
        let mut wrong=inputs;
        wrong["constraints"][0]["friction"]["frame"]["worldNormalDirection"]=json!([4.,0.,3.125]);
        assert!(!matches!(certify(&wrong,&mut b),Ok(v) if v["state"]=="proved"));
        Ok(())
    }

    #[test]
    fn signed_approach_inelastic_seat_continuation_and_smooth_release_are_one_physical_workflow()->Result<()>{
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(1<<29,1<<32);
        let (mut program,mut input)=scene(false,false);
        program["continuous"]["forceBalance"]["allowSignedFixedNormalContactTransitions"]=json!(true);
        let clock=|n,d|json!({"numerator":n,"denominator":d});
        let set_step=|input:&mut Value,t:f64,dt:f64,start:Value,end:Value|{
            input["time"]=json!(t);input["dt"]=json!(dt);input["clock"]=json!({"start":start,"end":end,"units":"s"});
        };
        let records=program["collision"]["contactLawWindows"].as_array_mut().unwrap();
        for row in records{
            row["startClock"]=clock(1,4);row["endClock"]=clock(1,2);
        }
        input["trajectory"]["interpolation"]=json!("cubic-hermite");
        // At t=1/4 both focal vertices hit the exact signed finite
        // seed anchors of independently deforming supports. Neither
        // outside phase inherits the source's positive-duration forces.
        input["state"]=json!({"coordinates":[0.4140625,0.125,4.6484375,0.125],"velocity":[0.5,-0.5,-0.5,-0.5]});
        input["forces"]=json!([0.,0.,0.,0.]);
        let flight=super::super::execute(&program,&input,&mut budget,&cancel)?;
        assert_eq!(flight["converged"],true);
        assert_eq!(flight["state"]["coordinates"],json!([0.5390625,0.,4.5234375,0.]));
        let approach=&flight["integration"]["signedFixedNormalSeatTransition"];
        assert_eq!(approach["independentlyBound"],true);
        assert_eq!(approach["detachedFiniteBoundaries"].as_array().unwrap().len(),2);
        assert_eq!(approach["oneSeatingImpulseAtAuthorizedStart"],false);
        input["state"]=flight["state"].clone();
        set_step(&mut input,0.25,0.125,clock(1,4),clock(3,8));
        input["contactImpactBoundary"]=clock(1,4);
        input["initialContactImpact"]=json!({"schema":"asterion.native-initial-coulomb-impact-manifold/1",
            "contacts":[{"constraint":"left","restitution":0.},{"constraint":"right","restitution":0.}],
            "maximumMomentumResidualNewtonSeconds":1e-7,"maximumNormalSpeedResidualMetresPerSecond":1e-7});
        input["forces"]=json!([1.,-2.,-1.5,-3.]);
        let first=super::super::execute(&program,&input,&mut budget,&cancel)?;
        assert_eq!(first["converged"],true);
        assert_eq!(first["integration"]["signedFixedNormalSeatTransition"]["oneSeatingImpulseAtAuthorizedStart"],true);
        let impact=&first["integration"]["initialContactImpact"];
        assert_eq!(impact["originalVelocity"],flight["state"]["velocity"]);
        assert_eq!(impact["actualPostImpactVelocity"][1],json!(0.));
        assert_eq!(impact["actualPostImpactVelocity"][3],json!(0.));
        assert_eq!(first["continuousVerification"]["continuousManifoldForceBalance"]["loadedFiniteCoulombProved"],true);
        program["operation"]=json!("constrained-step-stage");
        let staged=super::super::execute(&program,&input,&mut budget,&cancel)?;
        assert_eq!(staged["state"],"completed");
        assert_eq!(staged["solution"]["integration"]["initialContactImpact"],*impact);
        assert_eq!(staged["solution"]["state"],first["state"]);

        program["operation"]=json!("constrained-step");
        input["state"]=first["state"].clone();
        set_step(&mut input,0.375,0.125,clock(3,8),clock(1,2));
        assert!(super::super::execute(&program,&input,&mut budget,&cancel).is_err());
        input["initialContactImpact"]=Value::Null;input["contactImpactBoundary"]=Value::Null;
        let continued=super::super::execute(&program,&input,&mut budget,&cancel)?;
        assert_eq!(continued["converged"],true);
        assert!(continued["integration"]["initialContactImpact"].is_null());

        input["state"]=continued["state"].clone();
        set_step(&mut input,0.5,0.25,clock(1,2),clock(3,4));
        input["forces"]=json!([0.,2.,0.,3.]);
        let released=super::super::execute(&program,&input,&mut budget,&cancel)?;
        assert_eq!(released["converged"],true);
        assert_eq!(released["state"]["coordinates"][1],json!(0.0625));
        assert_eq!(released["state"]["coordinates"][3],json!(0.09375));
        assert!(released["integration"]["initialContactImpact"].is_null());
        let departure=&released["integration"]["signedFixedNormalSeatTransition"]["detachedFiniteBoundaries"];
        assert_eq!(departure.as_array().unwrap().len(),2);
        for endpoint in departure.as_array().unwrap(){
            assert_eq!(endpoint["atInitialBoundary"],true);
            assert_eq!(endpoint["originalNormalGapBernsteinBounds"][0],json!([0.,0.]));
            assert_ne!(endpoint["actualEndpointMaterialWeights"],json!([[0.5,0.5],[0.25,0.25],[0.25,0.25]]));
        }
        input["forces"]=json!([0.,-2.,0.,-3.]);
        assert!(!matches!(super::super::execute(&program,&input,&mut budget,&cancel),Ok(v) if v["converged"]==true));
        Ok(())
    }

}
