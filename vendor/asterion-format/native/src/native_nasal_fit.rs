//! Equivalent velopharyngeal acoustic identification from independently
//! acquired, separated port-pressure and terminal-wave observations.
//! A mixed audio recording, anatomical claim or undocumented dissociation
//! is never an input to this inverse problem.
use crate::{owned_inference::Budget, Result};
use serde_json::{json, Value};
use std::collections::{BTreeMap,BTreeSet};
use std::sync::atomic::AtomicBool;

fn string(v:&Value)->Result<&str>{v.as_str().filter(|s|!s.is_empty()).ok_or_else(||"E_TYPE: pinned nasal measurement identity".into())}
fn number(v:&Value)->Result<f64>{v.as_f64().filter(|n|n.is_finite()).ok_or_else(||"E_TYPE: finite nasal observation quantity".into())}
fn positive(v:&Value)->Result<f64>{let x=number(v)?;if x<=0.{return Err("E_RANGE: positive nasal observation scale".into());}Ok(x)}
fn count(v:&Value)->Result<usize>{Ok(usize::try_from(v.as_u64().ok_or("E_TYPE: exact nasal observation extent")?)?)}
fn rows(v:&Value)->Result<&[Value]>{v.as_array().map(Vec::as_slice).ok_or_else(||"E_TYPE: exact nasal observation rows".into())}
fn digest(v:&Value)->Result<&str>{let v=string(v)?;if v.len()!=64||!v.bytes().all(|c|c.is_ascii_digit()||matches!(c,b'a'..=b'f')){return Err("E_INTEGRITY: exact nasal source-byte SHA-256".into());}Ok(v)}
fn state(reason:&str,analysis:Value)->Value{json!({"state":reason,"branch":null,"analysis":analysis,"canonicalAnatomy":false,"independentIdentityAccepted":false})}
#[derive(Clone,Copy)]
struct Section{length:f64,relative_area:Option<f64>}
#[derive(Clone,Copy)]
struct Probe<'a>{g:f64,left_weight:f64,left:f64,right:f64,branch:f64,p:f64,terminal_incident:f64,terminal_out:f64,
    pressure_sigma:f64,terminal_sigma:f64,register:&'a str}
struct Observation<'a>{root:&'a str,sha:&'a str,group:&'a str,heldout:bool,sections:Vec<Section>,probes:Vec<Probe<'a>>}

