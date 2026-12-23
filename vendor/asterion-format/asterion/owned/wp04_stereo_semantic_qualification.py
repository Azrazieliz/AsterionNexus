"""Sealed G06 enrollment for ordinary stereo source-face roles and native GLB reimport."""
from copy import deepcopy
from dataclasses import replace
from fractions import Fraction
from hashlib import sha256
import math
import struct

from .conformance import NativeIndependentInstrument,reserved
from .independent_metrics import compile_instrument
from .native_evaluation import observed_fingerprint
from .wp04_continuous_observation import fail
from .wp04_depth_observation import intersect,projection,vec

SCHEMA="asterion.wp04.g06-stereo-semantic-surface/1"
METRIC="G06/E03/ordinary-stereo-semantic/held_out_views"
OUTPUT="wp04-g06-stereo-semantic-surface"
PINS=("namespace","revision","signedManifestChunk","closureDigest")
EXTRA="asterionStereoObservedRegions"
UNKNOWN={"stereo-region-unobserved","stereo-region-conflicted"}


def _sha(v):
    return isinstance(v,str) and len(v)==64 and all(x in "0123456789abcdef" for x in v)


def _bounded(v):
    return type(v) is int and 0<v<=2**31


def _number(v):
    return type(v) in (int,float) and math.isfinite(v)


def _own(v,source):
    return isinstance(v,str) and v.startswith(source["namespace"]+":")


def _ref(name,pointer):
    return {"observedStep":name,"pointer":pointer}


