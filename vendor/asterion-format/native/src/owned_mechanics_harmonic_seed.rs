//! Bounded native steady harmonic phase candidates for periodic shooting.
//! These are initial hypotheses only. They cannot change the active force,
//! material, constraint, collision, or actual final replay authorities.
use super::{cycle,real,size,Budget,Result,Value};
use std::{collections::BTreeSet,sync::atomic::AtomicBool};

pub(super) fn propose(policy:&Value,steps:&[Value],fixed:&[(usize,f64)],scale:&[f64],
    initial:&mut [f64],b:&mut Budget,c:&AtomicBool)->Result<bool>{
    let schema="asterion.native-linear-harmonic-phase-seed/1";
    if policy["schema"]=="asterion.native-coupled-harmonic-phase-seed/1"{
        return propose_coupled(policy,steps,fixed,scale,initial,b,c);
    }
    if policy["schema"]!=schema||policy.as_object().is_none_or(|v|v.len()!=5)
        ||initial.is_empty()||initial.len()%2!=0||initial.len()!=scale.len(){
        return Err("E_SCOPE: separately signed mechanical harmonic seed, in actual phase-space dimensions".into());
    }
    let n=initial.len()/2;
    let maximum=size(&policy["maximumTerms"])?;
    let threshold=real(&policy["minimumResponseMagnitudeNewtonsPerMetre"])?;
    let displacement=real(&policy["maximumScaledSeedDisplacement"])?;
    if maximum==0||threshold<=0.||displacement<=0.{
        return Err("E_SCOPE: positive actual harmonic candidate work, response and displacement bounds".into());
    }
    let rows=policy["coordinateProfiles"].as_array().filter(|v|!v.is_empty()&&v.len()<=n)
        .ok_or("E_SCOPE: actual admitted distinct harmonic seed coordinates")?;
    let first=steps.first().ok_or("E_CLOCK: actual source opening cycle")?;
    let last=steps.last().ok_or("E_CLOCK: actual source terminal cycle")?;
    let (_,duration)=cycle::clock_projection(&first["clock"]["start"],&last["clock"]["end"])?;
    let applied=b.with_live_scope(|b|{
        b.reserve(u64::try_from(initial.len())?.checked_mul(24).and_then(|v|v.checked_add(u64::try_from(rows.len()).ok()?.checked_mul(128)?))
            .ok_or("E_LIMIT: retained physical harmonic phase candidate")?)?;
        let mut candidate=initial.to_vec();let mut coordinates=BTreeSet::new();let mut total=0usize;
        for row in rows{
            b.charge(160,c)?;
            if row.as_object().is_none_or(|v|v.len()!=6){return Err("E_TYPE: exact actual harmonic coordinate profile".into());}
            let position=size(&row["coordinate"])?;
            if position>=n||!coordinates.insert(position){return Err("E_BINDING: unique actual harmonic coordinate identity".into());}
            for step in steps{
                b.charge(24,c)?;
                if step["coordinateUnits"].as_array().is_none_or(|units|units.len()!=n||units[position]!="m"){
                    return Err("E_SCOPE: actual signed harmonic preconditioning applies only to its retained metric coordinate".into());
                }
            }
            let mass=real(&row["massKilograms"])?;let stiffness=real(&row["stiffnessNewtonsPerMetre"])?;
            let damping=real(&row["viscousDampingNewtonSecondsPerMetre"])?;
            let mean=real(&row["meanPositionMetres"])?;
            let terms=row["harmonics"].as_array().filter(|v|!v.is_empty()).ok_or("E_SCOPE: actual sinusoidal force harmonics")?;
            total=total.checked_add(terms.len()).filter(|value|*value<=maximum).ok_or("E_LIMIT: all admitted harmonic seed force terms")?;
            if mass<=0.||stiffness<=0.||damping<0.{return Err("E_SCOPE: actual stable harmonic mechanical candidate coefficients".into());}
            let mut sum=[mean,0.];
            let mut frequencies=BTreeSet::new();
            for term in terms{
                b.charge(384,c)?;b.reserve(96)?;
                if term.as_object().is_none_or(|v|v.len()!=3){return Err("E_TYPE: actual signed cycle harmonic source fields".into());}
                let cycles=term["cyclesPerSourcePeriod"].as_u64().filter(|v|*v>0&&*v<=9_007_199_254_740_992)
                    .ok_or("E_CLOCK: exact positive integer force cycles per actual source period")?;
                if !frequencies.insert(cycles){return Err("E_BINDING: duplicate original sinusoidal force harmonic".into());}
                let cos=real(&term["cosineForceNewtons"])?;
                let sin=real(&term["sineForceNewtons"])?;
                if cos==0.&&sin==0.{continue;}
                let omega=std::f64::consts::TAU*(cycles as f64)/duration;
                let dynamic=stiffness-mass*omega*omega;let loss=damping*omega;
                let response=dynamic.hypot(loss);
                if !omega.is_finite()||!response.is_finite()||response<=threshold{return Ok(None);}
                // x=A cos(wt)+B sin(wt). Scale complex division by its
                // norm rather than squaring a very large response.
                let a=((dynamic/response)*cos-(loss/response)*sin)/response;
                let z=((loss/response)*cos+(dynamic/response)*sin)/response;
                sum[0]+=a;sum[1]+=omega*z;
            }
            if sum.iter().any(|n|!n.is_finite()){return Ok(None);}
            candidate[position]=sum[0];candidate[position+n]=sum[1];
        }
        if fixed.iter().any(|&(i,value)|candidate.get(i)!=Some(&value))||candidate.iter().zip(&*initial).zip(scale).any(|((p,q),s)|
            !s.is_finite()||*s<=0.||!((p-q).abs()/s).is_finite()||(p-q).abs()/s>displacement){
            return Ok(None);
        }
        Ok(Some(candidate))
    })?;
    if let Some(candidate)=applied{initial.copy_from_slice(&candidate);Ok(true)}else{Ok(false)}
}

