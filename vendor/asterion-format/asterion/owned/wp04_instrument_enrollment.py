"""Install and bind exact independently signed WP04 evaluator definitions.

The ordinary neutral writer still materializes the evaluator's real closure.
Enrollment independently reopens that exact signed portable program. A metric
label, signed owner name or success claim cannot substitute another checker.
"""
from copy import deepcopy
from dataclasses import dataclass
from hashlib import sha256
from pathlib import Path
from uuid import UUID

from .collection import _project
from .conformance import NativeIndependentInstrument
from .contracts import OwnedFault
from .independent_metrics import compile_instrument
from .independent_package import Allocation, CborDocument, IndependentPackageReader, Limits, chunk_ref, expect
from .native_evaluation import observed_fingerprint
from .ownership import MemoryOwner
from .package import native_dispatch_body

_KEY="wp04VerifiedInstrumentBindings"
TRIAL_ENROLLMENT_KEY = "verifiedIndependentTrialInstruments"
_TRIAL_SCHEMA = "asterion.independent-trial-instruments/1"
_TRIAL_ATTRIBUTE = "verified_trial_definition"


def _fail(detail):
    raise OwnedFault("incompatible_instrument","Independent native evaluator: "+detail)


def _binding_evaluator(attachment, operation, evaluator):
    """The native router reads the witness's independently owned signed file."""
    bindings = attachment.get("policy",{}).get("bindings",{})
    declaration = bindings.get(operation) if isinstance(bindings,dict) else None
    if not isinstance(declaration,dict) or declaration.get("evaluatorNamespace") != evaluator["namespace"]:
        return False
    witness = declaration.get("witness")
    return isinstance(witness,dict) and witness.get("evaluator_revision") == evaluator["revision"]


def _identity(raw):
    return ":".join(str(UUID(bytes=raw[i:i+16])) for i in (0,16))


def _compilations(recipes,budget,retained,*,schema_prefix="asterion.wp04."):
    by_metric={}
    for recipe in recipes:
        if (not isinstance(recipe,dict) or not isinstance(recipe.get("schema"),str)
                or not recipe["schema"].startswith(schema_prefix)
                or not isinstance(recipe.get("independent_measurements"),list) or not recipe["independent_measurements"]):
            _fail("real compiled independent native measurement descriptors are required")
        for descriptor in recipe["independent_measurements"]:
            budget.charge(work=64)
            compiled=compile_instrument(descriptor)
            name=compiled["metric"]
            expected=observed_fingerprint(descriptor,budget)
            old=by_metric.get(name)
            if old is not None and old[2]!=expected:
                _fail("same metric identity cannot select two different actual definitions")
            by_metric[name]=(descriptor,compiled,expected)
            retained.claim(by_metric)
    if not by_metric:
        _fail("no actual independent instruments were selected")
    return by_metric


def _add_trial_evaluators(native,recipes,budget,*,schema_prefix):
    """Extend an already independently owned ordinary native candidate.

    The returned native payload goes through OwnedNeutralMaterializer's
    existing `independent_measurements` path. This neither constructs or signs
    a file nor moves protected original truth into the evaluator file.
    """
    if not isinstance(native,dict) or not {"content","data","operations","records","namespace"}<=set(native):
        _fail("independent authoring needs an existing owned neutral native candidate")
    with MemoryOwner(budget) as retained:
        by_metric=_compilations(recipes,budget,retained,schema_prefix=schema_prefix)
        entries={}
        for descriptor in (*native.get("independent_measurements",()),*(row[0] for row in by_metric.values())):
            actual=compile_instrument(descriptor)
            name=actual["metric"]
            fingerprint=observed_fingerprint(descriptor,budget)
            existing=entries.get(name)
            if existing is not None and existing[1]!=fingerprint:
                _fail("already-owned metric conflicts with its exact new authored definition")
            entries[name]=(descriptor,fingerprint)
            retained.claim(entries)
        result={**native,"independent_measurements":[deepcopy(value[0]) for value in entries.values()]}
        retained.claim({"independent_measurements":result["independent_measurements"]})
        return result


def add_wp04_evaluators(native,recipes,budget):
    return _add_trial_evaluators(native,recipes,budget,schema_prefix="asterion.wp04.")


def add_trial_evaluators(native,descriptors,budget):
    """Use the ordinary signed writer for these exact compiled descriptors."""
    return _add_trial_evaluators(native,(_trial_set(descriptors),),budget,schema_prefix=_TRIAL_SCHEMA)


