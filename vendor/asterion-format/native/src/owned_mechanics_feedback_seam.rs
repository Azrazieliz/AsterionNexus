//! Exact one-sided source-force seam on the actual retained planar clock.
//! Separate from visible playback closure and continuous dynamic balance.
use super::super::cubic::scaled;
use super::super::super::{real,Budget,Result};
use serde_json::Value;
use std::sync::atomic::AtomicBool;

#[derive(Clone,Copy)]
pub(super) enum Cut{ZeroGain,ExactExternalJet,ExactTargetJet{stiffness:f64,damping:f64},Unresolved}

pub(super) fn time_free(tree:&Value,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    // Call only after the actual retained tree has passed the structural
    // source/time-only verifier and its admitted depth/node limits.
    b.charge(1,c)?;
    if tree.is_number()||tree["op"]=="constant"{return Ok(true);}
    if tree["op"]=="time"{return Ok(false);}
    for child in tree["args"].as_array().ok_or("E_TYPE: actual source clock expression")?{
        if !time_free(child,b,c)?{return Ok(false);}
    }
    Ok(true)
}

pub(super) fn covers_zero_cuts(clip_start:f64,clip_stop:f64,first:f64,last:f64,last_dt:f64,
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let held=12_288;b.reserve(held)?;
    let result=(||->Result<_>{
        b.charge(1024,c)?;
        // Native samples evaluate with explicit binary64 start and duration,
        // but the mathematical path's final time is their real sum, not a
        // float comparison that could falsely move it across the clip cut.
        Ok(scaled(first)<=scaled(clip_start)&&scaled(last)+scaled(last_dt)>=scaled(clip_stop))
    })();
    b.release(held);result
}

pub(super) fn actual_end_matches_projection(start:f64,dt:f64,end:f64,
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let held=12_288;b.reserve(held)?;
    let result=(||->Result<_>{b.charge(1024,c)?;Ok(scaled(start)+scaled(dt)==scaled(end))})();
    b.release(held);result
}

pub(super) fn agrees(cut:Cut,axis:usize,states:&[Value],first_dt:f64,last_dt:f64,
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let Cut::ExactTargetJet{stiffness,damping}=cut else {
        return Ok(matches!(cut,Cut::ZeroGain|Cut::ExactExternalJet));
    };
    b.charge(16,c)?;
    let n=states.len();
    let q=|i:usize|real(&states[i]["coordinates"][axis]);
    let v=|i:usize|real(&states[i]["velocity"][axis]);
    if stiffness!=0.&&(q(0)?!=q(n-1)?||v(0)?!=v(n-1)?){
        return Ok(false);
    }
    if damping==0.{return Ok(true);}
    if v(0)?!=v(n-1)?{return Ok(false);}
    let held=32_768;b.reserve(held)?;
    let result=(||->Result<_>{
        b.charge(4096,c)?;
        let a=scaled(first_dt);let z=scaled(last_dt);
        // Multiply exact endpoint acceleration numerators by the opposite
        // positive squared duration. Each binary64 literal is an exact dyadic,
        // including subnormal values; no tolerance substitutes for equality.
        let first_num=(((scaled(q(1)?)-scaled(q(0)?))*6i32)<<1074usize)
            -(scaled(v(0)?)*4i32+scaled(v(1)?)*2i32)*&a;
        let last_num=(((scaled(q(n-2)?)-scaled(q(n-1)?))*6i32)<<1074usize)
            +(scaled(v(n-2)?)*2i32+scaled(v(n-1)?)*4i32)*&z;
        Ok(first_num*&z*&z==last_num*&a*&a)
    })();
    b.release(held);result
}

#[cfg(test)]
mod tests{
    use super::*;
    use serde_json::json;

    #[test]fn zero_taper_uses_real_final_clock_not_rounded_endpoint_alias(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let next=f64::from_bits(1f64.to_bits()+1);
        let dt=3.*2f64.powi(-54);
        assert_eq!(1.+dt,next); // The actual real final time is smaller.
        assert!(!covers_zero_cuts(0.,next,0.,1.,dt,&mut b,&c).unwrap());
        assert!(covers_zero_cuts(0.,1.,0.,1.,dt,&mut b,&c).unwrap());
        assert!(!covers_zero_cuts(-0.25,1.,0.,1.,dt,&mut b,&c).unwrap());
    }

    #[test]fn equal_position_and_velocity_do_not_prove_a_damped_feedback_rate_cut(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let states=[json!({"coordinates":[0.],"velocity":[0.]}),
            json!({"coordinates":[1.],"velocity":[0.]}),json!({"coordinates":[0.],"velocity":[0.]})];
        let damped=Cut::ExactTargetJet{stiffness:2.,damping:1.};
        assert!(agrees(damped,0,&states,1.,1.,&mut b,&c).unwrap());
        assert!(!agrees(damped,0,&states,1.,0.5,&mut b,&c).unwrap());
        assert!(agrees(Cut::ExactTargetJet{stiffness:2.,damping:0.},0,&states,1.,0.5,&mut b,&c).unwrap());
    }
}
