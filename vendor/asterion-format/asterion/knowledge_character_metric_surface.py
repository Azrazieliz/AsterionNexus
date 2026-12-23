"""K01-native measured surfaces from the shared E03 original-depth solver."""
from copy import deepcopy
from math import hypot

from .knowledge_providers import (At, Both, C, Call, Concat, Entries, Filter, G, I, L, Len, List, Map, Merge, Obj, Program, Q, R, Range, Require, T, V, Z,
    fail, finite, ordinary_contract)
from .owned.geometry_poisson_native import poisson_policy
from .owned.production_native import native_invocation, resource_functions, scoped_request
from .owned.resolver_native import const, get


RESULT_SCHEMA="asterion.character-measured-metric-surface/1"
METRIC_READY="supported-inferred-metric-surface"
METRIC_OBSERVED_PATCH="independently-observed-open-metric-surface"


def metric_candidate_available(candidate):
    return Q("in",G(candidate,"/state"),C([METRIC_READY,METRIC_OBSERVED_PATCH]))
HIDDEN_UNRESOLVED="unresolved-original-hidden-metric-surface"


def metric_candidate_digest(scope,representation,diagnostics):
    return {"op":"digest","domain":"K01-retained-measured-metric-surface/v1",
        "value":R(scope=scope,representation=representation,diagnostics=diagnostics)}


def metric_rig_geometry_digest(scope,representation):
    return {"op":"digest","domain":"K01-measured-body-bind-geometry/v1",
        "value":R(frame=G(scope,"/frame"),units=G(representation,"/units"),
            components=List(R(id=G(scope,"/component"),vertices=G(representation,"/vertices"),
                triangles=G(representation,"/triangles"))))}


def metric_originals(candidate, role):
    reports=G(candidate,"/diagnostics/sources")
    if role=="heldout":
        reports=Concat(reports,G(candidate,"/diagnostics/hiddenCompletion/selectionCaptures",C([])))
    mark=V("calibrationMark")
    return Map(Filter(reports,Q("eq",G(V("item"),"/partition"),C(role))),
        R(sourceGroup=G(V("item"),"/sourceGroup"),sha256=G(V("item"),"/sha256"),
            capture=G(V("item"),"/independentCaptureScope"),
            calibrationSources=Map(G(V("item"),"/calibrationRegistration/actualCalibrationWorldLandmarks",C([])),
                R(evidenceRoot=G(mark,"/evidenceRoot"),sourceMediaSha256=G(mark,"/worldOriginalSha256"),
                    sourceWork=G(mark,"/worldSourceWork",C(None)),captureLineage=G(mark,"/worldCaptureLineage",C([]))),
                "calibrationMark")))


def install_retained_metric_surfaces(assembly, retained, prepared, authorized):
    if retained is None:
        return
    if not isinstance(retained,dict) or not retained or not set(retained)<=set(prepared):
        fail("invalid_character_metric_surface","Choose exact retained candidates only from signed registered metric scopes")
    readers={}
    for key,grant in retained.items():
        if not isinstance(grant,dict) or grant.get("schema")!="asterion.character-retained-metric-surface/1":
            fail("invalid_character_metric_surface","Retain an exact signed metric surface candidate")
        location=grant.get("candidate")
        root=grant.get("evidenceRoot")
        digest=grant.get("candidateDigest")
        required=("namespace","revision","object")
        optional=("lease","lease_epoch","generation","selector","binding")
        if (not isinstance(root,str) or root not in authorized
                or not isinstance(digest,str) or len(digest)!=64 or any(c not in "0123456789abcdef" for c in digest)
                or not isinstance(location,dict) or any(not isinstance(location.get(k),str) or not location[k] for k in required)
                or location["revision"]=="self" or not location["object"].startswith(location["namespace"]+":")):
            fail("invalid_character_metric_surface","Retained metric surface requires an authorized immutable candidate and exact content digest")
        open_patch=prepared[key]["request"]["components"][0].get("mode")=="open-depth-patch"
        readers[key]={"handle":{k:location[k] for k in required+optional if location.get(k) is not None},
            "scope":prepared[key]["scope"],"evidenceRoot":root,"digest":digest,"open":open_patch}

    candidate=V("candidate")
    witness=G(candidate,"/diagnostics/openDepthEvidence",C(None))
    query={"op":"native.query","request":scoped_request(V("handle"),operation=const("get"),kind=const("objects"),
        id=get(V("handle"),"/object"),pointer=const("/payload"))}
    for open_patch, operation, status, retained_status in (
            (False,"read-metric-solid",METRIC_READY,"retained-supported-metric-surface"),
            (True,"read-metric-observed-surface",METRIC_OBSERVED_PATCH,"retained-independently-observed-open-metric-surface")):
        selected={key:grant for key,grant in readers.items() if grant["open"]==open_patch}
        if not selected:
            continue
        scope=G(V("grant"),"/scope")
        original=G(candidate,"/representation")
        observed=Both(Q("eq",G(candidate,"/diagnostics/unobservedGeometryState"),C("not-constructed")),
            Q("eq",G(candidate,"/diagnostics/wholeCharacterCoverageCertified"),C(False)),
            Q("eq",G(original,"/topology/closedVertexLinkTopology"),C(False)),
            Q("gt",G(original,"/topology/boundaryLoops"),C(0)),
            Q("eq",G(original,"/reconstructionEvidence/schema"),C("asterion.open-depth-sheet-kept-observations/1")),
            Q("eq",G(witness,"/schema"),C("asterion.open-depth-export-evidence/1")),
            Q("eq",Map(G(witness,"/components"),G(V("item"),"/component")),List(G(scope,"/component"))))
        port=Program(L([
            ("grant",At(C(selected),I("/request/scope"))),("handle",G(V("grant"),"/handle")),("query",query),
            ("candidate",G(At(Require(Both(G(V("query"),"/complete"),Q("eq",Len(G(V("query"),"/records")),C(1))),
                G(V("query"),"/records"),"exact-authorized-retained-metric-candidate"),C(0)),"/value")),
            ("representation",Require(Both(Q("eq",G(candidate,"/schema"),C(RESULT_SCHEMA)),
                Q("eq",G(candidate,"/state"),C(status)),
                Q("eq",G(candidate,"/canonicalMutation"),C(False)),
                Q("eq",G(candidate,"/scope"),scope),
                Q("eq",G(candidate,"/candidateDigest"),G(V("grant"),"/digest")),
                Q("eq",metric_candidate_digest(scope,original,G(candidate,"/diagnostics")),G(V("grant"),"/digest")),
                observed if open_patch else C(True)),
                original,"original-retained-metric-surface-scope-and-bytes")),
        ],R(state=C(retained_status),scope=scope,representation=V("representation"),
            receiverTrainingRequired=C(False),canonicalMutation=C(False),
            constructiveEvidence=metric_originals(candidate,"fit"),validationEvidence=metric_originals(candidate,"heldout"),
            rigBindingGeometryDigest=metric_rig_geometry_digest(scope,V("representation")),
            source=R(namespace=G(V("handle"),"/namespace"),revision=G(V("handle"),"/revision"),object=G(V("handle"),"/object"),
                candidateDigest=G(V("grant"),"/digest"),evidenceRoot=G(V("grant"),"/evidenceRoot")),
            **({"originalOpenDepthEvidence":witness,
                "targetEdgeLengthMetres":G(candidate,"/diagnostics/frozenSurfacePreparationTargetEdgeMetres")} if open_patch else {}))))
        fields=["state","scope","representation","source","constructiveEvidence","validationEvidence",
            "rigBindingGeometryDigest","receiverTrainingRequired","canonicalMutation"]
        if open_patch:
            fields+=["originalOpenDepthEvidence","targetEdgeLengthMetres"]
        assembly.program("character.surface."+operation,port,ordinary_contract("character","surface-"+operation,["request"],fields))
        if not open_patch:
            install_retained_metric_shell_reader(assembly)


def install_retained_metric_shell_reader(assembly):
    """Reuse a measured disconnected solid from exact retained data, never refit it."""
    op=assembly.operation("character.surface.read-metric-solid")
    parent=V("parent")
    representation=G(parent,"/representation")
    wanted=I("/request/shellBindingDigest")
    shell=V("shell")
    native=Program(L([
        ("parent",G(native_invocation(assembly.namespace,op,R(request=R(scope=I("/request/scope")))),"/result")),
        ("matches",Filter(G(representation,"/reconstructionEvidence/separateMeasuredShells",C([])),
            Q("eq",G(V("item"),"/shellBindingDigest"),wanted))),
        ("shell",At(Require(Q("eq",Len(V("matches")),C(1)),V("matches"),
            "one-exact-retained-independently-measured-solid-shell"),C(0))),
        ("bound",Require(Both(Q("eq",G(shell,"/canonicalMutation"),C(False)),
            Q("eq",G(shell,"/independentlyCheckedDisjoint"),C(True))),C(True),
            "signed-original-supported-disjoint-shell")),
    ],R(state=C("retained-independently-measured-disjoint-solid"),scope=G(parent,"/scope"),
        geometry=R(frame=G(representation,"/frame"),units=G(representation,"/units"),
            vertices=Map(G(shell,"/vertexIndices"),At(G(representation,"/vertices"),V("item"))),
            triangles=G(shell,"/localTriangles"),
            normals=Map(G(shell,"/vertexIndices"),At(G(representation,"/normals"),V("item"))),
            originalSurfaceFaceIndices=G(shell,"/faceIndices")),
        source=G(parent,"/source"),originalPartitions=G(shell,"/originalPartitions"),
        shellBindingDigest=G(shell,"/shellBindingDigest"),
        receiverTrainingRequired=C(False),canonicalMutation=C(False))))
    assembly.program("character.surface.read-metric-shell",native,
        ordinary_contract("character","surface-read-metric-shell",["request"],
            ["state","scope","geometry","source","originalPartitions","shellBindingDigest",
                "receiverTrainingRequired","canonicalMutation"]),
        dependencies=[{"table":"mechanisms","id":op}])


def metric_pins_rebound(expression, aliases):
    if isinstance(expression,list):
        return [metric_pins_rebound(value,aliases) for value in expression]
    if isinstance(expression,dict):
        return {key:aliases.get(value,value) if key=="name" and isinstance(value,str) and expression.get("op")=="call"
                else metric_pins_rebound(value,aliases) for key,value in expression.items()}
    return expression


