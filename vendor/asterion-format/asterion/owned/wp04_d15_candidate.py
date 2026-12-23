"""Private actual D15 E09 fit → signed K06 candidate → read-only trial."""

from dataclasses import dataclass
from hashlib import sha256
from pathlib import Path
import os
import math
import unicodedata

from .contracts import OwnedFault
from .independent_package import IndependentPackageReader, Limits
from .native_evaluation import observed_fingerprint
from .native_experiments import ExperimentFile
from .package import OwnedNeutralMaterializer
from .portable_creator import NativeConstructionProvider

D15_CLEAN_SCOPE="asterion.wp04.d15-clean-portable-motion/1"


def _fail(message,**details):
    raise OwnedFault("incomplete_worked_fixture",message,**details)


def _sha(value):
    return isinstance(value,str) and len(value)==64 and all(c in "0123456789abcdef" for c in value)


@dataclass(frozen=True)
class PreparedD15Candidate:
    # Selected, signed and reopened on a read-only candidate role. Publication
    # remains a separate explicit Owner action via the existing materializer.
    experiment_file: ExperimentFile
    enrollment: dict
    prepared: dict


def prepare_d15_candidate(provider,materializer,item,context,*,system,fit_roots,selection_roots,heldout_roots,
                          motion_options,maximum_signed_bytes,budget,phase_grants):
    if not {"product_execution","independent_evaluation","private_fixture_construction"}<=set(phase_grants):
        raise OwnedFault("execution_not_authorized","D15 native candidate construction requires its separate bounded private qualification grant")
    if (not isinstance(provider,NativeConstructionProvider) or provider.derivative!="K06"
            or not provider.reconstruction_operation or not isinstance(materializer,OwnedNeutralMaterializer)
            or item.derivative!="K06" or item.mode!="reconstruction" or not isinstance(system,str) or not system
            or type(maximum_signed_bytes) is not int or maximum_signed_bytes<=0):
        _fail("D15 requires the actual E09 reconstruction→native K06 construction and private signed staging ports")
    fit_originals=frozenset(fit_roots)
    selection=frozenset(selection_roots)
    heldout=frozenset(heldout_roots)
    original_union=fit_originals|selection|heldout
    if (any(len(group)!=2 for group in (fit_originals,selection,heldout)) or len(original_union)!=6
            or not all(map(_sha,original_union)) or heldout.intersection(item.evidence_roots)):
        _fail("D15 assigned fit, independent period selection and untouched original stereo captures must remain disjoint")
    if item.expected_revision is not None:
        _fail("D15 qualification constructs a new independent private Motion, never overwrites an existing clip")
    if (not isinstance(motion_options,dict) or not motion_options.get("trustedKeys")
            or any(motion_options.get(key) for key in ("edit","construct","publication","signingKeyFile","inspectUntrusted"))):
        _fail("D15 actuated candidate must reopen as an ordinary read-only K06 dependency")
    candidate=provider.construct(item,context,budget,withheld_evidence=heldout)
    native=candidate["native"]
    fit_record=native["construction"]["reconstruction"]
    actual=fit_record["fittedKnowledge"].get(system)
    if not isinstance(actual,dict) or actual.get("kind")!="periodic-field" or actual.get("independentlyAccepted") is not False:
        _fail("D15 exact E09 source system did not emit an operative, uncovered scalar periodic fit")
    originals=set(actual.get("sourceScope",{}).get("sourceRoots",()))
    authorized=set()
    for record in native.get("evidence",()):
        budget.charge(work=64)
        authorized.update((record.get("root"),record.get("sha256"),*((record.get("provenance") or {}).get("sources",()))))
    if not (fit_originals|selection)<=originals or not originals<=authorized or authorized&heldout:
        _fail("D15 signed K06 candidate lacks its fit stereo evidence or references a withheld source")
    uses=fit_record.get("uses")
    if not isinstance(uses,list) or not any(isinstance(row,dict) and system in row.get("fits",())
                                             and row.get("mechanism") in native["records"]["mechanisms"] for row in uses):
        _fail("D15 returned signed construction has no operative file mechanism using the exact fit")
    if not _sha(candidate.get("providerRevision")) or not candidate.get("fitMechanism"):
        _fail("D15 producer response lacks its actual exact E09 fit dispatch pin")
    prepared=materializer.prepare(item,candidate,budget)
    signed=prepared["candidate"]
    if (signed.get("namespace")!=item.authority or signed.get("object")!=native["profile_id"]
            or not all(_sha(signed.get(key)) for key in ("revision","manifestChunk","candidateSha256"))):
        _fail("D15 native writer returned a different or incomplete candidate identity")
    path=Path(signed["candidateFile"])
    if path.resolve()!=Path(materializer.publication["stagingPath"]).resolve():
        _fail("D15 signed candidate escaped the host-selected private staging path")
    descriptor=os.open(path,os.O_RDONLY|getattr(os,"O_NOFOLLOW",0))
    with os.fdopen(descriptor,"rb") as source:
        stat=os.fstat(source.fileno())
        if not 0<stat.st_size<=maximum_signed_bytes:
            raise OwnedFault("resource_exhausted","D15 actual signed private candidate exceeds the admitted file byte extent")
        fingerprint=sha256()
        from .conformance import reserved
        with reserved(budget,2<<20):
            remaining=stat.st_size
            while remaining:
                chunk=source.read(min(remaining,1<<20))
                if not chunk:
                    _fail("D15 actual private candidate ended during signed byte observation")
                remaining-=len(chunk)
                budget.charge(work=len(chunk))
                fingerprint.update(chunk)
            after=os.fstat(source.fileno())
            if (after.st_size,after.st_mtime_ns,after.st_ctime_ns)!=(stat.st_size,stat.st_mtime_ns,stat.st_ctime_ns):
                _fail("D15 private candidate changed during bounded signed artifact inspection")
        if fingerprint.hexdigest()!=signed["candidateSha256"]:
            _fail("D15 staged file bytes differ from the actual native writer's signed candidate")
        with IndependentPackageReader(source,budget,limits=Limits(read_bytes=maximum_signed_bytes*4,closure_bytes=maximum_signed_bytes),
                revision=signed["revision"],trusted_keys=motion_options["trustedKeys"],revoked_keys=motion_options.get("revokedKeys",()),
                minimum_epoch=motion_options.get("minimumEpochs",{})) as reader:
            report=reader.report()
            if (report.get("profile")!="K06" or report.get("authority")!="authorized-for-observation"
                    or any(report[k]!=signed[orig] for k,orig in (("namespace","namespace"),("revision","revision"),
                                                                 ("signedManifestChunk","manifestChunk")))):
                _fail("D15 signed closure cannot independently reopen with its exact K06 owner and revision")
            closure=reader.closure(include_manifest_profiles=True)
            if not closure.get("complete") or any(entry["profile"]=="E09" for entry in closure["reachableManifestProfiles"]):
                _fail("D15 signed K06 must independently reopen with no required E09 dependency")
            reader.unchanged_source()
    motion=ExperimentFile(path,signed["namespace"],signed["revision"],"K06",dict(motion_options))
    enrollment={"namespace":signed["namespace"],"revision":signed["revision"],"object":signed["object"],
                "manifestChunk":signed["manifestChunk"],"closureDigest":closure["closureDigest"],
                "creatorNamespace":context.backend.namespace,"creatorRevision":candidate["providerRevision"],
                "fitOperation":candidate["fitOperation"],"fitMechanism":candidate["fitMechanism"],
                "fitEnvelopeDigest":observed_fingerprint(actual,budget),
                "fitRoots":sorted(fit_originals),"selectionRoots":sorted(selection),"heldoutRoots":sorted(heldout)}
    return PreparedD15Candidate(motion,enrollment,prepared)


