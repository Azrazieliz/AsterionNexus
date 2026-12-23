"""Direct E03-to-E04 native scene clipping, not a conventional re-import."""
from ..knowledge_providers import At,Both,C,Call,Concat,Filter,G,I,L,Len,Map,Merge,Q,R,Require,T,V,Z,ordinary_contract
from .production_native import scoped_request

ROLE="asterion:spatial/retained-scene"
SOURCE_OPERATION="inspect/native-retained-scene"
INPUT="retainedSceneSource"
OBJECT="retainedSceneObject"


def source_contract():
    contract=ordinary_contract("e03",SOURCE_OPERATION,("object",),("selection",),nullable=("object",))
    contract["inputs"]["object"]["semantic_id"]=ROLE
    return contract


def source_program(namespace):
    # A capability receiver must use its *own* query grant; a foreign invoke
    # on this offer must not read the provider's private store as its owner.
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},
        "body":R(selection=R(namespace=C(namespace),object=G(I(),"/object",C(None)),requiredQueryAuthority=C(True),
            objectType=C("owned:E03-construction"),nativePath=C("/payload/asset"),representation=C("editable-metric-scene")))}


def slot(*, allow_native_optical=False):
    return {"id":INPUT,"label":"Saved editable 3D scene","semanticRole":ROLE,"requiresQuery":True,
        "multiple":False,"required":False,"operation":SOURCE_OPERATION,"requiredProfile":"E03",
        "requiredContract":source_contract(),"nativeRetainedSceneChoice":True,
        **({"nativeOnlyMeasuredOptics":True} if allow_native_optical else {})}


