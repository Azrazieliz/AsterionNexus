"""Normal D08 exact K01 conversational geometry and independent history qualification."""
from copy import deepcopy
from dataclasses import replace
from fractions import Fraction
from math import isfinite
import time

from .checkpoint19_worked_fixtures import compile_worked_fixture
from .checkpoint19_wp04_scenarios import bind_worked_request
from .conformance import NativeIndependentInstrument
from .contracts import OwnedFault
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint

SCHEMA="asterion.wp04.d08-canonical-qualification/1"
OUTPUT="wp04-worked-observation"
ROOT="/conventional/"+OUTPUT
WORKED={"canonical_edit":"orientation","mesh_chart":"held_out_geometry","independent_clinical_path":"independent_plates",
        "clothed_occlusion":"correspondence","mirror_rejection":"orientation","atomic_publication":"provenance",
        "retained_history":"provenance"}
METRICS={key:"G02/D08/"+key for key in dict.fromkeys(WORKED.values())}
EQUATIONS=("D08/clinical_anchor_pixels","D08/corrected_chart_and_barycentric")
ROLES=("feature","attachment","mesh","clinical","clothed","profile")
_KIND={role:"relations" if role=="attachment" else "objects" for role in ROLES}
_ORDER={role:i for i,role in enumerate(ROLES)}


def _fail(detail):
    raise OwnedFault("incomplete_worked_fixture","D08 canonical Character: "+detail)


def _sha(value):
    return isinstance(value,str) and len(value)==64 and all(char in "0123456789abcdef" for char in value)


def _ref(step,pointer):
    return {"observedStep":step,"pointer":pointer}


def _query_stage(prefix,role):
    index=_ORDER[role]
    return prefix+":"+str(index) if index<len(ROLES)-1 else prefix


def validate_d08_binding(binding):
    if (not isinstance(binding,dict) or set(binding)!={"sources","guard"} or not isinstance(binding["sources"],dict)
            or set(binding["sources"])!=set(ROLES) or len(set(binding["sources"].values()))!=len(ROLES)
            or any(not isinstance(identity,str) or len(identity)!=73 for identity in binding["sources"].values())):
        _fail("need exact six independently enrolled original semantic records")
    guard=binding["guard"]
    if (not isinstance(guard,dict) or set(guard)!={"id","pointer","expected","replacement"}
            or guard["id"]!=binding["sources"]["profile"] or guard["expected"]!=.20 or guard["replacement"]!=.32
            or not isinstance(guard["pointer"],str) or not guard["pointer"].startswith("/payload/data/character/")):
        _fail("the intended canonical chart edit must bind .20 → .32 on this exact Character")


CLINICAL_READ="character.surface.read-retained-reconstructed-semantics"
CLINICAL_HELDOUT="d08-read-clinical-heldout"
CLINICAL_OUTPUT="d08-learned-clinical-png"
CLINICAL_DRAW="d08-draw-clinical"
CLINICAL_ARTIFACT="/result/artifacts/0"
_CLINICAL_PIN={"namespace","revision","signedManifestChunk","closureDigest"}


def validate_d08_clinical(clinical, original_scope=None):
    core={"original","artwork","selection","clip","instruction","seed"}
    if not isinstance(clinical,dict) or set(clinical) not in (core,core|{"heldout"}):
        _fail("joined clinical artwork requires exact Character and E01 admissions and no drawing input")
    original,artwork,selection,clip=(clinical[key] for key in ("original","artwork","selection","clip"))
    for pin,extra in ((original,{"mechanism","lease"}),(artwork,{"operation","decoderMechanism"})):
        if (not isinstance(pin,dict) or set(pin)!=_CLINICAL_PIN|extra
                or any(not isinstance(value,str) or not value for value in pin.values())
                or not all(_sha(pin[key]) for key in _CLINICAL_PIN-{"namespace"})):
            _fail("joined artwork must bind both immutable independently signed closures")
    if (original["namespace"]==artwork["namespace"]
            or not original["mechanism"].startswith(original["namespace"]+":")
            or not artwork["decoderMechanism"].startswith(artwork["namespace"]+":")
            or not artwork["operation"].startswith("produce/drawing/")
            or not artwork["operation"].removeprefix("produce/drawing/")
            or (original_scope is not None and {key:original[key] for key in _CLINICAL_PIN}!=original_scope)):
        _fail("joined artwork must reopen the same original K01 and the separate learned E01 production closure")
    if (not isinstance(clip,dict) or set(clip)!={"method","namespace","revision","manifestChunk","policy"}
            or clip["method"]!="clipAttach" or clip["manifestChunk"]!=original["signedManifestChunk"]
            or any(clip[key]!=original[key] for key in ("namespace","revision"))
            or not isinstance(clip["policy"],dict) or clip["policy"].get("activeLease")!=original["lease"]):
        _fail("joined artwork requires actual owner-issued read-only Character cooperation")
    selection_fields={"schema","semanticDigest","character","features"}
    if (not isinstance(selection,dict) or set(selection) not in (selection_fields,selection_fields|{"purpose"})
            or selection["schema"]!="asterion.native-clinical-morphology-selection/1"
            or not _sha(selection["semanticDigest"])):
        _fail("joined artwork requires an exact clinical morphology selection")
    character,features=selection["character"],selection["features"]
    if (not isinstance(character,dict)
            or set(character)!={"characterForm","registeredPoseSha256","bareConfigurationSha256","frame"}
            or not all(isinstance(value,str) and value for value in character.values())
            or not all(_sha(character[key]) for key in ("registeredPoseSha256","bareConfigurationSha256"))
            or not isinstance(features,list) or not 2<=len(features)<=8
            or any(not isinstance(feature,str) or not feature for feature in features) or len(set(features))!=len(features)
            or not isinstance(clinical["instruction"],str) or not clinical["instruction"].strip()
            or type(clinical["seed"]) is not int or not -(1<<63)<=clinical["seed"]<(1<<63)):
        _fail("joined artwork requires independently selected intrinsic form, pose, frame, landmarks and fixed production input")
    if "heldout" in clinical:
        _validate_d08_heldout(clinical["heldout"],features)


def _dyadic(value,limit):
    if (type(value) not in (int,float) or abs(value)>limit
            or (type(value) is float and not isfinite(value))):
        _fail("clinical held-out measurements require finite, bounded coordinates")
    return Fraction(value)