def install_metric_rig(assembly, scopes, prepared, retained, authorized):
    entries={key:scope["rig"] for key,scope in scopes.items() if scope.get("rig") is not None}
    if not entries:
        return
    from .knowledge_character_body_rig import body_rig_functions, prepare_body_rig
    if not isinstance(retained,dict) or not set(entries)<=set(retained):
        fail("invalid_character_metric_surface","Rig acquisition must bind an exact retained metric candidate")
    functions={}
    dependencies=[]
    result=C(None)

    for index,(key,raw) in enumerate(entries.items()):
        enrolled=prepared[key]["scope"]
        rest=enrolled["registeredPose"]
        config=enrolled.get("registeredConfigurationSha256")
        if (len(rest)!=64 or any(c not in "0123456789abcdef" for c in rest)
                or config is None or isinstance(raw,dict) and "measuredAttachmentRegion" in raw):
            fail("invalid_character_metric_surface","Metric rigging needs the actual exact rest pose and full enrolled bare configuration")
        membership={"registeredPoseSha256":rest,"characterForm":enrolled["canonicalForm"],"bareConfigurationSha256":config}
        already_used=metric_enrollment_occupied(prepared[key])
        policy,sources=prepare_body_rig(raw,membership,authorized,already_used)
        original=body_rig_functions(policy,sources)
        aliases={name:f"metric.rig.{index}.{name.rsplit('.',1)[-1]}" for name in original}
        for name,fn in original.items():
            functions[aliases[name]]=metric_pins_rebound(fn,aliases)
        open_patch=prepared[key]["request"]["components"][0].get("mode")=="open-depth-patch"
        read_op=assembly.operation("character.surface.read-metric-observed-surface" if open_patch
            else "character.surface.read-metric-solid")
        if read_op not in dependencies:
            dependencies.append(read_op)
        result=T(Q("eq",V("selected"),C(key)),
            L([("candidate",G(native_invocation(assembly.namespace,read_op,
                R(request=R(scope=V("selected")))),"/result")),
               ("poseRequest",R(frame=G(V("candidate"),"/scope/frame"))),
               ("rigBank",Require(Q("eq",G(V("candidate"),"/rigBindingGeometryDigest"),C(policy["bindingGeometryDigest"])),
                    Call(aliases["hull.body-rig.all"],V("poseRequest")),
                    "actual-retained-K01-geometry-before-independent-rig-inputs"))],
              {"op":"geometry.bind-character-metric-rig","candidate":V("candidate"),
               "request":R(frame=G(V("poseRequest"),"/frame"),bodyRigBinding=V("rigBank")),"policy":C(policy)}),
            result)
    body=L([("selected",Require(Q("in",I("/request/scope"),C(list(entries))),I("/request/scope"),
        "actual-enrolled-metric-rig-scope"))],result)
    assembly.program("character.surface.bind-metric-rig",Program(body,functions),
        ordinary_contract("character","surface-bind-metric-rig",["request"],
            ["state","nativeRiggedBody","scope","geometrySource","geometryMutated","canonicalMutation","measuredPoseLibrary"],
            nullable=["nativeRiggedBody","measuredPoseLibrary"]),
        dependencies=[{"table":"mechanisms","id":op} for op in dependencies])


def install_metric_appearance(assembly, scopes, prepared, retained, authorized, limits):
    """Fit actual independent measured color to an ordinary retained K01 body."""
    entries={key:row["appearance"] for key,row in scopes.items() if row.get("appearance") is not None}
    if not entries:
        return
    if not isinstance(retained,dict) or not set(entries)<=set(retained):
        fail("invalid_character_metric_surface","Independent appearance must bind an exact retained body surface")
    from .knowledge_character_body_appearance import body_appearance_functions,prepare_direct_body_appearance
    from .knowledge_character_body_rig import body_rig_functions,prepare_body_rig
    functions=resource_functions();dependencies=[];result=C(None)
    def mount(prefix,rows):
        aliases={name:prefix+name for name in rows}
        for name,fn in rows.items():
            functions[aliases[name]]=metric_pins_rebound(fn,aliases)
        return aliases

    for index,(key,raw) in enumerate(entries.items()):
        scope=prepared[key]["scope"]
        config=scope.get("registeredConfigurationSha256")
        rest=scope["registeredPose"]
        if (config is None or len(rest)!=64 or any(ch not in "0123456789abcdef" for ch in rest)
                or not isinstance(raw,dict) or raw.get("schema")!="asterion.character-direct-measured-bare-body-appearance-policy/1"
                or not 0<finite(raw.get("minimumDepth"))):
            fail("invalid_character_metric_surface","Independent RGB-D fitting needs an exact registered bare rest body and calibrated originals")
        membership={"characterForm":scope["canonicalForm"],"component":scope["component"],
            "registeredPoseSha256":rest,"bareConfigurationSha256":config}
        occupied=metric_enrollment_occupied(prepared[key])
        rig_call=C(None)
        if scopes[key].get("rig") is not None:
            rig,sources=prepare_body_rig(scopes[key]["rig"],membership,authorized,occupied)
            for pin in [sources["rig"],*sources["poses"]]:
                occupied.update((pin["evidenceRoot"],pin["sourceMediaSha256"],
                    tuple(pin["handle"][k] for k in ("namespace","revision","object"))))
            names=mount(f"metric.appearance.{index}.rig.",body_rig_functions(rig,sources))
            rig_call=Call(names["hull.body-rig.all"],V("lookupScope"))
        material,captures=prepare_direct_body_appearance(raw,membership,authorized,occupied)
        names=mount(f"metric.appearance.{index}.",body_appearance_functions(material,captures))
        read_op=assembly.operation("character.surface.read-metric-observed-surface"
            if prepared[key]["request"]["components"][0].get("mode")=="open-depth-patch" else "character.surface.read-metric-solid")
        if read_op not in dependencies:
            dependencies.append(read_op)
        result=T(Q("eq",V("selected"),C(key)),L([
            ("surface",G(native_invocation(assembly.namespace,read_op,R(request=R(scope=V("selected")))),"/result")),
            ("lookupScope",R(frame=G(V("surface"),"/scope/frame"),component=G(V("surface"),"/scope/component"))),
            ("rigSources",rig_call),
            ("actualRGBD",Call(names["hull.body-appearance.all"],V("lookupScope"))),
        ],{"op":"geometry.measure-character-metric-appearance",
            "candidate":V("surface"),
            "request":Merge(V("lookupScope"),R(bodyAppearanceBinding=V("actualRGBD"),disjointFromRigCaptures=V("rigSources"))),
            "policy":C({"schema":"asterion.creator-direct-character-metric-material/1",
                "maximumSourceVertices":limits["maximumVertices"],"maximumSourceFaces":limits["maximumFaces"],
                "minimumDepth":finite(raw["minimumDepth"]),"retainedAppearance":material})}),result)
    body=L([("selected",Require(Q("in",I("/request/scope"),C(list(entries))),I("/request/scope"),
        "actual-enrolled-metric-appearance-scope"))],result)
    assembly.program("character.surface.measure-retained-metric-diffuse",Program(body,functions),
        ordinary_contract("character","surface-measure-retained-metric-diffuse",["request"],
            ["schema","scope","geometrySource","bindingGeometryDigest","material","requiresSeparateAcceptance","canonicalMutation"]),
        dependencies=[{"table":"mechanisms","id":op} for op in dependencies])


def install_matched_metric_body(assembly, source, prepared, authorized):
    specs=source.get("matched")
    if specs is None:
        return
    if not isinstance(specs,dict) or not specs or not set(specs)<=set(prepared):
        fail("invalid_character_metric_surface","Metric render bindings must match enrolled Character scopes")
    fault="invalid_character_metric_surface"

    def pin(row):
        if not isinstance(row,dict) or row.get("schema")!="asterion.character-retained-metric-result/1":
            fail(fault,"Retain actual independently enrolled metric rig and material results")
        source=row.get("candidate")
        root=row.get("evidenceRoot")
        digest=row.get("candidateDigest")
        required=("namespace","revision","object")
        optional=("lease","lease_epoch","generation","selector","binding")
        if (not isinstance(source,dict) or any(not isinstance(source.get(k),str) or not source[k] for k in required)
                or source["revision"]=="self" or not source["object"].startswith(source["namespace"]+":")
                or not isinstance(root,str) or root not in authorized
                or not isinstance(digest,str) or len(digest)!=64 or any(c not in "0123456789abcdef" for c in digest)):
            fail(fault,"Require exact immutable authorized metric binding results and content digest")
        return {"handle":{k:source[k] for k in required+optional if source.get(k) is not None},
            "evidenceRoot":root,"digest":digest}

    combination={}
    retained={}
    for key,config in specs.items():
        open_patch=prepared[key]["request"]["components"][0].get("mode")=="open-depth-patch"
        if (not isinstance(config,dict) or "rig" not in config or set(config)-{"rig","appearance","scene"}
                or config.get("appearance") is None and not open_patch):
            fail(fault,"Choose independent measured rig and appearance; only an observed open rig may use diagnostic appearance")
        rig=pin(config["rig"])
        color=pin(config["appearance"]) if config.get("appearance") is not None else None
        if color is not None and (rig["handle"]==color["handle"] or rig["evidenceRoot"]==color["evidenceRoot"]):
            fail(fault,"A renderer binding needs distinct rig and independently observed appearance results")
        scope=prepared[key]["scope"]
        combination[key]={"rig":rig,"appearance":color,"scope":scope,"open":open_patch}
        if config.get("scene") is not None:
            retained[key]={**pin(config["scene"]),"scope":scope,"open":open_patch}

    handle=V("handle")
    query={"op":"native.query","request":scoped_request(handle,operation=const("get"),kind=const("objects"),
        id=get(handle,"/object"),pointer=const("/payload"))}
    def read_result(domain):
        return L([
            ("handle",G(V("pin"),"/handle")),("query",query),
            ("value",G(At(Require(Both(G(V("query"),"/complete"),Q("eq",Len(G(V("query"),"/records")),C(1))),
                G(V("query"),"/records"),"exactly-one-admitted-metric-result"),C(0)),"/value")),
        ],Require(Both(Q("eq",G(V("value"),"/scope"),V("scope")),
            Q("eq",{"op":"digest","domain":domain,"value":V("value")},G(V("pin"),"/digest"))),
            V("value"),"exact-authorized-metric-binding-result-and-scope"))
    # Digest domains are literal opcode authority, not supplied by callers.
    domains={"rig":"K01-retained-metric-rig/v1","appearance":"K01-retained-metric-appearance/v1",
        "scene":"K01-retained-metric-rig-diffuse/v1"}
    functions={"metric.match.read."+role:{"parameters":["pin","scope"],"body":read_result(domain)}
        for role,domain in domains.items()}

    body=L([
        ("enrolled",At(C(combination),I("/request/scope"))),
        ("scope",G(V("enrolled"),"/scope")),
        ("rigInput",Call("metric.match.read.rig",G(V("enrolled"),"/rig"),V("scope"))),
        ("rig",Require(Q("eq",G(V("enrolled"),"/open"),Q("eq",G(V("rigInput"),"/bodySurface"),
                C("retained-independently-verified-open-metric-surface"))),V("rigInput"),"rig matches its enrolled open or closed scope")),
        ("color",T(Q("eq",G(V("enrolled"),"/appearance"),C(None)),C(None),
            Call("metric.match.read.appearance",G(V("enrolled"),"/appearance"),V("scope")))),
        ("candidate",{"op":"geometry.combine-character-metric-body","rig":V("rig"),"appearance":V("color")}),
    ],V("candidate"))
    assembly.program("character.surface.combine-metric-rig-appearance",Program(body,functions),
        ordinary_contract("character","surface-combine-metric-rig-appearance",["request"],
            ["state","scope","nativeRiggedAppearanceBody","bindingGeometryDigest","actualRigCatalogDigest","canonicalMutation"]))

    if not retained:
        return
    from .owned.character_reconstruction_native import (METRIC_SCENE_OBSERVED_RIG_STATE, METRIC_SCENE_RECORD_SCHEMA,
        METRIC_SCENE_SCHEMA, METRIC_SCENE_STATE)
    candidate=V("candidate")
    mesh=G(candidate,"/nativeRiggedAppearanceBody")
    open_patch=G(V("enrolled"),"/open")
    diagnostic=Q("eq",G(candidate,"/state"),C(METRIC_SCENE_OBSERVED_RIG_STATE))
    def reopen(selected_scope):
        return L([
            ("enrolled",At(C(retained),selected_scope)),
            ("handle",G(V("enrolled"),"/handle")),
            ("candidate",Call("metric.match.read.scene",V("enrolled"),G(V("enrolled"),"/scope"))),
            ("body",Require(Both(Q("eq",G(candidate,"/schema"),C(METRIC_SCENE_RECORD_SCHEMA)),
                Q("in",G(candidate,"/state"),C([METRIC_SCENE_STATE,METRIC_SCENE_OBSERVED_RIG_STATE])),
                Q("eq",G(candidate,"/canonicalMutation"),C(False)),
                Q("eq",G(candidate,"/observedOpenSurfaceOnly",C(False)),open_patch),
                Q("eq",G(mesh,"/units"),C("m")),Q("eq",G(mesh,"/space"),C("rig-bind-world")),
                Q("eq",G(mesh,"/matrixConvention"),C("row-major")),
                T(open_patch,Both(Q("eq",G(mesh,"/retainedGeometryCoverage/observedOpenPatchOnly"),C(True)),
                    Q("eq",G(mesh,"/retainedGeometryCoverage/wholeCharacterCoverageCertified"),C(False)),
                    Q("eq",G(mesh,"/originalOpenDepthEvidence/schema"),C("asterion.open-depth-export-evidence/1"))),C(True)),
                T(diagnostic,Both(open_patch,Q("eq",G(candidate,"/supportedNativeFaces"),C(0)),
                    Q("gt",G(candidate,"/unresolvedNativeFaces"),C(0))),Q("gt",G(candidate,"/supportedNativeFaces"),C(0))),
                Q("ge",G(candidate,"/unresolvedNativeFaces"),C(0)),
                T(Q("gt",G(candidate,"/unresolvedNativeFaces"),C(0)),
                    Q("eq",G(candidate,"/unknownAppearanceUsesNeutralDiagnosticOnly"),C(True)),C(True))),
                mesh,"actual-reusable-measured-metric-rigged-scene")),
        ],R(state=T(open_patch,G(candidate,"/state"),C("retained-native-rig-and-diffuse-body")),
            nativeMesh=V("body"),
            bindingGeometryDigest=G(candidate,"/bindingGeometryDigest"),rigCatalogDigest=G(candidate,"/actualRigCatalogDigest"),
            supportedNativeFaces=G(candidate,"/supportedNativeFaces"),unresolvedNativeFaces=G(candidate,"/unresolvedNativeFaces"),
            spatialSceneSource=R(schema=C(METRIC_SCENE_SCHEMA),handle=V("handle"),
                candidateDigest=G(V("enrolled"),"/digest"),bindingGeometryDigest=G(candidate,"/bindingGeometryDigest"),
                rigCatalogDigest=G(candidate,"/actualRigCatalogDigest"),observedOpenSurfaceRig=open_patch,
                wholeCharacterCoverageCertified=C(False)),
            source=R(namespace=G(V("handle"),"/namespace"),revision=G(V("handle"),"/revision"),object=G(V("handle"),"/object"),
                evidenceRoot=G(V("enrolled"),"/evidenceRoot"),candidateDigest=G(V("enrolled"),"/digest")),
            receiverTrainingRequired=C(False),canonicalMutation=C(False)))
    from .owned.character_scene_cooperation import character_scene_contract
    legacy=ordinary_contract("character","surface-read-matched-rig-appearance",["request"],
        ["state","nativeMesh","bindingGeometryDigest","rigCatalogDigest","supportedNativeFaces",
         "unresolvedNativeFaces","spatialSceneSource","source","receiverTrainingRequired","canonicalMutation"])
    assembly.program("character.surface.read-metric-rig-appearance",Program(reopen(I("/request/scope")),functions),legacy)
    # A visual clip selects a signed metric source variant. Every cohort gets
    # a distinct operation with an exact owner-side scope; no arbitrary first
    # match or caller-provided geometry can choose it.
    for index,key in enumerate(sorted(retained),1):
        variant="character.surface.measured-rig-variant-"+str(index)
        assembly.program(variant,Program(reopen(C(key)),functions),character_scene_contract())


