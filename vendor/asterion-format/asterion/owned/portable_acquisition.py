"""Enroll real owned tensor graphs for bounded native parameter acquisition.

This constructor emits the neutral program, exact existing parameter
correspondences and callable Core export. It neither fits weights nor supplies
training evidence. The Android/portable runtime consumes authenticated episode
fields, computes native reverse adjoints and emits private candidate bytes;
the existing independent evolution coordinator remains the release authority.
"""
from __future__ import annotations

from copy import deepcopy
import math

from .contracts import OwnedFault
from .resolver_native import native_role


def fail(message, **details):
    raise OwnedFault("invalid_native_acquisition", message, **details)


def escaped(value):
    return value.replace("~", "~0").replace("/", "~1")


def contract():
    return {"id": "asterion.acquire.parameters/1", "version": 1, "owner_revision": "self",
        "inputs": {name: native_role("asterion:acquisition-" + name, "native:record")
                   for name in ("recipe", "samples", "revision", "checkpoint")},
        "outputs": {"checkpoint": native_role("asterion:actual-acquisition-state", "native:record")},
        "effects": ["candidate:parameters"], "preconditions": [], "postconditions": [],
        "numeric_policy": "strict-reference-v1", "fidelity": {},
        "reference_checks": ["actual-owned-graphs", "authenticated-operational-evidence", "native-adjoints",
            "exact-optimizer-continuation", "no-canonical-write", "independent-release-required"],
        "applicability": "separately-authorized-owned-parameter-acquisition"}


def policy(value=None):
    # These are the file's operative optimizer coefficients, not a limit on
    # eventual competence, a receiver adaptation or a claim of acquired state.
    value = deepcopy(value) if value is not None else {
        "maximumStepsPerCall": 64, "maximumInputBytes": 4 << 20,
        "optimizer": {"kind": "adamw", "learningRate": 1e-4, "weightDecay": 0.0,
                      "beta1": 0.9, "beta2": 0.999, "epsilon": 1e-8, "gradientClip": 1.0}}
    if not isinstance(value, dict) or not {"maximumStepsPerCall", "maximumInputBytes", "optimizer"} <= value.keys() or value.keys() - {"maximumStepsPerCall", "maximumInputBytes", "optimizer", "acceleration"}:
        fail("A native acquisition policy needs its exact bounded optimizer and input grant")
    if type(value["maximumStepsPerCall"]) is not int or value["maximumStepsPerCall"] <= 0 or type(value["maximumInputBytes"]) is not int or not 0 < value["maximumInputBytes"] < 2**31 - 1024:
        fail("The owned native acquisition slice must be positive and representable")
    optimizer = value["optimizer"]
    if not isinstance(optimizer, dict) or set(optimizer) != {"kind", "learningRate", "weightDecay", "beta1", "beta2", "epsilon", "gradientClip"} or optimizer["kind"] != "adamw":
        fail("The native acquisition policy must select the implemented owned optimizer")
    if any(type(optimizer[name]) not in (int, float) or not math.isfinite(optimizer[name]) for name in optimizer if name != "kind"):
        fail("Native optimizer coefficients must be finite")
    if optimizer["learningRate"] <= 0 or optimizer["weightDecay"] < 0 or optimizer["learningRate"] * optimizer["weightDecay"] >= 1 or optimizer["epsilon"] <= 0 or optimizer["gradientClip"] <= 0 or any(not 0 <= optimizer[name] < 1 for name in ("beta1", "beta2")):
        fail("The owned numerical optimizer policy is outside its defined domain")
    if "acceleration" in value:
        from .acceleration_policy import policy as acceleration_policy
        value["acceleration"] = acceleration_policy(value["acceleration"])
    return value


