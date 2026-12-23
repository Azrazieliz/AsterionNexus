"""Future D08: one real staged Character revision, three independent media.

Use an authorized immutable original and an independently defined case. Only
the future qualification run may copy, stage or publish the disposable file.
"""
from hashlib import sha256
import json
import math
import os
from pathlib import Path
import tempfile

import pytest

from asterion.native_host import NativeLibrary
from asterion.owned.contracts import OwnedFault


def at(value, pointer):
    if not pointer:
        return value
    assert pointer[0]=="/"
    for token in pointer[1:].split("/"):
        token=token.replace("~1","/").replace("~0","~")
        value=value[int(token)] if isinstance(value,list) else value[token]
    return value


def record(session, revision, kind, identity):
    response=session.request({"method":"nativeQuery","operation":"get","kind":kind,
        "id":identity,"revision":revision,"limit":1})
    assert response["complete"] is True and response["revision"]==revision
    (native,)=response["records"]
    assert native["id"]==identity
    return native


def retained(staged,kind,identity):
    bank=staged["snapshot"][kind]
    if isinstance(bank,dict):
        return bank[identity]
    (native,)= [row for row in bank if row["id"]==identity]
    return native


def portable_clone(before,after,permitted):
    """Compare every actually retained field outside the exact control cut."""
    if not isinstance(before,(dict,list)) or not isinstance(after,type(before)):
        return before==after or "" in permitted
    if isinstance(before,dict):
        if set(before)!=set(after):
            # Construction history is metadata, but never a replacement for
            # the physical edit. The case must explicitly allow its own path.
            if any("/"+key.replace("~","~0").replace("/","~1") not in permitted for key in set(before)^set(after)):
                return False
        for key in before.keys() & after.keys():
            token="/"+key.replace("~","~0").replace("/","~1")
            if token not in permitted and not portable_clone(before[key],after[key],
                    {pointer[len(token):] for pointer in permitted if pointer.startswith(token+"/")}):
                return False
        return True
    if len(before)!=len(after):
        return False
    return all("/"+str(i) in permitted or portable_clone(x,y,
        {pointer[len("/"+str(i)):] for pointer in permitted if pointer.startswith("/"+str(i)+"/")})
        for i,(x,y) in enumerate(zip(before,after,strict=True)))


def projected_path_point(art,pointers,time):
    assert len(pointers)==4 and 0<=time<=1
    points=[at(art,pointer) for pointer in pointers]
    t=float(time);v=1.-t
    coefficients=[v**3,3*t*v*v,3*t*t*v,t**3]
    return [math.fsum(c*p[k] for c,p in zip(coefficients,points,strict=True)) for k in (0,1)]


def bounded_copy(source,destination,expected,maximum):
    size=source.stat().st_size
    assert 0<size<=maximum
    checksum=sha256();total=0
    with source.open("rb") as original,destination.open("xb") as scratch:
        while block:=original.read(1<<20):
            total+=len(block)
            assert total<=size
            checksum.update(block)
            scratch.write(block)
    assert total==size and checksum.hexdigest()==expected


