//! Actual paired native executions, independent scoring and frozen development
//! description/solve-cost criteria. Candidate claims never supply their score.
use super::*;
use sha2::{Digest as HashDigest,Sha256};

pub(super) fn source_groups(partition:&operative::evolution::Partition,id:&str,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    let mut groups=BTreeSet::new();let mut frontier=BTreeSet::from([id.to_owned()]);let mut seen=BTreeSet::new();
    while let Some(id)=frontier.pop_first(){
        b.charge(1,0)?;if !seen.insert(id.clone()){continue;}
        let evidence=partition.evidence.get(&id).ok_or("E_EVIDENCE: exact independent source ancestry absent")?;
        groups.insert(format!("source:{}",evidence.source_digest));groups.insert(format!("provenance:{}",evidence.provenance_group));
        for subject in &evidence.subject_groups{groups.insert(format!("subject:{subject}"));}
        frontier.extend(evidence.derived_from.iter().cloned());
        if seen.len()>100_000{return Err("E_RESOURCE_EXHAUSTED: exact evidence ancestry extent".into());}
    }Ok(groups)
}

/// A scorer cannot improve coverage by omitting a difficult metric, or by
/// repeating an easy metric. Every preallocated pair occurs exactly once.
pub(super) fn metrics(case:&Value,rows:&Value,losses:bool)->Result<()> {
    let declared=case["metrics"].as_array().filter(|v|!v.is_empty()).ok_or("E_TYPE: actual frozen metric pairs")?;
    let mut expected=BTreeSet::new();for row in declared{
        let pair=(operative::field(row,"metric")?.to_owned(),operative::field(row,"stratum")?.to_owned());
        if !expected.insert(pair){return Err("E_EVALUATION: repeated frozen case metric".into());}
    }
    let mut actual=BTreeSet::new();for row in rows.as_array().ok_or("E_TYPE: actual independent metric observations")?{
        let pair=(operative::field(row,"metric")?.to_owned(),operative::field(row,"stratum")?.to_owned());
        if !actual.insert(pair){return Err("E_EVALUATION: repeated independently scored case metric".into());}
        if losses{finite(&row["baseline_loss"])?;finite(&row["candidate_loss"])?;}
    }
    if actual!=expected{return Err("E_EVALUATION: observed metric coverage differs from the frozen case".into());}Ok(())
}

