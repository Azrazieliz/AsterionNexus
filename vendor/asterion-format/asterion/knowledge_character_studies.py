"""Owned correction of independently authored Character drawings and colours.

The unknowns are the actual retained polyline points and Bézier controls of a
study. Canonical feature changes provide scoped landmark displacements. The
file minimizes edit distance and the integral of change in curve curvature,
subject to its correspondence, protected-point and adjacency constraints.
It neither projects a replacement mesh drawing nor reconstructs unchanged
clothing, equipment, layers or paint from descriptions. The separate verifier
checks the actual staged curves, KKT equations and untouched native fields.
"""
from __future__ import annotations

from copy import deepcopy
from fractions import Fraction
import math

from .knowledge_providers import (
    C, V, I, G, A, Z, Q, R, L, T, At, List, Call, Map, Filter, Fold, Len,
    Merge, Concat, Both, Either, Require, Range, Entries, Obj, Program,
    finite, fail, keyed, ordinary_contract, pointer_segment, digest,
)
from .owned.production_native import scoped_request
from .owned.resolver_native import const, get


def _read(value, path):
    if not isinstance(path, str) or not path.startswith("/"):
        fail("unscoped_native_study", "A study binding needs its exact native pointer", path=path)
    try:
        for token in path.split("/")[1:]:
            token = token.replace("~1", "/").replace("~0", "~")
            value = value[int(token)] if isinstance(value, list) else value[token]
        return value
    except (KeyError, IndexError, ValueError, TypeError):
        fail("unavailable_native_study", "A study binding does not select actual retained content", path=path)


def _vector(value, size, label):
    if not isinstance(value, list) or len(value) != size:
        fail("invalid_native_study", "A native study vector has the wrong dimension", field=label)
    return [finite(item) for item in value]


def _source_path(path, feature_ids, feature):
    if not isinstance(path, str) or not path.startswith("/"):
        fail("unscoped_study_feature", "Study correction requires an actual canonical feature path")
    tokens = path.split("/")
    if len(tokens) < 4 or tokens[1] != "features":
        fail("unscoped_study_feature", "A depiction correction cannot reinterpret unrelated canonical identity state")
    selected = tokens[2].replace("~1", "/").replace("~0", "~")
    selected = feature_ids.get(selected, selected)
    if selected != feature:
        fail("conflicting_study_feature", "A depiction target belongs to another canonical feature")
    tokens[2] = pointer_segment(selected)
    return "/".join(tokens)


def _basis(n, t):
    return [math.comb(n, i) * (1-t)**(n-i) * t**i for i in range(n+1)]


def _curvature(controls):
    """Exact polynomial Gram coefficients for integral_0^1 |delta B''|^2.

    This is the change in authored parametric curvature, not a claim about
    unobserved anatomy or an unparameterized geometric curvature integral.
    """
    n = len(controls)-1
    if n < 2:
        return []
    m = n-2
    coefficients = []
    for i in range(m+1):
        for j in range(m+1):
            weight = Fraction(n*n*(n-1)*(n-1)*math.comb(m, i)*math.comb(m, j), (2*m+1)*math.comb(2*m, i+j))
            for a, va in ((i, 1), (i+1, -2), (i+2, 1)):
                for b, vb in ((j, 1), (j+1, -2), (j+2, 1)):
                    coefficients.append((controls[a], controls[b], float(weight*va*vb)))
    return coefficients


def _geometry(native, selectors, maximum_controls, budget):
    """Bind every selected control to actual native path identity and topology."""
    sites, paths, guards, penalties = [], {}, [], []
    def retain_penalties(rows):
        budget.charge(work=len(rows), reserve=len(rows)*64)
        penalties.extend(rows)
    for selector in selectors:
        pointer = selector["pointer"]
        path = _read(native, pointer)
        if not isinstance(path, dict) or path.get("id") != selector.get("id") or not path.get("id") or pointer in paths:
            fail("ambiguous_native_study", "A selected study path needs its unique actual identity and pointer")
        paths[pointer] = {"id": path["id"], "points": [], "curves": {}}
        guards.append({"path": pointer+"/id", "value": deepcopy(path["id"])})
        def point(relative):
            budget.charge(work=1, reserve=256)
            full = pointer+relative
            _vector(_read(native, full), 2, full)
            sites.append(full)
            if len(sites) > maximum_controls:
                fail("resource_exhausted", "Independent study exceeds its declared control-domain grant")
            return len(sites)-1
        if "commands" in path:
            if any(name in path for name in ("points", "polygon", "d")):
                fail("ambiguous_native_study", "One authored path cannot have competing editable geometries")
            commands = path["commands"]
            if not isinstance(commands, list) or not commands:
                fail("invalid_native_study", "An independent curve needs actual commands")
            guards.append({"length": pointer+"/commands", "value": len(commands)})
            start = previous = None
            for index, command in enumerate(commands):
                op = command.get("op")
                guards.append({"path": pointer+f"/commands/{index}/op", "value": op})
                prefix = f"/commands/{index}/"
                if op in ("move", "M"):
                    start = previous = point(prefix+"point")
                    control = [previous]
                elif op in ("line", "L", "quadratic", "Q", "cubic", "C"):
                    if previous is None:
                        fail("invalid_native_study", "An authored curve has no actual subpath origin")
                    names = {"line": [], "L": [], "quadratic": ["control"], "Q": ["control"],
                        "cubic": ["control1", "control2"], "C": ["control1", "control2"]}[op]
                    control = [previous, *[point(prefix+name) for name in names], point(prefix+"point")]
                    previous = control[-1]
                elif op in ("close", "Z") and previous is not None and start is not None:
                    control = [previous, start]
                    previous = start
                else:
                    fail("invalid_native_study", "A study contains an unsupported or unbound native curve command")
                paths[pointer]["curves"][str(index)] = control
                retain_penalties(_curvature(control))
        else:
            field = "points" if "points" in path else "polygon" if "polygon" in path else None
            if field is None or "d" in path or "points" in path and "polygon" in path:
                fail("invalid_native_study", "A selected drawing needs its actual points or Bézier commands")
            values = path[field]
            if not isinstance(values, list) or len(values) < 2:
                fail("invalid_native_study", "An actual editable contour needs at least two points")
            guards.append({"length": pointer+"/"+field, "value": len(values)})
            indices = [point("/"+field+"/"+str(index)) for index in range(len(values))]
            paths[pointer]["points"] = indices
            paths[pointer]["field"] = field
            for index in range(len(indices)-1):
                paths[pointer]["curves"][str(index)] = [indices[index], indices[index+1]]
            if path.get("closed") is True:
                paths[pointer]["curves"][str(len(indices)-1)] = [indices[-1], indices[0]]
            # A retained polyline has piecewise-linear segments. Its declared
            # discrete curvature objective concerns the second differences.
            triples = [indices[i-1:i+2] for i in range(1, len(indices)-1)]
            if path.get("closed") is True and len(indices) >= 3:
                triples += [[indices[-1], indices[0], indices[1]], [indices[-2], indices[-1], indices[0]]]
            for triple in triples:
                retain_penalties([(triple[i], triple[j], float(a*b)) for i, a in enumerate((1, -2, 1)) for j, b in enumerate((1, -2, 1))])
    if len(sites) != len(set(sites)):
        fail("ambiguous_native_study", "Overlapping study path selectors address the same actual controls")
    return {"sites": sites, "paths": paths, "guards": guards, "penalties": penalties}


def _locator(locator, geometry):
    pointer = locator.get("path")
    path = geometry["paths"].get(pointer)
    if path is None or locator.get("id") != path["id"]:
        fail("unbound_study_correspondence", "A correspondence must select the actual independent path identity")
    if locator.get("kind") == "path-point":
        index = locator.get("index")
        if type(index) is not int or not 0 <= index < len(path["points"]):
            fail("unbound_study_correspondence", "A study point does not exist in its retained path")
        return {path["points"][index]: 1.0}
    if locator.get("kind") not in ("bezier-parameter", "path-segment"):
        fail("unbound_study_correspondence", "An editable study locator needs an actual point or curve parameter")
    control = path["curves"].get(str(locator.get("command" if locator["kind"] == "bezier-parameter" else "segment")))
    t = finite(locator["parameter" if locator["kind"] == "bezier-parameter" else "fraction"])
    if control is None or not 0 <= t <= 1:
        fail("unbound_study_correspondence", "The declared source curve or parameter is outside its actual domain")
    result = {}
    for index, weight in zip(control, _basis(len(control)-1, t)):
        result[index] = result.get(index, 0.0)+weight
    return result


