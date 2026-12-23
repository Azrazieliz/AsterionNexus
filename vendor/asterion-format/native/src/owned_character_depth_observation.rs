//! Reproject the actual emitted Character shell against held-out registered
//! axial depth. In particular, a shell behind each first hit cannot pass
//! solely by avoiding the certified free space in front of those depths.
use super::{camera_sign,project,trace,Interval,Pixel};
use super::super::{count,positive,scalar,DepthField,Point,View};
use crate::{owned_inference::Budget,Result};
use serde_json::{json,Value};
use std::{collections::BTreeMap,sync::atomic::AtomicBool};

struct Settings{samples:usize,error_metres:f64,comparable:f64,agreement:f64,mismatch:f64}
impl Settings{
    fn read(value:&Value)->Result<Self>{
        let result=Self{samples:count(&value["maximumHeldoutDepthPixels"])?,error_metres:positive(&value["maximumDepthErrorMetres"])?,
            comparable:positive(&value["minimumComparableFraction"])?,agreement:positive(&value["minimumAgreementFraction"])?,
            mismatch:scalar(&value["maximumMismatchFraction"])?};
        if result.samples==0||result.comparable>1.||result.agreement>1.||!(0. ..=1.).contains(&result.mismatch){
            return Err("E_TYPE: explicit heldout registered depth coverage and disagreement bounds".into());
        }
        Ok(result)
    }
}
fn observe(view:&View<'_>,depth:&super::super::depth::DepthRaster,vertices:&[Point],triangles:&[[usize;3]],near:f64,
    settings:&Settings,remaining:&mut usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let baseline=b.live_bytes;
    let result=(||->Result<Value>{
        if depth.len()!=view.silhouette.len(){return Err("E_INTEGRITY: exact emitted registered depth extent".into());}
        let mut rows=BTreeMap::<usize,Vec<Pixel<'static>>>::new();
        let size=u64::try_from(std::mem::size_of::<Pixel<'static>>())?.checked_mul(4).and_then(|v|v.checked_add(192))
            .ok_or("E_LIMIT: actual heldout depth sample array")?;
        let mut admitted=0usize;
        for (i,known) in view.silhouette.iter().enumerate(){
            if i%1024==0{b.charge(u64::try_from((depth.len()-i).min(1024))?.checked_mul(4).ok_or("E_LIMIT: registered depth footprint scan")?,c)?;}
            if !*known{continue;}
            b.charge(depth.interval_work(),c)?;
            let Some(interval)=depth.interval(i)else{continue;};
            *remaining=remaining.checked_sub(1).ok_or("E_LIMIT: complete heldout depth comparison exceeds the signed sample grant")?;
            b.reserve(size)?;admitted+=1;
            let x=i%view.width;let y=i/view.width;
            rows.entry(y).or_default().push(Pixel{x,depth:interval,rgb:None,semantic:None,
                nearest:None,other_lower:f64::INFINITY});
        }
        if admitted==0{return Ok(json!({"source":view.source,"state":"unresolved-no-observed-foreground-depth","knownPixels":0}));}
        let sign=camera_sign(&view.matrix);
        if sign==0{return Ok(json!({"source":view.source,"state":"unresolved-singular-registered-depth-camera","knownPixels":admitted}));}
        b.reserve(u64::try_from(vertices.len())?.checked_mul(96).ok_or("E_LIMIT: actual heldout depth candidate projection")?)?;
        let mut projected=Vec::with_capacity(vertices.len());
        for &vertex in vertices{
            b.charge(128,c)?;
            let Some(pixel)=project(&view.matrix,vertex,near)else{
                return Ok(json!({"source":view.source,"state":"unresolved-actual-surface-depth-camera-domain","knownPixels":admitted}));
            };
            projected.push(pixel);
        }
        trace(&projected,triangles,sign,&mut rows,view,b,c)?;
        let mut agreement=0usize;let mut mismatch=0usize;let mut ambiguous=0usize;let mut witness=Value::Null;
        for (&y,row) in &rows{for pixel in row{
            b.charge(64,c)?;
            let Some(hit)=pixel.nearest else{
                if pixel.other_lower.is_finite(){ambiguous+=1;}
                else{
                    mismatch+=1;
                    if witness.is_null(){witness=json!({"pixel":[pixel.x,y],"state":"actual-shell-has-no-first-hit","measuredMetres":pixel.depth});}
                }
                continue;
            };
            if hit.axial.hi>=pixel.other_lower||!hit.outward{ambiguous+=1;continue;}
            let lower=Interval::exact(pixel.depth[0]).sub(Interval::exact(settings.error_metres));
            let upper=Interval::exact(pixel.depth[1]).add(Interval::exact(settings.error_metres));
            if !lower.finite()||!upper.finite(){ambiguous+=1;continue;}
            if hit.axial.lo>=lower.hi&&hit.axial.hi<=upper.lo{agreement+=1;}
            else if hit.axial.lo>upper.hi||hit.axial.hi<lower.lo{
                mismatch+=1;
                if witness.is_null(){witness=json!({"pixel":[pixel.x,y],"state":"detached-first-hit",
                    "shellFace":hit.face,"shellAxialMetres":[hit.axial.lo,hit.axial.hi],"measuredMetres":pixel.depth});}
            }else{ambiguous+=1;}
        }}
        let denominator=admitted as f64;
        let coverage=(agreement+mismatch)as f64/denominator;
        let agree=agreement as f64/denominator;let differ=mismatch as f64/denominator;
        let state=if differ>settings.mismatch{"registered-depth-shell-disagreement"}
            else if coverage<settings.comparable||agree<settings.agreement{"unresolved-insufficient-certain-depth-agreement"}
            else{"registered-depth-shell-supported"};
        Ok(json!({"source":view.source,"state":state,"knownPixels":admitted,"definiteAgreement":agreement,
            "definiteMismatch":mismatch,"unresolvedDepthPixels":ambiguous,"comparableFraction":coverage,
            "agreementFraction":agree,"mismatchFraction":differ,"firstDefiniteMismatch":witness}))
    })();
    b.live_bytes=baseline;
    let value=result?;
    let retained=crate::native_program::value_bytes(&value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.charge(retained.div_ceil(16)+1,c)?;b.reserve(retained)?;
    Ok(value)
}
pub(super) fn verify(views:&[View<'_>],vertices:&[Point],triangles:&[[usize;3]],near:f64,policy:&Value,
    b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let registered=|v:&View<'_>|matches!(v.front_depth.as_ref(),Some(DepthField::Registered(_)));
    let count=views.iter().filter(|v|v.heldout&&registered(v)).count();
    if count==0{
        return Ok(if views.iter().any(registered){
            json!({"state":"unresolved-no-independently-heldout-registered-depth","canonicalMutation":false})
        }else{Value::Null});
    }
    let settings=Settings::read(policy)?;
    let mut remaining=settings.samples;
    b.reserve(u64::try_from(count)?.checked_mul(2048).ok_or("E_LIMIT: independent depth view observations")?)?;
    let mut results=Vec::with_capacity(count);
    let mut supported=true;
    for view in views.iter().filter(|v|v.heldout){
        let Some(DepthField::Registered(depth))=&view.front_depth else{continue;};
        let result=observe(view,depth,vertices,triangles,near,&settings,&mut remaining,b,c)?;
        supported&=result["state"]=="registered-depth-shell-supported";
        results.push(result);
    }
    Ok(json!({"state":if supported{"registered-heldout-depth-supported"}else{"unresolved-or-contradicted"},
        "depthWitnesses":results,"comparedKnownDepthPixels":settings.samples-remaining,
        "scope":"the emitted world surface independently reprojected to every admitted heldout registered foreground first hit",
        "unclassifiedCountsAsAgreement":false,"canonicalMutation":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn separate_depth_proof_rejects_a_shell_behind_the_same_silhouette_and_never_credits_ties(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<23);
        let mut depth=vec![0u16;400];let mut known=vec![false;400];
        for (x,y) in [(7,7),(11,7),(7,11)]{
            depth[y*20+x]=400;known[y*20+x]=true;
        }
        let view=View{width:20,height:20,matrix:[[16.,0.,10.,0.],[0.,16.,10.,0.],[0.,0.,1.,0.]],
            integral:vec![],silhouette:known,unknown:None,mask_provenance:Value::Null,depth_provenance:Value::Null,
            front_depth:Some(DepthField::Registered(super::super::super::depth::DepthRaster::fixture(depth,0.01,0.,0.01,vec![0]))),source:"pinned-independent-depth",heldout:true};
        let profile=json!({"maximumHeldoutDepthPixels":3,"maximumDepthErrorMetres":0.005,"minimumComparableFraction":1.,
            "minimumAgreementFraction":1.,"maximumMismatchFraction":0.});
        let first=[[-1.,-1.,4.],[-1.,1.,4.],[1.,-1.,4.]];
        let views=[view];
        let good=verify(&views,&first,&[[0,1,2]],0.001,&profile,&mut b,&c).unwrap();
        assert_eq!(good["state"],"registered-heldout-depth-supported");
        assert_eq!(good["depthWitnesses"][0]["definiteAgreement"],3);
        let farther=first.map(|[x,y,_]|[x*1.25,y*1.25,5.]);
        let bad=verify(&views,&farther,&[[0,1,2]],0.001,&profile,&mut b,&c).unwrap();
        assert_eq!(bad["depthWitnesses"][0]["definiteMismatch"],3);
        assert_eq!(bad["depthWitnesses"][0]["firstDefiniteMismatch"]["state"],"detached-first-hit");
        let tied=first.into_iter().chain(first).collect::<Vec<_>>();
        let unknown=verify(&views,&tied,&[[0,1,2],[3,4,5]],0.001,&profile,&mut b,&c).unwrap();
        assert_eq!(unknown["depthWitnesses"][0]["unresolvedDepthPixels"],3);
        assert_eq!(unknown["depthWitnesses"][0]["definiteAgreement"],0);
    }
}
