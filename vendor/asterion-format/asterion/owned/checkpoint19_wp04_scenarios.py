"""Executable, source-frozen D08/D09/D10/D24 native experiment recipes.

Actual file revisions, source objects, operation inputs, clips, independent
witnesses, policies and grants must be supplied by the independently allocated
case. The compiler does not generate evidence or candidate outputs. It binds
the worked sequences to the existing native experiment and actual-byte readers.
"""
from __future__ import annotations

from copy import deepcopy
from contextlib import contextmanager
from fractions import Fraction
import math

from .contracts import OwnedFault
from .conformance import protected_pixels, rational, reserved
from .checkpoint19_worked_fixtures import SPECIFICATION_SHA256, REQUIRED_OBSERVATIONS
from .native_experiments import exact_pointer
from .wp04_planar_dependency_scope import D24_SCOPE, observe_planar_dependency_scope


def fail(message, **details):
    raise OwnedFault("incomplete_worked_fixture", message, **details)


# Stage: (role, admitted methods, required actual preceding result sources).
# Extra native task steps (prepare/start/advance/result) can be frozen within
# the indicated production stage. Stage names are stable independent selectors,
# not predictions of result values or a replacement for the signed instrument.
_QUERY = ("nativeQuery", "query")
_PRODUCE = ("nativeInvoke", "derivativeInvoke", "nativeTask", "derivativeTask", "derivativeAction")
_STUDY = ("nativeInvoke", "derivativeInvoke")
_RECIPES = {
    "D01": (
        ("geometry", "character", _STUDY, ()),
        ("marking", "character", _QUERY, ()),
        ("study", "character", _QUERY, ()),
        ("correspondence", "character", _STUDY, ("marking",)),
        ("probe", "character", _STUDY, ("geometry",)),
        ("visible", "artwork", _PRODUCE, ("geometry", "marking", "probe", "study", "correspondence")),
        ("cropped", "artwork", _PRODUCE, ("geometry", "marking", "probe")),
    ),
    "D05": (
        ("character", "character", _QUERY, ()),
        ("breathing", "breathing", _QUERY, ()),
        ("wind", "wind", _QUERY, ()),
        ("conflicting", "conflicting", _QUERY, ()),
        ("solve", "animation", _PRODUCE, ("character", "breathing", "wind")),
        ("opening", "animation", _STUDY, ("solve",)),
        ("closing", "animation", _STUDY, ("solve",)),
        ("inside", "animation", _STUDY, ("solve",)),
        ("wrist", "animation", _PRODUCE, ("character", "breathing", "wind")),
        ("adverse", "animation", _PRODUCE, ("breathing", "wind", "conflicting")),
    ),
    "D08": (
        ("before", "character", _QUERY, ()),
        ("mirror", "character", ("nativeStagePatch",), ("before",)),
        ("resolve", "character", ("conversationResolve",), ("before",)),
        ("stage", "character", ("nativeStagePatch",), ("resolve",)),
        ("commit", "character", ("nativeCommitPatch", "conversationCommit"), ("stage",)),
        ("after", "character", _QUERY, ("commit",)),
        ("history", "character", _QUERY, ("before",)),
    ),
    "D09": (
        ("depth", "original", _QUERY + ("nativeResourceRead",), ()),
        ("construct", "surface", _PRODUCE, ()),
        ("adverse", "surface", _PRODUCE, ()),
        ("reconstruct", "surface", _PRODUCE, ("depth",)),
    ),
    "D10": (
        ("breathing", "breathing", _QUERY, ()),
        ("wind", "wind", _QUERY, ()),
        ("solve", "animation", _PRODUCE, ("breathing", "wind")),
        ("apng", "animation", _PRODUCE + ("nativeExport",), ("solve",)),
        ("ugoira", "animation", _PRODUCE + ("nativeExport",), ("solve",)),
        ("video", "animation", _PRODUCE + ("nativeExport",), ("solve",)),
    ),
    "D15": (
        ("evidence", "original", _QUERY + ("nativeResourceRead",), ()),
        ("reconstruct-motion", "creator", _PRODUCE, ("evidence",)),
        ("sample-motion", "motion", _PRODUCE, ("reconstruct-motion",)),
        ("receiver", "receiver", _QUERY, ()),
        ("retarget-motion", "motion", _PRODUCE, ("sample-motion", "receiver")),
    ),
    "D19": (
        ("clip", "motion", _QUERY, ()),
        ("before", "predecessor", _PRODUCE, ("clip",)),
        ("after", "animation", _PRODUCE, ("clip",)),
        ("other-clip", "unfamiliar", _QUERY, ()),
        ("unfamiliar", "animation", _PRODUCE, ("other-clip",)),
        ("adverse", "animation", _PRODUCE + ("clipAttach",), ("clip",)),
        ("history", "predecessor", _PRODUCE, ("clip",)),
    ),
    "D23": (
        ("seed-profile","motion",_QUERY,()),
        ("prototype","motion",_QUERY,()),
        ("seed-loop","motion",_QUERY,()),
        ("held-out","held-out-original",_QUERY,()),
        ("trace","motion",_STUDY,()),
        ("sample","motion",_STUDY,()),
        ("adverse","motion",_STUDY,()),
    ),
    "D24": (
        ("plate", "original", _QUERY, ()),
        ("mask", "original", _QUERY, ()),
        ("mark", "original", _QUERY, ()),
        ("motion-mask", "original", _QUERY, ()),
        ("new-flat", "artwork", _PRODUCE, ()),
        ("unclipped-flat", "artwork", _PRODUCE, ()),
        ("edit", "artwork", _PRODUCE, ("plate", "mask")),
        ("hair", "hair", _QUERY, ()),
        ("ribbon", "ribbon", _QUERY, ()),
        ("animate", "animation", _PRODUCE, ("edit", "hair", "ribbon", "motion-mask")),
        ("apng", "animation", _PRODUCE + ("nativeExport",), ("animate",)),
        ("ugoira", "animation", _PRODUCE + ("nativeExport",), ("animate",)),
    ),
}
_PRIMARY = {"D01":"artwork", "D05":"animation", "D08": "character", "D09": "surface", "D10": "animation", "D15": "motion", "D19": "animation", "D23":"motion", "D24": "animation"}
_FIXED = {
    "D01": ("character", "artwork"),
    "D05": ("character", "breathing", "wind", "conflicting", "animation"),
    "D08": (),
    "D09": ("original", "surface"),
    "D10": ("breathing", "wind", "animation", "art-style"),
    "D15": ("original", "creator", "motion", "receiver"),
    "D19": ("motion", "unfamiliar", "predecessor", "animation"),
    "D23":("motion","held-out-original"),
    "D24": ("original", "hair", "ribbon", "character", "theme", "art-style", "artwork", "animation"),
}
_PNG = ("image/png",)
_APNG = ("image/png", "image/apng")
_UGOIRA = ("application/x-ugoira", "application/zip")
_VIDEO = ("video/mp4", "video/quicktime", "video/webm")
_GLB = ("model/gltf-binary",)
# Actual named artifacts, from the actual step specified, independently read.
_OUTPUTS = {
    "D01": {"visible-png": ("visible", _PNG)},
    "D05": {},
    "D08": {},
    "D09": {"constructed-glb": ("construct", _GLB), "reconstructed-glb": ("reconstruct", _GLB)},
    "D10": {"apng": ("apng", _APNG), "ugoira": ("ugoira", _UGOIRA), "video": ("video", _VIDEO)},
    "D15": {},
    "D19": {},
    "D23":{"seed-measured-loop":("seed-loop",("image/apng",)),
           "held-out-measured-loop":("held-out",("image/apng",))},
    "D24": {"original-plate": ("plate", _PNG), "editable-mask": ("mask", _PNG),
            "semantic-mark-mask": ("mark", _PNG), "motion-mask": ("motion-mask", _PNG),
            "new-flat": ("new-flat", _PNG), "unclipped-flat": ("unclipped-flat", _PNG),
            "edited-plate": ("edit", _PNG), "apng": ("apng", _APNG), "ugoira": ("ugoira", _UGOIRA)},
}


def _references(value, available, *, depth=0):
    if depth > 64:
        fail("Worked request reference nesting exceeds the frozen recipe")
    if isinstance(value, dict):
        if "observedStep" in value:
            if set(value) != {"observedStep", "pointer"}:
                fail("An actual-result reference cannot contain a literal replacement")
            source, pointer = value["observedStep"], value["pointer"]
            if source not in available or not isinstance(pointer, str) or pointer and not pointer.startswith("/"):
                fail("Worked step must refer to an actual earlier result", source=source)
            return {source}
        found = set()
        for child in value.values():
            found.update(_references(child, available, depth=depth+1))
        return found
    if isinstance(value, list):
        found = set()
        for child in value:
            found.update(_references(child, available, depth=depth+1))
        return found
    return set()


def _positive(value, field):
    if type(value) is not int or value <= 0:
        fail("Worked independent reader needs a positive frozen bound", field=field)
    return value