def _trial_set(descriptors, request=None):
    if not isinstance(descriptors, (tuple, list)) or not descriptors:
        _fail("exact shared trial descriptors are required")
    return {"schema": _TRIAL_SCHEMA, "independent_measurements": list(descriptors), "request": request}


@dataclass(frozen=True)
class VerifiedDefinition:
    metric:str
    descriptor_sha256:str
    namespace:str
    revision:str
    signed_manifest_chunk:str
    mechanism:str
    contract_chunk:str
    program_payload_sha256:str
    body_sha256:str

    def binding(self):
        return {"descriptorSha256":self.descriptor_sha256,"namespace":self.namespace,"revision":self.revision,
                "signedManifestChunk":self.signed_manifest_chunk,"mechanism":self.mechanism,"contractChunk":self.contract_chunk,
                "programPayloadSha256":self.program_payload_sha256,"bodySha256":self.body_sha256}


def _verify_native_contents(reader,expected,fingerprint,profile_id,budget):
    info=reader.selected.info
    exported=info["exports"].get(expected["operation"])
    if exported is None:
        _fail("the claimed independent check has no actual signed native export")
    key,contract,closure=exported
    mechanism=_identity(key)
    manifest=reader.selected.document.root.field(1).field(11).field(expected["operation"])
    entry=expect(manifest,"array")
    with Allocation(budget) as allocation:
        policy=_project(entry[3],budget,allocation)
        if observed_fingerprint(policy,budget)!=observed_fingerprint(expected["export_policy"],budget):
            _fail("actual signed evaluator export policy differs from its authored authority")
    with reader.semantic_record("objects",profile_id) as profile_record:
        if profile_record is None or expect(profile_record.field("type"),"text")!="asterion:profile":
            _fail("the enrolled independently owned profile record is absent")
        catalog=profile_record.field("payload").field("data").field("independentMeasurementOperations").field(expected["metric"])
        fields={"operation":expected["operation"],"mechanism":mechanism,"contract":expected["contract"]["id"],
                "requestRole":expected["request_role"],"resultRole":expected["result_role"],"kind":expected["kind"]}
        if any(expect(catalog.field(key),"text")!=value for key,value in fields.items()):
            _fail("signed operative catalog differs from the concrete independent definition")
    with reader.chunk(contract) as raw:
        if raw.kind!=6:
            _fail("actual evaluator contract is not signed native data")
        with CborDocument(raw.data,budget,reader.limits,borrowed=True) as document, Allocation(budget) as allocation:
            actual=_project(document.root,budget,allocation)
            if observed_fingerprint(actual,budget)!=observed_fingerprint(expected["contract"],budget):
                _fail("actual signed native predicate contract differs from the declared one")
    with reader.semantic_record("mechanisms",mechanism) as record:
        if record is None or expect(record.field("type"),"text")!="owned:program-closure":
            _fail("the actual exported evaluator is not the expected portable program kind")
        payload=record.field("payload")
        program=expect(payload.field("program"),"text")
        if (expect(payload.field("entry"),"text")!="run" or expect(payload.field("abi"),"text")!="asterion.native/1"
                or expect(payload.field("numericalPolicy"),"text")!="strict-reference-v1"
                or expect(payload.field("mode"),"text")!="deterministic" or expect(payload.field("effects"),"array")):
            _fail("a native effect, numerical policy or custom body cannot replace the independent authored predicate")
        body,kind,size=chunk_ref(payload.field("body"))
        body_hash=expect(payload.field("bodySha256"),"text")
    with reader.semantic_record("objects",program,with_payload_digest=True) as selected, Allocation(budget) as allocation:
        if selected is None or expect(selected[0].field("type"),"text")!="owned:native-program":
            _fail("the actual signed evaluator points to no standard native typed predicate")
        actual=_project(selected[0].field("payload"),budget,allocation)
        if observed_fingerprint(actual,budget)!=observed_fingerprint(expected["program"],budget):
            _fail("actual signed measurement predicate is not the authored independent definition")
        program_digest=selected[1]
    expected_dispatch=native_dispatch_body(program,max_input_bytes=expected["max_input_bytes"],kernel="native.program")
    budget.charge(work=len(expected_dispatch)+1)
    with reader.chunk(body) as raw:
        if (kind!=6 or raw.kind!=6 or len(raw.data)!=size or raw.data!=expected_dispatch
                or body_hash!=sha256(raw.data).hexdigest()):
            _fail("actual signed WASM dispatcher does not invoke exactly the independently checked native predicate")
    verified=reader.closure(roots=(closure,))
    if verified["complete"] is not True:
        _fail("an enrolled actual instrument closure is not materialized")
    report=reader.report()
    return VerifiedDefinition(expected["metric"],fingerprint,report["namespace"],report["revision"],
        report["signedManifestChunk"],mechanism,contract.hex(),program_digest,body_hash)


