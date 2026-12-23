//! Identifiable linear gain observations from actual aligned isolated stems.
//! Window selection is withheld from fitting. Source roles are assigned
//! independently, never inferred from a blind mixture.
use super::{amount,number,size,AtomicBool,Budget,Result,Signal,Value,json};
use std::collections::BTreeSet;

pub(super) fn observe(plan:&Value,input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let before=b.live_bytes;
    let result=fit(plan,input,b,c);
    if result.as_ref().is_ok_and(|v|v["state"]=="unresolved"){
        b.live_bytes=before;b.reserve(2048)?;
    }else if result.is_err(){b.live_bytes=before;}
    result
}

fn fit(plan:&Value,input:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let rows=input["stems"].as_array().filter(|a|!a.is_empty()).ok_or("E_TYPE: actual isolated mix sources")?;
    let mix=Signal::read(&input["mix"],b,c)?;
    let rate=size(&input["sampleRate"])?;
    let n=rows.len();
    if n>size(&plan["maximumStems"])?||mix.samples>size(&plan["maximumFrames"])?||
        mix.channels>size(&plan["maximumChannels"])?||rate==0{
        return Err("E_LIMIT: admitted aligned mix evidence extent".into());
    }
    let windows=input["windows"].as_array().filter(|a|!a.is_empty()).ok_or("E_TYPE: exact fit and withheld audio windows")?;
    if windows.len()>size(&plan["maximumWindows"])?{return Err("E_LIMIT: scoped mix fitting window count".into());}
    let tolerance=number(&plan["relativeRankFloor"])?;
    let floor=number(&plan["minimumRms"])?;
    let max_gain=number(&plan["maximumGain"])?;
    let margin=number(&plan["minimumSelectionImprovement"])?;
    let selection_limit=number(&plan["maximumSelectionNormalizedRms"])?;
    if !(0.<tolerance&&tolerance<1.&&floor>0.&&max_gain>0.&&margin>0.&&selection_limit>0.){
        return Err("E_RANGE: independently enrolled source gain observation limits".into());
    }
    let matrix=n.checked_mul(n).ok_or("E_LIMIT: joint mix source Gram size")?;
    let scratch=amount(matrix,16)?.checked_add(amount(n,128)?)
        .and_then(|v|v.checked_add(amount(windows.len(),32).ok()?)).ok_or("E_LIMIT: joint mix workspace")?;
    b.reserve(scratch)?;
    let mut stems=Vec::with_capacity(n);
    let mut roles=BTreeSet::new();
    for row in rows{
        let role=row["role"].as_str().filter(|s|!s.is_empty()&&s.len()<=256).ok_or("E_TYPE: independently admitted stem role")?;
        if !roles.insert(role){return Err("E_IDENTITY: duplicate isolated stem role".into());}
        let signal=Signal::read(&row["signal"],b,c)?;
        if signal.samples!=mix.samples||signal.channels!=mix.channels||size(&row["sampleRate"])?!=rate||
            size(&row["startSample"])?!=0{
            return Err("E_CLOCK: exact simultaneously aligned source and stereo-mix sample clock".into());
        }
        stems.push((role,signal));
    }
    let mut admitted=Vec::with_capacity(windows.len());
    let(mut fit_frames,mut selection_frames,mut previous)=(0usize,0usize,0usize);
    for window in windows{
        b.charge(6,c)?;
        let start=size(&window["startSample"])?;
        let end=size(&window["endSample"])?;
        if start<previous||end<=start||end>mix.samples{return Err("E_SCOPE: disjoint ordered actual mix windows".into());}
        let train=match window["partition"].as_str(){Some("fit")=>true,Some("selection")=>false,_=>return Err("E_TYPE: exact mix partition".into())};
        if train{fit_frames+=end-start;}else{selection_frames+=end-start;}
        previous=end;
        admitted.push((start,end,train));
    }
    if fit_frames<size(&plan["minimumFitFrames"])?||selection_frames<size(&plan["minimumSelectionFrames"])?||
        fit_frames*mix.channels<n {
        return Err("E_EVIDENCE: sufficient independent original fit and selection samples".into());
    }
    let mut gram=vec![0.;matrix];let mut projection=vec![0.;n];
    for &(begin,end,train) in &admitted{
        if !train{continue;}
        for ch in 0..mix.channels{for frame in begin..end{
            b.charge((n as u64).checked_mul(n as u64*4+10).ok_or("E_LIMIT: actual mix fitting work")?,c)?;
            let target=mix.value(ch,frame);
            for row in 0..n{
                let raw=stems[row].1.value(ch,frame);
                projection[row]+=raw*target;
                for column in 0..=row{gram[row*n+column]+=raw*stems[column].1.value(ch,frame);}
            }
        }}
    }
    let count=(fit_frames*mix.channels)as f64;
    let mut norms=Vec::with_capacity(n);
    let unresolved=|why:&str|json!({"state":"unresolved","reason":why,"gains":[],"measurement":{
        "state":"unresolved","scope":"aligned-original-mix-and-isolated-stems","sampleRate":rate,
        "fitFrames":fit_frames,"selectionFrames":selection_frames}});
    for role in 0..n{
        let energy=gram[role*n+role];
        if !energy.is_finite()||energy/count<=floor*floor{return Ok(unresolved("unmeasurable-isolated-role"));}
        norms.push(energy.sqrt());
    }
    // Scale each observed column first so the rank floor measures separation
    // rather than the absolute quietness of one otherwise identifiable role.
    for row in 0..n{
        projection[row]/=norms[row];
        for col in 0..=row{gram[row*n+col]/=norms[row]*norms[col];}
    }
    for row in 0..n {for col in 0..=row{
        b.charge((col as u64)*4+8,c)?;
        let mut cell=gram[row*n+col];
        for k in 0..col{cell-=gram[row*n+k]*gram[col*n+k];}
        gram[row*n+col]=if row==col{
            if !cell.is_finite()||cell<=tolerance{return Ok(unresolved("correlated-or-unidentified-stem-roles"));}
            cell.sqrt()
        }else{cell/gram[col*n+col]};
    }}
    for row in 0..n{
        b.charge(row as u64*3+5,c)?;
        for col in 0..row{projection[row]-=gram[row*n+col]*projection[col];}
        projection[row]/=gram[row*n+row];
    }
    for row in (0..n).rev(){
        b.charge((n-row)as u64*3+5,c)?;
        for col in row+1..n{projection[row]-=gram[col*n+row]*projection[col];}
        projection[row]/=gram[row*n+row];
    }
    for (gain,norm) in projection.iter_mut().zip(norms){
        *gain/=norm;
        if !gain.is_finite()||!(0.0..=max_gain).contains(gain){return Ok(unresolved("linear-fit-leaves-calibrated-gain-scope"));}
    }
    let (mut measured,mut baseline,mut measured_energy)=(0.,0.,0.);
    for &(begin,end,train) in &admitted{
        if train{continue;}
        for ch in 0..mix.channels{for frame in begin..end{
            b.charge(n as u64*6+14,c)?;
            let target=mix.value(ch,frame);
            let mut prediction=0.;
            let mut unity=0.;
            for ((_,stem),gain) in stems.iter().zip(&projection){let x=stem.value(ch,frame);prediction+=gain*x;unity+=x;}
            measured+=(target-prediction).powi(2);
            baseline+=(target-unity).powi(2);
            measured_energy+=target*target;
        }}
    }
    if !measured_energy.is_finite()||measured_energy/(selection_frames*mix.channels)as f64<=floor*floor{
        return Ok(unresolved("withheld-original-mix-too-quiet"));
    }
    let selection=(measured/measured_energy).sqrt();let unity=(baseline/measured_energy).sqrt();
    if !selection.is_finite()||!unity.is_finite()||selection>selection_limit||unity-selection<margin{
        return Ok(unresolved("gain-fit-does-not-explain-withheld-original-mix"));
    }
    b.reserve(amount(n,640)?)?;
    let result=json!({"state":"measured","gains":stems.iter().zip(projection.iter()).map(|((role,_),gain)|
        json!({"role":role,"gain":gain})).collect::<Vec<_>>(),
        "measurement":{"state":"measured","scope":"aligned-original-mix-and-isolated-stems","sampleRate":rate,
            "fitFrames":fit_frames,"selectionFrames":selection_frames,"selectionNormalizedRms":selection,"baselineNormalizedRms":unity}});
    for (_,signal) in &stems{signal.release(b);}
    mix.release(b);
    drop((stems,roles,mix,gram,projection,admitted));
    b.release(scratch);
    Ok(result)
}