def compile_worked_scenario(fixture, *, stages, exports, readers, immutable_receivers=(), replacement_export=None, admitted_motion=None,d15_attachment=None,d05_attachments=None,d01_attachment=None,d08_enrollment=None,d19_attachments=None,d10_attachments=None,d09_attachment=None,d24_native=None,d15_complete=None,d24_local_edit=None,d08_clinical=None):
    """Bind the concrete worked sequence before execution.

    Each stage is a nonempty ordered list of actual native requests. The final
    result has the fixed stage identity; intermediate requests have identities
    stage:0, stage:1, etc. A request may refer only to actual preceding results.
    Each export selects an actual result via a JSON pointer, not a file name or
    caller-provided digest. For long production, stages contain the authorized
    task operations through result retrieval. Missing stage/capture is rejected.
    """
    if fixture not in _RECIPES:
        fail("Unknown WP04 worked trace", fixture=fixture)
    recipe, outputs = _RECIPES[fixture], _OUTPUTS[fixture]
    if d01_attachment is not None:
        if fixture!="D01" or not isinstance(d01_attachment,dict) or set(d01_attachment)!={"method","namespace","revision",
                "manifestChunk","policy"} or d01_attachment["method"]!="clipAttach":
            fail("D01 candidate must use the actual owner-issued exact native K01 clip")
        outputs={**outputs,"cropped-png":("cropped",_PNG)}
        # The E01 ordinary provider invokes the exact scoped K01 deformation
        # and correspondence itself. Independent local probes are not fed as
        # fictitious producer-returned data and are checked separately.
        recipe=tuple((stage,role,methods,("geometry","marking","d01-attach-character")
                      if stage in ("visible","cropped") else deps) for stage,role,methods,deps in recipe)
    if d08_enrollment is not None:
        from .wp04_d08_qualification import validate_d08_binding
        if fixture!="D08":
            fail("D08 exact signed Character publication cannot allocate another fixture")
        validate_d08_binding(d08_enrollment)
        recipe=tuple((stage,role,("history",) if stage=="history" else methods,() if stage=="history" else deps)
                     for stage,role,methods,deps in recipe)
    if d08_clinical is not None:
        from .wp04_d08_qualification import CLINICAL_ARTIFACT, CLINICAL_DRAW, CLINICAL_OUTPUT, validate_d08_clinical
        if fixture!="D08" or d08_enrollment is None:
            fail("Joined clinical readback must extend the same signed canonical D08 case")
        validate_d08_clinical(d08_clinical)
        outputs={**outputs,CLINICAL_OUTPUT:(CLINICAL_DRAW,_PNG)}
    if d19_attachments is not None:
        from .wp04_d19_qualification import ANGLE_LIMITS, ANGLE_PAIRS, ANGLE_REJECTION, ATTACHMENTS
        if fixture!="D19" or replacement_export is None or not isinstance(d19_attachments,dict) or set(d19_attachments)!=set(ATTACHMENTS):
            fail("D19 signed replacement needs the exact ordinary old/new and unfamiliar Motion clip sequence")
        expanded=[]
        for stage,role,methods,deps in recipe:
            attached=(*deps,"d19-attach-"+stage) if stage in ATTACHMENTS else deps
            expanded.append((stage,"historical-reopen" if stage=="history" else role,methods,attached))
            expanded.extend((probe,role,("nativeInvoke",),attached) for probe,(base,kind) in ANGLE_PAIRS.items() if base==stage)
        recipe=tuple(expanded)
    if d10_attachments is not None:
        if fixture!="D10" or not isinstance(d10_attachments,dict) or set(d10_attachments)!={"breathing","wind","art-style"}:
            fail("D10 one-playback production needs the actual enrolled independent K06s and K04")
        recipe=(recipe[0],recipe[1],("solve","animation",_PRODUCE,
            ("breathing","wind","d10-attach-breathing","d10-attach-wind","d10-attach-art-style")))
        outputs={identity:("solve",media) for identity,(_,media) in outputs.items()}
    if d09_attachment is not None:
        if (fixture!="D09" or not isinstance(d09_attachment,dict)
                or set(d09_attachment)!={"method","namespace","revision","manifestChunk","policy"}
                or d09_attachment["method"]!="clipAttach"):
            fail("D09 must attach the actual signed depth owner to the ordinary E03 receiver")
        recipe=tuple((stage,role,methods,(*deps,"d09-attach-depth") if stage=="reconstruct" else deps)
                     for stage,role,methods,deps in recipe)
    if d24_native is not None:
        from .wp04_d24_qualification import ATTACH_AT, validate_d24_native
        if fixture!="D24":
            fail("D24 ordinary adoption and signed task receipts cannot replace another worked trace")
        validate_d24_native(d24_native,stages)
        existing={row[0]:row for row in recipe}
        # Actual accepted E01 plate must independently reopen before either
        # of the ordinary E04 codec tasks is allowed to see its source lease.
        recipe=tuple(existing[key] for key in ("plate","mask","mark","motion-mask"))+(
            ("character-feature","character",_QUERY,()),("theme-construction","theme",_STUDY,()),
            ("style-construction","art-style",_STUDY,("character-feature","theme-construction")),
            ("new-flat","artwork",_PRODUCE,("character-feature","theme-construction","style-construction")),
            existing["unclipped-flat"],
            ("edit","artwork",_PRODUCE,("plate","mask","d24-artwork-original")),
            ("accepted","original",_QUERY,("edit",)),
            existing["hair"],existing["ribbon"],
            ("animate","animation",_PRODUCE,("accepted","hair","ribbon","motion-mask","d24-animation-original",
                "d24-animation-hair","d24-animation-ribbon")),
            ("ugoira","animation",_PRODUCE,("accepted","hair","ribbon","motion-mask","d24-animation-original",
                "d24-animation-hair","d24-animation-ribbon")))
        outputs={**outputs,"apng":("animate",_APNG)}
    if not isinstance(stages, dict) or set(stages) != {row[0] for row in recipe}:
        fail("Worked trace needs every actual native stage", fixture=fixture)
    if not isinstance(exports, dict) or set(exports) != set(outputs) or not isinstance(readers, dict) or set(readers) != set(outputs):
        fail("Worked trace needs every actual conventional output and independent reader", fixture=fixture)
    fixed = set(_FIXED[fixture]) | set(immutable_receivers)
    if d24_native is not None:
        fixed.add("conformance")
    if d19_attachments is not None:
        fixed.add("historical-reopen")
    if d08_enrollment is not None:
        fixed.add("original")
    if d08_clinical is not None:
        fixed.add("artwork")
    if _PRIMARY[fixture] in fixed and fixture == "D08":
        fail("The edited Character must have an independently authorized owner publication")
    steps, available, origin = [], set(), {}
    if replacement_export is not None:
        from .wp04_d19_signed_replacement import valid_export
        if fixture!="D19" or not valid_export(replacement_export):
            fail("Signed replacement scope must select a valid D19 stable native export")
        steps.append({"id":"d19-signed-replacement","kind":"d19SignedReplacement","file":"animation",
                      "operation":replacement_export,
                      **({"historicalRole":"historical-reopen"} if d19_attachments is not None else {})})
    if admitted_motion is not None:
        from .wp04_d15_candidate import D15_CLEAN_SCOPE,validate_d15_enrollment,validate_d15_attachment
        if fixture!="D15":
            fail("A signed prepared Motion can bind only its worked D15 producer/receiver trial")
        validate_d15_enrollment(admitted_motion)
        validate_d15_attachment(d15_attachment)
        fixed.add("acquisition-original")
        evidence_steps={("evidence" if index==len(stages["evidence"])-1 else "evidence:"+str(index))
                        for index in range(len(stages["evidence"]))}
        acquisition_steps=set()
        reconstruction_steps={("reconstruct-motion" if index==len(stages["reconstruct-motion"])-1 else "reconstruct-motion:"+str(index))
                              for index in range(len(stages["reconstruct-motion"]))}
        for row in stages["reconstruct-motion"]:
            acquisition_steps.update(_references(row["request"],evidence_steps|reconstruction_steps|{"d15-attach-acquisition"})&evidence_steps)
        if len(evidence_steps)!=6 or len(acquisition_steps)!=4:
            fail("D15 source split requires exactly four admitted acquisition originals and two wholly held-out originals")
        steps.append({"id":"d15-prepared-motion","kind":"closure","file":"motion","includeReplay":False})
    elif d15_attachment is not None:
        fail("D15 acquisition may not be attached without the exact new signed K06")
    if d05_attachments is not None:
        if fixture!="D05" or not isinstance(d05_attachments,dict) or set(d05_attachments)!={"character","breathing","wind","conflicting"}:
            fail("D05 exact signed clip attachments belong only to its normal native scenario")
    for stage, role, methods, dependencies in recipe:
        if admitted_motion is not None and stage=="reconstruct-motion":
            identity="d15-attach-acquisition"
            steps.append({"id":identity,"kind":"request","file":"creator","request":deepcopy(d15_attachment)})
            available.add(identity)
            origin[identity]=identity
        if d09_attachment is not None and stage=="reconstruct":
            identity="d09-attach-depth"
            steps.append({"id":identity,"kind":"request","file":role,"request":deepcopy(d09_attachment)})
            available.add(identity)
            origin[identity]=identity
        if d10_attachments is not None and stage=="solve":
            for clip_role in ("breathing","wind","art-style"):
                attachment=d10_attachments[clip_role]
                if not isinstance(attachment,dict) or set(attachment)!={"method","namespace","revision","manifestChunk","policy"} or attachment["method"]!="clipAttach":
                    fail("D10 must use actual signed native attach operations")
                identity="d10-attach-"+clip_role
                steps.append({"id":identity,"kind":"request","file":role,"request":deepcopy(attachment)})
                available.add(identity)
                origin[identity]=identity
        if d24_native is not None:
            for attachment in ATTACH_AT.get(stage,()):
                identity="d24-"+attachment
                steps.append({"id":identity,"kind":"request","file":role,"request":deepcopy(d24_native["attachments"][attachment])})
                available.add(identity)
                origin[identity]=identity
        if d08_enrollment is not None and stage=="before":
            steps.append({"id":"d08-private-authority","kind":"d08AdmitFile","file":"character"})
        if d08_enrollment is not None and stage=="stage":
            steps.append({"id":"d08-authorized-resolver","kind":"d08GuardResolvedPatch","file":"character",
                          "guard":deepcopy(d08_enrollment["guard"])})
        if d19_attachments is not None and stage in d19_attachments:
            attachment=d19_attachments[stage]
            if not isinstance(attachment,dict) or set(attachment)!={"method","namespace","revision","manifestChunk","policy"} or attachment["method"]!="clipAttach":
                fail("D19 ordinary evaluator cannot fake native foreign admission")
            identity="d19-attach-"+stage
            steps.append({"id":identity,"kind":"request","file":role,"request":deepcopy(attachment)})
            available.add(identity)
            origin[identity]=identity
        if d01_attachment is not None and stage=="visible":
            steps.append({"id":"d01-attach-character","kind":"request","file":"artwork","request":deepcopy(d01_attachment)})
            available.add("d01-attach-character")
            origin["d01-attach-character"]="d01-attach-character"
        if d05_attachments is not None and stage=="solve":
            # Clip authorization is a real native E04 operation. Trial data
            # never gains package paths, owner signing keys or editing rights.
            for clip_role in ("character","breathing","wind","conflicting"):
                request=d05_attachments[clip_role]
                if not isinstance(request,dict) or set(request)!={"method","namespace","revision","manifestChunk","policy"} or request["method"]!="clipAttach":
                    fail("D05 must attach an actual independently owner-issued clip",role=clip_role)
                identity="d05-attach-"+clip_role
                steps.append({"id":identity,"kind":"request","file":role,"request":deepcopy(request)})
                available.add(identity)
                origin[identity]=clip_role
        if admitted_motion is not None and stage=="sample-motion":
            steps.append({"id":"d15-retire-creator","kind":"d15RetireCreator","file":"creator",
                          "namespace":admitted_motion["creatorNamespace"],"revision":admitted_motion["creatorRevision"]})
            # The actual selected private file already contains the output
            # of the pinned E09 fit. Its standard native sampling contract
            # never accepts a caller-precomputed 'fittedKnowledge' argument.
            dependencies=()
        rows = stages[stage]
        if not isinstance(rows, list) or not rows:
            fail("Missing actual operation sequence", stage=stage)
        sources = set()
        if fixture == "D08" and stage == "before":
            steps.append({"id": "prior-closure", "kind": "closure", "file": role, "includeReplay": True})
            available.add("prior-closure")
            origin["prior-closure"] = "prior-closure"
        if fixture == "D08" and stage == "resolve":
            steps.append({"id": "after-mirror-closure", "kind": "closure", "file": role, "includeReplay": True})
            available.add("after-mirror-closure")
            origin["after-mirror-closure"] = "after-mirror-closure"
        if fixture == "D08" and stage == "after":
            steps.append({"id": "reopened", "kind": "reopen", "file": role})
            available.add("reopened")
            origin["reopened"] = "reopened"
        if fixture == "D08" and stage == "commit":
            steps.append({"id": "staged-closure", "kind": "closure", "file": role, "includeReplay": True})
            available.add("staged-closure")
            origin["staged-closure"] = "staged-closure"
        for index, row in enumerate(rows):
            if not isinstance(row, dict) or not {"request"} <= set(row) <= {"request", "expectedError"}:
                fail("Worked stage needs a frozen native request", stage=stage)
            request = row["request"]
            if not isinstance(request, dict) or request.get("method") not in methods:
                fail("Worked stage selected an unrelated native method", stage=stage)
            if "expectedError" in row:
                outside_angle=(d19_attachments is not None and stage in ANGLE_PAIRS
                               and ANGLE_PAIRS[stage][1]=="outside" and row["expectedError"]==ANGLE_REJECTION)
                if (stage not in ("mirror", "adverse") and not outside_angle) or index != len(rows)-1:
                    fail("Only the designated negative probe can expect rejection", stage=stage)
                if not isinstance(row["expectedError"], str) or not row["expectedError"]:
                    fail("Negative rejection must bind an actual error code", stage=stage)
            if d19_attachments is not None and stage in ANGLE_PAIRS:
                base,kind=ANGLE_PAIRS[stage]
                expected=ANGLE_REJECTION if kind=="outside" else None
                if len(rows)!=1 or row.get("expectedError")!=expected or request.get("operation")!=replacement_export:
                    fail("D19 signed angle arms need the exact ordinary invocation and typed numerical rejection")
                before=stages[base][0]["request"]
                stable={**before,"inputs":{**before["inputs"],"angleLimitRadians":ANGLE_LIMITS[kind]}}
                if request!=stable:
                    fail("D19 angle probe may change only the exact independently certified near-limit input")
            if replacement_export is not None and stage in {"before","after","unfamiliar","history"} and index==len(rows)-1:
                if request.get("method")!="nativeInvoke" or request.get("operation")!=replacement_export:
                    fail("Signed D19 replacement must actually invoke the enrolled unchanged export name",stage=stage)
            if admitted_motion is not None and stage=="reconstruct-motion" and index==len(rows)-1:
                if request.get("method")!="nativeInvoke" or request.get("operation")!=admitted_motion["fitOperation"]:
                    fail("D15 replay must invoke the original actual pinned E09 fit operation")
            if admitted_motion is not None and stage in {"sample-motion","retarget-motion"}:
                if request.get("method")!="nativeInvoke" or request.get("operation")!="motion.sample-fields":
                    fail("D15 receiving operations must invoke the actual ordinary K06 field sampler",stage=stage)
                if set(request)&{"lease","lease_epoch","generation","selector","object","id","params"}:
                    fail("D15 sampled field law must be owned by the exact portable K06, never redirected",stage=stage)
            if stage == "mirror" and index == len(rows)-1 and "expectedError" not in row:
                fail("D08 needs the actual native rejection of the staged mirrored correction")
            if fixture == "D09" and stage == "adverse" and index == len(rows)-1 and row.get("expectedError") != "E_EVIDENCE":
                fail("D09 must actually reject the independently specified under-clearance candidate before export")
            if fixture in {"D05","D19","D23"} and stage == "adverse" and index == len(rows)-1 and not row.get("expectedError"):
                fail("Worked incompatible Motion needs an actual independently selected rejection", fixture=fixture)
            d05_clocks = {"opening": Fraction(0), "closing": Fraction(6), "inside": Fraction(3,2)}
            if fixture == "D05" and stage in d05_clocks and index == len(rows)-1:
                inputs = request.get("inputs",request.get("params",{}).get("inputs",{}))
                view = inputs.get("view",{}) if isinstance(inputs,dict) else {}
                clock = d05_clocks[stage]
                if (not isinstance(view,dict) or view.get("loopAnimation") is not False
                        or type(view.get("time")) not in (int,float) or view["time"] != float(clock)
                        or rational(view.get("cameraSourceTime")) != clock):
                    fail("D05 actual renderer must explicitly observe independently selected native source time without loop aliasing", stage=stage)
            identity = stage if index == len(rows)-1 else f"{stage}:{index}"
            refs = _references(request, available)
            # Retain dependencies across multi-step task workflows, including
            # their actual result/lease/revision references.
            sources.update(origin[name] for name in refs)
            if admitted_motion is not None and stage in {"sample-motion","receiver","retarget-motion"}:
                if not {origin[name] for name in refs}<={"sample-motion","receiver","retarget-motion"}:
                    fail("D15 receiving requests cannot use E09 fit or original session outputs as runtime inputs",stage=stage)
            step_role=role
            if admitted_motion is not None and stage=="evidence":
                if request.get("method")!="nativeResourceRead":
                    fail("D15 independent evidence must use actual original byte reads")
                step_role="acquisition-original" if identity in acquisition_steps else "original"
            step = {"id": identity, "file": step_role, "kind": "request", **deepcopy(row)}
            if d24_native is not None:
                if stage in d24_native["tasks"]:
                    step.update(kind="d24Task",controller=deepcopy(d24_native["tasks"][stage]))
                elif stage=="accepted":
                    step["kind"]="d24AcceptedPlate"
            steps.append(step)
            available.add(identity)
            origin[identity] = stage
        if not set(dependencies) <= sources:
            fail("Worked stage lacks actual upstream source/result binding", stage=stage,
                 missing=sorted(set(dependencies)-sources))
    if fixture == "D08":
        steps.append({"id": "published-closure", "kind": "closure", "file": "character", "includeReplay": True})
        if d08_enrollment is not None:
            steps.append({"id":"d08-signed-history","kind":"d08SignedHistory","file":"character",
                          "sources":deepcopy(d08_enrollment["sources"])})
    if d08_clinical is not None:
        from .wp04_d08_qualification import d08_clinical_steps
        steps.extend(d08_clinical_steps(d08_clinical))
        origin[CLINICAL_DRAW]=CLINICAL_DRAW
        reader, export=readers[CLINICAL_OUTPUT],exports[CLINICAL_OUTPUT]
        if (export!={"pointer":CLINICAL_ARTIFACT,"kind":"inline-codec"} or not isinstance(reader,dict)
                or set(reader)-{"mediaTypes","maximumBytes","maximumPixels","maximumFrames","sampleFormat"}
                or reader.get("mediaTypes")!=["image/png"] or reader.get("sampleFormat","rgba8")!="rgba8"
                or type(reader.get("maximumFrames")) is not int or reader["maximumFrames"]!=1):
            fail("Joined clinical observer must capture the learned E01 candidate's actual single PNG bytes")
    complete_readers = {}
    if d15_complete is not None:
        if fixture != "D15" or admitted_motion is None:
            fail("D15 complete portable inspection must use the freshly staged K06 after Creator retirement")
        from .wp04_d15_complete_qualification import extra_steps
        complete_steps, complete_readers = extra_steps(d15_complete, admitted_motion)
        steps.extend(complete_steps)
    if d24_local_edit is not None:
        if fixture!="D24" or d24_native is None:
            fail("D24 independent ribbon support must refer to the normal same signed original owner")
        from .wp04_d24_local_edit_support import extra_read
        local_step,local_reader=extra_read(d24_local_edit,d24_native)
        steps.append(local_step)
        complete_readers.update(local_reader)
    for identity, (stage, media_types) in outputs.items():
        reader, export = readers[identity], exports[identity]
        if not isinstance(reader, dict) or not isinstance(export, dict) or not isinstance(export.get("pointer"), str):
            fail("Invalid actual export selector/reader", output=identity)
        if not isinstance(reader.get("mediaTypes"), list) or not reader["mediaTypes"] or not set(reader["mediaTypes"]) <= set(media_types):
            fail("Worked reader does not observe the required conventional medium", output=identity)
        maximum = _positive(reader.get("maximumBytes"), "maximumBytes")
        if _GLB == media_types:
            for field in ("maximumNodes", "maximumVertices", "maximumTriangles", "maximumPoses", "maximumTexturePixels"):
                _positive(reader.get(field), field)
            if reader.get("includeGeometry") is not True:
                fail("D09 must retain actual independently decoded posed positions and triangle incidence", output=identity)
            poses = reader.get("poses")
            if (not isinstance(poses, list) or not poses or not all(isinstance(pose,dict) for pose in poses)
                    or poses[0].get("overrides")):
                fail("D09 requires an independently reopened original pose", output=identity)
            if identity == "reconstructed-glb":
                edits=poses[1].get("overrides") if len(poses)>=2 else None
                if (not isinstance(edits,dict) or len(edits)!=1
                        or any(not isinstance(roles,dict) or set(roles)!={"rotation"} for roles in edits.values())):
                    fail("D09 reconstruction requires exactly one independently reimported hinge rotation", output=identity)
        else:
            _positive(reader.get("maximumFrames"), "maximumFrames")
            _positive(reader.get("maximumPixels"), "maximumPixels")
        step_id = export.get("step", stage)
        if origin.get(step_id) != stage:
            fail("Conventional output must originate in its actual worked production/read stage", output=identity)
        kind = export.get("kind")
        if set(export) - {"pointer", "step", "kind"} or kind not in (None, "inline-codec", "d24-task-codec"):
            fail("Worked export cannot supply a literal file, bytes or authority", output=identity)
        selector = {"id": identity, "pointer": export["pointer"]}
        if kind in {"inline-codec","d24-task-codec"}:
            selector.update(kind=kind, mediaTypes=deepcopy(reader["mediaTypes"]), maximumBytes=maximum)
        step = next(item for item in steps if item["id"] == step_id)
        if (kind=="d24-task-codec")!=(step["kind"]=="d24Task"):
            fail("D24 journal artifact must be read from its exact completed ordinary native task")
        if step.get("expectedError"):
            fail("A negative probe cannot stand in for an accepted output", output=identity)
        step.setdefault("artifacts", []).append(selector)
    return {
        "schema": "asterion.wp04-worked-scenario/1",
        "specificationSha256": SPECIFICATION_SHA256,
        "fixture": fixture, "primary": _PRIMARY[fixture],
        "requiredIndependentObservations": list(REQUIRED_OBSERVATIONS[fixture]),
        "experiment": {"schema": "asterion.native-experiment/1", "immutableReceivers": sorted(fixed), "steps": steps,
                       **({"executionScope":D24_SCOPE} if fixture=="D24" else
                          {"executionScope":"asterion.d23-precreator-motion-seed/1"} if fixture=="D23" else
                          {"executionScope":D15_CLEAN_SCOPE} if admitted_motion is not None else {})},
        "outputObservations": {**deepcopy(readers), **complete_readers},
    }