def prepare_occluded_model(model, native, character, feature_ids, allowed_evidence, budget):
    actual=model.get("evidence")
    if (not isinstance(actual,list) or not actual or not set(actual)<=set(allowed_evidence) or not model.get("scope")
            or native.get("frame")!=model.get("frame") or native.get("units")!=model.get("units")
            or not model.get("frame") or model.get("units")!="px" or native.get("resource")):
        fail("unscoped_occluded_study","Occlusion needs independent signed editable clothed study and exact pixel frame")
    feature=feature_ids.get(model["feature"],model["feature"])
    if feature not in character["features"]:
        fail("unbound_study_feature","An occluded correspondence still needs an actual semantic feature")
    target=deepcopy(model["projection"])
    fields=("sourcePath","uncertaintyPath","sourceFramePath","sourceUnitsPath","sidePath","orientationPath")
    for field in fields:
        target[field]=_source_path(target[field],feature_ids,feature)
    if (target.get("kind")!="scoped-affine-scalar" or not target.get("sourceFrame") or not target.get("sourceUnits")
            or target["sourceFrame"]!=_read(character,target["sourceFramePath"])
            or target["sourceUnits"]!=_read(character,target["sourceUnitsPath"])):
        fail("incompatible_occluded_study","Require the actual original anatomical chart and compatible affine pixel projection")
    finite(_read(character,target["sourcePath"]))
    if finite(_read(character,target["uncertaintyPath"]))<0.:
        fail("invalid_occluded_study","A measured uncertainty cannot be negative")
    side=_read(character,target["sidePath"]);orientation=_read(character,target["orientationPath"])
    if side not in ("left","right") or side!=target.get("side") or orientation is None or orientation!=target.get("orientation"):
        fail("wrong_occluded_study_anatomical_side","The approved same-sided chart and orientation must not be mirrored")
    target["scale"]=_vector(target["scale"],2,"occluded landmark scale")
    target["offset"]=_vector(target["offset"],2,"occluded landmark offset")
    if not any(target["scale"]):
        fail("invalid_occluded_study","The signed projection must follow the actual changing canonical coordinate")
    for axis in ("width","height"):
        if type(native.get(axis)) is not int or native[axis]<=0:
            fail("invalid_occluded_study","The actual native study must have a bounded pixel canvas",field=axis)
    margin=finite(model["minimumPixelMargin"])
    if not 1<=margin<=min(native["width"],native["height"]):
        fail("invalid_occluded_study","The signed footprint needs an actual conservative pixel margin")
    paths=native.get("paths")
    if not isinstance(paths,list):
        fail("invalid_occluded_study","The independent garment and its underlying path need an actual paint order")
    def selector(name):
        row=model[name];i=row.get("index")
        if type(i) is not int or not 0<=i<len(paths) or not row.get("id") or not isinstance(paths[i],dict) or paths[i].get("id")!=row["id"]:
            fail("unbound_occluded_study_path","The enrolled occlusion path identity must match the independent clothed plate",field=name)
        return {"index":i,"id":row["id"]}
    front,under=selector("foreground"),selector("underlying")
    if front["index"]<=under["index"] or front["id"]==under["id"]:
        fail("invalid_occluded_study_order","A foreground garment must actually be painted over its underlying path")
    budget.charge(work=len(paths)*2,reserve=4096)
    return {"kind":"occluded-native-illustration","representation":model["representation"],"feature":feature,
        "frame":model["frame"],"units":"px","width":native["width"],"height":native["height"],"scope":model["scope"],
        "evidence":sorted(set(actual)),"projection":target,"foreground":front,"underlying":under,"minimumPixelMargin":margin,
        "triggerPaths":sorted({target[field] for field in fields})}


def _occluded_functions(model,prefix):
    native,knowledge=V("native"),V("knowledge")
    projection=model["projection"]
    anatomical=Both(Q("eq",G(native,"/frame"),C(model["frame"])),Q("eq",G(native,"/units"),C("px")),
        Q("eq",G(knowledge,projection["sourceFramePath"]),C(projection["sourceFrame"])),
        Q("eq",G(knowledge,projection["sourceUnitsPath"]),C(projection["sourceUnits"])),
        Q("eq",G(knowledge,projection["sidePath"]),C(projection["side"])),
        Q("eq",G(knowledge,projection["orientationPath"]),C(projection["orientation"])))
    probe={"op":"media.verify-plate-coverage","request":R(width=C(model["width"]),height=C(model["height"]),
        occludedLandmark=R(study=native,foreground=C(model["foreground"]),underlying=C(model["underlying"]),
            sourceCoordinate=G(knowledge,projection["sourcePath"]),sourceUncertainty=G(knowledge,projection["uncertaintyPath"]),
            scale=C(projection["scale"]),offset=C(projection["offset"]),minimumPixelMargin=C(model["minimumPixelMargin"])))}
    result=L([("proof",Require(anatomical,probe,"occluded-study-mirror-or-chart-authority-rejected"))],
        R(feature=C(model["feature"]),visible=C(False),visibility=C("occluded"),side=C(projection["side"]),
            orientation=C(projection["orientation"]),scope=C(model["scope"]),sourceEvidence=C(model["evidence"]),proof=V("proof")))
    return {prefix+".observe":{"parameters":["native","knowledge"],"body":result}}


