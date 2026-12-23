"""D19 signed ancestry, actual operative-body readback and dispatch matching."""
from hashlib import sha256
import time
from uuid import UUID

from .contracts import OwnedFault
from .independent_package import CborDocument, IndependentPackageReader, Limits, chunk_ref, expect, uint


def _fail(message, **details):
    raise OwnedFault("incomplete_worked_fixture", message, **details)


def valid_export(name):
    return isinstance(name,str) and 0<len(name)<=4096 and name.isascii() and all(
        c.isalnum() or c in ".:-_/" for c in name)


def _unsigned(data, at, end):
    size=0
    for bit in (0,7,14,21,28):
        if at>=end:
            break
        value=data[at]
        at+=1
        size|=(value&127)<<bit
        if not value&128 and size < 2**32:
            return size,at
    _fail("D19 native dispatch module contains an invalid section or memory extent")


def _dispatch_program(data, identity, budget, limits):
    # Reopen the actual active data segment, not arbitrary occurrence of an
    # ID in a Wasm custom section or descriptive string. The normal typed
    # dispatcher stores two fragments of a canonical generic-kernel request.
    if len(data)<8 or data[:8]!=b"\0asm\x01\0\0\0":
        _fail("D19 signed body is not an actual portable Wasm module")
    at,found=8,False
    while at<len(data):
        budget.charge(work=64)
        section=data[at]
        size,at=_unsigned(data,at+1,len(data))
        end=at+size
        if end>len(data):
            _fail("D19 signed module section exceeds actual body bytes")
        if section==11:
            count,at=_unsigned(data,at,end)
            if found or count!=2:
                _fail("D19 typed native dispatcher has ambiguous owned program data")
            for index in range(count):
                mode,at=_unsigned(data,at,end)
                if mode!=0 or at>=end or data[at]!=0x41:
                    _fail("D19 typed dispatcher must bind its actual native memory data")
                at+=1
                for _ in range(5):  # signed i32 offset is only skipped
                    if at>=end:
                        _fail("D19 portable body has a truncated data offset")
                    terminal=not data[at]&128
                    at+=1
                    if terminal:
                        break
                else:
                    _fail("D19 portable body has an invalid data offset")
                if at>=end or data[at]!=0x0b:
                    _fail("D19 portable body has no exact data-offset terminator")
                length,at=_unsigned(data,at+1,end)
                if at+length>end or not 1<=length<=8192:
                    _fail("D19 active native dispatch data escapes its bounded section")
                if index==1:
                    # Make the actual suffix's canonical 'kernel'/'program'
                    # fields a map without invoking it or reusing its compiler.
                    with CborDocument(b"\xa2"+data[at:at+length],budget,limits) as document:
                        actual=expect(document.root.field("program"),"text")
                        if actual!=identity:
                            _fail("D19 actual Wasm dispatcher points to a different typed owned program")
                        expect(document.root.field("kernel"),"text")
                at+=length
            if at!=end:
                _fail("D19 portable body has unaccounted active dispatch data")
            found=True
        at=end
    if not found:
        _fail("D19 signed typed native program has no actual dispatcher binding data")


def _signed_fidelity(document):
    fidelity=document.root.field("fidelity")
    result={}
    for name in ("position_error_m","velocity_error_m_per_s"):
        interval=fidelity.field(name)
        values={}
        for endpoint in ("lower","upper"):
            value=interval.field(endpoint)
            numerator=uint(value.field("numerator"),(1<<63)-1)
            denominator=uint(value.field("denominator"))
            if not denominator:
                _fail("D19 signed fidelity interval has an invalid rational denominator",measure=name)
            values[endpoint]={"numerator":numerator,"denominator":denominator}
        if values["lower"]["numerator"]!=0 or values["upper"]["numerator"]<=0:
            _fail("D19 stable fidelity must bound nonnegative numerical error with a positive ceiling",measure=name)
        result[name]=values
    return result