def validate_d15_enrollment(enrollment):
    fields={"namespace","revision","object","manifestChunk","closureDigest","creatorNamespace","creatorRevision",
            "fitOperation","fitMechanism","fitEnvelopeDigest","fitRoots","selectionRoots","heldoutRoots"}
    if (not isinstance(enrollment,dict) or set(enrollment)!=fields
            or not all(_sha(enrollment[k]) for k in ("revision","manifestChunk","closureDigest","creatorRevision","fitEnvelopeDigest"))
            or not all(isinstance(enrollment[k],str) and enrollment[k] for k in fields-{"fitRoots","selectionRoots","heldoutRoots"})
            or any(not isinstance(enrollment[k],list) or len(enrollment[k])!=2
                   or not all(map(_sha,enrollment[k])) or len(set(enrollment[k]))!=2 for k in ("fitRoots","selectionRoots","heldoutRoots"))
            or len(set(enrollment["fitRoots"])|set(enrollment["selectionRoots"])|set(enrollment["heldoutRoots"]))!=6
            or enrollment["creatorNamespace"]==enrollment["namespace"]
            or not enrollment["fitOperation"].startswith("reconstruct/native/K06/")):
        _fail("D15 prepared enrollment needs the actual E09 and independent signed K06 revision pins")
    return enrollment


