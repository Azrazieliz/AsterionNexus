"""Normal D09/D15 enrollment into existing native independent measurements.

Only the observed geometric and portable Motion domains below are enrolled.
Population and empirical acceptance remain separate independent tasks.
"""
from copy import deepcopy
from dataclasses import replace

from .contracts import OwnedFault
from .conformance import NativeIndependentInstrument
from .checkpoint19_worked_fixtures import compile_worked_fixture
from .checkpoint19_wp04_scenarios import bind_worked_request
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint

ROOT="/conventional/wp04-worked-observation"
SCHEMAS={fixture:f"asterion.wp04.{fixture.lower()}-independent-qualification/1" for fixture in ("D09","D15")}
_PROFILE={"D09":"E03","D15":"K06"}
_WITNESSES={
 "D09":{"new_editable_geometry":"editable_reimport","independent_depth_fit":"held_out_views",
        "hidden_alternatives":"topology_alternatives","uv_surface_seams":"thin_surfaces",
        "rig_reimport_edit":"editable_reimport","independent_geometry":"held_out_views"},
 "D15":{"authorized_multiview_evidence":"new_rig_motion","owned_operator_fit":"new_rig_motion",
        "heldout_phase":"new_rig_motion","force_uncertainty":"new_rig_motion",
        "new_receiver_retarget":"new_rig_motion"},
}
_OBSERVABLES={"D09":("held_out_views","thin_surfaces","topology_alternatives","occlusion_uncertainty","editable_reimport"),
              "D15":("new_rig_motion",)}


def _fail(message,**details):
    raise OwnedFault("incomplete_worked_fixture",message,**details)


def _assert(actual,relation,*,truth=None,literal=None):
    return {"actual":actual,"relation":relation,**({"truth":"/"+truth} if truth is not None
                                                   else {"literal":literal})}


def _metric(fixture,observable,checks,scope,owner_policy,max_input_bytes):
    identity="G06/"+fixture+"/"+observable
    descriptor={"operation":"evaluation.measure/"+identity,"export_policy":deepcopy(owner_policy),
                "max_input_bytes":max_input_bytes,"specification":{
                    "schema":"asterion.independent-measurement/1","metric":identity,"measure":"assertions","kind":"exact",
                    "actual":ROOT,"truth":"/wp04SpatialAdmission","maximumElements":4096,
                    "maximumChecks":len(checks),"maximumLoss":0,"checks":checks,"observationScope":scope}}
    compile_instrument(descriptor)
    return descriptor


def _original_sha(rows):
    if not isinstance(rows,list) or not rows:
        _fail("Spatial qualification needs actual frozen original receipts")
    result=[]
    for row in rows:
        original=row.get("sha256") if isinstance(row,dict) else None
        if not isinstance(original,str) or len(original)!=64 or any(c not in "0123456789abcdef" for c in original):
            _fail("Spatial qualification may not infer an original asset identity")
        result.append(original)
    if len(set(result))!=len(result):
        _fail("Spatial qualification cannot reuse an original byte identity as separate evidence")
    return sorted(result)


