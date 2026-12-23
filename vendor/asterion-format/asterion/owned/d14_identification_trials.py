"""Frozen D14 native E08/K07 replay and independent spatial attribution."""
from __future__ import annotations

from copy import deepcopy
import re
from uuid import UUID

from .contracts import OwnedFault
from .conformance import reserved
from .wp03_visual_trials import eq, exact_measure, ref, step, task_capabilities, task_steps
from .wp09_shared_trials import freeze_shared_task


KEY="d14Identification"
OUTPUT="d14-independent-attribution"
ORIGINAL="d14-original"
SHA=re.compile(r"[0-9a-f]{64}")
LABEL=re.compile(r"[A-Za-z0-9_.:/ -]{1,160}")


def fail(message,**details):
    raise OwnedFault("incomplete_d14_identification",message,**details)


def _sha(value):
    return isinstance(value,str) and SHA.fullmatch(value) is not None


def _label(value):
    return isinstance(value,str) and LABEL.fullmatch(value) is not None


def _owner(value):
    try:
        return str(UUID(value))==value
    except (AttributeError,TypeError,ValueError):
        return False


def _identity(value,namespace):
    try:
        owner,local=value.split(":")
        return owner==namespace and _owner(local)
    except (AttributeError,ValueError):
        return False


def _extent(value):
    return isinstance(value,list) and len(value)==2 and all(type(n) is int and n>0 for n in value)


def _handle(value,*,operation,taxonomy=False,related=False):
    required={"namespace","revision","operation","lease","lease_epoch","generation","binding"}
    if not related:
        required.add("object")
    if taxonomy:
        required.update(("compare","traverse"))
    if (not isinstance(value,dict) or not required<=set(value) or not set(value)<=required|{"selector"}
            or not _owner(value["namespace"]) or not _sha(value["revision"])
            or value["operation"]!=operation
            or (not related and not _identity(value["object"],value["namespace"]))
            or type(value["lease_epoch"]) is not int or value["lease_epoch"]<0
            or type(value["generation"]) is not int or value["generation"]<0
            or not isinstance(value["lease"],str) or not value["lease"]
            or not isinstance(value["binding"],dict) or not _sha(value["binding"].get("requirement"))):
        fail("D14 requires the actual exact signed clip handle, not an inline taxonomy or Character record")
    if taxonomy:
        for name in ("compare","traverse"):
            offer=_handle(value[name],operation={"compare":"taxonomy.compare-page","traverse":"taxonomy.traverse"}[name],related=True)
            if (offer["namespace"],offer["revision"])!=(value["namespace"],value["revision"]):
                fail("D14 compare and traverse must bind the same admitted K07 revision")
    return deepcopy(value)


def _runs(rows,pixels,budget=None):
    if not isinstance(rows,list) or not rows or len(rows)>pixels:
        fail("D14 annotations require actual independent nonempty support")
    end=0
    count=0
    for row in rows:
        if budget is not None:
            budget.charge(work=1)
        if (not isinstance(row,list) or len(row)!=2 or any(type(v) is not int for v in row)
                or row[0]<end or row[1]<=0 or row[0]+row[1]>pixels):
            fail("D14 annotation runs must be ordered, nonoverlapping and within the frozen observation grid")
        end=row[0]+row[1]
        count+=row[1]
    return count


def _plan(binding):
    if not isinstance(binding,dict) or set(binding)-{"candidateReplay","swappedCrops","pregraphCase","groupedFit","canonicalFamilyTrace","graphReplay"}!={"actionObject","producer","taxonomy","characters","source","seed","limits"}:
        fail("D14 needs the exact ordinary production action, pinned K07/K01 clips and independently frozen original")
    prod=binding["producer"]
    if (not isinstance(prod,dict) or set(prod)!={"namespace","revision"} or not _owner(prod["namespace"])
            or not _sha(prod["revision"]) or not _identity(binding["actionObject"],prod["namespace"])):
        fail("D14 native Identification action is not owned by its exact E08 revision")
    source=binding["source"]
    if (not isinstance(source,dict) or set(source)!={"filename","size","sha256","extent","maximumBytes","maximumPixels"}
            or not _label(source["filename"]) or not _sha(source["sha256"]) or not _extent(source["extent"])
            or any(type(source[k]) is not int or source[k]<=0 for k in ("size","maximumBytes","maximumPixels"))
            or source["size"]>source["maximumBytes"] or source["extent"][0]*source["extent"][1]>source["maximumPixels"]):
        fail("D14 must bind independently decodable, untouched original image bytes under exact limits")
    taxonomy=_handle(binding["taxonomy"],operation="taxonomy.page",taxonomy=True)
    characters=binding["characters"]
    if (not isinstance(characters,list) or not characters or taxonomy["namespace"]==prod["namespace"]
            or type(binding["seed"]) is not int):
        fail("D14 attributed identification requires authorized distinct K07 and Character knowledge")
    characters=[_handle(handle,operation="character.graph-match") for handle in characters]
    owners={handle["namespace"] for handle in characters}
    if len(owners)!=len(characters) or {prod["namespace"],taxonomy["namespace"]}&owners:
        fail("D14 candidate clips must have distinct authority and cannot replace E08 or K07")
    return prod,source,taxonomy,characters