def prepare_model(model, native, character, feature_ids, allowed_evidence, budget):
    """Resolve an acquired correction law against actual independently owned data."""
    if model.get("kind")=="occluded-native-illustration":
        return prepare_occluded_model(model,native,character,feature_ids,allowed_evidence,budget)
    if model.get("kind", "native-illustration") != "native-illustration" or native.get("resource"):
        fail("incompatible_native_study", "A native study refit needs retained editable independent curves, not flattened image bytes")
    if not model.get("evidence") or not set(model["evidence"]) <= set(allowed_evidence) or not model.get("frame") or not model.get("units"):
        fail("unscoped_native_study", "Study correction needs actual admitted evidence, frame and units")
    if native.get("frame") != model["frame"] or native.get("units") != model["units"]:
        fail("incompatible_native_study", "The study's own coordinate frame differs from its correction law")
    policy = model["policy"]
    for name in ("editWeight", "constraintTolerance", "stationarityTolerance", "rankTolerance", "pivotTolerance", "maximumDisplacement"):
        if finite(policy[name]) <= 0:
            fail("invalid_study_policy", "Study fitting needs its actual positive numerical and preservation bounds", field=name)
    if finite(policy["curvatureWeight"]) < 0 or policy["rankTolerance"] >= 1 or policy["pivotTolerance"] >= 1:
        fail("invalid_study_policy", "Study curvature and numerical rank tolerances are outside their scoped domains")
    if type(policy.get("maximumControls")) is not int or policy["maximumControls"] <= 0:
        fail("invalid_study_policy", "Study correction needs an explicit bounded control domain")
    geometry = _geometry(native, model["paths"], policy["maximumControls"], budget)
    count = len(geometry["sites"])
    if count == 0:
        fail("unacquired_native_study", "A correction law cannot replace its actual editable study with an empty declaration")
    budget.charge(work=count*count+len(geometry["penalties"]), reserve=count*count*32+8192)
    hessian = [[policy["editWeight"] if i == j else 0.0 for j in range(count)] for i in range(count)]
    for i, j, weight in geometry["penalties"]:
        hessian[i][j] += policy["curvatureWeight"]*weight
    def row(weights):
        return [weights.get(i, 0.0) for i in range(count)]
    def evidence(declaration):
        if not declaration.get("evidence") or not set(declaration["evidence"]) <= set(allowed_evidence) or not declaration.get("scope"):
            fail("unscoped_study_correspondence", "Every acquired correspondence needs actual evidence and a valid scope")
    anchors = []
    for identity, anchor in sorted(keyed(model["anchors"]).items()):
        evidence(anchor)
        feature = feature_ids.get(anchor["feature"], anchor["feature"])
        if feature not in character["features"]:
            fail("unbound_study_feature", "A drawing correction references an absent canonical feature")
        anchor["feature"] = feature
        target = anchor["target"]
        target["sourcePath"] = _source_path(target["sourcePath"], feature_ids, feature)
        for field in ("sourceFrame", "sourceUnits"):
            path_field = field+"Path"
            target[path_field] = _source_path(target[path_field], feature_ids, feature)
            if _read(character, target[path_field]) != target[field]:
                fail("incompatible_study_correspondence", "A drawing landmark's actual canonical frame or units differ from its scoped map", field=field)
        # A registered anatomical landmark may bind its original side and
        # orientation in addition to the chart and units. Treat the pair
        # as one scoped correspondence, not a geometry-only displacement
        # that could silently migrate to the opposite anatomical side.
        semantic_fields = ("side", "orientation")
        if any(field in target or field+"Path" in target for field in semantic_fields):
            for field in semantic_fields:
                path_field = field+"Path"
                if field not in target or path_field not in target or target[field] is None:
                    fail("incomplete_study_anatomical_authority", "Bind both anatomical side and orientation to actual canonical paths", field=field)
                target[path_field] = _source_path(target[path_field], feature_ids, feature)
                if _read(character, target[path_field]) != target[field]:
                    fail("wrong_study_anatomical_authority", "The enrolled native drawing map must preserve its actual anatomical side and orientation", field=field)
            if not isinstance(target["side"],str) or not target["side"].strip():
                fail("invalid_study_anatomical_side", "A signed anatomical side must name its actual chart side")
        dimensions = target["sourceDimensions"]
        source = _read(character, target["sourcePath"])
        if type(dimensions) is not int or not 1 <= dimensions <= 3:
            fail("invalid_study_correspondence", "An actual drawing target requires a scalar, planar or spatial source")
        _vector(source if dimensions > 1 else [source], dimensions, "canonical source")
        if target.get("kind", "affine") not in ("affine", "projective"):
            fail("unimplemented_study_correspondence", "A study target needs an actual affine or projective native law")
        expected = 3 if target.get("kind") == "projective" else 2
        if target.get("kind") == "projective" and (dimensions != 3 or target.get("depthSign") not in (-1, 1) or finite(target["minimumDepth"]) <= 0):
            fail("invalid_study_camera", "A projected landmark needs its explicit calibrated camera halfspace")
        if not target.get("sourceFrame") or not target.get("sourceUnits") or len(target["matrix"]) != expected:
            fail("unscoped_study_correspondence", "A landmark map must preserve its actual source coordinate semantics")
        for vector in target["matrix"]:
            _vector(vector, dimensions, "target matrix")
        _vector(target["offset"], expected, "target offset")
        if anchor.get("mode") not in ("hard", "soft") or finite(anchor["tolerance"]) <= 0:
            fail("invalid_study_correspondence", "An editable anchor requires its actual constraint mode and positional tolerance")
        weight = finite(anchor.get("weight", 1.0))
        if weight <= 0:
            fail("invalid_study_correspondence", "An observation weight must be positive")
        anchors.append({**deepcopy(anchor), "id": "anchor/"+identity, "coefficients": row(_locator(anchor["locator"], geometry)), "weight": weight})
    if not anchors:
        fail("unacquired_native_study", "A study correction requires actual feature correspondences")
    hard = []
    for identity, declaration in sorted(keyed(model.get("protected", {})).items()):
        evidence(declaration)
        hard.append({"id": "protected/"+identity, "coefficients": row(_locator(declaration["locator"], geometry)),
            "tolerance": finite(declaration["tolerance"]), "scope": declaration["scope"], "evidence": declaration["evidence"]})
    for identity, declaration in sorted(keyed(model.get("adjacency", {})).items()):
        evidence(declaration)
        a, b = _locator(declaration["left"], geometry), _locator(declaration["right"], geometry)
        hard.append({"id": "adjacency/"+identity, "coefficients": row({i:a.get(i, 0)-b.get(i, 0) for i in set(a)|set(b)}),
            "tolerance": finite(declaration["tolerance"]), "scope": declaration["scope"], "evidence": declaration["evidence"]})
    if any(item["tolerance"] <= 0 for item in hard):
        fail("invalid_study_correspondence", "Protected native relationships need a positive explicit tolerance")
    cells = []
    for identity, cell in sorted(keyed(model.get("orientation", {})).items()):
        evidence(cell)
        if len(cell["locators"]) != 3 or not 0 < finite(cell["minimumAreaRatio"]) <= 1 or finite(cell["minimumDoubleArea"]) <= 0:
            fail("invalid_study_orientation", "A handed study region needs an actual nondegenerate orientation triangle")
        cells.append({**deepcopy(cell), "id": identity, "coefficients": [row(_locator(locator, geometry)) for locator in cell["locators"]]})
    appearances = []
    seen = set(geometry["sites"])
    for identity, appearance in sorted(keyed(model.get("appearance", {})).items()):
        evidence(appearance)
        feature = feature_ids.get(appearance["feature"], appearance["feature"])
        appearance["feature"] = feature
        appearance["sourcePath"] = _source_path(appearance["sourcePath"], feature_ids, feature)
        appearance["colorSpacePath"] = _source_path(appearance["colorSpacePath"], feature_ids, feature)
        source = _read(character, appearance["sourcePath"])
        if not isinstance(source, list) or len(source) not in (3, 4) or not appearance.get("colorSpace") or _read(character, appearance["colorSpacePath"]) != appearance["colorSpace"]:
            fail("invalid_study_appearance", "A native appearance law needs actual colour channels and their colour space")
        _vector(source, len(source), "source colour")
        paints = palettes = 0
        for site in appearance["sites"]:
            pointer = site["pointer"]
            if pointer in seen:
                fail("conflicting_study_appearance", "Two acquired laws cannot silently overwrite the same native field")
            seen.add(pointer)
            old = _read(native, pointer)
            if not isinstance(old, list) or len(old) not in (3, 4) or site.get("encoding") not in ("unit", "byte"):
                fail("invalid_study_appearance", "The actual colour target needs retained channels and an explicit numeric encoding")
            _vector(old, len(old), "native colour")
            if len(site["matrix"]) != len(old):
                fail("invalid_study_appearance", "An appearance law has the wrong actual target channel count")
            for vector in site["matrix"]:
                _vector(vector, len(source), "appearance matrix")
            _vector(site["offset"], len(old), "appearance offset")
            tolerance = finite(site["tolerance"])
            if tolerance < 0:
                fail("invalid_study_appearance", "An acquired appearance law needs an explicit nonnegative fidelity tolerance")
            mapped = [offset+sum(weight*value for weight, value in zip(row, source)) for row, offset in zip(site["matrix"], site["offset"])]
            encoded = mapped if site["encoding"] == "unit" else [math.floor(value+.5) for value in mapped]
            if any(abs(value-expected) > tolerance for value, expected in zip(old, encoded)):
                fail("conflicting_study_appearance", "The declared source colour law does not reproduce the independently retained paint or palette")
            if site.get("role") == "paint" and site["encoding"] == "unit" and pointer.rsplit("/", 1)[-1] in ("fill", "stroke"):
                paints += 1
            elif site.get("role") == "palette" and site["encoding"] == "byte" and pointer.startswith("/palette/") and pointer.endswith("/rgb"):
                palettes += 1
            else:
                fail("unscoped_study_appearance", "Appearance correction must select actual paint and its independently owned palette")
        if not paints or not palettes:
            fail("incomplete_study_appearance", "An appearance change must update actual drawing paint and its corresponding palette together")
        appearances.append({**deepcopy(appearance), "id": identity})
    result = {**deepcopy(model), "geometry": geometry, "hessian": hessian,
        "boundAnchors": anchors, "boundHard": hard, "boundOrientation": cells, "boundAppearance": appearances}
    if model.get("localCorrection") is not None:
        local = model["localCorrection"]
        if not isinstance(local, dict) or local.get("schema") != "asterion.character-study-local-edit-policy/1":
            fail("invalid_study_local_edit", "A direct study correction requires its own acquired native policy")
        offered = local.get("anchors")
        anchored = {row["id"] for row in anchors}
        if (not isinstance(offered, list) or not offered or
                any(not isinstance(ident, str) or not ident or ident not in anchored for ident in offered) or
                len(set(offered)) != len(offered)):
            fail("invalid_study_local_edit", "Only actual enrolled independent study anchors may receive a direct correction")
        maximum = local.get("maximumTargets")
        if type(maximum) is not int or not 0 < maximum <= len(offered):
            fail("invalid_study_local_edit", "A direct study edit needs the actual bounded selection domain")
        displacement = finite(local.get("maximumDisplacement"))
        if not 0 < displacement <= policy["maximumDisplacement"]:
            fail("invalid_study_local_edit", "A local study gesture cannot extend beyond the acquired geometric validity limit")
        if not cells:
            fail("invalid_study_local_edit", "Direct native study correction needs acquired local orientation constraints")
        interior = local.get("protectedInterior", [])
        if not isinstance(interior, list):
            fail("invalid_study_local_edit", "Protected interior membership must use acquired bounded native path witnesses")
        if interior and (any(type(native.get(axis)) is not int or native[axis] <= 0 for axis in ("width","height"))):
            fail("invalid_study_local_edit", "Raster membership protection needs the actual native study canvas")
        fit_evidence = {root for anchor in anchors for root in anchor["evidence"]}
        protected_interior = []
        seen_paths = set()
        for row in interior:
            if not isinstance(row, dict):
                fail("invalid_study_local_edit", "Actual protected raster membership needs a typed author-owned declaration")
            evidence(row)
            path = _read(native, row["path"])
            if not isinstance(path,dict) or not path.get("id") or row["path"] in seen_paths or set(row["evidence"]) & fit_evidence:
                fail("invalid_study_local_edit", "Each protected independent path must retain distinct held-out membership support")
            seen_paths.add(row["path"])
            witnesses = row.get("witnesses")
            if not isinstance(witnesses,list) or not witnesses:
                fail("invalid_study_local_edit", "A protected path must name actual held-out raster membership locations")
            for sample in witnesses:
                pixel=sample.get("pixel") if isinstance(sample,dict) else None
                radius=sample.get("radius") if isinstance(sample,dict) else None
                membership=sample.get("membership","inside") if isinstance(sample,dict) else None
                if (not isinstance(pixel,list) or len(pixel)!=2 or type(radius) is not int or radius<0 or membership not in ("inside","outside") or
                    any(type(v) is not int or v-radius<0 or v+radius>=native[axis]
                        for v,axis in zip(pixel,("width","height")))):
                    fail("invalid_study_local_edit", "Held-out raster evidence must fit the exact enrolled independent canvas")
            budget.charge(work=len(witnesses),reserve=384*len(witnesses)+512)
            protected_interior.append({**deepcopy(row),"id":path["id"]})
        exterior=local.get("protectedExterior")
        if exterior is not None:
            if not isinstance(exterior,dict) or exterior.get("schema")!="asterion.character-study-exterior-protection/1":
                fail("invalid_study_local_edit","Native exterior comparison requires an exact owner-enrolled feature cut")
            evidence(exterior)
            cut=exterior.get("editableRectangle")
            width,height=native.get("width"),native.get("height")
            if (not isinstance(cut,list) or len(cut)!=4 or any(type(v) is not int for v in cut) or
                type(width) is not int or type(height) is not int or
                not 0<=cut[0]<cut[2]<=width or not 0<=cut[1]<cut[3]<=height or
                (cut[2]-cut[0])*(cut[3]-cut[1])>=width*height):
                fail("invalid_study_local_edit","The exact native study needs a nonempty gesture cut and a nonempty protected exterior")
            exterior={**deepcopy(exterior),"width":width,"height":height}
        result["localCorrection"] = {**deepcopy(local), "maximumTargets":maximum, "maximumDisplacement":displacement,
            "protectedInterior":protected_interior,"protectedExterior":exterior}
    result["triggerPaths"] = sorted({item["target"][field] for item in anchors
        for field in ("sourcePath", "sourceFramePath", "sourceUnitsPath", "sidePath", "orientationPath")
        if field in item["target"]}|
        {item[field] for item in appearances for field in ("sourcePath", "colorSpacePath")})
    return result


