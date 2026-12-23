"""E09 intake of explicitly identified original oral/nasal probes for K01."""
from .knowledge_providers import C,V,I,Q,R,L,T,At,List,Call,Map,Filter,Len,Merge,Concat,Both,Require,Range,finite,fail


def nasal_policy(value, oral_sections, calibration_roots):
    if (not isinstance(value,dict) or not value.get("protocolRevision") or not value.get("gestureId") or not value.get("gestureSourceRevision")
            or not value.get("evidence") or not set(value["evidence"])<=set(calibration_roots)):
        fail("unavailable_nasal_calibration","Nasal fitting needs an actual independently calibrated protocol, gesture and evidence")
    for key in ("sectionCount","maximumSections","maximumRows","maximumSourceBytes","minimumFitWorks","minimumHeldoutWorks","afterOralSection"):
        if type(value.get(key)) is not int or value[key] < (0 if key=="afterOralSection" else 1):
            fail("invalid_nasal_calibration","Nasal fitting requires admitted source and topology bounds",field=key)
    if not 1 <= value["sectionCount"] <= value["maximumSections"] or value["minimumFitWorks"]<2 or value["afterOralSection"]>=oral_sections-1:
        fail("invalid_nasal_calibration","Passive nasal branch requires an actual interior oral junction, connected sections and separate work partitions")
    for key in ("minimumEntranceRatio","maximumEntranceRatio","relativeRankTolerance","minimumGestureSpan","minimumIncidentDifference",
                "maximumReflectionMagnitude","maximumFitNormalizedRms","maximumHeldoutNormalizedRms","maximumRelativeGeometryError",
                "maximumAbsolutePressurePa","minimumPressureSigmaPa","maximumPressureSigmaPa","maximumSectionLengthMeters"):
        if finite(value.get(key))<=0:
            fail("invalid_nasal_calibration","Nasal fitting requires explicit positive calibrated numerical scales",field=key)
    return value


def nasal_resource_descriptor(record,pin,records,roots):
    """Only an admitted original source observation can nominate the sidecar."""
    if not isinstance(pin,dict) or set(pin)!={"sourceRoot","sha256","protocolRevision"}:
        fail("unavailable_nasal_probe","Retained attributed probe needs one exact linked original")
    root=pin["sourceRoot"]
    companion=records.get(root)
    if root not in roots or companion is None or root==record["root"] or companion.get("sha256")!=pin["sha256"]:
        fail("unavailable_nasal_probe","The original independent probe is not independently admitted under its exact digest")
    raw=(companion.get("native") or {}).get("nativeResource",{})
    descriptor, handle=raw.get("descriptor",{}),raw.get("source")
    provenance=companion.get("provenance",{})
    if (not isinstance(handle,dict) or descriptor.get("sha256")!=pin["sha256"]
            or type(descriptor.get("size")) is not int or descriptor["size"]<=0
            or not pin["protocolRevision"] or not provenance.get("source_group") or not provenance.get("work_group")):
        fail("unavailable_nasal_probe","No exact authorized raw probe handle or provenance exists")
    return {**pin,"resource":handle,"size":descriptor["size"],"sourceWork":provenance["work_group"],"sourceGroup":provenance["source_group"]}


def native_nasal_scope_functions(G):
    """Connect the observation's retained pin only to an exact raw resource."""
    probe=V("probe")
    related=V("related")
    matches=Filter(I("/evidence"),Q("eq",G(V("item"),"/root"),G(probe,"/sourceRoot")))
    match=At(V("matches"),C(0))
    return {"character.nasal-probe":{"parameters":["source","vocal","attribution"],"body":L([
        ("probe",G(V("vocal"),"/nasalProbe",None)),
        ("matches",T(Q("eq",probe,C(None)),C([]),matches)),
    ],T(Both(Q("eq",G(V("attribution"),"/status"),C("supported")),Q("eq",Len(V("matches")),C(1))),
        L([("related",match),("resource",G(related,"/native/nativeResource/source",None)),
            ("provenance",G(related,"/provenance",{}))],
            T(Both(Q("ne",G(related,"/root"),G(V("source"),"/root")),Q("ne",V("resource"),C(None)),
                Q("eq",G(related,"/sha256"),G(probe,"/sha256")),Q("eq",G(related,"/native/nativeResource/descriptor/sha256",None),G(probe,"/sha256")),
                Q("ne",G(probe,"/protocolRevision",None),C(None)),Q("ne",G(V("provenance"),"/source_group",None),C(None)),
                Q("ne",G(V("provenance"),"/work_group",None),C(None)),Q("gt",G(related,"/native/nativeResource/descriptor/size",0),C(0))),
                R(sourceRoot=G(related,"/root"),sha256=G(related,"/sha256"),protocolRevision=G(probe,"/protocolRevision"),
                    resource=V("resource"),size=G(related,"/native/nativeResource/descriptor/size"),
                    sourceGroup=G(V("provenance"),"/source_group"),sourceWork=G(V("provenance"),"/work_group")),C(None))),C(None)))}}