def _truth(annotation,budget=None):
    if not isinstance(annotation,dict) or set(annotation)-{"candidateReplay","abstention","pregraphCase","groupedFitPolicy","canonicalFamilyTrace","graphReplay"}!={"grid","supports","minimumIoU","families","terms"}:
        fail("D14 requires frozen independent support and taxonomy evidence, not product screenshots")
    grid=annotation["grid"]
    supports=annotation["supports"]
    families=annotation["families"]
    terms=annotation["terms"]
    threshold=annotation["minimumIoU"]
    if (not _extent(grid) or not isinstance(supports,dict) or set(supports)!={"A","B","scene"}
            or type(threshold) not in (int,float) or not .5<threshold<=1
            or not isinstance(families,dict) or set(families)!={"hair","eyes","height","horn","sceneProp"}
            or not all(_label(v) for v in families.values()) or len(set(families.values()))!=len(families)
            or not isinstance(terms,dict) or set(terms)!={"A-hair","A-eyes","scene-prop"} or not all(_label(v) for v in terms.values())):
        fail("D14 requires two separately attributed subject masks, an excluded prop, and exact taxonomy semantics")
    n=grid[0]*grid[1]
    for rows in supports.values():
        _runs(rows,n,budget)
    return n


def _single_structure(binding):
    producer,source,taxonomy,characters=_plan(binding)
    original=step(ORIGINAL,"identification","nativeImport",hostBinding="original",mime="image/png",
        filename=source["filename"],expectedBytes=source["size"],maximumBytes=source["maximumBytes"],
        expectedSha256=source["sha256"],artifacts=[(ORIGINAL,"")])
    inputs={"instruction":"Identify the visible subjects and scene evidence","seed":binding["seed"],
            "taxonomy":taxonomy,"characters":characters,"nativeInputs":{"source":[ref(ORIGINAL)]}}
    experiment=task_steps(binding["actionObject"],inputs,binding["limits"],prefix=(original,),role="identification")
    # Native E08 has paged evidence, not an obligatory primary conventional
    # export; the retained construction and authentic original are observed.
    complete=next(row for row in experiment["steps"] if row["id"]=="complete")
    complete["artifacts"]=[]
    readers={ORIGINAL:{"mediaTypes":["image/png"],"maximumFrames":1,"maximumPixels":source["maximumPixels"],
                       "maximumBytes":source["maximumBytes"]}}
    if "candidateReplay" in binding:
        from .d14_candidate_replay import extend_candidate_recipe
        extend_candidate_recipe(experiment,readers,binding)
    if "groupedFit" in binding:
        from .d14_grouped_fit_observation import extend
        extend(experiment,binding)
    if "canonicalFamilyTrace" in binding:
        from .d14_family_observation import extend_family_route
        extend_family_route(experiment,binding)
    return {"experiments":{"candidate":experiment},"outputObservations":{"candidate":readers}}


def _structure(binding):
    request=_single_structure(binding)
    if "swappedCrops" not in binding:
        return request
    from .d14_swapped_crops import swap_binding

    if "candidateReplay" in binding:
        fail("D14 swapped-crop attribution has a separate paired evidence allocation")
    variant=_single_structure(swap_binding(binding))
    return {key:{"baseline":request[key]["candidate"],"candidate":variant[key]["candidate"]} for key in request}


