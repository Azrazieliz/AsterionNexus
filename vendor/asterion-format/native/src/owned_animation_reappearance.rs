//! Protected original-video appearance observations at genuinely uncovered rays.
//! The original is read for verification only, not supplied to the generator.
use super::{count,encoded_sample,finite,product,Budget,Result,Value};
use serde_json::json;

#[derive(Clone,Copy)]
struct Check<'a>{id:&'a str,region:&'a str,occluder:&'a str,hidden:usize,visible:usize,source:[usize;2],
    target:usize,change:u8,error:u8}
fn label(value:&Value)->Result<&str>{
    value.as_str().filter(|s|!s.is_empty()&&s.len()<=256).ok_or_else(||"E_EVIDENCE: original reappearance identity".into())
}
fn byte(value:&Value)->Result<u8>{Ok(u8::try_from(count(value)?)?)}
fn rgba(value:&Value)->Result<[u8;4]>{
    let rows=value.as_array().filter(|r|r.len()==4).ok_or("E_EVIDENCE: actual original RGBA reappearance sample")?;
    Ok([byte(&rows[0])?,byte(&rows[1])?,byte(&rows[2])?,byte(&rows[3])?])
}
fn color_difference(a:[u8;4],z:[u8;4])->u8{(0..3).map(|k|a[k].abs_diff(z[k])).max().unwrap_or(0)}
impl<'a> Check<'a>{
    fn read(row:&'a Value,extent:[usize;3])->Result<Self>{
        let [width,height,total]=extent;
        let id=label(&row["id"])?;let region=label(&row["region"])?;let occluder=label(&row["originalOccluder"])?;
        let hidden=count(&row["hiddenFrame"])?;let visible=count(&row["frame"])?;let target=count(&row["pixelIndex"])?;
        let original=row["originalPixel"].as_array().filter(|a|a.len()==2).ok_or("E_EVIDENCE: exact admitted original pixel correspondence")?;
        let source=[count(&original[0])?,count(&original[1])?];
        let change=byte(&row["minimumOriginalColorChange"])?;let error=byte(&row["maximumVisibleRgbaError"])?;
        if region==occluder||hidden>=visible||visible>=total||target>=product(&[width,height])?||
            source[0]>=width||source[1]>=height||change<=error||error>32{
            return Err("E_EVIDENCE: signed distinct visible/hidden color, timeline, and bounded reappearance correspondence".into());
        }
        Ok(Self{id,region,occluder,hidden,visible,source,target,change,error})
    }
}
fn rows(flow:&Value)->Result<&[Value]>{
    if flow["reappearingPaint"].is_null(){return Ok(&[]);}
    flow["reappearingPaint"].as_array().filter(|p|!p.is_empty()&&p.len()<=64).map(Vec::as_slice)
        .ok_or_else(||"E_LIMIT: actual independent reappearance probe roster".into())
}
pub(super) fn occupancy(flow:&Value)->Result<u64>{Ok(u64::try_from(rows(flow)?.len())?*8192)}
pub(super) struct Original<'a>{checks:Vec<(Check<'a>,Option<[u8;4]>,Option<[u8;4]>)>}
impl<'a> Original<'a>{
    pub(super) fn read(flow:&'a Value,extent:[usize;3],b:&mut Budget<'_>)->Result<Self>{
        let rows=rows(flow)?;let mut checks=Vec::new();checks.try_reserve_exact(rows.len())?;
        for row in rows{b.charge(24,0)?;checks.push((Check::read(row,extent)?,None,None));}
        Ok(Self{checks})
    }
    pub(super) fn end_frame(&self)->usize{self.checks.iter().map(|(p,_,_)|p.visible).max().unwrap_or(0)}
    pub(super) fn visit(&mut self,frame:usize,raster:&image::RgbaImage,b:&mut Budget<'_>)->Result<()>{
        for (p,hidden,visible) in &mut self.checks{
            b.charge(8,0)?;
            if frame!=p.hidden&&frame!=p.visible{continue;}
            let value=raster.get_pixel(u32::try_from(p.source[0])?,u32::try_from(p.source[1])?).0;
            let slot=if frame==p.hidden{hidden}else{visible};
            if slot.replace(value).is_some(){return Err("E_CLOCK: repeated actual source frame at a reappearance probe".into());}
        }
        Ok(())
    }
    pub(super) fn finish(self)->Result<Value>{
        let seen=self.checks.into_iter().map(|(p,h,v)|->Result<Value>{
            let hidden=h.ok_or("E_CLOCK: original occluded-side composite pixel was not observed")?;
            let visible=v.ok_or("E_CLOCK: original visible-side pigment was not observed")?;
            if hidden[3]!=255||visible[3]!=255||color_difference(hidden,visible)<p.change{
                return Err("E_EVIDENCE: independent original does not display a distinct opaque composite on reappearance".into());
            }
            Ok(json!({"id":p.id,"hiddenFrame":p.hidden,"frame":p.visible,"originalPixel":p.source,
                "hiddenCompositeRgba":hidden,"visibleRgba":visible,"unseenMaterialRecovered":false}))
        }).collect::<Result<Vec<_>>>()?;
        Ok(json!(seen))
    }
}

