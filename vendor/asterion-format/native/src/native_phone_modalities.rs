//! Frozen, separately routable phone observations. The producer receives only
//! the original question/input and a fixed seed, never the evaluator's target.
//! Error axes are measured by the existing independent production observers.
use super::*;

// Separate evidence for the existing no-comparator Identification route.
// An absent roster is never an independently observed "unknown" identity.
pub(super) const SPATIAL_CHECK:&str="protect-original-geometry-without-a-roster";
fn spatial_case(row:&Value)->bool{
    matches!(row["target"]["condition"].as_str(),Some("spatial-single"|"spatial-group"|"spatial-empty"))
}
pub(super) fn spatial_extension(rows:&[Value])->bool{rows.iter().any(spatial_case)}

pub(super) const ROSTER_CHECK:&str="protect-empty-scene-and-mixed-roster";
pub(super) fn roster_extension(rows:&[Value])->bool{
    rows.iter().any(|r|matches!(r["target"]["condition"].as_str(),Some("empty-scene"|"mixed-roster")))
}

pub(super) const SOUND_CHECK:&str="protect-reviewed-form-search-and-bar-memory";
const SOUND_MODES:[&str;6]=["search-development","search-reprise","bars-development","bars-reprise",
    "search-bars-development","search-bars-reprise"];
pub(super) fn sound_extension(rows:&[Value])->bool{
    rows.iter().any(|r|r["target"].as_str().is_some_and(|s|SOUND_MODES.contains(&s)))
}

pub(super) const VOICE_CHECK:&str="protect-reviewed-voice-phrase-transitions";
const VOICE_MODES:[&str;6]=["joined-automatic-speech","joined-speech","joined-singing",
    "paused-automatic-speech","paused-speech","paused-singing"];
pub(super) fn voice_extension(rows:&[Value])->bool{
    rows.iter().any(|r|r["contrast"].get("phrasePlan").is_some())
}

