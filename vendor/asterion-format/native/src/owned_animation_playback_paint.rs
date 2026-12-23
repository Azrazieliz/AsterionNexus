//! Observable conventional playback evidence for one or more independently
//! calibrated original artwork texels, each with two distinguishable phases.
//! Inputs contain raw held-out measurements and accepted native output,
//! never pixels used to condition the renderer.
use super::{count,Budget,Result,Value};
use serde_json::json;

struct Probe<'a>{
    id:&'a str, frame:usize, pixel:usize, original:[u8;4], native:[u8;4], limit:u8,
    original_pixel:Option<[usize;2]>, without_target:Option<[u8;4]>,
    rest_projection:Option<&'a Value>, readback:Option<[u8;4]>,
}
struct PaintPair<'a>{
    source:&'a str, witness:&'a str, region:&'a str, rest:[usize;2],
    original_track:Option<u64>, canvas:(u32,u32), probes:[Probe<'a>;2], difference:u8,
}

fn label(value:&Value)->Result<&str>{
    Ok(value.as_str().filter(|s|!s.is_empty()&&s.len()<=512)
        .ok_or("E_BINDING: exact scoped playback paint identity")?)
}
fn byte(value:&Value)->Result<u8>{Ok(u8::try_from(count(value)?)?)}
fn rgba(value:&Value)->Result<[u8;4]>{
    let p=value.as_array().filter(|v|v.len()==4).ok_or("E_EVIDENCE: exact opaque conventional artwork probe RGBA")?;
    Ok([byte(&p[0])?,byte(&p[1])?,byte(&p[2])?,byte(&p[3])?])
}
fn delta(a:[u8;4],b:[u8;4])->u8{
    a.into_iter().zip(b).map(|(a,b)|a.abs_diff(b)).max().unwrap_or(0)
}