def _validate_d08_heldout(heldout,fit_features):
    core={"affinePixels","landmarks","marginPixels"}
    if (not isinstance(heldout,dict) or set(heldout) not in (core,core|{"neutralComparisons"})
            or not isinstance(heldout["affinePixels"],list) or len(heldout["affinePixels"])!=2
            or any(not isinstance(row,list) or len(row)!=4 for row in heldout["affinePixels"])
            or not isinstance(heldout["landmarks"],list) or not 2<=len(heldout["landmarks"])<=8):
        _fail("held-out clinical truth requires an independently calibrated 3D-to-canvas map and distinct feature witnesses")
    a,b=([_dyadic(value,1_000_000) for value in row] for row in heldout["affinePixels"])
    if (not any(a[i]*b[j]!=a[j]*b[i] for i,j in ((0,1),(0,2),(1,2)))
            or not 0<=_dyadic(heldout["marginPixels"],3)<=3):
        _fail("clinical held-out view must be nondegenerate with a bounded independent pixel margin")
    seen=set(fit_features)
    for row in heldout["landmarks"]:
        if (not isinstance(row,dict) or set(row)!={"feature","commandIndex","opaqueRGBA"}
                or not isinstance(row["feature"],str) or not row["feature"] or row["feature"] in seen
                or type(row["commandIndex"]) is not int or not 0<=row["commandIndex"]<=1023
                or not isinstance(row["opaqueRGBA"],list) or len(row["opaqueRGBA"])!=4
                or any(type(code) is not int or not 0<=code<=255 for code in row["opaqueRGBA"])
                or row["opaqueRGBA"][3]!=255):
            _fail("held-out clinical landmark needs an unconditioned feature and its own editable/raster witness")
        seen.add(row["feature"])
    if "neutralComparisons" in heldout:
        _validate_d08_neutral_comparisons(heldout["neutralComparisons"],seen-set(fit_features))


def _validate_d08_neutral_comparisons(neutral,features):
    # The independent fixture chooses explicitly named identity-specific
    # neutral pose and face relationships, never a generic visual label.
    if not isinstance(neutral,dict) or set(neutral)!={"stance","expression"}:
        _fail("neutral clinical evidence must cover independently enrolled stance and expression separately")
    prior=set()
    for role,rows in neutral.items():
        if not isinstance(rows,list) or not 1<=len(rows)<=4:
            _fail("neutral clinical evidence requires bounded concrete directed landmark relationships")
        current=set()
        seen=set()
        for row in rows:
            if (not isinstance(row,dict) or set(row)!={"from","to","axis","interval"}
                    or not isinstance(row["from"],str) or not isinstance(row["to"],str)
                    or row["from"] not in features or row["to"] not in features or row["from"]==row["to"]
                    or row["axis"] not in ("horizontal","vertical")
                    or not isinstance(row["interval"],list) or len(row["interval"])!=2):
                _fail("neutral pose/expression can measure only distinct actual held-out clinical features")
            key=(frozenset((row["from"],row["to"])),row["axis"])
            if key in seen:
                _fail("a repeated or reversed neutral feature relation cannot add independent scope")
            seen.add(key)
            current.update((row["from"],row["to"]))
            lo,hi=(_dyadic(value,1) for value in row["interval"])
            if not -1<=lo<=hi<=1 or hi-lo>Fraction(1,16):
                _fail("a neutral relationship must constrain a directed normalized displacement, not the whole canvas")
        if current&prior:
            _fail("the same held-out landmarks cannot prove both bodily stance and facial expression")
        prior.update(current)


def _d08_clinical_original_read(selection,features):
    return {"method":"nativeInvoke","operation":CLINICAL_READ,
            "inputs":{"request":{"mode":"clinical-morphology","features":deepcopy(features),**{
                key:deepcopy(selection[key]) for key in ("purpose","semanticDigest","character") if key in selection}}}}


def d08_clinical_steps(clinical):
    """The E01 sees its admitted K01 clip, never the independent K01 result or a pre-existing plate."""
    validate_d08_clinical(clinical)
    selection,artwork=clinical["selection"],clinical["artwork"]
    attach="d08-attach-clinical-character"
    steps=[
        {"id":"d08-reopen-clinical-original","kind":"reopen","file":"original"},
        {"id":"d08-read-clinical-original","kind":"request","file":"original",
         "request":_d08_clinical_original_read(selection,selection["features"])},
        {"id":attach,"kind":"request","file":"artwork","request":deepcopy(clinical["clip"])},
        {"id":CLINICAL_DRAW,"kind":"request","file":"artwork",
         "request":{"method":"nativeInvoke","operation":artwork["operation"],
                    "inputs":{"revision":artwork["revision"],"instruction":clinical["instruction"],
                        "seed":clinical["seed"],"deterministic":True,"clinicalMorphology":deepcopy(selection),
                        "clinicalMorphologySource":{"operation":CLINICAL_READ,**{
                            key:_ref(attach,"/"+key) for key in ("namespace","revision","lease","lease_epoch","generation")}}}}}]
    # The observer reads disjoint K01 features only after the actual E01
    # producer has completed. No calibration, reference colour or held-out
    # row ever enters its instruction builder or the decoder input record.
    if "heldout" in clinical:
        steps.append({"id":CLINICAL_HELDOUT,"kind":"request","file":"original",
                      "request":_d08_clinical_original_read(selection,[r["feature"] for r in clinical["heldout"]["landmarks"]])})
    return steps


def _assert(actual,relation,*,truth=None,literal=None):
    return {"actual":actual,"relation":relation,**({"truth":truth} if truth is not None else {"literal":literal})}


def _metric(observable,checks,policy,max_input_bytes):
    identity=METRICS[observable]
    descriptor={"operation":"evaluation.measure/"+identity,"export_policy":deepcopy(policy),"max_input_bytes":max_input_bytes,
        "specification":{"schema":"asterion.independent-measurement/1","metric":identity,"measure":"assertions","kind":"exact",
            "actual":ROOT,"truth":"/wp04D08Enrollment","maximumElements":4096,"maximumChecks":len(checks),"maximumLoss":0,
            "checks":checks,"observationScope":"D08 exact original K01 and actual all-or-none three-media canonical revision"}}
    compile_instrument(descriptor)
    return descriptor


