"""Prepare and independently reopen the actual E09-created signed K01 candidate."""
from dataclasses import dataclass
from hashlib import sha256
from pathlib import Path
import os
from uuid import UUID

from .character_reconstruction_native import METRIC_FIT, METRIC_OPERATION, METRIC_SCENE_OPERATION, METRIC_SCENE_PATH
from .collection import _project
from .conformance import reserved
from .contracts import OwnedFault
from .independent_package import Allocation, IndependentPackageReader, Limits
from .native_evaluation import observed_fingerprint
from .native_experiments import ExperimentFile
from .package import OwnedNeutralMaterializer
from .portable_creator import NativeConstructionProvider


def fail(message):
    raise OwnedFault("incomplete_worked_fixture","Measured K01 private qualification: "+message)


def _sha(value):
    return isinstance(value,str) and len(value)==64 and all(c in "0123456789abcdef" for c in value)


@dataclass(frozen=True)
class PreparedMeasuredCharacter:
    experiment_file: ExperimentFile
    enrollment: dict
    prepared: dict


def prepare_measured_character(provider,materializer,item,context,*,fit_roots,heldout_roots,heldout_raw_sha256,options,maximum_signed_bytes,budget,phase_grants):
    """Run existing ordinary E09 reconstruction and native private writer only in the later phase."""
    if not {"product_execution","independent_evaluation","private_fixture_construction"}<=set(phase_grants):
        raise OwnedFault("execution_not_authorized","Measured K01 future ordinary source construction and private-file signing need separate grants")
    if (not isinstance(provider,NativeConstructionProvider) or provider.derivative!="K01" or not provider.reconstruction_operation
            or not isinstance(materializer,OwnedNeutralMaterializer) or item.derivative!="K01"
            or item.mode!="reconstruction" or item.expected_revision is not None
            or type(maximum_signed_bytes) is not int or maximum_signed_bytes<=0):
        fail("normal E09 native provider and a new private staged measured Character are required")
    original=set(fit_roots)
    withheld=set(heldout_roots)
    protected_octets=set(heldout_raw_sha256)
    if (len(original)<2 or len(withheld)<2 or len(protected_octets)<4 or any(not _sha(v) for v in original|withheld|protected_octets)
            or original&(withheld|protected_octets) or (withheld|protected_octets).intersection(item.evidence_roots)):
        fail("actual calibration originals and protected independent consumer originals must be disjoint")
    if (not isinstance(options,dict) or not options.get("trustedKeys")
            or any(options.get(k) for k in ("edit","construct","publication","inspectUntrusted","signingKeyFile"))):
        fail("new K01 must be independently reopened as ordinary immutable read-only source")
    candidate=provider.construct(item,context,budget,withheld_evidence=frozenset(withheld|protected_octets))
    native=candidate["native"]
    reconstruction=native["construction"]["reconstruction"]
    fit=reconstruction["fittedKnowledge"].get(METRIC_FIT)
    if (not isinstance(fit,dict) or fit.get("kind")!="measured-metric-reconstruction"
            or fit.get("independentlyAccepted") is not False):
        fail("actual E09 provider failed to produce the native measured-rig and separately fitted diffuse candidate")
    measured=fit["value"]
    record=measured.get("riggedAppearanceScene")
    if (not isinstance(record,dict) or not isinstance(measured.get("independentRig"),dict)
            or not isinstance(measured.get("independentMaterial"),dict) or record.get("canonicalMutation") is not False
            or not _sha(record.get("bindingGeometryDigest")) or not _sha(record.get("actualRigCatalogDigest"))):
        fail("unseen but unmeasured face/body evidence cannot stand in for a mounted measured rig/material closure")
    scope=set(fit.get("sourceScope",{}).get("sourceRoots",()))
    ids=set()
    acquired_octets=set()
    for source in native["evidence"]:
        budget.charge(work=64)
        ids.update([source["root"],*((source.get("provenance") or {}).get("sources",()))])
        acquired_octets.add(source["sha256"])
    if (not original<=scope or not scope<=ids or not acquired_octets or any(not _sha(v) for v in acquired_octets)
            or (ids|acquired_octets)&(withheld|protected_octets)):
        fail("actual E09 learned candidate changed the calibrated authority/evaluation partitions or reused original bytes")
    mechanism_ops=native["operations"]
    if (METRIC_SCENE_OPERATION not in mechanism_ops or not _sha(candidate.get("providerRevision"))
            or not candidate.get("fitMechanism") or not str(candidate.get("fitOperation","")).startswith("reconstruct/native/K01/")):
        fail("actual E09 fit/native K01 portability operation is absent")
    staged=materializer.prepare(item,candidate,budget)
    signed=staged["candidate"]
    if (signed.get("namespace")!=item.authority or signed.get("object")!=native["profile_id"]
            or not all(_sha(signed.get(k)) for k in ("manifestChunk","revision","candidateSha256"))):
        fail("normal native signed K01 candidate changed its exact independent ownership")
    path=Path(signed["candidateFile"])
    if path.resolve()!=Path(materializer.publication["stagingPath"]).resolve():
        fail("owner-signed exact materialization escaped the authorized private fixture")
    limits=Limits(read_bytes=maximum_signed_bytes*4,closure_bytes=maximum_signed_bytes)
    descriptor=os.open(path,os.O_RDONLY|getattr(os,"O_NOFOLLOW",0))
    with os.fdopen(descriptor,"rb") as fileinfo:
        status=os.fstat(fileinfo.fileno())
        if not 0<status.st_size<=maximum_signed_bytes:
            raise OwnedFault("resource_exhausted","Measured K01 private signed candidate exceeds its actual file allowance")
        fingerprint=sha256()
        with reserved(budget,2<<20):
            for data in iter(lambda:fileinfo.read(1<<20),b""):
                budget.charge(work=len(data))
                fingerprint.update(data)
        current=os.fstat(fileinfo.fileno())
        if (status.st_size,status.st_mtime_ns,status.st_ctime_ns)!=(current.st_size,current.st_mtime_ns,current.st_ctime_ns) or fingerprint.hexdigest()!=signed["candidateSha256"]:
            fail("actual privately staged candidate bytes differ from the native writer's signed artifact")
        with IndependentPackageReader(fileinfo,budget,limits=limits,revision=signed["revision"],
                trusted_keys=options["trustedKeys"],revoked_keys=options.get("revokedKeys",()),
                minimum_epoch=options.get("minimumEpochs",{})) as reader, Allocation(budget) as temporary:
            report=reader.report()
            closure=reader.closure(include_manifest_profiles=True)
            if (report.get("profile")!="K01" or report.get("authority")!="authorized-for-observation"
                    or any(report[k]!=signed[orig] for k,orig in (("namespace","namespace"),("revision","revision"),("signedManifestChunk","manifestChunk")))
                    or not closure.get("complete")
                    or any(entry["profile"]=="E09" for entry in closure["reachableManifestProfiles"])):
                fail("actual native K01 cannot independently reopen without the constructing E09")
            with reader.semantic_record("objects",signed["object"]) as profile_record:
                if profile_record is None:
                    fail("independent signed K01 profile record is absent")
                wire=profile_record
                for name in METRIC_SCENE_PATH.lstrip("/").split("/"):
                    wire=wire.field(name)
                mount=_project(wire,budget,temporary)
            with reader.semantic_record("objects",mount["object"]) as mesh_record:
                if mesh_record is None:
                    fail("actual K01 measured native object is not retained in its own manifest")
                reopened=_project(mesh_record.field("payload"),budget,temporary)
                if (observed_fingerprint(reopened,budget)!=observed_fingerprint(record,budget)
                        or reopened.get("bindingGeometryDigest")!=mount.get("bindingGeometryDigest")
                        or reopened.get("actualRigCatalogDigest")!=mount.get("rigCatalogDigest")
                        or mount.get("operation")!=METRIC_SCENE_OPERATION):
                    fail("signed publication did not persist the exact measured native body, skin and diffuse material")
            readers={}
            for role,operation in (("readerMechanism",METRIC_SCENE_OPERATION),("fitReaderMechanism",METRIC_OPERATION)):
                export=reader.selected.info["exports"].get(operation)
                if export is None or len(export[0])!=32:
                    fail("new signed K01 omitted one actual operative readback mechanism")
                raw=export[0]
                readers[role]=":".join(str(UUID(bytes=raw[i:i+16])) for i in (0,16))
                if not readers[role].startswith(signed["namespace"]+":"):
                    fail("ordinary K01 readback mechanism belongs to an external creator")
            reader.unchanged_source()
    enrollment={**{k:signed[k] for k in ("namespace","revision","object","candidateSha256")},
              "signedManifestChunk":signed["manifestChunk"],"closureDigest":closure["closureDigest"],
              "creatorNamespace":context.backend.namespace,"creatorRevision":candidate["providerRevision"],
              "fitOperation":candidate["fitOperation"],"fitMechanism":candidate["fitMechanism"],
              "fitEnvelopeDigest":observed_fingerprint(fit,budget),"fitValueDigest":observed_fingerprint(measured,budget),"mount":mount,
              "sourceRoots":sorted(scope),"fittedOriginalSha256":sorted(acquired_octets),"originalHeldOutRoots":sorted(withheld),
              "originalHeldOutSha256":sorted(protected_octets),**readers}
    return PreparedMeasuredCharacter(ExperimentFile(path,signed["namespace"],signed["revision"],"K01",dict(options)),enrollment,staged)


