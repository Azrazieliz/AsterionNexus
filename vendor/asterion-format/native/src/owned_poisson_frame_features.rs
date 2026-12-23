//! Automatic correspondence for original calibrated depth rasters. Compare
//! local radial curvature measured in metres (not grayscale or texture),
//! under a coarse pose prior or by a bounded original-only invariant search.
//! No reconstructed geometry or surface-acceptance original supplies features.
#[path="owned_poisson_frame_invariant.rs"]mod invariant;
use super::super::*;

struct Plan{
    pixel_limit:usize,features:usize,tile:usize,pairs:usize,fit_matches:usize,check_matches:usize,
    seed_distance:f64,signature_error:f64,curvature:f64,cosine:f64,ratio:f64,
}
impl Plan{
    fn read(value:&Value,p:&Policy)->Result<Self>{
        if value.as_object().map_or(0,|v|v.len())!=11{return Err("E_SCOPE: exact signed original feature matching policy".into());}
        let plan=Self{pixel_limit:count(&value["maximumDepthPixels"])?,features:count(&value["maximumFeaturesPerOriginal"])?,
            tile:count(&value["featureTilePixels"])?,pairs:count(&value["maximumPairComparisons"])?,
            fit_matches:count(&value["maximumFitMatches"])?,check_matches:count(&value["maximumHeldoutMatches"])?,
            seed_distance:positive(&value["maximumSeedDistanceMetres"])?,signature_error:positive(&value["maximumSignatureErrorPerMetre"])?,
            curvature:positive(&value["minimumCurvaturePerMetre"])?,cosine:positive(&value["minimumNormalCosine"])?,
            ratio:positive(&value["maximumMutualMatchRatio"])?};
        if !(27..=16_777_216).contains(&plan.pixel_limit)||plan.pixel_limit>p.pixels||
            !(4..=2048).contains(&plan.features)||!(3..=128).contains(&plan.tile)||!(16..=8_388_608).contains(&plan.pairs)||
            !(4..=32).contains(&plan.fit_matches)||!(3..=32).contains(&plan.check_matches)||
            plan.seed_distance>2.||plan.signature_error>10000.||plan.curvature>10000.||plan.cosine>=1.||plan.ratio>=1.{
            return Err("E_LIMIT: admitted calibrated depth feature extraction and unambiguous original comparison".into());
        }
        Ok(plan)
    }
}
#[derive(Clone,Copy)]
struct Feature{pixel:usize,point:Point,normal:Point,curvature:[f64;4],principal:Option<[f64;2]>,salience:f64,axial_sigma:f64}
struct Bank{features:Vec<Feature>,width:usize}
fn dims(value:&Value)->Result<[usize;2]>{
    let out=[count(&value["width"])?,count(&value["height"])?];
    if out.into_iter().any(|v|v<3){return Err("E_EVIDENCE: original depth feature stencil requires a 3x3 raster neighborhood".into());}
    Ok(out)
}

