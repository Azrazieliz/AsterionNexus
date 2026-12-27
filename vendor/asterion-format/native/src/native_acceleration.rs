//! Phone-native heterogeneous numerical execution. Actual driver calls are
//! distinct from the strict CPU oracle and from the file's learned competence.
//! An accelerated output needs a current independent device qualification or
//! an actual reference comparison before promotion. No inference backend is
//! presented as a training backend.
use crate::{owned_inference::{self,Tensor,Budget,extent,integer,integers,number},Result};
use serde_json::{json,Value};
use std::{collections::BTreeMap,ffi::{c_char,c_int,c_void},sync::atomic::{AtomicBool,Ordering},time::Instant};

// Private qualification process only. Count actual accepted forward receipts
// where the numerical comparison or independently qualified policy succeeds.
// An outer operation budget is not a nested tensor dispatch receipt.
#[cfg(all(target_os="android", feature="phone-qualification-fixtures"))]
pub(crate) static D26_DEVICE_COUNTS:[std::sync::atomic::AtomicU64;4]=
    [const {std::sync::atomic::AtomicU64::new(0)};4];

#[path="native_acceleration_trial.rs"]mod trial;
pub(crate) use trial::{matrix_trial_policy,check_matrix_receipt};
#[path="native_acceleration_wave.rs"]mod wave;
pub(crate) use wave::{ForwardJob,execute_ready_wave};
#[path="native_acceleration_reverse_wave.rs"]mod reverse_wave;
pub(crate) use reverse_wave::{ReverseJob,execute_reverse_wave};
#[derive(Clone,Debug)]
struct Route {backend:u32,precision:u32,quantization:Value}
#[derive(Clone,Debug)]
struct Rule {routes:Vec<Route>,absolute:f64,relative:f64,required:bool,timeout_ns:u64,qualified:bool,boundaries:Value}
#[derive(Default)]
pub struct State {pruned_forward_nodes:u64,pruned_adjoint_edges:u64,pruned_reverse_nodes:u64,ordinary_training:bool,exact_view_observation:bool,consume_complete_paged_adjoint:bool,complete_paged_forward:bool,avoided_optimizer_proposals:u64,avoided_optimizer_elements:u64,zero_optimizer_scalars:u64,avoided_unqualified_routes:u64,avoided_slower_routes:u64,avoided_discarded_paged_routes:u64,matrix_trial:bool,matrix_seen:[bool;2],rules:BTreeMap<String,Rule>,observed:BTreeMap<String,Observation>,oracle:bool,qualifications:crate::native_acceleration_qualification::Qualifications,parameter_scope:String,qnn_adjoint_used:bool,qnn_product_adjoint_used:bool,qnn_nonlinear_adjoint_used:bool,paged_adjoint_tiles:u64,paged_forward_tiles:u64,paged_qnn_tiles:u64,costs:BTreeMap<CostKey,Cost>,overlap:Overlap,paged:BTreeMap<String,u64>,waves:wave::Metrics,reverse_waves:reverse_wave::Metrics}
// Costs are learned only from actual dispatches of the matching topology.
// A heuristic is used only to order an as-yet unmeasured, admitted route.
#[derive(Clone,Debug,Ord,PartialOrd,Eq,PartialEq)]
struct CostKey{op:String,stage:u32,argument:usize,shapes:Vec<Vec<usize>>,backend:u32,precision:u32}
#[derive(Clone,Copy,Default)]
struct Cost{accepted:u64,failed:u64,mean_ns:u64,reference_ns:u64}
/// Only process-local timings, not learned weights or independent numerical
/// qualification. Age and thermal state invalidate stale scheduling advice.
#[cfg(target_os="android")]
mod route_history{
    use super::*;
    use std::{sync::{Mutex,OnceLock},time::Duration};
    type Key=(CostKey,u32);
    static CACHE:OnceLock<Mutex<BTreeMap<Key,(Cost,Instant)>>>=OnceLock::new();
    pub(super) fn get(key:&CostKey)->Option<Cost>{
        let thermal=unsafe{asterion_accel_thermal_status_v1()};
        let cache=CACHE.get()?.lock().ok()?;
        cache.get(&(key.clone(),thermal)).filter(|(_,time)|time.elapsed()<Duration::from_secs(300)).map(|(cost,_)|*cost)
    }
    pub(super) fn put(key:CostKey,cost:Cost){
        let thermal=unsafe{asterion_accel_thermal_status_v1()};
        let Ok(mut cache)=CACHE.get_or_init(||Mutex::new(BTreeMap::new())).lock()else{return};
        // This is a disposable process timing cache, not a model or dataset
        // capacity limit. Discard old shapes instead of retaining unbounded
        // bookkeeping on a device with changing memory/thermal headroom.
        cache.retain(|_,(_,time)|time.elapsed()<Duration::from_secs(300));
        if cache.len()>=1024&&!cache.contains_key(&(key.clone(),thermal)){
            if let Some(old)=cache.iter().min_by_key(|(_,(_,time))|*time).map(|(k,_)|k.clone()){cache.remove(&old);}
        }
        cache.insert((key,thermal),(cost,Instant::now()));
    }
}
#[derive(Default)]
struct Overlap{attempts:u64,completed_pairs:u64,observed_windows:u64,window_ns:u64,wall_ns:u64}
impl CostKey{
    fn new(op:&str,stage:u32,argument:usize,args:&[&Tensor],route:&Route)->Self{Self{op:op.into(),stage,argument,shapes:args.iter().map(|t|t.shape.clone()).collect(),backend:route.backend,precision:route.precision}}
}
impl State{
    fn observe_cost(&mut self,op:&str,stage:u32,argument:usize,args:&[&Tensor],route:&Route,r:&Receipt,accepted:bool){
        #[cfg(all(target_os="android", feature="phone-qualification-fixtures"))]
        if accepted && stage==0 && !self.oracle && r.status==0 && matches!(r.backend,1|2) &&
                r.backend==route.backend && r.submitted_work>0 && device(r).is_some(){
            let slot=if r.backend==1{0}else{2};
            D26_DEVICE_COUNTS[slot].fetch_add(1,Ordering::Relaxed);
            D26_DEVICE_COUNTS[slot+1].fetch_add(r.cache_hits,Ordering::Relaxed);
        }
        let key=CostKey::new(op,stage,argument,args,route);
        if !self.costs.contains_key(&key)&&self.costs.len()>=256{if let Some(old)=self.costs.keys().next().cloned(){self.costs.remove(&old);}}
        let mut prior=None;
        #[cfg(target_os="android")]if self.ordinary_training{prior=route_history::get(&key);}
        let value=self.costs.entry(key.clone()).or_insert_with(||prior.unwrap_or_default());
        if accepted{
            let ns=r.prepare_ns.saturating_add(r.upload_ns).saturating_add(r.execute_ns).saturating_add(r.download_ns).max(1);
            value.mean_ns=if value.accepted==0{ns}else{value.mean_ns/4*3+ns/4};
            value.accepted=value.accepted.saturating_add(1);
        }else if !matches!(r.status,4|7){value.failed=value.failed.saturating_add(1);}
        #[cfg(target_os="android")]if self.ordinary_training{route_history::put(key,*value);}
    }
    fn reference_cost(&mut self,op:&str,stage:u32,argument:usize,args:&[&Tensor],route:&Route,elapsed:u64){
        if elapsed==0||!self.ordinary_training{return;}
        let key=CostKey::new(op,stage,argument,args,route);
        let value=self.costs.entry(key.clone()).or_default();
        value.reference_ns=if value.reference_ns==0{elapsed}else{value.reference_ns/4*3+elapsed/4};
        #[cfg(target_os="android")]route_history::put(key,*value);
    }
    fn known_cost(&self,key:&CostKey)->Option<Cost>{
        if let Some(value)=self.costs.get(key){return Some(*value)}
        #[cfg(target_os="android")]if self.ordinary_training{return route_history::get(key)}
        None
    }
    fn estimate(&self,op:&str,stage:u32,argument:usize,args:&[&Tensor],route:&Route,work:u64)->u64{
        let key=CostKey::new(op,stage,argument,args,route);
        let known=self.known_cost(&key);
        let baseline=known.filter(|v|v.accepted>0).map(|v|v.mean_ns)
            .or_else(||self.costs.iter().filter(|(k,v)|k.op==key.op&&k.stage==stage&&k.argument==argument&&k.shapes==key.shapes&&v.accepted>0).map(|(_,v)|v.mean_ns).min())
            .unwrap_or_else(||100_000u64.saturating_add(work/8192));
        if let Some(c)=known{baseline.saturating_mul(1+c.failed.min(8))}else{baseline}
    }
    fn ranked(&mut self,op:&str,stage:u32,arg:usize,args:&[&Tensor],routes:&[Route],work:u64)->Vec<Route>{
        let mut routes=routes.to_vec();
        let mut avoided_unqualified=0u64;let mut avoided_slower=0u64;
        if self.ordinary_training{
            let costs=|route:&Route|self.known_cost(&CostKey::new(op,stage,arg,args,route));
            let rule=self.rules.get(&format!("{op}/{}",if stage==0{"forward"}else if stage==1{"backward"}else{"update"}));
            // A repeatedly measured slower route with no independent
            // qualification cannot improve throughput over the CPU reference.
            // Re-evaluate when the TTL/thermal bucket expires.
            if rule.is_some_and(|r|!r.required)&&!self.qualifications.observing(){
                routes.retain(|r|costs(r).is_none_or(|cost|
                    cost.failed<3||cost.accepted>0));
                if self.consume_complete_paged_adjoint{
                    let phase=if stage==0{"forward"}else if stage==1{"backward"}else{"update"};
                    let shapes=args.iter().map(|t|t.shape.clone()).collect::<Vec<_>>();
                    routes.retain(|route|{
                        let Some(cost)=costs(route)else{return true;};
                        if cost.accepted<2||cost.reference_ns==0{return true;}
                        // An already measured slower route consumes more
                        // time even if independently admitted. For an
                        // unqualified route the entire CPU reference is
                        // additionally required, regardless of device speed.
                        if cost.mean_ns>=cost.reference_ns{
                            avoided_slower+=1;return false;
                        }
                        let possible=rule.is_some_and(|r|r.qualified)&&self.qualifications.potential_route(
                            op,phase,&shapes,backend(route.backend),precision(route.precision),&self.parameter_scope);
                        if !possible{avoided_unqualified+=1;return false;}
                        true
                    });
                }else if !rule.is_some_and(|r|r.qualified)||!self.qualifications.has_admissions(){
                    routes.retain(|r|costs(r).is_none_or(|cost|cost.accepted<2||cost.reference_ns==0||cost.mean_ns<cost.reference_ns));
                }
            }
            routes.sort_by_key(|r|(costs(r).is_some(),self.estimate(op,stage,arg,args,r,work)));
        }else{routes.sort_by_key(|r|self.estimate(op,stage,arg,args,r,work));}
        self.avoided_unqualified_routes=self.avoided_unqualified_routes.saturating_add(avoided_unqualified);
        self.avoided_slower_routes=self.avoided_slower_routes.saturating_add(avoided_slower);
        routes
    }
    /// A dependency-ready wave must respect the same actual qualification
    /// history as an ordinary single operation. Otherwise repeatedly
    /// dispatching an unqualified device proposal and THEN calculating the
    /// complete CPU oracle defeats the selective training policy.
    /// Unlike a serial route, an independently qualified device that is
    /// individually slower may still be useful concurrently with a distinct
    /// physical backend, so the wave retains that possibility for its
    /// combined makespan calculation.
    fn wave_candidates(&mut self,op:&str,stage:u32,arg:usize,args:&[&Tensor],mut routes:Vec<Route>)->Vec<Route>{
        if !self.ordinary_training||!self.consume_complete_paged_adjoint||self.qualifications.observing(){return routes;}
        let phase=if stage==0{"forward"}else{"backward"};
        let Some(rule)=self.rules.get(&format!("{op}/{phase}"))else{return routes;};
        if rule.required{return routes;}
        let shapes=args.iter().map(|t|t.shape.clone()).collect::<Vec<_>>();
        let mut skipped=0u64;
        routes.retain(|route|{
            let Some(cost)=self.known_cost(&CostKey::new(op,stage,arg,args,route))else{return true;};
            if cost.failed>=3&&cost.accepted==0{return false;}
            if cost.accepted<2||cost.reference_ns==0{return true;}
            let possible=rule.qualified&&self.qualifications.potential_route(
                op,phase,&shapes,backend(route.backend),precision(route.precision),&self.parameter_scope);
            if !possible{skipped+=1;return false;}
            true
        });
        self.avoided_unqualified_routes=self.avoided_unqualified_routes.saturating_add(skipped);
        routes
    }
    fn pair(&self,op:&str,args:&[&Tensor],routes:&[Vec<Route>],works:&[u64])->Option<[Route;2]>{
        if routes.len()<2||!matches!(op,"linear"|"batch_matmul")||works[0].min(works[1])<32*64*64*8{return None;}
        #[cfg(not(target_os="android"))]return None;
        #[cfg(target_os="android")]{
            // Unknown thermal state does not establish a safe overlap window.
            if unsafe{asterion_accel_thermal_status_v1()}>2{return None;}
            let mut best:Option<(u64,Route,Route)>=None;
            for a in &routes[0]{for z in &routes[1]{
                let x=self.estimate(op,1,0,args,a,works[0]);let y=self.estimate(op,1,1,args,z,works[1]);
                let score=if a.backend==z.backend{x.saturating_add(y)}else{x.max(y).saturating_add(100_000)};
                if best.as_ref().is_none_or(|(prior,_,_)|score<*prior){best=Some((score,a.clone(),z.clone()));}
            }}
            best.and_then(|(_,a,z)|if a.backend!=z.backend{Some([a,z])}else{None})
        }
    }
}
#[derive(Default)]
struct Observation {calls:u64,work:u64,prepare_ns:u64,upload_ns:u64,execute_ns:u64,download_ns:u64,reference_ns:u64,
    peak_bytes:u64,transfer_bytes:u64,cache_hits:u64,process_rss_peak:u64,minimum_available:u64,qualified_calls:u64,last_qualification:Value,actual_device:Value,maximum_thermal:Option<u32>,rejected:u64,maximum_absolute:f64,maximum_relative:f64,diagnostic:String,kernels:BTreeMap<String,u64>}