def bind_worked_request(fixture, *, stages, exports, readers, immutable_receivers=(), baseline=None, baseline_readers=None,
                        replacement_export=None, admitted_motion=None,d15_attachment=None,d05_attachments=None,d01_attachment=None,d08_enrollment=None,d19_attachments=None,d10_attachments=None,d09_attachment=None,d24_native=None,d15_complete=None,d24_local_edit=None,d08_clinical=None):
    """Produce the actual sealed request consumed by FullProductValidation.

    Baselines, when independently allocated, remain their own real native
    experiment and are not given the candidate's protected truth or outputs.
    """
    binding = {"fixture": fixture, "stages": deepcopy(stages), "exports": deepcopy(exports),
               "readers": deepcopy(readers), "immutable_receivers": sorted(set(immutable_receivers))}
    if replacement_export is not None:
        binding["replacement_export"]=replacement_export
    if admitted_motion is not None:
        binding["admitted_motion"]=deepcopy(admitted_motion)
    if d15_attachment is not None:
        binding["d15_attachment"]=deepcopy(d15_attachment)
    if d05_attachments is not None:
        binding["d05_attachments"]=deepcopy(d05_attachments)
    if d01_attachment is not None:
        binding["d01_attachment"]=deepcopy(d01_attachment)
    if d08_enrollment is not None:
        binding["d08_enrollment"]=deepcopy(d08_enrollment)
    if d08_clinical is not None:
        binding["d08_clinical"]=deepcopy(d08_clinical)
    if d19_attachments is not None:
        binding["d19_attachments"]=deepcopy(d19_attachments)
    if d10_attachments is not None:
        binding["d10_attachments"]=deepcopy(d10_attachments)
    if d09_attachment is not None:
        binding["d09_attachment"]=deepcopy(d09_attachment)
    if d24_native is not None:
        binding["d24_native"]=deepcopy(d24_native)
    if d15_complete is not None:
        binding["d15_complete"]=deepcopy(d15_complete)
    if d24_local_edit is not None:
        binding["d24_local_edit"]=deepcopy(d24_local_edit)
    compiled = compile_worked_scenario(**binding)
    request = {"wp04Scenario": binding, "experiments": {"candidate": compiled["experiment"]},
               "outputObservations": {"candidate": compiled["outputObservations"]}}
    if baseline is not None:
        request["experiments"]["baseline"] = deepcopy(baseline)
        request["outputObservations"]["baseline"] = deepcopy(baseline_readers or {})
    elif baseline_readers:
        fail("Independent baseline readers cannot stand in for an actual baseline experiment")
    return request


def _require_scoped_worked_route(request, frozen, truth, binding):
    """Supplemental G02/G06 cohorts cannot discharge an unrelated worked trace."""
    claimed = set(frozen.get("workedObservations", {}))
    claimed.update(eq.partition("/")[0] for eq in frozen.get("workedEquations", ()))
    claimed.intersection_update({"D05", "D08", "D09", "D10"})
    if not claimed:
        return
    if (len(claimed) != 1 or not isinstance(binding, dict) or not isinstance(truth, dict)
            or binding.get("fixture") not in claimed):
        fail("Worked measurements require their own actual enrolled native producer sequence")
    fixture = binding["fixture"]
    from .checkpoint19_worked_fixtures import numerical_references
    if fixture == "D05":
        from .wp04_d05_qualification import SCHEMA as schema, _WORKED as worked, _METRICS as metrics
        key, scopes = "d05_attachments", ("wp04D05Admission", "wp04SharedMotion")
    elif fixture == "D08":
        from .wp04_d08_qualification import SCHEMA as schema, WORKED as worked, METRICS as metrics
        key, scopes = "d08_enrollment", ("wp04D08Enrollment", "wp04CharacterMedia")
    elif fixture == "D09":
        from .wp04_spatial_qualification import SCHEMAS, _WITNESSES, _OBSERVABLES
        schema, worked = SCHEMAS[fixture], _WITNESSES[fixture]
        metrics = {name: "G06/D09/" + name for name in _OBSERVABLES[fixture]}
        key, scopes = "d09_attachment", ("wp04D09Authority", "wp04D09BearingOriginals", "wp04SpatialAdmission")
    else:
        from .wp04_d10_qualification import SCHEMA as schema, _WORKED as worked, _METRICS as metrics
        key, scopes = "d10_attachments", ("wp04D10NativeEnrollment", "wp04D10Admission",
            "wp04ContinuousClearance", "wp04ContinuousMaterialContact", "wp04ContinuousModeCalibration",
            "wp04BrightnessMaterial", "wp04DecodedPlaybackAgreement", "wp04D10StyleCalibration")
    references = numerical_references(fixture)
    equations = {fixture + "/" + name for name in references}
    expected = {**metrics, **{eq: eq for eq in equations}}
    instruments = frozen.get("instruments", {})
    if (request.get("wp04Qualification") != schema or not isinstance(binding.get(key), dict)
            or any(not isinstance(truth.get(name), dict) for name in scopes)
            or frozen.get("fixtures") != [fixture] or frozen.get("gate") != ("G02" if fixture == "D08" else "G06")
            or frozen.get("workedObservations") != {fixture: worked}
            or set(frozen.get("observables", ())) != set(metrics)
            or set(frozen.get("workedEquations", ())) != equations or set(instruments) != set(expected)
            or any(instruments[name].get("kind") != "exact" or instruments[name].get("identity") != metric
                   for name, metric in expected.items())
            or truth.get("worked") != {fixture: references}):
        fail("Worked trace cannot substitute a generic operation, partial equation set or unrelated instrument", fixture=fixture)
    if fixture == "D09":
        from .wp04_d09_axis_trial import require_d09_authority
        require_d09_authority(binding, truth)


