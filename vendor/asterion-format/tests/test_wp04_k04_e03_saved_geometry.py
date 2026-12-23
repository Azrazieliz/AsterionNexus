"""Future ordinary signed E03 → K04 → saved editable GLB acceptance.

The execution phase must supply acquired E03/K04 files, separately signed
compatibility and world-geometry truth, and actual authorized RGB-D originals.
This source neither constructs those assets nor establishes artistic coverage.
"""
from copy import deepcopy
from hashlib import sha256
import json
from math import dist, isfinite
import os
from pathlib import Path
import struct
import tempfile
from uuid import UUID

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.independent_glb import IndependentGLB
from asterion.owned.independent_package import IndependentPackageReader, Limits
from asterion.store import Fault


def _file_pin(spec, budget, maximum, operation=None, truth=None):
    path=Path(spec["path"])
    assert 0<path.stat().st_size<=maximum
    with path.open("rb") as source:
        options=spec["openOptions"]
        with IndependentPackageReader(source,budget,revision=spec["revision"],trusted_keys=options["trustedKeys"],
                revoked_keys=options.get("revokedKeys",()),minimum_epoch=options.get("minimumEpochs",{}),
                limits=Limits(read_bytes=maximum,closure_bytes=maximum)) as reader:
            report=reader.report()
            assert report["authority"]=="authorized-for-observation"
            assert all(report[k]==spec[k] for k in ("namespace","revision","signedManifestChunk","profile"))
            closure=reader.closure()
            assert closure["complete"] and closure["closureDigest"]==spec["closureDigest"]
            mechanism=None
            if operation:
                raw=reader.selected.info["exports"][operation][0]
                mechanism=":".join(str(UUID(bytes=raw[i:i+16])) for i in (0,16))
                with reader.semantic_record("mechanisms",mechanism) as record:
                    assert record is not None
            if truth:
                with reader.semantic_record("objects",truth["object"],with_payload_digest=True) as record:
                    assert record is not None and record[1]==truth["payloadSha256"]
            reader.unchanged_source()
        source.seek(0)
        digest=sha256()
        count=0
        while block:=source.read(65536):
            count+=len(block)
            assert count<=maximum
            budget.charge(work=len(block))
            digest.update(block)
        assert count==report["physicalBytes"]
    return {"profile":report["profile"],"revision":report["revision"],"manifest":report["signedManifestChunk"],
            "closure":closure["closureDigest"],"physicalSha256":digest.hexdigest(),"mechanism":mechanism}


def _attach(library,receiver,receiver_spec,owner,owner_access,*,lease_id,selectors,operations):
    options=owner["openOptions"]
    assert 0<=options["observedTime"]<owner_access["expires"]<=options["observedTime"]+3600
    assert owner_access["cost"]>0
    purpose="private qualification of ordinary E03 with the independently evaluated Style"
    lease={"id":lease_id,"namespace":owner["namespace"],"revision":owner["revision"],"caller":receiver_spec["namespace"],
        "issuer":owner["namespace"],"purpose":purpose,"operations":operations,"selectors":selectors,"effects":[],
        "not_before":options["observedTime"],"expires":owner_access["expires"],"cost":owner_access["cost"],"retention":["local","export"],
        "delegate":False,"epoch":0,"parent":None}
    with library.open(owner["path"],**{**options,"revision":owner["revision"],"edit":True,"compute":False,
            "signingKeyFile":owner_access["signingKeyFile"]}) as session:
        issued=session.request({"method":"clipIssue","caller":lease["caller"],"lease":lease})
    assert issued["receiverUnchanged"] and issued["lease"]==lease and issued["manifestChunk"]==owner["signedManifestChunk"]
    result=receiver.request({"method":"clipAttach","namespace":lease["namespace"],"revision":lease["revision"],
        "manifestChunk":issued["manifestChunk"],"policy":{"title":owner["profile"],"purpose":purpose,
            "activeLease":lease_id,"leases":[{"lease":issued["lease"],"proof":issued["proof"]}],"bindings":{}}})
    return {k:result[k] for k in ("namespace","revision","lease","lease_epoch","generation")}


def _production(session, card, inputs):
    return session.request({"method":"derivativeAction","operation":"invoke","object":card,"action":"produce","inputs":inputs})