def prepare_metric_hidden_completions(raw, originals, origin, size, maximum_label_bytes):
    """Use only enrolled originals to rank bounded alternative hidden surface shapes."""
    if raw is None:
        return None
    fault="invalid_character_hidden_metric_surface"
    scalar_keys={"schema","centreMetres","wallDirection","fullOffsetRadiusMetres",
        "fixedRimRadiusMetres","offsetsMetres","selectionOriginalRoots"}
    vector_keys={"schema","supports","alternatives","maximumDisplacementMetres","selectionOriginalRoots"}
    harmonic_keys={"schema","centreMetres","fullOffsetRadiusMetres","fixedRimRadiusMetres",
        "maximumDisplacementMetres","maximumIterations","selectionOriginalRoots"}
    curvature_keys={"schema","centreMetres","fullOffsetRadiusMetres","fixedRimRadiusMetres",
        "maximumDisplacementMetres","minimumFitSamples","maximumFitSamples","maximumFitResidualMetres",
        "minimumNormalCosine","minimumPivotRatio","selectionOriginalRoots"}
    topology_keys={"schema","baseBindingGeometryDigest","replaceFaces","alternatives","selectionOriginalRoots"}
    channel_schema="asterion.character-hidden-metric-channel-families/1"
    channel_keys={"schema","baseBindingGeometryDigest","replaceFaces","selectionOriginalRoots",
        "insetFraction","maximumConnectorChordMetres"}
    if not isinstance(raw,dict):
        fail(fault,"Enroll an exact K01 hidden family; a design choice cannot recover an existing identity")
    schemas={"asterion.character-hidden-metric-displacement-families/1":vector_keys,channel_schema:channel_keys,
        "asterion.character-hidden-metric-harmonic-families/1":harmonic_keys,
        "asterion.character-hidden-metric-measured-curvature-families/1":curvature_keys,
        "asterion.character-hidden-metric-topology-families/1":topology_keys,
        "asterion.character-hidden-metric-cavity-families/1":topology_keys,
        "asterion.character-hidden-metric-laminar-families/1":topology_keys,
        "asterion.character-hidden-metric-completions/1":scalar_keys}
    schema=raw.get("schema")
    if not isinstance(schema,str) or set(raw)!=schemas.get(schema):
        fail(fault,"Enroll an exact K01 hidden family; a design choice cannot recover an existing identity")

    def scalar(value):
        if type(value) not in (int,float):
            fail(fault,"Hidden metric coordinates must be finite scalar measurements")
        try:
            return finite(float(value))
        except OverflowError:
            fail(fault,"Hidden metric coordinates exceed the representable native domain")

    def vector(value):
        if not isinstance(value,list) or len(value)!=3:
            fail(fault,"Use exactly three registered metric axes for hidden geometry")
        return [scalar(v) for v in value]

    def support(row):
        center=vector(row["centreMetres"])
        inner=scalar(row["fullOffsetRadiusMetres"])
        rim=scalar(row["fixedRimRadiusMetres"])
        if not all(0.<(c-o)/size<1. for c,o in zip(center,origin)) or not 0.<inner<rim:
            fail(fault,"Hidden hypotheses need a finite registered interior center and exact fixed rim")
        return {"centreMetres":center,"fullOffsetRadiusMetres":inner,"fixedRimRadiusMetres":rim}

    selection=raw["selectionOriginalRoots"]
    heldout={row["evidenceRoot"]:index for index,row in enumerate(originals) if row["role"]=="heldout"}
    if (not isinstance(selection,list) or any(not isinstance(root,str) or root not in heldout for root in selection)
            or len(set(selection))!=len(selection) or len(selection)>=len(heldout)):
        fail(fault,"Hidden selection requires distinct enrolled held-out originals and must leave an independent base held-out original")
    depth_indices=[heldout[root] for root in selection]
    topology_schemas={
        "asterion.character-hidden-metric-topology-families/1":"asterion.hidden-solid-topology-families/1",
        "asterion.character-hidden-metric-cavity-families/1":"asterion.hidden-solid-cavity-families/1",
        "asterion.character-hidden-metric-laminar-families/1":"asterion.hidden-solid-laminar-families/1"}
    if schema in topology_schemas or schema==channel_schema:
        nested=schema in ("asterion.character-hidden-metric-cavity-families/1",
            "asterion.character-hidden-metric-laminar-families/1")
        if nested and depth_indices and len(depth_indices)<2:
            fail(fault,"Nested material comparison requires at least two separately enrolled selecting originals")
        pin=raw["baseBindingGeometryDigest"]
        indices=raw["replaceFaces"]
        def index(value):
            return type(value) is int and 0<=value<2**63
        def identifier(value):
            return isinstance(value,str) and 0<len(value.encode("utf-8"))<=maximum_label_bytes
        if (not isinstance(pin,str) or len(pin)!=64 or any(c not in "0123456789abcdef" for c in pin)
                or not isinstance(indices,list) or not indices or any(not index(i) for i in indices)
                or len(set(indices))!=len(indices)):
            fail(fault,"An exact signed baseline and distinct hidden face scope are mandatory")
        if schema==channel_schema:
            inset=scalar(raw["insetFraction"])
            chord=scalar(raw["maximumConnectorChordMetres"])
            if not 0.<inset<1. or not 0.<chord:
                fail(fault,"Generated hidden channel needs a finite inset scope and metric connector bound")
            return {"schema":"asterion.hidden-solid-channel-families/1","baseBindingGeometryDigest":pin,
                "replaceFaces":indices[:],"insetFraction":inset,"maximumConnectorChordMetres":chord,
                "selectionDepthSources":depth_indices}
        rows=raw["alternatives"]
        if not isinstance(rows,list) or len(rows)<2:
            fail(fault,"Genuinely competing topologies are mandatory")
        alternatives=[]
        seen=set()
        for row in rows:
            if (not isinstance(row,dict) or set(row)!={"id","newVerticesMetres","triangles"} or not identifier(row["id"])
                    or row["id"] in seen or not isinstance(row["newVerticesMetres"],list)
                    or not isinstance(row["triangles"],list) or not row["triangles"]
                    or any(not isinstance(f,list) or len(f)!=3 or any(not index(i) for i in f)
                        or len(set(f))!=3 for f in row["triangles"])):
                fail(fault,"Each topology must identify a distinct exact editable patch with actual vertex incidence")
            points=[vector(p) for p in row["newVerticesMetres"]]
            if any(not all(0.<=(v-o)/size<=1. for v,o in zip(p,origin)) for p in points):
                fail(fault,"Alternate topology vertices must stay in the registered reconstruction domain")
            seen.add(row["id"])
            alternatives.append({"id":row["id"],"newVerticesMetres":points,"triangles":deepcopy(row["triangles"])})
        return {"schema":topology_schemas[schema],"baseBindingGeometryDigest":pin,
            "replaceFaces":indices[:],"alternatives":alternatives,"selectionDepthSources":depth_indices}
    if schema=="asterion.character-hidden-metric-measured-curvature-families/1":
        scope=support(raw)
        radius=scope["fixedRimRadiusMetres"]
        maximum=scalar(raw["maximumDisplacementMetres"])
        residual=scalar(raw["maximumFitResidualMetres"])
        cosine=scalar(raw["minimumNormalCosine"])
        pivot=scalar(raw["minimumPivotRatio"])
        low,high=raw["minimumFitSamples"],raw["maximumFitSamples"]
        if (not depth_indices or not 0<maximum<=radius<=size or not 0<residual<=radius
                or not 0<cosine<1 or not 0<pivot<.1 or type(low) is not int or type(high) is not int
                or not 6<=low<=high<=32_768):
            fail(fault,"Measured hidden curvature needs a calibrated bounded fit and disjoint independent selecting originals")
        return {"schema":"asterion.hidden-solid-measured-curvature-families/1",**scope,
            "maximumDisplacementMetres":maximum,"minimumFitSamples":low,"maximumFitSamples":high,
            "maximumFitResidualMetres":residual,"minimumNormalCosine":cosine,"minimumPivotRatio":pivot,
            "selectionDepthSources":depth_indices}
    if schema=="asterion.character-hidden-metric-harmonic-families/1":
        maximum=scalar(raw["maximumDisplacementMetres"])
        iterations=raw["maximumIterations"]
        if not 0.<maximum or type(iterations) is not int or not 1<=iterations<2**63:
            fail(fault,"Generated hidden continuation needs a physical displacement grant and bounded work")
        return {"schema":"asterion.hidden-solid-harmonic-families/1",**support(raw),
            "maximumDisplacementMetres":maximum,"maximumIterations":iterations,"selectionDepthSources":depth_indices}
    if schema=="asterion.character-hidden-metric-displacement-families/1":
        rows,variants=raw["supports"],raw["alternatives"]
        maximum=scalar(raw["maximumDisplacementMetres"])
        if (not 0.<maximum or not isinstance(rows,list) or not rows or not isinstance(variants,list) or len(variants)<2):
            fail(fault,"Enroll bounded regional supports and physically distinct local displacement alternatives")
        supports=[]
        seen=set()
        for row in rows:
            if not isinstance(row,dict) or set(row)!={"centreMetres","fullOffsetRadiusMetres","fixedRimRadiusMetres"}:
                fail(fault,"Each hidden region needs exact independent finite support")
            actual=support(row)
            pin=(tuple(actual["centreMetres"]),actual["fullOffsetRadiusMetres"],actual["fixedRimRadiusMetres"])
            if pin in seen:
                fail(fault,"Do not count the same hidden region twice")
            seen.add(pin)
            supports.append(actual)
        alternatives=[]
        ids=set()
        geometries=set()
        for row in variants:
            if (not isinstance(row,dict) or set(row)!={"id","vectorsMetres"} or not isinstance(row["id"],str)
                    or not 0<len(row["id"].encode("utf-8"))<=maximum_label_bytes or row["id"] in ids
                    or not isinstance(row["vectorsMetres"],list) or len(row["vectorsMetres"])!=len(supports)):
                fail(fault,"Bind a distinct native candidate and an actual metric vector per region")
            vectors=[vector(v) for v in row["vectorsMetres"]]
            pin=tuple(tuple(v) for v in vectors)
            if pin in geometries or any(hypot(*v)>maximum for v in vectors):
                fail(fault,"An alternate hidden shape must have distinct bounded displacements; aliases are not alternatives")
            ids.add(row["id"])
            geometries.add(pin)
            alternatives.append({"id":row["id"],"vectorsMetres":vectors})
        return {"schema":"asterion.hidden-solid-displacement-families/1","supports":supports,
            "alternatives":alternatives,"maximumDisplacementMetres":maximum,"selectionDepthSources":depth_indices}

    direction=vector(raw["wallDirection"])
    axis=hypot(*direction)
    raw_offsets=raw["offsetsMetres"]
    if not isinstance(raw_offsets,list) or len(raw_offsets)<2:
        fail(fault,"Enroll at least two physically distinct hidden alternatives")
    offsets=[scalar(v) for v in raw_offsets]
    if (not 0.<axis<float("inf") or not 1./axis<float("inf")
            or len(set(offsets))!=len(offsets) or any(abs(v)>=size for v in offsets)):
        fail(fault,"Hidden hypotheses need a nonzero axis and bounded distinct offsets")
    return {"schema":"asterion.hidden-solid-completions/1",**support(raw),"wallDirection":direction,
        "offsetsMetres":offsets,"selectionDepthSources":depth_indices}