def nasal_intake(policy, json_decode, invoke, G):
    """Read original bytes under their exact lease/digest before fitting."""
    from .owned.production_native import scoped_request
    recording=V("recording")
    probe=V("probe")
    source_scope=G(recording,"/alignment/nasalProbe",C(None))
    wrapper=R(sourceRoot=G(probe,"/sourceRoot"),sourceSha256=G(probe,"/sha256"),sourceWork=G(probe,"/sourceWork"),
        sourceGroup=G(probe,"/sourceGroup"),recordingSha256=G(recording,"/sha256"),partition=G(recording,"/partition"),
        recordingSource=G(recording,"/provenance/source_group"),recordingWork=G(recording,"/provenance/work_group"),
        speaker=G(recording,"/attribution/speaker"),sampleInterval=G(recording,"/sampleInterval"),
        sampleRate=G(recording,"/alignment/sampleRate"),document=G(V("decoded"),"/value"))
    decoded_scope=L([("decoded",invoke(json_decode,R(bytes=G(V("read"),"/bytes"))))],
        Require(Q("eq",G(V("decoded"),"/sourceSha256"),G(probe,"/sha256")),List(wrapper),"decoded-exact-original-nasal-probe"))
    read_scope=L([("read",Call("read_resource",G(probe,"/resource")))],
        Require(Both(Q("eq",G(V("read"),"/metadata/sha256"),G(probe,"/sha256")),
            Q("eq",{"op":"bytes.sha256","value":G(V("read"),"/bytes")},G(probe,"/sha256")),
            Q("eq",G(V("read"),"/metadata/size"),G(probe,"/size"))),decoded_scope,"exact-authorized-original-nasal-probe"))
    queried={"op":"native.query","request":scoped_request(G(probe,"/resource"),operation=C("resourceInfo"),id=G(probe,"/resource/object"))}
    admitted=L([("info",G(queried,"/info"))],Require(Both(Q("eq",G(V("info"),"/sha256"),G(probe,"/sha256")),
        Q("eq",G(V("info"),"/size"),G(probe,"/size")),Q("le",G(V("info"),"/size"),C(policy["maximumSourceBytes"]))),read_scope,
        "exact-original-probe-byte-admission-before-raw-read"))
    scoped=Require(Both(Q("eq",G(recording,"/attribution/status"),C("supported")),
        Q("in",G(probe,"/sourceRoot"),G(recording,"/evidence")),Q("ne",G(probe,"/sourceRoot"),G(recording,"/sourceRoot")),
        Q("eq",G(probe,"/protocolRevision"),C(policy["protocolRevision"])),Q("in",G(recording,"/partition"),C(["fit","heldout"])),
        Q("gt",G(probe,"/size"),C(0)),Q("le",G(probe,"/size"),C(policy["maximumSourceBytes"]))),admitted,
        "probe-must-belong-to-the-exact-supported-attributed-recording")
    defined={"parameters":["recording"],"body":L([("probe",source_scope)],T(Q("eq",probe,C(None)),C([]),scoped))}
    actual=Fold(Map(I("/recordings"),Call("vocal.nasal-probe",V("item"))),C([]),Concat(V("acc"),V("item")))
    fitted={"op":"signal.fit-nasal-branch","canonicalIdentity":I("/canonicalIdentity"),"policy":C(policy),"observations":actual}
    return defined, fitted