pub fn fit(identity:&Value,policy:&Value,data:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let id=string(identity)?;
    let rule=string(&policy["protocolRevision"])?;
    let gesture=string(&policy["gestureId"])?;
    let gesture_revision=string(&policy["gestureSourceRevision"])?;
    let split=count(&policy["afterOralSection"])?;
    let groups_fit=count(&policy["minimumFitWorks"])?;
    let groups_held=count(&policy["minimumHeldoutWorks"])?;
    let max_rows=count(&policy["maximumRows"])?;
    let max_sections=count(&policy["maximumSections"])?;
    let min_ratio=positive(&policy["minimumEntranceRatio"])?;
    let max_ratio=positive(&policy["maximumEntranceRatio"])?;
    let rank=positive(&policy["relativeRankTolerance"])?;
    let min_span=positive(&policy["minimumGestureSpan"])?;
    let min_drive=positive(&policy["minimumIncidentDifference"])?;
    let max_reflect=positive(&policy["maximumReflectionMagnitude"])?;
    let maximum_fit=positive(&policy["maximumFitNormalizedRms"])?;
    let maximum_hold=positive(&policy["maximumHeldoutNormalizedRms"])?;
    let max_geometry=positive(&policy["maximumRelativeGeometryError"])?;
    let max_pressure=positive(&policy["maximumAbsolutePressurePa"])?;
    let min_sigma=positive(&policy["minimumPressureSigmaPa"])?;
    let max_sigma=positive(&policy["maximumPressureSigmaPa"])?;
    if min_ratio>=max_ratio||rank>=1.||min_span>1.||max_reflect>=1.||groups_fit<2||groups_held<1||max_rows<1||!(1..=max_sections).contains(&count(&policy["sectionCount"])?)||
        min_sigma>max_sigma||max_pressure>1.0e6||max_ratio>1.0e6{
        return Err("E_RANGE: bounded evidence and passive nasal inverse policy".into());
    }
    let extent=crate::native_program::value_bytes(data,b.max_bytes,0)?;
    b.reserve(extent.checked_mul(4).ok_or("E_LIMIT: nasal observation index memory")?)?;
    b.charge(extent/8+1,c)?;
    let mut groups=BTreeMap::new();let mut known_probe_digests=BTreeMap::new();let mut roots=BTreeMap::new();
    let mut by_work=BTreeMap::<(&str,bool),Vec<Observation<'_>>>::new();
    let mut observed_count=0usize;
    let mut attributed_speaker=None;
    let mut selected_samples=BTreeSet::new();
    for capture in rows(data)?{
        b.charge(16,c)?;
        let document=&capture["document"];
        let heldout=match string(&capture["partition"])?{"fit"=>false,"heldout"=>true,_=>return Err("E_SCOPE: exact nasal fit/holdout partition".into())};
        let audio_hash=digest(&capture["recordingSha256"])?;let sidecar_hash=digest(&capture["sourceSha256"])?;
        let speaker=string(&capture["speaker"])?;
        if attributed_speaker.replace(speaker).is_some_and(|prior|prior!=speaker){
            return Err("E_SCOPE: different attributed performers cannot be collapsed into one vocal calibration".into());}
        let root=string(&capture["sourceRoot"])?;
        if roots.insert(root,heldout).is_some_and(|other|other!=heldout){
            return Err("E_INDEPENDENCE: one probe root crossed nasal fit/holdout partitions".into());}
        if document["schema"]!="asterion.independent-oral-nasal-pressure/1"||document["epistemic"]!="independently-observed"||
            document["junctionConvention"]!="incident-pressure-waves/common-junction-pressure"||document["pressureUnit"]!="Pa"||
            document["lengthUnit"]!="m"||string(&document["canonicalIdentity"])?!=id||string(&document["speaker"])?!=speaker||
            string(&document["recordingSha256"])?!=audio_hash||string(&document["protocolRevision"])?!=rule||
            string(&document["gestureId"])?!=gesture||string(&document["gestureSourceRevision"])?!=gesture_revision||
            count(&document["sampleRate"])?!=count(&capture["sampleRate"])?||
            count(&document["afterOralSection"])?!=split{
            return Err("E_SCOPE: nasal observations must bind actual independently calibrated ports and this exact speaker/clock".into());}
        let work=string(&capture["recordingWork"])?;
        for (domain,key) in [("work",work),("source",string(&capture["recordingSource"])?),
            ("work",string(&capture["sourceWork"])?),("source",string(&capture["sourceGroup"])?)]{
            if groups.insert((domain,key),heldout).is_some_and(|other|other!=heldout){
                return Err("E_INDEPENDENCE: nasal fit and heldout source or work overlaps".into());}
        }
        for sha in [audio_hash,sidecar_hash]{
            if known_probe_digests.insert(sha,heldout).is_some_and(|other|other!=heldout){
                return Err("E_INDEPENDENCE: identical original bytes crossed nasal fit/holdout".into());}
        }
        let section_rows=rows(&document["nasalSections"])?;
        if section_rows.len()!=count(&policy["sectionCount"])?{return Err("E_SCOPE: calibrated nasal branch topology differs".into());}
        let mut sections=Vec::new();
        for (index,row) in section_rows.iter().enumerate(){
            b.charge(5,c)?;let length=positive(&row["lengthMeters"])?;
            let relative_area=row.get("areaOverOralSum").filter(|p|!p.is_null()).map(positive).transpose()?;
            if (index==0)!=relative_area.is_none()||length>positive(&policy["maximumSectionLengthMeters"])?||
                relative_area.is_some_and(|area|area<min_ratio||area>max_ratio){
                return Err("E_SCOPE: independently observed distal area/length bounds differ".into());}
            sections.push(Section{length,relative_area});
        }
        let from=count(&capture["sampleInterval"][0])?;let to=count(&capture["sampleInterval"][1])?;
        if from>=to{return Err("E_SCOPE: actual recording observation interval".into());}
        let mut probes=Vec::new();let mut prior=None;
        for row in rows(&document["observations"])?{
            b.charge(22,c)?;
            if observed_count>=max_rows{return Err("E_BUDGET: complete nasal probe frontier exceeds admitted observations".into());}
            observed_count+=1;
            let sample=count(&row["sample"])?;
            if prior.replace(sample).is_some_and(|p|p>=sample){return Err("E_SCOPE: independently observed probe clock must be strictly sorted".into());}
            if sample<from||sample>=to{continue;}
            if !selected_samples.insert((sidecar_hash,sample)){continue;}
            let probe=Probe{g:number(&row["velumGesture"])?,left_weight:number(&row["oralLeftAreaFraction"])?,
                left:number(&row["incidentLeftPa"])?,right:number(&row["incidentRightPa"])?,branch:number(&row["incidentNasalPa"])?,
                p:number(&row["junctionPressurePa"])?,terminal_incident:number(&row["terminalIncidentPa"])?,
                terminal_out:number(&row["terminalReflectedPa"])?,pressure_sigma:positive(&row["pressureSigmaPa"])?,
                terminal_sigma:positive(&row["terminalSigmaPa"])?,register:string(&row["register"])?};
            if !(0. ..=1.).contains(&probe.g)||!(0. ..1.).contains(&probe.left_weight)||probe.left_weight==0.||
                [probe.left,probe.right,probe.branch,probe.p,probe.terminal_incident,probe.terminal_out].iter().any(|p|p.abs()>max_pressure)||
                !(min_sigma..=max_sigma).contains(&probe.pressure_sigma)||!(min_sigma..=max_sigma).contains(&probe.terminal_sigma){
                return Err("E_RANGE: calibrated independent nasal pressure, tract ratio and uncertainty".into());}
            probes.push(probe);
        }
        if !probes.is_empty(){
            by_work.entry((work,heldout)).or_default().push(Observation{root,sha:sidecar_hash,group:work,heldout,sections,probes});
        }
    }
    let fit_works=by_work.keys().filter(|(_,heldout)|!*heldout).count();
    let held_works=by_work.keys().filter(|(_,heldout)|*heldout).count();
    if fit_works<groups_fit||held_works<groups_held{
        return Ok(state("missing-independent-nasal-probe-works",json!({"fitWorks":fit_works,"heldoutWorks":held_works})));
    }
    let mut aa=0.;let mut ab=0.;let mut bb=0.;let mut ay=0.;let mut by=0.;
    let mut tt=0.;let mut tr=0.;let mut gmin=1.0f64;let mut gmax=0.0f64;
    let mut sections=vec![Section{length:0.,relative_area:None};count(&policy["sectionCount"])?];
    let mut fit_registers=BTreeMap::<&str,(f64,f64,BTreeSet<&str>)>::new();
    for (&(work,heldout),captures) in &by_work{
        if heldout{continue;}
        let n=captures.iter().map(|capture|capture.probes.len()).sum::<usize>();
        for capture in captures {
            for (i,s) in capture.sections.iter().enumerate(){
                let scale=1./(captures.len()as f64*fit_works as f64);
                sections[i].length+=s.length*scale;
                if let Some(area)=s.relative_area{sections[i].relative_area=Some(sections[i].relative_area.unwrap_or(0.)+area*scale);}
            }
            for p in &capture.probes{
                b.charge(26,c)?;
                let x=p.p-2.*p.branch;
                let wanted=2.*(p.left_weight*p.left+(1.-p.left_weight)*p.right)-p.p;
                if x.abs()>=min_drive{
                    let weight=1./(p.pressure_sigma*p.pressure_sigma*n as f64);
                    let gx=p.g*x;
                    aa+=weight*x*x;ab+=weight*x*gx;bb+=weight*gx*gx;ay+=weight*x*wanted;by+=weight*gx*wanted;
                    gmin=gmin.min(p.g);gmax=gmax.max(p.g);
                    let range=fit_registers.entry(p.register).or_insert_with(||(1.0,0.0,BTreeSet::new()));
                    range.0=range.0.min(p.g);range.1=range.1.max(p.g);range.2.insert(work);
                }
                if p.terminal_incident.abs()>=min_drive{
                    let weight=1./(p.terminal_sigma*p.terminal_sigma*n as f64);
                    tt+=weight*p.terminal_incident*p.terminal_incident;tr+=weight*p.terminal_incident*p.terminal_out;
                }
            }
        }
    }
    let det=aa*bb-ab*ab;
    if aa<=0.||bb<=0.||tt<=0.||!det.is_finite()||det<=rank*aa*bb||gmax-gmin<min_span{
        return Ok(state("nasal-geometry-or-excitation-unidentifiable",json!({"fitWorks":fit_works,"heldoutWorks":held_works,"fitGestureSpan":gmax-gmin})));
    }
    let offset=(bb*ay-ab*by)/det;let slope=(aa*by-ab*ay)/det;let reflection=tr/tt;
    let entrance=|g:f64|offset+slope*g;
    if !offset.is_finite()||!slope.is_finite()||!reflection.is_finite()||slope<=0.||entrance(gmin)<min_ratio||
        entrance(gmax)>max_ratio||reflection.abs()>=max_reflect{
        return Ok(state("passive-scoped-nasal-fit-unavailable",json!({"fitWorks":fit_works,"heldoutWorks":held_works})));
    }
    let mut results=Vec::new();let mut accepted=true;let mut heldout_registers=BTreeMap::<&str,(f64,f64,BTreeSet<&str>)>::new();
    for (&(work,heldout),captures) in &by_work{
        let mut pressure_loss=0.0;let mut terminal_loss=0.0;let mut measurements=0usize;let mut terminal_measurements=0usize;
        let mut relative_geometry_error=0.0f64;
        for capture in captures{
            for (i,s) in capture.sections.iter().enumerate(){
                let fitted=sections[i];
                relative_geometry_error=relative_geometry_error.max((s.length-fitted.length).abs()/fitted.length);
                if let (Some(a),Some(f))=(s.relative_area,fitted.relative_area){
                    relative_geometry_error=relative_geometry_error.max((a-f).abs()/f);
                }
            }
            for p in &capture.probes{
                b.charge(23,c)?;
                if p.g<gmin||p.g>gmax{continue;}
                let ratio=entrance(p.g);
                let predicted=2.*(p.left_weight*p.left+(1.-p.left_weight)*p.right+ratio*p.branch)/(1.+ratio);
                if (p.p-2.*p.branch).abs()>=min_drive {
                    pressure_loss+=((predicted-p.p)/p.pressure_sigma).powi(2);measurements+=1;
                    if heldout&&fit_registers.get(p.register).is_some_and(|(lo,hi,works)|p.g>=*lo&&p.g<=*hi&&works.len()>=groups_fit){
                        let range=heldout_registers.entry(p.register).or_insert_with(||(1.0,0.0,BTreeSet::new()));
                        range.0=range.0.min(p.g);range.1=range.1.max(p.g);range.2.insert(work);
                    }
                }
                if p.terminal_incident.abs()>=min_drive {
                    terminal_loss+=((reflection*p.terminal_incident-p.terminal_out)/p.terminal_sigma).powi(2);terminal_measurements+=1;
                }
            }
        }
        let limit=if heldout{maximum_hold}else{maximum_fit};
        let pressure_rms=(measurements>0).then(|| (pressure_loss/measurements as f64).sqrt());
        let terminal_rms=(terminal_measurements>0).then(|| (terminal_loss/terminal_measurements as f64).sqrt());
        let pass=pressure_rms.is_some_and(|v|v<=limit)&&terminal_rms.is_some_and(|v|v<=limit)&&relative_geometry_error<=max_geometry;
        accepted &= pass;
        results.push(json!({"work":work,"partition":if heldout{"heldout"}else{"fit"},"pressureRmsSigma":pressure_rms,
            "terminalRmsSigma":terminal_rms,"relativeGeometryError":relative_geometry_error,"passed":pass,
            "pressureObservations":measurements,"terminalObservations":terminal_measurements}));
    }
    let analysis=json!({"works":results,"fitWorks":fit_works,"heldoutWorks":held_works,
        "method":"measured-pressure-continuity-inverse+heldout-complex-free-termination","measurementDomain":"calibrated-independent-wave-decomposition"});
    let register_ranges=heldout_registers.iter().filter(|(_,r)|r.1-r.0>=min_span&&r.2.len()>=groups_held)
        .map(|(key,r)|(*key,(r.0,r.1))).collect::<BTreeMap<_,_>>();
    if !accepted||register_ranges.is_empty(){
        return Ok(state("nasal-branch-heldout-verification-incomplete",analysis));
    }
    let evidence=by_work.values().flat_map(|x|x.iter()).map(|x|json!({"root":x.root,"sha256":x.sha,"work":x.group,"partition":if x.heldout{"heldout"}else{"fit"}})).collect::<Vec<_>>();
    Ok(json!({"state":"fitted-heldout-verified-equivalent-acoustic-branch","analysis":analysis,"canonicalAnatomy":false,
        "independentIdentityAccepted":false,"branch":{"afterOralSection":split,"gestureId":gesture,"registerRanges":register_ranges,
        "entranceOffset":offset,"entranceSlope":slope,"terminalReflection":reflection,
        "sectionLengthsMeters":sections.iter().map(|s|s.length).collect::<Vec<_>>(),
        "distalAreasOverOralSum":sections.iter().skip(1).map(|s|s.relative_area).collect::<Vec<_>>(),
        "protocolRevision":rule,"gestureSourceRevision":gesture_revision,"speaker":attributed_speaker,"evidence":evidence,
        "authority":"equivalent-acoustics-only-not-canonical-anatomy"}}))
}

