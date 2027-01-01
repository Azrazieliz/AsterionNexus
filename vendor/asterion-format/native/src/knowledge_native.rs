//! Domain-native Knowledge operations over immutable authoritative snapshots.
//!
//! Computation produces task state or staged candidate revisions. It never trains
//! a receiver, commits foreign authority, or fabricates absent owned knowledge.
//! Learned producers remain separately owned closures and are invoked through the
//! runtime; these exact/analytic paths do not claim their perceptual competence.
use crate::{derivatives::body, Result};
use serde_json::{json, Map, Value};
use std::collections::{BTreeMap, BTreeSet, VecDeque};
#[cfg(test)]
#[path="native_graph_tests.rs"]mod graph_tests;
#[path="native_written_method_rules.rs"]pub(crate) mod written_rules;
#[path="knowledge_theme_creation.rs"]pub(crate) mod theme_creation;

/// Compile-time owned written-policy evaluator: the authored policy is
/// native program data, not a byte sequence the Creator must regenerate
/// separately for every standard operation. The same six exact rule
/// schemas and byte-anchored evidence semantics as Methodology rewrite.
pub(crate) fn evaluate_written_policy(policy:&Value,case:&Value,native:&Value,b:&mut crate::operative::Budget<'_>)->Result<Value>{
    written_rules::evaluate(policy,case,native,|cost|b.charge(cost,0))
}

pub(crate) fn check_written_policy(policy:&Value,b:&mut crate::operative::Budget<'_>)->Result<()>{
    // Validate the representation, not a fictional/default production case.
    written_rules::evaluate(policy,&Value::Null,&Value::Null,|cost|b.charge(cost,0)).map(|_|())
}


const MAX_ITEMS: usize = 200_000;
const MAX_WORK: usize = 2_000_000;
fn text<'a>(v: &'a Value,k:&str)->Result<&'a str>{
    v[k].as_str().filter(|s|!s.is_empty()&&s.len()<=4096).ok_or_else(||format!("E_TYPE: {k}").into())
}
fn number(v:&Value)->Result<f64>{v.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_TYPE: finite number".into())}
fn array(v:&Value)->Result<&Vec<Value>>{v.as_array().filter(|a|a.len()<=MAX_ITEMS).ok_or_else(||"E_LIMIT: native collection".into())}
fn knowledge<'a>(snapshot:&'a Value,name:&str)->&'a Value{
    snapshot.get("knowledge").and_then(|v|v.get(name))
        .or_else(||snapshot.get("data").and_then(|v|v.get(name)))
        .or_else(||snapshot.get(name)).unwrap_or(&Value::Null)
}
fn object<'a>(snapshot:&'a Value,id:&str)->Result<&'a Value>{
    snapshot["objects"].get(id).map(body).ok_or_else(||format!("E_UNAVAILABLE: native object {id}").into())
}
fn pin(snapshot:&Value)->Value{json!({"namespace":snapshot["namespace"],"revision":snapshot["revision"]})}
fn keyed(value:&Value)->Result<BTreeMap<String,Value>>{
    if let Some(map)=value.as_object(){
        if map.len()>MAX_ITEMS{return Err("E_LIMIT: native map".into());}
        return Ok(map.iter().map(|(k,v)|(k.clone(),v.clone())).collect());
    }
    let mut result=BTreeMap::new();
    for item in array(value)?{
        let id=text(item,"id")?;
        if result.insert(id.to_owned(),item.clone()).is_some(){return Err("E_IDENTITY: duplicate native ID".into());}
    }Ok(result)
}
fn strings(v:&Value)->Result<Vec<String>>{
    if v.is_null(){return Ok(vec![]);}
    array(v)?.iter().map(|v|v.as_str().map(str::to_owned).ok_or_else(||"E_TYPE: native ID".into())).collect()
}
fn v3(v:&Value)->Result<[f64;3]>{let a=array(v)?;if a.len()!=3{return Err("E_SHAPE: 3-vector".into());}Ok([number(&a[0])?,number(&a[1])?,number(&a[2])?])}
fn dot(a:[f64;3],b:[f64;3])->f64{(0..3).map(|i|a[i]*b[i]).sum()}
fn sub(a:[f64;3],b:[f64;3])->[f64;3]{std::array::from_fn(|i|a[i]-b[i])}
fn matrix(v:&Value)->Result<[[f64;4];4]>{
    let a=array(v)?;if a.len()!=4{return Err("E_SHAPE: matrix rows".into());}
    let mut m=[[0.;4];4];for r in 0..4{let row=array(&a[r])?;if row.len()!=4{return Err("E_SHAPE: matrix columns".into());}
        for c in 0..4{m[r][c]=number(&row[c])?;}}
    if m[3]!=[0.,0.,0.,1.]{return Err("E_FRAME: affine homogeneous transform required".into());}Ok(m)
}
fn transform(m:[[f64;4];4],p:[f64;3])->[f64;3]{std::array::from_fn(|r|m[r][3]+(0..3).map(|c|m[r][c]*p[c]).sum::<f64>())}
fn square_matrix(value:&Value,n:usize)->Result<Vec<Vec<f64>>>{
    let rows=array(value)?;if rows.len()!=n||n==0||n>64{return Err("E_SHAPE: bounded native square matrix".into());}
    rows.iter().map(|row|{let row=array(row)?;if row.len()!=n{return Err("E_SHAPE: native matrix row".into());}
        row.iter().map(number).collect()}).collect()
}
/// Deterministic pivoted elimination, with explicit singularity and work bounds.
fn solve_linear(a:Vec<Vec<f64>>,b:Vec<f64>,work:&mut usize)->Result<Vec<f64>>{
    solve_linear_with(a,b,|n|{
        *work=work.checked_add(n).ok_or("E_LIMIT: linear work arithmetic")?;
        if *work>MAX_WORK{return Err("E_RESOURCE: native linear work bound".into());}
        Ok(())
    })
}
fn solve_linear_with(mut a:Vec<Vec<f64>>,mut b:Vec<f64>,mut charge:impl FnMut(usize)->Result<()>)->Result<Vec<f64>>{
    let n=b.len();if n==0||n>128||a.len()!=n||a.iter().any(|r|r.len()!=n){return Err("E_SHAPE: native linear solve".into());}
    let scale=a.iter().flatten().map(|v|v.abs()).fold(0.,f64::max).max(f64::MIN_POSITIVE);
    for k in 0..n{
        charge(0)?;
        let pivot=(k..n).max_by(|i,j|a[*i][k].abs().total_cmp(&a[*j][k].abs())).ok_or("E_SINGULAR: linear pivot")?;
        if a[pivot][k].abs()<=scale*1e-12{return Err("E_UNDERDETERMINED: native constraints have a singular mode".into());}
        a.swap(k,pivot);b.swap(k,pivot);
        for i in k+1..n{let factor=a[i][k]/a[k][k];a[i][k]=0.;
            charge(n-k-1)?;
            for j in k+1..n{a[i][j]-=factor*a[k][j];}
            b[i]-=factor*b[k];}
    }
    let mut x=vec![0.;n];for i in (0..n).rev(){x[i]=(b[i]-(i+1..n).map(|j|a[i][j]*x[j]).sum::<f64>())/a[i][i];}
    if x.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: native linear solve overflow".into());}Ok(x)
}

/// Fit observed semantic landmarks directly in their calibrated native frames.
/// Missing/occluded landmarks are retained as uncertainty; no hidden anatomy is
/// invented by this analytic fit. Learned reconstruction is a separate closure.
pub fn character_fit(snapshot:&Value,q:&Value)->Result<Value>{
    let cancel=std::sync::atomic::AtomicBool::new(false);
    let mut budget=crate::operative::Budget::new(crate::operative::Limits{work:MAX_WORK as u64,..Default::default()},&cancel);
    character_fit_bounded(snapshot,q,&mut budget)
}
pub(crate) fn character_fit_bounded(snapshot:&Value,q:&Value,budget:&mut crate::operative::Budget<'_>)->Result<Value>{
    if q.get("expected").is_some_and(|v|v!=&snapshot["revision"]){return Err("E_REVISION_CONFLICT: Knowledge snapshot changed".into());}
    let start=budget.work;
    let observations=q["observations"].as_array().ok_or("E_TYPE: native landmark observations")?;
    let cap=budget.limits.memory_bytes;
    let observed=crate::native_program::value_bytes(&q["observations"],cap,0)?;
    // Observations are already held by the host. Meter the largest single
    // camera workspace, copied observation evidence and final response
    // projection before grouping; coefficients are solved only for visible rays.
    let _retained=observed.checked_mul(8).and_then(|bytes|bytes.checked_add((observations.len() as u64).checked_mul(2048)?))
        .and_then(|bytes|bytes.checked_add(8192)).filter(|bytes|*bytes<=cap)
        .ok_or("E_RESOURCE_EXHAUSTED: all retained Character correspondence groups exceed the live grant")?;
    budget.charge(observed.div_ceil(32)+1,0)?;
    let mut groups=BTreeMap::<&str,Vec<&Value>>::new();
    for observation in observations{
        budget.charge(1,0)?;
        if observation["evidence"]["revision"].as_str().is_none(){return Err("E_EVIDENCE: unpinned landmark observation".into());}
        groups.entry(text(observation,"feature")?).or_default().push(observation);
    }
    let maximum=q["iterations"].as_u64().unwrap_or(32).min(128) as usize;
    let tolerance=q["tolerance"].as_f64().unwrap_or(1e-8);let huber=q["robustThreshold"].as_f64().unwrap_or(2.5);
    if tolerance<=0.||!tolerance.is_finite()||huber<=0.||!huber.is_finite(){return Err("E_RANGE: correspondence fitting tolerance".into());}
    let mut results=Vec::new();
    for(feature,views)in groups{
        budget.charge(views.len() as u64+1,0)?;
        let visible=views.iter().filter(|v|v["visibility"]=="visible").copied().collect::<Vec<_>>();
        if visible.len()<2{results.push(json!({"feature":feature,"state":"underdetermined","reason":"fewer-than-two-visible-views","observations":views}));continue;}
        let frame=text(visible[0],"frame")?;
        if visible.iter().any(|v|v["frame"]!=frame){return Err("E_FRAME: camera calibration world frames differ".into());}
        let mut cameras=Vec::new();let mut a=vec![vec![0.;3];3];let mut b=vec![0.;3];
        for view in &visible{
            budget.charge(48,0)?;
            let rows=array(&view["projection"])?;if rows.len()!=3{return Err("E_SHAPE: projective camera".into());}
            let mut p=[[0.;4];3];for r in 0..3{let row=array(&rows[r])?;if row.len()!=4{return Err("E_SHAPE: camera row".into());}
                for c in 0..4{p[r][c]=number(&row[c])?;}}
            let pixel=array(&view["pixel"])?;if pixel.len()!=2{return Err("E_SHAPE: image landmark".into());}
            let uv=[number(&pixel[0])?,number(&pixel[1])?];let sigma=number(&view["sigmaPixels"])?;
            if sigma<=0.{return Err("E_RANGE: landmark uncertainty".into());}
            for r in 0..2{let row: [f64;3]=std::array::from_fn(|c|p[r][c]-uv[r]*p[2][c]);let rhs=uv[r]*p[2][3]-p[r][3];
                let norm=dot(row,row).sqrt().max(f64::EPSILON)*sigma;
                for i in 0..3{b[i]+=row[i]*rhs/(norm*norm);for j in 0..3{a[i][j]+=row[i]*row[j]/(norm*norm);}}
            }cameras.push((p,uv,sigma,*view));
        }
        budget.charge(9,0)?;
        let mut point=match solve_linear_with(a,b,|n|budget.charge(n as u64,0)){
            Ok(p)=>p,
            Err(error) if error.to_string().starts_with("E_UNDERDETERMINED:")=>{
                results.push(json!({"feature":feature,"state":"underdetermined","reason":error.to_string(),"observations":views}));continue;
            },
            Err(error)=>return Err(error),
        };
        let mut information=vec![vec![0.;3];3];let mut converged=false;let mut residuals=Vec::new();
        for iteration in 0..=maximum{
            let mut h=vec![vec![0.;3];3];let mut g=vec![0.;3];residuals.clear();
            for(p,uv,sigma,view)in &cameras{
                budget.charge(36,0)?;
                let projected:[f64;3]=std::array::from_fn(|r|p[r][3]+(0..3).map(|c|p[r][c]*point[c]).sum::<f64>());
                if projected[2].abs()<1e-12{return Err("E_VISIBILITY: landmark on camera plane".into());}
                let residual=[projected[0]/projected[2]-uv[0],projected[1]/projected[2]-uv[1]];
                let distance=(residual[0]*residual[0]+residual[1]*residual[1]).sqrt();
                let robust=(huber/(distance/sigma).max(huber)).min(1.);let weight=robust/(sigma*sigma);
                for r in 0..2{let jac:[f64;3]=std::array::from_fn(|c|(p[r][c]*projected[2]-projected[r]*p[2][c])/(projected[2]*projected[2]));
                    for i in 0..3{g[i]-=weight*jac[i]*residual[r];for j in 0..3{h[i][j]+=weight*jac[i]*jac[j];}}}
                residuals.push(json!({"evidence":view["evidence"],"pixels":residual,"normalized":distance/sigma,"robustWeight":robust}));
                budget.check()?;
            }
            information=h.clone();if iteration==maximum||converged{break;}
            budget.charge(9,0)?;
            let delta=solve_linear_with(h,g,|n|budget.charge(n as u64,0))?;let step=delta.iter().map(|v|v*v).sum::<f64>().sqrt();
            for d in 0..3{point[d]+=delta[d];}
            if point.iter().any(|value|!value.is_finite()){return Err("E_NUMERIC: landmark fit overflow".into());}
            if step<=tolerance{converged=true;}
        }
        results.push(json!({"feature":feature,"position":point,"frame":frame,"information":information,
            "residuals":residuals,"state":if converged{"fitted"}else{"iteration-bound"},"observations":views}));
    }
    Ok(json!({"pin":pin(snapshot),"features":results,"scope":"candidate-native-correspondence","work":budget.work.checked_sub(start).ok_or("E_INTERNAL: Character fit budget clock")?,
        "canonicalMutation":false,"hiddenFeaturesInferred":false}))
}
fn dependents(items:&BTreeMap<String,Value>,changed:&BTreeSet<String>)->Result<BTreeSet<String>>{
    let mut result=changed.clone();let mut queue:VecDeque<_>=changed.iter().cloned().collect();
    let mut reverse:BTreeMap<String,Vec<String>>=BTreeMap::new();
    for (id,item) in items{for d in strings(&item["dependencies"])?{reverse.entry(d).or_default().push(id.clone());}}
    while let Some(id)=queue.pop_front(){if let Some(next)=reverse.get(&id){for n in next{if result.insert(n.clone()){queue.push_back(n.clone());}}}}
    Ok(result)
}
fn order(items:&BTreeMap<String,Value>)->Result<Vec<String>>{
    let mut incoming=BTreeMap::<String,usize>::new();let mut next=BTreeMap::<String,Vec<String>>::new();
    for (id,item) in items{
        let deps: BTreeSet<_>=strings(&item["dependencies"])?.into_iter().collect();
        if deps.iter().any(|d|!items.contains_key(d)){return Err("E_UNAVAILABLE: native dependency".into());}
        incoming.insert(id.clone(),deps.len());for dep in deps{next.entry(dep).or_default().push(id.clone());}
    }
    let mut ready:BTreeSet<_>=incoming.iter().filter(|(_,n)|**n==0).map(|(id,_)|id.clone()).collect();
    let mut result=Vec::new();
    while let Some(id)=ready.pop_first(){result.push(id.clone());if let Some(children)=next.get(&id){for child in children{
        let count=incoming.get_mut(child).ok_or("E_DEPENDENCY")?;*count-=1;if *count==0{ready.insert(child.clone());}
    }}}
    if result.len()!=items.len(){return Err("E_CONFLICT: cyclic native dependencies".into());}Ok(result)
}

pub fn character_correspondence(snapshot:&Value,q:&Value)->Result<Value>{
    let character=knowledge(snapshot,"character");let feature=text(q,"feature")?;
    let features=keyed(&character["features"])?;
    let feature_record=features.get(feature).ok_or("E_UNAVAILABLE: Character feature")?;
    let mut matches=Vec::new();
    for edge in array(&character["correspondences"])?{
        if edge["feature"]!=feature{continue;}
        if q.get("representation").is_some()&&edge["representation"]!=q["representation"]{continue;}
        let id=text(edge,"representation")?;
        let native=object(snapshot,id)?;
        matches.push(json!({"feature":feature,"representation":id,"locator":edge["locator"],
            "frame":edge["frame"],"tolerance":edge["tolerance"],"scope":edge["scope"],
            "visibility":edge["visibility"],"evidence":edge["evidence"],"native":native}));
    }
    let assertions=if let Some(rows)=snapshot["assertions"].as_array(){rows.iter().collect::<Vec<_>>()}
        else{snapshot["assertions"].as_object().map(|m|m.values().collect::<Vec<_>>()).unwrap_or_default()};
    let assertions=assertions.into_iter().filter(|row|body(row)["subject"]==feature).cloned().collect::<Vec<_>>();
    Ok(json!({"pin":pin(snapshot),"feature":feature_record,"assertions":assertions,"correspondences":matches,
        "state":if matches.is_empty(){"unavailable-correspondence"}else{"resolved"},"receiverModified":false}))
}

/// Skinning changes task geometry only; canonical bind buffers and identities stay pinned.
pub fn character_deform(snapshot:&Value,q:&Value)->Result<Value>{
    let cancel=std::sync::atomic::AtomicBool::new(false);
    let mut b=crate::operative::Budget::new(crate::operative::Limits::default(),&cancel);
    character_deform_bounded(snapshot,q,&mut b)
}
pub(crate) fn character_deform_bounded(snapshot:&Value,q:&Value,b:&mut crate::operative::Budget<'_>)->Result<Value>{
    if q.get("expected").is_some_and(|v|v!=&snapshot["revision"]){return Err("E_REVISION_CONFLICT: Knowledge snapshot changed".into());}
    let id=text(q,"mesh")?;let mesh=object(snapshot,id)?;
    let vertices=mesh["vertices"].as_array().ok_or("E_TYPE: native skin vertices")?;
    let weights=mesh["skinWeights"].as_array().ok_or("E_TYPE: native skin weights")?;
    if weights.len()!=vertices.len(){return Err("E_SHAPE: vertex skin weights".into());}
    b.check()?;
    let memory=b.limits.memory_bytes;
    let mesh_bytes=crate::native_program::value_bytes(mesh,memory,0)?;
    let transform_bytes=crate::native_program::value_bytes(&q["transforms"],memory,0)?;
    let workspace=mesh_bytes.checked_add(transform_bytes.checked_mul(3).ok_or("E_LIMIT: skin pose workspace")?)
        .and_then(|v|v.checked_add((vertices.len()as u64).checked_mul(256)?))
        .and_then(|v|v.checked_add(8192)).filter(|v|*v<=memory)
        .ok_or("E_RESOURCE_EXHAUSTED: Character pose and output workspace")?;
    b.charge(transform_bytes.div_ceil(32)+1,0)?;
    let transforms=keyed(&q["transforms"])?;let mut matrices=BTreeMap::new();
    for(joint,value)in transforms{b.charge(16,0)?;matrices.insert(joint,matrix(value.get("matrix").unwrap_or(&value))?);}
    let mut out=Vec::new();out.try_reserve_exact(vertices.len())?;
    for(vertex,influences)in vertices.iter().zip(weights){
        b.charge(1,0)?;
        let p=v3(vertex)?;let influences=array(influences)?;
        if influences.is_empty()||influences.len()>64{return Err("E_LIMIT: skin influences".into());}
        let mut total=0.;let mut point=[0.;3];
        for influence in influences{
            b.charge(24,0)?;
            let weight=number(&influence["weight"])?;
            if !(0. ..=1.).contains(&weight){return Err("E_RANGE: skin weight".into());}
            let joint=text(influence,"joint")?;let matrix=*matrices.get(joint).ok_or("E_UNAVAILABLE: joint transform")?;
            let transformed=transform(matrix,p);for d in 0..3{point[d]+=weight*transformed[d];}total+=weight;
        }
        if (total-1.).abs()>1e-8{return Err("E_INVARIANT: skin weights must sum to one".into());}
        if point.iter().any(|n|!n.is_finite()){return Err("E_NUMERIC: deformation overflow".into());}out.push(point);
    }
    b.charge(mesh_bytes.div_ceil(64)+1,0)?;
    let mut result=mesh.clone();result["vertices"]=json!(out);
    let mut free=memory.checked_sub(workspace).ok_or("E_RESOURCE_EXHAUSTED: Character anchor workspace")?;
    let mut anchors=Vec::new();
    if let Some(edges)=knowledge(snapshot,"character")["correspondences"].as_array(){for edge in edges{
        b.charge(1,0)?;
        if edge["representation"]!=id||edge["locator"]["kind"]!="triangle-barycentric"{continue;}
        let extent=crate::native_program::value_bytes(edge,free,0)?.checked_add(512).ok_or("E_LIMIT: pose anchor extent")?;
        free=free.checked_sub(extent).ok_or("E_RESOURCE_EXHAUSTED: Character anchor workspace")?;
        b.charge(extent.div_ceil(32)+1,0)?;
        let triangle=edge["locator"]["triangle"].as_u64().ok_or("E_TYPE: correspondence triangle")? as usize;
        let face=mesh["faces"].as_array().and_then(|a|a.get(triangle)).ok_or("E_RANGE: correspondence triangle")?;
        let face=array(face)?;let bary=v3(&edge["locator"]["barycentric"])?;
        if face.len()!=3||bary.iter().any(|v|*v<0.)||(bary.iter().sum::<f64>()-1.).abs()>1e-8{return Err("E_INVARIANT: barycentric locator".into());}
        let mut position=[0.;3];for j in 0..3{let i=face[j].as_u64().ok_or("E_TYPE: vertex index")? as usize;
            let p=out.get(i).ok_or("E_RANGE: vertex index")?;for d in 0..3{position[d]+=bary[j]*p[d];}}
        anchors.push(json!({"feature":edge["feature"],"position":position,"frame":q["frame"],"source":edge}));
    }}
    Ok(json!({"pin":pin(snapshot),"mesh":id,"native":result,"anchors":anchors,"scope":"task-state","receiverModified":false}))
}

