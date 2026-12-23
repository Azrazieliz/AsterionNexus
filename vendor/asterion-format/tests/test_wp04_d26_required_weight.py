"""Future physical missing-weight adversarial fixture; no model or signature minted."""
import json
import os
from pathlib import Path
import struct
import tempfile

import pytest

from asterion.native_host import NativeLibrary
from asterion.store import Fault
from asterion.owned.conformance import reserved
from asterion.owned.contracts import Budget, OwnedFault
from asterion.owned.independent_package import IndependentPackageReader, Limits, _head, chunk_hash, crc32c
from asterion.owned.native_experiments import ExperimentFile, ExperimentGrant, NativeExperimentSession
from asterion.owned.wp04_g13_learned_closure import observe_owned_learned


def _omit_required_record(reader,out,identity,maximum,budget):
    """Construct a disposable physical transport subset, retaining the signed bytes exactly.

    A valid locator and immutable signed manifest rule out unrelated save
    corruption, missing signature, accidental permission fault, or older-head
    recovery as the explanation for failure.
    """
    omit=bytes.fromhex(identity)
    signed=reader.report()["signedManifestChunk"]
    manifest=bytes.fromhex(signed)
    source=reader.selected.directory
    if omit not in source or source[omit].kind!=6 or manifest not in source or omit==manifest:
        raise AssertionError("Only the exact real learned native parameter record may be omitted")
    if reader.report()["committedBytes"]>maximum or len(source)>reader.limits.directory_entries:
        raise OwnedFault("resource_exhausted","D26 disposable physical transport extent")
    with reserved(budget,65536+(len(source)+1)*320):
        locator=bytearray(_head(5,len(source)-1))
        out.write(reader._read(0,32))
        for digest,location in sorted(source.items()):
            if digest==omit:
                continue
            offset=out.tell()
            for step in range(0,location.length,65536):
                data=reader._read(location.offset+step,min(65536,location.length-step))
                budget.charge(work=len(data),output=len(data))
                out.write(data)
            locator+=_head(2,32)+digest+_head(4,4)
            for value in (offset,location.length,location.kind,location.raw):
                locator+=_head(0,value)
        if len(locator)>reader.limits.directory_bytes or out.tell()+len(locator)+168>maximum:
            raise OwnedFault("resource_exhausted","D26 derived private transport exceeds locator/file grant")
        native_locator=chunk_hash(9,locator)
        start=out.tell()
        out.write(struct.pack("<HHIQQ",9,0,0,len(locator),len(locator))+native_locator)
        out.write(locator)
        footer=b"ASTRCMT1"+struct.pack("<QQ",start,56+len(locator))+native_locator+manifest
        footer+=struct.pack("<QQ",2**64-1,out.tell()+112)
        assert len(footer)==104
        budget.charge(work=len(locator)+1056,output=len(locator)+200)
        out.write(footer+struct.pack("<II",crc32c(footer),0))
        out.flush()
        os.fsync(out.fileno())
        reader.unchanged_source()


def _ordinary(library,path,source,opening,request):
    with library.open(path,**{**opening,"revision":source["revision"],"compute":True}) as session:
        actual=session.request({"method":"capabilities","budget":request["budget"]})
        assert actual["namespace"]==source["namespace"] and actual["revision"]==source["revision"]
        return session.request(request)