def _bind_instruments(compiled,context,profile,*,path,trust,candidates,budget,read_bytes,attribute,schema_prefix,review_source=None):
    """Independently reopen the exact bytes used by actual native instrument calls."""
    if ("independent_evaluation" not in context.grants or type(read_bytes) is not int or read_bytes<=0
            or not isinstance(trust,dict) or not trust.get("trustedKeys") or trust.get("inspectUntrusted")):
        _fail("host-granted exact signed instrument source and future independent evaluation phase are needed")
    candidates=frozenset(candidates)
    if not candidates or profile.namespace in {namespace for namespace,_ in candidates} or profile.revision in {revision for _,revision in candidates}:
        _fail("a candidate cannot be its own independently signed measurement authority")
    if profile not in context.handles or not context.is_pinned(profile.namespace,profile.revision):
        _fail("actual native instrument profile is not bound to the exact admitted authority")
    limits=Limits(read_bytes=read_bytes,closure_bytes=read_bytes)
    with MemoryOwner(budget) as retained, Path(path).open("rb") as stream, IndependentPackageReader(
            stream,budget,limits=limits,revision=profile.revision,trusted_keys=trust["trustedKeys"],
            revoked_keys=trust.get("revokedKeys",()),minimum_epoch=trust.get("minimumEpochs",{})) as reader:
        document=reader.report()
        if (document["authority"]!="authorized-for-observation" or document["namespace"]!=profile.namespace
                or document["revision"]!=profile.revision):
            _fail("packed evaluator did not reopen under the expected independent signer's exact manifest")
        export=reader.selected.info["exports"].get("asterion.profile")
        if export is None or _identity(export[0])!=profile.object_id:
            _fail("actual independent evaluator profile differs from its packed signed native export")
        values={}
        expected=_compilations((compiled,),budget,retained,schema_prefix=schema_prefix)
        for metric,(descriptor,prepared,fingerprint) in expected.items():
            verified=_verify_native_contents(reader,prepared,fingerprint,profile.object_id,budget)
            # Presentations and judgments stay in the separately granted
            # protected source. Ordinary metrics never receive those records.
            review = review_source if descriptor["specification"]["measure"] == "owner-review" else None
            live=NativeIndependentInstrument.from_native_file(context,profile,metric=metric,
                candidates=candidates,review_source=review)
            if live.offer.mechanism!=verified.mechanism or live.owner!=verified.namespace or live.revision!=verified.revision:
                _fail("live native instrument export differs from its independently reopened signed implementation")
            setattr(live,attribute,verified)
            values[metric]=live
            retained.claim({name:getattr(instrument,attribute).binding() for name,instrument in values.items()})
        reader.unchanged_source()
        return values


def bind_wp04_instruments(compiled,context,profile,**allocation):
    return _bind_instruments(compiled,context,profile,attribute="wp04_verified_definition",
                             schema_prefix="asterion.wp04.",**allocation)


def bind_trial_instruments(descriptors,context,profile,**allocation):
    """Reopen the actual separately signed evaluator, never just its label."""
    return _bind_instruments(_trial_set(descriptors),context,profile,attribute=_TRIAL_ATTRIBUTE,
                             schema_prefix=_TRIAL_SCHEMA,**allocation)


