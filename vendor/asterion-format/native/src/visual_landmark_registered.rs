//! Recurring geometry-assisted local correspondence. Distinctive anchors
//! register a real original region before ambiguous repeated patch motifs
//! (e.g. similar eye/hair details) are matched. Geometry may only disambiguate
//! actual descriptor-compatible visible points; it never invents them.
use super::{Point,Pair,parse,held,root,root_from_chart,basis,diff,left,reciprocal,fit,register,rigid_bound};
use crate::{operative::Budget,Result};
use serde_json::{json,Value};
use std::collections::BTreeSet;

const SCHEMA:&str="asterion.character-registered-local-atlas/1";
const ANGULAR_SCHEMA:&str="asterion.character-registered-angular-atlas/1";
pub(super) fn angular_seeds(matrix:&[Vec<Option<u32>>],cols:usize)->Vec<Pair>{
    fn nearest(values:impl Iterator<Item=Option<u32>>)->Option<usize>{
        let(mut best,mut runner,mut id)=(65,65,0);
        for(i,value)in values.enumerate(){let Some(d)=value else{continue;};
            if d<best{runner=best;best=d;id=i;}else if d<runner{runner=d;}}
        (best<=10&&best+6<=runner&&best*4<=runner*3).then_some(id)
    }
    let reverse=(0..cols).map(|j|nearest(matrix.iter().map(|row|row[j]))).collect::<Vec<_>>();
    matrix.iter().enumerate().filter_map(|(i,row)|nearest(row.iter().copied()).filter(|&j|reverse[j]==Some(i)).map(|j|(i,j))).collect()
}
pub(super) fn angular_distances(a:&[Point],z:&[Point])->Vec<Vec<Option<u32>>>{
    a.iter().map(|x|z.iter().map(|y|x.polar.zip(y.polar).and_then(|(u,v)|super::super::polar::distance(u,v))).collect()).collect()
}