def prepare_metric_surface(source, identity, form, authorized):
    fault="invalid_character_metric_surface"
    if not isinstance(source,dict) or source.get("schema")!="asterion.character-original-metric-surface/1":
        fail(fault,"Metric surfaces require a signed native original capture enrollment")
    p=poisson_policy(source.get("poissonPolicy"))
    def label(x):
        return isinstance(x,str) and 0<len(x)<=p["maximumLabelBytes"]
    if not label(identity) or not label(form):
        fail(fault,"Enroll captures for the exact Character identity and canonical form")
    scopes=source.get("scopes")
    total_budget=source.get("maximumEncodedBytesPerOperation")
    if (not isinstance(scopes,dict) or not scopes
            or type(total_budget) is not int or not 0<total_budget<=2**63-1):
        fail(fault,"Declare bounded metric construction scopes and aggregate original bytes")
    prepared={}
    largest=0
    for key,spec in scopes.items():
        if (not label(key) or not isinstance(spec,dict) or
                not all(label(spec.get(name)) for name in ("component","surfaceRole","frame","registeredPose"))):
            fail(fault,"Select one registered Character form, pose, component and metric frame")
        assets=spec.get("originals")
        if not isinstance(assets,dict) or not 2<=len(assets)<=p["maximumSources"] or not set(assets)<=set(authorized):
            fail(fault,"Bind distinct, authorized fitting and held-out original roots")
        entries=[]
        seen=set()
        calibration_originals={}
        for root,row in assets.items():
            required=("namespace","revision","object","sha256","encodedBytes","role")
            optional=("lease","lease_epoch","generation","selector","binding")
            if (not isinstance(row,dict) or any(not isinstance(row.get(k),str) or not row[k]
                    for k in ("namespace","revision","object","sha256"))
                    or row["revision"]=="self" or not row["object"].startswith(row["namespace"]+":")
                    or len(row["sha256"])!=64 or any(c not in "0123456789abcdef" for c in row["sha256"])
                    or row["sha256"] in seen or type(row.get("encodedBytes")) is not int
                    or not 0<row["encodedBytes"]<=total_budget or row.get("role") not in ("fit","heldout")):
                fail(fault,"Each original needs a distinct immutable digest, role and authorized exact resource")
            seen.add(row["sha256"])
            largest=max(largest,row["encodedBytes"])
            registration=row.get("frameRegistration")
            if isinstance(registration,dict) and registration.get("schema")=="asterion.depth-rigid-original-feature-registration/1":
                from .owned.geometry_depth_frame_native import validate_feature_frame_registration
                if row["role"]!="fit":
                    fail(fault,"An automatic pose correction may not use a final reconstruction checking original")
                validate_feature_frame_registration(registration,row["sha256"],spec["frame"],authorized,label)
                if registration["matchingPolicy"]["maximumDepthPixels"]>p["maximumDepthPixels"]:
                    fail(fault,"Automatic calibration pixel scope must fit the shared native depth grant")
                for calibration_root, original in registration["worldDepthOriginals"].items():
                    pinned={**deepcopy(original),"evidenceRoot":calibration_root}
                    if calibration_root in assets or calibration_root in calibration_originals and calibration_originals[calibration_root]!=pinned:
                        fail(fault,"Automatic camera-world original must be separately authorized with an unambiguous fit or check role")
                    calibration_originals[calibration_root]=pinned
                    largest=max(largest,pinned["encodedBytes"])
            elif registration is not None:
                from .owned.geometry_depth_frame_native import validate_frame_registration
                validate_frame_registration(registration,row["sha256"],spec["frame"],authorized,label)
            entries.append({**{k:row[k] for k in required+optional if row.get(k) is not None},"evidenceRoot":root,
                            **({"frameRegistration":deepcopy(registration)} if registration is not None else {})})
        if calibration_originals:
            originals=[*entries,*calibration_originals.values()]
            actual_handles={tuple(row[k] for k in ("namespace","revision","object")) for row in originals}
            actual_shas={row["sha256"] for row in originals}
            if len(actual_handles)!=len(originals) or len(actual_shas)!=len(originals):
                fail(fault,"Calibration world rasters cannot also be reconstruction originals or aliases of each other")
        if sum(r["encodedBytes"] for r in [*entries,*calibration_originals.values()])>total_budget or {r["role"] for r in entries}!={"fit","heldout"}:
            fail(fault,"Both independent roles must fit in the complete original resource admission")
        domain=spec.get("domain")
        if (not isinstance(domain,dict) or not isinstance(domain.get("origin"),list) or len(domain["origin"])!=3
                or any(type(x) not in (int,float) for x in domain["origin"])):
            fail(fault,"Use the original registered metric reconstruction domain")
        origin=[finite(x) for x in domain["origin"]]
        size=finite(domain.get("size"))
        patch=spec.get("observedPatch")
        cell=finite(spec.get("targetCellSize")) if patch is None else None
        edge=finite(spec.get("targetEdgeLength"))
        components=spec.get("connectedComponents")
        genus=spec.get("genusSum")
        if (not 0<size or (patch is None and not 0<cell<size) or edge<=0 or components is not None and
                (type(components) is not int or not 0<components<=p["maximumFaces"]) or
                genus is not None and (type(genus) is not int or not 0<=genus<=p["maximumFaces"])):
            fail(fault,"Bound the metric reconstruction resolution and declared topology")
        component=spec["component"]
        frame=spec["frame"]
        scope={"canonicalIdentity":identity,"canonicalForm":form,"registeredPose":spec["registeredPose"],
               "component":component,"frame":frame}
        configuration=spec.get("registeredConfigurationSha256")
        if configuration is not None:
            if not isinstance(configuration,str) or len(configuration)!=64 or any(ch not in "0123456789abcdef" for ch in configuration):
                fail(fault,"Registered bare configuration must carry its exact signed digest")
            scope["registeredConfigurationSha256"]=configuration
        request={"component":component,"surfaceRole":spec["surfaceRole"],"depthSources":list(range(len(entries))),
            "domain":{"origin":origin,"size":size},"targetEdgeLength":edge,"connectedComponents":components,"genusSum":genus}
        if patch is None:
            if p.get("maximumClosedHeldoutFirstHitSigma") is None:
                fail(fault,"A Character metric solid needs separately observed first-hit depth")
            request["targetCellSize"]=cell
            completion=prepare_metric_hidden_completions(spec.get("hiddenCompletions"),entries,origin,size,p["maximumLabelBytes"])
            if (completion is not None and completion["schema"] in ("asterion.hidden-solid-topology-families/1",
                "asterion.hidden-solid-cavity-families/1","asterion.hidden-solid-laminar-families/1",
                "asterion.hidden-solid-channel-families/1") and (components is not None or genus is not None)):
                fail(fault,"Do not assert a topology before comparing independently evidenced hidden alternatives")
            if (completion is not None and completion["schema"]=="asterion.hidden-solid-measured-curvature-families/1"
                    and completion["maximumFitSamples"]>p["maximumSamples"]):
                fail(fault,"Measured hidden curvature sample window must fit the shared original evidence grant")
            if completion is not None:
                request["hiddenCompletions"]=completion
        else:
            fields={"schema","fittingOriginalRoot","maximumPatchEdgeMetres","maximumHeldoutRayErrorSigma"}
            options={"boundaryLoops","minimumOneSidedTangentSignalSigma","fittingViewFusion","complementaryFittingOriginalRoots","registeredOverlapRefinement",
                "registeredFoldedRefinement"}
            if (not isinstance(patch,dict) or not fields<=set(patch) or set(patch)-fields-options
                    or patch["schema"]!="asterion.character-observed-original-metric-patch/1"
                    or not isinstance(patch["fittingOriginalRoot"],str)
                    or ("boundaryLoops" in patch and (type(patch["boundaryLoops"]) is not int
                        or not 0<patch["boundaryLoops"]<=p["maximumFaces"]))
                    or spec.get("hiddenCompletions") is not None):
                fail(fault,"An observed patch needs signed reconstruction bounds and cannot assert hidden anatomy")
            primary=[i for i,row in enumerate(entries) if row["evidenceRoot"]==patch["fittingOriginalRoot"] and row["role"]=="fit"]
            max_edge=finite(patch["maximumPatchEdgeMetres"]); max_error=finite(patch["maximumHeldoutRayErrorSigma"])
            if len(primary)!=1 or max_edge<=0 or max_error<=0:
                fail(fault,"An observed patch needs a pinned fitting original, calibrated edge reach and independent first-hit bounds")
            request.update(mode="open-depth-patch",topologySource=primary[0],allowTriangularObservedCells=True,
                retainObservedCharacterPatch=True,keepIndependentlyObservedSubset=True,
                connectedComponents=components if components is not None else 1,boundaryLoops=patch.get("boundaryLoops"),
                maximumPatchEdgeMetres=max_edge,maximumHeldoutRayErrorSigma=max_error)
            if "complementaryFittingOriginalRoots" in patch:
                roots=patch["complementaryFittingOriginalRoots"]
                fit={row["evidenceRoot"]:i for i,row in enumerate(entries) if row["role"]=="fit"}
                if (not isinstance(roots,list) or not roots or
                        any(not isinstance(root,str) or root not in fit or root==patch["fittingOriginalRoot"] for root in roots)
                        or len(set(roots))!=len(roots)):
                    fail(fault,"A complementary Character chart must use another distinct enrolled fitting original")
                request["characterObservedChartSources"]=[primary[0],*(fit[root] for root in roots)]
                # Default one connected observed subset per source, not a
                # forced seam between different source apertures.
                request["connectedComponents"]=components
            if "registeredOverlapRefinement" in patch:
                overlap=patch["registeredOverlapRefinement"]
                fields={"schema","gridSpacingMetres","maximumOverlapThicknessMetres","maximumGridNodes"}
                if (not isinstance(overlap,dict) or set(overlap)!=fields
                        or overlap["schema"]!="asterion.character-registered-open-overlap/1"
                        or not 2<=len(request.get("characterObservedChartSources",[]))<=8
                        or "fittingViewFusion" in patch
                        or type(overlap["maximumGridNodes"]) is not int or not 4<=overlap["maximumGridNodes"]<=262_144
                        or not 0<finite(overlap["gridSpacingMetres"])<=.1
                        or not 0<finite(overlap["maximumOverlapThicknessMetres"])<=.05):
                    fail(fault,"Require a distinct measured Character chart bank, independent replay and bounded registered overlap")
                request["registeredCharacterOverlap"]=deepcopy(overlap)
            if "registeredFoldedRefinement" in patch:
                fold=patch["registeredFoldedRefinement"]
                fields={"schema","maximumProofSteps","maximumSourceFaces","maximumCoordinatePresentationErrorMetres"}
                if (not isinstance(fold,dict) or set(fold)!=fields
                        or fold["schema"]!="asterion.character-registered-folded-overlap/1"
                        or not 2<=len(request.get("characterObservedChartSources",[]))<=8
                        or "registeredOverlapRefinement" in patch or "fittingViewFusion" in patch
                        or type(fold["maximumProofSteps"]) is not int or not 1<=fold["maximumProofSteps"]<=16_777_216
                        or type(fold["maximumSourceFaces"]) is not int or not 2<=fold["maximumSourceFaces"]<=4096
                        or not 0<finite(fold["maximumCoordinatePresentationErrorMetres"])<=.001):
                    fail(fault,"Require separate folded originals, a single exact refinement policy and bounded geometric proof work")
                request["registeredCharacterFold"]=deepcopy(fold)
            if "minimumOneSidedTangentSignalSigma" in patch:
                tangent=finite(patch["minimumOneSidedTangentSignalSigma"])
                if tangent<=0:
                    fail(fault,"Measured boundary tangents need a positive original uncertainty signal bound")
                request["oneSidedMeasuredNormals"]={"minimumTangentSignalSigma":tangent}
            if "fittingViewFusion" in patch:
                fusion=patch["fittingViewFusion"]
                required={"maximumReprojectionPixels","maximumDisagreementSigma","minimumAdditionalFittingViews"}
                if (not isinstance(fusion,dict) or not required<=set(fusion)
                        or set(fusion)-required-{"sharedCalibrationSigmaMetres"}
                        or type(fusion["minimumAdditionalFittingViews"]) is not int
                        or not 0<fusion["minimumAdditionalFittingViews"]<sum(row["role"]=="fit" for row in entries)
                        or min(finite(fusion["maximumReprojectionPixels"]),finite(fusion["maximumDisagreementSigma"]))<=0
                        or finite(fusion.get("sharedCalibrationSigmaMetres",0))<0):
                    fail(fault,"Multiview patch fitting needs independent fitting originals and signed registration error bounds")
                request["fitViewFusion"]=deepcopy(fusion)
        prepared[key]={"scope":scope,"originals":entries,"calibrationOriginals":calibration_originals,
            "asset":{"frame":frame,"lengthUnit":"m","joints":[],"materials":[],
                     "components":[{"id":component,"material":None,"weights":[],"joint_indices":[]}],
                     "surfaceConstruction":{"components":[{"component":component,"protectedVertices":[],"featureEdges":[]}]}},
            "request":{"components":[request]}}

    return prepared,p,largest