def build_d08_request(*,sources,scope,owner_command,locale,guard,mirror,media,equation_tolerances,
                       export_policy,max_input_bytes,clinical=None,clinical_reader=None):
    binding={"sources":sources,"guard":guard}
    validate_d08_binding(binding)
    if (not isinstance(scope,dict) or set(scope)!={"namespace","revision","signedManifestChunk","closureDigest"}
            or not isinstance(scope["namespace"],str) or not all(_sha(scope[key]) for key in ("revision","signedManifestChunk","closureDigest"))
            or any(not identity.startswith(scope["namespace"]+":") for identity in sources.values())
            or not isinstance(owner_command,str) or not owner_command.strip() or not isinstance(locale,str) or not locale.strip()):
        _fail("the actual native resolver and independent original scope must be frozen")
    if not isinstance(mirror,dict) or set(mirror)!={"patch","error","sidePointer"} or mirror["error"] in {
            "E_RESOURCE_EXHAUSTED","E_CANCELLED","E_PERMISSION","E_UNAVAILABLE","E_CONFLICT","E_AUTHORITY"}:
        _fail("the adverse wrong-side fixture must exercise actual native shape validation, not generic access or compare failure")
    bad=mirror["patch"]
    if (not isinstance(bad,dict) or bad.get("namespace")!=scope["namespace"] or bad.get("expected_revision")!=scope["revision"]
            or not isinstance(bad.get("targets"),list) or len(bad["targets"])!=2):
        _fail("adverse fixture must be the same actual chart edit plus a single wrong-side change")
    changes={(change["id"],change["pointer"]):change for change in bad["targets"]}
    edit=changes.get((guard["id"],guard["pointer"]),{})
    side=changes.get((guard["id"],mirror["sidePointer"]),{})
    if (any(edit.get(key)!=guard[key] for key in guard) or side.get("expected")!="left" or side.get("replacement")!="right"
            or any(change.get("kind")!="objects" or change.get("authority")!=scope["namespace"] for change in bad["targets"])):
        _fail("only the wrong anatomical side may distinguish this negative restoration fixture")
    def query(role,revision=None):
        return {"request":{"method":"nativeQuery","operation":"get","kind":_KIND[role],"id":sources[role],"limit":1,
                           **({"revision":revision} if revision is not None else {})}}
    before=_query_stage("before","feature")
    stage=lambda method,**fields:[{"request":{"method":method,**fields}}]
    bad=deepcopy(bad)
    bad["expected_revision"]=_ref("before","/revision")
    stages={"before":[query(role) for role in ROLES],"after":[query(role,_ref("commit","/revision")) for role in ROLES],
            "mirror":[{"request":{"method":"nativeStagePatch","patch":bad},"expectedError":mirror["error"]}],
            "resolve":stage("conversationResolve",utterance=owner_command,context={"locale":locale},
                selection={"object":_ref(before,"/records/0/id"),"namespace":_ref(before,"/namespace"),"revision":_ref(before,"/revision")}),
            "stage":stage("nativeStagePatch",patch=_ref("resolve","/patch")),
            "commit":stage("nativeCommitPatch",patchId=_ref("stage","/patchId"),publicationGrant=True),
            "history":stage("history",limit=4)}
    if clinical is not None:
        validate_d08_clinical(clinical,scope)
    if (clinical is None)!=(clinical_reader is None):
        _fail("joined learned drawing must include the independent conventional reader")
    request=bind_worked_request("D08",stages=stages,
        exports={} if clinical is None else {CLINICAL_OUTPUT:{"pointer":CLINICAL_ARTIFACT,"kind":"inline-codec"}},
        readers={} if clinical is None else {CLINICAL_OUTPUT:clinical_reader},
        d08_enrollment=binding,d08_clinical=clinical)
    request["wp04Qualification"]=SCHEMA
    checks={
        "held_out_geometry":[_assert("/actualCrossMediaEdit/actualAttachmentWeights/1","greater-or-equal",literal=.54),
                             _assert("/actualCrossMediaEdit/actualAttachmentWeights/1","less-or-equal",literal=.56)],
        "independent_plates":[_assert("/actualCrossMediaEdit/actualClinicalAnchorPixels/1","greater-or-equal",literal=117.4),
                              _assert("/actualCrossMediaEdit/actualClinicalAnchorPixels/1","less-or-equal",literal=121.)],
        "correspondence":[_assert("/actualCrossMediaEdit/actualClothedMediaUnchanged","equal",literal=True),
                          _assert("/actualCrossMediaEdit/actualOcclusionFeature","equal",truth="/sources/feature"),
                          {"actual":"/actualCrossMediaEdit/actualOccludedPoint","relation":"different",
                           "otherActual":"/actualCrossMediaEdit/priorOccludedPoint"}],
        "orientation":[_assert("/actualAdverseRejection","equal",truth="/mirrorRejection"),
                       _assert("/actualCrossMediaEdit/actualSideAfter","equal",literal="left"),
                       _assert("/actualResolvedEditField","equal",truth="/guard/pointer")],
        "provenance":[_assert("/originalClosureRetainedBeforePublication","equal",literal=True),
                      _assert("/actualHistoricalQueryUnchanged","equal",literal=True),
                      _assert("/actualSignedRevisions/before","equal",truth="/scope"),
                      _assert("/actualSignedRevisions/after/revision","different",truth="/scope/revision")]}
    if clinical is not None:
        checks["provenance"].extend((
            _assert("/actualLearnedClinicalArtwork/selectedMorphologyDigest","equal",truth="/learnedClinical/selection/semanticDigest"),
            _assert("/actualLearnedClinicalArtwork/actualDecoderBinding/revision","equal",truth="/learnedClinical/artwork/revision"),
            _assert("/actualLearnedClinicalArtwork/actualDecoderBinding/mechanism","equal",truth="/learnedClinical/artwork/decoderMechanism")))
    if clinical is not None and "heldout" in clinical:
        checks["correspondence"].append(_assert(
            "/actualLearnedClinicalArtwork/actualHeldOutAnatomy/observedScopedCorrespondence","equal",literal=True))
    if clinical is not None and "neutralComparisons" in clinical.get("heldout",{}):
        checks["orientation"].append(_assert(
            "/actualLearnedClinicalArtwork/actualHeldOutAnatomy/actualNeutralRelations/observedScopedNeutralRelations",
            "equal",literal=True))
    measures=[_metric(key,rows,export_policy,max_input_bytes) for key,rows in checks.items()]
    equations=compile_worked_fixture("D08",selectors={"corrected_chart_and_barycentric":ROOT+"/corrected_chart_and_barycentric",
        "clinical_anchor_pixels":ROOT+"/clinical_anchor_pixels"},tolerances=equation_tolerances,export_policy=export_policy,
        max_input_bytes=max_input_bytes,maximum_elements=64,maximum_checks=2)
    return {"schema":SCHEMA,"request":request,"truth":{"wp04CharacterMedia":deepcopy(media),
            "wp04D08Enrollment":{**deepcopy(binding),"scope":deepcopy(scope),"mirrorRejection":mirror["error"],
                                 "sidePointer":mirror["sidePointer"],
                                 **({"learnedClinical":deepcopy(clinical)} if clinical is not None else {})},
            **({"wp04D08LearnedClinical":deepcopy(clinical)} if clinical is not None else {}),
            **equations["protectedTruth"]},
            "independent_measurements":[*measures,*equations["independent_measurements"]]}


def admit_d08_host(files,paths,fixed):
    """Make normal mutation available only on the private same-revision copy."""
    import os
    target,original=files.get("character"),files.get("original")
    if (target is None or original is None or "original" not in fixed or "character" in fixed
            or target.profile!="K01" or original.profile!="K01" or target.namespace!=original.namespace
            or target.revision!=original.revision or original.allowed_effects or original.writable_root is not None
            or original.options.get("edit") or target.allowed_effects!=frozenset({"nativeStagePatch","nativeCommitPatch"})
            or target.writable_root is None or os.path.samefile(paths["character"],paths["original"])):
        _fail("ordinary D08 native canonical edit must use a distinct writable copy of the exact read-only original")
    if "artwork" in fixed:
        artwork=files.get("artwork")
        if (artwork is None or artwork.profile!="E01" or artwork.namespace==original.namespace
                or artwork.writable_root is not None or artwork.allowed_effects or artwork.options.get("edit")
                or os.path.samefile(paths["artwork"],paths["original"])
                or os.path.samefile(paths["artwork"],paths["character"])):
            _fail("joined D08 must use a distinct immutable E01 computation closure, not a mutable Character or artwork copy")


def guard_d08_resolved(steps,guard,namespace,revision,budget):
    from .wp04_d29_equipment_edit import admit_resolved_patch
    resolved=steps["resolve"]["result"]
    observed=steps[_query_stage("before","feature")]["result"]["records"][0]
    if (resolved.get("state")!="awaiting-authorization" or resolved.get("revision")!=revision
            or not isinstance(resolved.get("resolution"),str) or not resolved["resolution"]
            or resolved.get("record",{}).get("context",{}).get("selection",{}).get("object")!=observed.get("id")):
        _fail("ordinary signed K01 resolver must ground the actual requested edit in the selected original feature")
    admit_resolved_patch({"method":"conversationCommit","resolution":resolved["resolution"],"patch":resolved.get("patch")},
                         [guard],namespace,revision,budget)
    return {"actualResolvedScopedField":guard["pointer"],"actualResolvedTarget":guard["id"],"resolution":resolved["resolution"]}