def source_functions(*, allow_native_optical=False):
    q,handle,r,pin=map(V,("reply","handle","record","pin"))
    # Legacy files without a catalogue can still be addressed by exact
    # object. Bounded fallback emits only the identity of each matched row.
    construction_filter={"op":"and","terms":[
        {"op":"eq","left":{"path":"/type"},"right":{"literal":"owned:E03-construction"}},
        {"op":"eq","left":{"path":"/payload/exportVerification/state"},"right":{"literal":"verified-structure"}},
        {"op":"eq","left":{"path":"/payload/asset/lengthUnit"},"right":{"literal":"m"}}]}
    def request(*,limit=None,**details):
        return {"op":"native.query","request":scoped_request(handle,kind=C("objects"),limit=C(4) if limit is None else limit,**details)}
    pinned=Both(Q("eq",G(q,"/namespace"),G(handle,"/namespace")),Q("eq",G(q,"/revision"),G(handle,"/revision")))
    find=L([
        ("reply",request(operation=C("scan"),cursor=V("cursor"),filter=C(construction_filter))),
        ("rows",Require(pinned,Concat(V("seen"),Map(G(q,"/records"),R(id=G(V("item"),"/id")))),"exact live 3D scene discovery scope")),
    ],T(Q("gt",Len(V("rows")),C(1)),V("rows"),T(G(q,"/complete"),V("rows"),
        Require(Q("gt",V("remaining"),C(1)),Call("retained-scene.find",handle,G(q,"/next"),V("rows"),Z("sub",V("remaining"),C(1))),
            "bounded retained-scene search requires an exact saved choice"))))
    # A narrowly clipped external file grants complete access to the
    # small signed catalogue, not to the underlying construction record.
    # Discover on the catalogue first; take no authority from its summary.
    # The exact construction is still independently queried and admitted.
    catalogue_states=["editable-metric-scene"]
    if allow_native_optical:
        catalogue_states.extend(["native-inspectable-metric-scene","native-inspectable-affine-optical-scene",
            "native-inspectable-ideal-mirror","native-inspectable-uv-conductor","native-inspectable-dielectric-slab",
            "native-inspectable-participating-medium"])
    eq_filter=lambda path,value:{"op":"eq","left":{"path":path},"right":{"literal":value}}
    catalogue_filter={"op":"and","terms":[eq_filter("/type","owned:E03-editable-scene-reference"),
        {"op":"or","terms":[eq_filter("/payload/representation",state) for state in catalogue_states]}]}
    entry=V("item")
    catalogued=Filter(G(q,"/records"),Both(
        Q("eq",G(entry,"/authority"),G(handle,"/namespace")),
        Q("eq",Q("in",G(entry,"/payload/construction",C(None)),C([None,""])),C(False)),
        Q("eq",G(entry,"/payload/conventionalExportAvailable",C(True)),
            Q("eq",G(entry,"/payload/representation"),C("editable-metric-scene")))))
    find_catalogue=L([
        ("reply",request(operation=C("scan"),limit=C(16),cursor=V("cursor"),filter=C(catalogue_filter))),
        ("rows",Require(pinned,{"op":"unique","value":Concat(V("seen"),Map(catalogued,R(id=G(entry,"/payload/construction"))))},
            "exact live E03 catalogue discovery scope")),
    ],T(Q("gt",Len(V("rows")),C(1)),V("rows"),T(G(q,"/complete"),V("rows"),
        Require(Q("gt",V("remaining"),C(1)),Call("retained-scene.find-catalogue",handle,G(q,"/next"),V("rows"),Z("sub",V("remaining"),C(1))),
            "bounded retained-scene catalogue requires an exact saved choice"))))
    discover=L([("catalogued",Call("retained-scene.find-catalogue",handle,C(None),C([]),C(32)))],
        T(Q("gt",Len(V("catalogued")),C(0)),V("catalogued"),Call("retained-scene.find",handle,C(None),C([]),C(16))))
    found=V("found")
    check=Both(pinned,G(q,"/complete"),Q("eq",Len(G(q,"/records")),C(1)))
    selected=V("object")
    grant={"op":"digest","domain":"E04-retained-scene-original-grant/v1","value":R(
        lease=G(handle,"/lease"),epoch=G(handle,"/lease_epoch"),generation=G(handle,"/generation"),
        binding=G(handle,"/binding"))}
    def field(pointer):
        return Call("retained-scene.field",handle,selected,C(pointer))
    invoke={"op":"native.invoke","request":scoped_request(handle,operation=C(SOURCE_OPERATION),
        expectedProfile=C("E03"),expectedRequiredContract=C(source_contract()),inputs=R(object=selected))}
    provider=L([("provider",invoke)],Require(Both(
        Q("eq",G(V("provider"),"/namespace"),G(handle,"/namespace")),
        Q("eq",G(V("provider"),"/revision"),G(handle,"/revision")),
        Q("eq",G(V("provider"),"/result/selection/namespace"),G(handle,"/namespace")),
        Q("eq",G(V("provider"),"/result/selection/object"),selected),
        G(V("provider"),"/result/selection/requiredQueryAuthority")),C(True),"actual signed E03 retained-scene offer"))
    query_field=L([
        ("reply",request(operation=C("get"),id=selected,pointer=V("pointer"))),
        ("record",At(Require(check,G(q,"/records"),"actual scoped saved 3D construction"),C(0))),
    ],Require(Both(G(r,"/present"),Q("eq",G(r,"/id"),selected),Q("eq",G(r,"/pointer"),V("pointer"))),
        G(r,"/value"),"actual exact saved 3D field under the clipped lease"))
    optional_query_field=L([
        ("reply",request(operation=C("get"),id=selected,pointer=V("pointer"))),
        ("record",At(Require(check,G(q,"/records"),"actual scoped saved 3D optional field"),C(0))),
    ],Require(Both(Q("eq",G(r,"/id"),selected),Q("eq",G(r,"/pointer"),V("pointer"))),
        T(G(r,"/present"),G(r,"/value",C(None)),C(None)),"same signed retained scene optional scope"))
    no_interchange=C("not-claimed-for-variable-world-chord-length")
    closure=V("saveProof")
    absorption=V("absorptionProof")
    independently_reopened=Q("eq",G(closure,"/schema",C(None)),C("asterion.e03-native-saved-optical-closure/1"))
    affine=V("affineAbsorptionProof")
    affine_reopened=Q("eq",G(closure,"/schema",C(None)),C("asterion.e03-native-saved-affine-optical-closure/1"))
    affine_unavailable=C("not-claimed-for-spatially-affine-world-chord-length")
    affine_verification=L([
        ("affineAbsorptionProof",field("/payload/measuredNativeAffineAbsorption")),
        ("qualified",Require(Both(
            Q("eq",G(closure,"/state"),C("reopened-native-affine-structure-and-original-paths")),
            Q("eq",G(closure,"/mechanism"),C("isolated-reopened-native-world-moment-and-radiometry")),
            Q("gt",G(closure,"/heldoutOriginalsReopened"),C(0)),
            Q("eq",G(closure,"/worldAnchoredMeasuredField"),C(True)),
            Q("eq",G(closure,"/heldoutUsedForFitting"),C(False)),
            Q("eq",G(closure,"/sealedReopenDigest"),G(affine,"/sealedReopenDigest")),
            Q("eq",G(closure,"/actualWorldBoundarySha256"),G(affine,"/actualWorldBoundarySha256")),
            Q("eq",G(affine,"/schema"),C("asterion.observed-native-affine-absorption/1")),
            Q("eq",G(affine,"/worldChordMomentRank"),C(4)),
            Q("eq",G(affine,"/worldAnchoredMeasuredField"),C(True)),
            Q("eq",G(affine,"/exactGeometryPathUsedByRenderer"),C(True)),
            Q("eq",G(affine,"/heldoutUsedForFitting"),C(False)),
            Q("eq",field("/payload/asset/extras/asterionMeasuredAffineAbsorption"),affine),
            Q("eq",field("/payload/conventionalExport/state"),C("unavailable")),
            Q("eq",field("/payload/conventionalExport/reason"),affine_unavailable)),
            C(True),"actual separately replayed native world-affine material and immutable receiver scope")),
    ],R(nativeOpticalSource=C(True),scope={"op":"digest","domain":"E03-to-E04-native-measured-affine-optical-scope/v1",
        "value":R(save=closure,absorption=affine)}))
    mirror=V("mirrorProof")
    mirror_reopened=Q("eq",G(closure,"/schema",C(None)),C("asterion.e03-native-saved-ideal-mirror/1"))
    mirror_unavailable=C("not-claimed-for-native-delta-reflection")
    mirror_verification=L([
        ("mirrorProof",field("/payload/measuredNativeIdealMirror")),
        ("qualified",Require(Both(
            Q("eq",G(closure,"/state"),C("reopened-native-structure-and-original-radiance")),
            Q("eq",G(closure,"/mechanism"),C("isolated-reopened-native-delta-reflection")),
            Q("ge",G(closure,"/fitOriginalsReopened"),C(2)),
            Q("gt",G(closure,"/heldoutOriginalsReopened"),C(0)),
            Q("eq",G(closure,"/heldoutUsedForFitting"),C(False)),
            Q("eq",G(closure,"/conventionalExportAvailable"),C(False)),
            Q("eq",G(closure,"/sealedReplayDigest"),G(mirror,"/sealedReplayDigest")),
            Q("eq",G(closure,"/worldSurfaceSha256"),G(mirror,"/worldSurfaceSha256")),
            Q("eq",G(closure,"/sceneOpticalGeometrySha256",C(None)),G(mirror,"/sceneOpticalGeometrySha256",C(None))),
            Q("eq",G(mirror,"/schema"),C("asterion.observed-native-ideal-mirror/1")),
            Q("eq",G(mirror,"/actualReflectedRayUsedByRenderer"),C(True)),
            Q("eq",G(mirror,"/heldoutUsedForFitting"),C(False)),
            Q("eq",field("/payload/asset/extras/asterionMeasuredIdealMirror"),mirror),
            Q("eq",field("/payload/conventionalExport/state"),C("unavailable")),
            Q("eq",field("/payload/conventionalExport/reason"),mirror_unavailable)),
            C(True),"actual separately replayed native mirror, original radiometry and immutable receiving scope")),
    ],R(nativeOpticalSource=C(True),scope={"op":"digest","domain":"E03-to-E04-native-measured-mirror-scope/v1",
        "value":R(save=closure,mirror=mirror)}))
    conductor=V("conductorProof")
    conductor_reopened=Q("eq",G(closure,"/schema",C(None)),C("asterion.e03-native-saved-uv-conductor/1"))
    conductor_unavailable=C("not-claimed-for-native-uv-conductor-law")
    conductor_verification=L([
        ("conductorProof",field("/payload/measuredNativeDirectionalConductor")),
        ("qualified",Require(Both(
            Q("eq",G(closure,"/state"),C("reopened-native-structure-and-original-radiance")),
            Q("eq",G(closure,"/mechanism"),C("isolated-resource-free-native-conductor-view-replay")),
            Q("ge",G(closure,"/fitOriginalsReopened"),C(3)),
            Q("gt",G(closure,"/heldoutOriginalsReopened"),C(0)),
            Q("eq",G(closure,"/heldoutUsedForFitting"),C(False)),
            Q("eq",G(closure,"/conventionalExportAvailable"),C(False)),
            Q("eq",G(closure,"/sealedReplayDigest"),G(conductor,"/sealedReplayDigest")),
            Q("eq",G(closure,"/actualUvTangentWorld"),G(conductor,"/actualUvTangentWorld")),
            Q("eq",G(conductor,"/schema"),C("asterion.observed-native-directional-conductor/1")),
            Q("eq",G(conductor,"/nativeRenderedOriginalRadianceVerified"),C(True)),
            Q("eq",G(conductor,"/heldoutUsedForFitting"),C(False)),
            Q("eq",field("/payload/asset/extras/asterionMeasuredDirectionalConductor"),conductor),
            Q("eq",field("/payload/conventionalExport/state"),C("unavailable")),
            Q("eq",field("/payload/conventionalExport/reason"),conductor_unavailable)),
            C(True),"actual separately replayed world-tangent conductor, metered originals and immutable receiver scope")),
    ],R(nativeOpticalSource=C(True),scope={"op":"digest","domain":"E03-to-E04-native-measured-conductor-scope/v1",
        "value":R(save=closure,conductor=conductor)}))
    slab=V("dielectricSlabProof")
    slab_reopened=Q("eq",G(closure,"/schema",C(None)),C("asterion.e03-native-saved-parallel-dielectric-slab/1"))
    slab_verification=L([
        ("dielectricSlabProof",field("/payload/measuredNativeDielectricSlab")),
        ("qualified",Require(Both(
            Q("eq",G(closure,"/state"),C("reopened-native-structure-and-original-radiance")),
            Q("eq",G(closure,"/mechanism"),C("isolated-reopened-native-angular-through-rays")),
            Q("ge",G(closure,"/fitOriginalsReopened"),C(2)),
            Q("gt",G(closure,"/heldoutOriginalsReopened"),C(0)),
            Q("eq",G(closure,"/heldoutUsedForFitting"),C(False)),
            Q("eq",G(closure,"/conventionalExportAvailable"),C(False)),
            Q("eq",G(closure,"/sealedReplayDigest"),G(slab,"/sealedReplayDigest")),
            Q("eq",G(closure,"/worldSurfaceSha256"),G(slab,"/worldSurfaceSha256")),
            Q("eq",G(closure,"/sceneOpticalGeometrySha256"),G(slab,"/sceneOpticalGeometrySha256")),
            Q("eq",G(slab,"/schema"),C("asterion.observed-native-parallel-dielectric-slab/1")),
            Q("eq",G(slab,"/actualCameraTransportVerified"),C(True)),
            Q("eq",G(slab,"/heldoutUsedForFitting"),C(False)),
            Q("eq",field("/payload/asset/extras/asterionMeasuredDielectricSlab"),slab),
            Q("eq",field("/payload/conventionalExport/state"),C("unavailable")),
            Q("eq",field("/payload/conventionalExport/reason"),C("not-claimed-for-native-angular-dielectric-transmission"))),
            C(True),"actual separately replayed native dielectric, original camera rays and immutable receiving scope")),
    ],R(nativeOpticalSource=C(True),scope={"op":"digest","domain":"E03-to-E04-native-measured-dielectric-slab-scope/v1",
        "value":R(save=closure,slab=slab)}))
    scatter=V("scatteringProof")
    scattering_reopened=Q("eq",G(closure,"/schema",C(None)),C("asterion.e03-native-saved-participating-medium/1"))
    scattering_verification=L([
        ("scatteringProof",field("/payload/measuredNativeScattering")),
        ("qualified",Require(Both(
            Q("eq",G(closure,"/state"),C("reopened-native-structure-and-original-radiance")),
            Q("eq",G(closure,"/mechanism"),C("isolated-reopened-native-single-scatter-radiometry")),
            Q("ge",G(closure,"/fitOriginalsReopened"),C(2)),
            Q("gt",G(closure,"/heldoutOriginalsReopened"),C(0)),
            Q("eq",G(closure,"/heldoutUsedForFitting"),C(False)),
            Q("eq",G(closure,"/conventionalExportAvailable"),C(False)),
            Q("eq",G(closure,"/sealedReplayDigest"),G(scatter,"/sealedReplayDigest")),
            Q("eq",G(closure,"/worldSurfaceSha256"),G(scatter,"/worldSurfaceSha256")),
            Q("eq",G(closure,"/sceneOpticalGeometrySha256"),G(scatter,"/sceneOpticalGeometrySha256")),
            Q("eq",G(scatter,"/schema"),C("asterion.observed-native-homogeneous-single-scattering/1")),
            Q("eq",G(scatter,"/actualCameraTransportVerified"),C(True)),
            Q("eq",G(scatter,"/heldoutUsedForFitting"),C(False)),
            Q("eq",field("/payload/asset/extras/asterionMeasuredScattering"),scatter),
            Q("eq",field("/payload/conventionalExport/state"),C("unavailable")),
            Q("eq",field("/payload/conventionalExport/reason"),C("not-claimed-for-native-participating-medium-source-radiance"))),
            C(True),"actual separately replayed camera scattering, original radiometry and immutable receiving scope")),
    ],R(nativeOpticalSource=C(True),scope={"op":"digest","domain":"E03-to-E04-native-measured-scattering-scope/v1",
        "value":R(save=closure,scatter=scatter)}))
    native_verification=L([
        ("saveProof",Call("retained-scene.optional-field",handle,selected,C("/payload/nativeSaveVerification"))),
    ],T(independently_reopened,L([
        ("absorptionProof",field("/payload/measuredNativeAbsorption")),
        ("native",Require(Both(
            Q("eq",G(closure,"/state"),C("reopened-native-structure-and-original-radiance")),
            Q("eq",G(closure,"/mechanism"),C("isolated-reopened-native-homogeneous-original-radiometry")),
            Q("ge",G(closure,"/fitOriginalsReopened"),C(2)),
            Q("gt",G(closure,"/heldoutOriginalsReopened"),C(0)),
            Q("ge",G(closure,"/originalRendererPathsReopened"),C(3)),
            Q("eq",G(closure,"/fitOriginalsReopened"),Len(G(absorption,"/fitOriginals"))),
            Q("eq",G(closure,"/heldoutOriginalsReopened"),Len(G(absorption,"/heldoutOriginals"))),
            Q("eq",G(closure,"/actualWorldBoundarySha256"),G(absorption,"/actualWorldBoundarySha256")),
            Q("eq",G(closure,"/heldoutUsedForFitting"),C(False)),
            Q("eq",G(closure,"/conventionalExportAvailable"),C(False)),
            Q("ge",Len(G(absorption,"/retainedOriginals")),C(3)),
            Q("eq",G(absorption,"/schema"),C("asterion.observed-native-homogeneous-absorption/1")),
            Q("eq",G(absorption,"/exactGeometryPathUsedByRenderer"),C(True)),
            Q("eq",G(absorption,"/heldoutUsedForFitting"),C(False)),
            Q("eq",G(absorption,"/conventionalReadback"),no_interchange),
            Q("eq",field("/payload/asset/extras/asterionMeasuredAbsorption"),absorption),
            Q("eq",field("/payload/conventionalExport/state"),C("unavailable")),
            Q("eq",field("/payload/conventionalExport/reason"),no_interchange)),
            C(True),"exact signed native-only optical/save verification is not conventional approval")),
    ],R(nativeOpticalSource=C(True),scope={"op":"digest","domain":"E03-to-E04-native-measured-optical-scope/v1",
        "value":R(save=closure,absorption=absorption)})),
        T(affine_reopened,affine_verification,T(mirror_reopened,mirror_verification,
            T(conductor_reopened,conductor_verification,T(slab_reopened,slab_verification,
             T(scattering_reopened,scattering_verification,
                 Require(C(False),C(None),"exact native-only optical/save verification is missing"))))))))
    verified=L([
        ("conventionalState",Call("retained-scene.optional-field",handle,selected,C("/payload/exportVerification/state"))),
    ],T(Q("eq",V("conventionalState"),C("verified-structure")),
        R(nativeOpticalSource=C(False),scope=C(None)),native_verification))

    conventional_only=Require(Q("eq",field("/payload/exportVerification/state"),C("verified-structure")),
        C(True),"only a signed exact E03 scene with independently reopened conventional structure")
    scene_pin=R(namespace=G(handle,"/namespace"),revision=G(handle,"/revision"),object=selected,
        producer=V("producer"),grantEvidenceDigest=grant,
        nativeDigest={"op":"digest","domain":"E03-to-E04-native-scene/v1","value":V("asset")},
        receiverTrainingRequired=C(False),originalRetained=C(True))
    if allow_native_optical:
        scene_pin=Merge(scene_pin,T(G(V("verified"),"/nativeOpticalSource"),
            R(nativeMeasuredOpticalScope=G(V("verified"),"/scope")),C({})))
    chosen=L([
        ("exact",Require(Both(Q("ne",G(handle,"/revision"),C("self")),Q("ne",G(handle,"/revision"),C(None)),
            Q("eq",G(handle,"/operation"),C(SOURCE_OPERATION)),Q("gt",Len(G(handle,"/lease")),C(0)),
            Q("ge",G(handle,"/lease_epoch"),C(0)),Q("ge",G(handle,"/generation"),C(0))),
            C(True),"explicit immutable 3D scene revision and live identified grant")),
        ("object",T(Q("in",selected,C([None,""])),L([
            ("found",discover),
        ],G(At(Require(Q("eq",Len(found),C(1)),found,"choose exactly one saved editable 3D scene"),C(0)),"/id")),selected)),
        ("providerPin",Call("retained-scene.verify-offer",handle,selected)),
        ("type",Require(Q("eq",field("/type"),C("owned:E03-construction")),C(True),
            "only the actual saved E03 construction record can provide a scene")),
        ("verified",verified if allow_native_optical else conventional_only),
        ("producer",field("/payload/surfaceProducer")),
        ("asset",field("/payload/asset")),
        ("native",Require(Both(Q("eq",G(V("asset"),"/lengthUnit"),C("m")),
            Q("gt",Len(G(V("asset"),"/components")),C(0)),Q("gt",Len(V("producer")),C(0))),C(True),
            "actual retained editable metric scene and producing operation")),
    ],R(scene=Merge(V("asset"),R(nativeRetainedScene=scene_pin))))
    # Recheck the identical invoke and query scope, not a new query-only lease.
    renew=L([
        ("object",G(pin,"/object")),
        ("same",Require(Both(Q("eq",G(handle,"/operation"),C(SOURCE_OPERATION)),
            Q("eq",grant,G(pin,"/grantEvidenceDigest")),Q("eq",G(pin,"/namespace"),G(handle,"/namespace")),
            Q("eq",G(pin,"/revision"),G(handle,"/revision"))),C(True),"same live authority for the exact retained scene")),
        ("offer",Call("retained-scene.verify-offer",handle,selected)),
    ],L([("verified",verified)],Require(Q("eq",G(V("verified"),"/scope"),G(pin,"/nativeMeasuredOpticalScope",C(None))),
        C(True),"saved E03 scene authority changed while animation was suspended")) if allow_native_optical else
        Require(Q("eq",field("/payload/exportVerification/state"),C("verified-structure")),C(True),
            "saved E03 scene authority changed while animation was suspended"))
    return {"retained-scene.find":{"parameters":["handle","cursor","seen","remaining"],"body":find},
        "retained-scene.find-catalogue":{"parameters":["handle","cursor","seen","remaining"],"body":find_catalogue},
        "retained-scene.verify-offer":{"parameters":["handle","object"],"body":provider},
        "retained-scene.field":{"parameters":["handle","object","pointer"],"body":query_field},
        **({"retained-scene.optional-field":{"parameters":["handle","object","pointer"],"body":optional_query_field}}
            if allow_native_optical else {}),
        "retained-scene.read":{"parameters":["handle","object"],"body":chosen},
        "retained-scene.renew":{"parameters":["handle","pin"],"body":renew}}


