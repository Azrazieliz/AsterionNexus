//! Pairwise appearance learning outside release and acquisition evidence.
//! The feature extractor has no desired direction. The only targets come
//! from actual comparisons in a single role, task and reviewer population.
use super::*;
use sha2::{Sha256,Digest as _};

fn descriptor(raw:&[u8;4096],b:&mut Budget<'_>)->Result<Vec<f64>>{
    b.charge(850_000,0)?;
    let mut features=Vec::with_capacity(400);
    // Premultiply to avoid learning hidden colours of transparent pixels.
    let mut pixels=[[0.;5];1024];
    for (p,s) in pixels.iter_mut().zip(raw.chunks_exact(4)){
        let a=s[3]as f64/255.;
        let [r,g,z]=[s[0],s[1],s[2]].map(|x|a*x as f64/255.);
        *p=[0.2126*r+0.7152*g+0.0722*z,r-g,z-g,a,(r-g).hypot(z-g)];
    }
    let mut edge=[0.;1024];let mut tangent=[[0.;2];1024];
    for y in 1..31{for x in 1..31{
        let i=y*32+x;
        for c in 0..4{
            let dx=pixels[i+1][c]-pixels[i-1][c];
            let dy=pixels[i+32][c]-pixels[i-32][c];
            edge[i]+=dx.hypot(dy);
            tangent[i][0]+=dx*dx-dy*dy;tangent[i][1]+=2.*dx*dy;
        }
    }}
    let mut scales=Vec::new();
    for side in [32usize,16,8]{
        let mut cells=Vec::new();
        for y in (0..32).step_by(side){for x in (0..32).step_by(side){
            let mut stats=[0.;14];
            for v in y..y+side{for u in x..x+side{
                let i=v*32+u;let p=pixels[i];let e=edge[i];
                for c in 0..5{stats[c]+=p[c];}
                stats[5]+=p[0]*p[0];stats[6]+=e;stats[7]+=e*e;
                stats[8]+=tangent[i][0];stats[9]+=tangent[i][1];
                stats[10]+=(p[0]-pixels[v*32+31-u][0]).abs();
                stats[11]+=p[4]*e;stats[12]+=p[0]*e;stats[13]+=p[4]*p[0];
            }}
            for v in &mut stats{*v/=(side*side)as f64;}
            stats[5]=(stats[5]-stats[0].powi(2)).max(0.).sqrt();
            stats[7]=(stats[7]-stats[6].powi(2)).max(0.).sqrt();
            stats[11]-=stats[4]*stats[6];stats[12]-=stats[0]*stats[6];stats[13]-=stats[4]*stats[0];
            cells.push(stats);
        }}
        // Couple local contrast and directional structure to the parent
        // and full-frame context, preserving spatial placement.
        let n=32/side;
        for (i,s) in cells.iter().enumerate(){
            features.extend(s.iter().map(|v|v/n as f64));
            if let Some(parent)=scales.last(){
                let parent:&Vec<[f64;14]> = parent;
                let other=&parent[(i/n/2)*(n/2)+(i%n)/2];
                for c in [5,6,8,9,11,13]{features.push((s[c]-other[c])*other[6]/n as f64);}
            }
        }
        scales.push(cells);
    }
    Ok(features)
}

