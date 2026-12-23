"""Independently reopened G11 K01 editable metric surface observations."""
from __future__ import annotations

from fractions import Fraction
import math

from .conformance import reserved
from .contracts import OwnedFault, digest


KIND = "g11CleanCharacter"
OUTPUT = "g11-independent-clean-character"
OPERATION = "character.geometry"
TRUTH = "g11CharacterSurface"


def _fail(message):
    raise OwnedFault("invalid_g11_clean_character", message)


def _token(value):
    return isinstance(value, str) and 0 < len(value) <= 256


def _sha(value):
    return isinstance(value, str) and len(value) == 64 and all(c in "0123456789abcdef" for c in value)


def _number(value):
    if (type(value) not in (int, float) or (type(value) is int and value.bit_length() > 53)
            or not math.isfinite(value)):
        _fail("Character ray coordinates and bounds must be finite native numbers")
    return Fraction(value)


def _vec(value):
    if not isinstance(value, list) or len(value) != 3:
        _fail("Character rays and native vertices need exactly three metric coordinates")
    return tuple(map(_number, value))


def validate_step(step, capture, producer):
    if (not isinstance(step, dict) or set(step) != {"id", "kind", "file", "created", "character"}
            or step["kind"] != KIND or step["file"] != producer
            or step["created"] != {"observedStep": capture, "pointer": ""}):
        _fail("Clean Character selects only its independently captured Creator output")
    scope = step["character"]
    if (not isinstance(scope, dict) or set(scope) not in ({"operation", "inputs", "rays", "maximumVertices", "maximumTriangles"},
                {"operation", "inputs", "rays", "maximumVertices", "maximumTriangles", "clinical"})
            or scope["operation"] != OPERATION
            or any(type(scope[key]) is not int or not 1 <= scope[key] <= 2**31 - 1
                   for key in ("maximumVertices", "maximumTriangles"))):
        _fail("Clean Character needs the ordinary geometry read and bounded editable mesh grant")
    inputs, rays = scope["inputs"], scope["rays"]
    if (not isinstance(inputs, dict) or set(inputs) != {"mesh"} or not _token(inputs["mesh"])
            or not isinstance(rays, list) or not 3 <= len(rays) <= 128):
        _fail("Clean Character needs an exact selected mesh and finite independent surface rays")
    unique = set()
    for ray in rays:
        if not isinstance(ray, dict) or set(ray) != {"origin", "direction", "until"}:
            _fail("Every independent ray needs an exact origin, direction and visible extent")
        origin, direction, until = _vec(ray["origin"]), _vec(ray["direction"]), _number(ray["until"])
        if not any(direction) or until <= 0:
            _fail("Independent rays must be directed and have positive extent")
        scale = next(abs(component) for component in direction if component)
        key = origin, tuple(component / scale for component in direction)
        if key in unique:
            _fail("The same directed ray cannot count as two independent observations")
        unique.add(key)
    if "clinical" in scope:
        from .g11_character_clinical import validate_scope
        validate_scope(scope["clinical"], inputs["mesh"])
    return scope