fn propose_coupled(policy:&Value,steps:&[Value],fixed:&[(usize,f64)],scale:&[f64],initial:&mut[f64],
    b:&mut Budget,c:&AtomicBool)->Result<bool>{
    if policy.as_object().is_none_or(|v|v.len()!=11)||initial.is_empty()||initial.len()%2!=0||initial.len()!=scale.len(){
        return Err("E_SCOPE: separately signed coupled harmonic candidate dimensions".into());
    }
    let bounds=real(&policy["maximumScaledSeedDisplacement"])?;
    let pivot=real(&policy["minimumRelativePivot"])?;
    let maximum=size(&policy["maximumCoordinates"])?;
    let count=initial.len()/2;
    let selected=policy["coordinates"].as_array().filter(|v|(2..=count.min(maximum)).contains(&v.len()))
        .ok_or("E_SCOPE: actual admitted coupled harmonic coordinate population")?;
    let terms=policy["harmonics"].as_array().filter(|v|!v.is_empty()).ok_or("E_SCOPE: actual coupled harmonic force vector population")?;
    if !(bounds>0.&&pivot>0.&&pivot<1.)||terms.len()>size(&policy["maximumTerms"])?{
        return Err("E_SCOPE: signed actual coupled harmonic pivots, terms and displacement bounds".into());
    }
    let n=selected.len();let dimension=n.checked_mul(2).ok_or("E_LIMIT: native complex response system")?;
    let cells=dimension.checked_mul(dimension).ok_or("E_LIMIT: actual coupled harmonic response dense block")?;
    let first=steps.first().ok_or("E_CLOCK: actual coupled harmonic cycle opening")?;
    let last=steps.last().ok_or("E_CLOCK: actual coupled harmonic cycle terminal")?;
    let (_,duration)=cycle::clock_projection(&first["clock"]["start"],&last["clock"]["end"])?;
    let result=b.with_live_scope(|b|{
        let square=n.checked_mul(n).ok_or("E_LIMIT: actual coupled mode matrix")?;
        b.reserve(u64::try_from(cells)?.checked_mul(24)
            .and_then(|v|v.checked_add(u64::try_from(square).ok()?.checked_mul(48)?))
            .and_then(|v|v.checked_add(u64::try_from(initial.len()).ok()?.checked_mul(64)?))
            .and_then(|v|v.checked_add(u64::try_from(terms.len()).ok()?.checked_mul(96)?))
            .ok_or("E_LIMIT: retained actual coupled harmonic phase workspace")?)?;
        let mut indices=Vec::new();indices.try_reserve_exact(n)?;let mut seen=BTreeSet::new();
        for selected in selected{
            b.charge(48,c)?;
            let i=size(selected)?;
            if i>=count||!seen.insert(i){return Err("E_BINDING: actual unique coupled harmonic coordinate identity".into());}
            for step in steps{
                b.charge(24,c)?;
                if step["coordinateUnits"].as_array().is_none_or(|units|units.len()!=count||units[i]!="m"){
                    return Err("E_SCOPE: actual coupled harmonic coefficients require declared metre coordinates".into());
                }
            }
            indices.push(i);
        }
        let matrix=|key:&str,b:&mut Budget|->Result<Vec<f64>>{
            let rows=policy[key].as_array().filter(|v|v.len()==n).ok_or("E_BINDING: complete signed harmonic coefficient matrix")?;
            let mut output=Vec::new();output.try_reserve_exact(square)?;
            for row in rows{
                let row=row.as_array().filter(|v|v.len()==n).ok_or("E_BINDING: exact signed harmonic coefficient matrix extent")?;
                for coefficient in row{b.charge(24,c)?;output.push(real(coefficient)?);}
            }
            for i in 0..n{for j in 0..i{
                b.charge(12,c)?;
                if output[i*n+j]!=output[j*n+i]{return Err("E_BINDING: actual symmetric harmonic coefficient matrix".into());}
            }}
            Ok(output)
        };
        let mass=matrix("massKilograms",b)?;let stiffness=matrix("stiffnessNewtonsPerMetre",b)?;
        let damping=matrix("viscousDampingNewtonSecondsPerMetre",b)?;
        if (0..n).any(|i|mass[i*n+i]<=0.||stiffness[i*n+i]<=0.||damping[i*n+i]<0.){
            return Err("E_SCOPE: signed physical coupled harmonic diagonal coefficients".into());
        }
        let mean=policy["meanPositionsMetres"].as_array().filter(|v|v.len()==n).ok_or("E_BINDING: actual coupled mean phase")?;
        let mut candidate=initial.to_vec();
        for (j,&i) in indices.iter().enumerate(){candidate[i]=real(&mean[j])?;candidate[count+i]=0.;}
        let mut system=vec![0.;cells];let mut rhs=vec![0.;dimension];let mut seen_terms=BTreeSet::new();
        for term in terms{
            b.charge(128,c)?;
            if term.as_object().is_none_or(|v|v.len()!=3){return Err("E_TYPE: original coupled force harmonic fields".into());}
            let cycles=term["cyclesPerSourcePeriod"].as_u64().filter(|v|*v>0&&*v<=9_007_199_254_740_992)
                .ok_or("E_CLOCK: exact positive coupled force cycles per source period")?;
            if !seen_terms.insert(cycles){return Err("E_BINDING: multiple coupled forces for one native harmonic".into());}
            let f=term["cosineForceNewtons"].as_array().filter(|v|v.len()==n).ok_or("E_BINDING: actual coupled cosine-force coordinates")?;
            let s=term["sineForceNewtons"].as_array().filter(|v|v.len()==n).ok_or("E_BINDING: actual coupled sine-force coordinates")?;
            for j in 0..n{b.charge(24,c)?;rhs[j]=real(&f[j])?;rhs[n+j]=real(&s[j])?;}
            if rhs.iter().all(|v|*v==0.){continue;}
            let omega=std::f64::consts::TAU*(cycles as f64)/duration;
            let square_frequency=omega*omega;
            if !square_frequency.is_finite(){return Ok(None);}
            for i in 0..n{for j in 0..n{
                b.charge(48,c)?;
                let at=i*n+j;let r=stiffness[at]-square_frequency*mass[at];let z=omega*damping[at];
                if !r.is_finite()||!z.is_finite(){return Ok(None);}
                system[i*dimension+j]=r;system[i*dimension+n+j]=z;
                system[(n+i)*dimension+j]=-z;system[(n+i)*dimension+n+j]=r;
            }}
            match cycle::eliminate(&mut system,&mut rhs,dimension,pivot,b,c){
                Ok(())=>{},
                Err(error) if error.to_string().starts_with("E_NUMERIC:")=>return Ok(None),
                Err(error)=>return Err(error),
            }
            for (j,&i) in indices.iter().enumerate(){candidate[i]+=rhs[j];candidate[count+i]+=omega*rhs[n+j];}
        }
        if fixed.iter().any(|&(i,value)|candidate.get(i)!=Some(&value))||candidate.iter().zip(&*initial).zip(scale).any(|((p,q),s)|
            !s.is_finite()||*s<=0.||!((p-q).abs()/s).is_finite()||(p-q).abs()/s>bounds){
            return Ok(None);
        }
        Ok(Some(candidate))
    })?;
    if let Some(candidate)=result{initial.copy_from_slice(&candidate);Ok(true)}else{Ok(false)}
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn unforced_second_coordinate_still_receives_the_actual_coupled_harmonic_response(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<22,1<<24);
        let steps=[serde_json::json!({"clock":{"start":{"numerator":0,"denominator":1},
            "end":{"numerator":6,"denominator":1},"units":"s"},"coordinateUnits":["m","m"]})];
        let policy=serde_json::json!({"schema":"asterion.native-coupled-harmonic-phase-seed/1","maximumTerms":4,
            "maximumCoordinates":2,"minimumRelativePivot":1e-9,"maximumScaledSeedDisplacement":1.,
            "coordinates":[0,1],"meanPositionsMetres":[0.,0.],"massKilograms":[[1.,0.],[0.,1.]],
            "stiffnessNewtonsPerMetre":[[4.,-1.],[-1.,4.]],"viscousDampingNewtonSecondsPerMetre":[[0.,0.],[0.,0.]],
            "harmonics":[{"cyclesPerSourcePeriod":1,"cosineForceNewtons":[1.,0.],"sineForceNewtons":[0.,0.]}]});
        let mut initial=[0.;4];
        assert!(propose(&policy,&steps,&[],&[1.;4],&mut initial,&mut b,&c).unwrap());
        let a=4.-(std::f64::consts::TAU/6.).powi(2);
        assert!((initial[0]-a/(a*a-1.)).abs()<1e-14);
        assert!((initial[1]-1./(a*a-1.)).abs()<1e-14);
        assert_eq!(initial[2..],[0.;2]);
    }

    #[test]
    fn d10_steady_garment_seed_uses_the_real_six_second_clock_without_replacing_actual_dynamics(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<22,1<<24);
        let steps=[serde_json::json!({"clock":{"start":{"numerator":0,"denominator":1},
            "end":{"numerator":6,"denominator":1},"units":"s"},"coordinateUnits":["m"]})];
        let policy=serde_json::json!({"schema":"asterion.native-linear-harmonic-phase-seed/1","maximumTerms":4,
            "minimumResponseMagnitudeNewtonsPerMetre":1e-9,"maximumScaledSeedDisplacement":1.,
            "coordinateProfiles":[{"coordinate":0,"massKilograms":1.,"stiffnessNewtonsPerMetre":40.,
                "viscousDampingNewtonSecondsPerMetre":0.7,"meanPositionMetres":0.,
                "harmonics":[{"cyclesPerSourcePeriod":3,"cosineForceNewtons":2.,"sineForceNewtons":0.}]}]});
        let mut candidate=[0.,0.];
        assert!(propose(&policy,&steps,&[],&[1.,1.],&mut candidate,&mut b,&c).unwrap());
        let omega=std::f64::consts::PI;
        let dynamic=40.-omega*omega;let loss=0.7*omega;
        let normal=dynamic*dynamic+loss*loss;
        assert!((candidate[0]-2.*dynamic/normal).abs()<1e-14);
        assert!((candidate[1]-2.*loss*omega/normal).abs()<1e-14);
        let mut rejected=[0.,0.];
        assert!(!propose(&policy,&steps,&[(0,0.)],&[1.,1.],&mut rejected,&mut b,&c).unwrap());
        assert_eq!(rejected,[0.,0.]);
    }
}