impl State {
    pub(crate) fn record_paged(&mut self,op:&str,phase:&str){
        let key=format!("{op}/{phase}");
        if self.paged.len()<128||self.paged.contains_key(&key){let count=self.paged.entry(key).or_default();*count=count.saturating_add(1);}
    }
    pub(crate) fn requires_device(&self,op:&str,phase:&str)->bool{
        self.rules.get(&format!("{op}/{phase}")).is_some_and(|r|r.required)
    }
    pub(crate) fn selective_training(&self)->bool{self.ordinary_training}
    pub(crate) fn exact_view_observation(&self)->bool{self.exact_view_observation}
    pub(crate) fn consume_complete_paged_adjoint(&self)->bool{self.consume_complete_paged_adjoint}
    pub(crate) fn complete_paged_forward(&self)->bool{self.complete_paged_forward}
    pub(crate) fn record_complete_paged_forward(&mut self,op:&str){
        self.record_paged(op,"complete-local-forward");
    }
    /// Only use this at a caller where the actual device proposal is
    /// discarded and the complete ordered host result is published.
    /// Consumed full device operators/adjoints, independent evaluation and
    /// mandatory routes are not affected.
    pub(crate) fn skip_discarded_paged_route(&mut self,op:&str,phase:&str)->bool{
        let skip=self.consume_complete_paged_adjoint&&!self.qualifications.observing()&&
            self.rules.get(&format!("{op}/{phase}")).is_some_and(|rule|!rule.required&&!rule.routes.is_empty());
        if skip{self.avoided_discarded_paged_routes=self.avoided_discarded_paged_routes.saturating_add(1);}
        skip
    }
    pub(crate) fn record_selective_forward(&mut self,nodes:usize){
        self.pruned_forward_nodes=self.pruned_forward_nodes.saturating_add(nodes as u64);
    }
    pub(crate) fn record_selective_reverse(&mut self,edges:usize,node:bool){
        self.pruned_adjoint_edges=self.pruned_adjoint_edges.saturating_add(edges as u64);
        self.pruned_reverse_nodes=self.pruned_reverse_nodes.saturating_add(node as u64);
    }
    pub(crate) fn has_device_route(&self,op:&str,phase:&str)->bool{
        self.matrix_available(op)&&self.rules.contains_key(&format!("{op}/{phase}"))
    }
    /// Exact master slots still need f64 CPU updates. An optional FP32
    /// proposal cannot replace those calculations; ordinary learning therefore
    /// admits the sparse exact route and resource-sized windows unless a real
    /// qualification or mandatory dispatch is requested.
    pub(crate) fn record_zero_optimizer_scalars(&mut self,count:u64){
        self.zero_optimizer_scalars=self.zero_optimizer_scalars.saturating_add(count);
    }
    pub(crate) fn optimizer_device_proposal_needed(&self)->bool{
        self.has_device_route("adamw","update")&&self.rules.get("adamw/update").is_some_and(|rule|!redundant_optimizer_proposal(
            self.consume_complete_paged_adjoint,rule.required,self.qualifications.observing()))
    }
    /// A signed owned program selects fidelity separately for each operation
    /// and each phase. Missing rules retain strict CPU reference semantics.
    pub fn configure(&mut self,program:&Value)->Result<()> {
        let matrix_trial=trial::private(program)?;
        let policy=program.get("accelerationPolicy").or_else(||program.get("policy").and_then(|v|v.get("acceleration")));
        let Some(policy)=policy else{
            self.rules.clear(); self.matrix_trial=false; self.ordinary_training=false;self.exact_view_observation=false;self.consume_complete_paged_adjoint=false;self.complete_paged_forward=false;
            return Ok(())
        };
        if policy.as_object().is_none_or(|fields|fields.len()!=2||fields.keys().any(|key|!matches!(key.as_str(),"schema"|"operations"))){return Err("E_NUMERIC: exact versioned numerical policy fields".into());}
        if policy["schema"]!="asterion.acceleration-policy/1"{return Err("E_NUMERIC: versioned actual accelerator policy required".into());}
        let rules=policy["operations"].as_object().ok_or("E_NUMERIC: operation-specific acceleration policy")?;
        let mut selected=BTreeMap::new();
        for(op,phases)in rules{
            if code(op).is_none()&&op!="adamw"{return Err("E_NUMERIC: accelerator policy names no implemented owned primitive".into());}
            for(stage,v)in phases.as_object().ok_or("E_NUMERIC: phase-specific accelerator policy")?{
                if v.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"routes"|"absoluteTolerance"|"relativeTolerance"|"verification"|"required"|"maximumDispatchNanoseconds"|"exactBoundaryGuards")))||!v["required"].is_boolean()||!v["absoluteTolerance"].is_number()||!v["relativeTolerance"].is_number(){return Err("E_NUMERIC: exact per-operation fidelity and route policy".into());}
                if !matches!(stage.as_str(),"forward"|"backward"|"update")||op=="adamw"&&stage!="update"||op!="adamw"&&stage=="update"{return Err("E_NUMERIC: actual acquisition/forward policy phase".into());}
                if !matches!(v["verification"].as_str(),Some("all-output-elements"|"host-qualified-with-boundary-reference")){return Err("E_NUMERIC: independent actual reference comparison is mandatory until separately governed qualification admission exists".into());}
                let qualified=v["verification"]=="host-qualified-with-boundary-reference";
                let boundaries=v.get("exactBoundaryGuards").cloned().unwrap_or_else(||json!([]));
                if qualified&&!v["exactBoundaryGuards"].is_array(){return Err("E_NUMERIC: qualified mechanism must declare every protected exact-boundary guard".into());}
                for guard in boundaries.as_array().ok_or("E_NUMERIC: exact-boundary guard array")?{
                    if guard.as_object().is_none_or(|fields|fields.len()!=3)||!((guard["tensor"]=="output"&&guard.get("input").is_none())||(guard["input"].as_u64().is_some()&&guard.get("tensor").is_none())){return Err("E_NUMERIC: actual protected tensor boundary".into());}
                    number(guard,"threshold",f64::NAN)?;if number(guard,"referenceMargin",-1.0)?<0.0{return Err("E_NUMERIC: positive exact-boundary reference neighborhood".into());}
                }
                let absolute=number(v,"absoluteTolerance",0.0)?;let relative=number(v,"relativeTolerance",0.0)?;
                if absolute<0.0||relative<0.0{return Err("E_NUMERIC: nonnegative declared numerical error bounds".into());}
                let timeout_ns=v["maximumDispatchNanoseconds"].as_u64().filter(|x|*x>0).ok_or("E_RESOURCE: actual accelerator dispatch time allowance")?;
                let choices=v["routes"].as_array().filter(|x|!x.is_empty()).ok_or("E_NUMERIC: actual ordered accelerator routes")?;
                let mut routes=Vec::new();let mut unique=std::collections::BTreeSet::new();
                for choice in choices{if choice.as_object().is_none_or(|fields|fields.keys().any(|key|!matches!(key.as_str(),"backend"|"precision"|"quantization"))){return Err("E_NUMERIC: exact actual numerical route".into());}let backend=match choice["backend"].as_str(){Some("vulkan")=>1,Some("qnn-htp")=>2,Some("cpu-neon")=>3,_=>return Err("E_NUMERIC: unsupported actual accelerator identity".into())};
                    let precision=match choice["precision"].as_str(){Some("float32")=>1,Some("float16")=>2,Some("int8")=>3,_=>return Err("E_NUMERIC: exact selected numerical precision required".into())};
                    if backend!=2&&precision!=1||backend==2&&precision==1||backend==3&&stage!="forward"||backend==2&&stage!="forward"&&!(stage=="backward"&&precision==2&&matches!(op.as_str(),"linear"|"batch_matmul"|"mul"|"silu"|"sigmoid"|"tanh")){return Err("E_NUMERIC: backend precision/phase unavailable; HTP backward is explicit FP16 matrix or exact same-shape arithmetic only".into());}
                    if precision!=3&&choice.get("quantization").is_some(){return Err("E_NUMERIC: floating-point route cannot silently reinterpret quantization".into());}
                    if !unique.insert((backend,precision)){return Err("E_NUMERIC: repeated accelerator route".into());}
                    routes.push(Route{backend,precision,quantization:choice.get("quantization").cloned().unwrap_or(Value::Null)});
                }
                selected.insert(format!("{op}/{stage}"),Rule{routes,absolute,relative,required:v["required"].as_bool().ok_or("E_NUMERIC: route fallback policy")?,timeout_ns,qualified,boundaries});
            }
        }
        self.ordinary_training=program["policy"].get("trainingAcceleration").is_some();
        self.exact_view_observation=teaching_observation(&program["policy"]["trainingAcceleration"]);
        self.consume_complete_paged_adjoint=matched_teaching(&program["policy"]["trainingAcceleration"]);
        self.complete_paged_forward=program["policy"]["trainingAcceleration"]==TRAINING_MODE;
        if let Some(mode)=program["policy"].get("trainingAcceleration"){
            if matrix_trial||!training_mode(mode){return Err("E_PERMISSION: invalid ordinary training mode".into())}
            // A non-Android host has no Qualcomm or Adreno driver. Keep the
            // signed policy, but do not allocate speculative device buffers.
            #[cfg(not(target_os="android"))] selected.clear();
        }
        self.rules=selected;self.matrix_trial=matrix_trial;Ok(())
    }
    pub(crate) fn bind_qualifications(&mut self,configuration:&Value,trust:&crate::neutral::identity::TrustedKeys,subject:Value,now:u64,acquisition:bool)->Result<()> {
        self.parameter_scope=if acquisition{"range-qualified-private-acquisition"}else{"immutable-source"}.to_owned();
        self.qualifications.bind(configuration,trust,subject,now)
    }
    fn qualified(&self,op:&str,stage:&str,attrs:&Value,args:&[&Tensor],out:&Tensor,receipt:&Receipt,rule:&Rule,originals_f64:&[(usize,&[f64])])->Option<Value>{
        if !rule.qualified||self.qualifications.observing(){return None;}let device=device(receipt)?;
        self.qualifications.permits(op,stage,attrs,args,&out.values,&out.shape,&device,[rule.absolute,rule.relative],&rule.boundaries,&self.parameter_scope,originals_f64)
    }
    fn record_qualified(&mut self,op:&str,stage:&str,r:&Receipt,proof:Value){self.record(op,stage,r,0,None);let key=format!("{op}/{stage}/{}/{}/{}",backend(r.backend),precision(r.precision),r.status);
        if let Some(value)=self.observed.get_mut(&key){value.qualified_calls+=1;value.last_qualification=proof;}}
    pub(crate) fn record_reference(&mut self,op:&str,stage:&str,elapsed:u64,work:u64){
        if self.oracle{return;}let receipt=Receipt{execute_ns:elapsed,submitted_work:work,..Receipt::default()};self.record(op,stage,&receipt,0,None);
    }
    pub fn receipt(&self)->Value {let rows=self.observed.iter().map(|(key,v)|json!({"path":key,"calls":v.calls,"submittedWork":v.work,"prepareNanoseconds":v.prepare_ns,
        "uploadNanoseconds":v.upload_ns,"executeNanoseconds":v.execute_ns,"downloadNanoseconds":v.download_ns,"referenceNanoseconds":v.reference_ns,
        "observedDriverBuffersPeakBytes":v.peak_bytes,"vendorInternalMemoryIncluded":false,"processRssPeakBytes":v.process_rss_peak,"minimumObservedAvailableMemoryBytes":v.minimum_available,"transferBytes":v.transfer_bytes,"cacheHits":v.cache_hits,
        "actualDevice":v.actual_device,"maximumObservedThermalStatus":v.maximum_thermal,"qualifiedCallsWithoutRepeatedOracle":v.qualified_calls,"lastIndependentQualification":v.last_qualification,"rejectedComparisons":v.rejected,"maximumAbsoluteError":v.maximum_absolute,"maximumRelativeError":v.maximum_relative,"diagnostic":v.diagnostic,"actualKernelVariants":v.kernels})).collect::<Vec<_>>();
        json!({"schema":"asterion.actual-dispatch-receipt/1","paths":rows,"numericalEvaluation":self.qualifications.evaluations(),"explicitBufferAccountingScope":"process-shared-Vulkan-host-callbacks-device-buffers-HTP-client-imported-cache","qnnParameterAcquisition":self.qnn_adjoint_used,"qnnParameterAcquisitionScope":if self.qnn_nonlinear_adjoint_used{"accepted-explicit-FP16-matrix-product-or-nonlinear-adjoints"}else if self.qnn_product_adjoint_used{"accepted-explicit-FP16-matrix-or-same-shape-product-adjoints"}else{"accepted-explicit-FP16-matrix-adjoints-only"},"qnnOptimizer":false,"exactZeroOptimizerScalars":self.zero_optimizer_scalars,"avoidedRedundantNumericalRoutes":{"unqualifiedFullReference":self.avoided_unqualified_routes,"measuredSlowerThanReference":self.avoided_slower_routes,"discardedPagedProposals":self.avoided_discarded_paged_routes,"scope":"ordinary v5 optional actual route candidates; matching possible qualifications, independent evaluations and required routes remain admitted"},"avoidedRedundantOptimizerProposals":{"calls":self.avoided_optimizer_proposals,"elements":self.avoided_optimizer_elements,"scope":"ordinary v5 optional FP32 proposals cannot replace authoritative exact f64 master update; explicit qualification and mandatory requests still dispatch"},"optimizerPublication":"exact-f64-moments-and-correctly-rounded-f32-master; FP32-device-proposal-compared","referenceVerification":"all-output-elements-or-independent-host-qualification-with-exact-boundary-reference","productionCompetenceEstablished":false,"selectiveForward":{"omittedObjectiveUnrelatedNodes":self.pruned_forward_nodes},"selectiveReverse":{"omittedDifferentiableAdjoints":self.pruned_adjoint_edges,"omittedReverseNodes":self.pruned_reverse_nodes},"pagedPrimitiveCalls":self.paged,"pagedMatrixTiles":{"acceptedForward":self.paged_forward_tiles,"acceptedAdjoint":self.paged_adjoint_tiles,"acceptedQnnProposals":self.paged_qnn_tiles,"publication":"ordered-f64-reductions; split reduction proposals are checked but authoritative ordered sums are published"},
            "heterogeneousScheduler":{"pairAttempts":self.overlap.attempts,"completedPairs":self.overlap.completed_pairs,
            "observedSubmissionWindowOverlaps":self.overlap.observed_windows,"submissionWindowOverlapNanoseconds":self.overlap.window_ns,
            "pairedHostWallNanoseconds":self.overlap.wall_ns,"shapeCostEntries":self.costs.len(),
            "graphWaves":self.waves.receipt(),"reverseWaves":self.reverse_waves.receipt(),"scope":"independent matrix adjoints and dependency-ready forward and disjoint reverse graph waves; submission/completion envelopes, not actual accelerator occupancy or model throughput"}})}
    fn record(&mut self,op:&str,stage:&str,r:&Receipt,reference_ns:u64,comparison:Option<(f64,f64,bool)>){
        let key=format!("{op}/{stage}/{}/{}/{}",backend(r.backend),precision(r.precision),r.status);let value=self.observed.entry(key).or_default();
        value.calls=value.calls.saturating_add(1);value.work=value.work.saturating_add(r.submitted_work);value.prepare_ns=value.prepare_ns.saturating_add(r.prepare_ns);
        value.upload_ns=value.upload_ns.saturating_add(r.upload_ns);value.execute_ns=value.execute_ns.saturating_add(r.execute_ns);value.download_ns=value.download_ns.saturating_add(r.download_ns);
        value.reference_ns=value.reference_ns.saturating_add(reference_ns);value.peak_bytes=value.peak_bytes.max(r.allocated_bytes);value.transfer_bytes=value.transfer_bytes.saturating_add(r.transfer_bytes);value.cache_hits=value.cache_hits.saturating_add(r.cache_hits);
        value.process_rss_peak=value.process_rss_peak.max(r.process_rss_before).max(r.process_rss_after);if r.system_available_bytes>0{value.minimum_available=if value.minimum_available==0{r.system_available_bytes}else{value.minimum_available.min(r.system_available_bytes)};}
        if let Some(device)=device(r){let name=ctext(&r.backend_build);if value.kernels.len()<16||value.kernels.contains_key(&name){*value.kernels.entry(name).or_insert(0)+=1;}value.actual_device=device;}if r.thermal_status<=6{value.maximum_thermal=Some(value.maximum_thermal.map(|old|old.max(r.thermal_status)).unwrap_or(r.thermal_status));}
        if let Some((a,z,ok))=comparison{value.maximum_absolute=value.maximum_absolute.max(a);value.maximum_relative=value.maximum_relative.max(z);if !ok{value.rejected+=1;}}
        if value.diagnostic.is_empty(){let raw=r.diagnostic.iter().take_while(|x|**x!=0).map(|x|*x as u8).collect::<Vec<_>>();value.diagnostic=String::from_utf8_lossy(&raw).into_owned();}
    }
}
fn backend(x:u32)->&'static str{match x{1=>"vulkan",2=>"qnn-htp",3=>"cpu-neon",_=>"cpu-reference"}}
fn precision(x:u32)->&'static str{match x{2=>"float16",3=>"int8",_=>"float32"}}
pub(crate) const TRAINING_MODE:&str="asterion.heterogeneous-training/6";
const TRAINING_MODE_V5:&str="asterion.heterogeneous-training/5";
const TRAINING_MODE_V4:&str="asterion.heterogeneous-training/4";
const TRAINING_MODE_V3:&str="asterion.heterogeneous-training/3";
const TRAINING_MODE_V2:&str="asterion.heterogeneous-training/2";
const TRAINING_MODE_V1:&str="asterion.heterogeneous-training/1";
pub(crate) fn training_mode(mode:&Value)->bool{mode==TRAINING_MODE||mode==TRAINING_MODE_V5||mode==TRAINING_MODE_V4||mode==TRAINING_MODE_V3||mode==TRAINING_MODE_V2||mode==TRAINING_MODE_V1}
pub(crate) fn matched_teaching(mode:&Value)->bool{mode==TRAINING_MODE||mode==TRAINING_MODE_V5}
pub(crate) fn teaching_observation(mode:&Value)->bool{matched_teaching(mode)||mode==TRAINING_MODE_V4}
/// Ordinary acquisition, distinct from strict one-matrix diagnostics. FP16
/// is admitted only after comparison to the independently computed reference;
/// unsupported kernels fall back without changing the model or optimizer.
pub(crate) fn training_policy(mode:&Value)->Result<Value>{
    if !training_mode(mode){return Err("E_PERMISSION: unknown heterogeneous training policy".into())}
    let gpu=json!({"backend":"vulkan","precision":"float32"});
    let npu=json!({"backend":"qnn-htp","precision":"float16"});
    let rule=|routes:Value,absolute:f64,relative:f64| {
        let mut value=json!({
            "routes":routes,"absoluteTolerance":absolute,"relativeTolerance":relative,
            "verification":"all-output-elements","required":false,"maximumDispatchNanoseconds":2_000_000_000u64
        });
        if mode!=TRAINING_MODE_V1{
            // Existing independent qualification machinery must establish
            // the exact device, shapes, graph, value domain and guard scope.
            // Without a matching signed proof every output is compared.
            value["verification"]=json!("host-qualified-with-boundary-reference");
            value["exactBoundaryGuards"]=json!([]);
        }
        value
    };
    let mut operations=serde_json::Map::new();
    for op in ["linear","batch_matmul"]{
        operations.insert(op.into(),json!({
            "forward":rule(json!([npu,gpu]),0.0001,0.001),
            "backward":rule(json!([npu,gpu]),0.00001,0.001)}));
    }
    for op in ["conv","conv_transpose","attention","rms_norm","group_norm","softmax","bilinear"]{
        operations.insert(op.into(),json!({
            "forward":rule(json!([gpu]),0.00001,0.0001),
            "backward":rule(json!([gpu]),0.00001,0.0001)}));
    }
    if teaching_observation(mode)||mode==TRAINING_MODE_V3{
        // The driver already has actual explicit FP16 forward lowerings.
        // SiLU now fuses its nonlinear gate and product within one HTP graph.
        // Use the ordinary measured cost/reference controller rather than
        // assuming an accelerator wins every inexpensive tensor operation.
        for op in ["add","sub","div","relu","sigmoid","silu","tanh","exp","log","sqrt"]{
            operations.insert(op.into(),json!({
                "forward":rule(json!([npu,gpu]),0.0001,0.001),
                "backward":rule(if teaching_observation(mode)&&matches!(op,"silu"|"sigmoid"|"tanh"){json!([npu,gpu])}else{json!([gpu])},0.00001,0.001)}));
        }
        operations.insert("mul".into(),json!({
            "forward":rule(json!([npu,gpu]),0.0001,0.001),
            "backward":rule(json!([npu,gpu]),0.00001,0.001)}));
    }
    // GPU proposes an update, while the independent CPU f64 master slots
    // and rounded master weights remain authoritative.
    let mut update=rule(json!([gpu]),0.000001,0.0001);
    update["verification"]=json!("all-output-elements");
    if mode!=TRAINING_MODE_V1{update.as_object_mut().unwrap().remove("exactBoundaryGuards");}
    operations.insert("adamw".into(),json!({"update":update}));
    let value=json!({"schema":"asterion.acceleration-policy/1","operations":operations});
    State::default().configure(&json!({"accelerationPolicy":value}))?;
    Ok(value)
}
pub(crate) fn check_training_receipt(request:&Value,receipt:&Value)->Result<()>{
    let choice=request["authority"].get("trainingAcceleration");
    if choice!=receipt.get("trainingAcceleration"){return Err("E_STALE: ordinary training grant changed".into())}
    if let Some(mode)=choice{
        let policy=&receipt["checkpoint"]["numericalPolicy"];
        if policy["reference"]!="native-f32-edges-f64-adjoints-adamw-v1"||
            policy["acceleration"]!=training_policy(mode)?||
            receipt["dispatch"]["schema"]!="asterion.actual-dispatch-receipt/1"||
            receipt["dispatch"]["qnnOptimizer"]!=false||
            receipt["dispatch"]["productionCompetenceEstablished"]!=false{
            return Err("E_STALE: altered ordinary training numerical policy".into())
        }
    }
    Ok(())
}
fn code(op:&str)->Option<u32>{Some(match op{"add"=>1,"sub"=>2,"mul"=>3,"div"=>4,"relu"=>5,"sigmoid"=>6,"silu"=>7,"tanh"=>8,"exp"=>9,"log"=>10,"sqrt"=>11,"sin"=>12,"cos"=>13,"softplus"=>14,"clamp"=>15,"linear"=>20,"batch_matmul"=>21,"conv"=>22,"conv_transpose"=>23,"rms_norm"=>24,"group_norm"=>25,"softmax"=>26,"attention"=>27,"bilinear"=>28,"adamw"=>40,_=>return None})}
#[repr(C)]
#[derive(Clone,Copy)]
struct RawTensor {data:*const f32,count:u64,rank:u32,dims:[u32;16],scale:f32,zero_point:i32}
impl Default for RawTensor{fn default()->Self{Self{data:std::ptr::null(),count:0,rank:0,dims:[1;16],scale:0.0,zero_point:0}}}
#[repr(C)]
struct Request {abi:u32,backend:u32,precision:u32,stage:u32,operation:u32,argument:u32,input_count:u32,
    params:[u32;32],scalars:[f32;16],inputs:[RawTensor;6],output:RawTensor,destination:*mut f32,
    maximum_bytes:u64,maximum_work:u64,timeout_ns:u64,cancelled:Option<extern "C" fn(*mut c_void)->c_int>,cancellation:*mut c_void}