def metric_evidence_page():
    """Expose first-hit-supported fitted triangles without releasing a guessed body."""
    window=V("window")
    index=V("faceIndex")
    return {"parameters":["result","window","scope","candidateDigest"],"body":L([
        ("provisional",Q("eq",G(V("result"),"/state"),C("provisional-hidden-completion"))),
        ("shape",T(V("provisional"),G(V("result"),"/hiddenCompletionStudies/0/unselectedBaseline"),
            G(V("result"),"/asset/components/0"))),
        ("ownership",T(V("provisional"),G(V("shape"),"/vertexFaceEvidence"),G(V("shape"),"/reconstructionEvidence"))),
        ("state",G(V("ownership"),"/faceState")),
        ("faces",G(V("shape"),"/triangles")),
        ("points",G(V("shape"),"/vertices")),
        ("total",Len(V("faces"))),
        ("start",G(window,"/startFace")),
        ("end",G(window,"/endFaceExclusive")),
        ("requested",Require(Both(Q("eq",V("total"),Len(V("state"))), Q("ge",V("start"),C(0)),
            Q("le",V("start"),V("end")),Q("le",V("end"),V("total"))),
            Range(V("start"),V("end")),"actual-fit-study-face-range")),
        ("measured",Filter(V("requested"),Q("eq",At(V("state"),index),C("measured-first-hit-fit")),"faceIndex")),
        ("rows",Map(V("measured"),R(faceIndex=index,verticesMetres=Map(At(V("faces"),index),At(V("points"),V("vertexIndex")),
            "vertexIndex")),"faceIndex")),
        ("sourceHits",Filter(G(V("ownership"),"/measuredFitFaceCorrespondence/hits"),Both(
            Q("ge",G(V("item"),"/face"),V("start")),Q("lt",G(V("item"),"/face"),V("end"))))),
        ("page",R(schema=C("asterion.character-metric-fit-face-study/1"),scope=V("scope"),
            candidateDigest=V("candidateDigest"),canonicalMutation=C(False),
            authority=C("first-hit-supported fitted triangles; not canonical anatomy or independently measured triangle vertices"),
            startFace=V("start"),endFaceExclusive=V("end"),totalFaceCount=V("total"),fittedFaces=V("rows"),
            originalFitCorrespondences=V("sourceHits"),omittedUnobservedFaces=Z("sub",Len(V("requested")),Len(V("measured"))))),
    ],Merge(V("page"),R(pageDigest={"op":"digest","domain":"K01-original-metric-fit-face-study/v1","value":V("page")})))}


