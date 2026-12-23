//! Independently observe the actual native 2D study appearance outside an
//! admitted local feature cut. This compares exact rendered pixels, not
//! proposed coordinates, producer receipts, or the user's source image.
use crate::{owned_inference::Budget,Result};
use image::RgbaImage;
use serde_json::{json,Value};
use std::sync::atomic::AtomicBool;

fn render(study:&Value,width:u32,height:u32,b:&mut Budget,c:&AtomicBool)->Result<(RgbaImage,u64)>{
    b.charge(0,c)?;
    if study["width"].as_u64()!=Some(u64::from(width))||study["height"].as_u64()!=Some(u64::from(height)){
        return Err("E_SCOPE: exact source and candidate native study canvases".into());
    }
    let never_read=|_:&str,_:usize,_:&AtomicBool|->Result<Vec<u8>>{
        Err("E_PERMISSION: signed study raster protection requires self-contained embedded native illustration".into())
    };
    let mut work=0u64;
    let result=crate::neutral_view::rasterize_illustration_observed(study,Some([width,height]),&never_read,c,
        b.max_bytes.saturating_sub(b.live_bytes),b.max_work.saturating_sub(b.work),&mut work);
    b.charge(work,c)?;
    let (rendered,peak)=result?;
    let pixels=u64::try_from(rendered.as_raw().capacity())?;
    if pixels>peak||rendered.dimensions()!=(width,height){
        return Err("E_INTEGRITY: independent native study renderer did not retain the admitted canvas".into());
    }
    b.reserve(peak)?;
    b.release(peak-pixels);
    Ok((rendered,pixels))
}
pub(super) fn observe(request:&Value,width:u32,height:u32,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    b.charge(0,c)?;
    let cut=request["editableRectangle"].as_array().filter(|v|v.len()==4).ok_or("E_TYPE: actual half-open native study feature rectangle")?;
    let coordinate=|i:usize|->Result<u32>{
        Ok(u32::try_from(cut[i].as_u64().ok_or("E_TYPE: actual native study cut coordinate")?)?)
    };
    let (left,top,right,bottom)=(coordinate(0)?,coordinate(1)?,coordinate(2)?,coordinate(3)?);
    let extent=u64::from(width).checked_mul(u64::from(height)).ok_or("E_LIMIT: actual independent study canvas pixels")?;
    if left>=right||top>=bottom||right>width||bottom>height||
        (u64::from(right-left)*u64::from(bottom-top))>=extent{
        return Err("E_SCOPE: actual positive bounded edit rectangle with a protected exterior".into());
    }
    let before=&request["baselineStudy"];let after=&request["candidateStudy"];
    let id=request["studyIdentity"].as_str().filter(|v|!v.is_empty()).ok_or("E_IDENTITY: exact protected native study identity")?;
    if before["frame"]!=after["frame"]||before["units"]!=after["units"]{
        return Err("E_SCOPE: exact corresponding baseline and candidate native study frame".into());
    }
    let baseline=b.live_bytes;
    let result=(||->Result<Value>{
        let (original,original_bytes)=render(before,width,height,b,c)?;
        let (candidate,candidate_bytes)=render(after,width,height,b,c)?;
        let mut protected=0u64;let mut interior_changes=0u64;let mut difference=None;
        for y in 0..height{
            b.charge(u64::from(width).checked_mul(8).ok_or("E_LIMIT: actual study exterior comparison work")?,c)?;
            for x in 0..width{
                let equal=original.get_pixel(x,y)==candidate.get_pixel(x,y);
                if (left..right).contains(&x)&&(top..bottom).contains(&y){
                    interior_changes+=u64::from(!equal);
                }else{
                    protected+=1;
                    if !equal&&difference.is_none(){difference=Some([x,y]);}
                }
            }
        }
        drop(original);drop(candidate);
        b.release(original_bytes.checked_add(candidate_bytes).ok_or("E_LIMIT: independent prior and candidate study raster release")?);
        Ok(json!({"complete":difference.is_none(),"checkedExteriorPixels":protected,
            "changedInteriorPixels":interior_changes,"firstExteriorDifference":difference,
            "editableRectangle":[left,top,right,bottom],"study":id,
            "method":"exact independent whole native study RGBA comparison outside half-open edit rectangle",
            "canonicalMutation":false}))
    })();
    b.live_bytes=baseline;
    let value=result?;
    let retained=crate::native_program::value_bytes(&value,b.max_bytes.saturating_sub(b.live_bytes),0)?;
    b.charge(retained.div_ceil(16)+1,c)?;b.reserve(retained)?;
    Ok(value)
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn actual_native_edit_preserves_every_exterior_pixel_or_reports_the_first_difference(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<24,1<<22);
        let source=json!({"id":"signed-native-path","closed":true,"fill":"#71adbfff","points":[[2.,2.],[5.,2.],[5.,5.],[2.,5.]]});
        let mut changed=source.clone();
        changed["points"][2]=json!([5.75,4.5]);
        let base=json!({"width":8,"height":8,"frame":"native","units":"px","layers":[{"paths":[source]}]});
        let candidate=json!({"width":8,"height":8,"frame":"native","units":"px","layers":[{"paths":[changed]}]});
        let envelope=json!({"studyIdentity":"signed-study","baselineStudy":base,"candidateStudy":candidate,"editableRectangle":[1,1,7,7]});
        let good=observe(&envelope,8,8,&mut b,&c).unwrap();
        assert_eq!(good["complete"],true);
        assert_eq!(good["checkedExteriorPixels"],28);
        assert!(good["changedInteriorPixels"].as_u64().unwrap()>0);
        let mut escaped=envelope;
        escaped["candidateStudy"]["layers"][0]["paths"][0]["points"][2]=json!([7.75,4.5]);
        let bad=observe(&escaped,8,8,&mut b,&c).unwrap();
        assert_eq!(bad["complete"],false);
        assert!(bad["firstExteriorDifference"].is_array());
    }
}