const NATIVE_DOMAIN_COMPATIBILITY:&str="native-candidate-domain-compatibility";
fn domain_rejection_marker(case:&Value)->Result<Option<&str>>{
    let Some(scope)=case.get("candidateDomainRejection")else{return Ok(None);};
    if scope.as_object().is_none_or(|fields|fields.len()!=2)||scope["code"]!="E_PREDICATE"||
        ["rankBoundary","projectionOptimality","runtimePair"].iter().any(|key|case.get(*key).is_some()){
        return Err("E_EVIDENCE: exact protected native domain-rejection case, not a result or timing probe".into());
    }
    let marker=operative::field(scope,"marker")?;
    if marker.is_empty()||marker.len()>128||!marker.bytes().all(|b|b.is_ascii_alphanumeric()||matches!(b,b'_'|b'-'|b'/'|b'.')){
        return Err("E_EVIDENCE: bounded exact owned predicate marker".into());
    }
    Ok(Some(marker))
}
struct RuntimePair<'a>{metric:&'a str,stratum:&'a str,clock:&'static str,baseline_first:bool,cap:u64}
fn frozen_runtime_pair(case:&Value)->Result<Option<RuntimePair<'_>>>{
    let Some(spec)=case.get("runtimePair")else{return Ok(None);};
    if spec.as_object().is_none_or(|o|o.len()!=5){return Err("E_EVIDENCE: exact frozen independent runtime pair scope".into());}
    let metric=operative::field(spec,"metric")?;
    let stratum=operative::field(spec,"stratum")?;
    let clock=match operative::field(spec,"clock")?{
        "wall"=>"wall_nanos","thread-cpu"=>"thread_cpu_nanos",
        _=>return Err("E_EVIDENCE: prespecified attributable paired clock; shared process CPU is not an arm measure".into())
    };
    let baseline_first=match operative::field(spec,"order")?{
        "baseline-first"=>true,"candidate-first"=>false,
        _=>return Err("E_EVIDENCE: prespecified paired execution order".into())
    };
    let cap=spec["maximumNanoseconds"].as_u64().filter(|n|(1..=1u64<<53).contains(n))
        .ok_or("E_EVIDENCE: prespecified exact finite timing range")?;
    Ok(Some(RuntimePair{metric,stratum,clock,baseline_first,cap}))
}
impl RuntimePair<'_>{
    fn matches(&self,row:&Value)->bool{
        row["metric"].as_str()==Some(self.metric)&&row["stratum"].as_str()==Some(self.stratum)
    }
    fn losses(&self,left:&Value,right:&Value)->Result<(f64,f64)>{
        let measured=|timing:&Value|timing[self.clock].as_u64().filter(|n|*n!=0&&*n<=self.cap)
            .map(|n|n as f64/self.cap as f64).ok_or("E_EVIDENCE: actual paired clock is unavailable or outside its frozen workload range");
        Ok((measured(left)?,measured(right)?))
    }
}
pub(super) fn check_runtime_pair_coverage(plan:&Value,release:&operative::evolution::ReleasePolicy,b:&mut Budget<'_>)->Result<()>{
    validate_d18_pair_scope(plan,b)?;
    let mut arms=BTreeMap::<(&str,&str),[BTreeSet<&str>;2]>::new();
    let mut scales=BTreeMap::<(&str,&str),(&str,u64)>::new();
    for phase in ["development","sealed"]{
        for case in plan[phase]["cases"].as_array().ok_or("E_TYPE: frozen paired workload cases")?{
            b.charge(1,0)?;
            let Some(pair)=frozen_runtime_pair(case)?else{continue;};
            let scale=(pair.clock,pair.cap);
            if scales.insert((pair.metric,pair.stratum),scale).is_some_and(|prior|prior!=scale){
                return Err("E_EVIDENCE: exact paired speed stratum must use one clock and common normalized time units".into());
            }
            let metrics=case["metrics"].as_array().ok_or("E_TYPE: frozen runtime pair metric")?;
            if metrics.iter().filter(|row|pair.matches(row)).count()!=1||
                !release.metrics.iter().any(|rule|rule.id==pair.metric&&rule.strata.contains(pair.stratum)&&
                    rule.loss_min==0.&&rule.loss_max==1.&&rule.required_gain.is_some()){
                return Err("E_EVIDENCE: actual speed comparisons need a frozen normalized positive gain rule".into());
            }
            if phase=="sealed"{
                let group=operative::field(case,"independentGroup")?;
                arms.entry((pair.metric,pair.stratum)).or_default()[if pair.baseline_first{0}else{1}].insert(group);
            }
        }
    }
    for ((metric,stratum),orders) in &arms{
        if orders[0].is_empty()||orders[1].is_empty()||!orders[0].is_disjoint(&orders[1]){
            return Err("E_EVIDENCE: protected paired runtime stratum needs both orders on distinct independent groups".into());
        }
        // Every case allocated to this speed metric/stratum must bind actual
        // clocks. No authored surrogate values or selective slow-case omission.
        for phase in ["development","sealed"]{
            for case in plan[phase]["cases"].as_array().ok_or("E_TYPE: frozen runtime pair cases")?{
                b.charge(1,0)?;
                if case["metrics"].as_array().ok_or("E_TYPE: frozen metric pairs")?.iter()
                    .any(|row|row["metric"].as_str()==Some(*metric)&&row["stratum"].as_str()==Some(*stratum))&&
                    !frozen_runtime_pair(case)?.is_some_and(|p|p.metric==*metric&&p.stratum==*stratum){
                    return Err("E_EVIDENCE: a paired speed stratum cannot mix clock measurements with scorer estimates".into());
                }
            }
        }
    }
    for case in plan["development"]["cases"].as_array().ok_or("E_TYPE: frozen development workload cases")?{
        b.charge(1,0)?;
        if let Some(pair)=frozen_runtime_pair(case)?{
            if !arms.contains_key(&(pair.metric,pair.stratum)){
                return Err("E_EVIDENCE: proposed speed comparison has no protected targeted workload".into());
            }
        }
    }
    Ok(())
}
fn apply_runtime_pair(pair:&RuntimePair<'_>,left:&Value,right:&Value,observations:&mut Value)->Result<()>{
    let (baseline,candidate)=pair.losses(left,right)?;
    let row=observations.as_array_mut().ok_or("E_TYPE: retained rated observations")?.iter_mut().find(|row|pair.matches(row))
        .ok_or("E_EVIDENCE: actual paired runtime slot is not present")?;
    row["baseline_loss"]=json!(baseline);
    row["candidate_loss"]=json!(candidate);
    Ok(())
}
fn paired_source_inputs(declaration:&Value,case_id:&Value,public:Option<Value>,b:&mut Budget<'_>)->Result<Value>{
    // Authenticated side revisions are supplied by the host at the actual
    // entry point, never by the task fixture or as a visible comparison label.
    let mut shared=json!({"case":case_id});
    if let Some(value)=public{shared["evidence"]=value;}
    let fields=declaration.as_object().ok_or("E_TYPE: matched learning invocation inputs must be a named argument object")?;
    b.charge(1,0)?;
    Ok(Value::Object(fields.iter().map(|(key,value)|{
        // A declared revision port is replaced by the corresponding exact
        // pin for each arm; do not evaluate the fixture's placeholder.
        let bound=if key=="revision"{Value::Null}else{bind(value,&shared,b,1)?};
        Ok((key.clone(),bound))
    }).collect::<Result<_>>()?))
}
fn projection_selector<'a>(scope:&'a Value,key:&str)->Result<&'a str>{
    let value=operative::field(scope,key)?;
    if !value.starts_with('/')||value.len()>1024{return Err("E_EVIDENCE: exact projection binding".into());}
    Ok(value)
}
fn projection_path<'a>(root:&'a Value,scope:&Value,key:&str)->Result<&'a Value>{
    root.pointer(projection_selector(scope,key)?).ok_or_else(||"E_EVIDENCE: exact frozen projection input absent".into())
}
fn projection_vector(value:&Value)->Result<&Vec<Value>>{
    value.as_array().filter(|v|!v.is_empty()).ok_or_else(||"E_EVIDENCE: exact projection vector".into())
}
#[derive(Clone,Copy)]
struct Enclosure{lo:f64,hi:f64}
impl Enclosure{
    fn point(x:f64)->Self{Self{lo:x,hi:x}}
    fn adjacent(x:f64,up:bool)->f64{
        if x==0.{return f64::from_bits(if up{1}else{(1u64<<63)|1});}
        let bits=x.to_bits();
        f64::from_bits(if (x>0.)==up{bits+1}else{bits-1})
    }
    fn outward(lo:f64,hi:f64)->Result<Self>{
        if !lo.is_finite()||!hi.is_finite()||lo>hi{return Err("E_NUMERIC: unresolved independent SPD enclosure".into());}
        let(lo,hi)=(Self::adjacent(lo,false),Self::adjacent(hi,true));
        if !lo.is_finite()||!hi.is_finite(){return Err("E_NUMERIC: independent SPD enclosure reaches a nonfinite bound".into());}
        Ok(Self{lo,hi})
    }
    fn subtract(self,z:Self)->Result<Self>{Self::outward(self.lo-z.hi,self.hi-z.lo)}
    fn multiply(self,z:Self)->Result<Self>{
        let products=[self.lo*z.lo,self.lo*z.hi,self.hi*z.lo,self.hi*z.hi];
        Self::outward(products.into_iter().fold(f64::INFINITY,f64::min),
            products.into_iter().fold(f64::NEG_INFINITY,f64::max))
    }
    fn divide_positive(self,z:Self)->Result<Self>{
        if z.lo<=0.{return Err("E_EVIDENCE: exact positive pivot not certified".into());}
        let q=[self.lo/z.lo,self.lo/z.hi,self.hi/z.lo,self.hi/z.hi];
        Self::outward(q.into_iter().fold(f64::INFINITY,f64::min),
            q.into_iter().fold(f64::NEG_INFINITY,f64::max))
    }
    fn positive_root(self)->Result<Self>{
        if self.lo<=0.{return Err("E_EVIDENCE: SPD positive pivot not certified on the actual frozen weight matrix".into());}
        Self::outward(self.lo.sqrt(),self.hi.sqrt())
    }
}
fn certify_weight_matrix(rows:&[Value],n:usize,b:&mut Budget<'_>)->Result<()>{
    if n>32||rows.iter().any(|row|row.as_array().is_none_or(|a|a.len()!=n)){
        return Err("E_EVIDENCE: exact bounded square dense weight matrix".into());
    }
    let slots=n.checked_mul(n).ok_or("E_LIMIT: dense independent certificate size")?;
    let resident=u64::try_from(slots)?.checked_mul(16).and_then(|n|n.checked_add(4096))
        .ok_or("E_LIMIT: dense independent certificate workspace")?;
    if resident>b.limits.memory_bytes/8{return Err("E_RESOURCE_EXHAUSTED: dense independent certificate workspace".into());}
    b.charge(u64::try_from(slots)?.checked_mul(u64::try_from(n)?).and_then(|n|n.checked_mul(64))
        .ok_or("E_LIMIT: dense independent certificate work")?,0)?;
    let mut lower=vec![Enclosure::point(0.);slots];
    for i in 0..n{
        b.check()?;
        for j in 0..=i{
            let value=finite(&rows[i][j])?;
            if value!=finite(&rows[j][i])?{return Err("E_EVIDENCE: actual projection weight matrix is not symmetric".into());}
            let mut entry=Enclosure::point(value);
            for k in 0..j{entry=entry.subtract(lower[i*n+k].multiply(lower[j*n+k])?)?;}
            lower[i*n+j]=if i==j{entry.positive_root()?}else{entry.divide_positive(lower[j*n+j])?};
        }
    }
    Ok(())
}
fn projection_optimality(input:&Value,actual:&Value,scope:&Value,b:&mut Budget<'_>)->Result<Value>{
    // Independently check actual weighted affine optimality. Neither the
    // learner's score, claimed definiteness, nor its rank label is evidence.
    let selectors=["initial","weights","relations","rightHand","solution","multipliers"];
    if !scope.as_object().is_some_and(|fields|fields.len()==8){
        return Err("E_EVIDENCE: exact frozen projection witness scope".into());
    }
    let a=projection_path(input,scope,selectors[2])?.as_array().filter(|v|!v.is_empty())
        .ok_or("E_EVIDENCE: exact independent relation rows")?;
    let x=projection_vector(projection_path(input,scope,selectors[0])?)?;
    let w=projection_vector(projection_path(input,scope,selectors[1])?)?;
    let rhs=projection_vector(projection_path(input,scope,selectors[3])?)?;
    let solution=projection_selector(scope,selectors[4])?;
    let multipliers=projection_selector(scope,selectors[5])?;
    let n=x.len();let m=a.len();
    if w.len()!=n||rhs.len()!=m||a.iter().any(|row|row.as_array().is_none_or(|v|v.len()!=n)){
        return Err("E_EVIDENCE: frozen projection witness input axes disagree".into());
    }
    let work=u64::try_from(n)?.checked_mul(u64::try_from(m)?).and_then(|v|v.checked_mul(32))
        .ok_or("E_LIMIT: independent projection work")?;
    b.charge(work,0)?;
    let feasibility=finite(&scope["maximumFeasibility"])?;
    let stationarity=finite(&scope["maximumStationarity"])?;
    if feasibility<0.||stationarity<0.{return Err("E_EVIDENCE: negative projection witness tolerance".into());}
    let dense=w.first().is_some_and(Value::is_array);
    if dense{certify_weight_matrix(w,n,b)?;}
    else{for weight in w{if finite(weight)?<=0.{return Err("E_EVIDENCE: projection diagonal weights must be positive".into());}}}
    for v in x{finite(v)?;}
    for (row,target) in a.iter().zip(rhs){
        b.check()?; finite(target)?;
        for v in row.as_array().ok_or("E_EVIDENCE: frozen relation row")?{finite(v)?;}
    }
    let absent=|reason:&str|json!({"state":reason,"independentlyOptimalUnderFrozenTolerance":false});
    let Some(z)=actual.pointer(solution).and_then(Value::as_array).filter(|v|v.len()==n)else{
        return Ok(absent("actual-solution-not-observed"));
    };
    if z.iter().any(|value|finite(value).is_err()){return Ok(absent("actual-solution-not-finite"));}
    let reported=actual.pointer(multipliers);
    let derived;
    let lambda:&[Value]=if let Some(value)=reported{
        let Some(v)=value.as_array().filter(|v|v.len()==m&&v.iter().all(|x|finite(x).is_ok()))else{
            return Ok(absent("actual-multipliers-invalid"));
        };
        v.as_slice()
    }else if m==1&&!dense{
        // For one active affine equality and diagonal weights, obtain the dual
        // witness directly from frozen task data, not from either solver.
        let mut numerator=-finite(&rhs[0])?;
        let mut denominator=0.0f64;
        for j in 0..n{
            let coefficient=finite(&a[0][j])?;
            numerator=coefficient.mul_add(finite(&x[j])?,numerator);
            denominator=(coefficient/finite(&w[j])?).mul_add(coefficient,denominator);
        }
        let multiplier=numerator/denominator;
        if denominator<=0.||!denominator.is_finite()||!multiplier.is_finite(){
            return Ok(absent("no-independent-single-relation-dual-witness"));
        }
        derived=[json!(multiplier)];
        &derived
    }else{
        return Ok(absent("actual-multipliers-needed-for-this-weight-or-relation-scope"));
    };
    let mut primal=0.0f64;let mut dual=0.0f64;let mut cost=0.0f64;
    for (i,row) in a.iter().enumerate(){
        b.check()?;
        let mut delta=-finite(&rhs[i])?;
        for (j,coefficient) in row.as_array().unwrap().iter().enumerate(){
            delta=finite(coefficient)?.mul_add(finite(&z[j])?,delta);
        }
        if !delta.is_finite(){return Err("E_NUMERIC: independent projection feasibility overflow".into());}
        primal=primal.max(delta.abs());
    }
    for j in 0..n{
        b.check()?;
        let shift=finite(&z[j])?-finite(&x[j])?;
        let weighted=if dense{
            let mut row=0.0f64;
            for k in 0..n{row=finite(&w[j][k])?.mul_add(finite(&z[k])?-finite(&x[k])?,row);}
            row
        }else{finite(&w[j])?*shift};
        let mut residual=weighted;
        for i in 0..m{residual=finite(&a[i][j])?.mul_add(finite(&lambda[i])?,residual);}
        cost=(0.5*weighted).mul_add(shift,cost);
        if !residual.is_finite()||!cost.is_finite(){return Err("E_NUMERIC: independent projection stationarity overflow".into());}
        dual=dual.max(residual.abs());
    }
    Ok(json!({"state":"measured","dualOrigin":if reported.is_some(){"actual-solve"}else{"independent-single-relation-elimination"},
        "weightAuthority":if dense{"independent-outward-SPD-enclosure"}else{"positive-diagonal"},
        "maximumFeasibilityResidual":primal,"maximumStationarityResidual":dual,"weightedChangeCost":cost,"projected":z,"independentlyOptimalUnderFrozenTolerance":primal<=feasibility&&dual<=stationarity}))
}
fn rank_boundary(input:&Value,actual:&Value,scope:&Value,b:&mut Budget<'_>)->Result<Value>{
    if scope.as_object().is_none_or(|fields|fields.len()!=10){
        return Err("E_EVIDENCE: exact frozen independent rank-boundary scope".into());
    }
    let a=projection_path(input,scope,"matrix")?.as_array()
        .filter(|v|v.len()==2&&v.iter().all(|row|row.as_array().is_some_and(|z|z.len()==2)))
        .ok_or("E_EVIDENCE: rank-boundary instrument requires an exact square two-axis system")?;
    let rhs=projection_vector(projection_path(input,scope,"rightHand")?)?;
    if rhs.len()!=2{return Err("E_EVIDENCE: rank-boundary right-hand extent".into());}
    let matrix=[[finite(&a[0][0])?,finite(&a[0][1])?],[finite(&a[1][0])?,finite(&a[1][1])?]];
    let right=[finite(&rhs[0])?,finite(&rhs[1])?];
    let outcome=projection_selector(scope,"outcome")?;
    let branch=projection_selector(scope,"branch")?;
    let solution=projection_selector(scope,"solution")?;
    let accepted=operative::field(scope,"acceptedOutcome")?;
    let rejected=operative::field(scope,"rejectedOutcome")?;
    let required_branch=operative::field(scope,"requiredBranch")?;
    let threshold=finite(&scope["relativeDeterminantBoundary"])?;
    let tolerance=finite(&scope["maximumPositionError"])?;
    if accepted.is_empty()||rejected.is_empty()||accepted==rejected||required_branch.is_empty()||
        !(128.0*f64::EPSILON..=1.0).contains(&threshold)||tolerance<0.{
        return Err("E_EVIDENCE: rank experiment has no frozen distinguishable outcomes and guard bands".into());
    }
    b.charge(256,0)?;
    let scale=matrix.iter().flatten().map(|x|x.abs()).fold(0.,f64::max);
    let status=actual.pointer(outcome).and_then(Value::as_str);
    let used_branch=actual.pointer(branch).and_then(Value::as_str);
    let actual_solution=actual.pointer(solution).filter(|v|!v.is_null());
    let bound=128.0*f64::EPSILON;
    let (a,d,reference)=if scale>0.{
        let [[a,b],[c,d]]=matrix.map(|row|row.map(|x|x/scale));
        let det=a.mul_add(d,-(b*c));
        (det.abs(),det,[d.mul_add(right[0],-(b*right[1])),a.mul_add(right[1],-(c*right[0]))])
    }else{(0.,0.,[0.,0.])};
    // Uncertain values at the boundary attest neither rejection nor fallback.
    // The rank decision uses actual frozen coefficients, not producer labels.
    let branch_ok=used_branch==Some(required_branch);
    let (decision,error,passed)=if a+bound<threshold || scale==0.{
        ("below-frozen-rank-boundary",None,status==Some(rejected)&&branch_ok&&actual_solution.is_none())
    }else if a>threshold+bound{
        let result=actual_solution.and_then(Value::as_array).filter(|z|z.len()==2)
            .and_then(|z|Some([finite(&z[0]).ok()?,finite(&z[1]).ok()?]));
        let expected=reference.map(|x|x/scale/d);
        let error=result.filter(|_|expected.iter().all(|x|x.is_finite()))
            .map(|z|(z[0]-expected[0]).abs().max((z[1]-expected[1]).abs())).filter(|x|x.is_finite());
        ("above-frozen-rank-boundary",error,status==Some(accepted)&&branch_ok&&error.is_some_and(|n|n<=tolerance))
    }else{("unresolved-at-frozen-rank-boundary",None,false)};
    Ok(json!({"classification":decision,"relativeDeterminant":a,"independentlyMeasuredPositionError":error,
        "observedProducerOutcome":status,"observedProducerBranch":used_branch,"nativeRankBoundaryEstablished":passed}))
}
fn work(value:&Value)->Result<u64>{
    value["receipt"]["fuel"].as_u64().and_then(|fuel|fuel.checked_add(value["receipt"]["hostWork"].as_u64()?))
        .ok_or_else(||"E_EVIDENCE: actual execution work receipt".into())
}
fn description(reader:&Reader,operations:&Value,weights:&Value,b:&mut Budget<'_>)->Result<Value>{
    let names=operations.as_array().filter(|v|!v.is_empty()&&v.len()<=256).ok_or("E_TYPE: frozen description-cost operation scope")?;
    let mut roots=BTreeSet::new();for name in names{
        let name=name.as_str().ok_or("E_TYPE: description operation")?;
        roots.insert(reader.manifest().manifest.exports.get(name).ok_or("E_INCOMPLETE: candidate lost a described exported mechanism")?.closure);
    }
    let memory=b.limits.memory_bytes/4;let maximum=b.limits.read_bytes.saturating_sub(b.read_bytes);let cancel=b.cancellation();
    let materialized=crate::native_storage::plan(reader,&roots,neutral::closure::Limits{chunks:usize::try_from(memory/512)?.min(1_000_000),
        bytes:maximum,depth:128,include_replay:false,include_optional:false,memory_bytes:memory},b)?;
    let mut bytes=0u64;let mut weighted=0.0;let mut by_kind=BTreeMap::<String,u64>::new();
    for reference in materialized.chunks.values(){
        bytes=bytes.checked_add(reference.raw_bytes).ok_or("E_LIMIT: actual description bytes")?;
        let kind=reference.kind.0.to_string();let weight=finite(&weights[&kind])?;
        if weight<0.0{return Err("E_EVALUATION: negative frozen native description weight".into());}
        weighted+=weight*reference.raw_bytes as f64;
        let slot=by_kind.entry(kind).or_default();*slot=slot.checked_add(reference.raw_bytes).ok_or("E_LIMIT: native description extent")?;
    }
    if !weighted.is_finite(){return Err("E_RESOURCE_EXHAUSTED: weighted native description range".into());}
    Ok(json!({"bytes":bytes,"weightedBytes":weighted,"kinds":by_kind,"roots":roots.iter().map(ToString::to_string).collect::<Vec<_>>(),
        "measurement":"actual materialized operative closure bytes","uniqueChunks":materialized.chunks.len()}))
}