#[repr(C)]
struct Receipt {abi:u32,backend:u32,precision:u32,status:u32,prepare_ns:u64,upload_ns:u64,execute_ns:u64,download_ns:u64,submitted_work:u64,
    allocated_bytes:u64,transfer_bytes:u64,cache_hits:u64,process_rss_before:u64,process_rss_after:u64,system_available_bytes:u64,device_vendor:u32,device_id:u32,driver_version:u32,thermal_status:u32,diagnostic:[c_char;192],driver_digest:[c_char;65],backend_build:[c_char;256],hardware_identity:[c_char;512]}
impl Default for Receipt{fn default()->Self{Self{abi:1,backend:0,precision:1,status:0,prepare_ns:0,upload_ns:0,execute_ns:0,download_ns:0,submitted_work:0,
    allocated_bytes:0,transfer_bytes:0,cache_hits:0,process_rss_before:0,process_rss_after:0,system_available_bytes:0,device_vendor:0,device_id:0,driver_version:0,thermal_status:u32::MAX,diagnostic:[0;192],driver_digest:[0;65],backend_build:[0;256],hardware_identity:[0;512]}}}
#[repr(C)]
#[derive(Default)]
struct Timing{first_submit_ns:u64,last_completion_ns:u64,submissions:u64,completions:u64}
#[cfg(target_os="android")]
#[link(name="asterion_accel")]
extern "C" {fn asterion_accel_dispatch_v1(request:*const Request,receipt:*mut Receipt)->c_int;
    fn asterion_accel_dispatch_timed_v1(request:*const Request,receipt:*mut Receipt,timing:*mut Timing)->c_int;
    fn asterion_accel_bind_process_memory_v1(owner:*mut c_void,
        acquire:unsafe extern "C" fn(*mut c_void,u64)->c_int,release:unsafe extern "C" fn(*mut c_void,u64))->c_int;
    fn asterion_accel_system_memory_v1(available:*mut u64,total:*mut u64)->c_int;
    fn asterion_accel_host_receipt_v1(receipt:*mut Receipt)->c_int;fn asterion_accel_thermal_status_v1()->u32;
    fn asterion_accel_monotonic_ns_v1()->u64;
    fn asterion_accel_library_path_v1(path:*const c_char)->c_int;
    fn asterion_accel_thermal_v1(status:u32);fn asterion_accel_trim_v1();
    fn asterion_accel_cache_read_v1(backend:u32,bytes:*mut c_void,capacity:u64,written:*mut u64)->c_int;
    fn asterion_accel_cache_write_v1(backend:u32,bytes:*const c_void,length:u64)->c_int;}
#[cfg(target_os="android")]
pub(crate) fn observed_system_memory()->Result<(u64,u64)>{
    let(mut available,mut total)=(0,0);
    if unsafe{asterion_accel_system_memory_v1(&mut available,&mut total)}!=0{
        return Err("E_UNAVAILABLE: observed Android memory capacity".into());
    }
    Ok((available,total))
}
#[cfg(target_os="android")]
pub(crate) fn bind_process_memory(owner:*mut c_void,
    acquire:unsafe extern "C" fn(*mut c_void,u64)->c_int,release:unsafe extern "C" fn(*mut c_void,u64))->Result<()>{
    if unsafe{asterion_accel_bind_process_memory_v1(owner,acquire,release)}!=0{
        return Err("E_CONFLICT: configure process memory before any live accelerator dispatch or cache allocation".into());
    }
    Ok(())
}
extern "C" fn cancelled(raw:*mut c_void)->c_int{if raw.is_null(){return 1;} // Raw capability lives through the synchronous driver call only.
    unsafe{(&*(raw as *const AtomicBool)).load(Ordering::Relaxed)as c_int}}
fn raw_tensor(t:&Tensor)->Result<RawTensor>{let mut raw=RawTensor::default();raw.data=t.values.as_ptr();raw.count=u64::try_from(t.values.len())?;raw.rank=u32::try_from(t.shape.len())?;
    if t.shape.len()>16{return Err("E_LIMIT: accelerator rank".into());}for(i,n)in t.shape.iter().enumerate(){raw.dims[i]=u32::try_from(*n)?;}Ok(raw)}
fn finite_cast(v:f64)->Result<f32>{let value=v as f32;if !value.is_finite(){return Err("E_NUMERIC: accelerated input outside selected finite precision".into());}Ok(value)}
fn request(op:&str,args:&[&Tensor],out:&Tensor,attrs:&Value,route:&Route,stage:u32,argument:u32,rule:&Rule,b:&Budget,c:&AtomicBool)->Result<Request>{
    let mut r=Request{abi:1,backend:route.backend,precision:route.precision,stage,operation:code(op).ok_or("E_CAPABILITY: actual numerical lowering")?,argument,input_count:u32::try_from(args.len())?,
        params:[0;32],scalars:[0.0;16],inputs:[RawTensor::default();6],output:raw_tensor(out)?,destination:std::ptr::null_mut(),maximum_bytes:b.max_bytes.saturating_sub(b.live_bytes),maximum_work:0,timeout_ns:rule.timeout_ns,
        cancelled:Some(cancelled),cancellation:c as *const AtomicBool as *mut c_void};
    if args.len()>4{return Err("E_LIMIT: generic accelerator arity".into());}for(i,t)in args.iter().enumerate(){r.inputs[i]=raw_tensor(t)?;}
    r.params[18]=u32::try_from(out.shape.len())?;
    match op{
        "linear"=>{let w=args[1];r.params[19]=u32::try_from(args[0].values.len()/w.shape[1])?;r.params[20]=u32::try_from(w.shape[0])?;r.params[21]=u32::try_from(w.shape[1])?;},
        "batch_matmul"=>{let a=args[0];r.params[19]=u32::try_from(a.shape[0])?;r.params[20]=u32::try_from(a.shape[1])?;r.params[21]=u32::try_from(a.shape[2])?;r.params[22]=u32::try_from(args[1].shape[2])?;},
        "conv"|"conv_transpose"=>{let dimensions=args[0].shape.len()-2;r.params[19]=u32::try_from(dimensions)?;r.params[20]=u32::try_from(args[0].shape[1])?;
            let shape=owned_inference::primitive_shape(op,args,attrs)?;r.params[21]=u32::try_from(shape[1])?;let stride=integers(&attrs["stride"])?;let pad=integers(&attrs["padding"])?;
            for i in 0..3{r.params[22+i]=1;r.params[25+i]=1;r.params[28+i]=1;}
            for i in 0..dimensions{let axis=3-dimensions+i;r.params[22+axis]=u32::try_from(args[0].shape[2+i])?;r.params[25+axis]=u32::try_from(shape[2+i])?;r.params[28+axis]=u32::try_from(stride[i])?;
                if pad[i]>1<<24{return Err("E_LIMIT: exact accelerator padding extent".into());}r.scalars[8+axis]=pad[i]as f32;}},
        "rms_norm"=>{r.params[19]=u32::try_from(*args[0].shape.last().ok_or("E_MODEL: RMS norm rank")?)?;r.scalars[0]=finite_cast(number(attrs,"epsilon",1e-6)?)?;},
        "group_norm"=>{r.params[19]=u32::try_from(args[0].shape[1])?;r.params[20]=u32::try_from(integer(attrs,"groups")?)?;r.params[21]=u32::try_from(extent(&args[0].shape[2..])?)?;r.scalars[0]=finite_cast(number(attrs,"epsilon",1e-5)?)?;},
        "softmax"=>{let axis=integer(attrs,"axis")?;r.params[19]=u32::try_from(extent(&args[0].shape[axis+1..])?)?;r.params[20]=u32::try_from(args[0].shape[axis])?;},
        "attention"=>{let heads=integer(attrs,"heads")?;r.params[19]=u32::try_from(heads)?;r.params[20]=u32::try_from(args[0].shape[1])?;r.params[21]=u32::try_from(args[1].shape[1])?;r.params[22]=u32::try_from(args[0].shape[2])?;r.params[23]=u32::try_from(args[0].shape[2]/heads)?;r.params[24]=u32::from(attrs["causal"]==true);},
        "bilinear"=>{r.params[19]=u32::try_from(integer(attrs,"height")?)?;r.params[20]=u32::try_from(integer(attrs,"width")?)?;},
        _=>{r.scalars[0]=finite_cast(number(attrs,"scalar",0.0)?)?;r.scalars[1]=finite_cast(number(attrs,"min",f32::MIN as f64)?)?;r.scalars[2]=finite_cast(number(attrs,"max",f32::MAX as f64)?)?;}
    }
    if route.precision==3{let inputs=route.quantization["inputs"].as_array().ok_or("E_NUMERIC: calibrated per-tensor INT8 input ranges")?;
        if inputs.len()!=args.len(){return Err("E_NUMERIC: INT8 calibration must cover actual inputs".into());}
        for(i,v)in inputs.iter().enumerate(){quantize(&mut r.inputs[i],v)?;}quantize(&mut r.output,&route.quantization["output"])?;
        if route.quantization["evidence"].as_array().is_none_or(|v|v.is_empty()){return Err("E_NUMERIC: INT8 requires independent range-calibration lineage".into());}}
    Ok(r)
}
fn quantize(t:&mut RawTensor,v:&Value)->Result<()>{t.scale=finite_cast(number(v,"scale",0.0)?)?;t.zero_point=i32::try_from(v["zeroPoint"].as_i64().ok_or("E_NUMERIC: quantized zero point")?)?;
    if t.scale<=0.0||!(-128..=127).contains(&t.zero_point){return Err("E_NUMERIC: valid calibrated INT8 scale and zero point required".into());}Ok(())}