def _functions(model, prefix):
    """Lower fixed native topology and its actual scoped equations into the VM."""
    functions = {}
    define = lambda name, args, body: functions.update({prefix+"."+name: {"parameters": args, "body": body}})
    call = lambda name, *args: Call(prefix+"."+name, *args)
    total = lambda values: G({"op":"numeric.sum", "values":values}, "/value")
    dot = lambda a, b: total(Map(Range(C(0), Len(a)), A("mul", At(a, V("i")), At(b, V("i"))), "i"))
    sub = lambda a, b: Map(Range(C(0), Len(a)), A("sub", At(a, V("i")), At(b, V("i"))), "i")
    norm = lambda value: A("sqrt", dot(value, value))
    count = len(model["geometry"]["sites"])
    indices = C(list(range(count)))
    target_rows = []
    for declaration in model["boundAnchors"]:
        target = declaration["target"]
        source = G(V("knowledge"), target["sourcePath"])
        source = List(source) if target["sourceDimensions"] == 1 else source
        projection = List(*[A("add", C(offset), dot(C(row), V("source"))) for row, offset in zip(target["matrix"], target["offset"])])
        value = V("projection")
        if target.get("kind") == "projective":
            value = Require(Q("gt", A("mul", At(value, C(2)), C(target["depthSign"])), C(target["minimumDepth"])),
                Map(C([0, 1]), A("div", At(V("projection"), V("axis")), At(V("projection"), C(2))), "axis"), "study-projected-landmark-camera-halfspace")
        name = "target."+declaration["id"]
        define(name, ["knowledge"], L([("source", source)], Require(Both(Q("eq", Len(V("source")), C(target["sourceDimensions"])),
            *[Q("eq", G(V("knowledge"), target[field+"Path"]), C(target[field]))
              for field in ("sourceFrame", "sourceUnits", "side", "orientation") if field+"Path" in target]),
            L([("projection", projection)], value), "actual-canonical-feature-dimension")))
        target_rows.append(Merge(C(declaration), R(displacement=sub(call(name, V("after")), call(name, V("before"))))))
    hard = [Merge(C(row), R(displacement=C([0.0, 0.0]))) for row in model["boundHard"]]
    define("rows", ["before", "after"], L([("anchors", List(*target_rows))], R(
        hard=Concat(Filter(V("anchors"), Q("eq", G(V("item"), "/mode"), C("hard"))), List(*hard)),
        soft=Filter(V("anchors"), Q("eq", G(V("item"), "/mode"), C("soft"))))))
    orthogonal = Fold(G(V("basis"), "/vectors"), V("residual"), sub(V("acc"), Map(V("vector"), A("mul", V("item"), dot(V("vector"), V("acc"))))), "vector")
    independent = Fold(V("rows"), R(rows=C([]), vectors=C([])), L([("basis", V("acc")), ("residual", G(V("row"), "/coefficients")),
        ("residual", orthogonal), ("residual", orthogonal), ("length", norm(V("residual")))],
        T(Q("gt", V("length"), A("mul", C(model["policy"]["rankTolerance"]), norm(G(V("row"), "/coefficients")))),
            R(rows=Concat(G(V("basis"), "/rows"), List(V("row"))), vectors=Concat(G(V("basis"), "/vectors"),
                List(Map(V("residual"), A("div", V("item"), V("length")))))), V("basis"))), "row")
    define("independent", ["rows"], G(independent, "/rows"))
    matrix = Map(indices, Map(indices, A("add", At(At(C(model["hessian"]), V("i")), V("j")), total(Map(V("soft"),
        A("mul", G(V("row"), "/weight"), At(G(V("row"), "/coefficients"), V("i")), At(G(V("row"), "/coefficients"), V("j"))), "row"))), "j"), "i")
    right = Map(indices, Map(C([0, 1]), total(Map(V("soft"), A("mul", G(V("row"), "/weight"),
        At(G(V("row"), "/coefficients"), V("i")), At(G(V("row"), "/displacement"), V("axis"))), "row")), "axis"), "i")
    define("objective", ["soft"], R(matrix=matrix, right=right))
    kkt = Concat(Map(indices, Concat(At(G(V("objective"), "/matrix"), V("i")),
        Map(V("basis"), At(G(V("item"), "/coefficients"), V("i")))), "i"),
        Map(V("basis"), Concat(G(V("row"), "/coefficients"), Map(V("basis"), C(0.0))), "row"))
    define("solve", ["rows"], L([("basis", call("independent", G(V("rows"), "/hard"))), ("objective", call("objective", G(V("rows"), "/soft"))),
        ("solution", {"op":"linear.solve", "matrix":kkt, "right":Concat(G(V("objective"), "/right"), Map(V("basis"), G(V("item"), "/displacement"))),
            "pivotTolerance":model["policy"]["pivotTolerance"]})],
        R(delta=Map(indices, At(V("solution"), V("item"))), multipliers=Map(Range(C(0), Len(V("basis"))),
            R(id=G(At(V("basis"), V("i")), "/id"), value=At(V("solution"), Z("add", C(count), V("i")))), "i"))))
    define("points", ["native"], List(*[G(V("native"), path) for path in model["geometry"]["sites"]]))
    rowpoint = Map(C([0, 1]), dot(V("coefficients"), Map(V("points"), At(V("item"), V("axis")))), "axis")
    define("rowpoint", ["coefficients", "points"], rowpoint)
    appearance_changes = []
    for appearance in model["boundAppearance"]:
        source = appearance["sourcePath"]
        for site in appearance["sites"]:
            # The acquired per-study affine colour law is evaluated from its
            # canonical source. Repeated edits therefore cannot accumulate
            # palette quantization error from an already rounded prior swatch.
            values = List(*[A("add", C(offset), dot(C(row), G(V("after"), source))) for row, offset in zip(site["matrix"], site["offset"])])
            upper = 1.0 if site["encoding"] == "unit" else 255.0
            # Byte palette projection is explicit. No gamut clipping can
            # silently conceal a canonical feature/depiction incompatibility.
            encoded = V("values") if site["encoding"] == "unit" else Map(V("values"), G({"op":"rational", "value":A("floor", A("add", V("item"), C(.5)))}, "/numerator"))
            replacement = L([("values", values)], Require(Both(
                *[Q("eq", G(V(state), appearance["colorSpacePath"]), C(appearance["colorSpace"])) for state in ("before", "after")],
                Q("eq", Len(Filter(V("values"), Both(Q("ge", V("item"), C(0.0)), Q("le", V("item"), C(upper))))), Len(V("values")))),
                T(Q("eq", G(V("before"), source), G(V("after"), source)), G(V("native"), site["pointer"]), encoded),
                "canonical-colour-change-exceeds-independent-study-gamut"))
            appearance_changes.append({"path":site["pointer"], "expected":G(V("native"), site["pointer"]), "replacement":replacement})
    define("appearance", ["native", "before", "after"], {"op":"patch", "value":V("native"), "changes":appearance_changes})
    editable = [*model["geometry"]["sites"], *[site["pointer"] for item in model["boundAppearance"] for site in item["sites"]]]
    without_history = Obj(Filter(Entries(V("native")), Q("ne", At(V("item"), C(0)), C("studyConstruction"))))
    define("unchanged", ["native"], {"op":"patch", "value":without_history, "changes":[{"path":path, "expected":G(V("native"), path), "replacement":C(None)} for path in editable]})
    guards = [Q("eq", Len(G(V("native"), row["length"])), C(row["value"])) if "length" in row else Q("eq", G(V("native"), row["path"]), C(row["value"])) for row in model["geometry"]["guards"]]
    define("scope", ["native"], Both(Q("eq", G(V("native"), "/frame"), C(model["frame"])),
        Q("eq", G(V("native"), "/units"), C(model["units"])), *guards,
        *[Q("eq", Len(G(V("native"), path)), C(2)) for path in model["geometry"]["sites"]]))
    _verification_functions(functions, model, prefix)
    return functions


