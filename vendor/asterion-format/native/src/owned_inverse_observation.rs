//! Exact original-resolution observations, calibrated noise, and disjoint evidence.
//! Multiple nonoverlapping windows of one original share one camera/exposure
//! and one fit or held-out identity. A window is never a resized observation.
use super::{count,finite,positive,real,reserve,Budget,Evaluation,Policy,Result};
use serde::{Deserialize,Serialize};
use serde_json::{json,Value};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

fn triple(value:&Value)->Result<[f64;3]>{let row=value.as_array().filter(|v|v.len()==3).ok_or("E_TYPE: actual sensor channel extent")?;Ok([real(&row[0])?,real(&row[1])?,real(&row[2])?])}
fn linear(value:f64,encoding:&str)->Result<f64>{if !(0. ..=1.).contains(&value){return Err("E_TYPE: original decoded image code domain".into());}
    match encoding{"linear"=>Ok(value),"sRGB"=>Ok(if value<=0.04045{value/12.92}else{libm::pow((value+0.055)/1.055,2.4)}),_=>Err("E_UNSUPPORTED: uncalibrated source transfer function".into())}}

pub(super) fn windows(view:&Value)->Result<&[Value]>{
    if let Some(value)=view.get("windows"){
        value.as_array().filter(|rows|!rows.is_empty()).map(Vec::as_slice).ok_or_else(||"E_EVIDENCE: actual nonempty original sensor window selection".into())
    }else{Ok(std::slice::from_ref(view))}
}
fn pair(value:&Value)->Result<[usize;2]>{
    let row=value.as_array().filter(|v|v.len()==2).ok_or("E_TYPE: exact oriented image pair")?;
    Ok([count(&row[0])?,count(&row[1])?])
}
fn shape(window:&Value)->Result<[usize;2]>{
    let row=window["pixels"]["shape"].as_array().filter(|v|v.len()==4&&v[0]==1&&v[1]==3)
        .ok_or("E_TYPE: original RGB NCHW observation")?;
    let size=[count(&row[3])?,count(&row[2])?];
    if size.contains(&0){return Err("E_TYPE: positive original sensor window extent".into());}Ok(size)
}
pub(super) fn full_extent(view:&Value)->Result<[usize;2]>{
    if view.get("windows").is_some(){pair(&view["fullExtent"])}else{shape(view)}
}
#[derive(Clone,Copy)]
pub(super) struct Window{pub x:usize,pub y:usize,pub w:usize,pub h:usize}
impl Window{
    fn end_x(self)->Result<usize>{self.x.checked_add(self.w).ok_or_else(||"E_LIMIT: sensor window x".into())}
    fn end_y(self)->Result<usize>{self.y.checked_add(self.h).ok_or_else(||"E_LIMIT: sensor window y".into())}
    fn overlaps(self,z:Self)->Result<bool>{Ok(self.x<z.end_x()?&&z.x<self.end_x()?&&self.y<z.end_y()?&&z.y<self.end_y()?)}
    fn pixels(self)->Result<usize>{self.w.checked_mul(self.h).ok_or_else(||"E_LIMIT: actual sensor window samples".into())}
}
pub(super) fn rectangle(view:&Value,window:&Value)->Result<Window>{
    let [w,h]=shape(window)?;let [x,y]=if view.get("windows").is_some(){pair(&window["origin"])?}else{[0,0]};
    let rect=Window{x,y,w,h};let [width,height]=full_extent(view)?;
    if rect.end_x()?>width||rect.end_y()?>height{return Err("E_SCOPE: original sensor window outside the full oriented source".into());}Ok(rect)
}
fn code(window:&Value,value:&Value)->Result<f64>{
    match window["pixels"].get("sampleFormat").and_then(Value::as_str){
        Some("uint16-expanded-rgb")=>Ok(f64::from(u16::try_from(value.as_u64().ok_or("E_TYPE: exact original unsigned source sample")?)?)/65535.),
        None=>{let v=real(value)?;if !(-1. ..=1.).contains(&v){return Err("E_TYPE: actual decoded signed source code value".into());}Ok((v+1.)*0.5)},
        _=>Err("E_TYPE: actual original sensor sample format".into())
    }
}
pub(super) fn admit<'a>(program:&Value,value:&'a Value,b:&mut Budget,c:&AtomicBool)->Result<&'a [Value]>{
    let rows=value.as_array().filter(|v|v.len()>=2&&v.len()<=program["policy"]["maximumViews"].as_u64().unwrap_or(0)as usize).ok_or("E_EVIDENCE: actual fit and held-out source observations")?;
    let maximum=count(&program["policy"]["maximumMeasurements"])?;let maximum_pixels=count(&program["policy"]["maximumObservationPixels"])?;
    reserve(b,rows.len(),512)?;let mut sources=BTreeSet::new();let mut fit=0;let mut held_out=0;let mut measurements=0usize;
    let calibration=&program["calibration"];if calibration["schema"]!="asterion.radiometric-calibration/1"||calibration["evidence"].as_array().is_none_or(|v|v.is_empty()){
        return Err("E_EVIDENCE: actual owned acquired radiometric calibration".into());}
    let _=positive(&calibration["minimumVariance"])?;let low=real(&calibration["clippedLow"])?;let high=real(&calibration["clippedHigh"])?;
    if !(0. ..1.).contains(&low)||high>1.||high<=low{return Err("E_TYPE: calibrated sensor clipping interval".into());}
    for field in ["blackOffset","readNoiseVariance","shotNoiseCoefficient"]{let channel=triple(&calibration[field])?;
        if field!="blackOffset"&&channel.iter().any(|v|*v<0.){return Err("E_TYPE: nonnegative actual noise law".into());}}
    let matrix=calibration["sensorToLinear"].as_array().filter(|v|v.len()==3).ok_or("E_TYPE: acquired sensor color transform")?;
    for row in matrix{let _=triple(row)?;}let _=linear(0.5,calibration["encoding"].as_str().ok_or("E_TYPE: source transfer function")?)?;
    let max_tile=pair(&program["transport"]["maximumExtent"])?;
    for observation in rows{
        b.charge(1,c)?;let hash=observation["sourceSha256"].as_str().filter(|v|v.len()==64&&v.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f'))).ok_or("E_TYPE: exact original source digest")?;
        if !sources.insert(hash){return Err("E_EVIDENCE: duplicate originals cannot cross or inflate the calibration partitions".into());}
        match observation["partition"].as_str(){Some("fit")=>fit+=1,Some("held-out")=>held_out+=1,_=>return Err("E_TYPE: preassigned actual evidence partition".into())}
        if observation["calibrationId"]!=calibration["id"]||observation["sourceBound"]!=true||observation["resampled"]!=false{
            return Err("E_EVIDENCE: inverse observations require exact decoded originals and their actual calibration binding".into());}
        let [width,height]=full_extent(observation)?;
        let area=width.checked_mul(height).filter(|n|*n>0).ok_or("E_LIMIT: original calibrated image extent")?;
        let native_windows=observation.get("windows").is_some();
        if native_windows{
            if program["transport"]["rasterWindowInput"].as_str().is_none()||area>count(&program["transport"]["maximumRasterPixels"])?{
                return Err("E_LIMIT: full calibrated sensor raster grant".into());}
            if observation["sourceMetadata"]["width"]!=json!(width)||observation["sourceMetadata"]["height"]!=json!(height)||
                observation["sourceMetadata"]["presentationOrientationApplied"]!=true{
                return Err("E_EVIDENCE: actual oriented original extent and source metadata".into());}
        }else if width>max_tile[0]||height>max_tile[1]{return Err("E_LIMIT: calibrated originals exceed the actual transport extent".into());}
        let windows=windows(observation)?;let rect_bytes=windows.len().checked_mul(std::mem::size_of::<Window>()).ok_or("E_LIMIT: sensor window descriptors")?;
        b.reserve(u64::try_from(rect_bytes)?)?;let mut rectangles:Vec<Window>=Vec::new();rectangles.try_reserve_exact(windows.len())?;
        let mut view_pixels=0usize;
        for window in windows{
            b.charge(1,c)?;
            let rect=rectangle(observation,window)?;
            if rect.w>max_tile[0]||rect.h>max_tile[1]{return Err("E_LIMIT: calibrated original window exceeds actual transport tile extent".into());}
            if native_windows&&(window["sourceSha256"]!=observation["sourceSha256"]||window["pixels"]["sampleFormat"]!="uint16-expanded-rgb"){
                return Err("E_EVIDENCE: exact original unsigned samples and source digest per sensor window".into());}
            for previous in &rectangles{b.charge(1,c)?;if rect.overlaps(*previous)?{return Err("E_EVIDENCE: original sensor windows must not count a sample twice".into());}}
            rectangles.push(rect);
            let pixels=rect.pixels()?;view_pixels=view_pixels.checked_add(pixels).filter(|n|*n<=maximum_pixels).ok_or("E_LIMIT: original calibrated selected pixels per view")?;
            let samples=pixels.checked_mul(3).ok_or("E_LIMIT: exact original RGB sample count")?;
            let values=window["pixels"]["values"].as_array().filter(|v|v.len()==samples).ok_or("E_TYPE: complete original sensor samples")?;
            let mask=window["mask"].as_array().filter(|v|v.len()==pixels).ok_or("E_TYPE: exact original observation mask")?;
            for value in mask{if value.as_bool().is_none(){return Err("E_TYPE: Boolean source observation mask".into());}}
            for value in values{b.charge(1,c)?;let _=code(window,value)?;}
            measurements=measurements.checked_add(values.len()).filter(|n|*n<=maximum).ok_or("E_LIMIT: total calibrated observations")?;
        }
        drop(rectangles);b.release(u64::try_from(rect_bytes)?);
    }
    if fit==0||held_out==0{return Err("E_EVIDENCE: source-disjoint calibration fit and held-out originals are both required".into());}Ok(rows)
}