def _query_record(native,stage,role,identity,revision):
    trial=native["steps"][_query_stage(stage,role)]
    result=trial["result"]
    records=result.get("records")
    if (trial["observation"].get("operation")!="nativeQuery" or result.get("complete") is not True
            or result.get("revision")!=revision or not isinstance(records,list) or len(records)!=1 or records[0].get("id")!=identity):
        _fail("one of the actual signed Character semantic observations reopened an unrelated scope")
    return records[0]


def read_d08_publication(path,file,revisions,sources,budget,read_bytes,deadline):
    """Trust-verify both independently selectable revisions of the same copy."""
    from .collection import _project
    from .independent_package import Allocation, IndependentPackageReader, Limits
    from .ownership import MemoryOwner

    if (not isinstance(sources,dict) or set(sources)!=set(ROLES) or len(set(sources.values()))!=len(ROLES)
            or not isinstance(revisions,tuple) or len(revisions)!=2 or revisions[0]==revisions[1]):
        _fail("signed history requires the actual two immutable K01 revisions and exact semantic objects")
    remaining=read_bytes
    observed={}
    with MemoryOwner(budget) as retained:
        for index,rev in enumerate(revisions):
            if time.monotonic()>=deadline or remaining<=0:
                raise OwnedFault("resource_exhausted","D08 independent historical read exceeded the original aggregate grant")
            with path.open("rb") as stream, IndependentPackageReader(stream,budget,revision=rev,
                    trusted_keys=file.options["trustedKeys"],revoked_keys=file.options.get("revokedKeys",()),
                    minimum_epoch=file.options.get("minimumEpochs",{}),
                    limits=Limits(read_bytes=remaining,closure_bytes=remaining)) as reader:
                report=reader.report()
                if (report["authority"]!="authorized-for-observation" or report["profile"]!="K01"
                        or report["namespace"]!=file.namespace or report["revision"]!=rev):
                    _fail("independent version reader lost actual Character authority")
                closure=reader.closure(include_replay=True)
                if closure["complete"] is not True:
                    _fail("both historical standalone canonical closures must remain materialized")
                edition=observed["before" if index==0 else "after"]={
                    "pin":{key:report[key] for key in ("namespace","revision","signedManifestChunk")}
                         |{"closureDigest":closure["closureDigest"]},
                    "parents":[parent.hex() for parent in reader.selected.info["parents"]],"actualRecordDigests":{}}
                for role in ROLES:
                    if time.monotonic()>=deadline:
                        raise OwnedFault("resource_exhausted","D08 independent signed transform replay exceeded its wall grant")
                    with reader.semantic_record(_KIND[role],sources[role]) as record, Allocation(budget) as allocation:
                        if record is None:
                            _fail("replayed edition is missing an actual required original/reconciled object")
                        # Native query is proven against the signed semantic
                        # payload, not a second copy of the producer reply.
                        value=_project(record.field("payload"),budget,allocation)
                        edition["actualRecordDigests"][role]=observed_fingerprint(value,budget)
                remaining-=reader.read_bytes
                reader.unchanged_source()
                retained.claim(observed)
    return observed


def _observe_occluded_projection(query,enrolled,media,media_truth,budget):
    """Reproject from signed K01 data, not the producer's own covered point."""
    from math import floor,ceil
    from .native_experiments import exact_pointer
    roles=enrolled["sources"]
    models=[]
    coordinates=[]
    for edition in ("before","after"):
        rows=query[edition]["records"]
        profile=exact_pointer(rows[_ORDER["profile"]],"/payload/data/character")
        bank=exact_pointer(profile,"/nativeStudies/models")
        if not isinstance(bank,dict):
            _fail("actual signed original clothed study model is absent")
        budget.charge(work=64*len(bank)+64)
        selected=None
        for item in bank.values():
            if (isinstance(item,dict) and item.get("kind")=="occluded-native-illustration"
                    and item.get("representation")==roles["clothed"] and item.get("feature")==roles["feature"]):
                if selected is not None:
                    _fail("ambiguous signed clothed mapping for the edited feature")
                selected=item
        if selected is None:
            _fail("occluded correspondence is not enrolled on this exact signed study")
        models.append(selected)
        coordinates.append(exact_pointer(profile,selected["projection"]["sourcePath"]))
    model=models[0]
    projection=model["projection"]
    cloth=rows[_ORDER["clothed"]]["payload"]
    occlusion=cloth.get("studyOcclusion",{})
    proof=occlusion.get("proof",{})
    if (observed_fingerprint(model,budget)!=observed_fingerprint(models[1],budget)
            or projection.get("kind")!="scoped-affine-scalar"
            or "/payload/data/character"+projection["sourcePath"]!=enrolled["guard"]["pointer"]
            or model.get("frame")!=cloth.get("frame") or model.get("units")!="px"
            or occlusion.get("feature")!=roles["feature"] or occlusion.get("visibility")!="occluded"
            or occlusion!=exact_pointer(query["after"],media_truth["pointers"]["occlusion"])
            or proof.get("projectedNativePoint")!=media["actualOccludedPoint"]
            or any(proof.get(k)!=model[k] for k in ("foreground","underlying"))):
        _fail("published occlusion must use the unchanged signed projection, anatomical edit and ordered garment paths")
    old,u=coordinates
    uncertainty=exact_pointer(profile,projection["uncertaintyPath"])
    margin=model["minimumPixelMargin"]
    if (old!=enrolled["guard"]["expected"] or u!=enrolled["guard"]["replacement"]
            or type(uncertainty) not in (int,float) or abs(uncertainty-.03)>media_truth["tolerance"]
            or type(margin) not in (int,float) or not 1<=margin<=min(cloth["width"],cloth["height"])):
        _fail("signed occlusion projection lacks the actual corrected coordinate, uncertainty or pixel margin")
    before=[]
    for i,(s,o) in enumerate(zip(projection["scale"],projection["offset"],strict=True)):
        budget.charge(work=256)
        observed=proof["projectedNativePoint"][i]
        low,high=proof["outwardNativeFootprint"][i]
        before.append(o+s*old)
        centre=Fraction(o)+Fraction(s)*Fraction(u)
        radius=abs(Fraction(s))*Fraction(uncertainty)+Fraction(margin)
        if (observed!=o+s*u or Fraction(low)>centre-radius or Fraction(high)<centre+radius
                or proof["coveredNativePixelPatch"][i]!=[floor(low),ceil(high)]):
            _fail("actual garment coverage does not enclose the corrected projected chart interval")
    if len(before)!=2 or before==proof["projectedNativePoint"]:
        _fail("the signed occluded correspondence never moved away from the old anchor")
    return before