def environment_function():
    """Composition has two authorities; it copies only compatible static E03 physical parts."""
    from ..knowledge_providers import Either
    from .construction_native import kind_is
    character,source,part=map(V,("character","source","part"))
    pin=G(source,"/nativeRetainedScene")
    parts=G(source,"/components")
    original,inline,selector,candidate=map(V,("originalMaterials","inlineMaterials","originalMaterial","candidate"))
    local=V("material")
    without_empty_skin=lambda value:{"op":"object","entries":Filter({"op":"entries","value":value},
        {"op":"not","value":Q("in",At(V("entry"),C(0)),C(["joint_indices","weights","joints"]))},"entry")}
    # Preserve the exporter/renderer convention: names search only the
    # original catalog in order, and inline material objects append in
    # component order. A pre-existing numeric face/default selector must
    # not accidentally acquire one of the appended slots.
    native_name=lambda row:T(Q("eq",G(row,"/gltf",C(None)),C(None)),G(row,"/id",C(None)),G(row,"/gltf/name",C(None)))
    named_rows=Map(original,R(name=native_name(local),slot=V("index")),"material")
    inline_rows=Map(Filter(parts,kind_is(G(part,"/material",C(None)),"object"),"part"),
        R(component=G(part,"/id"),slot=Z("add",Len(original),V("index")),material=G(part,"/material")),"part")
    original_slot=lambda value:Require(Both(kind_is(value,"integer"),Q("ge",value,C(0)),Q("lt",value,Len(original))),
        value,"saved-environment-material-slot-must-belong-to-the-original-catalog")
    named_slot=L([("matches",Filter(V("namedMaterials"),Q("eq",G(candidate,"/name"),selector),"candidate"))],
        Require(Q("gt",Len(V("matches")),C(0)),G(At(V("matches"),C(0)),"/slot"),
            "saved-environment-material-name-not-in-original-catalog"))
    inline_slot=L([("matches",Filter(inline,Q("eq",G(candidate,"/component"),G(part,"/id")),"candidate"))],
        Require(Q("eq",Len(V("matches")),C(1)),G(At(V("matches"),C(0)),"/slot"),
            "actual-saved-environment-inline-material-owner"))
    assigned=T(Q("eq",selector,C(None)),C(None),T(kind_is(selector,"string"),named_slot,
        T(kind_is(selector,"object"),inline_slot,original_slot(selector))))
    faces=G(part,"/faceMaterials",C(None))
    placed=Map(parts,L([("originalMaterial",G(part,"/material",C(None)))],
        Merge(without_empty_skin(part),R(material=assigned,retainedE03Part=R(object=G(pin,"/object"),component=G(part,"/id"))),
            T(Q("eq",faces,C(None)),C({}),R(faceMaterials=Map(faces,original_slot(V("faceMaterial")),"faceMaterial"))))),"part")
    materials=Map(Concat(original,Map(inline,G(candidate,"/material"),"candidate")),Merge(local,R(
        id=Concat(G(pin,"/namespace"),C(":retainedSceneMaterial:"),{"op":"digest","domain":"owned-E04-scoped-environment-material/v1",
            "value":R(object=G(pin,"/object"),original=G(local,"/id",C(None)),ordinal=V("index"))}),
        originalSceneMaterialId=G(local,"/id",C(None)))),"material")
    depth=V("part")
    invalid=Filter(parts,Either(
        *[Q("eq",Q("in",G(depth,"/"+key,C(None)),C([None,[]])),C(False))
          for key in ("joints","weights","joint_indices","morph_targets","morphTargets")],
        Q("ne",G(depth,"/skin",C(None)),C(None))),"part")
    compatible=Both(Q("eq",G(pin,"/nativeMeasuredOpticalScope",C(None)),C(None)),
        Q("eq",G(source,"/frame"),G(character,"/frame")),
        Q("eq",G(source,"/lengthUnit"),C("m")),Q("in",G(source,"/componentCoordinates",C(None)),C([None,"bind-world","final-world"])),
        Q("in",G(source,"/joints",C(None)),C([None,[]])),Q("in",G(source,"/inverse_bind_matrices",C(None)),C([None,[]])),
        Q("eq",G(source,"/timeline",C(None)),C(None)),Q("eq",G(source,"/sourceGltf",C(None)),C(None)),Q("eq",Len(invalid),C(0)))
    return {"parameters":["character","source"],"body":L([
        ("compatible",Require(compatible,C(True),"direct saved environment must share the Character's named metric bind frame and contain no foreign rig or curves")),
        ("originalMaterials",G(source,"/materials",C([]))),
        ("namedMaterials",named_rows),("inlineMaterials",inline_rows),
        ("supplement",R(schema=C("asterion.e04-native-character-scene-supplement/1"),
            bindingGeometryDigest=G(character,"/nativeCharacterSource/bindingGeometryDigest"),
            frame=G(character,"/frame"),units=C("m"),space=C("rig-bind-world"),components=placed,materials=materials,
            source=pin,sourceIsolation=C("independent E03 environment without Character body or redirect"))),
        ("scene",Call("motion.compose-character-supplement",character,V("supplement"))),
    ],Merge(V("scene"),R(nativeRetainedScene=pin)))}
