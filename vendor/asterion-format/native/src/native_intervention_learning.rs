//! Reusable search allocation inferred from independently grouped, admitted
//! operational experiments. This is a generic observed-response analysis,
//! not a Methodology-specific generator, artistic evaluator or canonical
//! authority. The learned state can alter only the owner's existing search
//! allocation; it cannot change the measured channel, range, role or score.
use crate::{operative::{self,Budget},Result};
use serde_json::{json,Value};
use std::collections::{BTreeMap,BTreeSet};

const SCHEMA:&str="asterion.intervention-search-learning/1";

// An observed cross-representation law is a candidate, not an authority.
// Discover the numeric relationship from admitted native paired observations;
// the anchor, role, type and permissible primary interval remain owner-authored.
#[derive(Clone)]
struct PairSample{primary:f64,alternate:Vec<f64>,work:String,episode:String,construction:bool}
struct PairEvidence{primary_scope:Value,alternate_scope:Value,selector:Value,samples:Vec<PairSample>}
type Pairs=BTreeMap<(String,String,String),PairEvidence>;
fn exact_scope(scope:&Value)->bool{
    ["role","semanticType","semanticAnchor","representation"].iter().all(|k|scope[*k].as_str().is_some_and(|s|!s.is_empty()))&&
        ["unit","units"].iter().any(|k|scope[*k].as_str().is_some_and(|s|!s.is_empty()))&&
        ["frame","coordinateFrame"].iter().any(|k|scope[*k].as_str().is_some_and(|s|!s.is_empty()))
}
fn same_anchor(a:&Value,z:&Value)->bool{
    exact_scope(a)&&exact_scope(z)&&["role","semanticType","semanticAnchor"].iter().all(|k|a[*k]==z[*k])&&a["representation"]!=z["representation"]
}
fn coordinates(v:&Value)->Option<Vec<f64>>{
    if let Ok(x)=real(v){return Some(vec![x]);}
    let a=v.as_array().filter(|v|v.len()>=2&&v.len()<=16)?;
    a.iter().map(|x|real(x).ok()).collect()
}
// A collection row is aligned only through an explicitly authored, unique
// semantic identity, never through an array index or value similarity. A
// reordered or larger collection may still supply the exact same row.
fn keyed_coordinate_path(native:&Value,alternate:&str,selector:&Value,b:&mut Budget<'_>)->Result<Option<String>>{
    if selector.is_null(){return Ok(native.pointer(alternate).map(|_|alternate.to_owned()));}
    if selector["kind"]!="semantic-row-value"||selector.as_object().is_none_or(|v|v.len()!=4){return Err("E_TYPE: discovered semantic row selector".into());}
    let Some(rows)=native.pointer(alternate).and_then(Value::as_array)else{return Ok(None);};
    let mut matched=None;
    for (index,row) in rows.iter().enumerate(){
        b.branch()?;
        if ["semanticAnchor","role","semanticType"].iter().all(|key|row[*key]==selector[*key]&&row[*key].as_str().is_some_and(|v|!v.is_empty())){
            if matched.is_some(){return Err("E_AMBIGUOUS: duplicate native semantic coordinate row".into());}
            matched=Some(format!("{alternate}/{index}/value"));
        }
    }
    Ok(matched.filter(|p|native.pointer(p).is_some()))
}
fn coordinate_observations(native:&Value,alternate:&str,primary_scope:&Value,b:&mut Budget<'_>)->Result<Vec<(Value,Value,Vec<f64>)>>{
    let Some(value)=native.pointer(alternate)else{return Ok(Vec::new());};
    if let Some(values)=coordinates(value){
        let actual=scope(native,alternate,b)?;
        return Ok(if same_anchor(primary_scope,&actual){vec![(Value::Null,actual,values)]}else{Vec::new()});
    }
    let Some(rows)=value.as_array()else{return Ok(Vec::new());};
    let mut selectors=BTreeMap::<String,Value>::new();
    let mut duplicates=BTreeSet::new();
    for row in rows{
        b.branch()?;
        if ["semanticAnchor","role","semanticType"].iter().any(|key|row[*key].as_str().is_none_or(|v|v.is_empty()||v.len()>4096)||row[*key]!=primary_scope[*key]){continue;}
        let selector=json!({"kind":"semantic-row-value","semanticAnchor":row["semanticAnchor"],"role":row["role"],"semanticType":row["semanticType"]});
        let key=operative::digest("native-semantic-row-selector/v1",&selector)?;
        if selectors.insert(key.clone(),selector).is_some(){duplicates.insert(key);}
    }
    let mut found=Vec::new();
    for (key,selector) in selectors{
        if duplicates.contains(&key){continue;}
        let Some(path)=keyed_coordinate_path(native,alternate,&selector,b)?else{continue;};
        let Some(values)=native.pointer(&path).and_then(coordinates)else{continue;};
        let actual=scope(native,&path,b)?;
        if same_anchor(primary_scope,&actual){found.push((selector,actual,values));}
    }
    Ok(found)
}
fn selected_coordinates(native:&Value,alternate:&str,row:&Value,b:&mut Budget<'_>)->Result<Option<(String,Vec<f64>)>>{
    let Some(path)=keyed_coordinate_path(native,alternate,&row["coordinateSelector"],b)?else{return Ok(None);};
    if scope(native,&path,b)?!=row["alternateScope"]{return Ok(None);}
    Ok(native.pointer(&path).and_then(coordinates).map(|values|(path,values)))
}
fn collect_pairs(pairs:&mut Pairs,native:&Value,variables:&[Value],catalog:&BTreeMap<String,&Value>,
    occupied:&BTreeMap<&str,&Value>,work:&str,episode:&str,construction:bool,total:&mut u64,b:&mut Budget<'_>)->Result<()>{
    let limit=b.limits.memory_bytes/4;
    for (path,parameter) in catalog{
        b.branch()?;
        // Never learn over an existing explicitly authored correspondence.
        if parameter.get("semanticAlignment").is_some(){continue;}
        let Some(primary)=native.pointer(path).and_then(|v|real(v).ok())else{continue;};
        let primary_scope=scope(native,path,b)?;
        if !exact_scope(&primary_scope)||primary_scope["role"]!=parameter["role"]{continue;}
        for row in variables{
            b.branch()?;
            if row["declaredMeasurement"]!=false||row["scopeMetadataConsistent"]!=true||row["unavailableInterventions"]!=0{continue;}
            let alternate=operative::field(row,"path")?;
            b.charge(occupied.len()as u64,0)?;
            if !valid_pointer(alternate)||occupied.keys().any(|p|overlap(p,alternate)){continue;}
            for (selector,alternate_scope,values) in coordinate_observations(native,alternate,&primary_scope,b)?{
            let key=(path.clone(),alternate.to_owned(),operative::digest("native-observed-correspondence-scope/v2",&json!([primary_scope,alternate_scope,selector,values.len()]))?);
            if !pairs.contains_key(&key){
                *total=total.checked_add(crate::native_program::value_bytes(&primary_scope,limit,0)?+
                    crate::native_program::value_bytes(&alternate_scope,limit,0)?+crate::native_program::value_bytes(&selector,limit,0)?+path.len()as u64+alternate.len()as u64+512)
                    .filter(|n|*n<=limit).ok_or("E_RESOURCE_EXHAUSTED: discovered correspondence frontier")?;
            }
            *total=total.checked_add((values.len()as u64)*8+work.len()as u64+episode.len()as u64+128)
                .filter(|n|*n<=limit).ok_or("E_RESOURCE_EXHAUSTED: paired native observations")?;
            let entry=pairs.entry(key).or_insert_with(||PairEvidence{primary_scope:primary_scope.clone(),alternate_scope:alternate_scope,selector,samples:Vec::new()});
            entry.samples.push(PairSample{primary,alternate:values,work:work.to_owned(),episode:episode.to_owned(),construction});
            }
        }
    }Ok(())
}
fn near(a:f64,z:f64)->bool{
    a.is_finite()&&z.is_finite()&&(a-z).abs()<=64.0*f64::EPSILON*a.abs().max(z.abs()).max(1.0)
}
fn interpolate(knots:&[(f64,f64)],v:f64,inverse:bool)->Option<f64>{
    if knots.len()<2||!v.is_finite(){return None;}
    for window in knots.windows(2){
        let ((mut a,mut x),(mut z,mut y))=(window[0],window[1]);
        if inverse{std::mem::swap(&mut a,&mut x);std::mem::swap(&mut z,&mut y);}
        if v<a.min(z)||v>a.max(z){continue;}
        if v==a{return Some(x);}if v==z{return Some(y);}
        let answer=x+(y-x)*((v-a)/(z-a));
        return answer.is_finite().then_some(answer);
    }None
}
fn monotone(knots:&[(f64,f64)])->bool{
    if knots.len()<3{return false;}
    let increasing=knots[1].1>knots[0].1;
    knots.windows(2).all(|p|p[0].0.is_finite()&&p[0].1.is_finite()&&p[1].0.is_finite()&&p[1].1.is_finite()&&
        p[0].0<p[1].0&&(p[1].0-p[0].0).is_finite()&&(p[1].1-p[0].1).is_finite()&&
        (if increasing{p[0].1<p[1].1}else{p[0].1>p[1].1}))
}
fn discover_correspondences(pairs:&Pairs,catalog:&BTreeMap<String,&Value>,independent:&BTreeMap<String,String>,b:&mut Budget<'_>)->Result<Vec<Value>>{
    let mut accepted=Vec::new();
    for ((path,alternate,_),row) in pairs{
        b.branch()?;
        let parameter=catalog.get(path).ok_or("E_INTEGRITY: discovered correspondence primary")?;
        let fit=row.samples.iter().filter(|s|s.construction).collect::<Vec<_>>();
        let holdout=row.samples.iter().filter(|s|!s.construction).collect::<Vec<_>>();
        let fit_groups=fit.iter().map(|s|independent.get(&s.work).cloned().ok_or("E_INTEGRITY: construction lineage")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
        let held_groups=holdout.iter().map(|s|independent.get(&s.work).cloned().ok_or("E_INTEGRITY: development lineage")).collect::<std::result::Result<BTreeSet<_>,_>>()?;
        if fit_groups.len()<2||held_groups.len()<2||!fit_groups.is_disjoint(&held_groups){continue;}
        let Some(width)=fit.first().map(|s|s.alternate.len())else{continue;};
        if row.samples.iter().any(|s|s.alternate.len()!=width){continue;}
        let mut laws=Vec::new();
        for axis in 0..width{
            b.charge((row.samples.len()as u64).saturating_mul(16),0)?;
            let mut observed=fit.iter().map(|s|(s.primary,s.alternate[axis])).collect::<Vec<_>>();
            observed.sort_by(|a,z|a.0.total_cmp(&z.0).then(a.1.total_cmp(&z.1)));
            let mut knots:Vec<(f64,f64)>=Vec::new();let mut conflict=false;
            for sample in observed{
                if let Some(prior)=knots.last(){if prior.0==sample.0{
                    if !near(prior.1,sample.1){conflict=true;break;}continue;
                }}
                knots.push(sample);
            }
            if conflict||!monotone(&knots)||knots[0].0>real(&parameter["minimum"])?||knots.last().unwrap().0<real(&parameter["maximum"])?{continue;}
            // Held-out groups must actually exercise interpolation, not just
            // duplicate construction endpoints. Do not extrapolate or infer
            // semantic identity from a coincidentally matching value.
            let mut interior=false;let mut valid=true;
            for sample in &holdout{
                b.charge(knots.len()as u64,0)?;
                if !knots.iter().any(|k|k.0==sample.primary){interior=true;}
                if !interpolate(&knots,sample.primary,false).is_some_and(|v|near(v,sample.alternate[axis]))||
                    !interpolate(&knots,sample.alternate[axis],true).is_some_and(|v|near(v,sample.primary)){valid=false;break;}
            }
            if valid&&interior{laws.push((axis,knots));}
        }
        // Competing vector coordinates are ambiguous, not an arbitrary tie.
        if laws.len()!=1{continue;}
        let (axis,knots)=laws.pop().unwrap();
        let evidence=row.samples.iter().map(|s|s.episode.clone()).collect::<BTreeSet<_>>();
        accepted.push(json!({"path":path,"alternatePath":alternate,"parameterDigest":parameter_digest(parameter)?,
            "primaryScope":row.primary_scope,"alternateScope":row.alternate_scope,"coordinateSelector":row.selector,"width":width,"axis":axis,
            "knots":knots,"constructionGroups":fit_groups,"developmentGroups":held_groups,"episodes":evidence,
            "observedCorrespondenceOnly":true,"independentAcceptance":false}));
    }
    Ok(accepted)
}
// Retain unaffected released hypotheses. Actual contrary observations in the
// same exact scope withdraw them through the ordinary candidate release;
// absent observations or unrelated work are not contrary evidence.
fn reconcile_correspondences(mut current:Vec<Value>,pairs:&Pairs,catalog:&BTreeMap<String,&Value>,
    occupied:&BTreeMap<&str,&Value>,previous:&Value,b:&mut Budget<'_>)->Result<Vec<Value>>{
    if previous["schema"]==SCHEMA&&previous["state"]=="candidate-search-allocation"{
        for old in previous["correspondences"].as_array().into_iter().flatten(){
            b.branch()?;
            let path=operative::field(old,"path")?;let alternate=operative::field(old,"alternatePath")?;
            let Some(parameter)=catalog.get(path)else{continue;};
            b.charge(occupied.len()as u64,0)?;
            if old["parameterDigest"]!=parameter_digest(parameter)?||parameter.get("semanticAlignment").is_some()||
                occupied.keys().any(|p|overlap(p,alternate))||!same_anchor(&old["primaryScope"],&old["alternateScope"]){continue;}
            if current.iter().any(|r|r["path"]==path&&r["alternatePath"]==alternate&&r["primaryScope"]==old["primaryScope"]&&r["alternateScope"]==old["alternateScope"]&&r["coordinateSelector"]==old["coordinateSelector"]){continue;}
            let knots=learned_knots(old)?;let mut contradicts=false;
            let axis=usize::try_from(old["axis"].as_u64().ok_or("E_TYPE: prior discovered axis")?)?;
            let width=old["width"].as_u64().ok_or("E_TYPE: prior discovered shape")?;
            for ((p,z,_),observed) in pairs{
                b.branch()?;
                if p!=path||z!=alternate||observed.primary_scope!=old["primaryScope"]||observed.alternate_scope!=old["alternateScope"]||observed.selector!=old["coordinateSelector"]{continue;}
                for sample in &observed.samples{
                    b.charge(knots.len()as u64,0)?;
                    if sample.alternate.len()as u64!=width||axis>=sample.alternate.len()||
                        !interpolate(&knots,sample.primary,false).is_some_and(|x|near(x,sample.alternate[axis])){contradicts=true;break;}
                }
            }
            if !contradicts{current.push(old.clone());}
        }
    }
    // A native field must not be co-mutated by competing learned laws,
    // including one target that contains another in a structured value.
    let mut conflicts=BTreeSet::new();
    for(i,row)in current.iter().enumerate(){for(j,other)in current.iter().enumerate().skip(i+1){
        b.branch()?;
        if overlap(operative::field(row,"alternatePath")?,operative::field(other,"alternatePath")?){
            conflicts.insert(i);conflicts.insert(j);
        }
    }}
    Ok(current.into_iter().enumerate().filter_map(|(i,row)|(!conflicts.contains(&i)).then_some(row)).collect())
}
fn learned_knots(row:&Value)->Result<Vec<(f64,f64)>>{
    let knots=row["knots"].as_array().filter(|a|a.len()>=3).ok_or("E_TYPE: discovered monotone law")?.iter()
        .map(|pair|{if pair.as_array().is_none_or(|a|a.len()!=2){return Err("E_TYPE: learned knot".into());}Ok((real(&pair[0])?,real(&pair[1])?))})
        .collect::<Result<Vec<_>>>()?;
    if !monotone(&knots){return Err("E_EVIDENCE: noninvertible discovered correspondence".into());}Ok(knots)
}
fn active_correspondences<'a>(native:&Value,parameter:&Value,learned:&'a Value,b:&mut Budget<'_>)->Result<Vec<&'a Value>>{
    if learned["schema"]!=SCHEMA||learned["state"]!="candidate-search-allocation"||parameter.get("semanticAlignment").is_some(){return Ok(Vec::new());}
    let mut rows=Vec::new();let primary=operative::field(parameter,"path")?;
    let digest=parameter_digest(parameter)?;
    for row in learned["correspondences"].as_array().into_iter().flatten(){
        b.branch()?;
        if row["path"]!=primary||row["parameterDigest"]!=digest||row["observedCorrespondenceOnly"]!=true||
            !same_anchor(&row["primaryScope"],&row["alternateScope"])||row["primaryScope"]["role"]!=parameter["role"]{continue;}
        let alternate=operative::field(row,"alternatePath")?;
        if !valid_pointer(alternate)||overlap(primary,alternate){return Err("E_SCOPE: learned correspondence overlaps primary".into());}
        if selected_coordinates(native,alternate,row,b)?.is_none(){continue;}
        if native.pointer(primary).is_some()&&scope(native,primary,b)?!=row["primaryScope"]{continue;}
        let fit=strings(&row["constructionGroups"])?;let held=strings(&row["developmentGroups"])?;
        if fit.len()<2||held.len()<2||!fit.is_disjoint(&held){return Err("E_EVIDENCE: discovered law lacks independent development observations".into());}
        if rows.iter().any(|prior:&&Value|prior["alternatePath"].as_str().is_some_and(|p|overlap(p,alternate))){return Err("E_AMBIGUOUS: competing learned coordinate laws".into());}
        rows.push(row);
    }Ok(rows)
}

// Called only with the Methodology's actual retained owned profile in the
// production closure. The independent learning release path is unchanged.
pub(super) fn mutate_with_learning(native:&Value,parameter:&Value,random:&Value,learned:&Value,b:&mut Budget<'_>)->Result<Value>{
    if parameter.get("semanticAlignment").is_some(){return mutate_aligned(native,parameter,random,b);}
    let path=operative::field(parameter,"path")?;
    let active=active_correspondences(native,parameter,learned,b)?;
    let refuse=|state:&str|json!({"native":native,"trace":{"kind":"owned-native-parameter-mutation","parameter":parameter["role"],"path":path,"applied":false,"state":state}});
    let mut old=native.pointer(path).and_then(|v|real(v).ok());
    if native.pointer(path).is_some()&&old.is_none(){return Ok(refuse("native-numeric-parameter-unavailable"));}
    for row in &active{
        let alternate=operative::field(row,"alternatePath")?;
        let Some((_,values))=selected_coordinates(native,alternate,row,b)?else{return Ok(refuse("learned-correspondence-unavailable"));};
        let axis=usize::try_from(row["axis"].as_u64().ok_or("E_TYPE: discovered axis")?)?;
        if row["width"].as_u64()!=Some(values.len()as u64)||axis>=values.len(){return Ok(refuse("learned-correspondence-shape-conflict"));}
        let knots=learned_knots(row)?;b.charge(knots.len()as u64,0)?;
        let Some(x)=interpolate(&knots,values[axis],true)else{return Ok(refuse("learned-correspondence-outside-observed-domain"));};
        if old.is_some_and(|v|!near(v,x)){return Ok(refuse("learned-correspondence-conflict"));}
        if old.is_none(){old=Some(x);}
    }
    let Some(old)=old else{return Ok(refuse("native-numeric-parameter-unavailable"));};
    let draw=real(random)?;if !(0.0..=1.0).contains(&draw){return Err("E_RANGE: bounded mutation draw".into());}
    let lower=real(&parameter["minimum"])?;let upper=real(&parameter["maximum"])?;
    if lower>=upper{return Err("E_RANGE: authored mutation interval".into());}
    let new=match parameter["mode"].as_str(){Some("resample")=>lower+(upper-lower)*draw,
        Some("offset")=>(old+real(&parameter["maximumStep"])?*(2.0*draw-1.0)).clamp(lower,upper),
        _=>return Err("E_TYPE: authored native parameter mutation law".into())};
    if !new.is_finite()||new<lower||new>upper{return Err("E_NUMERIC: learned coordinate escaped authored interval".into());}
    let extent=crate::native_program::value_bytes(native,b.limits.memory_bytes,0)?;
    if extent>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: atomic learned native parameter patch".into());}
    let mut output=native.clone();let mut changes=Vec::new();
    if let Some(primary)=output.pointer_mut(path){*primary=json!(new);}
    for row in active{
        b.branch()?;let alternate=operative::field(row,"alternatePath")?;
        let knots=learned_knots(row)?;b.charge(knots.len()as u64,0)?;
        let Some(value)=interpolate(&knots,new,false)else{return Ok(refuse("learned-correspondence-outside-observed-domain"));};
        if !interpolate(&knots,value,true).is_some_and(|x|near(x,new)){return Ok(refuse("learned-correspondence-inverse-conflict"));}
        let Some((selected,values))=selected_coordinates(&output,alternate,row,b)?else{return Ok(refuse("learned-correspondence-unavailable"));};
        let axis=usize::try_from(row["axis"].as_u64().ok_or("E_TYPE: discovered coordinate axis")?)?;
        if axis>=values.len()||row["width"].as_u64()!=Some(values.len()as u64){return Ok(refuse("learned-correspondence-shape-conflict"));}
        let target=output.pointer_mut(&selected).ok_or("E_INTEGRITY: discovered representation disappeared")?;
        let before=target.clone();
        if let Some(values)=target.as_array_mut(){values[axis]=json!(value);}else{*target=json!(value);}
        changes.push(json!({"path":selected,"representationPath":alternate,"before":before,"after":target,"lawDigest":operative::digest("native-learned-correspondence/v1",row)?,"episodes":row["episodes"]}));
    }
    Ok(json!({"native":output,"trace":{"kind":"owned-native-parameter-mutation","parameter":parameter["role"],"path":path,
        "before":old,"after":new,"interval":[lower,upper],"law":parameter["mode"],"applied":true,
        "learnedCorrespondences":changes,"independentAcceptance":false}}))
}

fn strings(value:&Value)->Result<BTreeSet<String>>{
    value.as_array().ok_or("E_EVIDENCE: exact operational provenance groups")?.iter()
        .map(|v|v.as_str().filter(|v|!v.is_empty()).map(str::to_owned)
            .ok_or_else(||"E_EVIDENCE: nonempty provenance group".into())).collect()
}
fn as_object<'a>(value:&'a Value,path:&str)->Result<&'a serde_json::Map<String,Value>>{
    value.pointer(path).and_then(Value::as_object).ok_or_else(||format!("E_TYPE: actual native object at {path}").into())
}
fn pointer<'a>(value:&'a Value,path:&str)->Option<&'a Value>{
    if path.is_empty(){Some(value)}else{value.pointer(path)}
}
fn scope(root:&Value,path:&str,b:&mut Budget<'_>)->Result<Value>{
    let mut fields=serde_json::Map::new();
    for key in ["units","unit","frame","coordinateFrame","semanticType","role","semanticAnchor","representation"]{
        let mut current=path;
        loop{
            b.charge(current.len()as u64+1,0)?;
            if let Some(value)=pointer(root,current).and_then(|v|v.get(key)).filter(|v|!v.is_null()){
                fields.insert(key.into(),value.clone());break;
            }
            if current.is_empty(){break;}
            current=current.rsplit_once('/').ok_or("E_TYPE: native field pointer")?.0;
        }
    }
    Ok(Value::Object(fields))
}
fn parameter_digest(parameter:&Value)->Result<String>{operative::digest("native-search-parameter/v1",parameter)}