def observe_d08_enrollment(native,media_truth,enrolled,budget):
    from .checkpoint19_wp04_scenarios import _d08_observe_media

    validate_d08_binding({"sources":enrolled["sources"],"guard":enrolled["guard"]})
    scope=enrolled["scope"]
    steps=native["steps"]
    old=steps["prior-closure"]["result"]
    bad=steps["mirror"]
    staged=steps["stage"]["result"]
    before_commit=steps["staged-closure"]["result"]
    before_stage=steps["after-mirror-closure"]["result"]
    edit=steps["d08-authorized-resolver"]["result"]
    new=steps["published-closure"]["result"]
    commit=steps["commit"]
    dismissed=bad["result"].get("actualError")
    if (any(old.get(key)!=scope[key] for key in scope)
            or native["receiversBefore"]!=native["receiversAfter"]
            or any(native["receiversBefore"]["original"].get(key)!=scope[key]
                   for key in ("namespace","revision","signedManifestChunk"))
            or any(steps["d08-private-authority"]["result"].get(key)!=scope[key]
                   for key in ("namespace","revision","signedManifestChunk"))
            or dismissed!=enrolled["mirrorRejection"] or bad["observation"].get("actualNativeDispatch") is not True
            or not any(tag in bad["result"].get("message","").casefold() for tag in
                       ("mirror","marking-side","occluded-study","dependent-native-reconstruction"))
            or old!=before_commit or old!=before_stage
            or staged.get("status")!="staged" or staged.get("published") is not False
            or not isinstance(staged.get("patchId"),str) or staged["patchId"]!=commit["result"].get("patchId")
            or commit["observation"].get("previousRevision")!=old["revision"]
            or commit["observation"].get("publishedRevision")!=new["revision"]
            or steps["reopened"]["result"].get("revision")!=new["revision"] or new["revision"]==old["revision"]):
        _fail("real staging, wrong-side rejection or atomic native publication did not preserve the authentic prior head")
    query={}
    history=steps["d08-signed-history"]["result"]
    for stage,actual in (("before",old),("after",new)):
        edition=history[stage]
        if any(edition["pin"].get(key)!=actual[key] for key in scope):
            _fail("the independent signed reader and actual reopened native head do not match")
        observed=[]
        for role in ROLES:
            row=_query_record(native,stage,role,enrolled["sources"][role],actual["revision"])
            if observed_fingerprint(row["payload"],budget)!=edition["actualRecordDigests"].get(role):
                _fail("real post-publication or historical signed record differs from actual native media/query output")
            observed.append(row)
        query[stage]={"records":observed}
    if (history["after"]["parents"]!=[old["revision"]]
            or steps["d08-signed-history"]["observation"].get("operation")!="independent_signed_character_history"
            or not any(row.get("revision")==new["revision"] and row.get("parents")==[old["revision"]]
                       for row in steps["history"]["result"]["revisions"])
            or query["before"]["records"][_ORDER["mesh"]]!=query["after"]["records"][_ORDER["mesh"]]):
        _fail("new signed canonical edit did not retain the old operative Character and unchanged owned body")
    media=_d08_observe_media(query["before"],query["after"],media_truth,budget)
    media["priorOccludedPoint"]=_observe_occluded_projection(query,enrolled,media,media_truth,budget)
    coordinate=media["actualChartCoordinates"][1]
    return {"canonicalRevisionBefore":old["revision"],"canonicalRevisionAfter":new["revision"],
            "originalClosureRetainedBeforePublication":True,"actualHistoricalQueryUnchanged":True,
            "actualCrossMediaEdit":media,"actualAdverseRejection":dismissed,"actualResolvedEditField":edit["actualResolvedScopedField"],
            "actualSignedRevisions":{key:value["pin"] for key,value in history.items()},
            "corrected_chart_and_barycentric":[coordinate,media["actualAttachmentWeights"][1]],
            "clinical_anchor_pixels":media["actualClinicalAnchorPixels"][1:]}


def observe_d08_conditioned_clinical_artwork(construction, k01_reply, scope, budget):
    """Read actual E01 construction and independently reopened K01 result.
    
    This compact check qualifies source linkage only. A case must still
    dispatch the real producer, reopen its independent PNG/native path, and
    compare anatomy separately with held-out clinical observations.
    """
    required={"artworkNamespace","artworkRevision","decoderMechanism","characterNamespace",
              "characterRevision","characterMechanism","semanticDigest"}
    if (not isinstance(scope,dict) or set(scope)!=required
            or not all(isinstance(scope[k],str) and scope[k] for k in required)
            or not all(_sha(scope[k]) for k in ("artworkRevision","characterRevision","semanticDigest"))
            or scope["artworkNamespace"]==scope["characterNamespace"] or not isinstance(construction,dict)
            or not isinstance(k01_reply,dict)):
        _fail("clinical source linkage needs distinct admitted artwork and Character pins")
    if any(k01_reply.get(key)!=scope[pin] for key,pin in
            (("namespace","characterNamespace"),("revision","characterRevision"),("mechanism","characterMechanism"))):
        _fail("the independent clinical morphology reader escaped the exact original K01 pins")
    result=k01_reply.get("result")
    if (not isinstance(result,dict) or result.get("state")!="retained-original-bound-correspondence"
            or result.get("nativeGeometry") is not None or result.get("receiverTrainingRequired") is not False
            or result.get("canonicalMutation") is not False or not isinstance(result.get("source"),dict)
            or result["source"].get("digest")!=scope["semanticDigest"]
            or not isinstance(result.get("matches"),list) or len(result["matches"])!=1):
        _fail("the original K01 reader did not return one actual compact clinical morphology")
    morphology=result["matches"][0]
    evidence=construction.get("clinicalMorphologyEvidence")
    binding=construction.get("clinicalDecoderBinding")
    encoded=construction.get("sourceNativeConstruction")
    if (not isinstance(morphology,dict) or morphology.get("schema")!="asterion.native-clinical-morphology-conditioning/1"
            or morphology.get("units")!="m" or morphology.get("semanticDigest")!=scope["semanticDigest"]
            or morphology.get("independentSourcePixelsIncluded") is not False
            or morphology.get("exactLandmarkPointAsserted") is not False or not isinstance(evidence,dict)
            or evidence.get("actualMorphology")!=morphology or evidence.get("independentlyOriginatedArtworkVerified") is not False
            or not isinstance(binding,dict) or any(binding.get(key)!=scope[pin] for key,pin in
                (("namespace","artworkNamespace"),("revision","artworkRevision"),("mechanism","decoderMechanism")))
            or not all(_sha(binding.get(k)) for k in ("encodedInputDigest","decoderReceiptDigest","proposalsDigest"))
            or binding.get("independentArtworkAcceptance")!="pending" or not isinstance(encoded,dict)
            or encoded.get("projection")!="owned-typed-fields/1" or not isinstance(encoded.get("nativeConstruction"),dict)
            or not isinstance(encoded.get("fields"),list)):
        _fail("actual E01 learned-decoder binding or original clinical morphology does not match the read-only witness")
    landmarks=morphology.get("landmarks")
    if (not isinstance(landmarks,list) or not 2<=len(landmarks)<=8 or not isinstance(morphology.get("frame"),str)
            or any(not isinstance(landmark,dict) or not isinstance(landmark.get("feature"),str)
                or not isinstance(landmark.get("triangleMetres"),list) or len(landmark["triangleMetres"])!=3
                or not isinstance(landmark.get("barycentricEnclosure"),list) or len(landmark["barycentricEnclosure"])!=3
                for landmark in landmarks)):
        _fail("incomplete exact clinical triangle or uncertainty topology")
    conditioned={"units":"m","frame":morphology["frame"],"landmarks":[
        {"feature":landmark["feature"],"triangleMetres":{"units":"m","coordinates":landmark["triangleMetres"]},
         "barycentricEnclosure":{"units":"1","bounds":landmark["barycentricEnclosure"]}} for landmark in landmarks]}
    if encoded["nativeConstruction"].get("clinicalMorphology")!=conditioned or evidence.get("conditioning")!=conditioned:
        _fail("the acquired drawing retained different clinical inputs than the independent K01 result")
    indexed={}
    for row in encoded["fields"]:
        budget.charge(work=1)
        if isinstance(row,dict) and isinstance(row.get("path"),list) and row["path"][:1]==["clinicalMorphology"]:
            if any(type(part) not in (str,int) for part in row["path"]):
                _fail("malformed typed clinical projection path")
            key=tuple(row["path"])
            if key in indexed:
                _fail("duplicate native clinical conditioning field")
            indexed[key]=row
    for i,landmark in enumerate(conditioned["landmarks"]):
        budget.charge(work=24)
        for field,key,width,unit in (("triangleMetres","coordinates",3,"m"),("barycentricEnclosure","bounds",2,"1")):
            for j,axis in enumerate(landmark[field][key]):
                if not isinstance(axis,list) or len(axis)!=width:
                    _fail("clinical triangle or uncertainty vector has a different shape")
                for k,expected in enumerate(axis):
                    row=indexed.get(("clinicalMorphology","landmarks",i,field,key,j,k),{})
                    if row.get("kind") not in {"number","integer"} or row.get("value")!=expected or row.get("unit")!=unit or row.get("frame")!=conditioned["frame"]:
                        _fail("actual compact morphology value did not reach the native construction field projection")
    return {"selectedMorphologyDigest":scope["semanticDigest"],"actualDecoderBinding":deepcopy(binding),
            "typedMorphologyLandmarks":len(conditioned["landmarks"]),"independentArtisticAcceptance":"pending"}