def _verification_functions(functions, model, prefix):
    """Check actual equations and native fields without rerunning the solver."""
    define = lambda name, args, body: functions.update({prefix+"."+name: {"parameters":args, "body":body}})
    call = lambda name, *args: Call(prefix+"."+name, *args)
    total = lambda values: G({"op":"numeric.sum", "values":values}, "/value")
    dot = lambda a, b: total(Map(Range(C(0), Len(a)), A("mul", At(a, V("j")), At(b, V("j"))), "j"))
    norm = lambda x: A("sqrt", dot(x, x))
    sub = lambda a, b: Map(C([0, 1]), A("sub", At(a, V("axis")), At(b, V("axis"))), "axis")
    count = len(model["geometry"]["sites"])
    delta = Map(C(list(range(count))), sub(At(V("points"), V("i")), At(V("original"), V("i"))), "i")
    residual = norm(sub(call("rowpoint", G(V("row"), "/coefficients"), V("delta")), G(V("row"), "/displacement")))
    constraints = Map(G(V("rows"), "/hard"), R(id=G(V("row"), "/id"), residual=residual,
        valid=Q("le", residual, A("min", G(V("row"), "/tolerance"), C(model["policy"]["constraintTolerance"])))), "row")
    observations = Map(G(V("rows"), "/soft"), R(id=G(V("row"), "/id"), residual=residual,
        valid=Q("le", residual, G(V("row"), "/tolerance")), scope=G(V("row"), "/scope")), "row")
    multipliers = Map(V("certificate"), L([("matches", Filter(G(V("rows"), "/hard"), Q("eq", G(V("item"), "/id"), G(V("multiplier"), "/id"))))],
        Require(Both(Q("eq", Len(V("matches")), C(1)), Q("eq", Len(G(V("multiplier"), "/value")), C(2))),
            Merge(At(V("matches"), C(0)), R(multiplier=G(V("multiplier"), "/value"))), "actual-study-KKT-certificate-row")), "multiplier")
    gradient = A("sub", dot(At(G(V("objective"), "/matrix"), V("i")), Map(V("delta"), At(V("item"), V("axis")))),
        At(At(G(V("objective"), "/right"), V("i")), V("axis")))
    dual = total(Map(V("multipliers"), A("mul", At(G(V("row"), "/coefficients"), V("i")), At(G(V("row"), "/multiplier"), V("axis"))), "row"))
    stationarity = Map(C(list(range(count))), Map(C([0, 1]), L([("gradient", gradient), ("dual", dual)],
        R(residual=A("abs", A("add", V("gradient"), V("dual"))), valid=Q("le", A("abs", A("add", V("gradient"), V("dual"))),
            A("mul", C(model["policy"]["stationarityTolerance"]), A("max", C(1.0), A("abs", V("gradient")), A("abs", V("dual"))))))), "axis"), "i")
    area = lambda points: A("sub", A("mul", A("sub", At(At(points, C(1)), C(0)), At(At(points, C(0)), C(0))), A("sub", At(At(points, C(2)), C(1)), At(At(points, C(0)), C(1)))),
        A("mul", A("sub", At(At(points, C(1)), C(1)), At(At(points, C(0)), C(1))), A("sub", At(At(points, C(2)), C(0)), At(At(points, C(0)), C(0)))))
    orientations = Map(C(model["boundOrientation"]), L([
        ("old", Map(G(V("cell"), "/coefficients"), call("rowpoint", V("item"), V("original")))),
        ("new", Map(G(V("cell"), "/coefficients"), call("rowpoint", V("item"), V("points")))),
        ("oldArea", area(V("old"))), ("newArea", area(V("new")))],
        R(id=G(V("cell"), "/id"), oldArea=V("oldArea"), newArea=V("newArea"), valid=Both(
            Q("ge", A("abs", V("oldArea")), G(V("cell"), "/minimumDoubleArea")), Q("gt", A("mul", V("oldArea"), V("newArea")), C(0.0)),
            Q("ge", A("abs", V("newArea")), A("mul", A("abs", V("oldArea")), G(V("cell"), "/minimumAreaRatio")))))), "cell")
    appearance = Both(*[Q("eq", G(V("changed"), site["pointer"]), G(V("appearance"), site["pointer"])) for item in model["boundAppearance"] for site in item["sites"]])
    valid_rows = lambda rows: Q("eq", Len(Filter(rows, {"op":"not", "value":G(V("item"), "/valid")})), C(0))
    define("verify-rows", ["source", "changed", "rows", "certificate", "appearance"], L([
        ("original", call("points", V("source"))), ("points", call("points", V("changed"))), ("delta", delta),
        ("objective", call("objective", G(V("rows"), "/soft"))),
        ("multipliers", multipliers), ("constraints", constraints), ("observations", observations), ("stationarity", stationarity), ("orientation", orientations)], R(valid=Both(
            call("scope", V("source")), call("scope", V("changed")),
            Q("eq", call("unchanged", V("source")), call("unchanged", V("changed"))),
            Q("eq", Len(V("certificate")), Len({"op":"unique", "value":Map(V("certificate"), G(V("item"), "/id"))})),
            valid_rows(V("constraints")), valid_rows(V("observations")), valid_rows(V("orientation")),
            Q("eq", Len(Filter(V("stationarity"), {"op":"not", "value":valid_rows(V("item"))})), C(0)),
            Q("eq", Len(Filter(V("delta"), Q("gt", norm(V("item")), C(model["policy"]["maximumDisplacement"])))), C(0)), appearance),
        constraints=V("constraints"), observations=V("observations"), stationarity=V("stationarity"), orientation=V("orientation"),
        preservedIndependentNativeState=C(True), scope=C("acquired-native-study-equations-and-preservation"), empiricalIdentityAccepted=C(False))))
    define("verify", ["source", "changed", "before", "after", "certificate"],
        call("verify-rows", V("source"), V("changed"), call("rows", V("before"), V("after")), V("certificate"),
            call("appearance", V("source"), V("before"), V("after"))))



def _changed(model, before, after):
    return Either(*[Q("ne", G(before, path), G(after, path)) for path in model["triggerPaths"]])