/// The score interval is declared by this exact Methodology. Historical
/// files without an explicit interval keep the original signed scale.
fn methodology_control_interval(control:&Value)->Result<(f64,f64)>{
    let lower=control.get("minimum").map(number).transpose()?.unwrap_or(-100.);
    let upper=control.get("maximum").map(number).transpose()?.unwrap_or(100.);
    if lower>upper||!(upper-lower).is_finite(){return Err("E_TYPE: signed creative control interval".into())}
    Ok((lower,upper))
}
/// Signed parabolic mapping is explicit calibration, never inferred owner history.
pub fn control_value(control:&Value,s:f64)->Result<Value>{
    let (lower,upper)=methodology_control_interval(control)?;
    if !(lower..=upper).contains(&s){return Err("E_RANGE: creative control outside its signed interval".into());}
    let calibration=&control["calibration"];
    let (value,origin)=match calibration["kind"].as_str(){
        Some("signed-parabolic")|None=>(s*s.abs()/100.,"checkpoint19-symmetric-default"),
        Some("source-polynomial")=>{
            if calibration["sourceRevision"].as_str().is_none_or(str::is_empty){return Err("E_EVIDENCE: unpinned historical calibration".into());}
            let coefficients=array(&calibration["coefficients"])?;if coefficients.len()!=3{return Err("E_SHAPE: quadratic coefficients".into());}
            (number(&coefficients[0])?*s*s+number(&coefficients[1])?*s+number(&coefficients[2])?,"source-pinned")
        },
        _=>return Err("E_UNSUPPORTED: control calibration".into()),
    };
    if !value.is_finite(){return Err("E_NUMERIC: finite Methodology calibration".into())}
    Ok(json!({"input":s,"value":value,"units":control["units"],"calibrationOrigin":origin,
        "historicalCalibrationRecovered":origin=="source-pinned"}))
}
/// Exact ordinary Methodology control ABI. "X" deliberately remains an
/// unconstrained authored property, never a hidden score or numeric zero.
pub(crate) fn evaluate_methodology_control(control:&Value,score:&Value)->Result<Value>{
    // The historical compiler establishes the calibration even when the
    // requested property is autonomous.
    if !control.is_object()||control.get("calibration").is_some_and(|v|!v.is_object())||
        control["calibration"].get("kind").is_some_and(|v|!v.is_string())||
        control["calibration"]["kind"]=="source-polynomial"&&
            control["calibration"]["sourceRevision"].as_str().is_none_or(str::is_empty){
        return Err("E_TYPE: actual Methodology control calibration".into());
    }
    let(lower,upper)=methodology_control_interval(control)?;
    let mut anchors=vec![lower,lower+(upper-lower)*0.25,lower+(upper-lower)*0.5,lower+(upper-lower)*0.75,upper];
    if lower<=0.&&upper>=0.{anchors.push(0.)}
    // As in the signed compiler, include any interior polynomial turning
    // point; an autonomous choice must not bypass calibration validation.
    if control["calibration"]["kind"]=="source-polynomial"{
        let coefficients=array(&control["calibration"]["coefficients"])?;
        if coefficients.len()!=3{return Err("E_SHAPE: quadratic coefficients".into())}
        let a=number(&coefficients[0])?;let z=number(&coefficients[1])?;
        if a!=0.{let turning=(-0.5*z)/a;if turning>lower&&turning<upper{anchors.push(turning)}}
    }
    for anchor in anchors{control_value(control,anchor)?;}
    if score=="X"{
        if control["autonomous"]==false{return Err("E_PERMISSION: fixed signed creative control".into())}
        return Ok(json!({"value":"X","input":"X","units":control["units"],
        "calibrationOrigin":"autonomous-native-construction","historicalCalibrationRecovered":false}));}
    let s=number(score)?;
    let mut result=control_value(control,s)?;
    let output=result["value"].as_f64().filter(|v|v.is_finite()).ok_or("E_NUMERIC: finite Methodology control output")?;
    if result["calibrationOrigin"]=="checkpoint19-symmetric-default"{
        let inverse=if output<0.0{-10.0}else{10.0}*libm::sqrt(output.abs());
        // Preserve the exact inverse check while allowing roundoff at
        // genuinely larger authored domains (not an absolute -100..100 ABI).
        if (s-inverse).abs()>1e-10f64.max(s.abs()*8.*f64::EPSILON){return Err("E_PREDICATE: signed-parabolic-inverse-score".into());}
    }
    // Preserve the actual numeric input kind, as the existing static
    // program does; only the mapping uses the numerical scalar.
    result["input"]=score.clone();
    Ok(result)
}
struct Random(u64);
impl Random{
    fn next(&mut self)->u64{self.0=self.0.wrapping_add(0x9e3779b97f4a7c15);let mut z=self.0;
        z=(z^(z>>30)).wrapping_mul(0xbf58476d1ce4e5b9);z=(z^(z>>27)).wrapping_mul(0x94d049bb133111eb);z^(z>>31)}
    fn choose(&mut self,n:usize)->Result<usize>{if n==0{return Err("E_INFEASIBLE: empty selection pool".into());}
        let n=n as u64;let threshold=n.wrapping_neg()%n;loop{let r=self.next();if r>=threshold{return Ok((r%n) as usize);}}}
}
fn taxonomy_nodes(taxonomy:&Value)->Result<BTreeMap<String,Value>>{
    let mut nodes=keyed(&taxonomy["nodes"])?;
    for field in ["entries","leaves"]{if taxonomy[field].is_object()||taxonomy[field].is_array(){
        for(id,entry)in keyed(&taxonomy[field])?{
            if nodes.contains_key(&id){return Err("E_IDENTITY: taxonomy branch/leaf collision".into());}
            let mut entry=entry;entry["kind"]=json!("leaf");entry["id"]=json!(id);nodes.insert(id,entry);
        }
    }}
    Ok(nodes)
}
fn selectable_leaf(node:&Value,id:&str)->bool{
    node["kind"]=="leaf"||node["selectable"]==true||
        (id.starts_with("SC")&&node.get("children").is_none()&&node.get("leaves").is_none())
}
#[path="native_methodology_slots.rs"]mod slots;
fn normalized_name(value:&str)->String{value.split_whitespace().collect::<Vec<_>>().join(" ").to_lowercase()}
fn fixed_eligible(node:&Value,id:&str,excluded:&BTreeSet<String>)->bool{
    selectable_leaf(node,id)&&!excluded.contains(id)&&node["canonical"]!=false&&node["eligible"]!=false&&node["selectable"]!=false
}
fn target_pool(nodes:&BTreeMap<String,Value>,targets:&[String],excluded:&BTreeSet<String>,b:&mut crate::operative::Budget<'_>)->Result<Vec<String>>{
    // A shared subtree is visited once per requested pool, not once for
    // every path through it. Active and finished are distinct: a cycle is
    // still a defect even when another path reaches a valid concept.
    let mut stack=targets.iter().map(|id|(id.clone(),false)).collect::<Vec<_>>();
    let mut active=BTreeSet::new();let mut done=BTreeSet::new();
    let mut pool=BTreeSet::new();
    while let Some((id,leaving))=stack.pop(){
        b.charge(1,0)?;
        if leaving{active.remove(&id);done.insert(id);continue}
        if done.contains(&id){continue}
        if !active.insert(id.clone()){return Err("E_CONFLICT: taxonomy cycle".into())}
        let node=nodes.get(&id).ok_or("E_UNAVAILABLE: taxonomy branch or leaf")?;
        let leaf=selectable_leaf(node,&id);
        if fixed_eligible(node,&id,excluded)&&node["delegatedEligible"]!=false{
            pool.insert(id.clone());
        }
        stack.push((id,true));
        if leaf{continue}
        for key in ["leaves","children"]{
            let ids=strings(&node[key])?;
            b.charge(ids.len()as u64+1,0)?;
            for item in ids{
                if key=="leaves"&&!selectable_leaf(nodes.get(&item).ok_or("E_UNAVAILABLE: taxonomy leaf definition")?,&item){
                    return Err("E_TYPE: branch listed as selectable leaf".into())
                }
                stack.push((item,false));
            }
        }
    }
    Ok(pool.into_iter().collect())
}
/// Compact signed views for the chooser. They are scoped query choices, not
/// canonical branches. Each exact eligible pool is measured independently.
pub(crate) fn methodology_views(methodology:&Value,b:&mut crate::operative::Budget<'_>)->Result<Value>{
    let taxonomy=&methodology["taxonomy"];
    let nodes=taxonomy_nodes(taxonomy)?;
    let excluded:BTreeSet<_>=strings(&taxonomy["excludedLeaves"])?.into_iter()
        .chain(strings(&methodology["selectionPolicy"]["excludedLeaves"])?).collect();
    let mut ids=BTreeSet::new();let mut result=Vec::new();
    for row in ["domains","aliases","semanticLexicon"].into_iter().flat_map(|key|taxonomy[key].as_array().into_iter().flatten()){
        let Some(id)=row["id"].as_str()else{continue};
        if id.is_empty()||nodes.contains_key(id)||!ids.insert(id){return Err("E_IDENTITY: distinct exact scoped Methodology view".into())}
        let targets=strings(&row["targets"])?;
        if targets.is_empty(){return Err("E_REFERENT: authored Methodology view has no actual targets".into())}
        let mut pool=target_pool(&nodes,&targets,&excluded,b)?;
        let leaf=row["kind"]=="leaf";
        if leaf{
            for target in &targets{
                if nodes.get(target).is_some_and(|node|fixed_eligible(node,target,&excluded))&&!pool.contains(target){pool.push(target.clone());}
            }
        }
        let name=row["name"].as_str().or_else(||row["terms"].as_array().and_then(|terms|terms.first()).and_then(Value::as_str)).unwrap_or(id);
        result.push(json!({"id":id,"name":name,"targets":targets,"terms":row["terms"],"kind":if leaf{"leaf"}else{"constrained"},
            "eligibleCount":pool.len(),"fixedTarget":if leaf&&pool.len()==1{json!(pool[0])}else{Value::Null}}));
    }
    Ok(json!(result))
}
/// A lexical lookup preserves every compound qualifier. An unresolved semantic
/// interpretation is returned for the owned reasoner, never silently broadened.
fn named_pools(taxonomy:&Value,nodes:&BTreeMap<String,Value>,query:&str,branch_first:bool,
               excluded:&BTreeSet<String>,b:&mut crate::operative::Budget<'_>)->Result<Vec<Value>>{
    let name=normalized_name(query);let mut branches=Vec::new();let mut leaf_names=Vec::new();
    let mut retained=0u64;
    let mut keep=|row:&Value,b:&mut crate::operative::Budget<'_>|->Result<()>{
        let bytes=crate::native_program::value_bytes(row,b.limits.memory_bytes,0)?;
        retained=retained.checked_add(bytes).filter(|n|*n<=b.limits.memory_bytes/16)
            .ok_or("E_RESOURCE_EXHAUSTED: Methodology clarification alternatives")?;
        b.charge(bytes.div_ceil(32)+1,0)
    };
    for(id,node)in nodes{
        b.charge(1,0)?;
        if normalized_name(id)==name||node["name"].as_str().is_some_and(|s|normalized_name(s)==name){
            let pool=if selectable_leaf(node,id){
                if fixed_eligible(node,id,excluded){vec![id.clone()]}else{Vec::new()}
            }else{target_pool(nodes,std::slice::from_ref(id),excluded,b)?};
            let row=json!({"label":node["name"],"targets":[id],"pool":pool});
            keep(&row,b)?;
            if selectable_leaf(node,id){leaf_names.push(row);}else{branches.push(row);}
        }
    }
    for field in ["aliases","domains","semanticLexicon"]{if let Some(records)=taxonomy[field].as_array(){for record in records{
        b.charge(1,0)?;
        let matches=record["id"].as_str().is_some_and(|s|normalized_name(s)==name)||
            record["name"].as_str().is_some_and(|s|normalized_name(s)==name)||
            strings(&record["terms"])?.iter().any(|s|normalized_name(s)==name);
        if matches{
            let targets=strings(&record["targets"])?;let mut pool=target_pool(nodes,&targets,excluded,b)?;
            if record["kind"]=="leaf"{for id in &targets{
                if nodes.get(id).is_some_and(|node|fixed_eligible(node,id,excluded))&&!pool.contains(id){pool.push(id.clone());}
            }pool.sort();}
            let row=json!({"label":record.get("name").cloned().unwrap_or_else(||json!(query)),"targets":targets,"pool":pool});
            keep(&row,b)?;
            if record["kind"]=="leaf"{leaf_names.push(row);}else{branches.push(row);}
        }
    }}}
    let mut found=if branch_first{if branches.is_empty(){leaf_names}else{branches}}
        else if leaf_names.is_empty(){branches}else{leaf_names};
    let mut pools=BTreeSet::new();found.retain(|row|pools.insert(row["pool"].to_string()));Ok(found)
}
/// Optional authored selection modes. Existing signed files without this
/// declaration keep their historical selection law; new methods may require
/// canonical selection only, without random or textual fallback.
pub(crate) fn methodology_selection_kinds(policy:&Value)->Result<Option<BTreeSet<&str>>>{
    let Some(value)=policy.get("allowedKinds")else{return Ok(None)};
    let rows=value.as_array().ok_or("E_TYPE: signed Methodology selection kinds")?;
    let mut kinds=BTreeSet::new();
    for row in rows{
        let kind=row.as_str().filter(|v|matches!(*v,"fixed"|"constrained"|"wildcard"|"literal"))
            .ok_or("E_TYPE: signed Methodology selection kind")?;
        if !kinds.insert(kind){return Err("E_TYPE: duplicate signed Methodology selection kind".into())}
    }
    Ok(Some(kinds))
}
fn structured_selection_kind(row:&Value)->Option<&str>{
    match row["kind"].as_str()?{
        "fixed" if row["openLiteral"]==true=>Some("literal"),
        "branch"=>Some("constrained"),
        kind=>Some(kind)
    }
}
/// Enforce the authored modes at native admission as well as in the owned
/// selector's compiled operation. No stale imported form may reintroduce a
/// random draw or open literal into a fixed-selection Methodology.
pub(crate) fn validate_methodology_selection(policy:&Value,rows:&Value)->Result<()>{
    let Some(kinds)=methodology_selection_kinds(policy)?else{return Ok(())};
    let rows=rows.as_array().ok_or("E_TYPE: signed Methodology concept selection")?;
    for row in rows{
        let kind=structured_selection_kind(row).ok_or("E_TYPE: structured Methodology selection")?;
        if !kinds.contains(kind){return Err("E_SCOPE: selection kind is not declared by this Methodology".into())}
        if kind!="wildcard"&&row["value"].as_str().is_none_or(|v|v.trim().is_empty()){
            return Err("E_TYPE: selected Methodology identity".into())
        }
    }
    Ok(())
}
pub fn methodology_select(snapshot:&Value,q:&Value)->Result<Value>{
    let cancel=std::sync::atomic::AtomicBool::new(false);
    let mut b=crate::operative::Budget::new(crate::operative::Limits{work:MAX_WORK as u64,..Default::default()},&cancel);
    methodology_select_bounded(snapshot,q,&mut b)
}
pub(crate) fn methodology_select_bounded(snapshot:&Value,q:&Value,b:&mut crate::operative::Budget<'_>)->Result<Value>{
    if q.get("expected").is_some_and(|v|v!=&snapshot["revision"]){return Err("E_REVISION_CONFLICT: Knowledge snapshot changed".into())}
    let methodology=knowledge(snapshot,"methodology");let taxonomy=&methodology["taxonomy"];
    let cap=b.limits.memory_bytes;
    let source=crate::native_program::value_bytes(methodology,cap,0)?;
    if source>cap/8{return Err("E_RESOURCE_EXHAUSTED: Methodology selector workspace".into())}
    b.charge(source.div_ceil(32)+1,0)?;
    let nodes=taxonomy_nodes(taxonomy)?;
    let selections=q["selections"].as_array().ok_or("E_TYPE: Methodology selection")?;
    let policy=&methodology["selectionPolicy"];
    validate_methodology_selection(policy,&q["selections"])?;
    let min_terms=policy.get("minimumTerms").map(|n|n.as_u64()
        .ok_or("E_TYPE: signed Methodology minimum multiplicity")).transpose()?
        .unwrap_or(if policy["phaseOnePopulation"]==15{2}else if policy["grandConvergence"].is_object(){0}else{1});
    let max_terms=policy.get("maximumTerms").map(|n|n.as_u64().filter(|v|*v>=min_terms)
        .ok_or("E_TYPE: signed Methodology maximum multiplicity")).transpose()?;
    if (selections.len()as u64)<min_terms||max_terms.is_some_and(|limit|selections.len()as u64>limit){return Err("E_LIMIT: methodology selection multiplicity".into());}
    let count=usize::try_from(q["count"].as_u64().filter(|n|*n>0).ok_or("E_LIMIT: candidate count")?)?;
    let fixed=policy.get("fixedCount").map(|n|n.as_u64().filter(|v|*v>0)
        .ok_or("E_TYPE: signed Methodology population")).transpose()?;
    if policy.get("allowedCounts").and_then(Value::as_array).is_some_and(|allowed|!allowed.iter().any(|n|n.as_u64()==Some(count as u64))){return Err("E_POPULATION: signed allowed Methodology populations".into())}
    if fixed.is_some_and(|n|n!=count as u64){return Err("E_POPULATION: signed Methodology population".into())}
    if methodology["selectionPolicy"]["phaseOnePopulation"]==15&&q["phase"].as_u64().unwrap_or(1)==1&&count!=15{
        return Err("E_POPULATION: this native methodology requires fifteen Phase-1 candidates".into());
    }
    let bindings=selections.len().checked_mul(count).ok_or("E_LIMIT: selection count")? as u64;
    // Zero-selection methods still retain one result record per requested
    // construction and must be bounded by actual workspace, not slot count.
    let work=bindings.checked_add(count as u64).ok_or("E_LIMIT: selection work")?;
    if work>b.limits.work.saturating_sub(b.work)||work>cap/1024{
        return Err("E_RESOURCE_EXHAUSTED: frozen selection work and storage".into())
    }
    let seed=q["seed"].as_u64().ok_or("E_REPLAY: recorded seed required")?;let mut random=Random(seed);
    let roots=strings(&taxonomy["roots"])?;
    let exclusions:BTreeSet<_>=strings(&methodology["selectionPolicy"]["excludedLeaves"])?.into_iter()
        .chain(strings(&taxonomy["excludedLeaves"])?).collect();
    let all=target_pool(&nodes,&roots,&exclusions,b)?;
    let mut pool_bytes=0u64;
    let mut pools=Vec::new();let mut literals=BTreeMap::new();let mut unresolved=Vec::new();
    for (slot,selection) in selections.iter().enumerate(){
        let structured=structured_selection_kind(selection);
        let value=selection["value"].as_str();
        let literal=selection.as_str().or_else(||selection["literal"].as_str()).or_else(||(structured==Some("literal")).then_some(value).flatten());
        if literal.is_some_and(|s|s.trim().is_empty()){return Err("E_TYPE: empty Methodology concept".into())}
        let wildcard=structured==Some("wildcard")||structured.is_none()&&(literal.is_some_and(|s|s.eq_ignore_ascii_case("x"))||selection["wildcard"]==true);
        let constrained=selection["query"].as_str().or_else(||(structured==Some("constrained")).then_some(value).flatten()).or_else(||literal.and_then(|s|{
            if (s.starts_with("X{")||s.starts_with("x{"))&&s.ends_with('}'){Some(&s[2..s.len()-1])}else{None}
        }));
        let id=selection["leaf"].as_str().or_else(||selection["branch"].as_str()).or(literal).or(value);
        let mut pool=if policy.get("allowedKinds").is_some()&&structured==Some("fixed"){
            let id=value.ok_or("E_TYPE: canonical Methodology selection")?;
            if !nodes.get(id).is_some_and(|node|selectable_leaf(node,id)){
                return Ok(json!({"pin":pin(snapshot),"state":"clarification-required","slot":slot,"query":id,"alternatives":[],"reason":"exact-leaf-required","taxonomyUnchanged":true,"seed":seed}));
            }
            if nodes.get(id).is_some_and(|node|fixed_eligible(node,id,&exclusions)){vec![id.to_owned()]}else{Vec::new()}
        }else if policy.get("allowedKinds").is_some()&&structured==Some("constrained"){
            let id=value.ok_or("E_TYPE: canonical Methodology branch")?;
            if nodes.get(id).is_some_and(|node|!selectable_leaf(node,id)){
                target_pool(&nodes,&[id.to_owned()],&exclusions,b)?
            }else{
                // A cross-cutting signed view has an exact stable ID and
                // scoped targets, but is never a new canonical parent.
                let views=["domains","aliases","semanticLexicon"].into_iter().flat_map(|key|taxonomy[key].as_array().into_iter().flatten())
                    .filter(|row|row["id"]==id&&row["kind"]!="leaf").collect::<Vec<_>>();
                let [view]=views.as_slice()else{return Ok(json!({"pin":pin(snapshot),"state":"clarification-required","slot":slot,"query":id,"alternatives":[],"reason":"exact-branch-or-view-required","taxonomyUnchanged":true,"seed":seed}));};
                target_pool(&nodes,&strings(&view["targets"])?,&exclusions,b)?
            }
        }else if policy.get("allowedKinds").is_some()&&structured==Some("literal"){
            let id=value.ok_or("E_TYPE: literal Methodology selection")?;
            if !named_pools(taxonomy,&nodes,id,false,&exclusions,b)?.is_empty(){
                return Ok(json!({"pin":pin(snapshot),"state":"clarification-required","slot":slot,"query":id,"alternatives":[],"reason":"canonical-identity-not-literal","taxonomyUnchanged":true,"seed":seed}));
            }
            let fragment=selection.get("operativeFragment").cloned().unwrap_or(Value::Null);
            if fragment.is_null(){unresolved.push(json!({"slot":slot,"literal":id,"obligation":"construct-scoped-operative-fragment"}));}
            if literals.get(id).is_some_and(|prior|prior!=&fragment){return Err("E_CONFLICT: one literal has different operative fragments".into())}
            literals.insert(id.to_owned(),fragment);vec![id.to_owned()]
        }else if let Some(query)=constrained{
            let alternatives=named_pools(taxonomy,&nodes,query,true,&exclusions,b)?;
            if alternatives.len()!=1{return Ok(json!({"pin":pin(snapshot),"state":"clarification-required","slot":slot,
                "query":query,"alternatives":alternatives,"reason":if alternatives.is_empty(){"semantic-branch-interpretation-required"}else{"materially-different-eligible-pools"},
                "consumedQualifiers":false,"taxonomyUnchanged":true,"seed":seed}));}
            strings(&alternatives[0]["pool"])?
        }else if wildcard{all.clone()}else if let Some(id)=id{
            let alternatives=named_pools(taxonomy,&nodes,id,selection.get("branch").is_some(),&exclusions,b)?;
            if alternatives.len()>1{return Ok(json!({"pin":pin(snapshot),"state":"clarification-required","slot":slot,
                "query":id,"alternatives":alternatives,"taxonomyUnchanged":true,"seed":seed}));}
            if let Some(alternative)=alternatives.first(){strings(&alternative["pool"])?}
            else if selection.get("leaf").is_some()||selection.get("branch").is_some(){
                return Ok(json!({"pin":pin(snapshot),"state":"clarification-required","slot":slot,"query":id,
                    "alternatives":[],"reason":"unknown-canonical-concept","taxonomyUnchanged":true,"seed":seed}));
            }else{
                let fragment=selection.get("operativeFragment").cloned().unwrap_or(Value::Null);
                if fragment.is_null(){unresolved.push(json!({"slot":slot,"literal":id,"obligation":"construct-scoped-operative-fragment"}));}
                if literals.get(id).is_some_and(|prior|prior!=&fragment){return Err("E_CONFLICT: one literal has different operative fragments".into())}
                literals.insert(id.to_owned(),fragment);vec![id.to_owned()]
            }
        }else{return Err("E_TYPE: leaf, branch or wildcard selection required".into());};
        pool.retain(|id|!exclusions.contains(id));if pool.is_empty(){return Err("E_INFEASIBLE: no eligible leaves".into());}
        for item in &pool{
            pool_bytes=pool_bytes.checked_add(item.len()as u64+96).filter(|n|*n<=cap/8)
                .ok_or("E_RESOURCE_EXHAUSTED: Methodology selection pools")?;
        }
        pools.push(pool);
    }
    let distinct=methodology["selectionPolicy"]["distinctWithinCandidate"]==true;
    let mut retained=0u64;
    let mut candidates=Vec::new();
    for index in 0..count{
        let mut chosen=BTreeSet::<&str>::new();let mut bindings=Vec::new();
        for (slot,pool) in pools.iter().enumerate(){
            b.charge(pool.len()as u64+1,0)?;
            let reserved=if distinct{
                slots::forced(&pools[slot+1..],&chosen,b)?
                    .ok_or("E_INFEASIBLE: no distinct assignment for the remaining concept slots")?
            }else{BTreeSet::new()};
            let eligible=pool.iter().map(String::as_str)
                .filter(|id|!distinct||!chosen.contains(id)&&!reserved.contains(id)).collect::<Vec<_>>();
            let id=eligible[if eligible.len()==1{0}else{random.choose(eligible.len())?}];chosen.insert(id);
            let literal=literals.contains_key(id);
            let fragment=nodes.get(id).map(|n|&n["fragment"]).or_else(||literals.get(id));
            let mut binding=json!({"slot":slot,"identity":id,"leaf":if literal{Value::Null}else{json!(id)},
                "literal":if literal{json!(id)}else{Value::Null},"pool":pool,"temporaryLiteral":literal,
                "fragment":fragment});
            if distinct{binding["eligiblePool"]=json!(eligible);}
            let size=crate::native_program::value_bytes(&binding,cap,0)?;
            retained=retained.checked_add(size+256).filter(|n|*n<=cap/4).ok_or("E_RESOURCE_EXHAUSTED: frozen Methodology bindings")?;
            b.charge(size.div_ceil(32)+1,0)?;
            bindings.push(binding);
        }
        candidates.push(json!({"index":index,"group":if policy["phaseOnePopulation"]==15&&count==15{json!(index/5)}else{Value::Null},"bindings":bindings,"frozen":true}));
    }
    let mut controls=Map::new();if let Some(values)=q["controls"].as_object(){
        let available=keyed(&methodology["controls"])?;for (id,value) in values{
            let control=available.get(id).ok_or("E_UNAVAILABLE: methodology-specific control")?;
            controls.insert(id.clone(),evaluate_methodology_control(control,value)?);
        }}
    Ok(json!({"pin":pin(snapshot),"seed":seed,"candidates":candidates,"controls":controls,
        "constructionObligations":unresolved,"taxonomyUnchanged":true,"replacementAcrossCandidates":true,
        "status":"bound-selection-not-produced-artwork"}))
}