def _observe_d08_clinical_canvas(construction, envelope, frame, budget):
    """Measure the real independent still, not content descriptions or hidden RGB."""
    native=construction.get("native") if isinstance(construction,dict) else None
    if not isinstance(native,dict) or not isinstance(frame,dict):
        _fail("clinical readback requires actual native editable and independently decoded canvases")
    width,height=(frame.get(key) for key in ("width","height"))
    rgba=frame.get("rgba")
    if (type(width) is not int or type(height) is not int or width<=0 or height<=0
            or any(container.get("width")!=width or container.get("height")!=height for container in (native,envelope))
            or envelope.get("plays") is not None or not isinstance(rgba,bytes) or len(rgba)!=4*width*height
            or not _sha(frame.get("rgbaSha256"))):
        _fail("clinical PNG header, presented samples and retained native candidate must share one exact canvas")
    # Count visible samples and compare associated-alpha codes, so different
    # hidden RGB under fully transparent pixels cannot certify a visible result.
    budget.charge(work=width*height)
    visible=0
    nonconstant=False
    a0=rgba[3]
    r0,g0,b0=(rgba[channel]*a0 for channel in range(3))
    for offset in range(0,len(rgba),4):
        alpha=rgba[offset+3]
        visible+=alpha!=0
        if not nonconstant:
            nonconstant=(alpha!=a0 or rgba[offset]*alpha!=r0 or rgba[offset+1]*alpha!=g0 or rgba[offset+2]*alpha!=b0)
    if not visible or not nonconstant:
        _fail("clinical PNG is transparent or has no spatially varying visible content")
    return {"width":width,"height":height,"visiblePixels":visible,"actualDecodedRgbaSha256":frame["rgbaSha256"],
            "nonconstantVisibleRaster":True}


def _d08_project_landmark(triangle,bounds,affine,budget):
    """Project the actual feasible simplex slice, not its centroid or the whole triangle."""
    if (not isinstance(triangle,list) or len(triangle)!=3 or any(not isinstance(p,list) or len(p)!=3 for p in triangle)
            or not isinstance(bounds,list) or len(bounds)!=3 or any(not isinstance(p,list) or len(p)!=2 for p in bounds)):
        _fail("held-out K01 source lost actual metric triangle or barycentric intervals")
    budget.charge(work=384)
    vertices=[[_dyadic(x,1000) for x in point] for point in triangle]
    limits=[[_dyadic(x,1) for x in interval] for interval in bounds]
    if any(not 0<=lo<=hi<=1 for lo,hi in limits):
        _fail("held-out K01 source has invalid barycentric authority")
    # Vertices of {sum w = 1, lo <= w <= hi}: any two coordinates
    # saturate their limits, and the remaining coordinate is exact.
    clipped=set()
    for i,j,k in ((0,1,2),(0,2,1),(1,2,0)):
        for wi in limits[i]:
            for wj in limits[j]:
                wk=1-wi-wj
                if limits[k][0]<=wk<=limits[k][1]:
                    weights=[None,None,None]
                    weights[i],weights[j],weights[k]=wi,wj,wk
                    clipped.add(tuple(sum(w*vertex[axis] for w,vertex in zip(weights,vertices,strict=True))
                                      for axis in range(3)))
    if not clipped:
        _fail("held-out K01 barycentric intervals admit no metric point")
    return [tuple(sum(row[axis]*point[axis] for axis in range(3))+row[3] for row in affine)
            for point in sorted(clipped)]


def _d08_inside_projection(points,point,margin,budget):
    # The independent 2D envelope is convex. Test every bounded triangle
    # of projected extreme points (Carathéodory), including boundary
    # segments, and permit only the separately frozen Euclidean margin.
    from itertools import combinations
    def cross(a,b,c):
        return (b[0]-a[0])*(c[1]-a[1])-(b[1]-a[1])*(c[0]-a[0])
    def close(a,b):
        dx,dy=(b[i]-a[i] for i in range(2))
        length=dx*dx+dy*dy
        t=0 if not length else min(1,max(0,((point[0]-a[0])*dx+(point[1]-a[1])*dy)/length))
        return (point[0]-a[0]-t*dx)**2+(point[1]-a[1]-t*dy)**2<=margin**2
    for a,b,c in combinations(points,3):
        budget.charge(work=32)
        orientation=cross(a,b,c)
        if orientation and all(cross(x,y,point)*orientation>=0 for x,y in ((a,b),(b,c),(c,a))):
            return True
    for a in points:
        budget.charge(work=8)
        if close(a,a):
            return True
    for a,b in combinations(points,2):
        budget.charge(work=16)
        if close(a,b):
            return True
    return False