def nasal_identity_realization(sections, G, base_state, policy):
    """Expose the fitted branch only on its held-out gesture/register scope."""
    from .knowledge_providers import A,Z,Either
    names={}
    define=lambda name,args,body:names.update({"nasal."+name:{"parameters":args,"body":body}})
    invoke=lambda name,*args:Call("nasal."+name,*args)
    trajectory=G(V("performance"),"/articulatoryTrajectory",C(None))
    source_frames=G(trajectory,"/frames",C([]))
    times=Map(source_frames,G(V("item"),"/sample",C(-1)))
    preceding=Filter(V("frames"),Q("le",G(V("item"),"/sample"),V("sample")))
    following=Filter(V("frames"),Q("gt",G(V("item"),"/sample"),V("sample")))
    left=V("left")
    right=V("right")
    controls_a=G(left,"/values",C({}))
    controls_b=G(right,"/values",C({}))
    domain=At(V("ranges"),V("register"))
    alpha=T(Q("eq",G(left,"/sample"),G(right,"/sample")),C(0.0),
        A("div",A("sub",V("sample"),G(left,"/sample")),A("sub",G(right,"/sample"),G(left,"/sample"))))
    interpolation=A("add",A("mul",At(controls_a,V("gesture")),A("sub",C(1.0),alpha)),
        A("mul",At(controls_b,V("gesture")),alpha))
    define("frame-gesture",["frames","sample","gesture","register","ranges"],L([
        ("before",preceding),("after",following),
    ],T(Both(Q("gt",Len(V("before")),C(0)),Q("in",V("register"),V("ranges"))),
        L([("left",At(V("before"),Z("sub",Len(V("before")),C(1)))),("right",T(Q("gt",Len(V("after")),C(0)),At(V("after"),C(0)),left)),
            ("range",domain)],T(Both(Q("in",V("gesture"),controls_a),Q("in",V("gesture"),controls_b)),
            L([("f",interpolation)],T(Both(Q("ge",V("f"),At(V("range"),C(0))),Q("le",V("f"),At(V("range"),C(1)))),V("f"),C(None))),
            C(None))),C(None))))
    frame=G(V("row"),"/frame")
    areas=G(frame,"/areas")
    branch=V("branch")
    coordinates=Map(G(V("base"),"/frames"),R(frame=V("item"),gesture=invoke("frame-gesture",source_frames,G(V("item"),"/sample"),
        G(branch,"/gestureId"),G(V("item"),"/nativeScope/register"),G(branch,"/registerRanges"))))
    split=G(branch,"/afterOralSection")
    area_sum=A("add",At(areas,split),At(areas,Z("add",split,C(1))))
    ratio=A("add",G(branch,"/entranceOffset"),A("mul",G(branch,"/entranceSlope"),G(V("row"),"/gesture")))
    distal=G(branch,"/distalAreasOverOralSum")
    n=Len(G(branch,"/sectionLengthsMeters"))
    transformed=Map(V("rows"),L([("areaSum",area_sum)],Merge(frame,R(
        areas=Concat(areas,List(A("mul",V("areaSum"),ratio)),Map(distal,A("mul",V("areaSum"),V("item")))),
        loss=Concat(G(frame,"/loss"),Map(Range(C(0),n),C(1.0))),
        nasalReflection=G(branch,"/terminalReflection")))),"row")
    base=V("base")
    def coverage(reason):
        return Merge(base,R(coverage=Merge(G(base,"/coverage"),R(nasalBranch=R(
            application=C(reason),calibration=G(V("nasalFit"),"/state",C(None)),canonicalAnatomy=C(False))))))
    law_bound=Both(Q("eq",G(V("nasalFit"),"/state",C(None)),C("fitted-heldout-verified-equivalent-acoustic-branch")),
        Q("eq",G(branch,"/gestureId",C(None)),C(policy["gestureId"])),Q("eq",G(branch,"/afterOralSection",C(None)),C(policy["afterOralSection"])),
        Q("eq",G(branch,"/protocolRevision",C(None)),C(policy["protocolRevision"])),Q("eq",Len(G(branch,"/sectionLengthsMeters",C([]))),C(policy["sectionCount"])))
    ordered=Q("eq",Len(Filter(Range(C(1),Len(times)),Q("lt",At(times,Z("sub",V("i"),C(1))),At(times,V("i"))),"i")),Z("sub",Len(times),C(1)))
    source_clock=Both(Q("eq",G(trajectory,"/schema",C(None)),C("asterion.articulatory-trajectory/1")),
        Q("eq",G(trajectory,"/sourceModel",C(None)),G(branch,"/gestureSourceRevision")),
        Q("eq",G(trajectory,"/sampleRate",C(None)),G(base,"/sampleRate")),Q("eq",G(trajectory,"/sampleCount",C(None)),G(base,"/sampleCount")),
        Q("ge",Len(times),C(2)),T(Q("ge",Len(times),C(2)),Both(ordered,Q("eq",At(times,C(0)),C(0)),
            Q("eq",At(times,Z("sub",Len(times),C(1))),Z("sub",G(base,"/sampleCount"),C(1)))),C(False)))
    sound=Merge(base,R(frames=transformed,sectionCount=Z("add",C(sections),n),
        sectionLengths=Concat(G(base,"/sectionLengths"),G(branch,"/sectionLengthsMeters")),
        nasalBranch=R(oralSectionCount=C(sections),afterOralSection=split),
        coverage=Merge(G(base,"/coverage"),R(nasalBranch=R(application=C("calibrated-equivalent-branch"),
            calibration=G(V("nasalFit"),"/state"),protocolRevision=G(branch,"/protocolRevision"),canonicalAnatomy=C(False),
            interiorLoss=C("passive-lossless-equivalent-prior"))))))
    application=L([("branch",G(V("nasalFit"),"/branch",C(None)))],T(law_bound,
        T(source_clock,L([("rows",coordinates)],T(Q("eq",Len(Filter(V("rows"),Q("eq",G(V("item"),"/gesture"),C(None)))),C(0)),
            sound,coverage("oral-only-outside-heldout-nasal-gesture-or-register-scope"))),
            coverage("oral-only-no-compatible-articulatory-trajectory")),coverage("oral-only-no-qualified-independent-nasal-fit")))
    define("apply",["base","performance","nasalFit"],application)
    return names,invoke("apply",base_state,I("/performance"),V("nasalFit"))