// A correspondence is an owned, evidence-bound statement about two
// actual scalar or vector representations. A pointer match or similar numeric values
// alone is never evidence of semantic identity. The canonical coordinate
// is an authored parameter domain, not an artistic score or taxonomy.
fn real(value:&Value)->Result<f64>{
    if value.as_i64().is_some_and(|n|n.unsigned_abs()>(1u64<<53))||value.as_u64().is_some_and(|n|n>(1u64<<53)){
        return Err("E_NUMERIC: parameter cannot lose exact integral precision".into());
    }
    value.as_f64().filter(|v|v.is_finite()).ok_or_else(||"E_NUMERIC: finite scalar parameter required".into())
}
fn valid_pointer(path:&str)->bool{
    path.starts_with('/')&&path.len()<=4096&&path.split('/').skip(1).all(|part|{
        let mut chars=part.chars();while let Some(c)=chars.next(){if c=='~'&&!matches!(chars.next(),Some('0'|'1')){return false;}}true
    })
}
fn overlap(a:&str,z:&str)->bool{
    a==z||a.strip_prefix(z).is_some_and(|v|v.starts_with('/'))||z.strip_prefix(a).is_some_and(|v|v.starts_with('/'))
}
// The same authored scalar coordinate can be embedded in a finite native
// vector. Its projection and update direction must be dual: the latter
// changes that coordinate without replacing the vector's other degrees of
// freedom. A zero, singular or non-finite map is never a correspondence.
fn vector_map(variant:&Value)->Result<Option<(Vec<f64>,Vec<f64>)>>{
    if variant.get("projection").is_none()&&variant.get("direction").is_none(){return Ok(None);}
    let projection=variant["projection"].as_array().filter(|v|!v.is_empty()&&v.len()<=16)
        .ok_or("E_TYPE: bounded semantic coordinate projection")?.iter().map(real).collect::<Result<Vec<_>>>()?;
    let direction=variant["direction"].as_array().filter(|v|v.len()==projection.len())
        .ok_or("E_TYPE: exact semantic coordinate update direction")?.iter().map(real).collect::<Result<Vec<_>>>()?;
    let dual=projection.iter().zip(&direction).map(|(a,z)|a*z).sum::<f64>();
    if !dual.is_finite()||(dual-1.0).abs()>1e-10{return Err("E_EVIDENCE: vector update direction must be dual to the authored projection".into());}
    Ok(Some((projection,direction)))
}
fn project(value:&Value,variant:&Value)->Result<f64>{
    let offset=real(&variant["offset"])?;
    let mapped=if let Some((projection,_))=vector_map(variant)?{
        let coordinates=value.as_array().filter(|a|a.len()==projection.len()).ok_or("E_TYPE: actual semantic vector extent")?;
        let coordinates=coordinates.iter().map(real).collect::<Result<Vec<_>>>()?;
        projection.iter().zip(coordinates).map(|(p,x)|p*x).sum::<f64>()+offset
    }else{real(value)?*real(&variant["scale"])?+offset};
    if !mapped.is_finite(){return Err("E_NUMERIC: non-finite semantic coordinate".into());}Ok(mapped)
}
fn update_coordinate(old:&Value,variant:&Value,coordinate:f64)->Result<Value>{
    if let Some((projection,direction))=vector_map(variant)?{
        let delta=coordinate-project(old,variant)?;
        let coordinates=old.as_array().filter(|v|v.len()==projection.len()).ok_or("E_TYPE: actual semantic vector extent")?;
        let updated=coordinates.iter().zip(direction).map(|(x,d)|{
            let value=real(x)?+d*delta;
            if !value.is_finite(){return Err("E_NUMERIC: non-finite semantic vector update".into());}Ok(json!(value))
        }).collect::<Result<Vec<_>>>()?;
        Ok(json!(updated))
    }else{
        let value=(coordinate-real(&variant["offset"])?)/real(&variant["scale"])?;
        if !value.is_finite(){return Err("E_NUMERIC: non-finite semantic scalar update".into());}
        Ok(json!(value))
    }
}
fn alignment(parameter:&Value)->Result<Option<&Value>>{
    let Some(value)=parameter.get("semanticAlignment")else{return Ok(None);};
    let canonical=&value["canonicalScope"];
    if value.as_object().is_none_or(|m|m.len()!=4)||canonical.as_object().is_none_or(|m|m.keys().any(|k|
        !matches!(k.as_str(),"role"|"semanticType"|"semanticAnchor"|"unit"|"frame")))||
        canonical["role"]!=parameter["role"]||["role","semanticType","semanticAnchor","unit","frame"].iter().any(|k|
            canonical[*k].as_str().is_none_or(str::is_empty))||
        real(&value["tolerance"])?<0.0{
        return Err("E_EVIDENCE: exact authored canonical semantic scalar scope and tolerance".into());
    }
    let evidence=value["evidence"].as_array().filter(|rows|!rows.is_empty()&&rows.len()<=256).ok_or("E_EVIDENCE: semantic correspondence original evidence")?;
    let mut roots=BTreeSet::new();
    for root in evidence{
        let hash=root.as_str().ok_or("E_EVIDENCE: correspondence evidence root")?;
        if hash.len()!=64||!hash.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f'))||!roots.insert(hash){
            return Err("E_EVIDENCE: exact distinct semantic correspondence evidence roots".into());
        }
    }
    let variants=value["variants"].as_array().filter(|v|!v.is_empty()&&v.len()<=64).ok_or("E_RESOURCE: bounded semantic representation variants")?;
    let mut paths=Vec::<&str>::new();
    for variant in variants{
        let path=operative::field(variant,"path")?;let local=&variant["scope"];
        let vector=vector_map(variant)?;
        let shape=if vector.is_some(){variant.as_object().is_some_and(|m|m.len()==5&&m.keys().all(|k|matches!(k.as_str(),"path"|"scope"|"projection"|"direction"|"offset")))}
            else{variant.as_object().is_some_and(|m|m.len()==4&&m.keys().all(|k|matches!(k.as_str(),"path"|"scope"|"scale"|"offset")))};
        if !shape||!valid_pointer(path)||paths.iter().any(|p|overlap(p,path))||
            local.as_object().is_none_or(|m|m.keys().any(|k|!matches!(k.as_str(),"role"|"semanticType"|"semanticAnchor"|"unit"|"units"|"frame"|"coordinateFrame"|"representation")))||
            local["role"]!=canonical["role"]||local["semanticType"]!=canonical["semanticType"]||local["semanticAnchor"]!=canonical["semanticAnchor"]||
            !["unit","units"].iter().any(|k|local[*k].as_str().is_some_and(|v|!v.is_empty()))||
            !["frame","coordinateFrame"].iter().any(|k|local[*k].as_str().is_some_and(|v|!v.is_empty()))||
            local["representation"].as_str().is_none_or(str::is_empty)||(vector.is_none()&&real(&variant["scale"])?==0.0){
            return Err("E_EVIDENCE: semantic variant must bind actual identity, representation, local unit/frame and a nonzero affine coordinate map".into());
        }
        real(&variant["offset"])?;paths.push(path);
    }
    if !paths.iter().any(|p|Some(*p)==parameter["path"].as_str()){
        return Err("E_EVIDENCE: semantic correspondence must include the actual authored parameter path".into());
    }
    Ok(Some(value))
}
fn paths_for(parameter:&Value)->Result<Vec<&str>>{
    if let Some(aligned)=alignment(parameter)?{
        aligned["variants"].as_array().unwrap().iter().map(|row|operative::field(row,"path")).collect()
    }else{Ok(vec![operative::field(parameter,"path")?])}
}
// Resolve all simultaneously active representations and verify agreement
// before permitting the actual common-coordinate mutation. Missing paths
// are inapplicable; a present but contradictory representation is not.
fn bindings(native:&Value,parameter:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    let Some(aligned)=alignment(parameter)?else{return Ok(None);};
    let mut values=Vec::new();let mut canonical=None;
    let tolerance=real(&aligned["tolerance"])?;
    for variant in aligned["variants"].as_array().unwrap(){
        b.branch()?;let path=operative::field(variant,"path")?;
        let Some(value)=native.pointer(path)else{continue;};
        let Ok(mapped)=project(value,variant)else{return Ok(None);};
        let actual=scope(native,path,b)?;
        if actual!=variant["scope"]{return Ok(None);}
        if !mapped.is_finite()||mapped<real(&parameter["minimum"])?-tolerance||mapped>real(&parameter["maximum"])?+tolerance||
            canonical.is_some_and(|prior:f64|(prior-mapped).abs()>tolerance){
            return Ok(None);
        }
        if canonical.is_none(){canonical=Some(mapped);}
        values.push(json!({"path":path,"old":value,"scope":actual,"variant":variant,"canonical":mapped}));
    }
    let digest=operative::digest("native-semantic-correspondence/v1",aligned)?;
    Ok(canonical.map(|old|json!({"old":old,"values":values,"scope":aligned["canonicalScope"],
        "alignmentDigest":digest,
        "evidence":aligned["evidence"],"tolerance":tolerance})))
}
// Discovery and learning consume the same actual source projection as
// mutation. This digest binds the complete evidence-scoped mapping, not
// merely an inferred equality between vector positions.
pub(super) fn aligned_observation(native:&Value,path:&str,parameter:&Value,b:&mut Budget<'_>)->Result<Option<(f64,String)>>{
    let Some(bound)=bindings(native,parameter,b)?else{return Ok(None);};
    let Some(row)=bound["values"].as_array().unwrap().iter().find(|row|row["path"]==path)else{return Ok(None);};
    Ok(Some((real(&row["canonical"])?,operative::field(&bound,"alignmentDigest")?.to_owned())))
}
pub(super) fn observation_catalog(parameters:&Value)->Result<BTreeMap<&str,&Value>>{
    let rows=parameters.as_array().filter(|v|v.len()<=4096).ok_or("E_RESOURCE: aligned observation catalog")?;
    let mut result=BTreeMap::new();
    for parameter in rows{
        if alignment(parameter)?.is_none(){return Err("E_TYPE: observed correspondence must be explicitly authored".into());}
        for path in paths_for(parameter)?{
            if result.len()>=4096||result.insert(path,parameter).is_some(){return Err("E_SCOPE: duplicate aligned observation path".into());}
        }
    }
    Ok(result)
}
fn observed_scope(native:&Value,path:&str,parameter:&Value,b:&mut Budget<'_>)->Result<Option<Value>>{
    if alignment(parameter)?.is_some(){
        let Some(bound)=bindings(native,parameter,b)?else{return Ok(None);};
        if !bound["values"].as_array().unwrap().iter().any(|row|row["path"]==path){return Ok(None);}
        Ok(Some(json!({"semanticScope":bound["scope"],"alignmentDigest":bound["alignmentDigest"],"evidence":bound["evidence"]})))
    }else{
        Ok(native.pointer(path).and_then(|v|real(v).ok()).map(|_|scope(native,path,b)).transpose()?)
    }
}
pub(super) fn mutate_aligned(native:&Value,parameter:&Value,random:&Value,b:&mut Budget<'_>)->Result<Value>{
    let Some(bound)=bindings(native,parameter,b)?else{return Ok(json!({"native":native,"trace":{"kind":"owned-native-parameter-mutation",
        "parameter":parameter["role"],"path":parameter["path"],"applied":false,"state":"semantic-alignment-unavailable-or-conflicted"}}));};
    let random=real(random)?;if !(0.0..=1.0).contains(&random){return Err("E_RANGE: bounded mutation draw".into());}
    let old=real(&bound["old"])?;let lower=real(&parameter["minimum"])?;let upper=real(&parameter["maximum"])?;
    let new=match parameter["mode"].as_str(){
        Some("resample")=>lower+(upper-lower)*random,
        Some("offset")=>(old+real(&parameter["maximumStep"])?*(2.0*random-1.0)).clamp(lower,upper),
        _=>return Err("E_TYPE: authored native parameter mutation law".into())
    };
    if !new.is_finite()||new<lower||new>upper{return Err("E_NUMERIC: aligned mutation escaped authored interval".into());}
    let extent=crate::native_program::value_bytes(native,b.limits.memory_bytes,0)?;
    if extent>b.limits.memory_bytes/4{return Err("E_RESOURCE_EXHAUSTED: atomic aligned native parameter patch".into());}
    let mut output=native.clone();let mut changes=Vec::new();
    for row in bound["values"].as_array().unwrap(){
        b.branch()?;let path=operative::field(row,"path")?;
        let value=update_coordinate(&row["old"],&row["variant"],new)?;
        if (project(&value,&row["variant"])?-new).abs()>real(&bound["tolerance"])?{
            return Err("E_NUMERIC: representation cannot preserve the declared canonical coordinate".into());
        }
        let current=output.pointer_mut(path).ok_or("E_INTEGRITY: actual representation disappeared")?;
        if *current!=row["old"]{return Err("E_INTEGRITY: aligned source coordinate changed".into());}
        *current=value.clone();
        changes.push(json!({"path":path,"before":row["old"],"after":value,"scope":row["scope"]}));
    }
    let verified=bindings(&output,parameter,b)?.ok_or("E_INTEGRITY: aligned patch did not preserve all actual correspondences")?;
    Ok(json!({"native":output,"trace":{"kind":"owned-native-parameter-mutation","parameter":parameter["role"],
        "path":parameter["path"],"before":old,"after":new,"interval":[lower,upper],"law":parameter["mode"],"applied":true,
        "semanticAlignment":{"digest":bound["alignmentDigest"],"evidence":bound["evidence"],"scope":bound["scope"],
            "changes":changes,"verifiedCanonical":verified["old"],"independentAcceptance":false}}}))
}
pub(super) fn focused(native:&Value,parameters:&Value,paths:&Value,b:&mut Budget<'_>)->Result<Value>{
    parameter_catalog(parameters,b)?;
    let paths=strings(paths)?;let mut result=Vec::new();
    for(index,parameter)in parameters.as_array().unwrap().iter().enumerate(){
        for path in paths_for(parameter)?{
            b.branch()?;
            if paths.contains(path)&&observed_scope(native,path,parameter,b)?.is_some(){result.push(index);break;}
        }
    }
    Ok(json!(result))
}
fn parameter_catalog<'a>(parameters:&'a Value,b:&mut Budget<'_>)->Result<BTreeMap<String,&'a Value>>{
    let rows=parameters.as_array().filter(|v|!v.is_empty()&&v.len()<=4096).ok_or("E_RESOURCE: authored search parameter extent")?;
    let mut catalog=BTreeMap::new();let mut occupied=Vec::<&str>::new();
    for row in rows{
        b.branch()?;
        let path=operative::field(row,"path")?;
        let role=operative::field(row,"role")?;
        let minimum=row["minimum"].as_f64().filter(|v|v.is_finite()).ok_or("E_TYPE: authored parameter minimum")?;
        let maximum=row["maximum"].as_f64().filter(|v|v.is_finite()).ok_or("E_TYPE: authored parameter maximum")?;
        if !path.starts_with('/')||path.len()>4096||role.trim().is_empty()||minimum>=maximum||
            !matches!(row["mode"].as_str(),Some("offset"|"resample"))||
            catalog.insert(path.to_owned(),row).is_some(){
            return Err("E_TYPE: unique bounded typed native search parameter".into());
        }
        for variant in paths_for(row)?{
            b.charge(occupied.len()as u64+1,0)?;
            if occupied.len()>=4096||occupied.iter().any(|p|overlap(p,variant)){return Err("E_SCOPE: overlapping authored parameter representation paths".into());}
            occupied.push(variant);
        }
    }Ok(catalog)
}
fn frontier(candidate:&Value)->Option<&Value>{
    let result=candidate.pointer("/integrationEvidence/variableDiscovery")?;
    (result["schema"]=="asterion.native-intervention-discovery/1"&&result["complete"]==true&&
        result["independentAcceptance"]==false&&result["canonicalMutation"]==false&&
        result["latticeDigest"].is_string()&&candidate["native"].is_object()).then_some(result)
}
fn responds(row:&Value)->bool{
    row["declaredMeasurement"]==false&&row["scopeMetadataConsistent"]==true&&
        row["unavailableInterventions"]==0&&row["numericResponse"]["unknownCoefficients"]==0&&
        (row["numericResponse"]["strongestMixed"]["coefficient"].as_f64().is_some_and(|x|x.is_finite()&&x!=0.0)||
         row["contextualResponses"].as_array().is_some_and(|rows|rows.iter().any(|r|r["contextDependent"]==true&&r["unknownPairs"]==0)))
}
#[derive(Default)]
struct Response{
    positive:BTreeSet<String>,
    negative:BTreeSet<String>,
    lattices:BTreeSet<String>,
    scopes:Option<Value>,
    parameter:Option<Value>,
    groups:BTreeSet<String>,
}
// All snapshots are obtained by the existing experience-learning entry,
// which checks trusted signed file records, learning rights and the
// development/sealed boundary. The algorithm also validates this shape so
// ordinary operation invocation cannot be confused with accepted learning.
pub(super) fn learn(evidence:&Value,parameters:&Value,owner:&str,previous:&Value,b:&mut Budget<'_>)->Result<Value>{
    let catalog=parameter_catalog(parameters,b)?;
    let mut by_path=BTreeMap::new();
    for parameter in catalog.values(){for path in paths_for(parameter)?{by_path.insert(path,*parameter);}}
    let records=evidence.as_array().filter(|rows|rows.len()>=2&&rows.len()<=64)
        .ok_or("E_PENDING: at least two actual operational experiment episodes")?;
    let mut scopes=BTreeMap::<(String,String),Response>::new();
    let mut pairs=Pairs::new();
    let mut episodes=BTreeSet::new();
    // Retain every admitted observation. Later stages and provenance aliases
    // are joined into connected work components rather than being dropped:
    // an adverse observation from a related episode still has evidential force.
    let mut work_groups=BTreeMap::<String,BTreeSet<String>>::new();
    let mut total=0u64;
    let limit=b.limits.memory_bytes/4;
    for record in records{
        b.branch()?;
        let root=operative::field(record,"root")?;
        let episode=&record["native"];
        let payload=&episode["payload"];
        let stats=&payload["statistics"];
        let specification=&stats["taskSpecification"];
        let entry=&specification["entry"];
        if episode["type"]!="evolution:experience"||episode["authority"]!=owner||
            payload["episodeId"]!=root||record["provenance"]["kind"]!="operational-feedback"||
            stats["learningAllowed"]!=true||stats["sealedTruth"]!=false||
            !matches!(stats["partition"].as_str(),Some("construction"|"development"))||
            entry["namespace"]!=owner||entry["operation"]!="methodology.produce-task"||
            specification["context"]["learning"]["assignedBeforeExecution"]!=true||
            !episodes.insert(root.to_owned()){
            return Err("E_AUTHORITY: reusable learning requires actual authorized unsealed Methodology experiment memory".into());
        }
        let groups=strings(&stats["groups"])?;
        if groups.is_empty(){return Err("E_EVIDENCE: experiment has no actual provenance grouping".into());}
        // Two stages, reruns or aliases of the same original work cannot
        // inflate cross-work evidence. Count at most one independent group.
        let work=operative::digest("intervention-learning-work/v1",&json!({
            "entry":entry,"request":specification["request"],"pins":specification["pins"]
        }))?;
        work_groups.entry(work.clone()).or_default().extend(groups.iter().cloned());
        let Some(population)=stats.pointer("/after/native_state/population").and_then(Value::as_array)else{continue;};
        let mut local=BTreeMap::<(String,String),(bool,bool,BTreeSet<String>,Value)>::new();
        for candidate in population{
            b.branch()?;
            let Some(discovery)=frontier(candidate)else{continue;};
            let lattice=operative::field(discovery,"latticeDigest")?;
            let variables=discovery["variables"].as_array().ok_or("E_EVIDENCE: complete discovered native variable rows")?;
            collect_pairs(&mut pairs,&candidate["native"],variables,&catalog,&by_path,&work,root,stats["partition"]=="construction",&mut total,b)?;
            for row in variables{
                b.branch()?;
                let path=operative::field(row,"path")?;
                let Some(parameter)=by_path.get(path)else{continue;};
                if row["declaredMeasurement"]!=false||row["scopeMetadataConsistent"]!=true||row["unavailableInterventions"]!=0||row["numericResponse"]["unknownCoefficients"]!=0{continue;}
                if let Some(policy)=alignment(parameter)?{
                    let Some((_,digest))=aligned_observation(&candidate["native"],path,parameter,b)?else{continue;};
                    // Legacy scalar rows were actual local scalar
                    // observations. Vector evidence must come from the
                    // exact projected intervention lattice.
                    let vector=policy["variants"].as_array().unwrap().iter().any(|v|v["path"]==path&&v.get("projection").is_some());
                    if (vector||row.get("alignmentDigest").is_some())&&row["alignmentDigest"]!=digest{continue;}
                }else if pointer(&candidate["native"],path).and_then(Value::as_f64).is_none(){continue;}
                let Some(actual_scope)=observed_scope(&candidate["native"],path,parameter,b)?else{continue;};
                let canonical_path=operative::field(parameter,"path")?;
                // The exact authored role/path is necessary, but it does not
                // prove unrelated native entities have the same semantics.
                // Repeated evidence is pooled only within equal local scope.
                let key=(canonical_path.to_owned(),operative::digest("native-search-scope/v1",&actual_scope)?);
                if !local.contains_key(&key){
                    total=total.checked_add(crate::native_program::value_bytes(&actual_scope,limit,0)?+path.len()as u64+1024)
                        .filter(|n|*n<=limit).ok_or("E_RESOURCE_EXHAUSTED: cross-experiment variable frontier")?;
                }
                let observation=local.entry(key).or_insert((false,false,BTreeSet::new(),actual_scope));
                let support=responds(row);observation.0|=support;observation.1|=!support;
                observation.2.insert(lattice.to_owned());
                b.charge(1,0)?;
                // Retain the actual declaration, not a learned replacement of
                // its units, bounds, role, or preconditions.
                let _=parameter_digest(parameter)?;
            }
        }
        for((path,scope_key),(positive,negative,lattices,local_scope))in local{
            b.branch()?;
            let parameter=catalog.get(&path).ok_or("E_INTEGRITY: authored search parameter disappeared")?;
            let row=scopes.entry((path,scope_key)).or_default();
            if positive{row.positive.insert(work.clone());}if negative{row.negative.insert(work.clone());}
            row.lattices.extend(lattices);row.groups.extend(groups.iter().cloned());
            row.scopes=Some(local_scope);row.parameter=Some((**parameter).clone());
            total=total.checked_add(256+groups.iter().map(|g|g.len()as u64+64).sum::<u64>())
                .filter(|n|*n<=limit).ok_or("E_RESOURCE_EXHAUSTED: cross-experiment provenance frontier")?;
        }
    }
    // Deterministic transitive lineage union. Two works sharing any group,
    // even through a third work, cannot count as independent support.
    let mut components:Vec<(BTreeSet<String>,BTreeSet<String>)>=Vec::new();
    for(work,groups)in work_groups{
        b.branch()?;let mut component=(BTreeSet::from([work]),groups);
        let mut i=0;
        while i<components.len(){
            b.charge(component.1.len() as u64+components[i].1.len() as u64+1,0)?;
            if !component.1.is_disjoint(&components[i].1){
                let prior=components.remove(i);component.0.extend(prior.0);component.1.extend(prior.1);i=0;
            }else{i+=1;}
        }
        components.push(component);
    }
    let mut independent=BTreeMap::new();
    for (works,_) in &components{
        let id=operative::digest("intervention-independent-work-component/v1",&json!(works))?;
        for work in works{independent.insert(work.clone(),id.clone());}
    }
    let proposed=discover_correspondences(&pairs,&catalog,&independent,b)?;
    let correspondences=reconcile_correspondences(proposed,&pairs,&catalog,&by_path,previous,b)?;
    let mut observed_components=BTreeSet::new();
    let mut candidates=Vec::new();
    let mut rejected=Vec::new();
    for((path,scope_digest),row)in scopes{
        b.branch()?;
        let parameter=row.parameter.ok_or("E_INTEGRITY: observed search parameter")?;
        let support=row.positive.iter().filter_map(|work|independent.get(work).cloned()).collect::<BTreeSet<_>>();
        let conflict=row.negative.iter().filter_map(|work|independent.get(work).cloned()).collect::<BTreeSet<_>>();
        observed_components.extend(support.iter().cloned());observed_components.extend(conflict.iter().cloned());
        let positive=support.len();let negative=conflict.len();
        let witness=json!({"path":path,"role":parameter["role"],"parameterDigest":parameter_digest(&parameter)?,
            "scope":row.scopes,"scopeDigest":scope_digest,"positiveWorks":support,"negativeWorks":conflict,"observedPositiveEpisodes":row.positive,"observedNegativeEpisodes":row.negative,
            "lattices":row.lattices,"sourceGroups":row.groups,"observedResponseOnly":true});
        // Conservative eligibility: repeated responses in distinct works,
        // with no contradictory observed work in this exact scope. Keep
        // contradictions separately; a larger search is allowed, but do not
        // convert conflict into a favorable average or artistic quality.
        if positive>=2&&negative==0&&witness["lattices"].as_array().is_some_and(|v|v.len()>=2){
            candidates.push(witness);
        }else{rejected.push(witness);}
    }
    // An independently released allocation remains useful until an actual
    // contradictory observation or changed authored parameter invalidates
    // that exact scope. A learned withdrawal goes through release too.
    if previous["schema"]==SCHEMA&&previous["state"]=="candidate-search-allocation"{
        for old in previous["parameters"].as_array().into_iter().flatten(){
            b.branch()?;
            let path=operative::field(old,"path")?;
            let Some(parameter)=catalog.get(path)else{continue;};
            if old["parameterDigest"]!=parameter_digest(parameter)?{continue;}
            let same=|row:&Value|row["path"]==old["path"]&&row["scopeDigest"]==old["scopeDigest"];
            if candidates.iter().any(same)||rejected.iter().any(|row|same(row)&&row["negativeWorks"].as_array().is_some_and(|v|!v.is_empty())){continue;}
            candidates.push(old.clone());
        }
    }
    let withdrawal=previous["schema"]==SCHEMA&&previous["state"]=="candidate-search-allocation"&&
        (previous["parameters"].as_array().is_some_and(|rows|!rows.is_empty())||previous["correspondences"].as_array().is_some_and(|rows|!rows.is_empty()))&&candidates.is_empty()&&correspondences.is_empty();
    if candidates.is_empty()&&correspondences.is_empty()&&!withdrawal{
        return Ok(json!({"schema":SCHEMA,"state":"insufficient-independent-work-evidence",
            "parameters":[],"correspondences":[],"rejected":rejected,"episodes":episodes,"independentWorkCount":observed_components.len(),
            "canonicalMutation":false,"independentAcceptance":false}));
    }
    let mut result=json!({"schema":SCHEMA,"state":"candidate-search-allocation",
        "parameters":candidates,"correspondences":correspondences,"rejected":rejected,"episodes":episodes,"independentWorkCount":observed_components.len(),
        "previousDigest":operative::digest("native-search-learning-prior/v1",previous)?,
        "canonicalMutation":false,"independentAcceptance":false,
        "meaning":"operational search-allocation hypothesis; not artistic score or causal authority"});
    // A repeat observation is not a new competence revision.
    if previous["parameters"]==result["parameters"]&&previous["rejected"]==result["rejected"]&&previous["correspondences"]==result["correspondences"]{
        result["state"]=json!("unchanged");
    }
    crate::native_program::value_bytes(&result,limit,0)?;
    Ok(result)
}
// Execute the learned policy against the new native construction. Return
// only indexes into the owner's unchanged parameter list. A stale role,
// changed range, missing value, different frame or mismatched scope cannot
// borrow the previous work's priority.
pub(super) fn eligible(native:&Value,parameters:&Value,learned:&Value,b:&mut Budget<'_>)->Result<Value>{
    let catalog=parameter_catalog(parameters,b)?;
    if learned["schema"]!=SCHEMA||learned["state"]!="candidate-search-allocation"{return Ok(json!([]));}
    let rows=learned["parameters"].as_array().ok_or("E_TYPE: learned native search allocation")?;
    let mut selected=BTreeSet::new();
    for row in rows{
        b.branch()?;
        let path=operative::field(row,"path")?;
        let Some(parameter)=catalog.get(path)else{continue;};
        if row["role"]!=parameter["role"]||row["parameterDigest"]!=parameter_digest(parameter)?||
            row["observedResponseOnly"]!=true||row["positiveWorks"].as_array().is_none_or(|v|v.len()<2)||
            row["negativeWorks"].as_array().is_none_or(|v|!v.is_empty()){continue;}
        let mut actual=None;
        for variant in paths_for(parameter)?{if let Some(value)=observed_scope(native,variant,parameter,b)?{actual=Some(value);break;}}
        let Some(actual)=actual else{continue;};
        if row["scope"]!=actual||row["scopeDigest"]!=operative::digest("native-search-scope/v1",&actual)?{continue;}
        selected.insert(path.to_owned());
    }
    for(path,parameter)in &catalog{
        if !active_correspondences(native,parameter,learned,b)?.is_empty(){selected.insert(path.clone());}
    }
    let mut result=Vec::new();
    for(index,row)in parameters.as_array().ok_or("E_TYPE: authored parameters")?.iter().enumerate(){
        if selected.contains(operative::field(row,"path")?){result.push(index);}
    }
    Ok(json!(result))
}