fn difference(row:&Value,seen:&mut BTreeSet<String>,b:&mut Budget<'_>)->Result<Vec<f64>>{
    let mut read=|field:&str|->Result<Vec<f64>>{
        let sample=&row[field];
        let raw=decode_hex::<4096>(operative::field(sample,"rgba")?)?;
        let source=decode_hex::<32>(operative::field(sample,"sha256")?)?;
        if !seen.insert(format!("source:{source:?}"))||!seen.insert(format!("pixels:{:x}",Sha256::digest(raw))){
            return Err("E_EVIDENCE: repeated comparison original or projection".into())
        }
        descriptor(&raw,b)
    };
    let left=read("left")?;let right=read("right")?;
    Ok(left.iter().zip(right).map(|(x,y)|x-y).collect())
}
fn dot(a:&[f64],z:&[f64])->f64{a.iter().zip(z).map(|(x,y)|x*y).sum()}
fn fit(kernel:&[Vec<f64>],labels:&[f64],skip:Option<usize>,b:&mut Budget<'_>)->Result<Vec<f64>>{
    // Dual coefficients of a ridge-regularized logistic ranker. A trace
    // bound on the Hessian supplies a stable full-batch gradient step.
    let n=labels.len();
    let mut alpha=vec![0.;n];let mut next=alpha.clone();
    let trace=(0..n).filter(|i|Some(*i)!=skip).map(|i|kernel[i][i]).sum::<f64>();
    let rate=1./(1.+trace*0.25);
    for _ in 0..64{
        b.charge((n*n*4+n*96)as u64,0)?;
        for i in 0..n{
            if Some(i)==skip{continue}
            let logit=dot(&kernel[i],&alpha);
            next[i]=(1.-rate)*alpha[i]+rate*(labels[i]-1./(1.+libm::exp(-logit)));
        }
        std::mem::swap(&mut alpha,&mut next);
    }
    Ok(alpha)
}
pub(super) fn compare(session:&NativeSession,q:&Value,b:&mut Budget<'_>)->Result<Value>{
    let role=match session.source.reader.manifest().manifest.profile{
        Some(Profile::Executable(1))=>"E01",Some(Profile::Executable(2))=>"E02",
        _=>return Err("E_TYPE: image producer required".into())
    };
    if !session.compute||session.output_only||session.source.reader.authority()!=AuthorityState::Authorized||
        q["expected"]!=session.source.revision(){return Err("E_PERMISSION: current signed image producer required".into())}
    let extent=crate::native_program::value_bytes(q,b.limits.memory_bytes,0)?;
    if extent.saturating_mul(5).saturating_add(2<<20)>b.limits.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: comparison corpus".into())}
    b.charge(extent*4,0)?;
    let envelope=&q["bank"];let bank=&envelope["body"];
    if bank["schema"]!="asterion.art-comparisons/1"||bank["profile"]!=role||bank["regime"]!="original-creation"||
        bank["criterion"]!=q["criterion"]||!matches!(bank["criterion"].as_str(),Some("composition"|"lighting"|"style-coherence"|"preference")){
        return Err("E_SCOPE: homogeneous original-creation comparison bank required".into())
    }
    let personal=bank["criterion"]=="preference";
    let digest=if personal{
        if envelope.get("issuer").is_some(){return Err("E_SCOPE: private preference cannot carry evaluator authority".into())}
        operative::digest("personal-art-comparisons",bank)?
    }else{
        let issuer=operative::field(envelope,"issuer")?;
        let key=decode_hex::<32>(operative::field(&envelope["proof"],"publicKey")?)?;
        let owner:NamespaceId=session.source.namespace().parse()?;
        if envelope["domain"]!="art-comparisons"||issuer==session.source.namespace()||
            session.trust.keys.get(&owner).is_some_and(|keys|keys.contains(&key))||
            bank["blind"]!=true||bank["purpose"]!="critic-training"||bank["releaseEvidence"]!=false{
            return Err("E_AUTHORITY: independent blind construction comparisons required".into())
        }
        b.charge(6_400_000,0)?;
        let trust=session.competence_authorities.as_deref().ok_or("E_AUTHORITY: no separate reviewer trust")?;
        let verified=verify_statement(trust,issuer,"art-comparisons",bank,&envelope["proof"])?;
        if envelope["digest"]!=verified{return Err("E_INTEGRITY: comparison bank digest".into())}
        verified
    };
    let rows=bank["pairs"].as_array().filter(|v|v.len()<=48).ok_or("E_LIMIT: pairwise judgment window")?;
    let mut ids=BTreeSet::new();let mut groups=BTreeSet::new();
    let mut samples=Vec::new();let mut labels=Vec::new();
    for row in rows{
        let family=decode_hex::<32>(operative::field(row,"family")?)?;
        if !groups.insert(family){return Err("E_EVIDENCE: use one pair per distinct family".into())}
        samples.push(difference(row,&mut ids,b)?);
        labels.push(match row["choice"].as_str(){Some("left")=>1.,Some("right")=>0.,Some("tie")=>0.5,_=>return Err("E_TYPE: comparison judgment".into())});
    }
    let query=&q["pair"];
    if groups.contains(&decode_hex::<32>(operative::field(query,"family")?)?){return Err("E_EVIDENCE: repeated comparison family".into())}
    let candidate=difference(query,&mut ids,b)?;
    let n=samples.len();
    let mut result=json!({"schema":"asterion.art-contrast/1","revision":session.source.revision(),"bankDigest":digest,
        "pairDigest":operative::digest("art-query",query)?,"criterion":bank["criterion"],"personal":personal,"groups":n,
        "choice":"unresolved","independentQualification":false,"calibrated":false,"published":false});
    if n>=4{
        b.charge(((n*n+n)*candidate.len()*4)as u64,0)?;
        let matrix=samples.iter().map(|a|samples.iter().map(|z|dot(a,z)).collect::<Vec<_>>()).collect::<Vec<_>>();
        let query=samples.iter().map(|a|dot(a,&candidate)).collect::<Vec<_>>();
        let mut wins=0usize;let mut losses=0usize;
        let alpha=fit(&matrix,&labels,None,b)?;
        let prediction=dot(&query,&alpha);
        let mut minimum=prediction;let mut maximum=prediction;
        for i in 0..n{
            let fold=fit(&matrix,&labels,Some(i),b)?;
            let held=dot(&matrix[i],&fold)*(labels[i]-0.5);
            if held>0.{wins+=1;}else if labels[i]!=0.5{losses+=1;}
            let probe=dot(&query,&fold);
            minimum=minimum.min(probe);maximum=maximum.max(probe);
        }
        result["familyHoldouts"]=json!({"agree":wins,"missOrAbstain":losses,"ties":n-wins-losses});
        result["margin"]=json!(prediction);
        result["omissionRange"]=json!([minimum,maximum]);
        if wins>losses&&wins>=3{
            result["choice"]=json!(if minimum>0.{"left"}else if maximum<0.{"right"}else{"unresolved"});
        }
    }
    b.output(&result)?;Ok(result)
}
