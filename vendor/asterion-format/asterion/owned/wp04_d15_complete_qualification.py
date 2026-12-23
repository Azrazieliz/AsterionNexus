"""D15 Scope: independently exercise the actual complete portable panel Motion."""
from copy import deepcopy
from fractions import Fraction
import math

from .conformance import rational
from .contracts import OwnedFault, digest
from .native_experiments import exact_pointer
from .wp04_d15_hinge_authority import _spectrum, _value
from .wp04_d23_seed_observation import _loop_measure, validate_calibration

OUTPUT = "d15-generated-loop"
VARIATION = "motion.sample-variation"
VARIATION_REJECTION = "E_PREDICATE"
VARIATION_MARKERS = {
    "variation-outside": "signed amplitude scale or directed angular domain",
    "variation-hinge-bound": "complete-cycle authored angle envelope; not an endpoint-only check",
}
SECTIONS = {
    "overview": {"motion.identity", "motion.loops"}, "dynamics": {"motion.dynamics"},
    "interactions": {"motion.interactions"}, "variation": {"motion.variation"},
}
_TIMES = [[0, 1], [1, 8], [1, 4], [1, 2], [1, 1], [3, 2], [2, 1]]
_BOUNDS = ("minimumAmplitudeScale", "maximumAmplitudeScale", "maximumAbsoluteAngleRadians")


def fail(message):
    raise OwnedFault("incomplete_worked_fixture", "D15 complete portable K06: " + message)


def _token(value):
    return isinstance(value, str) and 0 < len(value) <= 1024


def _positive_number(value):
    return type(value) in (int, float) and 0 < value <= 2**31 and math.isfinite(value)


def validate_configuration(value):
    if (not isinstance(value, dict) or set(value) != {"driver", "loop", "variationBounds", "acceptedScale",
            "rejectedScale", "hingeRejectedScale", "calibration", "reader", "studyFrameCount"}
            or not all(_token(value[k]) for k in ("driver", "loop"))):
        fail("exact selected K06 driver/loop, amplitude graduation and independent actual decoder scope required")
    reader = value["reader"]
    if (not isinstance(reader, dict) or set(reader) != {"maximumBytes", "maximumPixels", "maximumFrames"}
            or any(type(n) is not int or not 1 <= n <= 2**31 for n in reader.values())
            or type(value["studyFrameCount"]) is not int or not 16 <= value["studyFrameCount"] <= reader["maximumFrames"]):
        fail("bounded complete independent generated APNG read is required")
    bounds = value["variationBounds"]
    if (not isinstance(bounds, dict) or set(bounds) != set(_BOUNDS) or not all(map(_positive_number, bounds.values()))
            or not all(_positive_number(value[k]) for k in ("acceptedScale", "rejectedScale", "hingeRejectedScale"))
            or not (bounds[_BOUNDS[0]] <= 1 < 1.05 <= value["acceptedScale"]
                    < value["hingeRejectedScale"] <= bounds[_BOUNDS[1]] < value["rejectedScale"])
            or not 0 < bounds[_BOUNDS[2]] < math.pi / 2):
        fail("variation must actually exceed nominal motion within the calibrated bound and reject a selected out-of-bound scale")
    validate_calibration(value["calibration"])
    return value


def extra_steps(configuration, enrollment):
    """These requests run only after Creator retirement on the freshly signed Motion."""
    b = validate_configuration(configuration)
    if not isinstance(enrollment, dict):
        fail("cannot validate pre-existing or detached Motion instead of the prepared native K06")
    ns, revision = enrollment["namespace"], enrollment["revision"]
    identity = {"namespace": ns, "revision": revision}
    def query(object_id):
        return {"method": "nativeQuery", "operation": "get", "kind": "objects", "id": object_id, "limit": 1, **identity}
    def step(tag, request, **fields):
        return {"id": "d15-" + tag, "file": "motion", "kind": "request", "request": request, **fields}
    loop_key = b["loop"].replace("~", "~0").replace("/", "~1")
    return [
        step("sections", {"method": "derivativeDescribe", "expected": revision, **identity}),
        step("motion-profile", query(enrollment["object"])),
        step("generated-loop", query({"observedStep": "d15-motion-profile", "pointer":
            "/records/0/payload/data/motion/loopObjects/" + loop_key}),
            artifacts=[{"id": OUTPUT, "pointer": "/records/0/payload"}]),
        step("variation", {"method": "nativeInvoke", "operation": VARIATION, **identity, "inputs": {
            "driver": b["driver"], "amplitudeScale": b["acceptedScale"], "times": deepcopy(_TIMES)}}),
        step("variation-outside", {"method": "nativeInvoke", "operation": VARIATION, **identity, "inputs": {
            "driver": b["driver"], "amplitudeScale": b["rejectedScale"], "times": deepcopy(_TIMES)}},
            expectedError=VARIATION_REJECTION),
        step("variation-hinge-bound", {"method": "nativeInvoke", "operation": VARIATION, **identity, "inputs": {
            # Neither clock sees the peak. The source must reject the entire
            # continuous law, not merely compare the nominated sample values.
            "driver": b["driver"], "amplitudeScale": b["hingeRejectedScale"], "times": [[0, 1], [2, 1]]}},
            expectedError=VARIATION_REJECTION),
    ], {OUTPUT: {"mediaTypes": ["image/apng"], **b["reader"]}}


