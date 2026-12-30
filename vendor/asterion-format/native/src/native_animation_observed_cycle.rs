//! Read-only assessment of repeated local pose curves in one exact retained
//! native GLB. This is measured source evidence, never K06 admission, physical
//! capture, contact inference or cross-body validation.
use super::*;
use crate::{owned_spatial_rotation as rotation,owned_spatial_translation as travel};

const EPS:f64=32.*f32::EPSILON as f64;
enum Keys{Rotation(Vec<[f32;4]>),Travel(Vec<[f32;3]>)}
struct Curve{node:usize,times:Vec<f32>,frames:Vec<usize>,keys:Keys,extent:f64,step:bool}
impl Curve{
    fn at(&self,frame:f64,fps:usize)->Result<Vec<f64>>{
        // Preserve actual accessor knot values at their exact retained
        // portable times; only compare interpolated phases in between.
        let t=if frame.fract()==0.{
            self.frames.binary_search(&(frame as usize)).ok().map_or(frame/fps as f64,|i|f64::from(self.times[i]))
        }else{frame/fps as f64};
        let scheme=if self.step{"STEP"}else{"LINEAR"};
        match &self.keys{
            Keys::Rotation(v)=>Ok(rotation::sample_checked(&self.times,v,scheme,t,1)?.to_vec()),
            Keys::Travel(v)=>Ok(travel::sample_checked(&self.times,v,scheme,t,1)?.to_vec()),
        }
    }
    fn error(&self,a:&[f64],z:&[f64])->f64{
        match &self.keys{
            Keys::Rotation(_)=>{
                let sign=if a.iter().zip(z).map(|(x,y)|x*y).sum::<f64>()<0.{-1.}else{1.};
                a.iter().zip(z).map(|(x,y)|(x-sign*y).abs()).fold(0.,f64::max)
            },
            Keys::Travel(_)=>a.iter().zip(z).map(|(x,y)|(x-y).abs()/self.extent).fold(0.,f64::max),
        }
    }
    fn kind(&self)->&'static str{match &self.keys{Keys::Rotation(_)=>"rotation",Keys::Travel(_)=>"translation"}}
    fn same_key(&self,a:usize,z:usize)->bool{
        match &self.keys{
            Keys::Rotation(v)=>v[a]==v[z]||v[a].iter().zip(v[z]).all(|(a,z)|*a== -z),
            Keys::Travel(v)=>v[a]==v[z],
        }
    }
    /// Exact binary32 floor/ceil bracketing is one presentation sample,
    /// not two independent observations. A redundant terminal duration
    /// hold is outside the repeated observation and must equal the final
    /// actual presented value. Never merge conflicting source keys.
    fn complete_clock(&self,count:usize)->bool{
        let final_frame=count-1;
        if self.frames.first()!=Some(&0)||!self.frames.contains(&final_frame)||
            self.frames.last().is_none_or(|&f|f>count)||self.times.windows(2).any(|p|p[0]>=p[1])||
            self.frames.windows(2).enumerate().any(|(i,p)|p[0]>p[1]||((p[0]==p[1]||p[1]==count)&&!self.same_key(i,i+1))){
            return false;
        }
        true
    }
}
/// Key clocks must actually be portable E04 frame clock values, not a rounded
/// inferred clock or a stretched source. Sparse original keys are retained,
/// so comparison also tests actual original fractional interpolation.
fn frame_of(t:f32,fps:usize,frames:usize)->Option<usize>{
    if !t.is_finite()||t<0.{return None;}
    let x=f64::from(t)*fps as f64;let f=x.round() as usize;
    if f>frames{return None;}
    let exact=f as f64/fps as f64;
    let floor=retarget::clock_portable(exact,false);
    let ceil=retarget::clock_portable(exact,true);
    (t==floor||t==ceil).then_some(f)
}
/// Compare disjoint periods using every actual key boundary from either
/// period and inter-knot probes. This is local numerical phase agreement,
/// not an independent capture or mathematically continuous error bound.
fn assess(curves:&[Curve],frames:usize,fps:usize,b:&mut Numeric,c:&AtomicBool)->Result<Option<Value>>{
    if frames<5||curves.is_empty(){return Ok(None);}
    let intervals=frames-1;
    // Confirm nonstationarity independently of candidate periods.
    let mut moving=false;
    for curve in curves{
        let first=curve.at(0.,fps)?;
        for &f in curve.frames.iter().filter(|&&f|f<frames){b.charge(96,c)?;moving|=curve.error(&first,&curve.at(f as f64,fps)?)>4.*EPS;}
    }
    if !moving{return Ok(None);}
    // Full source extent must consist of at least two entire repetitions.
    // Start with the smallest eligible observed period, not an asserted loop.
    for period in 2..=intervals/2{
        b.charge(1,c)?;if intervals%period!=0{continue;}
        let cycles=intervals/period;let mut proof=Vec::new();let mut passed=true;let mut changed=false;
        for curve in curves{
            let mut phases=BTreeSet::new();phases.insert(0usize);phases.insert(period);
            for &f in curve.frames.iter().filter(|&&f|f<frames){b.charge(8,c)?;phases.insert(f%period);}
            let phases=phases.into_iter().collect::<Vec<_>>();
            let origin=curve.at(0.,fps)?;
            changed|=phases.iter().try_fold(false,|seen,&phase|->Result<bool>{
                b.charge(96,c)?;Ok(seen||curve.error(&origin,&curve.at(phase as f64,fps)?)>4.*EPS)
            })?;
            let mut key_max=0f64;let mut inter_max=0f64;let mut key_checks=0u64;let mut inter_checks=0u64;
            for k in 1..cycles{
                let shift=k*period;
                for &phase in &phases{b.charge(192,c)?;
                    key_max=key_max.max(curve.error(&curve.at(phase as f64,fps)?,&curve.at((shift+phase)as f64,fps)?));key_checks+=1;
                }
                for w in phases.windows(2){
                    for u in [0.25,0.5,0.75]{b.charge(192,c)?;
                        let p=w[0]as f64+u*(w[1]-w[0])as f64;
                        inter_max=inter_max.max(curve.error(&curve.at(p,fps)?,&curve.at(shift as f64+p,fps)?));inter_checks+=1;
                    }
                }
                if key_max>EPS||inter_max>EPS{passed=false;break;}
            }
            if !passed{break;}
            proof.push(json!({"node":curve.node,"path":curve.kind(),"sourceKeys":curve.frames.len(),
                "keyPhaseComparisons":key_checks,"interKnotPhaseComparisons":inter_checks,
                "maximumKeyPhaseError":key_max,"maximumInterKnotPhaseError":inter_max,
                "errorMetric":if curve.kind()=="rotation"{"sign-invariant-unit-quaternion-max-coordinate"}else{"max-local-coordinate-error-relative-to-retained-extent"},
                "localExtent":curve.extent,"trailingDurationHoldExcluded":curve.frames.last()==Some(&frames),"binary32BracketHoldsAreOneObservation":true}));
        }
        if passed&&changed{return Ok(Some(json!({"periodFrames":period,"periodSeconds":[period,fps],
            "observedCompleteCycles":cycles,"sourceIntervals":intervals,"tolerance":EPS,"channels":proof,
            "disjointSourcePhaseComparison":true,"exactAccessorKnotsUsed":true,"interKnotSourceSamplesUsed":true,"independentCapture":false,"continuousErrorBoundEstablished":false})));}
    }
    Ok(None)
}
fn law(curves:&[Curve],rig:&Rig,contexts:&Value,period:usize,fps:usize,proof:&Value,b:&mut Numeric,c:&AtomicBool)->Result<Option<Value>>{
    let mut tracks=Vec::new();
    for curve in curves{
        let Some(binding)=rows(contexts)?.iter().find(|r|r["node"]==curve.node as u64)else{return Ok(None)};
        let joint=&binding["joint"];let slot=rig.joint_index[curve.node].unwrap();
        let parent=rig.joint_parents[slot].map(|p|rig.joints[p]);
        if let Some(p)=parent{
            let Some(parent_binding)=rows(contexts)?.iter().find(|r|r["node"]==p as u64)else{return Ok(None)};
            if joint["parent"]!=parent_binding["joint"]["joint"]{return Ok(None);}
        }else if !joint["parent"].is_null(){return Ok(None);}
        let mut actual_parent=rig.parents[curve.node];
        while actual_parent!=parent{
            let Some(p)=actual_parent else{return Ok(None)};
            if rig.joint_index[p].is_some()||bounded_error(rig.locals[p],identity())>1e-8{return Ok(None);}
            actual_parent=rig.parents[p];
        }
        let rotation_track=curve.kind()=="rotation";
        let rest=rig.animated[curve.node].unwrap();
        let value=|frame:f64|->Result<Vec<f64>>{
            let mut v=curve.at(frame,fps)?;
            if !rotation_track{for(i,z)in v.iter_mut().enumerate(){*z-=rest.translation[i];}}
            Ok(v)
        };
        let first=value(0.)?;let end=value(period as f64)?;
        // Do not turn an approximately closed observation into an exact
        // periodic law by snapping the unknown endpoint. Require the exact
        // seam, allowing only equivalent quaternion sign representation.
        if first!=end&&(!rotation_track||first.iter().zip(&end).any(|(a,z)|*a!= -*z)){return Ok(None);}
        let mut keys=vec![json!({"frame":0,"value":first})];let mut phases=BTreeSet::new();phases.insert(0);phases.insert(period);
        let observed_end=(proof["observedCompleteCycles"].as_u64().unwrap()as usize).checked_mul(period).ok_or("E_LIMIT: actual repeated observation extent")?;
        let mut previous=None;
        for &f in curve.frames.iter().filter(|&&f|f<=observed_end){
            b.charge(96,c)?;if previous==Some(f){continue;}previous=Some(f);
            phases.insert(f%period);if f>0&&f<period{keys.push(json!({"frame":f,"value":value(f as f64)?}));}
        }
        keys.push(json!({"frame":period,"value":end}));
        let mut domain=joint.clone();domain["restQuaternion"]=joint["restRotation"].clone();
        domain["quantity"]=json!(if rotation_track{"joint-local-quaternion"}else{"translation-displacement"});
        let mut track=json!({"system":format!("joint/{}/{}",joint["joint"].as_str().unwrap(),curve.kind()),"node":curve.node,
            "kind":curve.kind(),"domain":domain,"frame":if rotation_track{"body"}else{"parent-local-xyz"},
            "units":if rotation_track{"unit-quaternion-xyzw"}else{"m"},"keys":keys});
        // Independently read the signed representation against original
        // knot and inter-knot samples in each disjoint observed period.
        let phases=phases.into_iter().collect::<Vec<_>>();let mut error=0f64;let mut heldout_error=0f64;let mut heldout=0u64;
        // Rest-link normalized local travel is an additional measured
        // interpretation, not an assertion that a different body has the
        // same motion or physical contacts. Root travel stays in metres.
        let length=norm(rest.translation);
        let relative=!rotation_track&&parent.is_some()&&joint["parent"].as_str().is_some_and(|p|!p.is_empty())&&length.is_finite()&&length>0.;
        let mut normalized_fit=0f64;let mut normalized_held=0f64;let mut normalized_finite=true;
        b.charge((curve.frames.len()as u64).checked_mul(96).ok_or("E_LIMIT: observed rig law validation")?,c)?;
        crate::native_program::rig_cycle_law::validate(&track,period as u64)?;
        let cycles=proof["observedCompleteCycles"].as_u64().unwrap() as usize;
        let mut compare=|phase:f64,cycle:usize|->Result<()>{
            b.charge(256+(curve.frames.len().ilog2() as u64)*64,c)?;
            let predicted=crate::native_program::rig_cycle_law::interpolate_checked(&track,phase,period as u64)?;
            let observed=value((cycle*period)as f64+phase)?;
            let e=if rotation_track{curve.error(&predicted,&observed)}else{
                predicted.iter().zip(&observed).map(|(a,z)|(a-z).abs()/curve.extent).fold(0.,f64::max)
            };
            if cycle==0{error=error.max(e)}else{heldout_error=heldout_error.max(e);heldout+=1;}
            if relative{
                // Compare the normalized representation against actual
                // independent later phase samples, not only its own knots.
                let mut e=0f64;
                for (a,z) in predicted.iter().zip(&observed){
                    let x=a/length;let y=z/length;let d=(x-y).abs();
                    if !x.is_finite()||!y.is_finite()||!d.is_finite(){normalized_finite=false;}
                    else{e=e.max(d);}
                }
                if cycle==0{normalized_fit=normalized_fit.max(e);}
                else{normalized_held=normalized_held.max(e);}
            }
            Ok(())
        };
        for cycle in 0..cycles{
            for &phase in &phases{compare(phase as f64,cycle)?;}
            for w in phases.windows(2){for u in [0.25,0.5,0.75]{compare(w[0]as f64+u*(w[1]-w[0])as f64,cycle)?;}}
        }
        if error>EPS||heldout_error>EPS||heldout==0{return Ok(None);}
        track["sourceLawReadback"]=json!({"maximumFitError":error,"maximumDisjointPhaseError":heldout_error,"heldoutSamples":heldout,"tolerance":EPS,
            "independentCapture":false,"exactSeam":true});
        if relative&&normalized_finite&&normalized_fit<=EPS&&normalized_held<=EPS{
            track["relativeRestTravel"]=json!({"schema":"asterion.measured-nonroot-rest-travel/1","sourceRestLength":length,
                "sourceRestDirection":rest.translation.map(|x|x/length),"maximumFitError":normalized_fit,
                "maximumDisjointPhaseError":normalized_held,"heldoutSamples":heldout,"tolerance":EPS,
                "exactSeam":true,"crossBodyApplicabilityEstablished":false});
        }
        tracks.push(track);
    }
    Ok(Some(json!({"schema":crate::native_program::rig_cycle_law::SCHEMA,"periodFrames":period,"sourceFps":fps,
        "tracks":tracks,"independentlyAccepted":false,"contactEstablished":false,"scaleMotionEstablished":false,
        "skinDeformationClosureEstablished":false,"crossBodyApplicabilityEstablished":false})))
}
fn finite_law(curves:&[Curve],rig:&Rig,contexts:&Value,frames:usize,fps:usize,b:&mut Numeric,c:&AtomicBool)->Result<Option<Value>>{
    use crate::native_program::rig_cycle_law::{FiniteTrack,FINITE_SCHEMA};
    if curves.is_empty(){return Ok(None);}
    let mut tracks=Vec::new();let mut proofs=Vec::new();let mut nonstationary=false;
    for curve in curves{
        let Some(binding)=rows(contexts)?.iter().find(|r|r["node"]==curve.node as u64)else{return Ok(None)};
        let joint=&binding["joint"];let slot=rig.joint_index[curve.node].unwrap();
        let parent=rig.joint_parents[slot].map(|p|rig.joints[p]);
        if let Some(p)=parent{
            let Some(parent_binding)=rows(contexts)?.iter().find(|r|r["node"]==p as u64)else{return Ok(None)};
            if joint["parent"]!=parent_binding["joint"]["joint"]{return Ok(None);}
        }else if !joint["parent"].is_null(){return Ok(None);}
        let mut actual_parent=rig.parents[curve.node];
        while actual_parent!=parent{
            let Some(p)=actual_parent else{return Ok(None)};
            if rig.joint_index[p].is_some()||bounded_error(rig.locals[p],identity())>1e-8{return Ok(None);}
            actual_parent=rig.parents[p];
        }
        let rotation_track=curve.kind()=="rotation";let rest=rig.animated[curve.node].unwrap();
        let mut domain=joint.clone();domain["restQuaternion"]=joint["restRotation"].clone();
        domain["quantity"]=json!(if rotation_track{"joint-local-quaternion"}else{"translation-displacement"});
        b.reserve((curve.times.len()as u64).checked_mul(512).ok_or("E_LIMIT: complete finite local motion keys")?)?;
        let keys=curve.times.iter().enumerate().map(|(i,t)|{
            let bits=match &curve.keys{Keys::Rotation(v)=>json!(v[i].map(f32::to_bits)),Keys::Travel(v)=>json!(v[i].map(f32::to_bits))};
            json!({"timeBits":t.to_bits(),"frame":curve.frames[i],"valueBits":bits})
        }).collect::<Vec<_>>();
        let mut row=json!({"system":format!("joint/{}/{}",joint["joint"].as_str().unwrap(),curve.kind()),"node":curve.node,
            "kind":curve.kind(),"domain":domain,"frame":if rotation_track{"body"}else{"parent-local-xyz"},
            "units":if rotation_track{"unit-quaternion-xyzw"}else{"m"},
            "interpolation":if curve.step{"STEP"}else{"LINEAR"},"keys":keys});
        let retained=FiniteTrack::parse(&row,frames as u64,fps as u64,b,c)?;
        let mut probes=curve.frames.iter().copied().filter(|&f|f<frames).collect::<BTreeSet<_>>();
        probes.insert(0);probes.insert(frames-1);
        let probes=probes.into_iter().collect::<Vec<_>>();let origin=curve.at(0.,fps)?;
        let mut checked=0u64;let mut error=0f64;
        let mut compare=|frame:f64|->Result<()>{
            b.charge(192+(curve.frames.len().ilog2()as u64)*64,c)?;
            let original=curve.at(frame,fps)?;let predicted=retained.at_frame(frame,fps as u64)?;
            let mut absolute=predicted;
            if !rotation_track{for(i,v)in absolute.iter_mut().enumerate(){*v+=rest.translation[i];}}
            let difference=curve.error(&original,&absolute);if !difference.is_finite(){return Err("E_NUMERIC: finite source readback".into());}
            error=error.max(difference);checked+=1;nonstationary|=curve.error(&origin,&original)>4.*EPS;Ok(())
        };
        for &frame in &probes{compare(frame as f64)?;}
        for pair in probes.windows(2){for u in [0.25,0.5,0.75]{compare(pair[0]as f64+u*(pair[1]-pair[0])as f64)?;}}
        if checked==0||error>EPS{return Ok(None);}
        let proof=json!({"node":curve.node,"path":curve.kind(),"interpolation":row["interpolation"],"originalKeys":curve.times.len(),
            "checkedSourceSamples":checked,"maximumReadbackError":error,"tolerance":EPS,"exactPortableKeyBitsRetained":true,
            "trailingDurationHoldExcluded":curve.frames.last()==Some(&frames),"independentCapture":false,"continuousErrorBoundEstablished":false});
        row["sourceLawReadback"]=proof.clone();proofs.push(proof);tracks.push(row);
    }
    if !nonstationary{return Ok(None);}
    Ok(Some(json!({"law":{"schema":FINITE_SCHEMA,"sourceFrames":frames,"sourceFps":fps,"tracks":tracks,
        "wrap":false,"independentlyAccepted":false,"contactEstablished":false,"scaleMotionEstablished":false,
        "skinDeformationClosureEstablished":false,"crossBodyApplicabilityEstablished":false},
        "evidence":{"sourceFrames":frames,"sourceFps":fps,"channels":proofs,"nonstationary":true,
            "completeFiniteInterval":true,"wrap":false,"independentCapture":false,"continuousErrorBoundEstablished":false}})))
}
pub(super) fn observe(doc:&gltf::Document,bin:&[u8],rig:&Rig,query:&Value,b:&mut Numeric,c:&AtomicBool)->Result<Value>{
    use gltf::animation::{Property,Interpolation,util::ReadOutputs};
    let ordinal=index(&query["clip"])?;let fps=index(&query["fps"])?;let frames=index(&query["frames"])?;
    if fps==0||frames<2{return Err("E_CLOCK: exact retained rig trajectory clock".into());}
    let clip=doc.animations().nth(ordinal).ok_or("E_SCOPE: exact retained rig animation ordinal")?;
    let contexts=direct_joint_contexts(rig,doc);
    let base=json!({"schema":"asterion.e04-observed-rig-cycle/1","clip":ordinal,"frames":frames,"fps":fps,
        "directRigDigest":crate::operative::digest("e04-actual-direct-rig-contexts/1",&contexts)?,
        "sourceBindResidual":rig.bind_error,"scope":"selected-original-local-linear-joint-curves",
        "declaredLoopUsed":false,"independentCapture":false,"contactEstablished":false,
        "scaleMotionEstablished":false,"skinDeformationClosureEstablished":false,"crossBodyApplicabilityEstablished":false,
        "independentlyAccepted":false,"knowledgeIssued":false});
    let unsupported=|why:&str|{let mut result=base.clone();result["state"]=json!("unsupported-source-curve");result["reason"]=json!(why);result};
    let mut curves=Vec::new();let mut seen=BTreeSet::new();let allow_finite=query["allowFinite"]==true;
    for ch in clip.channels(){
        b.charge(96,c)?;
        let node=ch.target().node().index();
        if rig.joint_index.get(node).copied().flatten().is_none(){return Ok(unsupported("channel-outside-active-skin-joints"));}
        if !matches!(ch.target().property(),Property::Rotation|Property::Translation){return Ok(unsupported("scale-or-morph-channel-not-assessed"));}
        let step=ch.sampler().interpolation()==Interpolation::Step;
        if ch.sampler().interpolation()!=Interpolation::Linear&&!(allow_finite&&step){return Ok(unsupported("nonlinear-or-step-source-interpolation"));}
        let reader=ch.reader(|buffer|if buffer.index()==0{Some(bin)}else{None});
        let inputs=reader.read_inputs().ok_or("E_CLOCK: actual source key clock")?;
        b.reserve((inputs.len()as u64).checked_mul(64).ok_or("E_LIMIT: actual rig cycle clock")?)?;
        let times=inputs.collect::<Vec<_>>();
        let Some(clock)=times.iter().map(|&t|frame_of(t,fps,frames)).collect::<Option<Vec<_>>>()else{return Ok(unsupported("original-key-clock-not-on-retained-frame-clock"));};
        b.reserve((ch.sampler().output().count()as u64).checked_mul(16).ok_or("E_LIMIT: actual rig cycle channel samples")?)?;
        let (keys,extent,path)=match reader.read_outputs(){
            Some(ReadOutputs::Rotations(v))if ch.target().property()==Property::Rotation=>{
                let v=v.into_f32().collect::<Vec<_>>();
                if v.len()!=times.len()||v.iter().any(|q|q.iter().any(|x|!x.is_finite())||(q.iter().map(|&x|f64::from(x).powi(2)).sum::<f64>()-1.).abs()>EPS){
                    return Ok(unsupported("invalid-original-unit-quaternion-keys"));
                }
                (Keys::Rotation(v),1.,"rotation")
            },
            Some(ReadOutputs::Translations(v))if ch.target().property()==Property::Translation=>{
                let v=v.collect::<Vec<_>>();
                if v.len()!=times.len()||v.iter().flatten().any(|x|!x.is_finite()){return Ok(unsupported("invalid-original-translation-keys"));}
                let extent=v.iter().flatten().map(|&v|f64::from(v.abs())).chain(rig.animated[node].unwrap().translation.into_iter().map(f64::abs)).fold(f64::MIN_POSITIVE,f64::max);
                (Keys::Travel(v),extent,"translation")
            },
            _=>return Ok(unsupported("missing-actual-local-channel-values"))
        };
        if !seen.insert((node,path)){return Ok(unsupported("duplicate-local-channel"));}
        let curve=Curve{node,times,frames:clock,keys,extent,step};
        if !curve.complete_clock(frames){return Ok(unsupported("incomplete-or-conflicting-original-channel-clock"));}
        curves.push(curve);
    }
    let mut result=base;
    let periodic=if curves.iter().any(|curve|curve.step){None}else{assess(&curves,frames,fps,b,c)?};
    if let Some(proof)=periodic{
        result["state"]=json!("observed-repeated-local-phase");result["phaseEvidence"]=proof.clone();
        if query["constructLaw"]==true{
            let period=proof["periodFrames"].as_u64().unwrap() as usize;
            if let Some(measured)=law(&curves,rig,&contexts,period,fps,&proof,b,c)?{result["constructedLaw"]=measured;}
        }
    }else if allow_finite{
        if let Some(finite)=finite_law(&curves,rig,&contexts,frames,fps,b,c)?{
            result["state"]=json!("observed-finite-local-motion");result["scope"]=json!("selected-original-local-linear-or-step-joint-curves");result["finiteEvidence"]=finite["evidence"].clone();
            if query["constructLaw"]==true{result["constructedLaw"]=finite["law"].clone();}
        }else{result["state"]=json!("no-measured-full-repeated-nonstationary-cycle");}
    }else{result["state"]=json!("no-measured-full-repeated-nonstationary-cycle");}
    Ok(result)
}

