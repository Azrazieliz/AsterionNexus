"""Use the existing K06 sample-times operation on editable image-native layers."""
from ..knowledge_motion import _rational, period_functions
from ..knowledge_providers import (
    At,Both,C,Call,Concat,Either,Filter,Fold,G,Len,List,L,Map,Merge,Obj,Q,R,Range,Require,T,V,
    motion_program_functions,
)
from .production_native import scoped_request


def vector_motion_functions(policy):
    # Reuse K06's rational period solver and exact compiled sample contract.
    from .animation_vector_motion_retarget import vector_retarget_functions
    f={**motion_program_functions(),**vector_retarget_functions()}
    period_functions(f)
    define=lambda name,parameters,body:f.update({"vector.motion."+name:{"parameters":parameters,"body":body}})
    def every(rows,predicate,name="item"):
        return Q("eq",Len(Filter(rows,predicate,name)),Len(rows))
    source,samples,src=map(V,("source","times","clip"))
    field=V("field")
    driver=G(field,"/nativeDriver")
    mode=G(field,"/effect")
    fields=lambda reply:G(reply,"/result/fields")
    def invoke(clock,periods,receiver,correspondence,selection,intensities):
        return {"op":"native.invoke","request":scoped_request(src,operation=G(src,"/operation"),
            inputs=R(times=clock,start=C({"numerator":0,"denominator":1}),end=V("duration"),
                receiver=C(None),correspondence=C(None),receiverState=receiver,correspondenceState=correspondence,
                drivers=selection,periods=periods,intensities=intensities))}
    first_last=List(At(samples,C(0)),At(samples,{"op":"integer","operator":"sub","args":[Len(samples),C(1)]}))
    target=G(field,"/target")
    layer=V("layer")
    def matches(element,selector):
        return Either(*(Q("eq",G(element,"/"+key,C(None)),selector) for key in ("id","role","feature")))
    def all_curves(value):
        return Concat(G(value,"/regions",C([])),G(value,"/paths",C([])))
    whole=lambda value,selector:Either(*(Q("eq",G(value,"/"+key,C(None)),selector) for key in ("id","role")))
    define("curves",["layer","selector"],T(whole(layer,V("selector")),all_curves(layer),
        Filter(all_curves(layer),matches(V("item"),V("selector")))))
    select=Filter(G(source,"/layers"),Both(G(layer,"/independentPlanar",C(False)),
        Q("gt",Len(Call("vector.motion.curves",layer,target)),C(0))),"layer")
    exact=Filter(V("admitted"),Q("eq",G(V("item"),"/id"),target))
    define("layers",["source","field"],L([("admitted",select),("exact",exact)],
        Require(Q("gt",Len(V("admitted")),C(0)),T(Q("eq",Len(V("exact")),C(0)),V("admitted"),
            Require(Q("eq",Len(V("exact")),C(1)),V("exact"),"unique-original-layer-identity-for-exact-K06-target")),
            "actual-original-vector-layers-for-the-clipped-Motion-role")))
    pigment=Q("eq",mode,C("pigment"))
    sample_value=G(V("item"),"/value")
    dim=T(Q("eq",mode,C("opacity")),C(1),C(2))
    opacity_units=["1","ratio","unit","unitless","opacity","coverage","normalized","normalized-opacity","opacity-factor"]
    temporal_paint=Both(Q("in",G(field,"/units"),C(["linear-rgb","srgb-unit"])),
        Q("in",G(driver,"/appearanceOperator",C(None)),C(["add","multiply"])),
        Q("in",G(driver,"/appearanceBoundary",C(None)),C(["clamp","reject"])),
        Q("eq",G(driver,"/weightKnots",C(None)),C(None)))
    mapped_field=Q("in",G(field,"/id"),V("transferIDs"))
    compatible=Both(Q("eq",G(field,"/source"),V("pin")),
        Q("eq",G(field,"/frame"),G(source,"/frame")),
        T(mapped_field,Both(Q("eq",G(field,"/transfer/state"),C("native-correspondence-transferred")),
            Q("eq",G(field,"/transfer/source"),V("pin")),
            Q("eq",G(field,"/transfer/receiver/digest"),{"op":"digest","domain":"motion-receiver-state/v1",
                "value":G(V("mapping"),"/receiver")}),
            Q("eq",G(field,"/transfer/correspondence/digest"),{"op":"digest","domain":"motion-correspondence-state/v1",
                "value":G(V("mapping"),"/correspondence")})),Both(Q("eq",G(driver,"/retarget/required",C(False)),C(False)),Q("eq",G(field,"/transfer",C(None)),C(None)))),
        Q("eq",G(driver,"/stateLaw",C(None)),C(None)),Q("eq",G(field,"/observationPlan",C(None)),C(None)),
        Q("eq",Len(G(field,"/constraints",C([]))),C(0)),Q("eq",Len(G(field,"/forceExpressions",C([]))),C(0)),
        T(pigment,temporal_paint,T(Q("eq",mode,C("opacity")),
            Both(Q("in",G(field,"/units"),C(opacity_units)),
                 Q("eq",G(driver,"/retarget/valueKind"),C("scalar")),Q("eq",G(driver,"/weightKnots",C(None)),C(None))),
            Both(Q("eq",mode,C("displacement")),Q("eq",G(field,"/units"),C("px")),
                 Q("eq",G(driver,"/retarget/valueKind"),C("offset"))))),
        Q("eq",Len(G(field,"/samples")),Len(samples)),
        Q("eq",Map(G(field,"/samples"),G(V("item"),"/time")),samples),
        every(G(field,"/samples"),Both(
            T(pigment,Q("in",Len(sample_value),C([1,3])),Q("eq",Len(sample_value),dim)),
            Q("eq",Len(G(V("item"),"/derivative")),Len(sample_value)))))
    # Preserve the source-retargeted law itself, not just its raster clock
    # samples and a digest. The native codec observes this exact law between
    # samples before admitting the vector deformation.
    geometry_law=Merge(R(basis=G(driver,"/basis"),period=G(driver,"/period"),phase=G(driver,"/phase",C(0.0))),
        T(Q("eq",G(driver,"/basis"),C("harmonic")),R(offset=G(driver,"/offset"),harmonics=G(driver,"/harmonics")),
            R(controls=G(driver,"/controls"))))
    target_track=Merge(R(layer=G(layer,"/id"),effect=mode,driver=G(field,"/id"),source=V("pin"),
        targetRole=target,frame=G(field,"/frame"),composition=G(driver,"/composition",C("exclusive")),
        weightKnots=G(driver,"/weightKnots",C(None)),samples=V("rows"),
        nativeLawDigest={"op":"digest","domain":"owned-live-vector-Motion/1","value":driver},
        period=G(driver,"/period"),periodChoice=At(V("choices"),G(field,"/id")),
        correspondenceDigest=T(mapped_field,{"op":"digest","domain":"E04-owned-vector-retarget-proof/v1",
            "value":G(field,"/transfer")},C(None))),
        T(Q("eq",G(driver,"/intensityApplication",C(None)),C(None)),C({}),
            R(intensityApplication=G(driver,"/intensityApplication"))),
        T(pigment,R(units=G(field,"/units"),appearanceOperator=G(driver,"/appearanceOperator"),
                    appearanceBoundary=G(driver,"/appearanceBoundary"),continuousAppearance=geometry_law),
            T(Q("eq",mode,C("displacement")),R(continuousDisplacement=geometry_law),
                R(continuousAppearance=geometry_law))))
    collect=Require(compatible,Map(V("resolvedLayers"),target_track,"layer"),
        "vector-layer-Motion-must-be-an-owned-displacement-opacity-or-typed-pigment-law")
    collect=L([("rows",G(field,"/samples")),("matched",Call("vector.motion.layers",source,field)),
        ("resolvedLayers",T(Q("eq",V("targetLayers"),C(None)),V("matched"),
            Filter(V("matched"),Q("in",G(V("item"),"/id"),V("targetLayers")))))],collect)
    initial=V("initial")
    ids=lambda rows:Map(rows,G(V("item"),"/id"))
    dependencies=lambda value:G(value,"/nativeDriver/dependencies",C([]))
    def require_mapping(value):
        return Either(G(value,"/nativeDriver/retarget/required",C(False)),
            Q("ne",G(value,"/frame"),G(source,"/frame")))
    # A field whose frame already matches may sample directly unless the
    # source declares a dependency (in either direction) on a mapped field.
    # Compute only the actual dependency-connected closure of mapped seeds.
    population=V("population")
    current=G(V("reach"),"/ids")
    chosen_dependency=Fold(Filter(population,Q("in",G(V("item"),"/id"),current)),
        C([]),Concat(V("acc"),dependencies(V("item"))))
    neighbors=Filter(population,Either(Q("in",G(V("item"),"/id"),current),
        Q("in",G(V("item"),"/id"),V("dependencyIDs")),
        Q("gt",Len(Filter(dependencies(V("item")),Q("in",V("dependency"),current),"dependency")),C(0))))
    closure_step=T(G(V("reach"),"/settled"),V("reach"),L([
        ("dependencyIDs",chosen_dependency),("next",ids(neighbors)),
    ],R(ids=V("next"),settled=Q("eq",Len(V("next")),Len(current)))))
    initial_ids=ids(Filter(population,require_mapping(V("item"))))
    selection_closure=L([("seeds",initial_ids),("closure",
        Fold(Range(C(0),Len(population)),R(ids=V("seeds"),settled=Q("eq",Len(V("seeds")),C(0))),closure_step,"round","reach"))],
        Require(G(V("closure"),"/settled"),G(V("closure"),"/ids"),
            "actual-Motion-driver-dependency-closure-before-vector-retargeting"))
    define("transfer-selection",["source","population"],selection_closure)

    # Let K06 validate the complete task request before separating the native
    # charts. Never change an owner-selected period to manufacture a loop.
    requested_periods=G(src,"/periods",C(None))
    requested_scales=G(src,"/intensities",C(None))
    chosen=Obj(Map(population,L([
        ("explicit",T(Q("eq",requested_periods,C(None)),C(False),
            Q("in",G(field,"/id"),{"op":"keys","value":requested_periods}))),
        ("choice",Call("motion.period-choice",T(V("explicit"),Merge(driver,R(periodInterval=C(None))),driver),
            V("duration"),C(policy["maximumCycles"]))),
        ("choice",T(V("explicit"),Merge(V("choice"),R(
            originalPeriod=G(driver,"/periodRetiming/originalPeriod",G(driver,"/period")),
            admittedInterval=G(driver,"/periodInterval",C(None)),ownerSelected=C(True),
            ownerSelectedSourcePeriod=At(requested_periods,G(field,"/id")))),V("choice")))
    ],List(G(field,"/id"),V("choice"))),"field"))
    period_map=Obj(Map(population,L([("choice",At(V("choices"),G(field,"/id")))],
        List(G(field,"/id"),T(G(V("choice"),"/valid"),G(V("choice"),"/period"),G(driver,"/period")))),"field"))
    selection=V("selection")
    mapping=V("mapping")
    sampled=V("sampled")
    exact_reply=lambda reply:Both(Q("eq",G(reply,"/result/source"),V("pin")),
        Q("eq",G(reply,"/result/state"),C("native-sampled-fields")),
        Q("eq",G(reply,"/result/sourceAuthorityUnchanged"),C(True)),
        Q("eq",G(reply,"/result/receiverModified"),C(False)))
    # Direct, mapped and per-chart samples are separate source invocations.
    # Each accepts controls only for its own exact driver IDs.
    scales=T(Q("eq",requested_scales,C(None)),C(None),
        Obj(Filter({"op":"entries","value":requested_scales},Q("in",At(V("entry"),C(0)),selection),"entry")))
    partition=T(Q("eq",Len(selection),C(0)),C([]),L([
        ("periods",Obj(Map(selection,List(V("item"),At(V("periodMap"),V("item")))))),
        ("sampled",invoke(samples,V("periods"),G(mapping,"/receiver",C(None)),
            G(mapping,"/correspondence",C(None)),selection,scales)),
    ],Require(Both(exact_reply(sampled),Q("eq",G(sampled,"/result/clock/times"),samples),
        Q("eq",ids(fields(sampled)),selection),
        every(fields(sampled),Q("eq",G(field,"/nativeDriver/period"),At(V("periods"),G(field,"/id"))),"field")),
        fields(sampled),"actual-owned-Motion-partition-on-the-identical-exact-vector-clock")))
    define("sample-partition",["clip","duration","times","pin","selection","periodMap","mapping"],partition)
    sample_partition=lambda selected,binding:Call("vector.motion.sample-partition",src,V("duration"),samples,V("pin"),selected,V("periodMap"),binding)
    transfer_ids=V("transferIDs")
    # Disjoint original layers may intentionally have different signed
    # local charts. An independent offset field can use each chart's real
    # frame/scale; a dependent field cannot guess which layers pair up.
    dependents=Filter(population,Q("in",G(field,"/id"),dependencies(V("item"))))
    candidate_variants=Filter(population,Both(
        Q("in",G(field,"/id"),transfer_ids),Q("eq",G(field,"/effect"),C("displacement")),
        Q("eq",Len(dependencies(field)),C(0)),Q("eq",Len(dependents),C(0))),"field")
    chart_key=lambda row:List(G(row,"/root"),G(row,"/tip"))
    scope_by_chart=R(field=field,layers=Map(Filter(V("charts"),
        Q("eq",chart_key(V("item")),V("chartKey"))),G(V("item"),"/layer")))
    grouped_charts=L([("charts",Map(V("layers"),Call("vector.motion.retarget-shape",V("item"),field))),
        ("keys",{"op":"unique","value":Map(V("charts"),chart_key(V("item")))})],
        T(Q("le",Len(V("keys")),C(1)),C([]),Map(V("keys"),scope_by_chart,"chartKey")))
    alternatives=L([("layers",Call("vector.motion.layers",source,field))],
        T(Q("le",Len(V("layers")),C(1)),C([]),grouped_charts))
    variants=Fold(Map(candidate_variants,alternatives,"field"),C([]),Concat(V("acc"),V("item")))
    original=G(V("variant"),"/field")
    scoped_layers=G(V("variant"),"/layers")
    mapped_variant=L([("mapping",Call("vector.motion.retarget",source,V("sourcePin"),src,V("pin"),List(original),scoped_layers)),
        ("field",At(sample_partition(List(G(original,"/id")),mapping),C(0))),
        ("targetLayers",scoped_layers)],collect)
    define("clip",["clip","source","sourcePin","times","duration"],L([
        ("initial",invoke(first_last,requested_periods,C(None),C(None),G(src,"/drivers",C(None)),requested_scales)),
        ("pin",G(initial,"/result/source")),
        ("population",Require(Both(Q("eq",G(V("pin"),"/namespace"),G(src,"/namespace")),
            Q("eq",G(V("pin"),"/revision"),G(src,"/revision")),exact_reply(initial),
            Q("gt",Len(fields(initial)),C(0)),Q("le",Len(fields(initial)),C(policy["limits"]["drivers"])),
            Q("eq",Len({"op":"unique","value":ids(fields(initial))}),Len(fields(initial)))),
            fields(initial),"exact-bounded-actual-compatible-K06-clip-and-source-revision")),
        ("choices",chosen),("periodMap",period_map),
        ("transferIDs",Call("vector.motion.transfer-selection",source,population)),
        ("directIDs",Filter(ids(population),{"op":"not","value":Q("in",V("item"),transfer_ids)})),
        ("chartVariants",variants),
        ("variants",Require(Q("le",Len(V("chartVariants")),C(policy["limits"]["drivers"])),V("chartVariants"),
            "bounded-independent-native-layer-chart-variant-incidence")),
        ("varyingIDs",{"op":"unique","value":Map(V("variants"),G(V("item"),"/field/id"))}),
        ("commonIDs",Filter(transfer_ids,{"op":"not","value":Q("in",V("item"),V("varyingIDs"))})),
        ("mapping",T(Q("eq",Len(V("commonIDs")),C(0)),C(None),
            Call("vector.motion.retarget",source,V("sourcePin"),src,V("pin"),
                Filter(population,Q("in",G(V("item"),"/id"),V("commonIDs"))),C(None)))),
        ("sampled",Concat(sample_partition(V("commonIDs"),mapping),sample_partition(V("directIDs"),C(None)))),
        ("byID",Obj(Map(sampled,List(G(V("item"),"/id"),V("item"))))),
        ("layerVariants",Map(V("variants"),R(id=G(V("variant"),"/field/id"),tracks=mapped_variant),"variant")),
        ("targetLayers",C(None)),
    ],Fold(Map(ids(population),T(Q("in",V("item"),V("varyingIDs")),
        L([("identity",V("item"))],Fold(Filter(V("layerVariants"),Q("eq",G(V("item"),"/id"),V("identity"))),
            C([]),Concat(V("acc"),G(V("item"),"/tracks")))),
        L([("field",At(V("byID"),V("item")))],collect))),C([]),Concat(V("acc"),V("item")))))
    clips=V("clips")
    all_fields=Fold(Map(clips,Call("vector.motion.clip",V("item"),source,V("sourcePin"),samples,V("duration"))),
        C([]),Concat(V("acc"),V("item")))
    define("fields",["clips","source","sourcePin","times","duration"],Require(Both(
        Q("le",Len(clips),C(policy["limits"]["motion_sources"])),
        Q("eq",Len({"op":"unique","value":Map(clips,R(namespace=G(V("item"),"/namespace"),
            revision=G(V("item"),"/revision"),operation=G(V("item"),"/operation")))}),Len(clips))),
        L([("fields",all_fields)],
            Require(Q("le",Len(V("fields")),C(policy["limits"]["drivers"])),V("fields"),"bounded-actual-clipped-vector-law-incidence")),
        "bounded-distinct-exact-K06-vector-clip-roster"))
    names=("motion.gcd","motion.period","motion.rational-period","motion.pair","motion.ratio","motion.floor-ratio",
        "motion.ceil-ratio","motion.period-choice")
    return {name:entry for name,entry in f.items() if name in names or name.startswith("vector.motion.")}
