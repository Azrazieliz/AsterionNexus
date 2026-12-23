//! Explicit physical parameter ownership and bounded coupled feasible moves.
use super::{count,finite,positive,real,reserve,value_extent,Budget,Policy,Result};
use serde_json::{json,Value};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

fn index(token:&str)->bool{!token.is_empty()&&(token=="0"||!token.starts_with('0'))&&token.bytes().all(|v|v.is_ascii_digit())}
fn component(token:&str,maximum:usize)->bool{index(token)&&token.parse::<usize>().is_ok_and(|n|n<maximum)}
fn physical_path(path:&str)->bool{
    let tokens=path.split('/').skip(1).collect::<Vec<_>>();if !path.starts_with('/')||path.contains('~'){return false;}
    match tokens.as_slice(){
        ["scene","materials",i,"roughness"]=>index(i),
        ["scene","materials",i,field,w]=>index(i)&&index(w)&&matches!(*field,"albedo"|"refractiveIndex"|"extinctionCoefficient"|"emissionRadiance"),
        ["scene","environmentRadiance",w]=>index(w),
        ["scene","pointLights",i,"spectralIntensity",w]=>index(i)&&index(w),
        ["scene","pointLights",i,"position",axis]=>index(i)&&component(axis,3),
        ["scene","media",i,field,w]=>index(i)&&index(w)&&matches!(*field,"absorptionPerMeter"|"scatteringPerMeter"|"emissionRadiancePerMeter"|"refractiveIndex"|"anisotropy"),
        ["scene","triangles",i,"vertices",vertex,axis]=>index(i)&&component(vertex,3)&&component(axis,3),
        ["cameras",i,field]=>index(i)&&matches!(*field,"focalLength"|"sensorWidth"|"sensorHeight"|"focusDistance"|"apertureRadius"),
        ["cameras",i,field,axis]=>index(i)&&match *field{"position"|"target"|"up"|"radialDistortion"=>component(axis,3),"principalPoint"|"tangentialDistortion"=>component(axis,2),_=>false},
        ["exposures",i]=>index(i),_=>false,
    }
}
fn overlapping(path:&str,protected:&str)->bool{path==protected||path.strip_prefix(protected).is_some_and(|tail|tail.starts_with('/'))||protected.strip_prefix(path).is_some_and(|tail|tail.starts_with('/'))}
fn list<'a>(value:&'a Value,name:&str)->Result<&'a [Value]>{value[name].as_array().map(Vec::as_slice).ok_or_else(||format!("E_TYPE: actual inverse {name}").into())}
fn scalar_domain(path:&str,low:f64,high:f64)->bool{
    let names=path.split('/').collect::<Vec<_>>();
    if names.iter().any(|v|matches!(*v,"albedo"|"roughness")){low>=0.&&high<=1.}
    else if names.contains(&"anisotropy"){low> -1.&&high<1.}
    else if names.iter().any(|v|matches!(*v,"exposures"|"refractiveIndex"|"focalLength"|"sensorWidth"|"sensorHeight"|"focusDistance")){low>0.}
    else if names.iter().any(|v|matches!(*v,"environmentRadiance"|"spectralIntensity"|"extinctionCoefficient"|"emissionRadiance"|"emissionRadiancePerMeter"|"absorptionPerMeter"|"scatteringPerMeter"|"apertureRadius")){low>=0.}
    else{true}
}
fn vector(value:&Value)->Result<[f64;3]>{let row=value.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual physical coordinate")?;Ok([real(&row[0])?,real(&row[1])?,real(&row[2])?])}
fn cross(a:[f64;3],z:[f64;3])->[f64;3]{[a[1]*z[2]-a[2]*z[1],a[2]*z[0]-a[0]*z[2],a[0]*z[1]-a[1]*z[0]]}
fn nonsingular(native:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    for camera in list(native,"cameras")?{b.charge(32,c)?;let position=vector(&camera["position"])?;let target=vector(&camera["target"])?;let up=vector(&camera["up"])?;
        let forward=std::array::from_fn(|i|target[i]-position[i]);let right=cross(forward,up);let area=right.iter().map(|v|v*v).sum::<f64>();
        if !area.is_finite()||area<=0.{return Ok(false);}}
    for triangle in list(&native["scene"],"triangles")?{b.charge(32,c)?;let points=list(triangle,"vertices")?;if points.len()!=3{return Err("E_TYPE: physical triangle vertices".into());}
        let a=vector(&points[0])?;let z=vector(&points[1])?;let q=vector(&points[2])?;
        let area=cross(std::array::from_fn(|i|z[i]-a[i]),std::array::from_fn(|i|q[i]-a[i])).iter().map(|v|v*v).sum::<f64>();
        if !area.is_finite()||area<=0.{return Ok(false);}}
    Ok(true)
}

pub(super) fn initial(hypothesis:&Value)->Result<Vec<f64>>{list(hypothesis,"parameters")?.iter().map(|p|real(&p["value"])).collect()}
pub(super) fn check_values(hypothesis:&Value,values:&[f64])->Result<()>{
    let parameters=list(hypothesis,"parameters")?;if parameters.len()!=values.len(){return Err("E_TYPE: complete inverse parameter vector".into());}
    for(parameter,value)in parameters.iter().zip(values){let lower=real(&parameter["lower"])?;let upper=real(&parameter["upper"])?;
        if !value.is_finite()||*value<lower||*value>upper||lower>=upper||!(upper-lower).is_finite(){return Err("E_TYPE: inverse parameter outside its finite physical interval".into());}}
    Ok(())
}
pub(super) fn materialize(hypothesis:&Value,values:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Value>{
    check_values(hypothesis,values)?;let bytes=value_extent(&hypothesis["native"],b,c)?;b.reserve(bytes)?;let mut native=hypothesis["native"].clone();
    for(parameter,value)in list(hypothesis,"parameters")?.iter().zip(values){for target in list(parameter,"targets")?{b.charge(4,c)?;
        let path=target["path"].as_str().ok_or("E_TYPE: exact physical parameter path")?;
        let current=native.pointer_mut(path).ok_or("E_TYPE: physical parameter target is absent")?;
        let _=real(current)?;*current=json!(finite(*value*real(&target["scale"])?+real(&target["offset"])?)?);
    }}Ok(native)
}
fn constraints(hypothesis:&Value,values:&[f64],native:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    for constraint in list(hypothesis,"constraints")?{b.charge(1,c)?;let tolerance=real(&constraint["tolerance"])?;if tolerance<0.{return Err("E_TYPE: nonnegative physical constraint tolerance".into());}
        let actual=match constraint["kind"].as_str(){
            Some("linear")=>{let mut result=real(&constraint["constant"])?;for term in list(constraint,"terms")?{b.charge(2,c)?;
                result=finite(result+real(&term["coefficient"])?*values.get(count(&term["parameter"])?).ok_or("E_TYPE: constraint parameter outside actual vector")?)?;}result},
            Some("distance")=>{let left=list(constraint,"left")?;let right=list(constraint,"right")?;if left.len()!=3||right.len()!=3{return Err("E_TYPE: physical point constraint dimensions".into());}
                let mut squared=0.;for(a,z)in left.iter().zip(right){b.charge(4,c)?;let a=native.pointer(a.as_str().ok_or("E_TYPE: actual left coordinate path")?).ok_or("E_TYPE: absent left coordinate")?;
                    let z=native.pointer(z.as_str().ok_or("E_TYPE: actual right coordinate path")?).ok_or("E_TYPE: absent right coordinate")?;
                    let delta=real(a)?-real(z)?;squared=finite(squared+delta*delta)?;}libm::sqrt(squared)},
            _=>return Err("E_UNSUPPORTED: declared inverse physical constraint".into()),
        };
        let target=real(&constraint["target"])?;
        let admitted=match constraint["relation"].as_str(){Some("eq")=>(actual-target).abs()<=tolerance,
            Some("le")=>actual<=target+tolerance,Some("ge")=>actual>=target-tolerance,_=>return Err("E_TYPE: declared physical constraint relation".into())};
        if !admitted{return Ok(false);}
    }Ok(true)
}
pub(super) fn feasible(hypothesis:&Value,values:&[f64],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let native=materialize(hypothesis,values,b,c)?;let result=(||->Result<bool>{Ok(constraints(hypothesis,values,&native,b,c)?&&nonsingular(&native,b,c)?)})();
    b.release(crate::native_program::value_bytes(&native,u64::MAX,0)?);result
}

pub(super) fn admit(hypothesis:&Value,views:usize,protected:&[Value],program:&Value,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<()>{
    let parameters=list(hypothesis,"parameters")?;let directions=list(hypothesis,"directions")?;let constraints_=list(hypothesis,"constraints")?;
    let maximum_targets=count(&program["policy"]["maximumTargets"])?;let maximum_constraints=count(&program["policy"]["maximumConstraints"])?;
    let maximum_terms=count(&program["policy"]["maximumConstraintTerms"])?;let maximum_path=count(&program["policy"]["maximumPathBytes"])?;
    if parameters.len()>p.maximum_parameters||directions.len()>p.maximum_directions||constraints_.len()>maximum_constraints||protected.len()>maximum_targets
        ||maximum_path==0||maximum_terms==0||maximum_targets==0{return Err("E_LIMIT: actual inverse structural bounds".into());}
    if hypothesis["native"]["scene"]["lengthUnit"]!="m"||hypothesis["native"]["scene"]["spectralUnit"]!="per-nm"
        ||list(&hypothesis["native"],"cameras")?.len()!=views||list(&hypothesis["native"],"exposures")?.len()!=views{
        return Err("E_TYPE: exact physical scene, camera and exposure correspondence to the actual observations".into());}
    for exposure in list(&hypothesis["native"],"exposures")?{let _=positive(exposure)?;}
    for path in protected{let path=path.as_str().filter(|v|!v.is_empty()&&v.len()<=maximum_path&&v.starts_with('/')).ok_or("E_TYPE: exact protected native path")?;
        if hypothesis["native"].pointer(path).is_none(){return Err("E_INCOMPLETE: protected physical field is absent from the actual hypothesis".into());}}
    reserve(b,maximum_targets,maximum_path.checked_add(128).ok_or("E_LIMIT: physical target catalog")?)?;
    let mut ids=BTreeSet::new();let mut targets=BTreeSet::new();let mut target_count=0usize;
    for parameter in parameters{b.charge(1,c)?;let id=parameter["id"].as_str().filter(|v|!v.is_empty()&&v.len()<=maximum_path).ok_or("E_TYPE: physical parameter identity")?;
        if !ids.insert(id){return Err("E_TYPE: duplicate physical parameter identity".into());}
        let current=real(&parameter["value"])?;let rows=list(parameter,"targets")?;if rows.is_empty(){return Err("E_TYPE: inverse parameter has no actual physical target".into());}
        target_count=target_count.checked_add(rows.len()).ok_or("E_LIMIT: physical target count")?;if target_count>maximum_targets{return Err("E_LIMIT: physical target count".into());}
        for target in rows{b.charge(4,c)?;let path=target["path"].as_str().filter(|path|path.len()<=maximum_path&&physical_path(path)).ok_or("E_TYPE: parameter does not address an actual physical scalar")?;
            if !targets.insert(path)||protected.iter().any(|v|v.as_str().is_some_and(|p|overlapping(path,p))){return Err("E_PERMISSION: overlapping or protected physical parameter target".into());}
            let scale=real(&target["scale"])?;if scale==0.{return Err("E_TYPE: zero physical parameter binding".into());}
            let a=finite(real(&parameter["lower"])?*scale+real(&target["offset"])?)?;let z=finite(real(&parameter["upper"])?*scale+real(&target["offset"])?)?;
            if !scalar_domain(path,a.min(z),a.max(z)){return Err("E_TYPE: physical parameter interval leaves its actual material, optical or energy domain".into());}
            let baseline=real(hypothesis["native"].pointer(path).ok_or("E_TYPE: actual physical target missing")?)?;
            if baseline!=finite(current*scale+real(&target["offset"])?)?{return Err("E_INCONSISTENT: initial parameter does not reproduce the original hypothesis exactly".into());}
        }
    }
    for direction in directions{let row=direction.as_array().filter(|v|v.len()==parameters.len()).ok_or("E_TYPE: complete coupled search direction")?;
        let mut nonzero=false;for value in row{b.charge(1,c)?;let v=real(value)?;if v.abs()>1.{return Err("E_TYPE: normalized bounded physical search direction".into());}nonzero|=v!=0.;}
        if !nonzero{return Err("E_TYPE: empty coupled search direction".into());}}
    let mut terms=0usize;for constraint in constraints_{terms=terms.checked_add(if constraint["kind"]=="linear"{list(constraint,"terms")?.len()}else{6}).ok_or("E_LIMIT: physical constraint terms")?;
        if terms>maximum_terms{return Err("E_LIMIT: physical constraint terms".into());}}
    let values=initial(hypothesis)?;check_values(hypothesis,&values)?;
    if !constraints(hypothesis,&values,&hypothesis["native"],b,c)?||!nonsingular(&hypothesis["native"],b,c)?{return Err("E_CONFLICT: original physical hypothesis violates a declared hard constraint".into());}
    Ok(())
}