fn pair_scope(plan:&Value,state:&Value,case:&Value,sealed:bool,b:&mut Budget<'_>)->Result<Value>{
    b.charge(crate::native_program::value_bytes(case,b.limits.memory_bytes,0)?.div_ceil(16)+1,0)?;
    let baseline=matched_baseline_revision(state);
    for pin in [baseline,&state["candidate"]["revision"],&state["planDigest"]]{
        Digest::from_str(pin.as_str().ok_or("E_EVIDENCE: exact retained matched learning revision or plan")?)?;
    }
    if baseline==&state["candidate"]["revision"]{
        return Err("E_EVIDENCE: matched learning arms must retain distinct revisions".into());
    }
    let mut scope=json!({"schema":"asterion.learning-pair-scope/1","cycle":state["id"],
        "owner":state["owner"],"plan":state["planDigest"],"baseline":baseline,
        "candidate":state["candidate"]["revision"],"caseDigest":operative::digest("learning-pair-case",case)?,
        "evidenceId":case["evidenceId"],"sealed":sealed,"evaluator":plan["evaluatorNamespace"],
        "evaluatorRevision":plan["releasePolicy"]["evaluator_revision"]});
    if state["initialExperiment"].is_object(){
        let before=operative::field(&state["initialComparisonBaseline"],"sha256")?;Digest::from_str(before)?;
        let after=operative::field(&state["candidate"],"candidateSha256")?;Digest::from_str(after)?;
        scope["baselineSha256"]=json!(before);scope["candidateSha256"]=json!(after);
    }
    Ok(scope)
}
fn validate_retained_pair(plan:&Value,state:&Value,case:&Value,result:&Value,sealed:bool,
    partition:&operative::evolution::Partition,b:&mut Budget<'_>)->Result<()>{
    let key=operative::field(case,"evidenceId")?;
    let exact=partition.evidence.get(key).ok_or("E_EVIDENCE: actual retained pair must bind enrolled evidence")?;
    if result["pairScope"]!=pair_scope(plan,state,case,sealed,b)?||
        result["case"]!=case["id"]||result["independentGroup"]!=case["independentGroup"]||
        result["family"]!=case["family"]||result["sealed"]!=sealed||
        result["evidenceDigest"]!=exact.source_digest||
        result["scorer"]["namespace"]!=plan["evaluatorNamespace"]||
        result["scorer"]["revision"]!=plan["releasePolicy"]["evaluator_revision"]||
        !result["scorer"]["receipt"].is_object(){
        return Err("E_EVIDENCE: retained matched observation belongs to another case, source, arm, or scorer".into());
    }
    for field in ["baselineResultDigest","candidateResultDigest"]{
        Digest::from_str(operative::field(result,field)?)?;
    }
    if let Some(role)=d18_case(case)?{
        if result["d18Alternative"]["case"]!=role||!result["d18Alternative"]["passed"].is_boolean()||
            result["d18Alternative"]["passed"]!=result["exactResults"][D18_EXACT]{
            return Err("E_EVIDENCE: retained D18 native paired guard differs from its exact release observation".into());
        }
    }
    if let Some(role)=worked_d17::case_role(case)?{
        if !sealed||result["workedD17"]["caseRole"]!=role||
            result["workedD17"]["independentlyEstablished"]!=result["exactResults"][worked_d17::WORKED_CHECK]||
            !result["exactResults"][worked_d17::WORKED_CHECK].is_boolean()||
            (role=="conflict"&&result["exactResults"][worked_d17::WORKED_CHECK]==true&&
                (result["candidateDomainRejection"]!=json!({
                "code":"E_PREDICATE","marker":worked_d17::RANK_MARKER,"observed":true})||
                result["candidateWork"].as_u64().is_none_or(|n|n==0))){
            return Err("E_EVIDENCE: retained D17 worked result differs from the native independent check".into());
        }
    }
    if let Some(marker)=domain_rejection_marker(case)?{
        if !sealed||result["candidateDomainRejection"]!=json!({"code":"E_PREDICATE","marker":marker,"observed":true})||
            result["exactResults"][NATIVE_DOMAIN_COMPATIBILITY]!=false||
            result["candidateWork"].as_u64().is_none_or(|n|n==0){
            return Err("E_EVIDENCE: retained domain failure is not bound to the exact protected candidate arm".into());
        }
    }
    if let Some(pair)=frozen_runtime_pair(case)?{
        if result["runtimePair"]!=case["runtimePair"]{
            return Err("E_EVIDENCE: retained runtime workload scope changed".into());
        }
        let rows=result["observations"].as_array().ok_or("E_TYPE: actual paired runtime observations")?;
        match pair.losses(&result["baselineTiming"],&result["candidateTiming"]){
            Ok((baseline,candidate)) if result["runtimeMeasured"]==true&&rows.iter().filter(|row|pair.matches(row)&&
                row["baseline_loss"]==json!(baseline)&&row["candidate_loss"]==json!(candidate)).count()==1=>{},
            Err(_) if result["runtimeMeasured"]==false&&result["completed"]==false=>{},
            _=>return Err("E_EVIDENCE: retained matched runtime loss does not match the actual frozen clocks".into())
        }
    }
    Ok(())
}
fn append_completed_pair(case:&Value,result:&Value,observations:&mut Vec<Value>)->Result<()>{
    // An interrupted or inconclusive case contributes to attempted
    // coverage only. Its provisional scores cannot create independent
    // groups or support a protected or improvement bound.
    if result["completed"]!=true{return Ok(());}
    metrics(case,&result["observations"],true)?;
    for row in result["observations"].as_array().ok_or("E_TYPE: actual independently scored observations")?{
        observations.push(json!({"metric":row["metric"],"stratum":row["stratum"],"independent_group":case["independentGroup"],
            "baseline_loss":row["baseline_loss"],"candidate_loss":row["candidate_loss"]}));
    }
    Ok(())
}
const D18_EXACT:&str="native-d18-alternative-projector";
const D18_OPERATION:&str="creator.contact.project-affine-rows";
const D18_STABLE:&str="rank-aware-row-basis";
const D18_FAST:&str="guarded-schur-cholesky";
fn d18_case(case:&Value)->Result<Option<&str>>{
    match case.get("d18ProjectorCase"){
        None=>Ok(None),
        Some(value)=>value.as_str().filter(|v|matches!(*v,"near-singular"|"guarded-well-conditioned"))
            .map(Some).ok_or_else(||"E_EVIDENCE: exact independent D18 alternative projector scope".into())
    }
}
fn validate_d18_pair_scope(plan:&Value,b:&mut Budget<'_>)->Result<()>{
    let keys=plan["releasePolicy"]["exact_checks"].as_array().ok_or("E_TYPE: actual native exact release instruments")?;
    let named=keys.iter().any(|key|key==D18_EXACT);
    let mut near=0;let mut orders=[BTreeSet::new(),BTreeSet::new()];
    let mut speed=None;
    for phase in ["development","sealed"]{
        for case in plan[phase]["cases"].as_array().ok_or("E_EVIDENCE: exact scoped D18 plan cases")?{
            let Some(role)=d18_case(case)?else{continue;};
            b.branch()?;
            if !named||case["operation"]!=D18_OPERATION||case.get("workedD17Case").is_some()||
                case.get("candidateDomainRejection").is_some()||case.get("projectionOptimality").is_some(){
                return Err("E_EVIDENCE: D18 paired check does not belong to the independently enrolled actual projector".into());
            }
            let expected=json!({"matrix":"/matrix","rightHand":"/rightHand","solution":"/invocation/result/solution",
                "outcome":"/invocation/result/state","branch":"/invocation/result/branch","acceptedOutcome":"solved",
                "rejectedOutcome":"unresolved-inconsistent-at-guarded-rank","requiredBranch":D18_STABLE,
                "relativeDeterminantBoundary":1e-10,"maximumPositionError":1e-4});
            if case["rankBoundary"]!=expected{
                return Err("E_EVIDENCE: D18 uses its independent exact position and actual branch observers".into());
            }
            if role=="near-singular"{
                if case.get("runtimePair").is_some(){return Err("E_EVIDENCE: D18 near-singular fallback cannot supply the guarded fast timing stratum".into());}
                if phase=="sealed"{near+=1;}
            }else{
                let pair=frozen_runtime_pair(case)?.ok_or("E_EVIDENCE: D18 guarded improvement needs actual matched timing")?;
                if speed.replace((pair.metric,pair.stratum)).is_some_and(|prior|prior!=(pair.metric,pair.stratum)){
                    return Err("E_EVIDENCE: D18 guard timings must enter one independently prescribed protected speed stratum".into());
                }
                if phase=="sealed"{orders[if pair.baseline_first{0}else{1}].insert(operative::field(case,"independentGroup")?);}
            }
        }
    }
    if named{
        if near==0||orders.iter().any(BTreeSet::is_empty)||!orders[0].is_disjoint(&orders[1]){
            return Err("E_EVIDENCE: D18 release requires sealed near-singular fallback and guarded timing in both orders".into());
        }
        let regression=&plan["d18ProtectedRegression"];
        if !regression.as_object().is_some_and(|fields|fields.len()==3){
            return Err("E_EVIDENCE: D18 requires independently frozen paired quality, completion and precise contact regression, not speed alone".into());
        }
        let mut unique=BTreeSet::new();let mut strata=None;
        let release:operative::evolution::ReleasePolicy=serde_json::from_value(plan["releasePolicy"].clone())?;
        let sealed=plan["sealed"]["cases"].as_array().ok_or("E_EVIDENCE: actual D18 protected regression cases")?;
        for role in ["quality","completion","contact"]{
            let identity=operative::field(regression,role)?;
            let rule=release.metrics.iter().find(|r|r.id==identity).ok_or("E_EVALUATION: D18 regression is not in the protected paired policy")?;
            if !unique.insert(identity)||speed.is_some_and(|(metric,_)|metric==identity)||rule.strata.is_empty()||
                strata.replace(&rule.strata).is_some_and(|prior|prior!=&rule.strata)||
                !rule.allowed_degradation.is_finite()||rule.allowed_degradation>=rule.loss_max-rule.loss_min||
                rule.required_gain.is_some(){
                return Err("E_EVALUATION: D18 requires a distinct nontrivial matched nonregression margin for each same protected stratum".into());
            }
            for stratum in &rule.strata{
                b.branch()?;
                let mut groups=BTreeSet::new();
                for case in sealed{
                    b.charge(1,0)?;
                    if case.get("candidateDomainRejection").is_none()&&case["metrics"].as_array().is_some_and(|metrics|
                        metrics.iter().any(|metric|metric["metric"]==identity&&metric["stratum"]==stratum.as_str())){
                        groups.insert(operative::field(case,"independentGroup")?);
                    }
                }
                if groups.len()<rule.minimum_groups{
                    return Err("E_EVIDENCE: D18 protected stratum lacks enough independently enrolled actual paired regression cases".into());
                }
            }
        }
    }
    Ok(())
}
fn d18_independent_pair(role:&str,common:&Value,left:&Value,right:&Value,scope:&Value,b:&mut Budget<'_>)->Result<Value>{
    b.charge(768,0)?;
    let near=role=="near-singular";
    let actual_matrix=projection_path(common,scope,"matrix")?;
    let actual_right=projection_path(common,scope,"rightHand")?;
    if !common["weightMatrix"].is_null(){return Err("E_EVIDENCE: D18 worked projector cohort is unweighted".into());}
    let mut exact_input=actual_matrix==&json!([[1.0,-1.0],[1.0,-0.99999999]])&&actual_right==&json!([0.0,1e-9]);
    let mut condition=false;
    let (old,new)={
        let mut candidate_scope=scope.clone();
        if !near{candidate_scope["requiredBranch"]=json!(D18_FAST);}
        (rank_boundary(common,left,scope,b)?,rank_boundary(common,right,&candidate_scope,b)?)
    };
    if !near{
        let field=|i:usize,j:usize|finite(&actual_matrix[i][j]);
        let rows=[[field(0,0)?,field(0,1)?],[field(1,0)?,field(1,1)?]];
        // Exact integer products/sums in this finite worked scope; independently
        // certify that the reported floating bounds enclose the Gram operator.
        exact_input=rows.iter().flatten().all(|v|v.fract()==0.&&v.abs()<=4096.);
        if exact_input{
            let gram=|a:[f64;2],z:[f64;2]|a[0]*z[0]+a[1]*z[1];
            let(a,d,c)=(gram(rows[0],rows[0]),gram(rows[1],rows[1]),gram(rows[0],rows[1]));
            let report=&right["invocation"]["result"]["conditionWitness"];
            if report["method"]=="outward-gershgorin"&&report["minimumGramReciprocalCondition"]==json!(1e-3){
                let lo=finite(&report["gramEigenLower"])?;let hi=finite(&report["gramEigenUpper"])?;
                let edge=Enclosure::point(c).multiply(Enclosure::point(c))?;
                let psd=|x:Enclosure,y:Enclosure|->Result<bool>{
                    Ok(x.lo>=0.&&y.lo>=0.&&x.multiply(y)?.subtract(edge)?.lo>=0.)
                };
                condition=lo>hi*1e-3&&hi>0.&&
                    psd(Enclosure::point(a).subtract(Enclosure::point(lo))?,
                        Enclosure::point(d).subtract(Enclosure::point(lo))?)?&&
                    psd(Enclosure::point(hi).subtract(Enclosure::point(a))?,
                        Enclosure::point(hi).subtract(Enclosure::point(d))?)?;
            }
        }
    }else{
        condition=right["invocation"]["result"]["conditionWitness"].is_null();
    }
    let passed=exact_input&&condition&&left["invocation"]["validatedPure"]==true&&right["invocation"]["validatedPure"]==true&&
        old["nativeRankBoundaryEstablished"]==true&&new["nativeRankBoundaryEstablished"]==true&&
        old["classification"]=="above-frozen-rank-boundary"&&new["classification"]=="above-frozen-rank-boundary";
    Ok(json!({"case":role,"baseline":old,"candidate":new,"independentlyCertifiedGuardOrFallback":condition,"passed":passed}))
}

