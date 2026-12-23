//! Independent whole-clock centroidal support control for native E04.
//! Uses the actual admitted Cartesian kinetic body, approved original
//! finite support points and independently recovered contact forces.
//! No COM target is turned into an unreported external driving force.
use super::{bytes,continuous::Path,held,interval::{self,Range,State},real,size,Budget,Result,Value};
use serde_json::json;
use std::{collections::{BTreeMap,BTreeSet},sync::atomic::AtomicBool};

pub(super) const SOURCE:&str="centroidalSupportControl";
const SCHEMA:&str="asterion.native-centroidal-finite-support-control/1";
type Point=[Range;3];
type MeshKey<'a>=(&'a str,usize);
const ZERO:Range=Range{low:0.,high:0.,defined:true};
const ZERO_POINT:Point=[ZERO;3];
fn add(a:Point,z:Point)->Point{std::array::from_fn(|k|a[k].add(z[k]))}
fn sub(a:Point,z:Point)->Point{std::array::from_fn(|k|a[k].sub(z[k]))}
fn scale(a:Point,f:Range)->Point{a.map(|x|x.mul(f))}
fn cross(a:Point,z:Point)->Point{std::array::from_fn(|i|{let j=(i+1)%3;let k=(i+2)%3;a[j].mul(z[k]).sub(a[k].mul(z[j]))})}
fn box_value(p:Point)->[Option<[f64;2]>;3]{p.map(|v|v.defined.then_some([v.low,v.high]))}
fn exact(v:f64)->Range{Range::exact(v)}
fn interval_value(v:&Value)->Result<Range>{
    let pair=v.as_array().filter(|v|v.len()==2).ok_or("E_BINDING: ordered directed source observation interval")?;
    let found=Range::interval(real(&pair[0])?,real(&pair[1])?);
    if !found.defined{return Err("E_BINDING: independently measured interval is not ordered".into());}
    Ok(found)
}
fn array<'a>(value:&'a Value,context:&'static str)->Result<&'a [Value]>{
    value.as_array().map(Vec::as_slice).ok_or_else(||context.into())
}
fn id<'a>(value:&'a Value,field:&str)->Result<&'a str>{
    value[field].as_str().filter(|v|!v.is_empty()).ok_or_else(||"E_BINDING: actual centroidal support source identity".into())
}
fn key<'a>(value:&'a Value,field:&str)->Result<MeshKey<'a>>{Ok((id(value,"component")?,size(&value[field])?))}
fn positive(value:&Value)->Result<f64>{let x=real(value)?;if x<=0.{return Err("E_TYPE: positive calibrated centroidal support bound".into());}Ok(x)}
fn triple(value:&Value)->Result<&[Value]>{
    let v=array(value,"E_TYPE: actual three component support vector")?;
    if v.len()!=3{return Err("E_SHAPE: actual three component support vector".into());}Ok(v)
}
fn known_zero(v:Range)->bool{v.defined&&v.low==0.&&v.high==0.}

#[derive(Clone,Copy,PartialEq,Eq)]
enum Quality{Bound,Unresolved,Violating}
impl Quality{
    fn merge(self,z:Quality)->Self{if self==Self::Violating||z==Self::Violating{Self::Violating}
        else if self==Self::Unresolved||z==Self::Unresolved{Self::Unresolved}else{Self::Bound}}
    fn text(self)->&'static str{match self{Self::Bound=>"proved",Self::Unresolved=>"unresolved",Self::Violating=>"violating"}}
}
fn inside(x:Range,z:Range)->Quality{
    if !x.defined||!z.defined{Quality::Unresolved}
    else if z.low<=x.low&&x.high<=z.high{Quality::Bound}
    else if x.high<z.low||x.low>z.high{Quality::Violating}
    else{Quality::Unresolved}
}
fn target(x:Point,tolerance:f64)->Quality{x.into_iter().fold(Quality::Bound,|state,k|
    state.merge(inside(k,Range::interval(-tolerance,tolerance))))}

