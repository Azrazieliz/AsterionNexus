//! Recurring contrast and orientation-tolerant native detail charts. The
//! descriptor is a separate observed representation, never an identity
//! probability. Retain it only if unseen actual originals gain complete
//! reciprocal affine support without regressing prior descriptor coverage.
use super::{Point,Pair,parse,held,root,root_from_chart,fit,fit_pairs,left,work_bound};
use super::super::polar;
use crate::{operative::Budget,Result};
use serde_json::{json,Value};
use std::collections::BTreeSet;

const SCHEMA:&str="asterion.character-angular-view-atlas/1";
fn nearest(point:Point,others:&[Point],reflected:bool)->Option<usize>{
    let p=point.polar?;
    let(mut best,mut runner,mut id)=(65,65,0);
    for (i,q) in others.iter().enumerate(){
        let Some(d)=q.polar.and_then(|z|if reflected{polar::reflected_distance(p,z)}else{polar::distance(p,z)})else{continue;};
        if d<best{runner=best;best=d;id=i;}else if d<runner{runner=d;}
    }
    // Multiple orientation/scale hypotheses are searched, so separation
    // must be greater than on a fixed comparison stencil. Ties never match.
    (best<=10&&best+6<=runner&&best*4<=runner*3).then_some(id)
}
pub(super) fn fit_polar(a:&[Point],z:&[Point],b:&mut Budget<'_>)->Result<Option<Vec<Pair>>>{fit_orientation(a,z,false,b)}
fn fit_orientation(a:&[Point],z:&[Point],reflected:bool,b:&mut Budget<'_>)->Result<Option<Vec<Pair>>>{
    if a.len()<5||z.len()<5{return Ok(Some(vec![]));}
    let work=(a.len()as u64).saturating_mul(z.len()as u64).saturating_mul(if reflected{896}else{384});
    if work>left(b){return Ok(None);}
    b.charge(work,0)?;
    let reverse=z.iter().map(|&p|nearest(p,a,reflected)).collect::<Vec<_>>();
    let pairs=a.iter().enumerate().filter_map(|(i,&point)|nearest(point,z,reflected)
        .filter(|&j|reverse[j]==Some(i)).map(|j|(i,j))).collect::<Vec<_>>();
    if reflected{
        // Geometry sees the exact reflected x coordinate only for this
        // hypothesis. Returned pair indices still reference original
        // observed pixels, and no missing landmark is synthesized.
        let transformed=z.iter().map(|p|Point{x:-p.x,..*p}).collect::<Vec<_>>();
        fit_pairs(a,&transformed,&pairs,b)
    }else{fit_pairs(a,z,&pairs,b)}
}
fn chart(rows:&[Value],points:&[Vec<Point>],anchor:usize,train:&[usize],b:&mut Budget<'_>)->Result<Option<Value>>{
    let mut support=vec![0usize;points[anchor].len()];let mut sources=Vec::new();
    for &i in train{
        if i==anchor{continue;}
        let Some(pairs)=fit_polar(&points[anchor],&points[i],b)?else{return Ok(None);};
        if pairs.len()<5{continue;}
        sources.push(root(&rows[i])?);
        for (k,_) in pairs{support[k]+=1;}
    }
    let stable=support.iter().enumerate().filter(|(_,count)|**count>=2)
        .map(|(i,_)|rows[anchor]["landmarks"][i].clone()).collect::<Vec<_>>();
    if stable.len()<5{return Ok(Some(Value::Null));}
    Ok(Some(json!({"reference":root(&rows[anchor])?,"width":rows[anchor]["width"],"height":rows[anchor]["height"],
        "landmarks":stable,"supportingViews":sources})))
}
fn work(a:usize,z:usize)->u64{work_bound(a,z).saturating_add((a as u64).saturating_mul(z as u64).saturating_mul(384))}
pub(super) fn learn(rows:&[Value],distinct:&[usize],b:&mut Budget<'_>)->Result<Option<Value>>{
    learn_mode(rows,distinct,None,b)
}
pub(super) fn learn_chromatic(rows:&[Value],distinct:&[usize],b:&mut Budget<'_>)->Result<Option<Value>>{
    let mut projected=Vec::with_capacity(rows.len());let mut free=b.limits.memory_bytes;
    for row in rows{
        let view=json!({"sha256":row["sha256"],"width":row["width"],"height":row["height"],"landmarks":row.get("chromaticLandmarks").cloned().unwrap_or_else(||json!([]))});
        let Ok(bytes)=crate::native_program::value_bytes(&view,free,0)else{return Ok(None)};let Some(rest)=free.checked_sub(bytes+128)else{return Ok(None)};free=rest;projected.push(view);
    }
    let mut result=b.with_memory_cap(free,|b|learn_mode(&projected,distinct,Some(rows),b))?;
    if let Some(atlas)=result.as_mut(){atlas["descriptorFamily"]=json!("opponent-distance-angular-rank/1");}
    Ok(result)
}
fn learn_mode(rows:&[Value],distinct:&[usize],luma:Option<&[Value]>,b:&mut Budget<'_>)->Result<Option<Value>>{
    let mut train=Vec::new();let mut test=Vec::new();let mut sources=BTreeSet::new();
    let mut points=vec![Vec::<Point>::new();rows.len()];
    let mut held_bytes=rows.len()as u64*256;
    for &i in distinct{
        let row=rows.get(i).ok_or("E_SCOPE: actual angular original index")?;let source=root(row)?;
        if !sources.insert(source.to_owned()){return Err("E_CONFLICT: repeated angular reference original".into());}
        points[i]=parse(row)?;held_bytes=held_bytes.saturating_add(points[i].len()as u64*96+128);
        if held_bytes>b.limits.memory_bytes/4{return Ok(None);}
        // Prior editions with no angular descriptor remain usable by their
        // exact previous routes and cannot supply invented new evidence.
        if points[i].iter().filter(|p|p.polar.is_some()).count()<5{continue;}
        if held(source){test.push(i)}else{train.push(i)}
    }
    if train.len()<3||test.is_empty(){return Ok(None);}
    train.sort_by_key(|&i|root(&rows[i]).unwrap_or(""));test.sort_by_key(|&i|root(&rows[i]).unwrap_or(""));
    let validation=train.iter().map(|&i|test.iter().map(|&j|work(points[i].len(),points[j].len())
        .saturating_add(work_bound(points[i].len(),points[j].len()))).fold(0,u64::saturating_add)).max().unwrap_or(0);
    let mut charts=Vec::new();let mut covered=BTreeSet::new();let mut complete=true;
    for &anchor in &train{
        if covered.contains(root(&rows[anchor])?){continue;}
        let reserve=validation.saturating_mul(charts.len()as u64+1);
        let teaching=train.iter().filter(|&&i|i!=anchor).map(|&i|work(points[anchor].len(),points[i].len())).fold(0,u64::saturating_add);
        if reserve.saturating_add(teaching)>left(b){complete=false;break;}
        let Some(candidate)=chart(rows,&points,anchor,&train,b)?else{complete=false;break;};
        if candidate.is_null(){continue;}
        let Ok(bytes)=crate::native_program::value_bytes(&candidate,b.limits.memory_bytes.saturating_sub(held_bytes),0)else{complete=false;break;};
        held_bytes=held_bytes.saturating_add(bytes+128);
        covered.insert(root(&rows[anchor])?.to_owned());
        for v in candidate["supportingViews"].as_array().into_iter().flatten(){if let Some(source)=v.as_str(){covered.insert(source.to_owned());}}
        charts.push(candidate);
    }
    if charts.is_empty()||validation.saturating_mul(charts.len()as u64)>left(b){return Ok(None);}
    let mut measured=Vec::new();let mut direct_gains=0usize;let mut direct_regression=0usize;
    for &i in &test{
        let mut old=0;let mut new=0;
        if let Some(originals)=luma{
            // Compare against actual independent raw luminance references
            // for every fit source, not a manufactured empty incumbent.
            let z=parse(&originals[i])?;
            for &j in &train{
                let a=parse(&originals[j])?;
                let Some(p)=fit(&a,&z,b)?else{return Ok(None)};old=old.max(p.len());
                let Some(p)=fit_polar(&a,&z,b)?else{return Ok(None)};old=old.max(p.len());
            }
        }
        for c in &charts{
            let a=parse(c)?;let z=&points[i];
            if luma.is_none(){let Some(p)=fit(&a,z,b)?else{return Ok(None);};old=old.max(p.len());}
            let Some(p)=fit_polar(&a,z,b)?else{return Ok(None);};new=new.max(p.len());
        }
        if old<5&&new>=5{direct_gains+=1;}
        if luma.is_none()&&old>=5&&new<old{direct_regression+=1;}
        measured.push(json!({"source":root(&rows[i])?,"fixedDescriptorAligned":old,"angularAligned":new,"actualLuminanceBaseline":luma.is_some()}));
    }
    // Direct qualified charts remain usable even if the additional mirror
    // assessment cannot fit real remaining work; only complete independent
    // held comparisons may activate this separate orientation hypothesis.
    let mut reflection_gains=0usize;let mut regression=direct_regression;let mut mirror_complete=false;
    let mut reflected=Vec::new();
    if validation.saturating_mul(charts.len()as u64)<=left(b){
        mirror_complete=true;
        'held:for &i in &test{
            let mut mirrored=0;
            for c in &charts{
                let a=parse(c)?;
                let Some(p)=fit_orientation(&a,&points[i],true,b)?else{mirror_complete=false;break 'held;};
                mirrored=mirrored.max(p.len());
            }
            reflected.push(mirrored);
        }
        if mirror_complete{
            let mut alternative_regression=0usize;
            for (row,mirrored) in measured.iter().zip(&reflected){
                let old=row["fixedDescriptorAligned"].as_u64().unwrap_or(0)as usize;
                let direct=row["angularAligned"].as_u64().unwrap_or(0)as usize;
                if old<5&&direct<5&&*mirrored>=5{reflection_gains+=1;}
                // Runtime retains a complete direct witness whenever it
                // exists; the reflected branch is only a fallback.
                let actual=if direct>=5{direct}else{direct.max(*mirrored)};
                if luma.is_none()&&old>=5&&actual<old{alternative_regression+=1;}
            }
            if reflection_gains>0&&alternative_regression==0{
                regression=alternative_regression;
                for(row,mirrored)in measured.iter_mut().zip(reflected){row["reflectedAngularAligned"]=json!(mirrored);}
            }else{reflection_gains=0;}
        }
    }
    let gains=direct_gains+reflection_gains;
    if gains==0||regression>0{return Ok(None);}
    Ok(Some(json!({"schema":SCHEMA,"charts":charts,"assessment":{"sourceDisjoint":true,
        "state":"held-out-angular-view-coverage-gain","partition":"source-first-hex-nibble-mod4/1",
        "studySources":sources,"fitOriginals":train.len(),"fitFrontierComplete":complete,"heldOutOriginals":test.len(),
        "newlySupportedOriginals":gains,"regressedOriginals":regression,"reflectedNewlySupportedOriginals":reflection_gains,"reflectionAssessmentComplete":mirror_complete,"heldOut":measured,
        "independentNegativeIdentityEvidence":false,"identityClaim":false}})))
}
pub(super) fn compare_chromatic(atlas:&Value,query:&Value,b:&mut Budget<'_>)->Result<Value>{
    if atlas["descriptorFamily"]!="opponent-distance-angular-rank/1"{return Err("E_INTEGRITY: actual opponent-distance atlas family".into())}
    let projected=json!({"sha256":query["sha256"],"width":query["width"],"height":query["height"],
        "landmarks":query.get("chromaticLandmarks").cloned().unwrap_or_else(||json!([]))});
    let bytes=crate::native_program::value_bytes(&projected,b.limits.memory_bytes,0)?;
    let free=b.limits.memory_bytes.checked_sub(bytes).ok_or("E_RESOURCE_EXHAUSTED: chromatic source view")?;
    let mut result=b.with_memory_cap(free,|b|compare_mode(atlas,&projected,false,None,b))?;
    result["descriptorFamily"]=json!("opponent-distance-angular-rank/1");Ok(result)
}
pub(super) fn compare(atlas:&Value,query:&Value,b:&mut Budget<'_>)->Result<Value>{
    compare_mode(atlas,query,false,None,b)
}
pub(super) fn compare_partial(atlas:&Value,query:&Value,b:&mut Budget<'_>)->Result<Value>{
    compare_mode(atlas,query,true,None,b)
}
pub(super) fn compare_scaled(atlas:&Value,query:&Value,b:&mut Budget<'_>)->Result<Value>{
    let unavailable=||json!({"schema":SCHEMA,"state":"no-actual-scaled-angular-witness","aligned":[],"identityClaim":false,"independentNegativeIdentityEvidence":false});
    let Some(levels)=query.get("scaledAngularLandmarks")else{return Ok(unavailable())};
    let levels=levels.as_array().ok_or("E_SHAPE: actual scaled angular level roster")?;
    let mut prior=1u64;
    for level in levels{
        let scale=level["scale"].as_u64().filter(|v|prior.checked_mul(2)==Some(*v)).ok_or("E_FRAME: continuous exact source dyadic levels")?;
        prior=scale;
        let witness=compare_mode(atlas,query,false,Some(level),b)?;
        if matches!(witness["state"].as_str(),Some("resource-pending"|"reused-Character-source"|"positive-geometric-witness")){return Ok(witness)}
    }
    Ok(unavailable())
}
fn compare_mode(atlas:&Value,query:&Value,partial:bool,level:Option<&Value>,b:&mut Budget<'_>)->Result<Value>{
    let a=&atlas["assessment"];
    if atlas["schema"]!=SCHEMA||a["sourceDisjoint"]!=true||a["identityClaim"]!=false||
        a["state"]!="held-out-angular-view-coverage-gain"||a["newlySupportedOriginals"].as_u64().is_none_or(|n|n==0)||a["regressedOriginals"]!=0{
        return Err("E_INTEGRITY: actual independently assessed angular atlas".into());
    }
    let unavailable=|state:&str|json!({"schema":SCHEMA,"state":state,"aligned":[],"identityClaim":false,"independentNegativeIdentityEvidence":false});
    let digest=root(query)?;let study=a["studySources"].as_array().ok_or("E_EVIDENCE: actual angular study originals")?;
    if study.iter().any(|v|v==digest){return Ok(unavailable("reused-Character-source"));}
    let z=if let Some(level)=level{super::super::parse_scaled_angular(query,level)?}else if partial{super::super::parse_partial_angular(query)?}else{parse(query)?};
    if z.iter().filter(|p|p.polar.is_some()).count()<5{return Ok(unavailable("no-actual-angular-witness"));}
    let charts=atlas["charts"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: actual angular chart roster")?;
    let mut best=Vec::new();let mut selected=Value::Null;let mut selected_reflected=false;let mut seen=BTreeSet::new();let mut receipts=Vec::new();
    let mut free=b.limits.memory_bytes;
    for chart in charts{
        let source=root_from_chart(chart)?;
        if held(source)||!study.contains(&json!(source))||!seen.insert(source){return Err("E_INTEGRITY: actual angular reference source".into());}
        let mut supporters=BTreeSet::new();
        for row in chart["supportingViews"].as_array().ok_or("E_EVIDENCE: recurring angular reference support")?{
            let s=row.as_str().ok_or("E_EVIDENCE: exact angular supporting source")?;let _:crate::neutral::Digest=s.parse()?;
            if s==source||held(s)||!study.contains(row)||!supporters.insert(s){return Err("E_INTEGRITY: actual angular reference support".into());}
        }
        if supporters.len()<2{return Err("E_EVIDENCE: two independent angular support originals".into());}
        let a=parse(chart)?;let Some(pairs)=fit_polar(&a,&z,b)?else{return Ok(unavailable("resource-pending"));};
        let receipt=json!({"reference":source,"aligned":pairs.len()});
        let Ok(bytes)=crate::native_program::value_bytes(&receipt,free,0)else{return Ok(unavailable("resource-pending"));};
        free=free.saturating_sub(bytes+128);receipts.push(receipt);
        if pairs.len()>best.len(){
            best=pairs.iter().map(|&(i,j)|json!({"reference":[a[i].x,a[i].y],"observed":[z[j].x,z[j].y],
                "angularDistance":a[i].polar.zip(z[j].polar).and_then(|(a,z)|polar::distance(a,z))})).collect();
            selected=json!(source);
        }
    }
    if best.len()<5&&a["reflectedNewlySupportedOriginals"].as_u64().unwrap_or(0)>0&&a["reflectionAssessmentComplete"]==true{
        for chart in charts{
            let source=root_from_chart(chart)?;let a=parse(chart)?;
            let Some(pairs)=fit_orientation(&a,&z,true,b)?else{return Ok(unavailable("resource-pending"));};
            let receipt=json!({"reference":source,"aligned":pairs.len(),"reflected":true});
            let Ok(bytes)=crate::native_program::value_bytes(&receipt,free,0)else{return Ok(unavailable("resource-pending"));};
            free=free.saturating_sub(bytes+128);receipts.push(receipt);
            if pairs.len()>=5&&pairs.len()>best.len(){
                best=pairs.iter().map(|&(i,j)|json!({"reference":[a[i].x,a[i].y],"observed":[z[j].x,z[j].y],
                    "angularDistance":a[i].polar.zip(z[j].polar).and_then(|(a,z)|polar::reflected_distance(a,z))})).collect();
                selected=json!(source);selected_reflected=true;
            }
        }
    }
    Ok(json!({"schema":SCHEMA,"state":if best.len()>=5{"positive-geometric-witness"}else{"no-positive-geometric-witness"},
        "complete":true,"reference":selected,"aligned":best,"charts":receipts,"reflectedView":selected_reflected,
        "partialOriginalSupport":partial,"observedSourceScale":level.map(|v|v["scale"].clone()),
        "identityClaim":false,"independentNegativeIdentityEvidence":false}))
}

#[cfg(test)]mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;
    fn brief(sample:impl Fn(isize,isize)->f64)->u64{
        let at=|n:usize|{let dx=n%7;let dy=n/7;let x=dx as isize-3;let y=dy as isize-3;
            4.*sample(x,y)+sample(x-1,y)+sample(x+1,y)+sample(x,y-1)+sample(x,y+1)};
        let mut seq=0x9e3779b9u32;let mut bits=0;let mut location=||{seq^=seq<<13;seq^=seq>>17;seq^=seq<<5;seq as usize%49};
        for n in 0..64{let u=location();let mut v=location();if u==v{v=(v+24)%49;}if at(u)>at(v){bits|=1u64<<n;}}
        bits
    }
    fn view(source:char,altered:bool,unrelated:bool)->Value{view_mode(source,altered,unrelated,false)}
    fn view_mode(source:char,altered:bool,unrelated:bool,mirror:bool)->Value{
        let places=[[40.,40.],[110.,40.],[40.,110.],[110.,110.],[70.,75.],[150.,90.]];
        json!({"sha256":source.to_string().repeat(64),"width":300,"height":300,
            "landmarks":places.iter().enumerate().map(|(i,&[x,y])|{
                let seed=i as u32+if unrelated{100}else{1};
                let base=|x:isize,y:isize|{
                    let mut n=(x+4)as u32*0x45d9+(y+4)as u32*0x119d+seed.wrapping_mul(0x9e3779b9);
                    n^=n>>16;n=n.wrapping_mul(0x7feb352d);n^=n>>15;n=n.wrapping_mul(0x846ca68b);n^=n>>16;
                    f64::from(n%253)/253.
                };
                let sample=|x,y|if mirror{base(-x,y)}else if altered{1.-base(-y,x)}else{base(x,y)};
                let signature=polar::signature(sample).unwrap().value();
                let (u,v)=if mirror{(250.-x,y)}else if altered{(200.-y,x+20.)}else{(x,y)};
                json!([u as u64,v as u64,format!("{:016x}",brief(sample)),1.,signature])
            }).collect::<Vec<_>>()})
    }
    fn partial_view(source:char,unrelated:bool)->Value{
        let places=[[40.,40.],[110.,40.],[40.,110.],[110.,110.],[70.,75.],[150.,90.]];
        json!({"sha256":source.to_string().repeat(64),"width":300,"height":300,"landmarks":[],
            "partialAngularLandmarks":places.iter().enumerate().filter_map(|(i,&[x,y])|{
                let seed=i as u32+if unrelated{100}else{1};
                let base=|x:isize,y:isize|{
                    let mut n=(x+4)as u32*0x45d9+(y+4)as u32*0x119d+seed.wrapping_mul(0x9e3779b9);
                    n^=n>>16;n=n.wrapping_mul(0x7feb352d);n^=n>>15;n=n.wrapping_mul(0x846ca68b);n^=n>>16;
                    f64::from(n%253)/253.
                };
                let signature=polar::signature(|x,y|if x>=2{f64::NAN}else{1.-base(-y,x)})?;
                Some(json!([(200.-y)as u64,(x+20.)as u64,signature.value()]))
            }).collect::<Vec<_>>()})
    }
    #[test]fn independent_chromatic_atlas_recovers_unseen_palette_structure_when_luma_is_absent(){
        let c=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:100_000_000,memory_bytes:16<<20,..Default::default()},&c);
        let sample=|source:char,changed:bool,unrelated:bool|{
            let points=[[40,40],[110,40],[40,110],[110,110],[70,75],[150,90]];
            json!({"sha256":source.to_string().repeat(64),"width":300,"height":300,"landmarks":[],
                "chromaticLandmarks":points.iter().enumerate().map(|(i,p)|{
                    let seed=i as u32+if unrelated{100}else{1};
                    let stencil=super::super::super::chromatic::stencil(|x,y|{
                        let (x,y)=if changed{(-y,x)}else{(x,y)};
                        let mut n=(x+4)as u32*0x45d9+(y+4)as u32*0x119d+seed.wrapping_mul(0x9e3779b9);
                        n^=n>>16;n=n.wrapping_mul(0x7feb352d);n^=n>>15;n=n.wrapping_mul(0x846ca68b);n^=n>>16;
                        let q=(n%253)as f64/253.-0.5;
                        // A vector in the opponent plane, with actual spatial
                        // chromatic structure and no arbitrary fixed bits.
                        if changed{[0.,q,-q]}else{[q,-q,0.]}
                    });
                    let pol=polar::signature(|dx,dy|stencil[((dy+4)*9+dx+4)as usize]).unwrap().value();
                    let bits=super::super::super::chromatic::brief(&stencil);
                    let (x,y)=if changed{(200-p[1],p[0]+20)}else{(p[0],p[1])};
                    json!([x,y,format!("{bits:016x}"),1.,pol])
                }).collect::<Vec<_>>()})
        };
        let rows=vec![sample('1',false,false),sample('2',false,false),sample('3',false,false),sample('4',true,false)];
        let model=learn_chromatic(&rows,&[0,1,2,3],&mut b).unwrap().unwrap();
        assert_eq!(model["assessment"]["newlySupportedOriginals"],1);
        assert_eq!(model["assessment"]["heldOut"][0]["actualLuminanceBaseline"],true);
        let result=compare_chromatic(&model,&sample('5',true,false),&mut b).unwrap();
        assert_eq!(result["state"],"positive-geometric-witness","{result}");assert_eq!(result["identityClaim"],false);
        assert_eq!(compare_chromatic(&model,&sample('6',true,true),&mut b).unwrap()["state"],"no-positive-geometric-witness");
        assert_eq!(compare_chromatic(&model,&sample('4',true,false),&mut b).unwrap()["state"],"reused-Character-source");
    }
    #[test]fn scaled_query_maps_actual_blocks_to_original_coordinates_and_keeps_identity_unassigned(){
        let c=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:100_000_000,memory_bytes:16<<20,..Default::default()},&c);
        let rows=vec![view('1',false,false),view('2',false,false),view('3',false,false),view('4',true,false)];
        let atlas=learn(&rows,&[0,1,2,3],&mut b).unwrap().unwrap();
        let source=view('5',true,false);let level=json!({"scale":2,"width":300,"height":300,
            "landmarks":source["landmarks"].as_array().unwrap().iter().map(|p|json!([p[0],p[1],p[4]])).collect::<Vec<_>>()});
        let query=json!({"sha256":source["sha256"],"width":601,"height":600,"landmarks":[],"scaledAngularLandmarks":[level]});
        assert_eq!(compare(&atlas,&query,&mut b).unwrap()["state"],"no-actual-angular-witness");
        let evidence=compare_scaled(&atlas,&query,&mut b).unwrap();
        assert_eq!(evidence["state"],"positive-geometric-witness","{evidence}");
        assert_eq!(evidence["observedSourceScale"],2);assert_eq!(evidence["identityClaim"],false);
        for point in evidence["aligned"].as_array().unwrap(){
            assert!(point["observed"][0].as_f64().unwrap().fract()==0.5);
        }
        let mut forged=query;forged["scaledAngularLandmarks"][0]["width"]=json!(301);
        assert!(compare_scaled(&atlas,&forged,&mut b).is_err());
    }
    #[test]fn actual_partially_visible_rotated_stencils_recover_positive_geometry_without_identity(){
        let c=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:100_000_000,memory_bytes:16<<20,..Default::default()},&c);
        let rows=vec![view('1',false,false),view('2',false,false),view('3',false,false),view('4',true,false)];
        let atlas=learn(&rows,&[0,1,2,3],&mut b).unwrap().unwrap();
        let query=partial_view('5',false);
        assert_eq!(compare(&atlas,&query,&mut b).unwrap()["state"],"no-actual-angular-witness");
        let evidence=compare_partial(&atlas,&query,&mut b).unwrap();
        assert_eq!(evidence["state"],"positive-geometric-witness","{evidence}");
        assert_eq!(evidence["partialOriginalSupport"],true);assert_eq!(evidence["identityClaim"],false);
        assert_eq!(compare_partial(&atlas,&partial_view('6',true),&mut b).unwrap()["state"],"no-positive-geometric-witness");
        assert_eq!(compare_partial(&atlas,&partial_view('4',false),&mut b).unwrap()["state"],"reused-Character-source");
    }
    #[test]fn actual_mirrored_held_view_qualifies_reflected_geometry_without_identity(){
        let c=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:100_000_000,memory_bytes:16<<20,..Default::default()},&c);
        let rows=vec![view('1',false,false),view('2',false,false),view('3',false,false),view_mode('4',false,false,true)];
        let model=learn(&rows,&[0,1,2,3],&mut b).unwrap().unwrap();
        assert_eq!(model["assessment"]["reflectedNewlySupportedOriginals"],1);
        let result=compare(&model,&view_mode('5',false,false,true),&mut b).unwrap();
        assert_eq!(result["state"],"positive-geometric-witness");
        assert_eq!(result["reflectedView"],true);
        assert_eq!(result["identityClaim"],false);
        assert_eq!(result["aligned"].as_array().unwrap().len(),6);
        assert_eq!(compare(&model,&view_mode('4',false,false,true),&mut b).unwrap()["state"],"reused-Character-source");
        assert_eq!(compare(&model,&view_mode('6',false,true,true),&mut b).unwrap()["state"],"no-positive-geometric-witness");
    }
    #[test]fn angular_atlas_recovers_held_contrast_rotation_without_identity_probability(){
        let c=AtomicBool::new(false);let mut b=Budget::new(crate::operative::Limits{work:100_000_000,memory_bytes:16<<20,..Default::default()},&c);
        let rows=vec![view('1',false,false),view('2',false,false),view('3',false,false),view('4',true,false)];
        let model=super::super::super::recurring(&rows,&[0,1,2,3],&mut b).unwrap();
        let atlas=&model["polarAtlas"];
        assert_eq!(atlas["assessment"]["newlySupportedOriginals"],1,"{model}");
        let query=super::super::super::correspondence(&model,&view('5',true,false),&mut b).unwrap();
        assert_eq!(query["angularEvidence"]["state"],"positive-geometric-witness","{query}");
        assert_eq!(query["angularEvidence"]["aligned"].as_array().unwrap().len(),6);
        assert!(query["aligned"].as_array().unwrap().len()<4);
        assert_eq!(query["angularEvidence"]["identityClaim"],false);
        assert_eq!(compare(atlas,&view('4',true,false),&mut b).unwrap()["state"],"reused-Character-source");
        assert_eq!(compare(atlas,&view('6',true,true),&mut b).unwrap()["state"],"no-positive-geometric-witness");
    }
}