def _envelope(steps, key, pin):
    entry = steps["d15-" + key]["result"]
    if any(entry.get(k) != pin[k] for k in ("namespace", "revision")):
        fail("actual ordinary selection crossed the enrolled signed Motion authority")
    return entry


def _sections(description, motion, loop_object, driver, pin, budget):
    if (description.get("profile") != "K06" or description.get("state") != "content-bound"
            or description.get("humanFacing") is not True or description.get("missing") != []
            or [row["id"] for row in description.get("sections", ())] != list(SECTIONS)):
        fail("actual K06 does not expose all four loaded native Motion sections")
    lookup = {}
    for section in description["sections"]:
        rows = section.get("cards", ())
        actual_roles={card["role"] for card in rows}
        optional={"motion.temporal.studies"} if section["id"]=="variation" else set()
        if section.get("loaded") is not True or not SECTIONS[section["id"]] <= actual_roles or not actual_roles <= SECTIONS[section["id"]]|optional:
            fail("actual section is missing operative inspection cards")
        for card in rows:
            budget.charge(work=64)
            if (not _token(card.get("id")) or card.get("id") in lookup or
                    any(card.get("handle", {}).get(k) != pin[k] for k in ("namespace", "revision")) or
                    card["handle"].get("object") != card["id"] or not isinstance(card.get("native"), dict) or not card["native"]):
                fail("section content is not tied to its exact actual signed role object")
            lookup[card["id"]] = card
    cards = {role: [card for card in lookup.values() if card["role"] == role]
             for roles in SECTIONS.values() for role in roles}
    loops = motion.get("loopObjects")
    if (not isinstance(loops, dict) or len(loops) < 2 or set(loops.values()) != {c["id"] for c in cards["motion.loops"]}
            or loop_object not in lookup):
        fail("Overview does not provide the signed actual representative Motion loop objects")
    candidates = [card["native"] for card in cards["motion.dynamics"] if card["native"].get("id") == driver]
    if (len(candidates) != 1 or loop_object not in candidates[0].get("demonstrations", ())
            or any(candidates[0].get(k) != motion["drivers"][driver].get(k) for k in (
                "basis", "offset", "harmonics", "period", "frame", "variationBounds"))
            or candidates[0].get("actions", {}).get("Inspect trajectory") != "motion.trace"):
        fail("Dynamics does not inspect the actual retained law and linked generated loop")
    if not any(card["native"].get("type") and card["native"].get("ports") for card in cards["motion.interactions"]):
        fail("Interactions has no operative role/port records")
    if not any(any(card["native"].get(k) for k in ("examples", "comparisons", "boundaryComparisons"))
               for card in cards["motion.variation"]):
        fail("Variation has no actual inspection alternatives or bound comparative content")
    return lookup[loop_object]["native"]