def validate_worked_request(request, frozen, *, truth=None):
    """Reconstruct the required stage/reader binding from the actual sealed
    request; do not allow a scenario label to replace the native sequence."""
    binding = request.get("wp04Scenario")
    _require_scoped_worked_route(request, frozen, truth, binding)
    normal_d15 = "D15" in frozen.get("fixtures", ())
    if binding is None:
        if normal_d15:
            fail("D15 normal gate cannot label a generic or partial trial as its actual prepared portable Motion")
        return None
    required={"fixture","stages","exports","readers","immutable_receivers"}
    if not isinstance(binding,dict) or not required<=set(binding)<=required|{"replacement_export","admitted_motion","d15_attachment","d05_attachments","d01_attachment","d08_enrollment","d19_attachments","d10_attachments","d09_attachment","d24_native","d15_complete","d24_local_edit","d08_clinical"}:
        fail("Malformed frozen WP04 worked request")
    compiled = compile_worked_scenario(**binding)
    fixture = compiled["fixture"]
    if fixture=="D08" and truth is not None:
        clinical=binding.get("d08_clinical")
        if clinical!=truth.get("wp04D08LearnedClinical"):
            fail("Joined clinical trial differs from its independently frozen Character and artwork admissions")
        if clinical is not None:
            from .wp04_d08_qualification import validate_d08_clinical
            enrolled=truth.get("wp04D08Enrollment")
            if (not isinstance(enrolled,dict) or not isinstance(enrolled.get("scope"),dict)
                    or enrolled.get("learnedClinical")!=clinical):
                fail("Joined clinical trial requires the same independently frozen original canonical K01 scope")
            validate_d08_clinical(clinical,enrolled["scope"])
    if normal_d15:
        from .wp04_spatial_qualification import require_normal_d15_enrollment
        require_normal_d15_enrollment(request,frozen,truth,binding)
    if fixture == "D10" and truth is not None:
        d10_spatial_scopes(truth)
    if fixture=="D24" and truth is not None and binding.get("d24_local_edit")!=truth.get("wp04D24LocalEditSupport"):
        fail("D24 signed ribbon-core selection differs from the independent edit-support criteria")
    profiles = {"D01": "E01", "D05": "E04", "D08": "K01", "D09": "E03", "D10": "E04", "D15": "K06", "D19": "E04", "D23":"K06", "D24": "E04"}
    if fixture not in frozen.get("fixtures", ()) or frozen.get("profile") != profiles[fixture]:
        fail("Worked scenario is not allocated to the actual derivative/fixture", fixture=fixture)
    if (compiled["experiment"] != request.get("experiments", {}).get("candidate")
            or compiled["outputObservations"] != request.get("outputObservations", {}).get("candidate")):
        fail("Frozen worked scenario was substituted after native stage binding", fixture=fixture)
    return compiled


def _frames(records, name):
    actual = records.get(name)
    if not isinstance(actual, dict):
        fail("Actual independently reopened output missing", output=name)
    frames = actual.get("decoded", {}).get("frames")
    if not isinstance(frames, list) or not frames:
        fail("Actual independently decoded frame list missing", output=name)
    return frames


def _clock(frames, count, duration, *, cadence=None):
    if count is not None and len(frames) != count:
        fail("Worked actual decoded frame count differs", expected=count, actual=len(frames))
    elapsed = Fraction(0)
    for frame in frames:
        delay = rational(frame.get("duration"))
        if delay <= 0 or cadence is not None and delay != cadence:
            fail("Worked actual frame duration differs from the frozen clock")
        if "timestamp" in frame and rational(frame["timestamp"]) != elapsed:
            fail("Worked actual presentation timestamp differs from its decoded accumulated clock")
        elapsed += delay
    if elapsed != duration:
        fail("Worked actual decoded clock does not end at the specified period")
    return [int(elapsed), len(frames)]


def _rgb_band(value):
    if (not isinstance(value, list) or len(value) != 3
            or any(not isinstance(channel, list) or len(channel) != 2
                   or any(type(v) is not int for v in channel)
                   or not 0 <= channel[0] <= channel[1] <= 255 for channel in value)):
        fail("D10 independent highlight evidence requires closed byte-channel bands")
    return value


def _bands_disjoint(first, second):
    return any(a[1] < b[0] or b[1] < a[0] for a, b in zip(first, second, strict=True))


def _d10_observe_highlight(records, reference, budget):
    """Sample actual independently decoded exports at independently frozen rays.

    Each format has its own exact sample schedule and byte-channel calibration.
    The ray/feature correspondence and the expected and excluded appearances
    come from evaluator-only truth, not producer metadata. This is a sampled
    export comparison, not a continuous mechanics or identity certificate.
    """
    names = ("apng", "ugoira", "video")
    if (not isinstance(reference, dict) or set(reference) != {"surfaceRole", "track", "exports"}
            or any(not isinstance(reference[key], str) or not reference[key].strip()
                   for key in ("surfaceRole", "track"))
            or not isinstance(reference["exports"], dict)
            or set(reference["exports"]) != set(names)):
        fail("D10 needs independently frozen painted track evidence for each export")
    observations = {}
    for name in names:
        frames = _frames(records, name)
        probes = reference["exports"][name]
        if not isinstance(probes, list) or len(probes) < 3 or len(probes) > len(frames):
            fail("D10 track must have distinct visible and occluded playback observations", output=name)
        # One probe per selected phase, sorted in actual playback order.
        previous, cursor, elapsed = -1, 0, Fraction(0)
        visible = occluded = 0
        for row in probes:
            budget.charge(work=1)
            if (not isinstance(row, dict)
                    or set(row) != {"frame", "time", "point", "visible", "expectedRgb", "excludedRgb"}
                    or type(row["frame"]) is not int or not previous < row["frame"] < len(frames)
                    or type(row["visible"]) is not bool):
                fail("D10 malformed or repeated independent paint observation", output=name)
            index = row["frame"]
            previous = index
            while cursor < index:
                budget.charge(work=1)
                elapsed += rational(frames[cursor]["duration"])
                cursor += 1
            if rational(row["time"]) != elapsed:
                fail("D10 paint evidence does not bind to actual exact presentation time", output=name, frame=index)
            frame = frames[index]
            width,height=frame["width"],frame["height"]
            point=row["point"]
            if (not isinstance(point,list) or len(point)!=2 or any(type(v) is not int for v in point)
                    or not 0<=point[0]<width or not 0<=point[1]<height):
                fail("D10 independent track coordinate is outside the actual decoded canvas",output=name,frame=index)
            expected, excluded = _rgb_band(row["expectedRgb"]), _rgb_band(row["excludedRgb"])
            if not _bands_disjoint(expected, excluded):
                fail("D10 independently frozen appearance does not distinguish highlight and occluder", output=name, frame=index)
            budget.charge(work=4)
            offset=4*(point[1]*width+point[0])
            rgba=frame.get("rgba")
            if isinstance(rgba,bytes) and len(rgba)==width*height*4:
                actual=rgba[offset:offset+4]
            else:
                projected=frame.get("wp04D10PaintPixel")
                if (not isinstance(projected,dict) or projected.get("offset")!=offset
                        or not isinstance(projected.get("rgba"),list) or len(projected["rgba"])!=4
                        or any(type(v) is not int or not 0<=v<=255 for v in projected["rgba"])):
                    fail("D10 bounded reader lost the actual scoped painted pixel",output=name,frame=index)
                actual=projected["rgba"]
            if actual[3]!=255 or any(not lo<=actual[k]<=hi for k,(lo,hi) in enumerate(expected)):
                fail("D10 actual exported paint differs at the independently tracked point", output=name, frame=index, visible=row["visible"])
            visible += row["visible"]
            occluded += not row["visible"]
        if visible < 2 or not occluded:
            fail("D10 independently tracked paint needs repeated visibility and measured occlusion", output=name)
        observations[name] = {"visible": visible, "occluded": occluded}
    return {"surfaceRole": reference["surfaceRole"], "track": reference["track"], "samples": observations}


def _d24_point(frame, point, budget):
    width, height = frame["width"], frame["height"]
    rgba = frame.get("rgba")
    if (not isinstance(point, list) or len(point) != 2 or any(type(v) is not int for v in point)
            or not 0 <= point[0] < width or not 0 <= point[1] < height):
        fail("D24 independent feature point falls outside actual decoded RGBA")
    index = point[1]*width + point[0]
    budget.charge(work=4)
    if rgba is not None:
        if len(rgba) != width*height*4:
            fail("D24 actual decoded frame has a different canvas")
        return index, tuple(rgba[index*4:index*4+4])
    value = frame.get("wp04SampledRgba",{}).get(str(index))
    if not isinstance(value,list) or len(value)!=4 or any(type(v) is not int or not 0<=v<=255 for v in value):
        fail("D24 independent retained readback lacks its frozen pixel", pixel=index)
    return index, tuple(value)


def d24_frame_projection(reader_requests, truth, budget):
    """Build the frozen bounded D24 output inspection without exposing truth to E04."""
    names=("apng","ugoira")
    mode="d24-protected-and-sampled/1"
    values=[reader_requests[name].get("retainFrames") for name in names]
    if values == [None,None]:
        return None
    if values != [mode,mode]:
        fail("D24 bounded projection must apply to both actual lossless exports")
    reference = (truth or {}).get("wp04FlatMotionProbes")
    if not isinstance(reference,dict):
        fail("D24 bounded decode requires its separately frozen motion probes")
    probes={0:[]}
    def add(k, point):
        if type(k) is not int or not 0<=k<120 or not isinstance(point,list) or len(point)!=2 or any(type(v) is not int for v in point):
            fail("D24 independent bounded projection has an invalid sample position")
        probes.setdefault(k,[]).append(point)
    for role, schedule in (("hair",((0,0),(10,6),(30,-6))),("ribbon",((0,0),(15,4),(45,-4)))):
        row=reference.get(role)
        if not isinstance(row,dict) or not isinstance(row.get("axis"),list) or len(row["axis"])!=2 or any(type(v) not in (int,float) or not -1<=v<=1 for v in row["axis"]):
            fail("D24 independent bounded projection lacks a finite chart direction")
        if not isinstance(row.get("tip"),list) or len(row["tip"])!=2 or any(type(v) is not int for v in row["tip"]):
            fail("D24 independent bounded projection lacks a chart tip")
        for frame, shift in schedule:
            add(frame,row.get("anchor"))
            add(frame,[v+round(shift*a) for v,a in zip(row["tip"],row["axis"],strict=True)])
    reveal=reference.get("reveal")
    if not isinstance(reveal,dict):
        fail("D24 independent bounded projection lacks an occlusion ray")
    add(0,reveal.get("point"))
    add(reveal.get("frame"),reveal.get("point"))
    from .wp04_d24_registered_paint import d24_registered_paint_reference
    color_reference=d24_registered_paint_reference(truth)
    if color_reference is not None:
        for probe in color_reference["probes"]:
            add(probe["frame"],probe["point"])
    from .wp04_d24_temporal_witness import projector as temporal_projector, temporal_reference, paint_projector
    temporal=temporal_reference(truth)
    temporal_readback=temporal_projector(temporal,False,budget) if temporal is not None else None
    reappearing=paint_projector(temporal,False,budget) if temporal is not None else None
    @contextmanager
    def open_projection(previous):
        original=_frames(previous,"edited-plate")[0]
        mask_frame=_frames(previous,"motion-mask")[0]
        extent=(original["width"],original["height"])
        if extent!=(1600,2400):
            fail("D24 bounded projection requires the exact original flat canvas")
        with reserved(budget, extent[0]*extent[1]):
            mask=_mask(mask_frame,extent,budget)
            def capture(index, frame):
                if (frame["width"],frame["height"])!=extent or protected_pixels(original,frame,mask,budget)["verdict"]!="true":
                    fail("D24 actual lossless decoded frame changed protected plate pixels",frame=index)
                sampled={}
                for point in probes.get(index,()):
                    offset, rgba = _d24_point(frame,point,budget)
                    sampled[str(offset)]=list(rgba)
                return {**{k:v for k,v in frame.items() if k!="rgba"},
                        "wp04SampledRgba":sampled,"wp04ProtectedPreserved":True,
                        **({"wp04TemporalMarks":temporal_readback(index,frame),
                            "wp04ReappearingPaintRgba":reappearing(index,frame)} if temporal_readback is not None else {})}
            yield capture
    return lambda identity, previous: open_projection(previous) if identity in names else None