#[cfg(test)]
mod tests{
    use super::*;
    fn parameter()->Value{json!([{"path":"/joint/value","role":"joint","minimum":0.0,"maximum":2.0,"mode":"resample"}])}
    fn episode(id:&str,group:&str,seed:u64,response:bool)->Value{
        let candidate=json!({"native":{"joint":{"role":"joint","unit":"m","value":1.0}},"integrationEvidence":{"variableDiscovery":{
            "schema":"asterion.native-intervention-discovery/1","complete":true,"independentAcceptance":false,"canonicalMutation":false,
            "latticeDigest":format!("lattice-{id}"),"variables":[{"path":"/joint/value","declaredMeasurement":false,
            "scopeMetadataConsistent":true,"unavailableInterventions":0,"numericResponse":{"unknownCoefficients":0,
                "strongestMixed":if response{json!({"coefficient":1.0})}else{Value::Null}}}]}}});
        json!({"root":id,"provenance":{"kind":"operational-feedback"},"native":{"type":"evolution:experience","authority":"owner",
            "payload":{"episodeId":id,"statistics":{"learningAllowed":true,"sealedTruth":false,"partition":"development",
                "groups":[group],"taskSpecification":{"entry":{"namespace":"owner","operation":"methodology.produce-task"},
                    "context":{"learning":{"assignedBeforeExecution":true}},"request":{"seed":seed},"pins":[]},
                "after":{"native_state":{"population":[candidate]}}}}}})
    }
    #[test]fn aligned_parameter_updates_two_actual_representations_and_refuses_disagreement(){
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:10_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let canonical=json!({"role":"joint","semanticType":"length","semanticAnchor":"joint-1","unit":"m","frame":"body"});
        let mut metric=canonical.clone();metric["representation"]=json!("metric");
        let mut centimetre=canonical.clone();centimetre["unit"]=json!("cm");centimetre["representation"]=json!("centimetre");
        let parameter=json!({"path":"/metric/value","role":"joint","minimum":0.0,"maximum":2.0,"mode":"resample",
            "semanticAlignment":{"canonicalScope":canonical,"tolerance":1e-8,"evidence":["a".repeat(64)],
            "variants":[{"path":"/metric/value","scope":metric,"scale":1.0,"offset":0.0},
                {"path":"/centimetre/value","scope":centimetre,"scale":0.01,"offset":0.0}]}});
        metric["value"]=json!(1.0);centimetre["value"]=json!(100.0);
        let native=json!({"metric":metric,"centimetre":centimetre});
        let params=json!([parameter]);
        assert_eq!(focused(&native,&params,&json!(["/centimetre/value"]),&mut b).unwrap(),json!([0]));
        let result=mutate_aligned(&native,&params[0],&json!(0.75),&mut b).unwrap();
        assert_eq!(result["trace"]["applied"],true);
        assert_eq!(result["native"]["metric"]["value"],1.5);
        assert_eq!(result["native"]["centimetre"]["value"],150.0);
        let mut conflicting=native.clone();conflicting["centimetre"]["value"]=json!(50.0);
        let refused=mutate_aligned(&conflicting,&params[0],&json!(0.75),&mut b).unwrap();
        assert_eq!(refused["trace"]["applied"],false);assert_eq!(refused["native"],conflicting);
    }
    #[test]fn scalar_and_vector_coordinates_share_a_mutation_without_erasing_other_dimensions(){
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:10_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let canonical=json!({"role":"joint","semanticType":"coordinate","semanticAnchor":"joint-1","unit":"m","frame":"body"});
        let mut scalar=canonical.clone();scalar["representation"]=json!("scalar");
        let mut vector=canonical.clone();vector["representation"]=json!("vector");
        let parameter=json!({"path":"/scalar/value","role":"joint","minimum":0.0,"maximum":2.0,"mode":"resample",
            "semanticAlignment":{"canonicalScope":canonical,"tolerance":1e-8,"evidence":["a".repeat(64)],
            "variants":[{"path":"/scalar/value","scope":scalar,"scale":1.0,"offset":0.0},
                {"path":"/vector/value","scope":vector,"projection":[1.0,0.0],"direction":[1.0,0.0],"offset":0.0}]}});
        scalar["value"]=json!(1.0);vector["value"]=json!([1.0,7.0]);
        let native=json!({"scalar":scalar,"vector":vector});
        assert_eq!(aligned_observation(&native,"/vector/value",&parameter,&mut b).unwrap().unwrap().0,1.0);
        let mutated=mutate_aligned(&native,&parameter,&json!(0.75),&mut b).unwrap();
        assert_eq!(mutated["native"]["vector"]["value"],json!([1.5,7.0]));
        assert_eq!(mutated["native"]["scalar"]["value"],json!(1.5));
        let mut bad=parameter.clone();bad["semanticAlignment"]["variants"][1]["direction"]=json!([0.0,1.0]);
        assert!(alignment(&bad).is_err());
    }
    fn paired_episode(id:&str,group:&str,partition:&str,x:f64,y:f64,other:f64)->Value{
        let mut e=episode(id,group,id.bytes().map(u64::from).sum(),true);
        let stats=&mut e["native"]["payload"]["statistics"];stats["partition"]=json!(partition);
        let candidate=&mut stats["after"]["native_state"]["population"][0];
        candidate["native"]=json!({"joint":{"role":"joint","semanticType":"coordinate","semanticAnchor":"joint-1","unit":"m","frame":"body","representation":"scalar","value":x},
            "other":{"role":"joint","semanticType":"coordinate","semanticAnchor":"joint-1","unit":"native","frame":"other","representation":"vector","value":[y,other]}});
        candidate["integrationEvidence"]["variableDiscovery"]["variables"].as_array_mut().unwrap().push(json!({
            "path":"/other/value","declaredMeasurement":false,"scopeMetadataConsistent":true,"unavailableInterventions":0}));
        e
    }
    #[test]fn nonlinear_observed_correspondence_changes_actual_native_vector_without_erasing_other_coordinates(){
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:10_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let params=parameter();
        let evidence=json!([paired_episode("a","source:a","construction",0.0,0.0,11.0),
            paired_episode("b","source:b","construction",1.0,2.0,6.0),
            paired_episode("c","source:c","construction",2.0,6.0,19.0),
            paired_episode("d","source:d","development",0.5,1.0,90.0),
            paired_episode("e","source:e","development",1.5,4.0,7.0)]);
        let learned=learn(&evidence,&params,"owner",&Value::Null,&mut b).unwrap();
        assert_eq!(learned["correspondences"].as_array().unwrap().len(),1);
        let native=&evidence[1]["native"]["payload"]["statistics"]["after"]["native_state"]["population"][0]["native"];
        let result=mutate_with_learning(native,&params[0],&json!(0.75),&learned,&mut b).unwrap();
        assert_eq!(result["native"]["joint"]["value"],1.5);
        assert_eq!(result["native"]["other"]["value"],json!([4.0,6.0]));
        let mut alternate_only=native.clone();alternate_only.as_object_mut().unwrap().remove("joint");
        assert_eq!(eligible(&alternate_only,&params,&learned,&mut b).unwrap(),json!([0]));
        assert_eq!(mutate_with_learning(&alternate_only,&params[0],&json!(0.75),&learned,&mut b).unwrap()["native"]["other"]["value"],json!([4.0,6.0]));
        let mut conflicting=native.clone();conflicting["other"]["value"][0]=json!(5.0);
        assert_eq!(mutate_with_learning(&conflicting,&params[0],&json!(0.75),&learned,&mut b).unwrap()["trace"]["applied"],false);
        let mut alias=evidence.clone();alias[3]["native"]["payload"]["statistics"]["groups"]=json!(["source:a"]);
        assert!(learn(&alias,&params,"owner",&Value::Null,&mut b).unwrap()["correspondences"].as_array().unwrap().is_empty());
        let contrary=json!([paired_episode("f","source:f","development",0.5,1.2,0.0),
            paired_episode("g","source:g","development",1.5,4.0,1.0)]);
        assert!(learn(&contrary,&params,"owner",&learned,&mut b).unwrap()["correspondences"].as_array().unwrap().is_empty());
    }
    fn keyed_episode(id:&str,group:&str,partition:&str,x:f64,y:f64,reverse:bool)->Value{
        let mut e=paired_episode(id,group,partition,x,y,0.0);
        let candidate=&mut e["native"]["payload"]["statistics"]["after"]["native_state"]["population"][0];
        let relevant=json!({"role":"joint","semanticType":"coordinate","semanticAnchor":"joint-1","unit":"native","frame":"rig","representation":"keyed-rig","value":[y,7.0]});
        let unrelated=json!({"role":"joint","semanticType":"coordinate","semanticAnchor":"joint-2","unit":"native","frame":"rig","representation":"keyed-rig","value":[13.0,17.0]});
        candidate["native"]["other"]["value"]=if reverse{json!([unrelated,relevant])}else{json!([relevant,unrelated])};
        e
    }
    #[test]fn discovered_keyed_coordinate_survives_reordering_and_preserves_unrelated_native_rows(){
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:10_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let params=parameter();
        let evidence=json!([keyed_episode("a","source:a","construction",0.0,0.0,false),
            keyed_episode("b","source:b","construction",1.0,2.0,true),
            keyed_episode("c","source:c","construction",2.0,6.0,false),
            keyed_episode("d","source:d","development",0.5,1.0,true),
            keyed_episode("e","source:e","development",1.5,4.0,false)]);
        let learned=learn(&evidence,&params,"owner",&Value::Null,&mut b).unwrap();
        assert_eq!(learned["correspondences"].as_array().unwrap().len(),1);
        assert_eq!(learned["correspondences"][0]["coordinateSelector"]["semanticAnchor"],"joint-1");
        let native=&evidence[1]["native"]["payload"]["statistics"]["after"]["native_state"]["population"][0]["native"];
        let result=mutate_with_learning(native,&params[0],&json!(0.75),&learned,&mut b).unwrap();
        assert_eq!(result["native"]["other"]["value"][0],native["other"]["value"][0]);
        assert_eq!(result["native"]["other"]["value"][1]["value"],json!([4.0,7.0]));
        let mut duplicate=native.clone();let extra=duplicate["other"]["value"][1].clone();duplicate["other"]["value"].as_array_mut().unwrap().push(extra);
        assert!(mutate_with_learning(&duplicate,&params[0],&json!(0.75),&learned,&mut b).is_err());
    }
    #[test]fn repeated_native_response_becomes_reusable_but_scope_and_conflict_do_not(){
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(operative::Limits{work:10_000_000,memory_bytes:64<<20,..Default::default()},&cancel);
        let params=parameter();let mut rows=json!([episode("a","source:a",1,true),episode("b","source:b",2,true)]);
        let learned=learn(&rows,&params,"owner",&Value::Null,&mut b).unwrap();
        assert_eq!(learned["state"],"candidate-search-allocation");
        assert_eq!(eligible(&json!({"joint":{"role":"joint","unit":"m","value":1.5}}),&params,&learned,&mut b).unwrap(),json!([0]));
        assert_eq!(eligible(&json!({"joint":{"role":"joint","unit":"cm","value":1.5}}),&params,&learned,&mut b).unwrap(),json!([]));
        rows.as_array_mut().unwrap().push(episode("c","source:c",3,false));
        let withdrawn=learn(&rows,&params,"owner",&learned,&mut b).unwrap();
        assert_eq!(withdrawn["state"],"candidate-search-allocation");
        assert_eq!(withdrawn["parameters"],json!([]));
        assert_eq!(eligible(&json!({"joint":{"role":"joint","unit":"m","value":1.5}}),&params,&withdrawn,&mut b).unwrap(),json!([]));
        let contradictory_alias=json!([episode("a","source:a",1,true),episode("b","source:b",2,true),episode("c","source:a",3,false)]);
        assert_eq!(learn(&contradictory_alias,&params,"owner",&Value::Null,&mut b).unwrap()["state"],"insufficient-independent-work-evidence");
        let aliases=json!([episode("a","source:a",1,true),episode("b","source:a",2,true)]);
        assert_eq!(learn(&aliases,&params,"owner",&Value::Null,&mut b).unwrap()["state"],"insufficient-independent-work-evidence");
    }
}
