//! Independently authored, loss-accounted correspondence between native
//! representations. A different field layout, stable row order or coordinate
//! frame is not by itself loss. No candidate can choose the correspondence,
//! fit its transform, increase its tolerance or omit source fields.
use super::*;

fn path(s:&str)->bool{
    s.len()<=4096&&(s.is_empty()||s.starts_with('/'))&&s.split('/').skip(1).all(|part|{
        let mut chars=part.chars();while let Some(c)=chars.next(){if c=='~'&&!matches!(chars.next(),Some('0'|'1')){return false;}}true
    })
}
// JSON-pointer ancestry uses only actual '/' token separators. Prefixes
// with similar field names (for example /arm and /armour) are distinct.
fn has_ancestor(path:&str,paths:&BTreeSet<&str>)->bool{
    path.match_indices('/').any(|(index,_)|paths.contains(&path[..index]))
}
fn number(v:&Value)->Result<f64>{
    if v.as_i64().is_some_and(|n|n.unsigned_abs()>(1u64<<53))||v.as_u64().is_some_and(|n|n>(1u64<<53)){
        return Err("E_NUMERIC: correspondence would lose exact integral precision".into());
    }
    v.as_f64().filter(|n|n.is_finite()).ok_or_else(||"E_NUMERIC: finite correspondence coordinate required".into())
}
fn vector(v:&Value,n:usize)->Result<Vec<f64>>{
    if n==1&&v.is_number(){return Ok(vec![number(v)?]);}
    v.as_array().filter(|a|a.len()==n).ok_or("E_TYPE: exact correspondence vector dimension")?.iter().map(number).collect()
}
fn coordinates(law:&Value)->Result<(Vec<Vec<f64>>,Vec<f64>,f64)>{
    let rows=law["matrix"].as_array().filter(|a|!a.is_empty()&&a.len()<=4).ok_or("E_TYPE: bounded square coordinate transform")?;
    let n=rows.len();let matrix=rows.iter().map(|row|{
        row.as_array().filter(|v|v.len()==n).ok_or("E_TYPE: square coordinate transform")?.iter().map(number).collect::<Result<Vec<_>>>()
    }).collect::<Result<Vec<_>>>()?;
    let offsets=vector(&law["offset"],n)?;let tolerance=number(&law["absoluteTolerance"])?;
    if tolerance<0.0{return Err("E_RANGE: independently frozen coordinate tolerance".into());}
    // Relative pivot test: require a well-resolved invertible map. An
    // underdetermined projection cannot certify preservation.
    let mut work=matrix.clone();let scale=work.iter().flatten().map(|v|v.abs()).fold(0.0,f64::max);
    if scale==0.0{return Err("E_EVALUATION: singular coordinate transform".into());}
    for i in 0..n{
        let pivot=(i..n).max_by(|a,z|work[*a][i].abs().total_cmp(&work[*z][i].abs())).unwrap();
        work.swap(i,pivot);let diagonal=work[i][i];
        if !diagonal.is_finite()||diagonal.abs()/scale<1e-12{return Err("E_EVALUATION: singular or ill-conditioned coordinate transform".into());}
        for j in i+1..n{
            let ratio=work[j][i]/diagonal;
            for k in i+1..n{let term=work[i][k];work[j][k]-=ratio*term;}
        }
    }
    Ok((matrix,offsets,tolerance))
}
fn law_valid(law:&Value)->Result<()>{
    let keys=law.as_object().ok_or("E_TYPE: actual independent correspondence law")?;
    match law["kind"].as_str(){
        Some("exact")if keys.len()==1=>Ok(()),
        Some("keyed-rows")if keys.len()==2=>{
            let key=operative::field(law,"identityPointer")?;
            if !path(key)||key.is_empty(){return Err("E_TYPE: stable row identity pointer".into());}Ok(())
        },
        Some("semantic-symbol")if keys.len()==3=>{
            if law["source"].as_str().is_none_or(str::is_empty)||law["target"].as_str().is_none_or(str::is_empty){
                return Err("E_EVALUATION: exact independently mapped semantic labels".into());
            }Ok(())
        },
        Some("affine-coordinate")if keys.len()==6=>{
            for field in ["sourceScope","targetScope"]{
                let scope=&law[field];
                if scope.as_object().is_none_or(|m|m.len()!=3)||["semanticAnchor","unit","frame"].iter().any(|k|scope[*k].as_str().is_none_or(str::is_empty)){
                    return Err("E_EVIDENCE: exact coordinate unit, frame and semantic anchor required".into());
                }
            }
            if law["sourceScope"]["semanticAnchor"]!=law["targetScope"]["semanticAnchor"]{return Err("E_EVIDENCE: distinct coordinate semantic identities".into());}
            coordinates(law)?;Ok(())
        },
        _=>Err("E_TYPE: unknown or malformed independent correspondence law".into())
    }
}
pub(super) fn validate(v:&Value,b:&mut Budget<'_>)->Result<()>{
    if v.as_object().is_none_or(|m|m.len()!=3)||v["schema"]!="asterion.native-preservation-correspondence/1"{
        return Err("E_TYPE: actual independently authored preservation correspondence".into());
    }
    let evidence=v["evidence"].as_array().filter(|a|!a.is_empty()).ok_or("E_EVIDENCE: independent correspondence roots")?;
    let rows=v["rules"].as_array().filter(|a|!a.is_empty()).ok_or("E_RESOURCE: correspondence rule extent")?;
    let held=(evidence.len()as u64).checked_mul(128).and_then(|n|n.checked_add((rows.len()as u64).checked_mul(256)?))
        .filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: exact correspondence indices")?;
    b.charge(held,0)?;
    let mut roots=BTreeSet::new();
    for root in evidence{
        b.check()?;let root=root.as_str().ok_or("E_TYPE: correspondence evidence root")?;Digest::from_str(root)?;
        if !roots.insert(root){return Err("E_EVIDENCE: repeated correspondence evidence root".into());}
    }
    let mut sources=BTreeSet::new();let mut targets=BTreeSet::new();
    let log=u64::from(usize::BITS-rows.len().max(1).leading_zeros()).checked_mul(8).ok_or("E_LIMIT: correspondence index work")?;
    for row in rows{
        let source=operative::field(row,"sourcePointer")?;let target=operative::field(row,"targetPointer")?;
        let bytes=(source.len()as u64).checked_add(target.len()as u64).ok_or("E_LIMIT: correspondence pointer extent")?;
        b.charge(bytes.checked_add(1).and_then(|n|n.checked_mul(log)).ok_or("E_LIMIT: correspondence index work")?,0)?;
        if row.as_object().is_none_or(|m|m.len()!=3)||!path(source)||!path(target)||
            !sources.insert(source)||!targets.insert(target){
            return Err("E_EVALUATION: correspondence must be disjoint and one-to-one, not a lossy projection".into());
        }
        law_valid(&row["law"])?;
    }
    // Complete sparse ancestry check, independent of roster order. It does
    // not compare every disjoint pair, and retains all independently signed
    // roots/rules admitted by the actual work and memory grant.
    for paths in [&sources,&targets]{for pointer in paths{
        let levels=pointer.bytes().filter(|&v|v==b'/').count()as u64;
        b.charge(levels.checked_add(1).and_then(|n|n.checked_mul(log)).and_then(|n|n.checked_mul(pointer.len()as u64+1))
            .ok_or("E_LIMIT: correspondence ancestry work")?,0)?;
        if has_ancestor(pointer,paths){return Err("E_EVALUATION: overlapping correspondence source or target coverage".into());}
    }}
    Ok(())
}
pub(super) fn evidence_roots(v:&Value)->Result<Vec<Digest>>{
    v["evidence"].as_array().ok_or("E_EVIDENCE: correspondence source roots")?.iter()
        .map(|r|Digest::from_str(r.as_str().ok_or("E_TYPE: correspondence root")?)).collect()
}
fn escape(s:&str)->String{s.replace('~',"~0").replace('/',"~1")}
fn complete(value:&Value,p:&str,paths:&BTreeSet<&str>,b:&mut Budget<'_>,depth:u32)->Result<bool>{
    b.charge(1,0)?;
    if depth>b.limits.depth.min(64){return Err("E_RESOURCE_EXHAUSTED: exact correspondence coverage depth".into());}
    if paths.contains(p){return Ok(true);}
    // Include empty containers, nulls and false values. They are part of
    // the actual native source, not automatically disposable context.
    match value{
        Value::Object(m)if !m.is_empty()=>{for(k,v)in m{if !complete(v,&format!("{p}/{}",escape(k)),paths,b,depth+1)?{return Ok(false);}}Ok(true)},
        Value::Array(a)if !a.is_empty()=>{for(i,v)in a.iter().enumerate(){if !complete(v,&format!("{p}/{i}"),paths,b,depth+1)?{return Ok(false);}}Ok(true)},
        _=>Ok(false)
    }
}
fn keyed<'a>(v:&'a Value,p:&str,b:&mut Budget<'_>)->Result<BTreeMap<String,&'a Value>>{
    let rows=v.as_array().ok_or("E_TYPE: actual keyed native rows")?;
    let held=(rows.len()as u64).checked_mul(512).filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: correspondence row identity index")?;
    b.charge(held.div_ceil(16),0)?;
    let mut result=BTreeMap::new();let mut retained=0u64;
    for row in rows{
        b.charge(1,0)?;
        let identity=row.pointer(p).filter(|v|v.is_string()||v.is_i64()||v.is_u64()).ok_or("E_IDENTITY: actual stable row identity")?;
        b.charge(crate::native_program::value_bytes(identity,b.limits.memory_bytes,0)?.div_ceil(8)+1,0)?;
        let key=operative::digest("native-preservation-row-key",identity)?;
        retained=retained.checked_add(512).filter(|n|*n<=b.limits.memory_bytes/8).ok_or("E_RESOURCE_EXHAUSTED: correspondence row identity index")?;
        if result.insert(key,row).is_some(){return Err("E_IDENTITY: duplicate semantic row identity".into());}
    }
    Ok(result)
}
fn compare_law(source:&Value,target:&Value,law:&Value,b:&mut Budget<'_>)->Result<(bool,Value)>{
    match law["kind"].as_str(){
        Some("exact")=>Ok((source==target,json!({"kind":"exact"}))),
        Some("keyed-rows")=>{
            let p=operative::field(law,"identityPointer")?;
            let a=keyed(source,p,b)?;let z=keyed(target,p,b)?;
            b.charge(a.len()as u64+z.len()as u64,0)?;
            Ok((a==z,json!({"kind":"keyed-rows","sourceRows":a.len(),"targetRows":z.len(),"identityPointer":p})))
        },
        Some("semantic-symbol")=>Ok((source==&law["source"]&&target==&law["target"],json!({"kind":"semantic-symbol"}))),
        Some("affine-coordinate")=>{
            let (matrix,offsets,tolerance)=coordinates(law)?;let n=matrix.len();let a=vector(source,n)?;let z=vector(target,n)?;
            let mut residual=0.0f64;let mut equal=true;
            for i in 0..n{
                b.charge(n as u64+1,0)?;
                let expected=matrix[i].iter().zip(&a).try_fold(offsets[i],|sum,(m,x)|{
                    let value=sum+m*x;if value.is_finite(){Ok(value)}else{Err("E_NUMERIC: coordinate transform overflow")}
                })?;
                let error=(expected-z[i]).abs();
                if !error.is_finite(){return Err("E_NUMERIC: coordinate residual overflow".into());}
                residual=residual.max(error);equal&=error<=tolerance;
            }
            Ok((equal,json!({"kind":"affine-coordinate","dimension":n,"maximumAbsoluteResidual":residual,"absoluteTolerance":tolerance,
                "sourceScope":law["sourceScope"],"targetScope":law["targetScope"]})))
        },
        _=>Err("E_TYPE: unknown preservation correspondence law".into())
    }
}
pub(super) fn compare(source:&Value,target:&Value,correspondence:&Value,b:&mut Budget<'_>)->Result<Value>{
    validate(correspondence,b)?;
    let rows=correspondence["rules"].as_array().unwrap();let paths=rows.iter().map(|r|operative::field(r,"sourcePointer")).collect::<Result<BTreeSet<_>>>()?;
    if !complete(source,"",&paths,b,0)?{return Err("E_EVALUATION: independent correspondence does not account for every actual source field".into());}
    let mut results=Vec::new();let mut equal=true;let mut retained=0u64;
    for row in rows{
        b.branch()?;let a=source.pointer(operative::field(row,"sourcePointer")?).ok_or("E_EVIDENCE: exact correspondence source fragment")?;
        let z=target.pointer(operative::field(row,"targetPointer")?).ok_or("E_EVIDENCE: exact correspondence target fragment")?;
        let bytes=crate::native_program::value_bytes(a,b.limits.memory_bytes,0)?.checked_add(crate::native_program::value_bytes(z,b.limits.memory_bytes,0)?)
            .ok_or("E_LIMIT: correspondence comparison extent")?;
        b.charge(bytes.div_ceil(8)+1,0)?;
        let (matches,measurement)=compare_law(a,z,&row["law"],b)?;equal&=matches;
        let receipt=json!({"sourcePointer":row["sourcePointer"],"targetPointer":row["targetPointer"],
            "sourceDigest":operative::digest("native-preservation-correspondence-value",a)?,
            "targetDigest":operative::digest("native-preservation-correspondence-value",z)?,
            "lawDigest":operative::digest("native-preservation-correspondence-law",&row["law"])?,"measurement":measurement,"equal":matches});
        let extent=crate::native_program::value_bytes(&receipt,b.limits.memory_bytes,0)?;
        retained=retained.checked_add(extent.checked_mul(2).ok_or("E_LIMIT: correspondence receipt")?)
            .filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: complete correspondence receipt")?;
        results.push(receipt);
    }
    Ok(json!({"schema":"asterion.native-preservation-correspondence-result/1","correspondenceDigest":operative::digest("native-preservation-correspondence",correspondence)?,
        "evidence":correspondence["evidence"],"completeSourceCoverage":true,"comparisons":results,"equal":equal,"independentlyAccepted":false}))
}