fn graph_incident(edge:&Value,id:&str)->bool{
    edge["ports"].as_object().is_some_and(|p|p.values().any(|v|v==id||v["object"]==id))
}
fn compatible_ports(a:&Value,b:&Value)->bool{
    ["role","type","units","frame"].iter().all(|k|a.get(*k).is_none()||b.get(*k).is_none()||a[*k]==b[*k])
}
pub(crate) fn has_written_policy(snapshot:&Value)->bool{
    knowledge(snapshot,"methodology").get("writtenPolicy").is_some()
}
/// Apply an owned DPO-style joint production with explicit interface and dangling checks.
pub fn methodology_rewrite(snapshot:&Value,q:&Value)->Result<Value>{
    let flag=std::sync::atomic::AtomicBool::new(false);
    let mut b=crate::operative::Budget::new(crate::operative::Limits::default(),&flag);
    methodology_rewrite_bounded(snapshot,q,&mut b)
}
pub(crate) fn methodology_rewrite_bounded(snapshot:&Value,q:&Value,b:&mut crate::operative::Budget<'_>)->Result<Value>{
    if q.get("expected").is_some_and(|expected|expected!=&snapshot["revision"]){
        return Err("E_REVISION_CONFLICT: Methodology rewrite changed".into());
    }
    let methodology=knowledge(snapshot,"methodology");let rules=keyed(&methodology["rules"])?;
    let rule_id=text(q,"rule")?;let rule=rules.get(rule_id).ok_or("E_UNAVAILABLE: owned production rule")?;
    let mut nodes=keyed(&q["state"]["nodes"])?;let mut edges=keyed(&q["state"]["relations"])?;
    let bindings=q["bindings"].as_object().ok_or("E_TYPE: rewrite bindings")?;
    let pattern=keyed(&rule["left"]["nodes"])?;
    let mut bound=BTreeMap::new();let mut used=BTreeSet::new();
    for (variable,expected) in &pattern{
        let id=bindings[variable].as_str().ok_or("E_TYPE: unmatched pattern variable")?;
        if !used.insert(id.to_owned()){return Err("E_MATCH: node mapping must be injective".into());}
        let actual=nodes.get(id).ok_or("E_MATCH: missing node")?;
        if !compatible_ports(expected,actual){return Err("E_SEMANTIC_INCOMPATIBILITY: rewrite role/unit/frame".into());}
        for (key,value) in expected.as_object().ok_or("E_TYPE: pattern node")?{
            if key!="id"&&key!="ports"&&key!="variables"&&actual.get(key)!=Some(value){return Err("E_MATCH: pattern predicate".into());}
        }bound.insert(variable.clone(),id.to_owned());
    }
    let remove:BTreeSet<_>=strings(&rule["removeNodes"])?.into_iter().map(|v|bound.get(&v).cloned().ok_or("E_MATCH: removal variable"))
        .collect::<std::result::Result<_,_>>()?;
    let left_relations=keyed(&rule["left"]["relations"])?;
    let relation_bindings=q["relationBindings"].as_object().ok_or("E_TYPE: rewrite relation bindings")?;
    let mut matched_relations=BTreeMap::new();let mut used_relations=BTreeSet::new();
    for(variable,expected)in &left_relations{
        let id=relation_bindings.get(variable).and_then(Value::as_str).ok_or("E_MATCH: unmatched relation variable")?;
        if !used_relations.insert(id.to_owned()){return Err("E_MATCH: relation mapping must be injective".into());}
        let actual=edges.get(id).ok_or("E_MATCH: missing relation")?;
        for(key,value)in expected.as_object().ok_or("E_TYPE: relation pattern")?{
            if key!="id"&&key!="ports"&&key!="variables"&&actual.get(key)!=Some(value){return Err("E_MATCH: relation predicate".into());}
        }
        let ports=expected["ports"].as_object().ok_or("E_TYPE: pattern relation ports")?;
        for(role,variable)in ports{
            let variable=variable.as_str().ok_or("E_TYPE: relation role variable")?;
            let target=bound.get(variable).ok_or("E_INTERFACE: relation references unmatched node")?;
            if actual["ports"][role]!=*target&&actual["ports"][role]["object"]!=*target{return Err("E_MATCH: typed relation incidence".into());}
        }
        if actual["ports"].as_object().map(Map::len)!=Some(ports.len()){return Err("E_MATCH: relation arity".into());}
        matched_relations.insert(variable.clone(),id.to_owned());
    }
    let edge_removals:BTreeSet<_>=strings(&rule["removeRelations"])?.into_iter()
        .map(|variable|matched_relations.get(&variable).cloned().ok_or("E_MATCH: removal relation variable"))
        .collect::<std::result::Result<_,_>>()?;
    for (id,edge) in &edges{if !edge_removals.contains(id)&&remove.iter().any(|n|graph_incident(edge,n)){
        return Err("E_DANGLING: surviving relation references removed role".into());}}
    for id in &edge_removals{if edges.remove(id).is_none(){return Err("E_MATCH: missing matched relation".into());}}
    for id in &remove{nodes.remove(id);}
    let namespace=text(q,"constructionNamespace")?;let mut new_ids=BTreeMap::new();
    let right=keyed(&rule["right"]["nodes"])?;
    for (variable,value) in &right{
        let id=if let Some(id)=bound.get(variable){if remove.contains(id){return Err("E_INTERFACE: removed node retained on right".into());}id.clone()}
            else{format!("{namespace}/{variable}")};
        if !bound.contains_key(variable)&&nodes.contains_key(&id){return Err("E_IDENTITY: new rewrite ID already exists".into());}
        let mut value=value.clone();value["id"]=json!(id);nodes.insert(id.clone(),value);new_ids.insert(variable.clone(),id);
    }
    let contributions:BTreeSet<_>=strings(&rule["jointConcepts"])?.into_iter().collect();
    let required:BTreeSet<_>=strings(&q["requiredConcepts"])?.into_iter().collect();
    if !required.is_subset(&contributions)||required.len()<2{return Err("E_INTEGRATION: joint rule must exercise all selected concepts".into());}
    let right_edges=keyed(&rule["right"]["relations"])?;
    let mut witness=Vec::new();
    for (local,edge) in right_edges{
        let id=format!("{namespace}/{local}");if edges.contains_key(&id){return Err("E_IDENTITY: rewrite relation collision".into());}
        let mut edge=edge.clone();let ports=edge["ports"].as_object_mut().ok_or("E_TYPE: relation ports")?;
        for value in ports.values_mut(){let variable=value.as_str().ok_or("E_TYPE: relation variable")?;
            *value=json!(new_ids.get(variable).or_else(||bound.get(variable)).ok_or("E_INTERFACE: unknown relation role")?);}
        edge["id"]=json!(id);witness.push(id.clone());edges.insert(id,edge);
    }
    let scale=text(rule,"scale")?;if !matches!(scale,"macro"|"meso"|"micro"){return Err("E_TYPE: construction scale".into());}
    let native=json!({"nodes":nodes,"relations":edges});
    let evaluation=methodology.get("writtenPolicy").map(|policy|
        written_rules::evaluate(policy,&q["case"],&native,|cost|b.charge(cost,0))).transpose()?;
    if let Some(rejected)=evaluation.as_ref().filter(|v|v["constraintsSatisfied"]!=true){
        // A Laboratory can explain why an authored rule rejected the
        // proposal, but no rejected native candidate escapes this call.
        return Ok(json!({"pin":pin(snapshot),"status":"written-constraints-blocked",
            "production":rule_id,"native":null,"writtenEvaluation":rejected,"receiverModified":false}));
    }
    let mut result=json!({"pin":pin(snapshot),"native":native,"production":rule_id,"scale":scale,
        "jointConcepts":contributions,"witness":{"type":"typed-joint-rewrite","rule":rule_id,"relations":witness,
            "requiredConcepts":required,"nonfactorizationEvidence":rule["nonfactorizationEvidence"]},
        "acceptance":"requires-native-invariants-and-independent-artistic-evaluation","receiverModified":false});
    if let Some(evaluation)=evaluation{result["writtenEvaluation"]=evaluation;}
    Ok(result)
}

pub fn methodology_population(snapshot:&Value,q:&Value)->Result<Value>{
    let methodology=knowledge(snapshot,"methodology");let candidates=array(&q["candidates"])?;
    // This compatibility helper sees caller-projected descriptor maps, not
    // the signed Methodology's actual native construction. It cannot certify
    // a Broad population. The session routes native rows to the owned gate.
    if methodology["selectionPolicy"]["phaseOnePopulation"]==15{
        return Err("E_INCOMPLETE: Broad Phase-1 requires native candidates and the signed methodology.population closure".into());
    }
    let expected=q["requested"].as_u64().ok_or("E_TYPE: requested population")? as usize;
    if candidates.len().checked_mul(candidates.len()).is_none_or(|n|n>MAX_WORK){return Err("E_LIMIT: pairwise population evaluation".into());}
    let descriptors=keyed(&methodology["differentiation"]["descriptors"])?;
    if descriptors.is_empty(){return Err("E_UNAVAILABLE: methodology differentiation semantics".into());}
    let mut failures=Vec::new();let mut pairs=Vec::new();let mut coverage=Vec::new();
    for i in 0..candidates.len(){
        let a=&candidates[i];if a["exactInvariants"]!=true{failures.push(json!({"candidate":i,"code":"E_UNSATISFIED_INVARIANTS"}));}
        if a["integrationEvidence"].is_null(){failures.push(json!({"candidate":i,"code":"E_MISSING_INTEGRATION_EVIDENCE"}));}
        for j in i+1..candidates.len(){let b=&candidates[j];let mut distance=0.;let mut compared=0.;let mut values=Map::new();
            for (id,descriptor) in &descriptors{
                let av=&a["descriptors"][id];let bv=&b["descriptors"][id];
                if av.is_null()||bv.is_null(){failures.push(json!({"pair":[i,j],"descriptor":id,"code":"E_UNOBSERVED_DIVERSITY"}));continue;}
                let d=match descriptor["metric"].as_str(){
                    Some("categorical")=>if av==bv{0.}else{1.},
                    Some("normalized-l2")=>{let aa=array(av)?;let bb=array(bv)?;if aa.len()!=bb.len()||aa.is_empty(){return Err("E_SHAPE: diversity vector".into());}
                        let scale=number(&descriptor["scale"])?;if scale<=0.{return Err("E_RANGE: diversity scale".into());}
                        aa.iter().zip(bb).map(|(x,y)|Ok((number(x)?-number(y)?).powi(2))).collect::<Result<Vec<f64>>>()?.iter().sum::<f64>().sqrt()/scale},
                    Some("set-jaccard")=>{let aa:BTreeSet<_>=strings(av)?.into_iter().collect();let bb:BTreeSet<_>=strings(bv)?.into_iter().collect();
                        let union=aa.union(&bb).count();if union==0{0.}else{1.-aa.intersection(&bb).count() as f64/union as f64}},
                    _=>return Err("E_UNSUPPORTED: native differentiation metric".into()),
                };
                let weight=descriptor["weight"].as_f64().unwrap_or(1.);if !weight.is_finite()||weight<0.{return Err("E_RANGE: descriptor weight".into());}
                distance+=weight*d;compared+=weight;values.insert(id.clone(),json!(d));
            }
            if compared==0.{return Err("E_UNAVAILABLE: no exercised diversity descriptors".into());}distance/=compared;
            let minimum=number(&methodology["differentiation"]["minimumDistance"])?;
            if distance<minimum{failures.push(json!({"pair":[i,j],"code":"E_POPULATION_DUPLICATE","distance":distance,"minimum":minimum}));}
            pairs.push(json!({"pair":[i,j],"distance":distance,"descriptors":values}));
        }
    }
    for(id,descriptor)in &descriptors{
        let minimum=descriptor["minimumDistinct"].as_u64().unwrap_or(1) as usize;
        if minimum==0{return Err("E_RANGE: native coverage minimum".into());}
        let mut values=BTreeSet::new();let mut observed=0usize;
        for candidate in candidates{let value=&candidate["descriptors"][id];if !value.is_null(){
            observed+=1;values.insert(crate::operative::canonical(value)?);
        }}
        if values.len()<minimum||observed!=candidates.len(){failures.push(json!({"descriptor":id,
            "code":"E_INSUFFICIENT_NATIVE_COVERAGE","minimum":minimum,"distinct":values.len(),"observed":observed}));}
        coverage.push(json!({"descriptor":id,"minimum":minimum,"distinct":values.len(),"observed":observed}));
    }
    if candidates.len()!=expected{failures.push(json!({"code":"E_INCOMPLETE_POPULATION","requested":expected,"available":candidates.len()}));}
    Ok(json!({"pin":pin(snapshot),"state":if failures.is_empty(){"native-predicates-satisfied"}else{"incomplete"},
        "failures":failures,"pairs":pairs,"coverage":coverage,"artisticDifferentiation":"requires-independent-comparison","accepted":false}))
}

