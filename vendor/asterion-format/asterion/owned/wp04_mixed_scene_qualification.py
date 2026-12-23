"""G06: ordinary E03 reconstructs a scene with both solids and open sheets.

The operator selects signed depth resources, not meshes or hypotheses. A
different owner holds the evaluation raster partitions and cannot be mounted in
the producer. Re-import the actual mixed scene and edit one component.
"""
from collections import Counter
from copy import deepcopy
from dataclasses import replace
import math
from pathlib import Path

from .conformance import NativeIndependentInstrument, reserved
from .contracts import OwnedFault
from .independent_glb import IndependentGLB
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint
from .wp04_character_chart_bank_qualification import _faces, _wire
from .wp04_depth_observation import (
    _free_depth, _free_segment_enters_triangle, _original_capture, _original_free_space_origin, _oriented_shells,
    _pixel, intersect, number, projection, vec,
)
from .wp04_finite_concurrent_qualification import _numerical, _ref, _token
from .wp04_finite_hinge_qualification import PINS, _positive, _sha
from .wp04_finite_rig_qualification import _handle, _invoke, _owned
from .wp04_glb_surface_topology import observe_surface_topology

SCHEMA = "asterion.wp04.g06-mixed-depth-scene/1"
BIND = "wp04MixedDepthScene"
ADMISSION = "wp04MixedDepthSceneAdmission"
OUTPUT = "wp04-g06-mixed-depth-observation"
GLB = "mixed-actual-glb"
ROLES = ("producer", "acquisition", "original")
OBSERVABLES = ("held_out_views", "thin_surfaces", "editable_reimport")
MODES = {"open-sheet", "closed-solid"}


def check(condition, message):
    if not condition:
        raise OwnedFault("incomplete_worked_fixture", "G06 mixed depth scene: " + message)


def _metric(key):
    return "G06/E03/mixed-depth-scene/"+key


def _pixel_address(p):
    return isinstance(p, list) and len(p) == 2 and all(type(n) is int and n >= 0 for n in p)


def _lineage(v):
    return isinstance(v,list) and v and all(_token(x) for x in v) and len(set(v)) == len(v)


def _positive_number(n):
    return _numerical([n],1) and n > 0