def compile_study_reconstruction(namespace, specification):
    functions, records, witnesses = {}, [], []
    for name, model in sorted(specification["models"].items()):
        prefix = "character.study."+name
        occluded=model.get("kind")=="occluded-native-illustration"
        functions.update(_occluded_functions(model,prefix) if occluded else _functions(model,prefix))
        call = lambda suffix, *args: Call(prefix+"."+suffix, *args)
        source = L([("matches", Filter(I("/records"), Q("eq", G(V("item"), "/id"), C(model["representation"]))))],
            Require(Q("eq", Len(V("matches")), C(1)), At(V("matches"), C(0)), "exact-independent-study-source-record"))
        if occluded:
            construction=L([("original",G(V("source"),"/payload")),
                ("observation",call("observe",V("original"),I("/candidate")))],
                Require(G(V("observation"),"/proof/complete"),
                    Merge(V("source"),R(payload=Merge(V("original"),R(studyOcclusion=V("observation"))))),
                    "candidate-canonical-mark-no-longer-proved-behind-independent-garment"))
            result=L([("source",source)],Require(Q("eq",G(V("source"),"/authority"),C(namespace)),
                T(_changed(model,I("/before"),I("/candidate")),construction,V("source")),
                "independent-occluded-study-write-authority"))
            records.append(List(C(model["representation"]),result))
            witnesses.append(R(model=C(name),representation=C(model["representation"]),
                scope=C("observed-opaque-garment-preserves-original-clothed-study"),evidence=C(model["evidence"])))
            continue
        changes = [{"path":path, "expected":G(V("native"), path), "replacement":T(Both(*[
            Q("eq", At(At(G(V("solution"), "/delta"), C(index)), C(axis)), C(0.0)) for axis in (0, 1)]), G(V("native"), path), Map(C([0, 1]),
            A("add", At(G(V("native"), path), V("axis")), At(At(G(V("solution"), "/delta"), C(index)), V("axis"))), "axis"))}
            for index, path in enumerate(model["geometry"]["sites"])]
        construction = L([("native", G(V("source"), "/payload")), ("rows", call("rows", I("/before"), I("/candidate"))),
            ("solution", call("solve", V("rows"))), ("moved", {"op":"patch", "value":V("native"), "changes":changes}),
            ("moved", call("appearance", V("moved"), I("/before"), I("/candidate"))),
            ("verified", call("verify", V("native"), V("moved"), I("/before"), I("/candidate"), G(V("solution"), "/multipliers")))],
            Require(G(V("verified"), "/valid"), Merge(V("source"), R(payload=Merge(V("moved"), R(studyConstruction=R(
                model=C(name), operation=C("independent-native-curve-refit"), sourceEvidence=C(model["evidence"]),
                multipliers=G(V("solution"), "/multipliers"), checks=V("verified"),
                canonicalFeatureDelta=Map(C(model["triggerPaths"]), R(path=V("item"), before=G(I("/before"), V("item")), after=G(I("/candidate"), V("item")))),
                preservedIndependentAuthorship=C(True), meshProjectionUsedOnlyForDeclaredLandmarks=C(True)))))), "native-study-refit-does-not-satisfy-its-acquired-equations"))
        result = L([("source", source)], Require(Q("eq", G(V("source"), "/authority"), C(namespace)),
            T(_changed(model, I("/before"), I("/candidate")), construction, V("source")), "independent-study-write-authority"))
        records.append(List(C(model["representation"]), result))
        witnesses.append(R(model=C(name), representation=C(model["representation"]), scope=C("independent-native-study-refit"), evidence=C(model["evidence"])))
    return Program(Require(Q("eq", G(I("/candidate"), "/nativeStudies"), C(specification)), R(
        knowledge=I("/candidate"), records=R(objects=Obj(List(*records)), assertions=C({}), relations=C({}), mechanisms=C({})),
        chunks=C([]), witnesses=List(*witnesses), uncertainty=C([])), "actual-owned-study-correction-law"), functions)


def compile_study_verification(namespace, specification):
    functions, checks = {}, []
    def current(identity):
        # The staged "before" is not an independent authority: other
        # reconciliation rules or an untrusted caller can have projected
        # values into it. Reopen the actual current signed study instead.
        return L([("page", {"op":"native.query", "request":R(operation=C("get"), kind=C("objects"),
            id=C(identity), revision=C("self"), limit=C(1))})],
            Require(Both(G(V("page"), "/complete"), Q("eq", Len(G(V("page"), "/records")), C(1))),
                At(G(V("page"), "/records"), C(0)), "actual-signed-independent-study-verification-source"))
    def staged(snapshot, identity):
        values = G(snapshot, "/objects", C({}))
        values = T(G({"op":"match", "value":values, "pattern":{"$var":"rows", "$type":"array"}}, "/matched"), values, Map(Entries(values), At(V("item"), C(1))))
        return L([("matches", Filter(values, Q("eq", G(V("item"), "/id"), C(identity))))],
            T(Q("eq", Len(V("matches")), C(0)), current(identity),
                Require(Q("eq", Len(V("matches")), C(1)), At(V("matches"), C(0)), "unique-staged-independent-study-record")))
    for name, model in sorted(specification["models"].items()):
        prefix = "character.study."+name
        occluded=model.get("kind")=="occluded-native-illustration"
        functions.update(_occluded_functions(model,prefix) if occluded else _functions(model,prefix))
        profile = I("/knowledge")
        # The rule's before snapshot may already carry the projected candidate
        # profile. Canonical delta comes from the actual current signed file,
        # never from a producer-supplied "before knowledge" copy.
        before_knowledge = L([("page", {"op":"native.query", "request":R(operation=C("get"), kind=C("objects"),
            id=C(specification["profileObject"]), revision=C("self"), limit=C(1))})],
            Require(Both(G(V("page"), "/complete"), Q("eq", Len(G(V("page"), "/records")), C(1))), G(At(G(V("page"), "/records"), C(0)), "/payload/data/character"),
                "actual-current-canonical-study-source"))
        if occluded:
            original,target=V("source"),V("target")
            expected=Merge(original,R(payload=Merge(G(original,"/payload"),R(studyOcclusion=V("newObservation")))))
            verify=L([("oldObservation",Call(prefix+".observe",G(original,"/payload"),V("beforeKnowledge"))),
                ("newObservation",Call(prefix+".observe",G(target,"/payload"),profile))],
                R(valid=Both(G(V("oldObservation"),"/proof/complete"),G(V("newObservation"),"/proof/complete"),Q("eq",target,expected)),
                    preservedActualClothedArt=C(True),occlusion=V("newObservation")))
            check=L([("source",current(model["representation"])),("target",staged(I("/candidate"),model["representation"])),
                ("beforeKnowledge",before_knowledge)],Require(Both(Q("eq",G(original,"/authority"),C(namespace)),
                    Q("eq",G(target,"/authority"),C(namespace))),
                    T(_changed(model,V("beforeKnowledge"),profile),verify,R(valid=Q("eq",original,target),scope=C("unchanged-independent-study"))),
                    "actual-independent-occluded-study-verifier-authority"))
            checks.append(R(model=C(name),verification=check))
            continue
        check = L([("source", current(model["representation"])), ("target", staged(I("/candidate"), model["representation"])),
            ("beforeKnowledge", before_knowledge)],
            Require(Both(Q("eq", G(V("source"), "/authority"), C(namespace)), Q("eq", G(V("target"), "/authority"), C(namespace)),
                Q("eq", G(V("source"), "/id"), G(V("target"), "/id")), Q("eq", G(V("source"), "/kind"), G(V("target"), "/kind")),
                Q("eq", G(V("source"), "/type"), G(V("target"), "/type")),
                Q("eq", Obj(Filter(Entries(V("source")), Q("ne", At(V("item"), C(0)), C("payload")))),
                    Obj(Filter(Entries(V("target")), Q("ne", At(V("item"), C(0)), C("payload")))))),
                T(_changed(model, V("beforeKnowledge"), profile), Call(prefix+".verify", G(V("source"), "/payload"), G(V("target"), "/payload"),
                    V("beforeKnowledge"), profile, G(V("target"), "/payload/studyConstruction/multipliers")),
                    R(valid=Q("eq", V("source"), V("target")), scope=C("unchanged-independent-study"))), "actual-study-verifier-authority-and-type"))
        checks.append(R(model=C(name), verification=check))
    return Program(Require(Q("eq", G(I("/knowledge"), "/nativeStudies"), C(specification)), L([("checks", List(*checks))], R(
        complete=C(True), valid=Q("eq", Len(Filter(V("checks"), {"op":"not", "value":G(V("item"), "/verification/valid")})), C(0)),
        checks=V("checks"), scope=C("independent-native-study-equations-and-preservation"), empiricalIdentityAccepted=C(False))),
        "current-native-study-verification-law"), functions)