def validate_truth(truth, frozen, scope):
    truth = truth.get(TRUTH) if isinstance(truth, dict) else None
    if (not isinstance(truth, dict) or set(truth) != ({"evidence", "frame", "units", "constructionOriginals", "rays"}
                | ({"clinical"} if "clinical" in scope else set()))
            or not frozen.get("evidence") or truth["evidence"] != frozen["evidence"]
            or not _token(truth["frame"]) or truth["units"] != "m"):
        _fail("Clean Character needs independently frozen actual metric surface authority")
    samples, construction = truth["rays"], truth["constructionOriginals"]
    if (not isinstance(samples, list) or len(samples) != len(scope["rays"])
            or not isinstance(construction, list) or len(construction) > 65536
            or not all(_sha(original) for original in construction)):
        _fail("Character needs a distinct held-out original evidence roster")
    construction = set(construction)
    positives, clear, originals = 0, 0, set()
    for target, ray in zip(samples, scope["rays"], strict=True):
        if (not isinstance(target, dict) or set(target) != {"originalSha256", "firstHitInterval"}
                or not _sha(target["originalSha256"]) or target["originalSha256"] in construction):
            _fail("A Character ray needs independent original evidence, not a reconstruction input")
        originals.add(target["originalSha256"])
        bounds = target["firstHitInterval"]
        if bounds is None:
            clear += 1
            continue
        if not isinstance(bounds, list) or len(bounds) != 2:
            _fail("Each held-out ray must independently freeze an exact hit interval or clear-space observation")
        low, high = map(_number, bounds)
        if not 0 < low <= high <= _number(ray["until"]):
            _fail("Held-out Character surface interval lies outside its actual ray")
        positives += 1
    if positives < 2 or not clear or len(originals) < 2:
        _fail("Surface qualification needs positive and clear rays from at least two held-out originals")
    if "clinical" in scope:
        from .g11_character_clinical import validate_truth as validate_clinical_truth
        validate_clinical_truth(truth["clinical"], scope["clinical"], construction)
    return truth


def request(scope, revision):
    return {"method": "nativeInvoke", "operation": OPERATION, "revision": revision, "inputs": scope["inputs"]}


def _sub(a, b):
    return tuple(x-y for x, y in zip(a, b, strict=True))


def _cross(a, b):
    return (a[1]*b[2]-a[2]*b[1], a[2]*b[0]-a[0]*b[2], a[0]*b[1]-a[1]*b[0])


def _dot(a, b):
    return sum(x*y for x, y in zip(a, b, strict=True))


def _first(origin, direction, maximum, corners):
    a, b, c = corners
    ab, ac, ao = _sub(b, a), _sub(c, a), _sub(origin, a)
    q = _cross(direction, ac)
    determinant = _dot(ab, q)
    if determinant == 0:
        if _dot(ao, _cross(ab, ac)) == 0:
            # Distinct signed evidence may avoid coplanar rays. Never certify
            # clear space when an unresolved coplanar intersection is possible.
            _fail("Held-out ray is coplanar with an actual native triangle")
        return None
    u, r = _dot(ao, q), _cross(ao, ab)
    v, t = _dot(direction, r), _dot(ac, r)
    if determinant < 0:
        determinant, u, v, t = -determinant, -u, -v, -t
    if u < 0 or v < 0 or u + v > determinant or t <= 0 or t > maximum * determinant:
        return None
    return t / determinant


def capture_character(dispatched, scope, budget, namespace, revision):
    value = dispatched.get("result") if isinstance(dispatched, dict) else None
    mesh = scope["inputs"]["mesh"]
    if (not isinstance(value, dict) or value.get("mesh") != mesh or value.get("canonicalMutation") is not False
            or value.get("source") != {"namespace": namespace, "revision": revision, "object": mesh}
            or not isinstance(value.get("native"), dict)):
        _fail("Ordinary K01 must read its own exact signed selected geometry without mutation")
    native = value["native"]
    vertices, faces = native.get("vertices"), native.get("faces")
    if (not _token(native.get("frame")) or native.get("units") != "m"
            or not isinstance(vertices, list) or not 3 <= len(vertices) <= scope["maximumVertices"]
            or not isinstance(faces, list) or not 1 <= len(faces) <= scope["maximumTriangles"]):
        _fail("This Character trial requires actual editable native metric vertex and face buffers")
    # Per-operation bound uses the maximum binary64 exponent range, so no
    # fixture-selected numerical epsilon or arbitrary coordinate cutoff.
    with reserved(budget, 16384 + 2048 * len(vertices) + 4096 * len(scope["rays"])):
        budget.charge(work=64 * len(vertices) + 64 * len(scope["rays"]))
        resident = [_vec(vertex) for vertex in vertices]
        rays = [(_vec(ray["origin"]), _vec(ray["direction"]), _number(ray["until"])) for ray in scope["rays"]]
        nearest = [None] * len(rays)
        for face in faces:
            budget.charge(work=256 + 4096 * len(rays))
            if (not isinstance(face, list) or len(face) != 3
                    or any(type(i) is not int or not 0 <= i < len(vertices) for i in face) or len(set(face)) != 3):
                _fail("Selected K01 has malformed actual triangle incidence")
            corners = tuple(resident[i] for i in face)
            a, b, c = corners
            if not any(_cross(_sub(b, a), _sub(c, a))):
                _fail("Selected K01 has a degenerate metric triangle")
            for i, ray in enumerate(rays):
                t = _first(*ray, corners)
                if t is not None and (nearest[i] is None or t < nearest[i]):
                    nearest[i] = t
        # Decimal integer strings preserve the full exact dyadic predicate and
        # calculated non-dyadic hit ratio through the retained trial envelope.
        hits = [None if t is None else [str(t.numerator), str(t.denominator)] for t in nearest]
        budget.charge(output=sum(len(n) for hit in hits if hit for n in hit) + 1024)
    return {"mesh": mesh, "frame": native["frame"], "units": native["units"], "vertices": len(vertices),
            "triangles": len(faces), "rayDigest": digest(scope["rays"]), "firstPositiveHits": hits}