def recipe(b):
    sizes = {"maximumOriginalBytes","maximumOriginalPixels","maximumRayTests"}
    keys = sizes | {"sources","producer","acquisitionAttachment","constructionOriginals","heldOutOriginals",
                    "topology","reader","frame","sigmaLimit","freeSpaceSigmaMargin","edit"}
    check(isinstance(b,dict) and set(b) == keys and all(_positive(b[k]) for k in sizes) and _token(b["frame"])
          and _positive_number(b["sigmaLimit"]) and _positive_number(b["freeSpaceSigmaMargin"]),
          "freeze metric scene frame, resource bounds, and independent positive measurement criteria")
    src = b["sources"]
    check(isinstance(src,dict) and set(src) == set(ROLES) and all(
        isinstance(p,dict) and set(p) == set(PINS) and _token(p["namespace"]) and all(_sha(p[k]) for k in PINS[1:])
        for p in src.values()) and all(len({p[k] for p in src.values()}) == len(ROLES) for k in ("namespace","revision")),
        "producer, authorized acquisition, and sealed evaluation need distinct owner/revision identities")
    attach = b["acquisitionAttachment"]
    check(isinstance(attach,dict) and set(attach) == {"method","namespace","revision","manifestChunk","policy"}
          and attach["method"] == "clipAttach" and attach["namespace"] == src["acquisition"]["namespace"]
          and attach["revision"] == src["acquisition"]["revision"] and attach["manifestChunk"] == src["acquisition"]["signedManifestChunk"]
          and isinstance(attach["policy"],dict) and attach["policy"].get("activeLease"),
          "actual E03 receives only the exact authorized construction depth clip")
    prod, reader = b["producer"], b["reader"]
    check(isinstance(prod,dict) and set(prod) == {"operation","seed"} and type(prod["seed"]) is int
          and _token(prod["operation"]) and prod["operation"].startswith("produce/") and prod["operation"].count("/") == 1
          and isinstance(reader,dict) and set(reader) == {
              "maximumBytes","maximumNodes","maximumVertices","maximumTriangles","maximumTexturePixels"}
          and all(map(_positive,reader.values())), "use the ordinary actual E03 geometry provider and bounded independent GLB")
    topology, edit = b["topology"], b["edit"]
    fields = {"component","pose","uvSet","maximumVertices","maximumTriangles","landmarkToleranceMetres",
              "connectedComponents","eulerCharacteristic","boundary","uvSeams","thinSheet"}
    check(isinstance(topology,list) and 2 <= len(topology) <= 64 and all(
        isinstance(item,dict) and set(item) == fields | {"mode"} and item["mode"] in MODES and _token(item["component"])
        and type(item["pose"]) is int and item["pose"] == 0 and item["uvSet"] in [f"TEXCOORD_{i}" for i in range(8)]
        and all(_positive(item[k]) and item[k] <= reader[k] for k in ("maximumVertices","maximumTriangles"))
        and type(item["connectedComponents"]) is int and item["connectedComponents"] > 0
        and type(item["eulerCharacteristic"]) is int and _positive_number(item["landmarkToleranceMetres"])
        and isinstance(item["boundary"],list) and isinstance(item["uvSeams"],list)
        and (bool(item["boundary"]) and isinstance(item["thinSheet"],dict) if item["mode"] == "open-sheet"
             else item["boundary"] == [] and item["thinSheet"] is None) for item in topology),
        "freeze distinct topology, native boundary curves, actual UV, and measured thin-sheet scale")
    parts = {item["component"]: item["mode"] for item in topology}
    check(len(parts) == len(topology) and set(parts.values()) == MODES,
          "test a genuine mixed scene, not duplicate parts or one geometry class")
    check(isinstance(edit,dict) and set(edit) == {"component","translationMetres","maximumErrorMetres"}
          and parts.get(edit["component"]) == "open-sheet" and _numerical(edit["translationMetres"],3)
          and _positive_number(edit["maximumErrorMetres"])
          and math.hypot(*edit["translationMetres"]) > 3*edit["maximumErrorMetres"],
          "independent original task must edit a real thin part and distinguish displacement from precision bounds")

    steps = [{"id":"attach","file":"producer","request":deepcopy(attach)}]
    from_owner, before, all_hashes, all_resources = [], {}, set(), set()
    for role,rows in (("acquisition",b["constructionOriginals"]),("original",b["heldOutOriginals"])):
        check(isinstance(rows,list) and 2 <= len(rows) <= b["maximumRayTests"],
              "register independently retained, bounded raster evidence for both producer and observer")
        for i,row in enumerate(rows):
            check(isinstance(row,dict) and set(row) == {"resource","sha256","bytes","captureLineage","sourceGroup","sourceWork"}
                  | ({"component","partition"} if role == "acquisition" else {"rays","freeSpace"})
                  and _owned(row["resource"],src[role]) and row["resource"] not in all_resources
                  and _sha(row["sha256"]) and row["sha256"] not in all_hashes and _positive(row["bytes"])
                  and row["bytes"] <= b["maximumOriginalBytes"] and _lineage(row["captureLineage"])
                  and all(_token(row[k]) for k in ("sourceGroup","sourceWork")),
                  "actual source bytes and capture lineage cannot alias, exceed authority or be invented")
            ids = set((row["sourceGroup"],row["sourceWork"],*row["captureLineage"]))
            check(not any(k in before and (before[k] != role or role == "original") for k in ids),
                  "independent held-out cameras cannot share construction or each other's capture lineage")
            before.update(dict.fromkeys(ids,role))
            all_hashes.add(row["sha256"]);all_resources.add(row["resource"])
            name = f"depth:{role}-{i}"
            steps.append({"id":name,"file":role,"request":{
                "method":"nativeQuery","operation":"resourceInfo","id":row["resource"],
                "namespace":src[role]["namespace"],"revision":src[role]["revision"]}})
            if role == "acquisition":
                check(row["component"] in parts and row["partition"] in ("fit","heldout"),
                      "construction capture selects a signed region and explicit original partition")
                from_owner.append({**_handle("attach"),"object":row["resource"]})
            else:
                check(isinstance(row["rays"],list) and row["rays"] and isinstance(row["freeSpace"],list) and row["freeSpace"]
                      and len(row["rays"])+len(row["freeSpace"]) <= b["maximumRayTests"]
                      and all(isinstance(r,dict) and set(r) == {"component","pixel"} and r["component"] in parts
                          and _pixel_address(r["pixel"]) for r in row["rays"])
                      and all(map(_pixel_address,row["freeSpace"]))
                      and len({tuple(p) for p in [*(r["pixel"] for r in row["rays"]),*row["freeSpace"]]})
                          == len(row["rays"])+len(row["freeSpace"]),
                      "every independent raw original must nominate bounded distinct positive and free-space pixels")
    check(all({r["partition"] for r in b["constructionOriginals"] if r["component"] == component} == {"fit","heldout"}
               for component in parts)
          and all(sum(any(ray["component"] == name for ray in row["rays"]) for row in b["heldOutOriginals"]) >= 2 for name in parts),
          "every component must have fit/check construction support and two truly separate external camera witnesses")
    params = {"revision":src["producer"]["revision"],"seed":prod["seed"],"directDepthPreset":"selected-depth",
              "nativeInputs":{"depth":from_owner}}
    call = _invoke(src["producer"],prod["operation"],params)
    # Keep evaluation-only files completely unmounted in production. Reading
    # their descriptor later is not the producer's permission to consume it.
    steps.sort(key=lambda s: s["file"] == "original")
    cut = next(i for i,s in enumerate(steps) if s["file"] == "original")
    steps[cut:cut] = [{"id":"produce","file":"producer","request":call,"artifacts":[
        {"id":GLB,"kind":"inline-codec","pointer":"/result/artifacts/0","mediaTypes":["model/gltf-binary"],
         "maximumBytes":reader["maximumBytes"]}]},
        {"id":"competing-inline-scope","file":"producer","request":{**call,"inputs":{
            **params,"directDepthConstruction":{"schema":"asterion.direct-original-depth-construction/1","frame":b["frame"]}}},
         "expectedError":"E_ASSERT"}]
    reads = {"mediaTypes":["model/gltf-binary"],"maximumPoses":1,"poses":[{}],"includeGeometry":True,
             "uvGeometrySets":sorted({v["uvSet"] for v in topology}),**reader}
    request={"wp04Qualification":SCHEMA,BIND:deepcopy(b),"experiments":{"candidate":{
        "schema":"asterion.native-experiment/1","immutableReceivers":list(ROLES),"steps":steps}},
        "outputObservations":{"candidate":{GLB:reads}}}
    return request, {"originalHashes":sorted(r["sha256"] for r in b["heldOutOriginals"]),"parts":sorted(parts),
                      "openParts":sorted(name for name,mode in parts.items() if mode == "open-sheet"),
                      "minimumFreeRays":sum(len(r["freeSpace"]) for r in b["heldOutOriginals"]),
                      "editApplied":True,"protectedPartsUnchanged":True}


