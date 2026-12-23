"""Owned E04 reference-conditioned generation for hidden original material.

Only actual calibrated E04 mechanisms supply candidate paint. Region and
original-source authority come from the retained native artwork, never from
the candidate. The renderer may use a candidate only on a ray that cannot
read observed paint; the signed source pixels and protection contract remain
authoritative.
"""
from math import ceil

from ..knowledge_providers import At, Both, C, Call, Concat, Filter, G, L, Len, List, Map, Q, R, Range, Require, T, V, Z
from .production_native import native_invocation


def layer_bank_functions(namespace, plan, entries, policy, maximum_frames, factor):
    frames, height, width = plan["extent"]
    channels = plan["artwork_profile"]["channels"]
    latent = plan["latent_shape"]
    area = height * width
    version = policy["schema"][-1]
    anchor = version == "2"
    temporal = version == "3"
    chart = ({"materialCoordinateDomain": C("original-rest-canvas"), "anchorFrame": C(0)} if anchor else
        {"materialCoordinateDomain": C("original-rest-canvas"), "anchorFrame": C(None)} if temporal else {})
    schema = C("asterion.native-planar-learned-layer-bank/" + version)
    source, state, region = V("source"), V("layerState"), V("region")
    invoke = lambda name, fields: G(native_invocation(namespace, entries[name], fields), "/result")

    first_frame = R(shape=C([1, channels, 1, height, width]), values=Map(Range(C(0), C(channels*area)),
        At(G(V("layerMedia"), "/values"), Z("add", Z("mul", Z("div", V("item"), C(area)), C(frames*area)),
            Z("rem", V("item"), C(area))))))
    rendered = L([
        ("regionContext", R(region=G(region, "/id"), role=G(region, "/role"), layer=G(region, "/layer"),
            originalPlanarBasis=G(region, "/localFrame"), sourceSha256=G(state, "/sourceSha256"),
            materialIntent=C("task-local-reference-conditioned-original-rest-material-anchor" if anchor else
                "task-local-temporal-original-rest-pigment" if temporal else "independent-task-local-region-appearance-not-composite"),
            **chart, frameDelay=V("delay"), totalFrames=V("totalFrames"))),
        ("context", Call("construction.context", V("regionContext"), G(state, "/context"), G(state, "/mask"))),
        ("fieldSeed", {"op":"digest", "domain":"owned-planar-global-learned-layer-seed/v1", "value":R(
            taskSeed=G(state, "/seed"), context=V("regionContext"), ownerRevision=G(state, "/ownerRevision"))}),
        ("noise", {"op":"random", "seed":V("fieldSeed"), "stream":"owned-global-planar-layer-latent", "distribution":"normal",
            "shape":C(latent), "origin":List(C(0), C(0), Z("div", V("origin"), C(factor)), C(0), C(0)),
            "globalShape":C([*latent[:2], ceil((maximum_frames+frames)/factor), *latent[3:]])}),
        ("layerLatent", G(invoke("flow_source", R(state=V("noise"), native=G(V("context"), "/context"),
            native_mask=G(V("context"), "/mask"), time=C({"shape":[1], "values":[0.]}), source=V("sourceLatent"))), "/outputs/state")),
        ("layerMedia", G(invoke("codec", R(latent=V("layerLatent"))), "/outputs/media")),
        ("shape", Require(Q("eq", G(V("layerMedia"), "/shape"), C([1, channels, frames, height, width])),
            C(True), "exact-owned-learned-material-native-media-shape")),
    ], R(region=G(region, "/id"), layer=G(region, "/layer"), conditionDigest=V("fieldSeed"),
        media=first_frame if anchor else V("layerMedia")))
    needed=V("neededLayers")
    current=V("item")
    scopes=lambda rows:Map(rows,R(region=G(current,"/id"),layer=G(current,"/layer")))
    filtered=T(Q("eq",needed,C(None)),V("originalRegions"),Filter(V("originalRegions"),
        Q("in",R(region=G(current,"/id"),layer=G(current,"/layer")),needed)))
    body = L([
        ("originalRegions", G(V("artwork"), "/regions")),
        ("regions", filtered),
        ("scope", Require(Both(Q("gt",Len(V("originalRegions")),C(0)),
            Q("le",Len(V("regions")),C(policy["maximumRegions"])),
            T(Q("eq",needed,C(None)),C(True),Both(Q("eq",Len(V("regions")),Len(needed)),
                Q("eq",Len({"op":"unique","value":scopes(V("regions"))}),Len(needed)))),
            Q("eq",G(state,"/sourceSha256"),G(source,"/sourceSha256")),
            Q("eq",G(state,"/policy"),C(policy))),C(True),
            "exact-authorized-original-layer-population-and-learned-context")),
    ], T(Q("eq",Len(V("regions")),C(0)),C(None),L([
        ("sourceLatent", T(Q("eq", V("availableLatent"), C(None)),
            G(invoke("source_codec", R(media=G(source, "/pixels"))), "/outputs/latent"), V("availableLatent"))),
    ], R(schema=schema, regions=Map(V("regions"), rendered, "region"), **chart))))
    return {"planarLayer.bank":{"parameters":["artwork", "source", "layerState", "origin", "delay", "totalFrames",
        "availableLatent","neededLayers"], "body":body}}