#[cfg(test)]mod tests{
    use super::*;
    #[test]fn portable_bracket_and_tail_hold_do_not_become_new_observations()->Result<()>{
        let a=retarget::clock_portable(1./3.,false);let z=retarget::clock_portable(1./3.,true);
        let mut curve=Curve{node:0,times:vec![0.,a,z,retarget::clock_portable(2./3.,false),1.],
            frames:vec![0,1,1,2,3],keys:Keys::Travel(vec![[0.;3],[1.,0.,0.],[1.,0.,0.],[0.;3],[0.;3]]),extent:1.,step:false};
        assert_eq!(frame_of(1.,3,3),Some(3));
        assert!(curve.complete_clock(3));
        let Keys::Travel(keys)=&mut curve.keys else{unreachable!()};
        keys[2][0]=2.;assert!(!curve.complete_clock(3));
        let Keys::Travel(keys)=&mut curve.keys else{unreachable!()};
        keys[2][0]=1.;keys[4][0]=1.;assert!(!curve.complete_clock(3));
        Ok(())
    }
    #[test]fn complete_repeat_is_not_just_endpoint_closure()->Result<()>{
        let c=AtomicBool::new(false);let mut b=Numeric::new(1<<20,1<<25);
        let mut v=vec![[0.,0.,0.],[1.,0.,0.],[2.,0.,0.],[1.,0.,0.],[0.,0.,0.],[1.,0.,0.],[2.,0.,0.],[1.,0.,0.],[0.,0.,0.]];
        let make=|v:Vec<[f32;3]>|Curve{node:1,times:(0..9).map(|i|i as f32/4.).collect(),frames:(0..9).collect(),keys:Keys::Travel(v),extent:2.,step:false};
        let proof=assess(&[make(v.clone())],9,4,&mut b,&c)?.unwrap();
        assert_eq!(proof["periodFrames"],4);assert_eq!(proof["observedCompleteCycles"],2);
        assert!(proof["channels"][0]["interKnotPhaseComparisons"].as_u64().unwrap()>0);
        v[5][0]=0.5;assert!(assess(&[make(v)],9,4,&mut b,&c)?.is_none());
        assert!(assess(&[make(vec![[0.;3];9])],9,4,&mut b,&c)?.is_none());
        Ok(())
    }
}