def _recipe(binding):
    fields={"producer","original","production","fittedOriginals","captureRoots","heldout","reader","maximumRays"}
    if not isinstance(binding,dict) or set(binding)!=fields:
        fail("G06 stereo roles need actual ordinary E03, signed calibration and separate held-out media")
    producer,original,production,reader=(binding[k] for k in ("producer","original","production","reader"))
    for src in (producer,original):
        if (not isinstance(src,dict) or set(src)!=set(PINS) or not isinstance(src["namespace"],str) or not src["namespace"]
                or not all(_sha(src[k]) for k in PINS[1:])):
            fail("G06 stereo requires two exact independently signed immutable file closures")
    if producer["namespace"]==original["namespace"]:
        fail("Stereo source-fit and independently held-out originals cannot share their authority file")
    if (not isinstance(production,dict) or set(production)!={"card","operation","calibrationObject","capture","seed","decodeOperation"}
            or not all(_own(production[k],producer) for k in ("card","calibrationObject"))
            or not isinstance(production["operation"],str) or not production["operation"].startswith("produce/calibrated-stereo/")
            or not isinstance(production["capture"],str) or not production["capture"] or type(production["seed"]) is not int
            or not isinstance(production["decodeOperation"],str) or not production["decodeOperation"].endswith("/inspect-glb")):
        fail("Use the actual stereo capture selector and exact E03 conventional source codec")
    names={"maximumBytes","maximumNodes","maximumVertices","maximumTriangles","maximumTexturePixels"}
    if (not isinstance(reader,dict) or set(reader)!=names or not all(_bounded(v) for v in reader.values())
            or reader["maximumBytes"]!=1<<20 or not _bounded(binding["maximumRays"])):
        fail("G06 stereo convention registers the exact same one-page byte limit as the native original read")
    fitted,roots=binding["fittedOriginals"],binding["captureRoots"]
    if (not isinstance(fitted,list) or len(fitted)!=2 or not all(_sha(v) for v in fitted) or len(set(fitted))!=2
            or not isinstance(roots,list) or not roots or not all(_sha(v) for v in roots) or len(set(roots))!=len(roots)):
        fail("Actual calibrated fitted pair and author-owned capture lineage must remain distinct from evaluation")
    card=production["card"]
    action={"method":"derivativeAction","object":card,"action":"produce","namespace":producer["namespace"],"revision":producer["revision"]}
    steps=[{"id":"calibration","kind":"request","file":"producer","request":{"method":"nativeQuery","operation":"get","kind":"objects",
        "id":production["calibrationObject"],"pointer":"/payload/calibratedStereo"}},
        {"id":"prepare","kind":"request","file":"producer","request":{**action,"operation":"prepare"}},
        {"id":"stereo","kind":"request","file":"producer","request":{**action,"operation":"invoke","inputs":{
            "capture":production["capture"],"seed":production["seed"],"revision":producer["revision"]}}},
        {"id":"construction","kind":"request","file":"producer","request":{"method":"nativeQuery","operation":"get","kind":"objects",
            "id":_ref("stereo","/construction"),"pointer":"/payload"}},
        {"id":"export","kind":"request","file":"producer","request":{"method":"nativeExport","object":_ref("stereo","/outputs/0/object"),
            "format":"glb"},"artifacts":[{"id":"semantic-glb","pointer":""}]},
        {"id":"exact-native-reimport","kind":"request","file":"producer","request":{"method":"nativeQuery","operation":"readResource",
            "id":_ref("export","/resource"),"start":0,"end":_ref("export","/size")}},
        {"id":"native-source-decoder","kind":"request","file":"producer","request":{"method":"nativeInvoke",
            "operation":production["decodeOperation"],"inputs":{"bytes":_ref("exact-native-reimport","/bytes")}}}]
    readers={"semantic-glb":{**reader,"mediaTypes":["model/gltf-binary"],"maximumPoses":1,"poses":[{}],"includeGeometry":True}}
    archives=binding["heldout"]
    if not isinstance(archives,list) or not 2<=len(archives)<=8:
        fail("Two or more separately owned actual raw held-out views are required for stereo semantic qualification")
    observed_roles=set();media=set(fitted);capture_roots=set(roots);rays=0;centres=set()
    for i,row in enumerate(archives):
        fields={"object","resource","sha256","evidenceRoot","maximumBytes","maximumPixels","projection","rays","captureLineage"}
        if (not isinstance(row,dict) or set(row)!=fields or not all(_own(row[key],original) for key in ("object","resource"))
                or not _sha(row["sha256"]) or row["sha256"] in media or not _sha(row["evidenceRoot"]) or row["evidenceRoot"] in capture_roots
                or not isinstance(row["captureLineage"],list) or not row["captureLineage"] or not all(_sha(v) for v in row["captureLineage"])
                or set(row["captureLineage"])&set(roots) or not all(_bounded(row[k]) for k in ("maximumBytes","maximumPixels"))):
            fail("Raw withheld semantic media or exact calibrated acquisition lineage overlaps construction")
        media.add(row["sha256"]);capture_roots.add(row["evidenceRoot"])
        center,_,_=projection(row["projection"])
        if center in centres:fail("Independent stereo semantic views must have physically distinct camera origins")
        centres.add(center)
        marks=row["rays"]
        if not isinstance(marks,list) or not 2<=len(marks)<=64:
            fail("Each actual withheld original needs an independently frozen finite semantic ray population")
        pixels=set()
        for ray in marks:
            if (not isinstance(ray,dict) or set(ray)!={"pixel","role","rgba","depthMetres","maximumErrorMetres"}
                    or not isinstance(ray["pixel"],list) or len(ray["pixel"])!=2 or any(type(v) is not int or v<0 for v in ray["pixel"])
                    or tuple(ray["pixel"]) in pixels or not isinstance(ray["role"],str) or not 1<=len(ray["role"])<=128
                    or ray["role"] in UNKNOWN or not isinstance(ray["rgba"],list) or len(ray["rgba"])!=4
                    or any(type(v) is not int or not 0<=v<=255 for v in ray["rgba"]) or ray["rgba"][3]==0
                    or not all(_number(ray[v]) and ray[v]>0 for v in ("depthMetres","maximumErrorMetres"))):
                fail("Independent original semantic point must carry distinct calibrated pixel, signed naming and measured depth")
            observed_roles.add(ray["role"]);pixels.add(tuple(ray["pixel"]));rays+=1
        name="semantic-original-"+str(i)
        steps.append({"id":name,"kind":"request","file":"original","request":{"method":"nativeQuery","operation":"get","kind":"objects",
            "id":row["object"],"limit":1},"artifacts":[{"id":name,"pointer":"/records/0/payload"}]})
        readers[name]={"mediaTypes":["image/png"],"maximumBytes":row["maximumBytes"],"maximumPixels":row["maximumPixels"],"maximumFrames":1}
    if len(observed_roles)<2:
        fail("A single default semantic label cannot qualify actual scoped stereo role correspondence")
    request={"wp04Qualification":SCHEMA,"wp04StereoSemanticSurface":deepcopy(binding),
        "experiments":{"candidate":{"schema":"asterion.native-experiment/1","immutableReceivers":["producer","original"],"steps":steps}},
        "outputObservations":{"candidate":readers}}
    return request,{"actualHeldOutRays":rays,"actualHeldOutOrigins":len(centres),"actualHeldOutRoles":sorted(observed_roles)}


