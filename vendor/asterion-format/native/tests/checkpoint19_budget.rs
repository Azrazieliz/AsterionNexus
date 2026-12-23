//! Future grant atomicity cases; source only in the current phase.
use asterion_store::{Result,operative::{Budget,Limits,ReadMeter}};
use std::sync::{Arc,atomic::{AtomicBool,Ordering}};

#[test]
fn denied_optional_read_preserves_the_parent_grant()->Result<()>{
    let cancel=AtomicBool::new(false);let reads=Arc::new(ReadMeter::new(12));
    let mut limits=Limits::default();limits.work=4;limits.read_bytes=8;
    let mut optional=Budget::with_reads(limits.clone(),&cancel,reads.clone());
    optional.charge(2,3)?;
    assert!(optional.charge(3,4).is_err());
    assert_eq!((optional.work,optional.read_bytes,reads.used()),(2,3,3));
    // The failed cache inspection cannot consume bytes it never read. The
    // ordinary computation still has the actual aggregate remainder.
    let mut ordinary=Budget::with_reads(limits,&cancel,reads.clone());
    ordinary.charge(1,8)?;
    assert_eq!(reads.used(),11);
    assert!(ordinary.charge(1,1).is_err());
    assert_eq!((ordinary.work,ordinary.read_bytes,reads.used()),(1,8,11));
    Ok(())
}

#[test]
fn aggregate_exhaustion_and_cancellation_do_not_mutate_local_receipts()->Result<()>{
    let cancel=AtomicBool::new(false);let reads=Arc::new(ReadMeter::new(6));
    let mut first=Budget::with_reads(Limits::default(),&cancel,reads.clone());
    let mut second=Budget::with_reads(Limits::default(),&cancel,reads.clone());
    first.charge(1,5)?;
    assert!(second.charge(2,2).is_err());
    assert_eq!((second.work,second.read_bytes,reads.used()),(0,0,5));
    cancel.store(true,Ordering::Release);
    assert!(second.charge(1,1).is_err());
    assert_eq!((second.work,second.read_bytes,reads.used()),(0,0,5));
    Ok(())
}