def _d24_observe_motion_probes(plate, frames, mask, reference, budget):
    """Distinguish both independently localized Motion phases from arbitrary edits."""
    if len(frames) != 120 or len(mask) != plate["width"]*plate["height"]:
        fail("D24 motion probes require the actual six-second frame roster and full edit mask")
    if not isinstance(reference, dict) or set(reference) != {"hair", "ribbon", "reveal", "nativeWindowsPointer"}:
        fail("D24 requires independently frozen feature rays for both Motion files and disocclusion")
    observed = {}
    # Positive then negative peak (native frame k represents k/20 seconds).
    phases = {"hair": ((10, 6), (30, -6)), "ribbon": ((15, 4), (45, -4))}
    for role, samples in phases.items():
        row = reference[role]
        if (not isinstance(row, dict) or set(row) != {"anchor", "tip", "axis", "anchorRgba", "tipRgba"}
                or not isinstance(row["axis"], list) or len(row["axis"]) != 2
                or any(type(v) not in (int, float) or not -1 <= v <= 1 for v in row["axis"])
                or not math.isclose(math.hypot(*row["axis"]), 1., rel_tol=0., abs_tol=1e-12)):
            fail("D24 invalid independently frozen motion-feature coordinate frame", role=role)
        anchor_i, anchor_ink = _d24_point(plate, row["anchor"], budget)
        tip_i, tip_ink = _d24_point(plate, row["tip"], budget)
        if (anchor_i == tip_i or not mask[tip_i] or not isinstance(row["anchorRgba"], list)
                or not isinstance(row["tipRgba"], list)
                or any(type(v) is not int for v in row["anchorRgba"] + row["tipRgba"])
                or list(anchor_ink) != row["anchorRgba"] or list(tip_ink) != row["tipRgba"]
                or not anchor_ink[3] or not tip_ink[3]):
            fail("D24 selected actual plate does not match independently recorded feature evidence", role=role)
        for k, shift in ((0, 0), *samples):
            destination = [v + round(shift*axis) for v, axis in zip(row["tip"], row["axis"], strict=True)]
            index, ink = _d24_point(frames[k], destination, budget)
            if (not mask[index] or ink != tip_ink
                    or _d24_point(frames[k], row["anchor"], budget)[1] != anchor_ink):
                fail("D24 actual decoded feature travel or fixed attachment differs", role=role, frame=k)
            if shift and _d24_point(plate, destination, budget)[1] == tip_ink:
                fail("D24 independently frozen feature ray cannot distinguish static and moved paint", role=role, frame=k)
        observed[role] = {"sampledTipExcursionsPixels": [[index, shift] for index, shift in samples],
                          "actualFixedAnchorAtSamples": True}
    reveal = reference["reveal"]
    if (not isinstance(reveal, dict) or set(reveal) != {"frame", "point", "occludedRgba"}
            or type(reveal["frame"]) is not int or not 0 < reveal["frame"] < len(frames)
            or not isinstance(reveal["occludedRgba"], list)
            or any(type(v) is not int for v in reveal["occludedRgba"])):
        fail("D24 disocclusion requires a separately frozen source occlusion ray")
    index, occluded = _d24_point(plate, reveal["point"], budget)
    _, revealed = _d24_point(frames[reveal["frame"]], reveal["point"], budget)
    if (not mask[index] or list(occluded) != reveal["occludedRgba"]
            or _d24_point(frames[0], reveal["point"], budget)[1] != occluded
            or not revealed[3] or revealed == occluded):
        fail("D24 actual decoded outputs did not reveal new paint on the independent occlusion ray")
    observed["reveal"] = {"actualFrame": reveal["frame"], "point": list(reveal["point"]),
                          "originalRgba": list(occluded), "revealedRgba": list(revealed)}
    return observed


def _d24_observe_native_reveal(native_state, frames, reveal, pointer, budget):
    """Bind the independently decoded reveal ray to real retained E04 provenance."""
    outcome = native_state["steps"]["animate"]["result"]
    windows = exact_pointer(outcome, pointer)
    if not isinstance(windows, list) or not 0 < len(windows) <= len(frames):
        fail("D24 needs the actual native artwork continuation roster")
    k = reveal["actualFrame"]
    x, y = reveal["point"]
    pixel_index = y*frames[k]["width"] + x
    end = 0
    witnessed = False
    for window in windows:
        budget.charge(work=1)
        if not isinstance(window, dict):
            fail("D24 artwork provenance is not an actual retained window")
        first, count = window.get("firstFrame"), window.get("frameCount")
        entries = window.get("artworkFrameProvenance")
        if (type(first) is not int or first != end or type(count) is not int
                or not 0 < count <= len(frames)-first or not isinstance(entries, list) or len(entries) != count):
            fail("D24 actual retained artwork provenance has a gap, overlap or missing frame")
        for index, row in enumerate(entries, first):
            budget.charge(work=1)
            if (not isinstance(row, dict) or type(row.get("frame")) is not int or row["frame"] != index
                    or row.get("schema") != "asterion.native-artwork-frame-provenance/1"
                    or row.get("completionIsCanonicalObservation") is not False):
                fail("D24 actual frame provenance failed native scope or overclaimed canonical evidence", frame=index)
            if index != k:
                continue
            uncovered = row.get("firstNewlyUncovered")
            count_uncovered = row.get("newlyUncoveredPixels")
            pairs = row.get("revealedMaterialWitnesses")
            if not isinstance(pairs, list):
                fail("D24 frame has no typed newly visible material roster")
            matched = False
            for witness in pairs:
                budget.charge(work=1)
                if (isinstance(witness, dict) and type(witness.get("pixelIndex")) is int
                        and witness["pixelIndex"] == pixel_index and witness.get("completionWasGenerated") is True):
                    matched = True
            witnessed = matched or (type(uncovered) is int and uncovered == pixel_index
                                    and type(count_uncovered) is int and count_uncovered > 0)
        end += count
    if end != len(frames) or not witnessed:
        fail("D24 independently decoded reveal does not match the actual native inferred-completion witness", frame=k)
    return {"actualRetainedArtworkFrames": end, "revealMatchedNativeInferredWitness": True}


def _mask(frame, extent, budget):
    width, height = extent
    if (frame["width"], frame["height"]) != extent or len(frame["rgba"]) != width*height*4:
        fail("Independent mask canvas differs from the actual plate")
    result = bytearray(width*height)
    raw = memoryview(frame["rgba"])
    for start in range(0, len(result), 65536):
        stop = min(start+65536, len(result))
        budget.charge(work=(stop-start)*4)
        for index in range(start, stop):
            r,g,b,a = raw[index*4:index*4+4]
            if r != g or r != b or r not in (0,255) or a != 255:
                fail("Independent mask is not an opaque binary source partition")
            result[index] = r
    return result


def _vector(value):
    if not isinstance(value, (list, tuple)) or len(value) != 3 or any(type(v) not in (int,float) or not math.isfinite(v) for v in value):
        fail("Independent D09 metric frame must use finite three-dimensional coordinates")
    return tuple(map(float,value))


def _dot(a,b):
    return sum(x*y for x,y in zip(a,b,strict=True))


def _sub(a,b):
    return tuple(x-y for x,y in zip(a,b,strict=True))


def _cross(a,b):
    return (a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0])


def _unit(a):
    length=math.hypot(*a)
    if not math.isfinite(length) or length<=0:
        fail("Independent D09 metric axis is degenerate")
    return tuple(x/length for x in a)


def _number(value, name, *, positive=False):
    if type(value) not in (int,float) or not math.isfinite(value) or positive and value<=0:
        fail("D09 requires actual finite independently frozen metric parameters", field=name)
    return float(value)


def _component(decoded, pose, name, budget):
    if not isinstance(name,str) or not name:
        fail("D09 requires an independently named component")
    document=decoded["document"]
    active={row["node"] for row in pose["primitives"]}
    matches=[i for i in active if document["nodes"][i].get("name")==name]
    if len(matches)!=1:
        fail("Independently decoded active geometry does not identify a unique required part", component=name)
    rows=[row for row in pose["primitives"] if row["node"]==matches[0]]
    if not rows:
        fail("D09 actual component has no decoded primitives", component=name)
    for row in rows:
        budget.charge(work=1)
        if row.get("mode")!=4 or not isinstance(row.get("actualPositions"),list) or not isinstance(row.get("actualIndices"),list):
            fail("D09 actual triangle geometry not retained by the independent reader")
        if not row["actualIndices"] or len(row["actualIndices"])%3 or any(type(i) is not int or not 0<=i<len(row["actualPositions"]) for i in row["actualIndices"]):
            fail("D09 actual decoded triangle incidence is invalid")
        budget.charge(work=len(row["actualIndices"]))
    return matches[0],rows


def _d09_editable_uv(rows, budget):
    for row in rows:
        bank = row.get("actualTextureCoordinates")
        if not isinstance(bank, dict) or not bank:
            fail("D09 editable component has no actual independently decoded texture chart")
        available = False
        for observed in bank.values():
            budget.charge(work=1)
            if (not isinstance(observed, dict) or not isinstance(observed.get("wireSha256"), str)
                    or len(observed["wireSha256"]) != 64):
                fail("D09 actual editable UV chart has no decoded coordinate identity")
            available |= (observed.get("actualTriangles") == len(row["actualIndices"])//3
                          and observed.get("collapsedTriangles") == 0)
        if not available:
            fail("D09 actual independently decoded UVs collapse triangles of an editable counterpart")



def _projected_triangle_distance(points):
    def cross(a,b): return a[0]*b[1]-a[1]*b[0]
    a,b,c=points
    edges=((a,b),(b,c),(c,a))
    area=cross(_sub(b,a),_sub(c,a))
    signs=[cross(_sub(v,u),tuple(-x for x in u)) for u,v in edges]
    if area!=0 and (all(x>=0 for x in signs) if area>0 else all(x<=0 for x in signs)):
        return 0.
    distance=math.inf
    for u,v in edges:
        delta=_sub(v,u); denominator=_dot(delta,delta)
        t=max(0.,min(1.,-_dot(u,delta)/denominator)) if denominator else 0.
        distance=min(distance,math.hypot(*(x+t*y for x,y in zip(u,delta,strict=True))))
    return distance


def _radial_clearance(decoded, pose, truth, budget):
    outer,outer_rows=_component(decoded,pose,truth["outerComponent"],budget)
    inner,inner_rows=_component(decoded,pose,truth["innerComponent"],budget)
    _d09_editable_uv(outer_rows, budget)
    if outer==inner:
        fail("D09 actual pin and eyelet are not independently editable parts")
    axis=_unit(_vector(truth["axisDirection"])); origin=_vector(truth["axisOriginMetres"])
    helper=tuple(float(i==min(range(3),key=lambda j:abs(axis[j]))) for i in range(3))
    u=_unit(_cross(axis,helper)); v=_cross(axis,u)
    def project(p):
        displacement=_sub(_vector(p),origin)
        return _dot(displacement,u),_dot(displacement,v)
    outer_radius=math.inf; inner_radius=0.
    for row in outer_rows:
        positions,indices=row["actualPositions"],row["actualIndices"]
        for i in range(0,len(indices),3):
            budget.charge(work=128)
            outer_radius=min(outer_radius,_projected_triangle_distance([project(positions[j]) for j in indices[i:i+3]]))
    for row in inner_rows:
        for index in row["actualIndices"]:
            budget.charge(work=48)
            inner_radius=max(inner_radius,math.hypot(*project(row["actualPositions"][index])))
    minimum=_number(truth["minimumRadialClearanceMetres"],"minimumRadialClearanceMetres",positive=True)
    clearance=outer_radius-inner_radius
    if minimum<0.003 or not math.isfinite(clearance) or clearance<minimum:
        fail("D09 actual re-imported triangle clearance is below the controlling .003m minimum", clearance=clearance)
    return clearance