def _saved_output(session,result,destination,active,budget,maximum_bytes):
    assert result["state"]=="unaccepted-candidate" and result["published"] is False
    assert result["actionResult"]["canonicalPublication"] is False
    assert (result["namespace"],result["revision"])==(active["namespace"],active["revision"])
    assert len(result["outputs"])==len(result["artifacts"])==1
    handle,=result["artifacts"]
    conventional=session.request({"method":"nativeExport","object":result["outputs"][0]["object"],"format":"glb"})
    assert all(conventional[k]==handle[k] for k in ("resource","revision","size","mime"))
    assert conventional["mime"]=="model/gltf-binary" and 0<conventional["size"]<=maximum_bytes
    digest=sha256()
    count=0
    with destination.open("xb") as output:
        for block in session.stream(conventional["resource"],handle["revision"],0,handle["size"],handle=handle):
            count+=len(block)
            assert count<=handle["size"]
            budget.charge(work=len(block),output=len(block))
            digest.update(block)
            output.write(block)
        output.flush()
        os.fsync(output.fileno())
    assert count==handle["size"] and digest.hexdigest()==handle["sha256"]
    result=session.request({"method":"nativeQuery","operation":"get","kind":"objects","id":result["construction"],"pointer":"/payload"})
    assert result["complete"] and len(result["records"])==1
    construction=result["records"][0]["value"]
    assert construction["exportVerification"]["state"]=="verified-structure"
    assert construction["exportVerification"]["sourceSha256"]==digest.hexdigest()
    return construction


def _geometries(reader):
    result={}
    for primitive in reader.pose(include_geometry=True)["primitives"]:
        node=reader.document["nodes"][primitive["node"]]
        key=(node["name"],primitive["primitive"])
        assert key not in result and primitive["mode"]==4
        mesh=reader.document["meshes"][node["mesh"]]["primitives"][primitive["primitive"]]
        material=reader.document.get("materials",[])[mesh["material"]] if "material" in mesh else None
        result[key]={"vertices":primitive["actualPositions"],"faces":primitive["actualIndices"],
            "uv":primitive["actualTextureCoordinates"],"material":material,"node":node,"mesh":mesh}
    return result