impl<'a> PaintPair<'a>{
    fn read(value:&'a Value,canvas:(u32,u32),frames:usize,b:&mut Budget<'_>)->Result<Self>{
        b.charge(512,0)?;
        if value["schema"]!="asterion.native-playback-temporal-paint/1"{
            return Err("E_BINDING: explicit native-to-conventional paint observation".into());
        }
        let source=label(&value["independentSourceSha256"])?;
        if source.len()!=64||!source.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f')){
            return Err("E_BINDING: exact held-out original paint source".into());
        }
        let original_track=match &value["decodedOriginalTrack"]{
            Value::Null=>None,
            track=>Some(track.as_u64().ok_or("E_BINDING: exact decoded original paint track")?),
        };
        let region=label(&value["materialRegion"])?;
        let witness=label(&value["witnessId"])?;
        let xy=value["restPixel"].as_array().filter(|v|v.len()==2).ok_or("E_EVIDENCE: exact material point")?;
        let rest=[count(&xy[0])?,count(&xy[1])?];
        if rest[0]>=canvas.0 as usize||rest[1]>=canvas.1 as usize{
            return Err("E_BINDING: observed material point is outside the original chart".into());
        }
        let pixels=(canvas.0 as usize).checked_mul(canvas.1 as usize).ok_or("E_LIMIT: paint observation raster extent")?;
        let probe=|row:&'a Value|->Result<Probe<'a>>{
            let frame=count(&row["frame"])?;
            let pixel=count(&row["pixelIndex"])?;
            let limit=byte(&row["maximumAllowedRgbaError"])?;
            let original=rgba(&row["independentVisibleRgba"])?;
            let native=rgba(&row["actualRgba"])?;
            let without_target=row.get("withoutTargetPigmentRgba").map(rgba).transpose()?;
            let coordinate_binding=if let Some(without)=without_target{
                // Native vector compositing proves a causal pigment
                // contribution, not the signed rest coordinate itself.
                row["calibratedRestPixel"]==json!(rest)&&without[3]==native[3]
            }else{row["temporalRestMaterial"]==true&&row["actualRestPixel"]==json!(rest)};
            if frame>=frames||pixel>=pixels||limit>32||!coordinate_binding||row["region"]!=region
                ||original[3]!=255||native[3]!=255||delta(original,native)>limit{
                return Err("E_EVIDENCE: actual independently observed opaque material must match the accepted native appearance".into());
            }
            let original_pixel=match &row["actualOriginalPixel"]{
                Value::Null=>None,
                coordinate=>{
                    let xy=coordinate.as_array().filter(|v|v.len()==2).ok_or("E_EVIDENCE: exact decoded original paint coordinate")?;
                    let p=[count(&xy[0])?,count(&xy[1])?];
                    if p[0]>=canvas.0 as usize||p[1]>=canvas.1 as usize{
                        return Err("E_BINDING: decoded original paint coordinate outside admitted extent".into());
                    }
                    Some(p)
                }
            };
            let rest_projection=row.get("restFillProjection").filter(|v|!v.is_null());
            if let Some(projection)=rest_projection{
                let [x,y]=[pixel%canvas.0 as usize,pixel/canvas.0 as usize];
                let support=&projection["restFillSupport"];
                let visible=byte(&support["visibleOriginalWeightByte"])?;
                let rest_verified=if visible==255{
                    support["isolatedIntrinsicWeightByte"].is_null()&&support["auxiliaryGeometricInteriorByte"].is_null()
                }else{
                    visible!=0&&byte(&support["isolatedIntrinsicWeightByte"])?==visible
                        &&byte(&support["auxiliaryGeometricInteriorByte"])?==255
                };
                if !rest_verified{
                    return Err("E_EVIDENCE: vector playback lacks measured intrinsic rest-fill support".into());
                }
                let projected=projection["projectedCenterPx"].as_array().filter(|v|v.len()==2)
                    .ok_or("E_EVIDENCE: exact derived vector material point")?;
                if without_target.is_none()||projection["schema"]!="asterion.native-vector-rest-fill-projection/1"
                    ||projection["restPixel"]!=json!(rest)||projection["targetPixel"]!=json!([x,y])
                    ||projection["restFillFullyObserved"]!=true
                    ||!projection["sourceFill"]["layer"].is_string()
                    ||!matches!(projection["sourceFill"]["collection"].as_str(),Some("regions"|"paths"))
                    ||projection["sourceFill"]["index"].as_u64().is_none()
                    ||byte(&projection["observedSourceFillWeightByte"])?==0
                    ||projected.iter().zip([x,y]).any(|(v,k)|v.as_f64()
                        .is_none_or(|v|!(v>k as f64&&v<(k+1)as f64))){
                    return Err("E_EVIDENCE: vector playback lost its native observed rest-to-target fill projection".into());
                }
            }
            Ok(Probe{id:label(&row["id"])?,frame,pixel,original,native,limit,original_pixel,without_target,
                rest_projection,readback:None})
        };
        let probes=[probe(&value["earlier"])?,probe(&value["later"])?];
        let targeted=probes[0].without_target.is_some()||probes[1].without_target.is_some();
        if targeted&&(probes.iter().any(|p|p.without_target.is_none()||p.original_pixel.is_none())
            ||!probes.iter().any(|p|p.without_target.is_some_and(|without|without!=p.native))){
            return Err("E_EVIDENCE: vector playback requires actual signed target pigment contribution in its observed phases".into());
        }
        match (probes[0].rest_projection,probes[1].rest_projection){
            (None,None)=>{},
            (Some(a),Some(z)) if a["sourceFill"]==z["sourceFill"]=>{},
            _=>return Err("E_EVIDENCE: both vector phases must identify the same measured original fill".into()),
        }
        let difference=delta(probes[0].original,probes[1].original);
        let minimum=byte(&value["minimumOriginalColorChange"])?;
        if probes[0].id==probes[1].id||probes[0].frame>=probes[1].frame||difference<minimum
            ||u16::from(minimum)<=u16::from(probes[0].limit)+u16::from(probes[1].limit){
            return Err("E_EVIDENCE: conventional playback needs two distinct visible phases with independently distinguishable paint".into());
        }
        Ok(Self{source,witness,region,rest,original_track,canvas,probes,difference})
    }

    pub(super) fn wants(&self,index:usize)->bool{self.probes.iter().any(|p|p.frame==index)}

    pub(super) fn visit(&mut self,index:usize,raster:&image::RgbaImage,b:&mut Budget<'_>)->Result<()>{
        let Some(probe)=self.probes.iter_mut().find(|p|p.frame==index) else{return Ok(());};
        b.charge(80,0)?;
        if raster.dimensions()!=self.canvas||probe.readback.is_some(){
            return Err("E_EXPORT: exact nonrepeated conventional paint raster".into());
        }
        let width=self.canvas.0 as usize;
        let pixel=raster.get_pixel(u32::try_from(probe.pixel%width)?,u32::try_from(probe.pixel/width)?).0;
        if pixel!=probe.native||delta(pixel,probe.original)>probe.limit{
            return Err("E_UNACCEPTED: conventional playback changes independently observed artwork paint".into());
        }
        probe.readback=Some(pixel);
        Ok(())
    }

    pub(super) fn finish(&self,proof:&str,b:&mut Budget<'_>)->Result<Value>{
        b.charge(512,0)?;
        let first=self.probes[0].readback.ok_or("E_EXPORT: earlier observed pigment missing from conventional playback")?;
        let last=self.probes[1].readback.ok_or("E_EXPORT: later observed pigment missing from conventional playback")?;
        let measured=delta(first,last);
        if measured==0{return Err("E_UNACCEPTED: the two separately observed phases collapse into one playback pigment".into());}
        let rows=self.probes.iter().map(|p|json!({"id":p.id,"frame":p.frame,"pixelIndex":p.pixel,
            "actualOriginalPixel":p.original_pixel,"withoutTargetPigmentRgba":p.without_target,
            "restFillProjection":p.rest_projection,
            "reopenedRgba":p.readback,"maximumRgbaErrorObserved":p.readback.map(|v|delta(v,p.original))})).collect::<Vec<_>>();
        Ok(json!({"schema":"asterion.native-conventional-playback-paint-observation/1","witnessId":self.witness,
            "independentSourceSha256":self.source,"decodedOriginalTrack":self.original_track,
            "materialRegion":self.region,"restPixel":self.rest,
            "originalColorChange":self.difference,"reopenedColorChange":measured,"actualPaintProbes":rows,
            "proof":proof,"unseenMaterialRecovered":false,"canonicalAuthorityCreated":false}))
    }
}