def _signed_export(reader, operation, budget, *, expected_profile="E04"):
    report=reader.report()
    if report["authority"]!="authorized-for-observation" or report["profile"]!=expected_profile:
        _fail("Signed replacement must open the actual host-trusted source revision", profile=expected_profile)
    current=reader.selected
    info=current.info
    if operation not in info["exports"]:
        _fail("D19 actual signed receiver has no selected stable export", operation=operation)
    object_bytes,contract,closure=info["exports"][operation]
    mechanism=":".join(str(UUID(bytes=object_bytes[i:i+16])) for i in (0,16))
    exported=expect(current.document.root.field(1).field(11).field(operation),"array")
    policy=current.document.span(exported[3])
    budget.charge(work=len(policy)+128)
    policy_hash=sha256(policy).hexdigest()
    with reader.semantic_record("mechanisms",mechanism) as record:
        if record is None:
            _fail("D19 signed export points at an absent native mechanism")
        payload=record.field("payload")
        body,kind,size=chunk_ref(payload.field("body"))
        fields=expect(payload,"map")
        program=next((expect(v,"text") for k,v in fields if k.kind=="text" and k.value=="program"),None)
        if kind!=6 or size<=0:
            _fail("D19 signed operation does not reference its actual native operative bytes")
    with reader.chunk(contract) as observed_contract:
        if observed_contract.kind!=6 or not observed_contract.data:
            _fail("D19 signed operation contract bytes do not reopen as native content")
        fidelity=None
        if operation.startswith("animation.d19-hinge-transform/"):
            with CborDocument(observed_contract.data,budget,reader.limits,borrowed=True) as document:
                fidelity=_signed_fidelity(document)
    with reader.chunk(body) as module:
        if module.kind!=6 or len(module.data)!=size:
            _fail("D19 verified native operative chunk differs from the signed body reference")
        if program is not None:
            _dispatch_program(module.data,program,budget,reader.limits)
    program_digest=None
    if program is not None:
        with reader.semantic_record("objects",program,with_payload_digest=True) as selected:
            if selected is None:
                _fail("D19 actual signed dispatch points to an absent typed program")
            _,program_digest=selected
    # Verify the complete declared operative closure separately; the actual
    # native invocation must additionally return the selected mechanism ID.
    verified=reader.closure(roots=(closure,))
    reader.unchanged_source()
    return {"namespace":report["namespace"],"revision":report["revision"],"signedManifestChunk":report["signedManifestChunk"],
            "genesis":info["genesis"].hex(),"parents":[row.hex() for row in info["parents"]],
            "mechanism":mechanism,"contract":contract.hex(),"accessPolicySha256":policy_hash,
            **({"fidelity":fidelity} if fidelity is not None else {}),
            "body":body.hex(),"bodyBytes":size,"programPayloadSha256":program_digest,"closure":closure.hex(),"verifiedClosureDigest":verified["closureDigest"]}


def require_historical_host(paths, revisions, files, historical_role):
    active, prior=paths["animation"],paths["predecessor"]
    if (historical_role != "historical-reopen" or historical_role not in files
            or not paths[historical_role].samefile(active) or prior.samefile(active)
            or revisions[historical_role]!=revisions["predecessor"]
            or files[historical_role].profile!="E04"
            or files[historical_role].namespace!=files["animation"].namespace):
        _fail("D19 historical replay needs an old-revision session on the active physical file and a separate predecessor copy")