#[cfg(test)]
mod deferred{
    use super::*;
    fn mono(values:&[f64])->Value{json!({"shape":[1,1,values.len()],"values":values})}
    #[test]
    fn identified_roles_predict_selection_without_fitting_on_it()->Result<()>{
        let c=AtomicBool::new(false);
        let mut b=Budget::new(1<<20,100_000);
        let a=[0.1,0.,0.2,0.,0.3,0.,0.11,0.,0.09,0.];
        let z=[0.,0.1,0.,0.2,0.,0.3,0.,0.12,0.,0.14];
        let target=a.iter().zip(&z).map(|(x,y)|x*1.5+y*0.25).collect::<Vec<_>>();
        let plan=json!({"maximumStems":4,"maximumFrames":12,"maximumChannels":2,"maximumWindows":4,
            "minimumFitFrames":4,"minimumSelectionFrames":4,"relativeRankFloor":1e-8,"minimumRms":1e-8,
            "maximumGain":3.,"minimumSelectionImprovement":0.08,"maximumSelectionNormalizedRms":0.03});
        let mut request=json!({"mix":mono(&target),"sampleRate":16000,
            "windows":[{"startSample":0,"endSample":6,"partition":"fit"},{"startSample":6,"endSample":10,"partition":"selection"}],
            "stems":[{"role":"a","sampleRate":16000,"startSample":0,"signal":mono(&a)},
                     {"role":"z","sampleRate":16000,"startSample":0,"signal":mono(&z)}]});
        let output=observe(&plan,&request,&mut b,&c)?;
        assert_eq!(output["state"],"measured");
        assert!((output["gains"][0]["gain"].as_f64().unwrap()-1.5).abs()<1e-10);
        assert!((output["gains"][1]["gain"].as_f64().unwrap()-0.25).abs()<1e-10);
        request["stems"][1]["signal"]=mono(&a);
        let actual=observe(&plan,&request,&mut b,&c)?;
        assert_eq!(actual["reason"],"correlated-or-unidentified-stem-roles");
        request["windows"][1]["startSample"]=json!(4);
        assert!(observe(&plan,&request,&mut b,&c).is_err());
        Ok(())
    }
}