def compile_metric_surface(namespace, decode_operation, prepared, p, *, allow_fit_face_study=True, request_scope=None):
    handle=V("handle")
    functions=resource_functions()
    from .owned.geometry_depth_frame_native import metric_frame_functions
    functions.update(metric_frame_functions())
    if allow_fit_face_study:
        functions["character.metric-fit-face-study"]=metric_evidence_page()
    functions["character.metric-raw-original"]={"parameters":["handle","scope"],"body":L([
        ("metadata",G({"op":"native.query","request":scoped_request(handle,operation=const("resourceInfo"),
            id=get(handle,"/object"))},"/info")),
        ("admitted",Require(Both(Q("eq",G(V("metadata"),"/size"),G(handle,"/encodedBytes")),
            Q("eq",G(V("metadata"),"/sha256"),G(handle,"/sha256"))),C(True),"signed-metric-original-size-digest-before-read")),
        ("raw",Call("read_animation_original",handle)),
        ("decoded",G(native_invocation(namespace,decode_operation,R(bytes=G(V("raw"),"/bytes"))),"/result")),
        ("original",G(V("decoded"),"/value")),
        ("bound",Require(Both(Q("eq",G(V("decoded"),"/sourceSha256"),G(handle,"/sha256")),
            Q("eq",G(V("raw"),"/resourcePin/sha256"),G(handle,"/sha256")),
            Q("eq",G(V("original"),"/characterScope"),V("scope")),
            Q("eq",G(V("original"),"/frame"),G(handle,"/frameRegistration/localFrame",G(V("scope"),"/frame"))),
            Q("eq",G(V("original"),"/measurementState"),C("source-asserted-measured")),
            Q("eq",G(V("original"),"/independentPartition/role"),G(handle,"/role"))),
            V("original"),"same-Character-form-pose-frame-and-independent-measurement")),
    ],R(handle=handle,resourcePin=G(V("raw"),"/resourcePin"),sha256=G(V("decoded"),"/sourceSha256"),value=V("bound")))}
    plan=G(handle,"/frameRegistration",C(None))
    functions["character.metric-original"]={"parameters":["handle","scope","auxiliary"],"body":Merge(
        Call("character.metric-raw-original",handle,V("scope")),R(frameRegistration=
            T(Q("eq",plan,C(None)),C(None),
                T(Q("eq",G(plan,"/schema"),C("asterion.depth-rigid-original-feature-registration/1")),
                    Merge(plan,R(automaticWorldOriginals=Map(Entries(G(plan,"/worldDepthOriginals")),
                        At(V("auxiliary"),At(V("entry"),C(0))),"entry"))),
                    Call("metric.frame-register",plan,V("scope"))))))}
    open_topology=G(V("result"),"/components/0/surface/verifiedObservedCharacterTopology")
    body=L([
        ("registered",At(C(prepared),I("/request/scope") if request_scope is None else request_scope)),
        ("scope",G(V("registered"),"/scope")),
        ("openPatch",Q("eq",G(V("registered"),"/request/components/0/retainObservedCharacterPatch",C(False)),C(True))),
        ("auxiliary",Obj(Map(Entries(G(V("registered"),"/calibrationOriginals",C({}))),
            List(At(V("entry"),C(0)),Call("character.metric-raw-original",At(V("entry"),C(1)),V("scope"))),"entry"))),
        ("sources",Map(G(V("registered"),"/originals"),Call("character.metric-original",V("item"),V("scope"),V("auxiliary")))),
        ("result",{"op":"geometry.reconstruct-solid","asset":G(V("registered"),"/asset"),"request":G(V("registered"),"/request"),
            "sources":V("sources"),"policy":C(deepcopy(p))}),
        ("checked",Require(Both(Q("in",G(V("result"),"/state"),C(["reconstructed","provisional-hidden-completion"])),
            Q("eq",Len(G(V("result"),"/unconsumedDepthSources")),C(0)),
            T(V("openPatch"),Both(Q("eq",G(V("result"),"/state"),C("reconstructed")),
                Q("eq",G(V("result"),"/components/0/surface/eachTriangleIndependentlyObserved"),C(True)),
                Q("eq",G(open_topology,"/closedVertexLinkTopology"),C(False)),
                Q("gt",G(open_topology,"/boundaryLoops"),C(0)),
                Q("eq",G(V("result"),"/openDepthEvidence/schema"),C("asterion.open-depth-export-evidence/1"))),
                Both(Q("gt",G(V("result"),"/components/0/surface/independentOriginalFirstHitDepth/verifiedHits"),C(0)),
                    Q("eq",G(V("result"),"/components/0/surface/closedVertexLinkTopology"),C(True))))),
            C(True),"actual-independent-original-face-support-and-measured-native-topology")),
        ("hidden",T(Q("eq",Len(G(V("result"),"/hiddenCompletionStudies")),C(0)),C(None),
            G(At(G(V("result"),"/hiddenCompletionStudies"),C(0)),"/study"))),
        ("resolved",Both(Q("eq",G(V("result"),"/state"),C("reconstructed")),
            T(Q("eq",V("hidden"),C(None)),C(True),
                Both(Q("eq",G(V("hidden"),"/selectionAuthority"),C("bounded-original-selection-comparison")),
                    Q("eq",G(V("hidden"),"/compatibleCount"),C(1)),
                    Q("gt",Len(Filter(G(V("hidden"),"/candidateAlternatives",G(V("hidden"),"/candidateOffsets",C([]))),
                        Q("eq",G(V("item"),"/state"),C("incompatible-selection-originals")))),C(0)))))),
        ("surface",T(V("resolved"),G(V("result"),"/asset/components/0"),C(None))),
        ("representation",T(V("resolved"),R(frame=G(V("scope"),"/frame"),units=C("m"),
            vertices=G(V("surface"),"/vertices"),triangles=G(V("surface"),"/triangles"),normals=G(V("surface"),"/normals"),
            topology=T(V("openPatch"),Merge(open_topology,R(scope=C("independently observed open surface, not a whole Character"))),
                R(connectedComponents=G(V("result"),"/components/0/surface/connectedComponents"),
                    boundaryLoops=G(V("result"),"/components/0/surface/boundaryLoops"),
                    genusSum=G(V("result"),"/components/0/surface/genusSum"),
                    scope=C("observed topology of the inferred closed candidate; not a canonical anatomy claim"))),
            reconstructionEvidence=G(V("surface"),"/reconstructionEvidence"),appearance=C(None),rig=C(None)),C(None))),
        ("diagnostics",Merge(T(Q("eq",V("hidden"),C(None)),G(V("result"),"/components/0"),
            Merge(G(V("result"),"/components/0"),R(hiddenCompletion=V("hidden"),
                hiddenIdentityState=T(V("resolved"),C("bounded-hypothesis-distinguished-by-originals"),
                    C("unresolved-no-portable-hidden-geometry"))))),
            R(frozenSurfacePreparationTargetEdgeMetres=G(V("registered"),"/request/components/0/targetEdgeLength")),
            T(V("openPatch"),R(openDepthEvidence=G(V("result"),"/openDepthEvidence"),
                unobservedGeometryState=C("not-constructed"),wholeCharacterCoverageCertified=C(False)),C({})))),
        ("digest",metric_candidate_digest(V("scope"),V("representation"),V("diagnostics"))),
        *([("studyWindow",G(I("/request"),"/fitFaceStudyWindow",C(None))),
           ("page",T(Q("eq",V("studyWindow"),C(None)),C(None),
               Require(Q("eq",V("openPatch"),C(False)),
                   Call("character.metric-fit-face-study",V("result"),V("studyWindow"),V("scope"),V("digest")),
                   "closed-hypothesis-face-study-is-not-a-measured-open-patch")))]
            if allow_fit_face_study else []),
    ],R(schema=C(RESULT_SCHEMA),state=T(V("resolved"),T(V("openPatch"),C(METRIC_OBSERVED_PATCH),C(METRIC_READY)),
        C(HIDDEN_UNRESOLVED)),scope=V("scope"),
        canonicalMutation=C(False),empiricalAcceptance=C("pending"),representation=V("representation"),diagnostics=V("diagnostics"),
        candidateDigest=V("digest"),rigBindingGeometryDigest=T(V("resolved"),
            metric_rig_geometry_digest(V("scope"),V("representation")),C(None)),
        **({"originalFitFaceStudy":V("page")} if allow_fit_face_study else {})))
    return Program(body,functions)


def install_metric_element_reader(assembly,scopes,prepared,authorized,standalone=None):
    """Reuse exact sealed controlled 3D geometry and separately authored 2D assets."""
    from .owned.creator_character_elements import OPERATION,element_acquisition_function,element_contract,prepare_elements
    if hasattr(assembly,"has_operation") and assembly.has_operation(OPERATION):
        return
    enrolled=[]
    used=set()
    for key,scope in scopes.items():
        if scope.get("independentElements") is None and not standalone:
            continue
        actual=prepared[key]
        occupied=metric_enrollment_occupied(actual)
        used.update(occupied)
        if scope.get("independentElements") is None:
            continue
        grants=prepare_elements(scope["independentElements"],actual["scope"],authorized,
            occupied,lambda *args,**kwargs:None,scope.get("maximumIndependentPlateBitmapBytes",0))
        used.update(occupied)
        enrolled.extend({"owner":row["owner"],"grant":row,"scope":actual["scope"]} for row in grants)
    if standalone:
        # A garment made independently by an original author can be read into
        # the K01 wardrobe even before any metric Character body is enrolled.
        # Each retained original has its own exact frame, authored state and
        # distinct source lane. It cannot certify worn fit or body geometry.
        for key,row in standalone.items():
            scope=row["scope"]
            grants=prepare_elements(row["elements"],scope,authorized,used,lambda *args,**kwargs:None,
                row.get("maximumIndependentPlateBitmapBytes",0))
            for grant in grants:
                if grant["role"]!="clothing":
                    fail("invalid_standalone_clothing_scope","Standalone clothing enrollment must refer to an authored garment")
                enrolled.append({"owner":grant["owner"],"grant":dict(grant,standaloneOnly=True),"scope":scope})
    if not enrolled:
        return
    if len({row["owner"] for row in enrolled})!=len(enrolled):
        fail("unscoped_creator_elements","The ordinary signed element selector must name one exact enrolled source per identity")
    functions=resource_functions()
    functions["metric.element.read-independent"]=element_acquisition_function()
    planar=Q("eq",I("/dimension"),C("2d"))
    actual=V("element")
    rows=Filter(C(enrolled),Q("eq",G(V("item"),"/owner"),I("/element")))
    result=L([
        ("selected",At(Require(Both(Q("in",I("/dimension"),C(["2d","3d"])),Q("eq",Len(rows),C(1))),
            rows,"one-exact-read-only-independent-character-element"),C(0))),
        ("element",Call("metric.element.read-independent",G(V("selected"),"/grant"),G(V("selected"),"/scope"))),
    ],R(native=T(planar,Require(Q("eq",G(actual,"/independent2DAcquired"),C(True)),
            G(actual,"/illustration/native"),"actual-independent-element-plate-not-projected-from-mesh"),
            G(actual,"/native")),
        source=T(planar,G(actual,"/illustration/source"),G(actual,"/source")),bodyRequired=C(False),
        receiverTrainingRequired=C(False),canonicalMutation=C(False),
        spatiallySelectable=T(planar,C(False),G(actual,"/e04Selectable")),rigAcquisition=C(None)))
    assembly.program(OPERATION,Program(result,functions),element_contract())


def standalone_clothing_scopes(character):
    source=character.get("nativeStandaloneClothing")
    if source is None:
        return {}
    form=character.get("identity",{}).get("canonicalForm")
    if not isinstance(source,dict) or not source or not isinstance(form,str) or not form:
        fail("invalid_standalone_clothing_scope","Standalone original clothing needs the actual Character identity")
    result={}
    for key,row in source.items():
        if (not isinstance(key,str) or not key or not isinstance(row,dict)
                or set(row)-{"maximumIndependentPlateBitmapBytes"}!={"frame","registeredPose","elements"}
                or not isinstance(row["frame"],str) or not row["frame"]
                or not isinstance(row["registeredPose"],str) or len(row["registeredPose"])!=64
                or not isinstance(row["elements"],dict) or not row["elements"]):
            fail("invalid_standalone_clothing_scope","The signed original needs its actual frame, authored state and element references")
        result[key]={"scope":{"canonicalForm":form,"registeredPose":row["registeredPose"],"frame":row["frame"]},
            "elements":row["elements"],"maximumIndependentPlateBitmapBytes":row.get("maximumIndependentPlateBitmapBytes",0)}
    return result


def install_metric_element_capture(assembly,character,prepared,decode,policy,authorized):
    """Ordinary independently enrolled equipment acquisition, not an E09 prerequisite."""
    from .owned.creator_character_elements import ROLES,acquire_measured_elements
    profiles=character["nativeMetricSurface"]["scopes"]
    functions=resource_functions();entries=[];dependencies=[{"table":"mechanisms","id":decode}]
    for index,(key,value) in enumerate(profiles.items()):
        selected=value.get("measuredIndependentElements")
        if selected is None:
            continue
        if not isinstance(selected,dict) or not selected:
            fail("unscoped_creator_elements","Ordinary K01 requires a named previously admitted element")
        for owner,row in selected.items():
            role=row.get("role") if isinstance(row,dict) else None
            known=character.get(role,{}) if role in ROLES else {}
            if (not isinstance(known,dict) or sum(isinstance(entry,dict) and entry.get("elementIdentity")==owner
                    for entry in known.values())!=1):
                fail("unscoped_creator_elements","Actual K01 acquisition cannot allocate or relabel equipment identity")
        occupied=metric_enrollment_occupied(prepared[key])
        grants,readers=acquire_measured_elements(selected,prepared,key,authorized,occupied,lambda *args,**kwargs:None,
            (decode,assembly.namespace,policy),[],retain_candidate=True)
        aliases={name:f"metric.elements.{index}.{name}" for name in readers}
        functions.update({aliases[name]:metric_pins_rebound(fn,aliases) for name,fn in readers.items()})
        open_patch=prepared[key]["request"]["components"][0].get("mode")=="open-depth-patch"
        infer=assembly.operation("character.surface.infer-metric-observed-surface" if open_patch
            else "character.surface.infer-metric-solid")
        dep={"table":"mechanisms","id":infer}
        if dep not in dependencies:
            dependencies.append(dep)
        for owner,operation in zip(selected,grants):
            entries.append((key,owner,infer,metric_pins_rebound(operation,aliases)))
    if not entries:
        return
    from .owned.geometry_depth_frame_native import metric_frame_functions
    functions.update(metric_frame_functions())
    # The inline worn geometry reuses the same exact original resource and
    # camera readers as ordinary K01, not a second geometry construction.
    wired=compile_metric_surface(assembly.namespace,decode,prepared,policy,allow_fit_face_study=False)
    functions.update(wired["functions"])
    result=C(None)
    choices=[]
    for key,owner,infer,operation in entries:
        selected=Both(Q("eq",I("/request/scope"),C(key)),Q("eq",I("/request/element"),C(owner)))
        choices.append(R(scope=C(key),element=C(owner)))
        result=T(selected,L([
            ("metric",G(native_invocation(assembly.namespace,infer,R(request=R(scope=C(key)))),"/result")),
        ],Require(metric_candidate_available(V("metric")),operation,
            "actual-same-pose-bare-capture-before-separate-worn-element-production")),result)
    body=Require(Q("in",R(scope=I("/request/scope"),element=I("/request/element")),List(*choices)),
        result,"one-authorized-ordinary-independent-character-element")
    assembly.program("character.element.acquire-controlled-metric",Program(body,functions),
        ordinary_contract("character","element-acquire-controlled-metric",["request"],
            ["candidate","candidateDigest","empiricalAcceptance","canonicalMutation"]),dependencies=dependencies)


