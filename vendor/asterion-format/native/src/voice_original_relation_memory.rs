//! Causal relational memory for independently generated original vocal scores.
//! The acquired decoder remains the only source of notes. This small adaptive
//! model learns distributions of relative motion and clock relationships from
//! already selected phrases, without retaining any literal pitch sequence,
//! lyrics, source recording, or score events. It only compares alternatives;
//! no artistic quality or owner approval is inferred.
use crate::Result;
use serde_json::{json,Value};

const SIDE:usize=5;
const STATES:usize=SIDE*SIDE;
const EDGES:usize=STATES*STATES;
#[derive(Clone,Debug)]
pub(super) struct Memory{
    through:u64,observed_phrases:u64,events:u64,states:[u64;STATES],
    local:Vec<u64>,boundary:Vec<u64>,last:Option<usize>,
}
impl Default for Memory{
    fn default()->Self{Self{through:0,observed_phrases:0,events:0,states:[0;STATES],local:vec![0;EDGES],boundary:vec![0;EDGES],last:None}}
}
fn integer(v:&Value)->Result<u64>{v.as_u64().ok_or_else(||"E_INTEGRITY: exact original relation count".into())}
fn sum(rows:&[u64])->Result<u64>{rows.iter().try_fold(0u64,|a,n|a.checked_add(*n).ok_or_else(||"E_LIMIT: cumulative original relation evidence".into()))}
fn increment(n:&mut u64)->Result<()>{*n=n.checked_add(1).ok_or("E_LIMIT: cumulative original relation evidence")?;Ok(())}
fn time(v:&Value)->Result<f64>{
    let n=integer(&v["numerator"])?;let d=integer(&v["denominator"])?;
    if d==0{return Err("E_CLOCK: original relation denominator".into())}
    Ok(n as f64/d as f64)
}
fn axis(x:f64)->usize{
    // Dimensionless ordered movement, not a key/tempo vocabulary. The
    // ranges separate near-stationary, moderate and much larger changes.
    if x< -1.25{0}else if x< -0.35{1}else if x<=0.35{2}else if x<=1.25{3}else{4}
}
#[derive(Clone,Copy)]struct Event{hz:f64,start:f64,width:f64}
fn relations(score:&Value)->Result<Vec<usize>>{
    if score["kind"]!="singing"{return Err("E_EVIDENCE: original scored phrase relation".into())}
    let rows=score["notes"].as_array().filter(|v|!v.is_empty()).ok_or("E_EVIDENCE: original scored phrase note support")?;
    let(mut result,mut prior)=(Vec::with_capacity(rows.len().saturating_sub(1)),None::<Event>);
    for row in rows{
        let hz=row["frequency_hz"].as_f64().filter(|v|v.is_finite()&&*v>0.).ok_or("E_EVIDENCE: original relation pitch")?;
        let start=time(&row["start"])?;let width=time(&row["duration"])?;
        if width<=0.{return Err("E_CLOCK: original relation note width".into())}
        let current=Event{hz,start,width};
        if let Some(old)=prior{
            let span=current.start-old.start;
            // Literal score already receives exact integer-clock admission.
            // Here ratio of current duration to elapsed prior-to-current
            // attack includes an actual intervening rest, if one exists.
            if span<=0.||span+1e-12<old.width{return Err("E_CLOCK: reordered original relation".into())}
            let pitch=4.*libm::log2(current.hz/old.hz);
            let rhythmic=libm::log2(current.width/span);
            if !pitch.is_finite()||!rhythmic.is_finite(){return Err("E_NUMERIC: original relation ratio".into())}
            result.push(axis(pitch)*SIDE+axis(rhythmic));
        }
        prior=Some(current);
    }
    Ok(result)
}
fn sparse(rows:&[u64])->Value{json!(rows.iter().enumerate().filter(|(_,n)|**n!=0).map(|(i,n)|[i as u64,*n]).collect::<Vec<_>>())}
fn restore(v:&Value)->Result<Vec<u64>>{
    let rows=v.as_array().filter(|v|v.len()<=EDGES).ok_or("E_INTEGRITY: original relation sparse extent")?;
    let(mut out,mut prior)=(vec![0;EDGES],None::<usize>);
    for row in rows{
        let pair=row.as_array().filter(|v|v.len()==2).ok_or("E_INTEGRITY: original relation edge fields")?;
        let i=usize::try_from(integer(&pair[0])?)?;
        let count=integer(&pair[1])?;
        if i>=EDGES||count==0||prior.is_some_and(|p|i<=p){return Err("E_INTEGRITY: original relation ordered edges".into())}
        out[i]=count;prior=Some(i);
    }
    Ok(out)
}
impl Memory{
    pub(super) fn open(v:&Value,through:u64)->Result<Self>{
        if v.as_object().is_none_or(|o|o.len()!=7||!o.contains_key("last"))||v["through"]!=through{return Err("E_INTEGRITY: original relation memory extent".into())}
        let observed_phrases=integer(&v["observedPhrases"])?;let events=integer(&v["events"])?;
        if observed_phrases>through||events<observed_phrases{return Err("E_INTEGRITY: original relation phrase support".into())}
        let mut states=[0;STATES];
        for(i,x)in v["states"].as_array().filter(|v|v.len()==STATES).ok_or("E_INTEGRITY: original relation states")?.iter().enumerate(){states[i]=integer(x)?;}
        let local=restore(&v["local"])?;let boundary=restore(&v["boundary"])?;
        if sum(&states)?!=events||sum(&local)?!=events-observed_phrases||sum(&boundary)?>observed_phrases.saturating_sub(1){
            return Err("E_INTEGRITY: original relation observation totals".into())
        }
        let last=if v["last"].is_null(){None}else{
            let n=usize::try_from(integer(&v["last"])?)?;
            if n>=STATES||states[n]==0||through==0{return Err("E_INTEGRITY: original relation boundary state".into())}Some(n)
        };
        // Each actual relation can have at most one incoming and one
        // outgoing edge (either within a phrase or across adjacent phrases).
        for i in 0..STATES{
            let(mut incoming,mut outgoing)=(0u64,0u64);
            for j in 0..STATES{
                incoming=incoming.checked_add(local[j*STATES+i]).and_then(|n|n.checked_add(boundary[j*STATES+i])).ok_or("E_LIMIT: original relation incoming evidence")?;
                outgoing=outgoing.checked_add(local[i*STATES+j]).and_then(|n|n.checked_add(boundary[i*STATES+j])).ok_or("E_LIMIT: original relation outgoing evidence")?;
            }
            if incoming>states[i]||outgoing>states[i]{return Err("E_INTEGRITY: original relation edge exceeds observed support".into())}
        }
        Ok(Self{through,observed_phrases,events,states,local,boundary,last})
    }
    fn wire(&self)->Value{json!({"through":self.through,"observedPhrases":self.observed_phrases,"events":self.events,
        "states":self.states.to_vec(),"local":sparse(&self.local),"boundary":sparse(&self.boundary),"last":self.last})}

