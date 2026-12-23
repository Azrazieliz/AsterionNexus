//! One durable authored nonperiodic liquid window per renderer task stage.
//! The task runtime authenticates the frontier. The native equation digest
//! additionally prevents reusing a valid stage with a different source plan.
use super::*;

fn merge_conservation(mut before:Value,mut win:Value,step:usize,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    for key in ["state","actualGrid","actualCellBedLevelsMetres","stationaryOriginalBaffleFaces",
        "independentlyRecountedLiquidCompartments","admittedOvertoppingCrests","wetOnly","closureRequired","materialIncidence","actualPrescribedMovingCrests","prescribedCrestKinematics"]{
        if before[key]!=win[key]{return Err("E_BINDING: resumed liquid topology or source profile changed".into());}
    }
    energy::merge(&mut before["mechanicalEnergy"],&win["mechanicalEnergy"])?;
    grid::merge_hydraulic(&mut before["hydraulicTopology"],&win["hydraulicTopology"])?;
    if !before["movingBottomExchange"].is_null()||!win["movingBottomExchange"].is_null(){
        if before["frames"][step-1]["movingBottomStates"]!=win["initialMovingBottomStates"]||
            before["frames"][step-1]["actualBedLevelsMetres"]!=win["initialActualBedLevelsMetres"]{
            return Err("E_BINDING: actual moving bottom shared boundary changed".into());}
        bottom::merge(&mut before["movingBottomExchange"],&win["movingBottomExchange"])?;
    }
    if !(before["independentMomentum"].is_null()&&win["independentMomentum"].is_null()){
        momentum::merge(&mut before["independentMomentum"],&win["independentMomentum"],b,c)?;
    }
    for key in ["observedVolumeAndTracerResidualCubicMetres","observedCompartmentVolumeAndTracerResidualCubicMetres"]{
        if before[key].is_null()&&win[key].is_null(){continue;}
        for i in 0..2{
            before[key][i]=json!(real(&before[key][i])?.max(real(&win[key][i])?));
        }
    }
    let sweep="maximumObservedMovingCrestSweepPerSubstepMetres";
    if !(before[sweep].is_null()&&win[sweep].is_null()){
        before[sweep]=json!(real(&before[sweep])?.max(real(&win[sweep])?));
    }
    let merge_interval=|old:&Value,new:&Value,absolute:bool|->Result<Value>{
        let read=|v:&Value|->Result<interval::Range>{
            let lo=real(&v[0])?;let hi=real(&v[1])?;
            if lo>hi||absolute&&lo<0.{return Err("E_BINDING: actual directed liquid diagnostic interval".into());}
            Ok(interval::Range::interval(lo,hi))
        };
        let range=read(old)?.add(read(new)?);
        if !range.defined{return Err("E_NUMERIC: aggregate native liquid reaction or crest transfer".into());}
        Ok(json!([if absolute{range.low.max(0.)}else{range.low},range.high]))
    };
    if !before["immersedPlanarSolidExchange"].is_null()||!win["immersedPlanarSolidExchange"].is_null(){
        if before["frames"][step-1]["immersedPlanarSolid"]!=win["initialImmersedPlanarSolid"]||
            before["frames"][step-1]["actualBedLevelsMetres"]!=win["initialActualBedLevelsMetres"]||
            before["frames"][step-1]["floatingHullWetState"]!=win["initialFloatingHullWetState"]{
            return Err("E_BINDING: recovered planar hull and actual shared bed or wetted phase changed between windows".into());
        }
        planar::merge(&mut before["immersedPlanarSolidExchange"],&win["immersedPlanarSolidExchange"])?;
    }
    if !before["immersedFleetExchange"].is_null()||!win["immersedFleetExchange"].is_null(){
        if before["frames"][step-1]["immersedFleet"]!=win["initialImmersedFleet"]||
            before["frames"][step-1]["actualBedLevelsMetres"]!=win["initialActualBedLevelsMetres"]{
            return Err("E_BINDING: exact concurrent hull/occupied liquid state changed across resumed windows".into());
        }
        fleet::merge(&mut before["immersedFleetExchange"],&win["immersedFleetExchange"])?;
    }
    let next_particle=&win["immersedParticleExchange"];
    if before["immersedParticleExchange"].is_null()!=next_particle.is_null(){
        return Err("E_BINDING: resumed original immersed particle scope changed".into());
    }
    if !next_particle.is_null(){
        let reciprocal=!next_particle["reciprocalCrossColumnExchange"].is_null();
        if (!next_particle["prescribedCrossColumnExchange"].is_null()||reciprocal)&&
            before["frames"][step-1]["actualBedLevelsMetres"]!=win["initialActualBedLevelsMetres"]{
            return Err("E_BINDING: actual moving solid hydraulic occupancy changed at the recovered shared clock".into());
        }
        if before["frames"][step-1]["immersedParticle"]!=win["initialImmersedParticle"]{
            return Err("E_BINDING: verified immersed body phase changed at the recovered shared clock".into());
        }
        let first_particle=&mut before["immersedParticleExchange"];
        for key in ["schema","component","cell","worldAxis","adjacentWetSupport","relativeLawIndependentlyObserved","displacedVolumeModel","residentDisplacedSolid"]{
            if first_particle[key]!=next_particle[key]{
                return Err("E_BINDING: unchanged actual immersed tracer physical authority".into());
            }
        }
        let last_support=&next_particle["partialMovingFloorSupport"];
        if !first_particle["partialMovingFloorSupport"].is_null()||!last_support.is_null(){
            let first_support=first_particle.get_mut("partialMovingFloorSupport").ok_or("E_BINDING: initial moving-floor tracer proof missing")?;
            if first_support["law"]!=particle::PARTIAL_FLOOR_LAW||last_support["law"]!=particle::PARTIAL_FLOOR_LAW{
                return Err("E_BINDING: unchanged partial moving-floor tracer proof law".into());
            }
            first_support["observedSubsteps"]=json!(size(&first_support["observedSubsteps"])?.checked_add(size(&last_support["observedSubsteps"])?)
                .ok_or("E_LIMIT: accumulated independent tracer wet-support observations")?);
        }
        let count=size(&first_particle["observedSubsteps"])?.checked_add(size(&next_particle["observedSubsteps"])?)
            .ok_or("E_LIMIT: retained total actual immersed tracer exchanges")?;
        if next_particle["anchoredRotor"].is_null(){
            for key in ["bodyMomentumTransferNewtonSeconds","dissipatedExchangeEnergyJoules"]{
                first_particle[key]=merge_interval(&first_particle[key],&next_particle[key],false)?;
            }
        }
        particle::rotor::merge(&mut first_particle["anchoredRotor"],&next_particle["anchoredRotor"])?;
        for key in ["prescribedCrossColumnExchange","reciprocalCrossColumnExchange"]{
            if !first_particle[key].is_null()||!next_particle[key].is_null(){
                particle::cross::merge(&mut first_particle[key],&next_particle[key])?;
            }
        }
        particle_momentum::merge(&mut first_particle["wholeHorizontalMomentum"],&next_particle["wholeHorizontalMomentum"])?;
        first_particle["observedSubsteps"]=json!(count);
    }
    for key in ["stationaryBaffleReactionImpulsePerDensity","crestAndBedReactionImpulsePerDensity"]{
        if before[key].is_null()&&win[key].is_null(){continue;}
        for i in 0..2{
            b.charge(48,c)?;
            before[key][i]=merge_interval(&before[key][i],&win[key][i],false)?;
        }
    }
    if !(before["absoluteCrestTransferCubicMetres"].is_null()&&win["absoluteCrestTransferCubicMetres"].is_null()){
        for i in 0..2{for j in 0..2{
            b.charge(48,c)?;
            before["absoluteCrestTransferCubicMetres"][i][j]=merge_interval(
                &before["absoluteCrestTransferCubicMetres"][i][j],&win["absoluteCrestTransferCubicMetres"][i][j],true)?;
        }}
    }
    let end=win["exactSourceClock"][1].take();
    let old=before["exactSourceClock"].as_array_mut().filter(|v|v.len()==step+1)
        .ok_or("E_CLOCK: retained native liquid source intervals")?;
    if old.last()!=Some(&win["exactSourceClock"][0]){
        return Err("E_CLOCK: native liquid window cannot skip or duplicate an actual key".into());
    }
    old.push(super::super::copy(&end,b,c)?);
    let topology=&mut before["wetTopology"];let next_topology=&mut win["wetTopology"];
    if topology.is_null()!=next_topology.is_null(){return Err("E_BINDING: resumed wet subcomplex presence changed".into());}
    if !topology.is_null(){
        for field in ["schema","component","rows","columns","verticalAxis","maximumBoundaryEdgesPerKey",
            "sourceCellVertices","sourceHeightCoordinates","sourceFaceCells","sourceFaceMaterials","interpolation",
            "sourcePlanarCoordinates","sourceCellBedLevelsMetres","sourceFaceCorners","planarGridLinesMetres","physicalCellSpacingMetres","planarRegistrationMetres",
            "maximumCellVolumeMismatchCubicMetres","projectedWinding","wholeOriginalWetFootprintCoverageProved",
            "scope","boundaryIncidence","wholePhysicalCellCoverageProved","continuousWetFrontProved"]{
            let retained=super::super::held(&topology[field],b,c)?;b.charge(retained,c)?;
            if topology[field]!=next_topology[field]{return Err("E_BINDING: resumed wet subcomplex incidence changed".into());}
        }
        let prior=topology["keys"].as_array_mut().filter(|v|v.len()==step+1).ok_or("E_CLOCK: retained wet subcomplex key extent")?;
        let next=next_topology["keys"].as_array_mut().filter(|v|v.len()==2).ok_or("E_CLOCK: resumed wet subcomplex window extent")?;
        let retained=super::super::held(&next[0],b,c)?;b.charge(retained,c)?;
        if prior.last()!=Some(&next[0])||next[1]["time"]!=end{return Err("E_BINDING: resumed wet topology differs at the shared boundary".into());}
        prior.push(next[1].take());
    }
    let win_drive=win["clippedForceEvidence"].take();
    if before["clippedForceEvidence"].is_null()!=win_drive.is_null(){return Err("E_BINDING: resumed clipped-force liquid coverage changed".into());}
    if !win_drive.is_null(){
        let next=array(&win_drive)?;
        if next.len()!=1||next[0]["start"]!=win["exactSourceClock"][0]||next[0]["end"]!=end{
            return Err("E_CLOCK: resumed clipped force must cover the real fluid interval".into());
        }
        before["clippedForceEvidence"].as_array_mut().filter(|rows|rows.len()==step)
            .ok_or("E_BINDING: complete prior clipped-force liquid coverage")?.push(super::super::copy(&next[0],b,c)?);
    }
    let material=&mut before["dyeMaterialChannels"];let current=&mut win["dyeMaterialChannels"];
    if material.is_null()!=current.is_null(){return Err("E_BINDING: native liquid material channel presence changed".into());}
    if !current.is_null(){
        if material["schema"]!=current["schema"]||material["times"][step]!=current["times"][0]{
            return Err("E_CLOCK: actual native liquid material checkpoint clock".into());
        }
        material["times"].as_array_mut().filter(|v|v.len()==step+1)
            .ok_or("E_CLOCK: complete prior liquid material time extent")?.push(end);
        let rows=material["channels"].as_array_mut().ok_or("E_BINDING: previous liquid material channels")?;
        let next=current["channels"].as_array_mut().filter(|v|v.len()==rows.len()).ok_or("E_BINDING: unchanged native liquid material incidence")?;
        for (old,new) in rows.iter_mut().zip(next){
            b.charge(96,c)?;
            for key in ["component","material","property","interpolation"]{
                if old[key]!=new[key]{return Err("E_BINDING: original liquid material authority changed on resume".into());}
            }
            if old["values"][step]!=new["values"][0]{return Err("E_BINDING: liquid channel has a discontinuous restarted phase".into());}
            if old["interpolation"]==CONSERVED_DYE_INTERPOLATION{
                let prior=&mut old["conservedTracer"];let current=&mut new["conservedTracer"];
                for key in ["schema","cell","clearLinearRGB","fullLinearRGB"]{
                    if prior[key]!=current[key]{return Err("E_BINDING: exact authored tracer palette or cell changed on resumption".into());}
                }
                let values=prior["waterAndDyeMetres"].as_array_mut().filter(|v|v.len()==step+1)
                    .ok_or("E_EVIDENCE: complete retained water and tracer material registers")?;
                let resumed=current["waterAndDyeMetres"].as_array_mut().filter(|v|v.len()==2)
                    .ok_or("E_EVIDENCE: exact joined water and tracer material registers")?;
                if values.last()!=Some(&resumed[0]){
                    return Err("E_EVIDENCE: displayed dye cannot change its actual conserved state at a resumed window".into());
                }
                values.push(resumed[1].take());
            }
            let tail=new["values"][1].take();
            old["values"].as_array_mut().filter(|v|v.len()==step+1).ok_or("E_BINDING: exact retained material trajectory extent")?.push(tail);
        }
    }
    let mut captured=win["frames"].take();
    let row=captured.as_array_mut().filter(|v|v.len()==1).ok_or("E_BINDING: actual single liquid source interval")?.pop()
        .ok_or("E_BINDING: actual verified liquid endpoint")?;
    before["frames"].as_array_mut().filter(|v|v.len()==step).ok_or("E_BINDING: exact prior liquid-state coverage")?.push(row);
    // Nonperiodic closure is diagnostic, compared to the original entry,
    // never to the latest resumed window's initial conditions.
    let baseline=array(&before["initialState"])?;
    let terminal=array(&before["frames"][step]["state"])?;
    if baseline.len()!=terminal.len(){return Err("E_BINDING: retained liquid field extent changed".into());}
    let fields=array(baseline.first().ok_or("E_BINDING: nonempty actual liquid field")?)?.len();
    if !(3..=4).contains(&fields){return Err("E_BINDING: actual native liquid channel arity".into());}
    let mut closure=vec![0f64;fields];
    for (a,z) in baseline.iter().zip(terminal){
        b.charge(96,c)?;
        for k in 0..fields{
            let delta=interval::Range::exact(real(&a[k])?).sub(interval::Range::exact(real(&z[k])?));
            if !delta.defined{return Err("E_NUMERIC: complete original native liquid displacement ledger".into());}
            closure[k]=closure[k].max(delta.low.abs().max(delta.high.abs()));
        }
    }
    before["observedClosureResidual"]=json!(closure);
    Ok(before)
}