pub(super) struct Scope {
    pub whole:bool, pub role:&'static str, pub metric:&'static str, pub check:&'static str,
    pub instrument:&'static str, pub profile:&'static str,
}
pub(super) fn scope(profile:&str)->Result<Scope>{
    let (profile,role,metric,check,instrument)=match profile{
        "E01"=>("E01","illustration-fidelity","palette-and-contour-loss","preserve-contours-and-channels","opaque-illustration-reference"),
        "E02"=>("E02","render-fidelity","linear-light-render-loss","preserve-light-and-chroma","opaque-digital-render-reference"),
        "E03"=>("E03","geometry-proportions","normalized-extent-error","protect-topology-and-skin","mesh-dimension-reference"),
        "E04"=>("E04","screen-displacement","screen-travel-error","preserve-motion-support","tracked-frame-displacement"),
        "E05"=>("E05","acoustic-reference","music-path-error","preserve-stereo-structure","stereo-pcm16-reference"),
        "E06"=>("E06","vocal-reference","voicing-path-error","preserve-vocal-structure","stereo-voice-pcm16-reference"),
        "E07"=>("E07","semantic-entailment","half-squared-probability-error","preserve-correct-decisions","human-labelled-relation"),
        "E08"=>("E08","foreground-localization","rectangle-mask-loss","preserve-interior-and-exterior","opaque-image-and-box"),
        "E09"=>("E09","proposal-facts","assertion-failure-rate","preserve-facts-and-tree","independent-tree-assertions"),
        _=>return Err("E_TYPE: no local observation instrument for this profile".into())
    };
    Ok(Scope{whole:false,profile,role,metric,check,instrument})
}
pub(super) fn instrument(profile:&str,whole:bool)->Result<Scope>{
    if !whole{return scope(profile)}
    match profile{
        "E01"=>Ok(Scope{whole,profile:"E01",role:"produce/image",metric:"illustration-grid-and-frame",
            check:"protect-contours-and-unchanged-regions",instrument:"sealed-illustration-and-protected-canvas"}),
        "E02"=>Ok(Scope{whole,profile:"E02",role:"produce/image",metric:"render-grid-and-frame",
            check:"protect-light-and-unchanged-regions",instrument:"sealed-linear-light-and-protected-canvas"}),
        "E03"=>Ok(Scope{whole,profile:"E03",role:"produce/geometry",metric:"exported-shape-loss",
            check:"preserve-reopened-surface-and-rig",instrument:"measured-geometry-and-reopened-glb"}),
        "E04"=>Ok(Scope{whole,profile:"E04",role:"produce/animation",metric:"displayed-motion-and-continuity",
            check:"protect-timing-camera-coverage-and-regional-paths",instrument:"complete-independent-apng-sequence"}),
        "E05"=>Ok(Scope{whole,profile:"E05",role:"produce/sound",metric:"delivered-arrangement-path",
            check:"protect-stereo-window-continuation-and-return",instrument:"sealed-wav-and-arranged-pcm24"}),
        "E07"=>Ok(Scope{whole,profile:"E07",role:"produce/document",metric:"controlled-report-order-and-revision",
            check:"protect-chronology-conclusion-correction-and-relation",instrument:"independent-literal-chronology-and-retained-passages"}),
        "E09"=>Ok(Scope{whole,profile:"E09",role:"nativeVisualStudy/K03",metric:"issued-composition-usefulness",
            check:"protect-consumer-and-beat-absence-and-competing-composition",instrument:"private-signed-k03-reopened-through-e01"}),
        "E08"=>Ok(Scope{whole,profile:"E08",role:"produce/identification",metric:"visible-support-and-roster",
            check:"protect-instance-geometry-and-appearance-abstention",instrument:"original-and-frozen-visible-instances-with-open-set-roster"}),
        "E06"=>Ok(Scope{whole,profile:"E06",role:"produce/voice",metric:"delivered-vocal-path",
            check:"aligned-phones-pitch-and-export",instrument:"paired-phrase-and-reopened-wav"}),
        _=>Err("E_SCOPE: no complete production instrument for this edition".into())
    }
}
impl Scope{
    pub fn conditions(&self,rows:&[Value])->Result<BTreeSet<String>>{
        if self.whole&&matches!(self.profile,"E01"|"E02"){return Ok(BTreeSet::from(["progressive-creation".into(),"protected-edit".into()]))}
        if self.whole&&self.profile=="E04"{
            let mut inventory=BTreeSet::from(["window".into(),"camera".into(),"cuts".into()]);
            if rows.iter().any(|r|r["direction"].get("boundaryInputs").is_some()){inventory.insert("drawn-interval".into());}
            return Ok(inventory)
        }
        if self.whole&&self.profile=="E05"{
            let mut inventory=BTreeSet::from(["window".into(),"development".into(),"reprise".into()]);
            if sound_extension(rows){inventory.extend(SOUND_MODES.map(str::to_owned));}
            return Ok(inventory)
        }
        if self.whole&&self.profile=="E09"{return Ok(BTreeSet::from(["retained-composition".into(),"unfamiliar-composition".into()]))}
        if self.whole&&self.profile=="E08"{
            if spatial_extension(rows){
                if !rows.iter().all(spatial_case){
                    return Err("E_SCOPE: do not infer roster coverage from spatial observations".into())
                }
                return Ok(BTreeSet::from(["spatial-single".into(),"spatial-group".into(),"spatial-empty".into()]))
            }
            let mut inventory=BTreeSet::from(["known-appearance".into(),"unknown-appearance".into(),"multiple-instances".into()]);
            if roster_extension(rows){inventory.extend(["empty-scene".to_owned(),"mixed-roster".to_owned()]);}
            return Ok(inventory)
        }
        if self.whole&&self.profile=="E07"{
            let mut conditions=BTreeSet::from(["ordered-report".into(),"selected-revision".into()]);
            if rows.iter().any(|r|r["writing"].get("carryDigests").is_some()){conditions.insert(consequences::CONDITION.into());}
            if rows.iter().any(|r|r["writing"].get("earlierSection").is_some()){
                conditions.insert(consequences::CONDITION.into());
                conditions.insert(consequences::RECALL_CONDITION.into());
            }
            return Ok(conditions)
        }
        if self.whole&&self.profile=="E06"{
            let mut inventory=BTreeSet::from(["automatic-speech".into(),"speech".into(),"singing".into()]);
            if voice_extension(rows){inventory.extend(VOICE_MODES.map(str::to_owned));}
            return Ok(inventory)
        }
        if self.profile=="E06"{return Ok(BTreeSet::from(["speech".into(),"singing".into()]))}
        rows.iter().map(|row|Ok(self.condition(row)?.to_owned())).collect()
    }
    pub fn condition(&self,row:&Value)->Result<&'static str>{
        Ok(if self.whole&&self.profile=="E09"{
            match operative::field(row,"condition")?{
                "retained-composition"=>"retained-composition","unfamiliar-composition"=>"unfamiliar-composition",
                _=>return Err("E_SCOPE: separate preservation and unfamiliar composition conditions required".into())
            }
        }else if self.profile=="E09"{
            match row["case"]["argument"].as_str(){
                Some("K01")=>"K01",Some("K02")=>"K02",Some("K03")=>"K03",Some("K04")=>"K04",
                Some("K05")=>"K05",Some("K06")=>"K06",Some("K07")=>"K07",
                _=>return Err("E_TYPE: expected Knowledge family".into())
            }
        }else if self.whole&&self.profile=="E08"{
            match operative::field(&row["target"],"condition")?{
                "known-appearance"=>"known-appearance","unknown-appearance"=>"unknown-appearance",
                "multiple-instances"=>"multiple-instances",
                "spatial-single"=>"spatial-single","spatial-group"=>"spatial-group","spatial-empty"=>"spatial-empty",
                "empty-scene"=>"empty-scene","mixed-roster"=>"mixed-roster",
                _=>return Err("E_TYPE: label the visible subjects and approved roster coverage".into())
            }
        }else if self.whole&&self.profile=="E07"{
            if row["writing"].get("earlierSection").is_some(){consequences::RECALL_CONDITION}
            else if row["writing"].get("carryDigests").is_some(){consequences::CONDITION}
            else if row["writing"].get("edit").is_some(){"selected-revision"}else{"ordered-report"}
        }else if self.whole&&matches!(self.profile,"E01"|"E02"){
            match row["target"].as_str(){
                Some("progressive-creation") if !row["canvas"].is_null()&&row["canvas"].get("before").is_none()=>"progressive-creation",
                Some("protected-edit") if row["canvas"].get("before").is_some()=>"protected-edit",
                _=>return Err("E_TYPE: image creation or authorized correction required".into())
            }
        }else if self.whole&&self.profile=="E04"{
            match row["target"].as_str(){
                Some("window")=>"window",Some("camera")=>"camera",Some("cuts")=>"cuts",
                Some("drawn-interval") if row["direction"]["boundaryInputs"]=="opening-and-closing-drawings/1"=>"drawn-interval",
                _=>return Err("E_TYPE: unsupported Animation condition".into())
            }
        }else if self.whole&&self.profile=="E05"{
            match row["target"].as_str(){
                Some("window")=>"window",Some("development")=>"development",Some("reprise")=>"reprise",
                Some(label)=>SOUND_MODES.iter().copied().find(|&v|v==label).ok_or("E_TYPE: unsupported Sound condition")?,
                _=>return Err("E_TYPE: missing Sound condition".into())
            }
        }else if self.profile=="E06"{
            let automatic=self.whole&&row["case"]["argument"].as_array().is_some_and(Vec::is_empty);
            let mode=if automatic{0}else if row["case"]["notes"].as_array().ok_or("E_TYPE: vocal schedule")?.is_empty(){1}else{2};
            if let Some(plan)=row["contrast"].get("phrasePlan"){
                if !self.whole{return Err("E_SCOPE: Voice pair needs a production contract".into())}
                let pause=plan["pauseMs"].as_u64().filter(|v|*v<=5000).ok_or("E_CLOCK: phrase pause")?;
                VOICE_MODES[mode+if pause==0{0}else{3}]
            }else{["automatic-speech","speech","singing"][mode]}
        }else if self.profile=="E04"&&row["target"].is_object(){"tracked-sequence"}
        else if self.profile=="E08"&&row["target"].is_object(){
            if row["target"]["absent"]==true{"absent-object"}else{"foreground-mask"}
        }else{CONDITION})
    }
}
pub(super) fn revision()->String{
    hash(&[include_bytes!("native_phone_review.rs").as_slice(),include_bytes!("native_production_probe.rs").as_slice(),
        include_bytes!("native_phone_modalities.rs").as_slice(),include_bytes!("native_phone_output.rs").as_slice(),
        include_bytes!("native_probe_motion.rs").as_slice(),include_bytes!("native_probe_topology.rs").as_slice(),
        include_bytes!("native_probe_acoustic_path.rs").as_slice(),include_bytes!("native_phone_pcm.rs").as_slice(),
        include_bytes!("native_phone_geometry.rs").as_slice(),include_bytes!("native_phone_material_views.rs").as_slice(),
        include_bytes!("scene_asset.rs").as_slice(),
        include_bytes!("native_phone_contrast.rs").as_slice(),include_bytes!("native_voice_phrase.rs").as_slice(),include_bytes!("native_phone_edition.rs").as_slice(),include_bytes!("operative/conversation.rs").as_slice(),include_bytes!("operative/evolution.rs").as_slice(),
        include_bytes!("native_phone_sound.rs").as_slice(),include_bytes!("native_sound_sequence.rs").as_slice(),include_bytes!("native_sound_controls.rs").as_slice(),include_bytes!("native_sound_clock.rs").as_slice(),include_bytes!("native_sound_pulse.rs").as_slice(),
        include_bytes!("knowledge_audio.rs").as_slice(),include_bytes!("knowledge_audio_stream.rs").as_slice(),
        include_bytes!("knowledge_media.rs").as_slice(),include_bytes!("knowledge_motion_window.rs").as_slice(),
        include_bytes!("knowledge_motion_raster.rs").as_slice(),include_bytes!("knowledge_motion_match.rs").as_slice(),
        include_bytes!("knowledge_motion_warp.rs").as_slice(),include_bytes!("knowledge_motion_events.rs").as_slice(),
        include_bytes!("native_phone_drawings.rs").as_slice(),
        include_bytes!("native_phone_animation.rs").as_slice(),include_bytes!("native_animation_sequence.rs").as_slice(),
        include_bytes!("native_phone_animation_export.rs").as_slice(),include_bytes!("owned_codec_apng.rs").as_slice(),
        include_bytes!("native_animation_camera.rs").as_slice(),include_bytes!("native_phone_apng.rs").as_slice(),include_bytes!("owned_video_animation_window.rs").as_slice(),
        include_bytes!("native_phone_writing.rs").as_slice(),include_bytes!("native_writing_sequence.rs").as_slice(),
        include_bytes!("native_writing_procedure_execution.rs").as_slice(),include_bytes!("native_methodology_procedure.rs").as_slice(),include_bytes!("native_methodology_bound_execution.rs").as_slice(),include_bytes!("knowledge_methodology_alternatives.rs").as_slice(),include_bytes!("knowledge_causal_retake_trials.rs").as_slice(),include_bytes!("native_writing_causal_retake.rs").as_slice(),
        include_bytes!("native_phone_consequences.rs").as_slice(),
        include_bytes!("native_phone_composition.rs").as_slice(),include_bytes!("native_phone_creator.rs").as_slice(),include_bytes!("native_phone_monitor.rs").as_slice(),
        include_bytes!("native_raster_survey.rs").as_slice(),include_bytes!("bootstrap_visual_study.rs").as_slice(),
        include_bytes!("visual_illumination.rs").as_slice(),
        include_bytes!("visual_field.rs").as_slice(),include_bytes!("visual_structure.rs").as_slice(),include_bytes!("visual_transfer.rs").as_slice(),
        include_bytes!("native_phone_identification.rs").as_slice(),include_bytes!("native_identification_route.rs").as_slice(),
        include_bytes!("native_independent_recognition.rs").as_slice(),include_bytes!("native_independent_metrics.rs").as_slice(),
        include_bytes!("knowledge_appearance.rs").as_slice(),
        include_bytes!("native_phone_layout.rs").as_slice(),
        include_bytes!("native_phone_png.rs").as_slice(),include_bytes!("native_phone_visual.rs").as_slice(),include_bytes!("native_canvas.rs").as_slice(),
        include_bytes!("native_competence_matrix.rs").as_slice(),
        include_bytes!("initial_image_study.rs").as_slice(),include_bytes!("native_competence.rs").as_slice()].concat())
}
pub(super) fn physical(s:&str)->Result<()>{
    if s.len()!=64||s.bytes().any(|c|!c.is_ascii_digit()&&!(b'a'..=b'f').contains(&c)){
        return Err("E_TYPE: lower-case SHA-256 reference required".into())
    }
    decode_hex::<32>(s)?;Ok(())
}
// SAF references are projected in private evaluator storage, never in the
// training/draft or ordinary probe store. Consume one immutable page at a time.
// The writer uses Android JSON spelling: authenticate the exact bytes *before*
// parsing, not a second serialization of the decoded numbers.
pub(super) fn media(a:&Authority,row:&Value,b:&mut Budget<'_>)->Result<Value>{
    let pin=operative::field(row,"media")?;physical(pin)?;
    let dir=a.root.join("media");
    let path=dir.join(format!("{pin}.json"));
    if dir.symlink_metadata()?.file_type().is_symlink()||!path.symlink_metadata()?.is_file(){
        return Err("E_PERMISSION: evaluator-owned media page required".into())
    }
    let mut f=File::open(&path)?;
    let size=f.metadata()?.len();
    if size==0||size>2<<20||size.saturating_mul(4)>b.limits.memory_bytes{
        return Err("E_RESOURCE_EXHAUSTED: sealed media projection extent".into())
    }
    let mut raw=Vec::new();raw.try_reserve_exact(usize::try_from(size)?)?;
    let mut block=[0u8;16384];
    while (raw.len()as u64)<size{
        let n=block.len().min(usize::try_from(size)?-raw.len());
        b.charge(n as u64*4,n as u64)?;
        f.read_exact(&mut block[..n])?;raw.extend_from_slice(&block[..n]);
    }
    if f.metadata()?.len()!=size||hash(&raw)!=pin{return Err("E_INTEGRITY: sealed media digest changed".into())}
    let extent=operative::transactions::json_extent(&raw,b)?;
    if extent>b.limits.memory_bytes/5{return Err("E_RESOURCE_EXHAUSTED: sealed media representation".into())}
    Ok(serde_json::from_slice(&raw)?)
}
fn numeric(v:&Value)->Result<f64>{v.as_f64().filter(|n|n.is_finite()&&n.abs()<=1_000_000.).ok_or_else(||"E_NUMERIC: prospective reference".into())}
fn coords(row:&Value,n:usize)->Result<Vec<f64>>{
    row.as_array().filter(|arr|arr.len()==n).ok_or("E_SHAPE: reference coordinates")?.iter().map(numeric).collect()
}
fn valid_tensor(value:&Value,shape:&[usize],samples:usize,b:&mut Budget<'_>)->Result<()>{
    if value["shape"]!=json!(shape){return Err("E_SHAPE: independent projection".into())}
    let values=value["values"].as_array().filter(|v|v.len()==samples).ok_or("E_SHAPE: independent reference samples")?;
    for chunk in values.chunks(1024){
        b.charge(chunk.len()as u64*16,0)?;
        if chunk.iter().any(|v|!v.as_f64().is_some_and(|x|(-1.0..=1.0).contains(&x))){return Err("E_NUMERIC: normalized samples".into())}
    }
    Ok(())
}
pub(super) fn evidence(s:&Scope,row:&Value)->Result<(String,String)>{
    if s.profile=="E09"&&s.whole{
        let input=operative::digest("phone-composition-input/1",&json!([row["case"]["utterance"],row["study"]["pages"],row["consumer"]["utterance"],row["canvas"]]))?;
        let source=operative::digest("phone-composition-held/1",&json!([input,row["case"]["brief"],row["consumer"]["brief"],row["source"],row["media"],row["condition"]]))?;
        if row.get("creatorProposals").is_some(){return creator::proposal_evidence(row,&input,&source)}
        return Ok((source,input))
    }
    if s.profile=="E07"&&s.whole{
        let input=operative::digest("phone-controlled-input/1",&json!([row["case"]["utterance"],row["writing"],row["relation"]]))?;
        let evidence=operative::digest("phone-controlled-truth/1",&json!([input,row["case"]["brief"],row["writingTruth"],row["target"]]))?;
        return Ok((evidence,input))
    }
    if s.profile=="E07"{
        let fields=["brief","argument","statement"].iter().map(|name|Ok(normalized(operative::field(&row["case"],name)?))).collect::<Result<Vec<_>>>()?;
        let input=operative::digest("phone-observed-input",&json!(fields))?;
        return Ok((operative::digest("phone-independent-source",&json!([input,row["target"]]))?,input))
    }
    // A reference WAV, expected tree or image must not change the input,
    // pairing, or seed. Disclosed E04 inputs are committed by the exact
    // source and direction; neither the APNG nor its hash enters Studio.
    if s.whole&&row["case"].get("utterance").is_some(){
        let request=normalized(operative::field(&row["case"],"utterance")?);
        let input=if s.profile=="E08"{
            operative::digest("phone-recognition-input/1",&json!([request,row["original"]]))?
        }else if matches!(s.profile,"E01"|"E02"){
            operative::digest("phone-canvas-request/1",&json!([s.profile,request,row["canvas"]]))?
        }else if s.profile=="E04"{
            operative::digest("phone-directed-request/1",&json!([s.profile,request,row["direction"]]))?
        }else if s.profile=="E05"{
            operative::digest("phone-arranged-request/1",&json!([s.profile,request,row["schedule"]]))?
        }else if s.profile=="E06"&&row["contrast"].get("phrasePlan").is_some(){
            let plan=&row["contrast"]["phrasePlan"];
            // An automatic speaker never receives a transcribed phone boundary.
            let supplied=row["case"]["argument"].as_array().is_some_and(|v|!v.is_empty());
            operative::digest("phone-voice-script/1",&json!([s.profile,request,plan["wordBreak"],plan["pauseMs"],
                supplied.then_some(&plan["phoneBreak"])]))?
        }else{operative::digest("phone-observed-request/1",&json!([s.profile,request]))?};
        if s.profile=="E06"&&row.get("contrast").is_some(){
            return Ok((operative::digest("phone-independent-vocal-pair/1",&json!([input,row["case"],row["target"],row["media"],row["source"],row["contrast"]]))?,input))
        }
        return Ok((operative::digest("phone-interpreted-source/1",&json!([input,row["case"],row["target"],row["media"],row["source"]]))?,input))
    }
    let image=if s.profile=="E08"{row.get("media")}else{None};
    let input=operative::digest("phone-observed-input/2",&json!([s.profile,row["case"],image]))?;
    Ok((operative::digest("phone-independent-source/2",&json!([input,row["target"],row["media"],row["source"],row["lineage"]]))?,input))
}
pub(super) fn admit(s:&Scope,row:&Value,a:&Authority,excluded:&BTreeSet<String>,reserved:&mut BTreeSet<String>,b:&mut Budget<'_>)->Result<(BTreeSet<String>,bool)>{
    let case=&row["case"];
    let mut keys=BTreeSet::new();
    let mut relation=false;
    // The acquired graph, not the bootstrap edition, owns token capacities.
    for name in ["brief","argument","utterance"]{
        if name=="utterance"&&!s.whole{continue}
        if name=="argument"&&!matches!(s.profile,"E03"|"E05"){continue}
        let field=operative::field(case,name)?;let clean=normalized(field);
        if clean.is_empty(){return Err("E_TYPE: invalid independent instruction".into())}
        // A shared E08 object class is not the independent work; the
        // actual image is. No other instruction is exempt from exclusion.
        if s.profile!="E08"{
            let tag=hash(clean.as_bytes());
            if excluded.contains(&tag)||excluded.contains(&hash(field.as_bytes())){return Err("E_EVIDENCE: exposed text".into())}
            keys.insert(format!("text:{tag}"));
        }
    }
    if s.whole&&s.profile=="E09"{
        keys.extend(creator::markers(a,row,excluded,reserved,b)?);
    }else if s.whole&&s.profile=="E04"{
        let page=media(a,row,b)?;
        let witness=&page["target"];
        if witness["apng"]!=row["source"]||witness["bytes"]!=row["apngBytes"]{
            return Err("E_INTEGRITY: Animation source binding".into())
        }
        let file=animation(a,witness,b)?;
        let pixels=crate::native_session::NativeSession::phone_animation_admit(row,witness,file,b)?;
        // The displayed sequence, either disclosed endpoint and the held
        // interior are separate custody markers. Re-encoding only the keys
        // cannot turn the same middle into a new independent family.
        for digest in [operative::field(row,"source")?,operative::field(row,"media")?].into_iter()
            .chain(pixels.iter().map(String::as_str)){
            physical(digest)?;
            if excluded.contains(digest){return Err("E_EVIDENCE: exposed Animation or displayed frames".into())}
            keys.insert(format!("source:{digest}"));
        }
        for shot in row["direction"]["shots"].as_array().ok_or("E_TYPE: shot list")?{
            let text=operative::field(shot,"instruction")?;
            let key=hash(normalized(text).as_bytes());
            if excluded.contains(&key)||excluded.contains(&hash(text.as_bytes())){return Err("E_EVIDENCE: exposed shot direction".into())}
            keys.insert(format!("text:{key}"));
        }
    }else if matches!(s.profile,"E01"|"E02"|"E05"|"E06"|"E08"){
        let page=media(a,row,b)?;
        for tag in ["source","media"]{
            let digest=operative::field(row,tag)?;physical(digest)?;
            if excluded.contains(digest){return Err("E_EVIDENCE: exposed original or projection".into())}
            keys.insert(format!("source:{digest}"));
        }
        let semantic=operative::digest_metered("independent-projection/1",&page,&mut |n|b.charge(n,0))?;
        keys.insert(format!("subject:{semantic}"));
        match s.profile{
            "E01"|"E02"=>{
                if s.whole{
                    let plan=&row["canvas"];
                    let (_,before)=visual(a,plan,&page["target"],b)?;
                    let raw=operative::field(&page["target"],"raw")?;
                    if excluded.contains(raw){return Err("E_EVIDENCE: exposed target raster".into())}
                    keys.insert(format!("source:{raw}"));
                    if before.is_some(){
                        if plan["before"]==raw||plan["original"]==row["source"]{
                            return Err("E_EVIDENCE: edit source must not contain the target".into())
                        }
                        let ancestors=row["editLineage"].as_array().filter(|v|(3..=35).contains(&v.len())).ok_or("E_EVIDENCE: BEFORE image lineage")?;
                        for v in ancestors.iter().chain([&plan["original"],&plan["before"]]){
                            let pin=v.as_str().ok_or("E_TYPE: sealed edit origin")?;physical(pin)?;
                            if excluded.contains(pin){return Err("E_EVIDENCE: exposed edit input".into())}
                            keys.insert(format!("source:{pin}"));
                        }
                    }
                }
                let rgba=operative::field(&page["target"],"rgba")?;
                if rgba.len()!=8192||!rgba.bytes().all(|v|v.is_ascii_hexdigit()&&!v.is_ascii_uppercase())||
                    rgba.as_bytes().chunks_exact(8).any(|p|&p[6..]!=b"ff"){
                    return Err("E_TYPE: opaque visual reference required".into())
                }
                let digest=hash(rgba.as_bytes());
                if excluded.contains(&digest){return Err("E_EVIDENCE: exposed visual observation".into())}
                keys.insert(format!("source:{digest}"));
                let ancestry=row["lineage"].as_array().filter(|v|(3..=35).contains(&v.len())).ok_or("E_EVIDENCE: visual holdout lineage")?;
                for v in ancestry{
                    let identity=v.as_str().ok_or("E_TYPE: visual origin")?;physical(identity)?;
                    if excluded.contains(identity){return Err("E_EVIDENCE: exposed family or ancestry".into())}
                    keys.insert(format!("source:{identity}"));
                }
            },
            "E08"=>{
                valid_tensor(&page["image"],&[1,3,16,16],768,b)?;
                if page["image"]["dtype"]!="f32le"{return Err("E_TYPE: image projection".into())}
                let target=&row["target"];
                if s.whole{
                    crate::native_session::NativeSession::phone_identification_admit(row,b)?;
                    identification_original(a,&row["original"],b)?;
                }else if target.is_object(){
                    if target["absent"]==true{
                        if target.get("mask").is_some(){return Err("E_TYPE: conflicting absence label".into())}
                    }else{
                        let rows=target["mask"].as_array().filter(|v|v.len()>=2).ok_or("E_SHAPE: foreground rows")?;
                        let width=rows[0].as_str().ok_or("E_SHAPE: mask row")?.len();
                        let(mut positive,mut negative)=(false,false);
                        for line in rows{
                            let data=line.as_str().filter(|v|width>=2&&v.len()==width).ok_or("E_SHAPE: uniform foreground grid")?;
                            b.charge(width as u64,0)?;
                            for c in data.bytes(){match c{b'1'=>positive=true,b'0'=>negative=true,b'?'=>(),_=>return Err("E_TYPE: mask label".into())}}
                        }
                        let adjacent=|a:u8,c:u8|matches!((a,c),(b'0',b'1')|(b'1',b'0'));
                        let has_edge=rows.iter().any(|r|r.as_str().unwrap_or("").as_bytes().windows(2).any(|p|adjacent(p[0],p[1])))||
                            rows.windows(2).any(|r|r[0].as_str().unwrap_or("").bytes().zip(r[1].as_str().unwrap_or("").bytes()).any(|(a,c)|adjacent(a,c)));
                        if !(positive&&negative&&has_edge){return Err("E_AMBIGUOUS: label both sides of the mask".into())}
                    }
                }else{
                let a=coords(target,4)?;
                if !(0.<=a[0]&&a[0]<a[2]&&a[2]<=1.&&0.<=a[1]&&a[1]<a[3]&&a[3]<=1.){
                    return Err("E_FRAME: normalized foreground rectangle".into())
                }
                }
            },
            _=>{
                let wave=&page["target"];
                let rate=if s.profile=="E06"&&s.whole{
                    wave["sampleRate"].as_u64().filter(|n|(8000..=48000).contains(n)).ok_or("E_SHAPE: observed Voice sample clock")?
                }else if s.profile=="E06"{8000}else{16000};
                if wave["sampleRate"]!=rate{return Err("E_SHAPE: independent audio clock".into())}
                if s.profile=="E05"&&s.whole{
                    let frames=wave["shape"][2].as_u64().ok_or("E_SHAPE: stereo clock")?;
                    let schedule=operative::field(row,"schedule")?;
                    if wave["signal"]!="exported-pcm/1"||wave.get("pcm").is_none()||
                        crate::native_session::NativeSession::phone_sound_condition(case,schedule,frames)?!=s.condition(row)?{
                        return Err("E_INTEGRITY: Sound schedule, condition or complete waveform".into())
                    }
                    if schedule!="window"{
                        // Exposure to even part of a candidate phrase disqualifies a held-out family.
                        for phrase in operative::field(case,"argument")?.split(['/','|']){
                            let key=hash(normalized(phrase).as_bytes());
                            if excluded.contains(&key)||excluded.contains(&hash(phrase.trim().as_bytes())){
                                return Err("E_EVIDENCE: exposed Sound phrase".into())
                            }
                            keys.insert(format!("text:{key}"));
                        }
                    }
                }
                if pcm(a,wave,b)?.is_some(){
                    let digest=operative::field(wave,"pcm")?;
                    if excluded.contains(digest)||row["pcmBytes"]!=4*wave["shape"][2].as_u64().ok_or("E_SHAPE: PCM extent")?{
                        return Err("E_EVIDENCE: exposed or inconsistent PCM".into())
                    }
                    keys.insert(format!("source:{digest}"));
                }else{
                let n=usize::try_from(wave["shape"][2].as_u64().filter(|n|(128..=32768).contains(n)).ok_or("E_SHAPE: PCM frames")?)?;
                valid_tensor(wave,&[1,2,n],2*n,b)?;
                }
                if s.profile=="E06"{
                    let phones=case["argument"].as_array().filter(|v|v.iter().all(|x|x.as_u64().is_some()))
                        .ok_or("E_SHAPE: voice phones")?;
                    let notes=case["notes"].as_array().filter(|v|v.is_empty()||v.len()==phones.len()).ok_or("E_SHAPE: voice notes")?;
                    if s.whole{
                        let expected=row["target"].as_array().filter(|v|!v.is_empty()&&v.iter().all(|n|n.as_u64().is_some_and(|x|x>0))).ok_or("E_TYPE: independent transcript")?;
                        if !phones.is_empty()&&phones!=expected{return Err("E_TYPE: explicit corrections differ from transcript".into())}
                        if wave["signal"]!="exported-pcm/1"||wave.get("pcm").is_none(){return Err("E_INCOMPLETE: complete PCM reference required".into())}
                        let pair=&row["contrast"];
                        let other=&pair["wave"];
                        let text=operative::field(pair,"text")?;
                        let short=normalized(text);
                        let fingerprint=hash(short.as_bytes());
                        if short.is_empty()||short==normalized(operative::field(case,"brief")?)||
                            excluded.contains(&fingerprint)||excluded.contains(&hash(text.as_bytes())){
                            return Err("E_EVIDENCE: independent contrasting word required".into())
                        }
                        keys.insert(format!("text:{fingerprint}"));
                        if pair.get("phrasePlan").is_some(){
                            let pieces=crate::native_session::NativeSession::phone_voice_plan(case,&row["target"],pair,wave,b)?;
                            for piece in pieces{
                                let tag=hash(normalized(piece).as_bytes());
                                if excluded.contains(&tag)||excluded.contains(&hash(piece.as_bytes())){
                                    return Err("E_EVIDENCE: exposed phrase within vocal pair".into())
                                }
                                keys.insert(format!("text:{tag}"));
                            }
                        }
                        if other["signal"]!="exported-pcm/1"||other["sampleRate"]!=rate||
                            other["pcm"]==wave["pcm"]||pair["source"]==row["source"]||pcm(a,other,b)?.is_none()||
                            pair["pcmBytes"]!=4*other["shape"][2].as_u64().ok_or("E_TYPE: alternate PCM extent")?{
                            return Err("E_EVIDENCE: distinct complete minimal pair at the same clock".into())
                        }
                        for (name,witness) in [("positive",wave),("negative",other)]{
                            let span=pair[name].as_array().filter(|v|v.len()==2).ok_or("E_SHAPE: contrast sample interval")?;
                            let start=span[0].as_u64().ok_or("E_TYPE: vocal interval start")?;
                            let end=span[1].as_u64().ok_or("E_TYPE: vocal interval end")?;
                            if end.saturating_sub(start)<rate/80||end>witness["shape"][2].as_u64().ok_or("E_TYPE: sample extent")?{
                                return Err("E_RANGE: label each complete distinguishing vocal interval".into())
                            }
                            // Neither side of any pair can be re-used, even
                            // under another WAV header or family spelling.
                            if !reserved.insert(format!("voice-pcm:{}",operative::field(witness,"pcm")?)){
                                return Err("E_EVIDENCE: repeated vocal PCM".into())
                            }
                        }
                        for digest in [operative::field(pair,"source")?,operative::field(other,"pcm")?]{
                            physical(digest)?;
                            if excluded.contains(digest){return Err("E_EVIDENCE: alternate waveform already exposed".into())}
                            keys.insert(format!("source:{digest}"));
                        }
                    }
                    for note in notes{
                        if !(1.0..=4000.0).contains(&numeric(&note["frequency_hz"])?)||
                            !note["samples"].as_u64().is_some_and(|n|n>0){
                            return Err("E_TYPE: note clock or pitch".into())
                        }
                    }
                }
            }
        }
    }else if s.profile=="E03"&&s.whole{
        let witness=&row["target"];
        let source=operative::field(witness,"glb")?;
        physical(source)?;
        if row["source"]!=source||excluded.contains(source)||!reserved.insert(format!("rig:{source}")){
            return Err("E_EVIDENCE: distinct unexposed independent GLB required".into())
        }
        let model=crate::native_session::NativeSession::phone_geometry_original(geometry(a,witness)?,witness,b)?;
        if excluded.contains(&model)||!reserved.insert(format!("surface:{model}")){
            return Err("E_EVIDENCE: re-encoded or repeated independent geometry".into())
        }
        keys.insert(format!("source:{source}"));
        keys.insert(format!("subject:{model}"));
    }else if s.profile=="E03"{
        let a=coords(&row["target"],3)?;
        if a.iter().any(|v|*v<0.)||a.iter().all(|v|*v==0.){return Err("E_SHAPE: mesh dimensions".into())}
    }else if s.profile=="E04"{
        if row["target"].is_object(){
            let path=row["target"]["path"].as_array().filter(|v|v.len()>=2).ok_or("E_SHAPE: cumulative frame trajectory")?;
            for xy in path{b.charge(16,0)?;coords(xy,2)?;}
        }else{coords(&row["target"],2)?;}
        if !case["argument"].as_u64().is_some_and(|n|(1..=65535).contains(&n)){return Err("E_TYPE: frame rate".into())}
    }else if s.profile=="E09"{
        if !matches!(case["argument"].as_str(),Some("K01"|"K02"|"K03"|"K04"|"K05"|"K06"|"K07")){
            return Err("E_SCOPE: exact Knowledge type".into())
        }
        let claims=row["target"].as_array().filter(|v|!v.is_empty()&&v.len()as u64<=b.limits.memory_bytes/768).ok_or("E_SHAPE: proposal assertions")?;
        let mut assertions=BTreeSet::new();
        for v in claims{
            b.charge(crate::native_program::value_bytes(v,b.limits.memory_bytes,0)?,0)?;
            let check=|field:&str|->Result<()>{
                if !v[field].as_array().is_some_and(|path|!path.is_empty()&&path.len()<=b.limits.depth as usize&&path.iter().all(|p|p.as_str().is_some_and(|x|!x.trim().is_empty()))){
                    return Err("E_SHAPE: nonempty proposal path".into())
                }Ok(())
            };
            check("path")?;
            if !assertions.insert(operative::digest("proposal-assertion",v)?){return Err("E_EVIDENCE: repeated assertion".into())}
            if v.get("related").is_some(){
                check("related")?;relation=true;
                if v["path"]==v["related"]{return Err("E_TYPE: reflexive proposal assertion".into())}
                match v["operator"].as_str(){
                    Some("sum"|"ratio"|"product")=>{check("operand")?;if v["operand"]==v["path"]{return Err("E_TYPE: reflexive operand".into())}},
                    Some("same"|"different"|"less")=>{},
                    _=>return Err("E_TYPE: independent assertion relation".into())
                }
            }else if !v["literal"].is_string(){return Err("E_TYPE: independent proposal literal".into())}
        }
    }
    Ok((keys,relation))
}
pub(super) const MATERIAL_CHECK:&str="compare-reopened-glb-material-views";
pub(super) fn material_views(s:&Scope,rows:&[Value])->Result<bool>{
    let enabled=rows.iter().any(|r|r["target"].get("materialViews").is_some());
    if enabled&&(!s.whole||s.profile!="E03"||rows.iter().any(|r|r["target"]["materialViews"]!="textured-surface/1")){
        return Err("E_SCOPE: every independent Geometry rig needs the same sealed material observation".into())
    }
    Ok(enabled)
}
fn material_axes(record:&Value)->Result<Vec<f64>>{
    for key in ["reference","output"]{physical(operative::field(record,key)?)?;}
    if !record["detail"].is_boolean()||!record["cells"].as_u64().is_some_and(|n|
        n>=64&&n.checked_mul(n).is_some_and(|pixels|pixels<=u64::from(u32::MAX)/4)){
        return Err("E_INTEGRITY: incomplete material presentation".into())
    }
    let mut axes=Vec::with_capacity(32);
    let views=record["views"].as_array().filter(|v|v.len()==4).ok_or("E_INCOMPLETE: four independent material views")?;
    for view in views{
        for error in coords(view,8)?{
            if !(0.0..=1.0).contains(&error){return Err("E_RANGE: invalid material observation".into())}
            axes.push(error);
        }
    }
    Ok(axes)
}
fn material_guard(prior:&Value,next:&Value)->Result<bool>{
    let before=material_axes(prior)?;
    let after=material_axes(next)?;
    Ok(prior["reference"]==next["reference"]&&prior["cells"]==next["cells"]&&next["detail"]==true&&
        before.iter().zip(&after).all(|(p,n)|n<=p))
}
pub(super) const APNG_CHECK:&str="reopen-directed-apng";
pub(super) fn animation_emission(s:&Scope,rows:&[Value])->Result<bool>{
    let enabled=rows.iter().any(|r|r.get("animationEmission").is_some()||r.get("animationBytes").is_some());
    if enabled&&(!s.whole||s.profile!="E04"||rows.iter().any(|r|
        r["animationEmission"]!="lossless-apng/1"||r["animationBytes"].as_u64().is_none_or(|n|n==0))){
        return Err("E_SCOPE: require a sealed publication grant for every animation case".into())
    }
    Ok(enabled)
}
pub(super) const PNG_CHECK:&str="reopen-progressive-rgba-png";
pub(super) const LAYOUT_CHECK:&str="reopen-k03-layout-and-controls";
pub(super) fn publication(profile:&str)->&'static str{if profile=="E09"{LAYOUT_CHECK}else{PNG_CHECK}}
pub(super) fn emission(s:&Scope,rows:&[Value])->Result<bool>{
    // This is an observer control, NOT a new independent producer input:
    // it must not change the deduplication key of a booked original.
    let enabled=rows.iter().any(|row|row.get("canvasEmission").is_some());
    if enabled&&(!s.whole||!matches!(s.profile,"E01"|"E02"|"E09")||
        rows.iter().any(|row|row["canvasEmission"]!="lossless-rgba-png/1")){
        return Err("E_SCOPE: every canvas needs the same prospective publication check".into())
    }
    Ok(enabled)
}
pub(super) fn check_export(row:&Value,observation:&Value)->Result<()>{
    let target=&row["target"];
    let recorded=&observation["errors"];
    if target.get("materialViews").is_some()||recorded.get("materialViews").is_some(){
        let material=&recorded["materialViews"];
        if target["materialViews"]!="textured-surface/1"||target["glb"]!=material["reference"]||
            target["cells"]!=material["cells"]||recorded.get("rigUnresolved").is_none()||recorded["verifiedExport"]!=1{
            return Err("E_INTEGRITY: matched Geometry material observation absent or changed".into())
        }
        material_axes(material)?;
    }
    if row.get("animationEmission").is_some()||observation.get("animationExport").is_some(){
        return crate::native_session::NativeSession::check_phone_animation_export(row,observation)
    }
    if row.get("canvasEmission").is_none(){return Ok(())}
    let errors=&observation["errors"];
    if row["target"]!="K03"{
        return check_image(row,&observation["progressiveExport"],errors,&observation["outputDigest"])
    }
    let study=&observation["downstream"];
    check_image(row,&study["progressiveExport"],errors,&study["output"])?;
    for role in ["absent","competing"]{
        let control=&study["controls"][role];
        check_image(row,&control["progressiveExport"],&control["errors"],&control["outputDigest"])?;
        let distinct=study["progressiveExport"]["rgbaSha256"]!=control["progressiveExport"]["rgbaSha256"];
        let gain=distinct&&layout_gain(&control["errors"],errors)?;
        if control["layoutBetter"]!=gain||!gain&&errors[format!("{role}Failure")]!=1{
            return Err("E_INTEGRITY: missing downstream layout comparison".into())
        }
    }
    Ok(())
}
pub(super) fn layout_gain(control:&Value,produced:&Value)->Result<bool>{
    let axis=|v:&Value,k:&str|v[k].as_f64().filter(|n|(0.0..=1.0).contains(n))
        .ok_or("E_NUMERIC: full composition metric");
    let mut better=true;
    for key in ["layoutStructure","layoutDrift","layoutOrder"]{
        if axis(produced,key)?>axis(control,key)?{better=false;}
    }
    Ok(better&&axis(produced,"layoutLoss")?<axis(control,"layoutLoss")?)
}
fn check_image(row:&Value,export:&Value,errors:&Value,digest:&Value)->Result<()>{
    let w=row["canvas"]["width"].as_u64().ok_or("E_TYPE: PNG width")?;
    let h=row["canvas"]["height"].as_u64().ok_or("E_TYPE: PNG height")?;
    let pixels=w.checked_mul(h).filter(|n|(1048576..=i32::MAX as u64/4).contains(n)).ok_or("E_SHAPE: PNG extent")?;
    let raw=4*pixels+h;
    for name in ["grid","rgbaSha256","pngSha256"]{physical(operative::field(export,name)?)?;}
    if export["frame"]!=json!([w,h])||export["pngBytes"].as_u64().is_none_or(|n|n<57||n>raw+raw/32+65536)||
        errors["framePixels"]!=pixels||errors["verifiedPng"]!=1||
        digest.as_str()!=Some(operative::digest("phone-observed-publication/1",export)?.as_str()){
        return Err("E_INTEGRITY: missing progressive publication proof".into())
    }
    Ok(())
}
pub(super) fn probe(q:&Value,row:&Value,a:&Authority,side:&str,historical:bool,b:&mut Budget<'_>)->Result<Value>{
    let p=operative::field(q,"profile")?;
    let mut probe=json!({"expected":q["target"][side],"namespace":q["target"]["namespace"],
        "case":row["case"],"profile":p,"seed":vec![0u8;32]});
    if !historical{probe["target"]=row["target"].clone();}
    if matches!(p,"E01"|"E02")&&!historical&&q.get("edition").is_some(){
        probe["canvas"]=row["canvas"].clone();
        if let Some(v)=row.get("canvasEmission"){probe["canvasEmission"]=v.clone();}
    }
    if p=="E07"&&!historical&&q.get("edition").is_some(){
        for key in ["writing","relation","writingTruth","textBytes"]{probe[key]=row[key].clone();}
        if let Some(policy)=q["edition"].get("writerControllerPolicy"){
            let mut left=q["edition"]["baseline"]["dependencies"].clone();
            let mut right=q["edition"]["candidate"]["dependencies"].clone();
            let own_left=left.as_object_mut().and_then(|v|v.remove("E07"));
            let own_right=right.as_object_mut().and_then(|v|v.remove("E07"));
            if !matches!(policy.as_str(),Some("nexus.writer-controller-refresh/1"|"nexus.writer-semantic-documents/1"))||
                policy=="nexus.writer-controller-refresh/1"&&(left!=right||
                own_left.as_ref()!=Some(&q["target"]["baselineSha256"])||own_right.as_ref()!=Some(&q["target"]["candidateSha256"])){
                return Err("E_SCOPE: exact matched Writer controller document comparison".into())
            }
            probe["writerControllerPolicy"]=policy.clone();
        }
    }
    if p=="E04"&&!historical&&q.get("edition").is_some(){
        probe["direction"]=row["direction"].clone();
        if let Some(emission)=row.get("animationEmission"){
            probe["animationEmission"]=emission.clone();
            probe["animationBytes"]=row["animationBytes"].clone();
        }
        probe["target"]=media(a,row,b)?["target"].clone();
    }
    if p=="E06"&&!historical&&q.get("edition").is_some()&&row.get("contrast").is_some(){
        probe["voiceContrast"]=row["contrast"].clone();
    }
    if p=="E05"&&!historical&&q.get("edition").is_some(){probe["soundSchedule"]=row["schedule"].clone();}
    if p=="E08"&&!historical&&q.get("edition").is_some(){
        probe["original"]=row["original"].clone();
        probe["independentGroup"]=json!(hash(normalized(operative::field(row,"family")?).as_bytes()));
    }else if p=="E08"||(!historical&&matches!(p,"E01"|"E02"|"E05"|"E06")){
        let mut page=media(a,row,b)?;
        let field=if p=="E08"{"image"}else{"target"};
        probe[field]=page[field].take();
    }
    if matches!(p,"E03"|"E05"|"E06"){probe["observationPolicy"]=json!("nexus.production-structure/1");}
    if historical{probe["historicalDigestOnly"]=json!(true);}
    Ok(probe)
}