    /// Fit/score separation: only selected prior phrases are in this model.
    /// Use a smoothed conditional estimate over the observed marginal and a
    /// bounded likelihood-ratio contrast. Unsupported rows shrink exactly
    /// to the unconditional estimate (neutral), never treating absence as
    /// negative feedback. The original decoder likelihood remains primary.
    fn relation_cost(&self,edges:&[u64],a:usize,z:usize)->f64{
        let n=edges[a*STATES..(a+1)*STATES].iter().map(|n|*n as f64).sum::<f64>();
        if n==0.||self.events==0{return 0.}
        let base=(self.states[z] as f64+1.)/(self.events as f64+STATES as f64);
        // Empirical prior strength increases sublinearly with support.
        // Sparse new contexts therefore borrow the independently observed
        // marginal instead of announcing an absolute musical constraint.
        let prior=(self.events as f64).sqrt().max(1.);
        let conditional=(edges[a*STATES+z]as f64+prior*base)/(n+prior);
        (base-conditional)/(base+conditional)
    }
    pub(super) fn penalty(&self,score:&Value)->Result<f64>{
        let row=relations(score)?;
        let(mut total,mut count)=(0.,0usize);
        for pair in row.windows(2){total+=self.relation_cost(&self.local,pair[0],pair[1]);count+=1;}
        if let (Some(a),Some(z))=(self.last,row.first().copied()){
            total+=self.relation_cost(&self.boundary,a,z);count+=1;
        }
        // Fixed baseline across alternatives, including no resolved context.
        // Learned compatible movement can lower the relation cost; neither
        // static nor unseen sequences are rewarded merely for sparse evidence.
        Ok(0.08*(1.+if count==0{0.}else{(total/count as f64).clamp(-1.,1.)}))
    }
    pub(super) fn updated(&self,score:&Value)->Result<Value>{
        let mut next=self.clone();let row=relations(score)?;
        increment(&mut next.through)?;
        if !row.is_empty(){increment(&mut next.observed_phrases)?;}
        for &i in &row{increment(&mut next.states[i])?;increment(&mut next.events)?;}
        for pair in row.windows(2){increment(&mut next.local[pair[0]*STATES+pair[1]])?;}
        if let (Some(a),Some(z))=(next.last,row.first().copied()){increment(&mut next.boundary[a*STATES+z])?;}
        next.last=row.last().copied();Ok(next.wire())
    }
}
#[cfg(test)]mod tests{
    use super::*;
    fn fixture(base:f64,offsets:&[f64],steps:&[u64],scale:u64)->Value{
        let mut at=0;
        json!({"kind":"singing","notes":offsets.iter().zip(steps).map(|(pitch,width)|{
            let samples=width*scale;
            let row=json!({"start":{"numerator":at,"denominator":32000},"duration":{"numerator":samples,"denominator":32000},
                "frequency_hz":base*libm::exp2(pitch/12.)});
            at+=samples;row
        }).collect::<Vec<_>>()})
    }
    #[test]fn learned_movement_discriminates_unseen_order_at_new_register_and_clock()->Result<()>{
        // Scalar original abstract score evidence only. Fit ordered relative
        // displacement/clock on one set of phrases, then independently score
        // unfamiliar register, durations and a longer held cardinality.
        let train=[0.,3.,0.,3.,0.,3.,0.];
        let clock=[20,40,20,40,20,40,20];
        let mut m=Memory::default();
        for i in 0..12{m=Memory::open(&m.updated(&fixture(137.+i as f64*2.,&train,&clock,10+i))?,i+1)?;}
        let held=[0.,3.2,0.,3.2,0.,3.2,0.,3.2,0.];
        let blocked=[0.,3.2,6.4,9.6,12.8,9.6,6.4,3.2,0.];
        let held_clock=[18,31,18,31,18,31,18,31,18];
        let blocked_clock=[18,31,53,91,157,91,53,31,18];
        let mut better=0;let mut gap=0.;
        for i in 0..32{
            let a=fixture(220.+i as f64*2.7,&held,&held_clock,7+i);
            let z=fixture(220.+i as f64*2.7,&blocked,&blocked_clock,7+i);
            let left=relations(&a)?;let right=relations(&z)?;
            // Identical joint movement/clock histogram: discrimination
            // can only use ordered relationships, not independent bins.
            let mut l=left;let mut r=right;
            l.sort_unstable();r.sort_unstable();assert_eq!(l,r);
            let a=m.penalty(&a)?;let z=m.penalty(&z)?;
            better+=usize::from(a<z);gap+=z-a;
        }
        println!("original relation held order pairs {better}/32; mean bounded score separation {}",gap/32.);
        assert_eq!(better,32);assert!(gap/32.>0.02);
        let wire=m.wire();assert_eq!(wire,Memory::open(&wire,12)?.wire());
        let mut tampered=wire.clone();tampered["local"][0][1]=json!(u64::MAX);
        assert!(Memory::open(&tampered,12).is_err());
        let prior=Memory::default();assert_eq!(prior.penalty(&fixture(211.,&held,&held_clock,9))?,0.08);
        Ok(())
    }
    #[test]fn unresolved_single_note_breaks_cross_phrase_relation_without_prediction_feedback()->Result<()>{
        let a=fixture(180.,&[0.,3.,0.],&[10,20,10],10);
        let empty=fixture(187.,&[0.],&[15],10);
        let mut m=Memory::open(&Memory::default().updated(&a)?,1)?;
        let wire=m.wire();
        let _=m.penalty(&a)?;assert_eq!(wire,m.wire());
        m=Memory::open(&m.updated(&empty)?,2)?;
        assert!(m.last.is_none());assert_eq!(m.observed_phrases,1);
        m=Memory::open(&m.updated(&a)?,3)?;
        assert_eq!(sum(&m.boundary)?,0);assert_eq!(m.events,4);Ok(())
    }
}