def _observe_d08_neutral_comparisons(neutral,loci,extent,budget):
    measured={}
    for role,rows in neutral.items():
        values=[]
        for row in rows:
            budget.charge(work=64)
            axis=0 if row["axis"]=="horizontal" else 1
            size=extent[axis]
            (a,a_domain),(b,b_domain)=(loci[row[key]] for key in ("from","to"))
            lo,hi=(_dyadic(value,1) for value in row["interval"])
            # No midpoint of an uncertain source may stand in for all
            # feasible original poses. Cross the complete marginal extrema
            # conservatively; unsupported correlation yields no positive
            # result. The translation cancels between landmarks.
            native_lo=(min(point[axis] for point in b_domain)-max(point[axis] for point in a_domain))/size
            native_hi=(max(point[axis] for point in b_domain)-min(point[axis] for point in a_domain))/size
            authored=(b[axis]-a[axis])/size
            if not (lo<=native_lo<=native_hi<=hi and lo<=authored<=hi):
                _fail("actual registered K01 and actual E01 artwork did not both satisfy an enrolled neutral "+role+" relationship")
            values.append({"from":row["from"],"to":row["to"],"axis":row["axis"],
                           "actualOriginalSpan":[str(native_lo),str(native_hi)],"actualDrawnDisplacement":str(authored)})
        measured[role]=values
    return {"observedScopedNeutralRelations":True,"relationships":measured,
            "wholeBodyViewOrAestheticAcceptance":"pending"}