def _d09(truth,readers):
    need={"wp04Geometry","wp04DepthReconstruction","wp04HiddenDepthAlternatives","wp04FEMFieldCrossing",
          "wp04D09BracketAdverse","wp04SurfaceTopology"}
    if not need<=set(truth):
        _fail("D09 admission needs its actual independent original, topology, hinge and adverse observations")
    depth=truth["wp04DepthReconstruction"]
    scopes=truth["wp04SurfaceTopology"]
    if not isinstance(scopes,dict) or not scopes:
        _fail("D09 native qualification requires actual measured aperture/topology fixtures")
    surface=[]
    for output,rows in scopes.items():
        if output not in readers or not isinstance(rows,list):
            _fail("D09 enrolled surface fixture must target actual independently reopened GLB output")
        for i,row in enumerate(rows):
            if not isinstance(row,dict):
                _fail("D09 registered original surface is not a scoped geometry envelope")
            actual="/actualIndependentSurfaceTopology/"+output+"/"+str(i)
            uv=row.get("uvSet")
            if not isinstance(uv,str) or uv not in readers[output].get("uvGeometrySets",()):
                _fail("D09 producer export reader did not enroll its actual comparison UV coords")
            sheet=row.get("thinSheet")
            if isinstance(sheet,dict):
                surface.extend((_assert(actual+"/actualThinSheet/actualThicknessMetres","less-or-equal",
                                        literal=sheet["maximumThicknessMetres"]),
                                _assert(actual+"/actualThinSheet/actualSummedProjectedAreaMetresSquared",
                                        "greater-or-equal",literal=sheet["minimumProjectedAreaMetresSquared"])))
            surface.append(_assert(actual+"/actualEulerCharacteristic","equal",literal=row["eulerCharacteristic"]))
            for index,seam in enumerate(row.get("uvSeams",())):
                surface.append(_assert(actual+f"/actualUvSeamGraph/{index}/edges","equal",literal=seam["edgeCount"]))
    if not any("/actualThinSheet/" in row["actual"] for row in surface):
        _fail("D09 thin-surface instrumentation needs at least one actual independently scoped thin sheet")
    captures=depth.get("captures")
    if not isinstance(captures,list):
        _fail("D09 admission needs its actual frozen original depth inputs")
    enrolled=[row for row in captures if isinstance(row,dict) and row.get("role")=="heldout"]
    original_sha=_original_sha(enrolled)
    geometry=truth["wp04Geometry"]
    admitted={"heldoutOriginals":original_sha,"editError":geometry["hinge"]["maximumDecodedPoseErrorMetres"],
              "minimumMovement":geometry["hinge"]["minimumRealPinMovementMetres"]}
    depth_root="/actualIndependentDepthReconstruction"
    hidden=depth_root+"/actualHiddenAlternatives"
    observed_native_bearing=[]
    if "wp04D09BearingOriginals" in truth:
        alternate=truth["wp04D09BearingOriginals"]
        if not isinstance(alternate,dict) or not isinstance(alternate.get("originals"),dict) or not alternate["originals"]:
            _fail("D09 calibrated motion fixture must freeze actual independently reopened shaft originals")
        admitted["bearingOriginals"]=sorted(alternate["originals"])
        admitted["bearingPairs"]=len(alternate["pairs"])
        bearing="/actualEditableReimport/measuredBearingOriginals"
        observed_native_bearing=[
          _assert(bearing+"/actualOriginalsReopened","exact-set",truth="bearingOriginals"),
          _assert(bearing+"/actualOriginalPosePairs","equal",truth="bearingPairs"),
          _assert(bearing+"/actualConventionalEditMatchesOriginalMotion","equal",literal=True)]
    if "wp04D09Authority" in truth:
        authority=truth["wp04D09Authority"]
        withheld=set(authority["withheld"])
        admitted.update(surfaceNamespace=authority["pins"]["surfaceNamespace"],
                        provisionalSources=[row["sha256"] for row in captures if row["originalResource"] not in withheld],
                        resolvedSources=[row["sha256"] for row in captures])
        base="/actualConstructedBracket"
        observed_native_bearing.extend((
            _assert(base+"/actualSurfaceNamespace","equal",truth="surfaceNamespace"),
            _assert(base+"/actualProvisionalSources","equal",truth="provisionalSources"),
            _assert(base+"/actualResolvedSources","equal",truth="resolvedSources"),
            _assert(base+"/maximumDecodedPoseErrorMetres","less-or-equal",truth="editError"),
            _assert(base+"/actualPinMovementMetres","greater-or-equal",truth="minimumMovement"),
            _assert(base+"/protectedPlateUnchanged","equal",literal=True),
            _assert(base+"/fixedCounterpartUnchanged","equal",literal=True)))
    return admitted,[
        ([_assert(depth_root+"/heldoutFirstHits","greater-or-equal",literal=1),
          _assert(depth_root+"/independentlyVerifiedHeldoutOriginals","exact-set",truth="heldoutOriginals"),
          _assert("/actualIndependentFEMCrossing/actualIncidencesWithinTolerance","greater-or-equal",literal=1)],
         "Actual independently reopened GLB and allocated original depth/FEM evidence."),
        (surface,"Actual independently reopened thin sheets, triangle incidence, and UV seams."),
        ([_assert(hidden+"/actualCompatibleBefore","greater-or-equal",literal=2),
          _assert(hidden+"/actualCompatibleAfter","equal",literal=1)],
         "Actual original alternatives before/after the withheld interior measurements."),
        ([_assert(hidden+"/heldoutInteriorCaptureCount","greater-or-equal",literal=1),
          _assert(hidden+"/unobservedGeometryPromotedToCanonical","equal",literal=False)],
         "Actual provisional geometry and withheld verification; no closure of unseen topology."),
        ([_assert("/actualEditableReimport/maximumDecodedPoseErrorMetres","less-or-equal",truth="editError"),
          _assert("/actualEditableReimport/actualPinMovementMetres","greater-or-equal",truth="minimumMovement"),
          _assert("/actualEditableReimport/protectedPlateUnchanged","equal",literal=True),
          _assert("/actualAdverseRejection","equal",literal="E_EVIDENCE"),*observed_native_bearing],
         "Actual same native component edits in independently reopened GLB and exact under-clearance rejection.")]