def d14_subject_trial(*,binding,annotation,export_policy,max_input_bytes,maximum_elements):
    _truth(annotation)
    _candidate_evidence(binding,annotation)
    request=_structure(binding)
    request[KEY]=deepcopy(binding)
    root="/conventional/"+OUTPUT
    args={"export_policy":export_policy,"max_input_bytes":max_input_bytes,"maximum_elements":maximum_elements}
    swap_checks_list=[]
    if "swappedCrops" in binding:
        from .d14_swapped_crops import swap_checks
        swap_checks_list=swap_checks()
    instruments={
        "subject_masks":exact_measure("D14/actual_subject_masks","",[
            eq(root+"/subjectCount",2),eq(root+"/masksAreDistinct",True),
            {"actual":root+"/A/IoU","truth":"/D14/annotation/minimumIoU","relation":"greater-or-equal"},
            {"actual":root+"/B/IoU","truth":"/D14/annotation/minimumIoU","relation":"greater-or-equal"}],**args),
        "false_attribution":exact_measure("D14/scene_only_prop","",[
            eq(root+"/scenePropSupport",True),eq(root+"/A/propPixels",0),eq(root+"/B/propPixels",0),
            eq(root+"/A/subjectHornAccepted",False),eq(root+"/B/subjectHornAccepted",False),*swap_checks_list],**args),
        "occlusion":exact_measure("D14/visibility_knownness","",[
            eq(root+"/A/hairAccepted",True),eq(root+"/A/eyeAccepted",True),
            eq(root+"/A/heightUnsupported",True),eq(root+"/B/eyeOccludedUnaccepted",True)],**args),
    }
    worked={"actual_subject_masks":"subject_masks"}
    if "canonicalFamilyTrace" in binding:
        from .d14_family_observation import family_measure
        instruments["canonical_family_trace"]=family_measure(**args,output=OUTPUT)
        worked["all_applicable_families"]="canonical_family_trace"
    if swap_checks_list:
        worked["swapped_crop_attribution"]="false_attribution"
    if "candidateReplay" in binding:
        from .d14_candidate_replay import candidate_instruments
        instruments.update(candidate_instruments(**args,output=OUTPUT,pregraph_case_truth=annotation.get("pregraphCase"),
            grouped_fit="groupedFit" in binding, graph_replay="graphReplay" in binding))
        worked.update({"canonical_order":"canonical_order","indexed_candidate_sets":"indexed_exhaustive_equivalence"})
        if "graphReplay" in binding:
            worked["native_graph_matching"]="indexed_exhaustive_equivalence"
        if "abstention" in annotation:
            from .d14_abstention import abstention_measure
            instruments["known_unknowns"]=abstention_measure(**args,output=OUTPUT,truth=annotation["abstention"])
            worked["calibrated_abstention"]="known_unknowns"
    return {"fixture":"D14","request":request,"truth":{"D14":{"binding":deepcopy(binding),"annotation":deepcopy(annotation)}},
            "instruments":instruments,"workedObservations":worked}


