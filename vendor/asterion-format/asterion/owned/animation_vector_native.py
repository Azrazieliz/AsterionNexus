"""Direct clocked E04 interpretation of a pinned editable E01 vector source."""
from ..knowledge_providers import At, Both, C, Call, Concat, Filter, G, I, L, Len, Map, Q, R, Range, Require, T, V, Z, ordinary_contract
from .animation_exports import playback_functions, selected_export
from .production_native import native_invocation, native_result, scoped_request, uuid_functions


ROLE = "asterion:artwork/planar-drawing-source"
SOURCE_OPERATION = "inspect/native-planar-drawing"


def source_contract():
    contract=ordinary_contract("e01", SOURCE_OPERATION, ("object",), ("selection",), nullable=("object",))
    contract["inputs"]["object"]["semantic_id"]=ROLE
    return contract


def source_program(namespace):
    """Report the typed selection contract, but never read under E01 self authority."""
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1","functions":{},
        "body":R(selection=R(namespace=C(namespace),object=G(I(),"/object",C(None)),
            requiredQueryAuthority=C(True),objectType=C("owned:E01-construction"),
            nativePath=C("/payload/native"),representation=C("asterion.analytic-drawing-state/1")))}


def _eligible(row):
    return Both(Q("eq", G(row,"/type",C(None)), C("owned:E01-construction")),
        Q("eq", G(row,"/payload/native/nativeConstruction/schema",C(None)), C("asterion.analytic-drawing-state/1")),
        Q("eq", Len(G(row,"/payload/native/parts",C([]))), C(0)),
        Q("gt", Len(G(row,"/payload/native/layers",C([]))), C(0)))


def read_functions():
    """Read using the receiver's actual pinned foreign query lease."""
    handle,selected=V("handle"),V("selected")
    row=V("result")
    reply=V("read")
    source=G(row,"/value")
    def query(**fields):
        return {"op":"native.query","request":scoped_request(handle,kind=C("objects"),limit=C(4),**fields)}
    predicate=C({"op":"and","terms":[
        {"op":"eq","left":{"path":"/type"},"right":{"literal":"owned:E01-construction"}},
        {"op":"eq","left":{"path":"/payload/native/nativeConstruction/schema"},"right":{"literal":"asterion.analytic-drawing-state/1"}}]})
    admitted=Map(Filter(G(reply,"/records"),_eligible(V("item"))),R(id=G(V("item"),"/id")))
    pinned=Both(Q("eq",G(reply,"/namespace"),G(handle,"/namespace")),Q("eq",G(reply,"/revision"),G(handle,"/revision")))
    page=L([("read",query(operation=C("scan"),cursor=V("cursor"),filter=predicate)),
            ("matches",Require(pinned,Concat(V("previous"),admitted),"actual original editable drawing discovery scope"))],
        T(Q("ge",Len(V("matches")),C(2)),R(records=V("matches"),complete=C(False)),
            T(G(reply,"/complete"),R(records=V("matches"),complete=C(True),namespace=G(reply,"/namespace"),
                    revision=G(reply,"/revision")),
                Require(Q("gt",V("remaining"),C(1)),Call("vector.scan",handle,G(reply,"/next"),V("matches"),
                    Z("sub",V("remaining"),C(1))),"bounded-planar-source-discovery-needs-an-exact-drawing-object"))))
    native_path=C("/payload/native")
    proof=V("proof")
    offer=L([("proof",{"op":"native.invoke","request":scoped_request(handle,operation=C(SOURCE_OPERATION),
        expectedProfile=C("E01"),expectedRequiredContract=C(source_contract()),inputs=R(object=selected))})],
        Require(Both(Q("eq",G(proof,"/namespace"),G(handle,"/namespace")),Q("eq",G(proof,"/revision"),G(handle,"/revision")),
            Q("eq",G(proof,"/result/selection/object"),selected),Q("eq",G(proof,"/result/selection/nativePath"),native_path),
            G(proof,"/result/selection/requiredQueryAuthority")),C(True),"exact signed E01 retained vector source offer"))
    read=L([
        ("scope",Require(Both(Q("eq",G(handle,"/operation"),C(SOURCE_OPERATION)),Q("gt",Len(G(handle,"/lease")),C(0)),
            Q("ne",G(handle,"/revision"),C("self")),Q("ge",G(handle,"/lease_epoch"),C(0)),Q("ge",G(handle,"/generation"),C(0))),
            C(True),"same exact signed editable artwork query and invoke grant")),
        ("selected",T(Q("in",selected,C([None,""])),L([
            ("found",Call("vector.scan",handle,C(None),C([]),C(16))),
        ],G(At(Require(Both(G(V("found"),"/complete"),Q("eq",Len(G(V("found"),"/records")),C(1))),
            G(V("found"),"/records"),"choose one saved editable artwork"),C(0)),"/id")),selected)),
        ("offer",Call("vector.verify-offer",handle,selected)),
        ("read",query(operation=C("get"),id=selected,pointer=native_path)),
        ("result",At(Require(Both(pinned,G(reply,"/complete"),Q("eq",Len(G(reply,"/records")),C(1))),
            G(reply,"/records"),"one exact authorized editable native path tree"),C(0))),
        ("applicable",Require(Both(G(row,"/present"),Q("eq",G(row,"/pointer"),native_path),Q("eq",G(row,"/id"),selected),
            Q("eq",G(source,"/nativeConstruction/schema",C(None)),C("asterion.analytic-drawing-state/1")),
            Q("eq",Len(G(source,"/parts",C([]))),C(0)),Q("gt",Len(G(source,"/layers",C([]))),C(0))),
            C(True),"actual authored planar paths, not the provider's other construction or evidence records")),
    ],R(source=source,pin=R(namespace=G(reply,"/namespace"),revision=G(reply,"/revision"),object=selected,
            sourceDigest={"op":"digest","domain":"E01-direct-planar-source/v1","value":source})))
    return {"vector.scan":{"parameters":["handle","cursor","previous","remaining"],"body":page},
        "vector.verify-offer":{"parameters":["handle","selected"],"body":offer},
        "vector.read":{"parameters":["handle","selected"],"body":read}}