def _d15(truth):
    motion=truth.get("wp04MotionAcquisition")
    if not isinstance(motion,dict):
        _fail("D15 qualification requires actual independently captured stereo and reopened native role probes")
    fitted=_original_sha(motion.get("fitViews"))
    selected=_original_sha(motion.get("selectionViews")) if "selectionViews" in motion else []
    heldout=_original_sha(motion.get("heldoutViews"))
    if len(set(fitted+selected+heldout))!=len(fitted+selected+heldout):
        _fail("D15 fit cannot see the independently withheld stereo original bytes")
    root="/actualReopenedHingeAuthority"
    return {"fitted":fitted,"selected":selected,"heldout":heldout,"positionTolerance":motion["maximumAngleError"],
            "rateTolerance":motion["maximumVelocityError"]},[(
        [_assert("/actualVerifiedFitCaptureRoots","exact-set",truth="fitted"),
         *([_assert("/actualVerifiedSelectionCaptureRoots","exact-set",truth="selected")] if selected else []),
         _assert("/actualVerifiedHeldoutCaptureRoots","exact-set",truth="heldout"),
         _assert("/actualSampledPhases","greater-or-equal",literal=3),
         _assert(root+"/actualMaximumSampleErrorRadiansAndRate/0","less-or-equal",truth="positionTolerance"),
         _assert(root+"/actualMaximumSampleErrorRadiansAndRate/1","less-or-equal",truth="rateTolerance"),
         _assert(root+"/actualSameMotionDifferentTorqueWitnessNewtonMetres","greater-or-equal",literal=.001)],
        "Actual held-out stereo, reopened signed K06, novel receiver, off-grid/derivative and torque identifiability.")]


def _d15_prepared_route(stages,truth,motion):
    """The same exact raw-byte/retarget authority applies at authoring and reopening."""
    from .wp04_d15_candidate import validate_d15_replay_sources
    receiver=stages["receiver"][-1]["request"]
    retarget=stages["retarget-motion"][-1]["request"].get("inputs",{})
    source=retarget.get("receiverState") if isinstance(retarget,dict) else None
    correspondence=retarget.get("correspondenceState") if isinstance(retarget,dict) else None
    if (receiver.get("method")!="nativeQuery" or receiver.get("operation")!="get" or receiver.get("kind")!="objects"
            or not isinstance(source,dict) or set(source)!={"observedStep","pointer"} or source["observedStep"]!="receiver"
            or not isinstance(source["pointer"],str)
            or not any(source["pointer"]==base or source["pointer"].startswith(base+"/")
                       for base in ("/records/0/value","/records/0/payload"))
            or not isinstance(correspondence,dict)
            or correspondence.get("source")!={"observedStep":"sample-motion","pointer":truth["wp04MotionAcquisition"]["samplePointer"]+"/source"}
            or any(retarget.get(key) is not None for key in ("receiver","correspondence"))):
        _fail("D15 clean native retarget must consume the actual exact signed receiver object and the observed new K06 source pin")
    receiving_state_pointer=source["pointer"]
    partition=truth["wp04MotionAcquisition"]
    if (sorted(row["sha256"] for row in partition["fitViews"])!=motion["fitRoots"] or
            sorted(row["sha256"] for row in partition["selectionViews"])!=motion["selectionRoots"] or
            sorted(row["sha256"] for row in partition["heldoutViews"])!=motion["heldoutRoots"]):
        _fail("D15 actual construction and independent replay must use the same exact original byte partitions")
    fit_steps={row.get("step") for row in partition["fitViews"]}
    selection_steps={row.get("step") for row in partition["selectionViews"]}
    heldout_steps={row.get("step") for row in partition["heldoutViews"]}
    all_steps=fit_steps|selection_steps|heldout_steps
    if (any(len(group)!=2 for group in (fit_steps,selection_steps,heldout_steps)) or len(all_steps)!=6
            or any(not isinstance(step,str) or not (step=="evidence" or step.startswith("evidence:")) for step in all_steps)):
        _fail("D15 actual E09 fit replay and held-out verification require distinct original read steps")
    def origins(value):
        if isinstance(value,dict):
            if set(value)=={"observedStep","pointer"}:
                yield value["observedStep"]
            else:
                for part in value.values():
                    yield from origins(part)
        elif isinstance(value,list):
            for part in value:
                yield from origins(part)
    # Native stage inputs may refer to other native reconstruction steps,
    # but every source edge feeding this stage is checked transitively by
    # walking all its authored requests before allowing qualification.
    dependencies={x for row in stages["reconstruct-motion"] for x in origins(row["request"])}
    involved={x for x in dependencies if x.startswith("evidence")}
    if involved!=fit_steps|selection_steps or "d15-attach-acquisition" not in dependencies:
        _fail("D15 native E09 replay cannot see any independent withheld stereo source")
    replay_inputs=stages["reconstruct-motion"][-1]["request"].get("inputs")
    if not isinstance(replay_inputs,dict):
        _fail("D15 actual native Creator replay needs its typed ordinary acquisition input")
    validate_d15_replay_sources(replay_inputs.get("evidence"),
        {row["step"]:row["sha256"] for row in partition["fitViews"]+partition["selectionViews"]},partition)
    return receiving_state_pointer