fn applicability(rule:&Value,version:&Value)->Result<Option<bool>>{
    let Some(conditions)=rule.get("conditions") else{return Ok(Some(true));};
    let mut unknown=false;
    for condition in array(conditions)?{
        let path=text(condition,"path")?;
        if !path.starts_with('/')||path.len()>1024{return Err("E_SCOPE: Theme applicability path".into());}
        let Some(actual)=version.pointer(path) else{unknown=true;continue;};
        if actual.is_null()||actual["status"].as_str().is_some_and(|status|matches!(status,"unknown"|"conflicted"|"missing-evidence"|"unavailable")){
            unknown=true;continue;
        }
        let pass=match condition["operator"].as_str(){
            Some("equals")=>actual==&condition["value"],
            Some("contains")=>actual.as_array().is_some_and(|a|a.contains(&condition["value"])),
            Some("range")=>{let v=number(actual)?;v>=number(&condition["minimum"])?&&v<=number(&condition["maximum"])?},
            _=>return Err("E_UNSUPPORTED: Theme applicability predicate".into()),
        };
        if !pass{return Ok(Some(false));}
    }Ok(if unknown{None}else{Some(true)})
}
fn permits_refinement(shared:&Value,local:&Value)->Result<bool>{
    if local["obligation"]!=Value::Null&&local["obligation"]!=shared["obligation"]{return Ok(false);}
    let policy=&shared["variation"];
    for field in ["scope","dependencies","verification","authority"]{
        if local.get(field).is_some_and(|value|shared.get(field)!=Some(value)){return Ok(false);}
    }
    if policy["mode"]!="extend-role"&&local.get("roles").is_some_and(|value|shared.get("roles")!=Some(value)){return Ok(false);}
    if let Some(parameters)=local["parameters"].as_object(){for(name,value)in parameters{
        if shared["parameters"].get(name)==Some(value){continue;}
        let variation=&policy["parameters"][name];
        let allowed=match variation["mode"].as_str(){
            Some("range")=>{let v=number(value)?;v>=number(&variation["minimum"])?&&v<=number(&variation["maximum"])?},
            Some("alternatives")=>array(&variation["values"])?.contains(value),
            _=>false,
        };if !allowed{return Ok(false);}
    }}
    // A parameter-only refinement still uses the shared main value.
    let inherited_value=local.get("value").unwrap_or(&shared["value"]);
    match policy["mode"].as_str(){
        Some("range")=>{let v=number(inherited_value)?;Ok(v>=number(&policy["minimum"])?&&v<=number(&policy["maximum"])?)}
        Some("alternatives")=>Ok(array(&policy["values"])?.contains(inherited_value)),
        Some("extend-role")=>{
            let allowed:BTreeSet<_>=strings(&policy["roles"])?.into_iter().collect();
            let selected:BTreeSet<_>=strings(&local["roles"])?.into_iter().collect();Ok(selected.is_subset(&allowed)&&
                local.get("value").is_none_or(|value|shared.get("value")==Some(value)))
        },
        Some("fixed")|None=>Ok(local.get("value").is_none_or(|v|v==&shared["value"])),
        _=>Err("E_UNSUPPORTED: Theme refinement policy".into()),
    }
}
fn theme_source(snapshot:&Value)->Result<&Value>{
    let theme=knowledge(snapshot,"theme");if !theme.is_object(){return Err("E_UNAVAILABLE: Theme native authority".into());}Ok(theme)
}
fn theme_components(shared:&Value,local:&Value,kind:&str,conflicts:&mut Vec<Value>)->Result<Map<String,Value>>{
    let mut result:Map<String,Value>=if shared.is_null(){Map::new()}else{keyed(shared)?.into_iter().collect()};
    if !local.is_null(){for(identity,value)in keyed(local)?{
        if result.get(&identity).is_some_and(|existing|existing!=&value){
            conflicts.push(json!({"kind":kind,"identity":identity,"code":"E_SHARED_COMPONENT_SHADOW"}));
        }else{result.insert(identity,value);}
    }}
    if result.len()>MAX_ITEMS{return Err("E_LIMIT: resolved Theme components".into());}
    Ok(result)
}
fn theme_rule_values(applied:&mut Value,local:&Value,extend_roles:bool)->Result<()>{
    if let Some(value)=local.get("value"){applied["value"]=value.clone();}
    if let Some(value)=local.get("roles"){
        if extend_roles{
            let mut roles=strings(&applied["roles"])?;
            for role in strings(value)?{if !roles.contains(&role){roles.push(role);}}
            applied["roles"]=json!(roles);
        }else{applied["roles"]=value.clone();}
    }
    if let Some(local)=local.get("parameters"){
        let mut parameters=applied["parameters"].as_object().cloned().unwrap_or_default();
        for(name,value)in local.as_object().ok_or("E_TYPE: Theme parameter refinement map")?{parameters.insert(name.clone(),value.clone());}
        applied["parameters"]=Value::Object(parameters);
    }
    Ok(())
}
pub fn theme_resolve(snapshot:&Value,q:&Value)->Result<Value>{
    let theme=theme_source(snapshot)?;let versions=keyed(&theme["versions"])?;let id=text(q,"version")?;
    let version=versions.get(id).ok_or("E_UNAVAILABLE: internal Theme version")?;
    if !version["composition"].is_null(){
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut budget=crate::operative::Budget::new(Default::default(),&cancel);
        theme_creation::validate(&version["composition"],&mut budget)?;
    }
    let shared=keyed(&theme["shared"]["rules"])?;let mut resolved=BTreeMap::new();let mut origins=BTreeMap::new();let mut conflicts=Vec::new();
    let refinements=if version["delta"]["refinements"].is_null(){BTreeMap::new()}else{keyed(&version["delta"]["refinements"])?};
    let overrides=if version["delta"]["overrides"].is_null(){BTreeMap::new()}else{keyed(&version["delta"]["overrides"])?};
    for rule_id in order(&shared)?{
        let rule=&shared[&rule_id];
        match applicability(rule,version)?{
            Some(false)=>{origins.insert(rule_id.clone(),json!({"origin":"shared","state":"inapplicable","conditions":rule["conditions"]}));continue;},
            None=>{conflicts.push(json!({"rule":rule_id,"code":"E_UNKNOWN_APPLICABILITY"}));continue;},
            Some(true)=>{},
        }
        let mut applied=rule.clone();let mut origin=json!({"origin":"shared","sharedRule":rule_id});
        if let Some(local)=refinements.get(&rule_id){
            if !permits_refinement(rule,local)?{conflicts.push(json!({"rule":rule_id,"code":"E_ILLEGAL_REFINEMENT","shared":rule,"local":local}));continue;}
            theme_rule_values(&mut applied,local,rule["variation"]["mode"]=="extend-role")?;
            origin=json!({"origin":"shared-specialization","sharedRule":rule_id,"version":id,"local":local});
        }
        if let Some(local)=overrides.get(&rule_id){
            if !matches!(rule["obligation"].as_str(),Some("preferred"|"preference"))||
                (rule["variation"]["allowOverridePreference"]!=true&&rule["overrideAllowed"]!=true)||
                local["authority"].as_str().is_none_or(str::is_empty)||local["rationale"].as_str().is_none_or(str::is_empty)||
                local.get("obligation").is_some_and(|value|value!=&rule["obligation"]){
                conflicts.push(json!({"rule":rule_id,"code":"E_UNAUTHORIZED_OVERRIDE"}));continue;
            }
            theme_rule_values(&mut applied,local,false)?;
            origin=json!({"origin":"authorized-preference-override","sharedRule":rule_id,"version":id,
                "authority":local["authority"],"rationale":local["rationale"]});
        }
        origins.insert(rule_id.clone(),origin);resolved.insert(rule_id,applied);
    }
    for id in refinements.keys().chain(overrides.keys()){
        if !shared.contains_key(id){conflicts.push(json!({"rule":id,"code":"E_UNKNOWN_SHARED_RULE"}));}
    }
    if !version["delta"]["additions"].is_null(){for (rule_id,rule) in keyed(&version["delta"]["additions"])?{
        if shared.contains_key(&rule_id){conflicts.push(json!({"rule":rule_id,"code":"E_SHADOWED_SHARED_AUTHORITY"}));continue;}
        origins.insert(rule_id.clone(),json!({"origin":"version-local","version":id}));resolved.insert(rule_id,rule);
    }}
    let resolved_order=match order(&resolved){Ok(v)=>v,Err(error)=>{conflicts.push(json!({"code":"E_RESOLVED_DEPENDENCY","reason":error.to_string()}));Vec::new()}};
    let mut content=theme["shared"]["content"].as_object().cloned().unwrap_or_default();
    if let Some(local)=version["content"].as_object(){for(role,ids)in local{content.insert(role.clone(),ids.clone());}}
    let mut objects=theme["shared"]["objects"].as_object().cloned().unwrap_or_default();
    if let Some(local)=version["objects"].as_object(){for(object_id,object)in local{
        if objects.get(object_id).is_some_and(|v|v!=object){conflicts.push(json!({"object":object_id,"code":"E_SHARED_OBJECT_SHADOW"}));}
        else{objects.insert(object_id.clone(),object.clone());}
    }}
    let systems=theme_components(&theme["systems"],&version["systems"],"systems",&mut conflicts)?;
    let relations=theme_components(&theme["relations"],&version["relations"],"relations",&mut conflicts)?;
    for role in ["theme.identity","theme.representations","theme.systems","theme.relations","theme.versions"]{
        // A selected version cannot inherit the default version's apparent
        // completeness from an empty or malformed presentation slot. A
        // Theme without applicable relationships may explicitly have none.
        let complete=content.get(role).and_then(Value::as_array).is_some_and(|ids|{
            let mut used=BTreeSet::new();
            (role=="theme.relations"||!ids.is_empty())&&ids.iter().all(|id|{
                id.as_str().is_some_and(|text|!text.is_empty()&&used.insert(text))
            })
        });
        if !complete{
            conflicts.push(json!({"role":role,"code":"E_INCOMPLETE_RESOLVED_VERSION"}));
        }
    }
    let requirements=resolved.iter().filter(|(_,r)|matches!(r["obligation"].as_str(),Some("mandatory"|"prohibited")))
        .map(|(id,r)|json!({"id":id,"obligation":r["obligation"],"verification":r["verification"],"scope":r["scope"]})).collect::<Vec<_>>();
    Ok(json!({"pin":pin(snapshot),"version":id,"state":if conflicts.is_empty(){"resolved"}else{"conflict"},
        "identity":version["identity"],"source":version["source"],
        "rules":resolved,"origins":origins,"order":resolved_order,"objects":objects,"content":content,"systems":systems,"relations":relations,
        "conflicts":conflicts,"requiredVerification":requirements,"publication":"not-committed",
        "nativeRepresentations":version["representations"],"composition":version["composition"],"completeVersion":version}))
}

pub fn theme_impact(snapshot:&Value,q:&Value)->Result<Value>{
    let source=theme_source(snapshot)?;let mut theme=source.clone();let mut rules=keyed(&theme["shared"]["rules"])?;
    let changes=if q["changes"].is_null(){BTreeMap::new()}else{keyed(&q["changes"])?};
    let changed:BTreeSet<_>=changes.keys().cloned().collect();
    let mut impact=dependents(&rules,&changed)?;
    for(id,change)in changes{
        if !rules.contains_key(&id){return Err("E_UNAVAILABLE: changed shared rule".into());}
        rules.insert(id,change);
    }
    order(&rules)?;
    impact.extend(dependents(&rules,&changed)?);
    theme["shared"]["rules"]=json!(rules);
    let scope=q["componentScope"].as_str().unwrap_or("shared");
    let mut changed_components=BTreeMap::<String,BTreeSet<String>>::new();
    for (field,request) in [("systems","systemChanges"),("relations","relationChanges")]{
        if q[request].is_null(){continue;}
        let replacements=keyed(&q[request])?;
        let source=if scope=="shared"{&mut theme[field]}else{
            theme["versions"].get_mut(scope).ok_or("E_UNAVAILABLE: Theme version component scope")?
                .get_mut(field).ok_or("E_UNAVAILABLE: version-local Theme components")?
        };
        let mut actual=if source.is_null(){BTreeMap::new()}else{keyed(source)?};
        for(id,replacement)in replacements{
            if !actual.contains_key(&id){return Err("E_UNAVAILABLE: changed constitutive Theme component".into());}
            if field=="systems"{
                if ["requirements","dependencies","variation","interaction","verification"].iter().any(|key|replacement.get(*key).is_none()){
                    return Err("E_INCOMPLETE: Theme system preview needs its actual operational fields".into());
                }
            }else if replacement["ports"].as_object().is_none_or(|ports|ports.is_empty())||replacement["type"].as_str().is_none(){
                return Err("E_INCOMPLETE: Theme relation preview needs typed participants".into());
            }
            changed_components.entry(field.to_owned()).or_default().insert(id.clone());
            actual.insert(id,replacement);
        }
        *source=json!(actual);
    }
    let mut altered_compositions=BTreeSet::new();
    if let Some(changes)=q.get("compositionChanges"){
        let changes=changes.as_object().ok_or("E_TYPE: Theme version composition changes")?;
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut budget=crate::operative::Budget::new(Default::default(),&cancel);
        for(id,replacement)in changes{
            let version=theme["versions"].get_mut(id).ok_or("E_UNAVAILABLE: exact Theme version")?;
            let old=&version["composition"];
            if old.is_null()||old["atoms"]!=replacement["atoms"]{
                return Err("E_CONFLICT: altering a Theme version cannot replace its frozen atomic selection".into());
            }
            theme_creation::validate(replacement,&mut budget)?;
            version["composition"]=replacement.clone();altered_compositions.insert(id.clone());
        }
    }
    let mut candidate=snapshot.clone();
    if candidate["knowledge"]["theme"].is_object(){candidate["knowledge"]["theme"]=theme.clone();}
    else if candidate["data"].is_object(){candidate["data"]["theme"]=theme.clone();}
    else{candidate["theme"]=theme.clone();}
    let mut versions=Vec::new();let mut conflicts=Vec::new();let mut affected=Vec::new();let mut unaffected=Vec::new();
    let mut component_impact=Vec::new();
    // Exact dependency and port references, not similarity of visual labels.
    fn referenced(value:&Value,known:&BTreeSet<String>,out:&mut BTreeSet<String>){
        if let Some(id)=value.as_str(){if known.contains(id){out.insert(id.to_owned());}}
        else if let Some(row)=value.as_array(){for child in row{referenced(child,known,out);}}
        else if let Some(handle)=value.as_object(){if let Some(object)=handle.get("object"){referenced(object,known,out);}}
    }
    fn component_closure(resolved:&Value,seed:&BTreeSet<String>)->BTreeSet<String>{
        let mut known=seed.clone();let mut impacted=seed.clone();
        let mut aliases=BTreeMap::<String,String>::new();
        for field in ["systems","relations"]{
            for(id,row)in resolved[field].as_object().into_iter().flatten(){
                known.insert(id.clone());
                if let Some(alias)=row["id"].as_str(){known.insert(alias.to_owned());aliases.insert(alias.to_owned(),id.clone());}
            }
        }
        for (name,identity) in resolved["completeVersion"]["localIdentities"].as_object().into_iter().flatten(){
            if known.contains(name){
                if let Some(alias)=identity.as_str(){known.insert(alias.to_owned());aliases.insert(alias.to_owned(),name.clone());}
            }
        }
        // Traverse each declared edge once. Broad Themes can have many
        // systems/relation cycles; the preview must not scan the whole graph
        // once per newly affected component.
        let mut edges=BTreeMap::<String,BTreeSet<String>>::new();
        for(alias,id)in &aliases{
            edges.entry(alias.clone()).or_default().insert(id.clone());
            edges.entry(id.clone()).or_default().insert(alias.clone());
        }
        for field in ["systems","relations"]{
            for(id,row)in resolved[field].as_object().into_iter().flatten(){
                let mut refs=BTreeSet::new();
                referenced(&row["dependencies"],&known,&mut refs);
                for dependency in refs{
                    edges.entry(dependency).or_default().insert(id.clone());
                }
                if field=="relations"{
                    let mut participants=BTreeSet::new();
                    for port in row["ports"].as_object().into_iter().flat_map(|ports|ports.values()){
                        referenced(port,&known,&mut participants);
                    }
                    for participant in participants{
                        edges.entry(participant.clone()).or_default().insert(id.clone());
                        edges.entry(id.clone()).or_default().insert(participant);
                    }
                }
            }
        }
        let mut queue=std::collections::VecDeque::from_iter(seed.iter().cloned());
        while let Some(current)=queue.pop_front(){
            if let Some(next)=edges.get(&current){
                for id in next{if impacted.insert(id.clone()){queue.push_back(id.clone());}}
            }
        }
        impacted
    }

    for id in keyed(&theme["versions"])?.keys(){
        let before=theme_resolve(snapshot,&json!({"version":id}))?;
        let resolved=theme_resolve(&candidate,&json!({"version":id}))?;
        if resolved["state"]!="resolved"{conflicts.push(json!({"version":id,"conflicts":resolved["conflicts"]}));}
        if ["rules","order","origins","objects","content","systems","relations","composition"].iter().any(|field|before[*field]!=resolved[*field]){
            affected.push(id.clone());
        }else{unaffected.push(id.clone());}
        if scope=="shared"||id==scope{
            let mut seeds=impact.clone();
            for field in ["systems","relations"]{
                if let Some(rows)=changed_components.get(field){
                    for key in rows{
                        if before[field][key]!=resolved[field][key]{seeds.insert(key.clone());}
                    }
                }
            }
            let mut connected=component_closure(&before,&seeds);
            connected.extend(component_closure(&resolved,&seeds));
            component_impact.push(json!({"version":id,"changed":seeds,"connected":connected,
                "meaning":"declared-native-dependency-and-participant-impact; actual-realization-requires-controlled-study"}));
        }
        versions.push(resolved);
    }
    Ok(json!({"pin":pin(snapshot),"candidateTheme":theme,"changedSharedRules":changed,"impactClosure":impact,
        "versions":versions,"affectedVersions":affected,"unaffectedVersions":unaffected,
        "componentScope":scope,"changedComponents":changed_components,"componentImpact":component_impact,"alteredCompositions":altered_compositions,
        "conflicts":conflicts,"state":if conflicts.is_empty(){"staged-for-native-reconciliation"}else{"blocked"},
        "coherentHeadRetained":true,"publication":"requires-shared-authority-and-all-affected-version-validation"}))
}

fn interpolate_knots(knots:&Value,x:f64)->Result<f64>{
    let knots=array(knots)?;if knots.len()<2{return Err("E_SHAPE: curve knots".into());}
    let mut previous=None;
    for knot in knots{let k=array(knot)?;if k.len()!=2{return Err("E_SHAPE: curve knot".into());}
        let u=number(&k[0])?;if previous.is_some_and(|p|u<=p){return Err("E_ORDER: curve knots".into());}previous=Some(u);}
    let first=number(&knots[0][0])?;let last=number(&knots[knots.len()-1][0])?;
    if x<=first{return number(&knots[0][1]);}if x>=last{return number(&knots[knots.len()-1][1]);}
    for pair in knots.windows(2){let a=number(&pair[0][0])?;let b=number(&pair[1][0])?;
        if x>=a&&x<=b{let t=(x-a)/(b-a);return Ok(number(&pair[0][1])?*(1.-t)+number(&pair[1][1])?*t);}}
    Err("E_RANGE: curve interpolation".into())
}
pub fn style_transform(snapshot:&Value,q:&Value)->Result<Value>{
    let style=knowledge(snapshot,"style");let rules=keyed(&style["rules"])?;
    let requested:BTreeSet<_>=strings(&q["rules"])?.into_iter().collect();
    let mut state=q["native"].clone();if !state.is_object(){return Err("E_TYPE: native style input".into());}
    let protected:BTreeSet<_>=strings(&q["protectedFeatures"])?.into_iter().collect();
    let original=state.clone();let mut trace=Vec::new();let mut needed=Vec::new();
    for rule_id in order(&rules)?{
        if !requested.is_empty()&&!requested.contains(&rule_id){continue;}
        let rule=&rules[&rule_id];let roles:BTreeSet<_>=strings(&rule["roles"])?.into_iter().collect();
        match rule["kind"].as_str(){
            Some("morphology-affine")=>{
                let matrix=matrix(&rule["matrix"])?;
                let paths=state["paths"].as_array_mut().ok_or("E_TYPE: style native paths")?;
                for path in paths{
                    let role=path["role"].as_str().unwrap_or("");if !roles.is_empty()&&!roles.contains(role){continue;}
                    if path["feature"].as_str().is_some_and(|id|protected.contains(id)){continue;}
                    let points=path["points"].as_array_mut().ok_or("E_TYPE: path points")?;
                    for point in points{let is2=point.as_array().is_some_and(|p|p.len()==2);
                        let source=if is2{[number(&point[0])?,number(&point[1])?,0.]}else{v3(point)?};
                        let p=transform(matrix,source);*point=if is2{json!([p[0],p[1]])}else{json!(p)};
                    }
                }
            },
            Some("stroke")=>{
                let paths=state["paths"].as_array_mut().ok_or("E_TYPE: style native paths")?;
                for path in paths{
                    if path["feature"].as_str().is_some_and(|id|protected.contains(id)){continue;}
                    if !roles.is_empty()&&!path["role"].as_str().is_some_and(|r|roles.contains(r)){continue;}
                    let points=array(&path["points"])?;let mut lengths=vec![0.];
                    for pair in points.windows(2){let a=array(&pair[0])?;let b=array(&pair[1])?;if a.len()!=b.len(){return Err("E_SHAPE: path dimensions".into());}
                        let distance=a.iter().zip(b).map(|(a,b)|Ok((number(a)?-number(b)?).powi(2))).collect::<Result<Vec<f64>>>()?.iter().sum::<f64>().sqrt();
                        lengths.push(lengths.last().copied().unwrap_or(0.)+distance);}
                    let total=lengths.last().copied().unwrap_or(0.).max(f64::EPSILON);
                    let widths=lengths.iter().map(|x|interpolate_knots(&rule["widthKnots"],*x/total)).collect::<Result<Vec<_>>>()?;
                    if widths.iter().any(|w|*w<0.){return Err("E_RANGE: stroke width".into());}
                    path["widths"]=json!(widths);if let Some(color)=rule.get("color"){path["strokeColor"]=color.clone();}
                    path["styleRule"]=json!(rule_id);
                }
            },
            Some("palette-bands")=>{
                let bands=array(&rule["bands"])?;if bands.is_empty(){return Err("E_UNAVAILABLE: palette bands".into());}
                let regions=state["regions"].as_array_mut().ok_or("E_TYPE: style native regions")?;
                for region in regions{
                    if !roles.is_empty()&&!region["role"].as_str().is_some_and(|r|roles.contains(r)){continue;}
                    if region["feature"].as_str().is_some_and(|f|protected.contains(f)){continue;}
                    let exposure=number(&region["illumination"])?;
                    let band=bands.iter().find(|b|b["upper"].as_f64().is_some_and(|u|exposure<=u)).or_else(||bands.last()).ok_or("E_UNAVAILABLE: palette band")?;
                    region["color"]=band["color"].clone();region["paletteRole"]=band["role"].clone();region["styleRule"]=json!(rule_id);
                }
            },
            Some("contour-selection")=>{
                let contours=state["paths"].as_array_mut().ok_or("E_TYPE: style contours")?;
                let minimum=rule["minimumSalience"].as_f64().unwrap_or(0.);
                let classes:BTreeSet<_>=strings(&rule["classes"])?.into_iter().collect();
                for path in contours{
                    if path["feature"].as_str().is_some_and(|id|protected.contains(id)){continue;}
                    if !roles.is_empty()&&!path["role"].as_str().is_some_and(|r|roles.contains(r)){continue;}
                    let visible=path["visible"].as_bool().ok_or("E_UNKNOWN: contour visibility")?;
                    let salience=number(&path["salience"])?;
                    path["included"]=json!(visible&&salience>=minimum&&(classes.is_empty()||path["class"].as_str().is_some_and(|c|classes.contains(c))));
                    if path["feature"].as_str().is_some_and(|f|protected.contains(f))&&path["included"]==false{return Err("E_PROTECTED_FEATURE: contour omission".into());}
                }
            },
            Some("owned-learned")=>{needed.push(json!({"rule":rule_id,"mechanism":rule["mechanism"],"input":state,
                "state":"requires-owned-runtime-invocation"}));break;},
            _=>return Err("E_UNSUPPORTED: style native rule".into()),
        }
        trace.push(json!({"rule":rule_id,"scope":rule["roles"],"kind":rule["kind"]}));
    }
    for field in ["paths","regions"]{
        if let Some(items)=original[field].as_array(){for before in items{
            if before["feature"].as_str().is_some_and(|id|protected.contains(id)){
                let after=state[field].as_array().and_then(|a|a.iter().find(|a|a["id"]==before["id"]));
                if after!=Some(before){return Err("E_PROTECTED_FEATURE: unauthorized style change".into());}
            }
        }}
    }
    Ok(json!({"pin":pin(snapshot),"native":state,"trace":trace,"pendingInvocations":needed,
        "state":if needed.is_empty(){"transformed-native-state"}else{"requires-owned-operation"},"receiverModified":false}))
}

