//! Maximum-dissipation disk projection in an actual declared tangent basis.
//! The file supplies both tangent equations, the coefficient, compliance and
//! units/scales; this kernel owns no contact point, normal or material law.
use super::{bytes,expression,metric,real,size,Budget,Result};
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

pub(super) struct Update{pub gradients:[Vec<(usize,f64)>;2],pub directions:[Vec<(usize,f64)>;2],pub delta:[f64;2],pub multipliers:[f64;2]}
#[derive(Clone,Copy)]pub(super) struct Residual{pub stationarity:f64,pub complementarity:f64,pub cone_violation:f64,pub maximum:f64,pub radius:f64,pub multiplier:[f64;2],pub basis_residual:f64}
impl Update{pub fn bytes(&self)->Result<u64>{let mut amount=0u64;for vector in self.gradients.iter().chain(&self.directions){amount=amount.checked_add(bytes(vector.capacity(),std::mem::size_of::<(usize,f64)>())?).ok_or("E_LIMIT: actual friction update retention")?;}Ok(amount)}}
pub(super) fn sparse_dot(a:&[(usize,f64)],z:&[(usize,f64)],b:&mut Budget,c:&AtomicBool)->Result<f64>{let(mut first,mut second)=(0,0);let mut sum=0.;
    while first<a.len()&&second<z.len(){b.charge(1,c)?;if a[first].0<z[second].0{first+=1;}else if z[second].0<a[first].0{second+=1;}else{sum+=a[first].1*z[second].1;first+=1;second+=1;if !sum.is_finite(){return Err("E_NUMERIC: actual tangent-metric pairing".into());}}}Ok(sum)}