def issue_measured_reuse_leases(library,prepared,receivers,*,authority,budget,phase_grants):
    """Issue exact object-read leases from the freshly signed private K01 owner."""
    if not {"product_execution","independent_evaluation","private_fixture_construction"}<=set(phase_grants):
        raise OwnedFault("execution_not_authorized","Actual qualification lease issuance is a later private owner action")
    if not isinstance(prepared,PreparedMeasuredCharacter) or set(receivers)!={"geometry","animation"}:
        fail("normal measured K01 lease issuance is limited to the two exact independently frozen ordinary recipients")
    fields={"signingKeyFile","trustedKeys","observedTime","expires","maximumLeaseWork","budget"}
    if (not isinstance(authority,dict) or set(authority)!=fields or not authority["trustedKeys"]
            or any(type(authority[k]) is not int for k in ("observedTime","expires","maximumLeaseWork"))
            or not 0<=authority["observedTime"]<authority["expires"]<=authority["observedTime"]+3600
            or authority["maximumLeaseWork"]<=0 or not isinstance(authority["budget"],dict)):
        fail("private owner lease must give exact short lifetime, signature and native resource authority")
    source=prepared.enrollment
    mount=source["mount"]
    attachments={}
    opening={k:authority[k] for k in ("signingKeyFile","trustedKeys","observedTime","budget")}
    with library.open(prepared.experiment_file.path,**opening,revision=source["revision"],edit=True,compute=False) as owner:
        for role,receiver in receivers.items():
            identity=receiver["lease"]
            issuer=source["namespace"]
            caller=receiver["namespace"]
            if not isinstance(identity,str) or not identity or issuer==caller:
                fail("private prepared measured K01 requires distinct exact recipient and lease identities")
            lease={"id":identity,"namespace":issuer,"revision":source["revision"],"caller":caller,
                   "issuer":issuer,"purpose":"independent ordinary measured K01 reuse","operations":["query"],
                   "selectors":[{"object":mount["object"],"path":"/payload"},{"object":source["object"],"path":METRIC_SCENE_PATH}],"effects":[],"retention":["local"],
                   "not_before":authority["observedTime"],"expires":authority["expires"],"cost":authority["maximumLeaseWork"],
                   "delegate":False,"epoch":0,"parent":None}
            issued=owner.request({"method":"clipIssue","caller":caller,"lease":lease,"budget":authority["budget"]})
            if issued.get("lease")!=lease or issued.get("manifestChunk")!=source["signedManifestChunk"] or not issued.get("receiverUnchanged"):
                fail("actual private owner rejected or substituted the measured K01 object-only lease")
            budget.charge(work=1024)
            attachments[role]={"method":"clipAttach","namespace":issuer,"revision":source["revision"],
                "manifestChunk":issued["manifestChunk"],"policy":{"title":"Measured K01","purpose":lease["purpose"],
                    "activeLease":identity,"leases":[{"lease":issued["lease"],"proof":issued["proof"]}],"bindings":{}}}
    return attachments