fn periodic_stage(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    const FRONTIER:&str="asterion.native-periodic-liquid-pass-frontier/1";
    let source=&inputs["source"];let prior=&inputs["frontier"];let config=&source["channel"];
    let times=array(&source["times"])?;
    let maximum=size(&program["fluid"]["maximumSubsteps"])?;
    if times.len()<2||times.len()-1>maximum||cycle::rational(&times[0])?.numerator!=0{
        return Err("E_SCOPE: actual native periodic preparation begins on the original signed phase clock".into());
    }
    let max_warm=config.get("maximumWarmCycles").map(size).transpose()?.unwrap_or(0);
    let axes=if config["grid"].is_null(){1}else{2};
    let fields=if axes==1{3}else{4};
    let plan=super::super::integration::journal_digest(program,source,b,c)?;
    let (attempts,used,mut aggregate)=if prior.is_null(){(0,0,RunEvidence::default())}else{
        let attempts=size(&prior["completedWarmPasses"])?;
        let used=size(&prior["verifiedSubsteps"])?;
        if prior["schema"]!=FRONTIER||prior["planDigest"]!=plan||!(1..=max_warm).contains(&attempts)||used<attempts
            ||prior["terminalClock"]!=times[times.len()-1]{
            return Err("E_BINDING: stale or incomplete actual periodic liquid warm-pass frontier".into());
        }
        energy::bind_receipt(&prior["mechanicalEnergy"],source,program,&prior["actualCellBedLevelsMetres"],used,b,c)?;
        momentum::bind_receipt(&prior["independentMomentum"],config,axes,used,b,c)?;
        (attempts,used,RunEvidence{steps:used,energy:super::super::copy(&prior["mechanicalEnergy"],b,c)?,
            momentum:super::super::copy(&prior["independentMomentum"],b,c)?})
    };
    let remainder=maximum.checked_sub(used).filter(|v|*v>0).ok_or("E_LIMIT: actual total periodic liquid preparation and publication work")?;
    let mut solved=b.with_live_scope(|b|->Result<Value>{
        let mut actual=super::super::copy(source,b,c)?;
        let mut actual_program=super::super::copy(program,b,c)?;
        actual_program["fluid"]["maximumSubsteps"]=json!(remainder);
        if attempts!=0{
            let next=prior["nextInitialState"].as_array().filter(|rows|rows.len()==config["initialState"].as_array().map_or(0,Vec::len))
                .ok_or("E_BINDING: actual retained periodic liquid field extent")?;
            let mut next_heights=Vec::new();b.reserve(bytes(next.len(),32)?)?;
            for row in next{
                b.charge(64,c)?;
                let values=row.as_array().filter(|v|v.len()==fields).ok_or("E_BINDING: exact periodic liquid field components")?;
                for value in values{real(value)?;}
                next_heights.push(real(&values[0])?);
            }
            actual["channel"]["initialState"]=super::super::copy(&prior["nextInitialState"],b,c)?;
            let coordinates=actual["initial"]["coordinates"].as_array_mut().ok_or("E_BINDING: actual periodic liquid native position domain")?;
            for target in array(&config["coordinateTargets"])?{
                b.charge(48,c)?;
                let cell=size(&target["cell"])?;
                let coordinate=size(&target["coordinate"])?;
                let depth=*next_heights.get(cell).ok_or("E_BINDING: actual periodic liquid prepared cell index")?;
                let elevation=depth+real(&target["bedLevelMetres"])?;
                if !elevation.is_finite(){return Err("E_NUMERIC: prepared periodic liquid world surface elevation".into());}
                *coordinates.get_mut(coordinate).ok_or("E_BINDING: actual periodic liquid prepared surface coordinate")?=json!(elevation);
            }
        }
        animate_window_with_trial(&actual_program,&actual,Some(&config["initialState"]),Some(attempts),None,None,None,None,b,c)
    })?;
    let retained=super::super::held(&solved,b,c)?;b.reserve(retained)?;
    let unclosed=solved["state"]=="actual-unclosed-periodic-liquid-trial";
    let proof=if unclosed{&solved}else{&solved["conservation"]};
    let actual=size(&proof["verifiedSubsteps"])?;
    energy::bind_receipt(&proof["mechanicalEnergy"],source,program,&proof["actualCellBedLevelsMetres"],actual,b,c)?;
    momentum::bind_receipt(&proof["independentMomentum"],config,axes,actual,b,c)?;
    if axes==2&&proof["hydraulicTopology"]["observedSubsteps"].as_u64()!=Some(u64::try_from(actual)?){
        return Err("E_BINDING: actual periodic grid hydraulic substep coverage".into());
    }
    aggregate.add(actual,&proof["mechanicalEnergy"],&proof["independentMomentum"],b,c)?;
    let total=used.checked_add(actual).filter(|n|*n<=maximum).ok_or("E_LIMIT: original aggregate verified periodic liquid substeps")?;
    b.reserve(4096)?;
    if unclosed{
        if attempts>=max_warm{return Err("E_UNIDENTIFIED: actual periodic liquid phase remains open after its signed warm-pass grant".into());}
        let mut frontier=json!({"schema":FRONTIER,"planDigest":plan,"completedWarmPasses":attempts+1,
            "verifiedSubsteps":total,"terminalClock":times[times.len()-1],"mechanicalEnergy":aggregate.energy,
            "independentMomentum":aggregate.momentum});
        frontier["nextInitialState"]=solved["nextInitialState"].take();
        frontier["actualCellBedLevelsMetres"]=solved["actualCellBedLevelsMetres"].take();
        return Ok(json!({"complete":false,"frame":null,"conservation":null,"solution":null,"frontier":frontier}));
    }
    let mut shared=aggregate.scope(actual,total)?;
    let final_evidence=&mut solved["conservation"];
    final_evidence["verifiedSubsteps"]=json!(total);
    for field in ["publishedVerifiedSubsteps","discardedWarmVerifiedSubsteps","aggregateIndependentWarmAndPublishedEvidence"]{
        final_evidence[field]=shared[field].take();
    }
    final_evidence["periodicWarmPassesJournaled"]=json!(attempts);
    Ok(json!({"complete":true,"frame":null,"conservation":null,"solution":solved,"frontier":null}))
}

