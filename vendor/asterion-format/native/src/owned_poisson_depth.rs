//! Bounded actual depth-raster conditioning. The reconstruction keeps the
//! original full-resolution arrays; this projection is only the acquired
//! proposal encoder's numeric input, never a replacement evidence record.
use super::*;
pub fn conditioning(sources:&Value,profile:&Value,policy:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(1,c)?;let p=Policy::read(policy)?;let sources=array(sources)?;if sources.len()>p.sources{return Err("E_LIMIT: actual depth conditioning source count".into());}
    let extent=array(&profile["extent"])?;if extent.len()!=2{return Err("E_TYPE: actual depth conditioning raster extent".into());}let height=count(&extent[0])?;let width=count(&extent[1])?;
    let pixels=width.checked_mul(height).filter(|n|*n>0&&*n<=p.pixels).ok_or("E_LIMIT: bounded acquired depth raster")?;
    let values_per_view=pixels.checked_mul(6).ok_or("E_LIMIT: actual depth feature channels")?;
    let metadata_bytes=(p.label_bytes as u64).checked_mul(3).and_then(|n|n.checked_add(8192)).and_then(|n|n.checked_mul(p.sources as u64)).ok_or("E_LIMIT: actual bounded depth metadata")?;
    let workspace=(values_per_view as u64).checked_mul(p.sources as u64).and_then(|n|n.checked_mul(160)).and_then(|n|n.checked_add(metadata_bytes)).and_then(|n|n.checked_add(65536)).ok_or("E_LIMIT: complete source depth conditioning workspace")?;
    let baseline=b.live_bytes;b.reserve(workspace)?;let result=(||->Result<Value>{let mut output=Vec::new();let mut metadata=Vec::new();let mut total=0usize;
        let (partition,roles)=admitted_depth_partitions(sources,&p,b,c)?;
        for index in 0..p.sources{b.charge(1,c)?;
            if index>=sources.len()||roles[index]{
                output.push(json!({"active":false}));metadata.push(json!({"index":index,"partition":if index>=sources.len(){"absent"}else{"heldout"}}));continue;
            }
            let source=&sources[index];let v=&source["value"];let hash=digest(&source["sha256"])?;
            if v["schema"]!="asterion.depth-observations/1"||v["depthConvention"]!="projective-denominator"{return Err("E_TYPE: actual supported numeric depth source".into());}
            let frame=label(&v["frame"],&p)?;let group=label(&v["sourceGroup"],&p)?;let state=label(&v["measurementState"],&p)?;
            let projection=array(&v["projection"])?;if projection.len()!=3{return Err("E_TYPE: actual depth camera rows".into());}for row in projection{vector::<4>(row)?;}
            let w=count(&v["width"])?;let h=count(&v["height"])?;let n=w.checked_mul(h).filter(|n|*n>0).ok_or("E_TYPE: actual positive depth raster")?;
            total=total.checked_add(n).ok_or("E_LIMIT: fitting depth raster total")?;if total>p.pixels{return Err("E_LIMIT: full fitting-depth conditioning extent".into());}
            let depth=array(&v["depth"])?;let sigma=array(&v["sigma"])?;let confidence=array(&v["confidence"])?;let valid=array(&v["valid"])?;let free=array(&v["freeDepth"])?;
            if [depth.len(),sigma.len(),confidence.len(),valid.len(),free.len()].iter().any(|n_|*n_!=n){return Err("E_TYPE: complete actual depth image channels".into());}
            let mut maximum=0f64;let mut observed=0usize;for i in 0..n{b.charge(8,c)?;if !valid[i].as_bool().ok_or("E_TYPE: actual depth validity mask")?{continue;}
                let z=positive(&depth[i])?;positive(&sigma[i])?;let confidence=real(&confidence[i])?;if !(0. ..=1.).contains(&confidence){return Err("E_TYPE: actual depth confidence".into());}
                maximum=maximum.max(z);observed+=1;}
            let mut values=vec![0.;values_per_view];let mut count_=vec![0usize;pixels];let mut original_count=vec![0usize;pixels];let mut free_count=vec![0usize;pixels];
            if maximum>0.{for y in 0..h{for x in 0..w{b.charge(24,c)?;let i=y*w+x;let target_y=u128::from(y as u64)*height as u128/h as u128;let target_x=u128::from(x as u64)*width as u128/w as u128;
                let j=usize::try_from(target_y)?*width+usize::try_from(target_x)?;original_count[j]+=1;if valid[i]!=true{continue;}count_[j]+=1;
                values[j]=finite(values[j]+real(&depth[i])?/maximum)?;values[pixels+j]=finite(values[pixels+j]+real(&sigma[i])?/maximum)?;
                values[pixels*2+j]=finite(values[pixels*2+j]+real(&confidence[i])?)?;
                if !free[i].is_null(){let value=positive(&free[i])?;if value>real(&depth[i])?-p.free_sigma*real(&sigma[i])?{return Err("E_EVIDENCE: actual source free interval reaches its uncertain surface".into());}
                    values[pixels*4+j]=finite(values[pixels*4+j]+value/maximum)?;free_count[j]+=1;}
            }}
            for i in 0..pixels{b.charge(8,c)?;if count_[i]>0{for channel in 0..3{values[channel*pixels+i]/=count_[i]as f64;}}
                if original_count[i]>0{values[pixels*3+i]=count_[i]as f64/original_count[i]as f64;values[pixels*5+i]=free_count[i]as f64/original_count[i]as f64;}
                if free_count[i]>0{values[pixels*4+i]/=free_count[i]as f64;}}
            }
            output.push(json!({"active":observed>0,"pixels":{"shape":[1,6,height,width],"values":values}}));
            metadata.push(json!({"index":index,"partition":"fit","sha256":hash,"width":w,"height":h,"frame":frame,"projection":v["projection"],
                "normalizationDepth":maximum,"observedPixels":observed,"measurementState":state,"sourceGroup":group,
                "projectionScope":"source-bin mean depth/sigma/confidence, valid coverage, mean free depth and free coverage; originals remain authoritative"}));
        }
        Ok(json!({"views":output,"metadata":metadata,"heldoutNumericConditioning":false,"explicitOriginalDepthPartitions":partition.explicit}))
    })();b.live_bytes=baseline;if let Ok(value)=&result{let bytes=crate::native_program::value_bytes(value,b.max_bytes.saturating_sub(b.live_bytes),0)?;b.charge(bytes.div_ceil(16)+1,c)?;b.reserve(bytes)?;}result
}