def _stereo_geometry(records,native,binding,budget):
    artifact=records["semantic-glb"]
    doc=artifact["decoded"]["document"]
    pose,=artifact["decoded"]["poses"]
    shape,=pose["primitives"]
    active=doc["scenes"][doc["scene"]]["nodes"]
    scope=doc["extras"][EXTRA]
    if active!=[shape["node"]] or shape["mode"]!=4 or shape["skinJoints"] or shape["morphTargets"]:
        fail("Actual conventional stereo display substitutes an unrelated active geometric or rigged primitive")
    labels=scope["faceLabels"]
    xyz=shape["actualPositions"];indices=shape["actualIndices"]
    if (scope["schema"]!="asterion.stereo-observed-face-labels/1" or scope["sourceSha256"]!=binding["fittedOriginals"]
            or scope["taxonomyAuthority"] is not False or len(indices)!=3*len(labels)):
        fail("Actual GLB has no valid exact original stereo face role roster")
    # Hash original wire atoms, not reserialized transformed points. In
    # ordinary IEEE-754 geometry -0 is a real bit pattern, even when the
    # separately evaluated identity transform presents it as +0.
    raw=artifact["encoded"]
    json_length=struct.unpack_from("<I",raw,12)[0]
    begin=20+json_length
    bin_length,kind=struct.unpack_from("<II",raw,begin)
    if kind!=0x004E4942 or begin+8+bin_length!=len(raw):
        fail("Stereo roles require exactly the reopened complete embedded conventional buffer")
    wire_primitive=doc["meshes"][doc["nodes"][shape["node"]]["mesh"]]["primitives"][shape["primitive"]]
    binary=sha256(b"ASTERION-original-observed-face-labels-f32-u32/1\0")
    binary.update(struct.pack("<QQ",len(xyz),len(indices)))
    for index,count,component_type,shape_type,width in (
            (wire_primitive["attributes"]["POSITION"],len(xyz),5126,"VEC3",12),
            (wire_primitive["indices"],len(indices),5125,"SCALAR",4)):
        accessor=doc["accessors"][index];view=doc["bufferViews"][accessor["bufferView"]]
        offset=accessor.get("byteOffset",0);start=view.get("byteOffset",0)+offset;extent=count*width
        if (accessor["componentType"]!=component_type or accessor["type"]!=shape_type or accessor["count"]!=count
                or accessor.get("normalized") or "sparse" in accessor or view["buffer"]!=0 or "byteStride" in view
                or not 0<=offset<=offset+extent<=view["byteLength"] or not 0<=start<=start+extent<=bin_length):
            fail("Stereo scoped face labels require actual packed typed Float32 and Uint32 wire atoms")
        at=begin+8+start
        with memoryview(raw) as encoded:
            for block in range(at,at+extent,65536):
                span=encoded[block:min(block+65536,at+extent)]
                budget.charge(work=len(span));binary.update(span)
    component=scope["component"].encode("utf-8")
    binary.update(struct.pack("<I",len(component))+component)
    for pin in scope["sourceSha256"]:binary.update(pin.encode("ascii"))
    for role in labels:
        raw=role.encode("utf-8");budget.charge(work=len(raw)+4);binary.update(struct.pack("<I",len(raw))+raw)
    if binary.hexdigest()!=scope["geometrySha256"]:
        fail("Original semantic labels do not refer to this actual reopened binary32 and oriented uint32 surface")
    source=native["steps"]["native-source-decoder"]["result"]["result"]
    restored,=source["parts"]
    attachment=restored.get("stereoSemanticAttachment")
    if (source["sourceSha256"]!=artifact["sha256"] or not isinstance(attachment,dict) or attachment["faceLabels"]!=labels
            or attachment["geometrySha256"]!=scope["geometrySha256"] or attachment["originalAcquisitionAuthorityEstablished"] is not False
            or attachment["taxonomyAuthority"] is not False):
        fail("Actual ordinary native re-import lost or inflated the conventional observed surface roles")
    return xyz,indices,labels