def observe(native, records, configuration, pin, budget):
    b = validate_configuration(configuration)
    steps = native["steps"]
    response = _envelope(steps, "motion-profile", pin)
    if (response.get("complete") is not True or len(response.get("records", ())) != 1
            or exact_pointer(response, "/records/0/id") != pin["object"]
            or exact_pointer(response, "/records/0/type") != "asterion:profile"):
        fail("actual signed portable Motion profile could not reopen")
    motion = exact_pointer(response, "/records/0/payload/data/motion")
    motion_driver = motion["drivers"][b["driver"]]
    if motion_driver.get("variationBounds") != b["variationBounds"]:
        fail("separately frozen amplitude bounds differ from the actual signed driver")
    loop_object = motion["loopObjects"][b["loop"]]
    media_card = _sections(_envelope(steps, "sections", pin), motion, loop_object, b["driver"], pin, budget)
    loop = _envelope(steps, "generated-loop", pin)
    loop_payload = exact_pointer(loop, "/records/0/payload")
    media = records.get(OUTPUT, {})
    provenance = loop_payload.get("provenance")
    acquired = sorted(pin["fitRoots"] + pin["selectionRoots"])
    if (loop.get("complete") is not True or len(loop.get("records", ())) != 1
            or exact_pointer(loop, "/records/0/id") != loop_object or loop_payload != media_card
            or any(media.get(k) != pin[k] for k in ("namespace", "revision"))
            or loop_payload.get("mime") != "image/apng" or not loop_payload.get("resource")
            or loop_payload.get("sha256") != media.get("sha256") or media.get("sha256") in acquired + pin["heldoutRoots"]
            or not isinstance(provenance, dict) or provenance.get("kind") != "generated-native-motion"
            or provenance.get("driver") != b["driver"] or sorted(provenance.get("sourceRoots", ())) != acquired
            or provenance.get("claimsCanonicalTruth") is not False
            or (provenance.get("measuredArticulation") or {}).get("armLengthsMetres") != [.30,.30]
            or (provenance.get("measuredArticulation") or {}).get("registeredTwoArmGeometry") is not True
            or provenance.get("sourceFittedProgramUnchanged") is not True
            or provenance.get("frames") != b["studyFrameCount"] or provenance.get("plays") != 0
            or rational(provenance.get("period")) != 2 or rational(provenance.get("exactFrameDelay")) != Fraction(2,b["studyFrameCount"])):
        fail("a copied original or unrelated native resource cannot stand in for the actual generated signed Motion demonstration")
    decoded=media.get("decoded",{}).get("frames",())
    if len(decoded)!=b["studyFrameCount"] or any(rational(frame["duration"])!=Fraction(2,b["studyFrameCount"]) for frame in decoded):
        fail("actual APNG stream does not preserve the independently frozen fitted study frame count and period")
    nominal = _spectrum(motion_driver, budget)
    loop_observation = _loop_measure(media, b["calibration"], budget, require_repeat=True,
        reopened_law=lambda seconds: _value(nominal, seconds / 2, budget)[0])
    warmed = _envelope(steps, "variation", pin)
    varied = warmed["result"]
    if (varied.get("driver") != b["driver"] or varied.get("scale") != b["acceptedScale"] or rational(varied.get("period")) != 2
            or varied.get("receiverModified") is not False or any(varied.get("source", {}).get(k) != pin[k]
                for k in ("namespace", "revision", "object"))):
        fail("variation did not actually consume its own exact signed immutable K06 law")
    samples = varied.get("samples")
    if not isinstance(samples, list) or len(samples) != len(_TIMES):
        fail("variation omitted exact off-grid and closing samples")
    errors = [0., 0.]
    observed_motion = []
    for row, specification in zip(samples, _TIMES, strict=True):
        time = rational(row["time"])
        value, = row["value"]
        rate, = row["derivative"]
        if time != rational(specification) or not all(type(v) in (float, int) and math.isfinite(v) for v in (value, rate)):
            fail("variation clock and finite derivative differ from the exact selected samples")
        q,dq,_ = _value(nominal, time / 2, budget)
        expected = nominal[0] + b["acceptedScale"] * (q - nominal[0])
        errors[0] = max(errors[0], abs(value - expected))
        errors[1] = max(errors[1], abs(rate - b["acceptedScale"] * dq))
        observed_motion.append((value, rate))
    maximum_angle = abs(nominal[0]) + b["acceptedScale"] * math.fsum(math.hypot(*term) for term in nominal[1].values())
    hinge = b["variationBounds"][_BOUNDS[2]]
    def hinge_angle(phase):
        return nominal[0] + b["hingeRejectedScale"] * (_value(nominal, phase, budget)[0] - nominal[0])
    seam=(observed_motion[0], observed_motion[-1])
    if (max(errors) > 1e-8 or maximum_angle > b["variationBounds"][_BOUNDS[2]] or any(
            abs(a-z) > 1e-8 for a,z in zip(*seam, strict=True))
            or abs(hinge_angle(Fraction(0))) >= hinge
            or max(abs(hinge_angle(phase)) for phase in (Fraction(1,4),Fraction(3,4))) <= hinge):
        fail("actual variation failed independent bounds or derivative/closure replay; the hinge probe must exceed the bound only between its samples")
    rejections={}
    rejection_requests={row["id"]:row["request"] for row in extra_steps(b,pin)[0] if "expectedError" in row}
    for key, marker in VARIATION_MARKERS.items():
        identity = "d15-" + key
        adverse = steps[identity]
        reason, failure = adverse["observation"], adverse["result"]
        # The portable interpreter transports the exact owned PredicateFailure,
        # not E_ASSERT. Bounds and hidden continuous extrema must fail at
        # their own different gates, not merely fail somewhere in dispatch.
        if (reason.get("actualNativeDispatch") is not True or reason.get("nativeRequestMethod") != "nativeInvoke"
                or reason.get("expectedFailureObserved") is not True or reason.get("actualCode") != VARIATION_REJECTION
                or failure.get("actualError") != VARIATION_REJECTION
                or not isinstance(failure.get("message"),str) or not failure["message"].endswith(marker)
                or reason.get("requestDigest") != digest(rejection_requests[identity])
                or (reason.get("sourceNamespace"), reason.get("sourceRevision")) != (pin["namespace"], pin["revision"])):
            fail("actual signed Motion did not reject the exact independently allocated amplitude or between-sample hinge predicate")
        rejections[key]=failure["actualError"]
    return {"actualSections": list(SECTIONS), "actualGeneratedLoopSha256": media["sha256"],
            "actualGeneratedLoop": loop_observation, "actualMaximumVariationErrorsRadiansAndRate": errors,
            "actualVariationSampleCount": len(samples), "actualVariationRejections": rejections}