#[derive(Clone,Default,Serialize,Deserialize)]
pub(super) struct ViewEvaluation{
    loss:f64,squared:f64,maximum:f64,monte_carlo:f64,measurements:u64,excluded:u64,
    location:Option<[usize;3]>,windows:usize
}
impl ViewEvaluation{
    pub(super) fn valid(&self)->bool{[self.loss,self.squared,self.maximum,self.monte_carlo].iter().all(|v|v.is_finite()&&*v>=0.)}
    pub(super) fn window_count(&self)->usize{self.windows}
}

pub(super) fn accumulate(program:&Value,observation:&Value,window:&Value,rendered:&Value,exposure:f64,p:&Policy,
    result:&mut Evaluation,view:&mut ViewEvaluation,b:&mut Budget,c:&AtomicBool)->Result<()>{
    if exposure<=0.||!exposure.is_finite(){return Err("E_TYPE: actual positive sensor exposure".into());}
    let calibration=&program["calibration"];let encoding=calibration["encoding"].as_str().ok_or("E_TYPE: calibrated original transfer")?;
    let matrix=[triple(&calibration["sensorToLinear"][0])?,triple(&calibration["sensorToLinear"][1])?,triple(&calibration["sensorToLinear"][2])?];
    let black=triple(&calibration["blackOffset"])?;let read=triple(&calibration["readNoiseVariance"])?;let shot=triple(&calibration["shotNoiseCoefficient"])?;
    let minimum=positive(&calibration["minimumVariance"])?;let low=real(&calibration["clippedLow"])?;let high=real(&calibration["clippedHigh"])?;
    let rect=rectangle(observation,window)?;let pixels=rect.pixels()?;
    let values=window["pixels"]["values"].as_array().ok_or("E_TYPE: original values")?;
    if rendered["radiance"]["shape"]!=window["pixels"]["shape"]||rendered["varianceOfMean"]["shape"]!=window["pixels"]["shape"]{
        return Err("E_TYPE: actual rendered and original sensor coordinate correspondence".into());}
    if observation.get("windows").is_some()&&(rendered["clock"]["sensorWindow"]["origin"]!=json!([rect.x,rect.y])||
        rendered["clock"]["sensorWindow"]["fullExtent"]!=json!(full_extent(observation)?)){
        return Err("E_INTEGRITY: rendered window must retain the original complete camera and global coordinates".into());}
    let predicted=rendered["radiance"]["values"].as_array().filter(|v|v.len()==values.len()).ok_or("E_TYPE: actual complete forward transport")?;
    let variances=rendered["varianceOfMean"]["values"].as_array().filter(|v|v.len()==values.len()).ok_or("E_TYPE: actual transport sample variance")?;
    let mask=window["mask"].as_array().ok_or("E_TYPE: original mask")?;
    for pixel in 0..pixels{for channel in 0..3{
        b.charge(32,c)?;let code=code(window,&values[channel*pixels+pixel])?;
        if mask[pixel]!=true||code<=low||code>=high{
            result.excluded=result.excluded.checked_add(1).ok_or("E_LIMIT: excluded observation count")?;
            view.excluded=view.excluded.checked_add(1).ok_or("E_LIMIT: excluded sensor samples per view")?;continue;}
        let observed=linear(code,encoding)?;let noise=finite(read[channel]+shot[channel]*(observed-black[channel]).max(0.)+minimum)?;
        let mut prediction=black[channel];let mut deviation=0.;for source in 0..3{let coefficient=matrix[channel][source]*exposure;
            prediction=finite(prediction+coefficient*real(&predicted[source*pixels+pixel])?)?;
            let variance=real(&variances[source*pixels+pixel])?;if variance<0.{return Err("E_NUMERIC: negative actual Monte Carlo variance".into());}
            // A conservative covariance bound without assuming independent channels.
            deviation=finite(deviation+coefficient.abs()*libm::sqrt(variance))?;
        }
        let residual=finite((prediction-observed)/libm::sqrt(noise))?;let absolute=residual.abs();
        let loss=if absolute<=p.huber{0.5*residual*residual}else{p.huber*(absolute-0.5*p.huber)};
        result.loss=finite(result.loss+loss)?;result.squared=finite(result.squared+residual*residual)?;result.maximum=result.maximum.max(absolute);
        view.loss=finite(view.loss+loss)?;view.squared=finite(view.squared+residual*residual)?;
        if view.location.is_none()||absolute>view.maximum{
            view.maximum=absolute;view.location=Some([rect.x+pixel%rect.w,rect.y+pixel/rect.w,channel]);
        }
        let mc=finite(deviation*deviation/noise)?;result.monte_carlo=result.monte_carlo.max(mc);view.monte_carlo=view.monte_carlo.max(mc);
        result.measurements=result.measurements.checked_add(1).ok_or("E_LIMIT: inverse measurement count")?;
        view.measurements=view.measurements.checked_add(1).ok_or("E_LIMIT: inverse measurements per view")?;
    }}
    view.windows=view.windows.checked_add(1).ok_or("E_LIMIT: evaluated original sensor window count")?;
    Ok(())
}
pub(super) fn finish_view(program:&Value,observation:&Value,result:&mut Evaluation,view:ViewEvaluation)->Result<()>{
    if view.windows!=windows(observation)?.len()||view.measurements<u64::try_from(count(&program["policy"]["minimumViewMeasurements"])?)?{
        return Err("E_EVIDENCE: actual view has insufficient complete unsaturated calibrated measurements".into());}
    let [x,y,channel]=view.location.ok_or("E_EVIDENCE: actual view lacks a usable measurement")?;
    result.views=result.views.checked_add(1).ok_or("E_LIMIT: inverse view count")?;
    result.per_view.push(json!({"sourceSha256":observation["sourceSha256"],"partition":observation["partition"],"measurements":view.measurements,
        "excludedMeasurements":view.excluded,"robustMeanLoss":view.loss/view.measurements as f64,
        "standardizedRms":libm::sqrt(view.squared/view.measurements as f64),"maximumMonteCarloVarianceRatio":view.monte_carlo,
        "maximumResidual":{"standardizedAbsolute":view.maximum,"x":x,"y":y,"channel":channel},
        "fullExtent":full_extent(observation)?,"windowCount":view.windows,
        "scope":"actual unresampled, selected, opaque and unsaturated original samples in global sensor coordinates"}));Ok(())
}