def validate_host(session,b):
    files, src = session.files, b["sources"]
    check(session.primary == "producer" and set(files) == set(src) and files["producer"].profile == "E03"
          and all(f.profile != "E09" for f in files.values()),"ordinary E03 must not be substituted by Creator or an evaluator")
    paths = {r:f.path.resolve(strict=True) for r,f in files.items()}
    check(len(set(paths.values())) == len(ROLES),"acquisition/evaluation partitions cannot alias a mounted file")
    for role,f in files.items():
        options = session.options[role]
        check((f.namespace,f.revision) == (src[role]["namespace"],src[role]["revision"])
              and not f.operation_capabilities and not any(options.get(k) for k in ("construct","signingKeyFile","publication","taskRuntime"))
              and (role == "producer" or not (f.allowed_effects or options.get("edit") or options.get("dependencies"))),
              "original camera and acquisition inputs cannot be changed during the trial")
    mounts = session.options["producer"].get("dependencies")
    check(files["producer"].allowed_effects == frozenset({"clipAttach"}) and isinstance(mounts,list) and len(mounts) == 1
          and isinstance(mounts[0],dict) and _token(mounts[0].get("path"))
          and (Path(mounts[0]["path"]).resolve(strict=True),mounts[0].get("revision"))
              == (paths["acquisition"],files["acquisition"].revision),
          "mount only the authorized acquisition file; never the external evaluator's capture file")


def _read_capture(outcome, role, i, row, b, budget):
    return _original_capture(outcome.native_state,{"step":f"depth:{role}-{i}","pointer":"/info","sha256":row["sha256"],
          "originalResource":row["resource"],"originalBytes":row["bytes"]},b["maximumOriginalBytes"],budget,outcome.sources,file_role=role)


