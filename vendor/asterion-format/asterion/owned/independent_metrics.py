"""Construct real file-owned acceptance instruments for existing derivatives.

Selectors and measurement policy are frozen into the owning native closure.
The host still supplies independently held truth and actual decoded product
observations through NativeIndependentInstrument. No expected result, media,
trained evaluator or acceptance evidence is manufactured by this constructor.
"""
from __future__ import annotations

from copy import deepcopy
import math

from .contracts import OwnedFault
from .resolver_native import const, record


MEASURES = frozenset({"numeric", "sequence-edits", "canonical-set", "point-samples", "protected-rgba",
    "waveform", "spectral-window", "acoustic-decay", "acoustic-arrivals", "voice-periodicity", "voice-recognition-edits",
    "stem-additivity", "assertions", "owner-review", "selective-text-edits", "writing-commitments", "writing-global-consistency", "process-observation",
    "d25-intervention-lattice", "kinematic-constraints", "musical-motif-structure", "recognition-instance-relations"})


def fail(message, **details):
    raise OwnedFault("invalid_instrument", message, **details)


def pointer(value):
    if not isinstance(value, str) or value and not value.startswith("/"):
        fail("An independent selector must be an exact JSON pointer")
    index = 0
    while index < len(value):
        if value[index] == "~":
            if index + 1 == len(value) or value[index + 1] not in "01":
                fail("An independent selector contains an invalid pointer escape")
            index += 2
        else:
            index += 1


def positive(specification, field, *, integral=False, zero=False):
    value = specification.get(field)
    if type(value) not in ((int,) if integral else (int, float)) or not math.isfinite(value) or value < 0 or value == 0 and not zero:
        fail("An independent measurement bound must be explicit and finite", field=field)
    return value


