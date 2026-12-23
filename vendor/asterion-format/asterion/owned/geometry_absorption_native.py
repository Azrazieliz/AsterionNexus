"""Ordinary E03 operation over a clipped retained scene and real radiometer originals."""
from ..knowledge_providers import Both, C, Call, G, I, L, Len, Map, Merge, Q, R, Require, V
from .production_native import native_result, resource_functions, uuid_functions
from .spatial_retained_scene_native import INPUT, OBJECT, source_functions


def measured_absorption_program(namespace, plan):
    inputs = I()
    handle = V("item")
    original = L([
        ("raw", Call("read_bounded_animation_original", handle, C(plan["max_input_bytes"]))),
        ("pin", G(V("raw"), "/resourcePin")),
    ], R(handle=R(namespace=G(V("pin"), "/namespace"), revision=G(V("pin"), "/revision"),
                  object=G(V("pin"), "/object")),
         resourcePin=V("pin"), sha256=G(V("pin"), "/sha256"), bytes=G(V("raw"), "/bytes")))
    thin = plan["kind"] == "native-measured-thin-sheet"
    conductor = plan["kind"] == "native-measured-uv-conductor"
    affine = plan["kind"] == "native-measured-affine-absorption"
    mirror = plan["kind"] == "native-measured-ideal-mirror"
    dielectric = plan["kind"] == "native-measured-dielectric-slab"
    scattering = plan["kind"] == "native-measured-participating-medium"
    original_slot = ("scatteringOriginals" if scattering else "dielectricSlabOriginals" if dielectric else "mirrorOriginals" if mirror else "conductorOriginals" if conductor else "sheetOriginals" if thin else
                     "affineAbsorptionOriginals" if affine else "absorptionOriginals")
    if thin:
        production = native_result("E03", namespace, plan,
            payload=Merge(V("asset"), R(nativeStateRetained=C(True), conventionalExportAvailable=C(True))),
            construction=R(asset=V("asset"), surfaceProducer=C(plan["operation"]),
                exportVerification=G(V("measured"), "/exportVerification"),
                exactOriginalScene=G(V("source"), "/scene/nativeRetainedScene"), empiricalAcceptance=C("pending")),
            encoded=G(V("measured"), "/encoded"), format_="glb", medium="media:mesh",
            acquisition_state=C("measured_portable_straight_alpha_sheet_candidate"))
    elif scattering:
        production = native_result("E03", namespace, plan,
            payload=Merge(V("asset"), R(nativeStateRetained=C(True), conventionalExportAvailable=C(False))),
            construction=R(asset=V("asset"), surfaceProducer=C(plan["operation"]), measuredNativeScattering=V("proof"),
                conventionalExport=R(state=C("unavailable"), reason=G(V("proof"), "/conventionalReadback")),
                exactOriginalScene=G(V("source"), "/scene/nativeRetainedScene"), empiricalAcceptance=C("pending")),
            medium="media:mesh", acquisition_state=C("measured_native_participating_medium_candidate"))
    elif dielectric:
        production = native_result("E03", namespace, plan,
            payload=Merge(V("asset"), R(nativeStateRetained=C(True), conventionalExportAvailable=C(False))),
            construction=R(asset=V("asset"), surfaceProducer=C(plan["operation"]), measuredNativeDielectricSlab=V("proof"),
                conventionalExport=R(state=C("unavailable"), reason=G(V("proof"), "/conventionalReadback")),
                exactOriginalScene=G(V("source"), "/scene/nativeRetainedScene"), empiricalAcceptance=C("pending")),
            medium="media:mesh", acquisition_state=C("measured_native_parallel_dielectric_candidate"))
    elif mirror:
        production = native_result("E03", namespace, plan,
            payload=Merge(V("asset"), R(nativeStateRetained=C(True), conventionalExportAvailable=C(False))),
            construction=R(asset=V("asset"), surfaceProducer=C(plan["operation"]), measuredNativeIdealMirror=V("proof"),
                conventionalExport=R(state=C("unavailable"), reason=G(V("proof"), "/conventionalReadback")),
                exactOriginalScene=G(V("source"), "/scene/nativeRetainedScene"), empiricalAcceptance=C("pending")),
            medium="media:mesh", acquisition_state=C("measured_native_ideal_mirror_candidate"))
    elif affine:
        production = native_result("E03", namespace, plan,
            payload=Merge(V("asset"), R(nativeStateRetained=C(True), conventionalExportAvailable=C(False))),
            construction=R(asset=V("asset"), surfaceProducer=C(plan["operation"]),
                measuredNativeAffineAbsorption=V("proof"),
                conventionalExport=R(state=C("unavailable"), reason=G(V("proof"), "/conventionalReadback")),
                exactOriginalScene=G(V("source"), "/scene/nativeRetainedScene"), empiricalAcceptance=C("pending")),
            medium="media:mesh", acquisition_state=C("measured_native_affine_absorption_candidate"))
    elif conductor:
        production = native_result("E03", namespace, plan,
            payload=Merge(V("asset"), R(nativeStateRetained=C(True), conventionalExportAvailable=C(False))),
            construction=R(asset=V("asset"), surfaceProducer=C(plan["operation"]),
                measuredNativeDirectionalConductor=V("proof"),
                conventionalExport=R(state=C("unavailable"), reason=G(V("proof"), "/conventionalReadback")),
                exactOriginalScene=G(V("source"), "/scene/nativeRetainedScene"), empiricalAcceptance=C("pending")),
            medium="media:mesh", acquisition_state=C("measured_native_uv_conductor_candidate"))
    else:
        production = native_result("E03", namespace, plan,
            payload=Merge(V("asset"), R(nativeStateRetained=C(True), conventionalExportAvailable=C(False),
                nativeOpticalInspection=R(lighting=G(V("proof"), "/renderLighting"), measuredShell=G(V("proof"), "/component"),
                    background=C([220, 220, 220, 255])))),
            construction=R(asset=V("asset"), surfaceProducer=C(plan["operation"]), measuredNativeAbsorption=V("proof"),
                conventionalExport=R(state=C("unavailable"), reason=G(V("proof"), "/conventionalReadback")),
                exactOriginalScene=G(V("source"), "/scene/nativeRetainedScene"), empiricalAcceptance=C("pending")),
            medium="media:mesh", acquisition_state=C("measured_original_transparent_absorption_candidate"))
    choice = {"op": "geometry.acquire-participating-medium" if scattering else "geometry.acquire-dielectric-slab" if dielectric else "geometry.acquire-ideal-mirror" if mirror else "geometry.acquire-uv-conductor" if conductor else "geometry.acquire-thin-sheet" if thin else
              "geometry.acquire-volume-affine" if affine else "geometry.acquire-volume-absorption",
              "asset": G(V("source"), "/scene"), "sources": V("originals")}
    if not thin and not conductor and not affine and not mirror and not dielectric and not scattering:
        choice.update(component=C(None), policy=C(None))
    body = L([
        ("source", Call("retained-scene.read", G(inputs, "/" + INPUT), G(inputs, "/" + OBJECT, C(None)))),
        ("handles", Require(Both(Q("ge", Len(G(inputs, "/nativeInputs/" + original_slot, C([]))), C(4 if conductor else 3)),
                                 Q("le", Len(G(inputs, "/nativeInputs/" + original_slot, C([]))), C(plan["maximum_absorption_originals"]))),
                            G(inputs, "/nativeInputs/" + original_slot), "bounded-complete-measured-optical-originals")),
        ("originals", Map(V("handles"), original)),
        ("measured", choice),
        ("proof", G(V("measured"), "/independentObservation", C(None))),
        ("asset", G(V("measured"), "/asset")),
    ], production)
    return {"schema": "asterion.program/1", "numericPolicy": "strict-reference-v1",
        "functions": {**uuid_functions(), **resource_functions(), **source_functions()}, "body": body}