def _observe_capture(actual,row,role,frame):
    check(isinstance(actual,dict) and actual.get("schema") == "asterion.depth-observations/1"
          and actual.get("measurementState") == "source-asserted-measured" and actual.get("frame") == frame
          and actual.get("imageOrigin") == "top-left-pixel-centers" and actual.get("depthConvention") == "projective-denominator"
          and actual.get("lengthUnit") == "m" and actual.get("calibration"), "reopen exact metric calibrated original data")
    partition = actual.get("independentPartition")
    check(isinstance(partition,dict) and partition.get("schema") == "asterion.depth-independent-partition/1"
          and partition.get("role") == (row["partition"] if role == "acquisition" else "heldout")
          and partition.get("sourceWork") == row["sourceWork"] and actual.get("sourceGroup") == row["sourceGroup"]
          and partition.get("captureLineage") == row["captureLineage"],
          "actual private original's calibration lineage and fit/held-out partition cannot be replaced")


def _verify_edit(reader, baseline, decoded, b, budget):
    doc, spec = reader.document, b["edit"]
    check(doc == decoded["document"], "actual independently reopened standard document changed between observations")
    target = [i for i,n in enumerate(doc["nodes"]) if n.get("name") == spec["component"] and "mesh" in n]
    check(len(target) == 1, "conventional scoped edit must select one editable active node")
    index, = target
    node = doc["nodes"][index]
    check(index not in reader.parents and "matrix" not in node and "skin" not in node and not node.get("children"),
          "scoped conventional motion must edit a detached real component, not a parent that can move protected parts")
    before = node.get("translation",[0,0,0])
    offset = spec["translationMetres"]
    check(_numerical(before,3),"reopened conventional component must admit bounded actual transform")
    moved = reader.pose(overrides={index:{"translation":[x+y for x,y in zip(before,offset,strict=True)]}}, include_geometry=True)
    check(moved["independentEditApplied"] is True and moved["materialSha256"] == baseline["materialSha256"]
          and {(r["node"],r["primitive"]) for r in moved["primitives"]} ==
              {(r["node"],r["primitive"]) for r in baseline["primitives"]},
          "real edited standard pose must keep its material authority and complete component roster")
    old = {(p["node"],p["primitive"]):p for p in baseline["primitives"]}
    maximum_error = 0.
    changed = False
    for p in moved["primitives"]:
        other = old[(p["node"],p["primitive"])]
        check(p["topologySha256"] == other["topologySha256"] and p["material"] == other["material"],
              "actual conventional edit modified unselected topology or its assigned material")
        if p["node"] == index:
            changed |= p["posedPositionSha256"] != other["posedPositionSha256"]
            for x,y in zip(p["actualPositions"],other["actualPositions"],strict=True):
                budget.charge(work=64)
                maximum_error = max(maximum_error,math.dist(x,[a+z for a,z in zip(y,offset,strict=True)]))
        else:
            check(p["actualPositions"] == other["actualPositions"],"actual edit moved a protected solid or sheet")
    check(changed and maximum_error <= spec["maximumErrorMetres"],"edited re-import did not move the selected thin physical component exactly")
    return maximum_error