def _observe_saved_pair(base_path,styled_path,edit_path,ordinary,styled,truth,budget):
    """Evaluate actual saved accessors and an independent conventional edit.

    The scope deliberately uses a stable unrigged production component with
    one active primitive and preserved UV chart; it makes no claims for all
    styles, cameras, deformers or acquisition.
    """
    extent=sum(path.stat().st_size for path in (base_path,styled_path))
    budget.charge(reserve=extent*7)
    index_reserve=0
    try:
        base,other=base_path.read_bytes(),styled_path.read_bytes()
        assert len(base)+len(other)==extent and sha256(base).digest()!=sha256(other).digest()
        envelope=truth["readerLimits"]
        with IndependentGLB(base,budget,**envelope) as raw_base,IndependentGLB(other,budget,**envelope) as raw_style:
            before,after=_geometries(raw_base),_geometries(raw_style)
            assert set(before)==set(after)
            anchor_components={row["component"] for row in truth["protected"]}
            key=(truth["targetComponent"],0)
            assert key in before and anchor_components=={key[0]} and len(truth["protected"])>=2
            assert all(k[1]==0 for k in before if k[0]==key[0])
            unaffected=set(truth["untouchedComponents"])
            assert unaffected and unaffected=={k[0] for k in before}-{key[0]}
            # Compare observed incidence, explicit UVs and conventional
            # materials from the saved bytes, not the native producer summary.
            for k in before:
                assert before[k]["faces"]==after[k]["faces"]
                assert before[k]["uv"]==after[k]["uv"] and before[k]["material"]==after[k]["material"]
                if k[0] in unaffected:
                    assert before[k]["vertices"]==after[k]["vertices"]
            assert before[key]["uv"],"This case requires editable textured geometry, not a display-only proxy"
            policy=truth["maximumWireErrorMetres"]
            assert 0.<policy<=1e-4
            def part(construction,name):
                matches=[p for p in construction[name]["components"] if p["id"]==key[0]]
                assert len(matches)==1
                return matches[0]
            baseline_source=part(ordinary,"surfaceSourceAsset")
            styled_source=part(styled,"surfaceSourceAsset")
            native_before,native_after=part(ordinary,"asset"),part(styled,"asset")
            assert native_before["sourceVertexWeights"]==native_after["sourceVertexWeights"]
            assert len(native_after["sourceVertexWeights"])==len(after[key]["vertices"])
            assert len(before[key]["vertices"])==len(after[key]["vertices"])
            baseline_required=next(r for r in ordinary["surfaceRequirements"]["components"] if r["component"]==key[0])
            frozen_indices=set()
            index_cost=len(before[key]["faces"])*64
            budget.charge(work=len(before[key]["faces"])+len(native_before["sourceVertexWeights"])*(
                len(truth["protected"])+1),reserve=index_cost)
            index_reserve=index_cost
            used=set(before[key]["faces"])
            def rows(index):
                found=tuple(i for i,w in enumerate(native_before["sourceVertexWeights"])
                    if w==[[index,1.0]] and i in used)
                assert found,"Anchor must be represented on a real active conventional face"
                return found
            for anchor in truth["protected"]:
                index=anchor["sourceVertex"]
                assert index in baseline_required["protectedVertices"] and index not in frozen_indices
                frozen_indices.add(index)
                assert baseline_source["vertices"][index]==styled_source["vertices"][index]
                for i in rows(index):
                    assert before[key]["vertices"][i]==after[key]["vertices"][i]
                    assert dist(after[key]["vertices"][i],anchor["worldMetres"])<=policy
            moved=truth["moved"]
            assert moved["sourceVertex"] not in frozen_indices and dist(moved["beforeWorldMetres"],moved["afterWorldMetres"])>8*policy
            moved_rows=rows(moved["sourceVertex"])
            for i in moved_rows:
                assert dist(before[key]["vertices"][i],moved["beforeWorldMetres"])<=policy
                assert dist(after[key]["vertices"][i],moved["afterWorldMetres"])<=policy
            # A conventional editor changes the document itself, not a
            # separate rendering override. Keep graph, topology and material
            # intact; change every UV seam copy of the same actual point.
            target=after[key]
            assert not any(k in target["node"] for k in ("skin","matrix","scale","rotation","translation"))
            node_index=next(i for i,v in enumerate(raw_style.document["nodes"]) if v is target["node"])
            assert node_index not in raw_style.parents
            attributes=target["mesh"]["attributes"]
            accessor=raw_style.document["accessors"][attributes["POSITION"]]
            assert accessor["componentType"]==5126 and accessor["type"]=="VEC3" and "sparse" not in accessor
            view=raw_style.document["bufferViews"][accessor["bufferView"]]
            chunks=12
            while struct.unpack_from("<I",other,chunks+4)[0]!=0x004E4942:
                chunks+=8+struct.unpack_from("<I",other,chunks)[0]
            start=chunks+8+view.get("byteOffset",0)+accessor.get("byteOffset",0)
            stride=view.get("byteStride",12)
            edited=bytearray(other)
            local_edits={}
            delta=truth["conventionalEditDeltaMetres"]
            assert len(delta)==3 and all(isfinite(x) for x in delta) and dist(delta,(0,0,0))>8*policy
            for i in moved_rows:
                assert i<accessor["count"]
                at=start+i*stride
                original=struct.unpack_from("<3f",other,at)
                assert list(original)==target["vertices"][i]
                edited_value=tuple(x+y for x,y in zip(original,delta,strict=True))
                struct.pack_into("<3f",edited,at,*edited_value)
                local_edits[i]=list(struct.unpack_from("<3f",edited,at))
                assert local_edits[i]!=target["vertices"][i]
            # glTF POSITION min/max are part of the portable document
            # contract. Recompute the actual edited extent and preserve the
            # existing graph and BIN envelope, rather than stale bounds.
            bounds=([float("inf")]*3,[-float("inf")]*3)
            budget.charge(work=accessor["count"]*24)
            for index in range(accessor["count"]):
                position=struct.unpack_from("<3f",edited,start+index*stride)
                for axis,value in enumerate(position):
                    bounds[0][axis]=min(bounds[0][axis],value)
                    bounds[1][axis]=max(bounds[1][axis],value)
            accessor["min"],accessor["max"]=bounds
            encoded=json.dumps(raw_style.document,separators=(",",":"),allow_nan=False).encode("utf-8")
            encoded+=b" "*(-len(encoded)%4)
            assert len(encoded)<=chunks+4096
            total=20+len(encoded)+len(edited)-chunks
            with edit_path.open("xb") as writer:
                budget.charge(work=total,output=total)
                writer.write(struct.pack("<4sIIII",b"glTF",2,total,len(encoded),0x4E4F534A))
                writer.write(encoded)
                writer.write(memoryview(edited)[chunks:])
                writer.flush()
                os.fsync(writer.fileno())
            assert edit_path.stat().st_size==total
            with IndependentGLB(edit_path.read_bytes(),budget,**envelope) as rereader:
                rewritten=rereader.document["accessors"][attributes["POSITION"]]
                assert (rewritten["min"],rewritten["max"])==bounds
                reedited=_geometries(rereader)
                assert set(reedited)==set(after)
                for k in after:
                    assert all(reedited[k][f]==after[k][f] for f in ("faces","uv","material"))
                    expected=[local_edits.get(i,v) if k==key else v for i,v in enumerate(after[k]["vertices"])]
                    assert reedited[k]["vertices"]==expected
    finally:
        budget.release(extent*7+index_reserve)