const NATIVE_EXACT_SCOPES:[(&str,&str);3]=[
    ("native-weighted-projection-optimality","projectionOptimality"),
    ("native-rank-boundary","rankBoundary"),
    (NATIVE_DOMAIN_COMPATIBILITY,"candidateDomainRejection"),
];
fn assigned_exact(case:&Value,key:&str)->bool{
    if key==worked_d17::WORKED_CHECK{return case.get("workedD17Case").is_some();}
    if key==D18_EXACT{return case.get("d18ProjectorCase").is_some();}
    if key=="native-weighted-projection-optimality"&&case["workedD17Case"]=="conflict"{return false;}
    NATIVE_EXACT_SCOPES.iter().find(|(k,_)|*k==key)
        .is_none_or(|(_,selector)|case.get(*selector).is_some())
}
pub(super) fn check_native_exact_coverage(plan:&Value)->Result<()>{
    let keys=plan["releasePolicy"]["exact_checks"].as_array().ok_or("E_TYPE: exact independent release checks")?;
    let mut sealed_negative=false;
    for phase in ["development","sealed"]{
        for case in plan[phase]["cases"].as_array().ok_or("E_EVIDENCE: exact learning cases")?{
            if domain_rejection_marker(case)?.is_some(){
                if phase!="sealed"||!keys.iter().any(|k|k.as_str()==Some(NATIVE_DOMAIN_COMPATIBILITY)){
                    return Err("E_EVIDENCE: native negative arm needs an exact protected nonpromotion check".into());
                }
                sealed_negative=true;
            }
        }
    }
    if keys.iter().any(|k|k.as_str()==Some(NATIVE_DOMAIN_COMPATIBILITY))&&!sealed_negative{
        return Err("E_EVIDENCE: protected native domain-rejection policy lacks an actual allocated case".into());
    }
    for (key,scope) in NATIVE_EXACT_SCOPES{
        if key==NATIVE_DOMAIN_COMPATIBILITY||!keys.iter().any(|k|k.as_str()==Some(key)){continue;}
        // Exact native instruments can apply to specific signed cases;
        // never vacuously satisfy a release check without an allocation.
        for phase in ["development","sealed"]{
            if plan[phase]["cases"].as_array().is_none_or(|cases|
                !cases.iter().any(|case|case.get(scope).is_some_and(Value::is_object))){
                return Err("E_EVIDENCE: promised exact native check has no applicable case in one frozen phase".into());
            }
        }
    }
    Ok(())
}
pub(super) fn batch(plan:&Value,state:&Value,b:&mut Budget<'_>)->Result<Value>{
    check_native_exact_coverage(plan)?;
    let mut observations=Vec::new();let mut exact=BTreeMap::new();let mut attempted=0u64;let mut completed=0u64;
    for key in plan["releasePolicy"]["exact_checks"].as_array().ok_or("E_TYPE: frozen exact release predicates")?{
        exact.insert(key.as_str().ok_or("E_TYPE: exact release key")?.to_owned(),true);
    }
    let cases=plan["sealed"]["cases"].as_array().ok_or("E_TYPE: protected frozen cases")?;
    let results=state["sealedResults"].as_array().ok_or("E_TYPE: observed protected cases")?;
    if cases.len()!=results.len(){return Err("E_PENDING: every allocated protected case needs its actual observation".into());}
    let partition:operative::evolution::Partition=serde_json::from_value(plan["partition"].clone())?;
    for(case,result)in cases.iter().zip(results){
        validate_retained_pair(plan,state,case,result,true,&partition,b)?;
        attempted+=1;if result["completed"]==true{completed+=1;}
        for(key,passes)in &mut exact{
            if assigned_exact(case,key){*passes&=result["completed"]==true&&result["exactResults"][key]==true;}
        }
        append_completed_pair(case,result,&mut observations)?;
    }
    Ok(json!({"candidate":state["candidate"]["revision"],"baseline":matched_baseline_revision(state),"evaluator_revision":plan["releasePolicy"]["evaluator_revision"],
        "truth_revision":plan["releasePolicy"]["truth_revision"],"allocation":state["id"],"observations":observations,"exact_results":exact,
        "attempted":attempted,"completed":completed,"signed_by":state["plan"]["evaluatorNamespace"],"signature":null}))
}