def vector_controls(duration,maximum_shift):
    from .animation_exports import format_control, playback_control
    def number(id,label,default,minimum,maximum,unit,kind="number"):
        return {"id":id,"label":label,"type":kind,"minimum":minimum,"maximum":maximum,"units":unit,"default":default}
    return [
        number("duration","Duration",duration,.001,86_400,"s"),format_control(),playback_control(),
        number("vectorReachX","Horizontal movement",0.,-maximum_shift,maximum_shift,"px"),
        number("vectorReachY","Vertical movement",0.,-maximum_shift,maximum_shift,"px"),
        number("vectorAngle","Rotation at reach",0.,-360.,360.,"degrees"),
        number("vectorOpacity","Opacity at reach",100,0,100,"%","integer"),
        {"id":"vectorEnd","label":"At the end","type":"choice","default":"return","options":[
            {"value":"return","label":"Return to rest"},{"value":"hold","label":"Hold the new position"}]},
    ]


def vector_defaults(controls):
    return {row["id"]:row["default"] for row in controls} | {
        "instruction":"","drawingSource":None,"drawingObject":"","previousVectorAnimation":"","vectorLayer":1,
        "vectorActions":[],"motionSources":[],"task":{},"selection":None,"nativeInputs":{}}


def vector_prior_requested(value):
    """The typed ports and host admit both null and an empty unselected ID."""
    return Q("eq",Q("in",value,C([None,""])),C(False))


