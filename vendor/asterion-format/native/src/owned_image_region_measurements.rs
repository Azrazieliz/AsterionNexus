//! Exact original-resolution region statistics without a full decoded raster.
//! All samples come through the already authorized authenticated tile reader.
//! Weighted order statistics preserve the complete empirical distribution;
//! neither downsampling nor approximate histogram bins are used.
use super::{condition,positive,extent,CachedResource,MAX_BLOCK};
use crate::{operative::Budget,Result};
use serde_json::{json,Value};
use std::collections::BTreeMap;
#[path="owned_image_landmark_stream.rs"]mod landmark_stream;
#[path="owned_image_raster_witness.rs"]mod raster_witness;

const ENTRY_BYTES:u64=128;
const RUN_BYTES:u64=192;
const UNASSIGNED:usize=usize::MAX;

struct Region{
    hist:[BTreeMap<u64,u64>;5],
    runs:Vec<[u64;2]>,
    count:u64,
    gradient:[f64;8],
    gradient_energy:f64,
    gradient_samples:u64,
}
impl Region{
    fn new()->Self{Self{hist:std::array::from_fn(|_|BTreeMap::new()),runs:Vec::new(),count:0,
        gradient:[0.;8],gradient_energy:0.,gradient_samples:0}}
    fn texture(&mut self,dx:f64,dy:f64){
        // Orientation modulo pi is invariant to contrast polarity. Only
        // neighbor differences within this exact region contribute.
        let magnitude=dx.hypot(dy);
        self.gradient_samples+=1;self.gradient_energy+=magnitude;
        if magnitude>0.{
            let angle=dy.atan2(dx).rem_euclid(std::f64::consts::PI);
            let bin=((angle/std::f64::consts::PI)*8.).floor() as usize;
            self.gradient[bin.min(7)]+=magnitude;
        }
    }
}
fn admit(held:&mut u64,n:u64,cap:u64)->Result<()>{
    *held=held.checked_add(n).filter(|v|*v<=cap).ok_or("E_RESOURCE_EXHAUSTED: exact region statistics and source support")?;
    Ok(())
}
fn add(hist:&mut BTreeMap<u64,u64>,value:f64,held:&mut u64,cap:u64,charge:&mut dyn FnMut(u64)->Result<()>)->Result<()>{
    if !value.is_finite()||!(0.0..=1.0).contains(&value){return Err("E_TYPE: finite measured source code value".into());}
    let key=if value==0.0{0}else{value.to_bits()};
    charge(u64::from(usize::BITS-(hist.len().max(1)).leading_zeros())*2+1)?;
    if let Some(count)=hist.get_mut(&key){*count=count.checked_add(1).ok_or("E_LIMIT: source sample count")?;}
    else{admit(held,ENTRY_BYTES,cap)?;hist.insert(key,1);}
    Ok(())
}
fn quantile(values:&[(f64,u64)],count:u64,p:f64,b:&mut Budget<'_>)->Result<Option<f64>>{
    if count==0{return Ok(None);}
    let position=p*(count-1)as f64;
    let lower=position.floor()as u64;
    let upper=lower.saturating_add(1).min(count-1);
    let mut offset=0u64;let mut left=None;let mut right=None;
    for &(value,n) in values{
        b.charge(1,0)?;
        let end=offset.checked_add(n).ok_or("E_LIMIT: weighted sample extent")?;
        if lower>=offset&&lower<end{left=Some(value);}
        if upper>=offset&&upper<end{right=Some(value);break;}
        offset=end;
    }
    let left=left.ok_or("E_INTEGRITY: missing lower observed sample")?;
    let right=right.ok_or("E_INTEGRITY: missing upper observed sample")?;
    Ok(Some(left+(right-left)*(position-lower as f64)))
}
fn robust(hist:&BTreeMap<u64,u64>,probabilities:&[f64],cap:u64,b:&mut Budget<'_>)->Result<Value>{
    let bytes=(hist.len()as u64).checked_mul(64).ok_or("E_LIMIT: weighted statistic workspace")?;
    if bytes>cap{return Err("E_RESOURCE_EXHAUSTED: exact weighted statistic workspace".into());}
    let mut values=Vec::new();values.try_reserve_exact(hist.len())?;
    let mut count=0u64;
    for (&key,&n) in hist{b.charge(1,0)?;values.push((f64::from_bits(key),n));count=count.checked_add(n).ok_or("E_LIMIT: statistic count")?;}
    let median=quantile(&values,count,0.5,b)?;
    let mut quantiles=Vec::new();quantiles.try_reserve_exact(probabilities.len())?;
    for &p in probabilities{quantiles.push(quantile(&values,count,p,b)?);}
    let deviation=if let Some(median)=median{
        let work=(values.len()as u64).checked_mul(u64::from(usize::BITS-values.len().max(1).leading_zeros())+2).ok_or("E_LIMIT: weighted deviation ordering")?;
        b.charge(work,0)?;
        for (v,_) in &mut values{*v=(*v-median).abs();}
        values.sort_unstable_by(|a,b|a.0.total_cmp(&b.0));
        quantile(&values,count,0.5,b)?
    }else{None};
    Ok(json!({"count":count,"median":median,"quantiles":quantiles,"medianAbsoluteDeviation":deviation}))
}
fn finite(v:&Value,low:f64,high:f64)->Result<f64>{
    v.as_f64().filter(|n|n.is_finite()&&*n>=low&&*n<=high).ok_or_else(||"E_TYPE: source measurement policy".into())
}
fn code(v:&Value)->Result<u16>{
    Ok(u16::try_from(v.as_u64().ok_or("E_INTEGRITY: expanded native source code")?)?)
}
fn source_code(code:u16)->f64{
    // The acquired E08 code-value measurement convention is normalized
    // decoded RGBA8, not linear-light radiance and not a resized RGB sample.
    let encoded=((u32::from(code)+128)/257)as u8;
    let signed=f32::from(encoded)/127.5-1.0;
    (f64::from(signed)+1.0)/2.0
}
fn cell(x:u64,source:u64,mask:u64)->Result<usize>{
    Ok(usize::try_from(((u128::from(x)*2+1)*u128::from(mask))/(u128::from(source)*2))?)
}
/// Borrowed only from a successfully authenticated native decoder. No
/// request can provide these pixels or their digest.
pub(crate) struct DecodedFrame<'a>{
    pub width:u64,pub height:u64,pub rgba:&'a [u8],pub raster_digest:&'a str,
}
pub(crate) fn measure<'b>(q:&Value,info:&Value,b:&mut Budget<'b>,
    read:impl FnMut(u64,u64,&mut Budget<'b>)->Result<Vec<u8>>)->Result<Value>{
    measure_impl(q,info,b,read,None)
}
pub(crate) fn measure_decoded_frame(q:&Value,frame:&DecodedFrame<'_>,b:&mut Budget<'_>)->Result<Value>{
    // Still-image landmark calibrations and original-image raster witness
    // are not transferable authority. Exact color/gradient/support math is.
    let mut policy=q.clone();
    policy["appearanceLandmarks"]=Value::Bool(false);
    policy["decodedRasterWitness"]=Value::Bool(false);
    measure_impl(&policy,&Value::Null,b,|_,_,_|Err("E_SCOPE: a decoded frame must not read an image resource".into()),Some(frame))
}
fn measure_impl<'b>(q:&Value,info:&Value,b:&mut Budget<'b>,
    mut read:impl FnMut(u64,u64,&mut Budget<'b>)->Result<Vec<u8>>,frame:Option<&DecodedFrame<'_>>)->Result<Value>{
    b.check()?;
    let maximum=positive(q,"maximumPixels")?;
    let [mh,mw]=extent::<2>(&q["maskShape"],"mask height and width")?;
    if mh==0||mw==0{return Err("E_TYPE: positive mask shape".into());}
    let mask_count=u64::from(mh)*u64::from(mw);
    if mask_count>maximum{return Err("E_LIMIT: mask extent".into());}
    let cores=q["cores"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual disjoint region cores")?;
    if cores.len()as u64>positive(q,"maximumRegions")?{return Err("E_LIMIT: measured regions".into());}
    let minimum=positive(q,"minimumPixels")?;
    let opacity=finite(&q["opacityThreshold"],0.0,1.0)?;
    let chromatic=finite(&q["minimumChromaticSum"],0.0,3.0)?;
    if chromatic<=0.0{return Err("E_TYPE: positive chromatic support".into());}
    let p=q["quantiles"].as_array().filter(|p|!p.is_empty()).ok_or("E_TYPE: quantile positions")?;
    let total=b.limits.memory_bytes;
    let input=crate::native_program::value_bytes(q,total,0)?;
    let input_cost=input.checked_mul(2).ok_or("E_LIMIT: measurement input")?;
    let available=total.checked_sub(input_cost).ok_or("E_RESOURCE_EXHAUSTED: measurement input")?;
    let tile_cap=available/2;
    let statistic_cap=available/4;
    let result_cap=available-statistic_cap-tile_cap;
    let mut held=0;
    let region_cost=(cores.len()as u64).checked_mul(1024).ok_or("E_LIMIT: region state")?;
    let mut result_base=(cores.len()as u64).checked_mul((p.len()as u64).checked_mul(512).and_then(|v|v.checked_add(8192)).ok_or("E_LIMIT: statistic result shape")?).ok_or("E_LIMIT: statistic result shape")?;
    admit(&mut held,mask_count.checked_mul(8).ok_or("E_LIMIT: region map")?,statistic_cap)?;
    admit(&mut held,region_cost,statistic_cap)?;
    admit(&mut held,(p.len()as u64).checked_mul(16).ok_or("E_LIMIT: quantile positions")?,statistic_cap)?;
    if result_base>result_cap||tile_cap<1<<20{return Err("E_RESOURCE_EXHAUSTED: disjoint tile, exact statistics, and output grants".into());}
    let mut probabilities=Vec::new();probabilities.try_reserve_exact(p.len())?;
    for v in p{let n=finite(v,0.0,1.0)?;if probabilities.last().is_some_and(|last|*last>=n){return Err("E_TYPE: ordered distinct quantile positions".into());}probabilities.push(n);}
    let mut owners=Vec::new();owners.try_reserve_exact(usize::try_from(mask_count)?)?;
    owners.resize(usize::try_from(mask_count)?,UNASSIGNED);
    for (region,core) in cores.iter().enumerate(){
        let mut previous=None;
        for v in core.as_array().ok_or("E_TYPE: exact eroded region support")?{
            b.charge(1,0)?;
            let index=v.as_u64().filter(|i|*i<mask_count).ok_or("E_SCOPE: region core index")?;
            if previous.is_some_and(|p|p>=index)||owners[index as usize]!=UNASSIGNED{return Err("E_CONFLICT: region cores overlap or are not ordered".into());}
            owners[index as usize]=region;previous=Some(index);
        }
    }
    let mut regions=Vec::new();regions.try_reserve_exact(cores.len())?;
    for _ in cores{regions.push(Region::new());}
    let mut tile_q=json!({"codec":q["codec"],"maximumPixels":maximum,"maximumSourceBytes":q["maximumSourceBytes"],
        "conditioningChannels":4,"mode":"exact-source-tile","origin":[0,0],"conditioningExtent":[1,1],"window":null});
    let (w,h,digest,depth)=if let Some(frame)=frame{
        let pixel_count=frame.width.checked_mul(frame.height).filter(|n|*n>0&&*n<=maximum)
            .ok_or("E_LIMIT: exact selected video frame extent")?;
        if pixel_count.checked_mul(4)!=Some(frame.rgba.len()as u64)||
            q["frameRasterSha256"].as_str()!=Some(frame.raster_digest)||
            q["sourceExtent"]!=json!([frame.height,frame.width]){
            return Err("E_INTEGRITY: exact decoded frame raster or extent changed".into());
        }
        (frame.width,frame.height,json!(frame.raster_digest),json!(8))
    }else{
        let probe=b.with_memory_cap(tile_cap,|b|condition(&tile_q,info,b,&mut read))?;
        let w=positive(&probe["native"],"width")?;let h=positive(&probe["native"],"height")?;
        let digest=probe["sourceSha256"].clone();
        if digest!=info["sha256"]||q["sourceSha256"]!=digest||q["sourceExtent"]!=json!([h,w]){
            return Err("E_INTEGRITY: measurement source identity or extent changed".into());
        }
        (w,h,digest,probe["native"]["sourceBitDepth"].clone())
    };
    let pixels=w.checked_mul(h).filter(|n|*n<=maximum).ok_or("E_LIMIT: complete original pixel extent")?;
    // Wide sources are processed in one-row horizontal stripes. Narrow
    // sources admit multiple complete rows per tile. The resulting runs are
    // globally ordered, exact, and independent of chosen tile dimensions.
    let tile_pixels=(tile_cap/4096).max(1).min(pixels);
    let tw=w.min(tile_pixels);
    let th=if tw==w{(tile_pixels/tw).max(1).min(h)}else{1};
    let mut run_cost=0u64;
    // This optional original appearance witness borrows a separate real
    // workspace and a conservative worst-case work reservation. If the
    // normal signed source observation cannot afford it, no new evidence
    // is emitted and the existing measurement route remains unchanged.
    let work_limit=b.limits.work;
    let base_reserve=landmark_stream::Collector::reserve(w,h).unwrap_or(u64::MAX);
    let regions_count=cores.len()as u64;
    let extra=landmark_stream::Collector::polar_reserve(w,h,regions_count).unwrap_or(u64::MAX);
    let extended=base_reserve.saturating_add(extra);
    let base_memory=landmark_stream::Collector::memory(w,regions_count).unwrap_or(u64::MAX);
    let extended_memory=base_memory.saturating_add(landmark_stream::Collector::polar_memory(regions_count).unwrap_or(u64::MAX));
    let base_result=regions_count.checked_mul(48*512+4096).unwrap_or(u64::MAX);
    let extended_result=base_result.saturating_add(regions_count.saturating_mul(48*4096));
    let polar=extended<=work_limit.saturating_sub(b.work)/4&&extended_memory<=statistic_cap.saturating_sub(held)/2&&
        extended_result<=result_cap.saturating_sub(result_base)/2;
    // Do not discard the entire original-resolution witness just because
    // worst-case every pixel would replace a corner. Attempt the separate
    // actual work allowance; if it is insufficient, the collector cannot
    // publish a partial original. The ordinary measurement retains its grant.
    let optional_grant=work_limit.saturating_sub(b.work)/4;
    let partial_work=landmark_stream::Collector::partial_reserve(w,h,regions_count).unwrap_or(u64::MAX);
    let partial_memory=landmark_stream::Collector::partial_memory(regions_count).unwrap_or(u64::MAX);
    let partial_result=regions_count.saturating_mul(48*4096);
    let partial=polar&&extended.saturating_add(partial_work)<=optional_grant&&
        extended_memory.saturating_add(partial_memory)<=statistic_cap.saturating_sub(held)/2&&
        extended_result.saturating_add(partial_result)<=result_cap.saturating_sub(result_base)/2;
    let (mut reserve,mut memory,mut landmark_result)=if partial{(extended+partial_work,extended_memory+partial_memory,extended_result+partial_result)}
        else if polar{(extended,extended_memory,extended_result)}
        else{(base_reserve.min(optional_grant),base_memory,base_result)};
    let (mut levels,mut sw,mut sh)=(0usize,w,h);
    if polar{while let Some((cost,ram,output))=landmark_stream::Collector::scale_cost(sw,sh,regions_count){
        if reserve.saturating_add(cost)>optional_grant||memory.saturating_add(ram)>statistic_cap.saturating_sub(held)/2||
            landmark_result.saturating_add(output)>result_cap.saturating_sub(result_base)/2{break}
        reserve+=cost;memory+=ram;landmark_result+=output;levels+=1;sw/=2;sh/=2;
    }}
    let chromatic_landmarks=polar&&landmark_stream::Collector::chromatic_cost(w,h,regions_count).is_some_and(|(cost,ram,output)|{
        if reserve.saturating_add(cost)>optional_grant||memory.saturating_add(ram)>statistic_cap.saturating_sub(held)/2||
            landmark_result.saturating_add(output)>result_cap.saturating_sub(result_base)/2{return false}
        reserve+=cost;memory+=ram;landmark_result+=output;true
    });
    let minimum_work=landmark_stream::Collector::minimum_work(w,h).unwrap_or(u64::MAX);
    let mut landmark=if q["appearanceLandmarks"]==true&&reserve>=minimum_work&&
        memory<=statistic_cap.saturating_sub(held)/2&&landmark_result<=result_cap.saturating_sub(result_base)/2{
        // An optional allocation refusal must not invalidate the original
        // full region measurement or its independently calibrated outputs.
        match landmark_stream::Collector::new_with_partial_budget(usize::try_from(w)?,usize::try_from(h)?,cores.len(),polar,partial,reserve){
            Ok(mut collector)=>{let _=collector.add_scales(levels);if chromatic_landmarks{let _=collector.enable_chromatic();}admit(&mut held,memory,statistic_cap)?;result_base+=landmark_result;Some(collector)},
            Err(_)=>None,
        }
    }else{None};
    // O(width) rolling luma/region support, not an additional raster.
    admit(&mut held,w.checked_mul(std::mem::size_of::<(usize,f64)>() as u64).ok_or("E_LIMIT: texture row")?,statistic_cap)?;
    let mut prior=vec![(UNASSIGNED,0.0);usize::try_from(w)?];
    let mut left=(UNASSIGNED,0.0);
    let landmark_reserve=if landmark.is_some(){reserve}else{0};
    let remaining=work_limit.saturating_sub(b.work).saturating_sub(landmark_reserve);
    let raster_reserve=pixels.checked_mul(12).and_then(|n|n.checked_add(128)).unwrap_or(u64::MAX);
    let mut raster=if q["decodedRasterWitness"]==true&&raster_reserve<=remaining/8&&
        statistic_cap.saturating_sub(held)>=1024&&result_cap.saturating_sub(result_base)>=1024{
        admit(&mut held,1024,statistic_cap)?;result_base+=1024;
        Some(raster_witness::RasterWitness::new(w,h))
    }else{None};
    b.limits.work=work_limit-landmark_reserve-if raster.is_some(){raster_reserve}else{0};
    let mut accumulate=|x:u64,y:u64,codes:[u16;4],charge:&mut dyn FnMut(u64)->Result<()>|->Result<()>{
        charge(1)?;
        if let Some(witness)=raster.as_mut(){witness.observe(x,y,codes);}
        let mx=cell(x,w,u64::from(mw))?;let my=cell(y,h,u64::from(mh))?;
        let owner=owners[my*mw as usize+mx];
        if let Some(collector)=landmark.as_mut(){
            let support=if source_code(codes[3])>=opacity{owner}else{UNASSIGNED};
            if collector.observe(usize::try_from(x)?,usize::try_from(y)?,support,codes).is_err(){collector.invalidate();}
        }
        let pos=usize::try_from(x)?;
        if x==0{left=(UNASSIGNED,0.0);}
        let above=prior[pos];
        if owner==UNASSIGNED||source_code(codes[3])<opacity{
            prior[pos]=(UNASSIGNED,0.0);left=(UNASSIGNED,0.0);return Ok(());
        }
        let row=&mut regions[owner];
        let luma=0.2126*source_code(codes[0])+0.7152*source_code(codes[1])+0.0722*source_code(codes[2]);
        if left.0==owner&&above.0==owner{
            charge(12)?;
            row.texture(luma-left.1,luma-above.1);
        }
        prior[pos]=(owner,luma);left=prior[pos];
        let index=y*w+x;
        if let Some(last)=row.runs.last_mut().filter(|last|last[1]==index){last[1]+=1;}
        else{
            admit(&mut held,RUN_BYTES,statistic_cap)?;
            admit(&mut run_cost,RUN_BYTES,result_cap-result_base)?;
            row.runs.try_reserve(1)?;row.runs.push([index,index+1]);
        }
        row.count=row.count.checked_add(1).ok_or("E_LIMIT: region sample count")?;
        let rgb=[source_code(codes[0]),source_code(codes[1]),source_code(codes[2])];
        for j in 0..3{add(&mut row.hist[j],rgb[j],&mut held,statistic_cap,charge)?;}
        let sum=rgb[0]+rgb[1]+rgb[2];
        if sum>=chromatic{
            for j in 0..2{add(&mut row.hist[3+j],rgb[j]/sum,&mut held,statistic_cap,charge)?;}
        }
        Ok(())
    };
    let measured=(||->Result<()>{
    if let Some(frame)=frame{
        for (i,pixel) in frame.rgba.chunks_exact(4).enumerate(){
            let index=u64::try_from(i)?;
            accumulate(index%w,index/w,[u16::from(pixel[0])*257,u16::from(pixel[1])*257,
                u16::from(pixel[2])*257,u16::from(pixel[3])*257],&mut |work|b.charge(work,0))?;
        }
        return Ok(());
    }
    let streamed=if matches!(q["codec"].as_str(),Some("png"|"jpeg"|"webp"|"tiff")){
        // Ordered originals need one complete decoder visit rather than
        // repeated scans per measurement tile. The initial exact probe
        // still checks the original color/metadata authority.
        let read_cap=tile_cap/3;let numeric_cap=tile_cap-read_cap;
        let block=usize::try_from((MAX_BLOCK as u64).min(read_cap/8).min(b.limits.output_bytes))?;
        if block==0||read_cap<131072{return Err("E_RESOURCE_EXHAUSTED: bounded ordered image range cache".into());}
        let limit=b.limits.work;let remaining=limit.checked_sub(b.work).ok_or("E_LIMIT: ordered image observation work")?;
        let read_work=remaining/2;let cancel=b.cancellation();
        let size=usize::try_from(positive(info,"size")?)?;
        let maximum=usize::try_from(maximum)?;
        let sha=digest.as_str().ok_or("E_INTEGRITY: original region digest")?;
        let mut numeric=crate::owned_inference::Budget::new(numeric_cap,remaining-read_work);
        b.limits.work=b.work.checked_add(read_work).ok_or("E_LIMIT: ordered image read work")?;
        let result={
            let mut source=CachedResource::new(size,block,read_cap,b,&mut read);
            let collect=|x:usize,y:usize,pixel:[u16;4],numeric:&mut crate::owned_inference::Budget,cancel:&std::sync::atomic::AtomicBool|
                accumulate(x as u64,y as u64,pixel,&mut|work|numeric.charge(work,cancel));
            match q["codec"].as_str(){
                Some("png")=>crate::owned_video::visit_ordered_png_codes(&mut source,maximum,[w,h],sha,&mut numeric,cancel,collect),
                Some("jpeg")=>crate::owned_video::visit_ordered_jpeg_codes(&mut source,maximum,[w,h],sha,&mut numeric,cancel,collect),
                Some("webp")=>crate::owned_video::visit_ordered_webp_codes(&mut source,maximum,[w,h],sha,&mut numeric,cancel,collect),
                Some("tiff")=>crate::owned_video::visit_ordered_tiff_codes(&mut source,maximum,[w,h],sha,&mut numeric,cancel,collect),
                _=>Ok(false),
            }
        };
        b.limits.work=limit;b.record_observed(numeric.work,0,true)?;
        result?
    }else{false};
    if !streamed{
        let mut y=0;
        while y<h{
            let ch=th.min(h-y);let mut x=0;
            while x<w{
                b.check()?;
                let cw=tw.min(w-x);let n=usize::try_from(cw*ch)?;
                tile_q["origin"]=json!([x,y]);tile_q["conditioningExtent"]=json!([cw,ch]);
                let tile=b.with_memory_cap(tile_cap,|b|condition(&tile_q,info,b,&mut read))?;
                if tile["sourceSha256"]!=digest||tile["native"]["width"]!=w||tile["native"]["height"]!=h||
                    tile["native"]["conditioning"]["validExtent"]!=json!([cw,ch])||
                    tile["sourcePixels"]["shape"]!=json!([1,4,ch,cw]){
                    return Err("E_INTEGRITY: original region tile identity or coverage".into());
                }
                let values=tile["sourcePixels"]["values"].as_array().filter(|v|v.len()==4*n).ok_or("E_INTEGRITY: exact source tile codes")?;
                for dy in 0..ch{for dx in 0..cw{
                    let i=usize::try_from(dy*cw+dx)?;
                    accumulate(x+dx,y+dy,[code(&values[i])?,code(&values[n+i])?,
                        code(&values[2*n+i])?,code(&values[3*n+i])?],&mut |work|b.charge(work,0))?;
                }}
                drop(tile);x+=cw;
            }
            y+=ch;
        }
    }
    Ok(())
    })();
    drop(accumulate);
    b.limits.work=work_limit;
    let landmark=if let Some(collector)=landmark{
        b.record_observed(collector.work,0,true)?;
        measured?;
        b.charge(collector.finish_work(),0)?;
        collector.finish(&digest).ok()
    }else{measured?;None};
    let decoded_raster=if let Some(witness)=raster{
        b.record_observed(witness.work(),0,true)?;
        witness.finish(&digest)
    }else{None};
    drop(owners);
    let mut rows=Vec::new();rows.try_reserve_exact(regions.len())?;
    if landmark.as_ref().is_some_and(|v|v.len()!=regions.len()){return Err("E_INTEGRITY: original region landmark roster".into());}
    let mut witnesses=landmark.unwrap_or_default().into_iter();
    for (region,row) in regions.into_iter().enumerate(){
        let mut statistics=Vec::with_capacity(5);
        for hist in &row.hist{statistics.push(robust(hist,&probabilities,tile_cap,b)?);}
        let mut region_result=json!({"region":region,"sourcePixelCount":row.count,"sourcePixelRuns":row.runs,
            "texture":{"schema":"asterion.region-gradient/1","samples":row.gradient_samples,
                "meanEnergy":if row.gradient_samples>0{Some(row.gradient_energy/row.gradient_samples as f64)}else{None},
                "orientations":if row.gradient_energy>0.{Some(row.gradient.map(|v|v/row.gradient_energy))}else{None},
                "source":"same-region-exact-source-pixels"},
            "color":{"space":"actual-decoded-code-values","sampleConvention":"normalized-decoded-rgba8",
            "sourceBitDepth":depth,"quantilePositions":probabilities,"channels":&statistics[..3],"chromaticity":&statistics[3..],
            "status":if row.count>=minimum{"observed-inferred"}else{"insufficient-evidence"}}});
        if let Some(witness)=witnesses.next(){landmark_stream::attach(&mut region_result,witness,&digest,region)?;}
        rows.push(region_result);
    }
    b.check()?;
    let mut result=json!({"sourceSha256":digest,"sourceExtent":[h,w],"regions":rows,"completeOriginalCoverage":true,
        "fullDecodedRasterRetained":false,"supportEncoding":"sorted-half-open-source-pixel-runs",
        "originalResourcePreserved":true});
    if q["decodedRasterWitness"]==true{result["decodedRasterWitness"]=json!(decoded_raster);}
    if frame.is_some(){
        // Never allow an observed video raster to masquerade as an original
        // image or a complete original video. Coordinates are frame-local.
        let fields=result.as_object_mut().ok_or("E_INVARIANT: frame region result")?;
        fields.remove("sourceSha256");
        fields.remove("completeOriginalCoverage");
        fields.insert("frameRasterSha256".into(),digest);
        fields.insert("completeSelectedFrameCoverage".into(),json!(true));
        fields.insert("wholeVideoCoverage".into(),json!(false));
        fields.insert("supportEncoding".into(),json!("sorted-half-open-selected-frame-pixel-runs"));
        fields.insert("landmarkCalibration".into(),json!("not-admitted-for-frame-domain"));
        if let Some(regions)=fields.get_mut("regions").and_then(Value::as_array_mut){
            for region in regions{
                if let Some(row)=region.as_object_mut(){
                    if let Some(runs)=row.remove("sourcePixelRuns"){row.insert("framePixelRuns".into(),runs);}
                    if let Some(count)=row.remove("sourcePixelCount"){row.insert("framePixelCount".into(),count);}
                    if let Some(texture)=row.get_mut("texture"){texture["source"]=json!("same-region-exact-selected-frame-pixels");}
                    if let Some(color)=row.get_mut("color").and_then(Value::as_object_mut){
                        color.remove("sourceBitDepth");color.insert("decodedFrameBitDepth".into(),json!(8));
                    }
                }
            }
        }
    }
    Ok(result)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn exact_ordered_png_regions_keep_original_codes_alpha_and_pixel_runs()->Result<()>{
        use sha2::{Digest,Sha256};
        let raw=crate::owned_codec::png(&[
            0,0,0,255,255,255,255,0,255,0,0,255,
            0,255,0,255,0,0,0,255,0,0,255,255,
        ],3,2)?;
        let digest=format!("{:x}",Sha256::digest(&raw));
        let info=json!({"sha256":digest,"size":raw.len(),"mime":"image/png"});
        let mut q=json!({"sourceSha256":digest,"sourceExtent":[2,3],"codec":"png",
            "maximumPixels":6,"maximumSourceBytes":65536,"maximumRegions":2,"minimumPixels":2,
            "maskShape":[2,3],"cores":[[0,1,2],[3,4,5]],"opacityThreshold":0.5,
            "minimumChromaticSum":0.2,"quantiles":[0.0,0.5,1.0]});
        let c=std::sync::atomic::AtomicBool::new(false);
        let budget=||Budget::new(crate::operative::Limits{work:10_000_000,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:16<<20,..Default::default()},&c);
        let read=|start:u64,end:u64,b:&mut Budget<'_>|->Result<Vec<u8>>{
            b.charge(1,end-start)?;Ok(raw[start as usize..end as usize].to_vec())
        };
        let observed=measure(&q,&info,&mut budget(),read)?;
        assert_eq!(observed["sourceSha256"],digest);
        assert_eq!(observed["regions"][0]["sourcePixelRuns"],json!([[0,1],[2,3]]));
        assert_eq!(observed["regions"][1]["sourcePixelRuns"],json!([[3,6]]));
        assert_eq!(observed["regions"][0]["color"]["channels"][0]["median"],0.5);
        assert_eq!(observed["regions"][0]["color"]["chromaticity"][0]["count"],1);
        assert_eq!(observed["fullDecodedRasterRetained"],false);
        q["decodedRasterWitness"]=json!(true);
        let with_witness=measure(&q,&info,&mut budget(),read)?;
        let witness=&with_witness["decodedRasterWitness"];
        assert_eq!(witness["sourceSha256"],digest);
        assert_eq!(witness["samples"],6);
        assert_eq!(witness["deletionAuthority"],false);
        assert_eq!(with_witness["regions"],observed["regions"]);
        q["sourceExtent"]=json!([3,2]);
        assert!(measure(&q,&info,&mut budget(),read).is_err());
        Ok(())
    }

    #[test]
    fn exact_decoded_frame_region_measurement_never_grants_original_image_authority()->Result<()>{
        // Already decoded numeric code values, not an encoded media fixture.
        let rgba:[u8;8]=[255,0,0,255,0,255,0,255];
        let digest="a".repeat(64);
        let frame=DecodedFrame{width:2,height:1,rgba:&rgba,raster_digest:&digest};
        let q=json!({"frameRasterSha256":digest,"sourceExtent":[1,2],"maximumPixels":2,"maximumRegions":2,
            "minimumPixels":1,"maskShape":[1,2],"cores":[[0],[1]],"opacityThreshold":0.5,
            "minimumChromaticSum":0.2,"quantiles":[0.0,0.5,1.0]});
        let c=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:10_000_000,read_bytes:1<<20,output_bytes:1<<20,
            memory_bytes:16<<20,..Default::default()},&c);
        let actual=measure_decoded_frame(&q,&frame,&mut b)?;
        assert_eq!(actual["frameRasterSha256"],digest);
        assert!(actual.get("sourceSha256").is_none());
        assert!(actual.get("completeOriginalCoverage").is_none());
        assert_eq!(actual["completeSelectedFrameCoverage"],true);
        assert_eq!(actual["wholeVideoCoverage"],false);
        assert_eq!(actual["regions"][0]["framePixelRuns"],json!([[0,1]]));
        assert_eq!(actual["regions"][1]["framePixelRuns"],json!([[1,2]]));
        assert_eq!(actual["regions"][0]["color"]["channels"][0]["median"],1.0);
        assert!(actual["regions"][0].get("sourcePixelRuns").is_none());
        Ok(())
    }

    #[test]fn weighted_quantile_preserves_repeated_samples(){
        let cancel=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:100000,read_bytes:100000,output_bytes:100000,memory_bytes:100000,depth:64,branches:100000},&cancel);
        let values=[(0.0,1),(0.5,2),(1.0,1)];
        assert_eq!(quantile(&values,4,0.25,&mut b).unwrap(),Some(0.375));
        assert_eq!(quantile(&values,4,0.5,&mut b).unwrap(),Some(0.5));
        assert_eq!(quantile(&values,4,0.75,&mut b).unwrap(),Some(0.625));
    }
    #[test]fn complete_region_measurement_delivers_exact_optional_landmark_witness()->Result<()>{
        use sha2::{Digest,Sha256};
        let pixels=(0..32*32).flat_map(|i|{let x=i%32;let y=i/32;
            let v=if (x/3+y/5)%2==0{255}else{0};[v,v,v,255]}).collect::<Vec<_>>();
        let raw=crate::owned_codec::png(&pixels,32,32)?;
        let digest=format!("{:x}",Sha256::digest(&raw));
        let info=json!({"sha256":digest,"size":raw.len(),"mime":"image/png"});
        let q=json!({"sourceSha256":digest,"sourceExtent":[32,32],"codec":"png",
            "maximumPixels":1024,"maximumSourceBytes":65536,"maximumRegions":1,"minimumPixels":2,
            "maskShape":[1,1],"cores":[[0]],"opacityThreshold":0.5,"minimumChromaticSum":0.2,
            "quantiles":[0.0,0.5,1.0],"appearanceLandmarks":true});
        let c=std::sync::atomic::AtomicBool::new(false);
        let mut b=Budget::new(crate::operative::Limits{work:100_000_000,read_bytes:4<<20,output_bytes:4<<20,
            memory_bytes:64<<20,..Default::default()},&c);
        let read=|start:u64,end:u64,b:&mut Budget<'_>|->Result<Vec<u8>>{b.charge(1,end-start)?;Ok(raw[start as usize..end as usize].to_vec())};
        let result=measure(&q,&info,&mut b,read)?;
        let row=&result["regions"][0];let evidence=&row["appearanceLandmarks"];
        assert_eq!(evidence["sourceSha256"],digest);
        assert_eq!(evidence["region"],0);
        assert_eq!(evidence["completeOriginalCoverage"],true);
        assert_eq!(row["sourcePixelCount"],1024);
        assert!(evidence["landmarks"].as_array().unwrap().iter().any(|v|v[4].is_object()));
        Ok(())
    }

}