// The statistical gain axis is fixed before exposure. Non-compensating
// per-case guards below protect secondary dimensions and critical defects.
// An observation failure, incomplete output or omitted guard never passes.
pub(super) fn loss(s:&Scope,e:&Value,row:&Value)->Result<f64>{
    let x=|k:&str|->Result<f64>{e[k].as_f64().filter(|n|n.is_finite()&&*n>=0.).ok_or_else(||"E_NUMERIC: missing or invalid observation".into())};
    let bounded=|v:f64|v/(1.+v);
    if s.whole&&x("verifiedExport")?!=1.{return Err("E_INCOMPLETE: verified export required".into())}
    let loss=match s.profile{
        "E01" if s.whole=>(x("rgbError")?+x("edgeError")?+x("frameRgb")?+x("frameEdge")?+x("worstRegion")?)/5.,
        "E02" if s.whole=>(x("luminanceError")?+x("chromaError")?+x("frameLight")?+x("frameChroma")?+x("worstRegion")?)/5.,
        "E03" if s.whole=>(x("width")?+x("height")?+x("depth")?+x("exportCentroid")?+bounded(x("exportArea")?))/5.,
        "E04" if s.whole=>{
            if x("displayFrames")?<4.{return Err("E_INCOMPLETE: complete Animation required".into())}
            let path=bounded(x("trajectoryError")?)+bounded(x("stepError")?)+bounded(x("regionalMotion")?)+bounded(x("accelerationError")?)+
                x("appearance")?+x("flicker")?+x("anchorDrift")?+x("edgeLoss")?;
            if row["target"]=="drawn-interval"{
                physical(operative::field(e,"drawingInputs")?)?;
                if x("interiorFrames")?+2.0!=x("displayFrames")?{return Err("E_INCOMPLETE: held interval coverage".into())}
                (path+x("interiorPixels")?+x("worstInterior")?)/10.
            }else{path/8.}
        },
        "E05" if s.whole=>{
            if x("durationSamples")?!=0.||x("exportedSamples")?<128.{
                return Err("E_INCOMPLETE: complete Sound clock required".into())
            }
            let condition=s.condition(row)?;
            if SOUND_MODES.contains(&condition){
                let calls=e["formSearchCalls"].as_u64().ok_or("E_INCOMPLETE: missing score search count")?;
                let pulses=e["previousBarDecisions"].as_u64().ok_or("E_INCOMPLETE: missing bar decision count")?;
                if (calls>0)!=condition.starts_with("search-")||(pulses>0)!=condition.contains("bars-"){
                    return Err("E_INTEGRITY: Sound observer omitted a requested path".into())
                }
            }else if e.get("formSearchCalls").is_some()||e.get("previousBarDecisions").is_some(){
                return Err("E_SCOPE: unexpected arrangement controls".into())
            }
            let window=bounded(x("energyContour")?)+bounded(x("scaleBands")?)+bounded(x("periodicity")?)+bounded(x("recurrence")?);
            if s.condition(row)?=="window"{window/4.}else{
                if x("recurrencePairs")?==0.{return Err("E_INCOMPLETE: temporal comparisons".into())}
                let _=x("maxSampleJump")?;
                (window+bounded(x("pitchClassPath")?)+bounded(x("onsetPath")?)+bounded(x("thematicRecurrence")?)+
                    bounded(x("sectionDynamics")?)+bounded(x("sectionRecurrence")?))/9.
            }
        },
        "E06" if s.whole&&row["contrast"].get("phrasePlan").is_some()=>{
            if x("deliveredPhrases")?!=2.{return Err("E_INCOMPLETE: both vocal phrases required".into())}
            (bounded(x("pitchContour")?)+bounded(x("articulationEnvelope")?)+bounded(x("periodicity")?)+
                bounded(x("energyContour")?)+bounded(x("vocalBandPath")?)+bounded(x("phoneSequenceErrors")?)+
                bounded(x("worstPhrase")?)+bounded(x("phraseClockError")?)+bounded(x("transitionError")?))/9.
        },
        "E06" if s.whole=>(bounded(x("pitchContour")?)+bounded(x("articulationEnvelope")?)+bounded(x("periodicity")?)+
            bounded(x("energyContour")?)+bounded(x("vocalBandPath")?)+bounded(x("phoneSequenceErrors")?))/6.,
        "E01"=>(x("rgbError")?+x("edgeError")?)*0.5,
        "E02"=>(x("luminanceError")?+x("chromaError")?)*0.5,
        "E03"=>(x("width")?+x("height")?+x("depth")?)/3.,
        "E04" if row["target"].is_object()=>bounded((x("horizontalTravel")?+x("verticalTravel")?+x("trajectoryError")?+x("stepError")?)*0.25),
        "E04"=>bounded((x("horizontalTravel")?+x("verticalTravel")?)*0.5),
        "E05"=>(bounded(x("energyContour")?)+bounded(x("scaleBands")?)+bounded(x("periodicity")?)+bounded(x("recurrence")?))*0.25,
        "E06"=>(bounded(x("pitchContour")?)+bounded(x("articulationEnvelope")?)+bounded(x("periodicity")?)+bounded(x("energyContour")?))*0.25,
        "E07" if s.whole&&row["writing"].get("earlierSection").is_some()=>{
            let loss=x("recallLoss")?;
            if row["writing"]["earlierSection"]!=e["earlierSection"]||x("earlierSection")?+2.0!=x("sectionCount")?||
                loss!=(if x("failedRecall")?==0.{0.}else{1.}){
                return Err("E_INTEGRITY: missing or mismatched earlier Writing observation".into())
            }
            (x("draftMissing")?+x("finalMissing")?+x("repeatedFragments")?+x("squaredProbabilityError")?*0.5+loss)/5.
        },
        "E07" if s.whole&&row["writing"].get("carryDigests").is_some()=>
            (x("draftMissing")?+x("finalMissing")?+x("repeatedFragments")?+x("squaredProbabilityError")?*0.5+x("consequenceLoss")?)/5.,
        "E07" if s.whole=>(x("draftMissing")?+x("finalMissing")?+x("repeatedFragments")?+
            x("squaredProbabilityError")?*0.5)/4.,
        "E07"=>x("squaredProbabilityError")?*0.5,
        "E08" if s.whole=>{
            // Score the worst defensible loss, not a fitted point estimate
            // in an ambiguous range. The separate guard vetoes every miss.
            let geometry=bounded(x("visibleUpper")?);
            if spatial_case(row){
                // No synthetic appearance success when there was no roster.
                // Keep both the strongest false alarm and its spatial extent.
                let count=x("completeInstances")?;
                if x("unsupportedAppearance")?!=0.||x("appearanceMiss")?!=0.{
                    return Err("E_EVIDENCE: unexpected appearance evidence in a spatial review".into())
                }
                match s.condition(row)?{
                    "spatial-single" if count==1.=>geometry,
                    "spatial-group" if count>=2.=>geometry,
                    "spatial-empty" if count==0.=>{
                        let peak=x("emptyPeak")?;let energy=x("emptyEnergy")?;
                        if peak>1.||energy>1.{return Err("E_EVIDENCE: full spatial negative required".into())}
                        (geometry+peak+energy)/3.
                    },
                    _=>return Err("E_EVIDENCE: spatial condition and observed inventory disagree".into())
                }
            }else if row["target"]["condition"]=="empty-scene"{
                let peak=x("emptyPeak")?;let energy=x("emptyEnergy")?;
                if x("completeInstances")?!=0.||peak>1.||energy>1.{
                    return Err("E_EVIDENCE: complete negative frame required".into())
                }
                (geometry+peak+energy+bounded(x("unsupportedAppearance")?))/4.
            }else if row["target"]["condition"]=="multiple-instances"{geometry}
            else{(geometry+bounded(x("unsupportedAppearance")?+x("appearanceMiss")?))*0.5}
        },
        "E08" if row["target"]["absent"]==true=>(x("absenceBrier")?+x("peakFalseAlarm")?)*0.5,
        "E08" if row["target"].is_object()=>(x("maskBrier")?+x("maskOverlapLoss")?)*0.5,
        "E08"=>(x("boxBrier")?+x("softOverlapLoss")?)*0.5,
        "E09" if s.whole=>x("downstreamLoss")?,
        "E09"=>(x("missingPaths")?+x("contradictedValues")?+x("failedRelations")?)/
            row["target"].as_array().filter(|v|!v.is_empty()).ok_or("E_INTEGRITY: missing claim set")?.len()as f64,
        _=>return Err("E_TYPE: unsupported observation".into())
    };
    if !loss.is_finite()||!(0.0..=1.0).contains(&loss){return Err("E_NUMERIC: independent loss outside frozen range".into())}
    Ok(loss)
}
pub(super) fn preserve(s:&Scope,left:&Value,right:&Value)->Result<bool>{
    let read=|e:&Value,k:&str|->Result<f64>{e[k].as_f64().filter(|n|n.is_finite()&&*n>=0.).ok_or_else(||"E_NUMERIC: missing comparison axis".into())};
    let clean=|keys:&[&str]|->Result<bool>{
        for key in keys{if read(right,key)?!=0.{return Ok(false)}}Ok(true)
    };
    let guard=|keys:&[&str]|->Result<bool>{
        for key in keys{if read(right,key)?>read(left,key)?{return Ok(false)}}Ok(true)
    };
    if s.whole{
        if matches!(s.profile,"E01"|"E02")&&(!clean(&["frameTranslucent"])?||
            read(right,"framePixels")?<1048576.||read(right,"framePixels")?!=read(left,"framePixels")?||
            read(right,"areaPixels")?!=read(left,"areaPixels")?||read(right,"areaPixels")?<=0.||
            !guard(&["frameRgb","frameLight","frameChroma","frameEdge","worstRegion","worstSample","changeMap"])?){return Ok(false)}
        if s.profile=="E09"{
            if left.get("creatorProposalFailures").is_some()||right.get("creatorProposalFailures").is_some(){
                if read(left,"creatorProposalFailures")?>7.||!clean(&["creatorProposalFailures"])?{return Ok(false)}
            }
            if (left.get("layoutLoss").is_some()||right.get("layoutLoss").is_some())&&
                !guard(&["layoutStructure","layoutDrift","layoutOrder","layoutLoss"])?{return Ok(false)}
            let original=operative::field(left,"fixedComparators")?;
            physical(original)?;
            return Ok(operative::field(right,"fixedComparators")?==original&&clean(&["absentFailure","competingFailure"])?&&
                guard(&["downstreamLoss"])?&&preserve(&instrument("E01",true)?,left,right)?)
        }
        if s.profile=="E08"{
            if read(left,"completeInstances")?==0.||read(right,"completeInstances")?==0.{
                if !guard(&["emptyPeak","emptyEnergy"])?{return Ok(false)}
            }
            return Ok(read(left,"completeInstances")?==read(right,"completeInstances")?&&
                clean(&["unassigned","unsupportedAppearance","appearanceMiss"])?&&
                guard(&["visibleUpper","visibleLower","brierUpper","worstAssignment","overlap",
                    "leftContained","rightContained","displacementX","displacementY"])?)
        }
        if s.profile=="E07"&&(left.get("recallLoss").is_some()||right.get("recallLoss").is_some())&&
            (!clean(&["failedRecall","recallLoss"])?||read(left,"earlierSection")?!=read(right,"earlierSection")?||
                read(right,"earlierSection")?<2.||!guard(&["recallLoss"])?){return Ok(false)}
        if s.profile=="E07"&&(left.get("consequenceLoss").is_some()||right.get("consequenceLoss").is_some())&&
            (!clean(&["consequenceLoss","failedConsequences"])?||read(left,"carriedSections")?!=read(right,"carriedSections")?||
                read(right,"carriedSections")?<2.||!guard(&["consequenceLoss"])?){return Ok(false)}
        if s.profile=="E07"&&(!clean(&["incompleteFrontiers","insufficientProse","contradictions","missedConclusion",
            "failedRevision","draftMissing","finalMissing"])?||read(left,"sectionCount")?!=read(right,"sectionCount")?||
            !guard(&["repeatedFragments","squaredProbabilityError"])?){return Ok(false)}
        if s.profile=="E03"{
            if (left.get("materialViews").is_some()||right.get("materialViews").is_some())&&
                !material_guard(&left["materialViews"],&right["materialViews"])?{return Ok(false)}
            if !clean(&["collapsedUV"])?||!guard(&["areaDistortion","exportCentroid","exportArea"])?{return Ok(false)}
            if left.get("rigUnresolved").is_some()||right.get("rigUnresolved").is_some(){
                if !clean(&["rigUnresolved"])?||!guard(&["rigPivot","rigParticipation","rigDistribution"])?{return Ok(false)}
                // Never compensate damage to a hidden side with a better
                // front silhouette, or a worse movement with a better rest pose.
                for pose in 0..3{
                    for camera in 0..4{
                        let field=format!("surface{pose}_{camera}");
                        for (next,prior) in coords(&right[&field],3)?.into_iter().zip(coords(&left[&field],3)?){
                            if next<0.||prior<0.||next>prior{return Ok(false)}
                        }
                    }
                }
            }
        }
        if s.profile=="E04"{
            if (left.get("interiorFrames").is_some()||right.get("interiorFrames").is_some())&&
                (operative::field(left,"drawingInputs")?!=operative::field(right,"drawingInputs")?||
                    read(left,"interiorFrames")?!=read(right,"interiorFrames")?||
                    read(right,"interiorFrames")?+2.0!=read(right,"displayFrames")?||
                    !clean(&["drawingControlMiss"])?||!guard(&["interiorPixels","worstInterior"])?){return Ok(false)}
            return Ok(read(left,"displayFrames")?==read(right,"displayFrames")?&&clean(&["untrackedRegions"])?&&
                guard(&["trajectoryError","worstFrame","stepError","accelerationError","regionalMotion","motionResidual",
                    "unresolvedFraction","appearance","worstPicture","edgeLoss","alphaError","flicker","anchorDrift"])?)
        }
        if s.profile=="E05"&&(!clean(&["durationSamples"])?||read(left,"exportedSamples")?!=read(right,"exportedSamples")?||
            (left.get("maxSampleJump").is_some()||right.get("maxSampleJump").is_some())&&!guard(&["maxSampleJump"])?){return Ok(false)}
        if s.profile=="E06"{
            if !clean(&["phoneSequenceErrors"])?||!guard(&["clippedFraction"])?{return Ok(false)}
            if (left.get("deliveredPhrases").is_some()||right.get("deliveredPhrases").is_some())&&
                (read(left,"deliveredPhrases")?!=2.||read(right,"deliveredPhrases")?!=2.||
                !guard(&["worstPhrase","phraseClockError","transitionError","maxTransitionJump"])?){return Ok(false)}
            if (left.get("contrastMiss").is_some()||right.get("contrastMiss").is_some())&&
                (!clean(&["contrastMiss"])?||!guard(&["contrastDistance","contrastLoss"])?){
                return Ok(false)
            }
        }
    }
    if matches!(s.profile,"E05"|"E06")&&(left.get("levelError").is_some()||right.get("levelError").is_some()){
        if left.get("exportedSamples").is_some()||right.get("exportedSamples").is_some(){
            if read(left,"exportedSamples")?<128.||read(right,"exportedSamples")?<128.||!guard(&["clippedFraction"])?{return Ok(false)}
            if s.profile=="E05"&&(!guard(&["pitchClassPath","onsetPath","thematicRecurrence"])?||
                read(right,"recurrencePairs")?<read(left,"recurrencePairs")?){return Ok(false)}
        }
        if !guard(&["levelError","sectionDynamics","sectionRecurrence","worstSection"])?{return Ok(false)}
        if s.profile=="E06"&&(!clean(&["unresolvedNotes"])?||!guard(&["noteCents"])?){return Ok(false)}
    }
    if matches!(s.profile,"E01"|"E02")&&(left.get("detailPixels").is_some()||right.get("detailPixels").is_some()){
        if !clean(&["originalTransparency"])?||read(right,"detailPixels")?<read(left,"detailPixels")?||
            !guard(&["localLight","localContrast","localHorizontal","localVertical","localChroma","worstLocal","aspectError"])?{
            return Ok(false)
        }
    }
    Ok(match s.profile{
        "E01"|"E02"=>clean(&["translucent"])?&&guard(&["red","green","blue","edgeError","worstPixel","luminanceError","chromaError"])?,
        "E03"=>clean(&["duplicateFaces","degenerateFaces","unusedVertices","unboundVertices","nonManifoldEdges","windingConflicts",
            "disconnectedVertexLinks","branchedVertexLinks"])?&&read(right,"weightDefect")?<=0.001&&
            guard(&["width","height","depth","weightDefect","jointDiscontinuity","worstTriangleDistortion"])?,
        "E04"=>((left.get("trajectoryError").is_none()&&right.get("trajectoryError").is_none())||
            guard(&["trajectoryError","worstFrame","stepError","pauseDrift","accelerationError"])?)&&clean(&["untrackedRegions"])?&&guard(&["horizontalTravel","verticalTravel","velocityVariation","relativeMotionJitter",
            "motionResidual","ambiguousBlocks"])?,
        "E05"|"E06"=>read(right,"dcOffset")?<=0.05&&guard(&["durationSamples","energyContour","scaleBands","periodicity","dcOffset",
            "pitchContour","articulationEnvelope","jumpExcess","recurrence","relativeTimingDrift","spectralRecurrence",
            if s.profile=="E06"{"vocalBandPath"}else{"octavePooledPath"}])?,
        "E07"=>read(left,"competingLabelsAtOrAboveTruth")?>0.||read(right,"competingLabelsAtOrAboveTruth")?==0.,
        "E08" if left.get("absenceBrier").is_some()||right.get("absenceBrier").is_some()=>guard(&["absenceBrier","peakFalseAlarm","falseAlarmArea"])?,
        "E08" if left.get("maskBrier").is_some()||right.get("maskBrier").is_some()=>
            guard(&["maskBrier","maskOverlapLoss","interiorMiss","exteriorLeakage","edgeLoss","calibrationGap"])?,
        "E08"=>guard(&["boxBrier","softOverlapLoss","interiorMiss","exteriorLeakage"])?,
        "E09"=>clean(&["unreachableNodes","duplicateKeys","missingPaths","contradictedValues","failedRelations"])?,
        _=>return Err("E_TYPE: unsupported comparison".into())
    })
}