def test_d08_one_native_patch_rebinds_mesh_refits_clinical_ink_and_reobserves_opaque_garment():
    case_path=os.environ.get("ASTERION_WP04_D08_MARK_RECONCILIATION_CASE")
    if not case_path:
        raise OwnedFault("unacquired_acceptance_case","Freeze the independent original K01 studies, chart, and signed edit evidence first")
    case=json.loads(Path(case_path).read_text("utf-8"))
    if case.get("schema")!="asterion.k01-d08-canonical-mark-readback/1" or case.get("executionAuthorized") is not True:
        raise OwnedFault("permission_denied","D08 staged empirical qualification requires separate authority")
    body,clinical,clothed,relation,profile=(case[key] for key in (
        "meshObject","clinicalObject","clothedObject","attachmentRelation","characterProfile"))
    assert len({body,clinical,clothed,profile})==4
    reference=case["truth"]
    old_revision=case["expectedRevision"]
    library=NativeLibrary(case["nativeLibrary"])
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"]) as scratch:
        package=Path(scratch)/"private-D08-character.astk"
        bounded_copy(Path(case["originalPackage"]),package,case["originalSha256"],case["maximumPackageBytes"])
        with library.open(package,**case["openOptions"]) as session:
            assert session.request({"method":"capabilities"})["revision"]==old_revision
            kinds={body:"objects",clinical:"objects",clothed:"objects",profile:"objects",relation:"relations"}
            originals={identity:record(session,old_revision,kind,identity) for identity,kind in kinds.items()}
            edit=case["anchoredMarkPatch"]
            (changed,)=edit["targets"]
            assert changed["id"]==profile and changed["pointer"]==reference["canonicalCoordinatePointer"]
            assert changed["expected"]==0.20 and changed["replacement"]==0.32
            assert edit["expected_revision"]==old_revision
            staged=session.request({"method":"nativeStagePatch","expected":old_revision,"patch":edit})
            assert staged["status"]=="staged" and staged["published"] is False
            assert session.request({"method":"capabilities"})["revision"]==old_revision
            new={identity:retained(staged,kind,identity) for identity,kind in kinds.items() if identity!=body}
            attachment=at(new[relation]["payload"],"/locator")
            original_attachment=at(originals[relation]["payload"],"/locator")
            assert attachment["triangle"]==original_attachment["triangle"]==reference["originalTriangle"]
            assert math.isclose(attachment["barycentric"][reference["endpointCorner"]],(.32-.1)/(.5-.1),abs_tol=1e-10)
            assert math.isclose(original_attachment["barycentric"][reference["endpointCorner"]],(.20-.1)/(.5-.1),abs_tol=1e-10)
            saved=at(new[profile],changed["pointer"])
            assert saved==0.32
            assert at(new[profile],reference["frozenSidePointer"])==at(originals[profile],reference["frozenSidePointer"])=="left"
            assert at(new[profile],reference["frozenOrientationPointer"])==at(originals[profile],reference["frozenOrientationPointer"])
            assert record(session,old_revision,"objects",body)==originals[body]
            # Reconstruction must use the same actual independent visual
            # control topology, not a crop, flattened image, or mirror.
            old_art,new_art=(source["payload"] for source in (originals[clinical],new[clinical]))
            assert portable_clone(old_art,new_art,set(reference["authorizedClinicalChangedPointers"])|{"/studyConstruction"})
            old_x,_=projected_path_point(old_art,reference["markCubicControlPointers"],reference["markCubicParameter"])
            new_x,_=projected_path_point(new_art,reference["markCubicControlPointers"],reference["markCubicParameter"])
            close=reference["maximumClinicalAnchorErrorPixels"]
            assert close<=1.8 and abs(old_x-(100+60*.20))<=close and abs(new_x-(100+60*.32))<=close
            assert abs((new_x-old_x)-60*(.32-.20))<=close
            assert new_art["studyConstruction"]["checks"]["valid"] is True
            cloth=new[clothed]["payload"]
            assert portable_clone(originals[clothed]["payload"],cloth,{"/studyOcclusion"})
            occlusion=cloth["studyOcclusion"]
            assert occlusion["visibility"]=="occluded" and occlusion["side"]=="left"
            assert occlusion["proof"]["state"]=="occluded-under-actual-opaque-study-paint"
            assert occlusion["proof"]["complete"] is True and occlusion["proof"]["studyPixelsEdited"] is False

            # Verify real rejection for the same source, not a validation
            # shortcut that rejects all requests before reaching the chart.
            with pytest.raises(Exception,match="(?i)(marking-side|mirror|occluded-study|dependent-native-reconstruction)"):
                session.request({"method":"nativeStagePatch","expected":old_revision,"patch":case["mirroredWrongSidePatch"]})
            assert session.request({"method":"capabilities"})["revision"]==old_revision
            if case.get("publicationAuthorizedOnDisposableCopy") is True:
                commit=session.request({"method":"nativeCommitPatch","expected":old_revision,
                    "patchId":staged["patchId"],"publicationGrant":True})
                assert commit["status"]=="committed" and commit["published"] is True and commit["revision"]!=old_revision
                for identity,kind in kinds.items():
                    assert record(session,old_revision,kind,identity)==originals[identity]
                    assert record(session,commit["revision"],kind,identity)==new.get(identity,originals[identity])
            else:
                assert staged["published"] is False and session.request({"method":"capabilities"})["revision"]==old_revision