def _native_scene(outcome,b,budget):
    native = outcome.native_state
    steps, before = native["steps"], native["receiversBefore"]
    src = b["sources"]
    check(set(before) == set(src) and before == native["receiversAfter"] and all(
        before[r]["authority"] == "authorized-for-observation" and before[r]["materialized"] is True
        and all(before[r][k] == pin[k] for k in PINS) for r,pin in src.items()),
        "native runtime must use the exact signed read-only source set and preserve each closure")
    attached = steps["attach"]["result"]
    envelope = steps["produce"]["result"]
    check(attached["receiverUnchanged"] is True and attached["recipient"] == {
          k:src["producer"][k] for k in ("namespace","revision")}
          and all(attached[k] == src["acquisition"][k] for k in ("namespace","revision"))
          and all(envelope[k] == src["producer"][k] for k in ("namespace","revision"))
          and steps["competing-inline-scope"]["observation"].get("actualNativeDispatch"),
          "ordinary selected-depth dispatch must use the admitted clip and actually reject a competing inline plan")
    result = envelope["result"]
    payload, = (r["payload"] for r in result["objects"] if r["id"] == result["construction"] and r["type"] == "owned:E03-construction")
    planning, solid = payload["automaticDepthSourcePlan"],payload["solidReconstruction"]
    check(payload["surfaceProducer"] == b["producer"]["operation"] and payload["directOriginalDepthConstruction"] is True
          and payload["learnedProposalUsed"] is False and solid["method"] == "per-component-closed-solid-or-open-depth-patch"
          and solid["state"] == "reconstructed" and not solid["unconsumedDepthSources"]
          and payload["exportVerification"]["state"] == "verified-structure" and planning["fittedGridFromHeldout"] is False
          and planning["canonicalFactsCreated"] is False,
          "actual ordinary E03 must reconstruct both measured classes without an inline or learned substitute")
    modes = {t["component"]:t["mode"] for t in b["topology"]}
    sources = payload["depthSources"]
    check(len(sources) == len(b["constructionOriginals"]),"actual production used a different count of raw signed captures")
    open_sources = {}
    for i,(wanted,actual) in enumerate(zip(b["constructionOriginals"],sources,strict=True)):
        pin,handle = actual["resourcePin"],actual["handle"]
        check(actual["sha256"] == pin["sha256"] == wanted["sha256"] and pin["object"] == wanted["resource"]
              and pin["namespace"] == src["acquisition"]["namespace"] and pin["revision"] == src["acquisition"]["revision"]
              and all(handle[k] == attached[k] for k in ("namespace","revision","lease","lease_epoch","generation")),
              "every real producer input must bind its actual native source bytes and exact leased owner")
        with _read_capture(outcome,"acquisition",i,wanted,b,budget) as original:
            _observe_capture(original,wanted,"acquisition",b["frame"])
            name = wanted["component"]
            check(original.get("reconstructionGroup") == name, "actual original capture does not authorize the claimed component")
            topology = original.get("registeredOpenSurfaceScope")
            if topology is not None:
                check(modes[name] == "open-sheet" and wanted["partition"] == "fit" and name not in open_sources
                      and topology.get("schema") == "asterion.registered-original-open-surface/1",
                      "a held-out or unrelated capture cannot author the fitted thin topology")
                open_sources[name] = wanted["sha256"]
    check(set(open_sources) == {name for name,mode in modes.items() if mode == "open-sheet"},
          "each open component must be supported by an actual distinct original topology source")
    need = {name:{k:sorted(r["sha256"] for r in b["constructionOriginals"] if r["component"] == name and r["partition"] == k)
                  for k in ("fit","heldout")} for name in modes}
    actual = {part["component"]:part for part in planning["components"]}
    check(set(actual) == set(modes) and len(actual) == len(planning["components"]) and all(
        sorted(actual[name]["fittingCaptureSha256"]) == need[name]["fit"]
        and sorted(actual[name]["heldoutCaptureSha256"]) == need[name]["heldout"]
        and actual[name].get("originalOpenTopologySha256") == open_sources.get(name)
        for name in modes),"the actual plan must retain per-component measured source scopes without cross-part substitution")
    for kind,key,mode in (("open","openDepthEvidence","open-sheet"),("closed","closedDepthEvidence","closed-solid")):
        evidence = payload[key]
        check(evidence["schema"] == f"asterion.{kind}-depth-export-evidence/1"
              and sorted(row["component"] for row in evidence["components"]) == sorted(name for name,v in modes.items() if v == mode),
              "both distinct actual topology authority bundles must survive ordinary reconstruction and reopening")
    return payload