fn work(op:&str,args:&[&Tensor],attrs:&Value,output:usize,stage:u32,argument:usize)->Result<u64>{
    let factor=match op{
        "linear"=>{let width=args[1].shape[1];let n=if stage==0{width}else if argument==0{args[1].shape[0]}else{args[0].values.len()/width};u64::try_from(n)?},
        "batch_matmul"=>{let n=if stage==0{args[0].shape[2]}else if argument==0{args[1].shape[2]}else{args[0].shape[1]};u64::try_from(n)?},
        "conv"|"conv_transpose"=>{let spatial=owned_inference::primitive_shape(op,args,attrs)?;let kernel=extent(&args[1].shape[2..])?as u64;
            (if stage==0{(args[0].shape[1]as u64).checked_mul(kernel)}else if argument==0{(spatial[1]as u64).checked_mul(kernel)}else{(spatial[0]as u64).checked_mul(extent(&spatial[2..])?as u64)}).ok_or("E_LIMIT: convolution enumeration")?},
        "rms_norm"=>{let n=if stage==1&&argument==1{args[0].values.len()}else{*args[0].shape.last().ok_or("E_MODEL: RMS norm extent")?};u64::try_from(n)?},
        "group_norm"=>args[0].values.len()as u64,
        "softmax"=>args[0].shape[integer(attrs,"axis")?]as u64,
        "attention"=>{let keys=args[1].shape[1]as u64;let width=(args[0].shape[2]/integer(attrs,"heads")?)as u64;
            let rows=if stage==1&&argument!=0{args[0].shape[1]as u64}else{1};keys.checked_mul(width).and_then(|v|v.checked_mul(rows)).and_then(|v|v.checked_mul(8)).ok_or("E_LIMIT: streamed attention arithmetic")?},
        "bilinear"=>if stage==0{4}else{(integer(attrs,"height")?as u64).checked_mul(integer(attrs,"width")?as u64).ok_or("E_LIMIT: interpolation adjoint enumeration")?},
        _=>if stage==0{1}else{extent(&owned_inference::primitive_shape(op,args,attrs)?)?as u64},
    };
    (output as u64).checked_mul(factor).and_then(|v|v.checked_mul(32)).ok_or_else(||"E_LIMIT: actual accelerator arithmetic".into())
}
// Admit the padded arithmetic before any shader submission. A tight grant
// leaves the ordinary logical matrix route available rather than overspending.
fn matrix_work_ceiling(r:&Request,b:&Budget)->Result<u64>{
    let logical=r.maximum_work;
    if r.backend!=1||r.stage>1||r.stage==1&&r.argument>1{return Ok(logical);}
    let (batches,m,n,k)=match (r.operation,r.stage,r.argument){
        (20,0,_)=>(1,r.params[19],r.params[20],r.params[21]),
        (20,1,0)=>(1,r.params[19],r.params[21],r.params[20]),
        (20,1,1)=>(1,r.params[20],r.params[21],r.params[19]),
        (21,0,_)=>(r.params[19],r.params[20],r.params[22],r.params[21]),
        (21,1,0)=>(r.params[19],r.params[20],r.params[21],r.params[22]),
        (21,1,1)=>(r.params[19],r.params[21],r.params[22],r.params[20]),
        _=>return Ok(logical),
    };
    if m<32||n<32||k<8||batches==0{return Ok(logical);}
    let padded=(batches as u64).checked_mul((m as u64).div_ceil(64)*64)
        .and_then(|v|v.checked_mul((n as u64).div_ceil(64)*64))
        .and_then(|v|v.checked_mul((k as u64).div_ceil(8)*8))
        .and_then(|v|v.checked_mul(32));
    let transfer=transfer_ceiling(r)?;
    let remaining=b.max_work.saturating_sub(b.work).saturating_sub(transfer).saturating_sub(1);
    Ok(padded.filter(|p|*p<=remaining&&*p<=logical.saturating_mul(4)).map_or(logical,|p|p.max(logical)))
}
fn ctext(bytes:&[c_char])->String{let raw=bytes.iter().take_while(|x|**x!=0).map(|x|*x as u8).collect::<Vec<_>>();String::from_utf8_lossy(&raw).into_owned()}
fn device(receipt:&Receipt)->Option<Value>{let digest=ctext(&receipt.driver_digest);let build=ctext(&receipt.backend_build);let hardware=ctext(&receipt.hardware_identity);
    if digest.len()!=64||!digest.bytes().all(|c|c.is_ascii_hexdigit())||build.is_empty()||hardware.is_empty(){return None;}
    Some(json!({"backend":backend(receipt.backend),"precision":precision(receipt.precision),"vendor":receipt.device_vendor,"deviceId":receipt.device_id,
        "driverVersion":receipt.driver_version,"runtimeAbi":receipt.abi,"codeDigest":digest,"backendBuild":build,"hardwareIdentity":hardware}))
}
fn nanos(start:Instant)->u64{u64::try_from(start.elapsed().as_nanos()).unwrap_or(u64::MAX)}
// Error tolerance cannot authorize a different discrete outcome. Values in a
// declared exact neighborhood must equal the reference, not merely be close.
fn output_boundary(candidate:f64,reference:f64,rule:&Rule)->bool{
    rule.boundaries.as_array().is_some_and(|guards|guards.iter().filter(|g|g["tensor"]=="output").all(|g|{
        let Some(t)=g["threshold"].as_f64()else{return false};let Some(m)=g["referenceMargin"].as_f64()else{return false};
        candidate.partial_cmp(&t)==reference.partial_cmp(&t)&&
        ((candidate-t).abs().min((reference-t).abs())>m||candidate==reference)
    }))
}
fn compare(candidate:&[f32],reference:&[f32],rule:&Rule)->(f64,f64,bool){let(mut absolute,mut relative,mut okay)=(0.0f64,0.0f64,true);
    if candidate.len()!=reference.len(){return (f64::MAX,f64::MAX,false);}
    for(a,z)in candidate.iter().zip(reference){let delta=(*a as f64-*z as f64).abs();let rel=delta/(z.abs()as f64).max(f64::MIN_POSITIVE);absolute=absolute.max(delta);relative=relative.max(rel.min(f64::MAX));
        if !a.is_finite()||!z.is_finite()||delta>rule.absolute+rule.relative*(*z as f64).abs()||!output_boundary(*a as f64,*z as f64,rule){okay=false;}}
    (absolute,relative,okay)
}
fn compare64(candidate:&[f32],reference:&[f64],rule:&Rule)->(f64,f64,bool){let(mut absolute,mut relative,mut okay)=(0.0f64,0.0f64,true);
    if candidate.len()!=reference.len(){return (f64::MAX,f64::MAX,false);}
    for(a,z)in candidate.iter().zip(reference){let delta=(*a as f64-*z).abs();let rel=delta/z.abs().max(f64::MIN_POSITIVE);absolute=absolute.max(delta);relative=relative.max(rel.min(f64::MAX));
        if !a.is_finite()||!z.is_finite()||delta>rule.absolute+rule.relative*z.abs()||!output_boundary(*a as f64,*z,rule){okay=false;}}
    (absolute,relative,okay)
}
fn transfer_ceiling(r:&Request)->Result<u64>{
    let(width,inputs,metadata)=match r.backend{
        1=>(4u64,r.inputs.len(),(144*std::mem::size_of::<u32>())as u64),
        2=>(if r.precision==3{1}else{2},usize::try_from(r.input_count)?,0),
        3=>return Ok(0),
        _=>return Err("E_INTEGRITY: unknown transfer backend".into()),
    };
    let inputs=r.inputs.get(..inputs).ok_or("E_LIMIT: accelerator transfer input arity")?;
    let initial=if r.backend==2&&r.stage==1{r.output.count.checked_add(r.inputs[4].count).ok_or("E_LIMIT: QNN adjoint transfer")?}else{r.output.count};
    let sum=inputs.iter().try_fold(initial,|sum,input|sum.checked_add(
        if r.backend==1{input.count.max(1)}else{input.count}).ok_or("E_LIMIT: accelerator transfer elements"))?;
    sum.checked_mul(width).and_then(|bytes|bytes.checked_add(metadata)).ok_or_else(||"E_LIMIT: accelerator transfer bytes".into())
}
fn settle_driver_receipt(b:&mut Budget,r:&Request,receipt:&Receipt,transfer:u64,admitted:u64)->Result<()>{
    if receipt.submitted_work>r.maximum_work||receipt.transfer_bytes>transfer||receipt.allocated_bytes>r.maximum_bytes{
        return Err("E_INTEGRITY: accelerator work, transfer or allocation receipt exceeds its admission".into());
    }
    let used=receipt.submitted_work.checked_add(receipt.transfer_bytes).ok_or("E_LIMIT: measured accelerator work")?;
    // The global explicit backend peak was observed alongside the live Rust
    // tensors. Opaque SDK/driver-private memory is not included in this number.
    b.settle_admitted_work(admitted,used)?;
    b.reserve(receipt.allocated_bytes)?;b.release(receipt.allocated_bytes);
    Ok(())
}
fn dispatch_accounted(r:&Request,op:&str,args:&[&Tensor],out:&mut Tensor,b:&mut Budget,c:&AtomicBool)->Result<Receipt>{
    let transfer=transfer_ceiling(r)?;
    let admitted=r.maximum_work.checked_add(transfer).ok_or("E_LIMIT: complete accelerator submission and transfer work")?;
    b.charge(admitted.checked_add(1).ok_or("E_LIMIT: accelerator dispatch control work")?,c)?;
    // If the driver violates its ABI or does not yield an interpretable
    // receipt, retain the conservative admitted work instead of refunding it.
    let receipt=dispatch(r,op,args,out)?;
    let stage=match r.stage{0=>"forward",1=>"backward",2=>"update",_=>"unknown"};
    if let Err(error)=settle_driver_receipt(b,r,&receipt,transfer,admitted){
        b.acceleration.record(op,stage,&receipt,0,None);return Err(error);
    }
    if receipt.status==4||receipt.status==7||c.load(Ordering::Acquire){
        b.acceleration.record(op,stage,&receipt,0,None);
        return if receipt.status==7{Err("E_THERMAL: native acceleration checkpoint required".into())}
            else{Err("E_CANCELLED: native acceleration result withheld".into())};
    }
    Ok(receipt)
}
fn observe_probe(op:&str,phase:&str,attrs:&Value,args:&[&Tensor],out:&Tensor,reference:crate::native_acceleration_qualification::Reference<'_>,receipt:&Receipt,rule:&Rule,originals:&[(usize,&[f64])],b:&mut Budget,c:&AtomicBool)->Result<()> {
    if !b.acceleration.qualifications.observing(){return Ok(());}let Some(device)=device(receipt)else{return Ok(())};
    let elements=args.iter().try_fold(out.values.len()as u64,|sum,tensor|sum.checked_add(tensor.values.len()as u64).ok_or("E_LIMIT: numerical evaluation input work"))?;
    b.charge(elements.checked_mul(16).ok_or("E_LIMIT: numerical held-out comparison work")?,c)?;
    let scope=b.acceleration.parameter_scope.clone();b.acceleration.qualifications.observe(op,phase,attrs,args,out,reference,&device,[rule.absolute,rule.relative],&rule.boundaries,&scope,originals)
}
// The return value also covers early ABI exits in which the vendor bridge
// has not initialized its receipt. A preinitialized OK receipt never wins.
#[cfg(any(test,target_os="android"))]
fn validate_dispatch_status(returned:c_int,receipt:&Receipt)->Result<()>{
    if !(0..=7).contains(&returned)||receipt.status!=returned as u32{
        return Err("E_INTEGRITY: accelerator ABI status and receipt disagree".into());
    }
    Ok(())
}
fn dispatch(r:&Request,op:&str,args:&[&Tensor],out:&mut Tensor)->Result<Receipt>{dispatch_timed(r,op,args,out,None)}
fn dispatch_timed(r:&Request,op:&str,args:&[&Tensor],out:&mut Tensor,timing:Option<&mut Timing>)->Result<Receipt>{let mut receipt=Receipt{backend:r.backend,precision:r.precision,..Receipt::default()};
    if r.backend==3{
        #[cfg(target_os="android")]unsafe{let _=asterion_accel_host_receipt_v1(&mut receipt);}
        if receipt.abi!=1||receipt.backend!=3||receipt.precision!=1{return Err("E_INTEGRITY: actual NEON host receipt identity mismatch".into());}
        if r.stage!=0||r.precision!=1{receipt.status=2;return Ok(receipt);}
        // A standalone build with no captured toolchain identity can execute
        // and compare, but cannot obtain a repeat-oracle bypass qualification.
        if let (Some(compiler),Some(flags))=(option_env!("ASTERION_NUMERIC_RUST_BUILD"),option_env!("ASTERION_NUMERIC_RUST_FLAGS")){
            use sha2::{Digest,Sha256};let build=format!("aarch64-owned-neon/1;{:x}",Sha256::digest(format!("{compiler}\n{flags}")));
            for(slot,byte)in receipt.backend_build.iter_mut().zip(build.bytes()){*slot=byte as c_char;}
        }
        let start=Instant::now();let mut timing=timing;
        #[cfg(target_os="android")]if let Some(t)=timing.as_deref_mut(){t.first_submit_ns=unsafe{asterion_accel_monotonic_ns_v1()};t.submissions=1;}
        let mut control=CpuControl::new(r,receipt.thermal_status);
        receipt.status=match neon(op,args,&mut out.values,&mut control){Ok(true)=>0,Ok(false)=>2,Err(status)=>status};receipt.execute_ns=nanos(start);receipt.submitted_work=control.completed;
        #[cfg(target_os="android")]if let Some(t)=timing.as_deref_mut(){t.last_completion_ns=unsafe{asterion_accel_monotonic_ns_v1()};t.completions=1;}
        let diagnostic=match receipt.status{2=>"no actual NEON operator lowering",3=>"bounded NEON dispatch time/work allowance exhausted; private result withheld",4=>"NEON cancelled before result promotion",7=>"Android reports critical thermal pressure; native checkpoint required",_=>""};
        for(slot,byte)in receipt.diagnostic.iter_mut().zip(diagnostic.bytes()){*slot=byte as c_char;}
        if let Some(thermal)=control.peak_thermal{receipt.thermal_status=thermal;}
        #[cfg(target_os="android")]{let mut after=Receipt::default();unsafe{let _=asterion_accel_host_receipt_v1(&mut after);}
            receipt.process_rss_after=after.process_rss_after;if after.system_available_bytes>0{receipt.system_available_bytes=if receipt.system_available_bytes==0{after.system_available_bytes}else{receipt.system_available_bytes.min(after.system_available_bytes)};}}
        return Ok(receipt);
    }
    #[cfg(target_os="android")]{
        crate::host::ensure_acceleration_process_admission()?;
        let status=unsafe{if let Some(timing)=timing{asterion_accel_dispatch_timed_v1(r,&mut receipt,timing)}else{asterion_accel_dispatch_v1(r,&mut receipt)}};
        validate_dispatch_status(status,&receipt)?;
    }
    #[cfg(not(target_os="android"))]{receipt.status=1;}
    if receipt.abi!=1||receipt.backend!=r.backend||receipt.precision!=r.precision{return Err("E_INTEGRITY: actual backend receipt identity mismatch".into());}Ok(receipt)
}