def _hinge_edit(decoded, before, after, truth, budget):
    if (before["scene"]!=after["scene"] or before["animation"]!=after["animation"] or before["time"]!=after["time"]
            or not after["independentEditApplied"] or before["independentEditApplied"]):
        fail("D09 needs an independently edited pose of the same active scene and animation sample")
    edits=after.get("independentEditNodes")
    joint=truth.get("joint")
    if (not isinstance(joint,str) or not joint or not isinstance(edits,list) or len(edits)!=1
            or not isinstance(edits[0],dict) or edits[0].get("name")!=joint
            or type(edits[0].get("node")) is not int or edits[0].get("active") is not True
            or edits[0].get("activeNameMatches")!=1 or edits[0].get("properties")!=["rotation"]):
        fail("D09 independent edit must rotate the actual uniquely named active hinge node")
    joint_node=edits[0]["node"]
    axis=_unit(_vector(truth["independentWorldAxis"])); origin=_vector(truth["independentWorldAxisOriginMetres"])
    angle=_number(truth["editRadians"],"editRadians")
    tolerance=_number(truth["maximumDecodedPoseErrorMetres"],"maximumDecodedPoseErrorMetres",positive=True)
    minimum=_number(truth["minimumRealPinMovementMetres"],"minimumRealPinMovementMetres",positive=True)
    if angle==0:
        fail("D09 independent edit must actually move the retained joint")
    co,si=math.cos(angle),math.sin(angle)
    maximum_error=maximum_movement=0.
    for role, name in (("fixed",truth["fixedComponent"]),("moving",truth["pinComponent"])):
        old_id,old=_component(decoded,before,name,budget)
        new_id,new=_component(decoded,after,name,budget)
        _d09_editable_uv(old, budget)
        _d09_editable_uv(new, budget)
        if old_id==joint_node or old_id!=new_id or len(old)!=len(new):
            fail("D09 must drive the retained component through its distinct hinge, not directly edit the mesh")
        for a,b in zip(old,new,strict=True):
            if (a["primitive"]!=b["primitive"] or a["actualIndices"]!=b["actualIndices"]
                    or a["actualTextureCoordinates"]!=b["actualTextureCoordinates"]
                    or len(a["actualPositions"])!=len(b["actualPositions"])):
                fail("D09 edit changed the independently reopened topology or editable UV chart")
            budget.charge(work=len(a["actualIndices"]))
            for p,q in zip(a["actualPositions"],b["actualPositions"],strict=True):
                budget.charge(work=96)
                if role=="fixed":
                    if p!=q:
                        fail("D09 independent hinge edit moved the protected plate")
                    continue
                displacement=_sub(_vector(p),origin); orthogonal=_cross(axis,displacement)
                along=_dot(axis,displacement)*(1-co)
                expected=tuple(origin[k]+co*displacement[k]+si*orthogonal[k]+along*axis[k] for k in range(3))
                error=math.hypot(*_sub(q,expected))
                maximum_error=max(maximum_error,error); maximum_movement=max(maximum_movement,math.hypot(*_sub(p,q)))
    if maximum_error>tolerance or maximum_movement<minimum:
        fail("D09 actual independent edit does not articulate the correct retained region")
    return {"maximumDecodedPoseErrorMetres":maximum_error,"actualPinMovementMetres":maximum_movement,"protectedPlateUnchanged":True}


def d10_spatial_scopes(truth):
    """Both spatial proofs must observe the exact actual nonlinear solve path."""
    periodic = truth.get("wp04PeriodicDynamics")
    shared = periodic.get("nonlinearTimeline") if isinstance(periodic, dict) else None

    def pointer(value):
        return isinstance(value, str) and len(value) <= 4096 and (value == "" or value.startswith("/"))

    scopes = []
    for key in ("wp04ContinuousClearance", "wp04ContinuousMaterialContact"):
        scope = truth.get(key)
        if scope is not None and (
                not isinstance(scope, dict) or set(scope) != {"timeline", "geometry", "policy"}
                or not pointer(shared) or scope["timeline"] != shared
                or not pointer(scope["geometry"]) or not isinstance(scope["policy"], dict)):
            fail("D10 contact and clearance must bind the same actual coupled solve timeline", scope=key)
        scopes.append(scope)
    return tuple(scopes)


def _d10_timeline(value,budget,periods):
    if not isinstance(value,dict) or value.get("periodic") is not True:
        fail("D10 independent dynamics requested a nonperiodic native timeline")
    times=value.get("times")
    path=value.get("coordinatePath")
    if not isinstance(times,list) or len(times)<2 or not isinstance(path,dict):
        fail("D10 independent dynamics needs actual retained native keys")
    bindings,states,segments=(path.get(key) for key in ("bindings","states","segments"))
    if (path.get("interpolation")!="cubic-hermite" or not isinstance(bindings,list) or not bindings
            or not isinstance(states,list) or len(states)!=len(times)
            or not isinstance(segments,list) or len(segments)!=len(times)-1):
        fail("D10 actual native spatial dynamics has incomplete cubic-Hermite intervals")
    clocks=[]
    for index,key in enumerate(times):
        budget.charge(work=64+len(bindings)*2)
        clock=rational(key)
        if clocks and clock<=clocks[-1]:
            fail("D10 independent dynamics found non-increasing retained clock")
        if index:
            source=segments[index-1].get("sourceClock",{})
            if rational(source.get("start"))!=clocks[-1] or rational(source.get("end"))!=clock:
                fail("D10 actual subinterval does not bind to its retained source clock")
        clocks.append(clock)
        row=states[index]
        if (not isinstance(row,dict) or any(not isinstance(row.get(field),list) or len(row[field])!=len(bindings)
                or any(type(v) not in (int,float) or not math.isfinite(v) for v in row[field])
                for field in ("coordinates","velocity"))):
            fail("D10 actual retained native state lacks finite positions and derivatives")
    if clocks[0]!=0 or clocks[-1] not in periods:
        fail("D10 actual native continuous source clock has the wrong shared period")
    return clocks,states,bindings


def _d10_observe_dynamics(native,reference,budget,*,continuous_calibration=None):
    """Compare the solved waveform to independent analytic truth and native seam."""
    required={"linearStep","linearTimeline","nonlinearTimeline","modeIndex","breathIndex",
              "maximumPositionError","maximumVelocityError","maximumScaledSeam","scale"}
    if not isinstance(reference,dict) or set(reference)!=required:
        fail("D10 requires independently frozen linear calibration and coupled spatial timeline bindings")
    step=reference["linearStep"]
    if not isinstance(step,str) or not (step=="solve" or step.startswith("solve:")):
        fail("D10 calibration must come from an actual separately frozen solve-stage operation")
    linear=exact_pointer(native["steps"][step]["result"],reference["linearTimeline"])
    coupled=exact_pointer(native["steps"]["solve"]["result"],reference["nonlinearTimeline"])
    times,states,bindings=_d10_timeline(linear,budget,(2,6))
    _,coupled_states,coupled_bindings=_d10_timeline(coupled,budget,(6,))
    if len(times)<3 or not any(t%1 for t in times[1:-1]):
        fail("D10 independent calibration lacks any between-phase native sample")
    mode,breath=reference["modeIndex"],reference["breathIndex"]
    if (type(mode) is not int or type(breath) is not int or mode==breath or min(mode,breath)<0
            or max(mode,breath)>=len(bindings) or any(bindings[i].get("unit")!="m" for i in (mode,breath))):
        fail("D10 calibrated mode and breathing must address distinct actual metric native coordinates")
    q_limit=_number(reference["maximumPositionError"],"D10 independent metric position tolerance",positive=True)
    v_limit=_number(reference["maximumVelocityError"],"D10 independent metric rate tolerance",positive=True)
    omega=math.pi
    amplitude=2./math.hypot(40.-omega*omega,.7*omega)
    phase=math.atan2(.7*omega,40.-omega*omega)
    if q_limit >= min(.008, amplitude*math.cos(phase)) or v_limit >= min(.008*omega,amplitude*omega*math.sin(phase)):
        fail("D10 calibration cannot distinguish the actual periodic state from a zero start")
    max_q=max_v=0.
    for t,state in zip(times,states,strict=True):
        budget.charge(work=96)
        angle=omega*float(t)
        expected=((mode,amplitude*math.cos(angle-phase),-amplitude*omega*math.sin(angle-phase)),
                  (breath,.008*math.sin(angle),.008*omega*math.cos(angle)))
        for index,q,v in expected:
            max_q=max(max_q,abs(state["coordinates"][index]-q))
            max_v=max(max_v,abs(state["velocity"][index]-v))
    if max_q>q_limit or max_v>v_limit:
        fail("D10 actual calibrated retained motion differs from independent periodic displacement or velocity")
    seam_limit=_number(reference["maximumScaledSeam"],"D10 independent full-state seam tolerance",positive=True)
    scale=reference["scale"]
    # Two scales per dimension, since position and velocity have distinct units.
    if not isinstance(scale,list) or len(scale)!=len(coupled_bindings):
        fail("D10 independent nonlinear seam scales must cover the actual coupled states")
    first,last=coupled_states[0],coupled_states[-1]
    budget.charge(work=64+len(coupled_bindings)*4)
    if (first.get("outgoingVelocity",first["velocity"])!=first["velocity"]
            or last.get("outgoingVelocity",last["velocity"])!=last["velocity"]):
        fail("D10 actual coupled periodic path has an undeclared seam impulse")
    error=0.
    for index,limits in enumerate(scale):
        budget.charge(work=64)
        if not isinstance(limits,list) or len(limits)!=2:
            fail("D10 independent nonlinear seam requires both metric and rate scales")
        for field,size in zip(("coordinates","velocity"),limits,strict=True):
            size=_number(size,"D10 independent nonlinear seam scale",positive=True)
            error=max(error,abs(last[field][index]-first[field][index])/size)
    if error>seam_limit:
        fail("D10 actual coupled position and velocity do not close on the original six-second clock")
    q0,v0=states[0]["coordinates"][mode],states[0]["velocity"][mode]
    qz,vz=states[-1]["coordinates"][mode],states[-1]["velocity"][mode]
    result = {"actualCalibratedMaxPositionError":max_q,"actualCalibratedMaxVelocityError":max_v,
              "actualCoupledMaximumScaledSeam":error,"actualCoupledCoordinates":len(coupled_bindings),
              "linear_mode_amplitude_phase":[math.hypot(q0,v0/math.pi),math.atan2(v0/math.pi,q0)],
              "mode_endpoint_state":[q0,v0,qz,vz]}
    if continuous_calibration is not None:
        from .wp04_d10_mode_enclosure import observe_retained_calibration
        result["actualContinuousCalibratedDynamics"] = observe_retained_calibration(
            linear, times, states, bindings, (mode, breath), continuous_calibration, budget)
    return result


def _d08_unchanged_except(left, right, editable, budget, path=(), depth=0):
    """Compare actual native media while admitting only explicit control coordinates."""
    budget.charge(work=1)
    if path in editable:
        return
    if depth > 64 or type(left) is not type(right):
        fail("D08 editable native study structure or protected data changed", path=list(path))
    if isinstance(left, dict):
        if left.keys() != right.keys():
            fail("D08 protected native study fields changed", path=list(path))
        for key in left:
            _d08_unchanged_except(left[key],right[key],editable,budget,(*path,key),depth+1)
    elif isinstance(left, list):
        if len(left) != len(right):
            fail("D08 protected native study topology changed", path=list(path))
        for index,(a,b) in enumerate(zip(left,right,strict=True)):
            _d08_unchanged_except(a,b,editable,budget,(*path,index),depth+1)
    elif left != right:
        fail("D08 protected native study value changed", path=list(path))


def _d08_cubic_x(native, path_index, command_index, parameter):
    try:
        path = native["paths"][path_index]
        commands = path["commands"]
        command = commands[command_index]
        start = commands[command_index-1]
        controls = [start["point"], command["control1"], command["control2"], command["point"]]
    except (KeyError,IndexError,TypeError):
        fail("D08 has no actual independently editable cubic")
    if command.get("op") not in ("C","cubic") or start.get("op") in ("close","Z"):
        fail("D08 frozen clinical locator does not address the actual cubic")
    if any(not isinstance(point,list) or len(point)!=2 or
           any(type(value) not in (int,float) or not math.isfinite(value) for value in point) for point in controls):
        fail("D08 actual clinical curve contains an invalid control")
    a,b,c,d = (point[0] for point in controls)
    t = parameter
    z = 1.-t
    return path.get("id"), math.fsum((z**3*a,3*z*z*t*b,3*z*t*t*c,t**3*d))