// Only the private evaluator can open a reference. Producers receive no
// pathname, handle, sample, target, or signal derived from the reference.
// Only the digest names a file; no external path crosses into review.
// Native import checks the same sealed hash again on actual invocation.
pub(super) fn identification_original(a:&Authority,source:&Value,b:&mut Budget<'_>)->Result<PathBuf>{
    let sha=operative::field(source,"sha256")?;physical(sha)?;
    let dir=a.root.join("media");
    let path=dir.join(format!("{sha}.image"));
    if dir.symlink_metadata()?.file_type().is_symlink()||!path.symlink_metadata()?.is_file(){
        return Err("E_PERMISSION: isolated original required".into())
    }
    let mut f=File::open(&path)?;
    let mut left=f.metadata()?.len();
    if left==0||source["size"]!=left{return Err("E_SHAPE: sealed original length".into())}
    let mut digest=Sha256::new();let mut block=[0u8;16384];
    while left>0{
        let n=left.min(block.len()as u64);
        b.charge(n*8,n)?;
        f.read_exact(&mut block[..n as usize])?;digest.update(&block[..n as usize]);left-=n;
    }
    if format!("{:x}",digest.finalize())!=sha{return Err("E_INTEGRITY: sealed original changed".into())}
    Ok(path)
}

pub(super) fn geometry(a:&Authority,witness:&Value)->Result<File>{
    let pin=operative::field(witness,"glb")?;physical(pin)?;
    let dir=a.root.join("media");
    let path=dir.join(format!("{pin}.glb"));
    if dir.symlink_metadata()?.file_type().is_symlink()||!path.symlink_metadata()?.is_file(){
        return Err("E_PERMISSION: isolated Geometry reference required".into())
    }
    // The native reader hashes this same file while materializing it and
    // rejects an altered digest or length before interpreting any geometry.
    Ok(File::open(path)?)
}