/// The oracle path is a distinct implementation. Strict or protected exact
/// boundaries use zero tolerances. An inaccurate device candidate never wins
/// merely because its backend is preferred.
pub(crate) fn forward(op:&str,args:&[&Tensor],attrs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Option<Tensor>>{
    if b.acceleration.oracle||!b.acceleration.matrix_available(op){return Ok(None);}let Some(rule)=b.acceleration.rules.get(&format!("{op}/forward")).cloned()else{return Ok(None)};
    let shape=owned_inference::primitive_shape(op,args,attrs)?;let count=extent(&shape)?;let bytes=u64::try_from(count)?.checked_mul(4).ok_or("E_LIMIT: accelerator output scratch")?;
    let baseline=b.live_bytes;
    if !rule.required&&bytes.checked_mul(2).is_none_or(|n|n>b.max_bytes.saturating_sub(baseline)){return Ok(None)}
    let trial=b.acceleration.private_matrix_trial();
    if trial&&!b.acceleration.begin_matrix(op,args,count,bytes,b.max_bytes.saturating_sub(baseline)){return Ok(None);}
    let result=(||{b.reserve(bytes.checked_mul(2).ok_or("E_LIMIT: accelerator/reference coexistence")?)?;let mut reference:Option<Tensor>=None;
        let logical_work=work(op,args,attrs,count,0,0)?;
        let routes=if trial{rule.routes.clone()}else{b.acceleration.ranked(op,0,0,args,&rule.routes,logical_work)};
        if routes.is_empty(){return Ok(None)}
        for route in &routes{cancellation(c)?;let mut candidate=Tensor{shape:shape.clone(),values:vec![0.0;count]};
            let mut r=request(op,args,&candidate,attrs,route,0,0,&rule,b,c)?;r.destination=candidate.values.as_mut_ptr();r.maximum_work=logical_work;r.maximum_work=matrix_work_ceiling(&r,b)?;
            if r.maximum_bytes<bytes||trial&&!trial::fits(&r,b)?{continue;}
            let receipt=dispatch_accounted(&r,op,args,&mut candidate,b,c)?;
            if receipt.status!=0{b.acceleration.observe_cost(op,0,0,args,route,&receipt,false);b.acceleration.record(op,"forward",&receipt,0,None);continue;}
            cancellation(c)?;if let Some(proof)=b.acceleration.qualified(op,"forward",attrs,args,&candidate,&receipt,&rule,&[]){b.acceleration.observe_cost(op,0,0,args,route,&receipt,true);b.acceleration.record_qualified(op,"forward",&receipt,proof);return Ok(Some(candidate));}
            let mut ref_ns=0;
            if reference.is_none(){let start=Instant::now();b.acceleration.oracle=true;let output=owned_inference::primitive_reference(op,args,attrs,b,c);b.acceleration.oracle=false;reference=Some(output?);ref_ns=nanos(start);}
            b.charge(count as u64,c)?;
            let oracle=&reference.as_ref().ok_or("E_INVARIANT: actual numerical oracle")?.values;
            let mut comparison=compare(&candidate.values,oracle,&rule);
            if trial {
                b.charge(count as u64,c)?;
                comparison.2 &= receipt.submitted_work>0 && device(&receipt).is_some() &&
                    trial::exact(&candidate.values,oracle,c)?;
            }
            b.acceleration.observe_cost(op,0,0,args,route,&receipt,comparison.2);
            b.acceleration.reference_cost(op,0,0,args,route,ref_ns);
            b.acceleration.record(op,"forward",&receipt,ref_ns,Some(comparison));
            if !trial{
                observe_probe(op,"forward",attrs,args,&candidate,crate::native_acceleration_qualification::Reference::F32(oracle),&receipt,&rule,&[],b,c)?;
            }
            if comparison.2{return Ok(Some(candidate));}
        }
        if rule.required{return Err("E_NUMERIC: no requested backend met the actual mechanism fidelity".into());}
        if reference.is_some(){let receipt=Receipt{backend:0,..Receipt::default()};b.acceleration.record(op,"forward",&receipt,0,None);}Ok(reference)
    })();b.live_bytes=baseline;result
}
fn cancellation(c:&AtomicBool)->Result<()>{if c.load(Ordering::Relaxed){Err("E_CANCELLED".into())}else{Ok(())}}

// A request borrows immutable tensors, one disjoint output and the caller's
// cancellation flag. The only cross-thread transport is this scoped borrow;
// both calls are joined before any input/output storage can be released.
struct ScopedRequest<'a>(&'a Request);
unsafe impl Send for ScopedRequest<'_>{}
impl ScopedRequest<'_>{
    fn run(self,op:&str,args:&[&Tensor],out:&mut Tensor)->(std::result::Result<Receipt,String>,Timing){
        let mut timing=Timing::default();
        (dispatch_timed(self.0,op,args,out,Some(&mut timing)).map_err(|e|e.to_string()),timing)
    }
}
fn paired_dispatch(r0:&mut Request,r1:&mut Request,op:&str,args:&[&Tensor],out0:&mut Tensor,out1:&mut Tensor,b:&mut Budget,c:&AtomicBool)->Result<Option<[Receipt;2]>>{
    if r0.backend==r1.backend{return Ok(None);}
    cancellation(c)?;
    const WORKER_RESIDENCY:u64=2<<20;
    let transfer0=transfer_ceiling(r0)?;let transfer1=transfer_ceiling(r1)?;
    let admitted0=r0.maximum_work.checked_add(transfer0).ok_or("E_LIMIT: pair submission")?;
    let admitted1=r1.maximum_work.checked_add(transfer1).ok_or("E_LIMIT: pair submission")?;
    let admitted=admitted0.checked_add(admitted1).and_then(|n|n.checked_add(2)).ok_or("E_LIMIT: combined pair work")?;
    if admitted>b.max_work.saturating_sub(b.work)||WORKER_RESIDENCY>b.max_bytes.saturating_sub(b.live_bytes){return Ok(None);}
    let base=b.live_bytes;b.reserve(WORKER_RESIDENCY)?;b.charge(admitted,c)?;
    // Both ceilings govern one *combined* backend memory pool, not two
    // individually claimed copies of the phone's available bytes.
    let ceiling=b.max_bytes.saturating_sub(b.live_bytes);
    r0.maximum_bytes=ceiling;r1.maximum_bytes=ceiling;
    let started=Instant::now();
    let pair=std::thread::scope(|scope|{
        let worker=ScopedRequest(r1);
        let child=match std::thread::Builder::new().name("asterion-independent-adjoint".into()).stack_size(1<<20)
            .spawn_scoped(scope,move||worker.run(op,args,out1)){
            Ok(child)=>child,Err(_)=>return None
        };
        let left=ScopedRequest(r0).run(op,args,out0);
        let right=child.join().unwrap_or_else(|_|(Err("E_INTERNAL: joined numerical worker failed".into()),Timing::default()));
        Some([left,right])
    });
    let Some([(left,t0),(right,t1)])=pair else{
        b.settle_admitted_work(admitted0+admitted1,0)?;b.live_bytes=base;
        r0.maximum_bytes=b.max_bytes.saturating_sub(base);r1.maximum_bytes=r0.maximum_bytes;return Ok(None);
    };
    b.acceleration.overlap.attempts=b.acceleration.overlap.attempts.saturating_add(1);
    b.acceleration.overlap.wall_ns=b.acceleration.overlap.wall_ns.saturating_add(nanos(started));
    let mut failure=None;let mut receipts=Vec::new();
    for(result,r,transfer,reserved)in [(left,&*r0,transfer0,admitted0),(right,&*r1,transfer1,admitted1)]{
        match result{
            Ok(receipt)=>{
                if let Err(e)=settle_driver_receipt(b,r,&receipt,transfer,reserved){failure=Some(e.to_string());}
                receipts.push(receipt);
            }
            Err(error)=>failure=Some(error)
        }
    }
    b.live_bytes=base;
    if let Some(error)=failure{for r in &receipts{b.acceleration.record(op,"backward",r,0,None);}return Err(error.into());}
    let receipts:[Receipt;2]=receipts.try_into().map_err(|_|"E_INVARIANT: paired dispatch receipts")?;
    if receipts.iter().any(|r|r.status==7||r.status==4)||c.load(Ordering::Acquire){
        for r in &receipts{b.acceleration.record(op,"backward",r,0,None);}
        return Err(if receipts.iter().any(|r|r.status==7){"E_THERMAL: native acceleration checkpoint required"}else{"E_CANCELLED: native acceleration result withheld"}.into());
    }
    if receipts.iter().all(|r|r.status==0){
        b.acceleration.overlap.completed_pairs=b.acceleration.overlap.completed_pairs.saturating_add(1);
        if t0.submissions>0&&t1.submissions>0&&t0.submissions==t0.completions&&t1.submissions==t1.completions{
            let overlap=t0.last_completion_ns.min(t1.last_completion_ns).saturating_sub(t0.first_submit_ns.max(t1.first_submit_ns));
            if overlap>0{b.acceleration.overlap.observed_windows=b.acceleration.overlap.observed_windows.saturating_add(1);
                b.acceleration.overlap.window_ns=b.acceleration.overlap.window_ns.saturating_add(overlap);}
        }
    }
    Ok(Some(receipts))
}
fn adjoint_request(op:&str,args:&[&Tensor],out:&Tensor,gradient:&Tensor,attrs:&Value,route:&Route,argument:usize,rule:&Rule,candidate:&mut Tensor,b:&Budget,c:&AtomicBool)->Result<Request>{
    let mut r=request(op,args,candidate,attrs,route,1,argument as u32,rule,b,c)?;
    r.inputs[4]=raw_tensor(gradient)?;r.params[31]=u32::try_from(out.values.len())?;r.destination=candidate.values.as_mut_ptr();
    r.maximum_work=work(op,args,attrs,candidate.values.len(),1,argument)?;
    r.maximum_work=matrix_work_ceiling(&r,b)?;Ok(r)
}
fn verify_adjoint(op:&str,args:&[&Tensor],out:&Tensor,g:&[f64],gradient:&Tensor,attrs:&Value,argument:usize,route:&Route,candidate:&Tensor,receipt:&Receipt,rule:&Rule,reference:&mut Option<Vec<Vec<f64>>>,b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if receipt.status!=0{b.acceleration.observe_cost(op,1,argument,args,route,receipt,false);b.acceleration.record(op,"backward",receipt,0,None);return Ok(false);}
    cancellation(c)?;
    let mut qualification_args=args.to_vec();qualification_args.push(gradient);
    let attributes=json!({"operator":attrs,"adjointInput":argument,"upstreamStorage":"f64-to-f32-nearest-even"});
    if let Some(proof)=b.acceleration.qualified(op,"backward",&attributes,&qualification_args,candidate,receipt,rule,&[(args.len(),g)]){
        b.acceleration.observe_cost(op,1,argument,args,route,receipt,true);b.acceleration.record_qualified(op,"backward",receipt,proof);return Ok(true);
    }
    let started=Instant::now();let mut reference_ns=0;
    if reference.is_none(){
        let mut values=args.iter().map(|t|vec![0.0;t.values.len()]).collect::<Vec<_>>();b.acceleration.oracle=true;
        let result=crate::owned_backward::backward_reference(op,args,out,g,attrs,b,c,|argument,index,value|{values[argument][index]+=value;Ok(())});
        b.acceleration.oracle=false;result?;*reference=Some(values);reference_ns=nanos(started);
    }
    let expected=&reference.as_ref().ok_or("E_INVARIANT: actual adjoint oracle")?[argument];
    b.charge(candidate.values.len()as u64,c)?;let comparison=compare64(&candidate.values,expected,rule);
    observe_probe(op,"backward",&attributes,&qualification_args,candidate,crate::native_acceleration_qualification::Reference::F64(expected),receipt,rule,&[(args.len(),g)],b,c)?;
    b.acceleration.observe_cost(op,1,argument,args,route,receipt,comparison.2);
    b.acceleration.reference_cost(op,1,argument,args,route,reference_ns);
    b.acceleration.record(op,"backward",receipt,reference_ns,Some(comparison));Ok(comparison.2)
}