def _hit_ratio(value):
    if (not isinstance(value, list) or len(value) != 2
            or any(not isinstance(n, str) or not 1 <= len(n) <= 3000 or not n.isascii() or not n.isdigit()
                   or n.startswith("0") for n in value)):
        _fail("Retained Character hit lacks its exact positive rational parameter")
    return Fraction(*map(int, value))


def observe_retained(outcome, route, budget):
    row = outcome.native_state.get("steps", {}).get(route["clean"], {})
    created = outcome.native_state.get("steps", {}).get(route["capture"], {}).get("result", {})
    result, proof = row.get("result", {}), row.get("observation", {})
    revision = result.get("revision")
    actual, truth = result.get("characterObservation", {}), route["characterTruth"]
    scope = route["character"]
    hits = actual.get("firstPositiveHits")
    if (result.get("namespace") != route["namespace"] or revision != created.get("revision")
            or result.get("profile") != "K01" or result.get("sourceSha256") != created.get("sha256")
            or result.get("creatorActive") is not False or result.get("ordinaryReadOnlyOpening") is not True
            or proof.get("operation") != KIND or proof.get("source") != route["capture"] or proof.get("actualNativeDispatch") is not True
            or proof.get("requestDigest") != digest(request(scope, revision))
            or actual.get("mesh") != scope["inputs"]["mesh"] or actual.get("rayDigest") != digest(scope["rays"])
            or any(actual.get(key) != truth[key] for key in ("frame", "units"))
            or any(type(actual.get(key)) is not int or not floor <= actual[key] <= scope[ceiling]
                   for key, floor, ceiling in (("vertices", 3, "maximumVertices"), ("triangles", 1, "maximumTriangles")))
            or not isinstance(hits, list) or len(hits) != len(truth["rays"])):
        _fail("Retained K01 observation must match the independently reopened mesh and original rays")
    for hit, sample in zip(hits, truth["rays"], strict=True):
        budget.charge(work=4096)
        bounds = sample["firstHitInterval"]
        if (hit is None) != (bounds is None) or (hit is not None
                and not _number(bounds[0]) <= _hit_ratio(hit) <= _number(bounds[1])):
            _fail("Actual K01 first surface or clear-space observation differs from independent held-out evidence")
    extra = {}
    if "clinical" in scope:
        from .g11_character_clinical import observe_retained as observe_clinical_retained
        extra = {"independentClinicalLandmark": observe_clinical_retained(
            outcome, scope["clinical"], truth["clinical"], result.get("clinicalObservation"),
            proof.get("clinicalInvocations"), route["namespace"], revision, budget)}
    return {**result, "dispatch": proof, "independentEditableSurfaceEstablished": True,
            "completeCharacterIdentityOrAnatomyEstablished": False, **extra}