def require_normal_d15_enrollment(request,frozen,truth,binding):
    """Only complete prepared portable Motion counts as the normal D15 row."""
    from .wp04_d15_candidate import validate_d15_attachment, validate_d15_enrollment
    from .wp04_d15_complete_qualification import SECTIONS, validate_configuration

    if (frozen.get("fixtures")!=["D15"] or frozen.get("profile")!="K06" or frozen.get("gate")!="G06"
            or request.get("wp04Qualification")!=SCHEMAS["D15"] or not isinstance(truth,dict)
            or not isinstance(binding,dict) or binding.get("fixture")!="D15"):
        _fail("D15 normal gate requires its independently enrolled ordinary complete signed K06 scenario")
    motion=validate_d15_enrollment(binding.get("admitted_motion"))
    complete=validate_configuration(binding.get("d15_complete"))
    validate_d15_attachment(binding.get("d15_attachment"))
    if motion!=truth.get("wp04PreparedD15Motion") or complete!=truth.get("wp04D15Complete"):
        _fail("D15 normal gate cannot substitute the signed prepared Motion or omit its physical playback and variation")
    admitted,_=_d15(truth)
    if (_d15_prepared_route(binding["stages"],truth,motion)!=truth.get("wp04D15ReceiverStatePointer")
            or frozen.get("workedObservations")!={"D15":_worked("D15",complete)}
            or set(frozen.get("observables",()))!={"new_rig_motion","playback"}):
        _fail("D15 normal gate must bind the actual signed receiver and complete playback in the same protected scope")
    instruments=frozen.get("instruments",{})
    for name in ("new_rig_motion","playback"):
        if (instruments.get(name,{}).get("identity")!="G06/D15/"+name
                or instruments.get(name,{}).get("kind")!="exact"):
            _fail("D15 normal gate needs its exact signed scoped independent instrument",observable=name)
    admitted.update(candidateManifest=motion["manifestChunk"],fitEnvelope=motion["fitEnvelopeDigest"],
                    completeSections=list(SECTIONS))
    if admitted!=truth.get("wp04SpatialAdmission"):
        _fail("D15 normal independent observer scope differs from the actual fit, selection and untouched originals")