def _seal_request(compiled,instruments,budget,*,key,attribute,schema_prefix):
    """Bind the concrete instrument proof into the ordinary full-product request."""
    with MemoryOwner(budget) as retained:
        expected=_compilations((compiled,),budget,retained,schema_prefix=schema_prefix)
        if not isinstance(instruments,dict) or set(expected)!=set(instruments):
            _fail("all exact independent evaluator definitions must be reopened before allocation")
        proofs={}
        for metric,live in instruments.items():
            proof=getattr(live,attribute,None)
            if (not isinstance(live,NativeIndependentInstrument) or not isinstance(proof,VerifiedDefinition)
                    or proof.metric!=metric or proof.descriptor_sha256!=expected[metric][2]
                    or proof.namespace!=live.owner or proof.revision!=live.revision or proof.mechanism!=live.offer.mechanism):
                _fail("the selected live owner did not independently verify the exact authored predicate")
            proofs[metric]=proof.binding()
            retained.claim(proofs)
        return {**compiled["request"],key:proofs}


def _verify_request_enrollment(request,frozen,instruments,*,key,attribute):
    """Fail before any native trial when the signed operative evaluator changed."""
    selected=request.get(key)
    declared={row["identity"] for row in frozen["instruments"].values()}
    if not isinstance(selected,dict) or set(selected)!=declared:
        _fail("frozen request lacks its complete exact independently reopened metric definitions")
    for metric,expected in selected.items():
        live=instruments.get(metric)
        proof=getattr(live,attribute,None)
        if (not isinstance(live,NativeIndependentInstrument) or not isinstance(proof,VerifiedDefinition)
                or proof.binding()!=expected or proof.metric!=metric or
                live.owner!=proof.namespace or live.revision!=proof.revision or live.offer.mechanism!=proof.mechanism):
            _fail("live instrument differs from the operative definition independently verified at enrollment")


def seal_verified_wp04_request(compiled,instruments,budget):
    return _seal_request(compiled,instruments,budget,key=_KEY,attribute="wp04_verified_definition",
                         schema_prefix="asterion.wp04.")


def seal_trial_request(request,descriptors,*,instruments,bindings,budget):
    """Bind the compiled observer to the actual exact owner/role allocation."""
    if not isinstance(request,dict) or TRIAL_ENROLLMENT_KEY in request:
        _fail("the frozen request cannot supply or override its own signed definition proof")
    if not isinstance(bindings,dict) or not isinstance(instruments,dict):
        _fail("the exact allocated gate bindings and actual reopened instruments are required")
    for value in bindings.values():
        if not isinstance(value,dict):
            _fail("an allocated instrument binding must be a named record")
        live=instruments.get(value.get("identity"))
        if (not isinstance(live,NativeIndependentInstrument) or live.owner!=value.get("owner")
                or live.revision!=value.get("revision") or live.metric!=value.get("identity")):
            _fail("live instrument differs from the frozen gate owner, revision or identity")
    if {value.get("identity") for value in bindings.values()}!=set(instruments):
        _fail("each exact enrolled definition must be selected by the frozen gate")
    return _seal_request(_trial_set(descriptors,request),instruments,budget,key=TRIAL_ENROLLMENT_KEY,
                         attribute=_TRIAL_ATTRIBUTE,schema_prefix=_TRIAL_SCHEMA)


def verify_wp04_request_enrollment(request,frozen,instruments):
    _verify_request_enrollment(request,frozen,instruments,key=_KEY,attribute="wp04_verified_definition")


def verify_trial_request_enrollment(request,frozen,instruments):
    _verify_request_enrollment(request,frozen,instruments,key=TRIAL_ENROLLMENT_KEY,attribute=_TRIAL_ATTRIBUTE)


def verify_trial_runtime_independence(bindings,files):
    """Check actual native role allocations, including retained process pins."""
    values=list(bindings.values())
    for role,file in files.items():
        namespace,revision=(file.get("namespace"),file.get("revision")) if isinstance(file,dict) else (file.namespace,file.revision)
        if not isinstance(namespace,str) or not namespace or not isinstance(revision,str) or not revision:
            _fail("the actual trial file role has no exact owner and revision")
        for binding in values:
            if namespace==binding["owner"] or revision==binding["revision"]:
                raise OwnedFault("circular_evaluation",
                    "Actual trial file overlaps the independently signed evaluator authority",
                    role=role,instrument=binding["identity"])


def verify_wp04_runtime_independence(frozen, files):
    """Recheck the actual opened files; the enrollment pin list is not authority."""
    for role, file in files.items():
        for binding in frozen["instruments"].values():
            if file.namespace==binding["owner"] or file.revision==binding["revision"]:
                raise OwnedFault("circular_evaluation",
                    "Actual WP04 trial file overlaps the independently signed evaluator authority",
                    role=role,instrument=binding["identity"])