def test_future_signed_k04_styles_ordinary_e03_and_saves_independently_editable_geometry():
    case_path=os.environ.get("ASTERION_WP04_K04_E03_SAVED_GEOMETRY_CASE")
    if not case_path:
        raise OwnedFault("unacquired_acceptance_case","Enroll actual ordinary E03/K04, independent case/conformance, and authorized original depth captures")
    case=json.loads(Path(case_path).read_text(encoding="utf-8"))
    roles={"geometry":"E03","style":"K04","evaluator":None,"original":None}
    files=case["files"]
    if (case.get("schema")!="asterion.wp04.k04-e03-saved-geometry-case/1" or set(files)!=set(roles)
            or not {"product_execution","independent_evaluation","private_fixture_clip_authorization"}<=set(case["phaseGrants"])):
        raise OwnedFault("execution_not_authorized","Actual native conformance, owned computation and private exports belong to the later authorized phase")
    assert len({f["namespace"] for f in files.values()})==len(files)
    assert all(not f["openOptions"].get("dependencies") for f in files.values())
    assert all(files[role]["profile"]==profile for role,profile in roles.items() if profile)
    assert len({f["openOptions"]["observedTime"] for f in files.values()})==1
    library=NativeLibrary(case["nativeLibrary"])
    budget=Budget(**case["observationBudget"])
    maximum=case["maximumSignedPackageBytes"]
    def pins():
        return {role:_file_pin(f,budget,maximum,"style.apply" if role=="style" else None,
            case["truth"] if role=="evaluator" else None) for role,f in files.items()}
    before=pins()
    evaluator=files["evaluator"]
    with library.open(evaluator["path"],**{**evaluator["openOptions"],"revision":evaluator["revision"],"edit":False}) as observer:
        response=observer.request({"method":"nativeQuery","operation":"get","kind":"objects","id":case["truth"]["object"],"pointer":"/payload"})
        assert response["complete"] and len(response["records"])==1
        truth=response["records"][0]["value"]
    assert truth["schema"]=="asterion.wp04.k04-e03-editable-style-truth/1"
    assert truth["sourcePartition"]=="protected-independent"
    assert truth["revisions"]=={role:file["revision"] for role,file in files.items() if role!="evaluator"}
    geometry=files["geometry"]
    options={**geometry["openOptions"],"revision":geometry["revision"],"compute":True,"edit":False,
        "dependencies":[{"path":f["path"],"revision":f["revision"]} for name,f in files.items() if name!="geometry"]}
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-e03-k04-style-") as tmp, library.open(
            geometry["path"],**options) as session:
        root=Path(tmp);journal=root/"conformance";journal.mkdir(mode=0o700)
        originals=truth["original"]["resources"]
        assert len(originals)>=2 and len({r["sha256"] for r in originals})==len(originals)
        original_scope=_attach(library,session,geometry,files["original"],case["originalLeaseAuthority"],
            operations=["query"],lease_id=truth["original"]["lease"],
            selectors=[{"object":r["object"],"path":""} for r in originals])
        style_scope=_attach(library,session,geometry,files["style"],case["styleLeaseAuthority"],
            operations=["invoke"],lease_id=truth["styleLease"],selectors=[{"object":before["style"]["mechanism"],"path":""}])
        form={"method":"derivativeAction","operation":"prepare","object":truth["productionCard"],"action":"produce"}
        def style_offers():
            prompt=session.request(form)["actionPrompt"]
            assert prompt["contract"]["inputs"]["styleSource"]
            slot,=(s for s in prompt["cooperationSlots"] if s["id"]=="styleSource")
            assert (slot["operation"],slot["requiredProfile"])==("style.apply","K04")
            return slot["offers"]
        assert not style_offers()
        limits=case["conformanceLimits"]
        assert set(limits)=={"maximumCases","maximumRecordBytes","maximumInvocationWork"}
        assert all(type(v) is int and v>0 for v in limits.values())
        verdict=session.request({"method":"nativeConformance","operation":"evaluate","executionAuthorized":True,
            "evaluationGrant":True,"object":truth["productionCard"],"slot":"styleSource",
            "source":{**style_scope,"operation":"style.apply"},"suite":truth["compatibilitySuite"],"journal":str(journal),
            "evaluator":{"namespace":evaluator["namespace"],"revision":evaluator["revision"],
                "signingKeyFile":case["evaluatorSigningKeyFile"]},"attach":True,**limits})
        assert verdict["complete"] and verdict["generalQualityAcceptance"] is False
        assert verdict["canonicalPublication"] is False and verdict["receiverParametersModified"] is False
        offer,=style_offers()
        assert offer["mechanism"]==before["style"]["mechanism"] and offer["profile"]=="K04"
        assert offer["binding"]==verdict["usableBinding"]
        conformance=verdict["binding"]["witness"]
        assert offer["binding"]["sourceRevision"]==conformance["source_revision"]==files["style"]["revision"]
        assert offer["binding"]["requirement"]==conformance["requirement"]
        assert offer["binding"]["offer"]==conformance["offer"]
        style={k:offer[k] for k in ("namespace","revision","operation","lease","lease_epoch","generation","binding")}
        assert style["lease"]==style_scope["lease"] and style["operation"]=="style.apply"
        # Independent geometry and Style are controlled; only the selected
        # real live K04 changes between the ordinary production requests.
        baseline=deepcopy(truth["inputs"])
        assert baseline["deterministic"] is True and baseline.get("styleSource") is None
        assert not any(baseline.get("nativeInputs",{}).values())
        base_path,style_path,edit_path=(root/n for n in ("unstyled.glb","styled.glb","styled-edited.glb"))
        standard=_production(session,truth["productionCard"],baseline)
        ordinary=_saved_output(session,standard,base_path,geometry,budget,case["maximumGlbBytes"])
        changed=_production(session,truth["productionCard"],{**baseline,"styleSource":style})
        styled=_saved_output(session,changed,style_path,geometry,budget,case["maximumGlbBytes"])
        assert ordinary["styleConstruction"] is None
        witness=styled["styleConstruction"]["source"]
        assert witness=={"namespace":files["style"]["namespace"],"revision":files["style"]["revision"],
            "mechanism":before["style"]["mechanism"],"receiverTrainingRequired":False}
        assert styled["styleConstruction"]["canonicalWrite"] is False
        lineage,=(r for r in styled["consumption"] if r["namespace"]==files["style"]["namespace"])
        assert not ordinary["consumption"] and lineage["revision"]==files["style"]["revision"]
        assert lineage["consumerRevision"]==geometry["revision"] and lineage["caller"]==geometry["namespace"]
        assert lineage["lease"]==style["lease"] and lineage["operation"]=="style.apply"
        assert lineage["leaseOperation"]=="invoke" and "export" in lineage["retention"]
        _observe_saved_pair(base_path,style_path,edit_path,ordinary,styled,truth,budget)
        # Refresh live generation for the previously attached read-only
        # originals after the K04 conformance binding changed the host view.
        # An omitted generation is no broadening: exact namespace/revision,
        # current named lease and exact object selectors remain enforced.
        original_scope.pop("generation")
        original_handles=[]
        for row in originals:
            info=session.resource_info(row["object"],files["original"]["revision"],handle=original_scope)
            assert info["sha256"]==row["sha256"] and info["size"]==row["size"]
            original_handles.append({**original_scope,"object":row["object"]})
        measured={**deepcopy(truth["original"]["inputs"]),"nativeInputs":{"depth":original_handles}}
        assert measured["directDepthPreset"]=="selected-depth" and not measured.get("styleSource")
        verified=_production(session,truth["productionCard"],measured)
        original=_saved_output(session,verified,root/"verified-original.glb",geometry,budget,case["maximumGlbBytes"])
        assert original["directOriginalDepthConstruction"] is True and original["styleConstruction"] is None
        assert original["solidReconstruction"]["state"]=="reconstructed"
        assert {r["resourcePin"]["sha256"] for r in original["depthSources"]}=={r["sha256"] for r in originals}
        # Same valid positive original and same live compatible Style must
        # reject at the E03 original-authority boundary, not an absent lease.
        with pytest.raises(Fault,match="a style variant must not overwrite a verified metric reconstruction or canonical revision"):
            _production(session,truth["productionCard"],{**measured,"styleSource":style})
        wrong={**style,"operation":"style.construct-passes"}
        # A machine caller cannot bypass the signed Style card to retarget
        # an apparently related alternative operation under the same lease.
        with pytest.raises(Fault,match="exact independently owned K04 scope"):
            session.request({"method":"derivativeInvoke","operation":changed["actionResult"]["operation"],
                "inputs":{**session.request(form)["actionPrompt"]["inputDefaults"],**baseline,"styleSource":wrong}})
        assert session.request({"method":"capabilities"})["revision"]==geometry["revision"]
    assert pins()==before