struct PointMass<'a>{id:MeshKey<'a>,coordinates:[usize;3],mass:Range,evidence:&'a [Value]}
struct Face<'a>{array_index:usize,corners:[&'a Value;3],radius:f64}
struct Support<'a>{id:&'a str,first:Face<'a>,second:Face<'a>,weights:[f64;3],source:&'a Value}
struct Policy{
    target:Point,reference:Point,up:usize,sign:f64,min_count:usize,min_load:f64,spread_squared:f64,
    force:f64,moment:f64,max_mismatch:f64,maximum_cells:usize,maximum_depth:usize,minimum_width:f64
}
impl Policy{
    fn read(source:&Value)->Result<Self>{
        if source["schema"]!=SCHEMA{return Err("E_TYPE: actual centroidal finite support law schema".into());}
        let corridor=triple(&source["centreOfMassWorldCorridorMetres"])?;let mut target=ZERO_POINT;
        let reference=triple(&source["momentReferenceWorldMetres"])?;let mut reference_point=ZERO_POINT;
        for i in 0..3{target[i]=interval_value(&corridor[i])?;reference_point[i]=exact(real(&reference[i])?);}
        let up=size(&source["upWorldAxis"])?;let sign=real(&source["upSign"])?;
        let min_count=size(&source["minimumDistinctActiveSupports"])?;
        let max_mismatch=positive(&source["maximumRelativeMassMismatch"])?;
        let maximum_cells=size(&source["maximumCells"])?;let maximum_depth=size(&source["maximumDepth"])?;
        let minimum_width=positive(&source["minimumParameterWidth"])?;
        let spread=positive(&source["minimumHorizontalSupportSeparationMetres"])?;
        let squared=exact(spread).square();
        if up>=3||!matches!(sign,-1.|1.)||min_count<2||maximum_cells==0||!(1..=53).contains(&maximum_depth)
            ||minimum_width>1.||max_mismatch>=1.||!squared.defined||squared.high<=0.{
            return Err("E_SCOPE: bounded centroidal observation and at least two distinct physical supports".into());
        }
        Ok(Self{target,reference:reference_point,up,sign,min_count,spread_squared:squared.high,max_mismatch,
            min_load:positive(&source["minimumNormalForcePerSupportNewtons"])?,
            force:positive(&source["maximumForceResidualNewtons"])?,
            moment:positive(&source["maximumMomentResidualNewtonMetres"])?,
            maximum_cells,maximum_depth,minimum_width})
    }
}
fn vertices<'a>(geometry:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<BTreeMap<MeshKey<'a>,&'a Value>>{
    let mut result=BTreeMap::new();
    for row in array(&geometry["vertices"],"E_BINDING: original centroidal body source vertices")?{
        b.charge(32,c)?;b.reserve(128)?;
        let k=key(&row["source"],"vertex")?;
        if result.insert(k,row).is_some(){return Err("E_BINDING: unique actual original centroidal source vertex".into());}
    }
    Ok(result)
}
type MassRoster<'a>=(Vec<PointMass<'a>>,Range,BTreeSet<usize>,BTreeSet<&'a str>);
fn masses<'a>(source:&'a Value,inputs:&Value,geometry:&Value,mapping:&BTreeMap<MeshKey<'_>,&Value>,path:&Path<'_>,policy:&Policy,
    b:&mut Budget,c:&AtomicBool)->Result<MassRoster<'a>>{
    let n=path.previous.len();
    let metric=&inputs["inverseMass"];let rows=array(&metric["diagonal"],"E_SCOPE: actual independent Cartesian mass metric for centroidal control")?;
    let units=array(&inputs["coordinateUnits"],"E_BINDING: actual Cartesian generalized coordinate units")?;
    let force_units=array(&inputs["forceUnits"],"E_BINDING: explicit actual Newton force authority for every enrolled Cartesian axis")?;
    let mut mass_points=Vec::new();let mut taken=BTreeSet::new();let mut body_components=BTreeSet::new();
    let mut total=ZERO;
    if rows.len()!=n||units.len()!=n||force_units.len()!=n||metric["matrix"].is_array()||
        ["massMatrix","potentialExpression","viscousMetric"].iter().any(|k|super::optional(inputs,k).is_some()){
        return Err("E_SCOPE: unsupported physical inertia must not be claimed by centroidal mass assignment".into());
    }
    let bindings=array(&geometry["sourceBindings"],"E_BINDING: enrolled actual world mass-point degree-of-freedom universe")?;
    if bindings.len()!=n{return Err("E_BINDING: same actual mass and native rendered coordinate universe".into());}
    let population=array(&source["massPoints"],"E_TYPE: actual owner-calibrated point-mass population")?;
    if population.is_empty(){return Err("E_UNIDENTIFIED: no actual original mass population".into());}
    b.reserve(bytes(population.len(),512)?)?;mass_points.try_reserve_exact(population.len())?;
    for row in population{
        b.charge(96,c)?;
        let identity=key(row,"vertex")?;
        let observed=positive(&row["kilograms"])?;
        let evidence=array(&row["parameterEvidence"],"E_UNIDENTIFIED: owned mass calibration reference")?;
        if evidence.is_empty(){return Err("E_UNIDENTIFIED: actual lumped mass needs its source measurement or authored physical authority".into());}
        for item in evidence{b.charge(16,c)?;if item.as_str().is_none_or(str::is_empty){return Err("E_BINDING: actual kinetic parameter source label".into());}}
        let geometry=mapping.get(&identity).ok_or("E_BINDING: measured mass point is not an actual rendered/collision source vertex")?;
        let position=triple(&geometry["position"])?;
        let mut coordinates=[0usize;3];let mut measured=ZERO;
        for (axis,entry) in position.iter().enumerate(){
            if entry["op"]!="coordinate"{return Err("E_SCOPE: measured Cartesian mass point must be the actual final world phase coordinates".into());}
            let i=size(&entry["index"])?;
            let entry=bindings.get(i).ok_or("E_BINDING: actual mass point coordinate is missing")?;
            if entry["kind"]!="component"||entry["id"]!=identity.0||size(&entry["vertex"])?!=identity.1||
                size(&entry["axis"])?!=axis||entry["unit"]!="m"||units[i]!="m"||force_units[i]!="N"||entry["frame"]!="world"||!taken.insert(i){
                return Err("E_BINDING: same original distinct world metre mass point must feed motion and geometry".into());
            }
            let inverse=positive(&rows[i])?;
            let mismatch=exact(inverse).mul(exact(observed)).sub(exact(1.));
            if inside(mismatch,Range::interval(-policy.max_mismatch,policy.max_mismatch))!=Quality::Bound{
                return Err("E_UNIDENTIFIED: original measured mass conflicts with actual kinetic metric".into());
            }
            if axis==0{measured=exact(1.).div(exact(inverse));}
            else if real(&rows[coordinates[0]])?!=inverse{
                return Err("E_SCOPE: point mass needs actual isotropic Cartesian inertia".into());
            }
            coordinates[axis]=i;
        }
        total=total.add(measured);
        body_components.insert(identity.0);
        mass_points.push(PointMass{id:identity,coordinates,mass:measured,evidence});
    }
    for (i,row) in rows.iter().enumerate(){
        b.charge(16,c)?;
        if (real(row)?>0.)!=taken.contains(&i)||real(row)?<0.{
            return Err("E_UNIDENTIFIED: moving physical mass coordinates are omitted or misattributed".into());
        }
    }
    if !total.defined||total.low<=0.{return Err("E_NUMERIC: actual bounded total body inertia".into());}
    Ok((mass_points,total,taken,body_components))
}
fn independent(terms:&Value,mass:&BTreeSet<usize>,left:usize,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    b.charge(8,c)?;
    if left==0{return Err("E_LIMIT: actual external support independence expression depth".into());}
    if terms["op"]=="coordinate"{return Ok(!mass.contains(&size(&terms["index"])?));}
    if let Some(children)=terms["args"].as_array(){
        for child in children{if !independent(child,mass,left-1,b,c)?{return Ok(false);}}
    }
    Ok(terms["op"]!="velocity")
}
fn signed_triangle<'a>(id:MeshKey<'_>,raw:&'a [Value],vertices:&'a [Value],b:&mut Budget,c:&AtomicBool)->Result<Face<'a>>{
    let mut answer=None;
    for (i,v) in raw.iter().enumerate(){
        b.charge(16,c)?;
        if key(&v["source"],"triangle")?!=id{continue;}
        if answer.is_some(){return Err("E_BINDING: original signed support faces must be unique".into());}
        let row=triple(&v["vertices"])?;
        let corner=|i:usize|->Result<&'a Value>{Ok(vertices.get(size(&row[i])?)
            .ok_or("E_BINDING: missing signed support material corner")?)};
        let corners=[corner(0)?,corner(1)?,corner(2)?];
        answer=Some(Face{array_index:i,corners,radius:real(&v["thickness"])?});
    }
    answer.ok_or_else(||"E_BINDING: missing original centroidal signed finite face".into())
}
fn support_rows<'a>(source:&'a Value,inputs:&'a Value,geometry:&'a Value,body:&BTreeSet<&str>,mass:&BTreeSet<usize>,
    program:&Value,policy:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Vec<Option<Support<'a>>>>{
    let laws=array(&inputs["constraints"],"E_BINDING: complete signed body support laws")?;
    let chosen=array(&source["supportConstraints"],"E_SCOPE: actual nominated supports; nameless geometry is not force authority")?;
    if chosen.len()<policy.min_count||chosen.len()>laws.len(){return Err("E_SCOPE: insufficient distinct signed support laws for centroidal control".into());}
    let mut ids=BTreeSet::new();b.reserve(bytes(laws.len(),512)?)?;
    for v in chosen{
        b.charge(24,c)?;
        if !ids.insert(v.as_str().filter(|v|!v.is_empty()).ok_or("E_BINDING: actual support law identity")?){
            return Err("E_BINDING: no duplicate support identities in centroidal controls".into());
        }
    }
    let raw=array(&geometry["triangles"],"E_BINDING: actual original support triangles")?;
    let vertices=array(&geometry["vertices"],"E_BINDING: actual original support points")?;
    let mut result=Vec::new();result.try_reserve_exact(laws.len())?;
    let maximum_depth=size(&program["maximumExpressionDepth"])?.min(128);
    for law in laws{
        b.charge(32,c)?;
        let identity=id(law,"id")?;
        if !ids.remove(identity){result.push(None);continue;}
        let scope=&law["friction"]["geometryBinding"];
        let first=key(&scope["first"],"triangle")?;let second=key(&scope["second"],"triangle")?;
        if !body.contains(first.0)||body.contains(second.0)||scope["normal"]!="oriented-second-face"||
            !super::friction::independently_admits_boundary(law,geometry,b,c)?{
            return Err("E_SCOPE: centroidal support needs an independent exterior body surface and a signed oriented finite normal".into());
        }
        let a=signed_triangle(first,raw,vertices,b,c)?;let z=signed_triangle(second,raw,vertices,b,c)?;
        if a.radius!=0.||z.radius!=0.{
            return Err("E_SCOPE: finite force point only; geometric area/mean pressure cannot supply a hidden centre of pressure".into());
        }
        for corner in z.corners{
            for term in triple(&corner["position"])?{
                if !independent(term,mass,maximum_depth,b,c)?{return Err("E_SCOPE: support must not secretly move with the measured body mass coordinates".into());}
            }
        }
        if real(&law["friction"]["coefficient"])? >0.{
            let tangent=array(&law["friction"]["basisVectors"],"E_BINDING: actual independent support tangent chart")?;
            if tangent.len()!=2{return Err("E_BINDING: two signed physical support tangents".into());}
            for axis in tangent{for term in triple(axis)?{
                if !independent(term,mass,maximum_depth,b,c)?{
                    return Err("E_SCOPE: body-dependent tangent gauges cannot be treated as observed physical point force".into());
                }
            }}
        }
        let weights=triple(&scope["anchors"]["first"]["barycentric"])?;
        let weights=[real(&weights[0])?,real(&weights[1])?,real(&weights[2])?];
        if weights.iter().any(|v|*v<0.||*v>1.)||
            crate::native_geometry::exact_affine_enclosure(&[1.;3],&weights,-1.,b,c)?!=[0.,0.]{
            return Err("E_BINDING: exact actual physical support point partition".into());
        }
        if weights.iter().zip(&a.corners).any(|(w,point)|*w>0.&&
            triple(&point["position"]).ok().is_none_or(|v|v.iter().any(|t|
                t["op"]!="coordinate"||size(&t["index"]).ok().is_none_or(|i|!mass.contains(&i))))){
            return Err("E_SCOPE: bound support anchor must apply virtual work to the actual enrolled Cartesian body".into());
        }
        result.push(Some(Support{id:identity,first:a,second:z,weights,source:law}));
    }
    if !ids.is_empty(){return Err("E_BINDING: centroidal control names a foreign or unavailable support law".into());}
    Ok(result)
}