// Preserve the single-pair wire receipt for existing signed constructions.
// The cohort form is a conjunctive roster, not a choice among witnesses.
struct RevealedPixel<'a>{
    id:&'a str,region:&'a str,occluder:&'a str,frame:usize,pixel:usize,original:[u8;4],native:[u8;4],limit:u8,
    reopened:Option<[u8;4]>,
}
struct RevealedPaint<'a>{source:&'a str,witness:&'a str,canvas:(u32,u32),pixels:Vec<RevealedPixel<'a>>}
impl<'a> RevealedPaint<'a>{
    fn rows(value:&Value)->Result<&[Value]>{
        value["probes"].as_array().filter(|v|!v.is_empty()&&v.len()<=64).map(Vec::as_slice)
            .ok_or_else(||"E_LIMIT: exact original reappearance playback roster".into())
    }
    fn read(value:&'a Value,canvas:(u32,u32),frames:usize,b:&mut Budget<'_>)->Result<Self>{
        if value["schema"]!="asterion.native-playback-original-reappearances/1"{
            return Err("E_TYPE: actual original reappearance playback observation".into());
        }
        let source=label(&value["independentSourceSha256"])?;let witness=label(&value["witnessId"])?;
        if source.len()!=64||!source.bytes().all(|v|v.is_ascii_digit()||matches!(v,b'a'..=b'f')){
            return Err("E_BINDING: exact independently observed reappearance original".into());
        }
        let rows=Self::rows(value)?;
        let extent=(canvas.0 as usize).checked_mul(canvas.1 as usize).ok_or("E_LIMIT: exact reappearance canvas")?;
        let mut pixels=Vec::new();pixels.try_reserve_exact(rows.len())?;
        let mut ids=std::collections::BTreeSet::new();let mut positions=std::collections::BTreeSet::new();
        for row in rows{
            b.charge(96,0)?;
            let id=label(&row["id"])?;let region=label(&row["region"])?;let occluder=label(&row["originalOccluder"])?;
            let frame=count(&row["frame"])?;let pixel=count(&row["pixelIndex"])?;
            let original=rgba(&row["independentVisibleRgba"])?;let native=rgba(&row["actualRgba"])?;
            let limit=byte(&row["maximumAllowedRgbaError"])?;
            if frame>=frames||pixel>=extent||!ids.insert(id)||!positions.insert((frame,pixel))||
                region==occluder||original[3]!=255||native[3]!=255||limit>32||delta(original,native)>limit||
                row["unseenMaterialRecovered"]!=false||row["canonicalAuthorityCreated"]!=false{
                return Err("E_EVIDENCE: reappearance playback needs the actual committed opaque pixel and independently accepted original".into());
            }
            pixels.push(RevealedPixel{id,region,occluder,frame,pixel,original,native,limit,reopened:None});
        }
        Ok(Self{source,witness,canvas,pixels})
    }
    fn wants(&self,index:usize)->bool{self.pixels.iter().any(|p|p.frame==index)}
    fn visit(&mut self,index:usize,raster:&image::RgbaImage,b:&mut Budget<'_>)->Result<()>{
        b.charge(self.pixels.len()as u64,0)?;
        let width=self.canvas.0 as usize;
        for row in self.pixels.iter_mut().filter(|p|p.frame==index){
            b.charge(80,0)?;
            if raster.dimensions()!=self.canvas||row.reopened.is_some(){
                return Err("E_EXPORT: exact non-repeated conventional reappearance raster".into());
            }
            let actual=raster.get_pixel(u32::try_from(row.pixel%width)?,u32::try_from(row.pixel/width)?).0;
            if actual!=row.native||delta(actual,row.original)>row.limit{
                return Err("E_UNACCEPTED: conventional playback did not preserve the independently accepted original reappearance".into());
            }
            row.reopened=Some(actual);
        }
        Ok(())
    }
    fn finish(&self,proof:&str,b:&mut Budget<'_>)->Result<Value>{
        let mut actual=Vec::new();actual.try_reserve_exact(self.pixels.len())?;
        for p in &self.pixels{
            b.charge(160,0)?;
            let rgba=p.reopened.ok_or("E_EXPORT: an enrolled original reappearance was not observed in the conventional timeline")?;
            actual.push(json!({"id":p.id,"frame":p.frame,"pixelIndex":p.pixel,"region":p.region,
                "originalOccluder":p.occluder,"reopenedRgba":rgba,"maximumRgbaErrorObserved":delta(rgba,p.original)}));
        }
        Ok(json!({"schema":"asterion.native-conventional-original-reappearance-observation/1",
            "witnessId":self.witness,"independentSourceSha256":self.source,"actualPaintProbes":actual,"proof":proof,
            "unseenMaterialRecovered":false,"canonicalAuthorityCreated":false}))
    }
}
pub(super) struct PlaybackPaint<'a>{pairs:Vec<PaintPair<'a>>,cohort:bool,revealed:Option<RevealedPaint<'a>>}
impl<'a> PlaybackPaint<'a>{
    pub(super) fn workspace(value:&Value)->Result<u64>{
        if value.is_null(){return Ok(0);}
        if value["schema"]=="asterion.native-playback-paint-envelope/1"{
            let temporal=&value["temporalPaint"];
            if temporal["schema"]=="asterion.native-playback-paint-envelope/1"{return Err("E_TYPE: nested playback paint envelope".into());}
            let sparse=(RevealedPaint::rows(&value["originalReappearances"])?.len()as u64)
                .checked_mul(8192).and_then(|v|v.checked_add(4096)).ok_or("E_LIMIT: independent playback reappearance workspace")?;
            return Self::workspace(temporal)?.checked_add(sparse).ok_or_else(||"E_LIMIT: combined playback paint workspace".into());
        }
        let count=if value["schema"]=="asterion.native-playback-temporal-paint-cohort/1"{
            value["witnesses"].as_array().filter(|v|!v.is_empty()&&v.len()<=64)
                .ok_or("E_LIMIT: bounded independent playback paint cohort")?.len()
        }else{1};
        (count as u64).checked_mul(8192).and_then(|v|v.checked_add(4096))
            .ok_or_else(||"E_LIMIT: playback paint cohort workspace".into())
    }
    pub(super) fn read(value:&'a Value,canvas:(u32,u32),frames:usize,b:&mut Budget<'_>)->Result<Option<Self>>{
        if value.is_null(){return Ok(None);}
        Self::workspace(value)?;
        if value["schema"]=="asterion.native-playback-paint-envelope/1"{
            let mut observer=Self::read(&value["temporalPaint"],canvas,frames,b)?
                .unwrap_or_else(||Self{pairs:Vec::new(),cohort:false,revealed:None});
            observer.revealed=Some(RevealedPaint::read(&value["originalReappearances"],canvas,frames,b)?);
            return Ok(Some(observer));
        }
        let cohort=value["schema"]=="asterion.native-playback-temporal-paint-cohort/1";
        let rows=if cohort{value["witnesses"].as_array().ok_or("E_TYPE: actual paint cohort")?.as_slice()}
            else{std::slice::from_ref(value)};
        let mut pairs=Vec::new();pairs.try_reserve_exact(rows.len())?;
        let mut ids=std::collections::BTreeSet::new();
        let mut identities=std::collections::BTreeSet::new();
        for row in rows{
            b.charge(2048,0)?;
            let pair=PaintPair::read(row,canvas,frames,b)?;
            if !ids.insert(pair.witness){
                return Err("E_EVIDENCE: duplicate original playback paint witness ID".into());
            }
            if cohort{
                // Track selection is taken from the actual original decoder, not
                // the optional enrollment hint. Thus automatic and explicit
                // selection of the same stream give the same physical address.
                if row.get("decodedOriginalTrack").is_none(){
                    return Err("E_BINDING: cohort requires the resolved original paint track".into());
                }
                let [early,late]=&pair.probes;
                // A scoped vector cohort must bind the same observed
                // source fill in both phases. Single legacy pairs and
                // non-targeted temporal raster cohorts keep their contract.
                if (early.without_target.is_some()||late.without_target.is_some())
                    &&(early.rest_projection.is_none()||late.rest_projection.is_none()){
                    return Err("E_EVIDENCE: vector playback cohort requires both measured rest-fill projections".into());
                }
                let identity=(pair.source,pair.original_track,
                    (early.frame,early.original_pixel.ok_or("E_EVIDENCE: cohort requires the earlier physical original pixel")?),
                    (late.frame,late.original_pixel.ok_or("E_EVIDENCE: cohort requires the later physical original pixel")?));
                if !identities.insert(identity){
                    return Err("E_EVIDENCE: duplicate or renamed physical original playback paint calibration".into());
                }
            }
            pairs.push(pair);
        }
        Ok(Some(Self{pairs,cohort,revealed:None}))
    }
    pub(super) fn wants(&self,index:usize)->bool{
        self.pairs.iter().any(|pair|pair.wants(index))||self.revealed.as_ref().is_some_and(|paint|paint.wants(index))
    }
    pub(super) fn visit(&mut self,index:usize,raster:&image::RgbaImage,b:&mut Budget<'_>)->Result<()>{
        b.charge(self.pairs.len()as u64+1,0)?;
        for pair in &mut self.pairs{pair.visit(index,raster,b)?;}
        if let Some(revealed)=&mut self.revealed{revealed.visit(index,raster,b)?;}
        Ok(())
    }
    pub(super) fn finish(&self,proof:&str,b:&mut Budget<'_>)->Result<Value>{
        let mut result=if self.pairs.is_empty(){json!({})}else{self.finish_temporal(proof,b)?};
        if let Some(revealed)=&self.revealed{result["originalReappearances"]=revealed.finish(proof,b)?;}
        Ok(result)
    }
    fn finish_temporal(&self,proof:&str,b:&mut Budget<'_>)->Result<Value>{
        if !self.cohort{return self.pairs[0].finish(proof,b);}
        let mut witnesses=Vec::new();witnesses.try_reserve_exact(self.pairs.len())?;
        for pair in &self.pairs{witnesses.push(pair.finish(proof,b)?);}
        Ok(json!({"schema":"asterion.native-conventional-playback-paint-cohort-observation/1",
            "witnesses":witnesses,"proof":proof,"unseenMaterialRecovered":false,"canonicalAuthorityCreated":false}))
    }
}