def observe_stereo_semantic(native,records,binding,budget):
    before=native["receiversBefore"];expected={"producer":binding["producer"],"original":binding["original"]}
    if (set(before)!=set(expected) or before!=native["receiversAfter"] or any(
            before[role].get("authority")!="authorized-for-observation" or before[role].get("materialized") is not True
            or any(before[role].get(key)!=expected[role][key] for key in PINS) for role in expected)):
        fail("Actual stereo qualification changed a signed source or used an unrelated native closure")
    collection,=native["steps"]["calibration"]["result"]["records"]
    signed=collection["value"]
    if (collection["id"]!=binding["production"]["calibrationObject"] or
            signed["schemaData"]["sourceSha256"]!=binding["fittedOriginals"] or signed["captureLineage"]!=binding["captureRoots"]):
        fail("Selected ordinary calibrated capture does not refer to the actual fitted evidence partition")
    prompt=native["steps"]["prepare"]["result"]["actionPrompt"]
    choices=[c for c in prompt["parameterControls"] if c["id"]=="capture"]
    rec,=native["steps"]["construction"]["result"]["records"]
    construction=rec["value"]
    if (len(choices)!=1 or binding["production"]["capture"] not in {o["value"] for o in choices[0]["options"]}
            or construction["surfaceProducer"]!=binding["production"]["operation"] or construction["empiricalAcceptance"]!="pending"
            or construction["exportVerification"]["sourceSha256"]!=records["semantic-glb"]["sha256"]):
        fail("Actual ordinary button capture or independently requested exported GLB did not come from the enrolled production")
    xyz,indices,labels=_stereo_geometry(records,native,binding,budget)
    native_parts=construction["asset"]["components"]
    frame_id=construction["asset"]["frame"]
    if (len(native_parts)!=1 or native_parts[0]["faceLabels"]!=labels or not isinstance(frame_id,str) or not frame_id
            or construction["asset"]["lengthUnit"]!="m"):
        fail("Editable native semantic surface and actual conventional metric role incidence differ")
    actual_roles=set();rays=0;probes=0
    with reserved(budget,len(xyz)*1024+len(indices)*512+16384):
        points=[vec(p,3) for p in xyz]
        faces=[tuple(points[v] for v in indices[i:i+3]) for i in range(0,len(indices),3)]
        for i,witness in enumerate(binding["heldout"]):
            identity="semantic-original-"+str(i)
            original=records[identity]
            result,=native["steps"][identity]["result"]["records"]
            payload=result["payload"];capture=payload["captureAuthority"]
            if (result["id"]!=witness["object"] or payload["resource"]!=witness["resource"] or original["sha256"]!=witness["sha256"]
                    or any(original[k]!=binding["original"][k] for k in ("namespace","revision"))
                    or capture["mediaSha256"]!=witness["sha256"] or capture["evidenceRoot"]!=witness["evidenceRoot"]
                    or capture["partition"]!="heldout" or capture["captureLineage"]!=witness["captureLineage"]
                    or not isinstance(capture["sourceWork"],str) or not capture["sourceWork"] or capture["sourceWork"]==signed["sourceWork"]
                    or capture["measurementState"]!="source-asserted-measured" or capture["calibration"]["projection"]!=witness["projection"]
                    or capture["calibration"]["frame"]!=frame_id or capture["calibration"]["lengthUnit"]!="m"
                    or capture["calibration"]["depthConvention"]!="projective-denominator"
                    or capture["calibration"]["imageOrigin"]!="top-left-pixel-centers"):
                fail("Held-out role observation did not reopen its actual separately signed calibrated original")
            frame,=original["decoded"]["frames"]
            image=frame["rgba"];width,height=frame["width"],frame["height"]
            origin,inverse,_=projection(witness["projection"])
            for ray in witness["rays"]:
                x,y=ray["pixel"]
                if not 0<=x<width or not 0<=y<height or list(image[4*(y*width+x):4*(y*width+x+1)])!=ray["rgba"]:
                    fail("Independently decoded original semantic witness pixel differs from its frozen raw evidence")
                direction=inverse((x,y,1));best=None;first=set()
                for triangle,label in zip(faces,labels,strict=True):
                    probes+=1
                    if probes>binding["maximumRays"]:fail("G06 independent exact semantic ray budget exhausted")
                    budget.charge(work=512)
                    depth=intersect(origin,direction,triangle)
                    if depth is not None:
                        if best is None or depth<best:best=depth;first={label}
                        elif depth==best:first.add(label)
                if (best is None or first!={ray["role"]} or abs(best-Fraction(ray["depthMetres"]))>Fraction(ray["maximumErrorMetres"])):
                    fail("Actual conventional first-hit depth/role contradicts an independent original",phase=i,pixel=ray["pixel"])
                actual_roles.update(first);rays+=1
    return {"actualHeldOutRays":rays,"actualHeldOutOrigins":len(binding["heldout"]),"actualHeldOutRoles":sorted(actual_roles),
        "actualNativeReopenedSemanticFaces":len(labels),"taxonomyAuthority":False}


