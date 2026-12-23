//! Future isolated-process fixture. Neither SQLite nor this fixture was run
//! in the source-only phase. The process grant must be configured up front.
use asterion_store::{host::{ast_configure_process_memory,ast_free,ast_open,ast_process_memory_usage},Result};
use rusqlite::ffi;

#[test]
fn actual_bundled_allocator_refuses_unadmitted_heap_growth()->Result<()>{
    assert_eq!(ast_configure_process_memory(32<<20),0);
    let admitted=unsafe{ffi::sqlite3_hard_heap_limit64(-1)};
    assert!(admitted>0 && admitted<=4<<20);
    let declined=unsafe{ffi::sqlite3_malloc64(u64::try_from(admitted)?+1)};
    assert!(declined.is_null());
    let control=unsafe{ffi::sqlite3_malloc(128)};
    assert!(!control.is_null());
    let current=unsafe{ffi::sqlite3_memory_used()};
    assert!(current>=128 && current<=admitted);
    unsafe{ffi::sqlite3_free(control)};
    let mut before=[0u64;3];
    assert_eq!(unsafe{ast_process_memory_usage(before.as_mut_ptr(),3)},0);
    assert_eq!(before,[32<<20,admitted as u64,admitted as u64]);
    // A real failed open owns a diagnostic. Nothing has to start, open or
    // mutate a package in order for its C allocation to consume the grant.
    let malformed=b"invalid JSON";
    let reply=unsafe{ast_open(malformed.as_ptr(),malformed.len())};
    assert_ne!(reply.status,0);assert!(!reply.data.is_null());
    let mut retained=[0u64;3];
    assert_eq!(unsafe{ast_process_memory_usage(retained.as_mut_ptr(),3)},0);
    assert!(retained[1]>before[1]&&retained[2]>=retained[1]);
    unsafe{ast_free(reply.data.cast(),reply.len)};
    let mut released=[0u64;3];
    assert_eq!(unsafe{ast_process_memory_usage(released.as_mut_ptr(),3)},0);
    assert_eq!(released[1],before[1]);assert!(released[2]>=retained[2]);
    Ok(())
}
