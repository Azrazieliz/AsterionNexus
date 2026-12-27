//! Curved angular motif registration of actual independently observed
//! Character region landmarks. A single affine image chart cannot follow
//! curved pose changes. Reciprocal angular anchors constrain local
//! nonfolding curvature; repeated motifs still need actual unique, forward
//! AND backward registered descriptor matches.
use super::{Point,Pair,parse,held,root,root_from_chart,fit,register,rigid_bound,left};
use super::registered::{angular_distances,angular_seeds,fit_registered,fit_mode as affine_registered};
use crate::{operative::Budget,Result};
use serde_json::{json,Value};
use std::collections::{BTreeSet};
#[path="observed_curved_chart.rs"]mod chart;
const SCHEMA:&str="asterion.character-curved-angular-atlas/1";
fn coord(p:Point)->[f64;2]{[p.x,p.y]}
fn sector(target:Point,p:Point)->usize{
    let dx=p.x-target.x;let dy=p.y-target.y;
    if dx==0.&&dy==0.{return 8}
    // Original sparse landmarks are not constrained to axis-aligned grid
    // neighbors. Nearest angular octants retain actual directional support.
    (libm::round(libm::atan2(dy,dx)*4./std::f64::consts::PI)as i32).rem_euclid(8)as usize
}
#[derive(Clone)]
struct Prediction{anchors:Vec<Pair>,forecast:chart::Forecasts}
fn forecast(target:Point,a:&[Point],z:&[Point],seeds:&[Pair],reverse:bool,b:&mut Budget<'_>)->Result<Option<Prediction>>{
    let mut directions:[Option<(f64,Pair)>;8]=[None;8];
    for &(i,j)in seeds{
        let p=if reverse{z[j]}else{a[i]};let d=(target.x-p.x).powi(2)+(target.y-p.y).powi(2);let k=sector(target,p);
        if k==8{continue}
        if directions[k].is_none_or(|v|d<v.0){directions[k]=Some((d,(i,j)));}
    }
    b.charge(seeds.len()as u64*32,0)?;
    let anchors=directions.into_iter().flatten().map(|(_,p)|p).collect::<Vec<_>>();
    if anchors.len()<7{return Ok(None)}
    b.charge(30_000,0)?;
    let points=anchors.iter().map(|&(i,j)|if reverse{(coord(z[j]),coord(a[i]))}else{(coord(a[i]),coord(z[j]))}).collect::<Vec<_>>();
    let Some(forecast)=chart::forecasts(coord(target),&points)else{return Ok(None)};
    // Direct angular class keeps its original orientation authority.
    // Mirroring is a separately observed descriptor hypothesis, not
    // smuggled into a new registration based on positive geometry alone.
    if forecast.orientation<=0.{return Ok(None)}
    let lo=std::array::from_fn::<_,2,_>(|k|forecast.points.iter().map(|v|v[k]).fold(f64::INFINITY,f64::min));
    let hi=std::array::from_fn::<_,2,_>(|k|forecast.points.iter().map(|v|v[k]).fold(f64::NEG_INFINITY,f64::max));
    if (0..2).any(|k|hi[k]-lo[k]>1.+1e-12){return Ok(None)}
    Ok(Some(Prediction{anchors,forecast}))
}
fn supports(pred:&Prediction,point:Point)->bool{
    // Actual landmark positions have one-pixel quantization; every
    // independently fitted location must support this observed point.
    let tolerance=1.+pred.forecast.held_residual;
    pred.forecast.points.iter().all(|p|(point.x-p[0]).abs()<=tolerance&&(point.y-p[1]).abs()<=tolerance)
}
#[derive(Clone)]
struct Match{pair:Pair,anchors:BTreeSet<Pair>}
struct MatchSet{pairs:Vec<Pair>,recovered:Vec<Match>}
fn empty()->MatchSet{MatchSet{pairs:Vec::new(),recovered:Vec::new()}}
fn det(a:Point,z:Point,q:Point)->f64{(z.x-a.x)*(q.y-a.y)-(z.y-a.y)*(q.x-a.x)}
fn connected(a:&Match,z:&Match,reference:&[Point],query:&[Point])->bool{
    let shared=a.anchors.intersection(&z.anchors).copied().collect::<Vec<_>>();
    // Recovered motifs may only form one coherent observed neighborhood
    // if at least three non-collinear independent anchors are shared.
    for i in 0..shared.len(){for j in i+1..shared.len(){for k in j+1..shared.len(){
        let [p,q,r]=[shared[i],shared[j],shared[k]];
        if det(reference[p.0],reference[q.0],reference[r.0]).abs()>1e-12&&
            det(query[p.1],query[q.1],query[r.1]).abs()>1e-12{return true}
    }}}
    false
}
fn align(a:&[Point],z:&[Point],members:&[usize],b:&mut Budget<'_>)->Result<Option<MatchSet>>{
    if members.len()<9||z.len()<9{return Ok(Some(empty()))}
    let pairs=(a.len()as u64).saturating_mul(z.len()as u64);
    let space=pairs.saturating_mul(16).saturating_add((a.len()+z.len())as u64*768+1024);
    let work=pairs.saturating_mul(448);
    if space>b.limits.memory_bytes||work>left(b){return Ok(None)}
    b.charge(work,0)?;
    let matrix=angular_distances(a,z);
    let seeds=angular_seeds(&matrix,z.len()).into_iter().filter(|(i,_)|members.binary_search(i).is_ok()).collect::<Vec<_>>();
    if seeds.len()<7{return Ok(Some(empty()))}
    let source_anchors=seeds.iter().map(|p|p.0).collect::<BTreeSet<_>>();
    let query_anchors=seeds.iter().map(|p|p.1).collect::<BTreeSet<_>>();
    // Complete forward/backward competitor rosters, including landmarks
    // not retained in the recurring atlas. An attractive nearby motif may
    // not outrank an equally supported other actual visible motif.
    let targets=a.len().saturating_sub(source_anchors.len()).saturating_add(z.len().saturating_sub(query_anchors.len()))as u64;
    let needed=targets.saturating_mul(30_000+seeds.len()as u64*32).saturating_add(pairs.saturating_mul(128));
    if needed>left(b){return Ok(None)}
    let mut forward=Vec::with_capacity(a.len());let mut reverse=Vec::with_capacity(z.len());
    for(i,&p)in a.iter().enumerate(){b.check()?;forward.push(if source_anchors.contains(&i){None}else{forecast(p,a,z,&seeds,false,b)?});}
    for(j,&p)in z.iter().enumerate(){b.check()?;reverse.push(if query_anchors.contains(&j){None}else{forecast(p,a,z,&seeds,true,b)?});}
    let mut ap=vec![Vec::new();a.len()];let mut zp=vec![Vec::new();z.len()];
    b.charge(pairs.saturating_mul(128),0)?;
    for(i,f)in forward.iter().enumerate(){let Some(f)=f else{continue};
        for(j,r)in reverse.iter().enumerate(){let Some(r)=r else{continue};
            if matrix[i][j].is_some_and(|d|d<=10)&&supports(f,z[j])&&supports(r,a[i]){
                ap[i].push(j);zp[j].push(i);
            }
        }
    }
    let mut recovered=Vec::new();
    for &i in members{
        if ap[i].len()!=1{continue}let j=ap[i][0];if zp[j].as_slice()!=[i]{continue}
        let f=forward[i].as_ref().unwrap();let r=reverse[j].as_ref().unwrap();
        let anchors=f.anchors.iter().chain(&r.anchors).copied().collect::<BTreeSet<_>>();
        recovered.push(Match{pair:(i,j),anchors});
    }
    if recovered.len()<2{return Ok(Some(empty()))}
    // Keep the uniquely largest connected shared-anchor neighborhood.
    // No disjoint collections of individually plausible points are merged.
    let mut seen=BTreeSet::new();let mut best=Vec::new();let mut tied=false;
    for i in 0..recovered.len(){
        if !seen.insert(i){continue}
        let mut component=vec![i];let mut cursor=0;
        while cursor<component.len(){let k=component[cursor];cursor+=1;
            for j in 0..recovered.len(){
                if seen.contains(&j){continue}
                let cost=(seeds.len()as u64).saturating_pow(3).saturating_mul(16)+64;
                if cost>left(b){return Ok(None)}b.charge(cost,0)?;
                if connected(&recovered[k],&recovered[j],a,z){seen.insert(j);component.push(j);}
            }
        }
        if component.len()>best.len(){best=component;tied=false;}else if component.len()==best.len(){tied=true;}
    }
    if best.len()<2||tied{return Ok(Some(empty()))}
    let recovered=best.into_iter().map(|i|recovered[i].clone()).collect::<Vec<_>>();
    let pairs=recovered.iter().flat_map(|r|r.anchors.iter().copied().chain(std::iter::once(r.pair))).collect::<BTreeSet<_>>().into_iter().collect();
    Ok(Some(MatchSet{pairs,recovered}))
}
fn members(chart:&Value,n:usize)->Result<Vec<usize>>{
    let list=chart["members"].as_array().ok_or("E_EVIDENCE: curved recurring landmark roster")?;
    let v=list.iter().map(|x|x.as_u64().filter(|i|*i<n as u64).map(|i|i as usize).ok_or("E_SCOPE: curved referenced landmark")).collect::<std::result::Result<Vec<_>,_>>()?;
    if v.len()<9||v.windows(2).any(|p|p[0]>=p[1]){return Err("E_INTEGRITY: exact curved member ordering".into())}
    Ok(v)
}
fn baseline(a:&[Point],z:&[Point],members:&[usize],b:&mut Budget<'_>)->Result<Option<usize>>{
    let Some(affine)=fit(a,z,b)?else{return Ok(None)};
    if rigid_bound(a.len(),z.len())>left(b){return Ok(None)}let rigid=register(a,z,b)?.len();
    let Some(polar)=super::polar_atlas::fit_polar(a,z,b)?else{return Ok(None)};
    let Some(registered)=fit_registered(a,z,members,b)?else{return Ok(None)};
    let Some(angular)=affine_registered(a,z,members,true,b)?else{return Ok(None)};
    Ok(Some(affine.len().max(rigid).max(polar.len()).max(registered.len()).max(angular.len())))
}
pub(super) fn learn(rows:&[Value],distinct:&[usize],b:&mut Budget<'_>)->Result<Option<Value>>{
    let mut points=vec![Vec::<Point>::new();rows.len()];let mut train=Vec::new();let mut test=Vec::new();let mut study=BTreeSet::new();
    let mut memory=rows.len()as u64*256;
    for &i in distinct{
        let row=rows.get(i).ok_or("E_SCOPE: curved original index")?;let source=root(row)?;
        if !study.insert(source.to_owned()){return Err("E_CONFLICT: repeated curved source".into())}
        points[i]=parse(row)?;memory=memory.saturating_add(points[i].len()as u64*96+128);
        if memory>b.limits.memory_bytes/4{return Ok(None)}
        if points[i].iter().filter(|p|p.polar.is_some()).count()<9{continue}
        if held(source){test.push(i)}else{train.push(i)}
    }
    if train.len()<3||test.is_empty(){return Ok(None)}
    train.sort_by_key(|&i|root(&rows[i]).unwrap_or(""));test.sort_by_key(|&i|root(&rows[i]).unwrap_or(""));
    let mut charts=Vec::new();let mut covered=BTreeSet::new();
    for &i in &train{
        if covered.contains(root(&rows[i])?){continue}
        let all=(0..points[i].len()).collect::<Vec<_>>();let mut counts=vec![0usize;all.len()];let mut supporters=Vec::new();
        for &j in &train{
            if i==j{continue}
            let Some(actual)=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(memory),|b|align(&points[i],&points[j],&all,b))?else{return Ok(None)};
            if actual.recovered.len()<2{continue}
            supporters.push(root(&rows[j])?);for (k,_) in actual.pairs{counts[k]+=1;}
        }
        let stable=counts.iter().enumerate().filter(|(_,n)|**n>=2).map(|(i,_)|i).collect::<Vec<_>>();
        if stable.len()<9||supporters.len()<2{continue}
        let chart=json!({"reference":root(&rows[i])?,"width":rows[i]["width"],"height":rows[i]["height"],
            "landmarks":rows[i]["landmarks"],"members":stable,"supportingViews":supporters});
        let Ok(bytes)=crate::native_program::value_bytes(&chart,b.limits.memory_bytes.saturating_sub(memory),0)else{return Ok(None)};
        memory=memory.saturating_add(bytes+128);covered.insert(root(&rows[i])?.to_owned());
        for source in supporters{covered.insert(source.to_owned());}charts.push(chart);
    }
    if charts.is_empty(){return Ok(None)}
    let mut gains=0u64;let mut assessed=Vec::new();
    for &i in &test{
        let mut old=0;let mut new=0;
        for chart in &charts{
            let a=parse(chart)?;let stable=members(chart,a.len())?;
            let Some(prior)=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(memory),|b|baseline(&a,&points[i],&stable,b))?else{return Ok(None)};
            let Some(candidate)=b.with_memory_cap(b.limits.memory_bytes.saturating_sub(memory),|b|align(&a,&points[i],&stable,b))?else{return Ok(None)};
            old=old.max(prior);new=new.max(candidate.pairs.len());
        }
        if old>=4&&new<old{return Ok(None)}
        if old<4&&new>=9{gains+=1;}
        assessed.push(json!({"source":root(&rows[i])?,"rigidAffineAndAngularBaseline":old,"curvedRegistered":new}));
    }
    if gains==0{return Ok(None)}
    Ok(Some(json!({"schema":SCHEMA,"charts":charts,"assessment":{"sourceDisjoint":true,"state":"held-out-curved-angular-coverage-gain",
        "studySources":study,"fitOriginals":train.len(),"heldOutOriginals":test.len(),"newlySupportedOriginals":gains,
        "heldOut":assessed,"regressedOriginals":0,"identityClaim":false,"independentNegativeIdentityEvidence":false}})))
}
pub(super) fn compare(atlas:&Value,query:&Value,b:&mut Budget<'_>)->Result<Value>{
    let assessment=&atlas["assessment"];
    if atlas["schema"]!=SCHEMA||assessment["state"]!="held-out-curved-angular-coverage-gain"||
        assessment["sourceDisjoint"]!=true||assessment["identityClaim"]!=false||assessment["regressedOriginals"]!=0||
        assessment["newlySupportedOriginals"].as_u64().unwrap_or(0)==0{return Err("E_EVIDENCE: independently assessed curved source atlas".into())}
    let unavailable=|state:&str|json!({"schema":SCHEMA,"state":state,"aligned":[],"identityClaim":false,"independentNegativeIdentityEvidence":false});
    let source=root(query)?;let study=assessment["studySources"].as_array().ok_or("E_EVIDENCE: curved source roster")?;
    if study.iter().any(|v|v==source){return Ok(unavailable("reused-Character-source"))}
    let z=parse(query)?;let charts=atlas["charts"].as_array().ok_or("E_EVIDENCE: actual curved source charts")?;
    let mut roster=BTreeSet::new();let mut chosen=Value::Null;let mut best=0;let mut best_queries=BTreeSet::new();let mut tied=false;
    for chart in charts{
        let origin=root_from_chart(chart)?;
        if held(origin)||!study.contains(&json!(origin))||!roster.insert(origin){return Err("E_INTEGRITY: curved fit source roster".into())}
        let mut supporters=BTreeSet::new();
        for row in chart["supportingViews"].as_array().ok_or("E_EVIDENCE: curved fit supporters")?{
            let s=row.as_str().ok_or("E_TYPE: curved original digest")?;let _:crate::neutral::Digest=s.parse()?;
            if s==origin||held(s)||!study.contains(row)||!supporters.insert(s){return Err("E_INTEGRITY: repeated curved fit source".into())}
        }
        if supporters.len()<2{return Err("E_EVIDENCE: independent recurring curved support".into())}
        let a=parse(chart)?;let stable=members(chart,a.len())?;
        let Some(actual)=align(&a,&z,&stable,b)?else{return Ok(unavailable("resource-pending"))};
        let queries=actual.pairs.iter().map(|p|p.1).collect::<BTreeSet<_>>();
        if actual.pairs.len()==best&&best>0&&queries!=best_queries{tied=true;}
        if actual.pairs.len()>best{
            best=actual.pairs.len();best_queries=queries;tied=false;
            let recovered=actual.recovered.iter().map(|m|m.pair).collect::<BTreeSet<_>>();
            chosen=json!({"schema":SCHEMA,"state":"positive-geometric-witness","reference":origin,
                "aligned":actual.pairs.iter().map(|&(i,j)|json!({"reference":[a[i].x,a[i].y],"observed":[z[j].x,z[j].y],
                    "angularDistance":a[i].polar.zip(z[j].polar).and_then(|(a,z)|super::super::polar::distance(a,z)),
                    "curvedDisambiguation":recovered.contains(&(i,j))})).collect::<Vec<_>>(),
                "registeredAdditionalMatches":recovered.len(),"independentAnchorMatches":best-recovered.len(),
                "identityClaim":false,"independentNegativeIdentityEvidence":false});
        }
    }
    if best<9||tied{return Ok(unavailable("no-positive-geometric-witness"))}
    Ok(chosen)
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn view(source:char,kind:u8)->Value{
        let positions=[[-96,-128],[0,-128],[96,-128],[-128,0],[128,0],[-64,128],[32,128],[64,96],[0,-16],[0,16]];
        let mut landmarks=Vec::new();
        for(i,[x,y])in positions.into_iter().enumerate(){
            let seed=i.min(8)as u32+1;
            let sample=|x:isize,y:isize|{
                let mut n=(x+4)as u32*0x45d9+(y+4)as u32*0x119d+seed.wrapping_mul(0x9e3779b9);
                n^=n>>16;n=n.wrapping_mul(0x7feb352d);n^=n>>15;n=n.wrapping_mul(0x846ca68b);n^=n>>16;
                f64::from(n%253)/253.
            };
            let rotated=kind>=3;
            let descriptor=super::super::super::polar::signature(|u,v|if rotated{1.-sample(-v,u)}else{sample(u,v)}).unwrap().value();
            let (u,v)=match kind{
                0=>(x,y),1=>(x+9,y-5),2=>(x*2,y*2),
                3|4|5=>(-y-x*x/512,x),
                _=>(x,y)};
            let (u,v)=if kind==4&&i==8{(u+80,v+80)}else if kind==5&&i>=8{(u+100,v-100)}else{(u,v)};
            let bits=(seed as u64).wrapping_mul(0x51f15e5d713b5c93);
            landmarks.push(json!([500+u,500+v,format!("{:016x}",if rotated{!bits}else{bits}),1.,descriptor]));
        }
        json!({"sha256":source.to_string().repeat(64),"width":1000,"height":1000,"landmarks":landmarks})
    }
    #[test]fn independent_curved_angular_registration_recovers_real_repeated_motifs()->Result<()>{
        let cancel=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:1_000_000_000,memory_bytes:32<<20,..Default::default()},&cancel);
        let rows=vec![view('1',0),view('2',1),view('3',2),view('4',3)];
        let a=parse(&rows[0])?;let z=parse(&rows[3])?;let all=(0..a.len()).collect::<Vec<_>>();
        let direct=baseline(&a,&z,&all,&mut b)?.unwrap();
        let curved=align(&a,&z,&all,&mut b)?.unwrap();
        assert_eq!(curved.recovered.len(),2,"baseline {direct}, pairs {:?}",curved.pairs);
        assert_eq!(direct,0);
        assert_eq!(curved.pairs.len(),10);
        let full=super::super::super::recurring(&rows,&[0,1,2,3],&mut b)?;
        let model=&full["curvedAngularAtlas"];
        assert_eq!(model["assessment"]["newlySupportedOriginals"],1,"{full}");
        assert_eq!(model["assessment"]["heldOut"][0]["rigidAffineAndAngularBaseline"],0);
        assert_eq!(model["assessment"]["heldOut"][0]["curvedRegistered"],10);
        let result=super::super::super::curved_evidence(&full,&view('5',3),&mut b)?.unwrap();
        assert_eq!(result["state"],"positive-geometric-witness");
        assert_eq!(result["registeredAdditionalMatches"],2);
        assert_eq!(result["identityClaim"],false);
        assert_ne!(compare(model,&view('6',4),&mut b)?["state"],"positive-geometric-witness");
        assert_eq!(compare(model,&rows[3],&mut b)?["state"],"reused-Character-source");
        Ok(())
    }
}