def _candidate_evidence(binding,annotation,budget=None):
    if ("canonicalFamilyTrace" in binding)!=("canonicalFamilyTrace" in annotation):
        fail("D14 ordered family checks require the matching actual K07 replay and protected family definitions")
    if "canonicalFamilyTrace" in binding:
        from .d14_family_observation import family_truth
        if binding["canonicalFamilyTrace"] is not True:
            fail("D14 canonical family trace cannot expose its held-out roster to production")
        roster=family_truth(annotation["canonicalFamilyTrace"],budget)
        family=annotation["families"]
        if not {family[key] for key in ("hair","eyes","height","horn")} <= {row["identity"] for row in roster["subject"]} or (
                family["sceneProp"] not in {row["identity"] for row in roster["image"]}):
            fail("D14 held-out Character and scene observations must belong to their exact separate rosters")
    if ("candidateReplay" in binding)!=("candidateReplay" in annotation):
        fail("D14 actual candidate replay and independent canonical truth must be allocated together")
    if "candidateReplay" in binding:
        from .d14_candidate_replay import candidate_plan,candidate_truth
        candidate_truth(annotation["candidateReplay"],candidate_plan(binding["candidateReplay"]),budget)
    if ("graphReplay" in binding)!=("graphReplay" in annotation):
        fail("D14 scope must enroll the exact expected K01 comparison set independently")
    if "graphReplay" in binding:
        roster=annotation["graphReplay"]
        if (binding["graphReplay"] is not True or "candidateReplay" not in binding
                or not isinstance(roster,dict) or set(roster)!={"A","B"}):
            fail("D14 native graph judgment needs independently allocated subject-specific candidates")
        for subject, identities in roster.items():
            if (not isinstance(identities,list) or not 1<=len(identities)<=16
                    or not all(isinstance(item,str) for item in identities) or len(set(identities))!=len(identities)
                    or not set(identities)<=set(annotation["candidateReplay"]["frontiers"][subject])):
                fail("D14 exact graph-trace candidate does not belong to its subject frontier")
    if ("pregraphCase" in binding)!=("pregraphCase" in annotation):
        fail("D14 pregraph candidate observation requires its frozen independent reference")
    if "pregraphCase" in annotation:
        from .d14_candidate_replay import pregraph_truth
        if binding["pregraphCase"] is not True or "candidateReplay" not in binding or "swappedCrops" in binding:
            fail("D14 pregraph reference requires one original and the corresponding actual native candidate replay")
        pregraph_truth(annotation["pregraphCase"],annotation["candidateReplay"])
    if ("groupedFit" in binding)!=("groupedFitPolicy" in annotation):
        fail("D14 grouped conditional fit needs an independently frozen reviewed cohort and exact fitting policy")
    if "groupedFit" in binding:
        from .d14_grouped_fit_observation import enrollment
        if "candidateReplay" not in binding or "swappedCrops" in binding:
            fail("D14 grouped fit witness attaches only to the native K07 replay under the exact enrolled producer")
        enrollment(binding,annotation["groupedFitPolicy"])
    if "abstention" in annotation:
        from .d14_abstention import abstention_truth
        if "candidateReplay" not in binding:
            fail("D14 calibrated abstention requires actual retained candidate pages and exact coverage")
        abstention_truth(annotation["abstention"],annotation["candidateReplay"]["frontiers"])


def freeze_d14_subject_task(trial,**allocation):
    if trial.get("fixture")!="D14":
        fail("This actual attribution allocation belongs to checkpoint D14")
    return freeze_shared_task(trial,profile="E08",gate="G10",**allocation)


def d14_capabilities(trial,plan,task,*,original_path,side="candidate"):
    return task_capabilities(trial["request"]["experiments"][side],plan,task,side,original_path=original_path)


def verify_d14_request(request,frozen,truth,budget):
    declaration=request.get(KEY)
    observed=frozen.get("workedObservations",{}).get("D14",{})
    if declaration is None:
        if observed.get("actual_subject_masks")=="subject_masks" or set(observed)&{"all_applicable_families","native_graph_matching"}:
            fail("D14 actual subject mask acceptance cannot enroll a generic observer without the native route")
        return None
    d14=truth.get("D14",{})
    measured={"subject_masks","false_attribution","occlusion"}
    if (set(frozen.get("fixtures",()))!={"D14"} or frozen.get("profile")!="E08" or frozen.get("gate")!="G10"
            or observed.get("actual_subject_masks")!="subject_masks" or not measured<=set(frozen["instruments"])
            or declaration!=d14.get("binding")
            or any(key in request for key in ("processTrials","wp04Qualification"))):
        fail("D14 must use its single exact held-out E08 attribution trial")
    _truth(d14["annotation"],budget)
    _candidate_evidence(declaration,d14["annotation"],budget)
    expected=_structure(declaration)
    if any(request.get(key)!=value for key,value in expected.items()):
        fail("D14 retained-source, native production or independent reader path differs from the frozen recipe")
    if ("swappedCrops" in declaration)!=(observed.get("swapped_crop_attribution")=="false_attribution"):
        fail("D14 crop-swap verdict cannot substitute a single source or reordering of native output")
    if "swappedCrops" in declaration:
        from .d14_swapped_crops import reassign_annotation
        reassign_annotation(declaration,d14["annotation"],budget)
    candidate_coverage={key:observed[key] for key in ("indexed_candidate_sets","canonical_order") if key in observed}
    expected_coverage={"indexed_candidate_sets":"indexed_exhaustive_equivalence","canonical_order":"canonical_order"} if "candidateReplay" in declaration else {}
    if candidate_coverage!=expected_coverage or not set(expected_coverage.values())<=set(frozen["instruments"]):
        fail("D14 candidate frontier and canonical-order gates require the actual paired native routes")
    if observed.get("native_graph_matching") != ("indexed_exhaustive_equivalence" if "graphReplay" in declaration else None):
        fail("D14 must bind native graph matching to actual signed K01 comparison results")
    family_coverage=observed.get("all_applicable_families")
    if ("canonicalFamilyTrace" in declaration)!=(family_coverage=="canonical_family_trace"
            and "canonical_family_trace" in frozen["instruments"]) or (
                family_coverage is not None and family_coverage!="canonical_family_trace"):
        fail("D14 complete canonical family coverage needs the actual bounded subject-first native replay")
    if ("abstention" in d14["annotation"])!=(observed.get("calibrated_abstention")=="known_unknowns" and "known_unknowns" in frozen["instruments"]):
        fail("D14 cannot claim calibrated abstention without the actual independently enrolled candidate scores")
    case=d14["annotation"].get("pregraphCase")
    if case is not None and (frozen.get("evidence")!=case["reviewEvidence"] or frozen.get("independent_group")!=case["work"]):
        fail("D14 pregraph labels must bind the actual independently enrolled evidence and work")
    return d14