def observe_prepared_d15(native,fit,motion_source,enrollment,budget):
    validate_d15_enrollment(enrollment)
    steps=native["steps"]
    scoped=native.get("executionScope",{})
    retired=steps.get("d15-retire-creator",{})
    if (scoped.get("schema")!=D15_CLEAN_SCOPE
            or retired.get("observation",{}).get("operation")!="closed_creator_before_ordinary_reuse"
            or retired.get("result",{}).get("revision")!=enrollment["creatorRevision"]):
        _fail("D15 ordinary receiving calls must follow actual Creator retirement")
    for role in ("motion","receiver"):
        closure=native["receiversBefore"][role]
        if (not isinstance(closure.get("requiredManifestProfiles"),list) or
                any(entry["profile"]=="E09" for entry in closure["requiredManifestProfiles"])):
            _fail("D15 actual receiving closure requires Creator",role=role)
    reopened=steps.get("d15-prepared-motion")
    if not isinstance(reopened,dict) or reopened.get("observation",{}).get("operation")!="independent_closure_read":
        _fail("D15 actual staged K06 was not independently reopened before sampling")
    signed=reopened.get("result")
    if (not isinstance(signed,dict) or not signed.get("materialized")
            or any(signed.get(key)!=enrollment[anchor] for key,anchor in (
                ("namespace","namespace"),("revision","revision"),("signedManifestChunk","manifestChunk"),
                ("closureDigest","closureDigest")))
            or any(motion_source.get(key)!=enrollment[key] for key in ("namespace","revision","object"))):
        _fail("D15 actual sampled K06 differs from the enrolled freshly constructed private signed file")
    replay=steps["reconstruct-motion"]
    source=replay.get("result")
    if (not isinstance(source,dict) or replay.get("observation",{}).get("operation")!="nativeInvoke"
            or any(source.get(k)!=enrollment[field] for k,field in (
                ("namespace","creatorNamespace"),("revision","creatorRevision"),("mechanism","fitMechanism")))
            or observed_fingerprint(fit,budget)!=enrollment["fitEnvelopeDigest"]):
        _fail("D15 independent forward replay did not reopen the exact native E09 fit installed into this K06")
    return {"actualCreatorSessionRetired":True,"actualCreatorRequiredByReceivers":False,
            "actualCandidateManifest":signed["signedManifestChunk"],"actualCandidateClosure":signed["closureDigest"],
            "actualFitEnvelopeDigest":enrollment["fitEnvelopeDigest"],"actualCreatorNamespace":source["namespace"],
            "actualCreatorRevision":source["revision"]}


def observe_independent_receiver_state(step,pointer,identity,receiver,budget):
    """Check the supplied-state identity against the exact independently queried signed object.

    This D15 physical calibration uses normal-scale metric positions and
    canonical JSON scalars. It does not mint a foreign lease or identify a
    scoped task-local digest as a package identity.
    """
    from .native_experiments import exact_pointer
    from .contracts import canonical
    from .conformance import reserved
    from .ownership import inventory
    actual=step.get("result")
    if (not isinstance(actual,dict) or step.get("observation",{}).get("operation")!="nativeQuery"
            or any(actual.get(k)!=receiver[k] for k in ("namespace","revision"))
            or not isinstance(actual.get("records"),list) or len(actual["records"])!=1
            or not isinstance(pointer,str)
            or not any(pointer==base or pointer.startswith(base+"/") for base in ("/records/0/value","/records/0/payload"))):
        _fail("D15 clean receiver state did not come from the independently signed receiver package")
    state=exact_pointer(actual,pointer)
    if not isinstance(state,dict) or state.get("schema")!="asterion.motion-receiver-state/1":
        _fail("D15 signed receiver object does not supply the actual native receiving-state schema")

    def inspect(value,depth=0):
        budget.charge(work=1)
        if depth>64:
            _fail("D15 separately calibrated receiver state exceeds its measuring depth")
        if isinstance(value,dict):
            for key,child in value.items():
                inspect(key,depth+1)
                inspect(child,depth+1)
        elif isinstance(value,list):
            for child in value:
                inspect(child,depth+1)
        elif isinstance(value,str):
            budget.charge(work=len(value))
            if not unicodedata.is_normalized("NFC",value):
                _fail("D15 independent metric receiver must retain its declared canonical scalar strings")
        elif type(value) is float:
            if (not math.isfinite(value) or (value==0 and math.copysign(1.,value)<0) or "e" in repr(value)):
                _fail("D15 independent signed normal-scale metric fixture cannot substitute differently encoded float scalars")
        elif type(value) is int and not -(1<<63)<=value<(1<<64):
            _fail("D15 independent signed receiver exceeds the normal integer carrier")
    extent=sum(inventory(state).values())
    with reserved(budget,extent*4+4096):
        inspect(state)
        octets=canonical(state)
        domain=b"motion-receiver-state/v1"
        verify=sha256()
        for prefix in (b"ASTERION/request/v1\0",len(domain).to_bytes(8,"little"),domain,len(octets).to_bytes(8,"little"),octets):
            budget.charge(work=len(prefix))
            verify.update(prefix)
        if identity!={"kind":"supplied-native-state","digest":verify.hexdigest()}:
            _fail("D15 actual receiving solver substituted the signed measured receiver state")