fn weighted(random:&mut Random,choices:&[Value])->Result<Value>{
    let mut total=0u64;for choice in choices{let weight=choice["weight"].as_u64().ok_or("E_TYPE: integer sampling weight")?;
        total=total.checked_add(weight).ok_or("E_LIMIT: sampling mass")?;}
    if total==0||total>usize::MAX as u64{return Err("E_INFEASIBLE: empty weighted distribution".into());}
    let selected=random.choose(total as usize)? as u64;let mut cumulative=0;
    for choice in choices{cumulative+=choice["weight"].as_u64().ok_or("E_TYPE: sampling weight")?;
        if selected<cumulative{return Ok(choice["value"].clone());}}
    Err("E_INVARIANT: weighted selection".into())
}
fn original_fingerprint(notes:&[Value],evidence:&Value,min_length:usize)->Result<Vec<Value>>{
    if min_length<2{return Err("E_RANGE: musical fingerprint length".into());}
    let mut matches=Vec::new();let events=notes.iter().filter(|n|n["role"]=="melody").collect::<Vec<_>>();
    let mut work=0usize;
    if events.len()<min_length{return Ok(matches);}
    let encode=|notes:&[&Value]|->Result<Vec<(i64,i64)>>{
        notes.windows(2).map(|p|{
            let a=p[0]["pitch"].as_i64().ok_or("E_TYPE: pitch")?;let b=p[1]["pitch"].as_i64().ok_or("E_TYPE: pitch")?;
            let aa=p[0]["startTick"].as_i64().ok_or("E_TYPE: onset")?;let bb=p[1]["startTick"].as_i64().ok_or("E_TYPE: onset")?;
            Ok((b-a,bb-aa))
        }).collect()
    };
    let ours=encode(&events)?;
    if let Some(sources)=evidence.as_array(){for source in sources{
        let notes=array(&source["notes"])?;let refs=notes.iter().collect::<Vec<_>>();let source_sequence=encode(&refs)?;
        if source_sequence.len()<min_length.saturating_sub(1){continue;}
        for (i,window) in ours.windows(min_length-1).enumerate(){
            for (j,other) in source_sequence.windows(min_length-1).enumerate(){
                work=work.checked_add(min_length-1).ok_or("E_RESOURCE: fingerprint work")?;
                if work>MAX_WORK{return Err("E_RESOURCE: musical fingerprint search budget".into());}
                if window==other{matches.push(json!({"source":source["id"],"generatedStart":i,"sourceStart":j,"length":min_length}));}
            }
        }
    }}Ok(matches)
}

/// Constrained semi-Markov composition in an Artist's owned musical grammar.
/// The returned score/arrangement/signal graph is directly consumable by E05.
pub fn artist_compose(snapshot:&Value,q:&Value)->Result<Value>{
    let artist=knowledge(snapshot,"artist");let era_id=text(q,"era")?;let eras=keyed(&artist["eras"])?;
    let era=eras.get(era_id).ok_or("E_UNAVAILABLE: Artist era")?;let forms=keyed(&era["form"]["states"])?;
    let total=q["bars"].as_u64().filter(|n|*n>0&&*n<=4096).ok_or("E_LIMIT: musical form length")? as usize;
    if total.checked_mul(forms.len()).is_none_or(|n|n>MAX_WORK){return Err("E_LIMIT: musical form solve".into());}
    let seed=q["seed"].as_u64().ok_or("E_REPLAY: composition seed required")?;let mut random=Random(seed);
    let starts=strings(&era["form"]["startStates"])?;let ends:BTreeSet<_>=strings(&era["form"]["endStates"])?.into_iter().collect();
    if starts.is_empty()||ends.is_empty(){return Err("E_UNAVAILABLE: Artist form boundary grammar".into());}
    let required=strings(&era["form"]["requiredFunctions"])?;
    if required.len()>12{return Err("E_LIMIT: musical form obligation state".into());}
    let all_mask=(1usize<<required.len())-1;
    let function_mask=|state:&Value|->usize{required.iter().enumerate().fold(0,|mask,(i,r)|
        if state["functions"].as_array().is_some_and(|a|a.iter().any(|v|v==r)){mask|(1<<i)}else{mask})};
    let mut possible=BTreeSet::<(usize,String,usize)>::new();
    let mut back=BTreeMap::<(usize,String,usize),Vec<(usize,String,usize,usize)>>::new();
    for state_id in &starts{let state=forms.get(state_id).ok_or("E_UNAVAILABLE: starting form state")?;
        for duration in array(&state["durations"])?{let n=duration.as_u64().filter(|n|*n>0).ok_or("E_RANGE: form duration")? as usize;
            if n>total{continue;}
            let key=(n,state_id.clone(),function_mask(state));possible.insert(key.clone());back.entry(key).or_default().push((0,String::new(),0,n));}}
    let mut work=0usize;
    for position in 1..=total{
        let current=possible.iter().filter(|(p,_,_)|*p==position).cloned().collect::<Vec<_>>();
        for (position,state_id,mask) in current{let state=&forms[&state_id];
            for next_id in strings(&state["next"])?{let next=forms.get(&next_id).ok_or("E_UNAVAILABLE: form transition")?;
                for duration in array(&next["durations"])?{work+=1;if work>MAX_WORK{return Err("E_RESOURCE: form search exhausted".into());}
                    let length=duration.as_u64().filter(|n|*n>0).ok_or("E_RANGE: section duration")? as usize;
                    if let Some(end)=position.checked_add(length).filter(|n|*n<=total){
                        let key=(end,next_id.clone(),mask|function_mask(next));possible.insert(key.clone());
                        back.entry(key).or_default().push((position,state_id.clone(),mask,length));
                    }
                }
            }
        }
    }
    let terminal=possible.iter().filter(|(position,state,mask)|*position==total&&ends.contains(state)&&*mask==all_mask).cloned().collect::<Vec<_>>();
    if terminal.is_empty(){return Ok(json!({"state":"infeasible","reason":"no form satisfies length, transitions and required musical functions","pin":pin(snapshot)}));}
    let mut cursor=terminal[random.choose(terminal.len())?].clone();let mut form=Vec::new();
    loop{let alternatives=back.get(&cursor).ok_or("E_INVARIANT: form backpointer")?;let prev=alternatives[random.choose(alternatives.len())?].clone();
        form.push((prev.0,cursor.1.clone(),prev.3));if prev.0==0{break;}cursor=(prev.0,prev.1,prev.2);}
    form.reverse();
    let ticks=q["ticksPerBeat"].as_i64().filter(|n|*n>0&&*n<=9600).unwrap_or(960);
    let beats=era["metre"]["beatsPerBar"].as_i64().filter(|n|*n>0&&*n<=32).ok_or("E_RANGE: metre")?;
    let tonic=q["tonic"].as_i64().ok_or("E_TYPE: tonic pitch")?;
    let scale=array(&era["pitch"]["scale"])?;if scale.is_empty(){return Err("E_UNAVAILABLE: Artist scale relations".into());}
    let scale=scale.iter().map(|n|n.as_i64().ok_or("E_TYPE: scale degree").map_err(Into::into)).collect::<Result<Vec<_>>>()?;
    let low=era["pitch"]["minimum"].as_i64().ok_or("E_TYPE: pitch range")?;let high=era["pitch"]["maximum"].as_i64().ok_or("E_TYPE: pitch range")?;
    if low>high||high-low>128{return Err("E_RANGE: pitch range".into());}
    let mut events=Vec::new();let mut sections=Vec::new();let mut degree=0i64;
    for (bar,state_id,length) in &form{
        let state=&forms[state_id];let begin=*bar as i64*beats*ticks;let end=(*bar+*length) as i64*beats*ticks;
        let mut time=begin;let mut motif=Vec::new();
        while time<end{
            if events.len()>MAX_ITEMS{return Err("E_RESOURCE: score event budget".into());}
            let durations=state.get("rhythms").unwrap_or(&era["rhythms"]);
            let duration=weighted(&mut random,array(durations)?)?.as_i64().filter(|n|*n>0).ok_or("E_RANGE: rhythm duration ticks")?;
            let duration=duration.min(end-time);
            let interval=weighted(&mut random,array(state.get("intervals").unwrap_or(&era["intervals"]))?)?.as_i64().ok_or("E_TYPE: melodic interval")?;
            degree=degree.checked_add(interval).ok_or("E_RANGE: melodic degree")?;
            let mut pitch=tonic+degree.div_euclid(scale.len() as i64)*12+scale[degree.rem_euclid(scale.len() as i64) as usize];
            while pitch<low{pitch+=12;}while pitch>high{pitch-=12;}
            if pitch<low||pitch>high{return Err("E_INFEASIBLE: musical range".into());}
            if time+duration==end{if let Some(closing)=state["closureDegrees"].as_array(){
                let choices=closing.iter().filter_map(|v|v.as_i64()).flat_map(|d|(-10..=10).map(move|oct|tonic+d+12*oct))
                    .filter(|p|*p>=low&&*p<=high).collect::<Vec<_>>();
                pitch=*choices.iter().min_by_key(|p|(*p-pitch).abs()).ok_or("E_INFEASIBLE: phrase closure")?;
            }}
            let event=json!({"id":format!("score/{}/{}/{}",seed,bar,time),"role":"melody","pitch":pitch,
                "startTick":time,"durationTicks":duration,"timebase":{"ticksPerBeat":ticks},
                "section":state_id,"articulation":state["articulation"],"dynamics":state["dynamics"]});
            motif.push(event["id"].clone());events.push(event);time+=duration;
        }
        sections.push(json!({"state":state_id,"startTick":begin,"durationTicks":end-begin,"functions":state["functions"],"events":motif}));
    }
    let roles=keyed(&era["arrangement"]["roles"])?;let mut arrangement=Vec::new();
    for (role_id,role) in roles{
        let rlow=role["minimumPitch"].as_i64().ok_or("E_TYPE: instrumental range")?;let rhigh=role["maximumPitch"].as_i64().ok_or("E_TYPE: instrumental range")?;
        let transposition=role["transposition"].as_i64().unwrap_or(0);
        let source=&role["sourceRole"];
        let mut notes=Vec::new();
        for event in &events{if source==&event["role"]{
            let pitch=event["pitch"].as_i64().ok_or("E_TYPE: event pitch")?+transposition;
            if pitch<rlow||pitch>rhigh{return Err("E_INFEASIBLE: instrumental assignment exceeds range".into());}
            let mut note=event.clone();note["pitch"]=json!(pitch);note["instrumentRole"]=json!(role_id);
            note["articulation"]=role["articulation"].clone();notes.push(note);
        }}
        arrangement.push(json!({"role":role_id,"instrument":role["instrument"],"synthesis":role["synthesis"],"notes":notes,
            "signalChain":role["signalChain"],"sourceAuthority":pin(snapshot)}));
    }
    let minimum=era["originality"]["minimumSequenceLength"].as_u64().unwrap_or(12).max(3) as usize;
    let near_matches=original_fingerprint(&events,&artist["sourceFingerprints"],minimum)?;
    Ok(json!({"pin":pin(snapshot),"era":era_id,"seed":seed,"state":if near_matches.is_empty(){"native-score-constructed"}else{"originality-conflict"},
        "score":{"timebase":{"ticksPerBeat":ticks},"tempo":q["tempo"],"sections":sections,"events":events},
        "arrangement":arrangement,"production":era["production"],"nearMatches":near_matches,
        "requiredEvaluation":["independent-musical-coherence","artist-identity","perceptual-originality","actual-audio-realization"],
        "receiverModified":false}))
}

#[derive(Clone,Copy,Debug)]
struct Rational{n:u64,d:u64}
fn gcd(mut a:u64,mut b:u64)->u64{while b!=0{let r=a%b;a=b;b=r;}a}
fn lcm(a:u64,b:u64)->Result<u64>{a.checked_div(gcd(a,b)).and_then(|n|n.checked_mul(b)).ok_or_else(||"E_RESOURCE: common-period overflow".into())}
fn rational(v:&Value)->Result<Rational>{
    let a=array(v)?;if a.len()!=2{return Err("E_TYPE: rational [numerator,denominator]".into());}
    let n=a[0].as_u64().filter(|v|*v>0).ok_or("E_RANGE: positive period numerator")?;
    let d=a[1].as_u64().filter(|v|*v>0).ok_or("E_RANGE: positive period denominator")?;let g=gcd(n,d);Ok(Rational{n:n/g,d:d/g})
}
#[path="knowledge_motion_preview.rs"]mod motion_inspection;
pub(crate) use motion_inspection::motion_preview;
pub(crate) fn driver_at(driver:&Value,time:f64)->Result<(Vec<f64>,Vec<f64>)>{
    if matches!(driver["basis"].as_str(),Some("finite-linear"|"finite-hermite")){
        let pieces=array(&driver["segments"])?;
        if !time.is_finite()||pieces.is_empty(){return Err("E_RANGE: finite Motion clock".into());}
        let mut selected=None;let mut endpoint=None;
        for piece in pieces{
            let a=number(&piece["start"])?;let z=number(&piece["end"])?;
            if a>=z{return Err("E_RANGE: finite Motion interval".into());}
            if time>=a&&time<z{selected=Some((piece,a,z));break;}
            if time==z{endpoint=Some((piece,a,z));}
        }
        let(piece,a,z)=selected.or(endpoint).ok_or("E_RANGE: outside actual finite observation")?;
        let span=z-a;let u=(time-a)/span;let first=array(&piece["first"])?;let last=array(&piece["last"])?;
        if first.is_empty()||first.len()!=last.len(){return Err("E_SHAPE: finite Motion channel mismatch".into());}
        let hermite=driver["basis"]=="finite-hermite";
        let tangents=if hermite{let va=array(&piece["firstVelocity"])?;let vb=array(&piece["lastVelocity"])?;
            if va.len()!=first.len()||vb.len()!=first.len(){return Err("E_SHAPE: finite Motion velocity mismatch".into());}Some((va,vb))}else{None};
        let(mut values,mut velocities)=(Vec::with_capacity(first.len()),Vec::with_capacity(first.len()));
        for i in 0..first.len(){
            let p=number(&first[i])?;let q=number(&last[i])?;
            let(value,velocity)=if let Some((va,vb))=tangents{
                let v0=number(&va[i])?;let v1=number(&vb[i])?;let u2=u*u;let u3=u2*u;
                ((2.*u3-3.*u2+1.)*p+(u3-2.*u2+u)*span*v0+(-2.*u3+3.*u2)*q+(u3-u2)*span*v1,
                 ((6.*u2-6.*u)*p+(6.*u-6.*u2)*q)/span+(3.*u2-4.*u+1.)*v0+(3.*u2-2.*u)*v1)
            }else{(p+(q-p)*u,(q-p)/span)};
            if !value.is_finite()||!velocity.is_finite(){return Err("E_RANGE: finite Motion numerical overflow".into());}
            values.push(value);velocities.push(velocity);
        }
        return Ok((values,velocities));
    }
    let periodic=driver["basis"]=="observed-periodic-hermite";
    if periodic||driver["basis"]=="observed-finite-hermite"{
        let points=driver["controls"].as_array().ok_or("E_TYPE: observed controls")?;let slopes=driver["slopes"].as_array().ok_or("E_TYPE: observed slopes")?;
        let fps=driver["samplesPerSecond"].as_u64().filter(|v|(1..=240).contains(v)).ok_or("E_TYPE: observed frame rate")? as f64;
        if points.len()<4||points.len()!=slopes.len()||!time.is_finite()||time<0.||
            (!periodic&&time>(points.len()-1)as f64/fps)||
            driver["frame"]!="normalised-screen-xy-down"||driver["units"]!="frame-fraction"{
            return Err("E_RANGE: finite motion has no evidence outside its observed interval and frame".into())
        }
        let time=if periodic{
            let last=points.len()-1;
            if points.first()!=points.last()||slopes.first()!=slopes.last()||
                driver["period"]!=json!([last,fps as u64])||driver["effect"]!="displacement"{
                return Err("E_TIMING: observed cycle needs matched position, slope and clock".into())
            }
            time.rem_euclid(last as f64/fps)
        }else{time};
        let x=time*fps;let j=(x as usize).min(points.len()-2);let u=(x-j as f64).clamp(0.,1.);
        let mut position=Vec::new();let mut velocity=Vec::new();
        for k in 0..2{
            let a=number(&points[j][k])?;let z=number(&points[j+1][k])?;
            let p=number(&slopes[j][k])?;let r=number(&slopes[j+1][k])?;
            if [a,z,p,r].iter().any(|v|v.abs()>1.){return Err("E_RANGE: screen motion control".into())}
            let c=3.*(z-a)-2.*p-r;let d=p+r-2.*(z-a);
            position.push(a+u*(p+u*(c+u*d)));
            velocity.push(fps*(p+u*(2.*c+3.*u*d)));
        }
        return Ok((position,velocity))
    }
    let period=rational(&driver["period"])?;let seconds=period.n as f64/period.d as f64;
    let shift=driver["phase"].as_f64().unwrap_or(0.);if !shift.is_finite(){return Err("E_RANGE: phase".into());}
    let phase=(time/seconds+shift).rem_euclid(1.);
    match driver["basis"].as_str(){
        Some("harmonic")=>{
            let offset=array(&driver["offset"])?;if offset.is_empty()||offset.len()>16{return Err("E_SHAPE: motion channels".into());}
            let mut value=offset.iter().map(number).collect::<Result<Vec<_>>>()?;let mut derivative=vec![0.;value.len()];
            for term in array(&driver["harmonics"])?{
                let order=term["order"].as_u64().filter(|n|*n>0&&*n<=1024).ok_or("E_RANGE: harmonic order")? as f64;
                let sin=array(&term["sin"])?;let cos=array(&term["cos"])?;
                if sin.len()!=value.len()||cos.len()!=value.len(){return Err("E_SHAPE: harmonic coefficient channels".into());}
                let theta=std::f64::consts::TAU*order*phase;let speed=std::f64::consts::TAU*order/seconds;
                for i in 0..value.len(){let a=number(&sin[i])?;let b=number(&cos[i])?;
                    value[i]+=a*theta.sin()+b*theta.cos();derivative[i]+=speed*(a*theta.cos()-b*theta.sin());}
            }Ok((value,derivative))
        },
        Some("periodic-cubic")=>{
            let controls=array(&driver["controls"])?;if controls.len()<4{return Err("E_SHAPE: periodic cubic controls".into());}
            let n=controls.len();let p=phase*n as f64;let index=p.floor() as usize%n;let t=p-p.floor();
            let points=[&controls[(index+n-1)%n],&controls[index],&controls[(index+1)%n],&controls[(index+2)%n]];
            let dimensions=array(points[0])?.len();if dimensions==0||dimensions>16{return Err("E_SHAPE: motion spline channels".into());}
            for point in points{if array(point)?.len()!=dimensions{return Err("E_SHAPE: spline dimensions".into());}}
            let mut value=Vec::new();let mut derivative=Vec::new();
            for d in 0..dimensions{let a=number(&points[0][d])?;let b=number(&points[1][d])?;let c=number(&points[2][d])?;let e=number(&points[3][d])?;
                let c0=2.*b;let c1=-a+c;let c2=2.*a-5.*b+4.*c-e;let c3=-a+3.*b-3.*c+e;
                value.push(0.5*(c0+c1*t+c2*t*t+c3*t*t*t));derivative.push(0.5*(c1+2.*c2*t+3.*c3*t*t)*n as f64/seconds);
            }Ok((value,derivative))
        },
        _=>Err("E_UNSUPPORTED: owned periodic driver basis".into()),
    }
}
pub fn motion_evaluate(snapshot:&Value,q:&Value)->Result<Value>{
    let motion=knowledge(snapshot,"motion");let time=number(&q["time"])?;
    let drivers=keyed(&motion["drivers"])?;let mut values=Vec::new();let mut transformed=q["native"].clone();
    for (id,driver) in drivers{
        if driver["basis"]=="responsive-state"{
            values.push(json!({"id":id,"target":driver["target"],"frame":driver["frame"],"units":driver["units"],
                "state":"requires-context-and-state","value":Value::Null,"derivative":Value::Null,"source":pin(snapshot)}));
            continue;
        }
        let finite=matches!(driver["basis"].as_str(),Some("finite-linear"|"finite-hermite"));
        let(value,derivative)=match driver_at(&driver,time){
            Ok(value)=>value,
            Err(error) if finite&&error.to_string()=="E_RANGE: outside actual finite observation"=>{
                values.push(json!({"id":id,"target":driver["target"],"frame":driver["frame"],"units":driver["units"],
                    "state":"out-of-observation-support","value":Value::Null,"derivative":Value::Null,"source":pin(snapshot)}));continue;
            },
            Err(error)=>return Err(error),
        };
        let target=text(&driver,"target")?;let effect=text(&driver,"effect")?;
        if effect=="displacement"&&transformed.is_object(){
            if let Some(regions)=transformed["regions"].as_array_mut(){for region in regions{
                if region["id"]!=target{continue;}
                if matches!(driver["basis"].as_str(),Some("observed-finite-hermite"|"observed-periodic-hermite"))&&
                    (region["frame"]!=driver["frame"]||region["units"]!=driver["units"]){
                    return Err("E_FRAME: observed movement requires explicit compatible screen coordinates".into())
                }
                let points=region["points"].as_array_mut().ok_or("E_TYPE: native Motion points")?;
                for point in points{
                    let position=point["position"].as_array().ok_or("E_TYPE: native point position")?;
                    if position.len()!=value.len(){return Err("E_SHAPE: Motion dimensionality".into());}
                    let weight=if driver["weightKnots"].is_array(){interpolate_knots(&driver["weightKnots"],number(&point["coordinate"])?)?}
                        else{point["weight"].as_f64().ok_or("E_UNAVAILABLE: native retarget weight")?};
                    if !weight.is_finite()||!(0. ..=1.).contains(&weight){return Err("E_RANGE: Motion weight".into());}
                    let position=position.iter().zip(&value).map(|(p,v)|Ok(number(p)?+weight*v)).collect::<Result<Vec<f64>>>()?;
                    point["position"]=json!(position);point["velocity"]=json!(derivative.iter().map(|v|weight*v).collect::<Vec<_>>());
                }
            }}
        }
        values.push(json!({"id":id,"target":target,"effect":effect,"value":value,"derivative":derivative,
            "units":driver["units"],"frame":driver["frame"],"source":pin(snapshot)}));
    }
    Ok(json!({"pin":pin(snapshot),"time":time,"drivers":values,"native":transformed,
        "scope":"task-state","hiddenCompletion":"not-inferred-by-driver-evaluation"}))
}