#[cfg(test)]
mod future_tests{
    use super::*;
    fn program()->Value{
        json!({"policy":{"maximumViews":4,"maximumMeasurements":48,"maximumObservationPixels":8},
            "calibration":{"schema":"asterion.radiometric-calibration/1","id":"calibration","evidence":["measured"],
                "minimumVariance":0.00001,"clippedLow":0.0,"clippedHigh":1.0,"encoding":"sRGB",
                "blackOffset":[0.0,0.0,0.0],"readNoiseVariance":[0.001,0.001,0.001],
                "shotNoiseCoefficient":[0.01,0.01,0.01],"sensorToLinear":[[1,0,0],[0,1,0],[0,0,1]]},
            "transport":{"maximumExtent":[2,1],"rasterWindowInput":"sensorWindow","maximumRasterPixels":32}})
    }
    fn view(hash:&str,partition:&str)->Value{
        let window=|x:usize|json!({"origin":[x,2],"sourceSha256":hash,
            "pixels":{"sampleFormat":"uint16-expanded-rgb","shape":[1,3,1,2],"values":[2000,3000,4000,5000,6000,7000]},
            "mask":[true,true]});
        json!({"sourceSha256":hash,"partition":partition,"calibrationId":"calibration","sourceBound":true,"resampled":false,
            "fullExtent":[8,4],"sourceMetadata":{"width":8,"height":4,"presentationOrientationApplied":true},
            "windows":[window(1),window(6)]})
    }
    #[test]
    fn actual_disjoint_windows_preserve_global_geometry_and_evidence_partitions(){
        let fit=view(&"a".repeat(64),"fit");let held=view(&"b".repeat(64),"held-out");
        let p=program();let c=AtomicBool::new(false);
        let rows=json!([fit.clone(),held.clone()]);
        let mut b=Budget::new(1<<20,1<<30);
        assert!(admit(&p,&rows,&mut b,&c).is_ok());
        let r=rectangle(&rows[0],&rows[0]["windows"][1]).unwrap();
        assert_eq!([r.x,r.y,r.w,r.h],[6,2,2,1]);
        let mut overlapping=rows.clone();overlapping[0]["windows"][1]["origin"]=json!([2,2]);
        let mut b=Budget::new(1<<20,1<<30);
        assert!(admit(&p,&overlapping,&mut b,&c).is_err());
        let mut duplicate=rows.clone();duplicate[1]=view(&"a".repeat(64),"held-out");
        let mut b=Budget::new(1<<20,1<<30);
        assert!(admit(&p,&duplicate,&mut b,&c).is_err());
        let mut foreign=rows.clone();foreign[0]["windows"][0]["sourceSha256"]=json!("c".repeat(64));
        let mut b=Budget::new(1<<20,1<<30);
        assert!(admit(&p,&foreign,&mut b,&c).is_err());
    }
}
