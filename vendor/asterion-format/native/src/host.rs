//! Stable host ABI. Only host-supplied paths enter the linker. Package expressions cannot open handles.
use crate::{
    scene::{render, AccessibleNode, Hit},
    session::Session,
    Result,
};
use serde_json::{json, Value};
use std::{
    borrow::Cow,
    collections::BTreeMap,
    ffi::c_void,
    panic::{catch_unwind, AssertUnwindSafe},
    path::{Path, PathBuf},
    sync::{
        atomic::{AtomicBool, AtomicU64, Ordering},
        Arc, Mutex, OnceLock,
    },
};
struct State {
    session: HostSession,
    hits: Vec<Hit>,
    semantics: Vec<AccessibleNode>,
    frame_id: u64,
    viewport:[u32;2],
}
struct Host {
    state: Mutex<State>,
    cancel: Arc<AtomicBool>,
    // Drop after the actual session. Escaped ABI replies may retain this
    // admission longer than either the registry entry or the live Host.
    process_memory: Option<Arc<ProcessReservation>>,
}
impl Host {
    fn hold_reply(&self,local:Option<Box<dyn Send>>)->Option<Box<dyn Send>>{
        hold_process_reply(&self.process_memory,local)
    }
}
fn hold_process_reply(process:&Option<Arc<ProcessReservation>>,local:Option<Box<dyn Send>>)->Option<Box<dyn Send>>{
    match process {Some(lease)=>Some(Box::new((local,lease.clone()))),None=>local}
}
enum HostSession { Legacy(Session), Native(crate::native_session::NativeSession) }
type Registry = Mutex<BTreeMap<u64, Arc<Host>>>;
static REGISTRY: OnceLock<Registry> = OnceLock::new();
static NEXT: AtomicU64 = AtomicU64::new(1);
fn handles() -> &'static Registry {
    REGISTRY.get_or_init(Default::default)
}
fn get(id: u64) -> Result<Arc<Host>> {
    handles()
        .lock()
        .map_err(|_| "E_INTERNAL")?
        .get(&id)
        .cloned()
        .ok_or_else(|| "E_HANDLE: closed".into())
}
const PROCESS_CONTROL_BYTES:u64=4096;
struct ProcessCapacity{maximum:u64,held:AtomicU64,peak:AtomicU64,require_neutral:bool}
impl ProcessCapacity{
    fn claim(&self,bytes:u64)->bool{
        if let Ok(previous)=self.held.fetch_update(Ordering::AcqRel,Ordering::Acquire,|held|
            held.checked_add(bytes).filter(|sum|*sum<=self.maximum)){
            self.peak.fetch_max(previous+bytes,Ordering::AcqRel);
            true
        }else{false}
    }
    fn release(&self,bytes:u64){
        // Callbacks must not unwind across FFI; impossible underflow is fail
        // closed rather than reopening an accidentally overdrawn allowance.
        let _=self.held.fetch_update(Ordering::AcqRel,Ordering::Acquire,|held|held.checked_sub(bytes));
    }
}
#[cfg(target_os="android")]
unsafe extern "C" fn reserve_driver_memory(state:*mut c_void,bytes:u64)->std::ffi::c_int{
    i32::from((&*state.cast::<ProcessCapacity>()).claim(bytes))
}
#[cfg(target_os="android")]
unsafe extern "C" fn release_driver_memory(state:*mut c_void,bytes:u64){
    (&*state.cast::<ProcessCapacity>()).release(bytes);
}
struct ProcessReservation{capacity:Arc<ProcessCapacity>,bytes:u64}
impl ProcessReservation{
    fn begin(capacity:Arc<ProcessCapacity>,maximum:u64)->Result<Self>{
        let prior=capacity.held.fetch_update(Ordering::AcqRel,Ordering::Acquire,|held|{
            let next=held.checked_add(capacity.maximum.checked_sub(held)?.min(maximum))?;
            (next>held).then_some(next)
        }).map_err(|_|"E_RESOURCE_EXHAUSTED: host process opening memory")?;
        let bytes=(capacity.maximum-prior).min(maximum);
        capacity.peak.fetch_max(prior+bytes,Ordering::AcqRel);
        Ok(Self{capacity,bytes})
    }
    fn resize(&mut self,bytes:u64)->Result<()>{
        if bytes>self.bytes{
            let additional=bytes-self.bytes;
            if !self.capacity.claim(additional){
                return Err("E_RESOURCE_EXHAUSTED: aggregate native host handle memory".into());
            }
        }else{self.capacity.release(self.bytes-bytes);}
        self.bytes=bytes;Ok(())
    }
}
impl Drop for ProcessReservation{
    fn drop(&mut self){self.capacity.release(self.bytes);}
}
#[derive(Default)]
struct ProcessGate{capacity:Option<Arc<ProcessCapacity>>,started:bool}
impl ProcessGate{
    fn configure(&mut self,maximum:u64)->Result<()>{
        if maximum==0{return Err("E_TYPE: positive native host process memory grant required".into());}
        if self.started||self.capacity.is_some(){return Err("E_CONFLICT: host process grant must be configured once before the first ABI open or standalone call".into());}
        self.capacity=Some(Arc::new(ProcessCapacity{maximum,held:AtomicU64::new(0),peak:AtomicU64::new(0),require_neutral:true}));Ok(())
    }
    fn start(&mut self)->Option<Arc<ProcessCapacity>>{self.started=true;self.capacity.clone()}
    #[cfg(test)]
    fn start_independent_rust_open(&mut self)->Result<()>{
        if self.start().is_some(){return Err("E_PERMISSION: configured native process memory requires the registered host opening path".into());}
        Ok(())
    }

}
static PROCESS_GATE:OnceLock<Mutex<ProcessGate>>=OnceLock::new();
fn process_gate()->&'static Mutex<ProcessGate>{PROCESS_GATE.get_or_init(Default::default)}
#[cfg(target_os="android")]
fn bind_android_process(capacity:&Arc<ProcessCapacity>)->Result<()>{
    crate::native_acceleration::bind_process_memory(
        Arc::as_ptr(capacity) as *mut c_void,reserve_driver_memory,release_driver_memory)
}
// The bundled Rust SQLite allocator has its own hard process ceiling.
// Carve it out of the parent grant before publishing that grant. Android's
// framework SQLite and mapped OS pages are not this allocator.
struct PendingSqlitePool{old_hard:i64,old_soft:i64,rollback:bool}
impl Drop for PendingSqlitePool{
    fn drop(&mut self){
        if self.rollback{unsafe{
            rusqlite::ffi::sqlite3_hard_heap_limit64(self.old_hard);
            rusqlite::ffi::sqlite3_soft_heap_limit64(self.old_soft);
        }}
    }
}
fn prepare_sqlite_pool(capacity:&ProcessCapacity)->Result<PendingSqlitePool>{
    use rusqlite::ffi;
    let (old_hard,old_soft,used)=unsafe{(
        ffi::sqlite3_hard_heap_limit64(-1),ffi::sqlite3_soft_heap_limit64(-1),ffi::sqlite3_memory_used()
    )};
    if old_hard<0||old_soft<0||used<0{return Err("E_CAPABILITY: bundled SQLite heap accounting".into());}
    let proposed=i64::try_from(capacity.maximum/8)?;
    let ceiling=if old_hard>0{old_hard.min(proposed)}else{proposed};
    if ceiling<=0||used>ceiling{return Err("E_RESOURCE_EXHAUSTED: bundled SQLite heap before native process admission".into());}
    if unsafe{ffi::sqlite3_hard_heap_limit64(ceiling)}<0{return Err("E_CAPABILITY: bundled SQLite hard heap admission".into());}
    let pending=PendingSqlitePool{old_hard,old_soft,rollback:true};
    let observed=unsafe{
        if ffi::sqlite3_hard_heap_limit64(-1)!=ceiling{false}else{
            // Confirm real allocator accounting, not an inert setting in a
            // build with SQLITE_CONFIG_MEMSTATUS disabled. Never probe with
            // a large allocation; this is a fixed 64-byte control request.
            let before=ffi::sqlite3_memory_used();
            let block=ffi::sqlite3_malloc(64);
            let during=ffi::sqlite3_memory_used();
            ffi::sqlite3_free(block);
            !block.is_null()&&during.saturating_sub(before)>=64
        }
    };
    if !observed||!capacity.claim(u64::try_from(ceiling)?){
        return Err("E_CAPABILITY: bundled SQLite heap cannot join aggregate ownership".into());
    }
    // Leave rollback armed until the accelerator binding is also admitted.
    Ok(pending)
}
fn install_process_capacity(capacity:&Arc<ProcessCapacity>)->Result<()>{
    let mut database=prepare_sqlite_pool(capacity)?;
    #[cfg(target_os="android")]
    bind_android_process(capacity)?;
    database.rollback=false;
    Ok(())
}
pub(crate) fn configure_process_memory(maximum:u64)->Result<()>{
    let mut gate=process_gate().lock().map_err(|_|"E_INTERNAL: host process grant")?;
    // Stage without publishing: after successful driver attachment there
    // are no fallible steps. The static process gate then owns this pointer
    // for the lifetime of every driver object or asynchronous callback.
    let mut pending=ProcessGate{capacity:gate.capacity.clone(),started:gate.started};
    pending.configure(maximum)?;
    if let Some(capacity)=&pending.capacity{install_process_capacity(capacity)?;}
    *gate=pending;
    Ok(())
}
#[cfg(any(test,target_os="android"))]
fn android_initial_grant(available:u64,total:u64)->Result<u64>{
    // Initial policy, not a measured working set: preserve headroom for
    // Android/other apps. A trusted host can explicitly set its own cap
    // before native activity starts. No values are inferred from the device
    // model, benchmarks, or an input package.
    let grant=(available/2).min(total/4);
    if available==0||available>total||grant<PROCESS_CONTROL_BYTES+65536{
        return Err("E_RESOURCE_EXHAUSTED: Android process memory headroom".into());
    }
    Ok(grant)
}
#[cfg(target_os="android")]
fn android_observed_capacity()->Result<(u64,u64)>{
    use std::io::Read;
    fn read_field(value:&str,name:&str)->Option<u64>{
        value.lines().find_map(|line|{
            let mut fields=line.strip_prefix(name)?.split_ascii_whitespace();
            let kib=fields.next()?.parse::<u64>().ok()?;
            (fields.next()?=="kB").then(||kib.checked_mul(1024)).flatten()
        })
    }
    let mut input=String::new();
    if std::fs::File::open("/proc/meminfo").and_then(|f|f.take(16<<10).read_to_string(&mut input)).is_ok(){
        if let (Some(available),Some(total))=(read_field(&input,"MemAvailable:"),read_field(&input,"MemTotal:")){
            return Ok((available,total));
        }
    }
    // Some Android app domains hide /proc/meminfo. The system call exposes
    // a conservative free+buffer extent rather than guessing device RAM.
    crate::native_acceleration::observed_system_memory()
}
fn start_process_admission()->Result<Option<Arc<ProcessCapacity>>>{
    let mut gate=process_gate().lock().map_err(|_|"E_INTERNAL: host process grant")?;
    #[cfg(target_os="android")]
    if gate.capacity.is_none(){
        let (available,total)=android_observed_capacity()?;
        let maximum=android_initial_grant(available,total)?;
        let capacity=Arc::new(ProcessCapacity{maximum,held:AtomicU64::new(0),peak:AtomicU64::new(0),require_neutral:false});
        install_process_capacity(&capacity)?;
        gate.capacity=Some(capacity);
    }
    Ok(gate.start())
}
#[cfg(target_os="android")]
pub(crate) fn ensure_acceleration_process_admission()->Result<()>{
    let _=start_process_admission()?;
    Ok(())
}
pub(crate) fn admit_independent_rust_open()->Result<()>{
    if start_process_admission()?.is_some(){
        return Err("E_PERMISSION: aggregate native process memory requires the registered host opening path".into());
    }
    Ok(())
}
pub(crate) struct AbiAdmission(Option<ProcessReservation>);
impl AbiAdmission{
    pub(crate) fn memory_limit(&self)->u64{self.0.as_ref().map_or(u64::MAX,|lease|lease.bytes)}
}
pub(crate) fn begin_abi_admission()->Result<AbiAdmission>{
    let capacity=start_process_admission()?;
    let allowance=crate::operative::Limits::default().memory_bytes+PROCESS_CONTROL_BYTES;
    Ok(AbiAdmission(capacity.map(|capacity|ProcessReservation::begin(capacity,allowance)).transpose()?))
}
/// Private V2 learning is admitted once per synchronous JNI slice. This is
/// a ceiling, not a byte allocation. It cannot consume the entire remaining
/// process ledger, bypass an explicit host grant or use storage as RAM.
pub(crate) fn begin_learning_admission()->Result<AbiAdmission>{
    let Some(capacity)=start_process_admission()? else{return Ok(AbiAdmission(None))};
    let remaining=capacity.maximum.saturating_sub(capacity.held.load(Ordering::Acquire));
    let available=remaining.saturating_sub(remaining/4);
    #[cfg(target_os="android")]
    let available={
        // Reobserve now, not only when the process was first initialized.
        let (free,total)=android_observed_capacity()?;
        available.min(android_initial_grant(free,total)?)
    };
    // ProcessReservation takes the smaller of this envelope and the live
    // remainder atomically. Concurrent handles never share a claimed byte.
    let lease=ProcessReservation::begin(capacity,available)?;
    if lease.bytes<16<<20{return Err("E_RESOURCE_EXHAUSTED: private learning workspace".into())}
    Ok(AbiAdmission(Some(lease)))
}
/// Public typed host controls join the same process grant as the six C
/// controls. The caller owns its returned Rust value after the handoff;
/// the admission here covers this runtime's request, effect and result.
pub(crate) fn admit_typed_operation(request:&Value,limits:&mut crate::operative::Limits)->Result<AbiAdmission>{
    let mut admission=begin_abi_admission()?;
    if let Some(lease)=&mut admission.0{
        if request.get("budget").is_none(){limits.memory_bytes=limits.memory_bytes.min(lease.bytes);}
        lease.resize(limits.memory_bytes)?;
    }
    crate::native_program::value_bytes(request,limits.memory_bytes,0)?;
    Ok(admission)
}
/// Foreign host code must hold this token across the admitted allocation
/// and its cleanup, not just across the JNI conversion subcall. Without an
/// process grant on a portable host the caller's own ceiling continues to apply.
#[cfg(target_os="android")]
pub(crate) fn admit_foreign_memory(bytes:u64)->Result<AbiAdmission>{
    admit_foreign_scope(start_process_admission()?,bytes)
}
#[cfg(target_os="android")]
pub(crate) fn admit_foreign_diagnostic(bytes:u64)->Result<AbiAdmission>{
    // A bad configure argument must not seize the first real process grant.
    let capacity=process_gate().lock().map_err(|_|"E_INTERNAL: host process grant")?.capacity.clone();
    admit_foreign_scope(capacity,bytes)
}
#[cfg(target_os="android")]
fn admit_foreign_scope(capacity:Option<Arc<ProcessCapacity>>,bytes:u64)->Result<AbiAdmission>{
    if bytes==0{return Err("E_TYPE: positive foreign host memory extent".into());}
    let lease=capacity.map(|cap|ProcessReservation::begin(cap,bytes)).transpose()?;
    if lease.as_ref().is_some_and(|grant|grant.bytes!=bytes){
        return Err("E_RESOURCE_EXHAUSTED: foreign host memory overlaps retained native state".into());
    }
    Ok(AbiAdmission(lease))
}
#[cfg(target_os="android")]
static FOREIGN_MEMORY:OnceLock<Mutex<BTreeMap<u64,AbiAdmission>>>=OnceLock::new();
#[cfg(target_os="android")]
static NEXT_FOREIGN:AtomicU64=AtomicU64::new(1);
#[cfg(target_os="android")]
pub(crate) fn retain_foreign_memory(bytes:u64)->Result<u64>{
    let lease=admit_foreign_memory(bytes.checked_add(PROCESS_CONTROL_BYTES).ok_or("E_LIMIT: retained foreign memory extent")?)?;
    let id=NEXT_FOREIGN.fetch_update(Ordering::AcqRel,Ordering::Acquire,|n|n.checked_add(1).filter(|n|*n<=i64::MAX as u64))
        .map_err(|_|"E_LIMIT: retained native foreign memory identities")?;
    FOREIGN_MEMORY.get_or_init(Default::default).lock().map_err(|_|"E_INTERNAL: retained foreign memory")?.insert(id,lease);
    Ok(id)
}
#[cfg(target_os="android")]
pub(crate) fn release_foreign_memory(id:u64){
    if let Some(registry)=FOREIGN_MEMORY.get(){
        if let Ok(mut active)=registry.lock(){active.remove(&id);}
    }
}
pub(crate) struct WireHandle{id:u64,process_memory:Option<Arc<ProcessReservation>>,delivered:bool}
impl WireHandle{
    pub(crate) fn deliver(mut self)->u64{self.delivered=true;self.id}
}
impl Drop for WireHandle{
    fn drop(&mut self){if !self.delivered{close(self.id);}}
}
pub fn open(path: &str, options: &Value) -> Result<u64> {
    // The Rust host registry is the same owner of native handles as the C
    // and JNI registries. A typed option value does not bypass shared
    // admission; nested native opens still spend their parent's Budget.
    let mut admission=begin_abi_admission()?;
    let Some(lease)=&mut admission.0 else{return open_scoped(path,options,None,None);};
    let limits=opening_limits(options,lease.bytes)?;
    let memory=limits.memory_bytes;
    let extent=crate::native_program::value_bytes(options,lease.bytes.min(memory),0)?;
    lease.resize(memory.checked_add(PROCESS_CONTROL_BYTES).ok_or("E_LIMIT: Rust native host process registry")?)?;
    let cancel=AtomicBool::new(false);
    let mut budget=crate::operative::Budget::new(limits,&cancel);
    budget.charge(extent.div_ceil(16)+1,0)?;
    open_scoped(path,options,Some((&mut budget,memory)),admission.0.map(Arc::new))
}
fn opening_limits(options:&Value,available:u64)->Result<crate::operative::Limits>{
    let mut limits=crate::native_session::NativeSession::opening_limits(options)?;
    if options.get("budget").is_none(){limits.memory_bytes=limits.memory_bytes.min(available.saturating_sub(PROCESS_CONTROL_BYTES));}
    Ok(limits)
}
fn check_compatibility_memory(lease:&Option<Arc<ProcessReservation>>,operation:&str)->Result<()>{
    if let Some(lease)=lease{
        if lease.capacity.require_neutral{return Err(format!("E_UNSUPPORTED: legacy {operation} is not admitted under the explicit neutral process grant").into());}
        // Do not run compatibility readers on a partial neutral workspace.
        // Old format internals have their own bounded envelope, not exact
        // live object accounting. Charge that envelope for the full handle.
        if lease.bytes<crate::operative::Limits::default().memory_bytes+PROCESS_CONTROL_BYTES{
            return Err("E_RESOURCE_EXHAUSTED: compatibility package needs its aggregate host allowance".into());
        }
    }
    Ok(())
}
fn open_scoped(path:&str,options:&Value,mut opening:Option<(&mut crate::operative::Budget<'_>,u64)>,
    process_memory:Option<Arc<ProcessReservation>>)->Result<u64>{
    // Format probing reads at most its fixed 32-byte prefix. Admit it before
    // opening (and before the legacy create path could mutate its target).
    if let Some((budget,_))=opening.as_mut(){budget.charge(1,32)?;}
    if let Some(create) = options.get("create") {
        check_compatibility_memory(&process_memory,"creation")?;
        if !create.is_object() || options["edit"] != true {
            return Err("E_PERMISSION: explicit edit grant required for creation".into());
        }
        let id = create["id"].as_str().ok_or("E_TYPE: package identity")?;
        let profile = create
            .get("profile")
            .map(|p| p.as_str().ok_or("E_TYPE: profile"))
            .transpose()?
            .unwrap_or("intelligence");
        crate::Package::create_blank(Path::new(path), id, profile)?;
    }
    let s=if crate::native_session::recognizes(Path::new(path))?{
        let native=match opening{
            Some((b,owner_memory))=>{
                let mut native=crate::native_session::NativeSession::open_metered(Path::new(path),options,b)?;
                // FFI copies disappear at the end of open. They narrow only
                // the admitted opening workspace, not every future request.
                native.host_limits.memory_bytes=owner_memory;
                native
            },
            None=>crate::native_session::NativeSession::open(Path::new(path),options)?,
        };
        HostSession::Native(native)
    }else{
        check_compatibility_memory(&process_memory,"opening")?;
        let dependencies = options
            .get("dependencies")
            .map(|v| serde_json::from_value::<Vec<PathBuf>>(v.clone()))
            .transpose()?
            .unwrap_or_default();
        let mut s = Session::open(Path::new(path),&dependencies,options["edit"] == true,options["wasm"] == true)?;
        s.reading = options["presentation"] != false;
        if s.reading {s.reading_home()?;}
        HostSession::Legacy(s)
    };
    let id = NEXT.fetch_add(1, Ordering::Relaxed);
    handles().lock().map_err(|_| "E_INTERNAL")?.insert(
        id,
        Arc::new(Host {
            state: Mutex::new(State {
                session: s,
                hits: vec![],
                semantics: vec![],
                frame_id:0,
                viewport:[0,0],
            }),
            cancel: Arc::new(AtomicBool::new(false)),
            process_memory,
        }),
    );
    Ok(id)
}
/// Native FFI open spends one grant from conversion/parse through the actual
/// trusted neutral open. This leaves the legacy package reader contractual
/// behavior unchanged and does not treat it as native metered I/O.
pub(crate) fn open_wire(explicit_path:Option<&str>,bytes:&[u8],source_memory:u64,transfer_work:u64,
    mut admission:AbiAdmission)->Result<WireHandle>{
    let cancel=AtomicBool::new(false);
    let mut parse=crate::operative::Limits::default();
    parse.memory_bytes=parse.memory_bytes.min(admission.memory_limit()).checked_sub(source_memory)
        .ok_or("E_RESOURCE_EXHAUSTED: FFI open input and JSON parser")?;
    parse.work=parse.work.checked_sub(transfer_work).ok_or("E_RESOURCE_EXHAUSTED: FFI open conversion and parser work")?;
    let(options,parser_work)=parse_json_metered(bytes,parse,&cancel)?;
    let path=explicit_path.or_else(||options.get("path").and_then(Value::as_str)).ok_or("E_TYPE: host package path")?;
    let limits=opening_limits(&options,admission.memory_limit())?;
    let memory=limits.memory_bytes;
    // The native opener already counts the actual options tree. Reserve the
    // extra wire, transfer and small handle-encoding copies exactly once.
    let wire_memory=(bytes.len()as u64).checked_add(source_memory)
        .and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: wire open workspace")?;
    let available=memory.checked_sub(wire_memory).filter(|n|*n>=65536).ok_or("E_RESOURCE_EXHAUSTED: FFI wire and native open workspace")?;
    let mut budget=crate::operative::Budget::new(limits,&cancel);
    budget.charge(parser_work.checked_add(transfer_work).and_then(|n|n.checked_add(8)).ok_or("E_LIMIT: FFI open work")?,0)?;
    if let Some(lease)=&mut admission.0{
        // During resizing the decoded options and all ingress copies are
        // still resident; verify their extent before shrinking the permit.
        crate::native_program::value_bytes(&options,available,0)?;
        lease.resize(memory.checked_add(PROCESS_CONTROL_BYTES).ok_or("E_LIMIT: native host process registry and control reply")?)?;
    }
    let process_memory=admission.0.map(Arc::new);
    let id=budget.with_memory_cap(available,|b|open_scoped(path,&options,Some((b,memory)),process_memory.clone()))?;
    Ok(WireHandle{id,process_memory,delivered:false})
}
#[cfg(target_os="android")]
pub(crate) fn bind_embedded_library(id:u64,port:crate::native_session::library_port::EmbeddedLibrary)->Result<()>{
    let host=get(id)?;let mut state=host.state.lock().map_err(|_|"E_INTERNAL: native host lock")?;
    match &mut state.session {
        HostSession::Native(session)=>session.bind_embedded_library(port),
        HostSession::Legacy(_)=>Err("E_UNSUPPORTED: embedded Library calls require native Asterion".into()),
    }
}

pub fn request(id: u64, q: &Value) -> Result<Value> {
    let host = get(id)?;
    let mut state = host.state.lock().map_err(|_| "E_INTERNAL")?;
    host.cancel.store(false, Ordering::Relaxed);
    request_locked(&host,&mut state,q,0,false)
}
fn request_locked(host:&Host,state:&mut State,q:&Value,wire_work:u64,projection_held:bool)->Result<Value>{
    let maximum=match &state.session{
        HostSession::Native(session)=>session.available_memory()?,
        HostSession::Legacy(_)=>crate::operative::Limits::default().memory_bytes,
    };
    let interactions=interaction_bytes(state,maximum)?;
    let _interactions=match &state.session{HostSession::Native(session)=>Some(session.reserve_external(interactions)?),HostSession::Legacy(_)=>None};
    if q["method"]=="accessibilityTree"{
        return Ok(json!({"frame":state.frame_id,"viewport":state.viewport,
            "nodes":state.semantics.iter().map(AccessibleNode::as_json).collect::<Vec<_>>() }));
    }
    let q = if q["method"]=="accessibilityAction" {
        if q["frame"].as_u64()!=Some(state.frame_id){return Err("E_CONFLICT: stale accessibility frame".into());}
        let at=usize::try_from(q["index"].as_u64().ok_or("E_TYPE")?)?;
        Cow::Owned(state.semantics.get(at).and_then(|n|n.action.clone()).ok_or("E_SCOPE: unavailable accessibility action")?)
    } else if q["method"] == "pointer" {
        if q.get("frame").is_some()&&q["frame"].as_u64()!=Some(state.frame_id){return Err("E_CONFLICT: stale pointer frame".into());}
        let x = q["x"].as_f64().ok_or("E_TYPE")? as f32;
        let y = q["y"].as_f64().ok_or("E_TYPE")? as f32;
        let start = [
            q["fromX"].as_f64().unwrap_or(x as f64) as f32,
            q["fromY"].as_f64().unwrap_or(y as f64) as f32,
        ];
        let gesture=if let Some(factor)=q.get("magnification"){
            crate::scene::zoom_gesture(&state.hits,[x,y],factor.as_f64().ok_or("E_TYPE: magnification")?,q["doubleTap"]==true)
        }else{crate::scene::gesture(&state.hits,start,[x,y])};
        let Some(action) = gesture else {
            return Ok(Value::Null);
        };
        Cow::Owned(action)
    } else {
        Cow::Borrowed(q)
    };
    let result=match &mut state.session{
        HostSession::Legacy(session)=>session.request(&q,&host.cancel)?,
        HostSession::Native(session)=>session.request_after_host(&q,host.cancel.clone(),wire_work,
            projection_held&&matches!(&q,Cow::Borrowed(_)))?,
    };
    if !matches!(
        q["method"].as_str(),
        Some("viewState" | "inspect" | "object" | "capabilities")
    ) {
        state.hits.clear();
        state.semantics.clear();
    }
    Ok(result)
}

fn interaction_bytes(state:&State,maximum:u64)->Result<u64>{
    interaction_extent(&state.hits,&state.semantics,maximum)
}
fn interaction_extent(hits:&Vec<Hit>,nodes:&Vec<AccessibleNode>,maximum:u64)->Result<u64>{
    let mut total=(hits.capacity()as u64).checked_mul(std::mem::size_of::<Hit>()as u64)
        .and_then(|n|n.checked_add((nodes.capacity()as u64).checked_mul(std::mem::size_of::<AccessibleNode>()as u64)?))
        .and_then(|n|n.checked_add(std::mem::size_of::<State>()as u64+256)).ok_or("E_LIMIT: retained host interactions")?;
    let mut add=|bytes:u64|->Result<()>{total=total.checked_add(bytes).filter(|n|*n<=maximum).ok_or("E_RESOURCE_EXHAUSTED: retained host interaction memory")?;Ok(())};
    for hit in hits{add(crate::native_program::value_bytes(&hit.action,maximum,0)?)?;}
    for node in nodes{add(node.label.capacity()as u64+64)?;if let Some(action)=&node.action{add(crate::native_program::value_bytes(action,maximum,0)?)?;}}
    if total>maximum{return Err("E_RESOURCE_EXHAUSTED: retained host interaction memory".into());}
    Ok(total)
}
fn parse_limits(state:&State)->Result<crate::operative::Limits>{
    let mut limits=match &state.session{HostSession::Native(session)=>{let mut limits=session.host_limits.clone();limits.memory_bytes=session.available_memory()?;limits},
        HostSession::Legacy(_)=>crate::operative::Limits::default()};
    limits.memory_bytes=limits.memory_bytes.checked_sub(interaction_bytes(state,limits.memory_bytes)?).ok_or("E_RESOURCE_EXHAUSTED: host request memory after interactions")?;
    Ok(limits)
}
pub(crate) fn parse_json_metered(bytes:&[u8],limits:crate::operative::Limits,cancel:&AtomicBool)->Result<(Value,u64)>{
    if bytes.len()>64<<20{return Err("E_LIMIT: host control envelope".into());}
    let maximum=limits.memory_bytes;let mut budget=crate::operative::Budget::new(limits,cancel);
    let extent=crate::operative::transactions::json_extent(bytes,&mut budget)?;
    // The admission pass meters structure; separately admit the input walk
    // and materializing pass, including large padded or escaped strings.
    budget.charge((bytes.len()as u64).div_ceil(16).checked_add(extent.div_ceil(32)).ok_or("E_LIMIT: host parser work")?,0)?;
    budget.check()?;
    let value:Value=serde_json::from_slice(bytes)?;
    if crate::native_program::value_bytes(&value,maximum,0)?.checked_add(bytes.len()as u64).is_none_or(|n|n>maximum){return Err("E_RESOURCE_EXHAUSTED: actual host control projection".into());}
    budget.check()?;Ok((value,budget.work))
}
fn parse_json(bytes:&[u8],limits:crate::operative::Limits,cancel:&AtomicBool)->Result<Value>{
    Ok(parse_json_metered(bytes,limits,cancel)?.0)
}
/// No source handle exists at standalone construction/open/control entry.
/// Its envelope uses the existing host default grant before any Value tree is
/// allocated. Per-operation resource settings remain separately validated.
pub(crate) fn parse_control(bytes:&[u8])->Result<Value>{parse_json(bytes,crate::operative::Limits::default(),&AtomicBool::new(false))}
#[cfg(any(target_os="android",test))]
#[path="native_review_wire.rs"]pub(crate) mod review_wire;
fn validate_request_extent(bytes:&[u8],q:&Value)->Result<()>{
    if bytes.len()>4<<20&&!matches!(q["method"].as_str(),Some("nativeConstruct"|"nativeStageCandidate"|"nativePublishCandidate"|"nativeTransaction"|"nativeEvolution"|"nativeTask")){
        return Err("E_LIMIT: ordinary native request".into());
    }
    Ok(())
}
/// Parse and dispatch under one session lock. A concurrent operation cannot
/// consume the retained-memory allowance between admission and materialization.
pub(crate) fn request_json(id:u64,bytes:&[u8])->Result<Value>{
    let host=get(id)?;let mut state=host.state.lock().map_err(|_|"E_INTERNAL")?;host.cancel.store(false,Ordering::Relaxed);
    let limits=parse_limits(&state)?;let(q,work)=parse_json_metered(bytes,limits.clone(),&host.cancel)?;
    validate_request_extent(bytes,&q)?;
    let input=crate::native_program::value_bytes(&q,limits.memory_bytes,0)?.checked_add(bytes.len()as u64).ok_or("E_LIMIT: live host envelope extent")?;
    let _envelope=match &state.session{HostSession::Native(session)=>Some(session.reserve_external(input)?),HostSession::Legacy(_)=>None};
    request_locked(&host,&mut state,&q,work,true)
}
/// Account for FFI ownership after dispatch returns. The reservation object
/// stays live until Java completes its copy or a C caller frees the response.
pub(crate) struct EncodedReply{
    pub(crate) bytes:Vec<u8>,
    held:Option<Box<dyn Send>>,
}
fn requested_limits(q:&Value)->Result<Option<crate::operative::Limits>>{
    use serde::Deserialize;
    q.get("params").and_then(|params|params.get("budget")).or_else(||q.get("budget"))
        .filter(|value|!value.is_null()).map(crate::operative::Limits::deserialize).transpose().map_err(Into::into)
}
fn reply_work_grant(maximum:u64,already:u64,output:u64)->Result<(u64,u64)>{
    let remaining=maximum.checked_sub(already).ok_or("E_RESOURCE_EXHAUSTED: host parser exhausted request work")?;
    // Allow at most one eighth of the remaining work for counting, encoding
    // and crossing the wire. Compute the byte ceiling before dispatch so a
    // reply cannot spend unadmitted work after an irreversible effect.
    let transfer=(remaining/8).min(output.div_ceil(16).saturating_add(2));
    let bytes=transfer.checked_sub(2).and_then(|n|n.checked_mul(16)).ok_or("E_RESOURCE_EXHAUSTED: host reply encoding work")?;
    if bytes==0{return Err("E_RESOURCE_EXHAUSTED: host reply encoding work".into());}
    Ok((transfer,output.min(bytes)))
}
/// Count the real serde JSON representation (without Unicode normalization),
/// then encode into an admitted buffer. Dispatch, retained-state admission and
/// serialization share both the work grant and the same session lock.
pub(crate) fn request_encoded(id:u64,bytes:&[u8],transfer_copies:u64)->Result<EncodedReply>{
    let host=get(id)?;let mut state=host.state.lock().map_err(|_|"E_INTERNAL")?;host.cancel.store(false,Ordering::Relaxed);
    request_encoded_locked(&host,&mut state,bytes,transfer_copies,0,0,validate_request_extent)
}
#[cfg(target_os="android")]
pub(crate) fn request_encoded_transfer(id:u64,source_memory:u64,transfer_work:u64,
    convert:impl FnOnce()->Result<String>)->Result<EncodedReply>{
    let host=get(id)?;let mut state=host.state.lock().map_err(|_|"E_INTERNAL")?;host.cancel.store(false,Ordering::Relaxed);
    let limits=parse_limits(&state)?;
    if source_memory>limits.memory_bytes||transfer_work>limits.work{return Err("E_RESOURCE_EXHAUSTED: JNI input conversion grant".into());}
    let text=convert()?;
    // Charge peak conversion extent while materializing. Keep a conservative
    // charge for the JNI input when the response crosses the boundary too.
    request_encoded_locked(&host,&mut state,text.as_bytes(),6,source_memory,transfer_work,validate_request_extent)
}
fn request_encoded_locked(host:&Host,state:&mut State,bytes:&[u8],transfer_copies:u64,
    source_memory:u64,transfer_work:u64,validate:impl FnOnce(&[u8],&Value)->Result<()>)->Result<EncodedReply>{
    if !(1..=6).contains(&transfer_copies){return Err("E_INTERNAL: host response transfer allowance".into());}
    let limits=parse_limits(state)?;
    let mut parser_limits=limits.clone();
    parser_limits.memory_bytes=parser_limits.memory_bytes.checked_sub(source_memory).ok_or("E_RESOURCE_EXHAUSTED: FFI input and parser memory")?;
    parser_limits.work=parser_limits.work.checked_sub(transfer_work).ok_or("E_RESOURCE_EXHAUSTED: FFI input and parser work")?;
    let(q,parse_work)=parse_json_metered(bytes,parser_limits,&host.cancel)?;
    validate(bytes,&q)?;
    let reply_maximum=match q.get("maximumReplyBytes"){
        Some(value)=>value.as_u64().filter(|bytes|*bytes>0).ok_or("E_TYPE: positive host reply transfer grant")?,None=>u64::MAX,
    };
    let requested=requested_limits(&q)?;
    let work=requested.as_ref().map_or(limits.work,|grant|grant.work.min(limits.work));
    let output=requested.as_ref().map_or(limits.output_bytes,|grant|grant.output_bytes.min(limits.output_bytes)).min(reply_maximum);
    let input_work=parse_work.checked_add(transfer_work).ok_or("E_LIMIT: host envelope work")?;
    let(reply_work,output)=reply_work_grant(work,input_work,output)?;
    let input=crate::native_program::value_bytes(&q,limits.memory_bytes,0)?.checked_add(bytes.len()as u64)
        .and_then(|n|n.checked_add(source_memory)).ok_or("E_LIMIT: live host envelope extent")?;
    let requested_memory=requested.as_ref().map(|grant|grant.memory_bytes.checked_sub(input)
        .ok_or("E_RESOURCE_EXHAUSTED: requested FFI memory grant")).transpose()?;
    let _envelope=match &state.session{HostSession::Native(session)=>Some(session.reserve_external(input)?),HostSession::Legacy(_)=>None};
    let collection_step=q["method"]=="nativeCollection"&&q["operation"]=="advance";
    if collection_step&&(output<1024||parse_limits(&state)?.memory_bytes.min(requested_memory.unwrap_or(u64::MAX))<32<<10){
        return Err("E_RESOURCE_EXHAUSTED: stage checkpoint receipt policy".into());
    }
    let result=request_locked(host,state,&q,input_work.checked_add(reply_work).ok_or("E_LIMIT: host wire work")?,true)?;
    let durable=collection_step&&result["checkpointDurable"]==true&&result["checkpoint"].as_str().is_some_and(|digest|
        digest.len()==64&&digest.bytes().all(|byte|byte.is_ascii_hexdigit()));
    // A canceled response must not erase the identity of an already
    // retained collection checkpoint. No additional operation is promoted.
    let reporting=AtomicBool::new(false);
    let response_cancel=if durable{&reporting}else{host.cancel.as_ref()};
    let available=match &state.session{
        HostSession::Native(_)=>parse_limits(state)?.memory_bytes,
        HostSession::Legacy(_)=>limits.memory_bytes.checked_sub(input).ok_or("E_RESOURCE_EXHAUSTED: host retained input")?,
    }.min(requested_memory.unwrap_or(u64::MAX));
    let tree=crate::native_program::value_bytes(&result,available,0)?;
    let available=available.checked_sub(tree).and_then(|size|size.checked_sub(4096)).ok_or("E_RESOURCE_EXHAUSTED: host response tree and serialization scratch")?;
    let maximum=(available/transfer_copies).min(output);
    let extent=count_json(&result,maximum,response_cancel)?;
    // The extra JNI input amount remains charged until the Java copy returns.
    // It is already charged by the envelope during serialization; split the
    // accounting at the lock boundary rather than reserving it twice.
    let transfer=(extent as u64).checked_mul(transfer_copies).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: FFI reply copy extent")?;
    let _tree=match &state.session{HostSession::Native(session)=>Some(session.reserve_external(tree)?),HostSession::Legacy(_)=>None};
    let mut held=match &state.session{HostSession::Native(session)=>Some(session.reserve_external(transfer)?),HostSession::Legacy(_)=>None};
    let bytes=encode_json(&result,extent,response_cancel)?;
    drop(result);drop(q);drop(_tree);
    if transfer_copies==1{if let Some(token)=&mut held{token.shrink(extent as u64+256)?;}}
    let mut input_held=_envelope;
    if let Some(token)=&mut input_held{token.shrink(source_memory)?;}
    let held=match (held,input_held){
        (Some(reply),input)=>Some(Box::new((reply,input)) as Box<dyn Send>),_=>None,
    };
    Ok(EncodedReply{bytes,held:host.hold_reply(held)})
}
pub(crate) fn count_json(result:&Value,maximum:u64,cancel:&AtomicBool)->Result<usize>{
    struct Count<'a>{bytes:u64,maximum:u64,cancel:&'a AtomicBool}
    impl std::io::Write for Count<'_>{
        fn write(&mut self,bytes:&[u8])->std::io::Result<usize>{
            if self.cancel.load(Ordering::Acquire){return Err(std::io::Error::other("E_CANCELLED: host response encoding"));}
            self.bytes=self.bytes.checked_add(bytes.len()as u64).filter(|sum|*sum<=self.maximum)
                .ok_or_else(||std::io::Error::other("E_RESOURCE_EXHAUSTED: host encoded response grant"))?;Ok(bytes.len())
        }
        fn flush(&mut self)->std::io::Result<()>{Ok(())}
    }
    let mut count=Count{bytes:0,maximum,cancel};serde_json::to_writer(&mut count,result)?;
    Ok(usize::try_from(count.bytes)?)
}
pub(crate) fn encode_json(result:&Value,extent:usize,cancel:&AtomicBool)->Result<Vec<u8>>{
    struct Encode<'a>{bytes:Vec<u8>,maximum:usize,cancel:&'a AtomicBool}
    impl std::io::Write for Encode<'_>{
        fn write(&mut self,bytes:&[u8])->std::io::Result<usize>{
            if self.cancel.load(Ordering::Acquire){return Err(std::io::Error::other("E_CANCELLED: host response encoding"));}
            if self.bytes.len().checked_add(bytes.len()).is_none_or(|sum|sum>self.maximum){return Err(std::io::Error::other("E_INTEGRITY: response encoding exceeded actual count"));}
            self.bytes.extend_from_slice(bytes);Ok(bytes.len())
        }
        fn flush(&mut self)->std::io::Result<()>{Ok(())}
    }
    let mut encoded=Encode{bytes:Vec::new(),maximum:extent,cancel};encoded.bytes.try_reserve_exact(extent)?;
    if encoded.bytes.capacity()>extent{return Err("E_RESOURCE_EXHAUSTED: actual FFI reply buffer capacity".into());}
    serde_json::to_writer(&mut encoded,result)?;
    if encoded.bytes.len()!=extent{return Err("E_INTEGRITY: response encoding disagrees with actual count".into());}
    Ok(encoded.bytes)
}
fn frame_extent(w:u32,h:u32)->Result<u64>{
    u64::from(w).checked_mul(u64::from(h)).and_then(|n|n.checked_mul(4)).ok_or_else(||"E_LIMIT: FFI viewport extent".into())
}
fn frame_owned_locked<T>(host:&Host,state:&mut State,w:u32,h:u32,foreign_scratch:u64,
    consume:impl FnOnce(EncodedReply,&AtomicBool)->Result<T>)->Result<T>{
    let extent=frame_extent(w,h)?;
    let available=parse_limits(state)?.memory_bytes;
    if extent.checked_add(foreign_scratch).is_none_or(|n|n>available){return Err("E_RESOURCE_EXHAUSTED: pixels and FFI output transfer".into());}
    let old_interactions=match &state.session{
        HostSession::Native(session)=>interaction_bytes(state,session.available_memory()?)?,
        HostSession::Legacy(_)=>interaction_bytes(state,crate::operative::Limits::default().memory_bytes)?,
    };
    let transfer=match &state.session{
        HostSession::Native(session)=>Some(session.reserve_external(old_interactions.checked_add(foreign_scratch).ok_or("E_LIMIT: FFI viewport transfer")?)?),
        HostSession::Legacy(_)=>None,
    };
    let result=match &state.session{
        HostSession::Legacy(session)=>render(session,w,h,&host.cancel)?,
        HostSession::Native(session)=>crate::neutral_view::render(session,w,h,&host.cancel)?,
    };
    let bytes=result.pixels.take();
    if bytes.len()as u64!=extent{return Err("E_INTEGRITY: rendered FFI frame extent".into());}
    let pixels=(bytes.capacity()as u64).checked_add(256).ok_or("E_LIMIT: resident FFI pixels")?;
    let replacement=interaction_extent(&result.hits,&result.semantics,available)?;
    let peak=pixels.checked_add(replacement).ok_or("E_LIMIT: new viewport and FFI response")?;
    let (pixels_held,replacement_held)=match &state.session{
        HostSession::Native(session)=>{
            if peak>session.available_memory()?{return Err("E_RESOURCE_EXHAUSTED: new viewport and FFI response".into());}
            (Some(session.reserve_external(pixels)?),Some(session.reserve_external(replacement)?))
        },
        HostSession::Legacy(_)=> (None,None),
    };
    if host.cancel.load(Ordering::Acquire){return Err("E_CANCELLED: viewport promotion".into());}
    // Keep old interactions and their charge until the actual transfer
    // succeeds. No failed JNI copy promotes a new accessibility frame.
    let returned=consume(EncodedReply{bytes,held:host.hold_reply(pixels_held.map(|token|Box::new(token) as Box<dyn Send>))},&host.cancel)?;
    if host.cancel.load(Ordering::Acquire){return Err("E_CANCELLED: viewport promotion".into());}
    state.hits=result.hits;
    state.semantics=result.semantics;
    state.frame_id=state.frame_id.wrapping_add(1);
    state.viewport=[w,h];
    drop(replacement_held);drop(transfer);
    Ok(returned)
}
fn frame_owned(id:u64,w:u32,h:u32)->Result<EncodedReply>{
    let host=get(id)?;let mut state=host.state.lock().map_err(|_|"E_INTERNAL")?;
    host.cancel.store(false,Ordering::Relaxed);
    frame_owned_locked(&host,&mut state,w,h,0,|output,_|Ok(output))
}
pub fn frame(id:u64,w:u32,h:u32)->Result<Vec<u8>>{Ok(frame_owned(id,w,h)?.bytes)}
#[cfg(target_os="android")]
pub(crate) fn frame_transfer<T>(id:u64,w:u32,h:u32,transfer:impl FnOnce(&[u8],&AtomicBool)->Result<T>)->Result<T>{
    let host=get(id)?;let mut state=host.state.lock().map_err(|_|"E_INTERNAL")?;
    host.cancel.store(false,Ordering::Relaxed);
    let extent=frame_extent(w,h)?;
    let _=i32::try_from(extent/4)?;
    let additional=extent.checked_add(32768).ok_or("E_LIMIT: JNI ARGB buffer and transfer block")?;
    frame_owned_locked(&host,&mut state,w,h,additional,|output,cancel|transfer(&output.bytes,cancel))
}
fn range_owned_locked(host:&Host,state:&State,name:&str,start:u64,end:u64,foreign_scratch:u64)->Result<EncodedReply>{
    let size=end.checked_sub(start).ok_or("E_RANGE: reversed resource interval")?;
    let available=parse_limits(state)?.memory_bytes;
    if size.checked_add(foreign_scratch).is_none_or(|n|n>available){return Err("E_RESOURCE_EXHAUSTED: resource range and FFI output transfer".into());}
    let transfer=match &state.session{HostSession::Native(session)=>Some(session.reserve_external(foreign_scratch)?),HostSession::Legacy(_)=>None};
    let bytes=match &state.session{
        HostSession::Legacy(session)=>{
            let mut limits=crate::operative::Limits::default();
            limits.memory_bytes=available.checked_sub(foreign_scratch).ok_or("E_RESOURCE_EXHAUSTED: compatibility resource transfer")?;
            let mut budget=crate::operative::Budget::new(limits,&host.cancel);
            budget.charge(foreign_scratch.div_ceil(16),0)?;
            session.resource_bounded(name,start,end,&mut budget)?
        },
        HostSession::Native(session)=>{
            let mut limits=session.host_limits.clone();limits.memory_bytes=parse_limits(state)?.memory_bytes;
            let mut budget=crate::operative::Budget::new(limits,&host.cancel);
            budget.charge(foreign_scratch.div_ceil(16),0)?;
            session.resource_bounded(name,start,end,&mut budget)?
        },
    };
    if bytes.len()as u64!=size{return Err("E_INTEGRITY: resource FFI range extent".into());}
    let retained=(bytes.capacity()as u64).checked_add(256).ok_or("E_LIMIT: resident FFI range")?;
    if retained>parse_limits(state)?.memory_bytes{return Err("E_RESOURCE_EXHAUSTED: actual FFI range extent".into());}
    let held=match &state.session{
        HostSession::Native(session)=>Some(Box::new((session.reserve_external(retained)?,transfer)) as Box<dyn Send>),
        HostSession::Legacy(_)=>None,
    };
    if host.cancel.load(Ordering::Acquire){return Err("E_CANCELLED: resource range transfer".into());}
    Ok(EncodedReply{bytes,held:host.hold_reply(held)})
}
fn range_owned(id:u64,name:&str,start:u64,end:u64)->Result<EncodedReply>{
    let host=get(id)?;let state=host.state.lock().map_err(|_|"E_INTERNAL")?;
    host.cancel.store(false,Ordering::Relaxed);range_owned_locked(&host,&state,name,start,end,0)
}
pub fn range(id:u64,name:&str,start:u64,end:u64)->Result<Vec<u8>>{Ok(range_owned(id,name,start,end)?.bytes)}
#[cfg(target_os="android")]
pub(crate) fn range_transfer<T>(id:u64,name_memory:u64,start:u64,end:u64,
    convert:impl FnOnce()->Result<String>,transfer:impl FnOnce(&[u8])->Result<T>)->Result<T>{
    let host=get(id)?;let state=host.state.lock().map_err(|_|"E_INTERNAL")?;
    host.cancel.store(false,Ordering::Relaxed);
    let size=end.checked_sub(start).ok_or("E_RANGE: reversed JNI resource interval")?;
    let _=i32::try_from(size)?;
    let additional=size.checked_add(4096).ok_or("E_LIMIT: JNI resource byte array")?;
    let available=parse_limits(&state)?.memory_bytes;
    if additional.checked_add(name_memory).is_none_or(|peak|peak>available){
        return Err("E_RESOURCE_EXHAUSTED: JNI range name and response memory".into());
    }
    let _name=match &state.session{
        HostSession::Native(session)=>Some(session.reserve_external(name_memory)?),HostSession::Legacy(_)=>None,
    };
    let name=convert()?;
    let output=range_owned_locked(&host,&state,&name,start,end,additional)?;
    transfer(&output.bytes)
}
fn object_frame_owned_locked(host:&Host,state:&State,q:&Value,wire_bytes:u64,w:u32,h:u32)->Result<EncodedReply>{
    let extent=frame_extent(w,h)?;
    let available=parse_limits(state)?.memory_bytes;
    let input=crate::native_program::value_bytes(q,available,0)?.checked_add(wire_bytes).ok_or("E_LIMIT: FFI object viewport input")?;
    if extent.checked_add(input).is_none_or(|n|n>available){return Err("E_RESOURCE_EXHAUSTED: object viewport input and pixels".into());}
    let HostSession::Native(session)=&state.session else{return Err("E_UNSUPPORTED: native object viewport requires a neutral file".into());};
    let held=interaction_bytes(state,session.available_memory()?)?.checked_add(input).ok_or("E_LIMIT: FFI object viewport and interactions")?;
    let _input=session.reserve_external(held)?;
    let crate::scene::Frame{pixels:surface,hits,semantics,diagnostic}=session.render_object(q,w,h,&host.cancel)?;
    let bytes=surface.take();
    if bytes.len()as u64!=extent{return Err("E_INTEGRITY: rendered object FFI frame extent".into());}
    drop((hits,semantics,diagnostic));
    let pixels=(bytes.capacity()as u64).checked_add(256).ok_or("E_LIMIT: resident FFI object pixels")?;
    let reply=session.reserve_external(pixels)?;
    if host.cancel.load(Ordering::Acquire){return Err("E_CANCELLED: object viewport transfer".into());}
    Ok(EncodedReply{bytes,held:host.hold_reply(Some(Box::new(reply)))})
}
pub fn object_frame(id:u64,q:&Value,w:u32,h:u32)->Result<Vec<u8>>{
    let host=get(id)?;let state=host.state.lock().map_err(|_|"E_INTERNAL")?;
    host.cancel.store(false,Ordering::Relaxed);
    Ok(object_frame_owned_locked(&host,&state,q,0,w,h)?.bytes)
}
fn object_frame_json(id:u64,bytes:&[u8],w:u32,h:u32)->Result<EncodedReply>{
    if bytes.len()>4<<20{return Err("E_LIMIT: native viewport envelope".into());}
    let host=get(id)?;let state=host.state.lock().map_err(|_|"E_INTERNAL")?;
    host.cancel.store(false,Ordering::Relaxed);
    let q=parse_json(bytes,parse_limits(&state)?,&host.cancel)?;
    object_frame_owned_locked(&host,&state,&q,bytes.len()as u64,w,h)
}
/// JNI retained-object viewport: use the same pinned renderer as the browser.
#[cfg(target_os="android")]
pub(crate) fn object_frame_transfer<T>(id:u64,bytes:&[u8],w:u32,h:u32,wire_memory:u64,
    transfer:impl FnOnce(&[u8],&AtomicBool)->Result<T>)->Result<T>{
    if bytes.len()>4<<20{return Err("E_LIMIT: native viewport envelope".into());}
    let host=get(id)?;let state=host.state.lock().map_err(|_|"E_INTERNAL")?;
    host.cancel.store(false,Ordering::Relaxed);
    let extent=frame_extent(w,h)?;let _=i32::try_from(extent/4)?;
    let available=parse_limits(&state)?.memory_bytes;
    let additional=extent.checked_add(wire_memory).and_then(|n|n.checked_add(32768)).ok_or("E_LIMIT: JNI object viewport transfer")?;
    if extent.checked_add(additional).is_none_or(|n|n>available){return Err("E_RESOURCE_EXHAUSTED: object viewport and Java pixel buffer".into());}
    let HostSession::Native(session)=&state.session else{return Err("E_UNSUPPORTED: native object viewport".into());};
    let _transfer=session.reserve_external(additional)?;
    let q=parse_json(bytes,parse_limits(&state)?,&host.cancel)?;
    let result=object_frame_owned_locked(&host,&state,&q,bytes.len()as u64,w,h)?;
    transfer(&result.bytes,&host.cancel)
}
pub fn close(id: u64) {
    if let Ok(mut r) = handles().lock() {
        if let Some(h) = r.remove(&id) {
            h.cancel.store(true, Ordering::Relaxed)
        }
    }
}
pub fn cancel(id: u64) {
    if let Ok(h) = get(id) {
        h.cancel.store(true, Ordering::Relaxed)
    }
}
#[repr(C)]
pub struct AstBuffer {
    pub data: *mut u8,
    pub len: usize,
    pub status: i32,
}
struct CAllocation{_bytes:Vec<u8>,_grant:Option<Box<dyn Send>>}
static BUFFERS:OnceLock<Mutex<BTreeMap<usize,CAllocation>>>=OnceLock::new();
fn buffers()->&'static Mutex<BTreeMap<usize,CAllocation>>{BUFFERS.get_or_init(Default::default)}
fn buffer_reply(mut reply:EncodedReply,status:i32)->AstBuffer{
    if reply.bytes.is_empty(){return AstBuffer{data:std::ptr::null_mut(),len:0,status};}
    let out=AstBuffer{data:reply.bytes.as_mut_ptr(),len:reply.bytes.len(),status};
    match buffers().lock(){
        Ok(mut buffers)=>{buffers.insert(out.data as usize,CAllocation{_bytes:reply.bytes,_grant:reply.held});out},
        Err(_)=>AstBuffer{data:std::ptr::null_mut(),len:0,status:1},
    }
}
const DIAGNOSTIC_BYTES:usize=4096;
fn report_c_diagnostic(message:&dyn std::fmt::Display)->AstBuffer{
    // A caller can retain or repeat diagnostic replies just like success
    // buffers. Admit the actual bounded response even if the request has no
    // open handle, or its existing handle was revoked before the error.
    let capacity=match start_process_admission(){Ok(grant)=>grant,Err(_)=>return no_error_buffer()};
    let lease=match capacity.map(|owner|ProcessReservation::begin(owner,PROCESS_CONTROL_BYTES+DIAGNOSTIC_BYTES as u64)).transpose(){
        Ok(token)=>token,Err(_)=>return no_error_buffer(),
    };
    let grant=AbiAdmission(lease);
    let extent=grant.memory_limit().saturating_sub(PROCESS_CONTROL_BYTES).min(DIAGNOSTIC_BYTES as u64);
    if extent==0{return no_error_buffer();}
    match bounded_wire_error(message,extent as usize){
        Ok(bytes)=>finish_standalone_reply(bytes,1,grant),
        Err(_)=>no_error_buffer(),
    }
}
fn guard_reply(f:impl FnOnce()->Result<EncodedReply>)->AstBuffer{
    let response=catch_unwind(AssertUnwindSafe(||match catch_unwind(AssertUnwindSafe(f)){
        Ok(Ok(reply))=>buffer_reply(reply,0),
        Ok(Err(error))=>report_c_diagnostic(&error),
        Err(_)=>report_c_diagnostic(&"E_INTERNAL: panic"),
    }));
    response.unwrap_or_else(|_|no_error_buffer())
}
fn no_error_buffer()->AstBuffer{AstBuffer{data:std::ptr::null_mut(),len:0,status:1}}
pub(crate) fn bounded_wire_error(message:&dyn std::fmt::Display,limit:usize)->Result<Vec<u8>>{
    use std::fmt::Write;
    struct Text{bytes:Vec<u8>,limit:usize}
    impl Write for Text{
        fn write_str(&mut self,text:&str)->std::fmt::Result{
            let mut size=text.len().min(self.limit-self.bytes.len());
            while !text.is_char_boundary(size){size-=1;}
            self.bytes.extend_from_slice(&text.as_bytes()[..size]);
            if size==text.len(){Ok(())}else{Err(std::fmt::Error)}
        }
    }
    let mut bytes=Vec::new();bytes.try_reserve_exact(limit)?;
    if bytes.capacity()>limit{return Err("E_RESOURCE_EXHAUSTED: actual host error buffer capacity".into());}
    let mut text=Text{bytes,limit};let _=write!(&mut text,"{message}");Ok(text.bytes)
}
fn finish_standalone_reply(bytes:Vec<u8>,status:i32,admission:AbiAdmission)->AstBuffer{
    if bytes.is_empty()&&status!=0{return no_error_buffer();}
    let held=if let Some(mut lease)=admission.0{
        let Some(retained)=(bytes.capacity()as u64).checked_add(PROCESS_CONTROL_BYTES) else{return no_error_buffer();};
        if retained>lease.bytes||lease.resize(retained).is_err(){return no_error_buffer();}
        Some(Box::new(lease) as Box<dyn Send>)
    }else{None};
    buffer_reply(EncodedReply{bytes,held},status)
}
fn guard_standalone(f:impl FnOnce(&mut AbiAdmission)->Result<Vec<u8>>)->AstBuffer{
    let result=catch_unwind(AssertUnwindSafe(||{
        let mut admission=match begin_abi_admission(){Ok(grant)=>grant,Err(_)=>return no_error_buffer()};
        let error=match catch_unwind(AssertUnwindSafe(||f(&mut admission))){
            Ok(Ok(bytes))=>return finish_standalone_reply(bytes,0,admission),
            Ok(Err(error))=>Some(error),Err(_)=>None,
        };
        let standard="E_INTERNAL: panic";
        let message:&dyn std::fmt::Display=match &error{Some(error)=>error,None=>&standard};
        let bytes=if admission.0.is_none(){message.to_string().into_bytes()}else{
            let bound=admission.memory_limit().saturating_sub(PROCESS_CONTROL_BYTES).min(PROCESS_CONTROL_BYTES);
            let Ok(bytes)=bounded_wire_error(message,bound as usize) else{return no_error_buffer()};
            bytes
        };
        drop(error);
        finish_standalone_reply(bytes,1,admission)
    }));
    match result{Ok(reply)=>reply,Err(_)=>no_error_buffer()}
}
unsafe fn input<'a>(data: *const u8, len: usize) -> Result<&'a str> {
    if len > 4 << 20 || data.is_null() {
        return Err("E_LIMIT: input".into());
    }
    Ok(std::str::from_utf8(std::slice::from_raw_parts(data, len))?)
}
#[no_mangle]
pub extern "C" fn ast_abi_version() -> u32 {
    1
}
/// Trusted embedding application only. A nonzero status rejects the grant.
#[no_mangle]
pub extern "C" fn ast_configure_process_memory(maximum_bytes:u64)->i32{
    match catch_unwind(AssertUnwindSafe(||configure_process_memory(maximum_bytes))){
        Ok(Ok(()))=>0,_=>1,
    }
}
pub(crate) fn process_memory_usage()->Result<Option<[u64;3]>>{
    let capacity=process_gate().lock().map_err(|_|"E_INTERNAL: host process grant")?.capacity.clone();
    Ok(capacity.map(|owner|{
        let live=owner.held.load(Ordering::Acquire);
        // The allocating thread may not yet have published the same step
        // to the peak counter. Never report a peak below observed live.
        let peak=owner.peak.load(Ordering::Acquire).max(live);
        [owner.maximum,live,peak]
    }))
}
/// Host-only observation. These are admitted bytes (including conservative
/// envelopes), not RSS, physical pages, opaque vendor/mixer bytes or proof
/// that an independent runtime qualification was executed.
#[no_mangle]
pub unsafe extern "C" fn ast_process_memory_usage(out:*mut u64,count:usize)->i32{
    if out.is_null()||count!=3{return 1;}
    match catch_unwind(AssertUnwindSafe(process_memory_usage)){
        Ok(Ok(Some(values)))=>{std::ptr::copy_nonoverlapping(values.as_ptr(),out,3);0},
        Ok(Ok(None))=>2,
        _=>1,
    }
}
/// On success returns UTF-8 JSON with the handle. All C allocations use ast_free.
#[no_mangle]
pub unsafe extern "C" fn ast_open(data: *const u8, len: usize) -> AstBuffer {
    let result=catch_unwind(AssertUnwindSafe(||->Result<AstBuffer>{
        let admission=begin_abi_admission()?;
        let opened=open_wire(None,input(data,len)?.as_bytes(),0,0,admission)?;
        let bytes=serde_json::to_vec(&json!({"handle":opened.id}))?;
        let held=hold_process_reply(&opened.process_memory,None);
        let wire=buffer_reply(EncodedReply{bytes,held},0);
        // Keep the handle only after the C ownership table received its reply.
        if wire.status==0{opened.deliver();}
        Ok(wire)
    }));
    catch_unwind(AssertUnwindSafe(||match result{
        Ok(Ok(wire))=>wire,Ok(Err(error))=>report_c_diagnostic(&error),
        Err(_)=>report_c_diagnostic(&"E_INTERNAL: panic"),
    })).unwrap_or_else(|_|no_error_buffer())
}
#[no_mangle]
pub unsafe extern "C" fn ast_request(id: u64, data: *const u8, len: usize) -> AstBuffer {
    guard_reply(||{
        if data.is_null()||len>64<<20{return Err("E_LIMIT: host request envelope".into());}
        request_encoded(id,std::slice::from_raw_parts(data,len),1)
    })
}
/// No session owns these host-authorized controls. Keep the existing default
/// pre-parse guard, then account for ingress, the dispatched operation and
/// its ABI response in the host-supplied operation budget.
const COMPLETION_WIRE:u64=1024;
const COMPLETION_MEMORY:u64=16<<10;
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub(crate) enum WireEffect{
    Construct,StageCandidate,PublishCandidate,JournalInit,JournalCoordinator,JournalPrepare,JournalDecide,
    JournalAcceptDecision,JournalRecover,TaskSubmit,TaskResume,TaskPause,TaskCancel,TaskInvalidate,TaskSourceWithdrawal,TaskRecover,
    EvolutionAllocate,EvolutionEvaluate,
}
impl WireEffect{
    pub(crate) fn journal(q:&Value)->Option<Self>{
        match q["operation"].as_str()?{
            "initialize"=>Some(Self::JournalInit),"recordCoordinator"=>Some(Self::JournalCoordinator),
            "prepare"=>Some(Self::JournalPrepare),"decide"=>Some(Self::JournalDecide),
            "attestDecisionAcceptance"=>Some(Self::JournalAcceptDecision),"recover"=>Some(Self::JournalRecover),_=>None,
        }
    }
    pub(crate) fn task(q:&Value)->Option<Self>{
        match q["operation"].as_str()?{
            "submit"=>Some(Self::TaskSubmit),"resume"=>Some(Self::TaskResume),"pause"=>Some(Self::TaskPause),
            "cancel"=>Some(Self::TaskCancel),"invalidate"=>Some(Self::TaskInvalidate),"invalidateSource"=>Some(Self::TaskSourceWithdrawal),
            "recover"=>Some(Self::TaskRecover),_=>None,
        }
    }
    pub(crate) fn evolution(q:&Value)->Option<Self>{
        match q["operation"].as_str()?{"allocate"=>Some(Self::EvolutionAllocate),"evaluate"=>Some(Self::EvolutionEvaluate),_=>None}
    }
    fn name(self)->&'static str{
        match self{Self::Construct=>"construct",Self::StageCandidate=>"stageCandidate",Self::PublishCandidate=>"publishCandidate",
            Self::JournalInit=>"initialize",Self::JournalCoordinator=>"recordCoordinator",Self::JournalPrepare=>"prepare",
            Self::JournalDecide=>"decide",Self::JournalAcceptDecision=>"attestDecisionAcceptance",Self::JournalRecover=>"recoverTransaction",
            Self::TaskSubmit=>"submit",Self::TaskResume=>"resume",Self::TaskPause=>"pause",Self::TaskCancel=>"cancel",
            Self::TaskInvalidate=>"invalidate",Self::TaskSourceWithdrawal=>"invalidateSource",Self::TaskRecover=>"recoverTask",
            Self::EvolutionAllocate=>"allocate",Self::EvolutionEvaluate=>"evaluate"}
    }
}
/// Copy only bounded, verified-by-the-completed-operation identifiers.
/// Never echo arbitrary messages, reasons, reviews, file paths or state trees.
fn compact_completed(effect:WireEffect,q:&Value,result:&Value)->Option<Value>{
    use WireEffect::*;
    fn token(v:&Value)->Option<&str>{
        v.as_str().filter(|s|!s.is_empty()&&s.len()<=160&&s.bytes().all(|b|b.is_ascii_alphanumeric()||matches!(b,b'-'|b'_'|b':')))
    }
    fn decision(v:&Value)->Option<&'static str>{match v.as_str()?{"commit"=>Some("commit"),"abort"=>Some("abort"),_=>None}}
    if result["protocol"]=="asterion.host-completion/1"&&result["operation"]==effect.name(){
        crate::native_program::value_bytes(result,COMPLETION_MEMORY/2,0).ok()?;
        return Some(result.clone());
    }
    let mut compact=match effect{
        Construct if result["nativeProfileValid"]==true&&result["closureVerified"]==true=>
            json!({"durable":"revision","namespace":token(&result["namespace"])?,"revision":token(&result["revision"])?,
                "manifestChunk":token(&result["manifestChunk"])?,"published":true}),
        StageCandidate if result["state"]=="private_unpublished_candidate"&&result["published"]==false=>
            json!({"durable":"private-candidate","namespace":token(&result["namespace"])?,"revision":token(&result["revision"])?,
                "candidateSha256":token(&result["candidateSha256"])?,"candidateBytes":result["candidateBytes"].as_u64()?,"published":false}),
        PublishCandidate if result["published"]==true&&result["byteIdenticalToReviewedCandidate"]==true=>
            json!({"durable":"publication","namespace":token(&result["namespace"])?,"revision":token(&result["revision"])?,
                "manifestChunk":token(&result["manifestChunk"])?,"sha256":token(&result["sha256"])?,"published":true}),
        JournalInit if result["epoch"].as_u64().is_some()&&result["transaction"].is_null()=>
            json!({"durable":"journal-initialized","epoch":result["epoch"].as_u64()?}),
        JournalPrepare if result["status"]=="prepared"&&result["published"]==false=>
            json!({"durable":"prepare","transaction":token(&result["transaction"])?,
                "proposalDigest":token(&result["proposalDigest"])?,"published":false}),
        JournalCoordinator if result["durable"]==true=>
            json!({"durable":"coordinator-decision","transaction":token(&result["transaction"])?,"decision":decision(&result["decision"])?}),
        JournalDecide if result["status"]=="decided"&&result["vector"]["epoch"].as_u64().is_some()=>
            json!({"durable":"participant-decision","transaction":token(&q["receipt"]["transaction"])?,
                "proposalDigest":token(&q["receipt"]["proposal_digest"])?,"decision":decision(&q["receipt"]["decision"])?}),
        JournalAcceptDecision if result["status"]=="participant_decision_accepted"&&result["published"]==false=>
            json!({"durable":"participant-decision-acceptance","status":"participant_decision_accepted",
                "transaction":token(&result["transaction"])?,"published":false}),
        JournalRecover if q["acceptedTransaction"].as_str().is_some()=>{
            let transaction=token(&q["acceptedTransaction"])?;
            let [entry]=result["recovery"].as_array()?.as_slice() else{return None;};
            if token(&entry["transaction"])?!=transaction{return None;}
            let mut receipt=match entry["status"].as_str(){
                Some("participant_acceptance_pending") if entry["durableCompletion"]==false=>
                    json!({"status":"participant_acceptance_pending","durableCompletion":false}),
                Some("recovery_report_deferred")=>
                    json!({"status":"recovery_report_deferred","durableCompletion":entry["durableCompletion"].as_bool()?,"resumable":true}),
                Some("participant_completion_already_durable") if entry["durableCompletion"]==true=>
                    json!({"status":"participant_completion_already_durable","decision":decision(&entry["decision"])?,"durableCompletion":true}),
                None if entry["vector"].is_object()=>
                    json!({"status":"participant_decision_completed","decision":decision(&entry["decision"])?,"durableCompletion":true}),
                _=>return None,
            };
            receipt["transaction"]=json!(transaction);
            receipt["claimsCurrent"]=json!(false);
            json!({"durable":"exact-participant-recovery-report","recovery":[receipt],"claimsAllParticipantsComplete":false})
        },
        JournalRecover if result["recovery"].as_array().is_some()=>
            json!({"durable":"recovery-report","recoveryEntries":result["recovery"].as_array()?.len(),"claimsAllParticipantsComplete":false}),
        TaskSubmit|TaskResume=>
            json!({"durable":"task-state","task":token(&result["task"]["id"])?,
                "checkpoint":token(&result["task"]["checkpoint"])?,"taskStatus":token(&result["task"]["status"])?}),
        TaskPause|TaskCancel|TaskInvalidate if result["action"]==effect.name()=>
            json!({"durable":"task-state","task":token(&result["task"])?,
                "checkpoint":token(&result["state"]["checkpoint"])?,"taskStatus":token(&result["state"]["status"])?}),
        TaskSourceWithdrawal if result["futureSubmissionsBlocked"]==true=>
            json!({"durable":"source-withdrawal","namespace":token(&result["namespace"])?,
                "revision":token(&result["revision"])?,"record":token(&result["record"])?}),
        TaskRecover if result["tasks"].as_array().is_some()=>
            json!({"durable":"task-recovery-report","tasksExamined":result["tasks"].as_array()?.len(),
                "after":result["after"].as_u64(),"claimsAllTasksRecovered":false}),
        EvolutionAllocate if result["domain"]=="sealed-allocation"=>
            json!({"durable":"evaluation-allocation","allocationDigest":token(&result["digest"])?,"published":false}),
        EvolutionEvaluate if result["published"]==false=>
            json!({"durable":"evaluation-review","reviewDigest":token(&result["reviewDigest"])?,"published":false}),
        _=>return None,
    };
    compact["protocol"]=json!("asterion.host-completion/1");
    compact["operation"]=json!(effect.name());
    compact["reportDeferred"]=json!(true);
    compact["claimsCurrent"]=json!(false);
    Some(compact)
}
fn completion_room(output:u64,memory:u64,effect:Option<WireEffect>)->Result<u64>{
    if effect.is_none(){return Ok(0);}
    if output<COMPLETION_WIRE||memory<COMPLETION_MEMORY{
        return Err("E_RESOURCE_EXHAUSTED: durable completion receipt requires 1024 output bytes and 16384 memory bytes".into());
    }
    Ok(COMPLETION_MEMORY)
}
/// Keep the engine's output admission failure from erasing an exact,
/// returned durable outcome. This reserve exists before any effect and is
/// isolated from the operation's storage/output budget until it completes.
pub(crate) fn report_completed_operation<'a,T>(
    q:&Value,effect:Option<WireEffect>,budget:&mut crate::operative::Budget<'a>,
    invoke:impl FnOnce(&mut crate::operative::Budget<'a>)->Result<T>,
    into_value:impl FnOnce(T,&crate::operative::Budget<'a>)->Result<Value>,
)->Result<Value>{
    if effect.is_none(){
        let result=into_value(invoke(budget)?,budget)?;
        budget.output(&result)?;return Ok(result);
    }
    let output=budget.limits.output_bytes;let memory=budget.limits.memory_bytes;
    let available_output=output.checked_sub(budget.output_bytes).ok_or("E_RESOURCE_EXHAUSTED: operation result output")?;
    let room=completion_room(available_output,memory,effect)?;
    budget.charge(128,0)?;
    budget.limits.output_bytes=output-COMPLETION_WIRE;
    let outcome=budget.with_memory_cap(memory-room,invoke);
    budget.limits.output_bytes=output;
    let result=into_value(outcome?,budget)?;
    match budget.output(&result){
        Ok(())=>Ok(result),
        Err(error)=>{
            let Some(compact)=effect.and_then(|effect|compact_completed(effect,q,&result)) else{return Err(error);};
            // New promotion is cancelled, but this exact completion was
            // already returned by the invoked engine. The prior reservation
            // covers its bounded canonical reporting work and retained Value.
            let (_,extent)=crate::native_program::canonical_extent(&compact,COMPLETION_MEMORY,0)?;
            if extent>COMPLETION_WIRE{return Err("E_INTEGRITY: compact operation receipt exceeds reserved extent".into());}
            budget.output_bytes=budget.output_bytes.checked_add(extent).filter(|n|*n<=output)
                .ok_or("E_INTEGRITY: operation consumed reserved completion output")?;
            Ok(compact)
        }
    }
}
fn completed_wire(q:&Value,result:&Value,effect:Option<WireEffect>,output_workspace:u64,output:u64,
    cancel:&AtomicBool,mut reserve:Vec<u8>)->Result<Vec<u8>>{
    let normal=(||->Result<Vec<u8>>{
        let full=output_workspace.checked_sub(reserve.capacity()as u64).ok_or("E_RESOURCE_EXHAUSTED: retained completion receipt buffer")?;
        let tree=crate::native_program::value_bytes(result,full,0)?;
        let maximum=full.checked_sub(tree).ok_or("E_RESOURCE_EXHAUSTED: standalone host response tree")?.min(output);
        let extent=count_json(result,maximum,cancel)?;
        encode_json(result,extent,cancel)
    })();
    match normal{
        Ok(bytes)=>Ok(bytes),
        Err(error)=>{
            let Some(compact)=effect.and_then(|effect|compact_completed(effect,q,result)) else{return Err(error);};
            // Reporting an already committed effect is not authorization to
            // promote new output. It survives reporting cancellation using
            // only its preallocated, precharged fixed emergency allowance.
            let reporting=AtomicBool::new(false);
            let extent=count_json(&compact,output.min(COMPLETION_WIRE),&reporting)?;
            if reserve.capacity()<extent{return Err("E_INTERNAL: missing standalone completion reserve".into());}
            serde_json::to_writer(&mut reserve,&compact)?;
            if reserve.len()!=extent{return Err("E_INTEGRITY: compact completion encoding".into());}
            Ok(reserve)
        }
    }
}
fn standalone_reply(bytes:&[u8],admission:&mut AbiAdmission,classify:impl FnOnce(&Value)->Option<WireEffect>,
    invoke:impl FnOnce(&mut Value,&AtomicBool,&mut crate::operative::Budget<'_>)->Result<Value>,
)->Result<Vec<u8>>{
    standalone_with_cancel(bytes,admission,&AtomicBool::new(false),u64::MAX,false,classify,invoke)
}
// Before decoding, a candidate cannot pick its own budget. Meter the
// structural walk against the actual host-held parser lease. Its measured
// work is charged *again as a debit* to the submitted session below, before
// granting any effect. Other standalone entry points keep the original cap.
fn staging_parser(lease:u64,wire:u64)->Result<crate::operative::Limits>{
    let mut limits=crate::operative::Limits::default();
    limits.memory_bytes=limits.memory_bytes.min(lease);
    if wire>64<<20||wire>limits.memory_bytes/2{return Err("E_RESOURCE_EXHAUSTED: candidate control envelope".into());}
    // The visitor charges two per value, key/string walks and the wire
    // and projected memory passes. The lease still limits decoded shape.
    let estimate=wire.checked_mul(4).and_then(|n|n.checked_add(limits.memory_bytes/32))
        .ok_or("E_LIMIT: candidate parser work")?;
    limits.work=limits.work.max(estimate);
    Ok(limits)
}
fn standalone_with_cancel(bytes:&[u8],admission:&mut AbiAdmission,cancel:&AtomicBool,wire_limit:u64,staging:bool,
    classify:impl FnOnce(&Value)->Option<WireEffect>,
    invoke:impl FnOnce(&mut Value,&AtomicBool,&mut crate::operative::Budget<'_>)->Result<Value>,
)->Result<Vec<u8>>{
    use serde::Deserialize;
    let mut parser_limits=if staging{staging_parser(admission.memory_limit(),u64::try_from(bytes.len())?)?}
        else{crate::operative::Limits::default()};
    parser_limits.memory_bytes=parser_limits.memory_bytes.min(admission.memory_limit());
    let(mut q,parser_work)=parse_json_metered(bytes,parser_limits,cancel)?;
    q.as_object().ok_or("E_TYPE: standalone host operation envelope")?;
    let effect=classify(&q);
    let mut limits=q.get("budget").map(crate::operative::Limits::deserialize).transpose()?.unwrap_or_else(||match effect{
        Some(WireEffect::Construct|WireEffect::StageCandidate|WireEffect::PublishCandidate)=>crate::operative::Limits::signed_construction(),
        _=>crate::operative::Limits::default(),
    });
    // With no explicit operation budget, fit the existing default to the
    // currently free shared space. Explicit declarations remain exact caps.
    if q.get("budget").is_none(){limits.memory_bytes=limits.memory_bytes.min(admission.memory_limit());}
    let input=crate::native_program::value_bytes(&q,limits.memory_bytes,0)?;
    let wire=bytes.len()as u64;
    let mut budget=crate::operative::Budget::new(limits.clone(),cancel);
    let(reply_work,output)=reply_work_grant(limits.work,parser_work,limits.output_bytes.min(wire_limit))?;
    let reserved=completion_room(output,limits.memory_bytes,effect)?;
    budget.charge(parser_work.checked_add(reply_work).ok_or("E_LIMIT: standalone host wire work")?,0)?;
    // Input stays live until even the fallback is assembled from the real
    // effect's returned identity; the fixed wire buffer is also still live.
    let output_workspace=limits.memory_bytes.checked_sub(wire).and_then(|n|n.checked_sub(input))
        .and_then(|n|n.checked_sub(PROCESS_CONTROL_BYTES)).ok_or("E_RESOURCE_EXHAUSTED: standalone input and response scratch")?;
    if let Some(lease)=&mut admission.0{lease.resize(limits.memory_bytes)?;}
    let available=output_workspace.checked_sub(reserved).filter(|n|*n>=65536)
        .ok_or("E_RESOURCE_EXHAUSTED: standalone input and native workspace")?;
    let mut reserve=Vec::new();
    if reserved!=0{reserve.try_reserve_exact(COMPLETION_WIRE as usize)?;}
    let result=budget.with_memory_cap(available,|b|invoke(&mut q,cancel,b))?;
    completed_wire(&q,&result,effect,output_workspace,output,cancel,reserve)
}
fn run_standalone(q:&mut Value,cancel:&AtomicBool,b:&mut crate::operative::Budget<'_>,
    operation:impl FnOnce(&Value,&AtomicBool)->Result<Value>,
)->Result<Value>{
    // These legacy host-only entrypoints still create their own local
    // Budget; they receive the exact remainder and cannot reset the host
    // parser/transfer allowance by replaying the submitted Budget.
    let mut remaining=b.limits.clone();
    remaining.work=remaining.work.checked_sub(b.work).ok_or("E_RESOURCE_EXHAUSTED: standalone child work")?;
    remaining.read_bytes=remaining.read_bytes.checked_sub(b.read_bytes).ok_or("E_RESOURCE_EXHAUSTED: standalone child reads")?;
    remaining.output_bytes=remaining.output_bytes.checked_sub(b.output_bytes).ok_or("E_RESOURCE_EXHAUSTED: standalone child output")?;
    remaining.branches=remaining.branches.checked_sub(b.branches).ok_or("E_RESOURCE_EXHAUSTED: standalone child branches")?;
    q["budget"]=serde_json::to_value(remaining)?;
    operation(q,cancel)
}
unsafe fn standalone_bytes<'a>(data:*const u8,len:usize)->Result<&'a[u8]>{
    if data.is_null()||len>64<<20{return Err("E_LIMIT: standalone host control envelope".into());}
    Ok(std::slice::from_raw_parts(data,len))
}
/// File construction is deliberately a host entry point, never a mechanism
/// import or an operation available through a foreign native clip.
#[no_mangle]
pub unsafe extern "C" fn ast_construct(data:*const u8,len:usize)->AstBuffer{
    guard_standalone(|admission|standalone_reply(standalone_bytes(data,len)?,admission,|_|Some(WireEffect::Construct),|q,cancel,b|crate::native_construct::construct_standalone_metered(q,cancel,b)))
}
#[no_mangle]
pub unsafe extern "C" fn ast_stage_candidate(data:*const u8,len:usize)->AstBuffer{
    guard_standalone(|admission|standalone_with_cancel(standalone_bytes(data,len)?,admission,&AtomicBool::new(false),u64::MAX,true,|_|Some(WireEffect::StageCandidate),|q,cancel,b|crate::native_construct::stage_candidate_standalone_metered(q,cancel,b)))
}
// Host-only, one-use capabilities. No handles supplied in a file or in
// the construction envelope. A concurrent close revokes the ticket, but
// the in-flight call keeps the flag alive until staging has unwound.
struct StageTicket { cancelled:Arc<AtomicBool>,started:bool }
static STAGE_TICKETS:Mutex<BTreeMap<u64,StageTicket>>=Mutex::new(BTreeMap::new());
static NEXT_STAGE:AtomicU64=AtomicU64::new(1);

#[no_mangle]
pub extern "C" fn ast_stage_begin()->u64{
    let Ok(mut tickets)=STAGE_TICKETS.lock() else{return 0};
    if tickets.len()>=64{return 0}
    let Ok(id)=NEXT_STAGE.fetch_update(Ordering::Relaxed,Ordering::Relaxed,|v|v.checked_add(1).filter(|n|*n<=i64::MAX as u64)) else{return 0};
    tickets.insert(id,StageTicket{cancelled:Arc::new(AtomicBool::new(false)),started:false});
    id
}
#[no_mangle]
pub extern "C" fn ast_stage_close(id:u64){
    if let Ok(mut tickets)=STAGE_TICKETS.lock(){
        if let Some(ticket)=tickets.remove(&id){ticket.cancelled.store(true,Ordering::Release);}
    }
}
#[no_mangle]
pub unsafe extern "C" fn ast_stage_interruptible(id:u64,data:*const u8,len:usize,reply_limit:u64)->AstBuffer{
    guard_standalone(|admission|{
        let flag={
            let mut tickets=STAGE_TICKETS.lock().map_err(|_|"E_INTERNAL: stage registry")?;
            let ticket=tickets.get_mut(&id).filter(|v|!v.started).ok_or("E_CANCELLED: closed or used stage")?;
            ticket.started=true;
            ticket.cancelled.clone()
        };
        standalone_with_cancel(standalone_bytes(data,len)?,admission,&flag,reply_limit,true,|_|Some(WireEffect::StageCandidate),
            |q,cancel,b|crate::native_construct::stage_candidate_standalone_metered(q,cancel,b))
    })
}
#[no_mangle]
pub unsafe extern "C" fn ast_phone_review(id:u64,data:*const u8,len:usize,reply_limit:u64)->AstBuffer{
    guard_standalone(|admission|{
        let flag={
            let mut tickets=STAGE_TICKETS.lock().map_err(|_|"E_INTERNAL: stage registry")?;
            let ticket=tickets.get_mut(&id).filter(|v|!v.started).ok_or("E_CANCELLED: closed or used stage")?;
            ticket.started=true;
            ticket.cancelled.clone()
        };
        standalone_with_cancel(standalone_bytes(data,len)?,admission,&flag,reply_limit,false,|_|None,
            |q,_,b|crate::native_evolution::phone_review(q,flag.clone(),b))
    })
}
#[no_mangle]
pub unsafe extern "C" fn ast_publish_candidate(data:*const u8,len:usize)->AstBuffer{
    guard_standalone(|admission|standalone_reply(standalone_bytes(data,len)?,admission,|_|Some(WireEffect::PublishCandidate),|q,cancel,b|crate::native_construct::publish_candidate_standalone_metered(q,cancel,b)))
}
/// A host-authorized publication journal is separate from all file mechanisms.
#[no_mangle]
pub unsafe extern "C" fn ast_transaction(data:*const u8,len:usize)->AstBuffer{
    guard_standalone(|admission|standalone_reply(standalone_bytes(data,len)?,admission,WireEffect::journal,|q,cancel,b|run_standalone(q,cancel,b,crate::native_transactions::request_attached)))
}
#[no_mangle]
pub unsafe extern "C" fn ast_object_frame(id:u64,data:*const u8,len:usize,w:u32,h:u32)->AstBuffer{
    guard_reply(||object_frame_json(id,input(data,len)?.as_bytes(),w,h))
}
#[no_mangle]
pub unsafe extern "C" fn ast_evolution(data:*const u8,len:usize)->AstBuffer{
    guard_standalone(|admission|standalone_reply(standalone_bytes(data,len)?,admission,WireEffect::evolution,|q,cancel,b|run_standalone(q,cancel,b,crate::native_evolution::request_standalone)))
}
/// Durable task control is a host capability. A task's file-owned stages run
/// only through an explicitly authorized live session, never this entry point.
#[no_mangle]
pub unsafe extern "C" fn ast_task(data:*const u8,len:usize)->AstBuffer{
    guard_standalone(|admission|standalone_reply(standalone_bytes(data,len)?,admission,WireEffect::task,|q,cancel,b|run_standalone(q,cancel,b,crate::native_tasks::request_standalone)))
}
#[no_mangle]
pub extern "C" fn ast_frame(id: u64, w: u32, h: u32) -> AstBuffer {
    guard_reply(||frame_owned(id,w,h))
}
#[no_mangle]
pub unsafe extern "C" fn ast_range(
    id: u64,
    name: *const u8,
    len: usize,
    start: u64,
    end: u64,
) -> AstBuffer {
    guard_reply(||range_owned(id,input(name,len)?,start,end))
}
#[no_mangle]
pub extern "C" fn ast_cancel(id: u64) {
    cancel(id)
}
#[no_mangle]
pub extern "C" fn ast_close(id: u64) {
    close(id)
}
#[no_mangle]
pub unsafe extern "C" fn ast_free(data:*mut c_void,len:usize){
    if data.is_null(){return;}
    if let Ok(mut buffers)=buffers().lock(){
        let key=data as usize;
        if buffers.get(&key).is_some_and(|allocation|allocation._bytes.len()==len){buffers.remove(&key);}
    }
}

#[cfg(test)]
mod deferred_control_admission_tests{
    use super::*;
    #[test]
    fn native_control_admits_owned_shape_before_json_materialization()->Result<()>{
        let bytes=b"{\"method\":\"inspect\",\"values\":[0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0]}";
        let mut limits=crate::operative::Limits::default();limits.memory_bytes=512;
        assert!(bytes.len()<limits.memory_bytes as usize);
        assert!(parse_json(bytes,limits,&AtomicBool::new(false)).is_err());
        let value=parse_json(bytes,crate::operative::Limits::default(),&AtomicBool::new(false))?;
        assert_eq!(value["values"].as_array().ok_or("values")?.len(),16);
        assert!(parse_json(bytes,crate::operative::Limits::default(),&AtomicBool::new(true)).is_err());Ok(())
    }
    #[test]
    fn conventional_json_admission_preserves_noncanonical_spelling_and_depth_limits()->Result<()>{
        let bytes=b" { \"method\" : \"inspect\", \"value\" : \"\\u00e9\" } ";
        assert_eq!(parse_control(bytes)?["value"],"é");
        let mut limits=crate::operative::Limits::default();limits.depth=2;
        assert!(parse_json(b"{\"nested\":[[0]]}",limits,&AtomicBool::new(false)).is_err());Ok(())
    }
    #[test]
    fn wire_work_cap_combines_parser_and_transfer_before_dispatch()->Result<()>{
        assert!(reply_work_grant(100, 101, 1000).is_err());
        assert!(reply_work_grant(100, 90, 1000).is_err());
        assert_eq!(reply_work_grant(1000, 200, 4096)?,(100,1568));
        Ok(())
    }
    #[test]
    fn c_response_keeps_its_live_grant_until_matching_free(){
        struct Witness(Arc<AtomicU64>);
        impl Drop for Witness{fn drop(&mut self){self.0.fetch_add(1,Ordering::Relaxed);}}
        let released=Arc::new(AtomicU64::new(0));
        let grant=Some(Box::new(Witness(released.clone())) as Box<dyn Send>);
        let out=buffer_reply(EncodedReply{bytes:b"ok".to_vec(),held:grant},0);
        assert_eq!(out.len,2);assert!(!out.data.is_null());assert_eq!(released.load(Ordering::Relaxed),0);
        unsafe{ast_free(out.data.cast(),out.len+1)};assert_eq!(released.load(Ordering::Relaxed),0);
        unsafe{ast_free(out.data.cast(),out.len)};assert_eq!(released.load(Ordering::Relaxed),1);
    }

    #[test]
    fn failed_foreign_frame_copy_does_not_promote_accessibility_state()->Result<()>{
        let directory=tempfile::tempdir()?;
        let path=directory.path().join("Transfer.asterion");
        let id=open(path.to_str().ok_or("fixture UTF-8 path")?,
            &json!({"create":{"id":"TransferFixture"},"edit":true,"presentation":false}))?;
        let host=get(id)?;let mut state=host.state.lock().map_err(|_|"fixture host lock")?;
        assert_eq!(frame_extent(300,250)?,300_000);
        assert!(frame_extent(u32::MAX,u32::MAX).is_err());
        let before=state.frame_id;
        let failure=frame_owned_locked::<()>(&host,&mut state,300,250,frame_extent(300,250)?+32768,
            |output,_|{assert_eq!(output.bytes.len(),300_000);Err("injected JNI partial copy failure".into())});
        assert!(failure.is_err());
        assert_eq!(state.frame_id,before);
        let receipt=frame_owned_locked(&host,&mut state,300,250,0,|output,_|Ok(output.bytes.len()))?;
        assert_eq!(receipt,300_000);assert_eq!(state.frame_id,before+1);
        drop(state);close(id);Ok(())
    }

    #[test]
    fn standalone_adapter_lends_only_remaining_resources_and_bounds_actual_wire_output()->Result<()>{
        use serde::Deserialize;
        let request=serde_json::to_vec(&json!({"budget":{"work":10000,"read_bytes":10000,
            "output_bytes":80,"memory_bytes":1000000,"depth":64,"branches":10}}))?;
        let reply=standalone_reply(&request,&mut AbiAdmission(None),|_|None,|q,cancel,b|{
            let used=b.work;assert!(used>0);
            b.charge(0,11)?;
            run_standalone(q,cancel,b,|q,_|{
                let remaining=crate::operative::Limits::deserialize(&q["budget"])?;
                assert_eq!(remaining.work,10000-used);assert_eq!(remaining.read_bytes,9989);
                assert!(remaining.memory_bytes<1000000);
                Ok(json!({"complete":true}))
            })
        })?;
        assert_eq!(serde_json::from_slice::<Value>(&reply)?["complete"],true);
        let oversized=standalone_reply(&request,&mut AbiAdmission(None),|_|None,|_,_,_|Ok(json!({"text":".".repeat(80)})));
        assert!(oversized.is_err());
        Ok(())
    }

    #[test]
    fn known_publication_can_report_exact_receipt_after_oversize_or_cancellation()->Result<()>{
        use WireEffect::PublishCandidate;
        let rev="a".repeat(64);let root="b".repeat(64);let bytes="c".repeat(64);
        let full=json!({"published":true,"byteIdenticalToReviewedCandidate":true,
            "namespace":"actual-owner","revision":rev,"manifestChunk":root,"sha256":bytes,
            "review":{"detail":"x".repeat(8192)}});
        let q=json!({});
        for cancel in [false,true]{
            let mut slot=Vec::new();slot.try_reserve_exact(COMPLETION_WIRE as usize)?;
            let reply=completed_wire(&q,&full,Some(PublishCandidate),1<<20,COMPLETION_WIRE,&AtomicBool::new(cancel),slot)?;
            let reply:Value=serde_json::from_slice(&reply)?;
            assert_eq!(reply["protocol"],"asterion.host-completion/1");
            assert_eq!(reply["revision"],full["revision"]);assert_eq!(reply["manifestChunk"],full["manifestChunk"]);
            assert_eq!(reply["durable"],"publication");assert_eq!(reply["reportDeferred"],true);
            assert_eq!(reply["claimsCurrent"],false);assert!(reply.get("review").is_none());
        }
        let mut slot=Vec::new();slot.try_reserve_exact(COMPLETION_WIRE as usize)?;
        assert!(completed_wire(&q,&json!({"published":false}),Some(PublishCandidate),1<<20,COMPLETION_WIRE,&AtomicBool::new(true),slot).is_err());
        assert!(completion_room(COMPLETION_WIRE-1,COMPLETION_MEMORY,Some(PublishCandidate)).is_err());
        Ok(())
    }

    #[test]
    fn exact_accepted_transaction_wire_fallback_preserves_local_receipt_contract()->Result<()>{
        use WireEffect::{JournalAcceptDecision,JournalRecover};
        let cancel=AtomicBool::new(true);
        let wire=|q:&Value,result:&Value,effect|->Result<Value>{
            let mut slot=Vec::new();slot.try_reserve_exact(COMPLETION_WIRE as usize)?;
            Ok(serde_json::from_slice(&completed_wire(q,result,Some(effect),1<<20,COMPLETION_WIRE,&cancel,slot)?)?)
        };
        let accepted=wire(&json!({"transaction":"exact"}),&json!({"transaction":"exact",
            "status":"participant_decision_accepted","published":false}),JournalAcceptDecision)?;
        assert_eq!(accepted["status"],"participant_decision_accepted");
        assert_eq!(accepted["published"],false);
        assert_eq!(accepted["transaction"],"exact");
        let q=json!({"acceptedTransaction":"exact"});
        let repaired=wire(&q,&json!({"recovery":[{"transaction":"exact","decision":"commit",
            "vector":{"private":"x".repeat(8192)}}]}),JournalRecover)?;
        let exact=&repaired["recovery"][0];
        assert_eq!(exact["status"],"participant_decision_completed");
        assert_eq!(exact["transaction"],"exact");
        assert_eq!(exact["decision"],"commit");
        assert_eq!(exact["durableCompletion"],true);
        assert_eq!(exact["claimsCurrent"],false);
        assert!(exact.get("vector").is_none());
        let pending=wire(&q,&json!({"recovery":[{"transaction":"exact",
            "status":"participant_acceptance_pending","durableCompletion":false}]}),JournalRecover)?;
        assert_eq!(pending["recovery"][0]["status"],"participant_acceptance_pending");
        assert_eq!(pending["recovery"][0]["durableCompletion"],false);
        assert!(wire(&q,&json!({"recovery":[{"transaction":"different","decision":"commit","vector":{}}]}),JournalRecover).is_err());
        Ok(())
    }

    #[test]
    fn completed_effect_survives_engine_output_revocation_without_refunding_spend()->Result<()>{
        use WireEffect::PublishCandidate;
        let cancel=AtomicBool::new(false);
        let mut limits=crate::operative::Limits::default();limits.output_bytes=COMPLETION_WIRE+800;
        let mut budget=crate::operative::Budget::new(limits,&cancel);
        let complete=report_completed_operation(&json!({}),Some(PublishCandidate),&mut budget,|b|{
            assert_eq!(b.limits.output_bytes,800);
            b.charge(7,13)?;b.output_bytes=800;
            cancel.store(true,Ordering::Release);
            Ok(json!({"published":true,"byteIdenticalToReviewedCandidate":true,
                "namespace":"actual-owner","revision":"a".repeat(64),"manifestChunk":"b".repeat(64),"sha256":"c".repeat(64),
                "review":{"detail":"y".repeat(5000)}}))
        },|result,_|Ok(result))?;
        assert_eq!(complete["durable"],"publication");
        assert_eq!(complete["revision"],"a".repeat(64));
        assert_eq!(budget.read_bytes,13);assert_eq!(budget.work,135);
        assert!(budget.output_bytes>800);assert!(budget.output_bytes<=COMPLETION_WIRE+800);
        Ok(())
    }

    #[test]
    fn process_admission_keeps_escaped_c_reply_charged_until_exact_free()->Result<()>{
        let mut gate=ProcessGate::default();gate.configure(1000)?;
        let capacity=gate.start().ok_or("admitted capacity")?;
        assert!(gate.configure(1001).is_err());
        let mut opening=ProcessReservation::begin(capacity.clone(),1000)?;
        opening.resize(600)?;
        let retained=Some(Arc::new(opening));
        let payload=buffer_reply(EncodedReply{bytes:b"ok".to_vec(),
            held:hold_process_reply(&retained,None)},0);
        assert_eq!(payload.status,0);
        drop(retained); // models host close while C still owns its response
        let mut second=ProcessReservation::begin(capacity.clone(),1000)?;
        assert_eq!(second.bytes,400);
        assert!(second.resize(401).is_err());
        unsafe{ast_free(payload.data.cast(),payload.len+1)};
        assert_eq!(capacity.held.load(Ordering::Acquire),1000);
        unsafe{ast_free(payload.data.cast(),payload.len)};
        assert_eq!(capacity.held.load(Ordering::Acquire),400);
        second.resize(1000)?;drop(second);
        assert_eq!(capacity.held.load(Ordering::Acquire),0);
        Ok(())
    }

    #[test]
    fn stateless_c_reply_turns_peak_reservation_into_exact_retained_reservation()->Result<()>{
        let mut gate=ProcessGate::default();gate.configure(2<<20)?;
        let capacity=gate.start().ok_or("admitted capacity")?;
        let existing=ProcessReservation::begin(capacity.clone(),1<<20)?;
        let mut admission=AbiAdmission(Some(ProcessReservation::begin(capacity.clone(),2<<20)?));
        assert_eq!(admission.memory_limit(),1<<20);
        let mut excessive=crate::operative::Limits::default();excessive.memory_bytes=(1<<20)+1;
        let explicit=serde_json::to_vec(&json!({"budget":excessive}))?;
        let denied=standalone_reply(&explicit,&mut admission,|_|None,|_,_,_|panic!("dispatch without process room"));
        assert!(denied.is_err());
        let reply=standalone_reply(b"{\"operation\":\"inspect\"}",&mut admission,|_|None,|_,_,budget|{
            assert!(budget.limits.memory_bytes < 1<<20);
            Ok(json!({"ok":true}))
        })?;
        let retained=reply.capacity()as u64+PROCESS_CONTROL_BYTES;
        let wire=finish_standalone_reply(reply,0,admission);
        assert_eq!(wire.status,0);assert_eq!(capacity.held.load(Ordering::Acquire),(1<<20)+retained);
        unsafe{ast_free(wire.data.cast(),wire.len)};
        assert_eq!(capacity.held.load(Ordering::Acquire),1<<20);
        drop(existing);assert_eq!(capacity.held.load(Ordering::Acquire),0);
        Ok(())
    }

    #[test]
    fn stateless_error_buffer_is_bounded_and_utf8()->Result<()>{
        let bytes=bounded_wire_error(&"éééé",5)?;
        assert_eq!(std::str::from_utf8(&bytes)?,"éé");
        assert!(bytes.capacity()<=5);
        Ok(())
    }

    #[test]
    fn process_open_failure_releases_transient_without_authorizing_legacy_creation()->Result<()>{
        let mut gate=ProcessGate::default();gate.configure(2<<20)?;
        let capacity=gate.start().ok_or("admitted capacity")?;
        let initial=ProcessReservation::begin(capacity.clone(),2<<20)?;
        let options=json!({"edit":true,"create":{"id":"fixture"},
            "budget":{"work":100_000,"read_bytes":10_000,"output_bytes":1024,
                "memory_bytes":1_000_000,"depth":64,"branches":10}});
        let directory=tempfile::tempdir()?;
        let path=directory.path().join("not-created.astk");
        let target=path.to_str().ok_or("fixture UTF-8 path")?;
        let result=open_wire(Some(target),&serde_json::to_vec(&options)?,0,0,AbiAdmission(Some(initial)));
        assert!(result.err().ok_or("expected trusted legacy boundary refusal")?.to_string().contains("legacy creation"));
        assert!(!path.exists());assert_eq!(capacity.held.load(Ordering::Acquire),0);
        let mut unconfigured=ProcessGate::default();assert!(unconfigured.start().is_none());
        assert!(unconfigured.configure(2<<20).is_err());
        Ok(())
    }

    #[test]
    fn native_wire_open_cannot_reuse_the_ingress_work_grant()->Result<()>{
        let bad=serde_json::to_vec(&json!({"budget":{"work":1,"read_bytes":10000,
            "output_bytes":1024,"memory_bytes":1000000,"depth":64,"branches":10}}))?;
        let refused=open_wire(Some("unopened-fixture-path"),&bad,4096,7,AbiAdmission(None)).err().ok_or("expected opening refusal")?;
        assert!(refused.to_string().contains("E_RESOURCE_EXHAUSTED"));
        Ok(())
    }

    #[test]fn configured_process_cannot_be_bypassed_by_independent_rust_session_open(){
        let mut standalone=ProcessGate::default();
        assert!(standalone.start_independent_rust_open().is_ok());
        assert!(standalone.configure(32<<20).is_err());
        let mut configured=ProcessGate::default();
        configured.configure(32<<20).unwrap();
        assert!(configured.start_independent_rust_open().is_err());
        assert!(configured.start().is_some());
    }

    #[test]fn typed_standalone_control_grants_share_live_session_and_escaped_output_capacity()->Result<()>{
        let mut gate=ProcessGate::default();gate.configure(16<<20)?;
        let shared=gate.start().ok_or("fixture capacity")?;
        let lease=ProcessReservation::begin(shared.clone(),12<<20)?;
        let mut scratch=ProcessReservation::begin(shared.clone(),8<<20)?;
        assert_eq!(scratch.bytes,4<<20);
        assert!(scratch.resize((4<<20)+1).is_err());
        drop(lease);scratch.resize(8<<20)?;
        assert_eq!(shared.held.load(Ordering::Acquire),8<<20);
        Ok(())
    }

    #[test]fn phone_default_capacity_uses_observed_headroom_not_system_total_alone()->Result<()>{
        assert_eq!(android_initial_grant(6<<30,10<<30)?,(10u64<<30)/4);
        assert_eq!(android_initial_grant(512<<20,10<<30)?,256<<20);
        assert!(android_initial_grant(64<<10,10<<30).is_err());
        assert!(android_initial_grant(12<<30,10<<30).is_err());
        Ok(())
    }

}

#[cfg(test)]
mod staged_control_admission {
    use super::*;
    #[test]
    fn staging_parser_uses_bounded_host_lease_not_candidate_declarations() {
        let small=staging_parser(24<<20,8<<20).unwrap();
        let large=staging_parser(24<<20,10<<20).unwrap();
        assert_eq!(large.memory_bytes,24<<20);
        assert!(large.work>small.work);
        assert!(staging_parser(16<<20,9<<20).is_err());
        assert!(staging_parser(u64::MAX,(64<<20)+1).is_err());
        assert!(reply_work_grant(1,2,1024).is_err());
    }
}