def install_metric_surface(assembly, character, authorized):
    source=character.get("nativeMetricSurface")
    standalone=standalone_clothing_scopes(character)
    if source is None:
        if standalone:
            install_metric_element_reader(assembly,{}, {},authorized,standalone)
        return
    prepared,p,largest=prepare_metric_surface(source,assembly.item.identity,
        character.get("identity",{}).get("canonicalForm"),authorized)
    scopes=source["scopes"]
    decode="character.surface.decode-metric-original"
    assembly.program(decode,{"schema":"asterion.codec/1","format":"json","maximumBytes":largest},
        ordinary_contract("character","decode-metric-original",["bytes"],["value","sourceSha256"]),kernel="media.decode")
    for is_open,operation in ((False,"infer-metric-solid"),(True,"infer-metric-observed-surface")):
        chosen={key:row for key,row in prepared.items()
            if (row["request"]["components"][0].get("mode")=="open-depth-patch")==is_open}
        if chosen:
            assembly.program("character.surface."+operation,compile_metric_surface(
                assembly.namespace,assembly.operation(decode),chosen,p,allow_fit_face_study=not is_open),
                ordinary_contract("character","surface-"+operation,["request"],
                    ["schema","state","scope","representation","diagnostics","candidateDigest","rigBindingGeometryDigest",
                        "canonicalMutation","empiricalAcceptance",*(["originalFitFaceStudy"] if not is_open else [])]))
    retained=source.get("retained")
    install_retained_metric_surfaces(assembly,retained,prepared,authorized)
    install_metric_rig(assembly,scopes,prepared,retained,authorized)
    install_metric_appearance(assembly,scopes,prepared,retained,authorized,p)
    install_metric_element_capture(assembly,character,prepared,assembly.operation(decode),p,authorized)
    install_metric_element_reader(assembly,scopes,prepared,authorized,standalone)
    install_matched_metric_body(assembly,source,prepared,authorized)


def creator_metric_port_rows(roster,evidence):
    """Match actual immutable source handles, never confuse labels with digests."""
    from .owned.knowledge_reconstruction_native import G as ordinary_get
    authority=V("metricEnrolledOriginal")
    source=V("metricActualOriginal")
    handle=ordinary_get(source,"/source",ordinary_get(source,"/native/nativeResource/source",{}))
    expected=G(authority,"/handle")
    output=Filter(evidence,Both(
        *[Q("eq",ordinary_get(handle,"/"+part,None),G(expected,"/"+part))
            for part in ("namespace","revision","object")],
        T(Q("eq",G(authority,"/sha256"),C(None)),C(True),
            Q("eq",ordinary_get(source,"/sha256",None),G(authority,"/sha256"))),
        T(Q("eq",ordinary_get(authority,"/evidenceRoot",None),C(None)),C(True),
            Q("eq",ordinary_get(source,"/root",None),G(authority,"/evidenceRoot")))),"metricActualOriginal")
    return Map(roster,output,"metricEnrolledOriginal")


def creator_metric_roster(entry):
    roster=[]
    def add(handle,sha=None,evidence_root=None):
        pin={key:handle[key] for key in ("namespace","revision","object")}
        candidate={"handle":pin,"sha256":sha}
        if evidence_root is not None:
            candidate["evidenceRoot"]=evidence_root
        if any(row["handle"]==pin and row!=candidate for row in roster):
            fail("invalid_character_metric_surface","One immutable enrolled original handle has conflicting source digests")
        if candidate not in roster:
            roster.append(candidate)
    for row in entry["originals"]:
        add(row,row["sha256"])
        for witness in row.get("frameRegistration",{}).get("worldCaptures",{}).values():
            add(witness)
    for root,witness in entry.get("calibrationOriginals",{}).items():
        add(witness,witness["sha256"],root)
    return roster,add

def metric_enrollment_occupied(entry,roster=None):
    """Exclude geometry and all its calibration originals from subsequent evidence lanes."""
    if roster is None:
        roster,_=creator_metric_roster(entry)
    used={tuple(pin["handle"][key] for key in ("namespace","revision","object")) for pin in roster}
    for pin in roster:
        used.update(pin[field] for field in ("evidenceRoot","sha256") if pin.get(field) is not None)
    for row in entry["originals"]:
        used.update((row["evidenceRoot"],row["sha256"]))
        for root,original in row.get("frameRegistration",{}).get("worldCaptures",{}).items():
            used.update((root,original["sourceMediaSha256"]))
    return used


def install_creator_standalone_clothing(assembly,prefix,enrollment,authorized):
    """Port real enrolled independent clothes before the destination Character exists.

    Unlike metric surface acquisition, this operation reads independently
    authored detached garment geometry and its separately enrolled plate. It
    has no body reconstruction, clothing fit or unseen geometry synthesis.
    """
    if enrollment is None:
        return {}
    if not isinstance(enrollment,dict) or not enrollment:
        fail("invalid_standalone_clothing_scope","Creator clothing acquisition needs actual enrolled original sources")
    from .owned.creator_character_elements import prepare_elements,element_acquisition_function
    from .owned.knowledge_reconstruction_native import All
    catalog={}
    for index,(identity,row) in enumerate(enrollment.items()):
        if (not isinstance(identity,str) or not identity or not isinstance(row,dict)
                or set(row)!={"canonicalForm","scopes"}):
            fail("invalid_standalone_clothing_scope","Each garment enrollment needs its exact target identity and original source scopes")
        scopes=standalone_clothing_scopes({"identity":{"canonicalForm":row["canonicalForm"]},
            "nativeStandaloneClothing":row["scopes"]})
        occupied=set()
        for scope_index,(key,entry) in enumerate(scopes.items()):
            roster=[]
            def register(handle,sha=None,evidence_root=None):
                source={part:handle[part] for part in ("namespace","revision","object")}
                pin={"handle":source,"sha256":sha}
                if evidence_root is not None:
                    pin["evidenceRoot"]=evidence_root
                if any(old["handle"]==source and old!=pin for old in roster):
                    fail("invalid_standalone_clothing_scope","One exact original has conflicting enrollment pins")
                if pin not in roster:
                    roster.append(pin)
            grants=prepare_elements(entry["elements"],entry["scope"],authorized,occupied,register,
                entry.get("maximumIndependentPlateBitmapBytes",0))
            if any(grant["role"]!="clothing" for grant in grants):
                fail("invalid_standalone_clothing_scope","Standalone garment acquisition uses the enrolled clothing element")
            grants=[dict(grant,standaloneOnly=True) for grant in grants]
            functions=resource_functions()
            functions["creator.standalone.clothing"]=element_acquisition_function()
            actual=creator_metric_port_rows(C(roster),I("/evidence"))
            body=Require(Both(Q("eq",I("/identity"),C(identity)),Q("eq",I("/request/scope"),C(key)),
                All(actual,Q("eq",Len(V("item")),C(1)))),
                R(schema=C("asterion.creator-standalone-clothing-acquisition/1"),identity=C(identity),
                    independentElements=Map(C(grants),Call("creator.standalone.clothing",V("item"),C(entry["scope"]))),
                    bodyRequired=C(False),canonicalMutation=C(False),empiricalAcceptance=C("pending")),
                "exact-Creator-K01-standalone-garment-original-roster")
            name=prefix+f"K01-standalone-clothing-{index}-{scope_index}"
            assembly.program(name,Program(body,functions),ordinary_contract("creator","K01-standalone-clothing",
                ["identity","request","evidence"],["schema","identity","independentElements","bodyRequired","canonicalMutation","empiricalAcceptance"]))
            catalog.setdefault(identity,{})[key]={"operation":assembly.operation(name),"roster":roster}
    return catalog