def validate_d15_attachment(attachment):
    if (not isinstance(attachment,dict) or set(attachment)!={"method","namespace","revision","manifestChunk","policy"}
            or attachment["method"]!="clipAttach" or not all(_sha(attachment[k]) for k in ("revision","manifestChunk"))
            or not isinstance(attachment["namespace"],str) or not attachment["namespace"]
            or not isinstance(attachment["policy"],dict) or not attachment["policy"].get("activeLease")):
        _fail("D15 normal E09 acquisition must use the one exact original owner's actual readonly signed lease")
    return attachment


def preflight_d15_acquisition(runner,fixed):
    files,options=runner.files,runner.options
    if (runner.primary!="motion" or set(files)!=set(fixed)
            or set(fixed)!={"original","acquisition-original","creator","motion","receiver"}
            or files["motion"].profile!="K06" or files["creator"].profile!="E09"
            or any(f.profile=="E09" for role,f in files.items() if role!="creator")
            or len({f.namespace for f in files.values()})!=5 or len(set(runner.paths.values()))!=5):
        _fail("D15 requires separate immutable original acquisition, untouched original evidence, Creator and receiving files")
    for role,file in files.items():
        runner.budget.charge(work=64)
        supplied=options[role]
        grants=frozenset({"clipAttach"}) if role=="creator" else frozenset()
        if (file.operation_capabilities or file.allowed_effects!=grants
                or any(supplied.get(key) for key in ("construct","publication","signingKeyFile","taskRuntime"))
                or bool(supplied.get("edit"))!=(role=="creator")
                or (role!="creator" and supplied.get("dependencies"))):
            _fail("D15 only permits a disposable Creator clip attachment; other packages cannot mount dependencies",role=role)
    mounted=options["creator"].get("dependencies")
    acquisition=files["acquisition-original"]
    if (not isinstance(mounted,list) or len(mounted)!=1 or not isinstance(mounted[0],dict)
            or set(mounted[0])!={"path","revision"} or not isinstance(mounted[0]["path"],str)
            or Path(mounted[0]["path"]).resolve(strict=True)!=runner.paths["acquisition-original"]
            or mounted[0]["revision"]!=acquisition.revision):
        _fail("D15 Creator may mount only the precise acquisition original package, never the untouched acceptance originals")
    closure=runner.closure_observation("acquisition-original",include_manifest_profiles=True)
    if (not closure.get("materialized") or closure.get("authority")!="authorized-for-observation"
            or (closure["namespace"],closure["revision"])!=(acquisition.namespace,acquisition.revision)
            or any(k["profile"]=="E09" or k.get("namespace")==files["original"].namespace
                   for k in closure["requiredManifestProfiles"])):
        _fail("D15 acquired original signed closure would expose an unrelated or the untouched acceptance package")
    return {"schema":D15_CLEAN_SCOPE,"immutableFileRoles":sorted(files),
            "acquisitionOriginalNamespace":acquisition.namespace,"acquisitionOriginalRevision":acquisition.revision,
            "acquisitionOriginalManifest":closure["signedManifestChunk"]}