def _mask(mask,n,budget):
    if not isinstance(mask,list) or len(mask)!=n:
        fail("D14 actual native mask differs from the externally annotated grid")
    budget.charge(work=n)
    if any(type(value) is not bool for value in mask):
        fail("D14 only observes exact native Boolean masks")


def _hits(mask,runs,budget):
    hits=0
    for start,length in runs:
        budget.charge(work=length+1)
        hits+=sum(mask[i] for i in range(start,start+length))
    return hits


def _match(masks,annotation,n,budget):
    """Match the two unordered actual masks to blinded held-out supports."""
    supports=annotation["supports"]
    with reserved(budget,n*3+4096):
        claimed=bytearray(n)
        for label in ("A","B","scene"):
            for start,length in supports[label]:
                budget.charge(work=length+1)
                for i in range(start,start+length):
                    if claimed[i]:
                        fail("D14 held-out visible subjects and scene annotations must be disjoint")
                    claimed[i]=1
    matrix=[]
    for mask in masks:
        _mask(mask,n,budget)
        budget.charge(work=n)
        area=sum(mask)
        row=[]
        for label in ("A","B"):
            intersection=_hits(mask,supports[label],budget)
            union=_runs(supports[label],n,budget)+area-intersection
            row.append(intersection/union)
        matrix.append(row)
    same=matrix[0][0]+matrix[1][1]
    swapped=matrix[0][1]+matrix[1][0]
    if same==swapped:
        fail("D14 actual subject masks lack an independently distinguishable subject assignment")
    i,j=(0,1) if same>swapped else (1,0)
    return {"A":(i,matrix[i][0]),"B":(j,matrix[j][1])}


def _term(row,term):
    return row.get("status")=="accepted" and term in row.get("values",())