fn vector_expr(row:&Value,state:&State<'_>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Point>{
    let mut value=ZERO_POINT;
    for (out,term) in value.iter_mut().zip(triple(row)?){*out=interval::evaluate(term,state,program,b,c)?;}
    Ok(value)
}
fn point_of(support:&Support<'_>,state:&State<'_>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Point>{
    let mut point=ZERO_POINT;
    for (w,corner) in support.weights.into_iter().zip(&support.first.corners){
        if w!=0.{point=add(point,scale(vector_expr(&corner["position"],state,program,b,c)?,exact(w)));}
    }
    Ok(point)
}
fn check_finite_point(support:&Support<'_>,seat:&Value,pairs:&[Value],phase:Range,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let Some(kind)=seat["kind"].as_str()else{return Ok(false);};
    let coupled=super::collision::coupled_kind(kind).is_some();
    if seat["constraint"]!=support.id||!seat["combinedNormalReactionGroup"].is_null()||
        !coupled&&!matches!(kind,"exact-vertex-on-open-face"|"exact-vertex-on-open-face-reduced-over-retained-source-clock"|"exact-isolated-material-corner"|"exact-sliding-vertex-on-moving-cartesian-material-face"){
        return Ok(false);
    }
    let pair_key=[support.first.array_index.min(support.second.array_index),support.first.array_index.max(support.second.array_index)];
    let matches_pair=|v:&Value|v.as_array().is_some_and(|a|a.len()==2&&a.iter().zip(pair_key).all(|(v,i)|v.as_u64()==u64::try_from(i).ok()));
    if !matches_pair(&seat["actualTriangles"]){return Ok(false);}
    let support_clock=interval_value(&seat["sourceParameter"])?;
    if support_clock.low>phase.low||support_clock.high<phase.high{return Ok(false);}
    let expected=seat["kind"].as_str().ok_or("E_INVARIANT: exact observed point seat kind")?;
    for pair in pairs{
        b.charge(12,c)?;
        if !matches_pair(&pair["triangles"]){continue;}
        let intervals=array(&pair["intervals"],"E_BINDING: actual finite support interval record")?;
        let mut left=0usize;let mut right=intervals.len();
        while left<right{
            b.charge(12,c)?;
            let middle=left+(right-left)/2;
            let end=real(&intervals[middle]["parameter"][1])?;
            if end<=phase.low{left=middle+1;}else{right=middle;}
        }
        let Some(cell)=intervals.get(left)else{return Ok(false);};
        let range=interval_value(&cell["parameter"])?;
        if range.low!=support_clock.low||range.high!=support_clock.high{return Ok(false);}
        if coupled{
            let Some(corner)=support.weights.iter().position(|&w|w==1.)else{return Ok(false);};
            return Ok(super::collision::coupled_lanes(cell,pair,b,c)?.iter().any(|lane|
                lane["constraint"]==support.id&&matches_pair(&lane["actualTriangles"])&&
                lane["vertexTriangle"].as_u64()==u64::try_from(support.first.array_index).ok()&&
                lane["faceTriangle"].as_u64()==u64::try_from(support.second.array_index).ok()&&
                lane["vertexCorner"].as_u64()==u64::try_from(corner).ok()));
        }
        let tied=&cell["exactFiniteLoadSupport"];
        if tied["kind"]!=expected||tied["constraint"]!=support.id||!matches_pair(&tied["actualTriangles"]){return Ok(false);}
        if expected=="exact-isolated-material-corner"{
            return Ok(cell["isolatedPointContact"]["admittedConstraint"]==support.id);
        }
        let focal=&cell["movingVertexFaceContact"];
        let Some(corner)=support.weights.iter().position(|&v|v==1.)else{return Ok(false);};
        return Ok(focal["admittedConstraint"]==support.id&&focal["vertexTriangle"].as_u64()==u64::try_from(support.first.array_index).ok()&&
            focal["faceTriangle"].as_u64()==u64::try_from(support.second.array_index).ok()&&
            focal["vertexCorner"].as_u64()==u64::try_from(corner).ok());
    }
    Ok(false)
}
struct Kinematics{
    points:Vec<Point>,centre:Point,demand_force:Point,demand_moment:Point,explicit_force:Point,explicit_moment:Point
}
fn body_wrench(masses:&[PointMass<'_>],total:Range,inputs:&Value,path:&Path<'_>,state:&State<'_>,phase:Range,policy:&Policy,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Kinematics>{
    let mut weighted=ZERO_POINT;let mut force=ZERO_POINT;let mut moment=ZERO_POINT;
    let mut external=ZERO_POINT;let mut external_moment=ZERO_POINT;
    let constant=array(&inputs["forces"],"E_BINDING: original physical force-vector source is required")?;
    let varying=super::optional(inputs,"forceExpressions").map(|v|array(v,"E_TYPE: complete actual force equation vector")).transpose()?;
    if constant.len()!=path.previous.len()||varying.is_some_and(|v|v.len()!=constant.len()){
        return Err("E_BINDING: physical body wrench must use the complete recorded force pipeline".into());
    }
    let damping=real(&inputs["damping"])?;
    if damping<0.{return Err("E_TYPE: actual nonnegative declared linear phase damping".into());}
    let mut points=Vec::new();points.try_reserve_exact(masses.len())?;b.reserve(bytes(masses.len(),std::mem::size_of::<Point>())?)?;
    for node in masses{
        b.charge(64,c)?;
        let mut x=ZERO_POINT;let mut load=ZERO_POINT;let mut resultant=ZERO_POINT;
        for (axis,&i) in node.coordinates.iter().enumerate(){
            x[axis]=path.value(i,phase,false)?;
            load[axis]=path.acceleration(i,phase)?.mul(node.mass);
            resultant[axis]=exact(real(&constant[i])?);
            if let Some(varying)=varying{
                resultant[axis]=resultant[axis].add(interval::evaluate(&varying[i],state,program,b,c)?);
            }
            if damping!=0.{resultant[axis]=resultant[axis].sub(path.value(i,phase,true)?.mul(node.mass).mul(exact(damping)));}
        }
        let from=sub(x,policy.reference);
        weighted=add(weighted,scale(from,node.mass));
        force=add(force,load);moment=add(moment,cross(from,load));
        external=add(external,resultant);external_moment=add(external_moment,cross(from,resultant));
        points.push(x);
    }
    Ok(Kinematics{centre:add(policy.reference,weighted.map(|v|v.div(total))),points,demand_force:force,demand_moment:moment,
        explicit_force:external,explicit_moment:external_moment})
}
fn audited_internal(masses:&[PointMass<'_>],positions:&[Point],row:&Value,dual:Range,state:&State<'_>,program:&Value,policy:&Policy,
    b:&mut Budget,c:&AtomicBool)->Result<Quality>{
    let mut force=ZERO_POINT;let mut moment=ZERO_POINT;
    for (node,&x) in masses.iter().zip(positions){
        b.charge(32,c)?;
        let mut local=ZERO_POINT;
        for (&i,f) in node.coordinates.iter().zip(&mut local){
            let (_,partial)=interval::evaluate_with_coordinate_partial(&row["expression"],state,i,program,b,c)?;
            *f=dual.mul(partial);
        }
        force=add(force,local);moment=add(moment,cross(sub(x,policy.reference),local));
    }
    Ok(target(force,policy.force).merge(target(moment,policy.moment)))
}
struct CellResult{
    state:Quality,count:usize,count_possible:usize,centre:Point,force_residual:Point,moment_residual:Point,support_force:Point,
    internal:Quality,law_records:Vec<Value>
}
#[allow(clippy::too_many_arguments)]
fn physical_cell(inputs:&Value,program:&Value,force:&Value,geometry_pairs:&[Value],supports:&[Option<Support<'_>>],
    masses:&[PointMass<'_>],total:Range,policy:&Policy,path:&Path<'_>,time:f64,phase:Range,b:&mut Budget,c:&AtomicBool)->Result<CellResult>{
    let coordinates=|i|path.value(i,phase,false);let velocity=|i|path.value(i,phase,true);
    let state=State{coordinate:&coordinates,velocity:&velocity,time:Some(exact(time).add(phase.mul(exact(path.dt))))};
    let body=body_wrench(masses,total,inputs,path,&state,phase,policy,program,b,c)?;
    let mut accepted=Quality::Bound;
    for (a,z) in body.centre.into_iter().zip(policy.target){accepted=accepted.merge(inside(a,z));}
    let mut support_force=ZERO_POINT;let mut support_moment=ZERO_POINT;let mut internal=Quality::Bound;
    let mut complete_force=true;
    let mut qualified=Vec::<Point>::new();let mut potential_supports=0usize;let mut evidence=Vec::new();
    let rows=array(&inputs["constraints"],"E_BINDING: original centroidal force laws")?;
    let dual=array(&force["dualCoefficientsNewtons"],"E_BINDING: actual independently observed per-constraint force vector")?;
    let seats=array(&force["actualFiniteLoadSupport"],"E_BINDING: independent finite support evidence for actual force interval")?;
    if dual.len()!=rows.len()||supports.len()!=rows.len(){return Err("E_BINDING: exact original centroidal force/control extent mismatch".into());}
    b.reserve(bytes(seats.len(),128)?)?;
    let mut finite=BTreeMap::new();
    for seat in seats{
        b.charge(16,c)?;
        if finite.insert(id(seat,"constraint")?,seat).is_some(){return Err("E_BINDING: actual force interval has overlapping finite seats".into());}
    }
    for ((row,support),coefficient) in rows.iter().zip(supports).zip(dual){
        b.charge(32,c)?;
        if coefficient.is_null(){
            // Indistinguishable generalized columns do not allocate
            // individual contact forces or their physical moments.
            complete_force=false;accepted=accepted.merge(Quality::Unresolved);continue;
        }
        let normal=interval_value(coefficient)?;
        if known_zero(normal){continue;}
        let Some(support)=support else{
            if row["kind"]!="equal"||!row["friction"].is_null(){complete_force=false;accepted=accepted.merge(Quality::Unresolved);continue;}
            internal=internal.merge(audited_internal(masses,&body.points,row,normal,&state,program,policy,b,c)?);
            continue;
        };
        let mut usable=false;
        let force_source=if let Some(seat)=finite.get(support.id){
            if check_finite_point(support,seat,geometry_pairs,phase,b,c)?&&
                !seat["normalLoadNewtons"].is_null(){
                let witnessed=interval_value(&seat["normalLoadNewtons"])?;
                usable=witnessed.low==normal.low&&witnessed.high==normal.high;
            }
            Some(*seat)
        }else{None};
        if !usable||normal.low<0.{complete_force=false;accepted=accepted.merge(Quality::Unresolved);continue;}
        let seat=force_source.ok_or("E_INVARIANT: jointly verified actual support seat")?;
        let source=&support.source["friction"];
        let point=point_of(support,&state,program,b,c)?;
        let mut actual_force=scale(vector_expr(&source["normalVector"],&state,program,b,c)?,normal);
        let mu=real(&source["coefficient"])?;
        if mu>0.{
            let Some(tangent)=seat["tangentLoadNewtons"].as_array().filter(|v|v.len()==2)
                else{complete_force=false;accepted=accepted.merge(Quality::Unresolved);continue;};
            let directions=array(&source["basisVectors"],"E_BINDING: observed original signed tangent material chart")?;
            if directions.len()!=2{return Err("E_BINDING: actual two physical tangent directions required".into());}
            for (direction,load) in directions.iter().zip(tangent){
                actual_force=add(actual_force,scale(vector_expr(direction,&state,program,b,c)?,interval_value(load)?));
            }
        }
        support_force=add(support_force,actual_force);
        support_moment=add(support_moment,cross(sub(point,policy.reference),actual_force));
        let upward=actual_force[policy.up].mul(exact(policy.sign));
        if normal.high>=policy.min_load&&(!upward.defined||upward.high>0.){potential_supports+=1;}
        b.charge(bytes(qualified.len(),64)?,c)?;
        let spatially_distinct=qualified.iter().all(|&previous|{
            let distance=sub(point,previous);
            let mut squared=ZERO;
            for (i,lane) in distance.into_iter().enumerate(){if i!=policy.up{squared=squared.add(lane.square());}}
            squared.defined&&squared.low>=policy.spread_squared
        });
        let active=normal.low>=policy.min_load&&upward.defined&&upward.low>0.&&spatially_distinct;
        if active{b.reserve(96)?;qualified.push(point);}
        b.reserve(2048)?;
        evidence.push(json!({"constraint":support.id,"actualTriangles":seat["actualTriangles"],
            "worldMaterialPointMetres":box_value(point),"forceNewtons":box_value(actual_force),
            "normalLoadNewtons":[normal.low,normal.high],"independentUpwardAndDistinctSupport":active}));
    }
    accepted=accepted.merge(internal);
    let (force_residual,moment_residual)=if complete_force{
        let force=sub(sub(body.demand_force,body.explicit_force),support_force);
        let origin=sub(sub(body.demand_moment,body.explicit_moment),support_moment);
        (force,sub(origin,cross(sub(body.centre,policy.reference),force)))
    }else{
        let unknown=[Range::interval(f64::NEG_INFINITY,f64::INFINITY);3];(unknown,unknown)
    };
    accepted=accepted.merge(target(force_residual,policy.force)).merge(target(moment_residual,policy.moment));
    if qualified.len()<policy.min_count{
        // No invented support: some interval uncertainty may need a finer
        // cell; a definitely insufficient positive roster is a violation.
        accepted=accepted.merge(if potential_supports<policy.min_count&&accepted==Quality::Bound{Quality::Violating}
            else{Quality::Unresolved});
    }
    Ok(CellResult{state:accepted,count:qualified.len(),count_possible:potential_supports,centre:body.centre,
        force_residual,moment_residual,support_force,internal,law_records:evidence})
}

pub(super) fn observe(program:&Value,inputs:&Value,path:&Path<'_>,time:f64,
    geometry:Option<&Value>,forces:Option<&Value>,b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let active=&inputs["collisionGeometry"];
    let Some(source)=super::optional(active,SOURCE)else{return Ok(None);};
    if program["continuous"]["allowMeasuredCentroidalSupportControl"]!=true||
        program["continuous"]["forceBalance"]["schema"]!="asterion.native-affine-manifold-force-balance-policy/1"||
        program["continuous"]["forceBalance"]["requireFiniteLoadSupportWindows"]!=true||
        active["schema"]!="asterion.mechanical-collision-geometry/1"||active["frame"]!="world"||active["positionUnit"]!="m"||
        super::optional(inputs,"initialContactImpact").is_some()||super::optional(inputs,"discoverContactImpact").is_some(){
        return Err("E_SCOPE: native centroidal controls need signed independent finite support force, not a free COM or impact promise".into());
    }
    let policy=Policy::read(source)?;
    let control_evidence=array(&source["controlEvidence"],"E_UNIDENTIFIED: calibrated centroidal control tolerances")?;
    if control_evidence.is_empty(){return Err("E_UNIDENTIFIED: measured centroidal control cannot invent its force and moment error budget".into());}
    for value in control_evidence{b.charge(16,c)?;if value.as_str().is_none_or(str::is_empty){
        return Err("E_BINDING: original authority for centroidal limits".into());
    }}
    let prerequisites=geometry.zip(forces).filter(|(geometry,force)|geometry["schema"]=="asterion.mechanical-collision-verification/1"&&
        geometry["geometry"]==*active&&geometry["coverageComplete"]==true&&geometry["state"]=="proved"&&
        force["state"]=="proved"&&force["coverageComplete"]==true&&force["solverMultipliersUsed"]==false&&force["finiteSupportClockConstrained"]==true);
    let Some((geometry,forces))=prerequisites else{
        b.reserve(2048)?;
        return Ok(Some(json!({"schema":SCHEMA,"state":"unresolved","coverageComplete":false,
            "reason":"independently proved original finite collision and continuous force balance are prerequisites",
            "solverMultipliersUsed":false,"empiricalAcceptance":"pending"})));
    };
    let result=b.with_live_scope(|b|{
        let mapping=vertices(active,b,c)?;
        let (population,total_mass,coordinates,body)=masses(source,inputs,active,&mapping,path,&policy,b,c)?;
        let supports=support_rows(source,inputs,active,&body,&coordinates,program,&policy,b,c)?;
        let force_cells=array(&forces["intervals"],"E_INVARIANT: complete independent force cells")?;
        let constraint_ids=array(&forces["constraintIds"],"E_INVARIANT: original force dual order")?;
        let rows=array(&inputs["constraints"],"E_INVARIANT: actual native constraint roster")?;
        if constraint_ids.len()!=rows.len()||constraint_ids.iter().zip(rows).any(|(observed,row)|observed!=&row["id"]){
            return Err("E_BINDING: independently retained load order does not match actual original body constraints".into());
        }
        if force_cells.len()>policy.maximum_cells{
            b.reserve(2048)?;
            return Ok(json!({"schema":SCHEMA,"state":"unresolved","coverageComplete":false,
                "reason":"actual complete force partition exceeds signed centroidal control admission","solverMultipliersUsed":false,
                "empiricalAcceptance":"pending"}));
        }
        let geometry_pairs=array(&geometry["pairs"],"E_INVARIANT: complete independent original finite contact pair roster")?;
        let mut force_cursor=0.;let mut cursor=0.;let mut used=0usize;let mut retained=Vec::new();let mut overall=Quality::Bound;
        b.reserve(bytes(policy.maximum_depth+2,64)?)?;
        let mut work=Vec::new();work.try_reserve_exact(policy.maximum_depth+2)?;
        for load in force_cells{
            b.charge(48,c)?;
            let source_phase=interval_value(&load["parameter"])?;
            if source_phase.low!=force_cursor||source_phase.high<=source_phase.low||source_phase.high>1.||load["state"]!="proved"{
                return Err("E_BINDING: exact independent force cell partition has gaps or wrong authority".into());
            }
            work.push((source_phase.low,source_phase.high,0usize));
            while let Some((left,right,depth))=work.pop(){
                b.charge(96,c)?;
                let baseline=b.live_bytes;
                let retained_cell=(||->Result<Option<Value>>{
                    let result=if used<policy.maximum_cells{
                        used+=1;
                        Some(physical_cell(inputs,program,load,geometry_pairs,&supports,&population,total_mass,&policy,
                            path,time,Range::interval(left,right),b,c)?)
                    }else{None};
                    let state=result.as_ref().map_or(Quality::Unresolved,|v|v.state);
                    if state==Quality::Unresolved&&used<policy.maximum_cells&&depth<policy.maximum_depth&&right-left>policy.minimum_width{
                        let middle=left+(right-left)*0.5;
                        if middle>left&&middle<right{
                            work.push((middle,right,depth+1));work.push((left,middle,depth+1));
                            return Ok(None);
                        }
                    }
                    if left!=cursor{return Err("E_INVARIANT: centroidal control did not retain every time cell".into());}
                    cursor=right;overall=overall.merge(state);
                    b.reserve(4096)?;
                    let record=if let Some(result)=result{
                        json!({"parameter":[left,right],"state":state.text(),"forceSourceParameter":[source_phase.low,source_phase.high],
                            "centreOfMassWorldMetres":box_value(result.centre),"forceResidualNewtons":box_value(result.force_residual),
                            "centroidalMomentResidualNewtonMetres":box_value(result.moment_residual),
                            "independentlyAllocatedSupportForceNewtons":box_value(result.support_force),
                            "distinctPositiveSupportsProved":result.count,"possibleUpwardSupportCountUpper":result.count_possible,
                            "internalConstraintWrench":result.internal.text(),"supports":result.law_records})
                    }else{json!({"parameter":[left,right],"state":"unresolved","reason":"signed centroidal cell work exhausted"})};
                    Ok(Some(record))
                })();
                b.live_bytes=baseline;
                if let Some(record)=retained_cell?{
                    let extent=held(&record,b,c)?;b.reserve(extent.checked_add(128).ok_or("E_LIMIT: actual retained centroidal evidence")?)?;
                    retained.try_reserve(1)?;retained.push(record);
                }
            }
            force_cursor=source_phase.high;
        }
        if cursor!=1.||force_cursor!=1.{return Err("E_INVARIANT: full original centroidal motion clock was not evaluated".into());}
        b.reserve(bytes(population.len(),384)?.checked_add(4096).ok_or("E_LIMIT: original measured centroidal mass receipt")?)?;
        let evidence_bytes=held(&source["controlEvidence"],b,c)?;b.reserve(evidence_bytes)?;
        for point in &population{
            for item in point.evidence{let extent=held(item,b,c)?;b.reserve(extent.checked_add(64).ok_or("E_LIMIT: physical mass evidence receipt")?)?;}
        }
        let mut receipt=json!({"schema":SCHEMA,"state":overall.text(),"coverageComplete":true,"solverMultipliersUsed":false,
            "clockScope":"same full directed native pose and non-overlapping independent force partition",
            "massScope":"complete observed isotropic Cartesian body inertia; prescribed geometries are not mass",
            "massPoints":population.iter().map(|v|json!({"component":v.id.0,"vertex":v.id.1,"kineticMassKg":[v.mass.low,v.mass.high],
                "actualWorldCoordinates":v.coordinates,"parameterEvidence":v.evidence})).collect::<Vec<_>>(),
            "totalObservedMassKg":[total_mass.low,total_mass.high],"minimumDistinctActiveSupports":policy.min_count,
            "controlEvidence":control_evidence,"usedFootprintCentroid":false,"usedUserComDrivingForce":false,
            "pressureDistributionOrUnallocatedPatchMomentIdentified":false,"empiricalAcceptance":"pending"});
        receipt.as_object_mut().ok_or("E_INVARIANT: actual centroidal source observation object")?.insert("intervals".into(),Value::Array(retained));
        Ok(receipt)
    })?;
    let bytes=held(&result,b,c)?;b.reserve(bytes)?;Ok(Some(result))
}

#[cfg(test)]
mod future_centroidal {
    use super::*;
    fn fixture()->(Value,Value,Vec<f64>){
        let e=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let c=|value:f64|json!({"op":"constant","value":value});
        let q=|i:usize|json!({"op":"coordinate","index":i});
        let shift=e("mul",vec![c(1./4096.),json!({"op":"time"})]);
        let mut vertices=Vec::new();let mut triangles=Vec::new();let mut constraints=Vec::new();
        let mut physics=serde_json::Map::new();
        let mut bindings=Vec::new();let mut mass_sources=Vec::new();
        let start=json!({"numerator":0,"denominator":1});let end=json!({"numerator":1,"denominator":1});
        let mut windows=Vec::new();
        for (leg,support,base,idx) in [("left-foot","left-plate",0.,0),("right-foot","right-plate",4.,3)]{
            let body=[[q(idx),q(idx+1),q(idx+2)],[c(base+0.75),c(0.5),c(0.25)],[c(base+0.5),c(0.75),c(0.25)]];
            // The actual support deforms over the clock while its particular
            // signed material anchor remains fixed by opposing movements.
            let ground=[[c(base),c(0.),c(0.)],[e("add",vec![c(base+2.),shift.clone()]),c(0.),c(0.)],
                [e("sub",vec![c(base),shift.clone()]),c(2.),c(0.)]];
            for (name,positions) in [(leg,&body),(support,&ground)]{
                let offset=vertices.len();
                for (vertex,p) in positions.iter().enumerate(){
                    vertices.push(json!({"id":offset+vertex,"source":{"component":name,"vertex":vertex},"position":p}));
                }
                triangles.push(json!({"id":name,"source":{"component":name,"triangle":0},"vertices":[offset,offset+1,offset+2],"thickness":0.}));
                physics.insert(name.into(),json!({"domain":"surface","thickness":0.}));
            }
            for axis in 0..3{
                bindings.push(json!({"kind":"component","id":leg,"vertex":0,"axis":axis,"frame":"world","unit":"m"}));
            }
            mass_sources.push(json!({"component":leg,"vertex":0,"kilograms":1.,"parameterEvidence":["independent original foot inertia fixture"]}));
            let anchor=|triangle:&[[Value;3];3],w:[f64;3],k:usize|
                e("add",(0..3).map(|i|e("mul",vec![c(w[i]),triangle[i][k].clone()])).collect());
            let weights=[[1.,0.,0.],[0.5,0.25,0.25]];
            let delta=(0..3).map(|k|e("sub",vec![anchor(&body,weights[0],k),anchor(&ground,weights[1],k)])).collect::<Vec<_>>();
            let edge=|i:usize,k:usize|e("sub",vec![ground[i][k].clone(),ground[0][k].clone()]);
            let normal=(0..3).map(|k|{let a=(k+1)%3;let z=(k+2)%3;
                e("sub",vec![e("mul",vec![edge(1,a),edge(2,z)]),e("mul",vec![edge(1,z),edge(2,a)])])
            }).collect::<Vec<_>>();
            let extent=e("sqrt",vec![e("add",normal.iter().map(|s|e("mul",vec![s.clone(),s.clone()])).collect())]);
            let axis=normal.into_iter().map(|s|e("div",vec![s,extent.clone()])).collect::<Vec<_>>();
            let tangent=[[c(1.),c(0.),c(0.)],[c(0.),c(1.),c(0.)]];
            let project=|f:&[Value]|e("add",(0..3).map(|k|e("mul",vec![f[k].clone(),delta[k].clone()])).collect());
            constraints.push(json!({"id":leg,"kind":"nonnegative","unit":"m","compliance":0.,"residualScale":1.,
                "expression":e("add",vec![project(&axis),c(0.)]),"friction":{"coefficient":0.,"unit":"m","compliance":0.,
                    "residualScale":1.,"multiplierScale":1.,"basis":"orthonormal-material-displacement","frame":"observed-original-foot",
                    "normalVector":axis,"relativeDisplacement":delta,"normalOffset":c(0.),"basisVectors":tangent,
                    "expressions":[project(&tangent[0]),project(&tangent[1])],
                    "geometryBinding":{"frame":"world","units":"m","normal":"oriented-second-face",
                        "first":{"component":leg,"triangle":0},"second":{"component":support,"triangle":0},
                        "anchors":{"first":{"component":leg,"triangle":0,"barycentric":weights[0]},
                            "second":{"component":support,"triangle":0,"barycentric":weights[1]}}}}}));
            windows.push(json!({"constraint":leg,"startClock":start,"endClock":end}));
        }
        let torso=[[q(6),q(7),q(8)],[c(2.625),c(0.5),c(1.)],[c(2.5),c(0.625),c(1.)]];
        let offset=vertices.len();
        for (vertex,p) in torso.iter().enumerate(){
            vertices.push(json!({"id":offset+vertex,"source":{"component":"torso","vertex":vertex},"position":p}));
        }
        triangles.push(json!({"id":"torso","source":{"component":"torso","triangle":0},"vertices":[offset,offset+1,offset+2],"thickness":0.}));
        physics.insert("torso".into(),json!({"domain":"surface","thickness":0.}));
        for axis in 0..3{bindings.push(json!({"kind":"component","id":"torso","vertex":0,"axis":axis,"frame":"world","unit":"m"}));}
        mass_sources.push(json!({"component":"torso","vertex":0,"kilograms":2.,"parameterEvidence":["independent original torso inertia fixture"]}));
        // A real internal vertical transfer carries the torso's asymmetric
        // external weight to both finite foot points without net wrench.
        constraints.push(json!({"id":"torso-kinetic-link","kind":"equal","unit":"m","compliance":0.,"residualScale":1.,
            "expression":e("sub",vec![e("sub",vec![q(8),e("mul",vec![c(0.5),e("add",vec![q(2),q(5)])])]),c(1.)])}));
        let geometry=json!({"schema":"asterion.mechanical-collision-geometry/1","frame":"world","positionUnit":"m",
            "vertices":vertices,"triangles":triangles,"sourceBindings":bindings,"surfacePhysics":physics,
            "centroidalSupportControl":{"schema":SCHEMA,"massPoints":mass_sources,"supportConstraints":["left-foot","right-foot"],
                "centreOfMassWorldCorridorMetres":[[2.49,2.51],[0.49,0.51],[0.49,0.51]],"momentReferenceWorldMetres":[2.5,0.5,0.5],
                "upWorldAxis":2,"upSign":1,"minimumDistinctActiveSupports":2,"minimumNormalForcePerSupportNewtons":0.5,
                "minimumHorizontalSupportSeparationMetres":3.,"maximumForceResidualNewtons":0.05,
                "maximumMomentResidualNewtonMetres":0.09,"maximumRelativeMassMismatch":1e-8,
                "maximumCells":128,"maximumDepth":12,"minimumParameterWidth":1e-6,
                "controlEvidence":["original force/torque calibration and signed COM corridor fixture"]}});
        let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"constrained-step",
            "maximumIterations":64,"residualTolerance":1e-8,"warmStart":false,"frictionSolve":{"basisTolerance":0.015},
            "maximumExpressionNodes":8192,"maximumExpressionDepth":40,
            "continuous":{"maximumIntervals":128,"maximumDepth":12,"minimumParameterWidth":1e-6,"scaledTolerance":1e-8,
                "allowMeasuredCentroidalSupportControl":true,
                "forceBalance":{"schema":"asterion.native-affine-manifold-force-balance-policy/1","requireFiniteLoadSupportWindows":true,
                    "absoluteToleranceNewtons":0.05,"maximumCoordinates":9,"maximumConstraints":3}},
            "collision":{"maximumVertices":15,"maximumTriangles":5,"maximumPairs":10,"maximumCoverageCells":32,"leafTriangles":2,
                "maximumIntervals":64,"maximumDepth":10,"minimumParameterWidth":1e-6,"allowBoundSurfaceContact":true,"contactLawWindows":windows}});
        let clock=json!({"start":start,"end":end,"units":"s"});
        let inputs=json!({"time":0.,"dt":1.,"clock":clock,"damping":0.,"trajectory":{"interpolation":"linear"},
            "coordinateUnits":vec!["m";9],"forceUnits":vec!["N";9],"forces":[0.,0.,-1.,0.,0.,-2.,0.,0.,-4.],
            "inverseMass":{"diagonal":[1.,1.,1.,1.,1.,1.,0.5,0.5,0.5]},"collisionGeometry":geometry,"constraints":constraints});
        (program,inputs,vec![0.5,0.5,0.,4.5,0.5,0.,2.5,0.5,1.])
    }

    #[test]
    fn three_masses_transfer_real_torso_load_to_two_independently_observed_moving_supports()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let (program,mut inputs,q)=fixture();let v=vec![0.;q.len()];
        let observe=super::super::continuous::verify;
        let actual=observe(&program,&inputs,&q,&v,&q,&v,&mut b,&cancel)?;
        let support=&actual["centroidalSupportControl"];
        assert_eq!(support["state"],"proved");
        assert_eq!(support["solverMultipliersUsed"],false);
        assert_eq!(support["usedFootprintCentroid"],false);
        assert_eq!(support["massPoints"].as_array().unwrap().len(),3);
        for row in support["intervals"].as_array().unwrap(){
            assert_eq!(row["distinctPositiveSupportsProved"],2);
            assert_eq!(row["internalConstraintWrench"],"proved");
            for (observed,ideal) in row["supports"].as_array().unwrap().iter().zip([3.,4.]){
                let normal=interval_value(&observed["normalLoadNewtons"])?;
                assert!(normal.low<=ideal&&ideal<=normal.high);
            }
        }
        inputs["collisionGeometry"][SOURCE]["centreOfMassWorldCorridorMetres"][0]=json!([0.25,0.75]);
        let wrong=observe(&program,&inputs,&q,&v,&q,&v,&mut b,&cancel)?;
        assert_eq!(wrong["centroidalSupportControl"]["state"],"violating");
        inputs["collisionGeometry"][SOURCE]["massPoints"][2]["kilograms"]=json!(3.);
        assert!(observe(&program,&inputs,&q,&v,&q,&v,&mut b,&cancel).is_err());
        Ok(())
    }

    #[test]
    fn unallocated_patch_load_cannot_be_used_to_claim_a_centre_of_pressure()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<28,1<<31);
        let (program,inputs,q)=fixture();let v=vec![0.;q.len()];
        let path=Path{previous:&q,current:&q,previous_velocity:&v,current_velocity:&v,dt:1.,cubic:false};
        let actual=super::super::continuous::verify(&program,&inputs,&q,&v,&q,&v,&mut b,&cancel)?;
        let mut fake=actual["continuousManifoldForceBalance"].clone();
        let cell=&mut fake["intervals"][0];
        cell["actualFiniteLoadSupport"][0]["kind"]=json!("exact-moving-open-patch-with-uniform-normal-covector");
        let rejected=observe(&program,&inputs,&path,0.,Some(&actual["geometry"]),Some(&fake),&mut b,&cancel)?.unwrap();
        assert_eq!(rejected["state"],"unresolved");
        assert_eq!(rejected["usedFootprintCentroid"],false);
        Ok(())
    }
}