def compile_stereo_semantic_qualification(*,binding,owner_policy,max_input_bytes):
    request,admission=_recipe(binding)
    fields=[{"actual":"/"+f,"truth":"/"+f,"relation":"equal"} for f in admission]
    fields.append({"actual":"/taxonomyAuthority","relation":"equal","literal":False})
    instrument={"operation":"evaluation.measure/"+METRIC,"export_policy":deepcopy(owner_policy),"max_input_bytes":max_input_bytes,
        "specification":{"schema":"asterion.independent-measurement/1","metric":METRIC,"measure":"assertions","kind":"exact",
            "actual":"/conventional/"+OUTPUT,"truth":"/wp04StereoSemanticAdmission","maximumElements":4096,"maximumChecks":len(fields),
            "maximumLoss":0,"checks":fields,"observationScope":"Actual ordinary E03 capture control, exact native GLB reimport and separately scanned independent original first-hit regions."}}
    compile_instrument(instrument)
    return {"schema":SCHEMA,"request":request,"independent_measurements":[instrument],
        "truth":{"wp04StereoSemanticTruth":deepcopy(binding),"wp04StereoSemanticAdmission":admission}}


def validate_stereo_semantic_request(request,frozen,truth):
    binding=request.get("wp04StereoSemanticSurface")
    if binding is None:
        if request.get("wp04Qualification")==SCHEMA or "wp04StereoSemanticTruth" in truth:
            fail("Independent stereo semantic release-scope lost its signed original cohort")
        return None
    expected,admission=_recipe(binding)
    if (frozen.get("profile")!="E03" or frozen.get("gate")!="G06" or frozen.get("fixtures")!=[]
            or binding!=truth.get("wp04StereoSemanticTruth") or admission!=truth.get("wp04StereoSemanticAdmission")
            or any(expected[k]!=request.get(k) for k in expected)):
        fail("Normal stereo semantic E03 recipe differs from actual frozen independent scope")
    return binding


def seal_stereo_semantic_task(compiled,*,identity,evidence,independent_group,stratum,annex_clauses,instruments,budget):
    from .wp04_instrument_enrollment import seal_verified_wp04_request
    instrument=instruments.get(METRIC)
    if (compiled["schema"]!=SCHEMA or set(instruments)!={METRIC} or not isinstance(instrument,NativeIndependentInstrument)
            or instrument.metric!=METRIC or not all(isinstance(v,str) and v for v in (identity,evidence,independent_group,stratum))):
        fail("G06 signed exact stereo semantic-surface instrument and separate original scope required")
    task={"identity":identity,"evidence":evidence,"independent_group":independent_group,"stratum":stratum,"profile":"E03",
          "request":seal_verified_wp04_request(compiled,instruments,budget),"truth":compiled["truth"]}
    row={key:task[key] for key in ("identity","evidence","independent_group","stratum","profile")}
    row.update(gate="G06",fixtures=[],observables=["held_out_views"],annexClauses=list(annex_clauses),
        instruments={"held_out_views":{"identity":METRIC,"owner":instrument.owner,"revision":instrument.revision,"kind":"exact"}},
        requestDigest=observed_fingerprint(task["request"],budget),truthDigest=observed_fingerprint(task["truth"],budget))
    return row,task


def stereo_semantic_measurement_input(task,frozen,observed):
    if (task["request"].get("wp04Qualification")!=SCHEMA or frozen.get("profile")!="E03" or frozen.get("gate")!="G06"
            or frozen.get("fixtures")!=[] or frozen.get("observables")!=["held_out_views"]
            or frozen["instruments"]["held_out_views"].get("identity")!=METRIC):
        fail("One scoped independent stereo instrument cannot masquerade as complete spatial verification")
    summary=observed.conventional.get(OUTPUT)
    if not isinstance(summary,dict):fail("Required actual stereo role and held-out projection observations are missing")
    return {**task,"truth":{"wp04StereoSemanticAdmission":task["truth"]["wp04StereoSemanticAdmission"]},
            "request":{"qualification":SCHEMA,"fullRequestDigest":frozen["requestDigest"],"fullTruthDigest":frozen["truthDigest"]}},replace(
        observed,native_state={key:observed.native_state[key] for key in ("files","receiversBefore","receiversAfter")},receipts=[],
        conventional={OUTPUT:summary})