@pytest.mark.parametrize("profile",["E03","E04"])
def test_d26_physically_removed_actual_reachable_weight_blocks_ordinary_native_production(profile):
    path=os.environ.get("ASTERION_WP04_D26_REQUIRED_WEIGHT_"+profile)
    if not path:
        raise OwnedFault("unacquired_acceptance_case","Enroll one actual learned E03/E04 signed ordinary model and its required reachable chunk.")
    case=json.loads(Path(path).read_text(encoding="utf-8"))
    grants=frozenset(case.get("phaseGrants",()))
    if (case.get("schema")!="asterion.wp04.d26-required-native-weight-cohort/1" or
            not {"product_execution","independent_evaluation"}<=grants or case["profile"]!=profile):
        raise OwnedFault("execution_not_authorized","D26 native ordinary/adverse execution is a later qualification phase.")
    source=case["source"]
    request=case["request"]
    prefix="produce/" if profile=="E03" else "produce/spatial/"
    assert request["method"]=="nativeInvoke" and request["operation"]==source["operation"] and request["operation"].startswith(prefix)
    assert request["inputs"]["revision"]==source["revision"]
    assert all(request["inputs"].get(field) in (None,[],{}) for field in (
        "nativeInputs","nativeScene","nativeDynamics","nativeDepthReconstruction","nativeSurfaceCorrection","nativeSpatialCorrection",
        "nativeCharacterScene","nativeEditableCharacterScene","motionSources"))
    opening=case["openingOptions"]
    assert opening.get("trustedKeys") and opening.get("edit") is not True and opening.get("inspectUntrusted") is not True
    limits=Limits(read_bytes=case["maximumIndependentReadBytes"],closure_bytes=case["maximumClosureBytes"])
    budget=Budget(**case["observationBudget"])
    library=NativeLibrary(case["nativeLibrary"])
    owner=Path(case["producerPackage"])
    file=ExperimentFile(owner,source["namespace"],source["revision"],profile,opening)
    with NativeExperimentSession(library,{"producer":file},primary="producer",grant=ExperimentGrant(**case["experimentGrant"]),
                                  budget=budget,phase_grants=grants) as host:
        audit=observe_owned_learned(host,"producer",source["operation"],case["g13LearnerBindings"],source,case["dispatcherMaximumInputBytes"])
    selected=case["weight"]
    graph=audit["actualLearnedPrograms"][selected["role"]]
    chunks=graph["parameters"][selected["name"]]["actualNativeChunks"]
    chosen=[v for v in chunks if v["chunk"]==selected["chunk"] and v["kind"]==6 and v["bytes"]>0]
    assert len(chosen)==1
    baseline=_ordinary(library,owner,source,opening,request)
    assert baseline["mechanism"]==source["mechanism"] and baseline["result"]["outputs"]
    del baseline
    maximum=case["maximumDisposableBytes"]
    assert type(maximum) is int and maximum>0
    trust={"trusted_keys":opening["trustedKeys"],"revoked_keys":opening.get("revokedKeys",()),
           "minimum_epoch":opening.get("minimumEpochs",{}),"revision":source["revision"]}
    with tempfile.TemporaryDirectory(dir=case["scratchRoot"],prefix="private-wp04-d26-") as directory:
        incomplete=Path(directory)/"missing-required-weight.asterion"
        with owner.open("rb") as declared, IndependentPackageReader(declared,budget,limits=limits,**trust) as original, incomplete.open("xb") as out:
            assert original.closure()["closureDigest"]==source["closureDigest"]
            _omit_required_record(original,out,selected["chunk"],maximum,budget)
        with incomplete.open("rb") as staged, IndependentPackageReader(staged,budget,limits=limits,**trust) as actual:
            assert actual.report()["signedManifestChunk"]==source["signedManifestChunk"]
            with pytest.raises(OwnedFault) as rejected:
                actual.closure()
            assert rejected.value.code=="missing_closure" and rejected.value.details["digest"]==selected["chunk"]
        with pytest.raises(Fault) as native_rejected:
            _ordinary(library,incomplete,source,opening,request)
        assert "chunk" in str(native_rejected.value).lower() and native_rejected.value.code not in ("E_LIMIT","E_CANCELLED","E_RESOURCE_EXHAUSTED")
    with owner.open("rb") as declared, IndependentPackageReader(declared,budget,limits=limits,**trust) as original:
        assert original.closure()["closureDigest"]==source["closureDigest"]