impl NativeSession{
    fn learning_evidence(&self,configuration:&Value,plan:&Value,id:&str,public:bool,b:&mut Budget<'_>)->Result<Value>{
        let partition:operative::evolution::Partition=serde_json::from_value(plan["partition"].clone())?;
        let evidence=partition.evidence.get(id).ok_or("E_EVIDENCE: frozen actual evidence declaration absent")?;
        if evidence.rights["evaluate"]!=true{return Err("E_PERMISSION: actual source has no independent evaluation use grant".into());}
        if public{
            if evidence.rights["candidateInput"]!=true||partition.sealed.contains(id){return Err("E_PERMISSION: protected evidence cannot be a candidate input".into());}
            let groups=source_groups(&partition,id,b)?;
            for sealed in &partition.sealed{if !source_groups(&partition,sealed,b)?.is_disjoint(&groups){return Err("E_EVIDENCE: public task input shares protected truth lineage or subjects".into());}}
        }
        let path=configuration["evaluationAuthority"]["evidenceFiles"].get(id).and_then(Value::as_str).ok_or("E_PERMISSION: exact independent evidence source path not granted")?;
        let maximum=configuration["maximumEvidenceBytes"].as_u64().filter(|n|*n>0).ok_or("E_RESOURCE: actual independent evidence extent grant")?;
        let mut input=File::open(path)?;let size=input.metadata()?.len();
        let working=size.checked_mul(128).and_then(|n|n.checked_add(65536)).filter(|n|*n<=b.limits.memory_bytes/4).ok_or("E_RESOURCE_EXHAUSTED: actual evidence byte projection working set")?;
        if size>maximum{return Err("E_RESOURCE_EXHAUSTED: independent evidence extent".into());}
        let _memory=self.reserve_external(working)?;let mut data=Vec::new();data.try_reserve_exact(usize::try_from(size)?)?;let mut hash=Sha256::new();let mut block=[0u8;65536];
        while (data.len()as u64)<size{
            let count=usize::try_from((size-data.len()as u64).min(block.len()as u64))?;b.charge(count as u64,count as u64)?;
            input.read_exact(&mut block[..count])?;hash.update(&block[..count]);data.extend_from_slice(&block[..count]);
        }
        b.charge(1,1)?;let mut extra=[0u8;1];if input.read(&mut extra)?!=0||format!("{:x}",hash.finalize())!=evidence.source_digest{return Err("E_INTEGRITY: independent evidence bytes changed from the frozen source digest".into());}
        let result=json!({"id":id,"sourceDigest":evidence.source_digest,"bytes":{"nativeBytes":data},"extent":size,"instrument":evidence.instrument,
            "coordinateOrTime":evidence.coordinate_or_time,"scope":evidence.scope,"uncertainty":evidence.uncertainty,"observed":true,"protected":!public});
        b.output(&result)?;Ok(result)
    }
    fn learning_call(&self,child:&NativeSession,request:&Value,configuration:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let requested:Limits=serde_json::from_value(configuration["perCallBudget"].clone())?;
        let limits=self.cycle_limits(configuration,b)?;
        if serde_json::to_value(&limits)?!=serde_json::to_value(&requested)?{return Err("E_RESOURCE_EXHAUSTED: exact frozen paired-call budget cannot be admitted; resume the complete case with another grant".into());}
        b.charge(limits.work,limits.read_bytes)?;
        let mut local=Budget::new(limits.clone(),&cancel);let mut request=request.clone();request["budget"]=serde_json::to_value(&limits)?;
        let result=child.invoke_metered(&request,&mut local,cancel.clone())?;
        if result["namespace"]!=child.source.namespace()||result["revision"]!=child.source.revision(){return Err("E_INTEGRITY: paired execution source changed".into());}
        b.output(&result)?;Ok(result)
    }
    pub(super) fn learning_case(&self,configuration:&Value,plan:&Value,state:&Value,case:&Value,sealed:bool,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let baseline=matched_baseline_revision(state).as_str().ok_or("E_EVIDENCE: signed matched baseline revision")?;
        let baseline_path=self.cycle_comparison_baseline_path(configuration,state)?;
        let candidate=&state["candidate"];
        let initial=state["initialExperiment"].is_object();
        let baseline_sha=initial.then(||operative::field(&state["initialComparisonBaseline"],"sha256")).transpose()?;
        let candidate_sha=initial.then(||operative::field(candidate,"candidateSha256")).transpose()?;
        let candidate_revision=operative::field(candidate,"revision")?;
        if Digest::from_str(baseline)?==Digest::from_str(candidate_revision)?{
            return Err("E_EVIDENCE: matched before/after comparison requires a distinct candidate revision".into());
        }
        let mut fixed=self.cycle_limits(configuration,b)?;
        fixed.work=fixed.work.min(b.limits.work.saturating_sub(b.work)/8);fixed.read_bytes=fixed.read_bytes.min(b.limits.read_bytes.saturating_sub(b.read_bytes)/8);
        fixed.output_bytes=fixed.output_bytes.min(b.limits.output_bytes.saturating_sub(b.output_bytes)/8);fixed.memory_bytes=fixed.memory_bytes.min(self.available_memory()?/8).min(b.limits.memory_bytes/8);
        fixed.branches=fixed.branches.min(b.limits.branches.saturating_sub(b.branches)/8);
        if fixed.work==0||fixed.read_bytes==0||fixed.output_bytes==0||fixed.memory_bytes<1<<20{return Err("E_RESOURCE_EXHAUSTED: complete paired observation grant".into());}
        let mut fixed_configuration=configuration.clone();fixed_configuration["perCallBudget"]=serde_json::to_value(&fixed)?;let configuration=&fixed_configuration;
        let public=case["publicEvidenceId"].as_str().map(|id|self.learning_evidence(configuration,plan,id,true,b)).transpose()?;
        let _public=public.as_ref().map(|value|self.reserve_external(crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?)).transpose()?;
        let common=paired_source_inputs(&case["inputs"],&case["id"],public,b)?;
        let _common=self.reserve_external(crate::native_program::value_bytes(&common,b.limits.memory_bytes,0)?.checked_mul(2).ok_or("E_LIMIT: retained paired inputs")?)?;
        let(seed,operation)=(&case["seed"],operative::field(case,"operation")?);
        let d17_role=worked_d17::case_role(case)?;
        let d17_conflict=d17_role==Some("conflict");
        let generic_rejection=domain_rejection_marker(case)?;
        if d17_role.is_some()&&(!sealed||generic_rejection.is_some()){
            return Err("E_EVIDENCE: D17 worked witnesses use only their exact protected native scope".into());
        }
        let rejection=if d17_conflict{Some(worked_d17::RANK_MARKER)}else{generic_rejection};
        if rejection.is_some()&&!sealed{return Err("E_EVIDENCE: negative native release case is protected only".into());}
        let execute=|path:&Path,revision:&str,whole_file_sha:Option<&str>,negative:Option<&str>,permit_success:bool,b:&mut Budget<'_>|->Result<Value>{
            let(child,_memory)=self.cycle_child_with_bytes(path,revision,whole_file_sha,configuration,b)?;
            if child.source.namespace()!=operative::field(state,"owner")?{
                return Err("E_INTEGRITY: matched learning arm is not the frozen owner package".into());
            }
            let mut inputs=common.clone();if inputs.get("revision").is_some(){inputs["revision"]=json!(revision);}
            let clock=operative::tasks::StageClock::start()?;
            let result=self.learning_call(&child,&json!({"operation":operation,"revision":revision,"inputs":inputs,"seed":seed}),configuration,b,cancel.clone());
            let timing=clock.elapsed()?;
            if revision==candidate_revision||learned_projector::requires_d18(plan){
                learned_projector::verify_case(&child,plan,operation,&inputs,&result,b)?;
            }
            match result{
                Ok(result) if negative.is_none()||permit_success=>Ok(json!({"invocation":result,"timing":timing,"observedWork":work(&result)?})),
                Ok(_)=>Err("E_EVIDENCE: candidate did not produce the frozen observed owned predicate rejection".into()),
                Err(error)=>{
                    if negative.is_none()||crate::native_program::owned_predicate_marker(error.as_ref())!=negative{return Err(error);}
                    let (observed_work,_)=operative::sandbox::failed_work(error.as_ref()).filter(|(work,_)|*work>0)
                        .ok_or("E_EVIDENCE: protected native rejection has no attributable execution work")?;
                    let observed=json!({"invocation":null,"timing":timing,"observedWork":observed_work,
                        "domainRejection":{"code":"E_PREDICATE","marker":negative,"observed":true}});
                    b.output(&observed)?;Ok(observed)
                }
            }
        };
        let pairing=frozen_runtime_pair(case)?;
        let candidate_path=Path::new(operative::field(candidate,"candidateFile")?);
        let retain=|outcome:&Value,b:&mut Budget<'_>|self.reserve_external(crate::native_program::value_bytes(outcome,b.limits.memory_bytes,0)?);
        let old_guard=d17_conflict.then_some(worked_d17::RANK_MARKER);
        let (left,_left,right,_right)=if pairing.as_ref().is_some_and(|p|!p.baseline_first){
            let right=execute(candidate_path,candidate_revision,candidate_sha,rejection,d17_conflict,b)?;let right_mem=retain(&right,b)?;
            let left=execute(baseline_path,baseline,baseline_sha,old_guard,true,b)?;let left_mem=retain(&left,b)?;
            (left,left_mem,right,right_mem)
        }else{
            let left=execute(baseline_path,baseline,baseline_sha,old_guard,true,b)?;let left_mem=retain(&left,b)?;
            let right=execute(candidate_path,candidate_revision,candidate_sha,rejection,d17_conflict,b)?;let right_mem=retain(&right,b)?;
            (left,left_mem,right,right_mem)
        };
        let evaluator=&configuration["evaluator"];
        let(scorer,_scorer_memory)=self.cycle_child(Path::new(operative::field(evaluator,"file")?),operative::field(evaluator,"revision")?,configuration,b)?;
        if scorer.source.namespace()==state["owner"]||scorer.source.namespace()!=operative::field(evaluator,"namespace")?{
            return Err("E_EVALUATION: actual score must be issued by the frozen independent owner".into());
        }
        let projection=if let Some(scope)=case.get("projectionOptimality"){
            json!({"baseline":projection_optimality(&common,&left,scope,b)?,
                "candidate":projection_optimality(&common,&right,scope,b)?})
        }else{Value::Null};
        let d18=d18_case(case)?.map(|role|d18_independent_pair(role,&common,&left,&right,&case["rankBoundary"],b)).transpose()?;
        let boundary=if let Some(pair)=&d18{
            json!({"baseline":pair["baseline"],"candidate":pair["candidate"]})
        }else if let Some(scope)=case.get("rankBoundary"){
            json!({"baseline":rank_boundary(&common,&left,scope,b)?,"candidate":rank_boundary(&common,&right,scope,b)?})
        }else{Value::Null};
        let worked=d17_role.map(|role|worked_d17::measured_case(role,case,&common,&right,&projection["candidate"],b)).transpose()?;
        let mut context=json!({"baseline":left,"candidate":right,"case":case,"revision":scorer.source.revision()});
        context["workedD17"]=json!(worked);
        context["rankBoundary"]=boundary.clone();
        context["d18Alternative"]=json!(d18);
        context["projectionOptimality"]=projection.clone();
        // The candidate has already finished and its session is closed before
        // protected scorer inputs are bound. Truth is never in its request.
        context["truthRevision"]=plan["releasePolicy"]["truth_revision"].clone();
        context["evidence"]=self.learning_evidence(configuration,plan,operative::field(case,"evidenceId")?,false,b)?;
        let inputs=bind(&case["scorerInputs"],&context,b,0)?;
        let result=self.learning_call(&scorer,&json!({"operation":case["scorerOperation"],"revision":scorer.source.revision(),"inputs":inputs,
            "seed":case["scorerSeed"]}),configuration,b,cancel)?;
        let judged=&result["result"];
        if judged["case"]!=case["id"]||judged["baselineRevision"]!=baseline||judged["candidateRevision"]!=candidate["revision"]||
            judged["independent"]!=true||!judged["exactResults"].is_object()||judged["observations"].as_array().is_none_or(Vec::is_empty){
            return Err("E_EVIDENCE: independent scorer omitted exact case/source/metric observations".into());
        }
        metrics(case,&judged["observations"],true)?;
        let mut observations=judged["observations"].clone();
        let runtime_measured=if let Some(pair)=pairing.as_ref(){
            if pair.losses(&left["timing"],&right["timing"]).is_ok(){
                apply_runtime_pair(pair,&left["timing"],&right["timing"],&mut observations)?;
                true
            }else{false}
        }else{true};
        let pair_scope=pair_scope(plan,state,case,sealed,b)?;
        let mut exact_results=judged["exactResults"].clone();
        // These evidence keys are written only by their native observers.
        // An independent scorer still cannot substitute a boolean for them.
        let map=exact_results.as_object_mut().ok_or("E_EVIDENCE: exact matched learning instruments")?;
        map.remove("native-weighted-projection-optimality");
        map.remove("native-rank-boundary");
        map.remove(NATIVE_DOMAIN_COMPATIBILITY);
        map.remove(worked_d17::WORKED_CHECK);
        map.remove(D18_EXACT);
        if generic_rejection.is_some(){exact_results[NATIVE_DOMAIN_COMPATIBILITY]=Value::Bool(false);}
        if let Some(worked)=&worked{exact_results[worked_d17::WORKED_CHECK]=worked["independentlyEstablished"].clone();}
        if let Some(pair)=&d18{exact_results[D18_EXACT]=pair["passed"].clone();}
        if !boundary.is_null(){
            exact_results["native-rank-boundary"]=boundary["candidate"]["nativeRankBoundaryEstablished"].clone();
        }
        if case.get("projectionOptimality").is_some(){
            let actual=&projection["candidate"]["independentlyOptimalUnderFrozenTolerance"];
            exact_results["native-weighted-projection-optimality"]=if learned_projector::requires_d18(plan){
                json!(actual==&Value::Bool(true)&&projection["baseline"]["independentlyOptimalUnderFrozenTolerance"]==true)
            }else{actual.clone()};
        }
        let value=json!({"case":case["id"],"independentGroup":case["independentGroup"],"family":case["family"],"sealed":sealed,
            "pairScope":pair_scope,"completed":judged["completed"]==true&&runtime_measured,"exactResults":exact_results,
            "projectionOptimality":projection,"rankBoundary":boundary,"runtimePair":case["runtimePair"],
            "runtimeMeasured":pairing.as_ref().map(|_|runtime_measured),"observations":observations,
            "candidateDomainRejection":right["domainRejection"],"workedD17":worked,"d18Alternative":d18,
            "baselineWork":left["observedWork"],"candidateWork":right["observedWork"],"baselineTiming":left["timing"],"candidateTiming":right["timing"],
            "baselineResultDigest":operative::digest("learning-actual-invocation",&left)?,"candidateResultDigest":operative::digest("learning-actual-invocation",&right)?,
            "evidenceDigest":context["evidence"]["sourceDigest"],"equalInvocationBudget":fixed,
            "scorer":{"namespace":scorer.source.namespace(),"revision":scorer.source.revision(),"mechanism":result["mechanism"],"receipt":result["receipt"]}});
        b.output(&value)?;Ok(value)
    }
    pub(super) fn d18_replay_rollback_case(&self,configuration:&Value,plan:&Value,state:&Value,case:&Value,b:&mut Budget<'_>,cancel:&Arc<AtomicBool>)->Result<Value>{
        let kind=d18_case(case)?.ok_or("E_EVIDENCE: exact protected D18 replay case")?;
        let owner=operative::field(state,"owner")?;
        let rollback=&state["rollback"];
        let baseline=operative::field(state,"baseline")?;
        let candidate=operative::field(&state["candidate"],"revision")?;
        let current=operative::field(rollback,"revision")?;
        let public=case["publicEvidenceId"].as_str().map(|id|self.learning_evidence(configuration,plan,id,true,b)).transpose()?;
        let _public=public.as_ref().map(|v|self.reserve_external(crate::native_program::value_bytes(v,b.limits.memory_bytes,0)?)).transpose()?;
        let common=paired_source_inputs(&case["inputs"],&case["id"],public,b)?;
        let _common=self.reserve_external(crate::native_program::value_bytes(&common,b.limits.memory_bytes,0)?.checked_mul(2)
            .ok_or("E_LIMIT: exact D18 replay operands")?)?;
        let operate=|revision:&str,manifest:Option<&Value>,b:&mut Budget<'_>|->Result<Value>{
            let(child,_memory)=self.cycle_child(&self.path,revision,configuration,b)?;
            let chunk=child.source.reader.commit().manifest_digest.to_string();
            if child.source.namespace()!=owner||manifest.is_some_and(|pin|pin!=&json!(chunk)){
                return Err("E_INTEGRITY: D18 historical ordinary invocation reopened another signed lineage".into());
            }
            let mut input=common.clone();if input.get("revision").is_some(){input["revision"]=json!(revision);}
            let mut measured=configuration.clone();measured["perCallBudget"]=serde_json::to_value(self.cycle_limits(configuration,b)?)?;
            let result=self.learning_call(&child,&json!({"operation":D18_OPERATION,"revision":revision,"inputs":input,
                "seed":case["seed"]}),&measured,b,cancel.clone())?;
            let mechanism=child.source.reader.manifest().manifest.exports.get(D18_OPERATION)
                .ok_or("E_UNAVAILABLE: D18 exact historical projector export")?;
            if result["mechanism"]!=mechanism.object.to_string(){return Err("E_INTEGRITY: actual D18 replay invoked another operative export".into());}
            Ok(json!({"manifestChunk":chunk,"observedWork":work(&result)?,"invocation":result}))
        };
        let old=operate(baseline,Some(&rollback["baselineManifestChunk"]),b)?;
        let _old=self.reserve_external(crate::native_program::value_bytes(&old,b.limits.memory_bytes,0)?)?;
        let new=operate(candidate,Some(&state["candidate"]["manifestChunk"]),b)?;
        let _new=self.reserve_external(crate::native_program::value_bytes(&new,b.limits.memory_bytes,0)?)?;
        let active=operate(current,None,b)?;
        let scope=&case["rankBoundary"];
        let paired=d18_independent_pair(kind,&common,&old,&new,scope,b)?;
        let restored=rank_boundary(&common,&active,scope,b)?;
        if paired["passed"]!=true||restored["nativeRankBoundaryEstablished"]!=true||
            old["invocation"]["mechanism"]!=active["invocation"]["mechanism"]||
            old["invocation"]["result"]!=active["invocation"]["result"]{
            return Err("E_EVIDENCE: active rolled-back D18 ordinary projector does not restore exact historical service".into());
        }
        let mut witness=json!({"case":kind,"baseline":baseline,"candidate":candidate,"active":current,
            "baselineInvocation":operative::digest("learning-actual-invocation",&old)?,
            "candidateInvocation":operative::digest("learning-actual-invocation",&new)?,
            "activeInvocation":operative::digest("learning-actual-invocation",&active)?,
            "projector":active["invocation"]["mechanism"],"actualRestoredService":true});
        if kind=="near-singular"{
            witness["publicNearSingularSolution"]=new["invocation"]["result"]["solution"].clone();
        }
        Ok(witness)
    }
    pub(super) fn learning_d17_operate_released(&self,configuration:&Value,plan:&Value,state:&Value,case:&Value,b:&mut Budget<'_>,cancel:Arc<AtomicBool>)->Result<Value>{
        let revision=operative::field(&state["candidate"],"revision")?;
        let owner=operative::field(state,"owner")?;
        let operation=operative::field(case,"operation")?;
        let public=case["publicEvidenceId"].as_str().map(|id|self.learning_evidence(configuration,plan,id,true,b)).transpose()?;
        let _public=public.as_ref().map(|value|self.reserve_external(crate::native_program::value_bytes(value,b.limits.memory_bytes,0)?)).transpose()?;
        let mut common=paired_source_inputs(&case["inputs"],&case["id"],public,b)?;
        if common.get("revision").is_some(){common["revision"]=json!(revision);}
        let _inputs=self.reserve_external(crate::native_program::value_bytes(&common,b.limits.memory_bytes,0)?.checked_mul(2)
            .ok_or("E_LIMIT: actual D17 published operation inputs")?)?;
        let(child,_child)=self.cycle_child(&self.path,revision,configuration,b)?;
        let mut fixed=configuration.clone();fixed["perCallBudget"]=serde_json::to_value(self.cycle_limits(configuration,b)?)?;
        if child.source.namespace()!=owner||child.source.reader.commit().manifest_digest.to_string()!=state["candidate"]["manifestChunk"]{
            return Err("E_INTEGRITY: reopened D17 active signed manifest differs from the independently approved artifact".into());
        }
        let export=child.source.reader.manifest().manifest.exports.get(operation)
            .ok_or("E_UNAVAILABLE: final D17 mechanism is not callable on the released file")?;
        let invocation=self.learning_call(&child,&json!({"operation":operation,"revision":revision,"inputs":common,
            "seed":case["seed"]}),&fixed,b,cancel)?;
        if invocation["mechanism"]!=export.object.to_string(){return Err("E_INTEGRITY: actual D17 native invocation resolved to another export".into());}
        let replay=json!({"observedWork":work(&invocation)?,"invocation":invocation});
        let projection=projection_optimality(&common,&replay,&case["projectionOptimality"],b)?;
        let worked=worked_d17::measured_case("unseen",case,&common,&replay,&projection,b)?;
        if worked["independentlyEstablished"]!=true{
            return Err("E_EVIDENCE: released D17 ordinary invocation failed the independent unseen weighted affine check".into());
        }
        // Only digests and non-sensitive operation identity cross this surface.
        // Neither the protected scorer's truth nor the operands are returned.
        Ok(json!({"namespace":owner,"revision":revision,"manifestChunk":state["candidate"]["manifestChunk"],
            "operation":operation,"mechanism":replay["invocation"]["mechanism"],"performed":true,
            "actualInvocationDigest":operative::digest("learning-actual-invocation",&replay)?,
            "work":replay["observedWork"],"independentWeightedOptimality":true}))
    }
    pub(super) fn learning_development(&self,configuration:&Value,plan:&Value,state:&Value,b:&mut Budget<'_>)->Result<Value>{
        let results=state["developmentResults"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVALUATION: actual development observations required")?;
        let cases=plan["development"]["cases"].as_array().ok_or("E_TYPE: frozen development cases")?;
        if cases.len()!=results.len(){return Err("E_PENDING: incomplete development comparison".into());}
        let partition:operative::evolution::Partition=serde_json::from_value(plan["partition"].clone())?;
        let remembered:BTreeSet<String>=serde_json::from_value(state["episodeGroups"].clone())?;
        let mut base_loss=0.0;let mut candidate_loss=0.0;let mut base_work=0.0;let mut candidate_work=0.0;let mut observations=0u64;let mut exact=true;let mut untouched=false;
        for(case,result)in cases.iter().zip(results){
            b.charge(1,0)?;
            validate_retained_pair(plan,state,case,result,false,&partition,b)?;
            exact&=result["completed"]==true;
            metrics(case,&result["observations"],true)?;
            for name in plan["releasePolicy"]["exact_checks"].as_array().ok_or("E_TYPE: protected exact predicates")?{
                let name=name.as_str().ok_or("E_TYPE: exact predicate")?;
                if assigned_exact(case,name){exact&=result["exactResults"][name]==true;}
            }
            for row in result["observations"].as_array().ok_or("E_TYPE: measured development loss")?{
                base_loss+=finite(&row["baseline_loss"])?;candidate_loss+=finite(&row["candidate_loss"])?;observations+=1;
            }
            base_work+=result["baselineWork"].as_u64().ok_or("E_EVIDENCE: baseline measured work")? as f64;
            candidate_work+=result["candidateWork"].as_u64().ok_or("E_EVIDENCE: candidate measured work")? as f64;
            untouched|=case["untouchedRelatedTask"]==true&&!state["episodeFamilies"].as_array().is_some_and(|families|families.contains(&case["family"]))&&
                source_groups(&partition,operative::field(case,"evidenceId")?,b)?.is_disjoint(&remembered);
        }
        if observations==0{return Err("E_EVALUATION: no actual independent development loss".into());}
        base_loss/=observations as f64;candidate_loss/=observations as f64;base_work/=results.len()as f64;candidate_work/=results.len()as f64;
        let baseline=memory::open_reader(&self.path,Some(operative::field(state,"baseline")?),false,&self.trust,0,b)?;
        let before=description(&baseline,&plan["descriptionOperations"],&plan["descriptionKindWeights"],b)?;
        drop(baseline);
        let candidate=memory::open_reader(Path::new(operative::field(&state["candidate"],"candidateFile")?),Some(operative::field(&state["candidate"],"revision")?),false,&self.trust,0,b)?;
        let after=description(&candidate,&plan["descriptionOperations"],&plan["descriptionKindWeights"],b)?;
        let development=&plan["development"];let loss=finite(&development["lossWeight"])?;let work=finite(&development["workWeight"])?;let size=finite(&development["descriptionWeight"])?;
        if loss+work+size<=0.0{return Err("E_EVALUATION: frozen development criterion has no measured objective".into());}
        let old=size*finite(&before["weightedBytes"])?+work*base_work+loss*base_loss;
        let new=size*finite(&after["weightedBytes"])?+work*candidate_work+loss*candidate_loss;
        if !old.is_finite()||!new.is_finite(){return Err("E_EVALUATION: nonfinite measured development criterion".into());}
        let accepted=exact&&untouched&&old-new>=finite(&development["minimumGain"])?&&old>new&&base_loss-candidate_loss>=finite(&development["minimumLossGain"])?;
        Ok(json!({"accepted":accepted,"exactPredicates":exact,"untouchedRelatedTask":untouched,"baselineObjective":old,"candidateObjective":new,
            "gain":old-new,"baselineLoss":base_loss,"candidateLoss":candidate_loss,"baselineMeanWork":base_work,"candidateMeanWork":candidate_work,
            "baselineDescription":before,"candidateDescription":after,"frozenCriteria":development,
            "independentProtectedEvaluationStillRequired":true,"canonicalPublication":false}))
    }
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn producer_arguments_only_observe_shared_public_case_evidence(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:100000,read_bytes:100000,output_bytes:100000,memory_bytes:1<<20,depth:32,branches:100},&cancel);
        let case=json!("practice-held-out");let evidence=json!({"publicFact":"new source"});
        let arguments=json!({"condition":{"$observed":"/evidence/publicFact"},"trial":{"$observed":"/case"},"revision":{"$observed":"/baselineRevision"}});
        assert_eq!(paired_source_inputs(&arguments,&case,Some(evidence.clone()),&mut b).unwrap(),
            json!({"condition":"new source","trial":"practice-held-out","revision":null}));
        for pointer in ["/baselineRevision","/candidateRevision","/truthRevision","/truth"]{
            let arguments=json!({"nested":[{"$observed":pointer}]});
            assert!(paired_source_inputs(&arguments,&case,Some(evidence.clone()),&mut b).is_err());
        }
        assert!(paired_source_inputs(&json!([]),&case,None,&mut b).is_err());
    }
    #[test]fn resumed_pair_rejects_another_plan_source_or_arm(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:100000,read_bytes:100000,output_bytes:100000,memory_bytes:1<<20,depth:32,branches:100},&cancel);
        let state=json!({"id":"learning-case","owner":"owned-file","baseline":"1".repeat(64),
            "candidate":{"revision":"2".repeat(64)},"planDigest":"3".repeat(64)});
        let plan=json!({"evaluatorNamespace":"independent","releasePolicy":{"evaluator_revision":"4".repeat(64)}});
        let case=json!({"id":"holdout","evidenceId":"original","independentGroup":"source-one","family":"contact"});
        let prior=pair_scope(&plan,&state,&case,true,&mut b).unwrap();
        let mut changed=state.clone();changed["candidate"]["revision"]=json!("5".repeat(64));
        assert_ne!(pair_scope(&plan,&changed,&case,true,&mut b).unwrap(),prior);
        changed=state.clone();changed["planDigest"]=json!("6".repeat(64));
        assert_ne!(pair_scope(&plan,&changed,&case,true,&mut b).unwrap(),prior);
        let mut other=case.clone();other["evidenceId"]=json!("substituted-original");
        assert_ne!(pair_scope(&plan,&state,&other,true,&mut b).unwrap(),prior);
        assert_ne!(pair_scope(&plan,&state,&case,false,&mut b).unwrap(),prior);
        changed["candidate"]["revision"]=changed["baseline"].clone();
        assert!(pair_scope(&plan,&changed,&case,true,&mut b).is_err());
    }
    #[test]fn partial_protected_scores_never_create_independent_promotion_groups(){
        let case=json!({"independentGroup":"independent-work","metrics":[{"metric":"rank","stratum":"near-boundary"}]});
        let mut result=json!({"completed":false,"observations":[{"metric":"rank","stratum":"near-boundary",
            "baseline_loss":0.95,"candidate_loss":0.} ]});
        let mut included=Vec::new();
        append_completed_pair(&case,&result,&mut included).unwrap();
        assert!(included.is_empty());
        result["completed"]=json!(true);
        append_completed_pair(&case,&result,&mut included).unwrap();
        assert_eq!(included.len(),1);
        assert_eq!(included[0]["independent_group"],"independent-work");
    }
    #[test]fn weighted_contact_requires_actual_primal_and_stationarity_not_small_rank_residual(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:100000,read_bytes:100000,output_bytes:100000,memory_bytes:1<<20,depth:32,branches:100},&cancel);
        let input=json!({"initial":[0.03,0.01],"weights":[4.,1.],"A":[[1.,-1.]],"right":[0.01]});
        let scope=json!({"initial":"/initial","weights":"/weights","relations":"/A","rightHand":"/right",
            "solution":"/invocation/result/solution","multipliers":"/invocation/result/lambda",
            "maximumFeasibility":1e-10,"maximumStationarity":1e-10});
        let measured=|z,lambda|json!({"invocation":{"result":{"solution":z,"lambda":[lambda]}}});
        let expected=projection_optimality(&input,&measured([0.028,0.018],0.008),&scope,&mut b).unwrap();
        assert_eq!(expected["independentlyOptimalUnderFrozenTolerance"],true);
        assert!((expected["weightedChangeCost"].as_f64().unwrap()-0.00004).abs()<1e-15);
        let feasible_but_not_minimal=projection_optimality(&input,&measured([0.027,0.017],0.007),&scope,&mut b).unwrap();
        assert_eq!(feasible_but_not_minimal["independentlyOptimalUnderFrozenTolerance"],false);
        let observed_without_self_certificate=json!({"invocation":{"result":{"solution":[0.028,0.018]}}});
        let independently_derived=projection_optimality(&input,&observed_without_self_certificate,&scope,&mut b).unwrap();
        assert_eq!(independently_derived["dualOrigin"],"independent-single-relation-elimination");
        assert_eq!(independently_derived["independentlyOptimalUnderFrozenTolerance"],true);
        assert_eq!(projection_optimality(&input,&json!({}),&scope,&mut b).unwrap()["independentlyOptimalUnderFrozenTolerance"],false);
    }
    #[test]fn guarded_rank_boundary_observes_actual_rejection_or_independent_solution(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:100000,read_bytes:100000,output_bytes:100000,memory_bytes:1<<20,depth:32,branches:100},&cancel);
        let scope=json!({"matrix":"/system","rightHand":"/right","solution":"/invocation/result/solution",
            "outcome":"/invocation/result/state","branch":"/invocation/result/branch","acceptedOutcome":"accepted",
            "rejectedOutcome":"rank-rejected","requiredBranch":"guarded-rank","relativeDeterminantBoundary":1e-10,"maximumPositionError":1e-4});
        let near=json!({"system":[[1.,-1.],[1.,-0.99999999]],"right":[0.,1e-9]});
        let dropped=json!({"system":[[1.,-1.],[1.,-1.]],"right":[0.,1e-9]});
        let actual=|state,branch,solution|json!({"invocation":{"result":{"state":state,"branch":branch,"solution":solution}}});
        let accurate=actual("accepted","guarded-rank",json!([0.1,0.1]));
        let rejected=actual("rank-rejected","guarded-rank",Value::Null);
        let fabricated=actual("accepted","guarded-rank",json!([0.2,0.]));
        assert_eq!(rank_boundary(&near,&accurate,&scope,&mut b).unwrap()["nativeRankBoundaryEstablished"],true);
        assert_eq!(rank_boundary(&near,&fabricated,&scope,&mut b).unwrap()["nativeRankBoundaryEstablished"],false);
        assert_eq!(rank_boundary(&dropped,&accurate,&scope,&mut b).unwrap()["nativeRankBoundaryEstablished"],false);
        assert_eq!(rank_boundary(&dropped,&rejected,&scope,&mut b).unwrap()["nativeRankBoundaryEstablished"],true);
        assert_eq!(rank_boundary(&near,&rejected,&scope,&mut b).unwrap()["nativeRankBoundaryEstablished"],false);
    }
    #[test]fn exact_native_checks_apply_to_frozen_related_cases_but_never_pass_without_one(){
        let plain=json!({"metrics":[]});
        let rank=json!({"rankBoundary":{"matrix":"/A"}});
        assert!(!assigned_exact(&plain,"native-rank-boundary"));
        assert!(assigned_exact(&rank,"native-rank-boundary"));
        assert!(assigned_exact(&plain,"ordinary-universal-check"));
        let mut plan=json!({"releasePolicy":{"exact_checks":["native-rank-boundary"]},
            "development":{"cases":[rank.clone(),plain.clone()]},"sealed":{"cases":[plain]}});
        assert!(check_native_exact_coverage(&plan).is_err());
        plan["sealed"]["cases"].as_array_mut().unwrap().push(rank);
        assert!(check_native_exact_coverage(&plan).is_ok());
    }
    #[test]fn runtime_score_comes_from_bounded_clock_not_scorer_or_shared_cpu(){
        let case=json!({"runtimePair":{"metric":"speed","stratum":"near-rank","clock":"thread-cpu",
            "order":"candidate-first","maximumNanoseconds":10000}});
        let pair=frozen_runtime_pair(&case).unwrap().unwrap();
        let mut rows=json!([{"metric":"speed","stratum":"near-rank","baseline_loss":0.1,"candidate_loss":0.999}]);
        let left=json!({"thread_cpu_nanos":9000,"process_cpu_nanos":9999});
        let right=json!({"thread_cpu_nanos":5000,"process_cpu_nanos":9999});
        apply_runtime_pair(&pair,&left,&right,&mut rows).unwrap();
        assert_eq!(rows[0]["baseline_loss"],0.9);
        assert_eq!(rows[0]["candidate_loss"],0.5);
        assert!(!pair.baseline_first);
        assert!(apply_runtime_pair(&pair,&left,&json!({"thread_cpu_nanos":10001}),&mut rows).is_err());
    }
    #[test]fn actual_native_rejection_must_bind_one_protected_nonpromotion_case(){
        let plain=json!({"metrics":[]});
        let negative=json!({"candidateDomainRejection":{"code":"E_PREDICATE","marker":"actual-solver-domain"}});
        let mut plan=json!({"releasePolicy":{"exact_checks":[NATIVE_DOMAIN_COMPATIBILITY]},
            "development":{"cases":[plain.clone()]},"sealed":{"cases":[negative.clone()]}});
        assert!(check_native_exact_coverage(&plan).is_ok());
        assert!(!assigned_exact(&plain,NATIVE_DOMAIN_COMPATIBILITY));
        assert!(assigned_exact(&negative,NATIVE_DOMAIN_COMPATIBILITY));
        plan["development"]["cases"]=json!([negative]);
        assert!(check_native_exact_coverage(&plan).is_err());
    }
    #[test]fn dense_affine_witness_requires_independent_positive_definiteness(){
        let cancel=AtomicBool::new(false);
        let mut b=Budget::new(Limits{work:100000,read_bytes:100000,output_bytes:100000,memory_bytes:1<<20,depth:32,branches:100},&cancel);
        let mut input=json!({"initial":[0.03,0.01],"weights":[[4.,1.],[1.,2.]],"A":[[1.,-1.]],"right":[0.01]});
        let scope=json!({"initial":"/initial","weights":"/weights","relations":"/A","rightHand":"/right",
            "solution":"/invocation/result/solution","multipliers":"/invocation/result/lambda",
            "maximumFeasibility":1e-10,"maximumStationarity":1e-10});
        let actual=json!({"invocation":{"result":{"solution":[0.02625,0.01625],"lambda":[0.00875]}}});
        let witness=projection_optimality(&input,&actual,&scope,&mut b).unwrap();
        assert_eq!(witness["independentlyOptimalUnderFrozenTolerance"],true);
        assert_eq!(witness["weightAuthority"],"independent-outward-SPD-enclosure");
        let cost=witness["weightedChangeCost"].as_f64().unwrap();
        assert!((cost-0.00004375).abs()<1e-15);
        input["weights"]=json!([[1.,2.],[2.,1.]]);
        assert!(projection_optimality(&input,&actual,&scope,&mut b).is_err());
    }
    #[test]fn omitted_or_repeated_metric_never_becomes_complete_coverage(){
        let case=json!({"metrics":[{"metric":"identity","stratum":"occluded"},{"metric":"structure","stratum":"all"}]});
        let complete=json!([{"metric":"identity","stratum":"occluded","baseline_loss":0.4,"candidate_loss":0.3},
            {"metric":"structure","stratum":"all","baseline_loss":0.2,"candidate_loss":0.1}]);
        assert!(metrics(&case,&complete,true).is_ok());
        assert!(metrics(&case,&json!([complete[0]]),true).is_err());
        assert!(metrics(&case,&json!([complete[0],complete[0],complete[1]]),true).is_err());
        let mut changed=complete;changed[1]["stratum"]=json!("easy-only");assert!(metrics(&case,&changed,true).is_err());
    }
    #[test]fn independent_grouping_traces_a_shared_ancestor_not_just_example_ids(){
        let evidence=|id:&str,source:&str,parents:BTreeSet<String>|operative::evolution::Evidence{id:id.into(),kind:operative::evolution::EvidenceKind::Observation,
            source_digest:source.into(),provenance_group:format!("provenance-{id}"),derived_from:parents,subject_groups:BTreeSet::from([format!("subject-{id}")]),
            rights:json!({"evaluate":true}),instrument:Value::Null,coordinate_or_time:Value::Null,uncertainty:Value::Null,scope:"quality".into()};
        let partition=operative::evolution::Partition{construction:BTreeSet::new(),development:BTreeSet::new(),sealed:BTreeSet::new(),
            evidence:BTreeMap::from([("root".into(),evidence("root","source-root",BTreeSet::new())),
                ("a".into(),evidence("a","source-a",BTreeSet::from(["root".into()]))),("b".into(),evidence("b","source-b",BTreeSet::from(["root".into()])))]),
            evaluator_revision:"frozen-evaluator".into(),policy_revision:"frozen-policy".into()};
        let cancel=AtomicBool::new(false);let mut budget=Budget::new(Limits::default(),&cancel);
        let a=source_groups(&partition,"a",&mut budget).unwrap();let b=source_groups(&partition,"b",&mut budget).unwrap();
        assert!(!a.is_disjoint(&b));assert!(a.contains("source:source-root"));assert!(b.contains("subject:subject-root"));
    }
}