/// Solve a coupled periodic mass/damping/stiffness system in the Fourier basis.
/// The returned samples own an explicit spectral discretization; contact
/// reactions and dynamic residuals remain available to independent verification.
fn periodic_coupling(system:&Value,drivers:&[&Value],frames:usize,duration:f64)->Result<Value>{
    let rest=array(&system["rest"])?;let n=rest.len();if n==0||n>16||frames<3{return Err("E_SHAPE: periodic physical state".into());}
    let rest=rest.iter().map(number).collect::<Result<Vec<_>>>()?;
    let mass=square_matrix(&system["mass"],n)?;let damping=square_matrix(&system["damping"],n)?;
    let mut stiffness=square_matrix(&system["stiffness"],n)?;let mut damp=damping;
    let mut forcing=vec![vec![0.;n];frames];let mut prescribed=BTreeMap::<usize,Vec<f64>>::new();
    let mut work=0usize;let tolerance=system["residualTolerance"].as_f64().unwrap_or(1e-7);
    if tolerance<=0.||!tolerance.is_finite(){return Err("E_RANGE: physical residual tolerance".into());}
    for driver in drivers{
        let effect=text(driver,"effect")?;
        if !matches!(effect,"force"|"soft-trajectory"|"hard-contact"){continue;}
        let expected_units=if effect=="force"{&system["forceUnits"]}else{&system["stateUnits"]};
        if expected_units.is_null()||system["frame"].is_null()||&driver["units"]!=expected_units||driver["frame"]!=system["frame"]{
            return Err("E_INCOMPATIBLE: physical response requires separately declared state/load units and one actual frame".into());
        }
        let channels=if driver["channels"].is_array(){array(&driver["channels"])?.iter().map(|v|
            v.as_u64().filter(|i|*i<n as u64).map(|i|i as usize).ok_or_else(||"E_RANGE: physical channel".into())).collect::<Result<Vec<_>>>()?}
            else{(0..n).collect::<Vec<_>>()};
        if channels.is_empty()||channels.iter().collect::<BTreeSet<_>>().len()!=channels.len(){return Err("E_SHAPE: unique nonempty physical channels".into());}
        let strength=if effect=="soft-trajectory"{number(&driver["stiffness"])?}else{0.};
        let resistance=if effect=="soft-trajectory"{number(&driver["damping"])?}else{0.};
        if strength<0.||resistance<0.{return Err("E_RANGE: passive trajectory coupling".into());}
        if effect=="soft-trajectory"{for d in &channels{stiffness[*d][*d]+=strength;damp[*d][*d]+=resistance;}}
        let mut contacts=vec![Vec::with_capacity(frames);channels.len()];
        for i in 0..frames{let(value,velocity)=driver_at(driver,i as f64*duration/frames as f64)?;
            if value.len()!=channels.len(){return Err("E_SHAPE: physical driver channels".into());}
            for(j,d)in channels.iter().enumerate(){match effect{
                "force"=>forcing[i][*d]+=value[j],
                "soft-trajectory"=>forcing[i][*d]+=strength*(value[j]-rest[*d])+resistance*velocity[j],
                "hard-contact"=>contacts[j].push(value[j]-rest[*d]),_=>{},
            }}work+=channels.len();
        }
        if effect=="hard-contact"{for(j,d)in channels.iter().enumerate(){
            if let Some(previous)=prescribed.get(d){if previous.iter().zip(&contacts[j]).any(|(a,b)|(a-b).abs()>tolerance){
                return Err("E_CONFLICT: incompatible simultaneous physical contact".into());}}
            else{prescribed.insert(*d,contacts[j].clone());}
        }}
    }
    if frames.checked_mul(frames).and_then(|v|v.checked_mul(n*8)).is_none_or(|v|v>MAX_WORK){return Err("E_RESOURCE: periodic spectral solve work".into());}
    let mut frequency=vec![vec![(0.,0.);n];frames];let mut reactions=vec![vec![(0.,0.);n];frames];let mut max_residual=0f64;
    for k in 0..frames{
        let signed=if k<=frames/2{k as i64}else{k as i64-frames as i64};
        let omega=std::f64::consts::TAU*signed as f64/duration;
        let mut force=vec![(0.,0.);n];let mut fixed=BTreeMap::new();
        for t in 0..frames{let theta=std::f64::consts::TAU*k as f64*t as f64/frames as f64;
            let c=theta.cos()/frames as f64;let s=-theta.sin()/frames as f64;
            for d in 0..n{force[d].0+=forcing[t][d]*c;force[d].1+=forcing[t][d]*s;}
            for(d,positions)in &prescribed{let entry=fixed.entry(*d).or_insert((0.,0.));entry.0+=positions[t]*c;entry.1+=positions[t]*s;}
        }
        let free=(0..n).filter(|d|!fixed.contains_key(d)).collect::<Vec<_>>();
        let z=|i:usize,j:usize|->(f64,f64){(stiffness[i][j]-omega*omega*mass[i][j],omega*damp[i][j])};
        for(d,value)in &fixed{frequency[k][*d]=*value;}
        if !free.is_empty(){let size=free.len();let mut a=vec![vec![0.;2*size];2*size];let mut rhs=vec![0.;2*size];
            for(i,d)in free.iter().enumerate(){let(mut real,mut imaginary)=force[*d];
                for(j,(u,v))in &fixed{let(ar,ai)=z(*d,*j);real-=ar*u-ai*v;imaginary-=ar*v+ai*u;}
                rhs[i]=real;rhs[i+size]=imaginary;
                for(j,e)in free.iter().enumerate(){let(ar,ai)=z(*d,*e);a[i][j]=ar;a[i][j+size]=-ai;a[i+size][j]=ai;a[i+size][j+size]=ar;}}
            let solution=solve_linear(a,rhs,&mut work)?;
            for(i,d)in free.iter().enumerate(){frequency[k][*d]=(solution[i],solution[i+size]);}
        }
        for d in 0..n{let(mut real,mut imaginary)=(-force[d].0,-force[d].1);
            for j in 0..n{let(ar,ai)=z(d,j);let(u,v)=frequency[k][j];real+=ar*u-ai*v;imaginary+=ar*v+ai*u;}
            if fixed.contains_key(&d){reactions[k][d]=(real,imaginary);}else{max_residual=max_residual.max((real*real+imaginary*imaginary).sqrt());}}
    }
    let mut trajectory=Vec::with_capacity(frames);let mut max_imaginary=0f64;
    for t in 0..frames{let mut p=rest.clone();let mut velocity=vec![0.;n];let mut acceleration=vec![0.;n];let mut reaction=vec![0.;n];
        for k in 0..frames{let signed=if k<=frames/2{k as i64}else{k as i64-frames as i64};
            let omega=std::f64::consts::TAU*signed as f64/duration;let theta=std::f64::consts::TAU*k as f64*t as f64/frames as f64;
            for d in 0..n{let(a,b)=frequency[k][d];let value=a*theta.cos()-b*theta.sin();
                p[d]+=value;velocity[d]+=-omega*(a*theta.sin()+b*theta.cos());acceleration[d]+=-omega*omega*value;
                let(ar,ai)=reactions[k][d];reaction[d]+=ar*theta.cos()-ai*theta.sin();
                if k==0||(frames%2==0&&k==frames/2){max_imaginary=max_imaginary.max(b.abs());}
            }
        }trajectory.push(json!({"value":p,"derivative":velocity,"acceleration":acceleration,"contactReaction":reaction}));
    }
    Ok(json!({"trajectory":trajectory,"basis":"periodic-discrete-fourier","samples":frames,"period":duration,
        "equation":"M q'' + C q' + K(q-rest) = force + contact-reaction",
        "dynamicResidual":max_residual,"unpairedImaginaryResidual":max_imaginary,"tolerance":tolerance,
        "state":if max_residual<=tolerance&&max_imaginary<=tolerance{"periodic-boundary-solved"}else{"residual-outside-tolerance"},
        "continuousAppearanceVerification":"required","systemAuthority":system["authority"],"frame":system["frame"],
        "stateUnits":system["stateUnits"],"forceUnits":system["forceUnits"]}))
}

pub fn motion_compose(snapshot:&Value,q:&Value)->Result<Value>{
    let motions=array(&q["motions"])?;if motions.is_empty()||motions.len()>64{return Err("E_LIMIT: simultaneous Motion files".into());}
    let mut common=Rational{n:1,d:1};let mut first=true;let mut all=Vec::new();
    let mut conflicts=Vec::new();let mut groups=BTreeMap::<String,Vec<usize>>::new();
    for motion in motions{let source=&motion["source"];if source["revision"].as_str().is_none(){return Err("E_SCOPE: Motion source must be pinned".into());}
        for (id,driver) in keyed(&motion["drivers"])?{
            let period=rational(&driver["period"])?;
            common=if first{first=false;period}else{Rational{n:lcm(common.n,period.n)?,d:gcd(common.d,period.d)}};
            let target=text(&driver,"target")?.to_owned();let effect=text(&driver,"effect")?.to_owned();
            // Forces and positional contact constraints share one physical
            // response component despite having deliberately different units.
            // A frame disagreement is rejected by that response solve; it must
            // not silently split an overlapping physical target into two solves.
            let key=if matches!(effect.as_str(),"force"|"soft-trajectory"|"hard-contact"){
                serde_json::to_string(&json!(["physical",target]))?
            }else{serde_json::to_string(&json!(["kinematic",target,driver["frame"],driver["units"]]))?};
            groups.entry(key).or_default().push(all.len());all.push(json!({"id":id,"driver":driver,"source":source}));
        }
    }
    let duration=common.n as f64/common.d as f64;
    let max=number(&q["maximumDuration"])?;if duration>max{return Ok(json!({"state":"resource-exhausted","requiredPeriod":[common.n,common.d],"maximumDuration":max}));}
    let fps=rational(&q["framesPerSecond"])?;
    let numerator=common.n.checked_mul(fps.n).ok_or("E_RESOURCE: frame count")?;let denominator=common.d.checked_mul(fps.d).ok_or("E_RESOURCE: frame count")?;
    if numerator%denominator!=0{return Err("E_TIMING: exact loop period does not have integral frame count".into());}
    let frames=(numerator/denominator) as usize;if frames==0||frames.checked_mul(all.len()).is_none_or(|n|n>MAX_WORK){return Err("E_RESOURCE: Motion frame work".into());}
    let mut coupled=BTreeMap::new();let mut coupled_witnesses=Vec::new();
    for(key,members)in &groups{
        let drivers=members.iter().map(|i|&all[*i]["driver"]).collect::<Vec<_>>();
        if drivers.iter().any(|d|matches!(d["effect"].as_str(),Some("force"|"soft-trajectory"))){
            let target=text(drivers[0],"target")?;
            let motion=knowledge(snapshot,"motion");let system=q["systems"].get(target).or_else(||motion["systems"].get(target)).ok_or("E_UNAVAILABLE: native physical response system")?;
            let solved=periodic_coupling(system,&drivers,frames,duration)?;
            if solved["state"]!="periodic-boundary-solved"{conflicts.push(json!({"group":key,"code":"E_PHYSICAL_RESIDUAL","witness":solved}));}
            coupled_witnesses.push(json!({"group":key,"basis":solved["basis"],"dynamicResidual":solved["dynamicResidual"],
                "tolerance":solved["tolerance"],"state":solved["state"],"systemAuthority":solved["systemAuthority"]}));
            coupled.insert(key.clone(),solved);
        }
    }
    let mut trajectory=Vec::new();
    for index in 0..frames{let time=index as f64*fps.d as f64/fps.n as f64;let mut channels=Vec::new();
        for(key,members)in &groups{
            if let Some(solved)=coupled.get(key){channels.push(json!({"group":key,"effect":"physical-state",
                "value":solved["trajectory"][index]["value"],"derivative":solved["trajectory"][index]["derivative"],
                "acceleration":solved["trajectory"][index]["acceleration"],"contactReaction":solved["trajectory"][index]["contactReaction"],
                "sources":members.iter().map(|i|all[*i]["source"].clone()).collect::<Vec<_>>()}));}
            let mut effects=BTreeMap::<String,(Vec<f64>,Vec<f64>,Vec<Value>)>::new();
            for member in members{let owned=&all[*member];let driver=&owned["driver"];let effect=text(driver,"effect")?;
                if effect=="force"||effect=="soft-trajectory"||(effect=="hard-contact"&&coupled.contains_key(key)){continue;}
                let (value,velocity)=driver_at(driver,time)?;
                let entry=effects.entry(effect.into()).or_insert_with(||(vec![0.;value.len()],vec![0.;velocity.len()],Vec::new()));
                if entry.0.len()!=value.len(){return Err("E_SHAPE: overlapping Motion fields".into());}
                if effect=="hard-contact"&&entry.2.len()>0{
                    if entry.0!=value{conflicts.push(json!({"group":key,"frame":index,"code":"E_CONTACT_DISAGREEMENT"}));}
                }else{for d in 0..value.len(){entry.0[d]+=value[d];entry.1[d]+=velocity[d];}}
                entry.2.push(owned["source"].clone());
            }
            for(effect,(value,derivative,sources))in effects{channels.push(json!({"group":key,"effect":effect,"value":value,"derivative":derivative,"sources":sources}));}
        }trajectory.push(json!({"frame":index,"time":[index as u64*fps.d,fps.n],"channels":channels}));
    }
    let mut seams=Vec::new();for owned in &all{let driver=&owned["driver"];if matches!(driver["effect"].as_str(),Some("force"|"soft-trajectory")){continue;}
        let(a,av)=driver_at(driver,0.)?;let(b,bv)=driver_at(driver,duration)?;
        let error=a.iter().zip(&b).map(|(x,y)|(x-y).abs()).fold(0.,f64::max);
        let velocity_error=av.iter().zip(&bv).map(|(x,y)|(x-y).abs()).fold(0.,f64::max);
        let tolerance=driver["closureTolerance"].as_f64().unwrap_or(1e-9);
        if error>tolerance||velocity_error>tolerance{conflicts.push(json!({"driver":owned["id"],"code":"E_UNCLOSED_DRIVER"}));}
        seams.push(json!({"driver":owned["id"],"positionError":error,"derivativeError":velocity_error,"tolerance":tolerance}));}
    Ok(json!({"pin":pin(snapshot),"period":[common.n,common.d],"frameCount":frames,"framesPerSecond":[fps.n,fps.d],
        "trajectory":trajectory,"seams":seams,"conflicts":conflicts,"coupledBoundarySolves":coupled_witnesses,
        "state":if !conflicts.is_empty(){"conflict"}else if !coupled.is_empty(){"coupled-periodic-loop-constructed"}else{"kinematic-loop-constructed"},
        "duplicateEndpointFrame":false,"requiredVerification":["appearance-seam","occlusion-and-contact","protected-unaffected-content"]}))
}