def install_creator_metric_surface(assembly, prefix, enrollment, authorized):
    """Compile the real measured reconstruction before the target K01 exists."""
    if enrollment is None:
        return {}
    if not isinstance(enrollment,dict) or not enrollment:
        fail("invalid_character_metric_surface","Creator metric acquisition needs explicit authorized target and capture scopes")
    from .knowledge_character_body_appearance import (prepare_direct_body_appearance,
        body_appearance_functions)
    from .knowledge_providers import Merge
    catalog={}
    for index,(identity,row) in enumerate(enrollment.items()):
        if not isinstance(row,dict):
            fail("invalid_character_metric_surface","Each Creator metric enrollment must pin its Character target")
        prepared,p,largest=prepare_metric_surface(row,identity,row.get("canonicalForm"),authorized)
        decode=prefix+"K01-metric-original-"+str(index)
        assembly.program(decode,{"schema":"asterion.codec/1","format":"json","maximumBytes":largest},
            ordinary_contract("creator","K01-decode-metric-original",["bytes"],["value","sourceSha256"]),kernel="media.decode")
        auxiliary=set()
        for key in prepared:
            entry_source=row["scopes"][key]
            measured_body=entry_source.get("measuredIndependentBody")
            if isinstance(measured_body,dict) and isinstance(measured_body.get("equippedMetricScope"),str):
                auxiliary.add(measured_body["equippedMetricScope"])
            entries=entry_source.get("measuredIndependentElements")
            if isinstance(entries,dict):
                auxiliary.update(e["equippedMetricScope"] for e in entries.values() if isinstance(e,dict)
                    and isinstance(e.get("equippedMetricScope"),str))
        for scope_index,(key,entry) in enumerate(prepared.items()):
            if key in auxiliary:
                if any(row["scopes"][key].get(field) is not None for field in ("rig","appearance","measuredIndependentElements","measuredIndependentBody","hiddenEditableBodyAttachment","editableSemanticObservation","independentElements","independentElementRigging")):
                    fail("unscoped_creator_elements","A worn extraction scope cannot also be a bare Character or another equipment acquisition")
                continue
            # Registered source scopes are compiler data, not caller-supplied arrays.
            roster,register=creator_metric_roster(entry)
            program=compile_metric_surface(assembly.namespace,assembly.operation(decode),{key:entry},p,
                allow_fit_face_study=False)
            scope=entry["scope"]
            enrolled=row["scopes"][key]
            material=rig=None
            occupied=metric_enrollment_occupied(entry,roster)
            bindings=[("scope",G(V("metric"),"/scope")),
                ("retainedCandidate",R(state=T(Q("eq",G(V("metric"),"/state"),C(METRIC_OBSERVED_PATCH)),
                    C("retained-independently-observed-open-metric-surface"),C("retained-supported-metric-surface")),
                    canonicalMutation=C(False),
                    scope=V("scope"),representation=G(V("metric"),"/representation"),
                    constructiveEvidence=metric_originals(V("metric"),"fit"),validationEvidence=metric_originals(V("metric"),"heldout"),
                    rigBindingGeometryDigest=G(V("metric"),"/rigBindingGeometryDigest"),
                    originalOpenDepthEvidence=G(V("metric"),"/diagnostics/openDepthEvidence",C(None)),
                    targetEdgeLengthMetres=G(V("metric"),"/diagnostics/frozenSurfacePreparationTargetEdgeMetres"),
                    source=R(candidateDigest=G(V("metric"),"/candidateDigest"))))]
            if enrolled.get("appearance") is not None or enrolled.get("rig") is not None:
                config=scope.get("registeredConfigurationSha256")
                pose=scope["registeredPose"]
                if config is None or len(pose)!=64 or any(ch not in "0123456789abcdef" for ch in pose):
                    fail("invalid_character_metric_surface","Creator material and rigging need the exact original rest pose and bare configuration")
                membership={"characterForm":scope["canonicalForm"],"component":scope["component"],
                    "registeredPoseSha256":pose,"bareConfigurationSha256":config}
            raw=enrolled.get("appearance")
            if raw is not None:
                if (not isinstance(raw,dict) or raw.get("schema")!="asterion.character-direct-measured-bare-body-appearance-policy/1"
                        or not 0<finite(raw.get("minimumDepth"))):
                    fail("invalid_character_metric_surface","Direct Creator material needs calibrated original acquisition bounds")
                material,captures=prepare_direct_body_appearance(raw,membership,authorized,occupied)
                inputs=body_appearance_functions(material,captures)
                if set(inputs)&set(program["functions"]):
                    fail("invalid_character_metric_surface","Independent Creator metric and original material readers must remain distinct")
                program["functions"].update(inputs)
                occupied.add(material["fitFieldEvidenceRoot"])
                for capture in captures["captures"]:
                    register(capture["witness"])
                    occupied.add(capture["evidenceRoot"])
                    for part in ("color","depth"):
                        register(capture[part],capture[part]["sha256"])
                        occupied.update((capture[part]["sourceRoot"],capture[part]["sha256"]))
            raw_rig=enrolled.get("rig")
            if raw_rig is not None:
                from .knowledge_character_body_rig import prepare_body_rig, body_rig_functions
                if not isinstance(raw_rig,dict) or "measuredAttachmentRegion" in raw_rig:
                    fail("invalid_character_metric_surface","Creator rig fitting binds the exact retained observable component")
                rig,rig_sources=prepare_body_rig(raw_rig,membership,authorized,occupied)
                inputs=body_rig_functions(rig,rig_sources)
                if set(inputs)&set(program["functions"]):
                    fail("invalid_character_metric_surface","Creator rig and material original readers must remain distinct")
                program["functions"].update(inputs)
                for pin in [rig_sources["rig"],*rig_sources["poses"]]:
                    if any(all(old["handle"][k]==pin["handle"][k] for k in ("namespace","revision","object")) for old in roster):
                        fail("unscoped_character_body_rig","Rig witnesses must remain distinct from all enrolled geometry and material originals")
                    register(pin["handle"])
                    occupied.update((pin["evidenceRoot"],pin["sourceMediaSha256"],tuple(pin["handle"][k] for k in ("namespace","revision","object"))))
                bindings.extend([
                    ("rigInputs",Require(Q("eq",G(V("metric"),"/rigBindingGeometryDigest"),C(rig["bindingGeometryDigest"])),
                        Call("hull.body-rig.all",R(frame=G(V("scope"),"/frame"))),
                        "actual-reconstructed-K01-geometry-before-independent-rig-inputs")),
                    ("rig",{"op":"geometry.bind-character-metric-rig","candidate":V("retainedCandidate"),
                        "request":R(frame=G(V("scope"),"/frame"),bodyRigBinding=V("rigInputs")),"policy":C(rig)})])
            else:
                bindings.extend([("rigInputs",C(None)),("rig",C(None))])
            if material is not None:
                bindings.extend([
                    ("materialInputs",Call("hull.body-appearance.all",R(frame=G(V("scope"),"/frame"),component=G(V("scope"),"/component")))),
                    ("material",{"op":"geometry.measure-character-metric-appearance",
                        "candidate":V("retainedCandidate"),
                        "request":R(frame=G(V("scope"),"/frame"),component=G(V("scope"),"/component"),
                            bodyAppearanceBinding=V("materialInputs"),disjointFromRigCaptures=V("rigInputs")),
                        "policy":C({"schema":"asterion.creator-direct-character-metric-material/1",
                            "maximumSourceVertices":p["maximumVertices"],"maximumSourceFaces":p["maximumFaces"],
                            "minimumDepth":finite(raw.get("minimumDepth")),"retainedAppearance":material})})])
            else:
                bindings.append(("material",C(None)))
            view=enrolled.get("frozenDiffuseView")
            if view is not None:
                view_counts={"maximumSubdivisions":128,"maximumVertices":1048576,"maximumTriangles":1048576,
                    "maximumEncodedBytes":64<<20,"maximumReopenedIntersectionPairs":16777216}
                view_errors={"maximumLinearChannelError":1.,"maximumCoordinateErrorMetres":.01}
                if (material is None or not isinstance(view,dict) or set(view)!={"schema",*view_counts,*view_errors}
                        or view["schema"]!="asterion.character-conventional-diffuse-view-policy/1"
                        or any(type(view[k]) is not int or not 1<=view[k]<=upper for k,upper in view_counts.items())
                        or any(not 0<finite(view[k])<=upper for k,upper in view_errors.items())):
                    fail("invalid_character_metric_surface","A frozen diffuse projection needs independently acquired RGB-D and signed conventional error/resource bounds")
            scene=T(Both(Q("ne",V("rig"),C(None)),Q("eq",G(V("rig"),"/state",C(None)),
                C("exact-body-rig-bound-to-independently-measured-alternate-poses")),
                T(Q("eq",G(V("metric"),"/state"),C(METRIC_OBSERVED_PATCH)),C(True),Q("ne",V("material"),C(None)))),
                {"op":"geometry.combine-character-metric-body","rig":V("rig"),"appearance":V("material")},C(None))
            bindings.append(("riggedScene",scene))
            frozen_paint=T(Both(Q("eq",G(V("riggedScene"),"/nativeRiggedAppearanceBody",C(None)),C(None)),
                Q("ne",V("material"),C(None))),
                {"op":"geometry.combine-character-metric-body",
                 "rig":R(schema=C("asterion.character-frozen-metric-material-binding-input/1"),candidate=V("metric")),
                 "appearance":V("material")},C(None))
            from .owned.creator_character_elements import (prepare_elements, element_acquisition_function, acquire_measured_elements,
                prepare_element_skin, measured_element_skin_function)
            elements=prepare_elements(enrolled.get("independentElements"),scope,authorized,occupied,register,
                enrolled.get("maximumIndependentPlateBitmapBytes",0))
            if elements:
                program["functions"]["creator.metric.element"]=element_acquisition_function()
            actual_elements,element_functions=acquire_measured_elements(enrolled.get("measuredIndependentElements"),prepared,key,
                authorized,occupied,register,(assembly.operation(decode),assembly.namespace,p),elements)
            program["functions"].update(element_functions)
            body_results,body_functions=acquire_measured_elements(enrolled.get("measuredIndependentBody"),prepared,key,
                authorized,occupied,register,(assembly.operation(decode),assembly.namespace,p),(),measured_body=True)
            program["functions"].update(body_functions)
            bindings.append(("measuredBody",body_results[0] if body_results else C(None)))
            from .knowledge_character_surface_completion import creator_hidden_attachment
            hidden_body,hidden_functions=creator_hidden_attachment(enrolled.get("hiddenEditableBodyAttachment"),scope,
                enrolled.get("measuredIndependentBody"),authorized,occupied,register)
            for function,value in hidden_functions.items():
                if function in program["functions"] and program["functions"][function]!=value:
                    fail("unscoped_creator_hidden_body_attachment","Hidden chart acquisition cannot replace an enrolled original reader")
                program["functions"][function]=value
            bindings.append(("hiddenBodyAttachment",hidden_body))
            from .knowledge_character_hull import creator_genesis_semantic_observation
            editable_semantics,semantic_functions=creator_genesis_semantic_observation(enrolled.get("editableSemanticObservation"),scope,
                enrolled.get("hiddenEditableBodyAttachment"),authorized,occupied,register)
            for function,value in semantic_functions.items():
                if function in program["functions"] and program["functions"][function]!=value:
                    fail("unscoped_creator_genesis_semantics","Semantic originals cannot replace an enrolled native geometry reader")
                program["functions"][function]=value
            bindings.append(("editableSemanticObservation",editable_semantics))
            retained_elements=Map(C(elements),Call("creator.metric.element",V("item"),V("scope"))) if elements else C([])
            measured=Concat(retained_elements,List(*actual_elements))
            existing={element["owner"]:element["role"] for element in elements}
            existing.update({owner:row["role"] for owner,row in (enrolled.get("measuredIndependentElements") or {}).items()})
            skin=prepare_element_skin(enrolled.get("independentElementRigging"),scope,authorized,occupied,register,rig,existing)
            if skin:
                program["functions"]["creator.metric.articulated-element"]=measured_element_skin_function(skin)
                measured=Map(measured,Call("creator.metric.articulated-element",V("item"),V("rig")))
            result=Merge(V("metric"),R(independentMaterial=V("material"),independentRig=V("rig"),riggedAppearanceScene=V("riggedScene"),
                frozenDiffuseScene=frozen_paint,frozenDiffuseViewPolicy=C(view),independentElements=measured,
                independentMeasuredBody=V("measuredBody"),hiddenEditableBodyAttachment=V("hiddenBodyAttachment"),
                editableSemanticObservation=V("editableSemanticObservation")))
            name=prefix+f"K01-measured-scope-{index}-{scope_index}"
            # Every candidate path is bound to the exact admitted construction
            # identity and to real source records supplied to this Creator run.
            from .owned.knowledge_reconstruction_native import All
            actual=creator_metric_port_rows(C(roster),I("/evidence"))
            evidence_check=All(actual,Q("eq",Len(V("item")),C(1)))
            unresolved=Merge(V("metric"),R(independentMaterial=C(None),independentRig=C(None),
                riggedAppearanceScene=C(None),frozenDiffuseScene=C(None),frozenDiffuseViewPolicy=C(None),independentElements=C([]),
                independentMeasuredBody=C(None),hiddenEditableBodyAttachment=C(None),editableSemanticObservation=C(None)))
            body=Require(Both(Q("eq",I("/identity"),C(identity)),Q("eq",I("/request/scope"),C(key)),evidence_check),
                L([("metric",program["body"])],T(metric_candidate_available(V("metric")),
                    L(bindings,result),unresolved)),"exact-Creator-K01-target-and-original-capture-roster")
            assembly.program(name,Program(body,program["functions"]),ordinary_contract("creator","K01-measured-surface",
                ["identity","request","evidence"],["schema","state","scope","representation","diagnostics","candidateDigest",
                    "rigBindingGeometryDigest","canonicalMutation","empiricalAcceptance","independentMaterial","independentRig",
                    "riggedAppearanceScene","frozenDiffuseScene","frozenDiffuseViewPolicy","independentElements","independentMeasuredBody","hiddenEditableBodyAttachment","editableSemanticObservation"],
                nullable=["independentMaterial","independentRig","riggedAppearanceScene","frozenDiffuseScene","frozenDiffuseViewPolicy","independentMeasuredBody","hiddenEditableBodyAttachment","editableSemanticObservation"]),
                dependencies=[{"table":"mechanisms","id":assembly.operation(decode)}])
            catalog.setdefault(identity,{})[key]={"operation":assembly.operation(name),"roster":roster}
    return catalog