pub(super) fn pcm(a:&Authority,wave:&Value,b:&mut Budget<'_>)->Result<Option<File>>{
    use std::io::Seek;
    if wave.get("pcm").is_none(){return Ok(None)}
    let pin=operative::field(wave,"pcm")?;physical(pin)?;
    let dir=a.root.join("media");
    let path=dir.join(format!("{pin}.pcm"));
    if dir.symlink_metadata()?.file_type().is_symlink()||!path.symlink_metadata()?.is_file(){
        return Err("E_PERMISSION: isolated waveform required".into())
    }
    let frames=wave["shape"][2].as_u64().filter(|v|(128..=1073741823).contains(v)).ok_or("E_SHAPE: RIFF frame count")?;
    let mut f=File::open(path)?;
    if wave["shape"]!=json!([1,2,frames])||f.metadata()?.len()!=4*frames{return Err("E_SHAPE: sealed PCM extent".into())}
    let mut digest=Sha256::new();let mut block=[0u8;16384];let mut left=frames*4;
    while left>0{
        let n=left.min(block.len()as u64);
        b.charge(n*8,n)?;
        f.read_exact(&mut block[..n as usize])?;digest.update(&block[..n as usize]);left-=n;
    }
    if format!("{:x}",digest.finalize())!=pin{return Err("E_INTEGRITY: sealed PCM changed".into())}
    f.rewind()?;Ok(Some(f))
}