def _verify_original_rays(outcome,geometry,shells,b,budget):
    tested, free, original_hashes, per_part = 0,0,[],{}
    def charge():
        nonlocal tested
        tested += 1
        check(tested <= b["maximumRayTests"],"actual triangle/ray work exceeds the frozen independent limit")
        budget.charge(work=512)
    maximum = b["maximumOriginalPixels"]
    for i,row in enumerate(b["heldOutOriginals"]):
        with _read_capture(outcome,"original",i,row,b,budget) as original:
            _observe_capture(original,row,"original",b["frame"])
            origin, inv, _ = projection(original["projection"])
            check(all(_original_free_space_origin(origin,part,charge) for part in shells.values()),
                  "an independently held-out camera sits inside an actual reopened closed material volume")
            for sample in row["rays"]:
                point = sample["pixel"]
                depth,sigma = _pixel(original,point,maximum)
                heading = inv((*point,1))
                nearest, owners = None,set()
                for name,face in geometry:
                    charge()
                    z = intersect(origin,heading,face)
                    if z is None:
                        continue
                    if nearest is None or z < nearest:
                        nearest,owners = z,{name}
                    elif z == nearest:
                        owners.add(name)
                name = sample["component"]
                check(nearest is not None and owners == {name} and abs(nearest-depth) <= number(b["sigmaLimit"])*sigma,
                      "actual independently reopened scene disagrees with closest separately witnessed multi-part surface")
                per_part.setdefault(name,set()).add(origin)
            for p in row["freeSpace"]:
                stop = _free_depth(original,p,maximum,number(b["freeSpaceSigmaMargin"]))
                heading = inv((*p,1))
                for _,face in geometry:
                    charge()
                    check(not _free_segment_enters_triangle(origin,heading,stop,face),
                          "actual reopened geometry occupies an independent certified free-space segment")
                free += 1
            original_hashes.append(row["sha256"])
    check(all(len(per_part.get(part["component"],set())) >= 2 for part in b["topology"]),
          "one meter/camera pair cannot certify a complete mixed scene")
    return sorted(original_hashes),free