def validate(specification):
    if not isinstance(specification, dict) or specification.get("schema") != "asterion.independent-measurement/1":
        fail("A concrete independent measurement requires its actual policy schema")
    spec = deepcopy(specification)
    if spec.get("measure") not in MEASURES or spec.get("kind") not in {"exact", "empirical"}:
        fail("The selected independent algorithm or observation kind is unavailable")
    if not all(isinstance(spec.get(key), str) and 0 < len(spec[key]) <= 1024 for key in ("metric", "observationScope")):
        fail("Each independent instrument needs its frozen metric and precise observation scope")
    maximum = positive(spec, "maximumElements", integral=True)
    if spec["measure"]=="voice-recognition-edits":
        if (spec.get("voiceRecognitionDomain"),spec.get("tokenization")) not in {
                ("text","unicode-scalars"),("text","whitespace-words"),("phones","literal-tokens")} or not all(
                isinstance(spec.get(key),str) and 0<len(spec[key])<=1024 for key in ("recognizerNamespace","recognizerRevision")):
            fail("Independent speech error needs a pinned recognizer and an explicit text or phone measurement")
        if "artifactSha256Pointer" in spec:
            binding = spec["artifactSha256Pointer"]
            pointer(binding)
            if (not binding or not binding.startswith(("/conventional/", "/native_state/steps/", "/independentVisual/"))
                    or not binding.endswith("/sha256") or binding.startswith("/native_state/steps/")
                    and (len(binding.split("/")) < 6 or binding.split("/")[4] != "result")):
                fail("Generated speech recognition must bind to actual decoded audio, not the requested words")
    checks = positive(spec, "maximumChecks", integral=True)
    pointer(spec.get("actual"))
    pointer(spec.get("truth"))
    if spec["kind"] == "exact":
        positive(spec, "maximumLoss", zero=True)
        if spec["measure"] in {"canonical-set", "protected-rgba", "assertions", "owner-review", "selective-text-edits", "writing-commitments", "writing-global-consistency"} and spec["maximumLoss"] != 0:
            fail("Exact set, protected-content and invariant gates permit no failed required observation")
    else:
        positive(spec, "lossNormalization")
    measure = spec["measure"]
    if measure == "recognition-instance-relations":
        policy = spec.get("scorePolicy")
        if policy == "acquired-mask-calibration":
            from .identification import require_calibration
            calibration = require_calibration(spec.get("maskCalibration"), "independent-mask-observation")
            for name in ("temperature", "offset", "probability_threshold"):
                value = calibration.get(name)
                if type(value) not in (int, float) or not math.isfinite(value):
                    fail("Recognition observation needs the exact finite acquired score calibration", field=name)
            if calibration["temperature"] <= 0 or not 0 < calibration["probability_threshold"] < 1:
                fail("Recognition score calibration has an invalid domain")
        elif policy != "unvalidated-logit-sigmoid" or "maskCalibration" not in spec or spec["maskCalibration"] is not None:
            fail("Recognition requires an explicit acquired calibration or an explicitly unvalidated raw-score policy")
        if (spec.get("quantity") not in {"instance-brier", "instance-and-pair-geometry"}
                or spec.get("correspondence") != "complete-minimum-upper-brier-dummy-assignment"):
            fail("Recognition requires its frozen full-instance assignment and explicit measured dimensions")
        for name in ("actual", "sourceSha256Pointer"):
            path = spec.get(name)
            pointer(path)
            if (not path or not path.startswith(("/conventional/", "/native_state/steps/", "/independentVisual/"))
                    or path.startswith("/native_state/steps/") and (len(path.split("/")) < 6 or path.split("/")[4] != "result")):
                fail("Recognition observations must select actual retained output and its original source", field=name)
        if not spec["sourceSha256Pointer"].endswith("/pixels/sourceSha256"):
            fail("Recognition masks must bind to the actual retained original image digest")
    if measure == "d25-intervention-lattice":
        actual = spec["actual"].split("/")
        if (spec["kind"] != "exact" or spec["maximumLoss"] != 0 or maximum < 8 or checks < 39
                or actual[:3] != ["", "native_state", "steps"] or len(actual) < 6
                or not actual[3] or actual[4] != "result"
                or actual[5:] not in (["population"], ["nativeState", "population"], ["result", "population"])
                or spec.get("d25Reference") not in ("masks", "carriers")):
            fail("D25 requires a full exact observation over the actual native production population")
        # These are the evaluator's *local* factor bindings and normalized
        # shared-form probes, never new mandatory canonical taxonomy leaves.
        formal = spec.get("d25Formal")
        if not isinstance(formal, dict) or set(formal) != {"botanical", "celestial", "ceremonial", "pngRoles"}:
            fail("Freeze the actual D25 outline, phase and hierarchy projections and matching PNG roles")
        identities, paths = set(), set()
        for role in ("botanical", "celestial", "ceremonial"):
            probe = formal[role]
            if not isinstance(probe, dict) or set(probe) != {"identity", "path", "minimumChange"}:
                fail("D25 needs each pinned factor identity, registered native coordinates and material threshold")
            pointer(probe["path"])
            path, identity = probe["path"], probe["identity"]
            if (not path or len(path) > 1024 or path in paths or not isinstance(identity, str)
                    or not 0 < len(identity) <= 1024 or identity in identities
                    or any(key in {"", "active", "bindings", "controls", "seed", "receipt", "conceptConstruction",
                                   "jointRoleConstruction", "validation", "integrationEvidence", "colour", "color", "palette"}
                           for key in path.split("/")[1:])):
                fail("D25 requires distinct projections of actual shared form, not participation metadata or cosmetics")
            positive(probe, "minimumChange")
            paths.add(path)
            identities.add(identity)
        roles = formal["pngRoles"]
        if (not isinstance(roles, list) or len(roles) != 3 or
                any(not isinstance(role, str) or not 0 < len(role) <= 1024 for role in roles) or len(set(roles)) != 3):
            fail("D25 needs the three independently named realization roles in candidate order")
    if measure == "process-observation":
        if (spec["kind"] != "exact" or spec["maximumLoss"] != 0
                or spec["actual"] != "/native_state/processObservation" or spec["truth"] != "/processObservation"):
            fail("Process acceptance requires the actual parent observation and its separately frozen process allocation")
    if measure in {"writing-commitments", "writing-global-consistency"} and not all(isinstance(spec.get(key),str) and 0<len(spec[key])<=1024
            for key in ("semanticObserverNamespace","semanticObserverRevision","semanticObserverMechanism")):
        fail("Independent Writing commitments need the exact owner, revision and mechanism of a separate observer")
    if measure == "writing-global-consistency":
        actual = spec["actual"]
        if (not actual.startswith(("/conventional/", "/native_state/steps/", "/independentVisual/"))
                or actual.startswith("/native_state/steps/") and (len(actual.split("/")) < 6 or actual.split("/")[4] != "result")):
            fail("Full-work Writing observations must come from actual completed outputs and a separate observer")
    if measure in {"kinematic-constraints", "musical-motif-structure"}:
        if not all(isinstance(spec.get(key), str) and 0 < len(spec[key]) <= 1024
                   for key in ("observerNamespace", "observerRevision", "observerMechanism")):
            fail("Structural measurements require a separately pinned observer of actual completed artifacts")
        actual = spec["actual"]
        if not actual.startswith(("/conventional/", "/native_state/steps/", "/independentVisual/")):
            fail("Structural measurements require independently decoded or actually executed observations")
        if actual.startswith("/native_state/steps/") and (len(actual.split("/")) < 6 or actual.split("/")[4] != "result"):
            fail("An observed structure cannot select a producer request or desired construction")
        binding = spec.get("artifactSha256Pointer")
        pointer(binding)
        if (not binding or not binding.startswith(("/conventional/", "/native_state/steps/", "/independentVisual/"))
                or not binding.endswith("/sha256")):
            fail("A structural observation must bind to the actual decoded or retained artifact digest")
        if binding.startswith("/native_state/steps/") and (len(binding.split("/")) < 6 or binding.split("/")[4] != "result"):
            fail("Artifact binding cannot select a producer request or desired construction")
        if spec.get("aggregation") not in {"mean", "maximum"}:
            fail("Structural aggregation is independently frozen before output observation")
        quantities = ({"distance", "speed", "joint-angle", "proportion", "relative-displacement", "signed-plane-distance"}
                      if measure == "kinematic-constraints" else {"pitch-contour", "onset-rhythm", "duration-rhythm"})
        if spec.get("quantity") not in quantities:
            fail("Each structural instrument measures one explicit spatial or musical dimension")
    if measure == "protected-rgba":
        if spec.get("sampleFormat", "rgba8") not in ("rgba8", "rgba16", "rgba16-expanded"):
            fail("Protected pixels require a frozen exact integer RGBA sample domain")
        if "requireColorAuthority" in spec and type(spec["requireColorAuthority"]) is not bool:
            fail("Protected source color authority must be an explicit Boolean policy")
    if "d25BlindPngRoles" in spec:
        roles = spec["d25BlindPngRoles"]
        if (measure != "owner-review" or spec.get("requireBlinded") is not True
                or not isinstance(roles, list) or len(roles) != 3 or maximum < 3 or checks < 3
                or any(not isinstance(role, str) or not 0 < len(role) <= 1024 for role in roles)
                or len(set(roles)) != 3):
            fail("D25 requires three independently frozen, distinct blinded PNG output roles")
    if measure == "owner-review":
        from uuid import UUID
        try:
            UUID(spec["reviewerNamespace"])
        except (ValueError, KeyError, TypeError, AttributeError) as error:
            raise OwnedFault("invalid_instrument", "Actual reviewer requires its frozen independent namespace") from error
        keys = spec.get("reviewerKeys")
        if not isinstance(keys, list) or not 0 < len(keys) <= 16 or any(not isinstance(key, str) for key in keys) or len(set(keys)) != len(keys):
            fail("Owner review needs its independently frozen reviewer keys")
        for key in keys:
            if not isinstance(key, str) or len(key) != 64 or any(c not in "0123456789abcdef" for c in key):
                fail("Reviewer public keys are exact Ed25519 keys")
        if not all(isinstance(spec.get(key), str) and 0 < len(spec[key]) <= 256 for key in ("reviewerRole", "reviewCriterion")):
            fail("Owner review requires a precise role and criterion")
        if any(type(spec.get(key)) is not bool for key in ("requireBlinded", "requireNativeInspection")):
            fail("Review presentation requirements must be independently frozen")
        if spec["requireBlinded"] and spec["requireNativeInspection"]:
            fail("Use separate blinded output quality and native UX observations")
        if spec["kind"] == "empirical" and spec["lossNormalization"] != 1:
            fail("The frozen human rating range already normalizes its loss")
    if "d27FocalProof" in spec:
        proof = spec["d27FocalProof"]
        text = lambda value: isinstance(value, str) and 0 < len(value) <= 1024
        if (measure != "owner-review" or spec.get("kind") != "exact" or spec.get("requireNativeInspection") is not False
                or maximum < 2 or not isinstance(proof, dict)
                or set(proof) != {"studyStep", "rule", "themeNamespace", "themeRevision", "versions"}
                or any(not text(proof[key]) for key in ("studyStep", "rule", "themeNamespace", "themeRevision"))
                or not isinstance(proof["versions"], list) or len(proof["versions"]) != 2
                or any(not isinstance(row, dict) or set(row) != {"version", "artifact"}
                    or not text(row["version"]) or not text(row["artifact"]) for row in proof["versions"])
                or any(proof["versions"][0][key] == proof["versions"][1][key] for key in ("version", "artifact"))):
            fail("D27 needs a frozen native Theme study, mandatory rule, revision and two realized version artifact roles")
        try:
            UUID(proof["themeNamespace"])
        except (ValueError, TypeError, AttributeError) as error:
            raise OwnedFault("invalid_instrument", "D27 requires the exact Theme namespace") from error
        if len(proof["themeRevision"]) != 64 or any(c not in "0123456789abcdef" for c in proof["themeRevision"]):
            fail("D27 requires the exact Theme revision")
    if measure in {"numeric", "point-samples", "waveform", "acoustic-decay", "stem-additivity"}:
        positive(spec, "scale")
    if "actualComponents" in spec:
        if measure != "numeric" or spec["actual"] != "":
            fail("Actual component expressions belong only to independently selected numeric observations")
        components = spec["actualComponents"]
        if not isinstance(components, list) or not 0 < len(components) <= min(maximum, checks):
            fail("An independent component projection requires a nonempty bounded operand allocation")
        arity = {"values": 1, "count": 1, "difference": 2, "distance": 2, "ratio": 2,
                 "perspective-x": 4, "perspective-normalized-x": 3, "segment-triangle": 3}
        for component in components:
            if (not isinstance(component, dict) or set(component) != {"operation", "pointers"}
                    or not isinstance(component["operation"], str) or component["operation"] not in arity or not isinstance(component["pointers"], list)
                    or len(component["pointers"]) != arity[component["operation"]]):
                fail("An independent actual component must select its precise mathematical operands")
            for selected in component["pointers"]:
                pointer(selected)
                if not selected or not selected.startswith(("/native_state/steps/", "/conventional/", "/independentVisual/")):
                    fail("Independent component operands must be actual executed or decoded observations")
                if selected.startswith("/native_state/steps/") and (len(selected.split("/")) < 5 or selected.split("/")[4] != "result"):
                    fail("Independent native operands cannot select the producer request or expected state")
    if measure == "numeric" and spec.get("aggregation") not in {"mae", "rmse", "maximum"}:
        fail("Numerical aggregation must be fixed before observing results")
    if measure == "sequence-edits" and spec.get("tokenization") not in {"literal-tokens", "unicode-scalars", "whitespace-words"}:
        fail("Text or phonetic alignment requires its explicit independent tokenization")
    if measure == "point-samples" and positive(spec, "dimensions", integral=True) > 4:
        fail("Independent coordinate sampling supports one through four dimensions")
    if measure == "waveform":
        if positive(spec, "maximumLag", integral=True, zero=True) >= maximum or positive(spec, "minimumOverlap", integral=True) > maximum:
            fail("Acoustic alignment must stay within its admitted actual sample extent")
    if measure == "spectral-window":
        window = positive(spec, "windowSamples", integral=True)
        positive(spec, "magnitudeFloor")
        bins = spec.get("bins")
        if window > maximum or not isinstance(bins, list) or not 0 < len(bins) <= checks:
            fail("Independent spectral observations need a bounded unique frozen frequency grid")
        if any(type(index) is not int or not 0 <= index <= window // 2 for index in bins):
            fail("A spectral sample lies beyond its actual Nyquist grid")
        if len(set(bins)) != len(bins):
            fail("A frozen spectral grid cannot count one observation more than once")
    if measure == "stem-additivity":
        positive(spec, "channel", integral=True, zero=True)
    if measure == "acoustic-arrivals":
        positive(spec, "channel", integral=True, zero=True)
        if positive(spec, "maximumLag", integral=True) >= maximum // 2:
            fail("Arrival search must fit the independently admitted PCM")
        for field in ("lagScaleFrames", "levelScaleDb", "correlationScale", "minimumMeanSquare", "missingArrivalLoss"):
            positive(spec, field)
    if measure == "voice-periodicity":
        positive(spec, "channel", integral=True, zero=True)
        if positive(spec, "minimumHz") >= positive(spec, "maximumHz"):
            fail("The speech/singing F0 domain has ordered positive bounds")
        if positive(spec, "differenceThreshold") >= 1:
            fail("The normalized period difference threshold must be below one")
        for field in ("minimumVariance", "voicingMismatchLoss", "centsScale"):
            positive(spec, field)
    if measure == "acoustic-decay":
        positive(spec, "channel", integral=True, zero=True)
        positive(spec, "excludeInitialFrames", integral=True, zero=True)
        positive(spec, "minimumFitSamples", integral=True)
        positive(spec, "minimumEnergy")
        if positive(spec, "minimumFitR2") > 1:
            fail("Acoustic fit confidence cannot exceed one")
        start, end = spec.get("fitStartDb"), spec.get("fitEndDb")
        if any(type(x) not in (int, float) or not math.isfinite(x) for x in (start, end)) or not -90 <= end < start < 0:
            fail("The acoustic fit needs an independently frozen decay interval")
        bands = spec.get("bands")
        if not isinstance(bands, list) or not 0 < len(bands) <= checks:
            fail("Acoustic fit needs bounded independent bands")
        identities = set()
        for band in bands:
            if not isinstance(band, dict) or set(band) != {"lowHz", "highHz"}:
                fail("An acoustic band has exact frequency bounds")
            low, high = positive(band, "lowHz"), positive(band, "highHz")
            if low >= high or (low, high) in identities:
                fail("An acoustic band has ordered unique frequency bounds")
            identities.add((low, high))
    if measure == "assertions":
        rows = spec.get("checks")
        if not isinstance(rows, list) or not 0 < len(rows) <= checks:
            fail("An exact observation needs actual bounded independent predicates")
        for row in rows:
            if not isinstance(row, dict) or set(row) not in ({"actual", "truth", "relation"}, {"actual", "literal", "relation"}, {"actual", "otherActual", "relation"}):
                fail("Each exact predicate uses one independent expected source")
            pointer(row["actual"])
            if "truth" in row:
                pointer(row["truth"])
            if "otherActual" in row:
                pointer(row["otherActual"])
            if row["relation"] not in {"equal", "different", "less-or-equal", "greater-or-equal", "member", "exact-set"}:
                fail("The exact predicate has no native independent implementation")
    return spec


def compile_instrument(descriptor):
    if not isinstance(descriptor, dict) or set(descriptor) != {"operation", "specification", "export_policy", "max_input_bytes"}:
        fail("An independent instrument descriptor must contain its code policy, export authority and complete input grant")
    operation = descriptor["operation"]
    if not isinstance(operation, str) or not operation.startswith("evaluation.measure/") or len(operation) > 256 or any(char.isspace() for char in operation):
        fail("Independent exports use an exact named evaluation operation")
    maximum = positive(descriptor, "max_input_bytes", integral=True)
    if not isinstance(descriptor["export_policy"], dict):
        fail("Independent invocation needs an actual file-owner export policy")
    spec = validate(descriptor["specification"])
    from ..knowledge_providers import ordinary_contract
    contract = ordinary_contract("independent-measurement", operation, ["observation"], ["measurement"])
    body = record(measurement={"op": "independent.measure", "spec": const(spec),
        "request": {"op": "input", "path": "/observation"}})
    program = {"schema": "asterion.program/1", "numericPolicy": "strict-reference-v1", "functions": {}, "body": body}
    return {"operation": operation, "program": program, "contract": contract, "max_input_bytes": maximum,
        "export_policy": deepcopy(descriptor["export_policy"]), "metric": spec["metric"], "kind": spec["kind"],
        "observation_scope": spec["observationScope"], "request_role": "observation", "result_role": "measurement"}