pub(super) fn observe(flow:Option<&Value>,request:&Value,proposal:&[Value],shape:[usize;4],clock:[usize;4],b:&mut Budget<'_>)->Result<Value>{
    let Some(flow)=flow else{return Ok(Value::Null);};
    let probes=rows(flow)?;
    if probes.is_empty(){return Ok(Value::Null);}
    let [channels,frames,width,height]=shape;
    let [offset,skip,append,total]=clock;
    let readback=&request["originalReappearanceReadback"];
    let obs=&readback["observation"];
    if !matches!(channels,3|4)||obs["witnessId"]!=flow["id"]||obs["sourceSha256"]!=flow["original"]["mediaSha256"]
        ||obs["completeOriginalPacketClockVerified"]!=true||obs["frameDelay"]!=flow["frameDelay"]
        ||readback["sourcePin"]["object"]!=flow["original"]["resource"]||readback["sourcePin"]["sha256"]!=obs["sourceSha256"]
        ||readback["sourcePin"]["namespace"]!=flow["original"]["namespace"]||readback["sourcePin"]["revision"]!=flow["original"]["revision"]
        ||readback["independentEvidenceRoot"]!=flow["original"]["evidenceRoot"]{
        return Err("E_BINDING: reappearance needs actual independently streamed opaque pigment under the selected original pin".into());
    }
    let actual=obs["reappearingPaint"].as_array().filter(|v|v.len()==probes.len()).ok_or("E_EVIDENCE: complete raw reappearance observations")?;
    let plane=product(&[width,height])?;
    let end=offset.checked_add(append).ok_or("E_CLOCK: actual reappearance window")?;
    let mut verified=Vec::new();
    for (probe,raw) in probes.iter().zip(actual){
        b.charge(48,0)?;
        let p=Check::read(probe,[width,height,total])?;
        if p.visible<offset||p.visible>=end{continue;}
        if raw["id"]!=p.id||count(&raw["hiddenFrame"])?!=p.hidden||count(&raw["frame"])?!=p.visible
            ||raw["originalPixel"]!=json!(p.source){
            return Err("E_BINDING: exact original reappearance probe provenance changed".into());
        }
        let source=rgba(&raw["visibleRgba"])?;
        let before=rgba(&raw["hiddenCompositeRgba"])?;
        if source[3]!=255||before[3]!=255||color_difference(before,source)<p.change{
            return Err("E_EVIDENCE: original reappearing pigment differs neither in visible opacity nor color".into());
        }
        let provenance=request["artworkReappearanceFrames"].as_array().filter(|v|v.len()==append)
            .ok_or("E_EVIDENCE: actual rendered reappearance records for the newly committed frame sequence")?;
        let frame=&provenance[p.visible-offset];
        if count(&frame["frame"])?!=p.visible{return Err("E_CLOCK: actual reappearance record belongs to another frame".into());}
        let witnesses=frame["reappearanceProbes"].as_array().filter(|v|v.len()<=64)
            .ok_or("E_EVIDENCE: bounded actual planar reveal evidence")?;
        b.charge(u64::try_from(witnesses.len())?*8,0)?;
        let mut found=witnesses.iter().filter(|v|v["pixelIndex"].as_u64()==Some(p.target as u64));
        let hit=found.next().ok_or("E_UNACCEPTED: nominated original material is not genuinely revealed at the produced pixel")?;
        if found.next().is_some()||hit["region"]!=p.region||hit["originalOccluder"]!=p.occluder||
            hit["completionWasGenerated"]!=true||finite(&hit["surfaceOpacity"])?!=1.||count(&hit["pigmentOperationCount"])?!=0||
            (channels==4&&finite(&hit["completionSample"][3])?!=1.){
            return Err("E_UNACCEPTED: target reveal is not the same opaque unpigmented inferred surface bound to the actual original occluder".into());
        }
        let local=skip.checked_add(p.visible-offset).filter(|f|*f<frames).ok_or("E_CLOCK: actual committed pigment sample")?;
        let mut out=[255u8;4];
        for ch in 0..channels{
            out[ch]=encoded_sample(finite(proposal.get((ch*frames+local)*plane+p.target)
                .ok_or("E_BINDING: actual output raster at nominated reappearance")?)?);
        }
        let error=(0..4).map(|k|out[k].abs_diff(source[k])).max().unwrap_or(0);
        if out[3]!=255||error>p.error{
            return Err("E_UNACCEPTED: the actually rendered inferred pigment disagrees with independently reopened original reappearance".into());
        }
        let mut result=json!({"id":p.id,"frame":p.visible,"pixelIndex":p.target,"region":p.region,
            "originalOccluder":p.occluder,"actualRgba":out,"maximumRgbaErrorObserved":error,
            "independentVisibleRgba":source,"maximumAllowedRgbaError":p.error,
            "unseenMaterialRecovered":false,"canonicalAuthorityCreated":false});
        if hit["temporalRestMaterial"]==true{
            let rest=hit["sourceCoordinate"].as_array().filter(|a|a.len()==2)
                .ok_or("E_BINDING: temporal paint must name its actual inverse original chart coordinate")?;
            let mut center=[0usize;2];
            for (axis,limit) in [width,height].into_iter().enumerate(){
                let coordinate=finite(&rest[axis])?;
                let pixel=coordinate.round();
                if pixel<0.||pixel>=limit as f64||(coordinate-pixel).abs()>1e-8{
                    return Err("E_EVIDENCE: opaque temporal witness is not on an independently enrolled original chart pixel".into());
                }
                center[axis]=pixel as usize;
            }
            result["temporalRestMaterial"]=json!(true);
            result["actualRestPixel"]=json!(center);
        }
        verified.push(result);
    }
    Ok(json!({"sourceSha256":obs["sourceSha256"],"witnessId":flow["id"],"observedPaintProbes":verified.len(),
        "verified":verified,"grantsUnseenAppearanceAuthority":false}))
}