def compile_acquisition(records, models, *, numerical_policy=None):
    """Compile only source-connected graphs and their exact retained bindings.

    `models` contains actual materialized manifests. Different independently
    owned parameters keep different identities even if their byte hashes match.
    Graph specializations share a parameter only through that actual model and
    named parameter correspondence, never by approximate numeric similarity.
    """
    graphs, parameters, bindings, lineage, states = {}, {}, {}, {}, {}
    known = {}
    for model, manifest in models.items():
        for name, descriptor in manifest["parameters"].items():
            key = model + "/" + name
            known[key] = (model, name, descriptor, manifest.get("parameter_acquisition", {}).get(name))

    def parameter(model, name, actual):
        key = model + "/" + name
        if key not in known:
            fail("A native graph parameter has no actual independently owned source", parameter=key)
        _, _, source, acquisition = known[key]
        if any(actual.get(field) != source.get(field) for field in ("dtype", "shape", "bytes", "sha256", "chunks")):
            fail("The native graph disagrees with its actual parameter source", parameter=key)
        if not acquisition or not acquisition.get("updates") or not acquisition.get("evidence") or not acquisition.get("objectives"):
            fail("Initialized or descriptive weights cannot become an acquired parent", parameter=key)
        parameters[key] = {**deepcopy(source), "trainable": True, "acquisition": deepcopy(acquisition),
                           "originModel": model, "owned_name": name}
        return key

    def binding(table, identity, pointer, key, *, kind="parameter"):
        location = (table, identity, pointer)
        row = {"table": table, "id": identity, "pointer": pointer, "parameter": key, "kind": kind}
        if location in bindings and bindings[location] != row:
            fail("One operative parameter location cannot represent two independent parameters")
        bindings[location] = row

    def graph_walk(value, pointer, object_id, model):
        if isinstance(value, dict):
            if value.get("version") == 1 and value.get("origin") == "asterion-developed" and all(key in value for key in ("nodes", "parameters", "inputs", "outputs")):
                correspondence = {}
                for local, descriptor in value["parameters"].items():
                    name = descriptor.get("owned_name")
                    if not isinstance(name, str):
                        fail("A real native parameter edge must retain its owned name")
                    key = parameter(model, name, descriptor)
                    correspondence[local] = key
                    binding("objects", object_id, pointer + "/parameters/" + escaped(local), key)
                if correspondence:
                    graph_key = object_id + "#" + pointer
                    graphs[graph_key] = {"object": object_id, "pointer": pointer, "parameters": correspondence,
                        "inputSignatures": deepcopy(value["inputs"]), "outputs": deepcopy(value["outputs"]),
                        "entry": value.get("entry"), "ownedArchitecture": value.get("owned_architecture")}
                return
            for name, child in value.items():
                graph_walk(child, pointer + "/" + escaped(name), object_id, model)
        elif isinstance(value, list):
            for index, child in enumerate(value):
                graph_walk(child, pointer + "/" + str(index), object_id, model)

    for identity, mechanism in records["mechanisms"].items():
        payload = mechanism.get("payload", {})
        model = payload.get("nativeModelRevision")
        if model not in models:
            continue
        program = records["objects"].get(payload.get("program"))
        if not program:
            fail("An acquired mechanism is disconnected from its actual owned program")
        graph_walk(program["payload"], "/payload", program["id"], model)
    if not graphs:
        return None

    # Every acquired mechanism's real descriptor and acquisition lineage is
    # reconciled, including variants which share an actual parameter source.
    for identity, mechanism in records["mechanisms"].items():
        payload = mechanism.get("payload", {})
        model = payload.get("nativeModelRevision")
        if model not in models:
            continue
        for name, descriptor in payload.get("parameters", {}).items():
            key = model + "/" + name
            if key not in parameters:
                continue
            parameter(model, name, descriptor)
            binding("mechanisms", identity, "/payload/parameters/" + escaped(name), key)
            if name in payload.get("parameterAcquisition", {}):
                location = ("mechanisms", identity, "/payload/parameterAcquisition/" + escaped(name))
                lineage[location] = {"table": location[0], "id": location[1], "pointer": location[2], "parameter": key}

    # E09's callable construction asset catalog retains the same actual owned
    # parameter identity. Update its real native resource and any closed-over
    # descriptor, rather than leaving a stale copy in the constructor closure.
    def catalog_walk(value, table, identity, pointer, asset=None):
        if isinstance(value, dict):
            if asset in parameters and "descriptor" in value:
                model, name, _, _ = known[asset]
                parameter(model, name, value["descriptor"])
                binding(table, identity, pointer + "/descriptor", asset)
                if "acquisition" in value:
                    location = (table, identity, pointer + "/acquisition")
                    lineage[location] = {"table": table, "id": identity, "pointer": location[2], "parameter": asset}
                if "state" in value:
                    location = (table, identity, pointer + "/state")
                    states[location] = {"table": table, "id": identity, "pointer": location[2], "parameter": asset,
                                        "expected": value["state"]}
            if "sourceModel" in value and "parameter" in value:
                key = str(value["sourceModel"]) + "/" + str(value["parameter"])
                if key in parameters:
                    original = parameters[key]
                    if any(value.get(field) != original.get(field) for field in ("dtype", "shape", "sha256", "chunks")) or value.get("size") != original["bytes"]:
                        fail("The actual construction resource disagrees with its parameter bytes", parameter=key)
                    binding(table, identity, pointer, key, kind="resource")
            for name, child in value.items():
                catalog_walk(child, table, identity, pointer + "/" + escaped(name), name if name in parameters else None)
        elif isinstance(value, list):
            for index, child in enumerate(value):
                catalog_walk(child, table, identity, pointer + "/" + str(index))

    for table in ("objects", "mechanisms"):
        for identity, row in records[table].items():
            catalog_walk(row.get("payload"), table, identity, "/payload")
    actual_policy = policy(numerical_policy)
    return {"operation": "asterion.acquire.parameters", "contract": contract(),
        "maximumInputBytes": actual_policy["maximumInputBytes"],
        "program": {"schema": "asterion.native-acquisition/1", "origin": "asterion-developed",
            "source": "authenticated-operational-episodes", "graphs": graphs, "parameters": parameters,
            "bindings": [bindings[key] for key in sorted(bindings)],
            "lineageBindings": [lineage[key] for key in sorted(lineage)],
            "stateBindings": [states[key] for key in sorted(states)], "policy": actual_policy,
            "initialCompetence": "retained-actual-acquired-parents", "releaseAuthority": "independent-evolution-gates"}}