pub(in crate::owned_mechanics) fn stage(program:&Value,inputs:&Value,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let source=&inputs["source"];
    if source["channel"]["schema"]==environment_pressure::SCHEMA{return environment_pressure::stage(program,inputs,b,c);}
    if source.get("immersedParticleContinuation").is_some()||source.get("immersedFleetContinuation").is_some()||source.get("immersedPlanarSolidContinuation").is_some()||source.get("floatingHullInterface").is_some(){
        return Err("E_PERMISSION: authored source cannot provide a native tracer recovery state".into());
    }
    if source["periodic"]==true{return periodic_stage(program,inputs,b,c);}
    let prior=&inputs["frontier"];
    let times=array(&source["times"])?;
    let maximum=size(&program["fluid"]["maximumSubsteps"])?;
    if source["periodic"]!=false||times.len()<2||times.len()-1>maximum||cycle::rational(&times[0])?.numerator!=0||
        source["channel"]["maximumWarmCycles"].as_u64().unwrap_or(0)!=0||
        array(&source["channel"]["accelerationMetresPerSecondSquared"])?.len()+1!=times.len()||
        !source["channel"]["grid"].is_null()&&array(&source["channel"]["grid"]["accelerationAcrossMetresPerSecondSquared"])?.len()+1!=times.len(){
        return Err("E_SCOPE: original authored nonperiodic liquid clock and complete source forcing".into());
    }
    let clipped=if source["clippedForceWindows"].is_null(){&[][..]}else{array(&source["clippedForceWindows"])?};
    if !clipped.is_empty()&&clipped.len()+1!=times.len(){return Err("E_CLOCK: complete original clipped-force liquid schedule".into());}
    let plan=super::super::integration::journal_digest(program,source,b,c)?;
    let axes=if source["channel"]["grid"].is_null(){1}else{2};
    let (step,used)=if prior.is_null(){(0,0)}else{
        let step=size(&prior["sourceStep"])?;
        let used=size(&prior["verifiedSubsteps"])?;
        if prior["schema"]!="asterion.native-liquid-window-frontier/2"||prior["planDigest"]!=plan||
            !(1..times.len()-1).contains(&step)||used<step||prior["clock"]!=times[step]||
            prior["conservation"]["verifiedSubsteps"]!=prior["verifiedSubsteps"]||
            prior["conservation"]["publishedVerifiedSubsteps"]!=prior["verifiedSubsteps"]||
            prior["conservation"]["discardedWarmVerifiedSubsteps"]!=0||
            prior["conservation"]["exactSourceClock"].as_array().is_none_or(|v|v.as_slice()!=&times[..=step])||
            prior["conservation"]["frames"].as_array().is_none_or(|v|v.len()!=step)||
            prior["conservation"]["frames"][step-1]["time"]!=prior["clock"]||
            if clipped.is_empty(){!prior["conservation"]["clippedForceEvidence"].is_null()}else{
                prior["conservation"]["clippedForceEvidence"].as_array().is_none_or(|rows|rows.len()!=step)
            }{
            return Err("E_BINDING: stale or incomplete original native liquid checkpoint".into());
        }
        if !source["channel"]["immersedParticle"].is_null(){
            let exchange=&prior["conservation"]["immersedParticleExchange"];
            let body=&prior["conservation"]["frames"][step-1]["immersedParticle"];
            let expect_solid=!source["channel"]["immersedParticle"]["residentDisplacedSolid"].is_null();
            if exchange["observedSubsteps"]!=prior["verifiedSubsteps"]||exchange["component"]!=source["channel"]["immersedParticle"]["component"]||
                body!=&prior["immersedParticle"]||exchange["displacedVolumeModel"]!=expect_solid
                ||exchange["residentDisplacedSolid"].is_null()==expect_solid{
                return Err("E_BINDING: resumed physical tracer state or exchange ledger changed".into());
            }
            if source["channel"]["immersedParticle"]["anchoredRotor"].is_null(){particle::State::read(body)?;}
            else{particle::State::read_rotor(body)?;}
        }
        if !source["channel"]["immersedFleet"].is_null()&&
            prior["immersedFleet"]!=prior["conservation"]["frames"][step-1]["immersedFleet"]{
            return Err("E_BINDING: recovered concurrent immersed hull phase no longer matches authenticated previous window".into());
        }
        if !source["channel"]["immersedPlanarSolid"].is_null()&&
            prior["immersedPlanarSolid"]!=prior["conservation"]["frames"][step-1]["immersedPlanarSolid"]{
            return Err("E_BINDING: recovered planar hull state no longer matches authenticated previous window".into());
        }
        planar::bind(&source["channel"],program,&prior["conservation"],used,b,c)?;
        fleet::bind(&source["channel"],program,&prior["conservation"],used,b,c)?;
        momentum::bind_receipt(&prior["conservation"]["independentMomentum"],&source["channel"],axes,used,b,c)?;
        if axes==2&&prior["conservation"]["hydraulicTopology"]["observedSubsteps"].as_u64()!=Some(u64::try_from(used)?){
            return Err("E_BINDING: retained actual hydraulic substep coverage".into());
        }
        grid::bind_lateral_hydraulic(&source["channel"],&prior["conservation"]["hydraulicTopology"],used,b,c)?;
        grid::bind_hull_apertures(&source["channel"],&prior["conservation"]["hydraulicTopology"],used,b,c)?;
        bind_conserved_dye(&source["channel"],&prior["conservation"],step,b,c)?;
        energy::bind_receipt(&prior["conservation"]["mechanicalEnergy"],source,program,&prior["conservation"]["actualCellBedLevelsMetres"],used,b,c)?;
        bottom::bind_receipt(&prior["conservation"],&source["channel"],used,b,c)?;
        particle::bind_partial_support(&source["channel"],&prior["conservation"]["immersedParticleExchange"],used,b,c)?;
        bottom::bind_original(source,&prior["conservation"],b,c)?;
        particle::cross::bind(&source["channel"],&prior["conservation"],used,b,c)?;
        particle_momentum::bind(source,program,&prior["conservation"],used,b,c)?;
        particle::rotor::bind(&source["channel"],program,&prior["conservation"],used)?;
        (step,used)
    };
    let bound=maximum;
    let remaining=bound.checked_sub(used).filter(|v|*v>0).ok_or("E_LIMIT: original cumulative liquid substep grant")?;
    let mut solved=b.with_live_scope(|b|->Result<_>{
        let mut actual=super::super::copy(source,b,c)?;
        let mut actual_program=super::super::copy(program,b,c)?;
        b.reserve(4096)?;
        actual_program["fluid"]["maximumSubsteps"]=json!(remaining);
        actual["times"]=json!([times[step],times[step+1]]);
        actual["channel"]["accelerationMetresPerSecondSquared"]=json!([source["channel"]["accelerationMetresPerSecondSquared"][step]]);
        if !actual["channel"]["grid"].is_null(){
            actual["channel"]["grid"]["accelerationAcrossMetresPerSecondSquared"]=json!([source["channel"]["grid"]["accelerationAcrossMetresPerSecondSquared"][step]]);
        }
        if let Some(window)=clipped.get(step){
            actual["clippedForceWindows"]=Value::Array(vec![super::super::copy(window,b,c)?]);
        }
        crest::slice_for_stage(&mut actual,step)?;
        if step!=0{
            actual["channel"]["initialState"]=super::super::copy(&prior["conservation"]["frames"][step-1]["state"],b,c)?;
            actual["initial"]=super::super::copy(&prior["state"],b,c)?;
        }
        let tracer_resume=if step!=0&&!source["channel"]["immersedParticle"].is_null(){
            Some(particle::Resume{
                state:if source["channel"]["immersedParticle"]["anchoredRotor"].is_null(){particle::State::read(&prior["immersedParticle"])?}
                    else{particle::State::read_rotor(&prior["immersedParticle"])?},
                name:source["channel"]["immersedParticle"]["component"].as_str().ok_or("E_BINDING: actual traced body identity")?,
                original_coordinates:array(&source["initial"]["coordinates"])?,
            })
        }else{None};
        let fleet_resume=if step!=0&&!source["channel"]["immersedFleet"].is_null(){Some(fleet::Resume{
            states:&prior["immersedFleet"],original_coordinates:array(&source["initial"]["coordinates"])?,
        })}else{None};
        let planar_resume=if step!=0&&!source["channel"]["immersedPlanarSolid"].is_null(){Some(planar::Resume{
            state:&prior["immersedPlanarSolid"],originals:array(&source["initial"]["coordinates"])?,
        })}else{None};
        let bottom_resume=if step!=0&&!source["channel"]["movingBottomCoupling"].is_null(){Some(bottom::Resume{
            states:&prior["conservation"]["frames"][step-1]["movingBottomStates"],original_coordinates:array(&source["initial"]["coordinates"])?,
        })}else{None};
        animate_window_with_trial(&actual_program,&actual,Some(&source["channel"]["initialState"]),None,tracer_resume,fleet_resume,planar_resume,bottom_resume,b,c)
    })?;
    let retained=super::super::held(&solved,b,c)?;b.reserve(retained)?;
    let win=solved["conservation"].take();
    let actual=size(&win["verifiedSubsteps"])?;
    let total=used.checked_add(actual).filter(|v|actual>0&&*v<=bound).ok_or("E_LIMIT: verified summed liquid substeps")?;
    let mut conservation=if step==0{win}else{
        merge_conservation(super::super::copy(&prior["conservation"],b,c)?,win,step,b,c)?
    };
    planar::bind(&source["channel"],program,&conservation,total,b,c)?;
    fleet::bind(&source["channel"],program,&conservation,total,b,c)?;
    momentum::bind_receipt(&conservation["independentMomentum"],&source["channel"],axes,total,b,c)?;
    if axes==2&&conservation["hydraulicTopology"]["observedSubsteps"].as_u64()!=Some(u64::try_from(total)?){
        return Err("E_BINDING: complete actual staged hydraulic substep coverage".into());
    }
    grid::bind_lateral_hydraulic(&source["channel"],&conservation["hydraulicTopology"],total,b,c)?;
    grid::bind_hull_apertures(&source["channel"],&conservation["hydraulicTopology"],total,b,c)?;
    bind_conserved_dye(&source["channel"],&conservation,step+1,b,c)?;
    energy::bind_receipt(&conservation["mechanicalEnergy"],source,program,&conservation["actualCellBedLevelsMetres"],total,b,c)?;
    bottom::bind_receipt(&conservation,&source["channel"],total,b,c)?;
    particle::bind_partial_support(&source["channel"],&conservation["immersedParticleExchange"],total,b,c)?;
    bottom::bind_original(source,&conservation,b,c)?;
    particle::cross::bind(&source["channel"],&conservation,total,b,c)?;
    particle_momentum::bind(source,program,&conservation,total,b,c)?;
    particle::rotor::bind(&source["channel"],program,&conservation,total)?;
    conservation["verifiedSubsteps"]=json!(total);
    conservation["publishedVerifiedSubsteps"]=json!(total);
    conservation["sourceWindowsJournaled"]=json!(step+1);
    conservation["substepCheckpointGranularity"]=json!("atomic finite-volume interval between consecutive original source keys");
    let complete=step+2==times.len();
    let mut frontier=if complete{Value::Null}else{
        json!({"schema":"asterion.native-liquid-window-frontier/2","planDigest":plan,"sourceStep":step+1,
            "clock":times[step+1],"verifiedSubsteps":total})
    };
    let mut result=json!({"complete":complete,"frame":null,"frontier":null,"conservation":null,"solution":null});
    result["frame"]=solved["frames"].as_array_mut().filter(|v|v.len()==1).ok_or("E_BINDING: one actual observed liquid posing window")?
        .pop().ok_or("E_BINDING: missing actual verified liquid pose")?;
    if complete{result["conservation"]=conservation;}else{
        if !source["channel"]["immersedParticle"].is_null(){
            frontier["immersedParticle"]=super::super::copy(&conservation["frames"][step]["immersedParticle"],b,c)?;
        }
        if !source["channel"]["immersedFleet"].is_null(){
            frontier["immersedFleet"]=super::super::copy(&conservation["frames"][step]["immersedFleet"],b,c)?;
        }
        if !source["channel"]["immersedPlanarSolid"].is_null(){
            frontier["immersedPlanarSolid"]=super::super::copy(&conservation["frames"][step]["immersedPlanarSolid"],b,c)?;
        }
        frontier["state"]=solved["state"].take();
        frontier["conservation"]=conservation;
        result["frontier"]=frontier;
    }
    Ok(result)
}