#[cfg(test)]
mod future_acceptance{
    use super::*;
    fn policy()->Value{
        json!({"protocolRevision":"calibration:0","gestureId":"vocal:velum","gestureSourceRevision":"test:gesture-model","afterOralSection":1,
            "minimumFitWorks":2,"minimumHeldoutWorks":1,"maximumRows":30,"sectionCount":2,"maximumSections":4,
            "minimumEntranceRatio":0.001,"maximumEntranceRatio":1.5,"relativeRankTolerance":1e-8,"minimumGestureSpan":0.2,
            "minimumIncidentDifference":0.01,"maximumReflectionMagnitude":0.95,"maximumFitNormalizedRms":1e-6,
            "maximumHeldoutNormalizedRms":1e-6,"maximumRelativeGeometryError":0.05,"maximumAbsolutePressurePa":40.,
            "minimumPressureSigmaPa":0.01,"maximumPressureSigmaPa":0.2,"maximumSectionLengthMeters":0.15})
    }

    fn capture(i:usize,heldout:bool)->Value{
        let audio=format!("{:064x}",10+i);
        let probe=format!("{:064x}",100+i);
        let observations=[0.2,0.5,0.8].into_iter().enumerate().map(|(i,g)|{
            // Independent analytic data: three-port continuity at fixed oral
            // ratio, and a distinct passive terminal reflection.
            let nasal=0.15+0.4*g;
            let junction=(2.*(0.65*1.4+0.35*0.4+nasal*0.03))/(1.+nasal);
            json!({"sample":i*30,"velumGesture":g,"oralLeftAreaFraction":0.65,"incidentLeftPa":1.4,
                "incidentRightPa":0.4,"incidentNasalPa":0.03,"junctionPressurePa":junction,
                "terminalIncidentPa":0.31,"terminalReflectedPa":-0.25*0.31,
                "pressureSigmaPa":0.04,"terminalSigmaPa":0.04,"register":"modal"})
        }).collect::<Vec<_>>();
        json!({"sourceRoot":format!("probe{i}"),"sourceSha256":probe,"recordingSha256":audio,
            "sourceWork":format!("probe-work{i}"),"sourceGroup":format!("probe-group{i}"),
            "recordingWork":format!("recording-work{i}"),"recordingSource":format!("recording-group{i}"),
            "speaker":"performer:fixture","partition":if heldout{"heldout"}else{"fit"},"sampleInterval":[0,80],"sampleRate":48000,
            "document":{"schema":"asterion.independent-oral-nasal-pressure/1","epistemic":"independently-observed",
                "junctionConvention":"incident-pressure-waves/common-junction-pressure","pressureUnit":"Pa","lengthUnit":"m",
                "canonicalIdentity":"CH:test","speaker":"performer:fixture","recordingSha256":audio,"protocolRevision":"calibration:0",
                "gestureId":"vocal:velum","gestureSourceRevision":"test:gesture-model","sampleRate":48000,"afterOralSection":1,
                "nasalSections":[{"lengthMeters":0.018,"areaOverOralSum":null},{"lengthMeters":0.024,"areaOverOralSum":0.22}],
                "observations":observations}})
    }