def compile_architecture_acquisition(plans, *, numerical_policy=None):
    """Enroll genuine E09 topology acquisition beside its actual constructors.

    The private host capability binds an observed owned architecture result and
    an immutable source-corpus window. Ordinary invocation cannot pass a graph
    or fabricate a new numerical acquisition context through arguments.
    """
    selected = [plan for plan in plans if plan.get("kind") == "native-architecture-synthesis"]
    if not selected:
        return None
    limits, providers = {}, {}
    for plan in selected:
        providers.setdefault(plan["derivative"], []).append(plan["operation"])
        for key, value in plan["architecture_limits"].items():
            if type(value) is not int or value <= 0:
                fail("An owned architecture provider has no actual bounded native topology policy")
            limits[key] = max(limits.get(key, 0), value)
    operative = policy(numerical_policy)
    boundary = contract()
    boundary.update(id="asterion.acquire.architecture/1", applicability="separately-authorized-owned-architecture-and-corpus-acquisition",
        reference_checks=["actual-owned-architecture-proposal", "complete-native-type-algebra", "immutable-corpus-and-permissions",
            "actual-raw-source-preparation", "bounded-native-adjoints", "exact-optimizer-and-sampler-continuation", "independent-product-admission"])
    return {"operation": "asterion.acquire.architecture", "contract": boundary,
        "maximumInputBytes": operative["maximumInputBytes"], "program": {"schema": "asterion.native-acquisition/1",
            "origin": "asterion-developed", "source": "owned-architecture-corpus", "derivatives": sorted(providers),
            "architectureProviders": {key: sorted(value) for key, value in providers.items()},
            "architectureLimits": limits, "policy": operative, "canonicalWrite": False,
            "releaseAuthority": "independent-product-admission"}}