def observe_signed_replacement(paths, revisions, files, operation, budget, read_cap, deadline, *, historical_role=None):
    if not valid_export(operation) or not {"animation","predecessor"}<=set(files):
        _fail("D19 signed replacement requires the actual enrolled successor and predecessor")
    if historical_role is not None:
        require_historical_host(paths,revisions,files,historical_role)
    remaining_read=read_cap
    def reopen(role, revision):
        nonlocal remaining_read
        budget.charge(work=64)
        if remaining_read<=0:
            raise OwnedFault("resource_exhausted","D19 independent signed reads exceed the aggregate observation byte grant")
        limits=Limits(read_bytes=remaining_read,closure_bytes=remaining_read)
        if time.monotonic()>=deadline:
            raise OwnedFault("resource_exhausted","D19 independent signed reads exceed the frozen experiment wall grant")
        options=files[role].options
        with paths[role].open("rb") as source, IndependentPackageReader(source,budget,limits=limits,revision=revision,
                trusted_keys=options["trustedKeys"],revoked_keys=options.get("revokedKeys",()),
                minimum_epoch=options.get("minimumEpochs",{})) as reader:
            observed=_signed_export(reader,operation,budget)
            remaining_read-=reader.read_bytes
        if time.monotonic()>=deadline:
            raise OwnedFault("resource_exhausted","D19 independent signed reads exceed the frozen experiment wall grant")
        if observed["namespace"]!=files[role].namespace or observed["revision"]!=revision:
            _fail("D19 signed replay escaped its live independently pinned package")
        return observed
    active=reopen("animation",revisions["animation"])
    predecessor=reopen("predecessor",revisions["predecessor"])
    if (predecessor["revision"] not in active["parents"] or active["namespace"]!=predecessor["namespace"]
            or active["genesis"]!=predecessor["genesis"]):
        _fail("D19 selected predecessor is not a direct signed parent in the actual active E04 lineage")
    history=reopen(historical_role or "animation",predecessor["revision"])
    if history!=predecessor:
        _fail("D19 actual active package does not preserve the signed historical predecessor")
    if any(active[k]!=predecessor[k] for k in ("contract","accessPolicySha256")):
        _fail("D19 actual signed replacement changed the stable contract or access policy")
    if all(active[k]==predecessor[k] for k in ("body","programPayloadSha256")):
        _fail("D19 different revision does not replace the independently reopened operative program")
    return {"operation":operation,"active":active,"predecessor":predecessor,"history":history,
            **({"historicalSamePhysicalReceiver":True} if historical_role is not None else {})}


def observe_dispatched_replacement(native, recorded, budget):
    witness=native["steps"].get("d19-signed-replacement")
    if (not isinstance(witness,dict) or witness.get("observation",{}).get("operation")!="independent_signed_export_replacement"):
        _fail("D19 signed operation must come from the independent experiment host")
    actual=witness["result"]
    stages={"before":"predecessor","after":"active","unfamiliar":"active","history":"history"}
    for stage,version in stages.items():
        budget.charge(work=96)
        frozen=actual[version]
        native_step=native["steps"][stage]
        envelope=native_step.get("result")
        observation=native_step.get("observation",{})
        if (not isinstance(envelope,dict) or observation.get("operation")!="nativeInvoke"
                or any(envelope.get(k)!=frozen[k] for k in ("namespace","revision","mechanism"))):
            _fail("D19 actual invocation did not dispatch the independently reopened signed body",stage=stage)
        receipt=envelope.get("receipt")
        deps=envelope.get("dependencies")
        if (not isinstance(receipt,dict) or type(receipt.get("fuel")) is not int or receipt["fuel"]<=0
                or observation.get("nativeReceipt")!=receipt or not isinstance(deps,list)):
            _fail("D19 actual successful dispatch is missing its native execution or consumption receipt",stage=stage)
        pin=recorded[stage][0]
        authorized=False
        for row in deps:
            budget.charge(work=8)
            if (isinstance(row,dict) and row.get("caller")==frozen["namespace"]
                    and row.get("consumerRevision")==frozen["revision"] and row.get("leaseOperation")=="invoke"
                    and all(row.get(k)==pin[k] for k in ("namespace","revision","object","lease"))):
                authorized=True
        if not authorized:
            _fail("D19 apparent source in the result has no actual foreign K06 consumption",stage=stage)
    return {"actualSignedContract":actual["active"]["contract"],
            "actualPredecessorBody":actual["predecessor"]["body"],"actualReplacementBody":actual["active"]["body"],
            "actualPredecessorProgram":actual["predecessor"]["programPayloadSha256"],
            "actualReplacementProgram":actual["active"]["programPayloadSha256"],
            "actualHistoricalManifest":actual["history"]["signedManifestChunk"],
            "actualNativeDispatchComparisons":len(stages)}