// Only evaluator-owned, hash-addressed APNG originals. The range decoder
// checks the same immutable bytes again after its final presentation read.
pub(super) fn animation(a:&Authority,witness:&Value,b:&mut Budget<'_>)->Result<File>{
    use std::io::Seek;
    let pin=operative::field(witness,"apng")?;physical(pin)?;
    let dir=a.root.join("media");
    let path=dir.join(format!("{pin}.apng"));
    if dir.symlink_metadata()?.file_type().is_symlink()||!path.symlink_metadata()?.is_file(){
        return Err("E_PERMISSION: isolated Animation original required".into())
    }
    let mut file=File::open(path)?;
    let mut left=file.metadata()?.len();
    if left==0||witness["bytes"]!=left{return Err("E_SHAPE: Animation original extent".into())}
    let mut digest=Sha256::new();let mut block=[0u8;65536];
    while left>0{
        let n=left.min(block.len()as u64);
        b.charge(n*8,n)?;
        file.read_exact(&mut block[..n as usize])?;digest.update(&block[..n as usize]);left-=n;
    }
    if format!("{:x}",digest.finalize())!=pin{return Err("E_INTEGRITY: sealed APNG changed".into())}
    file.rewind()?;Ok(file)
}

// Only regular, digest-addressed private rasters may enter an arm. Reject a
// mislabeled/changed pair before the first exposure. Reopen and check each
// handle again when a new arm starts; the observer hashes every measured row.
pub(super) fn visual(a:&Authority,plan:&Value,target:&Value,b:&mut Budget<'_>)->Result<(File,Option<File>)>{
    use std::io::Seek;
    let w=plan["width"].as_u64().filter(|v|*v>=16).ok_or("E_SHAPE: canvas width")?;
    let h=plan["height"].as_u64().filter(|v|*v>=16).ok_or("E_SHAPE: canvas height")?;
    let pixels=w.checked_mul(h).filter(|v|(1048576..=i32::MAX as u64/4).contains(v)).ok_or("E_SHAPE: whole image needs one megapixel or more")?;
    if target["detail"]["width"]!=w||target["detail"]["height"]!=h{
        return Err("E_INTEGRITY: held detail does not cover the requested frame".into())
    }
    let dir=a.root.join("media");
    if !dir.symlink_metadata()?.is_dir(){return Err("E_PERMISSION: isolated raster directory".into())}
    let open=|pin:&str,b:&mut Budget<'_>|->Result<File>{
        physical(pin)?;
        let path=dir.join(format!("{pin}.rgba"));
        if !path.symlink_metadata()?.is_file(){return Err("E_PERMISSION: non-regular raster".into())}
        let mut file=File::open(path)?;let mut left=file.metadata()?.len();
        if left!=4*pixels{return Err("E_SHAPE: incomplete original-resolution raster".into())}
        let mut hash=Sha256::new();let mut buf=[0u8;32768];
        while left!=0{
            let count=left.min(buf.len()as u64);left-=count;b.charge(count*8,count)?;
            file.read_exact(&mut buf[..count as usize])?;hash.update(&buf[..count as usize]);
        }
        if format!("{:x}",hash.finalize())!=pin{return Err("E_INTEGRITY: sealed raster changed".into())}
        file.rewind()?;Ok(file)
    };
    let truth=open(operative::field(target,"raw")?,b)?;
    let source=if plan.get("before").is_some(){
        let rect:[u64;4]=serde_json::from_value(plan["rect"].clone())?;
        if rect[0]>=rect[2]||rect[2]>w||rect[1]>=rect[3]||rect[3]>h||rect==[0,0,w,h]||
            operative::field(plan,"region")?.trim().is_empty(){
            return Err("E_SCOPE: partial rectangle and named region required".into())
        }
        Some(open(operative::field(plan,"before")?,b)?)
    }else{None};
    Ok((truth,source))
}