const SUBJECT_ORDER:&[&str]=&["SX","HC","HL","HS","EC","ET","BH","SC","BT","BS","BY","AG","SA","SP"];
const IMAGE_ORDER:&[&str]=&["AC","GE","PO","OF","WP","FR","OR","CA","EN","WE","LI","RT"];
const SCENERY_ORDER:&[&str]=&["EN","WE","LI","FR","OR","CA"];
pub(crate) fn taxonomy_order(taxonomy:&Value,scenery:bool)->Result<Vec<String>>{
    let families=keyed(&taxonomy["families"])?;
    let mut subject_slots:Vec<Vec<String>>=Vec::new();
    for id in SUBJECT_ORDER{
        if *id=="SA"{
            subject_slots.push(families.iter().filter(|(name,v)|v["scope"]=="subject"&&!SUBJECT_ORDER.contains(&name.as_str())&&name.as_str()!="EA").map(|(name,_)|name.clone()).collect());
        }
        subject_slots.push(vec![(*id).to_owned()]);
        if *id=="ET"{subject_slots.push(vec!["EA".to_owned()]);}
    }
    let image_slots=|primary:&[&str]|{
        let mut slots:Vec<Vec<String>>=primary.iter().map(|name|vec![(*name).to_owned()]).collect();
        slots.push(families.iter().filter(|(id,v)|v["scope"]=="image"&&!primary.contains(&id.as_str())).map(|(id,_)|id.clone()).collect());
        slots
    };
    let mut dependencies=BTreeMap::<String,Vec<String>>::new();
    for(id,family)in &families{
        let scope=family["scope"].as_str().ok_or("E_SCOPE: canonical family scope")?;
        if !matches!(scope,"subject"|"image")||
            ((SUBJECT_ORDER.contains(&id.as_str())||id=="EA")&&scope!="subject")||
            ((IMAGE_ORDER.contains(&id.as_str())||SCENERY_ORDER.contains(&id.as_str())||matches!(id.as_str(),"EY"|"MO"|"EX"))&&scope!="image"){
            return Err("E_SCOPE: family contradicts canonical scope".into());
        }
        if family.get("order").is_some()&&family["order"].as_u64().is_none(){return Err("E_TYPE: canonical family order".into());}
        let prerequisites=match family.get("dependencies"){Some(value)=>{if !value.is_array(){return Err("E_TYPE: canonical dependencies".into());}strings(value)?},None=>Vec::new()};
        let mut seen=BTreeSet::new();
        for prerequisite in &prerequisites{
            if prerequisite==id||!seen.insert(prerequisite){return Err("E_CONFLICT: repeated or self-referential family dependency".into());}
            if !families.contains_key(prerequisite){return Err("E_UNAVAILABLE: registered taxonomy dependency".into());}
        }
        dependencies.insert(id.clone(),prerequisites);
    }
    let traverse=|slots:Vec<Vec<String>>|->Result<Vec<String>>{
        let mut ranks=BTreeMap::new();
        for(index,slot)in slots.iter().enumerate(){for id in slot{if families.contains_key(id){ranks.insert(id.clone(),index);}}}
        let mut incoming=BTreeMap::new();let mut outgoing=BTreeMap::<String,Vec<String>>::new();
        for(id,rank)in &ranks{
            let mut count=0usize;
            for prerequisite in &dependencies[id]{
                if let Some(dependency_rank)=ranks.get(prerequisite){
                    if dependency_rank>rank{return Err("E_CONFLICT: dependency contradicts owner recognition slot".into());}
                    outgoing.entry(prerequisite.clone()).or_default().push(id.clone());count+=1;
                }
            }
            incoming.insert(id.clone(),count);
        }
        let priority=|id:&String|(ranks[id],families[id]["order"].as_u64().unwrap_or(u64::MAX),id.clone());
        let mut ready:BTreeSet<_>=incoming.iter().filter(|(_,count)|**count==0).map(|(id,_)|priority(id)).collect();
        let mut result=Vec::new();
        while let Some((_,_,id))=ready.pop_first(){
            if let Some(next)=outgoing.get(&id){for child in next{
                let count=incoming.get_mut(child).ok_or("E_TAXONOMY")?;*count-=1;if *count==0{ready.insert(priority(child));}
            }}
            result.push(id);
        }
        if result.len()!=ranks.len(){return Err("E_CONFLICT: canonical taxonomy order cycle".into());}
        Ok(result)
    };
    subject_slots.extend(image_slots(IMAGE_ORDER));
    let full=traverse(subject_slots)?;
    if full.len()!=families.len(){return Err("E_CONFLICT: canonical traversal omitted registered family".into());}
    if scenery{traverse(image_slots(SCENERY_ORDER))}else{Ok(full)}
}
// Closed interval endpoints are compared only on explicitly identical axes.
// Never silently round an integer endpoint outside the exact binary64 domain.
pub(crate) fn taxonomy_range(range:&Value)->Result<Option<(f64,f64,&str,&str)>>{
    if range.is_null(){return Ok(None);}
    let endpoint=|v:&Value|->Result<f64>{
        if v.as_u64().is_some_and(|n|n>(1u64<<53))||v.as_i64().is_some_and(|n|n< -(1i64<<53)){
            return Err("E_RANGE: canonical interval requires exactly comparable endpoints".into());
        }
        number(v)
    };
    let lower=endpoint(&range["lower"])?;let upper=endpoint(&range["upper"])?;
    if lower>upper{return Err("E_RANGE: reversed canonical interval".into());}
    Ok(Some((lower,upper,text(range,"unit")?,text(range,"frame")?)))
}
fn validate_taxonomy_observation(observation:&Value,id:&str,subject:Option<&str>,terms:&BTreeMap<String,Value>)->Result<()>{
    if observation.is_null(){return Ok(());}
    if !observation.is_object(){return Err("E_TYPE: observation record".into());}
    let status=text(observation,"status")?;
    if !matches!(status,"accepted"|"missing-evidence"|"unsupported"|"deferred-review"|"inapplicable"|"not-visible"){
        return Err("E_TYPE: observation epistemic state".into());
    }
    if status!="missing-evidence"&&observation["subject"].as_str()!=subject{return Err("E_SCOPE: cross-subject observation leakage".into());}
    if let Some(family)=observation.get("family"){if family!=id{return Err("E_SCOPE: observation family mismatch".into());}}
    let observed=if observation["values"].is_null(){BTreeSet::new()}else{observation_values(observation)?};
    if observed.iter().any(|term|terms.get(term).is_none_or(|entry|entry["family"]!=id||entry["lifecycle"]=="retired")){
        return Err("E_SCOPE: observation term belongs to another or unregistered family".into());
    }
    if status=="accepted"&&(observed.is_empty()||observation["source"].is_null()||observation["support"].is_null()||
        observation["visibility"]!="visible"||observation["applicability"]!="applicable"){
        return Err("E_EVIDENCE: accepted observation requires visible, applicable, supported canonical values".into());
    }
    Ok(())
}
pub fn taxonomy_traverse(snapshot:&Value,q:&Value)->Result<Value>{
    let taxonomy=knowledge(snapshot,"taxonomy");let families=keyed(&taxonomy["families"])?;let terms=keyed(&taxonomy["terms"])?;
    let scenery=q["sceneryOnly"]==true;let subject=q["subject"].as_str();
    if (!q["subject"].is_null()&&subject.is_none())||(scenery&&subject.is_some()){
        return Err("E_SCOPE: invalid subject for traversal".into());
    }
    let order=taxonomy_order(taxonomy,scenery)?.into_iter().filter(|id|families[id]["scope"]==if subject.is_some(){"subject"}else{"image"}).collect::<Vec<_>>();
    let observations=q["observations"].as_object().ok_or("E_TYPE: observation map")?;
    if observations.keys().any(|id|!order.contains(id)){return Err("E_SCOPE: unknown or out-of-scope observation family".into());}
    let mut rows=Vec::new();
    for id in order{let family=&families[&id];let observation=&q["observations"][&id];
        validate_taxonomy_observation(observation,&id,subject,&terms)?;
        let status=observation["status"].as_str().unwrap_or("missing-evidence");
        rows.push(json!({"family":id,"scope":family["scope"],"subject":subject,"status":status,
            "applicability":observation["applicability"],"visibility":observation["visibility"],"source":observation["source"],
            "crop":observation["crop"],"support":observation["support"],"values":observation["values"],
            "calibration":observation["calibration"],"conflicts":observation["conflicts"],
            "resolutionState":observation["resolutionState"],"familyAuthority":family,
            "authority":family,"observation":if observation.is_null(){json!({"status":"missing-evidence"})}else{observation.clone()}}));
    }
    Ok(json!({"pin":pin(snapshot),"subject":subject,"rows":rows,"state":"traversed","canonicalFactsAssertedVisible":false}))
}
fn observation_values(v:&Value)->Result<BTreeSet<String>>{
    let mut out=BTreeSet::new();for item in array(&v["values"])?{
        let id=item.as_str().or_else(||item["term"].as_str()).ok_or("E_TYPE: observation taxonomy term")?;out.insert(id.to_owned());
    }Ok(out)
}
pub fn taxonomy_narrow(snapshot:&Value,q:&Value)->Result<Value>{
    let taxonomy=knowledge(snapshot,"taxonomy");let families=keyed(&taxonomy["families"])?;
    let candidates=keyed(&taxonomy["candidates"])?;let subject=text(q,"subject")?;let terms=keyed(&taxonomy["terms"])?;
    let observations=q["observations"].as_object().ok_or("E_TYPE: observation map")?;
    if observations.keys().any(|id|families.get(id).map_or(true,|family|family["scope"]!="subject")){
        return Err("E_SCOPE: unknown or non-subject narrowing family".into());
    }
    let mut states:BTreeMap<String,Value>=candidates.iter().map(|(id,c)|
        (id.clone(),json!({"identity":id,"character":c["character"],"score":0.,"state":"possible","evidence":[],
            "comparisonKnowledge":if c["associationStatus"]=="associated"&&c["character"]["revision"].as_str().is_some(){"associated"}else{"unavailable"}}))).collect();
    let mut groups=BTreeSet::new();let mut trace=Vec::new();
    for family_id in taxonomy_order(taxonomy,false)?{
        let family=&families[&family_id];if family["scope"]!="subject"{continue;}
        let observation=&q["observations"][&family_id];if observation.is_null(){continue;}
        validate_taxonomy_observation(observation,&family_id,Some(subject),&terms)?;
        if observation["status"]!="accepted"{trace.push(json!({"family":family_id,"state":observation["status"],"excluded":[]}));continue;}
        let observed=observation_values(observation)?;
        let group=text(observation,"evidenceGroup")?.to_owned();
        if !groups.insert((subject.to_owned(),group.clone())){trace.push(json!({"family":family_id,"state":"dependent-evidence-already-counted","group":group}));continue;}
        let proof=observation["exclusionProof"].as_str().and_then(|id|snapshot["verificationReceipts"].get(id));
        let exact=proof.is_some_and(|p|p["state"]=="verified"&&p["subject"]==subject&&p["family"]==family_id&&
            matches!(p["kind"].as_str(),Some("authority-bound-identity"|"exact-incompatibility")));
        let calibrated=observation["calibration"].as_str().and_then(|id|snapshot["verificationReceipts"].get(id))
            .is_some_and(|p|p["state"]=="verified"&&p["kind"]=="likelihood-calibration");
        let mut excluded=Vec::new();
        for(id,candidate)in &candidates{
            let state=states.get_mut(id).ok_or("E_INVARIANT: candidate state")?;if state["state"]=="excluded"{continue;}
            let attribute=&candidate["attributes"][&family_id];
            if state["comparisonKnowledge"]!="associated"||attribute.is_null()||attribute["status"]!="known"||
                attribute["evidence"].as_array().is_none_or(Vec::is_empty){
                state["evidence"].as_array_mut().ok_or("E_TYPE: candidate evidence")?.push(json!({"family":family_id,"state":"unknown-preserved"}));continue;
            }
            let canonical:BTreeSet<_>=if attribute["values"].is_null(){BTreeSet::new()}else{strings(&attribute["values"])?.into_iter().collect()};
            if canonical.iter().any(|term|terms.get(term).map_or(true,|entry|entry["family"]!=family_id)){
                return Err("E_SCOPE: candidate canonical attribute leaves its family".into());
            }
            let compatible=!canonical.is_disjoint(&observed);
            // A receipt for one candidate/source cannot license exclusion of every
            // candidate in this family. Unbound receipts preserve disagreement.
            let bound=proof.is_some_and(|p|p["candidate"]==id.as_str()&&p["taxonomyRevision"]==snapshot["revision"]&&
                p["source"]==observation["source"]&&p["observedValues"]==observation["values"]&&p["canonicalValues"]==attribute["values"]);
            // A discrete incompatibility receipt says nothing about a range
            // alternative, disputed link or an incomplete set of identities.
            let discrete_only=attribute["range"].is_null()&&canonical.iter().chain(observed.iter())
                .all(|id|terms.get(id).is_some_and(|t|t["range"].is_null()&&t["lifecycle"]!="retired"));
            if exact&&bound&&discrete_only&&family["comparability"]["exactDiscreteDisjoint"]==true&&
                attribute["complete"]==true&&attribute["evidenceGrade"]=="exact"&&attribute["applicability"]=="applicable"&&
                !compatible&&!canonical.is_empty()&&!observed.is_empty(){
                state["state"]=json!("excluded");state["exclusionProof"]=observation["exclusionProof"].clone();excluded.push(id.clone());continue;
            }
            if calibrated{
                let likelihood=&observation["candidateLikelihoods"][id];
                if !likelihood.is_null(){let likelihood=number(likelihood)?;
                    if !(0. ..=1.).contains(&likelihood){return Err("E_RANGE: calibrated likelihood".into());}
                    if likelihood>0.{state["score"]=json!(number(&state["score"])?+likelihood.ln());}
                    else{state["zeroLikelihoodEvidence"]=json!(true);}
                }
            }
            state["evidence"].as_array_mut().ok_or("E_TYPE: candidate evidence")?.push(json!({"family":family_id,
                "compatibility":if canonical.is_empty(){"unknown"}else if compatible{"supported-alternative"}else{"unresolved-disagreement"},
                "group":group,"hardExclusion":false}));
        }
        trace.push(json!({"family":family_id,"excluded":excluded,"calibrated":calibrated,"proofLicensed":exact}));
    }
    let mut live=states.values().filter(|s|s["state"]!="excluded").cloned().collect::<Vec<_>>();
    live.sort_by(|a,b|b["score"].as_f64().unwrap_or(0.).total_cmp(&a["score"].as_f64().unwrap_or(0.))
        .then_with(||a["identity"].as_str().cmp(&b["identity"].as_str())));
    Ok(json!({"pin":pin(snapshot),"subject":subject,"candidates":live,"eliminations":states.values().filter(|v|v["state"]=="excluded").collect::<Vec<_>>(),
        "trace":trace,"state":"open-candidate-set","identity":Value::Null,"requiresCharacterGraphComparison":true,
        "indexMode":"canonical-scan","missingKnowledgeDoesNotEliminate":true}))
}