def _d08_observe_media(before, after, reference, budget):
    """Resolve actual query records, never values written into the proposal."""
    selectors = ("featureId","coordinate","uncertainty","side","orientation","chartFrame",
                 "attachment","attachmentPolicy","mesh","clinical","clothed","occlusion")
    if (not isinstance(reference,dict) or set(reference)!={"pointers","clinicalPath","clinicalCommand",
            "clinicalParameter","tolerance","clinicalTolerancePixels"} or not isinstance(reference["pointers"],dict)
            or set(reference["pointers"])!=set(selectors)):
        fail("D08 needs independently frozen actual Character feature, mesh and study selectors")
    paths = reference["pointers"]
    # Fingerprints of digested snapshots or caller-authored summaries cannot
    # stand in for these actual selected query records.
    for field in selectors:
        location = paths[field]
        if not isinstance(location,str) or not location.startswith("/records/"):
            fail("D08 selection must address an actual native query record", field=field)
    old = lambda field: exact_pointer(before,paths[field])
    new = lambda field: exact_pointer(after,paths[field])
    epsilon = _number(reference["tolerance"],"D08 independent chart tolerance",positive=True)
    clinical_epsilon = _number(reference["clinicalTolerancePixels"],"D08 independently calibrated clinical tolerance",positive=True)
    if epsilon > 1e-4 or clinical_epsilon > 1.8:
        fail("D08 frozen tolerance does not resolve the actual worked edit")
    def near(value, expected):
        return type(value) in (int,float) and math.isfinite(value) and math.isclose(value, expected, rel_tol=0.,abs_tol=epsilon)
    for field in ("featureId","orientation","chartFrame"):
        if not isinstance(old(field),str) or not old(field) or old(field)!=new(field):
            fail("D08 exact feature identity, anatomical frame or orientation changed", field=field)
    if (old("side")!="left" or new("side")!="left" or not near(old("coordinate"),.20)
            or not near(new("coordinate"),.32) or not all(near(getter("uncertainty"),.03) for getter in (old,new))):
        fail("D08 visible and occluded correspondences must use the authorized left-shoulder chart edit")
    policy = old("attachmentPolicy")
    _d08_unchanged_except(policy,new("attachmentPolicy"),set(),budget)
    if not isinstance(policy,dict):
        fail("D08 original native chart attachment policy unavailable")
    endpoints,corners = policy.get("endpointChartCoordinates"),policy.get("orderedEdgeCorners")
    if (not isinstance(endpoints,list) or len(endpoints)!=2 or not all(near(a,b) for a,b in zip(endpoints,(.1,.5),strict=True))
            or not isinstance(corners,list) or len(corners)!=2 or not all(type(c) is int and 0<=c<3 for c in corners)
            or corners[0]==corners[1] or policy.get("feature")!=old("featureId")):
        fail("D08 actual independent attachment uses a different original chart")
    mesh = old("mesh")
    _d08_unchanged_except(mesh,new("mesh"),set(),budget)
    triangle = policy.get("triangle")
    if not isinstance(mesh,dict) or mesh.get("units")!="m" or mesh.get("frame")!=policy.get("frame"):
        fail("D08 attachment policy is not tied to the actual mesh frame")
    faces=mesh.get("faces")
    if (not isinstance(faces,list) or type(triangle) is not int or not 0<=triangle<len(faces)
            or not isinstance(faces[triangle],list) or len(faces[triangle])!=3 or faces[triangle]!=policy.get("triangleVertices")):
        fail("D08 original oriented face does not correspond to the retained locator")
    observed_weights = []
    for getter in (old,new):
        locator = getter("attachment")
        w=(getter("coordinate")-endpoints[0])/(endpoints[1]-endpoints[0])
        if (not isinstance(locator,dict) or locator.get("kind")!="triangle-barycentric"
                or locator.get("triangle")!=triangle or not isinstance(locator.get("barycentric"),list)
                or len(locator["barycentric"])!=3):
            fail("D08 native mesh attachment is not an oriented original-triangle locator")
        actual=locator["barycentric"]
        if not (near(actual[corners[0]],1.-w) and near(actual[corners[1]],w) and near(actual[3-sum(corners)],0.)):
            fail("D08 actual attachment weights do not locate the authorized chart coordinate")
        observed_weights.append(actual[corners[1]])
    _d08_unchanged_except(old("attachment"),new("attachment"),{("barycentric",)},budget)
    path, command, t = reference["clinicalPath"],reference["clinicalCommand"],reference["clinicalParameter"]
    if (type(path) is not int or path<0 or type(command) is not int or command<1 or type(t) not in (int,float) or not 0.<=t<=1.):
        fail("D08 independent clinical locator needs one actual authored cubic parameter")
    clinical_a,clinical_b=old("clinical"),new("clinical")
    path_a,x_before=_d08_cubic_x(clinical_a,path,command,t)
    path_b,x_after=_d08_cubic_x(clinical_b,path,command,t)
    allowed={("paths",path,"commands",command,field) for field in ("control1","control2","point")}
    allowed.add(("paths",path,"commands",command-1,"point"))
    if "studyConstruction" in clinical_b:
        if clinical_b["studyConstruction"].get("checks",{}).get("valid") is not True:
            fail("D08 actual clinical study construction lacks its independent constraint witness")
    _d08_unchanged_except({k:v for k,v in clinical_a.items() if k!="studyConstruction"},
                          {k:v for k,v in clinical_b.items() if k!="studyConstruction"},allowed,budget)
    if (not path_a or path_a!=path_b or abs(x_before-112.)>clinical_epsilon
            or abs(x_after-119.2)>clinical_epsilon or abs((x_after-x_before)-7.2)>clinical_epsilon):
        fail("D08 actual independent clinical curve does not realize the revised 119.2 px anchor")
    clothed_a,clothed_b=old("clothed"),new("clothed")
    _d08_unchanged_except({k:v for k,v in clothed_a.items() if k!="studyOcclusion"},
                          {k:v for k,v in clothed_b.items() if k!="studyOcclusion"},set(),budget)
    occlusion = new("occlusion")
    if clothed_b.get("studyOcclusion",occlusion)!=occlusion:
        fail("D08 frozen occlusion selector is not the witness attached to the actual clothed study")
    proof = occlusion.get("proof") if isinstance(occlusion,dict) else None
    if (not isinstance(proof,dict) or occlusion.get("feature")!=new("featureId") or occlusion.get("side")!="left"
            or occlusion.get("orientation")!=new("orientation") or occlusion.get("visible") is not False
            or proof.get("complete") is not True or proof.get("state")!="occluded-under-actual-opaque-study-paint"
            or proof.get("studyPixelsEdited") is not False or proof.get("visibleMarkInferred") is not False):
        fail("D08 clothed correspondence is not bound to independent opaque-garment evidence")
    # Bind the actual witness to this unchanged drawing and require real
    # ordered/layer-local evidence, not an arbitrary hidden boolean.
    layers=[]
    for layer in ("underlying","foreground"):
        row=proof.get(layer)
        native_paths=clothed_b.get("paths") if isinstance(clothed_b,dict) else None
        index=row.get("index") if isinstance(row,dict) else None
        if not isinstance(native_paths,list) or type(index) is not int or not 0<=index<len(native_paths) or native_paths[index].get("id")!=row.get("id"):
            fail("D08 occlusion witness names a layer that is not in the original clothed study")
        layers.append(index)
    point=proof.get("projectedNativePoint")
    patch=proof.get("coveredNativePixelPatch")
    if (not isinstance(point,list) or len(point)!=2 or
            not isinstance(patch,list) or len(patch)!=2 or layers[0]>=layers[1]):
        fail("D08 projected uncertainty does not bind to the unchanged clothed canvas")
    for value, interval, extent in zip(point,patch,("width","height"),strict=True):
        if (not isinstance(interval,list) or len(interval)!=2 or
                any(type(n) is not int for n in interval) or type(clothed_b.get(extent)) is not int or
                type(value) not in (int,float) or not 0<=interval[0]<=value<=interval[1]<clothed_b[extent]):
            fail("D08 clothed witness does not cover the actual projected point")
    return {"actualClinicalAnchorPixels":[x_before,x_after],"actualAttachmentWeights":observed_weights,
            "actualChartCoordinates":[old("coordinate"),new("coordinate")],"actualSideAfter":new("side"),
            "actualClothedMediaUnchanged":True,"actualOccludedPoint":point,"actualOcclusionFeature":occlusion["feature"]}