def compile_study_occlusion_query(namespace,specification):
    """Reopen the original independent cloth at the current canonical feature."""
    functions={}
    active={name:model for name,model in specification["models"].items() if model.get("kind")=="occluded-native-illustration"}
    query=lambda identity:{"op":"native.query","request":R(operation=C("get"),kind=C("objects"),
        id=C(identity),revision=C("self"),limit=C(1))}
    one=lambda page,reason:At(Require(Both(G(page,"/complete"),Q("eq",Len(G(page,"/records")),C(1))),
        G(page,"/records"),reason),C(0))
    dispatch=C(None)
    for name,model in sorted(active.items(),reverse=True):
        prefix="character.study."+name
        functions.update(_occluded_functions(model,prefix))
        branch=L([("studyPage",query(model["representation"])),
            ("study",one(V("studyPage"),"exact-current-independent-clothed-study-object")),
            ("observation",Require(Q("eq",G(V("study"),"/authority"),C(namespace)),
                Call(prefix+".observe",G(V("study"),"/payload"),V("knowledge")),"exact-clothed-study-owner"))],
            R(state=T(G(V("observation"),"/proof/complete"),C("actual-occluded-native-study-feature"),C("unresolved-opaque-occlusion")),
                observation=V("observation"),source=R(namespace=G(V("studyPage"),"/namespace"),revision=G(V("studyPage"),"/revision"),
                    object=C(model["representation"])),canonicalMutation=C(False)))
        dispatch=T(Q("eq",I("/model"),C(name)),branch,dispatch)
    return Program(Require(Q("in",I("/model"),C(sorted(active))),
        L([("profilePage",query(specification["profileObject"])),
            ("knowledge",G(one(V("profilePage"),"exact-current-canonical-occlusion-profile"),"/payload/data/character"))],
            dispatch),"known-enrolled-native-study-occlusion-model"),functions)


def compile_study_local_correction(namespace, specification):
    """Offer one exact pinned 2D refit as a private candidate, not canon."""
    active = {name:model for name,model in specification["models"].items() if model.get("localCorrection")}
    functions = {}
    dispatch = C(None)
    request, handle, targets = V("request"), V("handle"), V("targets")
    anchor_id = G(V("target"),"/anchor")
    displacement = G(V("target"),"/displacement")
    real = lambda item: G({"op":"match","value":item,"pattern":{"$var":"value","$type":"number"}},"/matched")
    norm = lambda value: A("sqrt",A("add",*[A("mul",At(value,C(k)),At(value,C(k))) for k in (0,1)]))
    zero = C([0.0,0.0])
    source = V("source")
    for name,model in sorted(active.items(), reverse=True):
        prefix = "character.study.local."+name
        functions.update(_functions(model,prefix))
        call = lambda suffix,*args: Call(prefix+"."+suffix,*args)
        local = model["localCorrection"]
        scope = Both(Q("eq",G(handle,"/namespace"),C(namespace)),Q("ne",G(handle,"/revision"),C("self")),
            Q("eq",Len(G(handle,"/revision")),C(64)),Q("eq",G(handle,"/object"),C(model["representation"])),
            Q("eq",G(request,"/frame"),C(model["frame"])),Q("eq",G(request,"/units"),C(model["units"])))
        valid = Both(Q("in",anchor_id,C(local["anchors"])),Q("eq",Len(displacement),C(2)),
            Q("eq",Len(Filter(displacement,real(V("item")))),C(2)),
            Q("le",norm(displacement),C(local["maximumDisplacement"])))
        anchor_rows = C(model["boundAnchors"])
        selected = Filter(anchor_rows,Q("in",G(V("item"),"/id"),V("targetIds")))
        count = len(model["geometry"]["sites"])
        indices = C(list(range(count)))
        measured = G(V("anchor"),"/id")
        active = Q("in",measured,V("targetIds"))
        admitted = Filter(indices,Q("gt",Len(Filter(V("selected"),Q("ne",
            At(G(V("item"),"/coefficients"),V("control")),C(0.0)))),C(0)),"control")
        unselected_anchor = R(id=measured,coefficients=G(V("anchor"),"/coefficients"),
            displacement=zero,tolerance=G(V("anchor"),"/tolerance"),scope=C("unselected-independent-anchor-protected"))
        selected_anchor = Merge(unselected_anchor,R(
            displacement=G(At(Filter(targets,Q("eq",G(V("item"),"/anchor"),measured)),C(0)),"/displacement"),
            scope=G(V("anchor"),"/scope")))
        anchor_equations = Map(anchor_rows,T(active,selected_anchor,unselected_anchor),"anchor")
        baseline_equations = [Merge(C(row),R(displacement=zero)) for row in model["boundHard"]]
        frozen = Filter(indices,Q("eq",Q("in",V("item"),V("editable")),C(False)))
        protected_equations = Map(frozen,R(id=At(C([f"unchanged-control:{index}" for index in range(count)]),V("control")),
            coefficients=Map(indices,T(Q("eq",V("item"),V("control")),C(1.0),C(0.0))),displacement=zero,
            tolerance=C(model["policy"]["constraintTolerance"]),scope=C("unselected-actual-native-control-frozen")),"control")
        changes = [{"path":path,"expected":G(V("native"),path),
            "replacement":T(Q("in",C(index),V("editable")),
                Map(C([0,1]),A("add",At(G(V("native"),path),V("axis")),
                    At(At(G(V("solution"),"/delta"),C(index)),V("axis"))),"axis"),
                G(V("native"),path))}
            for index,path in enumerate(model["geometry"]["sites"])]
        unchanged_controls = Both(*[T(Q("in",C(index),V("editable")),C(True),
            Q("eq",G(V("native"),path),G(V("changed"),path))) for index,path in enumerate(model["geometry"]["sites"])])
        def independent_fill(declaration):
            def observe(stage):
                return {"op":"media.verify-plate-coverage","request":R(path=G(stage,declaration["path"]),
                    width=G(V("native"),"/width"),height=G(V("native"),"/height"),witnesses=C(declaration["witnesses"]))}
            scope_check = Both(*[Q("eq",G(G(V(stage),declaration["path"]),"/id"),C(declaration["id"]))
                for stage in ("native","changed")],
                *[Q("eq",G(V("native"),path),G(V("changed"),path)) for path in ("/width","/height")])
            return L([("bound",Require(scope_check,C(True),"actual-protected-independent-plate-canvas-and-path")),
                ("beforeMembership",observe(V("native"))),("afterMembership",observe(V("changed")))],R(path=C(declaration["path"]),
                    scope=C(declaration["scope"]),evidence=C(declaration["evidence"]),
                    valid=Both(G(V("beforeMembership"),"/complete"),G(V("afterMembership"),"/complete")),
                    original=V("beforeMembership"),changed=V("afterMembership")))
        protected_fill = List(*[independent_fill(row) for row in local.get("protectedInterior",[])])
        exterior=local.get("protectedExterior")
        exterior_proof=R(complete=C(False),state=C("not-enrolled"),scope=C("no whole exterior raster proof enrolled"))
        if exterior is not None:
            dimensions=Both(*[Q("eq",G(V("native"),"/"+axis),C(exterior[axis])) for axis in ("width","height")])
            exterior_proof=L([("signedCanvas",Require(dimensions,C(True),"actual-signed-native-study-exterior-canvas")),
                ("observed",{"op":"media.verify-plate-coverage","request":R(width=C(exterior["width"]),height=C(exterior["height"]),
                    exteriorProtection=R(studyIdentity=C(model["representation"]),editableRectangle=C(exterior["editableRectangle"]),
                        baselineStudy=V("native"),candidateStudy=V("changed")))}),
            ],Merge(V("observed"),R(sourceEvidence=C(exterior["evidence"]),scope=C(exterior["scope"]))))
        body = L([
            ("authority",Require(scope,C(True),"actual-independent-study-local-source-revision-and-frame")),
            ("targets",Require(Both(Q("gt",Len(targets),C(0)),Q("le",Len(targets),C(local["maximumTargets"])),
                Q("eq",Len(Filter(targets,valid,"target")),Len(targets)),
                Q("gt",Len(Filter(targets,Q("gt",norm(G(V("item"),"/displacement")),C(0.0)))),C(0))),
                targets,"bounded-typed-independent-study-gesture")),
            ("targetIds",Map(targets,G(V("item"),"/anchor"))),
            ("unique",Require(Q("eq",Len({"op":"unique","value":V("targetIds")}),Len(V("targetIds"))),C(True),"one-local-target-per-enrolled-anchor")),
            ("selected",selected),
            ("page",{"op":"native.query","request":scoped_request(handle,operation=const("get"),kind=const("objects"),
                id=get(handle,"/object"),limit=const(1))}),
            ("source",Require(Both(G(V("page"),"/complete"),Q("eq",Len(G(V("page"),"/records")),C(1))),
                At(G(V("page"),"/records"),C(0)),"actual-complete-signed-independent-study")),
            ("native",Require(Both(Q("eq",G(source,"/authority"),C(namespace)),Q("eq",G(source,"/id"),C(model["representation"])),
                call("scope",G(source,"/payload"))),G(source,"/payload"),"exact-independent-authorship-and-native-control-identities")),
            ("editable",admitted),
            ("rows",R(hard=Concat(anchor_equations,List(*baseline_equations),protected_equations),soft=C([]))),
            ("solution",call("solve",V("rows"))),
            ("changed",{"op":"patch","value":V("native"),"changes":changes}),
            ("equations",call("verify-rows",V("native"),V("changed"),V("rows"),G(V("solution"),"/multipliers"),V("native"))),
            ("heldoutMembership",Require(Both(G(V("equations"),"/valid"),unchanged_controls),
                protected_fill,"local-study-gesture-may-not-alter-protected-content-or-acquired-orientation")),
            ("exterior",exterior_proof),
            ("checks",Merge(V("equations"),R(heldoutInterior=V("heldoutMembership"),heldoutExterior=V("exterior")))),
        ],Require(Both(Q("eq",Len(Filter(V("heldoutMembership"),Q("eq",G(V("item"),"/valid"),C(False)))),C(0)),
            T(C(exterior is None),C(True),G(V("exterior"),"/complete")),Q("ne",V("changed"),V("native"))),
            R(state=C("checked-private-independent-study-candidate"),source=handle,
                candidate=Merge(source,R(payload=Merge(V("changed"),R(studyLocalCorrection=R(
                    model=C(name),source=handle,targets=targets,verified=V("checks"),
                    canonicalFeatureChanged=C(False),published=C(False)))))),
                checks=V("checks"),canonicalMutation=C(False),
                scope=C("exact local retained study refit with independently checked constraints; empirical visual acceptance deferred")),
            "local-study-gesture-may-not-alter-protected-content-or-acquired-orientation"))
        local_name=prefix+".apply"
        functions[local_name]={"parameters":["request","handle","targets"],"body":body}
        dispatch=T(Q("eq",G(request,"/model"),C(name)),
            Call(local_name,request,handle,G(request,"/targets")),dispatch)
    return Program(L([("request",I("/request")),("handle",G(request,"/source"))],
        Require(Both(Q("eq",G(request,"/schema"),C("asterion.character-study-local-correction/1")),
            Q("in",G(request,"/model"),C(sorted(active)))),dispatch,"actual-enrolled-independent-study-correction")),functions)