// Android unlinks a private scratch file immediately after exclusive create.
// Dropped handles, cancellation and process death never expose a canvas to
// the producer, leave a reusable output, or overwrite an existing raster.
pub(super) fn scratch(a:&Authority,id:&str,index:usize,slot:u8)->Result<File>{
    physical(id)?;
    let path=a.root.join(format!(".canvas-{id}-{index}-{slot}"));
    let file=std::fs::OpenOptions::new().read(true).write(true).create_new(true).open(&path)?;
    std::fs::remove_file(&path)?;
    Ok(file)
}

pub(super) fn writing_markers(row:&Value,excluded:&BTreeSet<String>,b:&mut Budget<'_>)->Result<BTreeSet<String>>{
    consequences::validate(row,b)?;
    let recall=consequences::recall(row,b)?;
    let plan=&row["writing"];let witness=&row["writingTruth"];
    let sequence=plan["directions"].as_array().ok_or("E_TYPE: ordered Writing directions")?;
    let nodes=witness["events"].as_array().filter(|items|items.len()>=3&&items.len()==sequence.len()+1)
        .ok_or("E_EVIDENCE: full order plus transitive conclusion required")?;
    let mut markers=BTreeSet::new();
    let mut check=|value:&Value|->Result<String>{
        let text=value.as_str().ok_or("E_TYPE: literal independent field")?;
        b.charge(text.len()as u64*64,0)?;
        let key=normalized(text);let pin=hash(key.as_bytes());
        if key.is_empty()||excluded.contains(&pin)||excluded.contains(&hash(text.as_bytes())){
            return Err("E_EVIDENCE: invalid or exposed Writing passage".into())
        }
        markers.insert(format!("text:{pin}"));Ok(key)
    };
    check(&row["case"]["brief"])?;check(&row["case"]["utterance"])?;
    if recall.is_some(){check(&witness["recall"])?;}
    for item in sequence{check(item)?;}
    let mut events=BTreeSet::new();let mut chain=Vec::new();
    for event in nodes{
        let name=normalized(event.as_str().ok_or("E_TYPE: chronicle event")?);
        chain.push(name.clone());
        if name.is_empty()||name.contains(['<','>'])||!events.insert(name){return Err("E_TYPE: distinct chronological events".into())}
    }
    if let Some(edit)=plan.get("edit"){
        let clause=check(&witness["keep"])?;
        let added=normalized(operative::field(witness,"added")?);
        if edit["index"].as_u64().is_none_or(|i|i>=sequence.len()as u64)||clause.chars().count()<8||
            added.is_empty()||added.contains(['<','>'])||events.contains(&added){
            return Err("E_SCOPE: selected non-closing passage and unseen inserted event required".into())
        }
        check(&edit["instruction"])?;
    }
    if let Some(states)=witness["consequences"].as_array(){
        check(&witness["added"])?;
        for state in states{for field in ["before","after","keep"]{check(&state[field])?;}}
    }
    if row["textBytes"].as_u64().is_none_or(|v|v<1024){return Err("E_LIMIT: document output allowance".into())}
    markers.insert(format!("subject:{}",operative::digest("phone-controlled-events/1",&json!(chain))?));
    Ok(markers)
}