#[cfg(test)]
mod future_source_window_fixtures{
    use super::*;

    #[test]
    fn actual_moving_bottom_mesh_pressure_displacement_and_stage_reopen(){
        let c=AtomicBool::new(false);let budget=||Budget::new(1<<28,1<<30);
        let times=[json!({"numerator":0,"denominator":1}),json!({"numerator":1,"denominator":64}),json!({"numerator":1,"denominator":32})];
        let mut positions=Vec::new();let mut bindings=Vec::new();let mut vertices=Vec::new();let mut triangles=Vec::new();let mut targets=Vec::new();
        for (name,n,width,height) in [("water",4usize,2usize,0.5),("floor",9,3,0.)]{
            let start=vertices.len();
            for v in 0..n{
                let base=positions.len();let bias=if name=="water"{0.5}else{0.};
                let point=[(v%width)as f64+bias,height,(v/width)as f64+bias];
                for (axis,value) in point.into_iter().enumerate(){bindings.push(json!({"kind":"component","id":name,"vertex":v,"axis":axis,"frame":"world","unit":"m"}));positions.push(value);}
                vertices.push(json!({"id":{"component":name,"vertex":v},"source":{"component":name,"vertex":v},
                    "position":(0..3).map(|k|json!({"op":"coordinate","index":base+k})).collect::<Vec<_>>()}));
                if name=="water"{targets.push(json!({"cell":v,"coordinate":base+1,"bedLevelMetres":0.}));}
            }
            for cell in 0..(width-1)*(width-1){
                let a=cell%(width-1)+cell/(width-1)*width;
                for (k,face) in [[a,a+1,a+width+1],[a,a+width+1,a+width]].into_iter().enumerate(){
                    let i=2*cell+k;
                    triangles.push(json!({"id":{"component":name,"triangle":i},"source":{"component":name,"triangle":i},
                        "vertices":face.map(|v|start+v),"sourceMaterial":i,"thickness":0.}));
                }
            }
        }
        let source=json!({"periodic":false,"trajectory":{"interpolation":"linear"},"times":times,"coordinates":positions.len(),
            "collidingNativeSurface":true,"bindings":bindings,"initial":{"coordinates":positions,"velocity":vec![0.;positions.len()],"multipliers":[]},
            "collisionGeometry":{"schema":"asterion.mechanical-collision-geometry/1","positionUnit":"m","frame":"world",
                "sourceBindings":bindings,"vertices":vertices,"triangles":triangles,"surfacePhysics":{"water":{"domain":"surface"},"floor":{"domain":"surface"}}},
            "channel":{"schema":"asterion.native-conserved-shallow-liquid-channel/1","component":"water","verticalAxis":1,
                "boundary":"reflecting","initialState":vec![[0.5,0.,0.125,0.];4],"minimumDepthMetres":0.001,
                "cellLengthMetres":1.,"channelWidthMetres":2.,"gravityMetresPerSecondSquared":8.,"linearDragPerSecond":0.,
                "courantLimit":0.25,"accelerationMetresPerSecondSquared":[0.,0.],"maximumVolumeResidualCubicMetres":1e-8,
                "maximumTracerResidualCubicMetres":1e-8,"maximumPeriodicDepthDifferenceMetres":1e-6,
                "maximumPeriodicDischargeDifference":1e-6,"maximumPeriodicDyeDifference":1e-6,"coordinateTargets":targets,
                "grid":{"schema":"asterion.native-conserved-shallow-liquid-rectangular-grid/1","rows":2,"columns":2,
                    "maximumPlanarCellBindingErrorMetres":0.01,"accelerationAcrossMetresPerSecondSquared":[0.,0.]},
                "energyVerification":{"schema":"asterion.native-shallow-liquid-energy-policy/1",
                    "maximumAdvectionEnergyIncreasePerDensityPerSubstep":1e-8,"maximumCumulativeAdvectionEnergyIncreasePerDensity":1e-6},
                "momentumVerification":{"schema":"asterion.native-shallow-liquid-momentum-policy/1","maximumMomentumResidualPerDensityPerSubstep":1e-8},
                "movingBottomCoupling":{"schema":"asterion.native-reciprocal-moving-bottom/1","liquidDensityKgPerCubicMetre":1.,
                    "maximumStepSeconds":0.015625,"maximumBottomTravelMetresPerSubstep":0.125,
                    "maximumImpulseResidualNewtonSeconds":1e-8,"maximumWorkResidualJoules":1e-8,"maximumCumulativeWorkResidualJoules":1e-6,
                    "bodies":[{"component":"floor","massKg":2.,"externalForceNewtons":20.,
                        "cellFaces":(0..4).map(|i|json!({"cell":i,"triangles":[2*i,2*i+1]})).collect::<Vec<_>>()}]}}});
        let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"conserved-liquid-channel-stage",
            "fluid":{"maximumCells":16,"maximumSubsteps":64},"maximumExpressionNodes":128,"maximumExpressionDepth":8,
            "continuous":{"maximumIntervals":128,"maximumDepth":12,"minimumParameterWidth":0.0005,"scaledTolerance":0.},
            "collision":{"maximumVertices":32,"maximumTriangles":16,"maximumPairs":128,"leafTriangles":2,
                "maximumCoverageCells":64,"maximumDepth":12,"maximumIntervals":128,"minimumParameterWidth":0.0005}});
        let whole=animate(&program,&source,&mut budget(),&c).unwrap();
        let con=&whole["conservation"];
        assert_eq!(con["frames"][1]["state"],source["channel"]["initialState"]);
        assert_eq!(con["frames"][1]["movingBottomStates"][0]["offsetMetres"],json!(0.0009765625));
        assert_eq!(con["frames"][1]["movingBottomStates"][0]["velocityMetresPerSecond"],json!(0.0625));
        assert_eq!(whole["frames"][1]["state"]["coordinates"][13],json!(0.0009765625));
        assert_eq!(whole["frames"][1]["state"]["coordinates"][1],json!(0.5009765625));
        assert_eq!(con["movingBottomExchange"]["observedBodyHalfUpdates"],json!(4));
        let first=stage(&program,&json!({"source":source,"frontier":null}),&mut budget(),&c).unwrap();
        let final_stage=stage(&program,&json!({"source":source,"frontier":first["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(final_stage["complete"],true);assert_eq!(final_stage["frame"],whole["frames"][1]);
        assert_eq!(final_stage["conservation"]["frames"],con["frames"]);
        let mut forged=first["frontier"].clone();
        forged["conservation"]["frames"][0]["actualBedLevelsMetres"][0]=json!(0.);
        assert!(stage(&program,&json!({"source":source,"frontier":forged}),&mut budget(),&c).is_err());
        let mut forged=first["frontier"].clone();
        forged["conservation"]["movingBottomExchange"]["observedBodyHalfUpdates"]=json!(1);
        assert!(stage(&program,&json!({"source":source,"frontier":forged}),&mut budget(),&c).is_err());
        let mut wrong=source.clone();
        wrong["channel"]["movingBottomCoupling"]["bodies"][0]["cellFaces"][0]["triangles"]=json!([0,2]);
        assert!(animate(&program,&wrong,&mut budget(),&c).is_err());
        // Same physical floor, but the original mesh has two large
        // triangles across all four cells and no per-cell source cut.
        let mut coarse=source.clone();
        let mut geometry=source["collisionGeometry"]["triangles"].as_array().unwrap().iter()
            .filter(|r|r["source"]["component"]!="floor").cloned().collect::<Vec<_>>();
        for (i,ids) in [[4,6,12],[4,12,10]].into_iter().enumerate(){
            geometry.push(json!({"id":{"component":"floor","triangle":i},"source":{"component":"floor","triangle":i},
                "vertices":ids,"sourceMaterial":i,"thickness":0.}));
        }
        coarse["collisionGeometry"]["triangles"]=json!(geometry);
        coarse["channel"]["movingBottomCoupling"]["bodies"][0]=json!({"component":"floor","massKg":2.,"externalForceNewtons":20.,
            "meshFootprint":{"cells":[0,1,2,3],"triangles":[0,1]}});
        let solved=animate(&program,&coarse,&mut budget(),&c).unwrap();
        let actual=&solved["conservation"];
        assert_eq!(actual["frames"],con["frames"]);
        assert_eq!(actual["movingBottomExchange"]["verifiedMeshFootprints"][0]["cells"],json!([0,1,2,3]));
        assert_eq!(actual["movingBottomExchange"]["bodyPressureImpulseNewtonSeconds"],con["movingBottomExchange"]["bodyPressureImpulseNewtonSeconds"]);
        let initial=stage(&program,&json!({"source":coarse,"frontier":null}),&mut budget(),&c).unwrap();
        let follow=stage(&program,&json!({"source":coarse,"frontier":initial["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(follow["conservation"]["frames"],actual["frames"]);
        let mut forged=initial["frontier"].clone();
        forged["conservation"]["movingBottomExchange"]["verifiedMeshFootprints"][0]["triangles"]=json!([0,2]);
        assert!(stage(&program,&json!({"source":coarse,"frontier":forged}),&mut budget(),&c).is_err());
        let mut terraced=source.clone();
        let mut coordinates=source["initial"]["coordinates"].as_array().unwrap()[..12].to_vec();
        let mut bindings=source["bindings"].as_array().unwrap()[..12].to_vec();
        let mut vertices=source["collisionGeometry"]["vertices"].as_array().unwrap()[..4].to_vec();
        let mut faces=source["collisionGeometry"]["triangles"].as_array().unwrap().iter()
            .filter(|row|row["source"]["component"]=="water").cloned().collect::<Vec<_>>();
        for (i,(x,y,z)) in [(0.,0.,0.),(1.,0.,0.),(1.,0.,1.),(0.,0.,1.),
            (1.,0.125,0.),(2.,0.125,0.),(2.,0.125,1.),(1.,0.125,1.)].into_iter().enumerate(){
            let at=coordinates.len();
            for (axis,coordinate) in [x,y,z].into_iter().enumerate(){
                coordinates.push(json!(coordinate));
                bindings.push(json!({"kind":"component","id":"floor","vertex":i,"axis":axis,"frame":"world","unit":"m"}));
            }
            vertices.push(json!({"id":{"component":"floor","vertex":i},"source":{"component":"floor","vertex":i},
                "position":(0..3).map(|k|json!({"op":"coordinate","index":at+k})).collect::<Vec<_>>()}));
        }
        for (i,ids) in [[4,5,6],[4,6,7],[8,9,10],[8,10,11]].into_iter().enumerate(){
            faces.push(json!({"id":{"component":"floor","triangle":i},"source":{"component":"floor","triangle":i},
                "vertices":ids,"sourceMaterial":i,"thickness":0.}));
        }
        terraced["coordinates"]=json!(coordinates.len());
        terraced["initial"]["velocity"]=json!(vec![0.;coordinates.len()]);
        terraced["initial"]["coordinates"]=json!(coordinates);
        terraced["bindings"]=json!(bindings);
        terraced["collisionGeometry"]["sourceBindings"]=json!(bindings);
        terraced["collisionGeometry"]["vertices"]=json!(vertices);
        terraced["collisionGeometry"]["triangles"]=json!(faces);
        terraced["channel"]["coordinateTargets"][1]["bedLevelMetres"]=json!(0.125);
        terraced["channel"]["initialState"][1][0]=json!(0.375);
        terraced["channel"]["movingBottomCoupling"]["bodies"][0]=json!({"component":"floor","massKg":2.,"externalForceNewtons":7.5,
            "meshFootprint":{"cells":[0,1],"triangles":[0,1,2,3]}});
        let full=animate(&program,&terraced,&mut budget(),&c).unwrap();
        let result=&full["conservation"];
        let terminal=&result["frames"][1];
        let motion=real(&terminal["movingBottomStates"][0]["offsetMetres"]).unwrap();
        assert!(motion>0.);
        assert_eq!(terminal["actualBedLevelsMetres"][0],json!(motion));
        assert_eq!(terminal["actualBedLevelsMetres"][1],json!(0.125+motion));
        let initial=stage(&program,&json!({"source":terraced,"frontier":null}),&mut budget(),&c).unwrap();
        let reopened=stage(&program,&json!({"source":terraced,"frontier":initial["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(reopened["conservation"]["frames"],result["frames"]);
        let mut subcell=source.clone();
        let mut geometry=source["collisionGeometry"]["triangles"].as_array().unwrap().iter()
            .filter(|r|r["source"]["component"]!="floor").cloned().collect::<Vec<_>>();
        geometry.push(json!({"id":{"component":"floor","triangle":0},"source":{"component":"floor","triangle":0},
            "vertices":[4,5,8],"sourceMaterial":0,"thickness":0.}));
        subcell["collisionGeometry"]["triangles"]=json!(geometry);
        subcell["channel"]["movingBottomCoupling"]["bodies"][0]=json!({"component":"floor","massKg":2.,"externalForceNewtons":4.,
            "partialFootprint":{"stationaryRemainderAtOriginalDatum":true,"patches":[{"cell":0,"areaFraction":0.5,"triangles":[0]}]}});
        let solved=animate(&program,&subcell,&mut budget(),&c).unwrap();
        let actual=&solved["conservation"];
        let proof=&actual["movingBottomExchange"]["partialHydrostaticExchange"];
        assert!(real(&proof["minimumMovingSubareaDepthMetres"]).unwrap()>0.);
        assert!(real(&proof["minimumStationarySubareaDepthMetres"]).unwrap()>0.);
        assert_eq!(proof["observedPatchHalfUpdates"],4);
        assert_eq!(actual["frames"][1]["actualBedLevelsMetres"][0],
            json!(0.5*real(&actual["frames"][1]["movingBottomStates"][0]["offsetMetres"]).unwrap()));
        assert_eq!(actual["frames"][1]["actualBedLevelsMetres"][1],0.);
        let first=stage(&program,&json!({"source":subcell,"frontier":null}),&mut budget(),&c).unwrap();
        let follow=stage(&program,&json!({"source":subcell,"frontier":first["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(follow["conservation"]["frames"],actual["frames"]);
        // A single rigid body spans one entire hydraulic cell and half
        // its neighbour. Check actual stage/reopen and independent pressure
        // incidence, with wetting enabled on just the partial patch.
        let mut mixed=subcell.clone();
        let geometry=mixed["collisionGeometry"]["triangles"].as_array_mut().unwrap();
        geometry.extend(source["collisionGeometry"]["triangles"].as_array().unwrap().iter().filter(|row|
            row["source"]["component"]=="floor"&&matches!(row["source"]["triangle"].as_u64(),Some(2|3))).cloned());
        let coupling=&mut mixed["channel"]["movingBottomCoupling"]["bodies"][0];
        coupling["meshFootprint"]=json!({"cells":[1],"triangles":[2,3]});
        coupling["externalForceNewtons"]=json!(8.);
        coupling["partialFootprint"]["allowSubareaWettingAndDrying"]=json!(true);
        let full=animate(&program,&mixed,&mut budget(),&c).unwrap();
        let measured=&full["conservation"];
        let x=real(&measured["frames"][1]["movingBottomStates"][0]["offsetMetres"]).unwrap();
        assert!(x>0.);
        assert_eq!(measured["frames"][1]["actualBedLevelsMetres"][1],json!(x));
        assert!((real(&measured["frames"][1]["actualBedLevelsMetres"][0]).unwrap()-0.5*x).abs()<1e-14);
        let m=&measured["movingBottomExchange"];
        assert_eq!(m["verifiedMeshFootprints"][0]["cells"],json!([1]));
        assert_eq!(m["verifiedMixedPressureIncidence"][0]["wholeCells"],json!([1]));
        assert_eq!(m["verifiedMixedPressureIncidence"][0]["partialCells"],json!([0]));
        let initial=stage(&program,&json!({"source":mixed,"frontier":null}),&mut budget(),&c).unwrap();
        let reopened=stage(&program,&json!({"source":mixed,"frontier":initial["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(reopened["conservation"]["frames"],measured["frames"]);
        let mut forged_origin=initial["frontier"].clone();
        forged_origin["conservation"]["initialMovingBottomStates"][0]["velocityMetresPerSecond"]=json!(0.01);
        assert!(stage(&program,&json!({"source":mixed,"frontier":forged_origin}),&mut budget(),&c).is_err());
        let mut forged_origin=initial["frontier"].clone();
        forged_origin["conservation"]["initialState"][0][1]=json!(0.1);
        assert!(stage(&program,&json!({"source":mixed,"frontier":forged_origin}),&mut budget(),&c).is_err());
        let mut forged=initial["frontier"].clone();
        forged["conservation"]["movingBottomExchange"]["verifiedMixedPressureIncidence"][0]["wholeCells"]=json!([0]);
        assert!(stage(&program,&json!({"source":mixed,"frontier":forged}),&mut budget(),&c).is_err());
        let mut overlap=mixed.clone();
        overlap["channel"]["movingBottomCoupling"]["bodies"][0]["meshFootprint"]["cells"]=json!([0,1]);
        assert!(animate(&program,&overlap,&mut budget(),&c).is_err());
        let mut omitted=mixed.clone();
        let geometry=omitted["collisionGeometry"]["triangles"].as_array_mut().unwrap();
        geometry.push(source["collisionGeometry"]["triangles"].as_array().unwrap().iter().find(|row|
            row["source"]["component"]=="floor"&&row["source"]["triangle"]==4).unwrap().clone());
        assert!(animate(&program,&omitted,&mut budget(),&c).is_err());
        let mut wrong_fraction=subcell.clone();
        wrong_fraction["channel"]["movingBottomCoupling"]["bodies"][0]["partialFootprint"]["patches"][0]["areaFraction"]=json!(0.75);
        assert!(animate(&program,&wrong_fraction,&mut budget(),&c).is_err());
        let mut switching=subcell.clone();
        switching["channel"]["movingBottomCoupling"]["bodies"][0]["partialFootprint"]["allowSubareaWettingAndDrying"]=json!(true);
        let first=stage(&program,&json!({"source":switching,"frontier":null}),&mut budget(),&c).unwrap();
        let last=stage(&program,&json!({"source":switching,"frontier":first["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(last["conservation"]["movingBottomExchange"]["partialHydrostaticExchange"]["subareaTransitions"]["observedSwitchingPatchHalfUpdates"],4);
        assert_eq!(last["conservation"]["mechanicalEnergy"]["subareaEnergy"]["observedPatchSubsteps"],
            last["conservation"]["verifiedSubsteps"]);
        let mut baseline_ledger=first["frontier"].clone();
        baseline_ledger["conservation"]["mechanicalEnergy"].as_object_mut().unwrap().remove("subareaEnergy");
        assert!(stage(&program,&json!({"source":switching,"frontier":baseline_ledger}),&mut budget(),&c).is_err());
        let mut forged=first["frontier"].clone();
        forged["conservation"]["movingBottomExchange"]["partialHydrostaticExchange"]["subareaTransitions"]["observedSwitchingPatchHalfUpdates"]=json!(0);
        assert!(stage(&program,&json!({"source":switching,"frontier":forged}),&mut budget(),&c).is_err());
    }

    #[test]
    fn actual_rectangular_dry_front_whole_cell_geometry_survives_solver_and_journal(){
        let c=AtomicBool::new(false);let budget=||Budget::new(1<<28,1<<30);
        let times=[json!({"numerator":0,"denominator":1}),json!({"numerator":1,"denominator":64}),json!({"numerator":1,"denominator":32})];
        let initial=json!([[0.5,0.,0.125,0.],[0.,0.,0.,0.],[0.,0.,0.,0.],[0.25,0.,0.0625,0.]]);
        let mut positions=Vec::new();let mut bindings=Vec::new();let mut vertices=Vec::new();let mut triangles=Vec::new();let mut targets=Vec::new();
        for cell in 0..4{for corner in 0..4{
            let v=cell*4+corner;let start=positions.len();
            let point=[(cell%2+corner%2)as f64,real(&initial[cell][0]).unwrap(),(cell/2+corner/2)as f64];
            for (axis,value) in point.into_iter().enumerate(){bindings.push(json!({"kind":"component","id":"water","vertex":v,"axis":axis,"frame":"world","unit":"m"}));positions.push(value);}
            vertices.push(json!({"id":{"component":"water","vertex":v},"source":{"component":"water","vertex":v},
                "position":(0..3).map(|k|json!({"op":"coordinate","index":start+k})).collect::<Vec<_>>()}));
            targets.push(json!({"cell":cell,"coordinate":start+1,"bedLevelMetres":0.}));
        }for (k,local) in [[0,1,3],[0,3,2]].into_iter().enumerate(){
            let i=2*cell+k;
            triangles.push(json!({"id":{"component":"water","triangle":i},"source":{"component":"water","triangle":i},
                "vertices":local.map(|v|cell*4+v),"sourceMaterial":i,"thickness":0.}));
        }}
        let source=json!({"periodic":false,"trajectory":{"interpolation":"linear"},"times":times,"coordinates":positions.len(),
            "collidingNativeSurface":true,"bindings":bindings,"initial":{"coordinates":positions,"velocity":vec![0.;positions.len()],"multipliers":[]},
            "collisionGeometry":{"schema":"asterion.mechanical-collision-geometry/1","positionUnit":"m","frame":"world",
                "sourceBindings":bindings,"vertices":vertices,"triangles":triangles,"surfacePhysics":{"water":{"domain":"surface"}}},
            "channel":{"schema":"asterion.native-conserved-shallow-liquid-channel/1","component":"water","verticalAxis":1,
                "boundary":"reflecting","allowDryCells":true,"initialState":initial,"minimumDepthMetres":0.001,
                "cellLengthMetres":1.,"channelWidthMetres":2.,"gravityMetresPerSecondSquared":8.,"linearDragPerSecond":0.,
                "courantLimit":0.25,"accelerationMetresPerSecondSquared":[0.,0.],"maximumVolumeResidualCubicMetres":1e-8,
                "maximumTracerResidualCubicMetres":1e-8,"maximumPeriodicDepthDifferenceMetres":1e-6,
                "maximumPeriodicDischargeDifference":1e-6,"maximumPeriodicDyeDifference":1e-6,"coordinateTargets":targets,
                "grid":{"schema":"asterion.native-conserved-shallow-liquid-rectangular-grid/1","rows":2,"columns":2,
                    "maximumPlanarCellBindingErrorMetres":0.01,"accelerationAcrossMetresPerSecondSquared":[0.,0.]},
                "wetTopology":{"schema":super::super::super::wet_topology::footprints::SCHEMA,"maximumBoundaryEdgesPerKey":16}}});
        let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"conserved-liquid-channel-stage",
            "fluid":{"maximumCells":16,"maximumSubsteps":64},"maximumExpressionNodes":128,"maximumExpressionDepth":8,
            "continuous":{"maximumIntervals":128,"maximumDepth":12,"minimumParameterWidth":0.0005,"scaledTolerance":0.},
            "collision":{"maximumVertices":32,"maximumTriangles":16,"maximumPairs":64,"leafTriangles":2,
                "maximumCoverageCells":64,"maximumDepth":12,"maximumIntervals":128,"minimumParameterWidth":0.0005}});
        let whole=animate(&program,&source,&mut budget(),&c).unwrap();
        let topology=&whole["conservation"]["wetTopology"];
        assert_eq!(topology["wholePhysicalCellCoverageProved"],true);
        assert_eq!(topology["keys"][0]["activeFaces"],json!([0,1,6,7]));
        assert!(topology["keys"][1]["wetCells"].as_array().unwrap().len()>2);
        let first=stage(&program,&json!({"source":source,"frontier":null}),&mut budget(),&c).unwrap();
        assert_eq!(first["complete"],false);
        let next=stage(&program,&json!({"source":source,"frontier":first["frontier"]}),&mut budget(),&c).unwrap();
        assert_eq!(next["complete"],true);
        assert_eq!(next["conservation"]["wetTopology"],*topology);
        assert_eq!(next["conservation"]["dyeMaterialChannels"],whole["conservation"]["dyeMaterialChannels"]);
        assert_eq!(next["frame"],whole["frames"][1]);
        let mut changed=first["frontier"].clone();
        changed["conservation"]["wetTopology"]["keys"][1]["activeFaces"]=json!([0,1]);
        assert!(stage(&program,&json!({"source":source,"frontier":changed}),&mut budget(),&c).is_err());
        let mut wrong=source.clone();
        wrong["collisionGeometry"]["triangles"][1]["vertices"]=json!([0,1,2]);
        assert!(animate(&program,&wrong,&mut budget(),&c).is_err());
    }

    #[test]
    fn exact_nonperiodic_resume_retains_real_surface_dye_and_original_conservation(){
        let c=AtomicBool::new(false);
        let make_budget=||Budget::new(1<<26,1<<27);
        let times=[json!({"numerator":0,"denominator":1}),json!({"numerator":1,"denominator":32}),json!({"numerator":1,"denominator":16})];
        let positions=[[0.,0.25,0.],[1.,0.15625,0.],[0.,0.125,1.]];
        let bindings=(0..9).map(|i|json!({"kind":"component","id":"water","vertex":i/3,"axis":i%3,"frame":"world","unit":"m"})).collect::<Vec<_>>();
        let vertices=(0..3).map(|i|json!({"id":{"component":"water","vertex":i},"source":{"component":"water","vertex":i},
            "position":(0..3).map(|k|json!({"op":"coordinate","index":3*i+k})).collect::<Vec<_>>()})).collect::<Vec<_>>();
        let target=(0..3).map(|i|json!({"cell":i,"coordinate":3*i+1,"bedLevelMetres":0.})).collect::<Vec<_>>();
        let source=json!({"periodic":false,"trajectory":{"interpolation":"linear"},"times":times,"coordinates":9,
            "collidingNativeSurface":true,"bindings":bindings,
            "initial":{"coordinates":positions.into_iter().flatten().collect::<Vec<_>>(),"velocity":([0.;9]),"multipliers":[]},
            "collisionGeometry":{"schema":"asterion.mechanical-collision-geometry/1","positionUnit":"m","frame":"world",
                "sourceBindings":bindings,"vertices":vertices,
                "triangles":[{"id":{"component":"water","triangle":0},"source":{"component":"water","triangle":0},
                    "vertices":[0,1,2],"thickness":0.,"sourceMaterial":0}],"surfacePhysics":{"water":{"domain":"surface"}}},
            "channel":{"schema":"asterion.native-conserved-shallow-liquid-channel/1","boundary":"reflecting",
                "component":"water","verticalAxis":1,"initialState":[[0.25,0.,0.125],[0.15625,0.,0.05],[0.125,0.,0.]],
                "minimumDepthMetres":0.001,"cellLengthMetres":1.,"channelWidthMetres":1.,"gravityMetresPerSecondSquared":8.,
                "linearDragPerSecond":0.125,"courantLimit":0.3,"accelerationMetresPerSecondSquared":[0.,0.2],
                "maximumVolumeResidualCubicMetres":1e-8,"maximumTracerResidualCubicMetres":1e-8,
                "materialIncidence":{"schema":"asterion.native-liquid-material-incidence/1","maximumNeighbourCellSteps":1},
                "momentumVerification":{"schema":"asterion.native-shallow-liquid-momentum-policy/1",
                    "maximumMomentumResidualPerDensityPerSubstep":1e-9},
                "energyVerification":{"schema":"asterion.native-shallow-liquid-energy-policy/1",
                    "maximumAdvectionEnergyIncreasePerDensityPerSubstep":1e-7,"maximumCumulativeAdvectionEnergyIncreasePerDensity":1e-6},
                "maximumPeriodicDepthDifferenceMetres":1e-6,"maximumPeriodicDischargeDifference":1e-6,
                "maximumPeriodicDyeDifference":1e-6,"coordinateTargets":target,
                "dyeMaterialTargets":[{"cell":1,"material":0,"clearLinearRGB":[0.2,0.3,0.4],"fullLinearRGB":[0.6,0.15,0.05]}]}});
        let program=json!({"schema":"asterion.mechanics/1","numericPolicy":"strict-reference-v1","operation":"conserved-liquid-channel-stage",
            "fluid":{"maximumCells":8,"maximumSubsteps":32},
            "maximumExpressionNodes":128,"maximumExpressionDepth":8,
            "continuous":{"maximumIntervals":48,"maximumDepth":8,"minimumParameterWidth":0.003,"scaledTolerance":0.},
            "collision":{"maximumVertices":8,"maximumTriangles":4,"maximumPairs":16,"leafTriangles":4,
                "maximumCoverageCells":16,"maximumDepth":8,"maximumIntervals":48,"minimumParameterWidth":0.003}});
        let run=|input:&Value,cancel:&AtomicBool|super::super::super::execute(&program,input,&mut make_budget(),cancel);
        let first=run(&json!({"source":source,"frontier":null}),&c).unwrap();
        assert_eq!(first["complete"],false);
        assert!(first["conservation"].is_null());
        let initial_track=&first["frontier"]["conservation"]["dyeMaterialChannels"]["channels"][0];
        assert_eq!(initial_track["interpolation"],CONSERVED_DYE_INTERPOLATION);
        assert_eq!(initial_track["conservedTracer"]["waterAndDyeMetres"][0],json!([0.15625,0.05]));
        c.store(true,std::sync::atomic::Ordering::Relaxed);
        let restart=json!({"source":source,"frontier":first["frontier"]});
        assert!(run(&restart,&c).is_err());
        c.store(false,std::sync::atomic::Ordering::Relaxed);
        let mut forged_dye=restart.clone();
        forged_dye["frontier"]["conservation"]["dyeMaterialChannels"]["channels"][0]["conservedTracer"]["waterAndDyeMetres"][1]
            =json!([0.18,0.05]);
        assert!(run(&forged_dye,&c).is_err());
        let mut miscounted=restart.clone();
        miscounted["frontier"]["conservation"]["independentMomentum"]["observedSubsteps"]=json!(0);
        assert!(run(&miscounted,&c).unwrap_err().to_string().contains("substep frontier"));
        let mut changed_bed=restart.clone();
        changed_bed["frontier"]["conservation"]["actualCellBedLevelsMetres"][0]=json!(-0.25);
        assert!(run(&changed_bed,&c).unwrap_err().to_string().contains("original cell levels"));
        let mut false_allowance=restart.clone();
        false_allowance["frontier"]["conservation"]["mechanicalEnergy"]["allowedPositiveAdvectionGainPerDensityPerSubstep"]=json!(1.);
        assert!(run(&false_allowance,&c).unwrap_err().to_string().contains("original liquid energy policy"));
        let final_stage=run(&restart,&c).unwrap();
        assert_eq!(final_stage["complete"],true);
        let whole=animate(&program,&source,&mut make_budget(),&c).unwrap();
        assert_eq!(first["frame"],whole["frames"][0]);
        assert_eq!(final_stage["frame"],whole["frames"][1]);
        assert_eq!(final_stage["conservation"]["dyeMaterialChannels"],whole["conservation"]["dyeMaterialChannels"]);
        assert_eq!(final_stage["conservation"]["verifiedSubsteps"],whole["conservation"]["verifiedSubsteps"]);
        assert_eq!(final_stage["conservation"]["materialIncidence"],whole["conservation"]["materialIncidence"]);
        assert_eq!(final_stage["conservation"]["materialIncidence"]["actualSourceMaterialFaces"][0]["actualSourceFaces"],1);
        assert_eq!(final_stage["conservation"]["mechanicalEnergy"]["observedSubsteps"],
            whole["conservation"]["mechanicalEnergy"]["observedSubsteps"]);
        assert!(final_stage["conservation"]["mechanicalEnergy"]["driveEnergyChangePerDensity"].is_array());
        let momentum=&final_stage["conservation"]["independentMomentum"];
        assert_eq!(momentum["observedSubsteps"],whole["conservation"]["independentMomentum"]["observedSubsteps"]);
        assert_eq!(momentum["observedSubsteps"],final_stage["conservation"]["verifiedSubsteps"]);
        assert!(real(&momentum["bodyDriveImpulsePerDensity"][0][0]).unwrap()>0.);
        let mut changed=restart;changed["source"]["channel"]["accelerationMetresPerSecondSquared"][1]=json!(0.4);
        assert!(run(&changed,&c).is_err());

        // A pinned K06 force expressed in N is not an alias for the
        // displacement coordinate: it contributes actual body impulse.
        let pin=json!({"namespace":"urn:K06:water-work","revision":"owner-revision","object":"native-profile"});
        let mut signed=program.clone();
        signed["fluid"]["clippedForcePolicy"]=json!({"schema":"asterion.native-liquid-clipped-constant-force/1",
            "routes":[{"source":pin,"driver":"pump","coordinate":0,"effectiveMassKg":2.,"maximumAbsoluteForceNewtons":1.},
                {"source":pin,"driver":"pump","coordinate":1,"effectiveMassKg":2.,"maximumAbsoluteForceNewtons":1.}]});
        let mut driven=source.clone();
        driven["clippedForceWindows"]=json!((0..2).map(|i|json!({
            "clock":{"start":times[i],"end":times[i+1],"units":"s"},
            "forces":[{"source":pin,"driver":"pump","coordinate":0,"forceUnit":"N",
                "expression":{"op":"add","args":[{"op":"mul","args":[{"op":"constant","value":2.},{"op":"constant","value":0.25}]},
                    {"op":"constant","value":0.}]}},{"source":pin,"driver":"pump","coordinate":1,"forceUnit":"N",
                "expression":{"op":"mul","args":[{"op":"constant","value":0.},{"op":"constant","value":0.25}]}}],
            "observers":[{"fields":[{"source":pin,"id":"pump","nativeDriver":{"period":[1,1]},
                "observationPlan":{"schema":"asterion.motion-observation-plan/1","coordinateScope":"receiver-native",
                    "source":pin,"driver":"pump","evidence":["signed-height-law"],
                    "ledgers":[{"id":"visibleHeight","units":"m","frame":"world","absoluteIntegralTolerance":0.,
                        "storageExpressions":[{"op":"coordinate","index":1}],"channels":[]}]}}]}]})).collect::<Vec<_>>());
        let driven_whole=animate(&signed,&driven,&mut make_budget(),&c).unwrap();
        let expected=driven_whole["conservation"]["clippedForceEvidence"].clone();
        assert_eq!(expected[0]["effectiveAlongAcrossAcceleration"],json!([0.25,0.]));
        assert_eq!(expected[1]["effectiveAlongAcrossAcceleration"],json!([0.45,0.]));
        assert_ne!(driven_whole["conservation"]["frames"],whole["conservation"]["frames"]);
        let first_drive=stage(&signed,&json!({"source":driven,"frontier":null}),&mut make_budget(),&c).unwrap();
        let resume=json!({"source":driven,"frontier":first_drive["frontier"]});
        let completed=stage(&signed,&resume,&mut make_budget(),&c).unwrap();
        assert_eq!(completed["conservation"]["clippedForceEvidence"],expected);
        assert_eq!(completed["frame"],driven_whole["frames"][1]);
        let ledger=&completed["frame"]["integration"]["observations"]["fields"][0]["ledgers"]["visibleHeight"];
        assert_eq!(ledger["status"],"known");
        assert_eq!(ledger["value"]["storedEnd"][0],completed["frame"]["state"]["coordinates"][1]);
        let mut substitute=resume.clone();
        substitute["source"]["clippedForceWindows"][1]["forces"][0]["expression"]=json!({"op":"constant","value":0.75});
        assert!(stage(&signed,&substitute,&mut make_budget(),&c).unwrap_err().to_string().contains("stale"));
        let mut unobserved=driven.clone();
        unobserved["channel"].as_object_mut().unwrap().remove("momentumVerification");
        assert!(animate(&signed,&unobserved,&mut make_budget(),&c).unwrap_err().to_string().contains("independent momentum"));
        let mut unrelated=driven.clone();
        unrelated["clippedForceWindows"][0]["forces"][0]["source"]["revision"]=json!("other");
        assert!(animate(&signed,&unrelated,&mut make_budget(),&c).unwrap_err().to_string().contains("unadmitted pinned"));
        let mut vertical=driven.clone();
        vertical["clippedForceWindows"][0]["forces"][1]["expression"]=json!({"op":"constant","value":0.125});
        assert!(animate(&signed,&vertical,&mut make_budget(),&c).unwrap_err().to_string().contains("unsupported liquid axis"));
        let mut changing=driven.clone();
        changing["clippedForceWindows"][0]["forces"][0]["expression"]=json!({"op":"time"});
        assert!(animate(&signed,&changing,&mut make_budget(),&c).unwrap_err().to_string().contains("entire interval"));

        let mut affine_program=signed.clone();
        affine_program["fluid"]["clippedForcePolicy"]["schema"]=json!("asterion.native-liquid-clipped-affine-force/1");
        let mut ramp=driven.clone();
        for n in 0..2{
            ramp["clippedForceWindows"][n]["forces"][0]["expression"]=json!({"op":"add","args":[
                {"op":"constant","value":0.5},{"op":"time"}]});
        }
        let whole_ramp=animate(&affine_program,&ramp,&mut make_budget(),&c).unwrap();
        assert_ne!(whole_ramp["conservation"]["frames"],driven_whole["conservation"]["frames"]);
        assert_eq!(whole_ramp["conservation"]["clippedForceEvidence"][1]["effectiveAlongAcrossAccelerationRate"],json!([0.5,0.]));
        let first_ramp=stage(&affine_program,&json!({"source":ramp,"frontier":null}),&mut make_budget(),&c).unwrap();
        let resume_ramp=stage(&affine_program,&json!({"source":ramp,"frontier":first_ramp["frontier"]}),
            &mut make_budget(),&c).unwrap();
        assert_eq!(resume_ramp["frame"],whole_ramp["frames"][1]);
        assert_eq!(resume_ramp["conservation"]["clippedForceEvidence"],whole_ramp["conservation"]["clippedForceEvidence"]);
        ramp["clippedForceWindows"][0]["forces"][0]["expression"]=json!({"op":"mul","args":[{"op":"time"},{"op":"time"}]});
        assert!(animate(&affine_program,&ramp,&mut make_budget(),&c).is_err());

        let mut smooth_program=signed.clone();
        let smooth=&mut smooth_program["fluid"]["clippedForcePolicy"];
        smooth["schema"]=json!("asterion.native-liquid-clipped-smooth-force/1");
        smooth["maximumQuadratureCells"]=json!(256);
        smooth["maximumImpulseErrorMetresPerSecond"]=json!(1e-10);
        let mut wave=driven.clone();
        for n in 0..2{
            wave["clippedForceWindows"][n]["forces"][0]["expression"]=json!({"op":"sin","args":[{"op":"time"}]});
        }
        let direct_wave=animate(&smooth_program,&wave,&mut make_budget(),&c).unwrap();
        assert_ne!(direct_wave["conservation"]["frames"],whole["conservation"]["frames"]);
        assert_eq!(direct_wave["conservation"]["clippedForceEvidence"][0]["actualSmoothForceIntegration"]["actualOriginalSourceTermCount"],1);
        let first_wave=stage(&smooth_program,&json!({"source":wave,"frontier":null}),&mut make_budget(),&c).unwrap();
        let resumed_wave=stage(&smooth_program,&json!({"source":wave,"frontier":first_wave["frontier"]}),&mut make_budget(),&c).unwrap();
        assert_eq!(resumed_wave["frame"],direct_wave["frames"][1]);
        assert_eq!(resumed_wave["conservation"]["clippedForceEvidence"],direct_wave["conservation"]["clippedForceEvidence"]);
        wave["clippedForceWindows"][0]["forces"][0]["expression"]=json!({"op":"coordinate","index":0});
        assert!(animate(&smooth_program,&wave,&mut make_budget(),&c).unwrap_err().to_string().contains("receiving state"));
        let mut periodic=source.clone();
        periodic["periodic"]=json!(true);
        periodic["channel"]["maximumWarmCycles"]=json!(2);
        periodic["channel"]["maximumPeriodicSurfaceSpeedDifferenceMetresPerSecond"]=json!(1e-6);
        periodic["channel"]["accelerationMetresPerSecondSquared"]=json!([0.,0.]);
        let pending=run(&json!({"source":periodic,"frontier":null}),&c).unwrap();
        assert_eq!(pending["complete"],false);
        assert!(pending["solution"].is_null());
        assert!(pending["frame"].is_null());
        assert_eq!(pending["frontier"]["completedWarmPasses"],1);
        let mut stale=periodic.clone();
        stale["channel"]["maximumVolumeResidualCubicMetres"]=json!(2e-8);
        assert!(run(&json!({"source":stale,"frontier":pending["frontier"]}),&c).unwrap_err().to_string().contains("warm-pass frontier"));
        let cancelled=json!({"source":periodic,"frontier":pending["frontier"]});
        c.store(true,std::sync::atomic::Ordering::Relaxed);
        assert!(run(&cancelled,&c).is_err());
        c.store(false,std::sync::atomic::Ordering::Relaxed);
        periodic["channel"]["maximumWarmCycles"]=json!(0);
        periodic["channel"]["initialState"]=json!(([[0.25,0.,0.125];3]));
        for index in [1,4,7]{periodic["initial"]["coordinates"][index]=json!(0.25);}
        let complete=run(&json!({"source":periodic,"frontier":null}),&c).unwrap();
        assert_eq!(complete["complete"],true);
        assert!(complete["frontier"].is_null());
        assert_eq!(complete["solution"]["conservation"]["periodicWarmPassesJournaled"],0);
        let direct=animate(&program,&periodic,&mut make_budget(),&c).unwrap();
        assert_eq!(complete["solution"]["frames"],direct["frames"]);
    }
    #[test]
    fn durable_source_windows_accumulate_actual_crest_transfer_without_changing_original_topology(){
        let c=AtomicBool::new(false);let mut b=Budget::new(1<<20,1<<23);
        let t=|n|json!({"numerator":n,"denominator":1});
        let prior=json!({"state":"native-conserved-channel-dynamics","actualGrid":[2,2],
            "admittedOvertoppingCrests":1,"independentlyRecountedLiquidCompartments":1,
            "exactSourceClock":[t(0),t(1)],"initialState":[[1.,0.,0.,0.]],
            "frames":[{"time":t(1),"state":[[1.,0.,0.,0.]]}],
            "crestAndBedReactionImpulsePerDensity":[[1.,1.],[0.,0.]],
            "absoluteCrestTransferCubicMetres":[[[0.25,0.25],[0.125,0.125]],[[0.,0.],[0.,0.]]]});
        let next=json!({"state":"native-conserved-channel-dynamics","actualGrid":[2,2],
            "admittedOvertoppingCrests":1,"independentlyRecountedLiquidCompartments":1,
            "exactSourceClock":[t(1),t(2)],"frames":[{"time":t(2),"state":[[1.,0.,0.,0.]]}],
            "crestAndBedReactionImpulsePerDensity":[[2.,2.],[0.,0.]],
            "absoluteCrestTransferCubicMetres":[[[0.5,0.5],[0.125,0.125]],[[0.,0.],[0.,0.]]]});
        let ledger=merge_conservation(prior.clone(),next.clone(),1,&mut b,&c).unwrap();
        for (row,expected) in [(&ledger["absoluteCrestTransferCubicMetres"][0][0],0.75),
            (&ledger["absoluteCrestTransferCubicMetres"][0][1],0.25),(&ledger["crestAndBedReactionImpulsePerDensity"][0],3.)]{
            assert!(row[0].as_f64().unwrap()<=expected&&row[1].as_f64().unwrap()>=expected);
        }
        let mut changed=next;changed["admittedOvertoppingCrests"]=json!(2);
        assert!(merge_conservation(prior,changed,1,&mut b,&c).is_err());
    }

}