fn norm(value:[f64;2])->f64{libm::hypot(value[0],value[1])}
fn same(a:&Value,z:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{let extent=super::held(a,b,c)?.checked_add(super::held(z,b,c)?).ok_or("E_LIMIT: actual friction equation binding")?;b.charge(extent/16+1,c)?;Ok(a==z)}
fn dot_binding(value:&Value,basis:&[Value],displacement:&[Value],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if value["op"]!="add"{return Ok(false);}let Some(args)=value["args"].as_array().filter(|v|v.len()==3)else{return Ok(false);};
    for axis in 0..3{b.charge(1,c)?;if args[axis]["op"]!="mul"{return Ok(false);}let Some(pair)=args[axis]["args"].as_array().filter(|v|v.len()==2)else{return Ok(false);};
        if !same(&pair[0],&basis[axis],b,c)?||!same(&pair[1],&displacement[axis],b,c)?{return Ok(false);}}
    Ok(true)
}
pub(super) fn basis(source:&Value,normal:&Value,state:expression::State<'_>,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<f64>{
    // The full displacement and basis are actual source terms, not a string
    // claiming orthogonality. Binding the equations to them prevents a normal
    // or tangent expression from being silently substituted in the solve.
    let vectors=source["basisVectors"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual two material tangent vectors")?;
    let normal_vector=source["normalVector"].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual material contact normal")?;
    let displacement=source["relativeDisplacement"].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual anchored relative contact displacement")?;
    if source.get("frame").is_none_or(|v|v.as_str().is_none_or(str::is_empty)&&v.as_object().is_none_or(serde_json::Map::is_empty)){
        return Err("E_UNITS: actual contact material frame declaration".into());}
    let tolerance=real(&program["frictionSolve"]["basisTolerance"])?;if tolerance<0.||tolerance>=1.{return Err("E_TYPE: actual tangent-frame verification tolerance".into());}
    let equations=source["expressions"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual tangent displacement equations")?;
    let mut actual=[[0.;3];3];
    for row in 0..3{let vector=if row==2{normal_vector.as_slice()}else{vectors[row].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual tangent-vector extent")?.as_slice()};
        if row<2&&!dot_binding(&equations[row],vector,displacement,b,c)?{return Err("E_BINDING: tangent equation is not its declared material displacement projection".into());}
        for axis in 0..3{actual[row][axis]=expression::scalar(&vector[axis],state,program,b,c)?;}}
    let normal_equation=&normal["expression"];let terms=normal_equation["args"].as_array().filter(|v|v.len()==2).ok_or("E_BINDING: actual normal gap must retain its displacement projection and offset")?;
    if normal_equation["op"]!="add"||!dot_binding(&terms[0],normal_vector,displacement,b,c)?||!same(&terms[1],&source["normalOffset"],b,c)?{
        return Err("E_BINDING: actual normal equation and friction contact displacement disagree".into());}
    let mut maximum=0f64;for row in 0..3{for column in 0..3{b.charge(8,c)?;let value=super::dot(&actual[row],&actual[column])?;maximum=maximum.max((value-if row==column{1.}else{0.}).abs());}}
    let cross=[actual[0][1]*actual[1][2]-actual[0][2]*actual[1][1],actual[0][2]*actual[1][0]-actual[0][0]*actual[1][2],actual[0][0]*actual[1][1]-actual[0][1]*actual[1][0]];
    b.charge(24,c)?;maximum=maximum.max((super::dot(&cross,&actual[2])?-1.).abs());
    if !maximum.is_finite()||maximum>tolerance{return Err("E_UNACCEPTED: actual contact basis is outside its declared orthonormal proper-frame tolerance".into());}Ok(maximum)
}
pub(super) fn uses_incremental_transport(source:&Value)->bool{
    source["frame"]["schema"]=="asterion.native-prescribed-incremental-friction-frame/1"
}

pub(in crate::owned_mechanics) fn dependencies(e:&Value,limits:[usize;2],depth:usize,nodes:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<u8>{
    b.charge(8,c)?;
    *nodes=nodes.checked_add(1).ok_or("E_LIMIT: actual material frame expression extent")?;
    if depth>limits[0]||*nodes>limits[1]{return Err("E_LIMIT: actual material frame expression scope".into());}
    match e["op"].as_str(){
        Some("coordinate")=>return Ok(1),
        Some("velocity")=>return Ok(2),
        Some("time")=>return Ok(4),
        _=>{}
    }
    let mut dependency=0;
    if let Some(args)=e["args"].as_array(){
        for value in args{dependency|=dependencies(value,limits,depth+1,nodes,b,c)?;}
    }
    Ok(dependency)
}

pub(super) fn admit_incremental_transport(constraint:&Value,source:&Value,geometry:&Value,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if let Some(chart)=super::cartesian_face_slide::chart(source)?{
        let allowed=if chart.solved_spatial_body(){program["frictionSolve"]["allowSolvedIndependentSpatialBodyFaceTransport"]==true}
            else if chart.solved_rotor(){program["frictionSolve"]["allowSolvedOffPivotRotorFaceTransport"]==true}
            else if chart.body_local_rotor_axis.is_some(){program["frictionSolve"]["allowOffPivotRotorFaceTransport"]==true}
            else if chart.independent_body(){program["frictionSolve"]["allowIndependentRotatingFaceTransport"]==true}
            else if chart.material_carrier(){program["frictionSolve"]["allowCoRotatingFaceTransport"]==true}
            else if chart.direction.is_some(){program["frictionSolve"]["allowMovingFixedNormalFaceTransport"]==true}
            else{program["frictionSolve"]["allowMovingCartesianFaceTransport"]==true};
        if !allowed||program["warmStart"]==true||
            program["continuous"]["forceBalance"]["requireFiniteLoadSupportWindows"]!=true||
            !independently_admits_boundary(constraint,geometry,b,c)?{
            return Err("E_SCOPE: changing finite fixed-normal body point requires signed support clocks and no warm-started tangent state".into());
        }
        let feature=super::cartesian_face_slide::Feature::read(source)?.ok_or("E_BINDING: actual signed moving body-face transport")?;
        feature.admit_fixed_tangents(source,program,b,c)?;
        return Ok(());
    }
    if super::deforming_edge_transport::uses(source){
        if program["frictionSolve"]["allowDeformingEdgeMaterialTransport"]!=true||program["warmStart"]==true||
            program["continuous"]["forceBalance"]["requireFiniteLoadSupportWindows"]!=true||
            !uses_deforming_edge_normal(constraint)||
            !independently_admits_sustained_boundary(constraint,geometry,&program["collision"],b,c)?{
            return Err("E_SCOPE: actual deforming crossed-edge friction needs signed finite load and cannot warm-start tangent multipliers".into());
        }
        return Ok(());
    }
    if !uses_incremental_transport(source){return Ok(());}
    let frame=&source["frame"];
    let actual_binding=if uses_edge_cross_binding(constraint){
        program["continuous"]["forceBalance"]["requireFiniteLoadSupportWindows"]==true&&
            independently_admits_sustained_boundary(constraint,geometry,&program["collision"],b,c)?
    }else{independently_admits_boundary(constraint,geometry,b,c)?};
    if program["frictionSolve"]["allowPrescribedIncrementalTransport"]!=true||program["warmStart"]==true||
        frame["transport"]!="project-actual-world-anchor-increment-into-prescribed-tangent"||
        frame["id"].as_str().is_none_or(str::is_empty)||!actual_binding{
        return Err("E_SCOPE: incremental transport needs the actual enrolled pair, signed prescribed frame and non-warm-started tangent impulses".into());
    }
    let limits=[size(&program["maximumExpressionDepth"])?,size(&program["maximumExpressionNodes"])?];
    let basis=source["basisVectors"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual prescribed tangent vectors")?;
    for vector in basis{
        let entries=vector.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual prescribed tangent extent")?;
        for expression in entries{
            let mut nodes=0;
            if dependencies(expression,limits,0,&mut nodes,b,c)?&3!=0{
                return Err("E_SCOPE: incremental tangent basis must remain prescribed during the native local projection".into());
            }
        }
    }
    let coordinates=source["relativeDisplacement"].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual material increment terms")?;
    for expression in coordinates{
        let mut nodes=0;
        if dependencies(expression,limits,0,&mut nodes,b,c)?&2!=0{
            return Err("E_SCOPE: first-hit signed world anchor coordinates cannot use velocity as a position".into());
        }
    }
    Ok(())
}

/// Use the actual difference of world anchor states from both sides of
/// the physical step, not the absolute coordinates in a rotating gauge.
/// Only the current world-anchor Jacobian is projected into the
/// prescribed tangent direction for virtual work.
fn incremental_row(source:&Value,row:usize,state:expression::State<'_>,start:expression::State<'_>,with_gradient:bool,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<(f64,Vec<(usize,f64)>)>{
    let tangent=&source["basisVectors"][row];
    let displacement=&source["relativeDisplacement"];
    if start.time.is_none()||state.time.is_none(){return Err("E_CLOCK: actual start and end times for material friction increment".into());}
    let result=b.with_live_scope(|b|->Result<_>{
        let mut value=0.;let mut covector=std::collections::BTreeMap::<usize,f64>::new();
        for dim in 0..3{
            b.charge(32,c)?;
            let axis=expression::scalar(&tangent[dim],state,program,b,c)?;
            let origin=expression::scalar(&displacement[dim],start,program,b,c)?;
            if with_gradient{
                let (end,rows)=expression::position_gradient(&displacement[dim],state,0.,program,b,c)?;
                value+=axis*(end-origin);
                for (index,gradient) in rows{
                    b.charge(16,c)?;
                    if !covector.contains_key(&index){b.reserve(128)?;}
                    *covector.entry(index).or_default()+=axis*gradient;
                }
            }else{
                value+=axis*(expression::scalar(&displacement[dim],state,program,b,c)?-origin);
            }
        }
        let rows=covector.into_iter().filter(|(_,v)|*v!=0.).collect::<Vec<_>>();
        if !value.is_finite()||rows.iter().any(|(_,v)|!v.is_finite()){
            return Err("E_NUMERIC: actual world-anchor friction increment and virtual work".into());
        }
        b.reserve(bytes(rows.capacity(),std::mem::size_of::<(usize,f64)>())?)?;
        Ok((value,rows))
    })?;
    b.reserve(bytes(result.1.capacity(),std::mem::size_of::<(usize,f64)>())?)?;
    Ok(result)
}

pub(super) fn solve_disk_linear_system(matrix:[f64;3],right:[f64;2],shift:f64,pivot:f64)->Result<Option<[f64;2]>>{
    let a=matrix[0]+shift;let d=matrix[2]+shift;let scale=a.abs().max(d.abs()).max(matrix[1].abs());if !scale.is_finite(){return Err("E_NUMERIC: actual friction shifted metric overflow".into());}if scale==0.{return Ok(None);}
    let aa=a/scale;let zz=matrix[1]/scale;let dd=d/scale;let determinant=aa*dd-zz*zz;
    if determinant<=pivot||!determinant.is_finite(){return Ok(None);}let right=[right[0]/scale,right[1]/scale];
    let result=[(dd*right[0]-zz*right[1])/determinant,(aa*right[1]-zz*right[0])/determinant];
    if result.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual bounded friction solution".into());}Ok(Some(result))
}
fn data<'a>(source:&'a Value,normal:&Value,dt:f64)->Result<(&'a[Value],f64,f64,f64,f64)>{
    if normal["kind"]!="nonnegative"{return Err("E_TYPE: friction requires its actual unilateral normal equation".into());}
    if source["basis"]!="orthonormal-material-displacement"||source["unit"].as_str().filter(|v|!v.is_empty()).is_none()||source["unit"]!=normal["unit"]{
        return Err("E_UNITS: actual tangent displacement basis must share its declared normal length unit".into());}
    let expressions=source["expressions"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual two-component tangent displacement law")?;
    let coefficient=real(&source["coefficient"])?;let compliance=real(&source["compliance"])?;let scale=real(&source["residualScale"])?;let multiplier_scale=real(&source["multiplierScale"])?;
    let alpha=compliance/(dt*dt);if coefficient<0.||compliance<0.||scale<=0.||multiplier_scale<=0.||!alpha.is_finite(){return Err("E_TYPE: actual friction coefficient/compliance/residual units".into());}
    Ok((expressions,coefficient,alpha,scale,multiplier_scale))
}
pub(super) fn project(source:&Value,normal:&Value,normal_multiplier:f64,old:[f64;2],state:expression::State<'_>,start:expression::State<'_>,edge:Option<super::deforming_edge_transport::EdgeMaterial<'_>>,
    mass:&metric::Metric,dt:f64,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Update>{
    let(expressions,coefficient,alpha,_,_)=data(source,normal,dt)?;basis(source,normal,state,program,b,c)?;let radius=coefficient*normal_multiplier;
    if radius<0.||!radius.is_finite()||old.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual Coulomb cone radius or retained multiplier".into());}
    let feature=super::cartesian_face_slide::Feature::read(source)?;
    let row=|i,b:&mut Budget|if let Some(feature)=feature{
        if radius==0.&&old==[0.;2]{Ok((0.,Vec::new()))}
        else{feature.incremental(i,state,start,true,program,b,c)}
    }else if let Some(edge)=edge{
        if radius==0.&&old==[0.;2]{Ok((0.,Vec::new()))}
        else{edge.incremental(source["basisVectors"][i].as_array().ok_or("E_BINDING: actual edge tangent vector")?,
            state,start,true,program,b,c)}
    }else if uses_incremental_transport(source){
        incremental_row(source,i,state,start,true,program,b,c)
    }else{expression::position_gradient(&expressions[i],state,1./dt,program,b,c)};
    let (a,g0)=row(0,b)?;let(z,g1)=row(1,b)?;
    let(w0,d0)=mass.direction(&g0,b,c)?;let(w1,d1)=mass.direction(&g1,b,c)?;let cross0=sparse_dot(&g0,&d1,b,c)?;let cross1=sparse_dot(&g1,&d0,b,c)?;
    // Both pairings are retained in a symmetric numerical metric; final KKT
    // residuals are re-evaluated from the actual corrected state below.
    let cross=cross0*0.5+cross1*0.5;let matrix=[w0+alpha,cross,w1+alpha];
    if matrix.iter().any(|v|!v.is_finite())||w0<0.||w1<0.{return Err("E_NUMERIC: actual tangent metric is outside its finite positive domain".into());}
    let right=[w0*old[0]+cross*old[1]-a,cross*old[0]+w1*old[1]-z];if right.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual tangent right-hand side".into());}
    let policy=&program["frictionSolve"];let pivot=real(&policy["pivotTolerance"])?;let iterations=size(&policy["maximumIterations"])?;let tolerance=real(&policy["multiplierTolerance"])?;
    if pivot<=0.||pivot>=1.||iterations==0||tolerance<=0.{return Err("E_TYPE: actual friction solve admission and numerical policy".into());}
    let mut next=[0.;2];
    if radius>0.&&norm(right)>0.{
        // For an uncoupled single active tangent component the exact
        // linear objective's disk solution is a scalar clamp, including
        // at saturation. A shifted 2x2 search would leave a binary64
        // creep residual and unnecessarily move a constant-slip path.
        if matrix[1]==0.&&matrix[0]>0.&&right[1]==0.{
            next[0]=(right[0]/matrix[0]).clamp(-radius,radius);
        }else if matrix[1]==0.&&matrix[2]>0.&&right[0]==0.{
            next[1]=(right[1]/matrix[2]).clamp(-radius,radius);
        }else if let Some(unconstrained)=solve_disk_linear_system(matrix,right,0.,pivot)?{
            if norm(unconstrained)<=radius{next=unconstrained;}
        }
        if next==[0.;2]{
            let mut high=norm(right)/radius;if !high.is_finite()||high<=0.{return Err("E_NUMERIC: representable actual friction cone shift".into());}let mut upper=None;
            for _ in 0..iterations{b.charge(32,c)?;if let Some(value)=solve_disk_linear_system(matrix,right,high,pivot)?{if norm(value)<=radius{upper=Some(value);break;}}high*=2.;if !high.is_finite(){break;}}
            next=upper.ok_or("E_NUMERIC: actual friction disk bracket could not be established within its policy")?;let mut low=0.;
            for _ in 0..iterations{b.charge(32,c)?;let middle=low+(high-low)*0.5;if middle<=low||middle>=high{break;}
                match solve_disk_linear_system(matrix,right,middle,pivot)?{Some(value) if norm(value)<=radius=>{high=middle;next=value;},_=>low=middle,}
                if (radius-norm(next)).abs()<=tolerance*radius{break;}
            }
        }
    }
    let delta=[next[0]-old[0],next[1]-old[1]];if delta.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual friction increment".into());}
    Ok(Update{gradients:[g0,g1],directions:[d0,d1],delta,multipliers:next})
}
pub(super) fn residual(source:&Value,normal:&Value,normal_multiplier:f64,multiplier:[f64;2],state:expression::State<'_>,start:expression::State<'_>,edge:Option<super::deforming_edge_transport::EdgeMaterial<'_>>,
    dt:f64,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Residual>{
    let(expressions,coefficient,alpha,scale,multiplier_scale)=data(source,normal,dt)?;let basis_residual=basis(source,normal,state,program,b,c)?;let radius=coefficient*normal_multiplier;let magnitude=norm(multiplier);
    if !radius.is_finite()||!magnitude.is_finite()||radius<0.{return Err("E_NUMERIC: actual friction verification extent".into());}
    let feature=super::cartesian_face_slide::Feature::read(source)?;
    let row=|i,b:&mut Budget|if let Some(feature)=feature{
        if radius==0.&&multiplier==[0.;2]{Ok(0.)}
        else{Ok(feature.incremental(i,state,start,false,program,b,c)?.0)}
    }else if let Some(edge)=edge{
        if radius==0.&&multiplier==[0.;2]{Ok(0.)}
        else{Ok(edge.incremental(source["basisVectors"][i].as_array().ok_or("E_BINDING: actual edge tangent vector")?,
            state,start,false,program,b,c)?.0)}
    }else if uses_incremental_transport(source){
        Ok(incremental_row(source,i,state,start,false,program,b,c)?.0)
    }else{expression::scalar(&expressions[i],state,program,b,c)};
    let actual=[row(0,b)?+alpha*multiplier[0],row(1,b)?+alpha*multiplier[1]];
    b.charge(32,c)?;let cone_violation=(magnitude-radius).max(0.)/multiplier_scale;
    let(stationarity,complementarity)=if radius==0.{(0.,0.)}else{
        let eta=if magnitude>0.{(-(actual[0]*(multiplier[0]/magnitude)+actual[1]*(multiplier[1]/magnitude))/magnitude).max(0.)}else{0.};
        (norm([actual[0]+eta*multiplier[0],actual[1]+eta*multiplier[1]])/scale,eta*(radius-magnitude).abs()/scale)
    };
    let maximum=stationarity.max(complementarity).max(cone_violation);if [maximum,stationarity,complementarity,cone_violation].iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: actual friction KKT residual".into());}
    Ok(Residual{stationarity,complementarity,cone_violation,maximum,radius,multiplier,basis_residual})
}

fn term(op:&str,args:Vec<Value>,b:&mut Budget,c:&AtomicBool)->Result<Value>{b.charge(args.len()as u64+1,c)?;b.reserve(768)?;
    let mut value=serde_json::Map::new();value.insert("op".into(),Value::String(op.into()));value.insert("args".into(),Value::Array(args));Ok(Value::Object(value))}
fn scalar(value:f64,b:&mut Budget)->Result<Value>{b.reserve(512)?;Ok(json!({"op":"constant","value":value}))}
fn dot_term(first:&[Value],second:&[Value],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.reserve(bytes(3,std::mem::size_of::<Value>())?)?;let mut terms=Vec::new();terms.try_reserve_exact(3)?;
    for axis in 0..3{let a=super::copy(&first[axis],b,c)?;let z=super::copy(&second[axis],b,c)?;terms.push(term("mul",vec![a,z],b,c)?);}term("add",terms,b,c)
}
/// Retain the source correlations when independent scalar intervals
/// cannot close an authored frame's Gram entry. Each borrowed basis
/// scalar has already passed the caller's signed source interval limits.
pub(super) fn correlated_frame_gram(first:&[Value],second:&[Value],state:&super::interval::State<'_>,
    program:&Value,b:&mut Budget,c:&AtomicBool)->Result<super::interval::Range>{
    b.with_live_scope(|b|{
        let node_limit=size(&program["maximumExpressionNodes"])?.checked_mul(6).and_then(|v|v.checked_add(4))
            .ok_or("E_LIMIT: generated cell Gram expression extent")?;
        let depth_limit=size(&program["maximumExpressionDepth"])?.checked_add(2)
            .ok_or("E_LIMIT: generated cell Gram expression depth")?;
        let expression=dot_term(first,second,b,c)?;
        let mut extent=0;frame_expression_extent(&expression,0,&mut extent,[node_limit,depth_limit],b,c)?;
        b.reserve(4096)?;
        let evaluation=json!({"maximumExpressionNodes":extent,"maximumExpressionDepth":depth_limit});
        super::interval::evaluate(&expression,state,&evaluation,b,c)
    })
}
struct Anchor<'a>{corners:[&'a [Value];3],weights:&'a [Value],face:&'a Value}
fn authority_anchor<'a>(geometry:&'a Value,scope:&'a Value,anchor:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<Anchor<'a>>{
    if scope["component"]!=anchor["component"]||scope["triangle"]!=anchor["triangle"]{
        return Err("E_BINDING: author contact location and bound triangle identity differ".into());
    }
    let faces=geometry["triangles"].as_array().ok_or("E_TYPE: actual independent contact triangles")?;
    let points=geometry["vertices"].as_array().ok_or("E_TYPE: actual independent contact vertices")?;
    let mut matched=None;
    for face in faces{
        b.charge(1,c)?;
        if same(&face["source"],scope,b,c)?{
            if matched.replace(face).is_some(){return Err("E_BINDING: ambiguous actual contact triangle".into());}
        }
    }
    let face=matched.ok_or("E_BINDING: actual declared contact triangle not present")?;
    let indices=face["vertices"].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual contact triangle incidence")?;
    let mut corners=[&[][..];3];
    for i in 0..3{
        corners[i]=points.get(size(&indices[i])?).ok_or("E_BINDING: actual contact vertex")?["position"]
            .as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual contact coordinate expressions")?;
    }
    let weights=anchor["barycentric"].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual contact barycentric weights")?;
    let mut total=0.;
    for weight in weights{let v=real(weight)?;if v<0.{return Err("E_BINDING: negative contact weights".into());}total+=v;}
    if (total-1.).abs()>1e-12{return Err("E_BINDING: actual contact weights do not form a point on the triangle".into());}
    Ok(Anchor{corners,weights,face})
}
fn operation<'a>(v:&'a Value,op:&str,n:usize)->Result<&'a [Value]>{
    if v["op"]!=op{return Err("E_BINDING: actual geometric contact has different expression structure".into());}
    Ok(v["args"].as_array().filter(|v|v.len()==n).ok_or("E_BINDING: actual geometric contact expression arity")?)
}
fn anchor_point(point:&Value,axis:usize,anchor:&Anchor<'_>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let terms=operation(point,"add",3)?;
    for (i,t) in terms.iter().enumerate(){
        let factors=operation(t,"mul",2)?;
        if factors[0]["op"]!="constant"||real(&factors[0]["value"])?!=real(&anchor.weights[i])?||
            !same(&factors[1],&anchor.corners[i][axis],b,c)?{
            return Err("E_BINDING: actual contact point does not use its signed triangle vertices".into());
        }
    }
    Ok(())
}
fn geometric_cross(value:&Value,axis:usize,anchor:&Anchor<'_>,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let members=operation(value,"sub",2)?;
    let j=(axis+1)%3;let k=(axis+2)%3;
    for (member,x,z) in [(&members[0],j,k),(&members[1],k,j)]{
        let product=operation(member,"mul",2)?;
        let first=operation(&product[0],"sub",2)?;let second=operation(&product[1],"sub",2)?;
        if !same(&first[0],&anchor.corners[1][x],b,c)?||!same(&first[1],&anchor.corners[0][x],b,c)?||
            !same(&second[0],&anchor.corners[2][z],b,c)?||!same(&second[1],&anchor.corners[0][z],b,c)?{
            return Err("E_BINDING: actual contact normal does not follow the oriented second triangle".into());
        }
    }
    Ok(())
}
fn verify_bound_geometry(law:&Value,geometry:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let Some(binding)=super::optional(law,"geometryBinding")else{return Ok(false);};
    if geometry["schema"]!="asterion.mechanical-collision-geometry/1"||geometry["frame"]!="world"||geometry["positionUnit"]!="m"||
        binding["frame"]!="world"||binding["units"]!="m"||
        binding["normal"]!="oriented-second-face"&&binding["normal"]!=super::edge_impact_binding::MOVING_EDGE_NORMAL{
        return Err("E_BINDING: actual geometry-scoped friction needs the world metre triangle universe".into());
    }
    let a=authority_anchor(geometry,&binding["first"],&binding["anchors"]["first"],b,c)?;
    let z=authority_anchor(geometry,&binding["second"],&binding["anchors"]["second"],b,c)?;
    if std::ptr::eq(a.face,z.face){return Err("E_BINDING: two actual distinct source contact faces".into());}
    let displacement=law["relativeDisplacement"].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual world contact displacement")?;
    let normal=law["normalVector"].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual world contact normal")?;
    if binding["normal"]==super::edge_impact_binding::MOVING_EDGE_NORMAL{
        let coefficient=real(&law["coefficient"])?;
        if real(&a.face["thickness"])?!=0.||real(&z.face["thickness"])?!=0.||
            coefficient<0.||uses_incremental_transport(law)||
            law["normalOffset"]["op"]!="constant"||real(&law["normalOffset"]["value"])?!=0.{
            return Err("E_BINDING: generated moving edge only authorizes the original zero-offset transient contact frame".into());
        }
        let weights=[a.weights,z.weights].map(|row|[row[0].as_f64(),row[1].as_f64(),row[2].as_f64()]);
        let [[Some(a0),Some(a1),Some(a2)],[Some(z0),Some(z1),Some(z2)]]=weights else{
            return Err("E_TYPE: actual exact moving edge barycentrics".into());
        };
        for axis in 0..3{
            let args=operation(&displacement[axis],"sub",2)?;
            anchor_point(&args[0],axis,&a,b,c)?;anchor_point(&args[1],axis,&z,b,c)?;
        }
        let corners=[a.corners,z.corners];
        if !super::edge_impact_binding::verifies_normal(binding,corners,[[a0,a1,a2],[z0,z1,z2]],&law["normalVector"],b,c)?{
            return Ok(false);
        }
        return if coefficient==0.{Ok(true)}else{super::edge_impact_binding::verifies_tangents(law,corners,binding,b,c)};
    }
    let denominator=&operation(&normal[0],"div",2)?[1];
    let norm_square=operation(denominator,"sqrt",1)?;
    for (i,d) in operation(&norm_square[0],"add",3)?.iter().enumerate(){
        let product=operation(d,"mul",2)?;
        geometric_cross(&product[0],i,&z,b,c)?;
        if !same(&product[0],&product[1],b,c)?{return Err("E_BINDING: actual contact normal norm uses a different basis".into());}
    }
    for i in 0..3{
        let args=operation(&displacement[i],"sub",2)?;
        anchor_point(&args[0],i,&a,b,c)?;anchor_point(&args[1],i,&z,b,c)?;
        let vector=operation(&normal[i],"div",2)?;
        geometric_cross(&vector[0],i,&z,b,c)?;
        if !same(&vector[1],denominator,b,c)?{return Err("E_BINDING: actual contact normal has inconsistent normalization".into());}
    }
    if law["normalOffset"]["op"]!="constant"||
        real(&law["normalOffset"]["value"])?!=-(real(&a.face["thickness"])?+real(&z.face["thickness"])?){
        return Err("E_BINDING: normal contact gap does not use the actual surface thicknesses".into());
    }
    Ok(true)
}

/// Rebind a fixed material frame to the actual normal and tangent
/// equations. This is separate from the step solver's instantaneous frame
/// test and does not authorize either triangle or a collision exemption.
pub(super) fn fixed_affine_friction_frame<'a>(constraint:&'a Value,program:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<([&'a Value;2],f64,f64)>>{
    use super::interval::Range;
    let Some(law)=super::optional(constraint,"friction")else{return Ok(None);};
    if super::deforming_edge_transport::uses(law){return Ok(None);}
    if uses_incremental_transport(law)||super::cartesian_face_slide::uses(law){return Ok(None);}
    if constraint["kind"]!="nonnegative"||constraint["unit"]!="m"||real(&constraint["compliance"])?<0.
        ||law["unit"]!="m"||law["basis"]!="orthonormal-material-displacement"||real(&law["compliance"])?!=0.
        ||law.get("frame").is_none_or(|v|v.as_str().is_none_or(str::is_empty)&&v.as_object().is_none_or(serde_json::Map::is_empty)){
        return Ok(None);
    }
    let mu=real(&law["coefficient"])?;
    if mu<0.{return Err("E_TYPE: actual nonnegative physical friction coefficient".into());}
    let Some(vectors)=law["basisVectors"].as_array().filter(|v|v.len()==2)else{return Ok(None);};
    let Some(t1)=vectors[0].as_array().filter(|v|v.len()==3)else{return Ok(None);};
    let Some(t2)=vectors[1].as_array().filter(|v|v.len()==3)else{return Ok(None);};
    let Some(n)=law["normalVector"].as_array().filter(|v|v.len()==3)else{return Ok(None);};
    let Some(displacement)=law["relativeDisplacement"].as_array().filter(|v|v.len()==3)else{return Ok(None);};
    let Some(equations)=law["expressions"].as_array().filter(|v|v.len()==2)else{return Ok(None);};
    let gap=operation(&constraint["expression"],"add",2)?;
    if !dot_binding(&gap[0],n,displacement,b,c)?||!same(&gap[1],&law["normalOffset"],b,c)?
        ||!dot_binding(&equations[0],t1,displacement,b,c)?||!dot_binding(&equations[1],t2,displacement,b,c)?{
        return Err("E_BINDING: fixed continuous Coulomb proof does not bind the actual incremental material displacements".into());
    }
    let mut basis=[[Range::exact(0.);3];3];
    for (r,terms) in [t1,t2,n].into_iter().enumerate(){for (i,term) in terms.iter().enumerate(){
        b.charge(4,c)?;
        let value=if term.is_number(){real(term)?}else if term["op"]=="constant"{real(&term["value"])?}else{return Ok(None);};
        basis[r][i]=Range::exact(value);
    }}
    let tolerance=real(&program["frictionSolve"]["basisTolerance"])?;
    if tolerance<0.||tolerance>=1.{return Err("E_TYPE: actual continuous material frame tolerance".into());}
    let dot=|a:[Range;3],z:[Range;3]|a.into_iter().zip(z).fold(Range::exact(0.),|value,(x,y)|value.add(x.mul(y)));
    let mut error=0f64;
    let mut compare=|value:Range,reference:f64|{
        if value.defined&&value.low==reference&&value.high==reference{return true;}
        let margin=value.sub(Range::exact(reference));
        if !margin.defined{return false;}
        error=error.max(margin.low.abs()).max(margin.high.abs());error<=tolerance
    };
    for i in 0..3{for j in 0..=i{b.charge(48,c)?;if !compare(dot(basis[i],basis[j]),if i==j{1.}else{0.}){return Ok(None);}}}
    let [x,y,z]=basis;
    let cross=[x[1].mul(y[2]).sub(x[2].mul(y[1])),x[2].mul(y[0]).sub(x[0].mul(y[2])),x[0].mul(y[1]).sub(x[1].mul(y[0]))];
    if !compare(dot(cross,z),1.){return Ok(None);}
    Ok(Some(([&equations[0],&equations[1]],mu,error)))
}

/// Independently bind material-frame tangent coordinates. A frame that
/// depends on configuration must explicitly own that virtual-work chart;
/// do not reinterpret an ordinary moving basis as a holonomic force.
pub(super) struct MovingMaterialFrame<'a>{
    pub basis:[&'a [Value];3],pub displacement:[&'a Value;2],pub coefficient:f64,pub basis_tolerance:f64,
    pub configuration_dependent:bool,
    pub world_anchor_increment:Option<&'a [Value]>,
    pub cartesian_face:Option<super::cartesian_face_slide::Feature<'a>>,
    pub deforming_edges:Option<super::deforming_edge_transport::EdgeMaterial<'a>>,
}
pub(super) fn moving_tangent_frame<'a>(constraint:&'a Value,program:&Value,geometry:Option<&'a Value>,b:&mut Budget,c:&AtomicBool)->Result<Option<MovingMaterialFrame<'a>>>{
    let Some(law)=super::optional(constraint,"friction")else{return Ok(None);};
    let projected_increment=uses_incremental_transport(law);
    let cartesian_face=super::cartesian_face_slide::Feature::read(law)?;
    let deforming_edges=if projected_increment||cartesian_face.is_some()||super::deforming_edge_transport::uses(law){
        let Some(geometry)=geometry else{return Ok(None);};
        admit_incremental_transport(constraint,law,geometry,program,b,c)?;
        super::deforming_edge_transport::EdgeMaterial::read(law,geometry,b,c)?
    }else{None};
    if constraint["kind"]!="nonnegative"||constraint["unit"]!="m"||real(&constraint["compliance"])?<0.
        ||law["unit"]!="m"||law["basis"]!="orthonormal-material-displacement"||real(&law["compliance"])?!=0.
        ||law.get("frame").is_none_or(|v|v.as_str().is_none_or(str::is_empty)&&v.as_object().is_none_or(serde_json::Map::is_empty)){
        return Ok(None);
    }
    let Some(tangent)=law["basisVectors"].as_array().filter(|v|v.len()==2)else{return Ok(None);};
    let (Some(a),Some(z),Some(n))=(tangent[0].as_array().filter(|v|v.len()==3),tangent[1].as_array().filter(|v|v.len()==3),
        law["normalVector"].as_array().filter(|v|v.len()==3))else{return Ok(None);};
    let Some(displacement)=law["relativeDisplacement"].as_array().filter(|v|v.len()==3)else{return Ok(None);};
    let Some(equations)=law["expressions"].as_array().filter(|v|v.len()==2)else{return Ok(None);};
    let basis=[a.as_slice(),z.as_slice(),n.as_slice()];
    fn walk(e:&Value,limits:[usize;2],depth:usize,nodes:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Option<u8>>{
        b.charge(4,c)?;
        *nodes=nodes.checked_add(1).ok_or("E_LIMIT: actual time-prescribed frame expression extent")?;
        if depth>limits[0]||*nodes>limits[1]{return Err("E_BUDGET: actual prescribed material frame expression".into());}
        match e["op"].as_str(){
            Some("velocity")=>return Ok(None),
            Some("coordinate")=>return Ok(Some(2)),
            Some("time")=>return Ok(Some(1)),
            _=>{}
        }
        let mut dependencies=0u8;
        if let Some(args)=e["args"].as_array(){
            for value in args{
                let Some(term)=walk(value,limits,depth+1,nodes,b,c)?else{return Ok(None);};
                dependencies|=term;
            }
        }
        Ok(Some(dependencies))
    }
    let limits=[size(&program["maximumExpressionDepth"])?,size(&program["maximumExpressionNodes"])?];
    let mut dependencies=0u8;
    for entry in basis.into_iter().flatten(){
        let mut nodes=0;
        let Some(term)=walk(entry,limits,0,&mut nodes,b,c)?else{return Ok(None);};
        dependencies|=term;
    }
    if dependencies==0&&!projected_increment&&cartesian_face.is_none()&&deforming_edges.is_none(){return Ok(None);}
    let configuration_dependent=dependencies&2!=0;
    if configuration_dependent&&cartesian_face.is_none(){
        let frame=&law["frame"];
        if frame["schema"]!="asterion.native-material-virtual-work-frame/1"||
            frame["transport"]!="differentiate-signed-material-coordinates"||
            frame["id"].as_str().is_none_or(str::is_empty){
            return Ok(None);
        }
    }
    let gap=operation(&constraint["expression"],"add",2)?;
    if !dot_binding(&gap[0],n,displacement,b,c)?||!same(&gap[1],&law["normalOffset"],b,c)?
        ||!dot_binding(&equations[0],a,displacement,b,c)?||!dot_binding(&equations[1],z,displacement,b,c)?{
        return Err("E_BINDING: prescribed moving Coulomb directions do not bind the actual incremental current material displacement".into());
    }
    let coefficient=real(&law["coefficient"])?;
    let basis_tolerance=real(&program["frictionSolve"]["basisTolerance"])?;
    if coefficient<0.||basis_tolerance<0.||basis_tolerance>=1.{
        return Err("E_TYPE: actual prescribed material friction units and basis tolerance".into());
    }
    Ok(Some(MovingMaterialFrame{basis,displacement:[&equations[0],&equations[1]],coefficient,basis_tolerance,configuration_dependent:configuration_dependent||cartesian_face.is_some(),
        world_anchor_increment:projected_increment.then_some(displacement.as_slice()),cartesian_face,deforming_edges}))
}

pub(super) fn independently_admits_boundary(constraint:&Value,geometry:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let Some(law)=super::optional(constraint,"friction")else{return Ok(false);};
    if constraint["kind"]!="nonnegative"||constraint["unit"]!="m"||real(&constraint["compliance"])?!=0.||
        !verify_bound_geometry(law,geometry,b,c)?{return Ok(false);}
    let terms=operation(&constraint["expression"],"add",2)?;
    let normal=law["normalVector"].as_array().ok_or("E_BINDING: verified absolute contact normal")?;
    let displacement=law["relativeDisplacement"].as_array().ok_or("E_BINDING: verified absolute contact displacement")?;
    if !dot_binding(&terms[0],normal,displacement,b,c)?||!same(&terms[1],&law["normalOffset"],b,c)?{
        return Err("E_BINDING: admitted boundary normal law is not the true triangle gap".into());
    }
    Ok(true)
}

pub(super) fn uses_edge_cross_binding(constraint:&Value)->bool{
    constraint["friction"]["geometryBinding"]["normal"]=="oriented-first-cross-second-edge"||
        uses_prescribed_axial_edge_frame(constraint)||uses_deforming_edge_normal(constraint)
}
pub(super) fn uses_deforming_edge_normal(constraint:&Value)->bool{
    constraint["friction"]["geometryBinding"]["normal"]=="oriented-first-cross-second-deforming-edges"
}
pub(super) fn uses_prescribed_axial_edge_frame(constraint:&Value)->bool{
    constraint["friction"]["geometryBinding"]["normal"]=="oriented-first-cross-second-edge-in-prescribed-axial-frame"
}

/// Sustained geometry may use a fixed oriented edge-cross normal. Keep this
/// distinct from the original impact admission, whose root uses an oriented
/// second face. Both signed points are still reconstructed and rebound.
pub(super) fn independently_admits_sustained_boundary(constraint:&Value,geometry:&Value,policy:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if !uses_edge_cross_binding(constraint){return independently_admits_boundary(constraint,geometry,b,c);}
    let law=&constraint["friction"];let binding=&law["geometryBinding"];
    let mu=real(&law["coefficient"])?;
    if policy["allowBoundSurfaceContact"]!=true||mu<0.||
        constraint["kind"]!="nonnegative"||constraint["unit"]!="m"||law["unit"]!="m"||
        real(&constraint["compliance"])?!=0.||real(&law["compliance"])?!=0.||
        geometry["schema"]!="asterion.mechanical-collision-geometry/1"||geometry["frame"]!="world"||geometry["positionUnit"]!="m"||
        binding["frame"]!="world"||binding["units"]!="m"||
        law["normalOffset"]["op"]!="constant"||real(&law["normalOffset"]["value"])?!=0.{
        return Err("E_BINDING: exact signed zero-thickness edge-cross contact".into());
    }
    let prescribed_axial=uses_prescribed_axial_edge_frame(constraint);
    let deforming=uses_deforming_edge_normal(constraint);
    let deforming_transport=super::deforming_edge_transport::uses(law);
    if deforming_transport!=(deforming&&mu>0.)||
        deforming&&policy[if mu>0.{"allowDeformingCoulombEdgeContact"}else{"allowDeformingNormalOnlyEdgeContact"}]!=true{
        return Err("E_SCOPE: actual deforming edge material and separate normal or tangent grant must agree".into());
    }
    if prescribed_axial&&(mu!=0.||policy["allowPrescribedRotatingSlidingEdgeContact"]!=true){
        return Err("E_SCOPE: axial crossed-edge frames need separate signed normal-only authority".into());
    }
    if mu==0.{
        if policy["allowNormalOnlySlidingEdgeContact"]!=true||uses_incremental_transport(law){
            return Err("E_SCOPE: signed normal-only edge contact authority".into());
        }
    }else if policy["allowCoulombSlidingEdgeContact"]!=true||
        !(if deforming_transport{
            let frame=&law["frame"];
            frame["transport"]=="reopen-current-crossed-material-edges"&&
                frame["parameterEvidence"].as_array().is_some_and(|rows|!rows.is_empty()&&
                    rows.iter().all(|v|v.as_str().is_some_and(|id|!id.is_empty())))
        }else{uses_incremental_transport(law)&&
            law["frame"]["transport"]=="project-actual-world-anchor-increment-into-prescribed-tangent"})||
        law["frame"]["id"].as_str().is_none_or(str::is_empty)||law["basis"]!="orthonormal-material-displacement"{
        return Err("E_SCOPE: signed crossed-edge Coulomb needs authorized incremental material transport".into());
    }
    let a=authority_anchor(geometry,&binding["first"],&binding["anchors"]["first"],b,c)?;
    let z=authority_anchor(geometry,&binding["second"],&binding["anchors"]["second"],b,c)?;
    if std::ptr::eq(a.face,z.face)||real(&a.face["thickness"])?!=0.||real(&z.face["thickness"])?!=0.{
        return Err("E_BINDING: two actual distinct zero-thickness edge-support surfaces".into());
    }
    let displacement=law["relativeDisplacement"].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual world edge displacement")?;
    let normal=law["normalVector"].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual fixed oriented edge-cross normal")?;
    let mut normal_values=[0.;3];let mut weights=[[0.;3];2];
    for i in 0..3{
        if normal[i]["op"]!="constant"{return Err("E_BINDING: exact oriented edge-cross normal must be constant".into());}
        normal_values[i]=real(&normal[i]["value"])?;
        weights[0][i]=real(&a.weights[i])?;weights[1][i]=real(&z.weights[i])?;
        let args=operation(&displacement[i],"sub",2)?;
        anchor_point(&args[0],i,&a,b,c)?;anchor_point(&args[1],i,&z,b,c)?;
    }
    let depth=policy["maximumFixedEdgeSourceDepth"].as_u64().unwrap_or(32);
    let depth=usize::try_from(depth).map_err(|_|"E_LIMIT: exact finite edge source depth")?;
    if depth==0||depth>128{return Err("E_LIMIT: bounded fixed-edge source depth".into());}
    let normal_bound=if prescribed_axial{
        super::collision::valid_prescribed_axial_edge_sources([a.corners,z.corners],weights,normal_values,depth,b,c)?
    }else if deforming{
        super::collision::deforming_edge_normal_sources([a.corners,z.corners],weights,normal_values,depth,deforming_transport,b,c)?
    }else{
        super::collision::fixed_oriented_normal([a.corners,z.corners],weights,normal_values,depth,b,c)?
    };
    if !normal_bound{
        return Err("E_BINDING: signed fixed normal or exact prescribed axial support cannot be established".into());
    }
    let terms=operation(&constraint["expression"],"add",2)?;
    if !dot_binding(&terms[0],normal,displacement,b,c)?||!same(&terms[1],&law["normalOffset"],b,c)?{
        return Err("E_BINDING: signed sustained normal row is not the true edge separation".into());
    }
    if mu>0.{
        let tangent=law["basisVectors"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual crossed-edge tangent frame")?;
        let equations=law["expressions"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual crossed-edge friction equations")?;
        let mut frame=[[0.;3];2];
        for i in 0..2{
            let row=tangent[i].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual crossed-edge tangent extent")?;
            if !dot_binding(&equations[i],row,displacement,b,c)?{
                return Err("E_BINDING: tangent row does not use actual moving-edge material displacement".into());
            }
            for k in 0..3{
                if row[k]["op"]!="constant"{return Err("E_BINDING: fixed crossed-edge tangent cannot rotate or depend on state".into());}
                frame[i][k]=real(&row[k]["value"])?;
            }
        }
        // Legacy rigid-translation mode proves identical material rates
        // and work along each edge. The deforming mode only shares the
        // affine work column and reopens velocity at the actual crossing.
        // Neither differentiates an independently moving contact parameter.
        if !super::collision::fixed_friction_frame(frame,normal_values,b,c)?{
            return Err("E_BINDING: signed crossed-edge tangent frame is not proper and orthonormal".into());
        }
    }
    Ok(true)
}

fn proper_spatial_seat_covers_path(id:&Value,geometry:Option<&Value>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let Some(geometry)=geometry.filter(|v|v["state"]=="proved"&&v["coverageComplete"]==true)else{return Ok(false);};
    let rows=geometry["pairs"].as_array().ok_or("E_INVARIANT: actual certified collision pairs")?;
    for pair in rows{
        b.charge(12,c)?;
        let cells=pair["intervals"].as_array().ok_or("E_INVARIANT: actual certified collision interval coverage")?;
        let mut cursor=0.;
        for cell in cells{
            b.charge(24,c)?;
            let finite=&cell["exactFiniteLoadSupport"];
            if &finite["constraint"]!=id||
                !matches!(finite["kind"].as_str(),Some(super::collision::FINITE_ROTATING_FACE_SLIDE_KIND|
                    super::collision::FINITE_INDEPENDENT_ROTATING_FACE_SLIDE_KIND))||
                finite["actualCoRotatingMaterialFrame"]["originalPrescribedProperSpatialCarrier"]!=true{break;}
            let bounds=cell["parameter"].as_array().filter(|v|v.len()==2).ok_or("E_INVARIANT: actual certified spatial seat clock")?;
            let [lo,hi]=[real(&bounds[0])?,real(&bounds[1])?];
            if lo!=cursor||hi<=lo||hi>1.||
                !super::collision::sliding_fixed_normal_face_receipt_matches_cell(finite,cell,pair,b,c)?{break;}
            cursor=hi;
        }
        if cursor==1.{return Ok(true);}
    }
    Ok(false)
}

fn frame_expression_extent(value:&Value,depth:usize,nodes:&mut usize,limits:[usize;2],b:&mut Budget,c:&AtomicBool)->Result<()>{
    b.charge(4,c)?;*nodes=nodes.checked_add(1).ok_or("E_LIMIT: frame expression node count")?;
    if *nodes>limits[0]||depth>limits[1]{return Err("E_BUDGET: actual original or generated frame expression extent".into());}
    if let Some(args)=value["args"].as_array(){for row in args{frame_expression_extent(row,depth+1,nodes,limits,b,c)?;}}
    Ok(())
}
pub(super) fn verify_frame_path(program:&Value,inputs:&Value,geometry:Option<&Value>,previous:&[f64],previous_velocity:&[f64],current:&[f64],current_velocity:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Option<Value>>{
    let source=inputs["constraints"].as_array().ok_or("E_TYPE: actual friction frame source constraints")?;let count=source.iter().filter(|row|super::optional(row,"friction").is_some()).count();
    b.charge(source.len()as u64,c)?;if count==0{return Ok(None);}let tolerance=real(&program["frictionSolve"]["basisTolerance"])?;
    if tolerance<0.||tolerance>=1.{return Err("E_TYPE: actual continuous material-frame tolerance".into());}
    let baseline=b.live_bytes;
    let result=(||->Result<Value>{
        b.reserve(bytes(count,16*std::mem::size_of::<Value>())?.checked_add(32768).ok_or("E_LIMIT: actual friction frame certificate admission")?)?;
        let mut predicates=Vec::new();predicates.try_reserve_exact(count.checked_mul(7).ok_or("E_LIMIT: material frame predicates")?)?;
        let mut originals=Vec::new();originals.try_reserve_exact(count)?;
        let mut exact_spatial_frames=false;
        for(index,normal)in source.iter().enumerate(){let Some(law)=super::optional(normal,"friction")else{continue;};b.charge(1,c)?;
            if super::deformable_surface::terminal_friction::uses(normal){
                super::deformable_surface::terminal_friction::admits(normal,inputs,program,b,c)?;
                b.reserve(1024)?;
                originals.push(json!({"index":index,"id":normal["id"],"independentlyBoundToTriangleGeometry":true,
                    "tangentFrameRequired":false,"scope":"measured tangent evaluated at exact terminal geometry, not applied over incoming path"}));
                continue;
            }
            if super::cartesian_face_slide::impact_chart(law)?.is_some(){
                if !independently_admits_boundary(normal,&inputs["collisionGeometry"],b,c)?{
                    return Err("E_BINDING: independently observed original rotating impact template".into());
                }
                b.reserve(1024)?;
                originals.push(json!({"index":index,"id":normal["id"],"independentlyBoundToTriangleGeometry":true,
                    "tangentFrameRequired":false,"scope":"solver observes finite geometry continuously; material impulse checked only at its actual clock"}));
                continue;
            }
            if let Some(chart)=super::cartesian_face_slide::bearing_chart(law)?{
                b.with_live_scope(|b|super::collision::prepare_rotating_deforming_bearing(
                    normal,&inputs["collisionGeometry"],chart,program,b,c))?;
                b.reserve(1024)?;
                originals.push(json!({"index":index,"id":normal["id"],"independentlyBoundToTriangleGeometry":true,
                    "tangentFrameRequired":false,"scope":"frictionless actual proper rotating finite original area"}));
                continue;
            }
            if super::edge_impact_binding::transient(normal,program){
                if !independently_admits_boundary(normal,&inputs["collisionGeometry"],b,c)?{
                    return Err("E_BINDING: original moving edge normal is not independently rebound".into());
                }
                b.reserve(1024)?;
                originals.push(json!({"index":index,"id":normal["id"],"independentlyBoundToTriangleGeometry":true,
                    "tangentFrameRequired":false,"scope":if law["coefficient"].as_f64()==Some(0.){"frictionless computed moving-edge normal"}
                        else{"source-bound edge tangent is used only for the exact impulse, not the incoming or outgoing flight"}}));
                continue;
            }
            if super::cartesian_face_slide::chart(law)?.is_some_and(|chart|chart.proper_spatial())&&
                proper_spatial_seat_covers_path(&normal["id"],geometry,b,c)?{
                // Independent collision cells prove exact proper orientation
                // and signed local support incidence over the full clock.
                // Rebind the actual tangents to those transported material
                // axes. Do not lose that exact proof to independently
                // rounded world products in a repeated Gram evaluation.
                admit_incremental_transport(normal,law,&inputs["collisionGeometry"],program,b,c)?;
                let actual=super::copy(law,b,c)?;b.reserve(2048)?;
                originals.push(json!({"index":index,"id":normal["id"],"independentlyBoundToTriangleGeometry":true,
                    "friction":actual,"properWholePathMaterialFrameProof":"analytic-carrier-and-original-oriented-support-per-collision-cell"}));
                exact_spatial_frames=true;
                continue;
            }
            let vectors=law["basisVectors"].as_array().filter(|v|v.len()==2).ok_or("E_TYPE: actual continuous tangent basis")?;
            let first=vectors[0].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual first tangent extent")?;
            let second=vectors[1].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual second tangent extent")?;
            let normal_vector=law["normalVector"].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual continuous normal extent")?;let basis=[first.as_slice(),second.as_slice(),normal_vector.as_slice()];
            // A generated Gram/determinant is larger than each original
            // basis scalar. First admit every original scalar at its signed
            // source extent; independently meter the actual derived tree below.
            let source_limits=[size(&program["maximumExpressionNodes"])?,size(&program["maximumExpressionDepth"])?];
            for row in basis{for term in row{
                let mut extent=0;frame_expression_extent(term,0,&mut extent,source_limits,b,c)?;
            }}
            let id=normal["id"].as_str().ok_or("E_TYPE: source contact identity")?;
            let mut add=|expression:Value,invariant:String,b:&mut Budget|->Result<()>{b.reserve(4096u64.checked_add(id.len()as u64*4).ok_or("E_LIMIT: actual contact invariant identity")?)?;
                let mut predicate=json!({"id":format!("contact-frame:{index}:{invariant}"),"kind":"equal","compliance":0.,"residualScale":1.,"continuousTolerance":tolerance,
                    "sourceConstraint":{"index":index,"id":id},"invariant":invariant});
                predicate.as_object_mut().ok_or("E_INVARIANT: actual frame predicate record")?.insert("expression".into(),expression);predicates.push(predicate);Ok(())};
            for row in 0..3{for column in row..3{let value=dot_term(basis[row],basis[column],b,c)?;let target=scalar(if row==column{1.}else{0.},b)?;
                add(term("sub",vec![value,target],b,c)?,format!("gram-{row}-{column}"),b)?;}}
            b.reserve(bytes(3,std::mem::size_of::<Value>())?)?;let mut cross=Vec::new();cross.try_reserve_exact(3)?;
            for axis in 0..3{let j=(axis+1)%3;let k=(axis+2)%3;
                let a=super::copy(&first[j],b,c)?;let z=super::copy(&second[k],b,c)?;let positive=term("mul",vec![a,z],b,c)?;
                let a=super::copy(&first[k],b,c)?;let z=super::copy(&second[j],b,c)?;let negative=term("mul",vec![a,z],b,c)?;
                cross.push(term("sub",vec![positive,negative],b,c)?);}
            let orientation=dot_term(&cross,normal_vector,b,c)?;let one=scalar(1.,b)?;add(term("sub",vec![orientation,one],b,c)?,"proper-orientation".into(),b)?;drop(add);
            let verified_geometry=if uses_edge_cross_binding(normal){
                independently_admits_sustained_boundary(normal,&inputs["collisionGeometry"],&program["collision"],b,c)?
            }else{verify_bound_geometry(law,&inputs["collisionGeometry"],b,c)?};
            let actual=super::copy(law,b,c)?;b.reserve(2048+id.len()as u64*2)?;
            let mut original=json!({"index":index,"id":id,"independentlyBoundToTriangleGeometry":verified_geometry});
            original.as_object_mut().ok_or("E_INVARIANT: actual contact source record")?.insert("friction".into(),actual);originals.push(original);
        }
        let mut subprogram=serde_json::Map::new();subprogram.insert("continuous".into(),super::copy(&program["continuous"],b,c)?);
        if !predicates.is_empty(){
            let source_nodes=size(&program["maximumExpressionNodes"])?;
            let source_depth=size(&program["maximumExpressionDepth"])?;
            let nodes=source_nodes.checked_mul(15).and_then(|v|v.checked_add(32)).ok_or("E_LIMIT: generated frame invariant extent")?;
            let depth=source_depth.checked_add(8).ok_or("E_LIMIT: generated frame invariant depth")?;
            let mut required=0;
            for row in &predicates{
                let mut actual=0;frame_expression_extent(&row["expression"],0,&mut actual,[nodes,depth],b,c)?;
                required=required.max(actual);
            }
            subprogram.insert("maximumExpressionDepth".into(),json!(depth));
            subprogram.insert("maximumExpressionNodes".into(),json!(required));
        }else{
            for key in ["maximumExpressionDepth","maximumExpressionNodes"]{subprogram.insert(key.into(),super::copy(&program[key],b,c)?);}
        }
        let mut subinput=serde_json::Map::new();for key in["trajectory","time","dt","coordinateUnits","clock"]{if let Some(value)=inputs.get(key){subinput.insert(key.into(),super::copy(value,b,c)?);}}
        let tangents_present=!predicates.is_empty();
        subinput.insert("constraints".into(),Value::Array(predicates));
        let proof=if tangents_present{
            super::continuous::verify_basis(&Value::Object(subprogram),&Value::Object(subinput),previous,previous_velocity,current,current_velocity,b,c)?
        }else{Value::Null};
        let state=if tangents_present{proof["state"].as_str().ok_or("E_INVARIANT: actual frame proof state")?}else{"proved"};b.reserve(4096)?;
        let mut result=json!({"schema":"asterion.mechanical-friction-frame-verification/1","state":state,
            "scope":if tangents_present||exact_spatial_frames{"actual-material-frame-orthonormality-over-the-retained-coordinate-path"}
                    else{"independently-bound-normals-with-no-tangent-traction-over-incoming-path"},
            "continuousFrictionForceBalance":"not-established-by-frame-proof"});
        let output=result.as_object_mut().ok_or("E_INVARIANT: actual material-frame certificate")?;output.insert("sourceContacts".into(),Value::Array(originals));output.insert("proof".into(),proof);Ok(result)
    })();
    b.live_bytes=baseline;if let Ok(value)=&result{let retained=super::held(value,b,c)?;b.reserve(retained)?;}result.map(Some)
}

#[cfg(test)]
mod contact_geometry_rebinding{
    use super::*;
    #[test]
    fn rotating_prescribed_tangent_projects_the_actual_increment_and_its_endpoint_covector(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<22,1<<23);
        let angle=json!({"op":"mul","args":[std::f64::consts::FRAC_PI_2,{"op":"time"}]});
        let cos=json!({"op":"cos","args":[angle]});let sin=json!({"op":"sin","args":[angle]});
        let source=json!({"frame":{"schema":"asterion.native-prescribed-incremental-friction-frame/1","id":"actual-moving-frame",
            "transport":"project-actual-world-anchor-increment-into-prescribed-tangent"},
            "basisVectors":[[cos,sin,0.],[{"op":"neg","args":[sin]},cos,0.]],
            "relativeDisplacement":[{"op":"coordinate","index":0},{"op":"coordinate","index":1},0.25]});
        let program=json!({"maximumExpressionNodes":64,"maximumExpressionDepth":12});
        let from=expression::State{coordinates:&[10.,2.],velocity:&[0.,1.],time:Some(0.)};
        let to=expression::State{coordinates:&[10.,3.],velocity:&[0.,1.],time:Some(1.)};
        let (x,dx)=incremental_row(&source,0,to,from,true,&program,&mut b,&c).unwrap();
        let (y,dy)=incremental_row(&source,1,to,from,true,&program,&mut b,&c).unwrap();
        assert!((x-1.).abs()<1e-12&&y.abs()<1e-12);
        assert!(dx.iter().any(|&(axis,value)|axis==1&&(value-1.).abs()<1e-12));
        assert!(dy.iter().any(|&(axis,value)|axis==0&&(value+1.).abs()<1e-12));
        let stationary=expression::State{coordinates:&[10.,2.],velocity:&[0.,0.],time:Some(1.)};
        assert_eq!(incremental_row(&source,0,stationary,from,false,&program,&mut b,&c).unwrap().0,0.);
        assert_eq!(incremental_row(&source,1,stationary,from,false,&program,&mut b,&c).unwrap().0,0.);
    }

    #[test]
    fn exact_anchor_terms_cannot_name_an_unrelated_triangle_or_change_its_gap(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let expr=|op:&str,args:Vec<Value>|json!({"op":op,"args":args});
        let constant=|v:f64|json!({"op":"constant","value":v});
        let a=[[0.,0.,1.],[2.,0.,1.],[0.,2.,1.]].map(|p|p.map(constant));
        let z=[[0.,0.,0.],[2.,0.,0.],[0.,2.,0.]].map(|p|p.map(constant));
        let weights=[0.25,0.25,0.5];
        let anchor=|face:&[[Value;3];3],k:usize|expr("add",(0..3).map(|i|expr("mul",vec![constant(weights[i]),face[i][k].clone()])).collect());
        let edge=|i:usize,k:usize|expr("sub",vec![z[i][k].clone(),z[0][k].clone()]);
        let cross=(0..3).map(|k|{
            let (i,j)=((k+1)%3,(k+2)%3);
            expr("sub",vec![expr("mul",vec![edge(1,i),edge(2,j)]),expr("mul",vec![edge(1,j),edge(2,i)])])
        }).collect::<Vec<_>>();
        let norm=expr("sqrt",vec![expr("add",cross.iter().map(|n|expr("mul",vec![n.clone(),n.clone()])).collect())]);
        let first=json!({"component":"cloth","triangle":0});let second=json!({"component":"body","triangle":0});
        let geometry=json!({"schema":"asterion.mechanical-collision-geometry/1","frame":"world","positionUnit":"m",
            "vertices":a.iter().chain(&z).map(|p|json!({"position":p})).collect::<Vec<_>>(),
            "triangles":[{"source":first,"vertices":[0,1,2],"thickness":0.25},{"source":second,"vertices":[3,4,5],"thickness":0.75}]});
        let mut law=json!({"geometryBinding":{"frame":"world","units":"m","normal":"oriented-second-face","first":first,"second":second,
            "anchors":{"first":{"component":"cloth","triangle":0,"barycentric":weights},
                "second":{"component":"body","triangle":0,"barycentric":weights}}},
            "normalOffset":constant(-1.),
            "normalVector":cross.iter().map(|n|expr("div",vec![n.clone(),norm.clone()])).collect::<Vec<_>>(),
            "relativeDisplacement":(0..3).map(|k|expr("sub",vec![anchor(&a,k),anchor(&z,k)])).collect::<Vec<_>>()});
        assert!(verify_bound_geometry(&law,&geometry,&mut b,&c).unwrap());
        law["normalOffset"]["value"]=json!(-0.75);
        assert!(verify_bound_geometry(&law,&geometry,&mut b,&c).is_err());
    }
}