#[cfg(test)]
mod future_playback_paint{
    use super::*;
    use std::sync::atomic::AtomicBool;

    #[test]
    fn every_independently_calibrated_paint_pair_must_reopen_in_the_same_playback()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<20,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:16<<20,depth:32,branches:512},&cancel);
        let row=|id:&str,region:&str,frame:usize,pixel:usize,color:[u8;4]|json!({
            "id":id,"frame":frame,"pixelIndex":pixel,"actualOriginalPixel":[pixel,0],
            "independentVisibleRgba":color,"actualRgba":color,
            "temporalRestMaterial":true,"maximumAllowedRgbaError":0,"region":region,"actualRestPixel":[pixel,0]});
        let pair=|id:&str,region:&str,pixel:usize,a:[u8;4],z:[u8;4]|json!({
            "schema":"asterion.native-playback-temporal-paint/1","witnessId":id,"materialRegion":region,
            "restPixel":[pixel,0],"minimumOriginalColorChange":64,"independentSourceSha256":"a".repeat(64),
            "decodedOriginalTrack":1,
            "earlier":row("early",region,0,pixel,a),"later":row("late",region,1,pixel,z)});
        let red=[255,0,0,255];let green=[0,255,0,255];let blue=[0,0,255,255];let white=[255,255,255,255];
        let first=pair("first","ink-a",0,red,green);let second=pair("second","ink-b",1,blue,white);
        let mut manifest=json!({"schema":"asterion.native-playback-temporal-paint-cohort/1","witnesses":[first,second]});
        let mut paint=PlaybackPaint::read(&manifest,(2,1),2,&mut b)?.unwrap();
        let mut early=image::RgbaImage::from_pixel(2,1,image::Rgba(red));early.put_pixel(1,0,image::Rgba(blue));
        let mut late=image::RgbaImage::from_pixel(2,1,image::Rgba(green));late.put_pixel(1,0,image::Rgba(white));
        paint.visit(0,&early,&mut b)?;
        assert!(paint.finish("actual cohort",&mut b).is_err());
        paint.visit(1,&late,&mut b)?;
        let receipt=paint.finish("actual cohort",&mut b)?;
        assert_eq!(receipt["witnesses"][0]["actualPaintProbes"][1]["reopenedRgba"],json!(green));
        assert_eq!(receipt["witnesses"][1]["actualPaintProbes"][1]["reopenedRgba"],json!(white));
        let mut corrupt=PlaybackPaint::read(&manifest,(2,1),2,&mut b)?.unwrap();
        corrupt.visit(0,&early,&mut b)?;
        late.put_pixel(1,0,image::Rgba(blue));
        assert!(corrupt.visit(1,&late,&mut b).is_err());
        manifest["witnesses"][1]=manifest["witnesses"][0].clone();
        let alias=&mut manifest["witnesses"][1];
        alias["witnessId"]=json!("renamed");
        alias["materialRegion"]=json!("ink-b");
        alias["restPixel"]=json!([1,0]);
        for phase in ["earlier","later"]{
            alias[phase]["region"]=json!("ink-b");
            alias[phase]["actualRestPixel"]=json!([1,0]);
            alias[phase]["pixelIndex"]=json!(1);
        }
        assert!(PlaybackPaint::read(&manifest,(2,1),2,&mut b).is_err());
        manifest["witnesses"][1]["decodedOriginalTrack"]=json!(2);
        assert!(PlaybackPaint::read(&manifest,(2,1),2,&mut b).is_ok());
        manifest["witnesses"][1]["later"].as_object_mut().unwrap().remove("actualOriginalPixel");
        assert!(PlaybackPaint::read(&manifest,(2,1),2,&mut b).is_err());
        Ok(())
    }

    #[test]
    fn observed_playback_requires_actual_changing_pixels_from_both_bound_rasters()->Result<()>{
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:1<<20,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:16<<20,depth:32,branches:512},&cancel);
        let red=[255,0,0,255]; let green=[0,255,0,255];
        let row=|id,index,pixel,color|json!({"id":id,"frame":index,"pixelIndex":pixel,
            "independentVisibleRgba":color,"actualRgba":color,"temporalRestMaterial":true,
            "maximumAllowedRgbaError":1,"region":"foreground","actualRestPixel":[0,0]});
        let witness=json!({"schema":"asterion.native-playback-temporal-paint/1","independentSourceSha256":"a".repeat(64),
            "witnessId":"capture","materialRegion":"foreground","restPixel":[0,0],"minimumOriginalColorChange":64,
            "earlier":row("early",3,0,red),"later":row("late",7,1,green)});
        let mut verifier=PlaybackPaint::read(&witness,(2,1),10,&mut b)?.unwrap();
        let early=image::RgbaImage::from_pixel(2,1,image::Rgba(red));
        verifier.visit(3,&early,&mut b)?;
        assert!(verifier.finish("exact mock bytes", &mut b).is_err());
        assert!(verifier.visit(7,&early,&mut b).is_err());
        let mut late=early.clone();late.put_pixel(1,0,image::Rgba(green));
        verifier.visit(7,&late,&mut b)?;
        assert_eq!(verifier.finish("future bounded decoded rasters", &mut b)?["reopenedColorChange"],255);
        let mut targeted=witness.clone();
        targeted["decodedOriginalTrack"]=json!(1);
        for phase in ["earlier","later"]{
            let row=targeted[phase].as_object_mut().unwrap();
            row.remove("temporalRestMaterial");
            row.remove("actualRestPixel");
            row.insert("calibratedRestPixel".into(),json!([0,0]));
            row.insert("actualOriginalPixel".into(),json!([0,0]));
            row.insert("withoutTargetPigmentRgba".into(),json!(red));
        }
        let mut vector=PlaybackPaint::read(&targeted,(2,1),10,&mut b)?.unwrap();
        vector.visit(3,&early,&mut b)?;
        vector.visit(7,&late,&mut b)?;
        let proof=vector.finish("future selected-cause playback", &mut b)?;
        assert_eq!(proof["actualPaintProbes"][1]["withoutTargetPigmentRgba"],json!(red));
        let mut cohort=json!({"schema":"asterion.native-playback-temporal-paint-cohort/1","witnesses":[targeted.clone()]});
        assert!(matches!(PlaybackPaint::read(&cohort,(2,1),10,&mut b),
            Err(error) if error.to_string().contains("both measured rest-fill projections")));
        for (phase,x) in [("earlier",0),("later",1)]{
            cohort["witnesses"][0][phase]["restFillProjection"]=json!({
                "schema":"asterion.native-vector-rest-fill-projection/1","restPixel":[0,0],"targetPixel":[x,0],
                "sourceFill":{"layer":"retained","collection":"regions","index":0},"restFillFullyObserved":true,
                "observedSourceFillWeightByte":255,"projectedCenterPx":[x as f64+0.5,0.5],
                "restFillSupport":{"visibleOriginalWeightByte":255}});
        }
        assert!(PlaybackPaint::read(&cohort,(2,1),10,&mut b).is_ok());
        cohort["witnesses"][0]["later"].as_object_mut().unwrap().remove("restFillProjection");
        assert!(PlaybackPaint::read(&cohort,(2,1),10,&mut b).is_err());
        targeted["later"]["withoutTargetPigmentRgba"]=json!(green);
        assert!(PlaybackPaint::read(&targeted,(2,1),10,&mut b).is_err());
        Ok(())
    }
}