pub(super) fn fit_registered(a:&[Point],z:&[Point],members:&[usize],b:&mut Budget<'_>)->Result<Option<Vec<Pair>>>{fit_mode(a,z,members,false,b)}
pub(super) fn fit_mode(a:&[Point],z:&[Point],members:&[usize],angular:bool,b:&mut Budget<'_>)->Result<Option<Vec<Pair>>>{
    if members.len()<5||z.len()<5{return Ok(Some(vec![]));}
    let pairs=(a.len()as u64).saturating_mul(z.len()as u64);
    let workspace=(a.len()as u64).saturating_add(z.len()as u64).saturating_mul(128).saturating_add(1024)
        .saturating_add(if angular{pairs.saturating_mul(16)}else{0});
    if workspace>b.limits.memory_bytes{return Ok(None);}
    let work=pairs.saturating_mul(if angular{448}else{64});
    if work>left(b){return Ok(None);}b.charge(work,0)?;
    let angular_matrix=angular.then(||angular_distances(a,z));
    let seeds=if let Some(matrix)=&angular_matrix{angular_seeds(matrix,z.len())}else{reciprocal(a,z)}.into_iter().filter(|(i,_)|members.binary_search(i).is_ok()).collect::<Vec<_>>();
    if seeds.len()<3{return Ok(Some(vec![]));}
    let cost=256+(a.len()as u64).saturating_mul(z.len()as u64).saturating_mul(192);
    let mut best=Vec::new();let mut tied=false;
    for i in 0..seeds.len()-2{
        b.check()?;
        for j in i+1..seeds.len()-1{for k in j+1..seeds.len(){
            if cost>left(b){return Ok(None);}b.charge(cost,0)?;
            let (p,u)=seeds[i];let(q,v)=seeds[j];let(r,w)=seeds[k];
            let Some(src)=basis(a[p],a[q],a[r])else{continue;};
            let Some(dst)=basis(z[u],z[v],z[w])else{continue;};
            if src.det().is_sign_positive()!=dst.det().is_sign_positive(){continue;}
            let Some(inv)=src.invert()else{continue;};
            let transform=dst.mul(inv);let Some(reverse)=transform.invert()else{continue;};
            if transform.det()<=0.{continue;}
            // Evaluate full reference and full query, including points
            // outside the recurring subset. Those real competing patches
            // can still make an otherwise attractive correspondence ambiguous.
            let mut forward=vec![(0usize,0usize);a.len()];
            let mut backward=vec![(0usize,0usize);z.len()];
            for (s,reference) in a.iter().enumerate(){
                let coordinate=diff(*reference,a[p]);let predicted=transform.apply(coordinate);
                for (h,observed) in z.iter().enumerate(){
                    if !angular_matrix.as_ref().map_or_else(||(reference.bits^observed.bits).count_ones()<=12,
                        |matrix|matrix[s][h].is_some_and(|d|d<=10)){continue;}
                    let target=diff(*observed,z[u]);
                    let residual=[predicted[0]-target[0],predicted[1]-target[1]];
                    let original=reverse.apply(target);
                    let back=[original[0]-coordinate[0],original[1]-coordinate[1]];
                    if transform.residual(residual)>9.||reverse.residual(back)>9.{continue;}
                    forward[s].0+=1;forward[s].1=h;
                    backward[h].0+=1;backward[h].1=s;
                }
            }
            let matches=members.iter().copied().filter_map(|s|{
                let(n,h)=forward[s];
                (n==1&&backward[h]==(1,s)).then_some((s,h))
            }).collect::<Vec<_>>();
            // Anchors must remain independently descriptor-separated and
            // geometrically corroborated. At least two extra local details
            // must be recovered under this very same orientation-preserving
            // registration; a fitted triangle alone is not evidence.
            if ![(p,u),(q,v),(r,w)].iter().all(|point|matches.contains(point)){continue;}
            let extra=matches.iter().filter(|point|!seeds.contains(point)).count();
            if matches.len()<5||extra<2{continue;}
            if matches.len()>best.len(){best=matches;tied=false;}
            else if matches.len()==best.len()&&matches!=best{tied=true;}
        }}
    }
    Ok(Some(if tied{vec![]}else{best}))
}
fn members(chart:&Value,count:usize)->Result<Vec<usize>>{
    let rows=chart["members"].as_array().ok_or("E_EVIDENCE: exact registered local members")?;
    let result=rows.iter().map(|v|v.as_u64().filter(|n|*n<count as u64).map(|n|n as usize)
        .ok_or("E_SCOPE: registered member in original coordinate chart")).collect::<std::result::Result<Vec<_>,_>>()?;
    if result.len()<5||result.windows(2).any(|p|p[0]>=p[1]){return Err("E_INTEGRITY: exact recurring registered member roster".into());}
    Ok(result)
}
fn baseline(a:&[Point],z:&[Point],b:&mut Budget<'_>)->Result<Option<usize>>{
    let Some(affine)=fit(a,z,b)?else{return Ok(None);};
    if rigid_bound(a.len(),z.len())>left(b){return Ok(None);}
    let rigid=register(a,z,b)?.len();
    Ok(Some(affine.len().max(rigid)))
}
pub(super) fn learn(rows:&[Value],distinct:&[usize],b:&mut Budget<'_>)->Result<Option<Value>>{learn_mode(rows,distinct,false,b)}
pub(super) fn learn_angular(rows:&[Value],distinct:&[usize],b:&mut Budget<'_>)->Result<Option<Value>>{learn_mode(rows,distinct,true,b)}
fn learn_mode(rows:&[Value],distinct:&[usize],angular:bool,b:&mut Budget<'_>)->Result<Option<Value>>{
    let mut points=vec![Vec::<Point>::new();rows.len()];let mut train=Vec::new();let mut check=Vec::new();let mut study=BTreeSet::new();
    let mut memory=rows.len()as u64*256;
    for &i in distinct{
        let row=rows.get(i).ok_or("E_SCOPE: registered local original")?;let source=root(row)?;
        if !study.insert(source.to_owned()){return Err("E_CONFLICT: repeated registered local original".into());}
        points[i]=parse(row)?;memory=memory.saturating_add(points[i].len()as u64*96+128);
        if memory>b.limits.memory_bytes/4{return Ok(None);}
        if points[i].len()<5||angular&&points[i].iter().filter(|p|p.polar.is_some()).count()<5{continue;}
        if held(source){check.push(i)}else{train.push(i)}
    }
    if train.len()<3||check.is_empty(){return Ok(None);}
    train.sort_by_key(|&i|root(&rows[i]).unwrap_or(""));check.sort_by_key(|&i|root(&rows[i]).unwrap_or(""));
    let mut charts=Vec::new();let mut covered=BTreeSet::new();
    for &i in &train{
        if covered.contains(root(&rows[i])?){continue;}
        let all=(0..points[i].len()).collect::<Vec<_>>();
        let mut counts=vec![0usize;all.len()];let mut supporters=Vec::new();
        for &j in &train{
            if i==j{continue;}
            let Some(registered)=fit_mode(&points[i],&points[j],&all,angular,b)?else{return Ok(None);};
            if registered.len()<5{continue;}
            supporters.push(root(&rows[j])?);
            for (index,_) in registered{counts[index]+=1;}
        }
        let stable=counts.iter().enumerate().filter(|(_,count)|**count>=2).map(|(i,_)|i).collect::<Vec<_>>();
        if stable.len()<5||supporters.len()<2{continue;}
        let chart=json!({"reference":root(&rows[i])?,"width":rows[i]["width"],"height":rows[i]["height"],
            "landmarks":rows[i]["landmarks"],"members":stable,"supportingViews":supporters});
        let Ok(bytes)=crate::native_program::value_bytes(&chart,b.limits.memory_bytes.saturating_sub(memory),0)else{return Ok(None);};
        memory=memory.saturating_add(bytes+128);
        covered.insert(root(&rows[i])?.to_owned());
        for source in supporters{covered.insert(source.to_owned());}
        charts.push(chart);
    }
    if charts.is_empty(){return Ok(None);}
    let mut gains=0usize;let mut measured=Vec::new();
    for &i in &check{
        let mut old=0;let mut new=0;
        for chart in &charts{
            let a=parse(chart)?;let stable=members(chart,a.len())?;
            let Some(existing)=baseline(&a,&points[i],b)?else{return Ok(None);};old=old.max(existing);
            if angular{
                let Some(fixed)=fit_registered(&a,&points[i],&stable,b)?else{return Ok(None);};old=old.max(fixed.len());
                let Some(polar)=super::polar_atlas::fit_polar(&a,&points[i],b)?else{return Ok(None);};old=old.max(polar.len());
            }
            let Some(actual)=fit_mode(&a,&points[i],&stable,angular,b)?else{return Ok(None);};new=new.max(actual.len());
        }
        if old>=4&&new<old{return Ok(None);}
        if old<4&&new>=5{gains+=1;}
        measured.push(json!({"source":root(&rows[i])?,"reciprocalBaseline":old,"registeredLocal":new}));
    }
    if gains==0{return Ok(None);}
    Ok(Some(json!({"schema":if angular{ANGULAR_SCHEMA}else{SCHEMA},"charts":charts,"assessment":{"sourceDisjoint":true,
        "state":if angular{"held-out-registered-angular-coverage-gain"}else{"held-out-registered-local-coverage-gain"},"studySources":study,"fitOriginals":train.len(),
        "heldOutOriginals":check.len(),"newlySupportedOriginals":gains,"heldOut":measured,
        "regressedOriginals":0,"identityClaim":false,"independentNegativeIdentityEvidence":false}})))
}
pub(super) fn compare(atlas:&Value,query:&Value,b:&mut Budget<'_>)->Result<Value>{
    let assessment=&atlas["assessment"];
    let angular=atlas["schema"]==ANGULAR_SCHEMA;
    let schema=if angular{ANGULAR_SCHEMA}else{SCHEMA};
    let state=if angular{"held-out-registered-angular-coverage-gain"}else{"held-out-registered-local-coverage-gain"};
    if atlas["schema"]!=schema||assessment["state"]!=state||
        assessment["sourceDisjoint"]!=true||assessment["identityClaim"]!=false||
        assessment["regressedOriginals"]!=0||assessment["newlySupportedOriginals"].as_u64().is_none_or(|n|n==0){
        return Err("E_EVIDENCE: actual independently assessed registered local atlas".into());
    }
    let unavailable=|state:&str|json!({"schema":schema,"state":state,"aligned":[],"identityClaim":false,"independentNegativeIdentityEvidence":false});
    let source=root(query)?;let study=assessment["studySources"].as_array().ok_or("E_EVIDENCE: registered local study sources")?;
    if study.iter().any(|v|v==source){return Ok(unavailable("reused-Character-source"));}
    let query_points=parse(query)?;let charts=atlas["charts"].as_array().ok_or("E_EVIDENCE: actual registered local charts")?;
    let mut selected=Value::Null;let mut matched=Vec::<Value>::new();let mut anchors=0;let mut observed=BTreeSet::new();
    for chart in charts{
        let origin=root_from_chart(chart)?;
        if held(origin)||!study.contains(&json!(origin))||!observed.insert(origin){return Err("E_INTEGRITY: registered fit original roster".into());}
        let mut supporters=BTreeSet::new();
        for row in chart["supportingViews"].as_array().ok_or("E_EVIDENCE: registered original support")?{
            let s=row.as_str().ok_or("E_EVIDENCE: exact original digest")?;let _:crate::neutral::Digest=s.parse()?;
            if s==origin||held(s)||!study.contains(row)||!supporters.insert(s){return Err("E_INTEGRITY: registered independent fit support".into());}
        }
        if supporters.len()<2{return Err("E_EVIDENCE: recurring registered view needs independent support".into());}
        let a=parse(chart)?;let stable=members(chart,a.len())?;
        let Some(pairs)=fit_mode(&a,&query_points,&stable,angular,b)?else{return Ok(unavailable("resource-pending"));};
        if pairs.len()>matched.len(){
            let cost=(a.len()as u64).saturating_mul(query_points.len()as u64).saturating_mul(if angular{448}else{64});
            if cost>left(b){return Ok(unavailable("resource-pending"));}b.charge(cost,0)?;
            let seeds=if angular{angular_seeds(&angular_distances(&a,&query_points),query_points.len())}else{reciprocal(&a,&query_points)};
            anchors=pairs.iter().filter(|p|seeds.contains(p)).count();
            matched=pairs.iter().map(|&(i,j)|json!({"reference":[a[i].x,a[i].y],"observed":[query_points[j].x,query_points[j].y],
                "differentBits":(a[i].bits^query_points[j].bits).count_ones(),"angularDistance":if angular{a[i].polar.zip(query_points[j].polar).and_then(|(u,v)|super::super::polar::distance(u,v))}else{None},"registeredDisambiguation":!seeds.contains(&(i,j))})).collect();
            if !angular{for row in &mut matched{row.as_object_mut().unwrap().remove("angularDistance");}}
            selected=json!(origin);
        }
    }
    if matched.len()<5{return Ok(unavailable("no-positive-geometric-witness"));}
    Ok(json!({"schema":schema,"state":"positive-geometric-witness","reference":selected,"aligned":matched,
        "independentAnchorMatches":anchors,"registeredAdditionalMatches":matched.len()-anchors,
        "identityClaim":false,"independentNegativeIdentityEvidence":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn view(source:char,mode:u8)->Value{
        let descriptors=[0xaaaaaaaaaaaaaaaau64,0xcccccccccccccccc,0xf0f0f0f0f0f0f0f0,
            0x3333333333333333,0x3333333333333333,0x3333333333333333];
        let positions=[[20,20],[100,20],[20,100],[80,80],[55,45],[100,65]];
        let mut landmarks=positions.iter().zip(descriptors).enumerate().map(|(i,(p,descriptor))|{
            let [x,y]=p.map(|v|v as f64);
            let (u,v)=match mode{
                1|4=>(1.4*x+0.5*y+12.,0.2*x+0.8*y+25.),
                2=>(250.-x,y+20.),
                3 if i>=3=>(x+110.,y+90.),
                _=>(x,y),
            };
            json!([u.round()as u64,v.round()as u64,format!("{descriptor:016x}"),1.])
        }).collect::<Vec<_>>();
        if mode==4{
            for i in 3..6{let mut repeated=landmarks[i].clone();repeated[0]=json!(repeated[0].as_u64().unwrap()+1);landmarks.push(repeated);}
        }
        json!({"sha256":source.to_string().repeat(64),"width":400,"height":400,"landmarks":landmarks})
    }
    fn angular_view(source:char,altered:bool,adverse:bool)->Value{
        let positions=[[20,20],[100,20],[20,100],[80,80],[55,45],[100,65]];
        let descriptors=[0xaaaaaaaaaaaaaaaau64,0xcccccccccccccccc,0xf0f0f0f0f0f0f0f0,
            0x3333333333333333,0x3333333333333333,0x3333333333333333];
        let mut points=Vec::new();
        for (index,(&[x,y],&fixed)) in positions.iter().zip(&descriptors).enumerate(){
            let seed=index.min(3) as u32+1;
            let sample=|x:isize,y:isize|{
                let mut n=(x+4)as u32*0x45d9+(y+4)as u32*0x119d+seed.wrapping_mul(0x9e3779b9);
                n^=n>>16;n=n.wrapping_mul(0x7feb352d);n^=n>>15;n=n.wrapping_mul(0x846ca68b);n^=n>>16;
                f64::from(n%253)/253.
            };
            let signature=super::super::super::polar::signature(|x,y|if altered{1.-sample(-y,x)}else{sample(x,y)}).unwrap().value();
            let (u,v)=if altered{(200-y,x+20)}else{(x,y)};
            let (u,v)=if adverse&&index>=3{(u+110,v+90)}else{(u,v)};
            let bits=if altered{!fixed}else{fixed};
            points.push(json!([u,v,format!("{bits:016x}"),1.,signature]));
        }
        json!({"sha256":source.to_string().repeat(64),"width":400,"height":400,"landmarks":points})
    }
    #[test]fn registered_angular_recovers_repeated_motifs_under_changed_polarity_and_orientation(){
        let c=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:100_000_000,memory_bytes:16<<20,..Default::default()},&c);
        let rows=vec![angular_view('1',false,false),angular_view('2',false,false),angular_view('3',false,false),angular_view('4',true,false)];
        let model=super::super::super::recurring(&rows,&[0,1,2,3],&mut b).unwrap();
        let atlas=&model["registeredAngularAtlas"];
        assert_eq!(atlas["assessment"]["newlySupportedOriginals"],1,"{model}");
        let result=super::super::super::registered_angular_evidence(&model,&angular_view('5',true,false),&mut b).unwrap().unwrap();
        assert_eq!(result["state"],"positive-geometric-witness","{result}");
        assert_eq!(result["independentAnchorMatches"],3);
        assert_eq!(result["registeredAdditionalMatches"],3);
        assert_eq!(result["identityClaim"],false);
        assert_ne!(compare(atlas,&angular_view('6',true,true),&mut b).unwrap()["state"],"positive-geometric-witness");
        assert_eq!(compare(atlas,&rows[3],&mut b).unwrap()["state"],"reused-Character-source");
    }
    #[test]fn recurring_distinctive_anchors_register_repeated_local_reference_motifs(){
        let c=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:20_000_000,memory_bytes:16<<20,..Default::default()},&c);
        let rows=vec![view('1',0),view('2',0),view('3',0),view('4',1)];
        let model=super::super::super::recurring(&rows,&[0,1,2,3],&mut b).unwrap();
        assert_eq!(model["registeredAtlas"]["assessment"]["newlySupportedOriginals"],1);
        assert!(model["registeredAtlas"]["charts"].as_array().unwrap().iter().all(|chart|chart["reference"]!="4".repeat(64)));
        let query=super::super::super::correspondence(&model,&view('5',1),&mut b).unwrap();
        let actual=&query["registeredLocalEvidence"];
        assert_eq!(actual["state"],"positive-geometric-witness");
        assert_eq!(actual["independentAnchorMatches"],3);
        assert_eq!(actual["registeredAdditionalMatches"],3);
        assert_eq!(actual["identityClaim"],false);
        for mode in [2,3,4]{
            let result=super::super::super::registered_evidence(&model,&view('6',mode),&mut b).unwrap().unwrap();
            assert_ne!(result["state"],"positive-geometric-witness");
        }
        let reused=super::super::super::registered_evidence(&model,&rows[0],&mut b).unwrap().unwrap();
        assert_eq!(reused["state"],"reused-Character-source");
    }
}