def install_studies(assembly, character, representations, feature_ids, allowed_evidence):
    specification = character.get("nativeStudies")
    if specification is None:
        return
    if specification.get("schema") != "asterion.character-studies/1":
        fail("invalid_native_study", "The Character study plan has no implemented native schema")
    models, prepared, reads = keyed(specification["models"]), {}, []
    if not models:
        fail("unacquired_native_study", "Independent study correction needs actual models")
    for name, model in models.items():
        representation = representations.get(model["representation"], model["representation"])
        if representation not in set(representations.values()) or representation not in assembly.records["objects"]:
            fail("unbound_native_study", "Study correction addresses an independently absent Character object")
        model["representation"] = representation
        prepared[name] = prepare_model(model, assembly.records["objects"][representation]["payload"], character, feature_ids, allowed_evidence, assembly.budget)
        if prepared[name].get("kind")=="occluded-native-illustration":
            occluded=prepared[name]
            same=[edge for edge in character["correspondences"] if edge["feature"]==occluded["feature"] and edge["representation"]==representation]
            if any(edge.get("visibility")!="occluded" or edge.get("frame")!=occluded["frame"] for edge in same) or len(same)>1:
                fail("conflicting_occluded_study_correspondence","A known visible or ambiguous study link cannot become occluded without owner reconciliation")
            if not same:
                edge={"feature":occluded["feature"],"representation":representation,
                     "locator":{"kind":"verified-occlusion-projection","pointer":"/studyOcclusion",
                        "operation":"character.studies.occlusion","model":name},
                    "frame":occluded["frame"],"units":"px","tolerance":occluded["minimumPixelMargin"],
                    "scope":occluded["scope"],"evidence":occluded["evidence"],"quantity":"native-occluded-feature-position",
                    "canonicalFact":False,"visibility":"occluded","status":"requires-independent-verification"}
                character["correspondences"].append(edge)
                assembly.record("relations","character/correspondence/"+digest(edge),"character:semantic-correspondence",
                    {"ports":{"feature":edge["feature"],"representation":representation},
                     **{field:deepcopy(edge[field]) for field in ("locator","frame","units","tolerance","scope","quantity","visibility","status")}},
                    evidence=edge["evidence"])
        for anchor in prepared[name].get("boundAnchors",()):
            matching = [edge for edge in character["correspondences"] if edge["feature"] == anchor["feature"] and
                edge["representation"] == representation and edge["locator"] == anchor["locator"]]
            if len(matching) > 1:
                fail("ambiguous_study_correspondence", "The Character already has competing authority scopes for the same study anchor")
            if matching:
                edge = matching[0]
                if edge.get("frame") != model["frame"] or edge.get("scope") != anchor["scope"] or not set(anchor["evidence"]) <= set(edge["evidence"]) or finite(edge["tolerance"]) < anchor["tolerance"]:
                    fail("conflicting_study_correspondence", "The repair equation cannot replace an existing correspondence's frame, scope or evidence")
            else:
                edge = {"feature":anchor["feature"], "representation":representation, "locator":deepcopy(anchor["locator"]),
                    "frame":model["frame"], "units":model["units"], "tolerance":anchor["tolerance"], "scope":anchor["scope"],
                    "evidence":list(anchor["evidence"]), "quantity":"native-drawing-position", "canonicalFact":False,
                    "status":"requires-independent-verification", "interpretation":"acquired-correspondence-to-independently-authored-study"}
                character["correspondences"].append(edge)
                assembly.record("relations", "character/correspondence/"+digest(edge), "character:semantic-correspondence",
                    {"ports":{"feature":edge["feature"], "representation":representation},
                        **{field:deepcopy(edge[field]) for field in ("locator", "frame", "units", "tolerance", "scope", "quantity", "status")}},
                    evidence=edge["evidence"])
        reads.append({"table":"objects", "id":representation})
    if len({model["representation"] for model in prepared.values()}) != len(prepared):
        fail("conflicting_native_study", "One independent representation requires one joint correction solve")
    specification["models"] = prepared
    specification["profileObject"] = assembly.identity("asterion.profile")
    assembly.program("character.studies.reconstruct", compile_study_reconstruction(assembly.namespace, specification),
        ordinary_contract("character", "study-reconstruct", ["before", "candidate", "records", "affected", "allocated", "seed"],
            ["knowledge", "records", "chunks", "witnesses", "uncertainty"]), dependencies=[row["id"] for row in reads])
    assembly.program("character.studies.verify", compile_study_verification(assembly.namespace, specification),
        ordinary_contract("character", "study-verify", ["before", "candidate", "knowledge", "affected", "witnesses"],
            ["complete", "valid", "checks", "scope", "empiricalIdentityAccepted"]), dependencies=[specification["profileObject"], *[row["id"] for row in reads]])
    if any(model.get("kind")=="occluded-native-illustration" for model in prepared.values()):
        assembly.program("character.studies.occlusion",compile_study_occlusion_query(assembly.namespace,specification),
            ordinary_contract("character","study-occlusion",["model"],["state","observation","source","canonicalMutation"]),
            dependencies=[specification["profileObject"], *[row["id"] for row in reads]])
    if any(model.get("localCorrection") for model in prepared.values()):
        assembly.program("character.studies.correct", compile_study_local_correction(assembly.namespace, specification),
            ordinary_contract("character", "study-correct", ["request"],
                ["state", "source", "candidate", "checks", "canonicalMutation", "scope"]),
            dependencies=[row["id"] for row in reads])
    reconciliation = character.get("nativeReconciliation")
    if not reconciliation or not reconciliation.get("validator"):
        fail("unacquired_reconciliation", "Study correction does not replace the independently owned whole-Character validator")
    reconciliation["rules"] = keyed(reconciliation["rules"])
    rule = {"triggerPaths":sorted({path for model in prepared.values() for path in model["triggerPaths"]}),
        "operation":"character.studies.reconstruct", "validator":"character.studies.verify", "reads":reads,
        "writes":deepcopy(reads), "dependencies":[]}
    previous = reconciliation["rules"].get("native-independent-studies")
    if previous is not None and previous != rule:
        fail("native_reconciliation_collision", "The acquired Character already owns a different study-correction rule")
    reconciliation["rules"]["native-independent-studies"] = rule