def short_layer_functions(namespace, plan, entries):
    policy = plan["short_planar_layer_completion"]
    factor = plan["short_planar_layer_factor"]
    frames = plan["extent"][0]
    functions = layer_bank_functions(namespace, plan, entries, policy, frames, factor)
    owner = V("actualOwner")
    mechanisms = C({role:entries[role] for role in ("flow_source", "codec", "source_codec")})
    operation = V("mechanism")
    reply = V("reply")
    record = V("record")
    query = {"op":"native.query", "request":R(namespace=C(namespace), revision=C("self"),
        kind=C("mechanisms"), operation=C("get"), id=operation, pointer=C("/payload/nativeModelRevision"), limit=C(1))}
    functions["planarLayer.model-pin"] = {"parameters":["mechanism"], "body":L([
        ("reply", query),
        ("record", At(Require(Both(G(reply, "/complete"), Q("eq", G(reply, "/namespace"), C(namespace)),
            Q("eq", Len(G(reply, "/records")), C(1))), G(reply, "/records"), "exact-local-owned-layer-model"), C(0))),
    ], Require(Both(G(record, "/present"), Q("eq", G(record, "/id"), operation),
        Q("eq", G(record, "/pointer"), C("/payload/nativeModelRevision")), Q("eq", Len(G(record, "/value")), C(64))),
        R(operation=operation, modelRevision=G(record, "/value")), "exact-retained-layer-model-revision"))}
    roles = C(["flow_source", "codec", "source_codec"])
    pins = Map(roles, Call("planarLayer.model-pin", At(mechanisms, V("item"))))
    source = V("source")
    earlier = V("earlier")
    contract = R(pins=V("modelPins"), sourceSha256=G(source, "/sourceSha256"),
        independentCalibration=C(policy["independentCalibration"]),
        artTopology={"op":"digest", "domain":"E04-original-material-layer-topology/v1", "value":G(V("artwork"), "/regions")},
        delay=V("delay"), frames=C(frames), owner=C(namespace))
    captured = R(schema=C("asterion.native-planar-layer-source/1"), sourceSha256=G(source, "/sourceSha256"),
        seed=V("seed"), ownerRevision=owner, context=G(V("encoded"), "/context"), mask=G(V("encoded"), "/mask"), policy=C(policy))
    layer = V("layerState")
    saved = V("saved")
    demand=V("demand")
    legacy=Both(Q("ne",earlier,C(None)),Q("eq",G(earlier,"/regionDigests",C(None)),C(None)))
    region=V("item")
    fingerprints=Map(G(V("bank"),"/regions",C([])),R(region=G(region,"/region"),layer=G(region,"/layer"),
        digest={"op":"digest","domain":"E04-original-rest-material-layer/v1","value":region}))
    previous=G(earlier,"/regionDigests",C([]))
    keep=Map(previous,R(region=G(region,"/region"),layer=G(region,"/layer")))
    functions["planarLayer.short"] = {"parameters":["artwork","source","seed","actualOwner","encoded","delay","earlier","demand"], "body":L([
        ("observedDemand",Require(Both(Q("eq",G(demand,"/schema"),C("asterion.native-planar-reveal-demand/1")),
            Q("eq",G(demand,"/checkedFrames"),C(frames+1)),Q("eq",G(demand,"/sourceSha256"),G(source,"/sourceSha256")),
            Q("eq",G(demand,"/constructedMedia"),C(False))),G(demand,"/layers"),
            "actual-original-and-posed-reveal-demand-before-learned-material")),
        ("modelPins", pins),
        ("contract", contract),
        ("layerState", T(Q("eq", earlier, C(None)), captured, Require(
            Q("eq", G(earlier, "/contract"), V("contract")), G(earlier, "/layerSource"),
            "short-correction-must-reopen-identical-original-layer-and-owned-model-authority"))),
        ("neededLayers",T(legacy,C(None),{"op":"unique","value":Concat(V("observedDemand"),keep)})),
        ("bank", Call("planarLayer.bank", V("artwork"), source, layer, C(0), V("delay"), C(frames),
            G(source, "/latent", C(None)),V("neededLayers"))),
        ("regionDigests",fingerprints),
        ("digest", {"op":"digest", "domain":"E04-exact-short-original-rest-material-bank/v1", "value":V("bank")}),
        ("saved", Require(T(Q("eq", earlier, C(None)), C(True),
            T(legacy,Q("eq",G(earlier,"/bankDigest"),V("digest")),
                Q("eq",Len(Filter(previous,Q("in",region,V("regionDigests")))),Len(previous)))),
            R(contract=V("contract"), layerSource=layer, bankDigest=V("digest"), canonicalObservation=C(False),
                regionDigests=V("regionDigests"),requiredNativeLayers=V("observedDemand"),
                demandObservation=R(checkedFrames=G(demand,"/checkedFrames"),unknownCanvas=G(demand,"/unknownCanvas"),
                    preferLocalChartMaterial=G(demand,"/preferLocalChartMaterial",C(False)))),
            "short-correction-must-reproduce-actual-owned-rest-material-appearance")),
    ], R(bank=V("bank"), source=saved))}
    return functions