def compile_spatial_qualification(fixture,*,stages,exports,readers,truth,equation_tolerances,
                                  owner_policy,max_input_bytes,maximum_elements=4096,maximum_checks=64,
                                  prepared_motion=None,d09_attachment=None,d15_attachment=None,d15_complete=None):
    if (fixture not in SCHEMAS or not isinstance(truth,dict)
            or set(truth)&{"worked","wp04SpatialAdmission","wp04PreparedD15Motion","wp04D15ReceiverStatePointer","wp04D15Complete"}):
        _fail("Only real D09/D15 scoped G06 instruments are supported")
    motion=None
    if prepared_motion is not None:
        from .wp04_d15_candidate import PreparedD15Candidate,validate_d15_enrollment
        if fixture!="D15" or not isinstance(prepared_motion,PreparedD15Candidate):
            _fail("D15 requires the actual separately prepared signed K06 role")
        motion=validate_d15_enrollment(prepared_motion.enrollment)
        if (prepared_motion.experiment_file.namespace,prepared_motion.experiment_file.revision)!=(motion["namespace"],motion["revision"]):
            _fail("D15 staged role differs from the frozen signed private K06 revision")
    request=bind_worked_request(fixture,stages=stages,exports=exports,readers=readers,admitted_motion=motion,d09_attachment=d09_attachment,
                                d15_attachment=d15_attachment,d15_complete=d15_complete)
    request["wp04Qualification"]=SCHEMAS[fixture]
    admitted,groups=_d09(truth,readers) if fixture=="D09" else _d15(truth)
    receiving_state_pointer=None
    if motion is not None:
        receiving_state_pointer=_d15_prepared_route(stages,truth,motion)
        admitted.update(candidateManifest=motion["manifestChunk"],fitEnvelope=motion["fitEnvelopeDigest"])
        groups[0][0].extend((_assert("/actualPreparedMotion/actualCandidateManifest","equal",truth="candidateManifest"),
                              _assert("/actualPreparedMotion/actualFitEnvelopeDigest","equal",truth="fitEnvelope"),
                              _assert("/actualPreparedMotion/actualCreatorSessionRetired","equal",literal=True),
                              _assert("/actualPreparedMotion/actualCreatorRequiredByReceivers","equal",literal=False)))
    observables=_observables(fixture,d15_complete)
    if d15_complete is not None:
        from .wp04_d15_complete_qualification import SECTIONS, VARIATION_REJECTION
        admitted["completeSections"]=list(SECTIONS)
        m="/actualCompleteMotion"
        groups.append(([_assert(m+"/actualSections","exact-set",truth="completeSections"),
                        _assert(m+"/actualGeneratedLoop/actualDecodedFrames","greater-or-equal",literal=16),
                        _assert(m+"/actualGeneratedLoop/durationSeconds","equal",literal=2),
                        _assert(m+"/actualVariationSampleCount","equal",literal=7),
                        _assert(m+"/actualMaximumVariationErrorsRadiansAndRate/0","less-or-equal",literal=1e-8),
                        _assert(m+"/actualMaximumVariationErrorsRadiansAndRate/1","less-or-equal",literal=1e-8),
                        _assert(m+"/actualVariationRejections/variation-outside","equal",literal=VARIATION_REJECTION),
                        _assert(m+"/actualVariationRejections/variation-hinge-bound","equal",literal=VARIATION_REJECTION)],
                       "Actual reopened K06 sections, independently decoded signed generated demonstration, and bounded continuous variation/rejection."))
    if any(len(checks)>maximum_checks for checks,_ in groups):
        _fail("Spatial native independent checks exceed the stated measurement grant")
    independent=[_metric(fixture,key,checks,scope,owner_policy,max_input_bytes)
                 for key,(checks,scope) in zip(observables,groups,strict=True)]
    equations=compile_worked_fixture(fixture,selectors={name:ROOT+"/"+name for name in equation_tolerances},
        tolerances=equation_tolerances,export_policy=owner_policy,max_input_bytes=max_input_bytes,
        maximum_elements=maximum_elements,maximum_checks=maximum_checks)
    return {"schema":SCHEMAS[fixture],"fixture":fixture,
            "independent_measurements":[*independent,*equations["independent_measurements"]],
            "request":request,"truth":{**deepcopy(truth),**equations["protectedTruth"],"wp04SpatialAdmission":admitted,
                                       **({"wp04PreparedD15Motion":deepcopy(motion),
                                           "wp04D15ReceiverStatePointer":receiving_state_pointer} if motion is not None else {}),
                                       **({"wp04D15Complete":deepcopy(d15_complete)} if d15_complete is not None else {})}}


def _observables(fixture, complete):
    return (*_OBSERVABLES[fixture],"playback") if fixture=="D15" and complete is not None else _OBSERVABLES[fixture]