    #[test]
    fn exact_independent_three_port_probes_recover_equivalent_affine_inlet_not_anatomy(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let data=json!([capture(0,false),capture(1,false),capture(2,true)]);
        let result=fit(&json!("CH:test"),&policy(),&data,&mut b,&cancel).unwrap();
        assert_eq!(result["state"],"fitted-heldout-verified-equivalent-acoustic-branch");
        for (field,expected) in [("entranceOffset",0.15),("entranceSlope",0.4),("terminalReflection",-0.25)]{
            assert!((result["branch"][field].as_f64().unwrap()-expected).abs()<1e-10);
        }
        assert_eq!(result["branch"]["registerRanges"]["modal"],json!([0.2,0.8]));
        assert_eq!(result["canonicalAnatomy"],false);
    }

    #[test]
    fn mixed_audio_wrong_performer_and_independent_geometry_contradiction_never_materialize_branch(){
        let cancel=AtomicBool::new(false);let mut b=Budget::new(1_000_000,1_000_000);
        let mut data=json!([capture(0,false),capture(1,false),capture(2,true)]);
        data[2]["document"]["nasalSections"][1]["lengthMeters"]=json!(0.1);
        assert!(fit(&json!("CH:test"),&policy(),&data,&mut b,&cancel).unwrap()["branch"].is_null());
        data[2]=capture(2,true);data[2]["sourceWork"]=data[0]["recordingWork"].clone();
        assert!(fit(&json!("CH:test"),&policy(),&data,&mut b,&cancel).is_err());
        data[2]=capture(2,true);data[2]["speaker"]=json!("performer:other");
        assert!(fit(&json!("CH:test"),&policy(),&data,&mut b,&cancel).is_err());
        data[2]=capture(2,true);data[2]["document"]["epistemic"]=json!("inferred-from-mixed-audio");
        assert!(fit(&json!("CH:test"),&policy(),&data,&mut b,&cancel).is_err());
    }
}