#[cfg(test)]
mod identification_contract_tests{
    use super::*;
    #[test] fn no_comparators_is_a_disjoint_three_condition_inventory(){
        let sensor=instrument("E08",true).unwrap();
        let scene=json!({"target":{"condition":"spatial-empty"}});
        let all=sensor.conditions(std::slice::from_ref(&scene)).unwrap();
        assert_eq!(all,BTreeSet::from(["spatial-single".to_owned(),"spatial-group".to_owned(),"spatial-empty".to_owned()]));
        assert!(sensor.conditions(&[scene.clone(),json!({"target":{"condition":"unknown-appearance"}})]).is_err());
        let mut errors=json!({"verifiedExport":1,"completeInstances":0,"visibleUpper":0,
            "emptyPeak":0.6,"emptyEnergy":0.15,"unsupportedAppearance":0,"appearanceMiss":0});
        assert!((loss(&sensor,&errors,&scene).unwrap()-0.25).abs()<1e-10);
        errors["unsupportedAppearance"]=json!(1);
        assert!(loss(&sensor,&errors,&scene).is_err());
        errors["unsupportedAppearance"]=json!(0);
        errors["completeInstances"]=json!(1);
        assert!(loss(&sensor,&errors,&scene).is_err());
        assert!(loss(&sensor,&errors,&json!({"target":{"condition":"spatial-group"}})).is_err());
        assert_eq!(loss(&sensor,&errors,&json!({"target":{"condition":"spatial-single"}})).unwrap(),0.);
    }
    #[test] fn negative_scenes_and_mixed_groups_are_new_joint_conditions(){
        let sensor=instrument("E08",true).unwrap();
        let scene=json!({"target":{"condition":"empty-scene"}});
        assert_eq!(sensor.conditions(&[]).unwrap().len(),3);
        let conditions=sensor.conditions(std::slice::from_ref(&scene)).unwrap();
        assert!(conditions.len()==5&&conditions.contains("mixed-roster")&&conditions.contains("empty-scene"));
        let old=json!({"verifiedExport":1,"completeInstances":0,"visibleUpper":0.2,"visibleLower":0.2,
            "brierUpper":0.2,"worstAssignment":0.2,"emptyPeak":0.4,"emptyEnergy":0.15,
            "unassigned":0,"unsupportedAppearance":0,"appearanceMiss":0,"overlap":0,
            "leftContained":0,"rightContained":0,"displacementX":0,"displacementY":0});
        assert!(preserve(&sensor,&old,&old).unwrap());
        let mut shifted=old.clone();
        shifted["emptyEnergy"]=json!(0.01);
        shifted["emptyPeak"]=json!(0.41);
        assert!(loss(&sensor,&shifted,&scene).unwrap()<loss(&sensor,&old,&scene).unwrap());
        assert!(!preserve(&sensor,&old,&shifted).unwrap());
        shifted["emptyPeak"]=json!(0.1);
        shifted["unsupportedAppearance"]=json!(1);
        assert!(!preserve(&sensor,&old,&shifted).unwrap());
        shifted["emptyPeak"]=Value::Null;
        assert!(loss(&sensor,&shifted,&scene).is_err());
    }
}

#[cfg(test)]
mod png_contract_tests{
    use super::*;
    #[test]
    fn new_emission_cannot_split_a_review_or_upgrade_history(){
        let art=instrument("E01",true).unwrap();
        let current=json!({"canvasEmission":"lossless-rgba-png/1","canvas":{"width":1024,"height":1024}});
        let historical=json!({"canvas":{"width":1024,"height":1024}});
        assert!(!emission(&art,std::slice::from_ref(&historical)).unwrap());
        assert!(emission(&art,&[historical,current.clone()]).is_err());
        assert!(emission(&instrument("E01",false).unwrap(),std::slice::from_ref(&current)).is_err());
        assert!(emission(&art,std::slice::from_ref(&current)).unwrap());
        assert!(check_export(&current,&json!({"errors":{"verifiedExport":1}})).is_err());
    }
}

#[cfg(test)]
mod layout_contract_tests{
    use super::*;
    #[test]
    fn directional_regression_is_not_compensated_by_a_lower_aggregate(){
        let a=json!({"layoutStructure":0.4,"layoutDrift":0.3,"layoutOrder":0.2,"layoutLoss":0.3});
        let z=json!({"layoutStructure":0.1,"layoutDrift":0.2,"layoutOrder":0.3,"layoutLoss":0.2});
        assert!(!layout_gain(&a,&z).unwrap());
        assert!(!layout_gain(&a,&a).unwrap());
        let win=json!({"layoutStructure":0.2,"layoutDrift":0.2,"layoutOrder":0.2,"layoutLoss":0.2});
        assert!(layout_gain(&a,&win).unwrap());
        assert!(layout_gain(&a,&json!({"layoutLoss":0})).is_err());
        assert_ne!(publication("E01"),publication("E09"));
    }
}

#[cfg(test)]
mod material_contract_tests{
    use super::*;
    #[test]fn untextured_or_mixed_cases_cannot_gain_the_material_check(){
        let old=json!({"target":{"cells":128}});
        let new=json!({"target":{"materialViews":"textured-surface/1","cells":128,"glb":"a".repeat(64)}});
        let sensor=instrument("E03",true).unwrap();
        assert!(!material_views(&sensor,std::slice::from_ref(&old)).unwrap());
        assert!(material_views(&sensor,std::slice::from_ref(&new)).unwrap());
        assert!(material_views(&sensor,&[old.clone(),new.clone()]).is_err());
        assert!(material_views(&instrument("E03",false).unwrap(),std::slice::from_ref(&new)).is_err());
        let mut sample=json!({"errors":{"verifiedExport":1,"rigUnresolved":0}});
        assert!(check_export(&new,&sample).is_err());
        let before=json!({"reference":"a".repeat(64),"output":"b".repeat(64),"cells":128,
            "detail":true,"views":vec![vec![0.2;8];4]});
        sample["errors"]["materialViews"]=before.clone();
        check_export(&new,&sample).unwrap();
        assert!(check_export(&old,&sample).is_err());
        let mut after=before.clone();
        after["views"][0][1]=json!(0.01);
        assert!(material_guard(&before,&after).unwrap());
        after["views"][3][6]=json!(0.21);
        assert!(!material_guard(&before,&after).unwrap());
        after["views"][3]=Value::Null;
        assert!(material_guard(&before,&after).is_err());
    }
}