def _worked(fixture, complete):
    return {**_WITNESSES[fixture],**({"complete_k06":"playback"} if fixture=="D15" and complete is not None else {})}


def seal_spatial_task(compiled,*,identity,evidence,independent_group,stratum,annex_clauses,instruments,budget):
    fixture=compiled.get("fixture")
    if (fixture not in SCHEMAS or compiled.get("schema")!=SCHEMAS[fixture] or not evidence
            or not all(isinstance(v,str) and v for v in (identity,independent_group,stratum))):
        _fail("Spatial qualification needs actual case, source and independent cohort")
    if fixture=="D09":
        from .wp04_d09_axis_trial import require_d09_authority
        if not all(isinstance(compiled.get("truth",{}).get(k),dict) for k in ("wp04D09Authority","wp04D09BearingOriginals")):
            _fail("D09 normal qualification cannot seal a generic geometry trial as the signed bracket and depth case")
        require_d09_authority(compiled["request"]["wp04Scenario"],compiled["truth"])
    if fixture=="D15" and not isinstance(compiled.get("truth",{}).get("wp04PreparedD15Motion"),dict):
        _fail("D15 normal qualification cannot seal a preexisting substitute K06 instead of the prepared actual candidate")
    metrics={item["specification"]["metric"] for item in compiled["independent_measurements"]}
    if not isinstance(instruments,dict) or set(instruments)!=metrics:
        _fail("Spatial qualification requires the actual signed evaluator files")
    def binding(metric):
        instance=instruments[metric]
        if not isinstance(instance,NativeIndependentInstrument) or instance.metric!=metric:
            _fail("Spatial qualification did not reopen its exact signed native instrument",metric=metric)
        return dict(identity=metric,owner=instance.owner,revision=instance.revision,kind="exact")
    complete=compiled["truth"].get("wp04D15Complete")
    observables=_observables(fixture,complete)
    choices={name:binding("G06/"+fixture+"/"+name) for name in observables}
    equations=sorted(k for k in metrics if k.startswith(fixture+"/"))
    choices.update({k:binding(k) for k in equations})
    from .wp04_instrument_enrollment import seal_verified_wp04_request
    task=dict(identity=identity,evidence=evidence,independent_group=independent_group,stratum=stratum,profile=_PROFILE[fixture],
              request=seal_verified_wp04_request(compiled,instruments,budget),truth=compiled["truth"])
    row={key:task[key] for key in ("identity","evidence","independent_group","stratum","profile")}
    row.update(gate="G06",fixtures=[fixture],observables=list(observables),instruments=choices,
               annexClauses=list(annex_clauses),workedObservations={fixture:_worked(fixture,complete)},workedEquations=equations,
               requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def spatial_measurement_input(task,frozen,observed):
    named=task["request"]["wp04Qualification"]
    fixture=next((key for key,definition in SCHEMAS.items() if definition==named),None)
    if fixture is None:
        _fail("Spatial compact native observations cannot replace another authored evaluator")
    complete=task["truth"].get("wp04D15Complete")
    observables=_observables(fixture,complete)
    if (frozen["profile"]!=_PROFILE[fixture] or frozen["gate"]!="G06"
            or frozen.get("fixtures")!=[fixture] or frozen.get("workedObservations")!={fixture:_worked(fixture,complete)}
            or set(frozen.get("observables",()))!=set(observables)
            or any(frozen["instruments"].get(key,{}).get("identity")!="G06/"+fixture+"/"+key for key in observables)
            or any(row["kind"]!="exact" for row in frozen["instruments"].values())):
        _fail("Spatial compact native observations cannot replace another authored evaluator")
    record=observed.conventional.get("wp04-worked-observation")
    if not isinstance(record,dict) or (complete is not None and not isinstance(record.get("actualCompleteMotion"),dict)):
        _fail("Spatial native qualification lacks its actual independently observed worked result")
    scope={**task,"request":{"qualification":named,"fullRequestDigest":frozen["requestDigest"],
                            "fullTruthDigest":frozen["truthDigest"]},
           "truth":{key:task["truth"][key] for key in ("worked","wp04SpatialAdmission")}}
    return scope,replace(observed,native_state={"files":observed.native_state["files"],
                                                "experiment":observed.native_state["experiment"]},
                         conventional={"wp04-worked-observation":record})