def _observe_d08_heldout(native, construction, frame, clinical, budget):
    original,selection,heldout=(clinical[key] for key in ("original","selection","heldout"))
    step=native["steps"][CLINICAL_HELDOUT]
    proof,reply=step["observation"],step["result"]
    features=[row["feature"] for row in heldout["landmarks"]]
    request=_d08_clinical_original_read(selection,features)
    from .contracts import digest
    if (native["stepOrder"].index(CLINICAL_HELDOUT)<=native["stepOrder"].index(CLINICAL_DRAW)
            or proof.get("actualNativeDispatch") is not True or proof.get("nativeRequestMethod")!="nativeInvoke"
            or proof.get("nativeOperation")!=CLINICAL_READ or proof.get("sourceNamespace")!=original["namespace"]
            or proof.get("sourceRevision")!=original["revision"] or proof.get("requestDigest")!=digest(request)
            or reply.get("namespace")!=original["namespace"] or reply.get("revision")!=original["revision"]
            or reply.get("mechanism")!=original["mechanism"]):
        _fail("held-out morphology must be independently read from the exact K01 after E01 production")
    result=reply.get("result")
    if (not isinstance(result,dict) or result.get("state")!="retained-original-bound-correspondence"
            or result.get("nativeGeometry") is not None or result.get("canonicalMutation") is not False
            or result.get("receiverTrainingRequired") is not False or not isinstance(result.get("source"),dict)
            or result["source"].get("digest")!=selection["semanticDigest"] or not isinstance(result.get("matches"),list)
            or len(result["matches"])!=1 or not isinstance(result["matches"][0],dict)):
        _fail("held-out original did not return precise registered morphology")
    morphology=result["matches"][0]
    character=morphology.get("character")
    landmarks=morphology.get("landmarks")
    if (morphology.get("schema")!="asterion.native-clinical-morphology-conditioning/1" or morphology.get("units")!="m"
            or morphology.get("frame")!=selection["character"]["frame"] or morphology.get("semanticDigest")!=selection["semanticDigest"]
            or morphology.get("independentSourcePixelsIncluded") is not False
            or morphology.get("exactLandmarkPointAsserted") is not False or not isinstance(character,dict)
            or any(character.get(key)!=value for key,value in selection["character"].items())
            or not isinstance(landmarks,list) or any(not isinstance(row,dict) for row in landmarks)
            or [row.get("feature") for row in landmarks]!=features):
        _fail("the disjoint K01 measurement was not conditioned on the exact signed bare form and posed frame")
    drawing=construction["native"]
    layers=drawing.get("layers")
    if not isinstance(layers,list):
        _fail("learned clinical output lost its actual editable planar drawing")
    indexed={key:{} for key in features}
    for layer in layers:
        budget.charge(work=1)
        if not isinstance(layer,dict) or layer.get("independentPlanar") is not True:
            continue
        for role in ("paths","regions"):
            rows=layer.get(role,[])
            if not isinstance(rows,list):
                _fail("actual editable clinical layer has malformed drawing rows")
            for path in rows:
                budget.charge(work=1)
                feature=path.get("feature") if isinstance(path,dict) else None
                if not isinstance(feature,str) or feature not in indexed:
                    continue
                identity=path.get("id")
                if not isinstance(identity,str) or not identity:
                    _fail("held-out anatomy needs a stable editable path, not a feature label alone")
                # A filled outline may appear in both native path and
                # region roles; accept that only if it is the very same data.
                old=indexed[feature].setdefault(identity,path)
                if old is not path and old!=path:
                    _fail("two different drawn loci claim the same editable path identity")
    affine=[[_dyadic(x,1_000_000) for x in row] for row in heldout["affinePixels"]]
    margin=_dyadic(heldout["marginPixels"],3)
    rgba=frame["rgba"]
    width,height=frame["width"],frame["height"]
    observations=[]
    loci={}
    for spec,landmark in zip(heldout["landmarks"],landmarks,strict=True):
        candidates=indexed[spec["feature"]]
        if len(candidates)!=1:
            _fail("the learned E01 candidate must draw a unique editable planar locus for each held-out feature")
        identity,path=next(iter(candidates.items()))
        index=spec["commandIndex"]
        commands=path.get("commands")
        command=commands[index] if isinstance(commands,list) and index<len(commands) else None
        position=command.get("point") if isinstance(command,dict) and command.get("op") in ("line","cubic") else None
        if not isinstance(position,list) or len(position)!=2:
            _fail("held-out correspondence cannot be supplied by a move, label or non-drawing locator")
        point=tuple(_dyadic(value,1_000_000) for value in position)
        projected=_d08_project_landmark(landmark.get("triangleMetres"),landmark.get("barycentricEnclosure"),affine,budget)
        if not _d08_inside_projection(projected,point,margin,budget):
            _fail("actual editable E01 drawn locus falls outside the separately calibrated held-out K01 enclosure")
        x,y=(value.numerator//value.denominator for value in point)
        if not 1<=x<width-1 or not 1<=y<height-1:
            _fail("held-out editable locus does not leave a complete observable raster neighborhood")
        expected=bytes(spec["opaqueRGBA"])
        observed=[]
        contrast=False
        for yy in range(y-1,y+2):
            for xx in range(x-1,x+2):
                budget.charge(work=4)
                start=4*(yy*width+xx)
                pixel=rgba[start:start+4]
                if pixel==expected:
                    observed.append([xx,yy])
                elif pixel[3]==255:
                    contrast=True
        if not observed or not contrast:
            _fail("actual independently decoded PNG does not show the enrolled opaque footprint and adjacent contrast")
        loci[spec["feature"]]=(point,projected)
        observations.append({"feature":spec["feature"],"editablePath":identity,"observedPixels":observed})
    neutral=heldout.get("neutralComparisons")
    return {"observedScopedCorrespondence":True,"landmarks":observations,"fullBodyOrArtisticAcceptance":"pending",
            **({"actualNeutralRelations":_observe_d08_neutral_comparisons(neutral,loci,(width,height),budget)}
               if neutral is not None else {})}


def observe_d08_clinical_trial(native,records,clinical,budget):
    validate_d08_clinical(clinical)
    steps=native["steps"]
    original,artwork=clinical["original"],clinical["artwork"]
    for role,expected,profile in (("original",original,"K01"),("artwork",artwork,"E01")):
        before=native.get("receiversBefore",{}).get(role,{})
        after=native.get("receiversAfter",{}).get(role,{})
        if (before!=after or any(before.get(key)!=expected[key] for key in _CLINICAL_PIN)
                or before.get("authority")!="authorized-for-observation" or before.get("materialized") is not True
                or native.get("files",{}).get(role,{}).get("profile")!=profile):
            _fail("joined trial did not independently verify the real unchanged signed K01 and E01 closures")
    reopened=steps["d08-reopen-clinical-original"]["observation"]
    clip=steps["d08-attach-clinical-character"]
    attached=clip["result"]
    if (reopened.get("actualSessionReplaced") is not True or clip["observation"].get("operation")!="clipAttach"
            or attached.get("attached") is not True or attached.get("receiverUnchanged") is not True
            or attached.get("lease")!=original["lease"]
            or attached.get("recipient")!={key:artwork[key] for key in ("namespace","revision")}
            or any(attached.get(key)!=original[key] for key in ("namespace","revision"))):
        _fail("joined trial did not reopen the original or actually attach its exact Character lease to E01")
    k01_trial,e01_trial=steps["d08-read-clinical-original"],steps[CLINICAL_DRAW]
    for trial,expected,operation in ((k01_trial,original,CLINICAL_READ),(e01_trial,artwork,artwork["operation"])):
        dispatch=trial["observation"]
        if (dispatch.get("actualNativeDispatch") is not True or dispatch.get("nativeRequestMethod")!="nativeInvoke"
                or dispatch.get("nativeOperation")!=operation or dispatch.get("sourceNamespace")!=expected["namespace"]
                or dispatch.get("sourceRevision")!=expected["revision"]):
            _fail("the joined observer requires actual independent K01 read and E01 native dispatch at their admitted pins")
    k01_reply=k01_trial["result"]
    result=e01_trial["result"].get("result",{})
    objects=result.get("objects")
    artifacts=result.get("artifacts")
    construction_id=result.get("construction")
    if (result.get("state")!="unaccepted-candidate" or not isinstance(construction_id,str)
            or not isinstance(objects,list) or not isinstance(artifacts,list) or len(artifacts)!=1):
        _fail("the actual learned E01 drawing did not retain a native candidate and PNG")
    constructions=[obj for obj in objects if isinstance(obj,dict) and obj.get("id")==construction_id
                   and obj.get("type")=="owned:E01-construction"]
    artifact=artifacts[0]
    record=records.get(CLINICAL_OUTPUT,{})
    decoded=record.get("decoded",{})
    frames=decoded.get("frames")
    if (len(constructions)!=1 or not isinstance(artifact,dict) or artifact.get("construction")!=construction_id
            or artifact.get("mime")!="image/png" or record.get("mediaType")!="image/png"
            or not _sha(artifact.get("sha256")) or record.get("sha256")!=artifact["sha256"]
            or any(record.get(key)!=artwork[key] for key in ("namespace","revision"))
            or decoded.get("decoder")!="independent-pillow/1" or not isinstance(decoded.get("envelope"),dict)
            or decoded["envelope"].get("frames") or not isinstance(frames,list) or len(frames)!=1):
        _fail("the same E01 construction must independently reopen its actual conventional still PNG")
    construction=constructions[0].get("payload")
    report=observe_d08_conditioned_clinical_artwork(construction,k01_reply,{
        "characterNamespace":original["namespace"],"characterRevision":original["revision"],
        "characterMechanism":original["mechanism"],"artworkNamespace":artwork["namespace"],
        "artworkRevision":artwork["revision"],"decoderMechanism":artwork["decoderMechanism"],
        "semanticDigest":clinical["selection"]["semanticDigest"]},budget)
    actual=k01_reply["result"]["matches"][0]
    character=actual.get("character")
    if (not isinstance(character,dict)
            or any(character.get(key)!=value for key,value in clinical["selection"]["character"].items())
            or [row["feature"] for row in actual["landmarks"]]!=clinical["selection"]["features"]):
        _fail("the independently reopened K01 result differs from the frozen intrinsic selection and ordered landmark set")
    canvas=_observe_d08_clinical_canvas(construction,decoded["envelope"],frames[0],budget)
    return {**report,"actualNativeConstruction":construction_id,"actualConventionalPng":record["sha256"],
            "actualIndependentCanvas":canvas,"independentAnatomicalAcceptance":"pending",
            **({"actualHeldOutAnatomy":_observe_d08_heldout(native,construction,frames[0],clinical,budget)}
               if "heldout" in clinical else {})}


def seal_d08_task(compiled,*,identity,evidence,independent_group,stratum,annex_clauses,instruments,budget):
    metrics=set(METRICS.values())|set(EQUATIONS)
    if (compiled.get("schema")!=SCHEMA or not evidence or
            not all(isinstance(value,str) and value for value in (identity,independent_group,stratum))
            or set(instruments)!=metrics):
        _fail("all scoped exact signed native measurements and independent original records must be enrolled")
    def binding(identity):
        instance=instruments[identity]
        if not isinstance(instance,NativeIndependentInstrument) or instance.metric!=identity:
            _fail("the independently signed native measurement must actually reopen")
        return {"identity":identity,"owner":instance.owner,"revision":instance.revision,"kind":"exact"}
    from .wp04_instrument_enrollment import seal_verified_wp04_request
    task=dict(identity=identity,evidence=evidence,independent_group=independent_group,stratum=stratum,profile="K01",
              request=seal_verified_wp04_request(compiled,instruments,budget),truth=compiled["truth"])
    row={key:task[key] for key in ("identity","evidence","independent_group","stratum","profile")}
    row.update(gate="G02",fixtures=["D08"],observables=list(METRICS),workedObservations={"D08":dict(WORKED)},
               workedEquations=list(EQUATIONS),annexClauses=list(annex_clauses),
               instruments={key:binding(instrument) for key,instrument in (METRICS|{eq:eq for eq in EQUATIONS}).items()},
               requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def d08_measurement_input(task,frozen,observed):
    if (frozen["profile"]!="K01" or frozen["gate"]!="G02" or frozen.get("fixtures")!=["D08"]
            or frozen.get("workedObservations")!={"D08":WORKED} or frozen.get("workedEquations")!=list(EQUATIONS)
            or set(frozen.get("observables",()))!=set(METRICS)
            or any(frozen["instruments"].get(key,{}).get("identity")!=metric or frozen["instruments"][key]["kind"]!="exact"
                   for key,metric in (METRICS|{eq:eq for eq in EQUATIONS}).items())):
        _fail("a compact D08 signed authority instrument cannot imply unobserved G02 strata")
    report=observed.conventional.get(OUTPUT)
    if not isinstance(report,dict) or not report.get("actualSignedRevisions") or not report.get("actualCrossMediaEdit"):
        _fail("the independently signed evidence of an actual native Character edit is absent")
    scoped={**task,"request":{"qualification":SCHEMA,"fullRequestDigest":frozen["requestDigest"],
                             "fullTruthDigest":frozen["truthDigest"]},
            "truth":{key:task["truth"][key] for key in ("worked","wp04D08Enrollment")}}
    compact=replace(observed,native_state={key:observed.native_state[key] for key in ("files","experiment")},
                    conventional={OUTPUT:report})
    return scoped,compact