#[cfg(test)]
mod tests{
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn only_actual_opaque_newly_exposed_output_pigment_can_match_the_reopened_original()->Result<()>{
        let c=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:10000,memory_bytes:1<<20,read_bytes:1<<10,
            output_bytes:1<<16,depth:32,branches:512},&c);
        let digest="f".repeat(64);
        let flow=json!({"id":"capture-link","frameDelay":{"numerator":1,"denominator":20},
            "original":{"mediaSha256":digest,"resource":"original:video","namespace":"original","revision":"exact",
                        "evidenceRoot":"capture-lineage"},
            "reappearingPaint":[{"id":"return-of-ink","region":"ink","originalOccluder":"hair","hiddenFrame":0,"frame":1,
                "pixelIndex":0,"originalPixel":[0,0],"maximumVisibleRgbaError":1,"minimumOriginalColorChange":30}]});
        let mut original=Original::read(&flow,[1,1,2],&mut b)?;
        original.visit(0,&image::RgbaImage::from_pixel(1,1,image::Rgba([255,0,0,255])),&mut b)?;
        original.visit(1,&image::RgbaImage::from_pixel(1,1,image::Rgba([0,255,0,255])),&mut b)?;
        let raw=original.finish()?;
        let mut request=json!({"originalReappearanceReadback":{
            "observation":{"witnessId":"capture-link","sourceSha256":digest,"completeOriginalPacketClockVerified":true,
                "frameDelay":flow["frameDelay"],"reappearingPaint":raw},"independentEvidenceRoot":"capture-lineage",
            "sourcePin":{"namespace":"original","revision":"exact","object":"original:video","sha256":digest}},
            "artworkReappearanceFrames":[{"frame":1,"reappearanceProbes":[{"region":"ink","originalOccluder":"hair","pixelIndex":0,
                "completionWasGenerated":true,"completionSample":[-1.,1.,-1.,1.],"surfaceOpacity":1.,"pigmentOperationCount":0}]}]});
        let proposal=json!([-1.,1.,-1.,1.]);
        let samples=proposal.as_array().unwrap();
        let actual=observe(Some(&flow),&request,samples,[4,1,1,1],[1,0,1,2],&mut b)?;
        assert_eq!(actual["observedPaintProbes"],1);
        assert_eq!(actual["grantsUnseenAppearanceAuthority"],false);
        // Even a non-temporal-rest probe verifies independently reopened
        // visible pigment. It has no evidence of an original rest pixel.
        assert_eq!(actual["verified"][0]["independentVisibleRgba"],json!([0,255,0,255]));
        assert!(actual["verified"][0]["actualRestPixel"].is_null());
        request["artworkReappearanceFrames"][0]["reappearanceProbes"][0]["temporalRestMaterial"]=json!(true);
        request["artworkReappearanceFrames"][0]["reappearanceProbes"][0]["sourceCoordinate"]=json!([0.,0.]);
        let observed=observe(Some(&flow),&request,samples,[4,1,1,1],[1,0,1,2],&mut b)?;
        assert_eq!(observed["verified"][0]["independentVisibleRgba"],json!([0,255,0,255]));
        assert_eq!(observed["verified"][0]["actualRestPixel"],json!([0,0]));
        request["artworkReappearanceFrames"][0]["reappearanceProbes"][0]["sourceCoordinate"]=json!([0.25,0.]);
        assert!(observe(Some(&flow),&request,samples,[4,1,1,1],[1,0,1,2],&mut b).is_err());
        request["artworkReappearanceFrames"][0]["reappearanceProbes"][0]["sourceCoordinate"]=json!([0.,0.]);
        let wrong=json!([1.,-1.,-1.,1.]);
        assert!(observe(Some(&flow),&request,wrong.as_array().unwrap(),[4,1,1,1],[1,0,1,2],&mut b).is_err());
        request["artworkReappearanceFrames"][0]["reappearanceProbes"][0]["originalOccluder"]=json!("wrong layer");
        assert!(observe(Some(&flow),&request,samples,[4,1,1,1],[1,0,1,2],&mut b).is_err());
        Ok(())
    }
}