def observe(outcome, records, budget,b):
    payload = _native_scene(outcome,b,budget)
    artifact = records[GLB]
    decoded = artifact["decoded"]
    baseline, = decoded["poses"]
    nodes = decoded["document"]["nodes"]
    expected = {p["component"]:p for p in b["topology"]}
    actual_parts = payload["asset"]["components"]
    from_wire = {nodes[p["node"]]["name"] for p in baseline["primitives"]}
    check(len(actual_parts) == len(expected) and from_wire == set(expected) == {p["id"] for p in actual_parts}
          and payload["asset"]["frame"] == b["frame"] and payload["asset"]["lengthUnit"] == "m",
          "actual native and independently reopened conventional geometry must retain every named signed part")
    face_count = sum(len(p["actualIndices"])//3 for p in baseline["primitives"])
    native_count = sum(len(p["triangles"]) for p in actual_parts)
    check(0 < face_count == native_count <= b["reader"]["maximumTriangles"],
          "actual producer and standard surface have different or excessive triangle counts")
    with reserved(budget,4096+6144*face_count):
        wire_faces, geometry = {name:Counter() for name in expected},[]
        by_part = {name:[] for name in expected}
        for row in baseline["primitives"]:
            name = nodes[row["node"]]["name"]
            ids,points = row["actualIndices"],row["actualPositions"]
            check(row["mode"] == 4 and len(ids)%3 == 0 and not row["skinJoints"] and not row["morphTargets"],
                  "independent measured static environment cannot substitute unrelated scene animation")
            for i in range(0,len(ids),3):
                budget.charge(work=128)
                face = tuple(vec(points[j],3) for j in ids[i:i+3])
                by_part[name].append((len(geometry),face));geometry.append((name,face))
                wire_faces[name][_wire(face)] += 1
        for part in actual_parts:
            budget.charge(work=128*len(part["triangles"]))
            check(Counter(map(_wire,_faces(part))) == wire_faces[part["id"]],
                  "conventional scene changed the oriented actual reconstructed native faces")
        topology = {}
        shells = {}
        for name, case in expected.items():
            topology[name] = observe_surface_topology(decoded,{k:v for k,v in case.items() if k != "mode"},budget)
            if case["mode"] == "closed-solid":
                _,shells[name] = _oriented_shells(by_part[name],budget)
        hashes,free = _verify_original_rays(outcome,geometry,shells,b,budget)
    output = outcome.outputs[GLB]
    with outcome.sources.read(output,budget) as raw, IndependentGLB(raw,budget,
            maximum_nodes=b["reader"]["maximumNodes"],maximum_vertices=b["reader"]["maximumVertices"],
            maximum_triangles=b["reader"]["maximumTriangles"]) as reader:
        error = _verify_edit(reader,baseline,decoded,b,budget)
    return {"originalHashes":hashes,"parts":sorted(expected),
            "openParts":sorted(name for name,value in topology.items() if value["actualThinSheet"] is not None),
            "certifiedFreeRays":free,"editApplied":True,"protectedPartsUnchanged":True,"maximumEditErrorMetres":error}


def compile_mixed_scene(*,binding,owner_policy,max_input_bytes):
    request, limits = recipe(binding)
    limits["maximumEditErrorMetres"] = binding["edit"]["maximumErrorMetres"]
    checks = {
        "held_out_views":[("originalHashes","originalHashes","exact-set"),("parts","parts","exact-set"),
                          ("certifiedFreeRays","minimumFreeRays","greater-or-equal")],
        "thin_surfaces":[("openParts","openParts","exact-set")],
        "editable_reimport":[("editApplied","editApplied","equal"),("protectedPartsUnchanged","protectedPartsUnchanged","equal"),
                             ("maximumEditErrorMetres","maximumEditErrorMetres","less-or-equal")],
    }
    instruments = []
    for key in OBSERVABLES:
        metric = _metric(key)
        descriptor = {"operation":"evaluation.measure/"+metric,"export_policy":deepcopy(owner_policy),"max_input_bytes":max_input_bytes,
            "specification":{"schema":"asterion.independent-measurement/1","metric":metric,"measure":"assertions","kind":"exact",
                "actual":"/conventional/"+OUTPUT,"truth":"/"+ADMISSION,"maximumElements":4096,"maximumChecks":len(checks[key]),
                "maximumLoss":0,"checks":[{"actual":"/"+a,"truth":"/"+t,"relation":r} for a,t,r in checks[key]],
                "observationScope":"Actual multi-part E03 fitted metric depth, separate held-out first hits and certified free space, and editable mixed GLB."}}
        compile_instrument(descriptor)
        instruments.append(descriptor)
    return {"schema":SCHEMA,"request":request,"truth":{BIND:deepcopy(binding),ADMISSION:limits},"independent_measurements":instruments}


def _scope(frozen):
    return (frozen.get("profile") == "E03" and frozen.get("gate") == "G06" and frozen.get("fixtures") == []
            and frozen.get("observables") == list(OBSERVABLES) and set(frozen.get("instruments",{})) == set(OBSERVABLES)
            and all(frozen["instruments"][k].get("identity") == _metric(k) for k in OBSERVABLES))


def validate_request(request,frozen,truth):
    binding = request.get(BIND)
    if binding is None:
        check(request.get("wp04Qualification") != SCHEMA and BIND not in truth,"keep frozen separate camera evaluation binding")
        return None
    expected,limits = recipe(binding)
    limits["maximumEditErrorMetres"] = binding["edit"]["maximumErrorMetres"]
    check(_scope(frozen) and binding == truth.get(BIND) and truth.get(ADMISSION) == limits
          and all(request.get(k) == v for k,v in expected.items()),"actual independently frozen recipe or evidence changed")
    return binding


def seal(compiled,*,identity,evidence,independent_group,stratum,annex_clauses,instruments,budget):
    from .wp04_instrument_enrollment import seal_verified_wp04_request

    check(compiled["schema"] == SCHEMA and set(instruments) == {_metric(k) for k in OBSERVABLES}
          and all(isinstance(i,NativeIndependentInstrument) and i.metric == k for k,i in instruments.items())
          and all(map(_token,(identity,evidence,independent_group,stratum))),"actual independently signed instrument closure is required")
    task = dict(identity=identity,evidence=evidence,independent_group=independent_group,stratum=stratum,profile="E03",
                request=seal_verified_wp04_request(compiled,instruments,budget),truth=compiled["truth"])
    row = {k:task[k] for k in ("identity","evidence","independent_group","stratum","profile")}
    frozen = {key:{"identity":i.metric,"owner":i.owner,"revision":i.revision,"kind":"exact"}
              for key,i in ((k,instruments[_metric(k)]) for k in OBSERVABLES)}
    row.update(gate="G06",fixtures=[],observables=list(OBSERVABLES),annexClauses=list(annex_clauses),instruments=frozen,
               requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def measurement_input(task,frozen,observed):
    item = observed.conventional.get(OUTPUT)
    check(task["request"].get("wp04Qualification") == SCHEMA and _scope(frozen) and isinstance(item,dict),
          "mixed scene qualification cannot substitute other G06 evidence")
    return {**task,"truth":{ADMISSION:task["truth"][ADMISSION]},
            "request":{"qualification":SCHEMA,"fullRequestDigest":frozen["requestDigest"],"fullTruthDigest":frozen["truthDigest"]}}, replace(
        observed,native_state={k:observed.native_state[k] for k in ("files","receiversBefore","receiversAfter")},
        receipts=[],conventional={OUTPUT:item})