def observe_worked_scenario(fixture, native_state, records, budget, *, truth=None, sources=None):
    """Supplement separately owned evaluation with actual-byte observations.

    This observer cannot return product acceptance. Independent semantic,
    mechanics, learned quality and authority instruments still observe the
    actual complete native states and protected source records.
    """
    if fixture not in _RECIPES:
        fail("Unknown WP04 worked trace", fixture=fixture)
    if fixture == "D01":
        from .wp04_unfamiliar_character_observation import observe_unfamiliar_character
        report=observe_unfamiliar_character(native_state, records,(truth or {}).get("wp04UnfamiliarCharacter"),budget)
        enrolled=(truth or {}).get("wp04D01Enrollment")
        if enrolled is not None:
            from .wp04_d01_qualification import observe_d01_enrollment
            report=observe_d01_enrollment(native_state,records,report,enrolled,budget)
        return report
    if fixture == "D05":
        from .wp04_shared_motion_observation import observe_shared_motion
        return observe_shared_motion(native_state,(truth or {}).get("wp04SharedMotion"),budget,
                                     enrollment=(truth or {}).get("wp04D05Admission"))
    if fixture == "D08":
        enrolled=(truth or {}).get("wp04D08Enrollment")
        if enrolled is not None:
            from .wp04_d08_qualification import observe_d08_enrollment, observe_d08_clinical_trial
            report=observe_d08_enrollment(native_state,truth.get("wp04CharacterMedia"),enrolled,budget)
            clinical=truth.get("wp04D08LearnedClinical")
            if clinical is not None:
                report["actualLearnedClinicalArtwork"]=observe_d08_clinical_trial(native_state,records,clinical,budget)
            return report
        steps = native_state["steps"]
        before = steps["prior-closure"]["result"]
        mirror = steps["after-mirror-closure"]["result"]
        staged = steps["staged-closure"]["result"]
        after = steps["published-closure"]["result"]
        commit = steps["commit"]["observation"]
        bad_side = steps["mirror"]
        failed = bad_side["result"]
        if (bad_side["observation"].get("expectedFailureObserved") is not True
                or bad_side["observation"].get("actualCode")!=failed.get("actualError")
                or not any(tag in failed.get("message","").casefold() for tag in
                           ("marking-side","mirror","occluded-study","dependent-native-reconstruction"))):
            fail("D08 mirrored correction did not reach the actual wrong-side reconstruction rejection")
        stage = steps["stage"]["result"]
        patch_id = stage.get("patchId")
        if (stage.get("status")!="staged" or stage.get("published") is not False
                or not isinstance(patch_id,str) or not patch_id
                or patch_id!=steps["commit"]["result"].get("patchId",steps["commit"]["result"].get("operation"))):
            fail("D08 publication did not consume the actual independently reconciled atomic candidate")
        if before != mirror or before != staged or before.get("revision") == after.get("revision"):
            fail("Worked Character staging/mirror changed the canonical closure or publication did not")
        if commit.get("previousRevision") != before.get("revision") or commit.get("publishedRevision") != after.get("revision"):
            fail("Worked Character publication is not bound to the actual reopened revision")
        old, history = steps["before"]["result"], steps["history"]["result"]
        # These are actual historical-query records, not values copied from
        # the proposed patch. The instrument also examines the independent
        # media/role observations and complete canonical dependency graph.
        if (old.get("revision") != before["revision"] or history.get("revision") != before["revision"]
                or old.get("complete") is not True or history.get("complete") is not True
                or not old.get("records") or old["records"] != history.get("records")):
            fail("D08 original revision cannot reproduce the actual prior queried content")
        published = steps["after"]["result"]
        if published.get("revision") != after["revision"] or published.get("complete") is not True:
            fail("D08 actual final query is not bound to the committed revision")
        media = _d08_observe_media(old,published,(truth or {}).get("wp04CharacterMedia"),budget)
        return {"canonicalRevisionBefore": before["revision"], "canonicalRevisionAfter": after["revision"],
                "originalClosureRetainedBeforePublication": True, "actualHistoricalQueryUnchanged": True,
                "actualCrossMediaEdit": media}
    if fixture == "D09":
        adverse = native_state["steps"]["adverse"]
        rejection = adverse.get("observation", {})
        outcome = adverse.get("result", {})
        failure = outcome.get("actualError")
        if (failure != "E_EVIDENCE" or rejection.get("actualCode") != failure
                or rejection.get("expectedFailureObserved") is not True
                or "radial clearance" not in outcome.get("message", "").casefold()):
            fail("D09 adverse radial-clearance candidate was not actually rejected")
        observed = {}
        for name in _OUTPUTS[fixture]:
            artifact = records.get(name, {})
            decoded = artifact.get("decoded", {})
            poses = decoded.get("poses")
            if decoded.get("decoder") != "asterion.independent-glb/1" or not isinstance(poses, list) or not poses or (name == "reconstructed-glb" and len(poses) < 2):
                fail("Worked geometry needs independently decoded native GLB poses and the reconstruction edit", output=name)
            observed[name] = {"sha256": artifact["sha256"], "decodedPoseCount": len(poses)}
        # The producer never receives these independently frozen component
        # selectors/axis/thresholds. Actual posed geometry comes from GLB
        # accessors, transforms and skinning, not its stated dimensions.
        reference = (truth or {}).get("wp04Geometry")
        if not isinstance(reference,dict) or not isinstance(reference.get("clearance"),dict) or not isinstance(reference.get("hinge"),dict):
            fail("D09 requires separately frozen actual geometry and hinge intervention truth")
        constructed=records["constructed-glb"]["decoded"]
        reconstructed=records["reconstructed-glb"]["decoded"]
        if len(constructed["poses"])<1 or constructed["poses"][0]["independentEditApplied"]:
            fail("D09 original radial clearance needs the independently reopened unedited asset")
        clearance=_radial_clearance(constructed,constructed["poses"][0],reference["clearance"],budget)
        hinge=_hinge_edit(reconstructed,reconstructed["poses"][0],reconstructed["poses"][1],reference["hinge"],budget)
        from .wp04_depth_observation import observe_depth_reconstruction, observe_hidden_alternatives
        from .wp04_fem_observation import observe_d09_field_crossing
        from .wp04_radial_rejection_observation import observe_d09_radial_rejection
        from .wp04_glb_surface_topology import observe_d09_surfaces
        worked=truth or {}
        if "wp04D09BearingOriginals" in worked:
            from .wp04_d09_bearing_observation import observe_original_bearing
            hinge["measuredBearingOriginals"]=observe_original_bearing(
                native_state,worked["wp04D09BearingOriginals"],reference["hinge"],budget,sources)
        depth=worked.get("wp04DepthReconstruction")
        depth_report=observe_depth_reconstruction(native_state,reconstructed,depth,budget,sources=sources)
        depth_report["actualHiddenAlternatives"]=observe_hidden_alternatives(
            native_state,worked.get("wp04HiddenDepthAlternatives"),depth["captures"],budget,depth_report=depth_report)
        result={"geometry":observed,"actualRadialClearanceMetres":clearance,"actualEditableReimport":hinge,
                "actualAdverseRejection":failure,"actualIndependentDepthReconstruction":depth_report,
                "actualIndependentFEMCrossing":observe_d09_field_crossing(
                    native_state,reconstructed,worked.get("wp04FEMFieldCrossing"),budget),
                "actualIndependentRadialIntervention":observe_d09_radial_rejection(
                    native_state,worked.get("wp04D09BracketAdverse"),budget),
                "actualIndependentSurfaceTopology":observe_d09_surfaces(
                    records,worked.get("wp04SurfaceTopology"),budget)}
        if "wp04D09Authority" in worked:
            from .wp04_d09_axis_trial import observe_d09_authority
            result["actualConstructedBracket"]=observe_d09_authority(native_state,constructed,worked,budget)
        radial=result["actualIndependentRadialIntervention"]
        result["radial_clearances_metres"]=[clearance,radial["actualAdverseRadiusMetres"]-radial["actualPreservedShaftRadiusMetres"]]
        result["depth_point_metres"]=depth_report["actualWorkedBackProjectionMetres"]
        result["surface_crossing_metres"]=result["actualIndependentFEMCrossing"]["actualIsoCrossingMetres"][:1]
        return result
    if fixture == "D10":
        clock = {}
        for name in ("apng", "ugoira", "video"):
            frames = _frames(records, name)
            # The video samples exactly 30fps. APNG can use the same
            # rational cadence; Ugoira's milliseconds distribute the
            # 1/30s error while preserving the exact six-second period.
            clock[name] = _clock(frames, 180 if name=="video" else None, Fraction(6), cadence=Fraction(1,30) if name=="video" else None)
            if name == "apng" and (len(records[name]["decoded"]["envelope"]["frames"]) != len(frames)
                                    or records[name]["decoded"]["envelope"]["plays"] != 0):
                fail("D10 actual APNG lacks its independently decoded loop control")
        highlight = _d10_observe_highlight(records, (truth or {}).get("wp04PaintedTrack"), budget)
        dynamics = _d10_observe_dynamics(native_state, (truth or {}).get("wp04PeriodicDynamics"), budget,
            continuous_calibration=(truth or {}).get("wp04ContinuousModeCalibration"))
        clearance, contact = d10_spatial_scopes(truth or {})
        if clearance is not None or contact is not None:
            actual = native_state["steps"]["solve"]["result"]
            locator = truth["wp04PeriodicDynamics"]["nonlinearTimeline"]
            timeline = exact_pointer(actual, locator)
            clocks,states,bindings = _d10_timeline(timeline,budget,(6,))
            if clearance is not None:
                from .wp04_continuous_observation import observe_spatial_separation
                dynamics["actualContinuousClearance"] = observe_spatial_separation(
                    exact_pointer(actual,clearance["geometry"]),clocks,states,bindings,clearance["policy"],budget)
            if contact is not None:
                from .wp04_continuous_observation import observe_spatial_contact
                dynamics["actualContinuousMaterialContact"] = observe_spatial_contact(
                    exact_pointer(actual,contact["geometry"]),clocks,states,bindings,contact["policy"],budget)
        result = {"period_frame_count": clock["video"], "actualPlaybackClocks": clock,
                  "actualSampledPaintedTrack": highlight, "actualNativePeriodicDynamics": dynamics,
                  "linear_mode_amplitude_phase":dynamics["linear_mode_amplitude_phase"],
                  "mode_endpoint_state":dynamics["mode_endpoint_state"]}
        material=(truth or {}).get("wp04BrightnessMaterial")
        if material is not None:
            from .wp04_d10_qualification import observe_brightness_material
            observed=observe_brightness_material(native_state,material,budget)
            result["actualNativeBrightnessMaterial"]=observed
            result["brightness_endpoint_state"]=observed["actualEndpointState"]
        agreement = (truth or {}).get("wp04DecodedPlaybackAgreement")
        if agreement is not None:
            from .wp04_d10_playback_agreement import observe_decoded_playback
            result["actualDecodedPlaybackAgreement"] = observe_decoded_playback(records, agreement, budget)
        enrolled=(truth or {}).get("wp04D10NativeEnrollment")
        if enrolled is not None:
            from .wp04_d10_native_trial import observe_d10_native_trial
            result["actualNativeSignedStylePlayback"]=observe_d10_native_trial(native_state,records,enrolled,
                truth.get("wp04D10StyleCalibration"),truth["wp04PaintedTrack"],budget)
        return result
    if fixture == "D15":
        from .wp04_motion_fit_observation import observe_motion_acquisition
        prepared=(truth or {}).get("wp04PreparedD15Motion")
        result=observe_motion_acquisition(native_state,(truth or {}).get("wp04MotionAcquisition"),budget,
                                          enrollment=prepared,receiving_state_pointer=(truth or {}).get("wp04D15ReceiverStatePointer"))
        complete=(truth or {}).get("wp04D15Complete")
        if complete is not None:
            from .wp04_d15_complete_qualification import observe
            result["actualCompleteMotion"]=observe(native_state,records,complete,prepared,budget)
        return result
    if fixture == "D19":
        from .wp04_replacement_observation import observe_motion_replacement
        report=observe_motion_replacement(native_state,(truth or {}).get("wp04MotionReplacement"),budget)
        enrolled=(truth or {}).get("wp04D19Enrollment")
        if enrolled is not None:
            from .wp04_d19_qualification import observe_d19_enrollment
            report=observe_d19_enrollment(native_state,report,enrolled,budget)
        return report
    if fixture=="D23":
        from .wp04_d23_seed_observation import observe_d23_seed
        return observe_d23_seed(native_state,records,truth,budget)
    extent = (1600, 2400)
    originals = {}
    for name in ("original-plate", "editable-mask", "semantic-mark-mask", "motion-mask", "edited-plate"):
        frames = _frames(records, name)
        if len(frames) != 1 or (frames[0]["width"], frames[0]["height"]) != extent:
            fail("D24 needs the actual flat 1600x2400 plate/mask/output", output=name)
        originals[name] = frames[0]
    for name in ("new-flat", "unclipped-flat"):
        frames = _frames(records, name)
        if len(frames) != 1 or min(frames[0]["width"], frames[0]["height"]) <= 0:
            fail("D24 creation did not yield an actual nonempty still image", output=name)
    original, edited = originals["original-plate"], originals["edited-plate"]
    pixel_index = 600*extent[0]+400
    with reserved(budget, extent[0]*extent[1]*4):
        editable = _mask(originals["editable-mask"], extent, budget)
        mark = _mask(originals["semantic-mark-mask"], extent, budget)
        motion = _mask(originals["motion-mask"], extent, budget)
        budget.charge(work=len(mark)*6)
        if not any(editable) or all(editable) or not any(motion) or all(motion) or not any(mark) or all(mark) or editable[pixel_index] or motion[pixel_index]:
            fail("D24 actual independent mask does not establish protected/editable/mark domains")
        for index in range(len(mark)):
            if index % 65536 == 0:
                budget.charge(work=min(65536, len(mark)-index))
            if mark[index] and (editable[index] or motion[index] or original["rgba"][index*4+3] != 255):
                fail("D24 independent mark is not visible in the protected original")
        protected = list(original["rgba"][pixel_index*4:pixel_index*4+4])
        if protected != [28,44,72,255]:
            fail("D24 protected source pixel differs from the worked fixture")
        edit_check = protected_pixels(original, edited, editable, budget)
        if edit_check["verdict"] != "true" or original["rgba"] == edited["rgba"]:
            fail("D24 edit changed protected pixels or did not make an actual local change")
        apng, ugoira = _frames(records, "apng"), _frames(records, "ugoira")
        if len(records["apng"]["decoded"]["envelope"]["frames"]) != 120 or records["apng"]["decoded"]["envelope"]["plays"] != 0:
            fail("D24 actual APNG lacks its independently decoded loop control")
        _clock(apng, 120, Fraction(6), cadence=Fraction(1,20))
        _clock(ugoira, 120, Fraction(6), cadence=Fraction(1,20))
        differing = 0
        for a,b in zip(apng, ugoira, strict=True):
            if (a["width"], a["height"]) != extent or (b["width"], b["height"]) != extent:
                fail("D24 decoded animation changed the original flat canvas")
            if "rgba" in a and "rgba" in b:
                budget.charge(work=extent[0]*extent[1]*4)
                if a["rgba"] != b["rgba"]:
                    fail("D24 actual APNG and Ugoira playback pixels disagree")
                if protected_pixels(edited, a, motion, budget)["verdict"] != "true":
                    fail("D24 actual animated frame changed protected accepted plate pixels")
                differing += a["rgba"] != edited["rgba"]
            else:
                if ("rgba" in a or "rgba" in b or a.get("wp04ProtectedPreserved") is not True
                        or b.get("wp04ProtectedPreserved") is not True or not a.get("rgbaSha256")
                        or a.get("rgbaSha256") != b.get("rgbaSha256")
                        or a.get("wp04SampledRgba") != b.get("wp04SampledRgba")):
                    fail("D24 bounded actual lossless readback lacks matching protected pixels or independent sample identity")
                differing += a["rgbaSha256"] != edited["rgbaSha256"]
        if not differing:
            fail("D24 decoded animation contains no actual temporal movement")
        motion_reference = (truth or {}).get("wp04FlatMotionProbes")
        motion_probes = _d24_observe_motion_probes(edited, apng, motion, motion_reference, budget)
        motion_probes["actualInferredProvenance"] = _d24_observe_native_reveal(
            native_state, apng, motion_probes["reveal"], motion_reference["nativeWindowsPointer"], budget)
        from .wp04_d24_registered_paint import d24_registered_paint_reference, observe_d24_registered_paint
        view_reference=d24_registered_paint_reference(truth)
        if view_reference is not None:
            motion_probes["actualRegisteredPaint"]=observe_d24_registered_paint(native_state,apng,ugoira,edited,motion,
                motion_reference["nativeWindowsPointer"],view_reference,budget,source_sha256=records["edited-plate"].get("sha256"))
        from .wp04_flat_motion_execution_observation import observe_flat_motion_execution
        motion_probes["actualNativeDependencyScope"] = observe_planar_dependency_scope(native_state,budget)
        motion_probes["actualNativeExecution"] = observe_flat_motion_execution(
            native_state, records["edited-plate"].get("sha256"), motion_reference,
            (truth or {}).get("wp04FlatMotionExecution"), budget)
    result={"plate_extent_pixels": list(extent), "protected_pixel_rgba": protected,
            "period_frame_count": [sum(rational(frame["duration"]) for frame in apng).numerator, len(apng)],
            "frame_milliseconds": [int(rational(frame["duration"])*1000) for frame in apng],
            "localEdit": edit_check, "actualFramesDifferingFromAcceptedPlate": differing,
            "decodedApngUgoiraPixelEquality": all("rgba" in frame for frame in apng),
            "decodedApngUgoiraFullPixelSha256Match": all("rgba" not in frame for frame in apng),
            "actualProtectedPixelsPreserved": True,
            "actualSampledMotionProbes": motion_probes}
    enrolled=(truth or {}).get("wp04D24Enrollment")
    if enrolled is not None:
        from .wp04_d24_qualification import observe_d24_enrollment
        result.update(observe_d24_enrollment(native_state, records, result, enrolled,truth,budget))
    return result