/// Actual phase-aware device tile, with no qualification shortcut: a
/// partial reduction is not the final owned result and never authorizes
/// a change to the original f64 accumulation order. Caller supplies an
/// independently calculated oracle for these exact immutable tile operands.
pub(crate) fn matrix_tile_proposal(op:&str,args:&[&Tensor],attrs:&Value,argument:Option<usize>,upstream:Option<&[f64]>,expected:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f32>>>{
    if !matches!(op,"linear"|"batch_matmul"){return Err("E_INVARIANT: tiled device matrix operation".into());}
    checked_tile(op,args,attrs,argument,upstream,expected,true,None,None,b,c)
}
/// Host-created window coordinates, never interpreted from a file attribute.
#[derive(Clone,Copy)]
pub(crate) struct BilinearWindow{
    pub original_input:[usize;2],pub original_output:[usize;2],
    pub input_origin:[usize;2],pub output_origin:[usize;2],
}
pub(crate) fn operator_tile_proposal(op:&str,args:&[&Tensor],attrs:&Value,argument:Option<usize>,upstream:Option<&[f64]>,expected:&[f64],window:Option<BilinearWindow>,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f32>>>{
    checked_tile(op,args,attrs,argument,upstream,expected,false,window,None,b,c)
}
/// Host-computed exact global reduction controls. The device executes the
/// final local numerical operation; every value is compared against the
/// original f64 reduction. File attributes never enable these controls.
#[derive(Clone,Copy)]
pub(crate) struct ReductionControls(pub [f64;4]);
/// A split reduction cannot inherit a full-tensor INT8 calibration.
pub(crate) fn split_operator_proposal(op:&str,args:&[&Tensor],attrs:&Value,argument:Option<usize>,upstream:Option<&[f64]>,expected:&[f64],b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f32>>>{
    checked_tile(op,args,attrs,argument,upstream,expected,true,None,None,b,c)
}
pub(crate) fn reduction_tile_proposal(op:&str,args:&[&Tensor],attrs:&Value,argument:Option<usize>,upstream:Option<&[f64]>,expected:&[f64],controls:ReductionControls,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f32>>>{
    if !matches!(op,"rms_norm"|"group_norm"|"softmax"|"attention"){return Err("E_INVARIANT: streamed global reduction tile".into());}
    checked_tile(op,args,attrs,argument,upstream,expected,false,None,Some(controls),b,c)
}
fn checked_tile(op:&str,args:&[&Tensor],attrs:&Value,argument:Option<usize>,upstream:Option<&[f64]>,expected:&[f64],split:bool,window:Option<BilinearWindow>,controls:Option<ReductionControls>,b:&mut Budget,c:&AtomicBool)->Result<Option<Vec<f32>>>{
    if code(op).is_none()||op=="adamw"||window.is_some()&&op!="bilinear"{return Err("E_INVARIANT: actual native operator tile".into());}
    let phase=if argument.is_some(){"backward"}else{"forward"};
    if b.acceleration.private_matrix_trial(){return Ok(None);}
    let Some(rule)=b.acceleration.rules.get(&format!("{op}/{phase}")).cloned()else{return Ok(None);};
    let shape=owned_inference::primitive_shape(op,args,attrs)?;
    let target_shape=if let Some(i)=argument{args.get(i).ok_or("E_INVARIANT: tile adjoint operand")?.shape.clone()}else{shape.clone()};
    let count=extent(&target_shape)?;
    if count!=expected.len()||expected.iter().any(|v|!v.is_finite()){return Err("E_NUMERIC: tile independent reference extent".into());}
    if upstream.is_some_and(|g|g.iter().any(|v|!(*v as f32).is_finite())){if rule.required{return Err("E_NUMERIC: mandatory tile upstream outside device precision".into());}return Ok(None);}
    b.with_live_scope(|b|{
        let grad_count=upstream.map_or(0,|g|g.len());
        b.reserve((count as u64).checked_mul(12).and_then(|n|n.checked_add((grad_count as u64).checked_mul(8)?)).and_then(|n|n.checked_add(4096)).ok_or("E_LIMIT: device tile verification scratch")?)?;
        let gradient=upstream.map(|g|Tensor::new(shape.clone(),g.iter().map(|v|finite_cast(*v)).collect::<Result<Vec<_>>>()?)).transpose()?;
        let stage=u32::from(argument.is_some());let arg=argument.unwrap_or(0);
        let logical=if controls.is_some(){
            let factor=if op=="attention"&&(stage==0||arg==0){args[1].shape[1]as u64}else{1};
            (count as u64).checked_mul(factor).and_then(|n|n.checked_mul(32)).ok_or("E_LIMIT: streamed reduction device work")?
        }else{work(op,args,attrs,count,stage,arg)?};
        let allowed=rule.routes.iter().filter(|r|{
            if window.is_some()||controls.is_some(){return r.backend==1&&r.precision==1;}
            if argument.is_some(){r.backend==1||r.backend==2&&r.precision==2&&arg<2&&matches!(op,"linear"|"batch_matmul")}
            else{!split||r.precision!=3}
        }).cloned().collect::<Vec<_>>();
        let routes=b.acceleration.ranked(op,stage,arg,args,&allowed,logical);
        let provenance=json!({"operator":attrs,"adjointInput":argument,"partition":if split{"ordered-split-matrix-reduction"}else{"bounded-complete-operator-tile"},
            "bilinearWindow":window.map(|w|json!({"originalInput":w.original_input,"originalOutput":w.original_output,"inputOrigin":w.input_origin,"outputOrigin":w.output_origin})),
            "globalReductionControls":controls.map(|v|v.0),"upstreamStorage":"f64-to-f32-nearest-even"});
        for route in routes{
            cancellation(c)?;let mut candidate=Tensor{shape:target_shape.clone(),values:vec![0.0;count]};
            let mut r=request(op,args,&candidate,attrs,&route,stage,u32::try_from(arg)?,&rule,b,c)?;
            if let Some(g)=&gradient{r.inputs[4]=raw_tensor(g)?;r.params[31]=u32::try_from(g.values.len())?;}
            if let Some(window)=window{
                r.params[21]=1;
                for(axis,v)in window.original_input.into_iter().chain(window.original_output).chain(window.input_origin).chain(window.output_origin).enumerate(){
                    r.params[22+axis]=u32::try_from(v)?;
                }
            }
            if let Some(controls)=controls{
                r.params[30]=1;
                let values=controls.0.into_iter().map(finite_cast).collect::<Result<Vec<_>>>();
                match values{Ok(values)=>r.scalars[4..8].copy_from_slice(&values),Err(e)=>{if rule.required{return Err(e);}continue;}}
            }
            r.destination=candidate.values.as_mut_ptr();r.maximum_work=logical;r.maximum_work=matrix_work_ceiling(&r,b)?;
            let receipt=dispatch_accounted(&r,op,args,&mut candidate,b,c)?;
            if receipt.status!=0{b.acceleration.observe_cost(op,stage,arg,args,&route,&receipt,false);b.acceleration.record(op,phase,&receipt,0,None);continue;}
            b.charge(count as u64,c)?;
            let rounded=if stage==0{Some(expected.iter().map(|v|(*v as f32)as f64).collect::<Vec<_>>())}else{None};
            let reference=rounded.as_deref().unwrap_or(expected);
            let comparison=compare64(&candidate.values,reference,&rule);
            b.acceleration.observe_cost(op,stage,arg,args,&route,&receipt,comparison.2);
            b.acceleration.record(op,phase,&receipt,0,Some(comparison));
            let mut qualified_args=args.to_vec();let mut original=Vec::new();
            if let (Some(g),Some(raw))=(&gradient,upstream){qualified_args.push(g);original.push((args.len(),raw));}
            observe_probe(op,phase,&provenance,&qualified_args,&candidate,crate::native_acceleration_qualification::Reference::F64(reference),&receipt,&rule,&original,b,c)?;
            cancellation(c)?;
            if comparison.2{
                if matches!(op,"linear"|"batch_matmul"){
                    if stage==0{b.acceleration.paged_forward_tiles=b.acceleration.paged_forward_tiles.saturating_add(1);}
                    else{b.acceleration.paged_adjoint_tiles=b.acceleration.paged_adjoint_tiles.saturating_add(1);}
                }else{b.acceleration.record_paged(op,if stage==0{"accepted-forward-tile"}else{"accepted-adjoint-tile"});}
                if route.backend==2{b.acceleration.paged_qnn_tiles=b.acceleration.paged_qnn_tiles.saturating_add(1);}
                return Ok(Some(candidate.values));
            }
        }
        if rule.required{return Err("E_NUMERIC: required operator tile did not meet the declared reference fidelity".into());}Ok(None)
    })
}

pub(crate) struct AcceptedAdjoints{
    pub values:Vec<Vec<f64>>,
    pub exact_host_linear_bias:bool,
}
fn allows_exact_host_bias(op:&str,disjoint_bias:bool,required:bool,accepted:&[Option<Route>])->bool{
    op=="linear"&&disjoint_bias&&!required&&accepted.len()==3&&
        accepted[0].is_some()&&accepted[1].is_some()&&accepted[2].is_none()&&
        accepted[..2].iter().flatten().any(|route|route.backend==2)
}
impl State{
    pub(crate) fn record_acquired_qnn_adjoint(&mut self){self.qnn_adjoint_used=true;}
}

/// Native matrix adjoints may be independently dispatched on distinct actual
/// backends. They depend on the same immutable forward tensors and upstream
/// gradient, never on a parameter update or on each other's result. Only the
/// complete numerically accepted adjoint set can reach the graph accumulator.
pub(crate) fn backward(op:&str,args:&[&Tensor],out:&Tensor,g:&[f64],attrs:&Value,disjoint_bias:bool,b:&mut Budget,c:&AtomicBool)->Result<Option<AcceptedAdjoints>>{
    if b.acceleration.oracle{return Ok(None);}let Some(rule)=b.acceleration.rules.get(&format!("{op}/backward")).cloned()else{return Ok(None)};
    if code(op).is_none(){return Ok(None);}let baseline=b.live_bytes;
    if g.iter().any(|v|!(*v as f32).is_finite()){if rule.required{return Err("E_NUMERIC: required device adjoints exceed selected finite precision".into());}return Ok(None);}
    let entries=args.iter().try_fold(0usize,|n,v|n.checked_add(v.values.len()).ok_or("E_LIMIT: adjoint elements"))?;
    let scratch=(entries as u64).checked_mul(20).and_then(|n|n.checked_add((g.len()as u64).checked_mul(4)?)).ok_or("E_LIMIT: independent adjoint buffers")?;
    if !rule.required&&scratch>b.max_bytes.saturating_sub(baseline){return Ok(None)}
    let result=(||{
        b.reserve(scratch)?;
        let gradient=Tensor::new(out.shape.clone(),g.iter().map(|v|finite_cast(*v)).collect::<Result<Vec<_>>>()?)?;
        let works=args.iter().enumerate().map(|(i,t)|work(op,args,attrs,t.values.len(),1,i)).collect::<Result<Vec<_>>>()?;
        let routes=args.iter().enumerate().map(|(i,_)|{
            let allowed=rule.routes.iter().filter(|r|r.backend==1||r.backend==2&&r.precision==2&&i<2&&
                (op=="linear"&&matches!(args.len(),2|3)||op=="batch_matmul"&&args.len()==2||
                    op=="mul"&&args.len()==2&&args[0].shape==args[1].shape&&args[0].shape==out.shape)).cloned().collect::<Vec<_>>();
            b.acceleration.ranked(op,1,i,args,&allowed,works[i])
        }).collect::<Vec<_>>();
        let mut candidates=args.iter().map(|t|Tensor{shape:t.shape.clone(),values:vec![0.0;t.values.len()]}).collect::<Vec<_>>();
        let mut reference=None;let mut accepted=vec![None::<Route>;args.len()];
        let mut attempted=vec![Vec::<(u32,u32)>::new();args.len()];
        if let Some([a,z])=b.acceleration.pair(op,args,&routes,&works){
            let (left,right)=candidates.split_at_mut(1);
            let mut r0=adjoint_request(op,args,out,&gradient,attrs,&a,0,&rule,&mut left[0],b,c)?;
            let mut r1=adjoint_request(op,args,out,&gradient,attrs,&z,1,&rule,&mut right[0],b,c)?;
            if let Some(receipts)=paired_dispatch(&mut r0,&mut r1,op,args,&mut left[0],&mut right[0],b,c)?{
                for(i,(route,receipt))in [a,z].into_iter().zip(receipts).enumerate(){
                    attempted[i].push((route.backend,route.precision));
                    if verify_adjoint(op,args,out,g,&gradient,attrs,i,&route,&candidates[i],&receipt,&rule,&mut reference,b,c)?{accepted[i]=Some(route);}
                }
            }
        }
        for i in 0..args.len(){
            if accepted[i].is_some(){continue;}
            for route in &routes[i]{
                if attempted[i].contains(&(route.backend,route.precision)){continue;}
                let r=adjoint_request(op,args,out,&gradient,attrs,route,i,&rule,&mut candidates[i],b,c)?;
                let receipt=dispatch_accounted(&r,op,args,&mut candidates[i],b,c)?;
                if verify_adjoint(op,args,out,g,&gradient,attrs,i,route,&candidates[i],&receipt,&rule,&mut reference,b,c)?{accepted[i]=Some(route.clone());break;}
            }
        }
        cancellation(c)?;
        if accepted.iter().all(Option::is_some){
            if accepted.iter().flatten().any(|r|r.backend==2){b.acceleration.qnn_adjoint_used=true;if op=="mul"{b.acceleration.qnn_product_adjoint_used=true;}
                if matches!(op,"silu"|"sigmoid"|"tanh"){b.acceleration.qnn_nonlinear_adjoint_used=true;}}
            return Ok(Some(AcceptedAdjoints{values:candidates.into_iter().map(|t|t.values.into_iter().map(f64::from).collect()).collect(),
                exact_host_linear_bias:false}));
        }
        // QNN's existing FP16 dX/dW capability deliberately does not own
        // the affine bias reduction. If both matrix adjoints independently
        // passed, preserve those results for a disjoint bias without
        // fabricating successful bias dispatch or weakening a required rule.
        if allows_exact_host_bias(op,disjoint_bias,rule.required,&accepted){
            return Ok(Some(AcceptedAdjoints{values:candidates.into_iter().take(2)
                .map(|t|t.values.into_iter().map(f64::from).collect()).collect(),exact_host_linear_bias:true}));
        }
        if rule.required{return Err("E_NUMERIC: actual accelerated adjoints failed their declared reference fidelity".into());}
        // Fall back to the original direct reference accumulator, including
        // repeated input edges in their original summation order.
        Ok(None)
    })();b.live_bytes=baseline;result
}

/// The same exact positive-zero proof applies independently to every
/// coordinate, not just fully zero pages. No epsilon gradient threshold or
/// moment reset is involved: signed zero, any residual momentum or nonzero
/// gradient still takes the original complete optimizer arithmetic.
pub(crate) fn exact_zero_controls(coefficients:[f64;9])->bool{
    let [rate,decay,beta1,beta2,epsilon,_,scale,c1,c2]=coefficients;
    coefficients.iter().all(|v|v.is_finite())&&rate>0.0&&decay>=0.0&&rate*decay<1.0&&
        (0.0..1.0).contains(&beta1)&&(0.0..1.0).contains(&beta2)&&epsilon>0.0&&scale>0.0&&c1>0.0&&c2>0.0
}
pub(crate) fn exact_zero_update(weight:f32,first:f64,second:f64,gradient:f64,decay_multiplier:f64)->Option<f32>{
    if weight.is_finite()&&first.to_bits()==0&&second.to_bits()==0&&gradient.to_bits()==0{
        Some((weight as f64*decay_multiplier-0.0)as f32)
    }else{None}
}
fn redundant_optimizer_proposal(ordinary_v5:bool,required:bool,observing:bool)->bool{
    ordinary_v5&&!required&&!observing
}
/// Proposes an AdamW step on Vulkan, then compares parameters and both moments
/// against independently computed f64 updates. Persist exact native moments and
/// exactly rounded f32 master weights regardless of the FP32 proposal.
pub(crate) fn adamw(values:&mut [f32],first:&mut[f64],second:&mut[f64],gradient:&[f64],coefficients:[f64;9],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let Some(rule)=b.acceleration.rules.get("adamw/update").cloned()else{return Ok(false)};
    let n=values.len();if n==0||first.len()!=n||second.len()!=n||gradient.len()!=n{return Err("E_MODEL: actual optimizer slot extent".into());}
    if redundant_optimizer_proposal(b.acceleration.consume_complete_paged_adjoint,rule.required,b.acceleration.qualifications.observing()){
        cancellation(c)?;
        b.acceleration.avoided_optimizer_proposals=b.acceleration.avoided_optimizer_proposals.saturating_add(1);
        b.acceleration.avoided_optimizer_elements=b.acceleration.avoided_optimizer_elements.saturating_add(n as u64);
        return Ok(false);
    }
    if first.iter().chain(second.iter()).chain(gradient).chain(&coefficients).any(|v|!(*v as f32).is_finite()){
        if rule.required{return Err("E_NUMERIC: required device optimizer state exceeds selected finite precision".into());}return Ok(false);
    }
    let baseline=b.live_bytes;
    if !rule.required&&(n as u64).checked_mul(64).is_none_or(|bytes|bytes>b.max_bytes.saturating_sub(baseline)){return Ok(false)}
    let result=(||{
        b.reserve((n as u64).checked_mul(64).ok_or("E_LIMIT: fused independent optimizer comparison buffers")?)?;
        let input=Tensor::new(vec![n],values.to_vec())?;let grad=Tensor::new(vec![n],gradient.iter().map(|x|finite_cast(*x)).collect::<Result<Vec<_>>>()?)?;
        let m=Tensor::new(vec![n],first.iter().map(|x|finite_cast(*x)).collect::<Result<Vec<_>>>()?)?;
        let v=Tensor::new(vec![n],second.iter().map(|x|finite_cast(*x)).collect::<Result<Vec<_>>>()?)?;
        let controls=Tensor::new(vec![9],coefficients.iter().map(|x|finite_cast(*x)).collect::<Result<Vec<_>>>()?)?;
        let args=[&input,&grad,&m,&v];let qualified_args=[&input,&grad,&m,&v,&controls];
        let count=n.checked_mul(3).ok_or("E_LIMIT: fused optimizer extent")?;
        let [rate,decay,beta1,beta2,epsilon,_unused,scale,c1,c2]=coefficients;
        let attrs=json!({"optimizerSlots":["parameter","first","second"],"layout":"three-contiguous-planes","sourceStorage":["f32","f64-to-f32-nearest-even","f64-to-f32-nearest-even","f64-to-f32-nearest-even","f64-controls-to-f32-nearest-even"]});
        for route in &rule.routes{
            if route.backend!=1{continue;}
            let mut target=Tensor{shape:vec![3,n],values:vec![0.0;count]};
            let mut r=request("adamw",&args,&target,&json!({}),route,2,3,&rule,b,c)?;
            r.params[19]=u32::try_from(n)?;
            for(i,x)in coefficients.iter().enumerate(){r.scalars[i]=finite_cast(*x)?;}
            r.destination=target.values.as_mut_ptr();r.maximum_work=(n as u64).checked_mul(32).ok_or("E_LIMIT: fused optimizer kernel work")?;
            let receipt=dispatch_accounted(&r,"adamw",&args,&mut target,b,c)?;
            if receipt.status!=0{b.acceleration.record("adamw","update",&receipt,0,None);continue;}
            // Independently compute the exact mathematical update. Even a
            // signed qualification for FP32 cannot replace f64 master slots.
            let started=Instant::now();let mut exact=vec![0.0f64;count];
            for i in 0..n{if i%1024==0{b.charge(((n-i).min(1024)as u64)*32,c)?;}let g=gradient[i]*scale;
                let f=beta1*first[i]+(1.0-beta1)*g;let s=beta2*second[i]+(1.0-beta2)*g*g;
                exact[i]=((values[i]as f64*(1.0-rate*decay)-rate*(f/c1)/(libm::sqrt(s/c2)+epsilon))as f32)as f64;
                exact[n+i]=f;exact[2*n+i]=s;
            }
            if exact.iter().any(|v|!v.is_finite())||exact[2*n..].iter().any(|v|*v<0.0){return Err("E_NUMERIC: exact optimizer state".into());}
            let oracle_ns=nanos(started);b.charge(count as u64,c)?;
            let comparison=compare64(&target.values,&exact,&rule);
            observe_probe("adamw","update",&attrs,&qualified_args,&target,crate::native_acceleration_qualification::Reference::F64(&exact),&receipt,&rule,&[(1,gradient),(2,first),(3,second),(4,&coefficients)],b,c)?;
            b.acceleration.record("adamw","update",&receipt,oracle_ns,Some(comparison));cancellation(c)?;
            if comparison.2{
                for i in 0..n{
                    let expected=exact[i]as f32;
                    values[i]=if target.values[i].to_bits()==expected.to_bits(){target.values[i]}else{expected};
                    first[i]=exact[n+i];second[i]=exact[2*n+i];
                }
                return Ok(true);
            }
        }
        if rule.required{return Err("E_NUMERIC: Vulkan parameter update failed independent fidelity".into());}Ok(false)
    })();b.live_bytes=baseline;result
}

/// Bounded cooperative CPU slices. A large reduction cannot hold cancellation
/// until its last output; partial numerical results stay private to dispatch.
struct CpuControl<'a>{request:&'a Request,started:Instant,completed:u64,last_probe:u64,next_thermal_ns:u64,peak_thermal:Option<u32>}
impl<'a> CpuControl<'a>{
    fn new(request:&'a Request,thermal:u32)->Self{Self{request,started:Instant::now(),completed:0,last_probe:0,next_thermal_ns:0,peak_thermal:if thermal<=6{Some(thermal)}else{None}}}
    fn check(&mut self,work:u64,force:bool)->std::result::Result<(),u32>{
        self.completed=self.completed.checked_add(work).ok_or(3u32)?;if self.completed>self.request.maximum_work{return Err(3);}
        if !force&&self.completed-self.last_probe<1024{return Ok(());}self.last_probe=self.completed;
        if self.request.cancelled.is_some_and(|check|check(self.request.cancellation)!=0){return Err(4);}
        let elapsed=nanos(self.started);if elapsed>=self.request.timeout_ns{return Err(3);}
        if elapsed>=self.next_thermal_ns{
            #[cfg(target_os="android")]{let observed=unsafe{asterion_accel_thermal_status_v1()};if observed<=6{self.peak_thermal=Some(self.peak_thermal.map(|prior|prior.max(observed)).unwrap_or(observed));}}
            self.next_thermal_ns=elapsed.saturating_add(2_000_000);
        }
        if self.peak_thermal.is_some_and(|status|status>=4){return Err(7);}Ok(())
    }
}
#[cfg(target_arch="aarch64")]
fn neon(op:&str,args:&[&Tensor],output:&mut[f32],control:&mut CpuControl<'_>)->std::result::Result<bool,u32>{
    use std::arch::aarch64::*;
    if args.is_empty(){return Ok(false);}control.check(0,true)?;
    if op=="linear"&&args.len()>=2{
        let x=args[0];let w=args[1];let outputs=w.shape[0];let width=w.shape[1];
        unsafe{for row in 0..x.values.len()/width{for column in 0..outputs{
            let mut accumulator=vdupq_n_f64(0.0);let mut k=0;
            while k+2<=width{let a=vcvt_f64_f32(vld1_f32(x.values.as_ptr().add(row*width+k)));let z=vcvt_f64_f32(vld1_f32(w.values.as_ptr().add(column*width+k)));
                accumulator=vaddq_f64(accumulator,vmulq_f64(a,z));k+=2;control.check(4,false)?;}
            let mut lanes=[0.0f64;2];vst1q_f64(lanes.as_mut_ptr(),accumulator);let mut sum=lanes[0]+lanes[1]+args.get(2).map(|v|v.values[column]as f64).unwrap_or(0.0);
            while k<width{sum+=x.values[row*width+k]as f64*w.values[column*width+k]as f64;k+=1;control.check(2,false)?;}output[row*outputs+column]=sum as f32;control.check(2,false)?;
        }}}control.check(0,true)?;return Ok(true);
    }
    if op=="batch_matmul"&&args.len()==2{
        let x=args[0];let z=args[1];let(batch,rows,width,columns)=(x.shape[0],x.shape[1],x.shape[2],z.shape[2]);
        unsafe{for batch in 0..batch{for row in 0..rows{let mut column=0;
            while column+2<=columns{let mut sum=vdupq_n_f64(0.0);for k in 0..width{let a=vdupq_n_f64(x.values[(batch*rows+row)*width+k]as f64);
                let q=vcvt_f64_f32(vld1_f32(z.values.as_ptr().add((batch*width+k)*columns+column)));sum=vaddq_f64(sum,vmulq_f64(a,q));control.check(4,false)?;}
                vst1_f32(output.as_mut_ptr().add((batch*rows+row)*columns+column),vcvt_f32_f64(sum));column+=2;}
            if column<columns{let mut sum=0.0;for k in 0..width{sum+=x.values[(batch*rows+row)*width+k]as f64*z.values[(batch*width+k)*columns+column]as f64;control.check(2,false)?;}output[(batch*rows+row)*columns+column]=sum as f32;}
        }}}control.check(0,true)?;return Ok(true);
    }
    // These lanes perform the same elementary operations as the reference;
    // nonlinear and reordered reductions remain independently compared routes.
    if !matches!(op,"add"|"sub"|"mul"|"div"|"relu")||args[0].values.len()!=output.len()||args.get(1).is_some_and(|x|x.shape!=args[0].shape){return Ok(false);}
    if op!="relu"&&args.len()!=2{return Ok(false);}
    unsafe{let a=args[0].values.as_ptr();let z=output.as_mut_ptr();let mut i=0;
        while i+4<=output.len(){let x=vld1q_f32(a.add(i));let y=if args.len()>1{vld1q_f32(args[1].values.as_ptr().add(i))}else{vdupq_n_f32(0.0)};
            let v=match op{"add"=>vaddq_f32(x,y),"sub"=>vsubq_f32(x,y),"mul"=>vmulq_f32(x,y),"div"=>vdivq_f32(x,y),_=>vmaxq_f32(x,y)};vst1q_f32(z.add(i),v);i+=4;control.check(4,false)?;}
        for j in i..output.len(){let x=args[0].values[j];let y=args.get(1).map(|t|t.values[j]).unwrap_or(0.0);output[j]=match op{"add"=>x+y,"sub"=>x-y,"mul"=>x*y,"div"=>x/y,_=>x.max(0.0)};control.check(1,false)?;}}
    control.check(0,true)?;Ok(true)
}
#[cfg(not(target_arch="aarch64"))]
fn neon(_op:&str,_args:&[&Tensor],_output:&mut[f32],_control:&mut CpuControl<'_>)->std::result::Result<bool,u32>{Ok(false)}

/// Host-only Android thermal signal. Critical pressure requests an existing
/// authenticated checkpoint; this does not change model fidelity or parameters.
pub fn set_thermal_status(status:u32)->Result<()>{if status>6{return Err("E_TYPE: actual Android thermal status".into());}
    #[cfg(target_os="android")]unsafe{asterion_accel_thermal_v1(status);}Ok(())}
pub fn trim(){#[cfg(target_os="android")]unsafe{asterion_accel_trim_v1();}}
/// The trusted host supplies bounded disposable cache bytes. Cache identity is
/// checked again by the actual vendor/device driver; no semantic state lives here.
pub fn import_cache(backend_name:&str,bytes:&[u8])->Result<()>{let id=match backend_name{"vulkan"=>1,"qnn-htp"=>2,_=>return Err("E_TYPE: acceleration cache backend".into())};
    #[cfg(target_os="android")]{crate::host::ensure_acceleration_process_admission()?;let status=unsafe{asterion_accel_cache_write_v1(id,bytes.as_ptr()as*const c_void,bytes.len()as u64)};if status!=0{return Err(format!("E_CACHE: accelerator cache admission {status}").into());}}
    #[cfg(not(target_os="android"))]{let _=(id,bytes);return Err("E_UNAVAILABLE: Android accelerator cache".into());}#[allow(unreachable_code)]Ok(())}
pub fn export_cache(backend_name:&str,maximum:u64)->Result<Vec<u8>>{let id=match backend_name{"vulkan"=>1,"qnn-htp"=>2,_=>return Err("E_TYPE: acceleration cache backend".into())};
    #[cfg(target_os="android")]{crate::host::ensure_acceleration_process_admission()?;let mut length=0;let status=unsafe{asterion_accel_cache_read_v1(id,std::ptr::null_mut(),0,&mut length)};if status!=0{return Err("E_UNAVAILABLE: actual compiled accelerator cache".into());}if length>maximum{return Err("E_RESOURCE_EXHAUSTED: accelerator cache byte grant".into());}
        let mut bytes=vec![0u8;usize::try_from(length)?];let status=unsafe{asterion_accel_cache_read_v1(id,bytes.as_mut_ptr()as*mut c_void,length,&mut length)};if status!=0{return Err("E_CACHE: compiled accelerator cache snapshot".into());}bytes.truncate(usize::try_from(length)?);return Ok(bytes);}
    #[cfg(not(target_os="android"))]{let _=(id,maximum);Err("E_UNAVAILABLE: Android accelerator cache".into())}}

/// Android supplies its actual app-private native library directory, never a
/// path read from an untrusted Asterion file or from a remote endpoint.
pub fn configure_android_library_directory(path:&str)->Result<()> {
    if !path.starts_with('/')||path.contains(';')||path.contains('\n')||path.contains('\0'){return Err("E_PERMISSION: exact app native library directory required".into());}
    #[cfg(target_os="android")]{let value=std::ffi::CString::new(path)?;if unsafe{asterion_accel_library_path_v1(value.as_ptr())}!=0{return Err("E_UNAVAILABLE: native HTP library directory".into());}}
    Ok(())
}

/// A separately governed native host runner assembles measured observations.
/// The returned object is not a qualification until its independent authority
/// signs `body` for the exact `signingPurpose` with a currently trusted key.
pub fn assemble_qualification_candidate(plan:&Value,observations:&[Value],trust:&crate::neutral::identity::TrustedKeys,now:u64)->Result<Value>{
    crate::native_acceleration_qualification::assemble(plan,observations,trust,now)
}
pub fn held_out_input_digest(tensors:&[&Tensor],original_f64:&[(usize,&[f64])])->Result<String>{crate::native_acceleration_qualification::probe_digest(tensors,original_f64)}

#[cfg(all(target_os="android",feature="phone-qualification-fixtures"))]
#[path="native_acceleration_phone_fixtures.rs"]
mod phone_fixtures;
#[cfg(all(target_os="android",feature="phone-qualification-fixtures"))]
pub(crate) use phone_fixtures::run as run_phone_fixtures;

#[cfg(test)]
mod source_authored_tests {
    use super::*;
    fn rule()->Rule{Rule{routes:vec![],absolute:0.0,relative:0.0,required:false,timeout_ns:1,qualified:false,boundaries:json!([])}}
    #[test]
    fn exact_boundary_survives_permissive_element_tolerance(){
        let mut policy=rule();policy.absolute=1.0;policy.relative=1.0;
        policy.boundaries=json!([{"tensor":"output","threshold":0.0,"referenceMargin":0.01}]);
        assert!(!compare(&[0.001],&[-0.001],&policy).2);
        assert!(!compare(&[0.002],&[0.001],&policy).2);
        assert!(compare(&[0.2],&[0.1],&policy).2);
        assert!(compare(&[0.0],&[0.0],&policy).2);
    }
    #[test]
    fn ordinary_route_selection_eliminates_measured_duplicate_work_but_keeps_required_and_legacy(){
        let tensor=Tensor::new(vec![1,2],vec![1.0,2.0]).unwrap();let args=[&tensor];
        let qnn=Route{backend:2,precision:2,quantization:Value::Null};
        let gpu=Route{backend:1,precision:1,quantization:Value::Null};
        let mut policy=rule();policy.routes=vec![qnn.clone(),gpu.clone()];policy.qualified=true;
        let mut state=State{ordinary_training:true,consume_complete_paged_adjoint:true,..State::default()};
        state.rules.insert("relu/forward".into(),policy.clone());
        state.costs.insert(CostKey::new("relu",0,0,&args,&qnn),Cost{accepted:2,failed:0,mean_ns:10,reference_ns:100});
        state.costs.insert(CostKey::new("relu",0,0,&args,&gpu),Cost{accepted:2,failed:0,mean_ns:150,reference_ns:100});
        assert!(state.ranked("relu",0,0,&args,&policy.routes,100).is_empty());
        assert_eq!(state.avoided_unqualified_routes,1);assert_eq!(state.avoided_slower_routes,1);
        assert!(state.skip_discarded_paged_route("relu","forward"));
        state.rules.get_mut("relu/forward").unwrap().required=true;
        assert_eq!(state.ranked("relu",0,0,&args,&policy.routes,100).len(),2);
        assert!(!state.skip_discarded_paged_route("relu","forward"));
        state.rules.get_mut("relu/forward").unwrap().required=false;state.consume_complete_paged_adjoint=false;
        assert_eq!(state.ranked("relu",0,0,&args,&policy.routes,100).len(),1);
        assert!(!state.skip_discarded_paged_route("relu","forward"));
    }
    #[test]
    fn ordinary_wave_candidates_do_not_repeat_measured_unqualified_device_and_cpu_oracles(){
        let tensor=Tensor::new(vec![1,2],vec![1.0,2.0]).unwrap();let operands=[&tensor];
        let qnn=Route{backend:2,precision:2,quantization:Value::Null};
        let gpu=Route{backend:1,precision:1,quantization:Value::Null};
        let mut policy=rule();policy.routes=vec![qnn.clone(),gpu.clone()];policy.qualified=true;
        let mut state=State{ordinary_training:true,consume_complete_paged_adjoint:true,..State::default()};
        state.rules.insert("relu/forward".into(),policy.clone());
        state.costs.insert(CostKey::new("relu",0,0,&operands,&qnn),Cost{accepted:2,failed:0,mean_ns:10,reference_ns:100});
        let remaining=state.wave_candidates("relu",0,0,&operands,policy.routes.clone());
        assert_eq!(remaining.len(),1);assert_eq!(remaining[0].backend,1);assert_eq!(state.avoided_unqualified_routes,1);
        state.rules.get_mut("relu/forward").unwrap().required=true;
        assert_eq!(state.wave_candidates("relu",0,0,&operands,policy.routes.clone()).len(),2);
        state.rules.get_mut("relu/forward").unwrap().required=false;
        state.consume_complete_paged_adjoint=false;
        assert_eq!(state.wave_candidates("relu",0,0,&operands,policy.routes).len(),2);
    }
    #[test]
    fn strict_adjoint_comparison_does_not_hide_f64_rounding(){
        assert!(!compare64(&[1.0f32/3.0],&[1.0f64/3.0],&rule()).2);
    }
    #[test]
    fn qnn_is_not_admitted_as_an_optimizer(){
        let policy=json!({"schema":"asterion.acceleration-policy/1","operations":{"adamw":{"update":{
            "routes":[{"backend":"qnn-htp","precision":"float16"}],"absoluteTolerance":0.01,"relativeTolerance":0.01,
            "verification":"all-output-elements","required":true,"maximumDispatchNanoseconds":1_000_000}}}});
        assert!(State::default().configure(&json!({"accelerationPolicy":policy})).is_err());
    }
    #[test]
    fn hybrid_bias_never_substitutes_for_a_rejected_matrix_or_required_route(){
        let qnn=Route{backend:2,precision:2,quantization:Value::Null};
        let vk=Route{backend:1,precision:1,quantization:Value::Null};
        let admitted=[Some(qnn.clone()),Some(vk.clone()),None];
        assert!(allows_exact_host_bias("linear",true,false,&admitted));
        assert!(!allows_exact_host_bias("linear",true,true,&admitted));
        assert!(!allows_exact_host_bias("linear",false,false,&admitted));
        assert!(!allows_exact_host_bias("linear",true,false,&[Some(qnn),None,None]));
        assert!(!allows_exact_host_bias("linear",true,false,&[Some(vk.clone()),Some(vk),None]));
    }

    #[test]
    fn ordinary_v4_extends_actual_native_routes_without_reinterpreting_retained_modes(){
        let one=training_policy(&json!(TRAINING_MODE_V1)).unwrap();
        let two=training_policy(&json!(TRAINING_MODE_V2)).unwrap();
        let three=training_policy(&json!(TRAINING_MODE_V3)).unwrap();
        let four=training_policy(&json!(TRAINING_MODE_V4)).unwrap();
        let five=training_policy(&json!(TRAINING_MODE_V5)).unwrap();let six=training_policy(&json!(TRAINING_MODE)).unwrap();assert_eq!(four,five);assert_eq!(five,six);
        let mut state=State::default();state.configure(&json!({"policy":{"trainingAcceleration":TRAINING_MODE_V4,"acceleration":four}})).unwrap();
        assert!(state.exact_view_observation());assert!(!state.consume_complete_paged_adjoint());
        state.configure(&json!({"policy":{"trainingAcceleration":TRAINING_MODE_V5,"acceleration":five}})).unwrap();
        assert!(!state.complete_paged_forward());assert!(state.consume_complete_paged_adjoint());
        state.configure(&json!({"policy":{"trainingAcceleration":TRAINING_MODE,"acceleration":six}})).unwrap();assert!(state.complete_paged_forward());
        assert!(state.exact_view_observation());assert!(state.consume_complete_paged_adjoint());
        assert!(one["operations"].get("mul").is_none());
        assert!(two["operations"].get("mul").is_none());
        assert_eq!(two["operations"]["linear"],three["operations"]["linear"]);
        assert_eq!(two["operations"]["adamw"],three["operations"]["adamw"]);
        assert_eq!(three["operations"]["silu"]["forward"]["routes"][0]["backend"],"qnn-htp");
        assert_eq!(three["operations"]["mul"]["backward"]["routes"][0]["backend"],"qnn-htp");
        assert_eq!(three["operations"]["silu"]["backward"]["routes"][0]["backend"],"vulkan");
        for op in ["silu","sigmoid","tanh"]{
            assert_eq!(four["operations"][op]["backward"]["routes"][0]["backend"],"qnn-htp");
            assert_eq!(four["operations"][op]["forward"],three["operations"][op]["forward"]);
        }
        assert_eq!(four["operations"]["linear"],three["operations"]["linear"]);
        assert_eq!(four["operations"]["adamw"],three["operations"]["adamw"]);
    }
    #[test]
    fn qnn_backward_policy_is_limited_to_explicit_fp16_owned_adjoints(){
        for(op,precision,allowed)in [("linear","float16",true),("batch_matmul","float16",true),("mul","float16",true),("mul","int8",false),("linear","int8",false),("relu","float16",false),("silu","float16",true),("sigmoid","float16",true),("tanh","float16",true),("silu","int8",false)]{
            let rule=json!({"routes":[{"backend":"qnn-htp","precision":precision}],"absoluteTolerance":0.001,"relativeTolerance":0.001,"verification":"all-output-elements","required":true,"maximumDispatchNanoseconds":1_000_000});
            let mut ops=serde_json::Map::new();ops.insert(op.to_owned(),json!({"backward":rule}));
            let p=json!({"schema":"asterion.acceleration-policy/1","operations":ops});
            assert_eq!(State::default().configure(&json!({"accelerationPolicy":p})).is_ok(),allowed);
        }
    }
    #[test]
    fn cancelled_driver_receipt_records_only_submitted_arithmetic_and_transferred_bytes(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let x=Tensor::new(vec![2],vec![1.0,2.0]).unwrap();
        let route=Route{backend:1,precision:1,quantization:Value::Null};
        let mut r=request("relu",&[&x],&x,&json!({}),&route,0,0,&rule(),&b,&cancel).unwrap();
        r.maximum_work=100;
        let transfer=transfer_ceiling(&r).unwrap();
        assert_eq!(transfer,(2+5+2)*4+576);
        let admitted=r.maximum_work+transfer;
        b.charge(admitted+1,&cancel).unwrap();b.reserve(128).unwrap();
        cancel.store(true,Ordering::Release);
        let receipt=Receipt{backend:1,status:4,submitted_work:17,transfer_bytes:12,allocated_bytes:512,..Receipt::default()};
        settle_driver_receipt(&mut b,&r,&receipt,transfer,admitted).unwrap();
        assert_eq!(b.work,1+17+12);assert_eq!(b.live_bytes,128);assert_eq!(b.peak_bytes,640);
        assert!(b.charge(1,&cancel).is_err());
    }
    #[test]
    fn contradictory_driver_receipt_does_not_refund_its_reservation(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let x=Tensor::new(vec![1],vec![1.0]).unwrap();
        let route=Route{backend:1,precision:1,quantization:Value::Null};
        let mut r=request("relu",&[&x],&x,&json!({}),&route,0,0,&rule(),&b,&cancel).unwrap();r.maximum_work=80;
        let transfer=transfer_ceiling(&r).unwrap();let admitted=r.maximum_work+transfer;
        b.charge(admitted,&cancel).unwrap();
        let receipt=Receipt{backend:1,submitted_work:81,transfer_bytes:12,..Receipt::default()};
        assert!(settle_driver_receipt(&mut b,&r,&receipt,transfer,admitted).is_err());
        assert_eq!(b.work,admitted);
        assert!(b.charge(b.max_work,&cancel).is_err());
        assert_eq!(b.work,admitted,"rejected future work was never admitted");
    }
    #[test]
    fn driver_status_and_scoped_peak_are_checked_before_accounting_or_promotion(){
        let unset=Receipt{backend:1,..Receipt::default()};
        assert!(validate_dispatch_status(6,&unset).is_err()); // timed ABI rejected before writing
        let admitted_cancel=Receipt{backend:1,status:4,..Receipt::default()};
        validate_dispatch_status(4,&admitted_cancel).unwrap();
        assert!(validate_dispatch_status(0,&admitted_cancel).is_err());
        assert!(validate_dispatch_status(-1,&admitted_cancel).is_err());

        let cancel=AtomicBool::new(false);let mut b=Budget::new(1<<20,100_000);
        let x=Tensor::new(vec![2],vec![1.0,2.0]).unwrap();
        let route=Route{backend:1,precision:1,quantization:Value::Null};
        let mut r=request("relu",&[&x],&x,&json!({}),&route,0,0,&rule(),&b,&cancel).unwrap();
        r.maximum_work=100;r.maximum_bytes=64;
        let transfer=transfer_ceiling(&r).unwrap();let admitted=r.maximum_work+transfer;
        b.charge(admitted+1,&cancel).unwrap();b.reserve(128).unwrap();
        let receipt=Receipt{backend:1,submitted_work:20,transfer_bytes:12,allocated_bytes:65,..Receipt::default()};
        assert!(settle_driver_receipt(&mut b,&r,&receipt,transfer,admitted).is_err());
        assert_eq!(b.work,admitted+1);assert_eq!(b.live_bytes,128);assert_eq!(b.peak_bytes,128);
    }
    #[test]
    fn no_reference_receipt_can_be_confused_with_a_device_dispatch(){
        let mut state=State::default();state.record_reference("linear","forward",3,8);let receipt=state.receipt();
        assert_eq!(receipt["paths"][0]["path"],"linear/forward/cpu-reference/float32/0");
        assert_eq!(receipt["paths"][0]["qualifiedCallsWithoutRepeatedOracle"],0);
    }
    #[test]
    fn cpu_reductions_observe_cancellation_between_bounded_private_slices(){
        let cancelled=AtomicBool::new(false);let tensor=Tensor::new(vec![1],vec![1.0]).unwrap();let b=Budget::new(1<<20,100_000);
        let mut policy=rule();policy.timeout_ns=u64::MAX;let route=Route{backend:3,precision:1,quantization:Value::Null};
        let mut r=request("relu",&[&tensor],&tensor,&json!({}),&route,0,0,&policy,&b,&cancelled).unwrap();r.maximum_work=4096;
        let mut control=CpuControl::new(&r,u32::MAX);control.check(0,true).unwrap();cancelled.store(true,Ordering::Relaxed);
        assert_eq!(control.check(1024,false),Err(4));assert_eq!(control.completed,1024);
    }
    #[test]
    fn cpu_dispatch_refuses_critical_heat_and_expired_dispatch_before_any_arithmetic(){
        let cancelled=AtomicBool::new(false);let tensor=Tensor::new(vec![1],vec![1.0]).unwrap();let b=Budget::new(1<<20,100_000);
        let mut policy=rule();policy.timeout_ns=u64::MAX;let route=Route{backend:3,precision:1,quantization:Value::Null};
        let mut r=request("relu",&[&tensor],&tensor,&json!({}),&route,0,0,&policy,&b,&cancelled).unwrap();r.maximum_work=32;
        let mut thermal=CpuControl::new(&r,4);assert_eq!(thermal.check(0,true),Err(7));assert_eq!(thermal.completed,0);
        r.timeout_ns=0;let mut expired=CpuControl::new(&r,u32::MAX);assert_eq!(expired.check(0,true),Err(3));assert_eq!(expired.completed,0);
    }
    #[cfg(not(target_arch="aarch64"))]
    #[test]
    fn unavailable_neon_does_not_claim_submitted_numerical_work(){
        let cancelled=AtomicBool::new(false);let tensor=Tensor::new(vec![1],vec![1.0]).unwrap();let mut output=tensor.clone();let b=Budget::new(1<<20,100_000);
        let route=Route{backend:3,precision:1,quantization:Value::Null};let mut r=request("relu",&[&tensor],&output,&json!({}),&route,0,0,&rule(),&b,&cancelled).unwrap();r.maximum_work=32;
        let receipt=dispatch(&r,"relu",&[&tensor],&mut output).unwrap();assert_eq!(receipt.status,2);assert_eq!(receipt.submitted_work,0);
    }
    #[cfg(target_os="android")]
    #[test]
    fn actual_vulkan_forward_and_adjoint_use_the_requested_device(){
        let mut b=Budget::new(64<<20,100_000_000);let cancelled=AtomicBool::new(false);
        let setting=json!({"routes":[{"backend":"vulkan","precision":"float32"}],"absoluteTolerance":1e-6,"relativeTolerance":1e-6,
            "verification":"all-output-elements","required":true,"maximumDispatchNanoseconds":2_000_000_000u64});
        b.acceleration.configure(&json!({"accelerationPolicy":{"schema":"asterion.acceleration-policy/1","operations":{"linear":{"forward":setting,"backward":setting}}}})).unwrap();
        let x=Tensor::new(vec![2,2],vec![1.0,2.0,3.0,4.0]).unwrap();let w=Tensor::new(vec![2,2],vec![0.25,0.5,-0.5,0.25]).unwrap();
        let actual=owned_inference::primitive("linear",&[&x,&w],&json!({}),&mut b,&cancelled).unwrap();assert_eq!(actual.values,vec![1.25,0.0,2.75,-0.5]);
        let mut gradients=[vec![0.0;4],vec![0.0;4]];crate::owned_backward::backward("linear",&[&x,&w],&actual,&[1.0;4],&json!({}),&mut b,&cancelled,|argument,index,value|{gradients[argument][index]+=value;Ok(())}).unwrap();
        assert_eq!(gradients[0],vec![-0.25,0.75,-0.25,0.75]);assert_eq!(gradients[1],vec![4.0,6.0,4.0,6.0]);
        let receipt=b.acceleration.receipt();assert!(receipt["paths"].as_array().unwrap().iter().any(|row|row["path"]=="linear/backward/vulkan/float32/0"));
    }
}