def vector_program(namespace,plan,operations):
    from .animation_vector_motion import vector_motion_functions
    from . import animation_vector_paint_observation as paint, animation_vector_finite_hinge as finite_hinge
    from .production_native import resource_functions
    from ..knowledge_motion import _rational
    entries={role:operations[name] for role,name in plan["entries"].items()}
    handle=V("handle"); source=V("source")
    count=plan["extent"][0]
    evidence=paint.functions(namespace,entries,plan)
    hinge=finite_hinge.functions(plan.get("vector_hinge_calibrations"))
    witness=V("paintWitness")
    fields=R(offset=R(x=G(I(),"/vectorReachX"),y=G(I(),"/vectorReachY")),
        angle=G(I(),"/vectorAngle"),opacity={"op":"arithmetic","operator":"div","args":[G(I(),"/vectorOpacity"),C(100.)]})
    rest=C({"offset":{"x":0.,"y":0.},"angle":0.,"opacity":1.})
    control=R(layer=G(I(),"/vectorLayer"),start=C(0),reach=C(max(1,count//4)),
        release=C(min(count-1,max(1,3*count//4))),end=C(count),target=fields,
        terminal=T(Q("eq",G(I(),"/vectorEnd"),C("hold")),fields,rest))
    exact=G(I(),"/drawingObject",C(None))
    previous_id=G(I(),"/previousVectorAnimation",C(None))
    previous=V("previous")
    previous_reply=V("previousReply")
    previous_query={"op":"native.query","request":R(namespace=C(namespace),revision=C("self"),kind=C("objects"),
        id=previous_id,operation=C("get"),limit=C(1),pointer=C("/payload"))}
    previous_load=L([("previousReply",previous_query)],
        G(At(Require(Both(G(previous_reply,"/complete"),Q("eq",Len(G(previous_reply,"/records")),C(1))),
            G(previous_reply,"/records"),"exact-saved-vector-animation-construction-is-required"),C(0)),"/value"))
    prior_source=G(previous,"/sourcePin/object",C(None))
    wanted=T(Q("in",exact,C([None,""])),prior_source,exact)
    clips=G(I(),"/motionSources")
    drafted=G(I(),"/vectorActions")
    no_authored_change=Both(*(c for name,value in (("vectorReachX",0),("vectorReachY",0),("vectorAngle",0),("vectorOpacity",100))
        for c in (Q("ge",G(I(),"/"+name),C(value)),Q("le",G(I(),"/"+name),C(value)))))
    # Prior selective edits already pin the digest of each signed complete
    # native driver. Keep their original sampled-track binding compatible;
    # the added transport projection is checked by the new codec separately.
    sampled_binding=Map(V("motions"),{"op":"object","entries":Filter(
        {"op":"entries","value":V("track")},Both(*(Q("ne",At(V("entry"),C(0)),C(key))
            for key in ("continuousDisplacement","continuousAppearance"))),"entry")},"track")
    motion_digest={"op":"digest","domain":"owned-E04-live-vector-Motion-set/1","value":sampled_binding}
    unbound_digest={"op":"digest","domain":"owned-E04-live-vector-Motion-set/1","value":C([])}
    source_reply=Call("vector.read",handle,wanted)
    body=L([
        ("handle",G(I(),"/drawingSource")),
        ("previous",T(vector_prior_requested(previous_id),previous_load,C(None))),
        ("result",source_reply),
        ("source",G(V("result"),"/source")),("pin",Require(Both(
            Q("eq",G(V("result"),"/pin/namespace"),G(handle,"/namespace")),
            Q("eq",G(V("result"),"/pin/revision"),G(handle,"/revision")),
            Q("eq",G(V("result"),"/pin/sourceDigest"),{"op":"digest","domain":"E01-direct-planar-source/v1","value":source})),
            G(V("result"),"/pin"),"direct-planar-read-must-return-the-exact-selected-retained-original-state")),
        ("delay",{"op":"rational","value":G(I(),"/duration"),"scale":C({"numerator":1,"denominator":count})}),
        ("durations",Map(Range(C(0),C(count)),V("delay"))),
        ("times",Map(Range(C(0),C(count+1)),_rational(V("delay"),scale=V("item")))),
        ("motions",Concat(Call("vector.motion.fields",clips,source,V("pin"),V("times"),_rational(G(I(),"/duration"))),
            Call("vector.motion.finite-hinge",I(),source,V("pin"),V("times"),_rational(G(I(),"/duration"))) if hinge else C([]))),
        ("motionBinding",motion_digest),
        ("priorGeometry",T(Q("eq",previous,C(None)),C(None),Require(Both(
            Q("eq",G(previous,"/schema"),C("asterion.native-vector-animation-state/1")),
            Q("eq",G(previous,"/producer"),C(plan["operation"])),
            Q("eq",G(previous,"/durations"),V("durations")),Q("eq",G(previous,"/sourcePin"),V("pin")),
            Q("eq",G(previous,"/motionBinding",unbound_digest),V("motionBinding"))),
            R(timeline=G(previous,"/vectorTimeline"),render=G(previous,"/rendererObservation")),
            "a-selective-vector-revision-must-retain-the-saved-source-geometry-and-frame-clock"))),
        ("actions",T(Q("eq",Len(drafted),C(0)),T(Both(Q("gt",Len(V("motions")),C(0)),no_authored_change),C([]),
            {"op":"array","items":[control]}),drafted)),
        ("paintWitness",T(Q("in",G(I(),"/outputFormat"),C(["apng","mov","ugoira"])),
            Call("vector.paint.observe",V("pin"),V("motions"),C(count),V("delay")),C(None)) if evidence else C(None)),
        ("raster",G(native_invocation(namespace,entries["vector_raster"],R(source=source,actions=V("actions"),
            previous=V("priorGeometry"),motion=V("motions"),paintObservation=paint.addresses(witness))),"/result")),
        ("paintComparison",T(Q("eq",witness,C(None)),C(None),
            Call("vector.paint.compare",witness,G(V("raster"),"/observation/paintSamples"))) if evidence else C(None)),
        ("playback",Call("animation.loop",G(I(),"/playback"),G(V("raster"),"/observation/closed"))),
        ("encoded",selected_export(namespace,entries,I(),G(V("raster"),"/media"),V("durations"),periodic=G(V("playback"),"/repeat"))),
        ("paintRelease",T(Q("eq",V("paintComparison"),C(None)),C(None),Require(Both(
            Q("in",G(V("encoded"),"/format"),C(["apng","mov","ugoira"])),
            Q("eq",G(V("encoded"),"/metadata/decodedOrderedRgba",C(None)),C("exact")),
            Q("eq",G(V("encoded"),"/metadata/decodedFrames",C(None)),C(count)),
            Q("eq",G(V("encoded"),"/metadata/decodedOrderedTiming",C(None)),C("exact-rational"))),
            R(observed=V("paintComparison"),conventional=G(V("encoded"),"/metadata"),
                scope=C("native samples match protected originals and the independently reopened conventional raster exactly")),
            "vector-pigment-evidence-requires-actual-independent-lossless-conventional-readback"))),
        ("construction",R(schema=C("asterion.native-vector-animation-state/1"),sourcePin=V("pin"),
            independentOriginalVectorPigment=V("paintRelease"),
            sourceRepresentation=C("immutable-foreign-editable-paths-by-reference"),producer=C(plan["operation"]),
            revisedConstruction=T(Q("eq",previous,C(None)),C(None),previous_id),
            motionBinding=V("motionBinding"),motionClips=Map(V("motions"),R(source=G(V("item"),"/source"),
                driver=G(V("item"),"/driver"),layer=G(V("item"),"/layer"),targetRole=G(V("item"),"/targetRole",C(None)),period=G(V("item"),"/period"),
                nativeLawDigest=G(V("item"),"/nativeLawDigest"),correspondenceDigest=G(V("item"),"/correspondenceDigest"),
                calibratedHinge=G(V("item"),"/hingeCalibration",C(None)))),
            finiteHingeTimeline=Filter(V("motions"),Q("eq",G(V("item"),"/effect"),C("observed-hinge"))),
            # Preserve the source renderer's bounded short NCTHW samples.
            # A GIF or other conventional encoding is never the native plate.
            # Long vectors retain individual authenticated PNGs instead.
            media=G(V("raster"),"/media"),
            vectorTimeline=G(V("raster"),"/timeline"),durations=V("durations"),playback=V("playback"),
            rendererObservation=G(V("raster"),"/observation"),empiricalAcceptance=C("pending"))),
    ],native_result("E04",namespace,plan,payload=R(native2D=C(True),vectorAnimation=C(True),vectorProducer=C(plan["operation"]),frameCount=C(count),
        width=G(V("raster"),"/observation/width"),height=G(V("raster"),"/observation/height"),
        timeline=G(V("raster"),"/timeline"),durations=V("durations"),playback=V("playback")),
        construction=V("construction"),encoded=V("encoded"),format_=G(V("encoded"),"/format"),medium="media:animation",
        acquisition_state=C("direct-native-construction")))
    return {"schema":"asterion.program/1","numericPolicy":"strict-reference-v1",
         "functions":{**uuid_functions(),**playback_functions(),**read_functions(),**vector_motion_functions(plan["vector_motion_policy"]),
            **(resource_functions() if evidence else {}),**evidence,**hinge},"body":body}