def admit_d15_acquisition(runner,fixed,experiment):
    prepared=getattr(runner,"_d15_original_preflight",None)
    if not prepared or frozenset(prepared["immutableFileRoles"])!=fixed:
        _fail("D15 acquisition host did not preflight its separate raw original scopes before native package loading")
    attached=[row for row in experiment["steps"] if row.get("id")=="d15-attach-acquisition"]
    if len(attached)!=1 or attached[0].get("kind")!="request" or attached[0].get("file")!="creator":
        _fail("D15 exact acquisition lease is absent or not scoped to the Creator")
    attachment=validate_d15_attachment(attached[0].get("request"))
    if (attachment["namespace"],attachment["revision"],attachment["manifestChunk"])!=(
            prepared["acquisitionOriginalNamespace"],prepared["acquisitionOriginalRevision"],prepared["acquisitionOriginalManifest"]):
        _fail("D15 Creator acquisition lease must match the independently reopened actual signed source manifest")
    return prepared


def d15_replay_source_record(record,original_read_step):
    """Lower exactly the observed, attached native byte range into the E09 port."""
    from copy import deepcopy
    source=deepcopy(record)
    original=source["native"]["nativeResource"]
    descriptor=original["descriptor"]
    handle=original["source"]
    def actual(name):
        return {"observedStep":original_read_step,"pointer":"/"+name}
    source["sha256"]=actual("sha256")
    source["bytes"]=actual("end")
    descriptor.update(size=actual("end"),sha256=actual("sha256"))
    handle.update(namespace=actual("namespace"),revision=actual("revision"),object=actual("resource"))
    handle.update({name:{"observedStep":"d15-attach-acquisition","pointer":"/"+name}
                   for name in ("lease","lease_epoch","generation")})
    # Match the same admitted native source envelope passed by the ordinary
    # E09 construction adapter; no host path, file locator or sample data.
    return {key:source[key] for key in ("root","sha256","bytes","native","provenance","uncertainty") if key in source}


def validate_d15_replay_sources(rows,steps,reference):
    if not isinstance(rows,list) or len(rows)!=4:
        _fail("D15 E09 has exactly four attached observed acquisition original resources")
    seen=set()
    raw_rows={}
    for row in rows:
        if (not isinstance(row,dict) or not {"root","sha256","bytes","native"}<=row.keys() or
                row.keys()-{"root","sha256","bytes","native","provenance","uncertainty"}):
            _fail("D15 ordinary replay accepts only the same authorized source evidence envelope")
        actual=row["sha256"]
        if (not isinstance(actual,dict) or set(actual)!={"observedStep","pointer"} or actual["pointer"]!="/sha256"
                or actual["observedStep"] not in steps or actual["observedStep"] in seen):
            _fail("D15 construction must actually dereference each acquired original byte passage")
        step=actual["observedStep"]
        seen.add(step)
        if row["root"]!=steps[step]:
            _fail("D15 K06 E09 replay original evidence root does not match the independently observed camera bytes")
        def ref(name,source=step):
            return {"observedStep":source,"pointer":"/"+name}
        selected=row["native"].get("nativeResource") if isinstance(row["native"],dict) else None
        descriptor=selected.get("descriptor") if isinstance(selected,dict) else None
        handle=selected.get("source") if isinstance(selected,dict) else None
        if (row["bytes"]!=ref("end") or not isinstance(descriptor,dict) or not isinstance(handle,dict)
                or descriptor.get("size")!=ref("end") or descriptor.get("sha256")!=actual
                or any(handle.get(key)!=ref(value) for key,value in (("namespace","namespace"),("revision","revision"),("object","resource")))
                or any(handle.get(key)!=ref(key,"d15-attach-acquisition") for key in ("lease","lease_epoch","generation"))):
            _fail("D15 E09 replay must open that exact leased native original, not reuse detached/precomputed amplitudes")
        raw_rows[row["root"]]=row["native"]

    stereo_charts=[]
    primary=set()
    for partition in ("fit","selection"):
        views=reference[partition+"Views"]
        roots=[view["sha256"] for view in views]
        primary.add(roots[0])
        package=raw_rows[roots[0]].get("reconstructionEvidence")
        if (not isinstance(package,dict) or set(package)!={"schema","derivative","observations"}
                or package["schema"]!="asterion.native-reconstruction-evidence/1" or package["derivative"]!="K06"
                or not isinstance(package["observations"],list) or len(package["observations"])!=1):
            _fail("D15 each acquired camera pair contributes its one ordinary K06 raw reconstruction proposal")
        item=package["observations"][0]
        if (not isinstance(item,dict)
                or set(item)!={"id","system","kind","sourceWork","partition","sourceRoots","frame","units","domain","originalMotion"}
                or item["partition"]!=partition or item["sourceRoots"]!=roots or item["kind"]!="periodic-field" or item["units"]!="rad"):
            _fail("D15 the signed recipe cannot substitute premeasured observations or another package partition")
        selected=item["originalMotion"]
        if (not isinstance(selected,dict) or set(selected)!={"kind","sourceRoot","companionRoot","stereoViews","stereoChart"}
                or (selected["kind"],selected["sourceRoot"],selected["companionRoot"])!=("stereo-hinge",*roots)
                or not isinstance(selected["stereoViews"],list) or len(selected["stereoViews"])!=2):
            _fail("D15 E09 replay must select the ordinary native two-camera stereo hinge source")
        for route,view,root in zip(selected["stereoViews"],views,roots,strict=True):
            if (not isinstance(route,dict) or set(route)!={"root","workPointer","recordedWork","projectionPointer","framesPointer"}
                    or route["root"]!=root or not isinstance(route["recordedWork"],str) or not route["recordedWork"]
                    or any(route[name]!=view[name] for name in ("workPointer","projectionPointer","framesPointer"))):
                _fail("D15 measured locator/source pair differs from the separately frozen original camera enrollment")
        _validate_d15_stereo_chart(selected["stereoChart"],reference,item["system"])
        if item["frame"]!=selected["stereoChart"]["frame"]:
            _fail("D15 signed native stereo row differs from the original metric coordinate frame")
        stereo_charts.append(selected["stereoChart"])
    if (stereo_charts[0]!=stereo_charts[1]
            or any(set(native)!=( {"nativeResource","reconstructionEvidence"} if root in primary else {"nativeResource"})
                   for root,native in raw_rows.items())):
        _fail("D15 scope cannot carry detached measured amplitudes or use different clocks across acquisition partitions")