def observe_d14(native,records,enrollment,budget,*,side="candidate"):
    binding,annotation=enrollment["binding"],enrollment["annotation"]
    paired="swappedCrops" in binding
    if paired and side=="candidate":
        from .d14_swapped_crops import reassign_annotation,swap_binding
        annotation=reassign_annotation(binding,annotation,budget)
        binding=swap_binding(binding)
    elif side!="candidate" and not (paired and side=="baseline"):
        fail("D14 could not observe an unallocated second source")
    producer,source,taxonomy,_=_plan(binding)
    n=_truth(annotation,budget)
    original=records.get(ORIGINAL,{})
    record=native["steps"]["construction"]["result"]
    entries=record.get("records",())
    completed=native["steps"]["complete"]["result"]
    decoded=original.get("decoded",{})
    frames=decoded.get("frames",())
    original_pin=native["files"].get("identification",{})
    if (native.get("receiverUnchanged") is not True or original_pin!={**producer,"profile":"E08"}
            or original.get("sha256")!=source["sha256"] or original.get("size")!=source["size"]
            or decoded.get("decoder")!="independent-pillow/1" or len(frames)!=1
            or [frames[0].get("width"),frames[0].get("height")]!=source["extent"]
            or len(entries)!=1 or entries[0].get("type")!="owned:E08-construction"
            or entries[0].get("id")!=completed.get("construction")):
        fail("D14 needs actual retained E08 output and independently decoded bytes of the exact selected original")
    output=entries[0]["payload"]
    mask_shape=output.get("observations",{}).get("mask_logits",{}).get("shape",())
    evidence=output.get("source")
    if (output.get("pixels",{}).get("sourceSha256")!=source["sha256"] or output.get("taxonomy")!=taxonomy
            or output.get("canonical_write") is not False or output.get("interpretationState")!="grounded-interpretation"
            or output.get("traversalComplete") is not True or len(mask_shape)!=4
            or list(reversed(mask_shape[2:]))!=annotation["grid"]):
        fail("D14 must retain actual grounded E08 source and K07 authority without asserting canonical writes")
    groups=output.get("subjects",())
    native_masks=output.get("masks",())
    if (len(groups)!=2 or len({group.get("identity") for group in groups})!=2
            or len(output.get("interpretations",()))!=1 or not isinstance(native_masks,list) or len(native_masks)!=mask_shape[1]):
        fail("D14 requires two actual distinct supported subjects, not an ambiguous or collapsed partition")
    masks=[]
    members=[]
    used=set()
    for group in groups:
        rows,regions=group.get("members",()),group.get("regions",())
        mask=group.get("mask")
        _mask(mask,n,budget)
        if (group.get("source")!=evidence or len(rows)!=1 or len(regions)!=1
                or type(regions[0]) is not int or not 0<=regions[0]<len(native_masks)
                or regions[0] in used or rows[0].get("region")!=regions[0] or rows[0].get("source")!=evidence):
            fail("D14 actual partition must attribute the real separate native subject masks to this original")
        used.add(regions[0])
        _mask(native_masks[regions[0]],n,budget)
        budget.charge(work=n)
        if mask!=native_masks[regions[0]]:
            fail("D14 subject output mask substitutes differently attributed geometry")
        masks.append(mask)
        members.append(rows[0])
    matched=_match(masks,annotation,n,budget)
    families,terms=annotation["families"],annotation["terms"]
    scene=output["interpretations"][0].get("imageObservations",{}).get(families["sceneProp"],{})
    result={"subjectCount":2,"masksAreDistinct":len(used)==2,"scenePropSupport":_term(scene,terms["scene-prop"]) and scene.get("subject") is None
            and scene.get("source")==evidence}
    for label,(index,iou) in matched.items():
        member=members[index]
        rows=member.get("observations",{})
        for family in ("hair","eyes","height","horn"):
            row=rows.get(families[family])
            if row is not None:
                if row.get("source")!=evidence or row.get("subject")!=member.get("identity"):
                    fail("D14 found an attribute attributed to another subject or original")
                if row.get("status")=="accepted":
                    budget.charge(work=n)
                    if row.get("support",{}).get("mask")!=masks[index]:
                        fail("D14 accepted observation cites another subject's actual support")
        eye=rows.get(families["eyes"],{})
        height=rows.get(families["height"],{})
        result[label]={"IoU":iou,"propPixels":_hits(masks[index],annotation["supports"]["scene"],budget),
            "subjectHornAccepted":rows.get(families["horn"],{}).get("status")=="accepted",
            "hairAccepted":_term(rows.get(families["hair"],{}),terms["A-hair"]),
            "eyeAccepted":_term(eye,terms["A-eyes"]),
            "heightUnsupported":height.get("applicability")=="applicable" and height.get("status")=="deferred-review",
            "eyeOccludedUnaccepted":eye.get("visibility") in {"occluded","not-visible"}
                and eye.get("status")!="accepted"}
    if paired:
        from .d14_swapped_crops import trace_scope,scene_scope
        result["swapTrace"]={"original":source["sha256"],"scene":scene_scope(output,budget),
            **{label:trace_scope(output,members[index],label,native,budget) for label,(index,_) in matched.items()}}
    if "canonicalFamilyTrace" in binding:
        from .d14_family_observation import observe_families
        result["familyTrace"]=observe_families(native,binding,annotation,output,members,matched,budget)
    if "candidateReplay" in binding:
        from .d14_candidate_replay import observe_candidates
        result["candidateReplay"]=observe_candidates(native,records,binding,annotation,output,members,matched,budget)
        if "groupedFit" in binding:
            from .d14_grouped_fit_observation import observe
            if output.get("identityBandProducer")!=annotation["groupedFitPolicy"]["producer"]:
                fail("D14 grouped fit must be independently assessed against the actual ordinary E08 mechanism")
            result["candidateReplay"]["groupedFit"]=observe(native,binding,annotation["groupedFitPolicy"],budget)
    return result