fn measured_features(value:&Value,limit:&Plan,invariant:bool,max_sigma:f64,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Bank>{
    let out=b.with_live_scope(|b|{
        let [width,height]=dims(value)?;
        let extent=width.checked_mul(height).filter(|n|*n<=limit.pixel_limit).ok_or("E_LIMIT: original feature raster area")?;
        if value["schema"]!="asterion.depth-observations/1"||value["depthConvention"]!="projective-denominator"||
            value["imageOrigin"]!="top-left-pixel-centers"||value["lengthUnit"]!="m"||value["measurementState"]!="source-asserted-measured"||
            value["calibration"].as_object().is_none_or(|v|v.is_empty()){
            return Err("E_EVIDENCE: actual calibrated native measured depth feature source".into());
        }
        let depth=array(&value["depth"])?;let valid=array(&value["valid"])?;let uncertainty=array(&value["sigma"])?;
        let confidence=array(&value["confidence"])?;
        if [depth.len(),valid.len(),uncertainty.len(),confidence.len()]!=[extent;4]{
            return Err("E_BINDING: exact original source point, uncertainty and confidence layout".into());
        }
        let raw=array(&value["projection"])?;
        if raw.len()!=3{return Err("E_CAMERA: actual original depth projection".into());}
        let rows=[vector::<4>(&raw[0])?,vector::<4>(&raw[1])?,vector::<4>(&raw[2])?];
        let inv=inverse(rows.map(|r|[r[0],r[1],r[2]]),p)?;
        let centre=scale(mul(inv,rows.map(|r|r[3])),-1.);
        b.reserve(u64::try_from(extent)?.checked_mul(64).ok_or("E_LIMIT: actual simultaneous original point and sigma table")?)?;
        let mut points=vec![None;extent];
        for i in 0..extent{
            b.charge(96,c)?;
            if valid[i]!=true{continue;}
            let confidence=real(&confidence[i])?;
            let z=positive(&depth[i])?;
            let sigma=positive(&uncertainty[i])?;
            if !(0. ..=1.).contains(&confidence){return Err("E_EVIDENCE: finite source confidence".into());}
            if confidence<p.min_confidence||z<=p.min_depth||sigma>max_sigma{continue;}
            let d=mul(inv,[(i%width)as f64,(i/width)as f64,1.]);
            let point=add(centre,scale(d,z));
            let metric_sigma=norm(d)*sigma;
            if point.iter().any(|v|!v.is_finite())||!metric_sigma.is_finite(){return Err("E_NUMERIC: original metric depth feature point".into());}
            points[i]=Some((point,metric_sigma,sigma));
        }
        let mut tiles=BTreeMap::<(usize,usize),Feature>::new();
        for y in 1..height-1{for x in 1..width-1{
            b.charge(256,c)?;
            let i=y*width+x;
            let ids=[i-1,i+1,i-width,i+width,i-width-1,i+width+1,i-width+1,i+width-1];
            let Some((point,noise,axial_sigma))=points[i]else{continue;};
            let [Some(a),Some(z),Some(u),Some(v),Some(aa),Some(zz),Some(uu),Some(vv)]=ids.map(|j|points[j])else{continue;};
            let plane=cross(sub(z.0,a.0),sub(v.0,u.0));
            let length=norm(plane);
            let facing=sub(centre,point);let facing_len=norm(facing);
            if !length.is_finite()||length<=p.min_area||!facing_len.is_finite()||facing_len==0.{continue;}
            let normal=scale(plane,1./length);
            let incidence=dot(normal,facing)/facing_len;
            if !incidence.is_finite()||incidence.abs()<p.min_normal{continue;}
            let normal=scale(normal,incidence.signum());
            let mut signature=[0.;4];let mut enough_signal=false;let mut valid=true;
            for (index,(l,r)) in [(a,z),(u,v),(aa,zz),(uu,vv)].into_iter().enumerate(){
                let dl=sub(l.0,point);let dr=sub(r.0,point);
                let combined_noise=l.1+r.1+2.*noise;
                let denominator=dot(dl,dl)+dot(dr,dr);
                if denominator<=16.*combined_noise*combined_noise||!denominator.is_finite(){
                    valid=false;break;
                }
                let observation=dot(normal,add(dl,dr));
                if !observation.is_finite(){valid=false;break;}
                enough_signal|=observation.abs()>3.*combined_noise;
                signature[index]=2.*observation/denominator;
            }
            if !valid||!enough_signal||signature.iter().any(|v|!v.is_finite()){continue;}
            signature.sort_by(f64::total_cmp);
            let principal=if invariant{
                let Some(curvatures)=invariant::principal(point,normal,sub(z.0,a.0),
                    [a.0,z.0,u.0,v.0,aa.0,zz.0,uu.0,vv.0],p,b,c)?else{continue;};
                Some(curvatures)
            }else{None};
            let salience=principal.as_ref().map_or_else(
                ||signature.iter().map(|x|x.abs()).fold(0.,f64::max),|values|values[0].abs().max(values[1].abs()));
            if salience<limit.curvature{continue;}
            let key=(x/limit.tile,y/limit.tile);
            let feature=Feature{pixel:i,point,normal,curvature:signature,principal,salience,axial_sigma};
            if let Some(old)=tiles.get_mut(&key){
                if feature.salience>old.salience{*old=feature;}
            }else{
                b.reserve(288)?;tiles.insert(key,feature);
            }
        }}
        let n=u64::try_from(tiles.len())?;
        b.reserve(n.checked_mul(144).ok_or("E_LIMIT: original salient depth features")?)?;
        b.charge(n.checked_mul(u64::from(n.checked_ilog2().unwrap_or(0)+1)*8).ok_or("E_LIMIT: deterministic original feature priority")?,c)?;
        let mut features=tiles.into_values().collect::<Vec<_>>();
        features.sort_unstable_by(|a,z|z.salience.total_cmp(&a.salience).then(a.pixel.cmp(&z.pixel)));
        features.truncate(limit.features);
        features.shrink_to_fit();
        Ok(Bank{features,width})
    })?;
    b.reserve(u64::try_from(out.features.capacity())?.checked_mul(144).ok_or("E_LIMIT: retained measured depth feature set")?)?;
    Ok(out)
}

#[derive(Clone,Copy)]
struct Seed{rotation:[Point;3],translation:Point}
impl Seed{
    fn read(value:&Value)->Result<Self>{
        let rows=array(&value["rotation"])?;
        if rows.len()!=3{return Err("E_SCOPE: coarse proper calibration seed rows".into());}
        let rotation=[vector(&rows[0])?,vector(&rows[1])?,vector(&rows[2])?];
        let translation=vector(&value["translationMetres"])?;
        for (i,&a) in rotation.iter().enumerate(){for (j,&z) in rotation.iter().enumerate(){
            let expected=if i==j{1.}else{0.};
            if (dot(a,z)-expected).abs()>1e-6{return Err("E_SCOPE: a nonrigid coarse pose cannot suggest original correspondences".into());}
        }}
        if dot(rotation[0],cross(rotation[1],rotation[2]))<0.999_999||norm(translation)>1e6{
            return Err("E_SCOPE: seed must preserve original orientations and metric scale".into());
        }
        Ok(Self{rotation,translation})
    }
    fn direction(&self,p:Point)->Point{mul(self.rotation,p)}
    fn position(&self,p:Point)->Point{add(self.direction(p),self.translation)}
}

#[derive(Clone,Copy)]
struct Best{candidate:usize,score:f64,next:f64}
impl Best{
    fn none()->Self{Self{candidate:usize::MAX,score:f64::INFINITY,next:f64::INFINITY}}
    fn add(&mut self,candidate:usize,score:f64){
        if score<self.score{self.next=self.score;self.score=score;self.candidate=candidate;}
        else if score<self.next{self.next=score;}
    }
    fn unique(self,ratio:f64)->bool{self.candidate!=usize::MAX&&(self.next.is_infinite()||self.score<ratio*ratio*self.next)}
}

fn descriptor(first:&Feature,second:&Feature)->f64{
    match (first.principal,second.principal){
        (Some(a),Some(z))=>a.into_iter().zip(z).map(|(a,z)|(a-z).abs()).fold(0.,f64::max),
        (None,None)=>first.curvature.iter().zip(second.curvature).map(|(&a,z)|(a-z).abs()).fold(0.,f64::max),
        _=>f64::INFINITY,
    }
}

fn matches(local:&Bank,world:&Bank,seed:&Seed,plan:&Plan,excluded:&[usize],remaining:&mut usize,b:&mut Budget,c:&AtomicBool)
    ->Result<(Vec<(usize,usize,f64)>,usize)>{
    let pairs=local.features.len().checked_mul(world.features.len()).ok_or("E_LIMIT: actual complete original matching comparisons")?;
    *remaining=remaining.checked_sub(pairs).ok_or("E_LIMIT: signed automatic original feature comparison grant")?;
    let result=b.with_live_scope(|b|{
        b.reserve(u64::try_from(local.features.len()+world.features.len())?.checked_mul(128).ok_or("E_LIMIT: original mutual match tables")?)?;
        let mut local_best=vec![Best::none();local.features.len()];
        let mut world_best=vec![Best::none();world.features.len()];
        let mut checked=0usize;
        for (i,a) in local.features.iter().enumerate(){
            b.charge(64,c)?;
            let mut blocked=false;
            for &pixel in excluded{
                b.charge(12,c)?;
                if (a.pixel%local.width).abs_diff(pixel%local.width)<=2&&(a.pixel/local.width).abs_diff(pixel/local.width)<=2{
                    blocked=true;break;
                }
            }
            if blocked{continue;}
            let point=seed.position(a.point);let normal=seed.direction(a.normal);
            for (j,z) in world.features.iter().enumerate(){
                b.charge(128,c)?;checked+=1;
                let distance=norm(sub(point,z.point));
                if distance>plan.seed_distance||dot(normal,z.normal)<plan.cosine{continue;}
                let descriptor=descriptor(a,z);
                if descriptor>plan.signature_error{continue;}
                let score=(distance/plan.seed_distance).powi(2)+(descriptor/plan.signature_error).powi(2);
                if !score.is_finite(){continue;}
                local_best[i].add(j,score);world_best[j].add(i,score);
            }
        }
        let mut matched=Vec::new();
        for (i,best) in local_best.into_iter().enumerate(){
            b.charge(24,c)?;
            if best.unique(plan.ratio){
                let opposite=world_best[best.candidate];
                if opposite.candidate==i&&opposite.unique(plan.ratio){b.reserve(48)?;matched.push((i,best.candidate,best.score));}
            }
        }
        let n=u64::try_from(matched.len())?;
        b.charge(n.checked_mul(u64::from(n.checked_ilog2().unwrap_or(0)+1)*16).ok_or("E_LIMIT: deterministic original match ordering")?,c)?;
        matched.sort_unstable_by(|a,z|a.2.total_cmp(&z.2).then(a.0.cmp(&z.0)).then(a.1.cmp(&z.1)));
        Ok((matched,checked))
    })?;
    b.reserve(u64::try_from(result.0.capacity())?.checked_mul(48).ok_or("E_LIMIT: selected genuine original landmark correspondences")?)?;
    Ok(result)
}

pub(super) fn derive(source:&Value,registration:&Value,p:&Policy,b:&mut Budget,c:&AtomicBool)->Result<Value>{
    let input=&source["value"];let exact=digest(&source["sha256"])?;
    let scope_key=match (registration.get("registeredSubject"),registration.get("component")){
        (None,None)=>{
            if input["characterScope"].as_object().is_none_or(|row|row.is_empty()){
                return Err("E_SCOPE: automatic Character metrology requires the actual enrolled Character scope".into());
            }
            "characterScope"
        },
        (Some(subject),Some(component))=>{
            let scope=&input["registrationScope"];
            let _=(label(subject,p)?,label(component,p)?);
            if scope["schema"]!="asterion.registered-scene-depth-frame-scope/1"||scope["registeredSubject"]!=*subject||
                scope["component"]!=*component||scope["targetFrame"]!=registration["targetFrame"]||
                scope.as_object().map_or(0,|v|v.len())!=4{
                return Err("E_SCOPE: actual scene depth must assert the complete named measured subject, component and target frame".into());
            }
            "registrationScope"
        },
        _=>return Err("E_SCOPE: incomplete enrolled scene registration subject and component".into()),
    };
    if registration["depthOriginalSha256"]!=exact||registration["localFrame"]!=input["frame"]||
        registration["targetFrame"]==input["frame"]||input["independentPartition"]["role"]!="fit"{
        return Err("E_SCOPE: automatic metrology applies to the actual fitting source, never a reconstruction acceptance original".into());
    }
    let captures=array(&registration["automaticWorldOriginals"])?;
    if captures.len()!=2{return Err("E_EVIDENCE: separate original world fit and camera-check rasters".into());}
    let roles=["fit","heldout"];
    let mut ranked=[None::<&Value>;2];let mut ids=BTreeSet::from([exact]);
    // Fail before raster matching when scope aliases across distinct
    // stages, even when immutable byte hashes differ.
    let mut identities=BTreeSet::<String>::new();
    let mut add_origin=|record:&Value,handle:&Value,b:&mut Budget|->Result<()>{
        let part=&record["independentPartition"];
        let lineage=array(&part["captureLineage"])?;
        if lineage.is_empty(){return Err("E_EVIDENCE: original camera matching capture lineage".into());}
        let mut this=BTreeSet::new();
        for row in [&record["sourceGroup"],&part["sourceWork"]].into_iter().chain(handle.get("evidenceRoot")).chain(lineage.iter()){
            b.charge(32,c)?;
            let key=label(row,p)?;
            if identities.contains(&key){
                return Err("E_EVIDENCE: same source work, capture group, root or lineage cannot fit and challenge its own camera".into());
            }
            if !this.contains(&key){b.reserve(u64::try_from(key.len())?.checked_add(128).ok_or("E_LIMIT: actual calibration source identity")?)?;
                this.insert(key);}
        }
        identities.append(&mut this);
        Ok(())
    };
    add_origin(input,&source["handle"],b)?;
    let [width,height]=dims(input)?;
    let mut extent=width.checked_mul(height).ok_or("E_LIMIT: exact local original calibration raster")?;
    let plan=Plan::read(&registration["matchingPolicy"],p)?;
    for world in captures{
        b.charge(64,c)?;
        let original=digest(&world["sha256"])?;
        let part=&world["value"]["independentPartition"];
        let handle=&world["handle"];
        let root=label(&handle["evidenceRoot"],p)?;
        let role=roles.into_iter().position(|role|part["role"]==role).ok_or("E_EVIDENCE: actual original world calibration capture role")?;
        let pin=registration["worldDepthOriginals"].get(root.as_str()).ok_or("E_BINDING: actual separately authorized world calibration original")?;
        if !ids.insert(original)||ranked[role].replace(world).is_some()||part["schema"]!="asterion.depth-independent-partition/1"||
            world["value"][scope_key]!=input[scope_key]||world["value"]["frame"]!=registration["targetFrame"]||
            world["resourcePin"]["sha256"]!=original||pin["sha256"]!=original||pin["role"]!=roles[role]||
            ["namespace","revision","object"].into_iter().any(|k|handle[k]!=pin[k]||world["resourcePin"][k]!=pin[k]){
            return Err("E_EVIDENCE: exact non-reused world original with independent role, measured subject scope and pinned resource".into());
        }
        add_origin(&world["value"],handle,b)?;
        let [w,h]=dims(&world["value"])?;
        extent=extent.checked_add(w.checked_mul(h).ok_or("E_LIMIT: actual world feature raster extent")?)
            .ok_or("E_LIMIT: aggregate original calibration raster extent")?;
    }
    if extent>plan.pixel_limit{return Err("E_LIMIT: combined actual automatic calibration source pixels".into());}
    let [Some(fit),Some(check)]=ranked else{return Err("E_EVIDENCE: actual world fit and camera-check originals".into());};
    let invariant=match (registration.get("seedMotion"),registration.get("invariantSearch")){
        (Some(_),None)=>None,
        (None,Some(spec))=>Some(invariant::Search::read(spec)?),
        _=>return Err("E_SCOPE: signed depth correspondence must select exactly one initialization mechanism".into()),
    };
    let mut seed=if invariant.is_none(){Some(Seed::read(&registration["seedMotion"])?)}else{None};
    let mut invariant_receipt=Value::Null;
    let sigma=positive(&registration["maximumLandmarkAxialSigmaMetres"])?;
    if count(&registration["maximumCalibrationLandmarks"])?<plan.fit_matches+plan.check_matches||
        registration["alignmentPolicy"]["robustOriginalConsensus"]["schema"]!="asterion.measured-proper-rigid-registration-consensus/1"{
        return Err("E_SCOPE: bounded real fit/check correspondence channels require robust proper-rigid enrollment".into());
    }
    let original=measured_features(input,&plan,invariant.is_some(),sigma,p,b,c)?;
    let mut remaining=plan.pairs;let mut checked_pairs=0usize;let mut prepared=Vec::new();let mut fit_pixels=Vec::new();
    let mut used=[0usize;2];
    let mut features=[original.features.len(),0,0];
    for (role,world) in [fit,check].into_iter().enumerate(){
        let records=measured_features(&world["value"],&plan,invariant.is_some(),sigma,p,b,c)?;
        features[role+1]=records.features.len();
        let (pairs,checked)=if role==0&&invariant.is_some(){
            let (proposal,proof,pairs,checked)=invariant::fit(&original,&records,&plan,
                invariant.as_ref().ok_or("E_INVARIANT: actual invariant pose enrollment")?,&registration["alignmentPolicy"],
                &mut remaining,b,c)?;
            seed=Some(proposal);
            invariant_receipt=proof;
            (pairs,checked)
        }else{
            matches(&original,&records,seed.as_ref().ok_or("E_INVARIANT: no fit-only motion for camera-check matching")?,
                &plan,&fit_pixels,&mut remaining,b,c)?
        };
        checked_pairs=checked_pairs.checked_add(checked).ok_or("E_LIMIT: actual original matching comparisons")?;
        let temporary=u64::try_from(records.features.capacity())?.checked_mul(144)
            .and_then(|n|n.checked_add(u64::try_from(pairs.capacity()).ok()?.checked_mul(48)?))
            .ok_or("E_LIMIT: retained original matching phase extent")?;
        let take=if role==0{plan.fit_matches}else{plan.check_matches};
        let lower=if role==0{count(&registration["alignmentPolicy"]["robustOriginalConsensus"]["minimumInliers"])?}else{
            count(&registration["alignmentPolicy"]["minimumIndependentAlignmentChecks"])?.max(3)};
        let handle=&world["handle"];
        for (local,remote,score) in pairs.into_iter().take(take){
            let a=original.features[local];let z=records.features[remote];
            if role==0{fit_pixels.push(a.pixel);}
            let part=&world["value"]["independentPartition"];
            b.reserve(1800)?;
            prepared.push(json!({"pixel":[a.pixel%original.width,a.pixel/original.width],
                "role":roles[role],"evidence":handle["evidenceRoot"],"worldPointMetres":z.point,
                "sourceWork":part["sourceWork"],"sourceGroup":world["value"]["sourceGroup"],"sourceMediaSha256":world["sha256"],
                "captureLineage":part["captureLineage"],
                "witnessRevision":handle["revision"],"witnessObject":handle["object"],"landmark":format!("depth:{}",z.pixel),
                "matchingObservation":{"worldPixel":[z.pixel%records.width,z.pixel/records.width],"featureDistanceScore":score,
                    "localAxialSigmaMetres":a.axial_sigma,"worldAxialSigmaMetres":z.axial_sigma}}));
            used[role]+=1;
        }
        drop(records);b.release(temporary);
        if used[role]<lower{return Err("E_UNACCEPTED: original depth does not uniquely expose enough shared metric calibration features".into());}
    }
    let out=json!({"schema":"asterion.depth-rigid-original-frame-registration/1","depthOriginalSha256":exact,
        "localFrame":registration["localFrame"],"targetFrame":registration["targetFrame"],"landmarks":prepared,
        "maximumCalibrationLandmarks":registration["maximumCalibrationLandmarks"],
        "maximumLandmarkAxialSigmaMetres":registration["maximumLandmarkAxialSigmaMetres"],
        "maximumHeldoutReprojectionPixels":registration["maximumHeldoutReprojectionPixels"],
        "maximumHeldoutDepthResidualMetres":registration["maximumHeldoutDepthResidualMetres"],
        "alignmentPolicy":registration["alignmentPolicy"],
        "automaticMatching":{"schema":"asterion.depth-original-curvature-landmark-receipt/1",
            "sourceAndWorldFeatureCounts":features,"fitAndCameraCheckMatchCounts":used,"actualPairComparisons":checked_pairs,
            "admittedPairComparisons":plan.pairs-remaining,"enrolledDepthScope":input[scope_key],
            "seedOnlyForCorrespondenceSearch":true,"cameraCheckWorldOriginalUsedInFitting":false,
            "initialization":if invariant.is_some(){"original-depth-invariant-fit-only"}else{"enrolled-coarse-pose"},
            "invariantSearch":invariant_receipt,
            "allNeighborsOfFittingPixelsExcludedFromCameraCheckMatching":true,"unsupportedOrAmbiguousMatchesAreNotGuessed":true}});
    Ok(out)
}