def _validate_d15_stereo_chart(chart,reference,system):
    from .conformance import rational
    if (not isinstance(system,str) or not system or not isinstance(chart,dict)
            or chart.get("schema")!="asterion.native-stereo-hinge-chart/1"
            or chart.get("geometricAuthority")!="independently-measured-hinge-frame-and-arms"
            or chart.get("clockAuthority")!="actual-original-camera-clock-calibration"
            or chart.get("clockField")!="time" or rational(chart.get("secondsPerClockUnit"))!=1
            or chart.get("frameBasis")!=reference.get("frame") or chart.get("armLengthsMetres")!=[.3,.3]
            or not isinstance(chart.get("frame"),str) or not chart["frame"]):
        _fail("D15 normal stereo producer requires the independently calibrated physical clock, arm lengths and frame")


def bind_d15_stereo_originals(backend,records,reference,chart,system,attachment,budget):
    """Author only locators/chart for real owned stereo measurement; never prepare angles."""
    from copy import deepcopy
    from .conformance import rational,reserved,strict_json
    from .native_experiments import exact_pointer

    _validate_d15_stereo_chart(chart,reference,system)
    validate_d15_attachment(attachment)
    before=budget.reservations
    attached=None
    try:
        attached=backend._request(attachment,budget)
        lease={key:attached[key] for key in ("lease","lease_epoch","generation")}
    finally:
        attached=None
        budget.release(budget.reservations-before)
    by_root={row.get("root"):row for row in records}
    pairs={partition:reference[partition+"Views"] for partition in ("fit","selection")}
    originals={row["sha256"] for views in pairs.values() for row in views}
    heldout={row["sha256"] for row in reference["heldoutViews"]}
    if (set(by_root)!=originals or len(records)!=4 or len(originals)!=4 or len(heldout)!=2 or heldout&originals
            or any(len(views)!=2 for views in pairs.values())):
        _fail("D15 original stereo source group is split into two exact fit, two selection and two never-mounted independent cameras")
    bounds=reference["maximumBytes"]
    if type(bounds) is not int or bounds<=0:
        _fail("D15 original stereo inputs require an actual finite raw observation byte grant")
    used_groups=set()
    used_camera_works=set()
    fitted=[]
    for partition,views in pairs.items():
        first,second=(by_root[row["sha256"]] for row in views)
        evidence=[first,second]
        def groups(row):
            return set((row.get("provenance") or {}).get("groups",()))
        group=groups(first)&groups(second)
        if (len(group)!=1 or group&used_groups or not all(isinstance(item,str) and item for item in group)):
            _fail("D15 actual pair needs one separately admitted original work not shared with the other acquisition partition")
        work=next(iter(group))
        used_groups.add(work)
        sources=[]
        view_refs=[]
        camera_works=set()
        for enrolled,record in zip(views,evidence,strict=True):
            root=record["root"]
            original=deepcopy(record["native"]["nativeResource"])
            handle=original["source"]
            if ((handle["namespace"],handle["revision"])!=(attachment["namespace"],attachment["revision"])
                    or record["sha256"]!=root):
                _fail("D15 calibrated source descriptor does not belong to the exact signed acquisition originals")
            handle.update(lease)
            selector={key:handle[key] for key in ("namespace","revision","lease","lease_epoch","generation","selector") if key in handle}
            request={**selector,"id":handle["object"]}
            before=budget.reservations
            opened=info=source=octets=encoded=capture=frames=None
            try:
                opened=backend._request({"method":"nativeQuery","operation":"resourceInfo",**request},budget)
                info=opened["info"]
                extent=info["size"]
                if (not 0<extent<=min(bounds,1<<20) or info.get("sha256")!=root
                        or extent!=record.get("bytes") or (opened.get("namespace"),opened.get("revision"))!=(
                            attachment["namespace"],attachment["revision"])):
                    _fail("D15 real original camera extent/hash differs from its admitted signed resource descriptor")
                source=backend._request({"method":"nativeResourceRead",**request,"start":0,"end":extent},budget)
                octets=source["bytes"]
                if (source.get("resource")!=handle["object"] or source.get("sha256")!=root
                        or (source.get("start"),source.get("end"))!=(0,extent) or len(octets)!=extent):
                    _fail("D15 selected signed camera original was not read from its actual complete extent")
                with reserved(budget,extent*2+8192):
                    encoded=bytes(octets)
                    budget.charge(work=extent)
                    if sha256(encoded).hexdigest()!=root:
                        _fail("D15 decoded camera original does not match its signed byte identity")
                    capture=strict_json(encoded,budget)
                    recorded_work=exact_pointer(capture,enrolled["workPointer"])
                    frames=exact_pointer(capture,enrolled["framesPointer"])
                    if (not isinstance(recorded_work,str) or not recorded_work or not isinstance(frames,list) or len(frames)<5
                            or rational(frames[0]["time"])!=0 or rational(frames[-1]["time"])<4):
                        _fail("D15 fittable and selection stereo must retain at least two actual complete seconds-clock cycles")
                    # A successful scoped fixture must be a genuine calibrated
                    # original, not a host-supplied track. Only locators survive.
                    exact_pointer(capture,enrolled["projectionPointer"])
                original["descriptor"]={**original["descriptor"],"size":extent,"bytes":extent,"sha256":root}
            finally:
                opened=info=source=octets=encoded=capture=frames=None
                budget.release(budget.reservations-before)
            camera_works.add(recorded_work)
            sources.append({**record,"native":{"nativeResource":original}})
            view_refs.append({"root":root,"recordedWork":recorded_work,**{name:enrolled[name] for name in (
                "workPointer","projectionPointer","framesPointer")}})
        if camera_works&used_camera_works:
            _fail("D15 fit and selection reused a separately recorded camera work")
        used_camera_works|=camera_works
        first_root,other_root=(row["root"] for row in view_refs)
        sample={"id":system+":"+partition,"system":system,"kind":"periodic-field","sourceWork":work,
            "partition":partition,"sourceRoots":[first_root,other_root],"frame":chart["frame"],"units":"rad",
            "domain":{"frame":chart["frame"],"units":"rad","representation":"native-3d"},
            "originalMotion":{"kind":"stereo-hinge","sourceRoot":first_root,"companionRoot":other_root,
                "stereoViews":view_refs,"stereoChart":deepcopy(chart)}}
        sources[0]["native"]["reconstructionEvidence"]={"schema":"asterion.native-reconstruction-evidence/1",
            "derivative":"K06","observations":[sample]}
        fitted.extend(sources)
    return fitted
