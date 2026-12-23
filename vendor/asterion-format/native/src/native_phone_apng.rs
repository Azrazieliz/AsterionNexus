use super::*;

/// Independent E04 observation visits *every* decoded APNG display frame.
/// Clock, coverage and ordering must agree with the prospective request.
/// No list of full-resolution images is retained by this adapter.
pub(crate) fn visit_ordered_apng(source:&mut impl ImageByteSource,grid:[usize;3],fps:u16,
    b:&mut Budget,c:&AtomicBool,mut visit:impl FnMut(usize,&[u8])->Result<()>)->Result<()>{
    let [width,height,frames]=grid;
    let pixels=amount(width,height)?;
    let policy=json!({"maximumFrames":frames,"maximumPixels":amount(pixels,frames)?,"maximumFramePixels":pixels,
        "maximumMetadataBytes":b.max_bytes,"maximumEncodedFrameBytes":source.len()});
    let mut next=0;
    let (clock,info,total,size)=animation_window::apng(source,&policy,animation_window::ApngView::Full,b,c,
        |frame,index,b,_|{
            if index!=next||frame.width()as usize!=width||frame.height()as usize!=height{
                return Err("E_SHAPE: directed APNG presentation extent".into())
            }
            visit(index,frame.as_raw())?;
            let held=frame.as_raw().len()as u64;
            drop(frame);b.release(held);
            next+=1;Ok(())
        })?;
    if next!=frames||clock.len()!=frames||total!=amount(pixels,frames)?||size!=(width as u32,height as u32)||
        info["defaultImageExcludedFromTimeline"]!=false||info["plays"]!=1{
        return Err("E_INCOMPLETE: require a single complete APNG play, without an unobserved poster".into())
    }
    for (i,(start,duration)) in clock.iter().enumerate(){
        b.charge(16,c)?;
        let delay=duration.ok_or("E_CLOCK: incomplete animation schedule")?;
        if start.sub(Time::new(i as i128,u128::from(fps))?)?.n!=0||delay.n!=1||delay.d!=u128::from(fps){
            return Err("E_CLOCK: APNG frame differs from approved clock".into())
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn exact_public_clock_and_every_display_frame_are_required()->Result<()>{
        let pictures=vec![vec![12,34,56,255],vec![8,16,24,128]];
        let clock=json!([{"numerator":1,"denominator":24},{"numerator":1,"denominator":24}]);
        let raw=crate::owned_codec::animation(&pictures,1,1,&clock,1)?;
        let cancel=AtomicBool::new(false);
        let mut seen=Vec::new();
        visit_ordered_apng(&mut SliceSource(&raw),[1,1,2],24,&mut Budget::new(1<<24,1<<24),&cancel,|_,frame|{
            seen.push(frame.to_vec());Ok(())
        })?;
        assert_eq!(seen,pictures);
        assert!(visit_ordered_apng(&mut SliceSource(&raw),[1,1,2],30,&mut Budget::new(1<<24,1<<24),&cancel,|_,_|Ok(())).is_err());
        assert!(visit_ordered_apng(&mut SliceSource(&raw),[1,1,3],24,&mut Budget::new(1<<24,1<<24),&cancel,|_,_|Ok(())).is_err());
        Ok(())
    }
}