#[cfg(test)]
mod future_fixtures{
    use super::*;
    #[test]fn coordinate_and_keyed_correspondences_preserve_all_source_fields(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits::default(),&cancel);
        let source=json!({"point":[1.0,2.0,3.0],"material":"silver","rows":[{"id":"a","value":2},{"id":"b","value":3}]});
        let target=json!({"coordinates":[-20.0,10.0,30.0],"surface":"argent","features":[{"id":"b","value":3},{"id":"a","value":2}]});
        let mut policy=json!({"schema":"asterion.native-preservation-correspondence/1","evidence":["ab".repeat(32)],"rules":[
            {"sourcePointer":"/point","targetPointer":"/coordinates","law":{"kind":"affine-coordinate","matrix":[[0,-10,0],[10,0,0],[0,0,10]],"offset":[0,0,0],"absoluteTolerance":0,
                "sourceScope":{"semanticAnchor":"point","unit":"m","frame":"source"},"targetScope":{"semanticAnchor":"point","unit":"dm","frame":"target"}}},
            {"sourcePointer":"/material","targetPointer":"/surface","law":{"kind":"semantic-symbol","source":"silver","target":"argent"}},
            {"sourcePointer":"/rows","targetPointer":"/features","law":{"kind":"keyed-rows","identityPointer":"/id"}}]});
        assert_eq!(compare(&source,&target,&policy,&mut b).unwrap()["equal"],true);
        policy["rules"].as_array_mut().unwrap().remove(1);
        assert!(compare(&source,&target,&policy,&mut b).is_err());
    }
    #[test]fn large_disjoint_roster_not_a_fixed_4096_rule_ceiling(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(Limits{work:100_000_000,..Default::default()},&cancel);
        let mut p=json!({"schema":"asterion.native-preservation-correspondence/1","evidence":["ab".repeat(32)],
            "rules":(0..5000).map(|i|json!({"sourcePointer":format!("/arm{i}"),"targetPointer":format!("/part{i}"),"law":{"kind":"exact"}})).collect::<Vec<_>>()});
        assert!(validate(&p,&mut b).is_ok());
        p["rules"].as_array_mut().unwrap().push(json!({"sourcePointer":"/arm10/child","targetPointer":"/other","law":{"kind":"exact"}}));
        assert!(validate(&p,&mut b).is_err());
    }

}