// Quantities are comparable only in a common declared frame and unit. A
// missing coordinate transform is missing evidence, not an identity conflict.
fn quantity_comparable(observed:&Value,canonical:&Value)->bool{
    let unavailable=|value:&Value|value.is_null()||matches!(value["status"].as_str(),Some(
        "unknown"|"conflicted"|"unavailable"|"missing-evidence"|"inapplicable"|
        "occluded"|"not-visible"|"unsupported"|"deferred-review"));
    !unavailable(observed)&&!unavailable(canonical)&&
        !observed["units"].is_null()&&!observed["frame"].is_null()&&
        observed["units"]==canonical["units"]&&observed["frame"]==canonical["frame"]
}
fn quantity_support(observed:&Value,canonical:&Value,budget:&mut crate::operative::Budget<'_>)->Result<Value>{
    let mut compared=0u64;let mut unresolved=0u64;
    if let Some(quantities)=observed["quantities"].as_object(){for(id,quantity)in quantities{
        budget.charge(4,0)?;
        if quantity_comparable(quantity,&canonical["quantities"][id]){compared+=1;}else{unresolved+=1;}
    }}
    Ok(json!({"compared":compared,"unresolved":unresolved,
        "state":if compared>0{"measured"}else{"structural-only"}}))
}
fn role_distance(observed:&Value,canonical:&Value,budget:&mut crate::operative::Budget<'_>)->Result<Option<f64>>{
    budget.charge(4,0)?;
    for key in ["role","type","side"]{
        if !observed[key].is_null()&&!canonical[key].is_null()&&observed[key]!=canonical[key]{return Ok(None);}
    }
    let mut distance=0.;
    if let Some(quantities)=observed["quantities"].as_object(){for(id,quantity)in quantities{
        budget.charge(16,0)?;
        let expected=&canonical["quantities"][id];
        if !quantity_comparable(quantity,expected){continue;}
        let sigma=number(&quantity["uncertainty"])?;
        if sigma<=0.{return Err("E_RANGE: correspondence uncertainty".into());}
        let delta=number(&quantity["value"])?-number(&expected["value"])?;distance+=(delta/sigma).powi(2);
        if !distance.is_finite(){return Err("E_NUMERIC: native correspondence cost exceeds its finite numeric domain".into());}
    }}Ok(Some(distance))
}
/// The same generic exact dyadic assignment/sum kernels used by owned
/// Character programs also serve this compatibility query. Scalar quantities
/// retain the declared binary64 cost policy; search comparisons never add a
/// scale-dependent floating epsilon or round a partial lower bound upward.
fn assignment(cost:&[Vec<f64>],budget:&mut crate::operative::Budget<'_>,available:u64)->Result<crate::native_program::assignment::Assignment>{
    use crate::native_program::assignment;
    let cells=cost.iter().try_fold(0u64,|sum,row|sum.checked_add(row.len()as u64).ok_or("E_LIMIT: graph assignment cells"))?;
    let projection=cells.checked_mul(std::mem::size_of::<Value>()as u64).and_then(|bytes|bytes.checked_add((cost.len()as u64).checked_mul(128)?))
        .and_then(|bytes|bytes.checked_add(8192)).ok_or("E_LIMIT: actual graph assignment projection")?;
    if projection>available{return Err("E_RESOURCE_EXHAUSTED: exact graph assignment input projection".into());}
    budget.charge(cells.checked_mul(4).and_then(|work|work.checked_add(1)).ok_or("E_LIMIT: graph assignment input work")?,0)?;
    let values=Value::Array(cost.iter().map(|row|Value::Array(row.iter().map(|value|if value.is_finite(){json!(value)}else{Value::Null}).collect())).collect());
    let requirements=assignment::requirements(&values,budget)?;
    if projection.checked_add(requirements.memory).is_none_or(|bytes|bytes>available){return Err("E_RESOURCE_EXHAUSTED: exact graph assignment workspace".into());}
    budget.charge(requirements.work,0)?;assignment::solve(&values,&requirements,budget)
}
fn graph_compare(left:&[f64],right:&[f64],budget:&mut crate::operative::Budget<'_>)->Result<i32>{
    use crate::native_program::assignment;
    let extent=(left.len()as u64).checked_add(right.len()as u64).and_then(|values|values.checked_mul(std::mem::size_of::<Value>()as u64)).and_then(|bytes|bytes.checked_add(32768))
        .ok_or("E_LIMIT: exact graph sum comparison")?;
    if extent>budget.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: exact graph sum comparison workspace".into());}
    let left=json!(left);let right=json!(right);let requirements=assignment::sum_requirements(&left,Some(&right),budget)?;
    if requirements.memory>32768{return Err("E_INVARIANT: exact sum workspace declaration changed".into());}
    budget.charge(requirements.work,0)?;assignment::compare_sums(&left,&right,&requirements,budget)
}
fn graph_display(values:&[f64],budget:&mut crate::operative::Budget<'_>)->Result<crate::native_program::assignment::Sum>{
    use crate::native_program::assignment;
    let extent=(values.len()as u64).checked_mul(std::mem::size_of::<Value>()as u64).and_then(|bytes|bytes.checked_add(32768)).ok_or("E_LIMIT: exact graph sum display")?;
    if extent>budget.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: exact graph sum display workspace".into());}
    let values=json!(values);let requirements=assignment::sum_requirements(&values,None,budget)?;
    if requirements.memory>32768{return Err("E_INVARIANT: exact sum workspace declaration changed".into());}
    budget.charge(requirements.work,0)?;assignment::sum_display(&values,&requirements,budget)
}
pub fn character_graph_match(snapshot:&Value,q:&Value)->Result<Value>{
    let cancel=std::sync::atomic::AtomicBool::new(false);let mut budget=crate::operative::Budget::new(crate::operative::Limits::default(),&cancel);
    character_graph_match_bounded(snapshot,q,false,&mut budget)
}
/// Only a host-held continuation token verified against its exact source pin
/// may enter this route. No caller-provided JSON flag confers this authority.
pub(crate) fn character_graph_match_authenticated(snapshot:&Value,q:&Value)->Result<Value>{
    let cancel=std::sync::atomic::AtomicBool::new(false);let mut budget=crate::operative::Budget::new(crate::operative::Limits::default(),&cancel);
    character_graph_match_bounded(snapshot,q,true,&mut budget)
}
pub(crate) fn character_graph_match_bounded(snapshot:&Value,q:&Value,authenticated_continuation:bool,budget:&mut crate::operative::Budget<'_>)->Result<Value>{
    budget.check()?;
    let character=knowledge(snapshot,"character");let graph=q.get("canonical").unwrap_or(&character["graph"]);
    let native=crate::native_program::value_bytes(q,budget.limits.memory_bytes,0)?.checked_add(crate::native_program::value_bytes(graph,budget.limits.memory_bytes,0)?).ok_or("E_LIMIT: actual graph input extent")?;
    let count=|value:&Value|value.as_object().map_or_else(||value.as_array().map_or(0,Vec::len),Map::len)as u64;
    let n=count(&q["observed"]["nodes"]);let m=count(&graph["nodes"]);let edges=count(&q["observed"]["relations"])+count(&graph["relations"]);
    let matrix=n.checked_mul(m.checked_add(n).ok_or("E_LIMIT: actual graph columns")?).and_then(|v|v.checked_mul(16)).ok_or("E_LIMIT: actual graph cost matrix")?;
    let fixed=native.checked_mul(6).and_then(|v|v.checked_add(matrix)).and_then(|v|v.checked_add(n.checked_add(m)?.checked_add(edges)?.checked_mul(2048)?)).and_then(|v|v.checked_add(65536)).ok_or("E_LIMIT: actual graph working state")?;
    let available=budget.limits.memory_bytes.checked_sub(fixed).ok_or("E_RESOURCE_EXHAUSTED: actual graph input, tables, assignment and output memory")?;
    let state_bytes=n.checked_add(1).and_then(|v|v.checked_mul(384)).and_then(|v|v.checked_add(1024)).ok_or("E_LIMIT: actual graph frontier entry")?;
    // Both the active native frontier and its complete JSON continuation can
    // coexist at return. No serialized-byte estimate replaces live storage.
    let maximum_frontier=usize::try_from(available/(state_bytes.checked_mul(2).ok_or("E_LIMIT: graph continuation projection")?))?;
    if maximum_frontier==0{return Err("E_RESOURCE_EXHAUSTED: no complete graph frontier fits the actual caller grant".into());}
    budget.charge(native.div_ceil(16)+1,0)?;
    let observed=keyed(&q["observed"]["nodes"])?;
    let canonical=keyed(&graph["nodes"])?;
    let observations=observed.iter().collect::<Vec<_>>();let candidates=canonical.iter().collect::<Vec<_>>();
    let unmatched=number(&q["unmatchedCost"])?;if unmatched<0.{return Err("E_RANGE: unmatched cost".into());}
    let mut costs=Vec::new();for (_,o) in &observations{
        let mut row=Vec::new();row.try_reserve_exact(candidates.len()+observations.len())?;for(_,c)in &candidates{row.push(role_distance(o,c,budget)?.unwrap_or(f64::INFINITY));}
        row.extend((0..observations.len()).map(|_|unmatched));costs.push(row);
    }
    let assigned=assignment(&costs,budget,available)?;let initial=assigned.columns;let lower_bound=assigned.lower;
    let lower_factors=initial.iter().enumerate().map(|(i,j)|costs[i][*j]).collect::<Vec<_>>();
    let canonical_edges=keyed(&graph["relations"])?;let observed_edges=keyed(&q["observed"]["relations"])?;
    let relation_cost=q["relationMismatchCost"].as_f64().unwrap_or(1.);
    let unknown_cost=q["unmatchedRelationCost"].as_f64().unwrap_or(0.);
    if !relation_cost.is_finite()||!unknown_cost.is_finite()||relation_cost<0.||unknown_cost<0.{return Err("E_RANGE: graph relation costs".into());}
    let closed_types:BTreeSet<_>=strings(&graph["closedRelationTypes"])?.into_iter().collect();
    let evaluate=|chosen:&Vec<Option<usize>>,settled:&BTreeSet<usize>,budget:&mut crate::operative::Budget<'_>|->Result<(Vec<f64>,Vec<Value>)>{
        budget.charge(observations.len()as u64+1,0)?;
        let mapping=observations.iter().enumerate().map(|(i,(id,_))|((*id).clone(),i)).collect::<BTreeMap<_,_>>();
        let mut factors=Vec::new();let mut details=Vec::new();
        for(id,edge)in &observed_edges{
            budget.charge(1,0)?;
            let ports=edge["ports"].as_object().ok_or("E_TYPE: observed graph ports")?;let mut mapped=Map::new();let mut unknown=false;let mut pending=false;
            for(role,value)in ports{let source=value.as_str().ok_or("E_TYPE: graph port ID")?;
                budget.charge(1,0)?;
                let i=*mapping.get(source).ok_or("E_IDENTITY: observed relation references absent role")?;
                if !settled.contains(&i){pending=true;break;}
                if let Some(j)=chosen[i]{mapped.insert(role.clone(),json!(candidates[j].0));}else{unknown=true;}}
            if pending{continue;}
            if unknown{factors.push(unknown_cost);details.push(json!({"observed":id,"state":"unmatched-role","cost":unknown_cost}));continue;}
            let mut found=None::<(&String,f64)>;
            for(target,candidate)in &canonical_edges{budget.charge((ports.len()as u64).checked_mul(4).and_then(|v|v.checked_add(4)).ok_or("E_LIMIT: native graph relation comparison")?,0)?;
                if candidate["type"]==edge["type"]&&candidate["ports"].as_object()==Some(&mapped){
                    let distance=role_distance(edge,candidate,budget)?.unwrap_or(relation_cost);
                    if found.is_none_or(|(_,cost)|distance<cost){found=Some((target,distance));}
                }}
            if let Some((target,distance))=found{
                factors.push(distance);details.push(json!({"observed":id,"canonical":target,"state":"corresponds","cost":distance,
                    "quantitySupport":quantity_support(edge,&canonical_edges[target],budget)?}));
            }else{
                let closed=edge["type"].as_str().is_some_and(|kind|closed_types.contains(kind));
                let cost=if closed{relation_cost}else{unknown_cost};factors.push(cost);
                details.push(json!({"observed":id,"state":if closed{"closed-graph-disagreement"}else{"unresolved-relation"},"cost":cost}));
            }
        }Ok((factors,details))
    };
    let all_settled=(0..observations.len()).collect::<BTreeSet<_>>();
    let mut best=initial.iter().map(|j|if *j<candidates.len(){Some(*j)}else{None}).collect::<Vec<_>>();
    let mut best_factors=lower_factors.clone();best_factors.extend(evaluate(&best,&all_settled,budget)?.0);
    let mut permutation=(0..observations.len()).collect::<Vec<_>>();
    budget.charge((observations.len()as u64).checked_mul((observed_edges.len()as u64).checked_add(candidates.len()as u64).and_then(|v|v.checked_add(1)).ok_or("E_LIMIT: graph branch ordering")?).and_then(|v|v.checked_mul((usize::BITS-observations.len().max(1).leading_zeros())as u64+1)).ok_or("E_LIMIT: graph branch ordering work")?,0)?;
    permutation.sort_by_key(|i|{
        let degree=observed_edges.values().filter(|edge|graph_incident(edge,observations[*i].0)).count();
        (costs[*i][..candidates.len()].iter().filter(|v|v.is_finite()).count(),usize::MAX-degree,*i)
    });
    let maximum=usize::try_from(q["maximumSearchWork"].as_u64().unwrap_or(budget.limits.work.saturating_sub(budget.work)).min(budget.limits.work.saturating_sub(budget.work)))?;
    let mut frontier=vec![(0usize,vec![None;observations.len()],BTreeSet::<usize>::new(),Vec::<f64>::new())];
    let context=crate::operative::digest("character-graph-search",&json!({"pin":pin(snapshot),"observed":q["observed"],
        "canonical":graph,"unmatched":unmatched,"relationCost":relation_cost,"unknownCost":unknown_cost,"costArithmetic":"binary64-components-exact-dyadic-sums/v1","quantityPolicy":"common-frame-evidence/v2"}))?;
    let has_continuation=q.get("resume").is_some_and(|value|!value.is_null());
    if let Some(resume)=q.get("resume").filter(|value|!value.is_null()){
        if resume["context"]!=context{return Err("E_STALE: Character graph search context changed".into());}
        let decode=|value:&Value,position:usize|->Result<(Vec<Option<usize>>,BTreeSet<usize>,Vec<f64>)>{
            let rows=array(value)?;if rows.len()!=observations.len()||position>rows.len(){return Err("E_SHAPE: graph search continuation".into());}
            let assigned=permutation[..position].iter().copied().collect::<BTreeSet<_>>();
            let mut selected=vec![None;rows.len()];let mut used=BTreeSet::new();let mut factors=Vec::new();
            for(i,value)in rows.iter().enumerate(){
                if !value.is_null(){let j=value.as_u64().filter(|j|*j<candidates.len() as u64).ok_or("E_RANGE: graph continuation role")? as usize;
                    if !assigned.contains(&i)||!used.insert(j)||!costs[i][j].is_finite(){return Err("E_MATCH: invalid continuation assignment".into());}
                    selected[i]=Some(j);}
                if assigned.contains(&i){factors.push(selected[i].map(|j|costs[i][j]).unwrap_or(unmatched));}
            }Ok((selected,used,factors))
        };
        let(candidate,_,unary)=decode(&resume["best"],observations.len())?;
        let mut total=unary;total.extend(evaluate(&candidate,&all_settled,budget)?.0);
        if graph_compare(&total,&best_factors,budget)?<0{best=candidate;best_factors=total;}
        if array(&resume["frontier"])?.len()>maximum_frontier{return Err("E_RESOURCE_EXHAUSTED: retained graph continuation exceeds the actual caller memory grant".into());}
        frontier.clear();frontier.try_reserve_exact(array(&resume["frontier"])?.len())?;
        for state in array(&resume["frontier"])?{
            budget.charge(observations.len()as u64+1,0)?;
            let position=state["position"].as_u64().filter(|p|*p<=observations.len() as u64).ok_or("E_RANGE: graph continuation position")? as usize;
            let(chosen,used,unary)=decode(&state["chosen"],position)?;frontier.push((position,chosen,used,unary));
        }
    }
    let mut explored=0usize;let mut bounded=false;
    let independent_lower_bound_reached=graph_compare(&best_factors,&lower_factors,budget)?==0;
    if independent_lower_bound_reached{frontier.clear();}
    while !frontier.is_empty(){
        if explored>=maximum{bounded=true;break;}
        budget.branch()?;let(position,chosen,used,unary)=frontier.pop().ok_or("E_INVARIANT: actual graph frontier")?;explored+=1;
        let settled=permutation[..position].iter().copied().collect::<BTreeSet<_>>();
        let relation=evaluate(&chosen,&settled,budget)?.0;
        let mut bound=unary.clone();bound.extend(relation);
        for i in &permutation[position..]{budget.charge(candidates.len()as u64+1,0)?;bound.push(costs[*i][..candidates.len()].iter().enumerate().filter(|(j,_)|!used.contains(j))
            .map(|(_,value)|*value).fold(unmatched,f64::min));}
        if graph_compare(&bound,&best_factors,budget)?>=0{continue;}
        if position==permutation.len(){best=chosen;best_factors=bound;continue;}
        let i=permutation[position];budget.charge(candidates.len()as u64+1,0)?;let mut choices=(0..candidates.len()).filter(|j|!used.contains(j)&&costs[i][*j].is_finite())
            .map(|j|(Some(j),costs[i][j])).collect::<Vec<_>>();choices.push((None,unmatched));
        choices.sort_by(|a,b|b.1.total_cmp(&a.1).then_with(||b.0.cmp(&a.0)));
        budget.charge((choices.len()as u64).checked_mul((usize::BITS-choices.len().max(1).leading_zeros())as u64+1).ok_or("E_LIMIT: graph branch choices work")?,0)?;
        if frontier.len().checked_add(choices.len()).is_none_or(|n|n>maximum_frontier){
            frontier.push((position,chosen,used,unary));bounded=true;break;
        }
        frontier.try_reserve_exact(choices.len())?;
        for(choice,cost)in choices{budget.charge(observations.len()as u64+used.len()as u64+1,0)?;let mut next=chosen.clone();next[i]=choice;let mut reserved=used.clone();if let Some(j)=choice{reserved.insert(j);}
            let mut factors=unary.clone();factors.push(cost);frontier.push((position+1,next,reserved,factors));}
    }
    let mut pairs=Vec::new();
    for(i,j)in best.iter().enumerate(){let observed_id=observations[i].0;
        budget.charge(1,0)?;
        if let Some(j)=j{let canonical_id=candidates[*j].0;
            pairs.push(json!({"observed":observed_id,"canonical":canonical_id,"cost":costs[i][*j],"state":"assigned",
                "quantitySupport":quantity_support(observations[i].1,candidates[*j].1,budget)?}));}
        else{pairs.push(json!({"observed":observed_id,"canonical":Value::Null,"cost":unmatched,"state":"unmatched-observation","quantitySupport":quantity_support(observations[i].1,&Value::Null,budget)?}));}
    }
    let relations=evaluate(&best,&all_settled,budget)?.1;
    let covered=!has_continuation||authenticated_continuation||independent_lower_bound_reached;
    let total=graph_display(&best_factors,budget)?;
    Ok(json!({"pin":pin(snapshot),"assignments":pairs,"relations":relations,"unaryLowerBound":lower_bound,
        "bestCost":total.value,"costBounds":{"lower":total.lower,"upper":total.upper},
        "exactCost":{"negative":total.negative,"mantissaHex":total.mantissa,"binaryExponent":total.exponent},"searchWork":explored,"unexpandedStates":frontier.len(),
        "state":if bounded{"bounded-partial-correspondence"}else if !covered{"continuation-frontier-exhausted"}else{"minimum-cost-native-graph-correspondence"},
        "identityEstablished":false,"equivalentMappingsEnumerated":false,
        "globalOptimumWithinTolerance":!bounded&&covered,"numericTolerance":0.0,"costArithmetic":"binary64-components-exact-dyadic-sums/v1",
        "continuationCoverageAuthenticated":!has_continuation||authenticated_continuation,
        "completeness":if bounded{"resource-bound-frontier-retained"}else if !covered{"caller-frontier-coverage-unverified"}else{"complete-under-owned-scalar-cost-and-exact-dyadic-sum-policy"},
        "resume":if bounded{json!({"context":context,"best":best,"frontier":frontier.into_iter().map(|(position,chosen,_,_)|
            json!({"position":position,"chosen":chosen})).collect::<Vec<_>>()})}else{Value::Null}}))
}

pub(crate) fn accepts_request(method:&str)->bool{
    matches!(method,"characterCorrespondence"|"characterDeform"|"characterFit"|"characterGraphMatch"|
        "methodologySelect"|"methodologyRewrite"|"methodologyPopulation"|"themeResolve"|"themeImpact"|
        "styleTransform"|"artistCompose"|"motionEvaluate"|"motionCompose"|"taxonomyTraverse"|"taxonomyNarrow")
}
pub(crate) fn retained_analytic_ids(snapshot:&Value,q:&Value,b:&mut crate::operative::Budget<'_>)->Result<BTreeSet<String>>{
    let mut ids=BTreeSet::new();
    match q["method"].as_str(){
        Some("characterDeform")=>{ids.insert(text(q,"mesh")?.to_owned());},
        Some("characterCorrespondence")=>{
            let feature=text(q,"feature")?;
            for edge in array(&knowledge(snapshot,"character")["correspondences"])?{
                b.charge(1,0)?;
                if edge["feature"]==feature&&(q.get("representation").is_none()||edge["representation"]==q["representation"]){
                    let id=text(edge,"representation")?;
                    let after=(ids.len()as u64+1).checked_mul(4608).ok_or("E_LIMIT: correspondence candidates")?;
                    if !ids.contains(id){
                        if after>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: correspondence selectors".into());}
                        ids.insert(id.to_owned());
                    }
                }
            }
        },
        _=>{},
    }Ok(ids)
}

pub fn request(snapshot:&Value,q:&Value)->Result<Value>{
    if let Some(expected)=q.get("expected"){if expected!=&snapshot["revision"]{return Err("E_REVISION_CONFLICT: Knowledge snapshot changed".into());}}
    match text(q,"method")?{
        "characterCorrespondence"=>character_correspondence(snapshot,q),
        "characterDeform"=>character_deform(snapshot,q),
        "characterFit"=>character_fit(snapshot,q),
        "characterGraphMatch"=>character_graph_match(snapshot,q),
        "methodologySelect"=>methodology_select(snapshot,q),
        "methodologyRewrite"=>methodology_rewrite(snapshot,q),
        "methodologyPopulation"=>methodology_population(snapshot,q),
        "themeResolve"=>theme_resolve(snapshot,q),
        "themeImpact"=>theme_impact(snapshot,q),
        "styleTransform"=>style_transform(snapshot,q),
        "artistCompose"=>artist_compose(snapshot,q),
        "motionEvaluate"=>motion_evaluate(snapshot,q),
        "motionCompose"=>motion_compose(snapshot,q),
        "taxonomyTraverse"=>taxonomy_traverse(snapshot,q),
        "taxonomyNarrow"=>taxonomy_narrow(snapshot,q),
        _=>Err("E_OPERATION: native Knowledge request".into()),
    }
}


#[cfg(test)]
mod character_fit_budget_fixtures{
    use super::*;
    use std::sync::atomic::{AtomicBool,Ordering};
    #[test]
    fn admitted_fit_keeps_insufficient_visibility_distinct_from_resource_failure(){
        use crate::operative::{Budget,Limits};
        let snapshot=json!({"namespace":"asterion:fixture","revision":"known"});
        let q=json!({"expected":"known","observations":[
            {"feature":"ear","visibility":"occluded","evidence":{"revision":"source"}}
        ]});
        let cancel=AtomicBool::new(false);
        let mut budget=Budget::new(Limits::default(),&cancel);
        assert_eq!(character_fit_bounded(&snapshot,&q,&mut budget).unwrap()["features"][0]["state"],"underdetermined");
        assert!(budget.work>0);
        let mut small=Budget::new(Limits{work:0,..Default::default()},&cancel);
        assert!(character_fit_bounded(&snapshot,&q,&mut small).unwrap_err().to_string().contains("E_RESOURCE_EXHAUSTED"));
        cancel.store(true,Ordering::Release);
        let mut stopped=Budget::new(Limits::default(),&cancel);
        assert!(character_fit_bounded(&snapshot,&q,&mut stopped).unwrap_err().to_string().contains("E_CANCELLED"));
    }
}


#[cfg(test)]
mod character_deform_budget_fixtures{
    use super::*;
    use std::sync::atomic::AtomicBool;
    #[test]
    fn posed_vertices_are_metered_and_leave_the_exact_base_mesh_unchanged(){
        use crate::operative::{Budget,Limits};
        let snapshot=json!({"revision":"v","namespace":"n","objects":{
            "mesh":{"payload":{"vertices":[[1,2,3]],"skinWeights":[[{"joint":"a","weight":1}]],
                "faces":[]}}
        }});
        let q=json!({"method":"characterDeform","expected":"v","mesh":"mesh","transforms":{
            "a":{"matrix":[[1,0,0,2],[0,1,0,4],[0,0,1,6],[0,0,0,1]]}
        }});
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits::default(),&cancel);
        let result=character_deform_bounded(&snapshot,&q,&mut b).unwrap();
        assert_eq!(result["native"]["vertices"][0],json!([3.0,6.0,9.0]));
        assert_eq!(result["receiverModified"],false);
        assert_eq!(snapshot["objects"]["mesh"]["payload"]["vertices"][0],json!([1,2,3]));
        let mut denied=Budget::new(Limits{work:1,..Default::default()},&cancel);
        assert!(character_deform_bounded(&snapshot,&q,&mut denied).unwrap_err().to_string().contains("E_RESOURCE_EXHAUSTED"));
    }
}

#[cfg(test)]
mod methodology_source_policy_fixtures{
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn authored_methodology_controls_use_exact_native_dispatch_and_declared_domain()->Result<()>{
        use crate::operative::{Budget,Limits};
        let program=json!({"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","body":{
            "op":"knowledge.evaluate-control","control":{"op":"input","path":"/control"},"score":{"op":"input","path":"/score"}}});
        let stop=AtomicBool::new(false);
        let run=|control:Value,score:Value|->Result<Value>{
            let input=json!({"control":control,"score":score});
            let mut budget=Budget::new(Limits::default(),&stop);
            let mut no_call=|_:u32,_:&Value,_:u64,_:u64|->Result<(Value,u64)>{Err("undeclared test call".into())};
            crate::native_program::execute(&program,&input,&mut budget,&mut no_call)
        };
        let control=json!({"minimum":100.25,"maximum":900.75,"autonomous":false,"units":"authored",
            "calibration":{"kind":"source-polynomial","sourceRevision":"exact","coefficients":[0.0,2.0,-1.0]}});
        let observed=run(control.clone(),json!(345.125))?;
        assert_eq!(observed["value"],689.25);assert_eq!(observed["input"],345.125);
        assert_eq!(observed["units"],"authored");assert_eq!(observed["historicalCalibrationRecovered"],true);
        assert!(run(control.clone(),json!(100)).is_err());assert!(run(control.clone(),json!(901)).is_err());
        assert!(run(control.clone(),json!("X")).is_err());
        let mut free=control.clone();free["autonomous"]=json!(true);
        assert_eq!(run(free,json!("X"))?["value"],"X");
        assert_eq!(run(json!({}),json!(-50))?["value"],-25.0);
        assert!(run(json!({}),json!(101)).is_err());
        assert!(run(json!({"minimum":4,"maximum":3}),json!("X")).is_err());
        let parabolic=json!({"minimum":150,"maximum":350});
        assert_eq!(run(parabolic,json!(225))?["value"],506.25);
        Ok(())
    }

    #[test]
    fn exact_variant_and_scoped_view_keep_fixed_identity_out_of_delegated_population()->Result<()>{
        let cancel=std::sync::atomic::AtomicBool::new(false);let mut b=crate::operative::Budget::new(Default::default(),&cancel);
        let method=json!({"taxonomy":{"roots":["root"],"nodes":{"root":{"name":"Root","leaves":["base","variant"]}},
            "entries":{"base":{"name":"Base","fragment":{}},"variant":{"name":"Variant","fragment":{},"delegatedEligible":false}},
            "domains":[{"id":"D01","name":"Domain","targets":["root"]}]},
            "selectionPolicy":{"allowedKinds":["fixed","constrained"],"minimumTerms":2}});
        let snapshot=json!({"namespace":"method","revision":"r1","methodology":method});
        let selected=methodology_select_bounded(&snapshot,&json!({"expected":"r1","seed":6,"count":5,
            "selections":[{"kind":"fixed","value":"variant"},{"kind":"constrained","value":"D01"}]}),&mut b)?;
        let rows=selected["candidates"].as_array().unwrap();assert_eq!(rows.len(),5);
        for row in rows{
            assert_eq!(row["bindings"][0]["identity"],"variant");
            assert_eq!(row["bindings"][1]["identity"],"base");
        }
        let views=methodology_views(&method,&mut b)?;
        assert_eq!(views[0]["id"],"D01");assert_eq!(views[0]["eligibleCount"],1);
        Ok(())
    }
    #[test]
    fn methodology_fixed_selection_cannot_turn_into_roulette_and_zero_slots_are_valid()->Result<()>{
        let mut snapshot=json!({"namespace":"source","revision":"exact","methodology":{
            "taxonomy":{"roots":["branch"],"nodes":{"branch":{"name":"Branch","leaves":["a","b"]}},
                "entries":{"a":{"name":"A"},"b":{"name":"B"}}},
            "selectionPolicy":{"allowedKinds":["fixed"],"minimumTerms":1,"maximumTerms":1,"fixedCount":1},"controls":{}}});
        let request=json!({"expected":"exact","count":1,"seed":42,"selections":[{"kind":"fixed","value":"a"}]});
        let result=methodology_select(&snapshot,&request)?;
        assert_eq!(result["candidates"][0]["bindings"][0]["identity"],"a");
        assert_eq!(result["taxonomyUnchanged"],true);
        for row in [json!({"kind":"wildcard","value":"X"}),json!({"kind":"constrained","value":"branch"}),
            json!({"kind":"fixed","value":"unknown","openLiteral":true})]{
            let mut rejected=request.clone();rejected["selections"]=json!([row]);assert!(methodology_select(&snapshot,&rejected).is_err());
        }
        for id in ["branch","unknown"]{
            let mut rejected=request.clone();rejected["selections"]=json!([{"kind":"fixed","value":id}]);
            assert_eq!(methodology_select(&snapshot,&rejected)?["state"],"clarification-required");
        }
        let mut wrong_count=request.clone();wrong_count["count"]=json!(2);
        assert!(methodology_select(&snapshot,&wrong_count).is_err());
        snapshot["methodology"]["selectionPolicy"]=json!({"allowedKinds":[],"minimumTerms":0,"maximumTerms":0,"fixedCount":1});
        let mut zero=request;zero["selections"]=json!([]);
        let frozen=methodology_select(&snapshot,&zero)?;
        assert_eq!(frozen["candidates"][0]["bindings"],json!([]));assert_eq!(frozen["candidates"][0]["frozen"],true);
        Ok(())
    }
}
